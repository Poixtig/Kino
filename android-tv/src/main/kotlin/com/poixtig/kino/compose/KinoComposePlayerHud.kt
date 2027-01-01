// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import java.util.Locale
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.AppLog
import com.poixtig.kino.core.KinoAppHost
import androidx.compose.ui.focus.focusRestorer

@Immutable
internal data class KinoComposePlayerToolbarItem(
    val key: String,
    val label: String,
    val active: Boolean = false,
)

internal const val HUD_ZONE_TIMELINE = 0
internal const val HUD_ZONE_TOOLBAR = 1
internal const val HUD_ZONE_ERROR = 2

@Immutable
internal data class KinoComposePlayerChromeState(
    val controlsVisible: Boolean = false,
    val progressOnlyMode: Boolean = false,
    val dialogOpen: Boolean = false,
    val miniMode: Boolean = false,
    val isPlaying: Boolean = false,
    val isPrepared: Boolean = false,
    val isLive: Boolean = false,
    val title: String = "",
    val clearLogoUrl: String = "",
    val episodeTag: String = "",
    val siteLineCaption: String = "",
    val resolutionLabel: String = "",
    val badges: List<String> = emptyList(),
    val wallClock: String = "",
    val showTopRightHud: Boolean = false,
    val topRightProgressText: String = "",
    val sleepHudLabel: String = "",
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val bufferedMs: Int = 0,
    val elapsedText: String = "00:00",
    val totalText: String = "--:--",
    val remainingText: String = "",
    val endsAtText: String = "",
    val showSlimProgress: Boolean = false,
    val showMinimalPause: Boolean = false,
    val showSpinner: Boolean = false,
    val spinnerCompactCorner: Boolean = false,
    val loadingHeadline: String = "",
    val loadingSubtitle: String = "",
    val loadingSpeedText: String = "",
    val showError: Boolean = false,
    val errorTitle: String = "",
    val errorDetail: String = "",
    val hasAltLines: Boolean = false,
    val showLogQr: Boolean = true,
    val recommendedErrorAction: String = "retry",
    val toolbarItems: List<KinoComposePlayerToolbarItem> = emptyList(),
    val focusRequestToken: Int = 0,
    val focusTarget: String = "",
    val activeZone: Int = HUD_ZONE_TOOLBAR,
    val activeToolbarIndex: Int = 0,
    val activeErrorIndex: Int = 0,
    val exitBackPromptVisible: Boolean = false,
)

@Immutable
internal data class KinoComposePlayerProgressState(
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val bufferedMs: Int = 0,
    val elapsedText: String = "00:00",
    val totalText: String = "--:--",
    val remainingText: String = "",
    val endsAtText: String = "",
    val topRightProgressText: String = "",
    val seekOverlayText: String = "",
)

@Immutable
internal class KinoComposePlayerChromeCallbacks(
    val onTogglePlayPause: () -> Unit = {},
    val onSeekStep: (Int) -> Unit = {},
    val onToolbarAction: (String) -> Unit = {},
    val onErrorRetry: () -> Unit = {},
    val onErrorSwitchLine: () -> Unit = {},
    val onErrorDecoder: () -> Unit = {},
    val onErrorLogQr: () -> Unit = {},
    val onUserInteraction: () -> Unit = {},
)

@Immutable
internal data class KinoComposePlayerTelemetryState(
    val visible: Boolean = false,
    val bitrateMbps: Float = 0f,
    val bitrateHistory: List<Float> = emptyList(),
    val resolutionLabel: String = "",
    val fpsLabel: String = "",
    val bufferLabel: String = "",
    val drawerVisible: Boolean = false,
    val subtitleSizeSp: Int = 36,
    val subtitleBottomPct: Int = 42,
    val subtitleStyleLabel: String = "描边",
)

@Immutable
internal class KinoComposePlayerHudActions(
    val onAdjustSubtitleSize: (Int) -> Unit,
    val onAdjustSubtitleBottom: (Int) -> Unit,
    val onCycleSubtitleStyle: () -> Unit,
    val onCloseDrawer: () -> Unit,
)

/**
 * Pure single-track Jetpack Compose PlayerChrome & Telemetry HUD overlay sitting cleanly above
 * the native hardware SurfaceView/TextureView so 4K HDR / ISO playback remains zero-drop.
 */
private val HUD_TOP_SCRIM_BRUSH = Brush.verticalGradient(
    listOf(KinoComposeTokens.ObsidianDeep.copy(alpha = 0.76f), KinoComposeTokens.ObsidianDeep.copy(alpha = 0.29f), Color.Transparent),
)

private val HUD_BITRATE_FILL_BRUSH = Brush.verticalGradient(
    listOf(KinoComposeTokens.BorderStrong, Color.Transparent),
)

