#include "ipc/SubsystemCommandPolicy.hpp"
#include "subsystems/07_input_daemon/domain/TouchMapperMath.hpp"
#include <chrono>
#include <cstring>
#include <linux/input.h>
#include <unistd.h>
#include "subsystems/07_input_daemon/InputSubsystem.hpp"
#include "core/NodeSafetyValidator.hpp"
#include "core/SafeStringOps.hpp"

#include <cctype>
#include <cstdint>
#include <dirent.h>
#include <limits>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <utility>

namespace gb::subsystems {
namespace {

bool eventName(std::string_view name) noexcept {
    if (!name.starts_with("event")) return false;
    const auto suffix = name.substr(5);
    if (suffix.empty() || suffix.size() > 10) return false;
    for (const unsigned char c : suffix)
        if (c < '0' || c > '9') return false;
    std::uint64_t parsed{};
    return core::SafeStringOps::parseUnsigned(suffix, parsed) &&
           parsed <= std::numeric_limits<std::uint32_t>::max();
}

std::optional<bool> nonzeroBitmap(std::string_view text) noexcept {
    if (text.empty() || text.size() > 16384) return std::nullopt;
    bool sawDigit = false;
    bool nonzero = false;
    for (const unsigned char c : text) {
        if (c >= '0' && c <= '9') {
            sawDigit = true;
            if (c != '0') nonzero = true;
        } else if ((c >= 'a' && c <= 'f') ||
                   (c >= 'A' && c <= 'F')) {
            sawDigit = true;
            if (c != '0') nonzero = true;
        } else if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
            return std::nullopt;
        }
    }
    return sawDigit ? std::optional<bool>(nonzero) : std::nullopt;
}

std::optional<bool> capability(core::NodeSafetyValidator& validator,
                               const std::string& path) {
    std::string value;
    if (!validator.readNodeString(path, value)) return std::nullopt;
    return nonzeroBitmap(value);
}

std::optional<InputObservation> readInputCapabilities(
    core::NodeSafetyValidator& validator) {
    std::unique_ptr<DIR, decltype(&::closedir)> directory(
        ::opendir("/sys/class/input"), &::closedir);
    if (!directory) return std::nullopt;

    InputObservation observed;
    constexpr std::uint32_t kMaxEventsPerSample = 256;
    constexpr std::uint32_t kMaxEntriesScanned = 4096;
    std::uint32_t scanned = 0;

    while (const auto* entry = ::readdir(directory.get())) {
        if (++scanned > kMaxEntriesScanned ||
            observed.eventNodes >= kMaxEventsPerSample) {
            observed.truncated = true;
            break;
        }
        if (!eventName(entry->d_name)) continue;
        ++observed.eventNodes;

        const std::string base = "/sys/class/input/" +
            std::string(entry->d_name) + "/device/capabilities/";
        const auto keys = capability(validator, base + "key");
        const auto absolute = capability(validator, base + "abs");
        const auto relative = capability(validator, base + "rel");
        if (keys || absolute || relative) ++observed.readableCapabilityNodes;
        if (keys.value_or(false)) ++observed.nodesWithKeys;
        if (absolute.value_or(false)) ++observed.nodesWithAbsoluteAxes;
        if (relative.value_or(false)) ++observed.nodesWithRelativeAxes;
    }

    if (observed.readableCapabilityNodes == 0) return std::nullopt;
    return observed;
}

}

InputSubsystem::InputSubsystem(Sampler sampler)
    : SampledSubsystem(std::move(sampler)) {}

core::SubsystemId InputSubsystem::id() const noexcept {
    return core::SubsystemId::Input;
}

std::string_view InputSubsystem::name() const noexcept {
    return "read_only_input_capabilities";
}

bool InputSubsystem::initialize(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    static_cast<void>(topology);
    std::lock_guard guard(mutex_);
    if (!canInitializeLocked()) return false;
    if (!sampler_) sampler_ = [&validator] {
        return readInputCapabilities(validator);
    };
    return initializeSampledLocked();
}

bool InputSubsystem::acceptable(const InputObservation& r) const {
    return r.readableCapabilityNodes != 0 &&
           r.readableCapabilityNodes <= r.eventNodes &&
           r.nodesWithKeys <= r.readableCapabilityNodes &&
           r.nodesWithAbsoluteAxes <= r.readableCapabilityNodes &&
           r.nodesWithRelativeAxes <= r.readableCapabilityNodes;
}

void InputSubsystem::stop() noexcept {
    std::lock_guard guard(mutex_);
    gamepadFilter_.stop();
    reader_.closeSession();
    injector_.stopSession();
    state_ = core::SubsystemState::Stopped;
}

void InputSubsystem::onSessionUpdated(const core::SessionTargetContext& session) {
    std::lock_guard guard(mutex_);
    if (session.active) return;
    gamepadFilter_.stop();
    reader_.closeSession();
    injector_.stopSession();
}

