// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * S3 Global Search focus-beam sweep + 3-dot film tally pulse (white, white, #FF3B30).
 * Zero-allocation in {@link #onDraw}, respects reduced-motion and window focus,
 * and halts animation immediately when inactive, hidden, or detached.
 */
class KinoSearchBeamView(
    context: Context,
    private val reducedMotion: Boolean = false
) : View(context) {
    companion object {
        private const val CYCLE_MS = 1450L
        private const val COLOR_TRACK = 0x1AFFFFFF
        private const val COLOR_RED = 0xFFFF3B30.toInt()
        private const val COLOR_WHITE = 0xFFFFFFFF.toInt()
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_TRACK
    }
    private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val beamMatrix = Matrix()
    private val trackRect = RectF()
    private val beamRect = RectF()

    private var beamGradient: LinearGradient? = null
    private var beamWidth = 0f
    private var active = false
    private var startMs = 0L

    fun setSearching(searching: Boolean) {
        if (active == searching) return
        active = searching
        if (active) {
            startMs = SystemClock.uptimeMillis()
            visibility = VISIBLE
            if (!reducedMotion) postInvalidateOnAnimation() else invalidate()
        } else {
            visibility = GONE
        }
    }

    override fun onDetachedFromWindow() {
        active = false
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus && active && !reducedMotion && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val density = resources.displayMetrics.density
        val dotsReserve = 42f * density
        val trackRight = max(24f * density, w - dotsReserve)
        val barH = max(2f, 2.5f * density)
        val cy = h * 0.5f
        trackRect.set(0f, cy - barH * 0.5f, trackRight, cy + barH * 0.5f)

        beamWidth = max(28f * density, trackRect.width() * 0.34f)
        beamGradient = LinearGradient(
            0f,
            0f,
            beamWidth,
            0f,
            intArrayOf(0x00FF3B30, 0xCCFF3B30.toInt(), COLOR_WHITE, 0x00FFFFFF),
            floatArrayOf(0f, 0.42f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        beamPaint.shader = beamGradient
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!active || width <= 0 || height <= 0) return
        val elapsed = (SystemClock.uptimeMillis() - startMs) % CYCLE_MS
        val t = if (reducedMotion) 0.5f else (elapsed.toFloat() / CYCLE_MS.toFloat())
        val r = trackRect.height() * 0.5f

        canvas.drawRoundRect(trackRect, r, r, trackPaint)

        val bg = beamGradient
        if (bg != null && trackRect.width() > 0f) {
            val eased = if (reducedMotion) 0.5f else KinoApertureRenderer.easeInOutCubic(t)
            val left = trackRect.left - beamWidth * 0.6f + (trackRect.width() + beamWidth * 1.2f) * eased
            val cl = max(trackRect.left, left)
            val cr = min(trackRect.right, left + beamWidth)
            if (cr > cl) {
                beamMatrix.setTranslate(left, 0f)
                bg.setLocalMatrix(beamMatrix)
                beamRect.set(cl, trackRect.top, cr, trackRect.bottom)
                canvas.drawRoundRect(beamRect, r, r, beamPaint)
            }
        }

        // 3-dot film tally pulse on the right (white, white, cinema red)
        val density = resources.displayMetrics.density
        val dotR = max(2f, 2.4f * density)
        val gap = 9f * density
        val startX = trackRect.right + 12f * density
        val cy = height * 0.5f
        for (i in 0 until 3) {
            val wave = if (reducedMotion) {
                1f
            } else {
                val phase = (t * 2.0 * Math.PI) - i * 0.85
                (0.5 + 0.5 * sin(phase)).toFloat()
            }
            val alpha = Math.round((0.28f + 0.72f * wave) * 255f)
            dotPaint.color = if (i == 2) COLOR_RED else COLOR_WHITE
            dotPaint.alpha = alpha
            val scale = if (reducedMotion) 1f else (0.82f + 0.28f * wave)
            canvas.drawCircle(startX + i * gap, cy, dotR * scale, dotPaint)
        }

        if (!reducedMotion && isAttachedToWindow && visibility == VISIBLE && hasWindowFocus()) {
            postInvalidateOnAnimation()
        }
    }
}
