// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Collections

/**
 * Source candidate edition matching, ranked site matches, and warehouse subscription
 * filter helpers extracted from [TvDetailHost].
 */
internal object KinoDetailCandidateMatchSupport {

    @JvmStatic
    fun sameEdition(target: Cms.Video?, candidate: Cms.Video?): Boolean {
        if (target == null || candidate == null) return false
        val y1 = TvCuratedHome.extractYearInt(target.year)
        val y2 = TvCuratedHome.extractYearInt(candidate.year)
        if (y1 > 0 && y2 > 0 && y1 != y2) return false
        val a = TvDetailHost.WorkTitle(target.title)
        val b = TvDetailHost.WorkTitle(candidate.title)
        if (a.season != b.season && (a.season > 1 || b.season > 1)) return false
        val x =
            arrayOf(
                target.doubanId,
                target.tmdbSeriesId,
                target.imdbSeriesId,
                target.tvdbSeriesId,
                target.tvmazeSeriesId,
            )
        val y =
            arrayOf(
                candidate.doubanId,
                candidate.tmdbSeriesId,
                candidate.imdbSeriesId,
                candidate.tvdbSeriesId,
                candidate.tvmazeSeriesId,
            )
        var sharedId = false
        for (i in x.indices) {
            val xi = x[i]
            val yi = y[i]
            if (xi.isNullOrEmpty() || yi.isNullOrEmpty()) continue
            if (xi != yi) return false
            sharedId = true
        }
        if (sharedId || (a.core.isNotEmpty() && a.core == b.core)) return true
        return hasAliasKey(target.aliases, b) || hasAliasKey(candidate.aliases, a)
    }

    @JvmStatic
    fun hasAliasKey(aliases: List<String>?, other: TvDetailHost.WorkTitle): Boolean {
        if (other.core.isEmpty() || aliases == null) return false
        for (alias in aliases) {
            val key = TvDetailHost.WorkTitle(alias)
            if (other.core == key.core && (key.season <= 1 || key.season == other.season)) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun detailMatchesCandidate(
        request: TvDetailHost.SourceCandidate?,
        detail: Cms.Video?,
        siblings: Iterable<TvDetailHost.SourceCandidate>,
    ): Boolean {
        if (request == null || request.listing == null || detail == null) return false
        if (!detail.id.isNullOrEmpty() && detail.id != request.listing.id) {
            for (sibling in siblings) {
                if (sibling.site.key == request.site.key &&
                    sibling.listing != null &&
                    detail.id == sibling.listing.id
                ) {
                    return false
                }
            }
        }
        return detailMatchesListing(request.listing, detail)
    }

    @JvmStatic
    fun detailMatchesListing(listing: Cms.Video?, detail: Cms.Video?): Boolean {
        if (listing == null || detail == null) return false
        if (detail.title == null || detail.title.trim().isEmpty()) {
            if (listing.id.isNullOrEmpty() ||
                (listing.id != detail.id && !TvDetailHost.isGenericPlaceholderVodId(detail.id))
            ) {
                return false
            }
            detail.title = listing.title
        }
        return sameEdition(listing, detail)
    }

    @JvmStatic
    fun rankedSiteMatches(
        site: Cms.Site,
        target: Cms.Video?,
        raw: List<Cms.Video>?,
    ): MutableList<Cms.Video> {
        val top = ArrayList<TvDetailHost.SourceCandidate>()
        if (raw == null) return ArrayList()
        for (v in raw) {
            if (v == null ||
                v.id == null ||
                v.id.trim().isEmpty() ||
                v.id.startsWith("msearch:") ||
                "folder".equals(v.tag, ignoreCase = true) ||
                !sameEdition(target, v)
            ) {
                continue
            }
            if (ListingRoute.isRedirect(v.action, v.tag, v.id)) continue
            val score = maxOf(40, TvCuratedHome.scoreSourceMatch(target, v))
            val candidate = TvDetailHost.SourceCandidate(site, v, null, score, 0L)
            var duplicate = -1
            for (i in top.indices) {
                if (v.id == top[i].listing.id) duplicate = i
            }
            if (duplicate >= 0) {
                if (TvDetailHost.compareCandidates(candidate, top[duplicate]) >= 0) continue
                top.removeAt(duplicate)
            }
            top.add(candidate)
            Collections.sort(top) { a, b -> TvDetailHost.compareCandidates(a, b) }
            if (top.size > TvDetailHost.MAX_MATCHES_PER_SITE) {
                top.removeAt(TvDetailHost.MAX_MATCHES_PER_SITE)
            }
        }
        val result = ArrayList<Cms.Video>(top.size)
        for (c in top) result.add(c.listing)
        return result
    }

    @JvmStatic
    fun filterSitesBySubscription(
        sites: List<Cms.Site>?,
        subscriptionId: String?,
    ): List<Cms.Site> {
        if (sites == null || sites.isEmpty() || subscriptionId == null || subscriptionId.trim().isEmpty()) {
            return sites ?: ArrayList()
        }
        val targetShort = TvMultiSourceStore.stableShortId(subscriptionId.trim())
        val matched = ArrayList<Cms.Site>()
        var anyPrefixed = false
        for (s in sites) {
            if (s == null || s.key == null) continue
            val subShort = TvMultiSourceStore.extractShortSubIdFromStable(s.key)
            if (subShort.isNotEmpty()) anyPrefixed = true
            if (targetShort.isNotEmpty() && targetShort == subShort) {
                matched.add(s)
            }
        }
        if (matched.isEmpty() && !anyPrefixed) {
            return sites
        }
        return matched
    }

    @JvmStatic
    fun resolveAggregateWarehouseLabel(
        a: MainActivity?,
        activeSubFilterId: String?,
        activeSubFilterName: String?,
    ): String {
        if (activeSubFilterId != null && activeSubFilterId.trim().isNotEmpty()) {
            return if (activeSubFilterName != null && activeSubFilterName.trim().isNotEmpty()) {
                activeSubFilterName.trim()
            } else {
                TvDetailHost.resolveCurrentWarehouseLabel(a)
            }
        }
        var enabledSubs = 0
        if (a != null && a.multiSourceStore != null && !a.privateMode) {
            try {
                val st = a.multiSourceStore.readState()
                if (st != null && st.subscriptions != null) {
                    for (r in st.subscriptions) {
                        if (r != null && r.enabled) enabledSubs++
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (enabledSubs >= 2) return "全部聚合（${enabledSubs}仓）"
        val base = TvDetailHost.resolveCurrentWarehouseLabel(a)
        return if (base.isNullOrEmpty() || base == "默认片库") {
            "全部聚合"
        } else {
            "全部聚合 · $base"
        }
    }
}
