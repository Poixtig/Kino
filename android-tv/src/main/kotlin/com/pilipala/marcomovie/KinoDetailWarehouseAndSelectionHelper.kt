// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Collections

/**
 * Initial line/page selection and warehouse switcher / sub-filter pre-search helpers
 * extracted from [TvDetailHost].
 */
internal object KinoDetailWarehouseAndSelectionHelper {

    @JvmStatic
    fun initialSelection(
        video: Cms.Video?,
        bookmark: WatchHistory.Entry?,
        preferred: String?,
        saved: EpisodeSelection?,
        descending: Boolean
    ): IntArray {
        val lines = video?.lines
        if (lines.isNullOrEmpty()) {
            return intArrayOf(0, 0)
        }
        var page = 0
        val matchedPref = SourcePreferences.matchPreferredLineIndex(lines, preferred)
        var line = TvDetailHost.readyLineIndex(lines, matchedPref).coerceIn(0, lines.size - 1)
        val preferReady = KinoDetailMatchingPolicy.readyLine(lines[line])
        if (bookmark != null) {
            for (i in lines.indices) {
                val candidate = lines[i] ?: continue
                if (candidate.name == null ||
                    candidate.name != bookmark.line ||
                    (preferReady && !KinoDetailMatchingPolicy.readyLine(candidate))
                ) {
                    continue
                }
                line = i
                val episodes = candidate.episodes
                if (episodes != null && episodes.isNotEmpty()) {
                    var foundIdx = -1
                    val bmEpNum = TvSeriesScraper.extractEpisodeNumber(bookmark.episode)
                    for (n in episodes.indices) {
                        val ep = episodes[n]
                        if (ep != null && ep.name == bookmark.episode) {
                            foundIdx = n
                            break
                        }
                    }
                    if (foundIdx < 0 && bmEpNum > 0) {
                        for (n in episodes.indices) {
                            val ep = episodes[n]
                            if (ep != null &&
                                TvSeriesScraper.extractEpisodeNumber(ep.name) == bmEpNum
                            ) {
                                foundIdx = n
                                break
                            }
                        }
                    }
                    if (foundIdx >= 0) {
                        val orderedIdx = if (descending) episodes.size - 1 - foundIdx else foundIdx
                        page = orderedIdx / EpisodeSelection.pageSizeFor(episodes.size)
                    }
                }
                break
            }
        }
        if (saved != null && saved.selected) {
            for (i in lines.indices) {
                val candidate = lines[i] ?: continue
                if (candidate.name != null &&
                    candidate.name == saved.line &&
                    (!preferReady || KinoDetailMatchingPolicy.readyLine(candidate))
                ) {
                    line = i
                    val epCount = candidate.episodes?.size ?: 0
                    page = EpisodeSelection.boundPage(saved.page, epCount)
                    break
                }
            }
        }
        return intArrayOf(line, page)
    }

