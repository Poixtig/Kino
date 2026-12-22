// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
//
// Native TVBox config payload helpers:
// 1. O(1) table-driven Base64 / Base64URL range decoder with strict max-output OOM cap.
// 2. Single-pass UTF-8 JSONC comment (`//`, `/* */`), control-char escaper, and trailing-comma
//    stripper with zero-copy fast path for clean JSON.
// Pure safe Rust: zero `unsafe`, zero `unwrap`/`expect`/`panic!` in production code.

pub const B64_STATUS_OK: u8 = 0;
pub const B64_STATUS_INVALID_CHAR: u8 = 1;
pub const B64_STATUS_SIZE_LIMIT: u8 = 2;

pub const JSONC_STATUS_UNCHANGED: u8 = 0;
pub const JSONC_STATUS_STRIPPED: u8 = 1;
pub const JSONC_STATUS_UNCLOSED_COMMENT: u8 = 2;

const B64_INVALID: u8 = 0xFF;
const B64_SPACE: u8 = 0xFE;
const B64_PAD: u8 = 0xFD;

const fn build_b64_table() -> [u8; 256] {
    let mut t = [B64_INVALID; 256];
    let mut i = 0u8;
    while i < 26 {
        t[(b'A' + i) as usize] = i;
        t[(b'a' + i) as usize] = 26 + i;
        i += 1;
    }
    let mut d = 0u8;
    while d < 10 {
        t[(b'0' + d) as usize] = 52 + d;
        d += 1;
    }
    t[b'+' as usize] = 62;
    t[b'-' as usize] = 62; // URL-safe
    t[b'/' as usize] = 63;
    t[b'_' as usize] = 63; // URL-safe
    t[b'=' as usize] = B64_PAD;
    // ASCII whitespace matching Java Character.isWhitespace for ASCII range
    t[b' ' as usize] = B64_SPACE;
    t[b'\t' as usize] = B64_SPACE;
    t[b'\n' as usize] = B64_SPACE;
    t[b'\r' as usize] = B64_SPACE;
    t[0x0B] = B64_SPACE;
    t[0x0C] = B64_SPACE;
    t[0x1C] = B64_SPACE;
    t[0x1D] = B64_SPACE;
    t[0x1E] = B64_SPACE;
    t[0x1F] = B64_SPACE;
    t
}

static B64_TABLE: [u8; 256] = build_b64_table();

/// Decodes Base64/Base64URL bytes in `raw[start..end]` with an O(1) lookup table and `max_out`
/// byte cap. Returns `[B64_STATUS_OK, ...bytes]`, `[B64_STATUS_INVALID_CHAR]`, or
/// `[B64_STATUS_SIZE_LIMIT]`.
pub fn decode_base64_range(raw: &[u8], start: usize, end: usize, max_out: usize) -> Vec<u8> {
    let end = end.min(raw.len());
    if start >= end {
        return vec![B64_STATUS_OK];
    }
    let slice = &raw[start..end];
    let est = ((slice.len() / 4) * 3 + 4).min(max_out.saturating_add(1));
    let mut out = Vec::with_capacity(est);
    out.push(B64_STATUS_OK);

    let mut bits: u32 = 0;
    let mut count: u32 = 0;
    for &b in slice {
        let v = B64_TABLE[b as usize];
        if v == B64_PAD {
            break;
        }
        if v == B64_SPACE {
            continue;
        }
        if v == B64_INVALID {
            return vec![B64_STATUS_INVALID_CHAR];
        }
        bits = (bits << 6) | (v as u32);
        count += 6;
        if count >= 8 {
            count -= 8;
            if out.len() - 1 >= max_out {
                return vec![B64_STATUS_SIZE_LIMIT];
            }
            out.push(((bits >> count) & 0xFF) as u8);
        }
    }
    out
}

fn is_json_ws(b: u8) -> bool {
    matches!(b, b' ' | b'\t' | b'\n' | b'\r')
}

fn needs_jsonc_strip(bytes: &[u8]) -> bool {
    let mut quoted = false;
    let mut escaped = false;
    let len = bytes.len();
    let mut i = 0usize;
    while i < len {
        let b = bytes[i];
        if quoted {
            if escaped {
                escaped = false;
            } else if b == b'\\' {
                escaped = true;
            } else if b == b'"' {
                quoted = false;
            } else if b < 0x20 {
                return true;
            }
            i += 1;
            continue;
        }
        if b == b'"' {
            quoted = true;
            i += 1;
            continue;
        }
        if b == b'/' && i + 1 < len {
            let next = bytes[i + 1];
            if next == b'/' || next == b'*' {
                return true;
            }
        }
        if b == b',' {
            let mut j = i + 1;
            while j < len && is_json_ws(bytes[j]) {
                j += 1;
            }
            if j < len && (bytes[j] == b'}' || bytes[j] == b']') {
                return true;
            }
        }
        i += 1;
    }
    false
}

