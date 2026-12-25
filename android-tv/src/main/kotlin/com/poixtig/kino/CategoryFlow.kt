// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import kotlin.math.abs
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/** Wraps full category labels; tall labels and remote focus follow actual rows. */
internal class CategoryFlow(a: KinoAppHost, @JvmField val layoutReady: Runnable) : ViewGroup(a.asActivity()) {
    @JvmField val gap: Int
    @JvmField val selection: GlassSelection
    @JvmField val lines: MutableList<List<View>> = ArrayList()

    init {
        val navScale = Prefs.clampNavScale(a.hostPrefs.getInt(Prefs.NAV_SCALE_PERCENT, 100)) / 100f
        gap = a.dpPx(maxOf(8, (10f * navScale).roundToInt()).toFloat())
        selection = GlassSelection(a, this)
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val singleRow = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED
        val width = MeasureSpec.getSize(widthSpec)
        val available = maxOf(1, width - paddingLeft - paddingRight)
        var x = 0
        var height = paddingTop
        var lineHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(
                if (singleRow) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                else MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            )
            if (!singleRow && x > 0 && x + child.measuredWidth > available) {
                height += lineHeight + gap
                x = 0
                lineHeight = 0
            }
            x += child.measuredWidth + gap
            lineHeight = maxOf(lineHeight, child.measuredHeight)
        }
        val contentWidth =
            if (singleRow) paddingLeft + maxOf(0, x - gap) + paddingRight else width
        setMeasuredDimension(
            resolveSize(contentWidth, widthSpec),
            resolveSize(height + lineHeight + paddingBottom, heightSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        lines.clear()
        val singleRow = parent is HorizontalScrollView
        val start = paddingLeft
        var x = start
        var y = paddingTop
        var lineHeight = 0
        val end = r - l - paddingRight
        var line = ArrayList<View>()
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val w = child.measuredWidth
            val h = child.measuredHeight
            if (!singleRow && x > start && x + w > end) {
                lines.add(line)
                line = ArrayList()
                y += lineHeight + gap
                x = start
                lineHeight = 0
            }
            child.layout(x, y, x + w, y + h)
            line.add(child)
            x += w + gap
            lineHeight = maxOf(lineHeight, h)
        }
        if (line.isNotEmpty()) lines.add(line)
        layoutReady.run()
        selection.refresh()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
    }

    fun nearest(row: List<View>, origin: View): View? {
        if (row.isEmpty()) return null
        var best = row[0]
        val center = origin.left + origin.width / 2
        var distance = Int.MAX_VALUE
        for (v in row) {
            val d = abs(v.left + v.width / 2 - center)
            if (d < distance) {
                distance = d
                best = v
            }
        }
        return best
    }

    override fun generateDefaultLayoutParams(): LayoutParams =
        LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
}
