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
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.MotionTokens
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvGlassTier
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.core.KinoAppHost
import java.lang.ref.WeakReference

private const val EPISODE_GROUP_PAGE_SIZE = 24

private val PLAYBACK_DRAWER_SCRIM = Color(0x6B04060A)
private val PLAYBACK_DRAWER_PANEL_BRUSH: Brush = Brush.horizontalGradient(
    listOf(
        Color(0xD40D0F14),
        Color(0xEA11141B),
        Color(0xF613161E),
    ),
)

@Immutable
internal data class PlaybackDrawerEpisodeItem(
    val index: Int,
    val label: String,
    val isCurrent: Boolean,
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
 * Keeps >60% of the playing video unobstructed and allows 1-click tab switching between
 * episodes and playback lines without leaving the player.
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

        val cv = KinoComposeHostBridge.createComposeView(host.asActivity()) {
            PlaybackSideDrawerContent(
                host = host,
                title = title,
                activeLineName = activeLineName,
                episodes = episodes,
                lines = lines,
                initialTab = if (initialTab == 1 && lines.size > 1) 1 else 0,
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
        focusToken = TvDialogFocusCoordinator.acquire(host.asActivity(), dlg)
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

    val epListState = rememberLazyListState()
    val lineListState = rememberLazyListState()
    val activeItemRequester = remember { FocusRequester() }
    val tabEpisodeRequester = remember { FocusRequester() }
    val tabLineRequester = remember { FocusRequester() }
    var anyChildFocused by remember { mutableStateOf(false) }
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused

    LaunchedEffect(isWindowFocused, activeTab, activeGroup) {
        if (!isWindowFocused) return@LaunchedEffect
        if (activeTab == 0) {
            val localIdx = visibleEpisodes.indexOfFirst { it.isCurrent }.coerceAtLeast(0)
            if (visibleEpisodes.isNotEmpty()) {
                epListState.scrollToItem(localIdx)
            }
        } else if (lines.isNotEmpty()) {
            lineListState.scrollToItem(currentLinePos)
        }
        activeItemRequester.requestFocusFrameSynced(maxFrames = 4)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                activeItemRequester.requestFocus()
            }
            .background(PLAYBACK_DRAWER_SCRIM)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            )
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Back || ev.key == Key.Escape)) {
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
                .fillMaxHeight()
                .width(440.dp)
                .background(PLAYBACK_DRAWER_PANEL_BRUSH)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RectangleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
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
                        .fillMaxWidth()
                        .focusRestorer(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    itemsIndexed(
                        items = visibleEpisodes,
                        key = { _, item -> "ep_${item.index}" },
                        contentType = { _, _ -> "drawer-ep-row" },
                    ) { localIdx, item ->
                        DrawerRowItem(
                            title = item.label.ifBlank { "第 ${item.index + 1} 集" },
                            badge = if (item.isCurrent) "正在播放" else null,
                            isCurrent = item.isCurrent,
                            requester = if (localIdx == targetFocusLocal) activeItemRequester else null,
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
                        .fillMaxWidth()
                        .focusRestorer(),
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
            .clip(RoundedCornerShape(KinoComposeTokens.RadiusControl))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(KinoComposeTokens.RadiusControl))
            .onFocusChanged { st ->
                val now = st.isFocused
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
            }
            .focusable()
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
                val now = st.isFocused
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
            }
            .focusable()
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
        isCurrent -> KinoComposeTokens.BorderElevated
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
            .clip(RoundedCornerShape(KinoComposeTokens.RadiusControl))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, borderColor, RoundedCornerShape(KinoComposeTokens.RadiusControl))
            .onFocusChanged { st ->
                val now = st.isFocused
                if (now && !focused) TvFocusSound.onComposeFocusMoved(host)
                focused = now
            }
            .focusable()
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
