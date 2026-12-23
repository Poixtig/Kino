// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pilipala.marcomovie.Cms
import com.pilipala.marcomovie.MainActivity

internal data class ComposeDetailSourceItem(
    val index: Int,
    val label: String,
    val badge: String,
    val selected: Boolean,
)

internal data class ComposeDetailLineItem(
    val index: Int,
    val name: String,
    val episodeCount: Int,
    val selected: Boolean,
)

internal data class ComposeDetailEpisodeItem(
    val originalIndex: Int,
    val lineIndex: Int,
    val line: Cms.Line,
    val episode: Cms.Episode,
    val displayTitle: String,
    val badge: String,
    val isCurrent: Boolean,
    val isWatched: Boolean,
    val progressFraction: Float,
)

internal data class KinoComposeDetailUiState(
    val title: String = "",
    val eyebrow: String = "",
    val backdropUrl: String = "",
    val metaPills: List<String> = emptyList(),
    val scoreBadge: String = "",
    val synopsis: String = "",
    val historyCaption: String = "",
    val statusCaption: String = "",
    val playLabel: String = "立即播放",
    val playEnabled: Boolean = true,
    val isFavorite: Boolean = false,
    val showSeasonsBtn: Boolean = false,
    val showScrapeBtn: Boolean = true,
    val showAllSourceBtn: Boolean = true,
    val sources: List<ComposeDetailSourceItem> = emptyList(),
    val lines: List<ComposeDetailLineItem> = emptyList(),
    val activeLineIndex: Int = 0,
    val episodes: List<ComposeDetailEpisodeItem> = emptyList(),
    val descending: Boolean = false,
    val topInsetDp: Int = 44,
    val refreshSerial: Int = 0,
)

internal class KinoComposeDetailActions(
    val onBack: () -> Unit,
    val onPlay: () -> Unit,
    val onEpisodes: () -> Unit,
    val onFavorite: () -> Unit,
    val onSynopsis: () -> Unit,
    val onSeasons: () -> Unit,
    val onScrape: () -> Unit,
    val onAllSourceSearch: () -> Unit,
    val onSwitchSource: () -> Unit,
    val onSelectSource: (Int) -> Unit,
    val onSelectLine: (Int) -> Unit,
    val onPlayEpisode: (Cms.Line, Cms.Episode, Int) -> Unit,
    val onToggleSort: () -> Unit,
)

