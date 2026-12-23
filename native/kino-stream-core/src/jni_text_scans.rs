// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyte, jbyteArray, jint, jlong, jsize, JNI_TRUE};
use jni::JNIEnv;

use crate::{
    config_scan, danmaku_scan, hls_scan, html_scan, nfo_scan, playlist_scan, read_jstring,
    subtitle_scan, xmltv_scan,
};

/// Reads `[offset, offset + len)` from a JVM `byte[]` after verifying bounds and size limits,
/// avoiding full-array copies and clearing pending JNI exceptions on failure.
fn read_jbyte_range_bounded(
    env: &mut JNIEnv,
    buf: &JByteArray,
    offset: usize,
    req_len: Option<usize>,
    max_bytes: usize,
    allow_empty: bool,
) -> Option<Vec<u8>> {
    if buf.is_null() {
        return None;
    }
    let arr_len_raw = match env.get_array_length(buf) {
        Ok(n) if n >= 0 => n as usize,
        Ok(_) => return None,
        Err(_) => {
            let _ = env.exception_clear();
            return None;
        }
    };
    if offset > arr_len_raw {
        return None;
    }
    let len = match req_len {
        Some(l) => l,
        None => arr_len_raw - offset,
    };
    if len == 0 {
        return if allow_empty { Some(Vec::new()) } else { None };
    }
    if len > max_bytes || offset.checked_add(len).map_or(true, |end| end > arr_len_raw) {
        return None;
    }
    let mut out = Vec::with_capacity(len);
    let mut scratch = [0 as jbyte; 8192];
    let mut copied = 0usize;
    while copied < len {
        let step = (len - copied).min(scratch.len());
        let start = match jsize::try_from(offset + copied) {
            Ok(s) => s,
            Err(_) => return None,
        };
        if env
            .get_byte_array_region(buf, start, &mut scratch[..step])
            .is_err()
        {
            let _ = env.exception_clear();
            return None;
        }
        out.extend(scratch[..step].iter().map(|&b| b as u8));
        copied += step;
    }
    Some(out)
}

