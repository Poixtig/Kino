// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::collections::VecDeque;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use bytes::Bytes;
use futures_util::StreamExt;
use reqwest::header::{HeaderMap, HeaderName, HeaderValue, ACCEPT_ENCODING, CONTENT_RANGE, CONTENT_TYPE, RANGE, USER_AGENT};
use reqwest::Client;
use tokio::sync::mpsc;
use tokio::task::JoinHandle;

use crate::ring_cache::RingBlockCache;
use crate::session::{StreamSession, UpstreamTarget, BLOCK_SIZE, HEDGE_MAX_WAIT_MS, HEDGE_TIMEOUT_MS};

const DEFAULT_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

/// Resolves immediately if the session is already cancelled, or as soon as `cancel_tx` signals true.
async fn wait_cancelled(rx: &mut tokio::sync::watch::Receiver<bool>) {
    if *rx.borrow() {
        return;
    }
    while rx.changed().await.is_ok() {
        if *rx.borrow() {
            return;
        }
    }
}

fn build_rustls_config() -> Option<rustls::ClientConfig> {
    let mut root_store = rustls::RootCertStore::empty();
    root_store.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    // ring is intentionally used for Android NDK cross-compile portability (no aws-lc-rs CMake/NASM dep).
    #[allow(deprecated)]
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .ok()
        .map(|builder| {
            builder
                .with_root_certificates(root_store)
                .with_no_client_auth()
        })
}

pub fn build_http_client() -> Result<Client, String> {
    let mut builder = Client::builder()
        .pool_max_idle_per_host(24)
        .pool_idle_timeout(Duration::from_secs(60))
        .connect_timeout(Duration::from_secs(10))
        .read_timeout(Duration::from_secs(30))
        .tcp_nodelay(true)
        .tcp_keepalive(Some(Duration::from_secs(30)))
        .http1_only();
    if let Some(tls_cfg) = build_rustls_config() {
        builder = builder.tls_backend_preconfigured(tls_cfg);
    }
    builder
        .build()
        .map_err(|e| format!("reqwest client build failed: {e}"))
}

fn build_headers(src: &std::collections::HashMap<String, String>, range: Option<&str>) -> HeaderMap {
    let mut map = HeaderMap::new();
    let mut has_ua = false;
    for (k, v) in src {
        if k.eq_ignore_ascii_case("range") || k.eq_ignore_ascii_case("host") || k.eq_ignore_ascii_case("accept-encoding") {
            continue;
        }
        if k.eq_ignore_ascii_case("user-agent") {
            has_ua = true;
        }
        if let (Ok(name), Ok(val)) = (HeaderName::from_bytes(k.as_bytes()), HeaderValue::from_str(v)) {
            map.insert(name, val);
        }
    }
    if !has_ua {
        map.insert(USER_AGENT, HeaderValue::from_static(DEFAULT_UA));
    }
    map.insert(ACCEPT_ENCODING, HeaderValue::from_static("identity"));
    if let Some(r) = range {
        if let Ok(val) = HeaderValue::from_str(r) {
            map.insert(RANGE, val);
        }
    }
    map
}

pub fn parse_content_range(header: &str) -> Option<(u64, u64, u64)> {
    let trimmed = header.trim();
    let prefix = trimmed.get(..6)?;
    if !prefix.eq_ignore_ascii_case("bytes ") {
        return None;
    }
    let stripped = trimmed.get(6..)?;
    let (span, total_str) = stripped.split_once('/')?;
    let total: u64 = total_str.trim().parse().ok()?;
    let (start_str, end_str) = span.split_once('-')?;
    let start: u64 = start_str.trim().parse().ok()?;
    let end: u64 = end_str.trim().parse().ok()?;
    if start <= end && end < total {
        Some((start, end, total))
    } else {
        None
    }
}

