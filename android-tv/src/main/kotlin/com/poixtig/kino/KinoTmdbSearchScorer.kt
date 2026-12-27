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
    private val SEQUEL_NUM_REGEX = Regex("(?:第\\s*(1[0-9]|[2-9]|十[一二三四五六七八九]?|[二三四五六七八九])\\s*[部集]|part\\s*(1[0-9]|[2-9]|ii|iii|iv|v|vi|vii|viii|ix|x)|(?<![0-9])(1[0-9]|[2-9])|([ⅡⅢⅣⅤⅥⅦⅧⅨⅩ])|(?:\\s|[:：·\\-])(ii|iii|iv|vi|vii|viii|ix|x))\\s*$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_CN_PART = Regex("第(1[0-9]|[2-9]|十[一二三四五六七八九]?|[二三四五六七八九])部$")
    private val RX_SEQ_PART_NUM = Regex("part(1[0-9]|[2-9])$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_VIII = Regex("(?:part)?viii$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_VII = Regex("(?:part)?vii$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_III = Regex("(?:part)?iii$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_II = Regex("(?:part)?ii$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_IV = Regex("(?:part)?iv$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_VI = Regex("(?:part)?vi$", RegexOption.IGNORE_CASE)
    private val RX_SEQ_IX = Regex("(?:part)?ix$", RegexOption.IGNORE_CASE)

    private fun parseSequelToken(tok: String): Int = when (tok.uppercase(Locale.ROOT)) {
        "2", "二", "Ⅱ", "II" -> 2
        "3", "三", "Ⅲ", "III" -> 3
        "4", "四", "Ⅳ", "IV" -> 4
        "5", "五", "Ⅴ", "V" -> 5
        "6", "六", "Ⅵ", "VI" -> 6
        "7", "七", "Ⅶ", "VII" -> 7
        "8", "八", "Ⅷ", "VIII" -> 8
        "9", "九", "Ⅸ", "IX" -> 9
        "10", "十", "Ⅹ", "X" -> 10
        "十一" -> 11
        "十二" -> 12
        "十三" -> 13
        "十四" -> 14
        "十五" -> 15
        else -> tok.toIntOrNull() ?: 0
    }

    private fun extractSequelNumber(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val clean = raw.trim()
        val m = SEQUEL_NUM_REGEX.find(clean) ?: return 0
        val tok = (1..m.groupValues.lastIndex).firstNotNullOfOrNull { g -> m.groupValues[g].takeIf { it.isNotBlank() } } ?: return 0
        return parseSequelToken(tok)
    }

    private fun normalizeSequelDigits(raw: String): String {
        if (raw.isEmpty()) return raw
        var s = raw
            .replace("Ⅱ", "2").replace("Ⅲ", "3").replace("Ⅳ", "4")
            .replace("Ⅴ", "5").replace("Ⅵ", "6").replace("Ⅶ", "7")
            .replace("Ⅷ", "8").replace("Ⅸ", "9").replace("Ⅹ", "10")
            .replace(RX_SEQ_VIII, "8")
            .replace(RX_SEQ_VII, "7")
            .replace(RX_SEQ_III, "3")
            .replace(RX_SEQ_II, "2")
            .replace(RX_SEQ_IV, "4")
            .replace(RX_SEQ_VI, "6")
            .replace(RX_SEQ_IX, "9")
        s = RX_SEQ_CN_PART.replace(s) { m ->
            val n = parseSequelToken(m.groupValues[1])
            if (n >= 2) n.toString() else m.value
        }
        s = RX_SEQ_PART_NUM.replace(s) { m -> m.groupValues[1] }
        return s
    }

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
            val targetSequelNum = extractSequelNumber(targetTitle)
            val normTargetSeq = normalizeSequelDigits(normTarget)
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
                val candSequelNum = maxOf(extractSequelNumber(name), extractSequelNumber(origName))
                if (targetSequelNum >= 2 && candSequelNum >= 2 && targetSequelNum != candSequelNum) {
                    continue
                }
                val normNameSeq = normalizeSequelDigits(normName)
                val normOrigSeq = normalizeSequelDigits(normOrig)
                val crossScriptCandidate =
                    targetHasCjk &&
                        !TvTmdbArtworkClient.containsCjk(name) &&
                        !TvTmdbArtworkClient.containsCjk(origName)
                val nameHead = TvTmdbArtworkClient.extractMainTitleHead(name)
                val distinctMainHeads =
                    !crossScriptCandidate &&
                        targetHead.length >= 2 &&
                        nameHead.length >= 2 &&
                        targetHead != nameHead &&
                        !targetHead.contains(nameHead) &&
                        !nameHead.contains(targetHead) &&
                        cjkBigramSimilarity(targetHead, nameHead) < 40

                var score = 0
                var matchedViaBaseTitle = false
                if (normTarget.isNotEmpty() && (normTarget == normName || normTarget == normOrig || (normTargetSeq.isNotEmpty() && (normTargetSeq == normNameSeq || normTargetSeq == normOrigSeq)))) {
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
                    } else if (i < 5 &&
                        (item.optString("backdrop_path", "").trim().isNotEmpty() ||
                            item.optString("poster_path", "").trim().isNotEmpty())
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
                            wantYear > 0 &&
                            candYear > 0 &&
                            wantYear >= candYear &&
                            (longRunningHint || (wantYear - candYear) <= 12)
                        val yearVerified =
                            (wantYear > 0 && candYear > 0 && abs(wantYear - candYear) <= 1) ||
                                longRunYearOk ||
                                (wantYear == 0 && (results.length() == 1 || voteCount >= 40))
                        val nonCjkHit = crossScriptCandidate &&
                            ((typeAligned && voteCount >= 50) || (i == 0 && results.length() <= 3))
                        val sequelAliasAligned =
                            i == 0 &&
                                targetSequelNum >= 2 &&
                                candSequelNum == targetSequelNum &&
                                typeAligned &&
                                voteCount >= 20
                        val wellKnownCjkAlias =
                            i == 0 &&
                                typeAligned &&
                                areaOk &&
                                voteCount >= 40 &&
                                (!distinctMainHeads || sequelAliasAligned || (wantYear > 0 && candYear > 0 && abs(wantYear - candYear) <= 1))
                        if (!yearVerified || (!nonCjkHit && !wellKnownCjkAlias && !sequelAliasAligned)) {
                            continue
                        }
                        score += if (i == 0) 72 else 64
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
                        if (likelyTvSeries) {
                            score += if (isTv) 32 else -22
                        } else {
                            score += if (!isTv) 20 else -10
                        }
                    }
                }
                val itemVotes = item.optInt("vote_count", 0)
                score += when {
                    itemVotes >= 1000 -> 18
                    itemVotes >= 200 -> 12
                    itemVotes >= 50 -> 6
                    else -> 0
                }
                if (wantYear == 0 && itemYear > 0) {
                    if (itemYear >= 2018) score += 10
                    else if (itemYear <= 1995 && itemVotes < 500) score -= 6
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
