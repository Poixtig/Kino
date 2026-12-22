// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//
// Zero-allocation-heavy native HLS MPEG-TS sync-byte offset scanner and
// conservative VOD M3U8 ad-block stripper (discontinuity + minority-cluster).
// Pure safe Rust: zero `unsafe`, zero `unwrap`/`expect`/`panic!` in production code.

use std::collections::HashMap;

const PROBE_LIMIT: usize = 64 * 1024;
const TS_PACKET_SIZE: usize = 188;
const STATUS_UNCHANGED: u8 = 0;
const STATUS_STRIPPED: u8 = 1;

/// Scans up to 64 KiB for three consecutive MPEG-TS sync bytes (`0x47`) spaced 188 bytes apart,
/// falling back to two consecutive `0x47` sync bytes. Returns 0 when none are found.
pub fn find_ts_sync_offset(buf: &[u8]) -> usize {
    let limit = buf.len().min(PROBE_LIMIT);
    if limit >= TS_PACKET_SIZE * 2 + 1 {
        let max_start = limit - TS_PACKET_SIZE * 2 - 1;
        let mut i = 0usize;
        while i <= max_start {
            if buf[i] == 0x47
                && buf[i + TS_PACKET_SIZE] == 0x47
                && buf[i + TS_PACKET_SIZE * 2] == 0x47
            {
                return i;
            }
            i += 1;
        }
    }
    if limit >= TS_PACKET_SIZE + 1 {
        let max_start = limit - TS_PACKET_SIZE - 1;
        let mut i = 0usize;
        while i <= max_start {
            if buf[i] == 0x47 && buf[i + TS_PACKET_SIZE] == 0x47 {
                return i;
            }
            i += 1;
        }
    }
    0
}

#[derive(Clone, Debug, Default)]
struct ParsedBaseUrl {
    scheme: String,
    authority: String,
    dir_path: String,
}

impl ParsedBaseUrl {
    fn parse(raw: &str) -> Option<Self> {
        let s = raw.trim();
        let scheme_end = s.find("://")?;
        let scheme = s[..scheme_end].to_ascii_lowercase();
        let rest = &s[scheme_end + 3..];
        let path_start = rest.find(['/', '?', '#']).unwrap_or(rest.len());
        let authority = rest[..path_start].to_string();
        if authority.is_empty() {
            return None;
        }
        let after_auth = &rest[path_start..];
        let q_or_h = after_auth.find(['?', '#']).unwrap_or(after_auth.len());
        let path = &after_auth[..q_or_h];
        let dir_path = if let Some(last_slash) = path.rfind('/') {
            path[..=last_slash].to_string()
        } else {
            "/".to_string()
        };
        Some(Self {
            scheme,
            authority,
            dir_path,
        })
    }

    fn resolve(&self, rel: &str) -> String {
        let t = rel.trim();
        if t.is_empty() {
            return String::new();
        }
        if starts_with_http_ci(t) {
            return t.to_string();
        }
        if let Some(after_slashes) = t.strip_prefix("//") {
            let mut out = String::with_capacity(self.scheme.len() + 3 + after_slashes.len());
            out.push_str(&self.scheme);
            out.push_str("://");
            out.push_str(after_slashes);
            return out;
        }
        if t.starts_with('/') {
            let mut out = String::with_capacity(self.scheme.len() + 3 + self.authority.len() + t.len());
            out.push_str(&self.scheme);
            out.push_str("://");
            out.push_str(&self.authority);
            out.push_str(t);
            return out;
        }
        let mut combined_path = String::with_capacity(self.dir_path.len() + t.len());
        combined_path.push_str(&self.dir_path);
        combined_path.push_str(t);
        let normalized = normalize_dot_segments(&combined_path);
        let mut out = String::with_capacity(
            self.scheme.len() + 3 + self.authority.len() + normalized.len(),
        );
        out.push_str(&self.scheme);
        out.push_str("://");
        out.push_str(&self.authority);
        out.push_str(&normalized);
        out
    }
}

fn starts_with_http_ci(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len() >= 7
        && (b[0] | 32) == b'h'
        && (b[1] | 32) == b't'
        && (b[2] | 32) == b't'
        && (b[3] | 32) == b'p'
    {
        if b[4] == b':' && b[5] == b'/' && b[6] == b'/' {
            return true;
        }
        if b.len() >= 8
            && (b[4] | 32) == b's'
            && b[5] == b':'
            && b[6] == b'/'
            && b[7] == b'/'
        {
            return true;
        }
    }
    false
}

