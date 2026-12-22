// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//! Pure-safe, zero-UTF16-heap streaming XMLTV scanner for Android TV EPG.
//!
//! Scans raw UTF-8 XMLTV bytes directly in Rust (skipping out-of-window `<programme>` entries
//! with zero JVM object allocation) and packs matching channels + programmes into a compact
//! little-endian binary wire buffer (`XTV1`) for fast single-pass decoding in `LiveEpgService`.

const MAGIC: &[u8; 4] = b"XTV1";
const MAX_OUTPUT_BYTES: usize = 16 * 1024 * 1024;
const MAX_CHANNEL_STR_BYTES: usize = 512;
const MAX_TEXT_STR_BYTES: usize = 4096;

#[derive(Debug)]
struct ChannelRec {
    id: Vec<u8>,
    display_names: Vec<Vec<u8>>,
}

#[derive(Debug)]
struct ProgramRec {
    channel_id: Vec<u8>,
    start_ms: i64,
    stop_ms: i64,
    title: Vec<u8>,
    desc: Vec<u8>,
}

/// Scans UTF-8 XMLTV bytes and returns a packed `XTV1` binary buffer, or `None` if input is empty
/// or exceeds bounds.
pub fn parse_xmltv_utf8(
    input: &[u8],
    now_ms: i64,
    past_window_ms: i64,
    future_window_ms: i64,
    default_tz_offset_ms: i64,
    max_programs: usize,
) -> Option<Vec<u8>> {
    if input.is_empty() || max_programs == 0 {
        return None;
    }
    let min_start = now_ms.saturating_sub(past_window_ms);
    let max_start = now_ms.saturating_add(future_window_ms);

    let mut channels: Vec<ChannelRec> = Vec::with_capacity(256);
    let mut programs: Vec<ProgramRec> = Vec::with_capacity(1024);

    const MAX_CHANNELS: usize = 20_000;
    // 1. Parse <channel id="..."> ... <display-name>...</display-name> </channel>
    let mut pos = 0usize;
    let len = input.len();
    while pos < len && channels.len() < MAX_CHANNELS {
        let Some(ch_start) = find_open_tag(input, b"<channel", pos) else {
            break;
        };
        let Some(ch_tag_end) = find_byte(input, b'>', ch_start) else {
            break;
        };
        let self_closing = ch_tag_end > ch_start && input[ch_tag_end - 1] == b'/';
        let ch_header_end = if self_closing { ch_tag_end - 1 } else { ch_tag_end };
        let id = extract_attr(input, ch_start, ch_header_end, b"id");
        if self_closing {
            if !id.is_empty() {
                channels.push(ChannelRec {
                    id: clamp_utf8(id, MAX_CHANNEL_STR_BYTES),
                    display_names: Vec::new(),
                });
            }
            pos = ch_tag_end + 1;
            continue;
        }
        let Some(ch_close) = find_close_tag(input, b"</channel>", ch_tag_end) else {
            break;
        };
        if !id.is_empty() {
            let mut dns: Vec<Vec<u8>> = Vec::with_capacity(4);
            let inner = &input[ch_tag_end + 1..ch_close];
            let mut dn_pos = 0usize;
            while dn_pos < inner.len() {
                let Some(dn_start) = find_open_tag(inner, b"<display-name", dn_pos) else {
                    break;
                };
                let Some(dn_open_end) = find_byte(inner, b'>', dn_start) else {
                    break;
                };
                if dn_open_end > dn_start && inner[dn_open_end - 1] == b'/' {
                    dn_pos = dn_open_end + 1;
                    continue;
                }
                let Some(dn_close) = find_close_tag(inner, b"</display-name>", dn_open_end) else {
                    break;
                };
                let display = trim_ascii_ws(&unescape_xml(&inner[dn_open_end + 1..dn_close]));
                if !display.is_empty() {
                    dns.push(clamp_utf8(display, MAX_CHANNEL_STR_BYTES));
                }
                dn_pos = dn_close + 15;
            }
            channels.push(ChannelRec {
                id: clamp_utf8(id, MAX_CHANNEL_STR_BYTES),
                display_names: dns,
            });
        }
        pos = ch_close + 10;
    }

    // 2. Parse <programme start="..." stop="..." channel="..."> <title>...</title> <desc>...</desc>
    pos = 0;
    while pos < len && programs.len() < max_programs {
        let Some(p_start) = find_open_tag(input, b"<programme", pos) else {
            break;
        };
        let Some(p_tag_end) = find_byte(input, b'>', p_start) else {
            break;
        };
        if p_tag_end > p_start && input[p_tag_end - 1] == b'/' {
            pos = p_tag_end + 1;
            continue;
        }
        let Some(p_close) = find_close_tag(input, b"</programme>", p_tag_end) else {
            break;
        };
        let start_raw = extract_attr(input, p_start, p_tag_end, b"start");
        let start_ms = parse_xmltv_time(&start_raw, default_tz_offset_ms);
        if start_ms > 0 && start_ms >= min_start && start_ms <= max_start {
            let channel_id = extract_attr(input, p_start, p_tag_end, b"channel");
            if !channel_id.is_empty() {
                let stop_raw = extract_attr(input, p_start, p_tag_end, b"stop");
                let stop_ms = parse_xmltv_time(&stop_raw, default_tz_offset_ms);
                let inner = &input[p_tag_end + 1..p_close];
                let title = extract_first_element_text(inner, b"<title", b"</title>");
                if !title.is_empty() {
                    let desc = extract_first_element_text(inner, b"<desc", b"</desc>");
                    programs.push(ProgramRec {
                        channel_id: clamp_utf8(channel_id, MAX_CHANNEL_STR_BYTES),
                        start_ms,
                        stop_ms,
                        title: clamp_utf8(title, MAX_TEXT_STR_BYTES),
                        desc: clamp_utf8(desc, MAX_TEXT_STR_BYTES),
                    });
                }
            }
        }
        pos = p_close + 12;
    }

    encode_wire(&channels, &programs)
}

