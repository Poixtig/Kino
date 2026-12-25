// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.search.KinoSearchPagesHelperSupport

import java.io.IOException
import java.util.ArrayList
import java.util.Collections
import java.util.HashSet
import java.util.LinkedHashSet

/**
 * Immutable search-page transactions; publish only after the host rechecks its context token.
 *
 * Separates lightweight pagination cursors & delivered-ID sets from retained [Cms.Video]
 * objects so memory budgets never hold unshown video objects in a shadow copy and never discard
 * access to truncated items.
 */
internal class TvSearchPages private constructor(
    @JvmField val query: String,
    videos: List<Cms.Video>,
    cursors: List<Cursor>,
    @JvmField val limited: Boolean,
    @JvmField val evicted: Boolean
) {
    fun interface Fetch {
        @Throws(Exception::class)
        fun get(term: String, page: Int): Cms.Listing
    }

    class Cursor(
        @JvmField val term: String,
        @JvmField val page: Int,
        @JvmField val pages: Int,
        @JvmField val pageHasRemainder: Boolean,
        rewindWatermark: Int,
        seen: Set<String>,
        lastPageSignature: String?,
        consecutiveRepeats: Int
    ) {
        @JvmField val rewindWatermark: Int = Math.max(0, rewindWatermark)
        @JvmField val seen: Set<String> = Collections.unmodifiableSet(HashSet(seen))
        @JvmField val lastPageSignature: String = lastPageSignature ?: ""
        @JvmField val consecutiveRepeats: Int = Math.max(0, consecutiveRepeats)

        constructor(term: String, page: Int, pages: Int, seen: Set<String>) :
            this(term, page, pages, false, 0, seen, "", 0)

        constructor(
            term: String,
            page: Int,
            pages: Int,
            pageHasRemainder: Boolean,
            seen: Set<String>
        ) : this(term, page, pages, pageHasRemainder, 0, seen, "", 0)

        constructor(
            term: String,
            page: Int,
            pages: Int,
            pageHasRemainder: Boolean,
            rewindWatermark: Int,
            seen: Set<String>
        ) : this(term, page, pages, pageHasRemainder, rewindWatermark, seen, "", 0)

        fun more(): Boolean = pageHasRemainder || (page < pages && page < Int.MAX_VALUE)
    }

    private class TermPageMeta(
        val term: String,
        val pageCount: Int,
        val matchedIds: Set<String>,
        pageSignature: String?
    ) {
        val pageSignature: String = pageSignature ?: ""
    }

    @JvmField val videos: List<Cms.Video> = Collections.unmodifiableList(ArrayList(videos))
    @JvmField val cursors: List<Cursor> = Collections.unmodifiableList(ArrayList(cursors))

    fun hasMore(): Boolean {
        if (limited) return false
        for (c in cursors) {
            if (c.more()) return true
        }
        return false
    }

    @Throws(Exception::class)
    fun next(match: SearchVariants.Match?, fetch: Fetch): TvSearchPages {
        return next(match, fetch, MAX_RESULTS, MAX_RESULTS)
    }

    @Throws(Exception::class)
    fun next(
        match: SearchVariants.Match?,
        fetch: Fetch,
        maxAdditional: Int,
        maxTotalRetained: Int
    ): TvSearchPages {
        val pred = match
        return nextVideos(
            SearchVariants.VideoMatch { v -> v != null && (pred == null || pred.test(v.title)) },
            fetch,
            maxAdditional,
            maxTotalRetained
        )
    }

    @Throws(Exception::class)
    fun nextVideos(
        match: SearchVariants.VideoMatch?,
        fetch: Fetch,
        maxAdditional: Int,
        maxTotalRetained: Int
    ): TvSearchPages {
        return nextBounded(match, fetch, maxAdditional, maxTotalRetained, 8)
    }

    @Throws(Exception::class)
    private fun nextBounded(
        match: SearchVariants.VideoMatch?,
        fetch: Fetch,
        maxAdditional: Int,
        maxTotalRetained: Int,
        maxScans: Int
    ): TvSearchPages {
        if (!hasMore()) return this
        val hardLimit = Math.max(1, Math.min(MAX_RESULTS, maxTotalRetained))
        if (videos.size >= hardLimit) {
            return TvSearchPages(query, videos, cursors, true, evicted)
        }
        val stepBudget = Math.max(1, Math.min(maxAdditional, hardLimit - videos.size))
        val scanCap = Math.max(1, Math.min(8, maxScans))

        val next = ArrayList(cursors)
        val merged = ArrayList(videos)
        val ids = HashSet<String>(videos.size * 2)
        for (v in videos) ids.add(v.id)

        var progressed = false
        for (i in next.indices) {
            var cursor = next[i]
            if (!cursor.more()) continue
            var scans = 0
            while (cursor.more() && scans < scanCap) {
                scans++
                val requested = if (cursor.pageHasRemainder) cursor.page else cursor.page + 1
                val page = fetch.get(cursor.term, requested)
                requirePage(page, requested)

                var moreLeftOnPage = false
                var hitHardLimit = false
                var added = 0
                val seen = HashSet(cursor.seen)
                val currentPageIds = HashSet<String>()
                val currentSig = pageSignature(page.videos)

                // Collect ALL newly-admitted candidates on this page FIRST (ignoring only already-
                // delivered IDs so previously-rejected IDs enriched with aliases/titles on later
                // pages are re-evaluated), then rank before applying step/hard budget caps.
                val pageAdmitted = ArrayList<Cms.Video>()
                val pageAdmittedIds = LinkedHashSet<String>()
                for (v in page.videos) {
                    if (!playable(v)) continue
                    currentPageIds.add(v.id)
                    if (ids.contains(v.id) || seen.contains(v.id)) continue
                    if (match != null && !match.test(v)) continue
                    if (pageAdmittedIds.add(v.id)) {
                        pageAdmitted.add(v)
                    }
                }
                if (pageAdmitted.size > 1 && match is SearchVariants.VideoRanker) {
                    match.rank(pageAdmitted, "")
                }
                for (k in pageAdmitted.indices) {
                    val v = pageAdmitted[k]
                    if (merged.size >= hardLimit) {
                        hitHardLimit = true
                        moreLeftOnPage = true
                        break
                    }
                    if (added >= stepBudget) {
                        moreLeftOnPage = true
                        break
                    }
                    seen.add(v.id)
                    ids.add(v.id)
                    merged.add(v)
                    added++
                }

                val rewinding = requested <= cursor.rewindWatermark
                val emptyPage = currentPageIds.isEmpty()
                val sameSignatureAsPrev =
                    currentSig.isNotEmpty() && currentSig == cursor.lastPageSignature
                val allAlreadyDelivered = !emptyPage && ids.containsAll(currentPageIds)
                val nextRepeats =
                    KinoSearchPagesHelperSupport.computeNextRepeats(
                        added,
                        emptyPage,
                        sameSignatureAsPrev,
                        allAlreadyDelivered,
                        rewinding,
                        cursor.consecutiveRepeats,
                        MAX_CONSECUTIVE_REPEAT_PAGES
                    )
                val stuckRepeating = emptyPage || nextRepeats >= MAX_CONSECUTIVE_REPEAT_PAGES
                val nextPages =
                    KinoSearchPagesHelperSupport.computeNextPages(
                        cursor.pageHasRemainder,
                        rewinding,
                        emptyPage,
                        sameSignatureAsPrev,
                        nextRepeats,
                        MAX_CONSECUTIVE_REPEAT_PAGES,
                        requested,
                        page.pageCount
                    )
                val nextWatermark =
                    if (moreLeftOnPage || requested < cursor.rewindWatermark) {
                        cursor.rewindWatermark
                    } else {
                        0
                    }
                cursor =
                    Cursor(
                        cursor.term,
                        requested,
                        nextPages,
                        moreLeftOnPage,
                        nextWatermark,
                        seen,
                        currentSig,
                        nextRepeats
                    )
                next[i] = cursor
                progressed = true
                val nowLimited = hitHardLimit || merged.size >= hardLimit
                if (added > 0 || nowLimited) {
                    return TvSearchPages(query, merged, next, nowLimited, false)
                }
                if (!cursor.more() || (!moreLeftOnPage && stuckRepeating && !rewinding)) {
                    break
                }
            }
            if (progressed && scans >= scanCap) {
                // Persist the advanced cursor when hitting the per-click scan cap so the next click
                // continues forward instead of re-requesting already-scanned pages.
                return TvSearchPages(query, merged, next, false, false)
            }
        }
        return if (progressed) TvSearchPages(query, merged, next, false, false) else this
    }

    /**
     * Evicts surplus [Cms.Video] references from this transaction while preserving
     * lightweight cursor metadata so all evicted results remain reachable via on-demand pagination.
     */
    fun trimTo(keepCount: Int): TvSearchPages {
        val safeKeep = Math.max(0, keepCount)
        if (safeKeep >= videos.size) return this
        val kept =
            if (safeKeep == 0) {
                Collections.emptyList()
            } else {
                ArrayList(videos.subList(0, safeKeep))
            }
        val trimmedCursors = KinoSearchPagesHelperSupport.trimCursors(cursors, kept)
        return TvSearchPages(query, kept, trimmedCursors, false, true)
    }

    companion object {
        const val MAX_RESULTS = 5000
        private const val MAX_CONSECUTIVE_REPEAT_PAGES = 2

        private fun pageSignature(videos: List<Cms.Video>?): String {
            if (videos.isNullOrEmpty()) return ""
            val sb = StringBuilder(videos.size * 48)
            for (i in videos.indices) {
                val v = videos[i]
                if (!playable(v)) continue
                sb.append(v.id).append('\u0000')
                if (v.title != null) sb.append(v.title.trim())
                sb.append('\u0000')
                val aliases = v.aliases
                if (aliases != null && aliases.isNotEmpty()) {
                    for (j in aliases.indices) {
                        val a = aliases[j]
                        if (a != null) sb.append(a.trim()).append('\u0001')
                    }
                }
                sb.append('\n')
            }
            return sb.toString()
        }

        @JvmStatic
        @Throws(Exception::class)
        fun first(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.Match?,
            fetch: Fetch
        ): TvSearchPages {
            return first(query, variants, match, fetch, MAX_RESULTS)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun first(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.Match?,
            fetch: Fetch,
            maxRetained: Int
        ): TvSearchPages {
            val pred = match
            return firstVideos(
                query,
                variants,
                SearchVariants.VideoMatch { v -> v != null && (pred == null || pred.test(v.title)) },
                fetch,
                maxRetained,
                3
            )
        }

        @JvmStatic
        @Throws(Exception::class)
        fun firstVideos(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.VideoMatch?,
            fetch: Fetch,
            maxRetained: Int
        ): TvSearchPages {
            return firstVideos(query, variants, match, fetch, maxRetained, 3)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun firstVideos(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.VideoMatch?,
            fetch: Fetch,
            maxRetained: Int,
            autoAdvancePagesOnZeroMatch: Int
        ): TvSearchPages {
            if (isBlankQuery(query) || variants.isNullOrEmpty()) {
                return TvSearchPages(
                    query ?: "",
                    Collections.emptyList(),
                    Collections.emptyList(),
                    false,
                    false
                )
            }
            val safeQuery = query ?: ""
            val cap = Math.max(0, Math.min(MAX_RESULTS, maxRetained))
            val metas = ArrayList<TermPageMeta>()
            val raw =
                SearchVariants.runVideos(
                    safeQuery,
                    variants,
                    match,
                    SearchVariants.Fetch { term ->
                        val page = fetch.get(term, 1)
                        requirePage(page, 1)
                        val matchedIds = LinkedHashSet<String>()
                        for (v in page.videos) {
                            if (!playable(v)) continue
                            if (match == null || match.test(v)) {
                                matchedIds.add(v.id)
                            }
                        }
                        metas.add(
                            TermPageMeta(
                                term,
                                if (page.videos.isEmpty()) 1 else page.pageCount,
                                matchedIds,
                                pageSignature(page.videos)
                            )
                        )
                        page.videos
                    }
                )

            // Deduplicate & rank ALL admitted candidates by unified mode tier BEFORE applying the
            // per-source retention cap so full exact/alias matches are never truncated behind
            // prefix noise under low-RAM 200-site budgets.
            val admitted = ArrayList<Cms.Video>(raw.size)
            val admittedIds = LinkedHashSet<String>()
            for (v in raw) {
                if (!playable(v)) continue
                if (match != null && !match.test(v)) continue
                if (admittedIds.add(v.id)) {
                    admitted.add(v)
                }
            }
            if (admitted.size > 1 && match is SearchVariants.VideoRanker) {
                match.rank(admitted, "")
            }
            val retained = ArrayList<Cms.Video>(Math.min(cap, admitted.size))
            val deliveredIds = HashSet<String>()
            var idx = 0
            while (idx < admitted.size && retained.size < cap) {
                val v = admitted[idx]
                deliveredIds.add(v.id)
                retained.add(v)
                idx++
            }

            // Cursor `seen` records ONLY delivered IDs (never previously rejected IDs), so later
            // pages that enrich a previously rejected ID with a trusted alias/title are
            // re-evaluated cleanly.
            val cursors = ArrayList<Cursor>(metas.size)
            for (meta in metas) {
                val cursorSeen = HashSet<String>()
                var deliveredFromMeta = 0
                for (id in meta.matchedIds) {
                    if (deliveredIds.contains(id)) {
                        cursorSeen.add(id)
                        deliveredFromMeta++
                    }
                }
                val hasRemainder = meta.matchedIds.size > deliveredFromMeta
                cursors.add(
                    Cursor(
                        meta.term,
                        1,
                        meta.pageCount,
                        hasRemainder,
                        0,
                        cursorSeen,
                        meta.pageSignature,
                        0
                    )
                )
            }
            var result = TvSearchPages(safeQuery, retained, cursors, false, false)
            // When page 1 returned only irrelevant items (0 matches) yet the source advertises
            // additional pages, bounded-advance within the existing request budget so later-page
            // valid hits are discovered instead of falsely concluding the source is empty.
            if (result.videos.isEmpty() &&
                cap > 0 &&
                autoAdvancePagesOnZeroMatch > 0 &&
                result.hasMore()
            ) {
                try {
                    result =
                        result.nextBounded(
                            match,
                            fetch,
                            cap,
                            MAX_RESULTS,
                            Math.min(8, autoAdvancePagesOnZeroMatch)
                        )
                } catch (e: SearchCoordinator.VerificationRequiredException) {
                    throw e
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                } catch (_: Exception) {
                    // Keep page-1 cursors intact so the user can retry or manually load more.
                }
            }
            return result
        }

        @Throws(IOException::class)
        private fun requirePage(page: Cms.Listing?, requested: Int) {
            KinoSearchPagesHelperSupport.requirePage(page, requested)
        }

        private fun isBlankQuery(raw: String?): Boolean {
            return KinoSearchPagesHelperSupport.isBlankQuery(raw)
        }

        private fun playable(v: Cms.Video?): Boolean {
            return KinoSearchPagesHelperSupport.playable(v)
        }
    }
}
