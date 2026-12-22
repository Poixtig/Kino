// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * High-contrast, zero-blur Android TV seek preview capsule consuming `SeekGesture` state
 * (player-hud-spec.md §3.2).
 *
 * Preserves `SeekGesture` and `InteractionProbe` assertions while presenting large, 10-foot
 * legible target timestamp, signed offset, and acceleration rate.
 */
class FastForwardScrubCapsule(context: Context) : LinearLayout(context) {
    private val timeLine: TextView
    private val detailLine: TextView
    private var reducedTransparency: Boolean = false
    private var lastTimeText: String = ""
    private var lastDetailText: String = ""

    init {
        tag = "player-tv-scrub-capsule"
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setPadding(dp(22f), dp(12f), dp(22f), dp(12f))
        applySurface()

        timeLine = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(0xfff5f5f7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            setSingleLine(true)
            includeFontPadding = false
            if (Build.VERSION.SDK_INT > 23) {
                setShadowLayer(dp(4f).toFloat(), 0f, dp(1.5f).toFloat(), 0xcc000000.toInt())
            }
        }
        addView(timeLine, LayoutParams(-2, -2))

        detailLine = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(0xffd1d1d6.toInt())
            if (android.os.Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setSingleLine(true)
            includeFontPadding = false
            if (Build.VERSION.SDK_INT > 23) {
                setShadowLayer(dp(3f).toFloat(), 0f, dp(1f).toFloat(), 0xcc000000.toInt())
            }
        }
        val dLp = LayoutParams(-2, -2)
        dLp.topMargin = dp(4f)
        addView(detailLine, dLp)

        elevation = dp(12f).toFloat()
        visibility = GONE
    }

    private fun dp(v: Float): Int {
        val d = resources?.displayMetrics?.density ?: 1f
        return max(1, (v * d).roundToInt())
    }

    private fun applySurface() {
        val fill = if (reducedTransparency) 0xf0141418.toInt() else 0xd6141418.toInt()
        val stroke = if (reducedTransparency) 0x48ffffff else 0x36ffffff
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
        val cue = formatLightSeekCue(direction, targetMs)
        if (cue != lastTimeText) {
            lastTimeText = cue
            timeLine.text = cue
        }
        if (detailLine.visibility != GONE) {
            detailLine.visibility = GONE
        }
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
        val nextTime = "${formatClock(targetMs)} / ${formatClock(durationMs)}"
        val dir = if (direction >= 0) "快进 " else "快退 "
        val speedPart = if (speedSecPerSec > 0) {
            "${if (accelerated) " · 加速 " else " · "}$speedSecPerSec 秒/秒"
        } else {
            " · 松开跳转"
        }
        val nextDetail = dir + formatSignedOffset(deltaMs) + speedPart
        if (nextTime != lastTimeText) {
            lastTimeText = nextTime
            timeLine.text = nextTime
        }
        if (nextDetail != lastDetailText) {
            lastDetailText = nextDetail
            detailLine.text = nextDetail
        }
        if (detailLine.visibility != VISIBLE) {
            detailLine.visibility = VISIBLE
        }
        if (visibility != VISIBLE) {
            visibility = VISIBLE
        }
    }

    fun currentCueText(): CharSequence = timeLine.text

    fun hide() {
        if (visibility != GONE) {
            visibility = GONE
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
        fun formatLightSeekCue(direction: Int, targetMs: Int): String =
            (if (direction >= 0) "快进 " else "快退 ") + formatClock(targetMs)
    }
}
