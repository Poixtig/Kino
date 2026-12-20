// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale

internal object KinoTvCachePolicySupport {
    private const val THREE_DAYS_MS = 3L * 24L * 60L * 60L * 1000L
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L

    @JvmStatic
    fun normalizeAutoMode(mode: Int): Int {
        for (v in TvCacheManager.AUTO_MODE_VALUES) {
            if (v == mode) return mode
        }
        return TvCacheManager.DEFAULT_AUTO_MODE
    }

    @JvmStatic
    fun normalizeLimitMb(mb: Int): Int = when {
        mb <= 0 -> 0
        mb < 32 -> 64
        mb > 4096 -> 4096
        else -> mb
    }

    @JvmStatic
    fun autoModeLabel(mode: Int): String {
        val m = normalizeAutoMode(mode)
        val vals = TvCacheManager.AUTO_MODE_VALUES
        val labels = TvCacheManager.AUTO_MODE_LABELS
        for (i in vals.indices) {
            if (vals[i] == m) return labels[i]
        }
        return labels[1]
    }

    @JvmStatic
    fun limitLabel(limitMb: Int): String {
        val lim = normalizeLimitMb(limitMb)
        return if (lim <= 0) "不限容量" else "$lim MB"
    }

    @JvmStatic
    fun formatBytes(bytes: Long): String {
        val safe = maxOf(0L, bytes)
        if (safe < 1024L) return "$safe B"
        if (safe < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", safe / 1024.0)
        }
        if (safe < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
        }
        return String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
    }

    @JvmStatic
    fun formatSummaryText(totalBytes: Long, mode: Int, limitMb: Int): String {
        val cap = if (limitMb > 0) " / 上限 $limitMb MB" else " / 不限容量"
        return "已用 ${formatBytes(totalBytes)}$cap · ${autoModeLabel(mode)}"
    }

    @JvmStatic
    fun isProtectedCacheEntryName(name: String?): Boolean {
        if (name.isNullOrEmpty()) return true
        val lower = name.lowercase(Locale.ROOT)
        return lower.startsWith("startup_boot_guard") ||
            lower.startsWith("boot_guard") ||
            lower.startsWith("crash_") ||
            lower == "code_cache"
    }

    @JvmStatic
    fun shouldRunScheduledAutoClean(mode: Int, lastCleanMs: Long, nowMs: Long): Boolean {
        return when (normalizeAutoMode(mode)) {
            TvCacheManager.AUTO_ON_START -> true
            TvCacheManager.AUTO_EVERY_3_DAYS -> lastCleanMs <= 0L || (nowMs - lastCleanMs) >= THREE_DAYS_MS
            TvCacheManager.AUTO_EVERY_7_DAYS -> lastCleanMs <= 0L || (nowMs - lastCleanMs) >= SEVEN_DAYS_MS
            else -> false
        }
    }
}
