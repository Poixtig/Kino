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
        const val BACKGROUND = 0xff0d1017.toInt()
        const val SURFACE = 0xe8141822.toInt()
        const val SURFACE_GROUP = 0x56141822
        const val SURFACE_CARD = 0x801a202c.toInt()
        const val OPAQUE_SURFACE = 0xff171c27.toInt()
        const val CARD_PLACEHOLDER = 0xff1d2433.toInt()

        // Soft pearl typography & focus tokens (>14:1 contrast without dark-room glare)
        const val TEXT = 0xffeceff4.toInt()
        const val TEXT_SECONDARY = 0xffc6cedb.toInt()
        const val MUTED = 0xff98a3b5.toInt()
        const val FOCUS = 0xffeaf0f8.toInt()
        const val FOCUS_TEXT = 0xff0e1118.toInt()
        const val FOCUS_HALO = 0xffe4eaf2.toInt()
        const val FOCUS_GRADIENT_TOP = 0xf4eff3f9.toInt()
        const val FOCUS_GRADIENT_BOTTOM = 0xe6dde4f0.toInt()
        const val FOCUS_STROKE = 0xffdde3ee.toInt()

        // 3-state control hierarchy: Rest / Selected-Unfocused / Focused
        const val REST_SURFACE = 0x1effffff
        const val REST_STROKE = 0x28ffffff
        const val SELECTED_UNFOCUSED = 0x36ffffff
        const val SELECTED_UNFOCUSED_STROKE = 0x5ce8ecf2

        // Unified corner radii (dp) and 10-foot typography floors (sp)
        const val RADIUS_CARD_DP = 12
        const val RADIUS_PILL_DP = 18
        const val RADIUS_MODAL_DP = 24
        const val TEXT_CAPTION_SP = 12f
        const val TEXT_BODY_SP = 14.5f
        const val TEXT_TITLE_SP = 22f
    }
}
