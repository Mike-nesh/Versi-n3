#include "subsystems/02_io_daemon/domain/IoQueuePolicy.hpp"
#include <algorithm>
#include <array>
#include <utility>

namespace gamebooster::native {

bool IoQueuePolicy::validName(std::string_view name) noexcept {
    if (name.empty() || name.size() > 32) return false;
    return std::all_of(name.begin(), name.end(), [](unsigned char value) {
        return (value >= 'a' && value <= 'z') ||
               (value >= 'A' && value <= 'Z') ||
               (value >= '0' && value <= '9') ||
               value == '-' || value == '_';
    });
}

bool IoQueuePolicy::safeReadAhead(std::uint32_t value) noexcept {
    return value >= 16 && value <= 1024 && value % 4 == 0;
}

bool IoQueuePolicy::isSupported(
    std::string_view scheduler,
    const std::vector<std::string>& available) const noexcept {
    return validName(scheduler) &&
           std::any_of(available.begin(), available.end(),
                       [scheduler](const std::string& candidate) {
                           return candidate == scheduler;
                       });
}

std::optional<IoQueueDecision> IoQueuePolicy::recommend(
    gb::core::PerformanceProfile profile,
    std::string_view current,
    const std::vector<std::string>& available,
    bool rotational,
    std::uint32_t originalReadAheadKb,
    bool thermalLimited) const {
    if (!safeReadAhead(originalReadAheadKb) ||
        !isSupported(current, available)) return std::nullopt;

    constexpr std::array<std::string_view, 4> flashPreference{
        "none", "mq-deadline", "kyber", "noop"};
    constexpr std::array<std::string_view, 4> rotationalPreference{
        "mq-deadline", "bfq", "kyber", "none"};
    const auto& preferred = rotational ? rotationalPreference : flashPreference;
    std::string selected(current);
    if (!thermalLimited && profile != gb::core::PerformanceProfile::Balanced &&
        profile != gb::core::PerformanceProfile::ThermalSaver) {
        for (const auto candidate : preferred) {
            if (isSupported(candidate, available)) {
                selected = candidate;
                break;
            }
        }
    }
    std::uint32_t readAhead = originalReadAheadKb;
    if (!thermalLimited && profile == gb::core::PerformanceProfile::Performance &&
        !rotational) readAhead = std::clamp(originalReadAheadKb, 64U, 256U);
    if (thermalLimited || profile == gb::core::PerformanceProfile::ThermalSaver)
        readAhead = std::min(originalReadAheadKb, 128U);
    const bool change = selected != current;
    return IoQueueDecision{std::move(selected), readAhead, change};
}

}
