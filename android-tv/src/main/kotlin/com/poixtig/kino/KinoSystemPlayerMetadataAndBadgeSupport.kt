// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.net.Uri
import com.poixtig.kino.media.KinoSubtitleNativeBridge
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
            longEdge >= 7200 -> "8K "
            longEdge >= 3600 -> "4K "
            longEdge >= 2400 -> "2K "
            longEdge >= 1800 -> "1080P "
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
            KinoSubtitleTrackPolicy.hasWord(meta, "dovi") ||
            KinoSubtitleTrackPolicy.hasWord(meta, "dv") ||
            meta.contains("杜比视界")
        ) {
            return "DOLBY VISION"
        }
        if (meta.contains("hdr vivid") || meta.contains("hdr.vivid") || meta.contains("菁彩视界") || meta.contains("臻彩")) {
            return "HDR VIVID"
        }
        if (meta.contains("hdr10+") || meta.contains("hdr10plus")) return "HDR10+"
        if (KinoSubtitleTrackPolicy.hasWord(meta, "hlg")) return "HLG"
        if (KinoSubtitleTrackPolicy.hasWord(meta, "hdr10") || KinoSubtitleTrackPolicy.hasWord(meta, "hdr")) return "HDR10"
        return codecLabel ?: ""
    }

    @JvmStatic
    fun formatAudioLabel(mimeLower: String?, channelCount: Int): String {
        val ml = mimeLower ?: ""
        val chTag = when {
            channelCount >= 12 -> " 7.1.4"
            channelCount >= 8 -> " 7.1"
            channelCount == 7 -> " 6.1"
            channelCount == 6 -> " 5.1"
            channelCount == 2 -> " 2.0"
            channelCount == 1 -> " 1.0"
            channelCount > 0 -> " ${channelCount}CH"
            else -> ""
        }
        return when {
            ml.contains("eac3-joc") || (ml.contains("eac3") && ml.contains("atmos")) -> "DD+ ATMOS$chTag"
            ml.contains("truehd") && ml.contains("atmos") -> "TRUEHD ATMOS$chTag"
            ml.contains("truehd") -> "TRUEHD$chTag"
            ml.contains("dts:x") || ml.contains("dts-x") || ml.contains("dtsx") -> "DTS:X$chTag"
            ml.contains("dts-hd") || ml.contains("dtshd") -> "DTS-HD$chTag"
            ml.contains("dts") -> "DTS$chTag"
            ml.contains("av3a") || ml.contains("audio vivid") -> "AUDIO VIVID$chTag"
            ml.contains("ac-4") || ml.contains("ac4") -> "AC-4$chTag"
            ml.contains("eac3") -> "DD+$chTag"
            ml.contains("ac3") -> "DD$chTag"
            ml.contains("flac") -> "FLAC$chTag"
            ml.contains("alac") -> "ALAC$chTag"
            ml.contains("pcm") -> "LPCM$chTag"
            ml.contains("opus") -> "OPUS$chTag"
            ml.contains("mp4a") || ml.contains("aac") -> "AAC$chTag"
            else -> ""
        }
    }

    @JvmStatic
    fun isTextMime(mime: String?): Boolean {
        if (mime == null) return false
        return mime.startsWith("text/") ||
            mime == "application/x-subrip" ||
            mime == "application/x-ssa" ||
            mime == "application/ttml+xml" ||
            mime == "application/x-quicktime-tx3g" ||
            mime == "application/pgs" ||
            mime == "application/dvbsubs"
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
            val noAss = if (value.contains("{\\") || value.contains("\\N") || value.contains("\\n")) {
                KinoSubtitleNativeBridge.trySanitizeCueText(value)
                    ?: SUB_ASS_TAG_REGEX.replace(value, "")
            } else {
                value
            }
            out.append(if (noAss.indexOf('<') >= 0) SUB_HTML_TAG_REGEX.replace(noAss, "") else noAss)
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
        val readable = KinoMediaCodecFormatter.readableLanguage(language)
        val lang = if (readable.isEmpty()) {
            if (type == 1) "音轨" else "字幕"
        } else {
            readable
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
            longEdge >= 7200 -> "8K"
            longEdge >= 3600 -> "4K"
            longEdge >= 2400 -> "2K"
            longEdge >= 1800 -> "1080P"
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
