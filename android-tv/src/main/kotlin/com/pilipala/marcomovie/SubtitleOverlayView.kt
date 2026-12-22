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
import java.util.ArrayList
import java.util.Collections
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Cinema-grade subtitle overlay combining:
 * 1) Custom zero-allocation Canvas renderer for text cues (SRT/ASS/WebVTT) using bundled
 *    Source Han Sans SC Variable Font (思源黑体可变版) with unified viewport-percentage sizing,
 *    dual-layer thin anti-aliased outline + diffused drop shadow, and HDR soft-white palette.
 * 2) Native Media3 [SubtitleView] delegate strictly for bitmap cues (PGS/VobSub).
 *
 * Preview mode and live playback share the exact same coordinate, sizing, stroke, and shadow math.
 */
class SubtitleOverlayView(context: Context) : FrameLayout(context) {
    @JvmField val delegate: SubtitleView
    private var currentCues: List<Cue> = Collections.emptyList()
    private val activeBottomLines = ArrayList<String>(4)
    private val activeTopLines = ArrayList<String>(4)
    private var hasBitmapCues = false
    private var previewActive = false
    private var showAxisGuides = false
    private var currentStylePreset = DEFAULT_STYLE
    private var currentWeight = DEFAULT_WEIGHT
    private var currentSize = DEFAULT_SIZE
    private var currentBottomDp = DEFAULT_BOTTOM_DP
    private var currentOffsetX = 0

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tempRect = RectF()
    private val pillRect = RectF()
    private val lineFm = Paint.FontMetrics()
    private val wrappedLines = ArrayList<String>(8)
    private val wrappedIsSecondary = BooleanArray(16)
    private var cinemaTypeface: Typeface = KinoSubtitleTypeface.get(context, DEFAULT_WEIGHT)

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
        axisPaint.pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
        applyStylePreset(DEFAULT_STYLE, DEFAULT_WEIGHT)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun updateWillNotDraw() {
        val needsCustomDraw =
            previewActive || showAxisGuides || activeBottomLines.isNotEmpty() || activeTopLines.isNotEmpty()
        setWillNotDraw(!needsCustomDraw)
    }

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
            updateWillNotDraw()
            invalidate()
        }
    }

    private fun updateDelegateTranslationX(width: Int) {
        val maxShift = max(dp(80f), width * 0.30f)
        delegate.translationX = (currentOffsetX / 100f) * maxShift
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateDelegateTranslationX(w)
    }

    fun setUserDefaultStyle() {
        applyStylePreset(DEFAULT_STYLE, DEFAULT_WEIGHT)
    }

    @JvmOverloads
    fun applyStylePreset(preset: Int, weight: Int = currentWeight) {
        val idx = Prefs.clampSubtitleStyle(preset)
        val w = Prefs.clampSubtitleWeight(weight)
        currentStylePreset = idx
        currentWeight = w
        cinemaTypeface = KinoSubtitleTypeface.get(context, w)
        delegate.setApplyEmbeddedStyles(false)

        val fg = STYLE_COLORS[idx]
        val bg = if (idx == 3) 0x9E0A0C10.toInt() else Color.TRANSPARENT
        val edgeType =
            if (idx == 4) {
                CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW
            } else {
                CaptionStyleCompat.EDGE_TYPE_OUTLINE
            }
        val edgeColor = 0xE008080C.toInt()

        val style = CaptionStyleCompat(fg, bg, Color.TRANSPARENT, edgeType, edgeColor, cinemaTypeface)
        delegate.setStyle(style)
        invalidate()
    }

    fun setPreviewActive(active: Boolean) {
        previewActive = active
        showAxisGuides = active
        refreshCues()
        updateWillNotDraw()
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
        activeBottomLines.clear()
        activeTopLines.clear()
        hasBitmapCues = false

        if (previewActive) {
            delegate.visibility = View.INVISIBLE
            updateWillNotDraw()
            invalidate()
            return
        }

        val normalized = normalizeCuesForDisplay(currentCues, currentSize / 1000f)
        if (normalized.isEmpty()) {
            delegate.setCues(Collections.emptyList())
            delegate.visibility = View.GONE
            updateWillNotDraw()
            invalidate()
            return
        }

        var bitmapCues: ArrayList<Cue>? = null
        for (cue in normalized) {
            if (cue.bitmap != null) {
                if (bitmapCues == null) bitmapCues = ArrayList(2)
                bitmapCues.add(cue)
                hasBitmapCues = true
                continue
            }
            val raw = cue.text?.toString()?.trim() ?: ""
            if (raw.isEmpty()) continue
            val isTop =
                cue.line != Cue.DIMEN_UNSET &&
                    cue.lineType == Cue.LINE_TYPE_FRACTION &&
                    cue.line <= 0.35f
            val target = if (isTop) activeTopLines else activeBottomLines
            for (part in raw.split('\n')) {
                val t = part.trim()
                if (t.isNotEmpty()) target.add(t)
            }
        }

        if (bitmapCues != null && bitmapCues.isNotEmpty()) {
            delegate.visibility = View.VISIBLE
            delegate.setCues(bitmapCues)
        } else {
            delegate.setCues(Collections.emptyList())
            delegate.visibility = View.GONE
        }
        updateWillNotDraw()
        invalidate()
    }

    private fun containsCjk(s: String): Boolean {
        for (i in s.indices) {
            val c = s[i]
            if ((c in '\u4E00'..'\u9FFF') || (c in '\u3400'..'\u4DBF') || (c in '\u3040'..'\u30FF')) {
                return true
            }
        }
        return false
    }

    /** Returns true when the line is Chinese (contains Han ideographs and no Japanese Kana / Korean Hangul). */
    private fun isChinesePrimaryLine(s: String): Boolean {
        var hasHan = false
        for (i in s.indices) {
            val c = s[i]
            if ((c in '\u3040'..'\u30FF') || (c in '\uAC00'..'\uD7AF')) {
                return false
            }
            if ((c in '\u4E00'..'\u9FFF') || (c in '\u3400'..'\u4DBF')) {
                hasHan = true
            }
        }
        return hasHan
    }

    private fun computeBottomMarginPx(h: Int): Float {
        // Unified formula shared by live playback and preview: 0.02 + bottomDp/650
        // Default bottomDp=36 -> 7.54% of viewport height (ideal for both 16:9 and 2.39:1)
        val frac = 0.02f + (currentBottomDp / 650f)
        return h * frac
    }

    private fun computeBaseTextPx(h: Int): Float {
        // Unified formula shared by live playback and preview: default size=38 -> 3.8% of height
        return max(dp(15f), min(dp(56f), h * (currentSize / 1000f)))
    }

    private fun wrapLinesInto(
        lines: List<String>,
        maxWidth: Float,
        baseTextPx: Float,
        subTextPx: Float
    ): Int {
        wrappedLines.clear()
        var hasChinese = false
        var hasForeign = false
        for (line in lines) {
            if (isChinesePrimaryLine(line)) hasChinese = true else hasForeign = true
        }
        val bilingual = hasChinese && hasForeign

        for (rawLine in lines) {
            val isSecondary = bilingual && !isChinesePrimaryLine(rawLine)
            fillPaint.textSize = if (isSecondary) subTextPx else baseTextPx
            if (fillPaint.measureText(rawLine) <= maxWidth) {
                if (wrappedLines.size < wrappedIsSecondary.size) {
                    wrappedIsSecondary[wrappedLines.size] = isSecondary
                    wrappedLines.add(rawLine)
                }
                continue
            }
            var start = 0
            while (start < rawLine.length && wrappedLines.size < wrappedIsSecondary.size) {
                val count = fillPaint.breakText(rawLine, start, rawLine.length, true, maxWidth, null)
                if (count <= 0) break
                var end = start + count
                if (end < rawLine.length && !containsCjk(rawLine)) {
                    val lastSpace = rawLine.lastIndexOf(' ', end - 1)
                    if (lastSpace > start + count / 2) {
                        end = lastSpace + 1
                    }
                }
                val chunk = rawLine.substring(start, end).trim()
                if (chunk.isNotEmpty()) {
                    wrappedIsSecondary[wrappedLines.size] = isSecondary
                    wrappedLines.add(chunk)
                }
                start = end
            }
        }
        return wrappedLines.size
    }

    private fun drawTextCluster(
        canvas: Canvas,
        lines: List<String>,
        w: Int,
        h: Int,
        subCenterX: Float,
        anchorTop: Boolean,
        bottomMarginPx: Float,
        outBounds: RectF?
    ) {
        if (lines.isEmpty()) return
        val baseTextPx = computeBaseTextPx(h)
        val subTextPx = baseTextPx * 0.56f
        val maxTextW = max(dp(140f), w * 0.86f)

        val fakeBold = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O && currentWeight >= 75
        val hasPillBg = currentStylePreset == 3
        val pureShadow = currentStylePreset == 4
        val useBilingualTint = currentStylePreset == 0 || currentStylePreset == 3 || currentStylePreset == 4
        // Thin optical anti-aliased stroke (default weight=45 -> ~1.18dp) + diffused cinema shadow
        val baseStrokeDp =
            when {
                pureShadow -> 0f
                hasPillBg -> 0.45f + (currentWeight / 100f) * 0.75f
                else -> 0.75f + (currentWeight / 100f) * 1.75f
            }
        val strokeWidthPx = dp(baseStrokeDp)
        val shadowRadius = dp(if (pureShadow) 5.5f else if (hasPillBg) 2.2f else 4.2f)
        val shadowDy = dp(if (pureShadow) 1.8f else 1.2f)
        val shadowColor = if (pureShadow) 0xE6000000.toInt() else 0xD4000000.toInt()

        fillPaint.typeface = cinemaTypeface
        fillPaint.isFakeBoldText = fakeBold
        fillPaint.textAlign = Paint.Align.CENTER
        fillPaint.color = STYLE_COLORS[currentStylePreset]
        fillPaint.letterSpacing = -0.01f
        fillPaint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)

        strokePaint.typeface = cinemaTypeface
        strokePaint.isFakeBoldText = fakeBold
        strokePaint.textAlign = Paint.Align.CENTER
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.letterSpacing = -0.01f
        strokePaint.color = 0xF2040408.toInt()
        strokePaint.clearShadowLayer()

        val count = wrapLinesInto(lines, maxTextW, baseTextPx, subTextPx)
        if (count == 0) return

        val lineGap = max(dp(1.5f), baseTextPx * 0.06f)
        var totalTextH = 0f
        var maxLineW = 0f
        for (i in 0 until count) {
            val isSec = wrappedIsSecondary[i]
            fillPaint.textSize = if (isSec) subTextPx else baseTextPx
            fillPaint.getFontMetrics(lineFm)
            val lh = lineFm.descent - lineFm.ascent
            totalTextH += lh
            if (i > 0) totalTextH += lineGap
            val lw = fillPaint.measureText(wrappedLines[i])
            if (lw > maxLineW) maxLineW = lw
        }

        val padX = if (hasPillBg) dp(14f) else dp(10f)
        val padY = if (hasPillBg) dp(7f) else dp(5f)
        val boxW = min(w - dp(24f), maxLineW + padX * 2f)
        val boxH = totalTextH + padY * 2f

        val boxBottom =
            if (anchorTop) {
                min(h - dp(20f), dp(22f) + boxH)
            } else {
                max(boxH + dp(16f), min(h - dp(8f), h - bottomMarginPx))
            }
        val boxTop = boxBottom - boxH

        tempRect.set(
            subCenterX - boxW / 2f,
            boxTop,
            subCenterX + boxW / 2f,
            boxBottom
        )
        outBounds?.set(tempRect)

        if (hasPillBg) {
            boxPaint.style = Paint.Style.FILL
            boxPaint.color = 0x9E0A0C10.toInt()
            canvas.drawRoundRect(tempRect, dp(10f), dp(10f), boxPaint)
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = max(1f, dp(0.75f))
            boxPaint.color = 0x1FFFFFFF
            canvas.drawRoundRect(tempRect, dp(10f), dp(10f), boxPaint)
        }

        var hasBilingualSecondary = false
        for (i in 0 until count) {
            if (wrappedIsSecondary[i]) {
                hasBilingualSecondary = true
                break
            }
        }
        val presetColor = STYLE_COLORS[currentStylePreset]
        val primaryColor = if (hasBilingualSecondary && useBilingualTint) BILINGUAL_PRIMARY_WHITE else presetColor
        val secondaryColor = if (useBilingualTint) BILINGUAL_FOREIGN_YELLOW else presetColor
        var cursorY = boxTop + padY
        for (i in 0 until count) {
            val text = wrappedLines[i]
            val isSec = wrappedIsSecondary[i]
            val tSize = if (isSec) subTextPx else baseTextPx
            fillPaint.textSize = tSize
            fillPaint.color = if (isSec) secondaryColor else primaryColor
            fillPaint.alpha = if (isSec) (if (useBilingualTint) 248 else 235) else 255
            fillPaint.getFontMetrics(lineFm)
            val baselineY = cursorY - lineFm.ascent

            if (strokeWidthPx > 0.25f) {
                strokePaint.textSize = tSize
                strokePaint.strokeWidth = if (isSec) strokeWidthPx * 1.65f else strokeWidthPx * 2.0f
                canvas.drawText(text, subCenterX, baselineY, strokePaint)
            }
            canvas.drawText(text, subCenterX, baselineY, fillPaint)

            cursorY += (lineFm.descent - lineFm.ascent) + lineGap
        }
        fillPaint.color = STYLE_COLORS[currentStylePreset]
        fillPaint.alpha = 255
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val centerX = w / 2f
        val maxShiftX = max(dp(80f), w * 0.30f)
        val subCenterX = centerX + (currentOffsetX / 100f) * maxShiftX
        val bottomMarginPx = computeBottomMarginPx(h)

        if (!previewActive) {
            if (activeTopLines.isNotEmpty()) {
                drawTextCluster(canvas, activeTopLines, w, h, subCenterX, true, bottomMarginPx, null)
            }
            if (activeBottomLines.isNotEmpty()) {
                drawTextCluster(canvas, activeBottomLines, w, h, subCenterX, false, bottomMarginPx, null)
            }
            if (!showAxisGuides) return
        }

        val alignedX = abs(currentOffsetX) <= 2
        val alignedDefaultY = abs(currentBottomDp - DEFAULT_BOTTOM_DP) <= 2

        // Render live preview using the exact same renderer & math as real playback
        val previewBounds = RectF()
        drawTextCluster(canvas, PREVIEW_LINES, w, h, subCenterX, false, bottomMarginPx, previewBounds)

        // Subtle monochrome Obsidian alignment guides (replaces legacy green pill & cyan lines)
        if (showAxisGuides) {
            axisPaint.strokeWidth = if (alignedX) dp(1.2f) else dp(0.9f)
            axisPaint.color = if (alignedX) 0x66F5F5F7 else 0x28FFFFFF
            canvas.drawLine(centerX, dp(24f), centerX, h - dp(24f), axisPaint)

            val baselineGuideY = h - bottomMarginPx
            axisPaint.strokeWidth = if (alignedDefaultY) dp(1.2f) else dp(0.9f)
            axisPaint.color = if (alignedDefaultY) 0x80F5F5F7.toInt() else 0x38FFFFFF
            canvas.drawLine(dp(48f), baselineGuideY, w - dp(48f), baselineGuideY, axisPaint)

            val pctText = String.format(java.util.Locale.US, "%.1f%%", (bottomMarginPx / h) * 100f)
            val alignText =
                (if (alignedX) "中轴居中" else "水平 ${if (currentOffsetX > 0) "+" else ""}$currentOffsetX") +
                    "  ·  高度 $pctText  ·  字号 $currentSize  ·  字重 ${KinoSubtitleTypeface.weightPercentToAxis(currentWeight)}  ·  思源黑体 VF"
            badgePaint.textSize = dp(11f)
            badgePaint.typeface = cinemaTypeface
            badgePaint.textAlign = Paint.Align.CENTER
            val bw = badgePaint.measureText(alignText) + dp(20f)
            val bh = dp(24f)
            val by = max(dp(14f), previewBounds.top - bh - dp(10f))
            pillRect.set(subCenterX - bw / 2f, by, subCenterX + bw / 2f, by + bh)

            boxPaint.style = Paint.Style.FILL
            boxPaint.color = 0xCC121216.toInt()
            canvas.drawRoundRect(pillRect, dp(12f), dp(12f), boxPaint)
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = max(1f, dp(0.8f))
            boxPaint.color = if (alignedX) 0x55F5F5F7 else 0x2EFFFFFF
            canvas.drawRoundRect(pillRect, dp(12f), dp(12f), boxPaint)
            badgePaint.color = 0xFFF5F5F7.toInt()
            canvas.drawText(alignText, subCenterX, by + bh * 0.68f, badgePaint)
        }
    }

    companion object {
        const val DEFAULT_SIZE: Int = 46
        const val DEFAULT_BOTTOM_DP: Int = 36
        const val DEFAULT_WEIGHT: Int = 80
        const val DEFAULT_STYLE: Int = 0
        private const val BILINGUAL_PRIMARY_WHITE: Int = 0xFFFFFFFF.toInt()
        private const val BILINGUAL_FOREIGN_YELLOW: Int = 0xFFFFD84A.toInt()

        @JvmField
        val STYLE_NAMES: Array<String> =
            arrayOf(
                "双语经典 · 白中黄外",
                "影院纯白 · 细边柔影",
                "原盘暖黄 · 细边柔影",
                "双语黑底 · 强光清晰",
                "极简柔影 · 无边通透"
            )
        @JvmField
        val STYLE_SHORT_NAMES: Array<String> =
            arrayOf("双语经典", "影院纯白", "原盘暖黄", "双语黑底", "极简柔影")
        @JvmField val STYLE_LABELS: Array<String> = STYLE_NAMES
        @JvmField
        val STYLE_COLORS: IntArray =
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFF2F2F5.toInt(),
                0xFFF5DC82.toInt(),
                0xFFF2F2F5.toInt(),
                0xFFF2F2F5.toInt()
            )

        private val PREVIEW_LINES: List<String> =
            listOf(
                "那晚的星光穿过银幕，落在了故事开始的地方。",
                "The starlight crossed the screen and fell where the story began."
            )

        @JvmStatic
        fun bgStyleLabel(preset: Int): String = styleName(preset)

        @JvmStatic
        fun styleName(preset: Int): String = STYLE_NAMES[Prefs.clampSubtitleStyle(preset)]

        @JvmStatic
        fun styleShortName(preset: Int): String = STYLE_SHORT_NAMES[Prefs.clampSubtitleStyle(preset)]

        @JvmStatic
        fun normalizeCuesForDisplay(rawCues: List<Cue>?, fractionalTextSize: Float): List<Cue> {
            return KinoSubtitleCueNormalizer.normalizeCuesForDisplay(rawCues, fractionalTextSize)
        }
    }
}
