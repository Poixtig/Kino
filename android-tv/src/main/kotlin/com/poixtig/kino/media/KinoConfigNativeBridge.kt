// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for [config_scan.rs] in `libkino_stream_core.so`.
 *
 * Accelerates TVBox stego/raw Base64 decoding (O(1) lookup table) and multi-MB JSONC
 * comment/trailing-comma stripping in Rust with transparent Kotlin/Java fallback.
 */
object KinoConfigNativeBridge {

    private const val LIB_NAME = "kino_stream_core"

    private const val B64_STATUS_OK = 0
    private const val B64_STATUS_INVALID_CHAR = 1
    private const val B64_STATUS_SIZE_LIMIT = 2

    private const val JSONC_STATUS_UNCHANGED = 0
    private const val JSONC_STATUS_STRIPPED = 1
    private const val JSONC_STATUS_UNCLOSED_COMMENT = 2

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
     * Decodes Base64/Base64URL in `bytes[start..end]` via Rust.
     *
     * Returns `null` when native is unavailable (caller falls back to Kotlin).
     * Throws [IOException] with exact TVBox error messages on invalid characters or size overflow.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun tryDecodeBase64Range(bytes: ByteArray, start: Int, end: Int, maxOut: Int): String? {
        if (!ensureNativeLoaded()) return null
        val res =
            try {
                nativeDecodeBase64Range(bytes, start, end, maxOut)
            } catch (_: Throwable) {
                null
            } ?: return null
        if (res.isEmpty()) return null
        return when (res[0].toInt() and 0xFF) {
            B64_STATUS_OK ->
                if (res.size <= 1) "" else String(res, 1, res.size - 1, StandardCharsets.UTF_8)
            B64_STATUS_INVALID_CHAR -> throw IOException("配置图片中的 Base64 格式不受支持")
            B64_STATUS_SIZE_LIMIT -> throw IOException("配置 Base64 载荷超过最大限制")
            else -> null
        }
    }

    /**
     * Strips UTF-8 BOM, JSONC comments, unescaped control chars, and trailing commas via Rust.
     *
     * Returns `null` when native is unavailable (caller falls back to Java), returns `source`
     * unchanged when clean, or throws [IOException] on unclosed block comments.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun tryStripJsonComments(source: String?): String? {
        if (source.isNullOrEmpty()) return source ?: ""
        if (!ensureNativeLoaded()) return null
        val raw = source.toByteArray(StandardCharsets.UTF_8)
        val res =
            try {
                nativeStripJsoncUtf8(raw)
            } catch (_: Throwable) {
                null
            } ?: return null
        if (res.isEmpty()) return null
        return when (res[0].toInt() and 0xFF) {
            JSONC_STATUS_UNCHANGED -> source
            JSONC_STATUS_STRIPPED ->
                if (res.size <= 1) "" else String(res, 1, res.size - 1, StandardCharsets.UTF_8)
            JSONC_STATUS_UNCLOSED_COMMENT -> throw IOException("配置注释没有结束")
            else -> null
        }
    }

    @JvmStatic
    private external fun nativeDecodeBase64Range(
        bytes: ByteArray,
        start: Int,
        end: Int,
        maxOut: Int,
    ): ByteArray?

    @JvmStatic
    private external fun nativeStripJsoncUtf8(raw: ByteArray): ByteArray?
}
