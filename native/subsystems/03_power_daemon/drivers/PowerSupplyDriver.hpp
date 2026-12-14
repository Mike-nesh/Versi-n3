#pragma once

#include "core/NodeSafetyValidator.hpp"
#include "subsystems/03_power_daemon/domain/BypassRules.hpp"
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct PowerSupplyReading {
    std::string supplyName;
    std::string supplyType;
    bool online{};
    std::optional<std::int64_t> currentLimitMicroamps;
    std::optional<std::int64_t> voltageMicrovolts;
};

class PowerSupplyDriver final {
public:
    explicit PowerSupplyDriver(gb::core::NodeSafetyValidator& validator) noexcept;

    [[nodiscard]] std::optional<std::int64_t> readCurrentLimitMicroamps(
        std::string_view node) const;

    [[nodiscard]] std::optional<ChargingSafetySample> readSafetySample() const;

private:
    [[nodiscard]] std::optional<std::int64_t> readInt(
        std::string_view node) const;
    [[nodiscard]] std::optional<std::string> readText(
        std::string_view node) const;
    gb::core::NodeSafetyValidator& validator_;
    BypassRules rules_;
};

}
