// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only

//! Zero-GC single-pass UTF-8 subtitle timestamp shifter (SRT / WebVTT / ASS / SSA)
//! and ASS override tag sanitizer.
//!
//! Designed for 32-bit Android TV devices (192 MB heap) where regex-based
//! `Matcher.appendReplacement` on multi-megabyte bilingual ASS/SRT files triggers
//! heavy GC churn. Zero `unsafe`, zero panics, bounded memory.

#[inline]
fn is_ascii_digit(b: u8) -> bool {
    b.is_ascii_digit()
}

#[inline]
fn parse_2_digits(a: u8, b: u8) -> Option<u64> {
    if is_ascii_digit(a) && is_ascii_digit(b) {
        Some(((a - b'0') as u64) * 10 + ((b - b'0') as u64))
    } else {
        None
    }
}

#[inline]
fn parse_3_digits(a: u8, b: u8, c: u8) -> Option<u64> {
    if is_ascii_digit(a) && is_ascii_digit(b) && is_ascii_digit(c) {
        Some(((a - b'0') as u64) * 100 + ((b - b'0') as u64) * 10 + ((c - b'0') as u64))
    } else {
        None
    }
}

#[inline]
fn clamp_shifted_ms(base_ms: u64, delay_ms: i64) -> u64 {
    if delay_ms >= 0 {
        base_ms.saturating_add(delay_ms as u64)
    } else {
        base_ms.saturating_sub(delay_ms.unsigned_abs())
    }
}

fn push_2_digits(out: &mut Vec<u8>, v: u64) {
    out.push(b'0' + ((v / 10) % 10) as u8);
    out.push(b'0' + (v % 10) as u8);
}

fn push_3_digits(out: &mut Vec<u8>, v: u64) {
    out.push(b'0' + ((v / 100) % 10) as u8);
    out.push(b'0' + ((v / 10) % 10) as u8);
    out.push(b'0' + (v % 10) as u8);
}

fn push_u64_decimal(out: &mut Vec<u8>, mut v: u64) {
    if v == 0 {
        out.push(b'0');
        return;
    }
    let mut buf = [0u8; 20];
    let mut n = 0usize;
    while v > 0 && n < buf.len() {
        buf[n] = b'0' + (v % 10) as u8;
        v /= 10;
        n += 1;
    }
    while n > 0 {
        n -= 1;
        out.push(buf[n]);
    }
}

fn push_srt_time(out: &mut Vec<u8>, ms: u64, sep: u8) {
    let h = ms / 3_600_000;
    let m = (ms % 3_600_000) / 60_000;
    let s = (ms % 60_000) / 1_000;
    let rem = ms % 1_000;
    if h < 100 {
        push_2_digits(out, h);
    } else {
        push_u64_decimal(out, h);
    }
    out.push(b':');
    push_2_digits(out, m);
    out.push(b':');
    push_2_digits(out, s);
    out.push(sep);
    push_3_digits(out, rem);
}

fn push_ass_time(out: &mut Vec<u8>, ms: u64) {
    let h = ms / 3_600_000;
    let m = (ms % 3_600_000) / 60_000;
    let s = (ms % 60_000) / 1_000;
    let cs = (ms % 1_000) / 10;
    push_u64_decimal(out, h);
    out.push(b':');
    push_2_digits(out, m);
    out.push(b':');
    push_2_digits(out, s);
    out.push(b'.');
    push_2_digits(out, cs);
}

