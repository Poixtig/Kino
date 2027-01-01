// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.content.Context
import android.content.SharedPreferences
import com.poixtig.kino.Prefs
import com.poixtig.kino.SubtitleOverlayView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Type-safe, immutable snapshot of Kino's core playback, subtitle, search, and runtime settings.
 * Eliminates ad-hoc untyped `SharedPreferences` string lookups and duplicated default constants.
 */
data class KinoAppSettings(
    val playerEngine: Int = 0,
    val decoderMode: Int = 0,
    val aspectMode: Int = 0,
    val playSpeed: Float = 1.0f,
    val repeatMode: Int = 0,
    val bufferSeconds: Int = 15,
    val softwareAudio: Boolean = false,
    val preferAac: Boolean = false,
    val tunneledPlayback: Boolean = false,
    val hdrToneMapping: Boolean = true,
    val anime4kEnabled: Boolean = false,
    val audioEffect: Int = 0,
    val pictureEffect: Int = 0,
    val loudnessBoost: Int = 0,
    val autoNext: Boolean = true,
    val skipIntroSeconds: Int = 0,
    val skipOutroSeconds: Int = 0,
    val subtitleSizeSp: Int = SubtitleOverlayView.DEFAULT_SIZE,
    val subtitleBottomPct: Int = SubtitleOverlayView.DEFAULT_BOTTOM_DP,
    val subtitleStyle: Int = SubtitleOverlayView.DEFAULT_STYLE,
    val subtitleWeight: Int = SubtitleOverlayView.DEFAULT_WEIGHT,
    val subtitleOffsetX: Int = 0,
    val danmakuDefault: Boolean = true,
    val searchThreads: Int = 8,
    val searchTimeoutSeconds: Int = 10,
    val searchExactMatch: Boolean = false,
    val homeColumns: Int = 5,
    val uiScalePercent: Int = 100,
    val tvFocusSound: Boolean = true,
    val tvPlayerStyle: Int = 0,
    val tvPauseScreensaver: Boolean = true,
    val reducedTransparency: Boolean = false,
    val episodesDescending: Boolean = false,
    val playerPrewarm: Boolean = true,
    val rustStreamEngine: Boolean = false,
    val isoDvP7ToP81: Boolean = true,
    val autoFrameRateMode: Int = 0,
    val nativePythonEnabled: Boolean = true,
    val mediaCacheMb: Int = 512,
)

/**
 * Reactive, type-safe settings repository backed by [SharedPreferences].
 * Automatically synchronizes with legacy direct `SharedPreferences` edits via
 * [SharedPreferences.OnSharedPreferenceChangeListener] so migration can proceed incrementally.
 */
object KinoSettingsRepository {
    private val _settings = MutableStateFlow(KinoAppSettings())

    @Volatile
    private var boundPrefs: SharedPreferences? = null

    @Volatile
    private var boundAppContext: Context? = null

    @JvmStatic
    fun appContextOrNull(): Context? = boundAppContext

