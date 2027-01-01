// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.net.URI
import java.util.LinkedHashSet
import java.util.Locale

/**
 * Centralized preference keys, default values, and backup/restore range validation. Pure JVM so
 * offline unit checks can verify every setting constraint without Android framework dependencies.
 */
object Prefs {
    const val FILE = "movie"

    // User-facing appearance & playback preferences included in backups.
    const val UI_SCALE_PERCENT = "ui_scale_percent"
    const val NAV_SCALE_PERCENT = "nav_scale_percent"
    const val TV_DOCK_POSITION = "tv_dock_position"
    const val TV_NAVIGATION_MODE = "tv_navigation_mode"
    const val TV_AMBIENT_PERCENT = "tv_ambient_percent"
    const val TV_BG_MODE = "tv_bg_mode"
    const val TV_GLOW_PRESET = "tv_glow_preset"
    const val TV_GLOW_COLOR_LEFT = "tv_glow_color_left"
    const val TV_GLOW_COLOR_RIGHT = "tv_glow_color_right"
    const val TV_PLAYER_STYLE = "tv_player_style"
    const val STARTUP_ANIMATION = "startup_animation"
    const val SHOW_HERO_BANNER = "show_hero_banner"
    const val HOME_AMBIENT = "home_ambient"
    const val HOME_COLUMNS = "home_columns"
    const val HOME_ROWS = "home_rows"
    const val HOME_SECTIONS = "home_sections"
    const val WALLPAPER_ENABLED = "wallpaper_enabled"
    const val WALLPAPER_DIM = "wallpaper_dim"
    const val REDUCED = "reduced"
    const val REDUCED_TRANSPARENCY = "reduced_transparency"
    const val PLAYER_ENGINE = "player_engine"
    const val VIDEO_OUTPUT = "video_output"
    const val DECODER_MODE = "decoder_mode"
    const val SOFTWARE_AUDIO = "software_audio"
    const val PREFER_AAC = "prefer_aac"
    const val ASPECT = "aspect"
    const val BUFFER_SECONDS = "buffer_seconds"
    const val PLAY_SPEED = "play_speed"
    const val TV_PAUSE_SCREENSAVER = "tv_pause_screensaver"
    const val TV_PLAYBACK_TITLE_LOGO_ENABLED = "tv_playback_title_logo_enabled"
    const val TV_PLAYBACK_TITLE_LOGO_MODE = "tv_playback_title_logo_mode"
    const val TV_PLAYBACK_TITLE_LOGO_POSITION = "tv_playback_title_logo_position"
    const val TV_PLAYBACK_TITLE_LOGO_SIZE = "tv_playback_title_logo_size"
    const val CLEAN_SOURCE_NAMES = "clean_source_names"
    const val AUTO_NEXT = "auto_next"
    const val REPEAT_MODE = "repeat_mode"
    const val SKIP_INTRO = "skip_intro"
    const val SKIP_OUTRO = "skip_outro"
    const val SUBTITLE_SIZE = "subtitle_size"
    const val SUBTITLE_SIZE_SP = SUBTITLE_SIZE
    const val SUBTITLE_BOTTOM = "subtitle_bottom"
    const val SUBTITLE_STYLE = "subtitle_style"
    const val SUBTITLE_BG_STYLE = SUBTITLE_STYLE
    const val SUBTITLE_WEIGHT = "subtitle_weight"
    const val SUBTITLE_OFFSET_X = "subtitle_offset_x"
    const val SKIP_INTRO_SECONDS = SKIP_INTRO
    const val SKIP_OUTRO_SECONDS = SKIP_OUTRO
    const val TUNNELED_PLAYBACK = "tunneled_playback"
    const val DANMAKU_DEFAULT = "danmaku_default"
    const val PICTURE_EFFECT = "picture_effect"
    const val AUDIO_EFFECT = "audio_effect"
    const val SEARCH_THREADS = "search_threads"
    const val SEARCH_TIMEOUT = "search_timeout"
    const val SEARCH_EXACT_MATCH = "search_exact_match"
    const val EPISODES_DESCENDING = "episodes_descending"
    const val LIVE_HIGH_QUALITY = "live_high_quality"
    const val LIVE_MERGE_SOURCES = "live_merge_sources"
    const val LIVE_DEINTERLACE_1080I = "live_deinterlace_1080i"
    const val TV_LIVE_TOP_RIGHT_CLOCK = "tv_live_top_right_clock"
    const val PLAYER_PREWARM = "player_prewarm"
    const val AUTO_PLAY_DETAIL = "auto_play_detail"

