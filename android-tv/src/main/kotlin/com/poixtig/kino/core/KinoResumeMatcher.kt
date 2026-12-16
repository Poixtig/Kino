// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure Kotlin title normalization, search cleanup, and cross-site resume scoring engine.
 */
object KinoResumeMatcher {

    private val TITLE_CLEAN_PATTERN: Pattern =
        Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。]+")

    private val TAG_BRACKET_PATTERN: Pattern =
        Pattern.compile(
            "[【\\[（(][^】\\]）)]*(?:4[kK]|2160[pP]|1080[pP]|720[pP]|HDR|DV|杜比|臻彩|高码|国粤|双语|全集|合集|更新|完结|夸克|阿里|百度|迅雷|115|UC)[^】\\]）)]*[】\\]）)]"
        )

    private val TECH_TOKEN_PATTERN: Pattern =
        Pattern.compile(
            "(?i)(?:\\b(?:2160|1080|720|480)p\\b|\\b(?:4k|8k|hdr10?|dv|h265|hevc)\\b|杜比视界|臻彩)"
        )

    private val MULTI_SPACE_PATTERN: Pattern = Pattern.compile("\\s+")

    @JvmStatic
    fun looksLikeMovieEpisode(name: String?, extractedEpisodeNum: Int): Boolean {
        if (name == null) return true
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return true
        if (extractedEpisodeNum > 1) return false
        return lower.contains("正片") ||
            lower.contains("高清") ||
            lower.contains("超清") ||
            lower.contains("蓝光") ||
            lower.contains("原画") ||
            lower.contains("完整") ||
            lower.contains("抢先") ||
            lower.contains("中字") ||
            lower.contains("国语") ||
            lower.contains("粤语") ||
            lower.contains("1080") ||
            lower.contains("2160") ||
            lower.contains("4k") ||
            lower.contains("hd") ||
            lower.contains("bd") ||
            lower.contains("tc") ||
            lower.contains("ts") ||
            lower.contains("全集")
    }

    @JvmStatic
    fun normalizeTitle(raw: String?): String {
        if (raw == null) return ""
        return TITLE_CLEAN_PATTERN.matcher(raw.trim().lowercase(Locale.ROOT)).replaceAll("")
    }

    @JvmStatic
    fun cleanSearchTitle(raw: String?): String {
        if (raw == null) return ""
        var cleaned = TAG_BRACKET_PATTERN.matcher(raw.trim()).replaceAll(" ")
        cleaned = TECH_TOKEN_PATTERN.matcher(cleaned).replaceAll(" ")
        cleaned = MULTI_SPACE_PATTERN.matcher(cleaned).replaceAll(" ").trim()
        return cleaned.ifEmpty { raw.trim() }
    }

    @JvmStatic
    fun adjustTitleScore(
        initialBase: Int,
        rawTarget: String,
        rawCand: String,
        targetSeason: Int,
        candSeason: Int,
    ): Int {
        var base = initialBase
        val normTarget = normalizeTitle(rawTarget)
        val normCand = normalizeTitle(rawCand)
        if (normTarget.isNotEmpty() && normTarget == normCand) {
            base = max(base, 95)
        } else if (normTarget.isNotEmpty() &&
            normCand.isNotEmpty() &&
            (normCand.contains(normTarget) || normTarget.contains(normCand))
        ) {
            if (abs(normCand.length - normTarget.length) <= 4) {
                base = max(base, 78)
            }
        }

        if (targetSeason > 0 && candSeason > 0 && targetSeason != candSeason) {
            base -= 55
        } else if ((targetSeason > 1 && candSeason <= 0) || (candSeason > 1 && targetSeason <= 0)) {
            base -= 35
        }
        return max(0, base)
    }

    @JvmStatic
    fun looksLikeNetdiskLineName(lineName: String?): Boolean {
        if (lineName == null) return false
        val lower = lineName.lowercase(Locale.ROOT)
        return lower.contains("夸克") ||
            lower.contains("夸父") ||
            lower.contains("阿里") ||
            lower.contains("百度") ||
            lower.contains("摆渡") ||
            lower.contains("天翼") ||
            lower.contains("115") ||
            lower.contains("uc") ||
            lower.contains("网盘")
    }
}