/// Parses `HH:MM:SS(,|.)mmm` at `bytes[pos..]`, returning `(ms, sep_byte, end_pos)`.
fn parse_srt_ts(bytes: &[u8], pos: usize) -> Option<(u64, u8, usize)> {
    if pos + 12 > bytes.len() {
        return None;
    }
    if bytes[pos + 2] != b':' || bytes[pos + 5] != b':' {
        return None;
    }
    let sep = bytes[pos + 8];
    if sep != b',' && sep != b'.' {
        return None;
    }
    let h = parse_2_digits(bytes[pos], bytes[pos + 1])?;
    let m = parse_2_digits(bytes[pos + 3], bytes[pos + 4])?;
    let s = parse_2_digits(bytes[pos + 6], bytes[pos + 7])?;
    let rem = parse_3_digits(bytes[pos + 9], bytes[pos + 10], bytes[pos + 11])?;
    let ms = (h * 3600 + m * 60 + s) * 1000 + rem;
    Some((ms, sep, pos + 12))
}

/// Parses `H{1,2}:MM:SS.cc` at `bytes[pos..]`, returning `(ms, end_pos)`.
fn parse_ass_ts(bytes: &[u8], pos: usize) -> Option<(u64, usize)> {
    if pos + 10 > bytes.len() || !is_ascii_digit(bytes[pos]) {
        return None;
    }
    let (h, colon1) = if bytes[pos + 1] == b':' {
        ((bytes[pos] - b'0') as u64, pos + 1)
    } else if pos + 11 <= bytes.len() && is_ascii_digit(bytes[pos + 1]) && bytes[pos + 2] == b':' {
        (parse_2_digits(bytes[pos], bytes[pos + 1])?, pos + 2)
    } else {
        return None;
    };
    if colon1 + 9 > bytes.len() {
        return None;
    }
    if bytes[colon1 + 3] != b':' || bytes[colon1 + 6] != b'.' {
        return None;
    }
    let m = parse_2_digits(bytes[colon1 + 1], bytes[colon1 + 2])?;
    let s = parse_2_digits(bytes[colon1 + 4], bytes[colon1 + 5])?;
    let cs = parse_2_digits(bytes[colon1 + 7], bytes[colon1 + 8])?;
    let ms = (h * 3600 + m * 60 + s) * 1000 + cs * 10;
    Some((ms, colon1 + 9))
}

#[inline]
fn is_ws(b: u8) -> bool {
    matches!(b, b' ' | b'\t' | b'\r' | b'\n' | 0x0b | 0x0c)
}

/// Shifts all SRT/WebVTT (`HH:MM:SS,mmm --> HH:MM:SS,mmm`) or ASS/SSA
/// (`Dialogue: N,H:MM:SS.cc,H:MM:SS.cc`) cue timestamps in a single byte pass.
pub fn shift_timestamps_utf8(raw: &[u8], is_ass: bool, delay_ms: i64) -> Vec<u8> {
    if raw.is_empty() || delay_ms == 0 {
        return raw.to_vec();
    }
    let mut out = Vec::with_capacity(raw.len().saturating_add(64));
    if is_ass {
        shift_ass_pass(raw, delay_ms, &mut out);
    } else {
        shift_srt_pass(raw, delay_ms, &mut out);
    }
    out
}

fn shift_srt_pass(raw: &[u8], delay_ms: i64, out: &mut Vec<u8>) {
    let n = raw.len();
    let mut i = 0usize;
    while i < n {
        if is_ascii_digit(raw[i]) {
            if let Some((t1, sep1, after_t1)) = parse_srt_ts(raw, i) {
                let mut arrow = after_t1;
                while arrow < n && is_ws(raw[arrow]) {
                    arrow += 1;
                }
                if arrow + 3 <= n
                    && raw[arrow] == b'-'
                    && raw[arrow + 1] == b'-'
                    && raw[arrow + 2] == b'>'
                {
                    let mut t2_start = arrow + 3;
                    while t2_start < n && is_ws(raw[t2_start]) {
                        t2_start += 1;
                    }
                    if let Some((t2, sep2, after_t2)) = parse_srt_ts(raw, t2_start) {
                        push_srt_time(out, clamp_shifted_ms(t1, delay_ms), sep1);
                        out.extend_from_slice(&raw[after_t1..t2_start]);
                        push_srt_time(out, clamp_shifted_ms(t2, delay_ms), sep2);
                        i = after_t2;
                        continue;
                    }
                }
            }
        }
        out.push(raw[i]);
        i += 1;
    }
}

