// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.util.ArrayDeque
import java.util.ArrayList

/**
 * Unified playback & netdisk transport diagnostics (P2-1):
 * - Formats the 5-second Netdiag summary line with EWMA throughput smoothing.
 * - Retains an in-memory ring buffer (120 lines) for diagnostic log export.
 * - Formats PlaybackMetrics startup milestones.
 */
object KinoNetdiag {

    private const val MAX_RING_LINES = 120
    private val ring = ArrayDeque<String>(MAX_RING_LINES)

    @Volatile
    private var ewmaBytesPerSec: Long = 0L

    @JvmStatic
    @Synchronized
    fun resetSession() {
        ewmaBytesPerSec = 0L
    }

    @JvmStatic
    @Synchronized
    fun updateEwma(currentRateBytesPerSec: Long): Long {
        if (currentRateBytesPerSec <= 0L) return ewmaBytesPerSec
        ewmaBytesPerSec =
            if (ewmaBytesPerSec <= 0L) {
                currentRateBytesPerSec
            } else {
                (ewmaBytesPerSec * 7L + currentRateBytesPerSec * 3L) / 10L
            }
        return ewmaBytesPerSec
    }

    @JvmStatic
    fun formatSummary(
        sid: String?,
        provider: String?,
        mode: String?,
        bitrateKbps: Long,
        rateBytesPerSec: Long,
        bufferedMs: Long,
        allocMiB: Int,
        targetMiB: Int,
        host: String?,
        sliceBytes: Int,
        lanes: Int,
        ttfbMs: Long,
        retries: Int,
        cacheHitPercent: Int,
    ): String {
        val ewma = updateEwma(rateBytesPerSec)
        val safeSid = if (sid.isNullOrEmpty()) "-" else sid
        val safeProvider = if (provider.isNullOrEmpty()) "direct" else provider
        val safeMode = if (mode.isNullOrEmpty()) "S" else mode
        val safeHost = if (host.isNullOrEmpty()) "-" else host
        val sliceKiB = if (sliceBytes > 0) (sliceBytes / 1024) else 0
        val line =
            "sid=$safeSid provider=$safeProvider mode=$safeMode" +
                " bitrate=${if (bitrateKbps > 0L) bitrateKbps else 0}Kbps" +
                " rate=${rateBytesPerSec / 1024L}KBps" +
                " ewma=${ewma / 1024L}KBps" +
                " buf=${if (bufferedMs > 0L) bufferedMs else 0}ms" +
                " alloc=${if (allocMiB >= 0) allocMiB else 0}/${if (targetMiB >= 0) targetMiB else 0}MiB" +
                " host=$safeHost slice=${sliceKiB}K lanes=$lanes" +
                " ttfb=${if (ttfbMs >= 0L) ttfbMs else 0}ms" +
                " retries=$retries cacheHit=${cacheHitPercent.coerceIn(0, 100)}%"
        recordLine(line)
        return line
    }

    @JvmStatic
    fun formatStartupMilestones(firstByteMs: Long, tracksMs: Long, firstFrameMs: Long): String {
        val line =
            "firstByte=${if (firstByteMs >= 0L) firstByteMs else -1}ms" +
                " tracks=${if (tracksMs >= 0L) tracksMs else -1}ms" +
                " firstFrame=${if (firstFrameMs >= 0L) firstFrameMs else -1}ms"
        recordLine("milestones $line")
        return line
    }

    @JvmStatic
    @Synchronized
    fun recordLine(line: String) {
        if (ring.size >= MAX_RING_LINES) {
            ring.removeFirst()
        }
        ring.addLast(line)
    }

    @JvmStatic
    @Synchronized
    fun snapshotLines(): List<String> = ArrayList(ring)
}
