use crate::config::{AppPolicy, RuntimeConfig};
use crate::metrics::VpnMetrics;
use crate::owner_cache::HostBridge;
use crate::packet::{
    build_icmp_too_big, build_udp_reply, FlowTuple, MAX_TUN_PACKET_BYTES, MIN_IPV6_MTU,
};
use crate::qos_throttle::{Direction, QosTable};
use std::collections::HashMap;
use std::io;
use std::net::SocketAddr;
use std::os::fd::FromRawFd;
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::net::UdpSocket;
use tokio::sync::{mpsc, watch};

const MAX_ACTIVE_UDP_FLOWS: usize = 256;
const UDP_IDLE_TIMEOUT: Duration = Duration::from_secs(45);
const BACKGROUND_CS1_TOS: libc::c_int = 0x20;

// Frozen Linux kernel UAPI socket option numbers (uapi/linux/in.h, uapi/linux/in6.h).
const LINUX_IP_MTU_DISCOVER: libc::c_int = 10;
const LINUX_IP_PMTUDISC_DO: libc::c_int = 2;
const LINUX_IPV6_MTU_DISCOVER: libc::c_int = 23;
const LINUX_IPV6_PMTUDISC_DO: libc::c_int = 2;

struct UdpFlowEntry {
    flow_id: u64,
    owner_uid: i32,
    throttled: Arc<AtomicBool>,
    effective_mtu: Arc<AtomicU16>,
    socket: Arc<UdpSocket>,
    last_activity_secs: Arc<AtomicU64>,
    shutdown_tx: watch::Sender<bool>,
}

/// RAII guard guaranteeing active UDP flow gauge and table cleanup on task exit or cancellation.
struct UdpFlowGuard {
    tuple: FlowTuple,
    flow_id: u64,
    flows: Arc<Mutex<HashMap<FlowTuple, UdpFlowEntry>>>,
    metrics: Arc<VpnMetrics>,
}

impl Drop for UdpFlowGuard {
    fn drop(&mut self) {
        if let Ok(mut guard) = self.flows.lock() {
            let matches = guard
                .get(&self.tuple)
                .map(|entry| entry.flow_id == self.flow_id)
                .unwrap_or(false);
            if matches {
                guard.remove(&self.tuple);
            }
        }
        self.metrics.dec_active_udp();
    }
}

pub(crate) struct UdpRelay {
    flows: Arc<Mutex<HashMap<FlowTuple, UdpFlowEntry>>>,
    qos: Arc<QosTable>,
    metrics: Arc<VpnMetrics>,
    host: HostBridge,
    epoch: Instant,
    next_flow_id: AtomicU64,
}

impl UdpRelay {
    pub(crate) fn new(
        qos: Arc<QosTable>,
        metrics: Arc<VpnMetrics>,
        host: HostBridge,
    ) -> Self {
        Self {
            flows: Arc::new(Mutex::new(HashMap::with_capacity(64))),
            qos,
            metrics,
            host,
            epoch: Instant::now(),
            next_flow_id: AtomicU64::new(1),
        }
    }

    #[inline]
    fn now_secs(&self) -> u64 {
        self.epoch.elapsed().as_secs()
    }

    /// Cancels every active UDP reader task and closes all underlay sockets immediately
    /// (invoked on underlay network change or engine shutdown).
    pub(crate) fn reset_all(&self) {
        let Ok(mut guard) = self.flows.lock() else {
            return;
        };
        for (_, entry) in guard.drain() {
            let _ = entry.shutdown_tx.send(true);
        }
    }

    /// Applies hot-reloaded per-UID policies and effective MTU to live UDP flows.
    /// Flows whose UID transitioned to Block/Bypass are terminated immediately.
    pub(crate) fn apply_runtime_config(&self, cfg: &RuntimeConfig) {
        let Ok(mut guard) = self.flows.lock() else {
            return;
        };
        let mtu = cfg.underlay.effective_mtu;
        guard.retain(|_, entry| match cfg.policy_for_uid(entry.owner_uid) {
            AppPolicy::Allow => {
                entry.throttled.store(false, Ordering::Release);
                entry.effective_mtu.store(mtu, Ordering::Release);
                true
            }
            AppPolicy::Throttle { .. } => {
                entry.throttled.store(true, Ordering::Release);
                entry.effective_mtu.store(mtu, Ordering::Release);
                true
            }
            AppPolicy::Block | AppPolicy::Bypass => {
                let _ = entry.shutdown_tx.send(true);
                false
            }
        });
    }