fn encode_wire(channels: &[ChannelRec], programs: &[ProgramRec]) -> Option<Vec<u8>> {
    let est = 12usize
        .saturating_add(channels.len().saturating_mul(32))
        .saturating_add(programs.len().saturating_mul(64))
        .min(MAX_OUTPUT_BYTES);
    let mut out = Vec::with_capacity(est);
    out.extend_from_slice(MAGIC);
    out.extend_from_slice(&(channels.len() as u32).to_le_bytes());
    out.extend_from_slice(&(programs.len() as u32).to_le_bytes());

    for ch in channels {
        if out.len() > MAX_OUTPUT_BYTES {
            return None;
        }
        push_len_bytes(&mut out, &ch.id)?;
        let dn_count = ch.display_names.len().min(u16::MAX as usize) as u16;
        out.extend_from_slice(&dn_count.to_le_bytes());
        for dn in ch.display_names.iter().take(dn_count as usize) {
            push_len_bytes(&mut out, dn)?;
        }
    }

    for p in programs {
        if out.len() > MAX_OUTPUT_BYTES {
            return None;
        }
        push_len_bytes(&mut out, &p.channel_id)?;
        out.extend_from_slice(&p.start_ms.to_le_bytes());
        out.extend_from_slice(&p.stop_ms.to_le_bytes());
        push_len_bytes(&mut out, &p.title)?;
        push_len_bytes(&mut out, &p.desc)?;
    }
    Some(out)
}

fn push_len_bytes(out: &mut Vec<u8>, bytes: &[u8]) -> Option<()> {
    let n = bytes.len();
    if n > u16::MAX as usize {
        return None;
    }
    out.extend_from_slice(&(n as u16).to_le_bytes());
    out.extend_from_slice(bytes);
    Some(())
}

