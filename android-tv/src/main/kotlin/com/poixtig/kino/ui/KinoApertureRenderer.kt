// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Logo-free monochrome Liquid Glass video loaders matching Kino's cinema motion spec:
 * - [draw]: 2.39:1 Widescreen Light Filaments (frame-gate ticks + pearl track + specular glide).
 * - [drawOpticalRing]: Counter-rotating dual cinema lens focus rings + breathing pearl bokeh.
 */
class KinoApertureRenderer {
    companion object {
        private const val COLOR_PEARL = 0xFFF5F5F7.toInt()
        private const val COLOR_PURE_WHITE = 0xFFFFFFFF.toInt()
        private const val COLOR_TRACK = 0x26FFFFFF

        private fun clamp01(v: Float): Float = max(0f, min(1f, v))

        @JvmStatic
        fun easeInOutCubic(t: Float): Float {
            val x = clamp01(t)
            return if (x < 0.5f) 4f * x * x * x else 1f - ((-2f * x + 2f).let { it * it * it } / 2f)
        }
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val filamentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bokehFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var cachedW = 0
    private var cachedH = 0
    private var density = 1f
    private var beamWidth = 0f
    private var barHeight = 0f
    private var subBarHeight = 0f
    private var cornerR = 0f
    private var barSpacing = 0f
    private var tickHeight = 0f
    private var tickGap = 0f

    init {
        trackPaint.style = Paint.Style.FILL
        trackPaint.color = COLOR_TRACK
        tickPaint.style = Paint.Style.FILL
        tickPaint.color = COLOR_PEARL
        filamentPaint.style = Paint.Style.FILL
        filamentPaint.color = COLOR_PEARL
        sweepPaint.style = Paint.Style.FILL
        sweepPaint.color = COLOR_PURE_WHITE
        glowPaint.style = Paint.Style.FILL
        glowPaint.color = 0x48FFFFFF
        ringStrokePaint.style = Paint.Style.STROKE
        ringStrokePaint.strokeCap = Paint.Cap.ROUND
        ringStrokePaint.color = COLOR_TRACK
        ringAccentPaint.style = Paint.Style.STROKE
        ringAccentPaint.strokeCap = Paint.Cap.ROUND
        ringAccentPaint.color = COLOR_PEARL
        bokehFillPaint.style = Paint.Style.FILL
        bokehFillPaint.color = COLOR_PEARL
    }

    fun rebuild(w: Int, h: Int, density: Float) {
        if (w <= 0 || h <= 0) return
        this.cachedW = w
        this.cachedH = h
        this.density = max(1f, density)
        this.tickGap = 9f * this.density
        this.tickHeight = min(h * 0.44f, 13f * this.density)
        this.beamWidth = max(24f * this.density, min(w - tickGap * 2.6f, this.density * 168f))
        this.barHeight = max(2.6f * this.density, 3.6f * this.density)
        this.subBarHeight = max(1.8f * this.density, 2.3f * this.density)
        this.cornerR = this.barHeight * 0.5f
        this.barSpacing = max(6.5f * this.density, 8.2f * this.density)

        val cx = w * 0.5f
        val left = cx - beamWidth * 0.5f
        val right = cx + beamWidth * 0.5f
        filamentPaint.shader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(0x28F5F5F7, 0xE6F5F5F7.toInt(), COLOR_PURE_WHITE, 0xE6F5F5F7.toInt(), 0x28F5F5F7),
            floatArrayOf(0f, 0.24f, 0.5f, 0.76f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    /**
     * 2.39:1 Widescreen Cinema Light Filaments (matches kino-brand-motion-demo "加载 01"):
     * - Left & right vertical cinema frame-gate end ticks
     * - Primary luminous pearl filament track with smooth specular white light sweep
     * - Subtle counter-gliding secondary sub-filament below
     */
    fun draw(canvas: Canvas, w: Int, phase: Float, alpha: Float, sheenProgress: Float, reduced: Boolean) {
        if (cachedW <= 0 || cachedH <= 0 || alpha <= 0.01f) return
        val a = clamp01(alpha)
        val cx = cachedW * 0.5f
        val primaryY = cachedH * 0.5f - barSpacing * 0.36f
        val subY = cachedH * 0.5f + barSpacing * 0.58f
        val halfBeam = beamWidth * 0.5f
        val left = cx - halfBeam
        val right = cx + halfBeam

        // Left & right cinema frame-gate vertical end ticks
        val tickW = max(1.4f * density, 1.6f * density)
        val tickR = tickW * 0.5f
        tickPaint.alpha = (96f * a).toInt()
        val leftTickX = left - tickGap
        val rightTickX = right + tickGap
        rect.set(leftTickX - tickW * 0.5f, primaryY - tickHeight * 0.5f, leftTickX + tickW * 0.5f, primaryY + tickHeight * 0.5f)
        canvas.drawRoundRect(rect, tickR, tickR, tickPaint)
        rect.set(rightTickX - tickW * 0.5f, primaryY - tickHeight * 0.5f, rightTickX + tickW * 0.5f, primaryY + tickHeight * 0.5f)
        canvas.drawRoundRect(rect, tickR, tickR, tickPaint)

        // Primary glass track
        trackPaint.alpha = (42f * a).toInt()
        rect.set(left, primaryY - barHeight * 0.5f, right, primaryY + barHeight * 0.5f)
        canvas.drawRoundRect(rect, cornerR, cornerR, trackPaint)

        // Secondary glass track (66% width, centered below)
        val subHalf = halfBeam * 0.66f
        val subLeft = cx - subHalf
        val subRight = cx + subHalf
        val subR = subBarHeight * 0.5f
        trackPaint.alpha = (30f * a).toInt()
        rect.set(subLeft, subY - subR, subRight, subY + subR)
        canvas.drawRoundRect(rect, subR, subR, trackPaint)

        if (reduced) {
            filamentPaint.alpha = (225f * a).toInt()
            val fillHalf = halfBeam * 0.56f
            rect.set(cx - fillHalf, primaryY - barHeight * 0.5f, cx + fillHalf, primaryY + barHeight * 0.5f)
            canvas.drawRoundRect(rect, cornerR, cornerR, filamentPaint)

            filamentPaint.alpha = (150f * a).toInt()
            val subFillHalf = subHalf * 0.48f
            rect.set(cx - subFillHalf, subY - subR, cx + subFillHalf, subY + subR)
            canvas.drawRoundRect(rect, subR, subR, filamentPaint)
            return
        }

        // C2-continuous harmonic ping-pong motion: zero wrap discontinuity, silky 60fps loop
        val p = clamp01(phase)
        val theta = p * 2.0 * PI
        val glideT = (0.5 - 0.5 * cos(theta)).toFloat()
        val breath = (0.5 + 0.5 * sin(theta)).toFloat()
        val breathEased = easeInOutCubic(breath)

        // Center-outward breathing primary pearl filament
        val fillHalf = halfBeam * (0.44f + 0.32f * breathEased)
        glowPaint.color = 0x38FFFFFF
        glowPaint.alpha = ((38f + 34f * breathEased) * a).toInt()
        rect.set(cx - fillHalf - 2f * density, primaryY - barHeight * 1.15f, cx + fillHalf + 2f * density, primaryY + barHeight * 1.15f)
        canvas.drawRoundRect(rect, barHeight, barHeight, glowPaint)

        filamentPaint.alpha = ((188f + 58f * breathEased) * a).toInt()
        rect.set(cx - fillHalf, primaryY - barHeight * 0.5f, cx + fillHalf, primaryY + barHeight * 0.5f)
        canvas.drawRoundRect(rect, cornerR, cornerR, filamentPaint)

        // Continuous ping-pong specular white core (zero snap-back at cycle boundary)
        val sweepW = beamWidth * (0.30f + 0.08f * sin(theta * 2.0).toFloat() * 0.5f)
        val sweepLeft = left + (beamWidth - sweepW) * glideT
        val sweepRight = sweepLeft + sweepW
        glowPaint.color = COLOR_PURE_WHITE
        glowPaint.alpha = ((64f + 22f * breathEased) * a).toInt()
        rect.set(sweepLeft, primaryY - barHeight * 1.18f, sweepRight, primaryY + barHeight * 1.18f)
        canvas.drawRoundRect(rect, barHeight * 1.18f, barHeight * 1.18f, glowPaint)

        sweepPaint.alpha = (232f * a).toInt()
        val coreInset = sweepW * 0.18f
        rect.set(sweepLeft + coreInset, primaryY - barHeight * 0.55f, sweepRight - coreInset, primaryY + barHeight * 0.55f)
        canvas.drawRoundRect(rect, cornerR, cornerR, sweepPaint)

        // Counter-gliding companion sub-filament (opposite harmonic phase, zero wrap jump)
        val subT = (0.5 + 0.5 * cos(theta + 0.35)).toFloat()
        val subSegW = (subRight - subLeft) * 0.42f
        val subSegLeft = subLeft + ((subRight - subLeft) - subSegW) * subT
        filamentPaint.alpha = ((148f + 56f * (1f - breathEased)) * a).toInt()
        rect.set(subSegLeft, subY - subR, subSegLeft + subSegW, subY + subR)
        canvas.drawRoundRect(rect, subR, subR, filamentPaint)
    }

    /**
     * Optical Focus Ring (matches kino-brand-motion-demo "加载 03"):
     * - Outer faint glass track + luminous pearl progress/focus arc
     * - Middle dashed cinema lens barrel rotating clockwise with top index tick
     * - Inner counter-rotating aperture ring with orbiting pearl focus dot
     * - Center breathing pearl bokeh core
     */
    fun drawOpticalRing(canvas: Canvas, w: Int, phase: Float, alpha: Float, reduced: Boolean) {
        if (cachedW <= 0 || cachedH <= 0 || alpha <= 0.01f) return
        val a = clamp01(alpha)
        val cx = cachedW * 0.5f
        val cy = cachedH * 0.5f
        val trackW = max(36f * density, min(cachedW - 12f * density, 76f * density))
        val trackH = max(2.6f * density, 3.2f * density)
        val r = trackH * 0.5f
        val left = cx - trackW * 0.5f

        // Subtle glass hairline track
        trackPaint.alpha = (42f * a).toInt()
        rect.set(left, cy - r, left + trackW, cy + r)
        canvas.drawRoundRect(rect, r, r, trackPaint)

        if (reduced) {
            filamentPaint.alpha = (220f * a).toInt()
            val segW = trackW * 0.44f
            rect.set(cx - segW * 0.5f, cy - r, cx + segW * 0.5f, cy + r)
            canvas.drawRoundRect(rect, r, r, filamentPaint)
            return
        }

        // Silky C2-continuous ping-pong pearl filament (matches WIDESCREEN_FILAMENTS family)
        val p = clamp01(phase)
        val theta = p * 2.0 * PI
        val glideT = (0.5 - 0.5 * cos(theta)).toFloat()
        val pulse = (0.5 + 0.5 * sin(theta * 2.0)).toFloat()
        val barW = trackW * (0.34f + 0.12f * pulse)
        val bx = left + (trackW - barW) * glideT

        // Soft ambient glow halo
        glowPaint.color = COLOR_PURE_WHITE
        glowPaint.alpha = ((58f + 26f * pulse) * a).toInt()
        rect.set(bx - 2f * density, cy - trackH * 1.15f, bx + barW + 2f * density, cy + trackH * 1.15f)
        canvas.drawRoundRect(rect, trackH * 1.15f, trackH * 1.15f, glowPaint)

        // Luminous pearl bar + pure white core
        filamentPaint.alpha = (232f * a).toInt()
        rect.set(bx, cy - r, bx + barW, cy + r)
        canvas.drawRoundRect(rect, r, r, filamentPaint)

        val coreInset = barW * 0.22f
        sweepPaint.alpha = (240f * a).toInt()
        rect.set(bx + coreInset, cy - r * 0.85f, bx + barW - coreInset, cy + r * 0.85f)
        canvas.drawRoundRect(rect, r, r, sweepPaint)
    }
}
