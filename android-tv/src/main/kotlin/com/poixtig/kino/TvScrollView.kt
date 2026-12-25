// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.Rect
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/** A single focus reveal policy; retargeting retains position and velocity. */
internal class TvScrollView(host: KinoAppHost) : ScrollView(host.asActivity()) {

    /**
     * Vertical LinearLayout that skips drawing off-viewport children inside a [TvScrollView]
     * (with generous overscan for focus scale/halo) so full-tree DisplayList rebuilds only record
     * visible rows instead of hundreds of below-the-fold poster cards.
     */
    class ViewportLinearLayout(
        host: KinoAppHost?,
        private val viewport: TvScrollView?
    ) : LinearLayout(host?.asActivity()) {
        private val overscanPx: Int = host?.dpPx(48f) ?: 96
        private var lastFirst = Int.MIN_VALUE
        private var lastLast = Int.MIN_VALUE
        private var previousBottom = 0
        private var firstBottom = 0
        private var lastTop = 0
        private var nextTop = 0

        init {
            orientation = VERTICAL
        }

        private fun computeOffsetYInViewport(): Int {
            var offsetY = 0
            var p: View? = this
            while (p != null && p !== viewport) {
                offsetY += p.top
                p = p.parent as? View
            }
            return if (p === viewport) offsetY else Int.MIN_VALUE
        }

        private fun updateRange(top: Int, bottom: Int, invalidateChanged: Boolean) {
            if (lastFirst >= 0 && sameRange(top, bottom, previousBottom, firstBottom, lastTop, nextTop)) {
                return
            }
            if (lastFirst == -1 && previousBottom < top && bottom < nextTop) return
            var first = -1
            var last = -1
            previousBottom = Int.MIN_VALUE
            nextTop = Int.MAX_VALUE
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                if (child.bottom < top) {
                    previousBottom = child.bottom
                    continue
                }
                if (child.top > bottom) {
                    nextTop = child.top
                    break
                }
                if (first < 0) {
                    first = i
                    firstBottom = child.bottom
                }
                last = i
                lastTop = child.top
            }
            val changed = first != lastFirst || last != lastLast
            lastFirst = first
            lastLast = last
            if (changed && invalidateChanged) invalidate()
        }

        fun syncViewportRange() {
            val vp = viewport
            if (vp == null || vp.height <= 0 || orientation != VERTICAL) return
            val offset = computeOffsetYInViewport()
            if (offset == Int.MIN_VALUE) return
            val top = vp.scrollY - offset
            updateRange(top - overscanPx, top + vp.height + overscanPx, true)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewport?.registerCullingGroup(this)
        }

        override fun onDetachedFromWindow() {
            viewport?.cullingGroups?.remove(this)
            super.onDetachedFromWindow()
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            lastFirst = Int.MIN_VALUE
            lastLast = Int.MIN_VALUE
        }

        override fun dispatchDraw(canvas: Canvas) {
            val vp = viewport
            if (vp == null || vp.height <= 0 || orientation != VERTICAL) {
                super.dispatchDraw(canvas)
                return
            }
            val offsetY = computeOffsetYInViewport()
            if (offsetY == Int.MIN_VALUE) {
                super.dispatchDraw(canvas)
                return
            }
            val visTop = vp.scrollY - offsetY - overscanPx
            val visBottom = vp.scrollY + vp.height - offsetY + overscanPx
            val drawTime = drawingTime
            updateRange(visTop, visBottom, false)
            if (lastFirst >= 0) {
                for (i in lastFirst..lastLast) {
                    val child = getChildAt(i)
                    if (child.visibility != GONE) drawChild(canvas, child, drawTime)
                }
            }
        }

