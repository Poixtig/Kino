// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
mod fetcher;
mod ring_cache;
mod session;
mod server;
mod iso_stream;
mod iso_ts;
mod dv_p7_to_p81;
mod bluray_meta;
mod iso_fs;
mod xmltv_scan;
mod playlist_scan;
mod danmaku_scan;
mod hls_scan;
mod config_scan;
mod subtitle_scan;
mod nfo_scan;
mod html_scan;
mod pixel_ops;
mod jni_iso;
mod jni_pixel;
mod jni_text_scans;

pub use jni_iso::*;
pub use jni_pixel::*;
pub use jni_text_scans::*;

use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};

use dashmap::DashMap;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use tokio::runtime::Runtime;

use crate::fetcher::build_http_client;
use crate::iso_stream::{parse_extents_json, IsoSessionMeta};
use crate::ring_cache::RingBlockCache;
use crate::server::{start_loopback_server, ServerState};
use crate::session::StreamSession;

struct EngineHandle {
    #[allow(dead_code)]
    runtime: Runtime,
    port: u16,
    state: Arc<ServerState>,
}

static ENGINE: OnceLock<EngineHandle> = OnceLock::new();

pub(crate) fn read_jstring(env: &mut JNIEnv, s: JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    match env.get_string(&s) {
        Ok(js) => Some(js.into()),
        Err(_) => {
            let _ = env.exception_clear();
            None
        }
    }
}

