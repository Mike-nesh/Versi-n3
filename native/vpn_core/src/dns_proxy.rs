use crate::config::DnsFilterConfig;
use crate::metrics::VpnMetrics;
use crate::owner_cache::HostBridge;
use crate::packet::{
    build_udp_reply, read_u16, read_u32, write_u16, write_u32, FlowTuple, IpAddrRaw,
    MAX_TUN_PACKET_BYTES,
};
use std::collections::HashMap;
use std::hash::{Hash, Hasher};
use std::net::SocketAddr;
use std::os::fd::FromRawFd;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::net::UdpSocket;
use tokio::sync::{mpsc, Semaphore};

pub(crate) const DNS_PORT: u16 = 53;
const DNS_HEADER_BYTES: usize = 12;
const MAX_DNS_CACHEABLE_BYTES: usize = 1_232;
const MAX_DNS_PASSTHROUGH_BYTES: usize = 1_452;
const MAX_DNS_ANSWERS: usize = 16;
const TYPE_A: u16 = 1;
const TYPE_AAAA: u16 = 28;
const CLASS_IN: u16 = 1;
const TYPE_OPT: u16 = 41;

const MAX_CACHE_ENTRIES: usize = 512;
const MAX_CACHE_TTL_SECS: u64 = 300;
const MAX_INFLIGHT_DNS_QUERIES: usize = 64;
const DNS_UPSTREAM_TIMEOUT: Duration = Duration::from_millis(2_500);
const BACKGROUND_CS1_TOS: libc::c_int = 0x20;

/// Zero-allocation parsed view of a single-question RFC 1035 DNS query.
#[derive(Clone, Copy)]
pub(crate) struct DnsQueryView {
    pub transaction_id: u16,
    pub qtype: u16,
    pub recursion_desired: bool,
    pub question_end: usize,
    pub cache_eligible: bool,
    name_buf: [u8; 256],
    name_len: usize,
}

impl DnsQueryView {
    #[inline]
    pub(crate) fn hostname(&self) -> &[u8] {
        &self.name_buf[..self.name_len]
    }

    #[inline]
    pub(crate) fn question_wire_len(&self) -> usize {
        self.question_end.saturating_sub(DNS_HEADER_BYTES)
    }
}

pub(crate) fn parse_dns_query(payload: &[u8]) -> Option<DnsQueryView> {
    if !(DNS_HEADER_BYTES + 5..=MAX_DNS_PASSTHROUGH_BYTES).contains(&payload.len()) {
        return None;
    }
    let flags = read_u16(payload, 2);
    // Must be standard query (QR=0, OPCODE=0), non-truncated (TC=0), reserved bits zero.
    if (flags & 0xf800) != 0 || (flags & 0x0200) != 0 || (flags & 0x0070) != 0 {
        return None;
    }
    if read_u16(payload, 4) != 1 || read_u16(payload, 6) != 0 || read_u16(payload, 8) != 0 {
        return None;
    }
    let arcount = read_u16(payload, 10);
    if arcount > 1 {
        return None;
    }

    let mut name_buf = [0u8; 256];
    let mut name_len = 0usize;
    let mut cursor = DNS_HEADER_BYTES;
    let limit = payload.len();
    let mut saw_root = false;

    while cursor < limit {
        let label_len = usize::from(payload[cursor]);
        cursor += 1;
        if label_len == 0 {
            saw_root = true;
            break;
        }
        if label_len > 63 || (label_len & 0xc0) != 0 || cursor + label_len > limit {
            return None;
        }
        if name_len > 0 {
            if name_len >= 253 {
                return None;
            }
            name_buf[name_len] = b'.';
            name_len += 1;
        }
        if name_len + label_len > 253 {
            return None;
        }
        for &byte in &payload[cursor..cursor + label_len] {
            if !(byte.is_ascii_alphanumeric() || byte == b'-' || byte == b'_') {
                return None;
            }
            name_buf[name_len] = byte.to_ascii_lowercase();
            name_len += 1;
        }
        cursor += label_len;
    }

    if !saw_root || name_len == 0 || cursor + 4 > limit {
        return None;
    }
    let qtype = read_u16(payload, cursor);
    let qclass = read_u16(payload, cursor + 2);
    if qclass != CLASS_IN || qtype == 0 {
        return None;
    }
    let question_end = cursor + 4;
    let simple = arcount == 0 && question_end == limit;
    if !simple {
        if arcount != 1 || question_end + 11 > limit {
            return None;
        }
        if payload[question_end] != 0 || read_u16(payload, question_end + 1) != TYPE_OPT {
            return None;
        }
        let opt_rdlen = usize::from(read_u16(payload, question_end + 9));
        if question_end + 11 + opt_rdlen != limit {
            return None;
        }
    }

    let cache_eligible = simple
        && limit <= MAX_DNS_CACHEABLE_BYTES
        && (qtype == TYPE_A || qtype == TYPE_AAAA);

    Some(DnsQueryView {
        transaction_id: read_u16(payload, 0),
        qtype,
        recursion_desired: (flags & 0x0100) != 0,
        question_end,
        cache_eligible,
        name_buf,
        name_len,
    })
}

