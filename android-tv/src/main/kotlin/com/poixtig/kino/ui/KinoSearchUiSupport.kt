package com.poixtig.kino.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.View
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modular Kotlin TV search layout metrics and poster art theme extracted from GlobalSearchScreen.java.
 */
class KinoTvLeftKeyboardMetrics(
    @JvmField val outerHPadDp: Int,
    @JvmField val contentWidthDp: Float,
    @JvmField val leftWidthDp: Int,
    @JvmField val splitGapDp: Int,
    @JvmField val leftPadHDp: Int,
    @JvmField val leftPadVDp: Int,
    @JvmField val inputRowHDp: Int,
    @JvmField val inputGapDp: Int,
    @JvmField val suggestSlotHDp: Int,
    @JvmField val reservedInnerGapDp: Int,
    @JvmField val pinyinSlotHDp: Int,
    @JvmField val reservedZoneGapDp: Int,
    @JvmField val kbdModeRowHDp: Int,
    @JvmField val kbdModeGapDp: Int,
    @JvmField val keyRows: Int,
    @JvmField val keyHeightDp: Int,
    @JvmField val keyMarginHDp: Int,
    @JvmField val keyMarginVDp: Int,
    @JvmField val cmdTopGapDp: Int,
    @JvmField val cmdBtnHDp: Int,
    @JvmField val cmdGapHDp: Int,
) {
    @JvmField
    val reservedSuggestZoneHDp: Int = suggestSlotHDp + reservedInnerGapDp + pinyinSlotHDp

    fun keyboardTopOffsetDp(): Int {
        return leftPadVDp + inputRowHDp + inputGapDp + reservedSuggestZoneHDp + reservedZoneGapDp
    }

    fun totalHeightDp(): Int {
        return keyboardTopOffsetDp() +
            kbdModeRowHDp +
            kbdModeGapDp +
            keyRows * (keyHeightDp + keyMarginVDp * 2) +
            cmdTopGapDp +
            cmdBtnHDp +
            leftPadVDp
    }
}

class KinoTvSearchArtTheme(
    artWidth: Int,
    artHeight: Int,
    density: Float,
    scaledDensity: Float,
    bgPageColor: Int,
) {
    @JvmField val artW: Int = max(1, artWidth)
    @JvmField val artH: Int = max(1, artHeight)
    @JvmField val cornerSizePx: Int
    @JvmField val strokePx: Float
    @JvmField val cornerSrcTl = Rect()
    @JvmField val cornerSrcTr = Rect()
    @JvmField val cornerSrcBl = Rect()
    @JvmField val cornerSrcBr = Rect()
    @JvmField val placeholderPaint = Paint()
    @JvmField val idleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val focusRimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val badgeBgPaint = Paint()
    @JvmField val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val badgePadH: Float
    @JvmField val badgePadV: Float
    @JvmField val badgeMargin: Float
    @JvmField val badgeBoxH: Float
    @JvmField val badgeBaseline: Float
    @JvmField val artCornerRadiusPx: Float
    @JvmField val normalCornerAtlas: Bitmap

    init {
        val safeDensity = max(0.5f, density)
        val dp10 = (10f * safeDensity).roundToInt()
        val radius = max(4, min(dp10, min(artW, artH) / 3))
        cornerSizePx = radius
        artCornerRadiusPx = radius.toFloat()
        strokePx = max(2f, 1.9f * safeDensity)

        cornerSrcTl.set(0, 0, radius, radius)
        cornerSrcTr.set(radius, 0, radius * 2, radius)
        cornerSrcBl.set(0, radius, radius, radius * 2)
        cornerSrcBr.set(radius, radius, radius * 2, radius * 2)

        placeholderPaint.style = Paint.Style.FILL
        placeholderPaint.color = 0xff252c35.toInt()

        idleRimPaint.style = Paint.Style.STROKE
        idleRimPaint.strokeWidth = max(1f, 0.8f * safeDensity)
        idleRimPaint.color = 0x1cffffff

        focusRimPaint.style = Paint.Style.STROKE
        focusRimPaint.strokeWidth = strokePx
        focusRimPaint.color = 0xfff5f5f7.toInt()

        badgeBgPaint.style = Paint.Style.FILL
        badgeBgPaint.color = 0xd010141c.toInt()

        badgeTextPaint.color = 0xfffbbf24.toInt()
        badgeTextPaint.typeface = Typeface.DEFAULT_BOLD
        badgeTextPaint.textSize = 10.5f * scaledDensity
        val fm = badgeTextPaint.fontMetrics
        badgePadH = 6f * safeDensity
        badgePadV = 2.5f * safeDensity
        badgeMargin = 6f * safeDensity
        badgeBaseline = -fm.ascent
        badgeBoxH = (fm.descent - fm.ascent) + badgePadV * 2f

        normalCornerAtlas = buildCornerAtlas(radius, bgPageColor)
    }

    private fun buildCornerAtlas(r: Int, bgPageColor: Int): Bitmap {
        val full = r * 2
        val bmp = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgPageColor)
        val clearPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            }
        c.drawRoundRect(RectF(0f, 0f, full.toFloat(), full.toFloat()), r.toFloat(), r.toFloat(), clearPaint)
        return bmp
    }
}


