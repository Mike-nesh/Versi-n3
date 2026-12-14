#pragma once

#include "core/ISubsystem.hpp"
#include <cstddef>
#include <cstdint>

namespace gb::ipc {

enum class NativePrivilege : std::uint8_t {
    Unprivileged = 0,
    AdbShell = 1,
    Root = 2
};

enum class SubsystemOpcode : std::uint16_t {
    ReadDiagnostics = 1,
    ApplyTuning = 2,
    RestoreTuning = 3,
    SessionStart = 4,
    SessionStop = 5,
    Query = 6,
    Control = 7,
    PublishVpnMetrics = 8
};

enum class SubsystemCommandStatus : std::uint8_t {
    Ok = 0,
    InvalidRequest = 1,
    UnknownSubsystem = 2,
    UnknownOperation = 3,
    InsufficientPrivilege = 4,
    CapabilityUnavailable = 5,
    InternalFailure = 6
};

struct SubsystemCommandContext {
    NativePrivilege daemonPrivilege{NativePrivilege::Unprivileged};
    std::uint16_t subsystemId{};
    std::uint16_t opcode{};
    std::uint8_t flags{};
    std::size_t payloadBytes{};
    bool registered{};
    bool initialized{};
    bool supported{};
};

class SubsystemCommandPolicy final {
public:
    [[nodiscard]] static NativePrivilege fromEffectiveUid(
        std::uint32_t uid) noexcept;

    [[nodiscard]] static SubsystemCommandStatus evaluate(
        const SubsystemCommandContext& request) noexcept;

    [[nodiscard]] static bool mayInspectFromAdb(
        core::SubsystemId id) noexcept;
};

}
