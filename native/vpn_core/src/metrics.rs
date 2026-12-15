use std::sync::atomic::{AtomicU64, Ordering};

pub const METRICS_FIELD_COUNT: usize = 15;

#[repr(align(64))]
struct AlignedCounter(AtomicU64);

impl AlignedCounter {
    const fn new() -> Self {
        Self(AtomicU64::new(0))
    }

    #[inline]
    fn inc(&self) {
        self.0.fetch_add(1, Ordering::Relaxed);
    }

    #[inline]
    fn add(&self, value: u64) {
        self.0.fetch_add(value, Ordering::Relaxed);
    }

    #[inline]
    fn dec_saturating(&self) {
        let mut current = self.0.load(Ordering::Relaxed);
        while current > 0 {
            match self.0.compare_exchange_weak(
                current,
                current - 1,
                Ordering::Relaxed,
                Ordering::Relaxed,
            ) {
                Ok(_) => return,
                Err(actual) => current = actual,
            }
        }
    }

    #[inline]
    fn set(&self, value: u64) {
        self.0.store(value, Ordering::Relaxed);
    }

    #[inline]
    fn load(&self) -> u64 {
        self.0.load(Ordering::Relaxed)
    }

    #[inline]
    fn reset(&self) {
        self.0.store(0, Ordering::Relaxed);
    }
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct VpnMetricsSnapshot {
    pub tun_packets: u64,
    pub tun_bytes: u64,
    pub ipv4_packets: u64,
    pub ipv6_packets: u64,
    pub dropped_packets: u64,
    pub refused_packets: u64,
    pub upload_bytes: u64,
    pub download_bytes: u64,
    pub denied_reservations: u64,
    pub active_tcp_flows: u64,
    pub active_udp_flows: u64,
    pub dns_cache_hits: u64,
    pub dns_blocked_domains: u64,
    pub limited_uid_count: u64,
    pub pmtu_too_big_sent: u64,
}

impl VpnMetricsSnapshot {
    #[inline]
    pub const fn to_array(self) -> [u64; METRICS_FIELD_COUNT] {
        [
            self.tun_packets,
            self.tun_bytes,
            self.ipv4_packets,
            self.ipv6_packets,
            self.dropped_packets,
            self.refused_packets,
            self.upload_bytes,
            self.download_bytes,
            self.denied_reservations,
            self.active_tcp_flows,
            self.active_udp_flows,
            self.dns_cache_hits,
            self.dns_blocked_domains,
            self.limited_uid_count,
            self.pmtu_too_big_sent,
        ]
    }
}

pub struct VpnMetrics {
    tun_packets: AlignedCounter,
    tun_bytes: AlignedCounter,
    ipv4_packets: AlignedCounter,
    ipv6_packets: AlignedCounter,
    dropped_packets: AlignedCounter,
    refused_packets: AlignedCounter,
    upload_bytes: AlignedCounter,
    download_bytes: AlignedCounter,
    denied_reservations: AlignedCounter,
    active_tcp_flows: AlignedCounter,
    active_udp_flows: AlignedCounter,
    dns_cache_hits: AlignedCounter,
    dns_blocked_domains: AlignedCounter,
    limited_uid_count: AlignedCounter,
    pmtu_too_big_sent: AlignedCounter,
}

impl VpnMetrics {
    pub const fn new() -> Self {
        Self {
            tun_packets: AlignedCounter::new(),
            tun_bytes: AlignedCounter::new(),
            ipv4_packets: AlignedCounter::new(),
            ipv6_packets: AlignedCounter::new(),
            dropped_packets: AlignedCounter::new(),
            refused_packets: AlignedCounter::new(),
            upload_bytes: AlignedCounter::new(),
            download_bytes: AlignedCounter::new(),
            denied_reservations: AlignedCounter::new(),
            active_tcp_flows: AlignedCounter::new(),
            active_udp_flows: AlignedCounter::new(),
            dns_cache_hits: AlignedCounter::new(),
            dns_blocked_domains: AlignedCounter::new(),
            limited_uid_count: AlignedCounter::new(),
            pmtu_too_big_sent: AlignedCounter::new(),
        }
    }

    pub fn reset(&self) {
        self.tun_packets.reset();
        self.tun_bytes.reset();
        self.ipv4_packets.reset();
        self.ipv6_packets.reset();
        self.dropped_packets.reset();
        self.refused_packets.reset();
        self.upload_bytes.reset();
        self.download_bytes.reset();
        self.denied_reservations.reset();
        self.active_tcp_flows.reset();
        self.active_udp_flows.reset();
        self.dns_cache_hits.reset();
        self.dns_blocked_domains.reset();
        self.limited_uid_count.reset();
        self.pmtu_too_big_sent.reset();
    }

    #[inline]
    pub fn record_tun_rx(&self, bytes: u64, ip_version: u8) {
        self.tun_packets.inc();
        self.tun_bytes.add(bytes);
        match ip_version {
            4 => self.ipv4_packets.inc(),
            6 => self.ipv6_packets.inc(),
            _ => {}
        }
    }

