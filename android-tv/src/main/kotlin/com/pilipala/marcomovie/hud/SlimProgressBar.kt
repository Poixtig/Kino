// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Persistent bottom slim progress indicator shown when main playback controls are hidden
 * (player-hud-spec.md §4.2: 2.5dp mobile/tablet, 3.0dp TV, zero per-frame allocations).
 */
class SlimProgressBar(context: Context, tv: Boolean) : View(context) {
    private val trackPaint = Paint().apply {
        color = 0x38ffffff
        style = Paint.Style.FILL
    }
    private val progressPaint = Paint().apply {
        color = if (tv) 0xddf5f7fb.toInt() else 0xE6F2F4F8.toInt()
        style = Paint.Style.FILL
    }
    private var fraction = 0f
    private var reducedMotion = false
    private var shouldShow = false

    init {
        tag = "player-slim-progress"
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
        alpha = 0f
    }

    fun setReducedMotion(reducedMotion: Boolean) {
        this.reducedMotion = reducedMotion
    }

    fun setProgress(positionMs: Int, durationMs: Int) {
        if (durationMs <= 0) return
        val next = max(0f, min(1f, positionMs / durationMs.toFloat()))
        if (abs(next - fraction) >= 0.0015f) {
            fraction = next
            invalidate()
        }
    }

    fun setActiveVisible(visible: Boolean) {
        if (shouldShow == visible) return
        shouldShow = visible
        animate().cancel()
        val dur = if (reducedMotion) REDUCED_FADE_MS else FADE_OUT_MS
        if (visible) {
            visibility = VISIBLE
            animate()
                .alpha(1f)
                .setDuration(dur)
                .setInterpolator(LINEAR_INTERPOLATOR)
                .withEndAction(null)
                .start()
        } else {
            animate()
                .alpha(0f)
                .setDuration(dur)
                .setInterpolator(LINEAR_INTERPOLATOR)
                .withEndAction {
                    if (!shouldShow) visibility = GONE
                }
                .start()
        }
    }

    override fun onDetachedFromWindow() {
        animate().withEndAction(null).cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), trackPaint)
        val fillW = w * fraction
        if (fillW > 0f) {
            canvas.drawRect(0f, 0f, fillW, h.toFloat(), progressPaint)
        }
    }

    companion object {
        const val FADE_OUT_MS = 150L
        const val REDUCED_FADE_MS = 120L

        private val LINEAR_INTERPOLATOR = LinearInterpolator()

        @JvmStatic
        fun preferredHeightPx(context: Context?, tv: Boolean): Int {
            val d = context?.resources?.displayMetrics?.density ?: 1f
            return max(2, ((if (tv) 3.0f else 2.5f) * d).roundToInt())
        }
    }
}
