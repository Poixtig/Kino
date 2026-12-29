// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.poixtig.kino.HomeScreen
import com.poixtig.kino.ImmersivePoster
import com.poixtig.kino.KinoHomeCuratedLayoutAndMetaSupport
import com.poixtig.kino.SourceDisplayName
import com.poixtig.kino.TvEpisodeFirstPaint
import com.poixtig.kino.WatchHistory
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure business-state controller (ViewModel) for Jetpack Compose Home & Source Library.
 * Owns Compose UI state, exact TV D-pad focus memory, inline source-native filter expansion,
 * recent watch history selection, and multi-source merged shelves—completely decoupled from
 * legacy Android View widgets.
 */
internal class KinoHomeStateController(private val host: HomeScreen) {
    private val _uiState = MutableStateFlow(KinoComposeHomeUiState())
    val uiState: StateFlow<KinoComposeHomeUiState> = _uiState.asStateFlow()

    private var serial: Int = 0
    private var lastSiteNameForSerial: String = ""
    private var restoreSerial: Int = 0
    private var filtersExpandedInCompose: Boolean = false
    private var cachedHistorySig: String = ""
    private var cachedHistoryCards: List<ComposeHomeHistoryCard> = emptyList()

    @Volatile
    private var lastFocusedKey: String = "hero-cta"

    @Volatile
    private var suppressFocusRecordUntilMs: Long = 0L

    fun rememberFocusKey(key: String, force: Boolean = false) {
        if (key.isBlank()) return
        if (!force && System.currentTimeMillis() < suppressFocusRecordUntilMs) return
        lastFocusedKey = key
    }

    fun snapshotFocusKeyForResume(): String {
        val target = lastFocusedKey
        suppressFocusRecordUntilMs = System.currentTimeMillis() + 420L
        return target
    }

    fun prepareKeepFocus(key: String) {
        lastFocusedKey = key
        suppressFocusRecordUntilMs = System.currentTimeMillis() + 360L
    }

    fun commitFocusRestore(targetKey: String) {
        _uiState.update {
            it.copy(
                lastFocusedKey = targetKey,
                restoreFocusSerial = ++restoreSerial,
            )
        }
    }

