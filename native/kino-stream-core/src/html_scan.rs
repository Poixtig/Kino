// SPDX-License-Identifier: GPL-3.0-only
//! Single-pass, panic-free UTF-8 HTML tag stripper and entity decoder.
//!
//! Replaces multi-pass Java regex + chained `String.replace` chains when cleaning
//! Bing/Douban HTML snippets, collapsing runs of ASCII/CJK whitespace into single spaces.

/// Maximum input bytes accepted for HTML snippet stripping (2 MiB).
pub const MAX_HTML_BYTES: usize = 2 * 1024 * 1024;

#[inline]
fn push_space_collapsed(out: &mut Vec<u8>) {
    if !out.is_empty() && out[out.len() - 1] != b' ' {
        out.push(b' ');
    }
}

/// Strips HTML tags (`<...>`), decodes common named and numeric HTML entities,
/// normalizes U+00A0 / U+3000 / ASCII whitespace to single `' '`, and trims ends.
pub fn strip_html_snippet_utf8(input: &[u8]) -> Vec<u8> {
    if input.is_empty() || input.len() > MAX_HTML_BYTES {
        return Vec::new();
    }

    let mut out = Vec::with_capacity(input.len());
    let n = input.len();
    let mut i = 0usize;

    while i < n {
        let b = input[i];

        // Strip `<...>` tags and emit a single space separator
        if b == b'<' {
            let mut j = i + 1;
            while j < n && input[j] != b'>' {
                j += 1;
            }
            if j < n {
                push_space_collapsed(&mut out);
                i = j + 1;
                continue;
            }
        }

        // Collapse ASCII whitespace
        if b.is_ascii_whitespace() {
            push_space_collapsed(&mut out);
            i += 1;
            continue;
        }

        // Collapse UTF-8 NBSP (U+00A0: 0xC2 0xA0)
        if b == 0xC2 && i + 1 < n && input[i + 1] == 0xA0 {
            push_space_collapsed(&mut out);
            i += 2;
            continue;
        }

        // Collapse UTF-8 Ideographic Space (U+3000: 0xE3 0x80 0x80)
        if b == 0xE3 && i + 2 < n && input[i + 1] == 0x80 && input[i + 2] == 0x80 {
            push_space_collapsed(&mut out);
            i += 3;
            continue;
        }

        // Decode HTML entities
        if b == b'&' {
            if let Some(semi_rel) = input[i + 1..n.min(i + 12)].iter().position(|&c| c == b';') {
                let ent = &input[i + 1..i + 1 + semi_rel];
                if ent == b"nbsp" {
                    push_space_collapsed(&mut out);
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"quot" {
                    out.push(b'"');
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"amp" {
                    out.push(b'&');
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"#39" || ent == b"apos" {
                    out.push(b'\'');
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"lt" {
                    out.push(b'<');
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"gt" {
                    out.push(b'>');
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"middot" {
                    // UTF-8 '·' (U+00B7)
                    out.extend_from_slice("\u{00B7}".as_bytes());
                    i += semi_rel + 2;
                    continue;
                } else if ent.len() >= 2 && ent[0] == b'#' {
                    let parsed = if (ent[1] == b'x' || ent[1] == b'X') && ent.len() > 2 {
                        std::str::from_utf8(&ent[2..])
                            .ok()
                            .and_then(|hex| u32::from_str_radix(hex, 16).ok())
                    } else {
                        std::str::from_utf8(&ent[1..])
                            .ok()
                            .and_then(|dec| dec.parse::<u32>().ok())
                    };
                    if let Some(cp) = parsed {
                        if cp == 0x20 || cp == 0xA0 || cp == 0x3000 || cp == 0x09 || cp == 0x0A || cp == 0x0D {
                            push_space_collapsed(&mut out);
                            i += semi_rel + 2;
                            continue;
                        }
                        if cp != 0 {
                            if let Some(ch) = char::from_u32(cp) {
                                let mut buf = [0u8; 4];
                                out.extend_from_slice(ch.encode_utf8(&mut buf).as_bytes());
                                i += semi_rel + 2;
                                continue;
                            }
                        }
                    }
                }
            }
        }

        out.push(b);
        i += 1;
    }

    if !out.is_empty() && out[out.len() - 1] == b' ' {
        out.pop();
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strips_tags_decodes_entities_and_collapses_spaces() {
        let html = "  <b>豆瓣&nbsp;8.9</b>\u{3000}&middot;&quot;经典&quot; &amp; &#39;高分&#39;  ".as_bytes();
        let out = strip_html_snippet_utf8(html);
        assert_eq!(
            std::str::from_utf8(&out).unwrap_or(""),
            "豆瓣 8.9 ·\"经典\" & '高分'"
        );
    }
}
