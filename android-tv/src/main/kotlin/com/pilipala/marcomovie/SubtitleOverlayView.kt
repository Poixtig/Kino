// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import java.util.Collections

/**
 * Wrapper around Media3 SubtitleView with full-screen interactive preview, continuous font size &
 * stroke/weight rendering, horizontal/vertical positioning, and center-axis guide lines (中轴线指引).
 */
internal class SubtitleOverlayView(context: Context) : FrameLayout(context) {
    @JvmField val delegate: SubtitleView
    private var currentCues: List<Cue> = Collections.emptyList()
    private var previewActive = false
    private var showAxisGuides = false
    private var currentStylePreset = 0
    private var currentWeight = 50
    private var currentSize = 45
    private var currentBottomDp = 24
    private var currentOffsetX = 0

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tempRect = RectF()
    private val pillRect = RectF()
    private val cnFm = Paint.FontMetrics()
    private val enFm = Paint.FontMetrics()

    init {
        setWillNotDraw(true)
        delegate = SubtitleView(context).apply {
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
            visibility = View.GONE
        }
        addView(delegate, LayoutParams(-1, -1))
        val density = context.resources.displayMetrics.density
        axisPaint.style = Paint.Style.STROKE
        axisPaint.pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
        applyStylePreset(0, 50)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    fun setFractionalTextSize(fractionOfHeight: Float) {
        delegate.setApplyEmbeddedFontSizes(false)
        delegate.setFractionalTextSize(fractionOfHeight)
        currentSize = Prefs.clampSubtitleSize(Math.round(fractionOfHeight * 1000f))
        invalidate()
    }

    fun setSubtitleSizeValue(size: Int) {
        currentSize = Prefs.clampSubtitleSize(size)
        delegate.setApplyEmbeddedFontSizes(false)
        delegate.setFractionalTextSize(currentSize / 1000f)
        invalidate()
    }

    fun setBottomPaddingFraction(fractionOfHeight: Float) {
        delegate.setBottomPaddingFraction(fractionOfHeight)
        currentBottomDp = Prefs.clampSubtitleBottom(Math.round((fractionOfHeight - 0.02f) * 650f))
        invalidate()
    }

    fun setSubtitleBottomDp(bottomDp: Int) {
        currentBottomDp = Prefs.clampSubtitleBottom(bottomDp)
        delegate.setBottomPaddingFraction(0.02f + (currentBottomDp / 650f))
        invalidate()
    }

    fun setHorizontalOffsetPercent(offsetPercent: Int) {
        currentOffsetX = Prefs.clampSubtitleOffsetX(offsetPercent)
        updateDelegateTranslationX(width)
        invalidate()
    }

    fun getHorizontalOffsetPercent(): Int = currentOffsetX

    fun getSubtitleBottomDp(): Int = currentBottomDp

    fun getSubtitleSizeValue(): Int = currentSize

    fun getSubtitleWeight(): Int = currentWeight

    fun getStylePreset(): Int = currentStylePreset

    fun setShowAxisGuides(show: Boolean) {
        if (showAxisGuides != show) {
            showAxisGuides = show
            setWillNotDraw(!previewActive && !showAxisGuides)
            invalidate()
        }
    }

    private fun updateDelegateTranslationX(width: Int) {
        val maxShift = Math.max(dp(80f), width * 0.30f)
        delegate.translationX = (currentOffsetX / 100f) * maxShift
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateDelegateTranslationX(w)
    }

    fun setUserDefaultStyle() {
        applyStylePreset(0, 50)
    }

    @JvmOverloads
    fun applyStylePreset(preset: Int, weight: Int = currentWeight) {
        val idx = Prefs.clampSubtitleStyle(preset)
        val w = Prefs.clampSubtitleWeight(weight)
        currentStylePreset = idx
        currentWeight = w
        delegate.setApplyEmbeddedStyles(false)

        val tf = typefaceForWeight(w)
        val fg = STYLE_COLORS[idx]
        val bg = if (idx == 5 || idx == 6) 0x88000000.toInt() else Color.TRANSPARENT
        val edgeType =
            if (idx == 7) {
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            } else {
                CaptionStyleCompat.EDGE_TYPE_OUTLINE
            }
        val edgeColor = if (w < 30) 0xCC000000.toInt() else 0xF2000000.toInt()

        val style = CaptionStyleCompat(fg, bg, Color.TRANSPARENT, edgeType, edgeColor, tf)
        delegate.setStyle(style)
        invalidate()
    }

    fun setPreviewActive(active: Boolean) {
        previewActive = active
        showAxisGuides = active
        setWillNotDraw(!previewActive && !showAxisGuides)
        refreshCues()
        invalidate()
    }

    fun isPreviewActive(): Boolean = previewActive

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        @Suppress("SENSELESS_COMPARISON")
        if (delegate != null) {
            delegate.setPadding(left, top, right, bottom)
        } else {
            super.setPadding(left, top, right, bottom)
        }
    }

    fun setCues(cues: List<Cue>?) {
        currentCues = cues ?: Collections.emptyList()
        refreshCues()
    }

