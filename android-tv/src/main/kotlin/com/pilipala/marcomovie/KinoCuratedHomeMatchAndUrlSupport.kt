// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * Pure Douban image URL normalization, metadata deduplication, visual diffing,
 * title/season/year extraction, and curated source match scoring extracted from
 * [TvCuratedHome].
 */
internal object KinoCuratedHomeMatchAndUrlSupport {

    private val SLASH_SEP_PAT = Pattern.compile("\\s*/\\s*")
    private val MULTI_DELIM_PAT = Pattern.compile("[,，、/|;；\\s]+")
    private val RX_BRACKET_TAG = Pattern.compile("[\\[(（【][^\\])）】]{0,18}[\\])）】]")
    private val RX_QUALITY_TAG =
        Pattern.compile("(?i)\\b(4k|2160p|1080p|720p|hdr|dv|web-dl|bluray|remux|hd|tc|ts)\\b")
    private val RX_NORM_PUNCT = Pattern.compile("[\\s·・:：\\-_—~!！?？,，.。'\"《》<>]+")
    private val YEAR_PATTERN = Pattern.compile("\\b((?:19|20)\\d{2})\\b")
    private val SEASON_CN_PATTERN = Pattern.compile("第\\s*([一二三四五六七八九十\\d]+)\\s*季")
    private val SEASON_EN_PATTERN = Pattern.compile("(?i)(?:season\\s*|s0?)(\\d{1,2})\\b")
    private val DOUBAN_PHOTO_SIZE_PATTERN =
        Pattern.compile("/view/photo/(?:m|s|sqxs|raw|spic|mpic)/")
    private val DOUBAN_UNSTABLE_HOST_PATTERN = Pattern.compile("img[4-8]\\.doubanio\\.com")

    @JvmStatic
    fun normalizeDoubanImageUrl(raw: String?, upgradeLarge: Boolean): String {
        if (raw == null) return ""
        var url = raw.trim()
        if (url.isEmpty()) return ""
        if (url.startsWith("//")) {
            url = "https:$url"
        }
        if (url.contains("doubanio.com")) {
            if (url.startsWith("http://")) {
                url = "https://" + url.substring(7)
            }
            val signedDouban = url.contains("qnmob") && url.contains("-sign.doubanio.com")
            if (!signedDouban) {
                url = url.replace("img9.doubanio.com", "img3.doubanio.com")
                url = DOUBAN_UNSTABLE_HOST_PATTERN.matcher(url).replaceFirst("img1.doubanio.com")
                if (upgradeLarge) {
                    url = DOUBAN_PHOTO_SIZE_PATTERN.matcher(url).replaceFirst("/view/photo/l/")
                    url =
                        url.replace("/s_ratio_poster/", "/l/")
                            .replace("/m_ratio_poster/", "/l/")
                            .replace("/view/photo/large/", "/view/photo/l/")
                    if (url.endsWith(".webp")) {
                        url = url.substring(0, url.length - 5) + ".jpg"
                    }
                } else {
                    url =
                        url.replace("/s_ratio_poster/", "/m_ratio_poster/")
                            .replace("/view/photo/spic/", "/view/photo/mpic/")
                }
            }
        }
        return url
    }

    @JvmStatic
    fun deduplicateMetadataSegment(raw: String?, sep: String, maxItems: Int): String {
        if (raw == null || raw.trim().isEmpty()) return ""
        val tokens = MULTI_DELIM_PAT.split(raw.trim())
        val seen = LinkedHashSet<String>()
        val out = StringBuilder()
        var count = 0
        for (token in tokens) {
            val clean = token.trim()
            if (clean.isEmpty()) continue
            if (!seen.add(ImmersivePoster.normalizeFactTokenKey(clean))) continue
            if (out.isNotEmpty()) out.append(sep)
            out.append(clean)
            if (++count >= maxItems) break
        }
        return out.toString()
    }

