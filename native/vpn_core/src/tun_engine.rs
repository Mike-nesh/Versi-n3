use crate::config::{
    AppPolicy, ConfigStore, DnsFilterConfig, EngineMode, TunnelEndpoints, MAX_TUN_MTU,
};
use crate::dns_proxy::{DnsProxy, DNS_PORT};
use crate::ipc::client as ipc_client;
use crate::ipc::protocol::VpnMetricsPayload;
use crate::metrics::{VpnMetrics, VpnMetricsSnapshot};
use crate::owner_cache::{
    EngineFailureCallback, HostBridge, OwnerCache, ProtectSocketCallback, ResolveOwnerUidCallback,
};
use crate::packet::{
    build_icmp_too_big, parse_ip_header, parse_tun_packet, PacketError, ParsedTransport,
};
use crate::qos_throttle::QosTable;
use crate::refuser::{refuse_parsed, RefusalRateLimiter};
use crate::tcp_proxy::TcpProxy;
use crate::udp_relay::UdpRelay;
use std::ffi::c_void;
use std::io;
use std::os::fd::{AsRawFd, RawFd};
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::unix::AsyncFd;
use tokio::runtime::{Builder as RuntimeBuilder, Runtime};
use tokio::sync::{mpsc, watch};

const TUN_BUFFER_CAPACITY: usize = MAX_TUN_MTU as usize + 64;
const TUN_TX_QUEUE_CAPACITY: usize = 512;
const SHUTDOWN_TIMEOUT_MS: u64 = 1_500;
const METRICS_BASE_INTERVAL_SECS: u64 = 1;
const METRICS_MAX_BACKOFF_SECS: u64 = 30;

struct TunFd(RawFd);

impl AsRawFd for TunFd {
    fn as_raw_fd(&self) -> RawFd {
        self.0
    }
}

impl Drop for TunFd {
    fn drop(&mut self) {
        if self.0 >= 0 {
            // SAFETY: TunFd owns the duplicated descriptor created via F_DUPFD_CLOEXEC.
            unsafe { libc::close(self.0) };
            self.0 = -1;
        }
    }
}

pub(crate) struct VpnEngineHandle {
    runtime: Option<Runtime>,
    stop_tx: watch::Sender<bool>,
    running: Arc<AtomicBool>,
    config: Arc<ConfigStore>,
    metrics: Arc<VpnMetrics>,
    qos: Arc<QosTable>,
}

fn read_tun_nonblocking(fd: RawFd, buf: &mut [u8]) -> io::Result<usize> {
    // SAFETY: `fd` is a valid non-blocking TUN descriptor and `buf` is uniquely borrowed.
    let n = unsafe { libc::read(fd, buf.as_mut_ptr().cast(), buf.len()) };
    if n < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(n as usize)
    }
}

fn write_tun_nonblocking(fd: RawFd, buf: &[u8]) -> io::Result<usize> {
    // SAFETY: `fd` is a valid non-blocking TUN descriptor and `buf` is valid for `buf.len()`.
    let n = unsafe { libc::write(fd, buf.as_ptr().cast(), buf.len()) };
    if n < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(n as usize)
    }
}

async fn write_tun_packet(async_fd: &AsyncFd<TunFd>, data: &[u8]) -> io::Result<usize> {
    loop {
        let mut guard = async_fd.writable().await?;
        match guard.try_io(|inner| write_tun_nonblocking(inner.get_ref().as_raw_fd(), data)) {
            Ok(result) => return result,
            Err(_would_block) => continue,
        }
    }
}

