// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.core.KinoArtworkRuntime
import com.poixtig.kino.KinoEpisodeFocusCardTextSupport
import com.poixtig.kino.MotionTokens
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvEpisodeMetadata
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvGlassTier
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.TvSeriesScraper
import com.poixtig.kino.core.KinoAppHost
import java.lang.ref.WeakReference

private const val EPISODE_GROUP_PAGE_SIZE = 24

private val PLAYBACK_DRAWER_SCRIM = Color(0x4204060A)
private val PLAYBACK_DRAWER_PANEL_SHAPE = RoundedCornerShape(26.dp)
private val PLAYBACK_DRAWER_PANEL_BRUSH: Brush = Brush.horizontalGradient(
    listOf(
        Color(0x9C0D0F14),
        Color(0xB211141B),
        Color(0xBD13161E),
    ),
)

internal data class PlaybackDrawerEpisodeItem(
    val index: Int,
    val label: String,
    val isCurrent: Boolean,
    val episodeBadge: String = "",
    val episode: Cms.Episode? = null,
    val scrapedEpisode: TvSeriesScraper.ScrapedEpisode? = null,
    val initialStillUrl: String = "",
    val initialTitle: String = "",
    val initialOverview: String = "",
    val metaLabel: String = "",
)

@Immutable
internal data class PlaybackDrawerLineItem(
    val index: Int,
    val name: String,
    val episodeCount: Int,
    val isCurrent: Boolean,
)

/**
 * Lightweight right-edge Liquid Glass side drawer for in-player Episode & Line switching.
 * Dynamically distinguishes per-episode thumbnail cards (when a genuine still image is available)
 * from refined title-only Obsidian Glass cards (when only title metadata is present), sharing the
 * exact same focus grammar, typography, and zero-jank weak-GPU motion across both layouts.
 */
internal object KinoComposePlaybackDrawer {

    private var activeDialogRef: WeakReference<Dialog>? = null

    fun isShowing(): Boolean = activeDialogRef?.get()?.isShowing == true

    fun dismissIfShowing() {
        val dlg = activeDialogRef?.get()
        if (dlg != null && dlg.isShowing) {
            try {
                TvDialogFocusCoordinator.safeDismiss(dlg)
            } catch (_: Throwable) {
            }
        }
        activeDialogRef = null
    }

