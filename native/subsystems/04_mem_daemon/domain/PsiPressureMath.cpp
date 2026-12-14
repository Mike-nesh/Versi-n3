#include "subsystems/04_mem_daemon/domain/PsiPressureMath.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdlib>
#include <string>

namespace gamebooster::native {
namespace {

bool parseFraction(std::string_view text, double& result) {
    if (text.empty() || text.size() > 24) return false;
    const std::string copy(text);
    char* end = nullptr;
    errno = 0;
    const double parsed = std::strtod(copy.c_str(), &end);
    if (errno != 0 || end != copy.c_str() + copy.size() ||
        !std::isfinite(parsed) || parsed < 0.0 || parsed > 100.0) return false;
    result = parsed;
    return true;
}

std::optional<PsiWindow> parseWindow(std::string_view line) {
    PsiWindow result;
    bool found10 = false;
    bool found60 = false;
    bool found300 = false;
    bool foundTotal = false;
    for (const auto field : gb::core::SafeStringOps::split(line, ' ')) {
        const auto equal = field.find('=');
        if (equal == std::string_view::npos) continue;
        const auto name = field.substr(0, equal);
        const auto value = field.substr(equal + 1);
        if (name == "avg10") {
            if (found10 || !parseFraction(value, result.average10)) return std::nullopt;
            found10 = true;
        } else if (name == "avg60") {
            if (found60 || !parseFraction(value, result.average60)) return std::nullopt;
            found60 = true;
        } else if (name == "avg300") {
            if (found300 || !parseFraction(value, result.average300)) return std::nullopt;
            found300 = true;
        } else if (name == "total") {
            if (foundTotal || !gb::core::SafeStringOps::parseUnsigned(
                                  value, result.totalMicroseconds)) return std::nullopt;
            foundTotal = true;
        }
    }
    if (!found10 || !found60 || !found300 || !foundTotal) return std::nullopt;
    return result;
}

}

double PsiPressureMath::meanPressure(
    const std::vector<double>& recentSamples) const noexcept {
    if (recentSamples.empty()) return 0.0;
    double total = 0.0;
    for (const double value : recentSamples) {
        if (!std::isfinite(value) || value < 0.0 || value > 100.0) return 0.0;
        total += value;
    }
    return total / static_cast<double>(recentSamples.size());
}

std::optional<PsiMemorySample> PsiPressureMath::parsePsi(
    std::string_view source) const {
    PsiMemorySample sample;
    for (const auto line : gb::core::SafeStringOps::split(source, '\n')) {
        const auto trimmed = gb::core::SafeStringOps::trim(line);
        if (trimmed.starts_with("some ")) {
            if (sample.some) return std::nullopt;
            sample.some = parseWindow(trimmed.substr(5));
            if (!sample.some) return std::nullopt;
        } else if (trimmed.starts_with("full ")) {
            if (sample.full) return std::nullopt;
            sample.full = parseWindow(trimmed.substr(5));
            if (!sample.full) return std::nullopt;
        }
    }
    if (!sample.some && !sample.full) return std::nullopt;
    return sample;
}

MemoryPressureEstimate PsiPressureMath::estimate(
    const std::optional<PsiMemorySample>& sample,
    std::uint64_t availableKb, std::uint64_t totalKb) const noexcept {
    MemoryPressureEstimate result;
    if (totalKb == 0 || availableKb > totalKb) return result;
    result.availableRatio = static_cast<double>(availableKb) /
                            static_cast<double>(totalKb);
    result.psiAvailable = sample && (sample->some || sample->full);
    result.fallbackUsed = !result.psiAvailable;
    result.recentStallPercent = sample
        ? sample->full ? sample->full->average10 :
          sample->some ? sample->some->average10 : 0.0 : 0.0;
    const double some = sample && sample->some ? sample->some->average10 : 0.0;
    const double full = sample && sample->full ? sample->full->average10 : 0.0;
    if (result.availableRatio < 0.04 || full >= 12.0 || some >= 40.0)
        result.level = MemoryPressureLevel::Critical;
    else if (result.availableRatio < 0.08 || full >= 5.0 || some >= 20.0)
        result.level = MemoryPressureLevel::High;
    else if (result.availableRatio < 0.16 || full >= 1.0 || some >= 8.0)
        result.level = MemoryPressureLevel::Elevated;
    else
        result.level = MemoryPressureLevel::Normal;
    return result;
}

double PsiPressureMath::pressureTrend(
    const std::vector<double>& recentSamples) const noexcept {
    if (recentSamples.size() < 2) return 0.0;
    for (const double value : recentSamples) {
        if (!std::isfinite(value) || value < 0.0 || value > 100.0) return 0.0;
    }
    return recentSamples.back() - recentSamples.front();
}

}
