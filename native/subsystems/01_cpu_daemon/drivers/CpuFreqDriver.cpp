#include "subsystems/01_cpu_daemon/drivers/CpuFreqDriver.hpp"
#include "subsystems/01_cpu_daemon/domain/GovernorPolicy.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <cstdint>
#include <limits>
#include <string>
#include <utility>

namespace gamebooster::native {
namespace {

std::string node(std::string_view policyPath, std::string_view name) {
    return gb::core::SafeStringOps::joinPath(policyPath, name);
}

bool readUnsigned(
    gb::core::NodeSafetyValidator& validator,
    std::string_view path,
    std::uint64_t& result) {
    std::string text;
    return validator.readNodeString(path, text) &&
           gb::core::SafeStringOps::parseUnsigned(text, result);
}

std::vector<std::string> readAvailable(
    gb::core::NodeSafetyValidator& validator,
    std::string_view policyPath) {
    std::string text;
    if (!validator.readNodeString(node(policyPath, "scaling_available_governors"), text))
        return {};
    std::replace(text.begin(), text.end(), '\t', ' ');
    std::replace(text.begin(), text.end(), '\n', ' ');
    std::vector<std::string> values;
    for (const auto item : gb::core::SafeStringOps::split(text, ' ')) {
        if (GovernorPolicy::validName(item) &&
            std::find(values.begin(), values.end(), item) == values.end())
            values.emplace_back(item);
    }
    return values;
}

}

CpuFreqDriver::CpuFreqDriver(gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

bool CpuFreqDriver::validPolicyPath(std::string_view path) noexcept {
    constexpr std::string_view prefix{
        "/sys/devices/system/cpu/cpufreq/policy"};
    if (!path.starts_with(prefix)) return false;
    const auto suffix = path.substr(prefix.size());
    return suffix.size() >= 1 && suffix.size() <= 4 &&
           std::all_of(suffix.begin(), suffix.end(), [](unsigned char value) {
               return value >= '0' && value <= '9';
           });
}

std::optional<std::string> CpuFreqDriver::readGovernor(
    std::string_view policyPath) const {
    if (!validPolicyPath(policyPath)) return std::nullopt;
    std::string text;
    if (!validator_.readNodeString(node(policyPath, "scaling_governor"), text) ||
        !GovernorPolicy::validName(text)) return std::nullopt;
    return text;
}

std::optional<CpuPolicyReading> CpuFreqDriver::inspectPolicy(
    std::string_view policyPath) const {
    if (!validPolicyPath(policyPath)) return std::nullopt;
    const auto current = readGovernor(policyPath);
    if (!current) return std::nullopt;
    CpuPolicyReading reading;
    reading.policyPath = std::string(policyPath);
    reading.governor = *current;
    reading.supportedGovernors = readAvailable(validator_, policyPath);
    static_cast<void>(readUnsigned(validator_, node(policyPath, "scaling_cur_freq"),
                                   reading.currentKhz));
    static_cast<void>(readUnsigned(validator_, node(policyPath, "scaling_min_freq"),
                                   reading.scalingMinimumKhz));
    static_cast<void>(readUnsigned(validator_, node(policyPath, "scaling_max_freq"),
                                   reading.scalingMaximumKhz));
    static_cast<void>(readUnsigned(validator_, node(policyPath, "cpuinfo_min_freq"),
                                   reading.hardwareMinimumKhz));
    static_cast<void>(readUnsigned(validator_, node(policyPath, "cpuinfo_max_freq"),
                                   reading.hardwareMaximumKhz));
    return reading;
}

}
