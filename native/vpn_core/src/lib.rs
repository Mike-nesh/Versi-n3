#![deny(unsafe_op_in_unsafe_fn)]

pub(crate) mod adb;
pub(crate) mod config;
pub(crate) mod dns_proxy;
pub(crate) mod ipc;
pub(crate) mod metrics;
pub(crate) mod owner_cache;
pub(crate) mod packet;
pub(crate) mod persistence;
pub(crate) mod qos_throttle;
pub(crate) mod refuser;
pub(crate) mod tcp_proxy;
mod tun_engine;
pub(crate) mod udp_relay;

pub use crate::adb::c_api::{
    gb_adb_active_generation, gb_adb_active_is_tls, gb_adb_active_port, gb_adb_bytes_free,
    gb_adb_can_auto_reconnect, gb_adb_connect_legacy, gb_adb_connect_tls,
    gb_adb_connection_blocker, gb_adb_deploy_daemon, gb_adb_disconnect, gb_adb_engine_destroy,
    gb_adb_engine_open, gb_adb_exec_shell, gb_adb_has_saved_pairing, gb_adb_is_connected,
    gb_adb_last_verified_port, gb_adb_pair, gb_adb_probe_daemon, gb_adb_verify_connection,
    GbAdbBytes, GbAdbShellOutput,
};

pub use crate::ipc::c_api::{
    gb_codec_extended_journal_open_base64, gb_codec_extended_journal_seal_base64,
    gb_codec_profile_open_base64, gb_codec_profile_seal_base64, gb_codec_profile_snapshot_open,
    gb_codec_profile_snapshot_seal, gb_codec_tuning_journal_open, gb_codec_tuning_journal_seal,
    gb_codec_validate_tuning_transaction, gb_ipc_legacy_control, gb_ipc_probe_daemon,
    gb_ipc_read_all_diagnostics, gb_ipc_read_diagnostics, gb_ipc_send_command,
    gb_ipc_update_session,
};

use crate::metrics::METRICS_FIELD_COUNT;
use crate::owner_cache::{EngineFailureCallback, ProtectSocketCallback, ResolveOwnerUidCallback};
use std::ffi::c_void;

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_start(
    source_fd: i32,
    mode: u8,
    mtu: u16,
    ipv4_ptr: *const u8,
    ipv6_ptr: *const u8,
    context: *mut c_void,
    protect_cb: Option<ProtectSocketCallback>,
    resolve_uid_cb: Option<ResolveOwnerUidCallback>,
    failure_cb: Option<EngineFailureCallback>,
) -> *mut c_void {
    if ipv4_ptr.is_null() || ipv6_ptr.is_null() {
        return std::ptr::null_mut();
    }
    let mut ipv4 = [0u8; 4];
    let mut ipv6 = [0u8; 16];
    // SAFETY: JNI validates exact 4-byte IPv4 and 16-byte IPv6 buffers before calling.
    unsafe {
        std::ptr::copy_nonoverlapping(ipv4_ptr, ipv4.as_mut_ptr(), 4);
        std::ptr::copy_nonoverlapping(ipv6_ptr, ipv6.as_mut_ptr(), 16);
        tun_engine::start(
            source_fd,
            mode,
            mtu,
            ipv4,
            ipv6,
            context,
            protect_cb,
            resolve_uid_cb,
            failure_cb,
        )
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_stop(handle: *mut c_void) {
    // SAFETY: handle is created by gb_vpn_engine_start and stopped once by JNI.
    unsafe { tun_engine::stop(handle) };
}

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_is_running(handle: *const c_void) -> bool {
    // SAFETY: handle lifetime is guarded by the JNI caller.
    unsafe { tun_engine::is_running(handle) }
}

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_read_metrics(
    handle: *const c_void,
    output: *mut u64,
    capacity: usize,
) -> bool {
    if output.is_null() || capacity < METRICS_FIELD_COUNT {
        return false;
    }
    // SAFETY: handle lifetime and output buffer length are validated by JNI.
    let Some(snapshot) = (unsafe { tun_engine::read_metrics(handle) }) else {
        return false;
    };
    let values = snapshot.to_array();
    // SAFETY: output has at least METRICS_FIELD_COUNT writable u64 elements.
    let target = unsafe { std::slice::from_raw_parts_mut(output, METRICS_FIELD_COUNT) };
    target.copy_from_slice(&values);
    true
}

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_update_policies(
    handle: *const c_void,
    uids_ptr: *const i32,
    policies_ptr: *const u8,
    rates_ptr: *const u32,
    count: usize,
) -> i32 {
    if handle.is_null() {
        return -1;
    }
    if count == 0 {
        // SAFETY: empty slices do not dereference pointers.
        return unsafe { tun_engine::update_policies(handle, &[], &[], &[]) };
    }
    if uids_ptr.is_null() || policies_ptr.is_null() || rates_ptr.is_null() {
        return -1;
    }
    // SAFETY: JNI pins valid arrays of length `count` for this call.
    unsafe {
        let uids = std::slice::from_raw_parts(uids_ptr, count);
        let policies = std::slice::from_raw_parts(policies_ptr, count);
        let rates = std::slice::from_raw_parts(rates_ptr, count);
        tun_engine::update_policies(handle, uids, policies, rates)
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_update_dns(
    handle: *const c_void,
    enabled: bool,
    domains_ptr: *const u8,
    domains_len: usize,
) -> i32 {
    if handle.is_null() {
        return -1;
    }
    let joined = if domains_len == 0 || domains_ptr.is_null() {
        ""
    } else {
        // SAFETY: JNI supplies valid UTF-8 bytes of length `domains_len`.
        let raw = unsafe { std::slice::from_raw_parts(domains_ptr, domains_len) };
        let Ok(text) = std::str::from_utf8(raw) else {
            return -1;
        };
        text
    };
    // SAFETY: handle lifetime is guarded by the JNI caller.
    unsafe { tun_engine::update_dns_filter(handle, enabled, joined) }
}

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_engine_update_underlay(
    handle: *const c_void,
    has_network: bool,
    network_handle: u64,
    observed_mtu: i32,
    validated: bool,
    dscp_opt_in: bool,
) -> bool {
    let net = if has_network && network_handle != 0 {
        Some(network_handle)
    } else {
        None
    };
    let mtu = if (1280..=9000).contains(&observed_mtu) {
        Some(observed_mtu as u16)
    } else {
        None
    };
    // SAFETY: handle lifetime is guarded by the JNI caller.
    unsafe { tun_engine::update_underlay(handle, net, mtu, validated, dscp_opt_in) }
}