fn parse_headers_json(raw: Option<String>) -> HashMap<String, String> {
    raw.and_then(|s| serde_json::from_str::<HashMap<String, String>>(&s).ok())
        .unwrap_or_default()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeStartEngine(
    mut env: JNIEnv,
    _class: JClass,
    auth_token: JString,
    is_32bit: jboolean,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if let Some(existing) = ENGINE.get() {
            return existing.port as jint;
        }
        let Some(token) = read_jstring(&mut env, auth_token).filter(|t| !t.is_empty()) else {
            return -1;
        };
        let worker_threads = if is_32bit == JNI_TRUE { 2 } else { 3 };
        let runtime = match tokio::runtime::Builder::new_multi_thread()
            .worker_threads(worker_threads)
            .thread_name("kino-rust-io")
            .enable_all()
            .build()
        {
            Ok(rt) => rt,
            Err(_) => return -2,
        };
        let cache_bytes = if is_32bit == JNI_TRUE {
            40 * 1024 * 1024
        } else {
            64 * 1024 * 1024
        };
        let client = match build_http_client() {
            Ok(c) => c,
            Err(_) => return -5,
        };
        let state = Arc::new(ServerState {
            auth_token: token,
            client,
            sessions: DashMap::new(),
            iso_sessions: DashMap::new(),
            cache: Arc::new(RingBlockCache::new(cache_bytes)),
            global_bytes: Arc::new(AtomicU64::new(0)),
        });
        let port = match runtime.block_on(start_loopback_server(state.clone())) {
            Ok(p) => p,
            Err(_) => return -3,
        };
        let handle = EngineHandle {
            runtime,
            port,
            state,
        };
        match ENGINE.set(handle) {
            Ok(()) => port as jint,
            Err(_) => ENGINE.get().map(|e| e.port as jint).unwrap_or(-4),
        }
    }));
    result.unwrap_or(-99)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeRegisterSession(
    mut env: JNIEnv,
    _class: JClass,
    sid: JString,
    url: JString,
    headers_json: JString,
    fallback_url: JString,
    fallback_headers_json: JString,
    bitrate_bps: jlong,
    is_32bit: jboolean,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = ENGINE.get() else {
            return JNI_FALSE;
        };
        let Some(sid_str) = read_jstring(&mut env, sid).filter(|s| !s.is_empty()) else {
            return JNI_FALSE;
        };
        let Some(url_str) = read_jstring(&mut env, url).filter(|s| !s.is_empty()) else {
            return JNI_FALSE;
        };
        let headers = parse_headers_json(read_jstring(&mut env, headers_json));
        let fb_url = read_jstring(&mut env, fallback_url);
        let fb_headers = parse_headers_json(read_jstring(&mut env, fallback_headers_json));
        let session = StreamSession::new(
            sid_str.clone(),
            url_str,
            headers,
            fb_url,
            fb_headers,
            bitrate_bps.max(0) as u64,
            is_32bit == JNI_TRUE,
        );
        if let Some(old) = engine.state.sessions.insert(sid_str.clone(), session) {
            old.cancel();
            engine.state.cache.evict_session(&sid_str);
        }
        // Keep session table bounded to prevent unbounded growth across long TV sessions.
        if engine.state.sessions.len() > 16 {
            let stale: Vec<String> = engine
                .state
                .sessions
                .iter()
                .filter(|entry| entry.key() != &sid_str && entry.value().is_cancelled())
                .map(|entry| entry.key().clone())
                .collect();
            for k in stale {
                engine.state.sessions.remove(&k);
                engine.state.cache.evict_session(&k);
            }
        }
        JNI_TRUE
    }));
    result.unwrap_or(JNI_FALSE)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeCancelSession(
    mut env: JNIEnv,
    _class: JClass,
    sid: JString,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = ENGINE.get() else {
            return;
        };
        let Some(sid_str) = read_jstring(&mut env, sid) else {
            return;
        };
        if let Some((_, session)) = engine.state.sessions.remove(&sid_str) {
            session.cancel();
        }
        if let Some((_, iso_meta)) = engine.state.iso_sessions.remove(&sid_str) {
            iso_meta.stream.cancel();
        }
        engine.state.cache.evict_session(&sid_str);
    }));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeUpdateBitrate(
    mut env: JNIEnv,
    _class: JClass,
    sid: JString,
    bitrate_bps: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = ENGINE.get() else {
            return;
        };
        let Some(sid_str) = read_jstring(&mut env, sid) else {
            return;
        };
        if bitrate_bps > 0 {
            if let Some(session) = engine.state.sessions.get(&sid_str) {
                session
                    .bitrate_bps
                    .store(bitrate_bps as u64, Ordering::Relaxed);
            } else if let Some(iso_meta) = engine.state.iso_sessions.get(&sid_str) {
                iso_meta
                    .stream
                    .bitrate_bps
                    .store(bitrate_bps as u64, Ordering::Relaxed);
            }
        }
    }));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeTotalUpstreamBytes(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let result = catch_unwind(AssertUnwindSafe(|| {
        ENGINE
            .get()
            .map(|e| e.state.global_bytes.load(Ordering::Relaxed) as jlong)
            .unwrap_or(0)
    }));
    result.unwrap_or(0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeSnapshotSessionJson(
    mut env: JNIEnv,
    _class: JClass,
    sid: JString,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = ENGINE.get() else {
            return std::ptr::null_mut();
        };
        let Some(sid_str) = read_jstring(&mut env, sid) else {
            return std::ptr::null_mut();
        };
        let session_arc = if let Some(s) = engine.state.sessions.get(&sid_str) {
            s.value().clone()
        } else if let Some(iso) = engine.state.iso_sessions.get(&sid_str) {
            iso.value().stream.clone()
        } else {
            return std::ptr::null_mut();
        };
        let global = engine.state.global_bytes.load(Ordering::Relaxed);
        let snap = session_arc.diag_snapshot(global);
        let Ok(json) = serde_json::to_string(&snap) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeRegisterIsoSession(
    mut env: JNIEnv,
    _class: JClass,
    sid: JString,
    url: JString,
    headers_json: JString,
    extents_json: JString,
    raw_iso_length: jlong,
    total_length: jlong,
    bdav192: jboolean,
    inject_pat: jboolean,
    is_bdmv: jboolean,
    mime_type: JString,
    bitrate_bps: jlong,
    is_32bit: jboolean,
    dv_p7_to_p81: jboolean,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(engine) = ENGINE.get() else {
            return JNI_FALSE;
        };
        let Some(sid_str) = read_jstring(&mut env, sid).filter(|s| !s.is_empty()) else {
            return JNI_FALSE;
        };
        let Some(url_str) = read_jstring(&mut env, url).filter(|s| !s.is_empty()) else {
            return JNI_FALSE;
        };
        let Some(ext_raw) = read_jstring(&mut env, extents_json) else {
            return JNI_FALSE;
        };
        let extents = parse_extents_json(&ext_raw);
        if extents.is_empty() || total_length <= 0 {
            return JNI_FALSE;
        }
        let headers = parse_headers_json(read_jstring(&mut env, headers_json));
        let mime = read_jstring(&mut env, mime_type)
            .filter(|m| !m.is_empty())
            .unwrap_or_else(|| "video/mp2t".to_string());
        let stream = StreamSession::new(
            sid_str.clone(),
            url_str,
            headers,
            None,
            HashMap::new(),
            bitrate_bps.max(0) as u64,
            is_32bit == JNI_TRUE,
        );
        let effective_iso_len = if raw_iso_length > 0 {
            raw_iso_length
        } else {
            total_length
        };
        if effective_iso_len > 0 {
            stream
                .content_length
                .store(effective_iso_len, Ordering::Relaxed);
        }
        let meta = Arc::new(IsoSessionMeta {
            stream,
            extents,
            bdav192: bdav192 == JNI_TRUE,
            inject_pat: inject_pat == JNI_TRUE,
            is_bdmv: is_bdmv == JNI_TRUE,
            dv_p7_to_p81: dv_p7_to_p81 == JNI_TRUE,
            total_length: total_length as u64,
            mime_type: mime,
        });
        if let Some(old) = engine.state.iso_sessions.insert(sid_str.clone(), meta) {
            old.stream.cancel();
            engine.state.cache.evict_session(&sid_str);
        }
        if engine.state.iso_sessions.len() > 8 {
            let stale: Vec<String> = engine
                .state
                .iso_sessions
                .iter()
                .filter(|entry| entry.key() != &sid_str && entry.value().stream.is_cancelled())
                .map(|entry| entry.key().clone())
                .collect();
            for k in stale {
                engine.state.iso_sessions.remove(&k);
                engine.state.cache.evict_session(&k);
            }
        }
        JNI_TRUE
    }));
    result.unwrap_or(JNI_FALSE)
}

// ---------------------------------------------------------------------------
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoRustStreamEngine_nativeConvertDvRpuP7ToP81(
    env: JNIEnv,
    _class: JClass,
    nalu: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if nalu.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&nalu) else {
            return std::ptr::null_mut();
        };
        let Some(converted) = dv_p7_to_p81::convert_rpu_p7_to_p81(&raw) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&converted)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

// Native ISO/M2TS hot-path JNI exports (com.poixtig.kino.media.KinoIsoNativeBridge)
// ---------------------------------------------------------------------------