pub(crate) fn build_dns_nxdomain(
    query_payload: &[u8],
    view: &DnsQueryView,
    out: &mut [u8],
) -> usize {
    let reply_len = view.question_end;
    if reply_len < DNS_HEADER_BYTES + 5 || reply_len > out.len() || reply_len > query_payload.len()
    {
        return 0;
    }
    write_u16(out, 0, view.transaction_id);
    let flags = 0x8003u16 | if view.recursion_desired { 0x0100 } else { 0 };
    write_u16(out, 2, flags);
    write_u16(out, 4, 1);
    write_u16(out, 6, 0);
    write_u16(out, 8, 0);
    write_u16(out, 10, 0);
    out[DNS_HEADER_BYTES..reply_len].copy_from_slice(&query_payload[DNS_HEADER_BYTES..reply_len]);
    reply_len
}

pub(crate) fn matches_dns_reply(
    query_wire_question: &[u8],
    transaction_id: u16,
    recursion_desired: bool,
    cache_eligible: bool,
    reply: &[u8],
) -> bool {
    let max_bytes = if cache_eligible {
        MAX_DNS_CACHEABLE_BYTES
    } else {
        MAX_DNS_PASSTHROUGH_BYTES
    };
    let min_bytes = DNS_HEADER_BYTES + query_wire_question.len();
    if !(min_bytes..=max_bytes).contains(&reply.len()) {
        return false;
    }
    if read_u16(reply, 0) != transaction_id {
        return false;
    }
    let flags = read_u16(reply, 2);
    if (flags & 0x8000) == 0 || (flags & 0x7800) != 0 || (flags & 0x0040) != 0 {
        return false;
    }
    if ((flags & 0x0100) != 0) != recursion_desired {
        return false;
    }
    if read_u16(reply, 4) != 1 {
        return false;
    }
    &reply[DNS_HEADER_BYTES..min_bytes] == query_wire_question
}

struct PositiveAnswerMeta {
    ttl_offsets: [u16; MAX_DNS_ANSWERS],
    original_ttls: [u32; MAX_DNS_ANSWERS],
    answer_count: usize,
    min_ttl_secs: u64,
}

