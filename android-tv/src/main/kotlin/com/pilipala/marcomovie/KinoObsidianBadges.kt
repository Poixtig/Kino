// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.view.ViewGroup
import android.widget.ImageView
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Loads official-style monochrome Liquid Glass media spec badges from assets.
 */
internal object KinoObsidianBadges {
    private val KEY_TO_FILE: Map<String, String> = mapOf(
        // Resolution
        "8k" to "8k.webp",
        "4k" to "4k.webp",
        "2160p" to "4k.webp",
        "uhd" to "ultra_hd.webp",
        "ultra hd" to "ultra_hd.webp",
        "1440p" to "2k.webp",
        "2k" to "2k.webp",
        "1080p" to "1080p.webp",
        "fhd" to "1080p.webp",
        "720p" to "720p.webp",
        "576p" to "576p.webp",
        "480p" to "480p.webp",
        // HDR & Color (Official Wikimedia Commons SVGs -> monochrome Liquid Glass)
        "dolby_vision" to "dolby_vision.webp",
        "dolby vision" to "dolby_vision.webp",
        "dv" to "dolby_vision.webp",
        "杜比视界" to "dolby_vision.webp",
        "hdr10+" to "hdr10_plus.webp",
        "hdr10plus" to "hdr10_plus.webp",
        "hdr10" to "hdr10.webp",
        "hdr" to "hdr.webp",
        "hlg" to "hlg.webp",
        "10bit" to "10bit.webp",
        "10-bit" to "10bit.webp",
        "12bit" to "12bit.webp",
        "imax" to "imax.webp",
        "60fps" to "60fps.webp",
        "hfr" to "60fps.webp",
        // Audio (Official Wikimedia Commons SVGs -> monochrome Liquid Glass)
        "atmos" to "dolby_atmos.webp",
        "dolby atmos" to "dolby_atmos.webp",
        "杜比全景声" to "dolby_atmos.webp",
        "dtsx" to "dtsx.webp",
        "dts:x" to "dtsx.webp",
        "truehd" to "dolby_truehd.webp",
        "dolby truehd" to "dolby_truehd.webp",
        "dts-hd ma" to "dts_hd_ma.webp",
        "dts-hd-ma" to "dts_hd_ma.webp",
        "dts-hd" to "dts_hd.webp",
        "dtshd" to "dts_hd.webp",
        "lpcm" to "lpcm.webp",
        "flac" to "flac.webp",
        "ddp" to "dolby_digital_plus.webp",
        "dd+" to "dolby_digital_plus.webp",
        "eac3" to "dolby_digital_plus.webp",
        "e-ac-3" to "dolby_digital_plus.webp",
        "dolby digital plus" to "dolby_digital_plus.webp",
        "dd" to "dolby_digital.webp",
        "ac3" to "dolby_digital.webp",
        "ac-3" to "dolby_digital.webp",
        "dolby digital" to "dolby_digital.webp",
        "dts" to "dts.webp",
        "aac" to "aac.webp",
        "opus" to "opus.webp",
        "mp3" to "mp3.webp",
        // Channels
        "7.1" to "ch_7_1.webp",
        "7.1ch" to "ch_7_1.webp",
        "6.1" to "ch_6_1.webp",
        "5.1" to "ch_5_1.webp",
        "5.1ch" to "ch_5_1.webp",
        "2.0" to "ch_2_0.webp",
        "2.0ch" to "ch_2_0.webp",
        // Source
        "remux" to "remux.webp",
        "bluray remux" to "remux.webp",
        "iso" to "iso.webp",
        "full disc" to "iso.webp",
        "原盘" to "iso.webp",
        "uhd bluray" to "uhd_bluray.webp",
        "uhd blu-ray" to "uhd_bluray.webp",
        "bluray" to "bluray.webp",
        "blu-ray" to "bluray.webp",
        "蓝光" to "bluray.webp",
        "web-dl" to "web_dl.webp",
        "webdl" to "web_dl.webp",
        "webrip" to "webrip.webp",
        "hdtv" to "hdtv.webp",
        "dvdrip" to "dvdrip.webp",
        // Codec
        "av1" to "av1.webp",
        "hevc" to "hevc.webp",
        "h265" to "hevc.webp",
        "h.265" to "hevc.webp",
        "h264" to "h264.webp",
        "h.264" to "h264.webp",
        "avc" to "h264.webp",
        "vp9" to "vp9.webp",
        "vc1" to "vc1.webp",
    )