    @JvmStatic
    fun looksLikeMetadataSubtitle(text: String?): Boolean {
        if (text == null) return false
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val slashes = SLASH_SEP_PAT.split(trimmed)
        if (slashes.size >= 3 && trimmed.length <= 140) {
            if (YEAR_PATTERN.matcher(slashes[0].trim()).matches()) {
                return true
            }
            if (!trimmed.contains("。") && !trimmed.contains("！") && !trimmed.contains("？")) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun sameCatalogVisuals(a: TvCuratedHome.Catalog?, b: TvCuratedHome.Catalog?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        return sameVideoListVisuals(a.hero, b.hero) &&
            sameVideoListVisuals(a.hotDramas, b.hotDramas) &&
            sameVideoListVisuals(a.hotMovies, b.hotMovies) &&
            sameVideoListVisuals(a.hotAnime, b.hotAnime) &&
            sameVideoListVisuals(a.hotVariety, b.hotVariety)
    }

    private fun sameVideoListVisuals(a: List<Cms.Video>?, b: List<Cms.Video>?): Boolean {
        if (a === b) return true
        if (a == null || b == null || a.size != b.size) return false
        for (i in a.indices) {
            val va = a[i]
            val vb = b[i]
            if (va === vb) continue
            if (va == null || vb == null) return false
            val ta = va.title ?: ""
            val tb = vb.title ?: ""
            val pa = va.poster ?: ""
            val pb = vb.poster ?: ""
            val ba = va.backdrop ?: ""
            val bb = vb.backdrop ?: ""
            if (ta != tb || pa != pb || ba != bb) return false
        }
        return true
    }

    @JvmStatic
    fun normalizeTitleForMatch(raw: String?): String {
        if (raw == null) return ""
        var s = raw.trim().lowercase(Locale.ROOT)
        s = RX_BRACKET_TAG.matcher(s).replaceAll(" ")
        s = RX_QUALITY_TAG.matcher(s).replaceAll(" ")
        s = RX_NORM_PUNCT.matcher(s).replaceAll("")
        return s
    }

    @JvmStatic
    fun extractSeasonNumber(title: String?): Int {
        if (title.isNullOrEmpty()) return 0
        val cn = SEASON_CN_PATTERN.matcher(title)
        if (cn.find()) {
            val token = cn.group(1) ?: ""
            return when (token) {
                "一" -> 1
                "二" -> 2
                "三" -> 3
                "四" -> 4
                "五" -> 5
                "六" -> 6
                "七" -> 7
                "八" -> 8
                "九" -> 9
                "十" -> 10
                else -> token.toIntOrNull() ?: 0
            }
        }
        val en = SEASON_EN_PATTERN.matcher(title)
        if (en.find()) {
            return en.group(1)?.toIntOrNull() ?: 0
        }
        return 0
    }

    @JvmStatic
    fun extractYearInt(raw: String?): Int {
        if (raw.isNullOrEmpty()) return 0
        val m = YEAR_PATTERN.matcher(raw)
        if (m.find()) {
            return m.group(1)?.toIntOrNull() ?: 0
        }
        return 0
    }

    @JvmStatic
    fun scoreSourceMatch(target: Cms.Video?, candidate: Cms.Video?): Int {
        if (target == null || candidate == null) return -100
        if (ListingRoute.isRedirect(candidate.action, candidate.tag, candidate.id)) return -100
        val tNorm = normalizeTitleForMatch(target.title)
        val cNorm = normalizeTitleForMatch(candidate.title)
        if (tNorm.isEmpty() || cNorm.isEmpty()) return -100

        var score = 0
        if (tNorm == cNorm) {
            score += 100
        } else if (cNorm.startsWith(tNorm) || tNorm.startsWith(cNorm)) {
            val diff = abs(cNorm.length - tNorm.length)
            score += maxOf(40, 78 - diff * 5)
        } else if (cNorm.contains(tNorm)) {
            val diff = cNorm.length - tNorm.length
            score += maxOf(20, 60 - diff * 4)
        } else {
            return -50
        }

        val tSeason = extractSeasonNumber(target.title)
        val cSeason = extractSeasonNumber(candidate.title)
        if (tSeason > 0 && cSeason > 0) {
            score += if (tSeason == cSeason) 25 else -70
        } else if (tSeason > 1 && cSeason == 0) {
            score -= 35
        } else if (tSeason == 0 && cSeason > 1) {
            score -= 35
        }

        val tYear = extractYearInt(target.year)
        val cYear = extractYearInt(candidate.year)
        if (tYear > 0 && cYear > 0) {
            val gap = abs(tYear - cYear)
            if (gap == 0) score += 20
            else if (gap == 1) score += 8
            else if (gap >= 3) score -= 24
        }

        val rem = (candidate.remarks ?: "").uppercase(Locale.ROOT)
        if (rem.contains("4K") ||
            rem.contains("2160") ||
            rem.contains("原画") ||
            rem.contains("HDR")
        ) {
            score += 10
        } else if (rem.contains("1080") || rem.contains("蓝光") || rem.contains("高清")) {
            score += 4
        }
        return score
    }
}
