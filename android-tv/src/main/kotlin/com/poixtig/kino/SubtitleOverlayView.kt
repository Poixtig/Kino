// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import androidx.media3.common.text.Cue
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import java.util.Collections
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dual-pipeline TV subtitle surface:
 * - Zero-allocation Canvas text renderer using bundled Source Han Sans SC Variable Font for
 *   SRT/ASS/WebVTT cues (with bilingual CJK/foreign hierarchy and identical live/preview geometry).
 * - Media3 [SubtitleView] delegate reserved strictly for bitmap subtitle cues (PGS/VobSub).
 */
class SubtitleOverlayView(context: Context) : FrameLayout(context) {
    @JvmField val delegate: SubtitleView

    private var currentCues: List<Cue> = Collections.emptyList()
    private val bottomLines = ArrayList<String>(4)
    private val topLines = ArrayList<String>(4)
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
    private val previewBounds = RectF()
    private val fontMetrics = Paint.FontMetrics()
    private class ClusterLayoutCache {
        val lines = ArrayList<String>(8)
        val secondary = BooleanArray(16)
        var count: Int = 0
        var totalH: Float = 0f
        var maxW: Float = 0f
        var anySecondary: Boolean = false
        var version: Int = -1
        var width: Int = -1
        var height: Int = -1
        var size: Int = -1
        var weight: Int = -1
        var style: Int = -1
    }

    private val topCache = ClusterLayoutCache()
    private val bottomCache = ClusterLayoutCache()
    private val previewCache = ClusterLayoutCache()
    private var cueVersion: Int = 0
    private var lastShadowRad: Float = Float.NaN
    private var lastShadowDy: Float = Float.NaN
    private var lastShadowCol: Int = 0
    private var cinemaTypeface: Typeface = KinoSubtitleTypeface.get(context, DEFAULT_WEIGHT)

