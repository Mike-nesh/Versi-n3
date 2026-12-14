#include "subsystems/12_adaptive_daemon/drivers/NnapiRuntimeDriver.hpp"
#include "subsystems/12_adaptive_daemon/AdaptiveSubsystem.hpp"

#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace gb::subsystems {
namespace {

bool validThermalZone(std::string_view name) noexcept {
    constexpr std::string_view prefix{"thermal_zone"};
    if (!name.starts_with(prefix)) return false;
    const auto suffix = name.substr(prefix.size());
    if (suffix.empty() || suffix.size() > 10) return false;
    for (const unsigned char digit : suffix)
        if (digit < '0' || digit > '9') return false;
    std::uint64_t id{};
    return core::SafeStringOps::parseUnsigned(suffix, id) &&
           id <= std::numeric_limits<std::uint32_t>::max();
}

std::optional<AdaptiveThermalReading> observeThermal(
    core::NodeSafetyValidator& validator) {
    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir("/sys/class/thermal"), &::closedir);
    if (!dir) return std::nullopt;

    constexpr std::size_t kMaxEntries = 4096;
    constexpr std::size_t kMaxZones = 256;
    std::vector<std::string> candidates;
    std::size_t scanned = 0;
    while (const auto* entry = ::readdir(dir.get())) {
        if (++scanned > kMaxEntries) break;
        const std::string_view name(entry->d_name);
        if (!validThermalZone(name)) continue;
        candidates.emplace_back(name);
        if (candidates.size() >= kMaxZones) break;
    }

    std::sort(candidates.begin(), candidates.end());
    for (const auto& name : candidates) {
        std::int64_t milliCelsius{};
        if (!validator.readNodeInt64(
                "/sys/class/thermal/" + name + "/temp", milliCelsius))
            continue;

        if (milliCelsius < -30000 || milliCelsius > 130000) continue;
        const double celsius = static_cast<double>(milliCelsius) / 1000.0;
        if (!gamebooster::native::ThermalPredictor::validTemperature(celsius))
            continue;
        return AdaptiveThermalReading{name, celsius};
    }
    return std::nullopt;
}

}

AdaptiveSubsystem::AdaptiveSubsystem(Sampler sampler)
    : sampler_(std::move(sampler)) {}

core::SubsystemId AdaptiveSubsystem::id() const noexcept {
    return core::SubsystemId::Adaptive;
}

std::string_view AdaptiveSubsystem::name() const noexcept {
    return "read_only_thermal_trend";
}

bool AdaptiveSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    if (!sampler_) sampler_ = [&validator] {
        return observeThermal(validator);
    };
    sampleLocked(std::chrono::steady_clock::now());
    if (!supported_) {
        state_ = core::SubsystemState::Degraded;
        return false;
    }
    initialized_ = true;
    state_ = core::SubsystemState::Initialized;
    return true;
}

void AdaptiveSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    activeProfile_ = core::PerformanceProfile::Balanced;
    state_ = core::SubsystemState::Stopped;
    history_.clear();
    projection_.reset();
    currentCelsius_.reset();
}

void AdaptiveSubsystem::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::lock_guard guard(mutex_);
    if (!initialized_) return;
    activeProfile_ = session.active ? session.profile : core::PerformanceProfile::Balanced;
    if (state_ == core::SubsystemState::Running) {
        sampleLocked(std::chrono::steady_clock::now());
    }
}

bool AdaptiveSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_) return false;
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::RestoreTuning)) {
        activeProfile_ = core::PerformanceProfile::Balanced;
        const std::string text = "restored=1";
        reply.assign(text.begin(), text.end());
        return true;
    }
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) {
        const auto pairs = core::SafeStringOps::parseKeyValues(payload);
        std::vector<double> temperatures;
        for (const auto item : core::SafeStringOps::split(
                 core::SafeStringOps::valueOf(pairs, "temperatures"), ',')) {
            double value{};
            if (!core::SafeStringOps::parseDecimal(item, value)) return false;
            temperatures.push_back(value);
        }
        const double next = predictor_.estimateNextCelsius(temperatures);
        if (!std::isfinite(next)) return false;
        return replyText(reply, "next_c=" + std::to_string(next));
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::ApplyTuning)) {
        return false;
    }
    for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(payload)) {
        if (key == "profile") {
            std::uint64_t p{};
            if (core::SafeStringOps::parseUnsigned(value, p) && p <= 3) {
                activeProfile_ = static_cast<core::PerformanceProfile>(p);
            }
        }
    }
    sampleLocked(std::chrono::steady_clock::now());
    std::string text = "profile=" + std::to_string(static_cast<unsigned>(activeProfile_));
    if (currentCelsius_) {
        text += ";thermal_c=" + std::to_string(*currentCelsius_);
    }
    if (projection_) {
        text += ";next_c=" + std::to_string(projection_->nextCelsius);
    }
    reply.assign(text.begin(), text.end());
    return true;
}

