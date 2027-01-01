// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.lang.ref.WeakReference
import android.os.Looper
import android.os.Handler
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Unified 73-badge monochrome Obsidian vector cinema badge engine shared by ALL Kino screens
 * (TV Detail Nameplate, Mini Details, Detail Screen, Start Spec Banner, and Player Chrome HUD).
 *
 * Eliminates mismatched legacy WebP assets and text-pill fallbacks by rendering every recognized
 * video/HDR/Dolby/DTS/Vivid/audio/channel/source/codec/subtitle badge onto a single 24dp-grid
 * optical vector spec cached in [LruCache].
 */
internal object KinoObsidianBadges {

    private const val GLYPH_NONE = 0
    private const val GLYPH_DOLBY = 1
    private const val GLYPH_HDR_SUN = 2
    private const val GLYPH_ATMOS_WAVES = 3
    private const val GLYPH_SPEAKER = 4
    private const val GLYPH_DISC = 5
    private const val GLYPH_VIVID = 6
    private const val GLYPH_PLAY_ENGINE = 7

    private val OFFICIAL_ASSETS: Map<String, String> = mapOf(
        // Resolution & 3D
        "8k" to "badges/official/8k.png",
        "4k" to "badges/official/4k.png",
        "1080p" to "badges/official/1080p.png",
        "720p" to "badges/official/720p.png",
        "3d_mvc" to "badges/official/3d_mvc.png",
        // HDR & Cinema Picture Standards
        "dolby_vision" to "badges/official/dolby_vision.png",
        "dolby_vision_iq" to "badges/official/dolby_vision_iq.png",
        "dv_p7_fel" to "badges/official/dolby_vision.png",
        "dv_p8" to "badges/official/dolby_vision.png",
        "dolby_cinema" to "badges/official/dolby_cinema.png",
        "hdr10_plus" to "badges/official/hdr10_plus.png",
        "hdr10" to "badges/official/hdr10.png",
        "hdr_vivid" to "badges/official/hdr_vivid.png",
        "hlg" to "badges/official/hlg.png",
        "filmmaker_mode" to "badges/official/filmmaker_mode.png",
        "uhd_premium" to "badges/official/uhd_premium.png",
        // Dolby Audio Suite
        "atmos" to "badges/official/atmos.png",
        "truehd_atmos" to "badges/official/atmos.png",
        "ddp_atmos" to "badges/official/atmos.png",
        "truehd" to "badges/official/truehd.png",
        "ddp" to "badges/official/ddp.png",
        "dd" to "badges/official/dd.png",
        "ac4" to "badges/official/ac4.png",
        "dolby_audio" to "badges/official/dolby_audio.png",
        "dolby_surround" to "badges/official/dolby_surround.png",
        "dolby_pro_logic" to "badges/official/dolby_pro_logic.png",
        // DTS, Spatial, Cinema & Hi-Res Audio
        "dtsx" to "badges/official/dtsx.png",
        "dtsx_imax" to "badges/official/dtsx.png",
        "dts_hd_ma" to "badges/official/dts_hd_ma.png",
        "dts_hd_hr" to "badges/official/dts_hd_hr.png",
        "dts_hd" to "badges/official/dts_hd.png",
        "dts" to "badges/official/dts.png",
        "audio_vivid" to "badges/official/audio_vivid.png",
        "auro_3d" to "badges/official/auro_3d.png",
        "thx" to "badges/official/thx.png",
        "sdds" to "badges/official/sdds.png",
        "hires" to "badges/official/hires.png",
        "flac" to "badges/official/flac.png",
        "alac" to "badges/official/alac.png",
        "aac" to "badges/official/aac.png",
        "opus" to "badges/official/opus.png",
        // IMAX, Disc & Container Standards
        "imax" to "badges/official/imax.png",
        "imax_enhanced" to "badges/official/imax_enhanced.png",
        "uhd_bd" to "badges/official/uhd_bd.png",
        "bluray" to "badges/official/bluray.png",
        "dvd" to "badges/official/dvd.png",
        "mkv" to "badges/official/mkv.png",
        "webm" to "badges/official/webm.png",
        // Video Codecs & Captions
        "hevc" to "badges/official/hevc.png",
        "av1" to "badges/official/av1.png",
        "vvc" to "badges/official/vvc.png",
        "h264" to "badges/official/h264.png",
        "vp9" to "badges/official/vp9.png",
        "cc" to "badges/official/cc.png",
    )

    private data class BadgeSpec(
        val key: String,
        val primary: String,
        val secondary: String? = null,
        val glyph: Int = GLYPH_NONE,
    )

