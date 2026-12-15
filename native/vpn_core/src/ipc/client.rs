use crate::ipc::policy::{max_payload_bytes_for_opcode, SubsystemOpcode};
use crate::ipc::protocol::{
    CommandReply, DiagnosticsReading, LegacyOperation, LegacyReply, ProtocolError,
    SessionTargetPayload, VpnMetricsPayload, MAX_SUBSYSTEM_ID, MIN_SUBSYSTEM_ID,
};
#[cfg(any(target_os = "linux", target_os = "android"))]
use crate::ipc::framing::{
    read_legacy_frame_from, read_v2_frame_from, write_legacy_frame_to, write_v2_frame_to,
    FramingIoError,
};
#[cfg(any(target_os = "linux", target_os = "android"))]
use crate::ipc::protocol::{
    build_legacy_request, decode_legacy_response, parse_and_verify_daemon_status,
    socket_abstract_name, V2Packet, CLIENT_METRICS_TIMEOUT_MS, CLIENT_PROBE_TIMEOUT_MS,
    MAX_VPN_METRICS_PAYLOAD_BYTES, NETWORK_SUBSYSTEM_ID, ROOT_UID, SHELL_UID,
};
use std::sync::atomic::{AtomicU32, Ordering};

#[cfg(any(target_os = "linux", target_os = "android"))]
static METRICS_SEQUENCE: AtomicU32 = AtomicU32::new(1);

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DaemonProbeOwner {
    Absent = 0,
    Shell = 1,
    Root = 2,
    AccessDenied = 3,
    Unverified = 4,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DaemonProbeOutcome {
    pub owner: DaemonProbeOwner,
    pub status: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum IpcClientError {
    InvalidInput,
    NotRunning,
    AccessDenied,
    PeerUnauthorized,
    Timeout,
    Protocol(ProtocolError),
    Io(i32),
}

#[cfg_attr(not(any(target_os = "linux", target_os = "android")), allow(dead_code))]
fn next_nonzero_sequence(counter: &AtomicU32) -> u32 {
    loop {
        let candidate = counter.fetch_add(1, Ordering::Relaxed);
        if candidate != 0 {
            return candidate;
        }
    }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
mod unix_client {
    use super::*;
    use crate::ipc::framing::SocketFdStream;
    use crate::ipc::peercred::{is_daemon_authorized, read_peer_credentials, PeerCredentials};
    use std::io;
    use std::mem;

    pub(super) struct OwnedSocket {
        fd: libc::c_int,
        peer: PeerCredentials,
    }

    impl OwnedSocket {
        #[inline]
        pub(super) fn stream(&self) -> SocketFdStream {
            SocketFdStream::new(self.fd)
        }

        #[inline]
        pub(super) const fn peer(&self) -> PeerCredentials {
            self.peer
        }
    }

    impl Drop for OwnedSocket {
        fn drop(&mut self) {
            if self.fd >= 0 {
                // SAFETY: OwnedSocket exclusively owns `self.fd`.
                unsafe { libc::close(self.fd) };
                self.fd = -1;
            }
        }
    }

    fn set_socket_timeout(fd: libc::c_int, option: libc::c_int, timeout_ms: u64) -> Result<(), i32> {
        let clamped_ms = timeout_ms.clamp(50, 30_000);
        let tv = libc::timeval {
            tv_sec: (clamped_ms / 1_000) as libc::time_t,
            tv_usec: ((clamped_ms % 1_000) * 1_000) as libc::suseconds_t,
        };
        // SAFETY: `tv` is a valid `libc::timeval` of size `size_of::<libc::timeval>()`.
        let rc = unsafe {
            libc::setsockopt(
                fd,
                libc::SOL_SOCKET,
                option,
                (&tv as *const libc::timeval).cast::<libc::c_void>(),
                mem::size_of::<libc::timeval>() as libc::socklen_t,
            )
        };
        if rc == 0 {
            Ok(())
        } else {
            Err(io::Error::last_os_error()
                .raw_os_error()
                .unwrap_or(libc::EINVAL))
        }
    }

    pub(super) fn map_errno(errno: i32) -> IpcClientError {
        match errno {
            libc::ECONNREFUSED | libc::ENOENT => IpcClientError::NotRunning,
            libc::EACCES | libc::EPERM => IpcClientError::AccessDenied,
            libc::EAGAIN | libc::EWOULDBLOCK | libc::ETIMEDOUT => IpcClientError::Timeout,
            other => IpcClientError::Io(other),
        }
    }

    pub(super) fn map_framing_error(err: FramingIoError) -> IpcClientError {
        match err {
            FramingIoError::Protocol(p) => IpcClientError::Protocol(p),
            FramingIoError::Io(io_err) => match io_err.kind() {
                io::ErrorKind::TimedOut | io::ErrorKind::WouldBlock => IpcClientError::Timeout,
                io::ErrorKind::PermissionDenied => IpcClientError::AccessDenied,
                io::ErrorKind::ConnectionRefused | io::ErrorKind::NotFound => {
                    IpcClientError::NotRunning
                }
                _ => match io_err.raw_os_error() {
                    Some(code) => map_errno(code),
                    None => IpcClientError::Io(libc::EIO),
                },
            },
        }
    }

    pub(super) fn connect_authorized_daemon(
        client_uid: u32,
        timeout_ms: u64,
    ) -> Result<OwnedSocket, IpcClientError> {
        let name = socket_abstract_name(client_uid).ok_or(IpcClientError::InvalidInput)?;

        // SAFETY: Standard POSIX `socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0)`.
        let fd = unsafe { libc::socket(libc::AF_UNIX, libc::SOCK_STREAM | libc::SOCK_CLOEXEC, 0) };
        if fd < 0 {
            let err = io::Error::last_os_error()
                .raw_os_error()
                .unwrap_or(libc::EIO);
            return Err(map_errno(err));
        }

        let mut guard = OwnedSocket {
            fd,
            peer: PeerCredentials::default(),
        };

        if let Err(err) = set_socket_timeout(guard.fd, libc::SO_SNDTIMEO, timeout_ms) {
            return Err(map_errno(err));
        }
        if let Err(err) = set_socket_timeout(guard.fd, libc::SO_RCVTIMEO, timeout_ms) {
            return Err(map_errno(err));
        }

        // SAFETY: Zero-initialized `sockaddr_un` is valid before setting `sun_family` and `sun_path`.
        let mut addr: libc::sockaddr_un = unsafe { mem::zeroed() };
        addr.sun_family = libc::AF_UNIX as libc::sa_family_t;
        let name_bytes = name.as_bytes();
        // Abstract namespace socket starts with leading NUL byte at sun_path[0].
        addr.sun_path[0] = 0;
        for (idx, &byte) in name_bytes.iter().enumerate() {
            addr.sun_path[idx + 1] = byte as libc::c_char;
        }
        let sun_path_offset = std::mem::offset_of!(libc::sockaddr_un, sun_path);
        let addr_len = (sun_path_offset + 1 + name_bytes.len()) as libc::socklen_t;

        // SAFETY: `addr` is initialized for `addr_len` bytes.
        let rc = unsafe {
            libc::connect(
                guard.fd,
                (&addr as *const libc::sockaddr_un).cast::<libc::sockaddr>(),
                addr_len,
            )
        };
        if rc != 0 {
            let err = io::Error::last_os_error()
                .raw_os_error()
                .unwrap_or(libc::EIO);
            return Err(map_errno(err));
        }

        let peer = read_peer_credentials(guard.fd).map_err(|_| IpcClientError::PeerUnauthorized)?;
        if !is_daemon_authorized(peer) {
            return Err(IpcClientError::PeerUnauthorized);
        }
        guard.peer = peer;
        Ok(guard)
    }

    pub(super) fn current_uid() -> u32 {
        // SAFETY: `getuid()` is always safe and infallible on Linux/Android.
        unsafe { libc::getuid() as u32 }
    }
}

/// Publishes best-effort VPN telemetry to `gb_masterd` over the authorized abstract socket.
/// Verifies daemon `SO_PEERCRED` and validates the GBMD v2 reply header, sequence, CRC32, and status.
pub fn publish_vpn_metrics(metrics: &VpnMetricsPayload) -> bool {
    #[cfg(not(any(target_os = "linux", target_os = "android")))]
    {
        let _ = metrics;
        false
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        let mut payload_buf = [0u8; MAX_VPN_METRICS_PAYLOAD_BYTES];
        let Some(payload_len) = metrics.format_kv_into(&mut payload_buf) else {
            return false;
        };
        let client_uid = unix_client::current_uid();
        let Ok(sock) = unix_client::connect_authorized_daemon(client_uid, CLIENT_METRICS_TIMEOUT_MS)
        else {
            return false;
        };

        let seq = next_nonzero_sequence(&METRICS_SEQUENCE);
        let request = V2Packet::request(
            NETWORK_SUBSYSTEM_ID,
            SubsystemOpcode::PublishVpnMetrics.as_u16(),
            seq,
            payload_buf[..payload_len].to_vec(),
        );

        let mut stream = sock.stream();
        if write_v2_frame_to(&mut stream, &request).is_err() {
            return false;
        }
        let Ok(reply_pkt) = read_v2_frame_from(&mut stream) else {
            return false;
        };
        CommandReply::decode_reply(
            &reply_pkt,
            NETWORK_SUBSYSTEM_ID,
            SubsystemOpcode::PublishVpnMetrics.as_u16(),
            seq,
        )
        .map(|reply| reply.is_ok())
        .unwrap_or(false)
    }
}

/// Probes `@gamebooster_master_v1_<client_uid>` with `SO_PEERCRED` + Legacy v1 STATUS validation.
pub fn probe_master_daemon(client_uid: u32) -> DaemonProbeOutcome {
    #[cfg(not(any(target_os = "linux", target_os = "android")))]
    {
        let _ = client_uid;
        DaemonProbeOutcome {
            owner: DaemonProbeOwner::Absent,
            status: String::new(),
        }
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        let sock = match unix_client::connect_authorized_daemon(client_uid, CLIENT_PROBE_TIMEOUT_MS) {
            Ok(s) => s,
            Err(IpcClientError::NotRunning) => {
                return DaemonProbeOutcome {
                    owner: DaemonProbeOwner::Absent,
                    status: String::new(),
                };
            }
            Err(IpcClientError::AccessDenied) => {
                return DaemonProbeOutcome {
                    owner: DaemonProbeOwner::AccessDenied,
                    status: String::new(),
                };
            }
            Err(_) => {
                return DaemonProbeOutcome {
                    owner: DaemonProbeOwner::Unverified,
                    status: String::new(),
                };
            }
        };

        let mut stream = sock.stream();
        let req = build_legacy_request(LegacyOperation::Status);
        if write_legacy_frame_to(&mut stream, &req).is_err() {
            return DaemonProbeOutcome {
                owner: DaemonProbeOwner::Unverified,
                status: String::new(),
            };
        }
        let Ok(raw_reply) = read_legacy_frame_from(&mut stream) else {
            return DaemonProbeOutcome {
                owner: DaemonProbeOwner::Unverified,
                status: String::new(),
            };
        };
        let Ok(decoded) = decode_legacy_response(&raw_reply, LegacyOperation::Status) else {
            return DaemonProbeOutcome {
                owner: DaemonProbeOwner::Unverified,
                status: String::new(),
            };
        };
        if !decoded.is_ok() {
            return DaemonProbeOutcome {
                owner: DaemonProbeOwner::Unverified,
                status: String::new(),
            };
        }
        let peer_uid = sock.peer().uid;
        let Some(verified) = parse_and_verify_daemon_status(&decoded.message, peer_uid) else {
            return DaemonProbeOutcome {
                owner: DaemonProbeOwner::Unverified,
                status: String::new(),
            };
        };
        let owner = match verified.owner_uid {
            ROOT_UID => DaemonProbeOwner::Root,
            SHELL_UID => DaemonProbeOwner::Shell,
            _ => DaemonProbeOwner::Unverified,
        };
        DaemonProbeOutcome {
            owner,
            status: decoded.message,
        }
    }
}

pub fn send_legacy_control(
    client_uid: u32,
    operation: LegacyOperation,
    timeout_ms: u64,
) -> Result<LegacyReply, IpcClientError> {
    #[cfg(not(any(target_os = "linux", target_os = "android")))]
    {
        let _ = (client_uid, operation, timeout_ms);
        Err(IpcClientError::NotRunning)
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        let sock = unix_client::connect_authorized_daemon(client_uid, timeout_ms)?;
        let mut stream = sock.stream();
        let req = build_legacy_request(operation);
        write_legacy_frame_to(&mut stream, &req).map_err(unix_client::map_framing_error)?;
        let raw = read_legacy_frame_from(&mut stream).map_err(unix_client::map_framing_error)?;
        decode_legacy_response(&raw, operation).map_err(IpcClientError::Protocol)
    }
}

pub fn read_diagnostics(
    client_uid: u32,
    subsystem_id: u16,
    sequence: u32,
    timeout_ms: u64,
) -> Result<DiagnosticsReading, IpcClientError> {
    if !(MIN_SUBSYSTEM_ID..=MAX_SUBSYSTEM_ID).contains(&subsystem_id) || sequence == 0 {
        return Err(IpcClientError::InvalidInput);
    }

    #[cfg(not(any(target_os = "linux", target_os = "android")))]
    {
        let _ = (client_uid, timeout_ms);
        Err(IpcClientError::NotRunning)
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        let sock = unix_client::connect_authorized_daemon(client_uid, timeout_ms)?;
        let mut stream = sock.stream();
        let req = V2Packet::request(
            subsystem_id,
            SubsystemOpcode::ReadDiagnostics.as_u16(),
            sequence,
            Vec::new(),
        );
        write_v2_frame_to(&mut stream, &req).map_err(unix_client::map_framing_error)?;
        let reply = read_v2_frame_from(&mut stream).map_err(unix_client::map_framing_error)?;
        DiagnosticsReading::decode_reply(
            &reply,
            subsystem_id,
            SubsystemOpcode::ReadDiagnostics.as_u16(),
            sequence,
        )
        .map_err(IpcClientError::Protocol)
    }
}

pub fn send_v2_command(
    client_uid: u32,
    subsystem_id: u16,
    opcode: u16,
    payload: &[u8],
    sequence: u32,
    timeout_ms: u64,
) -> Result<CommandReply, IpcClientError> {
    let is_session = opcode == SubsystemOpcode::SessionStart.as_u16()
        || opcode == SubsystemOpcode::SessionStop.as_u16();
    if is_session {
        if subsystem_id != 0 {
            return Err(IpcClientError::InvalidInput);
        }
    } else if !(MIN_SUBSYSTEM_ID..=MAX_SUBSYSTEM_ID).contains(&subsystem_id) {
        return Err(IpcClientError::InvalidInput);
    }
    if sequence == 0 || payload.len() > max_payload_bytes_for_opcode(opcode) {
        return Err(IpcClientError::InvalidInput);
    }

    #[cfg(not(any(target_os = "linux", target_os = "android")))]
    {
        let _ = (client_uid, timeout_ms);
        Err(IpcClientError::NotRunning)
    }

    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        let sock = unix_client::connect_authorized_daemon(client_uid, timeout_ms)?;
        let mut stream = sock.stream();
        let req = V2Packet::request(subsystem_id, opcode, sequence, payload.to_vec());
        write_v2_frame_to(&mut stream, &req).map_err(unix_client::map_framing_error)?;
        let reply = read_v2_frame_from(&mut stream).map_err(unix_client::map_framing_error)?;
        CommandReply::decode_reply(&reply, subsystem_id, opcode, sequence)
            .map_err(IpcClientError::Protocol)
    }
}

pub fn send_session_update(
    client_uid: u32,
    session: &SessionTargetPayload,
    sequence: u32,
    timeout_ms: u64,
) -> Result<CommandReply, IpcClientError> {
    let opcode = if session.active {
        SubsystemOpcode::SessionStart.as_u16()
    } else {
        SubsystemOpcode::SessionStop.as_u16()
    };
    let payload = session.encode_kv_payload();
    send_v2_command(client_uid, 0, opcode, &payload, sequence, timeout_ms)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sequence_generator_skips_zero_on_wraparound() {
        let counter = AtomicU32::new(u32::MAX);
        assert_eq!(next_nonzero_sequence(&counter), u32::MAX);
        assert_eq!(next_nonzero_sequence(&counter), 1);
    }

    #[test]
    fn send_v2_command_rejects_invalid_subsystem_and_oversized_payloads() {
        assert_eq!(
            send_v2_command(10_123, 0, SubsystemOpcode::Query.as_u16(), &[], 1, 500),
            Err(IpcClientError::InvalidInput)
        );
        assert_eq!(
            send_v2_command(10_123, 18, SubsystemOpcode::Query.as_u16(), &[], 1, 500),
            Err(IpcClientError::InvalidInput)
        );
        assert_eq!(
            send_v2_command(
                10_123,
                1,
                SubsystemOpcode::ApplyTuning.as_u16(),
                &[b'a'; 257],
                1,
                500
            ),
            Err(IpcClientError::InvalidInput)
        );
        assert_eq!(
            send_v2_command(10_123, 1, SubsystemOpcode::SessionStart.as_u16(), b"profile=1", 1, 500),
            Err(IpcClientError::InvalidInput)
        );
    }
}
