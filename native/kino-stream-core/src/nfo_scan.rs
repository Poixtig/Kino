// SPDX-License-Identifier: GPL-3.0-only
//! Single-pass, panic-free UTF-8 Kodi/Emby/Jellyfin `.nfo` XML metadata scanner.
//!
//! Extracts `<title>`, `<year>`, `<plot>`, and `<rating>` (handling case-insensitive tags,
//! optional tag attributes, CDATA wrappers, and common XML entities) in a single byte scan
//! with zero DOM allocations. Returns fields packed as `title\0year\0plot\0rating` UTF-8 bytes.

/// Maximum input bytes accepted for `.nfo` scanning (512 KiB).
pub const MAX_NFO_BYTES: usize = 512 * 1024;

#[inline]
fn ascii_lower(b: u8) -> u8 {
    if b.is_ascii_uppercase() {
        b + 32
    } else {
        b
    }
}

#[inline]
fn eq_ignore_ascii_case(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    for i in 0..a.len() {
        if ascii_lower(a[i]) != ascii_lower(b[i]) {
            return false;
        }
    }
    true
}

#[inline]
fn is_tag_name_byte(b: u8) -> bool {
    b.is_ascii_alphanumeric() || b == b'_' || b == b'-' || b == b':'
}

fn trim_ascii_ws(s: &[u8]) -> &[u8] {
    let mut start = 0usize;
    let mut end = s.len();
    while start < end && s[start].is_ascii_whitespace() {
        start += 1;
    }
    while end > start && s[end - 1].is_ascii_whitespace() {
        end -= 1;
    }
    &s[start..end]
}