    private val SPECS: LinkedHashMap<String, BadgeSpec> = LinkedHashMap<String, BadgeSpec>(96).apply {
        fun reg(key: String, primary: String, secondary: String? = null, glyph: Int = GLYPH_NONE, vararg aliases: String) {
            val sp = BadgeSpec(key, primary, secondary, glyph)
            put(key, sp)
            for (a in aliases) put(a, sp)
        }

        // 1. Dolby Vision / HDR / Color Depth (14)
        reg("dolby_vision", "VISION", null, GLYPH_DOLBY, "dolby vision", "dv", "dovi")
        reg("dolby_vision_iq", "VISION IQ", null, GLYPH_DOLBY, "dv iq", "dolby vision iq")
        reg("dv_p7_fel", "VISION", "P7 FEL", GLYPH_DOLBY, "dv p7", "p7 fel", "profile 7", "fel")
        reg("dv_p8", "VISION", "P8", GLYPH_DOLBY, "dv p8", "profile 8")
        reg("dv_atmos", "VISION · ATMOS", null, GLYPH_DOLBY, "dv atmos", "dv · atmos", "dolby vision atmos")
        reg("hdr10_plus", "HDR10+", null, GLYPH_HDR_SUN, "hdr10+", "hdr10plus", "hdr10 plus")
        reg("hdr_vivid", "HDR VIVID", null, GLYPH_VIVID, "hdr vivid", "vivid", "菁彩视界", "臻彩")
        reg("hdr10", "HDR10", null, GLYPH_NONE, "hdr10")
        reg("hlg", "HLG", null, GLYPH_NONE, "hlg")
        reg("hdr", "HDR", null, GLYPH_NONE, "hdr")
        reg("12bit", "12 BIT", null, GLYPH_NONE, "12-bit", "12 bit")
        reg("10bit", "10 BIT", null, GLYPH_NONE, "10-bit", "10 bit")
        reg("3d_mvc", "3D MVC", null, GLYPH_NONE, "3d", "mvc", "3d blu-ray")
        reg("sdr", "SDR", null, GLYPH_NONE, "sdr")
        reg("dolby_cinema", "DOLBY CINEMA", null, GLYPH_DOLBY, "dolby cinema")
        reg("filmmaker_mode", "FILMMAKER", "MODE", GLYPH_NONE, "filmmaker mode", "filmmaker")
        reg("uhd_premium", "UHD PREMIUM", null, GLYPH_NONE, "ultra hd premium", "uhd premium")

        // 2. Dolby / DTS / Spatial & Lossless Audio (21)
        reg("atmos", "ATMOS", null, GLYPH_DOLBY, "dolby atmos", "atmos")
        reg("truehd_atmos", "TrueHD", "ATMOS", GLYPH_DOLBY, "truehd atmos", "truehd · atmos")
        reg("ddp_atmos", "DD+", "ATMOS", GLYPH_DOLBY, "dd+ atmos", "ddp atmos", "eac3 atmos")
        reg("truehd", "TrueHD", null, GLYPH_DOLBY, "dolby truehd", "truehd")
        reg("ddp", "DD+", null, GLYPH_DOLBY, "dd+", "ddp", "eac3", "e-ac-3", "dolby digital plus")
        reg("dd", "DD", null, GLYPH_DOLBY, "ac3", "ac-3", "dolby digital")
        reg("dolby_audio", "AUDIO", null, GLYPH_DOLBY, "dolby audio")
        reg("ac4", "AC-4", null, GLYPH_DOLBY, "ac-4", "ac4")
        reg("dtsx_imax", "DTS:X", "IMAX", GLYPH_ATMOS_WAVES, "dts:x imax", "dtsx imax")
        reg("dtsx", "DTS:X", null, GLYPH_ATMOS_WAVES, "dts:x", "dtsx", "dts-x")
        reg("dts_hd_ma", "DTS-HD", "MA", GLYPH_NONE, "dts-hd ma", "dtshd ma", "dts-hd.ma")
        reg("dts_hd_hr", "DTS-HD", "HR", GLYPH_NONE, "dts-hd hr", "dtshd hr")
        reg("dts_hd", "DTS-HD", null, GLYPH_NONE, "dts-hd", "dtshd")
        reg("dts", "DTS", null, GLYPH_NONE, "dts")
        reg("audio_vivid", "Audio Vivid", null, GLYPH_VIVID, "audio vivid", "菁彩声")
        reg("lpcm", "LPCM", null, GLYPH_SPEAKER, "pcm", "lpcm")
        reg("flac", "FLAC", null, GLYPH_SPEAKER, "flac")
        reg("alac", "ALAC", null, GLYPH_SPEAKER, "alac")
        reg("hires", "Hi-Res", null, GLYPH_SPEAKER, "hi-res", "hires")
        reg("aac", "AAC", null, GLYPH_NONE, "aac")
        reg("opus", "OPUS", null, GLYPH_NONE, "opus")
        reg("mp3", "MP3", null, GLYPH_NONE, "mp3")
        reg("dolby_surround", "SURROUND", null, GLYPH_DOLBY, "dolby surround")
        reg("dolby_pro_logic", "PRO LOGIC II", null, GLYPH_DOLBY, "pro logic", "pro logic ii", "dolby pro logic")
        reg("auro_3d", "AURO-3D", null, GLYPH_SPEAKER, "auro-3d", "auro 3d", "auro3d", "auro 11.1")
        reg("thx", "THX", null, GLYPH_NONE, "thx", "thx certified")
        reg("sdds", "SDDS", null, GLYPH_SPEAKER, "sdds", "sony dynamic digital sound")

        // 3. Resolution & Frame Rate (9)
        reg("8k", "8K", "UHD", GLYPH_NONE, "8k", "4320p")
        reg("4k", "4K", "UHD", GLYPH_NONE, "4k", "2160p", "uhd")
        reg("2k", "2K", "QHD", GLYPH_NONE, "2k", "1440p")
        reg("1080p", "1080p", "FHD", GLYPH_NONE, "1080p", "fhd")
        reg("720p", "720p", "HD", GLYPH_NONE, "720p", "hd")
        reg("480p", "480p", "SD", GLYPH_NONE, "480p", "sd")
        reg("120fps", "120 FPS", null, GLYPH_NONE, "120fps", "120 fps")
        reg("60fps", "60 FPS", null, GLYPH_NONE, "60fps", "60 fps")
        reg("24fps", "24 FPS", null, GLYPH_NONE, "24fps", "24 fps")

        // 4. Channels (6)
        reg("7.1.4", "7.1.4", null, GLYPH_SPEAKER, "7.1.4")
        reg("7.1", "7.1", null, GLYPH_SPEAKER, "7.1", "8ch")
        reg("6.1", "6.1", null, GLYPH_SPEAKER, "6.1")
        reg("5.1.2", "5.1.2", null, GLYPH_SPEAKER, "5.1.2")
        reg("5.1", "5.1", null, GLYPH_SPEAKER, "5.1", "6ch")
        reg("2.0", "2.0", null, GLYPH_SPEAKER, "2.0", "stereo")
        reg("1.0", "1.0", null, GLYPH_SPEAKER, "1.0", "mono")

        // 5. Source & Editions (11)
        reg("uhd_bd", "UHD BD", null, GLYPH_DISC, "uhd bluray", "uhd blu-ray", "4k bluray")
        reg("bluray", "Blu-ray", null, GLYPH_DISC, "blu-ray", "bluray", "bdmv", "bd")
        reg("remux", "REMUX", null, GLYPH_DISC, "remux")
        reg("iso", "ISO", "原盘", GLYPH_DISC, "iso", "原盘", "蓝光原盘")
        reg("imax_enhanced", "IMAX", "ENHANCED", GLYPH_NONE, "imax enhanced")
        reg("imax", "IMAX", null, GLYPH_NONE, "imax")
        reg("open_matte", "OPEN MATTE", null, GLYPH_NONE, "open matte")
        reg("directors_cut", "DIRECTOR'S", "CUT", GLYPH_NONE, "director's cut", "directors cut", "导演剪辑版")
        reg("extended", "EXTENDED", null, GLYPH_NONE, "extended", "加长版")
        reg("webdl", "WEB-DL", null, GLYPH_NONE, "web-dl", "webdl", "webrip")
        reg("dvd", "DVD", null, GLYPH_DISC, "dvd")

        // 6. Video Codecs & Subtitles (8)
        reg("hevc", "HEVC", "H.265", GLYPH_NONE, "h.265", "h265", "x265")
        reg("av1", "AV1", null, GLYPH_NONE, "av1")
        reg("vvc", "VVC", "H.266", GLYPH_NONE, "h.266", "h266")
        reg("h264", "AVC", "H.264", GLYPH_NONE, "avc", "h.264", "h264", "x264")
        reg("vp9", "VP9", null, GLYPH_NONE, "vp9")
        reg("pgs", "PGS", null, GLYPH_NONE, "pgs", "sup")
        reg("ass", "ASS", null, GLYPH_NONE, "ass", "ssa")
        reg("srt", "SRT", null, GLYPH_NONE, "srt")
        reg("cc", "CC", null, GLYPH_NONE, "cc", "closed captions", "sdh")
        reg("mkv", "MKV", null, GLYPH_NONE, "mkv", "matroska")
        reg("webm", "WebM", null, GLYPH_NONE, "webm")

        // 7. Playback Engine Badges (7) — unified onto exact same Option 1 hairline spec
        reg("engine_native", "原生播放", null, GLYPH_PLAY_ENGINE, "原生播放")
        reg("engine_sw", "软解播放", null, GLYPH_PLAY_ENGINE, "软解播放")
        reg("engine_ijk", "IJK 播放", null, GLYPH_PLAY_ENGINE, "ijk 播放", "ijk")
        reg("engine_system", "系统播放", null, GLYPH_PLAY_ENGINE, "系统播放")
        reg("engine_mpv", "MPV 播放", null, GLYPH_PLAY_ENGINE, "mpv 播放", "mpv")
        reg("engine_mpv_sw", "MPV 软解", null, GLYPH_PLAY_ENGINE, "mpv 软解")
        reg("engine_mpv_a4k", "MPV", "Anime4K", GLYPH_PLAY_ENGINE, "mpv anime4k")
    }

