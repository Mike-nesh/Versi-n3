#include "subsystems/05_vmem_daemon/drivers/ZramSysFsDriver.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include "subsystems/05_vmem_daemon/VirtualMemorySubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <utility>

namespace gb::subsystems {
namespace {

bool validZramName(std::string_view name) noexcept {
    if (!name.starts_with("zram")) return false;
    const auto suffix = name.substr(4);
    if (suffix.empty() || suffix.size() > 10) return false;
    for (const unsigned char ch : suffix)
        if (ch < '0' || ch > '9') return false;
    std::uint64_t number{};
    return core::SafeStringOps::parseUnsigned(suffix, number) &&
           number <= std::numeric_limits<std::uint32_t>::max();
}

std::optional<std::uint64_t> readUnsigned(
    core::NodeSafetyValidator& validator, const std::string& path) {
    std::string contents;
    std::uint64_t number{};
    if (!validator.readNodeString(path, contents) ||
        !core::SafeStringOps::parseUnsigned(contents, number))
        return std::nullopt;
    return number;
}

bool isZramSwapPath(std::string_view source) noexcept {
    const auto slash = source.rfind('/');
    return slash != std::string_view::npos &&
           validZramName(source.substr(slash + 1));
}

struct SwapInformation {
    std::uint32_t totalEntries{};
    std::uint32_t zramEntries{};
};

std::optional<SwapInformation> parseSwaps(
    core::NodeSafetyValidator& validator) {
    std::string contents;
    if (!validator.readNodeString("/proc/swaps", contents))
        return std::nullopt;
    std::istringstream stream(contents);
    std::string line;
    SwapInformation result;
    std::size_t scanned = 0;
    constexpr std::size_t kMaxLines = 4096;
    while (std::getline(stream, line)) {
        if (++scanned > kMaxLines) return std::nullopt;
        std::istringstream columns(line);
        std::string name;
        if (!(columns >> name) || name == "Filename") continue;
        if (result.totalEntries ==
            std::numeric_limits<std::uint32_t>::max())
            return std::nullopt;
        ++result.totalEntries;
        if (isZramSwapPath(name)) ++result.zramEntries;
    }
    return result;
}

std::optional<VirtualMemoryObservation> inspectVirtualMemory(
    core::NodeSafetyValidator& validator) {
    VirtualMemoryObservation result;
    const auto swaps = parseSwaps(validator);
    if (swaps) {
        result.activeSwapEntries = swaps->totalEntries;
        result.activeZramSwapEntries = swaps->zramEntries;
    }

    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir("/sys/block"), &::closedir);
    if (dir) {
        std::size_t scanned = 0;
        constexpr std::size_t kScanBudget = 4096;
        constexpr std::uint32_t kDeviceBudget = 64;
        std::uint64_t diskBytes = 0;
        bool anyDiskSizeKnown = false;
        bool overflow = false;

        while (const auto* entry = ::readdir(dir.get())) {
            if (++scanned > kScanBudget ||
                result.detectedZramDevices >= kDeviceBudget) break;
            const std::string_view name(entry->d_name);
            if (!validZramName(name)) continue;
            ++result.detectedZramDevices;
            const auto size = readUnsigned(validator,
                "/sys/block/" + std::string(name) + "/disksize");
            if (!size) continue;
            ++result.readableZramDevices;
            anyDiskSizeKnown = true;
            if (*size > 0) ++result.configuredZramDevices;

            if (diskBytes <= std::numeric_limits<std::uint64_t>::max() - *size)
                diskBytes += *size;
            else
                overflow = true;
        }
        if (anyDiskSizeKnown && !overflow)
            result.configuredZramBytes = diskBytes;
    }

    if (result.readableZramDevices == 0 &&
        (!swaps || swaps->totalEntries == 0)) return std::nullopt;
    return result;
}

}

VirtualMemorySubsystem::VirtualMemorySubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId VirtualMemorySubsystem::id() const noexcept {
    return core::SubsystemId::VirtualMemory;
}

std::string_view VirtualMemorySubsystem::name() const noexcept {
    return "read_only_virtual_memory";
}

bool VirtualMemorySubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    validator_ = &validator;
    if (!sampler_) sampler_ = [&validator] {
        return inspectVirtualMemory(validator);
    };
    return initializeSampledLocked();
}

bool VirtualMemorySubsystem::acceptable(const VirtualMemoryObservation& r) const {
    return r.readableZramDevices <= r.detectedZramDevices &&
           r.configuredZramDevices <= r.readableZramDevices &&
           !(r.activeSwapEntries && r.activeZramSwapEntries &&
             *r.activeZramSwapEntries > *r.activeSwapEntries);
}

bool VirtualMemorySubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || !validator_) return false;
    const bool control = opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Control);
    if (!control && opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) return false;
    const auto pairs = core::SafeStringOps::parseKeyValues(payload);
    const auto device = core::SafeStringOps::valueOf(pairs, "device");
    if (!gamebooster::native::ZramSysFsDriver::validDevicePath(device)) return false;
    const gamebooster::native::ZramSysFsDriver driver(*validator_);
    std::string text;
    std::uint64_t size{};
    const bool hasSize = core::SafeStringOps::parseUnsigned(
        core::SafeStringOps::valueOf(pairs, "size"), size);
    const auto algorithm = core::SafeStringOps::valueOf(pairs, "algorithm");
    if (control) {
        if (hasSize) text += std::string("size_written=") +
            (driver.setDisksizeBytes(device, size) ? "1" : "0") + ";";
        if (!algorithm.empty()) text += std::string("algorithm_written=") +
            (driver.selectCompressionAlgorithm(device, algorithm) ? "1" : "0") + ";";
    } else {
        const auto reading = driver.inspectDevice(device);
        if (!reading) return false;
        if (hasSize) text += std::string("size_in_effect=") +
            (reading->disksizeBytes == size ? "1" : "0") + ";";
        if (!algorithm.empty()) text += std::string("algorithm_in_effect=") +
            (reading->currentAlgorithm == algorithm ? "1" : "0") + ";";
    }
    return !text.empty() && replyText(reply, text);
}

core::SubsystemDiagnostics VirtualMemorySubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kMinimumSampleInterval);
    auto data = sampledHeaderLocked();
    data.summary = "read-only; ";
    if (observation_) {
        data.summary += "zram_detected=" +
            std::to_string(observation_->detectedZramDevices);
        data.summary += "; zram_readable=" +
            std::to_string(observation_->readableZramDevices);
        data.summary += "; zram_configured=" +
            std::to_string(observation_->configuredZramDevices);
        data.summary += "; configured_bytes=" +
            (observation_->configuredZramBytes
                ? std::to_string(*observation_->configuredZramBytes) : "unknown");
        data.summary += "; active_swap_entries=" +
            (observation_->activeSwapEntries
                ? std::to_string(*observation_->activeSwapEntries) : "unknown");
        data.summary += "; active_zram_entries=" +
            (observation_->activeZramSwapEntries
                ? std::to_string(*observation_->activeZramSwapEntries) : "unknown");
    } else {
        data.summary += "live=unavailable";
    }
    return data;
}

}
