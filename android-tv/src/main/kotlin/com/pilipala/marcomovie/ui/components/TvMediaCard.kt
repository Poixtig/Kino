// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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
 * Unified 10-foot media card supporting both `2:3` poster and `16:9` widescreen episode /
 * continue-watching presentations.
 *
 * Key design choices:
 * - Zero dynamic elevation / translationZ on TV (`elevation = 0f`), zero `onDraw()` allocations.
 * - Focus draws a crisp `2.5dp` white mirror rim over a pre-allocated [RectF] and applies
 *   `1.08x` scale-lift via [FocusMotion.SpringHandle] (instant snap during rapid D-pad repeats).
 * - Incorporates [TvPlayedProgressBar] (Wholphin #1989 dark track) and optional watched checkmark
 *   disc badge (DexHub / Trakt style).
 */
internal class TvMediaCard(
    private val host: MainActivity?,
    context: Context,
    val aspect: Aspect = Aspect.POSTER_2_3,
    cardWidthDp: Float = if (aspect == Aspect.WIDE_16_9) 248f else 156f,
) : LinearLayout(context) {

    enum class Aspect { POSTER_2_3, WIDE_16_9 }

    val artworkFrame: ArtworkFrame
    val posterView: ImageView
    val badgeView: TextView
    val watchedBadge: TextView
    val progressBar: TvPlayedProgressBar
    val titleView: TextView
    val subtitleView: TextView

    private val radiusPx: Float = TvDesignTokens.dp(context, TvDesignTokens.RADIUS_CARD_DP.toFloat()).toFloat()
    private val springHandle: FocusMotion.SpringHandle?

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        isFocusable = true
        isClickable = true
        elevation = 0f
        UiCompat.setDefaultFocusHighlightEnabled(this, false)

        val cardW = TvDesignTokens.dp(context, cardWidthDp)
        val artH = if (aspect == Aspect.WIDE_16_9) (cardW * 9f / 16f).toInt() else (cardW * 3f / 2f).toInt()
        layoutParams = LayoutParams(cardW, LayoutParams.WRAP_CONTENT)

        artworkFrame = ArtworkFrame(context, radiusPx, TvDesignTokens.dp(context, TvDesignTokens.FOCUS_STROKE_DP).toFloat())
        artworkFrame.background = GradientDrawable().apply {
            setColor(TvDesignTokens.BG_ELEVATED)
            cornerRadius = radiusPx
        }
        artworkFrame.clipToOutline = true

        posterView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            elevation = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        artworkFrame.addView(posterView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val scrimView = View(context).apply {
            background = TvDesignTokens.createCardBottomScrim(radiusPx)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val scrimH = (artH * 0.42f).toInt()
        artworkFrame.addView(
            scrimView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, scrimH, Gravity.BOTTOM),
        )

        badgeView = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(TvDesignTokens.TEXT_PRIMARY)
            isSingleLine = true
            includeFontPadding = false
            background = GradientDrawable().apply {
                setColor(TvDesignTokens.SURFACE_GLASS_HIGH)
                cornerRadius = TvDesignTokens.dp(context, TvDesignTokens.RADIUS_BADGE_DP.toFloat()).toFloat()
                setStroke(maxOf(1, TvDesignTokens.dp(context, 0.75f)), TvDesignTokens.STROKE_HAIRLINE)
            }
            val ph = TvDesignTokens.dp(context, 7f)
            val pv = TvDesignTokens.dp(context, 3f)
            setPadding(ph, pv, ph, pv)
            visibility = GONE
            TvDesignTokens.applyTabularNums(this)
        }
        artworkFrame.addView(
            badgeView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                leftMargin = TvDesignTokens.dp(context, 8f)
                topMargin = TvDesignTokens.dp(context, 8f)
            },
        )

        watchedBadge = TextView(context).apply {
            text = "✓"
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TvDesignTokens.WATCHED_CHECK_FG)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(TvDesignTokens.WATCHED_CHECK_BG)
            }
            visibility = GONE
        }
        val checkSize = TvDesignTokens.dp(context, 20f)
        artworkFrame.addView(
            watchedBadge,
            FrameLayout.LayoutParams(checkSize, checkSize, Gravity.TOP or Gravity.END).apply {
                rightMargin = TvDesignTokens.dp(context, 8f)
                topMargin = TvDesignTokens.dp(context, 8f)
            },
        )

        progressBar = TvPlayedProgressBar(context)
        val barInset = TvDesignTokens.dp(context, TvDesignTokens.PROGRESS_INSET_DP)
        val barH = maxOf(2, TvDesignTokens.dp(context, TvDesignTokens.PROGRESS_HEIGHT_DP))
        artworkFrame.addView(
            progressBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barH, Gravity.BOTTOM).apply {
                leftMargin = barInset
                rightMargin = barInset
                bottomMargin = barInset
            },
        )

        addView(artworkFrame, LayoutParams(cardW, artH))

        titleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.BODY_PRIMARY_SP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(TvDesignTokens.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        addView(
            titleView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = TvDesignTokens.dp(context, 8f)
                leftMargin = TvDesignTokens.dp(context, 2f)
                rightMargin = TvDesignTokens.dp(context, 2f)
            },
        )

        subtitleView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
            setTextColor(TvDesignTokens.TEXT_TERTIARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            visibility = GONE
            TvDesignTokens.applyTabularNums(this)
        }
        addView(
            subtitleView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = TvDesignTokens.dp(context, 2f)
                leftMargin = TvDesignTokens.dp(context, 2f)
                rightMargin = TvDesignTokens.dp(context, 2f)
            },
        )

        springHandle = FocusMotion.bindCustomSpring(
            host,
            artworkFrame,
            TvDesignTokens.MEDIA_CARD_SCALE,
        ) { p ->
            artworkFrame.setFocusProgress(p)
            titleView.setTextColor(FocusMotion.lerpColor(TvDesignTokens.TEXT_SECONDARY, TvDesignTokens.TEXT_PRIMARY, p))
        }

        setOnFocusChangeListener { _, hasFocus ->
            springHandle?.setFocused(hasFocus)
        }
    }

    fun bind(
        title: String,
        subtitle: String? = null,
        badge: String? = null,
        watched: Boolean = false,
        progressFraction: Float = 0f,
    ) {
        titleView.text = title
        if (subtitle.isNullOrBlank()) {
            subtitleView.visibility = GONE
        } else {
            subtitleView.text = subtitle
            subtitleView.visibility = VISIBLE
        }
        if (badge.isNullOrBlank()) {
            badgeView.visibility = GONE
        } else {
            badgeView.text = badge
            badgeView.visibility = VISIBLE
        }
        watchedBadge.visibility = if (watched) VISIBLE else GONE
        progressBar.progress = progressFraction
    }

    /** FrameLayout rendering a crisp rounded white focus border without allocating in [dispatchDraw]. */
    internal class ArtworkFrame(
        context: Context,
        private val radiusPx: Float,
        private val strokePx: Float,
    ) : FrameLayout(context) {
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TvDesignTokens.FOCUS_RIM_WHITE
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            alpha = 0
        }
        private val rimRect = RectF()
        private var focusProgress = 0f

        fun setFocusProgress(p: Float) {
            val clamped = p.coerceIn(0f, 1f)
            if (focusProgress != clamped) {
                focusProgress = clamped
                rimPaint.alpha = (clamped * 255f).toInt()
                invalidate()
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            super.dispatchDraw(canvas)
            if (focusProgress > 0.01f && width > 0 && height > 0) {
                val half = strokePx * 0.5f
                rimRect.set(half, half, width - half, height - half)
                val r = maxOf(0f, radiusPx - half)
                canvas.drawRoundRect(rimRect, r, r, rimPaint)
            }
        }
    }
}
