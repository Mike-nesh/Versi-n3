#pragma once

#include "core/ISubsystem.hpp"
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace gamebooster::native {

struct ZramRecommendation {
    std::string preferredAlgorithm;
    std::int32_t swappiness{};
    std::int32_t pageCluster{};
    bool algorithmChangeAllowed{};
    bool sizeChangeAllowed{};
};

class ZramSwapPolicy final {
public:
    [[nodiscard]] bool canResize(
        std::uint64_t currentBytes,
        std::uint64_t requestedBytes,
        bool swapActive) const noexcept;

    [[nodiscard]] bool canChangeAlgorithm(
        std::string_view current,
        std::string_view requested,
        bool swapActive,
        std::uint64_t currentBytes) const noexcept;

    [[nodiscard]] std::optional<ZramRecommendation> recommend(
        gb::core::MemoryTier tier,
        std::string_view currentAlgorithm,
        const std::vector<std::string>& supportedAlgorithms,
        std::uint64_t currentBytes,
        bool swapActive,
        bool memoryPressureHigh) const;

    [[nodiscard]] static bool validAlgorithm(
        std::string_view algorithm) noexcept;
};

}