/// Cold probe with isolated upstream error handling, immediate cancellation,
/// and automatic proxy fallback before directVerified.
pub async fn probe_session(
    client: &Client,
    session: &Arc<StreamSession>,
    global_bytes: &Arc<AtomicU64>,
) -> Result<(u64, String, Option<Bytes>), String> {
    let existing_len = session.content_length.load(Ordering::Relaxed);
    if existing_len > 0 {
        let ct = session
            .content_type
            .lock()
            .map(|c| c.clone())
            .unwrap_or_else(|_| "application/octet-stream".to_string());
        return Ok((existing_len as u64, ct, None));
    }

    let mut cancel_rx = session.cancel_rx.clone();
    for attempt in 0..2 {
        if session.is_cancelled() {
            return Err("session cancelled".to_string());
        }
        let target = session.current_target();
        let headers = build_headers(&target.headers, Some("bytes=0-65535"));
        let t0 = Instant::now();
        let resp_res = tokio::select! {
            biased;
            _ = wait_cancelled(&mut cancel_rx) => {
                return Err("session cancelled".to_string());
            }
            res = client.get(&target.url).headers(headers).send() => res,
        };
        match resp_res {
            Ok(resp) => {
                let status = resp.status().as_u16();
                session
                    .last_ttfb_ms
                    .store(t0.elapsed().as_millis().max(1) as u64, Ordering::Relaxed);
                if status == 206 || status == 200 {
                    let final_url = resp.url().as_str().to_string();
                    let ct = resp
                        .headers()
                        .get(CONTENT_TYPE)
                        .and_then(|v| v.to_str().ok())
                        .unwrap_or("application/octet-stream")
                        .to_string();
                    let (cr_start, total_len) = if status == 206 {
                        let parsed = resp
                            .headers()
                            .get(CONTENT_RANGE)
                            .and_then(|v| v.to_str().ok())
                            .and_then(parse_content_range);
                        match parsed {
                            Some((start, _end, total)) if start == 0 => (start, Some(total)),
                            Some(_) => {
                                if attempt == 0 && session.try_switch_to_fallback() {
                                    continue;
                                }
                                return Err("probe unexpected non-zero Content-Range start".to_string());
                            }
                            None => (0, None),
                        }
                    } else {
                        (0, resp.content_length())
                    };
                    let Some(total) = total_len.filter(|&n| n > 0 && n <= i64::MAX as u64) else {
                        if attempt == 0 && session.try_switch_to_fallback() {
                            continue;
                        }
                        return Err(format!("probe missing or invalid content length (HTTP {status})"));
                    };
                    let _ = cr_start;
                    session.mark_direct_verified(Some(&final_url));
                    session.content_length.store(total as i64, Ordering::SeqCst);
                    if let Ok(mut g) = session.content_type.lock() {
                        *g = ct.clone();
                    }
                    // Consume small 64 KiB cold probe cleanly with a strict cap to prevent OOM if upstream ignores Range.
                    const MAX_PROBE_BYTES: usize = 128 * 1024;
                    let first_chunk = if status == 206 {
                        let mut stream = resp.bytes_stream();
                        let mut buf = Vec::with_capacity(64 * 1024);
                        let mut overflowed = false;
                        let mut cancelled = false;
                        loop {
                            let next_item = tokio::select! {
                                biased;
                                _ = wait_cancelled(&mut cancel_rx) => {
                                    cancelled = true;
                                    break;
                                }
                                item = stream.next() => item,
                            };
                            match next_item {
                                Some(Ok(chunk)) => {
                                    if buf.len().saturating_add(chunk.len()) > MAX_PROBE_BYTES {
                                        overflowed = true;
                                        break;
                                    }
                                    buf.extend_from_slice(&chunk);
                                }
                                Some(Err(_)) | None => break,
                            }
                        }
                        if cancelled {
                            return Err("session cancelled".to_string());
                        }
                        if !overflowed && !buf.is_empty() {
                            let n = buf.len() as u64;
                            session.upstream_bytes.fetch_add(n, Ordering::Relaxed);
                            global_bytes.fetch_add(n, Ordering::Relaxed);
                            Some(Bytes::from(buf))
                        } else {
                            None
                        }
                    } else {
                        None
                    };
                    return Ok((total, ct, first_chunk));
                } else if attempt == 0 && session.try_switch_to_fallback() {
                    continue;
                } else {
                    return Err(format!("probe upstream HTTP {status}"));
                }
            }
            Err(err) => {
                if attempt == 0 && session.try_switch_to_fallback() {
                    continue;
                }
                return Err(format!("probe upstream error: {err}"));
            }
        }
    }
    Err("probe exhausted".to_string())
}

