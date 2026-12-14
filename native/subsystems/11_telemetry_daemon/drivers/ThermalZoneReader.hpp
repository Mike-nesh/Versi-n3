#pragma once

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct ThermalZoneSample {
    std::string zonePath;
    std::string sensorType;
    std::int64_t milliCelsius{};
    std::chrono::steady_clock::time_point capturedAt{};
};

class ThermalZoneReader final {
public:
    [[nodiscard]] std::optional<std::int64_t> readMilliCelsius(
        std::string_view thermalZonePath) const;

    [[nodiscard]] std::optional<ThermalZoneSample> inspect(
        std::string_view thermalZonePath) const;

    [[nodiscard]] std::vector<ThermalZoneSample> sampleAll(
        std::size_t maximumZones = 128) const;

    [[nodiscard]] static bool validZonePath(
        std::string_view thermalZonePath) noexcept;

private:
    [[nodiscard]] static std::optional<std::string> readSmallNode(
        const std::string& path);
};

}
