// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.search.TvSearchBudget

import android.content.ComponentCallbacks2
import android.os.SystemClock
import android.view.View
import com.poixtig.kino.core.KinoSearchAggregator
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Search submission, state reset, and [SearchCoordinator] dispatch/result aggregation extracted
 * from [GlobalSearchScreen] with null-safe prefs/tvSourceCheck/site/ui guards.
 */
internal object KinoSearchSubmitAndCoordinator {

    @JvmStatic
    fun submitInternal(
        screen: GlobalSearchScreen,
        remember: Boolean,
        preserveFilter: String?,
        focusFirstOnResult: Boolean,
    ) {
        if (!screen.current() || screen.keyboard == null) return
        val a = screen.a
        val revision = a.multiSourceRevision()
        if (screen.imeDraft.composing()) {
            a.toast("请先在输入法确认组词")
            return
        }
        val pending = screen.pendingSearch
        if (pending != null) {
            a.ui?.removeCallbacks(pending)
            screen.pendingSearch = null
        }
        val rawQuery = screen.effectiveSearchTerm()
        if (TvSearchMatcher.isBlankQuery(rawQuery)) {
            screen.submitted = ""
            screen.pendingPaginationFocus = false
            screen.updateResultHeader()
            screen.status?.text = "请先输入片名；空关键词不会发起网络搜索。"
            screen.showHistory()
            if (screen.tvLeftCollapsed) screen.expandLeftPanel(true)
            return
        }
        val query = rawQuery.trim()
        val existingPageContext = screen.pageContext
        if (remember &&
            screen.coordinator != null &&
            query == screen.submitted &&
            revision == screen.searchMultiSourceRev &&
            screen.resultConfig === a.config &&
            screen.resultPrivateMode == a.privateMode &&
            existingPageContext != null &&
            existingPageContext.matches(a.config, a.privateMode, a.engineEpoch)
        ) {
            screen.saveHistory(query)
            screen.focusNewResults = true
            screen.focusRightPaneForSearch()
            screen.scheduleRender(true)
            return
        }

        screen.searchMultiSourceRev = revision
        GlobalSearchScreen.cache = null
        screen.cancelWork()
        screen.restoringResults = false
        screen.pendingPaginationFocus = false
        screen.resumeSyncNeeded = false
        screen.resumeResultsSyncNeeded = false
        val isTv = a.isTvDevice()
        val autoCollapseLeft =
            GlobalSearchScreen.shouldAutoCollapseLeftPanelOnSubmit(
                isTv,
                remember,
                focusFirstOnResult,
                true,
            )
        screen.focusNewResults = focusFirstOnResult || autoCollapseLeft
        screen.submitted = query
        PluginDialogStyler.watch(a)
        screen.resultConfig = a.config
        screen.resultPrivateMode = a.privateMode
        screen.resultTime = System.currentTimeMillis()
        if (remember) screen.saveHistory(query)
        screen.coordinator?.close()
        screen.results.clear()
        screen.clearCards()
        screen.displayed.clear()
        screen.displayedItems.clear()
        screen.deferredRerankPending = false
        screen.finished = 0
        screen.failed = 0
        screen.timedOut = 0
        screen.busy = 0
        screen.matched = 0
        screen.filterButtons.clear()
        screen.filterBgs.clear()
        screen.filterNames.clear()
        screen.renderedFilterLabels.clear()
        screen.renderedFilterStates.clear()
        screen.globalBudgetCapped = false
        screen.cacheDirty = false
        screen.lastCacheSnapshotMs = 0L
        screen.searchStartedMs = SystemClock.elapsedRealtime()
        screen.totalRenderUiMs = 0L
        screen.maxRenderUiMs = 0L
        screen.peakRetainedVideos = 0
        screen.peakInFlightImages = 0
        screen.searchSourceArrivals = 0
        screen.sourceCount = 0
        screen.lastAllCountKey = ""
        screen.lastAllCountValue = 0
        screen.sourceFilters?.removeAllViews()
        screen.shownLimit = if (isTv) GlobalSearchScreen.TV_INITIAL_SHOWN_LIMIT else Int.MAX_VALUE
        screen.searchSites.clear()
        screen.sourceScroll.clear()
        screen.sourceFocus.clear()
        screen.sourceLimits.clear()
        screen.sourceScrollPos.clear()
        screen.sourceScrollOffset.clear()

        val serial = ++screen.searchSerial
        val allAvailable = screen.collectAvailableSearchSites()
        screen.refreshGroupScopeButton(allAvailable)
        val groupSites = GlobalSearchScreen.filterSitesByGroup(allAvailable, screen.activeSearchGroup)
        val checker = a.tvSourceCheck
        val activeConfig = a.config
        val sources =
            if (isTv && checker != null && activeConfig != null) {
                checker.included(activeConfig, groupSites, TvSourceCheck.skipped(a.prefs))
            } else {
                groupSites
            }
        screen.excludedBySourceCheck = groupSites.size - sources.size
        val total = sources.size
        screen.sourceCount = total
        screen.searchSites.addAll(sources)

        screen.activeFilter = ""
        if (!preserveFilter.isNullOrEmpty()) {
            for (s in sources) {
                if (s != null && preserveFilter == s.key) {
                    screen.activeFilter = preserveFilter
                    break
                }
            }
        }

        screen.tvRecentScroll?.visibility = View.GONE
        screen.tvRecentContainer?.visibility = View.GONE
        screen.filterScrollView?.visibility = if (total > 0) View.VISIBLE else View.GONE

        screen.updateResultHeader()
        screen.renderFilters()
        if (total == 0) {
            screen.status?.text = screen.noSearchSourcesMessage()
            screen.renderResults()
            return
        }
        screen.status?.text =
            if (screen.activeSearchGroup.isEmpty()) {
                "正在搜索全部 $total 个来源…"
            } else {
                "正在搜索「${screen.activeSearchGroup}」分组 $total 个来源…"
            }
        screen.renderResults()
        if (autoCollapseLeft) {
            screen.focusRightPaneForSearch()
        }
        screen.userMovedRightPaneFocus = false

        startSources(screen, sources, query, serial)
    }

