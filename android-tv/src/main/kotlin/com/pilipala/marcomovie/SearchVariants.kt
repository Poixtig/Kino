// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern

/** Keep the first useful response; expand sequel numeral forms so '2' also matches 'II' / '第二季'. */
internal object SearchVariants {
    private val ROMAN = arrayOf("", "", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX")
    private val CN_NUM = arrayOf("", "", "二", "三", "四", "五", "六", "七", "八", "九")

    private val TRAILING_ARABIC_SEQUEL =
        Pattern.compile(
            "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·]{0,18}?[\\u4e00-\\u9fa5A-Za-z])\\s*([2-9])\\s*$",
        )
    private val EMBEDDED_ARABIC_SEQUEL =
        Pattern.compile(
            "^([\\u4e00-\\u9fa5]{2,14})\\s*([2-9])\\s*([：:·\\-—\\s]*[\\u4e00-\\u9fa5]{2,14})$",
        )
    private val TRAILING_ROMAN_SEQUEL =
        Pattern.compile(
            "(?i)^([\\u4e00-\\u9fa5]{2,16})\\s*(VIII|VII|III|IX|IV|VI|II|V)\\s*([：:·\\-—\\s]*[\\u4e00-\\u9fa5]{0,14})\\s*$",
        )
    private val EXPLICIT_CN_SEASON =
        Pattern.compile(
            "^([\\u4e00-\\u9fa5A-Za-z]{2,16})\\s*第\\s*([二三四五六七八九2-9])\\s*[季部]\\s*$",
        )
    private val COMIC_OR_DERIVATIVE_PATTERN =
        Pattern.compile("(短漫|漫剧|动态漫|漫画|有声漫|爽文短剧|女频短剧|男频短剧|解说|速看|一口气看完)")
    private val ROMAN_CANON_PATTERNS = arrayOfNulls<Pattern>(ROMAN.size)
    private val CN_NUM_CANON_PATTERNS = arrayOfNulls<Pattern>(CN_NUM.size)
    private val ARABIC_SEASON_CANON = Pattern.compile("第\\s*([2-9])\\s*[季部]")
    private val EN_SEASON_N_CANON =
        Pattern.compile("(?i)(?<=[\\u4e00-\\u9fa5])\\s*(?:season\\s*0*|s0*)([2-9])(?![0-9A-Za-z])")
    private val CN_SEASON_1_CANON = Pattern.compile("第\\s*[一1]\\s*[季部]")
    private val EN_SEASON_1_CANON =
        Pattern.compile("(?i)(?<=[\\u4e00-\\u9fa5])\\s*(?:season\\s*0*1|s0*1)(?![0-9A-Za-z])")
    private val PUNCT_CANON =
        Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/\\\\]")
    private val RES_SUFFIX = Pattern.compile("(?i).*(?:1080|720|2160|4k)$")
    private val LEADING_SEP = Pattern.compile("^[：:·\\-—\\s]+")

