// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * JNI bridge for [xmltv_scan.rs] in `libkino_stream_core.so`.
 *
 * Scans raw UTF-8 XMLTV bytes directly in Rust without allocating a 20–40 MiB UTF-16 [String]
 * on the 32-bit Android TV heap, returning a compact `XTV1` binary wire buffer decoded in a
 * single pass. Returns `null` when native library is unavailable so `LiveEpgService` falls
 * back transparently to its pure-Java parser.
 */
object KinoXmltvNativeBridge {

    private const val LIB_NAME = "kino_stream_core"
    private const val MAGIC_XTV1 = 0x31565458 // "XTV1" little-endian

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

    interface GuideSink {
        fun addAlias(channelId: String, alias: String)
        fun addDisplayName(channelId: String, displayName: String)
        fun addProgram(channelId: String, title: String, desc: String, startMs: Long, stopMs: Long)
    }

    @JvmStatic
    fun tryParseXmltvUtf8(
        bytes: ByteArray?,
        offset: Int,
        length: Int,
        nowMs: Long,
        pastWindowMs: Long,
        futureWindowMs: Long,
        defaultTzOffsetMs: Long,
        maxPrograms: Int,
        sink: GuideSink,
    ): Boolean {
        if (bytes == null || offset < 0 || length <= 0 || offset + length > bytes.size) return false
        if (!ensureNativeLoaded()) return false
        val wire =
            try {
                nativeParseXmltvUtf8(
                    bytes,
                    offset,
                    length,
                    nowMs,
                    pastWindowMs,
                    futureWindowMs,
                    defaultTzOffsetMs,
                    maxPrograms,
                )
            } catch (_: Throwable) {
                null
            } ?: return false
        return decodeWire(wire, sink)
    }

    private fun decodeWire(wire: ByteArray, sink: GuideSink): Boolean {
        if (wire.size < 12) return false
        val buf = ByteBuffer.wrap(wire).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.int != MAGIC_XTV1) return false
        val channelCount = buf.int
        val programCount = buf.int
        if (channelCount < 0 || programCount < 0) return false

        for (i in 0 until channelCount) {
            val id = readStr(buf, wire) ?: return false
            if (buf.remaining() < 2) return false
            val dnCount = buf.short.toInt() and 0xFFFF
            if (id.isNotEmpty()) {
                sink.addAlias(id, id)
            }
            for (j in 0 until dnCount) {
                val dn = readStr(buf, wire) ?: return false
                if (id.isNotEmpty() && dn.isNotEmpty()) {
                    sink.addDisplayName(id, dn)
                }
            }
        }

        for (i in 0 until programCount) {
            val chId = readStr(buf, wire) ?: return false
            if (buf.remaining() < 16) return false
            val startMs = buf.long
            val stopMs = buf.long
            val title = readStr(buf, wire) ?: return false
            val desc = readStr(buf, wire) ?: return false
            if (chId.isNotEmpty() && title.isNotEmpty()) {
                sink.addProgram(chId, title, desc, startMs, stopMs)
            }
        }
        return true
    }

    private fun readStr(buf: ByteBuffer, backing: ByteArray): String? {
        if (buf.remaining() < 2) return null
        val len = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < len) return null
        val pos = buf.position()
        buf.position(pos + len)
        return if (len == 0) "" else String(backing, pos, len, StandardCharsets.UTF_8)
    }

    @JvmStatic
    private external fun nativeParseXmltvUtf8(
        bytes: ByteArray,
        offset: Int,
        length: Int,
        nowMs: Long,
        pastWindowMs: Long,
        futureWindowMs: Long,
        defaultTzOffsetMs: Long,
        maxPrograms: Int,
    ): ByteArray?
}
