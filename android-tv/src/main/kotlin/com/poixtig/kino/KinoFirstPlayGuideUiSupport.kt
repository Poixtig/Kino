// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost

/**
 * Chapter UI synchronization, pagination dots, spotlight target lookup, and button styling
 * helpers extracted from [TvFirstPlayGuideOverlay].
 */
internal object KinoFirstPlayGuideUiSupport {

    @JvmStatic
    fun syncChapterUi(
        a: KinoAppHost,
        zh: Boolean,
        info: TvAppleGuideStageView.ChapterInfo,
        eyebrowView: TextView,
        titleView: TextView,
        detailView: TextView,
        dotsRow: LinearLayout,
        nextBtn: TextView,
    ) {
        eyebrowView.text =
            "${if (zh) "首次播放导览 · " else "Playback Guide · "}${info.index + 1}/${TvAppleGuideStageView.PLAYER_CHAPTER_COUNT}"
        titleView.text = info.headline
        detailView.text = info.detail
        renderDots(a, dotsRow, info.index)
        nextBtn.text =
            if (info.index >= TvAppleGuideStageView.PLAYER_CHAPTER_COUNT - 1) {
                if (zh) "完成 ›" else "Done ›"
            } else {
                if (zh) "下一项 ›" else "Next ›"
            }
    }

    @JvmStatic
    fun renderDots(a: KinoAppHost, dotsRow: LinearLayout, active: Int) {
        dotsRow.removeAllViews()
        val radius = a.dpPx(4f).toFloat()
        val margin = a.dpPx(3f)
        val dotH = a.dpPx(6f)
        for (i in 0 until TvAppleGuideStageView.PLAYER_CHAPTER_COUNT) {
            val dot = View(a.asActivity())
            val bg =
                GradientDrawable().apply {
                    cornerRadius = radius
                    setColor(if (i == active) 0xfff5f5f7.toInt() else 0x44ffffff)
                }
            UiCompat.setBackground(dot, bg)
            val lp = LinearLayout.LayoutParams(a.dpPx(if (i == active) 18f else 6f), dotH)
            lp.leftMargin = margin
            lp.rightMargin = margin
            dotsRow.addView(dot, lp)
        }
    }

    @JvmStatic
    fun findSpotlightTarget(
        lookup: TvFirstPlayGuideOverlay.ButtonLookup?,
        buttonKey: String?,
    ): View? {
        if (lookup == null) return null
        var btn = lookup.findToolbarButton(buttonKey)
        if (btn == null || !btn.isShown) {
            btn = lookup.findToolbarButton(TvPlayerToolbarOrder.KEY_MORE)
        }
        if (btn == null || !btn.isShown) {
            btn = lookup.findToolbarButton(TvPlayerToolbarOrder.KEY_PLAY_PAUSE)
        }
        return if (btn != null && btn.isShown && btn.width > 0 && btn.height > 0) btn else null
    }

    @JvmStatic
    fun makeButton(a: KinoAppHost, label: String, primary: Boolean): TextView {
        val btn = TextView(a.asActivity()).apply {
            text = label
            setTextColor(if (primary) 0xff101218.toInt() else 0xfff5f5f7.toInt())
            textSize = 13.5f
            fontFeatureSettings = "kern"
        }
        btn.setTypeface(null, Typeface.BOLD)
        btn.gravity = Gravity.CENTER
        btn.isFocusable = true
        btn.isClickable = true
        btn.setSingleLine(true)
        btn.setPadding(a.dpPx(16f), a.dpPx(8f), a.dpPx(16f), a.dpPx(8f))
        UiCompat.setDefaultFocusHighlightEnabled(btn, false)
        styleBtn(a, btn, primary, false)
        btn.setOnFocusChangeListener { _, focused ->
            styleBtn(a, btn, primary, focused)
            btn.animate().cancel()
            if (a.isReducedMotion) {
                btn.scaleX = 1f
                btn.scaleY = 1f
            } else {
                val sc = if (focused) 1.055f else 1f
                btn.animate()
                    .scaleX(sc)
                    .scaleY(sc)
                    .setDuration(140L)
                    .setInterpolator(FocusMotion.tvSpringCurve())
                    .start()
            }
        }
        return btn
    }

    @JvmStatic
    fun styleBtn(a: KinoAppHost, btn: TextView, primary: Boolean, focused: Boolean) {
        val bg =
            (btn.background as? GradientDrawable)
                ?: GradientDrawable().also {
                    it.cornerRadius = a.dpPx(999f).toFloat()
                    UiCompat.setBackground(btn, it)
                }
        when {
            focused -> {
                bg.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
                bg.setStroke(maxOf(1, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
                btn.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
            }
            primary -> {
                bg.setColor(TvDesignTokens.SURFACE_GLASS_HIGH)
                bg.setStroke(maxOf(1, a.dpPx(1f)), TvDesignTokens.STROKE_SPECULAR)
                btn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            }
            else -> {
                bg.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                bg.setStroke(maxOf(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE)
                btn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            }
        }
        UiCompat.setElevation(btn, 0f)
    }
}