/// Single-flight 302 redirect resolver with dynamic TTL reuse.
/// Ensures concurrent sliding-window lanes coalesce onto a single 302 probe whenever the cached
/// CDN URL is absent, TTL-expired, or invalidated after an upstream 401/403/410.
async fn ensure_resolved_target(
    client: &Client,
    session: &Arc<StreamSession>,
    cancel_rx: &mut tokio::sync::watch::Receiver<bool>,
) -> Option<UpstreamTarget> {
    if session.has_fresh_resolved_url() || session.fallback_active.load(Ordering::Relaxed) {
        return Some(session.current_target());
    }
    let _guard = tokio::select! {
        biased;
        _ = wait_cancelled(cancel_rx) => return None,
        g = session.resolve_lock.lock() => g,
    };
    if session.is_cancelled() {
        return None;
    }
    if session.has_fresh_resolved_url() || session.fallback_active.load(Ordering::Relaxed) {
        return Some(session.current_target());
    }
    for hop in 0..2 {
        let base_target = session.current_target();
        let headers = build_headers(&base_target.headers, Some("bytes=0-0"));
        let resp_res = tokio::select! {
            biased;
            _ = wait_cancelled(cancel_rx) => return None,
            res = client.get(&base_target.url).headers(headers).send() => res,
        };
        if let Ok(resp) = resp_res {
            let status = resp.status().as_u16();
            if status == 206 || status == 200 {
                session.update_resolved_url(resp.url().as_str());
                break;
            }
            if (status == 401 || status == 403 || status == 410)
                && hop == 0
                && session.try_switch_to_fallback_on_expiry()
            {
                continue;
            }
        }
        break;
    }
    Some(session.current_target())
}

/// Spawns a non-blocking single-flight background refresh when the cached 302 CDN URL enters its
/// proactive renewal window (<= 25s remaining), preventing mid-stream 403 stalls.
fn maybe_spawn_proactive_refresh(client: &Client, session: &Arc<StreamSession>) {
    if session.is_cancelled()
        || session.fallback_active.load(Ordering::Relaxed)
        || !session.resolved_url_needs_proactive_refresh()
    {
        return;
    }
    let client_c = client.clone();
    let session_c = session.clone();
    tokio::spawn(async move {
        let Ok(_guard) = session_c.resolve_lock.try_lock() else {
            return;
        };
        if session_c.is_cancelled() || !session_c.resolved_url_needs_proactive_refresh() {
            return;
        }
        let mut cancel_rx = session_c.cancel_rx.clone();
        // Query the origin URL (not the expiring cached redirect) to mint a fresh 302 target.
        let origin_target = session_c
            .target
            .lock()
            .map(|t| t.clone())
            .unwrap_or_else(|_| session_c.current_target());
        let headers = build_headers(&origin_target.headers, Some("bytes=0-0"));
        let resp_res = tokio::select! {
            biased;
            _ = wait_cancelled(&mut cancel_rx) => return,
            res = client_c.get(&origin_target.url).headers(headers).send() => res,
        };
        if let Ok(resp) = resp_res {
            let status = resp.status().as_u16();
            if status == 206 || status == 200 {
                session_c.update_resolved_url(resp.url().as_str());
            } else if status == 401 || status == 403 || status == 410 {
                let _ = session_c.try_switch_to_fallback_on_expiry();
            }
        }
    });
}

