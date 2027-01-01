// Copyright (C) 2026 Poixtig
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.core.KinoAppHost
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoLibraryHost
import com.poixtig.kino.TvHistoryPage
import com.poixtig.kino.Favorites
import com.poixtig.kino.Prefs
import com.poixtig.kino.WatchHistory
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusRestorer

/**
 * Pure Jetpack Compose TV Watch History full-screen page replacing legacy RecyclerView
 * rendering in [TvHistoryPage.historyPage] on Android TV.
 */
@Immutable
private data class HistoryCardUiModel(
    val key: String,
    val title: String,
    val subtitle: String,
    val posterUrl: String,
    val progressRatio: Float,
)

private val HISTORY_BG_BRUSH = Brush.verticalGradient(
    listOf(Color(0xFF0C0E12), Color(0xFF07080B)),
)
private val HISTORY_CARD_SHAPE = RoundedCornerShape(KinoComposeTokens.RadiusCard)
private val HISTORY_POSTER_SHAPE = RoundedCornerShape(12.dp)
private val HISTORY_PILL_SHAPE = RoundedCornerShape(999.dp)
private val HISTORY_SHEET_SHAPE = RoundedCornerShape(KinoComposeTokens.RadiusModal)

internal object KinoComposeHistoryScreen {

    fun show(
        a: KinoLibraryHost,
        entries: List<WatchHistory.Entry>,
        onOpenEntry: (WatchHistory.Entry) -> Unit,
        onManageEntry: (WatchHistory.Entry) -> Unit,
        onClearAll: () -> Unit,
        initialTab: Int = 0,
    ) {
        if (!a.isHostAlive()) return
        val corrupted = WatchHistory.isCorrupted() || a.hostPrefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)
        val root = FrameLayout(a.asActivity()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(0xFF0A0D14.toInt())
        }
        val composeView = KinoComposeHostBridge.createComposeView(a) {
            HistoryPageContent(
                a = a,
                entries = entries,
                corrupted = corrupted,
                privateMode = a.isPrivateMode,
                onBack = { a.navigateBack() },
                onOpenEntry = onOpenEntry,
                onManageEntry = onManageEntry,
                onClearAll = onClearAll,
                onCloudSync = { a.showCloudSyncDialog { a.refreshActiveScreen() } },
                initialTab = initialTab,
            )
        }
        root.addView(
            composeView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        a.presentRootView(root, true)
    }