fn normalize_dot_segments(path_and_query: &str) -> String {
    let cut = path_and_query.find(['?', '#']).unwrap_or(path_and_query.len());
    let path = &path_and_query[..cut];
    let tail = &path_and_query[cut..];
    if !path.contains("/.") {
        return path_and_query.to_string();
    }
    let mut stack: Vec<&str> = Vec::new();
    let trailing_slash = path.ends_with('/');
    for seg in path.split('/') {
        if seg.is_empty() || seg == "." {
            continue;
        }
        if seg == ".." {
            stack.pop();
        } else {
            stack.push(seg);
        }
    }
    let mut out = String::with_capacity(path_and_query.len());
    out.push('/');
    for (idx, seg) in stack.iter().enumerate() {
        if idx > 0 {
            out.push('/');
        }
        out.push_str(seg);
    }
    if trailing_slash && !stack.is_empty() {
        out.push('/');
    }
    out.push_str(tail);
    out
}

fn resolve_url(base: Option<&ParsedBaseUrl>, rel: &str) -> String {
    let t = rel.trim();
    if t.is_empty() {
        return String::new();
    }
    if starts_with_http_ci(t) {
        return t.to_string();
    }
    match base {
        Some(b) => b.resolve(t),
        None => t.to_string(),
    }
}

/// Splits `url` into `(lowercase_host, path_without_query_or_fragment)`.
fn extract_host_and_path(url: &str) -> Option<(String, &str)> {
    let scheme_end = url.find("://")?;
    let rest = &url[scheme_end + 3..];
    let path_start = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..path_start];
    // Strip optional userinfo and port from authority to match java.net.URI.getHost().
    let host_port = match authority.rfind('@') {
        Some(at) => &authority[at + 1..],
        None => authority,
    };
    let host = if host_port.starts_with('[') {
        host_port
            .find(']')
            .map(|end| &host_port[..=end])
            .unwrap_or(host_port)
    } else {
        host_port.split(':').next().unwrap_or(host_port)
    };
    let after_auth = &rest[path_start..];
    let q_or_h = after_auth.find(['?', '#']).unwrap_or(after_auth.len());
    let path = if q_or_h == 0 || !after_auth.starts_with('/') {
        "/"
    } else {
        &after_auth[..q_or_h]
    };
    Some((host.to_ascii_lowercase(), path))
}

fn url_prefix_signature(url: &str) -> String {
    let Some((host, path)) = extract_host_and_path(url) else {
        return String::new();
    };
    let dir = match path.rfind('/') {
        Some(slash) if slash > 0 => &path[..slash],
        _ => "/",
    };
    let mut out = String::with_capacity(host.len() + dir.len());
    out.push_str(&host);
    out.push_str(dir);
    out
}

fn segment_stem_signature(url: &str) -> String {
    let Some((host, path)) = extract_host_and_path(url) else {
        return String::new();
    };
    let (dir, file) = match path.rfind('/') {
        Some(slash) => (
            if slash > 0 { &path[..slash] } else { "/" },
            &path[slash + 1..],
        ),
        None => ("/", path),
    };
    let stem = match file.rfind('.') {
        Some(dot) if dot > 0 => &file[..dot],
        _ => file,
    };
    let mut out = String::with_capacity(host.len() + dir.len() + 1 + stem.len());
    out.push_str(&host);
    out.push_str(dir);
    out.push('/');
    let mut in_digits = false;
    for b in stem.bytes() {
        if b.is_ascii_digit() {
            if !in_digits {
                out.push('#');
                in_digits = true;
            }
        } else {
            in_digits = false;
            out.push(b as char);
        }
    }
    out
}

fn parse_extinf_duration(trimmed: &str) -> Option<f64> {
    let rest = trimmed.strip_prefix("#EXTINF:")?;
    let bytes = rest.as_bytes();
    let mut end = 0usize;
    let mut seen_dot = false;
    while end < bytes.len() {
        let b = bytes[end];
        if b.is_ascii_digit() {
            end += 1;
        } else if b == b'.' && !seen_dot {
            seen_dot = true;
            end += 1;
        } else {
            break;
        }
    }
    if end == 0 {
        return None;
    }
    rest[..end].parse::<f64>().ok().filter(|d| d.is_finite() && *d >= 0.0)
}

