// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//
// Safe-Rust Blu-ray MPLS playlist, CLPI ProgramInfo, and CLPI CPI/EP_map binary parsers.
// Uses checked unsigned arithmetic throughout to guard against malformed/truncated disc metadata.

use serde::Serialize;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct BlurayStreamMeta {
    pub pid: u16,
    pub lang: String,
    pub codec: String,
    pub channels: String,
    pub role: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct BlurayMplsClip {
    pub name: String,
    pub in_time_45k: u64,
    pub out_time_45k: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct BlurayMplsInfo {
    pub clips: Vec<BlurayMplsClip>,
    pub duration_ticks: u64,
    pub audio_streams: Vec<BlurayStreamMeta>,
    pub pgs_streams: Vec<BlurayStreamMeta>,
    pub is_multi_angle: bool,
    pub num_angles: u8,
    pub video_summary: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct BlurayClpiProgramInfo {
    pub audio_streams: Vec<BlurayStreamMeta>,
    pub pgs_streams: Vec<BlurayStreamMeta>,
}

fn u16be(data: &[u8], off: usize) -> Option<u16> {
    let end = off.checked_add(2)?;
    let s = data.get(off..end)?;
    Some(u16::from_be_bytes([s[0], s[1]]))
}

fn u32be(data: &[u8], off: usize) -> Option<u32> {
    let end = off.checked_add(4)?;
    let s = data.get(off..end)?;
    Some(u32::from_be_bytes([s[0], s[1], s[2], s[3]]))
}

fn ascii_trimmed_lower(slice: &[u8]) -> String {
    let mut out = String::with_capacity(slice.len());
    for &b in slice {
        if b == 0 {
            continue;
        }
        let ch = if b.is_ascii() { b as char } else { ' ' };
        out.push(ch.to_ascii_lowercase());
    }
    out.trim().to_string()
}

fn ascii_upper(slice: &[u8]) -> String {
    let mut out = String::with_capacity(slice.len());
    for &b in slice {
        let ch = if b.is_ascii() { b as char } else { '?' };
        out.push(ch.to_ascii_uppercase());
    }
    out
}

fn audio_codec_name(coding: u8) -> &'static str {
    match coding {
        0x80 => "LPCM 无损",
        0x81 => "Dolby Digital (AC-3)",
        0x82 => "DTS",
        0x83 => "Dolby TrueHD",
        0x84 => "Dolby Digital Plus (E-AC-3)",
        0x85 => "DTS-HD HR",
        0x86 => "DTS-HD MA",
        0xA1 => "Dolby Digital Plus",
        0xA2 => "DTS Express",
        _ => "",
    }
}

fn audio_channel_layout(fmt: u8) -> &'static str {
    match fmt {
        1 => "1.0",
        3 => "2.0",
        6 => "5.1",
        12 => "7.1",
        _ => "",
    }
}

fn video_codec_name(coding: u8) -> &'static str {
    match coding {
        0x02 => "MPEG-2",
        0x1B => "H.264",
        0x20 => "MVC",
        0x24 => "HEVC",
        0xEA => "VC-1",
        _ => "",
    }
}

fn video_format_name(fmt: u8) -> &'static str {
    match fmt {
        1 => "480i",
        2 => "576i",
        3 => "480p",
        4 => "1080i",
        5 => "720p",
        6 => "1080p",
        7 => "576p",
        8 => "2160p",
        _ => "",
    }
}

fn decode_video_summary(coding: u8, attr: &[u8]) -> String {
    let fmt = attr.get(1).map(|&b| (b >> 4) & 0x0F).unwrap_or(0);
    let res = video_format_name(fmt);
    let codec = video_codec_name(coding);
    match (res.is_empty(), codec.is_empty()) {
        (false, false) => format!("{} {}", res, codec),
        (false, true) => res.to_string(),
        (true, false) => codec.to_string(),
        (true, true) => String::new(),
    }
}

