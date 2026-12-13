package com.pilipala.marcomovie;

import android.content.Context;

/** TV-only visual values. Persistence and device policy are supplied by the host. */
final class TvV17Theme {
    static final int BACKGROUND = 0xff080a0f;
    static final int SURFACE = 0xe612161f;
    static final int SURFACE_GROUP = 0x5212161f;
    static final int SURFACE_CARD = 0x78181d28;
    static final int OPAQUE_SURFACE = 0xff161b26;
    static final int CARD_PLACEHOLDER = 0xff1c2230;
    static final int TEXT = 0xfff5f5f7;
    static final int MUTED = 0xff9ca3af;
    static final int FOCUS = 0xfff5f5f7;
    static final int FOCUS_TEXT = 0xff0d0f14;
    static final int SELECTED_UNFOCUSED = 0x34ffffff;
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
