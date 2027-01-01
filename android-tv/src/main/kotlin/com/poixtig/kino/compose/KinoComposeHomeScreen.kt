// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import androidx.compose.runtime.Immutable
import com.poixtig.kino.MotionTokens
import com.poixtig.kino.core.KinoNetworkDns
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.ImmersivePoster
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.WatchHistory
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.focusRestorer

private val HERO_BOTTOM_FEATHER_BRUSH = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.70f to Color(0x3808090D),
    1.0f to Color(0x9E08090D),
)

@Immutable
internal data class ComposeHomeHistoryCard(
    val entry: WatchHistory.Entry,
    val title: String,
    val posterUrl: String,
    val badge: String,
    val progressFraction: Float,
)

@Immutable
internal data class ComposeHomeMergedShelf(
    val key: String,
    val title: String,
    val items: List<Cms.Video>,
)

@Immutable
internal data class ComposeHomeCategoryTab(
    val id: String,
    val name: String,
)

@Immutable
internal data class ComposeHomeFilterChoice(
    val label: String,
    val value: String,
)

@Immutable
internal data class ComposeHomeFilterGroup(
    val key: String,
    val label: String,
    val selectedValue: String,
    val choices: List<ComposeHomeFilterChoice>,
)

@Immutable
internal data class KinoComposeHomeUiState(
    val privateMode: Boolean = false,
    val heroItems: List<Cms.Video> = emptyList(),
    val continueWatching: List<ComposeHomeHistoryCard> = emptyList(),
    val hotDramas: List<Cms.Video> = emptyList(),
    val mergedShelves: List<ComposeHomeMergedShelf> = emptyList(),
    val siteName: String = "",
    val categories: List<ComposeHomeCategoryTab> = emptyList(),
    val activeCategoryId: String = "",
    val filterGroups: List<ComposeHomeFilterGroup> = emptyList(),
    val subCategoriesExpanded: Boolean = false,
    val libraryVideos: List<Cms.Video> = emptyList(),
    val columns: Int = 5,
    val page: Int = 1,
    val totalPages: Int = 1,
    val loading: Boolean = false,
    val statusText: String = "",
    val errorDetail: String = "",
    val hasMore: Boolean = false,
    val showFilterToggle: Boolean = false,
    val activeFilterCount: Int = 0,
    val activeFilterNote: String = "",
    val topInsetDp: Int = 72,
    val leftInsetDp: Int = 48,
    val rightInsetDp: Int = 48,
    val leftDockActive: Boolean = false,
    val refreshSerial: Int = 0,
    val lastFocusedKey: String = "hero-cta",
    val restoreFocusSerial: Int = 0,
)

internal class KinoComposeHomeActions(
    val onOpenCurated: (Cms.Video, String) -> Unit,
    val onOpenHistory: (WatchHistory.Entry, String) -> Unit,
    val onOpenLibraryVideo: (Cms.Video, String) -> Unit,
    val onSelectCategory: (String) -> Unit,
    val onToggleSubCategories: () -> Unit,
    val onSelectFilterChoice: (String, String) -> Unit,
    val onApplyFilterSelections: (Map<String, String>) -> Unit = {},
    val onClearFilters: () -> Unit,
    val onOpenSourcePicker: () -> Unit,
    val onRefreshCategory: () -> Unit,
    val onLoadMore: () -> Unit,
    val onFocusDock: () -> Unit,
    val onFocusKeyChanged: (String) -> Unit,
    val onScrollChanged: (Int) -> Unit,
)

