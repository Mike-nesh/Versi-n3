use crate::adb::daemon_ops::DaemonOwnerState;
use crate::adb::error::{ERR_INVALID_INPUT, ERR_OK};
use crate::adb::identity::VAULT_KEK_LEN;
use crate::adb::manager::AdbEngine;
use std::ffi::c_void;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;
use std::ptr;
use zeroize::Zeroizing;

#[repr(C)]
pub struct GbAdbBytes {
    pub ptr: *mut u8,
    pub len: usize,
}

#[repr(C)]
pub struct GbAdbShellOutput {
    pub exit_code: i32,
    pub stdout_ptr: *mut u8,
    pub stdout_len: usize,
    pub stderr_ptr: *mut u8,
    pub stderr_len: usize,
}

fn into_owned_buffer(bytes: Vec<u8>) -> (*mut u8, usize) {
    if bytes.is_empty() {
        return (ptr::null_mut(), 0);
    }
    let mut boxed = bytes.into_boxed_slice();
    let len = boxed.len();
    let ptr = boxed.as_mut_ptr();
    std::mem::forget(boxed);
    (ptr, len)
}

unsafe fn write_bytes_out(out: *mut GbAdbBytes, bytes: Vec<u8>) {
    if out.is_null() {
        return;
    }
    let (ptr, len) = into_owned_buffer(bytes);
    // SAFETY: caller verified `out` points to a valid writable `GbAdbBytes`.
    unsafe {
        (*out).ptr = ptr;
        (*out).len = len;
    }
}

unsafe fn utf8_from_raw<'a>(ptr: *const u8, len: usize) -> Option<&'a str> {
    if len == 0 {
        return Some("");
    }
    if ptr.is_null() {
        return None;
    }
    // SAFETY: JNI pins valid readable slice of `len` bytes for the duration of the call.
    let raw = unsafe { std::slice::from_raw_parts(ptr, len) };
    std::str::from_utf8(raw).ok()
}

