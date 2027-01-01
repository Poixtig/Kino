// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import com.poixtig.kino.emby.EmbyLibrary
import java.util.Collections
import java.util.Objects

/**
 * Detail-page source selection, card search matching, and same-site watch-history recovery
 * extracted from [TvDetailHost] with null-safe preference/executor/page guards.
 */
internal object KinoDetailSourceSelectionAndRecovery {

    private fun isHeavyRuntimeSite(site: Cms.Site?): Boolean =
        site != null && JsEngine.eligible(site)

    private fun isLightweightSite(site: Cms.Site?): Boolean {
        if (site == null) return false
        val api = site.api ?: ""
        return site.supported() ||
            HttpT4Engine.eligible(site) ||
            api.startsWith(EmbyLibrary.PREFIX) ||
            api.startsWith(AlistEngine.PREFIX)
    }

    @JvmStatic
    fun tryRecoverSameSiteHistoryDetail(
        a: MainActivity?,
        site: Cms.Site?,
        fallbackBm: WatchHistory.Entry?,
        context: TvSearchContext?,
        valid: TvDetailHost.Valid?,
        activeSourceRequestSerial: IntArray?,
        expectedRequestSerial: Int,
        listingFallback: Cms.Video?,
        ui: TvDetailScreen?,
        activeBookmark: Array<WatchHistory.Entry?>?,
        bindInPlace: MainActivity.Done<Cms.Video>?,
        onRecoverFailed: Runnable?,
    ) {
        if (a == null ||
            site == null ||
            fallbackBm == null ||
            fallbackBm.title.isNullOrBlank()
        ) {
            onRecoverFailed?.run()
            return
        }
        ui?.setSourceLoading("正在从「" + SourceDisplayName.format(a, site.name) + "」恢复剧集与上次进度…")
        try {
            a.details.execute {
                var recovered: Cms.Video? = null
                try {
                    val cleanKw = HistoryResumeMatcher.cleanSearchTitle(fallbackBm.title)
                    val page = TvNativeCheckClient.fetchPage(a, context, site, cleanKw, 1)
                    val cands = page?.videos
                    var bestCand: Cms.Video? = null
                    var bestScore = 54
                    if (cands != null) {
                        for (cand in cands) {
                            if (cand == null) continue
                            var sc = HistoryResumeMatcher.scoreTitleMatch(fallbackBm, cand)
                            if (fallbackBm.id != null && fallbackBm.id == cand.id) {
                                sc += 20
                            }
                            if (sc > bestScore) {
                                bestScore = sc
                                bestCand = cand
                            }
                        }
                    }
                    if (bestCand != null) {
                        recovered =
                            if (Cms.hasReadyLines(bestCand)) {
                                bestCand
                            } else {
                                val det =
                                    Cms.listing(
                                        SourceController.engine(a, site, context)
                                            .detail(bestCand.id),
                                    )
                                det?.videos?.firstOrNull()
                            }
                        if (recovered != null) {
                            TvDetailHost.mergeListingFallback(recovered, bestCand)
                            TvDetailHost.mergeListingFallback(recovered, listingFallback)
                            if (TvDetailHost.isGenericPlaceholderVodId(recovered.id) &&
                                !TvDetailHost.isGenericPlaceholderVodId(bestCand.id)
                            ) {
                                recovered.id = bestCand.id
                            }
                        }
                    }
                } catch (_: Throwable) {
                    recovered = null
                }
                val finalVideo = recovered
                val playable = Cms.hasReadyLines(finalVideo)
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed ||
                        a.isDestroyed ||
                        valid == null ||
                        !valid.get() ||
                        activeSourceRequestSerial == null ||
                        activeSourceRequestSerial.isEmpty() ||
                        activeSourceRequestSerial[0] != expectedRequestSerial
                    ) {
                        return@post
                    }
                    if (playable && finalVideo != null) {
                        val rebound = WatchHistory.cloneEntry(fallbackBm)
                        if (rebound != null) {
                            if (!TvDetailHost.isGenericPlaceholderVodId(finalVideo.id)) {
                                rebound.id = finalVideo.id
                            }
                            if (!a.privateMode &&
                                !TvDetailHost.isGenericPlaceholderVodId(rebound.id) &&
                                !Objects.equals(fallbackBm.key(), rebound.key())
                            ) {
                                a.pendingHistoryMigration =
                                    WatchHistory.PendingMigration(
                                        fallbackBm.key(),
                                        site.key,
                                        rebound.id,
                                    )
                            }
                            a.historyFallbackBookmark = rebound
                            if (activeBookmark != null && activeBookmark.isNotEmpty()) {
                                activeBookmark[0] = rebound
                            }
                        }
                        try {
                            bindInPlace?.accept(finalVideo)
                        } catch (e: Throwable) {
                            AppLog.w("TvDetailHost", "bindInPlace recovered failed", e)
                            onRecoverFailed?.run()
                        }
                    } else {
                        onRecoverFailed?.run()
                    }
                }
            }
        } catch (_: Throwable) {
            onRecoverFailed?.run()
        }
    }

    @JvmStatic
    fun selectCuratedSearchSources(
        prioritizedSources: List<Cms.Site>?,
        selectedSiteKey: String?,
        maxCount: Int,
    ): List<Cms.Site> {
        val out = ArrayList<Cms.Site>()
        if (prioritizedSources.isNullOrEmpty() || maxCount <= 0) return out
        val selectedTier = ArrayList<Cms.Site>()
        val lightTier = ArrayList<Cms.Site>()
        val standardTier = ArrayList<Cms.Site>()
        val heavyFallbackTier = ArrayList<Cms.Site>()
        for (site in prioritizedSources) {
            if (site == null || site.key == null) continue
            if (SearchCoordinator.isSiteWedged(site.key)) continue
            val isSelected = selectedSiteKey != null && selectedSiteKey == site.key
            when {
                isSelected -> selectedTier.add(site)
                isLightweightSite(site) -> lightTier.add(site)
                isHeavyRuntimeSite(site) -> heavyFallbackTier.add(site)
                else -> standardTier.add(site)
            }
        }
        appendUpTo(out, selectedTier, maxCount)
        appendUpTo(out, lightTier, maxCount)
        appendUpTo(out, standardTier, maxCount)
        if (out.isEmpty() && heavyFallbackTier.isNotEmpty()) {
            out.add(heavyFallbackTier[0])
        }
        return out
    }

    @JvmStatic
    fun selectPreSearchSources(
        prioritizedSources: List<Cms.Site>?,
        primarySiteKey: String?,
        excludeSiteKey: String?,
        maxCount: Int,
    ): List<Cms.Site> {
        val keys = if (!primarySiteKey.isNullOrEmpty()) setOf(primarySiteKey) else emptySet()
        return selectPreSearchSources(prioritizedSources, keys, excludeSiteKey, maxCount)
    }

    @JvmStatic
    fun selectPreSearchSources(
        prioritizedSources: List<Cms.Site>?,
        primarySiteKeys: Set<String>?,
        excludeSiteKey: String?,
        maxCount: Int,
    ): List<Cms.Site> {
        val out = ArrayList<Cms.Site>()
        if (prioritizedSources.isNullOrEmpty() || maxCount <= 0) return out
        val primaryTier = ArrayList<Cms.Site>()
        val lightTier = ArrayList<Cms.Site>()
        val standardTier = ArrayList<Cms.Site>()
        val heavyTier = ArrayList<Cms.Site>()
        val seenKeys = HashSet<String>()
        for (site in prioritizedSources) {
            if (site == null || site.key == null || site.key.trim().isEmpty()) continue
            if (excludeSiteKey != null && excludeSiteKey == site.key) continue
            if (SearchCoordinator.isSiteWedged(site.key)) continue
            if (!seenKeys.add(site.key)) continue
            when {
                primarySiteKeys != null && primarySiteKeys.contains(site.key) -> primaryTier.add(site)
                isLightweightSite(site) -> lightTier.add(site)
                isHeavyRuntimeSite(site) -> heavyTier.add(site)
                else -> standardTier.add(site)
            }
        }
        appendUpTo(out, primaryTier, maxCount)
        appendUpTo(out, lightTier, maxCount)
        appendUpTo(out, standardTier, maxCount)
        appendUpTo(out, heavyTier, maxCount)
        return out
    }

    private fun appendUpTo(out: MutableList<Cms.Site>, tier: List<Cms.Site>, maxCount: Int) {
        for (s in tier) {
            if (out.size >= maxCount) return
            out.add(s)
        }
    }

    @JvmStatic
    fun collectUserSearchableSites(a: MainActivity?): List<Cms.Site> {
        val sources = ArrayList<Cms.Site>()
        val sites = a?.config?.sites ?: return sources
        for (site in SourcePreferences.prioritized(a, sites)) {
            if (site == null || !site.searchable || !a.available(site)) continue
            if (SourceController.isConfigOrNetdiskSite(site)) continue
            sources.add(site)
        }
        val selected = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        Collections.sort(sources) { x, y ->
            val rx = SourcePreferences.primaryRank(a, x)
            val ry = SourcePreferences.primaryRank(a, y)
            if (rx != ry) {
                rx.compareTo(ry)
            } else {
                java.lang.Boolean.compare(
                    !Objects.equals(x.key, selected),
                    !Objects.equals(y.key, selected),
                )
            }
        }
        return sources
    }

    @JvmStatic
    fun cardSearchSites(
        a: MainActivity?,
        sites: List<Cms.Site>?,
        preferredKey: String?,
    ): List<Cms.Site> {
        val eligible = ArrayList<Cms.Site>()
        if (a == null || sites == null) return eligible
        for (site in sites) {
            if (TvSourceCheck.eligible(a, site)) eligible.add(site)
        }
        val cfg = a.config ?: return eligible
        val checker = a.tvSourceCheck ?: return eligible
        return checker.prioritizeSearch(
            cfg,
            a.privateMode,
            a.engineEpoch,
            checker.included(cfg, eligible, TvSourceCheck.skipped(a.prefs)),
            preferredKey,
            SystemClock.elapsedRealtime(),
        )
    }

    @JvmStatic
    fun cardSearchRequestMs(a: MainActivity?, siteCount: Int): Long {
        val rawSec = a?.prefs?.getInt(Prefs.SEARCH_TIMEOUT, 20) ?: 20
        val configured = Prefs.clampSearchTimeoutSeconds(rawSec) * 1000L
        return minOf(configured, if (siteCount >= 40) 5_500L else 6_500L)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun searchCardMatches(
        a: MainActivity?,
        context: TvSearchContext?,
        site: Cms.Site?,
        target: Cms.Video?,
        query: String?,
    ): List<Cms.Video> {
        if (a == null || site == null || query.isNullOrBlank()) return emptyList()
        val firstVideos =
            TvNativeCheckClient.fetchPage(a, context, site, query, 1)?.videos ?: emptyList()
        val matches = TvDetailHost.rankedSiteMatches(site, target, firstVideos)
        if (!matches.isEmpty()) return matches
        var fallback = HistoryResumeMatcher.cleanSearchTitle(query)
        if (fallback == query) fallback = TvSeriesScraper.cleanWorkTitle(query)
        if (fallback.isNotEmpty() && fallback != query) {
            val secondVideos =
                TvNativeCheckClient.fetchPage(a, context, site, fallback, 1)?.videos ?: emptyList()
            return TvDetailHost.rankedSiteMatches(site, target, secondVideos)
        }
        return matches
    }
}
