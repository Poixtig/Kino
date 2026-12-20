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
        when (nextRowState) {
            2 -> {
                rowView.background =
                    TvV17Surface.rounded(
                        0xff0a84ff.toInt(),
                        a.dp(13f).toFloat(),
                        0x9980c2ff.toInt(),
                        a.dp(1f),
                    )
                badgeView.background =
                    TvV17Surface.rounded(0x38ffffff, a.dp(999f).toFloat(), 0, 0)
                badgeView.setTextColor(MainActivity.WHITE)
                nameView.setTextColor(MainActivity.WHITE)
                hintView.setTextColor(0xeef5f7fb.toInt())
            }
            1 -> {
                rowView.background =
                    TvV17Surface.rounded(
                        0xfff5f5f7.toInt(),
                        a.dp(13f).toFloat(),
                        0xffffffff.toInt(),
                        a.dp(1f),
                    )
                badgeView.background =
                    TvV17Surface.rounded(0x1f101013, a.dp(999f).toFloat(), 0, 0)
                badgeView.setTextColor(0xff101013.toInt())
                nameView.setTextColor(0xff101013.toInt())
                hintView.setTextColor(0xff48484a.toInt())
            }
            else -> {
                rowView.background =
                    TvV17Surface.rounded(
                        if (reducedTrans) 0xee202632.toInt() else 0x8a202632.toInt(),
                        a.dp(13f).toFloat(),
                        0x20ffffff,
                        a.dp(1f),
                    )
                badgeView.background =
                    TvV17Surface.rounded(0x24ffffff, a.dp(999f).toFloat(), 0, 0)
                badgeView.setTextColor(0xdcebebf5.toInt())
                nameView.setTextColor(MainActivity.WHITE)
                hintView.setTextColor(0x99ebebf5.toInt())
            }
        }

        chipView.text = "${index + 1} ${TvPlayerToolbarOrder.shortChipLabel(key)}"
        when (nextRowState) {
            2 -> {
                chipView.background =
                    TvV17Surface.rounded(
                        0xff0a84ff.toInt(),
                        a.dp(999f).toFloat(),
                        0x9980c2ff.toInt(),
                        a.dp(1f),
                    )
                chipView.setTextColor(MainActivity.WHITE)
                chipView.setTypeface(null, Typeface.BOLD)
            }
            1 -> {
                chipView.background =
                    TvV17Surface.rounded(
                        0xfff5f5f7.toInt(),
                        a.dp(999f).toFloat(),
                        0xffffffff.toInt(),
                        a.dp(1f),
                    )
                chipView.setTextColor(0xff101013.toInt())
                chipView.setTypeface(null, Typeface.BOLD)
            }
            else -> {
                chipView.background =
                    TvV17Surface.rounded(
                        0x26ffffff,
                        a.dp(999f).toFloat(),
                        0x1effffff,
                        a.dp(1f),
                    )
                chipView.setTextColor(0xdcebebf5.toInt())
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
