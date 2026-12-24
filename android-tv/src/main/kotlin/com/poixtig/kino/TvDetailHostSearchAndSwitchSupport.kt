// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.HashSet
import java.util.Objects
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * In-place source candidate switching and concurrent multi-site pre-search orchestration
 * extracted from [TvDetailHost].
 */
internal object TvDetailHostSearchAndSwitchSupport {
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
        onFailedCallback: Runnable?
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
        val prevVideo = activeVideo[0]
        val prevSite = activeSite[0]
        val prevLine: Cms.Line? =
            if (TvDetailHost.hasPlayableLines(prevVideo)) {
                prevVideo.lines[
                    max(0, min(ui.getActiveInlineLineIndex(), prevVideo.lines.size - 1))
                ]
            } else {
                null
            }
        val prevEp = TvDetailHost.resolveActiveEpisode(prevLine, activeBookmark[0])
        val prevOv =
            if (prevSite != null && prevVideo != null) {
                SeriesScrapeStore.load(a, prevSite.key, prevVideo.id, prevVideo.title)
            } else {
                null
            }

        val applyTarget = MainActivity.Done<Cms.Video?> { loaded ->
            cand.detailLoading = false
            if (!valid.get() ||
                session.cancelled.get() ||
                activeSourceRequestSerial[0] != expectedSerial
            ) {
                return@Done
            }
            if (loaded != null) {
                if (!session.accepts(cand, loaded) || !TvDetailHost.sameEdition(prevVideo, loaded)) {
                    onFailedCallback?.run()
                    return@Done
                }
                TvDetailHost.mergeListingFallback(loaded, cand.listing)
                TvDetailHost.mergeListingFallback(loaded, prevVideo, false)
            }
            if (loaded != null &&
                loaded.hasPendingLinkNotice &&
                !Cms.hasReadyLines(loaded)
            ) {
                if (manualSelection && session.nextSameSite(cand) == null) {
                    a.open(MainActivity.Screen { a.detail(cand.site, cand.listing, loaded) }, true)
                } else {
                    onFailedCallback?.run()
                }
                return@Done
            }
            if (!TvDetailHost.hasPlayableLines(loaded) || loaded == null) {
                if (manualSelection && session.nextSameSite(cand) == null) {
                    a.toast("「" + SourceDisplayName.format(a, cand.site.name) + "」暂无可播放线路")
                }
                ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
                onFailedCallback?.run()
                return@Done
            }
            val targetOv = SeriesScrapeStore.load(a, cand.site.key, loaded.id, loaded.title)
            if (targetOv != null) {
                TvSeriesScrapeDialog.applyOverrideToVideo(loaded, targetOv)
            }
            cand.resolvedDetail = loaded
            val selected =
                TvDetailHost.SourceCandidate(
                    cand.site,
                    cand.listing,
                    loaded,
                    1000,
                    cand.latencyMs
                )
            session.upsert(selected)
            session.failedBindKeys?.remove(cand.key())
            TvDetailHost.publishAggregatedSource(a.engineEpoch, loaded.title, loaded, selected)
            TvDetailHost.publishAggregatedSource(
                a.engineEpoch,
                sessionQuery,
                session.queryWork,
                selected
            )
            val snapForCache = session.candidates(cand.site.key)
            val loadedKey = TvDetailHost.buildSessionSourceKey(a, loaded.title)
            val queryKey = TvDetailHost.buildSessionSourceKey(a, sessionQuery)
            if (loaded.title != null &&
                loaded.title.trim().isNotEmpty() &&
                loadedKey != queryKey
            ) {
                for (sc in snapForCache) {
                    TvDetailHost.publishAggregatedSource(a.engineEpoch, loaded.title, loaded, sc)
                }
            }

            activeSite[0] = cand.site
            activeVideo[0] = loaded
            val bm = TvDetailHost.findBookmark(a, cand.site, loaded)
            activeBookmark[0] = bm

            // Align line + episode cleanly with the previously selected line/episode
            val prefLine = a.prefs.getString(Prefs.PREFERRED_LINE, "")
            var targetLineIdx =
                TvDetailHost.readyLineIndex(
                    loaded.lines,
                    SourcePreferences.matchPreferredLineIndex(loaded.lines, prefLine)
                )
            val descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false)
            if (bm != null) {
                val bmSel = TvDetailHost.initialSelection(loaded, bm, prefLine, null, descending)
                targetLineIdx = bmSel[0]
                val bmLine = loaded.lines[targetLineIdx]
                val epCnt = bmLine?.episodes?.size ?: 0
                screen.selection.select(bmLine?.name ?: "", bmSel[1], epCnt)
            } else if (prevEp != null) {
                val targetLine = loaded.lines[targetLineIdx]
                val matchedEp =
                    TvSeriesScraper.findMatchingEpisodeAcrossSources(
                        loaded.title,
                        targetLine,
                        targetOv,
                        prevLine,
                        prevEp,
                        prevOv
                    )
                val epIdx =
                    if (matchedEp != null && targetLine?.episodes != null) {
                        max(0, targetLine.episodes.indexOf(matchedEp))
                    } else {
                        0
                    }
                val epCount = targetLine?.episodes?.size ?: 0
                val page = EpisodeSelection.pageFor(epIdx, epCount, descending)
                screen.selection.select(targetLine?.name ?: "", page, epCount)
            }