    // Runtime state & user data keys (excluded from settings-only reset/restore).
    const val ORIGIN = "origin"
    const val LIVE_URL = "live_url"
    const val LIVE_NAME = "live_name"
    const val LIVE_SOURCES_JSON = "live_sources_json"
    const val LIVE_UDPXY_URL = "live_udpxy_url"
    const val LIVE_EPG_URL = "live_epg_url"
    const val LIVE_STREAM_METRICS = "live_stream_metrics"
    const val LIVE_FAVORITE_CHANNELS = "live_favorite_channels"
    const val LIVE_BLOCKED_GROUPS = "live_blocked_groups"
    const val LIVE_LAST_SOURCE_URL = "live_last_source_url"
    const val SELECTED_SITE = "selected_site"
    const val PREFERRED_SITE = "preferred_site_identity"
    const val PRIMARY_SOURCES = "primary_source_identities"
    const val PREFERRED_LINE = "preferred_line"
    const val LOADING_SITE = "loading_site"
    const val EXPERIMENTAL_CSP = "experimental_csp"
    const val CATPAW_NODE_ENABLED = "catpaw_node_enabled"
    const val ONLY_ALLOW_HTTPS_PLUGINS = "only_allow_https_plugins"
    const val FAVORITES = "favorites"
    const val WATCH_HISTORY = "watch_history"
    const val GLOBAL_SEARCH_HISTORY = "global_search_history"
    const val PHONETIC_TITLES = "phonetic_titles"
    // Leave the unversioned derived cache untouched for rollback; never import it into V2.
    const val PHONETIC_PUBLIC_TITLES_V2 = "phonetic_public_titles_v2"

    // Multi-device cloud (WebDAV) & LAN sync keys (kept outside KEYS so UI reset preserves sync).
    const val WEBDAV_URL = "webdav_url"
    const val WEBDAV_USER = "webdav_user"
    const val WEBDAV_PASS = "webdav_pass"
    const val WEBDAV_AUTO = "webdav_auto"
    const val WEBDAV_SYNC_SUBS = "webdav_sync_subs"
    const val SYNC_TOMBSTONES = "sync_tombstones"
    const val SYNC_LAST_TIME = "sync_last_time"
    const val SYNC_LAST_STATUS = "sync_last_status"

