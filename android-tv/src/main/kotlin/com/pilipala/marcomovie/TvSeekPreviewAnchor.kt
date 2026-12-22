// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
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
import kotlin.math.roundToInt

/**
 * Unified Scheme A seek preview anchor & floating 16:9 preview box.
 * Single consistent preview box above the timeline across both direct-key seeking
 * (slim lightRail) and expanded progress-bar seeking (timeline):
 * - Direct rail-ratio X positioning (never drops on knob.bounds.isEmpty / await_layout).
 * - Soft-dimmed backdrop/poster fallback until a real decoded video frame arrives.
 * - Placement cache in onPreDraw() for zero redundant relayout/text writes on 32-bit TV.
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

    private var lightRail: SeekBar? = null
    private var lightTimeLeft: TextView? = null
    private var lightTimeRight: TextView? = null
    private var unifiedCard: LinearLayout? = null
    private var unifiedFrameBox: FrameLayout? = null
    private var unifiedFallbackImage: ImageView? = null
    private var unifiedImage: ImageView? = null
    private var unifiedSpeedBadge: TextView? = null
    private var unifiedDirectionLabel: TextView? = null
    private var unifiedDeltaLabel: TextView? = null
    private var unifiedTimeLabel: TextView? = null

    private var fallbackArtUrl: String = ""
    private var hasRealFrame: Boolean = false
    private var placement: String = "inactive"
    private var active: Boolean = false
    private var cardShown: Boolean = false
    private var position: Int = 0
    private var duration: Int = 0
    private var deltaMs: Int = 0
    private var speedMultiplier: Int = 1

    // Placement cache to avoid redundant relayout/text writes in onPreDraw()
    private var lastPlacedPos: Int = -1
    private var lastPlacedDur: Int = -1
    private var lastPlacedRailLeft: Int = Int.MIN_VALUE
    private var lastPlacedRailTop: Int = Int.MIN_VALUE
    private var lastPlacedRailW: Int = -1
    private var lastPlacedNormalMode: Boolean = false
    private var lastPlacedCardW: Int = -1
    private var lastPlacedCardH: Int = -1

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
        ensureFallbackArtwork()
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

    fun updatePreviewBitmap(frame: Bitmap?) {
        ensureUnifiedCard()
        if (frame != null && !frame.isRecycled) {
            hasRealFrame = true
            unifiedImage?.setImageBitmap(frame)
            unifiedImage?.visibility = View.VISIBLE
            unifiedFallbackImage?.visibility = View.INVISIBLE
        } else {
            clearPreviewBitmap()
        }
        if (active) place()
    }

    fun clearPreviewBitmap() {
        hasRealFrame = false
        unifiedImage?.setImageDrawable(null)
        unifiedImage?.visibility = View.INVISIBLE
        unifiedFallbackImage?.visibility = View.VISIBLE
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

    private fun ensureFallbackArtwork() {
        val video = host.playbackControls?.video
        val art =
            sequenceOf(video?.backdrop, video?.poster, host.playingBookmark?.poster)
                .mapNotNull { it?.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
        if (art.isEmpty() || art == fallbackArtUrl) return
        fallbackArtUrl = art
        val cardW = PlayerChrome.vp(host, 200f)
        val frameH = cardW * 9 / 16
        ImageLoader.loadPosterBitmap(
            host,
            art,
            cardW,
            frameH,
            host.generation,
        ) { bmp ->
            if (bmp != null && !bmp.isRecycled && fallbackArtUrl == art) {
                unifiedFallbackImage?.setImageBitmap(bmp)
                if (!hasRealFrame) {
                    unifiedFallbackImage?.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun ensureUnifiedCard() {
        if (unifiedCard != null) return
        val ctx = layer.context
        val cardWidth = PlayerChrome.vp(host, 200f)
        val frameHeight = cardWidth * 9 / 16
        val cornerPx = PlayerChrome.vp(host, 12f).toFloat()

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
                intArrayOf(0xF21B1D24.toInt(), 0xF2101116.toInt()),
            ).apply {
                cornerRadius = cornerPx
                setStroke(maxOf(1, host.dp(1f)), 0x52F5F5F7)
            }
            clipToOutline = true
        }

        val fallbackIv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            alpha = 0.58f
            visibility = View.VISIBLE
        }
        frameBox.addView(fallbackIv, FrameLayout.LayoutParams(-1, -1))

        val iv = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.INVISIBLE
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
                setColor(0xB8000000.toInt())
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
            setPadding(host.dp(9f), host.dp(14f), host.dp(9f), host.dp(6f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00000000, 0x99000000.toInt(), 0xE6000000.toInt()),
            )
        }

        val dirLabel = TextView(ctx).apply {
            textSize = 10.5f
            setTextColor(0xE6E5E5EA.toInt())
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
        unifiedFallbackImage = fallbackIv
        unifiedImage = iv
        unifiedSpeedBadge = speedBadge
        unifiedDirectionLabel = dirLabel
        unifiedDeltaLabel = dLabel
        unifiedTimeLabel = timeLabel
    }

    private fun syncUnifiedCardText() {
        val timeText = PlaybackController.formatTime(position)
        unifiedTimeLabel?.let { tv ->
            if (!timeText.contentEquals(tv.text)) tv.text = timeText
        }
        val deltaText = formatSeekDelta(deltaMs)
        unifiedDeltaLabel?.let { tv ->
            if (!deltaText.contentEquals(tv.text)) tv.text = deltaText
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
            if (timeLabel.measuredHeight > 0) {
                timeLabel.measuredHeight
            } else {
                timeLabel.measure(
                    View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                maxOf(timeLabel.measuredHeight, host.dp(20f))
            }

        val width =
            TvSeekPreviewGeometry.width(
                PlayerChrome.vp(host, 200f),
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

        // Measure synchronously if Android hasn't run a layout pass yet so Frame 1 shows immediately
        var cardHeight = panel.height
        if (cardHeight <= 0 || panel.width != width) {
            panel.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(safe.height(), View.MeasureSpec.AT_MOST),
            )
            cardHeight = maxOf(panel.measuredHeight, imageHeight + captionH)
        }

        val usableTrackW = maxOf(1, railWidthPx - trackPadLeft - trackPadRight)
        val fraction = (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        val thumbCenterX = (railLeftPx + trackPadLeft + usableTrackW * fraction).roundToInt()

        val targetX = TvSeekPreviewGeometry.left(thumbCenterX, width, safe.left, safe.right).toFloat()
        val targetY = maxOf(safe.top, railTopPx - gap - cardHeight).toFloat()

        panel.x = targetX
        panel.y = targetY
        if (!cardShown || panel.visibility != View.VISIBLE) {
            panel.animate().cancel()
            panel.visibility = View.VISIBLE
            if (host.reduced) {
                panel.alpha = 1f
                panel.translationY = 0f
            } else {
                panel.alpha = 0f
                panel.translationY = host.dp(6f).toFloat()
                panel.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(150L)
                    .setInterpolator(fadeInterp)
                    .start()
            }
            cardShown = true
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
            card.translationY = 0f
            card.visibility = View.GONE
        }
        hideLightRail()
    }

    fun close() {
        end()
        fallbackArtUrl = ""
        unifiedCard?.let { layer.removeView(it) }
        unifiedCard = null
        unifiedFrameBox = null
        unifiedFallbackImage = null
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
