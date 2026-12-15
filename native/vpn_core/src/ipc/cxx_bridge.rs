#[cfg(any(target_os = "linux", target_os = "android"))]
use crate::ipc::framing::SocketFdStream;
use crate::ipc::framing::{read_transport_frame_from, write_legacy_frame_to, write_v2_frame_to};
use crate::ipc::peercred::{is_client_authorized, read_peer_credentials, PeerCredentials};
use crate::ipc::policy::{
    evaluate_command, may_inspect_from_adb as policy_may_inspect_from_adb,
    validate_request_envelope, NativePrivilege, SubsystemCommandContext, SubsystemId,
};
use crate::ipc::protocol::{
    build_legacy_reply, socket_abstract_name as protocol_socket_name, DiagnosticsReading,
    IncomingFrame, LegacyOperation, SessionTargetPayload, V2Packet, LEGACY_MAGIC,
    LEGACY_PROTOCOL_VERSION, SERVER_IO_TIMEOUT_MS,
};

#[cxx::bridge(namespace = "gb::ipc::rs")]
pub(crate) mod ffi {
    #[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
    struct PeerCred {
        pid: i32,
        uid: u32,
        gid: u32,
    }

    #[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
    struct PeerAuthResult {
        ok: bool,
        peer: PeerCred,
    }

    #[derive(Clone, Debug, Default, PartialEq, Eq)]
    struct V2PacketData {
        flags: u8,
        subsystem_id: u16,
        opcode: u16,
        sequence: u32,
        payload: Vec<u8>,
    }

    #[derive(Clone, Debug, Default, PartialEq, Eq)]
    struct TransportFrameData {
        ok: bool,
        is_v2: bool,
        legacy: Vec<u8>,
        v2: V2PacketData,
    }

    #[derive(Clone, Debug, Default, PartialEq, Eq)]
    struct LegacyDispatchOutcome {
        reply: Vec<u8>,
        shutdown: bool,
    }

    #[derive(Clone, Debug, Default, PartialEq, Eq)]
    struct ValidatedSessionData {
        active: bool,
        profile: u8,
        target_pid: i32,
        package_name: String,
    }

    #[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
    struct PolicyEvalInput {
        daemon_privilege: u8,
        subsystem_id: u16,
        opcode: u16,
        flags: u8,
        payload_bytes: usize,
        registered: bool,
        initialized: bool,
        supported: bool,
    }

    extern "Rust" {
        fn read_and_authorize_client_peer(fd: i32, authorized_app_uid: u32) -> PeerAuthResult;
        fn is_client_peer_authorized(peer: &PeerCred, authorized_app_uid: u32) -> bool;
        fn socket_abstract_name(client_uid: u32) -> String;
        fn server_io_timeout_ms() -> u64;
        fn read_transport_frame_fd(fd: i32) -> TransportFrameData;
        fn write_v2_frame_fd(fd: i32, packet: &V2PacketData) -> bool;
        fn write_legacy_frame_fd(fd: i32, payload: &[u8]) -> bool;
        fn dispatch_legacy_request(
            request: &[u8],
            daemon_uid: u32,
            daemon_pid: i32,
            uptime_seconds: u64,
            allow_shutdown: bool,
        ) -> LegacyDispatchOutcome;
        fn privilege_from_uid(uid: u32) -> u8;
        fn may_inspect_from_adb(subsystem_id: u16) -> bool;
        fn validate_v2_envelope(
            daemon_privilege: u8,
            subsystem_id: u16,
            opcode: u16,
            flags: u8,
            payload_bytes: usize,
        ) -> u8;
        fn evaluate_subsystem_policy(input: &PolicyEvalInput) -> u8;
        fn parse_session_start_payload(payload: &[u8]) -> ValidatedSessionData;
        fn encode_diagnostics_ok_payload(
            state: u8,
            supported: bool,
            cycles: u64,
            errors: u64,
        ) -> Vec<u8>;
    }
}

fn to_peer_credentials(peer: &ffi::PeerCred) -> PeerCredentials {
    PeerCredentials {
        pid: peer.pid,
        uid: peer.uid,
        gid: peer.gid,
    }
}

