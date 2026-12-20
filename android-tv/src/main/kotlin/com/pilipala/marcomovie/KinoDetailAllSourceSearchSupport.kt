// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.regex.Pattern
import kotlin.math.roundToInt

/**
 * Query cleanup, responsive grid layout math, source label normalization, and metadata
 * formatting helpers extracted from [TvDetailAllSourceSearchDialog].
 */
internal object KinoDetailAllSourceSearchSupport {

    private val RX_QUALITY_TAG: Pattern =
        Pattern.compile(
            "(?i)\\s*[\\[【(（](?:4k|2160p|1080p|720p|hdr|dv|杜比|高清|国语|粤语|中字|完结|更新中)[^\\]】)）]*[\\]】)）]"
        )
    private val RX_MULTI_SPACE: Pattern = Pattern.compile("\\s{2,}")
    private val SOURCE_DECOR: Pattern =
        Pattern.compile("^[\\p{So}\\p{Sk}\\p{Cf}\\s\\uFE0F]+|[\\p{So}\\p{Sk}\\p{Cf}\\s\\uFE0F]+$")
    private val SOURCE_DIVIDER: Pattern = Pattern.compile("\\s*[┃│丨|]+\\s*")
    private val EPISODE_COUNT: Pattern =
        Pattern.compile(
            "(?<!\\d)(?:更新至?|全|共|第)?\\s*\\d{1,4}(?:\\s*[-–~至]\\s*\\d{1,4})?\\s*[集期话話](?:全)?"
        )
    private val DATE_NUMBER: Pattern = Pattern.compile("(?<!\\d)\\d{8}(?!\\d)")

    @JvmStatic
    fun cleanPopupSearchQuery(rawTitle: String?): String {
        if (rawTitle == null) return ""
        val trimmed = rawTitle.trim()
        if (trimmed.isEmpty()) return ""
        val cleaned =
            RX_MULTI_SPACE.matcher(RX_QUALITY_TAG.matcher(trimmed).replaceAll(""))
                .replaceAll(" ")
                .trim()
        return if (cleaned.isEmpty()) trimmed else cleaned
    }

    @JvmStatic
    fun computePopupColumns(dialogWidthDp: Float, fontScale: Float): Int {
        val effective = dialogWidthDp / maxOf(1f, fontScale)
        if (effective >= 1080f) return 6
        if (effective >= 740f) return 5
        return 4
    }

    @JvmStatic
    fun computeDialogBoundsPx(screenW: Int, screenH: Int): IntArray {
        val safeW = maxOf(640, screenW)
        val safeH = maxOf(360, screenH)
        val w = maxOf(580, (safeW * 0.93f).roundToInt())
        val h = maxOf(324, (safeH * 0.91f).roundToInt())
        return intArrayOf(w, h)
    }

    @JvmStatic
    fun resultSourceLabel(site: Cms.Site?): String {
        if (site == null) return "未知片源"
        var label = SourceDisplayName.format(site.name)
        if (label.isEmpty()) label = TvMultiSourceStore.extractRawKeyFromStable(site.key)
        if (label == null || label.trim().isEmpty()) return "未知片源"
        val trimmed =
            SOURCE_DIVIDER.matcher(SOURCE_DECOR.matcher(label).replaceAll(""))
                .replaceAll(" · ")
                .trim()
        return if (trimmed.isEmpty()) label else trimmed
    }

    @JvmStatic
    fun resultMeta(video: Cms.Video): String {
        val remarks = video.remarks?.trim() ?: ""
        val year = TvCuratedHome.extractYearInt(video.year)
        if (DATE_NUMBER.matcher(remarks).find()) return if (year > 0) year.toString() else ""
        val match = EPISODE_COUNT.matcher(remarks)
        var count = ""
        if (match.find()) {
            count = match.group().trim()
        } else {
            var size = 0
            for (line in video.lines) {
                if (line != null && !Cms.pendingLine(line)) {
                    size = maxOf(size, line.episodes.size)
                }
            }
            if (size > 1) {
                count = "${size}集"
            } else if ("全集" == remarks || "完结" == remarks || "已完结" == remarks) {
                count = remarks
            }
        }
        if (year <= 0) return count
        return if (count.isEmpty()) year.toString() else "$count · $year"
    }

    @JvmStatic
    fun formatPopupStatus(
        finished: Int,
        total: Int,
        matchedSources: Int,
        totalHits: Int,
    ): String {
        if (total <= 0) {
            return "当前配置暂无可搜索来源，请先导入配置或切换仓库"
        }
        val progress = if (finished >= total) "已完成" else "搜索中"
        return "$progress $finished/$total 来源 · $matchedSources 个命中 · 共 $totalHits 项"
    }
}
