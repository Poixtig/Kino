// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::Serialize;

pub const BLOCK_SIZE: u64 = 1024 * 1024;
pub const HIGH_BITRATE_FILE_BYTES: u64 = 12 * 1024 * 1024 * 1024;
pub const HIGH_BITRATE_BPS: u64 = 25_000_000;
pub const ULTRA_HIGH_BITRATE_FILE_BYTES: u64 = 40 * 1024 * 1024 * 1024;
pub const ULTRA_HIGH_BITRATE_BPS: u64 = 40_000_000;
pub const HEDGE_TIMEOUT_MS: u64 = 1_200;
pub const HEDGE_MAX_WAIT_MS: u64 = 12_000;
pub const DEFAULT_RESOLVED_URL_TTL_SECS: u64 = 180;
pub const MIN_RESOLVED_URL_TTL_SECS: u64 = 15;
pub const MAX_RESOLVED_URL_TTL_SECS: u64 = 900;
const EXPIRY_SAFETY_MARGIN_SECS: u64 = 30;

#[derive(Clone, Debug)]
pub struct ResolvedDirectUrl {
    pub url: String,
    pub expires_at: Instant,
}

#[derive(Clone, Debug)]
pub struct UpstreamTarget {
    pub url: String,
    pub headers: HashMap<String, String>,
}

pub struct RateWindow {
    samples: Mutex<VecDeque<(Instant, u64)>>,
}

impl RateWindow {
    pub fn new() -> Self {
        Self {
            samples: Mutex::new(VecDeque::with_capacity(16)),
        }
    }

    pub fn record(&self, total_bytes: u64) {
        const MAX_RATE_SAMPLES: usize = 256;
        let now = Instant::now();
        if let Ok(mut q) = self.samples.lock() {
            q.push_back((now, total_bytes));
            while q.len() > MAX_RATE_SAMPLES {
                q.pop_front();
            }
            while q.len() > 2 {
                if let Some((t0, _)) = q.front() {
                    if now.duration_since(*t0).as_millis() > 5_000 {
                        q.pop_front();
                        continue;
                    }
                }
                break;
            }
        }
    }

    pub fn bytes_per_sec(&self, current_total: u64) -> u64 {
        self.record(current_total);
        if let Ok(q) = self.samples.lock() {
            let (Some((t0, b0)), Some((t1, b1))) = (q.front(), q.back()) else {
                return 0;
            };
            let dt_ms = t1.duration_since(*t0).as_millis() as u64;
            if dt_ms < 500 {
                return 0;
            }
            let delta = b1.saturating_sub(*b0);
            (delta.saturating_mul(1_000)) / dt_ms
        } else {
            0
        }
    }
}

pub struct StreamSession {
    pub sid: String,
    pub provider: String,
    pub target: Mutex<UpstreamTarget>,
    pub resolved_url: Mutex<Option<ResolvedDirectUrl>>,
    pub resolve_lock: tokio::sync::Mutex<()>,
    pub fallback: Mutex<Option<UpstreamTarget>>,
    pub fallback_active: AtomicBool,
    pub direct_verified: AtomicBool,
    pub cancelled: AtomicBool,
    pub is_32bit: bool,
    pub bitrate_bps: AtomicU64,
    pub content_length: AtomicI64,
    pub content_type: Mutex<String>,
    pub resolved_host: Mutex<String>,
    pub delivered_slices: AtomicUsize,
    pub upstream_bytes: AtomicU64,
    pub last_ttfb_ms: AtomicU64,
    pub retries: AtomicU32,
    pub active_retry_penalty: AtomicU32,
    pub clean_slices_streak: AtomicU32,
    pub healthy_surplus_streak: AtomicU32,
    pub deficit_streak: AtomicU32,
    pub last_node_rotate_epoch_secs: AtomicU64,
    pub cache_hits: AtomicU32,
    pub cache_misses: AtomicU32,
    pub rate_window: RateWindow,
    pub cancel_tx: tokio::sync::watch::Sender<bool>,
    pub cancel_rx: tokio::sync::watch::Receiver<bool>,
}

