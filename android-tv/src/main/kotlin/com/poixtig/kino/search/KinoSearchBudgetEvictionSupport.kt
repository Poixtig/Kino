// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.search

import com.poixtig.kino.*

import java.util.Collections

/**
 * Global search memory-budget eviction and visible-card floor calculation helpers extracted from
 * [TvSearchBudget].
 */
internal object KinoSearchBudgetEvictionSupport {

    @JvmStatic
    fun enforceGlobalPagesCap(
        pagesBySite: MutableMap<String, TvSearchPages>?,
        protectedSiteKey: String?,
        globalCap: Int,
    ): Boolean {
        if (pagesBySite.isNullOrEmpty()) return false
        val cap = maxOf(0, globalCap)
        var total = 0
        for (p in pagesBySite.values) {
            if (p != null) total += p.videos.size
        }
        if (total <= cap) return false
        var excess = total - cap
        var evictedAny = false

        val keys = ArrayList(pagesBySite.keys)
        keys.reverse()
        for (key in keys) {
            if (excess <= 0) break
            if (key == protectedSiteKey) continue
            val current = pagesBySite[key]
            if (current == null || current.videos.isEmpty()) continue
            val shed = minOf(current.videos.size, excess)
            pagesBySite[key] = current.trimTo(current.videos.size - shed)
            excess -= shed
            evictedAny = true
        }
        if (excess > 0 && !protectedSiteKey.isNullOrEmpty()) {
            val active = pagesBySite[protectedSiteKey]
            if (active != null && active.videos.isNotEmpty()) {
                val shed = minOf(active.videos.size, excess)
                pagesBySite[protectedSiteKey] = active.trimTo(active.videos.size - shed)
                evictedAny = true
            }
        }
        return evictedAny
    }

    @JvmStatic
    fun enforceGlobalResultsCapWithFloors(
        results: MutableMap<String, GlobalSearchScreen.SourceResult>?,
        activeFilterKey: String?,
        incomingSiteKey: String?,
        minKeepBySite: Map<String, Int>,
        globalCap: Int,
    ): Boolean {
        if (results.isNullOrEmpty()) return false
        val cap = maxOf(0, globalCap)
        var total = 0
        for (sr in results.values) {
            if (sr != null && sr.videos != null) total += sr.videos.size
        }
        if (total <= cap) return false
        var excess = total - cap
        var evictedAny = false

        val active = activeFilterKey ?: ""
        val incoming = incomingSiteKey ?: ""
        val keys = ArrayList(results.keys)
        keys.reverse()

        fun trimEntry(key: String, sr: GlobalSearchScreen.SourceResult, shed: Int) {
            results[key] = trimSourceResult(sr, sr.videos.size - shed)
            excess -= shed
            evictedAny = true
        }

        // Pass 1a: Evict completely offscreen background sources (floor == 0).
        for (key in keys) {
            if (excess <= 0) break
            if ((active.isNotEmpty() && key == active) || (incoming.isNotEmpty() && key == incoming)) {
                continue
            }
            val sr = results[key] ?: continue
            val videos = sr.videos ?: continue
            if (videos.isEmpty()) continue
            val floor = minOf(videos.size, minKeepBySite[key] ?: 0)
            if (floor > 0) continue
            trimEntry(key, sr, minOf(videos.size, excess))
        }

        // Pass 1b: Trim offscreen tails of background sources down to their protected floor.
        for (key in keys) {
            if (excess <= 0) break
            if ((active.isNotEmpty() && key == active) || (incoming.isNotEmpty() && key == incoming)) {
                continue
            }
            val sr = results[key] ?: continue
            val videos = sr.videos ?: continue
            if (videos.isEmpty()) continue
            val floor = minOf(videos.size, minKeepBySite[key] ?: 0)
            val sheddable = videos.size - floor
            if (sheddable <= 0) continue
            trimEntry(key, sr, minOf(sheddable, excess))
        }

        // Pass 2: Trim late background incoming source above its protected floor.
        if (excess > 0 && incoming.isNotEmpty() && incoming != active) {
            val inc = results[incoming]
            val videos = inc?.videos
            if (inc != null && !videos.isNullOrEmpty()) {
                val floor = minOf(videos.size, minKeepBySite[incoming] ?: 0)
                val sheddable = videos.size - floor
                if (sheddable > 0) trimEntry(incoming, inc, minOf(sheddable, excess))
            }
        }

        // Pass 3: Trim offscreen tail of the active filter source.
        if (excess > 0 && active.isNotEmpty()) {
            val act = results[active]
            val videos = act?.videos
            if (act != null && !videos.isNullOrEmpty()) {
                val floor = minOf(videos.size, minKeepBySite[active] ?: 0)
                val sheddable = videos.size - floor
                if (sheddable > 0) trimEntry(active, act, minOf(sheddable, excess))
            }
        }

        // Pass 4: Absolute hard-cap fallback if protected visible floors alone exceed globalCap.
        if (excess > 0) {
            for (key in keys) {
                if (excess <= 0) break
                if (active.isNotEmpty() && key == active) continue
                val sr = results[key] ?: continue
                val videos = sr.videos ?: continue
                if (videos.isEmpty()) continue
                trimEntry(key, sr, minOf(videos.size, excess))
            }
        }
        if (excess > 0 && active.isNotEmpty()) {
            val act = results[active]
            val videos = act?.videos
            if (act != null && !videos.isNullOrEmpty()) {
                trimEntry(active, act, minOf(videos.size, excess))
            }
        }
        return evictedAny
    }

