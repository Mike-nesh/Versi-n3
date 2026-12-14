#include "subsystems/04_mem_daemon/drivers/VmCacheDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdint>
#include <fcntl.h>
#include <limits>
#include <sstream>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

#include "core/FsUtil.hpp"

using gb::core::fsutil::writeAll;
using gb::core::fsutil::syncParent;
using gb::core::fsutil::trustedParent;
using gb::core::fsutil::readSmallFile;

namespace gamebooster::native {

VmCacheDriver::VmCacheDriver(gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

VmCacheDriver::~VmCacheDriver() {
    static_cast<void>(restoreOomScoreAdj());
}

std::optional<std::uint32_t> VmCacheDriver::processOwner(
    std::int32_t processId) {
    if (processId <= 1 || processId == ::getpid()) return std::nullopt;
    const std::string path = "/proc/" + std::to_string(processId);
    struct stat info {};
    if (::stat(path.c_str(), &info) != 0 || !S_ISDIR(info.st_mode) ||
        info.st_uid < 10000) return std::nullopt;
    return static_cast<std::uint32_t>(info.st_uid);
}

std::optional<std::uint64_t> VmCacheDriver::startTicks(
    std::int32_t processId) {
    const auto data = readSmallFile(
        "/proc/" + std::to_string(processId) + "/stat");
    if (!data) return std::nullopt;
    const auto end = data->rfind(')');
    if (end == std::string::npos) return std::nullopt;
    std::istringstream fields(data->substr(end + 1));
    std::string field;
    for (int index = 3; index <= 22; ++index) {
        if (!(fields >> field)) return std::nullopt;
        if (index == 22) {
            std::uint64_t value{};
            if (!gb::core::SafeStringOps::parseUnsigned(field, value))
                return std::nullopt;
            return value;
        }
    }
    return std::nullopt;
}

std::optional<std::int32_t> VmCacheDriver::readOomScoreAdj(
    std::int32_t processId, std::uint32_t expectedUid) const {
    const auto uid = processOwner(processId);
    if (!uid || *uid != expectedUid || expectedUid < 10000) return std::nullopt;
    const auto begin = startTicks(processId);
    if (!begin) return std::nullopt;
    std::int64_t score{};
    if (!validator_.readNodeInt64(
            "/proc/" + std::to_string(processId) + "/oom_score_adj", score) ||
        score < -1000 || score > 1000) return std::nullopt;
    if (startTicks(processId) != begin) return std::nullopt;
    return static_cast<std::int32_t>(score);
}

bool VmCacheDriver::validJournal(std::string_view path) noexcept {
    constexpr std::string_view prefix{
        "/data/local/tmp/gamebooster/oom-"};
    if (!path.starts_with(prefix) || !path.ends_with(".journal") ||
        path.size() >= 120) return false;
    const auto name = path.substr(
        prefix.size(), path.size() - prefix.size() - 8);
    return !name.empty() &&
        std::all_of(name.begin(), name.end(), [](unsigned char value) {
            return (value >= 'a' && value <= 'z') ||
                   (value >= 'A' && value <= 'Z') ||
                   (value >= '0' && value <= '9') ||
                   value == '-' || value == '_';
        });
}

bool VmCacheDriver::journalSave(const OomAdjustmentSnapshot& snapshot) {
    if (!validJournal(snapshot.journalPath) ||
        !trustedParent(snapshot.journalPath)) return false;
    const std::string payload =
        std::to_string(snapshot.processId) + "\n" +
        std::to_string(snapshot.ownerUid) + "\n" +
        std::to_string(snapshot.startTicks) + "\n" +
        std::to_string(snapshot.originalScore) + "\n" +
        std::to_string(snapshot.appliedScore) + "\n";
    const std::string temporary = snapshot.journalPath +
        ".tmp." + std::to_string(::getpid());
    const int fd = ::open(temporary.c_str(),
        O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    const bool saved = writeAll(fd, payload) && ::fsync(fd) == 0;
    ::close(fd);
    if (!saved) {
        ::unlink(temporary.c_str());
        return false;
    }
    if (::rename(temporary.c_str(), snapshot.journalPath.c_str()) != 0) {
        ::unlink(temporary.c_str());
        return false;
    }
    return syncParent(snapshot.journalPath);
}

std::optional<OomAdjustmentSnapshot> VmCacheDriver::journalLoad(
    std::string_view path) {
    if (!validJournal(path) || !trustedParent(path)) return std::nullopt;
    const std::string name(path);
    struct stat info {};
    if (::lstat(name.c_str(), &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_uid != ::geteuid() || (info.st_mode & 0077) != 0 ||
        info.st_size < 1 || info.st_size > 256) return std::nullopt;
    const auto contents = readSmallFile(name);
    if (!contents) return std::nullopt;
    std::istringstream input(*contents);
    std::string field;
    std::int64_t pid{}, original{}, applied{};
    std::uint64_t uid{}, ticks{};
    if (!std::getline(input, field) ||
        !gb::core::SafeStringOps::parseSigned(field, pid) ||
        pid <= 1 || pid > std::numeric_limits<std::int32_t>::max())
        return std::nullopt;
    if (!std::getline(input, field) ||
        !gb::core::SafeStringOps::parseUnsigned(field, uid) ||
        uid < 10000 || uid > std::numeric_limits<std::uint32_t>::max())
        return std::nullopt;
    if (!std::getline(input, field) ||
        !gb::core::SafeStringOps::parseUnsigned(field, ticks))
        return std::nullopt;
    if (!std::getline(input, field) ||
        !gb::core::SafeStringOps::parseSigned(field, original) ||
        original < -1000 || original > 1000) return std::nullopt;
    if (!std::getline(input, field) ||
        !gb::core::SafeStringOps::parseSigned(field, applied) ||
        applied < -100 || applied > 500 || applied > original)
        return std::nullopt;
    OomAdjustmentSnapshot result;
    result.processId = static_cast<std::int32_t>(pid);
    result.ownerUid = static_cast<std::uint32_t>(uid);
    result.startTicks = ticks;
    result.originalScore = static_cast<std::int32_t>(original);
    result.appliedScore = static_cast<std::int32_t>(applied);
    result.journalPath = name;
    return result;
}

bool VmCacheDriver::journalErase(std::string_view path) noexcept {
    if (!validJournal(path)) return false;
    if (::unlink(std::string(path).c_str()) != 0 && errno != ENOENT)
        return false;
    return syncParent(path);
}

bool VmCacheDriver::writeOom(std::int32_t processId, std::int32_t score) {
    if (processId <= 1 || score < -1000 || score > 1000) return false;
    const auto path =
        "/proc/" + std::to_string(processId) + "/oom_score_adj";
    const int fd = ::open(path.c_str(), O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat info {};
    const bool regular = ::fstat(fd, &info) == 0 && S_ISREG(info.st_mode);
    const bool written = regular && writeAll(fd, std::to_string(score));
    ::close(fd);
    return written;
}

bool VmCacheDriver::identityMatches(
    const OomAdjustmentSnapshot& snapshot) const {
    return processOwner(snapshot.processId) == snapshot.ownerUid &&
           startTicks(snapshot.processId) == snapshot.startTicks;
}

bool VmCacheDriver::prepareOomAdjustment(
    std::int32_t processId, std::uint32_t expectedUid,
    std::string journalPath) {
    if (!validJournal(journalPath) || !trustedParent(journalPath))
        return false;
    const auto original = readOomScoreAdj(processId, expectedUid);
    const auto ticks = startTicks(processId);
    if (!original || !ticks) return false;
    std::lock_guard guard(mutex_);
    if (session_ || ::access(journalPath.c_str(), F_OK) == 0) return false;
    session_ = OomAdjustmentSnapshot{
        processId, expectedUid, *ticks, *original, *original,
        std::move(journalPath)};
    if (!identityMatches(*session_)) {
        session_.reset();
        return false;
    }
    return true;
}

bool VmCacheDriver::writeOomScoreAdj(std::int32_t score) {
    std::lock_guard guard(mutex_);
    if (!session_ || score < -100 || score > 500 ||
        score > session_->originalScore || !identityMatches(*session_))
        return false;
    if (score == session_->originalScore) return true;
    if (session_->appliedScore != session_->originalScore) return false;
    const auto current = readOomScoreAdj(
        session_->processId, session_->ownerUid);
    if (!current || *current != session_->originalScore) return false;
    session_->appliedScore = score;
    if (!journalSave(*session_)) {
        session_->appliedScore = session_->originalScore;
        return false;
    }
    if (!identityMatches(*session_) ||
        !writeOom(session_->processId, score) ||
        readOomScoreAdj(session_->processId, session_->ownerUid) != score) {
        static_cast<void>(restoreLocked());
        return false;
    }
    return true;
}

bool VmCacheDriver::restoreLocked() noexcept {
    if (!session_) return true;
    if (session_->appliedScore == session_->originalScore) {
        session_.reset();
        return true;
    }
    if (!processOwner(session_->processId) ||
        !startTicks(session_->processId)) {
        if (!journalErase(session_->journalPath)) return false;
        session_.reset();
        return true;
    }
    if (!identityMatches(*session_)) return false;
    const auto current = readOomScoreAdj(
        session_->processId, session_->ownerUid);
    if (!current) return false;
    if (*current != session_->originalScore) {
        if (*current != session_->appliedScore ||
            !writeOom(session_->processId, session_->originalScore) ||
            readOomScoreAdj(session_->processId, session_->ownerUid) !=
                session_->originalScore) return false;
    }
    if (!journalErase(session_->journalPath)) return false;
    session_.reset();
    return true;
}

bool VmCacheDriver::restoreOomScoreAdj() noexcept {
    std::lock_guard guard(mutex_);
    return restoreLocked();
}

bool VmCacheDriver::recoverOomScoreAdj(std::string journalPath) {
    std::lock_guard guard(mutex_);
    if (session_) return false;
    const auto loaded = journalLoad(journalPath);
    if (!loaded) return false;
    session_ = *loaded;
    return restoreLocked();
}

bool VmCacheDriver::dropCaches() const noexcept {
    if (::geteuid() != 0) return false;
    const int fd = ::open("/proc/sys/vm/drop_caches",
                          O_WRONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return false;
    constexpr char kPayload[] = "1\n";
    const ssize_t written = ::write(fd, kPayload, sizeof(kPayload) - 1);
    const int closed = ::close(fd);
    return written == static_cast<ssize_t>(sizeof(kPayload) - 1) && closed == 0;
}

}