fn shift_ass_pass(raw: &[u8], delay_ms: i64, out: &mut Vec<u8>) {
    const PREFIX: &[u8] = b"Dialogue:";
    let n = raw.len();
    let mut i = 0usize;
    while i < n {
        if raw[i] == b'D' && i + PREFIX.len() <= n && &raw[i..i + PREFIX.len()] == PREFIX {
            let mut p = i + PREFIX.len();
            while p < n && is_ws(raw[p]) {
                p += 1;
            }
            let layer_start = p;
            while p < n && is_ascii_digit(raw[p]) {
                p += 1;
            }
            if p > layer_start {
                while p < n && is_ws(raw[p]) {
                    p += 1;
                }
                if p < n && raw[p] == b',' {
                    p += 1;
                    while p < n && is_ws(raw[p]) {
                        p += 1;
                    }
                    let t1_start = p;
                    if let Some((t1, after_t1)) = parse_ass_ts(raw, t1_start) {
                        let mut c2 = after_t1;
                        while c2 < n && is_ws(raw[c2]) {
                            c2 += 1;
                        }
                        if c2 < n && raw[c2] == b',' {
                            c2 += 1;
                            while c2 < n && is_ws(raw[c2]) {
                                c2 += 1;
                            }
                            if let Some((t2, after_t2)) = parse_ass_ts(raw, c2) {
                                out.extend_from_slice(&raw[i..t1_start]);
                                push_ass_time(out, clamp_shifted_ms(t1, delay_ms));
                                out.extend_from_slice(&raw[after_t1..c2]);
                                push_ass_time(out, clamp_shifted_ms(t2, delay_ms));
                                i = after_t2;
                                continue;
                            }
                        }
                    }
                }
            }
        }
        out.push(raw[i]);
        i += 1;
    }
}

/// Inspects the contents inside an ASS override block `{...}` (exclusive of braces)
/// for `\p<N>` vector drawing mode switches (ignoring `\pos`, `\pbo`, etc.).
/// Returns `Some(true)` if drawing mode is turned on (`\p1..`), `Some(false)` if turned off (`\p0`),
/// or `None` if no `\p` switch is present.
fn detect_ass_drawing_switch(block: &[u8]) -> Option<bool> {
    let mut state: Option<bool> = None;
    let n = block.len();
    let mut i = 0usize;
    while i + 2 < n {
        if block[i] == b'\\' && block[i + 1] == b'p' && is_ascii_digit(block[i + 2]) {
            let mut j = i + 2;
            let mut non_zero = false;
            while j < n && is_ascii_digit(block[j]) {
                if block[j] != b'0' {
                    non_zero = true;
                }
                j += 1;
            }
            // Ensure next char is not ASCII letter (guards against malformed tags)
            if j >= n || !block[j].is_ascii_alphabetic() {
                state = Some(non_zero);
            }
            i = j;
            continue;
        }
        i += 1;
    }
    state
}

/// Returns true if `tag` (bytes inside `<...>`) is a residual inline subtitle HTML tag
/// (`i`, `b`, `u`, `s`, `font`, `c`, `v`, `ruby`, `rt`, `span`, with optional leading `/`).
fn is_residual_html_tag(tag: &[u8]) -> bool {
    let s = if tag.first() == Some(&b'/') { &tag[1..] } else { tag };
    if s.is_empty() {
        return false;
    }
    let mut name_end = 0usize;
    while name_end < s.len() && s[name_end].is_ascii_alphabetic() {
        name_end += 1;
    }
    if name_end == 0 {
        return false;
    }
    if name_end < s.len() && !matches!(s[name_end], b' ' | b'\t' | b'.' | b'>') {
        return false;
    }
    let name = &s[..name_end];
    name.eq_ignore_ascii_case(b"i")
        || name.eq_ignore_ascii_case(b"b")
        || name.eq_ignore_ascii_case(b"u")
        || name.eq_ignore_ascii_case(b"s")
        || name.eq_ignore_ascii_case(b"font")
        || name.eq_ignore_ascii_case(b"c")
        || name.eq_ignore_ascii_case(b"v")
        || name.eq_ignore_ascii_case(b"ruby")
        || name.eq_ignore_ascii_case(b"rt")
        || name.eq_ignore_ascii_case(b"span")
}

