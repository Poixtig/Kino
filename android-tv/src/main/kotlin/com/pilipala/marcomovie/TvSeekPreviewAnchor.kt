// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import kotlin.math.floor
import kotlin.math.roundToInt

/** Keeps the preview attached to the painted thumb as HUD rows appear, disappear or relayout. */
internal class TvSeekPreviewAnchor(
    private val host: MainActivity,
    private val timeline: SeekBar,
) : ViewTreeObserver.OnPreDrawListener {
    private val layer: FrameLayout = host.playbackLayer!!
    private val safe = Rect()
    private val visible = Rect()
    private val thumb = RectF()
    private val origin = IntArray(2)
    private val decorOrigin = IntArray(2)
    private var lightRail: SeekBar? = null
    private var picture: LinearLayout? = null
    private var pictureReady: Boolean = false
    private var placement: String = "inactive"
    private var active: Boolean = false
    private var position: Int = 0
    private var duration: Int = 0

    fun update(position: Int, duration: Int) {
        if (duration <= 0) return
        this.position = position.coerceIn(0, duration)
        this.duration = duration
        if (!active) {
            active = true
            layer.viewTreeObserver.addOnPreDrawListener(this)
        }
        if (timeline.max != duration) timeline.max = duration
        if (timeline.progress != this.position) timeline.progress = this.position
        place()
    }

    fun preparePicture(panel: LinearLayout) {
        picture = panel
        pictureReady = false
        panel.visibility = View.INVISIBLE
        place()
    }

    fun showPicture(panel: LinearLayout): String {
        picture = panel
        pictureReady = true
        if (panel.visibility == View.GONE) panel.visibility = View.INVISIBLE
        place()
        return placement
    }

    fun clearPicture() {
        pictureReady = false
        picture?.visibility = if (active) View.INVISIBLE else View.GONE
        if (!active) picture = null
    }

    override fun onPreDraw(): Boolean {
        place()
        return true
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
        safe.inset(PlayerChrome.vp(host, 14f), PlayerChrome.vp(host, 8f))
    }

    private fun normalRailVisible(): Boolean {
        if (!host.controlsVisible || !timeline.isShown || !timeline.getLocalVisibleRect(visible)) {
            return false
        }
        var view: View = timeline
        while (view !== layer) {
            val parent = view.parent as? View ?: return false
            if (view.alpha <= 0.01f) return false
            view = parent
        }
        return true
    }

    private fun lightRail(): SeekBar {
        host.playerChrome?.slimProgressBar?.setActiveVisible(false)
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
        rail.x = safe.centerX() - width / 2f
        rail.y = (safe.bottom - height - PlayerChrome.vp(host, 16f)).toFloat()
        if (rail.max != duration) rail.max = duration
        if (rail.progress != position) rail.progress = position
        rail.visibility = View.VISIBLE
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
            picture?.visibility = View.INVISIBLE
            lightRail?.visibility = View.GONE
            return
        }
        val rail =
            if (normalRailVisible()) {
                lightRail?.visibility = View.GONE
                timeline
            } else {
                lightRail()
            }
        val panel = picture ?: return
        val knob = rail.thumb
        if (knob == null || rail.width <= 0 || knob.bounds.isEmpty) {
            placement = "no_thumb"
            panel.visibility = View.INVISIBLE
            return
        }
        // AbsSeekBar draws the real thumb under this canvas translation (including RTL thumb placement).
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
        val gap = PlayerChrome.vp(host, 6f)
        val nodeTop = floor(thumb.top.toDouble()).toInt()
        val image = panel.getChildAt(0) ?: return
        val caption = panel.getChildAt(1) ?: return
        if (caption.measuredHeight == 0) {
            caption.measure(
                View.MeasureSpec.makeMeasureSpec(safe.width(), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
        }
        val width =
            TvSeekPreviewGeometry.width(
                PlayerChrome.vp(host, 192f),
                safe.width(),
                safe.top,
                nodeTop,
                gap,
                caption.measuredHeight,
            )
        if (width <= 1) {
            placement = "no_space"
            panel.visibility = View.INVISIBLE
            return
        }
        val imageHeight = width * 9 / 16
        val imageParams = image.layoutParams
        if (imageParams.height != imageHeight) {
            imageParams.height = imageHeight
            image.layoutParams = imageParams
        }
        val params = panel.layoutParams
        if (params.width != width) {
            params.width = width
            panel.layoutParams = params
        }
        val top = nodeTop - gap - panel.height
        if (panel.width != width || image.height != imageHeight || top < safe.top) {
            placement = "await_layout"
            panel.visibility = View.INVISIBLE
            return
        }
        panel.x =
            TvSeekPreviewGeometry.left(thumb.centerX().roundToInt(), width, safe.left, safe.right)
                .toFloat()
        panel.y = top.toFloat()
        panel.visibility = if (pictureReady) View.VISIBLE else View.INVISIBLE
        placement = "placed"
    }

    fun end() {
        if (active && layer.viewTreeObserver.isAlive) {
            layer.viewTreeObserver.removeOnPreDrawListener(this)
        }
        active = false
        clearPicture()
        lightRail?.visibility = View.GONE
    }

    fun close() {
        end()
        lightRail?.let { layer.removeView(it) }
        lightRail = null
    }
}
