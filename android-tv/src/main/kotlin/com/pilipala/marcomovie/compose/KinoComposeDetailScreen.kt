// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
    val stillUrl: String,
    val badge: String,
    val isCurrent: Boolean,
    val isWatched: Boolean,
    val progressFraction: Float,
)

internal data class ComposeDetailCastItem(
    val name: String,
    val role: String,
    val avatarUrl: String,
)

internal data class KinoComposeDetailUiState(
    val title: String = "",
    val eyebrow: String = "",
    val backdropUrl: String = "",
    val factLine: String = "",
    val ratings: List<ComposeRatingItem> = emptyList(),
    val specBadgeTokens: List<String> = emptyList(),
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
    val cast: List<ComposeDetailCastItem> = emptyList(),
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
 * 1:1 Apple TV+ x Infuse Jetpack Compose Detail Screen.
 * - Full-bleed fixed cinema backdrop with gentle directional vignette & scroll-linked obsidian veil.
 * - Official rating brand icons (Douban / IMDb / TMDB / Rotten Tomatoes) + official 73-badge PNG/vector specs.
 * - 60fps 16:9 full-bleed episode still cards + circular cast strip, zero heavy AnimatedContent lag.
 */
@Composable
internal fun KinoComposeDetailScreen(
    activity: MainActivity,
    state: KinoComposeDetailUiState,
    actions: KinoComposeDetailActions,
) {
    val listState = rememberLazyListState()
    val playFocusRequester = remember { FocusRequester() }
    var initialFocusGranted by remember { mutableStateOf(false) }

    // Episode filter mode: 0 = All, 1 = Unwatched, 2 = Watched
    var filterMode by remember(state.activeLineIndex) { mutableIntStateOf(0) }

    LaunchedEffect(state.title) {
        if (!initialFocusGranted && state.title.isNotBlank()) {
            runCatching {
                playFocusRequester.requestFocus()
                initialFocusGranted = true
            }
        }
    }

    val backdropVeilAlpha by remember {
        derivedStateOf {
            when {
                listState.firstVisibleItemIndex == 0 ->
                    (listState.firstVisibleItemScrollOffset / 360f).coerceIn(0f, 0.88f)
                else -> 0.92f
            }
        }
    }

    val filteredEpisodes = remember(state.episodes, filterMode, state.descending) {
        val base = when (filterMode) {
            1 -> state.episodes.filter { !it.isWatched }
            2 -> state.episodes.filter { it.isWatched }
            else -> state.episodes
        }
        if (state.descending) base.reversed() else base
    }
    val watchedCount = remember(state.episodes) { state.episodes.count { it.isWatched } }
    val unwatchedCount = state.episodes.size - watchedCount
    val episodeRows = remember(filteredEpisodes) { filteredEpisodes.chunked(4) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas),
    ) {
        // 1. Full-bleed Fixed Cinema Backdrop (zero heavy Crossfade recomposition)
        if (state.backdropUrl.isNotBlank()) {
            KinoPosterImage(
                activity = activity,
                url = state.backdropUrl,
                targetWidthPx = 1280,
                targetHeightPx = 720,
                placeholderColor = KinoComposeTokens.BgCanvas,
                contentAlignment = BiasAlignment(0f, -0.30f),
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Apple TV+ left-aligned directional vignette (keeps right artwork vibrant)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xEA08090D),
                        0.38f to Color(0xA808090D),
                        0.66f to Color(0x2808090D),
                        1.0f to Color.Transparent,
                    ),
                ),
        )

        // Bottom obsidian melt
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0x6608090D),
                        0.26f to Color.Transparent,
                        0.62f to Color(0x8808090D),
                        0.90f to Color(0xEB08090D),
                        1.0f to KinoComposeTokens.BgCanvas,
                    ),
                ),
        )

        // Scroll-linked obsidian veil
        if (backdropVeilAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(KinoComposeTokens.BgCanvas.copy(alpha = backdropVeilAlpha)),
            )
        }

        // 2. Scrollable Detail Workbench
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = (state.topInsetDp + 16).dp,
                bottom = 60.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Hero Metadata, Official Ratings, Official Spec Badges & Action Rail
            item(key = "detail-hero-header") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 48.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.eyebrow.isNotBlank()) {
                        BasicText(
                            text = state.eyebrow,
                            maxLines = 1,
                            style = TextStyle(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }

                    BasicText(
                        text = state.title.ifBlank { "影片详情" },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 36.sp,
                            lineHeight = 42.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                        modifier = Modifier.fillMaxWidth(0.66f),
                    )

                    // Row 1: Typographic Fact Line + Official Media-Spec Badges (4K / HDR / Dolby / DTS)
                    if (state.factLine.isNotBlank() || state.specBadgeTokens.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (state.factLine.isNotBlank()) {
                                BasicText(
                                    text = state.factLine,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xF2F5F7FA),
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                            state.specBadgeTokens.forEach { token ->
                                KinoComposeOfficialSpecBadge(
                                    activity = activity,
                                    token = token,
                                    heightDp = 20.dp,
                                )
                            }
                        }
                    }

                    // Row 2: Official Brand Ratings Strip (Douban / IMDb / TMDB / Rotten Tomatoes)
                    if (state.ratings.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            state.ratings.forEach { rating ->
                                KinoComposeRatingBadge(item = rating)
                            }
                        }
                    }

                    if (state.synopsis.isNotBlank()) {
                        BasicText(
                            text = state.synopsis,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 14.5.sp,
                                lineHeight = 21.sp,
                                color = Color(0xD8EEEFF4),
                            ),
                            modifier = Modifier.fillMaxWidth(0.62f),
                        )
                    }

                    if (state.historyCaption.isNotBlank() || state.statusCaption.isNotBlank()) {
                        val note = listOf(state.historyCaption, state.statusCaption)
                            .filter { it.isNotBlank() }
                            .joinToString("  ·  ")
                        BasicText(
                            text = note,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = KinoComposeTokens.CinemaGold,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Action Rail
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "act-play") {
                            TvObsidianFocusSurface(
                                onClick = actions.onPlay,
                                enabled = state.playEnabled,
                                focusRequester = playFocusRequester,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassHigh,
                                restStroke = KinoComposeTokens.StrokeSpecular,
                                invertOnFocus = true,
                                focusScale = 1.045f,
                                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                            ) { focused ->
                                BasicText(
                                    text = "▶  ${state.playLabel}",
                                    style = TextStyle(
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                        }

                        item(key = "act-fav") {
                            TvObsidianFocusSurface(
                                onClick = actions.onFavorite,
                                cornerRadius = 999.dp,
                                restColor = if (state.isFavorite) Color(0x36FF3B30) else KinoComposeTokens.GlassLow,
                                restStroke = if (state.isFavorite) Color(0x80FF453A) else KinoComposeTokens.StrokeHairline,
                                invertOnFocus = true,
                                focusScale = 1.04f,
                                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                            ) { focused ->
                                BasicText(
                                    text = if (state.isFavorite) "♥ 已收藏" else "♡ 收藏",
                                    style = TextStyle(
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = when {
                                            focused && state.isFavorite -> Color(0xFFD92D20)
                                            focused -> KinoComposeTokens.TextOnFocus
                                            state.isFavorite -> Color(0xFFFF7A72)
                                            else -> KinoComposeTokens.TextPrimary
                                        },
                                    ),
                                )
                            }
                        }

                        if (state.episodes.isNotEmpty()) {
                            item(key = "act-episodes") {
                                DetailSecondaryActionPill(label = "选集列表", onClick = actions.onEpisodes)
                            }
                        }

                        if (state.showSeasonsBtn) {
                            item(key = "act-seasons") {
                                DetailSecondaryActionPill(label = "切换季数", onClick = actions.onSeasons)
                            }
                        }

                        if (state.showAllSourceBtn) {
                            item(key = "act-allsrc") {
                                DetailSecondaryActionPill(label = "全源搜索", onClick = actions.onAllSourceSearch)
                            }
                        }

                        if (state.showScrapeBtn) {
                            item(key = "act-scrape") {
                                DetailSecondaryActionPill(label = "刮削信息", onClick = actions.onScrape)
                            }
                        }

                        if (state.synopsis.isNotBlank()) {
                            item(key = "act-synopsis") {
                                DetailSecondaryActionPill(label = "完整简介", onClick = actions.onSynopsis)
                            }
                        }

                        item(key = "act-back") {
                            DetailSecondaryActionPill(label = "返回", onClick = actions.onBack)
                        }
                    }
                }
            }

            // Tier 1: Source Candidates Rail
            if (state.sources.size > 1) {
                item(key = "detail-tier1-sources") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DetailSectionLabel(title = "可用来源", count = "${state.sources.size}")
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(
                                items = state.sources,
                                key = { idx, s -> "dsrc-${s.index}-$idx" },
                            ) { _, src ->
                                TvComposeFilterChip(
                                    label = src.label,
                                    countText = src.badge,
                                    selected = src.selected,
                                    onClick = { actions.onSelectSource(src.index) },
                                )
                            }
                        }
                    }
                }
            }

            // Tier 2: Playback Lines Rail
            if (state.lines.isNotEmpty()) {
                item(key = "detail-tier2-lines") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DetailSectionLabel(title = "播放线路", count = "${state.lines.size}")
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(
                                items = state.lines,
                                key = { idx, l -> "dline-${l.index}-$idx" },
                            ) { _, line ->
                                TvComposeFilterChip(
                                    label = line.name,
                                    countText = "${line.episodeCount}",
                                    selected = line.selected,
                                    onClick = { actions.onSelectLine(line.index) },
                                )
                            }
                        }
                    }
                }
            }

            // Tier 3: Episode Filter & Sort Bar
            if (state.episodes.isNotEmpty()) {
                item(key = "detail-tier3-controls") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp),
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
                            modifier = Modifier.padding(end = 6.dp),
                        )

                        TvComposeFilterChip(
                            label = "全部",
                            countText = "${state.episodes.size}",
                            selected = filterMode == 0,
                            onClick = { filterMode = 0 },
                        )
                        TvComposeFilterChip(
                            label = "未看",
                            countText = "$unwatchedCount",
                            selected = filterMode == 1,
                            onClick = { filterMode = 1 },
                        )
                        TvComposeFilterChip(
                            label = "已看",
                            countText = "$watchedCount",
                            selected = filterMode == 2,
                            onClick = { filterMode = 2 },
                        )

                        Spacer(modifier = Modifier.weight(1f))

                        TvComposeFilterChip(
                            label = if (state.descending) "倒序" else "正序",
                            selected = false,
                            onClick = actions.onToggleSort,
                        )
                    }
                }

                // 4-Column Cinema 16:9 Full-Bleed Episode Still Grid
                itemsIndexed(
                    items = episodeRows,
                    key = { rowIdx, row ->
                        val first = row.firstOrNull()
                        "ep-row-${state.activeLineIndex}-$filterMode-$rowIdx-${first?.originalIndex ?: 0}"
                    },
                ) { _, rowEps ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        for (col in 0 until 4) {
                            val epItem = rowEps.getOrNull(col)
                            if (epItem != null) {
                                CinemaEpisodeStillCard(
                                    activity = activity,
                                    item = epItem,
                                    onClick = {
                                        actions.onPlayEpisode(epItem.line, epItem.episode, epItem.originalIndex)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            // Cast Strip (Display-only circular portraits, matching native TvV17DetailScreen)
            if (state.cast.isNotEmpty()) {
                item(key = "detail-cast-strip") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DetailSectionLabel(title = "演职员", count = "${state.cast.size}")
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            itemsIndexed(
                                items = state.cast,
                                key = { idx, c -> "cast-${c.name}-$idx" },
                            ) { _, member ->
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.width(84.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(66.dp)
                                            .clip(CircleShape)
                                            .background(KinoComposeTokens.BgElevated)
                                            .border(1.dp, KinoComposeTokens.StrokeHairline, CircleShape),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (member.avatarUrl.isNotBlank()) {
                                            KinoPosterImage(
                                                activity = activity,
                                                url = member.avatarUrl,
                                                targetWidthPx = 160,
                                                targetHeightPx = 160,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        } else {
                                            BasicText(
                                                text = member.name.take(1).ifBlank { "?" },
                                                style = TextStyle(
                                                    fontSize = 20.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = KinoComposeTokens.TextSecondary,
                                                ),
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    BasicText(
                                        text = member.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = TextStyle(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = KinoComposeTokens.TextPrimary,
                                        ),
                                    )
                                    if (member.role.isNotBlank()) {
                                        BasicText(
                                            text = member.role,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = TextStyle(
                                                fontSize = 10.5.sp,
                                                color = KinoComposeTokens.TextMuted,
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
    }
}

@Composable
private fun CinemaEpisodeStillCard(
    activity: MainActivity,
    item: ComposeDetailEpisodeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = tween(durationMillis = 90),
        label = "epCardScale",
    )
    val cardShape = RoundedCornerShape(12.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val epNum = String.format("%02d", item.originalIndex + 1)

    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(cardShape)
            .background(if (focused) Color(0xFF1A1E29) else KinoComposeTokens.GlassLow, cardShape)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = when {
                    focused -> KinoComposeTokens.FocusRimWhite
                    item.isCurrent -> KinoComposeTokens.StrokeSpecular
                    else -> KinoComposeTokens.StrokeHairline
                },
                shape = cardShape,
            )
            .onFocusChanged { state -> focused = state.hasFocus }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
    ) {
        // 16:9 Full-Bleed Episode Still Frame
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(KinoComposeTokens.BgElevated),
        ) {
            if (item.stillUrl.isNotBlank()) {
                KinoPosterImage(
                    activity = activity,
                    url = item.stillUrl,
                    targetWidthPx = 420,
                    targetHeightPx = 236,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Bottom obsidian gradient
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xDC08090D))),
                    ),
            )

            // Episode Index Pill (Top-Left)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xC808090D))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                BasicText(
                    text = epNum,
                    style = TextStyle(
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = KinoComposeTokens.FocusFillPearl,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }

            // Status Badge (Top-Right: Cinema Gold for 上次观看)
            if (item.badge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xD808090D))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = item.badge,
                        style = TextStyle(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (item.isCurrent) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
            }

            // Watch Progress Bar
            if (item.progressFraction in 0f..1f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0x44FFFFFF)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(item.progressFraction.coerceIn(0.04f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(KinoComposeTokens.CinemaGold),
                    )
                }
            }
        }

        // Episode Title Footer
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            BasicText(
                text = item.displayTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 12.5.sp,
                    fontWeight = if (focused || item.isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.TextPrimary,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

@Composable
private fun DetailSecondaryActionPill(
    label: String,
    onClick: () -> Unit,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        cornerRadius = 999.dp,
        restColor = KinoComposeTokens.GlassLow,
        restStroke = KinoComposeTokens.StrokeHairline,
        invertOnFocus = true,
        focusScale = 1.04f,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    ) { focused ->
        BasicText(
            text = label,
            style = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
            ),
        )
    }
}

@Composable
private fun DetailSectionLabel(
    title: String,
    count: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = title,
            style = TextStyle(
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.TextSecondary,
            ),
        )
        BasicText(
            text = count,
            style = TextStyle(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = KinoComposeTokens.TextMuted,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}
