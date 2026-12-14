#include "ipc/SubsystemCommandPolicy.hpp"
#include "subsystems/10_audio_daemon/domain/FootstepFilterMath.hpp"
#include "subsystems/10_audio_daemon/drivers/AlsaDirectDriver.hpp"
#include "subsystems/10_audio_daemon/AudioSubsystem.hpp"
#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"

#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <utility>

namespace gb::subsystems {
namespace {

bool index(std::string_view part) noexcept {
    if (part.empty() || part.size() > 10) return false;
    for (const unsigned char c : part)
        if (c < '0' || c > '9') return false;
    std::uint64_t parsed{};
    return core::SafeStringOps::parseUnsigned(part, parsed) &&
           parsed <= std::numeric_limits<std::uint32_t>::max();
}

bool pcmLabel(std::string_view label) noexcept {
    const auto hyphen = label.find('-');
    return hyphen != std::string_view::npos &&
           label.find('-', hyphen + 1) == std::string_view::npos &&
           index(label.substr(0, hyphen)) &&
           index(label.substr(hyphen + 1));
}

bool sysfsPcmName(std::string_view name, bool& playback) noexcept {
    if (!name.starts_with("pcmC") || name.size() < 8) return false;
    const auto suffix = name.back();
    if (suffix != 'p' && suffix != 'c') return false;
    const auto separator = name.find('D', 4);
    if (separator == std::string_view::npos) return false;
    if (!index(name.substr(4, separator - 4)) ||
        !index(name.substr(separator + 1,
                           name.size() - separator - 2))) return false;
    playback = suffix == 'p';
    return true;
}

std::optional<std::uint32_t> streams(
    std::string_view segment, std::string_view prefix) noexcept {
    segment = core::SafeStringOps::trim(segment);
    if (!segment.starts_with(prefix)) return std::nullopt;
    segment.remove_prefix(prefix.size());
    if (!segment.empty() && segment.front() != ' ' &&
        segment.front() != '\t') return std::nullopt;
    segment = core::SafeStringOps::trim(segment);
    std::uint64_t count{};
    if (!index(segment) ||
        !core::SafeStringOps::parseUnsigned(segment, count))
        return std::nullopt;
    return static_cast<std::uint32_t>(count);
}

std::optional<AudioObservation> fromProc(
    core::NodeSafetyValidator& validator) {

    std::string content;
    if (!validator.readNodeString("/proc/asound/pcm", content))
        return std::nullopt;
    std::istringstream lines(content);
    std::string line;
    AudioObservation result;
    result.fromProcAsound = true;
    constexpr std::size_t kMaxScannedLines = 2048;
    constexpr std::uint32_t kEndpointBudget = 256;
    std::size_t scanned = 0;

    while (std::getline(lines, line)) {
        if (++scanned > kMaxScannedLines ||
            result.pcmEndpoints >= kEndpointBudget) {
            result.truncated = true;
            break;
        }
        const auto colon = line.find(':');
        if (colon == std::string::npos ||
            !pcmLabel(core::SafeStringOps::trim(
                std::string_view(line).substr(0, colon))))
            continue;
        bool playback = false;
        bool capture = false;
        for (const auto field : core::SafeStringOps::split(
                 std::string_view(line).substr(colon + 1), ':')) {
            if (const auto count = streams(field, "playback"); count && *count > 0)
                playback = true;
            if (const auto count = streams(field, "capture"); count && *count > 0)
                capture = true;
        }
        ++result.pcmEndpoints;
        if (playback) ++result.playbackEndpoints;
        if (capture) ++result.captureEndpoints;
    }

    return result.pcmEndpoints ? std::optional<AudioObservation>(result)
                               : std::nullopt;
}

std::optional<AudioObservation> fromSysfs() {

    std::unique_ptr<DIR, decltype(&::closedir)> dir(
        ::opendir("/sys/class/sound"), &::closedir);
    if (!dir) return std::nullopt;

    AudioObservation result;
    constexpr std::size_t kMaxScannedEntries = 2048;
    constexpr std::uint32_t kEndpointBudget = 256;
    std::size_t scanned = 0;

    while (const auto* entry = ::readdir(dir.get())) {
        if (++scanned > kMaxScannedEntries ||
            result.pcmEndpoints >= kEndpointBudget) {
            result.truncated = true;
            break;
        }
        bool playback = false;
        if (!sysfsPcmName(entry->d_name, playback)) continue;
        ++result.pcmEndpoints;
        if (playback) ++result.playbackEndpoints;
        else ++result.captureEndpoints;
    }

    return result.pcmEndpoints ? std::optional<AudioObservation>(result)
                               : std::nullopt;
}

std::optional<AudioObservation> observeAudio(
    core::NodeSafetyValidator& validator) {
    if (auto proc = fromProc(validator)) return proc;
    return fromSysfs();
}

}

AudioSubsystem::AudioSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId AudioSubsystem::id() const noexcept {
    return core::SubsystemId::Audio;
}

std::string_view AudioSubsystem::name() const noexcept {
    return "read_only_audio_endpoints";
}

bool AudioSubsystem::acceptable(const AudioObservation& reading) const {
    return reading.pcmEndpoints != 0 &&
           reading.playbackEndpoints <= reading.pcmEndpoints &&
           reading.captureEndpoints <= reading.pcmEndpoints;
}

bool AudioSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!sampler_) sampler_ = [&validator] {
        return observeAudio(validator);
    };
    return initializeSampledLocked();
}

