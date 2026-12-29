// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Single Source of Truth for Kino Design System 2.0 (Obsidian Cinema × Apple TV+ Liquid Glass).
 *
 * Tuned for 10-foot living-room legibility, high-contrast dark-screen anti-blooming (avoids pure #000000 haloing and
 * saturated full-screen glows), and 60fps 32-bit Android TV hardware (elevation = 0f, zero per-frame
 * allocations, and opaque/high-opacity fallbacks on weak GPUs).
 *
 * Design notes informed by open-source TV media benchmarks:
 * - Wholphin (#1989): progress bar uses a dark translucent track separated from the white focus rim.
 * - Wholphin (#1563) & Moonfin: tabular numerals + two-column metadata alignment.
 * - Arctic Fuse 2 / Nimbus & tvOS Liquid Glass: dual-axis edge-to-edge hero scrims + flat layers.
 */
internal object TvDesignTokens {
    // ── 1. Obsidian Cinema Palette (ARGB Int) ────────────────────────────────
    const val BG_CANVAS: Int = 0xFF08090D.toInt()
    const val BG_ELEVATED: Int = 0xFF111319.toInt()

    const val SURFACE_GLASS_LOW: Int = 0xB80E1016.toInt()   // 72% secondary pills / resting tags
    const val SURFACE_GLASS_MID: Int = 0xD612151D.toInt()   // 84% modals / side drawers / HUD island
    const val SURFACE_GLASS_HIGH: Int = 0xEC161922.toInt()  // 92.5% low-RAM / no-blur fallback

    const val STROKE_HAIRLINE: Int = 0x1CFFFFFF             // 11% quiet hairline (Apple HIG restraint)
    const val STROKE_SPECULAR: Int = 0x42FFFFFF             // 26% top specular / active border
    const val STROKE_STRONG: Int = 0x62F2F4F8               // 38% selected-but-unfocused rim

    const val FOCUS_FILL_PEARL: Int = 0xFFF8FAFC.toInt()    // crisp pearl solid focus fill
    const val FOCUS_HALO: Int = 0xFFF2F4F8.toInt()          // subtle pearl halo tint
    const val FOCUS_GRADIENT_TOP: Int = 0xFFFFFFFF.toInt()
    const val FOCUS_GRADIENT_BOTTOM: Int = 0xF2EEF1F6.toInt()
    const val FOCUS_RIM_WHITE: Int = 0xFFFFFFFF.toInt()     // 2.5dp media card focus border

    const val TEXT_PRIMARY: Int = 0xFFF5F7FA.toInt()
    const val TEXT_SECONDARY: Int = 0xC2FFFFFF.toInt()      // 76% white (11.2:1 on canvas)
    const val TEXT_TERTIARY: Int = 0x8AFFFFFF.toInt()       // 54% white (6.06:1 on canvas, AA+ 10ft floor)
    const val TEXT_ON_FOCUS: Int = 0xFF090B0F.toInt()

    const val REST_SURFACE: Int = 0x1BFFFFFF
    const val REST_STROKE: Int = STROKE_HAIRLINE
    const val SELECTED_UNFOCUSED: Int = 0x34FFFFFF
    const val SELECTED_UNFOCUSED_STROKE: Int = STROKE_STRONG

    const val ACCENT_HDR_GOLD: Int = 0xFFFFD84A.toInt()     // 4K / DV / rating / secondary sub
    const val ACCENT_DANGER: Int = 0xFFE5484D.toInt()       // destructive focus cue only
    const val ACCENT_LIVE_DOT: Int = 0xFF34D399.toInt()     // subtle online/sync status dot

    // Progress bar & watched badge (Wholphin #1989 + DexHub high-contrast separation)
    const val PROGRESS_TRACK: Int = 0xA608090D.toInt()
    const val PROGRESS_FILL: Int = 0xFFF5F7FA.toInt()
    const val WATCHED_CHECK_BG: Int = 0xE6E5484D.toInt()
    const val WATCHED_CHECK_FG: Int = 0xFFFFFFFF.toInt()

    // Subtle obsidian ambient defaults (low-saturation anti-blooming)
    const val AMBIENT_DEFAULT_LEFT: Int = 0xFF111520.toInt()
    const val AMBIENT_DEFAULT_RIGHT: Int = 0xFF15121D.toInt()

    // Glass tier gradient endpoints (consumed by TvGlassTier)
    const val GLASS_MINIMAL_TOP: Int = 0xF4161922.toInt()
    const val GLASS_MINIMAL_BOTTOM: Int = 0xF40E1016.toInt()
    const val GLASS_CINEMA_ELEV_TOP: Int = 0xD212151D.toInt()
    const val GLASS_CINEMA_ELEV_BOTTOM: Int = 0xC20C0E14.toInt()
    const val GLASS_CINEMA_TOP: Int = 0xBC12151D.toInt()
    const val GLASS_CINEMA_BOTTOM: Int = 0xAC0C0E14.toInt()
    const val GLASS_BALANCED_ELEV_TOP: Int = 0xE412151D.toInt()
    const val GLASS_BALANCED_ELEV_BOTTOM: Int = 0xD80C0E14.toInt()
    const val GLASS_BALANCED_TOP: Int = 0xD212151D.toInt()
    const val GLASS_BALANCED_BOTTOM: Int = 0xC40C0E14.toInt()
    const val GLASS_PANEL_CINEMA_TOP: Int = 0xE612151D.toInt()
    const val GLASS_PANEL_CINEMA_BOTTOM: Int = 0xDC08090D.toInt()
    const val GLASS_PANEL_BALANCED_TOP: Int = 0xEE161922.toInt()
    const val GLASS_PANEL_BALANCED_BOTTOM: Int = 0xE60E1016.toInt()

    // ── 2. 10-Foot Typography Scale (sp) ─────────────────────────────────────
    const val DISPLAY_HERO_SP: Float = 34f
    const val TITLE_SCREEN_SP: Float = 24f
    const val TITLE_SECTION_SP: Float = 17f
    const val BODY_PRIMARY_SP: Float = 14.5f
    const val LABEL_PILL_SP: Float = 13.5f
    const val CAPTION_META_SP: Float = 12f
    const val TABULAR_NUMS_FEATURE: String = "tnum"

    // ── 3. Spacing Grid & Overscan Safe Area (dp) ────────────────────────────
    const val SAFE_HORIZONTAL_DP: Int = 48
    const val SAFE_VERTICAL_DP: Int = 28
    const val SPACE_XS_DP: Int = 8
    const val SPACE_SM_DP: Int = 12
    const val SPACE_MD_DP: Int = 16
    const val SPACE_LG_DP: Int = 20
    const val SPACE_XL_DP: Int = 24
    const val SPACE_2XL_DP: Int = 32
    const val CARD_GAP_DP: Int = 18

    const val DRAWER_WIDTH_DP: Int = 400
    const val DRAWER_MARGIN_DP: Int = 16
    const val MODAL_ROW_HEIGHT_DP: Int = 50
    const val SETTING_ROW_HEIGHT_DP: Int = 54
    const val PROGRESS_HEIGHT_DP: Float = 3f
    const val PROGRESS_INSET_DP: Float = 6f
    const val SEARCH_SIDEBAR_WIDTH_DP: Int = 360

    // ── 4. Four-Tier Corner Radii (dp) ───────────────────────────────────────
    const val RADIUS_BADGE_DP: Int = 6
    const val RADIUS_CARD_DP: Int = 16
    const val RADIUS_PILL_DP: Int = 22
    const val RADIUS_MODAL_DP: Int = 24

    // ── 5. Focus Motion & Choreography ───────────────────────────────────────
    const val TV_SPRING_FREQ: Float = 21.0f
    const val TV_SPRING_DAMPING: Float = 0.82f
    const val TV_SPRING_THRESH: Float = 0.002f
    const val MEDIA_CARD_SCALE: Float = 1.08f
    const val MEDIA_CARD_LIFT_DP: Float = -2f
    const val PILL_FOCUS_SCALE: Float = 1.04f
    const val ROW_FOCUS_SCALE: Float = 1.02f
    const val FOCUS_STROKE_DP: Float = 2.5f
    const val HERO_CROSSFADE_MS: Long = 280L
    const val MAX_HERO_BADGES: Int = 4

    // ── 6. Shared Helpers (Zero Allocation After Creation) ───────────────────
    @JvmStatic
    fun dp(context: Context, valueDp: Float): Int =
        (valueDp * context.resources.displayMetrics.density).roundToInt()

    @JvmStatic
    fun applyTabularNums(view: TextView?) {
        if (view != null && Build.VERSION.SDK_INT >= 21) {
            view.fontFeatureSettings = TABULAR_NUMS_FEATURE
        }
    }

    /** Apple TV+ left-to-right readability scrim over full-bleed hero fanart. */
    @JvmStatic
    fun createHeroHorizontalScrim(): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(
                0xEE08090D.toInt(),
                0xBC08090D.toInt(),
                0x4808090D,
                Color.TRANSPARENT,
            ),
        )

    /** Apple TV+ bottom-to-top anchor scrim melting hero fanart into BG_CANVAS. */
    @JvmStatic
    fun createHeroVerticalScrim(): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                BG_CANVAS,
                0xD608090D.toInt(),
                0x5208090D,
                Color.TRANSPARENT,
            ),
        )

    /** Soft bottom card scrim ensuring poster captions and progress bars stay legible. */
    @JvmStatic
    fun createCardBottomScrim(cornerRadiusPx: Float): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xD808090D.toInt(), 0x5A08090D, Color.TRANSPARENT),
        ).apply {
            cornerRadii = floatArrayOf(
                0f, 0f, 0f, 0f,
                cornerRadiusPx, cornerRadiusPx, cornerRadiusPx, cornerRadiusPx,
            )
        }
}