fn has_ad_url_hint(resolved: &str) -> bool {
    let lower = resolved.to_ascii_lowercase();
    lower.contains("/ad/")
        || lower.contains("/ads/")
        || lower.contains("adjump")
        || lower.contains("advert")
        || lower.contains("_ad_")
        || lower.contains("-ad-")
}

struct SegmentBlock<'a> {
    lines: Vec<&'a str>,
    segment_count: usize,
    duration_sec: f64,
    ad_url_hint: bool,
    host_path_prefix: String,
}

fn split_lines_preserve(s: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let bytes = s.as_bytes();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\n' {
            let line_end = if i > start && bytes[i - 1] == b'\r' {
                i - 1
            } else {
                i
            };
            out.push(&s[start..line_end]);
            start = i + 1;
        }
        i += 1;
    }
    if start <= bytes.len() {
        let mut line_end = bytes.len();
        if line_end > start && bytes[line_end - 1] == b'\r' {
            line_end -= 1;
        }
        if start < bytes.len() || (!bytes.is_empty() && bytes[bytes.len() - 1] == b'\n') {
            out.push(&s[start..line_end]);
        }
    }
    out
}

fn encode_rebuilt(rebuilt: &[&str], approx_len: usize) -> Vec<u8> {
    let mut out = Vec::with_capacity(approx_len + 16);
    out.push(STATUS_STRIPPED);
    for (idx, line) in rebuilt.iter().enumerate() {
        if idx > 0 {
            out.push(b'\n');
        }
        out.extend_from_slice(line.as_bytes());
    }
    out
}

fn strip_minority_cluster_ads<'a>(
    lines: &[&'a str],
    base: Option<&ParsedBaseUrl>,
    approx_len: usize,
) -> Option<Vec<u8>> {
    if lines.len() < 20 {
        return None;
    }
    let mut header: Vec<&'a str> = Vec::new();
    let mut footer: Vec<&'a str> = Vec::new();
    let mut seg_lines: Vec<Vec<&'a str>> = Vec::new();
    let mut seg_sigs: Vec<String> = Vec::new();
    let mut seg_durs: Vec<f64> = Vec::new();
    let mut pending: Vec<&'a str> = Vec::new();
    let mut pending_dur = 0.0f64;
    let mut seen_first_seg = false;

    for &line in lines {
        let t = line.trim();
        if t.is_empty() {
            continue;
        }
        if t.starts_with('#') {
            if t == "#EXT-X-ENDLIST" {
                footer.push(line);
            } else if !seen_first_seg
                && !t.starts_with("#EXTINF:")
                && !t.starts_with("#EXT-X-BYTERANGE")
                && !t.starts_with("#EXT-X-PROGRAM-DATE-TIME")
            {
                header.push(line);
            } else {
                if let Some(after) = t.strip_prefix("#EXTINF:") {
                    let num_str = match after.find(',') {
                        Some(comma) => after[..comma].trim(),
                        None => after.trim(),
                    };
                    pending_dur = num_str.parse::<f64>().ok().filter(|d| d.is_finite() && *d >= 0.0).unwrap_or(0.0);
                }
                pending.push(line);
            }
        } else {
            seen_first_seg = true;
            let mut entry = Vec::with_capacity(pending.len() + 1);
            entry.extend_from_slice(&pending);
            entry.push(line);
            pending.clear();
            seg_lines.push(entry);
            seg_durs.push(if pending_dur.is_finite() && pending_dur > 0.0 { pending_dur } else { 4.0 });
            pending_dur = 0.0;
            let resolved = resolve_url(base, t);
            seg_sigs.push(segment_stem_signature(&resolved));
        }
    }

    let n = seg_lines.len();
    if n < 15 {
        return None;
    }

    let mut counts: HashMap<&str, (usize, usize)> = HashMap::new();
    let mut total_dur = 0.0f64;
    for i in 0..n {
        let sig = seg_sigs[i].as_str();
        counts
            .entry(sig)
            .and_modify(|e| e.0 += 1)
            .or_insert((1, i));
        total_dur += seg_durs[i];
    }
    let mut dominant = "";
    let mut dominant_count = 0usize;
    let mut dominant_first_idx = usize::MAX;
    for (sig, (count, first_idx)) in counts {
        if count > dominant_count || (count == dominant_count && first_idx < dominant_first_idx) {
            dominant_count = count;
            dominant = sig;
            dominant_first_idx = first_idx;
        }
    }
    if dominant.is_empty() || dominant_count * 100 < n * 75 {
        return None;
    }

    let mut drop_flags = vec![false; n];
    let mut removed_dur = 0.0f64;
    let mut removed_count = 0usize;
    let mut i = 0usize;
    while i < n {
        if seg_sigs[i].as_str() == dominant {
            i += 1;
            continue;
        }
        let start = i;
        let mut run_dur = 0.0f64;
        while i < n && seg_sigs[i].as_str() != dominant {
            run_dur += seg_durs[i];
            i += 1;
        }
        let run_len = i - start;
        if (1..=12).contains(&run_len) && run_dur <= 45.0 {
            for flag in drop_flags.iter_mut().take(i).skip(start) {
                *flag = true;
            }
            removed_dur += run_dur;
            removed_count += run_len;
        }
    }
    if removed_count == 0
        || !total_dur.is_finite()
        || total_dur <= 0.0
        || removed_dur > total_dur * 0.20
        || removed_count * 100 > n * 15
    {
        return None;
    }

    let mut rebuilt: Vec<&'a str> = Vec::with_capacity(lines.len());
    rebuilt.extend_from_slice(&header);
    let mut had_kept_before = false;
    let mut skipped_since_last_kept = false;
    let mut carried_state: Vec<&'a str> = Vec::new();
    for idx in 0..n {
        if drop_flags[idx] {
            for &l in &seg_lines[idx] {
                let lt = l.trim();
                if lt.starts_with("#EXT-X-KEY:") || lt.starts_with("#EXT-X-MAP:") {
                    carried_state.push(l);
                }
            }
            if had_kept_before {
                skipped_since_last_kept = true;
            }
            continue;
        }
        if skipped_since_last_kept {
            rebuilt.push("#EXT-X-DISCONTINUITY");
            skipped_since_last_kept = false;
        }
        if !carried_state.is_empty() {
            rebuilt.extend_from_slice(&carried_state);
            carried_state.clear();
        }
        rebuilt.extend_from_slice(&seg_lines[idx]);
        had_kept_before = true;
    }
    rebuilt.extend_from_slice(&footer);
    Some(encode_rebuilt(&rebuilt, approx_len))
}

