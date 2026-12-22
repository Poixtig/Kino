// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
use serde::Serialize;

const ISO_SECTOR_SIZE: u64 = 2048;
const MAX_DIR_ENTRIES: usize = 65_536;
const MAX_EXTENTS: usize = 16_384;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct UdfFidEntry {
    pub name: String,
    #[serde(rename = "isDir")]
    pub is_dir: bool,
    pub icb: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct UdfExtent {
    #[serde(rename = "isoOffset")]
    pub iso_offset: u64,
    pub length: u64,
    #[serde(rename = "inMeta")]
    pub in_meta: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct UdfFileEntryParsed {
    #[serde(rename = "adType")]
    pub ad_type: u8,
    #[serde(rename = "infoLen")]
    pub info_len: u64,
    #[serde(rename = "inlineOff")]
    pub inline_off: usize,
    #[serde(rename = "inlineLen")]
    pub inline_len: usize,
    pub extents: Vec<UdfExtent>,
    #[serde(rename = "contLoc")]
    pub cont_loc: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct UdfAdChunk {
    pub extents: Vec<UdfExtent>,
    #[serde(rename = "contLoc")]
    pub cont_loc: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct Iso9660Entry {
    pub name: String,
    #[serde(rename = "isDir")]
    pub is_dir: bool,
    #[serde(rename = "isoOffset")]
    pub iso_offset: u64,
    pub size: u64,
}

fn u16le(b: &[u8], off: usize) -> Option<u16> {
    let end = off.checked_add(2)?;
    let s = b.get(off..end)?;
    Some(u16::from_le_bytes([s[0], s[1]]))
}

fn u32le(b: &[u8], off: usize) -> Option<u32> {
    let end = off.checked_add(4)?;
    let s = b.get(off..end)?;
    Some(u32::from_le_bytes([s[0], s[1], s[2], s[3]]))
}

fn u64le(b: &[u8], off: usize) -> Option<u64> {
    let end = off.checked_add(8)?;
    let s = b.get(off..end)?;
    Some(u64::from_le_bytes([
        s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7],
    ]))
}

fn decode_latin1(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len());
    for &b in bytes {
        out.push(b as char);
    }
    out
}

fn decode_osta_cs0(bytes: &[u8]) -> String {
    if bytes.len() <= 1 {
        return String::new();
    }
    match bytes[0] {
        8 => decode_latin1(&bytes[1..]),
        16 => {
            let payload = &bytes[1..];
            let units = payload
                .chunks_exact(2)
                .map(|pair| u16::from_be_bytes([pair[0], pair[1]]));
            let mut out = String::with_capacity(payload.len() / 2);
            for decoded in char::decode_utf16(units) {
                match decoded {
                    Ok(c) => out.push(c),
                    Err(_) => out.push(char::REPLACEMENT_CHARACTER),
                }
            }
            out
        }
        _ => decode_latin1(bytes),
    }
}

/// Parses a UDF File Identifier Descriptor (tag 257) directory buffer into child entries.
pub fn parse_udf_fid_dir(dir_bytes: &[u8]) -> Vec<UdfFidEntry> {
    let mut out = Vec::new();
    let mut off: usize = 0;
    let total = dir_bytes.len();
    while let Some(hdr_end) = off.checked_add(38) {
        if hdr_end > total || out.len() >= MAX_DIR_ENTRIES {
            break;
        }
        let Some(tag) = u16le(dir_bytes, off) else {
            break;
        };
        if tag != 257 {
            break;
        }
        let chars = dir_bytes[off + 18];
        let l_fi = dir_bytes[off + 19] as usize;
        let Some(child_icb) = u32le(dir_bytes, off + 24) else {
            break;
        };
        let Some(l_iu_u16) = u16le(dir_bytes, off + 36) else {
            break;
        };
        let l_iu = l_iu_u16 as usize;
        let Some(name_off) = hdr_end.checked_add(l_iu) else {
            break;
        };
        let Some(name_end) = name_off.checked_add(l_fi) else {
            break;
        };
        if name_end > total {
            break;
        }
        let is_parent = (chars & 0x08) != 0;
        let is_deleted = (chars & 0x04) != 0;
        let is_dir = (chars & 0x02) != 0;
        if !is_parent && !is_deleted && l_fi > 0 {
            let name = decode_osta_cs0(&dir_bytes[name_off..name_end]);
            if !name.is_empty() {
                out.push(UdfFidEntry {
                    name,
                    is_dir,
                    icb: child_icb,
                });
            }
        }
        let Some(raw_len) = 38usize.checked_add(l_iu).and_then(|v| v.checked_add(l_fi)) else {
            break;
        };
        let Some(padded) = raw_len.checked_add(3) else {
            break;
        };
        let rec_len = padded & !3usize;
        if rec_len == 0 {
            break;
        }
        let Some(next_off) = off.checked_add(rec_len) else {
            break;
        };
        off = next_off;
    }
    out
}

fn parse_ad_slice(
    buf: &[u8],
    ad_type: u8,
    part_start: u64,
    meta_part_idx: i32,
    is_dir: bool,
    use_physical: bool,
) -> (Vec<UdfExtent>, Option<u64>) {
    let step: usize = match ad_type {
        0 => 8,
        1 => 16,
        _ => return (Vec::new(), None),
    };
    let mut extents = Vec::new();
    let mut cont_loc = None;
    let mut p: usize = 0;
    while let Some(end) = p.checked_add(step) {
        if end > buf.len() || extents.len() >= MAX_EXTENTS {
            break;
        }
        let Some(raw_len) = u32le(buf, p) else {
            break;
        };
        let ext_type = (raw_len >> 30) & 0x03;
        let len = (raw_len & 0x3FFF_FFFF) as u64;
        let Some(loc_u32) = u32le(buf, p + 4) else {
            break;
        };
        let loc = loc_u32 as u64;
        let in_meta = if use_physical || meta_part_idx < 0 {
            false
        } else if ad_type == 1 {
            u16le(buf, p + 8)
                .map(|part_ref| (part_ref as i32) == meta_part_idx)
                .unwrap_or(false)
        } else {
            is_dir
        };
        if ext_type == 3 && len > 0 {
            cont_loc = Some(loc);
            break;
        }
        if ext_type == 0 && len > 0 {
            let base_sector = if in_meta { 0u64 } else { part_start };
            if let Some(iso_offset) = base_sector
                .checked_add(loc)
                .and_then(|s| s.checked_mul(ISO_SECTOR_SIZE))
            {
                extents.push(UdfExtent {
                    iso_offset,
                    length: len,
                    in_meta,
                });
            }
        }
        p = end;
    }
    (extents, cont_loc)
}

/// Parses a UDF File Entry (tag 261) or Extended File Entry (tag 266) sector.
pub fn parse_udf_file_entry_sector(
    sec: &[u8],
    part_start: u64,
    meta_part_idx: i32,
    is_dir: bool,
    use_physical: bool,
) -> Option<UdfFileEntryParsed> {
    let tag = u16le(sec, 0)?;
    let extended = match tag {
        261 => false,
        266 => true,
        _ => return None,
    };
    let ad_type = (u16le(sec, 34)? & 0x07) as u8;
    let info_len = u64le(sec, 56)?;
    let l_ea = u32le(sec, if extended { 208 } else { 168 })? as usize;
    let l_ad = u32le(sec, if extended { 212 } else { 172 })? as usize;
    let base_ad_off: usize = if extended { 216 } else { 176 };
    let ad_off = base_ad_off.checked_add(l_ea)?;
    if ad_off > sec.len() {
        return None;
    }
    let avail_ad = sec.len() - ad_off;
    let clamped_ad = l_ad.min(avail_ad);

    if ad_type == 3 {
        let inline_len = (info_len.min(clamped_ad as u64)) as usize;
        return Some(UdfFileEntryParsed {
            ad_type,
            info_len: inline_len as u64,
            inline_off: ad_off,
            inline_len,
            extents: Vec::new(),
            cont_loc: None,
        });
    }

    let ad_slice = sec.get(ad_off..ad_off.checked_add(clamped_ad)?)?;
    let (extents, cont_loc) = parse_ad_slice(
        ad_slice,
        ad_type,
        part_start,
        meta_part_idx,
        is_dir,
        use_physical,
    );
    Some(UdfFileEntryParsed {
        ad_type,
        info_len,
        inline_off: 0,
        inline_len: 0,
        extents,
        cont_loc,
    })
}

/// Parses a UDF Allocation Extent Descriptor (tag 258) continuation sector.
pub fn parse_udf_ad_continuation(
    sec: &[u8],
    ad_type: u8,
    part_start: u64,
    meta_part_idx: i32,
    is_dir: bool,
    use_physical: bool,
) -> Option<UdfAdChunk> {
    if u16le(sec, 0)? != 258 || sec.len() < 24 {
        return None;
    }
    let l_ad = u32le(sec, 20)? as usize;
    let avail = sec.len() - 24;
    let clamped = l_ad.min(avail);
    let ad_slice = sec.get(24..24 + clamped)?;
    let (extents, cont_loc) = parse_ad_slice(
        ad_slice,
        ad_type,
        part_start,
        meta_part_idx,
        is_dir,
        use_physical,
    );
    Some(UdfAdChunk { extents, cont_loc })
}

/// Parses an ISO-9660 directory buffer across 2,048-byte sector boundaries.
pub fn parse_iso9660_dir(dir_bytes: &[u8]) -> Vec<Iso9660Entry> {
    let mut out = Vec::new();
    let mut off: usize = 0;
    let total = dir_bytes.len();
    let sec_size = ISO_SECTOR_SIZE as usize;

    while off < total && out.len() < MAX_DIR_ENTRIES {
        let rec_len = dir_bytes[off] as usize;
        if rec_len == 0 {
            let next_sector = ((off / sec_size) + 1).saturating_mul(sec_size);
            if next_sector <= off {
                break;
            }
            off = next_sector;
            continue;
        }
        let Some(rec_end) = off.checked_add(rec_len) else {
            break;
        };
        if rec_end > total || rec_len < 34 {
            break;
        }
        let Some(ext_lba) = u32le(dir_bytes, off + 2) else {
            break;
        };
        let Some(ext_size) = u32le(dir_bytes, off + 10) else {
            break;
        };
        let flags = dir_bytes[off + 25];
        let id_len = dir_bytes[off + 32] as usize;
        if id_len > 0 {
            if let Some(id_end) = off.checked_add(33).and_then(|v| v.checked_add(id_len)) {
                if id_end <= rec_end {
                    let is_dot = id_len == 1 && (dir_bytes[off + 33] == 0 || dir_bytes[off + 33] == 1);
                    if !is_dot {
                        let mut name = decode_latin1(&dir_bytes[off + 33..id_end]);
                        if let Some(semi) = name.find(';') {
                            name.truncate(semi);
                        }
                        if name.ends_with('.') {
                            name.pop();
                        }
                        if let Some(iso_offset) = (ext_lba as u64).checked_mul(ISO_SECTOR_SIZE) {
                            out.push(Iso9660Entry {
                                name,
                                is_dir: (flags & 0x02) != 0,
                                iso_offset,
                                size: ext_size as u64,
                            });
                        }
                    }
                }
            }
        }
        off = rec_end;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn put_u16le(buf: &mut [u8], off: usize, v: u16) {
        buf[off..off + 2].copy_from_slice(&v.to_le_bytes());
    }

    fn put_u32le(buf: &mut [u8], off: usize, v: u32) {
        buf[off..off + 4].copy_from_slice(&v.to_le_bytes());
    }

    fn put_u64le(buf: &mut [u8], off: usize, v: u64) {
        buf[off..off + 8].copy_from_slice(&v.to_le_bytes());
    }

    #[test]
    fn parses_udf_fid_dir_cs0_8_and_16_and_skips_deleted_parent() {
        let mut dir = Vec::new();
        // Entry 1: parent (chars = 0x0A) -> skipped
        let mut r1 = vec![0u8; 40];
        put_u16le(&mut r1, 0, 257);
        r1[18] = 0x0A;
        r1[19] = 0;
        dir.extend_from_slice(&r1);

        // Entry 2: CS0-8 "BDMV" dir at ICB 42
        let fi2 = b"\x08BDMV";
        let rec2_len = (38 + fi2.len() + 3) & !3;
        let mut r2 = vec![0u8; rec2_len];
        put_u16le(&mut r2, 0, 257);
        r2[18] = 0x02;
        r2[19] = fi2.len() as u8;
        put_u32le(&mut r2, 24, 42);
        r2[38..38 + fi2.len()].copy_from_slice(fi2);
        dir.extend_from_slice(&r2);

        // Entry 3: CS0-16 UTF-16BE "电影" file at ICB 99
        let mut fi3 = vec![16u8];
        for ch in "电影".encode_utf16() {
            fi3.extend_from_slice(&ch.to_be_bytes());
        }
        let rec3_len = (38 + fi3.len() + 3) & !3;
        let mut r3 = vec![0u8; rec3_len];
        put_u16le(&mut r3, 0, 257);
        r3[18] = 0x00;
        r3[19] = fi3.len() as u8;
        put_u32le(&mut r3, 24, 99);
        r3[38..38 + fi3.len()].copy_from_slice(&fi3);
        dir.extend_from_slice(&r3);

        let entries = parse_udf_fid_dir(&dir);
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].name, "BDMV");
        assert!(entries[0].is_dir);
        assert_eq!(entries[0].icb, 42);
        assert_eq!(entries[1].name, "电影");
        assert!(!entries[1].is_dir);
        assert_eq!(entries[1].icb, 99);
    }

    #[test]
    fn parses_udf_efe_long_ad_and_continuation() {
        let mut sec = vec![0u8; 2048];
        put_u16le(&mut sec, 0, 266); // EFE
        put_u16le(&mut sec, 34, 1); // Long AD
        put_u64le(&mut sec, 56, 8192);
        put_u32le(&mut sec, 208, 0); // l_ea
        put_u32le(&mut sec, 212, 32); // l_ad (2 Long ADs)

        // AD 0: 4096 bytes at block 10 in partition 0 (physical partStart = 100)
        put_u32le(&mut sec, 216, 4096);
        put_u32le(&mut sec, 220, 10);
        put_u16le(&mut sec, 224, 0);

        // AD 1: continuation extent (type 3) at block 77
        put_u32le(&mut sec, 232, (3u32 << 30) | 2048);
        put_u32le(&mut sec, 236, 77);
        put_u16le(&mut sec, 240, 1);

        let parsed = parse_udf_file_entry_sector(&sec, 100, 1, false, false).unwrap();
        assert_eq!(parsed.ad_type, 1);
        assert_eq!(parsed.info_len, 8192);
        assert_eq!(parsed.extents.len(), 1);
        assert_eq!(parsed.extents[0].iso_offset, (100 + 10) * 2048);
        assert_eq!(parsed.extents[0].length, 4096);
        assert!(!parsed.extents[0].in_meta);
        assert_eq!(parsed.cont_loc, Some(77));

        // AED continuation sector (tag 258)
        let mut aed = vec![0u8; 2048];
        put_u16le(&mut aed, 0, 258);
        put_u32le(&mut aed, 20, 16);
        put_u32le(&mut aed, 24, 4096);
        put_u32le(&mut aed, 28, 5);
        put_u16le(&mut aed, 32, 1); // in meta partition
        let cont = parse_udf_ad_continuation(&aed, 1, 100, 1, false, false).unwrap();
        assert_eq!(cont.extents.len(), 1);
        assert_eq!(cont.extents[0].iso_offset, 5 * 2048);
        assert!(cont.extents[0].in_meta);
        assert_eq!(cont.cont_loc, None);
    }

    #[test]
    fn parses_iso9660_dir_across_sector_boundary() {
        let mut buf = vec![0u8; 4096];
        // Dot entry at 0 (len 34)
        buf[0] = 34;
        buf[32] = 1;
        buf[33] = 0;
        // File "00001.M2TS;1" at 34 (len 46)
        let name = b"00001.M2TS;1";
        buf[34] = (33 + name.len() + 1) as u8;
        put_u32le(&mut buf, 34 + 2, 500);
        put_u32le(&mut buf, 34 + 10, 123456);
        buf[34 + 25] = 0;
        buf[34 + 32] = name.len() as u8;
        buf[34 + 33..34 + 33 + name.len()].copy_from_slice(name);
        // Zero pad until sector 1 (offset 2048)
        // Dir "STREAM." at 2048
        let dname = b"STREAM.";
        buf[2048] = (33 + dname.len()) as u8;
        put_u32le(&mut buf, 2048 + 2, 800);
        put_u32le(&mut buf, 2048 + 10, 2048);
        buf[2048 + 25] = 0x02;
        buf[2048 + 32] = dname.len() as u8;
        buf[2048 + 33..2048 + 33 + dname.len()].copy_from_slice(dname);

        let entries = parse_iso9660_dir(&buf);
        assert_eq!(entries.len(), 2);
        assert_eq!(entries[0].name, "00001.M2TS");
        assert!(!entries[0].is_dir);
        assert_eq!(entries[0].iso_offset, 500 * 2048);
        assert_eq!(entries[0].size, 123456);
        assert_eq!(entries[1].name, "STREAM");
        assert!(entries[1].is_dir);
        assert_eq!(entries[1].iso_offset, 800 * 2048);
    }
}
