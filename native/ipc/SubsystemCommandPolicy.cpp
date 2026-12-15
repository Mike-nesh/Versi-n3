#include "ipc/SubsystemCommandPolicy.hpp"
#include "vpn_core/src/ipc/cxx_bridge.rs.h"

namespace gb::ipc {

NativePrivilege SubsystemCommandPolicy::fromEffectiveUid(
    std::uint32_t uid) noexcept {
    return static_cast<NativePrivilege>(rs::privilege_from_uid(uid));
}

bool SubsystemCommandPolicy::mayInspectFromAdb(
    core::SubsystemId id) noexcept {
    return rs::may_inspect_from_adb(static_cast<std::uint16_t>(id));
}

SubsystemCommandStatus SubsystemCommandPolicy::evaluate(
    const SubsystemCommandContext& request) noexcept {
    const rs::PolicyEvalInput input{
        static_cast<std::uint8_t>(request.daemonPrivilege),
        request.subsystemId,
        request.opcode,
        request.flags,
        request.payloadBytes,
        request.registered,
        request.initialized,
        request.supported,
    };
    return static_cast<SubsystemCommandStatus>(
        rs::evaluate_subsystem_policy(input));
}

}  // namespace gb::ipc