bool AudioSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_) return false;
    const bool control = opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Control);
    if (!control && opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) return false;
    using core::SafeStringOps;
    const auto pairs = SafeStringOps::parseKeyValues(payload);
    const gamebooster::native::FootstepFilterMath math;
    if (control) {
        std::uint64_t wanted{};
        const auto node = SafeStringOps::valueOf(pairs, "device");
        if (!gamebooster::native::AlsaDirectDriver::validDevicePath(node) ||
            !SafeStringOps::parseUnsigned(SafeStringOps::valueOf(pairs, "rate"), wanted) ||
            wanted > 384000) return false;
        const gamebooster::native::AlsaDirectDriver writer;
        return replyText(reply, writer.setSampleRate(node, static_cast<std::uint32_t>(wanted))
            ? "rate_written=1" : "rate_written=0");
    }
    if (const auto text = SafeStringOps::valueOf(pairs, "frequency"); !text.empty()) {
        double frequency{};
        if (!SafeStringOps::parseDecimal(text, frequency)) return false;
        return replyText(reply, "gain=" + std::to_string(
            math.gainForFrequency(static_cast<float>(frequency))));
    }
    std::uint64_t rate{};
    const bool hasRate = SafeStringOps::parseUnsigned(
        SafeStringOps::valueOf(pairs, "rate"), rate) && rate <= 384000;
    if (const auto device = SafeStringOps::valueOf(pairs, "device"); !device.empty()) {
        const gamebooster::native::AlsaDirectDriver driver;
        if (!gamebooster::native::AlsaDirectDriver::validDevicePath(device)) return false;
        const auto current = driver.readSampleRate(device);
        std::string text = "sample_rate=" +
            (current ? std::to_string(*current) : std::string("unavailable"));
        if (hasRate)
            text += std::string(";rate_in_effect=") + (current && *current == rate ? "1" : "0");
        return replyText(reply, text);
    }
    const auto samples = SafeStringOps::valueOf(pairs, "samples");
    std::uint64_t channels{};
    if (samples.empty() || !hasRate || !SafeStringOps::parseUnsigned(
            SafeStringOps::valueOf(pairs, "channels"), channels) ||
        channels == 0 || channels > 8) return false;
    std::vector<float> frames;
    for (const auto item : SafeStringOps::split(samples, ',')) {
        double sample{};
        if (!SafeStringOps::parseDecimal(item, sample)) return false;
        frames.push_back(static_cast<float>(sample));
    }
    const auto filter = math.designBandpass(static_cast<std::uint32_t>(rate));
    std::vector<gamebooster::native::BiquadChannelState> states(
        static_cast<std::size_t>(channels));
    if (!filter || !math.filterInterleaved(
            frames, static_cast<std::size_t>(channels), states, *filter)) return false;
    std::string text = "samples=";
    for (std::size_t index = 0; index < frames.size(); ++index)
        text += (index ? "," : "") + std::to_string(frames[index]);
    return replyText(reply, text);
}

core::SubsystemDiagnostics AudioSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kSampleInterval);
    auto diagnostics = sampledHeaderLocked();
    diagnostics.summary = "read-only; ";
    if (observation_) {
        diagnostics.summary += "pcm_endpoints=" +
            std::to_string(observation_->pcmEndpoints);
        diagnostics.summary += "; playback_endpoints=" +
            std::to_string(observation_->playbackEndpoints);
        diagnostics.summary += "; capture_capable_endpoints=" +
            std::to_string(observation_->captureEndpoints);
        diagnostics.summary += "; source=" +
            std::string(observation_->fromProcAsound ? "proc_asound" : "sys_class_sound");
        diagnostics.summary += "; sample_truncated=" +
            std::string(observation_->truncated ? "true" : "false");
    } else {
        diagnostics.summary += "live=unavailable";
    }
    return diagnostics;
}

}
