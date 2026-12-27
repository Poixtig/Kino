// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//
// Real-time UHD Blu-ray Dolby Vision Profile 7 -> Profile 8.1 RPU converter
// backed by the industry-standard `dolby_vision` crate (quietvoid/dovi_tool, MIT).
//
// Uses `ConversionMode::To81` (dovi_tool mode 2):
//   - Profile 7 FEL: removes NLQ residual struct, resets FEL luma/chroma polynomial/MMR
//     mapping to identity, sets P8.1 standard DM color matrix, sets P8.1 header flags.
//   - Profile 7 MEL: removes NLQ residual struct, preserves mapping, sets P8.1 header flags.
//   - Profile 8.1: clean pass-through with valid EPB and MPEG-2 CRC32.

use dolby_vision::rpu::ConversionMode;
use dolby_vision::rpu::dovi_rpu::DoviRpu;

/// Strips an optional 3-byte (`00 00 01`) or 4-byte (`00 00 00 01`) Annex-B start code.
fn strip_annex_b_start_code(input: &[u8]) -> &[u8] {
    if input.len() >= 4 && input[0] == 0x00 && input[1] == 0x00 && input[2] == 0x00 && input[3] == 0x01 {
        &input[4..]
    } else if input.len() >= 3 && input[0] == 0x00 && input[1] == 0x00 && input[2] == 0x01 {
        &input[3..]
    } else {
        input
    }
}

/// Converts a raw HEVC UNSPEC62 Dolby Vision RPU NALU (`0x7C 0x01 0x19 ...`, with or without
/// Annex-B start code) from Profile 7 (FEL/MEL) to Profile 8.1 using `dolby_vision` mode 2.
///
/// Returns the converted HEVC UNSPEC62 NALU bytes (`0x7C 0x01 0x19 ...`, without Annex-B
/// start code) on success, or `None` if parsing/conversion fails.
pub fn convert_rpu_p7_to_p81(raw_nalu: &[u8]) -> Option<Vec<u8>> {
    let nalu = strip_annex_b_start_code(raw_nalu);
    if nalu.len() < 16 || nalu[0] != 0x7C || nalu[1] != 0x01 {
        return None;
    }
    let mut rpu = DoviRpu::parse_unspec62_nalu(nalu).ok()?;
    rpu.convert_with_mode(ConversionMode::To81).ok()?;
    rpu.write_hevc_unspec62_nalu().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_short_or_invalid_nalu_safely() {
        assert!(convert_rpu_p7_to_p81(&[]).is_none());
        assert!(convert_rpu_p7_to_p81(&[0x7C, 0x01, 0x19, 0x00]).is_none());
        assert!(convert_rpu_p7_to_p81(&[0x00, 0x00, 0x00, 0x01, 0x40, 0x01, 0x0C]).is_none());
    }
}
