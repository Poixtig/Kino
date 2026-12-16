// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Modular Kotlin playback HUD support components extracted from PlaybackControls.java:
 * - KinoDramaSpeedSession: per-drama playback speed memory with clamping and reset semantics
 * - KinoTooltipBubbleDrawable: rounded speech-bubble drawable with dynamically positioned bottom arrow
 */
class KinoDramaSpeedSession {

    private var activeDramaKey: String = ""
    private var speed: Float = 1.0f

    @Synchronized
    fun onEnterDramaPlayback(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
    ): Float {
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty() || key != activeDramaKey) {
            activeDramaKey = key
            speed = 1.0f
        }
        return speed
    }

    @Synchronized
    fun onEnterDetailPage(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
    ) {
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty() || key != activeDramaKey) {
            activeDramaKey = ""
            speed = 1.0f
        }
    }

    @Synchronized
    fun setSpeedForDrama(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
        newSpeed: Float,
    ) {
        val clamped =
            if (newSpeed.isNaN() || newSpeed.isInfinite() || newSpeed <= 0f) {
                1.0f
            } else {
                max(0.5f, min(2.0f, newSpeed))
            }
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty()) {
            activeDramaKey = ""
            speed = 1.0f
            return
        }
        activeDramaKey = key
        speed = clamped
    }

    @Synchronized
    fun getSpeedForDrama(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
    ): Float {
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty() || key != activeDramaKey) return 1.0f
        return speed
    }

    @Synchronized
    fun reset() {
        activeDramaKey = ""
        speed = 1.0f
    }

    companion object {
        private val TITLE_STRIP_REGEX = Regex("[\\s·•:：,，.。!！?？\\-_—()（）\\[\\]【】《》]+")

        @JvmStatic
        fun buildDramaKey(
            siteKey: String?,
            videoId: String?,
            rawTitle: String?,
            cleanTitle: String?,
        ): String {
            val sKey = siteKey?.trim() ?: ""
            if (sKey == "live") return ""
            val id = videoId?.trim() ?: ""
            val placeholderId = id.isEmpty() || id == "0" || id == "1"
            val raw = rawTitle?.trim() ?: ""
            val clean = cleanTitle?.trim() ?: ""
            val titleSeed = if (clean.isNotEmpty()) clean else raw
            val normTitle = titleSeed.lowercase(Locale.ROOT).replace(TITLE_STRIP_REGEX, "")
            if (placeholderId && normTitle.isEmpty()) return ""
            return "$sKey|${if (placeholderId) "" else id}|$normTitle"
        }
    }
}

class KinoTooltipBubbleDrawable(
    fillColor: Int,
    strokeColor: Int,
    private val strokeWidth: Float,
    @JvmField val cornerRadius: Float,
    @JvmField val arrowHeight: Float,
    @JvmField val arrowHalfWidth: Float,
) : Drawable() {

    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = strokeColor
            strokeWidth = this@KinoTooltipBubbleDrawable.strokeWidth
            strokeJoin = Paint.Join.ROUND
        }
    private val path = Path()
    private val arcBox = RectF()
    private var arrowCenterX = -1f

    fun setArrowCenterX(x: Float) {
        if (abs(arrowCenterX - x) > 0.25f) {
            arrowCenterX = x
            invalidateSelf()
        }
    }

    override fun draw(c: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val halfStroke = strokeWidth * 0.5f
        val l = b.left + halfStroke
        val t = b.top + halfStroke
        val r = b.right - halfStroke
        val pb = b.bottom - arrowHeight - halfStroke
        val tipY = b.bottom - halfStroke
        if (r <= l || pb <= t) return
        val rad = min(cornerRadius, min((r - l) * 0.5f, (pb - t) * 0.5f))
        val minArrowX = l + rad + arrowHalfWidth
        val maxArrowX = r - rad - arrowHalfWidth
        val cx = if (arrowCenterX >= 0f) arrowCenterX else (l + r) * 0.5f

        path.reset()
        path.moveTo(l + rad, t)
        path.lineTo(r - rad, t)
        arcBox.set(r - 2f * rad, t, r, t + 2f * rad)
        path.arcTo(arcBox, -90f, 90f, false)
        path.lineTo(r, pb - rad)
        arcBox.set(r - 2f * rad, pb - 2f * rad, r, pb)
        path.arcTo(arcBox, 0f, 90f, false)
        if (minArrowX <= maxArrowX && arrowHeight > 0f) {
            val ax = max(minArrowX, min(maxArrowX, cx))
            path.lineTo(ax + arrowHalfWidth, pb)
            path.lineTo(ax, tipY)
            path.lineTo(ax - arrowHalfWidth, pb)
        }
        path.lineTo(l + rad, pb)
        arcBox.set(l, pb - 2f * rad, l + 2f * rad, pb)
        path.arcTo(arcBox, 90f, 90f, false)
        path.lineTo(l, t + rad)
        arcBox.set(l, t, l + 2f * rad, t + 2f * rad)
        path.arcTo(arcBox, 180f, 90f, false)
        path.close()

        c.drawPath(path, fillPaint)
        if (strokeWidth > 0f) {
            c.drawPath(path, strokePaint)
        }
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
