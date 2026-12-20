// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure adaptive top navigation bar sizing, shrink/scrim/scale math,
 * hysteresis state resolution, and horizontal wrap helpers extracted from [HomeDock].
 */
internal object KinoHomeDockMetricsSupport {

    @JvmStatic
    fun computeAdaptiveTopMetrics(
        windowWidthPx: Int,
        windowHeightPx: Int,
        density: Float,
        fontScale: Float,
        requestedNavScale: Float,
        itemCount: Int
    ): HomeDock.AdaptiveTopMetrics {
        val safeDensity = maxOf(0.5f, density)
        val widthDp = maxOf(360f, windowWidthPx / safeDensity)
        val heightDp = maxOf(240f, windowHeightPx / safeDensity)
        val count = maxOf(1, itemCount)
        val safeReq = maxOf(0.75f, minOf(1.25f, requestedNavScale))
        val safeFont = maxOf(0.85f, minOf(1.35f, fontScale))

        val screenFactor = minOf(widthDp / 960f, heightDp / 540f)
        val clampedScreen = maxOf(0.74f, minOf(1.18f, screenFactor))
        val sideMargin = maxOf(20, minOf(52, (widthDp * 0.045f).roundToInt()))
        val topMargin = maxOf(10, minOf(22, (heightDp * 0.029f).roundToInt()))

        val brandAtOneDp = 158f
        val itemAtOneDp = 22f + 15f + 4f + 27f * maxOf(1f, safeFont * 0.96f) + 4f
        val railAtOneDp = 16f + count * itemAtOneDp
        val minGapDp = maxOf(18f, minOf(32f, widthDp * 0.025f))
        val availableWidthDp = maxOf(220f, widthDp - sideMargin * 2f - minGapDp)
        val maxScaleByWidth = availableWidthDp / (brandAtOneDp + railAtOneDp)

        val maxScaleByHeight = (heightDp * 0.105f) / 46f

        val desired = safeReq * clampedScreen
        var fit = minOf(desired, minOf(maxScaleByWidth, maxScaleByHeight))
        fit = maxOf(0.60f, minOf(1.22f, fit))

        val cross = maxOf(32, (46f * fit).roundToInt())
        val cell = maxOf(26, (38f * fit).roundToInt())
        val safeTopInset = topMargin + cross + maxOf(20, (22f * fit).roundToInt())
        return HomeDock.AdaptiveTopMetrics(fit, sideMargin, topMargin, cross, cell, safeTopInset)
    }

    @JvmStatic
    fun tvNavLabels(): Array<String> =
        arrayOf("首页", "片源", "搜索", "历史", "直播", "收藏", "网盘", "设置")

    @JvmStatic
    fun tvNavKeys(): Array<String> =
        arrayOf(
            "nav-home",
            "nav-sources",
            "nav-search",
            "nav-history",
            "nav-live",
            "nav-favorites",
            "nav-accounts",
            "nav-settings"
        )

    @JvmStatic
    fun computeTopShrinkProgress(scrollY: Int, rangePx: Int): Float {
        if (scrollY <= 0 || rangePx <= 0) return 0f
        val raw = scrollY.toFloat() / rangePx.toFloat()
        return maxOf(0f, minOf(1f, raw))
    }

    @JvmStatic
    fun computeTopScrimAlpha(progress: Float): Float {
        val p = maxOf(0f, minOf(1f, progress))
        return 0.18f + 0.76f * p
    }

    @JvmStatic
    fun resolveTopCompactTarget(
        currentlyCompact: Boolean,
        scrollY: Int,
        collapseThresholdPx: Int,
        expandThresholdPx: Int,
        topFocused: Boolean
    ): Boolean {
        if (topFocused) return false
        val collapsePx = maxOf(1, collapseThresholdPx)
        val expandPx = maxOf(0, minOf(collapsePx - 1, expandThresholdPx))
        return if (currentlyCompact) scrollY > expandPx else scrollY >= collapsePx
    }

    @JvmStatic
    fun computeTopScale(progress: Float, overflowScale: Float, compactScaleDelta: Float): Float {
        val p = maxOf(0f, minOf(1f, progress))
        return maxOf(0.5f, overflowScale) * (1f - compactScaleDelta * p)
    }

    @JvmStatic
    fun computeLinearTransitionDurationMs(
        fromProgress: Float,
        toProgress: Float,
        fullDurationMs: Long,
        reduced: Boolean
    ): Long {
        if (reduced || fullDurationMs <= 0L) return 0L
        val dist = abs(toProgress - fromProgress)
        if (dist < 0.001f) return 0L
        return maxOf(16L, (fullDurationMs * dist).roundToLong())
    }

    @JvmStatic
    fun wrapHorizontalIndex(current: Int, count: Int, left: Boolean): Int {
        if (count <= 0) return 0
        val cur = ((current % count) + count) % count
        return if (left) ((cur - 1 + count) % count) else ((cur + 1) % count)
    }
}
