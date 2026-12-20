// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * Anime skip JSON parsers (AniSkip REST & Anime-Skip GraphQL) extracted from
 * [TvCommunitySkipClient].
 */
internal object KinoAnimeSkipParserSupport {

    @JvmStatic
    fun parseAniSkipJson(
        body: String?,
        durationSec: Int,
        now: Long,
    ): TvCommunitySkipClient.SkipWindow? {
        if (body == null || !body.trim().startsWith("{")) return null
        try {
            val root = JSONObject(body)
            if (!root.optBoolean("found", false)) return null
            val results = root.optJSONArray("results")
            if (results == null || results.length() == 0) return null
            var introStartSec = 0
            var introEndSec = 0
            var outroLeadSec = 0
            var refDurSec = 0
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val type = item.optString("skipType", "").lowercase(Locale.ROOT)
                val interval = item.optJSONObject("interval") ?: continue
                val start = interval.optDouble("startTime", 0.0).roundToInt()
                val end = interval.optDouble("endTime", 0.0).roundToInt()
                val itemEpLen = item.optDouble("episodeLength", 0.0).roundToInt()
                if (itemEpLen > 60 && refDurSec <= 0) refDurSec = itemEpLen
                val epLen = if (itemEpLen > 120) itemEpLen else durationSec
                if ((type == "op" || type == "mixed-op") &&
                    end > start + 5 &&
                    end <= 900 &&
                    (durationSec <= 60 || end < durationSec - 60)
                ) {
                    if (introEndSec == 0) {
                        introStartSec = maxOf(0, start)
                        introEndSec = end
                    }
                } else if ((type == "ed" || type == "mixed-ed") &&
                    epLen > 120 &&
                    start > epLen / 2 &&
                    start < epLen
                ) {
                    val lead = epLen - start
                    if (lead in 15..360 && outroLeadSec == 0) {
                        outroLeadSec = lead
                    }
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                val conf =
                    TvCommunitySkipClient.evaluateDurationConfidence(
                        durationSec,
                        refDurSec,
                        false,
                        false,
                    )
                if (conf == TvCommunitySkipClient.CONFIDENCE_REJECTED) {
                    return TvCommunitySkipClient.SkipWindow(
                        0,
                        0,
                        0,
                        "AniSkip",
                        now,
                        TvCommunitySkipClient.CONFIDENCE_REJECTED,
                        refDurSec,
                        false,
                        true,
                        "",
                    )
                }
                return TvCommunitySkipClient.SkipWindow(
                    introStartSec,
                    introEndSec,
                    outroLeadSec,
                    "AniSkip",
                    now,
                    conf,
                    refDurSec,
                    false,
                    false,
                    "",
                )
            }
        } catch (_: Throwable) {
        }
        return null
    }

    @JvmStatic
    fun parseAnimeSkipEpisodesJson(
        body: String?,
        absEpisode: Int,
        seasonEpisode: Int,
        durationSec: Int,
        now: Long,
    ): TvCommunitySkipClient.SkipWindow? {
        if (body == null || !body.trim().startsWith("{")) return null
        try {
            val data = JSONObject(body).optJSONObject("data")
            val eps = data?.optJSONArray("findEpisodesByShowId")
            if (eps == null || eps.length() == 0) return null
            var matched: JSONObject? = null
            for (i in 0 until eps.length()) {
                val ep = eps.optJSONObject(i) ?: continue
                val absN = parseIntSafe(ep.optString("absoluteNumber", ""))
                val num = parseIntSafe(ep.optString("number", ""))
                if ((absN > 0 && absN == absEpisode) || (num > 0 && num == absEpisode)) {
                    matched = ep
                    break
                }
                if (matched == null && seasonEpisode > 0 && num == seasonEpisode) {
                    matched = ep
                }
            }
            if (matched == null) return null
            val ts = matched.optJSONArray("timestamps")
            if (ts == null || ts.length() == 0) return null
            var introStartSec = 0
            var introEndSec = 0
            var outroLeadSec = 0
            for (i in 0 until ts.length()) {
                val t = ts.optJSONObject(i) ?: continue
                val typeObj = t.optJSONObject("type")
                val typeName = typeObj?.optString("name", "")?.lowercase(Locale.ROOT) ?: ""
                val at = t.optDouble("at", -1.0).roundToInt()
                if (at < 0) continue
                val nextAt =
                    if (i + 1 < ts.length() && ts.optJSONObject(i + 1) != null) {
                        ts.optJSONObject(i + 1).optDouble("at", -1.0).roundToInt()
                    } else {
                        durationSec
                    }
                val isIntro = typeName.contains("intro") || typeName.contains("opening")
                val isOutro =
                    typeName.contains("credits") ||
                        typeName.contains("ending") ||
                        typeName.contains("outro")
                if (isIntro &&
                    introEndSec == 0 &&
                    nextAt > at + 15 &&
                    nextAt <= 900 &&
                    (durationSec <= 60 || nextAt < durationSec - 60)
                ) {
                    introStartSec = at
                    introEndSec = nextAt
                } else if (isOutro &&
                    outroLeadSec == 0 &&
                    durationSec > 180 &&
                    at > durationSec / 2 &&
                    at < durationSec - 5
                ) {
                    val lead = durationSec - at
                    if (lead in 15..360) {
                        outroLeadSec = lead
                    }
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                return TvCommunitySkipClient.SkipWindow(
                    introStartSec,
                    introEndSec,
                    outroLeadSec,
                    "Anime-Skip",
                    now,
                    TvCommunitySkipClient.CONFIDENCE_HIGH,
                    0,
                    false,
                    false,
                    "",
                )
            }
        } catch (_: Throwable) {
        }
        return null
    }

    @JvmStatic
    fun parseIntSafe(raw: String?): Int {
        if (raw == null) return 0
        val t = raw.trim()
        if (t.isEmpty()) return 0
        return try {
            t.toDouble().roundToInt()
        } catch (_: Throwable) {
            0
        }
    }
}