fn find_byte(haystack: &[u8], needle: u8, from: usize) -> Option<usize> {
    if from >= haystack.len() {
        return None;
    }
    haystack[from..]
        .iter()
        .position(|&b| b == needle)
        .map(|rel| from + rel)
}

fn eq_ascii_ci(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b.iter()).all(|(&x, &y)| x.eq_ignore_ascii_case(&y))
}

fn find_open_tag(haystack: &[u8], tag_lower: &[u8], mut from: usize) -> Option<usize> {
    let tlen = tag_lower.len();
    let hlen = haystack.len();
    while from + tlen <= hlen {
        let Some(lt) = find_byte(haystack, b'<', from) else {
            return None;
        };
        if lt + tlen > hlen {
            return None;
        }
        if eq_ascii_ci(&haystack[lt..lt + tlen], tag_lower) {
            let after = lt + tlen;
            if after == hlen
                || matches!(haystack[after], b' ' | b'\t' | b'\r' | b'\n' | b'>' | b'/')
            {
                return Some(lt);
            }
        }
        from = lt + 1;
    }
    None
}

fn find_close_tag(haystack: &[u8], close_lower: &[u8], mut from: usize) -> Option<usize> {
    let clen = close_lower.len();
    let hlen = haystack.len();
    while from + clen <= hlen {
        let Some(lt) = find_byte(haystack, b'<', from) else {
            return None;
        };
        if lt + clen > hlen {
            return None;
        }
        if eq_ascii_ci(&haystack[lt..lt + clen], close_lower) {
            return Some(lt);
        }
        from = lt + 1;
    }
    None
}

fn extract_attr(haystack: &[u8], start: usize, end: usize, name_lower: &[u8]) -> Vec<u8> {
    let nlen = name_lower.len();
    if end <= start + nlen + 2 || end > haystack.len() {
        return Vec::new();
    }
    let slice = &haystack[start..end];
    let mut i = 1usize; // skip '<'
    let slen = slice.len();
    while i + nlen + 1 < slen {
        let b = slice[i];
        if b.eq_ignore_ascii_case(&name_lower[0]) {
            let boundary_ok = matches!(slice[i - 1], b' ' | b'\t' | b'\r' | b'\n');
            if boundary_ok && eq_ascii_ci(&slice[i..i + nlen], name_lower) {
                let mut p = i + nlen;
                while p < slen && matches!(slice[p], b' ' | b'\t' | b'\r' | b'\n') {
                    p += 1;
                }
                if p < slen && slice[p] == b'=' {
                    p += 1;
                    while p < slen && matches!(slice[p], b' ' | b'\t' | b'\r' | b'\n') {
                        p += 1;
                    }
                    if p < slen && (slice[p] == b'"' || slice[p] == b'\'') {
                        let quote = slice[p];
                        let val_start = p + 1;
                        if let Some(rel_end) = slice[val_start..].iter().position(|&c| c == quote) {
                            return trim_ascii_ws(&unescape_xml(&slice[val_start..val_start + rel_end]));
                        }
                    }
                }
            }
        }
        i += 1;
    }
    Vec::new()
}

fn extract_first_element_text(inner: &[u8], open_tag: &[u8], close_tag: &[u8]) -> Vec<u8> {
    let Some(start) = find_open_tag(inner, open_tag, 0) else {
        return Vec::new();
    };
    let Some(open_end) = find_byte(inner, b'>', start) else {
        return Vec::new();
    };
    if open_end > start && inner[open_end - 1] == b'/' {
        return Vec::new();
    }
    let Some(close) = find_close_tag(inner, close_tag, open_end) else {
        return Vec::new();
    };
    trim_ascii_ws(&unescape_xml(&inner[open_end + 1..close]))
}

fn trim_ascii_ws(bytes: &[u8]) -> Vec<u8> {
    let mut s = 0usize;
    let mut e = bytes.len();
    while s < e && bytes[s] <= b' ' {
        s += 1;
    }
    while e > s && bytes[e - 1] <= b' ' {
        e -= 1;
    }
    bytes[s..e].to_vec()
}