fn extract_positive_answer(
    query_wire_question: &[u8],
    qtype: u16,
    transaction_id: u16,
    recursion_desired: bool,
    reply: &[u8],
) -> Option<PositiveAnswerMeta> {
    if !matches_dns_reply(
        query_wire_question,
        transaction_id,
        recursion_desired,
        true,
        reply,
    ) {
        return None;
    }
    let flags = read_u16(reply, 2);
    // Non-truncated, NOERROR (rcode==0), no authority/additional records.
    if (flags & 0x0200) != 0
        || (flags & 0x000f) != 0
        || (flags & 0x0030) != 0
        || read_u16(reply, 8) != 0
        || read_u16(reply, 10) != 0
    {
        return None;
    }
    let answers = usize::from(read_u16(reply, 6));
    if !(1..=MAX_DNS_ANSWERS).contains(&answers) {
        return None;
    }

    let mut cursor = DNS_HEADER_BYTES + query_wire_question.len();
    let end = reply.len();
    let mut ttl_offsets = [0u16; MAX_DNS_ANSWERS];
    let mut original_ttls = [0u32; MAX_DNS_ANSWERS];
    let mut min_ttl = u64::MAX;
    let qname_len = query_wire_question.len().checked_sub(4)?;

    for idx in 0..answers {
        if cursor >= end {
            return None;
        }
        if cursor + 2 <= end && reply[cursor] == 0xc0 && reply[cursor + 1] == 0x0c {
            cursor += 2;
        } else {
            let raw_end = cursor + qname_len;
            if raw_end + 10 > end || &reply[cursor..raw_end] != &query_wire_question[..qname_len] {
                return None;
            }
            cursor = raw_end;
        }
        if cursor + 10 > end {
            return None;
        }
        if read_u16(reply, cursor) != qtype || read_u16(reply, cursor + 2) != CLASS_IN {
            return None;
        }
        let ttl = read_u32(reply, cursor + 4);
        let rdlen = usize::from(read_u16(reply, cursor + 8));
        let expected_rdlen = if qtype == TYPE_A { 4 } else { 16 };
        if rdlen != expected_rdlen || cursor + 10 + rdlen > end || ttl == 0 || ttl > i32::MAX as u32
        {
            return None;
        }
        ttl_offsets[idx] = (cursor + 4) as u16;
        original_ttls[idx] = ttl;
        min_ttl = min_ttl.min(u64::from(ttl));
        cursor += 10 + rdlen;
    }
    if cursor != end {
        return None;
    }

    Some(PositiveAnswerMeta {
        ttl_offsets,
        original_ttls,
        answer_count: answers,
        min_ttl_secs: min_ttl,
    })
}

/// Fixed-size inline key so DNS cache lookups perform zero heap allocations.
#[derive(Clone, Copy)]
struct QuestionWireKey {
    len: u16,
    bytes: [u8; 260],
}

impl QuestionWireKey {
    fn from_slice(slice: &[u8]) -> Option<Self> {
        if slice.is_empty() || slice.len() > 260 {
            return None;
        }
        let mut bytes = [0u8; 260];
        bytes[..slice.len()].copy_from_slice(slice);
        Some(Self {
            len: slice.len() as u16,
            bytes,
        })
    }

    #[inline]
    fn as_slice(&self) -> &[u8] {
        &self.bytes[..usize::from(self.len)]
    }
}

impl PartialEq for QuestionWireKey {
    fn eq(&self, other: &Self) -> bool {
        self.as_slice() == other.as_slice()
    }
}

impl Eq for QuestionWireKey {}

impl Hash for QuestionWireKey {
    fn hash<H: Hasher>(&self, state: &mut H) {
        self.as_slice().hash(state);
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Hash)]
struct CacheKey {
    resolver_ip: IpAddrRaw,
    resolver_port: u16,
    owner_uid: i32,
    question: QuestionWireKey,
}

struct CachedDnsReply {
    data: Vec<u8>,
    ttl_offsets: [u16; MAX_DNS_ANSWERS],
    original_ttls: [u32; MAX_DNS_ANSWERS],
    answer_count: usize,
    stored_at: Instant,
    max_age_secs: u64,
    last_access: u64,
}

pub(crate) struct DnsCache {
    entries: HashMap<CacheKey, CachedDnsReply>,
    clock_tick: u64,
}

impl DnsCache {
    pub(crate) fn new() -> Self {
        Self {
            entries: HashMap::with_capacity(64),
            clock_tick: 0,
        }
    }

    pub(crate) fn clear(&mut self) {
        self.entries.clear();
    }

