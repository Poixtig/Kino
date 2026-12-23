// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Typeface
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * UI styling, hint formatting, clipped viewport, and window chrome helpers
 * extracted from [TvToolbarOrderDialog].
 */
internal object KinoToolbarOrderDialogUiSupport {

    @JvmStatic
    fun buildRowHint(index: Int, total: Int, focused: Boolean, grabbed: Boolean): String {
        if (grabbed) {
            return "● 移动中 · ▲▼◀▶ 调序 · 确认放下"
        }
        if (focused) {
            return when {
                index == 0 -> "确认抓起 · 右移 ▶"
                index == total - 1 -> "◀ 左移 · 确认抓起"
                else -> "◀ 左移 · 确认抓起 · 右移 ▶"
            }
        }
        return (if (index > 0) "◀ " else "   ") +
            "第 " +
            (index + 1) +
            " 位" +
            (if (index < total - 1) " ▶" else "   ")
    }

    @JvmStatic
    fun styleRowAndChip(
        a: MainActivity,
        rowView: LinearLayout,
        badgeView: TextView,
        nameView: TextView,
        hintView: TextView,
        chipView: TextView,
        index: Int,
        key: String,
        focused: Boolean,
        grabbed: Boolean,
        reducedTrans: Boolean,
    ) {
        val nextRowState = if (grabbed) 2 else if (focused) 1 else 0
        rowView.elevation = 0f
        when (nextRowState) {
            2 -> {
                rowView.background =
                    TvV17Surface.rounded(
                        TvDesignTokens.SURFACE_GLASS_HIGH,
                        a.dp(13f).toFloat(),
                        TvDesignTokens.FOCUS_RIM_WHITE,
                        maxOf(2, a.dp(2f)),
                    )
                badgeView.background =
                    TvV17Surface.rounded(TvDesignTokens.FOCUS_FILL_PEARL, a.dp(999f).toFloat(), 0, 0)
                badgeView.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
                nameView.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                hintView.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            }
            1 -> {
                rowView.background =
                    TvV17Surface.rounded(
                        TvDesignTokens.FOCUS_FILL_PEARL,
                        a.dp(13f).toFloat(),
                        TvDesignTokens.FOCUS_RIM_WHITE,
                        maxOf(2, a.dp(2f)),
                    )
                badgeView.background =
                    TvV17Surface.rounded(0x1f0c0d10, a.dp(999f).toFloat(), 0, 0)
                badgeView.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
                nameView.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
                hintView.setTextColor(0xff48484a.toInt())
            }
            else -> {
                rowView.background =
                    TvV17Surface.rounded(
                        if (reducedTrans) TvDesignTokens.BG_ELEVATED else TvDesignTokens.SURFACE_GLASS_LOW,
                        a.dp(13f).toFloat(),
                        TvDesignTokens.STROKE_HAIRLINE,
                        maxOf(1, a.dp(1f)),
                    )
                badgeView.background =
                    TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_MID, a.dp(999f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
                badgeView.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                nameView.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                hintView.setTextColor(TvDesignTokens.TEXT_SECONDARY)
            }
        }

        chipView.text = "${index + 1} ${TvPlayerToolbarOrder.shortChipLabel(key)}"
        when (nextRowState) {
            2 -> {
                chipView.background =
                    TvV17Surface.rounded(
                        TvDesignTokens.SURFACE_GLASS_HIGH,
                        a.dp(999f).toFloat(),
                        TvDesignTokens.FOCUS_RIM_WHITE,
                        maxOf(2, a.dp(1.5f)),
                    )
                chipView.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                chipView.setTypeface(null, Typeface.BOLD)
            }
            1 -> {
                chipView.background =
                    TvV17Surface.rounded(
                        TvDesignTokens.FOCUS_FILL_PEARL,
                        a.dp(999f).toFloat(),
                        TvDesignTokens.FOCUS_RIM_WHITE,
                        maxOf(1, a.dp(1f)),
                    )
                chipView.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
                chipView.setTypeface(null, Typeface.BOLD)
            }
            else -> {
                chipView.background =
                    TvV17Surface.rounded(
                        TvDesignTokens.SURFACE_GLASS_LOW,
                        a.dp(999f).toFloat(),
                        TvDesignTokens.STROKE_HAIRLINE,
                        maxOf(1, a.dp(1f)),
                    )
                chipView.setTextColor(TvDesignTokens.TEXT_SECONDARY)
                chipView.setTypeface(null, Typeface.NORMAL)
            }
        }
    }

    @JvmStatic
    fun styleFooterButton(a: MainActivity, fb: Button, focused: Boolean) {
        FocusMotion.style(
            a,
            fb,
            focused,
            0xff282832.toInt(),
            MainActivity.WHITE,
            19,
            0xffe6e6ee.toInt(),
            MainActivity.DARK,
            false,
            1.02f,
        )
    }

    @JvmStatic
    fun createClippedViewport(a: MainActivity, scroller: TvScrollView): FrameLayout {
        val viewport =
            object : FrameLayout(a) {
                override fun dispatchDraw(c: Canvas) {
                    val save = c.save()
                    c.clipRect(0, 0, width, height)
                    super.dispatchDraw(c)
                    c.restoreToCount(save)
                }
            }
        viewport.tag = "scroll-viewport-clip"
        viewport.clipChildren = true
        viewport.clipToPadding = true
        viewport.addView(scroller, FrameLayout.LayoutParams(-1, -1))
        return viewport
    }

    @JvmStatic
    fun applyDialogWindowChrome(
        dialog: Dialog,
        width: Int,
        maxDialogH: Int,
        needOuterScroll: Boolean,
    ) {
        val w = dialog.window ?: return
        w.setBackgroundDrawableResource(android.R.color.transparent)
        w.setLayout(width, if (needOuterScroll) maxDialogH else -2)
        w.setGravity(Gravity.CENTER)
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val attrs = w.attributes
        attrs.dimAmount = 0.56f
        w.attributes = attrs
        @Suppress("DEPRECATION")
        w.decorView.systemUiVisibility = 5894
    }
}