fn clamp_utf8(bytes: Vec<u8>, max_bytes: usize) -> Vec<u8> {
    if bytes.len() <= max_bytes {
        return bytes;
    }
    let mut end = max_bytes;
    // Do not split a multi-byte UTF-8 continuation byte (0b10xxxxxx).
    while end > 0 && (bytes[end] & 0xC0) == 0x80 {
        end -= 1;
    }
    bytes[..end].to_vec()
}

fn unescape_xml(raw: &[u8]) -> Vec<u8> {
    if !raw.contains(&b'&') {
        return raw.to_vec();
    }
    let mut out = Vec::with_capacity(raw.len());
    let mut i = 0usize;
    let n = raw.len();
    while i < n {
        if raw[i] == b'&' {
            let max_semi = (i + 12).min(n);
            if let Some(rel) = raw[i + 1..max_semi].iter().position(|&b| b == b';') {
                let ent = &raw[i + 1..i + 1 + rel];
                if let Some(decoded) = decode_entity(ent) {
                    out.extend_from_slice(&decoded);
                    i = i + 2 + rel;
                    continue;
                }
            }
        }
        out.push(raw[i]);
        i += 1;
    }
    out
}

fn decode_entity(ent: &[u8]) -> Option<Vec<u8>> {
    match ent {
        b"amp" => Some(vec![b'&']),
        b"lt" => Some(vec![b'<']),
        b"gt" => Some(vec![b'>']),
        b"quot" => Some(vec![b'"']),
        b"apos" => Some(vec![b'\'']),
        _ if ent.starts_with(b"#x") || ent.starts_with(b"#X") => {
            let s = std::str::from_utf8(&ent[2..]).ok()?;
            let cp = u32::from_str_radix(s, 16).ok()?;
            let ch = char::from_u32(cp)?;
            let mut buf = [0u8; 4];
            Some(ch.encode_utf8(&mut buf).as_bytes().to_vec())
        }
        _ if ent.starts_with(b"#") => {
            let s = std::str::from_utf8(&ent[1..]).ok()?;
            let cp = s.parse::<u32>().ok()?;
            let ch = char::from_u32(cp)?;
            let mut buf = [0u8; 4];
            Some(ch.encode_utf8(&mut buf).as_bytes().to_vec())
        }
        _ => None,
    }
}

fn read_digits(raw: &[u8], offset: usize, count: usize) -> Option<i32> {
    if offset + count > raw.len() {
        return None;
    }
    let mut val = 0i32;
    for &b in &raw[offset..offset + count] {
        if !b.is_ascii_digit() {
            return None;
        }
        val = val * 10 + (b - b'0') as i32;
    }
    Some(val)
}