    /// Forwards an app -> internet UDP/QUIC datagram non-blockingly.
    /// Returns `Some(icmp_len)` in `tx_buf` if the kernel reports EMSGSIZE (PMTU exceeded)
    /// so the TUN reactor can immediately inject ICMP Fragmentation Needed / Packet Too Big.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn forward_from_tun(
        &self,
        tuple: FlowTuple,
        owner_uid: i32,
        is_throttled: bool,
        dscp_cs1: bool,
        effective_mtu: u16,
        full_ip_frame: &[u8],
        udp_payload: &[u8],
        tx_buf: &mut [u8],
        tun_tx: &mpsc::Sender<Vec<u8>>,
    ) -> Option<usize> {
        let payload_len = udp_payload.len();
        if payload_len > i32::MAX as usize {
            self.metrics.inc_dropped();
            return None;
        }

        if is_throttled
            && payload_len > 0
            && !self
                .qos
                .reserve_datagram(owner_uid, Direction::Upload, payload_len as i32)
        {
            self.metrics.inc_denied_reservation();
            self.metrics.inc_dropped();
            return None;
        }

        let Some((socket, flow_id)) = self.get_or_create_flow(
            tuple,
            owner_uid,
            is_throttled,
            dscp_cs1,
            effective_mtu,
            tun_tx,
        ) else {
            if is_throttled && payload_len > 0 {
                self.qos
                    .refund_datagram(owner_uid, Direction::Upload, payload_len as i32);
            }
            self.metrics.inc_dropped();
            return None;
        };

        match socket.try_send(udp_payload) {
            Ok(sent) => {
                if is_throttled && payload_len > 0 {
                    if sent < payload_len {
                        self.qos.refund_datagram(
                            owner_uid,
                            Direction::Upload,
                            (payload_len - sent) as i32,
                        );
                    }
                    let _ = self
                        .qos
                        .commit_datagram(owner_uid, Direction::Upload, sent as i32);
                    if sent > 0 {
                        self.metrics.add_upload_bytes(sent as u64);
                    }
                }
                None
            }
            Err(err) if err.raw_os_error() == Some(libc::EMSGSIZE) => {
                if is_throttled && payload_len > 0 {
                    self.qos
                        .refund_datagram(owner_uid, Direction::Upload, payload_len as i32);
                }
                let pmtu_target = effective_mtu.min(MIN_IPV6_MTU);
                let icmp_len = build_icmp_too_big(full_ip_frame, pmtu_target, tx_buf);
                if icmp_len > 0 {
                    self.metrics.inc_pmtu_too_big();
                    Some(icmp_len)
                } else {
                    self.metrics.inc_dropped();
                    None
                }
            }
            Err(err) if err.kind() == io::ErrorKind::WouldBlock => {
                if is_throttled && payload_len > 0 {
                    self.qos
                        .refund_datagram(owner_uid, Direction::Upload, payload_len as i32);
                }
                self.metrics.inc_dropped();
                None
            }
            Err(_) => {
                if is_throttled && payload_len > 0 {
                    self.qos
                        .refund_datagram(owner_uid, Direction::Upload, payload_len as i32);
                }
                self.evict_flow(&tuple, flow_id);
                self.metrics.inc_dropped();
                None
            }
        }
    }

    fn get_or_create_flow(
        &self,
        tuple: FlowTuple,
        owner_uid: i32,
        is_throttled: bool,
        dscp_cs1: bool,
        effective_mtu: u16,
        tun_tx: &mpsc::Sender<Vec<u8>>,
    ) -> Option<(Arc<UdpSocket>, u64)> {
        let now = self.now_secs();
        {
            let guard = self.flows.lock().ok()?;
            if let Some(existing) = guard.get(&tuple) {
                if existing.owner_uid == owner_uid {
                    existing.last_activity_secs.store(now, Ordering::Relaxed);
                    existing.throttled.store(is_throttled, Ordering::Release);
                    existing
                        .effective_mtu
                        .store(effective_mtu, Ordering::Release);
                    return Some((Arc::clone(&existing.socket), existing.flow_id));
                }
            }
        }

        let socket = Arc::new(create_connected_protected_udp_socket(
            tuple,
            dscp_cs1,
            &self.host,
        )?);
        let flow_id = self.next_flow_id.fetch_add(1, Ordering::Relaxed);
        let throttled = Arc::new(AtomicBool::new(is_throttled));
        let mtu_atomic = Arc::new(AtomicU16::new(effective_mtu));
        let last_activity = Arc::new(AtomicU64::new(now));
        let (shutdown_tx, shutdown_rx) = watch::channel(false);

        {
            let mut guard = self.flows.lock().ok()?;
            if guard.len() >= MAX_ACTIVE_UDP_FLOWS && !guard.contains_key(&tuple) {
                evict_oldest_flow(&mut guard);
            }
            if let Some(previous) = guard.insert(
                tuple,
                UdpFlowEntry {
                    flow_id,
                    owner_uid,
                    throttled: Arc::clone(&throttled),
                    effective_mtu: Arc::clone(&mtu_atomic),
                    socket: Arc::clone(&socket),
                    last_activity_secs: Arc::clone(&last_activity),
                    shutdown_tx,
                },
            ) {
                let _ = previous.shutdown_tx.send(true);
            }
        }

        self.metrics.inc_active_udp();
        let guard = UdpFlowGuard {
            tuple,
            flow_id,
            flows: Arc::clone(&self.flows),
            metrics: Arc::clone(&self.metrics),
        };
        let reader_socket = Arc::clone(&socket);
        let reader_qos = Arc::clone(&self.qos);
        let reader_metrics = Arc::clone(&self.metrics);
        let reader_tx = tun_tx.clone();
        let epoch = self.epoch;

        tokio::spawn(async move {
            let _guard = guard;
            run_udp_download_loop(
                tuple,
                owner_uid,
                reader_socket,
                throttled,
                mtu_atomic,
                last_activity,
                epoch,
                shutdown_rx,
                reader_qos,
                reader_metrics,
                reader_tx,
            )
            .await;
        });

        Some((socket, flow_id))
    }

    fn evict_flow(&self, tuple: &FlowTuple, expected_flow_id: u64) {
        if let Ok(mut guard) = self.flows.lock() {
            let matches = guard
                .get(tuple)
                .map(|entry| entry.flow_id == expected_flow_id)
                .unwrap_or(false);
            if matches {
                if let Some(removed) = guard.remove(tuple) {
                    let _ = removed.shutdown_tx.send(true);
                }
            }
        }
    }
}

