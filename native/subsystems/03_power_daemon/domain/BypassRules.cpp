#include "subsystems/03_power_daemon/domain/BypassRules.hpp"
#include <algorithm>
#include <array>
#include <string_view>

namespace gamebooster::native {

bool BypassRules::validPowerNode(std::string_view node) noexcept {
    constexpr std::string_view prefix{"/sys/class/power_supply/"};
    if (!node.starts_with(prefix) || node.size() > 180 ||
        node.find("..") != std::string_view::npos ||
        node.find("//") != std::string_view::npos) return false;
    const std::string_view relative = node.substr(prefix.size());
    const auto separator = relative.find('/');
    if (separator == std::string_view::npos || separator == 0 ||
        separator >= relative.size() - 1) return false;
    const std::string_view name = relative.substr(0, separator);
    const std::string_view file = relative.substr(separator + 1);
    if (file != "input_current_limit" && file != "current_max" &&
        file != "constant_charge_current_max" &&
        file != "constant_charge_current") return false;
    return std::all_of(name.begin(), name.end(), [](unsigned char value) {
        return (value >= 'a' && value <= 'z') ||
               (value >= 'A' && value <= 'Z') ||
               (value >= '0' && value <= '9') ||
               value == '-' || value == '_';
    });
}

bool BypassRules::allowsBypass(
    std::string_view verifiedModel,
    std::string_view verifiedNode) const noexcept {
    return !verifiedModel.empty() &&
        (verifiedNode == "/sys/class/power_supply/battery/battery_charging_enabled" ||
         verifiedNode == "/sys/class/power_supply/battery/charging_enabled");
}

bool BypassRules::chargingSafe(
    const ChargingSafetySample& sample) const noexcept {
    return sample.chargerOnline && !sample.thermalEmergency &&
           sample.batteryPercent >= 10 && sample.batteryPercent <= 90 &&
           sample.temperatureDeciC >= 100 &&
           sample.temperatureDeciC <= 380 &&
           sample.voltageMicrovolts >= 3000000 &&
           sample.voltageMicrovolts <= 4400000;
}

bool BypassRules::permitsCurrentReduction(
    const ChargingSafetySample& sample,
    std::int64_t currentMicroamps,
    std::int64_t requestedMicroamps) const noexcept {
    return chargingSafe(sample) &&
           currentMicroamps >= 100000 &&
           currentMicroamps <= 5000000 &&
           requestedMicroamps >= 100000 &&
           requestedMicroamps < currentMicroamps;
}

}