async fn fetch_slice_once(
    client: Client,
    session: Arc<StreamSession>,
    global_bytes: Arc<AtomicU64>,
    start: u64,
    len: usize,
) -> Option<Bytes> {
    if session.is_cancelled() || len == 0 {
        return None;
    }
    let mut buf = Vec::with_capacity(len);
    let mut cancel_rx = session.cancel_rx.clone();
    let mut sub_requests = 0u8;
    while buf.len() < len && !session.is_cancelled() && sub_requests < 8 {
        sub_requests += 1;
        let cur_start = start + (buf.len() as u64);
        let end = start + (len as u64) - 1;
        let Some(target) = ensure_resolved_target(&client, &session, &mut cancel_rx).await else {
            return None;
        };
        let used_cached_redirect = session.has_fresh_resolved_url();
        let range_val = format!("bytes={cur_start}-{end}");
        let headers = build_headers(&target.headers, Some(&range_val));
        let t0 = Instant::now();
        let resp = tokio::select! {
            biased;
            _ = wait_cancelled(&mut cancel_rx) => {
                return None;
            }
            res = client.get(&target.url).headers(headers).send() => {
                match res {
                    Ok(r) => r,
                    Err(_) => return None,
                }
            }
        };
        session
            .last_ttfb_ms
            .store(t0.elapsed().as_millis().max(1) as u64, Ordering::Relaxed);
        let code = resp.status().as_u16();
        if code == 429 || code == 503 {
            session.record_retry();
            return None;
        }
        if code == 401 || code == 403 || code == 404 || code == 410 {
            session.record_retry();
            session.invalidate_resolved_url();
            if !used_cached_redirect && (code == 401 || code == 403 || code == 410) {
                let _ = session.try_switch_to_fallback_on_expiry();
            }
            return None;
        }
        if code != 206 && !(code == 200 && cur_start == 0) {
            return None;
        }
        if code == 206 {
            let valid_cr = resp
                .headers()
                .get(CONTENT_RANGE)
                .and_then(|v| v.to_str().ok())
                .and_then(parse_content_range)
                .map(|(cr_start, cr_end, _)| cr_start == cur_start && cr_end >= cur_start)
                .unwrap_or(false);
            if !valid_cr {
                return None;
            }
        }
        if !session.direct_verified.load(Ordering::Relaxed) {
            session.mark_direct_verified(Some(resp.url().as_str()));
        } else if !session.has_fresh_resolved_url() {
            session.update_resolved_url(resp.url().as_str());
        } else {
            maybe_spawn_proactive_refresh(&client, &session);
        }
        let before = buf.len();
        let mut stream = resp.bytes_stream();
        loop {
            tokio::select! {
                biased;
                _ = wait_cancelled(&mut cancel_rx) => {
                    return None;
                }
                chunk = stream.next() => {
                    match chunk {
                        Some(Ok(c)) => {
                            let n = c.len() as u64;
                            session.upstream_bytes.fetch_add(n, Ordering::Relaxed);
                            global_bytes.fetch_add(n, Ordering::Relaxed);
                            buf.extend_from_slice(&c);
                            if buf.len() >= len {
                                buf.truncate(len);
                                break;
                            }
                        }
                        Some(Err(_)) => return None,
                        None => break,
                    }
                }
            }
        }
        if buf.len() == before {
            break;
        }
    }
    if buf.is_empty() {
        return None;
    }
    if buf.len() < len {
        let total = session.content_length.load(Ordering::Relaxed);
        let reached_eof = total > 0 && start.saturating_add(buf.len() as u64) >= (total as u64);
        if !reached_eof {
            return None;
        }
    }
    Some(Bytes::from(buf))
}