/**
 * Full Jetpack Compose Android TV Detail Screen.
 * Features a full-bleed crossfading backdrop stage, staggered metadata typography,
 * spring-physics action rail, focus-restoring source/line shelves, and an episode grid
 * with All / Unwatched / Watched filter tabs and smooth obsidian progress indicators.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeDetailScreen(
    activity: MainActivity,
    state: KinoComposeDetailUiState,
    actions: KinoComposeDetailActions,
) {
    val listState = rememberLazyListState()
    val playRequester = remember { FocusRequester() }
    var initialFocused by remember { mutableStateOf(false) }

    // 0 = All, 1 = Unwatched, 2 = Watched
    var filterMode by remember { mutableStateOf(0) }

    LaunchedEffect(state.playEnabled) {
        if (!initialFocused) {
            runCatching {
                playRequester.requestFocus()
                initialFocused = true
            }
        }
    }

    val filteredEpisodes = remember(state.episodes, filterMode, state.descending) {
        val base = when (filterMode) {
            1 -> state.episodes.filter { !it.isWatched }
            2 -> state.episodes.filter { it.isWatched }
            else -> state.episodes
        }
        if (state.descending) base.asReversed() else base
    }
    val episodeRows = remember(filteredEpisodes) {
        filteredEpisodes.chunked(5)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas),
    ) {
        // Full-bleed crossfading backdrop anchored cleanly behind content
        Crossfade(
            targetState = state.backdropUrl,
            animationSpec = tween(durationMillis = 420),
            label = "detailBackdropFade",
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.76f)
                .align(Alignment.TopCenter),
        ) { url ->
            KinoPosterImage(
                activity = activity,
                url = url,
                targetWidthPx = 1280,
                targetHeightPx = 720,
                modifier = Modifier.fillMaxSize(),
                placeholderColor = KinoComposeTokens.BgCanvas,
            )
        }

        // Left directional feather scrim for typography legibility
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xF608090D),
                        0.44f to Color(0xD408090D),
                        0.76f to Color(0x5208090D),
                        1.0f to Color(0x1E08090D),
                    ),
                ),
        )

        // Vertical obsidian melt scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0x8A08090D),
                        0.32f to Color(0x2808090D),
                        0.68f to Color(0xC808090D),
                        1.0f to KinoComposeTokens.BgCanvas,
                    ),
                ),
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 52.dp,
                end = 52.dp,
                top = state.topInsetDp.dp,
                bottom = 56.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 1. Hero Header Metadata & Primary Actions
            item(key = "detail-hero-header") {
                Column(
                    modifier = Modifier.fillMaxWidth(0.72f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AnimatedContent(
                        targetState = Triple(state.title, state.eyebrow, state.scoreBadge),
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 8 }) togetherWith
                                (fadeOut(tween(140)) + slideOutVertically(tween(140)) { -it / 10 })
                        },
                        label = "detailTitleTransition",
                    ) { (title, eyebrow, score) ->
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (eyebrow.isNotBlank()) {
                                BasicText(
                                    text = eyebrow,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        letterSpacing = 0.8.sp,
                                        color = KinoComposeTokens.TextSecondary,
                                    ),
                                )
                            }
                            BasicText(
                                text = title.ifBlank { "影片详情" },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = 36.sp,
                                    lineHeight = 42.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = KinoComposeTokens.TextPrimary,
                                ),
                            )
                            if (score.isNotBlank() || state.metaPills.isNotEmpty()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (score.isNotBlank()) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(KinoComposeTokens.GlassHigh)
                                                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                        ) {
                                            BasicText(
                                                text = score,
                                                style = TextStyle(
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = KinoComposeTokens.FocusFillPearl,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            )
                                        }
                                    }
                                    state.metaPills.take(5).forEach { pill ->
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(KinoComposeTokens.GlassLow)
                                                .border(0.75.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                        ) {
                                            BasicText(
                                                text = pill,
                                                maxLines = 1,
                                                style = TextStyle(
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = KinoComposeTokens.TextSecondary,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.historyCaption.isNotBlank() || state.statusCaption.isNotBlank()) {
                        BasicText(
                            text = state.statusCaption.ifBlank { state.historyCaption },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color(0xFFD2D5DF),
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }

                    if (state.synopsis.isNotBlank()) {
                        BasicText(
                            text = state.synopsis,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 13.5.sp,
                                lineHeight = 20.sp,
                                color = Color(0xFFBFC4CF),
                            ),
                        )
                    }
                }
            }

            // 2. Primary Action Rail
            item(key = "detail-action-rail") {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRestorer(),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item(key = "act-play") {
                        TvObsidianFocusSurface(
                            onClick = actions.onPlay,
                            enabled = state.playEnabled,
                            focusRequester = playRequester,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.GlassHigh,
                            restStroke = KinoComposeTokens.StrokeSpecular,
                            invertOnFocus = true,
                            focusScale = 1.05f,
                            contentPadding = PaddingValues(horizontal = 26.dp, vertical = 12.dp),
                        ) { focused ->
                            BasicText(
                                text = state.playLabel.ifBlank { "立即播放" },
                                style = TextStyle(
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                            )
                        }
                    }

                    item(key = "act-fav") {
                        TvComposeFilterChip(
                            label = if (state.isFavorite) "已收藏" else "收藏",
                            selected = state.isFavorite,
                            onClick = actions.onFavorite,
                        )
                    }

                    item(key = "act-episodes") {
                        TvObsidianFocusSurface(
                            onClick = actions.onEpisodes,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.GlassLow,
                            restStroke = KinoComposeTokens.StrokeHairline,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        ) { focused ->
                            BasicText(
                                text = "选集列表",
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                            )
                        }
                    }

                    if (state.showSeasonsBtn) {
                        item(key = "act-seasons") {
                            TvObsidianFocusSurface(
                                onClick = actions.onSeasons,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            ) { focused ->
                                BasicText(
                                    text = "切换季",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                                    ),
                                )
                            }
                        }
                    }

                    if (state.showAllSourceBtn) {
                        item(key = "act-allsource") {
                            TvObsidianFocusSurface(
                                onClick = actions.onAllSourceSearch,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            ) { focused ->
                                BasicText(
                                    text = "全源搜索",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                                    ),
                                )
                            }
                        }
                    }

                    if (state.showScrapeBtn) {
                        item(key = "act-scrape") {
                            TvObsidianFocusSurface(
                                onClick = actions.onScrape,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            ) { focused ->
                                BasicText(
                                    text = "刮削信息",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                                    ),
                                )
                            }
                        }
                    }

                    if (state.synopsis.isNotBlank()) {
                        item(key = "act-synopsis") {
                            TvObsidianFocusSurface(
                                onClick = actions.onSynopsis,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                            ) { focused ->
                                BasicText(
                                    text = "完整简介",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                                    ),
                                )
                            }
                        }
                    }

                    item(key = "act-back") {
                        TvObsidianFocusSurface(
                            onClick = actions.onBack,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.GlassLow,
                            restStroke = KinoComposeTokens.StrokeHairline,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        ) { focused ->
                            BasicText(
                                text = "返回",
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

            // 3. Tier 1: Source Candidates Rail (with focusRestorer)
            if (state.sources.isNotEmpty()) {
                item(key = "detail-tier1-sources") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BasicText(
                            text = "来源  ·  ${state.sources.size}",
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = KinoComposeTokens.TextSecondary,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(
                                items = state.sources,
                                key = { idx, s -> "src:${s.index}:$idx" },
                            ) { _, src ->
                                TvComposeFilterChip(
                                    label = src.label,
                                    selected = src.selected,
                                    countText = src.badge,
                                    onClick = { actions.onSelectSource(src.index) },
                                )
                            }
                        }
                    }
                }
            }

            // 4. Tier 2: Playback Lines Rail (with focusRestorer)
            if (state.lines.isNotEmpty()) {
                item(key = "detail-tier2-lines") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BasicText(
                            text = "线路  ·  ${state.lines.size}",
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = KinoComposeTokens.TextSecondary,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(
                                items = state.lines,
                                key = { idx, l -> "line:${l.index}:$idx" },
                            ) { _, line ->
                                TvComposeFilterChip(
                                    label = line.name.ifBlank { "线路 ${line.index + 1}" },
                                    selected = line.selected,
                                    countText = if (line.episodeCount > 0) "${line.episodeCount}" else "",
                                    onClick = { actions.onSelectLine(line.index) },
                                )
                            }
                        }
                    }
                }
            }

            // 5. Tier 3: Episode Filter Toolbar (All / Unwatched / Watched + Sort)
            if (state.episodes.isNotEmpty()) {
                item(key = "detail-tier3-controls") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRestorer(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            text = "选集",
                            style = TextStyle(
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        TvComposeFilterChip(
                            label = "全部",
                            selected = filterMode == 0,
                            countText = "${state.episodes.size}",
                            onClick = { filterMode = 0 },
                        )
                        val unwatchedCount = state.episodes.count { !it.isWatched }
                        TvComposeFilterChip(
                            label = "未看",
                            selected = filterMode == 1,
                            countText = "$unwatchedCount",
                            onClick = { filterMode = 1 },
                        )
                        val watchedCount = state.episodes.count { it.isWatched }
                        TvComposeFilterChip(
                            label = "已看",
                            selected = filterMode == 2,
                            countText = "$watchedCount",
                            onClick = { filterMode = 2 },
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        TvObsidianFocusSurface(
                            onClick = actions.onToggleSort,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.GlassLow,
                            restStroke = KinoComposeTokens.StrokeHairline,
                            contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp),
                        ) { focused ->
                            BasicText(
                                text = if (state.descending) "倒序 ▾" else "正序 ▴",
                                style = TextStyle(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                                ),
                            )
                        }
                    }
                }
            }

            // 6. Tier 3: 5-Column Spring Episode Cards with Progress Indicators
            itemsIndexed(
                items = episodeRows,
                key = { rowIdx, row -> "ep-row:$rowIdx:${row.firstOrNull()?.originalIndex ?: 0}" },
            ) { _, rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    for (col in 0 until 5) {
                        val ep = rowItems.getOrNull(col)
                        if (ep != null) {
                            TvObsidianFocusSurface(
                                onClick = { actions.onPlayEpisode(ep.line, ep.episode, ep.originalIndex) },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(68.dp),
                                cornerRadius = 13.dp,
                                restColor = if (ep.isCurrent) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow,
                                restStroke = if (ep.isCurrent) KinoComposeTokens.StrokeSpecular else KinoComposeTokens.StrokeHairline,
                                invertOnFocus = true,
                                focusScale = 1.045f,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) { focused ->
                                Column(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        BasicText(
                                            text = ep.displayTitle,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = TextStyle(
                                                fontSize = 13.5.sp,
                                                fontWeight = if (ep.isCurrent || focused) FontWeight.Bold else FontWeight.Medium,
                                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                                fontFeatureSettings = "tnum",
                                            ),
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (ep.badge.isNotBlank()) {
                                            BasicText(
                                                text = ep.badge,
                                                maxLines = 1,
                                                style = TextStyle(
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (focused) Color(0xAA08090D) else KinoComposeTokens.TextMuted,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            )
                                        }
                                    }

                                    if (ep.progressFraction in 0f..1f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(if (focused) Color(0x3308090D) else Color(0x38FFFFFF)),
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(ep.progressFraction.coerceIn(0.04f, 1f))
                                                    .fillMaxHeight()
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(
                                                        if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.FocusFillPearl,
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
