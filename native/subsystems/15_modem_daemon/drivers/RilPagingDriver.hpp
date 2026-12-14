#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

enum class CellularAccessTechnology : std::uint8_t {
    Unknown,
    SecondGeneration,
    ThirdGeneration,
    FourthGeneration,
    FifthGeneration
};

struct CellularInterfaceSnapshot {
    std::string interfaceName;
    std::uint32_t interfaceIndex{};
    std::uint32_t mtu{};
    bool operational{};
    std::optional<std::uint64_t> receivedBytes;
    std::optional<std::uint64_t> transmittedBytes;
};

struct RadioStatusSnapshot {
    std::uint32_t androidApi{};
    CellularAccessTechnology accessTechnology{
        CellularAccessTechnology::Unknown};
    std::string reportedNetworkType;
    std::optional<bool> simReady;
    std::optional<bool> roaming;
    bool radioPropertiesAvailable{};
    bool vendorPagingControlAvailable{};
    std::vector<CellularInterfaceSnapshot> interfaces;
};

struct RadioLatencyRecommendation {
    bool preferStableWifi{};
    bool cellularLinkDetected{};
    bool cellularDataMayBeMetered{};
    bool modemSettingsChangeRequired{};
};

class RilPagingDriver final {
public:
    [[nodiscard]] RadioStatusSnapshot inspectRadio() const;

    [[nodiscard]] std::vector<CellularInterfaceSnapshot>
    discoverMobileInterfaces(
        std::size_t maximumInterfaces = 16) const;

    [[nodiscard]] RadioLatencyRecommendation recommend(
        const RadioStatusSnapshot& snapshot) const noexcept;

    [[nodiscard]] static bool validMobileInterface(
        std::string_view interfaceName) noexcept;

private:
    [[nodiscard]] static std::optional<std::string> readProperty(
        std::string_view name);

    [[nodiscard]] static std::optional<std::uint64_t> readSysfsUnsigned(
        std::string_view path);

    [[nodiscard]] static CellularAccessTechnology classifyTechnology(
        std::string_view networkType);
};

}
