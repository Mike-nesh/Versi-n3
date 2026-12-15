use crate::ipc::protocol::{
    IncomingFrame, ProtocolError, V2Packet, GBMD_HEADER_BYTES, GBMD_MAGIC, GBMD_MAX_ENCODED_BYTES,
    GBMD_MAX_PAYLOAD_BYTES, GBMD_PROTOCOL_VERSION, GBMD_TRAILER_BYTES, LEGACY_MAX_FRAME_BYTES,
    LEGACY_MIN_FRAME_BYTES,
};
use std::io::{self, Read, Write};

#[repr(u8)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FrameDecodeStatus {
    Waiting = 0,
    Complete = 1,
    Invalid = 2,
    Oversized = 3,
    IntegrityFailure = 4,
}

#[derive(Debug)]
pub enum FramingIoError {
    Io(io::Error),
    Protocol(ProtocolError),
}

impl From<io::Error> for FramingIoError {
    fn from(value: io::Error) -> Self {
        Self::Io(value)
    }
}

impl From<ProtocolError> for FramingIoError {
    fn from(value: ProtocolError) -> Self {
        Self::Protocol(value)
    }
}

#[inline]
pub fn crc32_ieee(data: &[u8]) -> u32 {
    crc32fast::hash(data)
}

#[inline]
pub const fn encoded_v2_size(payload_len: usize) -> Option<usize> {
    if payload_len > GBMD_MAX_PAYLOAD_BYTES {
        return None;
    }
    match GBMD_HEADER_BYTES.checked_add(payload_len) {
        Some(header_and_payload) => header_and_payload.checked_add(GBMD_TRAILER_BYTES),
        None => None,
    }
}

/// Encodes a GBMD v2 packet directly into `out` without heap allocation.
pub fn encode_v2_into(packet: &V2Packet, out: &mut [u8]) -> Result<usize, ProtocolError> {
    let total = encoded_v2_size(packet.payload.len()).ok_or(ProtocolError::OversizedPayload)?;
    if out.len() < total {
        return Err(ProtocolError::BufferTooSmall);
    }
    let payload_len = u32::try_from(packet.payload.len()).map_err(|_| ProtocolError::OversizedPayload)?;

    out[0..4].copy_from_slice(&GBMD_MAGIC);
    out[4] = GBMD_PROTOCOL_VERSION;
    out[5] = packet.flags;
    out[6..8].copy_from_slice(&packet.subsystem_id.to_le_bytes());
    out[8..10].copy_from_slice(&packet.opcode.to_le_bytes());
    out[10] = 0;
    out[11] = 0;
    out[12..16].copy_from_slice(&packet.sequence.to_le_bytes());
    out[16..20].copy_from_slice(&payload_len.to_le_bytes());

    let payload_end = GBMD_HEADER_BYTES + packet.payload.len();
    out[GBMD_HEADER_BYTES..payload_end].copy_from_slice(&packet.payload);

    let checksum = crc32_ieee(&out[..payload_end]);
    out[payload_end..total].copy_from_slice(&checksum.to_le_bytes());
    Ok(total)
}

/// Encodes a GBMD v2 packet into a newly allocated buffer.
pub fn encode_v2(packet: &V2Packet) -> Result<Vec<u8>, ProtocolError> {
    let total = encoded_v2_size(packet.payload.len()).ok_or(ProtocolError::OversizedPayload)?;
    let mut out = vec![0u8; total];
    let written = encode_v2_into(packet, &mut out)?;
    debug_assert_eq!(written, total);
    Ok(out)
}

