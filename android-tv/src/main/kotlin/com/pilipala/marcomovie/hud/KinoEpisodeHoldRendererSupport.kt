// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import kotlin.math.cos
import kotlin.math.sin

/**
 * Zero-allocation paint configuration and 60fps canvas renderer extracted from
 * [EpisodeHoldSwitchOverlay].
 */
internal object KinoEpisodeHoldRendererSupport {
    private const val SPIN_PERIOD_MS = 1050f
    private val COUNTDOWN_LABELS = arrayOf("1", "1", "2", "3")

    @JvmStatic
    fun initPaints(
        density: Float,
        cardPaint: Paint,
        borderPaint: Paint,
        innerCirclePaint: Paint,
        trackPaint: Paint,
        progressPaint: Paint,
        spinnerPaint: Paint,
        orbPaint: Paint,
        orbHaloPaint: Paint,
        countdownPaint: TextPaint,
        titlePaint: TextPaint,
        subPaint: TextPaint,
        arrowPaint: TextPaint,
    ) {
        fun dp(v: Float): Float = v * density

        cardPaint.style = Paint.Style.FILL
        cardPaint.color = 0xeb16161a.toInt()

        borderPaint.style = Paint.Style.STROKE
        borderPaint.strokeWidth = maxOf(1f, dp(1.1f))
        borderPaint.color = 0x40ffffff

        innerCirclePaint.style = Paint.Style.FILL
        innerCirclePaint.color = 0x800e0e11.toInt()

        trackPaint.style = Paint.Style.STROKE
        trackPaint.strokeWidth = dp(4.8f)
        trackPaint.color = 0x2effffff

        progressPaint.style = Paint.Style.STROKE
        progressPaint.strokeWidth = dp(5.2f)
        progressPaint.strokeCap = Paint.Cap.ROUND
        progressPaint.color = 0xFFF2F4F8.toInt()

        spinnerPaint.style = Paint.Style.STROKE
        spinnerPaint.strokeWidth = dp(2.6f)
        spinnerPaint.strokeCap = Paint.Cap.ROUND
        spinnerPaint.color = 0xd8f5f5f7.toInt()

        orbPaint.style = Paint.Style.FILL
        orbPaint.color = 0xfff0fdf4.toInt()

        orbHaloPaint.style = Paint.Style.FILL
        orbHaloPaint.color = 0x55FFFFFF

        countdownPaint.color = 0xffffffff.toInt()
        countdownPaint.textAlign = Paint.Align.CENTER
        countdownPaint.textSize = dp(34f)
        countdownPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

        titlePaint.color = 0xfff8fafc.toInt()
        titlePaint.textAlign = Paint.Align.CENTER
        titlePaint.textSize = dp(15f)
        titlePaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

        subPaint.color = 0xbce2e8f0.toInt()
        subPaint.textAlign = Paint.Align.CENTER
        subPaint.textSize = dp(12f)
        subPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)

        arrowPaint.color = 0xaa94a3b8.toInt()
        arrowPaint.textAlign = Paint.Align.CENTER
        arrowPaint.textSize = dp(11f)
        arrowPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    @JvmStatic
    fun resolveSubtitleRaw(hasTarget: Boolean, target: String?): String =
        when {
            !hasTarget -> "松开返回播放"
            !target.isNullOrEmpty() -> "$target · 松开取消"
            else -> "继续按住切换 · 松开取消"
        }

    @JvmStatic
    fun drawOverlay(
        canvas: Canvas,
        w: Int,
        h: Int,
        density: Float,
        reducedMotion: Boolean,
        controller: EpisodeHoldSwitchOverlay.Controller,
        cardPaint: Paint,
        borderPaint: Paint,
        innerCirclePaint: Paint,
        trackPaint: Paint,
        progressPaint: Paint,
        spinnerPaint: Paint,
        orbPaint: Paint,
        orbHaloPaint: Paint,
        countdownPaint: TextPaint,
        titlePaint: TextPaint,
        subPaint: TextPaint,
        arrowPaint: TextPaint,
        cardRect: RectF,
        ringRect: RectF,
        outerSpinRect: RectF,
        countdownFm: Paint.FontMetrics,
        subEllipsized: String,
    ) {
        fun dp(v: Float): Float = v * density

        val inset = dp(1f)
        cardRect.set(inset, inset, w - inset, h - inset)
        val radius = dp(24f)
        canvas.drawRoundRect(cardRect, radius, radius, cardPaint)
        canvas.drawRoundRect(cardRect, radius, radius, borderPaint)

        val hasTarget = controller.hasTarget()
        progressPaint.color = if (hasTarget) 0xFFF2F4F8.toInt() else 0xff8e8e93.toInt()
        spinnerPaint.color = if (hasTarget) 0xe0f5f5f7.toInt() else 0xb8d1d1d6.toInt()
        orbHaloPaint.color = if (hasTarget) 0x55FFFFFF else 0x38ffffff

        val cx = w * 0.5f
        val cy = dp(78f)
        val ringRadius = dp(44f)
        val outerSpinRadius = ringRadius + dp(8f)

        val arrow = if (controller.direction < 0) "▲" else "▼"
        canvas.drawText(arrow, cx, dp(19f), arrowPaint)

        canvas.drawCircle(cx, cy, ringRadius - dp(2.5f), innerCirclePaint)
        ringRect.set(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius)
        canvas.drawArc(ringRect, 0f, 360f, false, trackPaint)

        val progress = controller.progressFraction()
        val sweepAngle = 360f * progress
        if (sweepAngle > 0.5f) {
            canvas.drawArc(ringRect, -90f, sweepAngle, false, progressPaint)
        }

        outerSpinRect.set(
            cx - outerSpinRadius,
            cy - outerSpinRadius,
            cx + outerSpinRadius,
            cy + outerSpinRadius,
        )
        val spinAngle =
            if (reducedMotion) {
                -90f + sweepAngle
            } else {
                ((controller.elapsedMs % SPIN_PERIOD_MS.toLong()) / SPIN_PERIOD_MS) * 360f - 90f
            }
        canvas.drawArc(outerSpinRect, spinAngle, 86f, false, spinnerPaint)

        val tipRad = Math.toRadians((spinAngle + 86f).toDouble())
        val tipX = cx + cos(tipRad).toFloat() * outerSpinRadius
        val tipY = cy + sin(tipRad).toFloat() * outerSpinRadius
        canvas.drawCircle(tipX, tipY, dp(5.2f), orbHaloPaint)
        canvas.drawCircle(tipX, tipY, dp(2.7f), orbPaint)

        val sec = controller.countdownSeconds().coerceIn(0, 3)
        val secText = COUNTDOWN_LABELS[sec]
        countdownPaint.getFontMetrics(countdownFm)
        val textBaseline = cy - (countdownFm.ascent + countdownFm.descent) * 0.5f
        canvas.drawText(secText, cx, textBaseline, countdownPaint)

        val title =
            if (!hasTarget) {
                if (controller.direction < 0) "已是第一集" else "已是最后一集"
            } else {
                if (controller.direction < 0) "切换上一集" else "切换下一集"
            }
        titlePaint.color = if (hasTarget) 0xfff8fafc.toInt() else 0xfff5f5f7.toInt()
        canvas.drawText(title, cx, dp(164f), titlePaint)
        canvas.drawText(subEllipsized, cx, dp(188f), subPaint)
    }
}
