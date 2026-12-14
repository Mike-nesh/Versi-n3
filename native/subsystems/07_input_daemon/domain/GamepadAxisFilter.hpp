#pragma once

#include <array>
#include <cstdint>

namespace gamebooster::native {

// Aplica TouchMapperMath::applyAxisDeadZone a los ejes de stick de un mando.
// Solo filtra ejes centrados (sticks); gatillos (reposo en el minimo), hats y
// ejes desconocidos pasan sin tocar.
class GamepadAxisFilter final {
public:
    explicit GamepadAxisFilter(float deadZone) noexcept;

    [[nodiscard]] static bool validDeadZone(float deadZone) noexcept;
    [[nodiscard]] static bool stickCandidate(std::uint16_t code) noexcept;

    // Registra un eje. Devuelve true si quedara filtrado.
    bool addAxis(std::uint16_t code, std::int32_t minimum,
                 std::int32_t maximum, std::int32_t restValue) noexcept;

    [[nodiscard]] bool filters(std::uint16_t code) const noexcept;
    [[nodiscard]] std::int32_t apply(
        std::uint16_t code, std::int32_t value) const noexcept;

private:
    struct Axis {
        bool enabled{};
        std::int32_t minimum{};
        std::int32_t maximum{};
        double center{};
        double positiveRange{};   // maximo - centro
        double negativeRange{};   // centro - minimo
    };
    static constexpr std::size_t kStickAxes = 6;  // ABS_X..ABS_RZ

    float deadZone_;
    std::array<Axis, kStickAxes> axes_{};
};

}