    @JvmStatic
    fun computeMinKeepByItems(
        results: Map<String, GlobalSearchScreen.SourceResult>,
        protectedItems: Collection<TvSearchBudget.ProtectedItem>?,
    ): Map<String, Int> {
        if (protectedItems.isNullOrEmpty()) return emptyMap()
        val protectedIdsBySite = HashMap<String, MutableSet<String>>()
        for (item in protectedItems) {
            if (item == null || item.siteKey.isEmpty() || item.vodId.isEmpty()) continue
            if (!results.containsKey(item.siteKey)) continue
            protectedIdsBySite.getOrPut(item.siteKey) { HashSet() }.add(item.vodId)
        }
        return buildFloorsFromIds(results, protectedIdsBySite)
    }

    @JvmStatic
    fun computeMinKeepBySite(
        results: Map<String, GlobalSearchScreen.SourceResult>,
        protectedVisibleKeys: Collection<String>?,
    ): Map<String, Int> {
        if (protectedVisibleKeys.isNullOrEmpty()) return emptyMap()
        val existingIdsBySite = HashMap<String, Set<String>>(results.size * 2)
        for ((siteKey, sr) in results) {
            val videos = sr?.videos ?: continue
            if (siteKey.isEmpty()) continue
            val ids = HashSet<String>(videos.size * 2)
            for (v in videos) {
                if (v != null && !v.id.isNullOrEmpty()) ids.add(v.id)
            }
            existingIdsBySite[siteKey] = ids
        }

        val protectedIdsBySite = HashMap<String, MutableSet<String>>()
        for (rawKey in protectedVisibleKeys) {
            if (rawKey.isNullOrEmpty()) continue
            val parsed = TvSearchMatcher.HitId.parseKey(rawKey)
            if (parsed != null) {
                val existingForSite = existingIdsBySite[parsed.siteKey]
                if (existingForSite != null && existingForSite.contains(parsed.vodId)) {
                    protectedIdsBySite.getOrPut(parsed.siteKey) { HashSet() }.add(parsed.vodId)
                    continue
                }
                if (rawKey.indexOf('%') >= 0 && results.containsKey(parsed.siteKey)) {
                    continue
                }
            }
            var matchedRealVideo = false
            for ((k, ids) in existingIdsBySite) {
                if (rawKey.length <= k.length + 1) continue
                if (!rawKey.startsWith(k) || rawKey[k.length] != ':') continue
                val candidateVodId = rawKey.substring(k.length + 1)
                if (ids.contains(candidateVodId)) {
                    protectedIdsBySite.getOrPut(k) { HashSet() }.add(candidateVodId)
                    matchedRealVideo = true
                }
            }
            if (!matchedRealVideo) {
                var bestSite: String? = null
                var bestVodId: String? = null
                for (k in results.keys) {
                    if (k.isEmpty() || rawKey.length <= k.length + 1) continue
                    if (!rawKey.startsWith(k) || rawKey[k.length] != ':') continue
                    if (bestSite == null || k.length > bestSite.length) {
                        bestSite = k
                        bestVodId = rawKey.substring(k.length + 1)
                    }
                }
                if (bestSite != null && !bestVodId.isNullOrEmpty()) {
                    protectedIdsBySite.getOrPut(bestSite) { HashSet() }.add(bestVodId)
                }
            }
        }
        return buildFloorsFromIds(results, protectedIdsBySite)
    }

    private fun buildFloorsFromIds(
        results: Map<String, GlobalSearchScreen.SourceResult>,
        protectedIdsBySite: Map<String, Set<String>>,
    ): Map<String, Int> {
        if (protectedIdsBySite.isEmpty()) return emptyMap()
        val floors = HashMap<String, Int>(protectedIdsBySite.size * 2)
        for ((siteKey, wanted) in protectedIdsBySite) {
            val sr = results[siteKey]
            val videos = sr?.videos
            if (videos.isNullOrEmpty()) continue
            var maxKeep = 0
            for (i in videos.indices) {
                val v = videos[i]
                if (v != null && wanted.contains(v.id)) {
                    maxKeep = i + 1
                }
            }
            if (maxKeep > 0) floors[siteKey] = maxKeep
        }
        return floors
    }

    private fun trimSourceResult(
        sr: GlobalSearchScreen.SourceResult,
        keepCount: Int,
    ): GlobalSearchScreen.SourceResult {
        val safeKeep = maxOf(0, keepCount)
        val pages = sr.pages
        if (pages != null) {
            val trimmedPages = pages.trimTo(safeKeep)
            return GlobalSearchScreen.SourceResult(sr.site, trimmedPages.videos, sr.outcome, trimmedPages)
        }
        val kept =
            if (safeKeep == 0) emptyList()
            else Collections.unmodifiableList(ArrayList(sr.videos.subList(0, safeKeep)))
        return GlobalSearchScreen.SourceResult(sr.site, kept, sr.outcome, null)
    }
}
