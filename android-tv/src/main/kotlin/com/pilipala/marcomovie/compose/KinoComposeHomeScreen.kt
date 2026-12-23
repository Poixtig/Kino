// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pilipala.marcomovie.Cms
import com.pilipala.marcomovie.MainActivity
import com.pilipala.marcomovie.WatchHistory

internal data class ComposeHomeHistoryCard(
    val entry: WatchHistory.Entry,
    val title: String,
    val posterUrl: String,
    val badge: String,
    val progressFraction: Float,
)

internal data class ComposeHomeShelf(
    val key: String,
    val title: String,
    val items: List<Cms.Video>,
)

internal data class ComposeHomeCategoryTab(
    val id: String,
    val name: String,
)

internal data class KinoComposeHomeUiState(
    val privateMode: Boolean = false,
    val heroItems: List<Cms.Video> = emptyList(),
    val continueWatching: List<ComposeHomeHistoryCard> = emptyList(),
    val shelves: List<ComposeHomeShelf> = emptyList(),
    val siteName: String = "",
    val categories: List<ComposeHomeCategoryTab> = emptyList(),
    val activeCategoryId: String = "",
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
)

internal class KinoComposeHomeActions(
    val onOpenCurated: (Cms.Video) -> Unit,
    val onOpenHistory: (WatchHistory.Entry) -> Unit,
    val onOpenLibraryVideo: (Cms.Video) -> Unit,
    val onSelectCategory: (String) -> Unit,
    val onOpenSourcePicker: () -> Unit,
    val onOpenFilters: () -> Unit,
    val onRefreshCategory: () -> Unit,
    val onLoadMore: () -> Unit,
    val onFocusDock: () -> Unit,
)

