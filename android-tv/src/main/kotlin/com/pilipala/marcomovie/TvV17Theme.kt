// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import kotlin.math.roundToInt

/**
 * TV-only visual design tokens tuned for 10-foot living-room viewing and Mini LED anti-blooming.
 * Persistence and device policy are supplied by the host.
 */
internal class TvV17Theme(
    densityScale: Float,
    ambientStrength: Float,
    @JvmField val reducedMotion: Boolean,
    @JvmField val reducedTransparency: Boolean,
) {
    @JvmField val densityScale: Float = densityScale.coerceIn(0.75f, 1.4f)
    @JvmField val ambientStrength: Float = ambientStrength.coerceIn(0f, 1f)

    fun dp(context: Context, value: Float): Int =
        (value * densityScale * context.resources.displayMetrics.density).roundToInt()

    companion object {
        // 4-tier anti-blooming obsidian surface hierarchy (avoids pure #000000 local-dimming haloing)
        const val BACKGROUND = 0xff090a0e.toInt()
        const val SURFACE = 0xec13151c.toInt()
        const val SURFACE_GROUP = 0x5c13151c
        const val SURFACE_CARD = 0xb4171922.toInt()
        const val OPAQUE_SURFACE = 0xff161820.toInt()
        const val CARD_PLACEHOLDER = 0xff161820.toInt()

        // Apple TV+ & Infuse pearl typography & focus tokens (>15:1 contrast without glare)
        const val TEXT = 0xfff5f6fa.toInt()
        const val TEXT_SECONDARY = 0xffd2d5de.toInt()
        const val MUTED = 0xff9aa0ae.toInt()
        const val FOCUS = 0xfff8fafc.toInt()
        const val FOCUS_TEXT = 0xff090a0e.toInt()
        const val FOCUS_HALO = 0xfff2f4f8.toInt()
        const val FOCUS_GRADIENT_TOP = 0xffffffff.toInt()
        const val FOCUS_GRADIENT_BOTTOM = 0xf2eef1f6.toInt()
        const val FOCUS_STROKE = 0xffffffff.toInt()

        // 3-state control hierarchy: Rest / Selected-Unfocused / Focused
        const val REST_SURFACE = 0x1bffffff
        const val REST_STROKE = 0x26ffffff
        const val SELECTED_UNFOCUSED = 0x34ffffff
        const val SELECTED_UNFOCUSED_STROKE = 0x62f2f4f8

        // Apple TV+ & Infuse 10-foot corner radii (dp) and typography floors (sp)
        const val RADIUS_CARD_DP = 14
        const val RADIUS_PILL_DP = 22
        const val RADIUS_MODAL_DP = 26
        const val TEXT_CAPTION_SP = 12f
        const val TEXT_BODY_SP = 14.5f
        const val TEXT_TITLE_SP = 22f
    }
}
