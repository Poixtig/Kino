// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale
import org.json.JSONObject

/**
 * Media3 playback diagnostics, resolution/badge formatting, and decoder telemetry extracted from
 * [MoviePlayer].
 */
internal object KinoMoviePlayerDiagnostics {

    private val DV_PROFILE_REGEX = Regex("(?:dvhe|dvh1|dav1)\\.0*(\\d+)")

    @JvmStatic
    fun isSoftwareVideoDecoderName(name: String?): Boolean {
        val lower = name?.lowercase(Locale.ROOT) ?: ""
        return lower.contains("ffmpeg") ||
            lower.contains("dav1d") ||
            lower.contains("libvpx") ||
            lower.startsWith("c2.android.") ||
            lower.startsWith("omx.google.")
    }

    @JvmStatic
    fun shortContainerFormat(options: JSONObject?, uri: Uri?, mediaMime: String?): String {
        val epName = options?.optString("_episodeName", "")?.lowercase(Locale.ROOT) ?: ""
        val u = uri?.toString()?.lowercase(Locale.ROOT) ?: ""
        val m = mediaMime?.lowercase(Locale.ROOT) ?: ""
        if (m.contains("mpegurl") || u.contains(".m3u8")) return "HLS"
        if (m.contains("dash") || u.contains(".mpd")) return "DASH"
        if (m.contains("matroska")) return "MKV"
        val detected = KinoMediaCodecFormatter.detectKnownContainer(epName, uri)
        if (detected.isNotEmpty()) return detected
        return ""
    }

    @JvmStatic
    fun videoResolution(
        exo: ExoPlayer?,
        released: Boolean,
        options: JSONObject?,
        uri: Uri?,
        mediaMime: String?,
    ): String {
        if (released || exo == null) return "分辨率未知"
        val format = exo.videoFormat
        val audioFormat = exo.audioFormat
        val videoSize = exo.videoSize
        val w = if (format != null && format.width > 0) format.width else (videoSize?.width ?: 0)
        val h = if (format != null && format.height > 0) format.height else (videoSize?.height ?: 0)
        if (w <= 0 || h <= 0) return "分辨率未知"
        val longEdge = maxOf(w, h)
        val tier =
            when {
                longEdge >= 3800 -> "4K "
                longEdge >= 2500 -> "2K "
                longEdge >= 1900 -> "1080P "
                longEdge >= 1200 -> "720P "
                else -> ""
            }
        val sb = StringBuilder()
        sb.append(tier).append(w).append(" × ").append(h)
        val vCodec =
            if (format != null) KinoMediaCodecFormatter.shortVideoCodec(format.sampleMimeType)
            else ""
        if (vCodec.isNotEmpty()) sb.append(" · ").append(vCodec)
        if (format != null &&
            format.colorInfo != null &&
            ColorInfo.isTransferHdr(format.colorInfo) &&
            "杜比视界" != vCodec
        ) {
            sb.append(" HDR")
        }
        val aCodec =
            if (audioFormat != null) {
                KinoMediaCodecFormatter.shortAudioCodec(audioFormat.sampleMimeType)
            } else {
                ""
            }
        if (aCodec.isNotEmpty()) sb.append(" · ").append(aCodec)
        val container = shortContainerFormat(options, uri, mediaMime)
        if (container.isNotEmpty()) sb.append(" · ").append(container)
        return sb.toString()
    }

