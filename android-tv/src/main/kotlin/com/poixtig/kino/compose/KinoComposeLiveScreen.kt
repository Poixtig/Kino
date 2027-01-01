// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import java.util.Locale
import androidx.compose.runtime.Immutable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import android.view.View
import android.widget.FrameLayout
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.LiveCatalog
import com.poixtig.kino.core.KinoAppHost
import androidx.compose.ui.focus.focusRestorer

@Immutable
internal data class ComposeLiveSourceTab(
    val index: Int,
    val name: String,
    val selected: Boolean,
)

@Immutable
internal data class ComposeLiveGroupTab(
    val index: Int,
    val name: String,
    val channelCount: Int,
    val selected: Boolean,
)

@Immutable
internal data class ComposeLiveChannelItem(
    val index: Int,
    val channel: LiveCatalog.Channel,
    val numberLabel: String,
    val name: String,
    val streamCount: Int,
)

@Immutable
internal data class KinoComposeLiveUiState(
    val statusText: String = "",
    val sources: List<ComposeLiveSourceTab> = emptyList(),
    val groups: List<ComposeLiveGroupTab> = emptyList(),
    val activeGroupIndex: Int = 0,
    val channels: List<ComposeLiveChannelItem> = emptyList(),
    val loading: Boolean = false,
    val emptySources: Boolean = false,
)

internal class KinoComposeLiveActions(
    val onSelectSource: (Int) -> Unit,
    val onSelectGroup: (Int) -> Unit,
    val onPlayChannel: (LiveCatalog.Channel, Int) -> Unit,
    val onSearch: () -> Unit,
    val onRefresh: () -> Unit,
    val onManageGroups: () -> Unit,
    val onBack: () -> Unit,
)

/**
 * Full Jetpack Compose Android TV Live TV screen.
 * Two-pane obsidian layout with focus-restoring group rail, source strip, and
 * 3-column spring-physics channel grid with tabular channel indices.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeLiveScreen(
    state: KinoComposeLiveUiState,
    actions: KinoComposeLiveActions,
) {
    val firstChannelRequester = remember { FocusRequester() }
    val firstGroupRequester = remember { FocusRequester() }
    val backRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var initialFocused by remember { mutableStateOf(false) }
    var anyChildFocused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused

    LaunchedEffect(windowFocused, state.channels.isNotEmpty(), state.groups.isNotEmpty(), state.emptySources) {
        if (!windowFocused || initialFocused || anyChildFocused) return@LaunchedEffect
        val target = when {
            state.channels.isNotEmpty() -> firstChannelRequester
            state.groups.isNotEmpty() -> firstGroupRequester
            state.emptySources -> backRequester
            else -> null
        }
        if (target != null && target.requestFocusFrameSynced(maxFrames = 6)) {
            initialFocused = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                val target = when {
                    state.channels.isNotEmpty() -> firstChannelRequester
                    state.groups.isNotEmpty() -> firstGroupRequester
                    else -> backRequester
                }
                runCatching { target.requestFocus() }
                    .onFailure { runCatching { backRequester.requestFocus() } }
            }
            .padding(horizontal = 44.dp, vertical = 24.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    actions.onBack()
                    true
                } else {
                    false
                }
            },
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(
                text = "电视直播",
                style = TextStyle(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = KinoComposeTokens.TextPrimary,
                ),
            )
            if (state.statusText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(KinoComposeTokens.GlassLow)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    BasicText(
                        text = state.statusText,
                        style = KinoComposeTokens.TabularCaption,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (!state.emptySources) {
                TvObsidianFocusSurface(
                    onClick = actions.onSearch,
                    cornerRadius = 999.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = "搜索频道",
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
                TvObsidianFocusSurface(
                    onClick = actions.onManageGroups,
                    cornerRadius = 999.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = "分组管理",
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
                TvObsidianFocusSurface(
                    onClick = actions.onRefresh,
                    cornerRadius = 999.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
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
            }

            TvObsidianFocusSurface(
                onClick = actions.onBack,
                focusRequester = backRequester,
                cornerRadius = 999.dp,
                restColor = KinoComposeTokens.GlassLow,
                restStroke = KinoComposeTokens.StrokeHairline,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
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

        // Source Tabs (if multiple live sources)
        if (state.sources.size > 1) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRestorer(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = state.sources,
                    key = { idx, s -> "live-src:${s.index}:$idx" },
                    contentType = { _, _ -> "live-source-chip" },
                ) { _, src ->
                    TvComposeFilterChip(
                        label = src.name,
                        selected = src.selected,
                        onClick = { actions.onSelectSource(src.index) },
                    )
                }
            }
        }

        if (state.emptySources) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.GlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicText(
                        text = "尚未配置直播源",
                        style = TextStyle(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                    )
                    BasicText(
                        text = "请先在订阅配置中添加包含直播源的地址或本地 M3U/TXT 列表。",
                        style = TextStyle(
                            fontSize = 13.5.sp,
                            color = KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
            }
        } else {
            // Two-Pane Split: Left Group Rail + Right 3-Column Channel Grid
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                // Left Group Rail
                LazyColumn(
                    modifier = Modifier
                        .width(216.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(20.dp))
                        .background(KinoComposeTokens.PanelBrush)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp))
                        .padding(12.dp)
                        .focusRestorer(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = state.groups,
                        key = { idx, g -> "live-grp:${g.name}:$idx" },
                        contentType = { _, _ -> "live-group-row" },
                    ) { idx, grp ->
                        TvObsidianFocusSurface(
                            onClick = { actions.onSelectGroup(grp.index) },
                            focusRequester = if (idx == 0) firstGroupRequester else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged {
                                    if (it.hasFocus && !grp.selected) {
                                        actions.onSelectGroup(grp.index)
                                    }
                                },
                            cornerRadius = 12.dp,
                            restColor = if (grp.selected) KinoComposeTokens.GlassHigh else Color.Transparent,
                            restStroke = if (grp.selected) KinoComposeTokens.StrokeSpecular else Color.Transparent,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) { focused ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                BasicText(
                                    text = grp.name.ifBlank { "默认分组" },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 14.sp,
                                        fontWeight = if (grp.selected || focused) FontWeight.Bold else FontWeight.Medium,
                                        color = when {
                                            focused -> KinoComposeTokens.TextOnFocus
                                            grp.selected -> KinoComposeTokens.TextPrimary
                                            else -> KinoComposeTokens.TextSecondary
                                        },
                                    ),
                                    modifier = Modifier.weight(1f),
                                )
                                BasicText(
                                    text = "${grp.channelCount}",
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (focused) KinoComposeTokens.ScrimDark else KinoComposeTokens.TextMuted,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                    }
                }

                // Right Channel Grid
                if (state.loading && state.channels.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(20.dp))
                            .background(KinoComposeTokens.GlassLow)
                            .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            text = "正在读取直播频道列表…",
                            style = TextStyle(
                                fontSize = 15.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        state = gridState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .focusRestorer(),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        itemsIndexed(
                            items = state.channels,
                            key = { idx, c -> "ch:${c.channel.name}:$idx" },
                            contentType = { _, _ -> "live-channel-card" },
                        ) { idx, item ->
                            TvObsidianFocusSurface(
                                onClick = { actions.onPlayChannel(item.channel, item.index) },
                                focusRequester = if (idx == 0) firstChannelRequester else null,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(78.dp),
                                cornerRadius = 14.dp,
                                restColor = KinoComposeTokens.GlassLow,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                focusScale = 1.04f,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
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
                                            text = item.numberLabel,
                                            style = TextStyle(
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (focused) KinoComposeTokens.ScrimDark else KinoComposeTokens.TextMuted,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        )
                                        if (item.streamCount > 1) {
                                            BasicText(
                                                text = "${item.streamCount} 线路",
                                                style = TextStyle(
                                                    fontSize = 12.sp,
                                                    color = if (focused) KinoComposeTokens.ScrimDark else KinoComposeTokens.TextMuted,
                                                    fontFeatureSettings = "tnum",
                                                ),
                                            )
                                        }
                                    }
                                    BasicText(
                                        text = item.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = TextStyle(
                                            fontSize = 15.sp,
                                            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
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
}

/**
 * Mounts and updates [KinoComposeLiveScreen] inside [KinoAppHost.hostRootView] for [com.poixtig.kino.TvLiveScreen].
 */
