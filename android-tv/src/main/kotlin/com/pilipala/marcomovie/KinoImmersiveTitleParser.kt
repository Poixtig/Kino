// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.min

/**
 * Pure title normalization, Douban/Emby metadata parsing, series classification, and English
 * release-filename title extraction extracted from [ImmersivePoster]. All hot-path regular
 * expressions are precompiled once as top-level constants.
 */
internal object KinoImmersiveTitleParser {

    private val YEAR_PATTERN: Pattern = Pattern.compile("((?:19|20)\\d{2})")
    private val HTML_TAG_REGEX = Regex("<[^>]*>")
    private val SEQUEL_PREFIX_PATTERN: Pattern =
        Pattern.compile(
            "^([\\u4e00-\\u9fa5A-Za-z]{2,14}\\s*(?:[2-9]|VIII|VII|III|IX|IV|VI|II|V|第\\s*[二三四五六七八九2-9]\\s*[季部]))\\s*(?:[：:·\\-—]\\s*|\\s+)[\\u4e00-\\u9fa5A-Za-z0-9]{2,}.*$"
        )
    private val BRACKET_NOISE_REGEX =
        Regex(
            "【(?![^】]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^】]*】|\\[(?![^\\]]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^\\]]*\\]|\\((?![^)]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^)]*\\)|（(?![^）]*(?:第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^）]*）"
        )
    private val FORMAT_WORD_REGEX = Regex("(?:动态漫|短漫|漫剧|漫画|真人版|真人剧)")
    private val TRAILING_YEAR_REGEX =
        Regex("(?<=[\\u4e00-\\u9fa5A-Za-z])\\s*(?:19|20)\\d{2}\\s*$")
    private val DOUBAN_ID_REGEX = Regex("^\\d{5,12}$")
    private val EMBY_PRIMARY_PATTERN: Pattern =
        Pattern.compile(
            "^(https?://.+?/Items/[a-zA-Z0-9_-]+/Images/)Primary$",
            Pattern.CASE_INSENSITIVE,
        )
    private val FILENAME_SIZE_PREFIX: Pattern =
        Pattern.compile("^\\s*(?:\\[[^\\]]{1,24}\\]|【[^】]{1,24}】)\\s*")
    private val FILENAME_MEDIA_CUTOFF: Pattern =
        Pattern.compile(
            "(?i)(?:[\\.\\s_\\-\\(]+(?:(?:19|20)\\d{2}|S\\d{1,2}(?:E\\d{1,3})?|EP?\\d{1,3}|2160p|1080p|720p|4K|WEB-?DL|WEBRip|BluRay|BDRip|HDTV|DVDRip|HDR\\d*|DoVi|DV|Atmos|DDP?\\d(?:\\.\\d)?|H\\.?26[45]|x26[45]|HEVC|AVC|REMUX|NF|AMZN|DSNP|ATVP|AAC|FLAC|DTS)\\b).*"
        )
    private val FILENAME_EXT_TAIL: Pattern =
        Pattern.compile("(?i)\\.(?:mp4|mkv|avi|mov|ts|m2ts|flv|webm|m3u8|rmvb|wmv|iso)$")
    private val ENGLISH_TOKEN_RUN: Pattern = Pattern.compile("[A-Za-z][A-Za-z0-9'&:\\-]{0,32}")
    private val MULTI_SPACE_REGEX = Regex("\\s{2,}")
    private val EPISODE_NOISE_REGEX = Regex("^(?:ep?|s\\d+e?)\\d+$")

    @JvmStatic
    fun extractFourDigitYear(raw: String?): String {
        if (raw == null) return ""
        val m = YEAR_PATTERN.matcher(raw)
        return if (m.find()) m.group(1) ?: "" else ""
    }

    private fun extractMediaFormatQualifier(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val sb = StringBuilder()
        when {
            text.contains("动态漫") -> sb.append("#dongtaiman")
            text.contains("短漫") || text.contains("漫剧") -> sb.append("#manju")
            text.contains("漫画") -> sb.append("#manhua")
        }
        if (text.contains("真人")) sb.append("#liveaction")
        return sb.toString()
    }

