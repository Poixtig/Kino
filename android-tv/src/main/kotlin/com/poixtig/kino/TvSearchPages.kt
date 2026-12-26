// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.search.KinoSearchPagesHelperSupport
import java.io.IOException
import java.util.Collections

/**
 * Immutable multi-page search transaction snapshot separating lightweight pagination cursors
 * and delivered-ID sets from retained [Cms.Video] instances so memory trimming never loses
 * reachability to remaining search pages.
 */
internal class TvSearchPages private constructor(
    @JvmField val query: String,
    videos: List<Cms.Video>,
    cursors: List<Cursor>,
    @JvmField val limited: Boolean,
    @JvmField val evicted: Boolean,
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
        consecutiveRepeats: Int,
    ) {
        @JvmField val rewindWatermark: Int = maxOf(0, rewindWatermark)
        @JvmField val seen: Set<String> = Collections.unmodifiableSet(HashSet(seen))
        @JvmField val lastPageSignature: String = lastPageSignature.orEmpty()
        @JvmField val consecutiveRepeats: Int = maxOf(0, consecutiveRepeats)

        constructor(term: String, page: Int, pages: Int, seen: Set<String>) :
            this(term, page, pages, false, 0, seen, "", 0)

        constructor(
            term: String,
            page: Int,
            pages: Int,
            pageHasRemainder: Boolean,
            seen: Set<String>,
        ) : this(term, page, pages, pageHasRemainder, 0, seen, "", 0)

        constructor(
            term: String,
            page: Int,
            pages: Int,
            pageHasRemainder: Boolean,
            rewindWatermark: Int,
            seen: Set<String>,
        ) : this(term, page, pages, pageHasRemainder, rewindWatermark, seen, "", 0)

        fun more(): Boolean = pageHasRemainder || (page < pages && page < Int.MAX_VALUE)
    }

    private data class FirstPageMeta(
        val term: String,
        val pageCount: Int,
        val matchedIds: Set<String>,
        val pageSignature: String,
    )

    @JvmField val videos: List<Cms.Video> = Collections.unmodifiableList(ArrayList(videos))
    @JvmField val cursors: List<Cursor> = Collections.unmodifiableList(ArrayList(cursors))

    fun hasMore(): Boolean = !limited && cursors.any { it.more() }

    @Throws(Exception::class)
    fun next(match: SearchVariants.Match?, fetch: Fetch): TvSearchPages =
        next(match, fetch, MAX_RESULTS, MAX_RESULTS)

    @Throws(Exception::class)
    fun next(
        match: SearchVariants.Match?,
        fetch: Fetch,
        maxAdditional: Int,
        maxTotalRetained: Int,
    ): TvSearchPages =
        nextVideos(
            SearchVariants.VideoMatch { v -> v != null && (match == null || match.test(v.title)) },
            fetch,
            maxAdditional,
            maxTotalRetained,
        )

    @Throws(Exception::class)
    fun nextVideos(
        match: SearchVariants.VideoMatch?,
        fetch: Fetch,
        maxAdditional: Int,
        maxTotalRetained: Int,
    ): TvSearchPages =
        advanceBounded(match, fetch, maxAdditional, maxTotalRetained, MAX_SCANS_PER_STEP)

    fun trimTo(keepCount: Int): TvSearchPages {
        val safeKeep = maxOf(0, keepCount)
        if (safeKeep >= videos.size) return this
        val retained = if (safeKeep == 0) emptyList() else ArrayList(videos.subList(0, safeKeep))
        val trimmedCursors = KinoSearchPagesHelperSupport.trimCursors(cursors, retained)
        return TvSearchPages(query, retained, trimmedCursors, limited = false, evicted = true)
    }

    @Throws(Exception::class)
    private fun advanceBounded(
        match: SearchVariants.VideoMatch?,
        fetch: Fetch,
        maxAdditional: Int,
        maxTotalRetained: Int,
        maxScans: Int,
    ): TvSearchPages {
        if (!hasMore()) return this
        val hardCap = maxTotalRetained.coerceIn(1, MAX_RESULTS)
        if (videos.size >= hardCap) {
            return TvSearchPages(query, videos, cursors, limited = true, evicted = evicted)
        }
        val stepLimit = maxAdditional.coerceIn(1, hardCap - videos.size)
        val scanBudget = maxScans.coerceIn(1, MAX_SCANS_PER_STEP)

        val updatedCursors = ArrayList(cursors)
        val merged = ArrayList(videos)
        val deliveredIds = HashSet<String>(videos.size * 2).apply {
            videos.forEach { add(it.id) }
        }

        var madeProgress = false
        for (idx in updatedCursors.indices) {
            var cursor = updatedCursors[idx]
            if (!cursor.more()) continue
            var scans = 0
            while (cursor.more() && scans < scanBudget) {
                scans += 1
                val pageNum = if (cursor.pageHasRemainder) cursor.page else cursor.page + 1
                val listing = fetch.get(cursor.term, pageNum)
                KinoSearchPagesHelperSupport.requirePage(listing, pageNum)

                val pageIds = HashSet<String>()
                val pageCandidates = ArrayList<Cms.Video>()
                val pageCandidateIds = LinkedHashSet<String>()
                val seenInCursor = HashSet(cursor.seen)

                for (item in listing.videos) {
                    if (!KinoSearchPagesHelperSupport.playable(item)) continue
                    pageIds.add(item.id)
                    if (item.id in deliveredIds || item.id in seenInCursor) continue
                    if (match != null && !match.test(item)) continue
                    if (pageCandidateIds.add(item.id)) pageCandidates.add(item)
                }

                if (pageCandidates.size > 1 && match is SearchVariants.VideoRanker) {
                    match.rank(pageCandidates, "")
                }

                var added = 0
                var hasRemainder = false
                var reachedHardCap = false
                for (candidate in pageCandidates) {
                    if (merged.size >= hardCap) {
                        reachedHardCap = true
                        hasRemainder = true
                        break
                    }
                    if (added >= stepLimit) {
                        hasRemainder = true
                        break
                    }
                    seenInCursor.add(candidate.id)
                    deliveredIds.add(candidate.id)
                    merged.add(candidate)
                    added += 1
                }

                val sig = computePageSignature(listing.videos)
                val rewinding = pageNum <= cursor.rewindWatermark
                val emptyPage = pageIds.isEmpty()
                val repeatedSig = sig.isNotEmpty() && sig == cursor.lastPageSignature
                val allSeen = !emptyPage && deliveredIds.containsAll(pageIds)

                val nextRepeats = KinoSearchPagesHelperSupport.computeNextRepeats(
                    added,
                    emptyPage,
                    repeatedSig,
                    allSeen,
                    rewinding,
                    cursor.consecutiveRepeats,
                    MAX_REPEAT_PAGES,
                )
                val nextPageCount = KinoSearchPagesHelperSupport.computeNextPages(
                    cursor.pageHasRemainder,
                    rewinding,
                    emptyPage,
                    repeatedSig,
                    nextRepeats,
                    MAX_REPEAT_PAGES,
                    pageNum,
                    listing.pageCount,
                )
                val nextWatermark =
                    if (hasRemainder || pageNum < cursor.rewindWatermark) cursor.rewindWatermark else 0

                cursor = Cursor(
                    cursor.term,
                    pageNum,
                    nextPageCount,
                    hasRemainder,
                    nextWatermark,
                    seenInCursor,
                    sig,
                    nextRepeats,
                )
                updatedCursors[idx] = cursor
                madeProgress = true

                val nowLimited = reachedHardCap || merged.size >= hardCap
                if (added > 0 || nowLimited) {
                    return TvSearchPages(query, merged, updatedCursors, nowLimited, evicted = false)
                }
                val stuck = emptyPage || nextRepeats >= MAX_REPEAT_PAGES
                if (!cursor.more() || (!hasRemainder && stuck && !rewinding)) break
            }
            if (madeProgress && scans >= scanBudget) {
                return TvSearchPages(query, merged, updatedCursors, limited = false, evicted = false)
            }
        }
        return if (madeProgress) {
            TvSearchPages(query, merged, updatedCursors, limited = false, evicted = false)
        } else {
            this
        }
    }

    companion object {
        const val MAX_RESULTS: Int = 5_000
        private const val MAX_REPEAT_PAGES: Int = 2
        private const val MAX_SCANS_PER_STEP: Int = 8

        @JvmStatic
        @Throws(Exception::class)
        fun first(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.Match?,
            fetch: Fetch,
        ): TvSearchPages = first(query, variants, match, fetch, MAX_RESULTS)

        @JvmStatic
        @Throws(Exception::class)
        fun first(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.Match?,
            fetch: Fetch,
            maxRetained: Int,
        ): TvSearchPages =
            firstVideos(
                query,
                variants,
                SearchVariants.VideoMatch { v -> v != null && (match == null || match.test(v.title)) },
                fetch,
                maxRetained,
                3,
            )

        @JvmStatic
        @Throws(Exception::class)
        fun firstVideos(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.VideoMatch?,
            fetch: Fetch,
            maxRetained: Int,
        ): TvSearchPages = firstVideos(query, variants, match, fetch, maxRetained, 3)

        @JvmStatic
        @Throws(Exception::class)
        fun firstVideos(
            query: String?,
            variants: List<String>?,
            match: SearchVariants.VideoMatch?,
            fetch: Fetch,
            maxRetained: Int,
            autoAdvancePagesOnZeroMatch: Int,
        ): TvSearchPages {
            if (KinoSearchPagesHelperSupport.isBlankQuery(query) || variants.isNullOrEmpty()) {
                return TvSearchPages(query.orEmpty(), emptyList(), emptyList(), limited = false, evicted = false)
            }
            val safeQuery = query.orEmpty()
            val cap = maxRetained.coerceIn(0, MAX_RESULTS)
            val metas = ArrayList<FirstPageMeta>()

            val fetched = SearchVariants.runVideos(safeQuery, variants, match) { term ->
                val page = fetch.get(term, 1)
                KinoSearchPagesHelperSupport.requirePage(page, 1)
                val matchedIds = LinkedHashSet<String>()
                for (item in page.videos) {
                    if (KinoSearchPagesHelperSupport.playable(item) && (match == null || match.test(item))) {
                        matchedIds.add(item.id)
                    }
                }
                metas.add(
                    FirstPageMeta(
                        term = term,
                        pageCount = if (page.videos.isEmpty()) 1 else page.pageCount,
                        matchedIds = matchedIds,
                        pageSignature = computePageSignature(page.videos),
                    ),
                )
                page.videos
            }

            val admitted = ArrayList<Cms.Video>(fetched.size)
            val admittedIds = LinkedHashSet<String>()
            for (item in fetched) {
                if (!KinoSearchPagesHelperSupport.playable(item)) continue
                if (match != null && !match.test(item)) continue
                if (admittedIds.add(item.id)) admitted.add(item)
            }
            if (admitted.size > 1 && match is SearchVariants.VideoRanker) {
                match.rank(admitted, "")
            }

            val retained = admitted.take(cap)
            val deliveredIds = retained.mapTo(HashSet(retained.size)) { it.id }

            val cursors = metas.map { meta ->
                val cursorSeen = HashSet<String>()
                for (id in meta.matchedIds) {
                    if (id in deliveredIds) cursorSeen.add(id)
                }
                Cursor(
                    term = meta.term,
                    page = 1,
                    pages = meta.pageCount,
                    pageHasRemainder = meta.matchedIds.size > cursorSeen.size,
                    rewindWatermark = 0,
                    seen = cursorSeen,
                    lastPageSignature = meta.pageSignature,
                    consecutiveRepeats = 0,
                )
            }

            var transaction = TvSearchPages(safeQuery, retained, cursors, limited = false, evicted = false)
            if (transaction.videos.isEmpty() &&
                cap > 0 &&
                autoAdvancePagesOnZeroMatch > 0 &&
                transaction.hasMore()
            ) {
                try {
                    transaction = transaction.advanceBounded(
                        match,
                        fetch,
                        cap,
                        MAX_RESULTS,
                        minOf(MAX_SCANS_PER_STEP, autoAdvancePagesOnZeroMatch),
                    )
                } catch (ex: SearchCoordinator.VerificationRequiredException) {
                    throw ex
                } catch (ex: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw ex
                } catch (_: Exception) {
                    // Retain page-1 cursors so manual load-more or retry can continue.
                }
            }
            return transaction
        }

        private fun computePageSignature(videos: List<Cms.Video>?): String {
            if (videos.isNullOrEmpty()) return ""
            val sb = StringBuilder(videos.size * 48)
            for (video in videos) {
                if (!KinoSearchPagesHelperSupport.playable(video)) continue
                sb.append(video.id).append('\u0000')
                video.title?.let { sb.append(it.trim()) }
                sb.append('\u0000')
                video.aliases?.forEach { alias ->
                    if (alias != null) sb.append(alias.trim()).append('\u0001')
                }
                sb.append('\n')
            }
            return sb.toString()
        }
    }
}
