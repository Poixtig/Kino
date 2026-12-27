// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import kotlin.math.roundToInt

/**
 * TV-only visual design tokens tuned for 10-foot living-room viewing and high-contrast dark-screen anti-blooming.
 * Persistence and device policy are supplied by the host.
 */
internal class TvTheme(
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
        // 4-tier anti-blooming obsidian surface hierarchy (delegated to TvDesignTokens)
        const val BACKGROUND = TvDesignTokens.BG_CANVAS
        const val SURFACE = TvDesignTokens.SURFACE_GLASS_HIGH
        const val SURFACE_GROUP = 0x5C111319
        const val SURFACE_CARD = TvDesignTokens.SURFACE_GLASS_LOW
        const val OPAQUE_SURFACE = TvDesignTokens.BG_ELEVATED
        const val CARD_PLACEHOLDER = TvDesignTokens.BG_ELEVATED

        // Apple TV+ & Infuse pearl typography & focus tokens (>15:1 contrast without glare)
        const val TEXT = TvDesignTokens.TEXT_PRIMARY
        const val TEXT_SECONDARY = TvDesignTokens.TEXT_SECONDARY
        const val MUTED = 0xFF9AA0AE.toInt()
        const val FOCUS = TvDesignTokens.FOCUS_FILL_PEARL
        const val FOCUS_TEXT = TvDesignTokens.TEXT_ON_FOCUS
        const val FOCUS_HALO = TvDesignTokens.FOCUS_HALO
        const val FOCUS_GRADIENT_TOP = TvDesignTokens.FOCUS_GRADIENT_TOP
        const val FOCUS_GRADIENT_BOTTOM = TvDesignTokens.FOCUS_GRADIENT_BOTTOM
        const val FOCUS_STROKE = TvDesignTokens.FOCUS_RIM_WHITE

        // 3-state control hierarchy: Rest / Selected-Unfocused / Focused
        const val REST_SURFACE = TvDesignTokens.REST_SURFACE
        const val REST_STROKE = TvDesignTokens.REST_STROKE
        const val SELECTED_UNFOCUSED = TvDesignTokens.SELECTED_UNFOCUSED
        const val SELECTED_UNFOCUSED_STROKE = TvDesignTokens.SELECTED_UNFOCUSED_STROKE

        // Apple TV+ & Infuse 10-foot corner radii (dp) and typography floors (sp)
        const val RADIUS_CARD_DP = TvDesignTokens.RADIUS_CARD_DP
        const val RADIUS_PILL_DP = TvDesignTokens.RADIUS_PILL_DP
        const val RADIUS_MODAL_DP = TvDesignTokens.RADIUS_MODAL_DP
        const val TEXT_CAPTION_SP = TvDesignTokens.CAPTION_META_SP
        const val TEXT_BODY_SP = TvDesignTokens.BODY_PRIMARY_SP
        const val TEXT_TITLE_SP = 22f
    }
}
