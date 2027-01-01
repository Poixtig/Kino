// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import com.poixtig.kino.compose.KinoComposeAllSourceSearchModal
import com.poixtig.kino.core.KinoLibraryHost
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Facade and responsive layout metrics for the TV detail-screen all-source search modal.
 * Delegates query cleaning, formatting, and modal rendering to Kino Compose/Support layers.
 */
internal object TvDetailAllSourceSearchDialog {
    internal fun interface OnResultSelected {
        fun onSelected(site: Cms.Site, video: Cms.Video)
    }

    internal class ResultCardSize(
        gridWidth: Int,
        columns: Int,
        density: Float,
        fontScale: Float,
    ) {
        @JvmField val inset: Int = max(1, (5f * density).roundToInt())
        @JvmField val gap: Int = max(2, (7f * density).roundToInt())
        @JvmField val width: Int = max(1, gridWidth / max(1, columns) - gap)
        @JvmField val height: Int
        @JvmField val focusScale: Float
        @JvmField val posterWidth: Int
        @JvmField val posterHeight: Int

        init {
            val safeFontScale = max(1f, fontScale)
            val textBlockH = ((58f * safeFontScale + 4f) * density).roundToInt()
            height = max((width / 1.98f).roundToInt(), textBlockH + inset * 2)
            focusScale = 1f + min(0.025f, 4f * density / max(width, height))

            val reservedTextW = (7f * density).roundToInt() + ceil((52f * fontScale * density).toDouble()).toInt()
            val maxByRatio = ((height - inset * 2) * 2f / 3f).roundToInt()
            val maxByShare = (width * 0.34f).roundToInt()
            posterWidth = max(1, min(width - inset * 2 - reservedTextW, min(maxByRatio, maxByShare)))
            posterHeight = min(height - inset * 2, (posterWidth * 1.5f).roundToInt())
        }
    }

    @JvmStatic
    fun cleanPopupSearchQuery(rawTitle: String?): String =
        KinoDetailAllSourceSearchSupport.cleanPopupSearchQuery(rawTitle)

    @JvmStatic
    fun computePopupColumns(dialogWidthDp: Float, fontScale: Float): Int =
        KinoDetailAllSourceSearchSupport.computePopupColumns(dialogWidthDp, fontScale)

    @JvmStatic
    fun computeDialogBoundsPx(screenW: Int, screenH: Int): IntArray =
        KinoDetailAllSourceSearchSupport.computeDialogBoundsPx(screenW, screenH)

    @JvmStatic
    fun resultSourceLabel(site: Cms.Site?): String =
        KinoDetailAllSourceSearchSupport.resultSourceLabel(site)

    @JvmStatic
    fun resultMeta(video: Cms.Video?): String =
        if (video == null) "" else KinoDetailAllSourceSearchSupport.resultMeta(video)

    @JvmStatic
    fun formatPopupStatus(
        finished: Int,
        total: Int,
        matchedSources: Int,
        totalHits: Int,
    ): String = KinoDetailAllSourceSearchSupport.formatPopupStatus(
        finished,
        total,
        matchedSources,
        totalHits,
    )

    @JvmStatic
    fun show(
        a: KinoLibraryHost?,
        rawTitle: String?,
        callback: OnResultSelected?,
    ): Dialog? {
        if (a == null || a.asActivity().isFinishing || a.asActivity().isDestroyed) return null
        val cleanedQuery = cleanPopupSearchQuery(rawTitle)
        if (cleanedQuery.isEmpty()) {
            a.showToast("缺少片名，无法发起全源搜索")
            return null
        }
        return KinoComposeAllSourceSearchModal.show(a, cleanedQuery, callback)
    }
}