fn unwrap_cdata_and_unescape(raw: &[u8]) -> Vec<u8> {
    let trimmed = trim_ascii_ws(raw);
    let inner = if trimmed.len() >= 12
        && &trimmed[..9] == b"<![CDATA["
        && &trimmed[trimmed.len() - 3..] == b"]]>"
    {
        trim_ascii_ws(&trimmed[9..trimmed.len() - 3])
    } else {
        trimmed
    };

    let mut out = Vec::with_capacity(inner.len());
    let mut i = 0usize;
    let n = inner.len();
    while i < n {
        let b = inner[i];
        if b == 0 {
            i += 1;
            continue;
        }
        if b == b'&' {
            if let Some(semi_rel) = inner[i + 1..n.min(i + 12)].iter().position(|&c| c == b';') {
                let ent = &inner[i + 1..i + 1 + semi_rel];
                if ent == b"amp" {
                    out.push(b'&');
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
                } else if ent == b"quot" {
                    out.push(b'"');
                    i += semi_rel + 2;
                    continue;
                } else if ent == b"apos" || ent == b"#39" {
                    out.push(b'\'');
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
    out
}

fn find_closing_tag(data: &[u8], from: usize, tag_name: &[u8]) -> Option<(usize, usize)> {
    let n = data.len();
    let mut i = from;
    while i + 2 < n {
        if data[i] == b'<' && data[i + 1] == b'/' {
            let name_start = i + 2;
            let mut j = name_start;
            while j < n && is_tag_name_byte(data[j]) {
                j += 1;
            }
            if eq_ignore_ascii_case(&data[name_start..j], tag_name) {
                while j < n && data[j].is_ascii_whitespace() {
                    j += 1;
                }
                if j < n && data[j] == b'>' {
                    return Some((i, j + 1));
                }
            }
            i = j;
        } else {
            i += 1;
        }
    }
    None
}

fn extract_four_digit_year(raw: &[u8]) -> Option<[u8; 4]> {
    let trimmed = trim_ascii_ws(raw);
    if trimmed.len() < 4 {
        return None;
    }
    for i in 0..=trimmed.len() - 4 {
        let s = &trimmed[i..i + 4];
        if s[0].is_ascii_digit()
            && s[1].is_ascii_digit()
            && s[2].is_ascii_digit()
            && s[3].is_ascii_digit()
            && (s[0] == b'1' || s[0] == b'2')
        {
            return Some([s[0], s[1], s[2], s[3]]);
        }
    }
    None
}

fn extract_valid_rating(raw: &[u8]) -> Option<Vec<u8>> {
    let trimmed = trim_ascii_ws(raw);
    let s = std::str::from_utf8(trimmed).ok()?;
    let v = s.parse::<f64>().ok()?;
    if v > 0.0 && v <= 10.0 {
        Some(trimmed.to_vec())
    } else {
        None
    }
}

/// Parses `.nfo` XML UTF-8 bytes and returns `title\0year\0plot\0rating` UTF-8 bytes.
pub fn parse_nfo_metadata_utf8(input: &[u8]) -> Vec<u8> {
    if input.is_empty() || input.len() > MAX_NFO_BYTES {
        return Vec::new();
    }

    let mut title: Option<Vec<u8>> = None;
    let mut year: Option<[u8; 4]> = None;
    let mut plot: Option<Vec<u8>> = None;
    let mut rating: Option<Vec<u8>> = None;

    let n = input.len();
    let mut i = 0usize;
    // Bitmask of target tags already known to have no closing tag left in input.
    let mut no_close_mask: u8 = 0;

    while i < n {
        if input[i] != b'<' {
            i += 1;
            continue;
        }
        // Skip comments <!-- ... -->
        if i + 4 <= n && &input[i..i + 4] == b"<!--" {
            i += 4;
            while i + 3 <= n && &input[i..i + 3] != b"-->" {
                i += 1;
            }
            i = (i + 3).min(n);
            continue;
        }
        // Skip closing tags, PI <?...?>, declarations <!...>
        if i + 1 >= n || input[i + 1] == b'/' || input[i + 1] == b'?' || input[i + 1] == b'!' {
            i += 1;
            continue;
        }

        let name_start = i + 1;
        let mut j = name_start;
        while j < n && is_tag_name_byte(input[j]) {
            j += 1;
        }
        let tag_name = &input[name_start..j];

        // Find end of opening tag '>'
        let mut tag_end = j;
        let mut in_quote: u8 = 0;
        while tag_end < n {
            let c = input[tag_end];
            if in_quote != 0 {
                if c == in_quote {
                    in_quote = 0;
                }
            } else if c == b'"' || c == b'\'' {
                in_quote = c;
            } else if c == b'>' {
                break;
            }
            tag_end += 1;
        }
        if tag_end >= n {
            break;
        }
        let self_closing = tag_end > name_start && input[tag_end - 1] == b'/';
        if self_closing {
            i = tag_end + 1;
            continue;
        }

        let want_title =
            title.is_none() && (no_close_mask & 1) == 0 && eq_ignore_ascii_case(tag_name, b"title");
        let want_year =
            year.is_none() && (no_close_mask & 2) == 0 && eq_ignore_ascii_case(tag_name, b"year");
        let want_plot =
            plot.is_none() && (no_close_mask & 4) == 0 && eq_ignore_ascii_case(tag_name, b"plot");
        let want_rating =
            rating.is_none() && (no_close_mask & 8) == 0 && eq_ignore_ascii_case(tag_name, b"rating");

        if want_title || want_year || want_plot || want_rating {
            let content_start = tag_end + 1;
            if let Some((close_start, after_close)) = find_closing_tag(input, content_start, tag_name)
            {
                let content = &input[content_start..close_start];
                if want_title {
                    let clean = unwrap_cdata_and_unescape(content);
                    if !clean.is_empty() {
                        title = Some(clean);
                    }
                } else if want_year {
                    if let Some(y) = extract_four_digit_year(content) {
                        year = Some(y);
                    }
                } else if want_plot {
                    let clean = unwrap_cdata_and_unescape(content);
                    if !clean.is_empty() {
                        plot = Some(clean);
                    }
                } else if want_rating {
                    if let Some(r) = extract_valid_rating(content) {
                        rating = Some(r);
                    }
                }
                i = after_close;
                if title.is_some() && year.is_some() && plot.is_some() && rating.is_some() {
                    break;
                }
                continue;
            } else {
                if want_title {
                    no_close_mask |= 1;
                } else if want_year {
                    no_close_mask |= 2;
                } else if want_plot {
                    no_close_mask |= 4;
                } else if want_rating {
                    no_close_mask |= 8;
                }
            }
        }
        i = tag_end + 1;
    }

    let cap = title.as_ref().map_or(0, Vec::len)
        + year.map_or(0, |_| 4)
        + plot.as_ref().map_or(0, Vec::len)
        + rating.as_ref().map_or(0, Vec::len)
        + 3;
    let mut out = Vec::with_capacity(cap);
    if let Some(t) = title {
        out.extend_from_slice(&t);
    }
    out.push(0);
    if let Some(y) = year {
        out.extend_from_slice(&y);
    }
    out.push(0);
    if let Some(p) = plot {
        out.extend_from_slice(&p);
    }
    out.push(0);
    if let Some(r) = rating {
        out.extend_from_slice(&r);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_kodi_nfo_with_cdata_and_entities() {
        let xml = br#"<?xml version="1.0" encoding="UTF-8"?>
<movie>
  <title>Blade Runner &amp; 2049</title>
  <year>2017</year>
  <plot><![CDATA[Officer K uncovers a secret <buried> long ago.]]></plot>
  <rating name="imdb">8.0</rating>
</movie>"#;
        let out = parse_nfo_metadata_utf8(xml);
        let parts: Vec<&[u8]> = out.split(|&b| b == 0).collect();
        assert_eq!(parts.len(), 4);
        assert_eq!(parts[0], b"Blade Runner & 2049");
        assert_eq!(parts[1], b"2017");
        assert_eq!(parts[2], b"Officer K uncovers a secret <buried> long ago.");
        assert_eq!(parts[3], b"8.0");
    }

    #[test]
    fn ignores_out_of_range_rating_and_comments() {
        let xml = br#"<movie><!-- <title>Fake</title> --><title>Real</title><rating>99.5</rating></movie>"#;
        let out = parse_nfo_metadata_utf8(xml);
        let parts: Vec<&[u8]> = out.split(|&b| b == 0).collect();
        assert_eq!(parts[0], b"Real");
        assert_eq!(parts[1], b"");
        assert_eq!(parts[2], b"");
        assert_eq!(parts[3], b"");
    }
}
