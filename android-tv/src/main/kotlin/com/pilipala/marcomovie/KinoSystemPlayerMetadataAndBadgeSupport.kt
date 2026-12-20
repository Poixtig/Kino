// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.net.Uri
import org.json.JSONObject
import java.util.Locale

internal object KinoSystemPlayerMetadataAndBadgeSupport {
    private val SUB_DIGITS_REGEX = Regex("\\d+")
    private val SUB_ASS_TAG_REGEX = Regex("\\{\\\\[^}]*\\}")
    private val SUB_HTML_TAG_REGEX = Regex("<[^>]+>")

    @JvmStatic
    fun formatVideoResolution(
        width: Int,
        height: Int,
        videoTag: String?,
        audioTag: String?,
    ): String {
        if (width <= 0 || height <= 0) return "分辨率未知"
        val longEdge = maxOf(width, height)
        val tier = when {
            longEdge >= 3800 -> "4K "
            longEdge >= 2500 -> "2K "
            longEdge >= 1900 -> "1080P "
            longEdge >= 1200 -> "720P "
            else -> ""
        }
        val sb = StringBuilder()
        sb.append(tier).append(width).append(" × ").append(height)
        if (!videoTag.isNullOrEmpty()) sb.append(" · ").append(videoTag)
        if (!audioTag.isNullOrEmpty()) sb.append(" · ").append(audioTag)
        return sb.toString()
    }

    @JvmStatic
    fun combinedMetadataLower(options: JSONObject?, mediaUri: Uri?): String {
        val sb = StringBuilder()
        if (options != null) {
            val ep = options.optString("_episodeName", "")
            val line = options.optString("_lineName", "")
            if (ep.isNotEmpty()) sb.append(ep).append(' ')
            if (line.isNotEmpty()) sb.append(line).append(' ')
        }
        val path = mediaUri?.path
        if (path != null) sb.append(path)
        return sb.toString().lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun isHdrFromMetadata(width: Int, height: Int, metaLower: String?): Boolean {
        if (metaLower.isNullOrEmpty()) return false
        return (width >= 1920 || height >= 1080) && (
            metaLower.contains("hdr") ||
                metaLower.contains("dovi") ||
                metaLower.contains("dolby vision") ||
                metaLower.contains("dolby.vision") ||
                metaLower.contains("杜比视界") ||
                metaLower.contains("hlg") ||
                metaLower.contains("dv.")
            )
    }

    @JvmStatic
    fun detectVideoRangeOrCodecFromMeta(metaLower: String?, codecLabel: String?): String {
        val meta = metaLower ?: ""
        if (meta.contains("dolby vision") ||
            meta.contains("dolby.vision") ||
            meta.contains("dovi") ||
            meta.contains("杜比视界") ||
            meta.contains("dv.")
        ) {
            return "DOLBY VISION"
        }
        if (meta.contains("hdr10+") || meta.contains("hdr10plus")) return "HDR10+"
        if (meta.contains("hdr")) return "HDR10"
        if (meta.contains("hlg")) return "HLG HDR"
        return codecLabel ?: ""
    }

    @JvmStatic
    fun formatAudioLabel(mimeLower: String?, channelCount: Int): String {
        val ml = mimeLower ?: ""
        val chTag = when {
            channelCount >= 8 -> " 7.1"
            channelCount == 6 -> " 5.1"
            channelCount == 2 -> " 2.0"
            channelCount == 1 -> " 1.0"
            channelCount > 0 -> " ${channelCount}CH"
            else -> ""
        }
        return when {
            ml.contains("eac3-joc") -> "DD+ ATMOS$chTag"
            ml.contains("eac3") -> "DD+$chTag"
            ml.contains("ac3") -> "DOLBY AUDIO$chTag"
            ml.contains("truehd") -> "TRUEHD$chTag"
            ml.contains("dts") -> "DTS$chTag"
            ml.contains("flac") -> "FLAC$chTag"
            ml.contains("mp4a") || ml.contains("aac") -> "AAC$chTag"
            else -> ""
        }
    }

    @JvmStatic
    fun isTextMime(mime: String?): Boolean {
        if (mime == null) return false
        return mime.startsWith("text/") ||
            mime == "application/x-subrip" ||
            mime == "application/ttml+xml" ||
            mime == "application/x-quicktime-tx3g"
    }

    @JvmStatic
    fun plainCaption(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val out = StringBuilder()
        for (line in text.replace("\r", "").split('\n')) {
            val value = line.trim()
            if (value.isEmpty() ||
                value == "WEBVTT" ||
                SUB_DIGITS_REGEX.matches(value) ||
                value.contains("-->") ||
                value.startsWith("X-TIMESTAMP-MAP")
            ) {
                continue
            }
            if (out.isNotEmpty()) out.append('\n')
            val noAss = SUB_ASS_TAG_REGEX.replace(value, "")
            out.append(SUB_HTML_TAG_REGEX.replace(noAss, ""))
        }
        return out.toString()
    }

    @JvmStatic
    fun formatTrackLabel(
        language: String?,
        type: Int,
        ordinal: Int,
        isExternal: Boolean,
        isSelected: Boolean,
    ): String {
        val lang = if (language == null || language == "und") {
            if (type == 1) "音轨" else "字幕"
        } else {
            language
        }
        val base = if (isExternal) "外挂SRT · $lang" else "$lang $ordinal"
        return if (isSelected) "✓ $base" else base
    }

    @JvmStatic
    fun buildMediaBadges(
        width: Int,
        height: Int,
        videoTag: String?,
        audioTag: String?,
    ): ArrayList<String> {
        val out = ArrayList<String>(4)
        val longEdge = maxOf(width, height)
        val tier = when {
            longEdge >= 3800 -> "4K"
            longEdge >= 2500 -> "2K"
            longEdge >= 1900 -> "1080P"
            longEdge >= 1200 -> "720P"
            width > 0 && height > 0 -> "${height}P"
            else -> ""
        }
        if (tier.isNotEmpty()) out.add(tier)
        if (!videoTag.isNullOrEmpty()) out.add(videoTag)
        if (!audioTag.isNullOrEmpty()) out.add(audioTag)
        out.add("系统播放")
        return out
    }
}
