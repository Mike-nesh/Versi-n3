#pragma once

#include "subsystems/07_input_daemon/domain/GamepadAxisFilter.hpp"

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string_view>
#include <thread>
#include <vector>

struct input_event;

namespace gamebooster::native {

struct GamepadFilterStats {
    bool active{};
    std::uint64_t forwarded{};
    std::uint64_t adjusted{};
};

// Aplica la zona muerta a un mando fisico: toma el dispositivo en exclusiva
// (EVIOCGRAB), crea un mando virtual uinput identico (mismos ids, teclas y
// ejes) y le reenvia cada evento con los sticks ya filtrados. Las apps solo
// ven el mando virtual. Limitaciones: no reenvia vibracion (EV_FF) y, mientras
// dura, el mando fisico no entrega eventos a nadie mas.
class GamepadDeadZoneFilter final {
public:
    GamepadDeadZoneFilter() = default;
    ~GamepadDeadZoneFilter();
    GamepadDeadZoneFilter(const GamepadDeadZoneFilter&) = delete;
    GamepadDeadZoneFilter& operator=(const GamepadDeadZoneFilter&) = delete;

    [[nodiscard]] bool start(std::string_view devicePath, float deadZone);
    void stop() noexcept;
    [[nodiscard]] GamepadFilterStats stats() const noexcept;

    // Cuerpo del hilo, separado del hardware para poder probarlo con tuberias.
    // resync, si existe, devuelve el estado completo del mando tras un
    // SYN_DROPPED del kernel.
    using Resync = std::function<void(std::vector<input_event>&)>;
    static void forward(
        int inputFd, int outputFd, const GamepadAxisFilter& filter,
        const std::atomic<bool>& stopRequested,
        std::atomic<std::uint64_t>& forwarded,
        std::atomic<std::uint64_t>& adjusted,
        const Resync& resync) noexcept;

private:
    void cleanupLocked() noexcept;

    mutable std::mutex mutex_;
    int inputFd_{-1};
    int outputFd_{-1};
    std::thread worker_;
    std::unique_ptr<GamepadAxisFilter> filter_;
    std::atomic<bool> stopRequested_{false};
    std::atomic<bool> running_{false};
    std::atomic<std::uint64_t> forwarded_{0};
    std::atomic<std::uint64_t> adjusted_{0};
};

}