fn decode_audio_meta(pid: u16, coding: u8, attr: &[u8], is_secondary: bool) -> BlurayStreamMeta {
    let fmt = attr.get(1).map(|&b| (b >> 4) & 0x0F).unwrap_or(0);
    let lang = attr
        .get(2..5)
        .map(ascii_trimmed_lower)
        .unwrap_or_default();
    let role = if is_secondary || coding == 0xA1 || coding == 0xA2 {
        "评论/副轨".to_string()
    } else {
        String::new()
    };
    BlurayStreamMeta {
        pid,
        lang,
        codec: audio_codec_name(coding).to_string(),
        channels: audio_channel_layout(fmt).to_string(),
        role,
    }
}

fn read_stn_stream<'a>(data: &'a [u8], cur: &mut usize, stn_end: usize) -> Option<(u16, u8, &'a [u8])> {
    if *cur >= stn_end {
        return None;
    }
    let entry_len = *data.get(*cur)? as usize;
    *cur = cur.checked_add(1)?;
    let entry_end = cur.checked_add(entry_len)?;
    if entry_end > stn_end {
        return None;
    }
    let stream_type = if entry_len >= 1 { *data.get(*cur)? } else { 0 };
    let pid = match stream_type {
        1 if entry_len >= 3 => u16be(data, *cur + 1).unwrap_or(0),
        2 if entry_len >= 5 => u16be(data, *cur + 3).unwrap_or(0),
        3 | 4 if entry_len >= 4 => u16be(data, *cur + 2).unwrap_or(0),
        _ if entry_len >= 3 => u16be(data, *cur + 1).unwrap_or(0),
        _ => 0,
    };
    *cur = entry_end;
    if *cur >= stn_end {
        return None;
    }
    let attr_len = *data.get(*cur)? as usize;
    *cur = cur.checked_add(1)?;
    let attr_end = cur.checked_add(attr_len)?;
    if attr_end > stn_end {
        return None;
    }
    let coding = if attr_len >= 1 { *data.get(*cur)? } else { 0 };
    let attr = data.get(*cur..attr_end)?;
    *cur = attr_end;
    Some((pid, coding, attr))
}

fn parse_play_item_stn(
    data: &[u8],
    item_start: usize,
    item_end: usize,
) -> (Vec<BlurayStreamMeta>, Vec<BlurayStreamMeta>, String) {
    let Some(min_end) = item_start.checked_add(34) else {
        return (Vec::new(), Vec::new(), String::new());
    };
    if min_end > item_end {
        return (Vec::new(), Vec::new(), String::new());
    }
    let is_multi_angle = (data.get(item_start + 10).copied().unwrap_or(0) & 0x10) != 0;
    let mut pos = item_start + 32;
    if is_multi_angle {
        if pos.checked_add(2).map(|e| e > item_end).unwrap_or(true) {
            return (Vec::new(), Vec::new(), String::new());
        }
        let num_angles = data.get(pos).copied().unwrap_or(0) as usize;
        pos += 2;
        if num_angles > 1 {
            let Some(next) = pos.checked_add((num_angles - 1).saturating_mul(10)) else {
                return (Vec::new(), Vec::new(), String::new());
            };
            pos = next;
        }
    }
    if pos.checked_add(16).map(|e| e > item_end).unwrap_or(true) {
        return (Vec::new(), Vec::new(), String::new());
    }
    let stn_len = u16be(data, pos).unwrap_or(0) as usize;
    let stn_end = item_end.min(pos.saturating_add(2).saturating_add(stn_len));
    let num_video = data.get(pos + 4).copied().unwrap_or(0) as usize;
    let num_audio = data.get(pos + 5).copied().unwrap_or(0) as usize;
    let num_pg = data.get(pos + 6).copied().unwrap_or(0) as usize;
    let num_ig = data.get(pos + 7).copied().unwrap_or(0) as usize;
    let num_sec_audio = data.get(pos + 8).copied().unwrap_or(0) as usize;
    let mut cur = pos + 16;

    let mut video_summary = String::new();
    for vi in 0..num_video {
        let Some((_pid, coding, attr)) = read_stn_stream(data, &mut cur, stn_end) else {
            break;
        };
        if vi == 0 && video_summary.is_empty() {
            video_summary = decode_video_summary(coding, attr);
        }
    }
    let mut audios = Vec::with_capacity(num_audio.min(32));
    for _ in 0..num_audio {
        let Some((pid, coding, attr)) = read_stn_stream(data, &mut cur, stn_end) else {
            break;
        };
        audios.push(decode_audio_meta(pid, coding, attr, false));
    }
    let mut pgs = Vec::with_capacity(num_pg.min(32));
    for _ in 0..num_pg {
        let Some((pid, coding, attr)) = read_stn_stream(data, &mut cur, stn_end) else {
            break;
        };
        let lang = attr.get(1..4).map(ascii_trimmed_lower).unwrap_or_default();
        let label = if coding == 0x92 {
            "TextST 字幕"
        } else {
            "PGS 图形字幕"
        };
        pgs.push(BlurayStreamMeta {
            pid,
            lang,
            codec: label.to_string(),
            channels: String::new(),
            role: String::new(),
        });
    }
    for _ in 0..num_ig {
        if read_stn_stream(data, &mut cur, stn_end).is_none() {
            break;
        }
    }
    for _ in 0..num_sec_audio {
        let Some((pid, coding, attr)) = read_stn_stream(data, &mut cur, stn_end) else {
            break;
        };
        audios.push(decode_audio_meta(pid, coding, attr, true));
    }
    (audios, pgs, video_summary)
}

