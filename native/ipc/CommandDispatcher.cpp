#include "ipc/CommandDispatcher.hpp"
#include "ipc/PacketFraming.hpp"
#include "ipc/SubsystemCommandPolicy.hpp"
#include "core/SafeStringOps.hpp"
#include <algorithm>
#include <cstdint>
#include <optional>
#include <string>
#include <string_view>
#include <unistd.h>
#include <utility>

namespace gb::ipc {
namespace {

bool clientAuthorized(const PeerCredentials& peer,
                      std::uint32_t authorizedAppUid) noexcept {
    return peer.pid > 0 && authorizedAppUid >= 10000 &&
           (peer.uid == authorizedAppUid || peer.uid == 0);
}

DispatchResult parseLegacy(const std::vector<std::uint8_t>& request,
                           std::uint64_t uptimeSeconds) {
    DispatchResult result;
    const auto opcode = request.size() >= 4 ? request[3] : 0;
    const bool valid = request.size() == 4 && request[0] == 'G' &&
                       request[1] == 'B' && request[2] == kProtocolVersion;
    std::string message;
    std::uint8_t status = 0;
    if (!valid) {
        status = 1;
        message = "invalid-frame";
    } else {
        switch (static_cast<Operation>(opcode)) {
            case Operation::Ping:
                message = "pong";
                break;
            case Operation::Status:
                message = "ready uid=" + std::to_string(::getuid()) +
                          " pid=" + std::to_string(::getpid()) +
                          " uptime=" + std::to_string(uptimeSeconds);
                break;
            case Operation::Shutdown:
                message = "stopping";
                result.shutdown = true;
                break;
            default:
                status = 2;
                message = "operation-denied";
                break;
        }
    }
    result.reply = {'G', 'B', kProtocolVersion,
                    static_cast<std::uint8_t>(opcode),
                    static_cast<std::uint8_t>(status)};
    result.reply.insert(result.reply.end(), message.begin(), message.end());
    return result;
}

}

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
        if (initialized_[index]) { ++count; continue; }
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
    std::lock_guard guard(mutex_);
    for (std::size_t index = 0; index < subsystems_.size(); ++index) {
        if (initialized_[index]) subsystems_[index]->onSessionUpdated(session);
    }
}

std::vector<core::SubsystemDiagnostics> CommandDispatcher::diagnostics() const {
    std::lock_guard guard(mutex_);
    std::vector<core::SubsystemDiagnostics> result;
    result.reserve(subsystems_.size());
    for (const auto& subsystem : subsystems_) {
        result.push_back(subsystem->diagnostics());
    }
    return result;
}

std::size_t CommandDispatcher::registeredCount() const noexcept {
    std::lock_guard guard(mutex_);
    return subsystems_.size();
}

DispatchResult CommandDispatcher::dispatchPacket(
    const std::vector<std::uint8_t>& request, std::uint64_t uptimeSeconds,
    const PeerCredentials& peer, std::uint32_t authorizedAppUid,
    bool allowShutdown) const {

    if (!clientAuthorized(peer, authorizedAppUid)) return {};
    DispatchResult result = parseLegacy(request, uptimeSeconds);
    if (!allowShutdown && result.shutdown) {
        result.shutdown = false;
        result.reply = {'G', 'B', kProtocolVersion,
                        static_cast<std::uint8_t>(Operation::Shutdown), 2};
        constexpr std::string_view denied = "operation-denied";
        result.reply.insert(result.reply.end(), denied.begin(), denied.end());
    }
    return result;
}

