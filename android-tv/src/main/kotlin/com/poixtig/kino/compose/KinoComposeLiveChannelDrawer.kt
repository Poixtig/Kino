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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.LiveCatalog
import com.poixtig.kino.LiveEpgService
import com.poixtig.kino.LivePreferences
import com.poixtig.kino.core.KinoPlaybackHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvLiveChannelDrawer
import java.lang.ref.WeakReference
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * Pure Jetpack Compose translucent 3-column Live TV Channel Drawer replacing
 * [TvLiveChannelDrawer] View inflation on Android TV without interrupting live playback.
 */
private val LIVE_DRAWER_SCRIM = Color(0x4204060A)
private val LIVE_DRAWER_PANEL_SHAPE = RoundedCornerShape(26.dp)
private val LIVE_DRAWER_PANEL_BRUSH: Brush = Brush.horizontalGradient(
    listOf(
        Color(0xBD101216),
        Color(0xA8111419),
        Color(0x980D0F13),
    ),
)

internal object KinoComposeLiveChannelDrawer {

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

    fun show(a: KinoPlaybackHost): Dialog? {
        if (!a.isHostAlive() || a.activeLiveSession == null) return null
        dismissIfShowing()

        a.beginLiveDrawerOverlay()

        val session = a.activeLiveSession ?: return null
        a.refreshLiveSession(session)

        val dlg = com.poixtig.kino.TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply { diagName = "compose-live-drawer" }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val epgRefreshTick = mutableIntStateOf(0)
        val groupsRefreshTick = mutableIntStateOf(0)
        var focusToken: TvDialogFocusCoordinator.Token? = null

        a.ensureLiveEpgGuideAsync(session) {
            if (dlg.isShowing) {
                a.uiHandler.post { epgRefreshTick.intValue++ }
            }
        }

        val cv = KinoComposeHostBridge.createComposeView(a) {
            LiveChannelDrawerContent(
                activity = a,
                epgTick = epgRefreshTick.intValue,
                groupsTick = groupsRefreshTick.intValue,
                onSelectChannel = { ch ->
                    val src = a.activeLiveSession?.source
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    if (src != null && ch.streams.isNotEmpty()) {
                        a.playLiveChannel(src, ch, ch.streams[0])
                    }
                },
                onToggleFavorite = { ch ->
                    val nowFav = a.toggleLiveFavorite(ch)
                    a.activeLiveSession?.let { a.refreshLiveSession(it) }
                    groupsRefreshTick.intValue++
                    a.showToast(if (nowFav) "已收藏 ${ch.name}" else "已取消收藏 ${ch.name}")
                },
                onSwitchStream = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    a.chooseLiveStream()
                },
                onOpenQrReorder = { groupName ->
                    val groupChannels = a.activeLiveSession?.groups
                        ?.firstOrNull { it.name == groupName }
                        ?.channels
                        ?: emptyList()
                    a.showLiveOrderQrDialog(groupName, groupChannels) {
                        a.activeLiveSession?.let { a.refreshLiveSession(it) }
                        groupsRefreshTick.intValue++
                    }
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
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.window?.let { w ->
            w.decorView.tag = "tv-live-channel-drawer"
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
            a.endLiveDrawerOverlay()
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        activeDialogRef = WeakReference(dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }
}

@Composable
private fun LiveChannelDrawerContent(
    activity: KinoPlaybackHost,
    epgTick: Int,
    groupsTick: Int,
    onSelectChannel: (LiveCatalog.Channel) -> Unit,
    onToggleFavorite: (LiveCatalog.Channel) -> Unit,
    onSwitchStream: () -> Unit,
    onOpenQrReorder: (String) -> Unit,
    onClose: () -> Unit,
) {
    val session = activity.activeLiveSession
    val groups = remember(groupsTick, session) {
        session?.groups?.toList().orEmpty()
    }
    val favorites = remember(groupsTick) {
        activity.loadLiveFavorites()
    }
    val playingChannel = remember(groupsTick, session) {
        val s = session
        if (s != null && s.index in 0 until s.channels.size) s.channels[s.index] else null
    }
    val initialGroupIdx = remember(groups, playingChannel) {
        if (playingChannel == null) 0
        else groups.indexOfFirst { it.channels.contains(playingChannel) }.coerceAtLeast(0)
    }

    var activeGroupIdx by remember { mutableIntStateOf(initialGroupIdx) }
    val safeGroupIdx = activeGroupIdx.coerceIn(0, (groups.size - 1).coerceAtLeast(0))
    val activeGroup = groups.getOrNull(safeGroupIdx)
    val channels = activeGroup?.channels.orEmpty()

    var inspectedChannel by remember(safeGroupIdx, groupsTick) {
        mutableStateOf(
            if (playingChannel != null && channels.contains(playingChannel)) {
                playingChannel
            } else {
                channels.firstOrNull()
            },
        )
    }

    val channelListState = rememberLazyListState()
    val playingIdxInGroup = remember(channels, playingChannel) {
        if (playingChannel == null) 0 else channels.indexOf(playingChannel).coerceAtLeast(0)
    }
    val initialChannelFocus = remember(safeGroupIdx, playingIdxInGroup) { FocusRequester() }

    var anyChildFocused by remember { mutableStateOf(false) }
    KinoEnsureTvKeyboardModeOnWindowFocus()
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(safeGroupIdx, channels.size, windowFocused) {
        if (!windowFocused) return@LaunchedEffect
        if (channels.isNotEmpty()) {
            channelListState.kinoSnapToItem((playingIdxInGroup - 2).coerceAtLeast(0))
            initialChannelFocus.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                runCatching { initialChannelFocus.requestFocus(); true }.getOrDefault(false)
            }
            .background(LIVE_DRAWER_SCRIM)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            )
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.Back || ev.key == Key.Escape)
                ) {
                    onClose()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .padding(top = 18.dp, bottom = 18.dp, start = 18.dp)
                .fillMaxHeight()
                .width(740.dp)
                .clip(LIVE_DRAWER_PANEL_SHAPE)
                .background(LIVE_DRAWER_PANEL_BRUSH)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, LIVE_DRAWER_PANEL_SHAPE)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 18.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Column 1: Channel Groups Rail
            Column(
                modifier = Modifier.width(172.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText(
                    text = "直播频道",
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(
                        items = groups,
                        key = { gIdx, grp -> "${grp.name.orEmpty()}_$gIdx" },
                        contentType = { _, _ -> "live_group" },
                    ) { gIdx, grp ->
                        LiveGroupPill(
                            activity = activity,
                            name = grp.name.orEmpty(),
                            count = grp.channels.size,
                            selected = gIdx == safeGroupIdx,
                            isFavoriteGroup = grp.name == LivePreferences.FAVORITES_GROUP_NAME,
                            onSelect = { activeGroupIdx = gIdx },
                        )
                    }
                }
            }

            // Column 2: Channels List
            Column(
                modifier = Modifier.width(270.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText(
                    text = "${activeGroup?.name.orEmpty()} (${channels.size})",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = KinoComposeTokens.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                )
                LazyColumn(
                    state = channelListState,
                    modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(
                        items = channels,
                        key = { cIdx, ch -> "${ch.name.orEmpty()}_$cIdx" },
                        contentType = { _, _ -> "live_channel" },
                    ) { cIdx, ch ->
                        val isPlaying = ch === playingChannel
                        val isFav = LivePreferences.isFavorite(favorites, ch)
                        LiveChannelRow(
                            activity = activity,
                            indexLabel = if (cIdx < 9) "0${cIdx + 1}" else "${cIdx + 1}",
                            channelName = ch.name.orEmpty(),
                            streamCount = ch.streams.size,
                            isPlaying = isPlaying,
                            isFavorite = isFav,
                            focusRequester = if (cIdx == playingIdxInGroup) initialChannelFocus else null,
                            onFocused = { inspectedChannel = ch },
                            onClick = { onSelectChannel(ch) },
                        )
                    }
                }
            }

            // Column 3: EPG & Quick Actions
            LiveEpgDetailPane(
                activity = activity,
                channel = inspectedChannel,
                activeGroupName = activeGroup?.name.orEmpty(),
                epgTick = epgTick,
                groupsTick = groupsTick,
                onToggleFavorite = onToggleFavorite,
                onSwitchStream = onSwitchStream,
                onOpenQrReorder = onOpenQrReorder,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun LiveGroupPill(
    activity: KinoPlaybackHost,
    name: String,
    count: Int,
    selected: Boolean,
    isFavoriteGroup: Boolean,
    onSelect: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        selected -> KinoComposeTokens.SurfaceChipSelected
        else -> KinoComposeTokens.SurfaceChipRest
    }
    val txtColor = when {
        focused -> KinoComposeTokens.TextOnFocus
        isFavoriteGroup -> Color(0xFFFDE68A)
        selected -> KinoComposeTokens.TextPrimary
        else -> KinoComposeTokens.TextSecondary
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .onFocusChanged {
                val now = it.isFocused
                if (now && !focused) TvFocusSound.onComposeFocusMoved(activity)
                focused = now
                if (now && !selected) onSelect()
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(activity)
                onSelect()
            }
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                TvFocusSound.onConfirmKey(activity)
                onSelect()
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = txtColor,
                fontSize = 14.sp,
                fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Normal,
            ),
            modifier = Modifier.weight(1f),
        )
        BasicText(
            text = count.toString(),
            style = TextStyle(
                color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextMuted,
                fontSize = 12.sp,
            ),
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun LiveChannelRow(
    activity: KinoPlaybackHost,
    indexLabel: String,
    channelName: String,
    streamCount: Int,
    isPlaying: Boolean,
    isFavorite: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.02f else 1f,
        animationSpec = if (weakGpu) snap() else tween(100, easing = FastOutSlowInEasing),
        label = "liveChannelScale",
    )
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        isPlaying -> KinoComposeTokens.LiquidGlassButtonRest
        else -> KinoComposeTokens.SurfaceChipRest
    }
    val txtColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .graphicsLayer {
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
            }
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .onFocusChanged {
                val now = it.isFocused
                if (now && !focused) TvFocusSound.onComposeFocusMoved(activity)
                focused = now
                if (now) onFocused()
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = indexLabel,
            style = TextStyle(
                color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextMuted,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
        if (isPlaying) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (focused) KinoComposeTokens.SwitchDark else KinoComposeTokens.SwitchTrackOn),
            )
        }
        BasicText(
            text = channelName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = txtColor,
                fontSize = 14.5.sp,
                fontWeight = if (isPlaying || focused) FontWeight.SemiBold else FontWeight.Normal,
            ),
            modifier = Modifier.weight(1f),
        )
        if (isFavorite) {
            BasicText(
                text = "★",
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.StatusWarningAmberDark else KinoComposeTokens.StatusWarningAmber,
                    fontSize = 13.sp,
                ),
            )
        }
        if (streamCount > 1) {
            BasicText(
                text = "${streamCount}源",
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextMuted,
                    fontSize = 12.sp,
                ),
            )
        }
    }
}

