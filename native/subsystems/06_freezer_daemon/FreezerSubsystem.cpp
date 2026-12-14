#include "subsystems/06_freezer_daemon/FreezerSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"

#include <cstdint>
#include <limits>
#include <optional>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

namespace gb::subsystems {
namespace {

bool realDirectory(const char* path) noexcept {
    struct stat status {};
    return ::lstat(path, &status) == 0 && S_ISDIR(status.st_mode);
}

std::optional<FreezerInventory> inspectFreezer(
    core::NodeSafetyValidator& validator) {
    FreezerInventory sample;
    std::string value;
    sample.v2ControllersReadable = validator.readNodeString(
        "/sys/fs/cgroup/cgroup.controllers", value);
    value.clear();
    sample.v2RootFreezeReadable = validator.readNodeString(
        "/sys/fs/cgroup/cgroup.freeze", value) &&
        (value == "0" || value == "1");
    sample.v1FreezerMountVisible =
        realDirectory("/sys/fs/cgroup/freezer");
    value.clear();
    sample.selfCgroupReadable = validator.readNodeString(
        "/proc/self/cgroup", value);

    if (!sample.v2ControllersReadable && !sample.v2RootFreezeReadable &&
        !sample.v1FreezerMountVisible) return std::nullopt;
    return sample;
}

}

FreezerSubsystem::FreezerSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId FreezerSubsystem::id() const noexcept {
    return core::SubsystemId::Freezer;
}

std::string_view FreezerSubsystem::name() const noexcept {
    return "passive_cgroup_freezer_inventory";
}

bool FreezerSubsystem::acceptable(const FreezerInventory& reading) const {
    return reading.v2ControllersReadable || reading.v2RootFreezeReadable ||
           reading.v1FreezerMountVisible;
}

bool FreezerSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard lock(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    freezerDriver_ = std::make_unique<gamebooster::native::CgroupFreezerDriver>(validator);
    if (::geteuid() == 0) {
        static_cast<void>(freezerDriver_->recoverPending());
    }
    if (!sampler_) sampler_ = [&validator] {
        return inspectFreezer(validator);
    };
    return initializeSampledLocked();
}

void FreezerSubsystem::stop() noexcept {
    std::lock_guard lock(mutex_);
    if (freezerDriver_) static_cast<void>(freezerDriver_->restore());
    state_ = core::SubsystemState::Stopped;
}

void FreezerSubsystem::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::lock_guard lock(mutex_);
    if (!session.active && freezerDriver_) {
        static_cast<void>(freezerDriver_->restore());
    }
}

bool FreezerSubsystem::handleCommand(
    std::uint16_t operation, std::span<const std::uint8_t> request,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard lock(mutex_);
    if (!initialized_ || !freezerDriver_) return false;
    if (operation == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        const bool ok = freezerDriver_->restore();
        const std::string text = ok ? "restored=1" : "restored=0";
        reply.assign(text.begin(), text.end());
        return ok;
    }
    if (operation != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0) {
        return false;
    }
    gamebooster::native::FreezeTargetIdentity identity;
    bool freezeAction = true;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(request)) {
        if (key == "pkg") {
            identity.packageName = std::string(value);
        } else if (key == "pid") {
            std::int64_t p{};
            if (core::SafeStringOps::parseSigned(value, p) && p > 1 && p <= 4194304) {
                identity.processId = static_cast<std::int32_t>(p);
            }
        } else if (key == "uid") {
            std::uint64_t u{};
            if (core::SafeStringOps::parseUnsigned(value, u) && u >= 10000 &&
                u <= 4294967295ULL) {
                identity.processUid = static_cast<std::uint32_t>(u);
            }
        } else if (key == "frozen") {
            freezeAction = value != "0";
        }
    }
    if (identity.packageName.empty() || identity.processId <= 1 ||
        identity.processUid < 10000) {
        return false;
    }
    identity.backgroundConfirmed = true;
    identity.userSelected = true;
    const std::string groupPath = "/sys/fs/cgroup/uid_" +
        std::to_string(identity.processUid) + "/pid_" +
        std::to_string(identity.processId);
    if (!freezeAction) {
        const bool ok = freezerDriver_->restore();
        const std::string text = ok ? "applied=1" : "applied=0";
        reply.assign(text.begin(), text.end());
        return ok;
    }
    if (!freezerDriver_->authorizeTarget(identity, groupPath, {}) ||
        !freezerDriver_->setFrozen(groupPath, true)) {
        return false;
    }
    const std::string text = "applied=1";
    reply.assign(text.begin(), text.end());
    return true;
}

core::SubsystemDiagnostics FreezerSubsystem::diagnostics() const {
    std::lock_guard lock(mutex_);
    auto report = sampledHeaderLocked();
    report.writePermission = ::geteuid() == 0 && observation_ &&
        observation_->v2RootFreezeReadable;
    report.summary = std::string(report.writePermission ? "active; " : "read-only; ");
    if (!observation_) {
        report.summary += "inventory=unavailable";
        return report;
    }
    report.summary += "cgroup_v2_controllers_readable=" +
        std::string(observation_->v2ControllersReadable ? "true" : "false");
    report.summary += "; cgroup_v2_freeze_readable=" +
        std::string(observation_->v2RootFreezeReadable ? "true" : "false");
    report.summary += "; cgroup_v1_freezer_mount=" +
        std::string(observation_->v1FreezerMountVisible ? "true" : "false");
    report.summary += "; self_cgroup_readable=" +
        std::string(observation_->selfCgroupReadable ? "true" : "false");
    return report;
}

}
