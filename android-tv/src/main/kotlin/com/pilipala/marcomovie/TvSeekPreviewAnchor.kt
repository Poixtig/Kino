// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Unified Scheme A seek preview anchor & floating 16:9 cinema preview box
 * (inspired by Jellybeam Glide Seek + PreviewSeekBar):
 * - Crisp 240x135dp 16:9 obsidian glass frame with 1.25dp luminous hairline border.
 * - Dual-layer ImageView crossfade (110ms) between decoded video keyframes — zero flash.
 * - Sleek native 60fps shimmer skeleton + centered tabular timecode/direction when a real frame
 *   is decoding or unavailable (never shows a fake static movie poster).
 * - Smooth horizontal glide X interpolation + onPreDraw() placement cache for 32-bit TV.
 */
internal class TvSeekPreviewAnchor(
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

    private var unifiedCard: LinearLayout? = null
    private var unifiedFrameBox: FrameLayout? = null
    private var shimmerView: SeekShimmerView? = null
    private var prevFrameView: ImageView? = null
    private var currFrameView: ImageView? = null
    private var currentBitmap: Bitmap? = null
    private var skeletonOverlay: LinearLayout? = null
    private var skeletonTimeLabel: TextView? = null
    private var skeletonDeltaLabel: TextView? = null
    private var unifiedSpeedBadge: TextView? = null
    private var bottomScrim: LinearLayout? = null
    private var unifiedDirectionLabel: TextView? = null
    private var unifiedDeltaLabel: TextView? = null
    private var unifiedTimeLabel: TextView? = null

    private var hasRealFrame: Boolean = false
    private var placement: String = "inactive"
    private var active: Boolean = false
    private var cardShown: Boolean = false
    private var position: Int = 0
    private var duration: Int = 0
    private var deltaMs: Int = 0
    private var speedMultiplier: Int = 1

    private var lastPlacedPos: Int = -1
    private var lastPlacedDur: Int = -1
    private var lastPlacedRailLeft: Int = Int.MIN_VALUE
    private var lastPlacedRailTop: Int = Int.MIN_VALUE
    private var lastPlacedRailW: Int = -1
    private var lastPlacedNormalMode: Boolean = false
    private var lastPlacedCardW: Int = -1
    private var lastPlacedCardH: Int = -1

    private val delayedEndTask = Runnable { end() }

    /** Zero-allocation 60fps subtle diagonal shimmer inside the 16:9 frame while decoding. */
    private class SeekShimmerView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val matrix = Matrix()
        private var gradient: LinearGradient? = null
        private var phase = 0f
        private var active = false
        private var running = false
        private val step = MotionLoop.Step { dt ->
            if (!active || visibility != VISIBLE || !UiCompat.isAttached(this)) {
                running = false
                false
            } else {
                phase = (phase + min(dt, 0.05f) / 1.35f) % 1f
                invalidate()
                true
            }
        }

        fun setShimmerActive(on: Boolean) {
            if (active == on) return
            active = on
            visibility = if (on) VISIBLE else GONE
            sync()
        }

        private fun sync() {
            val shouldRun = active && visibility == VISIBLE && UiCompat.isAttached(this)
            if (shouldRun && !running) {
                running = true
                MotionLoop.add(step)
            } else if (!shouldRun && running) {
                running = false
                MotionLoop.remove(step)
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            if (w > 0 && h > 0) {
                val band = max(60f, w * 0.55f)
                gradient = LinearGradient(
                    0f,
                    0f,
                    band,
                    h * 0.25f,
                    intArrayOf(0x00FFFFFF, 0x16FFFFFF, 0x26FFFFFF, 0x16FFFFFF, 0x00FFFFFF),
                    floatArrayOf(0f, 0.35f, 0.50f, 0.65f, 1f),
                    Shader.TileMode.CLAMP,
                )
                paint.shader = gradient
            }
        }

        override fun onDraw(canvas: Canvas) {
            val grad = gradient ?: return
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val offset = -w * 0.6f + w * 2.2f * phase
            matrix.setTranslate(offset, 0f)
            grad.setLocalMatrix(matrix)
            canvas.drawRect(0f, 0f, w, h, paint)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            sync()
        }

        override fun onDetachedFromWindow() {
            if (running) {
                running = false
                MotionLoop.remove(step)
            }
            super.onDetachedFromWindow()
        }
    }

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
        syncUnifiedCardText()
        if (!active) {
            active = true
            invalidatePlacementCache()
            layer.viewTreeObserver.addOnPreDrawListener(this)
        }
        if (timeline.max != duration) timeline.max = duration
        if (timeline.progress != this.position) timeline.progress = this.position
        place()
    }

    fun setFrameLoading(loading: Boolean) {
        if (!hasRealFrame && !host.reduced) {
            shimmerView?.setShimmerActive(loading)
        }
    }

    fun updatePreviewBitmap(frame: Bitmap?) {
        ensureUnifiedCard()
        if (frame != null && !frame.isRecycled) {
            val prev = currentBitmap
            currentBitmap = frame
            val wasShowing = hasRealFrame
            hasRealFrame = true
            shimmerView?.setShimmerActive(false)
            skeletonOverlay?.visibility = View.GONE
            bottomScrim?.visibility = View.VISIBLE
            unifiedTimeLabel?.visibility = View.VISIBLE
            invalidatePlacementCache()

            val currIv = currFrameView
            val prevIv = prevFrameView
            if (currIv != null && prevIv != null) {
                if (wasShowing && prev != null && !prev.isRecycled && prev !== frame && !host.reduced) {
                    prevIv.setImageBitmap(prev)
                    prevIv.visibility = View.VISIBLE
                    currIv.animate().cancel()
                    currIv.alpha = 0f
                    currIv.setImageBitmap(frame)
                    currIv.visibility = View.VISIBLE
                    currIv.animate()
                        .alpha(1f)
                        .setDuration(110L)
                        .setInterpolator(fadeInterp)
                        .start()
                } else {
                    prevIv.visibility = View.INVISIBLE
                    currIv.animate().cancel()
                    currIv.alpha = 1f
                    currIv.setImageBitmap(frame)
                    currIv.visibility = View.VISIBLE
                }
            }
        } else {
            clearPreviewBitmap()
        }
        if (active) place()
    }

    fun clearPreviewBitmap() {
        hasRealFrame = false
        currentBitmap = null
        prevFrameView?.setImageDrawable(null)
        prevFrameView?.visibility = View.INVISIBLE
        currFrameView?.animate()?.cancel()
        currFrameView?.setImageDrawable(null)
        currFrameView?.visibility = View.INVISIBLE
        skeletonOverlay?.visibility = View.VISIBLE
        bottomScrim?.visibility = View.GONE
        unifiedTimeLabel?.visibility = View.GONE
        shimmerView?.setShimmerActive(false)
        invalidatePlacementCache()
    }

    fun preparePicture(panel: LinearLayout) {
        panel.visibility = View.GONE
        ensureUnifiedCard()
        if (active) place()
    }

    fun showPicture(panel: LinearLayout): String {
        panel.visibility = View.GONE
        ensureUnifiedCard()
        if (active) place()
        return placement
    }

    fun clearPicture() {
        clearPreviewBitmap()
    }

    fun scheduleEnd(delayMs: Long) {
        ui.removeCallbacks(delayedEndTask)
        ui.postDelayed(delayedEndTask, delayMs.coerceAtLeast(200L))
    }

    override fun onPreDraw(): Boolean {
        if (active) place()
        return true
    }

    private fun invalidatePlacementCache() {
        lastPlacedPos = -1
        lastPlacedDur = -1
        lastPlacedRailLeft = Int.MIN_VALUE
        lastPlacedRailTop = Int.MIN_VALUE
        lastPlacedRailW = -1
        lastPlacedCardW = -1
        lastPlacedCardH = -1
    }

    private fun ensureUnifiedCard() {
        if (unifiedCard != null) return
        val ctx = layer.context
        val cardWidth = PlayerChrome.vp(host, if (host.isTvDevice()) 240f else 184f)
        val frameHeight = cardWidth * 9 / 16
        val cornerPx = PlayerChrome.vp(host, 14f).toFloat()

        val card = LinearLayout(ctx).apply {
            tag = "tv-seek-unified-preview"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
            alpha = 0f
        }

        val frameBox = FrameLayout(ctx).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xF01C1D24.toInt(), 0xF2101116.toInt()),
            ).apply {
                cornerRadius = cornerPx
                setStroke(maxOf(1, host.dp(1.25f)), 0x66FFFFFF)
            }
            clipToOutline = true
        }

        val shimmer = SeekShimmerView(ctx).apply {
            visibility = View.GONE
        }
        frameBox.addView(shimmer, FrameLayout.LayoutParams(-1, -1))

        val prevIv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.INVISIBLE
        }
        frameBox.addView(prevIv, FrameLayout.LayoutParams(-1, -1))

        val currIv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.INVISIBLE
        }
        frameBox.addView(currIv, FrameLayout.LayoutParams(-1, -1))

        // Clean centered cinema timecode skeleton when real video frame is loading/unavailable
        val skel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.VISIBLE
        }
        val skelTime = TextView(ctx).apply {
            textSize = if (host.isTvDevice()) 19f else 16f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.CENTER
        }
        skel.addView(skelTime, LinearLayout.LayoutParams(-2, -2))

        val skelDelta = TextView(ctx).apply {
            textSize = if (host.isTvDevice()) 12f else 11f
            setTextColor(0xB8E5E5EA.toInt())
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.CENTER
        }
        val skelDeltaLp = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = host.dp(5f)
        }
        skel.addView(skelDelta, skelDeltaLp)
        frameBox.addView(skel, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        val speedBadge = TextView(ctx).apply {
            textSize = 10.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            setPadding(host.dp(7f), host.dp(2.5f), host.dp(7f), host.dp(2.5f))
            background = GradientDrawable().apply {
                setColor(0xC4000000.toInt())
                cornerRadius = host.dp(6f).toFloat()
                setStroke(maxOf(1, host.dp(0.75f)), 0x4DFFFFFF)
            }
            visibility = View.GONE
        }
        val speedLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = host.dp(7f)
            rightMargin = host.dp(7f)
        }
        frameBox.addView(speedBadge, speedLp)

        val scrim = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(host.dp(10f), host.dp(16f), host.dp(10f), host.dp(7f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0x99000000.toInt(), 0xE6000000.toInt()),
            )
            visibility = View.GONE
        }

        val dirLabel = TextView(ctx).apply {
            textSize = 11f
            setTextColor(0xE6E5E5EA.toInt())
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        scrim.addView(dirLabel, LinearLayout.LayoutParams(0, -2, 1f))

        val dLabel = TextView(ctx).apply {
            textSize = 11.5f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.END
        }
        scrim.addView(dLabel, LinearLayout.LayoutParams(-2, -2))

        frameBox.addView(scrim, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        card.addView(frameBox, LinearLayout.LayoutParams(-1, frameHeight))

        val timeLabel = TextView(ctx).apply {
            textSize = 13f
            setTextColor(0xFFF5F5F7.toInt())
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            gravity = Gravity.CENTER
            setPadding(0, host.dp(6f), 0, 0)
            UiCompat.setShadowLayer(this, host.dp(4f).toFloat(), 0f, host.dp(1.5f).toFloat(), 0xE6000000.toInt())
            visibility = View.GONE
        }
        card.addView(timeLabel, LinearLayout.LayoutParams(-2, -2))

        layer.addView(card, FrameLayout.LayoutParams(cardWidth, -2, Gravity.TOP or Gravity.LEFT))
        unifiedCard = card
        unifiedFrameBox = frameBox
        shimmerView = shimmer
        prevFrameView = prevIv
        currFrameView = currIv
        skeletonOverlay = skel
        skeletonTimeLabel = skelTime
        skeletonDeltaLabel = skelDelta
        unifiedSpeedBadge = speedBadge
        bottomScrim = scrim
        unifiedDirectionLabel = dirLabel
        unifiedDeltaLabel = dLabel
        unifiedTimeLabel = timeLabel
    }

    private fun syncUnifiedCardText() {
        val timeText = PlaybackController.formatTime(position)
        unifiedTimeLabel?.let { tv ->
            if (!timeText.contentEquals(tv.text)) tv.text = timeText
        }
        skeletonTimeLabel?.let { tv ->
            if (!timeText.contentEquals(tv.text)) tv.text = timeText
        }
        val deltaText = formatSeekDelta(deltaMs)
        unifiedDeltaLabel?.let { tv ->
            if (!deltaText.contentEquals(tv.text)) tv.text = deltaText
        }
        val dirArrow =
            when {
                deltaMs > 0 -> "» $deltaText"
                deltaMs < 0 -> "« $deltaText"
                else -> "松开跳转"
            }
        skeletonDeltaLabel?.let { tv ->
            if (!dirArrow.contentEquals(tv.text)) tv.text = dirArrow
        }
        val dirText =
            when {
                deltaMs > 0 -> "快进"
                deltaMs < 0 -> "快退"
                else -> "定位"
            }
        unifiedDirectionLabel?.let { tv ->
            if (!dirText.contentEquals(tv.text)) tv.text = dirText
        }
        unifiedSpeedBadge?.let { badge ->
            if (speedMultiplier > 1) {
                val badgeText = "${speedMultiplier}×"
                if (!badgeText.contentEquals(badge.text)) badge.text = badgeText
                if (badge.visibility != View.VISIBLE) badge.visibility = View.VISIBLE
            } else if (badge.visibility != View.GONE) {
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
        if (lightRail?.visibility == View.VISIBLE) lightRail?.visibility = View.GONE
        if (lightTimeLeft?.visibility == View.VISIBLE) lightTimeLeft?.visibility = View.GONE
        if (lightTimeRight?.visibility == View.VISIBLE) lightTimeRight?.visibility = View.GONE
    }

    private fun ensureLightRail(railWidth: Int, railHeight: Int, railLeft: Float, railTop: Float): SeekBar {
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
                    layer.addView(this, FrameLayout.LayoutParams(railWidth, railHeight, Gravity.LEFT or Gravity.TOP))
                    lightRail = this
                }
        val lp = rail.layoutParams as FrameLayout.LayoutParams
        if (lp.width != railWidth || lp.height != railHeight) {
            lp.width = railWidth
            lp.height = railHeight
            rail.layoutParams = lp
        }
        if (rail.x != railLeft) rail.x = railLeft
        if (rail.y != railTop) rail.y = railTop
        if (rail.max != duration) rail.max = duration
        if (rail.progress != position) rail.progress = position
        if (rail.visibility != View.VISIBLE) rail.visibility = View.VISIBLE

        val timeY = railTop + railHeight + PlayerChrome.vp(host, 3f)
        lightTimeLeft?.let { leftTv ->
            val posStr = PlaybackController.formatTime(position)
            if (!posStr.contentEquals(leftTv.text)) leftTv.text = posStr
            if (leftTv.x != railLeft) leftTv.x = railLeft
            if (leftTv.y != timeY) leftTv.y = timeY
            if (leftTv.visibility != View.VISIBLE) leftTv.visibility = View.VISIBLE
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
            val rx = (railLeft + railWidth - rw).coerceAtLeast(railLeft)
            if (rightTv.x != rx) rightTv.x = rx
            if (rightTv.y != timeY) rightTv.y = timeY
            if (rightTv.visibility != View.VISIBLE) rightTv.visibility = View.VISIBLE
        }
        return rail
    }

    private fun place() {
        if (!active || duration <= 0) {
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
        val panel = unifiedCard ?: return
        val frameBox = unifiedFrameBox ?: return
        val timeLabel = unifiedTimeLabel ?: return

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
            val w = minOf(safe.width(), PlayerChrome.vp(host, 880f))
            val h = PlayerChrome.vp(host, 18f)
            val lx = safe.centerX() - w / 2f
            val ty = (safe.bottom - h - PlayerChrome.vp(host, 24f)).toFloat()
            val rail = ensureLightRail(w, h, lx, ty)
            railLeftPx = lx.roundToInt()
            railTopPx = ty.roundToInt()
            railWidthPx = w
            trackPadLeft = rail.paddingLeft
            trackPadRight = rail.paddingRight
        }

        if (railWidthPx <= 0) {
            placement = "no_rail"
            return
        }

        val currentCardW = if (panel.width > 0) panel.width else panel.measuredWidth
        val currentCardH = if (panel.height > 0) panel.height else panel.measuredHeight
        if (cardShown &&
            position == lastPlacedPos &&
            duration == lastPlacedDur &&
            normalMode == lastPlacedNormalMode &&
            railLeftPx == lastPlacedRailLeft &&
            railTopPx == lastPlacedRailTop &&
            railWidthPx == lastPlacedRailW &&
            currentCardW == lastPlacedCardW &&
            currentCardH == lastPlacedCardH &&
            currentCardW > 0 &&
            currentCardH > 0
        ) {
            return
        }

        val gap = PlayerChrome.vp(host, 10f)
        val captionH =
            if (timeLabel.visibility != View.VISIBLE) {
                0
            } else if (timeLabel.measuredHeight > 0) {
                timeLabel.measuredHeight
            } else {
                timeLabel.measure(
                    View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                maxOf(timeLabel.measuredHeight, host.dp(22f))
            }

        val width =
            TvSeekPreviewGeometry.width(
                PlayerChrome.vp(host, if (host.isTvDevice()) 240f else 184f),
                safe.width(),
                safe.top,
                railTopPx,
                gap,
                captionH,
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

        val expectedCardH = imageHeight + captionH
        var cardHeight = panel.height
        if (cardHeight <= 0 || panel.width != width || abs(cardHeight - expectedCardH) > host.dp(4f)) {
            panel.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(safe.height(), View.MeasureSpec.AT_MOST),
            )
            cardHeight = maxOf(panel.measuredHeight, expectedCardH)
        }

        val usableTrackW = maxOf(1, railWidthPx - trackPadLeft - trackPadRight)
        val fraction = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        val thumbCenterX = (railLeftPx + trackPadLeft + usableTrackW * fraction).roundToInt()

        val targetX = TvSeekPreviewGeometry.left(thumbCenterX, width, safe.left, safe.right).toFloat()
        val targetY = maxOf(safe.top, railTopPx - gap - cardHeight).toFloat()

        if (!cardShown || panel.visibility != View.VISIBLE) {
            panel.animate().cancel()
            panel.x = targetX
            panel.y = targetY
            panel.visibility = View.VISIBLE
            if (host.reduced) {
                panel.alpha = 1f
            } else {
                panel.alpha = 0f
                panel.animate()
                    .alpha(1f)
                    .setDuration(130L)
                    .setInterpolator(fadeInterp)
                    .start()
            }
            cardShown = true
        } else {
            if (host.reduced || abs(panel.x - targetX) < 2f) {
                panel.animate().cancel()
                panel.x = targetX
                panel.y = targetY
                panel.alpha = 1f
            } else {
                panel.animate()
                    .x(targetX)
                    .y(targetY)
                    .alpha(1f)
                    .setDuration(75L)
                    .setInterpolator(glideInterp)
                    .start()
            }
        }

        lastPlacedPos = position
        lastPlacedDur = duration
        lastPlacedNormalMode = normalMode
        lastPlacedRailLeft = railLeftPx
        lastPlacedRailTop = railTopPx
        lastPlacedRailW = railWidthPx
        lastPlacedCardW = width
        lastPlacedCardH = cardHeight
        placement = "placed"
    }

    fun end() {
        ui.removeCallbacks(delayedEndTask)
        if (active && layer.viewTreeObserver.isAlive) {
            layer.viewTreeObserver.removeOnPreDrawListener(this)
        }
        active = false
        cardShown = false
        invalidatePlacementCache()
        clearPreviewBitmap()
        unifiedCard?.let { card ->
            card.animate().cancel()
            card.alpha = 0f
            card.visibility = View.GONE
        }
        hideLightRail()
    }

    fun close() {
        end()
        unifiedCard?.let { layer.removeView(it) }
        unifiedCard = null
        unifiedFrameBox = null
        shimmerView = null
        prevFrameView = null
        currFrameView = null
        skeletonOverlay = null
        skeletonTimeLabel = null
        skeletonDeltaLabel = null
        unifiedSpeedBadge = null
        bottomScrim = null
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