    // Mobile iOS-aligned shell preferences (kept outside KEYS to preserve cross-device backup
    // schema table invariants).
    const val VIDEO_SKIP_RECORDS = "video_skip_records"
    const val VIDEO_SUBTITLE_RECORDS = "video_subtitle_records"
    const val VIDEO_EXTERNAL_SUBTITLES = "video_external_subtitles"
    const val VIDEO_AUDIO_RECORDS = "video_audio_records"
    const val AUDIO_TRACK_PREFERENCE = "audio_track_preference"
    const val PLAYER_ALWAYS_SHOW_CLOCK = "player_always_show_clock"
    const val TV_PLAYER_TOP_RIGHT_HUD = "tv_player_top_right_hud"
    const val TV_EPISODE_CARDS = "tv_episode_cards"
    const val TV_EPISODE_METADATA = "tv_episode_metadata"
    const val TV_DETAIL_ARTWORK = "tv_detail_artwork"
    const val TV_LIVE_TOOLBAR_ORDER = "tv_live_toolbar_order"
    const val TV_DISABLED_LIVE_FEEDS = "tv_disabled_live_feeds"
    const val TV_MPV_PASSTHROUGH = "tv_mpv_passthrough"
    const val TV_PLAYER_TOOLBAR_ORDER = "tv_player_toolbar_order"
    const val TV_SETTINGS_LAST_CATEGORY = "tv_settings_last_category"
    const val TV_GLASS_TIER = "tv_glass_tier"
    const val TV_FOCUS_SOUND = "tv_focus_sound"
    const val CAST_ENABLED = "cast_enabled"
    const val CRASH_LAST_EXIT_TS = "crash_last_exit_ts"
    const val ANIME4K_ENABLED = "anime4k_enabled"
    const val HDR_TONE_MAPPING = "hdr_tone_mapping"
    const val HLS_PROXY_ENABLED = "hls_proxy_enabled"
    const val HLS_AD_STRIP = "hls_ad_strip"
    const val MEDIA_CACHE_MB = "media_cache_mb"
    const val NETDISK_TRANSPORT_MODE = "netdisk_transport_mode"
    const val RUST_STREAM_ENGINE = "rust_stream_engine"
    const val ISO_DV_P7_TO_P81 = "iso_dv_p7_to_p81"
    const val AUTO_FRAME_RATE_MODE = "auto_frame_rate_mode"
    const val LOUDNESS_BOOST = "loudness_boost"
    const val WEBVIEW_JS_FALLBACK = "webview_js_fallback"
    const val QUICKJS_NG_BACKEND = "quickjs_ng_backend"
    const val NATIVE_PYTHON_ENABLED = "native_python_enabled"
    const val MPV_UNSAFE_DIRECT_CODECS = "mpv_unsafe_direct_codecs"
    const val SUBSCRIPTION_AUTO_UPDATE = "subscription_auto_update"
    const val COMPANION_AUTO_START = "companion_auto_start"
    const val SUBSCRIPTION_LAST_AUTO_UPDATE = "subscription_last_auto_update"
    const val SUBSCRIPTION_LAST_AUTO_STATUS = "subscription_last_auto_status"
    const val ACCOUNT_CONFIG_CENTER_KEY = "account_config_center_key"

    const val BG_MODE_ADAPTIVE = 0
    const val BG_MODE_GRADIENT = 1
    const val BG_MODE_WALLPAPER = 2
    const val BG_MODE_DARK = 3

    // Appearance & playback settings exported/restored in backups; update the Prefs.KEYS.length
    // assertion in ReviewFixChecks.java whenever keys are added or removed.
    @JvmField
    val KEYS: Array<String> = arrayOf(
        UI_SCALE_PERCENT,
        NAV_SCALE_PERCENT,
        TV_DOCK_POSITION,
        TV_NAVIGATION_MODE,
        TV_AMBIENT_PERCENT,
        TV_BG_MODE,
        TV_GLOW_PRESET,
        TV_GLOW_COLOR_LEFT,
        TV_GLOW_COLOR_RIGHT,
        TV_PLAYER_STYLE,
        STARTUP_ANIMATION,
        SHOW_HERO_BANNER,
        HOME_AMBIENT,
        HOME_COLUMNS,
        HOME_ROWS,
        HOME_SECTIONS,
        WALLPAPER_ENABLED,
        WALLPAPER_DIM,
        REDUCED,
        REDUCED_TRANSPARENCY,
        PLAYER_ENGINE,
        VIDEO_OUTPUT,
        DECODER_MODE,
        SOFTWARE_AUDIO,
        PREFER_AAC,
        TUNNELED_PLAYBACK,
        ASPECT,
        BUFFER_SECONDS,
        NETDISK_TRANSPORT_MODE,
        RUST_STREAM_ENGINE,
        PLAY_SPEED,
        AUTO_NEXT,
        REPEAT_MODE,
        SKIP_INTRO,
        SKIP_OUTRO,
        SUBTITLE_SIZE,
        SUBTITLE_BOTTOM,
        SUBTITLE_STYLE,
        SUBTITLE_WEIGHT,
        SUBTITLE_OFFSET_X,
        DANMAKU_DEFAULT,
        PICTURE_EFFECT,
        AUDIO_EFFECT,
        SEARCH_THREADS,
        SEARCH_TIMEOUT,
        EPISODES_DESCENDING,
        LIVE_HIGH_QUALITY,
        LIVE_MERGE_SOURCES,
        LIVE_DEINTERLACE_1080I,
    )

