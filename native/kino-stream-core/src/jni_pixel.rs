// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only

use std::panic::{catch_unwind, AssertUnwindSafe};

use jni::objects::{JClass, JIntArray};
use jni::sys::{jboolean, jfloat, jint, jintArray, JNI_TRUE};
use jni::JNIEnv;

use crate::pixel_ops;

fn read_int_array(env: &JNIEnv, arr: &JIntArray, max_len: usize) -> Option<Vec<i32>> {
    if arr.is_null() {
        return None;
    }
    let len = env.get_array_length(arr).ok()?;
    if len <= 0 || (len as usize) > max_len {
        return None;
    }
    let mut buf = vec![0i32; len as usize];
    env.get_int_array_region(arr, 0, &mut buf).ok()?;
    Some(buf)
}

fn write_int_array(env: &JNIEnv, data: &[i32]) -> jintArray {
    let Ok(out) = env.new_int_array(data.len() as i32) else {
        return std::ptr::null_mut();
    };
    if env.set_int_array_region(&out, 0, data).is_err() {
        return std::ptr::null_mut();
    }
    out.into_raw()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoPixelNativeBridge_nativeBoxBlurArgb(
    env: JNIEnv,
    _class: JClass,
    pixels: JIntArray,
    width: jint,
    height: jint,
    passes: jint,
    radius: jint,
) -> jintArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if width <= 0 || height <= 0 || passes < 0 || radius < 0 {
            return std::ptr::null_mut();
        }
        let Some(src) = read_int_array(&env, &pixels, 262_144) else {
            return std::ptr::null_mut();
        };
        let Some(out) = pixel_ops::box_blur_argb(
            &src,
            width as usize,
            height as usize,
            passes as usize,
            radius as usize,
        ) else {
            return std::ptr::null_mut();
        };
        write_int_array(&env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoPixelNativeBridge_nativeRenderGlasswork(
    env: JNIEnv,
    _class: JClass,
    scene: JIntArray,
    width: jint,
    height: jint,
    radius: jfloat,
    pixels_per_dp: jfloat,
    dark: jboolean,
) -> jintArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        if width <= 0 || height <= 0 {
            return std::ptr::null_mut();
        }
        let Some(src) = read_int_array(&env, &scene, 65_536) else {
            return std::ptr::null_mut();
        };
        let Some(out) = pixel_ops::render_glasswork(
            &src,
            width as usize,
            height as usize,
            radius,
            pixels_per_dp,
            dark == JNI_TRUE,
        ) else {
            return std::ptr::null_mut();
        };
        write_int_array(&env, &out)
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_poixtig_kino_media_KinoPixelNativeBridge_nativeExtractAmbientColor(
    env: JNIEnv,
    _class: JClass,
    samples: JIntArray,
    fallback: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let Some(src) = read_int_array(&env, &samples, 262_144) else {
            return fallback;
        };
        pixel_ops::extract_ambient_color(&src, fallback)
    }));
    result.unwrap_or(fallback)
}