impl StreamSession {
    pub fn new(
        sid: String,
        url: String,
        headers: HashMap<String, String>,
        fallback_url: Option<String>,
        fallback_headers: HashMap<String, String>,
        bitrate_bps: u64,
        is_32bit: bool,
    ) -> Arc<Self> {
        let provider = detect_provider(&url);
        let host = extract_host(&url);
        let fallback = fallback_url.filter(|u| !u.is_empty()).map(|u| UpstreamTarget {
            url: u,
            headers: fallback_headers,
        });
        let (cancel_tx, cancel_rx) = tokio::sync::watch::channel(false);
        Arc::new(Self {
            sid,
            provider,
            target: Mutex::new(UpstreamTarget { url, headers }),
            resolved_url: Mutex::new(None),
            resolve_lock: tokio::sync::Mutex::new(()),
            fallback: Mutex::new(fallback),
            fallback_active: AtomicBool::new(false),
            direct_verified: AtomicBool::new(false),
            cancelled: AtomicBool::new(false),
            is_32bit,
            bitrate_bps: AtomicU64::new(bitrate_bps),
            content_length: AtomicI64::new(-1),
            content_type: Mutex::new("application/octet-stream".to_string()),
            resolved_host: Mutex::new(host),
            delivered_slices: AtomicUsize::new(0),
            upstream_bytes: AtomicU64::new(0),
            last_ttfb_ms: AtomicU64::new(0),
            retries: AtomicU32::new(0),
            active_retry_penalty: AtomicU32::new(0),
            clean_slices_streak: AtomicU32::new(0),
            healthy_surplus_streak: AtomicU32::new(0),
            deficit_streak: AtomicU32::new(0),
            last_node_rotate_epoch_secs: AtomicU64::new(0),
            cache_hits: AtomicU32::new(0),
            cache_misses: AtomicU32::new(0),
            rate_window: RateWindow::new(),
            cancel_tx,
            cancel_rx,
        })
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        let _ = self.cancel_tx.send(true);
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Relaxed)
    }

    pub fn current_target(&self) -> UpstreamTarget {
        let mut base = self
            .target
            .lock()
            .map(|t| t.clone())
            .unwrap_or_else(|_| UpstreamTarget {
                url: String::new(),
                headers: HashMap::new(),
            });
        let now = Instant::now();
        if let Ok(mut ru) = self.resolved_url.lock() {
            if let Some(ref entry) = *ru {
                if now < entry.expires_at {
                    let orig_origin = extract_origin(&base.url);
                    let direct_origin = extract_origin(&entry.url);
                    if !orig_origin.is_empty()
                        && !direct_origin.is_empty()
                        && orig_origin != direct_origin
                    {
                        base.headers.retain(|k, _| {
                            !k.eq_ignore_ascii_case("cookie")
                                && !k.eq_ignore_ascii_case("cookie2")
                                && !k.eq_ignore_ascii_case("authorization")
                                && !k.eq_ignore_ascii_case("proxy-authorization")
                                && !k.eq_ignore_ascii_case("referer")
                                && !k.eq_ignore_ascii_case("x-emby-token")
                                && !k.eq_ignore_ascii_case("x-api-key")
                                && !k.eq_ignore_ascii_case("x-plex-token")
                        });
                    }
                    base.url = entry.url.clone();
                } else {
                    *ru = None;
                }
            }
        }
        base
    }

    pub fn has_fresh_resolved_url(&self) -> bool {
        let now = Instant::now();
        self.resolved_url
            .lock()
            .ok()
            .and_then(|g| g.as_ref().map(|e| now < e.expires_at))
            .unwrap_or(false)
    }

    /// Returns true when the cached 302 CDN URL is still valid but within the proactive
    /// renewal window (<= 25s remaining), allowing background single-flight refresh before 403.
    pub fn resolved_url_needs_proactive_refresh(&self) -> bool {
        let now = Instant::now();
        self.resolved_url
            .lock()
            .ok()
            .and_then(|g| {
                g.as_ref().map(|e| {
                    e.expires_at
                        .checked_duration_since(now)
                        .map(|rem| rem <= Duration::from_secs(25))
                        .unwrap_or(true)
                })
            })
            .unwrap_or(false)
    }

    pub fn invalidate_resolved_url(&self) {
        if let Ok(mut ru) = self.resolved_url.lock() {
            *ru = None;
        }
    }

    pub fn update_resolved_url(&self, final_url: &str) {
        let h = extract_host(final_url);
        if h.is_empty() {
            return;
        }
        if let Ok(mut host) = self.resolved_host.lock() {
            *host = h.clone();
        }
        if !is_loopback_host(&h) {
            let now_unix = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(0);
            let ttl = compute_resolved_url_ttl(final_url, now_unix);
            if let Ok(mut ru) = self.resolved_url.lock() {
                *ru = Some(ResolvedDirectUrl {
                    url: final_url.to_string(),
                    expires_at: Instant::now() + ttl,
                });
            }
        }
    }

    /// Marks the direct CDN target verified while RETAINING any proxy/re-signer fallback so
    /// mid-playback signed URL expiry (HTTP 401/403/410) can seamlessly cut over without stalling.
    pub fn mark_direct_verified(&self, final_url: Option<&str>) {
        self.direct_verified.store(true, Ordering::SeqCst);
        if let Some(u) = final_url {
            self.update_resolved_url(u);
        }
    }

    pub fn try_switch_to_fallback(&self) -> bool {
        if self.direct_verified.load(Ordering::SeqCst) {
            return false;
        }
        self.switch_to_fallback_inner()
    }

    /// Switches to the preserved fallback/re-signer URL even after `direct_verified` when the
    /// direct signed CDN URL expires mid-playback (HTTP 401/403/410).
    pub fn try_switch_to_fallback_on_expiry(&self) -> bool {
        if self.fallback_active.load(Ordering::SeqCst) {
            return false;
        }
        self.switch_to_fallback_inner()
    }

    fn switch_to_fallback_inner(&self) -> bool {
        let fb = match self.fallback.lock() {
            Ok(mut guard) => guard.take(),
            Err(_) => None,
        };
        if let Some(next_target) = fb {
            self.invalidate_resolved_url();
            let h = extract_host(&next_target.url);
            if let Ok(mut t) = self.target.lock() {
                *t = next_target;
            }
            if !h.is_empty() {
                if let Ok(mut host) = self.resolved_host.lock() {
                    *host = h;
                }
            }
            self.fallback_active.store(true, Ordering::SeqCst);
            return true;
        }
        false
    }

    /// Records an upstream retry/throttle event and bumps the decaying AIMD penalty.
    pub fn record_retry(&self) {
        self.retries.fetch_add(1, Ordering::Relaxed);
        self.clean_slices_streak.store(0, Ordering::Relaxed);
        let _ = self.active_retry_penalty.fetch_update(
            Ordering::Relaxed,
            Ordering::Relaxed,
            |cur| Some(cur.saturating_add(1).min(6)),
        );
    }

    /// Records a clean slice delivery, decays AIMD retry penalty every 16 healthy slices,
    /// and updates hysteresis streaks for 4 MiB chunk stability and sustained-deficit CDN rotation.
    pub fn record_clean_slice(&self) {
        self.delivered_slices.fetch_add(1, Ordering::Relaxed);
        let streak = self.clean_slices_streak.fetch_add(1, Ordering::Relaxed) + 1;
        if streak >= 16 {
            self.clean_slices_streak.store(0, Ordering::Relaxed);
            let _ = self.active_retry_penalty.fetch_update(
                Ordering::Relaxed,
                Ordering::Relaxed,
                |cur| if cur > 0 { Some(cur - 1) } else { None },
            );
        }
        let br = self.bitrate_bps.load(Ordering::Relaxed);
        if br > 0 {
            let live_bps = self
                .rate_window
                .bytes_per_sec(self.upstream_bytes.load(Ordering::Relaxed))
                .saturating_mul(8);
            if live_bps > 0 {
                if live_bps >= br.saturating_mul(5) / 4 {
                    let _ = self.healthy_surplus_streak.fetch_update(
                        Ordering::Relaxed,
                        Ordering::Relaxed,
                        |cur| Some(cur.saturating_add(1).min(16)),
                    );
                    self.deficit_streak.store(0, Ordering::Relaxed);
                } else if live_bps < br.saturating_mul(85) / 100 {
                    self.healthy_surplus_streak.store(0, Ordering::Relaxed);
                    let _ = self.deficit_streak.fetch_update(
                        Ordering::Relaxed,
                        Ordering::Relaxed,
                        |cur| Some(cur.saturating_add(1).min(32)),
                    );
                } else {
                    self.healthy_surplus_streak.store(0, Ordering::Relaxed);
                    let _ = self.deficit_streak.fetch_update(
                        Ordering::Relaxed,
                        Ordering::Relaxed,
                        |cur| if cur > 0 { Some(cur - 1) } else { None },
                    );
                }
            }
        }
    }

    /// On sustained throughput deficit (< 0.85x bitrate for >= 10 slices), invalidates the cached
    /// 302 CDN URL at most once every 60 seconds to rotate off a throttled edge node.
    pub fn maybe_rotate_cdn_node_on_deficit(&self) -> bool {
        if self.fallback_active.load(Ordering::Relaxed)
            || self.deficit_streak.load(Ordering::Relaxed) < 10
        {
            return false;
        }
        let now_secs = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let prev = self.last_node_rotate_epoch_secs.load(Ordering::Relaxed);
        if prev > 0 && now_secs.saturating_sub(prev) < 60 {
            return false;
        }
        if self
            .last_node_rotate_epoch_secs
            .compare_exchange(prev, now_secs, Ordering::SeqCst, Ordering::Relaxed)
            .is_ok()
        {
            self.deficit_streak.store(0, Ordering::Relaxed);
            self.invalidate_resolved_url();
            true
        } else {
            false
        }
    }

    pub fn effective_slice_bytes(&self) -> usize {
        if self.fallback_active.load(Ordering::Relaxed) {
            return 1024 * 1024;
        }
        let len = self.content_length.load(Ordering::Relaxed).max(0) as u64;
        let br = self.bitrate_bps.load(Ordering::Relaxed);
        let ultra_high_bitrate = len >= ULTRA_HIGH_BITRATE_FILE_BYTES || br >= ULTRA_HIGH_BITRATE_BPS;
        let penalty = self.active_retry_penalty.load(Ordering::Relaxed);
        // rclone-style fixed chunk sizing: keep UHD/high-bitrate streams locked at 2 MiB
        // (never escalating to 4 MiB, which triples CDN TTFB and causes 2048K<->4096K HoL stalls),
        // dropping cleanly to 1 MiB only under sustained retry pressure.
        if penalty >= 2 {
            1024 * 1024
        } else if ultra_high_bitrate || (!self.is_32bit && (len >= HIGH_BITRATE_FILE_BYTES || br >= HIGH_BITRATE_BPS)) {
            2 * 1024 * 1024
        } else {
            1024 * 1024
        }
    }

    pub fn effective_lanes(&self) -> usize {
        if self.fallback_active.load(Ordering::Relaxed) {
            return 2;
        }
        const GIB: u64 = 1024 * 1024 * 1024;
        let len = self.content_length.load(Ordering::Relaxed).max(0) as u64;
        let br = self.bitrate_bps.load(Ordering::Relaxed);
        let penalty = self.active_retry_penalty.load(Ordering::Relaxed);
        let delivered = self.delivered_slices.load(Ordering::Relaxed);

        // 1. Smart 6-tier baseline by file size (takes higher of size tier and bitrate tier)
        let size_lanes: usize = if len == 0 {
            6
        } else if len < 2 * GIB {
            4
        } else if len < 8 * GIB {
            6
        } else if len < 20 * GIB {
            8
        } else if len < 40 * GIB {
            10
        } else if len < 60 * GIB {
            12
        } else {
            14
        };
        let bitrate_lanes: usize = if br == 0 {
            0
        } else if br < 8_000_000 {
            4
        } else if br < 18_000_000 {
            6
        } else if br < 35_000_000 {
            8
        } else if br < 55_000_000 {
            10
        } else if br < 75_000_000 {
            12
        } else {
            14
        };
        let base_lanes = size_lanes.max(bitrate_lanes);

        // 2. Runtime closed-loop AIMD adaptation:
        //    - Severe deficit (< 1.0x bitrate): boost +4 up to 16 lanes
        //    - Moderate deficit (< 1.25x bitrate): boost +2 up to 16 lanes
        //    - Ample surplus (>= 2.5x bitrate and >= 12 MB/s): trim -2 to avoid CDN throttle
        //    - Decaying retry penalty backs off smoothly and recovers after clean streaks
        let adapted = if penalty >= 3 {
            (base_lanes / 2).max(4)
        } else if penalty >= 1 {
            base_lanes.min(12)
        } else if delivered >= 2 && br > 0 {
            let live_bytes_per_sec = self
                .rate_window
                .bytes_per_sec(self.upstream_bytes.load(Ordering::Relaxed));
            let live_bps = live_bytes_per_sec.saturating_mul(8);
            if live_bps > 0 && live_bps < br {
                (base_lanes + 4).min(16)
            } else if live_bps > 0 && live_bps < br.saturating_mul(5) / 4 {
                (base_lanes + 2).min(16)
            } else if live_bytes_per_sec >= 12 * 1024 * 1024 && live_bps >= br.saturating_mul(5) / 2 {
                base_lanes.saturating_sub(2).max(4)
            } else {
                base_lanes
            }
        } else {
            base_lanes
        };

        // Bound total off-heap in-flight memory when 4 MiB sequential chunks are active.
        let slice_bytes = self.effective_slice_bytes();
        let mem_capped = if slice_bytes >= 4 * 1024 * 1024 {
            adapted.min(if self.is_32bit { 10 } else { 12 })
        } else {
            adapted
        };

        // 3. Short cold-start ramp only on the very first 2 slices; mid-playback seeks keep
        //    delivered >= 2 so seek recovery starts immediately at full adapted concurrency.
        match delivered {
            0 => mem_capped.min(8),
            1 => mem_capped.min(12),
            _ => mem_capped,
        }
    }

    pub fn diag_snapshot(&self, global_bytes: u64) -> SessionDiag {
        let rate = self.rate_window.bytes_per_sec(self.upstream_bytes.load(Ordering::Relaxed));
        let hits = self.cache_hits.load(Ordering::Relaxed);
        let misses = self.cache_misses.load(Ordering::Relaxed);
        let total = hits.saturating_add(misses);
        let hit_pct = if total > 0 { (((hits as u64) * 100) / (total as u64)) as u32 } else { 0 };
        let host = self
            .resolved_host
            .lock()
            .map(|h| h.clone())
            .unwrap_or_default();
        SessionDiag {
            sid: self.sid.clone(),
            provider: format!("rust-{}", self.provider),
            mode_code: if self.fallback_active.load(Ordering::Relaxed) {
                "R".to_string()
            } else {
                "B".to_string()
            },
            bitrate_kbps: self.bitrate_bps.load(Ordering::Relaxed) / 1000,
            rate_bytes_per_sec: rate,
            host,
            slice_bytes: self.effective_slice_bytes(),
            lanes: self.effective_lanes(),
            ttfb_ms: self.last_ttfb_ms.load(Ordering::Relaxed),
            retries: self.retries.load(Ordering::Relaxed),
            cache_hit_percent: hit_pct,
            global_upstream_bytes: global_bytes,
            content_length: self.content_length.load(Ordering::Relaxed),
        }
    }
}

