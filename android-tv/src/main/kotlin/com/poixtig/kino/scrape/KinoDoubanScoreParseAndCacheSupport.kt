// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.scrape

import com.poixtig.kino.*

import com.poixtig.kino.DoubanScoreRepository.CacheEntry
import org.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

internal object KinoDoubanScoreParseAndCacheSupport {
    private val YEAR_PATTERN: Pattern = Pattern.compile("(19[4-9]\\d|20[0-3]\\d)")
    private val INLINE_SCORE_PATTERN: Pattern =
        Pattern.compile("(?:豆瓣(?:评分)?|评分|Douban)\\s*[:：]?\\s*([2-9]\\.\\d)")

    @JvmStatic
    fun normalizeLookupKey(rawTitle: String?, rawYear: String?): String {
        val clean = TvSeriesScraper.cleanWorkTitle(rawTitle ?: "")
        val core = TvSeriesScraper.normalizeCoreKey(clean)
        if (core.isEmpty()) return ""
        var year = extractYear(rawYear)
        if (year.isEmpty()) year = extractYear(rawTitle)
        return if (year.isEmpty()) core else "$core#$year"
    }

    @JvmStatic
    fun extractYear(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val m = YEAR_PATTERN.matcher(raw)
        return if (m.find()) m.group(1) ?: "" else ""
    }

    @JvmStatic
    fun extractImmediateScore(v: Cms.Video?): Double {
        if (v == null) return 0.0
        val direct = Cms.parseValidDoubanScore(v.doubanScore)
        if (direct >= 2.0) return direct
        val blob = "${v.remarks ?: ""} ${v.description ?: ""}"
        val m = INLINE_SCORE_PATTERN.matcher(blob)
        if (m.find()) {
            val parsed = Cms.parseValidDoubanScore(m.group(1))
            if (parsed >= 2.0) return parsed
        }
        return 0.0
    }

    @JvmStatic
    fun formatBadgeText(score: Double): String {
        if (score < 2.0 || score > 9.9) return ""
        return String.format(Locale.US, "豆 %.1f", score)
    }

    @JvmStatic
    fun shouldDeliverToWaiter(
        activityFinishing: Boolean,
        privateMode: Boolean,
        currentActivityGeneration: Int,
        waiterActivityGeneration: Int,
        waiterBindToken: Int,
        scopeCancelled: Boolean,
        viewAttached: Boolean,
        viewLookupKey: Any?,
        expectedKey: String?,
        viewBindToken: Any?,
    ): Boolean {
        if (activityFinishing || privateMode) return false
        if (currentActivityGeneration != waiterActivityGeneration) return false
        if (scopeCancelled) return false
        if (!viewAttached) return false
        if (expectedKey == null || expectedKey != viewLookupKey) return false
        return viewBindToken is Int && viewBindToken == waiterBindToken
    }

    @JvmStatic
    fun parseRexxarSearchBestScore(
        jsonBody: String?,
        targetCore: String?,
        year: String?,
    ): Double {
        if (jsonBody == null ||
            jsonBody.trim().isEmpty() ||
            targetCore.isNullOrEmpty()
        ) {
            return 0.0
        }
        return try {
            val root = JSONObject(jsonBody)
            val subjects = root.optJSONObject("subjects")
            val items = subjects?.optJSONArray("items") ?: root.optJSONArray("items") ?: return 0.0
            var bestScore = 0.0
            var bestRank = -1
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                val target = entry.optJSONObject("target") ?: entry
                val title = target.optString("title", "")
                val rating = target.optJSONObject("rating")
                val value = rating?.optDouble("value", 0.0) ?: 0.0
                if (value < 2.0 || value > 9.9) continue
                val candCore = TvSeriesScraper.normalizeCoreKey(title)
                if (candCore.isEmpty()) continue
                var rank =
                    when {
                        candCore == targetCore -> 100
                        candCore.contains(targetCore) || targetCore.contains(candCore) -> {
                            val minLen = minOf(candCore.length, targetCore.length)
                            val maxLen = maxOf(candCore.length, targetCore.length)
                            if (minLen * 2 < maxLen) continue
                            68 - minOf(30, (maxLen - minLen) * 4)
                        }
                        else -> continue
                    }
                val candYear =
                    extractYear(target.optString("year", target.optString("card_subtitle", "")))
                if (!year.isNullOrEmpty() && candYear.isNotEmpty()) {
                    rank += if (year == candYear) 25 else -25
                }
                if (rank > bestRank) {
                    bestRank = rank
                    bestScore = value
                }
            }
            if (bestRank >= 60) bestScore else 0.0
        } catch (_: Exception) {
            0.0
        }
    }

    @JvmStatic
    fun parseCacheJsonInto(raw: String?, target: MutableMap<String, CacheEntry>?) {
        if (raw == null || raw.trim().isEmpty() || target == null) return
        try {
            val obj = JSONObject(raw)
            val now = System.currentTimeMillis()
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val e = obj.optJSONObject(k) ?: continue
                val sc = e.optDouble("s", 0.0)
                val ts = e.optLong("t", 0L)
                val entry = CacheEntry(sc, ts)
                if (!entry.isExpired(now)) {
                    target[k] = entry
                }
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun serializeCacheJson(source: Map<String, CacheEntry>?): String {
        val root = JSONObject()
        if (source != null) {
            val now = System.currentTimeMillis()
            for ((key, ce) in source) {
                if (ce == null || ce.isExpired(now)) continue
                try {
                    root.put(key, JSONObject().put("s", ce.score).put("t", ce.updatedAtMs))
                } catch (_: Exception) {
                }
            }
        }
        return root.toString()
    }
}