    @JvmStatic
    fun extractSequelPrefixBeforeSubtitle(s: String?): String {
        if (s == null) return ""
        val noHtml = HTML_TAG_REGEX.replace(s, "").trim()
        val formatTag = extractMediaFormatQualifier(noHtml)
        val normalized = SearchVariants.normalizeUnicodeRoman(noHtml)
        val m = SEQUEL_PREFIX_PATTERN.matcher(normalized)
        if (m.matches()) {
            val g1 = m.group(1) ?: ""
            return g1.trim() + formatTag
        }
        return s
    }

    @JvmStatic
    fun normalizeForStrictCompare(s: String?): String {
        if (s == null) return ""
        val noHtml = HTML_TAG_REGEX.replace(s, "")
        val formatTag = extractMediaFormatQualifier(noHtml)
        val base =
            TRAILING_YEAR_REGEX.replace(
                FORMAT_WORD_REGEX.replace(BRACKET_NOISE_REGEX.replace(noHtml, " "), ""),
                "",
            )
        val normalized = SearchVariants.canonicalSearchKey(TvSeriesScraper.toSimplifiedCjk(base))
        return (normalized + formatTag).trim()
    }

    @JvmStatic
    fun computeHighKeyFactorFromLuma(avgLuma: Double): Float {
        if (avgLuma.isNaN() || avgLuma <= 0.56) return 0f
        if (avgLuma >= 0.84) return 1f
        return ((avgLuma - 0.56) / (0.84 - 0.56)).toFloat()
    }

    @JvmStatic
    fun extractDirectDoubanId(item: Cms.Video?): String {
        if (item == null) return ""
        val doubanId = item.doubanId
        if (doubanId != null) {
            val d = doubanId.trim()
            if (DOUBAN_ID_REGEX.matches(d)) return d
        }
        val rawId = item.id
        if (rawId != null) {
            val id = rawId.trim()
            if (id.startsWith("curated:douban:")) {
                val tail = id.substring("curated:douban:".length).trim()
                if (DOUBAN_ID_REGEX.matches(tail)) return tail
            } else if (id.startsWith("curated:")) {
                val tail = id.substring("curated:".length).trim()
                if (DOUBAN_ID_REGEX.matches(tail)) return tail
            }
        }
        return ""
    }

    @JvmStatic
    fun extractEmbyArtworkUrls(posterUrl: String?): Array<String>? {
        if (posterUrl == null || posterUrl.trim().isEmpty()) return null
        val trimmed = posterUrl.trim()
        val hashIdx = trimmed.indexOf('#')
        val fragment = if (hashIdx >= 0) trimmed.substring(hashIdx) else ""
        if (!fragment.startsWith("#mm-emby=")) return null
        val basePart = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
        val qIdx = basePart.indexOf('?')
        val pathPart = if (qIdx >= 0) basePart.substring(0, qIdx) else basePart
        val m = EMBY_PRIMARY_PATTERN.matcher(pathPart)
        if (!m.matches()) return null
        val prefix = m.group(1) ?: return null
        return arrayOf(
            "${prefix}Backdrop?maxWidth=1920$fragment",
            "${prefix}Logo?maxWidth=800$fragment",
        )
    }

    @JvmStatic
    fun likelySeries(item: Cms.Video?): Boolean {
        if (item == null) return false
        val tag = item.tag ?: ""
        if (tag.contains("电影")) return false
        val category =
            tag.replace("剧情", "")
                .replace("喜剧", "")
                .replace("悲剧", "")
                .replace("歌剧", "")
                .replace("戏剧", "")
                .replace("舞剧", "")
        if (category.contains("剧") ||
            tag.contains("动漫") ||
            tag.contains("番") ||
            tag.contains("综艺") ||
            tag.contains("连续")
        ) {
            return true
        }
        val remarks = item.remarks
        if (remarks != null &&
            (remarks.contains("集") || remarks.contains("期") || remarks.contains("季"))
        ) {
            return true
        }
        val lines = item.lines
        if (lines != null) {
            for (line in lines) {
                if (line != null && line.episodes != null && line.episodes.size > 1) return true
            }
        }
        return false
    }

