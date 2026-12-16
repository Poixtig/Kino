// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin transfer-rate evaluator for 4K UHD progressive startup playback.
 */
object KinoStartupRateMeter {

    private const val WINDOW_MS = 300L
    private const val MAX_GAP_MS = 200L
    private const val MIN_START_US = 1_000_000L
    private const val MIN_BYTES = 1024L * 1024L

    @JvmStatic
    fun parseFullLength(headers: Map<String, List<String>>?): Long {
        if (headers == null) return -1L
        var range = ""
        var length = ""
        for ((key, vals) in headers) {
            if (vals.isNullOrEmpty()) continue
            val value = vals[0] ?: continue
            if (key.equals("Content-Encoding", ignoreCase = true) &&
                !value.equals("identity", ignoreCase = true)
            ) {
                return -2L
            }
            if (key.equals("Content-Range", ignoreCase = true)) range = value
            if (key.equals("Content-Length", ignoreCase = true)) length = value
        }
        return try {
            val bytes = if (length.isBlank()) -1L else length.trim().toLong()
            if (range.isEmpty()) return bytes
            if (!range.startsWith("bytes 0-")) return -2L
            val slash = range.indexOf('/')
            val last = range.substring(8, slash).toLong()
            val complete = range.substring(slash + 1).toLong()
            if (complete > 0L && last == complete - 1L && (bytes == -1L || bytes == complete)) {
                complete
            } else {
                -2L
            }
        } catch (_: RuntimeException) {
            -2L
        }
    }

    @JvmStatic
    fun isSustainedTransfer(
        now: Long,
        lastMs: Long,
        startMs: Long,
        reserveUs: Long,
        totalBytes: Long,
        fileLength: Long,
        durationUs: Long,
        selectedBps: Long,
        previousWindowBps: Long,
        lastWindowBps: Long,
        windowBytes: Long,
    ): Boolean {
        if (reserveUs < MIN_START_US ||
            totalBytes < MIN_BYTES ||
            now < lastMs ||
            now - lastMs > MAX_GAP_MS
        ) {
            return false
        }
        var mediaBps = selectedBps.toDouble()
        if (fileLength > 0L && durationUs > 0L) {
            mediaBps = max(mediaBps, fileLength * 8_000_000.0 / durationUs)
        }
        if (mediaBps <= 0.0) return false
        if (previousWindowBps <= 0L || lastWindowBps <= 0L) return false
        val weak = mediaBps * (2.0 / 3.0)
        if ((previousWindowBps + lastWindowBps.toDouble()) / 2.0 < weak ||
            lastWindowBps < min(mediaBps, previousWindowBps * 0.6)
        ) {
            return false
        }
        val partialMs = now - startMs
        if (partialMs < WINDOW_MS / 2L) return true
        val recent = windowBytes * 8000.0 / partialMs
        return recent >= min(mediaBps, lastWindowBps * 0.6) && recent >= weak
    }
}
