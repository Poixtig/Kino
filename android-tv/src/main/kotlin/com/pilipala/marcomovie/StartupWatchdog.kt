// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/**
 * Progress-driven 1-second tick startup watchdog for VOD playback (P0-3).
 *
 * Replaces fixed blind timeouts with byte-progress and sustained-rate checks:
 * - 6s with zero bytes received (no first byte) -> fallback.
 * - 6s with zero new bytes after initial data (stalled stream) -> fallback.
 * - Sustained throughput >= 0.5x bitrate (over 5s window) -> extend up to 30s (+5s if video
 *   track is already confirmed).
 * - Sustained throughput < 0.5x bitrate for 8s -> fallback with visible status reason.
 */
internal class StartupWatchdog(
    private val startMs: Long,
    initialUpstreamBytes: Long,
) {
    internal class Decision private constructor(
        @JvmField val shouldFallback: Boolean,
        @JvmField val reason: String,
    ) {
        companion object {
            @JvmField
            val WAIT: Decision = Decision(false, "")

            @JvmStatic
            fun fallback(reason: String): Decision = Decision(true, reason)
        }
    }

    private val baseBytes: Long = maxOf(0L, initialUpstreamBytes)
    private var lastDeltaBytes: Long = 0L
    private var lastProgressMs: Long = startMs
    private var windowStartMs: Long = startMs
    private var windowStartBytes: Long = 0L
    private var lowSpeedStartMs: Long = 0L
    private var lastBufferedPosMs: Long = 0L

    /**
     * Evaluates startup progress on each 1s tick.
     *
     * @param nowMs monotonic elapsedRealtime in ms
     * @param currentUpstreamBytes current cumulative upstream byte counter
     * @param bufferedPositionMs live network speed / buffered progress signal for non-kcache streams
     * @param estimatedBitrateBps estimated media bitrate in bits/sec (0 if unknown)
     * @param trackConfirmed whether a video track has already been parsed and confirmed
     */
    fun tick(
        nowMs: Long,
        currentUpstreamBytes: Long,
        bufferedPositionMs: Long,
        estimatedBitrateBps: Long,
        trackConfirmed: Boolean,
    ): Decision {
        val deltaBytes = maxOf(0L, currentUpstreamBytes - baseBytes)
        val madeByteProgress = deltaBytes > lastDeltaBytes
        val madeLiveSpeedProgress = bufferedPositionMs > 0L
        if (madeByteProgress) {
            lastDeltaBytes = deltaBytes
            lastProgressMs = nowMs
        }
        if (madeLiveSpeedProgress) {
            lastBufferedPosMs = maxOf(lastBufferedPosMs, bufferedPositionMs)
            lastProgressMs = nowMs
        }

        val elapsedMs = maxOf(0L, nowMs - startMs)
        val maxDeadline =
            if (trackConfirmed) MAX_DEADLINE_MS + TRACK_CONFIRMED_GRACE_MS else MAX_DEADLINE_MS
        if (elapsedMs >= maxDeadline) {
            return Decision.fallback("主线路起播超时")
        }

        val hasAnyData = deltaBytes > 0L || lastBufferedPosMs > 0L
        if (!hasAnyData) {
            return if (elapsedMs >= NO_FIRST_BYTE_MS) {
                Decision.fallback("主线路无首字节响应")
            } else {
                Decision.WAIT
            }
        }

        if (nowMs - lastProgressMs >= NO_PROGRESS_MS) {
            return Decision.fallback("主线路数据流停滞")
        }

        // Only evaluate throughput when kcache upstream bytes are flowing.
        if (deltaBytes > 0L && nowMs - windowStartMs >= SPEED_WINDOW_MS) {
            val winMs = maxOf(1L, nowMs - windowStartMs)
            val bytesPerSec = ((deltaBytes - windowStartBytes) * 1000L) / winMs
            val minBytesPerSec =
                if (estimatedBitrateBps > 0L) {
                    maxOf(DEFAULT_MIN_BYTES_PER_SEC, estimatedBitrateBps / 16L)
                } else {
                    DEFAULT_MIN_BYTES_PER_SEC
                }
            windowStartMs = nowMs
            windowStartBytes = deltaBytes
            if (bytesPerSec >= minBytesPerSec) {
                lowSpeedStartMs = 0L
            } else if (lowSpeedStartMs == 0L) {
                lowSpeedStartMs = nowMs
            }
        }
        if (lowSpeedStartMs > 0L && nowMs - lowSpeedStartMs >= LOW_SPEED_CUT_MS) {
            return Decision.fallback("主线路下载速率过低")
        }
        return Decision.WAIT
    }

    companion object {
        const val TICK_INTERVAL_MS: Long = 1_000L
        const val NO_FIRST_BYTE_MS: Long = 6_000L
        const val NO_PROGRESS_MS: Long = 6_000L
        const val SPEED_WINDOW_MS: Long = 5_000L
        const val LOW_SPEED_CUT_MS: Long = 8_000L
        const val MAX_DEADLINE_MS: Long = 30_000L
        const val TRACK_CONFIRMED_GRACE_MS: Long = 5_000L
        private const val DEFAULT_MIN_BYTES_PER_SEC: Long = 128L * 1024L
    }
}
