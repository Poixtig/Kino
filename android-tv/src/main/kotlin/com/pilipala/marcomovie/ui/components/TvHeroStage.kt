// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Unified Apple TV+ / Infuse 8 full-bleed Hero stage container:
 * - Edge-to-edge 16:9 fanart backdrop with smooth `280ms` crossfade (skipped on reduced-motion).
 * - Dual-axis obsidian scrims (horizontal left→right + vertical bottom→top into `BG_CANVAS`).
 * - ClearLogo image slot with `34sp` Bold title fallback, single-line `tnum` metadata, capped 4 badges.
 */
internal class TvHeroStage(context: Context) : FrameLayout(context) {
    val backdropView: ImageView
    val logoView: ImageView
    val titleView: TextView
    val metadataView: TextView
    val badgeRow: LinearLayout
    val summaryView: TextView
    val actionSlot: LinearLayout
    val overlayColumn: LinearLayout

    init {
        setBackgroundColor(TvDesignTokens.BG_CANVAS)
        clipChildren = false
        clipToPadding = false
        elevation = 0f

        backdropView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            elevation = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(backdropView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val horizScrim = View(context).apply {
            background = TvDesignTokens.createHeroHorizontalScrim()
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(horizScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val vertScrim = View(context).apply {
            background = TvDesignTokens.createHeroVerticalScrim()
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(vertScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        overlayColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val padH = TvDesignTokens.dp(context, TvDesignTokens.SAFE_HORIZONTAL_DP.toFloat())
            val padB = TvDesignTokens.dp(context, TvDesignTokens.SPACE_XL_DP.toFloat())
            setPadding(padH, TvDesignTokens.dp(context, TvDesignTokens.SAFE_VERTICAL_DP.toFloat()), padH, padB)
        }

        logoView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_START
            adjustViewBounds = true
            maxHeight = TvDesignTokens.dp(context, 78f)
            maxWidth = TvDesignTokens.dp(context, 340f)
            visibility = GONE
            elevation = 0f
        }
        overlayColumn.addView(
            logoView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, TvDesignTokens.dp(context, 72f)),
        )

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.DISPLAY_HERO_SP)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TvDesignTokens.TEXT_PRIMARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setLineSpacing(0f, 1.12f)
        }
        overlayColumn.addView(
            titleView,
            LinearLayout.LayoutParams(TvDesignTokens.dp(context, 560f), LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        metadataView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(TvDesignTokens.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            TvDesignTokens.applyTabularNums(this)
        }
        overlayColumn.addView(
            metadataView,
            LinearLayout.LayoutParams(TvDesignTokens.dp(context, 560f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TvDesignTokens.dp(context, TvDesignTokens.SPACE_XS_DP.toFloat())
            },
        )

        badgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
        }
        overlayColumn.addView(
            badgeRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TvDesignTokens.dp(context, TvDesignTokens.SPACE_SM_DP.toFloat())
            },
        )

        summaryView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.BODY_PRIMARY_SP)
            setTextColor(TvDesignTokens.TEXT_SECONDARY)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setLineSpacing(0f, 1.38f)
        }
        overlayColumn.addView(
            summaryView,
            LinearLayout.LayoutParams(TvDesignTokens.dp(context, 540f), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TvDesignTokens.dp(context, TvDesignTokens.SPACE_SM_DP.toFloat())
            },
        )

        actionSlot = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = GONE
        }
        overlayColumn.addView(
            actionSlot,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = TvDesignTokens.dp(context, TvDesignTokens.SPACE_LG_DP.toFloat())
            },
        )

        addView(
            overlayColumn,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START),
        )
    }

    /** Replaces badge chips, strictly capped at [TvDesignTokens.MAX_HERO_BADGES] to prevent clutter. */
    fun setBadges(labels: List<String>, goldHighlightFirst: Boolean = false) {
        badgeRow.removeAllViews()
        val capped = labels.filter { it.isNotBlank() }.take(TvDesignTokens.MAX_HERO_BADGES)
        if (capped.isEmpty()) {
            badgeRow.visibility = GONE
            return
        }
        badgeRow.visibility = VISIBLE
        val gap = TvDesignTokens.dp(context, 8f)
        val r = TvDesignTokens.dp(context, TvDesignTokens.RADIUS_BADGE_DP.toFloat()).toFloat()
        for (i in capped.indices) {
            val isGold = goldHighlightFirst && i == 0
            val chip = TextView(context).apply {
                text = capped[i]
                textSize = 11.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (isGold) TvDesignTokens.ACCENT_HDR_GOLD else TvDesignTokens.TEXT_PRIMARY)
                includeFontPadding = false
                background = GradientDrawable().apply {
                    setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                    cornerRadius = r
                    setStroke(
                        maxOf(1, TvDesignTokens.dp(context, 0.8f)),
                        if (isGold) 0x66FFD84A else TvDesignTokens.STROKE_HAIRLINE,
                    )
                }
                val ph = TvDesignTokens.dp(context, 9f)
                val pv = TvDesignTokens.dp(context, 3.5f)
                setPadding(ph, pv, ph, pv)
                TvDesignTokens.applyTabularNums(this)
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            if (i > 0) lp.leftMargin = gap
            badgeRow.addView(chip, lp)
        }
    }

    fun showClearLogo(show: Boolean) {
        logoView.visibility = if (show) VISIBLE else GONE
        titleView.visibility = if (show) GONE else VISIBLE
    }
}