#[derive(Serialize)]
pub struct SessionDiag {
    pub sid: String,
    pub provider: String,
    pub mode_code: String,
    pub bitrate_kbps: u64,
    pub rate_bytes_per_sec: u64,
    pub host: String,
    pub slice_bytes: usize,
    pub lanes: usize,
    pub ttfb_ms: u64,
    pub retries: u32,
    pub cache_hit_percent: u32,
    pub global_upstream_bytes: u64,
    pub content_length: i64,
}

pub fn extract_host(url: &str) -> String {
    reqwest::Url::parse(url)
        .ok()
        .and_then(|u| u.host_str().map(|s| s.to_string()))
        .unwrap_or_default()
}

pub fn extract_origin(url: &str) -> String {
    reqwest::Url::parse(url)
        .ok()
        .and_then(|u| {
            let h = u.host_str()?.to_ascii_lowercase();
            let port = u.port_or_known_default().unwrap_or(0);
            Some(format!("{}://{h}:{port}", u.scheme().to_ascii_lowercase()))
        })
        .unwrap_or_default()
}

fn is_loopback_host(host: &str) -> bool {
    let h = host
        .trim()
        .trim_start_matches('[')
        .trim_end_matches(']')
        .to_ascii_lowercase();
    if h == "localhost" {
        return true;
    }
    if let Ok(ip) = h.parse::<std::net::IpAddr>() {
        return match ip {
            std::net::IpAddr::V4(v4) => v4.is_loopback() || v4.is_unspecified(),
            std::net::IpAddr::V6(v6) => {
                v6.is_loopback()
                    || v6.is_unspecified()
                    || matches!(
                        v6.octets(),
                        [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff, 0xff, 127, _, _, _]
                    )
            }
        };
    }
    false
}

