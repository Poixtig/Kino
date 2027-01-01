// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.TvMdbListClient.AnchorMeta
import com.poixtig.kino.TvMdbListClient.RatingsResult
import org.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.roundToInt

internal object KinoMdbListMatchAndParseSupport {
    private val COUNTRY_SPLIT_PAT: Pattern = Pattern.compile("[/、,，\\s·]+")

    private fun containsCjk(s: String?): Boolean {
        if (s == null) return false
        for (i in s.indices) {
            val ch = s[i]
            if (ch in '\u4E00'..'\u9FFF' ||
                ch in '\u3400'..'\u4DBF' ||
                ch in '\u3040'..'\u30FF' ||
                ch in '\uAC00'..'\uD7AF'
            ) {
                return true
            }
        }
        return false
    }

    private fun normalizeRegionCode(raw: String?): String {
        if (raw == null || raw.trim().isEmpty()) return ""
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s.contains("中国大陆") || s.contains("内地") || s == "cn" || s.contains("china")) return "CN"
        if (s.contains("中国香港") || s.contains("香港") || s == "hk" || s.contains("hong kong")) return "HK"
        if (s.contains("中国台湾") || s.contains("台湾") || s == "tw" || s.contains("taiwan")) return "TW"
        if (s.contains("美国") || s == "us" || s == "usa" || s.contains("united states")) return "US"
        if (s.contains("日本") || s == "jp" || s.contains("japan")) return "JP"
        if (s.contains("韩国") || s == "kr" || s.contains("korea")) return "KR"
        if (s.contains("英国") || s == "gb" || s == "uk" || s.contains("united kingdom")) return "GB"
        if (s.contains("法国") || s == "fr" || s.contains("france")) return "FR"
        if (s.contains("德国") || s == "de" || s.contains("germany")) return "DE"
        if (s.contains("泰国") || s == "th" || s.contains("thailand")) return "TH"
        if (s.contains("印度") || s == "in" || s.contains("india")) return "IN"
        return ""
    }

    private fun isRegionCompatible(anchorCountries: String?, candCountry: String?): Boolean {
        if (anchorCountries == null || anchorCountries.trim().isEmpty()) return true
        if (candCountry == null || candCountry.trim().isEmpty()) return true
        val candCode = normalizeRegionCode(candCountry)
        if (candCode.isEmpty()) return true
        val parts = COUNTRY_SPLIT_PAT.split(anchorCountries)
        var anyKnown = false
        for (part in parts) {
            val code = normalizeRegionCode(part)
            if (code.isEmpty()) continue
            anyKnown = true
            if (code == candCode) return true
            val anchorGreaterChina = code == "CN" || code == "HK" || code == "TW"
            val candGreaterChina = candCode == "CN" || candCode == "HK" || candCode == "TW"
            if (anchorGreaterChina && candGreaterChina) return true
        }
        return !anyKnown
    }

    @JvmStatic
    fun isAnchoredCandidateMatch(
        wantTitle: String?,
        wantYear: String?,
        wantTv: Boolean,
        anchor: AnchorMeta?,
        candTitle: String?,
        candYear: Int,
        candType: String?,
        candCountry: String?,
    ): Boolean {
        if (wantTitle == null || candTitle == null) return false
        val normWant = ImmersivePoster.normalizeForStrictCompare(wantTitle)
        val normCand = ImmersivePoster.normalizeForStrictCompare(candTitle)
        if (normWant.isEmpty() || normCand.isEmpty()) return false
        if (!candType.isNullOrBlank()) {
            val ct = candType.trim().lowercase(Locale.ROOT)
            val candIsTv = ct == "show" || ct == "tv" || ct == "series"
            val candIsMovie = ct == "movie" || ct == "film"
            if (wantTv && candIsMovie) return false
            if (!wantTv && candIsTv) return false
        }
        val wantYearInt =
            if (wantYear != null && wantYear.length >= 4) {
                wantYear.substring(0, 4).toIntOrNull() ?: 0
            } else {
                0
            }
        if (wantYearInt > 1900 && candYear > 1900 && abs(wantYearInt - candYear) > 1) {
            return false
        }
        if (anchor != null && !isRegionCompatible(anchor.countries, candCountry)) {
            return false
        }
        if (normWant == normCand) return true
        val wantBase =
            ImmersivePoster.normalizeForStrictCompare(
                TvTmdbArtworkClient.stripSeasonQualifier(wantTitle),
            )
        val candBase =
            ImmersivePoster.normalizeForStrictCompare(
                TvTmdbArtworkClient.stripSeasonQualifier(candTitle),
            )
        if (wantBase.length >= 2 && wantBase == candBase) return true
        if (anchor != null && anchor.originalTitle.isNotEmpty()) {
            val normOrig = ImmersivePoster.normalizeForStrictCompare(anchor.originalTitle)
            val normOrigBase =
                ImmersivePoster.normalizeForStrictCompare(
                    TvTmdbArtworkClient.stripSeasonQualifier(anchor.originalTitle),
                )
            if (normOrig.isNotEmpty() &&
                (normOrig == normCand || (normOrigBase.isNotEmpty() && normOrigBase == candBase))
            ) {
                return true
            }
        }
        if (containsCjk(wantTitle) &&
            !containsCjk(candTitle) &&
            wantYearInt > 1900 &&
            candYear > 1900 &&
            abs(wantYearInt - candYear) <= 1 &&
            anchor != null &&
            anchor.countries.isNotEmpty() &&
            isRegionCompatible(anchor.countries, candCountry)
        ) {
            return true
        }
        return false
    }

    @JvmStatic
    fun parseRatings(root: JSONObject, now: Long): RatingsResult {
        var imdb = 0.0
        var tmdb = 0.0
        var rtTomato = -1
        var rtPopcorn = -1
        var metacritic = -1
        val ratings = root.optJSONArray("ratings")
        if (ratings != null) {
            for (i in 0 until ratings.length()) {
                val r = ratings.optJSONObject(i) ?: continue
                val src = r.optString("source", "").lowercase(Locale.ROOT)
                val value = r.optDouble("value", -1.0)
                val score = r.optInt("score", -1)
                when (src) {
                    "imdb" -> if (value in 1.0..10.0) imdb = value
                    "tmdb" -> {
                        if (value in 1.0..10.0) tmdb = value
                        else if (score in 10..100) tmdb = score / 10.0
                    }
                    "tomatoes" -> {
                        val pct = if (value in 1.0..100.0) value.roundToInt() else score
                        if (pct in 1..100) rtTomato = pct
                    }
                    "tomatoesaudience", "popcorn" -> {
                        val pct = if (value in 1.0..100.0) value.roundToInt() else score
                        if (pct in 1..100) rtPopcorn = pct
                    }
                    "metacritic" -> {
                        val mc = if (value in 1.0..100.0) value.roundToInt() else score
                        if (mc in 1..100) metacritic = mc
                    }
                }
            }
        }
        val cert = TvTmdbArtworkClient.sanitizeContentRating(root.optString("certification", ""))
        return RatingsResult(imdb, tmdb, rtTomato, rtPopcorn, metacritic, now, cert)
    }
}