bool InputSubsystem::handleCommand(
    std::uint16_t opcode, std::span<const std::uint8_t> payload,
    std::vector<std::uint8_t>& reply) {
    reply.clear();
    std::lock_guard guard(mutex_);
    if (!initialized_) return false;
    using core::SafeStringOps;
    const auto pairs = SafeStringOps::parseKeyValues(payload);
    const auto get = [&pairs](std::string_view key) {
        return SafeStringOps::valueOf(pairs, key);
    };
    const auto describe = [](std::uint16_t type, std::uint16_t code,
                             std::int32_t value) {
        return "type=" + std::to_string(type) + ";code=" + std::to_string(code) +
               ";value=" + std::to_string(value);
    };
    if (opcode == static_cast<std::uint16_t>(ipc::SubsystemOpcode::Query)) {
        if (get("filter") == "status") {
            const auto stats = gamepadFilter_.stats();
            return replyText(reply, "filter_active=" +
                std::string(stats.active ? "1" : "0") +
                ";forwarded=" + std::to_string(stats.forwarded) +
                ";adjusted=" + std::to_string(stats.adjusted));
        }
        double axis{};
        double deadZone{};
        if (!SafeStringOps::parseDecimal(get("axis"), axis) ||
            !SafeStringOps::parseDecimal(get("deadzone"), deadZone)) return false;
        const gamebooster::native::TouchMapperMath math;
        return replyText(reply, "axis=" + std::to_string(math.applyAxisDeadZone(
            static_cast<float>(axis), static_cast<float>(deadZone))));
    }
    if (opcode != static_cast<std::uint16_t>(ipc::SubsystemOpcode::Control) || ::geteuid() != 0) return false;
    if (const auto path = get("open"); !path.empty())
        return replyText(reply, reader_.openSession(std::string(path))
            ? "open=1" : "open=0");
    if (const auto path = get("filter"); !path.empty()) {
        if (path == "off") {
            gamepadFilter_.stop();
            return replyText(reply, "filter=0");
        }
        double deadZone{};
        if (!SafeStringOps::parseDecimal(get("deadzone"), deadZone)) return false;
        return replyText(reply, gamepadFilter_.start(
            std::string(path), static_cast<float>(deadZone))
            ? "filter=1" : "filter=0");
    }
    if (get("close") == "1") {
        gamepadFilter_.stop();
        reader_.closeSession();
        injector_.stopSession();
        return replyText(reply, "closed=1");
    }
    if (get("next") == "1") {
        const auto event = reader_.readNext(std::chrono::milliseconds{50});
        return replyText(reply, event
            ? describe(event->type, event->code, event->value) : "event=none");
    }
    if (const auto path = get("once"); !path.empty()) {
        const auto raw = reader_.readEvent(path);
        if (!raw || raw->size() != sizeof(input_event))
            return replyText(reply, "event=none");
        input_event event{};
        std::memcpy(&event, raw->data(), sizeof(event));
        return replyText(reply, describe(event.type, event.code, event.value));
    }
    if (const auto path = get("uinput"); !path.empty()) {
        std::uint64_t width{};
        std::uint64_t height{};
        if (!SafeStringOps::parseUnsigned(get("width"), width) ||
            !SafeStringOps::parseUnsigned(get("height"), height) ||
            width > 8192 || height > 8192) return false;
        return replyText(reply, injector_.startSession(
            std::string(path), static_cast<std::uint32_t>(width),
            static_cast<std::uint32_t>(height)) ? "uinput=1" : "uinput=0");
    }
    if (const auto path = get("touch"); !path.empty()) {
        double x{};
        double y{};
        const auto pressed = get("pressed");
        if (!SafeStringOps::parseDecimal(get("x"), x) ||
            !SafeStringOps::parseDecimal(get("y"), y) ||
            (pressed != "0" && pressed != "1")) return false;
        return replyText(reply, injector_.injectTouch(
            path, static_cast<float>(x), static_cast<float>(y), pressed == "1")
            ? "touch=1" : "touch=0");
    }
    return false;
}

core::SubsystemDiagnostics InputSubsystem::diagnostics() const {
    std::lock_guard guard(mutex_);
    resampleIfDueLocked(kSampleInterval);
    auto diagnostics = sampledHeaderLocked();
    diagnostics.summary = "read-only; ";
    if (observation_) {
        diagnostics.summary += "event_nodes=" +
            std::to_string(observation_->eventNodes);
        diagnostics.summary += "; readable_capability_nodes=" +
            std::to_string(observation_->readableCapabilityNodes);
        diagnostics.summary += "; nodes_with_keys=" +
            std::to_string(observation_->nodesWithKeys);
        diagnostics.summary += "; nodes_with_abs=" +
            std::to_string(observation_->nodesWithAbsoluteAxes);
        diagnostics.summary += "; nodes_with_rel=" +
            std::to_string(observation_->nodesWithRelativeAxes);
        diagnostics.summary += "; sample_truncated=" +
            std::string(observation_->truncated ? "true" : "false");
    } else {
        diagnostics.summary += "live=unavailable";
    }
    return diagnostics;
}

}
