// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.view.View
import java.util.Locale

/**
 * Pure UI formatting, incremental diff-signature, and 2D D-pad focus wiring helpers
 * extracted from TvV17DetailScreen.java to eliminate redundant hero layout thrash
 * and detached-card focus dead ends.
 */
object KinoDetailUiPolicy {

    private val YEAR_4_REGEX = Regex("\\d{4}")

    @JvmStatic
    fun formatFactLine(factTokens: List<String>?, resolvedSeasonYear: String?): String {
        val merged = ArrayList<String>(6)
        if (factTokens != null) {
            for (t in factTokens) {
                if (t != null) merged.add(t)
            }
        }
        val seasonYear = resolvedSeasonYear?.trim().orEmpty()
        if (seasonYear.isNotEmpty()) {
            if (merged.isNotEmpty() && YEAR_4_REGEX.matches(merged[0].trim())) {
                merged[0] = seasonYear
            } else {
                merged.add(0, seasonYear)
            }
        }
        val sb = StringBuilder()
        var count = 0
        for (token in merged) {
            val clean = token.trim()
            if (clean.isEmpty()) continue
            if (count >= 4) break
            if (sb.isNotEmpty()) sb.append("  ·  ")
            sb.append(clean)
            count++
        }
        return sb.toString()
    }

    @JvmStatic
    fun buildRatingsSignature(
        imdb: Double,
        tmdb: Double,
        douban: Double,
        rt: Int,
        popcorn: Int,
        metacritic: Int,
    ): String {
        return String.format(
            Locale.US,
            "%.1f|%.1f|%.1f|%d|%d|%d",
            if (imdb in 1.0..10.0) imdb else 0.0,
            if (tmdb in 1.0..10.0) tmdb else 0.0,
            if (douban in 2.0..9.9) douban else 0.0,
            if (rt in 1..100) rt else 0,
            if (popcorn in 1..100) popcorn else 0,
            if (metacritic in 1..100) metacritic else 0,
        )
    }

    @JvmStatic
    fun resolveGridEntryId(lastFocusedCard: View?, gridRows: List<List<View>>): Int {
        if (lastFocusedCard != null && lastFocusedCard.visibility == View.VISIBLE && lastFocusedCard.id != View.NO_ID) {
            for (row in gridRows) {
                for (cell in row) {
                    if (cell === lastFocusedCard) {
                        return lastFocusedCard.id
                    }
                }
            }
        }
        for (row in gridRows) {
            for (cell in row) {
                if (cell.visibility == View.VISIBLE && cell.id != View.NO_ID) {
                    return cell.id
                }
            }
        }
        return View.NO_ID
    }

    @JvmStatic
    fun wireGridFocusRows(gridRows: List<List<View>>, topFallbackId: Int) {
        val rowCount = gridRows.size
        for (r in 0 until rowCount) {
            val row = gridRows[r]
            val colCount = row.size
            for (c in 0 until colCount) {
                val btn = row[c]
                btn.nextFocusLeftId = if (c == 0) btn.id else row[c - 1].id
                btn.nextFocusRightId = if (c == colCount - 1) btn.id else row[c + 1].id
                btn.nextFocusUpId = if (r == 0) {
                    topFallbackId
                } else {
                    val prevRow = gridRows[r - 1]
                    if (prevRow.isNotEmpty()) prevRow[minOf(c, prevRow.size - 1)].id else topFallbackId
                }
                btn.nextFocusDownId = if (r < rowCount - 1) {
                    val nextRow = gridRows[r + 1]
                    if (nextRow.isNotEmpty()) nextRow[minOf(c, nextRow.size - 1)].id else btn.id
                } else {
                    btn.id
                }
            }
        }
    }
}