    fun show(
        host: KinoAppHost,
        title: String,
        activeLineName: String,
        episodes: List<PlaybackDrawerEpisodeItem>,
        lines: List<PlaybackDrawerLineItem>,
        initialTab: Int = 0,
        site: Cms.Site? = null,
        video: Cms.Video? = null,
        showRichCards: Boolean = true,
        onSelectEpisode: (Int) -> Unit,
        onSelectLine: (Int) -> Unit,
        onDismiss: () -> Unit,
    ): Dialog? {
        if (!host.isHostAlive()) return null
        dismissIfShowing()

        val dlg = TvRemoteDialog(
            host.asActivity(),
            android.R.style.Theme_Translucent_NoTitleBar_Fullscreen,
        ).apply {
            diagName = "compose-playback-drawer"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val windowFocusEpochState = mutableIntStateOf(0)

        val cv = KinoComposeHostBridge.createComposeView(host.asActivity()) {
            PlaybackSideDrawerContent(
                host = host,
                title = title,
                activeLineName = activeLineName,
                episodes = episodes,
                lines = lines,
                initialTab = if (initialTab == 1 && lines.size > 1) 1 else 0,
                site = site,
                video = video,
                showRichCards = showRichCards,
                windowFocusEpoch = windowFocusEpochState.intValue,
                onSelectEpisode = { epIdx ->
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onSelectEpisode(epIdx)
                },
                onSelectLine = { lineIdx ->
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onSelectLine(lineIdx)
                },
                onClose = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        dlg.onWindowFocusGained = {
            windowFocusEpochState.intValue = windowFocusEpochState.intValue + 1
        }
        KinoComposeHostBridge.bindDialogFocus(host.asActivity(), dlg, cv)
        dlg.window?.let { w ->
            w.decorView.tag = "tv-playback-side-drawer"
            w.setWindowAnimations(0)
            w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            if (activeDialogRef?.get() === dlg) {
                activeDialogRef = null
            }
            onDismiss()
        }
        focusToken = TvDialogFocusCoordinator.acquire(host, dlg)
        activeDialogRef = WeakReference(dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }
}

@Composable
private fun PlaybackSideDrawerContent(
    host: KinoAppHost,
    title: String,
    activeLineName: String,
    episodes: List<PlaybackDrawerEpisodeItem>,
    lines: List<PlaybackDrawerLineItem>,
    initialTab: Int,
    site: Cms.Site?,
    video: Cms.Video?,
    showRichCards: Boolean,
    windowFocusEpoch: Int = 0,
    onSelectEpisode: (Int) -> Unit,
    onSelectLine: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val hasMultipleLines = lines.size > 1
    var activeTab by remember(initialTab, hasMultipleLines) {
        mutableIntStateOf(if (initialTab == 1 && hasMultipleLines) 1 else 0)
    }

    val currentEpPos = remember(episodes) {
        episodes.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
    }
    val currentLinePos = remember(lines) {
        lines.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
    }

    val groupCount = remember(episodes.size) {
        if (episodes.size <= EPISODE_GROUP_PAGE_SIZE) {
            1
        } else {
            (episodes.size + EPISODE_GROUP_PAGE_SIZE - 1) / EPISODE_GROUP_PAGE_SIZE
        }
    }
    var activeGroup by remember(currentEpPos, groupCount) {
        mutableIntStateOf((currentEpPos / EPISODE_GROUP_PAGE_SIZE).coerceIn(0, (groupCount - 1).coerceAtLeast(0)))
    }

    val visibleEpisodes = remember(episodes, activeGroup, groupCount) {
        if (groupCount <= 1) {
            episodes
        } else {
            val start = activeGroup * EPISODE_GROUP_PAGE_SIZE
            val end = (start + EPISODE_GROUP_PAGE_SIZE).coerceAtMost(episodes.size)
            if (start in 0 until end) episodes.subList(start, end) else emptyList()
        }
    }

    val initialLocalEpIdx = remember(visibleEpisodes) {
        visibleEpisodes.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
    }
    val epListState = rememberLazyListState(
        initialFirstVisibleItemIndex = (initialLocalEpIdx - 2).coerceAtLeast(0),
    )
    val lineListState = rememberLazyListState(
        initialFirstVisibleItemIndex = (currentLinePos - 2).coerceAtLeast(0),
    )
    val activeItemRequester = remember { FocusRequester() }
    val tabEpisodeRequester = remember { FocusRequester() }
    val tabLineRequester = remember { FocusRequester() }
    var anyChildFocused by remember { mutableStateOf(false) }
    var activeItemFocused by remember(activeTab, activeGroup) { mutableStateOf(false) }
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val inputModeManager = LocalInputModeManager.current

    LaunchedEffect(isWindowFocused, activeTab, activeGroup, windowFocusEpoch) {
        inputModeManager.ensureTvKeyboardMode()
        withFrameNanos { }
        if (activeTab == 0) {
            val localIdx = visibleEpisodes.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
            if (visibleEpisodes.isNotEmpty()) {
                val targetScroll = (localIdx - 2).coerceAtLeast(0)
                epListState.kinoSnapToItem(targetScroll)
                withFrameNanos { }
                val isVisible = epListState.layoutInfo.visibleItemsInfo.any { it.index == localIdx }
                if (!isVisible) {
                    epListState.kinoSnapToItem(localIdx)
                    withFrameNanos { }
                }
            }
        } else if (lines.isNotEmpty()) {
            val targetScroll = (currentLinePos - 2).coerceAtLeast(0)
            lineListState.kinoSnapToItem(targetScroll)
            withFrameNanos { }
            val isVisible = lineListState.layoutInfo.visibleItemsInfo.any { it.index == currentLinePos }
            if (!isVisible) {
                lineListState.kinoSnapToItem(currentLinePos)
                withFrameNanos { }
            }
        }
        val landed = activeItemRequester.requestFocusFrameSynced(maxFrames = 8, isFocused = { activeItemFocused })
        if (!landed && !activeItemFocused && !anyChildFocused && hasMultipleLines) {
            val fallbackTab = if (activeTab == 0) tabEpisodeRequester else tabLineRequester
            fallbackTab.requestFocusFrameSynced(maxFrames = 4, isFocused = { anyChildFocused })
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                activeItemRequester.requestFocus()
            }
            .background(PLAYBACK_DRAWER_SCRIM)
            .pointerInput(onClose) {
                detectTapGestures(onTap = { onClose() })
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    onClose()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(
            modifier = Modifier
                .padding(top = 18.dp, bottom = 18.dp, end = 18.dp)
                .fillMaxHeight()
                .width(476.dp)
                .clip(PLAYBACK_DRAWER_PANEL_SHAPE)
                .background(PLAYBACK_DRAWER_PANEL_BRUSH)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, PLAYBACK_DRAWER_PANEL_SHAPE)
                .pointerInput(Unit) {
                    detectTapGestures(onTap = {})
                }
                .padding(horizontal = 22.dp, vertical = 22.dp),
        ) {
            // Header
            BasicText(
                text = title.ifBlank { "快捷选集与换线" },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Spacer(modifier = Modifier.height(4.dp))
            BasicText(
                text = if (activeTab == 0) {
                    "当前线路：${activeLineName.ifBlank { "默认" }} · 共 ${episodes.size} 集"
                } else {
                    "共 ${lines.size} 条可用线路 · 切换即时生效"
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = KinoComposeTokens.TabularCaption,
            )

            // Dual Tab Bar (Episodes / Lines)
            if (hasMultipleLines) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DrawerTabPill(
                        label = "选集 (${episodes.size})",
                        selected = activeTab == 0,
                        requester = tabEpisodeRequester,
                        host = host,
                        modifier = Modifier.weight(1f),
                        onClick = { activeTab = 0 },
                    )
                    DrawerTabPill(
                        label = "换线 (${lines.size})",
                        selected = activeTab == 1,
                        requester = tabLineRequester,
                        host = host,
                        modifier = Modifier.weight(1f),
                        onClick = { activeTab = 1 },
                    )
                }
            }

            // Optional Episode Group Chips (>24 episodes)
            if (activeTab == 0 && groupCount > 1) {
                Spacer(modifier = Modifier.height(12.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth().focusRestorer(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(groupCount, key = { g -> "grp_$g" }, contentType = { "drawer-ep-group" }) { g ->
                        val startNum = g * EPISODE_GROUP_PAGE_SIZE + 1
                        val endNum = ((g + 1) * EPISODE_GROUP_PAGE_SIZE).coerceAtMost(episodes.size)
                        DrawerGroupChip(
                            label = "$startNum-$endNum",
                            selected = g == activeGroup,
                            host = host,
                            onClick = { activeGroup = g },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Main Scrollable List
            if (activeTab == 0) {
                val targetFocusLocal = visibleEpisodes.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
                LazyColumn(
                    state = epListState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    itemsIndexed(
                        items = visibleEpisodes,
                        key = { _, item -> "ep_${item.index}" },
                        contentType = { _, item ->
                            if (showRichCards && item.initialStillUrl.isNotBlank()) "drawer-ep-still" else "drawer-ep-adaptive"
                        },
                    ) { localIdx, item ->
                        DrawerEpisodeAdaptiveCard(
                            item = item,
                            site = site,
                            video = video,
                            activeLineName = activeLineName,
                            showRichCards = showRichCards,
                            requester = if (localIdx == targetFocusLocal) activeItemRequester else null,
                            onFocused = { if (localIdx == targetFocusLocal) activeItemFocused = true },
                            host = host,
                            onClick = { onSelectEpisode(item.index) },
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = lineListState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    itemsIndexed(
                        items = lines,
                        key = { _, item -> "line_${item.index}" },
                        contentType = { _, _ -> "drawer-line-row" },
                    ) { localIdx, item ->
                        DrawerRowItem(
                            title = item.name.ifBlank { "线路 ${item.index + 1}" },
                            badge = if (item.isCurrent) "当前线路" else "${item.episodeCount} 集",
                            isCurrent = item.isCurrent,
                            requester = if (localIdx == currentLinePos) activeItemRequester else null,
                            onFocused = { if (localIdx == currentLinePos) activeItemFocused = true },
                            host = host,
                            onClick = { onSelectLine(item.index) },
                        )
                    }
                }
            }

            // Bottom subtle hint
            BasicText(
                text = "按返回键收起抽屉 · 画面持续播放",
                style = TextStyle(
                    color = KinoComposeTokens.TextMuted,
                    fontSize = 12.sp,
                ),
            )
        }
    }
}

@Composable
private fun DrawerEpisodeAdaptiveCard(
    item: PlaybackDrawerEpisodeItem,
    site: Cms.Site?,
    video: Cms.Video?,
    activeLineName: String,
    showRichCards: Boolean,
    requester: FocusRequester?,
    onFocused: () -> Unit = {},
    host: KinoAppHost,
    onClick: () -> Unit,
) {
    val epName = item.episode?.name.orEmpty()
    val cachePrefix = "${site?.key.orEmpty()}|${video?.id.orEmpty()}|$activeLineName|$epName|"
    val drawerCacheKey = "${cachePrefix}drawer|${item.index}"
    var episodeMeta by remember(drawerCacheKey) {
        mutableStateOf(
            ComposeEpisodeMetaCache.findByPrefix(cachePrefix)
                ?: ComposeEpisodeMetaCache.get(drawerCacheKey),
        )
    }

    // Asynchronously resolve genuine per-episode still + official title + overview when rich cards are enabled
    DisposableEffect(host, drawerCacheKey, showRichCards) {
        var cancelled = false
        val ep = item.episode
        val existing = ComposeEpisodeMetaCache.findByPrefix(cachePrefix)
            ?: ComposeEpisodeMetaCache.get(drawerCacheKey)
        if (existing != null) {
            episodeMeta = existing
        } else if (showRichCards && site != null && video != null && ep != null && item.initialStillUrl.isBlank()) {
            try {
                KinoArtworkRuntime.submitEpisodeLookup {
                    if (cancelled || !host.isHostAlive()) return@submitEpisodeLookup
                    val resolved = TvEpisodeMetadata.resolve(
                        host.asActivity(),
                        site,
                        video,
                        ep,
                        item.scrapedEpisode,
                    )
                    if (!resolved.temporarilyUnavailable &&
                        (resolved.stillUrl.isNotBlank() || resolved.title.isNotBlank() || resolved.overview.isNotBlank())
                    ) {
                        ComposeEpisodeMetaCache.put(drawerCacheKey, resolved)
                    }
                    host.uiHandler.post {
                        if (!cancelled && host.isHostAlive()) {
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

    val resolvedStillUrl = episodeMeta?.stillUrl?.takeIf { it.isNotBlank() } ?: item.initialStillUrl
    var imageLoadFailed by remember(resolvedStillUrl) { mutableStateOf(false) }
    val useStillCard = showRichCards && resolvedStillUrl.isNotBlank() && !imageLoadFailed

    val fallbackLabel = item.label.ifBlank { "第 ${item.index + 1} 集" }
    val officialTitle = episodeMeta?.title?.takeIf { it.isNotBlank() } ?: item.initialTitle
    val displayTitle = when {
        officialTitle.isNotBlank() && !officialTitle.equals(fallbackLabel, ignoreCase = true) -> officialTitle
        else -> fallbackLabel
    }
    val durationLabel = remember(item.episode, episodeMeta) {
        KinoEpisodeFocusCardTextSupport.extractDurationLabel(item.episode, episodeMeta)
    }
    val overviewSnippet = episodeMeta?.overview?.trim()?.takeIf { it.isNotBlank() } ?: item.initialOverview
    val secondaryMeta = when {
        overviewSnippet.isNotBlank() -> overviewSnippet
        durationLabel.isNotBlank() -> durationLabel
        item.metaLabel.isNotBlank() -> item.metaLabel
        else -> ""
    }
    val badgeText = item.episodeBadge.ifBlank {
        String.format(java.util.Locale.ROOT, "%02d", item.index + 1)
    }

    var focused by remember { mutableStateOf(false) }
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.02f else 1f,
        animationSpec = if (TvGlassTier.isWeakTvGpu()) {
            snap()
        } else {
            tween(durationMillis = MotionTokens.DURATION_FAST_MS, easing = FastOutSlowInEasing)
        },
        label = "drawerEpScale",
    )
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        item.isCurrent -> KinoComposeTokens.LiquidGlassButtonRest
        else -> KinoComposeTokens.SurfaceChipRest
    }
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        item.isCurrent -> KinoComposeTokens.CinemaGold.copy(alpha = 0.45f)
        else -> Color.Transparent
    }
    val titleColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
    val subColor = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextMuted
    val cardShape = RoundedCornerShape(16.dp)
    val baseModifier = if (requester != null) Modifier.focusRequester(requester) else Modifier

    Row(
        modifier = baseModifier
            .fillMaxWidth()
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(cardShape)
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, cardShape)
            .onFocusChanged { st ->
                val now = st.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
                if (now) onFocused()
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(host)
                onClick()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(host)
                    onClick()
                },
            )
            .padding(
                horizontal = if (useStillCard) 10.dp else 12.dp,
                vertical = if (useStillCard) 7.dp else 9.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (useStillCard) {
            // Mode A: Rich 16:9 Still Frame Card (when genuine per-episode image is available)
            val thumbShape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .width(92.dp)
                    .height(52.dp)
                    .clip(thumbShape)
                    .background(KinoComposeTokens.BgElevated),
            ) {
                KinoPosterImage(
                    activity = host,
                    url = resolvedStillUrl,
                    targetWidthPx = 320,
                    targetHeightPx = 180,
                    highRes = false,
                    modifier = Modifier.fillMaxSize(),
                    onLoadResult = { ok ->
                        if (!ok) imageLoadFailed = true
                    },
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, KinoComposeTokens.BgCanvas.copy(alpha = 0.84f)),
                            ),
                        ),
                )
                // Top-left frosted episode number pill
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(KinoComposeTokens.BgCanvas.copy(alpha = 0.80f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = badgeText,
                        maxLines = 1,
                        style = TextStyle(
                            color = KinoComposeTokens.FocusFillPearl,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
                if (item.isCurrent) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(KinoComposeTokens.BgCanvas.copy(alpha = 0.84f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        BasicText(
                            text = "▶ 播放中",
                            maxLines = 1,
                            style = TextStyle(
                                color = KinoComposeTokens.StatusEmerald,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(
                    text = displayTitle,
                    maxLines = if (secondaryMeta.isNotBlank()) 2 else 3,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = titleColor,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontWeight = if (focused || item.isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    ),
                )
                if (secondaryMeta.isNotBlank()) {
                    BasicText(
                        text = secondaryMeta,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = subColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        } else {
            // Mode B: Refined Title-Only Obsidian Glass Card (no empty image slot)
            val pillBg = when {
                focused -> KinoComposeTokens.BgCanvas.copy(alpha = 0.14f)
                item.isCurrent -> KinoComposeTokens.CinemaGold.copy(alpha = 0.18f)
                else -> KinoComposeTokens.SurfaceChipSelected
            }
            val pillBorder = when {
                focused -> Color.Transparent
                item.isCurrent -> KinoComposeTokens.CinemaGold.copy(alpha = 0.45f)
                else -> KinoComposeTokens.BorderSubtle
            }
            val pillTextColor = when {
                focused -> KinoComposeTokens.TextOnFocus
                item.isCurrent -> KinoComposeTokens.CinemaGold
                else -> KinoComposeTokens.TextSecondary
            }
            val badgeShape = RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp)
                    .clip(badgeShape)
                    .background(pillBg)
                    .border(1.dp, pillBorder, badgeShape)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = badgeText,
                    maxLines = 1,
                    style = TextStyle(
                        color = pillTextColor,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                BasicText(
                    text = displayTitle,
                    maxLines = if (secondaryMeta.isNotBlank()) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = titleColor,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontWeight = if (focused || item.isCurrent) FontWeight.Bold else FontWeight.Medium,
                    ),
                )
                if (secondaryMeta.isNotBlank()) {
                    BasicText(
                        text = secondaryMeta,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = subColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
            if (item.isCurrent) {
                Spacer(modifier = Modifier.width(10.dp))
                BasicText(
                    text = "▶ 播放中",
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.StatusEmerald,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DrawerTabPill(
    label: String,
    selected: Boolean,
    requester: FocusRequester,
    host: KinoAppHost,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        selected -> KinoComposeTokens.SurfaceChipSelected
        else -> KinoComposeTokens.SurfaceChipRest
    }
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        selected -> KinoComposeTokens.BorderElevated
        else -> KinoComposeTokens.BorderSubtle
    }
    val textColor = when {
        focused -> KinoComposeTokens.TextOnFocus
        selected -> KinoComposeTokens.TextPrimary
        else -> KinoComposeTokens.TextSecondary
    }
    Box(
        modifier = modifier
            .focusRequester(requester)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .onFocusChanged { st ->
                val now = st.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(host)
                onClick()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(host)
                    onClick()
                },
            )
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(
                color = textColor,
                fontSize = 13.5.sp,
                fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

@Composable
private fun DrawerGroupChip(
    label: String,
    selected: Boolean,
    host: KinoAppHost,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        selected -> KinoComposeTokens.SurfaceChipSelected
        else -> KinoComposeTokens.SurfaceChipRest
    }
    val textColor = when {
        focused -> KinoComposeTokens.TextOnFocus
        selected -> KinoComposeTokens.TextPrimary
        else -> KinoComposeTokens.TextSecondary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(KinoComposeTokens.RadiusPill))
            .background(bg)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle,
                shape = RoundedCornerShape(KinoComposeTokens.RadiusPill),
            )
            .onFocusChanged { st ->
                val now = st.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(host)
                onClick()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(host)
                    onClick()
                },
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(
                color = textColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

@Composable
private fun DrawerRowItem(
    title: String,
    badge: String?,
    isCurrent: Boolean,
    requester: FocusRequester?,
    onFocused: () -> Unit = {},
    host: KinoAppHost,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.02f else 1f,
        animationSpec = if (TvGlassTier.isWeakTvGpu()) {
            snap()
        } else {
            tween(durationMillis = MotionTokens.DURATION_FAST_MS, easing = FastOutSlowInEasing)
        },
        label = "drawerRowScale",
    )
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        isCurrent -> KinoComposeTokens.LiquidGlassButtonRest
        else -> KinoComposeTokens.SurfaceChipRest
    }
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        isCurrent -> KinoComposeTokens.CinemaGold.copy(alpha = 0.45f)
        else -> Color.Transparent
    }
    val titleColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
    val badgeColor = when {
        focused -> KinoComposeTokens.TextSecondaryOnFocus
        isCurrent -> KinoComposeTokens.StatusEmerald
        else -> KinoComposeTokens.TextMuted
    }
    val baseModifier = if (requester != null) {
        Modifier.focusRequester(requester)
    } else {
        Modifier
    }
    Row(
        modifier = baseModifier
            .fillMaxWidth()
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(16.dp))
            .onFocusChanged { st ->
                val now = st.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
                if (now) onFocused()
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(host)
                onClick()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(host)
                    onClick()
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = titleColor,
                fontSize = 14.sp,
                fontWeight = if (focused || isCurrent) FontWeight.Bold else FontWeight.Medium,
            ),
            modifier = Modifier.weight(1f),
        )
        if (!badge.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(10.dp))
            BasicText(
                text = badge,
                maxLines = 1,
                style = TextStyle(
                    color = badgeColor,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}
