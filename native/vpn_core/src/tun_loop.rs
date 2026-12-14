use crate::ffi::ffi;
use crate::qos_throttle;
use crate::refuser;
use std::ffi::c_void;
use std::os::fd::RawFd;
use std::ptr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

const POLL_TIMEOUT_MS: i32 = 250;
static TUN_PACKETS: AtomicU64 = AtomicU64::new(0);
static TUN_BYTES: AtomicU64 = AtomicU64::new(0);
static TUN_DROPPED: AtomicU64 = AtomicU64::new(0);

type ReadyCallback = extern "C" fn(*mut c_void) -> bool;
type PacketCallback = extern "C" fn(*mut c_void, usize) -> bool;
type FailureCallback = extern "C" fn(*mut c_void, i32);
type FinishCallback = extern "C" fn(*mut c_void);

struct TunHandle {
    stop: Arc<AtomicBool>,
    wake_fd: RawFd,
    tun_fd: RawFd,
    worker: Option<JoinHandle<()>>,
    reporter: Option<JoinHandle<()>>,
    report_lock: Arc<(Mutex<()>, Condvar)>,
}

unsafe fn report_failure(callback: Option<FailureCallback>, context: usize, reason: i32) {
    if let Some(callback) = callback {
        callback(context as *mut c_void, reason);
    }
}

unsafe fn read_loop(
    tun_fd: RawFd,
    wake_fd: RawFd,
    mtu: usize,
    buffer_address: usize,
    capacity: usize,
    context: usize,
    ready: Option<ReadyCallback>,
    packet: Option<PacketCallback>,
    failure: Option<FailureCallback>,
    finish: Option<FinishCallback>,
    stop: Arc<AtomicBool>,
) {
    let buffer = buffer_address as *mut u8;
    let mut descriptors = [
        libc::pollfd {
            fd: tun_fd,
            events: libc::POLLIN,
            revents: 0,
        },
        libc::pollfd {
            fd: wake_fd,
            events: libc::POLLIN,
            revents: 0,
        },
    ];

    while !stop.load(Ordering::Acquire) {
        if let Some(ready) = ready {
            if !ready(context as *mut c_void) {
                // -1 is reserved for an explicit policy/transport revocation.
                unsafe { report_failure(failure, context, -1) };
                break;
            }
        }

        descriptors[0].revents = 0;
        descriptors[1].revents = 0;
        // SAFETY: descriptors is a valid two-element pollfd array.
        let polled = unsafe { libc::poll(descriptors.as_mut_ptr(), 2, POLL_TIMEOUT_MS) };
        if polled < 0 {
            let error = std::io::Error::last_os_error().raw_os_error().unwrap_or(libc::EIO);
            if error == libc::EINTR {
                continue;
            }
            unsafe { report_failure(failure, context, error) };
            break;
        }
        if stop.load(Ordering::Acquire) || (descriptors[1].revents & libc::POLLIN) != 0 {
            break;
        }
        if polled == 0 {
            continue;
        }
        let events = descriptors[0].revents;
        if (events & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL)) != 0 {
            unsafe { report_failure(failure, context, -2) };
            break;
        }
        if (events & libc::POLLIN) == 0 {
            continue;
        }

        // SAFETY: JNI allocated and pinned this buffer for the lifetime of the handle.
        let amount = unsafe { libc::read(tun_fd, buffer.cast(), capacity) };
        if amount < 0 {
            let error = std::io::Error::last_os_error().raw_os_error().unwrap_or(libc::EIO);
            if error == libc::EINTR || error == libc::EAGAIN {
                continue;
            }
            unsafe { report_failure(failure, context, error) };
            break;
        }
        if amount == 0 {
            unsafe { report_failure(failure, context, 0) };
            break;
        }

        let length = amount as usize;
        TUN_PACKETS.fetch_add(1, Ordering::Relaxed);
        TUN_BYTES.fetch_add(length as u64, Ordering::Relaxed);
        if length > mtu || length > capacity {
            TUN_DROPPED.fetch_add(1, Ordering::Relaxed);
            continue;
        }
        if let Some(packet) = packet {
            // The Kotlin callback consumes the direct buffer synchronously. It must not retain it.
            if !packet(context as *mut c_void, length) {
                TUN_DROPPED.fetch_add(1, Ordering::Relaxed);
            }
        } else {
            TUN_DROPPED.fetch_add(1, Ordering::Relaxed);
            break;
        }
    }
    if let Some(finish) = finish {
        finish(context as *mut c_void);
    }
}

