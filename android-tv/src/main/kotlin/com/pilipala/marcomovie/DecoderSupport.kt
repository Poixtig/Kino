// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import org.json.JSONObject

/** Runtime capability checks: a packaged library is not assumed to have loaded. */
internal object DecoderSupport {
    private val AUDIO_MIMES = arrayOf(
        "audio/ac3",
        "audio/eac3",
        "audio/vnd.dts",
        "audio/vnd.dts.hd",
        "audio/true-hd",
        "audio/flac",
        "audio/opus",
        "audio/alac",
        "audio/mp4a-latm",
    )

    @JvmStatic
    @Synchronized
    fun configure() {
        // Hardware MediaCodec handles AV1/VP9; MPV and FFmpeg provide native/audio fallback.
    }

    @JvmStatic
    fun capabilities(): JSONObject {
        configure()
        val result = JSONObject()
        try {
            result.put("ffmpeg", FfmpegLibrary.isAvailable())
            result.put("ffmpeg_version", FfmpegLibrary.getVersion().toString())
            result.put("mpv", MpvPlayer.isAvailable())
            result.put("native_python", NativePythonEngine.isAvailable())
            val audio = JSONObject()
            for (mime in AUDIO_MIMES) {
                audio.put(mime, FfmpegLibrary.supportsFormat(mime))
            }
            result.put("audio", audio)
        } catch (error: LinkageError) {
            try { result.put("error", error.javaClass.simpleName) } catch (_: Exception) {}
        } catch (error: Exception) {
            try { result.put("error", error.javaClass.simpleName) } catch (_: Exception) {}
        }
        return result
    }

    @JvmStatic
    @JvmOverloads
    fun description(tvDevice: Boolean = true): String {
        val c = capabilities()
        val hwLabel = if (tvDevice) "电视解码能力" else "设备硬件解码能力"
        val mpvStatus = if (c.optBoolean("mpv")) "已就绪 · 支持 HDR 色调映射 / Anime4K / ASS 字幕" else "未能加载"
        val pyStatus = if (c.optBoolean("native_python")) "已就绪 · 原生执行 Python 爬虫源" else "未能加载"
        val ffStatus = if (c.optBoolean("ffmpeg")) "已就绪 · ${c.optString("ffmpeg_version")}" else "未能加载"
        return "MPV 高画质内核 (libmpv / libplacebo)：$mpvStatus\n" +
            "内置 CPython 3.11 引擎：$pyStatus\n" +
            "FFmpeg 音频扩展：$ffStatus\n\n" +
            "默认优先使用$hwLabel（含硬件 AV1 / VP9 解码）。MPV 内核适用于高码率 4K HDR、ASS 特效字幕与 Anime4K 实时超分场景；FFmpeg 扩展用于补充多声道音频解码。系统播放器不使用这些扩展。"
    }
}
