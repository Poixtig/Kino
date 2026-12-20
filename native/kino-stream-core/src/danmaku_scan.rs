// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only

//! Zero-DOM, pure-safe Rust XML danmaku (`<d p="time,mode,size,color,...">text</d>`) scanner.
//!
//! Replaces `DocumentBuilderFactory` W3C DOM tree construction (which allocates 40–60 MiB of DOM
//! nodes for 20,000 comments on 32-bit Android TV heaps) and catastrophic-backtracking fallback
//! regexes. Scans raw UTF-8 bytes in a single pass, unescapes XML/CDATA, strips control chars,
//! clamps to 180 Unicode scalars, sorts by `time_ms`, and emits a compact little-endian `DMK1`
//! binary wire buffer.
//!
//! Safety invariants:
//! - Zero `unsafe`, zero `.unwrap()`, zero `.expect()`, zero `panic!()`.

const WIRE_MAGIC: [u8; 4] = *b"DMK1";

pub const STATUS_OK: u8 = 0;
pub const STATUS_EXTERNAL_ENTITY: u8 = 1;

const MAX_TEXT_CHARS: usize = 180;

struct DanmakuEntry {
    time_ms: i64,
    mode: i32,
    color: i32,
    text: String,
}

fn contains_ascii_ci(haystack: &[u8], needle_upper: &[u8]) -> bool {
    let nl = needle_upper.len();
    if nl == 0 || nl > haystack.len() {
        return false;
    }
    let end = haystack.len() - nl;
    let first = needle_upper[0];
    let mut i = 0usize;
    while i <= end {
        if haystack[i].to_ascii_uppercase() == first {
            let mut matched = true;
            let mut k = 1usize;
            while k < nl {
                if haystack[i + k].to_ascii_uppercase() != needle_upper[k] {
                    matched = false;
                    break;
                }
                k += 1;
            }
            if matched {
                return true;
            }
        }
        i += 1;
    }
    false
}

fn find_closing_d_tag(src: &[u8], start: usize) -> Option<usize> {
    let n = src.len();
    let mut i = start;
    while i + 3 < n {
        if src[i] == b'<'
            && src[i + 1] == b'/'
            && (src[i + 2] == b'd' || src[i + 2] == b'D')
            && (src[i + 3] == b'>' || src[i + 3].is_ascii_whitespace())
        {
            return Some(i);
        }
        i += 1;
    }
    None
}

fn find_tag_end(src: &[u8], start: usize) -> Option<usize> {
    let mut quote: u8 = 0;
    let mut i = start;
    let n = src.len();
    while i < n {
        let b = src[i];
        if quote != 0 {
            if b == quote {
                quote = 0;
            }
        } else if b == b'"' || b == b'\'' {
            quote = b;
        } else if b == b'>' {
            return Some(i);
        }
        i += 1;
    }
    None
}

