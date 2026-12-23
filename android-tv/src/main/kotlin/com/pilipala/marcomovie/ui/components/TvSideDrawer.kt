// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Unified right-edge floating drawer for in-player menus (episodes, source switching, audio/sub,
 * danmu, decoder) and live TV channel switching. Never interrupts background video decoding.
 *
 * Geometry follows the master plan: `380dp–420dp` width, `16dp` screen margin, `26dp` radius.
 */
internal class TvSideDrawer(
    host: MainActivity?,
    context: Context,
    title: String,
    subtitle: String? = null,
    widthDp: Float = TvDesignTokens.DRAWER_WIDTH_DP.toFloat(),
    private val onDismissRequest: (() -> Unit)? = null,
) : FrameLayout(context) {

    val panel: LinearLayout
    val headerTitle: TextView
    val headerSubtitle: TextView?
    val contentContainer: LinearLayout
    val scrollView: ScrollView

    init {
        elevation = 0f
        isClickable = false
        val margin = TvDesignTokens.dp(context, TvDesignTokens.DRAWER_MARGIN_DP.toFloat())
        val drawerW = TvDesignTokens.dp(context, widthDp.coerceIn(380f, 420f))
        val tier = TvGlassTier.currentTier(host)
        val radiusPx = TvDesignTokens.dp(context, TvDesignTokens.RADIUS_MODAL_DP.toFloat()).toFloat()

        panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 0f
            background = TvGlassTier.createLiquidPanel(host, radiusPx, tier)
            val pad = TvDesignTokens.dp(context, TvDesignTokens.SPACE_LG_DP.toFloat())
            setPadding(pad, pad, pad, pad)
        }

        headerTitle = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.TITLE_SECTION_SP)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TvDesignTokens.TEXT_PRIMARY)
            includeFontPadding = false
        }
        panel.addView(headerTitle)

        headerSubtitle = if (!subtitle.isNullOrBlank()) {
            TextView(context).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
                includeFontPadding = false
                TvDesignTokens.applyTabularNums(this)
            }.also {
                panel.addView(
                    it,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = TvDesignTokens.dp(context, 4f) },
                )
            }
        } else null

        contentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        scrollView = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            addView(
                contentContainer,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
            )
        }
        panel.addView(
            scrollView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = TvDesignTokens.dp(context, TvDesignTokens.SPACE_MD_DP.toFloat())
            },
        )

        addView(
            panel,
            LayoutParams(drawerW, LayoutParams.MATCH_PARENT, Gravity.END).apply {
                topMargin = margin
                bottomMargin = margin
                rightMargin = margin
            },
        )
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
        ) {
            val dismiss = onDismissRequest
            if (dismiss != null && event.keyCode == KeyEvent.KEYCODE_BACK) {
                dismiss()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
