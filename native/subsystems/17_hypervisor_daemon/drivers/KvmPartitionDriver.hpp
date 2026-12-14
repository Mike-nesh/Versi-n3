#pragma once

#include <cstdint>
#include <optional>
#include <string>

namespace gamebooster::native {

struct KvmDeviceCapability {
    bool nodePresent{};
    bool readable{};
    bool apiCompatible{};
    std::optional<std::int32_t> apiVersion;
    std::optional<std::int32_t> supportedVcpuCount;
    std::optional<bool> userMemorySupported;
    std::int32_t systemError{};
    std::string devicePath{"/dev/kvm"};
};

class KvmPartitionDriver final {
public:
    [[nodiscard]] KvmDeviceCapability inspect() const noexcept;

    [[nodiscard]] bool supported() const noexcept;

    [[nodiscard]] std::optional<std::uint32_t>
    recommendedVcpuCount(
        std::uint32_t physicalCpuCount) const noexcept;

    [[nodiscard]] static bool validDevicePath(
        const std::string& path) noexcept;
};

}