/// Validates a 20-byte GBMD v2 header and returns the parsed payload length.
#[inline]
pub fn validate_v2_header(header: &[u8; GBMD_HEADER_BYTES]) -> Result<usize, FrameDecodeStatus> {
    if header[0..4] != GBMD_MAGIC
        || header[4] != GBMD_PROTOCOL_VERSION
        || header[10] != 0
        || header[11] != 0
    {
        return Err(FrameDecodeStatus::Invalid);
    }
    let payload_len = u32::from_le_bytes([header[16], header[17], header[18], header[19]]) as usize;
    if payload_len > GBMD_MAX_PAYLOAD_BYTES {
        return Err(FrameDecodeStatus::Oversized);
    }
    Ok(payload_len)
}

/// Incremental GBMD v2 stream framer with O(1) cursor advance and non-destructive capacity checks.
pub struct PacketFramer {
    buf: Vec<u8>,
    head: usize,
    capacity_limit: usize,
}

impl Default for PacketFramer {
    fn default() -> Self {
        Self::new()
    }
}

impl PacketFramer {
    pub const fn new() -> Self {
        Self {
            buf: Vec::new(),
            head: 0,
            capacity_limit: GBMD_MAX_ENCODED_BYTES,
        }
    }

    pub fn with_capacity_limit(limit: usize) -> Self {
        Self {
            buf: Vec::new(),
            head: 0,
            capacity_limit: limit.max(GBMD_HEADER_BYTES + GBMD_TRAILER_BYTES),
        }
    }

    #[inline]
    pub fn buffered_len(&self) -> usize {
        self.buf.len().saturating_sub(self.head)
    }

    #[inline]
    pub fn clear(&mut self) {
        self.buf.clear();
        self.head = 0;
    }

    fn compact_if_needed(&mut self, incoming_len: usize) {
        if self.head == 0 {
            return;
        }
        let unread = self.buffered_len();
        if unread == 0 {
            self.clear();
            return;
        }
        if self.buf.len().saturating_add(incoming_len) > self.capacity_limit
            || self.head >= 4_096
        {
            self.buf.copy_within(self.head.., 0);
            self.buf.truncate(unread);
            self.head = 0;
        }
    }

    /// Appends bytes without corrupting already-buffered complete frames if the limit would be exceeded.
    pub fn append_bytes(&mut self, bytes: &[u8]) -> Result<(), ProtocolError> {
        self.compact_if_needed(bytes.len());
        let unread = self.buffered_len();
        let next_unread = unread
            .checked_add(bytes.len())
            .ok_or(ProtocolError::BufferFull)?;
        if next_unread > self.capacity_limit {
            return Err(ProtocolError::BufferFull);
        }
        self.buf.extend_from_slice(bytes);
        Ok(())
    }

    pub fn extract(&mut self) -> (FrameDecodeStatus, Option<V2Packet>) {
        let unread = &self.buf[self.head..];
        if unread.len() < GBMD_HEADER_BYTES {
            return (FrameDecodeStatus::Waiting, None);
        }

        let header: [u8; GBMD_HEADER_BYTES] = match unread[..GBMD_HEADER_BYTES].try_into() {
            Ok(h) => h,
            Err(_) => return (FrameDecodeStatus::Waiting, None),
        };
        let payload_len = match validate_v2_header(&header) {
            Ok(len) => len,
            Err(status) => {
                self.clear();
                return (status, None);
            }
        };

        let Some(total) = encoded_v2_size(payload_len) else {
            self.clear();
            return (FrameDecodeStatus::Oversized, None);
        };
        if unread.len() < total {
            return (FrameDecodeStatus::Waiting, None);
        }

        let crc_offset = GBMD_HEADER_BYTES + payload_len;
        let expected_crc = u32::from_le_bytes([
            unread[crc_offset],
            unread[crc_offset + 1],
            unread[crc_offset + 2],
            unread[crc_offset + 3],
        ]);
        let actual_crc = crc32_ieee(&unread[..crc_offset]);
        if expected_crc != actual_crc {
            self.clear();
            return (FrameDecodeStatus::IntegrityFailure, None);
        }

        let packet = V2Packet {
            flags: header[5],
            subsystem_id: u16::from_le_bytes([header[6], header[7]]),
            opcode: u16::from_le_bytes([header[8], header[9]]),
            sequence: u32::from_le_bytes([header[12], header[13], header[14], header[15]]),
            payload: unread[GBMD_HEADER_BYTES..crc_offset].to_vec(),
        };

        self.head += total;
        if self.head == self.buf.len() {
            self.clear();
        }
        (FrameDecodeStatus::Complete, Some(packet))
    }
}

