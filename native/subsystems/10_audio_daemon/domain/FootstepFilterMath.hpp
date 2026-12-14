#pragma once

#include <cstddef>
#include <cstdint>
#include <optional>
#include <span>

namespace gamebooster::native {

struct BiquadCoefficients {
    double b0{};
    double b1{};
    double b2{};
    double a1{};
    double a2{};
};

struct BiquadChannelState {
    double delayOne{};
    double delayTwo{};
};

class FootstepFilterMath final {
public:
    [[nodiscard]] float gainForFrequency(
        float frequencyHz) const noexcept;

    [[nodiscard]] std::optional<BiquadCoefficients> designBandpass(
        std::uint32_t sampleRateHz) const noexcept;

    [[nodiscard]] bool filterInterleaved(
        std::span<float> frames,
        std::size_t channels,
        std::span<BiquadChannelState> channelState,
        const BiquadCoefficients& filter) const noexcept;

    [[nodiscard]] static bool validSampleRate(
        std::uint32_t sampleRateHz) noexcept;
};

}