    private val BOOLEAN_KEYS: Set<String> = setOf(
        STARTUP_ANIMATION,
        SHOW_HERO_BANNER,
        HOME_AMBIENT,
        WALLPAPER_ENABLED,
        REDUCED,
        REDUCED_TRANSPARENCY,
        AUTO_NEXT,
        DANMAKU_DEFAULT,
        SOFTWARE_AUDIO,
        PREFER_AAC,
        TUNNELED_PLAYBACK,
        EPISODES_DESCENDING,
        LIVE_HIGH_QUALITY,
        LIVE_MERGE_SOURCES,
        LIVE_DEINTERLACE_1080I,
        TV_LIVE_TOP_RIGHT_CLOCK,
        ANIME4K_ENABLED,
        HDR_TONE_MAPPING,
        HLS_PROXY_ENABLED,
        HLS_AD_STRIP,
        PLAYER_PREWARM,
        AUTO_PLAY_DETAIL,
        WEBVIEW_JS_FALLBACK,
        QUICKJS_NG_BACKEND,
        NATIVE_PYTHON_ENABLED,
        SUBSCRIPTION_AUTO_UPDATE,
        ISO_DV_P7_TO_P81,
    )

    private val INT_RANGES: Map<String, IntArray> = mapOf(
        HOME_COLUMNS to intArrayOf(5, 8),
        NAV_SCALE_PERCENT to intArrayOf(85, 140),
        TV_DOCK_POSITION to intArrayOf(0, 1),
        TV_NAVIGATION_MODE to intArrayOf(0, 1),
        TV_AMBIENT_PERCENT to intArrayOf(0, 100),
        TV_BG_MODE to intArrayOf(0, 3),
        TV_GLOW_PRESET to intArrayOf(0, 6),
        TV_GLOW_COLOR_LEFT to intArrayOf(0, 0xFFFFFF),
        TV_GLOW_COLOR_RIGHT to intArrayOf(0, 0xFFFFFF),
        TV_PLAYER_STYLE to intArrayOf(0, 1),
        HOME_ROWS to intArrayOf(1, 4),
        HOME_SECTIONS to intArrayOf(0, 5),
        WALLPAPER_DIM to intArrayOf(0, 100),
        PLAYER_ENGINE to intArrayOf(0, 3),
        VIDEO_OUTPUT to intArrayOf(0, 1),
        DECODER_MODE to intArrayOf(0, 2),
        REPEAT_MODE to intArrayOf(0, 2),
        ASPECT to intArrayOf(0, 4),
        BUFFER_SECONDS to intArrayOf(15, 150),
        AUTO_FRAME_RATE_MODE to intArrayOf(0, 2),
        NETDISK_TRANSPORT_MODE to intArrayOf(0, 2),
        SKIP_INTRO to intArrayOf(0, 180),
        SKIP_OUTRO to intArrayOf(0, 180),
        SUBTITLE_SIZE to intArrayOf(25, 65),
        SUBTITLE_BOTTOM to intArrayOf(0, 180),
        SUBTITLE_STYLE to intArrayOf(0, 7),
        SUBTITLE_WEIGHT to intArrayOf(0, 100),
        SUBTITLE_OFFSET_X to intArrayOf(-100, 100),
        PICTURE_EFFECT to intArrayOf(0, 3),
        AUDIO_EFFECT to intArrayOf(0, 3),
        SEARCH_THREADS to intArrayOf(2, 8),
        SEARCH_TIMEOUT to intArrayOf(5, 30),
        MEDIA_CACHE_MB to intArrayOf(0, 1024),
        LOUDNESS_BOOST to intArrayOf(0, 15),
    )

    private val TV_TOOLBAR_ALLOWED_KEYS: Set<String> = setOf(
        "play-pause",
        "next-episode",
        "episodes",
        "subtitles",
        "audio-tracks",
        "lines",
        "danmaku",
        "speed",
        "aspect",
        "epg",
        "decoder",
        "sleep_timer",
        "skip-intro-tool",
        "skip-outro-tool",
        "more",
    )