    private fun refreshCues() {
        if (previewActive) {
            delegate.visibility = View.INVISIBLE
            return
        }
        val normalized = normalizeCuesForDisplay(currentCues, currentSize / 1000f)
        if (normalized.isNotEmpty()) {
            delegate.visibility = View.VISIBLE
            delegate.setCues(normalized)
        } else {
            delegate.setCues(Collections.emptyList())
            delegate.visibility = View.GONE
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!previewActive && !showAxisGuides) return

        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val centerX = w / 2f
        val centerY = h / 2f
        val maxShiftX = Math.max(dp(80f), w * 0.30f)
        val subCenterX = centerX + (currentOffsetX / 100f) * maxShiftX

        // Map bottomDp (0..180) to vertical position from bottom
        val bottomMarginPx = dp(24f) + (currentBottomDp / 180f) * Math.max(dp(160f), h * 0.56f)
        val baseTextPx = Math.max(dp(15f), Math.min(dp(44f), h * (currentSize / 1000f) * 0.88f))
        val subTextPx = baseTextPx * 0.72f
        val lineGap = dp(5f)
        val blockHeight = baseTextPx + subTextPx + lineGap + dp(16f)
        var subCenterY =
            Math.max(
                blockHeight * 0.6f + dp(20f),
                Math.min(h - blockHeight * 0.6f - dp(12f), h - bottomMarginPx)
            )

        val alignedX = Math.abs(currentOffsetX) <= 2
        val alignedDefaultY = Math.abs(currentBottomDp - 24) <= 2
        val alignedCenterY = Math.abs(subCenterY - centerY) <= dp(10f)

        // 1. Draw Center-Axis Guide Lines (中轴线指引)
        if (showAxisGuides) {
            axisPaint.strokeWidth = if (alignedX) dp(1.8f) else dp(1.1f)
            axisPaint.color = if (alignedX) 0xDDF2F4F8.toInt() else 0x58FFFFFF
            canvas.drawLine(centerX, dp(16f), centerX, h - dp(16f), axisPaint)

            axisPaint.strokeWidth = if (alignedCenterY) dp(1.6f) else dp(1.0f)
            axisPaint.color = if (alignedCenterY) 0xDDF2F4F8.toInt() else 0x38FFFFFF
            canvas.drawLine(dp(24f), centerY, w - dp(24f), centerY, axisPaint)

            axisPaint.strokeWidth = if (alignedDefaultY) dp(1.6f) else dp(1.0f)
            axisPaint.color = if (alignedDefaultY) 0xDD5AC8FA.toInt() else 0x525AC8FA
            canvas.drawLine(dp(36f), subCenterY, w - dp(36f), subCenterY, axisPaint)

            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = dp(1.2f)
            boxPaint.color = if (alignedX) 0xEEF2F4F8.toInt() else 0x66FFFFFF
            canvas.drawCircle(centerX, subCenterY, dp(5f), boxPaint)
        }

        // 2. Render live preview subtitle with continuous Size (25..65) & Weight (0..100)
        val tf = typefaceForWeight(currentWeight)
        val fakeBold = currentWeight >= 68
        val strokeWidthPx = dp(0.7f + (currentWeight / 100f) * 4.8f)

        fillPaint.typeface = tf
        fillPaint.isFakeBoldText = fakeBold
        fillPaint.textAlign = Paint.Align.CENTER
        fillPaint.color = STYLE_COLORS[currentStylePreset]
        if (currentStylePreset == 7) {
            fillPaint.setShadowLayer(dp(5f), 0f, dp(2f), 0xDD000000.toInt())
        } else {
            fillPaint.clearShadowLayer()
        }

        strokePaint.typeface = tf
        strokePaint.isFakeBoldText = fakeBold
        strokePaint.textAlign = Paint.Align.CENTER
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = strokeWidthPx
        strokePaint.color = 0xF0000000.toInt()

        fillPaint.textSize = baseTextPx
        fillPaint.getFontMetrics(cnFm)
        val cnLineH = Math.max(baseTextPx, cnFm.descent - cnFm.ascent)
        val w1 = fillPaint.measureText(PREVIEW_LINE_CN)
        fillPaint.textSize = subTextPx
        fillPaint.getFontMetrics(enFm)
        val enLineH = Math.max(subTextPx, enFm.descent - enFm.ascent)
        val w2 = fillPaint.measureText(PREVIEW_LINE_EN)
        val safeLineGap = Math.max(dp(6f), strokeWidthPx * 1.15f + dp(4f))
        val totalTextH = cnLineH + enLineH + safeLineGap
        val boxW = Math.min(w - dp(32f), Math.max(w1, w2) + dp(28f))
        val boxH = totalTextH + dp(18f)
        subCenterY =
            Math.max(
                boxH * 0.55f + dp(20f),
                Math.min(h - boxH * 0.55f - dp(12f), h - bottomMarginPx)
            )

        tempRect.set(
            subCenterX - boxW / 2f,
            subCenterY - boxH / 2f,
            subCenterX + boxW / 2f,
            subCenterY + boxH / 2f
        )

        if (currentStylePreset == 5 || currentStylePreset == 6) {
            boxPaint.style = Paint.Style.FILL
            boxPaint.color = 0x88000000.toInt()
            canvas.drawRoundRect(tempRect, dp(10f), dp(10f), boxPaint)
        }

        if (showAxisGuides) {
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = dp(1.2f)
            boxPaint.color = if (alignedX) 0xAAFFFFFF.toInt() else 0x665AC8FA
            canvas.drawRoundRect(tempRect, dp(10f), dp(10f), boxPaint)
        }

        val textTopY = subCenterY - totalTextH / 2f
        val line1Y = textTopY - cnFm.ascent
        val line2Y = textTopY + cnLineH + safeLineGap - enFm.ascent

        if (currentStylePreset != 7) {
            strokePaint.textSize = baseTextPx
            canvas.drawText(PREVIEW_LINE_CN, subCenterX, line1Y, strokePaint)
        }
        fillPaint.textSize = baseTextPx
        canvas.drawText(PREVIEW_LINE_CN, subCenterX, line1Y, fillPaint)

        if (currentStylePreset != 7) {
            strokePaint.textSize = subTextPx
            strokePaint.strokeWidth = strokeWidthPx * 0.82f
            canvas.drawText(PREVIEW_LINE_EN, subCenterX, line2Y, strokePaint)
        }
        fillPaint.textSize = subTextPx
        canvas.drawText(PREVIEW_LINE_EN, subCenterX, line2Y, fillPaint)

        // 3. Draw small alignment pill badge right above the subtitle bounding box
        if (showAxisGuides) {
            val alignText =
                (if (alignedX) {
                    "中轴线已对齐 ✓"
                } else {
                    "水平偏移 ${if (currentOffsetX > 0) "+" else ""}$currentOffsetX"
                }) +
                    "  ·  高度 ${currentBottomDp}dp  ·  字号 $currentSize  ·  粗细 $currentWeight"
            badgePaint.textSize = dp(11.5f)
            badgePaint.typeface = TF_MEDIUM_BOLD
            badgePaint.textAlign = Paint.Align.CENTER
            val bw = badgePaint.measureText(alignText) + dp(20f)
            val bh = dp(24f)
            val by = Math.max(dp(12f), tempRect.top - bh - dp(8f))
            pillRect.set(subCenterX - bw / 2f, by, subCenterX + bw / 2f, by + bh)
            boxPaint.style = Paint.Style.FILL
            boxPaint.color = 0xD8121A17.toInt()
            canvas.drawRoundRect(pillRect, dp(12f), dp(12f), boxPaint)
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = dp(1f)
            boxPaint.color = if (alignedX) 0xAAFFFFFF.toInt() else 0x55FFFFFF
            canvas.drawRoundRect(pillRect, dp(12f), dp(12f), boxPaint)
            badgePaint.color = if (alignedX) 0xFFF2F4F8.toInt() else 0xFFE5E7EB.toInt()
            canvas.drawText(alignText, subCenterX, by + bh * 0.68f, badgePaint)
        }
    }