    pub(crate) fn lookup(
        &mut self,
        resolver_ip: IpAddrRaw,
        resolver_port: u16,
        owner_uid: i32,
        query_wire_question: &[u8],
        transaction_id: u16,
        output: &mut [u8],
    ) -> usize {
        let Some(question) = QuestionWireKey::from_slice(query_wire_question) else {
            return 0;
        };
        let key = CacheKey {
            resolver_ip,
            resolver_port,
            owner_uid,
            question,
        };
        let now = Instant::now();
        self.clock_tick = self.clock_tick.wrapping_add(1);
        let tick = self.clock_tick;

        let mut reply_size = 0usize;
        let mut should_remove = false;
        if let Some(item) = self.entries.get_mut(&key) {
            let age_secs = now.duration_since(item.stored_at).as_secs();
            if age_secs >= item.max_age_secs || item.data.len() > output.len() {
                should_remove = true;
            } else {
                let mut ttl_valid = true;
                for i in 0..item.answer_count {
                    if age_secs >= u64::from(item.original_ttls[i]) {
                        ttl_valid = false;
                        break;
                    }
                }
                if !ttl_valid {
                    should_remove = true;
                } else {
                    item.last_access = tick;
                    let size = item.data.len();
                    output[..size].copy_from_slice(&item.data);
                    write_u16(output, 0, transaction_id);
                    for i in 0..item.answer_count {
                        let remaining = (u64::from(item.original_ttls[i]) - age_secs) as u32;
                        write_u32(output, usize::from(item.ttl_offsets[i]), remaining);
                    }
                    reply_size = size;
                }
            }
        }

        if should_remove {
            self.entries.remove(&key);
            return 0;
        }
        reply_size
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn insert(
        &mut self,
        resolver_ip: IpAddrRaw,
        resolver_port: u16,
        owner_uid: i32,
        query_wire_question: &[u8],
        qtype: u16,
        transaction_id: u16,
        recursion_desired: bool,
        reply: &[u8],
    ) -> bool {
        let Some(question) = QuestionWireKey::from_slice(query_wire_question) else {
            return false;
        };
        let Some(meta) = extract_positive_answer(
            query_wire_question,
            qtype,
            transaction_id,
            recursion_desired,
            reply,
        ) else {
            return false;
        };

        let now = Instant::now();
        if self.entries.len() >= MAX_CACHE_ENTRIES {
            self.entries
                .retain(|_, item| now.duration_since(item.stored_at).as_secs() < item.max_age_secs);
            if self.entries.len() >= MAX_CACHE_ENTRIES {
                if let Some(lru_key) = self
                    .entries
                    .iter()
                    .min_by_key(|(_, item)| item.last_access)
                    .map(|(k, _)| *k)
                {
                    self.entries.remove(&lru_key);
                }
            }
        }

        self.clock_tick = self.clock_tick.wrapping_add(1);
        let key = CacheKey {
            resolver_ip,
            resolver_port,
            owner_uid,
            question,
        };
        self.entries.insert(
            key,
            CachedDnsReply {
                data: reply.to_vec(),
                ttl_offsets: meta.ttl_offsets,
                original_ttls: meta.original_ttls,
                answer_count: meta.answer_count,
                stored_at: now,
                max_age_secs: meta.min_ttl_secs.clamp(1, MAX_CACHE_TTL_SECS),
                last_access: self.clock_tick,
            },
        );
        true
    }
}

pub(crate) struct DnsProxy {
    cache: Arc<Mutex<DnsCache>>,
    inflight: Arc<Semaphore>,
    metrics: Arc<VpnMetrics>,
    host: HostBridge,
}

impl DnsProxy {
    pub(crate) fn new(metrics: Arc<VpnMetrics>, host: HostBridge) -> Self {
        Self {
            cache: Arc::new(Mutex::new(DnsCache::new())),
            inflight: Arc::new(Semaphore::new(MAX_INFLIGHT_DNS_QUERIES)),
            metrics,
            host,
        }
    }

    pub(crate) fn clear_cache(&self) {
        if let Ok(mut cache) = self.cache.lock() {
            cache.clear();
        }
    }

