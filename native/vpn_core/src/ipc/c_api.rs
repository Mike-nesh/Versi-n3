use crate::ipc::client::{
    probe_master_daemon, read_diagnostics, send_legacy_control, send_session_update,
    send_v2_command, IpcClientError,
};
use crate::ipc::protocol::{
    DiagnosticsReading, LegacyOperation, SessionTargetPayload, MAX_SUBSYSTEM_ID, MIN_SUBSYSTEM_ID,
};
use crate::persistence::journal_codec::{
    open_extended_journal_base64_to_body, open_tuning_journal_to_body,
    seal_extended_journal_body_base64, seal_tuning_journal_body, validate_transaction_key_buffers,
};
use crate::persistence::profile_codec::{
    open_profile_base64_to_body, open_snapshot_to_body, seal_profile_body_base64,
    seal_snapshot_body, PersistenceError,
};

pub const GB_IPC_OK: i32 = 0;
pub const GB_IPC_ERR_INVALID_INPUT: i32 = -1;
pub const GB_IPC_ERR_NOT_RUNNING: i32 = -2;
pub const GB_IPC_ERR_ACCESS_DENIED: i32 = -3;
pub const GB_IPC_ERR_PEER_UNAUTHORIZED: i32 = -4;
pub const GB_IPC_ERR_TIMEOUT: i32 = -5;
pub const GB_IPC_ERR_PROTOCOL: i32 = -6;
pub const GB_IPC_ERR_IO: i32 = -7;
pub const GB_IPC_ERR_BUFFER_TOO_SMALL: i32 = -8;
pub const GB_IPC_ERR_CORRUPT: i32 = -9;

pub const GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM: usize = 6;
pub const GB_IPC_DIAG_NONE_SENTINEL: u64 = u64::MAX;

fn map_client_error(err: IpcClientError) -> i32 {
    match err {
        IpcClientError::InvalidInput => GB_IPC_ERR_INVALID_INPUT,
        IpcClientError::NotRunning => GB_IPC_ERR_NOT_RUNNING,
        IpcClientError::AccessDenied => GB_IPC_ERR_ACCESS_DENIED,
        IpcClientError::PeerUnauthorized => GB_IPC_ERR_PEER_UNAUTHORIZED,
        IpcClientError::Timeout => GB_IPC_ERR_TIMEOUT,
        IpcClientError::Protocol(_) => GB_IPC_ERR_PROTOCOL,
        IpcClientError::Io(_) => GB_IPC_ERR_IO,
    }
}

fn map_persistence_error(err: PersistenceError) -> i32 {
    match err {
        PersistenceError::BufferTooSmall => GB_IPC_ERR_BUFFER_TOO_SMALL,
        PersistenceError::InvalidField
        | PersistenceError::DuplicateKey
        | PersistenceError::LimitExceeded => GB_IPC_ERR_INVALID_INPUT,
        PersistenceError::InvalidMagicOrVersion
        | PersistenceError::ChecksumMismatch
        | PersistenceError::Truncated
        | PersistenceError::TrailingBytes
        | PersistenceError::InvalidUtf8
        | PersistenceError::InvalidBase64 => GB_IPC_ERR_CORRUPT,
    }
}

unsafe fn slice_from_raw<'a>(ptr: *const u8, len: usize) -> Option<&'a [u8]> {
    if len == 0 {
        return Some(&[]);
    }
    if ptr.is_null() {
        return None;
    }
    // SAFETY: Caller guarantees `ptr` is valid for reading `len` bytes during this FFI call.
    Some(unsafe { std::slice::from_raw_parts(ptr, len) })
}

unsafe fn write_bytes_to_caller(
    src: &[u8],
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    if !out_len.is_null() {
        // SAFETY: Caller guarantees `out_len` is a valid writable `usize` pointer when non-null.
        unsafe { *out_len = src.len() };
    }
    if src.is_empty() {
        return GB_IPC_OK;
    }
    if out_buf.is_null() || out_cap < src.len() {
        return GB_IPC_ERR_BUFFER_TOO_SMALL;
    }
    // SAFETY: Caller guarantees `out_buf` is valid for writing `out_cap >= src.len()` bytes.
    unsafe {
        std::ptr::copy_nonoverlapping(src.as_ptr(), out_buf, src.len());
    }
    GB_IPC_OK
}

