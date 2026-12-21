// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

/**
 * Self-contained JNI bridge for [pixel_ops.rs] in `libkino_stream_core.so`.
 *
 * Offloads ARGB box blur, Glasswork frosted-lens rendering, and 24-hue-bucket ambient color
 * extraction to pure-safe Rust with automatic Kotlin fallback if the native library is absent.
 */
object KinoPixelNativeBridge {

    private const val LIB_NAME = "kino_stream_core"

    @Volatile private var loadAttempted = false
    @Volatile private var nativeLoaded = false

    @Synchronized
    private fun ensureNativeLoaded(): Boolean {
        if (nativeLoaded) return true
        if (loadAttempted) return false
        loadAttempted = true
        nativeLoaded = try {
            System.loadLibrary(LIB_NAME)
            true
        } catch (_: Throwable) {
            false
        }
        return nativeLoaded
    }

    @JvmStatic
    fun tryBoxBlurArgb(
        pixels: IntArray?,
        width: Int,
        height: Int,
        passes: Int,
        radius: Int,
    ): IntArray? {
        if (pixels == null || width <= 0 || height <= 0 || pixels.size != width * height) return null
        if (!ensureNativeLoaded()) return null
        return try {
            nativeBoxBlurArgb(pixels, width, height, passes, radius)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun tryRenderGlasswork(
        scene: IntArray?,
        width: Int,
        height: Int,
        radius: Float,
        pixelsPerDp: Float,
        dark: Boolean,
    ): IntArray? {
        if (scene == null || width <= 0 || height <= 0 || scene.size != width * height) return null
        if (!ensureNativeLoaded()) return null
        return try {
            nativeRenderGlasswork(scene, width, height, radius, pixelsPerDp, dark)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun tryExtractAmbientColor(samples: IntArray?, fallback: Int): Int? {
        if (samples == null || samples.isEmpty()) return null
        if (!ensureNativeLoaded()) return null
        return try {
            nativeExtractAmbientColor(samples, fallback)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    private external fun nativeBoxBlurArgb(
        pixels: IntArray,
        width: Int,
        height: Int,
        passes: Int,
        radius: Int,
    ): IntArray?

    @JvmStatic
    private external fun nativeRenderGlasswork(
        scene: IntArray,
        width: Int,
        height: Int,
        radius: Float,
        pixelsPerDp: Float,
        dark: Boolean,
    ): IntArray?

    @JvmStatic
    private external fun nativeExtractAmbientColor(
        samples: IntArray,
        fallback: Int,
    ): Int
}