async fn run_tun_reactor(
    tun_fd: TunFd,
    config: Arc<ConfigStore>,
    qos: Arc<QosTable>,
    metrics: Arc<VpnMetrics>,
    running: Arc<AtomicBool>,
    mut stop_rx: watch::Receiver<bool>,
    host: HostBridge,
) {
    let async_fd = match AsyncFd::new(tun_fd) {
        Ok(fd) => fd,
        Err(err) => {
            running.store(false, Ordering::Release);
            host.report_failure(err.raw_os_error().unwrap_or(libc::EIO));
            return;
        }
    };

    let (tun_tx, mut tun_rx) = mpsc::channel::<Vec<u8>>(TUN_TX_QUEUE_CAPACITY);
    let dns_proxy = DnsProxy::new(Arc::clone(&metrics), host);
    let udp_relay = UdpRelay::new(Arc::clone(&qos), Arc::clone(&metrics), host);
    let tcp_proxy = TcpProxy::new(Arc::clone(&qos), Arc::clone(&metrics), host);
    let mut owner_cache = OwnerCache::new();

    // Reusable MTU buffers for synchronous RX and zero-alloc TX responses.
    let mut rx_buf = vec![0u8; TUN_BUFFER_CAPACITY];
    let mut tx_buf = vec![0u8; TUN_BUFFER_CAPACITY];

    let initial_cfg = config.snapshot();
    let mut refusal_limiter = RefusalRateLimiter::new(initial_cfg.max_refusals_per_second);
    let mut cached_rev = initial_cfg.policy_revision;
    let mut cached_net_gen = initial_cfg.underlay.generation;
    let mut active_cfg = initial_cfg;

    loop {
        if *stop_rx.borrow() {
            break;
        }

        let current_rev = config.policy_revision();
        let current_net_gen = config.network_generation();
        if current_rev != cached_rev || current_net_gen != cached_net_gen {
            let network_changed = current_net_gen != cached_net_gen;
            owner_cache.clear();
            active_cfg = config.snapshot();
            cached_rev = active_cfg.policy_revision;
            cached_net_gen = active_cfg.underlay.generation;
            if network_changed {
                dns_proxy.clear_cache();
                udp_relay.reset_all();
                tcp_proxy.reset_all();
            } else {
                udp_relay.apply_runtime_config(&active_cfg);
                tcp_proxy.apply_runtime_config(&active_cfg);
            }
        }

        enum Event {
            Stop,
            Outbound(Vec<u8>),
            Readable(io::Result<usize>),
        }

        let event = tokio::select! {
            biased;
            _ = stop_rx.changed() => {
                if *stop_rx.borrow() {
                    Event::Stop
                } else {
                    continue;
                }
            }
            Some(outbound) = tun_rx.recv() => Event::Outbound(outbound),
            ready = async_fd.readable() => {
                let mut guard = match ready {
                    Ok(g) => g,
                    Err(err) => {
                        if !*stop_rx.borrow() {
                            host.report_failure(err.raw_os_error().unwrap_or(libc::EIO));
                        }
                        break;
                    }
                };
                match guard.try_io(|inner| {
                    read_tun_nonblocking(inner.get_ref().as_raw_fd(), &mut rx_buf)
                }) {
                    Ok(res) => Event::Readable(res),
                    Err(_would_block) => continue,
                }
            }
        };

        let packet_len = match event {
            Event::Stop => break,
            Event::Outbound(outbound) => {
                if !outbound.is_empty() && write_tun_packet(&async_fd, &outbound).await.is_err() {
                    metrics.inc_dropped();
                }
                continue;
            }
            Event::Readable(Ok(0)) => {
                if !*stop_rx.borrow() {
                    host.report_failure(0);
                }
                break;
            }
            Event::Readable(Ok(n)) => n,
            Event::Readable(Err(err)) if err.raw_os_error() == Some(libc::EINTR) => continue,
            Event::Readable(Err(err)) => {
                if !*stop_rx.borrow() {
                    host.report_failure(err.raw_os_error().unwrap_or(libc::EIO));
                }
                break;
            }
        };

        let frame = &rx_buf[..packet_len];
        let ip_version = frame[0] >> 4;
        metrics.record_tun_rx(packet_len as u64, ip_version);

        if active_cfg.mode == EngineMode::BlockOnly {
            handle_block_frame(frame, &mut tx_buf, &mut refusal_limiter, &metrics, &async_fd)
                .await;
            continue;
        }

        match parse_tun_packet(
            frame,
            active_cfg.underlay.effective_mtu,
            &active_cfg.endpoints.ipv4,
            &active_cfg.endpoints.ipv6,
        ) {
            Ok(parsed) => {
                let tuple = parsed.flow_tuple();
                let owner_uid = owner_cache.resolve(tuple, cached_rev, cached_net_gen, &host);
                let policy = active_cfg.policy_for_uid(owner_uid);

                match policy {
                    AppPolicy::Block | AppPolicy::Bypass => {
                        if refusal_limiter.allow() {
                            let reply_len = refuse_parsed(frame, &parsed.ip, &mut tx_buf);
                            if reply_len > 0
                                && write_tun_packet(&async_fd, &tx_buf[..reply_len])
                                    .await
                                    .is_ok()
                            {
                                metrics.inc_refused();
                            } else {
                                metrics.inc_dropped();
                            }
                        } else {
                            metrics.inc_dropped();
                        }
                    }
                    AppPolicy::Allow | AppPolicy::Throttle { .. } => {
                        let is_throttled = matches!(policy, AppPolicy::Throttle { .. });
                        let dscp_cs1 = active_cfg.underlay.dscp_opt_in && is_throttled;
                        let effective_mtu = active_cfg.underlay.effective_mtu;

                        match parsed.transport {
                            ParsedTransport::Udp(udp) if udp.dst_port == DNS_PORT => {
                                let udp_payload =
                                    &frame[udp.payload_offset..udp.payload_offset + udp.payload_len];
                                if let Some(reply_len) = dns_proxy.handle_query(
                                    tuple,
                                    owner_uid,
                                    udp_payload,
                                    &active_cfg.dns_filter,
                                    effective_mtu,
                                    dscp_cs1,
                                    &mut tx_buf,
                                    &tun_tx,
                                ) {
                                    if write_tun_packet(&async_fd, &tx_buf[..reply_len])
                                        .await
                                        .is_err()
                                    {
                                        metrics.inc_dropped();
                                    }
                                }
                            }
                            ParsedTransport::Udp(udp) => {
                                let udp_payload =
                                    &frame[udp.payload_offset..udp.payload_offset + udp.payload_len];
                                if let Some(icmp_len) = udp_relay.forward_from_tun(
                                    tuple,
                                    owner_uid,
                                    is_throttled,
                                    dscp_cs1,
                                    effective_mtu,
                                    frame,
                                    udp_payload,
                                    &mut tx_buf,
                                    &tun_tx,
                                ) {
                                    if write_tun_packet(&async_fd, &tx_buf[..icmp_len])
                                        .await
                                        .is_err()
                                    {
                                        metrics.inc_dropped();
                                    }
                                }
                            }
                            ParsedTransport::Tcp(tcp) => {
                                let tcp_payload =
                                    &frame[tcp.payload_offset..tcp.payload_offset + tcp.payload_len];
                                let accepted = tcp_proxy.handle_from_tun(
                                    tuple,
                                    &tcp,
                                    tcp_payload,
                                    owner_uid,
                                    is_throttled,
                                    dscp_cs1,
                                    effective_mtu,
                                    &tun_tx,
                                );
                                if !accepted && refusal_limiter.allow() {
                                    let reply_len = refuse_parsed(frame, &parsed.ip, &mut tx_buf);
                                    if reply_len > 0
                                        && write_tun_packet(&async_fd, &tx_buf[..reply_len])
                                            .await
                                            .is_ok()
                                    {
                                        metrics.inc_refused();
                                    } else {
                                        metrics.inc_dropped();
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Err(PacketError::TooBig { effective_mtu }) => {
                let icmp_len = build_icmp_too_big(frame, effective_mtu, &mut tx_buf);
                if icmp_len > 0 && write_tun_packet(&async_fd, &tx_buf[..icmp_len]).await.is_ok() {
                    metrics.inc_pmtu_too_big();
                } else {
                    metrics.inc_dropped();
                }
            }
            Err(_) => {
                metrics.inc_dropped();
            }
        }
    }

    tcp_proxy.reset_all();
    udp_relay.reset_all();
    running.store(false, Ordering::Release);
}

async fn handle_block_frame(
    frame: &[u8],
    tx_buf: &mut [u8],
    refusal_limiter: &mut RefusalRateLimiter,
    metrics: &VpnMetrics,
    async_fd: &AsyncFd<TunFd>,
) {
    let Ok(ip) = parse_ip_header(frame) else {
        metrics.inc_dropped();
        return;
    };
    if !refusal_limiter.allow() {
        metrics.inc_dropped();
        return;
    }
    let reply_len = refuse_parsed(frame, &ip, tx_buf);
    if reply_len == 0 {
        metrics.inc_dropped();
        return;
    }
    match write_tun_packet(async_fd, &tx_buf[..reply_len]).await {
        Ok(written) if written == reply_len => metrics.inc_refused(),
        _ => metrics.inc_dropped(),
    }
}

async fn run_metrics_reporter(
    metrics: Arc<VpnMetrics>,
    mut stop_rx: watch::Receiver<bool>,
) {
    let mut backoff_secs = METRICS_BASE_INTERVAL_SECS;
    loop {
        tokio::select! {
            biased;
            _ = stop_rx.changed() => {
                if *stop_rx.borrow() {
                    break;
                }
            }
            _ = tokio::time::sleep(Duration::from_secs(backoff_secs)) => {}
        }
        if *stop_rx.borrow() {
            break;
        }
        let snap = metrics.snapshot();
        let payload = VpnMetricsPayload {
            packets: snap.tun_packets,
            bytes: snap.tun_bytes,
            dropped: snap.dropped_packets,
            refused: snap.refused_packets,
            upload_bytes: snap.upload_bytes,
            download_bytes: snap.download_bytes,
            active_tcp: snap.active_tcp_flows,
            active_udp: snap.active_udp_flows,
            dns_hits: snap.dns_cache_hits,
            dns_blocked: snap.dns_blocked_domains,
            ipv4_packets: snap.ipv4_packets,
            ipv6_packets: snap.ipv6_packets,
        };
        let delivered = tokio::task::spawn_blocking(move || ipc_client::publish_vpn_metrics(&payload))
            .await
            .unwrap_or(false);

        if delivered {
            backoff_secs = METRICS_BASE_INTERVAL_SECS;
        } else {
            backoff_secs = (backoff_secs * 2).min(METRICS_MAX_BACKOFF_SECS);
        }
    }
}

fn duplicate_nonblocking_tun_fd(source_fd: RawFd) -> Option<TunFd> {
    if source_fd < 0 {
        return None;
    }
    // SAFETY: F_DUPFD_CLOEXEC duplicates the descriptor without closing the caller's ParcelFileDescriptor.
    let dup_fd = unsafe { libc::fcntl(source_fd, libc::F_DUPFD_CLOEXEC, 0) };
    if dup_fd < 0 {
        return None;
    }
    // SAFETY: Query and enable O_NONBLOCK on our private duplicated descriptor.
    let flags = unsafe { libc::fcntl(dup_fd, libc::F_GETFL) };
    if flags < 0 || unsafe { libc::fcntl(dup_fd, libc::F_SETFL, flags | libc::O_NONBLOCK) } < 0 {
        unsafe { libc::close(dup_fd) };
        return None;
    }
    Some(TunFd(dup_fd))
}

#[allow(clippy::too_many_arguments)]
pub(crate) unsafe fn start(
    source_fd: i32,
    mode_raw: u8,
    mtu: u16,
    ipv4: [u8; 4],
    ipv6: [u8; 16],
    context: *mut c_void,
    protect_cb: Option<ProtectSocketCallback>,
    resolve_uid_cb: Option<ResolveOwnerUidCallback>,
    failure_cb: Option<EngineFailureCallback>,
) -> *mut c_void {
    let mode = match mode_raw {
        0 => EngineMode::BlockOnly,
        1 => EngineMode::Hybrid,
        _ => return ptr::null_mut(),
    };
    let Some(endpoints) = TunnelEndpoints::new(ipv4, ipv6, mtu) else {
        return ptr::null_mut();
    };
    let Some(tun_fd) = duplicate_nonblocking_tun_fd(source_fd) else {
        return ptr::null_mut();
    };

    let Ok(runtime) = RuntimeBuilder::new_multi_thread()
        .worker_threads(2)
        .thread_name("gb-vpn-tokio")
        .enable_io()
        .enable_time()
        .build()
    else {
        return ptr::null_mut();
    };

    let config = Arc::new(ConfigStore::new(mode, endpoints));
    let metrics = Arc::new(VpnMetrics::new());
    let qos = Arc::new(QosTable::new());
    let running = Arc::new(AtomicBool::new(true));
    let (stop_tx, stop_rx) = watch::channel(false);
    let host = HostBridge::new(context, protect_cb, resolve_uid_cb, failure_cb);

    let reactor_stop = stop_rx.clone();
    let reactor_config = Arc::clone(&config);
    let reactor_qos = Arc::clone(&qos);
    let reactor_metrics = Arc::clone(&metrics);
    let reactor_running = Arc::clone(&running);

    runtime.spawn(async move {
        run_tun_reactor(
            tun_fd,
            reactor_config,
            reactor_qos,
            reactor_metrics,
            reactor_running,
            reactor_stop,
            host,
        )
        .await;
    });

    let reporter_metrics = Arc::clone(&metrics);
    runtime.spawn(async move {
        run_metrics_reporter(reporter_metrics, stop_rx).await;
    });

    let handle = Box::new(VpnEngineHandle {
        runtime: Some(runtime),
        stop_tx,
        running,
        config,
        metrics,
        qos,
    });
    Box::into_raw(handle).cast()
}

pub(crate) unsafe fn stop(handle: *mut c_void) {
    if handle.is_null() {
        return;
    }
    // SAFETY: handle was allocated by `start` and is freed exactly once here.
    let mut engine = unsafe { Box::from_raw(handle.cast::<VpnEngineHandle>()) };
    let _ = engine.stop_tx.send(true);
    engine.running.store(false, Ordering::Release);
    if let Some(runtime) = engine.runtime.take() {
        runtime.shutdown_timeout(Duration::from_millis(SHUTDOWN_TIMEOUT_MS));
    }
}

pub(crate) unsafe fn is_running(handle: *const c_void) -> bool {
    if handle.is_null() {
        return false;
    }
    // SAFETY: caller ensures `handle` is live for the duration of the call.
    let engine = unsafe { &*handle.cast::<VpnEngineHandle>() };
    engine.running.load(Ordering::Acquire)
}

pub(crate) unsafe fn read_metrics(handle: *const c_void) -> Option<VpnMetricsSnapshot> {
    if handle.is_null() {
        return None;
    }
    // SAFETY: caller ensures `handle` is live for the duration of the call.
    let engine = unsafe { &*handle.cast::<VpnEngineHandle>() };
    Some(engine.metrics.snapshot())
}

pub(crate) unsafe fn update_policies(
    handle: *const c_void,
    uids: &[i32],
    policies: &[u8],
    rates_bps: &[u32],
) -> i32 {
    if handle.is_null() || uids.len() != policies.len() || uids.len() != rates_bps.len() {
        return -1;
    }
    // SAFETY: caller ensures `handle` is live for the duration of the call.
    let engine = unsafe { &*handle.cast::<VpnEngineHandle>() };
    engine.qos.clear();
    let mut parsed = Vec::with_capacity(uids.len());
    for idx in 0..uids.len() {
        let Some(policy) = AppPolicy::from_raw(policies[idx], rates_bps[idx]) else {
            continue;
        };
        if let AppPolicy::Throttle { bytes_per_second } = policy {
            let _ = engine.qos.configure(uids[idx], bytes_per_second as i32);
        }
        parsed.push((uids[idx], policy));
    }
    let limited = engine.config.replace_policies(parsed);
    engine.metrics.set_limited_uid_count(limited as u64);
    limited as i32
}

pub(crate) unsafe fn update_dns_filter(
    handle: *const c_void,
    enabled: bool,
    joined_domains: &str,
) -> i32 {
    if handle.is_null() {
        return -1;
    }
    // SAFETY: caller ensures `handle` is live for the duration of the call.
    let engine = unsafe { &*handle.cast::<VpnEngineHandle>() };
    let filter = DnsFilterConfig::new(
        enabled,
        joined_domains
            .split(['\n', ',', ';'])
            .map(str::trim)
            .filter(|s| !s.is_empty()),
    );
    engine.config.replace_dns_filter(filter) as i32
}

pub(crate) unsafe fn update_underlay(
    handle: *const c_void,
    network_handle: Option<u64>,
    observed_mtu: Option<u16>,
    validated: bool,
    dscp_opt_in: bool,
) -> bool {
    if handle.is_null() {
        return false;
    }
    // SAFETY: caller ensures `handle` is live for the duration of the call.
    let engine = unsafe { &*handle.cast::<VpnEngineHandle>() };
    engine
        .config
        .update_underlay(network_handle, observed_mtu, validated, dscp_opt_in);
    true
}
