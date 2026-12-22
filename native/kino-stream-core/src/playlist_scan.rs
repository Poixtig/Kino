// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only

//! Zero-allocation-storm, pure-safe Rust M3U / M3U8 / TXT live-channel playlist scanner.
//!
//! Designed for 32-bit Android TV (`armeabi-v7a`, 192 MB Java heap): avoids `String.split("\r?\n")`
//! allocating 60,000+ temporary `String` objects and running `M3U_ATTR` regexes on every `#EXTINF`
//! line. Scans raw UTF-8 bytes in a single pass and emits a compact little-endian `M3U1` binary
//! wire buffer decoded in a single pass by `KinoPlaylistNativeBridge.kt`.
//!
//! Safety invariants:
//! - Zero `unsafe`, zero `.unwrap()`, zero `.expect()`, zero `panic!()`.
//! - Strict bounds checks on line count, channel count, and per-field byte lengths.

use std::collections::HashMap;

const WIRE_MAGIC: [u8; 4] = *b"M3U1";

pub const STATUS_OK: u8 = 0;
pub const STATUS_TOO_MANY_LINES: u8 = 1;
pub const STATUS_TOO_MANY_CHANNELS: u8 = 2;

const FLAG_TRAILING_PENDING: u8 = 1 << 0;
const FLAG_IS_M3U: u8 = 1 << 1;

const MAX_FIELD_BYTES: usize = 4096;
const MAX_URL_BYTES: usize = 16384;
const MAX_KV_PER_ENTRY: usize = 64;
const MAX_CHANNELS_HARD_CAP: usize = 50_000;
const MAX_OUTPUT_BYTES: usize = 16 * 1024 * 1024;

struct PendingM3u {
    name: Vec<u8>,
    id: Vec<u8>,
    logo: Vec<u8>,
    attrs: Vec<(Vec<u8>, Vec<u8>)>,
}

struct ParsedEntry {
    group_idx: usize,
    name: Vec<u8>,
    id: Vec<u8>,
    logo: Vec<u8>,
    raw_url: Vec<u8>,
    attrs: Vec<(Vec<u8>, Vec<u8>)>,
    local_headers: Vec<(Vec<u8>, Vec<u8>)>,
    opts: Vec<(Vec<u8>, Vec<u8>)>,
}

#[inline]
fn trim_ascii(mut s: &[u8]) -> &[u8] {
    while let Some(&b) = s.first() {
        if b <= b' ' {
            s = &s[1..];
        } else {
            break;
        }
    }
    while let Some(&b) = s.last() {
        if b <= b' ' {
            s = &s[..s.len() - 1];
        } else {
            break;
        }
    }
    s
}

#[inline]
fn clamp_utf8(bytes: &[u8], max_bytes: usize) -> &[u8] {
    if bytes.len() <= max_bytes {
        return bytes;
    }
    let mut end = max_bytes;
    while end > 0 && (bytes[end] & 0xC0) == 0x80 {
        end -= 1;
    }
    &bytes[..end]
}

fn unquoted_comma(line: &[u8]) -> Option<usize> {
    let mut quote: u8 = 0;
    for (i, &b) in line.iter().enumerate() {
        if quote != 0 {
            if b == quote {
                quote = 0;
            }
        } else if b == b'"' || b == b'\'' {
            quote = b;
        } else if b == b',' {
            return Some(i);
        }
    }
    None
}

#[inline]
fn is_attr_key_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'_' || b == b'-'
}

fn upsert_kv(list: &mut Vec<(Vec<u8>, Vec<u8>)>, key: Vec<u8>, val: Vec<u8>) {
    for (k, v) in list.iter_mut() {
        if *k == key {
            *v = val;
            return;
        }
    }
    if list.len() < MAX_KV_PER_ENTRY {
        list.push((key, val));
    }
}

fn get_kv<'a>(list: &'a [(Vec<u8>, Vec<u8>)], key: &[u8]) -> Option<&'a [u8]> {
    for (k, v) in list.iter() {
        if k.as_slice() == key {
            return Some(v.as_slice());
        }
    }
    None
}

