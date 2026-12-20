mod fetcher;
mod ring_cache;
mod session;
mod server;
mod iso_ts;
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

use std::cell::RefCell;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, OnceLock};

use dashmap::DashMap;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyte, jbyteArray, jint, jlong, jlongArray, jsize, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use tokio::runtime::Runtime;

use crate::fetcher::build_http_client;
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

// Keep per-thread retained JNI scratch bounded to <= 1 MiB total (4 * 256 KiB)
// instead of 8 MiB, while processing M2TS batches in L2-cache-friendly 1,024-packet chunks.
const MAX_RETAINED_SCRATCH_BYTES: usize = 256 * 1024;
const STRIP_CHUNK_PKTS: usize = 1024;

#[derive(Default)]
struct IsoJniScratch {
    raw_i8: Vec<jbyte>,
    raw_u8: Vec<u8>,
    out_u8: Vec<u8>,
    out_i8: Vec<jbyte>,
}

impl IsoJniScratch {
    fn maybe_trim(&mut self) {
        if self.raw_i8.capacity() > MAX_RETAINED_SCRATCH_BYTES {
            self.raw_i8.clear();
            self.raw_i8.shrink_to(MAX_RETAINED_SCRATCH_BYTES);
        }
        if self.raw_u8.capacity() > MAX_RETAINED_SCRATCH_BYTES {
            self.raw_u8.clear();
            self.raw_u8.shrink_to(MAX_RETAINED_SCRATCH_BYTES);
        }
        if self.out_u8.capacity() > MAX_RETAINED_SCRATCH_BYTES {
            self.out_u8.clear();
            self.out_u8.shrink_to(MAX_RETAINED_SCRATCH_BYTES);
        }
        if self.out_i8.capacity() > MAX_RETAINED_SCRATCH_BYTES {
            self.out_i8.clear();
            self.out_i8.shrink_to(MAX_RETAINED_SCRATCH_BYTES);
        }
    }
}

thread_local! {
    static ISO_JNI_SCRATCH: RefCell<IsoJniScratch> = RefCell::new(IsoJniScratch::default());
}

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
        ISO_JNI_SCRATCH.with(|cell| {
            let mut guard = cell.borrow_mut();
            let s = &mut *guard;
            let mut processed_pkts: usize = 0;
            while processed_pkts < max_pkts {
                let chunk_pkts = (max_pkts - processed_pkts).min(STRIP_CHUNK_PKTS);
                let raw_off = processed_pkts * iso_ts::M2TS_PACKET_SIZE;
                let out_off = processed_pkts * iso_ts::TS_PACKET_SIZE;
                let chunk_raw = chunk_pkts * iso_ts::M2TS_PACKET_SIZE;
                let chunk_out = chunk_pkts * iso_ts::TS_PACKET_SIZE;

                s.raw_i8.resize(chunk_raw, 0);
                if env
                    .get_byte_array_region(&raw_buf, raw_off as jint, &mut s.raw_i8)
                    .is_err()
                {
                    s.maybe_trim();
                    return -1;
                }
                s.raw_u8.clear();
                s.raw_u8.extend(s.raw_i8.iter().map(|&b| b as u8));
                s.out_u8.resize(chunk_out, 0);
                let done = {
                    let IsoJniScratch {
                        raw_u8, out_u8, ..
                    } = s;
                    iso_ts::strip_bdav_192_to_188_into(raw_u8, out_u8, shift_90k as i64)
                };
                let written = done * iso_ts::TS_PACKET_SIZE;
                s.out_i8.clear();
                s.out_i8
                    .extend(s.out_u8[..written].iter().map(|&b| b as jbyte));
                if env
                    .set_byte_array_region(&out_buf, out_off as jint, &s.out_i8)
                    .is_err()
                {
                    s.maybe_trim();
                    return -1;
                }
                processed_pkts += done;
                if done < chunk_pkts {
                    break;
                }
            }
            s.maybe_trim();
            processed_pkts as jint
        })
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
        ISO_JNI_SCRATCH.with(|cell| {
            let mut guard = cell.borrow_mut();
            let s = &mut *guard;
            s.raw_i8.resize(clamped_len, 0);
            if env.get_byte_array_region(&buf, 0, &mut s.raw_i8).is_err() {
                s.maybe_trim();
                return -2;
            }
            s.raw_u8.clear();
            s.raw_u8.extend(s.raw_i8.iter().map(|&b| b as u8));
            let off = iso_ts::find_bdav_192_sync_offset(&s.raw_u8, max_scan_bytes as usize) as jint;
            s.maybe_trim();
            off
        })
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
        ISO_JNI_SCRATCH.with(|cell| {
            let mut guard = cell.borrow_mut();
            let s = &mut *guard;
            s.raw_i8.resize(clamped_len, 0);
            if env.get_byte_array_region(&buf, 0, &mut s.raw_i8).is_err() {
                s.maybe_trim();
                return std::ptr::null_mut();
            }
            s.raw_u8.clear();
            s.raw_u8.extend(s.raw_i8.iter().map(|&b| b as u8));
            let scan = iso_ts::scan_ts_pat_pmt_and_codec(
                &s.raw_u8,
                is_bdav192 == JNI_TRUE,
                sync_offset as usize,
            );
            s.maybe_trim();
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
        })
    }));
    result.unwrap_or(std::ptr::null_mut())
}