/**
 * Full Jetpack Compose Android TV Home + Source Library screen.
 * Unifies the cinema Hero stage, focus-restoring horizontal curated shelves, and the
 * multi-column source library grid inside a single 60fps obsidian LazyColumn.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeHomeScreen(
    activity: MainActivity,
    state: KinoComposeHomeUiState,
    actions: KinoComposeHomeActions,
) {
    val listState = rememberLazyListState()
    val heroCtaRequester = remember { FocusRequester() }
    val firstCategoryRequester = remember { FocusRequester() }
    val sourceBtnRequester = remember { FocusRequester() }
    var initialFocusGranted by remember { mutableStateOf(false) }

    var heroIndex by remember { mutableIntStateOf(0) }
    var previewVideo by remember { mutableStateOf<Cms.Video?>(null) }
    var previewEyebrow by remember { mutableStateOf("") }

    val leftPad = state.leftInsetDp.dp
    val rightPad = state.rightInsetDp.dp
    val topPad = state.topInsetDp.dp

    // Safe hero index clamp
    val safeHeroIndex = if (state.heroItems.isEmpty()) 0 else heroIndex.mod(state.heroItems.size)
    val activeHeroVideo = previewVideo ?: state.heroItems.getOrNull(safeHeroIndex)
    val activeHeroModel = remember(activeHeroVideo, previewEyebrow, safeHeroIndex) {
        activeHeroVideo?.let { v ->
            val eyebrow = previewEyebrow.ifBlank { "精选推荐" }
            buildHeroModel(v, eyebrow)
        }
    }

    LaunchedEffect(state.heroItems.isNotEmpty(), state.categories.isNotEmpty(), state.privateMode) {
        if (!initialFocusGranted) {
            val target = when {
                !state.privateMode && state.heroItems.isNotEmpty() -> heroCtaRequester
                state.categories.isNotEmpty() -> firstCategoryRequester
                else -> sourceBtnRequester
            }
            runCatching {
                target.requestFocus()
                initialFocusGranted = true
            }
        }
    }

    val libraryRows = remember(state.libraryVideos, state.columns) {
        val cols = state.columns.coerceIn(4, 6)
        state.libraryVideos.chunked(cols)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 52.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 1. Cinema Hero Stage (Curated Mode)
            if (!state.privateMode && activeHeroModel != null && activeHeroVideo != null) {
                item(key = "home-hero-stage") {
                    TvComposeHeroStage(
                        activity = activity,
                        item = activeHeroModel,
                        totalDots = state.heroItems.size,
                        activeDot = safeHeroIndex,
                        topInsetDp = topPad,
                        leftInsetDp = leftPad,
                        rightInsetDp = rightPad,
                        onPlayClick = {
                            val target = previewVideo ?: state.heroItems.getOrNull(safeHeroIndex)
                            if (target != null) actions.onOpenCurated(target)
                        },
                        onPrevHero = {
                            if (state.heroItems.isNotEmpty()) {
                                previewVideo = null
                                previewEyebrow = ""
                                heroIndex = (safeHeroIndex - 1 + state.heroItems.size) % state.heroItems.size
                            }
                        },
                        onNextHero = {
                            if (state.heroItems.isNotEmpty()) {
                                previewVideo = null
                                previewEyebrow = ""
                                heroIndex = (safeHeroIndex + 1) % state.heroItems.size
                            }
                        },
                        onEscapeUp = actions.onFocusDock,
                        ctaFocusRequester = heroCtaRequester,
                    )
                }
            } else {
                item(key = "home-top-spacer") {
                    Spacer(modifier = Modifier.height(topPad))
                }
            }

            // 2. Continue Watching Shelf (with native focusRestorer)
            if (!state.privateMode && state.continueWatching.isNotEmpty()) {
                item(key = "shelf-continue-watching") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SectionHeaderRow(
                            title = "继续观看",
                            trailingCount = "${state.continueWatching.size}",
                            leftPad = leftPad,
                            rightPad = rightPad,
                        )
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRestorer(),
                            contentPadding = PaddingValues(start = leftPad, end = rightPad, top = 6.dp, bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            itemsIndexed(
                                items = state.continueWatching,
                                key = { idx, item -> "hist:${item.entry.key()}:$idx" },
                            ) { idx, card ->
                                TvComposePosterCard(
                                    activity = activity,
                                    title = card.title,
                                    posterUrl = card.posterUrl,
                                    onClick = { actions.onOpenHistory(card.entry) },
                                    topBadge = card.badge,
                                    progressFraction = card.progressFraction,
                                    cardWidth = 148.dp,
                                    onFocused = {
                                        previewVideo = Cms.Video().apply {
                                            id = card.entry.id ?: ""
                                            title = card.title
                                            poster = card.posterUrl
                                            remarks = card.badge
                                        }
                                        previewEyebrow = "继续观看"
                                    },
                                    onKeyLeftEdge = if (idx == 0 && state.leftDockActive) {
                                        {
                                            actions.onFocusDock()
                                            true
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 3. Curated Shelves (Hot Dramas / Movies / Anime / Variety) with focusRestorer
            if (!state.privateMode) {
                for (shelf in state.shelves) {
                    if (shelf.items.isEmpty()) continue
                    item(key = "shelf-${shelf.key}") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            SectionHeaderRow(
                                title = shelf.title,
                                trailingCount = "${shelf.items.size}",
                                leftPad = leftPad,
                                rightPad = rightPad,
                            )
                            LazyRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRestorer(),
                                contentPadding = PaddingValues(start = leftPad, end = rightPad, top = 6.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                itemsIndexed(
                                    items = shelf.items,
                                    key = { idx, v -> "${shelf.key}:${v.id}:$idx" },
                                ) { idx, video ->
                                    TvComposePosterCard(
                                        activity = activity,
                                        title = video.title,
                                        posterUrl = video.poster,
                                        onClick = { actions.onOpenCurated(video) },
                                        topBadge = formatTopBadge(video),
                                        bottomBadge = video.year,
                                        cardWidth = 146.dp,
                                        onFocused = {
                                            previewVideo = video
                                            previewEyebrow = shelf.title
                                        },
                                        onKeyLeftEdge = if (idx == 0 && state.leftDockActive) {
                                            {
                                                actions.onFocusDock()
                                                true
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Source Library Toolbar (Source Switcher + Filter + Refresh)
            item(key = "library-header-bar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = leftPad, end = rightPad, top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BasicText(
                        text = "片库",
                        style = TextStyle(
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                    )
                    Spacer(modifier = Modifier.width(4.dp))

                    TvObsidianFocusSurface(
                        onClick = actions.onOpenSourcePicker,
                        focusRequester = sourceBtnRequester,
                        cornerRadius = 999.dp,
                        restColor = KinoComposeTokens.GlassMid,
                        restStroke = KinoComposeTokens.StrokeSpecular,
                        invertOnFocus = true,
                        focusScale = 1.04f,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        modifier = Modifier.onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft && state.leftDockActive) {
                                actions.onFocusDock()
                                true
                            } else {
                                false
                            }
                        },
                    ) { focused ->
                        BasicText(
                            text = "${state.siteName.ifBlank { "选择片源" }} ▾",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                        )
                    }

                    if (state.showFilterToggle) {
                        val filterLabel = if (state.activeFilterCount > 0) {
                            "筛选 · ${state.activeFilterCount}"
                        } else {
                            "筛选"
                        }
                        TvComposeFilterChip(
                            label = filterLabel,
                            selected = state.activeFilterCount > 0,
                            onClick = actions.onOpenFilters,
                        )
                    }

                    TvObsidianFocusSurface(
                        onClick = actions.onRefreshCategory,
                        cornerRadius = 999.dp,
                        restColor = KinoComposeTokens.GlassLow,
                        restStroke = KinoComposeTokens.StrokeHairline,
                        invertOnFocus = true,
                        focusScale = 1.04f,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) { focused ->
                        BasicText(
                            text = "刷新",
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }

                    if (state.activeFilterNote.isNotBlank()) {
                        Spacer(modifier = Modifier.weight(1f))
                        BasicText(
                            text = state.activeFilterNote,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = KinoComposeTokens.TabularCaption,
                        )
                    }
                }
            }

            // 5. Category Tabs Strip (with focusRestorer)
            if (state.categories.isNotEmpty()) {
                item(key = "library-category-tabs") {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRestorer(),
                        contentPadding = PaddingValues(start = leftPad, end = rightPad, top = 2.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(
                            items = state.categories,
                            key = { idx, cat -> "cat:${cat.id}:$idx" },
                        ) { idx, cat ->
                            TvComposeFilterChip(
                                label = cat.name,
                                selected = cat.id == state.activeCategoryId,
                                onClick = { actions.onSelectCategory(cat.id) },
                                focusRequester = if (idx == 0) firstCategoryRequester else null,
                            )
                        }
                    }
                }
            }

            // 6. Status / Error Card
            if (state.errorDetail.isNotBlank()) {
                item(key = "library-error-card") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad)
                            .clip(RoundedCornerShape(16.dp))
                            .background(KinoComposeTokens.PanelBrush)
                            .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(16.dp))
                            .padding(22.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            BasicText(
                                text = "当前来源暂时无法读取",
                                style = TextStyle(
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = KinoComposeTokens.TextPrimary,
                                ),
                            )
                            BasicText(
                                text = state.errorDetail,
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    color = KinoComposeTokens.TextSecondary,
                                ),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TvObsidianFocusSurface(
                                    onClick = actions.onRefreshCategory,
                                    cornerRadius = 999.dp,
                                    restColor = KinoComposeTokens.GlassHigh,
                                    restStroke = KinoComposeTokens.StrokeSpecular,
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                                ) { focused ->
                                    BasicText(
                                        text = "重试当前分类",
                                        style = TextStyle(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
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
                                        text = "切换其他片源",
                                        style = TextStyle(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (state.libraryVideos.isEmpty() && state.statusText.isNotBlank()) {
                item(key = "library-status-line") {
                    BasicText(
                        text = state.statusText,
                        style = TextStyle(
                            fontSize = 14.sp,
                            color = KinoComposeTokens.TextSecondary,
                        ),
                        modifier = Modifier.padding(start = leftPad, end = rightPad, top = 8.dp),
                    )
                }
            }

            // 7. Multi-Column Library Poster Grid (unified inside LazyColumn for zero nested scroll jank)
            itemsIndexed(
                items = libraryRows,
                key = { rowIdx, row -> "lib-row:$rowIdx:${row.firstOrNull()?.id ?: ""}" },
            ) { _, rowItems ->
                val cols = state.columns.coerceIn(4, 6)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = leftPad, end = rightPad),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    for (colIdx in 0 until cols) {
                        val video = rowItems.getOrNull(colIdx)
                        if (video != null) {
                            Box(modifier = Modifier.weight(1f)) {
                                TvComposePosterCard(
                                    activity = activity,
                                    title = video.title,
                                    posterUrl = video.poster,
                                    onClick = { actions.onOpenLibraryVideo(video) },
                                    topBadge = formatTopBadge(video),
                                    bottomBadge = video.year,
                                    modifier = Modifier.fillMaxWidth(),
                                    onKeyLeftEdge = if (colIdx == 0 && state.leftDockActive) {
                                        {
                                            actions.onFocusDock()
                                            true
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            // 8. Pagination Footer
            if (state.hasMore || state.loading) {
                item(key = "library-load-more") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = leftPad, end = rightPad, top = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        val label = when {
                            state.loading -> "正在加载片库…"
                            state.totalPages > 1 -> "加载更多  ·  第 ${state.page} / ${state.totalPages} 页"
                            else -> "加载更多"
                        }
                        TvObsidianFocusSurface(
                            onClick = actions.onLoadMore,
                            enabled = !state.loading,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.GlassMid,
                            restStroke = KinoComposeTokens.StrokeSpecular,
                            contentPadding = PaddingValues(horizontal = 26.dp, vertical = 11.dp),
                        ) { focused ->
                            BasicText(
                                text = label,
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeaderRow(
    title: String,
    trailingCount: String,
    leftPad: Dp,
    rightPad: Dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = leftPad, end = rightPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            text = title,
            style = TextStyle(
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.TextPrimary,
            ),
        )
        if (trailingCount.isNotBlank()) {
            BasicText(
                text = trailingCount,
                style = KinoComposeTokens.TabularCaption,
            )
        }
    }
}

private fun formatTopBadge(video: Cms.Video): String {
    val score = video.doubanScore.trim()
    if (score.isNotEmpty() && score != "0" && score != "0.0") {
        return "豆瓣 $score"
    }
    return video.remarks.trim()
}

private fun buildHeroModel(video: Cms.Video, eyebrow: String): ComposeHeroItem {
    val art = video.backdrop.trim().ifEmpty { video.poster.trim() }
    val score = video.doubanScore.trim().let {
        if (it.isNotEmpty() && it != "0" && it != "0.0") "豆瓣 $it" else ""
    }
    val metaParts = ArrayList<String>(4)
    if (video.year.isNotBlank()) metaParts.add(video.year.trim())
    if (video.area.isNotBlank()) metaParts.add(video.area.trim())
    if (video.genre.isNotBlank()) metaParts.add(video.genre.trim())
    if (video.remarks.isNotBlank()) metaParts.add(video.remarks.trim())
    return ComposeHeroItem(
        id = "${video.id}|${video.title}",
        title = video.title,
        eyebrow = eyebrow,
        artworkUrl = art,
        metaLine = metaParts.joinToString("  ·  "),
        scoreBadge = score,
        description = video.description.trim(),
    )
}
