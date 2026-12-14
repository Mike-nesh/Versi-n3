#pragma once

#include <cstdint>
#include <optional>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct PsiWindow {
    double average10{};
    double average60{};
    double average300{};
    std::uint64_t totalMicroseconds{};
};

struct PsiMemorySample {
    std::optional<PsiWindow> some;
    std::optional<PsiWindow> full;
};

enum class MemoryPressureLevel : std::uint8_t {
    Unknown,
    Normal,
    Elevated,
    High,
    Critical
};

struct MemoryPressureEstimate {
    MemoryPressureLevel level{MemoryPressureLevel::Unknown};
    double availableRatio{};
    double recentStallPercent{};
    bool psiAvailable{};
    bool fallbackUsed{};
};

class PsiPressureMath final {
public:
    [[nodiscard]] double meanPressure(
        const std::vector<double>& recentSamples) const noexcept;

    [[nodiscard]] std::optional<PsiMemorySample> parsePsi(
        std::string_view source) const;

    [[nodiscard]] MemoryPressureEstimate estimate(
        const std::optional<PsiMemorySample>& sample,
        std::uint64_t availableKb,
        std::uint64_t totalKb) const noexcept;

    [[nodiscard]] double pressureTrend(
        const std::vector<double>& recentSamples) const noexcept;
};

}