/// Parses `key="val" | key='val' | key=val` pairs from an `#EXTM3U` or `#EXTINF` metadata slice.
fn parse_m3u_attrs(src: &[u8]) -> Vec<(Vec<u8>, Vec<u8>)> {
    let mut out: Vec<(Vec<u8>, Vec<u8>)> = Vec::new();
    let n = src.len();
    let mut i = 0usize;
    while i < n {
        // Advance to start of an attribute key.
        while i < n && !is_attr_key_byte(src[i]) {
            i += 1;
        }
        if i >= n {
            break;
        }
        let key_start = i;
        while i < n && is_attr_key_byte(src[i]) {
            i += 1;
        }
        let key_end = i;
        let mut j = i;
        while j < n && src[j].is_ascii_whitespace() {
            j += 1;
        }
        if j >= n || src[j] != b'=' {
            continue;
        }
        j += 1;
        while j < n && src[j].is_ascii_whitespace() {
            j += 1;
        }
        if j >= n {
            break;
        }
        let val_slice: &[u8];
        if src[j] == b'"' || src[j] == b'\'' {
            let q = src[j];
            j += 1;
            let val_start = j;
            while j < n && src[j] != q {
                j += 1;
            }
            val_slice = &src[val_start..j];
            if j < n && src[j] == q {
                j += 1;
            }
        } else {
            let val_start = j;
            while j < n && !src[j].is_ascii_whitespace() {
                j += 1;
            }
            val_slice = &src[val_start..j];
        }
        let key_lower: Vec<u8> = src[key_start..key_end]
            .iter()
            .map(|b| b.to_ascii_lowercase())
            .collect();
        let val_clamped = clamp_utf8(val_slice, MAX_FIELD_BYTES).to_vec();
        upsert_kv(&mut out, key_lower, val_clamped);
        i = j;
    }
    out
}

fn push_u32_le(buf: &mut Vec<u8>, v: u32) {
    buf.extend_from_slice(&v.to_le_bytes());
}

fn push_u16_le(buf: &mut Vec<u8>, v: u16) {
    buf.extend_from_slice(&v.to_le_bytes());
}

fn push_len_bytes(buf: &mut Vec<u8>, data: &[u8]) {
    let len = data.len().min(u32::MAX as usize) as u32;
    push_u32_le(buf, len);
    buf.extend_from_slice(&data[..len as usize]);
}

fn encode_error_wire(status: u8) -> Vec<u8> {
    let mut out = Vec::with_capacity(14);
    out.extend_from_slice(&WIRE_MAGIC);
    out.push(status);
    out.push(0);
    push_u32_le(&mut out, 0);
    push_u32_le(&mut out, 0);
    out
}

fn has_extinf_line(body: &[u8]) -> bool {
    let mut pos = 0usize;
    let n = body.len();
    while pos < n {
        let mut end = pos;
        while end < n && body[end] != b'\n' {
            end += 1;
        }
        if trim_ascii(&body[pos..end]).starts_with(b"#EXTINF:") {
            return true;
        }
        pos = end + 1;
    }
    false
}

fn intern_group(
    groups: &mut Vec<Vec<u8>>,
    group_map: &mut HashMap<Vec<u8>, usize>,
    name: &[u8],
) -> usize {
    if let Some(&idx) = group_map.get(name) {
        return idx;
    }
    let idx = groups.len();
    let owned = name.to_vec();
    groups.push(owned.clone());
    group_map.insert(owned, idx);
    idx
}

