#include "subsystems/10_audio_daemon/domain/FootstepFilterMath.hpp"
#include <algorithm>
#include <cmath>
#include <complex>
#include <numbers>

namespace gamebooster::native {
namespace {

constexpr double kLowerFrequencyHz = 2000.0;
constexpr double kUpperFrequencyHz = 4000.0;
constexpr double kCenterFrequencyHz = 2828.4271247461903;
constexpr double kQualityFactor = kCenterFrequencyHz /
                                  (kUpperFrequencyHz - kLowerFrequencyHz);

bool validCoefficients(const BiquadCoefficients& filter) noexcept {
    return std::isfinite(filter.b0) &&
           std::isfinite(filter.b1) &&
           std::isfinite(filter.b2) &&
           std::isfinite(filter.a1) &&
           std::isfinite(filter.a2);
}

}

bool FootstepFilterMath::validSampleRate(
    std::uint32_t sampleRateHz) noexcept {
    return sampleRateHz >= 16000U &&
           sampleRateHz <= 192000U;
}

std::optional<BiquadCoefficients>
FootstepFilterMath::designBandpass(
    std::uint32_t sampleRateHz) const noexcept {
    if (!validSampleRate(sampleRateHz)) return std::nullopt;
    const double angular = 2.0 * std::numbers::pi *
                           kCenterFrequencyHz /
                           static_cast<double>(sampleRateHz);
    const double sine = std::sin(angular);
    const double cosine = std::cos(angular);
    const double alpha = sine / (2.0 * kQualityFactor);
    const double denominator = 1.0 + alpha;
    if (!std::isfinite(denominator) || denominator <= 0.0)
        return std::nullopt;
    BiquadCoefficients filter;
    filter.b0 = alpha / denominator;
    filter.b1 = 0.0;
    filter.b2 = -alpha / denominator;
    filter.a1 = -2.0 * cosine / denominator;
    filter.a2 = (1.0 - alpha) / denominator;
    return validCoefficients(filter)
        ? std::optional<BiquadCoefficients>(filter)
        : std::nullopt;
}

float FootstepFilterMath::gainForFrequency(
    float frequencyHz) const noexcept {
    if (!std::isfinite(frequencyHz) ||
        frequencyHz < 0.0F || frequencyHz > 24000.0F)
        return 0.0F;
    const auto designed = designBandpass(48000);
    if (!designed) return 0.0F;
    const double radians = 2.0 * std::numbers::pi *
                           static_cast<double>(frequencyHz) / 48000.0;
    const std::complex<double> z1{
        std::cos(radians), -std::sin(radians)};
    const std::complex<double> z2 = z1 * z1;
    const auto numerator = designed->b0 +
        designed->b1 * z1 + designed->b2 * z2;
    const auto denominator = 1.0 +
        designed->a1 * z1 + designed->a2 * z2;
    const double amplitude = std::abs(denominator) > 1e-12
        ? std::abs(numerator / denominator) : 0.0;
    return std::isfinite(amplitude) ?
        static_cast<float>(std::clamp(amplitude, 0.0, 1.0)) : 0.0F;
}

bool FootstepFilterMath::filterInterleaved(
    std::span<float> frames,
    std::size_t channels,
    std::span<BiquadChannelState> states,
    const BiquadCoefficients& filter) const noexcept {
    if (channels == 0 || channels > 8 ||
        frames.size() % channels != 0 ||
        states.size() != channels ||
        !validCoefficients(filter)) return false;
    for (const float sample : frames)
        if (!std::isfinite(sample) || std::abs(sample) > 1.0F)
            return false;
    for (const auto& state : states)
        if (!std::isfinite(state.delayOne) ||
            !std::isfinite(state.delayTwo)) return false;

    for (std::size_t index = 0; index < frames.size(); ++index) {
        auto& state = states[index % channels];
        const double input = static_cast<double>(frames[index]);
        const double output = filter.b0 * input + state.delayOne;
        const double nextOne = filter.b1 * input -
                               filter.a1 * output + state.delayTwo;
        const double nextTwo = filter.b2 * input -
                               filter.a2 * output;
        if (!std::isfinite(output) || !std::isfinite(nextOne) ||
            !std::isfinite(nextTwo)) return false;
        state.delayOne = nextOne;
        state.delayTwo = nextTwo;
        frames[index] = static_cast<float>(
            std::clamp(output, -1.0, 1.0));
    }
    return true;
}

}
