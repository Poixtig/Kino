// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Collections

/**
 * Pure-JVM routing, stable category IDs, legacy title/tag mapping, and focus-fallback policy for
 * the Android TV 6-category split-pane settings screen.
 */
internal object TvSettingsRegistry {
    const val CAT_SOURCES: String = "sources"
    const val CAT_PLAYBACK: String = "playback"
    const val CAT_SUBTITLE_DANMU: String = "subtitle_danmu"
    const val CAT_APPEARANCE_REMOTE: String = "appearance_remote"
    const val CAT_DATA_SYNC: String = "data_sync"
    const val CAT_UPDATES_DIAG: String = "updates_diag"

    const val IDX_SOURCES: Int = 0
    const val IDX_PLAYBACK: Int = 1
    const val IDX_SUBTITLE_DANMU: Int = 2
    const val IDX_APPEARANCE_REMOTE: Int = 3
    const val IDX_DATA_SYNC: Int = 4
    const val IDX_UPDATES_DIAG: Int = 5
    const val CATEGORY_COUNT: Int = 6

    internal class CategorySpec(
        @JvmField val index: Int,
        @JvmField val id: String,
        @JvmField val title: String,
        @JvmField val navTag: String,
        @JvmField val subtitle: String,
    )

    @JvmField
    val CATEGORIES: List<CategorySpec> =
        Collections.unmodifiableList(
            listOf(
                CategorySpec(
                    IDX_SOURCES,
                    CAT_SOURCES,
                    "片源与直播",
                    "settings-sources",
                    "导入或管理订阅源、刷新片库与配置直播节目单；搜索并发与脚本引擎位于下方「高级」。",
                ),
                CategorySpec(
                    IDX_PLAYBACK,
                    CAT_PLAYBACK,
                    "播放",
                    "settings-playback",
                    "以下为全局默认播放参数（以后播放沿用）；播放中仍可随时调整。",
                ),
                CategorySpec(
                    IDX_SUBTITLE_DANMU,
                    CAT_SUBTITLE_DANMU,
                    "字幕与弹幕",
                    "settings-subtitle-danmu",
                    "片源自带弹幕可独立使用，无需配置自定义服务；样式与音轨偏好以后播放沿用。",
                ),
                CategorySpec(
                    IDX_APPEARANCE_REMOTE,
                    CAT_APPEARANCE_REMOTE,
                    "外观与遥控",
                    "settings-appearance",
                    "管理首页导航、柔光与壁纸、播放界面样式、工具栏按钮排序与界面显示。",
                ),
                CategorySpec(
                    IDX_DATA_SYNC,
                    CAT_DATA_SYNC,
                    "数据与同步",
                    "settings-data-sync",
                    "查看观看历史、多端同步与配置备份；清理缓存和恢复默认位于底部。",
                ),
                CategorySpec(
                    IDX_UPDATES_DIAG,
                    CAT_UPDATES_DIAG,
                    "更新与诊断",
                    "settings-updates",
                    "检查应用版本更新、运行日志与问题反馈（刷新片源请前往「片源与直播」）。",
                ),
            )
        )

    private val LEGACY_TO_CATEGORY_ID: Map<String, String> =
        Collections.unmodifiableMap(
            hashMapOf(
                CAT_SOURCES to CAT_SOURCES,
                "片源与直播" to CAT_SOURCES,
                "内容与连接" to CAT_SOURCES,
                "settings-content" to CAT_SOURCES,
                "settings-sources" to CAT_SOURCES,
                CAT_PLAYBACK to CAT_PLAYBACK,
                "播放" to CAT_PLAYBACK,
                "播放与字幕" to CAT_PLAYBACK,
                "解码组件" to CAT_PLAYBACK,
                "settings-playback" to CAT_PLAYBACK,
                CAT_SUBTITLE_DANMU to CAT_SUBTITLE_DANMU,
                "字幕与弹幕" to CAT_SUBTITLE_DANMU,
                "弹幕设置" to CAT_SUBTITLE_DANMU,
                "settings-subtitle-danmu" to CAT_SUBTITLE_DANMU,
                CAT_APPEARANCE_REMOTE to CAT_APPEARANCE_REMOTE,
                "外观与遥控" to CAT_APPEARANCE_REMOTE,
                "外观与壁纸" to CAT_APPEARANCE_REMOTE,
                "首页壁纸" to CAT_APPEARANCE_REMOTE,
                "settings-appearance" to CAT_APPEARANCE_REMOTE,
                CAT_DATA_SYNC to CAT_DATA_SYNC,
                "数据与同步" to CAT_DATA_SYNC,
                "数据与备份" to CAT_DATA_SYNC,
                "settings-backup-page" to CAT_DATA_SYNC,
                "settings-data-sync" to CAT_DATA_SYNC,
                CAT_UPDATES_DIAG to CAT_UPDATES_DIAG,
                "更新与诊断" to CAT_UPDATES_DIAG,
                "软件更新" to CAT_UPDATES_DIAG,
                "运行日志" to CAT_UPDATES_DIAG,
                "settings-updates" to CAT_UPDATES_DIAG,
            )
        )

