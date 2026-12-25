// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU32, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use serde::Serialize;

pub const BLOCK_SIZE: u64 = 1024 * 1024;
pub const HIGH_BITRATE_FILE_BYTES: u64 = 12 * 1024 * 1024 * 1024;
pub const HIGH_BITRATE_BPS: u64 = 25_000_000;
pub const HEDGE_TIMEOUT_MS: u64 = 1_200;
pub const HEDGE_MAX_WAIT_MS: u64 = 12_000;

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
    pub resolved_url: Mutex<Option<String>>,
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
        if let Ok(ru) = self.resolved_url.lock() {
            if let Some(ref direct) = *ru {
                let orig_origin = extract_origin(&base.url);
                let direct_origin = extract_origin(direct);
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
                base.url = direct.clone();
            }
        }
        base
    }

    pub fn invalidate_resolved_url(&self) {
        if let Ok(mut ru) = self.resolved_url.lock() {
            *ru = None;
        }
    }

    pub fn mark_direct_verified(&self, final_url: Option<&str>) {
        self.direct_verified.store(true, Ordering::SeqCst);
        if let Ok(mut fb) = self.fallback.lock() {
            *fb = None;
        }
        if let Some(u) = final_url {
            let h = extract_host(u);
            if !h.is_empty() {
                if let Ok(mut host) = self.resolved_host.lock() {
                    *host = h.clone();
                }
                if !is_loopback_host(&h) {
                    if let Ok(mut ru) = self.resolved_url.lock() {
                        *ru = Some(u.to_string());
                    }
                }
            }
        }
    }

    pub fn try_switch_to_fallback(&self) -> bool {
        if self.direct_verified.load(Ordering::SeqCst) {
            return false;
        }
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

    pub fn effective_slice_bytes(&self) -> usize {
        if self.fallback_active.load(Ordering::Relaxed) {
            return 1024 * 1024;
        }
        let len = self.content_length.load(Ordering::Relaxed).max(0) as u64;
        let br = self.bitrate_bps.load(Ordering::Relaxed);
        if !self.is_32bit && (len >= HIGH_BITRATE_FILE_BYTES || br >= HIGH_BITRATE_BPS) {
            2 * 1024 * 1024
        } else {
            1024 * 1024
        }
    }

    pub fn effective_lanes(&self) -> usize {
        if self.fallback_active.load(Ordering::Relaxed) {
            return 2;
        }
        let slice = self.effective_slice_bytes();
        let len = self.content_length.load(Ordering::Relaxed).max(0) as u64;
        let br = self.bitrate_bps.load(Ordering::Relaxed);
        let high_bitrate = len >= HIGH_BITRATE_FILE_BYTES || br >= HIGH_BITRATE_BPS;
        // High-bitrate Blu-ray ISOs & 4K remuxes (>= 25 Mbps or >= 12 GiB) need 16 off-heap lanes
        // to overcome per-connection netdisk CDN speed caps (~450-550 KB/s per socket).
        // Automatically step back to 10 lanes if upstream reports rate-limit/transient retries.
        let retries = self.retries.load(Ordering::Relaxed);
        let full = if slice >= 2 * 1024 * 1024 {
            if self.is_32bit { 8 } else { 12 }
        } else if high_bitrate {
            if retries >= 3 { 10 } else { 16 }
        } else if self.is_32bit {
            8
        } else {
            12
        };
        match self.delivered_slices.load(Ordering::Relaxed) {
            0 => full.min(6),
            1 => full.min(10),
            _ => full,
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
