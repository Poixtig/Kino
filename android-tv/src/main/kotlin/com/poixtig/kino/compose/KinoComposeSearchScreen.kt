// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.MainActivity
import com.poixtig.kino.PinyinKeyboardModel

internal data class ComposeSearchFilterTab(
    val key: String,
    val label: String,
    val count: Int,
)

internal data class ComposeSearchResultCard(
    val stableKey: String,
    val site: Cms.Site,
    val video: Cms.Video,
    val sourceLabel: String,
)

internal data class KinoComposeSearchUiState(
    val query: String = "",
    val committed: String = "",
    val composition: String = "",
    val submitted: String = "",
    val exactMatch: Boolean = false,
    val searching: Boolean = false,
    val finishedSources: Int = 0,
    val totalSources: Int = 0,
    val totalHits: Int = 0,
    val candidates: List<PinyinKeyboardModel.Candidate> = emptyList(),
    val recentQueries: List<String> = emptyList(),
    val trendingQueries: List<String> = emptyList(),
    val filters: List<ComposeSearchFilterTab> = emptyList(),
    val activeFilterKey: String = "",
    val items: List<ComposeSearchResultCard> = emptyList(),
    val canLoadMore: Boolean = false,
    val loadMoreLabel: String = "展开更多结果",
    val statusHint: String = "",
    val hasFailedSources: Boolean = false,
)

internal class KinoComposeSearchActions(
    val onInputKey: (String) -> Unit,
    val onBackspace: () -> Unit,
    val onClear: () -> Unit,
    val onSubmit: () -> Unit,
    val onToggleExactMatch: () -> Unit,
    val onPickCandidate: (PinyinKeyboardModel.Candidate) -> Unit,
    val onPickRecent: (String) -> Unit,
    val onSelectFilter: (String) -> Unit,
    val onOpenResult: (Cms.Site, Cms.Video) -> Unit,
    val onLoadMore: () -> Unit,
    val onRetryFailed: () -> Unit,
)

private val TV_SEARCH_KEYS: List<String> = listOf(
    "A", "B", "C", "D", "E", "F",
    "G", "H", "I", "J", "K", "L",
    "M", "N", "O", "P", "Q", "R",
    "S", "T", "U", "V", "W", "X",
    "Y", "Z", "1", "2", "3", "4",
    "5", "6", "7", "8", "9", "0",
)

