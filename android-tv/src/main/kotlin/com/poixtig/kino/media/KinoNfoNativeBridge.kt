// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for `nfo_scan.rs` in `libkino_stream_core.so`.
 *
 * Accelerates Kodi/Emby/Jellyfin `.nfo` XML metadata extraction (`title`, `year`,
 * `plot`, `rating`) during USB/local drive library scans in a single zero-GC Rust pass,
 * with transparent Java fallback.
 */
object KinoNfoNativeBridge {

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
     * Parses `.nfo` XML text via Rust and returns `[title, year, plot, rating]` (4 elements),
     * or `null` when native is unavailable or input exceeds the 512 KiB safety cap.
     */
    @JvmStatic
    fun tryParseNfoMetadata(nfoXml: String?): Array<String>? {
        if (nfoXml.isNullOrBlank()) return null
        if (!ensureNativeLoaded()) return null
        val bytes = nfoXml.toByteArray(StandardCharsets.UTF_8)
        val res =
            try {
                nativeParseNfoMetadata(bytes)
            } catch (_: Throwable) {
                null
            } ?: return null
        if (res.isEmpty()) return null
        val packed = String(res, StandardCharsets.UTF_8)
        val parts = packed.split('\u0000')
        if (parts.size < 4) return null
        return arrayOf(parts[0], parts[1], parts[2], parts[3])
    }

    @JvmStatic
    private external fun nativeParseNfoMetadata(raw: ByteArray): ByteArray?
}
