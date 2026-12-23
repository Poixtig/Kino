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
 * Preserves the exact last-focused card/item key and exposes inline source-native sub-category filters.
 */
internal class KinoComposeHomeBridge(private val host: HomeScreen) {
    private val uiState: MutableState<KinoComposeHomeUiState> = mutableStateOf(KinoComposeHomeUiState())
    private var composeView: ComposeView? = null
    private var serial: Int = 0
    private var restoreSerial: Int = 0
    private var filtersExpandedInCompose: Boolean = false

    @Volatile
    private var lastFocusedKey: String = "hero-cta"

    @Volatile
    private var suppressFocusRecordUntilMs: Long = 0L

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.a.root && cv.visibility == View.VISIBLE
    }

    fun rememberFocusKey(key: String, force: Boolean = false) {
        if (key.isBlank()) return
        if (!force && System.currentTimeMillis() < suppressFocusRecordUntilMs) return
        lastFocusedKey = key
    }

    fun mountIfTv() {
        val a = host.a
        if (!a.isTvDevice()) return
        val root = a.root ?: return
        if (composeView != null && composeView?.parent === root) {
            sync()
            return
        }
        val actions = KinoComposeHomeActions(
            onOpenCurated = { video, focusKey ->
                rememberFocusKey(focusKey, force = true)
                host.openCuratedCard(video)
            },
            onOpenHistory = { entry, focusKey ->
                rememberFocusKey(focusKey, force = true)
                a.resumeHistory(entry)
            },
            onOpenLibraryVideo = { video, focusKey ->
                rememberFocusKey(focusKey, force = true)
                TvEpisodeFirstPaint.fromClick {
                    ImmersivePoster.primePendingDetailArtwork(a, video)
                    a.openListing(host.site, video)
                }
            },
            onSelectCategory = { catId ->
                val fKey = "cat-$catId"
                rememberFocusKey(fKey)
                val currentCat = host.state?.category ?: ""
                if (catId == currentCat) {
                    // Clicking an already-selected category toggles its inline sub-categories/filters
                    val hasDefs = host.filterDefinitions().any { it.remote && it.choices.size > 1 }
                    if (hasDefs) {
                        filtersExpandedInCompose = !filtersExpandedInCompose
                        sync()
                    }
                } else {
                    host.choose(catId, true)
                    // Auto-expand inline sub-categories if the newly selected category has any
                    filtersExpandedInCompose = host.filterDefinitions().any { it.remote && it.choices.size > 1 }
                    sync()
                }
                // Keep focus solidly on the clicked category chip (never drop focus!)
                keepFocusOnKey(fKey)
            },
            onToggleSubCategories = {
                rememberFocusKey("lib-filter-btn")
                filtersExpandedInCompose = !filtersExpandedInCompose
                sync()
                keepFocusOnKey("lib-filter-btn")
            },
            onSelectFilterChoice = { filterKey, choiceValue ->
                val fKey = "flt-$filterKey-$choiceValue"
                rememberFocusKey(fKey)
                val st = host.state
                if (st != null) {
                    if (choiceValue.isBlank()) {
                        st.selectedFilters.remove(filterKey)
                    } else {
                        st.selectedFilters[filterKey] = choiceValue
                    }
                    host.applyFilters()
                    sync()
                }
                keepFocusOnKey(fKey)
            },
            onClearFilters = {
                rememberFocusKey("lib-filter-clear")
                val st = host.state
                if (st != null && st.selectedFilters.isNotEmpty()) {
                    st.selectedFilters.clear()
                    st.activeFilterNote = ""
                    host.applyFilters()
                    sync()
                }
                keepFocusOnKey("lib-filter-btn")
            },
            onOpenSourcePicker = {
                rememberFocusKey("lib-source-btn")
                a.chooseSources()
            },
            onRefreshCategory = { host.reloadCurrentCategory() },
            onLoadMore = {
                val st = host.state
                if (!host.busy) {
                    host.loadCategory(st == null || !st.ready)
                }
            },
            onFocusDock = { a.homeDock?.revealTopBarFromUp() },
            onFocusKeyChanged = { key -> rememberFocusKey(key) },
            onScrollChanged = { approxScrollPx ->
                a.homeDock?.onScrollY(approxScrollPx)
            },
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

    private fun keepFocusOnKey(key: String) {
        val cv = composeView ?: return
        lastFocusedKey = key
        suppressFocusRecordUntilMs = System.currentTimeMillis() + 360L
        cv.post {
            if (!cv.hasFocus()) {
                cv.requestFocus()
            }
            uiState.value = uiState.value.copy(
                lastFocusedKey = key,
                restoreFocusSerial = ++restoreSerial,
            )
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

        val dualShelves = ArrayList<ComposeHomeDualShelf>(3)
        if (!a.privateMode && catalog != null) {
            val doubanMovies = catalog.doubanHotMovies.ifEmpty { catalog.hotMovies }
            val intlMovies = catalog.intlHotMovies.ifEmpty { catalog.hotMovies }
            val intlLabel = if (catalog.intlMoviesSource.equals("TMDB", ignoreCase = true)) {
                "TMDB 热门电影"
            } else {
                "IMDb 热门电影"
            }
            if (doubanMovies.isNotEmpty() || intlMovies.isNotEmpty()) {
                dualShelves.add(
                    ComposeHomeDualShelf(
                        key = "movies",
                        leftTitle = "豆瓣热门电影",
                        leftItems = doubanMovies,
                        leftBadgePrefix = "豆瓣",
                        rightTitle = intlLabel,
                        rightItems = intlMovies,
                        rightBadgePrefix = catalog.intlMoviesSource.ifBlank { "IMDb" },
                    ),
                )
            }

            val doubanAnime = catalog.doubanHotAnime.ifEmpty { catalog.hotAnime }
            val intlAnime = catalog.bangumiHotAnime.ifEmpty { catalog.hotAnime }
            val animeIntlLabel = if (catalog.animeIntlSource.equals("TMDB", ignoreCase = true)) {
                "TMDB 热门动漫"
            } else {
                "AniList 热门动漫"
            }
            val animeIntlPrefix = catalog.animeIntlSource.ifBlank { "AniList" }
            if (doubanAnime.isNotEmpty() || intlAnime.isNotEmpty()) {
                dualShelves.add(
                    ComposeHomeDualShelf(
                        key = "anime",
                        leftTitle = "豆瓣热门动漫",
                        leftItems = doubanAnime,
                        leftBadgePrefix = "豆瓣",
                        rightTitle = animeIntlLabel,
                        rightItems = intlAnime,
                        rightBadgePrefix = animeIntlPrefix,
                    ),
                )
            }

            val doubanVariety = catalog.doubanHotVariety.ifEmpty { catalog.hotVariety }
            val tmdbVariety = catalog.tmdbHotVariety.ifEmpty { catalog.hotVariety }
            if (doubanVariety.isNotEmpty() || tmdbVariety.isNotEmpty()) {
                dualShelves.add(
                    ComposeHomeDualShelf(
                        key = "variety",
                        leftTitle = "豆瓣热门综艺",
                        leftItems = doubanVariety,
                        leftBadgePrefix = "豆瓣",
                        rightTitle = "TMDB 热门综艺",
                        rightItems = tmdbVariety,
                        rightBadgePrefix = "TMDB",
                    ),
                )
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

        // Source-native sub-categories / filter dimensions for the active category
        val rawDefs = try {
            host.filterDefinitions()
        } catch (_: Throwable) {
            emptyList()
        }
        val filterGroups = rawDefs
            .filter { it.remote && it.choices.size > 1 }
            .map { def ->
                val selectedVal = st?.selectedFilters?.get(def.key).orEmpty()
                ComposeHomeFilterGroup(
                    key = def.key,
                    label = def.label.ifBlank { def.key },
                    selectedValue = selectedVal,
                    choices = def.choices.map { ch ->
                        ComposeHomeFilterChoice(label = ch.label, value = ch.value)
                    },
                )
            }
        if (filterGroups.isEmpty()) {
            filtersExpandedInCompose = false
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
            hotDramas = if (!a.privateMode) catalog?.hotDramas ?: emptyList() else emptyList(),
            dualShelves = dualShelves,
            siteName = SourceDisplayName.format(a, host.site.name),
            categories = catTabs,
            activeCategoryId = st?.category ?: "",
            filterGroups = filterGroups,
            subCategoriesExpanded = filtersExpandedInCompose && filterGroups.isNotEmpty(),
            libraryVideos = if (st != null) ArrayList(st.videos) else emptyList(),
            columns = host.COLUMNS,
            page = st?.page ?: 1,
            totalPages = st?.pages ?: 1,
            loading = host.busy,
            statusText = statusMsg,
            errorDetail = errorText,
            hasMore = hasMore,
            showFilterToggle = filterGroups.isNotEmpty(),
            activeFilterCount = activeFilters,
            activeFilterNote = st?.activeFilterNote ?: "",
            topInsetDp = topInset,
            leftInsetDp = leftInset,
            rightInsetDp = rightInset,
            leftDockActive = leftDock,
            refreshSerial = ++serial,
            lastFocusedKey = lastFocusedKey,
            restoreFocusSerial = restoreSerial,
        )
    }

    fun requestFocusOnResume() {
        val cv = composeView ?: return
        val targetKey = lastFocusedKey
        suppressFocusRecordUntilMs = System.currentTimeMillis() + 420L
        cv.post {
            cv.requestFocus()
            uiState.value = uiState.value.copy(
                lastFocusedKey = targetKey,
                restoreFocusSerial = ++restoreSerial,
            )
        }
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
