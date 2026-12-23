// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Apple TV+ style seek time needle (方案 2):
 * - Ultra-slim vertical light needle pinned directly to the timeline thumb X.
 * - Compact frosted-obsidian pill containing ONLY the tabular seek timecode.
 * - Zero frame decoding, zero bitmap allocation, zero elevation overhead (60fps on 32-bit TVs).
 */
internal class TvSeekTimeNeedle(
    private val host: MainActivity,
    private val timeline: SeekBar,
) : ViewTreeObserver.OnPreDrawListener {
    private val layer: FrameLayout = host.playbackLayer!!
    private val ui = Handler(Looper.getMainLooper())
    private val safe = Rect()
    private val visible = Rect()
    private val origin = IntArray(2)
    private val decorOrigin = IntArray(2)
    private val railLoc = IntArray(2)
    private val layerLoc = IntArray(2)
    private val fadeInterp = DecelerateInterpolator(1.6f)
    private val glideInterp = DecelerateInterpolator(1.4f)

    private var lightRail: SeekBar? = null
    private var lightTimeLeft: TextView? = null
    private var lightTimeRight: TextView? = null

    private var timePill: TextView? = null
    private var lightNeedle: View? = null

    private var active: Boolean = false
    private var shown: Boolean = false
    private var position: Int = 0
    private var duration: Int = 0

    private var lastPlacedPos: Int = -1
    private var lastPlacedDur: Int = -1
    private var lastPlacedRailLeft: Int = Int.MIN_VALUE
    private var lastPlacedRailTop: Int = Int.MIN_VALUE
    private var lastPlacedRailW: Int = -1
    private var lastPlacedNormalMode: Boolean = false

    private val delayedEndTask = Runnable { end() }

    fun update(positionMs: Int, durationMs: Int) {
        if (durationMs <= 0) {
            end()
            return
        }
        ui.removeCallbacks(delayedEndTask)
        this.duration = durationMs
        this.position = positionMs.coerceIn(0, durationMs)
        if (!active) {
            active = true
            layer.viewTreeObserver.addOnPreDrawListener(this)
        }
        if (timeline.max != duration) timeline.max = duration
        if (timeline.progress != this.position) timeline.progress = this.position

        ensureViews()
        timePill?.text = formatClock(this.position)
        place(force = false)
    }

    fun scheduleEnd(delayMs: Long) {
        ui.removeCallbacks(delayedEndTask)
        ui.postDelayed(delayedEndTask, maxOf(150L, delayMs))
    }

    fun end() {
        ui.removeCallbacks(delayedEndTask)
        if (!active && !shown) return
        active = false
        shown = false
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        resetPlacedCache()

        val pill = timePill
        val needle = lightNeedle
        if (host.reduced) {
            pill?.animate()?.cancel()
            pill?.visibility = View.INVISIBLE
            pill?.alpha = 0f
            needle?.animate()?.cancel()
            needle?.visibility = View.INVISIBLE
            needle?.alpha = 0f
        } else {
            pill?.animate()?.cancel()
            pill?.animate()
                ?.alpha(0f)
                ?.setDuration(150L)
                ?.setInterpolator(fadeInterp)
                ?.withEndAction { if (!active) pill.visibility = View.INVISIBLE }
                ?.start()
            needle?.animate()?.cancel()
            needle?.animate()
                ?.alpha(0f)
                ?.setDuration(150L)
                ?.setInterpolator(fadeInterp)
                ?.withEndAction { if (!active) needle.visibility = View.INVISIBLE }
                ?.start()
        }
        hideLightRail()
    }

    fun close() {
        ui.removeCallbacks(delayedEndTask)
        active = false
        shown = false
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        timePill?.let {
            it.animate().cancel()
            layer.removeView(it)
        }
        lightNeedle?.let {
            it.animate().cancel()
            layer.removeView(it)
        }
        lightRail?.let {
            it.animate().cancel()
            layer.removeView(it)
        }
        lightTimeLeft?.let {
            it.animate().cancel()
            layer.removeView(it)
        }
        lightTimeRight?.let {
            it.animate().cancel()
            layer.removeView(it)
        }
        timePill = null
        lightNeedle = null
        lightRail = null
        lightTimeLeft = null
        lightTimeRight = null
    }

    override fun onPreDraw(): Boolean {
        if (active) {
            place(force = false)
        }
        return true
    }

    private fun resetPlacedCache() {
        lastPlacedPos = -1
        lastPlacedDur = -1
        lastPlacedRailLeft = Int.MIN_VALUE
        lastPlacedRailTop = Int.MIN_VALUE
        lastPlacedRailW = -1
        lastPlacedNormalMode = false
    }

    private fun ensureViews() {
        if (timePill == null) {
            val pillBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = host.dp(999f).toFloat()
                setColor(0xeb0d0f15.toInt())
                setStroke(maxOf(1, host.dp(1f)), 0x38ffffff)
            }
            val pill = TextView(host).apply {
                tag = "tv-seek-time-pill"
                background = pillBg
                setTextColor(Color.WHITE)
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                includeFontPadding = false
                maxLines = 1
                gravity = Gravity.CENTER
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    fontFeatureSettings = "tnum"
                    elevation = 0f
                }
                val hPad = host.dp(12f)
                val vPad = host.dp(5f)
                setPadding(hPad, vPad, hPad, vPad)
                visibility = View.INVISIBLE
                alpha = 0f
                isClickable = false
                isFocusable = false
            }
            layer.addView(
                pill,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            timePill = pill
        }

        if (lightNeedle == null) {
            val needleBg = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xeeffffff.toInt(), 0xffffffff.toInt(), 0x38ffffff),
            ).apply {
                cornerRadius = host.dp(1f).toFloat()
            }
            val needleW = maxOf(2, host.dp(1.6f))
            val needleH = host.dp(15f)
            val needle = View(host).apply {
                tag = "tv-seek-time-needle"
                background = needleBg
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    elevation = 0f
                }
                visibility = View.INVISIBLE
                alpha = 0f
                isClickable = false
                isFocusable = false
            }
            layer.addView(needle, FrameLayout.LayoutParams(needleW, needleH))
            lightNeedle = needle
        }
    }

    private fun ensureLightRail() {
        if (lightRail == null) {
            val rail = SeekBar(host).apply {
                tag = "tv-seek-light-rail"
                isEnabled = false
                isFocusable = false
                isClickable = false
                splitTrack = false
                val hPad = host.dp(4f)
                setPadding(hPad, 0, hPad, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    elevation = 0f
                }
                visibility = View.INVISIBLE
                alpha = 0f
            }
            PlaybackControls.styleTvTimeline(host, rail, true)
            layer.addView(
                rail,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    host.dp(18f),
                ),
            )
            lightRail = rail
        }
        if (lightTimeLeft == null) {
            lightTimeLeft = TextView(host).apply {
                tag = "tv-seek-light-time-left"
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xebffffff.toInt())
                includeFontPadding = false
                maxLines = 1
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    fontFeatureSettings = "tnum"
                }
                setShadowLayer(4f, 0f, 1.5f, 0xdd000000.toInt())
                visibility = View.INVISIBLE
                alpha = 0f
            }
            layer.addView(
                lightTimeLeft,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        if (lightTimeRight == null) {
            lightTimeRight = TextView(host).apply {
                tag = "tv-seek-light-time-right"
                textSize = 11.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(0xb8ffffff.toInt())
                includeFontPadding = false
                maxLines = 1
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    fontFeatureSettings = "tnum"
                }
                setShadowLayer(4f, 0f, 1.5f, 0xdd000000.toInt())
                visibility = View.INVISIBLE
                alpha = 0f
            }
            layer.addView(
                lightTimeRight,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
    }

    private fun hideLightRail() {
        lightRail?.let {
            it.animate().cancel()
            it.visibility = View.INVISIBLE
            it.alpha = 0f
        }
        lightTimeLeft?.let {
            it.animate().cancel()
            it.visibility = View.INVISIBLE
            it.alpha = 0f
        }
        lightTimeRight?.let {
            it.animate().cancel()
            it.visibility = View.INVISIBLE
            it.alpha = 0f
        }
    }

    private fun safeBounds() {
        safe.set(
            layer.paddingLeft,
            layer.paddingTop,
            layer.width - layer.paddingRight,
            layer.height - layer.paddingBottom,
        )
        if (!layer.getLocalVisibleRect(visible) || !safe.intersect(visible)) {
            safe.setEmpty()
            return
        }
        val chrome = host.playerChrome
        val decor = host.window?.decorView
        if (chrome != null && decor != null) {
            val insets = chrome.windowInsets
            layer.getLocationInWindow(origin)
            decor.getLocationInWindow(decorOrigin)
            val x = decorOrigin[0] - origin[0]
            val y = decorOrigin[1] - origin[1]
            if (!safe.intersect(
                    x + insets.left,
                    y + insets.top,
                    x + decor.width - insets.right,
                    y + decor.height - insets.bottom,
                )
            ) {
                safe.setEmpty()
                return
            }
        }
        val margin = PlayerChrome.vp(host, 20f)
        if (safe.width() <= margin * 2 || safe.height() <= margin * 2) {
            safe.setEmpty()
            return
        }
        safe.inset(margin, margin)
    }

    private fun normalRailVisible(): Boolean {
        val chrome = host.playerChrome ?: return false
        if (!host.controlsVisible || chrome.progressOnlyMode || timeline.visibility != View.VISIBLE) {
            return false
        }
        var current: View? = timeline
        while (current != null && current !== layer) {
            if (current.visibility != View.VISIBLE || current.alpha < 0.05f) return false
            current = current.parent as? View
        }
        return current === layer && timeline.width > 0 && timeline.height > 0
    }

    private fun place(force: Boolean) {
        val pill = timePill ?: return
        val needle = lightNeedle ?: return
        if (!active || duration <= 0 || layer.width <= 0 || layer.height <= 0) return

        safeBounds()
        if (safe.isEmpty) return

        val normalMode = normalRailVisible()
        val railLeftPx: Int
        val railTopPx: Int
        val railWidthPx: Int
        val trackPadLeft: Int
        val trackPadRight: Int

        if (normalMode) {
            hideLightRail()
            timeline.getLocationInWindow(railLoc)
            layer.getLocationInWindow(layerLoc)
            railLeftPx = railLoc[0] - layerLoc[0]
            railTopPx = railLoc[1] - layerLoc[1]
            railWidthPx = timeline.width
            trackPadLeft = timeline.paddingLeft
            trackPadRight = timeline.paddingRight
        } else {
            ensureLightRail()
            val rail = lightRail!!
            val leftLabel = lightTimeLeft!!
            val rightLabel = lightTimeRight!!

            val railH = host.dp(18f)
            val railW = safe.width()
            railLeftPx = safe.left
            railTopPx = safe.bottom - railH - host.dp(22f)
            railWidthPx = railW
            trackPadLeft = rail.paddingLeft
            trackPadRight = rail.paddingRight

            val lp = rail.layoutParams
            if (lp.width != railW || lp.height != railH) {
                lp.width = railW
                lp.height = railH
                rail.layoutParams = lp
            }
            if (rail.max != duration) rail.max = duration
            if (rail.progress != position) rail.progress = position
            rail.x = railLeftPx.toFloat()
            rail.y = railTopPx.toFloat()
            if (rail.visibility != View.VISIBLE) {
                rail.visibility = View.VISIBLE
                rail.alpha = 1f
            }

            leftLabel.text = formatClock(position)
            rightLabel.text = "-${formatClock(maxOf(0, duration - position))}"
            leftLabel.measure(
                View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            rightLabel.measure(
                View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val labelY = (railTopPx + railH + host.dp(3f)).toFloat()
            leftLabel.x = railLeftPx.toFloat()
            leftLabel.y = labelY
            rightLabel.x = (railLeftPx + railW - rightLabel.measuredWidth).toFloat()
            rightLabel.y = labelY
            if (leftLabel.visibility != View.VISIBLE) {
                leftLabel.visibility = View.VISIBLE
                leftLabel.alpha = 1f
            }
            if (rightLabel.visibility != View.VISIBLE) {
                rightLabel.visibility = View.VISIBLE
                rightLabel.alpha = 1f
            }
        }

        if (!force &&
            shown &&
            position == lastPlacedPos &&
            duration == lastPlacedDur &&
            normalMode == lastPlacedNormalMode &&
            railLeftPx == lastPlacedRailLeft &&
            railTopPx == lastPlacedRailTop &&
            railWidthPx == lastPlacedRailW
        ) {
            return
        }

        pill.measure(
            View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val pillW = maxOf(pill.measuredWidth, host.dp(56f))
        val pillH = maxOf(pill.measuredHeight, host.dp(26f))
        val needleW = needle.layoutParams.width.coerceAtLeast(2)
        val needleH = needle.layoutParams.height.coerceAtLeast(host.dp(12f))

        val usableTrackW = maxOf(1, railWidthPx - trackPadLeft - trackPadRight)
        val fraction = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        val thumbCenterX = (railLeftPx + trackPadLeft + usableTrackW * fraction).roundToInt()

        // Vertical hairline needle stays dead-center on thumbCenterX;
        // Time pill clamps cleanly within safe.left..safe.right.
        val needleX = (thumbCenterX - needleW / 2f).coerceIn(safe.left.toFloat(), (safe.right - needleW).toFloat())
        val needleY = maxOf(safe.top.toFloat(), (railTopPx + host.dp(2f) - needleH).toFloat())

        val pillGap = host.dp(2f)
        val pillX = (thumbCenterX - pillW / 2f).coerceIn(safe.left.toFloat(), maxOf(safe.left, safe.right - pillW).toFloat())
        val pillY = maxOf(safe.top.toFloat(), needleY - pillGap - pillH)

        if (!shown || pill.visibility != View.VISIBLE) {
            pill.animate().cancel()
            needle.animate().cancel()
            pill.x = pillX
            pill.y = pillY
            needle.x = needleX
            needle.y = needleY
            pill.visibility = View.VISIBLE
            needle.visibility = View.VISIBLE
            if (host.reduced) {
                pill.alpha = 1f
                needle.alpha = 1f
            } else {
                pill.alpha = 0f
                needle.alpha = 0f
                pill.animate().alpha(1f).setDuration(110L).setInterpolator(fadeInterp).start()
                needle.animate().alpha(1f).setDuration(110L).setInterpolator(fadeInterp).start()
            }
            shown = true
        } else if (host.reduced || abs(needle.x - needleX) < 2f) {
            pill.animate().cancel()
            needle.animate().cancel()
            pill.x = pillX
            pill.y = pillY
            pill.alpha = 1f
            needle.x = needleX
            needle.y = needleY
            needle.alpha = 1f
        } else {
            pill.animate()
                .x(pillX)
                .y(pillY)
                .alpha(1f)
                .setDuration(65L)
                .setInterpolator(glideInterp)
                .start()
            needle.animate()
                .x(needleX)
                .y(needleY)
                .alpha(1f)
                .setDuration(65L)
                .setInterpolator(glideInterp)
                .start()
        }

        lastPlacedPos = position
        lastPlacedDur = duration
        lastPlacedRailLeft = railLeftPx
        lastPlacedRailTop = railTopPx
        lastPlacedRailW = railWidthPx
        lastPlacedNormalMode = normalMode
    }

    private fun formatClock(ms: Int): String {
        val totalSec = maxOf(0, ms / 1000)
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hours > 0) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", mins, secs)
        }
    }
}
