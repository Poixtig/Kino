// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.roundToInt

/**
 * Watch-history duration/progress badge formatting and stable diff fingerprint helpers
 * extracted from [TvHistoryPage].
 */
internal object KinoHistoryTextAndFormatSupport {

    @JvmStatic
    fun formatHistoryDuration(ms: Int): String {
        val sec = maxOf(0, ms / 1000)
        val h = sec / 3600
        val m = (sec / 60) % 60
        val s = sec % 60
        val sb = StringBuilder(8)
        if (h > 0) {
            sb.append(h).append(':')
        }
        if (m < 10) sb.append('0')
        sb.append(m).append(':')
        if (s < 10) sb.append('0')
        sb.append(s)
        return sb.toString()
    }

    @JvmStatic
    fun formatRemainingShort(remainingMs: Int): String {
        if (remainingMs < 60_000) return "即将看完"
        val totalMin = maxOf(1, (remainingMs / 60_000f).roundToInt())
        if (totalMin < 60) return "剩 $totalMin 分钟"
        val h = totalMin / 60
        val m = totalMin % 60
        return if (m > 0) "剩 $h 小时 $m 分" else "剩 $h 小时"
    }

    @JvmStatic
    fun historyProgressBadge(e: WatchHistory.Entry): String {
        if (e.complete()) return "已看完"
        if (e.duration > 0 && e.position > 0 && e.duration > e.position) {
            return formatRemainingShort(e.duration - e.position)
        }
        if (e.duration > 0) {
            val pct = (e.position * 100f / e.duration).roundToInt().coerceIn(1, 99)
            return "已看 $pct%"
        }
        if (e.position > 0) return "已看 ${formatHistoryDuration(e.position)}"
        return "刚刚观看"
    }

    @JvmStatic
    fun historyTimeSummary(e: WatchHistory.Entry): String {
        val ep = e.episode?.trim() ?: ""
        if (e.complete()) return if (ep.isEmpty()) "已看完" else "$ep · 已看完"
        if (e.duration > 0) {
            return "${formatHistoryDuration(e.position)} / ${formatHistoryDuration(e.duration)}"
        }
        if (e.position > 0) return "观看至 ${formatHistoryDuration(e.position)}"
        return if (ep.isEmpty()) "继续观看" else ep
    }

    @JvmStatic
    fun historyEntriesFingerprint(entries: List<WatchHistory.Entry>?): String {
        if (entries == null || entries.isEmpty()) return ""
        val sb = StringBuilder(entries.size * 128)
        sb.append(entries.size).append('\u0000')
        for (i in entries.indices) {
            val e = entries[i]
            if (e == null) {
                sb.append("null\u0000")
                continue
            }
            appendLengthPrefixed(sb, e.site)
            appendLengthPrefixed(sb, e.id)
            appendLengthPrefixed(sb, e.title)
            appendLengthPrefixed(sb, e.poster)
            appendLengthPrefixed(sb, e.line)
            appendLengthPrefixed(sb, e.episode)
            sb.append(e.index)
                .append('\u0000')
                .append(e.position)
                .append('\u0000')
                .append(e.duration)
                .append('\u0000')
                .append(e.updated)
                .append('\n')
        }
        return sb.toString()
    }

    private fun appendLengthPrefixed(sb: StringBuilder, value: String?) {
        if (value == null) {
            sb.append("0:")
            return
        }
        sb.append(value.length).append(':').append(value).append('\u0000')
    }
}
