#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <span>
#include <vector>

namespace gamebooster::native {

enum class ThermalTrend : std::uint8_t {
    Cooling,
    Stable,
    Heating
};

struct ThermalProjection {
    double nextCelsius{};
    double slopeCelsiusPerSecond{};
    double fitConfidence{};
    double projectedChangeCelsius{};
    ThermalTrend trend{ThermalTrend::Stable};
    std::size_t observations{};
};

class ThermalPredictor final {
public:
    [[nodiscard]] double estimateNextCelsius(
        const std::vector<double>& recentTemperatures) const;

    [[nodiscard]] std::optional<ThermalProjection> predict(
        std::span<const double> recentTemperatures,
        double samplingIntervalSeconds = 5.0,
        double horizonSeconds = 5.0) const noexcept;

    [[nodiscard]] static bool validTemperature(
        double value) noexcept;
};

}