    companion object {
        @JvmField
        val STYLE_NAMES: Array<String> =
            arrayOf(
                "纯白黑边 · 透明底",
                "暖黄黑边 · 透明底",
                "天青黑边 · 透明底",
                "翠绿黑边 · 透明底",
                "珊瑚粉边 · 透明底",
                "纯白字幕 · 毛玻璃黑底",
                "暖黄字幕 · 毛玻璃黑底",
                "纯白极简 · 柔和阴影"
            )
        @JvmField val STYLE_LABELS: Array<String> = STYLE_NAMES
        @JvmField
        val STYLE_COLORS: IntArray =
            intArrayOf(
                Color.WHITE,
                0xFFFFE066.toInt(),
                0xFF8BE9FD.toInt(),
                0xFF69F0AE.toInt(),
                0xFFFF9EBB.toInt(),
                Color.WHITE,
                0xFFFFE066.toInt(),
                Color.WHITE
            )

        private const val PREVIEW_LINE_CN = "那晚的星光穿过银幕，落在了故事开始的地方"
        private const val PREVIEW_LINE_EN = "The starlight fell where the story began."
        private val TF_LIGHT: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        private val TF_REGULAR: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        private val TF_MEDIUM_BOLD: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        private val TF_BLACK_BOLD: Typeface = Typeface.create("sans-serif-black", Typeface.BOLD)

        private fun typefaceForWeight(weight: Int): Typeface =
            when {
                weight < 25 -> TF_LIGHT
                weight < 48 -> TF_REGULAR
                weight < 75 -> TF_MEDIUM_BOLD
                else -> TF_BLACK_BOLD
            }

        @JvmStatic
        fun bgStyleLabel(preset: Int): String = styleName(preset)

        @JvmStatic
        fun styleName(preset: Int): String = STYLE_NAMES[Prefs.clampSubtitleStyle(preset)]

        @JvmStatic
        fun normalizeCuesForDisplay(rawCues: List<Cue>?, fractionalTextSize: Float): List<Cue> {
            return KinoSubtitleCueNormalizer.normalizeCuesForDisplay(rawCues, fractionalTextSize)
        }
    }
}