/// Extracts `p="..."` or `p='...'` attribute value from inside `<d ...>`.
fn extract_p_attr(attrs: &[u8]) -> Option<&[u8]> {
    let n = attrs.len();
    let mut i = 0usize;
    while i < n {
        while i < n && attrs[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= n {
            break;
        }
        let key_start = i;
        while i < n && !attrs[i].is_ascii_whitespace() && attrs[i] != b'=' {
            i += 1;
        }
        let key = &attrs[key_start..i];
        while i < n && attrs[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= n || attrs[i] != b'=' {
            continue;
        }
        i += 1;
        while i < n && attrs[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= n {
            break;
        }
        let val: &[u8];
        if attrs[i] == b'"' || attrs[i] == b'\'' {
            let q = attrs[i];
            i += 1;
            let vs = i;
            while i < n && attrs[i] != q {
                i += 1;
            }
            val = &attrs[vs..i];
            if i < n && attrs[i] == q {
                i += 1;
            }
        } else {
            let vs = i;
            while i < n && !attrs[i].is_ascii_whitespace() {
                i += 1;
            }
            val = &attrs[vs..i];
        }
        if key.len() == 1 && (key[0] == b'p' || key[0] == b'P') {
            return Some(val);
        }
    }
    None
}

fn parse_p_fields(p_bytes: &[u8]) -> Option<(i64, i32, i32)> {
    let p_str = std::str::from_utf8(p_bytes).ok()?;
    let mut it = p_str.split(',');
    let f0 = it.next()?.trim();
    let f1 = it.next()?.trim();
    let _f2 = it.next()?;
    let f3 = it.next()?.trim();
    let secs: f64 = f0.parse().ok()?;
    if !secs.is_finite() || secs < 0.0 {
        return None;
    }
    let time_ms = (secs * 1000.0) as i64;
    if time_ms < 0 {
        return None;
    }
    let mode: i32 = f1.parse().ok()?;
    let color: i32 = f3.parse().ok()?;
    Some((time_ms, mode, color))
}

fn unescape_and_clean_text(raw: &[u8]) -> Option<String> {
    let mut s = String::from_utf8_lossy(raw).into_owned();
    let trimmed = s.trim();
    if trimmed.is_empty() {
        return None;
    }
    // Strip CDATA wrapper(s) if present.
    if trimmed.starts_with("<![CDATA[") && trimmed.ends_with("]]>") && trimmed.len() >= 12 {
        s = trimmed[9..trimmed.len() - 3].to_string();
    } else if trimmed.contains("<![CDATA[") {
        s = trimmed.replace("<![CDATA[", "").replace("]]>", "");
    } else {
        s = trimmed.to_string();
    }
    if s.contains('&') {
        s = unescape_entities(&s);
    }
    let mut cleaned = String::with_capacity(s.len().min(MAX_TEXT_CHARS * 3));
    let mut char_count = 0usize;
    let mut has_non_ws = false;
    for ch in s.chars() {
        if char_count >= MAX_TEXT_CHARS {
            break;
        }
        let mapped = if ch.is_control() { ' ' } else { ch };
        if !mapped.is_whitespace() {
            has_non_ws = true;
        }
        cleaned.push(mapped);
        char_count += 1;
    }
    if !has_non_ws {
        return None;
    }
    Some(cleaned)
}

fn unescape_entities(src: &str) -> String {
    let bytes = src.as_bytes();
    let n = bytes.len();
    let mut out = String::with_capacity(n);
    let mut i = 0usize;
    while i < n {
        if bytes[i] == b'&' {
            if let Some(semi_rel) = bytes[i + 1..n.min(i + 12)].iter().position(|&b| b == b';') {
                let ent = &src[i + 1..i + 1 + semi_rel];
                let decoded: Option<char> = match ent {
                    "amp" => Some('&'),
                    "lt" => Some('<'),
                    "gt" => Some('>'),
                    "quot" => Some('"'),
                    "apos" => Some('\''),
                    _ if ent.starts_with("#x") || ent.starts_with("#X") => {
                        u32::from_str_radix(&ent[2..], 16)
                            .ok()
                            .and_then(char::from_u32)
                    }
                    _ if ent.starts_with('#') => {
                        ent[1..].parse::<u32>().ok().and_then(char::from_u32)
                    }
                    _ => None,
                };
                if let Some(ch) = decoded {
                    out.push(ch);
                    i += semi_rel + 2;
                    continue;
                }
            }
        }
        if let Some(ch) = src[i..].chars().next() {
            out.push(ch);
            i += ch.len_utf8();
        } else {
            break;
        }
    }
    out
}

pub fn parse_danmaku_xml_utf8(input: &[u8], max_comments: usize) -> Option<Vec<u8>> {
    if input.is_empty() || max_comments == 0 {
        return None;
    }
    if contains_ascii_ci(input, b"<!DOCTYPE") || contains_ascii_ci(input, b"<!ENTITY") {
        let mut wire = Vec::with_capacity(9);
        wire.extend_from_slice(&WIRE_MAGIC);
        wire.push(STATUS_EXTERNAL_ENTITY);
        wire.extend_from_slice(&0u32.to_le_bytes());
        return Some(wire);
    }

    let cap = max_comments.min(20_000);
    let mut entries: Vec<DanmakuEntry> = Vec::with_capacity(cap.min(2048));
    let n = input.len();
    let mut i = 0usize;

    while i + 3 < n && entries.len() < cap {
        if input[i] == b'<'
            && (input[i + 1] == b'd' || input[i + 1] == b'D')
            && input[i + 2].is_ascii_whitespace()
        {
            if let Some(tag_end) = find_tag_end(input, i + 3) {
                let attrs = &input[i + 3..tag_end];
                if let Some(close_pos) = find_closing_d_tag(input, tag_end + 1) {
                    if let Some(p_val) = extract_p_attr(attrs) {
                        if let Some((time_ms, mode, color)) = parse_p_fields(p_val) {
                            if let Some(text) = unescape_and_clean_text(&input[tag_end + 1..close_pos])
                            {
                                entries.push(DanmakuEntry {
                                    time_ms,
                                    mode,
                                    color,
                                    text,
                                });
                            }
                        }
                    }
                    i = close_pos + 4;
                    continue;
                } else {
                    i = tag_end + 1;
                    continue;
                }
            }
        }
        i += 1;
    }

    if entries.is_empty()
        && !contains_ascii_ci(input, b"<I")
        && !contains_ascii_ci(input, b"<PACKET")
        && !contains_ascii_ci(input, b"<DANMAKU")
    {
        return None;
    }

    entries.sort_by_key(|e| e.time_ms);

    let mut wire = Vec::with_capacity(9 + entries.len() * 36);
    wire.extend_from_slice(&WIRE_MAGIC);
    wire.push(STATUS_OK);
    wire.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for e in &entries {
        wire.extend_from_slice(&e.time_ms.to_le_bytes());
        wire.extend_from_slice(&e.mode.to_le_bytes());
        wire.extend_from_slice(&e.color.to_le_bytes());
        let tb = e.text.as_bytes();
        let tlen = tb.len().min(u16::MAX as usize) as u16;
        wire.extend_from_slice(&tlen.to_le_bytes());
        wire.extend_from_slice(&tb[..tlen as usize]);
    }
    Some(wire)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_sorts_and_unescapes_xml_danmaku() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?><i>
<d p="12.50,1,25,16777215,1700000000,0,abc,1">高能 &amp; 前方</d>
<d p="3.25,5,25,16711680,1700000001,0,def,2"><![CDATA[第一条]]></d>
</i>"#
            .as_bytes();
        let wire = parse_danmaku_xml_utf8(xml, 20_000);
        assert!(wire.is_some());
        let buf = wire.as_ref().map(Vec::as_slice).unwrap_or(&[]);
        assert_eq!(&buf[0..4], b"DMK1");
        assert_eq!(buf[4], STATUS_OK);
        assert_eq!(u32::from_le_bytes([buf[5], buf[6], buf[7], buf[8]]), 2);
        let first_time = i64::from_le_bytes([
            buf[9], buf[10], buf[11], buf[12], buf[13], buf[14], buf[15], buf[16],
        ]);
        assert_eq!(first_time, 3250);
    }

    #[test]
    fn rejects_external_entity() {
        let xml = r#"<!DOCTYPE foo><i/>"#.as_bytes();
        let wire = parse_danmaku_xml_utf8(xml, 20_000);
        let buf = wire.as_ref().map(Vec::as_slice).unwrap_or(&[]);
        assert_eq!(buf[4], STATUS_EXTERNAL_ENTITY);
    }
}
