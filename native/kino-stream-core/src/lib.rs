mod fetcher;
mod ring_cache;
mod session;
mod server;
mod iso_ts;

use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};

use dashmap::DashMap;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyte, jint, jlong, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use tokio::runtime::Runtime;

use crate::fetcher::build_http_client;
use crate::ring_cache::RingBlockCache;
use crate::server::{start_loopback_server, ServerState};
use crate::session::StreamSession;

struct EngineHandle {
    runtime: Runtime,
    port: u16,
    state: Arc<ServerState>,
}

static ENGINE: OnceLock<EngineHandle> = OnceLock::new();

fn read_jstring(env: &mut JNIEnv, s: JString) -> Option<String> {
    if s.is_null() {
        return None;
    }
    env.get_string(&s).ok().map(|js| js.into())
}

fn parse_headers_json(raw: Option<String>) -> HashMap<String, String> {
    raw.and_then(|s| serde_json::from_str::<HashMap<String, String>>(&s).ok())
        .unwrap_or_default()
}

#[no_mangle]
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
            24 * 1024 * 1024
        } else {
            48 * 1024 * 1024
        };
        let state = Arc::new(ServerState {
            auth_token: token,
            client: build_http_client(),
            sessions: DashMap::new(),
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

#[no_mangle]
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

#[no_mangle]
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
        engine.state.cache.evict_session(&sid_str);
    }));
}

#[no_mangle]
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
        if let Some(session) = engine.state.sessions.get(&sid_str) {
            if bitrate_bps > 0 {
                session
                    .bitrate_bps
                    .store(bitrate_bps as u64, Ordering::Relaxed);
            }
        }
    }));
}

#[no_mangle]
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

#[no_mangle]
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
        let Some(session) = engine.state.sessions.get(&sid_str) else {
            return std::ptr::null_mut();
        };
        let global = engine.state.global_bytes.load(Ordering::Relaxed);
        let snap = session.diag_snapshot(global);
        let Ok(json) = serde_json::to_string(&snap) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

// ---------------------------------------------------------------------------
// Native ISO/M2TS hot-path JNI exports (com.poixtig.kino.media.KinoIsoNativeBridge)
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeStripBdav192To188(
    env: JNIEnv,
    _class: JClass,
    raw_buf: JByteArray,
    raw_len: jint,
    out_buf: JByteArray,
    shift_90k: jlong,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if raw_buf.is_null() || out_buf.is_null() || raw_len < (iso_ts::M2TS_PACKET_SIZE as jint) {
            return 0;
        }
        let Ok(raw_arr_len) = env.get_array_length(&raw_buf) else {
            return -1;
        };
        let Ok(out_arr_len) = env.get_array_length(&out_buf) else {
            return -1;
        };
        if raw_arr_len <= 0 || out_arr_len <= 0 {
            return 0;
        }
        let clamped_raw = (raw_len as usize).min(raw_arr_len as usize);
        let max_pkts = (clamped_raw / iso_ts::M2TS_PACKET_SIZE)
            .min((out_arr_len as usize) / iso_ts::TS_PACKET_SIZE);
        if max_pkts == 0 {
            return 0;
        }
        let read_bytes = max_pkts * iso_ts::M2TS_PACKET_SIZE;
        let mut raw_i8: Vec<jbyte> = vec![0; read_bytes];
        if env.get_byte_array_region(&raw_buf, 0, &mut raw_i8).is_err() {
            return -1;
        }
        let raw_u8: Vec<u8> = raw_i8.into_iter().map(|b| b as u8).collect();
        let mut out_u8: Vec<u8> = vec![0u8; max_pkts * iso_ts::TS_PACKET_SIZE];
        let done = iso_ts::strip_bdav_192_to_188_into(&raw_u8, &mut out_u8, shift_90k as i64);
        let out_i8: Vec<jbyte> = out_u8[..done * iso_ts::TS_PACKET_SIZE]
            .iter()
            .map(|&b| b as jbyte)
            .collect();
        if env.set_byte_array_region(&out_buf, 0, &out_i8).is_err() {
            return -1;
        }
        done as jint
    }));
    result.unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeFindBdav192SyncOffset(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    len: jint,
    max_scan_bytes: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if buf.is_null() || len <= 0 || max_scan_bytes < 0 {
            return -1;
        }
        let Ok(arr_len) = env.get_array_length(&buf) else {
            return -2;
        };
        if arr_len <= 0 {
            return -1;
        }
        let clamped_len = (len as usize).min(arr_len as usize);
        let mut tmp_i8: Vec<jbyte> = vec![0; clamped_len];
        if env.get_byte_array_region(&buf, 0, &mut tmp_i8).is_err() {
            return -2;
        }
        let bytes_u8: Vec<u8> = tmp_i8.into_iter().map(|b| b as u8).collect();
        iso_ts::find_bdav_192_sync_offset(&bytes_u8, max_scan_bytes as usize) as jint
    }));
    result.unwrap_or(-2)
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeScanTsPatPmtAndCodec(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    len: jint,
    is_bdav192: jboolean,
    sync_offset: jint,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if buf.is_null() || len <= 0 || sync_offset < 0 {
            return std::ptr::null_mut();
        }
        let Ok(arr_len) = env.get_array_length(&buf) else {
            return std::ptr::null_mut();
        };
        if arr_len <= 0 {
            return std::ptr::null_mut();
        }
        let clamped_len = (len as usize).min(arr_len as usize);
        let mut tmp_i8: Vec<jbyte> = vec![0; clamped_len];
        if env.get_byte_array_region(&buf, 0, &mut tmp_i8).is_err() {
            return std::ptr::null_mut();
        }
        let bytes_u8: Vec<u8> = tmp_i8.into_iter().map(|b| b as u8).collect();
        let scan = iso_ts::scan_ts_pat_pmt_and_codec(
            &bytes_u8,
            is_bdav192 == JNI_TRUE,
            sync_offset as usize,
        );
        let wire = format!(
            "{}|{}|{}|{}|{}",
            scan.codec_summary,
            if scan.prefer_mpv { 1 } else { 0 },
            scan.pmt_pid,
            scan.aacs_packets,
            scan.scrambled_packets
        );
        env.new_string(wire)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}