fn to_jbyte_array(env: &mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    match env.byte_array_from_slice(bytes) {
        Ok(arr) => arr.into_raw(),
        Err(_) => {
            let _ = env.exception_clear();
            std::ptr::null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoXmltvNativeBridge_nativeParseXmltvUtf8(
    mut env: JNIEnv,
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
        if offset < 0 || length <= 0 || max_programs <= 0 {
            return std::ptr::null_mut();
        }
        let Some(raw) = read_jbyte_range_bounded(
            &mut env,
            &buf,
            offset as usize,
            Some(length as usize),
            MAX_XMLTV_BYTES,
            false,
        ) else {
            return std::ptr::null_mut();
        };
        let Some(wire) = xmltv_scan::parse_xmltv_utf8(
            &raw,
            now_ms,
            past_window_ms,
            future_window_ms,
            default_tz_offset_ms,
            max_programs as usize,
        ) else {
            return std::ptr::null_mut();
        };
        to_jbyte_array(&mut env, &wire)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoPlaylistNativeBridge_nativeParsePlaylistUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    max_lines: jint,
    max_channels: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_PLAYLIST_BYTES: usize = 8 * 1024 * 1024;
        if max_lines <= 0 || max_channels <= 0 {
            return std::ptr::null_mut();
        }
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_PLAYLIST_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let Some(wire) = playlist_scan::parse_playlist_utf8(
            &raw,
            max_lines as usize,
            max_channels as usize,
        ) else {
            return std::ptr::null_mut();
        };
        to_jbyte_array(&mut env, &wire)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoDanmakuNativeBridge_nativeParseDanmakuXmlUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    max_comments: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_DANMAKU_BYTES: usize = 8 * 1024 * 1024;
        if max_comments <= 0 {
            return std::ptr::null_mut();
        }
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_DANMAKU_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let Some(wire) = danmaku_scan::parse_danmaku_xml_utf8(&raw, max_comments as usize) else {
            return std::ptr::null_mut();
        };
        to_jbyte_array(&mut env, &wire)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoDanmakuNativeBridge_nativeParseDanmakuJsonUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    max_comments: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_DANMAKU_BYTES: usize = 8 * 1024 * 1024;
        if max_comments <= 0 {
            return std::ptr::null_mut();
        }
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_DANMAKU_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let Some(wire) = danmaku_scan::parse_danmaku_json_utf8(&raw, max_comments as usize) else {
            return std::ptr::null_mut();
        };
        to_jbyte_array(&mut env, &wire)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoHlsNativeBridge_nativeFindTsSyncOffset(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    length: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_TS_PROBE: usize = 64 * 1024;
        if buf.is_null() || length <= 0 {
            return 0;
        }
        let arr_len_raw = match env.get_array_length(&buf) {
            Ok(n) if n > 0 => n as usize,
            Ok(_) => return 0,
            Err(_) => {
                let _ = env.exception_clear();
                return -1;
            }
        };
        let lim = (length as usize).min(arr_len_raw).min(MAX_TS_PROBE);
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, Some(lim), MAX_TS_PROBE, false)
        else {
            return -1;
        };
        hls_scan::find_ts_sync_offset(&raw) as jint
    }));
    result.unwrap_or(-1)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoHlsNativeBridge_nativeStripVodAdsUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    base_url: JString,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_HLS_BYTES: usize = 8 * 1024 * 1024;
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_HLS_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let base = read_jstring(&mut env, base_url).unwrap_or_default();
        let Some(out) = hls_scan::strip_vod_ads_utf8(&raw, &base) else {
            return std::ptr::null_mut();
        };
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoConfigNativeBridge_nativeDecodeBase64Range(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    start: jint,
    end: jint,
    max_out: jint,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_INPUT_BYTES: usize = 32 * 1024 * 1024;
        if start < 0 || end < start || max_out <= 0 {
            return std::ptr::null_mut();
        }
        let s = start as usize;
        let range_len = (end as usize) - s;
        let Some(raw) =
            read_jbyte_range_bounded(&mut env, &buf, s, Some(range_len), MAX_INPUT_BYTES, true)
        else {
            return std::ptr::null_mut();
        };
        let out = config_scan::decode_base64_range(&raw, 0, raw.len(), max_out as usize);
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoConfigNativeBridge_nativeStripJsoncUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_JSONC_BYTES: usize = 16 * 1024 * 1024;
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_JSONC_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let out = config_scan::strip_jsonc_utf8(&raw);
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoSubtitleNativeBridge_nativeShiftSubtitleTimestamps(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    is_ass: jboolean,
    delay_ms: jlong,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_SUB_BYTES: usize = 16 * 1024 * 1024;
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_SUB_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let out = subtitle_scan::shift_timestamps_utf8(&raw, is_ass == JNI_TRUE, delay_ms as i64);
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoSubtitleNativeBridge_nativeSanitizeCueUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_CUE_BYTES: usize = 512 * 1024;
        let Some(raw) = read_jbyte_range_bounded(&mut env, &buf, 0, None, MAX_CUE_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let out = subtitle_scan::sanitize_cue_utf8(&raw);
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoNfoNativeBridge_nativeParseNfoMetadata(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(raw) =
            read_jbyte_range_bounded(&mut env, &buf, 0, None, nfo_scan::MAX_NFO_BYTES, false)
        else {
            return std::ptr::null_mut();
        };
        let out = nfo_scan::parse_nfo_metadata_utf8(&raw);
        if out.is_empty() {
            return std::ptr::null_mut();
        }
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoHtmlNativeBridge_nativeStripHtmlSnippetUtf8(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(raw) =
            read_jbyte_range_bounded(&mut env, &buf, 0, None, html_scan::MAX_HTML_BYTES, true)
        else {
            return std::ptr::null_mut();
        };
        let out = html_scan::strip_html_snippet_utf8(&raw);
        to_jbyte_array(&mut env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}
