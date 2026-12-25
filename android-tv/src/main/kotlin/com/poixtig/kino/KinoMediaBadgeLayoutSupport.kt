// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Badge label formatting, palette resolution, pill drawable creation, and monochrome vector glyph
 * drawables extracted from [MediaBadgeView].
 */
internal object KinoMediaBadgeLayoutSupport {

    @JvmStatic
    fun isDolbyBadge(badge: MediaBadges.Badge?): Boolean {
        if (badge == null) return false
        val id = badge.id?.lowercase(Locale.ROOT) ?: ""
        val label = badge.label?.lowercase(Locale.ROOT) ?: ""
        return id.contains("dolby") ||
            id.contains("dv") ||
            id.contains("atmos") ||
            id.contains("truehd") ||
            id.contains("ddp") ||
            id.contains("eac3") ||
            label.contains("dolby") ||
            label.contains("杜比") ||
            label.contains("atmos") ||
            label.contains("truehd") ||
            label.contains("dv")
    }

    @JvmStatic
    fun isChannelBadge(badge: MediaBadges.Badge?): Boolean {
        val rawLabel = badge?.label ?: return false
        val l = rawLabel.trim()
        return l == "5.1" ||
            l == "7.1" ||
            l == "2.0" ||
            l.equals("5.1ch", ignoreCase = true) ||
            l.equals("7.1ch", ignoreCase = true) ||
            badge.group == "channels"
    }

    @JvmStatic
    fun formatBadgeDisplayLabel(badge: MediaBadges.Badge?): String {
        val raw = badge?.label?.trim() ?: return ""
        return when {
            raw == "杜比视界" -> "Dolby VISION"
            raw == "杜比全景声" -> "Dolby ATMOS"
            raw.equals("DV · ATMOS", ignoreCase = true) -> "Dolby VISION · ATMOS"
            else -> raw
        }
    }

    @JvmStatic
    fun createVectorGlyphForBadge(
        a: com.poixtig.kino.core.KinoAppHost,
        badge: MediaBadges.Badge?,
        tintColor: Int,
        compact: Boolean,
        tvStyle: Boolean,
    ): Drawable? {
        if (isDolbyBadge(badge)) {
            val h = a.dpPx(if (compact) 10f else if (tvStyle) 12.5f else 11f)
            val w = (h * 1.42f).roundToInt()
            return DoubleDGlyphDrawable(tintColor).apply { setBounds(0, 0, w, h) }
        }
        if (isChannelBadge(badge)) {
            val h = a.dpPx(if (compact) 10f else if (tvStyle) 12.5f else 11f)
            val w = (h * 1.15f).roundToInt()
            return SpeakerGlyphDrawable(tintColor).apply { setBounds(0, 0, w, h) }
        }
        return null
    }

    @JvmStatic
    fun pillDrawable(
        a: com.poixtig.kino.core.KinoAppHost,
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float,
        strokeDp: Float,
    ): GradientDrawable =
        GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = a.dpPx(radiusDp).toFloat()
            setStroke(maxOf(1, a.dpPx(strokeDp)), strokeColor)
        }

    @JvmStatic
    fun ensureMinAlpha(argb: Int, minAlpha: Int): Int {
        val alpha = maxOf((argb ushr 24) and 0xff, minAlpha)
        return (alpha shl 24) or (argb and 0x00ffffff)
    }

    @JvmStatic
    fun colorsForStyle(style: String?): IntArray =
        when (style) {
            "uhdGold", "premiumCombo", "visionPurple", "hdrBlue", "spatialAudio" ->
                intArrayOf(0xfff5f5f7.toInt(), 0xd42c2d33.toInt(), 0x30ffffff, 0xf224252a.toInt())
            "platformTag" ->
                intArrayOf(0xffe8e8ed.toInt(), 0xc826272d.toInt(), 0x28ffffff, 0xee202126.toInt())
            else ->
                intArrayOf(0xffededf2.toInt(), 0xcc292a30.toInt(), 0x28ffffff, 0xf0222328.toInt())
        }

    /** Crisp monochrome Double-D vector glyph matching Infuse / Apple TV dark spec badges. */
    private class DoubleDGlyphDrawable(color: Int) : Drawable() {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
        private val leftD = Path()
        private val rightD = Path()
        private val oval = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            val gap = maxOf(1f, w * 0.08f)
            val halfW = (w - gap) * 0.5f
            val r = h * 0.48f

            leftD.reset()
            leftD.moveTo(b.left.toFloat(), b.top.toFloat())
            leftD.lineTo(b.left + halfW - r * 0.45f, b.top.toFloat())
            oval.set(b.left + halfW - r * 1.05f, b.top.toFloat(), b.left + halfW, b.bottom.toFloat())
            leftD.arcTo(oval, -90f, 180f, false)
            leftD.lineTo(b.left.toFloat(), b.bottom.toFloat())
            leftD.close()

            val rx = b.left + halfW + gap
            rightD.reset()
            rightD.moveTo(b.right.toFloat(), b.top.toFloat())
            rightD.lineTo(rx + r * 0.45f, b.top.toFloat())
            oval.set(rx, b.top.toFloat(), rx + r * 1.05f, b.bottom.toFloat())
            rightD.arcTo(oval, -90f, -180f, false)
            rightD.lineTo(b.right.toFloat(), b.bottom.toFloat())
            rightD.close()

            canvas.drawPath(leftD, paint)
            canvas.drawPath(rightD, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /** Crisp monochrome speaker + sound-wave glyph for 5.1 / 7.1 channel badges. */
    private class SpeakerGlyphDrawable(color: Int) : Drawable() {
        private val fillPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.FILL
            }
        private val strokePaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
            }
        private val cone = Path()
        private val arcBox = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = b.width().toFloat()
            val h = b.height().toFloat()
            if (w <= 0f || h <= 0f) return
            cone.reset()
            cone.moveTo(b.left + w * 0.04f, b.top + h * 0.34f)
            cone.lineTo(b.left + w * 0.28f, b.top + h * 0.34f)
            cone.lineTo(b.left + w * 0.56f, b.top + h * 0.14f)
            cone.lineTo(b.left + w * 0.56f, b.bottom - h * 0.14f)
            cone.lineTo(b.left + w * 0.28f, b.bottom - h * 0.34f)
            cone.lineTo(b.left + w * 0.04f, b.bottom - h * 0.34f)
            cone.close()
            canvas.drawPath(cone, fillPaint)

            strokePaint.strokeWidth = maxOf(1f, h * 0.11f)
            val cx = b.left + w * 0.58f
            val cy = b.top + h * 0.5f
            val r1 = h * 0.22f
            arcBox.set(cx - r1, cy - r1, cx + r1, cy + r1)
            canvas.drawArc(arcBox, -42f, 84f, false, strokePaint)
            val r2 = h * 0.38f
            arcBox.set(cx - r2, cy - r2, cx + r2, cy + r2)
            canvas.drawArc(arcBox, -45f, 90f, false, strokePaint)
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
            strokePaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