const MAX_BLURAY_META_BYTES: usize = 4 * 1024 * 1024;

fn read_bluray_jbytes(env: &JNIEnv, buf: &JByteArray) -> Option<Vec<u8>> {
    if buf.is_null() {
        return None;
    }
    let arr_len = env.get_array_length(buf).ok()?;
    if arr_len <= 0 || (arr_len as usize) > MAX_BLURAY_META_BYTES {
        return None;
    }
    let len = arr_len as usize;
    let mut raw_i8 = vec![0 as jbyte; len];
    env.get_byte_array_region(buf, 0, &mut raw_i8).ok()?;
    Some(raw_i8.into_iter().map(|b| b as u8).collect())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseMplsJson(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(bytes) = read_bluray_jbytes(&env, &buf) else {
            return std::ptr::null_mut();
        };
        let Some(info) = bluray_meta::parse_mpls(&bytes) else {
            return std::ptr::null_mut();
        };
        let Ok(json) = serde_json::to_string(&info) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseClpiProgramInfoJson(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(bytes) = read_bluray_jbytes(&env, &buf) else {
            return std::ptr::null_mut();
        };
        let Some(info) = bluray_meta::parse_clpi_program_info(&bytes) else {
            return std::ptr::null_mut();
        };
        let Ok(json) = serde_json::to_string(&info) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseClpiEpMap(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jlongArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(bytes) = read_bluray_jbytes(&env, &buf) else {
            return std::ptr::null_mut();
        };
        let flat = bluray_meta::parse_clpi_ep_map_flat(&bytes);
        if flat.is_empty() || flat.len() > (i32::MAX as usize) {
            return std::ptr::null_mut();
        }
        let Ok(arr) = env.new_long_array(flat.len() as jsize) else {
            return std::ptr::null_mut();
        };
        if env.set_long_array_region(&arr, 0, &flat).is_err() {
            return std::ptr::null_mut();
        }
        arr.into_raw()
    }));
    result.unwrap_or(std::ptr::null_mut())
}