std::optional<V2Packet> CommandDispatcher::dispatchV2Packet(
    const V2Packet& request, const PeerCredentials& peer,
    std::uint32_t authorizedAppUid) const {

    if (!clientAuthorized(peer, authorizedAppUid)) return std::nullopt;

    V2Packet reply;
    reply.flags = 0x80;
    reply.subsystemId = request.subsystemId;
    reply.opcode = request.opcode;
    reply.sequence = request.sequence;

    SubsystemCommandContext context;
    context.daemonPrivilege = SubsystemCommandPolicy::fromEffectiveUid(
        static_cast<std::uint32_t>(::geteuid()));
    context.subsystemId = request.subsystemId;
    context.opcode = request.opcode;
    context.flags = request.flags;
    context.payloadBytes = request.payload.size();

    auto status = SubsystemCommandPolicy::evaluate(context);
    if (status == SubsystemCommandStatus::Ok &&
        (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStart) ||
         request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStop))) {
        core::SessionTargetContext session;
        if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStart)) {
            session.active = true;
            for (const auto& [key, value] : core::SafeStringOps::parseKeyValues(request.payload)) {
                if (key == "pid") {
                    std::int64_t parsedPid{};
                    if (core::SafeStringOps::parseSigned(value, parsedPid) &&
                        parsedPid > 1 && parsedPid <= 4194304) {
                        session.targetPid = static_cast<std::int32_t>(parsedPid);
                    }
                } else if (key == "profile") {
                    std::uint64_t p{};
                    if (core::SafeStringOps::parseUnsigned(value, p) && p <= 3) {
                        session.profile = static_cast<core::PerformanceProfile>(p);
                    }
                } else if (key == "pkg" && !value.empty() && value.size() <= 160) {
                    session.packageName = std::string(value);
                }
            }
        }
        try {
            std::lock_guard guard(mutex_);
            for (std::size_t index = 0; index < subsystems_.size(); ++index) {
                if (initialized_[index]) {
                    subsystems_[index]->onSessionUpdated(session);
                }
            }
            reply.payload.push_back(static_cast<std::uint8_t>(SubsystemCommandStatus::Ok));
            return reply;
        } catch (...) {
            reply.payload.push_back(static_cast<std::uint8_t>(SubsystemCommandStatus::InternalFailure));
            return reply;
        }
    }

    std::optional<core::SubsystemDiagnostics> reading;
    std::vector<std::uint8_t> commandReply;
    if (status == SubsystemCommandStatus::CapabilityUnavailable) {
        try {
            std::lock_guard guard(mutex_);
            for (std::size_t index = 0; index < subsystems_.size(); ++index) {
                if (static_cast<std::uint16_t>(subsystems_[index]->id()) !=
                    request.subsystemId) continue;
                context.registered = true;
                context.initialized = initialized_[index];
                if (context.initialized) {
                    auto observed = subsystems_[index]->diagnostics();
                    if (static_cast<std::uint16_t>(observed.id) ==
                        request.subsystemId) {
                        context.supported = observed.supported;
                        reading = std::move(observed);
                    }
                }
                status = SubsystemCommandPolicy::evaluate(context);
                const bool summaryQuery =
                    request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::Query) &&
                    request.payload.empty();
                if (status == SubsystemCommandStatus::Ok && summaryQuery && reading) {
                    const auto& summary = reading->summary;
                    commandReply.assign(summary.begin(), summary.end());
                } else if (status == SubsystemCommandStatus::Ok &&
                    request.opcode != static_cast<std::uint16_t>(SubsystemOpcode::ReadDiagnostics)) {
                    const bool handled = subsystems_[index]->handleCommand(
                        request.opcode, request.payload, commandReply);
                    if (!handled) {
                        status = SubsystemCommandStatus::CapabilityUnavailable;
                        commandReply.clear();
                    }
                }
                break;
            }
            if (!context.registered) {
                status = SubsystemCommandPolicy::evaluate(context);
            }
        } catch (...) {
            status = SubsystemCommandStatus::InternalFailure;
            commandReply.clear();
        }
    }

    reply.payload.push_back(static_cast<std::uint8_t>(status));
    if (status == SubsystemCommandStatus::Ok) {
        if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::ReadDiagnostics) && reading) {
            reply.payload.push_back(
                static_cast<std::uint8_t>(reading->state));
            reply.payload.push_back(reading->supported ? 1 : 0);
            const auto append64 = [&reply](std::uint64_t value) {
                for (int shift = 0; shift < 64; shift += 8)
                    reply.payload.push_back(
                        static_cast<std::uint8_t>(value >> shift));
            };
            append64(reading->cycles);
            append64(reading->errors);
        } else if (!commandReply.empty()) {
            reply.payload.insert(
                reply.payload.end(), commandReply.begin(), commandReply.end());
        }
    }
    return reply;
}

}
