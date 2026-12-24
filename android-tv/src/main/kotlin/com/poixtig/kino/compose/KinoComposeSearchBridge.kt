// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import com.poixtig.kino.GlobalSearchScreen
import com.poixtig.kino.KinoSearchGroupAndHistory
import com.poixtig.kino.KinoSearchResultsController
import com.poixtig.kino.Prefs
import com.poixtig.kino.SearchCoordinator
import com.poixtig.kino.SourceDisplayName
import com.poixtig.kino.TvCuratedHome
import com.poixtig.kino.TvEpisodeFirstPaint

/**
 * Bridges [GlobalSearchScreen] multi-source search coordinator, Pinyin keyboard state,
 * phone QR input, group filter, and search history to [KinoComposeSearchScreen] on Android TV.
 */
internal class KinoComposeSearchBridge(private val host: GlobalSearchScreen) {
    private val uiState: MutableState<KinoComposeSearchUiState> = mutableStateOf(KinoComposeSearchUiState())
    private var composeView: ComposeView? = null

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.a.root && cv.visibility == View.VISIBLE
    }

    fun mountIfTv() {
        val a = host.a
        if (!a.isTvDevice()) return
        val root = a.root ?: return
        if (composeView != null && composeView?.parent === root) {
            sync()
            return
        }
        val actions = KinoComposeSearchActions(
            onInputKey = { key ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                kb.input(key.lowercase())
                host.changed(true)
                sync()
            },
            onSetQueryText = { text ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                kb.set(text)
                host.changed(true)
                sync()
            },
            onBackspace = {
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                kb.backspace()
                host.changed(true)
                sync()
            },
            onClear = {
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                kb.clear()
                host.changed(true)
                sync()
            },
            onSubmit = {
                host.submit(false)
                sync()
            },
            onOpenQr = {
                host.showQrDialog(false)
            },
            onChooseGroup = {
                KinoSearchGroupAndHistory.chooseSearchGroup(host)
            },
            onClearHistory = {
                if (!a.privateMode && a.prefs != null) {
                    a.prefs.edit().putString(Prefs.GLOBAL_SEARCH_HISTORY, "[]").apply()
                    sync()
                }
            },
            onToggleExactMatch = {
                host.setExactMatchMode(!host.exactMatchMode)
                sync()
            },
            onPickCandidate = { candidate ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                kb.select(candidate)
                host.changed(true)
                sync()
            },
            onPickQueryAndSearch = { query ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                kb.set(query)
                host.changed(true)
                host.submit(false)
                sync()
            },
            onSelectFilter = { key ->
                host.selectFilter(key)
                sync()
            },
            onOpenResult = { site, video ->
                TvEpisodeFirstPaint.fromClick {
                    if (host.submitted.isNotBlank()) {
                        host.saveHistory(host.submitted)
                    }
                    a.openListing(site, video)
                }
            },
            onLoadMore = {
                host.moreResults?.performClick()
                sync()
            },
            onRetryFailed = {
                host.retrySelected()
                sync()
            },
        )
        val cv = KinoComposeHostBridge.createComposeView(a) {
            KinoComposeSearchScreen(
                activity = a,
                state = uiState.value,
                actions = actions,
            )
        }
        cv.tag = "primary"
        root.addView(cv, FrameLayout.LayoutParams(-1, -1))
        a.body?.visibility = View.GONE
        composeView = cv
        a.tvInitialFocus = cv
        sync()
    }

    fun sync() {
        val a = host.a
        if (!a.isTvDevice() || composeView == null) return
        val kb = host.keyboard
        val recent = try {
            KinoSearchGroupAndHistory.loadHistory(a, host.current())
        } catch (_: Throwable) {
            emptyList()
        }

        // Build source filter tabs with tnum hit counts
        val filterTabs = ArrayList<ComposeSearchFilterTab>()
        var totalHits = 0
        var failedSources = false
        for (res in host.results.values) {
            totalHits += res.videos.size
            if (res.outcome == SearchCoordinator.Outcome.FAILED || res.outcome == SearchCoordinator.Outcome.TIMEOUT) {
                failedSources = true
            }
        }
        if (host.submitted.isNotBlank()) {
            filterTabs.add(ComposeSearchFilterTab("", "全部", totalHits))
            for (res in host.results.values) {
                if (res.videos.isNotEmpty() || res.site.key == host.activeFilter) {
                    val label = SourceDisplayName.format(a, res.site.name)
                    filterTabs.add(ComposeSearchFilterTab(res.site.key, label, res.videos.size))
                }
            }
        }

        val ranked = if (host.submitted.isNotBlank()) {
            KinoSearchResultsController.collectRankedHitsForFilter(host, host.activeFilter)
        } else {
            emptyList()
        }
        val visibleLimit = host.shownLimit.coerceAtLeast(20)
        val cards = ArrayList<ComposeSearchResultCard>(minOf(ranked.size, visibleLimit))
        for (i in 0 until minOf(ranked.size, visibleLimit)) {
            val hit = ranked[i]
            val site = hit.site ?: continue
            val video = hit.video ?: continue
            cards.add(
                ComposeSearchResultCard(
                    stableKey = hit.stableKey(),
                    site = site,
                    video = video,
                    sourceLabel = SourceDisplayName.format(a, site.name),
                ),
            )
        }

        val canLoadMore = host.moreResults?.visibility == View.VISIBLE
        val moreLabel = host.moreResults?.text?.toString().orEmpty().ifBlank { "展开更多结果" }
        val hintText = host.resultHint?.text?.toString().orEmpty()
        val groupLabel = host.groupScopeButton?.text?.toString().orEmpty().ifBlank { "全部分组" }

        uiState.value = KinoComposeSearchUiState(
            query = kb?.query().orEmpty(),
            committed = kb?.committed().orEmpty(),
            composition = kb?.composition().orEmpty(),
            submitted = host.submitted,
            exactMatch = host.exactMatchMode,
            groupLabel = groupLabel,
            searching = host.submitted.isNotBlank() && host.finished < host.sourceCount,
            finishedSources = host.finished,
            totalSources = host.sourceCount,
            totalHits = totalHits,
            candidates = kb?.candidates() ?: emptyList(),
            recentQueries = recent,
            trendingQueries = run {
                val snap = TvCuratedHome.peekOrSeed(host.a)
                val out = ArrayList<String>(12)
                val seen = HashSet<String>()
                fun push(list: List<com.poixtig.kino.Cms.Video>?) {
                    if (list == null) return
                    for (v in list) {
                        val t = (v.title ?: "").trim()
                        if (t.length in 1..18 && seen.add(t)) {
                            out.add(t)
                            if (out.size >= 12) return
                        }
                    }
                }
                if (snap != null) {
                    push(snap.hotDramas)
                    push(snap.hotMovies)
                    push(snap.hotAnime)
                }
                if (out.isEmpty()) {
                    out.addAll(listOf("庆余年", "繁花", "漫长的季节", "唐朝诡事录", "鬼灭之刃", "葬送的芙莉莲"))
                }
                out
            },
            filters = filterTabs,
            activeFilterKey = host.activeFilter,
            items = cards,
            canLoadMore = canLoadMore,
            loadMoreLabel = moreLabel,
            statusHint = hintText,
            hasFailedSources = failedSources,
        )
    }

    fun requestFocusOnResume() {
        composeView?.post { composeView?.requestFocus() }
    }
}