fn evict_oldest_flow(flows: &mut HashMap<FlowTuple, UdpFlowEntry>) {
    let oldest = flows
        .iter()
        .min_by_key(|(_, entry)| entry.last_activity_secs.load(Ordering::Relaxed))
        .map(|(k, _)| *k);
    if let Some(key) = oldest {
        if let Some(removed) = flows.remove(&key) {
            let _ = removed.shutdown_tx.send(true);
        }
    }
}

fn create_connected_protected_udp_socket(
    tuple: FlowTuple,
    dscp_cs1: bool,
    host: &HostBridge,
) -> Option<UdpSocket> {
    let ipv6 = tuple.dst_ip.version() == 6;
    let domain = if ipv6 { libc::AF_INET6 } else { libc::AF_INET };
    // SAFETY: POSIX non-blocking CLOEXEC UDP socket creation.
    let raw_fd = unsafe {
        libc::socket(
            domain,
            libc::SOCK_DGRAM | libc::SOCK_NONBLOCK | libc::SOCK_CLOEXEC,
            0,
        )
    };
    if raw_fd < 0 {
        return None;
    }

    if !host.protect_socket(raw_fd) {
        // SAFETY: raw_fd is owned by us and failed Android VpnService.protect().
        unsafe { libc::close(raw_fd) };
        return None;
    }

    // Preserve DF / Path MTU discovery so QUIC probes get EMSGSIZE rather than silent drops.
    let pmtu_do = if ipv6 {
        LINUX_IPV6_PMTUDISC_DO
    } else {
        LINUX_IP_PMTUDISC_DO
    };
    let (pmtu_level, pmtu_opt) = if ipv6 {
        (libc::IPPROTO_IPV6, LINUX_IPV6_MTU_DISCOVER)
    } else {
        (libc::IPPROTO_IP, LINUX_IP_MTU_DISCOVER)
    };
    // SAFETY: valid integer option pointer and size.
    unsafe {
        libc::setsockopt(
            raw_fd,
            pmtu_level,
            pmtu_opt,
            (&pmtu_do as *const libc::c_int).cast(),
            std::mem::size_of::<libc::c_int>() as libc::socklen_t,
        );
    }

    if dscp_cs1 {
        let tos = BACKGROUND_CS1_TOS;
        let (level, opt) = if ipv6 {
            (libc::IPPROTO_IPV6, libc::IPV6_TCLASS)
        } else {
            (libc::IPPROTO_IP, libc::IP_TOS)
        };
        // SAFETY: valid integer option pointer and size.
        unsafe {
            libc::setsockopt(
                raw_fd,
                level,
                opt,
                (&tos as *const libc::c_int).cast(),
                std::mem::size_of::<libc::c_int>() as libc::socklen_t,
            );
        }
    }

    // SAFETY: raw_fd is valid, non-blocking, and ownership transfers to std::net::UdpSocket.
    let std_sock = unsafe { std::net::UdpSocket::from_raw_fd(raw_fd) };
    let remote = SocketAddr::new(tuple.dst_ip.to_std(), tuple.dst_port);
    // Connecting a UDP socket is synchronous/non-blocking on Linux and filters stray peers.
    if std_sock.connect(remote).is_err() {
        return None;
    }
    UdpSocket::from_std(std_sock).ok()
}

