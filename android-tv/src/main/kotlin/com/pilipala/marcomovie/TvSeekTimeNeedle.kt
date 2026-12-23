// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Apple TV+ style seek time needle:
 * - Ultra-slim vertical light needle pinned directly to the timeline thumb X.
 * - Compact frosted-obsidian pill containing ONLY the tabular seek timecode.
 * - Synchronized fade-in / fade-out across needle, pill, and fullscreen light rail
 *   (no floating orphan needle when the rail dismisses, no 0-alpha flash on re-tap).
 * - Lock-step zero-lag horizontal tracking during continuous key-repeat, with a short
 *   55ms glide only on discrete single-tap jumps.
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
    private var lastUpdateUptimeMs: Long = 0L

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
        val now = SystemClock.uptimeMillis()
        val rapidRepeat = shown && lastUpdateUptimeMs > 0L && (now - lastUpdateUptimeMs) < 180L
        lastUpdateUptimeMs = now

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
        place(force = false, rapidRepeat = rapidRepeat)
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
        lastUpdateUptimeMs = 0L
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        resetPlacedCache()

        // Fade ALL active seek elements together so the bottom light rail never vanishes
        // before the needle/pill above it.
        fadeOutView(timePill)
        fadeOutView(lightNeedle)
        fadeOutView(lightRail)
        fadeOutView(lightTimeLeft)
        fadeOutView(lightTimeRight)
    }

    fun close() {
        ui.removeCallbacks(delayedEndTask)
        active = false
        shown = false
        lastUpdateUptimeMs = 0L
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        removeViewSafe(timePill)
        removeViewSafe(lightNeedle)
        removeViewSafe(lightRail)
        removeViewSafe(lightTimeLeft)
        removeViewSafe(lightTimeRight)
        timePill = null
        lightNeedle = null
        lightRail = null
        lightTimeLeft = null
        lightTimeRight = null
    }

    override fun onPreDraw(): Boolean {
        if (active) {
            place(force = false, rapidRepeat = true)
        }
        return true
    }

    private fun removeViewSafe(v: View?) {
        if (v == null) return
        v.animate().cancel()
        layer.removeView(v)
    }

    private fun fadeOutView(v: View?) {
        if (v == null) return
        v.animate().cancel()
        if (v.visibility != View.VISIBLE || v.alpha <= 0.01f || host.reduced) {
            v.visibility = View.INVISIBLE
            v.alpha = 0f
            return
        }
        v.animate()
            .alpha(0f)
            .setDuration(150L)
            .setInterpolator(fadeInterp)
            .withEndAction {
                if (!active) {
                    v.visibility = View.INVISIBLE
                }
            }
            .start()
    }

    private fun fadeInView(v: View) {
        v.animate().cancel()
        val alreadyVisible = v.visibility == View.VISIBLE && v.alpha > 0.02f
        if (v.visibility != View.VISIBLE) {
            v.visibility = View.VISIBLE
            if (!alreadyVisible) v.alpha = 0f
        }
        if (host.reduced) {
            v.alpha = 1f
        } else if (v.alpha < 0.99f) {
            val remainingMs = ((1f - v.alpha) * 110L).toLong().coerceIn(35L, 110L)
            v.animate()
                .alpha(1f)
                .setDuration(remainingMs)
                .setInterpolator(fadeInterp)
                .start()
        }
    }

    private fun hideLightRailImmediate() {
        listOf(lightRail, lightTimeLeft, lightTimeRight).forEach { v ->
            if (v != null) {
                v.animate().cancel()
                v.visibility = View.INVISIBLE
                v.alpha = 0f
            }
        }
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

    private fun place(force: Boolean, rapidRepeat: Boolean) {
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
            hideLightRailImmediate()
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

            if (!shown || rail.visibility != View.VISIBLE || rail.alpha < 0.99f) {
                fadeInView(rail)
                fadeInView(leftLabel)
                fadeInView(rightLabel)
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

        // Always set Y directly so vertical layout never drifts or collides with X/alpha animators.
        pill.y = pillY
        needle.y = needleY

        val modeSwitched = shown && normalMode != lastPlacedNormalMode
        if (!shown || pill.visibility != View.VISIBLE) {
            // First appearance or resuming mid-fadeout: snap X directly and fade in smoothly from current alpha.
            pill.x = pillX
            needle.x = needleX
            fadeInView(pill)
            fadeInView(needle)
            shown = true
        } else if (host.reduced || rapidRepeat || modeSwitched || abs(needle.x - needleX) < 3f) {
            // Continuous key-repeat or tiny step: stay pixel-locked to the SeekBar thumb with zero lag.
            pill.animate().cancel()
            needle.animate().cancel()
            pill.x = pillX
            needle.x = needleX
            pill.alpha = 1f
            needle.alpha = 1f
        } else {
            // Discrete single-tap jump: crisp 55ms horizontal glide.
            pill.alpha = 1f
            needle.alpha = 1f
            pill.animate()
                .x(pillX)
                .setDuration(55L)
                .setInterpolator(glideInterp)
                .start()
            needle.animate()
                .x(needleX)
                .setDuration(55L)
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
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }
}
