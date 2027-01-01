// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import kotlin.math.max
import com.poixtig.kino.core.KinoAppHost

/**
 * Origin capture, adaptive site column measurement, and card drawable helpers extracted from
 * [SourcePicker].
 */
internal object KinoSourcePickerOriginAndCardSupport {

    @JvmStatic
    fun captureFreshOrigin(a: MainActivity): SourcePicker.Origin {
        val curScreen = a.current
        val retainedHome = if (curScreen != null && curScreen.home) curScreen.retainedHome else null
        val fromRetainedHome = retainedHome != null
        val trigger = a.currentFocus
        val focusTag =
            if (trigger != null && trigger.tag is String) {
                trigger.tag as String
            } else if (fromRetainedHome) {
                "source-switcher"
            } else {
                null
            }
        var relTop = 0
        if (retainedHome != null && retainedHome.source != null) {
            relTop = retainedHome.measureAnchorRelTopPx(retainedHome.source)
        }
        val scrollY = a.scroll?.scrollY ?: 0
        val origin =
            SourcePicker.Origin(
                a.current,
                a.generation,
                fromRetainedHome,
                focusTag,
                trigger,
                relTop,
                scrollY,
            )
        a.activePickerOrigin = origin
        return origin
    }

    @JvmStatic
    fun tvSiteColumns(
        width: Int,
        gap: Int,
        horizontalPadding: Int,
        minimumCardWidth: Int,
        paint: TextPaint,
        rows: List<SourcePicker.SiteRow>,
    ): Int {
        var needed = minimumCardWidth.toFloat()
        for (row in rows) {
            needed = max(needed, paint.measureText(row.name) + horizontalPadding)
        }
        return SourcePicker.adaptiveTvSiteColumns(width, gap, minimumCardWidth, needed, rows.size)
    }

    @JvmStatic
    fun makeCardDrawable(
        a: KinoAppHost,
        fill: Int,
        stroke: Int,
        strokeDp: Int,
        radiusDp: Int,
    ): GradientDrawable {
        val d = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = a.dpPx(radiusDp.toFloat()).toFloat()
        }
        if (strokeDp > 0 && stroke != 0) {
            d.setStroke(max(1, a.dpPx(strokeDp.toFloat())), stroke)
        }
        return d
    }
}
