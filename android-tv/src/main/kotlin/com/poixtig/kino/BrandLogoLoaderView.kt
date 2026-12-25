// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native 60fps B · A · A monochrome liquid glass loader:
 * - [Style.WIDESCREEN_FILAMENTS]: Scheme B — 4dp rounded translucent track with smooth pure-white
 *   horizontal luminous beam sweep (zero allocations in onDraw).
 * - [Style.OPTICAL_RING]: Scheme A — Apple TV+ crisp single-arc rotating optical ring.
 */
class BrandLogoLoaderView(context: Context) : View(context) {
    enum class Style {
        WIDESCREEN_FILAMENTS,
        OPTICAL_RING,
    }

    private var style: Style = Style.WIDESCREEN_FILAMENTS
    private val host: com.poixtig.kino.core.KinoAppHost? = context as? com.poixtig.kino.core.KinoAppHost
    private var reducedMotionOverride: Boolean? = null
    private var active: Boolean = true
    private var loopRunning: Boolean = false
    private var phase: Float = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x26FFFFFF
    }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x28FFFFFF
    }
    private val ringArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xFFF5F5F7.toInt()
    }

    private val trackRect = RectF()
    private val beamRect = RectF()
    private val ringRect = RectF()
    private val beamMatrix = Matrix()
    private var beamGradient: LinearGradient? = null
    private var beamWidthPx: Float = 0f
    private var barRadiusPx: Float = 2f

    private val frameStep = MotionLoop.Step { dt -> advanceFrame(dt) }

    init {
        tag = "brand-logo-loader"
        isFocusable = false
        contentDescription = "正在加载"
    }

    fun setStyle(style: Style) {
        if (this.style == style) return
        this.style = style
        phase = 0f
        rebuildGeometry(width, height)
        requestLayout()
        invalidate()
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        syncLoop()
    }

    private fun isReducedMotionEffective(): Boolean =
        resolveEffectiveReducedMotion(reducedMotionOverride, host != null && host.isReducedMotion)

    fun setReducedMotion(reduced: Boolean) {
        if (reduced == reducedMotionOverride) return
        reducedMotionOverride = reduced
        invalidate()
    }

    fun isLoopRunning(): Boolean = loopRunning

    private fun canAnimate(): Boolean =
        shouldRunLoop(
            UiCompat.isAttached(this),
            visibility == VISIBLE && isShown,
            windowVisibility == VISIBLE,
            active,
        )

    private fun syncLoop() {
        if (canAnimate()) {
            if (!loopRunning) {
                loopRunning = true
                MotionLoop.add(frameStep)
            }
        } else if (loopRunning) {
            loopRunning = false
            MotionLoop.remove(frameStep)
        }
    }

    private fun cycleSeconds(): Float =
        if (style == Style.OPTICAL_RING) CYCLE_OPTICAL_SECONDS else CYCLE_BEAM_SECONDS

    private fun advanceFrame(dtSeconds: Float): Boolean {
        if (!canAnimate()) {
            loopRunning = false
            return false
        }
        phase = (phase + min(dtSeconds, 0.05f) / cycleSeconds()) % 1f
        invalidate()
        return true
    }

    private fun rebuildGeometry(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val density = resources?.displayMetrics?.density ?: 1f

        // Scheme B: 4dp horizontal rounded track + pure-white sweeping beam
        val barH = max(3f, 4f * density)
        val cy = h * 0.5f
        trackRect.set(0f, cy - barH * 0.5f, w.toFloat(), cy + barH * 0.5f)
        barRadiusPx = barH * 0.5f
        beamWidthPx = max(44f * density, w * 0.36f)
        beamGradient = LinearGradient(
            0f,
            0f,
            beamWidthPx,
            0f,
            intArrayOf(0x00F5F5F7, 0xCCF5F5F7.toInt(), 0xFFFFFFFF.toInt(), 0xCCF5F5F7.toInt(), 0x00FFFFFF),
            floatArrayOf(0f, 0.30f, 0.55f, 0.78f, 1f),
            Shader.TileMode.CLAMP,
        )
        beamPaint.shader = beamGradient

        // Scheme A: crisp single-arc rotating optical ring
        val stroke = max(2f, 2.2f * density)
        ringTrackPaint.strokeWidth = stroke
        ringArcPaint.strokeWidth = stroke
        val diameter = min(w.toFloat(), h.toFloat()) - stroke * 1.4f
        val half = max(2f, diameter * 0.5f)
        val cx = w * 0.5f
        ringRect.set(cx - half, cy - half, cx + half, cy + half)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources?.displayMetrics?.density ?: 1f
        val defaultW =
            if (style == Style.OPTICAL_RING) {
                max(1, (20f * density).roundToInt())
            } else {
                max(1, (240f * density).roundToInt())
            }
        val defaultH =
            if (style == Style.OPTICAL_RING) {
                max(1, (20f * density).roundToInt())
            } else {
                max(1, (10f * density).roundToInt())
            }
        setMeasuredDimension(
            resolveSize(defaultW, widthMeasureSpec),
            resolveSize(defaultH, heightMeasureSpec),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (beamGradient == null) rebuildGeometry(w, h)
        val reducedNow = isReducedMotionEffective()
        val alphaFactor = computeRibbonAlpha(phase, reducedNow)

        if (style == Style.OPTICAL_RING) {
            ringTrackPaint.alpha = (0x28 * alphaFactor).roundToInt().coerceIn(0, 255)
            ringArcPaint.alpha = (0xFF * alphaFactor).roundToInt().coerceIn(0, 255)
            canvas.drawOval(ringRect, ringTrackPaint)
            val startAngle = if (reducedNow) -90f else (phase * 360f - 90f)
            canvas.drawArc(ringRect, startAngle, 96f, false, ringArcPaint)
        } else {
            trackPaint.alpha = (0x26 * alphaFactor).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(trackRect, barRadiusPx, barRadiusPx, trackPaint)
            val grad = beamGradient ?: return
            val eased = if (reducedNow) 0.5f else easeInOutCubic(phase)
            val left = -beamWidthPx * 0.65f + (trackRect.width() + beamWidthPx * 1.3f) * eased
            val cl = max(trackRect.left, left)
            val cr = min(trackRect.right, left + beamWidthPx)
            if (cr > cl) {
                beamMatrix.setTranslate(left, 0f)
                grad.setLocalMatrix(beamMatrix)
                beamPaint.alpha = (0xFF * alphaFactor).roundToInt().coerceIn(0, 255)
                beamRect.set(cl, trackRect.top, cr, trackRect.bottom)
                canvas.drawRoundRect(beamRect, barRadiusPx, barRadiusPx, beamPaint)
            }
        }
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        syncLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncLoop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncLoop()
    }

    override fun onDetachedFromWindow() {
        if (loopRunning) {
            loopRunning = false
            MotionLoop.remove(frameStep)
        }
        super.onDetachedFromWindow()
    }

    companion object {
        @JvmField
        val SPROCKET_RATIOS = floatArrayOf(0.16f, 0.27f, 0.38f, 0.72f, 0.84f)

        private const val CYCLE_BEAM_SECONDS = 1.45f
        private const val CYCLE_OPTICAL_SECONDS = 0.95f

        private fun clamp01(v: Float): Float = max(0f, min(1f, v))

        @JvmStatic
        fun easeInOutCubic(t: Float): Float {
            val x = clamp01(t)
            return if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f) * (-2f * x + 2f) * (-2f * x + 2f) / 2f
        }

        @JvmStatic
        fun computeStrokeFraction(phase: Float, reducedMotion: Boolean): Float {
            if (reducedMotion) return 1f
            val p = clamp01(phase)
            if (p >= 0.56f) return 1f
            return easeInOutCubic(p / 0.56f)
        }

        @JvmStatic
        fun computeSheenProgress(phase: Float, reducedMotion: Boolean): Float {
            if (reducedMotion) return -1f
            val p = clamp01(phase)
            if (p > 0.72f) return -1f
            return easeInOutCubic(p / 0.72f)
        }

        @JvmStatic
        fun computeRibbonAlpha(phase: Float, reducedMotion: Boolean): Float {
            val p = clamp01(phase)
            if (reducedMotion) {
                val minA = MotionTokens.REDUCE_MOTION_LOGO_MIN_ALPHA
                val maxA = MotionTokens.REDUCE_MOTION_LOGO_MAX_ALPHA
                return minA + (maxA - minA) * (0.5 + 0.5 * cos(2.0 * PI * p)).toFloat()
            }
            return 1f
        }

        @JvmStatic
        fun shouldRunLoop(
            attached: Boolean,
            viewVisible: Boolean,
            windowVisible: Boolean,
            active: Boolean,
        ): Boolean = attached && viewVisible && windowVisible && active

        @JvmStatic
        fun resolveEffectiveReducedMotion(override: Boolean?, activityReduced: Boolean): Boolean =
            override ?: activityReduced
    }
}