    private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, _ ->
        _settings.value = readSnapshot(sp)
    }

    @JvmStatic
    val settings: StateFlow<KinoAppSettings> = _settings.asStateFlow()

    @JvmStatic
    fun bindPreferences(sp: SharedPreferences): SharedPreferences {
        val existing = boundPrefs
        if (existing === sp) return existing
        return synchronized(this) {
            boundPrefs?.let { old ->
                if (old === sp) return old
                try {
                    old.unregisterOnSharedPreferenceChangeListener(changeListener)
                } catch (_: Throwable) {
                }
            }
            _settings.value = readSnapshot(sp)
            sp.registerOnSharedPreferenceChangeListener(changeListener)
            boundPrefs = sp
            sp
        }
    }

    @JvmStatic
    fun bind(context: Context): SharedPreferences {
        val app = context.applicationContext
        if (boundAppContext == null) boundAppContext = app
        val existing = boundPrefs
        if (existing != null) return existing
        val sp = app.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
        return bindPreferences(sp)
    }

    @JvmStatic
    fun current(context: Context? = null): KinoAppSettings {
        if (boundPrefs == null && context != null) {
            bind(context)
        }
        return _settings.value
    }

    @JvmStatic
    fun readSnapshot(sp: SharedPreferences): KinoAppSettings {
        val dvP7ToP81 = sp.getBoolean(Prefs.ISO_DV_P7_TO_P81, true)
        com.poixtig.kino.media.KinoIsoEngine.dvP7ToP81Enabled = dvP7ToP81
        val afrMode = sp.getInt(Prefs.AUTO_FRAME_RATE_MODE, 0).coerceIn(0, 2)
        com.poixtig.kino.KinoAutoFrameRateController.mode = afrMode
        return KinoAppSettings(
        playerEngine = sp.getInt(Prefs.PLAYER_ENGINE, 0),
        decoderMode = sp.getInt(Prefs.DECODER_MODE, 0),
        aspectMode = sp.getInt(Prefs.ASPECT, 0),
        playSpeed = sp.getFloat(Prefs.PLAY_SPEED, 1.0f).coerceIn(0.25f, 4.0f),
        repeatMode = sp.getInt(Prefs.REPEAT_MODE, 0).coerceIn(0, 2),
        bufferSeconds = sp.getInt(Prefs.BUFFER_SECONDS, 15).coerceIn(3, 120),
        softwareAudio = sp.getBoolean(Prefs.SOFTWARE_AUDIO, false),
        preferAac = sp.getBoolean(Prefs.PREFER_AAC, false),
        tunneledPlayback = sp.getBoolean(Prefs.TUNNELED_PLAYBACK, false),
        hdrToneMapping = sp.getBoolean(Prefs.HDR_TONE_MAPPING, true),
        anime4kEnabled = sp.getBoolean(Prefs.ANIME4K_ENABLED, false),
        audioEffect = sp.getInt(Prefs.AUDIO_EFFECT, 0),
        pictureEffect = sp.getInt(Prefs.PICTURE_EFFECT, 0),
        loudnessBoost = sp.getInt(Prefs.LOUDNESS_BOOST, 0),
        autoNext = sp.getBoolean(Prefs.AUTO_NEXT, true),
        skipIntroSeconds = sp.getInt(Prefs.SKIP_INTRO, 0).coerceIn(0, 600),
        skipOutroSeconds = sp.getInt(Prefs.SKIP_OUTRO, 0).coerceIn(0, 600),
        subtitleSizeSp = Prefs.clampSubtitleSize(sp.getInt(Prefs.SUBTITLE_SIZE, SubtitleOverlayView.DEFAULT_SIZE)),
        subtitleBottomPct = Prefs.clampSubtitleBottom(sp.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP)),
        subtitleStyle = Prefs.clampSubtitleStyle(sp.getInt(Prefs.SUBTITLE_STYLE, SubtitleOverlayView.DEFAULT_STYLE)),
        subtitleWeight = Prefs.clampSubtitleWeight(sp.getInt(Prefs.SUBTITLE_WEIGHT, SubtitleOverlayView.DEFAULT_WEIGHT)),
        subtitleOffsetX = Prefs.clampSubtitleOffsetX(sp.getInt(Prefs.SUBTITLE_OFFSET_X, 0)),
        danmakuDefault = sp.getBoolean(Prefs.DANMAKU_DEFAULT, true),
        searchThreads = sp.getInt(Prefs.SEARCH_THREADS, 8).coerceIn(1, 24),
        searchTimeoutSeconds = sp.getInt(Prefs.SEARCH_TIMEOUT, 10).coerceIn(3, 60),
        searchExactMatch = sp.getBoolean(Prefs.SEARCH_EXACT_MATCH, false),
        homeColumns = sp.getInt(Prefs.HOME_COLUMNS, 5).coerceIn(4, 8),
        uiScalePercent = sp.getInt(Prefs.UI_SCALE_PERCENT, 100).coerceIn(75, 135),
        tvFocusSound = sp.getBoolean(Prefs.TV_FOCUS_SOUND, true),
        tvPlayerStyle = sp.getInt(Prefs.TV_PLAYER_STYLE, 0),
        tvPauseScreensaver = sp.getBoolean(Prefs.TV_PAUSE_SCREENSAVER, true),
        reducedTransparency = sp.getBoolean(Prefs.REDUCED_TRANSPARENCY, false),
        episodesDescending = sp.getBoolean(Prefs.EPISODES_DESCENDING, false),
        playerPrewarm = sp.getBoolean(Prefs.PLAYER_PREWARM, true),
        rustStreamEngine = sp.getBoolean(Prefs.RUST_STREAM_ENGINE, false),
        isoDvP7ToP81 = dvP7ToP81,
        autoFrameRateMode = afrMode,
        nativePythonEnabled = sp.getBoolean(Prefs.NATIVE_PYTHON_ENABLED, true),
        mediaCacheMb = sp.getInt(Prefs.MEDIA_CACHE_MB, 512).coerceIn(0, 4096),
        )
    }

    @JvmStatic
    fun setPlaySpeed(context: Context, speed: Float): Float {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        bind(context).edit().putFloat(Prefs.PLAY_SPEED, clamped).apply()
        return clamped
    }

    @JvmStatic
    fun setRepeatMode(context: Context, mode: Int): Int {
        val clamped = mode.coerceIn(0, 2)
        bind(context).edit().putInt(Prefs.REPEAT_MODE, clamped).apply()
        return clamped
    }

    @JvmStatic
    fun setAudioEffect(context: Context, effect: Int) {
        bind(context).edit().putInt(Prefs.AUDIO_EFFECT, effect).apply()
    }

    @JvmStatic
    fun setLoudnessBoost(context: Context, boostDb: Int): Int {
        val clamped = boostDb.coerceIn(0, 15)
        bind(context).edit().putInt(Prefs.LOUDNESS_BOOST, clamped).apply()
        return clamped
    }

    @JvmStatic
    fun setPictureEffect(context: Context, effect: Int) {
        bind(context).edit().putInt(Prefs.PICTURE_EFFECT, effect).apply()
    }

    @JvmStatic
    fun setSubtitleSizeSp(context: Context, sizeSp: Int): Int {
        val clamped = Prefs.clampSubtitleSize(sizeSp)
        bind(context).edit().putInt(Prefs.SUBTITLE_SIZE, clamped).apply()
        return clamped
    }

    @JvmStatic
    fun setSubtitleBottomPct(context: Context, bottomPct: Int): Int {
        val clamped = Prefs.clampSubtitleBottom(bottomPct)
        bind(context).edit().putInt(Prefs.SUBTITLE_BOTTOM, clamped).apply()
        return clamped
    }

    @JvmStatic
    fun setSubtitleStyle(context: Context, style: Int): Int {
        val normalized = Prefs.clampSubtitleStyle(((style % 8) + 8) % 8)
        bind(context).edit().putInt(Prefs.SUBTITLE_STYLE, normalized).apply()
        return normalized
    }

    @JvmStatic
    fun setDanmakuDefault(context: Context, enabled: Boolean) {
        bind(context).edit().putBoolean(Prefs.DANMAKU_DEFAULT, enabled).apply()
    }

    @JvmStatic
    fun setUiScalePercent(context: Context, percent: Int): Int {
        val clamped = percent.coerceIn(75, 135)
        bind(context).edit().putInt(Prefs.UI_SCALE_PERCENT, clamped).apply()
        return clamped
    }

    @JvmStatic
    fun setNativePythonEnabled(context: Context, enabled: Boolean) {
        bind(context).edit().putBoolean(Prefs.NATIVE_PYTHON_ENABLED, enabled).apply()
    }

    /**
     * Authorized single-point legacy SharedPreferences reader for one-time SQLite migration.
     */
    @JvmStatic
    fun readLegacyString(context: Context, key: String): String? =
        try {
            bind(context).getString(key, null)
        } catch (_: Throwable) {
            null
        }
}