/// Reads either a GBMD v2 frame or a Legacy v1 length-prefixed frame in a single validation & CRC pass.
pub fn read_transport_frame_from<R: Read>(reader: &mut R) -> Result<IncomingFrame, FramingIoError> {
    let mut prefix = [0u8; 4];
    reader.read_exact(&mut prefix)?;

    if prefix == GBMD_MAGIC {
        let packet = read_v2_after_magic(reader, prefix)?;
        return Ok(IncomingFrame::GbmdV2(packet));
    }

    let legacy = read_legacy_after_prefix(reader, prefix)?;
    Ok(IncomingFrame::LegacyV1(legacy))
}

/// Reads a single GBMD v2 frame directly from a stream without extra copies or an ephemeral framer.
pub fn read_v2_frame_from<R: Read>(reader: &mut R) -> Result<V2Packet, FramingIoError> {
    let mut magic = [0u8; 4];
    reader.read_exact(&mut magic)?;
    if magic != GBMD_MAGIC {
        return Err(FramingIoError::Protocol(ProtocolError::InvalidHeader));
    }
    read_v2_after_magic(reader, magic)
}

fn read_v2_after_magic<R: Read>(
    reader: &mut R,
    magic: [u8; 4],
) -> Result<V2Packet, FramingIoError> {
    let mut header = [0u8; GBMD_HEADER_BYTES];
    header[0..4].copy_from_slice(&magic);
    reader.read_exact(&mut header[4..])?;

    let payload_len = match validate_v2_header(&header) {
        Ok(len) => len,
        Err(FrameDecodeStatus::Oversized) => {
            return Err(FramingIoError::Protocol(ProtocolError::OversizedPayload))
        }
        Err(_) => return Err(FramingIoError::Protocol(ProtocolError::InvalidHeader)),
    };

    let mut payload = vec![0u8; payload_len];
    if payload_len > 0 {
        reader.read_exact(&mut payload)?;
    }
    let mut trailer = [0u8; GBMD_TRAILER_BYTES];
    reader.read_exact(&mut trailer)?;

    let mut hasher = crc32fast::Hasher::new();
    hasher.update(&header);
    if !payload.is_empty() {
        hasher.update(&payload);
    }
    let actual_crc = hasher.finalize();
    let expected_crc = u32::from_le_bytes(trailer);
    if actual_crc != expected_crc {
        return Err(FramingIoError::Protocol(ProtocolError::IntegrityFailure));
    }

    Ok(V2Packet {
        flags: header[5],
        subsystem_id: u16::from_le_bytes([header[6], header[7]]),
        opcode: u16::from_le_bytes([header[8], header[9]]),
        sequence: u32::from_le_bytes([header[12], header[13], header[14], header[15]]),
        payload,
    })
}

pub fn read_legacy_frame_from<R: Read>(reader: &mut R) -> Result<Vec<u8>, FramingIoError> {
    let mut prefix = [0u8; 4];
    reader.read_exact(&mut prefix)?;
    read_legacy_after_prefix(reader, prefix)
}

fn read_legacy_after_prefix<R: Read>(
    reader: &mut R,
    prefix: [u8; 4],
) -> Result<Vec<u8>, FramingIoError> {
    let len = u32::from_be_bytes(prefix) as usize;
    if !(LEGACY_MIN_FRAME_BYTES..=LEGACY_MAX_FRAME_BYTES).contains(&len) {
        return Err(FramingIoError::Protocol(ProtocolError::OversizedPayload));
    }
    let mut data = vec![0u8; len];
    reader.read_exact(&mut data)?;
    Ok(data)
}