    /** Unset mode preserves saved right/top placement; a fresh TV defaults to the left rail. */
    @JvmStatic
    fun useTvLeftDock(television: Boolean, hasLegacyPosition: Boolean, mode: Int): Boolean =
        television && (mode == 1 || (mode != 0 && mode != 1 && !hasLegacyPosition))

    @JvmStatic
    fun tvAmbientStrength(percent: Int): Float = percent.coerceIn(0, 100) / 100f

    @JvmStatic
    fun clampBgMode(mode: Int): Int = mode.coerceIn(BG_MODE_ADAPTIVE, BG_MODE_DARK)

    @JvmStatic
    fun clampGlowPreset(preset: Int): Int = preset.coerceIn(0, 6)

    @JvmStatic
    fun clampRgb24(rgb: Int): Int = rgb and 0xFFFFFF

    /** Resolves effective TV background mode with backward compatibility for legacy flags. */
    @JvmStatic
    fun resolveTvBgMode(
        hasExplicitMode: Boolean,
        explicitMode: Int,
        wallpaperEnabled: Boolean,
        homeAmbient: Boolean,
    ): Int {
        if (hasExplicitMode) return clampBgMode(explicitMode)
        if (wallpaperEnabled) return BG_MODE_WALLPAPER
        return if (homeAmbient) BG_MODE_ADAPTIVE else BG_MODE_DARK
    }

    /**
     * Validates a candidate setting from a backup payload. Returns a sanitized [Boolean],
     * [Float], or [Int] ready to store, or `null` if the key is unknown or the value is out of
     * range.
     */
    @JvmStatic
    fun sanitizeSetting(key: String?, value: Any?): Any? {
        if (key == null || value == null) return null
        if (UI_SCALE_PERCENT == key) {
            return if (value is Number) TvLayoutPolicy.percent(value.toInt()) else null
        }
        if (PLAY_SPEED == key) {
            if (value is Number) {
                val speed = value.toFloat()
                if (speed >= 0.5f && speed <= 2f) return speed
            }
            return null
        }
        if (BOOLEAN_KEYS.contains(key)) {
            return if (value is Boolean) value else null
        }
        val range = INT_RANGES[key]
        if (range == null || value !is Number) return null
        val n = value.toInt()
        return if (n in range[0]..range[1]) n else null
    }

    @JvmStatic
    fun clampWallpaperDim(dim: Int): Int = dim.coerceIn(0, 100)

    @JvmStatic
    fun clampSubtitleSize(size: Int): Int = size.coerceIn(25, 65)

    @JvmStatic
    fun clampSubtitleBottom(dp: Int): Int = dp.coerceIn(0, 180)

    @JvmStatic
    fun clampSubtitleStyle(style: Int): Int =
        when (style) {
            5 -> 2
            6 -> 3
            7 -> 4
            else -> style.coerceIn(0, 4)
        }

    @JvmStatic
    fun clampSubtitleWeight(weight: Int): Int = weight.coerceIn(0, 100)

    @JvmStatic
    fun clampSubtitleOffsetX(offset: Int): Int = offset.coerceIn(-100, 100)

    @JvmStatic
    fun clampNavScale(percent: Int): Int = percent.coerceIn(85, 140)

    @JvmStatic
    fun clampSubtitleBgStyle(style: Int): Int = clampSubtitleStyle(style)

    @JvmStatic
    fun clampSkipSeconds(seconds: Int): Int = seconds.coerceIn(0, 180)

    @JvmStatic
    fun clampSearchTimeoutSeconds(seconds: Int): Int = seconds.coerceIn(5, 30)

    @JvmStatic
    fun isBackupObject(format: String?, schema: String?, version: Int): Boolean =
        "Kino-1" == format ||
            ("kino-backup" == schema && (version == 0 || version == 1))

