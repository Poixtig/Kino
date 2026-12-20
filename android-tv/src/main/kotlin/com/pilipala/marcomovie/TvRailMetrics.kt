// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.roundToInt

/** Pixel-exact height budget for the TV brand header and all eight destinations. */
internal object TvRailMetrics {
    @JvmStatic
    fun height(scale: Float, density: Float, count: Int): Int {
        val padding = ((8 * scale).roundToInt() * density).roundToInt()
        val header = ((44 * scale).roundToInt() * density).roundToInt()
        val headerGap = ((8 * scale).roundToInt() * density).roundToInt()
        val cell = ((42 * scale).roundToInt() * density).roundToInt()
        val gap = (maxOf(3, (4 * scale).roundToInt()) * density).roundToInt()
        return padding * 2 + header + headerGap + count * (cell + gap * 2)
    }

    @JvmStatic
    fun fit(requested: Float, availablePx: Int, density: Float, count: Int): Float {
        if (height(requested, density, count) <= availablePx) return requested
        var low = 0f
        var high = requested
        repeat(24) {
            val mid = (low + high) / 2f
            if (height(mid, density, count) <= availablePx) low = mid
            else high = mid
        }
        return low
    }
}