    @Composable
    private fun HistoryPageContent(
        a: KinoLibraryHost,
        entries: List<WatchHistory.Entry>,
        corrupted: Boolean,
        privateMode: Boolean,
        onBack: () -> Unit,
        onOpenEntry: (WatchHistory.Entry) -> Unit,
        onManageEntry: (WatchHistory.Entry) -> Unit,
        onClearAll: () -> Unit,
        onCloudSync: () -> Unit,
        initialTab: Int = 0,
    ) {
        val historyTabFocus = remember { FocusRequester() }
        val gridState = rememberLazyGridState()
        val favGridState = rememberLazyGridState()
        val coroutineScope = rememberCoroutineScope()
        var navJob by remember { mutableStateOf<Job?>(null) }
        var activeTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
        var liveEntries by remember(entries) { mutableStateOf(entries) }
        val historyCardModels = remember(liveEntries) {
            liveEntries.map { entry ->
                val ratio = if (entry.duration > 0L) {
                    (entry.position.toFloat() / entry.duration.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val ep = entry.episode.orEmpty().trim()
                val badge = TvHistoryPage.historyProgressBadge(entry)
                val subtitle = when {
                    ep.isNotEmpty() && badge.isNotEmpty() -> "$ep · $badge"
                    ep.isNotEmpty() -> ep
                    badge.isNotEmpty() -> badge
                    else -> TvHistoryPage.historyTimeSummary(entry)
                }
                HistoryCardUiModel(
                    key = entry.key(),
                    title = entry.title.orEmpty().ifBlank { "未命名影片" },
                    subtitle = subtitle.ifBlank { "继续观看" },
                    posterUrl = entry.poster.orEmpty(),
                    progressRatio = ratio,
                )
            }
        }
        KinoEnsureTvKeyboardModeOnWindowFocus()
        var favRefreshTick by remember { mutableIntStateOf(0) }
        val favEntries = remember(favRefreshTick, activeTab) {
            runCatching { Favorites.read(a.hostPrefs.getString(Prefs.FAVORITES, "")) }.getOrDefault(emptyList())
        }
        val favCardModels = remember(favEntries) {
            favEntries.mapIndexed { idx, fav ->
                HistoryCardUiModel(
                    key = "fav_${fav.key()}_$idx",
                    title = fav.title.orEmpty().ifBlank { "未命名影片" },
                    subtitle = "收藏",
                    posterUrl = fav.poster.orEmpty(),
                    progressRatio = 0f,
                )
            }
        }
        val cardRequesters = remember { HashMap<Int, FocusRequester>() }
        fun cardRequester(idx: Int): FocusRequester = cardRequesters.getOrPut(idx) { FocusRequester() }
        val favRequesters = remember { HashMap<Int, FocusRequester>() }
        fun favRequester(idx: Int): FocusRequester = favRequesters.getOrPut(idx) { FocusRequester() }

        fun moveGridFocus(
            state: androidx.compose.foundation.lazy.grid.LazyGridState,
            requesterFor: (Int) -> FocusRequester,
            target: Int,
            cols: Int,
        ) {
            navJob?.cancel()
            val isVisible = state.layoutInfo.visibleItemsInfo.any { it.index == target }
            if (isVisible) {
                val moved = runCatching { requesterFor(target).requestFocus(); true }.getOrDefault(false)
                if (moved) return
            }
            navJob = coroutineScope.launch {
                val rowStart = (target / cols) * cols
                state.kinoSnapToItem(rowStart)
                withFrameNanos { }
                val ok = runCatching { requesterFor(target).requestFocus(); true }.getOrDefault(false)
                if (!ok) {
                    withFrameNanos { }
                    runCatching { requesterFor(target).requestFocus() }
                }
            }
        }

        var managingEntry by remember { mutableStateOf<WatchHistory.Entry?>(null) }
        var managingIndex by remember { mutableIntStateOf(-1) }
        var initialFocused by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            if (!initialFocused) {
                val ok = if (activeTab == 0 && liveEntries.isNotEmpty()) {
                    cardRequester(0).requestFocusFrameSynced(maxFrames = 4)
                } else {
                    false
                }
                if (!ok) {
                    historyTabFocus.requestFocusFrameSynced(maxFrames = 3)
                }
                initialFocused = true
            }
        }

        fun focusCardAt(targetIdx: Int, listSize: Int) {
            coroutineScope.launch {
                if (listSize > 0) {
                    val safe = targetIdx.coerceIn(0, listSize - 1)
                    cardRequester(safe).requestFocusFrameSynced(maxFrames = 5)
                } else {
                    historyTabFocus.requestFocusFrameSynced(maxFrames = 3)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(HISTORY_BG_BRUSH)
                .onPreviewKeyEvent { ev ->
                    if (ev.key == Key.Back || ev.key == Key.Escape) {
                        if (ev.type == KeyEventType.KeyDown) {
                            true
                        } else if (ev.type == KeyEventType.KeyUp) {
                            if (managingEntry != null) {
                                val restoreIdx = managingIndex
                                managingEntry = null
                                focusCardAt(restoreIdx, liveEntries.size)
                            } else if (activeTab == 1) {
                                activeTab = 0
                                focusCardAt(0, liveEntries.size)
                            } else {
                                onBack()
                            }
                            true
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 40.dp, vertical = 26.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            text = if (activeTab == 1) "我的收藏" else "观看历史",
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 24.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        BasicText(
                            text = if (activeTab == 1) {
                                "${favEntries.size} 部收藏 · 确认打开详情，按菜单键取消收藏"
                            } else if (liveEntries.isEmpty()) {
                                "暂无记录"
                            } else {
                                "${liveEntries.size} 部观看记录 · 确认继续观看，按菜单键管理单条"
                            },
                            style = TextStyle(
                                color = KinoComposeTokens.TextSlateSecondary,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                    HistoryPillButton(
                        text = if (activeTab == 0) "观看历史 (${liveEntries.size})" else "观看历史",
                        selected = activeTab == 0,
                        modifier = Modifier.focusRequester(historyTabFocus),
                        onClick = { activeTab = 0 },
                    )
                    HistoryPillButton(
                        text = if (activeTab == 1) "我的收藏 (${favEntries.size})" else "我的收藏",
                        selected = activeTab == 1,
                        onClick = { activeTab = 1 },
                    )
                    if (!privateMode) {
                        HistoryPillButton(text = "云同步", onClick = onCloudSync)
                    }
                    if (activeTab == 0 && (liveEntries.isNotEmpty() || corrupted)) {
                        HistoryPillButton(
                            text = if (corrupted) "重置历史" else "清空历史",
                            danger = true,
                            onClick = onClearAll,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                if (activeTab == 1) {
                    if (favEntries.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                text = "暂无收藏内容，在详情页点击收藏后会显示在这里",
                                style = TextStyle(color = KinoComposeTokens.TextCoolSecondary, fontSize = 15.sp),
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            state = favGridState,
                            columns = GridCells.Fixed(5),
                            modifier = Modifier.fillMaxSize().focusRestorer(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            itemsIndexed(
                                items = favCardModels,
                                key = { _, model -> model.key },
                                contentType = { _, _ -> "fav_card" },
                            ) { idx, model ->
                                val fav = favEntries.getOrNull(idx) ?: return@itemsIndexed
                                HistoryPosterCard(
                                    a = a,
                                    model = model,
                                    modifier = Modifier
                                        .focusRequester(favRequester(idx))
                                        .onPreviewKeyEvent { ev ->
                                            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            val cols = 5
                                            val total = favCardModels.size
                                            when (ev.key) {
                                                Key.DirectionDown -> {
                                                    val curRow = idx / cols
                                                    val lastRow = (total - 1) / cols
                                                    if (curRow >= lastRow) {
                                                        true
                                                    } else {
                                                        moveGridFocus(favGridState, ::favRequester, (idx + cols).coerceAtMost(total - 1), cols)
                                                        true
                                                    }
                                                }
                                                Key.DirectionUp -> {
                                                    if (idx >= cols) {
                                                        moveGridFocus(favGridState, ::favRequester, idx - cols, cols)
                                                        true
                                                    } else {
                                                        false
                                                    }
                                                }
                                                else -> false
                                            }
                                        },
                                    onClick = {
                                        val site = a.currentConfig?.sites?.firstOrNull { it.key == fav.site } ?: return@HistoryPosterCard
                                        a.openVideoListing(site, fav.video())
                                    },
                                    onManage = {
                                        val updated = Favorites.toggle(
                                            a.hostPrefs.getString(Prefs.FAVORITES, ""),
                                            fav.site,
                                            fav.video(),
                                        )
                                        a.hostPrefs.edit().putString(Prefs.FAVORITES, updated).apply()
                                        favRefreshTick++
                                    },
                                )
                            }
                        }
                    }
                } else if (liveEntries.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            BasicText(
                                text = if (corrupted) {
                                    "观看历史数据异常，已暂停更新并保留本地损坏备份。可重置历史后恢复记录。"
                                } else {
                                    "播放影片后会自动在这里记录集数和进度"
                                },
                                style = TextStyle(
                                    color = KinoComposeTokens.TextCoolSecondary,
                                    fontSize = 15.sp,
                                ),
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(5),
                        modifier = Modifier.fillMaxSize().focusRestorer(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        itemsIndexed(
                            items = historyCardModels,
                            key = { _, model -> model.key },
                            contentType = { _, _ -> "history_card" },
                        ) { index, model ->
                            val entry = liveEntries.getOrNull(index) ?: return@itemsIndexed
                            HistoryPosterCard(
                                a = a,
                                model = model,
                                modifier = Modifier
                                    .focusRequester(cardRequester(index))
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        val cols = 5
                                        val total = historyCardModels.size
                                        when (ev.key) {
                                            Key.DirectionDown -> {
                                                val curRow = index / cols
                                                val lastRow = (total - 1) / cols
                                                if (curRow >= lastRow) {
                                                    true
                                                } else {
                                                    moveGridFocus(gridState, ::cardRequester, (index + cols).coerceAtMost(total - 1), cols)
                                                    true
                                                }
                                            }
                                            Key.DirectionUp -> {
                                                if (index >= cols) {
                                                    moveGridFocus(gridState, ::cardRequester, index - cols, cols)
                                                    true
                                                } else {
                                                    false
                                                }
                                            }
                                            else -> false
                                        }
                                    },
                                onClick = { onOpenEntry(entry) },
                                onManage = {
                                    managingIndex = index
                                    managingEntry = entry
                                },
                            )
                        }
                    }
                }
            }

            // Compact Apple TV Liquid Glass inline action sheet (zero focus loss, no 返回 button, keeps grid position on delete)
            val targetEntry = managingEntry
            if (targetEntry != null) {
                val continueFocus = remember { FocusRequester() }
                val deleteFocus = remember { FocusRequester() }
                LaunchedEffect(targetEntry) {
                    continueFocus.requestFocusFrameSynced(maxFrames = 5)
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(KinoComposeTokens.LiquidGlassScrim),
                    contentAlignment = Alignment.Center,
                ) {
                    val sheetShape = HISTORY_SHEET_SHAPE
                    Column(
                        modifier = Modifier
                            .widthIn(min = 280.dp, max = 324.dp)
                            .clip(sheetShape)
                            .background(KinoComposeTokens.LiquidGlassPanelBrush)
                            .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, sheetShape)
                            .padding(horizontal = 22.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            text = targetEntry.title.orEmpty().ifBlank { "观看记录" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val epText = targetEntry.episode.orEmpty().trim()
                        if (epText.isNotEmpty()) {
                            BasicText(
                                text = epText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = KinoComposeTokens.TextMutedCool,
                                    fontSize = 12.5.sp,
                                    textAlign = TextAlign.Center,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "继续观看",
                            primary = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .focusRequester(continueFocus)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                                        true
                                    } else {
                                        false
                                    }
                                },
                            onClick = {
                                managingEntry = null
                                onOpenEntry(targetEntry)
                            },
                        )
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "移除此记录",
                            danger = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .focusRequester(deleteFocus)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionDown) {
                                        true
                                    } else {
                                        false
                                    }
                                },
                            onClick = {
                                val delIdx = managingIndex
                                val delKey = targetEntry.key()
                                val delTitle = targetEntry.title?.trim().orEmpty()
                                val updated = liveEntries.filter { it.key() != delKey }
                                liveEntries = updated
                                managingEntry = null
                                focusCardAt(delIdx, updated.size)
                                a.removeWatchHistoryEntry(delKey) {
                                    a.notifyHistoryDeleted(delKey)
                                    val label = if (delTitle.isEmpty()) "该条" else "《$delTitle》"
                                    a.showToast("已移除${label}观看记录")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun HistoryPosterCard(
        a: KinoLibraryHost,
        model: HistoryCardUiModel,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
        onManage: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val soundHost = LocalContext.current as? KinoAppHost
        val onClickWithSound: () -> Unit = {
            TvFocusSound.onConfirmKey(soundHost)
            onClick()
        }
        val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
        val posterW = if (weakGpu) 200 else 280
        val posterH = if (weakGpu) 300 else 420
        val cardScaleState = animateFloatAsState(
            targetValue = if (focused) 1.045f else 1f,
            animationSpec = if (weakGpu) snap() else spring(dampingRatio = 0.78f, stiffness = 420f),
            label = "historyCardScale",
        )
        Column(
            modifier = modifier
                .zIndex(if (focused) 1f else 0f)
                .graphicsLayer {
                    val sc = cardScaleState.value
                    scaleX = sc
                    scaleY = sc
                }
                .clip(HISTORY_CARD_SHAPE)
                .background(if (focused) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow)
                .border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.SurfaceChipSelected,
                    shape = HISTORY_CARD_SHAPE,
                )
                .onFocusChanged {
                    val now = it.isFocused
                    if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                    focused = now
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.key == Key.Menu || ev.key == Key.Info) {
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
                            TvFocusSound.onConfirmKey(soundHost)
                            onManage()
                        }
                        true
                    } else {
                        false
                    }
                }
                .tvConfirmKey(onClick = onClickWithSound)
                .focusable()
                .clickable(onClick = onClickWithSound)
                .padding(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(HISTORY_POSTER_SHAPE)
                    .background(KinoComposeTokens.ContentSurfaceElevated),
            ) {
                KinoPosterImage(
                    activity = a,
                    url = model.posterUrl,
                    targetWidthPx = posterW,
                    targetHeightPx = posterH,
                    modifier = Modifier.fillMaxSize(),
                )
                if (model.progressRatio > 0.01f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(4.dp)
                            .background(KinoComposeTokens.ObsidianDeep.copy(alpha = 0.40f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(model.progressRatio)
                                .background(Color(0xFFEFF4FF)),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(7.dp))
            BasicText(
                text = model.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Spacer(modifier = Modifier.height(2.dp))
            BasicText(
                text = model.subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextSlateMuted,
                    fontSize = 12.sp,
                ),
            )
        }
    }

    @Composable
    private fun HistoryPillButton(
        text: String,
        modifier: Modifier = Modifier,
        selected: Boolean = false,
        danger: Boolean = false,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val soundHost = LocalContext.current as? KinoAppHost
        val onClickWithSound: () -> Unit = {
            TvFocusSound.onConfirmKey(soundHost)
            onClick()
        }
        val shape = HISTORY_PILL_SHAPE
        val bg = when {
            focused && danger -> Color(0xFFD84A4A)
            focused -> KinoComposeTokens.FocusFillPearl
            selected -> KinoComposeTokens.BorderBright
            danger -> Color(0x33D84A4A)
            else -> KinoComposeTokens.SurfaceChipSubtle
        }
        val fg = when {
            focused && danger -> KinoComposeTokens.TextPrimary
            focused -> KinoComposeTokens.TextOnFocus
            selected -> KinoComposeTokens.TextPrimary
            danger -> Color(0xFFFFB2B2)
            else -> KinoComposeTokens.IconTintDefault
        }
        Box(
            modifier = modifier
                .clip(shape)
                .background(bg)
                .border(
                    width = if (focused) 1.5.dp else 1.dp,
                    color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.SurfaceChipSelected,
                    shape = shape,
                )
                .onFocusChanged {
                    val now = it.isFocused
                    if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                    focused = now
                }
                .tvConfirmKey(onClick = onClickWithSound)
                .focusable()
                .clickable(onClick = onClickWithSound)
                .padding(horizontal = 16.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = text,
                style = TextStyle(
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}