    private val CACHE = LruCache<String, Bitmap>(64)
    private val PREWARM_STARTED = java.util.concurrent.atomic.AtomicBoolean(false)
    private val COMMON_PREWARM_KEYS = arrayOf(
        "dolby_vision", "dolby_atmos", "hdr10_plus", "hdr10",
        "4k", "uhd", "bluray", "dts_hd_ma", "dts", "imax",
        "hevc", "av1", "1080p", "remux",
    )

    @JvmStatic
    fun prewarmCommonAsync(context: Context?) {
        val appCtx = context?.applicationContext ?: return
        if (!PREWARM_STARTED.compareAndSet(false, true)) return
        val t = Thread(
            {
                for (key in COMMON_PREWARM_KEYS) {
                    loadBitmap(appCtx, key)
                }
            },
            "kino-badge-prewarm",
        )
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    @JvmStatic
    fun resolveAssetFile(idOrLabel: String?): String? {
        if (idOrLabel == null) return null
        val norm = idOrLabel.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty()) return null
        KEY_TO_FILE[norm]?.let { return it }
        return when {
            norm.contains("atmos") -> KEY_TO_FILE["atmos"]
            norm.contains("truehd") -> KEY_TO_FILE["truehd"]
            norm.contains("dts:x") || norm.contains("dtsx") -> KEY_TO_FILE["dtsx"]
            norm.contains("dts-hd ma") || norm.contains("dts-hd-ma") -> KEY_TO_FILE["dts-hd ma"]
            norm.contains("dts-hd") -> KEY_TO_FILE["dts-hd"]
            norm.contains("dolby vision") || norm == "dv" || norm.contains("杜比视界") -> KEY_TO_FILE["dolby vision"]
            norm.contains("hdr10+") || norm.contains("hdr10plus") -> KEY_TO_FILE["hdr10+"]
            norm.contains("hdr10") -> KEY_TO_FILE["hdr10"]
            norm.contains("hlg") -> KEY_TO_FILE["hlg"]
            norm.contains("hdr") -> KEY_TO_FILE["hdr"]
            norm.contains("imax") -> KEY_TO_FILE["imax"]
            norm.contains("dd+") || norm.contains("ddp") || norm.contains("eac3") || norm.contains("digital plus") -> KEY_TO_FILE["ddp"]
            norm.contains("dolby digital") || norm.contains("ac3") || norm == "dd" -> KEY_TO_FILE["dd"]
            norm.contains("dts") -> KEY_TO_FILE["dts"]
            norm.contains("uhd") && norm.contains("blu") -> KEY_TO_FILE["uhd bluray"]
            norm.contains("remux") -> KEY_TO_FILE["remux"]
            norm.contains("blu") || norm.contains("蓝光") -> KEY_TO_FILE["bluray"]
            norm.contains("iso") || norm.contains("原盘") -> KEY_TO_FILE["iso"]
            norm.contains("8k") -> KEY_TO_FILE["8k"]
            norm.contains("4k") || norm.contains("2160") -> KEY_TO_FILE["4k"]
            norm.contains("1080") -> KEY_TO_FILE["1080p"]
            norm.contains("av1") -> KEY_TO_FILE["av1"]
            norm.contains("hevc") || norm.contains("265") -> KEY_TO_FILE["hevc"]
            norm.contains("avc") || norm.contains("264") -> KEY_TO_FILE["h264"]
            norm.contains("7.1") -> KEY_TO_FILE["7.1"]
            norm.contains("5.1") -> KEY_TO_FILE["5.1"]
            norm.contains("2.0") -> KEY_TO_FILE["2.0"]
            else -> null
        }
    }