    init {
        setWillNotDraw(true)
        delegate = SubtitleView(context).apply {
            setApplyEmbeddedStyles(false)
            setApplyEmbeddedFontSizes(false)
            visibility = View.GONE
        }
        addView(delegate, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val density = context.resources.displayMetrics.density
        axisPaint.style = Paint.Style.STROKE
        axisPaint.pathEffect = DashPathEffect(floatArrayOf(5f * density, 5f * density), 0f)
        applyStylePreset(DEFAULT_STYLE, DEFAULT_WEIGHT)
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun syncDrawFlag() {
        val active = previewActive || showAxisGuides || bottomLines.isNotEmpty() || topLines.isNotEmpty()
        setWillNotDraw(!active)
    }

    fun setFractionalTextSize(fractionOfHeight: Float) {
        delegate.setApplyEmbeddedFontSizes(false)
        delegate.setFractionalTextSize(fractionOfHeight)
        currentSize = Prefs.clampSubtitleSize((fractionOfHeight * 1000f).roundToInt())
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
        currentBottomDp = Prefs.clampSubtitleBottom(((fractionOfHeight - 0.02f) * 650f).roundToInt())
        invalidate()
    }

    fun setSubtitleBottomDp(bottomDp: Int) {
        currentBottomDp = Prefs.clampSubtitleBottom(bottomDp)
        delegate.setBottomPaddingFraction(0.02f + (currentBottomDp / 650f))
        invalidate()
    }

    fun setHorizontalOffsetPercent(offsetPercent: Int) {
        currentOffsetX = Prefs.clampSubtitleOffsetX(offsetPercent)
        syncDelegateOffsetX(width)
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
            syncDrawFlag()
            invalidate()
        }
    }

    private fun syncDelegateOffsetX(viewWidth: Int) {
        val maxShift = max(dp(80f), viewWidth * 0.30f)
        delegate.translationX = (currentOffsetX / 100f) * maxShift
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        syncDelegateOffsetX(w)
    }

    fun setUserDefaultStyle() {
        applyStylePreset(DEFAULT_STYLE, DEFAULT_WEIGHT)
    }

    @JvmOverloads
    fun applyStylePreset(preset: Int, weight: Int = currentWeight) {
        val styleIdx = Prefs.clampSubtitleStyle(preset)
        val clampedWeight = Prefs.clampSubtitleWeight(weight)
        currentStylePreset = styleIdx
        currentWeight = clampedWeight
        cinemaTypeface = KinoSubtitleTypeface.get(context, clampedWeight)
        delegate.setApplyEmbeddedStyles(false)

        val fg = STYLE_COLORS[styleIdx]
        val bg = if (styleIdx == 3) 0x9E0A0C10.toInt() else Color.TRANSPARENT
        val edge = if (styleIdx == 4) CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW else CaptionStyleCompat.EDGE_TYPE_OUTLINE
        delegate.setStyle(CaptionStyleCompat(fg, bg, Color.TRANSPARENT, edge, 0xE008080C.toInt(), cinemaTypeface))
        invalidate()
    }

    fun setPreviewActive(active: Boolean) {
        previewActive = active
        showAxisGuides = active
        rebuildCueBuckets()
        syncDrawFlag()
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
        rebuildCueBuckets()
    }

    private fun rebuildCueBuckets() {
        cueVersion += 1
        bottomLines.clear()
        topLines.clear()
        hasBitmapCues = false

        if (previewActive) {
            delegate.visibility = View.INVISIBLE
            syncDrawFlag()
            invalidate()
            return
        }

        val normalized = normalizeCuesForDisplay(currentCues, currentSize / 1000f)
        if (normalized.isEmpty()) {
            delegate.setCues(Collections.emptyList())
            delegate.visibility = View.GONE
            syncDrawFlag()
            invalidate()
            return
        }

        var bitmapList: ArrayList<Cue>? = null
        for (cue in normalized) {
            if (cue.bitmap != null) {
                if (bitmapList == null) bitmapList = ArrayList(2)
                bitmapList.add(cue)
                hasBitmapCues = true
                continue
            }
            val raw = cue.text?.toString()?.trim().orEmpty()
            if (raw.isEmpty()) continue
            val isTop = cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION && cue.line <= 0.35f
            val bucket = if (isTop) topLines else bottomLines
            for (part in raw.split('\n')) {
                val trimmed = part.trim()
                if (trimmed.isNotEmpty()) bucket.add(trimmed)
            }
        }

        if (!bitmapList.isNullOrEmpty()) {
            delegate.visibility = View.VISIBLE
            delegate.setCues(bitmapList)
        } else {
            delegate.setCues(Collections.emptyList())
            delegate.visibility = View.GONE
        }
        syncDrawFlag()
        invalidate()
    }

    private fun hasCjk(text: String): Boolean {
        for (ch in text) {
            if (ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' || ch in '\u3040'..'\u30FF') return true
        }
        return false
    }

    private fun isChineseLine(text: String): Boolean {
        var foundHan = false
        for (ch in text) {
            if (ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF') return false
            if (ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF') foundHan = true
        }
        return foundHan
    }

    private fun bottomMarginPx(viewHeight: Int): Float = viewHeight * (0.02f + (currentBottomDp / 650f))

    private fun baseTextPx(viewHeight: Int): Float =
        max(dp(15f), min(dp(56f), viewHeight * (currentSize / 1000f)))

    private fun wrapIntoCache(
        cache: ClusterLayoutCache,
        lines: List<String>,
        maxWidth: Float,
        primaryPx: Float,
        secondaryPx: Float,
    ): Int {
        cache.lines.clear()
        var hasZh = false
        var hasOther = false
        for (line in lines) {
            if (isChineseLine(line)) hasZh = true else hasOther = true
        }
        val bilingual = hasZh && hasOther

        for (raw in lines) {
            val isSec = bilingual && !isChineseLine(raw)
            fillPaint.textSize = if (isSec) secondaryPx else primaryPx
            if (fillPaint.measureText(raw) <= maxWidth) {
                if (cache.lines.size < cache.secondary.size) {
                    cache.secondary[cache.lines.size] = isSec
                    cache.lines.add(raw)
                }
                continue
            }
            var start = 0
            val cjk = hasCjk(raw)
            while (start < raw.length && cache.lines.size < cache.secondary.size) {
                val count = fillPaint.breakText(raw, start, raw.length, true, maxWidth, null)
                if (count <= 0) break
                var end = start + count
                if (end < raw.length && !cjk) {
                    val space = raw.lastIndexOf(' ', end - 1)
                    if (space > start + count / 2) end = space + 1
                }
                val slice = raw.substring(start, end).trim()
                if (slice.isNotEmpty()) {
                    cache.secondary[cache.lines.size] = isSec
                    cache.lines.add(slice)
                }
                start = end
            }
        }
        return cache.lines.size
    }

    private fun renderCluster(
        canvas: Canvas,
        lines: List<String>,
        cache: ClusterLayoutCache,
        version: Int,
        w: Int,
        h: Int,
        centerX: Float,
        anchorTop: Boolean,
        bottomMargin: Float,
        outBounds: RectF?,
    ) {
        if (lines.isEmpty()) return
        val primaryPx = baseTextPx(h)
        val secondaryPx = primaryPx * 0.56f
        val maxWidth = max(dp(140f), w * 0.86f)

        val fakeBold = Build.VERSION.SDK_INT < Build.VERSION_CODES.O && currentWeight >= 75
        val pillBg = currentStylePreset == 3
        val shadowOnly = currentStylePreset == 4
        val bilingualTint = currentStylePreset == 0 || pillBg || shadowOnly
        val strokeDp = when {
            shadowOnly -> 0f
            pillBg -> 0.45f + (currentWeight / 100f) * 0.75f
            else -> 0.75f + (currentWeight / 100f) * 1.75f
        }
        val strokePx = dp(strokeDp)
        val shadowRad = dp(if (shadowOnly) 5.5f else if (pillBg) 2.2f else 4.2f)
        val shadowDy = dp(if (shadowOnly) 1.8f else 1.2f)
        val shadowCol = if (shadowOnly) 0xE6000000.toInt() else 0xD4000000.toInt()

        fillPaint.apply {
            typeface = cinemaTypeface
            isFakeBoldText = fakeBold
            textAlign = Paint.Align.CENTER
            color = STYLE_COLORS[currentStylePreset]
            letterSpacing = -0.01f
            if (lastShadowRad != shadowRad || lastShadowDy != shadowDy || lastShadowCol != shadowCol) {
                setShadowLayer(shadowRad, 0f, shadowDy, shadowCol)
                lastShadowRad = shadowRad
                lastShadowDy = shadowDy
                lastShadowCol = shadowCol
            }
        }
        strokePaint.apply {
            typeface = cinemaTypeface
            isFakeBoldText = fakeBold
            textAlign = Paint.Align.CENTER
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            letterSpacing = -0.01f
            color = 0xF2040408.toInt()
            clearShadowLayer()
        }

        val gap = max(dp(1.5f), primaryPx * 0.06f)
        if (cache.version != version ||
            cache.width != w ||
            cache.height != h ||
            cache.size != currentSize ||
            cache.weight != currentWeight ||
            cache.style != currentStylePreset
        ) {
            val wrappedCount = wrapIntoCache(cache, lines, maxWidth, primaryPx, secondaryPx)
            var totalH = 0f
            var maxW = 0f
            var anySecondary = false
            for (i in 0 until wrappedCount) {
                val sec = cache.secondary[i]
                if (sec) anySecondary = true
                fillPaint.textSize = if (sec) secondaryPx else primaryPx
                fillPaint.getFontMetrics(fontMetrics)
                totalH += (fontMetrics.descent - fontMetrics.ascent) + if (i > 0) gap else 0f
                val lw = fillPaint.measureText(cache.lines[i])
                if (lw > maxW) maxW = lw
            }
            cache.count = wrappedCount
            cache.totalH = totalH
            cache.maxW = maxW
            cache.anySecondary = anySecondary
            cache.version = version
            cache.width = w
            cache.height = h
            cache.size = currentSize
            cache.weight = currentWeight
            cache.style = currentStylePreset
        }

        val count = cache.count
        if (count == 0) return

        val padX = if (pillBg) dp(14f) else dp(10f)
        val padY = if (pillBg) dp(7f) else dp(5f)
        val boxW = min(w - dp(24f), cache.maxW + padX * 2f)
        val boxH = cache.totalH + padY * 2f
        val boxBottom = if (anchorTop) {
            min(h - dp(20f), dp(22f) + boxH)
        } else {
            max(boxH + dp(16f), min(h - dp(8f), h - bottomMargin))
        }
        val boxTop = boxBottom - boxH

        tempRect.set(centerX - boxW / 2f, boxTop, centerX + boxW / 2f, boxBottom)
        outBounds?.set(tempRect)

        if (pillBg) {
            boxPaint.style = Paint.Style.FILL
            boxPaint.color = 0x9E0A0C10.toInt()
            canvas.drawRoundRect(tempRect, dp(10f), dp(10f), boxPaint)
            boxPaint.style = Paint.Style.STROKE
            boxPaint.strokeWidth = max(1f, dp(0.75f))
            boxPaint.color = 0x1FFFFFFF
            canvas.drawRoundRect(tempRect, dp(10f), dp(10f), boxPaint)
        }

        val presetColor = STYLE_COLORS[currentStylePreset]
        val primaryCol = if (cache.anySecondary && bilingualTint) BILINGUAL_PRIMARY_WHITE else presetColor
        val secondaryCol = if (bilingualTint) BILINGUAL_FOREIGN_YELLOW else presetColor
        var cursorY = boxTop + padY
        for (i in 0 until count) {
            val line = cache.lines[i]
            val sec = cache.secondary[i]
            val sz = if (sec) secondaryPx else primaryPx
            fillPaint.textSize = sz
            fillPaint.color = if (sec) secondaryCol else primaryCol
            fillPaint.alpha = if (sec) (if (bilingualTint) 248 else 235) else 255
            fillPaint.getFontMetrics(fontMetrics)
            val baseline = cursorY - fontMetrics.ascent
            if (strokePx > 0.25f) {
                strokePaint.textSize = sz
                strokePaint.strokeWidth = if (sec) strokePx * 1.65f else strokePx * 2.0f
                canvas.drawText(line, centerX, baseline, strokePaint)
            }
            canvas.drawText(line, centerX, baseline, fillPaint)
            cursorY += (fontMetrics.descent - fontMetrics.ascent) + gap
        }
        fillPaint.color = presetColor
        fillPaint.alpha = 255
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val midX = w / 2f
        val maxShift = max(dp(80f), w * 0.30f)
        val subX = midX + (currentOffsetX / 100f) * maxShift
        val bottomMargin = bottomMarginPx(h)

        if (!previewActive) {
            if (topLines.isNotEmpty()) renderCluster(canvas, topLines, topCache, cueVersion, w, h, subX, true, bottomMargin, null)
            if (bottomLines.isNotEmpty()) renderCluster(canvas, bottomLines, bottomCache, cueVersion, w, h, subX, false, bottomMargin, null)
            if (!showAxisGuides) return
        }

        renderCluster(canvas, PREVIEW_LINES, previewCache, 0, w, h, subX, false, bottomMargin, previewBounds)
        if (!showAxisGuides) return

        val alignedX = abs(currentOffsetX) <= 2
        val alignedY = abs(currentBottomDp - DEFAULT_BOTTOM_DP) <= 2

        axisPaint.strokeWidth = if (alignedX) dp(1.2f) else dp(0.9f)
        axisPaint.color = if (alignedX) 0x66F5F5F7 else 0x28FFFFFF
        canvas.drawLine(midX, dp(24f), midX, h - dp(24f), axisPaint)

        val guideY = h - bottomMargin
        axisPaint.strokeWidth = if (alignedY) dp(1.2f) else dp(0.9f)
        axisPaint.color = if (alignedY) 0x80F5F5F7.toInt() else 0x38FFFFFF
        canvas.drawLine(dp(48f), guideY, w - dp(48f), guideY, axisPaint)

        val pct = String.format(Locale.US, "%.1f%%", (bottomMargin / h) * 100f)
        val xText = if (alignedX) "中轴居中" else "水平 ${if (currentOffsetX > 0) "+" else ""}$currentOffsetX"
        val status = "$xText  ·  高度 $pct  ·  字号 $currentSize  ·  字重 ${KinoSubtitleTypeface.weightPercentToAxis(currentWeight)}  ·  思源黑体 VF"
        badgePaint.textSize = dp(11f)
        badgePaint.typeface = cinemaTypeface
        badgePaint.textAlign = Paint.Align.CENTER
        val bw = badgePaint.measureText(status) + dp(20f)
        val bh = dp(24f)
        val by = max(dp(14f), previewBounds.top - bh - dp(10f))
        pillRect.set(subX - bw / 2f, by, subX + bw / 2f, by + bh)

        boxPaint.style = Paint.Style.FILL
        boxPaint.color = 0xCC121216.toInt()
        canvas.drawRoundRect(pillRect, dp(12f), dp(12f), boxPaint)
        boxPaint.style = Paint.Style.STROKE
        boxPaint.strokeWidth = max(1f, dp(0.8f))
        boxPaint.color = if (alignedX) 0x55F5F5F7 else 0x2EFFFFFF
        canvas.drawRoundRect(pillRect, dp(12f), dp(12f), boxPaint)
        badgePaint.color = 0xFFF5F5F7.toInt()
        canvas.drawText(status, subX, by + bh * 0.68f, badgePaint)
    }

    companion object {
        const val DEFAULT_SIZE: Int = 46
        const val DEFAULT_BOTTOM_DP: Int = 36
        const val DEFAULT_WEIGHT: Int = 80
        const val DEFAULT_STYLE: Int = 0
        // Soft cinema white to prevent dark-scene halo/blooming on high-contrast 4K HDR TVs.
        private const val BILINGUAL_PRIMARY_WHITE: Int = 0xFFF2F2F5.toInt()
        private const val BILINGUAL_FOREIGN_YELLOW: Int = 0xFFFFD84A.toInt()

        @JvmField
        val STYLE_NAMES: Array<String> = arrayOf(
            "双语经典 · 白中黄外",
            "影院纯白 · 细边柔影",
            "原盘暖黄 · 细边柔影",
            "双语黑底 · 强光清晰",
            "极简柔影 · 无边通透",
        )
        @JvmField
        val STYLE_SHORT_NAMES: Array<String> = arrayOf("双语经典", "影院纯白", "原盘暖黄", "双语黑底", "极简柔影")
        @JvmField val STYLE_LABELS: Array<String> = STYLE_NAMES
        @JvmField
        val STYLE_COLORS: IntArray = intArrayOf(
            0xFFF2F2F5.toInt(),
            0xFFF2F2F5.toInt(),
            0xFFF5DC82.toInt(),
            0xFFF2F2F5.toInt(),
            0xFFF2F2F5.toInt(),
        )

        private val PREVIEW_LINES: List<String> = listOf(
            "那晚的星光穿过银幕，落在了故事开始的地方。",
            "The starlight crossed the screen and fell where the story began.",
        )

        @JvmStatic fun bgStyleLabel(preset: Int): String = styleName(preset)
        @JvmStatic fun styleName(preset: Int): String = STYLE_NAMES[Prefs.clampSubtitleStyle(preset)]
        @JvmStatic fun styleShortName(preset: Int): String = STYLE_SHORT_NAMES[Prefs.clampSubtitleStyle(preset)]

        @JvmStatic
        fun normalizeCuesForDisplay(rawCues: List<Cue>?, fractionalTextSize: Float): List<Cue> =
            KinoSubtitleCueNormalizer.normalizeCuesForDisplay(rawCues, fractionalTextSize)
    }
}
