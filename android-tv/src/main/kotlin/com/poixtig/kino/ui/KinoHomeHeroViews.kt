// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modular Kotlin Hero stage views and drawables extracted from HomeScreen.java.
 * Preserves pixel-exact bottom feather mask, crossfade composition, radial ambient glow,
 * readability scrim, and source selector chevron for Android TV.
 */
class KinoHeroBackdropStageView(
    context: Context,
    private val enableBottomFeatherMask: Boolean,
) : FrameLayout(context) {

    private val featherMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val layerBounds = RectF()
    private var cachedMaskH = -1
    private var featherMaskShader: LinearGradient? = null

    init {
        background = null
        clipChildren = true
        clipToPadding = true
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        featherMaskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        if (enableBottomFeatherMask) {
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (enableBottomFeatherMask) {
            val targetLayer =
                if (isHardwareAccelerated) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
            if (layerType != targetLayer) {
                setLayerType(targetLayer, null)
            }
        }
    }

    private fun ensureFeatherShader(h: Int) {
        if (featherMaskShader != null && cachedMaskH == h) return
        cachedMaskH = h
        val maskColors =
            IntArray(BOTTOM_FEATHER_ALPHAS.size) { i ->
                val alpha = max(0, min(255, (BOTTOM_FEATHER_ALPHAS[i] * 255f).roundToInt()))
                Color.argb(alpha, 255, 255, 255)
            }
        featherMaskShader =
            LinearGradient(
                0f,
                0f,
                0f,
                h.toFloat(),
                maskColors,
                BOTTOM_FEATHER_POSITIONS,
                Shader.TileMode.CLAMP,
            )
        featherMaskPaint.shader = featherMaskShader
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!enableBottomFeatherMask) {
            super.dispatchDraw(canvas)
            return
        }
        val w = width
        val h = height
        if (w <= 0 || h <= 0) {
            super.dispatchDraw(canvas)
            return
        }
        ensureFeatherShader(h)
        val needLayer = layerType == View.LAYER_TYPE_NONE
        val save =
            if (needLayer) {
                layerBounds.set(0f, 0f, w.toFloat(), h.toFloat())
                @Suppress("DEPRECATION")
                canvas.saveLayer(layerBounds, null, Canvas.ALL_SAVE_FLAG)
            } else {
                -1
            }
        super.dispatchDraw(canvas)
        val fadeStartY = max(0f, floor((h * BOTTOM_FEATHER_POSITIONS[1]).toDouble()).toFloat() - 1f)
        canvas.drawRect(0f, fadeStartY, w.toFloat(), h.toFloat(), featherMaskPaint)
        if (save >= 0) {
            canvas.restoreToCount(save)
        }
    }

    companion object {
        @JvmField
        val BOTTOM_FEATHER_POSITIONS =
            floatArrayOf(0f, 0.58f, 0.66f, 0.74f, 0.82f, 0.90f, 0.98f, 1f)

        @JvmField
        val BOTTOM_FEATHER_ALPHAS =
            floatArrayOf(1.00f, 1.00f, 0.90f, 0.68f, 0.38f, 0.12f, 0.00f, 0.00f)

        @JvmStatic
        fun computeBottomFeatherAlpha(yNorm: Float): Float {
            if (yNorm.isNaN() || yNorm <= BOTTOM_FEATHER_POSITIONS[0]) {
                return BOTTOM_FEATHER_ALPHAS[0]
            }
            val last = BOTTOM_FEATHER_POSITIONS.size - 1
            if (yNorm >= BOTTOM_FEATHER_POSITIONS[last]) {
                return BOTTOM_FEATHER_ALPHAS[last]
            }
            for (i in 0 until last) {
                val p0 = BOTTOM_FEATHER_POSITIONS[i]
                val p1 = BOTTOM_FEATHER_POSITIONS[i + 1]
                if (yNorm <= p1) {
                    val span = p1 - p0
                    val t = if (span <= 0f) 0f else (yNorm - p0) / span
                    return BOTTOM_FEATHER_ALPHAS[i] +
                        (BOTTOM_FEATHER_ALPHAS[i + 1] - BOTTOM_FEATHER_ALPHAS[i]) * t
                }
            }
            return BOTTOM_FEATHER_ALPHAS[last]
        }
    }
}

class KinoHeroCrossfadeDrawable : Drawable() {
    private val steadyPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val prevPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val currPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRectF = RectF()
    var prevBmp: Bitmap? = null
    var currBmp: Bitmap? = null
    var progress: Float = 1f
        private set
    private var drawableAlpha = 255

