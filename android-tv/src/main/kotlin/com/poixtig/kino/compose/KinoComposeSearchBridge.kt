// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import java.util.Locale
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.poixtig.kino.GlobalSearchScreen
import com.poixtig.kino.KinoSearchGroupAndHistory
import com.poixtig.kino.KinoSearchResultsController
import com.poixtig.kino.KinoSearchSuggestClient
import com.poixtig.kino.PinyinKeyboardModel
import com.poixtig.kino.Prefs
import com.poixtig.kino.SearchCoordinator
import com.poixtig.kino.SourceDisplayName
import com.poixtig.kino.TvCuratedHome
import com.poixtig.kino.TvEpisodeFirstPaint

/**
 * High-performance Compose TV bridge for [GlobalSearchScreen].
 * Coalesces multi-source arrival bursts (180ms) and caches history/trending lists so
 * 50+ concurrent spider searches never stall the TV UI thread.
 */
internal class KinoComposeSearchBridge(private val host: GlobalSearchScreen) {
    private val _uiState = MutableStateFlow(KinoComposeSearchUiState())
    val uiState: StateFlow<KinoComposeSearchUiState> = _uiState.asStateFlow()
    private var composeView: ComposeView? = null
    private var cachedRecent: List<String> = emptyList()
    private var cachedTrending: List<String> = emptyList()
    private var historyDirty: Boolean = true
    private var lastSyncMs: Long = 0L
    private var pendingSync: Runnable? = null
    private var trendingJob: kotlinx.coroutines.Job? = null
    private var rankingJob: kotlinx.coroutines.Job? = null
    private var lastKbSig: String = ""
    private var cachedSuggestQuery: String = ""
    private var cachedT9Syllables: List<String> = emptyList()
    private var cachedCandidates: List<PinyinKeyboardModel.Candidate> = emptyList()
    private var lastRankSig: String = ""
    private var cachedCards: List<ComposeSearchResultCard> = emptyList()
    private var cachedCanLoadMore: Boolean = false
    private var cachedLoadMoreLabel: String = "展开更多结果"
    private var batchDepth: Int = 0
    private var batchSyncRequested: Boolean = false
    private var batchSyncImmediate: Boolean = false