    @JvmStatic
    fun trimMemory() {
        runCatching { CACHE.evictAll() }
    }

    private const val CACHE_MAX_BYTES: Int = 4 * 1024 * 1024

    private val CACHE = object : LruCache<String, Bitmap>(CACHE_MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            maxOf(1, value.allocationByteCount)
    }

    private val TF_PRIMARY: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    private val TF_SECONDARY: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private fun hasWord(lower: String, token: String): Boolean {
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

    private fun resolveSpec(idOrLabel: String?): BadgeSpec? {
        if (idOrLabel == null) return null
        val norm = idOrLabel.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return null
        SPECS[norm]?.let { return it }
        return when {
            norm.contains("dolby") && norm.contains("vision") && hasWord(norm, "iq") -> SPECS["dolby_vision_iq"]
            norm.contains("dolby") && norm.contains("cinema") -> SPECS["dolby_cinema"]
            (norm.contains("vision") || hasWord(norm, "dv") || hasWord(norm, "dovi")) &&
                (hasWord(norm, "p7") || hasWord(norm, "fel") || norm.contains("profile 7")) -> SPECS["dv_p7_fel"]
            (norm.contains("vision") || hasWord(norm, "dv") || hasWord(norm, "dovi")) &&
                (hasWord(norm, "p8") || norm.contains("profile 8")) -> SPECS["dv_p8"]
            (hasWord(norm, "dv") || norm.contains("dolby")) && hasWord(norm, "atmos") -> SPECS["dv_atmos"]
            norm.contains("dolby") && norm.contains("vision") || hasWord(norm, "dv") || hasWord(norm, "dovi") || norm.contains("杜比视界") -> SPECS["dolby_vision"]
            norm.contains("hdr") && norm.contains("vivid") || norm.contains("菁彩视界") || norm.contains("臻彩") -> SPECS["hdr_vivid"]
            norm.contains("audio") && norm.contains("vivid") || norm.contains("菁彩声") || hasWord(norm, "av3a") -> SPECS["audio_vivid"]
            norm.contains("hdr10+") || norm.contains("hdr10 plus") || hasWord(norm, "hdr10plus") -> SPECS["hdr10_plus"]
            hasWord(norm, "hdr10") || norm.contains("hdr 10") -> SPECS["hdr10"]
            hasWord(norm, "hlg") -> SPECS["hlg"]
            hasWord(norm, "hdr") -> SPECS["hdr"]
            norm.contains("filmmaker") -> SPECS["filmmaker_mode"]
            (hasWord(norm, "uhd") && hasWord(norm, "premium")) || norm.contains("ultra hd premium") -> SPECS["uhd_premium"]
            hasWord(norm, "truehd") && hasWord(norm, "atmos") -> SPECS["truehd_atmos"]
            (norm.contains("dd+") || hasWord(norm, "ddp") || hasWord(norm, "eac3") || norm.contains("e-ac-3") || norm.contains("ec-3")) &&
                (hasWord(norm, "atmos") || hasWord(norm, "joc")) -> SPECS["ddp_atmos"]
            hasWord(norm, "atmos") || norm.contains("全景声") -> SPECS["atmos"]
            hasWord(norm, "truehd") -> SPECS["truehd"]
            (norm.contains("dts:x") || hasWord(norm, "dtsx") || norm.contains("dts-x")) && hasWord(norm, "imax") -> SPECS["dtsx_imax"]
            norm.contains("dts:x") || hasWord(norm, "dtsx") || norm.contains("dts-x") -> SPECS["dtsx"]
            (norm.contains("dts-hd") || hasWord(norm, "dtshd")) && (hasWord(norm, "ma") || norm.contains("master")) -> SPECS["dts_hd_ma"]
            (norm.contains("dts-hd") || hasWord(norm, "dtshd")) && (hasWord(norm, "hr") || hasWord(norm, "hra") || norm.contains("high res")) -> SPECS["dts_hd_hr"]
            norm.contains("dts-hd") || hasWord(norm, "dtshd") -> SPECS["dts_hd"]
            hasWord(norm, "dts") -> SPECS["dts"]
            norm.contains("pro logic") -> SPECS["dolby_pro_logic"]
            norm.contains("dolby") && norm.contains("surround") -> SPECS["dolby_surround"]
            norm.contains("dd+") || hasWord(norm, "ddp") || hasWord(norm, "eac3") || norm.contains("e-ac-3") || norm.contains("ec-3") -> SPECS["ddp"]
            norm.contains("ac-4") || hasWord(norm, "ac4") -> SPECS["ac4"]
            norm.contains("dolby audio") -> SPECS["dolby_audio"]
            hasWord(norm, "ac3") || norm.contains("ac-3") || norm.contains("dolby digital") || hasWord(norm, "dd") -> SPECS["dd"]
            norm.contains("auro") -> SPECS["auro_3d"]
            hasWord(norm, "thx") -> SPECS["thx"]
            hasWord(norm, "sdds") || norm.contains("sony dynamic digital sound") -> SPECS["sdds"]
            norm.contains("hi-res") || hasWord(norm, "hires") -> SPECS["hires"]
            hasWord(norm, "imax") && hasWord(norm, "enhanced") -> SPECS["imax_enhanced"]
            hasWord(norm, "imax") -> SPECS["imax"]
            norm.contains("open matte") -> SPECS["open_matte"]
            hasWord(norm, "remux") -> SPECS["remux"]
            hasWord(norm, "uhd") && (norm.contains("blu-ray") || hasWord(norm, "bluray") || hasWord(norm, "bd")) -> SPECS["uhd_bd"]
            hasWord(norm, "iso") || norm.contains("原盘") -> SPECS["iso"]
            norm.contains("blu-ray") || hasWord(norm, "bluray") || hasWord(norm, "bdmv") -> SPECS["bluray"]
            hasWord(norm, "dvd") -> SPECS["dvd"]
            norm.contains("web-dl") || hasWord(norm, "webdl") -> SPECS["webdl"]
            hasWord(norm, "3d") && (hasWord(norm, "mvc") || norm.contains("blu-ray") || hasWord(norm, "bluray")) -> SPECS["3d_mvc"]
            hasWord(norm, "8k") || hasWord(norm, "4320p") -> SPECS["8k"]
            hasWord(norm, "4k") || hasWord(norm, "2160p") || hasWord(norm, "uhd") -> SPECS["4k"]
            hasWord(norm, "2k") || hasWord(norm, "1440p") || hasWord(norm, "qhd") -> SPECS["2k"]
            hasWord(norm, "1080p") || hasWord(norm, "1080i") || hasWord(norm, "fhd") -> SPECS["1080p"]
            hasWord(norm, "720p") -> SPECS["720p"]
            hasWord(norm, "480p") || hasWord(norm, "576p") -> SPECS["480p"]
            hasWord(norm, "120fps") || norm.contains("120 fps") -> SPECS["120fps"]
            hasWord(norm, "60fps") || norm.contains("60 fps") -> SPECS["60fps"]
            hasWord(norm, "24fps") || norm.contains("24 fps") -> SPECS["24fps"]
            hasWord(norm, "av1") || hasWord(norm, "av01") -> SPECS["av1"]
            hasWord(norm, "vvc") || hasWord(norm, "h266") || norm.contains("h.266") -> SPECS["vvc"]
            hasWord(norm, "hevc") || hasWord(norm, "h265") || norm.contains("h.265") || hasWord(norm, "x265") -> SPECS["hevc"]
            hasWord(norm, "avc") || hasWord(norm, "h264") || norm.contains("h.264") || hasWord(norm, "x264") -> SPECS["h264"]
            hasWord(norm, "vp9") || hasWord(norm, "vp09") -> SPECS["vp9"]
            hasWord(norm, "mkv") || hasWord(norm, "matroska") -> SPECS["mkv"]
            hasWord(norm, "webm") -> SPECS["webm"]
            norm.contains("7.1.4") -> SPECS["7.1.4"]
            norm.contains("5.1.2") -> SPECS["5.1.2"]
            norm.contains("7.1") -> SPECS["7.1"]
            norm.contains("6.1") -> SPECS["6.1"]
            norm.contains("5.1") -> SPECS["5.1"]
            norm.contains("2.0") -> SPECS["2.0"]
            norm.contains("1.0") -> SPECS["1.0"]
            hasWord(norm, "flac") -> SPECS["flac"]
            hasWord(norm, "alac") || norm.contains("apple lossless") -> SPECS["alac"]
            hasWord(norm, "lpcm") || hasWord(norm, "pcm") -> SPECS["lpcm"]
            hasWord(norm, "opus") -> SPECS["opus"]
            hasWord(norm, "aac") -> SPECS["aac"]
            hasWord(norm, "mp3") -> SPECS["mp3"]
            hasWord(norm, "12bit") || norm.contains("12-bit") || norm.contains("12 bit") -> SPECS["12bit"]
            hasWord(norm, "10bit") || norm.contains("10-bit") || norm.contains("10 bit") -> SPECS["10bit"]
            hasWord(norm, "cc") || norm.contains("closed caption") || hasWord(norm, "sdh") -> SPECS["cc"]
            hasWord(norm, "pgs") -> SPECS["pgs"]
            hasWord(norm, "ass") || hasWord(norm, "ssa") -> SPECS["ass"]
            hasWord(norm, "srt") -> SPECS["srt"]
            else -> null
        }
    }

    /**
     * Splits compound badge strings (e.g. "AAC 2.0", "DD+ ATMOS 7.1", "DV · ATMOS")
     * into discrete official badge keys when recognized.
     */
    @JvmStatic
    fun expandBadgeTokens(rawLabel: String?): List<String> {
        val out = ArrayList<String>(3)
        if (rawLabel == null) return out
        val trimmed = rawLabel.trim()
        if (trimmed.isEmpty()) return out
        val norm = trimmed.lowercase(Locale.ROOT)
        if (SPECS.containsKey(norm)) {
            out.add(norm)
            return out
        }
        if ((norm.contains("dv") || norm.contains("dolby")) && norm.contains("atmos")) {
            out.add("dolby_vision")
            out.add("atmos")
            return out
        }
        if (norm.contains("dolby") && (norm.contains("p7") || norm.contains("fel"))) {
            out.add("dv_p7_fel")
            return out
        }
        if (norm.contains("dolby") && norm.contains("p8")) {
            out.add("dv_p8")
            return out
        }
        if (norm.contains("dolby") && (norm.contains("·") || norm.contains("p5"))) {
            out.add("dolby_vision")
            when {
                norm.contains("4k") || norm.contains("2160") -> out.add("4k")
                norm.contains("2k") || norm.contains("1440") -> out.add("2k")
                norm.contains("1080") -> out.add("1080p")
                norm.contains("720") -> out.add("720p")
            }
            return out
        }
        val channel = when {
            norm.contains("7.1.4") -> "7.1.4"
            norm.contains("5.1.2") -> "5.1.2"
            norm.contains("7.1") -> "7.1"
            norm.contains("6.1") -> "6.1"
            norm.contains("5.1") -> "5.1"
            norm.contains("2.0") -> "2.0"
            norm.contains("1.0") -> "1.0"
            else -> null
        }
        val hasAtmos = norm.contains("atmos")
        val codec = when {
            norm.contains("truehd") && hasAtmos -> "truehd_atmos"
            (norm.contains("dd+") || norm.contains("ddp") || norm.contains("eac3")) && hasAtmos -> "ddp_atmos"
            norm.contains("truehd") -> "truehd"
            norm.contains("dts:x") && norm.contains("imax") -> "dtsx_imax"
            norm.contains("dts:x") || norm.contains("dtsx") -> "dtsx"
            norm.contains("dts-hd") && norm.contains("ma") -> "dts_hd_ma"
            norm.contains("dts-hd") && norm.contains("hr") -> "dts_hd_hr"
            norm.contains("dts-hd") -> "dts_hd"
            norm.contains("dd+") || norm.contains("ddp") || norm.contains("eac3") -> "ddp"
            norm.contains("ac-4") || norm.contains("ac4") -> "ac4"
            norm.contains("audio vivid") || norm.contains("菁彩声") -> "audio_vivid"
            norm.contains("dolby audio") -> "dolby_audio"
            norm.contains("ac3") || norm == "dd" -> "dd"
            norm.contains("flac") -> "flac"
            norm.contains("alac") -> "alac"
            norm.contains("lpcm") || norm.contains("pcm") -> "lpcm"
            norm.contains("opus") -> "opus"
            norm.contains("aac") -> "aac"
            norm.contains("mp3") -> "mp3"
            norm.contains("dts") -> "dts"
            else -> null
        }
        if (codec != null || hasAtmos || channel != null) {
            if (codec != null) out.add(codec)
            if (hasAtmos && codec != "truehd_atmos" && codec != "ddp_atmos") out.add("atmos")
            if (channel != null) out.add(channel)
            if (out.isNotEmpty()) return out
        }
        out.add(trimmed)
        return out
    }

    private fun renderVectorBitmap(spec: BadgeSpec, targetH: Int): Bitmap {
        val h = max(24, targetH)
        val padX = h * 0.34f
        val strokeW = max(1.2f, h * 0.045f)
        val radius = h * 0.28f

        val txtShadow = max(2f, h * 0.14f)
        val hasCjk = spec.primary.any { it.code >= 0x4E00 }
        val pPrimary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = TF_PRIMARY
            textSize = h * if (hasCjk) 0.44f else 0.48f
            color = 0xFFF2F2F5.toInt()
            letterSpacing = if (hasCjk) 0.02f else 0.03f
            setShadowLayer(txtShadow, 0f, max(0.8f, h * 0.03f), 0xA6000000.toInt())
        }
        val pSecondary = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = TF_SECONDARY
            textSize = h * 0.42f
            color = 0xCCF2F2F5.toInt()
            letterSpacing = 0.02f
            setShadowLayer(txtShadow, 0f, max(0.8f, h * 0.03f), 0x99000000.toInt())
        }