#[allow(clippy::too_many_arguments)]
async fn run_udp_download_loop(
    tuple: FlowTuple,
    owner_uid: i32,
    socket: Arc<UdpSocket>,
    throttled: Arc<AtomicBool>,
    effective_mtu: Arc<AtomicU16>,
    last_activity_secs: Arc<AtomicU64>,
    epoch: Instant,
    mut shutdown_rx: watch::Receiver<bool>,
    qos: Arc<QosTable>,
    metrics: Arc<VpnMetrics>,
    tun_tx: mpsc::Sender<Vec<u8>>,
) {
    let mut rx_buf = [0u8; MAX_TUN_PACKET_BYTES];
    let mut ip_scratch = [0u8; MAX_TUN_PACKET_BYTES];

    loop {
        let recv_event = tokio::select! {
            biased;
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    break;
                }
                continue;
            }
            res = tokio::time::timeout(UDP_IDLE_TIMEOUT, socket.recv(&mut rx_buf)) => res,
        };

        let payload_len = match recv_event {
            Ok(Ok(n)) => n,
            Ok(Err(_)) | Err(_) => break,
        };

        last_activity_secs.store(epoch.elapsed().as_secs(), Ordering::Relaxed);
        let mtu = effective_mtu.load(Ordering::Acquire);
        let ip_len = build_udp_reply(&tuple, &rx_buf[..payload_len], mtu, &mut ip_scratch);
        if ip_len == 0 {
            metrics.inc_dropped();
            continue;
        }

        let is_throttled = throttled.load(Ordering::Acquire);
        if is_throttled
            && payload_len > 0
            && !qos.reserve_datagram(owner_uid, Direction::Download, payload_len as i32)
        {
            metrics.inc_denied_reservation();
            metrics.inc_dropped();
            continue;
        }

        match tun_tx.try_send(ip_scratch[..ip_len].to_vec()) {
            Ok(()) => {
                if is_throttled && payload_len > 0 {
                    let _ = qos.commit_datagram(owner_uid, Direction::Download, payload_len as i32);
                    metrics.add_download_bytes(payload_len as u64);
                }
            }
            Err(_) => {
                if is_throttled && payload_len > 0 {
                    qos.refund_datagram(owner_uid, Direction::Download, payload_len as i32);
                }
                metrics.inc_dropped();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packet::{IpAddrRaw, TransportProto};

    #[test]
    fn flow_guard_decrements_active_udp_gauge_on_drop() {
        let metrics = Arc::new(VpnMetrics::new());
        let flows = Arc::new(Mutex::new(HashMap::new()));
        let tuple = FlowTuple {
            proto: TransportProto::Udp,
            src_ip: IpAddrRaw::V4([10, 215, 173, 1]),
            src_port: 50_000,
            dst_ip: IpAddrRaw::V4([1, 1, 1, 1]),
            dst_port: 443,
        };
        metrics.inc_active_udp();
        assert_eq!(metrics.snapshot().active_udp_flows, 1);
        {
            let _guard = UdpFlowGuard {
                tuple,
                flow_id: 1,
                flows: Arc::clone(&flows),
                metrics: Arc::clone(&metrics),
            };
        }
        assert_eq!(metrics.snapshot().active_udp_flows, 0);
    }
}
