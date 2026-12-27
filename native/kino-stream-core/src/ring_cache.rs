// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::collections::HashSet;
use std::sync::Arc;

use bytes::Bytes;
use dashmap::DashMap;
use moka::sync::Cache;

/// Fixed-capacity zero-GC concurrent in-memory block cache keyed by `(sid, block_index)`.
///
/// Backed by `moka::sync::Cache` (W-TinyLFU admission + LRU eviction, weighted by byte size)
/// to eliminate global mutex contention under concurrent prefetch + seek reads while protecting
/// frequently accessed metadata/header blocks (e.g. ISO directory sectors, MP4 moov atoms)
/// from being flushed by sequential read-ahead bursts.
pub struct RingBlockCache {
    max_bytes: usize,
    cache: Option<Cache<(Arc<str>, u64), Bytes>>,
    sessions: Arc<DashMap<Arc<str>, HashSet<u64>>>,
}

impl RingBlockCache {
    pub fn new(max_bytes: usize) -> Self {
        let sessions: Arc<DashMap<Arc<str>, HashSet<u64>>> = Arc::new(DashMap::with_capacity(8));
        if max_bytes == 0 {
            return Self {
                max_bytes: 0,
                cache: None,
                sessions,
            };
        }
        let sessions_for_evict = Arc::clone(&sessions);
        let cache = Cache::builder()
            .max_capacity(max_bytes as u64)
            .weigher(|_k: &(Arc<str>, u64), v: &Bytes| v.len().min(u32::MAX as usize) as u32)
            .eviction_listener(move |key: Arc<(Arc<str>, u64)>, _val: Bytes, _cause| {
                let (ref sid, idx) = *key;
                let mut remove_bucket = false;
                if let Some(mut bucket) = sessions_for_evict.get_mut(sid.as_ref()) {
                    bucket.remove(&idx);
                    remove_bucket = bucket.is_empty();
                }
                if remove_bucket {
                    sessions_for_evict.remove_if(sid.as_ref(), |_, set| set.is_empty());
                }
            })
            .build();
        Self {
            max_bytes,
            cache: Some(cache),
            sessions,
        }
    }

    pub fn get(&self, sid: &str, block_idx: u64) -> Option<Bytes> {
        let cache = self.cache.as_ref()?;
        let sid_key = self
            .sessions
            .get(sid)
            .map(|entry| Arc::clone(entry.key()))
            .unwrap_or_else(|| Arc::from(sid));
        cache.get(&(sid_key, block_idx))
    }

    pub fn put(&self, sid: &str, block_idx: u64, data: Bytes) {
        let data_len = data.len();
        if self.max_bytes == 0 || data_len == 0 || data_len > self.max_bytes {
            return;
        }
        let Some(cache) = self.cache.as_ref() else {
            return;
        };
        let sid_key = if let Some(entry) = self.sessions.get(sid) {
            Arc::clone(entry.key())
        } else {
            Arc::from(sid)
        };
        let key = (Arc::clone(&sid_key), block_idx);
        if let Some(existing) = cache.get(&key) {
            if data_len < existing.len() {
                return;
            }
        }
        self.sessions
            .entry(sid_key)
            .or_default()
            .insert(block_idx);
        cache.insert(key, data);
    }

    pub fn evict_session(&self, sid: &str) {
        let Some(cache) = self.cache.as_ref() else {
            return;
        };
        if let Some((sid_key, blocks)) = self.sessions.remove(sid) {
            for idx in blocks {
                cache.invalidate(&(Arc::clone(&sid_key), idx));
            }
            cache.run_pending_tasks();
        }
    }

    #[cfg(test)]
    fn sync_pending(&self) {
        if let Some(cache) = self.cache.as_ref() {
            cache.run_pending_tasks();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn enforces_weighted_byte_capacity_and_retains_hot_blocks() {
        let cache = RingBlockCache::new(10);
        cache.put("s1", 0, Bytes::from_static(b"12345"));
        cache.put("s1", 1, Bytes::from_static(b"67890"));
        cache.sync_pending();
        // Repeatedly access block 0 so TinyLFU treats it as hot metadata.
        for _ in 0..4 {
            assert_eq!(cache.get("s1", 0).as_deref(), Some(&b"12345"[..]));
        }
        cache.sync_pending();
        cache.put("s1", 2, Bytes::from_static(b"abcde"));
        cache.sync_pending();
        let total_bytes: usize = [0u64, 1, 2]
            .iter()
            .filter_map(|&idx| cache.get("s1", idx))
            .map(|b| b.len())
            .sum();
        assert!(total_bytes <= 10, "cache exceeded byte capacity: {total_bytes}");
        assert_eq!(cache.get("s1", 0).as_deref(), Some(&b"12345"[..]));
    }

    #[test]
    fn ignores_shorter_overwrite_for_same_block() {
        let cache = RingBlockCache::new(32);
        cache.put("s1", 0, Bytes::from_static(b"12345"));
        cache.put("s1", 0, Bytes::from_static(b"ab"));
        cache.sync_pending();
        assert_eq!(cache.get("s1", 0).as_deref(), Some(&b"12345"[..]));
        cache.put("s1", 0, Bytes::from_static(b"abcdef"));
        cache.sync_pending();
        assert_eq!(cache.get("s1", 0).as_deref(), Some(&b"abcdef"[..]));
    }

    #[test]
    fn evict_session_clears_only_target_session() {
        let cache = RingBlockCache::new(32);
        cache.put("s1", 0, Bytes::from_static(b"aaaa"));
        cache.put("s2", 0, Bytes::from_static(b"bbbb"));
        cache.sync_pending();
        cache.evict_session("s1");
        cache.sync_pending();
        assert!(cache.get("s1", 0).is_none());
        assert_eq!(cache.get("s2", 0).as_deref(), Some(&b"bbbb"[..]));
        assert!(!cache.sessions.contains_key("s1"));
    }

    #[test]
    fn evicting_last_block_removes_empty_session_bucket() {
        let cache = RingBlockCache::new(5);
        cache.put("s1", 0, Bytes::from_static(b"12345"));
        cache.sync_pending();
        cache.put("s2", 0, Bytes::from_static(b"abcde"));
        cache.sync_pending();
        assert!(cache.get("s1", 0).is_none() || cache.get("s2", 0).is_none());
        assert!(cache.sessions.len() <= 1);
    }
}