/// Detects bare ASS vector drawing path lines (e.g. `m 0 0 l 100 0 100 100 0 100`)
/// when an upstream parser already stripped `{\p1}`/`{\p0}`.
fn is_bare_ass_vector_drawing_line(line: &[u8]) -> bool {
    if line.len() < 7 || (line[0] != b'm' && line[0] != b'n') || line[1] != b' ' {
        return false;
    }
    let mut num_count = 0usize;
    let mut op_count = 0usize;
    let mut i = 0usize;
    let n = line.len();
    while i < n {
        while i < n && line[i] == b' ' {
            i += 1;
        }
        if i >= n {
            break;
        }
        let start = i;
        while i < n && line[i] != b' ' {
            i += 1;
        }
        let tok = &line[start..i];
        if tok.len() == 1 && matches!(tok[0], b'm' | b'n' | b'l' | b'b' | b's' | b'p' | b'c') {
            op_count += 1;
            continue;
        }
        let mut j = 0usize;
        if j < tok.len() && (tok[j] == b'-' || tok[j] == b'+') {
            j += 1;
        }
        let mut has_digit = false;
        while j < tok.len() {
            if is_ascii_digit(tok[j]) {
                has_digit = true;
            } else if tok[j] != b'.' {
                return false;
            }
            j += 1;
        }
        if !has_digit {
            return false;
        }
        num_count += 1;
    }
    op_count >= 1 && num_count >= 4
}