fn start_reporter(
    stop: Arc<AtomicBool>,
    report_lock: Arc<(Mutex<()>, Condvar)>,
) -> Option<JoinHandle<()>> {
    thread::Builder::new()
        .name("gb-vpn-metrics-ipc".to_owned())
        .spawn(move || {
            let (lock, wake) = &*report_lock;
            loop {
                let guard = match lock.lock() {
                    Ok(guard) => guard,
                    Err(_) => break,
                };
                let waited = wake.wait_timeout(guard, Duration::from_secs(1));
                let Ok((_guard, _timeout)) = waited else {
                    break;
                };
                if stop.load(Ordering::Acquire) {
                    break;
                }
                let (upload_bytes, download_bytes) = qos_throttle::metric_bytes();
                let _ = ffi::publish_vpn_metrics(
                    TUN_PACKETS.load(Ordering::Relaxed),
                    TUN_BYTES.load(Ordering::Relaxed),
                    TUN_DROPPED.load(Ordering::Relaxed),
                    refuser::refused_count(),
                    upload_bytes,
                    download_bytes,
                );
            }
        })
        .ok()
}

pub(crate) unsafe fn start(
    source_fd: i32,
    mtu: u32,
    packet_buffer: *mut u8,
    packet_capacity: usize,
    context: *mut c_void,
    ready: Option<ReadyCallback>,
    packet: Option<PacketCallback>,
    failure: Option<FailureCallback>,
    finish: Option<FinishCallback>,
) -> *mut c_void {
    if source_fd < 0
        || mtu < 1280
        || mtu > 1500
        || packet_buffer.is_null()
        || packet_capacity < mtu as usize + 1
        || context.is_null()
        || ready.is_none()
        || packet.is_none()
        || finish.is_none()
    {
        return ptr::null_mut();
    }

    // Do not take ownership of the ParcelFileDescriptor's fd; duplicate it before the worker starts.
    // SAFETY: fcntl receives a valid source fd owned by the calling ParcelFileDescriptor.
    let tun_fd = unsafe { libc::fcntl(source_fd, libc::F_DUPFD_CLOEXEC, 0) };
    if tun_fd < 0 {
        return ptr::null_mut();
    }
    // SAFETY: eventfd has no pointer arguments.
    let wake_fd = unsafe { libc::eventfd(0, libc::EFD_CLOEXEC | libc::EFD_NONBLOCK) };
    if wake_fd < 0 {
        unsafe { libc::close(tun_fd) };
        return ptr::null_mut();
    }

    let stop = Arc::new(AtomicBool::new(false));
    let report_lock = Arc::new((Mutex::new(()), Condvar::new()));
    let worker_stop = Arc::clone(&stop);
    let context_value = context as usize;
    let buffer_value = packet_buffer as usize;
    let worker = thread::Builder::new()
        .name("gb-vpn-tun-rust".to_owned())
        .spawn(move || unsafe {
            read_loop(
                tun_fd,
                wake_fd,
                mtu as usize,
                buffer_value,
                packet_capacity,
                context_value,
                ready,
                packet,
                failure,
                finish,
                worker_stop,
            );
        });
    let Ok(worker) = worker else {
        unsafe {
            libc::close(tun_fd);
            libc::close(wake_fd);
        }
        return ptr::null_mut();
    };

    let reporter = start_reporter(Arc::clone(&stop), Arc::clone(&report_lock));
    if reporter.is_none() {
        stop.store(true, Ordering::Release);
        let one: u64 = 1;
        unsafe {
            libc::write(wake_fd, (&one as *const u64).cast(), std::mem::size_of::<u64>());
        }
        let _ = worker.join();
        unsafe {
            libc::close(tun_fd);
            libc::close(wake_fd);
        }
        return ptr::null_mut();
    }

    let handle = Box::new(TunHandle {
        stop,
        wake_fd,
        tun_fd,
        worker: Some(worker),
        reporter,
        report_lock,
    });
    Box::into_raw(handle).cast()
}

pub(crate) unsafe fn stop(handle: *mut c_void) {
    if handle.is_null() {
        return;
    }
    // SAFETY: handle was created by start and is consumed exactly once here.
    let mut handle = unsafe { Box::from_raw(handle.cast::<TunHandle>()) };
    handle.stop.store(true, Ordering::Release);
    handle.report_lock.1.notify_all();
    let one: u64 = 1;
    // SAFETY: wake_fd is owned by this handle and remains open until after join.
    unsafe {
        libc::write(
            handle.wake_fd,
            (&one as *const u64).cast(),
            std::mem::size_of::<u64>(),
        );
    }
    if let Some(worker) = handle.worker.take() {
        let _ = worker.join();
    }
    if let Some(reporter) = handle.reporter.take() {
        let _ = reporter.join();
    }
    // SAFETY: these fds are closed after both worker threads have exited.
    unsafe {
        libc::close(handle.tun_fd);
        libc::close(handle.wake_fd);
    }
}