/// Writes a GBMD v2 frame symmetrically (for both client requests and daemon replies).
/// Uses a stack buffer for payloads up to 1 KiB to avoid heap allocation on hot paths.
pub fn write_v2_frame_to<W: Write>(
    writer: &mut W,
    packet: &V2Packet,
) -> Result<(), FramingIoError> {
    const STACK_LIMIT: usize = GBMD_HEADER_BYTES + 1_024 + GBMD_TRAILER_BYTES;
    let total = encoded_v2_size(packet.payload.len()).ok_or(ProtocolError::OversizedPayload)?;
    if total <= STACK_LIMIT {
        let mut stack = [0u8; STACK_LIMIT];
        let written = encode_v2_into(packet, &mut stack)?;
        writer.write_all(&stack[..written])?;
    } else {
        let encoded = encode_v2(packet)?;
        writer.write_all(&encoded)?;
    }
    Ok(())
}

pub fn write_legacy_frame_to<W: Write>(
    writer: &mut W,
    payload: &[u8],
) -> Result<(), FramingIoError> {
    if !(LEGACY_MIN_FRAME_BYTES..=LEGACY_MAX_FRAME_BYTES).contains(&payload.len()) {
        return Err(FramingIoError::Protocol(ProtocolError::OversizedPayload));
    }
    let len_be = (payload.len() as u32).to_be_bytes();
    writer.write_all(&len_be)?;
    writer.write_all(payload)?;
    Ok(())
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub(crate) struct SocketFdStream {
    fd: libc::c_int,
}

#[cfg(any(target_os = "linux", target_os = "android"))]
impl SocketFdStream {
    #[inline]
    pub const fn new(fd: libc::c_int) -> Self {
        Self { fd }
    }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
impl Read for SocketFdStream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.fd < 0 {
            return Err(io::Error::from_raw_os_error(libc::EBADF));
        }
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            // SAFETY: `buf` is valid writable memory of length `buf.len()` for the duration of the syscall.
            let n = unsafe {
                libc::recv(
                    self.fd,
                    buf.as_mut_ptr().cast::<libc::c_void>(),
                    buf.len(),
                    0,
                )
            };
            if n < 0 {
                let err = io::Error::last_os_error();
                if err.raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                return Err(err);
            }
            return Ok(n as usize);
        }
    }
}

#[cfg(any(target_os = "linux", target_os = "android"))]
impl Write for SocketFdStream {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if self.fd < 0 {
            return Err(io::Error::from_raw_os_error(libc::EBADF));
        }
        if buf.is_empty() {
            return Ok(0);
        }
        loop {
            // SAFETY: `buf` is valid readable memory of length `buf.len()` for the duration of the syscall.
            let n = unsafe {
                libc::send(
                    self.fd,
                    buf.as_ptr().cast::<libc::c_void>(),
                    buf.len(),
                    libc::MSG_NOSIGNAL,
                )
            };
            if n < 0 {
                let err = io::Error::last_os_error();
                if err.raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                return Err(err);
            }
            return Ok(n as usize);
        }
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ipc::protocol::{build_legacy_request, LegacyOperation, GBMD_RESPONSE_FLAG};
    use std::io::Cursor;

