/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Opt-in, main-thread timings for a normal TV detail visit. Outputs only timings and counts. */
internal class TvEpisodeFirstPaint private constructor(
    private val root: View,
    private val started: Long,
) : ViewTreeObserver.OnDrawListener,
    ViewTreeObserver.OnGlobalFocusChangeListener,
    View.OnAttachStateChangeListener {

    companion object {
        private const val TAG = "MarcoDetailPerf"
        private var nextVisit: Int = 0
        private var active: TvEpisodeFirstPaint? = null
        private var clickTime: Long = 0L

        /** Scope the timestamp to synchronous navigation from this main-thread click. */
        @JvmStatic
        fun fromClick(action: Runnable) {
            if (clickTime != 0L || !Log.isLoggable(TAG, Log.DEBUG)) {
                action.run()
                return
            }
            clickTime = SystemClock.uptimeMillis()
            try {
                action.run()
            } finally {
                clickTime = 0L
            }
        }

        @JvmStatic
        fun start(): Long {
            if (clickTime != 0L) {
                val started = clickTime
                clickTime = 0L
                return started
            }
            return if (Log.isLoggable(TAG, Log.DEBUG)) SystemClock.uptimeMillis() else 0L
        }

        @JvmStatic
        fun attach(root: View, started: Long, playable: Boolean) {
            if (started == 0L) return
            active?.close()
            val tracker = TvEpisodeFirstPaint(root, started)
            active = tracker
            tracker.log("open", "lines_ready=${if (playable) 1 else 0}")
        }

        /** A static-image or frame-extraction task actually started; cache hits can also count. */
        @JvmStatic
        fun requested(card: View?) {
            val page = active ?: return
            if (card != null && page.owns(card)) {
                page.starts[card] = page.count(card) + 1
            }
        }

        private fun image(art: ImageView?): Bitmap? {
            val drawable = art?.drawable
            if (drawable !is BitmapDrawable) return null
            val bitmap = drawable.bitmap
            return if (bitmap == null || bitmap.isRecycled) null else bitmap
        }
    }

    private class Slot(val card: View) {
        val art: ImageView? = card.findViewWithTag("episode-preview-art")
        val number: TextView? = card.findViewWithTag("episode-card-number")
        val summary: TextView? = card.findViewWithTag("episode-preview-summary")
        var lastImage: WeakReference<Bitmap>? = null
        var lastStarts: Int = 0
    }

    private val visit: Int = ++nextVisit
    private val grid: ViewGroup? = root.findViewWithTag("detail-tier3-grid")
    private val sources: ViewGroup? = root.findViewWithTag("detail-tier1-rail")
    private val visible = Rect()
    private val starts = WeakHashMap<View, Int>()
    private val slots = arrayOfNulls<Slot>(4)
    private var row: ViewGroup? = null
    private var goal: Int = 0
    private var textPeak: Int = 0
    private var artPeak: Int = 0
    private var summaryPeak: Int = 0
    private var gridVisible: Long = 0L
    private var drawn: Boolean = false
    private var sourceReady: Boolean = false
    private var linesReady: Boolean = false
    private var focusCheck: Runnable? = null

    init {
        root.addOnAttachStateChangeListener(this)
        root.viewTreeObserver.addOnDrawListener(this)
        root.viewTreeObserver.addOnGlobalFocusChangeListener(this)
    }

    private fun owns(card: View): Boolean {
        var p = card.parent
        while (p != null) {
            if (p === root) return true
            p = p.parent
        }
        return false
    }

    private fun count(card: View): Int = starts[card] ?: 0

    private fun fullyVisible(v: View?): Boolean {
        if (v == null) return false
        return v.width > 0 &&
            v.height > 0 &&
            v.isShown &&
            v.getLocalVisibleRect(visible) &&
            visible.width() >= v.width - 1 &&
            visible.height() >= v.height - 1
    }

    override fun onDraw() {
        if (!drawn) {
            drawn = true
            log("detail_draw", "")
        }
        // The first source-rail child always switches warehouses. Actual site buttons follow it.
        if (!sourceReady && sources != null && sources.childCount > 1) {
            sourceReady = true
            log("ready_source", "")
        }
        val g = grid ?: return
        if (g.childCount == 0) return
        val first = g.getChildAt(0) as? ViewGroup ?: return
        if (!linesReady && first.getChildAt(0) is TvEpisodeFocusCard) {
            linesReady = true
            log("lines_ready", "")
        }
        if (!g.isShown || !root.hasWindowFocus()) return
        if (!first.getLocalVisibleRect(visible) || visible.isEmpty) return
        if (gridVisible == 0L) {
            gridVisible = SystemClock.uptimeMillis()
            log("grid_visible", "")
        }
        if (row !== first) {
            row = first
            goal = 0
            val limit = minOf(first.childCount, slots.size)
            for (i in 0 until limit) {
                val card = first.getChildAt(i)
                if (card is TvEpisodeFocusCard) slots[goal++] = Slot(card)
            }
            for (i in goal until slots.size) slots[i] = null
        }
        var texts = 0
        var images = 0
        var summaries = 0
        for (i in 0 until goal) {
            val s = slots[i] ?: continue
            val b = image(s.art)
            val prevImg = s.lastImage?.get()
            if (prevImg !== b) {
                s.lastImage = if (b == null) null else WeakReference(b)
            }
            s.lastStarts = count(s.card)
            if (b != null && fullyVisible(s.art)) images++
            val numView = s.number
            val sumView = s.summary
            if (numView == null || numView.length() == 0 || !fullyVisible(numView)) continue
            if (sumView == null || sumView.length() == 0 || !fullyVisible(sumView)) continue
            texts++
            if (s.card is TvEpisodeFocusCard && s.card.hasEpisodeOverview()) summaries++
        }
        if (texts > textPeak || images > artPeak || summaries > summaryPeak) {
            textPeak = maxOf(textPeak, texts)
            artPeak = maxOf(artPeak, images)
            summaryPeak = maxOf(summaryPeak, summaries)
            log("row_draw", "row=$goal texts=$texts images=$images summaries=$summaries")
        }
    }

    override fun onGlobalFocusChanged(old: View?, target: View?) {
        if (old !is TvEpisodeFocusCard ||
            target !is TvEpisodeFocusCard ||
            !owns(old) ||
            !owns(target)
        ) {
            return
        }
        focusCheck?.run()
        val art: ImageView? = target.findViewWithTag("episode-preview-art")
        var prior = image(art)
        var before = count(target)
        for (s in slots) {
            if (s == null || s.card !== target) continue
            prior = s.lastImage?.get()
            before = s.lastStarts
            break
        }
        val baseline = before
        val hadImage = prior != null
        val priorPixels = WeakReference(prior)
        val changed = SystemClock.uptimeMillis()
        val check =
            Runnable {
                val currentCheck = focusCheck
                if (currentCheck != null) root.removeCallbacks(currentCheck)
                focusCheck = null
                val current = image(art)
                log(
                    "focus",
                    "had_image=${if (hadImage) 1 else 0} " +
                        "same_image=${if (current != null && current === priorPixels.get()) 1 else 0} " +
                        "image_starts=${count(target) - baseline} " +
                        "observed_ms=${SystemClock.uptimeMillis() - changed}",
                )
            }
        focusCheck = check
        root.postDelayed(check, 750L)
    }

    private fun log(event: String, counts: String) {
        val now = SystemClock.uptimeMillis()
        Log.i(
            TAG,
            "visit=$visit event=$event page_ms=${now - started} " +
                "grid_ms=${if (gridVisible == 0L) -1L else now - gridVisible} $counts",
        )
    }

    override fun onViewAttachedToWindow(v: View) {}

    override fun onViewDetachedFromWindow(v: View) {
        close()
    }

    private fun close() {
        if (active !== this) return
        focusCheck?.run()
        active = null
        root.removeOnAttachStateChangeListener(this)
        val obs = root.viewTreeObserver
        if (obs.isAlive) {
            obs.removeOnDrawListener(this)
            obs.removeOnGlobalFocusChangeListener(this)
        }
        starts.clear()
        row = null
        for (i in slots.indices) slots[i] = null
        log("close", "peak_texts=$textPeak peak_images=$artPeak peak_summaries=$summaryPeak")
    }
}
