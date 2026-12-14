#pragma once

#include "core/ISubsystem.hpp"
#include "core/NodeSafetyValidator.hpp"

#include <chrono>
#include <cstdint>
#include <functional>
#include <limits>
#include <mutex>
#include <optional>
#include <span>
#include <string>
#include <utility>
#include <vector>

namespace gb::core {

inline void incrementSaturating(std::uint64_t& counter) noexcept {
    if (counter != std::numeric_limits<std::uint64_t>::max()) ++counter;
}

class SubsystemBase : public ISubsystem {
public:
    bool start() override {
        std::lock_guard guard(mutex_);
        if (!initialized_ || state_ == SubsystemState::Stopped) return false;
        state_ = SubsystemState::Running;
        return true;
    }

    void stop() noexcept override {
        std::lock_guard guard(mutex_);
        state_ = SubsystemState::Stopped;
    }

    void onSessionUpdated(const SessionTargetContext&) override {}

    bool handleCommand(std::uint16_t, std::span<const std::uint8_t>,
                       std::vector<std::uint8_t>& reply) override {
        reply.clear();
        return false;
    }

protected:
    static bool replyText(std::vector<std::uint8_t>& reply,
                          const std::string& text) {
        reply.assign(text.begin(), text.end());
        return true;
    }

    [[nodiscard]] bool canInitializeLocked() const noexcept {
        return !initialized_ && state_ == SubsystemState::Uninitialized;
    }

    [[nodiscard]] SubsystemDiagnostics diagnosticsHeaderLocked(
        bool supported) const {
        SubsystemDiagnostics report;
        report.id = id();
        report.state = state_;
        report.supported = supported;
        report.writePermission = false;
        report.cycles = cycles_;
        report.errors = errors_;
        return report;
    }

    std::size_t restoreAppliedLocked() noexcept {
        return validator_ ? validator_->restoreTracked(appliedNodes_) : 0;
    }

    bool replyRestoredLocked(std::vector<std::uint8_t>& reply) {
        const std::string text =
            "restored=" + std::to_string(restoreAppliedLocked());
        reply.assign(text.begin(), text.end());
        return true;
    }

    mutable std::mutex mutex_;
    NodeSafetyValidator* validator_{nullptr};
    std::vector<std::string> appliedNodes_;
    SubsystemState state_{SubsystemState::Uninitialized};
    bool initialized_{};
    mutable std::uint64_t cycles_{};
    mutable std::uint64_t errors_{};
};

template <typename Observation, typename... SampleArgs>
class SampledSubsystem : public SubsystemBase {
public:
    using Sampler = std::function<std::optional<Observation>(SampleArgs...)>;

protected:
    explicit SampledSubsystem(Sampler sampler) : sampler_(std::move(sampler)) {}

    [[nodiscard]] virtual bool acceptable(const Observation&) const = 0;

    [[nodiscard]] virtual bool supportedWith(bool hasObservation) const {
        return hasObservation;
    }

    void sampleLocked(std::chrono::steady_clock::time_point now,
                      SampleArgs... args) const {
        sampledAt_ = now;
        incrementSaturating(cycles_);
        try {
            auto reading = sampler_ ? sampler_(args...) : std::nullopt;
            if (!reading || !acceptable(*reading)) {
                observation_.reset();
                incrementSaturating(errors_);
            } else {
                observation_ = std::move(reading);
            }
        } catch (...) {
            observation_.reset();
            incrementSaturating(errors_);
        }
        supported_ = supportedWith(observation_.has_value());
    }

    bool initializeSampledLocked(SampleArgs... args) {
        if (!canInitializeLocked()) return false;
        sampleLocked(std::chrono::steady_clock::now(), args...);
        if (!supported_) {
            state_ = SubsystemState::Degraded;
            return false;
        }
        initialized_ = true;
        state_ = SubsystemState::Initialized;
        return true;
    }

    void resampleIfDueLocked(std::chrono::steady_clock::duration interval,
                             SampleArgs... args) const {
        if (state_ != SubsystemState::Running) return;
        const auto now = std::chrono::steady_clock::now();
        if (now >= sampledAt_ && now - sampledAt_ >= interval)
            sampleLocked(now, args...);
    }

    [[nodiscard]] SubsystemDiagnostics sampledHeaderLocked() const {
        return diagnosticsHeaderLocked(supported_);
    }

    Sampler sampler_;
    mutable bool supported_{};
    mutable std::optional<Observation> observation_;
    mutable std::chrono::steady_clock::time_point sampledAt_{};
};

}
