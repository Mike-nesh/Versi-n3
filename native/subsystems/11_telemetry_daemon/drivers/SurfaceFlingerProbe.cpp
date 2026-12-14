#include "subsystems/11_telemetry_daemon/drivers/SurfaceFlingerProbe.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <cctype>
#include <cstdint>
#include <limits>
#include <sstream>
#include <string>
#include <utility>

namespace gamebooster::native {

bool SurfaceFlingerProbe::validLayer(
    std::string_view layerName) noexcept {
    if (layerName.empty() || layerName.size() > 128)
        return false;
    return std::all_of(layerName.begin(), layerName.end(),
        [](unsigned char character) {
            return character >= 32 && character <= 126 &&
                   character != '\\';
        });
}

bool SurfaceFlingerProbe::ingestPresentations(
    std::string_view layerName,
    std::span<const std::int64_t> values) {
    if (!validLayer(layerName) || values.empty() ||
        values.size() > 256) return false;
    for (std::size_t index = 0; index < values.size(); ++index) {
        if (values[index] <= 0 ||
            (index != 0 && values[index] <= values[index - 1]))
            return false;
    }
    std::lock_guard guard(mutex_);
    const std::string key(layerName);
    if (!frames_.contains(key) && frames_.size() >= 8)
        return false;
    auto& buffer = frames_[key];
    for (auto value : values) {
        if (!buffer.empty() && value <= buffer.back()) {
            buffer.clear();
        }
        buffer.push_back(value);
        while (buffer.size() > 128) buffer.pop_front();
    }
    return true;
}

bool SurfaceFlingerProbe::ingestLatencyDump(
    std::string_view layerName,
    std::string_view latencyOutput) {
    if (!validLayer(layerName) || latencyOutput.empty() ||
        latencyOutput.size() > 32768) return false;
    std::vector<std::int64_t> times;
    std::istringstream stream{std::string(latencyOutput)};
    std::string line;
    bool headerProcessed = false;
    while (std::getline(stream, line)) {
        const auto view = gb::core::SafeStringOps::trim(line);
        if (view.empty()) continue;
        std::istringstream columns{std::string(view)};
        std::string first, second, third, extra;
        if (!(columns >> first)) return false;
        if (!headerProcessed) {
            headerProcessed = true;
            std::uint64_t refresh{};
            if (!gb::core::SafeStringOps::parseUnsigned(first, refresh) ||
                refresh < 1000000 || refresh > 100000000)
                return false;
            if (columns >> extra) return false;
            continue;
        }
        if (!(columns >> second >> third) || (columns >> extra))
            return false;
        std::uint64_t desired{}, actual{}, ready{};
        if (!gb::core::SafeStringOps::parseUnsigned(first, desired) ||
            !gb::core::SafeStringOps::parseUnsigned(second, actual) ||
            !gb::core::SafeStringOps::parseUnsigned(third, ready))
            return false;
        if (actual == 0 ||
            actual >= static_cast<std::uint64_t>(
                std::numeric_limits<std::int64_t>::max())) continue;
        if (!times.empty() && actual <= static_cast<std::uint64_t>(times.back()))
            return false;
        times.push_back(static_cast<std::int64_t>(actual));
        if (times.size() > 256) return false;
    }
    if (times.size() < 2) return false;
    return ingestPresentations(layerName, times);
}

bool SurfaceFlingerProbe::recordPresentation(
    std::string_view layerName,
    std::int64_t presentationNanoseconds) {
    return ingestPresentations(
        layerName,
        std::span<const std::int64_t>(
            &presentationNanoseconds, 1));
}

std::optional<SurfaceFrameMetrics> SurfaceFlingerProbe::metrics(
    std::string_view layerName) const {
    if (!validLayer(layerName)) return std::nullopt;
    std::lock_guard guard(mutex_);
    const auto it = frames_.find(std::string(layerName));
    if (it == frames_.end() || it->second.size() < 2)
        return std::nullopt;

    const auto& frames = it->second;
    double accumulated = 0.0;
    double largest = 0.0;
    for (std::size_t index = 1; index < frames.size(); ++index) {
        const std::int64_t delta = frames[index] - frames[index - 1];
        if (delta <= 0 || delta > 10000000000LL) return std::nullopt;
        const double millis = static_cast<double>(delta) / 1e6;
        accumulated += millis;
        largest = std::max(largest, millis);
    }

    const auto count = static_cast<std::uint32_t>(frames.size() - 1);
    const auto mean = accumulated / static_cast<double>(count);
    SurfaceFrameMetrics result;
    result.layerName = std::string(layerName);
    result.sampleCount = count;
    result.latestFrameDurationMs =
        static_cast<double>(frames.back() - frames[frames.size() - 2]) / 1e6;
    result.averageFrameDurationMs = mean;
    result.approximateFps = 1000.0 / mean;
    result.maximumFrameDurationMs = largest;
    return result;
}

std::optional<double> SurfaceFlingerProbe::latestFrameDurationMillis(
    std::string_view layerName) const {
    const auto reading = metrics(layerName);
    return reading ? std::optional<double>(
        reading->latestFrameDurationMs) : std::nullopt;
}

std::vector<std::int64_t> SurfaceFlingerProbe::presentationTimes(
    std::string_view layerName) const {
    std::lock_guard guard(mutex_);
    const auto found = frames_.find(std::string(layerName));
    if (found == frames_.end()) return {};
    return {found->second.begin(), found->second.end()};
}

void SurfaceFlingerProbe::forgetLayer(
    std::string_view layerName) noexcept {
    std::lock_guard guard(mutex_);
    frames_.erase(std::string(layerName));
}

void SurfaceFlingerProbe::clear() noexcept {
    std::lock_guard guard(mutex_);
    frames_.clear();
}

}
