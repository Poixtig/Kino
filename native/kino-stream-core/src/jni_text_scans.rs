// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, JNI_TRUE};
use jni::JNIEnv;

use crate::{
    config_scan, danmaku_scan, hls_scan, html_scan, nfo_scan, playlist_scan, read_jstring,
    subtitle_scan, xmltv_scan,
};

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
pub extern "system" fn Java_com_poixtig_kino_media_KinoDanmakuNativeBridge_nativeParseDanmakuJsonUtf8(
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
        let Some(wire) = danmaku_scan::parse_danmaku_json_utf8(&raw, max_comments as usize) else {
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