fn read_and_authorize_client_peer(fd: i32, authorized_app_uid: u32) -> ffi::PeerAuthResult {
    let Ok(peer) = read_peer_credentials(fd) else {
        return ffi::PeerAuthResult::default();
    };
    if !is_client_authorized(peer, authorized_app_uid) {
        return ffi::PeerAuthResult::default();
    }
    ffi::PeerAuthResult {
        ok: true,
        peer: ffi::PeerCred {
            pid: peer.pid,
            uid: peer.uid,
            gid: peer.gid,
        },
    }
}

fn is_client_peer_authorized(peer: &ffi::PeerCred, authorized_app_uid: u32) -> bool {
    is_client_authorized(to_peer_credentials(peer), authorized_app_uid)
}

fn socket_abstract_name(client_uid: u32) -> String {
    protocol_socket_name(client_uid).unwrap_or_default()
}

fn server_io_timeout_ms() -> u64 {
    SERVER_IO_TIMEOUT_MS
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn read_transport_frame_fd(fd: i32) -> ffi::TransportFrameData {
    let mut stream = SocketFdStream::new(fd);
    match read_transport_frame_from(&mut stream) {
        Ok(IncomingFrame::GbmdV2(pkt)) => ffi::TransportFrameData {
            ok: true,
            is_v2: true,
            legacy: Vec::new(),
            v2: ffi::V2PacketData {
                flags: pkt.flags,
                subsystem_id: pkt.subsystem_id,
                opcode: pkt.opcode,
                sequence: pkt.sequence,
                payload: pkt.payload,
            },
        },
        Ok(IncomingFrame::LegacyV1(bytes)) => ffi::TransportFrameData {
            ok: true,
            is_v2: false,
            legacy: bytes,
            v2: ffi::V2PacketData::default(),
        },
        Err(_) => ffi::TransportFrameData::default(),
    }
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn read_transport_frame_fd(_fd: i32) -> ffi::TransportFrameData {
    let _ = read_transport_frame_from::<std::io::Empty>;
    let _ = IncomingFrame::LegacyV1(Vec::new());
    ffi::TransportFrameData::default()
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn write_v2_frame_fd(fd: i32, packet: &ffi::V2PacketData) -> bool {
    let mut stream = SocketFdStream::new(fd);
    let owned = V2Packet {
        flags: packet.flags,
        subsystem_id: packet.subsystem_id,
        opcode: packet.opcode,
        sequence: packet.sequence,
        payload: packet.payload.clone(),
    };
    write_v2_frame_to(&mut stream, &owned).is_ok()
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn write_v2_frame_fd(_fd: i32, _packet: &ffi::V2PacketData) -> bool {
    let _ = write_v2_frame_to::<std::io::Sink>;
    let _ = V2Packet::request(0, 0, 0, Vec::new());
    false
}

#[cfg(any(target_os = "linux", target_os = "android"))]
fn write_legacy_frame_fd(fd: i32, payload: &[u8]) -> bool {
    let mut stream = SocketFdStream::new(fd);
    write_legacy_frame_to(&mut stream, payload).is_ok()
}

#[cfg(not(any(target_os = "linux", target_os = "android")))]
fn write_legacy_frame_fd(_fd: i32, _payload: &[u8]) -> bool {
    let _ = write_legacy_frame_to::<std::io::Sink>;
    false
}

fn dispatch_legacy_request(
    request: &[u8],
    daemon_uid: u32,
    daemon_pid: i32,
    uptime_seconds: u64,
    allow_shutdown: bool,
) -> ffi::LegacyDispatchOutcome {
    let opcode = request.get(3).copied().unwrap_or(0);
    let valid = request.len() == 4
        && request[0] == LEGACY_MAGIC[0]
        && request[1] == LEGACY_MAGIC[1]
        && request[2] == LEGACY_PROTOCOL_VERSION;

    if !valid {
        return ffi::LegacyDispatchOutcome {
            reply: build_legacy_reply(opcode, 1, "invalid-frame"),
            shutdown: false,
        };
    }

    match LegacyOperation::from_u8(opcode) {
        Some(LegacyOperation::Ping) => ffi::LegacyDispatchOutcome {
            reply: build_legacy_reply(opcode, 0, "pong"),
            shutdown: false,
        },
        Some(LegacyOperation::Status) => {
            let msg = format!("ready uid={daemon_uid} pid={daemon_pid} uptime={uptime_seconds}");
            ffi::LegacyDispatchOutcome {
                reply: build_legacy_reply(opcode, 0, &msg),
                shutdown: false,
            }
        }
        Some(LegacyOperation::Shutdown) => {
            if allow_shutdown {
                ffi::LegacyDispatchOutcome {
                    reply: build_legacy_reply(opcode, 0, "stopping"),
                    shutdown: true,
                }
            } else {
                ffi::LegacyDispatchOutcome {
                    reply: build_legacy_reply(opcode, 2, "operation-denied"),
                    shutdown: false,
                }
            }
        }
        None => ffi::LegacyDispatchOutcome {
            reply: build_legacy_reply(opcode, 2, "operation-denied"),
            shutdown: false,
        },
    }
}

fn privilege_from_uid(uid: u32) -> u8 {
    NativePrivilege::from_effective_uid(uid) as u8
}

fn may_inspect_from_adb(subsystem_id: u16) -> bool {
    SubsystemId::from_u16(subsystem_id)
        .map(policy_may_inspect_from_adb)
        .unwrap_or(false)
}

fn validate_v2_envelope(
    daemon_privilege: u8,
    subsystem_id: u16,
    opcode: u16,
    flags: u8,
    payload_bytes: usize,
) -> u8 {
    validate_request_envelope(
        NativePrivilege::from_u8(daemon_privilege),
        subsystem_id,
        opcode,
        flags,
        payload_bytes,
    )
    .as_u8()
}

fn evaluate_subsystem_policy(input: &ffi::PolicyEvalInput) -> u8 {
    evaluate_command(SubsystemCommandContext {
        daemon_privilege: NativePrivilege::from_u8(input.daemon_privilege),
        subsystem_id: input.subsystem_id,
        opcode: input.opcode,
        flags: input.flags,
        payload_bytes: input.payload_bytes,
        registered: input.registered,
        initialized: input.initialized,
        supported: input.supported,
    })
    .as_u8()
}

fn parse_session_start_payload(payload: &[u8]) -> ffi::ValidatedSessionData {
    let parsed = SessionTargetPayload::parse_start_payload(payload);
    ffi::ValidatedSessionData {
        active: parsed.active,
        profile: parsed.profile,
        target_pid: parsed.target_pid,
        package_name: parsed.package_name,
    }
}

fn encode_diagnostics_ok_payload(
    state: u8,
    supported: bool,
    cycles: u64,
    errors: u64,
) -> Vec<u8> {
    DiagnosticsReading::encode_ok_payload(state, supported, cycles, errors).to_vec()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ipc::protocol::build_legacy_request;

    #[test]
    fn legacy_dispatch_handles_ping_status_shutdown_and_invalid() {
        let ping = dispatch_legacy_request(
            &build_legacy_request(LegacyOperation::Ping),
            2000,
            77,
            10,
            true,
        );
        assert!(!ping.shutdown);
        assert_eq!(&ping.reply, b"GB\x01\x01\x00pong");

        let status = dispatch_legacy_request(
            &build_legacy_request(LegacyOperation::Status),
            0,
            42,
            123,
            true,
        );
        assert!(!status.shutdown);
        assert_eq!(&status.reply[5..], b"ready uid=0 pid=42 uptime=123");

        let denied = dispatch_legacy_request(
            &build_legacy_request(LegacyOperation::Shutdown),
            0,
            42,
            123,
            false,
        );
        assert!(!denied.shutdown);
        assert_eq!(denied.reply[4], 2);
        assert_eq!(&denied.reply[5..], b"operation-denied");

        let allowed = dispatch_legacy_request(
            &build_legacy_request(LegacyOperation::Shutdown),
            0,
            42,
            123,
            true,
        );
        assert!(allowed.shutdown);
        assert_eq!(allowed.reply[4], 0);
        assert_eq!(&allowed.reply[5..], b"stopping");
    }
}
