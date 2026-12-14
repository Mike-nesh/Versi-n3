#include "subsystems/14_kernel_daemon/KernelSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include <unistd.h>

#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <sys/utsname.h>
#include <utility>

namespace gb::subsystems {
namespace {

std::optional<bool> readBinaryFlag(
    core::NodeSafetyValidator& validator, const char* path) {
    std::int64_t raw{};
    if (!validator.readNodeInt64(path, raw) || (raw != 0 && raw != 1))
        return std::nullopt;
    return raw == 1;
}

bool safeRelease(std::string_view release) noexcept {
    if (release.empty() || release.size() > 128) return false;
    for (const unsigned char c : release)
        if (c < 33 || c > 126) return false;
    return true;
}

std::optional<std::pair<std::uint32_t, bool>> exposedModuleEntries() {
    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir("/sys/module"), &::closedir);
    if (!dir) return std::nullopt;
    constexpr std::uint32_t kBudget = 4096;
    std::uint32_t count = 0;
    bool truncated = false;
    while (const auto* entry = ::readdir(dir.get())) {
        const std::string_view name(entry->d_name);
        if (name == "." || name == "..") continue;
        if (count == kBudget) {
            truncated = true;
            break;
        }
        ++count;
    }
    return std::pair{count, truncated};
}

std::optional<KernelObservation> inspectKernel(
    core::NodeSafetyValidator& validator) {
    KernelObservation reading;
    struct utsname kernel {};
    if (::uname(&kernel) == 0 &&
        safeRelease(kernel.release)) {
        reading.release = kernel.release;
    }
    reading.schedAutogroup = readBinaryFlag(
        validator, "/proc/sys/kernel/sched_autogroup_enabled");
    reading.schedChildRunsFirst = readBinaryFlag(
        validator, "/proc/sys/kernel/sched_child_runs_first");
    reading.moduleLoadingDisabled = readBinaryFlag(
        validator, "/proc/sys/kernel/modules_disabled");

    reading.moduleListReadable = validator.canRead("/proc/modules");
    if (auto entries = exposedModuleEntries()) {
        reading.exposedModuleDirectories = entries->first;
        reading.modulesTruncated = entries->second;
    }

    if (reading.release.empty() && !reading.schedAutogroup &&
        !reading.schedChildRunsFirst && !reading.moduleLoadingDisabled &&
        !reading.exposedModuleDirectories && !reading.moduleListReadable.value_or(false))
        return std::nullopt;
    return reading;
}

std::string stateOf(std::optional<bool> value) {
    return !value ? "unknown" : (*value ? "true" : "false");
}

}

KernelSubsystem::KernelSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId KernelSubsystem::id() const noexcept {
    return core::SubsystemId::Kernel;
}

std::string_view KernelSubsystem::name() const noexcept {
    return "read_only_kernel";
}

bool KernelSubsystem::acceptable(const KernelObservation& reading) const {
    return (reading.release.empty() || safeRelease(reading.release)) &&
           (!reading.exposedModuleDirectories ||
            *reading.exposedModuleDirectories <= 4096);
}

bool KernelSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    kernelDriver_ = std::make_unique<gamebooster::native::ModuleSyscallLoader>(validator);
    if (!sampler_) sampler_ = [&validator] {
        return inspectKernel(validator);
    };
    return initializeSampledLocked();
}

void KernelSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    static_cast<void>(restoreAppliedLocked());
    state_ = core::SubsystemState::Stopped;
}

bool KernelSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || !validator_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        return replyRestoredLocked(reply);
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) {
        const auto pairs = core::SafeStringOps::parseKeyValues(payload);
        const auto node = core::SafeStringOps::valueOf(pairs, "node");
        if (node.empty()) return false;
        const auto status = validator_->probeNode(node);
        const auto flag = [](bool value) { return value ? "1" : "0"; };
        return replyText(reply, std::string("exists=") + flag(status.exists) +
            ";readable=" + flag(status.readable) +
            ";writable=" + flag(status.writable));
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning) ||
        ::geteuid() != 0 || !kernelDriver_) {
        return false;
    }
    std::size_t applied = 0;
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "sched_autogroup") {
            if (validator_->writeBacked(
                    appliedNodes_, "/proc/sys/kernel/sched_autogroup_enabled", value)) {
                ++applied;
            }
        } else if (key == "sched_child_runs_first") {
            if (validator_->writeBacked(
                    appliedNodes_, "/proc/sys/kernel/sched_child_runs_first", value)) {
                ++applied;
            }
        } else if (key == "printk" || key == "panic") {
            const std::string path = "/proc/sys/kernel/" + std::string(key);
            if (validator_->writeBacked(appliedNodes_, path, value)) ++applied;
        }
    }
    if (applied == 0) return false;
    const std::string text = "applied=" + std::to_string(applied);
    reply.assign(text.begin(), text.end());
    return true;
}

core::SubsystemDiagnostics KernelSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kSampleInterval);
    auto diagnostics = sampledHeaderLocked();
    diagnostics.writePermission = ::geteuid() == 0 && validator_ != nullptr &&
        (validator_->canWrite("/proc/sys/kernel/printk") ||
         validator_->canWrite("/proc/sys/kernel/sched_autogroup_enabled"));
    diagnostics.summary = diagnostics.writePermission ? "active; " : "read-only; ";
    if (!observation_) {
        diagnostics.summary += "live=unavailable";
        return diagnostics;
    }
    diagnostics.summary += "kernel_release=" +
        (observation_->release.empty()
            ? std::string("unknown") : observation_->release);
    diagnostics.summary += "; sched_autogroup=" +
        stateOf(observation_->schedAutogroup);
    diagnostics.summary += "; sched_child_runs_first=" +
        stateOf(observation_->schedChildRunsFirst);
    diagnostics.summary += "; modules_disabled=" +
        stateOf(observation_->moduleLoadingDisabled);
    diagnostics.summary += "; proc_modules_readable=" +
        stateOf(observation_->moduleListReadable);
    diagnostics.summary += "; sysfs_module_entries=" +
        (observation_->exposedModuleDirectories
            ? std::to_string(*observation_->exposedModuleDirectories)
            : "unknown");
    diagnostics.summary += "; module_inventory_truncated=" +
        std::string(observation_->modulesTruncated ? "true" : "false");
    return diagnostics;
}

}
