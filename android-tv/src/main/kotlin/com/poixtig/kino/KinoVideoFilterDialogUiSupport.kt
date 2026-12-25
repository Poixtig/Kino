// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Row focus steering, smooth horizontal pill scrolling, and monochrome pill styling extracted
 * from [VideoFilterDialog].
 */
internal object KinoVideoFilterDialogUiSupport {

    @JvmStatic
    fun focusSelectedInRow(
        pillGrid: List<List<TextView>>,
        rowScrolls: List<HorizontalScrollView>,
        selectedCols: IntArray,
        rowIdx: Int,
        a: com.poixtig.kino.core.KinoAppHost,
    ) {
        if (rowIdx < 0 || rowIdx >= pillGrid.size) return
        val pills = pillGrid[rowIdx]
        if (pills.isEmpty()) return
        val col = max(0, min(selectedCols[rowIdx], pills.size - 1))
        val target = pills[col]
        target.requestFocus()
        if (rowIdx < rowScrolls.size) {
            scrollPillIntoView(rowScrolls[rowIdx], target, a.dpPx(16f))
        }
    }

    @JvmStatic
    fun scrollPillIntoView(hsv: HorizontalScrollView?, pill: View?, marginPx: Int) {
        if (hsv == null || pill == null) return
        hsv.post {
            val viewW = hsv.width
            if (viewW <= 0) return@post
            val left = pill.left
            val right = pill.right
            val sx = hsv.scrollX
            if (left - marginPx < sx) {
                hsv.smoothScrollTo(max(0, left - marginPx), 0)
            } else if (right + marginPx > sx + viewW) {
                hsv.smoothScrollTo(max(0, right + marginPx - viewW), 0)
            }
        }
    }

    @JvmStatic
    fun styleClearPill(a: com.poixtig.kino.core.KinoAppHost, tv: TextView, focused: Boolean, hasActive: Boolean) {
        if (focused) {
            tv.background =
                TvSurface.rounded(
                    TvDesignTokens.FOCUS_FILL_PEARL,
                    a.dpPx(999f).toFloat(),
                    TvDesignTokens.FOCUS_RIM_WHITE,
                    max(2, a.dpPx(2f)),
                )
            tv.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
        } else if (hasActive) {
            tv.background =
                TvSurface.rounded(
                    TvDesignTokens.SURFACE_GLASS_HIGH,
                    a.dpPx(999f).toFloat(),
                    TvDesignTokens.STROKE_STRONG,
                    max(1, a.dpPx(1f)),
                )
            tv.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        } else {
            tv.background =
                TvSurface.rounded(
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    a.dpPx(999f).toFloat(),
                    TvDesignTokens.STROKE_HAIRLINE,
                    max(1, a.dpPx(1f)),
                )
            tv.setTextColor(TvDesignTokens.TEXT_SECONDARY)
        }
        val s = if (focused && !a.isReducedMotion) 1.03f else 1f
        tv.scaleX = s
        tv.scaleY = s
        UiCompat.setElevation(tv, 0f)
    }

    @JvmStatic
    fun styleOptionPill(a: com.poixtig.kino.core.KinoAppHost, pill: TextView, focused: Boolean, selected: Boolean) {
        if (focused) {
            pill.background =
                TvSurface.rounded(
                    TvDesignTokens.FOCUS_FILL_PEARL,
                    a.dpPx(999f).toFloat(),
                    TvDesignTokens.FOCUS_RIM_WHITE,
                    max(2, a.dpPx(2f)),
                )
            pill.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
            pill.setTypeface(null, Typeface.BOLD)
        } else if (selected) {
            pill.background =
                TvSurface.rounded(
                    TvDesignTokens.SURFACE_GLASS_HIGH,
                    a.dpPx(999f).toFloat(),
                    TvDesignTokens.STROKE_STRONG,
                    max(1, a.dpPx(1f)),
                )
            pill.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            pill.setTypeface(null, Typeface.BOLD)
        } else {
            pill.background =
                TvSurface.rounded(
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    a.dpPx(999f).toFloat(),
                    TvDesignTokens.STROKE_HAIRLINE,
                    max(1, a.dpPx(1f)),
                )
            pill.setTextColor(TvDesignTokens.TEXT_SECONDARY)
            pill.setTypeface(null, Typeface.NORMAL)
        }
        val s = if (focused && !a.isReducedMotion) 1.03f else 1f
        pill.scaleX = s
        pill.scaleY = s
        UiCompat.setElevation(pill, 0f)
    }
}
