// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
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

    @Throws(IOException::class)
    fun frame(ms: Long, budget: TvPreviewRangeFile.Budget): Bitmap? {
        prepare(budget)
        val current = index ?: return null
        val targetMs =
            if (ms < 0L) minOf(45_000L, current.segments[current.segments.size - 1].end / 12L)
            else ms
        val part = current.at(targetMs) ?: return null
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
                return decodeStillFrame(retriever, 0L)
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
        private const val MAX_PREVIEW_EDGE = 480

        @JvmStatic
        private fun decodeStillFrame(retriever: MediaMetadataRetriever, micros: Long): Bitmap? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val first = retriever.getScaledFrameAtTime(
                    micros,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    MAX_PREVIEW_EDGE,
                    MAX_PREVIEW_EDGE,
                )
                return first ?: retriever.getScaledFrameAtTime(
                    micros,
                    MediaMetadataRetriever.OPTION_PREVIOUS_SYNC,
                    MAX_PREVIEW_EDGE,
                    MAX_PREVIEW_EDGE,
                )
            }
            val srcW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.trim()?.toIntOrNull() ?: 0
            val srcH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.trim()?.toIntOrNull() ?: 0
            if (srcW.toLong() * srcH > 1920L * 1080L) return null
            val first = retriever.getFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            return first ?: retriever.getFrameAtTime(micros, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
        }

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
