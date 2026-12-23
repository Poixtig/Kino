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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
 * 1:1 Apple TV+ x Infuse Jetpack Compose Home + Source Library screen.
 * - Full-bleed root-level Hero cinema backdrop stage (top 76% of screen) with gentle directional vignette
 *   and scroll-linked obsidian veil so artwork is never cropped into a small box.
 * - Authentic green Douban rating icon + fixed-height Hero stage (zero layout jump or earthquake).
 * - Rock-solid 60fps horizontal shelves & multi-column library grid with single-focus cards.
 */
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

    val leftPad = state.leftInsetDp.dp
    val rightPad = state.rightInsetDp.dp
    val topPad = state.topInsetDp.dp

    val safeHeroIndex = if (state.heroItems.isEmpty()) 0 else heroIndex.mod(state.heroItems.size)
    val activeHeroVideo = state.heroItems.getOrNull(safeHeroIndex)
    val activeHeroModel = remember(activeHeroVideo, safeHeroIndex) {
        activeHeroVideo?.let { buildHeroModel(it, "精选推荐") }
    }

    val backdropVeilAlpha by remember {
        derivedStateOf {
            when {
                listState.firstVisibleItemIndex == 0 ->
                    (listState.firstVisibleItemScrollOffset / 340f).coerceIn(0f, 0.92f)
                else -> 0.95f
            }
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
        // Full-bleed root-level Cinema Hero Backdrop (fills top 76% of TV screen behind Dock & Hero text)
        if (!state.privateMode && activeHeroModel != null && activeHeroModel.artworkUrl.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.76f)
                    .align(Alignment.TopCenter),
            ) {
                KinoPosterImage(
                    activity = activity,
                    url = activeHeroModel.artworkUrl,
                    targetWidthPx = 1280,
                    targetHeightPx = 720,
                    placeholderColor = KinoComposeTokens.BgCanvas,
                    contentAlignment = BiasAlignment(0f, -0.35f),
                    modifier = Modifier.fillMaxSize(),
                )

                // Gentle Apple TV+ left-aligned vignette (keeps right 65% of cinema art bright & clear)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to Color(0xE608090D),
                                0.34f to Color(0x9E08090D),
                                0.60f to Color(0x2608090D),
                                1.0f to Color.Transparent,
                            ),
                        ),
                )

                // Top Dock contrast + smooth bottom feather melt into obsidian canvas
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color(0x7A08090D),
                                0.22f to Color.Transparent,
                                0.58f to Color.Transparent,
                                0.84f to Color(0xD208090D),
                                1.0f to KinoComposeTokens.BgCanvas,
                            ),
                        ),
                )

                // Scroll-linked veil as user scrolls down into shelves / library
                if (backdropVeilAlpha > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(KinoComposeTokens.BgCanvas.copy(alpha = backdropVeilAlpha)),
                    )
                }
            }
        }

        // Foreground scrollable content
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            // 1. Fixed-height Cinema Hero Foreground Stage
            if (!state.privateMode && activeHeroModel != null && activeHeroVideo != null) {
                item(key = "home-hero-stage") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(332.dp + topPad),
                    ) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth(0.56f)
                                .padding(
                                    start = leftPad,
                                    end = rightPad,
                                    top = topPad + 12.dp,
                                    bottom = 18.dp,
                                ),
                            verticalArrangement = Arrangement.spacedBy(9.dp),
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

                            BasicText(
                                text = activeHeroModel.title.ifBlank { "精选推荐" },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = 34.sp,
                                    lineHeight = 40.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = KinoComposeTokens.TextPrimary,
                                ),
                            )

                            if (activeHeroModel.scoreValue.isNotBlank() || activeHeroModel.metaLine.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    if (activeHeroModel.scoreValue.isNotBlank()) {
                                        KinoComposeRatingBadge(
                                            item = ComposeRatingItem(
                                                brand = ComposeRatingBrand.DOUBAN,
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
                                        fontSize = 13.5.sp,
                                        lineHeight = 20.sp,
                                        color = Color(0xCCEEEFF4),
                                    ),
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                TvObsidianFocusSurface(
                                    onClick = { actions.onOpenCurated(activeHeroVideo) },
                                    focusRequester = heroCtaRequester,
                                    cornerRadius = 999.dp,
                                    restColor = KinoComposeTokens.GlassHigh,
                                    restStroke = KinoComposeTokens.StrokeSpecular,
                                    invertOnFocus = true,
                                    focusScale = 1.05f,
                                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 11.dp),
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
                                                actions.onFocusDock()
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
                                            Box(
                                                modifier = Modifier
                                                    .width(if (isSelected) 22.dp else 6.dp)
                                                    .height(5.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(
                                                        if (isSelected) Color.White else Color(0x55FFFFFF),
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

            // 2. Continue Watching Shelf (zero Hero recomposition, zero earthquake)
            if (!state.privateMode && state.continueWatching.isNotEmpty()) {
                item(key = "home-continue-shelf") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ShelfSectionHeader(
                            title = "继续观看",
                            subtitle = "直达上次进度",
                            countText = "${state.continueWatching.size}",
                            leftPad = leftPad,
                            rightPad = rightPad,
                        )
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(
                                start = leftPad,
                                end = rightPad,
                                top = 8.dp,
                                bottom = 10.dp,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            itemsIndexed(
                                items = state.continueWatching,
                                key = { idx, item -> "hist-${item.entry.site}-${item.entry.id}-$idx" },
                            ) { _, card ->
                                TvComposePosterCard(
                                    activity = activity,
                                    title = card.title,
                                    posterUrl = card.posterUrl,
                                    topBadge = card.badge,
                                    progressFraction = card.progressFraction,
                                    cardWidth = 148.dp,
                                    onClick = { actions.onOpenHistory(card.entry) },
                                )
                            }
                        }
                    }
                }
            }

            // 3. Curated Shelves (近期热剧 / 热门电影 / 热门动漫 / 热门综艺)
            if (!state.privateMode) {
                state.shelves.forEach { shelf ->
                    if (shelf.items.isNotEmpty()) {
                        item(key = "home-shelf-${shelf.key}") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ShelfSectionHeader(
                                    title = shelf.title,
                                    countText = "${shelf.items.size}",
                                    leftPad = leftPad,
                                    rightPad = rightPad,
                                )
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentPadding = PaddingValues(
                                        start = leftPad,
                                        end = rightPad,
                                        top = 8.dp,
                                        bottom = 10.dp,
                                    ),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    itemsIndexed(
                                        items = shelf.items,
                                        key = { idx, v -> "${shelf.key}-${v.id}-$idx" },
                                    ) { _, video ->
                                        val ratingBadge = video.doubanScore
                                            .takeIf { it.isNotBlank() && it != "0" && it != "0.0" }
                                            ?.let { "豆瓣 $it" }
                                            .orEmpty()
                                        TvComposePosterCard(
                                            activity = activity,
                                            title = video.title,
                                            posterUrl = video.poster,
                                            topBadge = ratingBadge.ifBlank { video.remarks },
                                            bottomBadge = video.year,
                                            cardWidth = 146.dp,
                                            onClick = { actions.onOpenCurated(video) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Source Library Workbench Header
            item(key = "home-library-header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = leftPad, end = rightPad, top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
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
                            modifier = Modifier.weight(1f),
                        )

                        if (state.totalPages > 1) {
                            BasicText(
                                text = "第 ${state.page} / ${state.totalPages} 页",
                                style = TextStyle(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = KinoComposeTokens.TextMuted,
                                    fontFeatureSettings = "tnum",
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

                        TvComposeFilterChip(
                            label = "切换来源",
                            selected = false,
                            focusRequester = sourceBtnRequester,
                            onClick = actions.onOpenSourcePicker,
                        )
                    }

                    if (state.activeFilterNote.isNotBlank()) {
                        BasicText(
                            text = state.activeFilterNote,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 12.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }
                }
            }

            // 5. Category Tabs Strip
            if (state.categories.isNotEmpty()) {
                item(key = "home-category-strip") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(start = leftPad, end = rightPad, top = 4.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(
                            items = state.categories,
                            key = { idx, c -> "cat-${c.id}-$idx" },
                        ) { idx, cat ->
                            TvComposeFilterChip(
                                label = cat.name,
                                selected = cat.id == state.activeCategoryId,
                                focusRequester = if (idx == 0) firstCategoryRequester else null,
                                onClick = { actions.onSelectCategory(cat.id) },
                            )
                        }
                    }
                }
            }

            // 6. Error Self-Rescue Card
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

            // 7. Library Status Hint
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

            // 8. Multi-Column Library Poster Wall
            val cols = state.columns.coerceIn(4, 6)
            itemsIndexed(
                items = libraryRows,
                key = { rowIdx, row -> "lib-row-$rowIdx-${row.firstOrNull()?.id.orEmpty()}" },
            ) { rowIdx, rowVideos ->
                if (rowIdx >= libraryRows.size - 2 && state.hasMore && !state.loading) {
                    LaunchedEffect(state.page, state.libraryVideos.size) {
                        actions.onLoadMore()
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = leftPad, end = rightPad),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    for (colIdx in 0 until cols) {
                        val video = rowVideos.getOrNull(colIdx)
                        if (video != null) {
                            TvComposePosterCard(
                                activity = activity,
                                title = video.title,
                                posterUrl = video.poster,
                                topBadge = video.remarks,
                                bottomBadge = video.year,
                                onClick = { actions.onOpenLibraryVideo(video) },
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            // 9. Pagination Footer
            if (state.hasMore || state.loading) {
                item(key = "home-library-footer") {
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
                        } else {
                            TvObsidianFocusSurface(
                                onClick = actions.onLoadMore,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassMid,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                            ) { focused ->
                                BasicText(
                                    text = "加载下一页",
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
        }
    }
}

@Composable
private fun ShelfSectionHeader(
    title: String,
    countText: String,
    leftPad: Dp,
    rightPad: Dp,
    subtitle: String = "",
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
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.TextPrimary,
            ),
        )
        if (subtitle.isNotBlank()) {
            BasicText(
                text = "·  $subtitle",
                style = TextStyle(
                    fontSize = 12.5.sp,
                    color = KinoComposeTokens.TextMuted,
                ),
            )
        }
        if (countText.isNotBlank()) {
            BasicText(
                text = countText,
                style = TextStyle(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KinoComposeTokens.TextMuted,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

private fun buildHeroModel(video: Cms.Video, eyebrow: String): ComposeHeroItem {
    val art = video.backdrop.ifBlank { video.poster }
    val parts = ArrayList<String>(4)
    if (video.year.isNotBlank()) parts.add(video.year.trim())
    if (video.area.isNotBlank()) parts.add(video.area.trim())
    if (video.genre.isNotBlank()) parts.add(video.genre.trim())
    if (video.remarks.isNotBlank() && parts.size < 3) parts.add(video.remarks.trim())
    val scoreVal = video.doubanScore
        .takeIf { it.isNotBlank() && it != "0" && it != "0.0" }
        ?.trim()
        .orEmpty()
    return ComposeHeroItem(
        id = video.id.ifBlank { video.title },
        title = video.title,
        eyebrow = eyebrow,
        artworkUrl = art,
        metaLine = parts.joinToString(" · "),
        scoreValue = scoreVal,
        description = video.description.trim(),
    )
}
