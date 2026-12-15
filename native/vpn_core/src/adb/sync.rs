use crate::adb::error::AdbError;
use bytes::{Buf, BytesMut};

pub(crate) const SYNC_CHUNK_SIZE: usize = 65_536;
pub(crate) const MAX_SYNC_FILE_BYTES: u64 = 134_217_728;
pub(crate) const MAX_SYNC_FAIL_MESSAGE: usize = 4_096;
pub(crate) const MAX_SYNC_RESPONSE_BUFFER: usize = 69_632;
pub(crate) const DEFAULT_DAEMON_SYNC_MODE: u32 = 0o100_700; // 33216 (S_IFREG | 0700)

const REMOTE_PATH_PREFIX: &str = "/data/local/tmp/gamebooster_adb_";
const MAX_REMOTE_PATH_LEN: usize = 200;

pub(crate) fn validate_sync_remote_path(remote_path: &str) -> Result<(), AdbError> {
    if !remote_path.starts_with(REMOTE_PATH_PREFIX)
        || remote_path.len() >= MAX_REMOTE_PATH_LEN
        || remote_path.contains("..")
        || !remote_path
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'/' | b'.' | b'-'))
    {
        return Err(AdbError::InvalidInput("disallowed ADB sync remote path"));
    }
    Ok(())
}

pub(crate) fn encode_sync_header(tag: &[u8; 4], value: u32) -> [u8; 8] {
    let mut header = [0u8; 8];
    header[0..4].copy_from_slice(tag);
    header[4..8].copy_from_slice(&value.to_le_bytes());
    header
}

pub(crate) fn encode_send_frame(remote_path: &str, mode: u32) -> Result<Vec<u8>, AdbError> {
    validate_sync_remote_path(remote_path)?;
    let spec = format!("{remote_path},{mode}");
    let spec_bytes = spec.as_bytes();
    let mut out = Vec::with_capacity(8 + spec_bytes.len());
    out.extend_from_slice(&encode_sync_header(b"SEND", spec_bytes.len() as u32));
    out.extend_from_slice(spec_bytes);
    Ok(out)
}

pub(crate) fn encode_data_chunk(chunk: &[u8]) -> Result<Vec<u8>, AdbError> {
    if chunk.is_empty() || chunk.len() > SYNC_CHUNK_SIZE {
        return Err(AdbError::InvalidInput("invalid ADB sync DATA chunk size"));
    }
    let mut out = Vec::with_capacity(8 + chunk.len());
    out.extend_from_slice(&encode_sync_header(b"DATA", chunk.len() as u32));
    out.extend_from_slice(chunk);
    Ok(out)
}

pub(crate) fn encode_done_frame(mtime_secs: u32) -> [u8; 8] {
    encode_sync_header(b"DONE", mtime_secs)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum SyncReply {
    Okay,
    Fail(String),
}

#[derive(Debug, Default)]
pub(crate) struct SyncReplyDecoder {
    pending: BytesMut,
    header: Option<([u8; 4], usize)>,
}

impl SyncReplyDecoder {
    pub(crate) fn new() -> Self {
        Self {
            pending: BytesMut::new(),
            header: None,
        }
    }

    pub(crate) fn feed(&mut self, bytes: &[u8]) -> Result<Option<SyncReply>, AdbError> {
        if self.pending.len().saturating_add(bytes.len()) > MAX_SYNC_RESPONSE_BUFFER {
            return Err(AdbError::Protocol("ADB sync response exceeded bounds"));
        }
        self.pending.extend_from_slice(bytes);

        let (tag, length) = match self.header {
            Some(parsed) => parsed,
            None => {
                if self.pending.len() < 8 {
                    return Ok(None);
                }
                let mut tag = [0u8; 4];
                tag.copy_from_slice(&self.pending[0..4]);
                let length = u32::from_le_bytes([
                    self.pending[4],
                    self.pending[5],
                    self.pending[6],
                    self.pending[7],
                ]) as usize;
                self.pending.advance(8);
                match &tag {
                    b"OKAY" => {
                        if length != 0 {
                            return Err(AdbError::Protocol("unexpected ADB sync OKAY length"));
                        }
                        return Ok(Some(SyncReply::Okay));
                    }
                    b"FAIL" => {
                        if !(1..=MAX_SYNC_FAIL_MESSAGE).contains(&length) {
                            return Err(AdbError::Protocol("invalid ADB sync FAIL message length"));
                        }
                        self.header = Some((tag, length));
                        (tag, length)
                    }
                    _ => {
                        return Err(AdbError::Protocol("unexpected ADB sync reply tag"));
                    }
                }
            }
        };

        if &tag == b"FAIL" && self.pending.len() >= length {
            let reason_bytes = self.pending.split_to(length);
            self.header = None;
            let mut reason = String::from_utf8_lossy(&reason_bytes).into_owned();
            reason.truncate(300);
            return Ok(Some(SyncReply::Fail(reason)));
        }

        Ok(None)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_send_data_done_frames() {
        let send = encode_send_frame(
            "/data/local/tmp/gamebooster_adb_10123/.gb_masterd.pending",
            DEFAULT_DAEMON_SYNC_MODE,
        )
        .unwrap();
        assert_eq!(&send[0..4], b"SEND");
        let spec_len = u32::from_le_bytes([send[4], send[5], send[6], send[7]]) as usize;
        assert_eq!(
            &send[8..8 + spec_len],
            b"/data/local/tmp/gamebooster_adb_10123/.gb_masterd.pending,33216"
        );

        let data = encode_data_chunk(b"ELF_PAYLOAD").unwrap();
        assert_eq!(&data[0..4], b"DATA");
        assert_eq!(u32::from_le_bytes([data[4], data[5], data[6], data[7]]), 11);
        assert_eq!(&data[8..], b"ELF_PAYLOAD");

        let done = encode_done_frame(1_700_000_000);
        assert_eq!(&done[0..4], b"DONE");
        assert_eq!(
            u32::from_le_bytes([done[4], done[5], done[6], done[7]]),
            1_700_000_000
        );
    }

    #[test]
    fn rejects_path_traversal() {
        assert!(encode_send_frame("/data/local/tmp/gamebooster_adb_10001/../evil", 33216).is_err());
        assert!(encode_send_frame("/system/bin/sh", 33216).is_err());
    }

    #[test]
    fn decodes_okay_and_fragmented_fail() {
        let mut ok_dec = SyncReplyDecoder::new();
        assert_eq!(ok_dec.feed(&encode_sync_header(b"OKAY", 0)).unwrap(), Some(SyncReply::Okay));

        let mut fail_wire = Vec::new();
        fail_wire.extend_from_slice(&encode_sync_header(b"FAIL", 17));
        fail_wire.extend_from_slice(b"permission denied");

        let mut fail_dec = SyncReplyDecoder::new();
        assert_eq!(fail_dec.feed(&fail_wire[..5]).unwrap(), None);
        assert_eq!(fail_dec.feed(&fail_wire[5..12]).unwrap(), None);
        assert_eq!(
            fail_dec.feed(&fail_wire[12..]).unwrap(),
            Some(SyncReply::Fail("permission denied".to_string()))
        );
    }
}