private val HUD_BOTTOM_SCRIM_BRUSH = Brush.verticalGradient(
    listOf(Color.Transparent, KinoComposeTokens.ObsidianDeep.copy(alpha = 0.21f), KinoComposeTokens.BgCanvas.copy(alpha = 0.66f), KinoComposeTokens.BgCanvas.copy(alpha = 0.92f)),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KinoComposePlayerHudOverlay(
    activity: KinoAppHost,
    telemetryStateFlow: StateFlow<KinoComposePlayerTelemetryState>,
    progressStateFlow: StateFlow<KinoComposePlayerProgressState>,
    chrome: KinoComposePlayerChromeState,
    actions: KinoComposePlayerHudActions,
    chromeCallbacks: KinoComposePlayerChromeCallbacks,
) {
    val timelineFocusRequester = remember { FocusRequester() }
    val primaryToolbarFocusRequester = remember { FocusRequester() }
    val errorRetryFocusRequester = remember { FocusRequester() }
    val errorSwitchLineFocusRequester = remember { FocusRequester() }
    val errorDecoderFocusRequester = remember { FocusRequester() }
    val toolbarListState = rememberLazyListState()

    LaunchedEffect(chrome.activeZone, chrome.activeToolbarIndex, chrome.toolbarItems.size, chrome.controlsVisible) {
        if (chrome.controlsVisible &&
            !chrome.progressOnlyMode &&
            chrome.activeZone == HUD_ZONE_TOOLBAR &&
            chrome.activeToolbarIndex in chrome.toolbarItems.indices
        ) {
            val idx = chrome.activeToolbarIndex
            val visible = toolbarListState.layoutInfo.visibleItemsInfo
            val comfortablyVisible = visible.any {
                it.index == idx &&
                    it.offset >= 0 &&
                    it.offset + it.size <= toolbarListState.layoutInfo.viewportEndOffset
            }
            if (!comfortablyVisible) {
                toolbarListState.kinoScrollToItem((idx - 1).coerceAtLeast(0))
            }
        }
    }

    LaunchedEffect(chrome.focusRequestToken, chrome.controlsVisible, chrome.showError, chrome.progressOnlyMode) {
        if (chrome.miniMode) return@LaunchedEffect
        if (chrome.showError) {
            val target = when (chrome.recommendedErrorAction) {
                "switch_line" -> if (chrome.hasAltLines) errorSwitchLineFocusRequester else errorRetryFocusRequester
                "decoder" -> errorDecoderFocusRequester
                else -> errorRetryFocusRequester
            }
            try {
                target.requestFocus()
            } catch (_: Throwable) {
            }
        } else if (chrome.controlsVisible && !chrome.progressOnlyMode) {
            when (chrome.focusTarget) {
                "primary_action" -> {
                    try {
                        primaryToolbarFocusRequester.requestFocus()
                    } catch (_: Throwable) {
                    }
                }
                "timeline" -> {
                    try {
                        timelineFocusRequester.requestFocus()
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. Cinema Multi-Stop Top/Bottom Scrims (hidden when submenu dialog is open)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.controlsVisible && !chrome.progressOnlyMode && !chrome.dialogOpen,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(196.dp)
                        .align(Alignment.TopCenter)
                        .background(HUD_TOP_SCRIM_BRUSH),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(288.dp)
                        .align(Alignment.BottomCenter)
                        .background(HUD_BOTTOM_SCRIM_BRUSH),
                )
            }
        }

        // 2. Top-Right Persistent Frameless Mini HUD (when controls are hidden)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.showTopRightHud && !chrome.controlsVisible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 20.dp, end = 28.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (chrome.sleepHudLabel.isNotBlank()) {
                    BasicText(
                        text = chrome.sleepHudLabel,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = KinoComposeTokens.FocusRimWhite.copy(alpha = 0.84f),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
                ComposeTopRightProgressLeaf(progressStateFlow = progressStateFlow)
                if (chrome.wallClock.isNotBlank()) {
                    BasicText(
                        text = chrome.wallClock,
                        style = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.FocusRimWhite.copy(alpha = 0.98f),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        // 3. Editorial Top Cinema Header (Left: ClearLogo + Episode & Official Spec Badges | Right: Minimalist Wall Clock)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.controlsVisible && !chrome.progressOnlyMode && !chrome.dialogOpen,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(130)),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 52.dp, vertical = 30.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    KinoClearLogoTitle(
                        activity = activity,
                        logoUrl = chrome.clearLogoUrl,
                        fallbackTitle = chrome.title.ifBlank { "正在播放" },
                        compact = false,
                        maxLogoHeight = 46.dp,
                        maxLogoWidth = 300.dp,
                        modifier = Modifier.widthIn(max = 460.dp),
                    )
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (chrome.wallClock.isNotBlank()) {
                        BasicText(
                            text = chrome.wallClock,
                            style = TextStyle(
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Medium,
                                color = KinoComposeTokens.SurfacePureHighlight,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                    if (chrome.sleepHudLabel.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(KinoComposeTokens.BorderHairlineStrong)
                                .padding(horizontal = 10.dp, vertical = 3.dp),
                        ) {
                            BasicText(
                                text = chrome.sleepHudLabel,
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = KinoComposeTokens.SurfacePearlBright.copy(alpha = 0.88f),
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                    }
                }
            }
        }

        // 4. Apple TV+ / Infuse 8 Cinema Bottom Dock: Expanding Seekbar + Floating Obsidian Liquid-Glass Pill Bar
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.controlsVisible && !chrome.showError && !chrome.dialogOpen,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(120)),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 52.dp, vertical = 26.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Row 1: Episode/Line (top-left) & Spec Badges (top-right) hugging directly above the Seekbar
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (!chrome.progressOnlyMode) {
                        val epMeta = chrome.episodeTag.ifBlank { "" }
                        val hasLeftMeta = epMeta.isNotBlank()
                        val hasRightBadges = chrome.badges.isNotEmpty() || chrome.resolutionLabel.isNotBlank()
                        if (hasLeftMeta || hasRightBadges) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 18.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (epMeta.isNotBlank()) {
                                        BasicText(
                                            text = epMeta,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = TextStyle(
                                                fontSize = 14.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = KinoComposeTokens.SurfacePureHighlight,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        )
                                    }
                                }

                                if (chrome.badges.isNotEmpty()) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        chrome.badges.take(5).forEach { badgeToken ->
                                            KinoComposeOfficialSpecBadge(
                                                activity = activity,
                                                token = badgeToken,
                                                heightDp = 18.dp,
                                            )
                                        }
                                    }
                                } else if (chrome.resolutionLabel.isNotBlank()) {
                                    BasicText(
                                        text = chrome.resolutionLabel,
                                        style = TextStyle(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = KinoComposeTokens.TextIce.copy(alpha = 0.77f),
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    ComposePlayerTimelineRow(
                        chrome = chrome,
                        progressStateFlow = progressStateFlow,
                        timelineFocusRequester = timelineFocusRequester,
                        forceFocused = !chrome.progressOnlyMode && chrome.activeZone == HUD_ZONE_TIMELINE,
                        onTogglePlayPause = chromeCallbacks.onTogglePlayPause,
                        onSeekStep = chromeCallbacks.onSeekStep,
                        onUserInteraction = chromeCallbacks.onUserInteraction,
                    )
                }

                // Row 2: Floating Obsidian Liquid-Glass Pill Dock (Icon + Crisp Short Chinese Label)
                if (!chrome.progressOnlyMode && chrome.toolbarItems.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                            .background(Color(0xBA0B0F17))
                            .border(0.8.dp, KinoComposeTokens.SurfaceChipHover, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        LazyRow(
                            state = toolbarListState,
                            modifier = Modifier.focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            contentPadding = PaddingValues(horizontal = 2.dp),
                        ) {
                            itemsIndexed(
                                items = chrome.toolbarItems,
                                key = { _, item -> item.key },
                                contentType = { _, _ -> "hud-toolbar-btn" },
                            ) { idx, item ->
                                val isActiveBtn = chrome.activeZone == HUD_ZONE_TOOLBAR && idx == chrome.activeToolbarIndex
                                val isPrimaryAnchor = item.key == "play-pause"
                                TvObsidianFocusSurface(
                                    onClick = {
                                        chromeCallbacks.onUserInteraction()
                                        chromeCallbacks.onToolbarAction(item.key)
                                    },
                                    modifier = Modifier.height(40.dp),
                                    deterministicFocus = isActiveBtn,
                                    invertOnFocus = true,
                                    cornerRadius = 999.dp,
                                    restColor = when {
                                        item.active && !isPrimaryAnchor -> KinoComposeTokens.BorderSubtle
                                        isPrimaryAnchor -> KinoComposeTokens.FocusRimWhite.copy(alpha = 0.11f)
                                        else -> Color.Transparent
                                    },
                                    restStroke = Color.Transparent,
                                    focusScale = 1.04f,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                    contentAlignment = Alignment.Center,
                                    onFocused = chromeCallbacks.onUserInteraction,
                                ) { focused ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        ComposePlayerToolbarVectorIcon(
                                            key = item.key,
                                            isPlaying = chrome.isPlaying,
                                            tint = if (focused) KinoComposeTokens.ObsidianDeep else KinoComposeTokens.SurfacePearlSoft,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        BasicText(
                                            text = item.label,
                                            maxLines = 1,
                                            style = TextStyle(
                                                fontSize = 13.sp,
                                                fontWeight = if (focused || isPrimaryAnchor || item.active) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (focused) KinoComposeTokens.ObsidianDeep else KinoComposeTokens.SurfacePearlBright.copy(alpha = 0.91f),
                                                fontFeatureSettings = "tnum",
                                            ),
                                        )
                                        if (item.active && !isPrimaryAnchor) {
                                            Box(
                                                modifier = Modifier
                                                    .size(4.5.dp)
                                                    .clip(CircleShape)
                                                    .background(if (focused) KinoComposeTokens.ObsidianDeep else KinoComposeTokens.TextIce),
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

        // 4b. High-Contrast Double-Back Exit Playback Confirmation Capsule
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.exitBackPromptVisible && !chrome.controlsVisible,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 68.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xF0121620))
                    .border(1.8.dp, KinoComposeTokens.TextWhite80, RoundedCornerShape(999.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(KinoComposeTokens.FocusFillPearl),
                )
                BasicText(
                    text = "再按一次「返回」退出播放",
                    style = TextStyle(
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = KinoComposeTokens.TextPrimary,
                    ),
                )
            }
        }

        // 5. Minimal Pause Badge (centered cinema-style pill when paused with controls hidden)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.showMinimalPause && !chrome.controlsVisible && !chrome.showSpinner && !chrome.showError,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xC80D1118))
                    .border(1.dp, KinoComposeTokens.SurfaceChipActive, RoundedCornerShape(999.dp))
                    .padding(horizontal = 20.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(
                        modifier = Modifier
                            .width(3.5.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(KinoComposeTokens.FocusFillPearl),
                    )
                    Box(
                        modifier = Modifier
                            .width(3.5.dp)
                            .height(14.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(KinoComposeTokens.FocusFillPearl),
                    )
                }
                BasicText(
                    text = "已暂停",
                    style = TextStyle(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KinoComposeTokens.SurfacePureHighlight,
                    ),
                )
            }
        }

        // 6. Slim Bottom Progress Bar (isolated leaf — zero root HUD recomposition on tick)
        if (!chrome.miniMode && chrome.showSlimProgress && !chrome.controlsVisible) {
            ComposeSlimProgressLeaf(
                progressStateFlow = progressStateFlow,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }

        // 7. Unified Loading / Buffering Pill (single mutually-exclusive phase):
        //    - INITIAL_LOADING (pre-first-frame): centered 2-line obsidian card (matches PlaybackLoading 1:1)
        //    - REBUFFERING (mid-playback / seek): compact top-right obsidian glass pill below clock
        //    Lock placement during exit fadeOut so a dismissing top-right pill never teleports to center.
        val spinnerVisible = !chrome.miniMode && chrome.showSpinner && !chrome.showError
        var lockedCompactCorner by remember { mutableStateOf(chrome.spinnerCompactCorner) }
        if (spinnerVisible) {
            lockedCompactCorner = chrome.spinnerCompactCorner
        }
        val effectiveCompactCorner = if (spinnerVisible) chrome.spinnerCompactCorner else lockedCompactCorner
        val cornerHasTopHud = chrome.controlsVisible ||
            (chrome.showTopRightHud && (chrome.wallClock.isNotBlank() || chrome.sleepHudLabel.isNotBlank()))
        val spinnerModifier = if (effectiveCompactCorner) {
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = if (cornerHasTopHud) 56.dp else 20.dp, end = 28.dp)
        } else {
            Modifier.align(Alignment.Center)
        }
        AnimatedVisibility(
            visible = spinnerVisible,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(150)),
            modifier = spinnerModifier,
        ) {
            ComposePlayerLoadingCard(
                compactCorner = effectiveCompactCorner,
                headline = chrome.loadingHeadline,
                subtitle = chrome.loadingSubtitle,
                speedText = chrome.loadingSpeedText,
            )
        }

        // 8. Terminal Error Card (centered obsidian glass card with DPAD focusable recovery buttons)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.showError,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 380.dp, max = 560.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.LiquidGlassPanelBrush)
                    .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(20.dp))
                    .padding(horizontal = 28.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                BasicText(
                    text = chrome.errorTitle.ifBlank { "暂时无法播放" },
                    style = TextStyle(
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = KinoComposeTokens.TextPrimary,
                    ),
                )
                BasicText(
                    text = chrome.errorDetail.ifBlank { "播放异常，请重试或切换线路" },
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp,
                        color = KinoComposeTokens.TextSecondary,
                    ),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val errorActions = buildList {
                        add("retry" to "重试")
                        if (chrome.hasAltLines) add("switch_line" to "切换线路")
                        add("decoder" to "切换内核")
                        if (chrome.showLogQr) add("log_qr" to "扫码日志")
                    }
                    errorActions.forEachIndexed { idx, (key, label) ->
                        val isErrFocused = chrome.activeZone == HUD_ZONE_ERROR && idx == chrome.activeErrorIndex
                        val req = when (key) {
                            "retry" -> errorRetryFocusRequester
                            "switch_line" -> errorSwitchLineFocusRequester
                            "decoder" -> errorDecoderFocusRequester
                            else -> null
                        }
                        TvObsidianFocusSurface(
                            onClick = {
                                when (key) {
                                    "retry" -> chromeCallbacks.onErrorRetry()
                                    "switch_line" -> chromeCallbacks.onErrorSwitchLine()
                                    "decoder" -> chromeCallbacks.onErrorDecoder()
                                    "log_qr" -> chromeCallbacks.onErrorLogQr()
                                }
                            },
                            deterministicFocus = isErrFocused,
                            invertOnFocus = true,
                            cornerRadius = 999.dp,
                            restColor = KinoComposeTokens.SurfaceChipFaint,
                            restStroke = KinoComposeTokens.SurfaceChipSoft,
                            focusScale = 1.045f,
                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        ) { focused ->
                            BasicText(
                                text = label,
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.ObsidianDeep else Color(0xDDEEF4FF),
                                ),
                            )
                        }
                    }
                }
            }
        }

        KinoComposePlayerTelemetryAndDrawerLayer(
            telemetryStateFlow = telemetryStateFlow,
            controlsVisible = chrome.controlsVisible,
            actions = actions,
        )
    }
}

@Composable
private fun BoxScope.KinoComposePlayerTelemetryAndDrawerLayer(
    telemetryStateFlow: StateFlow<KinoComposePlayerTelemetryState>,
    controlsVisible: Boolean,
    actions: KinoComposePlayerHudActions,
) {
    val state by telemetryStateFlow.collectAsStateWithLifecycle()

    // 9. Real-time Bitrate Sparkline Telemetry Capsule (top-left, clear of top-right clock)
    AnimatedVisibility(
        visible = state.visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = 28.dp, top = if (controlsVisible) 86.dp else 20.dp),
    ) {
            Column(
                modifier = Modifier
                    .width(214.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(KinoComposeTokens.PanelBrush)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        text = if (state.bitrateMbps > 0f) {
                            "${String.format(Locale.ROOT, "%.1f", state.bitrateMbps)} Mbps"
                        } else {
                            "— Mbps"
                        },
                        style = TextStyle(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.FocusFillPearl,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    if (state.resolutionLabel.isNotBlank()) {
                        BasicText(
                            text = state.resolutionLabel,
                            style = KinoComposeTokens.TabularCaption,
                        )
                    }
                }

                if (state.bitrateHistory.size >= 2) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp),
                    ) {
                        val samples = state.bitrateHistory
                        val maxVal = (samples.maxOrNull() ?: 1f).coerceAtLeast(1f)
                        val stepX = size.width / (samples.size - 1).coerceAtLeast(1)

                        val linePath = Path()
                        val fillPath = Path()
                        samples.forEachIndexed { idx, value ->
                            val x = idx * stepX
                            val norm = (value / maxVal).coerceIn(0f, 1f)
                            val y = size.height - (norm * (size.height - 4f)) - 2f
                            if (idx == 0) {
                                linePath.moveTo(x, y)
                                fillPath.moveTo(x, size.height)
                                fillPath.lineTo(x, y)
                            } else {
                                linePath.lineTo(x, y)
                                fillPath.lineTo(x, y)
                            }
                        }
                        fillPath.lineTo(size.width, size.height)
                        fillPath.close()

                        drawPath(
                            path = fillPath,
                            brush = HUD_BITRATE_FILL_BRUSH,
                        )
                        drawPath(
                            path = linePath,
                            color = Color(0xFFF5F6F8),
                            style = Stroke(
                                width = 2.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                        val lastY = size.height - ((samples.last() / maxVal).coerceIn(0f, 1f) * (size.height - 4f)) - 2f
                        drawCircle(
                            color = KinoComposeTokens.TextPrimary,
                            radius = 3.dp.toPx(),
                            center = Offset(size.width, lastY),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (state.fpsLabel.isNotBlank()) {
                        BasicText(text = state.fpsLabel, style = KinoComposeTokens.TabularCaption)
                    }
                    if (state.bufferLabel.isNotBlank()) {
                        BasicText(text = state.bufferLabel, style = KinoComposeTokens.TabularCaption)
                    }
                }
            }
        }

        // 10. Translucent Right-Side Subtitle WYSIWYG Drawer
        AnimatedVisibility(
            visible = state.drawerVisible,
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(340.dp)
                .padding(18.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.PanelBrush)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        text = "字幕实时预览",
                        style = KinoComposeTokens.TabularTitle,
                    )
                    TvObsidianFocusSurface(
                        onClick = actions.onCloseDrawer,
                        cornerRadius = 10.dp,
                        restColor = KinoComposeTokens.GlassLow,
                        restStroke = KinoComposeTokens.StrokeHairline,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) { focused ->
                        BasicText(
                            text = "关闭",
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(108.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(KinoComposeTokens.BgCanvas.copy(alpha = 0.60f))
                        .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    BasicText(
                        text = "实时字幕效果预览 · Live Caption",
                        style = TextStyle(
                            fontSize = (state.subtitleSizeSp.coerceIn(14, 34) * 0.56f).sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.FocusFillPearl,
                        ),
                        modifier = Modifier.padding(bottom = (state.subtitleBottomPct.coerceIn(0, 60) * 0.35f).dp),
                    )
                }

                HudStepperRow(
                    label = "字幕字号",
                    valueText = "${state.subtitleSizeSp} sp",
                    onMinus = { actions.onAdjustSubtitleSize(-2) },
                    onPlus = { actions.onAdjustSubtitleSize(2) },
                )

                HudStepperRow(
                    label = "底部边距",
                    valueText = "${state.subtitleBottomPct} dp",
                    onMinus = { actions.onAdjustSubtitleBottom(-4) },
                    onPlus = { actions.onAdjustSubtitleBottom(4) },
                )

                TvObsidianFocusSurface(
                    onClick = actions.onCycleSubtitleStyle,
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 12.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { focused ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = "字幕外观",
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                        )
                        BasicText(
                            text = state.subtitleStyleLabel,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                BasicText(
                    text = "所有调整即时同步至播放画面并自动保存。",
                    style = TextStyle(
                        fontSize = 12.sp,
                        color = KinoComposeTokens.TextMuted,
                    ),
                )
            }
        }
}

@Composable
private fun ComposePlayerToolbarVectorIcon(
    key: String,
    isPlaying: Boolean,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = (w * 0.095f).coerceAtLeast(1.8f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (key) {
            "play-pause" -> {
                if (isPlaying) {
                    val barW = w * 0.22f
                    val barH = h * 0.68f
                    val top = (h - barH) * 0.5f
                    val r = CornerRadius(barW * 0.35f, barW * 0.35f)
                    drawRoundRect(tint, Offset(w * 0.22f, top), Size(barW, barH), r)
                    drawRoundRect(tint, Offset(w * 0.56f, top), Size(barW, barH), r)
                } else {
                    val p = Path().apply {
                        moveTo(w * 0.28f, h * 0.16f)
                        lineTo(w * 0.82f, h * 0.50f)
                        lineTo(w * 0.28f, h * 0.84f)
                        close()
                    }
                    drawPath(p, color = tint)
                }
            }
            "next-episode" -> {
                val p = Path().apply {
                    moveTo(w * 0.18f, h * 0.20f)
                    lineTo(w * 0.64f, h * 0.50f)
                    lineTo(w * 0.18f, h * 0.80f)
                    close()
                }
                drawPath(p, color = tint)
                drawLine(tint, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), sw * 1.25f, StrokeCap.Round)
            }
            "episodes" -> {
                drawLine(tint, Offset(w * 0.16f, h * 0.24f), Offset(w * 0.84f, h * 0.24f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.16f, h * 0.50f), Offset(w * 0.84f, h * 0.50f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.16f, h * 0.76f), Offset(w * 0.54f, h * 0.76f), sw, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(w * 0.66f, h * 0.64f)
                    lineTo(w * 0.88f, h * 0.76f)
                    lineTo(w * 0.66f, h * 0.88f)
                    close()
                }
                drawPath(p, color = tint)
            }
            "lines" -> {
                val top = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.86f, h * 0.34f)
                    lineTo(w * 0.50f, h * 0.54f)
                    lineTo(w * 0.14f, h * 0.34f)
                    close()
                }
                drawPath(top, color = tint, style = stroke)
                val mid = Path().apply {
                    moveTo(w * 0.14f, h * 0.54f)
                    lineTo(w * 0.50f, h * 0.72f)
                    lineTo(w * 0.86f, h * 0.54f)
                }
                drawPath(mid, color = tint, style = stroke)
                val bot = Path().apply {
                    moveTo(w * 0.14f, h * 0.72f)
                    lineTo(w * 0.50f, h * 0.90f)
                    lineTo(w * 0.86f, h * 0.72f)
                }
                drawPath(bot, color = tint, style = stroke)
            }
            "subtitles" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.20f),
                    size = Size(w * 0.80f, h * 0.60f),
                    cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.24f, h * 0.52f), Offset(w * 0.54f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.64f, h * 0.52f), Offset(w * 0.76f, h * 0.52f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.24f, h * 0.66f), Offset(w * 0.40f, h * 0.66f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.66f), Offset(w * 0.76f, h * 0.66f), sw, StrokeCap.Round)
            }
            "audio-tracks" -> {
                val speaker = Path().apply {
                    moveTo(w * 0.14f, h * 0.38f)
                    lineTo(w * 0.34f, h * 0.38f)
                    lineTo(w * 0.56f, h * 0.20f)
                    lineTo(w * 0.56f, h * 0.80f)
                    lineTo(w * 0.34f, h * 0.62f)
                    lineTo(w * 0.14f, h * 0.62f)
                    close()
                }
                drawPath(speaker, color = tint, style = stroke)
                drawArc(
                    color = tint,
                    startAngle = -45f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = Offset(w * 0.54f, h * 0.30f),
                    size = Size(w * 0.24f, h * 0.40f),
                    style = stroke,
                )
                drawArc(
                    color = tint,
                    startAngle = -48f,
                    sweepAngle = 96f,
                    useCenter = false,
                    topLeft = Offset(w * 0.62f, h * 0.18f),
                    size = Size(w * 0.30f, h * 0.64f),
                    style = stroke,
                )
            }
            "danmaku" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.16f),
                    size = Size(w * 0.80f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.24f, h * 0.36f), Offset(w * 0.66f, h * 0.36f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.36f, h * 0.54f), Offset(w * 0.76f, h * 0.54f), sw, StrokeCap.Round)
                val tail = Path().apply {
                    moveTo(w * 0.32f, h * 0.72f)
                    lineTo(w * 0.24f, h * 0.88f)
                    lineTo(w * 0.48f, h * 0.72f)
                }
                drawPath(tail, color = tint, style = stroke)
            }
            "speed" -> {
                drawArc(
                    color = tint,
                    startAngle = 150f,
                    sweepAngle = 240f,
                    useCenter = false,
                    topLeft = Offset(w * 0.12f, h * 0.16f),
                    size = Size(w * 0.76f, h * 0.76f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.50f, h * 0.58f), Offset(w * 0.72f, h * 0.34f), sw * 1.1f, StrokeCap.Round)
                drawCircle(tint, radius = w * 0.08f, center = Offset(w * 0.50f, h * 0.58f))
            }
            "aspect" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.20f),
                    size = Size(w * 0.80f, h * 0.60f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                // Inner corner expand brackets
                drawLine(tint, Offset(w * 0.24f, h * 0.36f), Offset(w * 0.38f, h * 0.36f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.24f, h * 0.36f), Offset(w * 0.24f, h * 0.48f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.64f), Offset(w * 0.62f, h * 0.64f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.76f, h * 0.64f), Offset(w * 0.76f, h * 0.52f), sw, StrokeCap.Round)
            }
            "skip-intro-tool", "skip-outro-tool" -> {
                val p1 = Path().apply {
                    moveTo(w * 0.14f, h * 0.26f)
                    lineTo(w * 0.44f, h * 0.50f)
                    lineTo(w * 0.14f, h * 0.74f)
                    close()
                }
                val p2 = Path().apply {
                    moveTo(w * 0.46f, h * 0.26f)
                    lineTo(w * 0.76f, h * 0.50f)
                    lineTo(w * 0.46f, h * 0.74f)
                    close()
                }
                drawPath(p1, color = tint)
                drawPath(p2, color = tint)
                val barX = if (key == "skip-intro-tool") w * 0.86f else w * 0.86f
                drawLine(tint, Offset(barX, h * 0.24f), Offset(barX, h * 0.76f), sw * 1.15f, StrokeCap.Round)
            }
            "decoder" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.24f, h * 0.24f),
                    size = Size(w * 0.52f, h * 0.52f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke,
                )
                drawRect(tint, topLeft = Offset(w * 0.40f, h * 0.40f), size = Size(w * 0.20f, h * 0.20f))
                // Pins
                drawLine(tint, Offset(w * 0.38f, h * 0.10f), Offset(w * 0.38f, h * 0.22f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.10f), Offset(w * 0.62f, h * 0.22f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.38f, h * 0.78f), Offset(w * 0.38f, h * 0.90f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.62f, h * 0.78f), Offset(w * 0.62f, h * 0.90f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.10f, h * 0.38f), Offset(w * 0.22f, h * 0.38f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.10f, h * 0.62f), Offset(w * 0.22f, h * 0.62f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.78f, h * 0.38f), Offset(w * 0.90f, h * 0.38f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.78f, h * 0.62f), Offset(w * 0.90f, h * 0.62f), sw, StrokeCap.Round)
            }
            "sleep_timer" -> {
                drawCircle(tint, radius = w * 0.36f, center = Offset(w * 0.50f, h * 0.52f), style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.52f), Offset(w * 0.50f, h * 0.32f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.50f, h * 0.52f), Offset(w * 0.66f, h * 0.58f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.40f, h * 0.10f), Offset(w * 0.60f, h * 0.10f), sw, StrokeCap.Round)
            }
            "epg" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.18f),
                    size = Size(w * 0.76f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke,
                )
                drawLine(tint, Offset(w * 0.26f, h * 0.38f), Offset(w * 0.74f, h * 0.38f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.26f, h * 0.54f), Offset(w * 0.62f, h * 0.54f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.26f, h * 0.68f), Offset(w * 0.50f, h * 0.68f), sw, StrokeCap.Round)
            }
            else -> {
                // "more" or fallback: three crisp dots
                val r = w * 0.095f
                drawCircle(tint, radius = r, center = Offset(w * 0.22f, h * 0.50f))
                drawCircle(tint, radius = r, center = Offset(w * 0.50f, h * 0.50f))
                drawCircle(tint, radius = r, center = Offset(w * 0.78f, h * 0.50f))
            }
        }
    }
}

