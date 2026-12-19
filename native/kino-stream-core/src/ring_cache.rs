use std::collections::{HashMap, VecDeque};
use std::sync::Mutex;

use bytes::Bytes;

/// Fixed-capacity zero-GC in-memory ring cache keyed by (sid, block_index).
/// Deterministically evicts oldest blocks when capacity is exceeded, eliminating
/// JVM byte[] allocation spikes on 32-bit Android TV devices.
pub struct RingBlockCache {
    max_bytes: usize,
    inner: Mutex<RingInner>,
}

struct RingInner {
    current_bytes: usize,
    order: VecDeque<(String, u64)>,
    map: HashMap<(String, u64), Bytes>,
}

impl RingBlockCache {
    pub fn new(max_bytes: usize) -> Self {
        Self {
            max_bytes,
            inner: Mutex::new(RingInner {
                current_bytes: 0,
                order: VecDeque::with_capacity(64),
                map: HashMap::with_capacity(64),
            }),
        }
    }

    pub fn get(&self, sid: &str, block_idx: u64) -> Option<Bytes> {
        let guard = self.inner.lock().ok()?;
        guard.map.get(&(sid.to_string(), block_idx)).cloned()
    }

    pub fn put(&self, sid: &str, block_idx: u64, data: Bytes) {
        if self.max_bytes == 0 || data.is_empty() || data.len() > self.max_bytes {
            return;
        }
        let Ok(mut guard) = self.inner.lock() else {
            return;
        };
        let key = (sid.to_string(), block_idx);
        if let Some(old) = guard.map.insert(key.clone(), data.clone()) {
            guard.current_bytes = guard.current_bytes.saturating_sub(old.len());
        } else {
            guard.order.push_back(key);
        }
        guard.current_bytes = guard.current_bytes.saturating_add(data.len());
        while guard.current_bytes > self.max_bytes {
            let Some(evict_key) = guard.order.pop_front() else {
                break;
            };
            if let Some(evicted) = guard.map.remove(&evict_key) {
                guard.current_bytes = guard.current_bytes.saturating_sub(evicted.len());
            }
        }
    }

    pub fn evict_session(&self, sid: &str) {
        let Ok(mut guard) = self.inner.lock() else {
            return;
        };
        let keys: Vec<(String, u64)> = guard
            .map
            .keys()
            .filter(|(s, _)| s == sid)
            .cloned()
            .collect();
        for k in keys {
            if let Some(removed) = guard.map.remove(&k) {
                guard.current_bytes = guard.current_bytes.saturating_sub(removed.len());
            }
        }
        guard.order.retain(|(s, _)| s != sid);
    }
}