    init {
        for (i in 2 until ROMAN.size) {
            ROMAN_CANON_PATTERNS[i] =
                Pattern.compile("([\\u4e00-\\u9fa5])\\s*${ROMAN[i]}(?![A-Za-z])")
        }
        for (i in 2 until CN_NUM.size) {
            CN_NUM_CANON_PATTERNS[i] = Pattern.compile("第\\s*${CN_NUM[i]}\\s*[季部]")
        }
    }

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
        return s.replace("Ⅷ", "VIII")
            .replace("Ⅶ", "VII")
            .replace("Ⅵ", "VI")
            .replace("Ⅳ", "IV")
            .replace("Ⅸ", "IX")
            .replace("Ⅲ", "III")
            .replace("Ⅱ", "II")
            .replace("Ⅴ", "V")
    }

    private fun romanToInt(r: String?): Int {
        if (r == null) return 0
        val u = r.trim().uppercase(Locale.ROOT)
        for (i in 2 until ROMAN.size) {
            if (ROMAN[i] == u) return i
        }
        return 0
    }

    private fun cnOrDigitToInt(s: String?): Int {
        if (s.isNullOrBlank()) return 0
        val c = s.trim()[0]
        if (c in '2'..'9') return c - '0'
        for (i in 2 until CN_NUM.size) {
            if (CN_NUM[i][0] == c) return i
        }
        return 0
    }

    /**
     * Expand sequel numeral forms (e.g. "斗罗大陆2" -> ["斗罗大陆2", "斗罗大陆II", "斗罗大陆第二季", "斗罗大陆二"]) so
     * literal-substring CMS/netdisk spiders return the canonical anime/series instead of only
     * comic-drama spin-offs.
     */
    @JvmStatic
    fun sequelVariants(query: String?): List<String> {
        if (query == null) return emptyList()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>()
        out.add(trimmed)
        val norm = normalizeUnicodeRoman(trimmed)
        if (norm != trimmed) out.add(norm)

        val mTrail = TRAILING_ARABIC_SEQUEL.matcher(norm)
        if (mTrail.matches()) {
            val prefix = (mTrail.group(1) ?: "").trim()
            val n = (mTrail.group(2) ?: "0")[0] - '0'
            if (n in 2..9 && !RES_SUFFIX.matcher(prefix).matches()) {
                out.add(prefix + ROMAN[n])
                out.add("${prefix}第${CN_NUM[n]}季")
                out.add(prefix + CN_NUM[n])
            }
            return ArrayList(out)
        }

        val mEmbed = EMBEDDED_ARABIC_SEQUEL.matcher(norm)
        if (mEmbed.matches()) {
            val prefix = (mEmbed.group(1) ?: "").trim()
            val n = (mEmbed.group(2) ?: "0")[0] - '0'
            val suffix = (mEmbed.group(3) ?: "").trim()
            val cleanSuffix = LEADING_SEP.matcher(suffix).replaceFirst("")
            if (n in 2..9) {
                out.add(prefix + ROMAN[n] + cleanSuffix)
                out.add(prefix + ROMAN[n])
            }
            return ArrayList(out)
        }

        val mRoman = TRAILING_ROMAN_SEQUEL.matcher(norm)
        if (mRoman.matches()) {
            val prefix = (mRoman.group(1) ?: "").trim()
            val n = romanToInt(mRoman.group(2))
            val suffix = (mRoman.group(3) ?: "").trim()
            val cleanSuffix = LEADING_SEP.matcher(suffix).replaceFirst("")
            if (n in 2..9) {
                if (cleanSuffix.isEmpty()) {
                    out.add("$prefix$n")
                    out.add("${prefix}第${CN_NUM[n]}季")
                } else {
                    out.add("$prefix$n$cleanSuffix")
                    out.add("$prefix$n")
                }
            }
            return ArrayList(out)
        }

        val mSeason = EXPLICIT_CN_SEASON.matcher(norm)
        if (mSeason.matches()) {
            val prefix = (mSeason.group(1) ?: "").trim()
            val n = cnOrDigitToInt(mSeason.group(2))
            if (n in 2..9) {
                out.add("$prefix$n")
                out.add(prefix + ROMAN[n])
            }
        }
        return ArrayList(out)
    }

    @JvmStatic
    fun mergeTerms(query: String?, baseTerms: List<String>?): List<String> {
        val merged = LinkedHashSet<String>(sequelVariants(query))
        if (baseTerms != null) {
            for (t in baseTerms) {
                if (!t.isNullOrBlank()) merged.add(t.trim())
            }
        }
        return ArrayList(merged)
    }

    @JvmStatic
    fun wantsComicOrShortDrama(query: String?): Boolean {
        if (query.isNullOrEmpty()) return false
        return COMIC_OR_DERIVATIVE_PATTERN.matcher(query).find() || query.contains("短剧")
    }

    @JvmStatic
    @JvmOverloads
    fun isComicOrShortDrama(v: Cms.Video?, siteName: String? = ""): Boolean {
        if (v == null) return false
        val tag = v.tag ?: ""
        val title = v.title ?: ""
        val remarks = v.remarks ?: ""
        if (COMIC_OR_DERIVATIVE_PATTERN.matcher(tag).find() || tag.contains("短剧")) return true
        if (COMIC_OR_DERIVATIVE_PATTERN.matcher(title).find()) return true
        if (COMIC_OR_DERIVATIVE_PATTERN.matcher(remarks).find()) return true
        if (!siteName.isNullOrEmpty()) {
            if (siteName.contains("短漫") || siteName.contains("漫剧")) return true
        }
        return false
    }

    @JvmStatic
    fun canonicalSearchKey(text: String?): String {
        if (text == null) return ""
        var s = normalizeUnicodeRoman(text.trim())
        // Canonicalize Roman sequel numerals after CJK into Arabic digits for fair comparison
        for (i in ROMAN.size - 1 downTo 2) {
            if (s.contains(ROMAN[i])) {
                val p = ROMAN_CANON_PATTERNS[i]
                if (p != null) s = p.matcher(s).replaceAll("$1$i")
            }
        }
        if (s.indexOf('第') >= 0) {
            for (i in 2 until CN_NUM.size) {
                if (s.contains(CN_NUM[i])) {
                    val p = CN_NUM_CANON_PATTERNS[i]
                    if (p != null) s = p.matcher(s).replaceAll(i.toString())
                }
            }
            s = ARABIC_SEASON_CANON.matcher(s).replaceAll("$1")
            s = CN_SEASON_1_CANON.matcher(s).replaceAll("")
        }
        if (s.indexOf('s') >= 0 || s.indexOf('S') >= 0) {
            s = EN_SEASON_N_CANON.matcher(s).replaceAll("$1")
            s = EN_SEASON_1_CANON.matcher(s).replaceAll("")
        }
        return PUNCT_CANON.matcher(s.lowercase(Locale.ROOT)).replaceAll("")
    }

    private fun scoreVideoPrecomputed(
        qKey: String,
        allowComic: Boolean,
        v: Cms.Video?,
        siteName: String?,
        preferredSite: Boolean,
    ): Int {
        if (v == null) return Int.MIN_VALUE / 2
        var score = if (preferredSite) 180 else 0
        val tKey = canonicalSearchKey(v.title)
        var titleScore = 0
        if (qKey.isNotEmpty() && tKey.isNotEmpty()) {
            titleScore =
                when {
                    tKey == qKey -> 320
                    tKey.startsWith(qKey) -> 240
                    tKey.contains(qKey) -> 140
                    else -> 0
                }
        }
        if (qKey.isNotEmpty() && !v.aliases.isNullOrEmpty()) {
            for (i in 0 until v.aliases.size) {
                val aKey = canonicalSearchKey(v.aliases[i])
                if (aKey.isEmpty()) continue
                if (aKey == qKey) {
                    titleScore = maxOf(titleScore, 320)
                    break
                } else if (aKey.startsWith(qKey)) {
                    titleScore = maxOf(titleScore, 240)
                } else if (aKey.contains(qKey)) {
                    titleScore = maxOf(titleScore, 140)
                }
            }
        }
        score += titleScore
        val tag = v.tag ?: ""
        if (tag.contains("动漫") || tag.contains("番") || tag.contains("剧") || tag.contains("影")) {
            if (!isComicOrShortDrama(v, siteName)) score += 45
        }
        if (!allowComic && isComicOrShortDrama(v, siteName)) {
            score -= 600
        }
        return score
    }

    @JvmStatic
    fun rankVideos(query: String?, videos: MutableList<Cms.Video>?, siteName: String?) {
        if (videos == null || videos.size <= 1) return
        val qKey = canonicalSearchKey(query)
        val allowComic = wantsComicOrShortDrama(query)
        val n = videos.size
        val copy = ArrayList(videos)
        val scores = IntArray(n)
        val indices = Array(n) { it }
        for (i in 0 until n) {
            scores[i] = scoreVideoPrecomputed(qKey, allowComic, copy[i], siteName, false)
        }
        indices.sortWith { ia, ib -> scores[ib].compareTo(scores[ia]) }
        for (i in 0 until n) {
            videos[i] = copy[indices[i]]
        }
    }

    private fun applyVideoRanking(
        query: String?,
        matches: VideoMatch?,
        videos: MutableList<Cms.Video>?,
    ) {
        if (videos == null || videos.size <= 1) return
        if (matches is VideoRanker) {
            matches.rank(videos, "")
        } else {
            rankVideos(query, videos, "")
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
        var failure: Exception? = null
        var attempts = 0
        val sequelSet = LinkedHashSet(sequelVariants(query))
        val hasSequelForms = sequelSet.size > 1
        val allowComic = wantsComicOrShortDrama(query)

        val merged = ArrayList<Cms.Video>()
        val ids = LinkedHashSet<String>()
        var foundPrimaryMedia = false

        for (term in variants) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (++attempts > 3) break
            try {
                val batch = fetch.get(term)
                if (batch != null) {
                    for (v in batch) {
                        if (v != null &&
                            !v.id.isNullOrEmpty() &&
                            !v.id.startsWith("msearch:") &&
                            (matches == null || matches.test(v)) &&
                            ids.add(v.id)
                        ) {
                            merged.add(v)
                            if (allowComic || !isComicOrShortDrama(v)) {
                                foundPrimaryMedia = true
                            }
                        }
                    }
                }
                if (merged.isNotEmpty() && foundPrimaryMedia) {
                    applyVideoRanking(query, matches, merged)
                    return merged
                }
                if (merged.isNotEmpty() && !hasSequelForms) {
                    applyVideoRanking(query, matches, merged)
                    return merged
                }
            } catch (e: SearchCoordinator.VerificationRequiredException) {
                throw e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: Exception) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                failure = e
            }
        }
        if (merged.isNotEmpty()) {
            applyVideoRanking(query, matches, merged)
            return merged
        }
        if (failure != null) throw failure
        return emptyList()
    }
}
