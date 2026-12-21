// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.content.Context
import android.content.SharedPreferences

/**
 * Device-local preferences for player HUD & touch gesture behavior.
 *
 * Stored in a dedicated [SharedPreferences] file ([PREFS_FILE]) so that `Prefs.java` and the
 * 46-key cross-device backup schema table remain 100% invariant.
 */
object PlayerHudPrefs {
    const val PREFS_FILE = "marco_player_hud"

    // Snake_case keys aligned with shared/ui-spec/player-hud-spec.md.
    const val KEY_DOUBLE_TAP_CENTER = "player_double_tap_center"
    const val KEY_DOUBLE_TAP_SIDES = "player_double_tap_sides"
    const val KEY_LONG_PRESS_RESTORE_MODE = "player_long_press_restore_mode"
    const val KEY_START_SPEC_HUD = "player_start_spec_hud"
    const val KEY_SLIM_PROGRESS = "player_slim_progress"
    const val KEY_SKIP_COUNTDOWN = "player_skip_countdown"
    const val KEY_SKIP_INTRO_ENABLED = "player_skip_intro_enabled"
    const val KEY_SKIP_OUTRO_ENABLED = "player_skip_outro_enabled"

    const val CENTER_PLAY_PAUSE = "play_pause"
    const val CENTER_FULLSCREEN = "fullscreen"
    const val CENTER_NONE = "none"

    const val SIDES_SEEK_5S = "seek_5s"
    const val SIDES_SEEK_10S = "seek_10s"
    const val SIDES_SEEK_15S = "seek_15s"
    const val SIDES_PLAY_PAUSE = "play_pause"

    const val RESTORE_PREVIOUS = "previous"
    const val RESTORE_ONE_X = "1.0x"

    @JvmStatic
    fun open(context: Context?): SharedPreferences? {
        if (context == null) return null
        return try {
            context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun normalizeDoubleTapCenter(raw: String?): String = when (raw) {
        CENTER_FULLSCREEN -> CENTER_FULLSCREEN
        CENTER_NONE -> CENTER_NONE
        else -> CENTER_PLAY_PAUSE
    }

    @JvmStatic
    fun normalizeDoubleTapSides(raw: String?): String = when (raw) {
        SIDES_SEEK_5S -> SIDES_SEEK_5S
        SIDES_SEEK_15S -> SIDES_SEEK_15S
        SIDES_PLAY_PAUSE -> SIDES_PLAY_PAUSE
        else -> SIDES_SEEK_10S
    }

    @JvmStatic
    fun normalizeLongPressRestoreMode(raw: String?): String =
        if (RESTORE_ONE_X == raw) RESTORE_ONE_X else RESTORE_PREVIOUS

    @JvmStatic
    fun isStartSpecHudEnabled(context: Context?): Boolean {
        val sp = open(context)
        return sp == null || sp.getBoolean(KEY_START_SPEC_HUD, true)
    }

    @JvmStatic
    fun setStartSpecHudEnabled(context: Context?, enabled: Boolean) {
        open(context)?.edit()?.putBoolean(KEY_START_SPEC_HUD, enabled)?.apply()
    }

    @JvmStatic
    fun isSlimProgressEnabled(context: Context?): Boolean {
        val sp = open(context)
        return sp == null || sp.getBoolean(KEY_SLIM_PROGRESS, true)
    }

    @JvmStatic
    fun setSlimProgressEnabled(context: Context?, enabled: Boolean) {
        open(context)?.edit()?.putBoolean(KEY_SLIM_PROGRESS, enabled)?.apply()
    }

    @JvmStatic
    fun isSkipCountdownEnabled(context: Context?): Boolean {
        val sp = open(context)
        return sp != null && sp.getBoolean(KEY_SKIP_COUNTDOWN, false)
    }

    @JvmStatic
    fun setSkipCountdownEnabled(context: Context?, enabled: Boolean) {
        open(context)?.edit()?.putBoolean(KEY_SKIP_COUNTDOWN, enabled)?.apply()
    }

    @JvmStatic
    fun isSkipIntroEnabled(context: Context?): Boolean {
        val sp = open(context)
        return sp == null || sp.getBoolean(KEY_SKIP_INTRO_ENABLED, true)
    }

    @JvmStatic
    fun setSkipIntroEnabled(context: Context?, enabled: Boolean) {
        open(context)?.edit()?.putBoolean(KEY_SKIP_INTRO_ENABLED, enabled)?.apply()
    }

    @JvmStatic
    fun isSkipOutroEnabled(context: Context?): Boolean {
        val sp = open(context)
        return sp == null || sp.getBoolean(KEY_SKIP_OUTRO_ENABLED, true)
    }

    @JvmStatic
    fun setSkipOutroEnabled(context: Context?, enabled: Boolean) {
        open(context)?.edit()?.putBoolean(KEY_SKIP_OUTRO_ENABLED, enabled)?.apply()
    }

    @JvmStatic
    fun skipAutoModeLabel(countdownEnabled: Boolean): String =
        if (countdownEnabled) "3 秒可取消倒计时" else "静默跳过（3 秒内按 OK 返回）"

    @JvmStatic
    fun longPressRestoreLabel(mode: String?): String =
        if (RESTORE_ONE_X == normalizeLongPressRestoreMode(mode)) "固定恢复 1.0×" else "恢复长按前倍速"
}
