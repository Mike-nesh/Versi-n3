#include "subsystems/12_adaptive_daemon/domain/ThermalPredictor.hpp"
#include <algorithm>
#include <cmath>
#include <limits>

namespace gamebooster::native {

bool ThermalPredictor::validTemperature(
    double value) noexcept {
    return std::isfinite(value) &&
           value >= -30.0 && value <= 130.0;
}

std::optional<ThermalProjection> ThermalPredictor::predict(
    std::span<const double> temperatures,
    double samplingIntervalSeconds,
    double horizonSeconds) const noexcept {
    if (temperatures.size() < 3 || temperatures.size() > 64 ||
        !std::isfinite(samplingIntervalSeconds) ||
        !std::isfinite(horizonSeconds) ||
        samplingIntervalSeconds < 0.1 ||
        samplingIntervalSeconds > 120.0 ||
        horizonSeconds < 0.1 || horizonSeconds > 120.0)
        return std::nullopt;

    for (const double value : temperatures)
        if (!validTemperature(value)) return std::nullopt;

    const std::size_t count = std::min<std::size_t>(temperatures.size(), 16);
    const std::size_t start = temperatures.size() - count;
    const double n = static_cast<double>(count);
    const double meanX = (n - 1.0) / 2.0;

    double meanY = 0.0;
    for (std::size_t index = start; index < temperatures.size(); ++index)
        meanY += temperatures[index];
    meanY /= n;

    double covariance = 0.0;
    double varianceX = 0.0;
    double varianceY = 0.0;
    for (std::size_t index = 0; index < count; ++index) {
        const double dx = static_cast<double>(index) - meanX;
        const double dy = temperatures[start + index] - meanY;
        covariance += dx * dy;
        varianceX += dx * dx;
        varianceY += dy * dy;
    }
    if (varianceX <= 0.0) return std::nullopt;

    const double slopePerSample = covariance / varianceX;
    const double observedSlope = slopePerSample / samplingIntervalSeconds;
    const double restrictedSlope = std::clamp(
        observedSlope, -0.2, 0.2);
    const double projectedChange = std::clamp(
        restrictedSlope * horizonSeconds, -2.0, 2.0);
    const double recentValue = temperatures.back();

    ThermalProjection result;
    result.nextCelsius = std::clamp(
        recentValue + projectedChange, -30.0, 130.0);
    result.slopeCelsiusPerSecond = restrictedSlope;
    result.projectedChangeCelsius = projectedChange;
    result.fitConfidence = varianceY < 1e-9
        ? 1.0
        : std::clamp(
            covariance * covariance / (varianceX * varianceY),
            0.0, 1.0);
    result.trend = restrictedSlope > 0.005
        ? ThermalTrend::Heating
        : restrictedSlope < -0.005
            ? ThermalTrend::Cooling
            : ThermalTrend::Stable;
    result.observations = count;
    return result;
}

double ThermalPredictor::estimateNextCelsius(
    const std::vector<double>& recentTemperatures) const {
    const auto result = predict(recentTemperatures);
    return result ? result->nextCelsius
                  : std::numeric_limits<double>::quiet_NaN();
}

}
