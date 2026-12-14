#include "subsystems/06_freezer_daemon/drivers/CgroupFreezerDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdint>
#include <fcntl.h>
#include <sstream>
#include <string>
#include <string_view>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

namespace gamebooster::native {
namespace {

std::optional<std::string> readFile(const std::string& path) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return std::nullopt;
    std::string text;
    std::array<char, 512> bytes{};
    bool valid = true;
    for (;;) {
        const ssize_t count = ::read(fd, bytes.data(), bytes.size());
        if (count < 0 && errno == EINTR) continue;
        if (count < 0) valid = false;
        if (count <= 0) break;
        text.append(bytes.data(), static_cast<std::size_t>(count));
        if (text.size() > 8192) { valid = false; break; }
    }
    ::close(fd);
    if (!valid) return std::nullopt;
    return text;
}

std::optional<std::string> relativeGroup(std::string_view groupPath,
                                          FreezerLayout layout) {
    const std::string_view prefix = layout == FreezerLayout::CgroupV2
        ? "/sys/fs/cgroup"
        : "/sys/fs/cgroup/freezer";
    if (!groupPath.starts_with(prefix)) return std::nullopt;
    return std::string(groupPath.substr(prefix.size()));
}

bool validGroupPathForProcess(std::string_view path,
                              std::uint32_t uid, std::int32_t pid) {
    const std::string tail = "/uid_" + std::to_string(uid) +
                             "/pid_" + std::to_string(pid);
    return path == "/sys/fs/cgroup" + tail ||
           path == "/sys/fs/cgroup/freezer" + tail;
}

}

