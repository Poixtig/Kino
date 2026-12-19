// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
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
        let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard.map.get(&(sid.to_string(), block_idx)).cloned()
    }

    pub fn put(&self, sid: &str, block_idx: u64, data: Bytes) {
        let data_len = data.len();
        if self.max_bytes == 0 || data_len == 0 || data_len > self.max_bytes {
            return;
        }
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        let key = (sid.to_string(), block_idx);
        if let Some(old) = guard.map.insert(key.clone(), data) {
            guard.current_bytes = guard.current_bytes.saturating_sub(old.len());
            guard.order.retain(|k| k != &key);
        }
        guard.order.push_back(key);
        guard.current_bytes = guard.current_bytes.saturating_add(data_len);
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
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn evicts_oldest_blocks_when_capacity_exceeded() {
        let cache = RingBlockCache::new(10);
        cache.put("s1", 0, Bytes::from_static(b"12345"));
        cache.put("s1", 1, Bytes::from_static(b"67890"));
        assert!(cache.get("s1", 0).is_some());
        cache.put("s1", 2, Bytes::from_static(b"abc"));
        assert!(cache.get("s1", 0).is_none());
        assert_eq!(cache.get("s1", 1).as_deref(), Some(&b"67890"[..]));
        assert_eq!(cache.get("s1", 2).as_deref(), Some(&b"abc"[..]));
    }

    #[test]
    fn overwriting_key_refreshes_eviction_order() {
        let cache = RingBlockCache::new(10);
        cache.put("s1", 0, Bytes::from_static(b"12345"));
        cache.put("s1", 1, Bytes::from_static(b"67890"));
        cache.put("s1", 0, Bytes::from_static(b"abcde"));
        cache.put("s1", 2, Bytes::from_static(b"xyz"));
        assert_eq!(cache.get("s1", 0).as_deref(), Some(&b"abcde"[..]));
        assert!(cache.get("s1", 1).is_none());
        assert_eq!(cache.get("s1", 2).as_deref(), Some(&b"xyz"[..]));
    }

    #[test]
    fn evict_session_clears_only_target_session() {
        let cache = RingBlockCache::new(32);
        cache.put("s1", 0, Bytes::from_static(b"aaaa"));
        cache.put("s2", 0, Bytes::from_static(b"bbbb"));
        cache.evict_session("s1");
        assert!(cache.get("s1", 0).is_none());
        assert_eq!(cache.get("s2", 0).as_deref(), Some(&b"bbbb"[..]));
    }
}