fn detect_provider(url: &str) -> String {
    let h = extract_host(url).to_ascii_lowercase();
    if h.contains("quark.cn") {
        "quark".to_string()
    } else if h.contains("uc.cn") {
        "uc".to_string()
    } else if h.contains("baidu.com") || h.contains("baidupcs.com") {
        "baidu".to_string()
    } else if h.contains("aliyundrive") || h.contains("alipan") {
        "ali".to_string()
    } else {
        "http".to_string()
    }
}

/// Parses common netdisk/CDN signed URL expiry parameters (`x-oss-expires`, `Expires`, `exp`,
/// `e`, `sign_expire`, `auth_key`) and returns a bounded TTL with a 30s safety refresh margin.
pub fn compute_resolved_url_ttl(url: &str, now_unix_secs: u64) -> Duration {
    let Ok(parsed) = reqwest::Url::parse(url) else {
        return Duration::from_secs(DEFAULT_RESOLVED_URL_TTL_SECS);
    };
    let mut candidate_secs: Option<u64> = None;
    for (k, v) in parsed.query_pairs() {
        let key = k.to_ascii_lowercase();
        let raw_num = if key == "auth_key" {
            v.split('-').next()
        } else if key == "q-key-time" {
            v.split(';').nth(1)
        } else if matches!(
            key.as_str(),
            "x-oss-expires"
                | "expires"
                | "expire"
                | "exp"
                | "deadline"
                | "e"
                | "time"
                | "sign_expire"
                | "x-amz-expires"
        ) {
            Some(v.as_ref())
        } else {
            None
        };
        let Some(num_str) = raw_num else {
            continue;
        };
        let Ok(val) = num_str.trim().parse::<u64>() else {
            continue;
        };
        let rem = if val >= 1_000_000_000 {
            if now_unix_secs == 0 {
                continue;
            }
            val.saturating_sub(now_unix_secs)
                .saturating_sub(EXPIRY_SAFETY_MARGIN_SECS)
        } else if val > 0 && val <= 86_400 {
            val.saturating_sub(EXPIRY_SAFETY_MARGIN_SECS)
        } else {
            continue;
        };
        let bounded = rem.clamp(MIN_RESOLVED_URL_TTL_SECS, MAX_RESOLVED_URL_TTL_SECS);
        candidate_secs = Some(match candidate_secs {
            Some(prev) => prev.min(bounded),
            None => bounded,
        });
    }
    Duration::from_secs(candidate_secs.unwrap_or(DEFAULT_RESOLVED_URL_TTL_SECS))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dynamic_ttl_parses_absolute_and_relative_expiry() {
        let now = 1_750_000_000u64;
        let abs_url = format!("https://cdn.example.com/v.mkv?Expires={}", now + 300);
        assert_eq!(compute_resolved_url_ttl(&abs_url, now), Duration::from_secs(270));

        let rel_url = "https://oss.example.com/v.mkv?x-oss-expires=120";
        assert_eq!(compute_resolved_url_ttl(rel_url, now), Duration::from_secs(90));

        let auth_key_url = format!("https://cdn.example.com/v.mkv?auth_key={}-0-0-abc", now + 200);
        assert_eq!(compute_resolved_url_ttl(&auth_key_url, now), Duration::from_secs(170));

        let expired_url = format!("https://cdn.example.com/v.mkv?exp={}", now - 10);
        assert_eq!(
            compute_resolved_url_ttl(&expired_url, now),
            Duration::from_secs(MIN_RESOLVED_URL_TTL_SECS)
        );

        let far_url = format!("https://cdn.example.com/v.mkv?Expires={}", now + 7200);
        assert_eq!(
            compute_resolved_url_ttl(&far_url, now),
            Duration::from_secs(MAX_RESOLVED_URL_TTL_SECS)
        );

        let plain_url = "https://cdn.example.com/v.mkv?token=xyz";
        assert_eq!(
            compute_resolved_url_ttl(plain_url, now),
            Duration::from_secs(DEFAULT_RESOLVED_URL_TTL_SECS)
        );
    }

    #[test]
    fn session_resolved_url_lifecycle() {
        let sess = StreamSession::new(
            "s1".to_string(),
            "https://origin.example.com/file".to_string(),
            HashMap::new(),
            None,
            HashMap::new(),
            0,
            false,
        );
        assert!(!sess.has_fresh_resolved_url());
        sess.update_resolved_url("https://cdn.example.com/direct.mkv?x-oss-expires=600");
        assert!(sess.has_fresh_resolved_url());
        assert_eq!(
            sess.current_target().url,
            "https://cdn.example.com/direct.mkv?x-oss-expires=600"
        );
        sess.invalidate_resolved_url();
        assert!(!sess.has_fresh_resolved_url());
        assert_eq!(sess.current_target().url, "https://origin.example.com/file");
    }

    #[test]
    fn aimd_retry_penalty_decays_after_clean_streak() {
        let sess = StreamSession::new(
            "s2".to_string(),
            "https://origin.example.com/uhd.iso".to_string(),
            HashMap::new(),
            None,
            HashMap::new(),
            72_000_000,
            true,
        );
        sess.content_length.store(86 * 1024 * 1024 * 1024, Ordering::Relaxed);
        sess.record_retry();
        assert_eq!(sess.active_retry_penalty.load(Ordering::Relaxed), 1);
        for _ in 0..16 {
            sess.record_clean_slice();
        }
        assert_eq!(sess.active_retry_penalty.load(Ordering::Relaxed), 0);
        assert_eq!(sess.retries.load(Ordering::Relaxed), 1);
    }

    #[test]
    fn uhd_slice_stays_locked_at_2mib_without_4mib_flap() {
        let sess = StreamSession::new(
            "s3".to_string(),
            "https://origin.example.com/uhd.iso".to_string(),
            HashMap::new(),
            None,
            HashMap::new(),
            77_566_000,
            true,
        );
        sess.content_length.store(54 * 1024 * 1024 * 1024, Ordering::Relaxed);
        sess.delivered_slices.store(24, Ordering::Relaxed);
        sess.healthy_surplus_streak.store(12, Ordering::Relaxed);
        sess.last_ttfb_ms.store(320, Ordering::Relaxed);
        assert_eq!(sess.effective_slice_bytes(), 2 * 1024 * 1024);
        assert!(sess.effective_lanes() >= 12);
    }
}