        val glyphW = if (spec.glyph != GLYPH_NONE) h * 0.56f else 0f
        val glyphGap = if (spec.glyph != GLYPH_NONE) h * 0.20f else 0f
        val primaryW = pPrimary.measureText(spec.primary)
        val secText = spec.secondary
        val hasSec = !secText.isNullOrEmpty()
        val divGap = if (hasSec) h * 0.34f else 0f
        val secW = if (hasSec && secText != null) pSecondary.measureText(secText) else 0f

        val totalW = max(ceil(h * 1.45f).toInt(), ceil(padX * 2f + glyphW + glyphGap + primaryW + divGap + secW).toInt())
        val bmp = Bitmap.createBitmap(totalW, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        // Pure transparent hairline outline (Apple TV+ style, zero opaque dark backing box)
        // Soft diffused shadow on stroke & glyphs keeps contrast crisp on both dark & bright frames.
        val shadowBlur = max(2f, h * 0.14f)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val inset = strokeW * 0.5f + max(1f, h * 0.04f)
        val rect = RectF(inset, inset, totalW - inset, h - inset)
        bgPaint.style = Paint.Style.STROKE
        bgPaint.strokeWidth = strokeW
        bgPaint.color = 0x76F5F5F7
        bgPaint.setShadowLayer(shadowBlur, 0f, max(0.8f, h * 0.03f), 0x80000000.toInt())
        c.drawRoundRect(rect, radius, radius, bgPaint)
        bgPaint.clearShadowLayer()

        var cursorX = padX
        val cy = h * 0.5f

        if (spec.glyph != GLYPH_NONE) {
            drawBadgeGlyph(c, spec.glyph, cursorX + glyphW * 0.5f, cy, glyphW, h * 0.46f)
            cursorX += glyphW + glyphGap
        }

        val fm1 = pPrimary.fontMetrics
        val base1 = cy - (fm1.ascent + fm1.descent) * 0.5f
        c.drawText(spec.primary, cursorX, base1, pPrimary)
        cursorX += primaryW

        if (hasSec) {
            val divX = cursorX + divGap * 0.5f
            bgPaint.style = Paint.Style.STROKE
            bgPaint.strokeWidth = max(1f, h * 0.036f)
            bgPaint.color = 0x3DFFFFFF
            c.drawLine(divX, h * 0.25f, divX, h * 0.75f, bgPaint)
            cursorX += divGap
            val fm2 = pSecondary.fontMetrics
            val base2 = cy - (fm2.ascent + fm2.descent) * 0.5f
            if (secText != null) c.drawText(secText, cursorX, base2, pSecondary)
        }

        return bmp
    }

