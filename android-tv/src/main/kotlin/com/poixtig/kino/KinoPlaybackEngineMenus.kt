// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import kotlin.math.abs

/**
 * Playback speed, aspect ratio, external player handoff, and engine/output/decoder settings menus
 * extracted from [PlaybackControls]. Fixes null-safety on `resolved.media`/`resolved.headers` and
 * uses epsilon comparison for current playback speed selection.
 */
internal object KinoPlaybackEngineMenus {

    private val PLAYBACK_SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    private val PLAYBACK_SPEED_LABELS =
        arrayOf("0.5×", "0.75×", "1.0×", "1.25×", "1.5×", "1.75×", "2.0×")

    @JvmStatic
    fun speed(c: PlaybackControls) {
        val a = c.a ?: return
        val player = a.player ?: return
        val curSpeed = player.getSpeed()
        var current = 2
        for (i in PLAYBACK_SPEEDS.indices) {
            if (abs(PLAYBACK_SPEEDS[i] - curSpeed) < 0.01f) {
                current = i
                break
            }
        }
        c.choose("播放倍速（仅当前剧连播有效）", PLAYBACK_SPEED_LABELS, current) { i ->
            val targetSpeed = PLAYBACK_SPEEDS[i]
            a.player?.setSpeed(targetSpeed)
            c.onDanmuPlaySpeedChanged(targetSpeed)
            if (a.isTvDevice()) {
                PlaybackControls.TV_DRAMA_SPEED_SESSION.setSpeedForDrama(
                    c.site,
                    c.video,
                    targetSpeed,
                )
                if (a.prefs != null && abs(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) - 1f) > 0.001f) {
                    a.prefs.edit().putFloat(Prefs.PLAY_SPEED, 1f).apply()
                }
            } else if (a.prefs != null) {
                a.prefs.edit().putFloat(Prefs.PLAY_SPEED, targetSpeed).apply()
            }
            c.updateLabels()
        }
    }

    @JvmStatic
    fun aspect(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val prefs = a.prefs ?: return
        val labels = arrayOf("适应画面", "铺满屏幕", "16:9", "4:3", "裁切填充")
        c.choose(
            "画面比例（以后播放沿用）",
            labels,
            prefs.getInt(Prefs.ASPECT, 0),
            PlayerBubble.IntAction { i ->
                prefs.edit().putInt(Prefs.ASPECT, i).apply()
                c.resize(c.videoWidth, c.videoHeight)
                c.updateLabels()
            },
            onCancelBack,
        )
    }

    @JvmStatic
    fun openExternalPlayer(c: PlaybackControls) {
        val a = c.a ?: return
        val resolved = c.resolved
        val media = resolved?.media
        if (resolved == null ||
            !Cms.isHttp(resolved.url) ||
            (media != null &&
                (media.optJSONObject("drm") != null ||
                    media.optString("drmScheme", "").isNotEmpty()))
        ) {
            c.message("当前资源需要应用内播放")
            return
        }
        val uri = Uri.parse(resolved.url)
        if (uri.userInfo != null || uri.getQueryParameter("_kino_token") != null || uri.getQueryParameter("_mm_token") != null) {
            c.message("该资源使用应用内专用连接")
            return
        }
        val headers = resolved.headers
        val site = c.site
        if ((headers != null && headers.isNotEmpty()) ||
            (site != null && Cms.inheritedHeaders(site.api, resolved.url, site.headers).isNotEmpty())
        ) {
            c.message("该线路需要专用请求头，请选择内置播放器")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
        if (intent.resolveActivity(a.packageManager) == null) {
            c.message("电视上没有能打开此视频的其他播放器")
            return
        }
        try {
            a.startActivity(Intent.createChooser(intent, "用其他播放器打开本集"))
            if (a.playing) a.togglePlayback()
        } catch (_: ActivityNotFoundException) {
            c.message("所选播放器无法打开此资源")
        } catch (_: SecurityException) {
            c.message("所选播放器无法打开此资源")
        }
    }

    @JvmStatic
    fun engine(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val prefs = a.prefs ?: return
        val cur = prefs.getInt(Prefs.PLAYER_ENGINE, 0)
        val vals = intArrayOf(0, 3, 2, 1)
        val selected =
            when (cur) {
                3 -> 1
                2 -> 2
                1 -> 3
                else -> 0
            }
        c.choose(
            "播放器内核（以后播放沿用）",
            arrayOf(
                "Exo 播放器 (Media3 · 默认)",
                "MPV 高画质内核 (libmpv · HDR / Anime4K / ASS)",
                "IJK 兼容模式 (Media3 + FFmpeg)",
                "系统播放器 (Android Native)",
                "用电视上其他播放器打开本集",
            ),
            selected,
            PlayerBubble.IntAction { i ->
                if (i == vals.size) {
                    openExternalPlayer(c)
                } else if (i >= 0 && i < vals.size) {
                    prefs.edit().putInt(Prefs.PLAYER_ENGINE, vals[i]).apply()
                    c.updateLabels()
                    c.reload(true)
                }
            },
            onCancelBack,
        )
    }

    @JvmStatic
    fun output(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val prefs = a.prefs ?: return
        c.choose(
            "画面输出（以后播放沿用）",
            arrayOf("保真输出 · HDR 与流畅度优先", "兼容输出 · 支持应用内调色"),
            prefs.getInt(Prefs.VIDEO_OUTPUT, 0),
            PlayerBubble.IntAction { i ->
                prefs.edit().putInt(Prefs.VIDEO_OUTPUT, i).apply()
                c.reload(true)
            },
            onCancelBack,
        )
    }

    @JvmStatic
    fun decoder(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val prefs = a.prefs ?: return
        c.choose(
            "解码方式（以后播放沿用）",
            arrayOf("自动选择（默认）", "设备硬件解码", "软件解码优先（高分辨率可能较慢）"),
            prefs.getInt(Prefs.DECODER_MODE, 0),
            PlayerBubble.IntAction { i ->
                prefs.edit().putInt(Prefs.DECODER_MODE, i).apply()
                c.updateLabels()
                c.reload(true)
            },
            onCancelBack,
        )
    }

    @JvmStatic
    fun decoderMenu(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val prefs = a.prefs ?: return
        val decMode = prefs.getInt(Prefs.DECODER_MODE, 0)
        val engMode = prefs.getInt(Prefs.PLAYER_ENGINE, 0)
        val outMode = prefs.getInt(Prefs.VIDEO_OUTPUT, 0)
        val anime4k = prefs.getBoolean(Prefs.ANIME4K_ENABLED, false)
        val engLabel =
            when (engMode) {
                3 -> "MPV"
                2 -> "IJK"
                1 -> "系统"
                else -> "Exo"
            }
        val items =
            arrayOf(
                (if (engMode == 0) "✓ " else "") + "播放器内核 · Exo (Media3)",
                (if (engMode == 3) "✓ " else "") + "播放器内核 · MPV 高画质 (HDR / Anime4K / ASS)",
                (if (engMode == 2) "✓ " else "") + "播放器内核 · IJK 兼容模式 (Media3 + FFmpeg)",
                (if (engMode == 1) "✓ " else "") + "播放器内核 · 系统播放器",
                (if (decMode == 0) "✓ " else "") + "解码方式 · 自动解码（默认）",
                (if (decMode == 1) "✓ " else "") + "解码方式 · 设备硬件解码 (HW)",
                (if (decMode == 2) "✓ " else "") + "解码方式 · 软件解码优先 (SW)",
                "画面输出 · " + if (outMode == 0) "保真输出 (HDR)" else "兼容输出 (调色)",
                "Anime4K 实时超分 (MPV) · " + if (anime4k) "已开启" else "已关闭",
                "用电视上其他播放器打开本集",
            )
        val curIdx =
            when (engMode) {
                3 -> 1
                2 -> 2
                1 -> 3
                else -> 0
            }
        c.choose(
            "播放器与解码 ($engLabel · 以后播放沿用)",
            items,
            curIdx,
            PlayerBubble.IntAction { i ->
                when {
                    i in 0..3 -> {
                        val nextEng =
                            when (i) {
                                1 -> 3
                                2 -> 2
                                3 -> 1
                                else -> 0
                            }
                        prefs.edit().putInt(Prefs.PLAYER_ENGINE, nextEng).apply()
                        c.updateLabels()
                        c.reload(true)
                    }
                    i in 4..6 -> {
                        prefs.edit().putInt(Prefs.DECODER_MODE, i - 4).apply()
                        c.updateLabels()
                        c.reload(true)
                    }
                    i == 7 -> output(c, Runnable { decoderMenu(c, onCancelBack) })
                    i == 8 -> {
                        prefs.edit().putBoolean(Prefs.ANIME4K_ENABLED, !anime4k).apply()
                        c.message(
                            if (!anime4k) "已开启 Anime4K 实时超分（MPV 内核生效）"
                            else "已关闭 Anime4K 实时超分"
                        )
                        if (engMode == 3) c.reload(true)
                    }
                    i == 9 -> openExternalPlayer(c)
                }
            },
            onCancelBack,
        )
    }
}
