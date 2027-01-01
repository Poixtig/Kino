// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import android.content.Context
import android.util.LruCache
import com.poixtig.kino.ImmersivePoster.CastMember
import com.poixtig.kino.ImmersivePoster.Companion.RATING_POOL
import com.poixtig.kino.ImmersivePoster.Ratings
import com.poixtig.kino.ImmersivePoster.Companion.SUB_PROBE_POOL
import com.poixtig.kino.ImmersivePoster.SubjectDetails
import com.poixtig.kino.ImmersivePoster.Companion.extractDirectDoubanId
import com.poixtig.kino.ImmersivePoster.Companion.extractFourDigitYear
import com.poixtig.kino.ImmersivePoster.Companion.extractSequelPrefixBeforeSubtitle
import com.poixtig.kino.ImmersivePoster.Companion.normalizeForStrictCompare
import com.poixtig.kino.ImmersivePoster.Companion.normalizeTitleForBackdrop
import java.net.URLEncoder
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.Random
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import com.poixtig.kino.core.KinoAppHost

/**
 * Modular Douban/Bilibili/Bing metadata, rating, subject details, and verified widescreen artwork
 * scraper extracted from [ImmersivePoster] (Phase F3).
 */
internal object ImmersiveMetadataScraper {
    private val RX_LATIN_WORD: Pattern = Pattern.compile(".*[A-Za-z]{3,}.*")

    private val DOUBAN_RATING_CACHE: LruCache<String, Double> = LruCache(96)
    private val RT_RATING_CACHE: LruCache<String, Int> = LruCache(96)
    private val MEDIA_RATINGS_CACHE: LruCache<String, Ratings> = LruCache(128)
    private val SUBJECT_DETAILS_CACHE: LruCache<String, SubjectDetails> = LruCache(64)

    @JvmField
    val DOUBAN_SUBJECT_CACHE: LruCache<String, List<DoubanCandidate>> = LruCache(96)

    private val DOUBAN_REXXAR_JSON_CACHE: LruCache<String, String> = LruCache(96)
    private val DOUBAN_SUBJECT_STRIPES: Array<Any> = Array(32) { Any() }

    private val INFLIGHT_RATINGS: ConcurrentHashMap<String, CopyOnWriteArrayList<(Ratings?) -> Unit>> =
        ConcurrentHashMap()
    private val INFLIGHT_SUBJECT_DETAILS: ConcurrentHashMap<String, CopyOnWriteArrayList<(SubjectDetails?) -> Unit>> =
        ConcurrentHashMap()

    @JvmStatic
    fun trimMemory(level: Int) {
        val severe =
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (severe) {
            DOUBAN_REXXAR_JSON_CACHE.evictAll()
            DOUBAN_SUBJECT_BUNDLE_CACHE.evictAll()
            SUBJECT_DETAILS_CACHE.trimToSize(16)
            DOUBAN_SUBJECT_CACHE.trimToSize(24)
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        ) {
            DOUBAN_REXXAR_JSON_CACHE.trimToSize(24)
            DOUBAN_SUBJECT_BUNDLE_CACHE.trimToSize(24)
        }
    }

    @JvmField val SESSION_DOUBAN_BID: String = generateDoubanBid()
    @JvmField val SESSION_BILI_COOKIE: String = generateBiliSessionCookie()

    private fun generateDoubanBid(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = Random()
        val sb = StringBuilder(11)
        for (i in 0 until 11) {
            sb.append(chars[rnd.nextInt(chars.length)])
        }
        return sb.toString()
    }

    private fun generateBiliSessionCookie(): String {
        val uuid = UUID.randomUUID().toString().uppercase(Locale.ROOT)
        val tail = 10000 + Random().nextInt(90000)
        val bNut = System.currentTimeMillis() / 1000L
        return "buvid3=$uuid${tail}infoc; b_nut=$bNut"
    }

    internal class DoubanCandidate(
        @JvmField val id: String,
        @JvmField val imgUrl: String,
        @JvmField val rating: Double,
        @JvmField val score: Int,
        @JvmField val isTv: Boolean,
        subTitle: String?,
    ) {
        @JvmField val subTitle: String = subTitle?.trim() ?: ""
    }

    private class ScoredPhoto(
        val score: Int,
        val pixelArea: Long,
        val url: String,
    )

    @JvmStatic
    fun extractDoubanScoreFromText(text: String?): Double =
        KinoImmersiveFactAndCastSupport.extractDoubanScoreFromText(text)

    @JvmStatic
    fun extractRtPercentFromText(text: String?): Int =
        KinoImmersiveFactAndCastSupport.extractRtPercentFromText(text)

    private fun stripHtmlSnippet(rawHtml: String?): String =
        KinoScraperTextNormalizer.stripHtmlSnippet(rawHtml)

    private fun snippetMatchesTitleAndYear(
        plain: String?,
        rawTitle: String?,
        englishTitle: String?,
        targetYear: Int,
    ): Boolean {
        if (plain.isNullOrEmpty()) return false
        val lowerPlain = plain.lowercase(Locale.ROOT)
        val compactPlain = normalizeForStrictCompare(plain)
        val cleanTitle = normalizeTitleForBackdrop(rawTitle)
        val lowerClean = cleanTitle.lowercase(Locale.ROOT)
        val compactClean = normalizeForStrictCompare(cleanTitle)

        var titleMatched =
            (lowerClean.isNotEmpty() && lowerPlain.contains(lowerClean)) ||
                (compactClean.isNotEmpty() && compactPlain.contains(compactClean))
        if (!titleMatched && englishTitle != null && englishTitle.trim().length >= 3) {
            val lowerEn = englishTitle.trim().lowercase(Locale.ROOT)
            val compactEn = normalizeForStrictCompare(englishTitle)
            titleMatched =
                lowerPlain.contains(lowerEn) ||
                    (compactEn.length >= 3 && compactPlain.contains(compactEn))
        }
        if (!titleMatched) return false

        if (targetYear > 0) {
            val ym = KinoScraperTextNormalizer.WORD_YEAR_PAT.matcher(plain)
            var anyNear = false
            var anyFar = false
            var count = 0
            while (ym.find()) {
                val y = parseYearInt(ym.group(1))
                if (y <= 0) continue
                count++
                val diff = abs(y - targetYear)
                if (diff <= 2) anyNear = true
                if (diff >= 4) anyFar = true
            }
            if (count > 0 && !anyNear && anyFar) {
                return false
            }
        }
        return true
    }

    @JvmStatic
    fun extractRtPercentFromBingHtml(
        html: String?,
        rawTitle: String?,
        englishTitle: String?,
        targetYear: Int,
    ): Int {
        if (html.isNullOrEmpty()) return -1
        val algoBlocks = KinoScraperTextNormalizer.BING_ALGO_BLOCK_PAT.matcher(html)
        val rtPat = KinoScraperTextNormalizer.BING_RT_PAT
        while (algoBlocks.find()) {
            val block = algoBlocks.group(0)
            val plain = stripHtmlSnippet(block)
            if (!snippetMatchesTitleAndYear(plain, rawTitle, englishTitle, targetYear)) {
                continue
            }
            val fromRtSite = block.lowercase(Locale.ROOT).contains("rottentomatoes.com")
            val rtm = rtPat.matcher(plain)
            if (rtm.find()) {
                val grp = rtm.group(1) ?: rtm.group(2)
                if (grp != null) {
                    try {
                        val pct = grp.toInt()
                        if (pct in 1..100) return pct
                    } catch (_: NumberFormatException) {
                    }
                }
            }
            if (fromRtSite) {
                val directPct = KinoScraperTextNormalizer.DIRECT_PCT_PAT.matcher(plain)
                if (directPct.find()) {
                    try {
                        val pct = directPct.group(1)?.toInt() ?: -1
                        if (pct in 1..100) return pct
                    } catch (_: NumberFormatException) {
                    }
                }
            }
        }
        return -1
    }

    @JvmStatic
    fun extractDoubanScoreFromBingHtml(html: String?, rawTitle: String?, targetYear: Int): Double {
        if (html.isNullOrEmpty()) return 0.0
        val algoBlocks = KinoScraperTextNormalizer.BING_ALGO_BLOCK_PAT.matcher(html)
        val dbPat = KinoScraperTextNormalizer.BING_DOUBAN_PAT
        while (algoBlocks.find()) {
            val block = algoBlocks.group(0)
            val plain = stripHtmlSnippet(block)
            if (!snippetMatchesTitleAndYear(plain, rawTitle, "", targetYear)) {
                continue
            }
            val dm = dbPat.matcher(plain)
            if (dm.find()) {
                try {
                    val v = dm.group(1)?.toDouble() ?: 0.0
                    if (v in 2.0..9.9) return v
                } catch (_: NumberFormatException) {
                }
            }
        }
        return 0.0
    }

