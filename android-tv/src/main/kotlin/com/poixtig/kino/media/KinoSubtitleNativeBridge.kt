// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for `subtitle_scan.rs` in `libkino_stream_core.so`.
 *
 * Accelerates multi-MB SRT/WebVTT/ASS subtitle timestamp shifting and ASS override
 * tag sanitization in a single zero-GC Rust byte pass, with transparent Kotlin fallback.
 */
object KinoSubtitleNativeBridge {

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

    /**
     * Shifts SRT/WebVTT/ASS subtitle timestamps via Rust.
     * Returns `null` if native is unavailable so callers fall back to Kotlin.
     */
    @JvmStatic
    fun tryShiftSubtitleTimestamps(text: String, isAss: Boolean, delayMs: Long): String? {
        if (text.isEmpty() || delayMs == 0L) return text
        if (!ensureNativeLoaded()) return null
        val raw = text.toByteArray(StandardCharsets.UTF_8)
        val res =
            try {
                nativeShiftSubtitleTimestamps(raw, isAss, delayMs)
            } catch (_: Throwable) {
                null
            } ?: return null
        return String(res, StandardCharsets.UTF_8)
    }

    /**
     * Sanitizes a subtitle cue string (normalizes `\r\n`/`\N`, strips `{\...}` ASS tags,
     * trims lines) via Rust. Returns `null` if native is unavailable.
     */
    @JvmStatic
    fun trySanitizeCueText(raw: String): String? {
        if (raw.isEmpty()) return ""
        if (!ensureNativeLoaded()) return null
        val bytes = raw.toByteArray(StandardCharsets.UTF_8)
        val res =
            try {
                nativeSanitizeCueUtf8(bytes)
            } catch (_: Throwable) {
                null
            } ?: return null
        return String(res, StandardCharsets.UTF_8)
    }

    @JvmStatic
    private external fun nativeShiftSubtitleTimestamps(
        raw: ByteArray,
        isAss: Boolean,
        delayMs: Long,
    ): ByteArray?

    @JvmStatic
    private external fun nativeSanitizeCueUtf8(raw: ByteArray): ByteArray?
}
