// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Unified stall detection, decoder startup watchdog, chunk retry backoff,
 * and session recovery escalation policy for MoviePlayer and PlaybackController.
 */
object KinoStallRecoveryPolicy {

    const val MAX_CHUNK_RETRIES = 3
    const val DECODER_STARTUP_MIN_BUFFERED_MS = 3_000L
    const val DECODER_STARTUP_STALL_THRESHOLD_MS = 15_000L
    const val DECODER_STARTUP_POLL_INTERVAL_MS = 2_000L

    private val chunkRetryBackoffMs = longArrayOf(250L, 600L, 1_200L)
    private const val MAX_TRACKED_SESSIONS = 32

    private data class RecoveryRecord(
        val attempts: Int,
        val lastAttemptMs: Long,
        val lastReason: String,
    )

    private val sessionRecoveries = ConcurrentHashMap<Int, RecoveryRecord>()

    @JvmStatic
    fun resolveOpenMaxRetries(
        position: Long,
        playbackStarted: Boolean,
        isSocketTimeout: Boolean,
    ): Int {
        if (!playbackStarted && position == 0L) {
            return if (isSocketTimeout) 0 else 1
        }
        return MAX_CHUNK_RETRIES
    }

    @JvmStatic
    fun computeChunkRetryBackoffMs(attempt: Int): Long {
        val idx = max(0, min(chunkRetryBackoffMs.size - 1, attempt))
        return chunkRetryBackoffMs[idx]
    }

    @JvmStatic
    fun isRetryableHttpCode(code: Int): Boolean {
        return code == 408 || code == 429 || (code in 500..599)
    }

    @JvmStatic
    fun shouldResetDecoderStall(
        eligible: Boolean,
        loading: Boolean,
        bufferedMs: Long,
    ): Boolean {
        return !eligible || loading || bufferedMs < DECODER_STARTUP_MIN_BUFFERED_MS
    }

    @JvmStatic
    fun isDecoderStartupStalled(nowMs: Long, stalledSinceMs: Long): Boolean {
        return stalledSinceMs >= 0L && (nowMs - stalledSinceMs) >= DECODER_STARTUP_STALL_THRESHOLD_MS
    }

    @JvmStatic
    fun recordRecoveryAttempt(sessionId: Int, reason: String?): Int {
        val now = SystemClock.elapsedRealtime()
        val prev = sessionRecoveries[sessionId]
        val nextCount = (prev?.attempts ?: 0) + 1
        sessionRecoveries[sessionId] =
            RecoveryRecord(
                attempts = nextCount,
                lastAttemptMs = now,
                lastReason = reason?.trim()?.take(80) ?: "",
            )
        if (sessionRecoveries.size > MAX_TRACKED_SESSIONS) {
            val cutoff = now - 600_000L
            val it = sessionRecoveries.entries.iterator()
            while (it.hasNext()) {
                if (it.next().value.lastAttemptMs < cutoff) {
                    it.remove()
                }
            }
        }
        return nextCount
    }

    @JvmStatic
    fun recoveryCount(sessionId: Int): Int {
        return sessionRecoveries[sessionId]?.attempts ?: 0
    }

    @JvmStatic
    fun clearSession(sessionId: Int) {
        sessionRecoveries.remove(sessionId)
    }

    @JvmStatic
    fun clearAll() {
        sessionRecoveries.clear()
    }
}
