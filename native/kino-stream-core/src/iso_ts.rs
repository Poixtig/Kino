// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//
// Native 64-bit-safe Blu-ray ISO/M2TS data-plane primitives:
// - Multi-extent virtual-to-physical ISO range mapping (strict u64 offsets for 32-bit ABI safety)
// - BDAV 192-byte -> MPEG-TS 188-byte packet stripping with UHD DV EL (PID 0x1015) nullification
//   and 90 kHz PCR/PTS/DTS rebasing
// - Zero-copy PAT/PMT, AACS/scrambling & video elementary stream codec pre-scanner

pub const M2TS_PACKET_SIZE: usize = 192;
pub const TS_PACKET_SIZE: usize = 188;
const TS_SYNC_BYTE: u8 = 0x47;
const TS_DV_EL_PID: u16 = 0x1015;
const PCR_MASK_33BIT: u64 = 0x1_FFFF_FFFF;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IsoExtent {
    pub virtual_start: u64,
    pub virtual_end: u64,
    pub iso_offset: u64,
    pub length: u64,
    pub shift_90k: i64,
}

pub const MAX_ISO_COALESCE_GAP_BYTES: u64 = 256 * 1024;
pub const MAX_ISO_COALESCED_SPAN_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IsoReadOp {
    pub iso_offset: u64,
    pub length: u64,
    pub shift_90k: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CoalescedIsoSpan {
    pub start_offset: u64,
    pub end_offset_inclusive: u64,
    pub ops: Vec<IsoReadOp>,
}

/// Coalesces physically adjacent (or small-gap <= `max_gap_bytes`) forward ISO read ops into
/// unified HTTP Range spans capped at `max_span_bytes`, preserving per-op clip boundaries and
/// `shift_90k` timestamps inside `ops`.
pub fn coalesce_iso_read_ops(
    ops: Vec<IsoReadOp>,
    max_gap_bytes: u64,
    max_span_bytes: u64,
) -> Vec<CoalescedIsoSpan> {
    let mut spans: Vec<CoalescedIsoSpan> = Vec::new();
    for op in ops {
        if op.length == 0 {
            continue;
        }
        let op_end = op.iso_offset.saturating_add(op.length);
        let op_end_incl = op_end.saturating_sub(1);
        let merged = if let Some(cur) = spans.last_mut() {
            let cur_end = cur.end_offset_inclusive.saturating_add(1);
            if op.iso_offset >= cur_end {
                let gap = op.iso_offset - cur_end;
                let new_span_len = op_end.saturating_sub(cur.start_offset);
                if gap <= max_gap_bytes && new_span_len <= max_span_bytes {
                    cur.end_offset_inclusive = op_end_incl;
                    cur.ops.push(op.clone());
                    true
                } else {
                    false
                }
            } else {
                false
            }
        } else {
            false
        };
        if !merged {
            spans.push(CoalescedIsoSpan {
                start_offset: op.iso_offset,
                end_offset_inclusive: op_end_incl,
                ops: vec![op],
            });
        }
    }
    spans
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TsCodecScanResult {
    pub codec_summary: String,
    pub prefer_mpv: bool,
    pub pmt_pid: i32,
    pub aacs_packets: u32,
    pub scrambled_packets: u32,
}

/// Maps a requested virtual byte range `[virtual_offset, virtual_offset + remaining)` on the
/// output stream to physical ISO byte slices. When `bdav192` is true, `virtual_offset` is in
/// 188-byte TS coordinates while `extents` store 192-byte BDAV raw coordinates.
#[allow(dead_code)]
pub fn map_virtual_range_to_iso_slices(
    extents: &[IsoExtent],
    virtual_offset: u64,
    remaining: u64,
    bdav192: bool,
) -> Vec<IsoReadOp> {
    if extents.is_empty() || remaining == 0 {
        return Vec::new();
    }
    let (mut cursor, mut left) = if bdav192 {
        let start_pkt = virtual_offset / (TS_PACKET_SIZE as u64);
        let end_byte = virtual_offset.saturating_add(remaining);
        let end_pkt = end_byte.saturating_add((TS_PACKET_SIZE as u64) - 1) / (TS_PACKET_SIZE as u64);
        let raw_start = start_pkt.saturating_mul(M2TS_PACKET_SIZE as u64);
        let raw_len = end_pkt
            .saturating_sub(start_pkt)
            .saturating_mul(M2TS_PACKET_SIZE as u64);
        (raw_start, raw_len)
    } else {
        (virtual_offset, remaining)
    };

    let mut ops = Vec::new();
    for ext in extents {
        if left == 0 {
            break;
        }
        if cursor >= ext.virtual_end {
            continue;
        }
        if cursor < ext.virtual_start {
            break;
        }
        let in_ext = cursor - ext.virtual_start;
        let avail = ext.virtual_end - cursor;
        let take = left.min(avail);
        if take > 0 {
            ops.push(IsoReadOp {
                iso_offset: ext.iso_offset.saturating_add(in_ext),
                length: take,
                shift_90k: ext.shift_90k,
            });
            cursor = cursor.saturating_add(take);
            left = left.saturating_sub(take);
        }
    }
    ops
}

/// Scans `buf` up to `max_scan_bytes` for 3 consecutive 192-byte BDAV packets whose TS sync byte
/// (`0x47`) appears at `off + 4`, `off + 4 + 192`, and `off + 4 + 384`.
/// Returns the byte offset (`>= 0`) on match or `-1` if no sync run is found.
pub fn find_bdav_192_sync_offset(buf: &[u8], max_scan_bytes: usize) -> i32 {
    let min_needed = M2TS_PACKET_SIZE * 2 + 5;
    if buf.len() < min_needed {
        return -1;
    }
    let limit = max_scan_bytes.min(buf.len() - min_needed);
    for off in 0..=limit {
        if buf[off + 4] == TS_SYNC_BYTE
            && buf[off + 4 + M2TS_PACKET_SIZE] == TS_SYNC_BYTE
            && buf[off + 4 + M2TS_PACKET_SIZE * 2] == TS_SYNC_BYTE
        {
            return off as i32;
        }
    }
    -1
}

/// Standard ISO/IEC 13818-1 MPEG-2 PSI CRC32 (polynomial 0x04C11DB7, init 0xFFFFFFFF, no final XOR).
pub fn crc32_mpeg2(data: &[u8]) -> u32 {
    let mut crc: u32 = 0xFFFF_FFFF;
    for &b in data {
        crc ^= (b as u32) << 24;
        for _ in 0..8 {
            if (crc & 0x8000_0000) != 0 {
                crc = (crc << 1) ^ 0x04C1_1DB7;
            } else {
                crc <<= 1;
            }
        }
    }
    crc
}

/// Repairs a broken MPEG-2 PSI CRC32 in-place on single-packet PAT (PID 0x0000, table_id 0x00)
/// or Blu-ray BDAV PMT (PID 0x0100, table_id 0x02) TS packets. DIY/fan-muxed Blu-ray ISOs
/// frequently patch PAT/PMT tracks without updating the trailing CRC32; Media3's SectionReader
/// strictly rejects bad CRCs and stalls at 0 MiB with no PMT, while FFmpeg/MPV ignores them.
pub fn repair_psi_crc32_if_needed(pkt: &mut [u8]) -> bool {
    if pkt.len() < TS_PACKET_SIZE || pkt[0] != TS_SYNC_BYTE {
        return false;
    }
    let pusi = (pkt[1] & 0x40) != 0;
    if !pusi {
        return false;
    }
    let pid = (((pkt[1] & 0x1F) as u16) << 8) | (pkt[2] as u16);
    let expected_table_id: u8 = match pid {
        0x0000 => 0x00,
        0x0100 => 0x02,
        _ => return false,
    };
    if ((pkt[3] >> 6) & 0x03) != 0 {
        return false;
    }
    let afc = (pkt[3] >> 4) & 0x03;
    if (afc & 0x01) == 0 {
        return false;
    }
    let mut off: usize = 4;
    if (afc & 0x02) != 0 {
        if off >= TS_PACKET_SIZE {
            return false;
        }
        let af_len = pkt[off] as usize;
        off = off.saturating_add(1 + af_len);
    }
    if off >= TS_PACKET_SIZE {
        return false;
    }
    let ptr = pkt[off] as usize;
    off = off.saturating_add(1 + ptr);
    if off + 12 > TS_PACKET_SIZE || pkt[off] != expected_table_id {
        return false;
    }
    if (pkt[off + 1] & 0x80) == 0 {
        return false;
    }
    let sec_len = (((pkt[off + 1] & 0x0F) as usize) << 8) | (pkt[off + 2] as usize);
    let total_len = 3usize.saturating_add(sec_len);
    if sec_len < 9 || off.saturating_add(total_len) > TS_PACKET_SIZE {
        return false;
    }
    let sec_end = off + total_len;
    if crc32_mpeg2(&pkt[off..sec_end]) == 0 {
        return false;
    }
    let crc = crc32_mpeg2(&pkt[off..sec_end - 4]);
    let crc_off = sec_end - 4;
    pkt[crc_off] = ((crc >> 24) & 0xFF) as u8;
    pkt[crc_off + 1] = ((crc >> 16) & 0xFF) as u8;
    pkt[crc_off + 2] = ((crc >> 8) & 0xFF) as u8;
    pkt[crc_off + 3] = (crc & 0xFF) as u8;
    true
}

/// Strips 4-byte BDAV arrival timestamps from full 192-byte M2TS packets in `raw` directly into
/// pre-allocated `out`, nullifying UHD Blu-ray Dolby Vision Enhancement Layer packets (PID 0x1015)
/// to MPEG-TS Null Packets (PID 0x1FFF) and optionally rebasing 90 kHz PCR/PTS/DTS timestamps.
/// Returns the number of full 192-byte packets processed.
pub fn strip_bdav_192_to_188_into(raw: &[u8], out: &mut [u8], shift_90k: i64) -> usize {
    strip_bdav_192_to_188_into_ex(raw, out, shift_90k, false)
}

pub fn strip_bdav_192_to_188_into_ex(
    raw: &[u8],
    out: &mut [u8],
    shift_90k: i64,
    keep_dv_el: bool,
) -> usize {
    let full_pkts = (raw.len() / M2TS_PACKET_SIZE).min(out.len() / TS_PACKET_SIZE);
    if full_pkts == 0 {
        return 0;
    }
    for i in 0..full_pkts {
        let src_off = i * M2TS_PACKET_SIZE + 4;
        let dst_off = i * TS_PACKET_SIZE;
        let dst_pkt = &mut out[dst_off..dst_off + TS_PACKET_SIZE];
        dst_pkt.copy_from_slice(&raw[src_off..src_off + TS_PACKET_SIZE]);
        if dst_pkt[0] == TS_SYNC_BYTE {
            let pid = (((dst_pkt[1] & 0x1F) as u16) << 8) | (dst_pkt[2] as u16);
            if pid == TS_DV_EL_PID && !keep_dv_el {
                // Strip UHD Blu-ray Dolby Vision Enhancement Layer (PID 0x1015)
                // to MPEG-TS Null Packet (PID 0x1FFF) to prevent black-screen
                // track confusion and reduce ExoPlayer buffer pressure.
                dst_pkt[1] = 0x1F;
                dst_pkt[2] = 0xFF;
                dst_pkt[3] = 0x10;
            } else {
                if pid == 0x0000 || pid == 0x0100 {
                    repair_psi_crc32_if_needed(dst_pkt);
                }
                if shift_90k != 0 {
                    shift_ts_packet(dst_pkt, shift_90k);
                }
            }
        }
    }
    full_pkts
}

/// Appends stripped 188-byte TS packets into `out`.
/// Returns the number of full 192-byte packets consumed.
#[allow(dead_code)]
pub fn strip_bdav_192_to_188(raw: &[u8], out: &mut Vec<u8>, shift_90k: i64) -> usize {
    let full_pkts = raw.len() / M2TS_PACKET_SIZE;
    if full_pkts == 0 {
        return 0;
    }
    let start = out.len();
    out.resize(start + full_pkts * TS_PACKET_SIZE, 0);
    strip_bdav_192_to_188_into(raw, &mut out[start..], shift_90k)
}

/// Rebases 33-bit 90 kHz PCR, PTS, and DTS fields inside a single 188-byte TS packet.
pub fn shift_ts_packet(pkt: &mut [u8], shift_90k: i64) {
    if pkt.len() < TS_PACKET_SIZE || pkt[0] != TS_SYNC_BYTE {
        return;
    }
    let pusi = (pkt[1] & 0x40) != 0;
    let afc = (pkt[3] >> 4) & 0x03;
    let mut payload_off: usize = 4;

    if (afc & 0x02) != 0 {
        if payload_off >= TS_PACKET_SIZE {
            return;
        }
        let af_len = pkt[payload_off] as usize;
        if af_len >= 7 && payload_off + 1 + af_len <= TS_PACKET_SIZE {
            let af_flags = pkt[payload_off + 1];
            if (af_flags & 0x10) != 0 {
                let p = payload_off + 2;
                let pcr_base = ((pkt[p] as u64) << 25)
                    | ((pkt[p + 1] as u64) << 17)
                    | ((pkt[p + 2] as u64) << 9)
                    | ((pkt[p + 3] as u64) << 1)
                    | (((pkt[p + 4] as u64) >> 7) & 0x01);
                let shifted = pcr_base.wrapping_add(shift_90k as u64) & PCR_MASK_33BIT;
                pkt[p] = ((shifted >> 25) & 0xFF) as u8;
                pkt[p + 1] = ((shifted >> 17) & 0xFF) as u8;
                pkt[p + 2] = ((shifted >> 9) & 0xFF) as u8;
                pkt[p + 3] = ((shifted >> 1) & 0xFF) as u8;
                pkt[p + 4] = (((shifted & 0x01) as u8) << 7) | (pkt[p + 4] & 0x7F);
            }
        }
        payload_off = payload_off.saturating_add(1 + af_len);
    }

    if !pusi || (afc & 0x01) == 0 || payload_off + 14 > TS_PACKET_SIZE {
        return;
    }
    if pkt[payload_off] != 0 || pkt[payload_off + 1] != 0 || pkt[payload_off + 2] != 1 {
        return;
    }
    let stream_id = pkt[payload_off + 3];
    if matches!(
        stream_id,
        0xBC | 0xBE | 0xBF | 0xF0 | 0xF1 | 0xF2 | 0xF8 | 0xFF
    ) {
        return;
    }
    if (pkt[payload_off + 6] & 0xC0) != 0x80 {
        return;
    }
    let pts_dts_flags = (pkt[payload_off + 7] >> 6) & 0x03;
    let pes_hdr_len = pkt[payload_off + 8] as usize;
    if (pts_dts_flags == 2 || pts_dts_flags == 3)
        && pes_hdr_len >= 5
        && payload_off + 14 <= TS_PACKET_SIZE
    {
        shift_pes_timestamp(pkt, payload_off + 9, shift_90k);
    }
    if pts_dts_flags == 3 && pes_hdr_len >= 10 && payload_off + 19 <= TS_PACKET_SIZE {
        shift_pes_timestamp(pkt, payload_off + 14, shift_90k);
    }
}

fn shift_pes_timestamp(pkt: &mut [u8], p: usize, shift_90k: i64) {
    let b0 = pkt[p];
    let b1 = pkt[p + 1];
    let b2 = pkt[p + 2];
    let b3 = pkt[p + 3];
    let b4 = pkt[p + 4];
    let ts = ((((b0 >> 1) & 0x07) as u64) << 30)
        | ((b1 as u64) << 22)
        | ((((b2 >> 1) & 0x7F) as u64) << 15)
        | ((b3 as u64) << 7)
        | (((b4 >> 1) & 0x7F) as u64);
    let s = ts.wrapping_add(shift_90k as u64) & PCR_MASK_33BIT;
    pkt[p] = (b0 & 0xF1) | ((((s >> 30) & 0x07) as u8) << 1);
    pkt[p + 1] = ((s >> 22) & 0xFF) as u8;
    pkt[p + 2] = (b2 & 0x01) | ((((s >> 15) & 0x7F) as u8) << 1);
    pkt[p + 3] = ((s >> 7) & 0xFF) as u8;
    pkt[p + 4] = (b4 & 0x01) | (((s & 0x7F) as u8) << 1);
}

/// Scans an initial M2TS/TS buffer for PAT (PID 0x0000) -> PMT -> video elementary stream type,
/// while simultaneously counting BDAV AACS `copy_permission_indicator != 0` and TS
/// `transport_scrambling_control != 0` packets for zero-extra-request encryption diagnostics.
/// Sets `prefer_mpv = true` strictly on confirmed ExoPlayer-incompatible video codecs (VC-1 / MVC-only).
pub fn scan_ts_pat_pmt_and_codec(
    buf: &[u8],
    is_bdav192: bool,
    sync_offset: usize,
) -> TsCodecScanResult {
    let stride = if is_bdav192 {
        M2TS_PACKET_SIZE
    } else {
        TS_PACKET_SIZE
    };
    let ts_lead = if is_bdav192 { 4 } else { 0 };
    if buf.len() < sync_offset.saturating_add(stride) {
        return TsCodecScanResult {
            codec_summary: "NO_PMT".to_string(),
            prefer_mpv: false,
            pmt_pid: -1,
            aacs_packets: 0,
            scrambled_packets: 0,
        };
    }

    let mut pmt_pids: Vec<u16> = Vec::new();
    let mut aacs_packets: u32 = 0;
    let mut scrambled_packets: u32 = 0;
    let mut pos = sync_offset;
    while pos + stride <= buf.len() {
        let pkt = pos + ts_lead;
        if buf[pkt] == TS_SYNC_BYTE {
            let pusi = (buf[pkt + 1] & 0x40) != 0;
            let pid = (((buf[pkt + 1] & 0x1F) as u16) << 8) | (buf[pkt + 2] as u16);
            if pid != 0x1FFF {
                if is_bdav192 && ((buf[pos] >> 6) & 0x03) != 0 {
                    aacs_packets = aacs_packets.saturating_add(1);
                }
                if ((buf[pkt + 3] >> 6) & 0x03) != 0 {
                    scrambled_packets = scrambled_packets.saturating_add(1);
                }
            }
            if pid == 0x0000 && pusi {
                let afc = (buf[pkt + 3] >> 4) & 0x03;
                if (afc & 0x01) != 0 {
                    let mut off = pkt + 4;
                    if (afc & 0x02) != 0 && off < pkt + TS_PACKET_SIZE {
                        let af_len = buf[off] as usize;
                        off = off.saturating_add(1 + af_len);
                    }
                    if off < pkt + TS_PACKET_SIZE {
                        let ptr = buf[off] as usize;
                        off = off.saturating_add(1 + ptr);
                        if off + 8 <= pkt + TS_PACKET_SIZE && buf[off] == 0x00 {
                            let sec_len =
                                (((buf[off + 1] & 0x0F) as usize) << 8) | (buf[off + 2] as usize);
                            let sec_end = (pkt + TS_PACKET_SIZE)
                                .min(off.saturating_add(3 + sec_len).saturating_sub(4));
                            let mut entry = off + 8;
                            while entry + 4 <= sec_end {
                                let prog = ((buf[entry] as u16) << 8) | (buf[entry + 1] as u16);
                                let pmt = (((buf[entry + 2] & 0x1F) as u16) << 8)
                                    | (buf[entry + 3] as u16);
                                if prog != 0 && pmt != 0 && !pmt_pids.contains(&pmt) {
                                    pmt_pids.push(pmt);
                                }
                                entry += 4;
                            }
                        }
                    }
                }
            }
        }
        pos += stride;
    }
    let pat_found = !pmt_pids.is_empty();
    if !pat_found {
        pmt_pids.push(0x0100);
    }

    let mut codecs: Vec<&'static str> = Vec::new();
    let mut found_pmt: i32 = -1;
    pos = sync_offset;
    while pos + stride <= buf.len() {
        let pkt = pos + ts_lead;
        if buf[pkt] == TS_SYNC_BYTE {
            let pusi = (buf[pkt + 1] & 0x40) != 0;
            let pid = (((buf[pkt + 1] & 0x1F) as u16) << 8) | (buf[pkt + 2] as u16);
            if pusi && pmt_pids.contains(&pid) {
                let afc = (buf[pkt + 3] >> 4) & 0x03;
                if (afc & 0x01) != 0 {
                    let mut off = pkt + 4;
                    if (afc & 0x02) != 0 && off < pkt + TS_PACKET_SIZE {
                        let af_len = buf[off] as usize;
                        off = off.saturating_add(1 + af_len);
                    }
                    if off < pkt + TS_PACKET_SIZE {
                        let ptr = buf[off] as usize;
                        off = off.saturating_add(1 + ptr);
                        if off + 12 <= pkt + TS_PACKET_SIZE && buf[off] == 0x02 {
                            found_pmt = pid as i32;
                            let sec_len =
                                (((buf[off + 1] & 0x0F) as usize) << 8) | (buf[off + 2] as usize);
                            let prog_info_len =
                                (((buf[off + 10] & 0x0F) as usize) << 8) | (buf[off + 11] as usize);
                            let sec_end = (pkt + TS_PACKET_SIZE)
                                .min(off.saturating_add(3 + sec_len).saturating_sub(4));
                            let mut es = off.saturating_add(12 + prog_info_len);
                            while es + 5 <= sec_end {
                                let st = buf[es];
                                let es_info_len = (((buf[es + 3] & 0x0F) as usize) << 8)
                                    | (buf[es + 4] as usize);
                                let name = match st {
                                    0x1B => Some("H264"),
                                    0x24 => Some("HEVC"),
                                    0xEA => Some("VC1"),
                                    0x02 => Some("MPEG2"),
                                    0x01 => Some("MPEG1"),
                                    0x20 => Some("MVC"),
                                    _ => None,
                                };
                                if let Some(c) = name {
                                    if !codecs.contains(&c) {
                                        codecs.push(c);
                                    }
                                }
                                es = es.saturating_add(5 + es_info_len);
                            }
                            if !codecs.is_empty() {
                                break;
                            }
                        }
                    }
                }
            }
        }
        pos += stride;
    }

    let enc_suffix = if aacs_packets >= 4 {
        "/AACS"
    } else if scrambled_packets >= 4 {
        "/ENC"
    } else {
        ""
    };

    if found_pmt < 0 {
        return TsCodecScanResult {
            codec_summary: format!("NO_PMT{}", enc_suffix),
            prefer_mpv: false,
            pmt_pid: -1,
            aacs_packets,
            scrambled_packets,
        };
    }
    if codecs.is_empty() {
        return TsCodecScanResult {
            codec_summary: format!("NO_VIDEO{}", enc_suffix),
            prefer_mpv: false,
            pmt_pid: found_pmt,
            aacs_packets,
            scrambled_packets,
        };
    }
    let has_exo = codecs.contains(&"H264") || codecs.contains(&"HEVC") || codecs.contains(&"MPEG2");
    let prefer_mpv = !has_exo && (codecs.contains(&"VC1") || codecs.contains(&"MVC"));
    let pat_suffix = if !pat_found { "/NOPAT" } else { "" };
    TsCodecScanResult {
        codec_summary: format!("{}{}{}", codecs.join("+"), pat_suffix, enc_suffix),
        prefer_mpv,
        pmt_pid: found_pmt,
        aacs_packets,
        scrambled_packets,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn maps_large_64bit_offsets_across_extents() {
        let base: u64 = 50_000_000_000; // > 4 GiB (32-bit overflow guard)
        let ext = vec![
            IsoExtent {
                virtual_start: 0,
                virtual_end: 192 * 10,
                iso_offset: base,
                length: 192 * 10,
                shift_90k: 0,
            },
            IsoExtent {
                virtual_start: 192 * 10,
                virtual_end: 192 * 20,
                iso_offset: base + 1_000_000,
                length: 192 * 10,
                shift_90k: 90_000,
            },
        ];
        let ops = map_virtual_range_to_iso_slices(&ext, 188 * 9, 188 * 2, true);
        assert_eq!(ops.len(), 2);
        assert_eq!(ops[0].iso_offset, base + 192 * 9);
        assert_eq!(ops[0].length, 192);
        assert_eq!(ops[1].iso_offset, base + 1_000_000);
        assert_eq!(ops[1].length, 192);
        assert_eq!(ops[1].shift_90k, 90_000);
    }

    #[test]
    fn strips_bdav_192_to_188_and_nullifies_dv_el_pid() {
        let mut raw = vec![0u8; M2TS_PACKET_SIZE * 2];
        // Packet 0: normal PID 0x1011
        raw[4] = TS_SYNC_BYTE;
        raw[5] = 0x10;
        raw[6] = 0x11;
        // Packet 1: Dolby Vision Enhancement Layer PID 0x1015
        raw[M2TS_PACKET_SIZE + 4] = TS_SYNC_BYTE;
        raw[M2TS_PACKET_SIZE + 5] = 0x10;
        raw[M2TS_PACKET_SIZE + 6] = 0x15;
        let mut out = vec![0u8; TS_PACKET_SIZE * 2];
        let count = strip_bdav_192_to_188_into(&raw, &mut out, 0);
        assert_eq!(count, 2);
        assert_eq!(out[0], TS_SYNC_BYTE);
        assert_eq!(out[1], 0x10);
        assert_eq!(out[2], 0x11);
        // Packet 1 nullified to PID 0x1FFF
        assert_eq!(out[TS_PACKET_SIZE], TS_SYNC_BYTE);
        assert_eq!(out[TS_PACKET_SIZE + 1], 0x1F);
        assert_eq!(out[TS_PACKET_SIZE + 2], 0xFF);
        assert_eq!(out[TS_PACKET_SIZE + 3], 0x10);
    }

    #[test]
    fn finds_shifted_bdav_192_sync_offset() {
        let mut buf = vec![0u8; M2TS_PACKET_SIZE * 4];
        let shift = 17;
        buf[shift + 4] = TS_SYNC_BYTE;
        buf[shift + 4 + M2TS_PACKET_SIZE] = TS_SYNC_BYTE;
        buf[shift + 4 + M2TS_PACKET_SIZE * 2] = TS_SYNC_BYTE;
        assert_eq!(find_bdav_192_sync_offset(&buf, 64), shift as i32);
        assert_eq!(find_bdav_192_sync_offset(&buf, 10), -1);
    }

    #[test]
    fn detects_aacs_copy_permission_indicator() {
        let mut buf = vec![0u8; M2TS_PACKET_SIZE * 6];
        for i in 0..6 {
            let pos = i * M2TS_PACKET_SIZE;
            buf[pos] = 0x40; // copy_permission_indicator = 1 (AACS)
            buf[pos + 4] = TS_SYNC_BYTE;
            buf[pos + 5] = 0x10;
            buf[pos + 6] = 0x11;
        }
        let scan = scan_ts_pat_pmt_and_codec(&buf, true, 0);
        assert_eq!(scan.aacs_packets, 6);
        assert_eq!(scan.codec_summary, "NO_PMT/AACS");
        assert!(!scan.prefer_mpv);
    }

    #[test]
    fn repairs_corrupt_pmt_crc32_in_strip_bdav_192() {
        let mut raw = vec![0xFFu8; M2TS_PACKET_SIZE];
        // 4-byte BDAV header = 0
        raw[0] = 0;
        raw[1] = 0;
        raw[2] = 0;
        raw[3] = 0;
        // TS header: sync 0x47, PUSI=1, PID=0x0100, payload only (afc=1)
        let p = 4;
        raw[p] = TS_SYNC_BYTE;
        raw[p + 1] = 0x41;
        raw[p + 2] = 0x00;
        raw[p + 3] = 0x10;
        raw[p + 4] = 0x00; // pointer_field = 0
        // Minimal PMT section (table_id=0x02, section_syntax_indicator=1, sec_len=18)
        let s = p + 5;
        raw[s] = 0x02;
        raw[s + 1] = 0xB0;
        raw[s + 2] = 18; // 9 bytes header after len + 5 bytes ES + 4 bytes CRC = 18
        raw[s + 3] = 0x00;
        raw[s + 4] = 0x01; // program_number = 1
        raw[s + 5] = 0xC1;
        raw[s + 6] = 0x00;
        raw[s + 7] = 0x00;
        raw[s + 8] = 0xF0;
        raw[s + 9] = 0x01; // PCR_PID = 0x1001
        raw[s + 10] = 0xF0;
        raw[s + 11] = 0x00; // program_info_length = 0
        // ES: H264 (0x1B), PID 0x1011, es_info_len = 0
        raw[s + 12] = 0x1B;
        raw[s + 13] = 0xF0;
        raw[s + 14] = 0x11;
        raw[s + 15] = 0xF0;
        raw[s + 16] = 0x00;
        // Deliberately bogus CRC32
        raw[s + 17] = 0xDE;
        raw[s + 18] = 0xAD;
        raw[s + 19] = 0xBE;
        raw[s + 20] = 0xEF;

        let mut out = vec![0u8; TS_PACKET_SIZE];
        let count = strip_bdav_192_to_188_into(&raw, &mut out, 0);
        assert_eq!(count, 1);
        // Repaired section must satisfy MPEG-2 CRC32 residue == 0
        assert_eq!(crc32_mpeg2(&out[5..5 + 3 + 18]), 0);
    }

    #[test]
    fn coalesces_adjacent_and_small_gap_iso_ops_while_splitting_large_gaps() {
        let ops = vec![
            IsoReadOp { iso_offset: 1000, length: 1920, shift_90k: 0 },
            // Exact physical adjacency with a different clip timestamp shift
            IsoReadOp { iso_offset: 2920, length: 1920, shift_90k: 90_000 },
            // Small 64 KiB gap -> should coalesce into same span
            IsoReadOp { iso_offset: 2920 + 1920 + 65_536, length: 1920, shift_90k: 180_000 },
            // Large 512 KiB gap -> must split into a new span
            IsoReadOp { iso_offset: 2920 + 1920 + 65_536 + 1920 + 524_288, length: 3840, shift_90k: 0 },
            // Backward seek -> must split into a new span
            IsoReadOp { iso_offset: 4096, length: 1920, shift_90k: 0 },
        ];
        let spans = coalesce_iso_read_ops(ops, MAX_ISO_COALESCE_GAP_BYTES, MAX_ISO_COALESCED_SPAN_BYTES);
        assert_eq!(spans.len(), 3);
        assert_eq!(spans[0].start_offset, 1000);
        assert_eq!(spans[0].ops.len(), 3);
        assert_eq!(spans[0].ops[1].shift_90k, 90_000);
        assert_eq!(spans[0].ops[2].shift_90k, 180_000);
        assert_eq!(spans[1].ops.len(), 1);
        assert_eq!(spans[2].start_offset, 4096);
        assert_eq!(spans[2].ops.len(), 1);
    }
}
