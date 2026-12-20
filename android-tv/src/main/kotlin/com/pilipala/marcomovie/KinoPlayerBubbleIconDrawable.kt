// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.max
import kotlin.math.min

/**
 * Vector row icon drawable for anchored player menu bubbles extracted from [PlayerBubble].
 */
class KinoPlayerBubbleIconDrawable(
    @Suppress("UNUSED_PARAMETER") a: MainActivity,
    context: String?,
    private val checked: Boolean,
) : Drawable() {

    private val contextTag: String = context ?: ""
    private var focused = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val path = Path()

    fun setFocusedState(value: Boolean) {
        if (focused != value) {
            focused = value
            invalidateSelf()
        }
    }

    override fun draw(c: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        p.reset()
        p.isAntiAlias = true
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND

        if (checked) {
            p.style = Paint.Style.FILL
            p.color = if (focused) 0xff14161b.toInt() else 0xf0ffffff.toInt()
            c.drawCircle(cx, cy, min(w, h) * 0.46f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(1.5f, w * 0.105f)
            p.color = if (focused) MainActivity.WHITE else 0xff16181f.toInt()
            path.reset()
            path.moveTo(cx - w * 0.19f, cy + h * 0.01f)
            path.lineTo(cx - w * 0.04f, cy + h * 0.16f)
            path.lineTo(cx + w * 0.21f, cy - h * 0.13f)
            c.drawPath(path, p)
            return
        }

        val fg = if (focused) 0xff14161b.toInt() else 0xebeff3f9.toInt()
        val cut = if (focused) MainActivity.WHITE else 0xff1b1e26.toInt()
        p.color = fg
        val sw = max(1.4f, w * 0.095f)

        when (contextTag) {
            "danmaku" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - w * 0.38f, cy - h * 0.30f, cx + w * 0.38f, cy + h * 0.24f)
                c.drawRoundRect(box, w * 0.14f, w * 0.14f, p)
                c.drawLine(cx - w * 0.22f, cy - h * 0.09f, cx + w * 0.22f, cy - h * 0.09f, p)
                c.drawLine(cx - w * 0.22f, cy + h * 0.07f, cx + w * 0.08f, cy + h * 0.07f, p)
            }
            "tracks", "subtitles" -> {
                val bw = w * 0.44f
                val bh = h * 0.34f
                box.set(cx - bw, cy - bh, cx + bw, cy + bh)
                p.style = Paint.Style.FILL
                c.drawRoundRect(box, w * 0.12f, w * 0.12f, p)
                p.style = Paint.Style.STROKE
                p.color = cut
                p.strokeWidth = max(1.2f, w * 0.085f)
                val y1 = cy + h * 0.04f
                val y2 = cy + h * 0.18f
                c.drawLine(cx - w * 0.28f, y1, cx + w * 0.28f, y1, p)
                c.drawLine(cx - w * 0.28f, y2, cx + w * 0.08f, y2, p)
            }
            "audio-tracks" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val dx = w * 0.22f
                c.drawLine(cx - dx, cy - h * 0.16f, cx - dx, cy + h * 0.16f, p)
                c.drawLine(cx, cy - h * 0.32f, cx, cy + h * 0.32f, p)
                c.drawLine(cx + dx, cy - h * 0.20f, cx + dx, cy + h * 0.20f, p)
            }
            "lines" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val y1 = cy - h * 0.16f
                val y2 = cy + h * 0.16f
                c.drawLine(cx - w * 0.34f, y1, cx + w * 0.34f, y1, p)
                c.drawLine(cx - w * 0.34f, y2, cx + w * 0.34f, y2, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx - w * 0.12f, y1, w * 0.12f, p)
                c.drawCircle(cx + w * 0.14f, y2, w * 0.12f, p)
            }
            "speed" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val r = w * 0.36f
                box.set(cx - r, cy - r + h * 0.06f, cx + r, cy + r + h * 0.06f)
                c.drawArc(box, 195f, 150f, false, p)
                c.drawLine(cx, cy + h * 0.10f, cx + w * 0.18f, cy - h * 0.12f, p)
            }
            "episodes" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                c.drawLine(cx - w * 0.30f, cy - h * 0.20f, cx + w * 0.30f, cy - h * 0.20f, p)
                c.drawLine(cx - w * 0.30f, cy, cx + w * 0.30f, cy, p)
                c.drawLine(cx - w * 0.30f, cy + h * 0.20f, cx + w * 0.12f, cy + h * 0.20f, p)
            }
            "skip-intro-tool" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                path.reset()
                path.moveTo(cx - w * 0.13f, cy - h * 0.28f)
                path.lineTo(cx - w * 0.33f, cy - h * 0.28f)
                path.lineTo(cx - w * 0.33f, cy + h * 0.28f)
                path.lineTo(cx - w * 0.13f, cy + h * 0.28f)
                c.drawPath(path, p)
                c.drawLine(cx - w * 0.10f, cy, cx + w * 0.33f, cy, p)
                path.reset()
                path.moveTo(cx + w * 0.14f, cy - h * 0.18f)
                path.lineTo(cx + w * 0.33f, cy)
                path.lineTo(cx + w * 0.14f, cy + h * 0.18f)
                c.drawPath(path, p)
            }
            "skip-outro-tool" -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                path.reset()
                path.moveTo(cx + w * 0.13f, cy - h * 0.28f)
                path.lineTo(cx + w * 0.33f, cy - h * 0.28f)
                path.lineTo(cx + w * 0.33f, cy + h * 0.28f)
                path.lineTo(cx + w * 0.13f, cy + h * 0.28f)
                c.drawPath(path, p)
                c.drawLine(cx + w * 0.10f, cy, cx - w * 0.33f, cy, p)
                path.reset()
                path.moveTo(cx - w * 0.14f, cy - h * 0.18f)
                path.lineTo(cx - w * 0.33f, cy)
                path.lineTo(cx - w * 0.14f, cy + h * 0.18f)
                c.drawPath(path, p)
            }
            else -> {
                p.style = Paint.Style.FILL
                p.color = if (focused) 0x9914161b.toInt() else 0x66eef2f8
                c.drawCircle(cx, cy, w * 0.13f, p)
            }
        }
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
