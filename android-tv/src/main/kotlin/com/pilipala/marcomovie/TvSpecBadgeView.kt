// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.roundToInt

/**
 * Monochrome dark-frosted vector spec capsule for the TV player HUD.
 *
 * Matches [MediaBadgeView] and Apple TV / Infuse typography: clean dark-frosted capsule with
 * hairline rim, crisp white vector glyphs (authentic Double-D Dolby mark, acoustic speaker icon),
 * and restrained typographic hierarchy without neon glow or rainbow underlines.
 */
internal class TvSpecBadgeView(context: Context, rawLabel: String?, unit: Float) : View(context) {
    private val u: Float = maxOf(0.7f, unit)
    private val style: Int
    private val primaryText: String
    private val secondaryText: String

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val primaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val capsuleRect = RectF()
    private val tempRect = RectF()
    private val primaryFm = Paint.FontMetrics()
    private val tempPath = Path()

    private val padH: Float
    private val capsuleH: Float
    private val cornerR: Float
    private val iconW: Float
    private val iconGap: Float
    private val primaryWidth: Float
    private val secondaryWidth: Float
    private val textBlockW: Float
    private val measuredW: Int
    private val measuredH: Int

    init {
        val raw = rawLabel?.trim() ?: ""
        val upper = raw.uppercase(Locale.ROOT)

        var resolvedStyle = STYLE_PLAIN
        var top = raw
        var sub = ""

        when {
            upper == "DV" || upper.contains("DOLBY VISION") -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "VISION"
            }
            upper.contains("TRUEHD") && upper.contains("ATMOS") -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "TRUEHD · ATMOS"
            }
            upper.contains("TRUEHD") -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "TRUEHD"
            }
            upper.contains("ATMOS") &&
                (upper.contains("DD+") ||
                    upper.contains("DDP") ||
                    upper.contains("EAC3") ||
                    upper.contains("DIGITAL+")) -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "DIGITAL+ · ATMOS"
            }
            upper.contains("ATMOS") -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "ATMOS"
            }
            upper == "DD+" ||
                upper == "DDP" ||
                upper == "EAC3" ||
                upper == "E-AC3" ||
                upper.contains("DOLBY DIGITAL+") -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "DIGITAL+"
            }
            upper == "DD" ||
                upper == "AC3" ||
                upper == "AC-3" ||
                upper.contains("DOLBY DIGITAL") -> {
                resolvedStyle = STYLE_DOLBY_STACKED
                top = "Dolby"
                sub = "DIGITAL"
            }
            RX_CHANNEL_LAYOUT.matcher(upper).matches() -> {
                resolvedStyle = STYLE_CHANNEL
                top = upper.replace("CH", "")
            }
            upper.contains("BLURAY") || upper.contains("BLU-RAY") -> top = "Blu-ray"
            upper == "2160P" || upper == "UHD" -> top = "4K"
            upper == "H.265" || upper == "H265" -> top = "HEVC"
            upper == "H.264" || upper == "H264" -> top = "AVC"
        }

        style = resolvedStyle
        primaryText = top
        secondaryText = sub

        capsuleH = u * 22.0f
        cornerR = capsuleH * 0.28f
        padH = capsuleH * 0.34f
        val shadowBlur = maxOf(2f, capsuleH * 0.14f)

        fillPaint.style = Paint.Style.FILL
        fillPaint.color = 0x00000000

        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = maxOf(1.2f, capsuleH * 0.045f)
        strokePaint.color = 0x76F5F5F7
        strokePaint.setShadowLayer(shadowBlur, 0f, maxOf(0.8f, capsuleH * 0.03f), 0x80000000.toInt())

        glyphPaint.style = Paint.Style.FILL
        glyphPaint.color = 0xFFF2F2F5.toInt()

        glyphStrokePaint.style = Paint.Style.STROKE
        glyphStrokePaint.strokeCap = Paint.Cap.ROUND
        glyphStrokePaint.strokeWidth = maxOf(1.1f, u * 1.15f)
        glyphStrokePaint.color = 0xFFF2F2F5.toInt()

        primaryPaint.color = 0xFFF2F2F5.toInt()
        primaryPaint.typeface =
            Typeface.create(
                "sans-serif-medium",
                if (style == STYLE_DOLBY_STACKED) Typeface.NORMAL else Typeface.BOLD,
            )
        primaryPaint.setShadowLayer(shadowBlur, 0f, maxOf(0.8f, capsuleH * 0.03f), 0xA6000000.toInt())

        secondaryPaint.color = 0xCCF2F2F5.toInt()
        secondaryPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        secondaryPaint.letterSpacing = 0.02f
        secondaryPaint.setShadowLayer(shadowBlur, 0f, maxOf(0.8f, capsuleH * 0.03f), 0x99000000.toInt())

        when (style) {
            STYLE_DOLBY_STACKED -> {
                primaryPaint.textSize = u * 9.8f
                secondaryPaint.textSize = u * 6.4f
                iconW = u * 11.5f
                iconGap = u * 4.0f
                primaryWidth = primaryPaint.measureText(primaryText)
                secondaryWidth = secondaryPaint.measureText(secondaryText)
                textBlockW = maxOf(primaryWidth, secondaryWidth)
            }
            STYLE_CHANNEL -> {
                primaryPaint.textSize = u * 11.0f
                iconW = u * 11.5f
                iconGap = u * 4.0f
                primaryWidth = primaryPaint.measureText(primaryText)
                secondaryWidth = 0f
                textBlockW = primaryWidth
            }
            else -> {
                primaryPaint.textSize = u * 10.8f
                primaryPaint.letterSpacing = 0.03f
                iconW = 0f
                iconGap = 0f
                primaryWidth = primaryPaint.measureText(primaryText)
                secondaryWidth = 0f
                textBlockW = primaryWidth
            }
        }

        val totalW = padH * 2f + iconW + (if (iconW > 0f) iconGap else 0f) + textBlockW
        measuredW = maxOf((capsuleH * 1.45f).roundToInt(), (totalW + u * 1.0f).roundToInt())
        measuredH = maxOf((u * 20f).roundToInt(), capsuleH.roundToInt())
        contentDescription = raw
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(measuredW, measuredH)
    }

    override fun onDraw(canvas: Canvas) {
        val inset = strokePaint.strokeWidth * 0.5f + maxOf(1f, height * 0.04f)
        capsuleRect.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(capsuleRect, cornerR, cornerR, strokePaint)

        val cy = height * 0.5f
        var x = padH

        if (style == STYLE_DOLBY_STACKED) {
            val topBaseline = cy - u * 0.8f
            val subBaseline = cy + u * 6.8f
            val topW = iconW + iconGap + primaryWidth
            val contentW = maxOf(topW, secondaryWidth)
            val blockLeft = (width - contentW) * 0.5f
            val topLeft = blockLeft + (contentW - topW) * 0.5f
            drawDoubleD(canvas, topLeft, cy - u * 7.8f, iconW, u * 7.4f)
            canvas.drawText(primaryText, topLeft + iconW + iconGap, topBaseline, primaryPaint)
            val subLeft = blockLeft + (contentW - secondaryWidth) * 0.5f
            canvas.drawText(secondaryText, subLeft, subBaseline, secondaryPaint)
            return
        }

        if (style == STYLE_CHANNEL) {
            drawSpeaker(canvas, x, cy, iconW, u * 10.5f)
            x += iconW + iconGap
        }

        primaryPaint.getFontMetrics(primaryFm)
        val baseline = cy - (primaryFm.ascent + primaryFm.descent) * 0.5f
        canvas.drawText(primaryText, x, baseline, primaryPaint)
    }

    private fun drawDoubleD(canvas: Canvas, left: Float, top: Float, width: Float, height: Float) {
        val gap = maxOf(1.2f, width * 0.12f)
        val halfW = (width - gap) * 0.5f
        val r = height * 0.48f

        // Left D (flat left edge, curved right edge)
        tempPath.reset()
        tempPath.moveTo(left, top)
        tempPath.lineTo(left + maxOf(0f, halfW - r), top)
        tempRect.set(left + halfW - r * 2f, top, left + halfW, top + height)
        tempPath.arcTo(tempRect, -90f, 180f, false)
        tempPath.lineTo(left, top + height)
        tempPath.close()
        canvas.drawPath(tempPath, glyphPaint)

        // Right mirrored D (curved left edge, flat right edge)
        val rightEdge = left + width
        val rLeft = left + halfW + gap
        tempPath.reset()
        tempPath.moveTo(rightEdge, top)
        tempPath.lineTo(rLeft + r, top)
        tempRect.set(rLeft, top, rLeft + r * 2f, top + height)
        tempPath.arcTo(tempRect, -90f, -180f, false)
        tempPath.lineTo(rightEdge, top + height)
        tempPath.close()
        canvas.drawPath(tempPath, glyphPaint)
    }

    private fun drawSpeaker(canvas: Canvas, left: Float, cy: Float, width: Float, height: Float) {
        val bodyH = height * 0.36f
        val bodyW = width * 0.24f
        val coneRight = left + width * 0.56f
        tempPath.reset()
        tempPath.moveTo(left, cy - bodyH * 0.5f)
        tempPath.lineTo(left + bodyW, cy - bodyH * 0.5f)
        tempPath.lineTo(coneRight, cy - height * 0.46f)
        tempPath.lineTo(coneRight, cy + height * 0.46f)
        tempPath.lineTo(left + bodyW, cy + bodyH * 0.5f)
        tempPath.lineTo(left, cy + bodyH * 0.5f)
        tempPath.close()
        canvas.drawPath(tempPath, glyphPaint)

        val waveX = coneRight + width * 0.08f
        val r1 = height * 0.24f
        tempRect.set(waveX - r1, cy - r1, waveX + r1, cy + r1)
        canvas.drawArc(tempRect, -42f, 84f, false, glyphStrokePaint)
        val r2 = height * 0.42f
        tempRect.set(waveX - r2 * 0.85f, cy - r2, waveX + r2 * 1.15f, cy + r2)
        canvas.drawArc(tempRect, -44f, 88f, false, glyphStrokePaint)
    }

    companion object {
        private val RX_CHANNEL_LAYOUT: Pattern = Pattern.compile("^[0-9]+\\.[0-9]+(CH)?$")
        private const val STYLE_PLAIN: Int = 0
        private const val STYLE_DOLBY_STACKED: Int = 1
        private const val STYLE_CHANNEL: Int = 2
    }
}
