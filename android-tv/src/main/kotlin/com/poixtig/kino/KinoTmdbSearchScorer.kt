// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * TMDB search candidate scoring, area/language affinity, and zero-substring CJK bigram
 * similarity extracted from [TvTmdbArtworkClient].
 */
internal object KinoTmdbSearchScorer {

    private val ISO_LANG_REGEX = Regex("[a-z]{2,3}")

    /**
     * CJK / alphanumeric 2-character shingle Dice similarity (0..100).
     * Packs each 2-char shingle into a 32-bit Int key to avoid per-shingle String allocations.
     */
    @JvmStatic
    fun cjkBigramSimilarity(a: String?, b: String?): Int {
        if (a == null || b == null) return 0
        val la = a.length
        val lb = b.length
        if (la < 2 || lb < 2) return 0
        val totalA = la - 1
        val counts = HashMap<Int, Int>(totalA * 2)
        for (i in 0 until totalA) {
            val key = (a[i].code shl 16) or a[i + 1].code
            counts[key] = (counts[key] ?: 0) + 1
        }
        val totalB = lb - 1
        var overlap = 0
        for (i in 0 until totalB) {
            val key = (b[i].code shl 16) or b[i + 1].code
            val prev = counts[key]
            if (prev != null && prev > 0) {
                overlap++
                counts[key] = prev - 1
            }
        }
        val bigramDice = ((200.0 * overlap) / (totalA + totalB)).roundToInt()
        if (la in 6..64 && lb in 6..64) {
            val dp = IntArray(lb + 1)
            for (i in 1..la) {
                var prevDiag = 0
                val ca = a[i - 1]
                for (j in 1..lb) {
                    val temp = dp[j]
                    if (ca == b[j - 1]) {
                        dp[j] = prevDiag + 1
                    } else if (dp[j - 1] > dp[j]) {
                        dp[j] = dp[j - 1]
                    }
                    prevDiag = temp
                }
            }
            val lcsRatio = ((200.0 * dp[lb]) / (la + lb)).roundToInt()
            if (lcsRatio >= 68 && lcsRatio > bigramDice) {
                return lcsRatio
            }
        }
        return bigramDice
    }

    @JvmStatic
    fun scoreAreaAndLanguageMatch(areaCode: String?, item: JSONObject?): Int {
        if (areaCode.isNullOrEmpty() || item == null) return 0
        val origLang = TvTmdbArtworkClient.safeIso(item.optString("original_language", ""))
        val countries = item.optJSONArray("origin_country")
        val hasCountryList = countries != null && countries.length() > 0
        var countryHit = false
        val greaterChinaWant = areaCode == "CN" || areaCode == "HK" || areaCode == "TW"
        var greaterChinaHit = false
        if (hasCountryList && countries != null) {
            for (c in 0 until countries.length()) {
                val cc = countries.optString(c, "").trim().uppercase(Locale.ROOT)
                if (cc == areaCode) {
                    countryHit = true
                    break
                }
                if (greaterChinaWant && (cc == "CN" || cc == "HK" || cc == "TW")) {
                    greaterChinaHit = true
                }
            }
        }
        if (countryHit) return 40
        if (greaterChinaHit) return 35
        val langMatch = when {
            areaCode == "JP" && origLang == "ja" -> true
            areaCode == "KR" && origLang == "ko" -> true
            greaterChinaWant && (origLang == "zh" || origLang == "cn") -> true
            (areaCode == "US" || areaCode == "GB" || areaCode == "CA" || areaCode == "AU") &&
                origLang == "en" -> true
            areaCode == "FR" && origLang == "fr" -> true
            areaCode == "DE" && origLang == "de" -> true
            areaCode == "TH" && origLang == "th" -> true
            areaCode == "IN" && (origLang == "hi" || origLang == "ta" || origLang == "te") -> true
            areaCode == "ES" && origLang == "es" -> true
            areaCode == "IT" && origLang == "it" -> true
            areaCode == "RU" && origLang == "ru" -> true
            else -> false
        }
        if (langMatch) return 35
        if (hasCountryList || origLang.isNotEmpty()) return -35
        return 0
    }

