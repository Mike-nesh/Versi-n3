#pragma once

#include "core/NodeSafetyValidator.hpp"
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct ZramDeviceReading {
    std::string devicePath;
    std::uint64_t disksizeBytes{};
    std::uint64_t originalBytes{};
    std::uint64_t compressedBytes{};
    std::uint64_t usedMemoryBytes{};
    bool memoryStatsAvailable{};
    bool swapActivityKnown{};
    std::string currentAlgorithm;
    std::vector<std::string> availableAlgorithms;
    bool swapActive{};
};

class ZramSysFsDriver final {
public:
    explicit ZramSysFsDriver(gb::core::NodeSafetyValidator& validator) noexcept;

    [[nodiscard]] std::optional<std::uint64_t> readDisksizeBytes(
        std::string_view devicePath) const;

    [[nodiscard]] bool setDisksizeBytes(
        std::string_view devicePath,
        std::uint64_t sizeBytes) const;

    [[nodiscard]] std::optional<ZramDeviceReading> inspectDevice(
        std::string_view devicePath) const;

    [[nodiscard]] bool selectCompressionAlgorithm(
        std::string_view devicePath,
        std::string_view algorithm) const;

    [[nodiscard]] static bool validDevicePath(
        std::string_view path) noexcept;

private:
    [[nodiscard]] bool readBytes(
        std::string_view path, std::uint64_t& value) const;

    gb::core::NodeSafetyValidator& validator_;
};

}