@Composable
private fun ComposeTopRightProgressLeaf(
    progressStateFlow: StateFlow<KinoComposePlayerProgressState>,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
    if (progress.topRightProgressText.isNotBlank()) {
        BasicText(
            text = progress.topRightProgressText,
            style = TextStyle(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Normal,
                color = KinoComposeTokens.FocusRimWhite.copy(alpha = 0.87f),
                fontFeatureSettings = "tnum",
            ),
        )
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(12.dp)
                .background(KinoComposeTokens.FocusRimWhite.copy(alpha = 0.32f)),
        )
    }
}

@Composable
private fun ComposeSlimProgressLeaf(
    progressStateFlow: StateFlow<KinoComposePlayerProgressState>,
    modifier: Modifier = Modifier,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
    if (progress.durationMs <= 0) return
    val frac = (progress.positionMs.toFloat() / progress.durationMs.toFloat()).coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .background(KinoComposeTokens.BorderSubtle),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(frac)
                .fillMaxHeight()
                .background(KinoComposeTokens.TextWhite80),
        )
    }
}

@Composable
private fun ComposePlayerTimelineRow(
    chrome: KinoComposePlayerChromeState,
    progressStateFlow: StateFlow<KinoComposePlayerProgressState>,
    timelineFocusRequester: FocusRequester,
    forceFocused: Boolean = false,
    onTogglePlayPause: () -> Unit,
    onSeekStep: (Int) -> Unit,
    onUserInteraction: () -> Unit,
) {
    val progress by progressStateFlow.collectAsStateWithLifecycle()
    var nativeFocused by remember { mutableStateOf(false) }
    val focused = nativeFocused || forceFocused
    val interactionSource = remember { MutableInteractionSource() }
    val progressFrac = if (!chrome.isLive && progress.durationMs > 0) {
        (progress.positionMs.toFloat() / progress.durationMs.toFloat()).coerceIn(0f, 1f)
    } else if (chrome.isLive) {
        1f
    } else {
        0f
    }
    val bufferedFrac = if (!chrome.isLive && progress.durationMs > 0) {
        (progress.bufferedMs.toFloat() / progress.durationMs.toFloat()).coerceIn(progressFrac, 1f)
    } else {
        progressFrac
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(timelineFocusRequester)
            .onFocusChanged { state ->
                nativeFocused = state.hasFocus
                if (state.hasFocus) onUserInteraction()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (ev.nativeKeyEvent.repeatCount == 0) {
                            onUserInteraction()
                            onTogglePlayPause()
                        }
                        true
                    }
                    else -> false
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    onUserInteraction()
                    onTogglePlayPause()
                },
            )
            .padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // Floating Scrub-Time Glass Capsule (single unified indicator for both full-screen & HUD seek)
        if (!chrome.isLive && (focused || chrome.progressOnlyMode || progress.seekOverlayText.isNotBlank())) {
            val capsuleText = progress.seekOverlayText.ifBlank {
                if (chrome.isPlaying) "${progress.elapsedText}  ·  左右快进快退" else "${progress.elapsedText}  ·  已暂停"
            }
            Box(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xE80D1118))
                        .border(0.8.dp, KinoComposeTokens.SurfaceChipSelected, RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    BasicText(
                        text = capsuleText,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.SurfacePureHighlight,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        // Expanding Cinema Track (4.5dp resting -> 8dp focused/scrubbing + glowing Pearl thumb)
        val expanded = focused || chrome.progressOnlyMode
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (expanded) 22.dp else 12.dp),
        ) {
            val barH = if (expanded) 7.5.dp.toPx() else 4.2.dp.toPx()
            val cy = size.height * 0.5f
            val top = cy - barH * 0.5f
            val radius = CornerRadius(barH * 0.5f, barH * 0.5f)
            // Translucent glass track
            drawRoundRect(
                color = if (expanded) KinoComposeTokens.FocusRimWhite.copy(alpha = 0.29f) else KinoComposeTokens.FocusRimWhite.copy(alpha = 0.20f),
                topLeft = Offset(0f, top),
                size = Size(size.width, barH),
                cornerRadius = radius,
            )
            // Buffered segment
            if (bufferedFrac > 0f) {
                drawRoundRect(
                    color = KinoComposeTokens.FocusRimWhite.copy(alpha = 0.35f),
                    topLeft = Offset(0f, top),
                    size = Size(size.width * bufferedFrac, barH),
                    cornerRadius = radius,
                )
            }
            // Active played segment
            if (progressFrac > 0f) {
                drawRoundRect(
                    color = Color(0xFFF8FAFC),
                    topLeft = Offset(0f, top),
                    size = Size(size.width * progressFrac, barH),
                    cornerRadius = radius,
                )
            }
            // Glowing Pearl thumb when focused or scrubbing
            if (expanded && !chrome.isLive) {
                val thumbX = (size.width * progressFrac).coerceIn(8.dp.toPx(), size.width - 8.dp.toPx())
                drawCircle(
                    color = KinoComposeTokens.BorderMedium,
                    radius = 11.dp.toPx(),
                    center = Offset(thumbX, cy),
                )
                drawCircle(
                    color = KinoComposeTokens.TextPrimary,
                    radius = 7.dp.toPx(),
                    center = Offset(thumbX, cy),
                )
            }
        }

        // Apple TV+ Tabular Time Row BELOW the track: Elapsed Left | -Remaining · Ends At Right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (chrome.isLive) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFEF4444)),
                    )
                }
                BasicText(
                    text = if (chrome.isLive) "直播中" else progress.elapsedText,
                    style = TextStyle(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = KinoComposeTokens.TextWhite95,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
            val rightMeta = if (chrome.isLive) {
                "实时信号"
            } else if (progress.remainingText.isNotBlank() && progress.endsAtText.isNotBlank()) {
                "${progress.remainingText}   ·   ${progress.endsAtText}"
            } else {
                progress.totalText
            }
            BasicText(
                text = rightMeta,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = KinoComposeTokens.TextMutedCool,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

@Composable
private fun ComposePlayerLoadingCard(
    compactCorner: Boolean,
    headline: String,
    subtitle: String,
    speedText: String,
) {
    val transition = rememberInfiniteTransition(label = "playerLoadingPulse")
    val sweepAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "spinnerRotation",
    )

    val cardShape = if (compactCorner) RoundedCornerShape(999.dp) else RoundedCornerShape(20.dp)
    val padH = if (compactCorner) 14.dp else 20.dp
    val padV = if (compactCorner) 8.dp else 13.dp
    val ringSize = if (compactCorner) 14.dp else 20.dp
    val ringStroke = if (compactCorner) 1.9.dp else 2.2.dp
    val gap = if (compactCorner) 9.dp else 14.dp

    Row(
        modifier = Modifier
            .widthIn(max = 608.dp)
            .clip(cardShape)
            .background(Color(0xF0101216))
            .border(1.dp, KinoComposeTokens.BorderMedium, cardShape)
            .padding(horizontal = padH, vertical = padV),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        Canvas(modifier = Modifier.size(ringSize)) {
            drawArc(
                color = KinoComposeTokens.BorderMedium,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = ringStroke.toPx()),
            )
            drawArc(
                color = KinoComposeTokens.TextPrimary,
                startAngle = sweepAngle,
                sweepAngle = 110f,
                useCenter = false,
                style = Stroke(width = ringStroke.toPx(), cap = StrokeCap.Round),
            )
        }
        if (compactCorner) {
            val compactText = when {
                speedText.isNotBlank() -> speedText
                headline.isNotBlank() -> headline
                else -> "正在缓冲…"
            }
            BasicText(
                text = compactText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = KinoComposeTokens.TextWhite95,
                    fontFeatureSettings = "tnum",
                ),
            )
        } else {
            val titleText = headline.ifBlank { subtitle }.ifBlank { "正在准备播放…" }
            val subText = speedText.ifBlank { "正在加载播放…" }
            val titleVisualLen = titleText.sumOf { ch -> if (ch.code > 0x7F) 2 else 1 }
            val adaptiveTitleSp = when {
                titleVisualLen <= 16 -> 18.sp
                titleVisualLen <= 28 -> 16.sp
                titleVisualLen <= 42 -> 14.5.sp
                else -> 13.sp
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                BasicText(
                    text = titleText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = adaptiveTitleSp,
                        fontWeight = FontWeight.Bold,
                        color = KinoComposeTokens.SurfacePearlBright,
                    ),
                )
                BasicText(
                    text = subText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Normal,
                        color = KinoComposeTokens.TextIce.copy(alpha = 0.72f),
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

@Composable
private fun HudStepperRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = KinoComposeTokens.TextPrimary,
            ),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvObsidianFocusSurface(
                onClick = onMinus,
                cornerRadius = 10.dp,
                restColor = KinoComposeTokens.GlassLow,
                restStroke = KinoComposeTokens.StrokeHairline,
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
            ) { focused ->
                BasicText(
                    text = "−",
                    style = TextStyle(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    ),
                )
            }
            BasicText(
                text = valueText,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KinoComposeTokens.TextPrimary,
                    fontFeatureSettings = "tnum",
                ),
            )
            TvObsidianFocusSurface(
                onClick = onPlus,
                cornerRadius = 10.dp,
                restColor = KinoComposeTokens.GlassLow,
                restStroke = KinoComposeTokens.StrokeHairline,
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
            ) { focused ->
                BasicText(
                    text = "+",
                    style = TextStyle(
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    ),
                )
            }
        }
    }
}