    @JvmStatic
    fun extractEnglishTitleFromVideo(v: Cms.Video?): String {
        if (v == null || v.lines == null || v.lines.isEmpty()) return ""
        val limit = min(3, v.lines.size)
        for (i in 0 until limit) {
            val line = v.lines[i]
            if (line == null || line.episodes == null || line.episodes.isEmpty()) continue
            val ep = line.episodes[0] ?: continue
            val candidate = extractEnglishTitleFromFilename(ep.name)
            if (candidate.isNotEmpty()) return candidate
        }
        return ""
    }

    @JvmStatic
    fun extractEnglishTitleFromFilename(rawName: String?): String {
        if (rawName == null || rawName.trim().isEmpty()) return ""
        var s = rawName.trim()
        if (s.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
            s.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            return ""
        }
        for (i in 0 until 3) {
            val next = FILENAME_SIZE_PREFIX.matcher(s).replaceFirst("").trim()
            if (next == s) break
            s = next
        }
        s = FILENAME_EXT_TAIL.matcher(s).replaceFirst("")
        s = FILENAME_MEDIA_CUTOFF.matcher(s).replaceFirst("")
        val latinOnly = StringBuilder()
        var sawLatin = false
        for (i in 0 until s.length) {
            val ch = s[i]
            if ((ch in 'A'..'Z') ||
                (ch in 'a'..'z') ||
                (ch in '0'..'9') ||
                ch == '\'' ||
                ch == '&' ||
                ch == '-' ||
                ch == ':'
            ) {
                latinOnly.append(ch)
                if ((ch in 'A'..'Z') || (ch in 'a'..'z')) sawLatin = true
            } else if (ch == '.' || ch == '_' || ch == ' ') {
                latinOnly.append(' ')
            } else if (sawLatin && ch in '\u4e00'..'\u9fff') {
                break
            } else {
                latinOnly.append(' ')
            }
        }
        val cleaned = MULTI_SPACE_REGEX.replace(latinOnly.toString(), " ").trim()
        if (cleaned.length < 4 || cleaned.length > 72) return ""
        var letters = 0
        for (i in 0 until cleaned.length) {
            val ch = cleaned[i]
            if ((ch in 'A'..'Z') || (ch in 'a'..'z')) letters++
        }
        if (letters < 4) return ""
        val low = cleaned.lowercase(Locale.ROOT)
        if (low == "hd" ||
            low == "uhd" ||
            low == "4k" ||
            low == "1080p" ||
            low == "2160p" ||
            low == "720p" ||
            low == "web" ||
            low == "web dl" ||
            low == "web-dl" ||
            low == "bluray" ||
            low == "bdrip" ||
            low == "remux" ||
            EPISODE_NOISE_REGEX.matches(low)
        ) {
            return ""
        }
        if (!ENGLISH_TOKEN_RUN.matcher(cleaned).find()) return ""
        return cleaned
    }

    @JvmStatic
    fun collectArtworkAltTitles(
        v: Cms.Video?,
        details: ImmersivePoster.SubjectDetails?,
    ): List<String> {
        val out = LinkedHashSet<String>()
        val originalTitle = details?.originalTitle?.trim()
        if (!originalTitle.isNullOrEmpty()) {
            out.add(originalTitle)
        }
        val fromFile = extractEnglishTitleFromVideo(v)
        if (fromFile.isNotEmpty()) {
            out.add(fromFile)
        }
        if (v != null && v.title != null) {
            val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(v.title)
            val cleanYear = extractFourDigitYear(v.year)
            if (cleanTitle.isNotEmpty()) {
                val normTarget = normalizeForStrictCompare(cleanTitle)
                var cached =
                    ImmersiveMetadataScraper.DOUBAN_SUBJECT_CACHE["$normTarget#$cleanYear"]
                if (cached == null && cleanYear.isNotEmpty()) {
                    cached = ImmersiveMetadataScraper.DOUBAN_SUBJECT_CACHE["$normTarget#"]
                }
                if (cached != null) {
                    for (c in cached) {
                        if (c != null && c.subTitle.isNotEmpty()) {
                            out.add(c.subTitle)
                            break
                        }
                    }
                }
            }
        }
        return if (out.isEmpty()) Collections.emptyList() else ArrayList(out)
    }
}
