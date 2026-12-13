// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Zero-allocation Kotlin renderer for Kino's Scheme 3A emblem (micro-chamfered white {@code K}
 * with a concentric curved breathing gap around the upper-right {@code #FF3B30} red sphere)
 * paired with the L1 Cinema Beam Sweep loading animation.
 */
class KinoApertureRenderer {
    companion object {
        private const val COLOR_K_WHITE = 0xFFFFFFFF.toInt()
        private const val COLOR_TALLY_RED = 0xFFFF3B30.toInt()
        private const val COLOR_BAR_TRACK = 0x22FFFFFF

        private val K_POINTS = floatArrayOf(
            25.5f, 22.0f,
            38.0f, 22.0f,
            38.0f, 47.6f,
            60.8f, 22.0f,
            75.6f, 22.0f,
            51.2f, 49.0f,
            78.0f, 79.0f,
            62.0f, 79.0f,
            38.0f, 52.6f,
            38.0f, 79.0f,
            25.5f, 79.0f
        )
        private const val CORNER_R_NORM = 2.1f
        private const val DOT_CX_NORM = 70.2f
        private const val DOT_CY_NORM = 22.2f
        private const val CUTOUT_R_NORM = 10.0f
        private const val DOT_R_NORM = 7.8f

        private fun clamp01(v: Float): Float = max(0f, min(1f, v))

        @JvmStatic
        fun easeInOutCubic(t: Float): Float {
            val x = clamp01(t)
            return if (x < 0.5f) {
                4f * x * x * x
            } else {
                val inv = -2f * x + 2f
                1f - (inv * inv * inv) * 0.5f
            }
        }
    }

    private val kPath = Path()
    private val cutoutPath = Path()
    private val kPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_K_WHITE
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_TALLY_RED
    }
    private val dotGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_TALLY_RED
    }
    private val barTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_BAR_TRACK
    }
    private val barSweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sheenMatrix = Matrix()
    private val barMatrix = Matrix()
    private val barTrackRect = RectF()
    private val barFillRect = RectF()

    private var sheenGradient: LinearGradient? = null
    private var barGradient: LinearGradient? = null
    private var dotCx = 0f
    private var dotCy = 0f
    private var dotRadius = 0f
    private var barRadius = 0f
    private var barWidth = 0f
    private var barLeft = 0f
    private var showBar = false

    fun rebuild(w: Int, h: Int, density: Float) {
        val fw = w.toFloat()
        val fh = h.toFloat()
        val minDim = min(fw, fh)
        showBar = (minDim / max(density, 1f)) >= 28f

        val markBox = if (showBar) minDim * 0.82f else minDim * 0.94f
        val ox = (fw - markBox) * 0.5f
        val oy = if (showBar) (fh - markBox) * 0.32f else (fh - markBox) * 0.5f
        val s = markBox / 100f

        buildMicroRoundedKPath(ox, oy, s)

        dotCx = ox + DOT_CX_NORM * s
        dotCy = oy + DOT_CY_NORM * s
        dotRadius = max(2f, DOT_R_NORM * s)

        cutoutPath.reset()
        cutoutPath.addCircle(dotCx, dotCy, CUTOUT_R_NORM * s, Path.Direction.CW)
        kPath.op(cutoutPath, Path.Op.DIFFERENCE)

        val band = markBox * 0.26f
        sheenGradient = LinearGradient(
            -band,
            oy,
            band,
            oy + markBox * 0.42f,
            intArrayOf(0x00FFFFFF, 0xCCFFFFFF.toInt(), 0x55FF3B30, 0x00FFFFFF),
            floatArrayOf(0f, 0.48f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        sheenPaint.shader = sheenGradient

        barWidth = markBox * 0.78f
        barLeft = (fw - barWidth) * 0.5f
        val barH = max(2f, minDim * 0.055f)
        val barTop = min(fh - barH - 1f, oy + markBox * 0.92f)
        barRadius = barH * 0.5f
        barTrackRect.set(barLeft, barTop, barLeft + barWidth, barTop + barH)

        val segW = barWidth * 0.46f
        barGradient = LinearGradient(
            0f,
            barTop,
            segW,
            barTop,
            intArrayOf(0x00FF3B30, COLOR_TALLY_RED, COLOR_K_WHITE),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP
        )
        barSweepPaint.shader = barGradient
    }

    private fun buildMicroRoundedKPath(ox: Float, oy: Float, s: Float) {
        kPath.reset()
        val count = K_POINTS.size / 2
        val cornerR = CORNER_R_NORM * s
        for (i in 0 until count) {
            val prev = (i - 1 + count) % count
            val next = (i + 1) % count
            val p0x = ox + K_POINTS[prev * 2] * s
            val p0y = oy + K_POINTS[prev * 2 + 1] * s
            val p1x = ox + K_POINTS[i * 2] * s
            val p1y = oy + K_POINTS[i * 2 + 1] * s
            val p2x = ox + K_POINTS[next * 2] * s
            val p2y = oy + K_POINTS[next * 2 + 1] * s

            val v1x = p0x - p1x
            val v1y = p0y - p1y
            val v2x = p2x - p1x
            val v2y = p2y - p1y
            val l1 = max(1e-4f, hypot(v1x, v1y))
            val l2 = max(1e-4f, hypot(v2x, v2y))
            val rad = min(cornerR, min(l1 * 0.32f, l2 * 0.32f))

            val ax = p1x + (v1x / l1) * rad
            val ay = p1y + (v1y / l1) * rad
            val bx = p1x + (v2x / l2) * rad
            val by = p1y + (v2y / l2) * rad

            if (i == 0) {
                kPath.moveTo(ax, ay)
            } else {
                kPath.lineTo(ax, ay)
            }
            kPath.quadTo(p1x, p1y, bx, by)
        }
        kPath.close()
    }

    fun draw(canvas: Canvas, w: Int, phase: Float, alpha: Float, sheenProgress: Float, reduced: Boolean) {
        kPaint.alpha = Math.round(255f * 0.88f * alpha)
        canvas.drawPath(kPath, kPaint)

        val sg = sheenGradient
        if (sheenProgress in 0f..1f && sg != null) {
            sheenMatrix.setTranslate((-0.30f + 1.65f * sheenProgress) * w, 0f)
            sg.setLocalMatrix(sheenMatrix)
            sheenPaint.alpha = Math.round(255f * alpha)
            canvas.drawPath(kPath, sheenPaint)
        }

        val wave = if (reduced) 1f else (0.5 + 0.5 * cos(2.0 * Math.PI * phase)).toFloat()
        val dotPulse = if (reduced) 1f else (0.72f + 0.28f * wave)
        val dotScale = if (reduced) 1f else (0.95f + 0.11f * wave)
        if (!reduced) {
            dotGlowPaint.alpha = Math.round(48f * wave * alpha)
            canvas.drawCircle(dotCx, dotCy, dotRadius * (1.26f + 0.18f * wave), dotGlowPaint)
        }
        dotPaint.alpha = Math.round(255f * dotPulse * alpha)
        canvas.drawCircle(dotCx, dotCy, dotRadius * dotScale, dotPaint)

        val bg = barGradient
        if (showBar && bg != null) {
            barTrackPaint.alpha = Math.round(36f * alpha)
            canvas.drawRoundRect(barTrackRect, barRadius, barRadius, barTrackPaint)

            val segW = barWidth * 0.46f
            val slideT = if (reduced) 0.35f else easeInOutCubic(phase)
            val fillLeft = barLeft - segW * 0.4f + (barWidth + segW * 0.4f) * slideT
            val clampedL = max(barLeft, fillLeft)
            val clampedR = min(barLeft + barWidth, fillLeft + segW)
            if (clampedR > clampedL) {
                barMatrix.setTranslate(fillLeft, 0f)
                bg.setLocalMatrix(barMatrix)
                barFillRect.set(clampedL, barTrackRect.top, clampedR, barTrackRect.bottom)
                barSweepPaint.alpha = Math.round(255f * alpha)
                canvas.drawRoundRect(barFillRect, barRadius, barRadius, barSweepPaint)
            }
        }
    }
}
