#include "subsystems/02_io_daemon/drivers/BlockQueueDriver.hpp"
#include "subsystems/02_io_daemon/domain/IoQueuePolicy.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstddef>
#include <fcntl.h>
#include <sstream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

#include "core/FsUtil.hpp"

using gb::core::fsutil::writeAll;
using gb::core::fsutil::syncParent;
using gb::core::fsutil::trustedParent;

namespace gamebooster::native {
namespace {

std::string devicePath(std::string_view device) {
    return "/sys/block/" + std::string(device) + "/queue/";
}

bool readValue(gb::core::NodeSafetyValidator& validator,
               const std::string& path, std::uint64_t& result) {
    std::string text;
    return validator.readNodeString(path, text) &&
           gb::core::SafeStringOps::parseUnsigned(text, result);
}

}

BlockQueueDriver::BlockQueueDriver(
    gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

BlockQueueDriver::~BlockQueueDriver() {
    static_cast<void>(restoreScheduler());
}

bool BlockQueueDriver::validDeviceName(std::string_view name) noexcept {
    if (name.empty() || name.size() > 48 ||
        name.starts_with("loop") || name.starts_with("ram") ||
        name.starts_with("zram") || name.starts_with("dm-") ||
        name.starts_with("md") || name.starts_with("sr")) return false;
    return std::all_of(name.begin(), name.end(), [](unsigned char symbol) {
        return (symbol >= 'a' && symbol <= 'z') ||
               (symbol >= 'A' && symbol <= 'Z') ||
               (symbol >= '0' && symbol <= '9') ||
               symbol == '_' || symbol == '-';
    });
}

std::optional<BlockQueueReading> BlockQueueDriver::inspectQueue(
    std::string_view blockDevice) const {
    if (!validDeviceName(blockDevice)) return std::nullopt;
    const auto prefix = devicePath(blockDevice);
    std::string text;
    if (!validator_.readNodeString(prefix + "scheduler", text))
        return std::nullopt;
    std::replace(text.begin(), text.end(), '\t', ' ');
    std::replace(text.begin(), text.end(), '\n', ' ');
    BlockQueueReading reading;
    reading.device = std::string(blockDevice);
    for (const auto value : gb::core::SafeStringOps::split(text, ' ')) {
        bool active = false;
        std::string_view name = value;
        if (value.size() >= 3 && value.front() == '[' &&
            value.back() == ']') {
            active = true;
            name = value.substr(1, value.size() - 2);
        }
        if (!IoQueuePolicy::validName(name)) continue;
        if (std::find(reading.availableSchedulers.begin(),
                      reading.availableSchedulers.end(), name) ==
            reading.availableSchedulers.end())
            reading.availableSchedulers.emplace_back(name);
        if (active) reading.activeScheduler = std::string(name);
    }
    if (reading.activeScheduler.empty()) return std::nullopt;
    std::uint64_t readAhead{};
    std::uint64_t rotation{};
    if (!readValue(validator_, prefix + "read_ahead_kb", readAhead) ||
        readAhead > 65536 ||
        !readValue(validator_, prefix + "rotational", rotation) ||
        rotation > 1) return std::nullopt;
    reading.readAheadKb = static_cast<std::uint32_t>(readAhead);
    reading.rotational = rotation != 0;
    return reading;
}

std::optional<std::string> BlockQueueDriver::readScheduler(
    std::string_view blockDevice) const {
    const auto state = inspectQueue(blockDevice);
    if (!state) return std::nullopt;
    return state->activeScheduler;
}

bool BlockQueueDriver::allowedJournalPath(std::string_view path) noexcept {
    constexpr std::string_view prefix{"/data/local/tmp/gamebooster/io-"};
    if (!path.starts_with(prefix) || !path.ends_with(".journal") ||
        path.size() >= 120) return false;
    const auto name =
        path.substr(prefix.size(), path.size() - prefix.size() - 8);
    return !name.empty() &&
        std::all_of(name.begin(), name.end(), [](unsigned char symbol) {
            return (symbol >= 'a' && symbol <= 'z') ||
                   (symbol >= 'A' && symbol <= 'Z') ||
                   (symbol >= '0' && symbol <= '9') ||
                   symbol == '_' || symbol == '-';
        });
}

bool BlockQueueDriver::persist(const SchedulerJournal& journal) {
    if (!allowedJournalPath(journal.path) ||
        !validDeviceName(journal.device) ||
        !IoQueuePolicy::validName(journal.original) ||
        (!journal.applied.empty() &&
         !IoQueuePolicy::validName(journal.applied)) ||
        !trustedParent(journal.path)) return false;
    const auto data = journal.device + "\n" + journal.original + "\n" +
                      journal.applied + "\n";
    const auto temp = journal.path + ".tmp." + std::to_string(::getpid());
    const int fd = ::open(temp.c_str(),
                          O_CREAT | O_EXCL | O_WRONLY | O_CLOEXEC | O_NOFOLLOW, 0600);
    if (fd < 0) return false;
    const bool written = writeAll(fd, data) && ::fsync(fd) == 0;
    ::close(fd);
    if (!written) {
        ::unlink(temp.c_str());
        return false;
    }
    if (::rename(temp.c_str(), journal.path.c_str()) != 0) {
        ::unlink(temp.c_str());
        return false;
    }
    return syncParent(journal.path);
}

bool BlockQueueDriver::erase(const std::string& path) noexcept {
    if (::unlink(path.c_str()) != 0 && errno != ENOENT) return false;
    return syncParent(path);
}

std::optional<BlockQueueDriver::SchedulerJournal> BlockQueueDriver::load(
    std::string_view path) {
    if (!allowedJournalPath(path) || !trustedParent(std::string(path)))
        return std::nullopt;
    struct stat info {};
    const std::string source(path);
    if (::lstat(source.c_str(), &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_uid != ::geteuid() || (info.st_mode & 0077) != 0 ||
        info.st_size > 256) return std::nullopt;
    const int fd = ::open(source.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    std::array<char, 256> bytes{};
    const ssize_t amount = ::read(fd, bytes.data(), bytes.size());
    ::close(fd);
    if (amount <= 0 || amount == static_cast<ssize_t>(bytes.size()))
        return std::nullopt;
    std::istringstream input(std::string(bytes.data(), static_cast<std::size_t>(amount)));
    SchedulerJournal journal;
    journal.path = source;
    if (!std::getline(input, journal.device) ||
        !std::getline(input, journal.original) ||
        !std::getline(input, journal.applied) ||
        !validDeviceName(journal.device) ||
        !IoQueuePolicy::validName(journal.original) ||
        (!journal.applied.empty() &&
         !IoQueuePolicy::validName(journal.applied))) return std::nullopt;
    return journal;
}

bool BlockQueueDriver::writeSchedulerNode(
    std::string_view device, std::string_view scheduler) noexcept {
    if (!validDeviceName(device) || !IoQueuePolicy::validName(scheduler))
        return false;
    const auto path = devicePath(device) + "scheduler";
    const int fd = ::open(path.c_str(), O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    struct stat info {};
    if (::fstat(fd, &info) != 0 || !S_ISREG(info.st_mode) ||
        info.st_uid != 0) {
        ::close(fd);
        return false;
    }
    const bool written = writeAll(fd, scheduler);
    ::close(fd);
    return written;
}

bool BlockQueueDriver::beginSchedulerSession(
    std::string_view blockDevice, std::string journalFile) {
    const auto current = inspectQueue(blockDevice);
    if (!current || !allowedJournalPath(journalFile) ||
        !trustedParent(journalFile)) return false;
    std::lock_guard guard(mutex_);
    if (activeJournal_ || ::access(journalFile.c_str(), F_OK) == 0)
        return false;
    activeJournal_ = SchedulerJournal{
        std::move(journalFile), std::string(blockDevice),
        current->activeScheduler, {}};
    return true;
}

bool BlockQueueDriver::selectScheduler(
    std::string_view blockDevice, std::string_view scheduler) {
    std::lock_guard guard(mutex_);
    if (!activeJournal_ || activeJournal_->device != blockDevice ||
        !activeJournal_->applied.empty()) return false;
    const auto current = inspectQueue(blockDevice);
    const IoQueuePolicy policy;
    if (!current ||
        !policy.isSupported(scheduler, current->availableSchedulers) ||
        current->activeScheduler != activeJournal_->original)
        return false;
    if (scheduler == current->activeScheduler) return true;
    activeJournal_->applied = std::string(scheduler);
    if (!persist(*activeJournal_)) {
        activeJournal_->applied.clear();
        return false;
    }
    if (!writeSchedulerNode(blockDevice, scheduler)) {
        static_cast<void>(restoreLocked());
        return false;
    }
    const auto readback = readScheduler(blockDevice);
    if (!readback || *readback != scheduler) {
        static_cast<void>(restoreLocked());
        return false;
    }
    return true;
}

bool BlockQueueDriver::restoreLocked() noexcept {
    if (!activeJournal_) return true;
    if (activeJournal_->applied.empty()) {
        activeJournal_.reset();
        return true;
    }
    const auto current = readScheduler(activeJournal_->device);
    if (!current) return false;
    if (*current != activeJournal_->original) {
        if (*current != activeJournal_->applied ||
            !writeSchedulerNode(activeJournal_->device,
                                activeJournal_->original)) return false;
        const auto verified = readScheduler(activeJournal_->device);
        if (!verified || *verified != activeJournal_->original) return false;
    }
    if (!erase(activeJournal_->path)) return false;
    activeJournal_.reset();
    return true;
}

bool BlockQueueDriver::restoreScheduler() noexcept {
    std::lock_guard guard(mutex_);
    return restoreLocked();
}

bool BlockQueueDriver::recoverScheduler(std::string journalFile) {
    std::lock_guard guard(mutex_);
    if (activeJournal_) return false;
    auto stored = load(journalFile);
    if (!stored) return false;
    activeJournal_ = std::move(*stored);
    return restoreLocked();
}

}
