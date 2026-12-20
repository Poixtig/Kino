// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale

/**
 * MPV decoder selection, heap/buffer sizing, HDR/codec classification, and unsafe codec
 * registry helpers extracted from [MpvPlayer].
 */
internal object KinoMpvPolicyAndCodecSupport {

    @JvmStatic
    fun effectiveHeapBudgetBytes(memoryClassMb: Int, runtimeMaxHeapBytes: Long): Long {
        val safeMax = if (runtimeMaxHeapBytes > 0L) runtimeMaxHeapBytes else 256L * 1024L * 1024L
        if (memoryClassMb > 0) {
            val stdBytes = memoryClassMb.toLong() * 1024L * 1024L
            return minOf(safeMax, stdBytes)
        }
        return safeMax
    }

    @JvmStatic
    fun loadUnsafeCodecs(csv: String?): MutableSet<String> {
        val out = LinkedHashSet<String>()
        if (csv == null || csv.trim().isEmpty()) return out
        for (part in csv.split(',')) {
            val clean = part.trim().lowercase(Locale.ROOT)
            if (clean.isNotEmpty()) out.add(clean)
        }
        return out
    }

    @JvmStatic
    fun addUnsafeCodec(csv: String?, codec: String?): String {
        val set = loadUnsafeCodecs(csv)
        if (codec != null && codec.trim().isNotEmpty()) {
            set.add(codec.trim().lowercase(Locale.ROOT))
        }
        val sb = StringBuilder()
        for (item in set) {
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(item)
        }
        return sb.toString()
    }

    @JvmStatic
    fun selectHwdecMode(
        decoderMode: Int,
        anime4k: Boolean,
        unsafeCsv: String?,
        knownCodec: String?,
    ): String {
        if (decoderMode == 2) return "no"
        if (anime4k) return "mediacodec-copy"
        if (knownCodec != null &&
            knownCodec.trim().isNotEmpty() &&
            loadUnsafeCodecs(unsafeCsv).contains(knownCodec.trim().lowercase(Locale.ROOT))
        ) {
            return "mediacodec-copy"
        }
        return "mediacodec"
    }

    @JvmStatic
    fun mpvBufferBytes(maxHeapBytes: Long, is64Bit: Boolean, baseSafeBytes: Int): Int {
        if (is64Bit) return maxOf(baseSafeBytes, 120 * 1024 * 1024)
        return if (maxHeapBytes <= 256L * 1024L * 1024L) 32 * 1024 * 1024 else 120 * 1024 * 1024
    }

    @JvmStatic
    fun isHdrGammaOrCodec(videoGamma: String?, videoCodec: String?): Boolean {
        val g = videoGamma?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (g.contains("pq") ||
            g.contains("smpte2084") ||
            g.contains("st2084") ||
            g.contains("hlg") ||
            g.contains("arib-std-b67")
        ) {
            return true
        }
        val vc = videoCodec?.trim()?.lowercase(Locale.ROOT) ?: ""
        return vc.contains("dolby") ||
            vc.contains("dovi") ||
            vc.contains("dvhe") ||
            vc.contains("dvh1")
    }

    @JvmStatic
    fun normalizeVideoMime(videoCodec: String?): String {
        if (videoCodec == null || videoCodec.trim().isEmpty()) return ""
        val c = videoCodec.trim().lowercase(Locale.ROOT)
        if (c.contains("dolby") || c.contains("dovi") || c.contains("dvhe") || c.contains("dvh1")) {
            return "video/dolby-vision"
        }
        if (c.contains("hevc") || c.contains("h.265") || c.contains("h265")) return "video/hevc"
        if (c.contains("h.264") || c.contains("h264") || c.contains("avc")) return "video/avc"
        if (c.contains("av1") || c.contains("av01")) return "video/av01"
        if (c.contains("vp9")) return "video/x-vnd.on2.vp9"
        if (c.contains("mpeg4") || c.contains("mp4v")) return "video/mp4v-es"
        return ""
    }
}