    private val ROW_TAG_TO_CATEGORY_ID: Map<String, String> =
        Collections.unmodifiableMap(
            HashMap<String, String>().apply {
                // Sources & Live
                for (tag in arrayOf(
                    "settings-import",
                    "settings-source-manager",
                    "settings-qr-remote-console",
                    "setting-" + Prefs.COMPANION_AUTO_START,
                    "settings-source-check",
                    "settings-library-view",
                    "settings-refresh-subs",
                    "settings-live-import",
                    "settings-live-epg",
                    "setting-" + Prefs.SUBSCRIPTION_AUTO_UPDATE,
                    "settings-depots",
                    "settings-accounts",
                    "settings-alist-mount",
                    "settings-storage-permission",
                    "settings-tmdb-artwork",
                    "setting-" + Prefs.SEARCH_THREADS,
                    "setting-" + Prefs.SEARCH_TIMEOUT,
                    "setting-" + Prefs.WEBVIEW_JS_FALLBACK,
                    "setting-" + Prefs.EXPERIMENTAL_CSP,
                    "setting-" + Prefs.ONLY_ALLOW_HTTPS_PLUGINS,
                    "settings-live-udpxy",
                    "setting-" + Prefs.LIVE_HIGH_QUALITY,
            "setting-" + Prefs.LIVE_UDPXY_URL,
            "setting-" + Prefs.LIVE_EPG_URL,
                    "setting-" + Prefs.LIVE_MERGE_SOURCES,
                    "setting-" + Prefs.LIVE_DEINTERLACE_1080I,
                    "setting-" + Prefs.TV_LIVE_TOP_RIGHT_CLOCK,
                )) {
                    put(tag, CAT_SOURCES)
                }
                // Playback
                for (tag in arrayOf(
                    "setting-" + Prefs.TV_MPV_PASSTHROUGH,
            "setting-" + Prefs.CLEAN_SOURCE_NAMES,
            "setting-" + Prefs.TV_PLAYBACK_TITLE_LOGO_MODE,
            "setting-" + Prefs.PLAY_SPEED,
                    "setting-" + Prefs.PLAYER_PREWARM,
                    "setting-" + Prefs.AUTO_PLAY_DETAIL,
                    "setting-" + Prefs.AUTO_NEXT,
                    "setting-" + Prefs.TV_PAUSE_SCREENSAVER,
                    "setting-" + Prefs.TV_PLAYBACK_TITLE_LOGO_ENABLED,
                    "setting-" + Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION,
                    "setting-" + Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE,
                    "setting-" + Prefs.ASPECT,
                    "setting-" + Prefs.VIDEO_SKIP_RECORDS,
                    "setting-player_skip_countdown",
                    "setting-" + Prefs.REPEAT_MODE,
                    "setting-" + Prefs.AUDIO_EFFECT,
                    "setting-" + Prefs.LOUDNESS_BOOST,
                    "setting-" + Prefs.PICTURE_EFFECT,
                    "setting-" + Prefs.PLAYER_ENGINE,
                    "setting-" + Prefs.DECODER_MODE,
                    "setting-" + Prefs.VIDEO_OUTPUT,
                    "setting-" + Prefs.TUNNELED_PLAYBACK,
                    "setting-" + Prefs.HDR_TONE_MAPPING,
                    "setting-" + Prefs.ANIME4K_ENABLED,
                    "setting-" + Prefs.HLS_PROXY_ENABLED,
                    "setting-" + Prefs.HLS_AD_STRIP,
                    "setting-" + Prefs.MEDIA_CACHE_MB,
                    "setting-" + Prefs.NETDISK_TRANSPORT_MODE,
                    "setting-" + Prefs.RUST_STREAM_ENGINE,
                    "setting-" + Prefs.ISO_DV_P7_TO_P81,
                    "setting-" + Prefs.AUTO_FRAME_RATE_MODE,
                    "setting-" + Prefs.BUFFER_SECONDS,
                    "setting-" + Prefs.SOFTWARE_AUDIO,
                    "setting-" + Prefs.PREFER_AAC,
                    "settings-playback-advisor",
                    "settings-decoders",
                )) {
                    put(tag, CAT_PLAYBACK)
                }
                // Subtitle & Danmu
                for (tag in arrayOf(
                    "setting-" + Prefs.DANMAKU_DEFAULT,
                    "setting-danmu-panel",
                    "setting-" + Prefs.SUBTITLE_SIZE,
                    "setting-" + Prefs.SUBTITLE_STYLE,
                    "setting-" + Prefs.AUDIO_TRACK_PREFERENCE,
                    "setting-danmu-display",
                    "setting-danmu-style",
                    "setting-danmu-filter",
                )) {
                    put(tag, CAT_SUBTITLE_DANMU)
                }
                // Appearance & Remote
                for (tag in arrayOf(
                    "setting-" + Prefs.TV_DOCK_POSITION,
            "setting-" + Prefs.TV_NAVIGATION_MODE,
            "setting-" + Prefs.TV_BG_MODE,
            "setting-" + Prefs.HOME_AMBIENT,
            "setting-" + Prefs.WALLPAPER_ENABLED,
            "setting-" + Prefs.TV_DETAIL_ARTWORK,
                    "setting-" + Prefs.TV_EPISODE_CARDS,
                    "setting-" + Prefs.TV_EPISODE_METADATA,
                    "setting-episode-credits",
                    "setting-tv-nav-custom",
                    "settings-wallpaper",
                    "setting-" + Prefs.TV_PLAYER_STYLE,
                    "setting-" + Prefs.TV_PLAYER_TOOLBAR_ORDER,
                    "setting-" + Prefs.UI_SCALE_PERCENT,
                    "setting-" + Prefs.NAV_SCALE_PERCENT,
                    "setting-" + Prefs.HOME_COLUMNS,
                    "setting-" + Prefs.TV_GLASS_TIER,
                    "setting-" + Prefs.TV_FOCUS_SOUND,
                    "setting-" + Prefs.REDUCED_TRANSPARENCY,
                    "setting-" + Prefs.REDUCED,
                    "setting-" + Prefs.TV_PLAYER_TOP_RIGHT_HUD,
                    "setting-player_slim_progress",
                    "setting-player_start_spec_hud",
                    TvHomeSections.SETTINGS_GROUP_TAG,
                )) {
                    put(tag, CAT_APPEARANCE_REMOTE)
                }
                for (spec in TvHomeSections.ALL_SPECS) {
                    put(TvHomeSections.settingTag(spec.id), CAT_APPEARANCE_REMOTE)
                }
                // Data & Sync
                for (tag in arrayOf(
                    "settings-history",
                    "settings-cloud-sync",
                    "settings-backup",
                    "settings-restore",
                    "settings-cache-manager",
                    "settings-clear-images",
                    "settings-clear-history",
                    "settings-reset-history",
                    "settings-reset",
                )) {
                    put(tag, CAT_DATA_SYNC)
                }
                // Updates & Diagnostics
                for (tag in arrayOf(
                    "settings-device-health",
                    "settings-update-action",
                    "settings-update-mode",
                    "settings-logs",
                    "settings-crash-feedback",
                    "settings-update-full",
                )) {
                    put(tag, CAT_UPDATES_DIAG)
                }
            }
        )