async fn fetch_slice_with_retry(
    client: Client,
    session: Arc<StreamSession>,
    global_bytes: Arc<AtomicU64>,
    start: u64,
    len: usize,
) -> Option<Bytes> {
    let mut cancel_rx = session.cancel_rx.clone();
    for attempt in 0..4u32 {
        if session.is_cancelled() {
            return None;
        }
        if let Some(data) =
            fetch_slice_once(client.clone(), session.clone(), global_bytes.clone(), start, len)
                .await
        {
            let total = session.content_length.load(Ordering::Relaxed);
            let eof_tail =
                total > 0 && start.saturating_add(data.len() as u64) >= (total as u64);
            if data.len() == len || eof_tail {
                return Some(data);
            }
        }
        if attempt < 3 {
            session.record_retry();
            if attempt >= 1 {
                session.invalidate_resolved_url();
            }
            let backoff_ms = 250u64 << attempt.min(2);
            tokio::select! {
                biased;
                _ = wait_cancelled(&mut cancel_rx) => {
                    return None;
                }
                _ = tokio::time::sleep(Duration::from_millis(backoff_ms)) => {}
            }
        }
    }
    None
}

struct InflightSlice {
    start: u64,
    len: usize,
    started_at: Instant,
    handle: JoinHandle<Option<Bytes>>,
}

impl Drop for InflightSlice {
    fn drop(&mut self) {
        self.handle.abort();
    }
}

struct AbortGuard<T>(JoinHandle<T>);

impl<T> Drop for AbortGuard<T> {
    fn drop(&mut self) {
        self.0.abort();
    }
}

