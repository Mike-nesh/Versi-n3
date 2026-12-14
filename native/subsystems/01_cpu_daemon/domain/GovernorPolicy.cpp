#include "subsystems/01_cpu_daemon/domain/GovernorPolicy.hpp"
#include <algorithm>
#include <array>

namespace gamebooster::native {

bool GovernorPolicy::validName(std::string_view name) noexcept {
    if (name.empty() || name.size() > 32) return false;
    return std::all_of(name.begin(), name.end(), [](unsigned char value) {
        return (value >= 'a' && value <= 'z') ||
               (value >= 'A' && value <= 'Z') ||
               (value >= '0' && value <= '9') ||
               value == '_' || value == '-';
    });
}

bool GovernorPolicy::isSupported(
    std::string_view governor,
    const std::vector<std::string>& available) const noexcept {
    return validName(governor) &&
           std::any_of(available.begin(), available.end(),
                       [governor](const std::string& candidate) {
                           return candidate == governor;
                       });
}

std::optional<GovernorDecision> GovernorPolicy::recommend(
    gb::core::PerformanceProfile profile,
    std::string_view current,
    const std::vector<std::string>& available,
    bool thermalLimited) const {
    if (available.empty()) return std::nullopt;
    constexpr std::array<std::string_view, 5> cooling{
        "powersave", "conservative", "schedutil", "walt", "ondemand"};
    constexpr std::array<std::string_view, 5> balanced{
        "walt", "schedutil", "interactive", "ondemand", "conservative"};
    constexpr std::array<std::string_view, 5> responsive{
        "schedutil", "walt", "interactive", "ondemand", "performance"};
    const auto& candidates = thermalLimited ||
            profile == gb::core::PerformanceProfile::ThermalSaver
        ? cooling
        : profile == gb::core::PerformanceProfile::Performance ||
          profile == gb::core::PerformanceProfile::Extreme
            ? responsive : balanced;
    if (isSupported(current, available) && !thermalLimited &&
        profile == gb::core::PerformanceProfile::Balanced)
        return GovernorDecision{std::string(current), false, false};
    for (const auto candidate : candidates) {
        if (isSupported(candidate, available))
            return GovernorDecision{
                std::string(candidate), current != candidate, thermalLimited};
    }
    if (isSupported(current, available))
        return GovernorDecision{std::string(current), false, thermalLimited};
    return std::nullopt;
}

}
