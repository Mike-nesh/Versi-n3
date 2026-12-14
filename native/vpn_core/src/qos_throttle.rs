use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Instant;

const FIRST_APP_UID: i32 = 10_000;
const MIN_RATE: i32 = 1_024;
const MAX_RATE: i32 = 16 * 1024 * 1024;
const MIN_BURST: u64 = 4 * 1024;
const MAX_BURST: u64 = 64 * 1024;
const NANOS_PER_SECOND: u128 = 1_000_000_000;
const MAX_ELAPSED_NANOS: u128 = 60_000_000_000;

#[derive(Clone, Copy)]
enum Direction {
    Upload,
    Download,
}

struct TokenBucket {
    rate: u64,
    capacity: u64,
    credit: u64,
    last: Instant,
    fractional: u128,
}

impl TokenBucket {
    fn new(rate: i32, capacity: u64) -> Self {
        Self {
            rate: rate as u64,
            capacity,
            credit: capacity,
            last: Instant::now(),
            fractional: 0,
        }
    }

    fn refill(&mut self) {
        let now = Instant::now();
        let elapsed = now.duration_since(self.last).as_nanos().min(MAX_ELAPSED_NANOS);
        if elapsed == 0 {
            return;
        }
        let units = elapsed * u128::from(self.rate) + self.fractional;
        let refill = units / NANOS_PER_SECOND;
        self.fractional = units % NANOS_PER_SECOND;
        self.credit = self
            .capacity
            .min(self.credit.saturating_add(refill.min(u128::from(u64::MAX)) as u64));
        self.last = now;
    }

    fn available(&mut self) -> u64 {
        self.refill();
        self.credit
    }

    fn reserve(&mut self, wanted: u64) -> u64 {
        self.refill();
        let granted = wanted.min(self.credit);
        self.credit -= granted;
        granted
    }

    fn refund(&mut self, amount: u64) {
        self.credit = self.capacity.min(self.credit.saturating_add(amount));
    }
}

struct Account {
    upload: Mutex<TokenBucket>,
    download: Mutex<TokenBucket>,
}

impl Account {
    fn new(rate: i32) -> Self {
        let capacity = (rate as u64 / 4).clamp(MIN_BURST, MAX_BURST);
        Self {
            upload: Mutex::new(TokenBucket::new(rate, capacity)),
            download: Mutex::new(TokenBucket::new(rate, capacity)),
        }
    }

    fn bucket(&self, direction: Direction) -> &Mutex<TokenBucket> {
        match direction {
            Direction::Upload => &self.upload,
            Direction::Download => &self.download,
        }
    }
}

#[derive(Default)]
struct Registry {
    accounts: Mutex<HashMap<i32, Arc<Account>>>,
    upload_bytes: AtomicU64,
    download_bytes: AtomicU64,
    denied: AtomicU64,
}

static REGISTRY: OnceLock<Registry> = OnceLock::new();

fn registry() -> &'static Registry {
    REGISTRY.get_or_init(Registry::default)
}

fn direction(value: i32) -> Option<Direction> {
    match value {
        0 => Some(Direction::Upload),
        1 => Some(Direction::Download),
        _ => None,
    }
}

fn account(uid: i32) -> Option<Arc<Account>> {
    registry()
        .accounts
        .lock()
        .ok()?
        .get(&uid)
        .cloned()
}

pub(crate) fn configure(uid: i32, bytes_per_second: i32) -> bool {
    if uid < FIRST_APP_UID || !(MIN_RATE..=MAX_RATE).contains(&bytes_per_second) {
        return false;
    }
    let Ok(mut accounts) = registry().accounts.lock() else {
        return false;
    };
    accounts.insert(uid, Arc::new(Account::new(bytes_per_second)));
    true
}

pub(crate) fn remove(uid: i32) {
    if let Ok(mut accounts) = registry().accounts.lock() {
        accounts.remove(&uid);
    }
}

pub(crate) fn clear() {
    if let Ok(mut accounts) = registry().accounts.lock() {
        accounts.clear();
    }
}

pub(crate) fn has_limit(uid: i32) -> bool {
    registry()
        .accounts
        .lock()
        .map(|accounts| accounts.contains_key(&uid))
        .unwrap_or(false)
}

