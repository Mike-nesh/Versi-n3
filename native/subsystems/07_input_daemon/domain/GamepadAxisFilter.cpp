#include "subsystems/07_input_daemon/domain/GamepadAxisFilter.hpp"
#include "subsystems/07_input_daemon/domain/TouchMapperMath.hpp"
#include <algorithm>
#include <cmath>

namespace gamebooster::native {
namespace {

constexpr std::uint16_t kAbsRz = 5;   // ABS_X=0 ABS_Y=1 ABS_Z=2 ABS_RX=3 ABS_RY=4 ABS_RZ=5
constexpr std::int64_t kMinimumSpan = 16;
constexpr double kRestTolerance = 0.25;   // reposo a <25 % del semirrango del centro

}

GamepadAxisFilter::GamepadAxisFilter(float deadZone) noexcept
    : deadZone_(deadZone) {}

bool GamepadAxisFilter::validDeadZone(float deadZone) noexcept {
    return std::isfinite(deadZone) && deadZone > 0.0F && deadZone <= 0.5F;
}

bool GamepadAxisFilter::stickCandidate(std::uint16_t code) noexcept {
    return code <= kAbsRz;
}

bool GamepadAxisFilter::addAxis(
    std::uint16_t code, std::int32_t minimum, std::int32_t maximum,
    std::int32_t restValue) noexcept {
    if (!stickCandidate(code) || !validDeadZone(deadZone_)) return false;
    const auto span = static_cast<std::int64_t>(maximum) - minimum;
    if (span < kMinimumSpan) return false;
    // El reposo real es un entero: en -32768..32767 es 0 (no -0.5) y en
    // 0..255 es 128 (no 127.5). Sin este redondeo el stick centrado se
    // reportaria desviado una unidad.
    const double center = std::ceil(
        (static_cast<double>(minimum) + static_cast<double>(maximum)) / 2.0);
    const double half = static_cast<double>(span) / 2.0;
    // Un stick en reposo esta en el centro; un gatillo, en el minimo.
    if (std::abs(static_cast<double>(restValue) - center) >
        half * kRestTolerance) return false;
    // Cada lado se escala con su propio recorrido: asi el minimo y el maximo
    // del eje se conservan exactos aunque el centro no sea el punto medio.
    axes_[code] = Axis{true, minimum, maximum, center,
                       static_cast<double>(maximum) - center,
                       center - static_cast<double>(minimum)};
    return true;
}

bool GamepadAxisFilter::filters(std::uint16_t code) const noexcept {
    return stickCandidate(code) && axes_[code].enabled;
}

std::int32_t GamepadAxisFilter::apply(
    std::uint16_t code, std::int32_t value) const noexcept {
    if (!filters(code)) return value;
    const Axis& axis = axes_[code];
    const double delta = static_cast<double>(value) - axis.center;
    const double range = delta >= 0.0 ? axis.positiveRange : axis.negativeRange;
    const auto normalized = static_cast<float>(
        std::clamp(delta / range, -1.0, 1.0));
    const TouchMapperMath math;
    const double adjusted = math.applyAxisDeadZone(normalized, deadZone_);
    const double raw = axis.center + adjusted *
        (adjusted >= 0.0 ? axis.positiveRange : axis.negativeRange);
    return static_cast<std::int32_t>(std::clamp(
        std::lround(raw),
        static_cast<long>(axis.minimum), static_cast<long>(axis.maximum)));
}

}
