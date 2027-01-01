// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal enum class SettingGlyph(val tint: Color) {
    // 6 Sidebar Categories
    CAT_SOURCES(KinoComposeTokens.IconTintDefault),
    CAT_PLAYBACK(KinoComposeTokens.IconTintDefault),
    CAT_SUBTITLE_DANMU(KinoComposeTokens.IconTintDefault),
    CAT_APPEARANCE(KinoComposeTokens.IconTintDefault),
    CAT_DATA_SYNC(KinoComposeTokens.IconTintDefault),
    CAT_UPDATES(KinoComposeTokens.IconTintDefault),

    // Sources & Live
    IMPORT_BOX(KinoComposeTokens.IconTintDefault),
    SOURCE_GRID(KinoComposeTokens.IconTintDefault),
    QR_CODE(KinoComposeTokens.IconTintDefault),
    PHONE_LINK(KinoComposeTokens.IconTintDefault),
    HEALTH_PULSE(KinoComposeTokens.IconTintDefault),
    LIBRARY_SHELF(KinoComposeTokens.IconTintDefault),
    REFRESH_SYNC(KinoComposeTokens.IconTintDefault),
    LIVE_TV(KinoComposeTokens.IconTintDefault),
    EPG_CALENDAR(KinoComposeTokens.IconTintDefault),
    AUTO_CLOCK(KinoComposeTokens.IconTintDefault),
    WAREHOUSE_BOX(KinoComposeTokens.IconTintDefault),
    CLOUD_DRIVE(KinoComposeTokens.IconTintDefault),
    ALIST_FOLDER(KinoComposeTokens.IconTintDefault),
    STORAGE_SD(KinoComposeTokens.IconTintDefault),
    TMDB_FILM(KinoComposeTokens.IconTintDefault),
    THREADS_CPU(KinoComposeTokens.IconTintDefault),
    TIMER_GAUGE(KinoComposeTokens.IconTintDefault),
    GLOBE_WEB(KinoComposeTokens.IconTintDefault),
    PUZZLE_EXT(KinoComposeTokens.IconTintDefault),
    LOCK_HTTPS(KinoComposeTokens.IconTintDefault),
    ROUTER_NET(KinoComposeTokens.IconTintDefault),
    HD_BADGE(KinoComposeTokens.IconTintDefault),
    MERGE_BRANCH(KinoComposeTokens.IconTintDefault),
    DEINTERLACE_WAVE(KinoComposeTokens.IconTintDefault),

    // Playback
    SPEED_DIAL(KinoComposeTokens.IconTintDefault),
    FLAME_PREWARM(KinoComposeTokens.IconTintDefault),
    PLAY_TRIANGLE(KinoComposeTokens.IconTintDefault),
    SKIP_NEXT(KinoComposeTokens.IconTintDefault),
    MOON_SCREENSAVER(KinoComposeTokens.IconTintDefault),
    LOGO_STAMP(KinoComposeTokens.IconTintDefault),
    ASPECT_FRAME(KinoComposeTokens.IconTintDefault),
    SKIP_INTRO(KinoComposeTokens.IconTintDefault),
    REPEAT_LOOP(KinoComposeTokens.IconTintDefault),
    AUDIO_EQ(KinoComposeTokens.IconTintDefault),
    SPEAKER_BOOST(KinoComposeTokens.IconTintDefault),
    PICTURE_SUN(KinoComposeTokens.IconTintDefault),
    ENGINE_GEAR(KinoComposeTokens.IconTintDefault),
    DECODER_CHIP(KinoComposeTokens.IconTintDefault),
    DISPLAY_OUTPUT(KinoComposeTokens.IconTintDefault),
    TUNNEL_PIPE(KinoComposeTokens.IconTintDefault),
    HDR_SPARKLE(KinoComposeTokens.IconTintDefault),
    ANIME4K_UP(KinoComposeTokens.IconTintDefault),
    SHIELD_AD(KinoComposeTokens.IconTintDefault),
    CACHE_DISK(KinoComposeTokens.IconTintDefault),
    BOLT_STREAM(KinoComposeTokens.IconTintDefault),
    BUFFER_BAR(KinoComposeTokens.IconTintDefault),
    MUSIC_AAC(KinoComposeTokens.IconTintDefault),
    WRENCH_DIAG(KinoComposeTokens.IconTintDefault),

    // Subtitle & Danmu
    DANMU_BUBBLE(KinoComposeTokens.IconTintDefault),
    SUBTITLE_CC(KinoComposeTokens.IconTintDefault),
    HEADPHONES_TRACK(KinoComposeTokens.IconTintDefault),
    FILTER_FUNNEL(KinoComposeTokens.IconTintDefault),

    // Appearance & Remote
    HOME_LAYOUT(KinoComposeTokens.IconTintDefault),
    CARD_GALLERY(KinoComposeTokens.IconTintDefault),
    INFO_BADGE(KinoComposeTokens.IconTintDefault),
    ARTWORK_IMAGE(KinoComposeTokens.IconTintDefault),
    DOCK_BAR(KinoComposeTokens.IconTintDefault),
    NAV_SLIDERS(KinoComposeTokens.IconTintDefault),
    PALETTE_WALLPAPER(KinoComposeTokens.IconTintDefault),
    TOOLBAR_ORDER(KinoComposeTokens.IconTintDefault),
    ZOOM_SCALE(KinoComposeTokens.IconTintDefault),
    COLUMNS_GRID(KinoComposeTokens.IconTintDefault),
    DIAMOND_GLASS(KinoComposeTokens.IconTintDefault),
    BELL_SOUND(KinoComposeTokens.IconTintDefault),
    EYE_CONTRAST(KinoComposeTokens.IconTintDefault),
    MOTION_WAVE(KinoComposeTokens.IconTintDefault),
    HUD_CORNER(KinoComposeTokens.IconTintDefault),
    SLIM_BAR(KinoComposeTokens.IconTintDefault),
    SPEC_TAG(KinoComposeTokens.IconTintDefault),

    // Data & Sync
    HISTORY_CLOCK(KinoComposeTokens.IconTintDefault),
    CLOUD_SYNC(KinoComposeTokens.IconTintDefault),
    EXPORT_UP(KinoComposeTokens.IconTintDefault),
    RESTORE_DOWN(KinoComposeTokens.IconTintDefault),
    BROOM_CLEAN(KinoComposeTokens.IconTintDefault),
    TRASH_RESET(KinoComposeTokens.IconTintDefault),

    // Updates & Diagnostics
    UPDATE_ARROW(KinoComposeTokens.IconTintDefault),
    CHANNEL_BRANCH(KinoComposeTokens.IconTintDefault),
    TERMINAL_LOG(KinoComposeTokens.IconTintDefault),
    BUG_FEEDBACK(KinoComposeTokens.IconTintDefault),
}

