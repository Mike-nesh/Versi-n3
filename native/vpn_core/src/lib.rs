#![deny(unsafe_op_in_unsafe_fn)]

mod ffi;
mod qos_throttle;
mod refuser;
mod tun_loop;

use std::ffi::c_void;

#[no_mangle]
pub unsafe extern "C" fn gb_vpn_refusal(
    input: *const u8,
    length: usize,
    output: *mut u8,
    capacity: usize,
) -> usize {
    if input.is_null() || output.is_null() || length == 0 || capacity == 0 {
        return 0;
    }
    // SAFETY: the JNI wrapper validates direct-buffer addresses and capacities.
    let input = unsafe { std::slice::from_raw_parts(input, length) };
    // SAFETY: the JNI wrapper validates direct-buffer addresses and capacities.
    let output = unsafe { std::slice::from_raw_parts_mut(output, capacity) };
    refuser::refusal(input, output)
}

#[no_mangle]
pub extern "C" fn gb_qos_configure(uid: i32, bytes_per_second: i32) -> bool {
    qos_throttle::configure(uid, bytes_per_second)
}

#[no_mangle]
pub extern "C" fn gb_qos_remove(uid: i32) {
    qos_throttle::remove(uid);
}

#[no_mangle]
pub extern "C" fn gb_qos_clear() {
    qos_throttle::clear();
}

#[no_mangle]
pub extern "C" fn gb_qos_has_limit(uid: i32) -> bool {
    qos_throttle::has_limit(uid)
}

#[no_mangle]
pub extern "C" fn gb_qos_available(uid: i32, direction: i32) -> i32 {
    qos_throttle::available(uid, direction)
}

#[no_mangle]
pub extern "C" fn gb_qos_reserve(uid: i32, direction: i32, wanted: i32) -> i32 {
    qos_throttle::reserve(uid, direction, wanted)
}

#[no_mangle]
pub extern "C" fn gb_qos_reserve_datagram(uid: i32, direction: i32, length: i32) -> bool {
    qos_throttle::reserve_datagram(uid, direction, length)
}

#[no_mangle]
pub extern "C" fn gb_qos_settle(
    uid: i32,
    direction: i32,
    reserved: i32,
    actual: i32,
) -> bool {
    qos_throttle::settle(uid, direction, reserved, actual)
}

#[no_mangle]
pub extern "C" fn gb_qos_commit_datagram(uid: i32, direction: i32, bytes: i32) -> bool {
    qos_throttle::commit_datagram(uid, direction, bytes)
}

#[no_mangle]
pub extern "C" fn gb_qos_refund_datagram(uid: i32, direction: i32, bytes: i32) {
    qos_throttle::refund_datagram(uid, direction, bytes);
}

#[no_mangle]
pub extern "C" fn gb_qos_suggested_window(uid: i32, maximum: i32) -> i32 {
    qos_throttle::suggested_window(uid, maximum)
}

#[no_mangle]
pub extern "C" fn gb_qos_stats(output: *mut u64, capacity: usize) -> bool {
    if output.is_null() || capacity < 4 {
        return false;
    }
    let snapshot = qos_throttle::stats();
    // SAFETY: JNI supplies a four-element stack-backed output buffer.
    let target = unsafe { std::slice::from_raw_parts_mut(output, 4) };
    target.copy_from_slice(&snapshot);
    true
}

pub type TunReadyCallback = extern "C" fn(*mut c_void) -> bool;
pub type TunPacketCallback = extern "C" fn(*mut c_void, usize) -> bool;
pub type TunFailureCallback = extern "C" fn(*mut c_void, i32);
pub type TunFinishCallback = extern "C" fn(*mut c_void);

#[no_mangle]
pub unsafe extern "C" fn gb_tun_start(
    source_fd: i32,
    mtu: u32,
    packet_buffer: *mut u8,
    packet_capacity: usize,
    context: *mut c_void,
    ready: Option<TunReadyCallback>,
    packet: Option<TunPacketCallback>,
    failure: Option<TunFailureCallback>,
    finish: Option<TunFinishCallback>,
) -> *mut c_void {
    // SAFETY: forwarded unchanged; tun_loop validates all pointer/length arguments.
    unsafe {
        tun_loop::start(
            source_fd,
            mtu,
            packet_buffer,
            packet_capacity,
            context,
            ready,
            packet,
            failure,
            finish,
        )
    }
}

#[no_mangle]
pub unsafe extern "C" fn gb_tun_stop(handle: *mut c_void) {
    // SAFETY: the handle is created and owned by gb_tun_start and stopped once by JNI.
    unsafe { tun_loop::stop(handle) };
}
