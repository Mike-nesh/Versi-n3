use crate::adb::error::AdbError;
use bytes::{BufMut, Bytes, BytesMut};

pub(crate) const CMD_CNXN: u32 = 0x4e58_4e43;
pub(crate) const CMD_AUTH: u32 = 0x4854_5541;
pub(crate) const CMD_OPEN: u32 = 0x4e45_504f;
pub(crate) const CMD_OKAY: u32 = 0x5941_4b4f;
pub(crate) const CMD_CLSE: u32 = 0x4553_4c43;
pub(crate) const CMD_WRTE: u32 = 0x4554_5257;
pub(crate) const CMD_STLS: u32 = 0x534c_5453;

pub(crate) const ADB_VERSION: u32 = 0x0100_0001;
pub(crate) const ADB_VERSION_MIN: u32 = 0x0100_0000;
pub(crate) const STLS_VERSION: u32 = 0x0100_0000;

pub(crate) const AUTH_TOKEN: u32 = 1;
pub(crate) const AUTH_SIGNATURE: u32 = 2;
pub(crate) const AUTH_RSAPUBLICKEY: u32 = 3;

pub(crate) const HEADER_LEN: usize = 24;
pub(crate) const LOCAL_MAX_DATA: usize = 1024 * 1024;
pub(crate) const ABSOLUTE_MAX_DATA: usize = 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct AdbFrame {
    pub(crate) command: u32,
    pub(crate) arg0: u32,
    pub(crate) arg1: u32,
    pub(crate) payload: Bytes,
}

/// Computes the 32-bit additive checksum used by AOSP ADB `amessage::data_check`.
/// Modern ADB (`version >= 0x01000001`) allows skipping checksum calculation (`0`),
/// while legacy Android 7-10 endpoints (`0x01000000`) require the additive byte sum.
pub(crate) fn adb_checksum(payload: &[u8]) -> u32 {
    payload
        .iter()
        .fold(0u32, |acc, &byte| acc.wrapping_add(u32::from(byte)))
}

impl AdbFrame {
    pub(crate) fn new(command: u32, arg0: u32, arg1: u32, payload: impl Into<Bytes>) -> Self {
        Self {
            command,
            arg0,
            arg1,
            payload: payload.into(),
        }
    }

    pub(crate) fn cnxn_host() -> Self {
        Self::new(
            CMD_CNXN,
            ADB_VERSION,
            LOCAL_MAX_DATA as u32,
            Bytes::from_static(b"host::gamebooster\0"),
        )
    }

    pub(crate) fn stls() -> Self {
        Self::new(CMD_STLS, STLS_VERSION, 0, Bytes::new())
    }

    pub(crate) fn encode_into(
        &self,
        dst: &mut BytesMut,
        include_checksum: bool,
    ) -> Result<(), AdbError> {
        let len = self.payload.len();
        if len > ABSOLUTE_MAX_DATA {
            return Err(AdbError::Protocol("outbound ADB payload exceeds max data"));
        }
        let check = if include_checksum {
            adb_checksum(&self.payload)
        } else {
            0
        };
        dst.reserve(HEADER_LEN + len);
        dst.put_u32_le(self.command);
        dst.put_u32_le(self.arg0);
        dst.put_u32_le(self.arg1);
        dst.put_u32_le(len as u32);
        dst.put_u32_le(check);
        dst.put_u32_le(!self.command);
        dst.put_slice(&self.payload);
        Ok(())
    }

    pub(crate) fn encode(&self, include_checksum: bool) -> Result<Bytes, AdbError> {
        let mut out = BytesMut::with_capacity(HEADER_LEN + self.payload.len());
        self.encode_into(&mut out, include_checksum)?;
        Ok(out.freeze())
    }
}

#[derive(Debug, Default)]
pub(crate) struct AdbFrameDecoder {
    pending_header: Option<ParsedHeader>,
}

#[derive(Debug, Clone, Copy)]
struct ParsedHeader {
    command: u32,
    arg0: u32,
    arg1: u32,
    data_len: usize,
    data_check: u32,
}

impl AdbFrameDecoder {
    pub(crate) fn new() -> Self {
        Self {
            pending_header: None,
        }
    }