    private fun drawBadgeGlyph(c: Canvas, glyph: Int, cx: Float, cy: Float, gw: Float, gh: Float) {
        val gp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF2F2F5.toInt()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val r = min(gw, gh) * 0.5f
        when (glyph) {
            GLYPH_DOLBY -> {
                // Optical Double-D mark
                gp.style = Paint.Style.FILL
                val halfW = gw * 0.44f
                val halfH = gh * 0.48f
                val gap = gw * 0.04f
                val leftRect = RectF(cx - halfW, cy - halfH, cx - gap, cy + halfH)
                val rightRect = RectF(cx + gap, cy - halfH, cx + halfW, cy + halfH)
                val path = Path()
                path.moveTo(leftRect.left, leftRect.top)
                path.lineTo(leftRect.left + leftRect.width() * 0.35f, leftRect.top)
                path.arcTo(
                    RectF(leftRect.left - leftRect.width() * 0.3f, leftRect.top, leftRect.right, leftRect.bottom),
                    -90f, 180f, false
                )
                path.lineTo(leftRect.left, leftRect.bottom)
                path.close()
                c.drawPath(path, gp)

                path.reset()
                path.moveTo(rightRect.right, rightRect.top)
                path.lineTo(rightRect.right - rightRect.width() * 0.35f, rightRect.top)
                path.arcTo(
                    RectF(rightRect.left, rightRect.top, rightRect.right + rightRect.width() * 0.3f, rightRect.bottom),
                    -90f, -180f, false
                )
                path.lineTo(rightRect.right, rightRect.bottom)
                path.close()
                c.drawPath(path, gp)
            }
            GLYPH_HDR_SUN -> {
                gp.style = Paint.Style.FILL
                c.drawCircle(cx, cy, r * 0.46f, gp)
                gp.style = Paint.Style.STROKE
                gp.strokeWidth = max(1.1f, r * 0.22f)
                for (i in 0 until 8) {
                    val ang = Math.toRadians(i * 45.0)
                    val sx = cx + (r * 0.68f * cos(ang)).toFloat()
                    val sy = cy + (r * 0.68f * sin(ang)).toFloat()
                    val ex = cx + (r * 1.02f * cos(ang)).toFloat()
                    val ey = cy + (r * 1.02f * sin(ang)).toFloat()
                    c.drawLine(sx, sy, ex, ey, gp)
                }
            }
            GLYPH_VIVID -> {
                gp.style = Paint.Style.STROKE
                gp.strokeWidth = max(1.2f, r * 0.26f)
                val p = Path()
                p.moveTo(cx - r * 0.78f, cy - r * 0.56f)
                p.lineTo(cx, cy + r * 0.68f)
                p.lineTo(cx + r * 0.78f, cy - r * 0.56f)
                c.drawPath(p, gp)
            }
            GLYPH_ATMOS_WAVES -> {
                gp.style = Paint.Style.STROKE
                gp.strokeWidth = max(1.1f, r * 0.22f)
                val r1 = r * 0.50f
                val r2 = r * 0.92f
                c.drawArc(RectF(cx - r1, cy - r1, cx + r1, cy + r1), -55f, 110f, false, gp)
                c.drawArc(RectF(cx - r2, cy - r2, cx + r2, cy + r2), -55f, 110f, false, gp)
                gp.style = Paint.Style.FILL
                c.drawCircle(cx - r * 0.38f, cy, r * 0.24f, gp)
            }
            GLYPH_SPEAKER -> {
                gp.style = Paint.Style.FILL
                val p = Path()
                p.moveTo(cx - r * 0.78f, cy - r * 0.32f)
                p.lineTo(cx - r * 0.34f, cy - r * 0.32f)
                p.lineTo(cx + r * 0.16f, cy - r * 0.72f)
                p.lineTo(cx + r * 0.16f, cy + r * 0.72f)
                p.lineTo(cx - r * 0.34f, cy + r * 0.32f)
                p.lineTo(cx - r * 0.78f, cy + r * 0.32f)
                p.close()
                c.drawPath(p, gp)
                gp.style = Paint.Style.STROKE
                gp.strokeWidth = max(1.1f, r * 0.22f)
                c.drawArc(RectF(cx + r * 0.05f, cy - r * 0.52f, cx + r * 0.85f, cy + r * 0.52f), -50f, 100f, false, gp)
            }
            GLYPH_DISC -> {
                gp.style = Paint.Style.STROKE
                gp.strokeWidth = max(1.2f, r * 0.24f)
                c.drawCircle(cx, cy, r * 0.84f, gp)
                gp.style = Paint.Style.FILL
                c.drawCircle(cx, cy, r * 0.24f, gp)
            }
            GLYPH_PLAY_ENGINE -> {
                gp.style = Paint.Style.FILL_AND_STROKE
                gp.strokeWidth = max(1.0f, r * 0.22f)
                val p = Path()
                p.moveTo(cx - r * 0.44f, cy - r * 0.62f)
                p.lineTo(cx + r * 0.62f, cy)
                p.lineTo(cx - r * 0.44f, cy + r * 0.62f)
                p.close()
                c.drawPath(p, gp)
            }
        }
    }