/**
 * Custom rounded-corner TV search poster view with zero-clip corner atlas, badge overlay, and
 * smooth focus rim animation, extracted from GlobalSearchScreen.java (Phase H2).
 */
class KinoTvSearchPosterArtView(
    context: Context,
    theme: KinoTvSearchArtTheme,
) : View(context) {

    @JvmField var t: KinoTvSearchArtTheme = theme
    private val posterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val dstTl = RectF()
    private val dstTr = RectF()
    private val dstBl = RectF()
    private val dstBr = RectF()
    private val rimRect = RectF()
    private val badgeRect = RectF()
    private var posterBitmap: Bitmap? = null
    private var hasSrcRect: Boolean = false
    private var focusProgress: Float = 0f
    private var badgeText: String = ""

    init {
        if (Build.VERSION.SDK_INT >= 21) {
            outlineProvider = null
        }
        applyThemeBounds(theme)
    }

    private fun applyThemeBounds(theme: KinoTvSearchArtTheme) {
        this.t = theme
        dstRect.set(0f, 0f, t.artW.toFloat(), t.artH.toFloat())
        val hs = t.strokePx * 0.5f
        rimRect.set(hs, hs, t.artW - hs, t.artH - hs)
        val cs = t.cornerSizePx.toFloat()
        dstTl.set(0f, 0f, cs, cs)
        dstTr.set(t.artW - cs, 0f, t.artW.toFloat(), cs)
        dstBl.set(0f, t.artH - cs, cs, t.artH.toFloat())
        dstBr.set(t.artW - cs, t.artH - cs, t.artW.toFloat(), t.artH.toFloat())
        if (badgeText.isNotEmpty()) {
            val tw = t.badgeTextPaint.measureText(badgeText)
            val bw = tw + t.badgePadH * 2f
            badgeRect.set(
                t.artW - t.badgeMargin - bw,
                t.badgeMargin,
                t.artW - t.badgeMargin,
                t.badgeMargin + t.badgeBoxH,
            )
        }
        val bmp = posterBitmap
        if (bmp != null && !bmp.isRecycled) {
            recomputeSrcRect(bmp)
        }
    }

    fun updateTheme(theme: KinoTvSearchArtTheme?) {
        if (theme == null || theme === this.t) return
        applyThemeBounds(theme)
        requestLayout()
        invalidate()
    }

    private fun recomputeSrcRect(bmp: Bitmap) {
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) {
            hasSrcRect = false
            return
        }
        val targetRatio = t.artW.toFloat() / max(1, t.artH).toFloat()
        val bmpRatio = bw.toFloat() / bh.toFloat()
        if (bmpRatio > targetRatio) {
            val cropW = max(1, min(bw, (bh * targetRatio).roundToInt()))
            val left = (bw - cropW) / 2
            srcRect.set(left, 0, left + cropW, bh)
        } else {
            val cropH = max(1, min(bh, (bw / max(0.01f, targetRatio)).roundToInt()))
            val top = (bh - cropH) / 2
            srcRect.set(0, top, bw, top + cropH)
        }
        hasSrcRect = true
    }

    fun clearPoster() {
        posterBitmap = null
        hasSrcRect = false
        badgeText = ""
        focusProgress = 0f
    }

    fun setBadgeText(text: String?) {
        val next = text ?: ""
        if (next == badgeText) return
        badgeText = next
        if (badgeText.isNotEmpty()) {
            val tw = t.badgeTextPaint.measureText(badgeText)
            val bw = tw + t.badgePadH * 2f
            badgeRect.set(
                t.artW - t.badgeMargin - bw,
                t.badgeMargin,
                t.artW - t.badgeMargin,
                t.badgeMargin + t.badgeBoxH,
            )
        }
        invalidate()
    }

    fun setFocusProgress(p: Float) {
        val clamped = max(0f, min(1f, p))
        if (abs(clamped - this.focusProgress) < 0.002f) return
        this.focusProgress = clamped
        invalidate()
    }

    fun setArtFocused(focused: Boolean) {
        setFocusProgress(if (focused) 1f else 0f)
    }

    fun setPosterBitmap(bmp: Bitmap?) {
        if (this.posterBitmap === bmp) return
        if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) {
            this.posterBitmap = null
            this.hasSrcRect = false
            invalidate()
            return
        }
        this.posterBitmap = bmp
        recomputeSrcRect(bmp)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(t.artW, t.artH)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = posterBitmap
        if (bmp != null && !bmp.isRecycled && hasSrcRect) {
            canvas.drawBitmap(bmp, srcRect, dstRect, posterPaint)
        } else {
            canvas.drawRect(dstRect, t.placeholderPaint)
        }
        if (badgeText.isNotEmpty()) {
            canvas.drawRect(badgeRect, t.badgeBgPaint)
            canvas.drawText(
                badgeText,
                badgeRect.left + t.badgePadH,
                badgeRect.top + t.badgePadV + t.badgeBaseline,
                t.badgeTextPaint,
            )
        }
        val corners = t.normalCornerAtlas
        if (!corners.isRecycled) {
            canvas.drawBitmap(corners, t.cornerSrcTl, dstTl, null)
            canvas.drawBitmap(corners, t.cornerSrcTr, dstTr, null)
            canvas.drawBitmap(corners, t.cornerSrcBl, dstBl, null)
            canvas.drawBitmap(corners, t.cornerSrcBr, dstBr, null)
        }
        val rimRadius = max(1f, t.artCornerRadiusPx - t.strokePx * 0.5f)
        if (focusProgress < 0.995f) {
            t.idleRimPaint.alpha = (0x1c * (1f - focusProgress * 0.7f)).roundToInt()
            canvas.drawRoundRect(rimRect, rimRadius, rimRadius, t.idleRimPaint)
        }
        if (focusProgress > 0.005f) {
            t.focusRimPaint.alpha = (246f * focusProgress).roundToInt()
            canvas.drawRoundRect(rimRect, rimRadius, rimRadius, t.focusRimPaint)
        }
    }
}