@Composable
private fun LiveEpgDetailPane(
    activity: KinoPlaybackHost,
    channel: LiveCatalog.Channel?,
    activeGroupName: String,
    epgTick: Int,
    groupsTick: Int,
    onToggleFavorite: (LiveCatalog.Channel) -> Unit,
    onSwitchStream: () -> Unit,
    onOpenQrReorder: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val guide = activity.activeLiveSession?.epgGuide
    val nowMs = remember(epgTick, channel) { System.currentTimeMillis() }
    val nowProg: LiveEpgService.Program? = remember(guide, channel, epgTick) {
        if (guide == null || channel == null) null
        else guide.currentProgram(channel.id, channel.options["tvg-name"], channel.name, nowMs)
    }
    val nextProg: LiveEpgService.Program? = remember(guide, channel, epgTick) {
        if (guide == null || channel == null) null
        else guide.upcomingPrograms(channel.id, channel.options["tvg-name"], channel.name, nowMs, 1).firstOrNull()
    }
    val isFav = remember(channel, groupsTick) {
        channel != null && LivePreferences.isFavorite(activity.loadLiveFavorites(), channel)
    }
    val progress = remember(nowProg, nowMs) {
        if (nowProg != null && nowProg.stopMs > nowProg.startMs) {
            ((nowMs - nowProg.startMs).toFloat() / (nowProg.stopMs - nowProg.startMs).toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(KinoComposeTokens.SurfaceChipRest)
            .border(1.dp, KinoComposeTokens.ContentSeparator, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            text = channel?.name.orEmpty().ifEmpty { "选择频道" },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = KinoComposeTokens.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        BasicText(
            text = if (channel != null) "共 ${channel.streams.size} 条可用线路" else "暂无频道",
            style = TextStyle(color = KinoComposeTokens.TextMuted, fontSize = 12.sp),
        )

        Spacer(modifier = Modifier.height(4.dp))
        BasicText(
            text = "正在播出",
            style = TextStyle(color = KinoComposeTokens.TextIce, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
        )
        BasicText(
            text = nowProg?.title?.ifEmpty { "暂无节目单信息" } ?: "暂无节目单信息",
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 14.sp),
        )
        if (nowProg != null) {
            BasicText(
                text = nowProg.timeRangeLabel(),
                style = TextStyle(color = KinoComposeTokens.TextMuted, fontSize = 12.sp),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(KinoComposeTokens.SurfaceChipSelected),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(KinoComposeTokens.SwitchTrackOn),
                )
            }
        }

        if (nextProg != null) {
            Spacer(modifier = Modifier.height(2.dp))
            BasicText(
                text = "稍后播出 · ${nextProg.timeRangeLabel()}",
                style = TextStyle(color = KinoComposeTokens.TextMuted, fontSize = 12.sp),
            )
            BasicText(
                text = nextProg.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 13.sp),
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (channel != null) {
                TvComposeFilterChip(
                    label = if (isFav) "★ 取消收藏" else "☆ 收藏频道",
                    selected = isFav,
                    onClick = { onToggleFavorite(channel) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            TvComposeFilterChip(
                label = "切换直播源线路",
                selected = false,
                onClick = onSwitchStream,
                modifier = Modifier.fillMaxWidth(),
            )
            TvComposeFilterChip(
                label = "手机扫码排台",
                selected = false,
                onClick = { onOpenQrReorder(activeGroupName) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
