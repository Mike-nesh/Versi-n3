use crate::config::{AppPolicy, RuntimeConfig};
use crate::metrics::VpnMetrics;
use crate::owner_cache::HostBridge;
use crate::packet::{
    build_tcp_reply, FlowTuple, IpAddrRaw, TcpHeaderView, MAX_TUN_PACKET_BYTES, TCP_FLAG_ACK,
    TCP_FLAG_FIN, TCP_FLAG_PSH, TCP_FLAG_RST, TCP_FLAG_SYN,
};
use crate::qos_throttle::{Direction, QosTable};
use bytes::Bytes;
use std::collections::{HashMap, VecDeque};
use std::io;
use std::os::fd::FromRawFd;
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::AsyncWriteExt;
use tokio::net::TcpStream;
use tokio::sync::{mpsc, watch};

const MAX_ACTIVE_TCP_FLOWS: usize = 256;
const INGRESS_QUEUE_CAPACITY: usize = 64;
const UPLOAD_BUFFER_CAPACITY: usize = 32 * 1024;
const MAX_INFLIGHT_BYTES: usize = 64 * 1024;
const DEFAULT_MSS: usize = 1_400;
const MIN_MSS: usize = 536;
const TCP_CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const TCP_IDLE_TIMEOUT: Duration = Duration::from_secs(180);
const QOS_PACING_INTERVAL: Duration = Duration::from_millis(15);
const INITIAL_RTO_MS: u64 = 250;
const MIN_RTO_MS: u64 = 120;
const MAX_RTO_MS: u64 = 4_000;
const MAX_RETRIES: u8 = 6;
const BACKGROUND_CS1_TOS: libc::c_int = 0x20;

static NEXT_SERVER_ISN: AtomicU32 = AtomicU32::new(0x1A2B_3C4D);

#[inline]
fn next_isn() -> u32 {
    NEXT_SERVER_ISN
        .fetch_add(0x0101_3579, Ordering::Relaxed)
        .wrapping_mul(2_654_435_761)
}

#[inline]
fn seq_lt(a: u32, b: u32) -> bool {
    (a.wrapping_sub(b) as i32) < 0
}

#[inline]
fn seq_le(a: u32, b: u32) -> bool {
    (a.wrapping_sub(b) as i32) <= 0
}