/// Continuous zero-barrier sliding-window fetcher with 1.2s head-of-line hedged request
/// and bounded zero-GC ring cache.
pub fn spawn_sliding_stream(
    client: Client,
    session: Arc<StreamSession>,
    cache: Arc<RingBlockCache>,
    global_bytes: Arc<AtomicU64>,
    start_pos: u64,
    end_pos: u64,
    initial_probe: Option<Bytes>,
) -> mpsc::Receiver<Result<Bytes, String>> {
    let channel_cap = if session.is_32bit { 24 } else { 36 };
    let (tx, rx) = mpsc::channel::<Result<Bytes, String>>(channel_cap);
    tokio::spawn(async move {
        let mut pos = start_pos;

        // Serve cold 64 KiB probe immediately if aligned at offset 0.
        if pos == 0 {
            if let Some(first) = initial_probe {
                let take = end_pos.saturating_sub(pos).saturating_add(1).min(first.len() as u64) as usize;
                if take > 0 {
                    if tx.send(Ok(first.slice(0..take))).await.is_err() {
                        return;
                    }
                    pos += take as u64;
                }
            }
        }

        let mut inflight: VecDeque<InflightSlice> = VecDeque::with_capacity(16);
        let mut next_launch = pos;
        let mut cancel_rx = session.cancel_rx.clone();

        while pos <= end_pos && !session.is_cancelled() {
            // Backpressure-aware pacing: wait for downstream channel capacity BEFORE
            // launching more upstream slices so ExoPlayer loadPaused=true never leaves
            // upstream HTTP connections sitting idle until read_timeout -> early EOF.
            // Drop the temporary reserve permit immediately so all 4 channel slots stay
            // available during await_with_hedge (this task is the sole producer on `tx`).
            if tx.capacity() == 0 {
                tokio::select! {
                    biased;
                    _ = wait_cancelled(&mut cancel_rx) => {
                        break;
                    }
                    res = tx.clone().reserve_owned() => {
                        if res.is_err() {
                            break;
                        }
                    }
                }
            }
            // Fast path: check in-memory ring cache for aligned block hits.
            let block_idx = pos / BLOCK_SIZE;
            let off_in_block = (pos % BLOCK_SIZE) as usize;
            if inflight.is_empty() {
                if let Some(cached) = cache.get(&session.sid, block_idx) {
                    if off_in_block < cached.len() {
                        session.cache_hits.fetch_add(1, Ordering::Relaxed);
                        let avail = cached.len() - off_in_block;
                        let take = (avail as u64).min(end_pos.saturating_sub(pos).saturating_add(1)) as usize;
                        if tx.send(Ok(cached.slice(off_in_block..off_in_block + take))).await.is_err() {
                            break;
                        }
                        pos += take as u64;
                        next_launch = pos;
                        continue;
                    }
                }
            }

            let target_lanes = session.effective_lanes();
            let steady_slice = session.effective_slice_bytes() as u64;

            while inflight.len() < target_lanes && next_launch <= end_pos {
                let slice_start = next_launch;
                let rem = end_pos.saturating_sub(slice_start).saturating_add(1);
                // Use a fast 1 MiB first window (first 2 MiB of every new range/seek) to cut
                // head-of-line latency after seek, then ramp to steady_slice (2 MiB on UHD ISO).
                let target_slice = if slice_start == start_pos {
                    steady_slice.min(BLOCK_SIZE)
                } else {
                    steady_slice
                };
                // Align to BLOCK_SIZE boundary for both 1 MiB and 2 MiB slices so ring cache hits on 64-bit streams.
                let dist_to_align = BLOCK_SIZE - (slice_start % BLOCK_SIZE);
                let ideal = if target_slice >= BLOCK_SIZE && dist_to_align < BLOCK_SIZE {
                    dist_to_align
                } else {
                    target_slice
                };
                // Check 1 MiB ring cache at BLOCK_SIZE granularity BEFORE advancing next_launch,
                // so 2 MiB / 4 MiB UHD streams still get instant 0ms hits on short seeks and re-reads.
                let cached_hit = if slice_start % BLOCK_SIZE == 0 {
                    cache
                        .get(&session.sid, slice_start / BLOCK_SIZE)
                        .map(|b| {
                            let take = (b.len() as u64).min(rem) as usize;
                            b.slice(0..take)
                        })
                        .filter(|b| !b.is_empty())
                } else {
                    None
                };
                let (slice_len, handle) = if let Some(hit) = cached_hit {
                    let hit_len = hit.len();
                    session.cache_hits.fetch_add(1, Ordering::Relaxed);
                    (hit_len, tokio::spawn(async move { Some(hit) }))
                } else {
                    let req_len = ideal.min(rem) as usize;
                    session.cache_misses.fetch_add(1, Ordering::Relaxed);
                    let c = client.clone();
                    let s = session.clone();
                    let gb = global_bytes.clone();
                    let h = tokio::spawn(async move {
                        fetch_slice_with_retry(c, s, gb, slice_start, req_len).await
                    });
                    (req_len, h)
                };
                next_launch += slice_len as u64;
                inflight.push_back(InflightSlice {
                    start: slice_start,
                    len: slice_len,
                    started_at: Instant::now(),
                    handle,
                });
            }

            let Some(head) = inflight.pop_front() else {
                break;
            };
            let expected_len = head.len as u64;

            let data = tokio::select! {
                biased;
                _ = wait_cancelled(&mut cancel_rx) => {
                    break;
                }
                _ = tx.closed() => {
                    break;
                }
                res = await_with_hedge(&client, &session, &global_bytes, head) => res,
            };
            match data {
                Some(bytes) if !bytes.is_empty() => {
                    let chunk_len = bytes.len() as u64;
                    let known_len = session.content_length.load(Ordering::Relaxed);
                    let reached_eof = known_len > 0 && pos.saturating_add(chunk_len) >= known_len as u64;
                    let is_range_end = pos.saturating_add(chunk_len) > end_pos;
                    if chunk_len < expected_len && !is_range_end && !reached_eof {
                        let _ = tx.send(Err(format!(
                            "rust short slice at offset {pos}: got {chunk_len}, expected {expected_len}"
                        ))).await;
                        break;
                    }
                    if pos % BLOCK_SIZE == 0 {
                        let mut off = 0usize;
                        let mut blk = pos / BLOCK_SIZE;
                        while off < bytes.len() {
                            let rem = bytes.len() - off;
                            let step = rem.min(BLOCK_SIZE as usize);
                            if step == BLOCK_SIZE as usize || (reached_eof && off + step == bytes.len()) {
                                cache.put(&session.sid, blk, bytes.slice(off..off + step));
                            }
                            off += step;
                            blk += 1;
                        }
                    }
                    session.rate_window.record(session.upstream_bytes.load(Ordering::Relaxed));
                    session.record_clean_slice();
                    let _ = session.maybe_rotate_cdn_node_on_deficit();
                    if tx.send(Ok(bytes)).await.is_err() {
                        break;
                    }
                    pos += chunk_len;
                }
                _ => {
                    let _ = tx.send(Err(format!("rust slice failed at offset {pos}"))).await;
                    break;
                }
            }
        }

        for item in inflight {
            item.handle.abort();
        }
    });
    rx
}

