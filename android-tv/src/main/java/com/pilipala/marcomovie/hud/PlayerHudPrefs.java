package com.pilipala.marcomovie.hud;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Device-local preferences for player HUD & touch gesture behavior.
 *
 * <p>Stored in a dedicated {@link SharedPreferences} file ({@value #PREFS_FILE}) so that {@code
 * Prefs.java} and the 46-key cross-device backup schema table remain 100% invariant.
 */
public final class PlayerHudPrefs {
    public static final String PREFS_FILE = "marco_player_hud";

    // Snake_case keys aligned with shared/ui-spec/player-hud-spec.md.
    public static final String KEY_DOUBLE_TAP_CENTER = "player_double_tap_center";
    public static final String KEY_DOUBLE_TAP_SIDES = "player_double_tap_sides";
    public static final String KEY_LONG_PRESS_RESTORE_MODE = "player_long_press_restore_mode";
    public static final String KEY_START_SPEC_HUD = "player_start_spec_hud";
    public static final String KEY_SLIM_PROGRESS = "player_slim_progress";
    public static final String KEY_SKIP_COUNTDOWN = "player_skip_countdown";
    public static final String KEY_SKIP_INTRO_ENABLED = "player_skip_intro_enabled";
    public static final String KEY_SKIP_OUTRO_ENABLED = "player_skip_outro_enabled";

    public static final String CENTER_PLAY_PAUSE = "play_pause";
    public static final String CENTER_FULLSCREEN = "fullscreen";
    public static final String CENTER_NONE = "none";

    public static final String SIDES_SEEK_5S = "seek_5s";
    public static final String SIDES_SEEK_10S = "seek_10s";
    public static final String SIDES_SEEK_15S = "seek_15s";
    public static final String SIDES_PLAY_PAUSE = "play_pause";

    public static final String RESTORE_PREVIOUS = "previous";
    public static final String RESTORE_ONE_X = "1.0x";

    private PlayerHudPrefs() {}

    public static SharedPreferences open(Context context) {
        if (context == null) return null;
        try {
            return context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String normalizeDoubleTapCenter(String raw) {
        if (CENTER_FULLSCREEN.equals(raw)) return CENTER_FULLSCREEN;
        if (CENTER_NONE.equals(raw)) return CENTER_NONE;
        return CENTER_PLAY_PAUSE;
    }

    public static String normalizeDoubleTapSides(String raw) {
        if (SIDES_SEEK_5S.equals(raw)) return SIDES_SEEK_5S;
        if (SIDES_SEEK_15S.equals(raw)) return SIDES_SEEK_15S;
        if (SIDES_PLAY_PAUSE.equals(raw)) return SIDES_PLAY_PAUSE;
        return SIDES_SEEK_10S;
    }

    public static String normalizeLongPressRestoreMode(String raw) {
        if (RESTORE_ONE_X.equals(raw)) return RESTORE_ONE_X;
        return RESTORE_PREVIOUS;
    }

    public static boolean isStartSpecHudEnabled(Context context) {
        SharedPreferences sp = open(context);
        return sp == null || sp.getBoolean(KEY_START_SPEC_HUD, true);
    }

    public static void setStartSpecHudEnabled(Context context, boolean enabled) {
        SharedPreferences sp = open(context);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_START_SPEC_HUD, enabled).apply();
    }

    public static boolean isSlimProgressEnabled(Context context) {
        SharedPreferences sp = open(context);
        return sp == null || sp.getBoolean(KEY_SLIM_PROGRESS, true);
    }

    public static void setSlimProgressEnabled(Context context, boolean enabled) {
        SharedPreferences sp = open(context);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_SLIM_PROGRESS, enabled).apply();
    }

    public static boolean isSkipCountdownEnabled(Context context) {
        SharedPreferences sp = open(context);
        return sp != null && sp.getBoolean(KEY_SKIP_COUNTDOWN, false);
    }

    public static void setSkipCountdownEnabled(Context context, boolean enabled) {
        SharedPreferences sp = open(context);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_SKIP_COUNTDOWN, enabled).apply();
    }

    public static boolean isSkipIntroEnabled(Context context) {
        SharedPreferences sp = open(context);
        return sp == null || sp.getBoolean(KEY_SKIP_INTRO_ENABLED, true);
    }

    public static void setSkipIntroEnabled(Context context, boolean enabled) {
        SharedPreferences sp = open(context);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_SKIP_INTRO_ENABLED, enabled).apply();
    }

    public static boolean isSkipOutroEnabled(Context context) {
        SharedPreferences sp = open(context);
        return sp == null || sp.getBoolean(KEY_SKIP_OUTRO_ENABLED, true);
    }

    public static void setSkipOutroEnabled(Context context, boolean enabled) {
        SharedPreferences sp = open(context);
        if (sp == null) return;
        sp.edit().putBoolean(KEY_SKIP_OUTRO_ENABLED, enabled).apply();
    }

    public static String skipAutoModeLabel(boolean countdownEnabled) {
        return countdownEnabled ? "3 秒可取消倒计时" : "静默跳过（3 秒内按 OK 返回）";
    }

    public static String longPressRestoreLabel(String mode) {
        return RESTORE_ONE_X.equals(normalizeLongPressRestoreMode(mode)) ? "固定恢复 1.0×" : "恢复长按前倍速";
    }
}
