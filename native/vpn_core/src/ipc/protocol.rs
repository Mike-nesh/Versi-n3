use std::fmt::Write as _;

pub const LEGACY_MAGIC: [u8; 2] = *b"GB";
pub const LEGACY_PROTOCOL_VERSION: u8 = 1;
pub const LEGACY_MIN_FRAME_BYTES: usize = 4;
pub const LEGACY_MAX_FRAME_BYTES: usize = 4_096;

pub const GBMD_MAGIC: [u8; 4] = *b"GBMD";
pub const GBMD_PROTOCOL_VERSION: u8 = 2;
pub const GBMD_HEADER_BYTES: usize = 20;
pub const GBMD_TRAILER_BYTES: usize = 4;
pub const GBMD_MAX_PAYLOAD_BYTES: usize = 65_536;
pub const GBMD_MAX_ENCODED_BYTES: usize =
    GBMD_HEADER_BYTES + GBMD_MAX_PAYLOAD_BYTES + GBMD_TRAILER_BYTES;

pub const GBMD_REQUEST_FLAG: u8 = 0x00;
pub const GBMD_RESPONSE_FLAG: u8 = 0x80;
pub const GBMD_DIAGNOSTICS_OK_PAYLOAD_BYTES: usize = 19;

pub const MAX_DEFAULT_PAYLOAD_BYTES: usize = 256;
pub const MAX_VPN_METRICS_PAYLOAD_BYTES: usize = 512;
pub const MAX_PACKAGE_NAME_BYTES: usize = 160;
pub const MAX_VALID_PID: i32 = 4_194_304;
pub const MAX_PROFILE_ORDINAL: u8 = 3;

pub const MIN_SUBSYSTEM_ID: u16 = 1;
pub const MAX_SUBSYSTEM_ID: u16 = 17;
pub const NETWORK_SUBSYSTEM_ID: u16 = 9;
pub const TELEMETRY_SUBSYSTEM_ID: u16 = 11;

pub const ROOT_UID: u32 = 0;
pub const SHELL_UID: u32 = 2_000;
pub const MIN_AUTHORIZED_APP_UID: u32 = 10_000;

pub const SOCKET_NAME_PREFIX: &str = "gamebooster_master_v1_";

pub const SERVER_IO_TIMEOUT_MS: u64 = 3_000;
pub const CLIENT_COMMAND_TIMEOUT_MS: u64 = 3_000;
pub const CLIENT_PROBE_TIMEOUT_MS: u64 = 500;
pub const CLIENT_METRICS_TIMEOUT_MS: u64 = 150;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProtocolError {
    InvalidHeader,
    OversizedPayload,
    IntegrityFailure,
    InvalidStatus,
    InvalidReply,
    BufferTooSmall,
    BufferFull,
    InvalidUtf8,
}

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LegacyOperation {
    Ping = 1,
    Status = 2,
    Shutdown = 3,
}

impl LegacyOperation {
    #[inline]
    pub const fn from_u8(value: u8) -> Option<Self> {
        match value {
            1 => Some(Self::Ping),
            2 => Some(Self::Status),
            3 => Some(Self::Shutdown),
            _ => None,
        }
    }