fun interface KinoColorProvider {
    fun getColor(): Int
}

class KinoTvSearchGlyphView(
    context: Context,
    private val colorProvider: KinoColorProvider,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val s = min(w, h) * 0.62f
        val cx = w * 0.48f
        val cy = h * 0.45f
        val r = s * 0.36f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1.8f, s * 0.12f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = colorProvider.getColor()
        canvas.drawCircle(cx, cy, r, paint)
        val d = r * 0.72f
        canvas.drawLine(cx + d, cy + d, cx + r * 1.42f, cy + r * 1.42f, paint)
    }
}

class KinoTvQrGlyphView(
    context: Context,
    private val colorProvider: KinoColorProvider,
) : View(context) {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val tint = colorProvider.getColor()
        val s = min(w, h) * 0.56f
        val ox = (w - s) * 0.5f
        val oy = (h - s) * 0.5f
        val unit = s / 7f
        val sw = max(1.5f, unit * 0.62f)
        val cr = unit * 0.35f

        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = sw
        strokePaint.color = tint
        fillPaint.style = Paint.Style.FILL
        fillPaint.color = tint

        drawFinder(canvas, ox, oy, unit * 3f, cr)
        drawFinder(canvas, ox + unit * 4f, oy, unit * 3f, cr)
        drawFinder(canvas, ox, oy + unit * 4f, unit * 3f, cr)

        drawDot(canvas, ox + unit * 4.0f, oy + unit * 4.0f, unit * 1.1f)
        drawDot(canvas, ox + unit * 5.9f, oy + unit * 4.0f, unit * 1.1f)
        drawDot(canvas, ox + unit * 4.95f, oy + unit * 4.95f, unit * 1.1f)
        drawDot(canvas, ox + unit * 4.0f, oy + unit * 5.9f, unit * 1.1f)
        drawDot(canvas, ox + unit * 5.9f, oy + unit * 5.9f, unit * 1.1f)
    }

    private fun drawFinder(canvas: Canvas, x: Float, y: Float, size: Float, radius: Float) {
        val inset = strokePaint.strokeWidth * 0.5f
        box.set(x + inset, y + inset, x + size - inset, y + size - inset)
        canvas.drawRoundRect(box, radius, radius, strokePaint)
        val pip = size * 0.34f
        val px = x + (size - pip) * 0.5f
        val py = y + (size - pip) * 0.5f
        box.set(px, py, px + pip, py + pip)
        canvas.drawRoundRect(box, radius * 0.5f, radius * 0.5f, fillPaint)
    }

    private fun drawDot(canvas: Canvas, x: Float, y: Float, size: Float) {
        box.set(x, y, x + size, y + size)
        canvas.drawRoundRect(box, size * 0.25f, size * 0.25f, fillPaint)
    }
}
