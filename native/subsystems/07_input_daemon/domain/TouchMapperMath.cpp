#include "subsystems/07_input_daemon/domain/TouchMapperMath.hpp"
#include <algorithm>
#include <cmath>

namespace gamebooster::native {

float TouchMapperMath::normalize(
    float rawCoordinate, float minimum, float maximum) const noexcept {
    if (!std::isfinite(rawCoordinate) || !std::isfinite(minimum) ||
        !std::isfinite(maximum) || maximum <= minimum) return 0.0F;
    return std::clamp((rawCoordinate - minimum) /
                      (maximum - minimum), 0.0F, 1.0F);
}

bool TouchMapperMath::validRange(const TouchRange& range) const noexcept {
    return std::isfinite(range.minimumX) &&
           std::isfinite(range.maximumX) &&
           std::isfinite(range.minimumY) &&
           std::isfinite(range.maximumY) &&
           range.maximumX > range.minimumX &&
           range.maximumY > range.minimumY &&
           (range.rotationDegrees == 0 ||
            range.rotationDegrees == 90 ||
            range.rotationDegrees == 180 ||
            range.rotationDegrees == 270);
}

std::optional<NormalizedTouch> TouchMapperMath::map(
    float rawX, float rawY, const TouchRange& range) const noexcept {
    if (!validRange(range) || !std::isfinite(rawX) ||
        !std::isfinite(rawY)) return std::nullopt;
    float x = normalize(rawX, range.minimumX, range.maximumX);
    float y = normalize(rawY, range.minimumY, range.maximumY);
    if (range.invertX) x = 1.0F - x;
    if (range.invertY) y = 1.0F - y;
    switch (range.rotationDegrees) {
        case 90: return NormalizedTouch{1.0F - y, x};
        case 180: return NormalizedTouch{1.0F - x, 1.0F - y};
        case 270: return NormalizedTouch{y, 1.0F - x};
        default: return NormalizedTouch{x, y};
    }
}

float TouchMapperMath::applyAxisDeadZone(
    float input, float deadZone) const noexcept {
    if (!std::isfinite(input) || !std::isfinite(deadZone) ||
        deadZone < 0.0F || deadZone >= 1.0F) return 0.0F;
    const float limited = std::clamp(input, -1.0F, 1.0F);
    const float magnitude = std::abs(limited);
    if (magnitude <= deadZone) return 0.0F;
    const float scaled = (magnitude - deadZone) / (1.0F - deadZone);
    return std::copysign(std::min(scaled, 1.0F), limited);
}

}
