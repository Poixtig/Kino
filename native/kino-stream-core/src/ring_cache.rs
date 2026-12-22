// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};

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
    order: VecDeque<(Arc<str>, u64)>,
    map: HashMap<Arc<str>, HashMap<u64, Bytes>>,
}

impl RingBlockCache {
    pub fn new(max_bytes: usize) -> Self {
        Self {
            max_bytes,
            inner: Mutex::new(RingInner {
                current_bytes: 0,
                order: VecDeque::with_capacity(64),
                map: HashMap::with_capacity(8),
            }),
        }
    }

    pub fn get(&self, sid: &str, block_idx: u64) -> Option<Bytes> {
        let guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        guard
            .map
            .get(sid)
            .and_then(|blocks| blocks.get(&block_idx))
            .cloned()
    }

    pub fn put(&self, sid: &str, block_idx: u64, data: Bytes) {
        let data_len = data.len();
        if self.max_bytes == 0 || data_len == 0 || data_len > self.max_bytes {
            return;
        }
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        let sid_key = guard
            .map
            .get_key_value(sid)
            .map(|(k, _)| Arc::clone(k))
            .unwrap_or_else(|| Arc::from(sid));
        let replaced = {
            let blocks = guard.map.entry(Arc::clone(&sid_key)).or_default();
            if let Some(existing) = blocks.get(&block_idx) {
                if data_len < existing.len() {
                    return;
                }
            }
            blocks.insert(block_idx, data)
        };
        let key = (sid_key, block_idx);
        if let Some(old) = replaced {
            guard.current_bytes = guard.current_bytes.saturating_sub(old.len());
            guard.order.retain(|k| k != &key);
        }
        guard.order.push_back(key);
        guard.current_bytes = guard.current_bytes.saturating_add(data_len);
        while guard.current_bytes > self.max_bytes {
            let Some((evict_sid, evict_idx)) = guard.order.pop_front() else {
                break;
            };
            let mut evicted_len = 0usize;
            let mut remove_session = false;
            if let Some(blocks) = guard.map.get_mut(evict_sid.as_ref()) {
                if let Some(evicted) = blocks.remove(&evict_idx) {
                    evicted_len = evicted.len();
                }
                remove_session = blocks.is_empty();
            }
            if evicted_len > 0 {
                guard.current_bytes = guard.current_bytes.saturating_sub(evicted_len);
            }
            if remove_session {
                guard.map.remove(evict_sid.as_ref());
            }
        }
    }

    pub fn evict_session(&self, sid: &str) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(blocks) = guard.map.remove(sid) {
            let removed_bytes: usize = blocks.values().map(|b| b.len()).sum();
            guard.current_bytes = guard.current_bytes.saturating_sub(removed_bytes);
        }
        guard.order.retain(|(s, _)| s.as_ref() != sid);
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

    #[test]
    fn evicting_last_block_removes_empty_session_bucket() {
        let cache = RingBlockCache::new(5);
        cache.put("s1", 0, Bytes::from_static(b"12345"));
        cache.put("s2", 0, Bytes::from_static(b"abcde"));
        assert!(cache.get("s1", 0).is_none());
        assert_eq!(cache.get("s2", 0).as_deref(), Some(&b"abcde"[..]));
        let guard = cache.inner.lock().unwrap_or_else(|e| e.into_inner());
        assert!(!guard.map.contains_key("s1"));
        assert_eq!(guard.map.len(), 1);
    }
}