    #[inline]
    pub fn inc_dropped(&self) {
        self.dropped_packets.inc();
    }

    #[inline]
    pub fn inc_refused(&self) {
        self.refused_packets.inc();
    }

    #[inline]
    pub fn add_upload_bytes(&self, bytes: u64) {
        self.upload_bytes.add(bytes);
    }

    #[inline]
    pub fn add_download_bytes(&self, bytes: u64) {
        self.download_bytes.add(bytes);
    }

    #[inline]
    pub fn inc_denied_reservation(&self) {
        self.denied_reservations.inc();
    }

    #[inline]
    pub fn inc_active_tcp(&self) {
        self.active_tcp_flows.inc();
    }

    #[inline]
    pub fn dec_active_tcp(&self) {
        self.active_tcp_flows.dec_saturating();
    }

    #[inline]
    pub fn inc_active_udp(&self) {
        self.active_udp_flows.inc();
    }

    #[inline]
    pub fn dec_active_udp(&self) {
        self.active_udp_flows.dec_saturating();
    }

    #[inline]
    pub fn inc_dns_cache_hit(&self) {
        self.dns_cache_hits.inc();
    }

    #[inline]
    pub fn inc_dns_blocked(&self) {
        self.dns_blocked_domains.inc();
    }

    #[inline]
    pub fn set_limited_uid_count(&self, count: u64) {
        self.limited_uid_count.set(count);
    }

    #[inline]
    pub fn inc_pmtu_too_big(&self) {
        self.pmtu_too_big_sent.inc();
    }

    pub fn snapshot(&self) -> VpnMetricsSnapshot {
        VpnMetricsSnapshot {
            tun_packets: self.tun_packets.load(),
            tun_bytes: self.tun_bytes.load(),
            ipv4_packets: self.ipv4_packets.load(),
            ipv6_packets: self.ipv6_packets.load(),
            dropped_packets: self.dropped_packets.load(),
            refused_packets: self.refused_packets.load(),
            upload_bytes: self.upload_bytes.load(),
            download_bytes: self.download_bytes.load(),
            denied_reservations: self.denied_reservations.load(),
            active_tcp_flows: self.active_tcp_flows.load(),
            active_udp_flows: self.active_udp_flows.load(),
            dns_cache_hits: self.dns_cache_hits.load(),
            dns_blocked_domains: self.dns_blocked_domains.load(),
            limited_uid_count: self.limited_uid_count.load(),
            pmtu_too_big_sent: self.pmtu_too_big_sent.load(),
        }
    }
}

impl Default for VpnMetrics {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn counters_increment_and_reset_cleanly() {
        let metrics = VpnMetrics::new();
        metrics.record_tun_rx(128, 4);
        metrics.record_tun_rx(256, 6);
        metrics.inc_dropped();
        metrics.inc_refused();
        metrics.add_upload_bytes(1024);
        metrics.add_download_bytes(2048);
        metrics.inc_denied_reservation();
        metrics.inc_active_tcp();
        metrics.inc_active_udp();
        metrics.inc_dns_cache_hit();
        metrics.inc_dns_blocked();
        metrics.set_limited_uid_count(3);
        metrics.inc_pmtu_too_big();

        let snap = metrics.snapshot();
        assert_eq!(snap.tun_packets, 2);
        assert_eq!(snap.tun_bytes, 384);
        assert_eq!(snap.ipv4_packets, 1);
        assert_eq!(snap.ipv6_packets, 1);
        assert_eq!(snap.dropped_packets, 1);
        assert_eq!(snap.refused_packets, 1);
        assert_eq!(snap.upload_bytes, 1024);
        assert_eq!(snap.download_bytes, 2048);
        assert_eq!(snap.denied_reservations, 1);
        assert_eq!(snap.active_tcp_flows, 1);
        assert_eq!(snap.active_udp_flows, 1);
        assert_eq!(snap.dns_cache_hits, 1);
        assert_eq!(snap.dns_blocked_domains, 1);
        assert_eq!(snap.limited_uid_count, 3);
        assert_eq!(snap.pmtu_too_big_sent, 1);
        assert_eq!(snap.to_array().len(), METRICS_FIELD_COUNT);

        metrics.reset();
        assert_eq!(metrics.snapshot(), VpnMetricsSnapshot::default());
    }

    #[test]
    fn flow_gauges_saturate_at_zero() {
        let metrics = VpnMetrics::new();
        metrics.dec_active_tcp();
        metrics.dec_active_udp();
        assert_eq!(metrics.snapshot().active_tcp_flows, 0);
        assert_eq!(metrics.snapshot().active_udp_flows, 0);

        metrics.inc_active_tcp();
        metrics.dec_active_tcp();
        metrics.dec_active_tcp();
        assert_eq!(metrics.snapshot().active_tcp_flows, 0);
    }
}
