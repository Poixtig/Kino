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
}
