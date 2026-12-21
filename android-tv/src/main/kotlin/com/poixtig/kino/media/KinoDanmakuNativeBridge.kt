// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for [danmaku_scan.rs] in `libkino_stream_core.so`.
 *
 * Scans XML danmaku (`<d p="...">text</d>`) directly in Rust without building a 40–60 MiB
 * W3C DOM tree on 32-bit Android TV heaps. Returns pre-sorted comments via `DMK1` binary wire.
 */
object KinoDanmakuNativeBridge {

    private const val LIB_NAME = "kino_stream_core"
    private const val MAGIC_DMK1 = 0x314B4D44 // "DMK1" little-endian

    const val STATUS_FALLBACK = -1
    const val STATUS_OK = 0
    const val STATUS_EXTERNAL_ENTITY = 1

    @Volatile private var loadAttempted = false
    @Volatile private var nativeLoaded = false

    interface CommentSink {
        fun onComment(timeMs: Long, mode: Int, color: Int, text: String)
    }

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
    fun tryParseDanmakuXmlUtf8(
        content: String?,
        maxComments: Int,
        sink: CommentSink,
    ): Int {
        if (content.isNullOrEmpty() || maxComments <= 0) return STATUS_FALLBACK
        if (!ensureNativeLoaded()) return STATUS_FALLBACK
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val wire =
            try {
                nativeParseDanmakuXmlUtf8(bytes, maxComments)
            } catch (_: Throwable) {
                null
            } ?: return STATUS_FALLBACK
        return decodeWire(wire, sink)
    }

    private fun decodeWire(wire: ByteArray, sink: CommentSink): Int {
        if (wire.size < 9) return STATUS_FALLBACK
        val bb = ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.int != MAGIC_DMK1) return STATUS_FALLBACK
        val status = bb.get().toInt() and 0xFF
        val count = bb.int
        if (status == STATUS_EXTERNAL_ENTITY) return STATUS_EXTERNAL_ENTITY
        if (status != STATUS_OK || count < 0) return STATUS_FALLBACK

        for (i in 0 until count) {
            if (bb.remaining() < 18) return STATUS_FALLBACK
            val timeMs = bb.long
            val mode = bb.int
            val color = bb.int
            val textLen = bb.short.toInt() and 0xFFFF
            if (bb.remaining() < textLen) return STATUS_FALLBACK
            val pos = bb.position()
            bb.position(pos + textLen)
            val text = if (textLen == 0) "" else String(wire, pos, textLen, StandardCharsets.UTF_8)
            sink.onComment(timeMs, mode, color, text)
        }
        return STATUS_OK
    }

    @JvmStatic
    fun tryParseDanmakuJsonUtf8(
        content: String?,
        maxComments: Int,
        sink: CommentSink,
    ): Int {
        if (content.isNullOrEmpty() || maxComments <= 0) return STATUS_FALLBACK
        if (!ensureNativeLoaded()) return STATUS_FALLBACK
        val bytes = content.toByteArray(StandardCharsets.UTF_8)
        val wire =
            try {
                nativeParseDanmakuJsonUtf8(bytes, maxComments)
            } catch (_: Throwable) {
                null
            } ?: return STATUS_FALLBACK
        return decodeWire(wire, sink)
    }

    @JvmStatic
    private external fun nativeParseDanmakuXmlUtf8(
        bytes: ByteArray,
        maxComments: Int,
    ): ByteArray?

    @JvmStatic
    private external fun nativeParseDanmakuJsonUtf8(
        bytes: ByteArray,
        maxComments: Int,
    ): ByteArray?
}
