#pragma once

#include <cstdint>
#include <deque>
#include <mutex>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace gamebooster::native {

struct SurfaceFrameMetrics {
    std::string layerName;
    std::uint32_t sampleCount{};
    double latestFrameDurationMs{};
    double averageFrameDurationMs{};
    double approximateFps{};
    double maximumFrameDurationMs{};
};

class SurfaceFlingerProbe final {
public:
    [[nodiscard]] bool ingestLatencyDump(
        std::string_view layerName,
        std::string_view latencyOutput);

    [[nodiscard]] bool recordPresentation(
        std::string_view layerName,
        std::int64_t presentationNanoseconds);

    [[nodiscard]] std::optional<double> latestFrameDurationMillis(
        std::string_view layerName) const;

    [[nodiscard]] std::optional<SurfaceFrameMetrics> metrics(
        std::string_view layerName) const;

    [[nodiscard]] std::vector<std::int64_t> presentationTimes(
        std::string_view layerName) const;

    void forgetLayer(std::string_view layerName) noexcept;
    void clear() noexcept;

private:
    [[nodiscard]] static bool validLayer(
        std::string_view layerName) noexcept;

    [[nodiscard]] bool ingestPresentations(
        std::string_view layerName,
        std::span<const std::int64_t> values);

    mutable std::mutex mutex_;
    std::unordered_map<std::string, std::deque<std::int64_t>> frames_;
};

}