internal fun categoryGlyphForIndex(index: Int): SettingGlyph = when (index) {
    0 -> SettingGlyph.CAT_SOURCES
    1 -> SettingGlyph.CAT_PLAYBACK
    2 -> SettingGlyph.CAT_SUBTITLE_DANMU
    3 -> SettingGlyph.CAT_APPEARANCE
    4 -> SettingGlyph.CAT_DATA_SYNC
    else -> SettingGlyph.CAT_UPDATES
}

internal fun settingGlyphForRow(key: String, title: String): SettingGlyph {
    val k = key.lowercase(Locale.ROOT)
    val t = title.lowercase(Locale.ROOT)
    return when {
        // Sources & Live
        k.contains("import") && !k.contains("live") -> SettingGlyph.IMPORT_BOX
        k.contains("source-manager") -> SettingGlyph.SOURCE_GRID
        k.contains("qr-remote") -> SettingGlyph.QR_CODE
        k.contains("companion") -> SettingGlyph.PHONE_LINK
        k.contains("source-check") -> SettingGlyph.HEALTH_PULSE
        k.contains("library-view") -> SettingGlyph.LIBRARY_SHELF
        k.contains("refresh-subs") -> SettingGlyph.REFRESH_SYNC
        k.contains("live-import") -> SettingGlyph.LIVE_TV
        k.contains("live-epg") -> SettingGlyph.EPG_CALENDAR
        k.contains("subscription_auto") -> SettingGlyph.AUTO_CLOCK
        k.contains("depot") -> SettingGlyph.WAREHOUSE_BOX
        k.contains("accounts") -> SettingGlyph.CLOUD_DRIVE
        k.contains("alist") -> SettingGlyph.ALIST_FOLDER
        k.contains("storage-permission") -> SettingGlyph.STORAGE_SD
        k.contains("tmdb") || k.contains("mdblist") || t.contains("海报") && t.contains("评分") -> SettingGlyph.TMDB_FILM
        k.contains("search_threads") -> SettingGlyph.THREADS_CPU
        k.contains("search_timeout") -> SettingGlyph.TIMER_GAUGE
        k.contains("webview") -> SettingGlyph.GLOBE_WEB
        k.contains("experimental_csp") -> SettingGlyph.PUZZLE_EXT
        k.contains("https_plugins") -> SettingGlyph.LOCK_HTTPS
        k.contains("udpxy") -> SettingGlyph.ROUTER_NET
        k.contains("live_high_quality") -> SettingGlyph.HD_BADGE
        k.contains("live_merge") -> SettingGlyph.MERGE_BRANCH
        k.contains("deinterlace") -> SettingGlyph.DEINTERLACE_WAVE
        k.contains("live_top_right_clock") -> SettingGlyph.HUD_CORNER

        // Playback
        k.contains("play_speed") -> SettingGlyph.SPEED_DIAL
        k.contains("prewarm") -> SettingGlyph.FLAME_PREWARM
        k.contains("auto_play") -> SettingGlyph.PLAY_TRIANGLE
        k.contains("auto_next") -> SettingGlyph.SKIP_NEXT
        k.contains("screensaver") -> SettingGlyph.MOON_SCREENSAVER
        k.contains("title_logo") -> SettingGlyph.LOGO_STAMP
        k.contains("aspect") -> SettingGlyph.ASPECT_FRAME
        k.contains("skip") -> SettingGlyph.SKIP_INTRO
        k.contains("repeat") -> SettingGlyph.REPEAT_LOOP
        k.contains("audio_effect") -> SettingGlyph.AUDIO_EQ
        k.contains("loudness") -> SettingGlyph.SPEAKER_BOOST
        k.contains("mpv_passthrough") -> SettingGlyph.HEADPHONES_TRACK
        k.contains("clean_source_names") -> SettingGlyph.FILTER_FUNNEL
        k.contains("device-health") || k.contains("playback-advisor") -> SettingGlyph.DECODER_CHIP
        k.contains("picture_effect") -> SettingGlyph.PICTURE_SUN
        k.contains("player_engine") -> SettingGlyph.ENGINE_GEAR
        k.contains("decoder_mode") -> SettingGlyph.DECODER_CHIP
        k.contains("video_output") -> SettingGlyph.DISPLAY_OUTPUT
        k.contains("tunneled") -> SettingGlyph.TUNNEL_PIPE
        k.contains("hdr") -> SettingGlyph.HDR_SPARKLE
        k.contains("anime4k") -> SettingGlyph.ANIME4K_UP
        k.contains("hls_ad") -> SettingGlyph.SHIELD_AD
        k.contains("hls_proxy") -> SettingGlyph.ROUTER_NET
        k.contains("media_cache") -> SettingGlyph.CACHE_DISK
        k.contains("netdisk_transport") -> SettingGlyph.CLOUD_DRIVE
        k.contains("rust_stream") -> SettingGlyph.BOLT_STREAM
        k.contains("buffer_seconds") -> SettingGlyph.BUFFER_BAR
        k.contains("software_audio") -> SettingGlyph.AUDIO_EQ
        k.contains("prefer_aac") -> SettingGlyph.MUSIC_AAC
        k.contains("decoders") -> SettingGlyph.WRENCH_DIAG

        // Subtitle & Danmu
        k.contains("danmaku") || k.contains("danmu-panel") || k.contains("danmu-display") -> SettingGlyph.DANMU_BUBBLE
        k.contains("danmu-filter") -> SettingGlyph.FILTER_FUNNEL
        k.contains("danmu-style") -> SettingGlyph.PALETTE_WALLPAPER
        k.contains("subtitle") -> SettingGlyph.SUBTITLE_CC
        k.contains("audio_track") -> SettingGlyph.HEADPHONES_TRACK

        // Appearance & Remote
        k.contains("home_sections") || t.contains("首页精选栏目") -> SettingGlyph.HOME_LAYOUT
        k.contains("episode_cards") -> SettingGlyph.CARD_GALLERY
        k.contains("episode_metadata") || k.contains("episode-credits") -> SettingGlyph.INFO_BADGE
        k.contains("detail_artwork") -> SettingGlyph.ARTWORK_IMAGE
        k.contains("dock_position") -> SettingGlyph.DOCK_BAR
        k.contains("tv-nav-custom") -> SettingGlyph.NAV_SLIDERS
        k.contains("wallpaper") || t.contains("壁纸") || t.contains("柔光") -> SettingGlyph.PALETTE_WALLPAPER
        k.contains("player_style") -> SettingGlyph.DISPLAY_OUTPUT
        k.contains("toolbar_order") -> SettingGlyph.TOOLBAR_ORDER
        k.contains("ui_scale") || k.contains("nav_scale") -> SettingGlyph.ZOOM_SCALE
        k.contains("home_columns") -> SettingGlyph.COLUMNS_GRID
        k.contains("glass_tier") -> SettingGlyph.DIAMOND_GLASS
        k.contains("focus_sound") -> SettingGlyph.BELL_SOUND
        k.contains("reduced_transparency") -> SettingGlyph.EYE_CONTRAST
        k.contains("reduced") -> SettingGlyph.MOTION_WAVE
        k.contains("top_right_hud") -> SettingGlyph.HUD_CORNER
        k.contains("slim_progress") -> SettingGlyph.SLIM_BAR
        k.contains("start_spec_hud") -> SettingGlyph.SPEC_TAG

        // Data & Sync
        k.contains("clear-history") || k.contains("reset") -> SettingGlyph.TRASH_RESET
        k.contains("history") -> SettingGlyph.HISTORY_CLOCK
        k.contains("cloud-sync") -> SettingGlyph.CLOUD_SYNC
        k.contains("backup") -> SettingGlyph.EXPORT_UP
        k.contains("restore") -> SettingGlyph.RESTORE_DOWN
        k.contains("cache") || k.contains("clear-images") -> SettingGlyph.BROOM_CLEAN

        // Updates & Diagnostics
        k.contains("update-mode") -> SettingGlyph.CHANNEL_BRANCH
        k.contains("update") -> SettingGlyph.UPDATE_ARROW
        k.contains("logs") -> SettingGlyph.TERMINAL_LOG
        k.contains("crash") || k.contains("feedback") -> SettingGlyph.BUG_FEEDBACK

        // Smart title fallbacks
        t.contains("扫码") || t.contains("二维码") -> SettingGlyph.QR_CODE
        t.contains("网盘") || t.contains("云") -> SettingGlyph.CLOUD_DRIVE
        t.contains("弹幕") -> SettingGlyph.DANMU_BUBBLE
        t.contains("字幕") -> SettingGlyph.SUBTITLE_CC
        t.contains("直播") -> SettingGlyph.LIVE_TV
        t.contains("缓存") || t.contains("清理") -> SettingGlyph.BROOM_CLEAN
        t.contains("重置") || t.contains("清除") -> SettingGlyph.TRASH_RESET
        t.contains("更新") -> SettingGlyph.UPDATE_ARROW
        t.contains("日志") -> SettingGlyph.TERMINAL_LOG
        else -> SettingGlyph.ENGINE_GEAR
    }
}

