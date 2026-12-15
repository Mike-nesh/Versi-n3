use crate::config::FIRST_APP_UID;
use crate::packet::{FlowTuple, IpAddrRaw};
use std::collections::HashMap;
use std::ffi::c_void;
use std::os::fd::RawFd;
use std::time::{Duration, Instant};

const MAX_OWNER_CACHE_ENTRIES: usize = 2_048;
const POSITIVE_OWNER_TTL: Duration = Duration::from_secs(15);
const NEGATIVE_OWNER_TTL: Duration = Duration::from_secs(2);

pub type ProtectSocketCallback = extern "C" fn(*mut c_void, i32) -> bool;
pub type ResolveOwnerUidCallback =
    extern "C" fn(*mut c_void, u8, *const u8, usize, u16, *const u8, usize, u16) -> i32;
pub type EngineFailureCallback = extern "C" fn(*mut c_void, i32);

/// Lightweight copyable wrapper around the Android host JNI upcalls.
/// Only two data-plane upcalls exist: socket protection and new-flow UID lookup.
#[derive(Clone, Copy)]
pub(crate) struct HostBridge {
    context: usize,
    protect_cb: Option<ProtectSocketCallback>,
    resolve_uid_cb: Option<ResolveOwnerUidCallback>,
    failure_cb: Option<EngineFailureCallback>,
}

impl HostBridge {
    pub(crate) fn new(
        context: *mut c_void,
        protect_cb: Option<ProtectSocketCallback>,
        resolve_uid_cb: Option<ResolveOwnerUidCallback>,
        failure_cb: Option<EngineFailureCallback>,
    ) -> Self {
        Self {
            context: context as usize,
            protect_cb,
            resolve_uid_cb,
            failure_cb,
        }
    }

    #[inline]
    pub(crate) fn protect_socket(&self, fd: RawFd) -> bool {
        if fd < 0 {
            return false;
        }
        match self.protect_cb {
            Some(cb) => cb(self.context as *mut c_void, fd),
            None => false,
        }
    }

    #[inline]
    pub(crate) fn resolve_owner_uid(&self, tuple: &FlowTuple) -> i32 {
        let Some(cb) = self.resolve_uid_cb else {
            return -1;
        };
        let (src_ptr, src_len) = match &tuple.src_ip {
            IpAddrRaw::V4(bytes) => (bytes.as_ptr(), bytes.len()),
            IpAddrRaw::V6(bytes) => (bytes.as_ptr(), bytes.len()),
        };
        let (dst_ptr, dst_len) = match &tuple.dst_ip {
            IpAddrRaw::V4(bytes) => (bytes.as_ptr(), bytes.len()),
            IpAddrRaw::V6(bytes) => (bytes.as_ptr(), bytes.len()),
        };
        cb(
            self.context as *mut c_void,
            tuple.proto as u8,
            src_ptr,
            src_len,
            tuple.src_port,
            dst_ptr,
            dst_len,
            tuple.dst_port,
        )
    }

    #[inline]
    pub(crate) fn report_failure(&self, error_code: i32) {
        if let Some(cb) = self.failure_cb {
            cb(self.context as *mut c_void, error_code);
        }
    }
}

#[derive(Clone, Copy)]
struct CachedOwner {
    uid: i32,
    expires_at: Instant,
}

/// Bounded 5-tuple -> UID cache owned by the TUN reactor (zero lock contention).
/// Prevents calling Android's `ConnectivityManager.getConnectionOwnerUid` Binder IPC
/// on every packet; resolves only on first packet of a new flow or epoch change.
pub(crate) struct OwnerCache {
    entries: HashMap<FlowTuple, CachedOwner>,
    policy_revision: u64,
    network_generation: u64,
}

impl OwnerCache {
    pub(crate) fn new() -> Self {
        Self {
            entries: HashMap::with_capacity(256),
            policy_revision: 0,
            network_generation: 0,
        }
    }

    pub(crate) fn clear(&mut self) {
        self.entries.clear();
    }

    pub(crate) fn resolve(
        &mut self,
        tuple: FlowTuple,
        policy_revision: u64,
        network_generation: u64,
        host: &HostBridge,
    ) -> i32 {
        self.resolve_with(tuple, policy_revision, network_generation, |t| {
            host.resolve_owner_uid(t)
        })
    }

    pub(crate) fn resolve_with<F>(
        &mut self,
        tuple: FlowTuple,
        policy_revision: u64,
        network_generation: u64,
        lookup: F,
    ) -> i32
    where
        F: FnOnce(&FlowTuple) -> i32,
    {
        if self.policy_revision != policy_revision || self.network_generation != network_generation
        {
            self.entries.clear();
            self.policy_revision = policy_revision;
            self.network_generation = network_generation;
        }

        let now = Instant::now();
        if let Some(entry) = self.entries.get(&tuple) {
            if entry.expires_at > now {
                return entry.uid;
            }
        }

        let resolved_uid = lookup(&tuple);
        if self.entries.len() >= MAX_OWNER_CACHE_ENTRIES {
            self.evict_expired(now);
            if self.entries.len() >= MAX_OWNER_CACHE_ENTRIES {
                // Hard cap protection under port-scan or flow floods.
                self.entries.clear();
            }
        }

        let ttl = if resolved_uid >= FIRST_APP_UID {
            POSITIVE_OWNER_TTL
        } else {
            NEGATIVE_OWNER_TTL
        };
        self.entries.insert(
            tuple,
            CachedOwner {
                uid: resolved_uid,
                expires_at: now + ttl,
            },
        );
        resolved_uid
    }

    fn evict_expired(&mut self, now: Instant) {
        self.entries.retain(|_, entry| entry.expires_at > now);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::packet::TransportProto;

    fn sample_tuple(port: u16) -> FlowTuple {
        FlowTuple {
            proto: TransportProto::Udp,
            src_ip: IpAddrRaw::V4([10, 215, 173, 1]),
            src_port: port,
            dst_ip: IpAddrRaw::V4([1, 1, 1, 1]),
            dst_port: 53,
        }
    }

    #[test]
    fn cache_avoids_redundant_binder_lookups_and_invalidates_on_epoch_change() {
        let mut cache = OwnerCache::new();
        let tuple = sample_tuple(40_001);
        let mut calls = 0u32;

        let uid1 = cache.resolve_with(tuple, 1, 1, |_| {
            calls += 1;
            10_250
        });
        let uid2 = cache.resolve_with(tuple, 1, 1, |_| {
            calls += 1;
            10_250
        });
        assert_eq!(uid1, 10_250);
        assert_eq!(uid2, 10_250);
        assert_eq!(calls, 1);

        // Policy revision bump must invalidate cached entries.
        let uid3 = cache.resolve_with(tuple, 2, 1, |_| {
            calls += 1;
            10_251
        });
        assert_eq!(uid3, 10_251);
        assert_eq!(calls, 2);

        // Network generation bump must also invalidate cached entries.
        let uid4 = cache.resolve_with(tuple, 2, 2, |_| {
            calls += 1;
            10_252
        });
        assert_eq!(uid4, 10_252);
        assert_eq!(calls, 3);
    }
}