            val sel =
                TvDetailHost.initialSelection(loaded, bm, prefLine, screen.selection, descending)
            val activeLine = loaded.lines[sel[0]]
            val activeEp = TvDetailHost.resolveActiveEpisode(activeLine, bm)
            val fileCap = TvDetailScreen.formatEpisodeFileCaption(activeLine, activeEp)
            val histCap = TvDetailHost.formatHistoryCaption(a, bm, fileCap)

            ui.setLoadingStatus("")
            ui.setPreSearchStatus("")
            ui.updateSourceCandidates(snapForCache)
            ui.bindResolvedVideo(
                cand.site,
                loaded,
                bm,
                Favorites.contains(
                    a.prefs.getString(Prefs.FAVORITES, "[]"),
                    cand.site.key,
                    loaded.id
                ),
                TvDetailHost.primaryPlayLabel(bm),
                TvDetailHost.buildEpisodesButtonLabel(loaded, sel[0]),
                fileCap,
                histCap
            )
            TvDetailHost.bindSeasonPopupDiscovery(a, cand.site, loaded, ui)
            onBoundCallback?.run()
        }

        val cached = cand.effectiveVideo()
        if (Cms.hasReadyLines(cached)) {
            try {
                applyTarget.accept(cached)
            } catch (err: Exception) {
                cand.detailLoading = false
                AppLog.w("TvDetailHost", "applyTarget cached source failed", err)
                onFailedCallback?.run()
            }
        } else if (cand.listing == null ||
            cand.listing.id == null ||
            cand.listing.id.trim().isEmpty()
        ) {
            a.toast("「" + SourceDisplayName.format(a, cand.site.name) + "」缺少详情标识")
            ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
            onFailedCallback?.run()
        } else {
            cand.detailLoading = true
            ui.setLoadingStatus("正在切换至「" + SourceDisplayName.format(a, cand.site.name) + "」…")
            ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
            a.loadDetail(
                cand.site,
                cand.listing.id,
                applyTarget,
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
                            "「" +
                                SourceDisplayName.format(a, cand.site.name) +
                                "」加载失败：" +
                                a.message(err)
                        )
                    }
                    onFailedCallback?.run()
                }
            )
        }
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
        onBoundCallback: Runnable?
    ) {
        if (a == null ||
            ui == null ||
            session == null ||
            targetVideo == null ||
            query == null ||
            query.trim().isEmpty()
        ) {
            return
        }
        session.queryWork = targetVideo
        val cacheEpoch = a.engineEpoch
        var allSources =
            TvDetailHost.filterSitesBySubscription(
                TvDetailHost.collectUserSearchableSites(a),
                session.filterSubscriptionId
            )
        val activeKey =
            if (activeSite[0] != null && !TvCuratedHome.isCuratedSite(activeSite[0])) {
                activeSite[0].key
            } else {
                ""
            }
        val excludeKey = if (bindFirstPlayable) "" else activeKey
        val primaryKey =
            if (activeKey.isNotEmpty()) {
                activeKey
            } else {
                a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
            }
        if (bindFirstPlayable) {
            val rawAll = allSources
            val prioritized = TvDetailHost.cardSearchSites(a, rawAll, primaryKey)
            // Keep prioritized order (selected source first) and append any remaining searchable sites so
            // curated/hot items ALWAYS perform a full-source search rather than locking to only the selected source.
            val merged = ArrayList<Cms.Site>(rawAll.size)
            val seen = HashSet<String>(rawAll.size * 2)
            for (site in prioritized) {
                if (site != null && site.key != null && seen.add(site.key)) merged.add(site)
            }
            for (site in rawAll) {
                if (site != null && site.key != null && seen.add(site.key)) merged.add(site)
            }
            allSources = merged
        }
        val orderedSites =
            TvDetailHost.selectPreSearchSources(
                allSources,
                primaryKey,
                excludeKey,
                if (bindFirstPlayable) allSources.size else TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES
            )
        // Curated/hot cards search ALL available sources concurrently (with selected source prioritized first),
        // instead of stopping at the first 16 or closing on first bind.
        val firstBatchSize =
            if (bindFirstPlayable) orderedSites.size
            else min(TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES, orderedSites.size)
        val targetSites = orderedSites.subList(0, firstBatchSize)
        val remainingSites = orderedSites.subList(firstBatchSize, orderedSites.size)
        if (targetSites.isEmpty()) {
            val cur = session.snapshot(activeKey)
            ui.setPreSearchStatus(
                if (cur.isEmpty()) "当前仓库暂无可搜索片源" else "已聚合 ${cur.size} 个可播片源"
            )
            if (bindFirstPlayable && !detailBoundFlag[0] && cur.isEmpty()) {
                ui.play.isEnabled = false
                ui.play.text = "暂未匹配片源"
                ui.setLoadingStatus("当前仓库暂无可搜索片源，可切换其他仓库")
            }
            return
        }

        val inFlightAutoBindSerial = intArrayOf(-1)
        val failedBindKeys: MutableSet<String> = HashSet()
        val tryAutoBindNextRef = arrayOfNulls<Runnable>(1)
        val expandSearch = arrayOfNulls<Runnable>(1)
        val expanded = booleanArrayOf(false)
        val onBound = Runnable {
            val count = session.snapshot(activeSite[0]?.key).size
            if (session.completedCount < session.totalPlanned) {
                ui.setPreSearchStatus("已优先匹配，正在继续全源搜索 (${session.completedCount}/${session.totalPlanned})…")
            } else {
                ui.setPreSearchStatus(if (count == 0) "" else "已全源聚合 $count 个同名片源")
            }
            onBoundCallback?.run()
        }
        tryAutoBindNextRef[0] = Runnable {
            if (inFlightAutoBindSerial[0] >= 0 &&
                activeSourceRequestSerial[0] != inFlightAutoBindSerial[0]
            ) {
                inFlightAutoBindSerial[0] = -1
            }
            if (session.inFlightManualSerial >= 0 &&
                activeSourceRequestSerial[0] != session.inFlightManualSerial
            ) {
                session.inFlightManualSerial = -1
            }
            val autoBindInFlight =
                inFlightAutoBindSerial[0] >= 0 &&
                    activeSourceRequestSerial[0] == inFlightAutoBindSerial[0]
            val manualBindInFlight =
                session.inFlightManualSerial >= 0 &&
                    activeSourceRequestSerial[0] == session.inFlightManualSerial
            if (!bindFirstPlayable ||
                detailBoundFlag[0] ||
                autoBindInFlight ||
                manualBindInFlight ||
                !valid.get() ||
                session.cancelled.get() ||
                !TvCuratedHome.isCuratedSite(activeSite[0])
            ) {
                return@Runnable
            }
            val snap = session.candidates(activeSite[0]?.key)
            var nextCand: TvDetailHost.SourceCandidate? = null
            var primaryCand: TvDetailHost.SourceCandidate? = null
            for (c in snap) {
                if (c == null || c.site == null || c.site.key == null) continue
                if (failedBindKeys.contains(c.key())) continue
                if (primaryKey.isNotEmpty() && c.site.key == primaryKey) {
                    primaryCand = c
                    break
                }
                if (Cms.hasReadyLines(c.effectiveVideo()) && nextCand == null) {
                    nextCand = c
                } else if (nextCand == null) {
                    nextCand = c
                }
            }
            if (primaryCand != null) nextCand = primaryCand
            if (nextCand != null) {
                val chosenCand = nextCand
                val expectedAttemptSerial = activeSourceRequestSerial[0] + 1
                inFlightAutoBindSerial[0] = expectedAttemptSerial
                switchToSourceCandidateInPlace(
                    a,
                    ui,
                    screen,
                    valid,
                    session,
                    chosenCand,
                    activeSite,
                    activeVideo,
                    activeBookmark,
                    activeSourceRequestSerial,
                    query,
                    false,
                    {
                        if (inFlightAutoBindSerial[0] == expectedAttemptSerial) {
                            inFlightAutoBindSerial[0] = -1
                        }
                        detailBoundFlag[0] = true
                        onBound.run()
                    },
                    {
                        if (inFlightAutoBindSerial[0] == expectedAttemptSerial) {
                            inFlightAutoBindSerial[0] = -1
                        }
                        if (chosenCand.site != null && chosenCand.site.key != null) {
                            failedBindKeys.add(chosenCand.key())
                        }
                        if (!valid.get() ||
                            session.cancelled.get() ||
                            activeSourceRequestSerial[0] != expectedAttemptSerial
                        ) {
                            return@switchToSourceCandidateInPlace
                        }
                        tryAutoBindNextRef[0]?.run()
                    }
                )
            } else if (session.completedCount >= session.totalPlanned && !detailBoundFlag[0]) {
                if (!expanded[0] && remainingSites.isNotEmpty()) {
                    expandSearch[0]?.run()
                    return@Runnable
                }
                ui.play.isEnabled = false
                ui.play.text = "暂未匹配片源"
                ui.setLoadingStatus(
                    if (snap.isEmpty()) "已添加的片源中暂未找到《$query》" else "已匹配片源均暂无可用播放线路"
                )
            }
        }
        session.bindFirstPlayable = bindFirstPlayable
        session.detailBoundFlag = detailBoundFlag
        session.onAutoBindBoundCallback = onBound
        session.failedBindKeys = failedBindKeys
        session.retryAutoBindRef = tryAutoBindNextRef[0]

        session.totalPlanned = targetSites.size
        ui.setPreSearchStatus("正在并发匹配 ${targetSites.size} 个片源…")
        SearchCoordinator.configureThreads(
            max(
                4,
                min(
                    8,
                    a.prefs.getInt(
                        Prefs.SEARCH_THREADS,
                        TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY
                    )
                )
            )
        )
        val search = SearchCoordinator.Runner { site, q ->
            val t0 = System.nanoTime()
            val res =
                if (bindFirstPlayable) {
                    TvDetailHost.searchCardMatches(a, context, site, targetVideo, q)
                } else {
                    TvDetailHost.rankedSiteMatches(
                        site,
                        targetVideo,
                        TvNativeCheckClient.fetchPage(a, context, site, q, 1).videos
                    )
                }
            val elapsedMs = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0))
            if (site != null && site.key != null) {
                session.latencyBySiteKey[site.key] = elapsedMs
            }
            res
        }
        val onSource = SearchCoordinator.Listener { site, videos, _ ->
            a.ui.post {
                if (!valid.get() ||
                    session.cancelled.get() ||
                    !context.matches(a.config, a.privateMode, a.engineEpoch)
                ) {
                    return@post
                }
                if (expanded[0] && detailBoundFlag[0]) return@post
                session.completedCount++
                if (videos != null && videos.isNotEmpty()) {
                    val measured = session.latencyBySiteKey[site.key]
                    val latencyMs = measured ?: 0L
                    var candObj: TvDetailHost.SourceCandidate? = null
                    for (match in videos) {
                        val candidate =
                            TvDetailHost.SourceCandidate(
                                site,
                                match,
                                if (Cms.hasReadyLines(match)) match else null,
                                max(40, TvCuratedHome.scoreSourceMatch(targetVideo, match)),
                                latencyMs
                            )
                        if (session.upsert(candidate)) {
                            TvDetailHost.publishAggregatedSource(
                                cacheEpoch,
                                query,
                                targetVideo,
                                candidate
                            )
                            if (candObj == null) candObj = candidate
                        }
                    }
                    if (candObj != null) {
                        ui.updateSourceCandidates(session.snapshot(activeSite[0]?.key))
                        val autoBindInFlight =
                            inFlightAutoBindSerial[0] >= 0 &&
                                activeSourceRequestSerial[0] == inFlightAutoBindSerial[0]
                        val manualBindInFlight =
                            session.inFlightManualSerial >= 0 &&
                                activeSourceRequestSerial[0] == session.inFlightManualSerial
                        if (bindFirstPlayable &&
                            !detailBoundFlag[0] &&
                            !autoBindInFlight &&
                            !manualBindInFlight &&
                            TvCuratedHome.isCuratedSite(activeSite[0]) &&
                            (site == null ||
                                site.key == null ||
                                !failedBindKeys.contains(candObj.key()))
                        ) {
                            tryAutoBindNextRef[0]?.run()
                        } else if (!Cms.hasReadyLines(candObj.effectiveVideo()) &&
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
                                candObj,
                                activeSite
                            )
                        }
                    }
                }
                if (session.completedCount >= session.totalPlanned) {
                    val snap = session.snapshot(activeSite[0]?.key)
                    ui.setPreSearchStatus(
                        if (snap.isEmpty() &&
                            !detailBoundFlag[0] &&
                            bindFirstPlayable &&
                            !expanded[0] &&
                            remainingSites.isNotEmpty()
                        ) {
                            "正在继续匹配其他片源…"
                        } else if (snap.isEmpty()) {
                            "当前仓库暂未匹配到同名片源"
                        } else {
                            "已聚合 ${snap.size} 个同名片源"
                        }
                    )
                    val autoBindInFlightOnDone =
                        inFlightAutoBindSerial[0] >= 0 &&
                            activeSourceRequestSerial[0] == inFlightAutoBindSerial[0]
                    val manualBindInFlightOnDone =
                        session.inFlightManualSerial >= 0 &&
                            activeSourceRequestSerial[0] == session.inFlightManualSerial
                    if (bindFirstPlayable &&
                        !detailBoundFlag[0] &&
                        !autoBindInFlightOnDone &&
                        !manualBindInFlightOnDone
                    ) {
                        tryAutoBindNextRef[0]?.run()
                    }
                }
            }
        }
        expandSearch[0] = Runnable {
            expanded[0] = true
            session.coordinator?.close()
            session.totalPlanned = orderedSites.size
            ui.setLoadingStatus("正在继续匹配其余已启用片源…")
            ui.setPreSearchStatus("正在匹配其余 ${remainingSites.size} 个片源…")
            val requestMs = TvDetailHost.cardSearchRequestMs(a, remainingSites.size)
            val nextCoord =
                SearchCoordinator(
                    search,
                    onSource,
                    requestMs,
                    SearchCoordinator.computeSessionTimeoutMs(
                        remainingSites.size,
                        requestMs,
                        TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY
                    ),
                    8,
                    TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY
                )
            session.coordinator = nextCoord
            nextCoord.start(remainingSites, query)
        }
        val firstRequestMs: Long =
            if (bindFirstPlayable) {
                TvDetailHost.cardSearchRequestMs(a, targetSites.size).toLong()
            } else {
                TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS.toLong()
            }
        val firstSessionMs: Long =
            if (bindFirstPlayable) {
                min(22_000L, max(8_000L, ((targetSites.size + 5L) / 6L) * firstRequestMs + 2_500L))
            } else {
                TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS.toLong()
            }
        val coordinator =
            SearchCoordinator(
                search,
                onSource,
                firstRequestMs,
                firstSessionMs,
                8,
                TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY
            )
        session.coordinator = coordinator
        coordinator.start(targetSites, query)
    }
}
