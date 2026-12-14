#include "subsystems/16_tee_daemon/drivers/TeeClientDriver.hpp"
#include "subsystems/16_tee_daemon/TeeSubsystem.hpp"

#include <cstdint>
#include <optional>
#include <string>
#include <utility>

namespace gb::subsystems {
namespace {

constexpr std::uint32_t kInventoryBudget = 64;

std::optional<TeeInventory> inventoryFromTopology(
    const core::HardwareTopologySnapshot& snapshot) {
    TeeInventory reading;
    for (const auto& node : snapshot.securityDevices) {
        if (node.kind == core::SecurityDeviceKind::Tee) {

            if (reading.genericCharNodes == kInventoryBudget)
                return std::nullopt;
            ++reading.genericCharNodes;
        } else if (node.kind == core::SecurityDeviceKind::Qseecom) {
            if (reading.qseecomCharNodes == kInventoryBudget)
                return std::nullopt;
            ++reading.qseecomCharNodes;
        } else {
            continue;
        }
        if (node.readable) ++reading.readPermissionHints;
    }
    if (reading.genericCharNodes == 0 &&
        reading.qseecomCharNodes == 0) return std::nullopt;
    return reading;
}

}

TeeSubsystem::TeeSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId TeeSubsystem::id() const noexcept {
    return core::SubsystemId::TrustedExecution;
}

std::string_view TeeSubsystem::name() const noexcept {
    return "passive_tee_node_inventory";
}

bool TeeSubsystem::acceptable(const TeeInventory& reading) const {
    return (reading.genericCharNodes != 0 || reading.qseecomCharNodes != 0) &&
           reading.genericCharNodes <= kInventoryBudget &&
           reading.qseecomCharNodes <= kInventoryBudget &&
           reading.genericCharNodes + reading.qseecomCharNodes <=
               kInventoryBudget &&
           reading.readPermissionHints <=
               reading.genericCharNodes + reading.qseecomCharNodes;
}

bool TeeSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(validator);
    std::lock_guard lock(mutex_);
    if (!sampler_) sampler_ = inventoryFromTopology;
    return initializeSampledLocked(topology);
}

core::SubsystemDiagnostics TeeSubsystem::diagnostics() const {
    std::lock_guard lock(mutex_);
    auto report = sampledHeaderLocked();
    report.summary =
        "read-only; snapshot_only=true; "
        "secure_operations_authorized=false; ";
    if (!observation_) {
        report.summary += "device_inventory=unavailable";
        return report;
    }
    report.summary += "generic_tee_char_nodes=" +
        std::to_string(observation_->genericCharNodes);
    report.summary += "; qseecom_char_nodes=" +
        std::to_string(observation_->qseecomCharNodes);
    report.summary += "; access_R_OK_hints=" +
        std::to_string(observation_->readPermissionHints);
    const gamebooster::native::TeeClientDriver driver;
    report.summary += std::string("; version_query=") +
        (driver.supportsGenericTeeVersionQuery() ? "supported" : "unsupported");
    return report;
}

}
