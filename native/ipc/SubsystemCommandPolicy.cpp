#include "ipc/SubsystemCommandPolicy.hpp"

namespace gb::ipc {

NativePrivilege SubsystemCommandPolicy::fromEffectiveUid(
    std::uint32_t uid) noexcept {
    if (uid == 0) return NativePrivilege::Root;
    if (uid == 2000) return NativePrivilege::AdbShell;
    return NativePrivilege::Unprivileged;
}

bool SubsystemCommandPolicy::mayInspectFromAdb(
    core::SubsystemId id) noexcept {

    switch (id) {
        case core::SubsystemId::Cpu:
        case core::SubsystemId::Io:
        case core::SubsystemId::Power:
        case core::SubsystemId::Memory:
        case core::SubsystemId::VirtualMemory:
        case core::SubsystemId::Freezer:
        case core::SubsystemId::Input:
        case core::SubsystemId::Graphics:
        case core::SubsystemId::Network:
        case core::SubsystemId::Audio:
        case core::SubsystemId::Telemetry:
        case core::SubsystemId::Adaptive:
        case core::SubsystemId::Isolation:
        case core::SubsystemId::Kernel:
        case core::SubsystemId::Modem:
            return true;

        case core::SubsystemId::TrustedExecution:
        case core::SubsystemId::Hypervisor:
            return false;
    }
    return false;
}

SubsystemCommandStatus SubsystemCommandPolicy::evaluate(
    const SubsystemCommandContext& request) noexcept {

    if (request.flags != 0 || request.payloadBytes > 256)
        return SubsystemCommandStatus::InvalidRequest;

    if (request.daemonPrivilege != NativePrivilege::Root &&
        request.daemonPrivilege != NativePrivilege::AdbShell)
        return SubsystemCommandStatus::InsufficientPrivilege;

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStart)) {
        if (request.subsystemId != 0 || request.payloadBytes == 0)
            return SubsystemCommandStatus::InvalidRequest;
        return SubsystemCommandStatus::Ok;
    }

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::SessionStop)) {
        if (request.subsystemId != 0 || request.payloadBytes != 0)
            return SubsystemCommandStatus::InvalidRequest;
        return SubsystemCommandStatus::Ok;
    }

    if (request.subsystemId <
            static_cast<std::uint16_t>(core::SubsystemId::Cpu) ||
        request.subsystemId >
            static_cast<std::uint16_t>(core::SubsystemId::Hypervisor)) {
        return SubsystemCommandStatus::UnknownSubsystem;
    }

    const auto subsystem = static_cast<core::SubsystemId>(request.subsystemId);
    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::PublishVpnMetrics)) {
        if (subsystem != core::SubsystemId::Network || request.payloadBytes == 0)
            return SubsystemCommandStatus::InvalidRequest;
        if (!request.registered || !request.initialized || !request.supported)
            return SubsystemCommandStatus::CapabilityUnavailable;
        return SubsystemCommandStatus::Ok;
    }

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::ReadDiagnostics)) {
        if (request.payloadBytes != 0) return SubsystemCommandStatus::InvalidRequest;
        if (request.daemonPrivilege == NativePrivilege::AdbShell &&
            !mayInspectFromAdb(subsystem)) {
            return SubsystemCommandStatus::InsufficientPrivilege;
        }
        if (!request.registered || !request.initialized || !request.supported)
            return SubsystemCommandStatus::CapabilityUnavailable;
        return SubsystemCommandStatus::Ok;
    }

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::ApplyTuning)) {
        if (request.payloadBytes == 0) return SubsystemCommandStatus::InvalidRequest;
        if (request.daemonPrivilege != NativePrivilege::Root &&
            subsystem != core::SubsystemId::Adaptive) {
            return SubsystemCommandStatus::InsufficientPrivilege;
        }
        if (!request.registered || !request.initialized || !request.supported)
            return SubsystemCommandStatus::CapabilityUnavailable;
        return SubsystemCommandStatus::Ok;
    }

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::RestoreTuning)) {
        if (request.payloadBytes != 0) return SubsystemCommandStatus::InvalidRequest;
        if (request.daemonPrivilege != NativePrivilege::Root &&
            subsystem != core::SubsystemId::Adaptive) {
            return SubsystemCommandStatus::InsufficientPrivilege;
        }
        if (!request.registered || !request.initialized || !request.supported)
            return SubsystemCommandStatus::CapabilityUnavailable;
        return SubsystemCommandStatus::Ok;
    }

    if (request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::Query) ||
        request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::Control)) {
        const bool control =
            request.opcode == static_cast<std::uint16_t>(SubsystemOpcode::Control);
        if (control && request.payloadBytes == 0)
            return SubsystemCommandStatus::InvalidRequest;
        if (request.daemonPrivilege != NativePrivilege::Root &&
            (control || !mayInspectFromAdb(subsystem))) {
            return SubsystemCommandStatus::InsufficientPrivilege;
        }
        if (!request.registered || !request.initialized || !request.supported)
            return SubsystemCommandStatus::CapabilityUnavailable;
        return SubsystemCommandStatus::Ok;
    }

    return SubsystemCommandStatus::UnknownOperation;
}

}
