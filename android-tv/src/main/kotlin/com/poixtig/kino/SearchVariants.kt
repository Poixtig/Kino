// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale

/**
 * Expands sequel numeral variants (Arabic / Roman / Chinese season notation), normalizes
 * search comparison keys, ranks search hits while demoting unrequested comic/short-drama
 * derivatives, and executes variant search loops with early termination.
 */
internal object SearchVariants {
    private val ROMAN_BY_NUM = arrayOf("", "", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX")
    private val CJK_BY_NUM = arrayOf("", "", "二", "三", "四", "五", "六", "七", "八", "九")

    private val UNICODE_ROMAN_MAP = listOf(
        "Ⅷ" to "VIII",
        "Ⅶ" to "VII",
        "Ⅵ" to "VI",
        "Ⅳ" to "IV",
        "Ⅸ" to "IX",
        "Ⅲ" to "III",
        "Ⅱ" to "II",
        "Ⅴ" to "V",
    )

    private val TRAILING_ARABIC_RX =
        Regex("^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·]{0,18}?[\\u4e00-\\u9fa5A-Za-z])\\s*([2-9])\\s*$")
    private val EMBEDDED_ARABIC_RX =
        Regex("^([\\u4e00-\\u9fa5]{2,14})\\s*([2-9])\\s*([：:·\\-—\\s]*[\\u4e00-\\u9fa5]{2,14})$")
    private val TRAILING_ROMAN_RX =
        Regex("(?i)^([\\u4e00-\\u9fa5]{2,16})\\s*(VIII|VII|III|IX|IV|VI|II|V)\\s*([：:·\\-—\\s]*[\\u4e00-\\u9fa5]{0,14})\\s*$")
    private val EXPLICIT_CJK_SEASON_RX =
        Regex("^([\\u4e00-\\u9fa5A-Za-z]{2,16})\\s*第\\s*([二三四五六七八九2-9])\\s*[季部]\\s*$")
    private val DERIVATIVE_RX =
        Regex("(短漫|漫剧|动态漫|漫画|有声漫|爽文短剧|女频短剧|男频短剧|解说|速看|一口气看完)")

    private val ROMAN_CANON_RX: List<Pair<Int, Regex>> =
        (9 downTo 2).map { n -> n to Regex("([\\u4e00-\\u9fa5])\\s*${ROMAN_BY_NUM[n]}(?![A-Za-z])") }
    private val CJK_SEASON_CANON_RX: List<Pair<Int, Regex>> =
        (2..9).map { n -> n to Regex("第\\s*${CJK_BY_NUM[n]}\\s*[季部]") }

    private val ARABIC_SEASON_RX = Regex("第\\s*([2-9])\\s*[季部]")
    private val EN_SEASON_N_RX =
        Regex("(?i)(?<=[\\u4e00-\\u9fa5])\\s*(?:season\\s*0*|s0*)([2-9])(?![0-9A-Za-z])")
    private val CJK_SEASON_1_RX = Regex("第\\s*[一1]\\s*[季部]")
    private val EN_SEASON_1_RX =
        Regex("(?i)(?<=[\\u4e00-\\u9fa5])\\s*(?:season\\s*0*1|s0*1)(?![0-9A-Za-z])")
    private val PUNCT_STRIP_RX =
        Regex("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/\\\\]")
    private val RES_SUFFIX_RX = Regex("(?i).*(?:1080|720|2160|4k)$")
    private val LEADING_SEP_RX = Regex("^[：:·\\-—\\s]+")

    fun interface Match {
        fun test(title: String?): Boolean
    }

    fun interface VideoMatch {
        fun test(video: Cms.Video?): Boolean
    }

    fun interface Fetch {
        @Throws(Exception::class)
        fun get(term: String): List<Cms.Video>?
    }

    interface VideoRanker {
        fun rank(videos: MutableList<Cms.Video>, siteName: String)
    }

    @JvmStatic
    fun normalizeUnicodeRoman(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        var out: String = s
        for ((src, dst) in UNICODE_ROMAN_MAP) {
            if (out.contains(src)) out = out.replace(src, dst)
        }
        return out
    }

    @JvmStatic
    fun sequelVariants(query: String?): List<String> {
        val trimmed = query?.trim().orEmpty()
        if (trimmed.isEmpty()) return emptyList()

        val variants = LinkedHashSet<String>()
        variants.add(trimmed)
        val normalized = normalizeUnicodeRoman(trimmed)
        variants.add(normalized)

        TRAILING_ARABIC_RX.matchEntire(normalized)?.let { m ->
            val prefix = m.groupValues[1].trim()
            val num = m.groupValues[2].firstOrNull()?.digitToIntOrNull() ?: 0
            if (num in 2..9 && !RES_SUFFIX_RX.matches(prefix)) {
                variants.add(prefix + ROMAN_BY_NUM[num])
                variants.add("${prefix}第${CJK_BY_NUM[num]}季")
                variants.add(prefix + CJK_BY_NUM[num])
            }
            return ArrayList(variants)
        }

        EMBEDDED_ARABIC_RX.matchEntire(normalized)?.let { m ->
            val prefix = m.groupValues[1].trim()
            val num = m.groupValues[2].firstOrNull()?.digitToIntOrNull() ?: 0
            val suffix = m.groupValues[3].trim().replaceFirst(LEADING_SEP_RX, "")
            if (num in 2..9) {
                variants.add(prefix + ROMAN_BY_NUM[num] + suffix)
                variants.add(prefix + ROMAN_BY_NUM[num])
            }
            return ArrayList(variants)
        }

        TRAILING_ROMAN_RX.matchEntire(normalized)?.let { m ->
            val prefix = m.groupValues[1].trim()
            val num = parseRoman(m.groupValues[2])
            val suffix = m.groupValues[3].trim().replaceFirst(LEADING_SEP_RX, "")
            if (num in 2..9) {
                if (suffix.isEmpty()) {
                    variants.add("$prefix$num")
                    variants.add("${prefix}第${CJK_BY_NUM[num]}季")
                } else {
                    variants.add("$prefix$num$suffix")
                    variants.add("$prefix$num")
                }
            }
            return ArrayList(variants)
        }

        EXPLICIT_CJK_SEASON_RX.matchEntire(normalized)?.let { m ->
            val prefix = m.groupValues[1].trim()
            val num = parseCjkOrDigit(m.groupValues[2])
            if (num in 2..9) {
                variants.add("$prefix$num")
                variants.add(prefix + ROMAN_BY_NUM[num])
            }
        }
        return ArrayList(variants)
    }

    @JvmStatic
    fun mergeTerms(query: String?, baseTerms: List<String>?): List<String> {
        val merged = LinkedHashSet(sequelVariants(query))
        baseTerms?.forEach { term ->
            val clean = term.trim()
            if (clean.isNotEmpty()) merged.add(clean)
        }
        return ArrayList(merged)
    }

    @JvmStatic
    fun wantsComicOrShortDrama(query: String?): Boolean {
        if (query.isNullOrEmpty()) return false
        return DERIVATIVE_RX.containsMatchIn(query) || query.contains("短剧")
    }

    @JvmStatic
    @JvmOverloads
    fun isComicOrShortDrama(v: Cms.Video?, siteName: String? = ""): Boolean {
        if (v == null) return false
        val tag = v.tag.orEmpty()
        val title = v.title.orEmpty()
        val remarks = v.remarks.orEmpty()
        if (DERIVATIVE_RX.containsMatchIn(tag) || tag.contains("短剧")) return true
        if (DERIVATIVE_RX.containsMatchIn(title) || DERIVATIVE_RX.containsMatchIn(remarks)) return true
        return !siteName.isNullOrEmpty() && (siteName.contains("短漫") || siteName.contains("漫剧"))
    }

    @JvmStatic
    fun canonicalSearchKey(text: String?): String {
        if (text == null) return ""
        var s = normalizeUnicodeRoman(text.trim())
        for ((num, rx) in ROMAN_CANON_RX) {
            if (s.contains(ROMAN_BY_NUM[num])) {
                s = rx.replace(s, "$1$num")
            }
        }
        if ('第' in s) {
            for ((num, rx) in CJK_SEASON_CANON_RX) {
                if (s.contains(CJK_BY_NUM[num])) {
                    s = rx.replace(s, num.toString())
                }
            }
            s = ARABIC_SEASON_RX.replace(s, "$1")
            s = CJK_SEASON_1_RX.replace(s, "")
        }
        if ('s' in s || 'S' in s) {
            s = EN_SEASON_N_RX.replace(s, "$1")
            s = EN_SEASON_1_RX.replace(s, "")
        }
        return s.lowercase(Locale.ROOT).replace(PUNCT_STRIP_RX, "")
    }

    @JvmStatic
    fun rankVideos(query: String?, videos: MutableList<Cms.Video>?, siteName: String?) {
        if (videos == null || videos.size <= 1) return
        val queryKey = canonicalSearchKey(query)
        val allowComic = wantsComicOrShortDrama(query)
        val snapshot = ArrayList(videos)
        val scores = IntArray(snapshot.size) { idx ->
            scoreVideo(queryKey, allowComic, snapshot[idx], siteName, preferredSite = false)
        }
        val order = Array(snapshot.size) { it }
        order.sortWith { a, b -> scores[b].compareTo(scores[a]) }
        for (i in order.indices) {
            videos[i] = snapshot[order[i]]
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun run(
        query: String?,
        variants: List<String>?,
        matches: Match?,
        fetch: Fetch,
    ): List<Cms.Video> =
        runVideos(query, variants, { v -> v != null && (matches == null || matches.test(v.title)) }, fetch)

    @JvmStatic
    @Throws(Exception::class)
    fun runVideos(
        query: String?,
        variants: List<String>?,
        matches: VideoMatch?,
        fetch: Fetch,
    ): List<Cms.Video> {
        if (variants.isNullOrEmpty()) return emptyList()

        val hasSequelForms = sequelVariants(query).size > 1
        val allowComic = wantsComicOrShortDrama(query)
        val collected = ArrayList<Cms.Video>()
        val seenIds = LinkedHashSet<String>()
        var foundPrimary = false
        var lastError: Exception? = null

        var attempts = 0
        for (term in variants) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (++attempts > MAX_VARIANT_ATTEMPTS) break
            try {
                val batch = fetch.get(term)
                if (batch != null) {
                    for (video in batch) {
                        val id = video.id
                        if (!id.isNullOrEmpty() &&
                            !id.startsWith("msearch:") &&
                            (matches == null || matches.test(video)) &&
                            seenIds.add(id)
                        ) {
                            collected.add(video)
                            if (allowComic || !isComicOrShortDrama(video)) {
                                foundPrimary = true
                            }
                        }
                    }
                }
                if (collected.isNotEmpty() && (foundPrimary || !hasSequelForms)) {
                    rankWithCallback(query, matches, collected)
                    return collected
                }
            } catch (ex: SearchCoordinator.VerificationRequiredException) {
                throw ex
            } catch (ex: InterruptedException) {
                Thread.currentThread().interrupt()
                throw ex
            } catch (ex: Exception) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                lastError = ex
            }
        }

        if (collected.isNotEmpty()) {
            rankWithCallback(query, matches, collected)
            return collected
        }
        if (lastError != null) throw lastError
        return emptyList()
    }

    private fun rankWithCallback(
        query: String?,
        matches: VideoMatch?,
        videos: MutableList<Cms.Video>,
    ) {
        if (videos.size <= 1) return
        if (matches is VideoRanker) {
            matches.rank(videos, "")
        } else {
            rankVideos(query, videos, "")
        }
    }

    private fun scoreVideo(
        queryKey: String,
        allowComic: Boolean,
        video: Cms.Video?,
        siteName: String?,
        preferredSite: Boolean,
    ): Int {
        if (video == null) return Int.MIN_VALUE / 2
        var score = if (preferredSite) 180 else 0
        var bestTitleScore = matchTitleScore(queryKey, canonicalSearchKey(video.title))

        if (queryKey.isNotEmpty() && !video.aliases.isNullOrEmpty()) {
            for (alias in video.aliases) {
                bestTitleScore = maxOf(bestTitleScore, matchTitleScore(queryKey, canonicalSearchKey(alias)))
                if (bestTitleScore == 320) break
            }
        }
        score += bestTitleScore

        val isDerivative = isComicOrShortDrama(video, siteName)
        val tag = video.tag.orEmpty()
        if (!isDerivative &&
            (tag.contains("动漫") || tag.contains("番") || tag.contains("剧") || tag.contains("影"))
        ) {
            score += 45
        }
        if (!allowComic && isDerivative) {
            score -= 600
        }
        return score
    }

    private fun matchTitleScore(queryKey: String, candidateKey: String): Int {
        if (queryKey.isEmpty() || candidateKey.isEmpty()) return 0
        return when {
            candidateKey == queryKey -> 320
            candidateKey.startsWith(queryKey) -> 240
            candidateKey.contains(queryKey) -> 140
            else -> 0
        }
    }

    private fun parseRoman(raw: String?): Int {
        val upper = raw?.trim()?.uppercase(Locale.ROOT) ?: return 0
        return ROMAN_BY_NUM.indexOf(upper).takeIf { it >= 2 } ?: 0
    }

    private fun parseCjkOrDigit(raw: String?): Int {
        val ch = raw?.trim()?.firstOrNull() ?: return 0
        if (ch in '2'..'9') return ch - '0'
        for (i in 2 until CJK_BY_NUM.size) {
            if (CJK_BY_NUM[i][0] == ch) return i
        }
        return 0
    }

    private const val MAX_VARIANT_ATTEMPTS: Int = 3
}
