// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/**
 * Hero & Detail artistic title view displaying transparent PNG ClearLogos or calligraphy typography.
 */
internal class TvArtisticTitleView private constructor(
    private val host: KinoAppHost?,
    ctx: Context,
) : FrameLayout(ctx) {

    private val calligraphyView: CalligraphyTitleView
    private val logoView: ClearLogoView

    private var title: String = ""
    private var subtitle: String = ""
    private var year: String = ""
    private var logoUrl: String = ""
    private var scopeToken: Int = 0
    private var bindSeq: Int = 0
    private var maxLogoWidthPx: Int
    private var maxLogoHeightPx: Int
    private var maxTextWidthPx: Int
    private var maxTextHeightPx: Int = 0
    private var explicitMaxLogoHeightPx: Int = 0
    private var explicitMaxTextHeightPx: Int = 0
    private var baseTextSizeSp: Float = 31f
    private var styleVariant: Int = STYLE_GILDED
    private var compactMode: Boolean = false
    private var explicitMaxLogoHeight: Boolean = false
    private var explicitMaxTextHeight: Boolean = false
    private var showingClearLogo: Boolean = false
    private var logoOnly: Boolean = false
    private var logoOnlyVisible: Boolean = false
    private var logoMirror: TvArtisticTitleView? = null
    private var animateLogoArrival: Boolean = true
    private var logoLoading: Boolean = false
    private var logoGeneration: Int = 0

    constructor(context: Context) : this(context as? KinoAppHost, context)

    constructor(a: KinoAppHost) : this(a, a.asActivity())

    init {
        clipChildren = false
        clipToPadding = false
        isFocusable = false
        isClickable = false

        val density = max(1f, ctx.resources.displayMetrics.density)
        maxLogoWidthPx = (480f * density).roundToInt()
        maxLogoHeightPx = (96f * density).roundToInt()
        maxTextWidthPx = (580f * density).roundToInt()

        calligraphyView = CalligraphyTitleView(ctx)
        addView(calligraphyView, LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))

        logoView = ClearLogoView(ctx)
        logoView.visibility = GONE
        addView(logoView, LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
    }

    fun setBaseTextSizeSp(sp: Float) {
        baseTextSizeSp = max(18f, min(48f, sp))
        calligraphyView.requestLayout()
        calligraphyView.invalidate()
    }

    fun setMaxTextWidthPx(px: Int) {
        if (px > 0) {
            maxTextWidthPx = px
            calligraphyView.requestLayout()
            calligraphyView.invalidate()
        }
    }

    fun setMaxLogoBoundsDp(maxWidthDp: Int, maxHeightDp: Int) {
        val density = max(1f, resources.displayMetrics.density)
        if (maxWidthDp > 0) maxLogoWidthPx = (maxWidthDp * density).roundToInt()
        if (maxHeightDp > 0) {
            explicitMaxLogoHeightPx = (maxHeightDp * density).roundToInt()
            explicitMaxLogoHeight = true
            maxLogoHeightPx =
                resolveLogoHeightCapPx(explicitMaxLogoHeightPx, true, compactMode, density)
        }
        logoView.requestLayout()
        logoView.invalidate()
    }

    fun setMaxTextHeightDp(maxHeightDp: Int) {
        val density = max(1f, resources.displayMetrics.density)
        explicitMaxTextHeightPx = if (maxHeightDp > 0) (maxHeightDp * density).roundToInt() else 0
        explicitMaxTextHeight = maxHeightDp > 0
        maxTextHeightPx =
            resolveTextHeightCapPx(
                explicitMaxTextHeightPx,
                explicitMaxTextHeight,
                compactMode,
                density,
            )
        calligraphyView.requestLayout()
        calligraphyView.invalidate()
    }

    fun setMaxLogoBoundsPx(maxWidthPx: Int, maxHeightPx: Int) {
        val density = max(1f, resources.displayMetrics.density)
        if (maxWidthPx > 0) maxLogoWidthPx = maxWidthPx
        if (maxHeightPx > 0) {
            explicitMaxLogoHeightPx = maxHeightPx
            explicitMaxLogoHeight = true
            maxLogoHeightPx =
                resolveLogoHeightCapPx(explicitMaxLogoHeightPx, true, compactMode, density)
        }
        logoView.requestLayout()
        logoView.invalidate()
    }

    fun setMaxTextHeightPx(maxHeightPx: Int) {
        val density = max(1f, resources.displayMetrics.density)
        explicitMaxTextHeightPx = max(0, maxHeightPx)
        explicitMaxTextHeight = maxHeightPx > 0
        maxTextHeightPx =
            resolveTextHeightCapPx(
                explicitMaxTextHeightPx,
                explicitMaxTextHeight,
                compactMode,
                density,
            )
        calligraphyView.requestLayout()
        calligraphyView.invalidate()
    }

    fun setCompactMode(compact: Boolean) {
        compactMode = compact
        val density = max(1f, resources.displayMetrics.density)
        maxLogoHeightPx =
            resolveLogoHeightCapPx(explicitMaxLogoHeightPx, explicitMaxLogoHeight, compact, density)
        maxTextHeightPx =
            resolveTextHeightCapPx(explicitMaxTextHeightPx, explicitMaxTextHeight, compact, density)
        logoView.requestLayout()
        calligraphyView.requestLayout()
        invalidate()
    }

    fun getMaxLogoHeightPx(): Int = maxLogoHeightPx

    fun getMaxTextHeightPx(): Int = maxTextHeightPx

    fun setStyleVariant(variant: Int) {
        styleVariant = if (variant == STYLE_WARM_JADE) STYLE_WARM_JADE else STYLE_GILDED
        calligraphyView.invalidate()
    }

    fun getTitleText(): String = title

    fun isShowingClearLogo(): Boolean = showingClearLogo

    fun setLogoOnlyVisible(visible: Boolean) {
        if (logoOnly && logoOnlyVisible == visible) return
        logoOnly = true
        logoOnlyVisible = visible
        calligraphyView.visibility = GONE
        visibility = if (visible && showingClearLogo) VISIBLE else GONE
    }

    fun setLogoMirror(mirror: TvArtisticTitleView?) {
        if (logoMirror === mirror) return
        logoMirror = mirror
        if (mirror != null) {
            val bmp = logoView.logoBitmap
            if (showingClearLogo && bmp != null) mirror.applyClearLogoBitmap(bmp, false)
            else mirror.showFallbackCalligraphy()
        }
    }

    fun setAnimateLogoArrival(animate: Boolean) {
        animateLogoArrival = animate
    }

    fun clearLogo() {
        updateLogoUrl("")
    }

    fun setTitleContent(
        title: String?,
        subtitle: String?,
        year: String?,
        logoUrl: String?,
    ) {
        setTitleContent(title, subtitle, year, logoUrl, 0)
    }

    fun setTitleContent(
        rawTitle: String?,
        rawSubtitle: String?,
        rawYear: String?,
        rawLogoUrl: String?,
        scope: Int,
    ) {
        val nextTitle = rawTitle?.trim() ?: ""
        val nextSub = rawSubtitle?.trim() ?: ""
        val nextYear = extractFourDigitYear(rawYear)
        val nextLogo = rawLogoUrl?.trim() ?: ""
        if (scopeToken != scope) logoLoading = false
        scopeToken = scope

        val textChanged = nextTitle != title || nextSub != subtitle || nextYear != year
        title = nextTitle
        subtitle = nextSub
        year = nextYear
        contentDescription = nextTitle

        if (textChanged) {
            calligraphyView.requestLayout()
            calligraphyView.invalidate()
        }
        updateLogoUrl(nextLogo)
    }

    fun updateLogoUrl(rawLogoUrl: String?) {
        val nextLogo = rawLogoUrl?.trim() ?: ""
        if (nextLogo == logoUrl &&
            ((nextLogo.isEmpty() && !showingClearLogo) ||
                (nextLogo.isNotEmpty() && showingClearLogo) ||
                (logoLoading && host != null && logoGeneration == host.hostGeneration))
        ) {
            return
        }
        logoUrl = nextLogo
        val seq = ++bindSeq
        logoLoading = false
        val activity = host
        if (nextLogo.isEmpty() || activity == null) {
            if (activity != null) ImageLoader.unbindBitmapTarget(activity, this)
            showFallbackCalligraphy()
            return
        }
        val instantBmp = TvClearLogoResolver.peekCachedLogoBitmap(nextLogo)
        if (instantBmp != null && !instantBmp.isRecycled && instantBmp.width > 0 && instantBmp.height > 0) {
            ImageLoader.unbindBitmapTarget(activity, this)
            applyClearLogoBitmap(instantBmp, false)
            return
        }
        showFallbackCalligraphy()
        val expectedTicket = activity.hostGeneration
        logoGeneration = expectedTicket
        logoLoading = true
        ImageLoader.loadTransparentArtworkBitmap(
            activity,
            nextLogo,
            maxLogoWidthPx,
            maxLogoHeightPx,
            expectedTicket,
            scopeToken,
            this,
            object : ImageLoader.BitmapFallbackCallback {
                override fun onUnavailable() {
                    if (seq == bindSeq) logoLoading = false
                }

                override fun onBitmap(bitmap: Bitmap?) {
                    if (seq != bindSeq || !activity.isHostAlive() || activity.hostGeneration != expectedTicket) {
                        return
                    }
                    logoLoading = false
                    if (bitmap == null || bitmap.isRecycled) return
                    TvClearLogoResolver.rememberCachedLogoBitmap(nextLogo, bitmap)
                    applyClearLogoBitmap(bitmap, true)
                }
            },
        )
    }

    private fun showFallbackCalligraphy() {
        if (!showingClearLogo) return
        showingClearLogo = false
        logoView.animate().cancel()
        logoView.setBitmap(null)
        logoView.visibility = GONE
        calligraphyView.animate().cancel()
        calligraphyView.alpha = 1f
        calligraphyView.visibility = if (logoOnly) GONE else VISIBLE
        if (logoOnly) visibility = GONE
        logoMirror?.showFallbackCalligraphy()
        requestLayout()
    }

    private fun applyClearLogoBitmap(bmp: Bitmap, animate: Boolean) {
        showingClearLogo = true
        logoView.setBitmap(bmp)
        if (logoOnly) visibility = if (logoOnlyVisible) VISIBLE else GONE
        logoMirror?.applyClearLogoBitmap(bmp, false)
        logoView.visibility = VISIBLE
        val reduce = host != null && host.isReducedMotion
        if (animate && animateLogoArrival && !reduce && isAttachedToWindow) {
            logoView.animate().cancel()
            logoView.alpha = 0f
            logoView.animate().alpha(1f).setDuration(200L).start()
            calligraphyView.animate().cancel()
            calligraphyView.visibility = GONE
        } else {
            logoView.animate().cancel()
            logoView.alpha = 1f
            calligraphyView.visibility = GONE
        }
        requestLayout()
    }

    override fun onDetachedFromWindow() {
        val activity = host
        if (activity != null) {
            ++bindSeq
            logoLoading = false
            ImageLoader.unbindBitmapTarget(activity, this)
        }
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (logoUrl.isNotEmpty() && !showingClearLogo) updateLogoUrl(logoUrl)
    }

    private inner class ClearLogoView(context: Context) : View(context) {
        private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val glowWarmPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val glowWhitePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dstRect = RectF()
        private val shadowRect = RectF()
        private val glowRect = RectF()
        var logoBitmap: Bitmap? = null
            private set
        private var darkInk: Boolean = false

        init {
            shadowPaint.colorFilter = PorterDuffColorFilter(0x88000000.toInt(), PorterDuff.Mode.SRC_IN)
            glowWarmPaint.colorFilter = PorterDuffColorFilter(0x52fff4d8, PorterDuff.Mode.SRC_IN)
            glowWhitePaint.colorFilter = PorterDuffColorFilter(0x34ffffff, PorterDuff.Mode.SRC_IN)
        }

        fun setBitmap(bmp: Bitmap?) {
            if (logoBitmap === bmp) return
            logoBitmap = bmp
            darkInk = TvClearLogoResolver.isDarkInkBitmap(bmp)
            requestLayout()
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val bmp = logoBitmap
            if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) {
                setMeasuredDimension(0, 0)
                return
            }
            var availW =
                if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    maxLogoWidthPx
                } else {
                    min(maxLogoWidthPx, MeasureSpec.getSize(widthMeasureSpec))
                }
            var availH =
                if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    maxLogoHeightPx
                } else {
                    min(maxLogoHeightPx, MeasureSpec.getSize(heightMeasureSpec))
                }
            if (availW <= 0) availW = maxLogoWidthPx
            if (availH <= 0) availH = maxLogoHeightPx
            val scale = min(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
            val w = max(1, (bmp.width * scale).roundToInt())
            val h = max(1, (bmp.height * scale).roundToInt())
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            val bmp = logoBitmap
            if (bmp == null || bmp.isRecycled) return
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val density = resources.displayMetrics.density
            val padShadow = (if (darkInk) 4.5f else 3f) * density
            val drawW = max(1f, w - padShadow)
            val drawH = max(1f, h - padShadow)
            val scale = min(drawW / bmp.width, drawH / bmp.height)
            val bw = bmp.width * scale
            val bh = bmp.height * scale
            val dx = if (darkInk) 2.2f * density else 0f
            val dy = (drawH - bh) * 0.5f + (if (darkInk) 2.2f * density else 0f)
            if (darkInk) {
                val outer = 2.2f * density
                for (dir in WARM_GLOW_DIRS) {
                    val ox = dir[0] * outer
                    val oy = dir[1] * outer
                    glowRect.set(dx + ox, dy + oy, dx + ox + bw, dy + oy + bh)
                    canvas.drawBitmap(bmp, null, glowRect, glowWarmPaint)
                }
                val inner = 1.15f * density
                for (dir in WHITE_GLOW_DIRS) {
                    val ox = dir[0] * inner
                    val oy = dir[1] * inner
                    glowRect.set(dx + ox, dy + oy, dx + ox + bw, dy + oy + bh)
                    canvas.drawBitmap(bmp, null, glowRect, glowWhitePaint)
                }
            } else {
                shadowRect.set(
                    1.5f * density,
                    dy + 2.5f * density,
                    1.5f * density + bw,
                    dy + 2.5f * density + bh,
                )
                canvas.drawBitmap(bmp, null, shadowRect, shadowPaint)
            }
            dstRect.set(dx, dy, dx + bw, dy + bh)
            canvas.drawBitmap(bmp, null, dstRect, drawPaint)
        }
    }

    private inner class CalligraphyTitleView(context: Context) : View(context) {
        private val fillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val shadowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val sealTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val textBounds = Rect()
        private val fillFm = Paint.FontMetrics()

        private var cachedLines: Array<String> = emptyArray()
        private var cachedSeal: String = ""
        private var cachedTextSizePx: Float = 0f
        private var cachedLineHeight: Float = 0f
        private var cachedSealOnNewLine: Boolean = false
        private var cachedShaderH: Int = -1
        private var cachedVariant: Int = -1

        init {
            val serif = resolveArtisticTypeface()
            fillPaint.typeface = serif
            fillPaint.isFakeBoldText = true
            fillPaint.letterSpacing = 0.02f
            strokePaint.typeface = serif
            strokePaint.isFakeBoldText = true
            strokePaint.letterSpacing = 0.02f
            strokePaint.style = Paint.Style.STROKE
            strokePaint.strokeJoin = Paint.Join.ROUND
            strokePaint.color = 0x44080b12
            shadowPaint.typeface = serif
            shadowPaint.isFakeBoldText = true
            shadowPaint.letterSpacing = 0.02f
            shadowPaint.color = 0xa6000000.toInt()

            sealTextPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            sealTextPaint.letterSpacing = 0.02f
        }

        private fun spToPx(sp: Float): Float =
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

        private fun buildSealText(): String =
            when {
                year.isNotEmpty() && subtitle.isNotEmpty() -> "$year · ${subtitle.uppercase(Locale.ROOT)}"
                year.isNotEmpty() -> year
                subtitle.isNotEmpty() -> subtitle.uppercase(Locale.ROOT)
                else -> ""
            }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val density = max(1f, resources.displayMetrics.density)
            var availW =
                if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    maxTextWidthPx
                } else {
                    min(maxTextWidthPx, MeasureSpec.getSize(widthMeasureSpec))
                }
            if (availW <= 0) availW = maxTextWidthPx
            val padX = 4f * density
            val usableW = max(80f, availW - padX * 2f)

            if (title.isEmpty()) {
                cachedLines = emptyArray()
                cachedSeal = ""
                var emptyH = spToPx(baseTextSizeSp).roundToInt()
                if (maxTextHeightPx > 0) emptyH = min(maxTextHeightPx, emptyH)
                setMeasuredDimension(1, max(1, emptyH))
                return
            }

            cachedSeal = buildSealText()
            var chosenSp = baseTextSizeSp
            val minSp = if (maxTextHeightPx > 0) 15f else max(18f, baseTextSizeSp * 0.68f)
            var lines: Array<String>
            var sealH: Float
            var sealGap: Float
            var padY: Float
            var sealW = 0f
            var maxLineW: Float
            var lastLineW: Float
            var totalH: Float
            var sealNewLine: Boolean

            while (true) {
                fillPaint.textSize = spToPx(chosenSp)
                lines = wrapCalligraphyLines(title, fillPaint, usableW, 2)
                fillPaint.getFontMetrics(fillFm)
                cachedLineHeight = (fillFm.descent - fillFm.ascent) * 1.08f
                val tight = compactMode || chosenSp <= 20f || maxTextHeightPx > 0
                sealTextPaint.textSize = spToPx(if (tight) 10f else 11f)
                sealH = (if (tight) 17f else 20f) * density
                sealGap = (if (tight) 4f else 6f) * density
                padY = (if (tight) 4f else 6f) * density

                maxLineW = 0f
                for (l in lines) {
                    maxLineW = max(maxLineW, fillPaint.measureText(l))
                }
                lastLineW = if (lines.isNotEmpty()) fillPaint.measureText(lines[lines.size - 1]) else 0f
                sealNewLine = false
                if (cachedSeal.isNotEmpty()) {
                    sealTextPaint.getTextBounds(cachedSeal, 0, cachedSeal.length, textBounds)
                    sealW = sealTextPaint.measureText(cachedSeal) + 14f * density
                    if (lastLineW + 10f * density + sealW > usableW) {
                        sealNewLine = true
                    }
                }
                totalH =
                    cachedLineHeight * lines.size + (if (sealNewLine) sealH + sealGap else 0f) + padY
                val fitsLines = lines.size <= 1
                val fitsHeight = maxTextHeightPx <= 0 || totalH <= maxTextHeightPx
                if ((fitsLines && fitsHeight) || chosenSp <= minSp + 0.5f) {
                    break
                }
                chosenSp = max(minSp, chosenSp - 2.0f)
            }

            if (maxTextHeightPx > 0 && totalH > maxTextHeightPx && lines.size > 1) {
                lines = wrapCalligraphyLines(title, fillPaint, usableW, 1)
                maxLineW = if (lines.isNotEmpty()) fillPaint.measureText(lines[0]) else 0f
                lastLineW = maxLineW
                sealNewLine = cachedSeal.isNotEmpty() && (lastLineW + 10f * density + sealW > usableW)
                totalH =
                    cachedLineHeight * lines.size + (if (sealNewLine) sealH + sealGap else 0f) + padY
                while (totalH > maxTextHeightPx && chosenSp > 13.5f) {
                    chosenSp = max(13.5f, chosenSp - 1.5f)
                    fillPaint.textSize = spToPx(chosenSp)
                    lines = wrapCalligraphyLines(title, fillPaint, usableW, 1)
                    fillPaint.getFontMetrics(fillFm)
                    cachedLineHeight = (fillFm.descent - fillFm.ascent) * 1.08f
                    maxLineW = if (lines.isNotEmpty()) fillPaint.measureText(lines[0]) else 0f
                    lastLineW = maxLineW
                    sealNewLine = cachedSeal.isNotEmpty() && (lastLineW + 10f * density + sealW > usableW)
                    totalH =
                        cachedLineHeight * lines.size + (if (sealNewLine) sealH + sealGap else 0f) + padY
                }
            }

            cachedLines = lines
            cachedTextSizePx = spToPx(chosenSp)
            cachedSealOnNewLine = sealNewLine
            fillPaint.textSize = cachedTextSizePx
            strokePaint.textSize = cachedTextSizePx
            strokePaint.strokeWidth = max(1.0f, 1.25f * density)
            shadowPaint.textSize = cachedTextSizePx

            var totalW = maxLineW
            if (cachedSeal.isNotEmpty()) {
                totalW =
                    if (cachedSealOnNewLine) {
                        max(maxLineW, sealW)
                    } else {
                        max(maxLineW, lastLineW + 10f * density + sealW)
                    }
            }

            val measuredW = min(availW, max(1, (totalW + padX * 2f).roundToInt()))
            var measuredH = max(1, totalH.roundToInt())
            if (maxTextHeightPx > 0) {
                measuredH = min(maxTextHeightPx, measuredH)
            }
            setMeasuredDimension(measuredW, measuredH)
        }

        override fun onDraw(canvas: Canvas) {
            if (cachedLines.isEmpty()) return
            val density = max(1f, resources.displayMetrics.density)
            val h = max(1, height)
            if (cachedShaderH != h || cachedVariant != styleVariant) {
                cachedShaderH = h
                cachedVariant = styleVariant
                val colors = intArrayOf(0xffffffff.toInt(), 0xfff4f7fb.toInt(), 0xffe3e9f2.toInt())
                fillPaint.shader =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        h.toFloat(),
                        colors,
                        floatArrayOf(0f, 0.58f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }

            fillPaint.getFontMetrics(fillFm)
            val padX = 2f * density
            val baseline = -fillFm.ascent + 1.5f * density

            for (i in cachedLines.indices) {
                val line = cachedLines[i]
                val y = baseline + i * cachedLineHeight
                canvas.drawText(line, padX + 1.5f * density, y + 2.8f * density, shadowPaint)
                canvas.drawText(line, padX, y, strokePaint)
                canvas.drawText(line, padX, y, fillPaint)
            }
        }
    }

    companion object {
        const val STYLE_GILDED: Int = 0
        const val STYLE_WARM_JADE: Int = 1

        private val WARM_GLOW_DIRS =
            arrayOf(
                floatArrayOf(-1f, 0f),
                floatArrayOf(1f, 0f),
                floatArrayOf(0f, -1f),
                floatArrayOf(0f, 1f),
                floatArrayOf(-0.72f, -0.72f),
                floatArrayOf(0.72f, -0.72f),
                floatArrayOf(-0.72f, 0.72f),
                floatArrayOf(0.72f, 0.72f),
            )
        private val WHITE_GLOW_DIRS =
            arrayOf(
                floatArrayOf(-1f, 0f),
                floatArrayOf(1f, 0f),
                floatArrayOf(0f, -1f),
                floatArrayOf(0f, 1f),
            )

        @Volatile private var cachedArtisticTypeface: Typeface? = null
        @Volatile private var artisticTypefaceResolved: Boolean = false

        @JvmStatic
        fun resolveLogoHeightCapPx(
            explicitPx: Int,
            explicitCap: Boolean,
            compact: Boolean,
            density: Float,
        ): Int = KinoArtisticTitleLayoutSupport.resolveLogoHeightCapPx(explicitPx, explicitCap, compact, density)

        @JvmStatic
        fun resolveTextHeightCapPx(
            explicitPx: Int,
            explicitCap: Boolean,
            compact: Boolean,
            density: Float,
        ): Int = KinoArtisticTitleLayoutSupport.resolveTextHeightCapPx(explicitPx, explicitCap, compact, density)

        @JvmStatic
        fun estimateMaxTitleHeightDp(
            maxLogoHeightDp: Int,
            maxTextHeightDp: Int,
            compactMode: Boolean,
        ): Int = KinoArtisticTitleLayoutSupport.estimateMaxTitleHeightDp(maxLogoHeightDp, maxTextHeightDp, compactMode)

        @JvmStatic
        fun extractEnglishSubtitle(item: Cms.Video?): String =
            KinoArtisticTitleLayoutSupport.extractEnglishSubtitle(item)

        @JvmStatic
        fun extractFourDigitYear(raw: String?): String =
            KinoArtisticTitleLayoutSupport.extractFourDigitYear(raw)

        @JvmStatic
        fun wrapCalligraphyLines(
            text: String?,
            paint: TextPaint,
            maxWidthPx: Float,
            maxLines: Int,
        ): Array<String> =
            KinoArtisticTitleLayoutSupport.wrapCalligraphyLines(text, paint, maxWidthPx, maxLines)

        @JvmStatic
        fun resolveArtisticTypeface(): Typeface {
            if (artisticTypefaceResolved) {
                cachedArtisticTypeface?.let { return it }
            }
            var chosen: Typeface? = null
            val cjkDisplayPaths =
                arrayOf(
                    "/system/fonts/MiSans-Heavy.ttf",
                    "/system/fonts/MiSans-Bold.ttf",
                    "/system/fonts/MILanPro_Bold.ttf",
                    "/system/fonts/MILanPro_SemiBold.ttf",
                    "/system/fonts/MILanTingBold.ttf",
                    "/system/fonts/NotoSansCJK-Black.ttc",
                    "/system/fonts/NotoSansCJK-Bold.ttc",
                    "/system/fonts/SourceHanSansCN-Bold.otf",
                    "/system/fonts/NotoSansSC-Bold.otf",
                )
            for (path in cjkDisplayPaths) {
                try {
                    val f = File(path)
                    if (f.isFile && f.canRead() && f.length() > 32_768L) {
                        val tf = Typeface.createFromFile(f)
                        if (tf != null) {
                            chosen = tf
                            break
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            if (chosen == null) {
                try {
                    chosen = Typeface.create("sans-serif-black", Typeface.BOLD)
                } catch (_: Throwable) {
                }
            }
            val result = chosen ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            cachedArtisticTypeface = result
            artisticTypefaceResolved = true
            return result
        }
    }
}