/**
 * 1:1 Apple TV+ x Infuse Jetpack Compose Home + Source Library screen.
 * - Full-bleed vivid 16:9 cinema Hero banner with extracted official ClearLogo artistic title
 *   and calm slow auto-carousel (9.5s interval).
 * - Row 1: "继续观看" (first 2 items) + vertical hairline divider + "热门剧集" on the same row.
 * - Row 2–4: Dual-source split shelves (豆瓣 | IMDb·TMDB 电影, 豆瓣 | Bangumi 动漫, 豆瓣 | TMDB 综艺).
 * - Library Workbench: "切换来源", "筛选", and source-native categories placed cleanly right BELOW
 *   the Library header on the left; clicking a category with sub-categories expands inline sub-category
 *   filter rows right underneath with zero focus loss.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun KinoComposeHomeScreen(
    activity: KinoAppHost,
    state: KinoComposeHomeUiState,
    actions: KinoComposeHomeActions,
) {
    val listState = rememberLazyListState()
    val focusRegistry = remember { HashMap<String, FocusRequester>() }
    fun requesterFor(key: String): FocusRequester =
        focusRegistry.getOrPut(key) { FocusRequester() }

    LaunchedEffect(state.activeCategoryId, state.siteName) {
        val it = focusRegistry.entries.iterator()
        while (it.hasNext()) {
            val k = it.next().key
            if (k.startsWith("lib-") && k != "lib-source-btn" && k != "lib-filter-btn") {
                it.remove()
            }
        }
    }

    val heroCtaRequester = requesterFor("hero-cta")
    val sourceBtnRequester = requesterFor("lib-source-btn")
    val filterBtnRequester = requesterFor("lib-filter-btn")

    var initialFocusGranted by remember { mutableStateOf(false) }
    var heroIndex by remember { mutableIntStateOf(0) }
    var activeHeroLogoUrl by remember { mutableStateOf("") }

    val leftPad = state.leftInsetDp.coerceAtLeast(48).dp
    val rightPad = state.rightInsetDp.coerceAtLeast(48).dp
    val topPad = state.topInsetDp.coerceAtLeast(68).dp

    val safeHeroIndex = if (state.heroItems.isEmpty()) 0 else heroIndex.mod(state.heroItems.size)
    val activeHeroVideo = state.heroItems.getOrNull(safeHeroIndex)
    val nextHeroVideo = if (state.heroItems.size > 1) {
        state.heroItems[(safeHeroIndex + 1) % state.heroItems.size]
    } else {
        null
    }
    val activeHeroModel = remember(activeHeroVideo, safeHeroIndex) {
        activeHeroVideo?.let { buildHeroModel(it, "精选推荐") }
    }

    // Defer Hero 16:9 backdrop + ClearLogo prewarming so first-frame layout & DPAD_DOWN stay 60fps
    LaunchedEffect(state.heroItems) {
        if (!state.privateMode && state.heroItems.isNotEmpty()) {
            delay(900L)
            state.heroItems.take(2).forEach { heroVid ->
                ImmersivePoster.prewarmArtworkAndLogo(activity, heroVid, 1280, 720)
            }
        }
    }

    // Calm slow auto-carousel (every 9.5 seconds while viewing the Hero at the top;
    // reads listState inside coroutine rather than composition scope to avoid scroll recomposition)
    LaunchedEffect(safeHeroIndex, state.heroItems.size, state.privateMode) {
        if (state.heroItems.size > 1 && !state.privateMode) {
            while (true) {
                delay(9500L)
                if (listState.firstVisibleItemIndex == 0 &&
                    activity.asActivity().hasWindowFocus() &&
                    !KinoNetworkDns.isPlaybackActive()
                ) {
                    heroIndex = (safeHeroIndex + 1) % state.heroItems.size
                    break
                }
            }
        }
    }

    // Quantized scroll notifications via snapshotFlow — zero per-frame LaunchedEffect churn
    LaunchedEffect(listState) {
        snapshotFlow {
            if (listState.firstVisibleItemIndex == 0) {
                (listState.firstVisibleItemScrollOffset / 24) * 24
            } else {
                360
            }
        }
            .distinctUntilChanged()
            .collect { quantizedPx ->
                actions.onScrollChanged(quantizedPx)
            }
    }

    // Initial cold-start focus: always land on full-screen Hero CTA first so Page 1 opens as pure full-screen poster
    var heroInitialSnapped by remember { mutableStateOf(false) }
    LaunchedEffect(state.heroItems.isNotEmpty(), state.categories.isNotEmpty(), state.privateMode, state.restoreFocusSerial) {
        if (state.restoreFocusSerial > 0) {
            heroInitialSnapped = true
            initialFocusGranted = true
        } else if (!state.privateMode && state.heroItems.isNotEmpty() && !heroInitialSnapped) {
            heroInitialSnapped = true
            initialFocusGranted = true
            listState.kinoSnapToItem(0, 0)
            heroCtaRequester.requestFocusFrameSynced()
        } else if (!initialFocusGranted && state.privateMode) {
            val target = when {
                state.categories.isNotEmpty() -> requesterFor("cat-${state.categories.first().id}")
                else -> sourceBtnRequester
            }
            runCatching {
                target.requestFocus()
                initialFocusGranted = true
            }
        }
    }

    val coroutineScope = rememberCoroutineScope()
    val hasHeroItem = !state.privateMode && activeHeroModel != null && activeHeroVideo != null
    val hasRow1Item = !state.privateMode && (state.continueWatching.isNotEmpty() || state.hotDramas.isNotEmpty())
    val curatedShelfCount = if (state.privateMode) 0 else state.mergedShelves.count { it.items.isNotEmpty() }
    val libraryWorkbenchIndex = (if (hasHeroItem) 1 else 0) + (if (hasRow1Item) 1 else 0) + curatedShelfCount
    val libraryRowsStartIndex = libraryWorkbenchIndex + 1 +
        (if (state.errorDetail.isNotBlank()) 1 else 0) +
        (if (state.statusText.isNotBlank() && state.libraryVideos.isEmpty() && !state.loading) 1 else 0)

    // Guard flag so Hero CTA onFocused never hijacks scroll while restoring focus to a lower card
    var isRestoringFocus by remember { mutableStateOf(false) }

    // Exact, zero-bounce scroll + focus restoration when returning from Detail/Playback
    LaunchedEffect(state.restoreFocusSerial) {
        if (state.restoreFocusSerial > 0) {
            isRestoringFocus = true
            try {
                val savedKey = state.lastFocusedKey
                // Fast path: if the exact target card is already composed in the retained LazyColumn,
                // focus it immediately on frame 0 without scrolling or bouncing!
                var restored = focusRegistry[savedKey]?.let { req ->
                    runCatching { req.requestFocus(); true }.getOrDefault(false)
                } ?: false
                if (!restored) {
                    if (savedKey.startsWith("lib-")) {
                        val parts = savedKey.split("-")
                        val rowIdx = if (parts.size >= 4) parts[parts.size - 2].toIntOrNull() else null
                        val targetIndex = if (rowIdx != null && rowIdx >= 0) {
                            (libraryRowsStartIndex + rowIdx).coerceAtLeast(libraryWorkbenchIndex)
                        } else {
                            libraryWorkbenchIndex
                        }
                        listState.kinoSnapToItem(targetIndex)
                        withFrameNanos { }
                    } else if (savedKey.startsWith("cat-") || savedKey.startsWith("flt-")) {
                        listState.kinoSnapToItem(libraryWorkbenchIndex)
                        withFrameNanos { }
                    } else if (savedKey == "hero-cta") {
                        listState.kinoSnapToItem(0, 0)
                        withFrameNanos { }
                    }
                    restored = focusRegistry[savedKey]?.let { req ->
                        runCatching { req.requestFocus(); true }.getOrDefault(false)
                    } ?: false
                }
                if (!restored) {
                    withFrameNanos { }
                    withFrameNanos { }
                    restored = focusRegistry[savedKey]?.let { req ->
                        runCatching { req.requestFocus(); true }.getOrDefault(false)
                    } ?: false
                }
                if (!restored) {
                    if (savedKey.startsWith("lib-")) {
                        restored = runCatching { sourceBtnRequester.requestFocus(); true }.getOrDefault(false)
                    } else if (savedKey.startsWith("cw-")) {
                        val firstCw = focusRegistry.entries.firstOrNull { it.key.startsWith("cw-") }?.value
                        if (firstCw != null) {
                            restored = runCatching { firstCw.requestFocus(); true }.getOrDefault(false)
                        }
                    }
                    if (!restored) {
                        val fallbackReq = if (state.privateMode) sourceBtnRequester else heroCtaRequester
                        if (!state.privateMode) {
                            listState.kinoSnapToItem(0, 0)
                            withFrameNanos { }
                        }
                        restored = fallbackReq.requestFocusFrameSynced(maxFrames = 3)
                    }
                    if (!restored) {
                        for (req in focusRegistry.values) {
                            if (runCatching { req.requestFocus(); true }.getOrDefault(false)) {
                                break
                            }
                        }
                    }
                }
            } finally {
                isRestoringFocus = false
            }
        }
    }

    // Triple-tap Up / Down quick-jump navigation (stored in non-observable holder so DPAD presses never trigger root recomposition)
    val navTracker = remember {
        object {
            var currentFocusKey: String = ""
            var upTapCount: Int = 0
            var lastUpTapMs: Long = 0L
            var upSeqStartMs: Long = 0L
            var downTapCount: Int = 0
            var lastDownTapMs: Long = 0L
            var downSeqStartMs: Long = 0L
            var lastTripleJumpMs: Long = 0L
        }
    }
    val notifyFocus: (String) -> Unit = remember(actions) {
        { key: String ->
            navTracker.currentFocusKey = key
            actions.onFocusKeyChanged(key)
        }
    }
    val showHeroLayer by remember { derivedStateOf { listState.firstVisibleItemIndex == 0 } }

    val libraryRows = remember(state.libraryVideos, state.columns) {
        val cols = state.columns.coerceIn(4, 6)
        state.libraryVideos.chunked(cols)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas),
    ) {
        val heroViewportHeight = maxHeight.coerceAtLeast(480.dp)
        // Keep the Hero text/CTA stage sized so Row 1 ("继续观看 / 热门剧集") sits right below
        // without scrolling the Hero ClearLogo/title off the top edge when pressing Down.
        val heroStageHeight = (maxHeight * 0.56f).coerceIn(300.dp, 356.dp)
        val isColdStartLoading = !state.privateMode &&
            state.heroItems.isEmpty() &&
            state.hotDramas.isEmpty() &&
            state.mergedShelves.isEmpty() &&
            state.libraryVideos.isEmpty() &&
            state.errorDetail.isBlank()
        if (isColdStartLoading) {
            CinemaColdStartCurtain()
            return@BoxWithConstraints
        }
        // Full-bleed root-level Official 16:9 Cinema Hero Backdrop (skipped off Page 1 to eliminate GPU overdraw in Library)
        if (!state.privateMode && activeHeroVideo != null && showHeroLayer) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(heroViewportHeight)
                    .align(Alignment.TopCenter),
            ) {
                KinoHeroBackdropImage(
                    activity = activity,
                    video = activeHeroVideo,
                    nextVideo = nextHeroVideo,
                    onLogoUrlResolved = { url -> activeHeroLogoUrl = url },
                    contentAlignment = BiasAlignment(0f, -0.18f),
                    modifier = Modifier.fillMaxSize(),
                )

                // Ultra-light bottom-edge feather only (keeps 100% of Hero poster bright & vivid)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .align(Alignment.BottomCenter)
                        .background(HERO_BOTTOM_FEATHER_BRUSH),
                )

                // Draw-phase scroll-linked veil (reads listState only in drawBehind -> 0 recompositions)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val alpha = when {
                                listState.firstVisibleItemIndex == 0 -> {
                                    val off = listState.firstVisibleItemScrollOffset
                                    if (off <= 60) 0f else ((off - 60) / 360f).coerceIn(0f, 0.92f)
                                }
                                else -> 0.95f
                            }
                            if (alpha > 0.01f) {
                                drawRect(color = KinoComposeTokens.BgCanvas.copy(alpha = alpha))
                            }
                        },
                )
            }
        }

        // Viewport-aware BringIntoViewSpec: when Hero CTA at bottom of Page 1 receives focus,
        // it is already inside the viewport -> return 0f so Page 1 stays 100% full-screen & bright!
        val homeTvBringIntoView = remember {
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(
                    offset: Float,
                    size: Float,
                    containerSize: Float,
                ): Float {
                    val margin = 32f
                    val itemEnd = offset + size
                    return when {
                        offset >= margin && itemEnd <= containerSize - margin -> 0f
                        size >= containerSize - margin * 2 && offset <= margin && itemEnd >= containerSize - margin -> 0f
                        offset < margin -> offset - margin
                        else -> itemEnd - (containerSize - margin)
                    }
                }
            }
        }

        // Foreground scrollable content
        CompositionLocalProvider(LocalBringIntoViewSpec provides homeTvBringIntoView) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .focusRestorer()
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    if (ev.nativeKeyEvent.repeatCount > 0) {
                        navTracker.upTapCount = 0
                        navTracker.downTapCount = 0
                        return@onPreviewKeyEvent false
                    }
                    val now = android.os.SystemClock.uptimeMillis()
                    val inLibraryHeader = navTracker.currentFocusKey == "lib-source-btn" ||
                        navTracker.currentFocusKey == "lib-filter-btn" ||
                        navTracker.currentFocusKey == "lib-filter-clear" ||
                        navTracker.currentFocusKey.startsWith("cat-") ||
                        navTracker.currentFocusKey.startsWith("flt-") ||
                        navTracker.currentFocusKey.startsWith("filter-")
                    val inLibraryGrid = navTracker.currentFocusKey.startsWith("lib-") && !inLibraryHeader
                    when (ev.key) {
                        Key.DirectionUp -> {
                            navTracker.downTapCount = 0
                            if (now - navTracker.lastTripleJumpMs < 450L) {
                                navTracker.upTapCount = 0
                                return@onPreviewKeyEvent false
                            }
                            if (navTracker.upTapCount > 0 && now - navTracker.lastUpTapMs <= 240L && now - navTracker.upSeqStartMs <= 520L) {
                                navTracker.upTapCount++
                            } else {
                                navTracker.upTapCount = 1
                                navTracker.upSeqStartMs = now
                            }
                            navTracker.lastUpTapMs = now
                            if (navTracker.upTapCount >= 3 && now - navTracker.upSeqStartMs <= 520L) {
                                navTracker.upTapCount = 0
                                val curIdx = listState.firstVisibleItemIndex
                                if (inLibraryGrid || curIdx > libraryWorkbenchIndex) {
                                    navTracker.lastTripleJumpMs = now
                                    coroutineScope.launch {
                                        listState.kinoScrollToItem(libraryWorkbenchIndex, 0)
                                        withFrameNanos { }
                                        val activeCatKey = if (state.activeCategoryId.isNotBlank()) "cat-${state.activeCategoryId}" else ""
                                        val ok = focusRegistry[activeCatKey]?.requestFocusFrameSynced(maxFrames = 3) ?: false
                                        if (!ok) sourceBtnRequester.requestFocusFrameSynced(maxFrames = 3)
                                    }
                                    true
                                } else if (inLibraryHeader || curIdx > 0 || listState.firstVisibleItemScrollOffset > 0) {
                                    navTracker.lastTripleJumpMs = now
                                    coroutineScope.launch {
                                        listState.kinoScrollToItem(0, 0)
                                        heroCtaRequester.requestFocusFrameSynced(maxFrames = 3)
                                    }
                                    true
                                } else {
                                    false
                                }
                            } else {
                                false
                            }
                        }
                        Key.DirectionDown -> {
                            navTracker.upTapCount = 0
                            if (now - navTracker.lastTripleJumpMs < 450L) {
                                navTracker.downTapCount = 0
                                return@onPreviewKeyEvent false
                            }
                            if (navTracker.downTapCount > 0 && now - navTracker.lastDownTapMs <= 240L && now - navTracker.downSeqStartMs <= 520L) {
                                navTracker.downTapCount++
                            } else {
                                navTracker.downTapCount = 1
                                navTracker.downSeqStartMs = now
                            }
                            navTracker.lastDownTapMs = now
                            if (navTracker.downTapCount >= 3 && now - navTracker.downSeqStartMs <= 520L && !inLibraryGrid && !inLibraryHeader) {
                                navTracker.downTapCount = 0
                                navTracker.lastTripleJumpMs = now
                                coroutineScope.launch {
                                    listState.kinoScrollToItem(libraryWorkbenchIndex, 0)
                                    withFrameNanos { }
                                    val activeCatKey = if (state.activeCategoryId.isNotBlank()) "cat-${state.activeCategoryId}" else ""
                                    val ok = focusRegistry[activeCatKey]?.requestFocusFrameSynced(maxFrames = 3) ?: false
                                    if (!ok) sourceBtnRequester.requestFocusFrameSynced(maxFrames = 3)
                                }
                                true
                            } else {
                                false
                            }
                        }
                        Key.Menu -> {
                            navTracker.upTapCount = 0
                            navTracker.downTapCount = 0
                            if ((inLibraryHeader || inLibraryGrid) && state.showFilterToggle && !state.subCategoriesExpanded) {
                                actions.onToggleSubCategories()
                                true
                            } else {
                                false
                            }
                        }
                        else -> {
                            navTracker.upTapCount = 0
                            navTracker.downTapCount = 0
                            false
                        }
                    }
                },
            contentPadding = PaddingValues(bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 1. Cinema Hero Stage with Extracted Official ClearLogo Artistic Title
            if (!state.privateMode && activeHeroModel != null && activeHeroVideo != null) {
                item(key = "home-hero-stage") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(heroStageHeight),
                    ) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxHeight()
                                .fillMaxWidth(0.62f)
                                .padding(
                                    start = leftPad,
                                    end = rightPad,
                                    top = 16.dp,
                                    bottom = 12.dp,
                                ),
                            verticalArrangement = Arrangement.Bottom,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f, fill = false),
                                verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
                            ) {
                                BasicText(
                                    text = activeHeroModel.eyebrow,
                                    maxLines = 1,
                                    style = TextStyle(
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = KinoComposeTokens.TextSecondary,
                                    ),
                                )

                                KinoClearLogoTitle(
                                    activity = activity,
                                    logoUrl = activeHeroLogoUrl,
                                    fallbackTitle = activeHeroModel.title,
                                    maxLogoHeight = 68.dp,
                                    maxLogoWidth = 380.dp,
                                )

                                if (activeHeroModel.scoreValue.isNotBlank() || activeHeroModel.metaLine.isNotBlank()) {
                                    val heroBrand = if (activeHeroVideo.id.startsWith("curated:tmdb:")) {
                                        ComposeRatingBrand.TMDB
                                    } else {
                                        ComposeRatingBrand.DOUBAN
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (activeHeroModel.scoreValue.isNotBlank()) {
                                            KinoComposeRatingBadge(
                                                activity = activity,
                                                item = ComposeRatingItem(
                                                    brand = heroBrand,
                                                    scoreText = activeHeroModel.scoreValue,
                                                ),
                                            )
                                        }
                                        if (activeHeroModel.metaLine.isNotBlank()) {
                                            BasicText(
                                                text = activeHeroModel.metaLine,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = TextStyle(
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = KinoComposeTokens.TextSecondary,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            )
                                        }
                                    }
                                }

                                if (activeHeroModel.description.isNotBlank()) {
                                    BasicText(
                                        text = activeHeroModel.description,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        style = TextStyle(
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp,
                                            color = Color(0xDCEEEFF4),
                                        ),
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                TvObsidianFocusSurface(
                                    onClick = { actions.onOpenCurated(activeHeroVideo, "hero-cta") },
                                    focusRequester = heroCtaRequester,
                                    cornerRadius = 999.dp,
                                    restColor = KinoComposeTokens.GlassHigh,
                                    restStroke = KinoComposeTokens.StrokeSpecular,
                                    invertOnFocus = true,
                                    focusScale = 1.035f,
                                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 11.dp),
                                    onFocused = {
                                        if (!isRestoringFocus) {
                                            notifyFocus("hero-cta")
                                            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                                                coroutineScope.launch { listState.kinoScrollToItem(0, 0) }
                                            }
                                        }
                                    },
                                    modifier = Modifier.onPreviewKeyEvent { ev ->
                                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when (ev.key) {
                                            Key.DirectionLeft -> {
                                                if (state.heroItems.size > 1) {
                                                    heroIndex = (safeHeroIndex - 1 + state.heroItems.size) % state.heroItems.size
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                            Key.DirectionRight -> {
                                                if (state.heroItems.size > 1) {
                                                    heroIndex = (safeHeroIndex + 1) % state.heroItems.size
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                            Key.DirectionUp -> {
                                                // Top navigation bar is hidden by default and only opens via Menu key.
                                                true
                                            }
                                            else -> false
                                        }
                                    },
                                ) { focused ->
                                    BasicText(
                                        text = "立即观看",
                                        style = TextStyle(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                        ),
                                    )
                                }

                                if (state.heroItems.size > 1) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        val count = state.heroItems.size.coerceAtMost(10)
                                        for (i in 0 until count) {
                                            val isSelected = i == safeHeroIndex
                                            val pillWState = animateDpAsState(
                                                targetValue = if (isSelected) 22.dp else 6.dp,
                                                animationSpec = if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) snap() else tween(durationMillis = MotionTokens.DURATION_STANDARD_MS, easing = FastOutSlowInEasing),
                                                label = "heroIndicatorW",
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .layout { measurable, constraints ->
                                                        val wPx = pillWState.value.roundToPx().coerceAtLeast(1)
                                                        val placeable = measurable.measure(constraints.copy(minWidth = wPx, maxWidth = wPx))
                                                        layout(wPx, placeable.height) { placeable.place(0, 0) }
                                                    }
                                                    .height(5.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(
                                                        if (isSelected) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.BorderFocusMuted,
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item(key = "home-top-spacer") {
                    Spacer(modifier = Modifier.height(topPad + 12.dp))
                }
            }

            // 2. Row 1: "继续观看" (first 2 cards) + "热门剧集" (豆瓣 + TMDB 合并去重) on the SAME row
            if (!state.privateMode && (state.continueWatching.isNotEmpty() || state.hotDramas.isNotEmpty())) {
                item(key = "home-continue-and-dramas-row") {
                    val topTwoHistory = remember(state.continueWatching) {
                        state.continueWatching.take(2)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown &&
                                    ev.key == Key.DirectionUp &&
                                    hasHeroItem
                                ) {
                                    coroutineScope.launch {
                                        listState.kinoScrollToItem(0, 0)
                                        heroCtaRequester.requestFocusFrameSynced(maxFrames = 3)
                                    }
                                    true
                                } else {
                                    false
                                }
                            },
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (topTwoHistory.isNotEmpty()) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CompactPanelHeader(
                                    title = "继续观看",
                                    countText = "${topTwoHistory.size}",
                                )
                                Row(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    topTwoHistory.forEachIndexed { idx, card ->
                                        val fKey = "hist-${card.entry.site}-${card.entry.id}-$idx"
                                        TvComposePosterCard(
                                            activity = activity,
                                            title = card.title,
                                            posterUrl = card.posterUrl,
                                            topBadge = card.badge,
                                            progressFraction = card.progressFraction,
                                            cardWidth = 138.dp,
                                            focusRequester = requesterFor(fKey),
                                            onFocused = { notifyFocus(fKey) },
                                            onClick = { actions.onOpenHistory(card.entry, fKey) },
                                        )
                                    }
                                }
                            }

                            if (state.hotDramas.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 34.dp)
                                        .width(1.dp)
                                        .height(190.dp)
                                        .background(KinoComposeTokens.StrokeHairline),
                                )
                            }
                        }

                        if (state.hotDramas.isNotEmpty()) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CompactPanelHeader(
                                    title = "热门剧集",
                                    countText = "${state.hotDramas.size}",
                                )
                                val dramaRowState = rememberLazyListState()
                                LazyRow(
                                    state = dramaRowState,
                                    modifier = Modifier.fillMaxWidth().focusRestorer(),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    itemsIndexed(
                                        items = state.hotDramas,
                                        key = { idx, v -> "drama-${v.id}-$idx" },
                                        contentType = { _, _ -> "home_drama_card" },
                                    ) { idx, video ->
                                        val fKey = remember(video.id, idx) { "drama-${video.id}-$idx" }
                                        val displayTitle = remember(video.title) { sanitizeHomeTitle(video.title) }
                                        val ratingBadge = remember(video) { formatMergedSourceBadge(video) }
                                        val updateBadge = remember(video) { formatOngoingEpisodeBadge(video, isMovie = false) }
                                        val onCardFocused = remember(fKey) { { notifyFocus(fKey) } }
                                        val onCardClick = remember(video, fKey, actions) { { actions.onOpenCurated(video, fKey) } }
                                        TvComposePosterCard(
                                            activity = activity,
                                            title = displayTitle,
                                            posterUrl = video.poster,
                                            topBadge = ratingBadge,
                                            topLeftBadge = updateBadge,
                                            bottomBadge = video.year,
                                            cardWidth = 138.dp,
                                            focusRequester = requesterFor(fKey),
                                            onFocused = onCardFocused,
                                            onClick = onCardClick,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Full-Width Multi-Source Merged & Deduplicated Rows (热门电影 / 热门动漫 / 热门综艺)
            if (!state.privateMode) {
                state.mergedShelves.forEach { shelf ->
                    item(key = "home-merged-${shelf.key}") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(modifier = Modifier.padding(start = leftPad, end = rightPad)) {
                                CompactPanelHeader(
                                    title = shelf.title,
                                    countText = "${shelf.items.size}",
                                )
                            }
                            val shelfRowState = rememberLazyListState()
                            LazyRow(
                                state = shelfRowState,
                                modifier = Modifier.fillMaxWidth().focusRestorer(),
                                contentPadding = PaddingValues(start = leftPad, end = rightPad, top = 8.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                itemsIndexed(
                                    items = shelf.items,
                                    key = { idx, v -> "${shelf.key}-${v.id}-$idx" },
                                    contentType = { _, _ -> "home_shelf_card" },
                                ) { idx, video ->
                                    val fKey = remember(shelf.key, video.id, idx) { "${shelf.key}-${video.id}-$idx" }
                                    val displayTitle = remember(video.title) { sanitizeHomeTitle(video.title) }
                                    val ratingBadge = remember(video) { formatMergedSourceBadge(video) }
                                    val isMovieShelf = shelf.key == "movies" || video.tag == "电影"
                                    val updateBadge = remember(video, isMovieShelf) { formatOngoingEpisodeBadge(video, isMovie = isMovieShelf) }
                                    val onCardFocused = remember(fKey) { { notifyFocus(fKey) } }
                                    val onCardClick = remember(video, fKey, actions) { { actions.onOpenCurated(video, fKey) } }
                                    TvComposePosterCard(
                                        activity = activity,
                                        title = displayTitle,
                                        posterUrl = video.poster,
                                        topBadge = ratingBadge,
                                        topLeftBadge = updateBadge,
                                        bottomBadge = video.year,
                                        cardWidth = 140.dp,
                                        focusRequester = requesterFor(fKey),
                                        onFocused = onCardFocused,
                                        onClick = onCardClick,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Source Library Workbench Header + Controls Directly BELOW Title (Left-Aligned & Effortlessly Focusable!)
            item(key = "home-library-workbench") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Title row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BasicText(
                            text = if (state.siteName.isNotBlank()) "片库 · ${state.siteName}" else "来源片库",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                        )

                        if (state.totalPages > 1) {
                            val pageText = if (state.totalPages <= 9999) {
                                "第 ${state.page} / ${state.totalPages} 页"
                            } else {
                                "第 ${state.page} 页"
                            }
                            BasicText(
                                text = pageText,
                                style = TextStyle(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = KinoComposeTokens.TextMuted,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }

                        if (state.activeFilterNote.isNotBlank()) {
                            BasicText(
                                text = "·  ${state.activeFilterNote}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    color = KinoComposeTokens.CinemaGold,
                                ),
                            )
                        }
                    }

                    // Row A (Directly below 片库 title, ALL left-aligned on one seamless D-pad strip):
                    // [ 切换来源 ] [ 筛选 ▾ ] | Source-native primary categories (最新, top250, 剧集, 电影, ...)
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().focusRestorer(),
                        contentPadding = PaddingValues(start = leftPad, end = rightPad, top = 6.dp, bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item(key = "lib-ctrl-source") {
                            TvComposeFilterChip(
                                label = "切换来源",
                                selected = false,
                                focusRequester = sourceBtnRequester,
                                onFocused = { notifyFocus("lib-source-btn") },
                                onClick = actions.onOpenSourcePicker,
                            )
                        }

                        if (state.showFilterToggle) {
                            item(key = "lib-ctrl-filter") {
                                val activeSummary = remember(state.filterGroups) {
                                    state.filterGroups.mapNotNull { g ->
                                        if (g.selectedValue.isBlank()) null
                                        else g.choices.firstOrNull { it.value == g.selectedValue }?.label
                                    }.take(2).joinToString(" · ")
                                }
                                val filterLabel = when {
                                    activeSummary.isNotBlank() && state.activeFilterCount > 2 ->
                                        "筛选 · $activeSummary +${state.activeFilterCount - 2} ▾"
                                    activeSummary.isNotBlank() ->
                                        "筛选 · $activeSummary ▾"
                                    state.activeFilterCount > 0 ->
                                        "筛选 · ${state.activeFilterCount} ▾"
                                    else ->
                                        "筛选 ▾"
                                }
                                TvComposeFilterChip(
                                    label = filterLabel,
                                    selected = state.activeFilterCount > 0 || state.subCategoriesExpanded,
                                    focusRequester = filterBtnRequester,
                                    onFocused = { notifyFocus("lib-filter-btn") },
                                    onClick = actions.onToggleSubCategories,
                                )
                            }
                            if (state.activeFilterCount > 0) {
                                item(key = "lib-ctrl-clear") {
                                    TvComposeFilterChip(
                                        label = "清空",
                                        selected = false,
                                        focusRequester = requesterFor("lib-filter-clear"),
                                        onFocused = { notifyFocus("lib-filter-clear") },
                                        onClick = actions.onClearFilters,
                                    )
                                }
                            }
                        }

                        if (state.categories.isNotEmpty()) {
                            item(key = "lib-ctrl-divider") {
                                Box(
                                    modifier = Modifier
                                        .width(1.dp)
                                        .height(20.dp)
                                        .background(KinoComposeTokens.StrokeHairline),
                                )
                            }
                        }

                        itemsIndexed(
                            items = state.categories,
                            key = { idx, c -> "cat-${c.id}-$idx" },
                            contentType = { _, _ -> "home_category_chip" },
                        ) { _, cat ->
                            val fKey = "cat-${cat.id}"
                            val isSelected = cat.id == state.activeCategoryId
                            val labelWithHint = if (isSelected && state.showFilterToggle) {
                                "${cat.name} ${if (state.subCategoriesExpanded) "▴" else "▾"}"
                            } else {
                                cat.name
                            }
                            TvComposeFilterChip(
                                label = labelWithHint,
                                selected = isSelected,
                                focusRequester = requesterFor(fKey),
                                onFocused = { notifyFocus(fKey) },
                                onClick = { actions.onSelectCategory(cat.id) },
                            )
                        }
                    }

                    // Multi-dimension filter sheet renders as a dedicated zero-reflow overlay below
                }
            }

            // 5. Error Self-Rescue Card
            if (state.errorDetail.isNotBlank()) {
                item(key = "home-library-error") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad)
                            .clip(RoundedCornerShape(16.dp))
                            .background(KinoComposeTokens.GlassLow)
                            .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(16.dp))
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BasicText(
                            text = "来源加载失败",
                            style = TextStyle(
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                        )
                        BasicText(
                            text = state.errorDetail,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            TvObsidianFocusSurface(
                                onClick = actions.onRefreshCategory,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassMid,
                                restStroke = KinoComposeTokens.StrokeSpecular,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                            ) { focused ->
                                BasicText(
                                    text = "重试加载",
                                    style = TextStyle(
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                            TvObsidianFocusSurface(
                                onClick = actions.onOpenSourcePicker,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                            ) { focused ->
                                BasicText(
                                    text = "切换来源",
                                    style = TextStyle(
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            // 6. Library Status Hint
            if (state.statusText.isNotBlank() && state.libraryVideos.isEmpty() && state.errorDetail.isBlank()) {
                item(key = "home-library-status") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad, top = 12.dp, bottom = 12.dp),
                    ) {
                        BasicText(
                            text = state.statusText,
                            style = TextStyle(
                                fontSize = 14.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }
                }
            }

            // 7. Multi-Column Library Poster Wall
            val cols = state.columns.coerceIn(4, 6)
            itemsIndexed(
                items = libraryRows,
                key = { rowIdx, row -> "lib-row-$rowIdx-${row.firstOrNull()?.id.orEmpty()}" },
                contentType = { _, _ -> "home_library_row" },
            ) { rowIdx, rowVideos ->
                if (rowIdx >= libraryRows.size - 3 && state.hasMore && !state.loading) {
                    LaunchedEffect(state.page, state.libraryVideos.size) {
                        actions.onLoadMore()
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = leftPad, end = rightPad, top = 6.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    for (colIdx in 0 until cols) {
                        val video = rowVideos.getOrNull(colIdx)
                        if (video != null) {
                            val fKey = remember(video.id, rowIdx, colIdx) { "lib-${video.id}-$rowIdx-$colIdx" }
                            val displayTitle = remember(video.title) { sanitizeHomeTitle(video.title) }
                            val onCardFocused = remember(fKey) { { notifyFocus(fKey) } }
                            val onCardClick = remember(video, fKey, actions) { { actions.onOpenLibraryVideo(video, fKey) } }
                            TvComposePosterCard(
                                activity = activity,
                                title = displayTitle,
                                posterUrl = video.poster,
                                topBadge = video.remarks,
                                bottomBadge = video.year,
                                focusRequester = requesterFor(fKey),
                                onFocused = onCardFocused,
                                onClick = onCardClick,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            // 8. Seamless Auto-Pagination Footer (no "加载下一页" button)
            if (state.hasMore || state.loading) {
                item(key = "home-library-footer") {
                    if (state.hasMore && !state.loading) {
                        LaunchedEffect(state.page, state.libraryVideos.size) {
                            actions.onLoadMore()
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad, top = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (state.loading) {
                            BasicText(
                                text = "正在加载更多内容…",
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    color = KinoComposeTokens.TextMuted,
                                ),
                            )
                        }
                    }
                }
            }
        }
        }

        if (state.subCategoriesExpanded && state.filterGroups.isNotEmpty()) {
            KinoLibraryFilterOverlay(
                siteName = state.siteName,
                filterGroups = state.filterGroups,
                onApply = { draft -> actions.onApplyFilterSelections(draft) },
                onClear = { actions.onClearFilters() },
                onDismiss = { actions.onToggleSubCategories() },
            )
        }
    }
}

@Composable
private fun KinoLibraryFilterOverlay(
    siteName: String,
    filterGroups: List<ComposeHomeFilterGroup>,
    onApply: (Map<String, String>) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draftSelections by remember(filterGroups) {
        mutableStateOf(
            buildMap {
                for (g in filterGroups) {
                    if (g.selectedValue.isNotBlank()) put(g.key, g.selectedValue)
                }
            },
        )
    }
    val firstChipRequester = remember { FocusRequester() }
    val applyBtnRequester = remember { FocusRequester() }
    val draftCount = draftSelections.values.count { it.isNotBlank() }

    LaunchedEffect(filterGroups.isNotEmpty()) {
        val ok = firstChipRequester.requestFocusFrameSynced(maxFrames = 4)
        if (!ok) {
            applyBtnRequester.requestFocusFrameSynced(maxFrames = 3)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim.copy(alpha = 0.84f))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape || ev.key == Key.Menu)) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        text = if (siteName.isNotBlank()) "筛选 · $siteName" else "片库筛选",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = if (draftCount > 0) "已选 $draftCount 项条件，按「应用筛选」一次性刷新片库" else "可先勾选多个条件，再按「应用筛选」一次生效",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.5.sp,
                        ),
                    )
                }
                if (draftCount > 0) {
                    TvComposeFilterChip(
                        label = "重置",
                        selected = false,
                        onClick = {
                            draftSelections = emptyMap()
                        },
                    )
                }
                TvComposeFilterChip(
                    label = if (draftCount > 0) "应用筛选 ($draftCount)" else "应用筛选",
                    selected = true,
                    focusRequester = applyBtnRequester,
                    onClick = {
                        if (draftSelections.isEmpty()) {
                            onClear()
                        } else {
                            onApply(draftSelections)
                        }
                    },
                )
                TvComposeFilterChip(
                    label = "取消",
                    selected = false,
                    onClick = onDismiss,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(KinoComposeTokens.StrokeHairline),
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .focusRestorer(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                itemsIndexed(
                    items = filterGroups,
                    key = { _, g -> "modal-grp-${g.key}" },
                    contentType = { _, _ -> "filter_modal_group" },
                ) { groupIdx, group ->
                    val currentVal = draftSelections[group.key].orEmpty()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BasicText(
                            text = group.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (currentVal.isNotBlank()) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextMuted,
                            ),
                            modifier = Modifier.width(56.dp),
                        )
                        LazyRow(
                            modifier = Modifier.weight(1f).focusRestorer(),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = group.choices,
                                key = { idx, ch -> "modal-flt-${group.key}-${ch.value}-$idx" },
                                contentType = { _, _ -> "filter_modal_chip" },
                            ) { choiceIdx, ch ->
                                val isSel = currentVal == ch.value
                                TvComposeFilterChip(
                                    label = ch.label,
                                    selected = isSel,
                                    focusRequester = if (groupIdx == 0 && choiceIdx == 0) firstChipRequester else null,
                                    onClick = {
                                        val next = LinkedHashMap(draftSelections)
                                        if (ch.value.isBlank() || isSel) {
                                            next.remove(group.key)
                                        } else {
                                            next[group.key] = ch.value
                                        }
                                        draftSelections = next
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactPanelHeader(
    title: String,
    countText: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.TextPrimary,
            ),
        )
        if (countText.isNotBlank()) {
            BasicText(
                text = countText,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KinoComposeTokens.TextMuted,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

private fun formatMergedSourceBadge(video: Cms.Video): String {
    val score = video.doubanScore.trim()
    if (score.isBlank() || score == "0" || score == "0.0") return ""
    return "★ $score"
}

/**
 * Shows an ongoing update pill (e.g. "更新至5集") in the top-left corner ONLY for currently
 * airing series/anime. Movies and completed shows ("全12话", "全24集") return empty so cards
 * stay clean with just the top-right rating pill.
 */