/// Strips UTF-8 BOM, `//` and `/* */` comments, escapes unescaped control characters `< 0x20`
/// inside string literals, and removes trailing commas before `}` or `]`.
/// Returns `[JSONC_STATUS_UNCHANGED]` when input is already clean JSON (no BOM and no edits),
/// `[JSONC_STATUS_STRIPPED, ...utf8]` when transformed, or `[JSONC_STATUS_UNCLOSED_COMMENT]`
/// when a `/*` block comment has no matching `*/`.
pub fn strip_jsonc_utf8(raw: &[u8]) -> Vec<u8> {
    let (has_bom, src) = if raw.len() >= 3 && raw[0] == 0xEF && raw[1] == 0xBB && raw[2] == 0xBF {
        (true, &raw[3..])
    } else {
        (false, raw)
    };
    if !needs_jsonc_strip(src) {
        if !has_bom {
            return vec![JSONC_STATUS_UNCHANGED];
        }
        let mut out = Vec::with_capacity(src.len() + 1);
        out.push(JSONC_STATUS_STRIPPED);
        out.extend_from_slice(src);
        return out;
    }

    const MAX_JSONC_OUT_BYTES: usize = 32 * 1024 * 1024;
    let len = src.len();
    let mut clean = Vec::with_capacity(len.saturating_add(1).min(MAX_JSONC_OUT_BYTES));
    clean.push(JSONC_STATUS_STRIPPED);
    let mut quoted = false;
    let mut escaped = false;
    let mut i = 0usize;
    while i < len {
        if clean.len().saturating_add(6) > MAX_JSONC_OUT_BYTES {
            return vec![JSONC_STATUS_UNCLOSED_COMMENT];
        }
        let b = src[i];
        if quoted {
            if escaped {
                escaped = false;
                clean.push(b);
            } else if b == b'\\' {
                escaped = true;
                clean.push(b);
            } else if b == b'"' {
                quoted = false;
                clean.push(b);
            } else if b == b'\n' {
                clean.extend_from_slice(b"\\n");
            } else if b == b'\r' {
                clean.extend_from_slice(b"\\r");
            } else if b == b'\t' {
                clean.extend_from_slice(b"\\t");
            } else if b < 0x20 {
                const HEX: &[u8; 16] = b"0123456789abcdef";
                clean.extend_from_slice(b"\\u00");
                clean.push(HEX[((b >> 4) & 0x0F) as usize]);
                clean.push(HEX[(b & 0x0F) as usize]);
            } else {
                clean.push(b);
            }
            i += 1;
            continue;
        }
        if b == b'"' {
            quoted = true;
            clean.push(b);
            i += 1;
            continue;
        }
        if b == b'/' && i + 1 < len && src[i + 1] == b'/' {
            while i < len && src[i] != b'\n' {
                i += 1;
            }
            clean.push(b'\n');
            i += 1;
            continue;
        }
        if b == b'/' && i + 1 < len && src[i + 1] == b'*' {
            i += 2;
            while i + 1 < len && !(src[i] == b'*' && src[i + 1] == b'/') {
                i += 1;
            }
            if i + 1 >= len {
                return vec![JSONC_STATUS_UNCLOSED_COMMENT];
            }
            i += 2;
            clean.push(b' ');
            continue;
        }
        clean.push(b);
        i += 1;
    }

    // Second truly in-place pass (skipping status byte at index 0): remove trailing commas before '}' or ']'.
    let c_len = clean.len();
    let mut write = 1usize;
    quoted = false;
    escaped = false;
    let mut k = 1usize;
    while k < c_len {
        let b = clean[k];
        if quoted {
            if escaped {
                escaped = false;
            } else if b == b'\\' {
                escaped = true;
            } else if b == b'"' {
                quoted = false;
            }
            clean[write] = b;
            write += 1;
            k += 1;
            continue;
        }
        if b == b'"' {
            quoted = true;
            clean[write] = b;
            write += 1;
            k += 1;
            continue;
        }
        if b == b',' {
            let mut j = k + 1;
            while j < c_len && is_json_ws(clean[j]) {
                j += 1;
            }
            if j < c_len && (clean[j] == b'}' || clean[j] == b']') {
                k += 1;
                continue;
            }
        }
        clean[write] = b;
        write += 1;
        k += 1;
    }
    clean.truncate(write);
    clean
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_decodes_standard_urlsafe_and_whitespace() {
        let input = b"  eyJhIjoi\nMTIzIn0= ";
        let res = decode_base64_range(input, 0, input.len(), 1024);
        assert_eq!(res[0], B64_STATUS_OK);
        assert_eq!(&res[1..], b"{\"a\":\"123\"}");

        let bad = b"abc$def";
        assert_eq!(decode_base64_range(bad, 0, bad.len(), 1024), vec![B64_STATUS_INVALID_CHAR]);

        let capped = decode_base64_range(input, 0, input.len(), 4);
        assert_eq!(capped, vec![B64_STATUS_SIZE_LIMIT]);
    }

    #[test]
    fn jsonc_strip_preserves_urls_removes_comments_and_trailing_commas() {
        let raw = r#"{"a":"https://x/*y*/",/*z*/"b":[1,2,],//end
}"#
        .as_bytes();
        let res = strip_jsonc_utf8(raw);
        assert_eq!(res[0], JSONC_STATUS_STRIPPED);
        let text = std::str::from_utf8(&res[1..]).expect("utf8");
        assert!(text.contains("\"https://x/*y*/\""));
        assert!(text.contains("[1,2]"));
        assert!(!text.contains("/*z*/"));
        assert!(!text.contains("//end"));

        let clean = b"{\"ok\":true,\"items\":[1,2,3]}";
        assert_eq!(strip_jsonc_utf8(clean), vec![JSONC_STATUS_UNCHANGED]);

        let unclosed = b"{\"a\":1 /* oops";
        assert_eq!(strip_jsonc_utf8(unclosed), vec![JSONC_STATUS_UNCLOSED_COMMENT]);
    }
}
