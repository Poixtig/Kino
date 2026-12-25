// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.search

import com.poixtig.kino.*

import java.io.IOException

/**
 * Pure validation, trimming, and repeat-detection helpers extracted from [TvSearchPages].
 */
internal object KinoSearchPagesHelperSupport {

    @JvmStatic
    @Throws(IOException::class)
    fun requirePage(page: Cms.Listing?, requested: Int) {
        if (page == null || page.page != requested) {
            throw IOException("来源返回的搜索页码与请求不符，请重试或更换来源")
        }
        if (page.videos.size > 500) {
            throw IOException("单页超过 500 项限制")
        }
    }

    @JvmStatic
    fun isBlankQuery(raw: String?): Boolean {
        if (raw.isNullOrEmpty()) return true
        for (i in 0 until raw.length) {
            val c = raw[i]
            if (!Character.isWhitespace(c) &&
                !Character.isSpaceChar(c) &&
                c != '\u00a0' &&
                c != '\u3000' &&
                c != '\ufeff' &&
                c != '\u200b'
            ) {
                return false
            }
        }
        return true
    }

    @JvmStatic
    fun playable(v: Cms.Video?): Boolean =
        v != null && !v.id.isNullOrEmpty() && !v.id.startsWith("msearch:")

    @JvmStatic
    fun computeNextRepeats(
        added: Int,
        emptyPage: Boolean,
        sameSignatureAsPrev: Boolean,
        allAlreadyDelivered: Boolean,
        rewinding: Boolean,
        previousRepeats: Int,
        maxConsecutiveRepeatPages: Int,
    ): Int =
        when {
            added > 0 -> 0
            emptyPage -> maxConsecutiveRepeatPages
            sameSignatureAsPrev || (allAlreadyDelivered && !rewinding) -> previousRepeats + 1
            else -> 0
        }

    @JvmStatic
    fun computeNextPages(
        pageHasRemainder: Boolean,
        rewinding: Boolean,
        emptyPage: Boolean,
        sameSignatureAsPrev: Boolean,
        nextRepeats: Int,
        maxConsecutiveRepeatPages: Int,
        requested: Int,
        advertisedPageCount: Int,
    ): Int {
        val stuckRepeating = emptyPage || nextRepeats >= maxConsecutiveRepeatPages
        return if (pageHasRemainder || rewinding) {
            if (emptyPage || (sameSignatureAsPrev && nextRepeats >= maxConsecutiveRepeatPages)) {
                requested
            } else {
                maxOf(requested, advertisedPageCount)
            }
        } else {
            if (stuckRepeating) requested else maxOf(requested, advertisedPageCount)
        }
    }

    @JvmStatic
    fun trimCursors(
        cursors: List<TvSearchPages.Cursor>,
        kept: List<Cms.Video>,
    ): List<TvSearchPages.Cursor> {
        val keptIds = HashSet<String>(kept.size * 2)
        for (v in kept) keptIds.add(v.id)
        val trimmed = ArrayList<TvSearchPages.Cursor>(cursors.size)
        for (c in cursors) {
            val retainedSeen = HashSet<String>()
            for (id in c.seen) {
                if (keptIds.contains(id)) retainedSeen.add(id)
            }
            val watermark = maxOf(1, maxOf(c.page, c.rewindWatermark))
            trimmed.add(
                TvSearchPages.Cursor(
                    c.term,
                    1,
                    maxOf(1, c.pages),
                    true,
                    watermark,
                    retainedSeen,
                )
            )
        }
        return trimmed
    }
}
