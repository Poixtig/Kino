// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.widget.ImageView
import java.lang.ref.WeakReference
import kotlin.math.max

/**
 * M1 Diagonal dark-glass poster skeleton shimmer.
 * Runs zero-allocation sheen only while the host ImageView has no loaded poster bitmap,
 * then automatically goes completely dormant once artwork arrives.
 */
class KinoPosterShimmerDrawable(
    host: ImageView,
    private val baseColor: Int,
    private val cornerRadiusPx: Float
) : Drawable() {
    companion object {
        private const val CYCLE_MS = 1750L
    }

    private val hostRef = WeakReference(host)
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = baseColor
    }
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val matrix = Matrix()
    private var shader: LinearGradient? = null

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rect.set(bounds)
        val w = max(1f, rect.width())
        val h = max(1f, rect.height())
        val band = w * 0.45f
        shader = LinearGradient(
            -band,
            0f,
            band,
            h * 0.36f,
            intArrayOf(0x00FFFFFF, 0x16FFFFFF, 0x09FF3B30, 0x00FFFFFF),
            floatArrayOf(0f, 0.46f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        sheenPaint.shader = shader
    }

    override fun draw(canvas: Canvas) {
        if (rect.isEmpty) return
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, basePaint)

        val iv = hostRef.get()
        if (iv == null || iv.drawable != null || !iv.isAttachedToWindow) {
            return
        }
        val s = shader ?: return
        val t = (SystemClock.uptimeMillis() % CYCLE_MS).toFloat() / CYCLE_MS.toFloat()
        val tx = (-0.55f + 2.10f * t) * rect.width()
        matrix.setTranslate(tx, 0f)
        s.setLocalMatrix(matrix)
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, sheenPaint)
        iv.postInvalidateOnAnimation()
    }

    override fun setAlpha(alpha: Int) {
        basePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        basePaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
