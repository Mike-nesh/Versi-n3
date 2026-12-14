#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct AlsaPcmDeviceInfo {
    std::string devicePath;
    std::uint16_t cardIndex{};
    std::uint16_t pcmIndex{};
    bool playback{};
    bool deviceAccessible{};
    bool streamActive{};
    std::optional<std::uint32_t> activeSampleRateHz;
    std::optional<std::uint32_t> activeChannels;
    std::string activeFormat;
};

class AlsaDirectDriver final {
public:
    [[nodiscard]] std::optional<std::uint32_t> readSampleRate(
        std::string_view devicePath) const;

    [[nodiscard]] bool setSampleRate(
        std::string_view devicePath,
        std::uint32_t sampleRateHz) const;

    [[nodiscard]] std::optional<AlsaPcmDeviceInfo> inspectDevice(
        std::string_view devicePath) const;

    [[nodiscard]] std::vector<AlsaPcmDeviceInfo> discoverDevices(
        std::uint16_t maximumCardIndex = 15,
        std::uint16_t maximumPcmIndex = 15) const;

    [[nodiscard]] static bool validDevicePath(
        std::string_view path) noexcept;

private:
    [[nodiscard]] static bool parseDeviceIndices(
        std::string_view path,
        std::uint16_t& cardIndex,
        std::uint16_t& pcmIndex,
        bool& playback) noexcept;
};

}