    @JvmStatic
    fun startSources(
        screen: GlobalSearchScreen,
        sources: List<Cms.Site>,
        query: String,
        serial: Int,
    ) {
        val a = screen.a
        val context = screen.pageContext
        if (!screen.current() ||
            serial != screen.searchSerial ||
            context == null ||
            !context.matches(a.config, a.privateMode, a.engineEpoch)
        ) {
            return
        }
        val batches = TvSearchBudget.BatchHandoff()
        screen.activeBatchHandoff?.close()
        screen.activeBatchHandoff = batches
        val total = screen.sourceCount
        val lowRam = screen.isLowRamTv()
        val tvDevice = a.isTvDevice()
        val globalCap = TvSearchBudget.globalCap(tvDevice, lowRam)
        val initialPerSource = TvSearchBudget.initialPerSourceCap(total, tvDevice, lowRam)
        val defaultThreads = if (tvDevice && !lowRam) 8 else 6
        val configuredThreads = a.prefs?.getInt(Prefs.SEARCH_THREADS, defaultThreads) ?: defaultThreads
        val effectiveThreads =
            GlobalSearchScreen.computeEffectiveSearchThreads(configuredThreads, tvDevice, lowRam)

        SearchCoordinator.onLowMemoryHook = Runnable {
            GlobalSearchScreen.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            ImmersivePoster.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
        SearchCoordinator.configureMaxPoolThreads(if (tvDevice) (if (lowRam) 12 else 16) else 16)
        SearchCoordinator.configureThreads(effectiveThreads)

        val configuredTimeoutSec = a.prefs?.getInt(Prefs.SEARCH_TIMEOUT, 20) ?: 20
        val rawSearchTimeoutMs = Prefs.clampSearchTimeoutSeconds(configuredTimeoutSec) * 1000L
        val effectiveSearchTimeoutMs =
            when {
                total >= 40 -> minOf(5500L, rawSearchTimeoutMs)
                sources.size > 3 -> minOf(6500L, rawSearchTimeoutMs)
                else -> rawSearchTimeoutMs
            }
        val effectiveSessionMs =
            SearchCoordinator.computeSessionTimeoutMs(
                sources.size,
                effectiveSearchTimeoutMs,
                effectiveThreads,
            )
        val latency = ConcurrentHashMap<String, Long>()
        val preferredSearchSite =
            if (screen.activeFilter.isEmpty()) {
                a.prefs?.getString(Prefs.SELECTED_SITE, "").orEmpty()
            } else {
                screen.activeFilter
            }
        val checker = a.tvSourceCheck
        val curConfig = a.config
        val baseDispatchOrder =
            if (tvDevice && checker != null && curConfig != null) {
                checker.prioritizeSearch(
                    curConfig,
                    a.privateMode,
                    a.engineEpoch,
                    sources,
                    preferredSearchSite,
                    SystemClock.elapsedRealtime(),
                )
            } else {
                sources
            }
        val dispatchOrder =
            KinoSearchAggregator.prioritizeHealthyFirst(baseDispatchOrder) { site -> site?.key }
        val sessionOwner = arrayOfNulls<SearchCoordinator>(1)
        val coord =
            SearchCoordinator(
                { site, _ ->
                    val started = SystemClock.elapsedRealtime()
                    try {
                        screen.firstPage(context, site, query, batches, initialPerSource)
                    } finally {
                        val siteKey = site?.key
                        if (siteKey != null) {
                            latency[siteKey] = 1L + SystemClock.elapsedRealtime() - started
                        }
                    }
                },
                { site, videos, outcome ->
                    a.ui?.post {
                        if (a.isFinishing || a.isDestroyed) {
                            batches.close()
                            if (screen.activeBatchHandoff === batches) {
                                screen.activeBatchHandoff = null
                            }
                            return@post
                        }
                        val siteKey = site?.key
                        val valid =
                            siteKey != null &&
                                screen.current() &&
                                serial == screen.searchSerial &&
                                context.matches(a.config, a.privateMode, a.engineEpoch) &&
                                screen.resultConfig === a.config &&
                                screen.resultPrivateMode == a.privateMode &&
                                a.isSiteEnabledInMultiSource(siteKey)
                        val accept =
                            valid &&
                                (outcome == SearchCoordinator.Outcome.RESULT ||
                                    outcome == SearchCoordinator.Outcome.EMPTY)
                        val pages = if (siteKey != null) batches.take(siteKey, accept) else null
                        if (!valid || siteKey == null) {
                            batches.close()
                            if (screen.activeBatchHandoff === batches) {
                                screen.activeBatchHandoff = null
                            }
                            return@post
                        }
                        if (tvDevice) {
                            val elapsedMs = latency.remove(siteKey) ?: 0L
                            a.tvSourceCheck?.recordSearchTiming(
                                site,
                                outcome,
                                elapsedMs,
                                SystemClock.elapsedRealtime(),
                            )
                            val healthyOutcome =
                                outcome == SearchCoordinator.Outcome.RESULT ||
                                    outcome == SearchCoordinator.Outcome.EMPTY
                            KinoSearchAggregator.recordSiteOutcome(
                                siteKey,
                                elapsedMs,
                                healthyOutcome,
                                outcome.name,
                            )
                        }
                        val firstRelevantBatch =
                            tvDevice &&
                                if (screen.activeFilter.isEmpty()) {
                                    screen.matched == 0
                                } else {
                                    screen.activeFilter == siteKey
                                }
                        val retained = if (pages != null) pages.videos else videos
                        screen.learnSearchTitlesDeferred(retained)
                        var effectiveOutcome = outcome
                        if (outcome == SearchCoordinator.Outcome.RESULT &&
                            retained.isNullOrEmpty()
                        ) {
                            effectiveOutcome = SearchCoordinator.Outcome.EMPTY
                        }
                        val source =
                            GlobalSearchScreen.SourceResult(
                                site,
                                retained ?: Collections.emptyList(),
                                effectiveOutcome,
                                pages,
                            )
                        screen.results[siteKey] = source
                        val evicted =
                            TvSearchBudget.enforceGlobalResultsCapByItems(
                                screen.results,
                                screen.activeFilter,
                                siteKey,
                                screen.protectedBudgetItems(),
                                globalCap,
                            )
                        val storedSource = screen.results[siteKey]
                        if (evicted || (storedSource?.pages != null && storedSource.pages.hasMore())) {
                            screen.globalBudgetCapped = true
                        }
                        if (evicted) screen.pruneEvictedCards()
                        screen.finished++
                        screen.searchSourceArrivals++
                        if (effectiveOutcome == SearchCoordinator.Outcome.RESULT &&
                            source.videos.isNotEmpty()
                        ) {
                            screen.matched++
                        }
                        if (effectiveOutcome == SearchCoordinator.Outcome.FAILED) screen.failed++
                        if (effectiveOutcome == SearchCoordinator.Outcome.TIMEOUT) screen.timedOut++
                        if (effectiveOutcome == SearchCoordinator.Outcome.BUSY) screen.busy++
                        val retainedNow = screen.retainedVideoCount()
                        if (retainedNow > screen.peakRetainedVideos) {
                            screen.peakRetainedVideos = retainedNow
                        }
                        val imgInFlight = ImageLoader.inFlightCount()
                        if (imgInFlight > screen.peakInFlightImages) {
                            screen.peakInFlightImages = imgInFlight
                        }
                        screen.cacheDirty = true
                        if (screen.finished >= total || evicted) {
                            screen.maybeCacheResults(true)
                            screen.updateStatus(total)
                        }
                        screen.scheduleRender(firstRelevantBatch && source.videos.isNotEmpty())
                        if (screen.finished >= total) {
                            batches.close()
                            if (screen.activeBatchHandoff === batches) {
                                screen.activeBatchHandoff = null
                            }
                            if (screen.coordinator === sessionOwner[0]) {
                                screen.coordinator?.close()
                                screen.coordinator = null
                            }
                            if (!a.privateMode) {
                                val elapsed = maxOf(0L, SystemClock.elapsedRealtime() - screen.searchStartedMs)
                                AppLog.i(
                                    "SearchDiag",
                                    "done serial=$serial sources=$total matched=${screen.matched}" +
                                        " failed=${screen.failed} timeout=${screen.timedOut}" +
                                        " busy=${screen.busy} retained=${screen.peakRetainedVideos}" +
                                        " capped=${screen.globalBudgetCapped}" +
                                        " uiMaxMs=${screen.maxRenderUiMs}" +
                                        " imgPeak=${screen.peakInFlightImages}" +
                                        " elapsedMs=$elapsed",
                                )
                            }
                        }
                    }
                },
                effectiveSearchTimeoutMs,
                effectiveSessionMs,
                if (tvDevice) TvSearchPages.MAX_RESULTS else 24,
            )
        sessionOwner[0] = coord
        screen.coordinator = coord
        coord.start(dispatchOrder, query)
    }
}
