#pragma once

#include <cstdint>
#include <mutex>
#include <string>
#include <string_view>

namespace gamebooster::native {

class UinputInjector final {
public:
    UinputInjector() = default;
    ~UinputInjector();
    UinputInjector(const UinputInjector&) = delete;
    UinputInjector& operator=(const UinputInjector&) = delete;

    [[nodiscard]] bool startSession(
        std::string devicePath, std::uint32_t width,
        std::uint32_t height);

    [[nodiscard]] bool injectTouch(
        std::string_view devicePath, float x,
        float y, bool pressed) const;

    [[nodiscard]] bool active() const noexcept;
    void stopSession() noexcept;

private:
    [[nodiscard]] static bool emitEvent(
        int descriptor, std::uint16_t type,
        std::uint16_t code, std::int32_t value) noexcept;

    mutable std::mutex mutex_;
    int descriptor_{-1};
    std::string devicePath_;
    std::uint32_t width_{};
    std::uint32_t height_{};
    mutable bool pressed_{false};
};

}
