// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import com.poixtig.kino.data.KinoFavoritesRepository
import java.util.HashSet
import java.util.Objects
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Coordinates in-place source candidate switching and concurrent multi-site pre-search for
 * [TvDetailHost].
 */
internal object TvDetailHostSearchAndSwitchSupport {
    private const val PRIMARY_BIND_GRACE_MS = 1_200L
    @JvmStatic
    fun switchToSourceCandidateInPlace(
        a: MainActivity?,
        ui: TvDetailScreen?,
        screen: MainActivity.Screen,
        valid: TvDetailHost.Valid,
        session: TvDetailHost.PreSearchSession,
        cand: TvDetailHost.SourceCandidate?,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        activeSourceRequestSerial: IntArray,
        sessionQuery: String?,
        manualSelection: Boolean,
        onBoundCallback: Runnable?,
        onFailedCallback: Runnable?,
    ) {
        if (a == null || ui == null || !valid.get() || cand == null || cand.site == null) {
            onFailedCallback?.run()
            return
        }
        val expectedSerial = ++activeSourceRequestSerial[0]
        if (Objects.equals(cand.site.key, activeSite[0]?.key) &&
            Cms.hasReadyLines(activeVideo[0]) &&
            cand.listing != null &&
            Objects.equals(cand.listing.id, activeVideo[0]?.id)
        ) {
            onBoundCallback?.run()
            return
        }

        val previousVideo = activeVideo[0]
        val previousSite = activeSite[0]
        val previousLine: Cms.Line? =
            if (TvDetailHost.hasPlayableLines(previousVideo)) {
                val clamped =
                    max(0, min(ui.getActiveInlineLineIndex(), previousVideo.lines.size - 1))
                previousVideo.lines[clamped]
            } else {
                null
            }
        val previousEpisode = TvDetailHost.resolveActiveEpisode(previousLine, activeBookmark[0])
        val previousOverride =
            if (previousSite != null && previousVideo != null) {
                SeriesScrapeStore.load(a, previousSite.key, previousVideo.id, previousVideo.title)
            } else {
                null
            }

        val applyResolved = MainActivity.Done<Cms.Video?> { loaded ->
            cand.detailLoading = false
            if (!valid.get() ||
                session.cancelled.get() ||
                activeSourceRequestSerial[0] != expectedSerial
            ) {
                return@Done
            }
            if (loaded != null) {
                if (!session.accepts(cand, loaded) ||
                    !TvDetailHost.sameEdition(previousVideo, loaded)
                ) {
                    onFailedCallback?.run()
                    return@Done
                }
                TvDetailHost.mergeListingFallback(loaded, cand.listing)
                TvDetailHost.mergeListingFallback(loaded, previousVideo, false)
            }
            if (loaded != null && loaded.hasPendingLinkNotice && !Cms.hasReadyLines(loaded)) {
                if (manualSelection && session.nextSameSite(cand) == null) {
                    a.open(MainActivity.Screen { a.detail(cand.site, cand.listing, loaded) }, true)
                } else {
                    onFailedCallback?.run()
                }
                return@Done
            }
            if (loaded == null || !TvDetailHost.hasPlayableLines(loaded)) {
                if (manualSelection && session.nextSameSite(cand) == null) {
                    a.toast("「${SourceDisplayName.format(a, cand.site.name)}」暂无可播放线路")
                }
                ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
                onFailedCallback?.run()
                return@Done
            }

            val targetOverride = SeriesScrapeStore.load(a, cand.site.key, loaded.id, loaded.title)
            val effectiveOverride = targetOverride ?: previousOverride
            if (effectiveOverride != null) {
                TvSeriesScrapeDialog.applyOverrideToVideo(loaded, effectiveOverride)
                ui.lockedScrapeOverride = effectiveOverride
            }
            TvDetailHost.cacheResolvedDetail(a, cand.site, loaded)
            cand.resolvedDetail = loaded
            val selectedCandidate =
                TvDetailHost.SourceCandidate(
                    cand.site,
                    cand.listing,
                    loaded,
                    1000,
                    cand.latencyMs,
                )
            session.upsert(selectedCandidate)
            session.failedBindKeys?.remove(cand.key())
            TvDetailHost.publishAggregatedSource(
                a.engineEpoch,
                loaded.title,
                loaded,
                selectedCandidate,
            )
            TvDetailHost.publishAggregatedSource(
                a.engineEpoch,
                sessionQuery,
                session.queryWork,
                selectedCandidate,
            )

            val candidateSnapshot = session.candidates(cand.site.key)
            val loadedTitleKey = TvDetailHost.buildSessionSourceKey(a, loaded.title)
            val queryTitleKey = TvDetailHost.buildSessionSourceKey(a, sessionQuery)
            if (!loaded.title.isNullOrBlank() && loadedTitleKey != queryTitleKey) {
                for (sc in candidateSnapshot) {
                    TvDetailHost.publishAggregatedSource(a.engineEpoch, loaded.title, loaded, sc)
                }
            }

            activeSite[0] = cand.site
            activeVideo[0] = loaded
            val bookmark = TvDetailHost.findBookmark(a, cand.site, loaded)
            activeBookmark[0] = bookmark

            val preferredLine = a.prefs.getString(Prefs.PREFERRED_LINE, "")
            val descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false)
            var lineIdx =
                TvDetailHost.readyLineIndex(
                    loaded.lines,
                    SourcePreferences.matchPreferredLineIndex(loaded.lines, preferredLine),
                )
            if (bookmark != null) {
                val bmSel =
                    TvDetailHost.initialSelection(loaded, bookmark, preferredLine, null, descending)
                lineIdx = bmSel[0]
                val bmLine = loaded.lines[lineIdx]
                screen.selection.select(bmLine?.name ?: "", bmSel[1], bmLine?.episodes?.size ?: 0)
            } else if (previousEpisode != null) {
                val targetLine = loaded.lines[lineIdx]
                val matched =
                    TvSeriesScraper.findMatchingEpisodeAcrossSources(
                        loaded.title,
                        targetLine,
                        effectiveOverride,
                        previousLine,
                        previousEpisode,
                        previousOverride,
                    )
                val epIndex =
                    if (matched != null && targetLine?.episodes != null) {
                        max(0, targetLine.episodes.indexOf(matched))
                    } else {
                        0
                    }
                val epCount = targetLine?.episodes?.size ?: 0
                val page = EpisodeSelection.pageFor(epIndex, epCount, descending)
                screen.selection.select(targetLine?.name ?: "", page, epCount)
            }

            val selection =
                TvDetailHost.initialSelection(
                    loaded,
                    bookmark,
                    preferredLine,
                    screen.selection,
                    descending,
                )
            val currentLine = loaded.lines[selection[0]]
            val currentEp = TvDetailHost.resolveActiveEpisode(currentLine, bookmark)
            val fileCaption = TvDetailScreen.formatEpisodeFileCaption(currentLine, currentEp)
            val historyCaption = TvDetailHost.formatHistoryCaption(a, bookmark, fileCaption)

            ui.setLoadingStatus("")
            ui.setPreSearchStatus("")
            ui.updateSourceCandidates(candidateSnapshot)
            ui.bindResolvedVideo(
                cand.site,
                loaded,
                bookmark,
                KinoFavoritesRepository.contains(a, cand.site.key, loaded.id),
                TvDetailHost.primaryPlayLabel(bookmark),
                TvDetailHost.buildEpisodesButtonLabel(loaded, selection[0]),
                fileCaption,
                historyCaption,
            )
            TvDetailHost.bindSeasonPopupDiscovery(a, cand.site, loaded, ui)
            onBoundCallback?.run()
        }

