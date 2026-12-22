// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.pilipala.marcomovie.MainActivity
import com.pilipala.marcomovie.MotionLoop
import com.pilipala.marcomovie.UiCompat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Top-Safe Liquid Glass seek capsule matching kino-brand-motion-demo ("快进 03"):
 * - Animated cascading 3-chevron directional wave (› › › / ‹ ‹ ‹) via MotionLoop
 * - Bold tabular target timestamp
 * - Frosted pearl delta pill (+10s / -10s / +01:20) and inverted pearl speed pill (4×)
 */
class FastForwardScrubCapsule(context: Context) : LinearLayout(context) {
    private val primaryRow: LinearLayout
    private val chevronView: SeekChevronWaveView
    private val timeLine: TextView
    private val deltaBadge: TextView
    private val speedBadge: TextView
    private val detailLine: TextView

    private var reducedTransparency: Boolean = false
    private var lastTimeText: String = ""
    private var lastDeltaText: String = ""
    private var lastSpeedText: String = ""
    private var lastDetailText: String = ""

    init {
        tag = "player-tv-scrub-capsule"
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
        applySurface()

        primaryRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        chevronView = SeekChevronWaveView(context)
        val chevLp = LayoutParams(dp(28f), dp(18f)).apply {
            rightMargin = dp(10f)
        }
        primaryRow.addView(chevronView, chevLp)

        timeLine = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            setTextColor(0xfff5f5f7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setSingleLine(true)
            includeFontPadding = false
            if (Build.VERSION.SDK_INT > 23) {
                setShadowLayer(dp(4f).toFloat(), 0f, dp(1.5f).toFloat(), 0xcc000000.toInt())
            }
        }
        primaryRow.addView(timeLine, LayoutParams(-2, -2))

        deltaBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(0xfff5f5f7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setSingleLine(true)
            includeFontPadding = false
            setPadding(dp(9f), dp(2.5f), dp(9f), dp(2.5f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(99f).toFloat()
                setColor(0x26f5f5f7)
            }
            visibility = GONE
        }
        val deltaLp = LayoutParams(-2, -2).apply {
            leftMargin = dp(9f)
        }
        primaryRow.addView(deltaBadge, deltaLp)

        speedBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(0xff101013.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setSingleLine(true)
            includeFontPadding = false
            setPadding(dp(8f), dp(2.5f), dp(8f), dp(2.5f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(99f).toFloat()
                setColor(0xfff5f5f7.toInt())
            }
            visibility = GONE
        }
        val speedLp = LayoutParams(-2, -2).apply {
            leftMargin = dp(6f)
        }
        primaryRow.addView(speedBadge, speedLp)

        addView(primaryRow, LayoutParams(-2, -2))

        detailLine = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xb8ebebf5.toInt())
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            includeFontPadding = false
            visibility = GONE
        }
        val dLp = LayoutParams(-2, -2).apply {
            topMargin = dp(4f)
        }
        addView(detailLine, dLp)

        elevation = dp(12f).toFloat()
        visibility = GONE
    }

    private fun dp(v: Float): Int {
        val d = resources?.displayMetrics?.density ?: 1f
        return max(1, (v * d).roundToInt())
    }