    init {
        prevPaint.xfermode = null
        currPaint.xfermode = null
    }

    fun snap(next: Bitmap?) {
        prevBmp = null
        currBmp = next
        progress = 1f
        invalidateSelf()
    }

    fun transitionTo(next: Bitmap?) {
        val current = currBmp
        prevBmp = if (current != null && !current.isRecycled) current else null
        currBmp = next
        progress = if (prevBmp == null) 1f else 0f
        invalidateSelf()
    }

    fun finishTransition() {
        if (prevBmp != null || progress < 1f) {
            prevBmp = null
            progress = 1f
            invalidateSelf()
        }
    }

    fun updateProgress(p: Float) {
        progress = max(0f, min(1f, p))
        if (progress >= 0.999f) {
            progress = 1f
            prevBmp = null
        }
        invalidateSelf()
    }

    private fun drawCenterCropped(canvas: Canvas, bmp: Bitmap, bounds: Rect, paint: Paint) {
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) return
        val scale = max(bounds.width() / bw.toFloat(), bounds.height() / bh.toFloat())
        val dw = bw * scale
        val dh = bh * scale
        val dx = bounds.left + (bounds.width() - dw) * 0.36f
        val dy = bounds.top + (bounds.height() - dh) * 0.16f
        dstRectF.set(dx, dy, dx + dw, dy + dh)
        canvas.save()
        canvas.clipRect(bounds)
        canvas.drawBitmap(bmp, null, dstRectF, paint)
        canvas.restore()
    }

    override fun draw(canvas: Canvas) {
        val cur = currBmp?.takeIf { !it.isRecycled } ?: return
        val b = bounds
        if (b.isEmpty) return
        val prev = prevBmp?.takeIf { !it.isRecycled }
        if (prev == null || progress >= 0.999f) {
            steadyPaint.alpha = drawableAlpha
            drawCenterCropped(canvas, cur, b, steadyPaint)
            return
        }
        prevPaint.alpha = drawableAlpha
        val currAlpha = max(0, min(drawableAlpha, (drawableAlpha * progress).roundToInt()))
        currPaint.alpha = currAlpha
        drawCenterCropped(canvas, prev, b, prevPaint)
        drawCenterCropped(canvas, cur, b, currPaint)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = max(0, min(255, alpha))
        steadyPaint.alpha = drawableAlpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        steadyPaint.colorFilter = colorFilter
        prevPaint.colorFilter = colorFilter
        currPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class KinoHeroCoverImageView @JvmOverloads constructor(
    context: Context,
    private val reduceMotion: Boolean,
    private val crossfadeDurationMs: Long = 360L,
    private val crossfadeInterpolator: TimeInterpolator = DecelerateInterpolator(),
) : ImageView(context) {

    fun interface BitmapListener {
        fun onBitmapApplied(bitmap: Bitmap)
    }

    private val crossfade = KinoHeroCrossfadeDrawable()
    private var animator: ValueAnimator? = null
    private var bitmapListener: BitmapListener? = null

    init {
        scaleType = ScaleType.CENTER_CROP
        background = null
        setImageDrawable(crossfade)
    }

    fun setBitmapListener(listener: BitmapListener?) {
        bitmapListener = listener
    }

    fun currentBitmap(): Bitmap? {
        return crossfade.currBmp?.takeIf { !it.isRecycled }
    }

    override fun setImageBitmap(bm: Bitmap?) {
        if (bm == null || bm.isRecycled) return
        if (bm === crossfade.currBmp && crossfade.progress >= 0.999f) {
            if (alpha < 1f) alpha = 1f
            bitmapListener?.onBitmapApplied(bm)
            return
        }
        animator?.cancel()
        animator = null
        val canAnimate = !reduceMotion && isShown && isAttachedToWindow && !com.pilipala.marcomovie.FocusMotion.isRapidKeyRepeatActive()
        if (crossfade.currBmp == null || !canAnimate) {
            crossfade.snap(bm)
            if (canAnimate) {
                animate().cancel()
                alpha = 0f
                animate().alpha(1f).setDuration(240L).start()
            } else {
                alpha = 1f
            }
            bitmapListener?.onBitmapApplied(bm)
            return
        }
        alpha = 1f
        crossfade.transitionTo(bm)
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = crossfadeDurationMs
        anim.interpolator = crossfadeInterpolator
        anim.addUpdateListener { a -> crossfade.updateProgress(a.animatedValue as Float) }
        animator = anim
        anim.start()
        bitmapListener?.onBitmapApplied(bm)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        crossfade.finishTransition()
        super.onDetachedFromWindow()
    }
}

class KinoHeroAmbientPlaceholderView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var c0 = 0xff1e1e22.toInt()
    private var c1 = 0xff1e1e22.toInt()
    private var cachedW = -1
    private var cachedH = -1
    private var cachedC0 = 0
    private var cachedC1 = 0
    private var glowShader: Shader? = null

    init {
        background = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setColors(primary: Int, secondary: Int) {
        if (primary == c0 && secondary == c1) return
        c0 = primary
        c1 = secondary
        glowShader = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (glowShader == null || cachedW != w || cachedH != h || cachedC0 != c0 || cachedC1 != c1) {
            cachedW = w
            cachedH = h
            cachedC0 = c0
            cachedC1 = c1
            val core =
                Color.argb(
                    132,
                    min(255, Color.red(c0) + 28),
                    min(255, Color.green(c0) + 34),
                    min(255, Color.blue(c0) + 46),
                )
            val mid =
                Color.argb(
                    68,
                    min(255, Color.red(c1) + 14),
                    min(255, Color.green(c1) + 18),
                    min(255, Color.blue(c1) + 26),
                )
            val edge = Color.argb(0, Color.red(c1), Color.green(c1), Color.blue(c1))
            glowShader =
                RadialGradient(
                    w * 0.70f,
                    h * 0.34f,
                    max(w, h) * 0.68f,
                    intArrayOf(core, mid, edge),
                    floatArrayOf(0f, 0.48f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }
        paint.shader = glowShader
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
    }
}

class KinoHeroFeatherScrimView(context: Context) : View(context) {
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedW = -1
    private var cachedH = -1
    private var cachedLeftW = 0f
    private var cachedTopH = 0f
    private var leftScrim: LinearGradient? = null
    private var topScrim: LinearGradient? = null

    init {
        background = null
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (w != cachedW || h != cachedH || leftScrim == null) {
            cachedW = w
            cachedH = h
            cachedLeftW = w * LEFT_SCRIM_WIDTH_RATIO
            val density = resources?.displayMetrics?.density ?: 2f
            val topScrimPx = TOP_SCRIM_MAX_DP * max(0.5f, density)
            cachedTopH = min(topScrimPx, h * 0.18f)
            leftScrim =
                LinearGradient(
                    0f,
                    0f,
                    cachedLeftW,
                    0f,
                    intArrayOf(
                        LEFT_SCRIM_MAX_COLOR,
                        0x990e0e11.toInt(),
                        0x5c0e0e11,
                        0x240e0e11,
                        0x000e0e11,
                    ),
                    floatArrayOf(0f, 0.28f, 0.56f, 0.80f, 1f),
                    Shader.TileMode.CLAMP,
                )
            topScrim =
                LinearGradient(
                    0f,
                    0f,
                    0f,
                    max(1f, cachedTopH),
                    intArrayOf(0x5c0e0e11, 0x240e0e11, 0x000e0e11),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }
        scrimPaint.shader = leftScrim
        canvas.drawRect(0f, 0f, cachedLeftW, h.toFloat(), scrimPaint)
        scrimPaint.shader = topScrim
        canvas.drawRect(0f, 0f, w.toFloat(), cachedTopH, scrimPaint)
        scrimPaint.shader = null
    }

    companion object {
        const val LEFT_SCRIM_WIDTH_RATIO = 0.48f
        const val LEFT_SCRIM_MAX_COLOR = 0xbe0e0e11.toInt()
        const val TOP_SCRIM_MAX_DP = 64
    }
}

class KinoSourceChevronDrawable(strokeWidthPx: Float, sizePx: Int) : Drawable() {
    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = 0xffe2e2e5.toInt()
            style = Paint.Style.STROKE
            strokeWidth = strokeWidthPx
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
    private val path = Path()

    init {
        setBounds(0, 0, sizePx, sizePx)
    }

    override fun onBoundsChange(b: Rect) {
        path.rewind()
        path.moveTo(b.left + b.width() * 0.15f, b.top + b.height() * 0.35f)
        path.lineTo(b.exactCenterX(), b.top + b.height() * 0.65f)
        path.lineTo(b.left + b.width() * 0.85f, b.top + b.height() * 0.35f)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(value: Int) {
        paint.alpha = value
    }

    override fun setColorFilter(value: ColorFilter?) {
        paint.colorFilter = value
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
