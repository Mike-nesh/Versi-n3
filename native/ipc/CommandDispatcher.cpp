#include "ipc/CommandDispatcher.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"

#include <algorithm>
#include <cstdint>
#include <optional>
#include <span>
#include <string>
#include <unistd.h>
#include <utility>
#include <vector>

namespace gb::ipc {
namespace {

constexpr std::uint8_t kGbmdResponseFlag = 0x80;

}  // namespace

bool CommandDispatcher::registerSubsystem(
    std::unique_ptr<core::ISubsystem> subsystem) {
    if (!subsystem) return false;
    const auto id = static_cast<std::uint16_t>(subsystem->id());
    if (id == 0 || id > 17) return false;
    std::lock_guard guard(mutex_);
    const bool duplicate = std::any_of(
        subsystems_.begin(), subsystems_.end(),
        [id](const auto& candidate) {
            return static_cast<std::uint16_t>(candidate->id()) == id;
        });
    if (duplicate || subsystems_.size() >= 17) return false;
    subsystems_.push_back(std::move(subsystem));
    initialized_.push_back(false);
    return true;
}

std::size_t CommandDispatcher::initializeAll(
    const core::HardwareTopologySnapshot& topology,
    core::NodeSafetyValidator& validator) {
    std::lock_guard guard(mutex_);
    std::size_t count = 0;
    for (std::size_t index = 0; index < subsystems_.size(); ++index) {
        if (initialized_[index]) {
            ++count;
            continue;
        }
        try {
            initialized_[index] = subsystems_[index]->initialize(topology, validator);
        } catch (...) {
            initialized_[index] = false;
        }
        if (initialized_[index]) ++count;
    }
    return count;
}

std::size_t CommandDispatcher::startAll() {
    std::lock_guard guard(mutex_);
    std::size_t count = 0;
    for (std::size_t index = 0; index < subsystems_.size(); ++index) {
        if (!initialized_[index]) continue;
        try {
            if (subsystems_[index]->start()) ++count;
        } catch (...) {
        }
    }
    return count;
}

void CommandDispatcher::stopAll() noexcept {
    std::lock_guard guard(mutex_);
    for (auto& subsystem : subsystems_) {
        try {
            subsystem->stop();
        } catch (...) {
        }
    }
}

void CommandDispatcher::onSessionUpdated(
    const core::SessionTargetContext& session) {
    std::vector<core::ISubsystem*> activeSubsystems;
    {
        std::lock_guard guard(mutex_);
        activeSubsystems.reserve(subsystems_.size());
        for (std::size_t index = 0; index < subsystems_.size(); ++index) {
            if (initialized_[index]) {
                activeSubsystems.push_back(subsystems_[index].get());
            }
        }
    }
    for (core::ISubsystem* subsystem : activeSubsystems) {
        subsystem->onSessionUpdated(session);
    }
}

std::vector<core::SubsystemDiagnostics> CommandDispatcher::diagnostics() const {
    std::vector<const core::ISubsystem*> snapshot;
    {
        std::lock_guard guard(mutex_);
        snapshot.reserve(subsystems_.size());
        for (const auto& subsystem : subsystems_) {
            snapshot.push_back(subsystem.get());
        }
    }
    std::vector<core::SubsystemDiagnostics> result;
    result.reserve(snapshot.size());
    for (const core::ISubsystem* subsystem : snapshot) {
        result.push_back(subsystem->diagnostics());
    }
    return result;
}

std::size_t CommandDispatcher::registeredCount() const noexcept {
    std::lock_guard guard(mutex_);
    return subsystems_.size();
}

DispatchResult CommandDispatcher::dispatchPacket(
    ::rust::Slice<const std::uint8_t> request,
    std::uint64_t uptimeSeconds,
    const PeerCredentials& peer,
    std::uint32_t authorizedAppUid,
    bool allowShutdown) const {
    if (!rs::is_client_peer_authorized(peer, authorizedAppUid)) {
        return {};
    }
    auto outcome = rs::dispatch_legacy_request(
        request,
        static_cast<std::uint32_t>(::getuid()),
        static_cast<std::int32_t>(::getpid()),
        uptimeSeconds,
        allowShutdown);
    return DispatchResult{std::move(outcome.reply), outcome.shutdown};
}

std::optional<V2Packet> CommandDispatcher::dispatchV2Packet(
    const V2Packet& request,
    const PeerCredentials& peer,
    std::uint32_t authorizedAppUid) const {
    if (!rs::is_client_peer_authorized(peer, authorizedAppUid)) {
        return std::nullopt;
    }

    V2Packet reply{};
    reply.flags = kGbmdResponseFlag;
    reply.subsystem_id = request.subsystem_id;
    reply.opcode = request.opcode;
    reply.sequence = request.sequence;

    const std::uint8_t privilege = rs::privilege_from_uid(
        static_cast<std::uint32_t>(::geteuid()));
    auto status = static_cast<SubsystemCommandStatus>(
        rs::validate_v2_envelope(
            privilege,
            request.subsystem_id,
            request.opcode,
            request.flags,
            request.payload.size()));

    if (status != SubsystemCommandStatus::Ok) {
        reply.payload.push_back(static_cast<std::uint8_t>(status));
        return reply;
    }

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStart) ||
        request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStop)) {
        core::SessionTargetContext session{};
        if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStart)) {
            const auto validated = rs::parse_session_start_payload(
                ::rust::Slice<const std::uint8_t>(
                    request.payload.data(), request.payload.size()));
            session.active = validated.active;
            session.profile = static_cast<core::PerformanceProfile>(validated.profile);
            session.targetPid = validated.target_pid;
            session.packageName = std::string(
                validated.package_name.data(), validated.package_name.size());
        }
        try {
            std::vector<core::ISubsystem*> activeSubsystems;
            {
                std::lock_guard guard(mutex_);
                activeSubsystems.reserve(subsystems_.size());
                for (std::size_t index = 0; index < subsystems_.size(); ++index) {
                    if (initialized_[index]) {
                        activeSubsystems.push_back(subsystems_[index].get());
                    }
                }
            }
            for (core::ISubsystem* subsystem : activeSubsystems) {
                subsystem->onSessionUpdated(session);
            }
            reply.payload.push_back(static_cast<std::uint8_t>(SubsystemCommandStatus::Ok));
            return reply;
        } catch (...) {
            reply.payload.push_back(
                static_cast<std::uint8_t>(SubsystemCommandStatus::InternalFailure));
            return reply;
        }
    }

    // Look up the target subsystem under mutex_, then release mutex_ before invoking
    // subsystem I/O so slow subsystems (e.g., Telemetry dumpsys) cannot stall others.
    core::ISubsystem* targetSubsystem = nullptr;
    bool targetInitialized = false;
    {
        std::lock_guard guard(mutex_);
        for (std::size_t index = 0; index < subsystems_.size(); ++index) {
            if (static_cast<std::uint16_t>(subsystems_[index]->id()) ==
                request.subsystem_id) {
                targetSubsystem = subsystems_[index].get();
                targetInitialized = initialized_[index];
                break;
            }
        }
    }

    if (targetSubsystem == nullptr || !targetInitialized) {
        reply.payload.push_back(
            static_cast<std::uint8_t>(SubsystemCommandStatus::CapabilityUnavailable));
        return reply;
    }

    std::optional<core::SubsystemDiagnostics> reading;
    std::vector<std::uint8_t> commandReply;
    try {
        auto observed = targetSubsystem->diagnostics();
        if (static_cast<std::uint16_t>(observed.id) != request.subsystem_id ||
            !observed.supported) {
            status = SubsystemCommandStatus::CapabilityUnavailable;
        } else {
            reading = std::move(observed);
            const bool summaryQuery =
                request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::Query) &&
                request.payload.empty();
            if (summaryQuery) {
                const auto& summary = reading->summary;
                commandReply.assign(summary.begin(), summary.end());
            } else if (request.opcode !=
                       static_cast<std::uint16_t>(SubsystemOpcode::ReadDiagnostics)) {
                const std::span<const std::uint8_t> payloadSpan(
                    request.payload.data(), request.payload.size());
                const bool handled = targetSubsystem->handleCommand(
                    request.opcode, payloadSpan, commandReply);
                if (!handled) {
                    status = SubsystemCommandStatus::CapabilityUnavailable;
                    commandReply.clear();
                }
            }
        }
    } catch (...) {
        status = SubsystemCommandStatus::InternalFailure;
        commandReply.clear();
    }

    if (status == SubsystemCommandStatus::Ok &&
        request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::ReadDiagnostics) &&
        reading) {
        reply.payload = rs::encode_diagnostics_ok_payload(
            static_cast<std::uint8_t>(reading->state),
            reading->supported,
            reading->cycles,
            reading->errors);
        return reply;
    }

    reply.payload.push_back(static_cast<std::uint8_t>(status));
    if (status == SubsystemCommandStatus::Ok && !commandReply.empty()) {
        reply.payload.reserve(1 + commandReply.size());
        for (const std::uint8_t byte : commandReply) {
            reply.payload.push_back(byte);
        }
    }
    return reply;
}

}  // namespace gb::ipc
