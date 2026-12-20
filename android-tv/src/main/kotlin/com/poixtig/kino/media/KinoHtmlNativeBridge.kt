// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for `html_scan.rs` in `libkino_stream_core.so`.
 *
 * Accelerates HTML tag stripping, entity decoding, and whitespace collapsing for
 * metadata/rating scrapers in a single zero-GC Rust pass, with transparent Java fallback.
 */
object KinoHtmlNativeBridge {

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
     * Strips HTML tags and decodes entities via Rust.
     * Returns `null` when native is unavailable or input exceeds 2 MiB so callers fall back.
     */
    @JvmStatic
    fun tryStripHtmlSnippet(rawHtml: String?): String? {
        if (rawHtml.isNullOrEmpty()) return ""
        if (!ensureNativeLoaded()) return null
        val bytes = rawHtml.toByteArray(StandardCharsets.UTF_8)
        val res =
            try {
                nativeStripHtmlSnippetUtf8(bytes)
            } catch (_: Throwable) {
                null
            } ?: return null
        return String(res, StandardCharsets.UTF_8)
    }

    @JvmStatic
    private external fun nativeStripHtmlSnippetUtf8(raw: ByteArray): ByteArray?
}
