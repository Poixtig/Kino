// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only

//! Zero-GC, pure-safe Rust ARGB pixel processing for Android TV UI & Glasswork surfaces.
//!
//! Offloads CPU-intensive image loops from ART (especially 32-bit ARMv7 TV devices with 192 MiB
//! heap limits):
//! - `box_blur_argb`: multi-pass separable 1D box blur for [KinoImmersiveBlurHelper].
//! - `render_glasswork`: full Glasswork frosted-lens CPU shader (2-pass Gaussian blur,
//!   15-sample luminance/chroma/texture adaptation, SDF rim refraction, WCAG 4.5 contrast guard).
//! - `extract_ambient_color`: 24-hue-bucket dominant cinema tint extraction.
//!
//! Safety invariants:
//! - Zero `unsafe`, zero `.unwrap()`, zero `.expect()`, zero `panic!()`.

const MAX_PIXELS: usize = 262_144; // 512x512 hard OOM guard
const MAX_GLASSWORK_PIXELS: usize = 65_536; // matches GlassworkMaterial budget
const DARK_TINT: i32 = 0xff1e_1e22_u32 as i32;
const DARK_INK: i32 = 0xffd1_d1da_u32 as i32;
const LIGHT_TINT: i32 = 0xffff_ffff_u32 as i32;
const LIGHT_INK: i32 = 0xff1d_1d1f_u32 as i32;

#[inline]
fn clamp_f64(v: f64, lo: f64, hi: f64) -> f64 {
    if !v.is_finite() {
        if v.is_nan() || v.is_sign_negative() {
            lo
        } else {
            hi
        }
    } else if v < lo {
        lo
    } else if v > hi {
        hi
    } else {
        v
    }
}

#[inline]
fn channel_u8(v: f64) -> u32 {
    let clamped = clamp_f64(v, 0.0, 255.0);
    (clamped + 0.5).floor() as u32
}

#[inline]
fn pack_rgb(r: f64, g: f64, b: f64) -> i32 {
    (0xff00_0000_u32 | (channel_u8(r) << 16) | (channel_u8(g) << 8) | channel_u8(b)) as i32
}

