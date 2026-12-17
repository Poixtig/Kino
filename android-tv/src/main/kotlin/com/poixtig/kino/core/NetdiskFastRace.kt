// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Tracks per-line netdisk resolution latency, failure cooldowns, and EWMA throughput health (P2-2)
 * so Kino prefers fast, high-throughput lines and demotes stalled or slow sources automatically.
 */
object NetdiskFastRace {

    private const val COOLDOWN_MS = 180_000L
    private const val LOW_THROUGHPUT_COOLDOWN_MS = 300_000L
    private const val STALE_MS = 1_800_000L

    private data class LineHealth(
        val avgLatencyMs: Long,
        val consecutiveFailures: Int,
        val lastFailureAtMs: Long,
        val lastUpdatedAtMs: Long,
        val ewmaBytesPerSec: Long = 0L,
        val stallCount: Int = 0,
        val lowThroughputUntilMs: Long = 0L,
    )

    private val healthMap = ConcurrentHashMap<String, LineHealth>()

    private fun key(siteKey: String?, flag: String?): String =
        "${siteKey.orEmpty()}::${flag.orEmpty()}"

    private fun pruneIfNeeded(now: Long) {
        if (healthMap.size <= 128) return
        val it = healthMap.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value.lastUpdatedAtMs > STALE_MS) {
                it.remove()
            }
        }
    }

    @JvmStatic
    fun recordResult(siteKey: String?, flag: String?, durationMs: Long, success: Boolean) {
        if (siteKey.isNullOrBlank() || flag.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        val k = key(siteKey, flag)
        val clampedMs = durationMs.coerceIn(10L, 30_000L)
        synchronized(healthMap) {
            val prev = healthMap[k]
            val updated =
                if (prev == null || now - prev.lastUpdatedAtMs > STALE_MS) {
                    LineHealth(
                        avgLatencyMs = if (success) clampedMs else 15_000L,
                        consecutiveFailures = if (success) 0 else 1,
                        lastFailureAtMs = if (success) 0L else now,
                        lastUpdatedAtMs = now,
                    )
                } else if (success) {
                    val ema = (prev.avgLatencyMs * 7L + clampedMs * 3L) / 10L
                    prev.copy(
                        avgLatencyMs = ema,
                        consecutiveFailures = 0,
                        lastFailureAtMs = 0L,
                        lastUpdatedAtMs = now,
                    )
                } else {
                    prev.copy(
                        avgLatencyMs = min(30_000L, prev.avgLatencyMs + 4_000L),
                        consecutiveFailures = prev.consecutiveFailures + 1,
                        lastFailureAtMs = now,
                        lastUpdatedAtMs = now,
                    )
                }
            healthMap[k] = updated
            pruneIfNeeded(now)
        }
    }

    /**
     * Records active streaming throughput for a netdisk line.
     * Enters a 5-minute low-throughput cooldown if EWMA drops below 0.8x media bitrate.
     */
    @JvmStatic
    @JvmOverloads
    fun recordThroughput(
        siteKey: String?,
        flag: String?,
        bytesPerSec: Long,
        bitrateBps: Long,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (siteKey.isNullOrBlank() || flag.isNullOrBlank() || bytesPerSec <= 0L) return
        val k = key(siteKey, flag)
        val targetBytesPerSec = max(256L * 1024L, bitrateBps / 8L)
        synchronized(healthMap) {
            val prev = healthMap[k]
            val prevEwma =
                if (prev == null || nowMs - prev.lastUpdatedAtMs > STALE_MS || prev.ewmaBytesPerSec <= 0L) {
                    bytesPerSec
                } else {
                    (prev.ewmaBytesPerSec * 7L + bytesPerSec * 3L) / 10L
                }
            val slow = prevEwma < (targetBytesPerSec * 8L) / 10L
            val lowUntil =
                if (slow) {
                    nowMs + LOW_THROUGHPUT_COOLDOWN_MS
                } else if (prevEwma >= targetBytesPerSec) {
                    0L
                } else {
                    prev?.lowThroughputUntilMs ?: 0L
                }
            val updated =
                (prev ?: LineHealth(1_000L, 0, 0L, nowMs)).copy(
                    ewmaBytesPerSec = prevEwma,
                    stallCount = if (prevEwma >= targetBytesPerSec) 0 else (prev?.stallCount ?: 0),
                    lowThroughputUntilMs = lowUntil,
                    lastUpdatedAtMs = nowMs,
                )
            healthMap[k] = updated
            pruneIfNeeded(nowMs)
        }
    }

    /**
     * Records a mid-playback stall on a netdisk line; 3+ stalls trigger a 5-minute cooldown.
     */
    @JvmStatic
    @JvmOverloads
    fun recordStall(siteKey: String?, flag: String?, nowMs: Long = System.currentTimeMillis()) {
        if (siteKey.isNullOrBlank() || flag.isNullOrBlank()) return
        val k = key(siteKey, flag)
        synchronized(healthMap) {
            val prev = healthMap[k]
            val stalls = (prev?.stallCount ?: 0) + 1
            val lowUntil =
                if (stalls >= 3) nowMs + LOW_THROUGHPUT_COOLDOWN_MS else (prev?.lowThroughputUntilMs ?: 0L)
            val updated =
                (prev ?: LineHealth(1_000L, 0, 0L, nowMs)).copy(
                    stallCount = stalls,
                    lowThroughputUntilMs = lowUntil,
                    lastUpdatedAtMs = nowMs,
                )
            healthMap[k] = updated
            pruneIfNeeded(nowMs)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun scoreLine(siteKey: String?, flag: String?, nowMs: Long = System.currentTimeMillis()): Long {
        val health = healthMap[key(siteKey, flag)] ?: return 1_000L
        if (nowMs - health.lastUpdatedAtMs > STALE_MS) return 1_000L
        val inFailCooldown =
            health.consecutiveFailures > 0 && (nowMs - health.lastFailureAtMs) < COOLDOWN_MS
        val failurePenalty = if (inFailCooldown) health.consecutiveFailures * 25_000L else 0L
        val lowThroughputPenalty = if (nowMs < health.lowThroughputUntilMs) 35_000L else 0L
        val throughputBonus =
            if (health.ewmaBytesPerSec > 0L) {
                min(600L, health.ewmaBytesPerSec / (64L * 1024L))
            } else {
                0L
            }
        return max(1L, health.avgLatencyMs + failurePenalty + lowThroughputPenalty - throughputBonus)
    }

    @JvmStatic
    @JvmOverloads
    fun isInCooldown(siteKey: String?, flag: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        val health = healthMap[key(siteKey, flag)] ?: return false
        val failCooldown =
            health.consecutiveFailures >= 2 && (nowMs - health.lastFailureAtMs) < COOLDOWN_MS
        val lowTpCooldown = nowMs < health.lowThroughputUntilMs
        return failCooldown || lowTpCooldown
    }

    @JvmStatic
    fun clear() {
        healthMap.clear()
    }
}
