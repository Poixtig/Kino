// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.min

/**
 * Shared precompiled regex registry and low-allocation text normalization helpers for
 * [TvSeriesScraper], [ImmersiveMetadataScraper], [TvClearLogoResolver], [TvTmdbArtworkClient],
 * [DandanplayProvider], and [LiveEpgService].
 *
 * Eliminates repeated per-call `Pattern.compile`, `String.replaceAll`, and `String.matches`
 * allocations on 32-bit Android TV devices.
 */
object KinoScraperTextNormalizer {
    // -------------------------------------------------------------------------
    // Shared whitespace / punctuation / cleanup patterns
    // -------------------------------------------------------------------------
    private val CNTRL_PAT: Pattern = Pattern.compile("[\\p{Cntrl}]+")
    private val ASCII_CNTRL_PAT: Pattern = Pattern.compile("[\\u0000-\\u001f]")
    private val MULTI_WS_PAT: Pattern = Pattern.compile("\\s+")
    private val MULTI_SPACE_2_PAT: Pattern = Pattern.compile("\\s{2,}")
    private val DOTS_UNDERSCORES_PAT: Pattern = Pattern.compile("[._]+")
    private val UNDERSCORES_PAT: Pattern = Pattern.compile("[_]+")
    private val EMPTY_BRACKETS_PADDED_PAT: Pattern =
        Pattern.compile("\\s*[\\[【(（]\\s*[\\]】)）]\\s*")
    private val EMPTY_BRACKETS_PAT: Pattern = Pattern.compile("[\\[【(（]\\s*[\\]】)）]")
    private val MULTI_DOT_SEP_PAT: Pattern = Pattern.compile("(?:\\s*[.·•]+\\s*){2,}")
    private val ANY_DOT_SEP_PAT: Pattern = Pattern.compile("(?:\\s*[.·•]+\\s*)+")
    private val PADDED_DOT_PAT: Pattern = Pattern.compile("\\s*\\.\\s*")
    private val PADDED_AMP_PAT: Pattern = Pattern.compile("\\s*&\\s*")
    private val TRAILING_HYPHEN_PAT: Pattern = Pattern.compile("\\s*-\\s*(?=-|$)")
    private val EDGE_PUNCT_EP_PAT: Pattern =
        Pattern.compile("^\\s*[-·._]+\\s*|\\s*[-·._]+\\s*$")
    private val EDGE_PUNCT_SKEL_PAT: Pattern =
        Pattern.compile("^\\s*[-·._&]+\\s*|\\s*[-·._&]+\\s*$")
    private val EDGE_PUNCT_LINE_PAT: Pattern =
        Pattern.compile("^\\s*[-·|]+\\s*|\\s*[-·|]+\\s*$")
    private val EDGE_PUNCT_BASE_PAT: Pattern =
        Pattern.compile("^[\\s._\\-·•:：/]+|[\\s._\\-·•:：/]+$")
    private val LEADING_SEP_PAT: Pattern = Pattern.compile("^[\\s._\\-·:：]+")
    private val TRAILING_CUT_SEP_PAT: Pattern = Pattern.compile("[\\s._\\-·•:：/\\[【(（]+$")
    private val TRAILING_BILINGUAL_DELIM_PAT: Pattern = Pattern.compile("[\\s\\-:：/]+$")
    private val TRAILING_LENTICULAR_PAT: Pattern = Pattern.compile("【[^】]{4,}】$")
    private val TRAILING_SHARE_BRACKET_PAT: Pattern =
        Pattern.compile("\\s*\\[[^\\]]*(?:网盘|分享|盘|目录|合集)[^\\]]*]\\s*$")
    private val NON_WORD_PUNCT_PAT: Pattern = Pattern.compile("[0-9\\s\\p{Punct}_\\-]+")
    private val CLOUD_DRIVE_WORDS_PAT: Pattern =
        Pattern.compile(
            "(?i)(?:阿里云?盘|夸克网盘|夸克资源|夸克|百度云?网?盘|迅雷云?盘|115网盘|UC网盘|原盘|高码率?|杜比视界|臻彩|蓝光|全集|合集|内封字幕|外挂字幕|中英字幕|特效字幕|国粤双语)",
        )
    private val HTML_TAG_PAT: Pattern = Pattern.compile("<[^>]*>")
    private val FOUR_DIGIT_YEAR_PAT: Pattern = Pattern.compile("((?:19|20)\\d{2})")
    private val COMPACT_PUNCT_PAT: Pattern =
        Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？【】（）《》「」『』]+")
    private val DANDAN_TITLE_NOISE_PAT: Pattern =
        Pattern.compile(
            "(?i)(?:[\\[【(（][^\\]】)）]*(?:4k|8k|2k|1080p|2160p|720p|hdr|杜比|蓝光|国语|粤语|中字|更新|全\\d+集|完结|连载|hd|bd)[^\\]】)）]*[\\]】)）]|更新至?\\s*\\d+\\s*[集话期]?|全\\s*\\d+\\s*[集话期])",
        )

    // -------------------------------------------------------------------------
    // Precompiled patterns for ImmersiveMetadataScraper
    // -------------------------------------------------------------------------
    @JvmField
    val DOUBAN_SCORE_TEXT_PAT: Pattern =
        Pattern.compile(
            "(?:豆瓣(?:评分)?|Douban(?:\\s*评分)?|评分)\\s*[:：为是]?\\s*([2-9]\\.[0-9]|10\\.0)\\s*分?",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val RT_PERCENT_TEXT_PAT: Pattern =
        Pattern.compile(
            "(?:烂番茄(?:新鲜度|指数|好评率|评分|口碑)?[^0-9%\\n，。；！？]{0,8}|Tomatometer[^0-9%\\n]{0,18}|Rotten\\s*Tomatoes[^0-9%\\n]{0,24})\\s*(\\d{1,3})\\s*%|(\\d{1,3})\\s*%\\s*(?:的)?(?:烂番茄|新鲜度|Tomatometer)",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val WORD_YEAR_PAT: Pattern = Pattern.compile("\\b((?:19|20)\\d{2})\\b")

    @JvmField
    val BING_ALGO_BLOCK_PAT: Pattern =
        Pattern.compile("<li\\s+class=\"b_algo\"[\\s\\S]*?</li>", Pattern.CASE_INSENSITIVE)

    @JvmField
    val BING_RT_PAT: Pattern =
        Pattern.compile(
            "(?:烂番茄(?:新鲜度|指数|好评率|评分|口碑)?[^0-9%\\n，。；！？]{0,8}|Rotten\\s*Tomatoes[^0-9%\\n]{0,28}|Tomatometer[^0-9%\\n]{0,22})\\s*(\\d{1,3})\\s*%|(\\d{1,3})\\s*%\\s*(?:的)?(?:烂番茄|新鲜度|Tomatometer|on\\s+Rotten\\s+Tomatoes)",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val DIRECT_PCT_PAT: Pattern = Pattern.compile("\\b(\\d{1,3})%")

    @JvmField
    val BING_DOUBAN_PAT: Pattern =
        Pattern.compile(
            "(?:豆瓣(?:评分)?|Douban[^0-9\\n]{0,16})\\s*[:：为是]?\\s*([2-9]\\.[0-9])\\s*分?",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val DOUBAN_SUBJECT_ITEM_PAT: Pattern =
        Pattern.compile(
            "<a\\s+href=\"/movie/subject/(\\d+)/\"[^>]*>([\\s\\S]*?)</a>",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val DOUBAN_SUBJECT_TITLE_PAT: Pattern =
        Pattern.compile(
            "<span\\s+class=\"subject-title\"[^>]*>([^<]+)</span>",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val HTML_IMG_SRC_PAT: Pattern = Pattern.compile("src=\"(https?://[^\"]+)\"")

    @JvmField
    val DOUBAN_RATING_ATTR_PAT: Pattern =
        Pattern.compile("data-rating=\"([0-9.]+)\"|<span[^>]*>([2-9]\\.[0-9]|10\\.0)(?:分)?</span>")

    @JvmField
    val META_DESC_PAT: Pattern =
        Pattern.compile(
            "<meta\\s+name=\"description\"\\s+content=\"([^\"]+)\"",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val STANDALONE_YEAR_PAT: Pattern = Pattern.compile("(?<!\\d)(19\\d{2}|20\\d{2})(?!\\d)")

    @JvmField
    val CAST_SPLIT_PAT: Pattern = Pattern.compile("[,，、/|;；]+")

    @JvmField
    val TAG_SPLIT_PAT: Pattern = Pattern.compile("[/,，、;；\\s]+")

    // -------------------------------------------------------------------------
    // Precompiled patterns for TvClearLogoResolver
    // -------------------------------------------------------------------------
    @JvmField
    val TRADITIONAL_LOGO_PAT: Pattern =
        Pattern.compile("(?:繁體|繁体|zh[-_]Hant|traditional\\s+Chinese)", Pattern.CASE_INSENSITIVE)

    // -------------------------------------------------------------------------
    // Precompiled patterns for TvTmdbArtworkClient
    // -------------------------------------------------------------------------
    @JvmField
    val TRAILING_ARC_PAT: Pattern =
        Pattern.compile("[\\s·:：\\-—]+(?:[^\\s·:：\\-—]{2,8}篇)$")

    @JvmField
    val TRAILING_TITLE_DELIM_PAT: Pattern = Pattern.compile("[\\s·:：\\-—]+$")

    @JvmField
    val GENERIC_SEASON_NAME_PAT: Pattern =
        Pattern.compile(
            "(?i)^(?:第\\s*[\\d一二三四五六七八九十]+\\s*[季部期]|season\\s*\\d+|特别篇|specials?)$",
        )

    @JvmField
    val ARC_SPLIT_PAT: Pattern = Pattern.compile("[/、|•]+")

    @JvmField
    val RESOLUTION_SUFFIX_PAT: Pattern = Pattern.compile("(?i).*(?:1080|720|2160|4k)$")

    @JvmField
    val CN_FIRST_SEASON_PAT: Pattern = Pattern.compile("[\\s·:：\\-—]*第\\s*[一1]\\s*[季部]")

    @JvmField
    val EN_FIRST_SEASON_PAT: Pattern =
        Pattern.compile("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*0*1\\b|\\bS0*1\\b)")

    @JvmField
    val NUMERIC_TITLE_PAT: Pattern = Pattern.compile("[0-9][0-9 :./-]*")

    @JvmField
    val ALNUM_KEY_STRIP_PAT: Pattern = Pattern.compile("[\\p{M}\\p{P}\\p{S}\\s]+")

    @JvmField
    val ENGLISH_KEY_PAT: Pattern = Pattern.compile("[a-z0-9]*[a-z][a-z0-9]*")

    // -------------------------------------------------------------------------
    // Precompiled patterns for DandanplayProvider & LiveEpgService
    // -------------------------------------------------------------------------
    @JvmField
    val XML_DANMU_FALLBACK_PAT: Pattern =
        Pattern.compile(
            "<d\\b[^>]*\\bp\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</d>",
            Pattern.CASE_INSENSITIVE,
        )

    @JvmField
    val LINE_SPLIT_PAT: Pattern = Pattern.compile("\\r?\\n")

    @JvmField
    val YMD_DATE_PAT: Pattern = Pattern.compile("(\\d{4})[-/.]?(\\d{2})[-/.]?(\\d{2})")

    @JvmField
    val FLUSSONIC_PLAYLIST_PAT: Pattern = Pattern.compile("/(?:index|video|playlist)\\.m3u8")

    @JvmField
    val URL_LIST_SPLIT_PAT: Pattern = Pattern.compile("[,\\s]+")

    // -------------------------------------------------------------------------
    // Hot text-normalization helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun collapseSpaces(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return MULTI_WS_PAT.matcher(raw).replaceAll(" ").trim()
    }

    @JvmStatic
    fun collapseMultiSpaces(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return MULTI_SPACE_2_PAT.matcher(raw).replaceAll(" ")
    }

    @JvmStatic
    fun stripAllSpaces(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return MULTI_WS_PAT.matcher(raw).replaceAll("")
    }

    @JvmStatic
    fun replaceControlWithSpace(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return CNTRL_PAT.matcher(raw).replaceAll(" ")
    }

    @JvmStatic
    fun stripAsciiControl(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return ASCII_CNTRL_PAT.matcher(raw).replaceAll("")
    }

    @JvmStatic
    fun replaceDotsAndUnderscores(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return DOTS_UNDERSCORES_PAT.matcher(raw).replaceAll(" ")
    }

    @JvmStatic
    fun stripEmptyBracketsPadded(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return EMPTY_BRACKETS_PADDED_PAT.matcher(raw).replaceAll(" ")
    }

    @JvmStatic
    fun normalizeReadableEpisodePunctuation(raw: String): String {
        var s = EMPTY_BRACKETS_PAT.matcher(raw).replaceAll(" ")
        s = UNDERSCORES_PAT.matcher(s).replaceAll(" ")
        s = MULTI_DOT_SEP_PAT.matcher(s).replaceAll(" · ")
        s = PADDED_DOT_PAT.matcher(s).replaceAll(" ")
        s = PADDED_AMP_PAT.matcher(s).replaceAll(" ")
        s = TRAILING_HYPHEN_PAT.matcher(s).replaceAll(" ")
        s = EDGE_PUNCT_EP_PAT.matcher(s).replaceAll("")
        return MULTI_WS_PAT.matcher(s).replaceAll(" ").trim()
    }

    @JvmStatic
    fun normalizeSkeletonPunctuation(raw: String): String {
        var s = ANY_DOT_SEP_PAT.matcher(raw).replaceAll(" ")
        s = EDGE_PUNCT_SKEL_PAT.matcher(s).replaceAll("")
        return MULTI_WS_PAT.matcher(s).replaceAll(" ").trim()
    }

    @JvmStatic
    fun stripLeadingSeparators(raw: String): String =
        LEADING_SEP_PAT.matcher(raw).replaceAll("").trim()

    @JvmStatic
    fun stripTrailingCutSeparators(raw: String): String =
        TRAILING_CUT_SEP_PAT.matcher(raw).replaceAll("").trim()

    @JvmStatic
    fun stripTrailingBilingualDelim(raw: String): String =
        TRAILING_BILINGUAL_DELIM_PAT.matcher(raw).replaceAll("").trim()

    @JvmStatic
    fun stripEdgeBaseSeparators(raw: String): String =
        EDGE_PUNCT_BASE_PAT.matcher(raw).replaceAll("").trim()

    @JvmStatic
    fun cleanShareLineDecorators(raw: String): String {
        var s = raw
        val withoutLenticular = TRAILING_LENTICULAR_PAT.matcher(s).replaceAll("").trim()
        if (withoutLenticular.isNotEmpty()) s = withoutLenticular
        s = TRAILING_SHARE_BRACKET_PAT.matcher(s).replaceAll("").trim()
        s = EDGE_PUNCT_LINE_PAT.matcher(s).replaceAll("").trim()
        return MULTI_WS_PAT.matcher(s).replaceAll(" ")
    }

    @JvmStatic
    fun stripCloudDriveWords(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val stripped = CLOUD_DRIVE_WORDS_PAT.matcher(text).replaceAll(" ")
        return MULTI_WS_PAT.matcher(stripped).replaceAll(" ").trim()
    }

    @JvmStatic
    fun hasNonNumericWordChars(raw: String?): Boolean {
        if (raw.isNullOrEmpty()) return false
        return NON_WORD_PUNCT_PAT.matcher(raw).replaceAll("").isNotEmpty()
    }

    @JvmStatic
    fun stripHtmlSnippet(rawHtml: String?): String {
        if (rawHtml.isNullOrEmpty()) return ""
        val noTags =
            HTML_TAG_PAT
                .matcher(rawHtml)
                .replaceAll(" ")
                .replace("&nbsp;", " ")
                .replace('\u3000', ' ')
                .replace('\u00A0', ' ')
                .replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&#39;", "'")
                .replace("&middot;", "·")
        return MULTI_WS_PAT.matcher(noTags).replaceAll(" ").trim()
    }

    @JvmStatic
    fun extractFourDigitYear(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val m = FOUR_DIGIT_YEAR_PAT.matcher(raw)
        return if (m.find()) m.group(1) ?: "" else ""
    }

    @JvmStatic
    fun normalizeCompactKey(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        return COMPACT_PUNCT_PAT.matcher(raw.lowercase(Locale.ROOT)).replaceAll("")
    }

    @JvmStatic
    fun cleanDandanplayTitle(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val noCtrl = CNTRL_PAT.matcher(raw).replaceAll(" ")
        val stripped = DANDAN_TITLE_NOISE_PAT.matcher(noCtrl).replaceAll(" ")
        val cleaned = MULTI_WS_PAT.matcher(stripped).replaceAll(" ").trim()
        return cleaned.ifEmpty { MULTI_WS_PAT.matcher(noCtrl).replaceAll(" ").trim() }
    }

    /**
     * Zero-regex check for `(?<![\u4e00-\u9fff])token(?![\u4e00-\u9fff])`.
     */
    @JvmStatic
    fun containsStandaloneCjkToken(haystack: String?, token: String?): Boolean {
        if (haystack.isNullOrEmpty() || token.isNullOrEmpty()) return false
        val tLen = token.length
        val hLen = haystack.length
        var from = 0
        while (from <= hLen - tLen) {
            val idx = haystack.indexOf(token, from)
            if (idx < 0) return false
            val leftOk = idx == 0 || !isCjkChar(haystack[idx - 1])
            val rightIdx = idx + tLen
            val rightOk = rightIdx >= hLen || !isCjkChar(haystack[rightIdx])
            if (leftOk && rightOk) return true
            from = idx + 1
        }
        return false
    }

    /** Zero-regex check that every character in [s] is a CJK Unified Ideograph (`\u4e00..\u9fff`). */
    @JvmStatic
    fun isAllCjk(s: String?): Boolean {
        if (s.isNullOrEmpty()) return false
        for (i in s.indices) {
            if (!isCjkChar(s[i])) return false
        }
        return true
    }

    private fun isCjkChar(ch: Char): Boolean = ch in '\u4e00'..'\u9fff'

    /**
     * Zero-regex case-insensitive literal removal, replacing
     * `text.replaceAll("(?i)" + Pattern.quote(literal), "")`.
     */
    @JvmStatic
    fun removeCaseInsensitiveLiteral(text: String?, literal: String?): String {
        if (text.isNullOrEmpty() || literal.isNullOrEmpty()) return text ?: ""
        val litLen = literal.length
        val textLen = text.length
        if (litLen > textLen) return text
        var sb: StringBuilder? = null
        var i = 0
        while (i <= textLen - litLen) {
            if (text.regionMatches(i, literal, 0, litLen, ignoreCase = true)) {
                if (sb == null) {
                    sb = StringBuilder(textLen)
                    sb.append(text, 0, i)
                }
                i += litLen
            } else {
                sb?.append(text[i])
                i++
            }
        }
        if (sb == null) return text
        if (i < textLen) sb.append(text, i, textLen)
        return sb.toString()
    }

    /**
     * Returns the first non-whitespace character of [text] (or `'\u0000'` if blank) without
     * allocating a trimmed copy of multi-megabyte XML/JSON payloads.
     */
    @JvmStatic
    fun firstNonWhitespaceChar(text: String?): Char {
        if (text.isNullOrEmpty()) return '\u0000'
        for (i in text.indices) {
            val c = text[i]
            if (c > ' ') return c
        }
        return '\u0000'
    }

    /**
     * Zero-allocation UTF-8 validity check over the first [maxScanBytes] (default 64 KiB) of
     * `bytes[offset .. offset + length)`. Allows [LiveEpgService] to detect GBK/GB18030 XMLTV
     * payloads without allocating a 40 MiB `CharBuffer` copy.
     */
    @JvmStatic
    fun isValidUtf8Prefix(bytes: ByteArray, offset: Int, length: Int, maxScanBytes: Int): Boolean {
        val end = min(bytes.size, offset + min(length, maxScanBytes))
        var i = offset
        while (i < end) {
            val b0 = bytes[i].toInt() and 0xFF
            if (b0 < 0x80) {
                i++
            } else if (b0 in 0xC2..0xDF) {
                if (i + 1 >= end) break
                val b1 = bytes[i + 1].toInt() and 0xFF
                if ((b1 and 0xC0) != 0x80) return false
                i += 2
            } else if (b0 in 0xE0..0xEF) {
                if (i + 2 >= end) break
                val b1 = bytes[i + 1].toInt() and 0xFF
                val b2 = bytes[i + 2].toInt() and 0xFF
                if ((b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80) return false
                if (b0 == 0xE0 && b1 < 0xA0) return false
                if (b0 == 0xED && b1 >= 0xA0) return false
                i += 3
            } else if (b0 in 0xF0..0xF4) {
                if (i + 3 >= end) break
                val b1 = bytes[i + 1].toInt() and 0xFF
                val b2 = bytes[i + 2].toInt() and 0xFF
                val b3 = bytes[i + 3].toInt() and 0xFF
                if ((b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80 || (b3 and 0xC0) != 0x80) {
                    return false
                }
                if (b0 == 0xF0 && b1 < 0x90) return false
                if (b0 == 0xF4 && b1 >= 0x90) return false
                i += 4
            } else {
                return false
            }
        }
        return true
    }

    /**
     * Zero-array CSV field extraction for high-frequency Bilibili/Dandanplay `p="..."` attributes
     * (executed up to 10,000+ times per episode). Returns the trimmed field at [fieldIndex] or
     * `""` if out of range.
     */
    @JvmStatic
    fun csvField(csv: String?, fieldIndex: Int): String {
        if (csv.isNullOrEmpty() || fieldIndex < 0) return ""
        var cur = 0
        var start = 0
        val len = csv.length
        while (cur < fieldIndex) {
            val comma = csv.indexOf(',', start)
            if (comma < 0) return ""
            start = comma + 1
            cur++
        }
        val end = csv.indexOf(',', start).let { if (it < 0) len else it }
        var s = start
        var e = end
        while (s < e && csv[s] <= ' ') s++
        while (e > s && csv[e - 1] <= ' ') e--
        return if (s < e) csv.substring(s, e) else ""
    }
}