pub fn parse_playlist_utf8(
    input: &[u8],
    max_lines: usize,
    max_channels: usize,
) -> Option<Vec<u8>> {
    if input.is_empty() || max_lines == 0 || max_channels == 0 {
        return None;
    }
    let channel_cap = max_channels.min(MAX_CHANNELS_HARD_CAP);
    // Strip UTF-8 BOM if present.
    let body = if input.len() >= 3 && input[0] == 0xEF && input[1] == 0xBB && input[2] == 0xBF {
        &input[3..]
    } else {
        input
    };
    let trimmed_body = trim_ascii(body);
    let is_m3u = trimmed_body.starts_with(b"#EXTM3U") || has_extinf_line(trimmed_body);

    let mut catalog_opts: Vec<(Vec<u8>, Vec<u8>)> = Vec::new();
    let mut entries: Vec<ParsedEntry> = Vec::new();
    let mut groups: Vec<Vec<u8>> = Vec::with_capacity(16);
    let mut group_map: HashMap<Vec<u8>, usize> = HashMap::with_capacity(16);
    let mut current_group_idx = intern_group(&mut groups, &mut group_map, "默认".as_bytes());
    let mut pending: Option<PendingM3u> = None;
    let mut local_headers: Vec<(Vec<u8>, Vec<u8>)> = Vec::new();
    let mut opts: Vec<(Vec<u8>, Vec<u8>)> = Vec::new();

    let mut line_count: usize = 0;
    let mut pos: usize = 0;
    let n = trimmed_body.len();

    while pos <= n {
        let line_start = pos;
        while pos < n && trimmed_body[pos] != b'\n' {
            pos += 1;
        }
        let mut line_end = pos;
        if line_end > line_start && trimmed_body[line_end - 1] == b'\r' {
            line_end -= 1;
        }
        line_count += 1;
        if line_count > max_lines {
            return Some(encode_error_wire(STATUS_TOO_MANY_LINES));
        }
        let line = trim_ascii(&trimmed_body[line_start..line_end]);
        let done = pos >= n;
        pos += 1;

        if line.is_empty() {
            if done {
                break;
            }
            continue;
        }

        if line.starts_with(b"#EXTM3U") {
            for (k, v) in parse_m3u_attrs(line) {
                upsert_kv(&mut catalog_opts, k, v);
            }
        } else if line.starts_with(b"#EXTINF:") {
            // Reset per-channel headers/opts so dropped #EXTINF entries cannot bleed cookies to the next channel.
            local_headers.clear();
            opts.clear();
            let comma = unquoted_comma(line);
            let metadata = match comma {
                Some(idx) => &line[..idx],
                None => line,
            };
            let trailing = match comma {
                Some(idx) => trim_ascii(&line[idx + 1..]),
                None => &[][..],
            };
            let attrs = parse_m3u_attrs(metadata);
            let name = if !trailing.is_empty() {
                clamp_utf8(trailing, MAX_FIELD_BYTES).to_vec()
            } else if let Some(tvg_name) = get_kv(&attrs, b"tvg-name") {
                let tn = trim_ascii(tvg_name);
                if !tn.is_empty() {
                    clamp_utf8(tn, MAX_FIELD_BYTES).to_vec()
                } else {
                    "未命名频道".as_bytes().to_vec()
                }
            } else {
                "未命名频道".as_bytes().to_vec()
            };
            let logo = get_kv(&attrs, b"tvg-logo").unwrap_or(&[]).to_vec();
            let id = get_kv(&attrs, b"tvg-id").unwrap_or(&[]).to_vec();
            let grp = match get_kv(&attrs, b"group-title") {
                Some(g) => g,
                None => "默认".as_bytes(),
            };
            current_group_idx = intern_group(&mut groups, &mut group_map, grp);
            pending = Some(PendingM3u {
                name,
                id,
                logo,
                attrs,
            });
        } else if line.starts_with(b"#EXTGRP:") {
            let grp = clamp_utf8(trim_ascii(&line[8..]), MAX_FIELD_BYTES);
            current_group_idx = intern_group(&mut groups, &mut group_map, grp);
        } else if line.starts_with(b"#EXTVLCOPT:") {
            let option = &line[11..];
            if let Some(eq) = option.iter().position(|&b| b == b'=') {
                if eq > 0 {
                    let key = trim_ascii(&option[..eq]);
                    let val = trim_ascii(&option[eq + 1..]);
                    let k_vec = clamp_utf8(key, MAX_FIELD_BYTES).to_vec();
                    let v_vec = clamp_utf8(val, MAX_FIELD_BYTES).to_vec();
                    upsert_kv(&mut opts, k_vec, v_vec.clone());
                    if key.eq_ignore_ascii_case(b"http-user-agent") {
                        upsert_kv(&mut local_headers, b"User-Agent".to_vec(), v_vec);
                    } else if key.eq_ignore_ascii_case(b"http-referrer")
                        || key.eq_ignore_ascii_case(b"http-referer")
                    {
                        upsert_kv(&mut local_headers, b"Referer".to_vec(), v_vec);
                    } else if key.eq_ignore_ascii_case(b"http-cookie") {
                        upsert_kv(&mut local_headers, b"Cookie".to_vec(), v_vec);
                    }
                }
            }
        } else if line.starts_with(b"#KODIPROP:") {
            let option = &line[10..];
            if let Some(eq) = option.iter().position(|&b| b == b'=') {
                if eq > 0 {
                    let k_vec = clamp_utf8(&option[..eq], MAX_FIELD_BYTES).to_vec();
                    let v_vec = clamp_utf8(&option[eq + 1..], MAX_FIELD_BYTES).to_vec();
                    upsert_kv(&mut opts, k_vec, v_vec);
                }
            }
        } else if line.starts_with(b"#") {
            // Skip other comments.
        } else if is_m3u {
            let p = match pending.take() {
                Some(p) => p,
                None => PendingM3u {
                    name: format!("频道 {}", entries.len() + 1).into_bytes(),
                    id: Vec::new(),
                    logo: Vec::new(),
                    attrs: Vec::new(),
                },
            };
            if entries.len() >= channel_cap {
                return Some(encode_error_wire(STATUS_TOO_MANY_CHANNELS));
            }
            entries.push(ParsedEntry {
                group_idx: current_group_idx,
                name: p.name,
                id: p.id,
                logo: p.logo,
                raw_url: clamp_utf8(line, MAX_URL_BYTES).to_vec(),
                attrs: p.attrs,
                local_headers: std::mem::take(&mut local_headers),
                opts: std::mem::take(&mut opts),
            });
        } else if let Some(comma) = line.iter().position(|&b| b == b',') {
            if comma > 0 {
                let name = trim_ascii(&line[..comma]);
                let address = trim_ascii(&line[comma + 1..]);
                if address.eq_ignore_ascii_case(b"#genre#") {
                    let grp = clamp_utf8(name, MAX_FIELD_BYTES);
                    current_group_idx = intern_group(&mut groups, &mut group_map, grp);
                } else {
                    if entries.len() >= channel_cap {
                        return Some(encode_error_wire(STATUS_TOO_MANY_CHANNELS));
                    }
                    entries.push(ParsedEntry {
                        group_idx: current_group_idx,
                        name: clamp_utf8(name, MAX_FIELD_BYTES).to_vec(),
                        id: Vec::new(),
                        logo: Vec::new(),
                        raw_url: clamp_utf8(address, MAX_URL_BYTES).to_vec(),
                        attrs: Vec::new(),
                        local_headers: Vec::new(),
                        opts: Vec::new(),
                    });
                }
            }
        }

        if done {
            break;
        }
    }

    let mut flags: u8 = 0;
    if pending.is_some() {
        flags |= FLAG_TRAILING_PENDING;
    }
    if is_m3u {
        flags |= FLAG_IS_M3U;
    }

    let est = 64usize
        .saturating_add(entries.len().saturating_mul(96))
        .min(MAX_OUTPUT_BYTES);
    let mut wire = Vec::with_capacity(est);
    wire.extend_from_slice(&WIRE_MAGIC);
    wire.push(STATUS_OK);
    wire.push(flags);
    push_u32_le(&mut wire, catalog_opts.len() as u32);
    push_u32_le(&mut wire, entries.len() as u32);

    for (k, v) in &catalog_opts {
        if wire.len() > MAX_OUTPUT_BYTES {
            return Some(encode_error_wire(STATUS_TOO_MANY_CHANNELS));
        }
        push_len_bytes(&mut wire, k);
        push_len_bytes(&mut wire, v);
    }
    for e in &entries {
        if wire.len() > MAX_OUTPUT_BYTES {
            return Some(encode_error_wire(STATUS_TOO_MANY_CHANNELS));
        }
        let grp = groups.get(e.group_idx).map(Vec::as_slice).unwrap_or(&[]);
        push_len_bytes(&mut wire, grp);
        push_len_bytes(&mut wire, &e.name);
        push_len_bytes(&mut wire, &e.id);
        push_len_bytes(&mut wire, &e.logo);
        push_len_bytes(&mut wire, &e.raw_url);
        push_u16_le(&mut wire, e.attrs.len().min(u16::MAX as usize) as u16);
        for (k, v) in &e.attrs {
            push_len_bytes(&mut wire, k);
            push_len_bytes(&mut wire, v);
        }
        push_u16_le(
            &mut wire,
            e.local_headers.len().min(u16::MAX as usize) as u16,
        );
        for (k, v) in &e.local_headers {
            push_len_bytes(&mut wire, k);
            push_len_bytes(&mut wire, v);
        }
        push_u16_le(&mut wire, e.opts.len().min(u16::MAX as usize) as u16);
        for (k, v) in &e.opts {
            push_len_bytes(&mut wire, k);
            push_len_bytes(&mut wire, v);
        }
    }

    if wire.len() > MAX_OUTPUT_BYTES {
        return Some(encode_error_wire(STATUS_TOO_MANY_CHANNELS));
    }
    Some(wire)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_m3u_and_txt_playlists() {
        let m3u = r#"#EXTM3U x-tvg-url="https://epg.example/guide.xml"
#EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV1" tvg-logo="https://img/1.png" group-title="央视",CCTV-1 综合
#EXTVLCOPT:http-user-agent=KinoTV/1.0
http://stream.example/cctv1.m3u8
"#
        .as_bytes();
        let wire = parse_playlist_utf8(m3u, 60_000, 12_000);
        assert!(wire.is_some());
        let buf = wire.as_ref().map(Vec::as_slice).unwrap_or(&[]);
        assert_eq!(&buf[0..4], b"M3U1");
        assert_eq!(buf[4], STATUS_OK);
        assert_eq!(u32::from_le_bytes([buf[6], buf[7], buf[8], buf[9]]), 1);
        assert_eq!(u32::from_le_bytes([buf[10], buf[11], buf[12], buf[13]]), 1);

        let txt = r#"央视,#genre#
CCTV-1,http://stream.example/cctv1.m3u8
CCTV-2,http://stream.example/cctv2.m3u8
"#
        .as_bytes();
        let wire2 = parse_playlist_utf8(txt, 60_000, 12_000);
        assert!(wire2.is_some());
        let buf2 = wire2.as_ref().map(Vec::as_slice).unwrap_or(&[]);
        assert_eq!(&buf2[0..4], b"M3U1");
        assert_eq!(buf2[4], STATUS_OK);
        assert_eq!(u32::from_le_bytes([buf2[10], buf2[11], buf2[12], buf2[13]]), 2);
    }
}
