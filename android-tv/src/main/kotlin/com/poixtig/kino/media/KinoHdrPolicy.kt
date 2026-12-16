// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.util.Locale
import java.util.regex.Pattern

/**
 * Hardware HDR & Dolby Vision Profile 5 compatibility policy for Android TV devices.
 */
object KinoHdrPolicy {

    private val DV_WORD_PATTERN: Pattern =
        Pattern.compile("(?i)(?:^|[^a-z0-9])dv(?:$|[^a-z0-9])")
    private val HDR_WORD_PATTERN: Pattern =
        Pattern.compile("(?i)(?:^|[^a-z0-9])hdr(?:$|[^a-z0-9])")

    @JvmStatic
    fun looksLikeTranscodedDolbyVisionColorRisk(
        episodeName: String?,
        lineName: String?,
        actualVideoMime: String?,
    ): Boolean {
        if (actualVideoMime.isNullOrEmpty()) return false
        val mimeLower = actualVideoMime.lowercase(Locale.ROOT)
        if (!mimeLower.contains("avc") && !mimeLower.contains("h264")) return false

        val meta = "${episodeName.orEmpty()} ${lineName.orEmpty()}"
            .lowercase(Locale.ROOT)
            .trim()
        if (meta.isEmpty()) return false

        val mentionsDv =
            meta.contains("杜比视界") ||
                meta.contains("dolby vision") ||
                meta.contains("dolby.vision") ||
                meta.contains("dovi") ||
                DV_WORD_PATTERN.matcher(meta).find()
        if (!mentionsDv) return false

        val mentionsHdrBase =
            meta.contains("hdr10") ||
                meta.contains("hdr+") ||
                meta.contains("dv.hdr") ||
                meta.contains("dv+hdr") ||
                meta.contains("hdr.dv") ||
                meta.contains("hdr+dv") ||
                HDR_WORD_PATTERN.matcher(meta).find()
        return !mentionsHdrBase
    }
}
