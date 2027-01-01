// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.util.Locale

/**
 * Audio track compatibility and 32-bit CPU-pressure scoring policy extracted from MoviePlayer.
 *
 * Prioritizes hardware-friendly / lower-CPU codecs (E-AC3 > AC3 > AAC > standard DTS core)
 * when a 32-bit TV selects heavy lossless TrueHD or DTS-HD MA by default.
 */
object KinoAudioPolicy {

    @JvmStatic
    fun isHeavyLosslessMime(sampleMimeType: String?): Boolean {
        if (sampleMimeType.isNullOrEmpty()) return false
        val m = sampleMimeType.lowercase(Locale.ROOT)
        return m.contains("true-hd") || m.contains("truehd") || m.contains("vnd.dts.hd")
    }

    /**
     * Scores candidate replacement audio tracks for 32-bit auto-switch away from heavy lossless.
     * Returns -1 for unsupported or heavy lossless codecs.
     *
     * Including standard `audio/vnd.dts` (score=5) rescues 32-bit TVs on 4K Remuxes that only
     * carry [DTS-HD MA, DTS core] pairs without AC3/AAC, cutting FFmpeg CPU load.
     */
    @JvmStatic
    fun compatible32BitScore(sampleMimeType: String?): Int {
        if (sampleMimeType.isNullOrEmpty()) return -1
        return when (sampleMimeType.lowercase(Locale.ROOT)) {
            "audio/eac3", "audio/eac3-joc" -> 30
            "audio/ac3" -> 20
            "audio/flac" -> 15
            "audio/mp4a-latm" -> 10
            "audio/vnd.dts" -> 5
            else -> -1
        }
    }

    @JvmStatic
    fun hasKnownLanguage(lang: String?): Boolean {
        if (lang == null) return false
        val trimmed = lang.trim()
        return trimmed.isNotEmpty() && !trimmed.equals("und", ignoreCase = true)
    }

    @JvmStatic
    fun isSameLanguage(selectedLang: String?, candidateLang: String?): Boolean {
        if (selectedLang == null || !hasKnownLanguage(selectedLang) || candidateLang == null) return false
        return selectedLang.trim().equals(candidateLang.trim(), ignoreCase = true)
    }
}