async fn await_with_hedge(
    client: &Client,
    session: &Arc<StreamSession>,
    global_bytes: &Arc<AtomicU64>,
    mut head: InflightSlice,
) -> Option<Bytes> {
    if session.fallback_active.load(Ordering::Relaxed) {
        return (&mut head.handle).await.ok().flatten();
    }

    // Elapsed-aware head-of-line tail hedging: subtract time the slice has ALREADY spent
    // in flight behind earlier slices so stragglers never stall the entire 16-lane pipeline.
    let (min_hedge_ms, max_hedge_ms) = if head.len > (2 * BLOCK_SIZE as usize) {
        (2_400u64, 4_200u64)
    } else if head.len > (BLOCK_SIZE as usize) {
        (1_200u64, 2_200u64)
    } else {
        (HEDGE_TIMEOUT_MS.min(900), 1_600u64)
    };
    let target_hedge_ms = if session.delivered_slices.load(Ordering::Relaxed) >= 2 {
        let ttfb = session.last_ttfb_ms.load(Ordering::Relaxed);
        if ttfb > 0 {
            ttfb.saturating_mul(3).clamp(min_hedge_ms, max_hedge_ms)
        } else {
            min_hedge_ms
        }
    } else {
        min_hedge_ms
    };
    let already_elapsed_ms = head.started_at.elapsed().as_millis() as u64;
    let remaining_hedge_ms = target_hedge_ms.saturating_sub(already_elapsed_ms).max(250);
    match tokio::time::timeout(Duration::from_millis(remaining_hedge_ms), &mut head.handle).await {
        Ok(res) => res.ok().flatten(),
        Err(_) => {
            if session.is_cancelled() {
                head.handle.abort();
                return None;
            }
            let mut hedge = AbortGuard(tokio::spawn(fetch_slice_once(
                client.clone(),
                session.clone(),
                global_bytes.clone(),
                head.start,
                head.len,
            )));
            let race = tokio::time::timeout(Duration::from_millis(HEDGE_MAX_WAIT_MS), async {
                tokio::select! {
                    p = &mut head.handle => {
                        match p.ok().flatten() {
                            Some(b) if !b.is_empty() => {
                                hedge.0.abort();
                                Some(b)
                            }
                            _ => (&mut hedge.0).await.ok().flatten(),
                        }
                    }
                    h = &mut hedge.0 => {
                        match h.ok().flatten() {
                            Some(b) if !b.is_empty() => {
                                head.handle.abort();
                                Some(b)
                            }
                            _ => (&mut head.handle).await.ok().flatten(),
                        }
                    }
                }
            })
            .await;

            match race {
                Ok(Some(b)) if !b.is_empty() => Some(b),
                _ => {
                    head.handle.abort();
                    hedge.0.abort();
                    None
                }
            }
        }
    }
}