    struct ChunkedReader<'a> {
        data: &'a [u8],
        pos: usize,
        max_chunk: usize,
    }

    impl Read for ChunkedReader<'_> {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            if self.pos >= self.data.len() {
                return Ok(0);
            }
            let take = buf
                .len()
                .min(self.max_chunk)
                .min(self.data.len() - self.pos);
            buf[..take].copy_from_slice(&self.data[self.pos..self.pos + take]);
            self.pos += take;
            Ok(take)
        }
    }

    #[test]
    fn v2_roundtrip_handles_byte_by_byte_partial_reads() {
        let original = V2Packet::request(9, 8, 0x1234_5678, b"packets=42;bytes=999".to_vec());
        let mut wire = Vec::new();
        write_v2_frame_to(&mut wire, &original).expect("encode");

        let mut reader = ChunkedReader {
            data: &wire,
            pos: 0,
            max_chunk: 1,
        };
        let decoded = read_transport_frame_from(&mut reader).expect("decode");
        assert_eq!(decoded, IncomingFrame::GbmdV2(original));
    }

    #[test]
    fn incremental_framer_extracts_back_to_back_frames_and_preserves_valid_frame_on_full() {
        let p1 = V2Packet::request(1, 2, 1, b"profile=2".to_vec());
        let p2 = V2Packet::response(1, 2, 1, vec![0]);
        let e1 = encode_v2(&p1).expect("e1");
        let e2 = encode_v2(&p2).expect("e2");

        let mut framer = PacketFramer::with_capacity_limit(e1.len() + 4);
        framer.append_bytes(&e1).expect("append p1");
        // Second append exceeds capacity, must NOT wipe p1!
        assert_eq!(framer.append_bytes(&e2), Err(ProtocolError::BufferFull));

        let (st1, out1) = framer.extract();
        assert_eq!(st1, FrameDecodeStatus::Complete);
        assert_eq!(out1, Some(p1));

        framer.append_bytes(&e2).expect("append p2 after drain");
        let (st2, out2) = framer.extract();
        assert_eq!(st2, FrameDecodeStatus::Complete);
        assert_eq!(out2, Some(p2));
        assert_eq!(framer.buffered_len(), 0);
    }

    #[test]
    fn detects_crc_corruption_and_oversized_payloads() {
        let pkt = V2Packet::response(11, 1, 9, vec![0, 2, 1]);
        let mut wire = encode_v2(&pkt).expect("encode");
        wire[GBMD_HEADER_BYTES] ^= 0xff;

        let mut cursor = Cursor::new(wire);
        let err = read_transport_frame_from(&mut cursor).expect_err("must fail crc");
        assert!(matches!(
            err,
            FramingIoError::Protocol(ProtocolError::IntegrityFailure)
        ));

        let mut oversized_hdr = [0u8; GBMD_HEADER_BYTES];
        oversized_hdr[0..4].copy_from_slice(&GBMD_MAGIC);
        oversized_hdr[4] = GBMD_PROTOCOL_VERSION;
        oversized_hdr[5] = GBMD_RESPONSE_FLAG;
        oversized_hdr[16..20].copy_from_slice(&((GBMD_MAX_PAYLOAD_BYTES as u32) + 1).to_le_bytes());
        assert_eq!(
            validate_v2_header(&oversized_hdr),
            Err(FrameDecodeStatus::Oversized)
        );
    }

    #[test]
    fn legacy_v1_framing_roundtrip_and_length_bounds() {
        let req = build_legacy_request(LegacyOperation::Status);
        let mut wire = Vec::new();
        write_legacy_frame_to(&mut wire, &req).expect("write legacy");

        let mut cursor = Cursor::new(wire);
        let incoming = read_transport_frame_from(&mut cursor).expect("read legacy");
        assert_eq!(incoming, IncomingFrame::LegacyV1(req.to_vec()));

        let mut bad = Vec::new();
        bad.extend_from_slice(&((LEGACY_MAX_FRAME_BYTES as u32) + 1).to_be_bytes());
        let mut bad_cursor = Cursor::new(bad);
        let err = read_transport_frame_from(&mut bad_cursor).expect_err("oversized legacy");
        assert!(matches!(
            err,
            FramingIoError::Protocol(ProtocolError::OversizedPayload)
        ));
    }

    #[test]
    fn crc32_matches_known_ieee_vector() {
        assert_eq!(crc32_ieee(b"123456789"), 0xCBF4_3926);
    }
}
