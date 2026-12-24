// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.hud

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint

/**
 * Zero-allocation paint configuration and 60fps canvas renderer for the E3 top-edge dynamic
 * pearl light-bar variant of [EpisodeHoldSwitchOverlay].
 */
internal object KinoEpisodeHoldRendererSupport {
    @JvmStatic
    fun initPaints(
        density: Float,
        cardPaint: Paint,
        borderPaint: Paint,
        highlightPaint: Paint,
        trackPaint: Paint,
        progressGlowPaint: Paint,
        progressPaint: Paint,
        tipPaint: Paint,
        titlePaint: TextPaint,
        hintPaint: TextPaint,
    ) {
        fun dp(v: Float): Float = v * density

        cardPaint.style = Paint.Style.FILL
        cardPaint.color = 0xE60D0F16.toInt()

        borderPaint.style = Paint.Style.STROKE
        borderPaint.strokeWidth = maxOf(1f, dp(1f))
        borderPaint.color = 0x33FFFFFF

        highlightPaint.style = Paint.Style.STROKE
        highlightPaint.strokeWidth = maxOf(1f, dp(0.8f))
        highlightPaint.color = 0x22FFFFFF

        trackPaint.style = Paint.Style.FILL
        trackPaint.color = 0x24FFFFFF

        progressGlowPaint.style = Paint.Style.FILL
        progressGlowPaint.color = 0x4DFFFFFF

        progressPaint.style = Paint.Style.FILL
        progressPaint.color = 0xFFFFFFFF.toInt()

        tipPaint.style = Paint.Style.FILL
        tipPaint.color = 0xFFFFFFFF.toInt()

        titlePaint.color = 0xFFF5F5F7.toInt()
        titlePaint.textAlign = Paint.Align.LEFT
        titlePaint.textSize = dp(13.5f)
        titlePaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

        hintPaint.color = 0x80F5F5F7.toInt()
        hintPaint.textAlign = Paint.Align.LEFT
        hintPaint.textSize = dp(11.5f)
        hintPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    @JvmStatic
    fun resolvePrimaryRaw(
        hasTarget: Boolean,
        direction: Int,
        target: String?,
    ): String {
        if (!hasTarget) {
            return if (direction < 0) "已是第一集" else "已是最后一集"
        }
        val base = if (direction < 0) "切换上一集" else "切换下一集"
        return if (!target.isNullOrEmpty()) "$base · $target" else base
    }

    @JvmStatic
    fun resolveHintText(hasTarget: Boolean): String =
        if (hasTarget) "松开取消" else "松开返回"

    @JvmStatic
    fun drawOverlay(
        canvas: Canvas,
        w: Int,
        h: Int,
        density: Float,
        controller: EpisodeHoldSwitchOverlay.Controller,
        cardPaint: Paint,
        borderPaint: Paint,
        highlightPaint: Paint,
        trackPaint: Paint,
        progressGlowPaint: Paint,
        progressPaint: Paint,
        tipPaint: Paint,
        titlePaint: TextPaint,
        hintPaint: TextPaint,
        cardRect: RectF,
        barRect: RectF,
        glowRect: RectF,
        titleFm: Paint.FontMetrics,
        primaryEllipsized: String,
    ) {
        fun dp(v: Float): Float = v * density

        val inset = dp(1.5f)
        cardRect.set(inset, inset, w - inset, h - inset)
        val pillRadius = cardRect.height() * 0.5f

        // Obsidian pearl glass capsule
        canvas.drawRoundRect(cardRect, pillRadius, pillRadius, cardPaint)
        canvas.drawRoundRect(cardRect, pillRadius, pillRadius, borderPaint)

        // Subtle top rim sheen
        val sheenInset = pillRadius * 0.72f
        val sheenY = cardRect.top + dp(1.2f)
        if (cardRect.right - sheenInset > cardRect.left + sheenInset) {
            canvas.drawLine(
                cardRect.left + sheenInset,
                sheenY,
                cardRect.right - sheenInset,
                sheenY,
                highlightPaint,
            )
        }

        val hasTarget = controller.hasTarget()
        val hintText = resolveHintText(hasTarget)

        val primaryW = titlePaint.measureText(primaryEllipsized)
        val hintW = hintPaint.measureText(hintText)
        val gap = dp(9f)
        val totalTextW = primaryW + gap + hintW
        val startX = (w - totalTextW) * 0.5f

        titlePaint.getFontMetrics(titleFm)
        // Sit text comfortably above the bottom symmetrical light filament
        val textCenterY = cardRect.top + (cardRect.height() - dp(7f)) * 0.5f
        val baseline = textCenterY - (titleFm.ascent + titleFm.descent) * 0.5f

        titlePaint.color = if (hasTarget) 0xFFF5F5F7.toInt() else 0xFFD1D5DB.toInt()
        canvas.drawText(primaryEllipsized, startX, baseline, titlePaint)
        canvas.drawText(hintText, startX + primaryW + gap, baseline, hintPaint)

        // Bottom symmetrical center-expanding light bar
        val trackPadX = dp(22f)
        val trackH = dp(2.5f)
        val trackBottom = cardRect.bottom - dp(4.5f)
        val trackTop = trackBottom - trackH
        val trackLeft = cardRect.left + trackPadX
        val trackRight = cardRect.right - trackPadX
        val trackW = (trackRight - trackLeft).coerceAtLeast(0f)
        val trackR = trackH * 0.5f

        barRect.set(trackLeft, trackTop, trackRight, trackBottom)
        canvas.drawRoundRect(barRect, trackR, trackR, trackPaint)

        val progress = controller.progressFraction()
        if (progress > 0.005f && trackW > 0f) {
            val cx = w * 0.5f
            val halfSpan = (trackW * 0.5f) * progress
            val fillLeft = cx - halfSpan
            val fillRight = cx + halfSpan

            progressGlowPaint.color = if (hasTarget) 0x52FFFFFF else 0x2E9CA3AF
            progressPaint.color = if (hasTarget) 0xFFFFFFFF.toInt() else 0xFF9CA3AF.toInt()

            // Soft luminous halo behind the expanding filament
            val glowPadY = dp(1.8f)
            val glowPadX = dp(2.2f)
            glowRect.set(
                (fillLeft - glowPadX).coerceAtLeast(trackLeft),
                trackTop - glowPadY,
                (fillRight + glowPadX).coerceAtMost(trackRight),
                trackBottom + glowPadY,
            )
            canvas.drawRoundRect(glowRect, glowRect.height() * 0.5f, glowRect.height() * 0.5f, progressGlowPaint)

            // Crisp pearl white core filament
            barRect.set(fillLeft, trackTop, fillRight, trackBottom)
            canvas.drawRoundRect(barRect, trackR, trackR, progressPaint)

            // Subtle bright tips at both expanding ends
            if (hasTarget && halfSpan > dp(4f)) {
                val tipR = dp(1.8f)
                val tipCy = (trackTop + trackBottom) * 0.5f
                canvas.drawCircle(fillLeft, tipCy, tipR, tipPaint)
                canvas.drawCircle(fillRight, tipCy, tipR, tipPaint)
            }
        }
    }
}
