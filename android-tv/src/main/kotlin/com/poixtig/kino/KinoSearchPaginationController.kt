// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.search.TvSearchBudget

import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/**
 * Search pagination ("load more") and single-source retry coordinator extracted from
 * [GlobalSearchScreen].
 */
internal object KinoSearchPaginationController {

    @JvmStatic
    fun triggerMoreResults(s: GlobalSearchScreen) {
        if (!s.current()) return
        val available = s.collectCurrentRankedHits().size
        if (available <= s.shownLimit) {
            loadNextPage(s)
        } else {
            val prevShown = minOf(available, s.shownLimit)
            s.pendingPaginationPrevKeys = LinkedHashSet(s.displayed)
            s.pendingPaginationAnchorKey = s.currentPaginationAnchorKey()
            s.pendingPaginationTargetIndex = prevShown
            s.pendingPaginationFocus = true
            s.shownLimit = if (s.shownLimit > Int.MAX_VALUE - 24) Int.MAX_VALUE else s.shownLimit + 24
            s.sourceLimits[s.activeFilter] = s.shownLimit
            s.renderResults()
        }
    }

    @JvmStatic
    fun shouldApplyPaginationViewUpdate(
        requestedFilter: String?,
        currentFilter: String?,
        requestedFilterSerial: Int,
        currentFilterSerial: Int,
    ): Boolean {
        val req = requestedFilter.orEmpty()
        val cur = currentFilter.orEmpty()
        return req == cur && requestedFilterSerial == currentFilterSerial
    }

    @JvmStatic
    fun loadNextPage(s: GlobalSearchScreen) {
        if (!s.current() || s.pageRequests.get() != null) return
        val source = s.nextPageSource() ?: return
        val srcPages = source.pages ?: return
        val srcSite = source.site ?: return
        val prevVisibleCount = s.displayed.size
        val prevVisibleKeys = LinkedHashSet(s.displayed)
        val prevAnchorKey = s.currentPaginationAnchorKey()
        val requestedFilter = s.activeFilter
        val requestedFilterSerial = s.filterSwitchSerial
        val serial = s.searchSerial
        val context = s.pageContext
        val lowRam = s.isLowRamTv()
        val tvDevice = s.a.isTvDevice()
        val stepCap = TvSearchBudget.pageStepCap(tvDevice, lowRam)
        val globalCap = TvSearchBudget.globalCap(tvDevice, lowRam)
        val completed = AtomicReference<TvSearchPages?>()
        s.pageFailureSource = ""
        s.pageFailureReason = ""
        val owner = arrayOfNulls<SearchCoordinator>(1)
        val timeoutSec = s.a.prefs?.getInt(Prefs.SEARCH_TIMEOUT, 20) ?: 20
        owner[0] = SearchCoordinator(
            { site, _ ->
                val next = srcPages.nextVideos(
                    TvSearchMatcher.SOURCE_VIDEOS,
                    { term, page -> s.fetchSearchPage(context, site, term, page) },
                    stepCap,
                    globalCap,
                )
                completed.set(next)
                next.videos
            },
            { site, _, outcome ->
                s.a.ui?.post {
                    val next = completed.getAndSet(null)
                    if (!s.pageRequests.finish(owner[0])) return@post
                    if (s.a.isFinishing || s.a.isDestroyed ||
                        !s.current() ||
                        serial != s.searchSerial ||
                        context == null ||
                        !context.matches(s.a.config, s.a.privateMode, s.a.engineEpoch) ||
                        s.resultConfig != s.a.config ||
                        s.resultPrivateMode != s.a.privateMode
                    ) {
                        return@post
                    }
                    if (s.results[site.key] !== source) {
                        s.renderResults()
                        return@post
                    }
                    if (next != null &&
                        (outcome == SearchCoordinator.Outcome.RESULT ||
                            outcome == SearchCoordinator.Outcome.EMPTY)
                    ) {
                        val effectiveOutcome = if (next.videos.isEmpty()) {
                            SearchCoordinator.Outcome.EMPTY
                        } else {
                            SearchCoordinator.Outcome.RESULT
                        }
                        s.results[site.key] = GlobalSearchScreen.SourceResult(
                            site,
                            next.videos,
                            effectiveOutcome,
                            next,
                        )
                        enforceBudgetAndTrackPeak(s, site.key, globalCap)
                        if (shouldApplyPaginationViewUpdate(
                                requestedFilter,
                                s.activeFilter,
                                requestedFilterSerial,
                                s.filterSwitchSerial,
                            )
                        ) {
                            s.shownLimit = minOf(Int.MAX_VALUE - 24, s.shownLimit) + 24
                            s.sourceLimits[s.activeFilter] = s.shownLimit
                            s.pendingPaginationPrevKeys = prevVisibleKeys
                            s.pendingPaginationAnchorKey = prevAnchorKey
                            s.pendingPaginationTargetIndex = prevVisibleCount
                            s.pendingPaginationFocus = true
                        }
                        s.recount()
                        s.cacheResults()
                    } else {
                        s.pageFailureSource = site.key
                        s.pageFailureReason = when (outcome) {
                            SearchCoordinator.Outcome.TIMEOUT -> "下一页超时"
                            SearchCoordinator.Outcome.VERIFICATION_REQUIRED -> "下一页需网站验证码"
                            SearchCoordinator.Outcome.BUSY -> "下一页未完成"
                            else -> "下一页请求失败"
                        }
                    }
                    s.updateStatus(s.sourceCount)
                    s.scheduleRender()
                }
            },
            Prefs.clampSearchTimeoutSeconds(timeoutSec) * 1000L,
            40000L,
            TvSearchPages.MAX_RESULTS,
        )
        s.pageRequests.bind(owner[0])
        owner[0]?.start(Collections.singletonList(srcSite), s.submitted)
        s.renderResults()
    }