/**
 * Full Jetpack Compose Android TV Global Search screen.
 * Two-pane Apple TV+ x Infuse obsidian design with spring-focus Pinyin keyboard,
 * focus-restoring source filter strip, and 4-column poster wall.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeSearchScreen(
    activity: MainActivity,
    state: KinoComposeSearchUiState,
    actions: KinoComposeSearchActions,
) {
    val firstKeyRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var initialFocused by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!initialFocused) {
            runCatching {
                firstKeyRequester.requestFocus()
                initialFocused = true
            }
        }
    }

    val progressTarget = if (state.totalSources > 0) {
        (state.finishedSources.toFloat() / state.totalSources.toFloat()).coerceIn(0.05f, 1f)
    } else {
        0f
    }
    val animatedProgress by animateFloatAsState(
        targetValue = progressTarget,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow),
        label = "searchProgress",
    )

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .padding(horizontal = 36.dp, vertical = 26.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.Back || ev.key == Key.Escape)
                ) {
                    activity.onBackPressed()
                    true
                } else {
                    false
                }
            },
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Left Pane: Search Input + Pinyin Candidates + Spring Keyboard + Recent History
        Column(
            modifier = Modifier
                .width(326.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(20.dp))
                .background(KinoComposeTokens.PanelBrush)
                .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Query Capsule
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(KinoComposeTokens.GlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val displayQuery = state.query.ifBlank { "输入片名或拼音首字母" }
                BasicText(
                    text = displayQuery,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (state.query.isBlank()) KinoComposeTokens.TextMuted else KinoComposeTokens.TextPrimary,
                    ),
                )
                if (state.composition.isNotBlank()) {
                    BasicText(
                        text = "拼音：${state.composition}",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
            }

            // Action Row: Search / Backspace / Clear / Exact Match
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvObsidianFocusSurface(
                    onClick = actions.onSubmit,
                    modifier = Modifier.weight(1.25f),
                    cornerRadius = 11.dp,
                    restColor = KinoComposeTokens.GlassHigh,
                    restStroke = KinoComposeTokens.StrokeSpecular,
                    contentPadding = PaddingValues(vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = "搜索",
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                        ),
                    )
                }
                TvObsidianFocusSurface(
                    onClick = actions.onBackspace,
                    modifier = Modifier.weight(1f),
                    cornerRadius = 11.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = "退格",
                        style = TextStyle(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
                TvObsidianFocusSurface(
                    onClick = actions.onClear,
                    modifier = Modifier.weight(1f),
                    cornerRadius = 11.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = "清空",
                        style = TextStyle(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
                TvObsidianFocusSurface(
                    onClick = actions.onToggleExactMatch,
                    modifier = Modifier.weight(1f),
                    cornerRadius = 11.dp,
                    restColor = if (state.exactMatch) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow,
                    restStroke = if (state.exactMatch) KinoComposeTokens.StrokeSpecular else KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = if (state.exactMatch) "精确" else "模糊",
                        style = TextStyle(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                focused -> KinoComposeTokens.TextOnFocus
                                state.exactMatch -> KinoComposeTokens.TextPrimary
                                else -> KinoComposeTokens.TextSecondary
                            },
                        ),
                    )
                }
            }

            // Pinyin Candidates Strip (when composing)
            if (state.candidates.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = state.candidates.take(12),
                        key = { idx, c -> "cand:${c.text}:$idx" },
                    ) { _, candidate ->
                        TvObsidianFocusSurface(
                            onClick = { actions.onPickCandidate(candidate) },
                            cornerRadius = 10.dp,
                            restColor = KinoComposeTokens.GlassMid,
                            restStroke = KinoComposeTokens.StrokeHairline,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { focused ->
                            BasicText(
                                text = candidate.text,
                                style = TextStyle(
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                            )
                        }
                    }
                }
            }

            // 6x6 Spring-Focus A-Z / 0-9 Keyboard Grid
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val rows = remember { TV_SEARCH_KEYS.chunked(6) }
                rows.forEachIndexed { rowIdx, rowKeys ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowKeys.forEachIndexed { colIdx, keyLabel ->
                            val isFirst = rowIdx == 0 && colIdx == 0
                            TvObsidianFocusSurface(
                                onClick = { actions.onInputKey(keyLabel) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp),
                                focusRequester = if (isFirst) firstKeyRequester else null,
                                cornerRadius = 10.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                focusScale = 1.08f,
                                contentPadding = PaddingValues(0.dp),
                            ) { focused ->
                                BasicText(
                                    text = keyLabel,
                                    style = TextStyle(
                                        fontSize = 14.5.sp,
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

            // Recent Searches Strip
            if (state.recentQueries.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                BasicText(
                    text = "最近搜索",
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KinoComposeTokens.TextMuted,
                    ),
                )
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = state.recentQueries.take(10),
                        key = { idx, q -> "recent:$q:$idx" },
                    ) { _, recent ->
                        TvComposeFilterChip(
                            label = recent,
                            selected = false,
                            onClick = { actions.onPickRecent(recent) },
                        )
                    }
                }
            }

            // Trending Hot Search Words Strip (最近热门)
            if (state.trendingQueries.isNotEmpty()) {
                Spacer(modifier = Modifier.height(2.dp))
                BasicText(
                    text = "最近热门",
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KinoComposeTokens.CinemaGold,
                    ),
                )
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = state.trendingQueries.take(12),
                        key = { idx, q -> "hot:$q:$idx" },
                    ) { _, hot ->
                        TvComposeFilterChip(
                            label = hot,
                            selected = false,
                            onClick = { actions.onPickRecent(hot) },
                        )
                    }
                }
            }
        }

        // Right Pane: Header + Source Filters + 4-Column Spring Poster Wall
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header & Progress
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        text = if (state.submitted.isBlank()) "全局搜索" else "“${state.submitted}”的搜索结果",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    if (state.submitted.isNotBlank()) {
                        BasicText(
                            text = "已找到 ${state.totalHits} 部  ·  ${state.finishedSources}/${state.totalSources} 源",
                            style = KinoComposeTokens.TabularCaption,
                        )
                    }
                }

                if (state.searching && state.totalSources > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0x28FFFFFF)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedProgress)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(2.dp))
                                .background(KinoComposeTokens.FocusFillPearl),
                        )
                    }
                }
            }

            // Source Filter Pills (with focusRestorer)
            if (state.filters.isNotEmpty() && state.submitted.isNotBlank()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    itemsIndexed(
                        items = state.filters,
                        key = { idx, f -> "flt:${f.key}:$idx" },
                    ) { _, tab ->
                        TvComposeFilterChip(
                            label = tab.label,
                            selected = tab.key == state.activeFilterKey,
                            countText = if (tab.count > 0) "${tab.count}" else "",
                            onClick = { actions.onSelectFilter(tab.key) },
                        )
                    }
                }
            }

            // Results Wall or Idle/Empty State
            if (state.submitted.isBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(20.dp))
                        .background(KinoComposeTokens.GlassLow)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp))
                        .padding(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            text = "全片源即时聚合搜索",
                            style = TextStyle(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                        )
                        BasicText(
                            text = "在左侧输入片名或拼音首字母，按“搜索”即可同时检索已启用的全部来源。",
                            style = TextStyle(
                                fontSize = 13.5.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }
                }
            } else if (state.items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(20.dp))
                        .background(KinoComposeTokens.GlassLow)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp))
                        .padding(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        BasicText(
                            text = if (state.searching) "正在并发检索片源…" else "未找到匹配影片",
                            style = TextStyle(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                        )
                        if (state.statusHint.isNotBlank()) {
                            BasicText(
                                text = state.statusHint,
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    color = KinoComposeTokens.TextSecondary,
                                ),
                            )
                        }
                        if (state.hasFailedSources && !state.searching) {
                            TvObsidianFocusSurface(
                                onClick = actions.onRetryFailed,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassHigh,
                                restStroke = KinoComposeTokens.StrokeSpecular,
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 9.dp),
                            ) { focused ->
                                BasicText(
                                    text = "重试超时来源",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxSize(),
                    contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp, start = 4.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    itemsIndexed(
                        items = state.items,
                        key = { idx, item -> "${item.stableKey}:$idx" },
                    ) { _, item ->
                        TvComposePosterCard(
                            activity = activity,
                            title = item.video.title,
                            posterUrl = item.video.poster,
                            subtitle = item.sourceLabel,
                            topBadge = item.video.remarks.trim(),
                            bottomBadge = item.video.year.trim(),
                            onClick = { actions.onOpenResult(item.site, item.video) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (state.canLoadMore || state.statusHint.isNotBlank()) {
                        item(
                            key = "search-grid-footer",
                            span = { GridItemSpan(4) },
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (state.canLoadMore) {
                                    TvObsidianFocusSurface(
                                        onClick = actions.onLoadMore,
                                        cornerRadius = 999.dp,
                                        restColor = KinoComposeTokens.GlassMid,
                                        restStroke = KinoComposeTokens.StrokeSpecular,
                                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                                    ) { focused ->
                                        BasicText(
                                            text = state.loadMoreLabel,
                                            style = TextStyle(
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        )
                                    }
                                }
                                if (state.statusHint.isNotBlank()) {
                                    BasicText(
                                        text = state.statusHint,
                                        style = KinoComposeTokens.TabularCaption,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
