#pragma once

#include <chrono>
#include <cstdint>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct PhysicalInputEvent {
    std::uint16_t type{};
    std::uint16_t code{};
    std::int32_t value{};
    std::int64_t seconds{};
    std::int64_t microseconds{};
};

struct InputDeviceCapabilities {
    std::string path;
    std::string deviceName;
    bool hasKeys{};
    bool hasRelativeAxes{};
    bool hasAbsoluteAxes{};
    bool supportsGamepad{};
    bool supportsMouse{};
};

class EvdevReader final {
public:
    EvdevReader() = default;
    ~EvdevReader();
    EvdevReader(const EvdevReader&) = delete;
    EvdevReader& operator=(const EvdevReader&) = delete;

    [[nodiscard]] static bool validDevicePath(
        std::string_view path) noexcept;

    [[nodiscard]] std::optional<InputDeviceCapabilities> inspect(
        std::string_view devicePath) const;

    [[nodiscard]] bool openSession(std::string devicePath);
    [[nodiscard]] std::optional<PhysicalInputEvent> readNext(
        std::chrono::milliseconds timeout);
    [[nodiscard]] std::optional<std::vector<std::uint8_t>> readEvent(
        std::string_view devicePath) const;
    void closeSession() noexcept;

private:
    [[nodiscard]] static bool readKernelEvent(
        int fd, PhysicalInputEvent& event,
        std::chrono::milliseconds timeout) noexcept;

    mutable std::mutex mutex_;
    int descriptor_{-1};
    std::string selectedPath_;
};

}