    fun <T> runBatchedSync(block: () -> T): T {
        batchDepth++
        try {
            return block()
        } finally {
            batchDepth--
            if (batchDepth == 0 && batchSyncRequested) {
                val immediate = batchSyncImmediate
                batchSyncRequested = false
                batchSyncImmediate = false
                if (immediate) {
                    val ui = host.a.ui
                    pendingSync?.let { ui?.removeCallbacks(it) }
                    pendingSync = null
                    sync()
                } else {
                    requestSync(immediate = false)
                }
            }
        }
    }

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.a.root && cv.visibility == View.VISIBLE
    }

    private var pendingResumeFocus: Runnable? = null

    fun suspendPendingWork() {
        val ui = host.a.ui
        pendingSync?.let { ui?.removeCallbacks(it) }
        pendingSync = null
        pendingResumeFocus?.let { composeView?.removeCallbacks(it) }
        pendingResumeFocus = null
        trendingJob?.cancel()
        trendingJob = null
        rankingJob?.cancel()
        rankingJob = null
    }

    fun mountIfTv() {
        val a = host.a
        val root = a.root ?: return
        if (composeView != null && composeView?.parent === root) {
            historyDirty = true
            sync()
            return
        }
        val actions = KinoComposeSearchActions(
            onInputKey = { key ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    kb.input(key.lowercase(Locale.ROOT))
                    host.changed(true)
                    sync()
                }
            },
            onSetQueryText = { text ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                if (kb.query() != text) {
                    runBatchedSync {
                        kb.set(text)
                        host.changed(true)
                        sync()
                    }
                }
            },
            onSpace = {
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    kb.space()
                    host.changed(true)
                    sync()
                }
            },
            onToggleInputMode = {
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    val next = if (kb.mode() == PinyinKeyboardModel.Mode.PINYIN) {
                        PinyinKeyboardModel.Mode.LETTERS
                    } else {
                        PinyinKeyboardModel.Mode.PINYIN
                    }
                    kb.mode(next)
                    host.changed(true)
                    sync()
                }
            },
            onSelectT9Syllable = { syllable ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    kb.selectT9Syllable(syllable)
                    sync()
                }
            },
            onBackspace = {
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    kb.backspace()
                    host.changed(true)
                    sync()
                }
            },
            onClear = {
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    kb.clear()
                    host.changed(true)
                    sync()
                }
            },
            onSubmit = {
                runBatchedSync {
                    val kb = host.keyboard
                    if (kb != null && kb.commitTopCandidateIfComposing()) {
                        host.changed(false)
                    }
                    historyDirty = true
                    host.submit(true)
                    sync()
                }
            },
            onOpenQr = {
                host.showQrDialog(false)
            },
            onChooseGroup = {
                KinoSearchGroupAndHistory.chooseSearchGroup(host)
            },
            onClearHistory = {
                if (!a.privateMode) {
                    com.poixtig.kino.data.KinoSearchHistoryRepository.clear(a)
                    a.prefs?.edit()?.putString(Prefs.GLOBAL_SEARCH_HISTORY, "[]")?.apply()
                    cachedRecent = emptyList()
                    historyDirty = false
                    sync()
                }
            },
            onToggleExactMatch = {
                runBatchedSync {
                    host.setExactMatchMode(!host.exactMatchMode)
                    sync()
                }
            },
            onPickCandidate = { candidate ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    kb.select(candidate)
                    host.changed(true)
                    sync()
                }
            },
            onPickQueryAndSearch = { query ->
                val kb = host.keyboard ?: return@KinoComposeSearchActions
                runBatchedSync {
                    host.pendingSearch?.let { host.a.ui?.removeCallbacks(it) }
                    host.pendingSearch = null
                    kb.set(query)
                    historyDirty = true
                    host.submit(true)
                    sync()
                }
            },
            onSelectFilter = { key ->
                runBatchedSync {
                    host.selectFilter(key)
                    sync()
                }
            },
            onOpenResult = { site, video ->
                TvEpisodeFirstPaint.fromClick {
                    if (host.submitted.isNotBlank()) {
                        host.saveHistory(host.submitted)
                        historyDirty = true
                    }
                    a.openListing(site, video)
                }
            },
            onLoadMore = {
                host.shownLimit = (host.shownLimit.coerceAtLeast(24) + 24)
                sync()
            },
            onRetryFailed = {
                runBatchedSync {
                    host.retrySelected()
                    sync()
                }
            },
        )
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            val state by uiState.collectAsStateWithLifecycle()
            KinoComposeSearchScreen(
                activity = a,
                state = state,
                actions = actions,
            )
        }
        cv.tag = "primary"
        root.addView(cv, FrameLayout.LayoutParams(-1, -1))
        a.body?.visibility = View.GONE
        composeView = cv
        a.tvInitialFocus = cv
        historyDirty = true
        cachedTrending = loadTrendingSnapshot()
        sync()
        refreshOnlineTrendingAsync()
    }

    private fun refreshOnlineTrendingAsync() {
        val a = host.a
        if (a.privateMode) return
        trendingJob?.cancel()
        trendingJob = com.poixtig.kino.core.KinoCoroutines.launchIo {
            val online = runCatching { KinoSearchSuggestClient.fetchHotTrending(a, 12) }
                .getOrDefault(emptyList())
            if (online.isNotEmpty()) {
                com.poixtig.kino.core.KinoCoroutines.onMain {
                    if (isMounted()) {
                        cachedTrending = online
                        sync()
                    }
                }
            }
        }
    }

    fun requestSync(immediate: Boolean = false) {
        if (batchDepth > 0) {
            batchSyncRequested = true
            if (immediate) batchSyncImmediate = true
            return
        }
        val ui = host.a.ui ?: return
        if (immediate) {
            pendingSync?.let { ui.removeCallbacks(it) }
            pendingSync = null
            sync()
            return
        }
        val now = SystemClock.uptimeMillis()
        val elapsed = now - lastSyncMs
        val isDone = host.sourceCount > 0 && host.finished >= host.sourceCount
        if (isDone || elapsed >= 180L) {
            pendingSync?.let { ui.removeCallbacks(it) }
            pendingSync = null
            sync()
            return
        }
        if (pendingSync != null) return
        val delayMs = (180L - elapsed).coerceIn(40L, 180L)
        val task = Runnable {
            pendingSync = null
            if (isMounted()) sync()
        }
        pendingSync = task
        ui.postDelayed(task, delayMs)
    }

    private fun loadTrendingSnapshot(): List<String> {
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
        return out
    }

    fun sync() {
        if (batchDepth > 0) {
            batchSyncRequested = true
            batchSyncImmediate = true
            return
        }
        val a = host.a
        if (composeView == null) return
        lastSyncMs = SystemClock.uptimeMillis()
        val kb = host.keyboard
        if (historyDirty) {
            historyDirty = false
            cachedRecent = try {
                KinoSearchGroupAndHistory.loadHistory(a, host.current())
            } catch (_: Throwable) {
                emptyList()
            }
        }
        if (cachedTrending.isEmpty()) {
            cachedTrending = loadTrendingSnapshot()
        }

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

        val kbCommitted = kb?.committed().orEmpty()
        val kbComp = kb?.composition().orEmpty()
        val kbMode = kb?.mode() ?: PinyinKeyboardModel.Mode.PINYIN
        val kbSelectedSyl = kb?.selectedT9Syllable().orEmpty()
        val kbSig = "$kbCommitted|$kbComp|${kbMode.ordinal}|$kbSelectedSyl"
        if (kbSig != lastKbSig) {
            lastKbSig = kbSig
            cachedSuggestQuery = kb?.effectiveSuggestQuery().orEmpty()
            cachedT9Syllables = kb?.t9Syllables() ?: emptyList()
            cachedCandidates = kb?.candidates() ?: emptyList()
        }

        val submittedNow = host.submitted
        val activeFilterNow = host.activeFilter
        val exactNow = host.exactMatchMode
        val visibleLimit = host.shownLimit.coerceAtLeast(24)
        val hintText = host.resultHint?.text?.toString().orEmpty()
        val savedGroup = host.activeSearchGroup.trim()
        val groupLabel = savedGroup.ifBlank { "全部分组" }

        if (submittedNow.isBlank() || host.results.isEmpty()) {
            rankingJob?.cancel()
            rankingJob = null
            lastRankSig = ""
            cachedCards = emptyList()
            cachedCanLoadMore = false
            cachedLoadMoreLabel = "展开更多结果"
        } else {
            val rankSig = "${host.searchSerial}|${host.searchSourceArrivals}|${host.results.size}|$activeFilterNow|$exactNow|$visibleLimit"
            if (rankSig != lastRankSig) {
                lastRankSig = rankSig
                val serialSnap = host.searchSerial
                val sourceSnap = ArrayList(host.results.values)
                rankingJob?.cancel()
                rankingJob = com.poixtig.kino.core.KinoCoroutines.launchDefault {
                    val rawHits = com.poixtig.kino.TvSearchMatcher.sourceHits(sourceSnap, activeFilterNow)
                    val rankedHits = com.poixtig.kino.TvSearchMatcher.filterAndRankHits(rawHits, submittedNow, exactNow)
                    val hits = if (activeFilterNow.isEmpty()) {
                        com.poixtig.kino.TvSearchMatcher.aggregateMasterHits(rankedHits, submittedNow, exactNow)
                    } else {
                        rankedHits
                    }
                    val seenKeys = HashSet<String>(minOf(hits.size, visibleLimit) * 2 + 1)
                    val nextCards = ArrayList<ComposeSearchResultCard>(minOf(hits.size, visibleLimit))
                    for (i in 0 until hits.size) {
                        if (nextCards.size >= visibleLimit) break
                        val hit = hits[i]
                        val site = hit.site ?: continue
                        val video = hit.video ?: continue
                        val sk = hit.stableKey()
                        if (!seenKeys.add(sk)) continue
                        nextCards.add(
                            ComposeSearchResultCard(
                                stableKey = sk,
                                site = site,
                                video = video,
                                sourceLabel = SourceDisplayName.format(a, site.name),
                            ),
                        )
                    }
                    val nextCanMore = hits.size > visibleLimit
                    val nextMoreLabel = if (nextCanMore) {
                        "展开更多结果（剩余 ${hits.size - visibleLimit} 条）"
                    } else {
                        "展开更多结果"
                    }
                    com.poixtig.kino.core.KinoCoroutines.onMain {
                        if (a.isFinishing || a.isDestroyed || !isMounted()) return@onMain
                        if (host.searchSerial != serialSnap || lastRankSig != rankSig) return@onMain
                        cachedCards = nextCards
                        cachedCanLoadMore = nextCanMore
                        cachedLoadMoreLabel = nextMoreLabel
                        _uiState.value = _uiState.value.copy(
                            items = nextCards,
                            canLoadMore = nextCanMore,
                            loadMoreLabel = nextMoreLabel,
                        )
                    }
                }
            }
        }

        _uiState.value = KinoComposeSearchUiState(
            query = kb?.query().orEmpty(),
            suggestQuery = cachedSuggestQuery,
            committed = kbCommitted,
            composition = kbComp,
            inputMode = kbMode,
            t9Syllables = cachedT9Syllables,
            selectedT9Syllable = kbSelectedSyl,
            submitted = submittedNow,
            exactMatch = exactNow,
            groupLabel = groupLabel,
            searching = submittedNow.isNotBlank() && host.finished < host.sourceCount,
            finishedSources = host.finished,
            totalSources = host.sourceCount,
            totalHits = totalHits,
            candidates = cachedCandidates,
            recentQueries = cachedRecent,
            trendingQueries = cachedTrending,
            filters = filterTabs,
            activeFilterKey = activeFilterNow,
            items = cachedCards,
            canLoadMore = cachedCanLoadMore,
            loadMoreLabel = cachedLoadMoreLabel,
            statusHint = hintText,
            hasFailedSources = failedSources,
        )
    }

    fun requestFocusOnResume() {
        val cv = composeView ?: return
        pendingResumeFocus?.let { cv.removeCallbacks(it) }
        val task = Runnable {
            pendingResumeFocus = null
            val a = host.a
            if (!a.isFinishing && !a.isDestroyed && isMounted() && cv.isAttachedToWindow &&
                a.homeDock?.hasFocus() != true && !cv.hasFocus()
            ) {
                cv.requestFocus()
            }
        }
        pendingResumeFocus = task
        cv.post(task)
    }
}