private fun formatOngoingEpisodeBadge(video: Cms.Video, isMovie: Boolean): String {
    if (isMovie) return ""
    val r = video.remarks.trim()
    if (r.isEmpty()) return ""
    if (!r.contains("更新至")) return ""
    return r.replace("更新至第", "更新至")
}

private fun buildHeroModel(video: Cms.Video, eyebrow: String): ComposeHeroItem {
    val art = video.backdrop.ifBlank { video.poster }
    val parts = ArrayList<String>(4)
    if (video.year.isNotBlank()) parts.add(video.year.trim())
    if (video.area.isNotBlank()) parts.add(video.area.trim())
    if (video.genre.isNotBlank()) parts.add(video.genre.trim())
    val remarkTrim = video.remarks.trim()
    val isDuplicateRatingRemark =
        remarkTrim.startsWith("TMDB ") ||
            remarkTrim.startsWith("豆瓣 ") ||
            remarkTrim.startsWith("IMDb ") ||
            remarkTrim.startsWith("BGM ")
    if (remarkTrim.isNotBlank() && !isDuplicateRatingRemark && parts.size < 3) {
        parts.add(remarkTrim)
    }
    val scoreVal = video.doubanScore
        .takeIf { it.isNotBlank() && it != "0" && it != "0.0" }
        ?.trim()
        .orEmpty()
    return ComposeHeroItem(
        id = video.id.ifBlank { video.title },
        title = sanitizeHomeTitle(video.title),
        eyebrow = eyebrow,
        artworkUrl = art,
        metaLine = parts.joinToString(" · "),
        scoreValue = scoreVal,
        description = video.description.trim(),
    )
}

private fun sanitizeHomeTitle(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val cleaned = com.poixtig.kino.TvTitleNormalizer.cleanDisplayTitle(trimmed)?.trim().orEmpty()
    return cleaned.ifEmpty { trimmed }
}

@Composable
private fun CinemaColdStartCurtain() {
    val transition = rememberInfiniteTransition(label = "cinemaStartupPulse")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "startupSweep",
    )
    val glowAlpha by transition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.56f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = MotionTokens.DURATION_LOGO_LOOP_MS, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "startupGlow",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Canvas(modifier = Modifier.size(46.dp)) {
                drawCircle(
                    color = KinoComposeTokens.FocusFillPearl.copy(alpha = glowAlpha * 0.14f),
                    radius = size.minDimension * 0.56f,
                )
                drawArc(
                    color = KinoComposeTokens.SurfaceChipSelected,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = 2.6.dp.toPx()),
                )
                drawArc(
                    color = KinoComposeTokens.FocusFillPearl.copy(alpha = 0.92f),
                    startAngle = sweep,
                    sweepAngle = 108f,
                    useCenter = false,
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            BasicText(
                text = "正在准备影院片库…",
                style = TextStyle(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = KinoComposeTokens.TextMutedCool,
                ),
            )
        }
    }
}