@Composable
internal fun KinoSettingIconTile(
    glyph: SettingGlyph,
    focused: Boolean,
    tileSize: Dp = 34.dp,
    iconSize: Dp = 18.dp,
    onLightFocus: Boolean = false,
) {
    val shape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
    val bgColor = when {
        onLightFocus && focused -> glyph.tint.copy(alpha = 0.18f)
        focused -> glyph.tint.copy(alpha = 0.24f)
        else -> glyph.tint.copy(alpha = 0.14f)
    }
    val strokeColor = when {
        onLightFocus && focused -> glyph.tint.copy(alpha = 0.45f)
        focused -> glyph.tint.copy(alpha = 0.55f)
        else -> glyph.tint.copy(alpha = 0.24f)
    }
    val fgColor = if (onLightFocus && focused) Color(0xFF0A0C10) else glyph.tint

    Box(
        modifier = Modifier
            .size(tileSize)
            .clip(shape)
            .background(bgColor, shape)
            .border(1.dp, strokeColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(iconSize)) {
            drawSettingGlyph(glyph, fgColor)
        }
    }
}

private fun DrawScope.drawSettingGlyph(glyph: SettingGlyph, c: Color) {
    val w = size.width
    val h = size.height
    val sw = (w * 0.105f).coerceIn(1.5f, 2.4f)
    val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val cx = w * 0.5f
    val cy = h * 0.5f

    when (glyph) {
        SettingGlyph.CAT_SOURCES, SettingGlyph.SOURCE_GRID -> {
            val g = w * 0.36f
            val r = CornerRadius(w * 0.08f, w * 0.08f)
            drawRoundRect(c, Offset(w * 0.10f, h * 0.10f), Size(g, g), r, style = st)
            drawRoundRect(c, Offset(w * 0.54f, h * 0.10f), Size(g, g), r, style = st)
            drawRoundRect(c, Offset(w * 0.10f, h * 0.54f), Size(g, g), r, style = st)
            drawRoundRect(c, Offset(w * 0.54f, h * 0.54f), Size(g, g), r, style = st)
        }
        SettingGlyph.CAT_PLAYBACK, SettingGlyph.PLAY_TRIANGLE -> {
            val p = Path().apply {
                moveTo(w * 0.28f, h * 0.18f)
                lineTo(w * 0.82f, cy)
                lineTo(w * 0.28f, h * 0.82f)
                close()
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.CAT_SUBTITLE_DANMU, SettingGlyph.DANMU_BUBBLE -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.16f), Size(w * 0.80f, h * 0.56f), CornerRadius(w * 0.14f, w * 0.14f), style = st)
            drawLine(c, Offset(w * 0.26f, h * 0.36f), Offset(w * 0.74f, h * 0.36f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.26f, h * 0.54f), Offset(w * 0.58f, h * 0.54f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.32f, h * 0.72f), Offset(w * 0.22f, h * 0.88f), sw, StrokeCap.Round)
        }
        SettingGlyph.CAT_APPEARANCE, SettingGlyph.PALETTE_WALLPAPER -> {
            drawCircle(c, w * 0.38f, Offset(cx, cy), style = st)
            drawCircle(c, w * 0.07f, Offset(w * 0.36f, h * 0.36f))
            drawCircle(c, w * 0.07f, Offset(w * 0.62f, h * 0.34f))
            drawCircle(c, w * 0.07f, Offset(w * 0.34f, h * 0.60f))
            drawCircle(c, w * 0.09f, Offset(w * 0.62f, h * 0.62f), style = st)
        }
        SettingGlyph.CAT_DATA_SYNC, SettingGlyph.CLOUD_SYNC -> {
            val p = Path().apply {
                moveTo(w * 0.24f, h * 0.70f)
                lineTo(w * 0.76f, h * 0.70f)
                cubicTo(w * 0.90f, h * 0.70f, w * 0.90f, h * 0.44f, w * 0.74f, h * 0.44f)
                cubicTo(w * 0.72f, h * 0.22f, w * 0.40f, h * 0.18f, w * 0.32f, h * 0.38f)
                cubicTo(w * 0.12f, h * 0.38f, w * 0.10f, h * 0.70f, w * 0.24f, h * 0.70f)
            }
            drawPath(p, c, style = st)
            drawLine(c, Offset(cx, h * 0.48f), Offset(cx, h * 0.86f), sw, StrokeCap.Round)
            drawLine(c, Offset(cx - w * 0.10f, h * 0.76f), Offset(cx, h * 0.86f), sw, StrokeCap.Round)
            drawLine(c, Offset(cx + w * 0.10f, h * 0.76f), Offset(cx, h * 0.86f), sw, StrokeCap.Round)
        }
        SettingGlyph.CAT_UPDATES, SettingGlyph.UPDATE_ARROW -> {
            drawCircle(c, w * 0.39f, Offset(cx, cy), style = st)
            drawLine(c, Offset(cx, h * 0.70f), Offset(cx, h * 0.30f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.34f, h * 0.44f), Offset(cx, h * 0.30f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.66f, h * 0.44f), Offset(cx, h * 0.30f), sw, StrokeCap.Round)
        }
        SettingGlyph.IMPORT_BOX, SettingGlyph.RESTORE_DOWN -> {
            drawLine(c, Offset(cx, h * 0.14f), Offset(cx, h * 0.62f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.32f, h * 0.46f), Offset(cx, h * 0.62f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.68f, h * 0.46f), Offset(cx, h * 0.62f), sw, StrokeCap.Round)
            val p = Path().apply {
                moveTo(w * 0.14f, h * 0.60f)
                lineTo(w * 0.14f, h * 0.84f)
                lineTo(w * 0.86f, h * 0.84f)
                lineTo(w * 0.86f, h * 0.60f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.EXPORT_UP -> {
            drawLine(c, Offset(cx, h * 0.62f), Offset(cx, h * 0.14f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.32f, h * 0.30f), Offset(cx, h * 0.14f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.68f, h * 0.30f), Offset(cx, h * 0.14f), sw, StrokeCap.Round)
            val p = Path().apply {
                moveTo(w * 0.14f, h * 0.60f)
                lineTo(w * 0.14f, h * 0.84f)
                lineTo(w * 0.86f, h * 0.84f)
                lineTo(w * 0.86f, h * 0.60f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.QR_CODE -> {
            val s = w * 0.28f
            val r = CornerRadius(w * 0.05f, w * 0.05f)
            drawRoundRect(c, Offset(w * 0.12f, h * 0.12f), Size(s, s), r, style = st)
            drawRoundRect(c, Offset(w * 0.60f, h * 0.12f), Size(s, s), r, style = st)
            drawRoundRect(c, Offset(w * 0.12f, h * 0.60f), Size(s, s), r, style = st)
            drawRect(c, Offset(w * 0.58f, h * 0.58f), Size(w * 0.12f, h * 0.12f))
            drawRect(c, Offset(w * 0.76f, h * 0.76f), Size(w * 0.12f, h * 0.12f))
            drawRect(c, Offset(w * 0.76f, h * 0.58f), Size(w * 0.10f, h * 0.10f))
        }
        SettingGlyph.PHONE_LINK -> {
            drawRoundRect(c, Offset(w * 0.26f, h * 0.10f), Size(w * 0.48f, h * 0.80f), CornerRadius(w * 0.12f, w * 0.12f), style = st)
            drawLine(c, Offset(w * 0.42f, h * 0.76f), Offset(w * 0.58f, h * 0.76f), sw, StrokeCap.Round)
        }
        SettingGlyph.HEALTH_PULSE -> {
            val p = Path().apply {
                moveTo(w * 0.08f, cy)
                lineTo(w * 0.28f, cy)
                lineTo(w * 0.40f, h * 0.20f)
                lineTo(w * 0.56f, h * 0.80f)
                lineTo(w * 0.68f, cy)
                lineTo(w * 0.92f, cy)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.LIBRARY_SHELF -> {
            drawRoundRect(c, Offset(w * 0.12f, h * 0.18f), Size(w * 0.18f, h * 0.64f), CornerRadius(w * 0.05f, w * 0.05f), style = st)
            drawRoundRect(c, Offset(w * 0.40f, h * 0.18f), Size(w * 0.18f, h * 0.64f), CornerRadius(w * 0.05f, w * 0.05f), style = st)
            drawLine(c, Offset(w * 0.68f, h * 0.22f), Offset(w * 0.86f, h * 0.80f), sw, StrokeCap.Round)
        }
        SettingGlyph.REFRESH_SYNC, SettingGlyph.REPEAT_LOOP -> {
            drawArc(c, startAngle = -35f, sweepAngle = 285f, useCenter = false, topLeft = Offset(w * 0.14f, h * 0.14f), size = Size(w * 0.72f, h * 0.72f), style = st)
            drawLine(c, Offset(w * 0.72f, h * 0.14f), Offset(w * 0.84f, h * 0.30f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.66f, h * 0.32f), Offset(w * 0.84f, h * 0.30f), sw, StrokeCap.Round)
        }
        SettingGlyph.LIVE_TV, SettingGlyph.DISPLAY_OUTPUT -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.18f), Size(w * 0.80f, h * 0.54f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(c, Offset(w * 0.32f, h * 0.84f), Offset(w * 0.68f, h * 0.84f), sw, StrokeCap.Round)
            drawLine(c, Offset(cx, h * 0.72f), Offset(cx, h * 0.84f), sw, StrokeCap.Round)
        }
        SettingGlyph.EPG_CALENDAR -> {
            drawRoundRect(c, Offset(w * 0.12f, h * 0.20f), Size(w * 0.76f, h * 0.66f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(c, Offset(w * 0.12f, h * 0.42f), Offset(w * 0.88f, h * 0.42f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.32f, h * 0.12f), Offset(w * 0.32f, h * 0.28f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.68f, h * 0.12f), Offset(w * 0.68f, h * 0.28f), sw, StrokeCap.Round)
        }
        SettingGlyph.AUTO_CLOCK, SettingGlyph.HISTORY_CLOCK, SettingGlyph.TIMER_GAUGE -> {
            drawCircle(c, w * 0.38f, Offset(cx, cy), style = st)
            drawLine(c, Offset(cx, cy), Offset(cx, h * 0.28f), sw, StrokeCap.Round)
            drawLine(c, Offset(cx, cy), Offset(w * 0.70f, h * 0.58f), sw, StrokeCap.Round)
        }
        SettingGlyph.WAREHOUSE_BOX -> {
            val p = Path().apply {
                moveTo(cx, h * 0.12f)
                lineTo(w * 0.86f, h * 0.32f)
                lineTo(w * 0.86f, h * 0.72f)
                lineTo(cx, h * 0.88f)
                lineTo(w * 0.14f, h * 0.72f)
                lineTo(w * 0.14f, h * 0.32f)
                close()
            }
            drawPath(p, c, style = st)
            drawLine(c, Offset(w * 0.14f, h * 0.32f), Offset(cx, h * 0.50f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.86f, h * 0.32f), Offset(cx, h * 0.50f), sw, StrokeCap.Round)
            drawLine(c, Offset(cx, h * 0.50f), Offset(cx, h * 0.88f), sw, StrokeCap.Round)
        }
        SettingGlyph.CLOUD_DRIVE -> {
            val p = Path().apply {
                moveTo(w * 0.24f, h * 0.74f)
                lineTo(w * 0.76f, h * 0.74f)
                cubicTo(w * 0.90f, h * 0.74f, w * 0.90f, h * 0.44f, w * 0.72f, h * 0.44f)
                cubicTo(w * 0.70f, h * 0.20f, w * 0.36f, h * 0.18f, w * 0.30f, h * 0.40f)
                cubicTo(w * 0.12f, h * 0.40f, w * 0.10f, h * 0.74f, w * 0.24f, h * 0.74f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.ALIST_FOLDER -> {
            val p = Path().apply {
                moveTo(w * 0.12f, h * 0.24f)
                lineTo(w * 0.42f, h * 0.24f)
                lineTo(w * 0.52f, h * 0.34f)
                lineTo(w * 0.88f, h * 0.34f)
                lineTo(w * 0.88f, h * 0.78f)
                lineTo(w * 0.12f, h * 0.78f)
                close()
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.STORAGE_SD, SettingGlyph.CACHE_DISK -> {
            drawRoundRect(c, Offset(w * 0.16f, h * 0.14f), Size(w * 0.68f, h * 0.72f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(c, Offset(w * 0.32f, h * 0.26f), Offset(w * 0.32f, h * 0.42f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.50f, h * 0.26f), Offset(w * 0.50f, h * 0.42f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.68f, h * 0.26f), Offset(w * 0.68f, h * 0.42f), sw, StrokeCap.Round)
        }
        SettingGlyph.TMDB_FILM, SettingGlyph.ARTWORK_IMAGE -> {
            drawRoundRect(c, Offset(w * 0.12f, h * 0.16f), Size(w * 0.76f, h * 0.68f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawCircle(c, w * 0.08f, Offset(w * 0.34f, h * 0.38f))
            val p = Path().apply {
                moveTo(w * 0.16f, h * 0.74f)
                lineTo(w * 0.44f, h * 0.50f)
                lineTo(w * 0.62f, h * 0.66f)
                lineTo(w * 0.74f, h * 0.56f)
                lineTo(w * 0.86f, h * 0.74f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.THREADS_CPU, SettingGlyph.DECODER_CHIP -> {
            drawRoundRect(c, Offset(w * 0.26f, h * 0.26f), Size(w * 0.48f, h * 0.48f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
            for (pos in listOf(0.36f, 0.64f)) {
                drawLine(c, Offset(w * pos, h * 0.10f), Offset(w * pos, h * 0.24f), sw, StrokeCap.Round)
                drawLine(c, Offset(w * pos, h * 0.76f), Offset(w * pos, h * 0.90f), sw, StrokeCap.Round)
                drawLine(c, Offset(w * 0.10f, h * pos), Offset(w * 0.24f, h * pos), sw, StrokeCap.Round)
                drawLine(c, Offset(w * 0.76f, h * pos), Offset(w * 0.90f, h * pos), sw, StrokeCap.Round)
            }
        }
        SettingGlyph.GLOBE_WEB -> {
            drawCircle(c, w * 0.38f, Offset(cx, cy), style = st)
            drawLine(c, Offset(w * 0.12f, cy), Offset(w * 0.88f, cy), sw, StrokeCap.Round)
            drawOval(c, Offset(w * 0.32f, h * 0.12f), Size(w * 0.36f, h * 0.76f), style = st)
        }
        SettingGlyph.PUZZLE_EXT -> {
            drawRoundRect(c, Offset(w * 0.18f, h * 0.24f), Size(w * 0.58f, h * 0.58f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawCircle(c, w * 0.11f, Offset(cx, h * 0.20f), style = st)
            drawCircle(c, w * 0.11f, Offset(w * 0.80f, h * 0.53f), style = st)
        }
        SettingGlyph.LOCK_HTTPS -> {
            drawRoundRect(c, Offset(w * 0.20f, h * 0.44f), Size(w * 0.60f, h * 0.42f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawArc(c, 180f, 180f, false, Offset(w * 0.30f, h * 0.14f), Size(w * 0.40f, h * 0.44f), style = st)
        }
        SettingGlyph.ROUTER_NET -> {
            drawArc(c, 225f, 90f, false, Offset(w * 0.14f, h * 0.18f), Size(w * 0.72f, h * 0.72f), style = st)
            drawArc(c, 225f, 90f, false, Offset(w * 0.28f, h * 0.34f), Size(w * 0.44f, h * 0.44f), style = st)
            drawCircle(c, w * 0.08f, Offset(cx, h * 0.74f))
        }
        SettingGlyph.HD_BADGE, SettingGlyph.SPEC_TAG -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.22f), Size(w * 0.80f, h * 0.56f), CornerRadius(w * 0.12f, w * 0.12f), style = st)
            drawLine(c, Offset(w * 0.28f, h * 0.38f), Offset(w * 0.28f, h * 0.62f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.44f, h * 0.38f), Offset(w * 0.44f, h * 0.62f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.28f, cy), Offset(w * 0.44f, cy), sw, StrokeCap.Round)
            drawArc(c, -90f, 180f, false, Offset(w * 0.50f, h * 0.38f), Size(w * 0.22f, h * 0.24f), style = st)
            drawLine(c, Offset(w * 0.60f, h * 0.38f), Offset(w * 0.60f, h * 0.62f), sw, StrokeCap.Round)
        }
        SettingGlyph.MERGE_BRANCH, SettingGlyph.CHANNEL_BRANCH -> {
            drawCircle(c, w * 0.09f, Offset(w * 0.28f, h * 0.24f), style = st)
            drawCircle(c, w * 0.09f, Offset(w * 0.72f, h * 0.24f), style = st)
            drawCircle(c, w * 0.09f, Offset(cx, h * 0.78f), style = st)
            drawLine(c, Offset(w * 0.28f, h * 0.33f), Offset(cx, h * 0.69f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.72f, h * 0.33f), Offset(cx, h * 0.69f), sw, StrokeCap.Round)
        }
        SettingGlyph.DEINTERLACE_WAVE, SettingGlyph.MOTION_WAVE -> {
            for (y in listOf(0.28f, 0.50f, 0.72f)) {
                val p = Path().apply {
                    moveTo(w * 0.12f, h * y)
                    quadraticTo(w * 0.32f, h * (y - 0.12f), cx, h * y)
                    quadraticTo(w * 0.68f, h * (y + 0.12f), w * 0.88f, h * y)
                }
                drawPath(p, c, style = st)
            }
        }
        SettingGlyph.SPEED_DIAL -> {
            drawArc(c, 150f, 240f, false, Offset(w * 0.12f, h * 0.16f), Size(w * 0.76f, h * 0.76f), style = st)
            drawLine(c, Offset(cx, h * 0.56f), Offset(w * 0.72f, h * 0.34f), sw, StrokeCap.Round)
            drawCircle(c, w * 0.07f, Offset(cx, h * 0.56f))
        }
        SettingGlyph.FLAME_PREWARM -> {
            val p = Path().apply {
                moveTo(cx, h * 0.12f)
                cubicTo(w * 0.82f, h * 0.38f, w * 0.80f, h * 0.84f, cx, h * 0.86f)
                cubicTo(w * 0.20f, h * 0.84f, w * 0.18f, h * 0.38f, cx, h * 0.12f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.SKIP_NEXT, SettingGlyph.SKIP_INTRO -> {
            val p = Path().apply {
                moveTo(w * 0.18f, h * 0.24f)
                lineTo(w * 0.58f, cy)
                lineTo(w * 0.18f, h * 0.76f)
                close()
            }
            drawPath(p, c, style = st)
            drawLine(c, Offset(w * 0.74f, h * 0.24f), Offset(w * 0.74f, h * 0.76f), sw, StrokeCap.Round)
        }
        SettingGlyph.MOON_SCREENSAVER -> {
            val p = Path().apply {
                moveTo(w * 0.62f, h * 0.16f)
                cubicTo(w * 0.24f, h * 0.20f, w * 0.18f, h * 0.74f, w * 0.58f, h * 0.84f)
                cubicTo(w * 0.40f, h * 0.70f, w * 0.42f, h * 0.32f, w * 0.62f, h * 0.16f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.LOGO_STAMP -> {
            drawRoundRect(c, Offset(w * 0.12f, h * 0.24f), Size(w * 0.76f, h * 0.52f), CornerRadius(w * 0.12f, w * 0.12f), style = st)
            drawLine(c, Offset(w * 0.30f, h * 0.42f), Offset(w * 0.70f, h * 0.42f), sw, StrokeCap.Round)
            drawLine(c, Offset(cx, h * 0.42f), Offset(cx, h * 0.64f), sw, StrokeCap.Round)
        }
        SettingGlyph.ASPECT_FRAME -> {
            val l = w * 0.24f
            drawLine(c, Offset(w * 0.14f, h * 0.20f), Offset(w * 0.14f + l, h * 0.20f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.14f, h * 0.20f), Offset(w * 0.14f, h * 0.20f + l), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.86f, h * 0.20f), Offset(w * 0.86f - l, h * 0.20f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.86f, h * 0.20f), Offset(w * 0.86f, h * 0.20f + l), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.14f, h * 0.80f), Offset(w * 0.14f + l, h * 0.80f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.14f, h * 0.80f), Offset(w * 0.14f, h * 0.80f - l), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.86f, h * 0.80f), Offset(w * 0.86f - l, h * 0.80f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.86f, h * 0.80f), Offset(w * 0.86f, h * 0.80f - l), sw, StrokeCap.Round)
        }
        SettingGlyph.AUDIO_EQ -> {
            drawLine(c, Offset(w * 0.22f, h * 0.38f), Offset(w * 0.22f, h * 0.72f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.42f, h * 0.18f), Offset(w * 0.42f, h * 0.82f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.62f, h * 0.30f), Offset(w * 0.62f, h * 0.76f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.80f, h * 0.44f), Offset(w * 0.80f, h * 0.68f), sw, StrokeCap.Round)
        }
        SettingGlyph.SPEAKER_BOOST -> {
            val p = Path().apply {
                moveTo(w * 0.16f, h * 0.38f)
                lineTo(w * 0.34f, h * 0.38f)
                lineTo(w * 0.56f, h * 0.20f)
                lineTo(w * 0.56f, h * 0.80f)
                lineTo(w * 0.34f, h * 0.62f)
                lineTo(w * 0.16f, h * 0.62f)
                close()
            }
            drawPath(p, c, style = st)
            drawArc(c, -45f, 90f, false, Offset(w * 0.56f, h * 0.30f), Size(w * 0.26f, h * 0.40f), style = st)
        }
        SettingGlyph.PICTURE_SUN -> {
            drawCircle(c, w * 0.20f, Offset(cx, cy), style = st)
            for (i in 0 until 8) {
                val rad = i * PI / 4.0
                val x1 = cx + (w * 0.29f * cos(rad)).toFloat()
                val y1 = cy + (h * 0.29f * sin(rad)).toFloat()
                val x2 = cx + (w * 0.40f * cos(rad)).toFloat()
                val y2 = cy + (h * 0.40f * sin(rad)).toFloat()
                drawLine(c, Offset(x1, y1), Offset(x2, y2), sw, StrokeCap.Round)
            }
        }
        SettingGlyph.ENGINE_GEAR -> {
            drawCircle(c, w * 0.16f, Offset(cx, cy), style = st)
            drawCircle(c, w * 0.34f, Offset(cx, cy), style = st)
            for (i in 0 until 4) {
                val rad = i * PI / 2.0
                val x1 = cx + (w * 0.34f * cos(rad)).toFloat()
                val y1 = cy + (h * 0.34f * sin(rad)).toFloat()
                val x2 = cx + (w * 0.44f * cos(rad)).toFloat()
                val y2 = cy + (h * 0.44f * sin(rad)).toFloat()
                drawLine(c, Offset(x1, y1), Offset(x2, y2), sw, StrokeCap.Round)
            }
        }
        SettingGlyph.TUNNEL_PIPE -> {
            drawLine(c, Offset(w * 0.14f, h * 0.30f), Offset(w * 0.86f, h * 0.30f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.14f, h * 0.70f), Offset(w * 0.86f, h * 0.70f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.26f, cy), Offset(w * 0.74f, cy), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.62f, h * 0.38f), Offset(w * 0.74f, cy), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.62f, h * 0.62f), Offset(w * 0.74f, cy), sw, StrokeCap.Round)
        }
        SettingGlyph.HDR_SPARKLE, SettingGlyph.ANIME4K_UP -> {
            val p = Path().apply {
                moveTo(cx, h * 0.12f)
                quadraticTo(cx, cy, w * 0.88f, cy)
                quadraticTo(cx, cy, cx, h * 0.88f)
                quadraticTo(cx, cy, w * 0.12f, cy)
                quadraticTo(cx, cy, cx, h * 0.12f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.SHIELD_AD -> {
            val p = Path().apply {
                moveTo(cx, h * 0.12f)
                lineTo(w * 0.82f, h * 0.26f)
                lineTo(w * 0.78f, h * 0.62f)
                lineTo(cx, h * 0.88f)
                lineTo(w * 0.22f, h * 0.62f)
                lineTo(w * 0.18f, h * 0.26f)
                close()
            }
            drawPath(p, c, style = st)
            drawLine(c, Offset(w * 0.34f, cy), Offset(w * 0.46f, h * 0.62f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.46f, h * 0.62f), Offset(w * 0.68f, h * 0.38f), sw, StrokeCap.Round)
        }
        SettingGlyph.BOLT_STREAM -> {
            val p = Path().apply {
                moveTo(w * 0.56f, h * 0.12f)
                lineTo(w * 0.22f, h * 0.54f)
                lineTo(w * 0.48f, h * 0.54f)
                lineTo(w * 0.42f, h * 0.88f)
                lineTo(w * 0.78f, h * 0.46f)
                lineTo(w * 0.52f, h * 0.46f)
                close()
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.BUFFER_BAR, SettingGlyph.SLIM_BAR -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.40f), Size(w * 0.80f, h * 0.20f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawRoundRect(c, Offset(w * 0.14f, h * 0.44f), Size(w * 0.46f, h * 0.12f), CornerRadius(w * 0.06f, w * 0.06f))
        }
        SettingGlyph.MUSIC_AAC -> {
            drawLine(c, Offset(w * 0.40f, h * 0.70f), Offset(w * 0.40f, h * 0.22f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.40f, h * 0.22f), Offset(w * 0.78f, h * 0.16f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.78f, h * 0.16f), Offset(w * 0.78f, h * 0.62f), sw, StrokeCap.Round)
            drawCircle(c, w * 0.11f, Offset(w * 0.30f, h * 0.72f), style = st)
            drawCircle(c, w * 0.11f, Offset(w * 0.68f, h * 0.64f), style = st)
        }
        SettingGlyph.WRENCH_DIAG -> {
            drawLine(c, Offset(w * 0.22f, h * 0.78f), Offset(w * 0.62f, h * 0.38f), sw, StrokeCap.Round)
            drawArc(c, 45f, 270f, false, Offset(w * 0.48f, h * 0.14f), Size(w * 0.36f, h * 0.36f), style = st)
        }
        SettingGlyph.SUBTITLE_CC -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.20f), Size(w * 0.80f, h * 0.60f), CornerRadius(w * 0.12f, w * 0.12f), style = st)
            drawLine(c, Offset(w * 0.24f, h * 0.56f), Offset(w * 0.52f, h * 0.56f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.60f, h * 0.56f), Offset(w * 0.76f, h * 0.56f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.24f, h * 0.68f), Offset(w * 0.70f, h * 0.68f), sw, StrokeCap.Round)
        }
        SettingGlyph.HEADPHONES_TRACK -> {
            drawArc(c, 180f, 180f, false, Offset(w * 0.16f, h * 0.16f), Size(w * 0.68f, h * 0.64f), style = st)
            drawRoundRect(c, Offset(w * 0.14f, h * 0.50f), Size(w * 0.18f, h * 0.32f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
            drawRoundRect(c, Offset(w * 0.68f, h * 0.50f), Size(w * 0.18f, h * 0.32f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
        }
        SettingGlyph.FILTER_FUNNEL -> {
            val p = Path().apply {
                moveTo(w * 0.14f, h * 0.20f)
                lineTo(w * 0.86f, h * 0.20f)
                lineTo(w * 0.58f, h * 0.54f)
                lineTo(w * 0.58f, h * 0.82f)
                lineTo(w * 0.42f, h * 0.74f)
                lineTo(w * 0.42f, h * 0.54f)
                close()
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.HOME_LAYOUT -> {
            drawRoundRect(c, Offset(w * 0.12f, h * 0.14f), Size(w * 0.76f, h * 0.26f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
            drawRoundRect(c, Offset(w * 0.12f, h * 0.52f), Size(w * 0.34f, h * 0.34f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
            drawRoundRect(c, Offset(w * 0.54f, h * 0.52f), Size(w * 0.34f, h * 0.34f), CornerRadius(w * 0.08f, w * 0.08f), style = st)
        }
        SettingGlyph.CARD_GALLERY -> {
            drawRoundRect(c, Offset(w * 0.12f, h * 0.22f), Size(w * 0.56f, h * 0.56f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(c, Offset(w * 0.76f, h * 0.28f), Offset(w * 0.88f, h * 0.28f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.76f, h * 0.50f), Offset(w * 0.88f, h * 0.50f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.76f, h * 0.72f), Offset(w * 0.88f, h * 0.72f), sw, StrokeCap.Round)
        }
        SettingGlyph.INFO_BADGE -> {
            drawCircle(c, w * 0.38f, Offset(cx, cy), style = st)
            drawCircle(c, w * 0.05f, Offset(cx, h * 0.32f))
            drawLine(c, Offset(cx, h * 0.46f), Offset(cx, h * 0.70f), sw, StrokeCap.Round)
        }
        SettingGlyph.DOCK_BAR -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.16f), Size(w * 0.80f, h * 0.68f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(c, Offset(w * 0.34f, h * 0.16f), Offset(w * 0.34f, h * 0.84f), sw, StrokeCap.Round)
        }
        SettingGlyph.NAV_SLIDERS, SettingGlyph.TOOLBAR_ORDER -> {
            drawLine(c, Offset(w * 0.14f, h * 0.28f), Offset(w * 0.86f, h * 0.28f), sw, StrokeCap.Round)
            drawCircle(c, w * 0.09f, Offset(w * 0.36f, h * 0.28f))
            drawLine(c, Offset(w * 0.14f, h * 0.52f), Offset(w * 0.86f, h * 0.52f), sw, StrokeCap.Round)
            drawCircle(c, w * 0.09f, Offset(w * 0.66f, h * 0.52f))
            drawLine(c, Offset(w * 0.14f, h * 0.76f), Offset(w * 0.86f, h * 0.76f), sw, StrokeCap.Round)
            drawCircle(c, w * 0.09f, Offset(w * 0.42f, h * 0.76f))
        }
        SettingGlyph.ZOOM_SCALE -> {
            drawCircle(c, w * 0.28f, Offset(w * 0.44f, h * 0.44f), style = st)
            drawLine(c, Offset(w * 0.64f, h * 0.64f), Offset(w * 0.86f, h * 0.86f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.34f, h * 0.44f), Offset(w * 0.54f, h * 0.44f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.44f, h * 0.34f), Offset(w * 0.44f, h * 0.54f), sw, StrokeCap.Round)
        }
        SettingGlyph.COLUMNS_GRID -> {
            for (x in listOf(0.14f, 0.42f, 0.70f)) {
                drawRoundRect(c, Offset(w * x, h * 0.18f), Size(w * 0.18f, h * 0.64f), CornerRadius(w * 0.05f, w * 0.05f), style = st)
            }
        }
        SettingGlyph.DIAMOND_GLASS -> {
            val p = Path().apply {
                moveTo(cx, h * 0.12f)
                lineTo(w * 0.86f, cy)
                lineTo(cx, h * 0.88f)
                lineTo(w * 0.14f, cy)
                close()
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.BELL_SOUND -> {
            val p = Path().apply {
                moveTo(w * 0.22f, h * 0.68f)
                lineTo(w * 0.78f, h * 0.68f)
                lineTo(w * 0.70f, h * 0.44f)
                cubicTo(w * 0.70f, h * 0.18f, w * 0.30f, h * 0.18f, w * 0.30f, h * 0.44f)
                close()
            }
            drawPath(p, c, style = st)
            drawArc(c, 0f, 180f, false, Offset(w * 0.40f, h * 0.68f), Size(w * 0.20f, h * 0.16f), style = st)
        }
        SettingGlyph.EYE_CONTRAST -> {
            val p = Path().apply {
                moveTo(w * 0.10f, cy)
                quadraticTo(cx, h * 0.16f, w * 0.90f, cy)
                quadraticTo(cx, h * 0.84f, w * 0.10f, cy)
            }
            drawPath(p, c, style = st)
            drawCircle(c, w * 0.13f, Offset(cx, cy), style = st)
        }
        SettingGlyph.HUD_CORNER -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.18f), Size(w * 0.80f, h * 0.64f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawRoundRect(c, Offset(w * 0.54f, h * 0.28f), Size(w * 0.26f, h * 0.14f), CornerRadius(w * 0.05f, w * 0.05f))
        }
        SettingGlyph.BROOM_CLEAN -> {
            drawLine(c, Offset(w * 0.24f, h * 0.20f), Offset(w * 0.58f, h * 0.54f), sw, StrokeCap.Round)
            val p = Path().apply {
                moveTo(w * 0.46f, h * 0.62f)
                lineTo(w * 0.66f, h * 0.42f)
                lineTo(w * 0.86f, h * 0.74f)
                lineTo(w * 0.62f, h * 0.86f)
                close()
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.TRASH_RESET -> {
            drawLine(c, Offset(w * 0.18f, h * 0.26f), Offset(w * 0.82f, h * 0.26f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.38f, h * 0.16f), Offset(w * 0.62f, h * 0.16f), sw, StrokeCap.Round)
            val p = Path().apply {
                moveTo(w * 0.26f, h * 0.26f)
                lineTo(w * 0.32f, h * 0.84f)
                lineTo(w * 0.68f, h * 0.84f)
                lineTo(w * 0.74f, h * 0.26f)
            }
            drawPath(p, c, style = st)
        }
        SettingGlyph.TERMINAL_LOG -> {
            drawRoundRect(c, Offset(w * 0.10f, h * 0.18f), Size(w * 0.80f, h * 0.64f), CornerRadius(w * 0.10f, w * 0.10f), style = st)
            drawLine(c, Offset(w * 0.26f, h * 0.38f), Offset(w * 0.40f, h * 0.50f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.40f, h * 0.50f), Offset(w * 0.26f, h * 0.62f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.50f, h * 0.62f), Offset(w * 0.72f, h * 0.62f), sw, StrokeCap.Round)
        }
        SettingGlyph.BUG_FEEDBACK -> {
            drawOval(c, Offset(w * 0.30f, h * 0.26f), Size(w * 0.40f, h * 0.52f), style = st)
            drawLine(c, Offset(w * 0.14f, h * 0.38f), Offset(w * 0.28f, h * 0.42f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.72f, h * 0.42f), Offset(w * 0.86f, h * 0.38f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.14f, h * 0.62f), Offset(w * 0.28f, h * 0.58f), sw, StrokeCap.Round)
            drawLine(c, Offset(w * 0.72f, h * 0.58f), Offset(w * 0.86f, h * 0.62f), sw, StrokeCap.Round)
        }
    }
}
