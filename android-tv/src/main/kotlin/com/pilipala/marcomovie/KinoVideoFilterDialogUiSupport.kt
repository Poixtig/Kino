// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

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
        a: MainActivity,
    ) {
        if (rowIdx < 0 || rowIdx >= pillGrid.size) return
        val pills = pillGrid[rowIdx]
        if (pills.isEmpty()) return
        val col = max(0, min(selectedCols[rowIdx], pills.size - 1))
        val target = pills[col]
        target.requestFocus()
        if (rowIdx < rowScrolls.size) {
            scrollPillIntoView(rowScrolls[rowIdx], target, a.dp(16f))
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
    fun styleClearPill(a: MainActivity, tv: TextView, focused: Boolean, hasActive: Boolean) {
        if (focused) {
            tv.background =
                TvV17Surface.rounded(
                    MainActivity.WHITE,
                    a.dp(999f).toFloat(),
                    0xffffffff.toInt(),
                    max(1, a.dp(1.5f)),
                )
            tv.setTextColor(MainActivity.DARK)
        } else if (hasActive) {
            tv.background =
                TvV17Surface.rounded(0x38ff453a, a.dp(999f).toFloat(), 0x70ff453a, max(1, a.dp(1f)))
            tv.setTextColor(0xffff9b95.toInt())
        } else {
            tv.background =
                TvV17Surface.rounded(0x18ffffff, a.dp(999f).toFloat(), 0x28ffffff, max(1, a.dp(1f)))
            tv.setTextColor(0xffb8c2d0.toInt())
        }
        val s = if (focused && !a.reduced) 1.03f else 1f
        tv.scaleX = s
        tv.scaleY = s
    }

    @JvmStatic
    fun styleOptionPill(a: MainActivity, pill: TextView, focused: Boolean, selected: Boolean) {
        if (focused) {
            pill.background =
                TvV17Surface.rounded(
                    MainActivity.WHITE,
                    a.dp(999f).toFloat(),
                    0xffffffff.toInt(),
                    max(1, a.dp(1.5f)),
                )
            pill.setTextColor(MainActivity.DARK)
            pill.setTypeface(null, Typeface.BOLD)
        } else if (selected) {
            pill.background =
                TvV17Surface.rounded(
                    0xdf0a84ff.toInt(),
                    a.dp(999f).toFloat(),
                    0x66ffffff,
                    max(1, a.dp(1f)),
                )
            pill.setTextColor(Color.WHITE)
            pill.setTypeface(null, Typeface.BOLD)
        } else {
            pill.background =
                TvV17Surface.rounded(0x18ffffff, a.dp(999f).toFloat(), 0x24ffffff, max(1, a.dp(1f)))
            pill.setTextColor(0xffdce3ed.toInt())
            pill.setTypeface(null, Typeface.NORMAL)
        }
        val s = if (focused && !a.reduced) 1.03f else 1f
        pill.scaleX = s
        pill.scaleY = s
    }
}