/**
 * Single-track Jetpack Compose PlayerChrome & Telemetry HUD bridge mounted on top of playbackLayer.
 */
internal class KinoComposePlayerHudBridge(private val activity: KinoAppHost) {
    private val _telemetryState = MutableStateFlow(KinoComposePlayerTelemetryState())
    val telemetryState: StateFlow<KinoComposePlayerTelemetryState> = _telemetryState.asStateFlow()
    private val _progressState = MutableStateFlow(KinoComposePlayerProgressState())
    val progressState: StateFlow<KinoComposePlayerProgressState> = _progressState.asStateFlow()
    private val _chromeState = MutableStateFlow(KinoComposePlayerChromeState())
    val chromeState: StateFlow<KinoComposePlayerChromeState> = _chromeState.asStateFlow()
    private var fullChromeMirror: KinoComposePlayerChromeState = KinoComposePlayerChromeState()
    private var callbacks: KinoComposePlayerChromeCallbacks = KinoComposePlayerChromeCallbacks()
    private val history = ArrayDeque<Float>(24)
    private var composeView: ComposeView? = null
    private var focusTokenCounter = 0
    private var hideExitPromptTask: Runnable? = null

    fun setChromeCallbacks(cb: KinoComposePlayerChromeCallbacks) {
        callbacks = cb
    }

