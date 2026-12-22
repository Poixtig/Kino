// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Pane height computation, scroll container chrome, and anime/episode row focus styling extracted
 * from [TvDanmuSearchDialog].
 */
internal object KinoDanmuSearchDialogUiSupport {

    @JvmStatic
    fun computePaneHeightPx(a: MainActivity): Int {
        val visibleRect = Rect()
        a.window?.decorView?.getWindowVisibleDisplayFrame(visibleRect)
        val visibleH =
            if (visibleRect.height() > 0) {
                min(a.windowHeight(), visibleRect.height())
            } else {
                a.windowHeight()
            }
        val outerMarginY = min(a.dp(48f), max(0, visibleH / 10))
        val avail = max(0, visibleH - outerMarginY - a.dp(248f))
        val minPreferred = min(a.dp(140f), avail)
        return max(minPreferred, min(a.dp(270f), avail))
    }

    @JvmStatic
    fun stylePaneScroll(a: MainActivity, sv: TvScrollView) {
        sv.background =
            TvV17Surface.rounded(0x4016161a, a.dp(10f).toFloat(), 0x28ffffff, max(1, a.dp(1f)))
        val pad = a.dp(6f)
        sv.setPadding(pad, pad, pad, pad)
        sv.clipChildren = false
        sv.clipToPadding = false
        sv.isVerticalScrollBarEnabled = false
    }

    @JvmStatic
    fun applyAnimeRowStyle(
        a: MainActivity,
        tv: TextView,
        focused: Boolean,
        selected: Boolean,
        baseLabel: String?,
    ) {
        val prefix = if (selected) "▸ " else ""
        tv.text = prefix + (baseLabel ?: "")
        if (focused) {
            tv.background =
                TvV17Surface.rounded(
                    0xfff5f5f7.toInt(),
                    a.dp(8f).toFloat(),
                    0xffffffff.toInt(),
                    max(1, a.dp(1.5f)),
                )
            tv.setTextColor(MainActivity.DARK)
            tv.setTypeface(null, Typeface.BOLD)
        } else if (selected) {
            tv.background =
                TvV17Surface.rounded(
                    0x2effffff,
                    a.dp(8f).toFloat(),
                    0xfff5f5f7.toInt(),
                    max(1, a.dp(1.5f)),
                )
            tv.setTextColor(Color.WHITE)
            tv.setTypeface(null, Typeface.BOLD)
        } else {
            tv.background = TvV17Surface.rounded(0x12ffffff, a.dp(8f).toFloat(), 0, 0)
            tv.setTextColor(0xffd8e0ea.toInt())
            tv.setTypeface(null, Typeface.NORMAL)
        }
    }

    @JvmStatic
    fun applyEpisodeRowStyle(
        a: MainActivity,
        tv: TextView,
        focused: Boolean,
        isPreMatched: Boolean,
        baseLabel: String?,
    ) {
        val prefix = if (isPreMatched) "✓ " else ""
        tv.text = prefix + (baseLabel ?: "")
        if (focused) {
            tv.background =
                TvV17Surface.rounded(
                    0xfff5f5f7.toInt(),
                    a.dp(8f).toFloat(),
                    0xffffffff.toInt(),
                    max(1, a.dp(1.5f)),
                )
            tv.setTextColor(MainActivity.DARK)
            tv.setTypeface(null, Typeface.BOLD)
        } else if (isPreMatched) {
            tv.background =
                TvV17Surface.rounded(0x2EFFFFFF, a.dp(8f).toFloat(), 0x73FFFFFF, max(1, a.dp(1f)))
            tv.setTextColor(0xffe8fff0.toInt())
            tv.setTypeface(null, Typeface.BOLD)
        } else {
            tv.background = TvV17Surface.rounded(0x12ffffff, a.dp(8f).toFloat(), 0, 0)
            tv.setTextColor(0xffd8e0ea.toInt())
            tv.setTypeface(null, Typeface.NORMAL)
        }
    }
}
