// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

/**
 * Formats episode count labels prioritizing official TMDB/Douban/IMDb total episodes.
 * When the active source has fewer episodes than the official total, appends the source's
 * updated count in parentheses; when complete, displays only the official total.
 */
object KinoEpisodeCountFormatter {
    @JvmStatic
    @JvmOverloads
    fun format(
        officialTotal: Int,
        sourceTotal: Int,
        unit: String = "集",
    ): String {
        val safeUnit = unit.ifBlank { "集" }
        return when {
            officialTotal > 0 && sourceTotal in 1 until officialTotal ->
                "共 $officialTotal $safeUnit（本源更新至 $sourceTotal $safeUnit）"
            officialTotal > 0 ->
                "共 $officialTotal $safeUnit"
            sourceTotal > 0 ->
                "共 $sourceTotal $safeUnit"
            else -> ""
        }
    }
}
