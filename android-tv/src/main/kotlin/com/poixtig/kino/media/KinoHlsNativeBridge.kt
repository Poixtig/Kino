// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for [hls_scan.rs] in `libkino_stream_core.so`.
 *
 * Offloads MPEG-TS 0x47 sync-byte probing (up to 64 KiB) and conservative VOD M3U8 ad-block
 * stripping (discontinuity + minority-cluster) to Rust, eliminating per-segment `java.net.URI`
 * and regex allocations on 32-bit Android TV heaps.
 */
object KinoHlsNativeBridge {

    private const val LIB_NAME = "kino_stream_core"
    private const val STATUS_UNCHANGED = 0
    private const val STATUS_STRIPPED = 1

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
     * Returns the MPEG-TS sync byte offset (>= 0), or -1 when native is unavailable (caller
     * should fall back to pure Kotlin).
     */
    @JvmStatic
    fun tryFindTsSyncOffset(buf: ByteArray?, length: Int): Int {
        if (buf == null || length <= 0) return 0
        if (!ensureNativeLoaded()) return -1
        return try {
            nativeFindTsSyncOffset(buf, length)
        } catch (_: Throwable) {
            -1
        }
    }

    /**
     * Strips conservative VOD HLS ad blocks in Rust.
     *
     * Returns:
     * - `null` when native is unavailable or failed (caller should fall back to pure Kotlin),
     * - the original `content` reference when no ads were found (zero return copy),
     * - the cleaned playlist `String` when ad blocks were removed.
     */
    @JvmStatic
    fun tryStripVodAds(content: String?, baseUrl: String?): String? {
        if (content.isNullOrEmpty()) return content
        if (!ensureNativeLoaded()) return null
        val raw = content.toByteArray(StandardCharsets.UTF_8)
        val res =
            try {
                nativeStripVodAdsUtf8(raw, baseUrl ?: "")
            } catch (_: Throwable) {
                null
            } ?: return null
        if (res.isEmpty()) return null
        return when (res[0].toInt() and 0xFF) {
            STATUS_UNCHANGED -> content
            STATUS_STRIPPED -> String(res, 1, res.size - 1, StandardCharsets.UTF_8)
            else -> null
        }
    }

    @JvmStatic
    private external fun nativeFindTsSyncOffset(buf: ByteArray, length: Int): Int

    @JvmStatic
    private external fun nativeStripVodAdsUtf8(raw: ByteArray, baseUrl: String): ByteArray?
}
