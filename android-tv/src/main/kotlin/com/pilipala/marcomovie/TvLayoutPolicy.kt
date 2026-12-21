// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/**
 * Responsive layout policy for TV (960x540 logical canvas), Android Tablet (640dp shortest-side
 * canvas), and Android Phone (390dp shortest-side canvas with portrait/landscape adaptation).
 */
object TvLayoutPolicy {
    const val FORM_TV: Int = 0
    const val FORM_TABLET: Int = 1
    const val FORM_PHONE: Int = 2

    @JvmStatic
    fun percent(value: Int): Int = if (value == 110 || value == 120) value else 100

    @JvmStatic
    fun formFactor(televisionMode: Boolean, hasTouchscreen: Boolean, smallestWidthDp: Int): Int {
        if (televisionMode || !hasTouchscreen) return FORM_TV
        return if (smallestWidthDp >= 600) FORM_TABLET else FORM_PHONE
    }

    @JvmStatic
    fun isPortrait(width: Int, height: Int): Boolean = width > 0 && height > width

    @JvmStatic
    fun useBottomDock(width: Int, height: Int, formFactor: Int): Boolean =
        formFactor != FORM_TV && isPortrait(width, height)

    @JvmStatic
    fun searchColumns(availableWidthDp: Float): Int =
        (availableWidthDp / 132f).toInt().coerceIn(2, 4)

    @JvmStatic
    fun homeColumns(widthDp: Float, requested: Int): Int {
        val capped = requested.coerceIn(5, 8)
        return ((widthDp - 120f) / 140f).toInt().coerceAtMost(capped).coerceAtLeast(3)
    }

    @JvmStatic
    fun responsiveHomeColumns(
        widthDp: Float,
        requested: Int,
        formFactor: Int,
        portrait: Boolean,
    ): Int {
        if (formFactor == FORM_TV) return homeColumns(widthDp, requested)
        if (portrait || widthDp < 480f) {
            return ((widthDp - 24f) / 112f).toInt().coerceIn(2, 3)
        }
        if (widthDp < 720f) {
            return ((widthDp - 72f) / 136f).toInt().coerceIn(3, 4)
        }
        return homeColumns(widthDp, requested)
    }

    @JvmStatic
    fun catalogColumns(widthDp: Float, formFactor: Int, portrait: Boolean): Int {
        if (formFactor == FORM_TV) return 4
        if (portrait || widthDp < 480f) {
            return ((widthDp - 24f) / 116f).toInt().coerceIn(2, 3)
        }
        return if (widthDp < 700f) 3 else 4
    }

    @JvmStatic
    fun episodeColumns(widthDp: Float, formFactor: Int, portrait: Boolean): Int {
        if (formFactor == FORM_TV) return 3
        if (portrait && widthDp < 420f) return 3
        return if (widthDp >= 720f) 4 else 3
    }

    @JvmStatic
    fun densityDpi(width: Int, height: Int, percent: Int): Int {
        if (width <= 0 || height <= 0) return 160
        val scale =
            minOf(maxOf(width, height) / 960f, minOf(width, height) / 540f) *
                percent(percent) /
                100f
        return Math.round(scale * 160f).coerceIn(80, 1920)
    }

    @JvmStatic
    fun deviceDensityDpi(width: Int, height: Int, percent: Int, formFactor: Int): Int {
        if (width <= 0 || height <= 0) return 160
        if (formFactor == FORM_TV) return densityDpi(width, height, percent)
        val targetShortestDp = if (formFactor == FORM_TABLET) 640f else 390f
        val scale = (minOf(width, height) / targetShortestDp) * percent(percent) / 100f
        return Math.round(scale * 160f).coerceIn(120, 1920)
    }
}
