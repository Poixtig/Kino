package com.pilipala.marcomovie;

import android.content.Context;

/**
 * TV-only visual design tokens tuned for 10-foot living-room viewing and Mini LED anti-blooming.
 * Persistence and device policy are supplied by the host.
 */
final class TvV17Theme {
    // 4-tier anti-blooming obsidian surface hierarchy (avoids pure #000000 local-dimming haloing)
    static final int BACKGROUND = 0xff0d1017;
    static final int SURFACE = 0xe8141822;
    static final int SURFACE_GROUP = 0x56141822;
    static final int SURFACE_CARD = 0x801a202c;
    static final int OPAQUE_SURFACE = 0xff171c27;
    static final int CARD_PLACEHOLDER = 0xff1d2433;

    // Soft pearl typography & focus tokens (>14:1 contrast without dark-room glare)
    static final int TEXT = 0xffeceff4;
    static final int TEXT_SECONDARY = 0xffc6cedb;
    static final int MUTED = 0xff98a3b5;
    static final int FOCUS = 0xffeaf0f8;
    static final int FOCUS_TEXT = 0xff0e1118;
    static final int FOCUS_HALO = 0xffe4eaf2;
    static final int FOCUS_GRADIENT_TOP = 0xf4eff3f9;
    static final int FOCUS_GRADIENT_BOTTOM = 0xe6dde4f0;
    static final int FOCUS_STROKE = 0xffdde3ee;

    // 3-state control hierarchy: Rest / Selected-Unfocused / Focused
    static final int REST_SURFACE = 0x1effffff;
    static final int REST_STROKE = 0x28ffffff;
    static final int SELECTED_UNFOCUSED = 0x36ffffff;
    static final int SELECTED_UNFOCUSED_STROKE = 0x5ce8ecf2;

    // Unified corner radii (dp) and 10-foot typography floors (sp)
    static final int RADIUS_CARD_DP = 12;
    static final int RADIUS_PILL_DP = 18;
    static final int RADIUS_MODAL_DP = 24;
    static final float TEXT_CAPTION_SP = 12f;
    static final float TEXT_BODY_SP = 14.5f;
    static final float TEXT_TITLE_SP = 22f;

    final float densityScale;
    final float ambientStrength;
    final boolean reducedMotion;
    final boolean reducedTransparency;

    TvV17Theme(
            float densityScale,
            float ambientStrength,
            boolean reducedMotion,
            boolean reducedTransparency) {
        this.densityScale = Math.max(.75f, Math.min(1.4f, densityScale));
        this.ambientStrength = Math.max(0f, Math.min(1f, ambientStrength));
        this.reducedMotion = reducedMotion;
        this.reducedTransparency = reducedTransparency;
    }

    int dp(Context context, float value) {
        return Math.round(
                value * densityScale * context.getResources().getDisplayMetrics().density);
    }
}