    /// Incrementally decodes the next ADB frame from `buf` without O(N^2) copies.
    /// When `require_checksum` is true (legacy protocol `< 0x01000001`), the additive
    /// checksum is strictly verified; otherwise it is verified whenever non-zero.
    pub(crate) fn try_decode(
        &mut self,
        buf: &mut BytesMut,
        require_checksum: bool,
    ) -> Result<Option<AdbFrame>, AdbError> {
        let header = match self.pending_header {
            Some(hdr) => hdr,
            None => {
                if buf.len() < HEADER_LEN {
                    return Ok(None);
                }
                let raw = buf.split_to(HEADER_LEN);
                let command = read_u32_le(&raw[0..4]);
                let arg0 = read_u32_le(&raw[4..8]);
                let arg1 = read_u32_le(&raw[8..12]);
                let data_len = read_u32_le(&raw[12..16]) as usize;
                let data_check = read_u32_le(&raw[16..20]);
                let magic = read_u32_le(&raw[20..24]);

                if magic != !command {
                    return Err(AdbError::Protocol("invalid ADB header magic"));
                }
                if data_len > ABSOLUTE_MAX_DATA {
                    return Err(AdbError::Protocol("ADB frame payload exceeds maximum"));
                }

                let parsed = ParsedHeader {
                    command,
                    arg0,
                    arg1,
                    data_len,
                    data_check,
                };
                self.pending_header = Some(parsed);
                parsed
            }
        };

        if buf.len() < header.data_len {
            return Ok(None);
        }

        self.pending_header = None;
        let payload = if header.data_len == 0 {
            Bytes::new()
        } else {
            buf.split_to(header.data_len).freeze()
        };

        if (require_checksum || header.data_check != 0)
            && header.data_check != adb_checksum(&payload)
        {
            return Err(AdbError::ChecksumMismatch);
        }

        if buf.is_empty() && buf.capacity() > LOCAL_MAX_DATA * 2 {
            *buf = BytesMut::new();
        }

        Ok(Some(AdbFrame {
            command: header.command,
            arg0: header.arg0,
            arg1: header.arg1,
            payload,
        }))
    }
}

#[inline]
fn read_u32_le(slice: &[u8]) -> u32 {
    u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_with_checksum_and_streaming_chunks() {
        let frame = AdbFrame::new(CMD_WRTE, 7, 42, Bytes::from_static(b"hello adb rust"));
        let encoded = frame.encode(true).expect("encode");
        assert_eq!(encoded.len(), HEADER_LEN + 14);

        let mut decoder = AdbFrameDecoder::new();
        let mut buf = BytesMut::new();

        for chunk in encoded.chunks(5) {
            buf.extend_from_slice(chunk);
            if let Some(decoded) = decoder.try_decode(&mut buf, true).expect("decode") {
                assert_eq!(decoded, frame);
                assert!(buf.is_empty());
                return;
            }
        }
        panic!("frame was not decoded after feeding all bytes");
    }

    #[test]
    fn rejects_invalid_magic() {
        let frame = AdbFrame::stls();
        let mut raw = BytesMut::from(frame.encode(false).expect("encode").as_ref());
        raw[20] ^= 0xff;
        let mut decoder = AdbFrameDecoder::new();
        let err = decoder.try_decode(&mut raw, false).unwrap_err();
        assert_eq!(err, AdbError::Protocol("invalid ADB header magic"));
    }

    #[test]
    fn rejects_bad_checksum_when_nonzero_or_required() {
        let frame = AdbFrame::new(CMD_WRTE, 1, 2, Bytes::from_static(b"payload"));
        let mut raw = BytesMut::from(frame.encode(true).expect("encode").as_ref());
        raw[16] ^= 0x01;
        let mut decoder = AdbFrameDecoder::new();
        assert_eq!(
            decoder.try_decode(&mut raw, false).unwrap_err(),
            AdbError::ChecksumMismatch
        );

        let mut raw_zero = BytesMut::from(frame.encode(false).expect("encode").as_ref());
        let mut decoder_strict = AdbFrameDecoder::new();
        assert_eq!(
            decoder_strict.try_decode(&mut raw_zero, true).unwrap_err(),
            AdbError::ChecksumMismatch
        );
    }

    #[test]
    fn accepts_zero_checksum_on_modern_protocol() {
        let frame = AdbFrame::new(CMD_OPEN, 3, 0, Bytes::from_static(b"shell,v2,raw:id\0"));
        let mut raw = BytesMut::from(frame.encode(false).expect("encode").as_ref());
        let mut decoder = AdbFrameDecoder::new();
        let decoded = decoder
            .try_decode(&mut raw, false)
            .expect("decode")
            .expect("complete frame");
        assert_eq!(decoded, frame);
    }
}
