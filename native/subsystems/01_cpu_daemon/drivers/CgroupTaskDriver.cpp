#include "subsystems/01_cpu_daemon/drivers/CgroupTaskDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstddef>
#include <cstdint>
#include <fcntl.h>
#include <sstream>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>
#include <vector>

#include "core/FsUtil.hpp"

using gb::core::fsutil::readSmallFile;
using gb::core::fsutil::trustedParent;

namespace gamebooster::native {
namespace {

bool validGroupName(std::string_view group) {
    return !group.empty() && group.front() == '/' &&
           group.size() <= 160 &&
           group.find("..") == std::string_view::npos &&
           group.find("//") == std::string_view::npos &&
           std::all_of(group.begin(), group.end(), [](unsigned char character) {
               return (character >= 'a' && character <= 'z') ||
                      (character >= 'A' && character <= 'Z') ||
                      (character >= '0' && character <= '9') ||
                      character == '/' || character == '_' ||
                      character == '-' || character == '.';
           });
}

std::optional<std::uint64_t> processStartTicks(std::int32_t processId) {
    const auto path = "/proc/" + std::to_string(processId) + "/stat";
    const auto contents = readSmallFile(path);
    if (!contents) return std::nullopt;
    const auto ending = contents->rfind(')');
    if (ending == std::string::npos) return std::nullopt;
    std::istringstream fields(contents->substr(ending + 1));
    std::string item;
    for (int field = 3; field <= 22; ++field) {
        if (!(fields >> item)) return std::nullopt;
        if (field == 22) {
            std::uint64_t result{};
            if (!gb::core::SafeStringOps::parseUnsigned(item, result)) return std::nullopt;
            return result;
        }
    }
    return std::nullopt;
}

bool writeExact(int fd, std::string_view text) {
    while (!text.empty()) {
        const ssize_t count = ::write(fd, text.data(), text.size());
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return false;
        text.remove_prefix(static_cast<std::size_t>(count));
    }
    return true;
}

bool persistDirectory(const std::string& path) {
    const auto split = path.rfind('/');
    if (split == std::string::npos) return false;
    const int fd = ::open(path.substr(0, split).c_str(),
                          O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    const bool okay = ::fsync(fd) == 0;
    ::close(fd);
    return okay;
}

std::string groupFile(std::string_view target, std::string_view group) {
    const auto split = target.rfind("/top-app/cgroup.procs");
    const std::string base(target.substr(0, split));
    return base + (group == "/" ? "" : std::string(group)) + "/cgroup.procs";
}

}

CgroupTaskDriver::~CgroupTaskDriver() {
    static_cast<void>(restore());
}

std::optional<CgroupTaskSnapshot> CgroupTaskDriver::inspectProcess(
    std::int32_t processId) const {
    if (processId <= 1) return std::nullopt;
    const std::string path = "/proc/" + std::to_string(processId);
    struct stat info {};
    if (::stat(path.c_str(), &info) != 0 || !S_ISDIR(info.st_mode))
        return std::nullopt;
    const auto start = processStartTicks(processId);
    const auto memberships = readSmallFile(path + "/cgroup");
    if (!start || !memberships || info.st_uid < 10000) return std::nullopt;
    CgroupTaskSnapshot result;
    result.processId = processId;
    result.processUid = info.st_uid;
    result.startTicks = *start;
    std::istringstream records(*memberships);
    std::string line;
    while (std::getline(records, line)) {
        const auto first = line.find(':');
        const auto second = line.find(':', first == std::string::npos ? 0 : first + 1);
        if (first == std::string::npos || second == std::string::npos) continue;
        const std::string controllers = line.substr(first + 1, second - first - 1);
        const std::string group = line.substr(second + 1);
        if (!validGroupName(group)) continue;
        if (controllers.empty() && line.substr(0, first) == "0")
            result.unifiedGroup = group;
        for (const auto token : gb::core::SafeStringOps::split(controllers, ',')) {
            if (token == "cpuset") result.cpusetGroup = group;
            if (token == "schedtune") result.schedtuneGroup = group;
        }
    }
    if (result.unifiedGroup.empty() && result.cpusetGroup.empty() &&
        result.schedtuneGroup.empty()) return std::nullopt;
    const auto confirm = processStartTicks(processId);
    if (!confirm || *confirm != result.startTicks) return std::nullopt;
    return result;
}

std::optional<std::string> CgroupTaskDriver::readGroup(
    std::int32_t processId) const {
    const auto snapshot = inspectProcess(processId);
    if (!snapshot) return std::nullopt;
    if (!snapshot->cpusetGroup.empty()) return snapshot->cpusetGroup;
    if (!snapshot->unifiedGroup.empty()) return snapshot->unifiedGroup;
    return snapshot->schedtuneGroup;
}

bool CgroupTaskDriver::validTarget(std::string_view path) noexcept {
    return path == "/dev/cpuset/top-app/cgroup.procs" ||
           path == "/dev/stune/top-app/cgroup.procs" ||
           path == "/sys/fs/cgroup/top-app/cgroup.procs";
}

bool CgroupTaskDriver::validJournal(std::string_view path) noexcept {
    constexpr std::string_view base{
        "/data/local/tmp/gamebooster/cgroup-"};
    if (!path.starts_with(base) || !path.ends_with(".journal") ||
        path.size() >= 120) return false;
    const auto name = path.substr(base.size(), path.size() - base.size() - 8);
    return !name.empty() &&
        std::all_of(name.begin(), name.end(), [](unsigned char character) {
            return (character >= 'a' && character <= 'z') ||
                   (character >= 'A' && character <= 'Z') ||
                   (character >= '0' && character <= '9') ||
                   character == '-' || character == '_';
        });
}

std::optional<std::string> CgroupTaskDriver::groupForTarget(
    const CgroupTaskSnapshot& snapshot, std::string_view target) {
    if (target == "/dev/cpuset/top-app/cgroup.procs" &&
        !snapshot.cpusetGroup.empty()) return snapshot.cpusetGroup;
    if (target == "/dev/stune/top-app/cgroup.procs" &&
        !snapshot.schedtuneGroup.empty()) return snapshot.schedtuneGroup;
    if (target == "/sys/fs/cgroup/top-app/cgroup.procs" &&
        !snapshot.unifiedGroup.empty()) return snapshot.unifiedGroup;
    return std::nullopt;
}

bool CgroupTaskDriver::prepareSession(
    std::int32_t processId, std::uint32_t expectedUid,
    std::string journalPath) {
    if (expectedUid < 10000 || !validJournal(journalPath) ||
        !trustedParent(journalPath)) return false;
    const auto snapshot = inspectProcess(processId);
    if (!snapshot || snapshot->processUid != expectedUid) return false;
    std::lock_guard guard(mutex_);
    if (migration_ || ::access(journalPath.c_str(), F_OK) == 0) return false;
    migration_ = Migration{*snapshot, std::move(journalPath), {}, {}};
    return true;
}

bool CgroupTaskDriver::journalSave(const Migration& migration) {
    if (!validJournal(migration.journalPath) ||
        !trustedParent(migration.journalPath)) return false;
    const std::string content =
        std::to_string(migration.identity.processId) + "\n" +
        std::to_string(migration.identity.processUid) + "\n" +
        std::to_string(migration.identity.startTicks) + "\n" +
        migration.sourceFile + "\n" +
        migration.targetFile + "\n";
    const std::string temporary =
        migration.journalPath + ".tmp." + std::to_string(::getpid());
    const int fd = ::open(temporary.c_str(),
        O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    const bool saved = writeExact(fd, content) && ::fsync(fd) == 0;
    ::close(fd);
    if (!saved) {
        ::unlink(temporary.c_str());
        return false;
    }
    if (::rename(temporary.c_str(), migration.journalPath.c_str()) != 0) {
        ::unlink(temporary.c_str());
        return false;
    }
    return persistDirectory(migration.journalPath);
}

bool CgroupTaskDriver::journalDelete(const std::string& path) noexcept {
    if (::unlink(path.c_str()) != 0 && errno != ENOENT) return false;
    return persistDirectory(path);
}

std::optional<CgroupTaskDriver::Migration> CgroupTaskDriver::journalLoad(
    std::string_view path) {
    if (!validJournal(path) || !trustedParent(std::string(path))) return std::nullopt;
    const std::string name(path);
    struct stat info {};
    if (::lstat(name.c_str(), &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_uid != ::geteuid() || (info.st_mode & 0077) != 0 ||
        info.st_size > 1024) return std::nullopt;
    const auto text = readSmallFile(name);
    if (!text) return std::nullopt;
    std::istringstream input(*text);
    std::string line;
    std::uint64_t pid{}, uid{}, ticks{};
    if (!std::getline(input, line) ||
        !gb::core::SafeStringOps::parseUnsigned(line, pid) ||
        pid <= 1 || pid > 2147483647ULL) return std::nullopt;
    if (!std::getline(input, line) ||
        !gb::core::SafeStringOps::parseUnsigned(line, uid) ||
        uid < 10000 || uid > 4294967295ULL) return std::nullopt;
    if (!std::getline(input, line) ||
        !gb::core::SafeStringOps::parseUnsigned(line, ticks)) return std::nullopt;
    Migration result;
    result.identity.processId = static_cast<std::int32_t>(pid);
    result.identity.processUid = static_cast<std::uint32_t>(uid);
    result.identity.startTicks = ticks;
    if (!std::getline(input, result.sourceFile) ||
        !std::getline(input, result.targetFile) ||
        !validTarget(result.targetFile) ||
        result.sourceFile.size() > 240 ||
        result.sourceFile.find("..") != std::string::npos ||
        result.sourceFile.find("//") != std::string::npos ||
        !result.sourceFile.ends_with("/cgroup.procs")) return std::nullopt;
    const auto separator = result.targetFile.find("/top-app/cgroup.procs");
    if (separator == std::string::npos ||
        !result.sourceFile.starts_with(
            result.targetFile.substr(0, separator) + "/")) return std::nullopt;
    result.journalPath = name;
    return result;
}

bool CgroupTaskDriver::writeMembership(
    std::string_view path, std::int32_t processId) noexcept {
    if (processId <= 1 || path.size() > 240 ||
        path.find("..") != std::string_view::npos ||
        path.find("//") != std::string_view::npos ||
        !path.ends_with("/cgroup.procs") ||
        !(path.starts_with("/dev/cpuset/") ||
          path.starts_with("/dev/stune/") ||
          path.starts_with("/sys/fs/cgroup/"))) return false;
    const std::string target(path);
    const int fd = ::open(target.c_str(), O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_uid != 0) {
        ::close(fd);
        return false;
    }
    const std::string value = std::to_string(processId);
    const bool good = writeExact(fd, value);
    ::close(fd);
    return good;
}

bool CgroupTaskDriver::identityMatches(const Migration& migration) const {
    const auto current = inspectProcess(migration.identity.processId);
    return current && current->startTicks == migration.identity.startTicks &&
           current->processUid == migration.identity.processUid;
}

bool CgroupTaskDriver::moveToGroup(
    std::int32_t processId, std::string_view groupPath) {
    std::lock_guard guard(mutex_);
    if (!migration_ || migration_->identity.processId != processId ||
        !validTarget(groupPath) || !migration_->targetFile.empty() ||
        !identityMatches(*migration_)) return false;
    const auto original =
        groupForTarget(migration_->identity, groupPath);
    if (!original) return false;
    const std::string source = groupFile(groupPath, *original);
    if (source == groupPath) return true;
    migration_->sourceFile = source;
    migration_->targetFile = std::string(groupPath);
    if (!journalSave(*migration_)) {
        migration_->sourceFile.clear();
        migration_->targetFile.clear();
        return false;
    }
    if (!writeMembership(groupPath, processId)) {
        static_cast<void>(restoreLocked());
        return false;
    }
    const auto after = inspectProcess(processId);
    const auto selected = after ? groupForTarget(*after, groupPath) : std::nullopt;
    if (!selected || *selected != "/top-app") {
        static_cast<void>(restoreLocked());
        return false;
    }
    return true;
}

bool CgroupTaskDriver::restoreLocked() noexcept {
    if (!migration_) return true;
    if (migration_->targetFile.empty()) {
        migration_.reset();
        return true;
    }
    if (!identityMatches(*migration_)) {
        if (!inspectProcess(migration_->identity.processId)) {
            if (!journalDelete(migration_->journalPath)) return false;
            migration_.reset();
            return true;
        }
        return false;
    }
    const auto snapshot = inspectProcess(migration_->identity.processId);
    const auto current = snapshot
        ? groupForTarget(*snapshot, migration_->targetFile)
        : std::nullopt;
    const auto original =
        groupForTarget(migration_->identity, migration_->targetFile);
    if (!current || !original) return false;
    if (*current != *original) {
        if (*current != "/top-app" ||
            !writeMembership(migration_->sourceFile,
                             migration_->identity.processId)) return false;
        const auto updated = inspectProcess(migration_->identity.processId);
        const auto verification = updated
            ? groupForTarget(*updated, migration_->targetFile)
            : std::nullopt;
        if (!verification || *verification != *original) return false;
    }
    if (!journalDelete(migration_->journalPath)) return false;
    migration_.reset();
    return true;
}

bool CgroupTaskDriver::restore() noexcept {
    std::lock_guard guard(mutex_);
    return restoreLocked();
}

bool CgroupTaskDriver::recoverPending(std::string journalPath) {
    std::lock_guard guard(mutex_);
    if (migration_) return false;
    const auto loaded = journalLoad(journalPath);
    if (!loaded) return false;
    migration_ = std::move(*loaded);
    return restoreLocked();
}

}