#[inline]
fn smooth_step(x_in: f64) -> f64 {
    let x = clamp_f64(x_in, 0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

#[inline]
fn srgb_to_linear(v: u32) -> f64 {
    let c = (v & 255) as f64 / 255.0;
    if c <= 0.03928 {
        c / 12.92
    } else {
        ((c + 0.055) / 1.055).powf(2.4)
    }
}

#[inline]
fn luminance(color: i32) -> f64 {
    let u = color as u32;
    0.2126 * srgb_to_linear(u >> 16)
        + 0.7152 * srgb_to_linear(u >> 8)
        + 0.0722 * srgb_to_linear(u)
}

#[inline]
fn contrast(a: i32, b: i32) -> f64 {
    let x = luminance(a);
    let y = luminance(b);
    let hi = if x > y { x } else { y };
    let lo = if x < y { x } else { y };
    (hi + 0.05) / (lo + 0.05)
}

#[inline]
fn mix_argb(a: i32, b: i32, alpha: f64) -> i32 {
    let ua = a as u32;
    let ub = b as u32;
    let inv = 1.0 - alpha;
    pack_rgb(
        ((ua >> 16) & 255) as f64 * inv + ((ub >> 16) & 255) as f64 * alpha,
        ((ua >> 8) & 255) as f64 * inv + ((ub >> 8) & 255) as f64 * alpha,
        (ua & 255) as f64 * inv + (ub & 255) as f64 * alpha,
    )
}

/// Multi-pass separable 1D box blur matching `KinoImmersiveBlurHelper.createSoftenedBitmap`.
pub fn box_blur_argb(
    input: &[i32],
    width: usize,
    height: usize,
    passes: usize,
    radius: usize,
) -> Option<Vec<i32>> {
    let total = width.checked_mul(height)?;
    if width == 0 || height == 0 || total > MAX_PIXELS || input.len() != total {
        return None;
    }
    let mut src = input.to_vec();
    if passes == 0 || radius == 0 {
        return Some(src);
    }
    let safe_passes = passes.min(12);
    let safe_radius = radius.min(64);
    let window = (safe_radius * 2 + 1) as i32;
    let mut tmp = vec![0i32; total];
    let r_i = safe_radius as isize;
    let w_i = width as isize;
    let h_i = height as isize;

    for _ in 0..safe_passes {
        // Horizontal 1D pass
        for y in 0..height {
            let row = y * width;
            let mut r_sum: i32 = 0;
            let mut g_sum: i32 = 0;
            let mut b_sum: i32 = 0;
            let mut dx = -r_i;
            while dx <= r_i {
                let cx = dx.clamp(0, w_i - 1) as usize;
                let c = src[row + cx] as u32;
                r_sum += ((c >> 16) & 0xff) as i32;
                g_sum += ((c >> 8) & 0xff) as i32;
                b_sum += (c & 0xff) as i32;
                dx += 1;
            }
            for x in 0..width {
                let px = 0xff00_0000_u32
                    | (((r_sum / window) as u32 & 0xff) << 16)
                    | (((g_sum / window) as u32 & 0xff) << 8)
                    | ((b_sum / window) as u32 & 0xff);
                tmp[row + x] = px as i32;
                let add_x = (x + safe_radius + 1).min(width - 1);
                let sub_x = x.saturating_sub(safe_radius);
                let add_c = src[row + add_x] as u32;
                let sub_c = src[row + sub_x] as u32;
                r_sum += ((add_c >> 16) & 0xff) as i32 - ((sub_c >> 16) & 0xff) as i32;
                g_sum += ((add_c >> 8) & 0xff) as i32 - ((sub_c >> 8) & 0xff) as i32;
                b_sum += (add_c & 0xff) as i32 - (sub_c & 0xff) as i32;
            }
        }
        // Vertical 1D pass
        for x in 0..width {
            let mut r_sum: i32 = 0;
            let mut g_sum: i32 = 0;
            let mut b_sum: i32 = 0;
            let mut dy = -r_i;
            while dy <= r_i {
                let cy = dy.clamp(0, h_i - 1) as usize;
                let c = tmp[cy * width + x] as u32;
                r_sum += ((c >> 16) & 0xff) as i32;
                g_sum += ((c >> 8) & 0xff) as i32;
                b_sum += (c & 0xff) as i32;
                dy += 1;
            }
            for y in 0..height {
                let px = 0xff00_0000_u32
                    | (((r_sum / window) as u32 & 0xff) << 16)
                    | (((g_sum / window) as u32 & 0xff) << 8)
                    | ((b_sum / window) as u32 & 0xff);
                src[y * width + x] = px as i32;
                let add_y = (y + safe_radius + 1).min(height - 1);
                let sub_y = y.saturating_sub(safe_radius);
                let add_c = tmp[add_y * width + x] as u32;
                let sub_c = tmp[sub_y * width + x] as u32;
                r_sum += ((add_c >> 16) & 0xff) as i32 - ((sub_c >> 16) & 0xff) as i32;
                g_sum += ((add_c >> 8) & 0xff) as i32 - ((sub_c >> 8) & 0xff) as i32;
                b_sum += (add_c & 0xff) as i32 - (sub_c & 0xff) as i32;
            }
        }
    }
    Some(src)
}

#[inline]
fn sample_bilinear(pixels: &[i32], w: usize, h: usize, x_in: f64, y_in: f64, shift: u32) -> f64 {
    let x = clamp_f64(x_in, 0.0, (w - 1) as f64);
    let y = clamp_f64(y_in, 0.0, (h - 1) as f64);
    let x0 = x as usize;
    let y0 = y as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = x - x0 as f64;
    let fy = y - y0 as f64;
    let p00 = ((pixels[y0 * w + x0] as u32) >> shift) & 255;
    let p01 = ((pixels[y0 * w + x1] as u32) >> shift) & 255;
    let p10 = ((pixels[y1 * w + x0] as u32) >> shift) & 255;
    let p11 = ((pixels[y1 * w + x1] as u32) >> shift) & 255;
    let a = p00 as f64 * (1.0 - fx) + p01 as f64 * fx;
    let b = p10 as f64 * (1.0 - fx) + p11 as f64 * fx;
    a * (1.0 - fy) + b * fy
}

fn gaussian_blur_2pass(input: &[i32], w: usize, h: usize, sigma: f64) -> Vec<i32> {
    let radius = ((sigma * 3.0).ceil() as isize).clamp(1, 8) as usize;
    let klen = radius * 2 + 1;
    let mut weights = vec![0.0_f64; klen];
    let denom = 2.0 * sigma * sigma;
    let mut total = 0.0_f64;
    for i in 0..klen {
        let d = i as isize - radius as isize;
        let wv = (-(d * d) as f64 / denom).exp();
        weights[i] = wv;
        total += wv;
    }
    if total > 0.0 {
        for wv in &mut weights {
            *wv /= total;
        }
    }
    let mut temp = vec![0i32; input.len()];
    let mut out = vec![0i32; input.len()];
    let r_i = radius as isize;
    let w_i = w as isize;
    let h_i = h as isize;

    // Horizontal pass
    for y in 0..h {
        let row = y * w;
        for x in 0..w {
            let mut r = 0.0_f64;
            let mut g = 0.0_f64;
            let mut b = 0.0_f64;
            let mut n = -r_i;
            while n <= r_i {
                let xx = (x as isize + n).clamp(0, w_i - 1) as usize;
                let c = input[row + xx] as u32;
                let wt = weights[(n + r_i) as usize];
                r += ((c >> 16) & 255) as f64 * wt;
                g += ((c >> 8) & 255) as f64 * wt;
                b += (c & 255) as f64 * wt;
                n += 1;
            }
            temp[row + x] = pack_rgb(r, g, b);
        }
    }
    // Vertical pass
    for y in 0..h {
        let row = y * w;
        for x in 0..w {
            let mut r = 0.0_f64;
            let mut g = 0.0_f64;
            let mut b = 0.0_f64;
            let mut n = -r_i;
            while n <= r_i {
                let yy = (y as isize + n).clamp(0, h_i - 1) as usize;
                let c = temp[yy * w + x] as u32;
                let wt = weights[(n + r_i) as usize];
                r += ((c >> 16) & 255) as f64 * wt;
                g += ((c >> 8) & 255) as f64 * wt;
                b += (c & 255) as f64 * wt;
                n += 1;
            }
            out[row + x] = pack_rgb(r, g, b);
        }
    }
    out
}

/// Full CPU counterpart of `GlassworkMaterial.render(...)`.
pub fn render_glasswork(
    scene: &[i32],
    width: usize,
    height: usize,
    radius: f32,
    pixels_per_dp: f32,
    dark: bool,
) -> Option<Vec<i32>> {
    let total = width.checked_mul(height)?;
    if width == 0 || height == 0 || total > MAX_GLASSWORK_PIXELS || scene.len() != total {
        return None;
    }
    let mut samples = [0.0_f64; 15];
    let mut red = 0.0_f64;
    let mut green = 0.0_f64;
    let mut blue = 0.0_f64;
    for y in 0..3 {
        for x in 0..5 {
            let sy = (((height as f64) * (0.24 + 0.26 * y as f64)) as usize).min(height - 1);
            let sx = (((width as f64) * (0.18 + 0.16 * x as f64)) as usize).min(width - 1);
            let c = scene[sy * width + sx] as u32;
            let cr = ((c >> 16) & 255) as f64;
            let cg = ((c >> 8) & 255) as f64;
            let cb = (c & 255) as f64;
            red += cr;
            green += cg;
            blue += cb;
            samples[y * 5 + x] = (0.299 * cr + 0.587 * cg + 0.114 * cb) / 255.0;
        }
    }
    samples.sort_by(|a, b| a.total_cmp(b));
    let mut mean = 0.0_f64;
    for s in &samples[2..13] {
        mean += *s / 11.0;
    }
    let texture = samples[14] - samples[0];
    let chroma = (red.max(green.max(blue)) - red.min(green.min(blue))) / (15.0 * 255.0);
    let near = if dark {
        smooth_step((mean - 0.12) / 0.4)
    } else {
        smooth_step((0.8 - mean) / 0.35)
    };
    let density = clamp_f64(near * 0.55 + texture * 0.7 + chroma * 0.3, 0.0, 1.0);
    let saturation = (if dark { 1.6 } else { 1.8 }) * clamp_f64(1.0 - chroma * 0.75, 0.45, 1.0);
    let brightness = if dark { 0.8 } else { 1.06 };

    let sigma = (2.0 * pixels_per_dp as f64).max(0.35);
    let blurred = gaussian_blur_2pass(scene, width, height, sigma);

    let mut output = vec![0i32; total];
    let half_w = width as f64 / 2.0;
    let half_h = height as f64 / 2.0;
    let r_f = if radius.is_finite() && radius > 0.0 {
        radius as f64
    } else {
        0.0
    };
    let corner = r_f.min(half_w.min(half_h));
    let min_dim = width.min(height) as f64;
    let rim = (40.0 * pixels_per_dp as f64).min(min_dim / 3.5).max(1.0);
    let mut brightest: u32 = 0;
    let mut darkest: u32 = 255;

    for y in 0..height {
        let yf = y as f64;
        let ly = yf + 0.5 - half_h;
        let sign_ly = if ly > 0.0 {
            1.0
        } else if ly < 0.0 {
            -1.0
        } else {
            0.0
        };
        let qy = ly.abs() - half_h + corner;
        let ay = qy.max(0.0);
        let row = y * width;
        for x in 0..width {
            let xf = x as f64;
            let lx = xf + 0.5 - half_w;
            let sign_lx = if lx > 0.0 {
                1.0
            } else if lx < 0.0 {
                -1.0
            } else {
                0.0
            };
            let qx = lx.abs() - half_w + corner;
            let ax = qx.max(0.0);
            let length = (ax * ax + ay * ay).sqrt();
            let depth = corner - length - qx.max(qy).min(0.0);
            let (nx, ny) = if length > 0.0 {
                (ax / length, ay / length)
            } else if qx > qy {
                (1.0, 0.0)
            } else {
                (0.0, 1.0)
            };
            let bend = rim * 1.1 * clamp_f64(1.0 - depth / rim, 0.0, 1.0).powf(2.6);
            let dx = -sign_lx * nx * bend;
            let dy = -sign_ly * ny * bend;
            let r = sample_bilinear(&blurred, width, height, xf + dx * 1.15, yf + dy * 1.15, 16);
            let g = sample_bilinear(&blurred, width, height, xf + dx, yf + dy, 8);
            let b = sample_bilinear(&blurred, width, height, xf + dx * 0.85, yf + dy * 0.85, 0);
            let lum = 0.213 * r + 0.715 * g + 0.072 * b;
            let color = pack_rgb(
                (lum + (r - lum) * saturation) * brightness,
                (lum + (g - lum) * saturation) * brightness,
                (lum + (b - lum) * saturation) * brightness,
            );
            output[row + x] = color;
            let uc = color as u32;
            let cr = (uc >> 16) & 255;
            let cg = (uc >> 8) & 255;
            let cb = uc & 255;
            brightest = brightest.max(cr).max(cg).max(cb);
            darkest = darkest.min(cr).min(cg).min(cb);
        }
    }

    let tint = if dark { DARK_TINT } else { LIGHT_TINT };
    let ink = if dark { DARK_INK } else { LIGHT_INK };
    let wv = if dark { brightest } else { darkest } as f64;
    let worst = pack_rgb(wv, wv, wv);
    let mut alpha = if dark {
        0.16 + 0.22 * density
    } else {
        0.06 + 0.16 * density
    };
    if contrast(ink, mix_argb(worst, tint, alpha)) < 4.5 {
        let mut low = alpha;
        let mut high = 0.9_f64;
        for _ in 0..16 {
            let mid = (low + high) / 2.0;
            if contrast(ink, mix_argb(worst, tint, mid)) >= 4.5 {
                high = mid;
            } else {
                low = mid;
            }
        }
        alpha = high;
    }
    for px in &mut output {
        *px = mix_argb(*px, tint, alpha);
    }
    Some(output)
}

#[inline]
fn rgb_to_hsv(r_u8: u32, g_u8: u32, b_u8: u32) -> (f32, f32, f32) {
    let r = r_u8 as f32 / 255.0;
    let g = g_u8 as f32 / 255.0;
    let b = b_u8 as f32 / 255.0;
    let max_c = r.max(g).max(b);
    let min_c = r.min(g).min(b);
    let delta = max_c - min_c;
    let h = if delta <= 1e-6 {
        0.0
    } else if (max_c - r).abs() <= 1e-6 {
        60.0 * (((g - b) / delta).rem_euclid(6.0))
    } else if (max_c - g).abs() <= 1e-6 {
        60.0 * (((b - r) / delta) + 2.0)
    } else {
        60.0 * (((r - g) / delta) + 4.0)
    };
    let s = if max_c <= 1e-6 { 0.0 } else { delta / max_c };
    (h, s, max_c)
}

#[inline]
fn hsv_to_argb(h: f32, s: f32, v: f32) -> i32 {
    let c = v * s;
    let hh = (h.rem_euclid(360.0)) / 60.0;
    let x = c * (1.0 - (hh.rem_euclid(2.0) - 1.0).abs());
    let (r1, g1, b1) = if hh < 1.0 {
        (c, x, 0.0)
    } else if hh < 2.0 {
        (x, c, 0.0)
    } else if hh < 3.0 {
        (0.0, c, x)
    } else if hh < 4.0 {
        (0.0, x, c)
    } else if hh < 5.0 {
        (x, 0.0, c)
    } else {
        (c, 0.0, x)
    };
    let m = v - c;
    let r = ((r1 + m).clamp(0.0, 1.0) * 255.0 + 0.5) as u32;
    let g = ((g1 + m).clamp(0.0, 1.0) * 255.0 + 0.5) as u32;
    let b = ((b1 + m).clamp(0.0, 1.0) * 255.0 + 0.5) as u32;
    (0xff00_0000_u32 | (r << 16) | (g << 8) | b) as i32
}

/// 24-hue-bucket dominant ambient cinema tint extractor matching `KinoAmbientExtractor`.
pub fn extract_ambient_color(samples: &[i32], fallback: i32) -> i32 {
    if samples.is_empty() || samples.len() > MAX_PIXELS {
        return fallback;
    }
    const BUCKETS: usize = 24;
    let mut bw = [0.0_f32; BUCKETS];
    let mut br = [0.0_f32; BUCKETS];
    let mut bg = [0.0_f32; BUCKETS];
    let mut bb = [0.0_f32; BUCKETS];
    let mut neutral_r = 0.0_f32;
    let mut neutral_g = 0.0_f32;
    let mut neutral_b = 0.0_f32;
    let mut neutral_w = 0.0_f32;

    for &px in samples {
        let u = px as u32;
        let a = (u >> 24) & 0xff;
        if a < 180 {
            continue;
        }
        let r = (u >> 16) & 0xff;
        let g = (u >> 8) & 0xff;
        let b = u & 0xff;
        let (hue, sat, val) = rgb_to_hsv(r, g, b);
        if val > 0.08 && val < 0.94 {
            if sat >= 0.14 {
                let idx = ((hue / 15.0) as usize).min(BUCKETS - 1);
                let weight = (0.35 + sat * 2.4) * (0.4 + (1.0 - (val - 0.52).abs()));
                bw[idx] += weight;
                br[idx] += r as f32 * weight;
                bg[idx] += g as f32 * weight;
                bb[idx] += b as f32 * weight;
            } else {
                neutral_r += r as f32;
                neutral_g += g as f32;
                neutral_b += b as f32;
                neutral_w += 1.0;
            }
        }
    }

    let mut best_idx: Option<usize> = None;
    let mut best_weight = 0.0_f32;
    for i in 0..BUCKETS {
        if bw[i] > best_weight {
            best_weight = bw[i];
            best_idx = Some(i);
        }
    }
    let (rr, gg, bb_u) = if let Some(idx) = best_idx {
        if best_weight > 0.5 {
            (
                ((br[idx] / best_weight).clamp(0.0, 255.0)) as u32,
                ((bg[idx] / best_weight).clamp(0.0, 255.0)) as u32,
                ((bb[idx] / best_weight).clamp(0.0, 255.0)) as u32,
            )
        } else if neutral_w > 0.0 {
            (
                ((neutral_r / neutral_w).clamp(0.0, 255.0)) as u32,
                ((neutral_g / neutral_w).clamp(0.0, 255.0)) as u32,
                ((neutral_b / neutral_w).clamp(0.0, 255.0)) as u32,
            )
        } else {
            return fallback;
        }
    } else if neutral_w > 0.0 {
        (
            ((neutral_r / neutral_w).clamp(0.0, 255.0)) as u32,
            ((neutral_g / neutral_w).clamp(0.0, 255.0)) as u32,
            ((neutral_b / neutral_w).clamp(0.0, 255.0)) as u32,
        )
    } else {
        return fallback;
    };

    let (h, s_raw, v_raw) = rgb_to_hsv(rr, gg, bb_u);
    let s = if s_raw < 0.08 {
        s_raw
    } else {
        (s_raw * 0.92).clamp(0.24, 0.52)
    };
    let v = (v_raw * 0.36).clamp(0.14, 0.22);
    hsv_to_argb(h, s, v)
}