    fun mount(playbackLayer: FrameLayout) {
        if (composeView != null && composeView?.parent === playbackLayer) return
        com.poixtig.kino.core.KinoSettingsRepository.bind(activity.asActivity())
        val actions = KinoComposePlayerHudActions(
            onAdjustSubtitleSize = { delta ->
                val cur = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity()).subtitleSizeSp
                val next = com.poixtig.kino.core.KinoSettingsRepository.setSubtitleSizeSp(activity.asActivity(), cur + delta)
                _telemetryState.update { it.copy(subtitleSizeSp = next) }
            },
            onAdjustSubtitleBottom = { delta ->
                val cur = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity()).subtitleBottomPct
                val next = com.poixtig.kino.core.KinoSettingsRepository.setSubtitleBottomPct(activity.asActivity(), cur + delta)
                _telemetryState.update { it.copy(subtitleBottomPct = next) }
            },
            onCycleSubtitleStyle = {
                val cur = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity()).subtitleStyle
                val next = com.poixtig.kino.core.KinoSettingsRepository.setSubtitleStyle(activity.asActivity(), cur + 1)
                _telemetryState.update { it.copy(subtitleStyleLabel = styleLabel(next)) }
            },
            onCloseDrawer = {
                _telemetryState.update { it.copy(drawerVisible = false) }
                syncFocusability()
            },
        )
        val cv = KinoComposeHostBridge.createComposeView(activity.asActivity()) {
            val chrome by chromeState.collectAsStateWithLifecycle()
            KinoComposePlayerHudOverlay(
                activity = activity,
                telemetryStateFlow = telemetryState,
                progressStateFlow = progressState,
                chrome = chrome,
                actions = actions,
                chromeCallbacks = callbacks,
            )
        }
        cv.isFocusable = false
        cv.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val lp = FrameLayout.LayoutParams(-1, -1, Gravity.FILL)
        playbackLayer.addView(cv, lp)
        composeView = cv
        syncPrefs()
    }

    fun updateChromeState(transform: (KinoComposePlayerChromeState) -> KinoComposePlayerChromeState) {
        val curStruct = _chromeState.value
        val curProg = _progressState.value
        val prevFull = curStruct.copy(
            positionMs = curProg.positionMs,
            durationMs = curProg.durationMs,
            bufferedMs = curProg.bufferedMs,
            elapsedText = curProg.elapsedText,
            totalText = curProg.totalText,
            remainingText = curProg.remainingText,
            endsAtText = curProg.endsAtText,
            topRightProgressText = curProg.topRightProgressText,
        )
        val next = transform(prevFull)
        if (next == prevFull) return
        fullChromeMirror = next
        val nextProgress = KinoComposePlayerProgressState(
            positionMs = next.positionMs,
            durationMs = next.durationMs,
            bufferedMs = next.bufferedMs,
            elapsedText = next.elapsedText,
            totalText = next.totalText,
            remainingText = next.remainingText,
            endsAtText = next.endsAtText,
            topRightProgressText = next.topRightProgressText,
            seekOverlayText = if (next.controlsVisible) curProg.seekOverlayText else "",
        )
        if (nextProgress != curProg) {
            _progressState.value = nextProgress
        }
        val nextStructural = next.copy(
            positionMs = 0,
            durationMs = 0,
            bufferedMs = 0,
            elapsedText = "",
            totalText = "",
            remainingText = "",
            endsAtText = "",
            topRightProgressText = "",
        )
        if (nextStructural != curStruct) {
            _chromeState.value = nextStructural
            syncFocusability()
        }
    }

    fun updateProgressOnly(nextProgress: KinoComposePlayerProgressState) {
        if (nextProgress != _progressState.value) {
            _progressState.value = nextProgress
        }
    }

    fun requestFocusTarget(target: String) {
        focusTokenCounter++
        _chromeState.update { prev ->
            val nextZone = when (target) {
                "error" -> HUD_ZONE_ERROR
                "timeline" -> HUD_ZONE_TIMELINE
                else -> if (prev.toolbarItems.isNotEmpty()) HUD_ZONE_TOOLBAR else HUD_ZONE_TIMELINE
            }
            val nextErrIdx = if (nextZone == HUD_ZONE_ERROR) {
                val keys = buildErrorActionKeys(prev)
                val recIdx = keys.indexOf(prev.recommendedErrorAction)
                if (recIdx >= 0) recIdx else 0
            } else {
                prev.activeErrorIndex
            }
            val nextToolbarIdx = if (prev.toolbarItems.isEmpty()) {
                0
            } else if (target == "primary_action") {
                prev.activeToolbarIndex.coerceIn(0, prev.toolbarItems.lastIndex)
            } else {
                prev.activeToolbarIndex.coerceIn(0, prev.toolbarItems.lastIndex)
            }
            prev.copy(
                focusRequestToken = focusTokenCounter,
                focusTarget = target,
                activeZone = nextZone,
                activeToolbarIndex = nextToolbarIdx,
                activeErrorIndex = nextErrIdx,
            )
        }
        syncFocusability()
    }

    private fun buildErrorActionKeys(c: KinoComposePlayerChromeState): List<String> = buildList {
        add("retry")
        if (c.hasAltLines) add("switch_line")
        add("decoder")
        if (c.showLogQr) add("log_qr")
    }

    fun onActivityWindowFocusGained() {
        val cv = composeView ?: return
        if (!cv.isAttachedToWindow || cv.visibility != View.VISIBLE) return
        val c = _chromeState.value
        if (c.miniMode) return
        if (!c.showError && (!c.controlsVisible || c.progressOnlyMode)) return
        cv.post {
            if (!cv.isAttachedToWindow || cv.visibility != View.VISIBLE) return@post
            cv.requestFocus()
            cv.getChildAt(0)?.requestFocus()
            focusTokenCounter++
            _chromeState.update { prev ->
                prev.copy(focusRequestToken = focusTokenCounter)
            }
            AppLog.i("TvFocusDiag", "player_hud_focus_restored zone=${_chromeState.value.activeZone} idx=${_chromeState.value.activeToolbarIndex}")
        }
    }

    fun isInteractiveHudActive(): Boolean {
        val c = _chromeState.value
        if (c.miniMode || c.dialogOpen) return false
        return c.showError || (c.controlsVisible && !c.progressOnlyMode)
    }

    fun isTimelineFocused(): Boolean {
        val c = _chromeState.value
        if (c.miniMode || c.dialogOpen || c.showError || !c.controlsVisible || c.progressOnlyMode) return false
        return c.activeZone != HUD_ZONE_TOOLBAR || c.toolbarItems.isEmpty()
    }

    fun dispatchTvKey(event: KeyEvent): Boolean {
        val c = _chromeState.value
        if (c.miniMode) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val key = event.keyCode
        val isConfirm = key == KeyEvent.KEYCODE_DPAD_CENTER ||
            key == KeyEvent.KEYCODE_ENTER ||
            key == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            key == KeyEvent.KEYCODE_BUTTON_A

        // 1. Error recovery card deterministic navigation
        if (c.showError) {
            val keys = buildErrorActionKeys(c)
            if (keys.isEmpty()) return false
            val cur = c.activeErrorIndex.coerceIn(0, keys.lastIndex)
            when {
                key == KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down && cur > 0) {
                        _chromeState.update { it.copy(activeZone = HUD_ZONE_ERROR, activeErrorIndex = cur - 1) }
                    }
                    return true
                }
                key == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down && cur < keys.lastIndex) {
                        _chromeState.update { it.copy(activeZone = HUD_ZONE_ERROR, activeErrorIndex = cur + 1) }
                    }
                    return true
                }
                isConfirm -> {
                    if (down && event.repeatCount == 0) {
                        TvFocusSound.onConfirmKey(activity)
                        when (keys[cur]) {
                            "retry" -> callbacks.onErrorRetry()
                            "switch_line" -> callbacks.onErrorSwitchLine()
                            "decoder" -> callbacks.onErrorDecoder()
                            "log_qr" -> callbacks.onErrorLogQr()
                        }
                    }
                    return true
                }
                else -> return false
            }
        }

        // 2. Full Controls HUD deterministic navigation (Timeline <-> Toolbar)
        if (!c.controlsVisible || c.progressOnlyMode) return false
        val items = c.toolbarItems
        val zone = if (c.activeZone == HUD_ZONE_TOOLBAR && items.isNotEmpty()) {
            HUD_ZONE_TOOLBAR
        } else {
            HUD_ZONE_TIMELINE
        }

        return when {
            key == KeyEvent.KEYCODE_DPAD_UP -> {
                if (down) {
                    callbacks.onUserInteraction()
                    if (zone == HUD_ZONE_TOOLBAR) {
                        _chromeState.update { it.copy(activeZone = HUD_ZONE_TIMELINE) }; composeView?.postInvalidateOnAnimation()
                    }
                }
                true
            }
            key == KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) {
                    callbacks.onUserInteraction()
                    if (zone == HUD_ZONE_TIMELINE && items.isNotEmpty()) {
                        _chromeState.update {
                            it.copy(
                                activeZone = HUD_ZONE_TOOLBAR,
                                activeToolbarIndex = it.activeToolbarIndex.coerceIn(0, items.lastIndex),
                            )
                        }
                        composeView?.postInvalidateOnAnimation()
                    }
                }
                true
            }
            key == KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (zone == HUD_ZONE_TOOLBAR && items.isNotEmpty()) {
                    if (down) {
                        callbacks.onUserInteraction()
                        val cur = c.activeToolbarIndex.coerceIn(0, items.lastIndex)
                        if (cur > 0) {
                            _chromeState.update { it.copy(activeToolbarIndex = cur - 1) }; composeView?.postInvalidateOnAnimation()
                        }
                    }
                    true
                } else {
                    // Hand off timeline horizontal keys to the unified KinoPlaybackKeyDispatcher -> SeekGesture pipeline
                    false
                }
            }
            key == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (zone == HUD_ZONE_TOOLBAR && items.isNotEmpty()) {
                    if (down) {
                        callbacks.onUserInteraction()
                        val cur = c.activeToolbarIndex.coerceIn(0, items.lastIndex)
                        if (cur < items.lastIndex) {
                            _chromeState.update { it.copy(activeToolbarIndex = cur + 1) }; composeView?.postInvalidateOnAnimation()
                        }
                    }
                    true
                } else {
                    // Hand off timeline horizontal keys to the unified KinoPlaybackKeyDispatcher -> SeekGesture pipeline
                    false
                }
            }
            isConfirm -> {
                if (down && event.repeatCount == 0) {
                    TvFocusSound.onConfirmKey(activity)
                    callbacks.onUserInteraction()
                    if (zone == HUD_ZONE_TOOLBAR && items.isNotEmpty()) {
                        val idx = c.activeToolbarIndex.coerceIn(0, items.lastIndex)
                        callbacks.onToolbarAction(items[idx].key)
                    } else {
                        callbacks.onTogglePlayPause()
                    }
                }
                true
            }
            else -> false
        }
    }

    fun showExitBackPrompt(durationMs: Long = 2800L) {
        hideExitPromptTask?.let { activity.uiHandler.removeCallbacks(it) }
        _chromeState.update { it.copy(exitBackPromptVisible = true) }
        val task = Runnable {
            _chromeState.update { it.copy(exitBackPromptVisible = false) }
        }
        hideExitPromptTask = task
        activity.uiHandler.postDelayed(task, durationMs)
    }

    fun clearExitBackPrompt() {
        hideExitPromptTask?.let { activity.uiHandler.removeCallbacks(it) }
        hideExitPromptTask = null
        if (_chromeState.value.exitBackPromptVisible) {
            _chromeState.update { it.copy(exitBackPromptVisible = false) }
        }
    }

    fun isErrorCardActive(): Boolean = chromeState.value.showError && !chromeState.value.miniMode

    fun hasFocusInside(): Boolean = composeView?.hasFocus() == true

    private fun syncFocusability() {
        val cv = composeView ?: return
        val c = chromeState.value
        val interactive = !c.miniMode && !c.dialogOpen &&
            (_telemetryState.value.drawerVisible || c.showError || (c.controlsVisible && !c.progressOnlyMode))
        val desiredDesc = if (interactive) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        if (cv.descendantFocusability != desiredDesc) {
            cv.descendantFocusability = desiredDesc
        }
        if (cv.isFocusable != interactive) {
            cv.isFocusable = interactive
        }
    }

    fun updateTelemetry(
        visible: Boolean,
        bitrateMbps: Float,
        resolutionLabel: String,
        fpsLabel: String = "",
        bufferLabel: String = "",
    ) {
        if (bitrateMbps > 0f) {
            if (history.size >= 24) history.removeFirst()
            history.addLast(bitrateMbps)
        }
        com.poixtig.kino.core.KinoPlaybackStateStore.onTelemetry(
            bitrateMbps = bitrateMbps,
            resolutionLabel = resolutionLabel,
            fpsLabel = fpsLabel,
            bufferLabel = bufferLabel,
        )
        _telemetryState.update {
            it.copy(
                visible = visible,
                bitrateMbps = bitrateMbps,
                bitrateHistory = history.toList(),
                resolutionLabel = resolutionLabel,
                fpsLabel = fpsLabel,
                bufferLabel = bufferLabel,
            )
        }
    }

    fun toggleSubtitleDrawer(show: Boolean) {
        syncPrefs()
        _telemetryState.update { it.copy(drawerVisible = show) }
        syncFocusability()
    }

    private fun syncPrefs() {
        val cfg = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity())
        _telemetryState.update {
            it.copy(
                subtitleSizeSp = cfg.subtitleSizeSp,
                subtitleBottomPct = cfg.subtitleBottomPct,
                subtitleStyleLabel = styleLabel(cfg.subtitleStyle),
            )
        }
    }

    private fun styleLabel(style: Int): String = when (style) {
        1 -> "半透黑底"
        2 -> "纯黑底"
        3 -> "曜石框"
        4 -> "浅灰描边"
        5 -> "高对比底"
        6 -> "影院柔影"
        7 -> "极简无框"
        else -> "描边"
    }
}