    fun createActions(onKeepFocus: (String) -> Unit): KinoComposeHomeActions {
        val a = host.a
        return KinoComposeHomeActions(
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
                rememberFocusKey(fKey, force = true)
                val currentCat = host.state?.category ?: ""
                if (catId == currentCat) {
                    val hasDefs = host.filterDefinitions().any { it.remote && it.choices.size > 1 }
                    if (hasDefs) {
                        filtersExpandedInCompose = !filtersExpandedInCompose
                        refreshState()
                    }
                } else {
                    filtersExpandedInCompose = false
                    host.choose(catId, true)
                    refreshState()
                }
                onKeepFocus(fKey)
            },
            onToggleSubCategories = {
                val nextExpanded = !filtersExpandedInCompose
                filtersExpandedInCompose = nextExpanded
                refreshState()
                if (!nextExpanded) {
                    rememberFocusKey("lib-filter-btn", force = true)
                    onKeepFocus("lib-filter-btn")
                }
            },
            onSelectFilterChoice = { filterKey, choiceValue ->
                val fKey = "flt-$filterKey-$choiceValue"
                rememberFocusKey(fKey, force = true)
                val st = host.state
                if (st != null) {
                    if (choiceValue.isBlank()) {
                        st.selectedFilters.remove(filterKey)
                    } else {
                        st.selectedFilters[filterKey] = choiceValue
                    }
                    host.applyFilters()
                    refreshState()
                }
                onKeepFocus(fKey)
            },
            onApplyFilterSelections = { draft ->
                filtersExpandedInCompose = false
                val st = host.state
                if (st != null) {
                    val normalized = LinkedHashMap<String, String>()
                    for ((k, v) in draft) {
                        if (k.isNotBlank() && v.isNotBlank()) {
                            normalized[k] = v
                        }
                    }
                    val changed = st.selectedFilters != normalized
                    if (changed) {
                        st.selectedFilters.clear()
                        st.selectedFilters.putAll(normalized)
                        if (normalized.isEmpty()) {
                            st.activeFilterNote = ""
                        }
                        host.applyFilters()
                    }
                    refreshState()
                }
                rememberFocusKey("lib-filter-btn", force = true)
                onKeepFocus("lib-filter-btn")
            },
            onClearFilters = {
                filtersExpandedInCompose = false
                rememberFocusKey("lib-filter-btn", force = true)
                val st = host.state
                if (st != null && st.selectedFilters.isNotEmpty()) {
                    st.selectedFilters.clear()
                    st.activeFilterNote = ""
                    host.applyFilters()
                    refreshState()
                }
                onKeepFocus("lib-filter-btn")
            },
            onOpenSourcePicker = {
                rememberFocusKey("lib-source-btn", force = true)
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
    }

    fun refreshState() {
        val a = host.a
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
            val head = allHistory.firstOrNull()
            val histSig = "${allHistory.size}|${head?.id.orEmpty()}|${head?.position ?: 0}|${head?.episode.orEmpty()}|${head?.updated ?: 0L}"
            if (histSig == cachedHistorySig) {
                cachedHistoryCards
            } else {
                val selected = KinoHomeCuratedLayoutAndMetaSupport.selectCuratedRecentHistory(
                    allHistory,
                    a.privateMode,
                    12,
                )
                val built = selected.map { entry ->
                    val progress = if (entry.duration > 0) {
                        (entry.position.toFloat() / entry.duration.toFloat()).coerceIn(0f, 1f)
                    } else {
                        -1f
                    }
                    val rawHistTitle = entry.title ?: ""
                    val cleanHistTitle = com.poixtig.kino.TvTitleNormalizer.cleanDisplayTitle(rawHistTitle)?.trim().orEmpty().ifEmpty { rawHistTitle }
                    ComposeHomeHistoryCard(
                        entry = entry,
                        title = cleanHistTitle,
                        posterUrl = entry.poster ?: "",
                        badge = formatHistoryBadge(entry),
                        progressFraction = progress,
                    )
                }
                cachedHistorySig = histSig
                cachedHistoryCards = built
                built
            }
        } else {
            cachedHistorySig = ""
            cachedHistoryCards = emptyList()
            emptyList()
        }

        val mergedShelves = ArrayList<ComposeHomeMergedShelf>(3)
        if (!a.privateMode && catalog != null) {
            if (catalog.hotMovies.isNotEmpty()) {
                mergedShelves.add(
                    ComposeHomeMergedShelf(
                        key = "movies",
                        title = "热门电影",
                        items = catalog.hotMovies,
                    ),
                )
            }
            if (catalog.hotAnime.isNotEmpty()) {
                mergedShelves.add(
                    ComposeHomeMergedShelf(
                        key = "anime",
                        title = "热门动漫",
                        items = catalog.hotAnime,
                    ),
                )
            }
            if (catalog.hotVariety.isNotEmpty()) {
                mergedShelves.add(
                    ComposeHomeMergedShelf(
                        key = "variety",
                        title = "热门综艺",
                        items = catalog.hotVariety,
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
        val errorText = host.composeErrorDetail.trim()
        val statusMsg = host.composeStatusMessage.trim()
        val hasMore = st != null && st.ready && st.page < st.pages
        val formattedSiteName = SourceDisplayName.format(a, host.site.name)
        if (formattedSiteName != lastSiteNameForSerial) {
            lastSiteNameForSerial = formattedSiteName
            serial++
        }

        _uiState.value = KinoComposeHomeUiState(
            privateMode = a.privateMode,
            heroItems = catalog?.hero ?: emptyList(),
            continueWatching = historyCards,
            hotDramas = if (!a.privateMode) catalog?.hotDramas ?: emptyList() else emptyList(),
            mergedShelves = mergedShelves,
            siteName = formattedSiteName,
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
            refreshSerial = serial,
            lastFocusedKey = lastFocusedKey,
            restoreFocusSerial = restoreSerial,
        )
        val cur = _uiState.value
        if (cur.heroItems.isNotEmpty() ||
            cur.mergedShelves.isNotEmpty() ||
            cur.libraryVideos.isNotEmpty() ||
            cur.continueWatching.isNotEmpty() ||
            (!cur.loading && (cur.errorDetail.isNotEmpty() || cur.statusText.isNotEmpty()))
        ) {
            KinoComposeLaunchSplash.markContentReady(a)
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