    @JvmStatic
    fun resolveCategoryId(idOrLegacyTitle: String?): String {
        if (idOrLegacyTitle == null) return CAT_SOURCES
        val trimmed = idOrLegacyTitle.trim()
        LEGACY_TO_CATEGORY_ID[trimmed]?.let { return it }
        return ROW_TAG_TO_CATEGORY_ID[trimmed] ?: CAT_SOURCES
    }

    @JvmStatic
    fun resolveCategoryIndex(idOrLegacyTitle: String?): Int {
        val id = resolveCategoryId(idOrLegacyTitle)
        for (spec in CATEGORIES) {
            if (spec.id == id) return spec.index
        }
        return IDX_SOURCES
    }

    @JvmStatic
    fun specAt(index: Int): CategorySpec {
        if (index < 0 || index >= CATEGORIES.size) return CATEGORIES[IDX_SOURCES]
        return CATEGORIES[index]
    }

    @JvmStatic
    fun categoryIdForRowTag(rowTag: String?): String? {
        if (rowTag == null) return null
        return ROW_TAG_TO_CATEGORY_ID[rowTag.trim()]
    }

    @JvmStatic
    fun resolveInitialHomeEntryCategory(savedLastCategoryId: String?): String {
        if (savedLastCategoryId == null || savedLastCategoryId.trim().isEmpty()) {
            return CAT_SOURCES
        }
        return resolveCategoryId(savedLastCategoryId)
    }

    @JvmStatic
    fun firstRowTagForSources(hasConfiguredSites: Boolean): String =
        if (hasConfiguredSites) "settings-source-manager" else "settings-import"

    @JvmStatic
    fun resolveNearestVisibleRowIndex(
        visibleRowTags: List<String>?,
        preferredTag: String?,
        preferredIndex: Int,
    ): Int {
        if (visibleRowTags.isNullOrEmpty()) return -1
        if (!preferredTag.isNullOrEmpty()) {
            val exact = visibleRowTags.indexOf(preferredTag)
            if (exact >= 0) return exact
        }
        if (preferredIndex >= 0) {
            return minOf(preferredIndex, visibleRowTags.size - 1)
        }
        return 0
    }
}