pub(crate) fn available(uid: i32, direction_value: i32) -> i32 {
    let Some(direction) = direction(direction_value) else {
        return 0;
    };
    let Some(account) = account(uid) else {
        return 0;
    };
    account
        .bucket(direction)
        .lock()
        .map(|mut bucket| bucket.available().min(i32::MAX as u64) as i32)
        .unwrap_or(0)
}

pub(crate) fn reserve(uid: i32, direction_value: i32, wanted: i32) -> i32 {
    if wanted < 0 {
        return 0;
    }
    if wanted == 0 {
        return 0;
    }
    let Some(direction) = direction(direction_value) else {
        registry().denied.fetch_add(1, Ordering::Relaxed);
        return 0;
    };
    let Some(account) = account(uid) else {
        registry().denied.fetch_add(1, Ordering::Relaxed);
        return 0;
    };
    let granted = account
        .bucket(direction)
        .lock()
        .map(|mut bucket| bucket.reserve(wanted as u64))
        .unwrap_or(0);
    if granted == 0 {
        registry().denied.fetch_add(1, Ordering::Relaxed);
    }
    granted.min(i32::MAX as u64) as i32
}

pub(crate) fn reserve_datagram(uid: i32, direction_value: i32, length: i32) -> bool {
    if length < 1 {
        return false;
    }
    let Some(direction) = direction(direction_value) else {
        registry().denied.fetch_add(1, Ordering::Relaxed);
        return false;
    };
    let Some(account) = account(uid) else {
        registry().denied.fetch_add(1, Ordering::Relaxed);
        return false;
    };
    let reserved = account
        .bucket(direction)
        .lock()
        .map(|mut bucket| bucket.reserve(length as u64) == length as u64)
        .unwrap_or(false);
    if !reserved {
        registry().denied.fetch_add(1, Ordering::Relaxed);
    }
    reserved
}

pub(crate) fn settle(uid: i32, direction_value: i32, reserved: i32, actual: i32) -> bool {
    if reserved < 0 || actual < 0 || actual > reserved {
        return false;
    }
    let Some(direction) = direction(direction_value) else {
        return false;
    };
    let Some(account) = account(uid) else {
        return false;
    };
    let Ok(mut bucket) = account.bucket(direction).lock() else {
        return false;
    };
    bucket.refund((reserved - actual) as u64);
    add_committed_bytes(direction, actual as u64);
    true
}

pub(crate) fn commit_datagram(uid: i32, direction_value: i32, bytes: i32) -> bool {
    if bytes < 0 || !has_limit(uid) {
        return false;
    }
    let Some(direction) = direction(direction_value) else {
        return false;
    };
    add_committed_bytes(direction, bytes as u64);
    true
}

pub(crate) fn refund_datagram(uid: i32, direction_value: i32, bytes: i32) {
    if bytes < 0 {
        return;
    }
    let Some(direction) = direction(direction_value) else {
        return;
    };
    if let Some(account) = account(uid) {
        if let Ok(mut bucket) = account.bucket(direction).lock() {
            bucket.refund(bytes as u64);
        }
    }
}

pub(crate) fn suggested_window(uid: i32, maximum: i32) -> i32 {
    if !(0..=65_535).contains(&maximum) {
        return 0;
    }
    available(uid, 0).min(maximum)
}

pub(crate) fn stats() -> [u64; 4] {
    let configured = registry()
        .accounts
        .lock()
        .map(|accounts| accounts.len() as u64)
        .unwrap_or(0);
    [
        configured,
        registry().upload_bytes.load(Ordering::Relaxed),
        registry().download_bytes.load(Ordering::Relaxed),
        registry().denied.load(Ordering::Relaxed),
    ]
}

pub(crate) fn metric_bytes() -> (u64, u64) {
    let snapshot = stats();
    (snapshot[1], snapshot[2])
}

fn add_committed_bytes(direction: Direction, bytes: u64) {
    match direction {
        Direction::Upload => registry().upload_bytes.fetch_add(bytes, Ordering::Relaxed),
        Direction::Download => registry().download_bytes.fetch_add(bytes, Ordering::Relaxed),
    };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reservation_is_bounded_and_refund_restores_credit() {
        let bucket = Mutex::new(TokenBucket::new(4_096, MIN_BURST));
        let reserved = bucket.lock().unwrap().reserve(2_048);
        assert_eq!(reserved, 2_048);
        bucket.lock().unwrap().refund(1_024);
        assert!(bucket.lock().unwrap().available() >= MIN_BURST - 1_024);
    }
}
