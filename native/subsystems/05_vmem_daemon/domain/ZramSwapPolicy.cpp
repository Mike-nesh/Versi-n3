#include "subsystems/05_vmem_daemon/domain/ZramSwapPolicy.hpp"
#include <algorithm>
#include <array>
#include <utility>

namespace gamebooster::native {

bool ZramSwapPolicy::validAlgorithm(
    std::string_view algorithm) noexcept {
    if (algorithm.empty() || algorithm.size() > 24) return false;
    return std::all_of(
        algorithm.begin(), algorithm.end(), [](unsigned char value) {
            return (value >= 'a' && value <= 'z') ||
                   (value >= '0' && value <= '9') ||
                   value == '-' || value == '_';
        });
}

bool ZramSwapPolicy::canResize(
    std::uint64_t currentBytes,
    std::uint64_t requestedBytes,
    bool swapActive) const noexcept {
    static_cast<void>(swapActive);
    return requestedBytes == currentBytes;
}

bool ZramSwapPolicy::canChangeAlgorithm(
    std::string_view current,
    std::string_view requested,
    bool swapActive,
    std::uint64_t currentBytes) const noexcept {
    static_cast<void>(swapActive);
    static_cast<void>(currentBytes);
    return validAlgorithm(current) && current == requested;
}

std::optional<ZramRecommendation> ZramSwapPolicy::recommend(
    gb::core::MemoryTier tier,
    std::string_view currentAlgorithm,
    const std::vector<std::string>& supportedAlgorithms,
    std::uint64_t currentBytes,
    bool swapActive,
    bool memoryPressureHigh) const {
    if (!validAlgorithm(currentAlgorithm)) return std::nullopt;
    const auto foundCurrent = std::find(
        supportedAlgorithms.begin(), supportedAlgorithms.end(),
        currentAlgorithm);
    if (foundCurrent == supportedAlgorithms.end()) return std::nullopt;

    constexpr std::array<std::string_view, 4> throughput{
        "lz4", "lzo-rle", "lzo", "zstd"};
    constexpr std::array<std::string_view, 4> compression{
        "zstd", "lz4", "lzo-rle", "lzo"};
    const auto& priority = tier == gb::core::MemoryTier::High
        ? compression : throughput;

    std::string preferred(currentAlgorithm);
    for (const auto candidate : priority) {
        if (std::find(supportedAlgorithms.begin(), supportedAlgorithms.end(),
                      candidate) != supportedAlgorithms.end()) {
            preferred = candidate;
            break;
        }
    }

    std::int32_t swappiness = 60;
    std::int32_t pageCluster = 0;
    if (tier == gb::core::MemoryTier::Low) swappiness = 80;
    if (tier == gb::core::MemoryTier::High) swappiness = 40;
    if (memoryPressureHigh) swappiness = std::min(100, swappiness + 10);

    ZramRecommendation result;
    result.preferredAlgorithm = std::move(preferred);
    result.swappiness = swappiness;
    result.pageCluster = pageCluster;
    result.algorithmChangeAllowed = canChangeAlgorithm(
        currentAlgorithm, result.preferredAlgorithm, swapActive, currentBytes);
    result.sizeChangeAllowed = false;
    return result;
}

}