    @JvmStatic
    fun parseTmdbSearchBest(
        json: String?,
        targetTitle: String?,
        targetYear: String?,
        likelyTvSeries: Boolean,
        areaCode: String?,
        explicitKind: Int,
        longRunningHint: Boolean,
        animationPreference: Int,
        targetSeason: Int
    ): Array<String>? {
        if (json == null || !json.trim().startsWith("{")) return null
        return try {
            val root = JSONObject(json)
            val results = root.optJSONArray("results")
            if (results == null || results.length() == 0) return null
            val normTarget = ImmersivePoster.normalizeForStrictCompare(targetTitle)
            val normAlt = ImmersivePoster.normalizeForStrictCompare(
                ImmersivePoster.extractSequelPrefixBeforeSubtitle(targetTitle)
            )
            val strippedBase = TvTmdbArtworkClient.stripSeasonQualifier(targetTitle)
            val normBase = ImmersivePoster.normalizeForStrictCompare(strippedBase)
            val targetHead = TvTmdbArtworkClient.extractMainTitleHead(targetTitle)
            val targetHasCjk = TvTmdbArtworkClient.containsCjk(targetTitle)
            val targetIsSequel =
                TvTmdbArtworkClient.hasSequelOrSeasonQualifier(targetTitle) || targetSeason >= 2
            val wantYear = TvTmdbArtworkClient.parseYearInt(targetYear)

            var bestType = ""
            var bestId = ""
            var localizedTitle = ""
            var backdropLanguage = ""
            var bestScore = Int.MIN_VALUE

            val limit = minOf(12, results.length())
            for (i in 0 until limit) {
                val item = results.optJSONObject(i) ?: continue
                var mediaType = item.optString("media_type", "").trim()
                if (mediaType != "tv" && mediaType != "movie") {
                    mediaType = when {
                        item.has("first_air_date") || item.has("name") -> "tv"
                        item.has("release_date") || item.has("title") -> "movie"
                        else -> continue
                    }
                }
                val idNum = item.optLong("id", 0L)
                if (idNum <= 0L) continue
                if (explicitKind == TvTmdbArtworkClient.KIND_TV && mediaType != "tv") continue
                if (explicitKind == TvTmdbArtworkClient.KIND_MOVIE && mediaType != "movie") continue

                val isTv = mediaType == "tv"
                val name = if (isTv) item.optString("name", "") else item.optString("title", "")
                val origName =
                    if (isTv) item.optString("original_name", "") else item.optString("original_title", "")
                val normName = ImmersivePoster.normalizeForStrictCompare(name)
                val normOrig = ImmersivePoster.normalizeForStrictCompare(origName)
                val normNameBase = ImmersivePoster.normalizeForStrictCompare(
                    TvTmdbArtworkClient.stripSeasonQualifier(name)
                )
                val normOrigBase = ImmersivePoster.normalizeForStrictCompare(
                    TvTmdbArtworkClient.stripSeasonQualifier(origName)
                )
                val nameHead = TvTmdbArtworkClient.extractMainTitleHead(name)
                val distinctMainHeads =
                    targetHead.length >= 2 &&
                        nameHead.length >= 2 &&
                        targetHead != nameHead &&
                        !targetHead.contains(nameHead) &&
                        !nameHead.contains(targetHead) &&
                        cjkBigramSimilarity(targetHead, nameHead) < 40

                var score = 0
                var matchedViaBaseTitle = false
                if (normTarget.isNotEmpty() && (normTarget == normName || normTarget == normOrig)) {
                    score += 120
                } else if (normAlt.isNotEmpty() && (normAlt == normName || normAlt == normOrig)) {
                    score += 95
                } else if (targetHead.length >= 2 &&
                    targetHead != normTarget &&
                    (targetHead == normName || targetHead == normOrig || targetHead == normNameBase)
                ) {
                    score += 95
                    matchedViaBaseTitle = true
                } else if (normBase.isNotEmpty() &&
                    normBase != normTarget &&
                    (normBase == normName ||
                        normBase == normOrig ||
                        normBase == normNameBase ||
                        normBase == normOrigBase)
                ) {
                    score += 95
                    matchedViaBaseTitle = true
                } else if (normTarget.isNotEmpty() &&
                    ((normNameBase.length >= 2 && normTarget == normNameBase) ||
                        (normOrigBase.length >= 2 && normTarget == normOrigBase))
                ) {
                    score += 90
                    matchedViaBaseTitle = true
                } else if (normTarget.isNotEmpty() &&
                    normName.isNotEmpty() &&
                    (normName.contains(normTarget) || normTarget.contains(normName))
                ) {
                    val minLen = minOf(normTarget.length, normName.length)
                    val maxLen = maxOf(normTarget.length, normName.length)
                    val cleanPrefix = minLen >= 4 &&
                        (normName.startsWith(normTarget) || normTarget.startsWith(normName))
                    if (minLen < 4 || (minLen * 100 < maxLen * 65 && !cleanPrefix)) {
                        continue
                    }
                    score += if (cleanPrefix && minLen * 100 < maxLen * 65) 65 else 50
                    if (normBase.isNotEmpty() && normBase != normTarget && normBase == normName) {
                        matchedViaBaseTitle = true
                    }
                } else {
                    val sim = if (!distinctMainHeads && normTarget.length >= 5 && normName.length >= 5) {
                        maxOf(
                            cjkBigramSimilarity(normTarget, normName),
                            if (normBase.isNotEmpty() && normNameBase.length >= 5) {
                                cjkBigramSimilarity(normBase, normNameBase)
                            } else {
                                0
                            }
                        )
                    } else {
                        0
                    }
                    if (sim >= 62) {
                        score += if (sim >= 75) 85 else 70
                        matchedViaBaseTitle = normBase != normTarget
                    } else if (i == 0 &&
                        !distinctMainHeads &&
                        item.optString("backdrop_path", "").trim().isNotEmpty()
                    ) {
                        val candDate =
                            if (isTv) item.optString("first_air_date", "") else item.optString("release_date", "")
                        val candYear =
                            if (candDate.length >= 4) TvTmdbArtworkClient.parseYearInt(candDate.substring(0, 4)) else 0
                        val voteCount = item.optInt("vote_count", 0)
                        val typeAligned =
                            (explicitKind == TvTmdbArtworkClient.KIND_MOVIE && !isTv) ||
                                (explicitKind == TvTmdbArtworkClient.KIND_TV && isTv) ||
                                (explicitKind == TvTmdbArtworkClient.KIND_UNKNOWN &&
                                    ((likelyTvSeries && isTv) || (!likelyTvSeries && !isTv)))
                        val areaOk = scoreAreaAndLanguageMatch(areaCode, item) >= 0
                        val targetAllowsTv =
                            explicitKind != TvTmdbArtworkClient.KIND_MOVIE &&
                                (explicitKind == TvTmdbArtworkClient.KIND_TV || likelyTvSeries)
                        val longRunYearOk = isTv &&
                            targetAllowsTv &&
                            (longRunningHint || targetIsSequel) &&
                            wantYear > 0 &&
                            candYear > 0 &&
                            wantYear >= candYear &&
                            (longRunningHint || (wantYear - candYear) <= 10)
                        val yearVerified =
                            (wantYear > 0 && candYear > 0 && abs(wantYear - candYear) <= 1) ||
                                longRunYearOk ||
                                (wantYear == 0 && (results.length() == 1 || voteCount >= 40))
                        val nonCjkHit = results.length() <= 3 &&
                            targetHasCjk &&
                            !TvTmdbArtworkClient.containsCjk(name) &&
                            !TvTmdbArtworkClient.containsCjk(origName)
                        val wellKnownCjkAlias = typeAligned && areaOk && voteCount >= 40
                        if (!yearVerified || (!nonCjkHit && !wellKnownCjkAlias)) {
                            continue
                        }
                        score += 65
                    } else {
                        continue
                    }
                }

                val date =
                    if (isTv) item.optString("first_air_date", "") else item.optString("release_date", "")
                val itemYear =
                    if (date.length >= 4) TvTmdbArtworkClient.parseYearInt(date.substring(0, 4)) else 0
                if (wantYear > 0 && itemYear > 0) {
                    val diff = abs(wantYear - itemYear)
                    val targetIsMovie =
                        explicitKind == TvTmdbArtworkClient.KIND_MOVIE ||
                            (explicitKind == TvTmdbArtworkClient.KIND_UNKNOWN && !likelyTvSeries)
                    // Hard guard: a movie (or movie-vs-TV mismatch) cannot match a work 4+ years away
                    // (prevents 2026 "复仇者联盟5" matching 1999 cartoon "The Avengers: United They Stand").
                    if (targetIsMovie && diff >= 4) {
                        continue
                    }
                    if (!isTv && diff >= 5) {
                        continue
                    }
                    when {
                        isTv && targetIsSequel && itemYear > wantYear ->
                            score -= if (itemYear - wantYear >= 2) 95 else 55
                        diff == 0 -> score += 45
                        diff == 1 -> score += 20
                        isTv && !targetIsMovie && longRunningHint && wantYear > itemYear -> score += 20
                        isTv && !targetIsMovie && (targetIsSequel || matchedViaBaseTitle) &&
                            wantYear > itemYear && (wantYear - itemYear) <= 10 -> score += 25
                        itemYear > wantYear + 2 -> score -= 120
                        diff >= 5 -> score -= 120
                        diff >= 3 -> score -= 70
                    }
                }
                when (explicitKind) {
                    TvTmdbArtworkClient.KIND_MOVIE -> score += if (!isTv) 45 else -55
                    TvTmdbArtworkClient.KIND_TV -> score += if (isTv) 45 else -55
                    else -> {
                        if (likelyTvSeries && isTv) score += 18
                        else if (!likelyTvSeries && !isTv) score += 18
                    }
                }
                if (animationPreference != TvTmdbArtworkClient.ANIM_UNKNOWN) {
                    val genreIds = item.optJSONArray("genre_ids")
                    if (genreIds != null && genreIds.length() > 0) {
                        var hasAnimationGenre = false
                        for (g in 0 until genreIds.length()) {
                            if (genreIds.optInt(g, -1) == 16) {
                                hasAnimationGenre = true
                                break
                            }
                        }
                        if (animationPreference == TvTmdbArtworkClient.ANIM_PREFER) {
                            score += if (hasAnimationGenre) 60 else -70
                        } else if (animationPreference == TvTmdbArtworkClient.ANIM_AVOID) {
                            score += if (hasAnimationGenre) -90 else 15
                        }
                    }
                }
                score += scoreAreaAndLanguageMatch(areaCode, item)
                if (item.optString("backdrop_path", "").trim().isNotEmpty()) score += 10

                if (score > bestScore) {
                    bestScore = score
                    bestType = mediaType
                    bestId = idNum.toString()
                    localizedTitle = name
                    val originalLanguage = TvTmdbArtworkClient.safeIso(item.optString("original_language", ""))
                    backdropLanguage =
                        if (ISO_LANG_REGEX.matches(originalLanguage) &&
                            originalLanguage != "zh" &&
                            originalLanguage != "en" &&
                            originalLanguage != "cn"
                        ) {
                            originalLanguage
                        } else {
                            ""
                        }
                }
            }
            if (bestScore < 45 || bestId.isEmpty()) null
            else arrayOf(bestType, bestId, localizedTitle, backdropLanguage)
        } catch (_: Exception) {
            null
        }
    }
}