    private fun fetchDoubanRexxarJson(kind: String?, subjectId: String?, timeoutMs: Int): String? {
        if (kind.isNullOrEmpty() || subjectId.isNullOrEmpty()) return null
        val cacheKey = "$kind:$subjectId"
        val cached = DOUBAN_REXXAR_JSON_CACHE.get(cacheKey)
        if (cached != null) return cached.ifEmpty { null }
        val url = "https://m.douban.com/rexxar/api/v2/$kind/$subjectId"
        val referer = "https://m.douban.com/movie/subject/$subjectId/"
        val json = httpGetText(url, referer, true, timeoutMs)
        if (json != null && json.trim().startsWith("{")) {
            DOUBAN_REXXAR_JSON_CACHE.put(cacheKey, json)
            return json
        }
        return null
    }

    @JvmStatic
    fun localizedTitleForWebLogo(
        item: Cms.Video?,
        title: String?,
        year: String?,
        series: Boolean,
    ): String {
        var isSeries = series
        var subject = extractDirectDoubanId(item)
        if (subject.isEmpty()) {
            val matches = findVerifiedDoubanSubjects(title, year)
            if (matches.isEmpty()) return ""
            subject = matches[0].id
            isSeries = isSeries || matches[0].isTv
        }
        val kinds = if (isSeries) arrayOf("tv", "movie") else arrayOf("movie", "tv")
        for (kind in kinds) {
            if (Thread.currentThread().isInterrupted) return ""
            val json = fetchDoubanRexxarJson(kind, subject, 2000) ?: continue
            try {
                val info = JSONObject(json)
                val localized = info.optString("title", "").trim()
                if (TvTmdbArtworkClient.containsCjk(localized)) return localized
                val languages = info.optJSONArray("languages")
                val spoken = languages?.optString(0, "") ?: ""
                val language =
                    if ("英语" == spoken || "English".equals(spoken, ignoreCase = true)) "en" else spoken
                if (TvTmdbArtworkClient.usesOriginalEnglishTitle(
                        title,
                        localized,
                        info.optString("original_title", ""),
                        language,
                    )
                ) {
                    return localized
                }
            } catch (_: JSONException) {
            }
        }
        return ""
    }

    @JvmStatic
    fun findVerifiedDoubanSubjects(title: String?, year: String?): MutableList<DoubanCandidate> {
        val normTarget = normalizeForStrictCompare(title)
        if (normTarget.isEmpty()) return ArrayList()
        val cleanYear = extractFourDigitYear(year)
        val subjectCacheKey = "$normTarget#$cleanYear"
        var cached = DOUBAN_SUBJECT_CACHE.get(subjectCacheKey)
        if (cached != null) {
            return ArrayList(cached)
        }
        val lock =
            DOUBAN_SUBJECT_STRIPES[
                (subjectCacheKey.hashCode() and 0x7fffffff) % DOUBAN_SUBJECT_STRIPES.size,
            ]
        synchronized(lock) {
            cached = DOUBAN_SUBJECT_CACHE.get(subjectCacheKey)
            if (cached != null) {
                return ArrayList(cached)
            }
            val fetched = findVerifiedDoubanSubjectsUncached(title ?: "", normTarget, cleanYear)
            if (fetched.isNotEmpty()) {
                DOUBAN_SUBJECT_CACHE.put(
                    subjectCacheKey,
                    Collections.unmodifiableList(ArrayList(fetched)),
                )
            }
            return fetched
        }
    }

    private fun findVerifiedDoubanSubjectsUncached(
        title: String,
        normTarget: String,
        cleanYear: String,
    ): MutableList<DoubanCandidate> {
        val results = ArrayList<DoubanCandidate>()
        val altTitle = extractSequelPrefixBeforeSubtitle(title)
        val normAlt = normalizeForStrictCompare(altTitle)
        val targetYear = parseYearInt(cleanYear)
        val parsedQuery = TvSeriesScraper.parseScrapeQuery(title)
        val targetSeason = parsedQuery.seasonNumber
        val targetBase = parsedQuery.baseTitle.ifEmpty { title }

        val querySet = LinkedHashSet<String>()
        if (targetSeason >= 2 && targetBase.isNotEmpty()) {
            querySet.add(parsedQuery.toChineseSeasonTitle())
            querySet.add(parsedQuery.toArabicSeasonTitle())
            querySet.add(title)
            querySet.add(targetBase)
        } else {
            querySet.add(title)
            if (altTitle != title) querySet.add(altTitle)
            if (targetBase.isNotEmpty() && targetBase != title) querySet.add(targetBase)
        }
        val queries = querySet.toTypedArray()

        // 1. Primary fast JSON resolver: movie.douban.com/j/subject_suggest (with session bid cookie)
        for (qStr in queries) {
            try {
                val suggestUrl =
                    "https://movie.douban.com/j/subject_suggest?q=" +
                        URLEncoder.encode(qStr, "UTF-8")
                val json = httpGetText(suggestUrl, "https://movie.douban.com/", false, 2800)
                if (json != null && json.trim().startsWith("[")) {
                    val arr = JSONArray(json)
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val itemUrl = item.optString("url", "")
                        val itemType = item.optString("type", "")
                        if (itemUrl.contains("/celebrity/") ||
                            itemUrl.contains("/personage/") ||
                            "celebrity".equals(itemType, ignoreCase = true)
                        ) {
                            continue
                        }
                        val id = item.optString("id").trim()
                        if (id.isEmpty()) continue
                        val rawItemTitle = item.optString("title")
                        val rawSubTitle = item.optString("sub_title")
                        val itTitle = normalizeForStrictCompare(rawItemTitle)
                        val itTitleAlt =
                            normalizeForStrictCompare(
                                extractSequelPrefixBeforeSubtitle(rawItemTitle),
                            )
                        val itSub = normalizeForStrictCompare(rawSubTitle)
                        val seasonEquivMatch =
                            TvSeriesScraper.isSameWorkSeasonMatch(
                                targetBase,
                                targetSeason,
                                rawItemTitle,
                            )
                        val strictTitleMatch =
                            normTarget == itTitle ||
                                normTarget == itTitleAlt ||
                                normTarget == itSub ||
                                normAlt == itTitle
                        if (!seasonEquivMatch && !strictTitleMatch) {
                            continue
                        }
                        val candParsed = TvSeriesScraper.parseScrapeQuery(rawItemTitle)
                        if (targetSeason >= 2 && candParsed.seasonNumber != targetSeason) {
                            continue
                        }
                        val itYear = parseYearInt(extractFourDigitYear(item.optString("year")))
                        var score =
                            if (targetSeason >= 2 && candParsed.seasonNumber == targetSeason) 80 else 45
                        if (targetYear > 0 && itYear > 0) {
                            val diff = abs(targetYear - itYear)
                            score =
                                when (diff) {
                                    0 -> 100
                                    1 -> 65
                                    else -> continue
                                }
                        }
                        val isTv = item.optString("episode", "").trim().isNotEmpty()
                        results.add(
                            DoubanCandidate(
                                id,
                                item.optString("img", "").trim(),
                                0.0,
                                score,
                                isTv,
                                rawSubTitle,
                            ),
                        )
                    }
                }
                if (results.isNotEmpty()) break
            } catch (_: Exception) {
            }
        }

        // Skip slow mobile HTML search when subject_suggest already found a strong verified ID;
        // Rexxar API will return authoritative rating/metadata using that exact subject ID.
        var strongSuggestHit = false
        for (c in results) {
            if (c.score >= 45 && c.id.isNotEmpty()) {
                strongSuggestHit = true
                break
            }
        }