/// Strips conservative VOD HLS ad blocks (discontinuity blocks or minority URL stem clusters).
/// Returns `[STATUS_UNCHANGED]` (1 byte) when no ads were stripped, or
/// `[STATUS_STRIPPED, ...utf8_bytes]` when cleaned.
pub fn strip_vod_ads_utf8(raw: &[u8], base_url: &str) -> Option<Vec<u8>> {
    let text = std::str::from_utf8(raw).ok()?;
    let base = ParsedBaseUrl::parse(base_url);
    let lines = split_lines_preserve(text);

    let mut is_vod = false;
    let mut has_discontinuity = false;
    for &line in &lines {
        let t = line.trim();
        if t == "#EXT-X-ENDLIST" || t == "#EXT-X-PLAYLIST-TYPE:VOD" {
            is_vod = true;
        } else if t == "#EXT-X-DISCONTINUITY" {
            has_discontinuity = true;
        }
    }
    if !is_vod {
        return Some(vec![STATUS_UNCHANGED]);
    }
    if !has_discontinuity {
        return Some(
            strip_minority_cluster_ads(&lines, base.as_ref(), raw.len())
                .unwrap_or_else(|| vec![STATUS_UNCHANGED]),
        );
    }

    let mut header: Vec<&str> = Vec::new();
    let mut footer: Vec<&str> = Vec::new();
    let mut blocks: Vec<SegmentBlock> = Vec::new();
    let mut in_footer = false;
    let mut pending_duration = 0.0f64;

    for &line in &lines {
        let t = line.trim();
        if t == "#EXT-X-ENDLIST" {
            in_footer = true;
            footer.push(line);
            continue;
        }
        if in_footer {
            footer.push(line);
            continue;
        }
        if t == "#EXT-X-DISCONTINUITY" {
            blocks.push(SegmentBlock {
                lines: Vec::new(),
                segment_count: 0,
                duration_sec: 0.0,
                ad_url_hint: false,
                host_path_prefix: String::new(),
            });
            pending_duration = 0.0;
            continue;
        }
        let is_segment_meta = t.starts_with("#EXTINF:")
            || t.starts_with("#EXT-X-BYTERANGE:")
            || t.starts_with("#EXT-X-PROGRAM-DATE-TIME:");
        if blocks.is_empty() && (is_segment_meta || (!t.is_empty() && !t.starts_with('#'))) {
            blocks.push(SegmentBlock {
                lines: Vec::new(),
                segment_count: 0,
                duration_sec: 0.0,
                ad_url_hint: false,
                host_path_prefix: String::new(),
            });
        }
        let Some(current) = blocks.last_mut() else {
            header.push(line);
            continue;
        };
        current.lines.push(line);
        if t.starts_with("#EXTINF:") {
            if let Some(d) = parse_extinf_duration(t) {
                pending_duration = d;
            }
        } else if !t.is_empty() && !t.starts_with('#') {
            current.segment_count += 1;
            current.duration_sec += pending_duration;
            pending_duration = 0.0;
            let resolved = resolve_url(base.as_ref(), t);
            if current.host_path_prefix.is_empty() {
                current.host_path_prefix = url_prefix_signature(&resolved);
            }
            if !current.ad_url_hint && has_ad_url_hint(&resolved) {
                current.ad_url_hint = true;
            }
        }
    }

    if blocks.len() < 2 {
        return Some(vec![STATUS_UNCHANGED]);
    }

    let mut prefix_durations: HashMap<&str, (f64, usize)> = HashMap::new();
    let mut total_duration = 0.0f64;
    for (idx, b) in blocks.iter().enumerate() {
        total_duration += b.duration_sec;
        if !b.host_path_prefix.is_empty() {
            let key = b.host_path_prefix.as_str();
            prefix_durations
                .entry(key)
                .and_modify(|e| e.0 += b.duration_sec)
                .or_insert((b.duration_sec, idx));
        }
    }
    if !total_duration.is_finite() || total_duration <= 0.0 {
        return Some(vec![STATUS_UNCHANGED]);
    }

    let mut dominant_prefix = "";
    let mut dominant_duration = -1.0f64;
    let mut dominant_first_idx = usize::MAX;
    for (prefix, (dur, first_idx)) in prefix_durations {
        if dur > dominant_duration
            || (dur == dominant_duration && first_idx < dominant_first_idx)
        {
            dominant_duration = dur;
            dominant_prefix = prefix;
            dominant_first_idx = first_idx;
        }
    }

    let mut drop_block = vec![false; blocks.len()];
    let mut kept_indices: Vec<usize> = Vec::with_capacity(blocks.len());
    let mut removed_duration = 0.0f64;
    for (i, b) in blocks.iter().enumerate() {
        let short_block = (1..=20).contains(&b.segment_count) && b.duration_sec <= 60.0;
        let foreign_prefix = !dominant_prefix.is_empty()
            && !b.host_path_prefix.is_empty()
            && dominant_prefix != b.host_path_prefix.as_str();
        let likely_ad = short_block && (b.ad_url_hint || (i > 0 && foreign_prefix));
        if likely_ad {
            drop_block[i] = true;
            removed_duration += b.duration_sec;
        } else {
            kept_indices.push(i);
        }
    }

    if kept_indices.is_empty()
        || !removed_duration.is_finite()
        || removed_duration <= 0.0
        || removed_duration > total_duration * 0.40
    {
        return Some(
            strip_minority_cluster_ads(&lines, base.as_ref(), raw.len())
                .unwrap_or_else(|| vec![STATUS_UNCHANGED]),
        );
    }

    let mut rebuilt: Vec<&str> = Vec::with_capacity(lines.len());
    rebuilt.extend_from_slice(&header);
    let mut emitted_any = false;
    let mut carried_state: Vec<&str> = Vec::new();
    for (i, b) in blocks.iter().enumerate() {
        if drop_block[i] {
            for &l in &b.lines {
                let lt = l.trim();
                if lt.starts_with("#EXT-X-KEY:") || lt.starts_with("#EXT-X-MAP:") {
                    carried_state.push(l);
                }
            }
            continue;
        }
        if emitted_any {
            rebuilt.push("#EXT-X-DISCONTINUITY");
        }
        if !carried_state.is_empty() {
            rebuilt.extend_from_slice(&carried_state);
            carried_state.clear();
        }
        rebuilt.extend_from_slice(&b.lines);
        emitted_any = true;
    }
    rebuilt.extend_from_slice(&footer);
    Some(encode_rebuilt(&rebuilt, raw.len()))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ts_sync_offset_finds_disguised_header_and_ignores_clean_or_mp4() {
        let mut disguised = vec![0x89u8; 40 + TS_PACKET_SIZE * 3];
        disguised[40] = 0x47;
        disguised[40 + TS_PACKET_SIZE] = 0x47;
        disguised[40 + TS_PACKET_SIZE * 2] = 0x47;
        assert_eq!(find_ts_sync_offset(&disguised), 40);

        let mut clean = vec![0u8; TS_PACKET_SIZE * 3];
        clean[0] = 0x47;
        clean[TS_PACKET_SIZE] = 0x47;
        clean[TS_PACKET_SIZE * 2] = 0x47;
        assert_eq!(find_ts_sync_offset(&clean), 0);

        let mp4 = b"\x00\x00\x00\x18ftypisom";
        assert_eq!(find_ts_sync_offset(mp4), 0);
    }

    #[test]
    fn strip_discontinuity_ad_block_removes_foreign_short_block() {
        let mut m3u8 = String::from("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:10\n");
        for i in 0..10 {
            m3u8.push_str(&format!("#EXTINF:10.0,\nseg_{i:03}.ts\n"));
        }
        m3u8.push_str("#EXT-X-DISCONTINUITY\n#EXTINF:5.0,\nhttps://ads.example.com/ad/spot1.ts\n#EXTINF:5.0,\nhttps://ads.example.com/ad/spot2.ts\n#EXT-X-DISCONTINUITY\n");
        for i in 10..20 {
            m3u8.push_str(&format!("#EXTINF:10.0,\nseg_{i:03}.ts\n"));
        }
        m3u8.push_str("#EXT-X-ENDLIST\n");

        let out = strip_vod_ads_utf8(m3u8.as_bytes(), "https://cdn.example.com/vod/index.m3u8")
            .expect("valid utf8");
        assert_eq!(out[0], STATUS_STRIPPED);
        let cleaned = std::str::from_utf8(&out[1..]).expect("utf8");
        assert!(!cleaned.contains("ads.example.com"));
        assert!(cleaned.contains("seg_000.ts"));
        assert!(cleaned.contains("seg_019.ts"));
        assert!(cleaned.contains("#EXT-X-ENDLIST"));
    }

    #[test]
    fn strip_minority_cluster_ads_removes_short_outlier_run() {
        let mut m3u8 = String::from("#EXTM3U\n#EXT-X-VERSION:3\n");
        for i in 0..10 {
            m3u8.push_str(&format!("#EXTINF:6.0,\nmain_{i:04}.ts\n"));
        }
        m3u8.push_str("#EXTINF:5.0,\nhttps://other.cdn.net/promo/clip_01.ts\n");
        m3u8.push_str("#EXTINF:5.0,\nhttps://other.cdn.net/promo/clip_02.ts\n");
        for i in 10..20 {
            m3u8.push_str(&format!("#EXTINF:6.0,\nmain_{i:04}.ts\n"));
        }
        m3u8.push_str("#EXT-X-ENDLIST\n");

        let out = strip_vod_ads_utf8(m3u8.as_bytes(), "https://cdn.example.com/vod/index.m3u8")
            .expect("valid utf8");
        assert_eq!(out[0], STATUS_STRIPPED);
        let cleaned = std::str::from_utf8(&out[1..]).expect("utf8");
        assert!(!cleaned.contains("other.cdn.net"));
        assert!(cleaned.contains("#EXT-X-DISCONTINUITY"));
        assert!(cleaned.contains("main_0019.ts"));
    }

    #[test]
    fn live_playlist_without_endlist_is_untouched() {
        let live = "#EXTM3U\n#EXTINF:4.0,\nseg1.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:4.0,\nhttps://ads.example.com/ad/1.ts\n";
        let out = strip_vod_ads_utf8(live.as_bytes(), "https://cdn.example.com/live.m3u8")
            .expect("valid utf8");
        assert_eq!(out, vec![STATUS_UNCHANGED]);
    }
}
