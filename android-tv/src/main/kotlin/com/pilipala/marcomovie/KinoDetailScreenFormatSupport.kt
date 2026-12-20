// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure formatting and layout-metric helpers extracted from [TvV17DetailScreen].
 */
internal object KinoDetailScreenFormatSupport {

    @JvmStatic
    fun extractTitleSubtitle(video: Cms.Video?): String {
        if (video == null) return ""
        val sub = video.remarks?.trim() ?: ""
        return if (sub.length > 36) "" else sub
    }

    @JvmStatic
    fun formatSourcePillLabel(
        cand: TvDetailHost.SourceCandidate?,
        isActive: Boolean,
        isRecommended: Boolean,
    ): String {
        if (cand == null || cand.site == null) return ""
        val sb = StringBuilder()
        if (isActive) sb.append("● ")
        val cleanName = SourceDisplayName.format(cand.site.name)
        sb.append(if (cleanName.isEmpty()) cand.site.key else cleanName)
        val meta = ArrayList<String>(6)
        if (isRecommended) meta.add("推荐")
        if (!cand.qualityTag.isNullOrEmpty()) meta.add(cand.qualityTag)
        if (!cand.deliveryTag.isNullOrEmpty()) meta.add(cand.deliveryTag)
        val eff = cand.effectiveVideo()
        val epCount = cand.episodeCount()
        if (cand.detailLoading) {
            meta.add("加载中…")
        } else if (epCount > 0) {
            meta.add("${epCount}集")
        } else if (eff != null && !eff.remarks.isNullOrBlank()) {
            var rm = eff.remarks.trim()
            if (rm.length > 14) rm = rm.substring(0, 14)
            meta.add(rm)
        }
        if (cand.latencyMs > 0) {
            meta.add("${cand.latencyMs}ms")
        }
        if (meta.isNotEmpty()) {
            sb.append(" · ")
            for (i in meta.indices) {
                if (i > 0) sb.append(" · ")
                sb.append(meta[i])
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun formatContinuePlaySubtitle(
        bookmark: WatchHistory.Entry?,
        episodeFileCaption: String?,
        historyCaption: String?,
    ): String {
        if (bookmark == null) return ""
        var resource = episodeFileCaption?.trim() ?: ""
        if (resource.isEmpty()) {
            val line = bookmark.line?.trim() ?: ""
            val ep = bookmark.episode?.trim() ?: ""
            resource = when {
                line.isNotEmpty() && ep.isNotEmpty() -> "$line  ·  $ep"
                ep.isNotEmpty() -> ep
                else -> line
            }
        }
        if (resource.isEmpty()) return historyCaption?.trim() ?: ""
        val progress =
            if (bookmark.complete()) {
                "已看完"
            } else {
                PlaybackController.formatTime(bookmark.position) +
                    if (bookmark.duration > 0) {
                        " / ${PlaybackController.formatTime(bookmark.duration)}"
                    } else {
                        ""
                    }
            }
        return if (progress.isNotEmpty()) {
            "上次播放：$resource  ·  $progress"
        } else {
            "上次播放：$resource"
        }
    }

    @JvmStatic
    fun heroSidePaddingDp(screenWidthDp: Float): Int =
        if (screenWidthDp < 640f) max(20, (screenWidthDp * 0.048f).roundToInt()) else 56

    @JvmStatic
    fun heroBreathingDp(screenHeightDp: Float): Int =
        max(72, min(220, (screenHeightDp * 0.36f).roundToInt() - 58))
}
