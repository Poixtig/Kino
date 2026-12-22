// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Logo-free monochrome Liquid Glass Widescreen Light Filaments video loader.
 * Pure neutral #F5F5F7 pearl light filaments with zero brand logo or red accents.
 */
class KinoApertureRenderer {
    companion object {
        private const val COLOR_PEARL = 0xFFF5F5F7.toInt()
        private const val COLOR_TRACK = 0x24FFFFFF

        private fun clamp01(v: Float): Float = max(0f, min(1f, v))

        @JvmStatic
        fun easeInOutCubic(t: Float): Float {
            val x = clamp01(t)
            return if (x < 0.5f) 4f * x * x * x else 1f - ((-2f * x + 2f).let { it * it * it } / 2f)
        }
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val filamentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var cachedW = 0
    private var cachedH = 0
    private var density = 1f
    private var beamWidth = 0f
    private var barHeight = 0f
    private var cornerR = 0f
    private var barSpacing = 0f

    init {
        trackPaint.style = Paint.Style.FILL
        trackPaint.color = COLOR_TRACK
        filamentPaint.style = Paint.Style.FILL
        filamentPaint.color = COLOR_PEARL
        glowPaint.style = Paint.Style.FILL
        glowPaint.color = 0x42FFFFFF
        ringStrokePaint.style = Paint.Style.STROKE
        ringStrokePaint.strokeCap = Paint.Cap.ROUND
        ringStrokePaint.color = COLOR_TRACK
        ringAccentPaint.style = Paint.Style.STROKE
        ringAccentPaint.strokeCap = Paint.Cap.ROUND
        ringAccentPaint.color = COLOR_PEARL
    }

    fun rebuild(w: Int, h: Int, density: Float) {
        if (w <= 0 || h <= 0) return
        this.cachedW = w
        this.cachedH = h
        this.density = max(1f, density)
        this.beamWidth = min(w * 0.78f, this.density * 148f)
        this.barHeight = max(2f * this.density, this.density * 3.2f)
        this.cornerR = this.barHeight * 0.5f
        this.barSpacing = max(6f * this.density, this.density * 8.5f)
        val cx = w * 0.5f
        val left = cx - beamWidth * 0.5f
        val right = cx + beamWidth * 0.5f
        filamentPaint.shader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(0x00F5F5F7, 0xD8F5F5F7.toInt(), 0xFFF5F5F7.toInt(), 0xD8F5F5F7.toInt(), 0x00F5F5F7),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    fun draw(canvas: Canvas, w: Int, phase: Float, alpha: Float, sheenProgress: Float, reduced: Boolean) {
        if (cachedW <= 0 || cachedH <= 0 || alpha <= 0.01f) return
        val a = clamp01(alpha)
        val cx = cachedW * 0.5f
        val cy = cachedH * 0.5f
        val halfBeam = beamWidth * 0.5f

        val rows = 3
        val totalH = (rows - 1) * barSpacing
        val startY = cy - totalH * 0.5f
        val widthFactors = floatArrayOf(0.68f, 1.0f, 0.58f)
        val phaseOffsets = floatArrayOf(0f, 0.26f, 0.52f)

        for (i in 0 until rows) {
            val y = startY + i * barSpacing
            val rowHalf = halfBeam * widthFactors[i]
            val left = cx - rowHalf
            val right = cx + rowHalf

            // Subtle dark glass track
            trackPaint.alpha = (36f * a).toInt()
            rect.set(left, y - barHeight * 0.5f, right, y + barHeight * 0.5f)
            canvas.drawRoundRect(rect, cornerR, cornerR, trackPaint)

            if (reduced) {
                filamentPaint.alpha = (210f * a).toInt()
                val segW = rowHalf * 0.9f
                rect.set(cx - segW * 0.5f, y - barHeight * 0.5f, cx + segW * 0.5f, y + barHeight * 0.5f)
                canvas.drawRoundRect(rect, cornerR, cornerR, filamentPaint)
            } else {
                val p = (phase + phaseOffsets[i]) % 1f
                val wave = 0.5f + 0.5f * sin((p * 2.0 * PI).toDouble()).toFloat()
                val eased = easeInOutCubic(wave)
                val segLen = (right - left) * (0.34f + 0.22f * eased)
                val travel = (right - left) - segLen
                val segLeft = left + travel * eased
                val segRight = segLeft + segLen

                glowPaint.alpha = ((46f + 38f * eased) * a).toInt()
                rect.set(segLeft - density * 2f, y - barHeight * 0.95f, segRight + density * 2f, y + barHeight * 0.95f)
                canvas.drawRoundRect(rect, barHeight, barHeight, glowPaint)

                filamentPaint.alpha = ((170f + 85f * eased) * a).toInt()
                rect.set(segLeft, y - barHeight * 0.5f, segRight, y + barHeight * 0.5f)
                canvas.drawRoundRect(rect, cornerR, cornerR, filamentPaint)
            }
        }
    }

    /**
     * Optical Focus Ring (monochrome dual-arc lens ring + precision ticks) for mid-playback
     * buffering, visually distinct from the Widescreen Light Filaments used during initial launch.
     */
    fun drawOpticalRing(canvas: Canvas, w: Int, phase: Float, alpha: Float, reduced: Boolean) {
        if (cachedW <= 0 || cachedH <= 0 || alpha <= 0.01f) return
        val a = clamp01(alpha)
        val cx = cachedW * 0.5f
        val cy = cachedH * 0.5f
        val outerR = min(cachedW, cachedH) * 0.38f
        val innerR = outerR * 0.66f
        val swOuter = max(1.8f * density, outerR * 0.13f)
        val swInner = max(1.3f * density, outerR * 0.085f)

        // Subtle outer optical track ring
        ringStrokePaint.strokeWidth = swOuter
        ringStrokePaint.color = 0x26FFFFFF
        ringStrokePaint.alpha = (38f * a).toInt()
        canvas.drawCircle(cx, cy, outerR, ringStrokePaint)

        // 4 subtle 90-degree cinema lens focus ticks
        ringStrokePaint.strokeWidth = max(1.1f * density, swInner * 0.72f)
        ringStrokePaint.alpha = (64f * a).toInt()
        val tickIn = outerR + swOuter * 0.55f
        val tickOut = tickIn + max(2.2f * density, outerR * 0.14f)
        canvas.drawLine(cx, cy - tickIn, cx, cy - tickOut, ringStrokePaint)
        canvas.drawLine(cx, cy + tickIn, cx, cy + tickOut, ringStrokePaint)
        canvas.drawLine(cx - tickIn, cy, cx - tickOut, cy, ringStrokePaint)
        canvas.drawLine(cx + tickIn, cy, cx + tickOut, cy, ringStrokePaint)

        if (reduced) {
            ringAccentPaint.strokeWidth = swOuter
            ringAccentPaint.alpha = (210f * a).toInt()
            rect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
            canvas.drawArc(rect, -60f, 120f, false, ringAccentPaint)
            ringAccentPaint.strokeWidth = swInner
            ringAccentPaint.alpha = (140f * a).toInt()
            rect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
            canvas.drawArc(rect, 120f, 120f, false, ringAccentPaint)
            return
        }

        val p = clamp01(phase)
        val breath = 0.5f + 0.5f * sin((p * 2.0 * PI).toDouble()).toFloat()
        val outerStart = (p * 360f) % 360f
        val outerSweep = 72f + 68f * easeInOutCubic(breath)
        val innerStart = (360f - (p * 360f * 1.35f) % 360f) % 360f
        val innerSweep = 56f + 44f * (1f - easeInOutCubic(breath))

        // Outer luminous pearl focus arc
        ringAccentPaint.strokeWidth = swOuter
        ringAccentPaint.alpha = ((185f + 70f * breath) * a).toInt()
        rect.set(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        canvas.drawArc(rect, outerStart, outerSweep, false, ringAccentPaint)

        // Counter-rotating inner aperture arc
        ringAccentPaint.strokeWidth = swInner
        ringAccentPaint.alpha = ((110f + 75f * (1f - breath)) * a).toInt()
        rect.set(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        canvas.drawArc(rect, innerStart, innerSweep, false, ringAccentPaint)

        // Center optical dot pulse
        glowPaint.color = COLOR_PEARL
        glowPaint.alpha = ((120f + 95f * breath) * a).toInt()
        canvas.drawCircle(cx, cy, max(1.6f * density, outerR * (0.11f + 0.03f * breath)), glowPaint)
        glowPaint.color = 0x42FFFFFF
    }
}
