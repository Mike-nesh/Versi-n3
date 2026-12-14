#pragma once

#include <cstdint>
#include <span>
#include <optional>

namespace gamebooster::native {

struct FramePacingStatistics {
    std::int64_t targetIntervalNanoseconds{};
    double measuredFramesPerSecond{};
    double meanFrameTimeMilliseconds{};
    double jitterMilliseconds{};
    double ninetyFifthPercentileMilliseconds{};
    std::uint32_t lateFrames{};
    std::uint32_t droppedFrameEstimate{};
};

class FramePacingMath final {
public:
    [[nodiscard]] std::int64_t frameIntervalNanoseconds(
        double refreshRateHz) const noexcept;

    [[nodiscard]] std::optional<FramePacingStatistics> calculate(
        std::span<const std::int64_t> presentationTimesNanoseconds,
        double targetRefreshRateHz) const;

    [[nodiscard]] static bool validRefreshRate(
        double refreshRateHz) noexcept;
};

}
