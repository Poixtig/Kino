// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.view.View
import com.poixtig.kino.ui.KinoApertureRenderer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Kino A1 Optical-Balance `K` + upper-right red dot loader backed by Kotlin
 * [KinoApertureRenderer].
 */
class BrandLogoLoaderView(context: Context) : View(context) {
    enum class Style {
        WIDESCREEN_FILAMENTS,
        OPTICAL_RING,
    }

    private val renderer = KinoApertureRenderer()
    private var style: Style = Style.WIDESCREEN_FILAMENTS
    private val hostActivity: MainActivity? = context as? MainActivity
    private var reducedMotionOverride: Boolean? = null
    private var active: Boolean = true
    private var loopRunning: Boolean = false
    private var phase: Float = 0f

    private val frameStep = MotionLoop.Step { dt -> advanceFrame(dt) }

    init {
        tag = "brand-logo-loader"
        isFocusable = false
        contentDescription = "正在加载"
    }

    fun setStyle(style: Style) {
        if (this.style == style) return
        this.style = style
        invalidate()
    }

    fun setActive(active: Boolean) {
        if (this.active == active) return
        this.active = active
        syncLoop()
    }

    private fun isReducedMotionEffective(): Boolean =
        resolveEffectiveReducedMotion(reducedMotionOverride, hostActivity != null && hostActivity.reduced)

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

    private fun advanceFrame(dtSeconds: Float): Boolean {
        if (!canAnimate()) {
            loopRunning = false
            return false
        }
        phase = (phase + min(dtSeconds, 0.05f) / CYCLE_SECONDS) % 1f
        invalidate()
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources?.displayMetrics?.density ?: 1f
        val defaultPx = max(1, (46f * density).roundToInt())
        setMeasuredDimension(
            resolveSize(defaultPx, widthMeasureSpec),
            resolveSize(defaultPx, heightMeasureSpec),
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            val density = resources?.displayMetrics?.density ?: 1f
            renderer.rebuild(w, h, density)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val reducedNow = isReducedMotionEffective()
        val ribbonAlpha = computeRibbonAlpha(phase, reducedNow)
        if (style == Style.OPTICAL_RING) {
            renderer.drawOpticalRing(canvas, w, phase, ribbonAlpha, reducedNow)
        } else {
            renderer.draw(
                canvas,
                w,
                phase,
                ribbonAlpha,
                computeSheenProgress(phase, reducedNow),
                reducedNow,
            )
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

        private const val CYCLE_SECONDS = 0.68f

        private fun clamp01(v: Float): Float = max(0f, min(1f, v))

        @JvmStatic
        fun computeStrokeFraction(phase: Float, reducedMotion: Boolean): Float {
            if (reducedMotion) return 1f
            val p = clamp01(phase)
            if (p >= 0.56f) return 1f
            return KinoApertureRenderer.easeInOutCubic(p / 0.56f)
        }

        @JvmStatic
        fun computeSheenProgress(phase: Float, reducedMotion: Boolean): Float {
            if (reducedMotion) return -1f
            val p = clamp01(phase)
            if (p > 0.72f) return -1f
            return KinoApertureRenderer.easeInOutCubic(p / 0.72f)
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
        fun resolveEffectiveReducedMotion(
            explicitOverride: Boolean?,
            hostReduced: Boolean,
        ): Boolean = explicitOverride ?: hostReduced
    }
}
