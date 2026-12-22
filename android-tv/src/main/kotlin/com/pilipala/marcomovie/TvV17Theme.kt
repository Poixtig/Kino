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
        const val BACKGROUND = 0xff0e0e11.toInt()
        const val SURFACE = 0xe816161a.toInt()
        const val SURFACE_GROUP = 0x5616161a
        const val SURFACE_CARD = 0x801e1e22.toInt()
        const val OPAQUE_SURFACE = 0xff1e1e22.toInt()
        const val CARD_PLACEHOLDER = 0xff1e1e22.toInt()

        // Soft pearl typography & focus tokens (>14:1 contrast without dark-room glare)
        const val TEXT = 0xffefeff2.toInt()
        const val TEXT_SECONDARY = 0xffcfcfd2.toInt()
        const val MUTED = 0xffa5a5a8.toInt()
        const val FOCUS = 0xfff0f0f3.toInt()
        const val FOCUS_TEXT = 0xff0e0e11.toInt()
        const val FOCUS_HALO = 0xffeaeaed.toInt()
        const val FOCUS_GRADIENT_TOP = 0xf4f3f3f6.toInt()
        const val FOCUS_GRADIENT_BOTTOM = 0xe6e5e5e8.toInt()
        const val FOCUS_STROKE = 0xffe4e4e7.toInt()

        // 3-state control hierarchy: Rest / Selected-Unfocused / Focused
        const val REST_SURFACE = 0x1effffff
        const val REST_STROKE = 0x28ffffff
        const val SELECTED_UNFOCUSED = 0x36ffffff
        const val SELECTED_UNFOCUSED_STROKE = 0x5cececef

        // Unified corner radii (dp) and 10-foot typography floors (sp)
        const val RADIUS_CARD_DP = 12
        const val RADIUS_PILL_DP = 18
        const val RADIUS_MODAL_DP = 24
        const val TEXT_CAPTION_SP = 12f
        const val TEXT_BODY_SP = 14.5f
        const val TEXT_TITLE_SP = 22f
    }
}