    /// Handles an intercepted UDP/53 query. Returns `Some(reply_len)` if a synchronous
    /// reply (NXDOMAIN or cache hit) was written into `tx_buf`, or `None` if forwarded
    /// asynchronously (or dropped on malformed/overload).
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn handle_query(
        &self,
        tuple: FlowTuple,
        owner_uid: i32,
        udp_payload: &[u8],
        dns_filter: &DnsFilterConfig,
        effective_mtu: u16,
        dscp_cs1: bool,
        tx_buf: &mut [u8],
        tun_tx: &mpsc::Sender<Vec<u8>>,
    ) -> Option<usize> {
        let Some(view) = parse_dns_query(udp_payload) else {
            self.metrics.inc_dropped();
            return None;
        };

        // 1. Local suffix blocklist -> instant zero-alloc NXDOMAIN.
        if dns_filter.denies_ascii(view.hostname()) {
            let mut dns_reply = [0u8; MAX_DNS_CACHEABLE_BYTES];
            let dns_len = build_dns_nxdomain(udp_payload, &view, &mut dns_reply);
            if dns_len > 0 {
                let ip_len = build_udp_reply(&tuple, &dns_reply[..dns_len], effective_mtu, tx_buf);
                if ip_len > 0 {
                    self.metrics.inc_dns_blocked();
                    return Some(ip_len);
                }
            }
            self.metrics.inc_dropped();
            return None;
        }

        let question_wire = &udp_payload[DNS_HEADER_BYTES..view.question_end];

        // 2. Positive LRU response cache lookup (zero heap alloc on hit).
        if view.cache_eligible {
            let mut cached_dns = [0u8; MAX_DNS_CACHEABLE_BYTES];
            let cached_len = self
                .cache
                .lock()
                .map(|mut cache| {
                    cache.lookup(
                        tuple.dst_ip,
                        tuple.dst_port,
                        owner_uid,
                        question_wire,
                        view.transaction_id,
                        &mut cached_dns,
                    )
                })
                .unwrap_or(0);
            if cached_len > 0 {
                let ip_len =
                    build_udp_reply(&tuple, &cached_dns[..cached_len], effective_mtu, tx_buf);
                if ip_len > 0 {
                    self.metrics.inc_dns_cache_hit();
                    return Some(ip_len);
                }
            }
        }

        // 3. Bounded async upstream UDP forwarding over a protected socket.
        let Ok(permit) = Arc::clone(&self.inflight).try_acquire_owned() else {
            self.metrics.inc_dropped();
            return None;
        };

        let query_bytes = udp_payload.to_vec();
        let question_len = view.question_wire_len();
        let cache = Arc::clone(&self.cache);
        let metrics = Arc::clone(&self.metrics);
        let host = self.host;
        let tun_tx = tun_tx.clone();

        tokio::spawn(async move {
            let _permit = permit;
            forward_dns_upstream(
                tuple,
                owner_uid,
                query_bytes,
                question_len,
                view.qtype,
                view.transaction_id,
                view.recursion_desired,
                view.cache_eligible,
                effective_mtu,
                dscp_cs1,
                host,
                cache,
                metrics,
                tun_tx,
            )
            .await;
        });

        None
    }
}

fn create_protected_udp_socket(
    ipv6: bool,
    dscp_cs1: bool,
    host: &HostBridge,
) -> Option<UdpSocket> {
    let domain = if ipv6 { libc::AF_INET6 } else { libc::AF_INET };
    // SAFETY: standard POSIX socket creation with SOCK_NONBLOCK | SOCK_CLOEXEC.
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
        // SAFETY: raw_fd is owned by us and failed protection.
        unsafe { libc::close(raw_fd) };
        return None;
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
    UdpSocket::from_std(std_sock).ok()
}

#[allow(clippy::too_many_arguments)]
async fn forward_dns_upstream(
    tuple: FlowTuple,
    owner_uid: i32,
    query_bytes: Vec<u8>,
    question_len: usize,
    qtype: u16,
    transaction_id: u16,
    recursion_desired: bool,
    cache_eligible: bool,
    effective_mtu: u16,
    dscp_cs1: bool,
    host: HostBridge,
    cache: Arc<Mutex<DnsCache>>,
    metrics: Arc<VpnMetrics>,
    tun_tx: mpsc::Sender<Vec<u8>>,
) {
    let Some(sock) = create_protected_udp_socket(tuple.dst_ip.version() == 6, dscp_cs1, &host)
    else {
        metrics.inc_dropped();
        return;
    };

    let remote = SocketAddr::new(tuple.dst_ip.to_std(), tuple.dst_port);
    if sock.connect(remote).await.is_err() {
        metrics.inc_dropped();
        return;
    }
    if sock.send(&query_bytes).await.is_err() {
        metrics.inc_dropped();
        return;
    }

    let mut reply_buf = [0u8; MAX_DNS_PASSTHROUGH_BYTES];
    let recv_len = match tokio::time::timeout(DNS_UPSTREAM_TIMEOUT, sock.recv(&mut reply_buf)).await
    {
        Ok(Ok(n)) if n >= DNS_HEADER_BYTES => n,
        _ => {
            metrics.inc_dropped();
            return;
        }
    };

    let question_end = DNS_HEADER_BYTES + question_len;
    if question_end > query_bytes.len() {
        metrics.inc_dropped();
        return;
    }
    let question_wire = &query_bytes[DNS_HEADER_BYTES..question_end];
    let reply = &reply_buf[..recv_len];

    if !matches_dns_reply(
        question_wire,
        transaction_id,
        recursion_desired,
        cache_eligible,
        reply,
    ) {
        metrics.inc_dropped();
        return;
    }

    if cache_eligible {
        if let Ok(mut guard) = cache.lock() {
            let _ = guard.insert(
                tuple.dst_ip,
                tuple.dst_port,
                owner_uid,
                question_wire,
                qtype,
                transaction_id,
                recursion_desired,
                reply,
            );
        }
    }

    let mut ip_packet = vec![0u8; MAX_TUN_PACKET_BYTES];
    let ip_len = build_udp_reply(&tuple, reply, effective_mtu, &mut ip_packet);
    if ip_len == 0 {
        metrics.inc_dropped();
        return;
    }
    ip_packet.truncate(ip_len);
    if tun_tx.try_send(ip_packet).is_err() {
        metrics.inc_dropped();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_a_query(tx_id: u16) -> Vec<u8> {
        let mut q = vec![
            (tx_id >> 8) as u8,
            tx_id as u8,
            0x01,
            0x00, // RD=1
            0x00,
            0x01, // QDCOUNT=1
            0x00,
            0x00,
            0x00,
            0x00,
            0x00,
            0x00,
        ];
        // "ads.example.com"
        q.extend_from_slice(&[3, b'a', b'd', b's', 7, b'e', b'x', b'a', b'm', b'p', b'l', b'e', 3, b'c', b'o', b'm', 0]);
        q.extend_from_slice(&[0x00, 0x01, 0x00, 0x01]); // TYPE A, CLASS IN
        q
    }

    #[test]
    fn parses_query_and_synthesizes_nxdomain() {
        let query = sample_a_query(0x1234);
        let view = parse_dns_query(&query).expect("valid A query");
        assert_eq!(view.transaction_id, 0x1234);
        assert_eq!(view.hostname(), b"ads.example.com");
        assert!(view.cache_eligible);

        let mut out = [0u8; 512];
        let len = build_dns_nxdomain(&query, &view, &mut out);
        assert_eq!(len, query.len());
        assert_eq!(read_u16(&out, 0), 0x1234);
        assert_eq!(read_u16(&out, 2) & 0x800f, 0x8003); // QR=1, NXDOMAIN
    }

    #[test]
    fn caches_positive_a_answer_and_rewrites_tx_id() {
        let query = sample_a_query(0xAAAA);
        let view = parse_dns_query(&query).expect("valid query");
        let q_wire = &query[DNS_HEADER_BYTES..view.question_end];

        let mut reply = query.clone();
        reply[2] = 0x81;
        reply[3] = 0x80; // QR=1, RD=1, RA=1, NOERROR
        reply[7] = 1; // ANCOUNT=1
        // Compressed name pointer 0xC00C, TYPE A, CLASS IN, TTL 120, RDLEN 4, 93.184.216.34
        reply.extend_from_slice(&[
            0xc0, 0x0c, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x78, 0x00, 0x04, 93, 184, 216,
            34,
        ]);

        let mut cache = DnsCache::new();
        let resolver = IpAddrRaw::V4([1, 1, 1, 1]);
        assert!(cache.insert(
            resolver,
            53,
            10_200,
            q_wire,
            TYPE_A,
            0xAAAA,
            true,
            &reply,
        ));

        let mut hit = [0u8; 512];
        let hit_len = cache.lookup(resolver, 53, 10_200, q_wire, 0xBEEF, &mut hit);
        assert_eq!(hit_len, reply.len());
        assert_eq!(read_u16(&hit, 0), 0xBEEF);
    }
}
