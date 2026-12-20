// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import java.io.IOException
import java.net.URI

/** Decode the leading sync frame of a bounded MPEG-TS segment, without starting playback. */
internal class TvHlsFramePreview private constructor(
    private val uri: URI,
    @JvmField val userAgent: String?,
) {
    @Volatile
    private var index: TvPreviewHlsIndex? = null

    fun ready(): Boolean = index != null

    @Throws(IOException::class)
    fun prepare(budget: TvPreviewRangeFile.Budget) {
        if (index == null) {
            val result = TvPreviewHlsIndex.load(uri, budget)
            if (!budget.active()) throw IOException("Preview cancelled")
            index = result
        }
    }

    fun startAt(ms: Long, playerDuration: Int): Int {
        val current = index ?: return -1
        if (!current.matchesPlaybackDuration(playerDuration)) return -1
        return current.at(ms)?.start ?: -1
    }

    fun durationMs(): Int {
        val current = index ?: return 0
        return current.segments[current.segments.size - 1].end
    }

    fun matchesDuration(duration: Int): Boolean =
        index?.matchesPlaybackDuration(duration) ?: false

    @JvmOverloads
    @Throws(IOException::class)
    fun frame(ms: Long, budget: TvPreviewRangeFile.Budget, perf: TvSeekPerf? = null): Bitmap? {
        prepare(budget)
        val current = index ?: return null
        val targetMs =
            if (ms < 0L) minOf(45_000L, current.segments[current.segments.size - 1].end / 12L)
            else ms
        val part = current.at(targetMs) ?: return null
        val started = SystemClock.uptimeMillis()
        val bytes = TvSeekStoryboard.download(part.uri, MAX_PREFIX, budget, true)
        if (budget.cancelled()) throw IOException("Preview cancelled")
        val first = HlsStreamProxy.findTsSyncOffset(bytes, bytes.size)
        if (bytes.size - first < 3 * 188 ||
            bytes[first] != 0x47.toByte() ||
            bytes[first + 188] != 0x47.toByte() ||
            bytes[first + 376] != 0x47.toByte()
        ) {
            throw IOException("HLS segment format")
        }
        perf?.report(TvSeekPerf.Event.SEGMENT, "ts_ready", part.start, part.end, started, 0, 0)
        val size = (bytes.size - first) / 188 * 188
        val source = object : MediaDataSource() {
            override fun readAt(pos: Long, out: ByteArray, off: Int, len: Int): Int {
                if (pos < 0L || pos >= size || budget.cancelled()) return -1
                val n = minOf(len, size - pos.toInt())
                System.arraycopy(bytes, first + pos.toInt(), out, off, n)
                return n
            }

            override fun getSize(): Long = size.toLong()

            override fun close() {}
        }
        val retriever = MediaMetadataRetriever()
        try {
            try {
                retriever.setDataSource(source)
            } catch (invalid: RuntimeException) {
                throw IOException("Preview decoder source", invalid)
            }
            try {
                return TvSeekFramePreview.decodeStill(retriever, 0)
                    ?: throw IOException("Preview decoder frame")
            } catch (invalid: RuntimeException) {
                throw IOException("Preview decoder frame", invalid)
            }
        } finally {
            try {
                retriever.release()
            } finally {
                source.close()
            }
        }
    }

    companion object {
        private const val MAX_PREFIX = 768 * 1024

        @JvmStatic
        fun from(url: String?, headers: Map<String, String>?): TvHlsFramePreview? {
            val uri = TvPreviewHlsIndex.publicIndex(url, headers) ?: return null
            var ua: String? = null
            if (headers != null) {
                for ((key, value) in headers) {
                    if ("User-Agent".equals(key, ignoreCase = true)) ua = value
                }
            }
            if (ua != null && (ua.length > 512 || ua.contains('\r') || ua.contains('\n'))) {
                return null
            }
            return TvHlsFramePreview(uri, ua)
        }
    }
}