fn pack_diagnostics_fields(reading: DiagnosticsReading, dst: &mut [u64; GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM]) {
    dst[0] = u64::from(reading.subsystem_id);
    dst[1] = u64::from(reading.status);
    dst[2] = reading.state.map(u64::from).unwrap_or(GB_IPC_DIAG_NONE_SENTINEL);
    dst[3] = reading
        .supported
        .map(|s| u64::from(u8::from(s)))
        .unwrap_or(GB_IPC_DIAG_NONE_SENTINEL);
    dst[4] = reading.cycles.unwrap_or(GB_IPC_DIAG_NONE_SENTINEL);
    dst[5] = reading.errors.unwrap_or(GB_IPC_DIAG_NONE_SENTINEL);
}

#[no_mangle]
pub unsafe extern "C" fn gb_ipc_legacy_control(
    client_uid: u32,
    operation: u8,
    timeout_ms: u64,
    out_status: *mut u8,
    out_msg_buf: *mut u8,
    out_msg_cap: usize,
    out_msg_len: *mut usize,
) -> i32 {
    let Some(op) = LegacyOperation::from_u8(operation) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let reply = match send_legacy_control(client_uid, op, timeout_ms) {
        Ok(r) => r,
        Err(err) => return map_client_error(err),
    };
    if !out_status.is_null() {
        // SAFETY: Caller guarantees `out_status` is writable when non-null.
        unsafe { *out_status = reply.status };
    }
    // SAFETY: Caller provides valid output buffer parameters checked in `write_bytes_to_caller`.
    unsafe { write_bytes_to_caller(reply.message.as_bytes(), out_msg_buf, out_msg_cap, out_msg_len) }
}

#[no_mangle]
pub unsafe extern "C" fn gb_ipc_probe_daemon(
    client_uid: u32,
    out_owner: *mut u8,
    out_msg_buf: *mut u8,
    out_msg_cap: usize,
    out_msg_len: *mut usize,
) -> i32 {
    let outcome = probe_master_daemon(client_uid);
    if !out_owner.is_null() {
        // SAFETY: Caller guarantees `out_owner` is writable when non-null.
        unsafe { *out_owner = outcome.owner as u8 };
    }
    // SAFETY: Caller provides valid output buffer parameters checked in `write_bytes_to_caller`.
    unsafe { write_bytes_to_caller(outcome.status.as_bytes(), out_msg_buf, out_msg_cap, out_msg_len) }
}

#[no_mangle]
pub unsafe extern "C" fn gb_ipc_read_diagnostics(
    client_uid: u32,
    subsystem_id: u16,
    sequence: u32,
    timeout_ms: u64,
    out_fields: *mut u64,
    out_fields_cap: usize,
) -> i32 {
    if out_fields.is_null() || out_fields_cap < GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM {
        return GB_IPC_ERR_BUFFER_TOO_SMALL;
    }
    let reading = match read_diagnostics(client_uid, subsystem_id, sequence, timeout_ms) {
        Ok(r) => r,
        Err(err) => return map_client_error(err),
    };
    let mut packed = [0u64; GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM];
    pack_diagnostics_fields(reading, &mut packed);
    // SAFETY: `out_fields` is non-null with capacity >= `GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM`.
    unsafe {
        std::ptr::copy_nonoverlapping(packed.as_ptr(), out_fields, GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM);
    }
    GB_IPC_OK
}