internal class KinoComposeLiveBridge(
    private val activity: KinoAppHost,
    private val actions: KinoComposeLiveActions,
) {
    private val state: MutableState<KinoComposeLiveUiState> = mutableStateOf(KinoComposeLiveUiState())
    private var composeView: ComposeView? = null

    fun mountIfTv(legacyShell: View? = null) {
        val root = activity.hostRootView ?: return
        if (composeView != null && composeView?.parent === root) return
        val cv = KinoComposeHostBridge.createComposeView(activity.asActivity()) {
            KinoComposeLiveScreen(state = state.value, actions = actions)
        }
        cv.tag = "v17-live-compose"
        root.addView(cv, FrameLayout.LayoutParams(-1, -1))
        legacyShell?.visibility = View.GONE
        composeView = cv
    }

    fun update(
        sources: List<LiveCatalog.Source>,
        activeSourceIdx: Int,
        groups: List<LiveCatalog.Group>,
        activeGroupIdx: Int,
        loading: Boolean,
        statusText: String,
    ) {
        if (composeView == null) return
        val srcTabs = sources.mapIndexed { idx, s ->
            ComposeLiveSourceTab(
                index = idx,
                name = s.name.ifBlank { "直播源 ${idx + 1}" },
                selected = idx == activeSourceIdx,
            )
        }
        val grpTabs = groups.mapIndexed { idx, g ->
            ComposeLiveGroupTab(
                index = idx,
                name = g.name.orEmpty().ifBlank { "默认分组" },
                channelCount = g.channels.size,
                selected = idx == activeGroupIdx,
            )
        }
        val activeGroup = groups.getOrNull(activeGroupIdx)
        val chItems = activeGroup?.channels?.mapIndexed { idx, ch ->
            ComposeLiveChannelItem(
                index = idx,
                channel = ch,
                numberLabel = String.format(Locale.ROOT, "%03d", idx + 1),
                name = ch.name.ifBlank { "频道 ${idx + 1}" },
                streamCount = ch.streams.size,
            )
        } ?: emptyList()

        state.value = KinoComposeLiveUiState(
            statusText = statusText,
            sources = srcTabs,
            groups = grpTabs,
            activeGroupIndex = activeGroupIdx,
            channels = chItems,
            loading = loading,
            emptySources = sources.isEmpty(),
        )
    }
}
