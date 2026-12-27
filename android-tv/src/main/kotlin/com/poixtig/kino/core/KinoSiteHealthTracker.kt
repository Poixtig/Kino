// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Lock-free per-site health, EMA latency, and soft circuit-breaker tracker.
 * Used by KinoSourceRuntime and Cms HTTP calls to identify slow or failing sources
 * and apply tighter fail-fast timeouts during temporary degradation.
 */
object KinoSiteHealthTracker {

    private const val DEGRADE_FAILURE_THRESHOLD = 2
    private const val DEGRADE_COOLDOWN_MS = 90_000L
    private const val MAX_DEGRADE_COOLDOWN_MS = 600_000L
    private const val MAX_TRACKED_SITES = 128

    private data class SiteMetrics(
        val emaLatencyMs: Long,
        val successCount: Int,
        val consecutiveFailures: Int,
        val degradedUntilMs: Long,
        val lastUpdatedMs: Long,
        val lastError: String,
    )

    private val metrics = ConcurrentHashMap<String, SiteMetrics>()

    @JvmStatic
    fun recordSuccess(siteKey: String?, elapsedMs: Long) {
        val key = normalizeKey(siteKey) ?: return
        val clampedMs = max(1L, min(elapsedMs, 60_000L))
        val now = SystemClock.elapsedRealtime()
        val prev = metrics[key]
        val nextEma =
            if (prev == null || prev.emaLatencyMs <= 0L) {
                clampedMs
            } else {
                ((prev.emaLatencyMs * 7L) + (clampedMs * 3L)) / 10L
            }
        metrics[key] =
            SiteMetrics(
                emaLatencyMs = nextEma,
                successCount = (prev?.successCount ?: 0) + 1,
                consecutiveFailures = 0,
                degradedUntilMs = 0L,
                lastUpdatedMs = now,
                lastError = "",
            )
        trimIfNeeded(now)
    }

    @JvmStatic
    fun recordFailure(siteKey: String?, reason: String?) {
        val key = normalizeKey(siteKey) ?: return
        val now = SystemClock.elapsedRealtime()
        val cleanReason = reason?.trim()?.take(120) ?: ""
        val prev = metrics[key]
        val failures = (prev?.consecutiveFailures ?: 0) + 1
        val degradedUntil =
            if (failures >= DEGRADE_FAILURE_THRESHOLD) {
                val shift = min(3, failures - DEGRADE_FAILURE_THRESHOLD)
                val cooldown = min(MAX_DEGRADE_COOLDOWN_MS, DEGRADE_COOLDOWN_MS shl shift)
                now + cooldown
            } else {
                prev?.degradedUntilMs ?: 0L
            }
        metrics[key] =
            SiteMetrics(
                emaLatencyMs = prev?.emaLatencyMs ?: -1L,
                successCount = prev?.successCount ?: 0,
                consecutiveFailures = failures,
                degradedUntilMs = degradedUntil,
                lastUpdatedMs = now,
                lastError = cleanReason,
            )
        trimIfNeeded(now)
    }

    @JvmStatic
    fun isDegraded(siteKey: String?): Boolean {
        val key = normalizeKey(siteKey) ?: return false
        val entry = metrics[key] ?: return false
        return entry.degradedUntilMs > SystemClock.elapsedRealtime()
    }

    @JvmStatic
    fun averageLatencyMs(siteKey: String?): Long {
        val key = normalizeKey(siteKey) ?: return -1L
        return metrics[key]?.emaLatencyMs ?: -1L
    }

    @JvmStatic
    fun recommendedTimeoutMs(siteKey: String?, defaultMs: Long): Long {
        val safeDefault = max(1_500L, defaultMs)
        if (!isDegraded(siteKey)) return safeDefault
        return min(safeDefault, 3_500L)
    }

    @JvmStatic
    fun clear() {
        metrics.clear()
    }

    private fun normalizeKey(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw.trim()
    }

    private fun trimIfNeeded(now: Long) {
        if (metrics.size <= MAX_TRACKED_SITES) return
        val expiryCutoff = now - 600_000L
        val it = metrics.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (entry.value.lastUpdatedMs < expiryCutoff) {
                it.remove()
            }
        }
        if (metrics.size > MAX_TRACKED_SITES) {
            val oldest = metrics.entries
                .sortedBy { it.value.lastUpdatedMs }
                .take(max(16, metrics.size - MAX_TRACKED_SITES + 16))
            for (e in oldest) {
                metrics.remove(e.key, e.value)
            }
        }
    }
}
