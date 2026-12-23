// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import com.pilipala.marcomovie.HomeCuratedRenderer
import com.pilipala.marcomovie.HomeScreen
import com.pilipala.marcomovie.ImmersivePoster
import com.pilipala.marcomovie.SourceDisplayName
import com.pilipala.marcomovie.TvEpisodeFirstPaint
import com.pilipala.marcomovie.WatchHistory
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bridges [HomeScreen] state & controller callbacks to [KinoComposeHomeScreen] on Android TV,
 * mounting the ComposeView directly beneath [com.pilipala.marcomovie.HomeDock] in [MainActivity.root].
 */
internal class KinoComposeHomeBridge(private val host: HomeScreen) {
    private val uiState: MutableState<KinoComposeHomeUiState> = mutableStateOf(KinoComposeHomeUiState())
    private var composeView: ComposeView? = null
    private var serial: Int = 0

    fun mountIfTv() {
        val a = host.a
        if (!a.isTvDevice()) return
        val root = a.root ?: return
        if (composeView != null && composeView?.parent === root) {
            sync()
            return
        }
        val actions = KinoComposeHomeActions(
            onOpenCurated = { video -> host.openCuratedCard(video) },
            onOpenHistory = { entry -> a.resumeHistory(entry) },
            onOpenLibraryVideo = { video ->
                TvEpisodeFirstPaint.fromClick {
                    ImmersivePoster.primePendingDetailArtwork(a, video)
                    a.openListing(host.site, video)
                }
            },
            onSelectCategory = { catId -> host.choose(catId, true) },
            onOpenSourcePicker = { a.chooseSources() },
            onOpenFilters = { host.showFilters() },
            onRefreshCategory = { host.reloadCurrentCategory() },
            onLoadMore = {
                val st = host.state
                if (!host.busy) {
                    host.loadCategory(st == null || !st.ready)
                }
            },
            onFocusDock = { a.homeDock?.focusFromMenuKey() },
        )
        val scroll = a.scroll
        var cv: ComposeView? = null
        try {
            cv = KinoComposeHostBridge.createComposeView(a) {
                KinoComposeHomeScreen(
                    activity = a,
                    state = uiState.value,
                    actions = actions,
                )
            }
            cv.tag = "primary"
            val insertIdx = if (scroll != null) root.indexOfChild(scroll) else -1
            if (insertIdx >= 0) {
                root.addView(cv, insertIdx, FrameLayout.LayoutParams(-1, -1))
            } else {
                root.addView(cv, FrameLayout.LayoutParams(-1, -1))
            }
            scroll?.visibility = View.GONE
            composeView = cv
            sync()
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeHome", "Compose Home mount failed; falling back to legacy view", t)
            if (cv != null && cv.parent === root) {
                root.removeView(cv)
            }
            composeView = null
            scroll?.visibility = View.VISIBLE
        }
    }

    fun sync() {
        val a = host.a
        if (!a.isTvDevice() || composeView == null) return
        val st = host.state
        val snap = host.snapshot
        val catalog = host.curatedCatalog

        val density = max(0.5f, a.resources.displayMetrics.density)
        val dock = a.homeDock
        val leftDock = dock != null && dock.tvLeft
        val topBar = dock != null && dock.tvTopLabeled
        val rightInset = max(48, dock?.sideMarginDp ?: 48)
        val leftInset = if (leftDock && dock != null) {
            max(64, (dock.contentLeftInsetPx() / density).roundToInt())
        } else {
            rightInset
        }
        val topInset = if (topBar && dock != null) dock.topOverlayInsetDp() else 28

        val historyCards = if (!a.privateMode) {
            val allHistory = try {
                a.watchHistory()
            } catch (_: Throwable) {
                emptyList()
            }
            val selected = HomeCuratedRenderer.selectCuratedRecentHistory(allHistory, a.privateMode, 12)
            selected.map { entry ->
                val progress = if (entry.duration > 0) {
                    (entry.position.toFloat() / entry.duration.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
                ComposeHomeHistoryCard(
                    entry = entry,
                    title = entry.title ?: "",
                    posterUrl = entry.poster ?: "",
                    badge = formatHistoryBadge(entry),
                    progressFraction = progress,
                )
            }
        } else {
            emptyList()
        }

        val shelves = ArrayList<ComposeHomeShelf>(4)
        if (!a.privateMode && catalog != null) {
            if (catalog.hotDramas.isNotEmpty()) {
                shelves.add(ComposeHomeShelf("dramas", "热门剧集", catalog.hotDramas))
            }
            if (catalog.hotMovies.isNotEmpty()) {
                shelves.add(ComposeHomeShelf("movies", "热门电影", catalog.hotMovies))
            }
            if (catalog.hotAnime.isNotEmpty()) {
                shelves.add(ComposeHomeShelf("anime", "热门动漫", catalog.hotAnime))
            }
            if (catalog.hotVariety.isNotEmpty()) {
                shelves.add(ComposeHomeShelf("variety", "热门综艺", catalog.hotVariety))
            }
        }

        val catTabs = ArrayList<ComposeHomeCategoryTab>()
        if (snap != null) {
            if (snap.skip.isEmpty() || snap.categories.isEmpty()) {
                catTabs.add(ComposeHomeCategoryTab("", "推荐"))
            }
            for (c in snap.categories) {
                catTabs.add(ComposeHomeCategoryTab(c.id, c.name))
            }
        }

        val activeFilters = st?.selectedFilters?.values?.count { it.isNotBlank() } ?: 0
        val errorText = if (host.libraryErrorCard?.visibility == View.VISIBLE) {
            host.libraryErrorDetail?.text?.toString().orEmpty().ifBlank { "网络请求失败或来源暂无响应" }
        } else {
            ""
        }
        val statusMsg = if (host.status?.visibility == View.VISIBLE) {
            host.status?.text?.toString().orEmpty()
        } else {
            ""
        }
        val hasMore = st != null && st.ready && st.page < st.pages

        uiState.value = KinoComposeHomeUiState(
            privateMode = a.privateMode,
            heroItems = catalog?.hero ?: emptyList(),
            continueWatching = historyCards,
            shelves = shelves,
            siteName = SourceDisplayName.format(a, host.site.name),
            categories = catTabs,
            activeCategoryId = st?.category ?: "",
            libraryVideos = if (st != null) ArrayList(st.videos) else emptyList(),
            columns = host.COLUMNS,
            page = st?.page ?: 1,
            totalPages = st?.pages ?: 1,
            loading = host.busy,
            statusText = statusMsg,
            errorDetail = errorText,
            hasMore = hasMore,
            showFilterToggle = host.filterDefinitions().isNotEmpty(),
            activeFilterCount = activeFilters,
            activeFilterNote = st?.activeFilterNote ?: "",
            topInsetDp = topInset,
            leftInsetDp = leftInset,
            rightInsetDp = rightInset,
            leftDockActive = leftDock,
            refreshSerial = ++serial,
        )
    }

    fun requestFocusOnResume() {
        composeView?.post { composeView?.requestFocus() }
    }

    private fun formatHistoryBadge(entry: WatchHistory.Entry): String {
        val ep = entry.episode?.trim().orEmpty()
        if (ep.isNotEmpty()) return ep
        if (entry.duration > 0) {
            val pct = ((entry.position.toLong() * 100L) / entry.duration.toLong()).toInt().coerceIn(0, 100)
            return "$pct%"
        }
        return ""
    }
}