        companion object {
            // All rows are vertically ordered. Between two edge crossings, their retained display
            // list is identical; checking four boundaries avoids walking every row for each pixel.
            @JvmStatic
            fun sameRange(
                top: Int,
                bottom: Int,
                previousBottom: Int,
                firstBottom: Int,
                lastTop: Int,
                nextTop: Int
            ): Boolean =
                previousBottom < top && top <= firstBottom && lastTop <= bottom && bottom < nextTop
        }
    }

    @JvmField val a: KinoAppHost = host
    @JvmField val spring = MotionSpring(0f, 25f, 0.4f)
    @JvmField val tempRect = Rect()

    private val cullingGroups = ArrayList<ViewportLinearLayout>()
    @JvmField var motion: MotionLoop.Step? = null
    @JvmField var focusing = false
    @JvmField var layingOut = false
    @JvmField var readingMode = false
    @JvmField var readingFooter: View? = null
    @JvmField var suppressNextReveal = false
    @JvmField var pinnedTopFoldContainer: View? = null
    @JvmField var lastReadingStep = 0L
    @JvmField var goal = 0

    init {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isSmoothScrollingEnabled = false
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        clipChildren = false
        clipToPadding = false
    }

    fun registerCullingGroup(group: ViewportLinearLayout?) {
        if (group != null && !cullingGroups.contains(group)) {
            cullingGroups.add(group)
        }
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (t != oldt && cullingGroups.isNotEmpty()) {
            for (i in cullingGroups.indices) {
                cullingGroups[i].syncViewportRange()
            }
        }
    }

    fun setFocusFrameEnabled(enabled: Boolean) {}

    override fun dispatchDraw(canvas: Canvas) {
        val save = canvas.save()
        canvas.clipRect(scrollX, scrollY, scrollX + width, scrollY + height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    fun limit(): Int =
        if (childCount == 0) {
            0
        } else {
            maxOf(0, getChildAt(0).height - height + paddingTop + paddingBottom)
        }

    fun bound(y: Int): Int = y.coerceIn(0, limit())

    fun cancelMotion() {
        motion?.let { MotionLoop.remove(it) }
        motion = null
        spring.snap(scrollY.toFloat())
    }

    fun moveTo(y: Int) {
        val end = bound(y)
        goal = end
        if (a.isReducedMotion) {
            cancelMotion()
            spring.snap(end.toFloat())
            super.scrollTo(0, end)
            return
        }
        if (motion == null) spring.snap(scrollY.toFloat())
        spring.target(end.toFloat())
        if (motion != null || (scrollY == end && spring.velocity == 0f)) return
        val loopStep = MotionLoop.Step { seconds ->
            if (!isAttachedToWindow) {
                motion = null
                return@Step false
            }
            val moving = spring.step(seconds)
            val next = bound(spring.value.roundToInt())
            if (next != scrollY) super@TvScrollView.scrollTo(0, next)
            if (!moving) {
                motion = null
                return@Step false
            }
            true
        }
        motion = loopStep
        MotionLoop.add(loopStep)
    }

    private fun revealEpisodeCard(focused: View?): Boolean {
        if (focused !is TvEpisodeFocusCard || focused.height <= 0 || height <= 0) return false
        tempRect.set(0, 0, focused.width, focused.height)
        offsetDescendantRectToMyCoords(focused, tempRect)
        val reference = if (motion == null) scrollY else goal
        val target = episodeRevealTarget(
            reference, height, limit(), tempRect.top, tempRect.bottom, a.dpPx(12f)
        )
        if (target != reference) moveTo(target)
        return true
    }

    fun reveal(focused: View?) {
        if (suppressNextReveal) {
            suppressNextReveal = false
            return
        }
        if (focused == null || height == 0) return
        if (revealEpisodeCard(focused)) return
        tempRect.set(0, 0, focused.width, focused.height)
        offsetDescendantRectToMyCoords(focused, tempRect)
        if (shouldPinFocusToTopFold(
                isDescendantOf(focused, pinnedTopFoldContainer), tempRect.bottom, height
            )
        ) {
            if (scrollY != 0 || goal != 0) moveTo(0)
            return
        }
        reveal(tempRect)
    }

    fun reveal(area: Rect) {
        val margin = if (readingMode) a.dpPx(56f) else a.dpPx(14f)
        val reference = if (motion == null) scrollY else goal
        if (readingMode) {
            val top = reference + margin
            val bottom = reference + height - margin
            val y = when {
                area.height() > height - 2 * margin -> area.top - margin
                area.top < top -> area.top - maxOf(margin, (height - area.height()) / 3)
                area.bottom > bottom ->
                    area.bottom - height + maxOf(margin, (height - area.height()) / 3)
                else -> return
            }
            moveTo(y)
            return
        }
        val targetY = computeCenteredRevealTarget(
            reference, height, area.top, area.bottom, margin, limit()
        )
        if (targetY != reference) moveTo(targetY)
    }

    override fun requestChildFocus(child: View, focused: View?) {
        focusing = true
        try {
            super.requestChildFocus(child, focused)
        } finally {
            focusing = false
        }
        reveal(focused)
    }

    override fun scrollTo(x: Int, y: Int) {
        if (focusing) return
        if (layingOut) {
            if (motion != null) return
            super.scrollTo(x, y)
            spring.snap(scrollY.toFloat())
            return
        }
        cancelMotion()
        super.scrollTo(x, y)
        spring.snap(scrollY.toFloat())
        goal = scrollY
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        layingOut = true
        try {
            super.onLayout(changed, l, t, r, b)
        } finally {
            layingOut = false
        }
        if (motion != null && goal > limit()) moveTo(limit())
        revealEpisodeCard(findFocus())
    }

    override fun requestChildRectangleOnScreen(
        child: View,
        rectangle: Rect,
        immediate: Boolean
    ): Boolean {
        if (focusing) return false
        if (revealEpisodeCard(findFocus())) return true
        val area = Rect(rectangle)
        offsetDescendantRectToMyCoords(child, area)
        val old = goal
        if (immediate && !readingMode) {
            val delta = computeScrollDeltaToGetChildRectOnScreen(area)
            scrollTo(0, scrollY + delta)
        } else {
            reveal(area)
        }
        return old != goal || motion != null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (readingMode &&
            (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) &&
            !event.isAltPressed
        ) {
            return executeKeyEvent(event)
        }
        return super.dispatchKeyEvent(event)
    }

    fun readingKey(event: KeyEvent, direction: Int, focused: View?, next: View?): Boolean {
        if (event.repeatCount > 0 && event.eventTime - lastReadingStep < 90L) return true
        lastReadingStep = event.eventTime
        val reference = if (motion == null) scrollY else goal
        val footer = readingFooter
        if (direction == FOCUS_DOWN &&
            footer != null &&
            reference == limit() &&
            scrollY == reference &&
            footer.requestFocus(FOCUS_DOWN)
        ) {
            return true
        }
        val pad12 = a.dpPx(12f)
        val top = reference + pad12
        val bottom = reference + height - pad12
        val readingText = focused is TextView && !focused.isClickable
        var moreText = false
        if (readingText && focused != null) {
            val area = Rect(0, 0, focused.width, focused.height)
            offsetDescendantRectToMyCoords(focused, area)
            moreText = if (direction == FOCUS_DOWN) area.bottom > bottom else area.top < top
        }
        if (!moreText && next != null && next !== this && next !== focused) {
            if (next.requestFocus(direction)) {
                if (revealEpisodeCard(next)) return true
                val area = Rect(0, 0, next.width, next.height)
                offsetDescendantRectToMyCoords(next, area)
                when {
                    direction == FOCUS_UP && area.height() > height - a.dpPx(28f) ->
                        moveTo(area.bottom - height + a.dpPx(14f))
                    area.top < top -> moveTo(area.top - pad12)
                    area.bottom > bottom -> moveTo(minOf(area.top - pad12, area.bottom - height + pad12))
                }
                return true
            }
        }
        val lineHeight = if (readingText && focused is TextView) focused.lineHeight else a.dpPx(24f)
        val distance = TvReadingScrollPolicy.step(height - a.dpPx(24f), lineHeight, a.dpPx(48f))
        val step = distance * if (direction == FOCUS_UP) -1 else 1
        var end = bound(reference + step)
        end = end.coerceIn(scrollY - distance, scrollY + distance)
        moveTo(end)
        return true
    }

    override fun executeKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if ((key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN) &&
            !event.isAltPressed
        ) {
            if (event.action != KeyEvent.ACTION_DOWN) return true
            val direction = if (key == KeyEvent.KEYCODE_DPAD_UP) FOCUS_UP else FOCUS_DOWN
            var focused = findFocus()
            if (focused === this) focused = null
            val next = FocusFinder.getInstance().findNextFocus(this, focused, direction)
            if (readingMode) return readingKey(event, direction, focused, next)
            if (next != null && next !== this) {
                next.requestFocus(direction)
                return true
            }
            val end = if (key == KeyEvent.KEYCODE_DPAD_UP) 0 else limit()
            if ((if (motion == null) scrollY else goal) == end) return false
            moveTo(end)
            return true
        }
        return super.executeKeyEvent(event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (alpha < 0.05f) return false
        return super.dispatchTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) cancelMotion()
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        cancelMotion()
        super.onDetachedFromWindow()
    }

    companion object {
        /** Keep the entire focused episode art, title and summary on screen with minimal movement. */
        @JvmStatic
        fun episodeRevealTarget(
            reference: Int,
            height: Int,
            maxY: Int,
            top: Int,
            bottom: Int,
            margin: Int
        ): Int {
            val target = if (bottom - top > height - 2 * margin) {
                top - margin
            } else {
                minOf(top - margin, maxOf(reference, bottom + margin - height))
            }
            return target.coerceIn(0, maxOf(0, maxY))
        }

        @JvmStatic
        fun shouldPinFocusToTopFold(
            inPinnedTopFold: Boolean,
            focusedBottomInScroll: Int,
            viewportHeight: Int
        ): Boolean =
            inPinnedTopFold && viewportHeight > 0 && focusedBottomInScroll <= viewportHeight

        private fun isDescendantOf(child: View?, container: View?): Boolean {
            if (child == null || container == null) return false
            var cur: View? = child
            while (cur != null) {
                if (cur === container) return true
                cur = cur.parent as? View
            }
            return false
        }

        /**
         * Pure-JVM golden-band scroll target computation. Keeps small intra-band focus steps
         * stationary and anchors taller/off-band poster shelves calmly near 43% of the TV viewport
         * height.
         */
        @JvmStatic
        fun computeCenteredRevealTarget(
            referenceScrollY: Int,
            viewportHeight: Int,
            areaTop: Int,
            areaBottom: Int,
            marginPx: Int,
            maxScrollY: Int
        ): Int {
            if (viewportHeight <= 0) return maxOf(0, referenceScrollY)
            val safeMax = maxOf(0, maxScrollY)
            val clampedRef = referenceScrollY.coerceIn(0, safeMax)
            val areaHeight = maxOf(0, areaBottom - areaTop)
            if (areaHeight > viewportHeight - 2 * marginPx) {
                return (areaTop - marginPx).coerceIn(0, safeMax)
            }
            if (clampedRef == 0 &&
                areaTop < (viewportHeight * 0.56f).roundToInt() &&
                areaBottom <= viewportHeight - marginPx
            ) {
                return clampedRef
            }
            val bandTop = clampedRef + (viewportHeight * 0.25f).roundToInt()
            val bandBottom = clampedRef + (viewportHeight * 0.75f).roundToInt()
            if (areaTop >= bandTop && areaBottom <= bandBottom) {
                return clampedRef
            }
            val anchorOffset = maxOf(marginPx, ((viewportHeight - areaHeight) * 0.43f).roundToInt())
            return (areaTop - anchorOffset).coerceIn(0, safeMax)
        }
    }
}