    #[inline]
    pub const fn as_u8(self) -> u8 {
        self as u8
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LegacyReply {
    pub operation: u8,
    pub status: u8,
    pub message: String,
}

impl LegacyReply {
    #[inline]
    pub const fn is_ok(&self) -> bool {
        self.status == 0
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct V2Packet {
    pub flags: u8,
    pub subsystem_id: u16,
    pub opcode: u16,
    pub sequence: u32,
    pub payload: Vec<u8>,
}

impl V2Packet {
    pub fn request(subsystem_id: u16, opcode: u16, sequence: u32, payload: Vec<u8>) -> Self {
        Self {
            flags: GBMD_REQUEST_FLAG,
            subsystem_id,
            opcode,
            sequence,
            payload,
        }
    }

    pub fn response(subsystem_id: u16, opcode: u16, sequence: u32, payload: Vec<u8>) -> Self {
        Self {
            flags: GBMD_RESPONSE_FLAG,
            subsystem_id,
            opcode,
            sequence,
            payload,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum IncomingFrame {
    LegacyV1(Vec<u8>),
    GbmdV2(V2Packet),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DiagnosticsReading {
    pub subsystem_id: u16,
    pub status: u8,
    pub state: Option<u8>,
    pub supported: Option<bool>,
    pub cycles: Option<u64>,
    pub errors: Option<u64>,
}

impl DiagnosticsReading {
    #[inline]
    pub const fn is_ok(&self) -> bool {
        self.status == 0
    }

    pub fn encode_ok_payload(state: u8, supported: bool, cycles: u64, errors: u64) -> [u8; 19] {
        let mut out = [0u8; GBMD_DIAGNOSTICS_OK_PAYLOAD_BYTES];
        out[0] = 0;
        out[1] = state;
        out[2] = u8::from(supported);
        out[3..11].copy_from_slice(&cycles.to_le_bytes());
        out[11..19].copy_from_slice(&errors.to_le_bytes());
        out
    }

    pub fn decode_reply(
        packet: &V2Packet,
        expected_subsystem_id: u16,
        expected_opcode: u16,
        expected_sequence: u32,
    ) -> Result<Self, ProtocolError> {
        if packet.flags != GBMD_RESPONSE_FLAG
            || packet.subsystem_id != expected_subsystem_id
            || packet.opcode != expected_opcode
            || packet.sequence != expected_sequence
        {
            return Err(ProtocolError::InvalidReply);
        }
        let (&status, rest) = packet.payload.split_first().ok_or(ProtocolError::InvalidReply)?;
        if status > 6 {
            return Err(ProtocolError::InvalidStatus);
        }
        if status != 0 {
            if !rest.is_empty() {
                return Err(ProtocolError::InvalidReply);
            }
            return Ok(Self {
                subsystem_id: expected_subsystem_id,
                status,
                state: None,
                supported: None,
                cycles: None,
                errors: None,
            });
        }
        if packet.payload.len() != GBMD_DIAGNOSTICS_OK_PAYLOAD_BYTES {
            return Err(ProtocolError::InvalidReply);
        }
        let state = packet.payload[1];
        let support = packet.payload[2];
        if state > 4 || support > 1 {
            return Err(ProtocolError::InvalidReply);
        }
        let cycles = u64::from_le_bytes(
            packet.payload[3..11]
                .try_into()
                .map_err(|_| ProtocolError::InvalidReply)?,
        );
        let errors = u64::from_le_bytes(
            packet.payload[11..19]
                .try_into()
                .map_err(|_| ProtocolError::InvalidReply)?,
        );
        Ok(Self {
            subsystem_id: expected_subsystem_id,
            status,
            state: Some(state),
            supported: Some(support == 1),
            cycles: Some(cycles),
            errors: Some(errors),
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CommandReply {
    pub subsystem_id: u16,
    pub opcode: u16,
    pub status: u8,
    pub body: Vec<u8>,
}

impl CommandReply {
    #[inline]
    pub const fn is_ok(&self) -> bool {
        self.status == 0
    }

    pub fn decode_reply(
        packet: &V2Packet,
        expected_subsystem_id: u16,
        expected_opcode: u16,
        expected_sequence: u32,
    ) -> Result<Self, ProtocolError> {
        if packet.flags != GBMD_RESPONSE_FLAG
            || packet.subsystem_id != expected_subsystem_id
            || packet.opcode != expected_opcode
            || packet.sequence != expected_sequence
        {
            return Err(ProtocolError::InvalidReply);
        }
        let (&status, rest) = packet.payload.split_first().ok_or(ProtocolError::InvalidReply)?;
        if status > 6 {
            return Err(ProtocolError::InvalidStatus);
        }
        let body = if status == 0 {
            rest.to_vec()
        } else {
            Vec::new()
        };
        Ok(Self {
            subsystem_id: expected_subsystem_id,
            opcode: expected_opcode,
            status,
            body,
        })
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SessionTargetPayload {
    pub active: bool,
    pub profile: u8,
    pub target_pid: i32,
    pub package_name: String,
}

impl Default for SessionTargetPayload {
    fn default() -> Self {
        Self {
            active: false,
            profile: 0,
            target_pid: -1,
            package_name: String::new(),
        }
    }
}

impl SessionTargetPayload {
    pub fn encode_kv_payload(&self) -> Vec<u8> {
        if !self.active {
            return Vec::new();
        }
        let mut out = String::with_capacity(64);
        let clamped_profile = self.profile.min(MAX_PROFILE_ORDINAL);
        let _ = write!(&mut out, "profile={clamped_profile}");
        if self.target_pid > 1 && self.target_pid <= MAX_VALID_PID {
            let _ = write!(&mut out, ";pid={}", self.target_pid);
        }
        let trimmed_pkg = self.package_name.trim();
        if !trimmed_pkg.is_empty()
            && !trimmed_pkg
                .bytes()
                .any(|b| b == b';' || b == b'=' || b < 0x20 || b == 0x7f)
        {
            let truncated: String = trimmed_pkg.chars().take(MAX_PACKAGE_NAME_BYTES).collect();
            if truncated.len() <= MAX_PACKAGE_NAME_BYTES {
                let _ = write!(&mut out, ";pkg={truncated}");
            }
        }
        out.into_bytes()
    }

    pub fn parse_start_payload(payload: &[u8]) -> Self {
        let mut parsed = Self {
            active: true,
            ..Self::default()
        };
        let Ok(text) = std::str::from_utf8(payload) else {
            return parsed;
        };
        for pair in text.split(';') {
            let Some((raw_key, raw_val)) = pair.split_once('=') else {
                continue;
            };
            let key = raw_key.trim();
            let val = raw_val.trim();
            match key {
                "pid" => {
                    if let Ok(pid) = val.parse::<i64>() {
                        if pid > 1 && pid <= i64::from(MAX_VALID_PID) {
                            parsed.target_pid = pid as i32;
                        }
                    }
                }
                "profile" => {
                    if let Ok(profile) = val.parse::<u64>() {
                        if profile <= u64::from(MAX_PROFILE_ORDINAL) {
                            parsed.profile = profile as u8;
                        }
                    }
                }
                "pkg" => {
                    if !val.is_empty() && val.len() <= MAX_PACKAGE_NAME_BYTES {
                        parsed.package_name = val.to_string();
                    }
                }
                _ => {}
            }
        }
        parsed
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct VpnMetricsPayload {
    pub packets: u64,
    pub bytes: u64,
    pub dropped: u64,
    pub refused: u64,
    pub upload_bytes: u64,
    pub download_bytes: u64,
    pub active_tcp: u64,
    pub active_udp: u64,
    pub dns_hits: u64,
    pub dns_blocked: u64,
    pub ipv4_packets: u64,
    pub ipv6_packets: u64,
}

impl VpnMetricsPayload {
    /// Formats the 12 counters into a fixed stack buffer without heap allocations.
    pub fn format_kv_into(&self, out: &mut [u8; MAX_VPN_METRICS_PAYLOAD_BYTES]) -> Option<usize> {
        struct SliceWriter<'a> {
            buf: &'a mut [u8],
            pos: usize,
        }
        impl std::fmt::Write for SliceWriter<'_> {
            fn write_str(&mut self, s: &str) -> std::fmt::Result {
                let bytes = s.as_bytes();
                let next = self.pos.checked_add(bytes.len()).ok_or(std::fmt::Error)?;
                if next > self.buf.len() {
                    return Err(std::fmt::Error);
                }
                self.buf[self.pos..next].copy_from_slice(bytes);
                self.pos = next;
                Ok(())
            }
        }

        let mut writer = SliceWriter { buf: out, pos: 0 };
        write!(
            &mut writer,
            "packets={};bytes={};dropped={};refused={};upload_bytes={};download_bytes={};active_tcp={};active_udp={};dns_hits={};dns_blocked={};ipv4={};ipv6={}",
            self.packets,
            self.bytes,
            self.dropped,
            self.refused,
            self.upload_bytes,
            self.download_bytes,
            self.active_tcp,
            self.active_udp,
            self.dns_hits,
            self.dns_blocked,
            self.ipv4_packets,
            self.ipv6_packets,
        )
        .ok()?;
        (writer.pos > 0).then_some(writer.pos)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct DaemonStatusReply {
    pub owner_uid: u32,
    pub pid: u32,
    pub uptime_secs: u64,
}

pub const fn build_legacy_request(operation: LegacyOperation) -> [u8; 4] {
    [
        LEGACY_MAGIC[0],
        LEGACY_MAGIC[1],
        LEGACY_PROTOCOL_VERSION,
        operation.as_u8(),
    ]
}

pub fn build_legacy_reply(operation: u8, status: u8, message: &str) -> Vec<u8> {
    let mut out = Vec::with_capacity(5 + message.len());
    out.extend_from_slice(&LEGACY_MAGIC);
    out.push(LEGACY_PROTOCOL_VERSION);
    out.push(operation);
    out.push(status);
    out.extend_from_slice(message.as_bytes());
    out
}

pub fn decode_legacy_response(
    raw: &[u8],
    expected_operation: LegacyOperation,
) -> Result<LegacyReply, ProtocolError> {
    if raw.len() < 5 || raw.len() > LEGACY_MAX_FRAME_BYTES {
        return Err(ProtocolError::InvalidReply);
    }
    if raw[0] != LEGACY_MAGIC[0]
        || raw[1] != LEGACY_MAGIC[1]
        || raw[2] != LEGACY_PROTOCOL_VERSION
        || raw[3] != expected_operation.as_u8()
    {
        return Err(ProtocolError::InvalidReply);
    }
    let status = raw[4];
    let message = std::str::from_utf8(&raw[5..])
        .map_err(|_| ProtocolError::InvalidUtf8)?
        .to_string();
    Ok(LegacyReply {
        operation: expected_operation.as_u8(),
        status,
        message,
    })
}

/// Validates `"ready uid=(0|2000) pid=<positive> uptime=<non-negative>"` against the kernel-verified `peer_uid`.
pub fn parse_and_verify_daemon_status(
    message: &str,
    peer_uid: u32,
) -> Option<DaemonStatusReply> {
    let trimmed = message.trim();
    let rest = match peer_uid {
        ROOT_UID => trimmed.strip_prefix("ready uid=0 pid=")?,
        SHELL_UID => trimmed.strip_prefix("ready uid=2000 pid=")?,
        _ => return None,
    };
    let (pid_str, uptime_str) = rest.split_once(" uptime=")?;
    if pid_str.is_empty()
        || pid_str.starts_with('0')
        || !pid_str.bytes().all(|b| b.is_ascii_digit())
    {
        return None;
    }
    if uptime_str.is_empty() || !uptime_str.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let pid = pid_str.parse::<u32>().ok()?;
    if pid == 0 {
        return None;
    }
    let uptime_secs = uptime_str.parse::<u64>().ok()?;
    Some(DaemonStatusReply {
        owner_uid: peer_uid,
        pid,
        uptime_secs,
    })
}

pub fn socket_abstract_name(client_uid: u32) -> Option<String> {
    if client_uid < MIN_AUTHORIZED_APP_UID {
        return None;
    }
    let name = format!("{SOCKET_NAME_PREFIX}{client_uid}");
    // Linux sockaddr_un::sun_path is 108 bytes; abstract names consume 1 leading NUL + name.len().
    if name.len() + 1 > 108 {
        return None;
    }
    Some(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn daemon_status_parser_enforces_peer_uid_and_grammar() {
        let root = parse_and_verify_daemon_status("ready uid=0 pid=421 uptime=99", ROOT_UID)
            .expect("valid root status");
        assert_eq!(
            root,
            DaemonStatusReply {
                owner_uid: 0,
                pid: 421,
                uptime_secs: 99,
            }
        );

        let shell = parse_and_verify_daemon_status("ready uid=2000 pid=9001 uptime=0", SHELL_UID)
            .expect("valid shell status");
        assert_eq!(shell.owner_uid, SHELL_UID);
        assert_eq!(shell.pid, 9001);
        assert_eq!(shell.uptime_secs, 0);

        assert!(parse_and_verify_daemon_status("ready uid=0 pid=421 uptime=99", SHELL_UID).is_none());
        assert!(parse_and_verify_daemon_status("ready uid=2000 pid=0 uptime=1", SHELL_UID).is_none());
        assert!(parse_and_verify_daemon_status("ready uid=2000 pid=012 uptime=1", SHELL_UID).is_none());
        assert!(parse_and_verify_daemon_status("ready uid=2000 pid=12 uptime=1 extra", SHELL_UID).is_none());
    }

    #[test]
    fn vpn_metrics_kv_formats_without_truncation() {
        let payload = VpnMetricsPayload {
            packets: 100,
            bytes: 2048,
            dropped: 1,
            refused: 2,
            upload_bytes: 512,
            download_bytes: 1536,
            active_tcp: 3,
            active_udp: 4,
            dns_hits: 5,
            dns_blocked: 6,
            ipv4_packets: 90,
            ipv6_packets: 10,
        };
        let mut buf = [0u8; MAX_VPN_METRICS_PAYLOAD_BYTES];
        let len = payload.format_kv_into(&mut buf).expect("fits in 512 bytes");
        let text = std::str::from_utf8(&buf[..len]).expect("ascii");
        assert_eq!(
            text,
            "packets=100;bytes=2048;dropped=1;refused=2;upload_bytes=512;download_bytes=1536;active_tcp=3;active_udp=4;dns_hits=5;dns_blocked=6;ipv4=90;ipv6=10"
        );
    }

    #[test]
    fn session_payload_roundtrip_and_bounds() {
        let session = SessionTargetPayload {
            active: true,
            profile: 2,
            target_pid: 12_345,
            package_name: "com.example.game".to_string(),
        };
        let encoded = session.encode_kv_payload();
        let parsed = SessionTargetPayload::parse_start_payload(&encoded);
        assert_eq!(parsed, session);

        let invalid_pid = SessionTargetPayload::parse_start_payload(b"pid=1;profile=9;pkg=");
        assert_eq!(invalid_pid.target_pid, -1);
        assert_eq!(invalid_pid.profile, 0);
        assert!(invalid_pid.package_name.is_empty());
    }

    #[test]
    fn diagnostics_decode_handles_u64_full_range_and_denied_status() {
        let payload = DiagnosticsReading::encode_ok_payload(2, true, u64::MAX, 42);
        let pkt = V2Packet::response(11, 1, 7, payload.to_vec());
        let reading = DiagnosticsReading::decode_reply(&pkt, 11, 1, 7).expect("ok diagnostics");
        assert_eq!(reading.cycles, Some(u64::MAX));
        assert_eq!(reading.errors, Some(42));
        assert_eq!(reading.supported, Some(true));

        let denied_pkt = V2Packet::response(16, 1, 8, vec![4]);
        let denied = DiagnosticsReading::decode_reply(&denied_pkt, 16, 1, 8).expect("denied");
        assert_eq!(denied.status, 4);
        assert_eq!(denied.cycles, None);

        let malformed = V2Packet::response(16, 1, 8, vec![4, 0]);
        assert_eq!(
            DiagnosticsReading::decode_reply(&malformed, 16, 1, 8),
            Err(ProtocolError::InvalidReply)
        );
    }
}
