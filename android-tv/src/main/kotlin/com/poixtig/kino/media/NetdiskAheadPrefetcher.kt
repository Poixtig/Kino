// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.pilipala.marcomovie.MediaDiskCache
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Single-connection 60-second ahead disk prefetcher sharing MediaDiskCache with active playback
 * (P1-1). Runs in STEADY and RESCUE modes, skips BURST mode, writes directly to disk blocks
 * without retaining heap buffers, and backs off 30s on HTTP 429/503 without degrading main lanes.
 */
class NetdiskAheadPrefetcher(
    private val cache: MediaDiskCache,
    private val sid: String,
    private val totalBytes: Long,
    private val durationMs: Long,
) : AutoCloseable {

    companion object {
        private const val AHEAD_MS = 60_000L
        private const val TICK_SECONDS = 5L
        private const val SLICE_BYTES = 512 * 1024
        private const val MIN_AHEAD_BYTES = 2L * 1024L * 1024L
        private const val MAX_AHEAD_BYTES = 64L * 1024L * 1024L
        private const val RATE_LIMIT_BACKOFF_MS = 30_000L
    }

    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "kino-ahead-prefetch").apply { isDaemon = true }
        }

    @Volatile
    private var running = true

    @Volatile
    private var playheadMs = 0L

    @Volatile
    private var backoffUntilMs = 0L

    fun start() {
        try {
            scheduler.scheduleWithFixedDelay({ tick() }, 2L, TICK_SECONDS, TimeUnit.SECONDS)
        } catch (_: Throwable) {
        }
    }

    private fun tick() {
        if (!running || durationMs <= 0L || totalBytes <= 0L) return
        val now = System.currentTimeMillis()
        if (now < backoffUntilMs) return
        if (cache.currentTransportMode(sid) == KinoTransportMode.TransportMode.BURST) return
        val clampedPosMs = max(0L, min(playheadMs, durationMs))
        val posBytes = (totalBytes * clampedPosMs) / durationMs
        val rawAhead = (totalBytes * AHEAD_MS) / durationMs
        val aheadBytes = max(MIN_AHEAD_BYTES, min(MAX_AHEAD_BYTES, rawAhead))
        val endByte = min(totalBytes - 1L, posBytes + aheadBytes)
        if (endByte <= posBytes) return
        try {
            cache.prefetchRange(sid, posBytes, endByte, SLICE_BYTES)
        } catch (_: MediaDiskCache.RateLimitedException) {
            backoffUntilMs = System.currentTimeMillis() + RATE_LIMIT_BACKOFF_MS
        } catch (_: Throwable) {
        }
    }

    fun onPlayhead(ms: Long) {
        if (ms >= 0L) {
            playheadMs = ms
        }
    }

    override fun close() {
        running = false
        try {
            scheduler.shutdownNow()
        } catch (_: Throwable) {
        }
    }
}