#[no_mangle]
pub unsafe extern "C" fn gb_ipc_read_all_diagnostics(
    client_uid: u32,
    start_sequence: u32,
    timeout_ms: u64,
    out_fields: *mut u64,
    out_fields_cap: usize,
    out_count: *mut usize,
) -> i32 {
    let subsystem_count = usize::from(MAX_SUBSYSTEM_ID - MIN_SUBSYSTEM_ID + 1);
    let required = subsystem_count * GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM;
    if out_fields.is_null() || out_fields_cap < required {
        if !out_count.is_null() {
            // SAFETY: Caller guarantees `out_count` is writable when non-null.
            unsafe { *out_count = 0 };
        }
        return GB_IPC_ERR_BUFFER_TOO_SMALL;
    }
    if start_sequence == 0 {
        return GB_IPC_ERR_INVALID_INPUT;
    }

    // SAFETY: `out_fields` is valid for `required` writable `u64` elements.
    let target = unsafe { std::slice::from_raw_parts_mut(out_fields, required) };
    let mut seq = start_sequence;
    let mut written = 0usize;
    for subsystem_id in MIN_SUBSYSTEM_ID..=MAX_SUBSYSTEM_ID {
        let reading = match read_diagnostics(client_uid, subsystem_id, seq, timeout_ms) {
            Ok(r) => r,
            Err(err) => {
                if !out_count.is_null() {
                    // SAFETY: Caller guarantees `out_count` is writable when non-null.
                    unsafe { *out_count = written };
                }
                return map_client_error(err);
            }
        };
        let mut packed = [0u64; GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM];
        pack_diagnostics_fields(reading, &mut packed);
        let offset = written * GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM;
        target[offset..offset + GB_IPC_DIAG_FIELDS_PER_SUBSYSTEM].copy_from_slice(&packed);
        written += 1;
        seq = seq.wrapping_add(1);
        if seq == 0 {
            seq = 1;
        }
    }
    if !out_count.is_null() {
        // SAFETY: Caller guarantees `out_count` is writable when non-null.
        unsafe { *out_count = written };
    }
    GB_IPC_OK
}