CgroupFreezerDriver::CgroupFreezerDriver(
    gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

CgroupFreezerDriver::~CgroupFreezerDriver() {
    static_cast<void>(restore());
}

FreezerLayout CgroupFreezerDriver::detectLayout(
    std::string_view path) noexcept {
    constexpr std::string_view v2{"/sys/fs/cgroup/uid_"};
    constexpr std::string_view v1{"/sys/fs/cgroup/freezer/uid_"};
    if (!path.ends_with("/cgroup.freeze") &&
        !path.ends_with("/freezer.state") &&
        path.find("..") == std::string_view::npos &&
        path.find("//") == std::string_view::npos &&
        path.find('\0') == std::string_view::npos) {
        if (path.starts_with(v2)) return FreezerLayout::CgroupV2;
        if (path.starts_with(v1)) return FreezerLayout::CgroupV1;
    }
    return FreezerLayout::Unknown;
}

std::string CgroupFreezerDriver::controlFile(
    std::string_view groupPath, FreezerLayout layout) {
    if (layout == FreezerLayout::CgroupV2)
        return std::string(groupPath) + "/cgroup.freeze";
    if (layout == FreezerLayout::CgroupV1)
        return std::string(groupPath) + "/freezer.state";
    return {};
}

std::optional<std::uint32_t> CgroupFreezerDriver::processUid(
    std::int32_t pid) {
    if (pid <= 1 || pid == ::getpid()) return std::nullopt;
    struct stat info {};
    const std::string path = "/proc/" + std::to_string(pid);
    if (::stat(path.c_str(), &info) != 0 || !S_ISDIR(info.st_mode) ||
        info.st_uid < 10000) return std::nullopt;
    return static_cast<std::uint32_t>(info.st_uid);
}

std::optional<std::uint64_t> CgroupFreezerDriver::processStartTicks(
    std::int32_t pid) {
    const auto text = readFile("/proc/" + std::to_string(pid) + "/stat");
    if (!text) return std::nullopt;
    const auto ending = text->rfind(')');
    if (ending == std::string::npos) return std::nullopt;
    std::istringstream fields(text->substr(ending + 1));
    std::string field;
    for (int column = 3; column <= 22; ++column) {
        if (!(fields >> field)) return std::nullopt;
        if (column == 22) {
            std::uint64_t value{};
            if (!gb::core::SafeStringOps::parseUnsigned(field, value))
                return std::nullopt;
            return value;
        }
    }
    return std::nullopt;
}

bool CgroupFreezerDriver::processNameMatches(
    std::int32_t pid, std::string_view packageName) {
    const auto raw = readFile(
        "/proc/" + std::to_string(pid) + "/cmdline");
    if (!raw || raw->empty()) return false;
    const auto end = raw->find('\0');
    const std::string_view process(
        raw->data(), end == std::string::npos ? raw->size() : end);
    return process == packageName ||
           (process.starts_with(packageName) &&
            process.size() > packageName.size() &&
            process[packageName.size()] == ':');
}

bool CgroupFreezerDriver::memberOfGroup(
    std::int32_t pid, std::string_view groupPath,
    FreezerLayout layout) {
    const auto memberships = readFile(
        "/proc/" + std::to_string(pid) + "/cgroup");
    const auto relative = relativeGroup(groupPath, layout);
    if (!memberships || !relative) return false;
    std::istringstream stream(*memberships);
    std::string row;
    while (std::getline(stream, row)) {
        const auto first = row.find(':');
        const auto second = row.find(':',
            first == std::string::npos ? 0 : first + 1);
        if (first == std::string::npos || second == std::string::npos)
            continue;
        const std::string_view controllers(
            row.data() + first + 1, second - first - 1);
        const std::string_view group(
            row.data() + second + 1, row.size() - second - 1);
        if (group != *relative) continue;
        if (layout == FreezerLayout::CgroupV2 &&
            controllers.empty() && row.substr(0, first) == "0") return true;
        if (layout == FreezerLayout::CgroupV1) {
            for (const auto controller :
                 gb::core::SafeStringOps::split(controllers, ',')) {
                if (controller == "freezer") return true;
            }
        }
    }
    return false;
}

bool CgroupFreezerDriver::groupContainsOnly(
    std::string_view groupPath, std::int32_t pid) {
    const auto contents = readFile(
        std::string(groupPath) + "/cgroup.procs");
    if (!contents) return false;
    std::istringstream stream(*contents);
    std::string field;
    bool sawTarget = false;
    while (stream >> field) {
        std::uint64_t number{};
        if (!gb::core::SafeStringOps::parseUnsigned(field, number) ||
            number != static_cast<std::uint64_t>(pid) || sawTarget)
            return false;
        sawTarget = true;
    }
    return sawTarget;
}

std::optional<bool> CgroupFreezerDriver::isFrozen(
    std::string_view groupPath) const {
    const auto layout = detectLayout(groupPath);
    if (layout == FreezerLayout::Unknown) return std::nullopt;
    const auto node = controlFile(groupPath, layout);
    std::string value;
    if (!validator_.readNodeString(node, value)) return std::nullopt;
    if (layout == FreezerLayout::CgroupV2) {
        if (value == "1") return true;
        if (value == "0") return false;
    }
    if (layout == FreezerLayout::CgroupV1) {
        if (value == "FROZEN") return true;
        if (value == "THAWED") return false;
    }
    return std::nullopt;
}

bool CgroupFreezerDriver::identityMatches(
    const FreezerTargetSnapshot& target) const {
    return processUid(target.identity.processId) ==
               target.identity.processUid &&
           processStartTicks(target.identity.processId) ==
               target.processStartTicks &&
           processNameMatches(
               target.identity.processId, target.identity.packageName) &&
           memberOfGroup(target.identity.processId,
                         target.groupPath, target.layout) &&
           groupContainsOnly(
               target.groupPath, target.identity.processId);
}

bool CgroupFreezerDriver::authorizeTarget(
    FreezeTargetIdentity identity,
    std::string groupPath,
    const std::vector<std::string>& excludedPackages) {
    if (!targets_.mayFreezeIdentity(identity, excludedPackages) ||
        !validGroupPathForProcess(
            groupPath, identity.processUid, identity.processId)) return false;
    const auto layout = detectLayout(groupPath);
    if (layout == FreezerLayout::Unknown) return false;
    const auto frozen = isFrozen(groupPath);
    if (!frozen || *frozen) return false;
    const auto ticks = processStartTicks(identity.processId);
    if (!ticks) return false;
    FreezerTargetSnapshot candidate;
    candidate.identity = std::move(identity);
    candidate.processStartTicks = *ticks;
    candidate.groupPath = std::move(groupPath);
    candidate.controlPath = controlFile(candidate.groupPath, layout);
    candidate.layout = layout;
    if (!identityMatches(candidate)) return false;
    std::lock_guard guard(mutex_);
    if (target_) return false;
    target_ = std::move(candidate);
    return true;
}

bool CgroupFreezerDriver::restoreLocked() noexcept {
    if (!target_) return true;
    if (target_->frozen) {
        const std::string thaw =
            target_->layout == FreezerLayout::CgroupV2 ? "0" : "THAWED";
        if (!validator_.writeNodeStringWithBackup(target_->controlPath, thaw))
            return false;
        const auto state = isFrozen(target_->groupPath);
        if (!state || *state) return false;
        target_->frozen = false;
    }
    target_.reset();
    return true;
}

void CgroupFreezerDriver::timeoutLoop() noexcept {
    while (!stopRequested_.load(std::memory_order_acquire)) {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        if (stopRequested_.load(std::memory_order_acquire)) break;
        std::lock_guard guard(mutex_);
        if (!target_ || !target_->frozen) break;
        if (std::chrono::steady_clock::now() >= deadline_) {
            static_cast<void>(restoreLocked());
            break;
        }
    }
    stopRequested_.store(true, std::memory_order_release);
}

bool CgroupFreezerDriver::setFrozen(
    std::string_view groupPath, bool frozen) {

    std::lock_guard lifecycle(lifecycleMutex_);
    if (timeoutWorker_.joinable() &&
        stopRequested_.load(std::memory_order_acquire)) {
        timeoutWorker_.join();
    }
    std::thread retired;
    {
        std::lock_guard guard(mutex_);
        if (!target_ || groupPath != target_->groupPath) return false;
        if (!frozen) {
            if (!restoreLocked()) return false;
            stopRequested_.store(true, std::memory_order_release);
            retired = std::move(timeoutWorker_);
        } else {
            if (target_->frozen || timeoutWorker_.joinable() ||
                !identityMatches(*target_)) return false;
            const auto state = isFrozen(groupPath);
            if (!state || *state) return false;
            const std::string requested =
                target_->layout == FreezerLayout::CgroupV2 ? "1" : "FROZEN";
            if (!validator_.writeNodeStringWithBackup(
                    target_->controlPath, requested)) return false;
            target_->frozen = true;
            const auto confirmed = isFrozen(groupPath);
            if (!confirmed || !*confirmed) {
                static_cast<void>(restoreLocked());
                return false;
            }
            target_->frozen = true;
            deadline_ = std::chrono::steady_clock::now() +
                        std::chrono::seconds(10);
            try {
                stopRequested_.store(false, std::memory_order_release);
                timeoutWorker_ = std::thread([this] { timeoutLoop(); });
            } catch (...) {
                stopRequested_.store(true, std::memory_order_release);
                static_cast<void>(restoreLocked());
                return false;
            }
        }
    }

    if (retired.joinable()) retired.join();
    return true;
}

bool CgroupFreezerDriver::restore() noexcept {
    std::lock_guard lifecycle(lifecycleMutex_);
    stopRequested_.store(true, std::memory_order_release);
    if (timeoutWorker_.joinable()) timeoutWorker_.join();
    std::lock_guard guard(mutex_);
    return restoreLocked();
}

bool CgroupFreezerDriver::recoverPending() noexcept {
    return validator_.recoverPendingBackups();
}

}
