// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import java.util.Locale
import kotlin.math.roundToInt

internal object KinoStartSpecBadgeExtractorSupport {
    private fun badge(
        id: String,
        label: String,
        group: String,
        priority: Int,
        fillArgb: Long,
        solidFillArgb: Long,
        strokeArgb: Long,
        textArgb: Long,
    ): StartSpecBanner.Badge =
        StartSpecBanner.Badge(
            id,
            label,
            group,
            priority,
            fillArgb.toInt(),
            solidFillArgb.toInt(),
            strokeArgb.toInt(),
            textArgb.toInt(),
        )

    @JvmStatic
    fun resolutionFromDimensions(w: Int, h: Int): StartSpecBanner.Badge {
        val longEdge = maxOf(w, h)
        val shortEdge = minOf(w, h)
        return when {
            longEdge >= 7200 || shortEdge >= 4000 ->
                badge("res_8k", "8K", "resolution", 10, 0x2eff9f0a, 0xeb3a2810, 0x66ff9f0a, 0xffffb340)
            longEdge >= 3600 || shortEdge >= 2000 ->
                badge("res_4k", "4K", "resolution", 10, 0x2eff9f0a, 0xeb3a2810, 0x66ff9f0a, 0xffffb340)
            longEdge >= 2400 || shortEdge >= 1360 ->
                badge("res_2k", "2K", "resolution", 11, 0x29f5f5f7, 0xeb1e1e22, 0x5cf5f5f7, 0xfff5f5f7)
            longEdge >= 1800 || shortEdge >= 1000 ->
                badge("res_1080p", "1080P", "resolution", 12, 0x29f5f5f7, 0xeb1e1e22, 0x5cf5f5f7, 0xfff5f5f7)
            longEdge >= 1200 || shortEdge >= 680 ->
                badge("res_720p", "720P", "resolution", 13, 0x33787884, 0xeb1e1e22, 0x4deeeef1, 0xffd4d4d7)
            else ->
                badge("res_sd", "SD", "resolution", 14, 0x33787884, 0xeb1e1e22, 0x4deeeef1, 0xffd4d4d7)
        }
    }

    @JvmStatic
    fun hasToken(lower: String, token: String): Boolean {
        var idx = lower.indexOf(token)
        while (idx >= 0) {
            val leftOk = idx == 0 || !isAsciiAlphaNum(lower[idx - 1])
            val end = idx + token.length
            val rightOk = end >= lower.length || !isAsciiAlphaNum(lower[end])
            if (leftOk && rightOk) return true
            idx = lower.indexOf(token, idx + 1)
        }
        return false
    }

    private fun isAsciiAlphaNum(c: Char): Boolean = (c in 'a'..'z') || (c in '0'..'9')