/// Parses a Blu-ray `.mpls` playlist file into clip entries, total 45 kHz duration ticks,
/// multi-angle metadata, video stream summary, and PlayItem #0 STN audio/PGS stream metadata.
pub fn parse_mpls(data: &[u8]) -> Option<BlurayMplsInfo> {
    if data.len() < 58 || &data[0..4] != b"MPLS" {
        return None;
    }
    let playlist_start = u32be(data, 8)? as usize;
    if playlist_start == 0 || playlist_start.checked_add(10)? > data.len() {
        return None;
    }
    let num_items = u16be(data, playlist_start + 6)? as usize;
    let mut off = playlist_start + 10;
    let mut clips = Vec::with_capacity(num_items.min(64));
    let mut ticks: u64 = 0;
    let mut audio_streams = Vec::new();
    let mut pgs_streams = Vec::new();
    let mut video_summary = String::new();
    let mut is_multi_angle = false;
    let mut max_angles: u8 = 1;

    for i in 0..num_items {
        if off.checked_add(2).map(|e| e > data.len()).unwrap_or(true) {
            break;
        }
        let item_len = u16be(data, off)? as usize;
        off += 2;
        if item_len < 22 || off.checked_add(item_len).map(|e| e > data.len()).unwrap_or(true) {
            break;
        }
        let clip_name = ascii_upper(data.get(off..off + 5)?);
        let in_time = u32be(data, off + 12)? as u64;
        let out_time = u32be(data, off + 16)? as u64;
        if out_time > in_time {
            ticks = ticks.saturating_add(out_time - in_time);
        }
        if item_len >= 34 && (data.get(off + 10).copied().unwrap_or(0) & 0x10) != 0 {
            let angles = data.get(off + 32).copied().unwrap_or(1);
            if angles > 1 {
                is_multi_angle = true;
                if angles > max_angles {
                    max_angles = angles;
                }
            }
        }
        clips.push(BlurayMplsClip {
            name: clip_name,
            in_time_45k: in_time,
            out_time_45k: out_time,
        });
        if i == 0 {
            let (a, p, vs) = parse_play_item_stn(data, off, off + item_len);
            audio_streams = a;
            pgs_streams = p;
            video_summary = vs;
        }
        off += item_len;
    }

    Some(BlurayMplsInfo {
        clips,
        duration_ticks: ticks,
        audio_streams,
        pgs_streams,
        is_multi_angle,
        num_angles: max_angles,
        video_summary,
    })
}

