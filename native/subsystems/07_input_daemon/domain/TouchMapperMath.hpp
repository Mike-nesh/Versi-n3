#pragma once

#include <cstdint>
#include <optional>

namespace gamebooster::native {

struct TouchRange {
    float minimumX{};
    float maximumX{};
    float minimumY{};
    float maximumY{};
    bool invertX{};
    bool invertY{};
    std::uint16_t rotationDegrees{};
};

struct NormalizedTouch {
    float x{};
    float y{};
};

class TouchMapperMath final {
public:
    [[nodiscard]] float normalize(
        float rawCoordinate, float minimum, float maximum) const noexcept;

    [[nodiscard]] std::optional<NormalizedTouch> map(
        float rawX, float rawY, const TouchRange& range) const noexcept;

    [[nodiscard]] float applyAxisDeadZone(
        float input, float deadZone) const noexcept;

    [[nodiscard]] bool validRange(const TouchRange& range) const noexcept;
};

}
