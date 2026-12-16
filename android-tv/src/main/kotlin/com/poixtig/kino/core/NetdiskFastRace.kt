// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * Tracks per-line netdisk resolution latency and failure cooldowns so Kino prefers
 * fast, healthy lines and demotes stalled or broken sources automatically.
 */
object NetdiskFastRace {

    private const val COOLDOWN_MS = 180_000L
    private const val STALE_MS = 1_800_000L

    private data class LineHealth(
        val avgLatencyMs: Long,
        val consecutiveFailures: Int,
        val lastFailureAtMs: Long,
        val lastUpdatedAtMs: Long,
    )

    private val healthMap = ConcurrentHashMap<String, LineHealth>()

    private fun key(siteKey: String?, flag: String?): String =
        "${siteKey.orEmpty()}::${flag.orEmpty()}"

    @JvmStatic
    fun recordResult(siteKey: String?, flag: String?, durationMs: Long, success: Boolean) {
        if (siteKey.isNullOrBlank() || flag.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        val k = key(siteKey, flag)
        val clampedMs = durationMs.coerceIn(10L, 30_000L)
        healthMap.compute(k) { _, prev ->
            if (prev == null || now - prev.lastUpdatedAtMs > STALE_MS) {
                LineHealth(
                    avgLatencyMs = if (success) clampedMs else 15_000L,
                    consecutiveFailures = if (success) 0 else 1,
                    lastFailureAtMs = if (success) 0L else now,
                    lastUpdatedAtMs = now,
                )
            } else if (success) {
                val ema = (prev.avgLatencyMs * 7L + clampedMs * 3L) / 10L
                LineHealth(
                    avgLatencyMs = ema,
                    consecutiveFailures = 0,
                    lastFailureAtMs = 0L,
                    lastUpdatedAtMs = now,
                )
            } else {
                LineHealth(
                    avgLatencyMs = min(30_000L, prev.avgLatencyMs + 4_000L),
                    consecutiveFailures = prev.consecutiveFailures + 1,
                    lastFailureAtMs = now,
                    lastUpdatedAtMs = now,
                )
            }
        }
        if (healthMap.size > 128) {
            healthMap.entries.removeIf { now - it.value.lastUpdatedAtMs > STALE_MS }
        }
    }

    @JvmStatic
    fun scoreLine(siteKey: String?, flag: String?): Long {
        val health = healthMap[key(siteKey, flag)] ?: return 1_000L
        val now = System.currentTimeMillis()
        if (now - health.lastUpdatedAtMs > STALE_MS) return 1_000L
        val inCooldown =
            health.consecutiveFailures > 0 && (now - health.lastFailureAtMs) < COOLDOWN_MS
        val failurePenalty = if (inCooldown) health.consecutiveFailures * 25_000L else 0L
        return health.avgLatencyMs + failurePenalty
    }

    @JvmStatic
    fun isInCooldown(siteKey: String?, flag: String?): Boolean {
        val health = healthMap[key(siteKey, flag)] ?: return false
        return health.consecutiveFailures >= 2 &&
            (System.currentTimeMillis() - health.lastFailureAtMs) < COOLDOWN_MS
    }
}