/// Parses a Blu-ray `.clpi` HDMV ProgramInfo section into audio and PGS/TextST stream metadata.
pub fn parse_clpi_program_info(data: &[u8]) -> Option<BlurayClpiProgramInfo> {
    if data.len() < 40 || &data[0..4] != b"HDMV" {
        return None;
    }
    let prog_start = u32be(data, 12)? as usize;
    if prog_start == 0 || prog_start.checked_add(6)? > data.len() {
        return None;
    }
    let prog_len = u32be(data, prog_start)? as usize;
    let prog_end = data.len().min(prog_start.saturating_add(4).saturating_add(prog_len));
    let mut off = prog_start + 5;
    if off >= prog_end {
        return None;
    }
    let num_programs = *data.get(off)? as usize;
    off += 1;

    let mut audios = Vec::new();
    let mut pgs = Vec::new();

    for _ in 0..num_programs {
        if off.checked_add(8).map(|e| e > prog_end).unwrap_or(true) {
            break;
        }
        off += 6; // spn_program_sequence_start (4) + program_map_pid (2)
        let num_streams = *data.get(off)? as usize;
        off += 2; // num_streams_in_ps (1) + num_groups (1)
        for _ in 0..num_streams {
            if off.checked_add(3).map(|e| e > prog_end).unwrap_or(true) {
                break;
            }
            let pid = u16be(data, off)?;
            off += 2;
            let attr_len = *data.get(off)? as usize;
            off += 1;
            let Some(attr_end) = off.checked_add(attr_len) else {
                break;
            };
            if attr_end > prog_end {
                break;
            }
            let attr = data.get(off..attr_end)?;
            let coding = attr.first().copied().unwrap_or(0);
            match coding {
                0x80..=0x86 | 0xA1 | 0xA2 => {
                    audios.push(decode_audio_meta(pid, coding, attr, false));
                }
                0x90..=0x92 => {
                    let lang = attr.get(1..4).map(ascii_trimmed_lower).unwrap_or_default();
                    let label = if coding == 0x92 {
                        "TextST 字幕"
                    } else {
                        "PGS 图形字幕"
                    };
                    pgs.push(BlurayStreamMeta {
                        pid,
                        lang,
                        codec: label.to_string(),
                        channels: String::new(),
                        role: String::new(),
                    });
                }
                _ => {}
            }
            off = attr_end;
        }
    }

    Some(BlurayClpiProgramInfo {
        audio_streams: audios,
        pgs_streams: pgs,
    })
}

