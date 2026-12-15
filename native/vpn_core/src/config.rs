use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, RwLock};

pub const FIRST_APP_UID: i32 = 10_000;
pub const MIN_THROTTLE_RATE_BPS: u32 = 1_024;
pub const MAX_THROTTLE_RATE_BPS: u32 = 16 * 1024 * 1024;
pub const MIN_TUN_MTU: u16 = 1_280;
pub const MAX_TUN_MTU: u16 = 1_500;
pub const MAX_DNS_BLOCKED_DOMAINS: usize = 256;
pub const DEFAULT_REFUSALS_PER_SECOND: u32 = 1_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum EngineMode {
    BlockOnly = 0,
    Hybrid = 1,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum AppPolicy {
    Bypass,
    Allow,
    Throttle { bytes_per_second: u32 },
    Block,
}

impl AppPolicy {
    pub fn from_raw(code: u8, rate_bps: u32) -> Option<Self> {
        match code {
            0 => Some(Self::Bypass),
            1 => Some(Self::Allow),
            2 => {
                if (MIN_THROTTLE_RATE_BPS..=MAX_THROTTLE_RATE_BPS).contains(&rate_bps) {
                    Some(Self::Throttle {
                        bytes_per_second: rate_bps,
                    })
                } else {
                    None
                }
            }
            3 => Some(Self::Block),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TunnelEndpoints {
    pub ipv4: [u8; 4],
    pub ipv6: [u8; 16],
    pub configured_mtu: u16,
}

impl TunnelEndpoints {
    pub fn new(ipv4: [u8; 4], ipv6: [u8; 16], configured_mtu: u16) -> Option<Self> {
        if ipv4 == [0; 4] || ipv6 == [0; 16] {
            return None;
        }
        if !(MIN_TUN_MTU..=MAX_TUN_MTU).contains(&configured_mtu) {
            return None;
        }
        Some(Self {
            ipv4,
            ipv6,
            configured_mtu,
        })
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct UnderlayState {
    pub generation: u64,
    pub network_handle: Option<u64>,
    pub effective_mtu: u16,
    pub validated: bool,
    pub dscp_opt_in: bool,
}

impl UnderlayState {
    pub fn initial(configured_mtu: u16) -> Self {
        Self {
            generation: 0,
            network_handle: None,
            effective_mtu: configured_mtu.clamp(MIN_TUN_MTU, MAX_TUN_MTU),
            validated: false,
            dscp_opt_in: false,
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct DnsFilterConfig {
    pub enabled: bool,
    blocked_suffixes: Vec<String>,
}

impl DnsFilterConfig {
    pub fn new<I, S>(enabled: bool, raw_domains: I) -> Self
    where
        I: IntoIterator<Item = S>,
        S: AsRef<str>,
    {
        let mut blocked_suffixes = Vec::new();
        for raw in raw_domains {
            if blocked_suffixes.len() >= MAX_DNS_BLOCKED_DOMAINS {
                break;
            }
            if let Some(normalized) = normalize_domain(raw.as_ref()) {
                if !blocked_suffixes.contains(&normalized) {
                    blocked_suffixes.push(normalized);
                }
            }
        }
        blocked_suffixes.sort_unstable();
        Self {
            enabled,
            blocked_suffixes,
        }
    }

    pub fn blocked_count(&self) -> usize {
        self.blocked_suffixes.len()
    }

    /// Zero-allocation case-insensitive suffix check against an ASCII hostname buffer.
    pub fn denies_ascii(&self, hostname: &[u8]) -> bool {
        if !self.enabled || self.blocked_suffixes.is_empty() || hostname.is_empty() {
            return false;
        }
        let mut trimmed = hostname;
        while let Some(&b'.') = trimmed.last() {
            trimmed = &trimmed[..trimmed.len() - 1];
        }
        if trimmed.is_empty() {
            return false;
        }

        for suffix in &self.blocked_suffixes {
            let suffix_bytes = suffix.as_bytes();
            if trimmed.len() == suffix_bytes.len() {
                if trimmed.eq_ignore_ascii_case(suffix_bytes) {
                    return true;
                }
            } else if trimmed.len() > suffix_bytes.len() {
                let boundary = trimmed.len() - suffix_bytes.len();
                if trimmed[boundary - 1] == b'.'
                    && trimmed[boundary..].eq_ignore_ascii_case(suffix_bytes)
                {
                    return true;
                }
            }
        }
        false
    }
}

pub fn normalize_domain(raw: &str) -> Option<String> {
    let trimmed = raw.trim().trim_end_matches('.');
    if !(3..=253).contains(&trimmed.len()) || !trimmed.contains('.') {
        return None;
    }
    if !trimmed.bytes().all(|b| (33..=126).contains(&b)) {
        return None;
    }

    let mut normalized = String::with_capacity(trimmed.len());
    for (idx, label) in trimmed.split('.').enumerate() {
        let bytes = label.as_bytes();
        if !(1..=63).contains(&bytes.len()) {
            return None;
        }
        if bytes[0] == b'-' || bytes[bytes.len() - 1] == b'-' {
            return None;
        }
        if !bytes
            .iter()
            .all(|&b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
        {
            return None;
        }
        if idx > 0 {
            normalized.push('.');
        }
        for &b in bytes {
            normalized.push((b as char).to_ascii_lowercase());
        }
    }
    Some(normalized)
}

#[derive(Clone, Debug)]
pub struct RuntimeConfig {
    pub mode: EngineMode,
    pub policy_revision: u64,
    pub endpoints: TunnelEndpoints,
    pub underlay: UnderlayState,
    pub uid_policies: HashMap<i32, AppPolicy>,
    pub dns_filter: DnsFilterConfig,
    pub max_refusals_per_second: u32,
}

impl RuntimeConfig {
    pub fn policy_for_uid(&self, uid: i32) -> AppPolicy {
        if self.mode == EngineMode::BlockOnly {
            return AppPolicy::Block;
        }
        if uid < FIRST_APP_UID {
            return AppPolicy::Block;
        }
        self.uid_policies
            .get(&uid)
            .copied()
            .unwrap_or(AppPolicy::Block)
    }

    pub fn limited_uid_count(&self) -> usize {
        self.uid_policies
            .values()
            .filter(|policy| matches!(policy, AppPolicy::Throttle { .. }))
            .count()
    }
}

pub struct ConfigStore {
    inner: RwLock<Arc<RuntimeConfig>>,
    policy_revision: AtomicU64,
    network_generation: AtomicU64,
}

impl ConfigStore {
    pub fn new(mode: EngineMode, endpoints: TunnelEndpoints) -> Self {
        let initial = Arc::new(RuntimeConfig {
            mode,
            policy_revision: 1,
            endpoints,
            underlay: UnderlayState::initial(endpoints.configured_mtu),
            uid_policies: HashMap::new(),
            dns_filter: DnsFilterConfig::default(),
            max_refusals_per_second: DEFAULT_REFUSALS_PER_SECOND,
        });
        Self {
            inner: RwLock::new(initial),
            policy_revision: AtomicU64::new(1),
            network_generation: AtomicU64::new(0),
        }
    }

    #[inline]
    pub fn policy_revision(&self) -> u64 {
        self.policy_revision.load(Ordering::Acquire)
    }

    #[inline]
    pub fn network_generation(&self) -> u64 {
        self.network_generation.load(Ordering::Acquire)
    }

    pub fn snapshot(&self) -> Arc<RuntimeConfig> {
        match self.inner.read() {
            Ok(guard) => Arc::clone(&guard),
            Err(poisoned) => Arc::clone(&poisoned.into_inner()),
        }
    }

    pub fn replace_policies<I>(&self, entries: I) -> usize
    where
        I: IntoIterator<Item = (i32, AppPolicy)>,
    {
        let mut next_map = HashMap::new();
        for (uid, policy) in entries {
            if uid >= FIRST_APP_UID {
                next_map.insert(uid, policy);
            }
        }
        let limited = next_map
            .values()
            .filter(|policy| matches!(policy, AppPolicy::Throttle { .. }))
            .count();

        let next_rev = self.policy_revision.fetch_add(1, Ordering::AcqRel) + 1;
        let mut guard = match self.inner.write() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        let mut updated = (**guard).clone();
        updated.policy_revision = next_rev;
        updated.uid_policies = next_map;
        *guard = Arc::new(updated);
        limited
    }

    pub fn replace_dns_filter(&self, filter: DnsFilterConfig) -> usize {
        let count = filter.blocked_count();
        let next_rev = self.policy_revision.fetch_add(1, Ordering::AcqRel) + 1;
        let mut guard = match self.inner.write() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        let mut updated = (**guard).clone();
        updated.policy_revision = next_rev;
        updated.dns_filter = filter;
        *guard = Arc::new(updated);
        count
    }

    pub fn update_underlay(
        &self,
        network_handle: Option<u64>,
        observed_mtu: Option<u16>,
        validated: bool,
        dscp_opt_in: bool,
    ) -> UnderlayState {
        let next_gen = self.network_generation.fetch_add(1, Ordering::AcqRel) + 1;
        let mut guard = match self.inner.write() {
            Ok(guard) => guard,
            Err(poisoned) => poisoned.into_inner(),
        };
        let mut updated = (**guard).clone();
        let effective_mtu = match observed_mtu {
            Some(mtu) if validated && mtu >= MIN_TUN_MTU => {
                mtu.min(updated.endpoints.configured_mtu)
            }
            _ => updated.endpoints.configured_mtu,
        };
        let next_underlay = UnderlayState {
            generation: next_gen,
            network_handle: if validated { network_handle } else { None },
            effective_mtu,
            validated: validated && network_handle.is_some(),
            dscp_opt_in,
        };
        updated.underlay = next_underlay;
        *guard = Arc::new(updated);
        next_underlay
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dns_filter_matches_exact_and_subdomains_without_false_positives() {
        let filter = DnsFilterConfig::new(
            true,
            ["Ads.Example.COM.", "tracker.net", "invalid..host", "-bad.com"],
        );
        assert_eq!(filter.blocked_count(), 2);
        assert!(filter.denies_ascii(b"ads.example.com"));
        assert!(filter.denies_ascii(b"CDN.ADS.EXAMPLE.COM."));
        assert!(filter.denies_ascii(b"a.b.tracker.net"));
        assert!(!filter.denies_ascii(b"notads.example.com"));
        assert!(!filter.denies_ascii(b"example.com"));
        assert!(!filter.denies_ascii(b"mytracker.net"));
    }

    #[test]
    fn config_store_hot_reloads_policies_and_underlay() {
        let endpoints = TunnelEndpoints::new(
            [10, 215, 173, 1],
            [0xfd, 0, 0, 1, 0xfd, 0, 0, 1, 0xfd, 0, 0, 1, 0xfd, 0, 0, 1],
            1500,
        )
        .expect("valid tunnel endpoints");
        let store = ConfigStore::new(EngineMode::Hybrid, endpoints);
        assert_eq!(store.policy_revision(), 1);

        let limited = store.replace_policies([
            (10_100, AppPolicy::Allow),
            (
                10_101,
                AppPolicy::Throttle {
                    bytes_per_second: 65_536,
                },
            ),
            (500, AppPolicy::Allow), // system UID ignored
        ]);
        assert_eq!(limited, 1);
        assert_eq!(store.policy_revision(), 2);

        let snap = store.snapshot();
        assert_eq!(snap.policy_for_uid(10_100), AppPolicy::Allow);
        assert_eq!(
            snap.policy_for_uid(10_101),
            AppPolicy::Throttle {
                bytes_per_second: 65_536
            }
        );
        assert_eq!(snap.policy_for_uid(500), AppPolicy::Block);
        assert_eq!(snap.policy_for_uid(10_999), AppPolicy::Block);

        let underlay = store.update_underlay(Some(42), Some(1420), true, true);
        assert_eq!(underlay.generation, 1);
        assert_eq!(underlay.effective_mtu, 1420);
        assert!(underlay.validated);
        assert!(underlay.dscp_opt_in);
    }
}