        val cachedVideo = cand.effectiveVideo()
        if (Cms.hasReadyLines(cachedVideo)) {
            try {
                applyResolved.accept(cachedVideo)
            } catch (err: Exception) {
                cand.detailLoading = false
                AppLog.w("TvDetailHost", "applyTarget cached source failed", err)
                onFailedCallback?.run()
            }
            return
        }

        if (cand.listing == null || cand.listing.id.isNullOrBlank()) {
            a.toast("「${SourceDisplayName.format(a, cand.site.name)}」缺少详情标识")
            ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
            onFailedCallback?.run()
            return
        }

        cand.detailLoading = true
        ui.setLoadingStatus("正在切换至「${SourceDisplayName.format(a, cand.site.name)}」…")
        ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
        a.loadDetail(
            cand.site,
            cand.listing.id,
            applyResolved,
            { err ->
                cand.detailLoading = false
                if (!valid.get() ||
                    session.cancelled.get() ||
                    activeSourceRequestSerial[0] != expectedSerial
                ) {
                    return@loadDetail
                }
                ui.setLoadingStatus("")
                ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
                if (manualSelection && session.nextSameSite(cand) == null) {
                    a.toast(
                        "「${SourceDisplayName.format(a, cand.site.name)}」加载失败：${a.message(err)}",
                    )
                }
                onFailedCallback?.run()
            },
        )
    }

    @JvmStatic
    fun startConcurrentPreSearch(
        a: MainActivity?,
        ui: TvDetailScreen?,
        valid: TvDetailHost.Valid,
        context: TvSearchContext,
        targetVideo: Cms.Video?,
        query: String?,
        session: TvDetailHost.PreSearchSession?,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        screen: MainActivity.Screen,
        bindFirstPlayable: Boolean,
        detailBoundFlag: BooleanArray,
        activeSourceRequestSerial: IntArray,
        onBoundCallback: Runnable?,
    ) {
        if (a == null ||
            ui == null ||
            session == null ||
            targetVideo == null ||
            query.isNullOrBlank()
        ) {
            return
        }

        session.queryWork = targetVideo
        val cacheEpoch = a.engineEpoch
        var candidateSources =
            TvDetailHost.filterSitesBySubscription(
                TvDetailHost.collectUserSearchableSites(a),
                session.filterSubscriptionId,
            )
        val activeKey =
            if (activeSite[0] != null && !TvCuratedHome.isCuratedSite(activeSite[0])) {
                activeSite[0].key
            } else {
                ""
            }
        val excludeKey = if (bindFirstPlayable) "" else activeKey
        val primaryKey =
            activeKey.ifEmpty { a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: "" }
        val primarySiteKeys = LinkedHashSet<String>()
        for (s in candidateSources) {
            val k = s.key?.trim().orEmpty()
            if (k.isNotEmpty() && SourcePreferences.isPrimary(a, s)) {
                primarySiteKeys.add(k)
            }
        }
        if (primaryKey.isNotEmpty()) {
            primarySiteKeys.add(primaryKey)
        }

        if (bindFirstPlayable) {
            val rawSources = candidateSources
            val prioritized = TvDetailHost.cardSearchSites(a, rawSources, primaryKey)
            val merged = ArrayList<Cms.Site>(rawSources.size)
            val seenKeys = HashSet<String>(rawSources.size * 2)
            // Always keep user-pinned primary sources at the very front before speed-sorted peers
            for (site in rawSources) {
                val k = site.key
                if (k != null && SourcePreferences.isPrimary(a, site) && seenKeys.add(k)) {
                    merged.add(site)
                }
            }
            for (site in prioritized) {
                if (site != null && site.key != null && seenKeys.add(site.key)) merged.add(site)
            }
            for (site in rawSources) {
                if (site != null && site.key != null && seenKeys.add(site.key)) merged.add(site)
            }
            candidateSources = merged
        }

        val orderedSites =
            KinoDetailSourceSelectionAndRecovery.selectPreSearchSources(
                candidateSources,
                primarySiteKeys,
                excludeKey,
                if (bindFirstPlayable) {
                    candidateSources.size
                } else {
                    TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES
                },
            )
        val initialBatchCount =
            if (bindFirstPlayable) {
                orderedSites.size
            } else {
                min(TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES, orderedSites.size)
            }
        val firstBatch = orderedSites.subList(0, initialBatchCount)
        val overflowBatch = orderedSites.subList(initialBatchCount, orderedSites.size)

        if (firstBatch.isEmpty()) {
            val existing = session.snapshot(activeKey)
            ui.setPreSearchStatus(
                if (existing.isEmpty()) "当前仓库暂无可搜索片源" else "已聚合 ${existing.size} 个可播片源",
            )
            if (bindFirstPlayable && !detailBoundFlag[0] && existing.isEmpty()) {
                ui.play.isEnabled = false
                ui.play.text = "暂未匹配片源"
                ui.setLoadingStatus("当前仓库暂无可搜索片源，可切换其他仓库")
            }
            return
        }

        val inFlightAutoSerial = intArrayOf(-1)
        val failedBindKeys: MutableSet<String> = HashSet()
        val autoBindNextRef = arrayOfNulls<Runnable>(1)
        val expandSearchRef = arrayOfNulls<Runnable>(1)
        val expanded = booleanArrayOf(false)
        val pendingPrimaryKeys = HashSet<String>()
        if (bindFirstPlayable) {
            for (s in firstBatch) {
                val k = s.key?.trim().orEmpty()
                if (k.isNotEmpty() && SourcePreferences.isPrimary(a, s)) {
                    pendingPrimaryKeys.add(k)
                }
            }
        }
        val searchStartMs = SystemClock.elapsedRealtime()
        val primaryGraceExpired = booleanArrayOf(pendingPrimaryKeys.isEmpty())
        val autoBoundPrimaryRank = intArrayOf(Int.MAX_VALUE)
        val manualSwitchSeen = booleanArrayOf(false)

        fun isBindBusy(): Boolean {
            if (session.inFlightManualSerial >= 0) {
                manualSwitchSeen[0] = true
            }
            val autoBusy =
                inFlightAutoSerial[0] >= 0 && activeSourceRequestSerial[0] == inFlightAutoSerial[0]
            val manualBusy =
                session.inFlightManualSerial >= 0 &&
                    activeSourceRequestSerial[0] == session.inFlightManualSerial
            return autoBusy || manualBusy
        }

        fun pickBestAutoCandidate(
            candidates: List<TvDetailHost.SourceCandidate?>,
            maxAllowedRank: Int,
        ): Pair<TvDetailHost.SourceCandidate, Int>? {
            var bestPrimary: TvDetailHost.SourceCandidate? = null
            var bestPrimaryRank = Int.MAX_VALUE
            var selectedFallback: TvDetailHost.SourceCandidate? = null
            var fallbackCandidate: TvDetailHost.SourceCandidate? = null
            for (cand in candidates) {
                if (cand == null || cand.site == null || cand.site.key == null) continue
                if (failedBindKeys.contains(cand.key())) continue
                val rank = SourcePreferences.primaryRank(a, cand.site)
                if (rank < bestPrimaryRank) {
                    bestPrimaryRank = rank
                    bestPrimary = cand
                }
                if (selectedFallback == null && primaryKey.isNotEmpty() && cand.site.key == primaryKey) {
                    selectedFallback = cand
                }
                if (fallbackCandidate == null) {
                    fallbackCandidate = cand
                }
            }
            if (bestPrimary != null && bestPrimaryRank < maxAllowedRank) {
                return bestPrimary to bestPrimaryRank
            }
            if (maxAllowedRank < Int.MAX_VALUE) {
                // Only upgrade an already-bound detail page when a strictly higher-priority pinned primary source arrives.
                return null
            }
            val chosen = bestPrimary ?: selectedFallback ?: fallbackCandidate ?: return null
            val chosenRank = if (chosen === bestPrimary) bestPrimaryRank else Int.MAX_VALUE
            return chosen to chosenRank
        }

        val onAutoBound = Runnable {
            val count = session.snapshot(activeSite[0]?.key).size
            if (session.completedCount < session.totalPlanned) {
                ui.setPreSearchStatus(
                    "已优先匹配，正在继续全源搜索 (${session.completedCount}/${session.totalPlanned})…",
                )
            } else {
                ui.setPreSearchStatus(if (count == 0) "" else "已全源聚合 $count 个同名片源")
            }
            onBoundCallback?.run()
        }

        autoBindNextRef[0] = Runnable {
            if (inFlightAutoSerial[0] >= 0 &&
                activeSourceRequestSerial[0] != inFlightAutoSerial[0]
            ) {
                inFlightAutoSerial[0] = -1
            }
            if (session.inFlightManualSerial >= 0) {
                manualSwitchSeen[0] = true
                if (activeSourceRequestSerial[0] != session.inFlightManualSerial) {
                    session.inFlightManualSerial = -1
                }
            }
            if (!bindFirstPlayable ||
                isBindBusy() ||
                manualSwitchSeen[0] ||
                !valid.get() ||
                session.cancelled.get()
            ) {
                return@Runnable
            }
            val upgradingBound = detailBoundFlag[0]
            if (!upgradingBound && !TvCuratedHome.isCuratedSite(activeSite[0])) {
                return@Runnable
            }
            if (upgradingBound && autoBoundPrimaryRank[0] <= 0) {
                return@Runnable
            }

            val candidates = session.candidates(activeSite[0]?.key)
            val maxAllowedRank = if (upgradingBound) autoBoundPrimaryRank[0] else Int.MAX_VALUE
            val picked = pickBestAutoCandidate(candidates, maxAllowedRank)

            if (picked != null) {
                val (chosen, chosenRank) = picked
                val waitingForPrimary =
                    !upgradingBound &&
                        chosenRank == Int.MAX_VALUE &&
                        pendingPrimaryKeys.isNotEmpty() &&
                        !primaryGraceExpired[0] &&
                        (SystemClock.elapsedRealtime() - searchStartMs) < PRIMARY_BIND_GRACE_MS
                if (waitingForPrimary) {
                    ui.setPreSearchStatus("正在优先等待已设定的主源响应…")
                    return@Runnable
                }
                val attemptSerial = activeSourceRequestSerial[0] + 1
                inFlightAutoSerial[0] = attemptSerial
                switchToSourceCandidateInPlace(
                    a,
                    ui,
                    screen,
                    valid,
                    session,
                    chosen,
                    activeSite,
                    activeVideo,
                    activeBookmark,
                    activeSourceRequestSerial,
                    query,
                    false,
                    {
                        if (inFlightAutoSerial[0] == attemptSerial) inFlightAutoSerial[0] = -1
                        detailBoundFlag[0] = true
                        if (chosenRank < autoBoundPrimaryRank[0]) {
                            autoBoundPrimaryRank[0] = chosenRank
                        }
                        onAutoBound.run()
                    },
                    {
                        if (inFlightAutoSerial[0] == attemptSerial) inFlightAutoSerial[0] = -1
                        if (chosen.site != null && chosen.site.key != null) {
                            failedBindKeys.add(chosen.key())
                        }
                        if (!valid.get() ||
                            session.cancelled.get() ||
                            activeSourceRequestSerial[0] != attemptSerial
                        ) {
                            return@switchToSourceCandidateInPlace
                        }
                        autoBindNextRef[0]?.run()
                    },
                )
            } else if (session.completedCount >= session.totalPlanned && !detailBoundFlag[0]) {
                if (!expanded[0] && overflowBatch.isNotEmpty()) {
                    expandSearchRef[0]?.run()
                    return@Runnable
                }
                ui.play.isEnabled = false
                ui.play.text = "暂未匹配片源"
                ui.setLoadingStatus(
                    if (candidates.isEmpty()) {
                        "已添加的片源中暂未找到《$query》"
                    } else {
                        "已匹配片源均暂无可用播放线路"
                    },
                )
            }
        }

        if (pendingPrimaryKeys.isNotEmpty()) {
            a.ui.postDelayed(
                {
                    if (a.isFinishing || a.isDestroyed || !valid.get() || session.cancelled.get()) {
                        return@postDelayed
                    }
                    primaryGraceExpired[0] = true
                    if (!detailBoundFlag[0] && !isBindBusy()) {
                        autoBindNextRef[0]?.run()
                    }
                },
                PRIMARY_BIND_GRACE_MS,
            )
        }

        session.bindFirstPlayable = bindFirstPlayable
        session.detailBoundFlag = detailBoundFlag
        session.onAutoBindBoundCallback = onAutoBound
        session.failedBindKeys = failedBindKeys
        session.retryAutoBindRef = autoBindNextRef[0]
        session.totalPlanned = firstBatch.size

        ui.setPreSearchStatus("正在并发匹配 ${firstBatch.size} 个片源…")
        val threadPref =
            a.prefs.getInt(Prefs.SEARCH_THREADS, TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY)
        SearchCoordinator.configureThreads(max(4, min(8, threadPref)))

        val runner = SearchCoordinator.Runner { site, q ->
            val startNs = System.nanoTime()
            val matches =
                if (bindFirstPlayable) {
                    TvDetailHost.searchCardMatches(a, context, site, targetVideo, q)
                } else {
                    TvDetailHost.rankedSiteMatches(
                        site,
                        targetVideo,
                        TvNativeCheckClient.fetchPage(a, context, site, q, 1).videos,
                    )
                }
            val elapsedMs = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs))
            if (site != null && site.key != null) {
                session.latencyBySiteKey[site.key] = elapsedMs
            }
            matches
        }

        val listener = SearchCoordinator.Listener { site, videos, _ ->
            a.ui.post {
                if (!valid.get() ||
                    session.cancelled.get() ||
                    !context.matches(a.config, a.privateMode, a.engineEpoch)
                ) {
                    return@post
                }
                if (expanded[0] && detailBoundFlag[0]) return@post
                session.completedCount++
                val completedKey = site?.key?.trim().orEmpty()
                val wasPendingPrimary = completedKey.isNotEmpty() && pendingPrimaryKeys.remove(completedKey)

                if (!videos.isNullOrEmpty()) {
                    val latencyMs = session.latencyBySiteKey[site.key] ?: 0L
                    var firstInserted: TvDetailHost.SourceCandidate? = null
                    for (match in videos) {
                        val candidate =
                            TvDetailHost.SourceCandidate(
                                site,
                                match,
                                if (Cms.hasReadyLines(match)) match else null,
                                max(40, TvCuratedHome.scoreSourceMatch(targetVideo, match)),
                                latencyMs,
                            )
                        if (session.upsert(candidate)) {
                            TvDetailHost.publishAggregatedSource(
                                cacheEpoch,
                                query,
                                targetVideo,
                                candidate,
                            )
                            if (firstInserted == null) firstInserted = candidate
                        }
                    }
                    if (firstInserted != null) {
                        ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
                        val incomingRank = SourcePreferences.primaryRank(a, site)
                        val canInitialBind =
                            !detailBoundFlag[0] && TvCuratedHome.isCuratedSite(activeSite[0])
                        val canUpgradeToPrimary =
                            detailBoundFlag[0] &&
                                !manualSwitchSeen[0] &&
                                incomingRank < autoBoundPrimaryRank[0]
                        if (bindFirstPlayable &&
                            (canInitialBind || canUpgradeToPrimary) &&
                            !isBindBusy() &&
                            (site == null ||
                                site.key == null ||
                                !failedBindKeys.contains(firstInserted.key()))
                        ) {
                            autoBindNextRef[0]?.run()
                        } else if (!Cms.hasReadyLines(firstInserted.effectiveVideo()) &&
                            session.detailPrefetchedCount < TvDetailHost.INLINE_DETAIL_PREFETCH_CAP
                        ) {
                            session.detailPrefetchedCount++
                            TvDetailHost.prefetchCandidateDetail(
                                a,
                                ui,
                                valid,
                                context,
                                cacheEpoch,
                                query,
                                session,
                                firstInserted,
                                activeSite,
                            )
                        }
                    }
                }

                if (wasPendingPrimary && pendingPrimaryKeys.isEmpty()) {
                    primaryGraceExpired[0] = true
                    if (bindFirstPlayable && !detailBoundFlag[0] && !isBindBusy()) {
                        autoBindNextRef[0]?.run()
                    }
                }

                if (session.completedCount >= session.totalPlanned) {
                    val snap = session.snapshot(activeSite[0]?.key)
                    ui.setPreSearchStatus(
                        when {
                            snap.isEmpty() &&
                                !detailBoundFlag[0] &&
                                bindFirstPlayable &&
                                !expanded[0] &&
                                overflowBatch.isNotEmpty() -> "正在继续匹配其他片源…"
                            snap.isEmpty() -> "当前仓库暂未匹配到同名片源"
                            else -> "已聚合 ${snap.size} 个同名片源"
                        },
                    )
                    if (bindFirstPlayable && !detailBoundFlag[0] && !isBindBusy()) {
                        autoBindNextRef[0]?.run()
                    }
                }
            }
        }

        expandSearchRef[0] = Runnable {
            expanded[0] = true
            session.coordinator?.close()
            session.totalPlanned = orderedSites.size
            ui.setLoadingStatus("正在继续匹配其余已启用片源…")
            ui.setPreSearchStatus("正在匹配其余 ${overflowBatch.size} 个片源…")
            val requestMs = TvDetailHost.cardSearchRequestMs(a, overflowBatch.size)
            val nextCoordinator =
                SearchCoordinator(
                    runner,
                    listener,
                    requestMs,
                    SearchCoordinator.computeSessionTimeoutMs(
                        overflowBatch.size,
                        requestMs,
                        TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY,
                    ),
                    8,
                    TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY,
                )
            session.coordinator = nextCoordinator
            nextCoordinator.start(overflowBatch, query)
        }

        val initialRequestMs =
            if (bindFirstPlayable) {
                TvDetailHost.cardSearchRequestMs(a, firstBatch.size).toLong()
            } else {
                TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS.toLong()
            }
        val initialSessionMs =
            if (bindFirstPlayable) {
                min(22_000L, max(8_000L, ((firstBatch.size + 5L) / 6L) * initialRequestMs + 2_500L))
            } else {
                TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS.toLong()
            }
        val coordinator =
            SearchCoordinator(
                runner,
                listener,
                initialRequestMs,
                initialSessionMs,
                8,
                TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY,
            )
        session.coordinator = coordinator
        coordinator.start(firstBatch, query)
    }
}