fn days_from_civil(y: i32, m: i32, d: i32) -> i64 {
    let yr = if m <= 2 { y - 1 } else { y };
    let era = if yr >= 0 { yr } else { yr - 399 } / 400;
    let yoe = yr - era * 400;
    let doy = (153 * (m + if m > 2 { -3 } else { 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    (era as i64) * 146_097 + (doe as i64) - 719_468
}

/// Fast integer-math XMLTV timestamp parser matching `LiveEpgService.parseXmltvTime`.
pub fn parse_xmltv_time(raw: &[u8], default_tz_offset_ms: i64) -> i64 {
    let len = raw.len();
    let mut i = 0usize;
    while i < len && raw[i] <= b' ' {
        i += 1;
    }
    if len.saturating_sub(i) < 12 {
        return 0;
    }
    let Some(year) = read_digits(raw, i, 4) else {
        return 0;
    };
    if year < 1900 {
        return 0;
    }
    i += 4;
    if i < len && (raw[i] == b'-' || raw[i] == b'/') {
        i += 1;
    }
    let Some(month) = read_digits(raw, i, 2) else {
        return 0;
    };
    if !(1..=12).contains(&month) {
        return 0;
    }
    i += 2;
    if i < len && (raw[i] == b'-' || raw[i] == b'/') {
        i += 1;
    }
    let Some(day) = read_digits(raw, i, 2) else {
        return 0;
    };
    if !(1..=31).contains(&day) {
        return 0;
    }
    i += 2;
    if i < len && matches!(raw[i], b'T' | b't' | b' ') {
        i += 1;
    }
    let Some(hour) = read_digits(raw, i, 2) else {
        return 0;
    };
    if !(0..=24).contains(&hour) {
        return 0;
    }
    i += 2;
    if i < len && raw[i] == b':' {
        i += 1;
    }
    let Some(min) = read_digits(raw, i, 2) else {
        return 0;
    };
    if !(0..=59).contains(&min) {
        return 0;
    }
    i += 2;
    let mut sec = 0i32;
    if i < len && raw[i] == b':' {
        i += 1;
    }
    if i + 2 <= len && raw[i].is_ascii_digit() && raw[i + 1].is_ascii_digit() {
        let s = (raw[i] - b'0') as i32 * 10 + (raw[i + 1] - b'0') as i32;
        if s > 59 {
            return 0;
        }
        sec = s;
        i += 2;
    }
    while i < len && raw[i] <= b' ' {
        i += 1;
    }
    let utc_like_ms = days_from_civil(year, month, day) * 86_400_000
        + ((hour as i64) * 3600 + (min as i64) * 60 + (sec as i64)) * 1000;
    if i >= len {
        return utc_like_ms - default_tz_offset_ms;
    }
    let tc = raw[i];
    if tc == b'+' || tc == b'-' {
        let sign: i64 = if tc == b'+' { 1 } else { -1 };
        i += 1;
        let Some(tz_h) = read_digits(raw, i, 2) else {
            return 0;
        };
        if !(0..=23).contains(&tz_h) {
            return 0;
        }
        i += 2;
        if i < len && raw[i] == b':' {
            i += 1;
        }
        let Some(tz_m) = read_digits(raw, i, 2) else {
            return 0;
        };
        if !(0..=59).contains(&tz_m) {
            return 0;
        }
        let offset_ms = sign * ((tz_h as i64) * 60 + (tz_m as i64)) * 60_000;
        return utc_like_ms - offset_ms;
    }
    if matches!(tc, b'Z' | b'z')
        || (i + 3 <= len && (eq_ascii_ci(&raw[i..i + 3], b"utc") || eq_ascii_ci(&raw[i..i + 3], b"gmt")))
    {
        return utc_like_ms;
    }
    0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_channels_and_filters_window() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<tv>
  <channel id="cctv1"><display-name>CCTV-1 &amp; 综合</display-name></channel>
  <programme start="20261119190000 +0800" stop="20261119193000 +0800" channel="cctv1">
    <title>新闻联播</title><desc>每日要闻</desc>
  </programme>
  <programme start="20261101190000 +0800" stop="20261101193000 +0800" channel="cctv1">
    <title>过期节目</title>
  </programme>
</tv>"#.as_bytes();
        let now_ms = parse_xmltv_time(b"20261119191500 +0800", 8 * 3600_000);
        let wire = parse_xmltv_utf8(xml, now_ms, 86_400_000, 86_400_000, 8 * 3600_000, 100);
        assert!(wire.is_some());
        let buf = wire.as_ref().map(Vec::as_slice).unwrap_or(&[]);
        assert_eq!(&buf[0..4], b"XTV1");
        let ch_count = u32::from_le_bytes([buf[4], buf[5], buf[6], buf[7]]);
        let p_count = u32::from_le_bytes([buf[8], buf[9], buf[10], buf[11]]);
        assert_eq!(ch_count, 1);
        assert_eq!(p_count, 1);
    }
}
