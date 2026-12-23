// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use std::cell::RefCell;
use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jbyte, jint, jlong, jlongArray, jsize, jstring, JNI_TRUE};
use jni::JNIEnv;

use crate::{bluray_meta, iso_fs, iso_ts};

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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeFindBdav192SyncOffset(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    len: jint,
    max_scan_bytes: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_ISO_SCAN_BYTES: usize = 2 * 1024 * 1024;
        if buf.is_null() || len <= 0 || max_scan_bytes < 0 {
            return -1;
        }
        let Ok(arr_len) = env.get_array_length(&buf) else {
            let _ = env.exception_clear();
            return -2;
        };
        if arr_len <= 0 {
            return -1;
        }
        let clamped_len = (len as usize).min(arr_len as usize).min(MAX_ISO_SCAN_BYTES);
        ISO_JNI_SCRATCH.with(|cell| {
            let mut guard = cell.borrow_mut();
            let s = &mut *guard;
            s.raw_i8.resize(clamped_len, 0);
            if env.get_byte_array_region(&buf, 0, &mut s.raw_i8).is_err() {
                let _ = env.exception_clear();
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

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoIsoNativeBridge_nativeScanTsPatPmtAndCodec(
    mut env: JNIEnv,
    _class: JClass,
    buf: JByteArray,
    len: jint,
    is_bdav192: jboolean,
    sync_offset: jint,
) -> jstring {
    let result = catch_unwind(AssertUnwindSafe(|| {
        const MAX_ISO_SCAN_BYTES: usize = 2 * 1024 * 1024;
        if buf.is_null() || len <= 0 || sync_offset < 0 {
            return std::ptr::null_mut();
        }
        let Ok(arr_len) = env.get_array_length(&buf) else {
            let _ = env.exception_clear();
            return std::ptr::null_mut();
        };
        if arr_len <= 0 {
            return std::ptr::null_mut();
        }
        let clamped_len = (len as usize).min(arr_len as usize).min(MAX_ISO_SCAN_BYTES);
        ISO_JNI_SCRATCH.with(|cell| {
            let mut guard = cell.borrow_mut();
            let s = &mut *guard;
            s.raw_i8.resize(clamped_len, 0);
            if env.get_byte_array_region(&buf, 0, &mut s.raw_i8).is_err() {
                let _ = env.exception_clear();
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
            match env.new_string(wire) {
                Ok(s) => s.into_raw(),
                Err(_) => {
                    let _ = env.exception_clear();
                    std::ptr::null_mut()
                }
            }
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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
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

#[unsafe(no_mangle)]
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