    @JvmStatic
    fun retrySelected(s: GlobalSearchScreen) {
        val selected = s.results[s.activeFilter]
        val selectedSite = selected?.site
        if (!s.current() || selectedSite == null || s.retryCoordinator != null) return
        s.pageRequests.cancel()
        s.pageFailureSource = ""
        s.pageFailureReason = ""
        val context = s.pageContext
        val batches = TvSearchBudget.BatchHandoff()
        s.activeRetryHandoff?.close()
        s.activeRetryHandoff = batches
        val query = s.submitted
        val serial = s.searchSerial
        val lowRam = s.isLowRamTv()
        val tvDevice = s.a.isTvDevice()
        val stepCap = TvSearchBudget.pageStepCap(tvDevice, lowRam)
        val globalCap = TvSearchBudget.globalCap(tvDevice, lowRam)
        s.retrySource?.isEnabled = false
        s.emptyResult?.text = "正在重新搜索此源…"
        s.tvSearchBeam?.setSearching(true)
        val retryOwner = arrayOfNulls<SearchCoordinator>(1)
        val timeoutSec = s.a.prefs?.getInt(Prefs.SEARCH_TIMEOUT, 20) ?: 20
        retryOwner[0] = SearchCoordinator(
            { site, _ -> s.firstPage(context, site, query, batches, stepCap) },
            { site, videos, outcome ->
                s.a.ui?.post {
                    val ownsRetry = s.retryCoordinator === retryOwner[0]
                    if (ownsRetry) {
                        s.retryCoordinator?.close()
                        s.retryCoordinator = null
                    }
                    val valid = ownsRetry &&
                        !s.a.isFinishing && !s.a.isDestroyed &&
                        s.current() &&
                        serial == s.searchSerial &&
                        context != null &&
                        context.matches(s.a.config, s.a.privateMode, s.a.engineEpoch) &&
                        s.resultConfig == s.a.config &&
                        s.resultPrivateMode == s.a.privateMode &&
                        s.a.isSiteEnabledInMultiSource(site.key)
                    val accept = valid &&
                        (outcome == SearchCoordinator.Outcome.RESULT ||
                            outcome == SearchCoordinator.Outcome.EMPTY)
                    val pages = batches.take(site.key, accept)
                    batches.close()
                    if (s.activeRetryHandoff === batches) {
                        s.activeRetryHandoff = null
                    }
                    if (!valid) return@post
                    val retained = pages?.videos ?: videos
                    s.learnSearchTitlesDeferred(retained)
                    val effectiveOutcome =
                        if (outcome == SearchCoordinator.Outcome.RESULT && retained.isNullOrEmpty()) {
                            SearchCoordinator.Outcome.EMPTY
                        } else {
                            outcome
                        }
                    s.results[site.key] = GlobalSearchScreen.SourceResult(
                        site,
                        retained ?: emptyList(),
                        effectiveOutcome,
                        pages,
                    )
                    enforceBudgetAndTrackPeak(s, site.key, globalCap)
                    s.recount()
                    s.cacheResults()
                    s.updateStatus(s.sourceCount)
                    s.scheduleRender()
                }
            },
            Prefs.clampSearchTimeoutSeconds(timeoutSec) * 1000L,
            40000L,
            if (tvDevice) TvSearchPages.MAX_RESULTS else 24,
        )
        s.retryCoordinator = retryOwner[0]
        s.retryCoordinator?.start(Collections.singletonList(selectedSite), s.submitted)
    }

    private fun enforceBudgetAndTrackPeak(
        s: GlobalSearchScreen,
        siteKey: String,
        globalCap: Int,
    ) {
        val evicted = TvSearchBudget.enforceGlobalResultsCapByItems(
            s.results,
            s.activeFilter,
            siteKey,
            s.protectedBudgetItems(),
            globalCap,
        )
        val stored = s.results[siteKey]
        if (evicted || stored?.pages?.hasMore() == true) {
            s.globalBudgetCapped = true
        }
        if (evicted) s.pruneEvictedCards()
        val retainedNow = s.retainedVideoCount()
        if (retainedNow > s.peakRetainedVideos) {
            s.peakRetainedVideos = retainedNow
        }
    }
}
