// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.util.ArrayDeque
import kotlin.math.max

/**
 * Three-mode adaptive netdisk transport state machine:
 * - STEADY (S):  8 lanes x 1 MiB   (high-bitrate 4K/Remux balanced default)
 * - BURST  (B): 12 lanes x 1 MiB   (SVIP sprint or error-free low-rate scale-up)
 * - RESCUE (R):  4 lanes x 256 KiB (throttled/error-retry gentle backoff)
 *
 * Supports user preference override (0=AUTO, 1=STEADY, 2=BURST).
 */
object KinoTransportMode {

    const val PREF_AUTO = 0
    const val PREF_STEADY = 1
    const val PREF_BURST = 2

    const val HIGH_BITRATE_SLICE_BYTES = 2 * 1024 * 1024
    const val HIGH_BITRATE_FILE_BYTES = 16L * 1024L * 1024L * 1024L
    const val HIGH_BITRATE_BPS = 50_000_000L

    @JvmStatic
    fun resolveEffectiveSliceBytes(
        mode: TransportMode,
        fileSizeBytes: Long,
        bitrateBps: Long,
    ): Int {
        if (mode == TransportMode.RESCUE) return mode.sliceBytes
        if (fileSizeBytes >= HIGH_BITRATE_FILE_BYTES || bitrateBps >= HIGH_BITRATE_BPS) {
            return HIGH_BITRATE_SLICE_BYTES
        }
        return mode.sliceBytes
    }

    @JvmStatic
    fun resolveEffectiveLanes(
        mode: TransportMode,
        fileSizeBytes: Long,
        bitrateBps: Long,
        is32Bit: Boolean,
    ): Int {
        if (mode == TransportMode.RESCUE) return mode.lanes
        val effectiveSlice = resolveEffectiveSliceBytes(mode, fileSizeBytes, bitrateBps)
        if (effectiveSlice >= HIGH_BITRATE_SLICE_BYTES) {
            return when (mode) {
                TransportMode.BURST -> if (is32Bit) 8 else 10
                TransportMode.STEADY -> if (is32Bit) 6 else 8
                TransportMode.RESCUE -> mode.lanes
            }
        }
        return mode.lanes
    }

    enum class TransportMode(
        val code: String,
        val lanes: Int,
        val sliceBytes: Int,
    ) {
        STEADY("S", 8, 1024 * 1024),
        BURST("B", 12, 1024 * 1024),
        RESCUE("R", 4, 256 * 1024),
    }

    class RateEstimator @JvmOverloads constructor(
        private val windowMs: Long = 5_000L,
    ) {
        private val samples = ArrayDeque<Pair<Long, Long>>()

        @Synchronized
        fun sample(nowMs: Long, totalBytes: Long) {
            samples.addLast(nowMs to totalBytes)
            while (samples.size > 2) {
                val firstSample = samples.peekFirst() ?: break
                if (nowMs - firstSample.first <= windowMs) break
                samples.removeFirst()
            }
        }

        @Synchronized
        fun bytesPerSec(nowMs: Long): Long {
            val first = samples.peekFirst() ?: return 0L
            val last = samples.peekLast() ?: return 0L
            val dt = nowMs - first.first
            if (dt < 1_000L) return 0L
            val delta = max(0L, last.second - first.second)
            return (delta * 1_000L) / dt
        }
    }

    class ModeController @JvmOverloads constructor(
        bitrateBps: Long,
        private val prefMode: Int = PREF_AUTO,
    ) {
        private val bitrateBytesPerSec: Long = max(256L * 1024L, bitrateBps / 8L)

        @Volatile
        private var current: TransportMode =
            when (prefMode) {
                PREF_BURST -> TransportMode.BURST
                PREF_STEADY -> TransportMode.STEADY
                else -> if (bitrateBps >= 40_000_000L) TransportMode.BURST else TransportMode.STEADY
            }

        @Volatile
        private var lastReason: String = "init"

        private var firstEvalAtMs: Long = 0L
        private var lastSwitchAtMs: Long = 0L
        private var fastWindows: Int = 0
        private var slowCleanWindows: Int = 0
        private var recoverWindows: Int = 0

        fun currentMode(): TransportMode = current

        fun lastSwitchReason(): String = lastReason

        @Synchronized
        fun evaluate(nowMs: Long, rateBytesPerSec: Long): TransportMode {
            return evaluate(nowMs, rateBytesPerSec, 0)
        }

        @Synchronized
        fun evaluate(nowMs: Long, rateBytesPerSec: Long, recentRetries: Int): TransportMode {
            if (prefMode == PREF_STEADY) {
                current = TransportMode.STEADY
                lastReason = "pref_steady"
                return current
            }
            if (prefMode == PREF_BURST) {
                current = TransportMode.BURST
                lastReason = "pref_burst"
                return current
            }
            if (rateBytesPerSec <= 0L) return current
            if (firstEvalAtMs == 0L) {
                firstEvalAtMs = nowMs
            }
            // Allow 10s cold-start ramp-up before downgrading on initial slow windows
            val inStartupGrace = nowMs - firstEvalAtMs < 10_000L

            // Only drop into RESCUE when upstream actually shows retry/rate-limit pressure.
            // Error-free low throughput should scale UP concurrency (S->B), not choke down to 4x256K.
            if (!inStartupGrace && recentRetries > 0) {
                val underSpeed = rateBytesPerSec < (bitrateBytesPerSec * 8L) / 10L
                if (current == TransportMode.BURST && (underSpeed || recentRetries >= 2)) {
                    return switchTo(nowMs, TransportMode.STEADY, "burst_retry_backoff")
                }
                if (current != TransportMode.RESCUE && (underSpeed || recentRetries >= 3)) {
                    return switchTo(nowMs, TransportMode.RESCUE, "retry_rate_limit")
                }
            }

            if (lastSwitchAtMs > 0L && nowMs - lastSwitchAtMs < 30_000L) {
                return current
            }

            return when (current) {
                TransportMode.BURST -> {
                    if (recentRetries > 0) {
                        switchTo(nowMs, TransportMode.STEADY, "burst_retry_backoff")
                    } else {
                        current
                    }
                }
                TransportMode.STEADY -> {
                    if (rateBytesPerSec >= (bitrateBytesPerSec * 25L) / 10L) {
                        fastWindows++
                        slowCleanWindows = 0
                    } else if (!inStartupGrace && recentRetries == 0 && rateBytesPerSec < bitrateBytesPerSec) {
                        slowCleanWindows++
                        fastWindows = 0
                    } else {
                        fastWindows = 0
                        slowCleanWindows = 0
                    }
                    when {
                        fastWindows >= 2 -> switchTo(nowMs, TransportMode.BURST, "high_speed_sprint")
                        slowCleanWindows >= 2 -> switchTo(nowMs, TransportMode.BURST, "low_rate_no_err_scale_up")
                        else -> current
                    }
                }
                TransportMode.RESCUE -> {
                    if (recentRetries == 0 && rateBytesPerSec > bitrateBytesPerSec) {
                        recoverWindows += 2
                    } else if (recentRetries == 0) {
                        recoverWindows++
                    } else {
                        recoverWindows = 0
                    }
                    if (recoverWindows >= 3) {
                        switchTo(nowMs, TransportMode.STEADY, "rescue_recovered")
                    } else {
                        current
                    }
                }
            }
        }

        private fun switchTo(nowMs: Long, next: TransportMode, reason: String): TransportMode {
            current = next
            lastReason = reason
            lastSwitchAtMs = nowMs
            fastWindows = 0
            slowCleanWindows = 0
            recoverWindows = 0
            return current
        }
    }
}
