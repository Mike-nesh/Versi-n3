#pragma once

#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

enum class TrustedEnvironmentKind : std::uint8_t {
    GenericTee,
    QualcommQseecom
};

struct TrustedEnvironmentReading {
    std::string devicePath;
    TrustedEnvironmentKind kind{
        TrustedEnvironmentKind::GenericTee};
    bool present{};
    bool readable{};
    bool versionQuerySucceeded{};
    std::optional<std::uint32_t> implementationId;
    std::optional<std::uint32_t> implementationCapabilities;
    std::optional<std::uint32_t> genericCapabilities;
    std::int32_t systemError{};
};

class TeeClientDriver final {
public:
    [[nodiscard]] std::optional<TrustedEnvironmentReading>
    inspectDevice(std::string_view path) const;

    [[nodiscard]] std::vector<TrustedEnvironmentReading>
    discoverDevices() const;

    [[nodiscard]] bool supportsGenericTeeVersionQuery() const;

    [[nodiscard]] static bool validDevicePath(
        std::string_view path) noexcept;
};

}
