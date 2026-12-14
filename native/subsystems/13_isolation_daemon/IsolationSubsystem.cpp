#include "core/SafeStringOps.hpp"
#include "subsystems/13_isolation_daemon/drivers/NamespaceIsolator.hpp"
#include "subsystems/13_isolation_daemon/IsolationSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"

#include <array>
#include <cstdint>
#include <optional>
#include <string>
#include <unistd.h>
#include <utility>

namespace gb::subsystems {
namespace {

bool selfNamespaceVisible(const char* path) noexcept {
    std::array<char, 128> target{};
    const auto length = ::readlink(path, target.data(), target.size());
    return length > 0 &&
           static_cast<std::size_t>(length) < target.size();
}

std::optional<IsolationInventory> inspectSelfNamespaces(
    core::NodeSafetyValidator& validator) {
    IsolationInventory report;
    report.selfMountNamespaceVisible =
        selfNamespaceVisible("/proc/self/ns/mnt");
    report.selfPidNamespaceVisible =
        selfNamespaceVisible("/proc/self/ns/pid");
    report.selfUserNamespaceVisible =
        selfNamespaceVisible("/proc/self/ns/user");
    report.selfUidMappingReadable = validator.canRead(
        "/proc/self/uid_map");
    if (!report.selfMountNamespaceVisible &&
        !report.selfPidNamespaceVisible &&
        !report.selfUserNamespaceVisible) return std::nullopt;
    return report;
}

}

IsolationSubsystem::IsolationSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId IsolationSubsystem::id() const noexcept {
    return core::SubsystemId::Isolation;
}

std::string_view IsolationSubsystem::name() const noexcept {
    return "passive_self_namespace_inventory";
}

bool IsolationSubsystem::acceptable(const IsolationInventory& reading) const {
    return reading.selfMountNamespaceVisible ||
           reading.selfPidNamespaceVisible ||
           reading.selfUserNamespaceVisible;
}

bool IsolationSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard lock(mutex_);
    if (!canInitializeLocked()) return false;
    cloaker_ = std::make_unique<gamebooster::native::ProcessCloaker>();
    if (!sampler_) sampler_ = [&validator] {
        return inspectSelfNamespaces(validator);
    };
    return initializeSampledLocked();
}

void IsolationSubsystem::stop() noexcept {
    std::lock_guard lock(mutex_);
    if (cloaker_) static_cast<void>(cloaker_->restoreLocalProtection());
    state_ = core::SubsystemState::Stopped;
}

void IsolationSubsystem::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::lock_guard lock(mutex_);
    if (!initialized_ || !cloaker_) return;
    if (session.active) {
        static_cast<void>(cloaker_->beginLocalProtection());
    } else {
        static_cast<void>(cloaker_->restoreLocalProtection());
    }
}

bool IsolationSubsystem::handleCommand(
    std::uint16_t operation, std::span<const std::uint8_t> request,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard lock(mutex_);
    if (!initialized_ || !cloaker_) return false;
    if (operation == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) {
        const auto pairs = core::SafeStringOps::parseKeyValues(request);
        if (core::SafeStringOps::valueOf(pairs, "probe") != "namespaces") return false;
        const gamebooster::native::NamespaceIsolator isolator;
        return replyText(reply, isolator.kernelSupportsMountNamespaces()
            ? "mount_namespaces=1" : "mount_namespaces=0");
    }
    if (operation == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        const bool ok = cloaker_->restoreLocalProtection();
        const std::string text = ok ? "restored=1" : "restored=0";
        reply.assign(text.begin(), text.end());
        return ok;
    }
    if (operation == static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning)) {
        const bool ok = cloaker_->beginLocalProtection();
        const std::string text = ok ? "applied=1" : "applied=0";
        reply.assign(text.begin(), text.end());
        return ok;
    }
    return false;
}

core::SubsystemDiagnostics IsolationSubsystem::diagnostics() const {
    std::lock_guard lock(mutex_);
    auto report = sampledHeaderLocked();
    report.writePermission = cloaker_ && cloaker_->protectionActive();
    report.summary = std::string(report.writePermission ? "protected; " : "read-only; ");
    if (!observation_) {
        report.summary += "self_namespace_inventory=unavailable";
        return report;
    }
    report.summary += "self_mount_namespace_visible=" +
        std::string(observation_->selfMountNamespaceVisible ? "true" : "false");
    report.summary += "; self_pid_namespace_visible=" +
        std::string(observation_->selfPidNamespaceVisible ? "true" : "false");
    report.summary += "; self_user_namespace_visible=" +
        std::string(observation_->selfUserNamespaceVisible ? "true" : "false");
    report.summary += "; self_uid_map_readable=" +
        std::string(observation_->selfUidMappingReadable ? "true" : "false");
    return report;
}

}
