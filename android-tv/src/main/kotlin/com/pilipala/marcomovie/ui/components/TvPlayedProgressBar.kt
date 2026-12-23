// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Shared watch-progress bar with a dark translucent background track (inspired by Wholphin #1989)
 * so progress remains clearly legible over bright posters and visually separate from the white
 * focus border. Zero allocations in [onDraw].
 */
internal class TvPlayedProgressBar(context: Context) : View(context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvDesignTokens.PROGRESS_TRACK
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TvDesignTokens.PROGRESS_FILL
        style = Paint.Style.FILL
    }
    private val trackRect = RectF()
    private val fillRect = RectF()

    var progress: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (field != clamped) {
                field = clamped
                visibility = if (clamped > 0.005f) VISIBLE else GONE
                invalidate()
            }
        }

    var trackColor: Int
        get() = trackPaint.color
        set(value) {
            if (trackPaint.color != value) {
                trackPaint.color = value
                invalidate()
            }
        }

    var fillColor: Int
        get() = fillPaint.color
        set(value) {
            if (fillPaint.color != value) {
                fillPaint.color = value
                invalidate()
            }
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        elevation = 0f
        visibility = GONE
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || progress <= 0.005f) return
        val r = h * 0.5f
        trackRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(trackRect, r, r, trackPaint)
        val fillW = (w * progress).coerceIn(h, w)
        fillRect.set(0f, 0f, fillW, h)
        canvas.drawRoundRect(fillRect, r, r, fillPaint)
    }
}