#[inline]
fn seq_gt(a: u32, b: u32) -> bool {
    (a.wrapping_sub(b) as i32) > 0
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum TcpPhase {
    Connecting,
    SynReceived,
    Established,
    ClientHalfClosed,
    ServerHalfClosed,
    BothHalfClosed,
    Closed,
}

#[derive(Clone)]
struct InflightSegment {
    seq: u32,
    seq_len: u32,
    flags: u8,
    syn_mss: Option<u16>,
    payload: Bytes,
    sent_at: Instant,
    retries: u8,
}

impl InflightSegment {
    #[inline]
    fn end_seq(&self) -> u32 {
        self.seq.wrapping_add(self.seq_len)
    }
}

/// Sliding-window TCP retransmission and sequence-tracking state machine.
struct TcpWindowState {
    phase: TcpPhase,
    client_isn: u32,
    client_next: u32,
    server_isn: u32,
    server_next: u32,
    peer_window: usize,
    mss: usize,
    in_flight: VecDeque<InflightSegment>,
    in_flight_bytes: usize,
    dup_ack_count: u8,
    last_ack: u32,
    srtt_ms: f64,
    rttvar_ms: f64,
    rto_ms: u64,
    server_fin_acked: bool,
}

impl TcpWindowState {
    fn new(client_isn: u32, server_isn: u32, client_mss: usize, effective_mtu: u16, ipv6: bool) -> Self {
        let ip_hdr = if ipv6 { 40 } else { 20 };
        let max_tun_mss = usize::from(effective_mtu).saturating_sub(ip_hdr + 20);
        let negotiated_mss = client_mss.clamp(MIN_MSS, max_tun_mss.max(MIN_MSS));
        Self {
            phase: TcpPhase::Connecting,
            client_isn,
            client_next: client_isn.wrapping_add(1),
            server_isn,
            server_next: server_isn,
            peer_window: 65_535,
            mss: negotiated_mss,
            in_flight: VecDeque::with_capacity(16),
            in_flight_bytes: 0,
            dup_ack_count: 0,
            last_ack: server_isn,
            srtt_ms: INITIAL_RTO_MS as f64,
            rttvar_ms: (INITIAL_RTO_MS / 2) as f64,
            rto_ms: INITIAL_RTO_MS,
            server_fin_acked: false,
        }
    }

    #[inline]
    fn effective_send_window(&self) -> usize {
        self.peer_window.min(MAX_INFLIGHT_BYTES)
    }

    #[inline]
    fn available_send_window(&self) -> usize {
        self.effective_send_window()
            .saturating_sub(self.in_flight_bytes)
    }

    fn update_rto(&mut self, sample_ms: u64) {
        let sample = sample_ms.max(1) as f64;
        let diff = (self.srtt_ms - sample).abs();
        self.rttvar_ms = 0.75 * self.rttvar_ms + 0.25 * diff;
        self.srtt_ms = 0.875 * self.srtt_ms + 0.125 * sample;
        let computed = (self.srtt_ms + 4.0 * self.rttvar_ms).round() as u64;
        self.rto_ms = computed.clamp(MIN_RTO_MS, MAX_RTO_MS);
    }

    fn enqueue_syn_ack(&mut self, now: Instant) -> InflightSegment {
        self.phase = TcpPhase::SynReceived;
        let seg = InflightSegment {
            seq: self.server_isn,
            seq_len: 1,
            flags: TCP_FLAG_SYN | TCP_FLAG_ACK,
            syn_mss: Some(self.mss as u16),
            payload: Bytes::new(),
            sent_at: now,
            retries: 0,
        };
        self.server_next = self.server_isn.wrapping_add(1);
        self.in_flight.push_back(seg.clone());
        seg
    }

    fn enqueue_data(&mut self, payload: Bytes, push: bool, now: Instant) -> InflightSegment {
        let len = payload.len();
        let flags = if push {
            TCP_FLAG_ACK | TCP_FLAG_PSH
        } else {
            TCP_FLAG_ACK
        };
        let seg = InflightSegment {
            seq: self.server_next,
            seq_len: len as u32,
            flags,
            syn_mss: None,
            payload,
            sent_at: now,
            retries: 0,
        };
        self.server_next = self.server_next.wrapping_add(len as u32);
        self.in_flight_bytes += len;
        self.in_flight.push_back(seg.clone());
        seg
    }

    fn enqueue_fin(&mut self, now: Instant) -> InflightSegment {
        let seg = InflightSegment {
            seq: self.server_next,
            seq_len: 1,
            flags: TCP_FLAG_FIN | TCP_FLAG_ACK,
            syn_mss: None,
            payload: Bytes::new(),
            sent_at: now,
            retries: 0,
        };
        self.server_next = self.server_next.wrapping_add(1);
        self.phase = match self.phase {
            TcpPhase::ClientHalfClosed => TcpPhase::BothHalfClosed,
            _ => TcpPhase::ServerHalfClosed,
        };
        self.in_flight.push_back(seg.clone());
        seg
    }

    /// Processes an incoming ACK number and returns `Some(segment)` if fast retransmit
    /// (3 duplicate ACKs) should fire immediately.
    fn process_ack(&mut self, ack: u32, peer_window: u16, now: Instant) -> Option<InflightSegment> {
        self.peer_window = usize::from(peer_window);
        if seq_gt(ack, self.server_next) {
            return None;
        }
        if ack == self.last_ack {
            if !self.in_flight.is_empty() {
                self.dup_ack_count = self.dup_ack_count.saturating_add(1);
                if self.dup_ack_count == 3 {
                    if let Some(front) = self.in_flight.front_mut() {
                        front.sent_at = now;
                        return Some(front.clone());
                    }
                }
            }
            return None;
        }
        if seq_lt(ack, self.last_ack) {
            return None;
        }

        self.last_ack = ack;
        self.dup_ack_count = 0;

        loop {
            let action = match self.in_flight.front() {
                None => break,
                Some(front) if seq_le(front.end_seq(), ack) => 1u8,
                Some(front) if seq_gt(ack, front.seq) && !front.payload.is_empty() => 2u8,
                Some(_) => break,
            };
            if action == 1 {
                if let Some(done) = self.in_flight.pop_front() {
                    if done.retries == 0 {
                        self.update_rto(now.duration_since(done.sent_at).as_millis() as u64);
                    }
                    self.in_flight_bytes = self.in_flight_bytes.saturating_sub(done.payload.len());
                    if (done.flags & TCP_FLAG_FIN) != 0 {
                        self.server_fin_acked = true;
                    }
                }
            } else {
                if let Some(front) = self.in_flight.front_mut() {
                    // Partial ACK trimming for sliding window progress.
                    let consumed = ack.wrapping_sub(front.seq) as usize;
                    let trimmed = consumed.min(front.payload.len());
                    front.payload = front.payload.slice(trimmed..);
                    front.seq = front.seq.wrapping_add(trimmed as u32);
                    front.seq_len = front.seq_len.saturating_sub(trimmed as u32);
                    self.in_flight_bytes = self.in_flight_bytes.saturating_sub(trimmed);
                }
                break;
            }
        }
        None
    }

    fn next_retransmit_deadline(&self) -> Option<Instant> {
        let front = self.in_flight.front()?;
        let backoff = 1u64 << u32::from(front.retries.min(MAX_RETRIES));
        let delay_ms = self.rto_ms.saturating_mul(backoff).min(MAX_RTO_MS);
        Some(front.sent_at + Duration::from_millis(delay_ms))
    }

    fn check_retransmit(&mut self, now: Instant) -> Result<Option<InflightSegment>, ()> {
        let Some(deadline) = self.next_retransmit_deadline() else {
            return Ok(None);
        };
        if now < deadline {
            return Ok(None);
        }
        let Some(front) = self.in_flight.front_mut() else {
            return Ok(None);
        };
        if front.retries >= MAX_RETRIES {
            return Err(());
        }
        front.retries += 1;
        front.sent_at = now;
        Ok(Some(front.clone()))
    }

    #[inline]
    fn can_retire(&self) -> bool {
        self.phase == TcpPhase::BothHalfClosed && self.server_fin_acked && self.in_flight.is_empty()
    }
}

struct AppTcpSegment {
    seq: u32,
    ack: u32,
    flags: u8,
    window: u16,
    payload: Bytes,
}

struct TcpFlowHandle {
    flow_id: u64,
    owner_uid: i32,
    throttled: Arc<AtomicBool>,
    effective_mtu: Arc<AtomicU16>,
    last_activity_secs: Arc<AtomicU64>,
    ingress_tx: mpsc::Sender<AppTcpSegment>,
    shutdown_tx: watch::Sender<bool>,
}

struct TcpFlowGuard {
    tuple: FlowTuple,
    flow_id: u64,
    flows: Arc<Mutex<HashMap<FlowTuple, TcpFlowHandle>>>,
    metrics: Arc<VpnMetrics>,
}

impl Drop for TcpFlowGuard {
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
        self.metrics.dec_active_tcp();
    }
}

