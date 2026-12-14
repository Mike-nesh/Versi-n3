#include "subsystems/17_hypervisor_daemon/drivers/KvmPartitionDriver.hpp"
#include <thread>
#include "subsystems/17_hypervisor_daemon/HypervisorSubsystem.hpp"

#include <optional>
#include <string>
#include <utility>

namespace gb::subsystems {
namespace {

std::optional<HypervisorInventory> inventoryFromTopology(
    const core::HardwareTopologySnapshot& topology) {
    HypervisorInventory reading;
    for (const auto& node : topology.securityDevices) {
        if (node.kind != core::SecurityDeviceKind::Kvm) continue;

        reading.kvmCharNodePresent = true;
        reading.osReadPermissionHint = node.readable;
        break;
    }
    if (!reading.kvmCharNodePresent) return std::nullopt;
    return reading;
}

}

HypervisorSubsystem::HypervisorSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId HypervisorSubsystem::id() const noexcept {
    return core::SubsystemId::Hypervisor;
}

std::string_view HypervisorSubsystem::name() const noexcept {
    return "passive_kvm_node_inventory";
}

bool HypervisorSubsystem::acceptable(const HypervisorInventory& reading) const {
    return reading.kvmCharNodePresent;
}

bool HypervisorSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(validator);
    std::lock_guard lock(mutex_);
    if (!sampler_) sampler_ = inventoryFromTopology;
    return initializeSampledLocked(topology);
}

core::SubsystemDiagnostics HypervisorSubsystem::diagnostics() const {
    std::lock_guard lock(mutex_);
    auto report = sampledHeaderLocked();
    report.summary =
        "read-only; snapshot_only=true; "
        "vm_creation_authorized=false; ";
    if (!observation_) {
        report.summary += "device_inventory=unavailable";
        return report;
    }
    report.summary += "kvm_character_node_present=" +
        std::string(observation_->kvmCharNodePresent ? "true" : "false");
    report.summary += "; access_R_OK_hint=" +
        std::string(observation_->osReadPermissionHint ? "true" : "false");
    const gamebooster::native::KvmPartitionDriver driver;
    const auto vcpus = driver.recommendedVcpuCount(
        std::thread::hardware_concurrency());
    report.summary += "; recommended_vcpus=" +
        (vcpus ? std::to_string(*vcpus) : std::string("unavailable"));
    return report;
}

}