    private fun renderOfficialAssetBitmap(context: Context, assetPath: String, targetH: Int): Bitmap? {
        val h = max(24, targetH)
        val src = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            var sample = 1
            val maxTarget = max(64, h * 2)
            while (bounds.outHeight > 0 && (bounds.outHeight / (sample * 2)) >= maxTarget) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        } catch (_: Throwable) {
            null
        } ?: return null
        val strokeW = max(1.2f, h * 0.045f)
        val radius = h * 0.28f
        val padY = h * 0.21f
        val padX = h * 0.34f
        val logoH = max(8f, h - padY * 2f)
        val aspect = src.width.toFloat() / max(1, src.height).toFloat()
        val logoW = max(logoH, logoH * aspect)
        val totalW = max(ceil(h * 1.45f).toInt(), ceil(logoW + padX * 2f).toInt())

        val bmp = Bitmap.createBitmap(totalW, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val shadowBlur = max(2f, h * 0.14f)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val inset = strokeW * 0.5f + max(1f, h * 0.04f)
        val rect = RectF(inset, inset, totalW - inset, h - inset)
        bgPaint.style = Paint.Style.STROKE
        bgPaint.strokeWidth = strokeW
        bgPaint.color = 0x76F5F5F7
        bgPaint.setShadowLayer(shadowBlur, 0f, max(0.8f, h * 0.03f), 0x80000000.toInt())
        c.drawRoundRect(rect, radius, radius, bgPaint)
        bgPaint.clearShadowLayer()

        val dst = RectF(
            (totalW - logoW) * 0.5f,
            (h - logoH) * 0.5f,
            (totalW + logoW) * 0.5f,
            (h + logoH) * 0.5f
        )
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(src, null, dst, bmpPaint)
        if (!src.isRecycled) src.recycle()
        return bmp
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val inFlightAssets: MutableSet<String> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val pendingAssetViews =
        java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<WeakReference<ImageView>>>()

    private fun decodeOfficialAssetAsync(
        appContext: Context,
        assetPath: String,
        cacheKey: String,
        renderH: Int,
        targetView: WeakReference<ImageView>? = null,
    ) {
        if (targetView != null) {
            var list = pendingAssetViews[cacheKey]
            if (list == null) {
                val created = java.util.concurrent.CopyOnWriteArrayList<WeakReference<ImageView>>()
                list = pendingAssetViews.putIfAbsent(cacheKey, created) ?: created
            }
            list.add(targetView)
        }
        if (!inFlightAssets.add(cacheKey)) return
        com.poixtig.kino.core.KinoExecutors.executeIo {
            try {
                val decoded = renderOfficialAssetBitmap(appContext, assetPath, renderH)
                val waiters = pendingAssetViews.remove(cacheKey)
                if (decoded != null && !decoded.isRecycled) {
                    CACHE.put(cacheKey, decoded)
                    if (!waiters.isNullOrEmpty()) {
                        mainHandler.post {
                            if (decoded.isRecycled) return@post
                            for (ref in waiters) {
                                val iv = ref.get()
                                if (iv != null && iv.isAttachedToWindow) {
                                    iv.setImageBitmap(decoded)
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
                pendingAssetViews.remove(cacheKey)
            } finally {
                inFlightAssets.remove(cacheKey)
            }
        }
    }

    @JvmStatic
    fun loadBitmap(context: Context?, idOrLabel: String?, heightPx: Int = 56): Bitmap? {
        if (context == null) return null
        val spec = resolveSpec(idOrLabel) ?: return null
        val renderH = max(32, min(96, heightPx * 2))
        val cacheKey = "${spec.key}@$renderH"
        val cached = CACHE.get(cacheKey)
        if (cached != null && !cached.isRecycled) return cached
        val assetPath = OFFICIAL_ASSETS[spec.key]
        if (assetPath != null && Looper.myLooper() == Looper.getMainLooper()) {
            // Avoid synchronous Asset I/O + BitmapFactory.decodeStream on the TV UI thread:
            // return crisp zero-I/O vector fallback immediately and warm the official bitmap async.
            val fallback = renderVectorBitmap(spec, renderH)
            decodeOfficialAssetAsync(context.applicationContext, assetPath, cacheKey, renderH)
            return fallback
        }
        val bmp = if (assetPath != null) {
            renderOfficialAssetBitmap(context, assetPath, renderH) ?: renderVectorBitmap(spec, renderH)
        } else {
            renderVectorBitmap(spec, renderH)
        }
        CACHE.put(cacheKey, bmp)
        return bmp
    }

    @JvmStatic
    fun createBadgeView(context: Context?, idOrLabel: String?, heightPx: Int): ImageView? {
        val ctx = context ?: return null
        val safeH = max(1, heightPx)
        val spec = resolveSpec(idOrLabel) ?: return null
        val renderH = max(32, min(96, safeH * 2))
        val cacheKey = "${spec.key}@$renderH"
        val cached = CACHE.get(cacheKey)
        val bmp = if (cached != null && !cached.isRecycled) {
            cached
        } else {
            loadBitmap(ctx, idOrLabel, safeH) ?: return null
        }
        val aspect = bmp.width.toFloat() / max(1, bmp.height).toFloat()
        val targetW = max(safeH, (safeH * aspect).roundToInt())
        val iv = ImageView(ctx).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = ViewGroup.LayoutParams(targetW, safeH)
        }
        val assetPath = OFFICIAL_ASSETS[spec.key]
        if (assetPath != null && (cached == null || cached.isRecycled) && Looper.myLooper() == Looper.getMainLooper()) {
            decodeOfficialAssetAsync(ctx.applicationContext, assetPath, cacheKey, renderH, WeakReference(iv))
        }
        return iv
    }

    /**
     * Unified row populator used across Detail Nameplate, Mini Details, and Detail Screen.
     * Expands compound tokens, deduplicates, and renders every badge through the vector engine.
     */
    @JvmStatic
    fun populateSpecsIntoRow(
        context: Context,
        row: ViewGroup,
        specs: List<MediaBadges.Badge>?,
        maxBadges: Int,
        heightPx: Int,
    ): Int {
        if (specs.isNullOrEmpty() || maxBadges <= 0) return 0
        val seen = LinkedHashSet<String>(maxBadges * 2)
        var added = 0
        for (sp in specs) {
            if (added >= maxBadges) break
            val tokens = expandBadgeTokens(sp.id.ifEmpty { sp.label })
            val expanded = if (tokens.isNotEmpty()) tokens else expandBadgeTokens(sp.label)
            for (tok in expanded) {
                if (added >= maxBadges) break
                val resolved = resolveSpec(tok)
                val dedupKey = resolved?.key ?: tok.lowercase(Locale.ROOT)
                if (!seen.add(dedupKey)) continue
                val bv: View? = createBadgeView(context, tok, heightPx)
                if (bv != null) {
                    row.addView(bv, bv.layoutParams ?: ViewGroup.LayoutParams(-2, heightPx))
                    added++
                }
            }
        }
        return added
    }

    @JvmStatic
    fun prewarmCommonAsync(context: Context?) {
        if (context == null) return
        val appCtx = context.applicationContext
        com.poixtig.kino.core.KinoCoroutines.launchDefault {
            val common = arrayOf("4k", "1080p", "dolby_vision", "hdr10", "hdr_vivid", "atmos", "dts_hd_ma", "5.1", "7.1", "remux", "iso")
            for (k in common) {
                loadBitmap(appCtx, k, 44)
            }
        }
    }
}