#[no_mangle]
pub unsafe extern "C" fn gb_ipc_send_command(
    client_uid: u32,
    subsystem_id: u16,
    opcode: u16,
    payload_ptr: *const u8,
    payload_len: usize,
    sequence: u32,
    timeout_ms: u64,
    out_status: *mut u8,
    out_body_buf: *mut u8,
    out_body_cap: usize,
    out_body_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `payload_ptr` is valid for `payload_len` bytes.
    let Some(payload) = (unsafe { slice_from_raw(payload_ptr, payload_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let reply = match send_v2_command(client_uid, subsystem_id, opcode, payload, sequence, timeout_ms)
    {
        Ok(r) => r,
        Err(err) => return map_client_error(err),
    };
    if !out_status.is_null() {
        // SAFETY: Caller guarantees `out_status` is writable when non-null.
        unsafe { *out_status = reply.status };
    }
    // SAFETY: Caller provides valid output buffer parameters checked in `write_bytes_to_caller`.
    unsafe { write_bytes_to_caller(&reply.body, out_body_buf, out_body_cap, out_body_len) }
}

#[no_mangle]
pub unsafe extern "C" fn gb_ipc_update_session(
    client_uid: u32,
    active: bool,
    pid: i32,
    profile: u8,
    pkg_ptr: *const u8,
    pkg_len: usize,
    sequence: u32,
    timeout_ms: u64,
    out_status: *mut u8,
) -> i32 {
    // SAFETY: Caller guarantees `pkg_ptr` is valid for `pkg_len` bytes.
    let Some(pkg_bytes) = (unsafe { slice_from_raw(pkg_ptr, pkg_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let Ok(pkg_str) = std::str::from_utf8(pkg_bytes) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let session = SessionTargetPayload {
        active,
        profile,
        target_pid: pid,
        package_name: pkg_str.to_string(),
    };
    let reply = match send_session_update(client_uid, &session, sequence, timeout_ms) {
        Ok(r) => r,
        Err(err) => return map_client_error(err),
    };
    if !out_status.is_null() {
        // SAFETY: Caller guarantees `out_status` is writable when non-null.
        unsafe { *out_status = reply.status };
    }
    GB_IPC_OK
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_profile_seal_base64(
    raw_body_ptr: *const u8,
    raw_body_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `raw_body_ptr` is valid for `raw_body_len` bytes.
    let Some(raw_body) = (unsafe { slice_from_raw(raw_body_ptr, raw_body_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match seal_profile_body_base64(raw_body) {
        Ok(encoded) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(encoded.as_bytes(), out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_profile_open_base64(
    encoded_ptr: *const u8,
    encoded_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `encoded_ptr` is valid for `encoded_len` bytes.
    let Some(encoded_bytes) = (unsafe { slice_from_raw(encoded_ptr, encoded_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let Ok(encoded_str) = std::str::from_utf8(encoded_bytes) else {
        return GB_IPC_ERR_CORRUPT;
    };
    match open_profile_base64_to_body(encoded_str) {
        Ok(body) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(&body, out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_profile_snapshot_seal(
    raw_body_ptr: *const u8,
    raw_body_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `raw_body_ptr` is valid for `raw_body_len` bytes.
    let Some(raw_body) = (unsafe { slice_from_raw(raw_body_ptr, raw_body_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match seal_snapshot_body(raw_body) {
        Ok(sealed) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(&sealed, out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_profile_snapshot_open(
    sealed_ptr: *const u8,
    sealed_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `sealed_ptr` is valid for `sealed_len` bytes.
    let Some(sealed) = (unsafe { slice_from_raw(sealed_ptr, sealed_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match open_snapshot_to_body(sealed) {
        Ok(body) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(&body, out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_tuning_journal_seal(
    raw_body_ptr: *const u8,
    raw_body_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `raw_body_ptr` is valid for `raw_body_len` bytes.
    let Some(raw_body) = (unsafe { slice_from_raw(raw_body_ptr, raw_body_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match seal_tuning_journal_body(raw_body) {
        Ok(sealed) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(&sealed, out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_tuning_journal_open(
    sealed_ptr: *const u8,
    sealed_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `sealed_ptr` is valid for `sealed_len` bytes.
    let Some(sealed) = (unsafe { slice_from_raw(sealed_ptr, sealed_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match open_tuning_journal_to_body(sealed) {
        Ok(body) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(&body, out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_extended_journal_seal_base64(
    raw_body_ptr: *const u8,
    raw_body_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `raw_body_ptr` is valid for `raw_body_len` bytes.
    let Some(raw_body) = (unsafe { slice_from_raw(raw_body_ptr, raw_body_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match seal_extended_journal_body_base64(raw_body) {
        Ok(encoded) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(encoded.as_bytes(), out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_extended_journal_open_base64(
    encoded_ptr: *const u8,
    encoded_len: usize,
    out_buf: *mut u8,
    out_cap: usize,
    out_len: *mut usize,
) -> i32 {
    // SAFETY: Caller guarantees `encoded_ptr` is valid for `encoded_len` bytes.
    let Some(encoded_bytes) = (unsafe { slice_from_raw(encoded_ptr, encoded_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let Ok(encoded_str) = std::str::from_utf8(encoded_bytes) else {
        return GB_IPC_ERR_CORRUPT;
    };
    match open_extended_journal_base64_to_body(encoded_str) {
        Ok(body) => {
            // SAFETY: Output buffer bounds are checked in `write_bytes_to_caller`.
            unsafe { write_bytes_to_caller(&body, out_buf, out_cap, out_len) }
        }
        Err(err) => map_persistence_error(err),
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_codec_validate_tuning_transaction(
    existing_keys_ptr: *const u8,
    existing_keys_len: usize,
    new_keys_ptr: *const u8,
    new_keys_len: usize,
) -> i32 {
    // SAFETY: Caller guarantees both key buffers are valid for their lengths.
    let Some(existing_raw) = (unsafe { slice_from_raw(existing_keys_ptr, existing_keys_len) })
    else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    let Some(new_raw) = (unsafe { slice_from_raw(new_keys_ptr, new_keys_len) }) else {
        return GB_IPC_ERR_INVALID_INPUT;
    };
    match validate_transaction_key_buffers(existing_raw, new_raw) {
        Ok(()) => GB_IPC_OK,
        Err(err) => map_persistence_error(err),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn caller_buffer_reports_required_size_when_too_small() {
        let mut raw_body = Vec::new();
        raw_body.extend_from_slice(&0u16.to_le_bytes()); // 0 entries

        let mut tiny = [0u8; 4];
        let mut required = 0usize;
        // SAFETY: `raw_body`, `tiny`, and `required` are valid stack/heap allocations.
        let rc = unsafe {
            gb_codec_tuning_journal_seal(
                raw_body.as_ptr(),
                raw_body.len(),
                tiny.as_mut_ptr(),
                tiny.len(),
                &mut required,
            )
        };
        assert_eq!(rc, GB_IPC_ERR_BUFFER_TOO_SMALL);
        assert!(required >= 14);

        let mut exact = vec![0u8; required];
        let mut written = 0usize;
        // SAFETY: `exact` has capacity `required`.
        let rc2 = unsafe {
            gb_codec_tuning_journal_seal(
                raw_body.as_ptr(),
                raw_body.len(),
                exact.as_mut_ptr(),
                exact.len(),
                &mut written,
            )
        };
        assert_eq!(rc2, GB_IPC_OK);
        assert_eq!(written, required);
    }
}