/// Sanitizes a subtitle cue string in UTF-8:
/// - Converts `\r\n`, `\r`, `\N`, `\n` to `\n`, and `\h` to ASCII space
/// - Strips ASS override blocks `{\...}` AND drops vector drawing payloads `{\p1}...{\p0}`
/// - Strips residual inline HTML tags (`<i>`, `<font ...>`, etc.)
/// - Drops bare ASS vector drawing path lines (`m 0 0 l ...`)
/// - Trims ASCII whitespace per line and drops empty lines.
pub fn sanitize_cue_utf8(raw: &[u8]) -> Vec<u8> {
    if raw.is_empty() {
        return Vec::new();
    }
    let mut cleaned = Vec::with_capacity(raw.len());
    let n = raw.len();
    let mut i = 0usize;
    let mut no_more_close_brace = false;
    let mut drawing_mode = false;
    while i < n {
        let b = raw[i];
        if !no_more_close_brace && b == b'{' && i + 1 < n && raw[i + 1] == b'\\' {
            let mut j = i + 2;
            while j < n && raw[j] != b'}' {
                j += 1;
            }
            if j < n && raw[j] == b'}' {
                if let Some(next_drawing) = detect_ass_drawing_switch(&raw[i + 1..j]) {
                    drawing_mode = next_drawing;
                }
                i = j + 1;
                continue;
            }
            no_more_close_brace = true;
        }
        if drawing_mode {
            i += 1;
            continue;
        }
        if b == b'\r' {
            if i + 1 < n && raw[i + 1] == b'\n' {
                i += 2;
            } else {
                i += 1;
            }
            cleaned.push(b'\n');
            continue;
        }
        if b == b'\\' && i + 1 < n {
            if raw[i + 1] == b'N' || raw[i + 1] == b'n' {
                cleaned.push(b'\n');
                i += 2;
                continue;
            }
            if raw[i + 1] == b'h' {
                cleaned.push(b' ');
                i += 2;
                continue;
            }
        }
        if b == b'<' {
            let mut j = i + 1;
            let limit = (i + 96).min(n);
            while j < limit && raw[j] != b'>' && raw[j] != b'<' {
                j += 1;
            }
            if j < limit && raw[j] == b'>' && is_residual_html_tag(&raw[i + 1..j]) {
                i = j + 1;
                continue;
            }
        }
        cleaned.push(b);
        i += 1;
    }

    // Trim each line, drop empty or bare ASS vector drawing lines, and join with '\n'
    let mut out = Vec::with_capacity(cleaned.len());
    for line in cleaned.split(|&b| b == b'\n') {
        let mut s = 0usize;
        let mut e = line.len();
        while s < e && line[s] <= b' ' {
            s += 1;
        }
        while e > s && line[e - 1] <= b' ' {
            e -= 1;
        }
        if s < e && !is_bare_ass_vector_drawing_line(&line[s..e]) {
            if !out.is_empty() {
                out.push(b'\n');
            }
            out.extend_from_slice(&line[s..e]);
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shifts_srt_positive_and_clamps_negative() {
        let srt = b"1\r\n00:00:01,500 --> 00:00:04,250\r\nHello\r\n\r\n2\r\n00:01:59,800 --> 00:02:01,000\r\n\xe4\xb8\xad\xe6\x96\x87\r\n";
        let plus = shift_timestamps_utf8(srt, false, 1500);
        assert_eq!(
            String::from_utf8_lossy(&plus),
            "1\r\n00:00:03,000 --> 00:00:05,750\r\nHello\r\n\r\n2\r\n00:02:01,300 --> 00:02:02,500\r\n中文\r\n"
        );
        let minus = shift_timestamps_utf8(srt, false, -3000);
        assert_eq!(
            String::from_utf8_lossy(&minus),
            "1\r\n00:00:00,000 --> 00:00:01,250\r\nHello\r\n\r\n2\r\n00:01:56,800 --> 00:01:58,000\r\n中文\r\n"
        );
    }

    #[test]
    fn shifts_vtt_and_ass() {
        let vtt = b"WEBVTT\n\n00:00:10.123 --> 00:00:12.456 align:center\nLine\n";
        let shifted = shift_timestamps_utf8(vtt, false, 500);
        assert_eq!(
            String::from_utf8_lossy(&shifted),
            "WEBVTT\n\n00:00:10.623 --> 00:00:12.956 align:center\nLine\n"
        );

        let ass = b"Dialogue: 0,0:00:02.50,0:00:05.75,Default,,0,0,0,,Test\n";
        let shifted_ass = shift_timestamps_utf8(ass, true, -3000);
        assert_eq!(
            String::from_utf8_lossy(&shifted_ass),
            "Dialogue: 0,0:00:00.00,0:00:02.75,Default,,0,0,0,,Test\n"
        );
    }

    #[test]
    fn sanitizes_ass_tags_and_newlines() {
        let raw = b"  {\\an8\\pos(960,80)}Hello\\hWorld\\N  {\\fs20}<i>\xe4\xb8\x96\xe7\x95\x8c</i>  \r\n\r\n  ";
        let out = sanitize_cue_utf8(raw);
        assert_eq!(String::from_utf8_lossy(&out), "Hello World\n世界");
    }

    #[test]
    fn strips_ass_vector_drawing_blocks_and_bare_paths() {
        let drawing = b"{\\an7\\p1}m 0 0 l 100 0 100 100 0 100{\\p0}Caption";
        assert_eq!(String::from_utf8_lossy(&sanitize_cue_utf8(drawing)), "Caption");

        let bare = b"m 0 0 l 120 0 120 40 0 40\nReal Line";
        assert_eq!(String::from_utf8_lossy(&sanitize_cue_utf8(bare)), "Real Line");
    }
}