    @JvmStatic
    fun mediaBadges(
        exo: ExoPlayer?,
        released: Boolean,
        videoDecoder: String?,
        ijkMode: Boolean,
    ): MutableList<String> {
        val out = ArrayList<String>(4)
        if (released || exo == null) return out
        val vf = exo.videoFormat
        val af = exo.audioFormat
        val videoSize = exo.videoSize
        val w = if (vf != null && vf.width > 0) vf.width else (videoSize?.width ?: 0)
        val h = if (vf != null && vf.height > 0) vf.height else (videoSize?.height ?: 0)
        val longEdge = maxOf(w, h)
        val tier =
            when {
                longEdge >= 3800 -> "4K"
                longEdge >= 2500 -> "2K"
                longEdge >= 1900 -> "1080P"
                longEdge >= 1200 -> "720P"
                w > 0 && h > 0 -> "${h}P"
                else -> ""
            }
        val vMime = vf?.sampleMimeType?.lowercase(Locale.ROOT) ?: ""
        val vCodecs = vf?.codecs?.lowercase(Locale.ROOT) ?: ""
        val isDv =
            vMime.contains("dolby-vision") ||
                vCodecs.contains("dvhe") ||
                vCodecs.contains("dvh1") ||
                vCodecs.contains("dav1")
        var dvProfile = ""
        if (isDv) {
            val match = DV_PROFILE_REGEX.find(vCodecs)
            if (match != null) dvProfile = "P${match.groupValues[1]}"
        }
        if (dvProfile.isNotEmpty() && tier.isNotEmpty()) {
            out.add("DOLBY $dvProfile · $tier")
        } else if (tier.isNotEmpty()) {
            out.add(tier)
        }

        if (isDv) {
            out.add("DOLBY VISION")
        } else if (vf != null && vf.colorInfo != null && ColorInfo.isTransferHdr(vf.colorInfo)) {
            out.add(
                if (vf.colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG) "HLG HDR" else "HDR10"
            )
        } else if (vf != null) {
            val vc = KinoMediaCodecFormatter.shortVideoCodec(vf.sampleMimeType)
            if (vc.isNotEmpty() && "杜比视界" != vc) out.add(vc)
        }

        val audioMimeRaw = af?.sampleMimeType
        if (af != null && audioMimeRaw != null) {
            val am = audioMimeRaw.lowercase(Locale.ROOT)
            val ch = af.channelCount
            val chTag =
                when {
                    ch == 8 -> " 7.1"
                    ch == 6 -> " 5.1"
                    ch == 2 -> " 2.0"
                    ch == 1 -> " 1.0"
                    ch > 0 -> " ${ch}CH"
                    else -> ""
                }
            when {
                am.contains("eac3-joc") -> out.add("DD+ ATMOS$chTag")
                am.contains("eac3") -> out.add("DD+$chTag")
                am.contains("ac3") -> out.add("DOLBY AUDIO$chTag")
                am.contains("truehd") -> out.add("TRUEHD$chTag")
                am.contains("vnd.dts.hd") -> out.add("DTS-HD$chTag")
                am.contains("dts") -> out.add("DTS$chTag")
                am.contains("flac") -> out.add("FLAC$chTag")
                am.contains("opus") -> out.add("OPUS$chTag")
                am.contains("mp4a") || am.contains("aac") -> out.add("AAC$chTag")
                am.contains("mpeg") || am.contains("mp3") -> out.add("MP3")
            }
        }

        val swDec = isSoftwareVideoDecoderName(videoDecoder)
        out.add(if (ijkMode) "IJK 播放" else if (swDec) "软解播放" else "原生播放")
        return out
    }

    @JvmStatic
    fun decoderDiagnostics(
        exo: ExoPlayer?,
        released: Boolean,
        videoDecoder: String?,
        audioDecoder: String?,
        outputStateName: String?,
        lastTlsError: Boolean,
        failedDecoderName: String?,
        failedDecoderCode: String?,
        hasVideoTrack: Boolean?,
        firstFrameMs: Long,
    ): JSONObject {
        val info =
            JSONObject()
                .put("video_decoder", videoDecoder ?: "")
                .put("audio_decoder", audioDecoder ?: "")
                .put("output_state", outputStateName ?: "")
                .put("tls_error", lastTlsError)
        if (!failedDecoderName.isNullOrEmpty()) {
            info.put("video_init_failed_decoder", failedDecoderName)
                .put("video_init_failure_code", failedDecoderCode ?: "")
        }
        if (hasVideoTrack != null) {
            info.put("has_video_track", hasVideoTrack)
        }
        if (released || exo == null) return info
        val vf = exo.videoFormat
        val af = exo.audioFormat
        if (vf != null) {
            info.put("video_mime", vf.sampleMimeType)
                .put("width", vf.width)
                .put("height", vf.height)
                .put("frame_rate", vf.frameRate.toDouble())
            val colorInfo = vf.colorInfo
            if (colorInfo != null) {
                info.put("color_space", colorInfo.colorSpace)
                    .put("color_transfer", colorInfo.colorTransfer)
                    .put("color_range", colorInfo.colorRange)
                    .put("luma_bitdepth", colorInfo.lumaBitdepth)
                    .put("hdr", ColorInfo.isTransferHdr(colorInfo))
            }
        }
        info.put("first_frame_ms", firstFrameMs)
        if (af != null) {
            info.put("audio_mime", af.sampleMimeType).put("channels", af.channelCount)
        }
        val vc = exo.videoDecoderCounters
        val ac = exo.audioDecoderCounters
        if (vc != null) {
            vc.ensureUpdated()
            info.put("video_rendered", vc.renderedOutputBufferCount)
                .put("video_dropped", vc.droppedBufferCount)
        }
        if (ac != null) {
            ac.ensureUpdated()
            info.put("audio_rendered", ac.renderedOutputBufferCount)
        }
        return info
    }

    @JvmStatic
    fun playbackInfo(d: JSONObject, ijkMode: Boolean, lastError: String?): String {
        val header = if (ijkMode) "IJK 兼容模式 (Media3 + FFmpeg)\n视频：" else "Exo (Media3)\n视频："
        val err = lastError ?: ""
        return header +
            d.optString("video_mime", "尚未识别") +
            " · " +
            d.optString("video_decoder", "尚未启动") +
            "\n音频：" +
            d.optString("audio_mime", "尚未识别") +
            " · " +
            d.optString("audio_decoder", "尚未启动") +
            "\n" +
            d.optInt("width") +
            " × " +
            d.optInt("height") +
            if (err.isEmpty()) "" else "\n$err"
    }
}
