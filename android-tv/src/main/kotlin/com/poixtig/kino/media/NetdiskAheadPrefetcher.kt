// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.MediaDiskCache
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Single-connection 60-second ahead disk prefetcher sharing MediaDiskCache with active playback.
 * Runs only in STEADY mode when main playback has a healthy forward buffer (>=8s, not buffering),
 * skipping BURST/RESCUE and low-buffer states so background prefetch never starves main lanes.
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
        private const val MIN_HEALTHY_BUFFER_MS = 8_000L
    }

    private val scheduler: ScheduledExecutorService =
        KinoExecutors.newScheduledPool(
            namePrefix = "kino-ahead-prefetch",
            coreThreads = 1,
            removeOnCancel = true,
        )

    @Volatile
    private var running = true

    @Volatile
    private var playheadMs = 0L

    @Volatile
    private var playbackBuffering = false

    @Volatile
    private var playbackBufferedMs = 0L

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
        if (playbackBuffering || playbackBufferedMs < MIN_HEALTHY_BUFFER_MS) return
        val mode = cache.currentTransportMode(sid)
        if (mode != KinoTransportMode.TransportMode.STEADY) return
        val clampedPosMs = max(0L, min(playheadMs, durationMs))
        val posBytes = (totalBytes * clampedPosMs) / durationMs
        val startByte = min(totalBytes - 1L, posBytes + 8L * 1024L * 1024L)
        val rawAhead = (totalBytes * AHEAD_MS) / durationMs
        val aheadBytes = max(MIN_AHEAD_BYTES, min(MAX_AHEAD_BYTES, rawAhead))
        val endByte = min(totalBytes - 1L, posBytes + aheadBytes)
        if (endByte <= startByte) return
        try {
            cache.prefetchRange(sid, startByte, endByte, SLICE_BYTES)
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

    fun onPlaybackState(buffering: Boolean, bufferedMs: Long) {
        playbackBuffering = buffering
        playbackBufferedMs = max(0L, bufferedMs)
    }

    override fun close() {
        running = false
        try {
            scheduler.shutdownNow()
        } catch (_: Throwable) {
        }
    }
}