fn read_jbytes_bounded(env: &JNIEnv, buf: &JByteArray, len_override: Option<jint>) -> Option<Vec<u8>> {
    if buf.is_null() {
        return None;
    }
    let arr_len = env.get_array_length(buf).ok()?;
    let req_len = match len_override {
        Some(v) => v.min(arr_len),
        None => arr_len,
    };
    if req_len <= 0 || (req_len as usize) > MAX_BLURAY_META_BYTES {
        return None;
    }
    let len = req_len as usize;
    let mut raw_i8 = vec![0 as jbyte; len];
    env.get_byte_array_region(buf, 0, &mut raw_i8).ok()?;
    Some(raw_i8.into_iter().map(|b| b as u8).collect())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseUdfFidDirJson(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(bytes) = read_jbytes_bounded(&env, &buf, None) else {
            return std::ptr::null_mut();
        };
        let entries = iso_fs::parse_udf_fid_dir(&bytes);
        let Ok(json) = serde_json::to_string(&entries) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseUdfFileEntryJson(
    env: JNIEnv,
    _class: JClass,
    sec: JByteArray,
    part_start: jlong,
    meta_part_idx: jint,
    is_dir: jboolean,
    use_physical: jboolean,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if part_start < 0 {
            return std::ptr::null_mut();
        }
        let Some(bytes) = read_jbytes_bounded(&env, &sec, None) else {
            return std::ptr::null_mut();
        };
        let Some(parsed) = iso_fs::parse_udf_file_entry_sector(
            &bytes,
            part_start as u64,
            meta_part_idx,
            is_dir == JNI_TRUE,
            use_physical == JNI_TRUE,
        ) else {
            return std::ptr::null_mut();
        };
        let Ok(json) = serde_json::to_string(&parsed) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseUdfAdContJson(
    env: JNIEnv,
    _class: JClass,
    sec: JByteArray,
    ad_type: jint,
    part_start: jlong,
    meta_part_idx: jint,
    is_dir: jboolean,
    use_physical: jboolean,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if part_start < 0 || ad_type < 0 || ad_type > 255 {
            return std::ptr::null_mut();
        }
        let Some(bytes) = read_jbytes_bounded(&env, &sec, None) else {
            return std::ptr::null_mut();
        };
        let Some(chunk) = iso_fs::parse_udf_ad_continuation(
            &bytes,
            ad_type as u8,
            part_start as u64,
            meta_part_idx,
            is_dir == JNI_TRUE,
            use_physical == JNI_TRUE,
        ) else {
            return std::ptr::null_mut();
        };
        let Ok(json) = serde_json::to_string(&chunk) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeParseIso9660DirJson(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    len: jint,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if len <= 0 {
            return std::ptr::null_mut();
        }
        let Some(bytes) = read_jbytes_bounded(&env, &buf, Some(len)) else {
            return std::ptr::null_mut();
        };
        let entries = iso_fs::parse_iso9660_dir(&bytes);
        let Ok(json) = serde_json::to_string(&entries) else {
            return std::ptr::null_mut();
        };
        env.new_string(json)
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoXmltvNativeBridge_nativeParseXmltvUtf8(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    offset: jint,
    length: jint,
    now_ms: jlong,
    past_window_ms: jlong,
    future_window_ms: jlong,
    default_tz_offset_ms: jlong,
    max_programs: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_XMLTV_BYTES: usize = 20 * 1024 * 1024;
        if buf.is_null() || offset < 0 || length <= 0 || max_programs <= 0 {
            return std::ptr::null_mut();
        }
        let off = offset as usize;
        let len = (length as usize).min(MAX_XMLTV_BYTES);
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        let Some(end) = off.checked_add(len) else {
            return std::ptr::null_mut();
        };
        if end > raw.len() {
            return std::ptr::null_mut();
        }
        let Some(wire) = xmltv_scan::parse_xmltv_utf8(
            &raw[off..end],
            now_ms,
            past_window_ms,
            future_window_ms,
            default_tz_offset_ms,
            max_programs as usize,
        ) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&wire)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoPlaylistNativeBridge_nativeParsePlaylistUtf8(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    max_lines: jint,
    max_channels: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_PLAYLIST_BYTES: usize = 8 * 1024 * 1024;
        if buf.is_null() || max_lines <= 0 || max_channels <= 0 {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > MAX_PLAYLIST_BYTES {
            return std::ptr::null_mut();
        }
        let Some(wire) = playlist_scan::parse_playlist_utf8(
            &raw,
            max_lines as usize,
            max_channels as usize,
        ) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&wire)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoDanmakuNativeBridge_nativeParseDanmakuXmlUtf8(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    max_comments: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_DANMAKU_BYTES: usize = 8 * 1024 * 1024;
        if buf.is_null() || max_comments <= 0 {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > MAX_DANMAKU_BYTES {
            return std::ptr::null_mut();
        }
        let Some(wire) = danmaku_scan::parse_danmaku_xml_utf8(&raw, max_comments as usize) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&wire)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoHlsNativeBridge_nativeFindTsSyncOffset(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    length: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_TS_PROBE: usize = 64 * 1024;
        if buf.is_null() || length <= 0 {
            return 0;
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return -1;
        };
        let lim = (length as usize).min(raw.len()).min(MAX_TS_PROBE);
        hls_scan::find_ts_sync_offset(&raw[..lim]) as jint
    }));
    result.unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoHlsNativeBridge_nativeStripVodAdsUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    base_url: JString,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_HLS_BYTES: usize = 8 * 1024 * 1024;
        if buf.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > MAX_HLS_BYTES {
            return std::ptr::null_mut();
        }
        let base = read_jstring(&mut env, base_url).unwrap_or_default();
        let Some(out) = hls_scan::strip_vod_ads_utf8(&raw, &base) else {
            return std::ptr::null_mut();
        };
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoConfigNativeBridge_nativeDecodeBase64Range(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    start: jint,
    end: jint,
    max_out: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_INPUT_BYTES: usize = 32 * 1024 * 1024;
        if buf.is_null() || start < 0 || end < start || max_out <= 0 {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.len() > MAX_INPUT_BYTES {
            return std::ptr::null_mut();
        }
        let out = config_scan::decode_base64_range(
            &raw,
            start as usize,
            end as usize,
            max_out as usize,
        );
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoConfigNativeBridge_nativeStripJsoncUtf8(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_JSONC_BYTES: usize = 16 * 1024 * 1024;
        if buf.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > MAX_JSONC_BYTES {
            return std::ptr::null_mut();
        }
        let out = config_scan::strip_jsonc_utf8(&raw);
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoSubtitleNativeBridge_nativeShiftSubtitleTimestamps(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    is_ass: jboolean,
    delay_ms: jlong,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_SUB_BYTES: usize = 16 * 1024 * 1024;
        if buf.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > MAX_SUB_BYTES {
            return std::ptr::null_mut();
        }
        let out = subtitle_scan::shift_timestamps_utf8(&raw, is_ass == JNI_TRUE, delay_ms as i64);
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoSubtitleNativeBridge_nativeSanitizeCueUtf8(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_CUE_BYTES: usize = 512 * 1024;
        if buf.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > MAX_CUE_BYTES {
            return std::ptr::null_mut();
        }
        let out = subtitle_scan::sanitize_cue_utf8(&raw);
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoNfoNativeBridge_nativeParseNfoMetadata(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if buf.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.is_empty() || raw.len() > nfo_scan::MAX_NFO_BYTES {
            return std::ptr::null_mut();
        }
        let out = nfo_scan::parse_nfo_metadata_utf8(&raw);
        if out.is_empty() {
            return std::ptr::null_mut();
        }
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_poixtig_kino_media_KinoHtmlNativeBridge_nativeStripHtmlSnippetUtf8(
    env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if buf.is_null() {
            return std::ptr::null_mut();
        }
        let Ok(raw) = env.convert_byte_array(&buf) else {
            return std::ptr::null_mut();
        };
        if raw.len() > html_scan::MAX_HTML_BYTES {
            return std::ptr::null_mut();
        }
        let out = html_scan::strip_html_snippet_utf8(&raw);
        env.byte_array_from_slice(&out)
            .map(|a| a.into_raw())
            .unwrap_or(std::ptr::null_mut())
    }));
    result.unwrap_or(std::ptr::null_mut())
}
