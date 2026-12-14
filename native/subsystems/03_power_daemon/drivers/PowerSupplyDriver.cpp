#include "subsystems/03_power_daemon/drivers/PowerSupplyDriver.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <array>
#include <cstdint>
#include <string>
#include <utility>

namespace gamebooster::native {
namespace {

std::string nodePath(std::string_view supply, std::string_view attribute) {
    return "/sys/class/power_supply/" + std::string(supply) +
           "/" + std::string(attribute);
}

}

PowerSupplyDriver::PowerSupplyDriver(
    gb::core::NodeSafetyValidator& validator) noexcept
    : validator_(validator) {}

std::optional<std::string> PowerSupplyDriver::readText(
    std::string_view node) const {
    std::string result;
    if (!validator_.readNodeString(node, result) || result.empty())
        return std::nullopt;
    return result;
}

std::optional<std::int64_t> PowerSupplyDriver::readInt(
    std::string_view node) const {
    std::int64_t value{};
    if (!validator_.readNodeInt64(node, value)) return std::nullopt;
    return value;
}

std::optional<std::int64_t> PowerSupplyDriver::readCurrentLimitMicroamps(
    std::string_view node) const {
    if (!BypassRules::validPowerNode(node)) return std::nullopt;
    const auto value = readInt(node);
    if (!value || *value < 0 || *value > 20000000) return std::nullopt;
    return value;
}

std::optional<ChargingSafetySample> PowerSupplyDriver::readSafetySample() const {
    const auto percentage = readInt(nodePath("battery", "capacity"));
    const auto temperature = readInt(nodePath("battery", "temp"));
    const auto voltage = readInt(nodePath("battery", "voltage_now"));
    if (!percentage || !temperature || !voltage ||
        *percentage < 0 || *percentage > 100 ||
        *temperature < -200 || *temperature > 1500 ||
        *voltage < 1000000 || *voltage > 6000000) return std::nullopt;

    ChargingSafetySample sample;
    sample.batteryPercent = static_cast<std::int32_t>(*percentage);
    sample.temperatureDeciC = static_cast<std::int32_t>(*temperature);
    sample.voltageMicrovolts = *voltage;
    sample.thermalEmergency = *temperature >= 400;

    constexpr std::array<std::string_view, 5> chargers{
        "usb", "ac", "wireless", "dc", "main"};
    bool chargerKnown = false;
    for (const auto supply : chargers) {
        const auto online = readInt(nodePath(supply, "online"));
        if (!online) continue;
        if (*online != 0 && *online != 1) return std::nullopt;
        chargerKnown = true;
        sample.chargerOnline = sample.chargerOnline || *online == 1;
    }
    if (!chargerKnown) {
        const auto status = readText(nodePath("battery", "status"));
        if (!status) return std::nullopt;
        sample.chargerOnline = *status == "Charging" || *status == "Full";
    }
    return sample;
}

}
