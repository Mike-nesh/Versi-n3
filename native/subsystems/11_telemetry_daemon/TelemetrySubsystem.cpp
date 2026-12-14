#include "core/SafeStringOps.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include "subsystems/08_gfx_daemon/domain/FramePacingMath.hpp"
#include <array>
#include <cerrno>
#include <csignal>
#include <fcntl.h>
#include <optional>
#include <poll.h>
#include <sys/wait.h>
#include <unistd.h>
#include "subsystems/11_telemetry_daemon/TelemetrySubsystem.hpp"

#include <algorithm>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <string>
#include <utility>

namespace gb::subsystems {
namespace {

std::optional<std::string> readLatencyDump(const std::string& layer) {
    int channel[2]{-1, -1};
    if (::pipe2(channel, O_CLOEXEC) != 0) return std::nullopt;
    const char* const arguments[] = {
        "/system/bin/dumpsys", "-t", "1", "SurfaceFlinger", "--latency",
        layer.c_str(), nullptr};
    const pid_t child = ::fork();
    if (child == 0) {
        if (::dup2(channel[1], STDOUT_FILENO) >= 0)
            ::execv(arguments[0], const_cast<char* const*>(arguments));
        ::_exit(127);
    }
    ::close(channel[1]);
    if (child < 0) {
        ::close(channel[0]);
        return std::nullopt;
    }
    std::string output;
    std::array<char, 1024> buffer{};
    const auto deadline =
        std::chrono::steady_clock::now() + std::chrono::milliseconds{1500};
    bool complete = false;
    while (output.size() <= 32768 && std::chrono::steady_clock::now() < deadline) {
        pollfd ready{channel[0], POLLIN, 0};
        if (::poll(&ready, 1, 100) <= 0) continue;
        const auto count = ::read(channel[0], buffer.data(), buffer.size());
        if (count <= 0) {
            complete = count == 0;
            break;
        }
        output.append(buffer.data(), static_cast<std::size_t>(count));
    }
    ::close(channel[0]);
    if (!complete) ::kill(child, SIGKILL);
    int status = 0;
    while (::waitpid(child, &status, 0) < 0 && errno == EINTR) {}
    if (!complete || !WIFEXITED(status) || WEXITSTATUS(status) != 0)
        return std::nullopt;
    return output;
}

}

core::SubsystemId TelemetrySubsystem::id() const noexcept {
    return core::SubsystemId::Telemetry;
}

std::string_view TelemetrySubsystem::name() const noexcept {
    return "read_only_telemetry";
}

bool TelemetrySubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {

    static_cast<void>(validator);
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;

    ramKnown_ = topology.ramKnown && topology.totalRamKb != 0;
    totalRamKiB_ = ramKnown_ ? topology.totalRamKb : 0;
    thermalNamespacePresent_ = !topology.thermalZones.empty();
    if (thermalNamespacePresent_) {
        refreshThermalLocked(std::chrono::steady_clock::now());
    }
    supported_ = ramKnown_ || readableSensors_ != 0;
    if (!supported_) {
        state_ = core::SubsystemState::Degraded;
        return false;
    }

    initialized_ = true;
    state_ = core::SubsystemState::Initialized;
    return true;
}

void TelemetrySubsystem::refreshThermalLocked(
    std::chrono::steady_clock::time_point now) const {
    sampledAt_ = now;
    try {
        const auto samples = reader_.sampleAll(kSampleBudget);
        core::incrementSaturating(cycles_);
        readableSensors_ = samples.size();
        hasTemperature_ = !samples.empty();
        firstTemperatureMilliCelsius_ =
            hasTemperature_ ? samples.front().milliCelsius : 0;
        if (samples.empty() && thermalNamespacePresent_)
            core::incrementSaturating(errors_);
    } catch (...) {

        readableSensors_ = 0;
        hasTemperature_ = false;
        firstTemperatureMilliCelsius_ = 0;
        core::incrementSaturating(errors_);
    }
    supported_ = ramKnown_ || readableSensors_ != 0;
}

void TelemetrySubsystem::onSessionUpdated(const core::SessionTargetContext& session) {
    std::lock_guard guard(mutex_);
    if (!session.active) frames_.clear();
}

bool TelemetrySubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_ || opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) return false;
    using core::SafeStringOps;
    const auto pairs = SafeStringOps::parseKeyValues(payload);
    const auto layer = SafeStringOps::valueOf(pairs, "layer");
    if (layer.empty() || layer.size() > 128) return false;
    if (SafeStringOps::valueOf(pairs, "forget") == "1") {
        frames_.forgetLayer(layer);
        return replyText(reply, "forgotten=1");
    }
    if (const auto present = SafeStringOps::valueOf(pairs, "present"); !present.empty()) {
        std::int64_t time{};
        if (!SafeStringOps::parseSigned(present, time)) return false;
        if (!frames_.recordPresentation(layer, time)) return false;
    } else {
        const auto dump = readLatencyDump(std::string(layer));
        if (!dump || !frames_.ingestLatencyDump(layer, *dump))
            return replyText(reply, "frames=unavailable");
    }
    const auto latest = frames_.latestFrameDurationMillis(layer);
    const auto metrics = frames_.metrics(layer);
    if (!latest || !metrics) return replyText(reply, "frames=insufficient");
    std::string text = "latest_ms=" + std::to_string(*latest) +
        ";fps=" + std::to_string(metrics->approximateFps) +
        ";max_ms=" + std::to_string(metrics->maximumFrameDurationMs);
    double target{};
    if (SafeStringOps::parseDecimal(SafeStringOps::valueOf(pairs, "hz"), target)) {
        const gamebooster::native::FramePacingMath pacing;
        const auto times = frames_.presentationTimes(layer);
        if (const auto stats = pacing.calculate(times, target))
            text += ";jitter_ms=" + std::to_string(stats->jitterMilliseconds) +
                ";p95_ms=" + std::to_string(stats->ninetyFifthPercentileMilliseconds) +
                ";late=" + std::to_string(stats->lateFrames) +
                ";dropped=" + std::to_string(stats->droppedFrameEstimate);
    }
    return replyText(reply, text);
}

core::SubsystemDiagnostics TelemetrySubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    if (initialized_ && state_ == core::SubsystemState::Running &&
        thermalNamespacePresent_) {
        const auto now = std::chrono::steady_clock::now();
        if (now >= sampledAt_ && now - sampledAt_ >= kMinimumSampleInterval)
            refreshThermalLocked(now);
    }

    auto result = diagnosticsHeaderLocked(supported_);

    result.summary = "read-only; ram_total_KiB=" +
                     (ramKnown_ ? std::to_string(totalRamKiB_) : "unknown") +
                     "; thermal_readable=" + std::to_string(readableSensors_);
    if (hasTemperature_)
        result.summary += "; first_zone_mC=" +
                          std::to_string(firstTemperatureMilliCelsius_);
    return result;
}

}