    @JvmStatic
    fun extractFromText(raw: String?, isTrack: Boolean): LinkedHashMap<String, StartSpecBanner.Badge> {
        val out = LinkedHashMap<String, StartSpecBanner.Badge>()
        if (raw.isNullOrEmpty()) return out
        val lower = raw.lowercase(Locale.ROOT)

        // Resolution
        when {
            hasToken(lower, "8k") || hasToken(lower, "4320p") ->
                out["resolution"] = badge("res_8k", "8K", "resolution", 10, 0x2eff9f0a, 0xeb3a2810, 0x66ff9f0a, 0xffffb340)
            hasToken(lower, "4k") || hasToken(lower, "2160p") || hasToken(lower, "uhd") || raw.contains("4K") ->
                out["resolution"] = badge("res_4k", "4K", "resolution", 10, 0x2eff9f0a, 0xeb3a2810, 0x66ff9f0a, 0xffffb340)
            hasToken(lower, "1440p") || hasToken(lower, "2k") ->
                out["resolution"] = badge("res_2k", "2K", "resolution", 11, 0x29f5f5f7, 0xeb1e1e22, 0x5cf5f5f7, 0xfff5f5f7)
            hasToken(lower, "1080p") || hasToken(lower, "fhd") ->
                out["resolution"] = badge("res_1080p", "1080P", "resolution", 12, 0x29f5f5f7, 0xeb1e1e22, 0x5cf5f5f7, 0xfff5f5f7)
            hasToken(lower, "720p") ->
                out["resolution"] = badge("res_720p", "720P", "resolution", 13, 0x33787884, 0xeb1e1e22, 0x4deeeef1, 0xffd4d4d7)
        }

        // Dynamic range
        when {
            lower.contains("dolby vision") || hasToken(lower, "dv") || hasToken(lower, "dovi") || raw.contains("杜比视界") ->
                out["dynamic_range"] = badge("dr_dv", "DV", "dynamic_range", 20, 0x2ebf5af2, 0xeb1e1e22, 0x66bf5af2, 0xffd9d9dc)
            lower.contains("hdr10+") || lower.contains("hdr10plus") ->
                out["dynamic_range"] = badge("dr_hdr10_plus", "HDR10+", "dynamic_range", 21, 0x2e0a84ff, 0xeb1e1e22, 0x660a84ff, 0xfff5f5f7)
            hasToken(lower, "hlg") ->
                out["dynamic_range"] = badge("dr_hlg", "HLG", "dynamic_range", 23, 0x2e0a84ff, 0xeb1e1e22, 0x660a84ff, 0xfff5f5f7)
            hasToken(lower, "hdr10") || hasToken(lower, "hdr") ->
                out["dynamic_range"] = badge(
                    "dr_hdr10",
                    if (hasToken(lower, "hdr10")) "HDR10" else "HDR",
                    "dynamic_range",
                    22,
                    0x2e0a84ff,
                    0xeb1e1e22,
                    0x660a84ff,
                    0xfff5f5f7,
                )
        }

        // Audio
        when {
            hasToken(lower, "atmos") || raw.contains("全景声") ->
                out["audio"] = badge("aud_atmos", "ATMOS", "audio", 30, 0x2e0a84ff, 0xeb1e1e22, 0x66f5f5f7, 0xfff5f5f7)
            lower.contains("truehd") ->
                out["audio"] = badge("aud_truehd", "TrueHD", "audio", 31, 0x2e0a84ff, 0xeb1e1e22, 0x66f5f5f7, 0xfff5f5f7)
            lower.contains("dts:x") || lower.contains("dts-x") || lower.contains("dtsx") ->
                out["audio"] = badge("aud_dtsx", "DTS:X", "audio", 32, 0x2e0a84ff, 0xeb1e1e22, 0x66f5f5f7, 0xfff5f5f7)
            lower.contains("dts-hd") || lower.contains("dtshd") ->
                out["audio"] = badge("aud_dtshd", "DTS-HD", "audio", 33, 0x38787884, 0xeb1e1e22, 0x3bffffff, 0xfff5f5f7)
            lower.contains("dd+") || hasToken(lower, "ddp") || hasToken(lower, "eac3") || lower.contains("e-ac-3") ->
                out["audio"] = badge("aud_ddp", "DD+", "audio", 34, 0x38787884, 0xeb1e1e22, 0x3bffffff, 0xfff5f5f7)
            hasToken(lower, "ac3") || hasToken(lower, "dd5.1") || lower.contains("dd 5.1") || hasToken(lower, "dd") ->
                out["audio"] = badge("aud_ac3", "DD", "audio", 35, 0x38787884, 0xeb1e1e22, 0x3bffffff, 0xfff5f5f7)
            hasToken(lower, "flac") ->
                out["audio"] = badge("aud_flac", "FLAC", "audio", 36, 0x38787884, 0xeb1e1e22, 0x3bffffff, 0xfff5f5f7)
            hasToken(lower, "aac") && isTrack ->
                out["audio"] = badge("aud_aac", "AAC", "audio", 37, 0x38787884, 0xeb1e1e22, 0x3bffffff, 0xfff5f5f7)
        }

        // Source quality (metadata channel)
        if (!isTrack) {
            when {
                hasToken(lower, "remux") ->
                    out["source_quality"] = badge("src_remux", "REMUX", "source_quality", 25, 0x2930d158, 0xeb1e1e22, 0x5c30d158, 0xff63e682)
                lower.contains("blu-ray") || hasToken(lower, "bluray") || hasToken(lower, "bdmv") || raw.contains("原盘") ->
                    out["source_quality"] = badge("src_bluray", "BluRay", "source_quality", 26, 0x2930d158, 0xeb1e1e22, 0x5c30d158, 0xff63e682)
                lower.contains("web-dl") || hasToken(lower, "webdl") ->
                    out["source_quality"] = badge("src_webdl", "WEB-DL", "source_quality", 27, 0x26f5f5f7, 0xeb1e1e22, 0x52f5f5f7, 0xfff5f5f7)
            }
        }

        // Codec
        when {
            hasToken(lower, "av1") || hasToken(lower, "av01") ->
                out["codec"] = badge("codec_av1", "AV1", "codec", 40, 0x29787884, 0xeb1e1e22, 0x29ffffff, 0xffd4d4d7)
            hasToken(lower, "hevc") || hasToken(lower, "h265") || lower.contains("h.265") || hasToken(lower, "x265") ->
                out["codec"] = badge("codec_hevc", "HEVC", "codec", 41, 0x29787884, 0xeb1e1e22, 0x29ffffff, 0xffd4d4d7)
            hasToken(lower, "avc") || hasToken(lower, "h264") || lower.contains("h.264") || hasToken(lower, "x264") ->
                out["codec"] = badge("codec_avc", "H.264", "codec", 42, 0x29787884, 0xeb1e1e22, 0x29ffffff, 0xffd4d4d7)
            hasToken(lower, "vp9") || hasToken(lower, "vp09") ->
                out["codec"] = badge("codec_vp9", "VP9", "codec", 43, 0x29787884, 0xeb1e1e22, 0x29ffffff, 0xffd4d4d7)
        }

        return out
    }

    @JvmStatic
    fun computeSafeMargins(
        safeLeftPx: Int,
        safeTopPx: Int,
        topHeaderBottomPx: Int,
        controlsVisible: Boolean,
        density: Float,
    ): IntArray {
        val dp10 = (10f * density).roundToInt()
        val dp12 = (12f * density).roundToInt()
        val dp16 = (16f * density).roundToInt()
        val left = maxOf(dp16, safeLeftPx + dp12)
        var top = maxOf(dp16, safeTopPx + dp12)
        if (controlsVisible && topHeaderBottomPx > 0) {
            top = maxOf(top, topHeaderBottomPx + dp10)
        }
        return intArrayOf(left, top)
    }
}
