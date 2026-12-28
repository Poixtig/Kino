// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//
// Zero-GC Rust off-heap Blu-ray/DVD ISO streaming data plane.
// Reuses `fetcher::spawn_sliding_stream` and `ring_cache::RingBlockCache` to fetch
// physical ISO extents off the JVM heap and transforms BDAV 192-byte M2TS packets into
// 188-byte MPEG-TS packets (with DV EL stripping, 90 kHz timestamp shifting, PSI CRC32
// repair, and optional /NOPAT PAT injection) directly into the local Hyper HTTP stream.

use std::sync::atomic::AtomicU64;
use std::sync::Arc;

use bytes::Bytes;
use reqwest::Client;
use serde::Deserialize;
use tokio::sync::mpsc;

use crate::fetcher::spawn_sliding_stream;
use crate::iso_ts::{
    coalesce_iso_read_ops, crc32_mpeg2, map_virtual_range_to_iso_slices,
    strip_bdav_192_to_188_into_ex, IsoExtent, MAX_ISO_COALESCED_SPAN_BYTES,
    MAX_ISO_COALESCE_GAP_BYTES, M2TS_PACKET_SIZE, TS_PACKET_SIZE,
};
use crate::ring_cache::RingBlockCache;
use crate::session::StreamSession;

const TS_SYNC_BYTE: u8 = 0x47;
const TS_NULL_PID: u16 = 0x1FFF;
const DEFAULT_PMT_PID: u16 = 0x0100;

#[derive(Deserialize)]
struct IsoExtentDto {
    vs: u64,
    ve: u64,
    off: u64,
    len: u64,
    #[serde(default)]
    sh: i64,
}

pub struct IsoSessionMeta {
    pub stream: Arc<StreamSession>,
    pub extents: Vec<IsoExtent>,
    pub bdav192: bool,
    pub inject_pat: bool,
    pub is_bdmv: bool,
    pub dv_p7_to_p81: bool,
    pub total_length: u64,
    pub mime_type: String,
}

pub fn parse_extents_json(raw: &str) -> Vec<IsoExtent> {
    let Ok(dtos) = serde_json::from_str::<Vec<IsoExtentDto>>(raw) else {
        return Vec::new();
    };
    dtos.into_iter()
        .filter(|d| d.len > 0 && d.ve > d.vs)
        .map(|d| IsoExtent {
            virtual_start: d.vs,
            virtual_end: d.ve,
            iso_offset: d.off,
            length: d.len,
            shift_90k: d.sh,
        })
        .collect()
}

/// Builds a valid 188-byte MPEG-2 TS PAT packet (PID 0x0000) mapping Program 1 -> `pmt_pid`.
pub fn build_synthesized_pat_packet(pmt_pid: u16) -> [u8; TS_PACKET_SIZE] {
    let mut pkt = [0xFFu8; TS_PACKET_SIZE];
    pkt[0] = TS_SYNC_BYTE;
    pkt[1] = 0x40; // PUSI=1, PID=0x0000
    pkt[2] = 0x00;
    pkt[3] = 0x10; // payload only, CC=0
    pkt[4] = 0x00; // pointer_field=0
    // PAT section (16 bytes total: 3 header + 13 section_length)
    pkt[5] = 0x00; // table_id=0x00 (PAT)
    pkt[6] = 0xB0; // section_syntax_indicator=1
    pkt[7] = 0x0D; // section_length=13
    pkt[8] = 0x00; // transport_stream_id=1
    pkt[9] = 0x01;
    pkt[10] = 0xC1; // version=0, current_next=1
    pkt[11] = 0x00; // section_number=0
    pkt[12] = 0x00; // last_section_number=0
    pkt[13] = 0x00; // program_number=1
    pkt[14] = 0x01;
    pkt[15] = 0xE0 | (((pmt_pid >> 8) & 0x1F) as u8);
    pkt[16] = (pmt_pid & 0xFF) as u8;
    let crc = crc32_mpeg2(&pkt[5..17]);
    pkt[17] = ((crc >> 24) & 0xFF) as u8;
    pkt[18] = ((crc >> 16) & 0xFF) as u8;
    pkt[19] = ((crc >> 8) & 0xFF) as u8;
    pkt[20] = (crc & 0xFF) as u8;
    pkt
}