    @JvmStatic
    fun showWarehouseSwitcher(
        a: MainActivity?,
        ui: TvV17DetailScreen,
        screen: MainActivity.Screen,
        contextRef: Array<TvSearchContext?>,
        valid: TvDetailHost.Valid,
        sessionRef: Array<TvDetailHost.PreSearchSession?>,
        sessionSerialRef: IntArray,
        activeSourceRequestSerial: IntArray,
        activeSite: Array<Cms.Site?>,
        activeVideo: Array<Cms.Video?>,
        activeBookmark: Array<WatchHistory.Entry?>,
        query: String
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || !valid.get()) return
        val msStore = a.multiSourceStore
        val cfgStore = a.configStore
        if (msStore == null || cfgStore == null || a.worker == null || a.ui == null) {
            a.toast("当前模式不支持切换仓库")
            return
        }
        try {
            a.worker.execute {
                val options: List<TvMultiSourceStore.WarehouseOption> = try {
                    val lib = ConfigLibrary(cfgStore.directory)
                    msStore.listSwitchableWarehouses(lib, a.config)
                } catch (_: Throwable) {
                    Collections.emptyList()
                }
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || !valid.get()) return@post
                    if (options.isEmpty()) {
                        a.toast("当前没有可切换的多仓订阅或子仓库")
                        return@post
                    }
                    val curFilterSub = sessionRef[0]?.filterSubscriptionId ?: ""
                    val labels = arrayOfNulls<String>(options.size + 1)
                    labels[0] = (if (curFilterSub.isEmpty()) "● " else "") +
                        "全部聚合（聚合全部已启用仓库 · 默认）"
                    for (i in options.indices) {
                        val opt = options[i]
                        val isSelectedSub =
                            opt.kind == TvMultiSourceStore.WarehouseOption.KIND_SUBSCRIPTION &&
                                curFilterSub.isNotEmpty() &&
                                curFilterSub == opt.subscriptionId
                        val prefix = when {
                            isSelectedSub -> "● "
                            curFilterSub.isEmpty() && opt.current -> "◦ "
                            else -> ""
                        }
                        val kindTag = when {
                            opt.kind == TvMultiSourceStore.WarehouseOption.KIND_DEPOT -> " [子仓库]"
                            opt.enabled -> " [仅搜此仓]"
                            else -> " [启用并切换]"
                        }
                        labels[i + 1] = prefix + opt.displayLabel() + kindTag
                    }
                    AppDialog.Builder(a)
                        .wrapChoices()
                        .setTitle("选择片源仓库（默认全部聚合）")
                        .setItems(labels) { _, which ->
                            if (which < 0 || which > options.size) return@setItems
                            if (which == 0) {
                                rerunPreSearchWithSubFilter(
                                    a,
                                    ui,
                                    screen,
                                    contextRef,
                                    valid,
                                    sessionRef,
                                    sessionSerialRef,
                                    activeSourceRequestSerial,
                                    activeSite,
                                    activeVideo,
                                    activeBookmark,
                                    query,
                                    "",
                                    ""
                                )
                                return@setItems
                            }
                            val picked = options[which - 1]
                            if (picked.kind == TvMultiSourceStore.WarehouseOption.KIND_SUBSCRIPTION &&
                                picked.enabled
                            ) {
                                rerunPreSearchWithSubFilter(
                                    a,
                                    ui,
                                    screen,
                                    contextRef,
                                    valid,
                                    sessionRef,
                                    sessionSerialRef,
                                    activeSourceRequestSerial,
                                    activeSite,
                                    activeVideo,
                                    activeBookmark,
                                    query,
                                    picked.subscriptionId,
                                    picked.displayLabel()
                                )
                                return@setItems
                            }
                            TvDetailHost.invokeSwitchWarehouseInPlace(
                                a,
                                ui,
                                screen,
                                contextRef,
                                valid,
                                sessionRef,
                                sessionSerialRef,
                                activeSourceRequestSerial,
                                activeSite,
                                activeVideo,
                                activeBookmark,
                                query,
                                picked
                            )
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun rerunPreSearchWithSubFilter(
        a: MainActivity?,
        ui: TvV17DetailScreen,
        screen: MainActivity.Screen,
        contextRef: Array<TvSearchContext?>,
        valid: TvDetailHost.Valid,
        sessionRef: Array<TvDetailHost.PreSearchSession?>,
        sessionSerialRef: IntArray,
        activeSourceRequestSerial: IntArray,
        activeSite: Array<Cms.Site?>,
        activeVideo: Array<Cms.Video?>,
        activeBookmark: Array<WatchHistory.Entry?>,
        query: String,
        subFilterId: String?,
        subFilterLabel: String?
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || !valid.get()) return
        val nextSerial = ++sessionSerialRef[0]
        sessionRef[0]?.cancel()
        val nextSession = TvDetailHost.PreSearchSession(nextSerial)
        nextSession.filterSubscriptionId = subFilterId?.trim() ?: ""
        sessionRef[0] = nextSession
        activeSourceRequestSerial[0]++

        val pillLabel = TvDetailHost.resolveAggregateWarehouseLabel(a, subFilterId, subFilterLabel)
        ui.setWarehouseControl(pillLabel) {
            showWarehouseSwitcher(
                a,
                ui,
                screen,
                contextRef,
                valid,
                sessionRef,
                sessionSerialRef,
                activeSourceRequestSerial,
                activeSite,
                activeVideo,
                activeBookmark,
                query
            )
        }
        ui.updateSourceCandidates(Collections.emptyList())
        val statusMsg = if (nextSession.filterSubscriptionId.isEmpty()) {
            "正在全部已启用仓库中聚合匹配《$query》…"
        } else {
            "正在「$pillLabel」中精确匹配《$query》…"
        }
        ui.setPreSearchStatus(statusMsg)
        val boundFlag = booleanArrayOf(false)
        TvDetailHost.invokeStartConcurrentPreSearch(
            a,
            ui,
            valid,
            contextRef[0],
            activeVideo[0],
            query,
            nextSession,
            activeSite,
            activeVideo,
            activeBookmark,
            screen,
            true,
            boundFlag,
            activeSourceRequestSerial,
            null
        )
    }
}
