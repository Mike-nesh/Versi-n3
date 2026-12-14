#include "subsystems/08_gfx_daemon/domain/FramePacingMath.hpp"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>
#include <vector>

namespace gamebooster::native {

bool FramePacingMath::validRefreshRate(
    double refreshRateHz) noexcept {
    return std::isfinite(refreshRateHz) &&
           refreshRateHz >= 24.0 && refreshRateHz <= 240.0;
}

std::int64_t FramePacingMath::frameIntervalNanoseconds(
    double refreshRateHz) const noexcept {
    if (!validRefreshRate(refreshRateHz)) return 0;
    return static_cast<std::int64_t>(
        std::llround(1000000000.0 / refreshRateHz));
}

std::optional<FramePacingStatistics> FramePacingMath::calculate(
    std::span<const std::int64_t> presentationTimesNanoseconds,
    double targetRefreshRateHz) const {
    const auto expected = frameIntervalNanoseconds(targetRefreshRateHz);
    if (expected <= 0 || presentationTimesNanoseconds.size() < 3 ||
        presentationTimesNanoseconds.size() > 4096) return std::nullopt;

    std::vector<double> durations;
    durations.reserve(presentationTimesNanoseconds.size() - 1);
    std::uint64_t dropped = 0;
    std::uint32_t late = 0;
    std::int64_t previous = presentationTimesNanoseconds.front();
    if (previous < 0) return std::nullopt;

    for (std::size_t index = 1;
         index < presentationTimesNanoseconds.size(); ++index) {
        const auto current = presentationTimesNanoseconds[index];
        if (current <= previous) return std::nullopt;
        const auto delta = current - previous;
        if (delta > 10000000000LL) return std::nullopt;
        if (static_cast<double>(delta) >
            static_cast<double>(expected) * 1.5) ++late;
        const std::uint64_t intervals = static_cast<std::uint64_t>(
            std::llround(static_cast<double>(delta) /
                         static_cast<double>(expected)));
        if (intervals > 1) dropped += intervals - 1;
        durations.push_back(static_cast<double>(delta) / 1000000.0);
        previous = current;
    }
    if (dropped > std::numeric_limits<std::uint32_t>::max())
        return std::nullopt;

    double total = 0.0;
    for (const double duration : durations) total += duration;
    const double mean = total / static_cast<double>(durations.size());
    double variance = 0.0;
    for (const double duration : durations) {
        const double deviation = duration - mean;
        variance += deviation * deviation;
    }
    variance /= static_cast<double>(durations.size());
    std::sort(durations.begin(), durations.end());
    const auto percentileIndex = static_cast<std::size_t>(
        std::ceil(durations.size() * 0.95)) - 1;

    FramePacingStatistics result;
    result.targetIntervalNanoseconds = expected;
    result.meanFrameTimeMilliseconds = mean;
    result.measuredFramesPerSecond = 1000.0 / mean;
    result.jitterMilliseconds = std::sqrt(variance);
    result.ninetyFifthPercentileMilliseconds =
        durations[percentileIndex];
    result.lateFrames = late;
    result.droppedFrameEstimate = static_cast<std::uint32_t>(dropped);
    return result;
}

}
