// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Self-contained JNI bridge for [playlist_scan.rs] in `libkino_stream_core.so`.
 *
 * Scans M3U / M3U8 / TXT live-channel playlists directly in Rust without allocating a
 * 60,000-element Java `String[]` or running regexes per `#EXTINF` line, returning a compact
 * `M3U1` binary wire buffer decoded in a single pass. Returns `STATUS_FALLBACK` when the
 * native library is unavailable so `LiveCatalog` falls back transparently to pure Java.
 */
object KinoPlaylistNativeBridge {

    private const val LIB_NAME = "kino_stream_core"
    private const val MAGIC_M3U1 = 0x3155334D // "M3U1" little-endian

    const val STATUS_FALLBACK = -1
    const val STATUS_OK = 0
    const val STATUS_TOO_MANY_LINES = 1
    const val STATUS_TOO_MANY_CHANNELS = 2

    private const val FLAG_TRAILING_PENDING = 1 shl 0
    private const val FLAG_IS_M3U = 1 shl 1

    @Volatile private var loadAttempted = false
    @Volatile private var nativeLoaded = false

    interface PlaylistSink {
        fun onCatalogOption(key: String, value: String)

        fun onEntry(
            isM3u: Boolean,
            group: String,
            name: String,
            id: String,
            logo: String,
            rawUrlLine: String,
            attrs: Map<String, String>,
            localHeaders: Map<String, String>,
            opts: Map<String, String>,
        )

        fun onTrailingPendingWarning()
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

    /**
     * Parses UTF-8 playlist text via Rust. Returns:
     * - [STATUS_OK] if decoded into [sink]
     * - [STATUS_TOO_MANY_LINES] if line limit exceeded
     * - [STATUS_TOO_MANY_CHANNELS] if channel limit exceeded
     * - [STATUS_FALLBACK] if native library is unavailable or wire decode failed
     */
    @JvmStatic
    fun tryParsePlaylistUtf8(
        text: String?,
        maxLines: Int,
        maxChannels: Int,
        sink: PlaylistSink,
    ): Int {
        if (text.isNullOrEmpty() || maxLines <= 0 || maxChannels <= 0) return STATUS_FALLBACK
        if (!ensureNativeLoaded()) return STATUS_FALLBACK
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val wire =
            try {
                nativeParsePlaylistUtf8(bytes, maxLines, maxChannels)
            } catch (_: Throwable) {
                null
            } ?: return STATUS_FALLBACK
        return decodeWire(wire, sink)
    }

    private fun decodeWire(wire: ByteArray, sink: PlaylistSink): Int {
        if (wire.size < 14) return STATUS_FALLBACK
        val bb = ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.int != MAGIC_M3U1) return STATUS_FALLBACK
        val status = bb.get().toInt() and 0xFF
        val flags = bb.get().toInt() and 0xFF
        val catalogOptCount = bb.int
        val entryCount = bb.int
        if (status == STATUS_TOO_MANY_LINES) return STATUS_TOO_MANY_LINES
        if (status == STATUS_TOO_MANY_CHANNELS) return STATUS_TOO_MANY_CHANNELS
        if (status != STATUS_OK || catalogOptCount < 0 || entryCount < 0) return STATUS_FALLBACK

        val isM3u = (flags and FLAG_IS_M3U) != 0
        val trailingPending = (flags and FLAG_TRAILING_PENDING) != 0

        for (i in 0 until catalogOptCount) {
            val k = readLenString(bb, wire) ?: return STATUS_FALLBACK
            val v = readLenString(bb, wire) ?: return STATUS_FALLBACK
            sink.onCatalogOption(k, v)
        }

        for (i in 0 until entryCount) {
            val group = readLenString(bb, wire) ?: return STATUS_FALLBACK
            val name = readLenString(bb, wire) ?: return STATUS_FALLBACK
            val id = readLenString(bb, wire) ?: return STATUS_FALLBACK
            val logo = readLenString(bb, wire) ?: return STATUS_FALLBACK
            val rawUrl = readLenString(bb, wire) ?: return STATUS_FALLBACK
            val attrs = readKvMap(bb, wire) ?: return STATUS_FALLBACK
            val localHeaders = readKvMap(bb, wire) ?: return STATUS_FALLBACK
            val opts = readKvMap(bb, wire) ?: return STATUS_FALLBACK
            sink.onEntry(isM3u, group, name, id, logo, rawUrl, attrs, localHeaders, opts)
        }

        if (trailingPending) {
            sink.onTrailingPendingWarning()
        }
        return STATUS_OK
    }

    private fun readKvMap(bb: ByteBuffer, wire: ByteArray): Map<String, String>? {
        if (bb.remaining() < 2) return null
        val count = bb.short.toInt() and 0xFFFF
        if (count == 0) return emptyMap()
        val map = LinkedHashMap<String, String>(count)
        for (i in 0 until count) {
            val k = readLenString(bb, wire) ?: return null
            val v = readLenString(bb, wire) ?: return null
            map[k] = v
        }
        return map
    }

    private fun readLenString(bb: ByteBuffer, wire: ByteArray): String? {
        if (bb.remaining() < 4) return null
        val len = bb.int
        if (len < 0 || bb.remaining() < len) return null
        val pos = bb.position()
        bb.position(pos + len)
        if (len == 0) return ""
        return String(wire, pos, len, StandardCharsets.UTF_8)
    }

    @JvmStatic
    private external fun nativeParsePlaylistUtf8(
        bytes: ByteArray,
        maxLines: Int,
        maxChannels: Int,
    ): ByteArray?
}