        // 2. Mobile HTML search fallback: only when subject_suggest yielded no verified match
        if (!strongSuggestHit) {
            for (qStr in queries) {
                try {
                    val searchUrl =
                        "https://m.douban.com/search/?query=" +
                            URLEncoder.encode(qStr, "UTF-8") +
                            "&type=movie"
                    val html = httpGetText(searchUrl, "https://m.douban.com/", true, 3200)
                    if (html != null && html.contains("/movie/subject/")) {
                        val itemMatcher =
                            KinoScraperTextNormalizer.DOUBAN_SUBJECT_ITEM_PAT.matcher(html)
                        while (itemMatcher.find()) {
                            val sid = itemMatcher.group(1)?.trim() ?: continue
                            val body = itemMatcher.group(2) ?: continue
                            val tm =
                                KinoScraperTextNormalizer.DOUBAN_SUBJECT_TITLE_PAT.matcher(body)
                            if (!tm.find()) continue
                            val rawSubTitle = tm.group(1)?.trim() ?: continue
                            val normSub = normalizeForStrictCompare(rawSubTitle)
                            val normSubAlt =
                                normalizeForStrictCompare(
                                    extractSequelPrefixBeforeSubtitle(rawSubTitle),
                                )
                            val htmlSeasonMatch =
                                TvSeriesScraper.isSameWorkSeasonMatch(
                                    targetBase,
                                    targetSeason,
                                    rawSubTitle,
                                )
                            val htmlStrictMatch =
                                normTarget == normSub ||
                                    normAlt == normSub ||
                                    normTarget == normSubAlt
                            if (!htmlSeasonMatch && !htmlStrictMatch) {
                                continue
                            }
                            if (targetSeason >= 2 &&
                                TvSeriesScraper.parseScrapeQuery(rawSubTitle).seasonNumber !=
                                    targetSeason
                            ) {
                                continue
                            }
                            val hasDefaultImg = body.contains("default")
                            val unreleased = body.contains("尚未")
                            var imgUrl = ""
                            val im = KinoScraperTextNormalizer.HTML_IMG_SRC_PAT.matcher(body)
                            if (im.find() && !hasDefaultImg) {
                                imgUrl = im.group(1)?.trim() ?: ""
                            }
                            var rating = 0.0
                            val rm = KinoScraperTextNormalizer.DOUBAN_RATING_ATTR_PAT.matcher(body)
                            if (rm.find()) {
                                val rStr = rm.group(1) ?: rm.group(2)
                                if (rStr != null) {
                                    try {
                                        var rawR = rStr.toDouble()
                                        if (rawR > 10.0) rawR /= 10.0
                                        if (rawR in 2.0..9.9) rating = rawR
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                            val score =
                                (if (hasDefaultImg) 0 else 40) +
                                    (if (unreleased) 0 else 30) +
                                    (if (rating >= 2.0) 35 else 0)
                            var updatedExisting = false
                            for (k in results.indices) {
                                val ex = results[k]
                                if (ex.id == sid) {
                                    if (rating >= 2.0 && ex.rating < 2.0) {
                                        results[k] =
                                            DoubanCandidate(
                                                ex.id,
                                                ex.imgUrl.ifEmpty { imgUrl },
                                                rating,
                                                max(ex.score, score),
                                                ex.isTv,
                                                ex.subTitle,
                                            )
                                    }
                                    updatedExisting = true
                                    break
                                }
                            }
                            if (!updatedExisting) {
                                results.add(DoubanCandidate(sid, imgUrl, rating, score, false, ""))
                            }
                        }
                    }
                    if (results.any { it.rating >= 2.0 }) break
                } catch (_: Exception) {
                }
            }
        }

        results.sortWith { a, b -> b.score.compareTo(a.score) }
        for (c in results) {
            if (c.rating in 2.0..9.9) {
                DOUBAN_RATING_CACHE.put("$normTarget#$cleanYear", c.rating)
                DOUBAN_RATING_CACHE.put("$normTarget#", c.rating)
                break
            }
        }
        return results
    }

    @JvmStatic
    fun collectVerifiedDoubanPosters(
        title: String?,
        year: String?,
        @Suppress("UNUSED_PARAMETER") actor: String?,
        @Suppress("UNUSED_PARAMETER") director: String?,
        out: MutableSet<String>,
    ) {
        try {
            val normTarget = normalizeForStrictCompare(title)
            if (normTarget.isEmpty()) return
            val cands = findVerifiedDoubanSubjects(title, year)
            if (cands.isEmpty()) return

            for (i in 0 until min(2, cands.size)) {
                val cand = cands[i]
                if (cand.imgUrl.isNotEmpty()) {
                    out.add(ImageLoader.upgradePosterUrl(cand.imgUrl, true))
                }
                val kinds = if (cand.isTv) arrayOf("tv", "movie") else arrayOf("movie", "tv")
                for (kind in kinds) {
                    val rexxarJson = fetchDoubanRexxarJson(kind, cand.id, 3200)
                    if (rexxarJson != null && rexxarJson.trim().startsWith("{")) {
                        val obj = JSONObject(rexxarJson)
                        val ratingObj = obj.optJSONObject("rating")
                        if (ratingObj != null) {
                            val rv = ratingObj.optDouble("value", 0.0)
                            if (rv in 2.0..9.9) {
                                DOUBAN_RATING_CACHE.put(
                                    "$normTarget#${extractFourDigitYear(year)}",
                                    rv,
                                )
                                DOUBAN_RATING_CACHE.put("$normTarget#", rv)
                            }
                        }
                        val intro = obj.optString("intro", "")
                        val introRt = extractRtPercentFromText(intro)
                        if (introRt > 0) {
                            RT_RATING_CACHE.put(
                                "$normTarget#${extractFourDigitYear(year)}",
                                introRt,
                            )
                            RT_RATING_CACHE.put("$normTarget#", introRt)
                        }
                        val pic = obj.optJSONObject("pic")
                        if (pic != null) {
                            val large = pic.optString("large", "").trim()
                            if (large.isNotEmpty()) {
                                out.add(ImageLoader.upgradePosterUrl(large, true))
                            }
                            val normal = pic.optString("normal", "").trim()
                            if (normal.isNotEmpty()) {
                                out.add(ImageLoader.upgradePosterUrl(normal, true))
                            }
                        }
                        break
                    }
                }
                if (out.isNotEmpty()) break
            }
        } catch (_: Exception) {
        }
    }

    private fun fetchVerifiedRtPercent(
        cleanTitle: String,
        englishTitle: String?,
        targetYear: Int,
    ): Int {
        val normTarget = normalizeForStrictCompare(cleanTitle)
        val cleanYear = if (targetYear > 0) targetYear.toString() else ""
        var cached = RT_RATING_CACHE.get("$normTarget#$cleanYear")
        if (cached == null) cached = RT_RATING_CACHE.get("$normTarget#")
        if (cached != null && cached > 0) return cached

        val altTitle = extractSequelPrefixBeforeSubtitle(cleanTitle)
        val primary = altTitle.ifEmpty { cleanTitle }
        val yearHint = if (targetYear > 0) "$targetYear " else ""

        // 1. Chinese Bing search snippet ("<title>" [year] 烂番茄 新鲜度)
        try {
            val q = URLEncoder.encode("\"$primary\" ${yearHint}烂番茄 新鲜度", "UTF-8")
            val html =
                httpGetText(
                    "https://cn.bing.com/search?q=$q",
                    "https://cn.bing.com/",
                    false,
                    2800,
                )
            val pct = extractRtPercentFromBingHtml(html, cleanTitle, englishTitle, targetYear)
            if (pct > 0) {
                RT_RATING_CACHE.put("$normTarget#$cleanYear", pct)
                RT_RATING_CACHE.put("$normTarget#", pct)
                return pct
            }
        } catch (_: Exception) {
        }

        // 2. If verified original English title is available (e.g. from Douban sub_title), query RT snippet
        if (englishTitle != null && englishTitle.trim().length >= 3) {
            val en = englishTitle.trim()
            if (!en.equals(primary, ignoreCase = true)) {
                try {
                    val qEn =
                        URLEncoder.encode("\"$en\" $yearHint\"Rotten Tomatoes\"", "UTF-8")
                    val htmlEn =
                        httpGetText(
                            "https://cn.bing.com/search?q=$qEn",
                            "https://cn.bing.com/",
                            false,
                            2800,
                        )
                    val pctEn = extractRtPercentFromBingHtml(htmlEn, cleanTitle, en, targetYear)
                    if (pctEn > 0) {
                        RT_RATING_CACHE.put("$normTarget#$cleanYear", pctEn)
                        RT_RATING_CACHE.put("$normTarget#", pctEn)
                        return pctEn
                    }
                } catch (_: Exception) {
                }
            }
        }

        // 3. Baidu Baike summary check (often records Rotten Tomatoes Tomatometer for major releases)
        try {
            val baikeUrl = "https://baike.baidu.com/item/" + URLEncoder.encode(primary, "UTF-8")
            val baikeHtml = httpGetText(baikeUrl, "https://baike.baidu.com/", false, 2600)
            if (!baikeHtml.isNullOrEmpty()) {
                val metaDesc = KinoScraperTextNormalizer.META_DESC_PAT.matcher(baikeHtml)
                if (metaDesc.find()) {
                    val desc = stripHtmlSnippet(metaDesc.group(1))
                    if (snippetMatchesTitleAndYear(desc, cleanTitle, englishTitle, targetYear)) {
                        val pctBk = extractRtPercentFromText(desc)
                        if (pctBk > 0) {
                            RT_RATING_CACHE.put("$normTarget#$cleanYear", pctBk)
                            RT_RATING_CACHE.put("$normTarget#", pctBk)
                            return pctBk
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return -1
    }

    @JvmStatic
    fun extractImmediateRatings(v: Cms.Video?): Ratings {
        if (v == null) return Ratings(0.0, -1, 0L)
        var db = Cms.parseValidDoubanScore(v.doubanScore)
        val blob = "${v.remarks ?: ""} ${v.description ?: ""}"
        if (db < 2.0) {
            db = extractDoubanScoreFromText(blob)
        }
        var rt = extractRtPercentFromText(blob)
        val cleanTitle = normalizeTitleForBackdrop(v.title)
        val normTarget = normalizeForStrictCompare(cleanTitle)
        val cleanYear = extractFourDigitYear(v.year)
        if (normTarget.isNotEmpty()) {
            if (db < 2.0) {
                var cDb = DOUBAN_RATING_CACHE.get("$normTarget#$cleanYear")
                if (cDb == null) cDb = DOUBAN_RATING_CACHE.get("$normTarget#")
                if (cDb != null && cDb >= 2.0) db = cDb
            }
            if (rt <= 0) {
                var cRt = RT_RATING_CACHE.get("$normTarget#$cleanYear")
                if (cRt == null) cRt = RT_RATING_CACHE.get("$normTarget#")
                if (cRt != null && cRt > 0) rt = cRt
            }
        }
        return Ratings(db, rt, 0L)
    }

    private class DoubanSubjectBundle(
        val details: SubjectDetails?,
        englishTitle: String?,
        val doubanScore: Double,
        val rtPercent: Int,
    ) {
        val englishTitle: String = englishTitle ?: ""
    }

    private val DOUBAN_SUBJECT_BUNDLE_CACHE: LruCache<String, DoubanSubjectBundle> = LruCache(64)
    private val DOUBAN_SUBJECT_BUNDLE_FLIGHT: SingleFlight<DoubanSubjectBundle> = SingleFlight()

    private fun resolveDoubanSubjectShared(
        cleanTitle: String,
        cleanYear: String,
        directDoubanId: String?,
        likelyTvSeries: Boolean,
    ): DoubanSubjectBundle? {
        val normTarget = normalizeForStrictCompare(cleanTitle)
        val bundleKey =
            "$normTarget#$cleanYear#${if (likelyTvSeries) "tv" else "mv"}#${directDoubanId ?: ""}"
        val cached = DOUBAN_SUBJECT_BUNDLE_CACHE.get(bundleKey)
        if (cached != null &&
            cached.details != null &&
            (System.currentTimeMillis() - cached.details.fetchedAtMs) < 10 * 60 * 1000L
        ) {
            return cached
        }
        return try {
            DOUBAN_SUBJECT_BUNDLE_FLIGHT.get(
                bundleKey,
                Callable {
                    val recheck = DOUBAN_SUBJECT_BUNDLE_CACHE.get(bundleKey)
                    if (recheck != null &&
                        recheck.details != null &&
                        (System.currentTimeMillis() - recheck.details.fetchedAtMs) <
                            10 * 60 * 1000L
                    ) {
                        return@Callable recheck
                    }
                    val cands = ArrayList<DoubanCandidate>()
                    if (!directDoubanId.isNullOrEmpty()) {
                        cands.add(DoubanCandidate(directDoubanId, "", 0.0, 120, likelyTvSeries, ""))
                    } else {
                        cands.addAll(findVerifiedDoubanSubjects(cleanTitle, cleanYear))
                    }
                    var englishTitle = ""
                    var bestScore = 0.0
                    var bestRt = -1
                    for (c in cands) {
                        if (englishTitle.isEmpty() && c.subTitle.isNotEmpty()) {
                            englishTitle = c.subTitle
                        }
                        if (bestScore < 2.0 && c.rating >= 2.0) {
                            bestScore = c.rating
                        }
                    }
                    var resolvedDetails: SubjectDetails? = null
                    var i = 0
                    while (i < min(2, cands.size) && resolvedDetails == null) {
                        val cand = cands[i]
                        val kinds =
                            if (cand.isTv || likelyTvSeries) arrayOf("tv", "movie")
                            else arrayOf("movie", "tv")
                        for (kind in kinds) {
                            val subjectJson = fetchDoubanRexxarJson(kind, cand.id, 3000)
                            if (subjectJson == null || !subjectJson.trim().startsWith("{")) {
                                continue
                            }
                            val base = "https://m.douban.com/rexxar/api/v2/$kind/${cand.id}"
                            val referer = "https://m.douban.com/movie/subject/${cand.id}/"
                            val creditsJson = httpGetText("$base/credits", referer, true, 3000)
                            var parsed = parseDoubanSubjectJson(subjectJson, creditsJson)
                            if (englishTitle.isEmpty()) {
                                try {
                                    val obj = JSONObject(subjectJson)
                                    val aka = obj.optJSONArray("aka")
                                    if (aka != null) {
                                        for (k in 0 until aka.length()) {
                                            val ak = aka.optString(k, "").trim()
                                            if (RX_LATIN_WORD.matcher(ak).matches()) {
                                                englishTitle = ak
                                                break
                                            }
                                        }
                                    }
                                } catch (_: Exception) {
                                }
                            }
                            if (!parsed.originalTitle.isNullOrEmpty()) {
                                if (englishTitle.isEmpty()) {
                                    englishTitle = parsed.originalTitle
                                }
                            } else if (englishTitle.isNotEmpty()) {
                                parsed =
                                    SubjectDetails(
                                        parsed.year,
                                        parsed.countries,
                                        parsed.episodesCount,
                                        parsed.seasonsCount,
                                        parsed.duration,
                                        parsed.genres,
                                        parsed.intro,
                                        parsed.posterUrl,
                                        parsed.doubanScore,
                                        parsed.rtPercent,
                                        parsed.cast,
                                        parsed.fetchedAtMs,
                                        englishTitle,
                                    )
                            }
                            if (parsed.doubanScore >= 2.0) {
                                bestScore = parsed.doubanScore
                            }
                            if (parsed.rtPercent > 0) {
                                bestRt = parsed.rtPercent
                            }
                            if (parsed.year.isNotEmpty() ||
                                parsed.countries.isNotEmpty() ||
                                parsed.episodesCount > 0 ||
                                parsed.cast.isNotEmpty() ||
                                parsed.intro.isNotEmpty() ||
                                parsed.posterUrl.isNotEmpty() ||
                                parsed.doubanScore >= 2.0
                            ) {
                                resolvedDetails = parsed
                                break
                            }
                        }
                        i++
                    }
                    if (bestScore >= 2.0) {
                        DOUBAN_RATING_CACHE.put("$normTarget#$cleanYear", bestScore)
                        DOUBAN_RATING_CACHE.put("$normTarget#", bestScore)
                    }
                    if (bestRt > 0) {
                        RT_RATING_CACHE.put("$normTarget#$cleanYear", bestRt)
                        RT_RATING_CACHE.put("$normTarget#", bestRt)
                    }
                    val out = DoubanSubjectBundle(resolvedDetails, englishTitle, bestScore, bestRt)
                    if (resolvedDetails != null) {
                        DOUBAN_SUBJECT_BUNDLE_CACHE.put(bundleKey, out)
                    }
                    out
                },
            )
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun resolveMediaRatings(
        a: KinoAppHost?,
        v: Cms.Video?,
        onResolved: ((Ratings?) -> Unit)?,
    ) {
        if (a == null || v == null || onResolved == null) return
        val immediate = extractImmediateRatings(v)
        if (immediate.douban >= 2.0 || immediate.rtPercent > 0) {
            try {
                onResolved.invoke(immediate)
            } catch (_: Exception) {
            }
        }
        if (immediate.douban >= 2.0 && immediate.rtPercent > 0) {
            return
        }
        val cleanTitle = normalizeTitleForBackdrop(v.title)
        val normTarget = normalizeForStrictCompare(cleanTitle)
        if (normTarget.isEmpty()) return
        val cleanYear = extractFourDigitYear(v.year)
        val targetYear = parseYearInt(cleanYear)
        val likelyTvSeries =
            v.lines != null &&
                v.lines.isNotEmpty() &&
                v.lines[0] != null &&
                v.lines[0].episodes != null &&
                v.lines[0].episodes.size > 1
        val directDoubanId = extractDirectDoubanId(v)
        val cacheKey = "$normTarget#$cleanYear"
        val cached = MEDIA_RATINGS_CACHE.get(cacheKey)
        val now = System.currentTimeMillis()
        if (cached != null && (now - cached.fetchedAtMs) < 10 * 60 * 1000L) {
            val mergedDb = if (immediate.douban >= 2.0) immediate.douban else cached.douban
            val mergedRt = if (immediate.rtPercent > 0) immediate.rtPercent else cached.rtPercent
            if (mergedDb >= 2.0 || mergedRt > 0) {
                try {
                    onResolved.invoke(Ratings(mergedDb, mergedRt, cached.fetchedAtMs))
                } catch (_: Exception) {
                }
            }
            return
        }
        val detailsCacheKey = "$normTarget#$cleanYear#${if (likelyTvSeries) "tv" else "mv"}"
        val existingDetails = SUBJECT_DETAILS_CACHE.get(detailsCacheKey)
        if (existingDetails != null &&
            (now - existingDetails.fetchedAtMs) < 10 * 60 * 1000L &&
            existingDetails.doubanScore >= 2.0
        ) {
            val mergedDb =
                if (immediate.douban >= 2.0) immediate.douban else existingDetails.doubanScore
            val mergedRt =
                if (immediate.rtPercent > 0) immediate.rtPercent else existingDetails.rtPercent
            try {
                onResolved.invoke(Ratings(mergedDb, mergedRt, existingDetails.fetchedAtMs))
            } catch (_: Exception) {
            }
            if (mergedRt > 0) return
        }

        val generation = a.hostGeneration
        val uiCallback: (Ratings?) -> Unit =
            { resolved: Ratings? ->
                a.uiHandler.post {
                    if (generation == a.hostGeneration && a.isHostAlive()) {
                        try {
                            onResolved.invoke(resolved)
                        } catch (_: Exception) {
                        }
                    }
                }
            }

        val listeners = CopyOnWriteArrayList<(Ratings?) -> Unit>()
        listeners.add(uiCallback)
        val existing = INFLIGHT_RATINGS.putIfAbsent(cacheKey, listeners)
        if (existing != null) {
            existing.add(uiCallback)
            if (INFLIGHT_RATINGS[cacheKey] !== existing) {
                val landed = MEDIA_RATINGS_CACHE.get(cacheKey)
                if (landed != null && (landed.douban >= 2.0 || landed.rtPercent > 0)) {
                    uiCallback.invoke(landed)
                }
            }
            return
        }

        RATING_POOL.execute {
            var db = immediate.douban
            var rt = immediate.rtPercent
            var englishTitle = ""
            try {
                val shared =
                    resolveDoubanSubjectShared(cleanTitle, cleanYear, directDoubanId, likelyTvSeries)
                if (shared != null) {
                    if (shared.englishTitle.isNotEmpty()) englishTitle = shared.englishTitle
                    if (db < 2.0 && shared.doubanScore >= 2.0) db = shared.doubanScore
                    if (rt <= 0 && shared.rtPercent > 0) rt = shared.rtPercent
                }
                if (db < 2.0) {
                    val yearHint = if (targetYear > 0) "$targetYear " else ""
                    val bq = URLEncoder.encode("\"$cleanTitle\" ${yearHint}豆瓣评分", "UTF-8")
                    val bHtml =
                        httpGetText(
                            "https://cn.bing.com/search?q=$bq",
                            "https://cn.bing.com/",
                            false,
                            2600,
                        )
                    val bDb = extractDoubanScoreFromBingHtml(bHtml, cleanTitle, targetYear)
                    if (bDb >= 2.0) {
                        db = bDb
                        DOUBAN_RATING_CACHE.put(cacheKey, bDb)
                        DOUBAN_RATING_CACHE.put("$normTarget#", bDb)
                    }
                }
                if (db >= 2.0) {
                    DoubanScoreRepository.seedScore(a.asActivity(), cleanTitle, cleanYear, db)
                }
                // Deliver Douban score immediately while RT continues if needed
                if (db >= 2.0 && rt <= 0) {
                    val partial = Ratings(db, -1, System.currentTimeMillis())
                    val cur = INFLIGHT_RATINGS[cacheKey]
                    if (cur != null) {
                        for (cb in cur) {
                            try {
                                cb.invoke(partial)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                if (rt <= 0) {
                    rt = fetchVerifiedRtPercent(cleanTitle, englishTitle, targetYear)
                }
            } catch (_: Exception) {
            } finally {
                val done = Ratings(db, rt, System.currentTimeMillis())
                MEDIA_RATINGS_CACHE.put(cacheKey, done)
                val waiters = INFLIGHT_RATINGS.remove(cacheKey)
                if (waiters != null && (db >= 2.0 || rt > 0)) {
                    for (cb in waiters) {
                        try {
                            cb.invoke(done)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    @JvmStatic
    fun parseDoubanSubjectJson(subjectJson: String?, creditsJson: String?): SubjectDetails {
        var year = ""
        var countries = ""
        var episodesCount = 0
        var seasonsCount = 0
        var duration = ""
        var genres = ""
        var intro = ""
        var posterUrl = ""
        var originalTitle = ""
        var doubanScore = 0.0
        var rtPercent = -1
        var cast: MutableList<CastMember> = ArrayList()
        val seenNames = LinkedHashSet<String>()

        if (subjectJson != null && subjectJson.trim().startsWith("{")) {
            try {
                val obj = JSONObject(subjectJson)
                year = extractFourDigitYear(obj.optString("year", ""))
                originalTitle = obj.optString("original_title", "").trim()
                if (originalTitle.isEmpty()) {
                    originalTitle = obj.optString("sub_title", "").trim()
                }
                if (originalTitle.isEmpty()) {
                    val aka = obj.optJSONArray("aka")
                    if (aka != null) {
                        for (k in 0 until aka.length()) {
                            val ak = aka.optString(k, "").trim()
                            if (RX_LATIN_WORD.matcher(ak).matches()) {
                                originalTitle = ak
                                break
                            }
                        }
                    }
                }
                countries = joinJsonStringArray(obj.optJSONArray("countries"), " / ", 2)
                episodesCount = max(0, obj.optInt("episodes_count", 0))
                seasonsCount = max(0, obj.optInt("seasons_count", 0))
                if (seasonsCount <= 0) {
                    seasonsCount = max(0, obj.optInt("season_count", 0))
                }
                if (seasonsCount <= 1) {
                    val seasonsArr = obj.optJSONArray("seasons")
                    if (seasonsArr != null && seasonsArr.length() > seasonsCount) {
                        seasonsCount = seasonsArr.length()
                    }
                }
                if (seasonsCount <= 1) {
                    val relSeasons = obj.optJSONArray("related_seasons")
                    if (relSeasons != null && relSeasons.length() > seasonsCount) {
                        seasonsCount = relSeasons.length()
                    }
                }
                duration = joinJsonStringArray(obj.optJSONArray("durations"), " / ", 1)
                genres = joinJsonStringArray(obj.optJSONArray("genres"), " / ", 3)
                intro = obj.optString("intro", "").trim()
                val pic = obj.optJSONObject("pic")
                if (pic != null) {
                    val large = pic.optString("large", "").trim()
                    val normal = pic.optString("normal", "").trim()
                    posterUrl = normalizeCoverUrl(large.ifEmpty { normal })
                }
                val ratingObj = obj.optJSONObject("rating")
                if (ratingObj != null) {
                    val rv = ratingObj.optDouble("value", 0.0)
                    if (rv in 2.0..9.9) doubanScore = rv
                }
                rtPercent = extractRtPercentFromText(intro)
                appendDoubanPeopleArray(obj.optJSONArray("directors"), true, cast, seenNames)
                appendDoubanPeopleArray(obj.optJSONArray("actors"), false, cast, seenNames)
            } catch (_: Exception) {
            }
        }

        if (creditsJson != null && creditsJson.trim().startsWith("{")) {
            try {
                val cr = JSONObject(creditsJson)
                val richer = ArrayList<CastMember>()
                val richerSeen = LinkedHashSet<String>()
                val items = cr.optJSONArray("items")
                if (items != null) {
                    var i = 0
                    while (i < items.length() && richer.size < 16) {
                        val item = items.optJSONObject(i)
                        i++
                        if (item == null) continue
                        val category = item.optString("category", "").trim()
                        val isDir =
                            category.contains("导演") || "director".equals(category, ignoreCase = true)
                        val isActor =
                            category.contains("演员") ||
                                category.contains("主演") ||
                                category.contains("配音") ||
                                "actor".equals(category, ignoreCase = true)
                        if (!isDir && !isActor && category.isNotEmpty()) continue
                        val member = parseDoubanPersonObject(item, isDir)
                        if (member != null && member.name.isNotEmpty() && richerSeen.add(member.name)) {
                            richer.add(member)
                        }
                    }
                }
                // Also support real Douban Rexxar /credits grouped schema:
                // {"credits": [{"title": "导演", "celebrities": [...]}, {"title": "演员", "celebrities": [...]}]}
                val creditGroups = cr.optJSONArray("credits")
                if (creditGroups != null) {
                    var g = 0
                    while (g < creditGroups.length() && richer.size < 16) {
                        val group = creditGroups.optJSONObject(g)
                        g++
                        if (group == null) continue
                        val gTitle = group.optString("title", "").trim()
                        val isDir =
                            gTitle.contains("导演") || "director".equals(gTitle, ignoreCase = true)
                        val isActor =
                            gTitle.contains("演员") ||
                                gTitle.contains("主演") ||
                                gTitle.contains("配音") ||
                                gTitle.contains("Cast") ||
                                "actor".equals(gTitle, ignoreCase = true)
                        if (!isDir && !isActor && gTitle.isNotEmpty()) continue
                        val celebs = group.optJSONArray("celebrities") ?: group.optJSONArray("items")
                        appendDoubanPeopleArray(celebs, isDir, richer, richerSeen)
                    }
                }
                appendDoubanPeopleArray(cr.optJSONArray("directors"), true, richer, richerSeen)
                appendDoubanPeopleArray(cr.optJSONArray("actors"), false, richer, richerSeen)
                if (richer.isNotEmpty()) {
                    cast = richer
                }
            } catch (_: Exception) {
            }
        }

        return SubjectDetails(
            year,
            countries,
            episodesCount,
            seasonsCount,
            duration,
            genres,
            intro,
            posterUrl,
            doubanScore,
            rtPercent,
            cast,
            System.currentTimeMillis(),
            originalTitle,
        )
    }

    private fun joinJsonStringArray(arr: JSONArray?, sep: String, maxItems: Int): String =
        KinoImmersiveFactAndCastSupport.joinJsonStringArray(arr, sep, maxItems)

    @JvmStatic
    fun normalizeFactTokenKey(raw: String?): String =
        KinoImmersiveFactAndCastSupport.normalizeFactTokenKey(raw)

    private fun appendDoubanPeopleArray(
        arr: JSONArray?,
        isDirector: Boolean,
        out: MutableList<CastMember>,
        seen: MutableSet<String>,
    ) {
        KinoImmersiveFactAndCastSupport.appendDoubanPeopleArray(arr, isDirector, out, seen)
    }

    private fun parseDoubanPersonObject(p: JSONObject, isDirector: Boolean): CastMember? =
        KinoImmersiveFactAndCastSupport.parseDoubanPersonObject(p, isDirector)

    @JvmStatic
    fun parseCastNamesFallback(director: String?, actor: String?): MutableList<CastMember> =
        KinoImmersiveFactAndCastSupport.parseCastNamesFallback(director, actor)

    @JvmStatic
    fun buildOfficialFactBadges(
        v: Cms.Video?,
        official: SubjectDetails?,
        detectedSeasons: Int,
    ): MutableList<String> =
        KinoImmersiveFactAndCastSupport.buildOfficialFactBadges(v, official, detectedSeasons)

    @JvmStatic
    fun formatOfficialFactLine(v: Cms.Video?, official: SubjectDetails?): String =
        KinoImmersiveFactAndCastSupport.formatOfficialFactLine(v, official)

    @JvmStatic
    @JvmStatic
    fun peekOfficialEpisodeCount(v: Cms.Video?): Int {
        if (v == null) return 0
        val rawCleanTitle = normalizeTitleForBackdrop(v.title)
        val inferredSeason = TvSeriesScraper.inferVideoSeasonNumber(v)
        val parsedTitle = TvSeriesScraper.parseScrapeQuery(rawCleanTitle)
        val cleanTitle =
            if (inferredSeason >= 2 &&
                parsedTitle.seasonNumber <= 0 &&
                parsedTitle.baseTitle.isNotEmpty()
            ) {
                "${parsedTitle.baseTitle} 第${TvSeriesScraper.toChineseNumeral(inferredSeason)}季"
            } else {
                rawCleanTitle
            }
        val normTarget = normalizeForStrictCompare(cleanTitle)
        if (normTarget.isEmpty()) return 0
        val cleanYear = extractFourDigitYear(v.year)
        val likelyTvSeries =
            inferredSeason > 0 ||
                (v.lines != null &&
                    v.lines.isNotEmpty() &&
                    v.lines[0] != null &&
                    v.lines[0].episodes != null &&
                    v.lines[0].episodes.size > 1)
        val cacheKey = "$normTarget#s$inferredSeason#$cleanYear#${if (likelyTvSeries) "tv" else "mv"}"
        return SUBJECT_DETAILS_CACHE.get(cacheKey)?.episodesCount ?: 0
    }

    fun resolveSubjectDetails(
        a: KinoAppHost?,
        v: Cms.Video?,
        onResolved: ((SubjectDetails?) -> Unit)?,
    ) {
        if (a == null || v == null || onResolved == null) return
        if (v.poster != null && v.poster.contains("fixture.test")) return
        val rawCleanTitle = normalizeTitleForBackdrop(v.title)
        val inferredSeason = TvSeriesScraper.inferVideoSeasonNumber(v)
        val parsedTitle = TvSeriesScraper.parseScrapeQuery(rawCleanTitle)
        val cleanTitle =
            if (inferredSeason >= 2 &&
                parsedTitle.seasonNumber <= 0 &&
                parsedTitle.baseTitle.isNotEmpty()
            ) {
                "${parsedTitle.baseTitle} 第${TvSeriesScraper.toChineseNumeral(inferredSeason)}季"
            } else {
                rawCleanTitle
            }
        val normTarget = normalizeForStrictCompare(cleanTitle)
        if (normTarget.isEmpty() || "选集响应样本" == cleanTitle || "独立调度" == cleanTitle) {
            return
        }
        val cleanYear = extractFourDigitYear(v.year)
        val likelyTvSeries =
            inferredSeason > 0 ||
                (v.lines != null &&
                    v.lines.isNotEmpty() &&
                    v.lines[0] != null &&
                    v.lines[0].episodes != null &&
                    v.lines[0].episodes.size > 1)
        val cacheKey = "$normTarget#s$inferredSeason#$cleanYear#${if (likelyTvSeries) "tv" else "mv"}"
        val cached = SUBJECT_DETAILS_CACHE.get(cacheKey)
        if (cached != null && (System.currentTimeMillis() - cached.fetchedAtMs) < 10 * 60 * 1000L) {
            try {
                onResolved.invoke(cached)
            } catch (_: Exception) {
            }
            return
        }

        val generation = a.hostGeneration
        val uiCallback: (SubjectDetails?) -> Unit =
            { details: SubjectDetails? ->
                a.uiHandler.post {
                    if (generation == a.hostGeneration && a.isHostAlive()) {
                        try {
                            onResolved.invoke(details)
                        } catch (_: Exception) {
                        }
                    }
                }
            }

        val listeners = CopyOnWriteArrayList<(SubjectDetails?) -> Unit>()
        listeners.add(uiCallback)
        val existing = INFLIGHT_SUBJECT_DETAILS.putIfAbsent(cacheKey, listeners)
        if (existing != null) {
            existing.add(uiCallback)
            if (INFLIGHT_SUBJECT_DETAILS[cacheKey] !== existing) {
                val landed = SUBJECT_DETAILS_CACHE.get(cacheKey)
                if (landed != null) {
                    uiCallback.invoke(landed)
                }
            }
            return
        }

        val directDoubanId = extractDirectDoubanId(v)
        RATING_POOL.execute {
            var resolved: SubjectDetails? = null
            try {
                val shared =
                    resolveDoubanSubjectShared(cleanTitle, cleanYear, directDoubanId, likelyTvSeries)
                if (shared?.details != null) {
                    resolved = shared.details
                    if (resolved.doubanScore >= 2.0) {
                        DoubanScoreRepository.seedScore(a.asActivity(), cleanTitle, cleanYear, resolved.doubanScore)
                    }
                }
            } catch (_: Exception) {
            } finally {
                if (resolved != null) {
                    SUBJECT_DETAILS_CACHE.put(cacheKey, resolved)
                }
                val waiters = INFLIGHT_SUBJECT_DETAILS.remove(cacheKey)
                if (waiters != null && resolved != null) {
                    for (cb in waiters) {
                        try {
                            cb.invoke(resolved)
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    @JvmStatic
    fun collectVerifiedBilibiliVerticalCovers(
        title: String?,
        year: String?,
        out: MutableSet<String>,
    ) {
        val normTarget = normalizeForStrictCompare(title)
        if (normTarget.isEmpty()) return
        val normAlt = normalizeForStrictCompare(extractSequelPrefixBeforeSubtitle(title))
        val targetYear = parseYearInt(year)

        val types = arrayOf("media_bangumi", "media_ft")
        for (type in types) {
            if (Thread.currentThread().isInterrupted) return
            try {
                val url =
                    "https://api.bilibili.com/x/web-interface/search/type?search_type=$type&keyword=" +
                        URLEncoder.encode(title ?: "", "UTF-8")
                val json = httpGetText(url, "https://www.bilibili.com/", false, 3800)
                if (json.isNullOrEmpty()) continue
                val root = JSONObject(json)
                val data = root.optJSONObject("data") ?: continue
                val results = data.optJSONArray("result")
                if (results == null || results.length() == 0) continue

                for (i in 0 until min(4, results.length())) {
                    val item = results.optJSONObject(i) ?: continue
                    val rawItemTitle = item.optString("title")
                    val itemTitle = normalizeForStrictCompare(rawItemTitle)
                    val itemTitleAlt =
                        normalizeForStrictCompare(extractSequelPrefixBeforeSubtitle(rawItemTitle))
                    if (normTarget != itemTitle && normAlt != itemTitle && normTarget != itemTitleAlt) {
                        continue
                    }

                    if (targetYear > 0) {
                        val pubtime = item.optLong("pubtime", 0L)
                        if (pubtime > 0) {
                            val cal = Calendar.getInstance()
                            cal.timeInMillis = pubtime * 1000L
                            val pubYear = cal.get(Calendar.YEAR)
                            if (abs(pubYear - targetYear) > 1) continue
                        }
                    }

                    val vCover = normalizeCoverUrl(item.optString("cover"))
                    if (vCover.isNotEmpty()) {
                        out.add(vCover)
                        return
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    @JvmStatic
    fun scoreLandscapePhoto(w: Int, h: Int, desc: String?, photoType: String?): Int =
        KinoImmersiveFactAndCastSupport.scoreLandscapePhoto(w, h, desc, photoType)

    @JvmStatic
    fun extractBestDoubanLandscapeUrls(photosJson: String?, photoType: String?): MutableList<String> {
        val result = ArrayList<String>()
        if (photosJson == null || !photosJson.trim().startsWith("{")) return result
        try {
            val root = JSONObject(photosJson)
            val photos = root.optJSONArray("photos")
            if (photos == null || photos.length() == 0) return result
            val scored = ArrayList<ScoredPhoto>()
            for (i in 0 until photos.length()) {
                val p = photos.optJSONObject(i) ?: continue
                val img = p.optJSONObject("image") ?: continue
                var chosen = img.optJSONObject("raw")
                if (chosen == null || chosen.optString("url", "").trim().isEmpty()) {
                    chosen = img.optJSONObject("large")
                }
                if (chosen == null || chosen.optString("url", "").trim().isEmpty()) {
                    chosen = img.optJSONObject("normal")
                }
                if (chosen == null) continue
                var w = chosen.optInt("width", 0)
                var h = chosen.optInt("height", 0)
                val u = chosen.optString("url", "").trim()
                if (u.isEmpty()) continue
                if (w <= 0 || h <= 0) {
                    val large = img.optJSONObject("large")
                    if (large != null) {
                        w = large.optInt("width", w)
                        h = large.optInt("height", h)
                    }
                }
                val desc =
                    "${p.optString("description", "")} ${p.optString("title", "")} ${p.optString("subtype", "")}"
                        .trim()
                val score = scoreLandscapePhoto(w, h, desc, photoType)
                if (score > 0) {
                    val pixelArea = w.toLong() * h.toLong()
                    scored.add(ScoredPhoto(score, pixelArea, ImageLoader.upgradePosterUrl(u, true, true)))
                }
            }
            scored.sortWith { a, b ->
                val cmp = b.score.compareTo(a.score)
                if (cmp != 0) cmp else b.pixelArea.compareTo(a.pixelArea)
            }
            for (i in 0 until min(4, scored.size)) {
                result.add(scored[i].url)
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun collectDoubanOfficialPhotosParallel(
        subjectId: String?,
        primaryKind: String,
        secondaryKind: String,
        out: MutableSet<String>,
    ) {
        if (subjectId.isNullOrEmpty() || Thread.currentThread().isInterrupted) {
            return
        }
        val referer = "https://m.douban.com/movie/subject/$subjectId/"
        val specs =
            arrayOf(
                arrayOf(primaryKind, "W", "12"),
                arrayOf(primaryKind, "R", "16"),
                arrayOf(secondaryKind, "W", "12"),
            )
        val futs = ArrayList<Future<List<String>>>(specs.size)
        for (spec in specs) {
            futs.add(
                SUB_PROBE_POOL.submit(
                    Callable {
                        if (Thread.currentThread().isInterrupted) {
                            return@Callable emptyList()
                        }
                        val photosUrl =
                            "https://m.douban.com/rexxar/api/v2/${spec[0]}/$subjectId/photos?type=${spec[1]}&count=${spec[2]}"
                        val photosJson = httpGetText(photosUrl, referer, true, 1500)
                        extractBestDoubanLandscapeUrls(photosJson, spec[1])
                    },
                ),
            )
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1750L)
        try {
            for (i in futs.indices) {
                if (Thread.currentThread().isInterrupted) break
                val remNs = max(40_000_000L, deadlineNs - System.nanoTime())
                try {
                    val ranked = futs[i].get(remNs, TimeUnit.NANOSECONDS)
                    if (!ranked.isNullOrEmpty()) {
                        out.addAll(ranked)
                        if (i == 0) break
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (_: Throwable) {
                }
            }
        } finally {
            for (f in futs) {
                if (!f.isDone) f.cancel(true)
            }
        }
    }

    @JvmStatic
    fun collectDoubanOfficialPhotosById(
        subjectId: String?,
        likelyTvSeries: Boolean,
        out: MutableSet<String>,
    ) {
        if (subjectId.isNullOrEmpty()) return
        val primaryKind = if (likelyTvSeries) "tv" else "movie"
        val secondaryKind = if (likelyTvSeries) "movie" else "tv"
        collectDoubanOfficialPhotosParallel(subjectId, primaryKind, secondaryKind, out)
    }

    @JvmStatic
    fun collectDoubanStillsById(
        subjectId: String?,
        likelyTvSeries: Boolean,
        out: MutableSet<String>,
    ) {
        if (subjectId.isNullOrEmpty()) return
        val kinds = if (likelyTvSeries) arrayOf("tv", "movie") else arrayOf("movie", "tv")
        val referer = "https://m.douban.com/movie/subject/$subjectId/"
        for (kind in kinds) {
            if (Thread.currentThread().isInterrupted) return
            val photosUrl =
                "https://m.douban.com/rexxar/api/v2/$kind/$subjectId/photos?type=S&count=20"
            val photosJson = httpGetText(photosUrl, referer, true, 1600)
            val ranked = extractBestDoubanLandscapeUrls(photosJson, "S")
            if (ranked.isNotEmpty()) {
                out.addAll(ranked)
                return
            }
        }
    }

    @JvmStatic
    fun collectVerifiedDoubanOfficialLandscape(
        title: String?,
        year: String?,
        @Suppress("UNUSED_PARAMETER") actor: String?,
        @Suppress("UNUSED_PARAMETER") director: String?,
        likelyTvSeries: Boolean,
        out: MutableSet<String>,
    ) {
        try {
            val cands = findVerifiedDoubanSubjects(title, year)
            if (cands.isEmpty()) return
            var cIdx = 0
            while (cIdx < min(2, cands.size) && out.isEmpty()) {
                val cand = cands[cIdx]
                cIdx++
                val bestId = cand.id
                if (bestId.isEmpty()) continue
                val primaryKind = if (cand.isTv || likelyTvSeries) "tv" else "movie"
                val secondaryKind = if ("tv" == primaryKind) "movie" else "tv"
                collectDoubanOfficialPhotosParallel(bestId, primaryKind, secondaryKind, out)
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun collectVerifiedDoubanOfficialLandscape(
        title: String?,
        year: String?,
        @Suppress("UNUSED_PARAMETER") actor: String?,
        @Suppress("UNUSED_PARAMETER") director: String?,
        likelyTvSeries: Boolean,
        out: MutableSet<String>,
        photoType: String,
    ) {
        try {
            val cands = findVerifiedDoubanSubjects(title, year)
            if (cands.isEmpty()) return

            val officialTypes = arrayOf(photoType)
            var cIdx = 0
            while (cIdx < min(2, cands.size) && out.isEmpty()) {
                val cand = cands[cIdx]
                cIdx++
                val bestId = cand.id
                if (bestId.isEmpty()) continue
                val kinds =
                    if (cand.isTv || likelyTvSeries) arrayOf("tv", "movie")
                    else arrayOf("movie", "tv")
                val referer = "https://m.douban.com/movie/subject/$bestId/"
                for (kind in kinds) {
                    for (pType in officialTypes) {
                        if (Thread.currentThread().isInterrupted) return
                        val count = if ("W" == pType) 12 else 16
                        val photosUrl =
                            "https://m.douban.com/rexxar/api/v2/$kind/$bestId/photos?type=$pType&count=$count"
                        val photosJson = httpGetText(photosUrl, referer, true, 2200)
                        val ranked = extractBestDoubanLandscapeUrls(photosJson, pType)
                        if (ranked.isNotEmpty()) {
                            out.addAll(ranked)
                            return
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun collectVerifiedDoubanStillsFallback(
        title: String?,
        year: String?,
        likelyTvSeries: Boolean,
        out: MutableSet<String>,
    ) {
        try {
            val cands = findVerifiedDoubanSubjects(title, year)
            if (cands.isEmpty()) return

            var cIdx = 0
            while (cIdx < min(2, cands.size) && out.isEmpty()) {
                val cand = cands[cIdx]
                cIdx++
                val bestId = cand.id
                if (bestId.isEmpty()) continue
                val kinds =
                    if (cand.isTv || likelyTvSeries) arrayOf("tv", "movie")
                    else arrayOf("movie", "tv")
                val referer = "https://m.douban.com/movie/subject/$bestId/"
                for (kind in kinds) {
                    if (out.isNotEmpty() || Thread.currentThread().isInterrupted) break
                    val photosUrl =
                        "https://m.douban.com/rexxar/api/v2/$kind/$bestId/photos?type=S&count=20"
                    val photosJson = httpGetText(photosUrl, referer, true, 3600)
                    val ranked = extractBestDoubanLandscapeUrls(photosJson, "S")
                    if (ranked.isNotEmpty()) {
                        out.addAll(ranked)
                        return
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun collectVerifiedBilibiliHorizontalCovers(
        title: String?,
        year: String?,
        out: MutableSet<String>,
    ) {
        val normTarget = normalizeForStrictCompare(title)
        if (normTarget.isEmpty()) return
        val normAlt = normalizeForStrictCompare(extractSequelPrefixBeforeSubtitle(title))
        val wantMotionComic = title != null && title.contains("动态漫")
        val targetYear = parseYearInt(year)

        val types = arrayOf("media_bangumi", "media_ft")
        for (type in types) {
            if (Thread.currentThread().isInterrupted) return
            try {
                val url =
                    "https://api.bilibili.com/x/web-interface/search/type?search_type=$type&keyword=" +
                        URLEncoder.encode(title ?: "", "UTF-8")
                val json = httpGetText(url, "https://search.bilibili.com/", false, 2200)
                if (json.isNullOrEmpty()) continue
                val root = JSONObject(json)
                val data = root.optJSONObject("data") ?: continue
                val results = data.optJSONArray("result")
                if (results == null || results.length() == 0) continue

                for (i in 0 until min(5, results.length())) {
                    val item = results.optJSONObject(i) ?: continue
                    val rawItemTitle = item.optString("title", "")
                    val stylesDesc = "${item.optString("styles", "")} ${item.optString("desc", "")}"
                    val candMotionComic =
                        rawItemTitle.contains("动态漫") || stylesDesc.contains("动态漫")
                    if (candMotionComic != wantMotionComic) continue

                    val itemTitle = normalizeForStrictCompare(rawItemTitle)
                    val itemTitleAlt =
                        normalizeForStrictCompare(extractSequelPrefixBeforeSubtitle(rawItemTitle))
                    if (normTarget != itemTitle && normAlt != itemTitle && normTarget != itemTitleAlt) {
                        continue
                    }

                    if (targetYear > 0) {
                        val pubtime = item.optLong("pubtime", 0L)
                        if (pubtime > 0) {
                            val cal = Calendar.getInstance()
                            cal.timeInMillis = pubtime * 1000L
                            val pubYear = cal.get(Calendar.YEAR)
                            if (abs(pubYear - targetYear) > 1) continue
                        }
                    }

                    val before = out.size
                    val coverFields =
                        arrayOf("horizontal_cover_16_9", "horizontal_cover_16_10", "horizontal_cover")
                    for (field in coverFields) {
                        val hCover = normalizeCoverUrl(item.optString(field, ""))
                        if (hCover.isNotEmpty() && !TvClearLogoResolver.isPersonOrAvatarImageUrl(hCover)) {
                            out.add(hCover)
                        }
                    }
                    val eps = item.optJSONArray("eps")
                    if (eps != null) {
                        for (e in 0 until min(3, eps.length())) {
                            val ep = eps.optJSONObject(e) ?: continue
                            val epCover = normalizeCoverUrl(ep.optString("cover", ""))
                            if (epCover.isNotEmpty() &&
                                !TvClearLogoResolver.isPersonOrAvatarImageUrl(epCover)
                            ) {
                                out.add(epCover)
                            }
                        }
                    }
                    if (out.size > before) {
                        return
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    @JvmStatic
    fun parseBingLandscapeCandidates(
        html: String?,
        targetTitle: String?,
        targetYear: String?,
    ): List<String> =
        ImmersiveScraperBingAndHttpSupport.parseBingLandscapeCandidates(
            html,
            targetTitle,
            targetYear,
        )

    @JvmStatic
    fun matchesBingLandscapeCaption(
        rawCap: String?,
        cleanTitle: String?,
        targetYear: Int,
        wantMotionComic: Boolean,
        imageUrl: String?,
    ): Boolean =
        ImmersiveScraperBingAndHttpSupport.matchesBingLandscapeCaption(
            rawCap,
            cleanTitle,
            targetYear,
            wantMotionComic,
            imageUrl,
        )

    @JvmStatic
    fun collectBingLandscapeFallback(
        cleanTitle: String?,
        cleanYear: String?,
        out: MutableSet<String>,
    ) {
        ImmersiveScraperBingAndHttpSupport.collectBingLandscapeFallback(cleanTitle, cleanYear, out)
    }

    private fun parseYearInt(y: String?): Int = KinoImmersiveFactAndCastSupport.parseYearInt(y)

    private fun normalizeCoverUrl(raw: String?): String =
        KinoImmersiveFactAndCastSupport.normalizeCoverUrl(raw)

    @JvmStatic
    fun httpGetText(urlStr: String?, referer: String?, mobileUa: Boolean, timeoutMs: Int): String? =
        ImmersiveScraperBingAndHttpSupport.httpGetText(urlStr, referer, mobileUa, timeoutMs)

    @JvmStatic
    fun downloadImageBytes(ctx: Context?, urlStr: String?, timeoutMs: Int): ByteArray? =
        ImmersiveScraperBingAndHttpSupport.downloadImageBytes(ctx, urlStr, timeoutMs)
}
