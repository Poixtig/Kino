package com.pilipala.marcomovie;

import androidx.media3.decoder.ffmpeg.FfmpegLibrary;
import org.json.JSONObject;

/** Runtime capability checks: a packaged library is not assumed to have loaded. */
final class DecoderSupport {
    static synchronized void configure() {
        // Hardware MediaCodec handles AV1/VP9; MPV and FFmpeg provide native/audio fallback.
    }

    static JSONObject capabilities() {
        configure();
        JSONObject result = new JSONObject();
        try {
            result.put("ffmpeg", FfmpegLibrary.isAvailable());
            result.put("ffmpeg_version", String.valueOf(FfmpegLibrary.getVersion()));
            result.put("mpv", MpvPlayer.isAvailable());
            result.put("native_python", NativePythonEngine.isAvailable());
            JSONObject audio = new JSONObject();
            for (String mime :
                    new String[] {
                        "audio/ac3",
                        "audio/eac3",
                        "audio/vnd.dts",
                        "audio/vnd.dts.hd",
                        "audio/true-hd",
                        "audio/flac",
                        "audio/opus",
                        "audio/alac",
                        "audio/mp4a-latm"
                    }) audio.put(mime, FfmpegLibrary.supportsFormat(mime));
            result.put("audio", audio);
        } catch (LinkageError | Exception error) {
            try {
                result.put("error", error.getClass().getSimpleName());
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    static String description() {
        return description(true);
    }

    static String description(boolean tvDevice) {
        JSONObject c = capabilities();
        String hwLabel = tvDevice ? "电视解码能力" : "设备硬件解码能力";
        return "MPV 高画质内核 (libmpv / libplacebo)："
                + (c.optBoolean("mpv") ? "已就绪 · 支持 HDR 色调映射 / Anime4K / ASS 字幕" : "未能加载")
                + "\n内置 CPython 3.11 引擎："
                + (c.optBoolean("native_python") ? "已就绪 · 原生执行 Python 爬虫源" : "未加载（回退 Skulpt）")
                + "\nFFmpeg 音频扩展："
                + (c.optBoolean("ffmpeg") ? "已就绪 · " + c.optString("ffmpeg_version") : "未能加载")
                + "\n\n默认优先使用"
                + hwLabel
                + "（含硬件 AV1 / VP9 解码）。MPV 内核适用于高码率 4K HDR、ASS 特效字幕与 Anime4K 实时超分场景；FFmpeg 扩展用于补充多声道音频解码。系统播放器不使用这些扩展。";
    }
}
