use crate::config::{FIRST_APP_UID, MAX_THROTTLE_RATE_BPS, MIN_THROTTLE_RATE_BPS};
use std::sync::atomic::{AtomicI32, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::Instant;

const MAX_LIMITED_UIDS: usize = 128;
const MIN_BURST: u32 = 4 * 1024;
const MAX_BURST: u32 = 64 * 1024;
const MICROS_PER_SECOND: u64 = 1_000_000;
const MAX_ELAPSED_US: u64 = 60 * MICROS_PER_SECOND;

// Single-word AtomicU64 bit layout:
//   bits [0..24)  -> credit_bytes (up to 16 MiB)
//   bits [24..64) -> last_refill_us (40 bits ≈ 12.7 days wrapping monotonically)
const CREDIT_MASK: u64 = 0x00FF_FFFF;
const TIME_SHIFT: u32 = 24;
const TIME_MASK: u64 = 0x00FF_FFFF_FFFF;
const TIME_HALF_RANGE: u64 = TIME_MASK >> 1;

const SLOT_EMPTY: i32 = 0;
const SLOT_UPDATING: i32 = -1;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum Direction {
    Upload = 0,
    Download = 1,
}

impl Direction {
    #[cfg(test)]
    #[inline]
    pub(crate) fn from_raw(value: i32) -> Option<Self> {
        match value {
            0 => Some(Self::Upload),
            1 => Some(Self::Download),
            _ => None,
        }
    }
}

static MONOTONIC_EPOCH: OnceLock<Instant> = OnceLock::new();

#[inline]
fn monotonic_micros() -> u64 {
    let epoch = MONOTONIC_EPOCH.get_or_init(Instant::now);
    let micros = Instant::now().duration_since(*epoch).as_micros();
    (micros as u64) & TIME_MASK
}

#[inline]
const fn pack_bucket(credit: u32, last_us: u64) -> u64 {
    ((last_us & TIME_MASK) << TIME_SHIFT) | ((credit as u64) & CREDIT_MASK)
}

#[inline]
const fn burst_capacity_for_rate(rate_bps: u32) -> u32 {
    let quarter = rate_bps / 4;
    if quarter < MIN_BURST {
        MIN_BURST
    } else if quarter > MAX_BURST {
        MAX_BURST
    } else {
        quarter
    }
}

/// Lock-free, zero-allocation token bucket packed into a single 64-bit atomic word.
struct AtomicTokenBucket {
    state: AtomicU64,
}

impl AtomicTokenBucket {
    const fn new() -> Self {
        Self {
            state: AtomicU64::new(0),
        }
    }

    fn reset(&self, capacity: u32, now_us: u64) {
        self.state
            .store(pack_bucket(capacity, now_us), Ordering::Release);
    }

    #[inline]
    fn refill_values(packed: u64, now_us: u64, rate_bps: u32, capacity: u32) -> (u32, u64) {
        let credit = ((packed & CREDIT_MASK) as u32).min(capacity);
        let last_us = (packed >> TIME_SHIFT) & TIME_MASK;
        let raw_delta = now_us.wrapping_sub(last_us) & TIME_MASK;
        let elapsed_us = if raw_delta > TIME_HALF_RANGE {
            0
        } else {
            raw_delta.min(MAX_ELAPSED_US)
        };
        if elapsed_us == 0 {
            return (credit, last_us);
        }
        if credit >= capacity {
            return (capacity, now_us & TIME_MASK);
        }
        let added = ((elapsed_us * u64::from(rate_bps)) / MICROS_PER_SECOND) as u32;
        if added == 0 {
            return (credit, last_us);
        }
        let next_credit = credit.saturating_add(added).min(capacity);
        let next_last = if next_credit >= capacity {
            now_us & TIME_MASK
        } else {
            let consumed_us = (u64::from(added) * MICROS_PER_SECOND) / u64::from(rate_bps);
            last_us.wrapping_add(consumed_us) & TIME_MASK
        };
        (next_credit, next_last)
    }

    #[inline]
    fn available(&self, rate_bps: u32, capacity: u32) -> u32 {
        let now_us = monotonic_micros();
        let packed = self.state.load(Ordering::Acquire);
        Self::refill_values(packed, now_us, rate_bps, capacity).0
    }

    #[inline]
    fn reserve(&self, wanted: u32, rate_bps: u32, capacity: u32) -> u32 {
        if wanted == 0 || rate_bps == 0 {
            return 0;
        }
        let now_us = monotonic_micros();
        let mut current = self.state.load(Ordering::Acquire);
        loop {
            let (credit, next_last) = Self::refill_values(current, now_us, rate_bps, capacity);
            let granted = wanted.min(credit);
            if granted == 0 {
                return 0;
            }
            let next_packed = pack_bucket(credit - granted, next_last);
            match self.state.compare_exchange_weak(
                current,
                next_packed,
                Ordering::AcqRel,
                Ordering::Acquire,
            ) {
                Ok(_) => return granted,
                Err(actual) => current = actual,
            }
        }
    }

    #[inline]
    fn reserve_exact(&self, length: u32, rate_bps: u32, capacity: u32) -> bool {
        if length == 0 || rate_bps == 0 || length > capacity {
            return false;
        }
        let now_us = monotonic_micros();
        let mut current = self.state.load(Ordering::Acquire);
        loop {
            let (credit, next_last) = Self::refill_values(current, now_us, rate_bps, capacity);
            if credit < length {
                return false;
            }
            let next_packed = pack_bucket(credit - length, next_last);
            match self.state.compare_exchange_weak(
                current,
                next_packed,
                Ordering::AcqRel,
                Ordering::Acquire,
            ) {
                Ok(_) => return true,
                Err(actual) => current = actual,
            }
        }
    }

    #[inline]
    fn refund(&self, amount: u32, capacity: u32) {
        if amount == 0 {
            return;
        }
        let mut current = self.state.load(Ordering::Acquire);
        loop {
            let credit = (current & CREDIT_MASK) as u32;
            let last_us = (current >> TIME_SHIFT) & TIME_MASK;
            let next_credit = credit.saturating_add(amount).min(capacity);
            let next_packed = pack_bucket(next_credit, last_us);
            match self.state.compare_exchange_weak(
                current,
                next_packed,
                Ordering::AcqRel,
                Ordering::Acquire,
            ) {
                Ok(_) => return,
                Err(actual) => current = actual,
            }
        }
    }
}

#[repr(align(64))]
struct QosSlot {
    uid: AtomicI32,
    rate_bps: AtomicU32,
    capacity: AtomicU32,
    upload: AtomicTokenBucket,
    download: AtomicTokenBucket,
}

impl QosSlot {
    const fn empty() -> Self {
        Self {
            uid: AtomicI32::new(SLOT_EMPTY),
            rate_bps: AtomicU32::new(0),
            capacity: AtomicU32::new(0),
            upload: AtomicTokenBucket::new(),
            download: AtomicTokenBucket::new(),
        }
    }

    #[inline]
    fn bucket(&self, direction: Direction) -> &AtomicTokenBucket {
        match direction {
            Direction::Upload => &self.upload,
            Direction::Download => &self.download,
        }
    }
}

/// Session-scoped, lock-free on hot path, zero-allocation per-UID bandwidth shaper.
pub(crate) struct QosTable {
    slots: [QosSlot; MAX_LIMITED_UIDS],
    active_count: AtomicUsize,
    upload_bytes: AtomicU64,
    download_bytes: AtomicU64,
    denied: AtomicU64,
    write_lock: Mutex<()>,
}

impl QosTable {
    pub(crate) const fn new() -> Self {
        const EMPTY: QosSlot = QosSlot::empty();
        Self {
            slots: [EMPTY; MAX_LIMITED_UIDS],
            active_count: AtomicUsize::new(0),
            upload_bytes: AtomicU64::new(0),
            download_bytes: AtomicU64::new(0),
            denied: AtomicU64::new(0),
            write_lock: Mutex::new(()),
        }
    }

    #[inline]
    fn find_slot(&self, uid: i32) -> Option<&QosSlot> {
        if uid < FIRST_APP_UID {
            return None;
        }
        for slot in &self.slots {
            if slot.uid.load(Ordering::Acquire) == uid {
                return Some(slot);
            }
        }
        None
    }

    pub(crate) fn configure(&self, uid: i32, bytes_per_second: i32) -> bool {
        if uid < FIRST_APP_UID || bytes_per_second < MIN_THROTTLE_RATE_BPS as i32 {
            return false;
        }
        let rate = bytes_per_second as u32;
        if rate > MAX_THROTTLE_RATE_BPS {
            return false;
        }
        let Ok(_guard) = self.write_lock.lock() else {
            return false;
        };
        let capacity = burst_capacity_for_rate(rate);
        let now_us = monotonic_micros();

        // Update existing UID in place first.
        for slot in &self.slots {
            if slot.uid.load(Ordering::Relaxed) == uid {
                slot.uid.store(SLOT_UPDATING, Ordering::Release);
                slot.rate_bps.store(rate, Ordering::Relaxed);
                slot.capacity.store(capacity, Ordering::Relaxed);
                slot.upload.reset(capacity, now_us);
                slot.download.reset(capacity, now_us);
                slot.uid.store(uid, Ordering::Release);
                return true;
            }
        }
        // Otherwise claim the first empty slot.
        for slot in &self.slots {
            if slot.uid.load(Ordering::Relaxed) == SLOT_EMPTY {
                slot.uid.store(SLOT_UPDATING, Ordering::Release);
                slot.rate_bps.store(rate, Ordering::Relaxed);
                slot.capacity.store(capacity, Ordering::Relaxed);
                slot.upload.reset(capacity, now_us);
                slot.download.reset(capacity, now_us);
                slot.uid.store(uid, Ordering::Release);
                self.active_count.fetch_add(1, Ordering::Relaxed);
                return true;
            }
        }
        false
    }

    #[cfg(test)]
    pub(crate) fn remove(&self, uid: i32) {
        if uid < FIRST_APP_UID {
            return;
        }
        let Ok(_guard) = self.write_lock.lock() else {
            return;
        };
        for slot in &self.slots {
            if slot.uid.load(Ordering::Relaxed) == uid {
                slot.uid.store(SLOT_EMPTY, Ordering::Release);
                slot.rate_bps.store(0, Ordering::Relaxed);
                slot.capacity.store(0, Ordering::Relaxed);
                let _ = self
                    .active_count
                    .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |c| {
                        Some(c.saturating_sub(1))
                    });
                return;
            }
        }
    }

    pub(crate) fn clear(&self) {
        let Ok(_guard) = self.write_lock.lock() else {
            return;
        };
        for slot in &self.slots {
            slot.uid.store(SLOT_EMPTY, Ordering::Release);
            slot.rate_bps.store(0, Ordering::Relaxed);
            slot.capacity.store(0, Ordering::Relaxed);
        }
        self.active_count.store(0, Ordering::Relaxed);
    }

    #[allow(dead_code)]
    pub(crate) fn reset_all(&self) {
        self.clear();
        self.upload_bytes.store(0, Ordering::Relaxed);
        self.download_bytes.store(0, Ordering::Relaxed);
        self.denied.store(0, Ordering::Relaxed);
    }

    #[inline]
    pub(crate) fn has_limit(&self, uid: i32) -> bool {
        self.find_slot(uid).is_some()
    }

    #[inline]
    pub(crate) fn available(&self, uid: i32, direction: Direction) -> i32 {
        let Some(slot) = self.find_slot(uid) else {
            return 0;
        };
        let rate = slot.rate_bps.load(Ordering::Acquire);
        let cap = slot.capacity.load(Ordering::Acquire);
        slot.bucket(direction)
            .available(rate, cap)
            .min(i32::MAX as u32) as i32
    }

    #[inline]
    pub(crate) fn reserve(&self, uid: i32, direction: Direction, wanted: i32) -> i32 {
        if wanted <= 0 {
            return 0;
        }
        let Some(slot) = self.find_slot(uid) else {
            self.denied.fetch_add(1, Ordering::Relaxed);
            return 0;
        };
        let rate = slot.rate_bps.load(Ordering::Acquire);
        let cap = slot.capacity.load(Ordering::Acquire);
        let granted = slot.bucket(direction).reserve(wanted as u32, rate, cap);
        if granted == 0 {
            self.denied.fetch_add(1, Ordering::Relaxed);
        }
        granted.min(i32::MAX as u32) as i32
    }

    #[inline]
    pub(crate) fn reserve_datagram(&self, uid: i32, direction: Direction, length: i32) -> bool {
        if length < 1 {
            return false;
        }
        let Some(slot) = self.find_slot(uid) else {
            self.denied.fetch_add(1, Ordering::Relaxed);
            return false;
        };
        let rate = slot.rate_bps.load(Ordering::Acquire);
        let cap = slot.capacity.load(Ordering::Acquire);
        let ok = slot
            .bucket(direction)
            .reserve_exact(length as u32, rate, cap);
        if !ok {
            self.denied.fetch_add(1, Ordering::Relaxed);
        }
        ok
    }

    #[inline]
    pub(crate) fn settle(
        &self,
        uid: i32,
        direction: Direction,
        reserved: i32,
        actual: i32,
    ) -> bool {
        if reserved < 0 || actual < 0 || actual > reserved {
            return false;
        }
        let Some(slot) = self.find_slot(uid) else {
            return false;
        };
        let cap = slot.capacity.load(Ordering::Acquire);
        slot.bucket(direction)
            .refund((reserved - actual) as u32, cap);
        self.add_committed_bytes(direction, actual as u64);
        true
    }

    #[inline]
    pub(crate) fn commit_datagram(&self, uid: i32, direction: Direction, bytes: i32) -> bool {
        if bytes < 0 || !self.has_limit(uid) {
            return false;
        }
        self.add_committed_bytes(direction, bytes as u64);
        true
    }

    #[inline]
    pub(crate) fn refund_datagram(&self, uid: i32, direction: Direction, bytes: i32) {
        if bytes <= 0 {
            return;
        }
        if let Some(slot) = self.find_slot(uid) {
            let cap = slot.capacity.load(Ordering::Acquire);
            slot.bucket(direction).refund(bytes as u32, cap);
        }
    }

    #[inline]
    pub(crate) fn suggested_window(&self, uid: i32, maximum: i32) -> i32 {
        if !(0..=65_535).contains(&maximum) {
            return 0;
        }
        self.available(uid, Direction::Upload).min(maximum)
    }

    #[cfg(test)]
    #[inline]
    pub(crate) fn stats(&self) -> [u64; 4] {
        [
            self.active_count.load(Ordering::Relaxed) as u64,
            self.upload_bytes.load(Ordering::Relaxed),
            self.download_bytes.load(Ordering::Relaxed),
            self.denied.load(Ordering::Relaxed),
        ]
    }

    #[inline]
    fn add_committed_bytes(&self, direction: Direction, bytes: u64) {
        match direction {
            Direction::Upload => self.upload_bytes.fetch_add(bytes, Ordering::Relaxed),
            Direction::Download => self.download_bytes.fetch_add(bytes, Ordering::Relaxed),
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lock_free_table_reserves_settles_and_suggests_window() {
        let table = QosTable::new();
        assert!(table.configure(10_200, 65_536));
        assert!(table.has_limit(10_200));

        let initial = table.available(10_200, Direction::Upload);
        assert_eq!(initial, 16_384);

        let reserved = table.reserve(10_200, Direction::Upload, 4_096);
        assert_eq!(reserved, 4_096);
        assert!(table.settle(10_200, Direction::Upload, 4_096, 1_500));

        let remaining = table.available(10_200, Direction::Upload);
        assert!(remaining >= 16_384 - 1_500);
        assert_eq!(table.suggested_window(10_200, 8_192), 8_192);

        let snap = table.stats();
        assert_eq!(snap[0], 1);
        assert_eq!(snap[1], 1_500);
        assert_eq!(snap[2], 0);
        assert_eq!(snap[3], 0);

        table.remove(10_200);
        assert!(!table.has_limit(10_200));
        assert_eq!(table.stats()[0], 0);
    }

    #[test]
    fn datagram_reservation_rejects_oversized_and_refunds_cleanly() {
        let table = QosTable::new();
        assert!(table.configure(10_300, 16_384)); // burst = 4096
        assert!(table.reserve_datagram(10_300, Direction::Download, 1_200));
        assert!(table.commit_datagram(10_300, Direction::Download, 1_200));
        assert!(!table.reserve_datagram(10_300, Direction::Download, 10_000));
        assert_eq!(table.stats()[3], 1);
        table.refund_datagram(10_300, Direction::Download, 1_200);
        assert!(table.available(10_300, Direction::Download) >= 4_096);
    }
}