unsafe fn engine_ref<'a>(handle: *const c_void) -> Option<&'a AdbEngine> {
    if handle.is_null() {
        return None;
    }
    // SAFETY: handle was allocated by `gb_adb_engine_open` and stays alive until `gb_adb_engine_destroy`.
    Some(unsafe { &*handle.cast::<AdbEngine>() })
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_bytes_free(ptr: *mut u8, len: usize) {
    if ptr.is_null() || len == 0 {
        return;
    }
    // SAFETY: ptr/len came from `into_owned_buffer` via `Box<[u8]>`.
    let slice = ptr::slice_from_raw_parts_mut(ptr, len);
    unsafe {
        drop(Box::from_raw(slice));
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_engine_open(
    vault_path_ptr: *const u8,
    vault_path_len: usize,
    kek_ptr: *const u8,
    kek_len: usize,
    out_err: *mut i32,
) -> *mut c_void {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if vault_path_ptr.is_null()
            || vault_path_len == 0
            || kek_ptr.is_null()
            || kek_len != VAULT_KEK_LEN
        {
            return Err(ERR_INVALID_INPUT);
        }
        // SAFETY: JNI validates buffer lengths before invoking.
        let Some(path_str) = (unsafe { utf8_from_raw(vault_path_ptr, vault_path_len) }) else {
            return Err(ERR_INVALID_INPUT);
        };
        let mut kek = Zeroizing::new([0u8; VAULT_KEK_LEN]);
        // SAFETY: `kek_ptr` has exact length `VAULT_KEK_LEN`.
        unsafe {
            ptr::copy_nonoverlapping(kek_ptr, kek.as_mut_ptr(), VAULT_KEK_LEN);
        }
        match AdbEngine::open(Path::new(path_str), &kek) {
            Ok(engine) => Ok(Box::into_raw(Box::new(engine)).cast::<c_void>()),
            Err(err) => Err(err.code()),
        }
    }));

    match result {
        Ok(Ok(ptr)) => {
            if !out_err.is_null() {
                // SAFETY: caller supplied valid out pointer.
                unsafe { *out_err = ERR_OK };
            }
            ptr
        }
        Ok(Err(code)) => {
            if !out_err.is_null() {
                // SAFETY: caller supplied valid out pointer.
                unsafe { *out_err = code };
            }
            ptr::null_mut()
        }
        Err(_) => {
            if !out_err.is_null() {
                // SAFETY: caller supplied valid out pointer.
                unsafe { *out_err = ERR_INVALID_INPUT };
            }
            ptr::null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_engine_destroy(handle: *mut c_void) {
    if handle.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle was created by `gb_adb_engine_open` and destroyed once.
        unsafe {
            drop(Box::from_raw(handle.cast::<AdbEngine>()));
        }
    }));
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_has_saved_pairing(handle: *const c_void) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .map(AdbEngine::has_saved_pairing)
            .unwrap_or(false)
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_can_auto_reconnect(
    handle: *const c_void,
    now_wall_ms: i64,
    boot_count: i32,
) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .map(|e| e.can_auto_reconnect(now_wall_ms, boot_count))
            .unwrap_or(false)
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_connection_blocker(
    handle: *const c_void,
    now_wall_ms: i64,
    boot_count: i32,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .map(|e| i32::from(e.connection_blocker(now_wall_ms, boot_count)))
            .unwrap_or(1)
    }))
    .unwrap_or(1)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_last_verified_port(handle: *const c_void) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .and_then(AdbEngine::last_verified_port)
            .map(i32::from)
            .unwrap_or(-1)
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_is_connected(handle: *const c_void) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .map(AdbEngine::is_connected)
            .unwrap_or(false)
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_active_port(handle: *const c_void) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .and_then(AdbEngine::active_port)
            .map(i32::from)
            .unwrap_or(-1)
    }))
    .unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_active_generation(handle: *const c_void) -> i64 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .map(|e| e.active_generation() as i64)
            .unwrap_or(0)
    }))
    .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_active_is_tls(handle: *const c_void) -> bool {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        unsafe { engine_ref(handle) }
            .map(AdbEngine::active_is_tls)
            .unwrap_or(false)
    }))
    .unwrap_or(false)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_pair(
    handle: *const c_void,
    port: u16,
    code_ptr: *const u8,
    code_len: usize,
    now_wall_ms: i64,
    boot_count: i32,
    out_guid: *mut GbAdbBytes,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle and buffers validated by JNI caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        let Some(code_raw) = (unsafe { utf8_from_raw(code_ptr, code_len) }) else {
            return ERR_INVALID_INPUT;
        };
        let code = Zeroizing::new(code_raw.to_string());
        match engine.pair(port, &code, now_wall_ms, boot_count) {
            Ok(guid) => {
                // SAFETY: caller supplied valid out pointer.
                unsafe { write_bytes_out(out_guid, guid.into_bytes()) };
                ERR_OK
            }
            Err(err) => err.code(),
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_connect_tls(
    handle: *const c_void,
    port: u16,
    now_wall_ms: i64,
    boot_count: i32,
    out_generation: *mut u64,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        match engine.connect_tls(port, now_wall_ms, boot_count) {
            Ok(gen_id) => {
                if !out_generation.is_null() {
                    // SAFETY: caller supplied valid writable pointer.
                    unsafe { *out_generation = gen_id };
                }
                ERR_OK
            }
            Err(err) => err.code(),
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_connect_legacy(
    handle: *const c_void,
    port: u16,
    out_generation: *mut u64,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        match engine.connect_legacy(port) {
            Ok(gen_id) => {
                if !out_generation.is_null() {
                    // SAFETY: caller supplied valid writable pointer.
                    unsafe { *out_generation = gen_id };
                }
                ERR_OK
            }
            Err(err) => err.code(),
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_verify_connection(
    handle: *const c_void,
    out_verified: *mut bool,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        match engine.verify_connection() {
            Ok(verified) => {
                if !out_verified.is_null() {
                    // SAFETY: caller supplied valid writable pointer.
                    unsafe { *out_verified = verified };
                }
                ERR_OK
            }
            Err(err) => err.code(),
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_exec_shell(
    handle: *const c_void,
    cmd_ptr: *const u8,
    cmd_len: usize,
    timeout_ms: u64,
    max_output_bytes: usize,
    out_result: *mut GbAdbShellOutput,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        if out_result.is_null() {
            return ERR_INVALID_INPUT;
        }
        // SAFETY: handle and command buffer validated by JNI caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        let Some(cmd) = (unsafe { utf8_from_raw(cmd_ptr, cmd_len) }) else {
            return ERR_INVALID_INPUT;
        };
        match engine.exec_shell(cmd, timeout_ms, max_output_bytes) {
            Ok(res) => {
                let (stdout_ptr, stdout_len) = into_owned_buffer(res.stdout.into_bytes());
                let (stderr_ptr, stderr_len) = into_owned_buffer(res.stderr.into_bytes());
                // SAFETY: caller validated `out_result` is writable.
                unsafe {
                    (*out_result).exit_code = res.exit_code;
                    (*out_result).stdout_ptr = stdout_ptr;
                    (*out_result).stdout_len = stdout_len;
                    (*out_result).stderr_ptr = stderr_ptr;
                    (*out_result).stderr_len = stderr_len;
                }
                ERR_OK
            }
            Err(err) => err.code(),
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_deploy_daemon(
    handle: *const c_void,
    local_path_ptr: *const u8,
    local_path_len: usize,
    abi_ptr: *const u8,
    abi_len: usize,
    sha256_ptr: *const u8,
    sha256_len: usize,
    in_native_lib_dir: bool,
    client_uid: u32,
    out_status: *mut GbAdbBytes,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle and input buffers validated by JNI caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        let Some(local_path) = (unsafe { utf8_from_raw(local_path_ptr, local_path_len) }) else {
            return ERR_INVALID_INPUT;
        };
        let Some(abi) = (unsafe { utf8_from_raw(abi_ptr, abi_len) }) else {
            return ERR_INVALID_INPUT;
        };
        let Some(sha256) = (unsafe { utf8_from_raw(sha256_ptr, sha256_len) }) else {
            return ERR_INVALID_INPUT;
        };
        match engine.deploy_and_start_daemon(
            Path::new(local_path),
            abi,
            sha256,
            in_native_lib_dir,
            client_uid,
        ) {
            Ok(status) => {
                // SAFETY: caller supplied valid out pointer.
                unsafe { write_bytes_out(out_status, status.into_bytes()) };
                ERR_OK
            }
            Err(err) => {
                let reason = err.to_string();
                // SAFETY: caller supplied valid out pointer.
                unsafe { write_bytes_out(out_status, reason.into_bytes()) };
                err.code()
            }
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_probe_daemon(
    handle: *const c_void,
    client_uid: u32,
    out_status: *mut GbAdbBytes,
) -> i32 {
    catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        let Some(engine) = (unsafe { engine_ref(handle) }) else {
            return ERR_INVALID_INPUT;
        };
        match engine.probe_daemon(client_uid) {
            DaemonOwnerState::Absent => 0,
            DaemonOwnerState::Shell(status) => {
                // SAFETY: caller supplied valid out pointer.
                unsafe { write_bytes_out(out_status, status.into_bytes()) };
                1
            }
            DaemonOwnerState::Root(status) => {
                // SAFETY: caller supplied valid out pointer.
                unsafe { write_bytes_out(out_status, status.into_bytes()) };
                2
            }
            DaemonOwnerState::AccessDenied => 3,
            DaemonOwnerState::Unverified => 4,
        }
    }))
    .unwrap_or(ERR_INVALID_INPUT)
}

#[no_mangle]
pub unsafe extern "C" fn gb_adb_disconnect(handle: *const c_void) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: handle validity guarded by caller.
        if let Some(engine) = unsafe { engine_ref(handle) } {
            engine.disconnect();
        }
    }));
}
