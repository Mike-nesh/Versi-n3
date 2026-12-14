#pragma once

#include <cstdint>
#include <string_view>

namespace gamebooster::native {

struct ChargingSafetySample {
    std::int32_t batteryPercent{-1};
    std::int32_t temperatureDeciC{-1};
    std::int64_t voltageMicrovolts{-1};
    bool chargerOnline{};
    bool thermalEmergency{};
};

class BypassRules final {
public:
    [[nodiscard]] bool allowsBypass(
        std::string_view verifiedModel,
        std::string_view verifiedNode) const noexcept;

    [[nodiscard]] bool permitsCurrentReduction(
        const ChargingSafetySample& sample,
        std::int64_t currentMicroamps,
        std::int64_t requestedMicroamps) const noexcept;

    [[nodiscard]] bool chargingSafe(
        const ChargingSafetySample& sample) const noexcept;

    [[nodiscard]] static bool validPowerNode(
        std::string_view node) noexcept;
};

}