pub(crate) struct TcpProxy {
    flows: Arc<Mutex<HashMap<FlowTuple, TcpFlowHandle>>>,
    qos: Arc<QosTable>,
    metrics: Arc<VpnMetrics>,
    host: HostBridge,
    epoch: Instant,
    next_flow_id: AtomicU64,
}

impl TcpProxy {
    pub(crate) fn new(qos: Arc<QosTable>, metrics: Arc<VpnMetrics>, host: HostBridge) -> Self {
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

    pub(crate) fn reset_all(&self) {
        let Ok(mut guard) = self.flows.lock() else {
            return;
        };
        for (_, entry) in guard.drain() {
            let _ = entry.shutdown_tx.send(true);
        }
    }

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

    /// Dispatches an app -> internet TCP segment to an existing flow or opens a new flow on SYN.
    /// Returns `true` if handled (or queued), or `false` if the TUN reactor should immediately
    /// emit an RFC 793 RST (e.g., stray non-SYN packet for an unknown flow).
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn handle_from_tun(
        &self,
        tuple: FlowTuple,
        tcp: &TcpHeaderView,
        payload_slice: &[u8],
        owner_uid: i32,
        is_throttled: bool,
        dscp_cs1: bool,
        effective_mtu: u16,
        tun_tx: &mpsc::Sender<Vec<u8>>,
    ) -> bool {
        let now_secs = self.now_secs();
        let existing_tx = {
            let Ok(guard) = self.flows.lock() else {
                return false;
            };
            guard.get(&tuple).and_then(|entry| {
                if entry.owner_uid == owner_uid {
                    entry.last_activity_secs.store(now_secs, Ordering::Relaxed);
                    entry.throttled.store(is_throttled, Ordering::Release);
                    entry.effective_mtu.store(effective_mtu, Ordering::Release);
                    Some(entry.ingress_tx.clone())
                } else {
                    None
                }
            })
        };

        if let Some(tx) = existing_tx {
            let seg = AppTcpSegment {
                seq: tcp.seq,
                ack: tcp.ack,
                flags: tcp.flags,
                window: tcp.window,
                payload: if payload_slice.is_empty() {
                    Bytes::new()
                } else {
                    Bytes::copy_from_slice(payload_slice)
                },
            };
            if tx.try_send(seg).is_err() {
                self.metrics.inc_dropped();
            }
            return true;
        }

        // Only pure SYN (without ACK/RST/FIN) may establish a new TCP flow.
        let is_pure_syn = (tcp.flags & TCP_FLAG_SYN) != 0
            && (tcp.flags & (TCP_FLAG_ACK | TCP_FLAG_RST | TCP_FLAG_FIN)) == 0
            && payload_slice.is_empty();
        if !is_pure_syn {
            return false;
        }

        let flow_id = self.next_flow_id.fetch_add(1, Ordering::Relaxed);
        let throttled = Arc::new(AtomicBool::new(is_throttled));
        let mtu_atomic = Arc::new(AtomicU16::new(effective_mtu));
        let last_activity = Arc::new(AtomicU64::new(now_secs));
        let (ingress_tx, ingress_rx) = mpsc::channel::<AppTcpSegment>(INGRESS_QUEUE_CAPACITY);
        let (shutdown_tx, shutdown_rx) = watch::channel(false);

        {
            let Ok(mut guard) = self.flows.lock() else {
                return false;
            };
            if guard.len() >= MAX_ACTIVE_TCP_FLOWS && !guard.contains_key(&tuple) {
                evict_oldest_tcp_flow(&mut guard);
            }
            if let Some(previous) = guard.insert(
                tuple,
                TcpFlowHandle {
                    flow_id,
                    owner_uid,
                    throttled: Arc::clone(&throttled),
                    effective_mtu: Arc::clone(&mtu_atomic),
                    last_activity_secs: Arc::clone(&last_activity),
                    ingress_tx,
                    shutdown_tx,
                },
            ) {
                let _ = previous.shutdown_tx.send(true);
            }
        }

        self.metrics.inc_active_tcp();
        let guard = TcpFlowGuard {
            tuple,
            flow_id,
            flows: Arc::clone(&self.flows),
            metrics: Arc::clone(&self.metrics),
        };
        let client_mss = usize::from(tcp.mss.unwrap_or(DEFAULT_MSS as u16));
        let client_isn = tcp.seq;
        let qos = Arc::clone(&self.qos);
        let metrics = Arc::clone(&self.metrics);
        let host = self.host;
        let tun_tx = tun_tx.clone();
        let epoch = self.epoch;

        tokio::spawn(async move {
            let _guard = guard;
            run_tcp_flow_actor(
                tuple,
                owner_uid,
                client_isn,
                client_mss,
                dscp_cs1,
                throttled,
                mtu_atomic,
                last_activity,
                epoch,
                ingress_rx,
                shutdown_rx,
                qos,
                metrics,
                host,
                tun_tx,
            )
            .await;
        });

        true
    }
}

fn evict_oldest_tcp_flow(flows: &mut HashMap<FlowTuple, TcpFlowHandle>) {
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

async fn connect_protected_tcp_stream(
    tuple: FlowTuple,
    dscp_cs1: bool,
    host: &HostBridge,
) -> Option<TcpStream> {
    let ipv6 = tuple.dst_ip.version() == 6;
    let domain = if ipv6 { libc::AF_INET6 } else { libc::AF_INET };
    // SAFETY: POSIX non-blocking CLOEXEC TCP socket creation.
    let raw_fd = unsafe {
        libc::socket(
            domain,
            libc::SOCK_STREAM | libc::SOCK_NONBLOCK | libc::SOCK_CLOEXEC,
            0,
        )
    };
    if raw_fd < 0 {
        return None;
    }

    if !host.protect_socket(raw_fd) {
        // SAFETY: raw_fd belongs exclusively to us.
        unsafe { libc::close(raw_fd) };
        return None;
    }

    let one: libc::c_int = 1;
    // SAFETY: valid integer socket option values.
    unsafe {
        libc::setsockopt(
            raw_fd,
            libc::IPPROTO_TCP,
            libc::TCP_NODELAY,
            (&one as *const libc::c_int).cast(),
            std::mem::size_of::<libc::c_int>() as libc::socklen_t,
        );
        libc::setsockopt(
            raw_fd,
            libc::SOL_SOCKET,
            libc::SO_KEEPALIVE,
            (&one as *const libc::c_int).cast(),
            std::mem::size_of::<libc::c_int>() as libc::socklen_t,
        );
        if dscp_cs1 {
            let tos = BACKGROUND_CS1_TOS;
            let (level, opt) = if ipv6 {
                (libc::IPPROTO_IPV6, libc::IPV6_TCLASS)
            } else {
                (libc::IPPROTO_IP, libc::IP_TOS)
            };
            libc::setsockopt(
                raw_fd,
                level,
                opt,
                (&tos as *const libc::c_int).cast(),
                std::mem::size_of::<libc::c_int>() as libc::socklen_t,
            );
        }
    }

    let connect_rc = match tuple.dst_ip {
        IpAddrRaw::V4(octets) => {
            let mut addr: libc::sockaddr_in = unsafe { std::mem::zeroed() };
            addr.sin_family = libc::AF_INET as libc::sa_family_t;
            addr.sin_port = tuple.dst_port.to_be();
            addr.sin_addr = libc::in_addr {
                s_addr: u32::from_ne_bytes(octets),
            };
            // SAFETY: addr is a valid initialized sockaddr_in.
            unsafe {
                libc::connect(
                    raw_fd,
                    (&addr as *const libc::sockaddr_in).cast(),
                    std::mem::size_of::<libc::sockaddr_in>() as libc::socklen_t,
                )
            }
        }
        IpAddrRaw::V6(octets) => {
            let mut addr: libc::sockaddr_in6 = unsafe { std::mem::zeroed() };
            addr.sin6_family = libc::AF_INET6 as libc::sa_family_t;
            addr.sin6_port = tuple.dst_port.to_be();
            addr.sin6_addr = libc::in6_addr { s6_addr: octets };
            // SAFETY: addr is a valid initialized sockaddr_in6.
            unsafe {
                libc::connect(
                    raw_fd,
                    (&addr as *const libc::sockaddr_in6).cast(),
                    std::mem::size_of::<libc::sockaddr_in6>() as libc::socklen_t,
                )
            }
        }
    };

    if connect_rc < 0 {
        let err = io::Error::last_os_error().raw_os_error().unwrap_or(0);
        if err != libc::EINPROGRESS {
            // SAFETY: raw_fd belongs exclusively to us.
            unsafe { libc::close(raw_fd) };
            return None;
        }
    }

    // SAFETY: raw_fd is valid, non-blocking, and ownership transfers to std::net::TcpStream.
    let std_stream = unsafe { std::net::TcpStream::from_raw_fd(raw_fd) };
    let stream = TcpStream::from_std(std_stream).ok()?;

    if tokio::time::timeout(TCP_CONNECT_TIMEOUT, stream.writable())
        .await
        .ok()?
        .is_err()
    {
        return None;
    }
    match stream.take_error() {
        Ok(None) => Some(stream),
        _ => None,
    }
}

#[inline]
fn compute_advertised_window(
    upload_buffered: usize,
    is_throttled: bool,
    owner_uid: i32,
    qos: &QosTable,
) -> u16 {
    let base = UPLOAD_BUFFER_CAPACITY.saturating_sub(upload_buffered).min(65_535);
    if !is_throttled {
        return base as u16;
    }
    let qos_win = qos.suggested_window(owner_uid, base as i32).max(0) as u16;
    qos_win
}

#[allow(clippy::too_many_arguments)]
fn send_tcp_packet(
    tuple: &FlowTuple,
    seq: u32,
    ack: u32,
    flags: u8,
    window: u16,
    syn_mss: Option<u16>,
    payload: &[u8],
    mtu: u16,
    tun_tx: &mpsc::Sender<Vec<u8>>,
    metrics: &VpnMetrics,
) {
    let mut pkt = vec![0u8; MAX_TUN_PACKET_BYTES];
    let len = build_tcp_reply(tuple, seq, ack, flags, window, syn_mss, payload, mtu, &mut pkt);
    if len == 0 {
        metrics.inc_dropped();
        return;
    }
    pkt.truncate(len);
    if tun_tx.try_send(pkt).is_err() {
        metrics.inc_dropped();
    }
}

#[allow(clippy::too_many_arguments)]
async fn run_tcp_flow_actor(
    tuple: FlowTuple,
    owner_uid: i32,
    client_isn: u32,
    client_mss: usize,
    dscp_cs1: bool,
    throttled: Arc<AtomicBool>,
    effective_mtu: Arc<AtomicU16>,
    last_activity_secs: Arc<AtomicU64>,
    epoch: Instant,
    mut ingress_rx: mpsc::Receiver<AppTcpSegment>,
    mut shutdown_rx: watch::Receiver<bool>,
    qos: Arc<QosTable>,
    metrics: Arc<VpnMetrics>,
    host: HostBridge,
    tun_tx: mpsc::Sender<Vec<u8>>,
) {
    let ipv6 = tuple.dst_ip.version() == 6;
    let init_mtu = effective_mtu.load(Ordering::Acquire);
    let mut state = TcpWindowState::new(client_isn, next_isn(), client_mss, init_mtu, ipv6);

    // Phase 1: Protected non-blocking remote TCP connect raced against shutdown or client RST.
    let mut stream = tokio::select! {
        biased;
        _ = shutdown_rx.changed() => return,
        maybe_stream = connect_protected_tcp_stream(tuple, dscp_cs1, &host) => {
            match maybe_stream {
                Some(s) => s,
                None => {
                    send_tcp_packet(
                        &tuple,
                        0,
                        state.client_next,
                        TCP_FLAG_RST | TCP_FLAG_ACK,
                        0,
                        None,
                        &[],
                        effective_mtu.load(Ordering::Acquire),
                        &tun_tx,
                        &metrics,
                    );
                    return;
                }
            }
        }
    };

    // Phase 2: Emit SYN-ACK and enter sliding-window relay loop.
    let now = Instant::now();
    let syn_ack = state.enqueue_syn_ack(now);
    let mut last_advertised_win = compute_advertised_window(
        0,
        throttled.load(Ordering::Acquire),
        owner_uid,
        &qos,
    );
    send_tcp_packet(
        &tuple,
        syn_ack.seq,
        state.client_next,
        syn_ack.flags,
        last_advertised_win,
        syn_ack.syn_mss,
        &[],
        effective_mtu.load(Ordering::Acquire),
        &tun_tx,
        &metrics,
    );

    let mut upload_buf: VecDeque<u8> = VecDeque::with_capacity(4_096);
    let mut read_scratch = vec![0u8; MAX_INFLIGHT_BYTES.min(16 * 1024)];
    let mut client_fin_received = false;
    let mut remote_write_shutdown = false;
    let mut remote_eof = false;
    let mut upload_pace_until: Option<Instant> = None;
    let mut download_pace_until: Option<Instant> = None;
    let mut last_progress = Instant::now();

    loop {
        if state.phase == TcpPhase::Closed {
            break;
        }
        if state.can_retire() && upload_buf.is_empty() && remote_write_shutdown {
            break;
        }

        let now = Instant::now();
        let is_throttled = throttled.load(Ordering::Acquire);
        let mtu = effective_mtu.load(Ordering::Acquire);

        let want_write_remote = (!upload_buf.is_empty()
            && upload_pace_until.map(|t| now >= t).unwrap_or(true))
            || (upload_buf.is_empty() && client_fin_received && !remote_write_shutdown);

        let want_read_remote = matches!(
            state.phase,
            TcpPhase::Established | TcpPhase::ClientHalfClosed
        ) && !remote_eof
            && state.available_send_window() > 0
            && download_pace_until.map(|t| now >= t).unwrap_or(true);

        // Compute nearest timer deadline (retransmit, QoS pacing, or idle expiry).
        let mut next_timer = last_progress + TCP_IDLE_TIMEOUT;
        if let Some(rto_deadline) = state.next_retransmit_deadline() {
            next_timer = next_timer.min(rto_deadline);
        }
        if let Some(up_pace) = upload_pace_until {
            next_timer = next_timer.min(up_pace);
        }
        if let Some(down_pace) = download_pace_until {
            next_timer = next_timer.min(down_pace);
        }

        tokio::select! {
            biased;
            _ = shutdown_rx.changed() => {
                if *shutdown_rx.borrow() {
                    send_tcp_packet(
                        &tuple,
                        state.server_next,
                        state.client_next,
                        TCP_FLAG_RST | TCP_FLAG_ACK,
                        0,
                        None,
                        &[],
                        mtu,
                        &tun_tx,
                        &metrics,
                    );
                    break;
                }
            }
            maybe_seg = ingress_rx.recv() => {
                let Some(seg) = maybe_seg else {
                    break;
                };
                let now = Instant::now();
                last_progress = now;
                last_activity_secs.store(epoch.elapsed().as_secs(), Ordering::Relaxed);

                if (seg.flags & TCP_FLAG_RST) != 0 {
                    if seg.seq == state.client_next || state.phase == TcpPhase::SynReceived {
                        state.phase = TcpPhase::Closed;
                        break;
                    }
                    continue;
                }

                if state.phase == TcpPhase::SynReceived {
                    if (seg.flags & TCP_FLAG_SYN) != 0 && seg.seq == state.client_isn {
                        // Client retransmitted SYN; replay SYN-ACK immediately.
                        let win = compute_advertised_window(upload_buf.len(), is_throttled, owner_uid, &qos);
                        last_advertised_win = win;
                        send_tcp_packet(
                            &tuple,
                            state.server_isn,
                            state.client_next,
                            TCP_FLAG_SYN | TCP_FLAG_ACK,
                            win,
                            Some(state.mss as u16),
                            &[],
                            mtu,
                            &tun_tx,
                            &metrics,
                        );
                        continue;
                    }
                    if (seg.flags & TCP_FLAG_ACK) == 0 || seg.ack != state.server_next {
                        continue;
                    }
                    let _ = state.process_ack(seg.ack, seg.window, now);
                    state.phase = TcpPhase::Established;
                } else {
                    if (seg.flags & TCP_FLAG_SYN) != 0 || (seg.flags & TCP_FLAG_ACK) == 0 {
                        continue;
                    }
                    if let Some(fast_retx) = state.process_ack(seg.ack, seg.window, now) {
                        let win = compute_advertised_window(upload_buf.len(), is_throttled, owner_uid, &qos);
                        last_advertised_win = win;
                        send_tcp_packet(
                            &tuple,
                            fast_retx.seq,
                            state.client_next,
                            fast_retx.flags,
                            win,
                            fast_retx.syn_mss,
                            &fast_retx.payload,
                            mtu,
                            &tun_tx,
                            &metrics,
                        );
                    }
                }

                let mut need_ack = false;
                if !seg.payload.is_empty() {
                    if seg.seq == state.client_next
                        && !client_fin_received
                        && upload_buf.len() + seg.payload.len() <= UPLOAD_BUFFER_CAPACITY
                    {
                        upload_buf.extend(seg.payload.iter().copied());
                        state.client_next = state.client_next.wrapping_add(seg.payload.len() as u32);
                        need_ack = true;
                    } else {
                        // Out-of-order or full receive buffer -> duplicate ACK triggers pacing.
                        need_ack = true;
                    }
                }

                if (seg.flags & TCP_FLAG_FIN) != 0 {
                    if seg.seq.wrapping_add(seg.payload.len() as u32) == state.client_next
                        && !client_fin_received
                    {
                        state.client_next = state.client_next.wrapping_add(1);
                        client_fin_received = true;
                        state.phase = match state.phase {
                            TcpPhase::ServerHalfClosed => TcpPhase::BothHalfClosed,
                            _ => TcpPhase::ClientHalfClosed,
                        };
                        need_ack = true;
                    } else {
                        need_ack = true;
                    }
                }

                if need_ack {
                    let win = compute_advertised_window(upload_buf.len(), is_throttled, owner_uid, &qos);
                    last_advertised_win = win;
                    send_tcp_packet(
                        &tuple,
                        state.server_next,
                        state.client_next,
                        TCP_FLAG_ACK,
                        win,
                        None,
                        &[],
                        mtu,
                        &tun_tx,
                        &metrics,
                    );
                }
            }
            write_ready = stream.writable(), if want_write_remote => {
                if write_ready.is_err() {
                    send_tcp_packet(
                        &tuple,
                        state.server_next,
                        state.client_next,
                        TCP_FLAG_RST | TCP_FLAG_ACK,
                        0,
                        None,
                        &[],
                        mtu,
                        &tun_tx,
                        &metrics,
                    );
                    break;
                }
                if !upload_buf.is_empty() {
                    let (first_slice, _) = upload_buf.as_slices();
                    let max_chunk = first_slice.len().min(16 * 1024);
                    let reserved = if is_throttled {
                        let granted = qos.reserve(owner_uid, Direction::Upload, max_chunk as i32);
                        if granted <= 0 {
                            metrics.inc_denied_reservation();
                            upload_pace_until = Some(Instant::now() + QOS_PACING_INTERVAL);
                            continue;
                        }
                        granted as usize
                    } else {
                        max_chunk
                    };

                    match stream.try_write(&first_slice[..reserved]) {
                        Ok(0) => {
                            if is_throttled {
                                let _ = qos.settle(owner_uid, Direction::Upload, reserved as i32, 0);
                            }
                            send_tcp_packet(
                                &tuple,
                                state.server_next,
                                state.client_next,
                                TCP_FLAG_RST | TCP_FLAG_ACK,
                                0,
                                None,
                                &[],
                                mtu,
                                &tun_tx,
                                &metrics,
                            );
                            break;
                        }
                        Ok(written) => {
                            if is_throttled {
                                let _ = qos.settle(
                                    owner_uid,
                                    Direction::Upload,
                                    reserved as i32,
                                    written as i32,
                                );
                                metrics.add_upload_bytes(written as u64);
                            }
                            upload_buf.drain(..written);
                            upload_pace_until = None;
                            last_progress = Instant::now();
                            last_activity_secs.store(epoch.elapsed().as_secs(), Ordering::Relaxed);

                            let new_win = compute_advertised_window(
                                upload_buf.len(),
                                is_throttled,
                                owner_uid,
                                &qos,
                            );
                            if (last_advertised_win == 0 && new_win > 0)
                                || usize::from(new_win.saturating_sub(last_advertised_win)) >= state.mss
                            {
                                last_advertised_win = new_win;
                                send_tcp_packet(
                                    &tuple,
                                    state.server_next,
                                    state.client_next,
                                    TCP_FLAG_ACK,
                                    new_win,
                                    None,
                                    &[],
                                    mtu,
                                    &tun_tx,
                                    &metrics,
                                );
                            }
                        }
                        Err(err) if err.kind() == io::ErrorKind::WouldBlock => {
                            if is_throttled {
                                let _ = qos.settle(owner_uid, Direction::Upload, reserved as i32, 0);
                            }
                        }
                        Err(_) => {
                            if is_throttled {
                                let _ = qos.settle(owner_uid, Direction::Upload, reserved as i32, 0);
                            }
                            send_tcp_packet(
                                &tuple,
                                state.server_next,
                                state.client_next,
                                TCP_FLAG_RST | TCP_FLAG_ACK,
                                0,
                                None,
                                &[],
                                mtu,
                                &tun_tx,
                                &metrics,
                            );
                            break;
                        }
                    }
                } else if client_fin_received && !remote_write_shutdown {
                    let _ = stream.shutdown().await;
                    remote_write_shutdown = true;
                }
            }
            read_ready = stream.readable(), if want_read_remote => {
                if read_ready.is_err() {
                    send_tcp_packet(
                        &tuple,
                        state.server_next,
                        state.client_next,
                        TCP_FLAG_RST | TCP_FLAG_ACK,
                        0,
                        None,
                        &[],
                        mtu,
                        &tun_tx,
                        &metrics,
                    );
                    break;
                }
                let avail_win = state.available_send_window();
                let max_read = avail_win.min(read_scratch.len()).min(state.mss * 4);
                if max_read == 0 {
                    continue;
                }
                let reserved = if is_throttled {
                    let granted = qos.reserve(owner_uid, Direction::Download, max_read as i32);
                    if granted <= 0 {
                        metrics.inc_denied_reservation();
                        download_pace_until = Some(Instant::now() + QOS_PACING_INTERVAL);
                        continue;
                    }
                    granted as usize
                } else {
                    max_read
                };

                match stream.try_read(&mut read_scratch[..reserved]) {
                    Ok(0) => {
                        if is_throttled {
                            let _ = qos.settle(owner_uid, Direction::Download, reserved as i32, 0);
                        }
                        remote_eof = true;
                        let now = Instant::now();
                        let fin_seg = state.enqueue_fin(now);
                        let win = compute_advertised_window(upload_buf.len(), is_throttled, owner_uid, &qos);
                        last_advertised_win = win;
                        send_tcp_packet(
                            &tuple,
                            fin_seg.seq,
                            state.client_next,
                            fin_seg.flags,
                            win,
                            None,
                            &[],
                            mtu,
                            &tun_tx,
                            &metrics,
                        );
                    }
                    Ok(n) => {
                        if is_throttled {
                            let _ = qos.settle(
                                owner_uid,
                                Direction::Download,
                                reserved as i32,
                                n as i32,
                            );
                            metrics.add_download_bytes(n as u64);
                        }
                        download_pace_until = None;
                        let now = Instant::now();
                        last_progress = now;
                        last_activity_secs.store(epoch.elapsed().as_secs(), Ordering::Relaxed);

                        let win = compute_advertised_window(upload_buf.len(), is_throttled, owner_uid, &qos);
                        last_advertised_win = win;
                        let data = Bytes::copy_from_slice(&read_scratch[..n]);
                        let mut offset = 0usize;
                        while offset < n {
                            let chunk_end = (offset + state.mss).min(n);
                            let is_last = chunk_end == n;
                            let seg = state.enqueue_data(data.slice(offset..chunk_end), is_last, now);
                            send_tcp_packet(
                                &tuple,
                                seg.seq,
                                state.client_next,
                                seg.flags,
                                win,
                                None,
                                &seg.payload,
                                mtu,
                                &tun_tx,
                                &metrics,
                            );
                            offset = chunk_end;
                        }
                    }
                    Err(err) if err.kind() == io::ErrorKind::WouldBlock => {
                        if is_throttled {
                            let _ = qos.settle(owner_uid, Direction::Download, reserved as i32, 0);
                        }
                    }
                    Err(_) => {
                        if is_throttled {
                            let _ = qos.settle(owner_uid, Direction::Download, reserved as i32, 0);
                        }
                        send_tcp_packet(
                            &tuple,
                            state.server_next,
                            state.client_next,
                            TCP_FLAG_RST | TCP_FLAG_ACK,
                            0,
                            None,
                            &[],
                            mtu,
                            &tun_tx,
                            &metrics,
                        );
                        break;
                    }
                }
            }
            _ = tokio::time::sleep_until(tokio::time::Instant::from_std(next_timer)) => {
                let now = Instant::now();
                if now.duration_since(last_progress) >= TCP_IDLE_TIMEOUT {
                    break;
                }
                if let Some(up_pace) = upload_pace_until {
                    if now >= up_pace {
                        upload_pace_until = None;
                        let new_win = compute_advertised_window(
                            upload_buf.len(),
                            is_throttled,
                            owner_uid,
                            &qos,
                        );
                        if last_advertised_win == 0 && new_win > 0 {
                            last_advertised_win = new_win;
                            send_tcp_packet(
                                &tuple,
                                state.server_next,
                                state.client_next,
                                TCP_FLAG_ACK,
                                new_win,
                                None,
                                &[],
                                mtu,
                                &tun_tx,
                                &metrics,
                            );
                        }
                    }
                }
                if let Some(down_pace) = download_pace_until {
                    if now >= down_pace {
                        download_pace_until = None;
                    }
                }
                match state.check_retransmit(now) {
                    Ok(Some(retx)) => {
                        let win = compute_advertised_window(upload_buf.len(), is_throttled, owner_uid, &qos);
                        last_advertised_win = win;
                        send_tcp_packet(
                            &tuple,
                            retx.seq,
                            state.client_next,
                            retx.flags,
                            win,
                            retx.syn_mss,
                            &retx.payload,
                            mtu,
                            &tun_tx,
                            &metrics,
                        );
                    }
                    Ok(None) => {}
                    Err(()) => {
                        send_tcp_packet(
                            &tuple,
                            state.server_next,
                            state.client_next,
                            TCP_FLAG_RST | TCP_FLAG_ACK,
                            0,
                            None,
                            &[],
                            mtu,
                            &tun_tx,
                            &metrics,
                        );
                        break;
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sliding_window_supports_multiple_inflight_segments_and_cumulative_ack() {
        let now = Instant::now();
        let mut st = TcpWindowState::new(1000, 5000, 1400, 1500, false);
        let syn_ack = st.enqueue_syn_ack(now);
        assert_eq!(syn_ack.seq, 5000);
        assert_eq!(st.server_next, 5001);

        // Handshake ACK
        assert!(st.process_ack(5001, 65_535, now).is_none());
        assert!(st.in_flight.is_empty());
        st.phase = TcpPhase::Established;

        // Enqueue 3 segments in flight simultaneously (no stop-and-wait!)
        let s1 = st.enqueue_data(Bytes::from_static(&[1u8; 1000]), false, now);
        let s2 = st.enqueue_data(Bytes::from_static(&[2u8; 1000]), false, now);
        let s3 = st.enqueue_data(Bytes::from_static(&[3u8; 500]), true, now);
        assert_eq!(s1.seq, 5001);
        assert_eq!(s2.seq, 6001);
        assert_eq!(s3.seq, 7001);
        assert_eq!(st.in_flight.len(), 3);
        assert_eq!(st.in_flight_bytes, 2500);

        // Partial ACK inside segment 2 (acks s1 completely + 400 bytes of s2)
        assert!(st.process_ack(6401, 65_535, now).is_none());
        assert_eq!(st.in_flight.len(), 2);
        assert_eq!(st.in_flight_bytes, 1100);

        // Three duplicate ACKs trigger immediate fast retransmit of remaining s2
        assert!(st.process_ack(6401, 65_535, now).is_none());
        assert!(st.process_ack(6401, 65_535, now).is_none());
        let fast = st
            .process_ack(6401, 65_535, now)
            .expect("3rd dup ACK triggers fast retransmit");
        assert_eq!(fast.seq, 6401);
        assert_eq!(fast.payload.len(), 600);

        // Cumulative ACK clears everything
        assert!(st.process_ack(7501, 65_535, now).is_none());
        assert!(st.in_flight.is_empty());
        assert_eq!(st.in_flight_bytes, 0);
    }

    #[test]
    fn half_close_fin_retires_cleanly_after_ack() {
        let now = Instant::now();
        let mut st = TcpWindowState::new(100, 200, 1400, 1500, true);
        let _ = st.enqueue_syn_ack(now);
        let _ = st.process_ack(201, 32_768, now);
        st.phase = TcpPhase::ClientHalfClosed;

        let fin = st.enqueue_fin(now);
        assert_eq!(fin.seq, 201);
        assert_eq!(st.phase, TcpPhase::BothHalfClosed);
        assert!(!st.can_retire());

        let _ = st.process_ack(202, 32_768, now);
        assert!(st.can_retire());
    }
}