void AdaptiveSubsystem::sampleLocked(TimePoint now) const {
    sampledAt_ = now;
    core::incrementSaturating(cycles_);
    try {
        const auto reading = sampler_ ? sampler_() : std::nullopt;
        if (!reading || reading->zone.empty() ||
            reading->zone.size() > 128 ||
            !gamebooster::native::ThermalPredictor::validTemperature(
                reading->celsius)) {
            supported_ = false;
            selectedZone_.clear();
            history_.clear();
            projection_.reset();
            currentCelsius_.reset();
            core::incrementSaturating(errors_);
            return;
        }
        if (reading->zone != selectedZone_) {
            selectedZone_ = reading->zone;
            history_.clear();
            projection_.reset();
        }

        if (!history_.empty() &&
            now - history_.back().first > std::chrono::seconds{120}) {
            history_.clear();
            projection_.reset();
        }
        history_.emplace_back(now, reading->celsius);
        if (history_.size() > kHistoryLimit) history_.erase(history_.begin());
        currentCelsius_ = reading->celsius;
        supported_ = true;

        projection_.reset();
        if (history_.size() < 3) return;
        const double elapsed = std::chrono::duration<double>(
            history_.back().first - history_.front().first).count();
        const double step = elapsed /
            static_cast<double>(history_.size() - 1);
        if (!std::isfinite(step) || step < 0.1 || step > 120.0) return;
        std::vector<double> temperatures;
        temperatures.reserve(history_.size());
        for (const auto& [time, celsius] : history_) {
            static_cast<void>(time);
            temperatures.push_back(celsius);
        }
        projection_ = predictor_.predict(
            temperatures, step, static_cast<double>(kSampleInterval.count()));
    } catch (...) {
        supported_ = false;
        selectedZone_.clear();
        history_.clear();
        currentCelsius_.reset();
        projection_.reset();
        core::incrementSaturating(errors_);
    }
}

core::SubsystemDiagnostics AdaptiveSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    if (state_ == core::SubsystemState::Running) {
        const auto now = std::chrono::steady_clock::now();
        if (now >= sampledAt_ && now - sampledAt_ >= kSampleInterval)
            sampleLocked(now);
    }
    auto result = diagnosticsHeaderLocked(supported_);
    result.summary = "read-only; estimator=thermal_linear_trend; ";
    if (!supported_ || !currentCelsius_) {
        result.summary += "live=unavailable";
        return result;
    }
    result.summary += "current_C=" + std::to_string(*currentCelsius_);
    result.summary += "; history_samples=" + std::to_string(history_.size());

    const gamebooster::native::NnapiRuntimeDriver runtime;
    result.summary += std::string("; nnapi=") +
        (runtime.isAvailable() ? "available" : "unavailable");
    if (history_.size() >= 4) {
        std::vector<float> window;
        for (auto it = history_.end() - 4; it != history_.end(); ++it)
            window.push_back(static_cast<float>(it->second));
        if (const auto output = runtime.infer(window); output && !output->empty())
            result.summary += "; nnapi_next_C=" + std::to_string(output->front());
    }

    if (!projection_) {
        result.summary += "; projection=insufficient_history";
        return result;
    }
    result.summary += "; estimated_next_C=" +
                      std::to_string(projection_->nextCelsius);
    result.summary += "; confidence=" +
                      std::to_string(projection_->fitConfidence);
    const char* trend =
        projection_->trend == gamebooster::native::ThermalTrend::Heating
            ? "heating"
            : projection_->trend == gamebooster::native::ThermalTrend::Cooling
              ? "cooling" : "stable";
    result.summary += "; trend=" + std::string(trend);
    return result;
}

}