/// Parses a Blu-ray `.clpi` CPI/EP_map coarse keyframe table for the primary video stream.
/// Returns a flat vector of alternating `[pts45k_0, spn_0, pts45k_1, spn_1, ...]` pairs
/// for zero-boxing JNI transfer.
pub fn parse_clpi_ep_map_flat(data: &[u8]) -> Vec<i64> {
    if data.len() < 40 || &data[0..4] != b"HDMV" {
        return Vec::new();
    }
    let Some(cpi_start) = u32be(data, 16).map(|v| v as usize) else {
        return Vec::new();
    };
    if cpi_start == 0 || cpi_start.checked_add(8).map(|e| e > data.len()).unwrap_or(true) {
        return Vec::new();
    }
    let Some(cpi_len) = u32be(data, cpi_start).map(|v| v as usize) else {
        return Vec::new();
    };
    if cpi_len <= 6 {
        return Vec::new();
    }
    let cpi_end = data.len().min(cpi_start.saturating_add(4).saturating_add(cpi_len));
    let cpi_type = data.get(cpi_start + 5).copied().unwrap_or(0) & 0x0F;
    if cpi_type != 1 {
        return Vec::new();
    }
    let ep_map_start = cpi_start + 6;
    if ep_map_start.checked_add(2).map(|e| e > cpi_end).unwrap_or(true) {
        return Vec::new();
    }
    let num_streams = data.get(ep_map_start + 1).copied().unwrap_or(0) as usize;
    if num_streams == 0 {
        return Vec::new();
    }

    let mut chosen_coarse: usize = 0;
    let mut chosen_stream_offset: Option<usize> = None;
    let mut p = ep_map_start + 2;
    for _ in 0..num_streams {
        if p.checked_add(12).map(|e| e > cpi_end).unwrap_or(true) {
            break;
        }
        let pid = u16be(data, p).unwrap_or(0);
        let b3 = data.get(p + 3).copied().unwrap_or(0) as usize;
        let b4 = data.get(p + 4).copied().unwrap_or(0) as usize;
        let b5 = data.get(p + 5).copied().unwrap_or(0) as usize;
        let stream_type = (b3 >> 2) & 0x0F;
        let num_coarse = ((b3 & 0x03) << 14) | (b4 << 6) | ((b5 >> 2) & 0x3F);
        let rel_addr = u32be(data, p + 8).unwrap_or(0) as usize;
        p += 12;
        if num_coarse > 0
            && rel_addr > 0
            && (stream_type == 1 || pid == 0x1011 || chosen_stream_offset.is_none())
        {
            chosen_coarse = num_coarse;
            chosen_stream_offset = ep_map_start.checked_add(rel_addr);
            if stream_type == 1 || pid == 0x1011 {
                break;
            }
        }
    }

    let Some(stream_off) = chosen_stream_offset else {
        return Vec::new();
    };
    if chosen_coarse == 0 || stream_off.checked_add(4).map(|e| e > cpi_end).unwrap_or(true) {
        return Vec::new();
    }
    let mut c = stream_off + 4;
    let cap = chosen_coarse.min(4096).saturating_mul(2);
    let mut out = Vec::with_capacity(cap);
    for _ in 0..chosen_coarse {
        if c.checked_add(8).map(|e| e > cpi_end).unwrap_or(true) {
            break;
        }
        let hi = u32be(data, c).unwrap_or(0) as u64;
        let spn = u32be(data, c + 4).unwrap_or(0) as u64;
        c += 8;
        let pts_coarse_14 = hi & 0x3FFF;
        let pts_45k = pts_coarse_14 << 18;
        out.push(pts_45k as i64);
        out.push(spn as i64);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_minimal_mpls_with_single_clip() {
        let mut buf = vec![0u8; 96];
        buf[0..4].copy_from_slice(b"MPLS");
        // playlist_start = 40
        buf[8..12].copy_from_slice(&40u32.to_be_bytes());
        // num_items = 1 at 40 + 6
        buf[46..48].copy_from_slice(&1u16.to_be_bytes());
        // item_len = 24 at 50
        buf[50..52].copy_from_slice(&24u16.to_be_bytes());
        // clip_name = "00001" at 52..57
        buf[52..57].copy_from_slice(b"00001");
        // in_time = 45000, out_time = 90000 at 64..72
        buf[64..68].copy_from_slice(&45_000u32.to_be_bytes());
        buf[68..72].copy_from_slice(&90_000u32.to_be_bytes());

        let info = parse_mpls(&buf).expect("valid mpls");
        assert_eq!(info.clips.len(), 1);
        assert_eq!(info.clips[0].name, "00001");
        assert_eq!(info.duration_ticks, 45_000);
        assert!(!info.is_multi_angle);
        assert_eq!(info.num_angles, 1);
    }

    #[test]
    fn parses_mpls_video_summary_and_multi_angle() {
        let mut buf = vec![0u8; 160];
        buf[0..4].copy_from_slice(b"MPLS");
        buf[8..12].copy_from_slice(&40u32.to_be_bytes());
        buf[46..48].copy_from_slice(&1u16.to_be_bytes());
        // item_start = 52; multi-angle (2 angles => 2 + 10 = 12 bytes) + STN (16 + 11 = 27) => item_len = 32 + 12 + 27 = 71
        buf[50..52].copy_from_slice(&71u16.to_be_bytes());
        buf[52..57].copy_from_slice(b"00002");
        buf[62] = 0x10; // is_multi_angle flag at item_start + 10
        buf[64..68].copy_from_slice(&45_000u32.to_be_bytes());
        buf[68..72].copy_from_slice(&135_000u32.to_be_bytes());
        // multi-angle header at 52 + 32 = 84
        buf[84] = 2; // num_angles = 2
        // STN starts at 84 + 2 + 10 = 96
        buf[96..98].copy_from_slice(&25u16.to_be_bytes()); // stn_len
        buf[100] = 1; // num_video = 1
        // video stream entry at 96 + 16 = 112
        buf[112] = 3; // entry_len
        buf[113] = 1; // stream_type = 1
        buf[114..116].copy_from_slice(&0x1011u16.to_be_bytes());
        buf[116] = 5; // attr_len
        buf[117] = 0x1B; // H.264
        buf[118] = 0x60; // fmt = 6 (1080p)

        let info = parse_mpls(&buf).expect("valid multi-angle mpls");
        assert!(info.is_multi_angle);
        assert_eq!(info.num_angles, 2);
        assert_eq!(info.video_summary, "1080p H.264");
    }

    #[test]
    fn parses_clpi_program_info_audio_and_pgs() {
        let mut buf = vec![0u8; 96];
        buf[0..4].copy_from_slice(b"HDMV");
        // prog_start = 40
        buf[12..16].copy_from_slice(&40u32.to_be_bytes());
        // prog_len = 40
        buf[40..44].copy_from_slice(&40u32.to_be_bytes());
        buf[45] = 1; // num_programs
        // skip 6 bytes (46..52)
        buf[52] = 2; // num_streams
        buf[53] = 0; // num_groups
        // Stream 0: PID 0x1100, attr_len = 5, DTS-HD MA (0x86), 7.1 (fmt=12 => 0xC0), lang "chi"
        buf[54..56].copy_from_slice(&0x1100u16.to_be_bytes());
        buf[56] = 5;
        buf[57] = 0x86;
        buf[58] = 0xC0;
        buf[59..62].copy_from_slice(b"chi");
        // Stream 1: PID 0x1200, attr_len = 4, PGS (0x90), lang "zho"
        buf[62..64].copy_from_slice(&0x1200u16.to_be_bytes());
        buf[64] = 4;
        buf[65] = 0x90;
        buf[66..69].copy_from_slice(b"zho");

        let info = parse_clpi_program_info(&buf).expect("valid clpi");
        assert_eq!(info.audio_streams.len(), 1);
        assert_eq!(info.audio_streams[0].pid, 0x1100);
        assert_eq!(info.audio_streams[0].lang, "chi");
        assert_eq!(info.audio_streams[0].channels, "7.1");
        assert_eq!(info.pgs_streams.len(), 1);
        assert_eq!(info.pgs_streams[0].pid, 0x1200);
        assert_eq!(info.pgs_streams[0].lang, "zho");
    }

    #[test]
    fn parses_clpi_ep_map_flat_pairs() {
        let mut buf = vec![0u8; 128];
        buf[0..4].copy_from_slice(b"HDMV");
        // cpi_start = 40
        buf[16..20].copy_from_slice(&40u32.to_be_bytes());
        // cpi_len = 64
        buf[40..44].copy_from_slice(&64u32.to_be_bytes());
        buf[45] = 1; // cpi_type = 1
        // ep_map_start = 46; num_streams = 1 at 47
        buf[47] = 1;
        // stream entry at 48..60: pid=0x1011, stream_type=1 (b3=0x04), num_coarse=2 (b5=0x08), rel_addr=16
        buf[48..50].copy_from_slice(&0x1011u16.to_be_bytes());
        buf[51] = 0x04;
        buf[52] = 0x00;
        buf[53] = 0x08;
        buf[56..60].copy_from_slice(&16u32.to_be_bytes());
        // coarse table at 46 + 16 + 4 = 66
        buf[66..70].copy_from_slice(&10u32.to_be_bytes());
        buf[70..74].copy_from_slice(&100u32.to_be_bytes());
        buf[74..78].copy_from_slice(&20u32.to_be_bytes());
        buf[78..82].copy_from_slice(&250u32.to_be_bytes());

        let flat = parse_clpi_ep_map_flat(&buf);
        assert_eq!(flat, vec![10 << 18, 100, 20 << 18, 250]);
    }

    #[test]
    fn rejects_corrupt_u32_overflow_without_panicking() {
        let mut buf = vec![0u8; 64];
        buf[0..4].copy_from_slice(b"MPLS");
        buf[8..12].copy_from_slice(&u32::MAX.to_be_bytes());
        assert!(parse_mpls(&buf).is_none());

        buf[0..4].copy_from_slice(b"HDMV");
        buf[12..16].copy_from_slice(&u32::MAX.to_be_bytes());
        buf[16..20].copy_from_slice(&u32::MAX.to_be_bytes());
        assert!(parse_clpi_program_info(&buf).is_none());
        assert!(parse_clpi_ep_map_flat(&buf).is_empty());
    }
}
