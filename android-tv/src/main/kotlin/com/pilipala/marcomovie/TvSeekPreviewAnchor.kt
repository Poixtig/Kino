// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Unified Scheme A seek preview anchor & floating 16:9 preview box.
 * Keeps the exact same preview card anchored above the painted thumb across both
 * direct-key seeking (slim lightRail) and expanded progress-bar seeking (timeline).
 */
internal class TvSeekPreviewAnchor(
    private val host: MainActivity,
    private val timeline: SeekBar,
) : ViewTreeObserver.OnPreDrawListener {
    private val layer: FrameLayout = host.playbackLayer!!
    private val ui = Handler(Looper.getMainLooper())
    private val safe = Rect()
    private val visible = Rect()
    private val thumb = RectF()
    private val origin = IntArray(2)
    private val decorOrigin = IntArray(2)
    private var lightRail: SeekBar? = null
    private var lightTimeLeft: TextView? = null
    private var lightTimeRight: TextView? = null
    private var legacyPicture: LinearLayout? = null
    private var unifiedCard: LinearLayout? = null
    private var unifiedFrameBox: FrameLayout? = null
    private var unifiedImage: ImageView? = null
    private var unifiedSpeedBadge: TextView? = null
    private var unifiedDirectionLabel: TextView? = null
    private var unifiedDeltaLabel: TextView? = null
    private var unifiedTimeLabel: TextView? = null
    private var placement: String = "inactive"
    private var active: Boolean = false
    private var position: Int = 0
    private var duration: Int = 0
    private var deltaMs: Int = 0
    private var speedMultiplier: Int = 1
    private val delayedEndTask = Runnable { end() }

    fun update(position: Int, duration: Int) {
        update(position, duration, deltaMs, speedMultiplier)
    }

    fun update(position: Int, duration: Int, deltaMs: Int, speedMultiplier: Int) {
        if (duration <= 0) return
        ui.removeCallbacks(delayedEndTask)
        this.position = position.coerceIn(0, duration)
        this.duration = duration
        this.deltaMs = deltaMs
        this.speedMultiplier = speedMultiplier.coerceAtLeast(1)
        ensureUnifiedCard()
        if (unifiedCard?.visibility == View.GONE) {
            unifiedCard?.visibility = View.INVISIBLE
            unifiedCard?.requestLayout()
        }
        syncUnifiedCardText()
        if (!active) {
            active = true
            layer.viewTreeObserver.addOnPreDrawListener(this)
        }
        if (timeline.max != duration) timeline.max = duration
        if (timeline.progress != this.position) timeline.progress = this.position
        place()
    }

    fun updatePreviewBitmap(frame: Bitmap?) {
        ensureUnifiedCard()
        unifiedImage?.setImageBitmap(frame)
        if (active) place()
    }

    fun clearPreviewBitmap() {
        unifiedImage?.setImageDrawable(null)
    }

    fun preparePicture(panel: LinearLayout) {
        legacyPicture = panel
        panel.visibility = View.GONE
        ensureUnifiedCard()
        if (active) place()
    }

    fun showPicture(panel: LinearLayout): String {
        legacyPicture = panel
        panel.visibility = View.GONE
        ensureUnifiedCard()
        if (active) place()
        return placement
    }

    fun clearPicture() {
        legacyPicture?.visibility = View.GONE
        if (!active) legacyPicture = null
        clearPreviewBitmap()
    }

    fun scheduleEnd(delayMs: Long) {
        ui.removeCallbacks(delayedEndTask)
        ui.postDelayed(delayedEndTask, delayMs.coerceAtLeast(200L))
    }

    override fun onPreDraw(): Boolean {
        place()
        return true
    }

    private fun ensureUnifiedCard() {
        if (unifiedCard != null) return
        val ctx = layer.context
        val cardWidth = PlayerChrome.vp(host, 196f)
        val frameHeight = cardWidth * 9 / 16
        val cornerPx = PlayerChrome.vp(host, 12f).toFloat()

        val card = LinearLayout(ctx).apply {
            tag = "tv-seek-unified-preview"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.INVISIBLE
        }

        val frameBox = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                setColor(0xE8101014.toInt())
                cornerRadius = cornerPx
                setStroke(maxOf(1, host.dp(1f)), 0x52F5F5F7)
            }
            clipToOutline = true
        }

        val iv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFF0E0E12.toInt())
        }
        frameBox.addView(iv, FrameLayout.LayoutParams(-1, -1))

        val speedBadge = TextView(ctx).apply {
            textSize = 10.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            setPadding(host.dp(6f), host.dp(2f), host.dp(6f), host.dp(2f))
            background = GradientDrawable().apply {
                setColor(0xB3000000.toInt())
                cornerRadius = host.dp(5f).toFloat()
                setStroke(maxOf(1, host.dp(0.75f)), 0x45FFFFFF)
            }
            visibility = View.GONE
        }
        val speedLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = host.dp(6f)
            rightMargin = host.dp(6f)
        }
        frameBox.addView(speedBadge, speedLp)

        val bottomScrim = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(host.dp(9f), host.dp(12f), host.dp(9f), host.dp(6f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0x99000000.toInt(), 0xDE000000.toInt()),
            )
        }

        val dirLabel = TextView(ctx).apply {
            textSize = 10.5f
            setTextColor(0xE0E5E5EA.toInt())
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        bottomScrim.addView(dirLabel, LinearLayout.LayoutParams(0, -2, 1f))

        val dLabel = TextView(ctx).apply {
            textSize = 11f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.END
        }
        bottomScrim.addView(dLabel, LinearLayout.LayoutParams(-2, -2))

        frameBox.addView(bottomScrim, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        card.addView(frameBox, LinearLayout.LayoutParams(-1, frameHeight))

        val timeLabel = TextView(ctx).apply {
            textSize = 12.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.CENTER
            setPadding(0, host.dp(5f), 0, 0)
            UiCompat.setShadowLayer(this, host.dp(4f).toFloat(), 0f, host.dp(1.5f).toFloat(), 0xE6000000.toInt())
        }
        card.addView(timeLabel, LinearLayout.LayoutParams(-2, -2))

        layer.addView(card, FrameLayout.LayoutParams(cardWidth, -2, Gravity.TOP or Gravity.LEFT))
        unifiedCard = card
        unifiedFrameBox = frameBox
        unifiedImage = iv
        unifiedSpeedBadge = speedBadge
        unifiedDirectionLabel = dirLabel
        unifiedDeltaLabel = dLabel
        unifiedTimeLabel = timeLabel
    }

    private fun syncUnifiedCardText() {
        unifiedTimeLabel?.text = PlaybackController.formatTime(position)
        val deltaText = formatSeekDelta(deltaMs)
        unifiedDeltaLabel?.text = deltaText
        unifiedDirectionLabel?.text =
            when {
                deltaMs > 0 -> "快进"
                deltaMs < 0 -> "快退"
                else -> "定位"
            }
        unifiedSpeedBadge?.let { badge ->
            if (speedMultiplier > 1) {
                badge.text = "${speedMultiplier}×"
                badge.visibility = View.VISIBLE
            } else {
                badge.visibility = View.GONE
            }
        }
    }

    private fun formatSeekDelta(ms: Int): String {
        val totalSec = abs(ms) / 1000
        if (totalSec <= 0) return ""
        val sign = if (ms >= 0) "+" else "-"
        if (totalSec < 60) return "${sign}${totalSec}s"
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(java.util.Locale.US, "%s%d分%02d秒", sign, mins, secs)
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
        val margin = PlayerChrome.vp(host, 18f)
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

    private fun ensureLightTimeViews() {
        if (lightTimeLeft == null) {
            lightTimeLeft = TextView(host).apply {
                tag = "tv-seek-light-time-left"
                textSize = 11.5f
                setTextColor(0xFFF5F5F7.toInt())
                typeface = Typeface.DEFAULT_BOLD
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                setSingleLine(true)
                UiCompat.setShadowLayer(this, host.dp(4f).toFloat(), 0f, host.dp(1.5f).toFloat(), 0xE6000000.toInt())
                visibility = View.GONE
            }
            layer.addView(lightTimeLeft, FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP))
        }
        if (lightTimeRight == null) {
            lightTimeRight = TextView(host).apply {
                tag = "tv-seek-light-time-right"
                textSize = 11.5f
                setTextColor(0xCCF5F5F7.toInt())
                fontFeatureSettings = "tnum"
                includeFontPadding = false
                setSingleLine(true)
                UiCompat.setShadowLayer(this, host.dp(4f).toFloat(), 0f, host.dp(1.5f).toFloat(), 0xE6000000.toInt())
                visibility = View.GONE
            }
            layer.addView(lightTimeRight, FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP))
        }
    }

    private fun hideLightRail() {
        lightRail?.visibility = View.GONE
        lightTimeLeft?.visibility = View.GONE
        lightTimeRight?.visibility = View.GONE
    }

    private fun lightRail(): SeekBar {
        host.playerChrome?.slimProgressBar?.setActiveVisible(false)
        ensureLightTimeViews()
        val rail =
            lightRail
                ?: object : SeekBar(host) {
                    override fun onTouchEvent(event: MotionEvent): Boolean = false
                }.apply {
                    tag = "tv-seek-preview-rail"
                    isFocusable = false
                    isClickable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setBackgroundColor(Color.TRANSPARENT)
                    PlaybackControls.styleTvTimeline(host, this, true)
                    layer.addView(this, FrameLayout.LayoutParams(1, 1, Gravity.LEFT or Gravity.TOP))
                    lightRail = this
                }
        val width = minOf(safe.width(), PlayerChrome.vp(host, 880f))
        val height = PlayerChrome.vp(host, 18f)
        val lp = rail.layoutParams as FrameLayout.LayoutParams
        if (lp.width != width || lp.height != height) {
            lp.width = width
            lp.height = height
            rail.layoutParams = lp
        }
        val railLeft = safe.centerX() - width / 2f
        val railTop = (safe.bottom - height - PlayerChrome.vp(host, 24f)).toFloat()
        rail.x = railLeft
        rail.y = railTop
        if (rail.max != duration) rail.max = duration
        if (rail.progress != position) rail.progress = position
        rail.visibility = View.VISIBLE

        val timeY = railTop + height + PlayerChrome.vp(host, 3f)
        lightTimeLeft?.let { leftTv ->
            leftTv.text = PlaybackController.formatTime(position)
            leftTv.x = railLeft
            leftTv.y = timeY
            leftTv.visibility = View.VISIBLE
        }
        lightTimeRight?.let { rightTv ->
            val durStr = PlaybackController.formatTime(duration)
            if (!durStr.contentEquals(rightTv.text)) rightTv.text = durStr
            if (rightTv.width == 0) {
                rightTv.measure(
                    View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
            }
            val rw = if (rightTv.width > 0) rightTv.width else rightTv.measuredWidth
            rightTv.x = (railLeft + width - rw).coerceAtLeast(railLeft)
            rightTv.y = timeY
            rightTv.visibility = View.VISIBLE
        }
        return rail
    }

    private fun place() {
        if (!active) {
            placement = "inactive"
            return
        }
        safeBounds()
        if (safe.isEmpty) {
            placement = "no_safe_area"
            unifiedCard?.visibility = View.INVISIBLE
            hideLightRail()
            return
        }
        val rail =
            if (normalRailVisible()) {
                hideLightRail()
                timeline
            } else {
                lightRail()
            }
        val panel = unifiedCard ?: return
        val knob = rail.thumb
        if (knob == null || rail.width <= 0 || knob.bounds.isEmpty) {
            placement = "no_thumb"
            panel.visibility = View.INVISIBLE
            return
        }
        thumb.set(knob.bounds)
        thumb.offset((rail.paddingLeft - rail.thumbOffset).toFloat(), rail.paddingTop.toFloat())
        var child: View = rail
        while (child !== layer) {
            val container = child.parent as? View
            if (container == null) {
                placement = "rail_detached"
                panel.visibility = View.INVISIBLE
                return
            }
            child.matrix.mapRect(thumb)
            thumb.offset(
                (child.left - container.scrollX).toFloat(),
                (child.top - container.scrollY).toFloat(),
            )
            child = container
        }
        val gap = PlayerChrome.vp(host, 8f)
        val nodeTop = floor(thumb.top.toDouble()).toInt()
        val frameBox = unifiedFrameBox ?: return
        val timeLabel = unifiedTimeLabel ?: return
        if (timeLabel.measuredHeight == 0) {
            timeLabel.measure(
                View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
        }
        val width =
            TvSeekPreviewGeometry.width(
                PlayerChrome.vp(host, 196f),
                safe.width(),
                safe.top,
                nodeTop,
                gap,
                timeLabel.measuredHeight,
            )
        if (width <= 1) {
            placement = "no_space"
            panel.visibility = View.INVISIBLE
            return
        }
        val imageHeight = width * 9 / 16
        val frameParams = frameBox.layoutParams
        if (frameParams.height != imageHeight) {
            frameParams.height = imageHeight
            frameBox.layoutParams = frameParams
        }
        val params = panel.layoutParams
        if (params.width != width) {
            params.width = width
            panel.layoutParams = params
        }
        val top = nodeTop - gap - panel.height
        if (panel.width != width || frameBox.height != imageHeight || top < safe.top) {
            placement = "await_layout"
            panel.visibility = View.INVISIBLE
            return
        }
        panel.x =
            TvSeekPreviewGeometry.left(thumb.centerX().roundToInt(), width, safe.left, safe.right)
                .toFloat()
        panel.y = top.toFloat()
        panel.visibility = View.VISIBLE
        placement = "placed"
    }

    fun end() {
        ui.removeCallbacks(delayedEndTask)
        if (active && layer.viewTreeObserver.isAlive) {
            layer.viewTreeObserver.removeOnPreDrawListener(this)
        }
        active = false
        clearPicture()
        unifiedCard?.visibility = View.GONE
        hideLightRail()
    }

    fun close() {
        end()
        unifiedCard?.let { layer.removeView(it) }
        unifiedCard = null
        unifiedFrameBox = null
        unifiedImage = null
        unifiedSpeedBadge = null
        unifiedDirectionLabel = null
        unifiedDeltaLabel = null
        unifiedTimeLabel = null
        lightRail?.let { layer.removeView(it) }
        lightRail = null
        lightTimeLeft?.let { layer.removeView(it) }
        lightTimeLeft = null
        lightTimeRight?.let { layer.removeView(it) }
        lightTimeRight = null
    }
}
