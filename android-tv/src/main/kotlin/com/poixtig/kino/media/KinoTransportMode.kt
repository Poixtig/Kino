// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.util.ArrayDeque
import kotlin.math.max

/**
 * Three-mode adaptive netdisk transport state machine (P1-1 / P2-3):
 * - STEADY (S): 6 lanes x 512 KiB (balanced default)
 * - BURST  (B): 8 lanes x 1 MiB   (high-speed SVIP/CDN auto-sprint)
 * - RESCUE (R): 4 lanes x 256 KiB (slow/throttled link gentle mode + AheadPrefetcher)
 *
 * Supports user preference override (0=AUTO, 1=STEADY, 2=BURST).
 */
object KinoTransportMode {

    const val PREF_AUTO = 0
    const val PREF_STEADY = 1
    const val PREF_BURST = 2

    enum class TransportMode(
        val code: String,
        val lanes: Int,
        val sliceBytes: Int,
    ) {
        STEADY("S", 6, 512 * 1024),
        BURST("B", 8, 1024 * 1024),
        RESCUE("R", 4, 256 * 1024),
    }

    class RateEstimator @JvmOverloads constructor(
        private val windowMs: Long = 5_000L,
    ) {
        private val samples = ArrayDeque<Pair<Long, Long>>()

        @Synchronized
        fun sample(nowMs: Long, totalBytes: Long) {
            samples.addLast(nowMs to totalBytes)
            while (samples.size > 2 && nowMs - samples.peekFirst()!!.first > windowMs) {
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
                else -> TransportMode.STEADY
            }
        private var firstEvalAtMs: Long = 0L
        private var lastSwitchAtMs: Long = 0L
        private var fastWindows: Int = 0
        private var recoverWindows: Int = 0

        fun currentMode(): TransportMode = current

        @Synchronized
        fun evaluate(nowMs: Long, rateBytesPerSec: Long): TransportMode {
            if (prefMode == PREF_STEADY) {
                current = TransportMode.STEADY
                return current
            }
            if (prefMode == PREF_BURST) {
                current = TransportMode.BURST
                return current
            }
            if (rateBytesPerSec <= 0L) return current
            if (firstEvalAtMs == 0L) {
                firstEvalAtMs = nowMs
            }
            // Allow 10s cold-start ramp-up before triggering S->R downgrade on initial slow window
            val inStartupGrace = nowMs - firstEvalAtMs < 10_000L
            // Drop immediately into RESCUE if throughput falls below 0.8x media bitrate
            if (!inStartupGrace &&
                rateBytesPerSec < (bitrateBytesPerSec * 8L) / 10L &&
                current != TransportMode.RESCUE
            ) {
                return switchTo(nowMs, TransportMode.RESCUE)
            }
            if (lastSwitchAtMs > 0L && nowMs - lastSwitchAtMs < 30_000L) {
                return current
            }
            val next =
                when (current) {
                    TransportMode.BURST -> {
                        if (rateBytesPerSec < bitrateBytesPerSec * 2L) TransportMode.STEADY else current
                    }
                    TransportMode.STEADY -> {
                        if (rateBytesPerSec >= (bitrateBytesPerSec * 25L) / 10L) {
                            fastWindows++
                        } else {
                            fastWindows = 0
                        }
                        if (fastWindows >= 2) TransportMode.BURST else current
                    }
                    TransportMode.RESCUE -> {
                        if (rateBytesPerSec > bitrateBytesPerSec) {
                            recoverWindows++
                        } else {
                            recoverWindows = 0
                        }
                        if (recoverWindows >= 2) TransportMode.STEADY else current
                    }
                }
            return if (next != current) switchTo(nowMs, next) else current
        }

        private fun switchTo(nowMs: Long, next: TransportMode): TransportMode {
            current = next
            lastSwitchAtMs = nowMs
            fastWindows = 0
            recoverWindows = 0
            return current
        }
    }
}
