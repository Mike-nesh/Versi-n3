use crate::adb::error::AdbError;
use bytes::{Buf, BytesMut};

pub(crate) const SHELL_V2_ID_STDOUT: u8 = 1;
pub(crate) const SHELL_V2_ID_STDERR: u8 = 2;
pub(crate) const SHELL_V2_ID_EXIT: u8 = 3;

pub(crate) const SHELL_V2_MIN_OUTPUT_LIMIT: usize = 128;
pub(crate) const SHELL_V2_MAX_OUTPUT_LIMIT: usize = 262_144;
pub(crate) const SHELL_V2_MAX_RECORD_LEN: usize = 262_144;
pub(crate) const SHELL_V2_HEADER_LEN: usize = 5;

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct ShellV2Result {
    pub(crate) exit_code: i32,
    pub(crate) stdout: String,
    pub(crate) stderr: String,
}

#[derive(Debug)]
pub(crate) struct ShellV2Decoder {
    limit: usize,
    pending: BytesMut,
    stdout: Vec<u8>,
    stderr: Vec<u8>,
    exit_code: Option<i32>,
}

impl ShellV2Decoder {
    pub(crate) fn new(max_output_bytes: usize) -> Result<Self, AdbError> {
        if !(SHELL_V2_MIN_OUTPUT_LIMIT..=SHELL_V2_MAX_OUTPUT_LIMIT).contains(&max_output_bytes) {
            return Err(AdbError::InvalidInput("shell,v2 output limit out of bounds"));
        }
        Ok(Self {
            limit: max_output_bytes,
            pending: BytesMut::new(),
            stdout: Vec::new(),
            stderr: Vec::new(),
            exit_code: None,
        })
    }

    pub(crate) fn has_exited(&self) -> bool {
        self.exit_code.is_some()
    }

    pub(crate) fn feed(&mut self, chunk: &[u8]) -> Result<(), AdbError> {
        if self.exit_code.is_some() {
            return Err(AdbError::Protocol("data received after shell,v2 EXIT"));
        }
        if chunk.len() > SHELL_V2_MAX_RECORD_LEN {
            return Err(AdbError::Protocol("ADB shell,v2 chunk too large"));
        }
        if !chunk.is_empty() {
            self.pending.extend_from_slice(chunk);
        }

        while self.pending.len() >= SHELL_V2_HEADER_LEN {
            let kind = self.pending[0];
            let record_len = u32::from_le_bytes([
                self.pending[1],
                self.pending[2],
                self.pending[3],
                self.pending[4],
            ]) as usize;

            if record_len > SHELL_V2_MAX_RECORD_LEN {
                return Err(AdbError::Protocol("unbounded ADB shell,v2 record length"));
            }
            if self.pending.len() - SHELL_V2_HEADER_LEN < record_len {
                break;
            }

            self.pending.advance(SHELL_V2_HEADER_LEN);
            let payload = self.pending.split_to(record_len);

            match kind {
                SHELL_V2_ID_STDOUT | SHELL_V2_ID_STDERR => {
                    let next_total = self
                        .stdout
                        .len()
                        .saturating_add(self.stderr.len())
                        .saturating_add(payload.len());
                    if next_total > self.limit {
                        return Err(AdbError::OutputLimitExceeded);
                    }
                    if kind == SHELL_V2_ID_STDOUT {
                        self.stdout.extend_from_slice(&payload);
                    } else {
                        self.stderr.extend_from_slice(&payload);
                    }
                }
                SHELL_V2_ID_EXIT => {
                    let code = match payload.len() {
                        1 => i32::from(payload[0]),
                        4 => i32::from_le_bytes([payload[0], payload[1], payload[2], payload[3]]),
                        _ => {
                            return Err(AdbError::Protocol("invalid ADB shell,v2 EXIT length"));
                        }
                    };
                    self.exit_code = Some(code);
                    if !self.pending.is_empty() {
                        return Err(AdbError::Protocol("unexpected trailing bytes after shell,v2 EXIT"));
                    }
                }
                _ => {
                    return Err(AdbError::Protocol("unrecognized ADB shell,v2 channel"));
                }
            }
        }

        if self.pending.len() > SHELL_V2_MAX_RECORD_LEN + SHELL_V2_HEADER_LEN {
            return Err(AdbError::Protocol("ADB shell,v2 pending buffer exceeded"));
        }

        Ok(())
    }

    pub(crate) fn finish(self) -> Result<ShellV2Result, AdbError> {
        let exit_code = self
            .exit_code
            .ok_or(AdbError::Protocol("ADB shell,v2 closed without EXIT status"))?;
        Ok(ShellV2Result {
            exit_code,
            stdout: String::from_utf8_lossy(&self.stdout).into_owned(),
            stderr: String::from_utf8_lossy(&self.stderr).into_owned(),
        })
    }
}

#[cfg(test)]
pub(crate) fn encode_shell_v2_packet(kind: u8, payload: &[u8]) -> Result<Vec<u8>, AdbError> {
    if payload.len() > SHELL_V2_MAX_RECORD_LEN {
        return Err(AdbError::InvalidInput("shell,v2 packet exceeds maximum size"));
    }
    let mut out = Vec::with_capacity(SHELL_V2_HEADER_LEN + payload.len());
    out.push(kind);
    out.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    out.extend_from_slice(payload);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn decodes_fragmented_stdout_stderr_and_exit() {
        let mut wire = Vec::new();
        wire.extend_from_slice(&encode_shell_v2_packet(SHELL_V2_ID_STDOUT, b"uid=2000").unwrap());
        wire.extend_from_slice(&encode_shell_v2_packet(SHELL_V2_ID_STDERR, b"warn").unwrap());
        wire.extend_from_slice(&encode_shell_v2_packet(SHELL_V2_ID_EXIT, &[0u8]).unwrap());

        let mut decoder = ShellV2Decoder::new(4096).unwrap();
        for chunk in wire.chunks(3) {
            decoder.feed(chunk).unwrap();
        }
        assert!(decoder.has_exited());
        let res = decoder.finish().unwrap();
        assert_eq!(res.exit_code, 0);
        assert_eq!(res.stdout, "uid=2000");
        assert_eq!(res.stderr, "warn");
    }

    #[test]
    fn supports_four_byte_exit_code() {
        let pkt = encode_shell_v2_packet(SHELL_V2_ID_EXIT, &127i32.to_le_bytes()).unwrap();
        let mut decoder = ShellV2Decoder::new(1024).unwrap();
        decoder.feed(&pkt).unwrap();
        assert_eq!(decoder.finish().unwrap().exit_code, 127);
    }

    #[test]
    fn enforces_output_limit() {
        let big = vec![b'A'; 200];
        let pkt = encode_shell_v2_packet(SHELL_V2_ID_STDOUT, &big).unwrap();
        let mut decoder = ShellV2Decoder::new(128).unwrap();
        assert_eq!(decoder.feed(&pkt).unwrap_err(), AdbError::OutputLimitExceeded);
    }

    #[test]
    fn rejects_data_after_exit() {
        let mut wire = encode_shell_v2_packet(SHELL_V2_ID_EXIT, &[0u8]).unwrap();
        wire.extend_from_slice(&encode_shell_v2_packet(SHELL_V2_ID_STDOUT, b"late").unwrap());
        let mut decoder = ShellV2Decoder::new(1024).unwrap();
        assert_eq!(
            decoder.feed(&wire).unwrap_err(),
            AdbError::Protocol("unexpected trailing bytes after shell,v2 EXIT")
        );
    }
}