/// Spawns an async off-heap virtual ISO stream over `[start, end]` inclusive.
/// Automatically cancels all upstream slice tasks as soon as the HTTP receiver closes or
/// `meta.stream` is cancelled.
pub fn spawn_iso_virtual_stream(
    client: Client,
    meta: Arc<IsoSessionMeta>,
    cache: Arc<RingBlockCache>,
    global_bytes: Arc<AtomicU64>,
    start: u64,
    end: u64,
) -> mpsc::Receiver<Result<Bytes, String>> {
    let iso_cap = if meta.stream.is_32bit { 16 } else { 24 };
    let (tx, rx) = mpsc::channel::<Result<Bytes, String>>(iso_cap);
    let content_len = end.saturating_sub(start).saturating_add(1);
    let ops = map_virtual_range_to_iso_slices(&meta.extents, start, content_len, meta.bdav192);
    let spans = coalesce_iso_read_ops(
        ops,
        MAX_ISO_COALESCE_GAP_BYTES,
        MAX_ISO_COALESCED_SPAN_BYTES,
    );

    tokio::spawn(async move {
        if spans.is_empty() || content_len == 0 {
            return;
        }
        let mut left = content_len;
        if !meta.bdav192 {
            for span in spans {
                if left == 0 || meta.stream.is_cancelled() || tx.is_closed() {
                    break;
                }
                let mut seg_rx = spawn_sliding_stream(
                    client.clone(),
                    meta.stream.clone(),
                    cache.clone(),
                    global_bytes.clone(),
                    span.start_offset,
                    span.end_offset_inclusive,
                    None,
                );
                let mut phys_cursor = span.start_offset;
                let mut op_idx = 0usize;
                loop {
                    if left == 0 || op_idx >= span.ops.len() || meta.stream.is_cancelled() {
                        break;
                    }
                    let next = tokio::select! {
                        biased;
                        _ = tx.closed() => break,
                        item = seg_rx.recv() => item,
                    };
                    match next {
                        Some(Ok(chunk)) => {
                            let mut chunk_pos = 0usize;
                            while chunk_pos < chunk.len() && op_idx < span.ops.len() && left > 0 {
                                let op = &span.ops[op_idx];
                                let op_end = op.iso_offset.saturating_add(op.length);
                                let rem_chunk = (chunk.len() - chunk_pos) as u64;
                                if phys_cursor < op.iso_offset {
                                    let gap = op.iso_offset - phys_cursor;
                                    let skip = gap.min(rem_chunk) as usize;
                                    chunk_pos += skip;
                                    phys_cursor = phys_cursor.saturating_add(skip as u64);
                                    continue;
                                }
                                if phys_cursor >= op_end {
                                    op_idx += 1;
                                    continue;
                                }
                                let avail_in_op = op_end - phys_cursor;
                                let take = avail_in_op.min(rem_chunk).min(left) as usize;
                                let out_chunk = if chunk_pos == 0 && take == chunk.len() {
                                    chunk.clone()
                                } else {
                                    chunk.slice(chunk_pos..chunk_pos + take)
                                };
                                if tx.send(Ok(out_chunk)).await.is_err() {
                                    return;
                                }
                                left = left.saturating_sub(take as u64);
                                chunk_pos += take;
                                phys_cursor = phys_cursor.saturating_add(take as u64);
                                if phys_cursor >= op_end {
                                    op_idx += 1;
                                }
                            }
                        }
                        Some(Err(e)) => {
                            let _ = tx.send(Err(e)).await;
                            return;
                        }
                        None => break,
                    }
                }
            }
            return;
        }

        // BDAV 192-byte -> MPEG-TS 188-byte off-heap streaming pipeline with physical Range coalescing
        let mut in_pkt_off = (start % (TS_PACKET_SIZE as u64)) as usize;
        let syn_pat = if meta.inject_pat {
            Some(build_synthesized_pat_packet(DEFAULT_PMT_PID))
        } else {
            None
        };
        let mut carry: Vec<u8> = Vec::with_capacity(M2TS_PACKET_SIZE);
        let mut work_raw: Vec<u8> = Vec::new();
        let mut work_ts: Vec<u8> = Vec::new();
        let keep_dv_el = meta.dv_p7_to_p81;

        for span in spans {
            if left == 0 || meta.stream.is_cancelled() || tx.is_closed() {
                break;
            }
            carry.clear();
            let mut seg_rx = spawn_sliding_stream(
                client.clone(),
                meta.stream.clone(),
                cache.clone(),
                global_bytes.clone(),
                span.start_offset,
                span.end_offset_inclusive,
                None,
            );
            let mut phys_cursor = span.start_offset;
            let mut op_idx = 0usize;
            loop {
                if left == 0 || op_idx >= span.ops.len() || meta.stream.is_cancelled() {
                    break;
                }
                let next = tokio::select! {
                    biased;
                    _ = tx.closed() => break,
                    item = seg_rx.recv() => item,
                };
                match next {
                    Some(Ok(chunk)) => {
                        let mut chunk_pos = 0usize;
                        while chunk_pos < chunk.len() && op_idx < span.ops.len() && left > 0 {
                            let op = &span.ops[op_idx];
                            let op_end = op.iso_offset.saturating_add(op.length);
                            let rem_chunk = (chunk.len() - chunk_pos) as u64;
                            if phys_cursor < op.iso_offset {
                                let gap = op.iso_offset - phys_cursor;
                                let skip = gap.min(rem_chunk) as usize;
                                chunk_pos += skip;
                                phys_cursor = phys_cursor.saturating_add(skip as u64);
                                continue;
                            }
                            if phys_cursor >= op_end {
                                carry.clear();
                                op_idx += 1;
                                continue;
                            }
                            let avail_in_op = op_end - phys_cursor;
                            let take = avail_in_op.min(rem_chunk) as usize;
                            let slice = &chunk[chunk_pos..chunk_pos + take];
                            chunk_pos += take;
                            phys_cursor = phys_cursor.saturating_add(take as u64);

                            work_raw.clear();
                            if !carry.is_empty() {
                                work_raw.extend_from_slice(&carry);
                                carry.clear();
                            }
                            work_raw.extend_from_slice(slice);
                            let full_pkts = work_raw.len() / M2TS_PACKET_SIZE;
                            let consumed = full_pkts * M2TS_PACKET_SIZE;
                            if consumed < work_raw.len() {
                                carry.extend_from_slice(&work_raw[consumed..]);
                            }
                            if full_pkts > 0 {
                                let ts_bytes = full_pkts * TS_PACKET_SIZE;
                                if work_ts.len() < ts_bytes {
                                    work_ts.resize(ts_bytes, 0);
                                }
                                let done_pkts = strip_bdav_192_to_188_into_ex(
                                    &work_raw[..consumed],
                                    &mut work_ts[..ts_bytes],
                                    op.shift_90k,
                                    keep_dv_el,
                                );
                                if done_pkts > 0 {
                                    let out_total = done_pkts * TS_PACKET_SIZE;
                                    if let Some(ref pat) = syn_pat {
                                        let mut injected = 0usize;
                                        for pi in 0..done_pkts {
                                            let po = pi * TS_PACKET_SIZE;
                                            if work_ts[po] == TS_SYNC_BYTE {
                                                let pid = (((work_ts[po + 1] & 0x1F) as u16) << 8)
                                                    | (work_ts[po + 2] as u16);
                                                if pid == TS_NULL_PID {
                                                    work_ts[po..po + TS_PACKET_SIZE]
                                                        .copy_from_slice(pat);
                                                    injected += 1;
                                                    if injected >= 2 {
                                                        break;
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if in_pkt_off < out_total {
                                        let avail = out_total - in_pkt_off;
                                        let emit = (avail as u64).min(left) as usize;
                                        let payload = Bytes::copy_from_slice(
                                            &work_ts[in_pkt_off..in_pkt_off + emit],
                                        );
                                        in_pkt_off = 0;
                                        if tx.send(Ok(payload)).await.is_err() {
                                            return;
                                        }
                                        left = left.saturating_sub(emit as u64);
                                    } else {
                                        in_pkt_off = in_pkt_off.saturating_sub(out_total);
                                    }
                                }
                            }
                            // Each IsoExtent corresponds to an independent M2TS clip; never carry
                            // leftover unaligned bytes across extent boundaries.
                            if phys_cursor >= op_end {
                                carry.clear();
                                op_idx += 1;
                            }
                        }
                    }
                    Some(Err(e)) => {
                        let _ = tx.send(Err(e)).await;
                        return;
                    }
                    None => break,
                }
            }
        }
    });

    rx
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_extents_json_safely() {
        let json = r#"[{"vs":0,"ve":1920,"off":4096,"len":1920,"sh":90000},{"vs":1920,"ve":1920,"off":0,"len":0}]"#;
        let exts = parse_extents_json(json);
        assert_eq!(exts.len(), 1);
        assert_eq!(exts[0].virtual_start, 0);
        assert_eq!(exts[0].virtual_end, 1920);
        assert_eq!(exts[0].iso_offset, 4096);
        assert_eq!(exts[0].length, 1920);
        assert_eq!(exts[0].shift_90k, 90000);
    }

    #[test]
    fn synthesized_pat_has_valid_mpeg2_crc32() {
        let pat = build_synthesized_pat_packet(0x0100);
        assert_eq!(pat[0], 0x47);
        assert_eq!(pat[1], 0x40);
        assert_eq!(pat[2], 0x00);
        assert_eq!(crc32_mpeg2(&pat[5..21]), 0);
    }
}
