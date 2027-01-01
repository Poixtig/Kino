// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.TvFocusSound
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Immutable
import com.poixtig.kino.MotionTokens
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import com.poixtig.kino.TvGlassTier
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.core.KinoArtworkRuntime
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvEpisodeMetadata
import com.poixtig.kino.TvSeriesScraper
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalConfiguration

@Immutable
internal data class ComposeDetailSourceItem(
    val index: Int,
    val label: String,
    val badge: String,
    val selected: Boolean,
    val isPrimary: Boolean = false,
    val episodeCount: Int = 0,
    val loading: Boolean = false,
    val ready: Boolean = false,
)

@Immutable
internal data class ComposeDetailLineItem(
    val index: Int,
    val name: String,
    val episodeCount: Int,
    val selected: Boolean,
)

@Immutable
internal data class ComposeDetailEpisodeItem(
    val originalIndex: Int,
    val displayOrder: Int,
    val episodeNumber: Int,
    val lineIndex: Int,
    val line: Cms.Line,
    val episode: Cms.Episode,
    val scrapedEpisode: TvSeriesScraper.ScrapedEpisode?,
    val episodeBadge: String,
    val displayTitle: String,
    val fallbackStillUrl: String,
    val badge: String,
    val isCurrent: Boolean,
    val isWatched: Boolean,
    val progressFraction: Float,
)

@Immutable
internal data class ComposeDetailCastItem(
    val name: String,
    val role: String,
    val avatarUrl: String,
)

@Immutable
internal data class KinoComposeDetailUiState(
    val site: Cms.Site? = null,
    val video: Cms.Video? = null,
    val title: String = "",
    val logoUrl: String = "",
    val eyebrow: String = "",
    val backdropUrl: String = "",
    val factLine: String = "",
    val contentRating: String = "",
    val ratings: List<ComposeRatingItem> = emptyList(),
    val specBadgeTokens: List<String> = emptyList(),
    val synopsis: String = "",
    val historyCaption: String = "",
    val statusCaption: String = "",
    val preSearchCaption: String = "",
    val playLabel: String = "立即播放",
    val playEnabled: Boolean = true,
    val isFavorite: Boolean = false,
    val showSeasonsBtn: Boolean = false,
    val seasonsBtnLabel: String = "切换季数",
    val showScrapeBtn: Boolean = true,
    val showAllSourceBtn: Boolean = true,
    val sources: List<ComposeDetailSourceItem> = emptyList(),
    val lines: List<ComposeDetailLineItem> = emptyList(),
    val activeLineIndex: Int = 0,
    val episodes: List<ComposeDetailEpisodeItem> = emptyList(),
    val cast: List<ComposeDetailCastItem> = emptyList(),
    val descending: Boolean = false,
    val topInsetDp: Int = 44,
    val resolvedTmdbId: String = "",
    val resolvedTmdbMediaType: String = "",
    val resolvedTmdbSeason: Int = 0,
    val scrapeRevision: Int = 0,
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
    val onTogglePrimarySource: (Int) -> Unit = {},
    val onSelectLine: (Int) -> Unit,
    val onPlayEpisode: (Cms.Line, Cms.Episode, Int) -> Unit,
    val onToggleSort: () -> Unit,
)

internal object ComposeEpisodeMetaCache {
    private val map = ConcurrentHashMap<String, TvEpisodeMetadata>()

    fun get(key: String): TvEpisodeMetadata? = map[key]

    fun findByPrefix(prefix: String): TvEpisodeMetadata? {
        if (prefix.isEmpty()) return null
        for ((k, v) in map) {
            if (k.startsWith(prefix)) return v
        }
        return null
    }

    fun put(key: String, meta: TvEpisodeMetadata) {
        if (map.size > 240) {
            map.clear()
        }
        map[key] = meta
    }

    fun clear() {
        map.clear()
    }
}

internal fun clearComposeEpisodeMetaCache() {
    ComposeEpisodeMetaCache.clear()
}

private const val EPISODE_GROUP_SIZE = 20
private val DETAIL_CARD_SHAPE = RoundedCornerShape(12.dp)
private val DETAIL_LEFT_SCRIM_BRUSH = Brush.horizontalGradient(
    0.0f to KinoComposeTokens.BgCanvas.copy(alpha = 0.80f),
    0.34f to KinoComposeTokens.BgCanvas.copy(alpha = 0.53f),
    0.60f to KinoComposeTokens.BgCanvas.copy(alpha = 0.14f),
    1.0f to Color.Transparent,
)
private val DETAIL_BOTTOM_SCRIM_BRUSH = Brush.verticalGradient(
    0.0f to KinoComposeTokens.BgCanvas.copy(alpha = 0.21f),
    0.22f to Color.Transparent,
    0.64f to KinoComposeTokens.BgCanvas.copy(alpha = 0.44f),
    0.92f to KinoComposeTokens.BgCanvas.copy(alpha = 0.87f),
    1.0f to KinoComposeTokens.BgCanvas,
)

