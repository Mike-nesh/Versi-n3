#include "subsystems/15_modem_daemon/drivers/RilPagingDriver.hpp"
#include "subsystems/15_modem_daemon/ModemSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"

#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <utility>

namespace gb::subsystems {
namespace {

bool safeName(std::string_view name) noexcept {
    if (name.empty() || name.size() > 128 ||
        name == "." || name == "..") return false;
    for (const unsigned char c : name)
        if (!((c >= 'a' && c <= 'z') ||
              (c >= 'A' && c <= 'Z') ||
              (c >= '0' && c <= '9') ||
              c == '_' || c == '-' || c == '.' || c == ':'))
            return false;
    return true;
}

bool rfkillIndex(std::string_view name) noexcept {
    if (!name.starts_with("rfkill")) return false;
    const auto digits = name.substr(6);
    if (digits.empty() || digits.size() > 10) return false;
    for (const unsigned char digit : digits)
        if (digit < '0' || digit > '9') return false;
    std::uint64_t index{};
    return core::SafeStringOps::parseUnsigned(digits, index) &&
           index <= std::numeric_limits<std::uint32_t>::max();
}

void countWwanNodes(ModemObservation& result) {
    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir("/sys/class/wwan"), &::closedir);
    if (!dir) return;
    constexpr std::size_t kScanBudget = 4096;
    constexpr std::uint32_t kNodeBudget = 128;
    std::size_t scanned = 0;

    while (const auto* item = ::readdir(dir.get())) {
        if (++scanned > kScanBudget ||
            result.wwanClassNodes >= kNodeBudget) {
            result.scanTruncated = true;
            break;
        }
        if (safeName(item->d_name)) ++result.wwanClassNodes;
    }
}

void countWwanRfkill(core::NodeSafetyValidator& validator,
                    ModemObservation& result) {
    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir("/sys/class/rfkill"), &::closedir);
    if (!dir) return;
    constexpr std::size_t kScanBudget = 4096;
    constexpr std::uint32_t kNodeBudget = 128;
    std::size_t scanned = 0;
    std::uint32_t observedNodes = 0;

    while (const auto* item = ::readdir(dir.get())) {
        if (++scanned > kScanBudget ||
            observedNodes >= kNodeBudget) {
            result.scanTruncated = true;
            break;
        }
        if (!rfkillIndex(item->d_name)) continue;
        ++observedNodes;

        std::string type;
        if (!validator.readNodeString(
                "/sys/class/rfkill/" + std::string(item->d_name) + "/type",
                type)) continue;
        ++result.rfkillNodesRead;
        if (type == "wwan") ++result.rfkillWwanNodes;
    }
}

std::optional<ModemObservation> inspectModem(
    core::NodeSafetyValidator& validator) {
    ModemObservation observed;
    countWwanNodes(observed);
    countWwanRfkill(validator, observed);

    if (observed.wwanClassNodes == 0 &&
        observed.rfkillWwanNodes == 0) return std::nullopt;
    return observed;
}

}

ModemSubsystem::ModemSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId ModemSubsystem::id() const noexcept {
    return core::SubsystemId::Modem;
}

std::string_view ModemSubsystem::name() const noexcept {
    return "read_only_wwan_inventory";
}

bool ModemSubsystem::acceptable(const ModemObservation& reading) const {
    return (reading.wwanClassNodes != 0 || reading.rfkillWwanNodes != 0) &&
           reading.wwanClassNodes <= 128 &&
           reading.rfkillNodesRead <= 128 &&
           reading.rfkillWwanNodes <= reading.rfkillNodesRead;
}

bool ModemSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!sampler_) sampler_ = [&validator] {
        return inspectModem(validator);
    };
    return initializeSampledLocked();
}

core::SubsystemDiagnostics ModemSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kSampleInterval);
    auto diagnostics = sampledHeaderLocked();
    diagnostics.summary = "read-only; evidence=kernel_wwan_only; ";
    if (!observation_) {
        diagnostics.summary += "status=unavailable_or_hidden";
        return diagnostics;
    }
    diagnostics.summary += "wwan_class_nodes=" +
        std::to_string(observation_->wwanClassNodes);
    diagnostics.summary += "; rfkill_entries_read=" +
        std::to_string(observation_->rfkillNodesRead);
    diagnostics.summary += "; wwan_rfkill_entries=" +
        std::to_string(observation_->rfkillWwanNodes);
    diagnostics.summary += "; scan_truncated=" +
        std::string(observation_->scanTruncated ? "true" : "false");
    const gamebooster::native::RilPagingDriver driver;
    const auto radio = driver.inspectRadio();
    const auto advice = driver.recommend(radio);
    diagnostics.summary += "; mobile_interfaces=" +
        std::to_string(radio.interfaces.size());
    diagnostics.summary += "; network_type=" +
        (radio.reportedNetworkType.empty()
            ? std::string("unknown") : radio.reportedNetworkType);
    diagnostics.summary += std::string("; prefer_stable_wifi=") +
        (advice.preferStableWifi ? "true" : "false");
    return diagnostics;
}

}