    /**
     * Splits compound player badge strings (e.g. "AAC 2.0", "DD+ ATMOS 7.1", "DV · ATMOS")
     * into discrete official badge keys when all parts are recognized.
     */
    @JvmStatic
    fun expandBadgeTokens(rawLabel: String?): List<String> {
        val out = ArrayList<String>(3)
        if (rawLabel == null) return out
        val trimmed = rawLabel.trim()
        if (trimmed.isEmpty()) return out
        val norm = trimmed.lowercase(Locale.ROOT)
        if (KEY_TO_FILE.containsKey(norm)) {
            out.add(norm)
            return out
        }
        if ((norm.contains("dv") || norm.contains("dolby")) && norm.contains("atmos")) {
            out.add("dolby vision")
            out.add("atmos")
            return out
        }
        if (norm.contains("dolby") &&
            (norm.contains("·") || norm.contains("p5") || norm.contains("p7") || norm.contains("p8"))
        ) {
            out.add("dolby vision")
            when {
                norm.contains("4k") || norm.contains("2160") -> out.add("4k")
                norm.contains("2k") || norm.contains("1440") -> out.add("2k")
                norm.contains("1080") -> out.add("1080p")
                norm.contains("720") -> out.add("720p")
            }
            return out
        }
        val channel = when {
            norm.contains("7.1") -> "7.1"
            norm.contains("6.1") -> "6.1"
            norm.contains("5.1") -> "5.1"
            norm.contains("2.0") -> "2.0"
            else -> null
        }
        val hasAtmos = norm.contains("atmos")
        val codec = when {
            norm.contains("truehd") -> "truehd"
            norm.contains("dts:x") || norm.contains("dtsx") -> "dtsx"
            norm.contains("dts-hd ma") -> "dts-hd ma"
            norm.contains("dts-hd") -> "dts-hd"
            norm.contains("dd+") || norm.contains("ddp") || norm.contains("eac3") -> "ddp"
            norm.contains("dolby audio") || norm.contains("ac3") || norm == "dd" -> "dd"
            norm.contains("flac") -> "flac"
            norm.contains("lpcm") || norm.contains("pcm") -> "lpcm"
            norm.contains("opus") -> "opus"
            norm.contains("aac") -> "aac"
            norm.contains("mp3") -> "mp3"
            norm.contains("dts") -> "dts"
            else -> null
        }
        if (codec != null || hasAtmos || channel != null) {
            if (codec != null) out.add(codec)
            if (hasAtmos) out.add("atmos")
            if (channel != null) out.add(channel)
            if (out.isNotEmpty()) return out
        }
        out.add(trimmed)
        return out
    }

    @JvmStatic
    fun loadBitmap(context: Context?, idOrLabel: String?): Bitmap? {
        if (context == null) return null
        val file = resolveAssetFile(idOrLabel) ?: return null
        val cached = CACHE.get(file)
        if (cached != null && !cached.isRecycled) return cached
        return try {
            context.assets.open("badges/obsidian/$file").use { stream ->
                val bmp = BitmapFactory.decodeStream(stream)
                if (bmp != null) CACHE.put(file, bmp)
                bmp
            }
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun createBadgeView(context: Context?, idOrLabel: String?, heightPx: Int): ImageView? {
        val bmp = loadBitmap(context, idOrLabel) ?: return null
        val ctx = context ?: return null
        val safeH = max(1, heightPx)
        val safeW =
            if (bmp.height > 0) {
                max(safeH, (bmp.width.toFloat() * safeH / bmp.height.toFloat()).roundToInt())
            } else {
                safeH
            }
        return ImageView(ctx).apply {
            setImageBitmap(bmp)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            maxHeight = safeH
            minimumHeight = safeH
            minimumWidth = safeW
            layoutParams = ViewGroup.LayoutParams(safeW, safeH)
        }
    }
}