/**
 * 1:1 Apple TV+ x Infuse Jetpack Compose Detail Screen.
 * - Full-bleed HD 1080p fixed cinema backdrop that never disappears + ClearLogo artistic title.
 * - Initial focus locked on Play button with Up-key boundary consumption.
 * - Official native rating brand icons (Douban / IMDb / TMDB / Rotten Tomatoes / Popcornmeter / MC).
 * - Unclipped FlowRow action/source/line strips (zero left-edge shifting).
 * - Automatic 20-episode range grouping + per-episode TMDB HD stills & episode overviews.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun KinoComposeDetailScreen(
    activity: KinoAppHost,
    state: KinoComposeDetailUiState,
    actions: KinoComposeDetailActions,
    windowFocusTick: Int = 0,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val playFocusRequester = remember { FocusRequester() }
    val seasonsFocusRequester = remember { FocusRequester() }
    val scrapeFocusRequester = remember { FocusRequester() }
    val allSourceFocusRequester = remember { FocusRequester() }
    val firstEpisodeFocusRequester = remember { FocusRequester() }
    var lastActionTarget by remember(state.site?.key, state.video?.id) { mutableStateOf("play") }
    var initialFocusGranted by remember(state.site?.key, state.video?.id) { mutableStateOf(false) }

    KinoEnsureTvKeyboardModeOnWindowFocus()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(state.site?.key, state.video?.id, windowFocused) {
        if (!windowFocused) return@LaunchedEffect
        if (!initialFocusGranted) {
            if (playFocusRequester.requestFocusFrameSynced(maxFrames = 6)) {
                initialFocusGranted = true
            }
        }
    }

    LaunchedEffect(windowFocusTick, windowFocused) {
        if (windowFocusTick > 0 && windowFocused) {
            val target = when (lastActionTarget) {
                "seasons" -> if (state.showSeasonsBtn) seasonsFocusRequester else playFocusRequester
                "scrape" -> if (state.showScrapeBtn) scrapeFocusRequester else playFocusRequester
                "allsource" -> if (state.showAllSourceBtn) allSourceFocusRequester else playFocusRequester
                else -> playFocusRequester
            }
            if (!target.requestFocusFrameSynced(maxFrames = 4)) {
                playFocusRequester.requestFocusFrameSynced(maxFrames = 3)
            }
        }
    }

    // Gentle scroll-dimming veil (capped at 0.54f so the HD backdrop NEVER disappears or blacks out)
    val rawVeilAlpha by remember {
        derivedStateOf {
            when {
                listState.firstVisibleItemIndex == 0 ->
                    (listState.firstVisibleItemScrollOffset / 520f).coerceIn(0f, 0.50f)
                else -> 0.54f
            }
        }
    }
    val backdropVeilAlphaState = animateFloatAsState(
        targetValue = rawVeilAlpha,
        animationSpec = if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) snap() else tween(durationMillis = MotionTokens.DURATION_STANDARD_MS),
        label = "detailBackdropVeil",
    )
    val showStickyTitle by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 220
        }
    }

    val filteredEpisodes = remember(state.episodes, state.descending) {
        if (state.descending) state.episodes.reversed() else state.episodes
    }

    // Automatic 20-episode range grouping for long series (1-20, 21-40, 41-60...)
    val groupCount = remember(filteredEpisodes.size) {
        if (filteredEpisodes.size <= EPISODE_GROUP_SIZE) 1
        else (filteredEpisodes.size + EPISODE_GROUP_SIZE - 1) / EPISODE_GROUP_SIZE
    }
    var showAllEpisodes by remember(state.video?.id, state.activeLineIndex, state.descending) {
        mutableStateOf(false)
    }
    var selectedGroup by remember(state.video?.id, state.activeLineIndex, state.descending) {
        val currentIdx = filteredEpisodes.indexOfFirst { it.isCurrent }
        mutableIntStateOf(if (currentIdx >= 0) currentIdx / EPISODE_GROUP_SIZE else 0)
    }
    val safeGroup = selectedGroup.coerceIn(0, (groupCount - 1).coerceAtLeast(0))
    val visibleEpisodes = remember(filteredEpisodes, safeGroup, groupCount, showAllEpisodes) {
        if (groupCount <= 1 || showAllEpisodes) {
            filteredEpisodes
        } else {
            val start = safeGroup * EPISODE_GROUP_SIZE
            val end = (start + EPISODE_GROUP_SIZE).coerceAtMost(filteredEpisodes.size)
            if (start < end) filteredEpisodes.subList(start, end) else emptyList()
        }
    }
    val episodeRows = remember(visibleEpisodes) { visibleEpisodes.chunked(4) }

    val cleanPlayLabel = remember(state.playLabel) {
        state.playLabel.trim().trimStart('▶', '▸', '►', '▷', ' ').ifBlank { "立即播放" }
    }

    // Viewport-aware TV BringIntoViewSpec applied directly to LazyColumn:
    // If the focused child is already comfortably inside the viewport, return 0f (ZERO jump/flicker).
    // Only scroll minimally when the focused child actually crosses near/outside the top or bottom edge.
    val stableTvBringIntoView = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float,
            ): Float {
                val margin = 56f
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

    var inBelowHeroZone by remember { mutableStateOf(false) }
    var showSourceBasket by remember { mutableStateOf(false) }

    val snapBackToTopHero: () -> Unit = {
        inBelowHeroZone = false
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            coroutineScope.launch {
                listState.kinoScrollToItem(0, 0)
            }
        }
    }

    val onActionRailFocused: () -> Unit = {
        inBelowHeroZone = false
    }

    // Consume DirectionUp on the top Action Rail and always snap full Hero title + synopsis into view
    val lockUpModifier = remember(listState) {
        Modifier.onPreviewKeyEvent { ev ->
            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                snapBackToTopHero()
                true
            } else {
                false
            }
        }
    }

    // Compute LazyColumn index of the Episode section so clicking "选集列表" jumps directly down
    val showSourcesSection = state.sources.size > 1 || (state.sources.isNotEmpty() && state.preSearchCaption.isNotBlank())
    val episodeSectionIndex = remember(showSourcesSection, state.lines.size) {
        1 + (if (showSourcesSection) 1 else 0) + (if (state.lines.isNotEmpty()) 1 else 0)
    }

    val jumpDirectlyToEpisodes: () -> Unit = {
        coroutineScope.launch {
            listState.kinoScrollToItem(episodeSectionIndex)
            firstEpisodeFocusRequester.requestFocusFrameSynced(maxFrames = 4)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas),
    ) {
        // 1. Full-bleed Fixed HD 1080p Cinema Backdrop (always visible, never disappears)
        if (state.backdropUrl.isNotBlank()) {
            KinoPosterImage(
                activity = activity,
                url = state.backdropUrl,
                targetWidthPx = 1920,
                targetHeightPx = 1080,
                placeholderColor = KinoComposeTokens.BgCanvas,
                contentAlignment = BiasAlignment(0f, -0.25f),
                highRes = true,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Smooth uniform left-to-right cinema legibility gradient (no harsh seam)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(DETAIL_LEFT_SCRIM_BRUSH),
        )

        // Smooth bottom obsidian melt
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(DETAIL_BOTTOM_SCRIM_BRUSH),
        )

        // Gentle scroll-linked obsidian veil (read in Draw phase only — zero root recomposition while scrolling)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val alpha = backdropVeilAlphaState.value
                    if (alpha > 0.01f) {
                        drawRect(color = KinoComposeTokens.BgCanvas, alpha = alpha)
                    }
                },
        )

        // 2. Scrollable Detail Workbench (wrapped in stableTvBringIntoView so in-viewport focus moves NEVER jump/flicker)
        CompositionLocalProvider(LocalBringIntoViewSpec provides stableTvBringIntoView) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().focusRestorer(),
            contentPadding = PaddingValues(
                top = (state.topInsetDp + 16).dp,
                bottom = 60.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Hero Metadata, ClearLogo Title, Official Ratings, Official Spec Badges & Unclipped Action Rail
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

                    // Official ClearLogo Artistic Title (falls back seamlessly to bold display typography)
                    KinoClearLogoTitle(
                        activity = activity,
                        logoUrl = state.logoUrl,
                        fallbackTitle = state.title.ifBlank { "影片详情" },
                        modifier = Modifier.fillMaxWidth(0.64f),
                    )

                    // Row 1: Typographic Fact Line + Content Rating Pill + Official Media-Spec Badges
                    if (state.factLine.isNotBlank() || state.contentRating.isNotBlank() || state.specBadgeTokens.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (state.factLine.isNotBlank()) {
                                BasicText(
                                    text = state.factLine,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = KinoComposeTokens.SurfacePearlSoft,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                            if (state.contentRating.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                                        .background(KinoComposeTokens.GlassLow)
                                        .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    BasicText(
                                        text = state.contentRating,
                                        maxLines = 1,
                                        style = TextStyle(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.5.sp,
                                            color = KinoComposeTokens.SurfacePearlSoft,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                }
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

                    // Row 2: Official Native Brand Ratings Strip (Douban / IMDb / TMDB / RT / Popcorn / MC)
                    if (state.ratings.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            state.ratings.forEach { rating ->
                                KinoComposeRatingBadge(
                                    activity = activity,
                                    item = rating,
                                )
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

                    // Unclipped FlowRow Action Rail (uniform 44dp height + stable LazyColumn BringIntoView -> zero jump/flicker)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TvObsidianFocusSurface(
                            onClick = { if (state.playEnabled) actions.onPlay() },
                            enabled = true,
                            focusRequester = playFocusRequester,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.GlassHigh,
                            restStroke = KinoComposeTokens.StrokeSpecular,
                            invertOnFocus = true,
                            focusScale = 1.035f,
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                            onFocused = onActionRailFocused,
                            modifier = lockUpModifier.height(44.dp),
                        ) { focused ->
                            BasicText(
                                text = "▶  $cleanPlayLabel",
                                style = TextStyle(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                            )
                        }

                        TvObsidianFocusSurface(
                            onClick = actions.onFavorite,
                            cornerRadius = 999.dp,
                            restColor = if (state.isFavorite) Color(0x36FF3B30) else KinoComposeTokens.GlassLow,
                            restStroke = if (state.isFavorite) Color(0x80FF453A) else KinoComposeTokens.StrokeHairline,
                            invertOnFocus = true,
                            focusScale = 1.035f,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                            onFocused = onActionRailFocused,
                            modifier = lockUpModifier.height(44.dp),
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

                        if (state.episodes.isNotEmpty()) {
                            DetailSecondaryActionPill(
                                label = "选集列表",
                                onClick = jumpDirectlyToEpisodes,
                                    onFocused = onActionRailFocused,
                                modifier = lockUpModifier,
                            )
                        }

                        if (state.showSeasonsBtn) {
                            DetailSecondaryActionPill(
                                label = state.seasonsBtnLabel,
                                onClick = {
                                    lastActionTarget = "seasons"
                                    actions.onSeasons()
                                },
                                onFocused = {
                                    lastActionTarget = "seasons"
                                    onActionRailFocused()
                                },
                                modifier = lockUpModifier.focusRequester(seasonsFocusRequester),
                            )
                        }

                        if (state.showAllSourceBtn) {
                            DetailSecondaryActionPill(
                                label = "全源搜索",
                                onClick = {
                                    lastActionTarget = "allsource"
                                    actions.onAllSourceSearch()
                                },
                                onFocused = {
                                    lastActionTarget = "allsource"
                                    onActionRailFocused()
                                },
                                modifier = lockUpModifier.focusRequester(allSourceFocusRequester),
                            )
                        }

                        if (state.showScrapeBtn) {
                            DetailSecondaryActionPill(
                                label = "刮削信息",
                                onClick = {
                                    lastActionTarget = "scrape"
                                    actions.onScrape()
                                },
                                onFocused = {
                                    lastActionTarget = "scrape"
                                    onActionRailFocused()
                                },
                                modifier = lockUpModifier.focusRequester(scrapeFocusRequester),
                            )
                        }

                        if (state.synopsis.isNotBlank()) {
                            DetailSecondaryActionPill(
                                label = "完整简介",
                                onClick = actions.onSynopsis,
                                onFocused = onActionRailFocused,
                                modifier = lockUpModifier,
                            )
                        }
                    }
                }
            }

            // Tier 1: Source Candidates (compact inline preview + Pull-out Source Basket when > 4 sources)
            if (showSourcesSection) {
                item(key = "detail-tier1-sources") {
                    val inlineSources = remember(state.sources) {
                        if (state.sources.size <= 6) {
                            state.sources
                        } else {
                            val picked = ArrayList<ComposeDetailSourceItem>(6)
                            val seen = HashSet<Int>()
                            state.sources.firstOrNull { it.selected }?.let {
                                if (seen.add(it.index)) picked.add(it)
                            }
                            for (s in state.sources) {
                                if (picked.size >= 6) break
                                if (s.isPrimary && seen.add(s.index)) picked.add(s)
                            }
                            for (s in state.sources) {
                                if (picked.size >= 6) break
                                if (seen.add(s.index)) picked.add(s)
                            }
                            picked
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val sourceCountLabel = if (state.preSearchCaption.isNotBlank()) {
                            "${state.sources.size} · ${state.preSearchCaption}"
                        } else {
                            "${state.sources.size}"
                        }
                        DetailSectionLabel(title = "可用来源", count = sourceCountLabel)
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (state.sources.size > 4) {
                                TvComposeFilterChip(
                                    label = "片源拉篮 ▾",
                                    countText = "共${state.sources.size}",
                                    selected = showSourceBasket,
                                    onFocused = { inBelowHeroZone = true },
                                    onClick = { showSourceBasket = true },
                                )
                            }
                            inlineSources.forEach { src ->
                                val displayLabel = if (src.isPrimary) "★ ${src.label}" else src.label
                                val chipBadge = when {
                                    src.loading -> "加载中…"
                                    src.badge.isNotBlank() -> src.badge
                                    src.episodeCount > 0 -> "${src.episodeCount}集"
                                    else -> ""
                                }
                                TvComposeFilterChip(
                                    label = displayLabel,
                                    countText = chipBadge,
                                    selected = src.selected,
                                    onFocused = { inBelowHeroZone = true },
                                    onClick = { actions.onSelectSource(src.index) },
                                )
                            }
                        }
                    }
                }
            }

            // Tier 2: Playback Lines (Static FlowRow — never slides off left edge!)
            if (state.lines.isNotEmpty()) {
                item(key = "detail-tier2-lines") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        DetailSectionLabel(title = "播放线路", count = "${state.lines.size}")
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            state.lines.forEach { line ->
                                TvComposeFilterChip(
                                    label = line.name,
                                    countText = "${line.episodeCount}",
                                    selected = line.selected,
                                    onFocused = { inBelowHeroZone = true },
                                    onClick = { actions.onSelectLine(line.index) },
                                )
                            }
                        }
                    }
                }
            }

            // Tier 3: Episode Filter, Sort & Automatic 20-Episode Range Grouping
            if (state.episodes.isNotEmpty()) {
                item(key = "detail-tier3-controls") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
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
                                selected = groupCount <= 1 || showAllEpisodes,
                                onFocused = { inBelowHeroZone = true },
                                onClick = { showAllEpisodes = true },
                            )
                            TvComposeFilterChip(
                                label = if (state.descending) "倒序" else "正序",
                                selected = false,
                                onFocused = { inBelowHeroZone = true },
                                onClick = actions.onToggleSort,
                            )
                        }

                        // Automatic Episode Range Groups (1-20, 21-40, 41-60...) when > 20 episodes
                        if (groupCount > 1) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                for (g in 0 until groupCount) {
                                    val startIdx = g * EPISODE_GROUP_SIZE
                                    val endIdx = (startIdx + EPISODE_GROUP_SIZE).coerceAtMost(filteredEpisodes.size)
                                    val firstNum = filteredEpisodes.getOrNull(startIdx)?.episodeNumber ?: (startIdx + 1)
                                    val lastNum = filteredEpisodes.getOrNull(endIdx - 1)?.episodeNumber ?: endIdx
                                    val rangeLabel = if (firstNum > 0 && lastNum > 0 && firstNum != lastNum) {
                                        "$firstNum-$lastNum"
                                    } else {
                                        "${startIdx + 1}-$endIdx"
                                    }
                                    TvComposeFilterChip(
                                        label = rangeLabel,
                                        selected = !showAllEpisodes && g == safeGroup,
                                        onFocused = { inBelowHeroZone = true },
                                        onClick = {
                                            showAllEpisodes = false
                                            selectedGroup = g
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // 4-Column Cinema 16:9 Per-Episode HD Still & Overview Grid
                itemsIndexed(
                    items = episodeRows,
                    key = { rowIdx, row ->
                        val first = row.firstOrNull()
                        "ep-row-${state.activeLineIndex}-${state.descending}-$safeGroup-$rowIdx-${first?.originalIndex ?: 0}"
                    },
                    contentType = { _, _ -> "detail-episode-row" },
                ) { rowIdx, rowEps ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 48.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        for (col in 0 until 4) {
                            val epItem = rowEps.getOrNull(col)
                            if (epItem != null) {
                                CinemaEpisodeStillCard(
                                    activity = activity,
                                    site = state.site,
                                    video = state.video,
                                    item = epItem,
                                    scrapeRevision = state.scrapeRevision,
                                    resolvedTmdbId = state.resolvedTmdbId,
                                    resolvedTmdbMediaType = state.resolvedTmdbMediaType,
                                    resolvedTmdbSeason = state.resolvedTmdbSeason,
                                    focusRequester = if (rowIdx == 0 && col == 0) firstEpisodeFocusRequester else null,
                                    onClick = {
                                        actions.onPlayEpisode(epItem.line, epItem.episode, epItem.originalIndex)
                                    },
                                    modifier = Modifier.weight(1f).onFocusChanged { if (it.hasFocus) inBelowHeroZone = true },
                                )
                            } else {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            // Cast Strip (Display-only circular portraits, matching native TvDetailScreen)
            if (state.cast.isNotEmpty()) {
                item(key = "detail-cast-strip") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        DetailSectionLabel(title = "演职员", count = "${state.cast.size}")
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().focusRestorer(),
                            contentPadding = PaddingValues(horizontal = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            itemsIndexed(
                                items = state.cast,
                                key = { idx, c -> "cast-${c.name}-$idx" },
                                contentType = { _, _ -> "detail-cast-card" },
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
                                                fontSize = 12.sp,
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

        // Pull-out Source Basket Drawer (拉篮式多源切换与主源星标管理)
        val weakGpuBasket = remember { TvGlassTier.isWeakTvGpu() }
        AnimatedVisibility(
            visible = showSourceBasket && state.sources.isNotEmpty(),
            enter = if (weakGpuBasket) EnterTransition.None else fadeIn(tween(150)),
            exit = if (weakGpuBasket) ExitTransition.None else fadeOut(tween(120)),
            modifier = Modifier.fillMaxSize(),
        ) {
            DetailSourceBasketOverlay(
                sources = state.sources,
                onSelectSource = { idx ->
                    showSourceBasket = false
                    actions.onSelectSource(idx)
                },
                onTogglePrimary = actions.onTogglePrimarySource,
                onDismiss = { showSourceBasket = false },
            )
        }

        // Non-focusable floating top mini title bar when scrolled past Hero header
        AnimatedVisibility(
            visible = showStickyTitle && state.title.isNotBlank(),
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(KinoComposeTokens.BgCanvas.copy(alpha = 0.90f), KinoComposeTokens.BgCanvas.copy(alpha = 0.60f), Color.Transparent),
                        ),
                    )
                    .padding(start = 48.dp, end = 48.dp, top = 16.dp, bottom = 18.dp),
            ) {
                KinoClearLogoTitle(
                    activity = activity,
                    logoUrl = state.logoUrl,
                    fallbackTitle = state.title,
                    compact = true,
                )
            }
        }
    }
}

@Composable
private fun CinemaEpisodeStillCard(
    activity: KinoAppHost,
    site: Cms.Site?,
    video: Cms.Video?,
    item: ComposeDetailEpisodeItem,
    scrapeRevision: Int,
    resolvedTmdbId: String = "",
    resolvedTmdbMediaType: String = "",
    resolvedTmdbSeason: Int = 0,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val cardScaleState = animateFloatAsState(
        targetValue = if (focused) 1.035f else 1f,
        animationSpec = if (weakGpu) {
            snap()
        } else {
            tween(durationMillis = MotionTokens.DURATION_FAST_MS, easing = FastOutSlowInEasing)
        },
        label = "epCardScale",
    )
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        item.isCurrent -> KinoComposeTokens.StrokeSpecular
        else -> KinoComposeTokens.StrokeHairline
    }
    val cardBg = if (focused) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow
    val cardShape = DETAIL_CARD_SHAPE
    val interactionSource = remember { MutableInteractionSource() }

    val metaKey = "${site?.key.orEmpty()}|${video?.id.orEmpty()}|${item.line.name}|${item.episode.name}|${item.episodeNumber}|r$scrapeRevision|t$resolvedTmdbId|s$resolvedTmdbSeason"
    var episodeMeta by remember(metaKey) {
        mutableStateOf(ComposeEpisodeMetaCache.get(metaKey))
    }

    // Resolve genuine per-episode TMDB HD still + episode title + episode overview asynchronously
    DisposableEffect(activity, metaKey) {
        var cancelled = false
        val existing = ComposeEpisodeMetaCache.get(metaKey)
        if (existing != null) {
            episodeMeta = existing
        } else if (site != null && video != null) {
            try {
                KinoArtworkRuntime.submitEpisodeLookup {
                    if (cancelled) return@submitEpisodeLookup
                    val resolved = TvEpisodeMetadata.resolve(
                        activity.asActivity(),
                        site,
                        video,
                        item.episode,
                        item.scrapedEpisode,
                        resolvedTmdbId,
                        resolvedTmdbMediaType,
                        resolvedTmdbSeason,
                    )
                    if (!resolved.temporarilyUnavailable &&
                        (resolved.stillUrl.isNotBlank() || resolved.overview.isNotBlank())
                    ) {
                        ComposeEpisodeMetaCache.put(metaKey, resolved)
                    }
                    activity.uiHandler.post {
                        if (!cancelled && activity.isHostAlive()) {
                            episodeMeta = resolved
                        }
                    }
                }
            } catch (_: Throwable) {
                // Best-effort per-episode lookup
            }
        }
        onDispose {
            cancelled = true
        }
    }

    val resolvedStillUrl = episodeMeta?.stillUrl?.takeIf { it.isNotBlank() } ?: item.fallbackStillUrl
    val resolvedTitle = episodeMeta?.title?.takeIf { it.isNotBlank() } ?: item.displayTitle
    val resolvedOverview = episodeMeta?.overview?.trim().orEmpty()
    val sizeLabel = remember(item.episode) {
        com.poixtig.kino.KinoEpisodeFocusCardTextSupport.extractFileSizeLabel(item.episode)
    }
    val durationLabel = remember(item.episode, episodeMeta) {
        com.poixtig.kino.KinoEpisodeFocusCardTextSupport.extractDurationLabel(item.episode, episodeMeta)
    }
    val soundHost = LocalContext.current as? KinoAppHost
    val onClickWithSound: () -> Unit = {
        TvFocusSound.onConfirmKey(soundHost)
        onClick()
    }

    Column(
        modifier = modifier
            .graphicsLayer {
                val s = cardScaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(cardShape)
            .background(cardBg, cardShape)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = borderColor,
                shape = cardShape,
            )
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged { state ->
                val now = state.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                focused = now
            }
            .tvConfirmKey(enabled = true, onClick = onClickWithSound)
            .focusable(interactionSource = interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClickWithSound,
            ),
    ) {
        // 16:9 Full-Bleed Per-Episode HD Still Frame
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(KinoComposeTokens.BgElevated),
        ) {
            if (resolvedStillUrl.isNotBlank()) {
                KinoPosterImage(
                    activity = activity,
                    url = resolvedStillUrl,
                    targetWidthPx = 640,
                    targetHeightPx = 360,
                    highRes = true,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Bottom obsidian gradient
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(42.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, KinoComposeTokens.BgCanvas.copy(alpha = 0.86f))),
                    ),
            )

            // Real Scraped Episode Number Pill (Top-Left: 第 01 集 / SP / Date)
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                    .background(KinoComposeTokens.BgCanvas.copy(alpha = 0.82f))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp),
            ) {
                BasicText(
                    text = item.episodeBadge,
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = 12.sp,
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
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                        .background(KinoComposeTokens.ScrimHudDense)
                        .padding(horizontal = 6.dp, vertical = 2.5.dp),
                ) {
                    BasicText(
                        text = item.badge,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (item.isCurrent) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
            }

            val bottomBadgePad = if (item.progressFraction in 0f..1f) 13.dp else 7.dp
            // File Size Badge (Bottom-Left: e.g. 91.9 GB)
            if (sizeLabel.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 7.dp, bottom = bottomBadgePad)
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                        .background(KinoComposeTokens.ScrimHud)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = sizeLabel,
                        maxLines = 1,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.FocusFillPearl,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            // Duration Badge (Bottom-Right: e.g. 48m / 2h 14m)
            if (durationLabel.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 7.dp, bottom = bottomBadgePad)
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                        .background(KinoComposeTokens.ScrimHud)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = durationLabel,
                        maxLines = 1,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.FocusFillPearl,
                            fontFeatureSettings = "tnum",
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
                        .background(KinoComposeTokens.BorderHighlight),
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

        // Episode Title & Per-Episode Overview Footer (generous padding so text is never clipped on focus)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(
                text = resolvedTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 12.5.sp,
                    fontWeight = if (focused || item.isCurrent) FontWeight.Bold else FontWeight.Medium,
                    color = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.TextPrimary,
                    fontFeatureSettings = "tnum",
                ),
            )
            if (resolvedOverview.isNotBlank()) {
                BasicText(
                    text = resolvedOverview,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        color = KinoComposeTokens.TextMuted,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DetailSecondaryActionPill(
    label: String,
    onClick: () -> Unit,
    onFocused: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        modifier = modifier.height(44.dp),
        cornerRadius = 999.dp,
        restColor = KinoComposeTokens.GlassLow,
        restStroke = KinoComposeTokens.StrokeHairline,
        invertOnFocus = true,
        focusScale = 1.035f,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
        onFocused = onFocused,
    ) { focused ->
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
            ),
        )
    }
}

@Composable
private fun DetailSectionLabel(
    title: String,
    count: String = "",
) {
    Row(
        modifier = Modifier.padding(horizontal = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = title,
            style = TextStyle(
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.TextPrimary,
            ),
        )
        if (count.isNotBlank()) {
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
}


@Composable
private fun DetailSourceBasketOverlay(
    sources: List<ComposeDetailSourceItem>,
    onSelectSource: (Int) -> Unit,
    onTogglePrimary: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    val activeIdx = remember(sources) { sources.indexOfFirst { it.selected }.coerceAtLeast(0) }
    val activeFocusRequester = remember { FocusRequester() }
    val closeFocusRequester = remember { FocusRequester() }
    var anyChildFocused by remember { mutableStateOf(false) }

    LaunchedEffect(sources.size, activeIdx) {
        gridState.kinoSnapToItem((activeIdx - 2).coerceAtLeast(0))
        if (!activeFocusRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })) {
            closeFocusRequester.requestFocusFrameSynced(maxFrames = 4, isFocused = { anyChildFocused })
        }
    }

    val basketMaxHeight = (LocalConfiguration.current.screenHeightDp * 0.84f).coerceAtLeast(320f).dp
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim.copy(alpha = 0.78f))
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                val ok = runCatching { activeFocusRequester.requestFocus(); true }.getOrDefault(false)
                if (ok) true else runCatching { closeFocusRequester.requestFocus(); true }.getOrDefault(false)
            }
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyUp) {
                        onDismiss()
                    }
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = basketMaxHeight)
                .padding(horizontal = 48.dp, vertical = 28.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(KinoComposeTokens.OverlayPanelSurface)
                .border(1.dp, KinoComposeTokens.BorderSubtle, RoundedCornerShape(22.dp))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        text = "片源拉篮 · 共 ${sources.size} 个匹配来源",
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = "按确定直接切源，右侧「★」可设为优先主源（下次点击热门最先匹配）",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.5.sp,
                        ),
                    )
                }
                TvComposeFilterChip(
                    label = "关闭",
                    countText = "",
                    selected = false,
                    modifier = Modifier.focusRequester(closeFocusRequester),
                    onClick = onDismiss,
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                state = gridState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .focusRestorer(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = sources,
                    key = { _, item -> "basket-src-${item.index}" },
                    contentType = { _, _ -> "detail-source-basket-row" },
                ) { idx, src ->
                    val isTargetFocus = idx == activeIdx
                    val metaText = buildString {
                        if (src.isPrimary) append("★ 优先主源")
                        if (src.episodeCount > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("本源 ${src.episodeCount} 集")
                        }
                        if (src.badge.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(src.badge)
                        }
                    }.ifEmpty { "点击切换到该来源" }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        var cardFocused by remember { mutableStateOf(false) }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .then(if (isTargetFocus) Modifier.focusRequester(activeFocusRequester) else Modifier)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    when {
                                        cardFocused -> KinoComposeTokens.FocusFillPearl
                                        src.selected -> KinoComposeTokens.ContentSurfaceElevated
                                        else -> KinoComposeTokens.ContentSurfaceRest
                                    },
                                )
                                .border(
                                    width = if (cardFocused) 2.dp else 1.dp,
                                    color = when {
                                        cardFocused -> KinoComposeTokens.FocusRimWhite
                                        src.selected -> KinoComposeTokens.StatusInfoBlue
                                        else -> KinoComposeTokens.StrokeHairline
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .onFocusChanged { cardFocused = it.isFocused }
                                .tvConfirmKey { onSelectSource(src.index) }
                                .focusable()
                                .clickable { onSelectSource(src.index) }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                BasicText(
                                    text = if (src.selected) "${src.label}  · 当前" else src.label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        color = if (cardFocused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                                BasicText(
                                    text = metaText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        color = if (cardFocused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextSecondary,
                                        fontSize = 12.sp,
                                    ),
                                )
                            }
                        }

                        var starFocused by remember { mutableStateOf(false) }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    when {
                                        starFocused -> KinoComposeTokens.FocusFillPearl
                                        src.isPrimary -> KinoComposeTokens.ContentSurfaceElevated
                                        else -> KinoComposeTokens.ContentSurfaceRest
                                    },
                                )
                                .border(
                                    width = if (starFocused) 2.dp else 1.dp,
                                    color = when {
                                        starFocused -> KinoComposeTokens.FocusRimWhite
                                        src.isPrimary -> KinoComposeTokens.CinemaGold
                                        else -> KinoComposeTokens.StrokeHairline
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .onFocusChanged { starFocused = it.isFocused }
                                .tvConfirmKey { onTogglePrimary(src.index) }
                                .focusable()
                                .clickable { onTogglePrimary(src.index) }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                text = if (src.isPrimary) "★ 主源" else "☆ 主源",
                                maxLines = 1,
                                style = TextStyle(
                                    color = when {
                                        starFocused -> KinoComposeTokens.TextOnFocus
                                        src.isPrimary -> KinoComposeTokens.CinemaGold
                                        else -> KinoComposeTokens.TextSecondary
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