    private fun applySurface() {
        val fill = if (reducedTransparency) 0xf216161a.toInt() else 0xdc16161a.toInt()
        val stroke = if (reducedTransparency) 0x4affffff else 0x38ffffff
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(24f).toFloat()
            setColor(fill)
            setStroke(max(1, dp(1f)), stroke)
        }
        background = bg
    }

    fun setReducedTransparency(reducedTransparency: Boolean) {
        if (this.reducedTransparency != reducedTransparency) {
            this.reducedTransparency = reducedTransparency
            applySurface()
        }
    }

    /** Minimalist light cue used when seeking with modern TV controls collapsed: "快进 12:40". */
    fun showLightCue(direction: Int, targetMs: Int) {
        chevronView.setDirection(direction >= 0)
        chevronView.setActive(true)
        val cue = formatLightSeekCue(direction, targetMs)
        if (cue != lastTimeText) {
            lastTimeText = cue
            timeLine.text = cue
        }
        if (deltaBadge.visibility != GONE) deltaBadge.visibility = GONE
        if (speedBadge.visibility != GONE) speedBadge.visibility = GONE
        if (detailLine.visibility != GONE) detailLine.visibility = GONE
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
    }

    fun updatePreview(
        targetMs: Int,
        durationMs: Int,
        deltaMs: Int,
        direction: Int,
        speedSecPerSec: Int,
        accelerated: Boolean,
    ) {
        chevronView.setDirection(direction >= 0)
        chevronView.setActive(true)

        val nextTime = formatClock(targetMs)
        if (nextTime != lastTimeText) {
            lastTimeText = nextTime
            timeLine.text = nextTime
        }

        val nextDelta = formatCompactDelta(deltaMs)
        if (nextDelta != lastDeltaText) {
            lastDeltaText = nextDelta
            deltaBadge.text = nextDelta
        }
        if (deltaBadge.visibility != VISIBLE) deltaBadge.visibility = VISIBLE

        if (speedSecPerSec > 0) {
            val nextSpeed = if (accelerated) "${speedSecPerSec}×" else "${speedSecPerSec}s/s"
            if (nextSpeed != lastSpeedText) {
                lastSpeedText = nextSpeed
                speedBadge.text = nextSpeed
            }
            if (speedBadge.visibility != VISIBLE) speedBadge.visibility = VISIBLE
        } else if (speedBadge.visibility != GONE) {
            speedBadge.visibility = GONE
        }

        val nextDetail = "${formatClock(targetMs)} / ${formatClock(durationMs)} · 松开跳转"
        if (nextDetail != lastDetailText) {
            lastDetailText = nextDetail
            detailLine.text = nextDetail
        }
        if (detailLine.visibility != VISIBLE) detailLine.visibility = VISIBLE
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
    }

    fun currentCueText(): CharSequence = timeLine.text

    fun hide() {
        chevronView.setActive(false)
        if (visibility != GONE) {
            visibility = GONE
        }
    }

    override fun onDetachedFromWindow() {
        chevronView.setActive(false)
        super.onDetachedFromWindow()
    }

    /** Zero-allocation 3-chevron cascading directional wave (0.90s cycle, 0.16s stagger). */
    private class SeekChevronWaveView(context: Context) : View(context) {
        private val hostActivity: MainActivity? = context as? MainActivity
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xfff5f5f7.toInt()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()
        private var forward = true
        private var active = false
        private var loopRunning = false
        private var phase = 0f
        private val step = MotionLoop.Step { dt ->
            if (!canAnimate()) {
                loopRunning = false
                false
            } else {
                phase = (phase + min(dt, 0.05f) / 0.90f) % 1f
                invalidate()
                true
            }
        }

        fun setDirection(forward: Boolean) {
            if (this.forward != forward) {
                this.forward = forward
                invalidate()
            }
        }

        fun setActive(active: Boolean) {
            if (this.active == active) return
            this.active = active
            syncLoop()
        }

        private fun canAnimate(): Boolean =
            UiCompat.isAttached(this) &&
                visibility == VISIBLE &&
                isShown &&
                windowVisibility == VISIBLE &&
                active &&
                !(hostActivity != null && hostActivity.reduced)

        private fun syncLoop() {
            if (canAnimate()) {
                if (!loopRunning) {
                    loopRunning = true
                    MotionLoop.add(step)
                }
            } else if (loopRunning) {
                loopRunning = false
                MotionLoop.remove(step)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            syncLoop()
        }

        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            syncLoop()
        }

        override fun onDetachedFromWindow() {
            if (loopRunning) {
                loopRunning = false
                MotionLoop.remove(step)
            }
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val density = resources?.displayMetrics?.density ?: 1f
            val reduced = hostActivity != null && hostActivity.reduced
            val cy = h * 0.5f
            val halfH = min(h * 0.28f, 5.2f * density)
            val wingW = halfH * 0.72f
            val spacing = min(w * 0.28f, 7.6f * density)
            val baseX = w * 0.5f - spacing
            paint.strokeWidth = max(1.8f * density, 2.0f * density)

            for (i in 0 until 3) {
                val waveIndex = if (forward) i else (2 - i)
                val localPhase = (phase - waveIndex * 0.18f + 1f) % 1f
                val pulse =
                    if (reduced) {
                        0.72f + 0.14f * waveIndex
                    } else {
                        0.5f + 0.5f * sin((localPhase * 2.0 * PI - PI * 0.5).toDouble()).toFloat()
                    }
                val scale = if (reduced) 1f else 0.90f + 0.18f * pulse
                val alpha = ((0.26f + 0.74f * pulse) * 255f).roundToInt().coerceIn(0, 255)
                paint.alpha = alpha

                val cx = baseX + i * spacing
                val dy = halfH * scale
                val dx = wingW * scale
                path.rewind()
                if (forward) {
                    path.moveTo(cx - dx * 0.5f, cy - dy)
                    path.lineTo(cx + dx * 0.5f, cy)
                    path.lineTo(cx - dx * 0.5f, cy + dy)
                } else {
                    path.moveTo(cx + dx * 0.5f, cy - dy)
                    path.lineTo(cx - dx * 0.5f, cy)
                    path.lineTo(cx + dx * 0.5f, cy + dy)
                }
                canvas.drawPath(path, paint)
            }
        }
    }

    companion object {
        @JvmStatic
        fun formatClock(ms: Int): String {
            val totalSec = max(0, ms / 1000)
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }

        @JvmStatic
        fun formatSignedOffset(deltaMs: Int): String {
            val sign = if (deltaMs >= 0) "+" else "-"
            return sign + formatClock(abs(deltaMs))
        }

        @JvmStatic
        fun formatCompactDelta(deltaMs: Int): String {
            val sign = if (deltaMs >= 0) "+" else "-"
            val totalSec = max(0, abs(deltaMs) / 1000)
            return if (totalSec < 60) {
                "$sign${totalSec}s"
            } else {
                sign + formatClock(abs(deltaMs))
            }
        }

        @JvmStatic
        fun formatLightSeekCue(direction: Int, targetMs: Int): String =
            (if (direction >= 0) "快进 " else "快退 ") + formatClock(targetMs)
    }
}
