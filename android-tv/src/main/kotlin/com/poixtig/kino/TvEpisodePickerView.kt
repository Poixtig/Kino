// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Scrollable per-episode card grid with a bounded height in the TV selection dialog. */
internal class TvEpisodePickerView(private val host: com.poixtig.kino.core.KinoAppHost) : LinearLayout(host.asActivity()) {
    internal class Grid(host: com.poixtig.kino.core.KinoAppHost) : LinearLayout(host.asActivity()) {
        init {
            orientation = VERTICAL
        }
    }

    @JvmField val grid: Grid

    init {
        orientation = VERTICAL
        val scroller = TvScrollView(host)
        scroller.isVerticalScrollBarEnabled = false
        grid = Grid(host)
        scroller.addView(grid, FrameLayout.LayoutParams(-1, -2))
        addView(scroller, LayoutParams(-1, 0, 1f))
    }

    /** AppDialog applies its own window bounds and insets before this grid receives a width. */
    fun whenGridMeasured(action: Runnable) {
        if (grid.width > 0) {
            action.run()
            return
        }
        grid.addOnLayoutChangeListener(object : OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
            ) {
                if (right <= left) return
                v.removeOnLayoutChangeListener(this)
                v.post {
                    if (v.isAttachedToWindow) action.run()
                }
            }
        })
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val maxCap = maxOf(host.dpPx(180f), (host.hostWindowHeight() * 0.58f).toInt())
        val specMode = MeasureSpec.getMode(heightSpec)
        val specSize = MeasureSpec.getSize(heightSpec)
        val upperBound = if (specMode == MeasureSpec.UNSPECIFIED) maxCap else minOf(maxCap, specSize)
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(upperBound, MeasureSpec.AT_MOST))
        val desired = measuredHeight.coerceIn(minOf(host.dpPx(180f), upperBound), upperBound)
        if (desired != measuredHeight) {
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(desired, MeasureSpec.EXACTLY))
        }
    }

    fun firstEpisodeButton(parent: ViewGroup): View? {
        for (i in 0 until parent.childCount) {
            val item = parent.getChildAt(i)
            val tag = item.tag
            if (item is TvEpisodeFocusCard && tag is String && tag.startsWith("episode:")) {
                return item
            }
            if (item is ViewGroup) {
                val found = firstEpisodeButton(item)
                if (found != null) return found
            }
        }
        return null
    }
}