    @JvmStatic
    fun extractBackupConfigJson(raw: Any?): String? {
        if (raw == null) return null
        var text = (raw as? String)?.trim() ?: raw.toString().trim()
        if (text.isNotEmpty() && text[0] == '\uFEFF') {
            text = text.substring(1).trim()
        }
        if (text.isEmpty() || "null" == text) return null
        val clean = stripOuterJsonComments(text)
        return if ((clean.startsWith("{") && clean.endsWith("}")) ||
            (clean.startsWith("[") && clean.endsWith("]"))
        ) {
            text
        } else {
            null
        }
    }

    private fun stripOuterJsonComments(source: String): String {
        val out = StringBuilder(source.length)
        var quoted = false
        var escaped = false
        var i = 0
        while (i < source.length) {
            val ch = source[i]
            if (quoted) {
                out.append(ch)
                if (escaped) escaped = false
                else if (ch == '\\') escaped = true
                else if (ch == '"') quoted = false
                i++
                continue
            }
            if (ch == '"') {
                quoted = true
                out.append(ch)
                i++
                continue
            }
            if (ch == '/' && i + 1 < source.length && source[i + 1] == '/') {
                while (i < source.length && source[i] != '\n') i++
                out.append('\n')
                i++
                continue
            }
            if (ch == '/' && i + 1 < source.length && source[i + 1] == '*') {
                i += 2
                while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) i++
                if (i + 1 >= source.length) return ""
                i += 2
                out.append(' ')
                continue
            }
            out.append(ch)
            i++
        }
        return out.toString().trim()
    }

    @JvmStatic
    fun sanitizeUserData(key: String?, value: Any?): String? {
        if (key == null || value == null) return null
        val text = (value as? String)?.trim() ?: value.toString().trim()
        if ("null" == text) return null
        return when (key) {
            SELECTED_SITE -> if (text.length <= 256) text else null
            TV_PLAYER_TOOLBAR_ORDER, TV_LIVE_TOOLBAR_ORDER -> sanitizeTvToolbarOrder(value)
            LIVE_UDPXY_URL -> if (text.isEmpty()) "" else sanitizeUdpxyBase(text)
            LIVE_EPG_URL, LIVE_URL -> if (text.isEmpty()) "" else sanitizeHttpUrl(text)
            LIVE_NAME -> if (text.length <= 120) text else null
            LIVE_SOURCES_JSON -> {
                if (text.isEmpty()) "[]"
                else if (text.startsWith("[") && text.endsWith("]") && text.length <= 65536) text
                else null
            }
            WATCH_HISTORY, FAVORITES, GLOBAL_SEARCH_HISTORY -> {
                if (text.isEmpty()) "[]"
                else if (text.startsWith("[") && text.endsWith("]")) text
                else null
            }
            else -> null
        }
    }

    private fun sanitizeHttpUrl(raw: String?): String? {
        if (raw == null || raw.length > 2048) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        return try {
            val uri = URI.create(raw)
            val host = uri.host
            if (host.isNullOrBlank()) null else uri.toASCIIString()
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun sanitizeTvToolbarOrder(raw: Any?): String? {
        if (raw !is String) return null
        val text = raw.trim()
        if (text.length > 256) return null
        if (text.isEmpty()) return ""
        val seen = LinkedHashSet<String>()
        for (token in text.split(',')) {
            val key = token.trim()
            if ("tracks" == key) {
                seen.add("subtitles")
                seen.add("audio-tracks")
                continue
            }
            if (TV_TOOLBAR_ALLOWED_KEYS.contains(key)) {
                seen.add(key)
            }
        }
        return if (seen.isEmpty()) "" else seen.joinToString(",")
    }

    private fun sanitizeUdpxyBase(raw: String?): String? {
        if (raw == null || raw.length > 512) return null
        var candidate = raw.trim()
        val lower = candidate.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (candidate.contains("://")) return null
            candidate = "http://$candidate"
        }
        candidate = candidate.trimEnd('/')
        return try {
            val uri = URI.create(candidate)
            val host = uri.host
            if (host.isNullOrBlank()) null else candidate
        } catch (_: Exception) {
            null
        }
    }
}
