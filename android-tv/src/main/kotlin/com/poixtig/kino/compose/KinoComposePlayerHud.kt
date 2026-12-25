// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.Gravity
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.poixtig.kino.core.KinoAppHost

internal data class KinoComposePlayerToolbarItem(
    val key: String,
    val label: String,
    val active: Boolean = false,
)

internal data class KinoComposePlayerChromeState(
    val controlsVisible: Boolean = false,
    val progressOnlyMode: Boolean = false,
    val miniMode: Boolean = false,
    val isPlaying: Boolean = false,
    val isPrepared: Boolean = false,
    val isLive: Boolean = false,
    val title: String = "",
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
)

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
@Composable
internal fun KinoComposePlayerHudOverlay(
    state: KinoComposePlayerTelemetryState,
    chrome: KinoComposePlayerChromeState,
    actions: KinoComposePlayerHudActions,
    chromeCallbacks: KinoComposePlayerChromeCallbacks,
) {
    val timelineFocusRequester = remember { FocusRequester() }
    val primaryToolbarFocusRequester = remember { FocusRequester() }
    val errorRetryFocusRequester = remember { FocusRequester() }
    val errorSwitchLineFocusRequester = remember { FocusRequester() }
    val errorDecoderFocusRequester = remember { FocusRequester() }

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
        // 1. Subtle Top/Bottom Scrims when full controls are visible
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.controlsVisible && !chrome.progressOnlyMode,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xB8000000), Color(0x40000000), Color.Transparent),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(210.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0x52000000), Color(0xCC000000)),
                            ),
                        ),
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
                            color = Color(0xD6FFFFFF),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
                if (chrome.topRightProgressText.isNotBlank()) {
                    BasicText(
                        text = chrome.topRightProgressText,
                        style = TextStyle(
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Normal,
                            color = Color(0xDEFFFFFF),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(12.dp)
                            .background(Color(0x52FFFFFF)),
                    )
                }
                if (chrome.wallClock.isNotBlank()) {
                    BasicText(
                        text = chrome.wallClock,
                        style = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFAFFFFFF),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        // 3. Top Header Bar (visible when full controls are shown)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.controlsVisible && !chrome.progressOnlyMode,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 36.dp, vertical = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        BasicText(
                            text = chrome.title.ifBlank { "正在播放" },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                            modifier = Modifier.widthIn(max = 560.dp),
                        )
                        if (chrome.episodeTag.isNotBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0x2EFFFFFF))
                                    .border(1.dp, Color(0x30FFFFFF), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                BasicText(
                                    text = chrome.episodeTag,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        chrome.badges.take(5).forEach { badge ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(Color(0x26FFFFFF))
                                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                BasicText(
                                    text = badge,
                                    style = TextStyle(
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xEBFFFFFF),
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                        if (chrome.resolutionLabel.isNotBlank() && chrome.badges.isEmpty()) {
                            BasicText(
                                text = chrome.resolutionLabel,
                                style = KinoComposeTokens.TabularCaption,
                            )
                        }
                        if (chrome.siteLineCaption.isNotBlank()) {
                            BasicText(
                                text = chrome.siteLineCaption,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = KinoComposeTokens.TextSecondary,
                                ),
                            )
                        }
                    }
                }

                if (chrome.wallClock.isNotBlank()) {
                    BasicText(
                        text = chrome.wallClock,
                        style = TextStyle(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xF5FFFFFF),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        // 4. Bottom Control Dock (Timeline + Toolbar Action Pills)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.controlsVisible && !chrome.showError,
            enter = fadeIn(tween(140)),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 36.dp, vertical = 22.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Timeline + Tabular Time Row
                ComposePlayerTimelineRow(
                    chrome = chrome,
                    timelineFocusRequester = timelineFocusRequester,
                    onTogglePlayPause = chromeCallbacks.onTogglePlayPause,
                    onSeekStep = chromeCallbacks.onSeekStep,
                    onUserInteraction = chromeCallbacks.onUserInteraction,
                )

                // Action Toolbar Pills (hidden in progress-only quick-seek mode)
                if (!chrome.progressOnlyMode && chrome.toolbarItems.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 2.dp),
                    ) {
                        itemsIndexed(
                            items = chrome.toolbarItems,
                            key = { _, item -> item.key },
                        ) { idx, item ->
                            TvObsidianFocusSurface(
                                onClick = {
                                    chromeCallbacks.onUserInteraction()
                                    chromeCallbacks.onToolbarAction(item.key)
                                },
                                focusRequester = if (idx == 0) primaryToolbarFocusRequester else null,
                                cornerRadius = 12.dp,
                                restColor = if (item.active) Color(0x36FFFFFF) else Color(0x20FFFFFF),
                                restStroke = if (item.active) Color(0x66FFFFFF) else KinoComposeTokens.StrokeHairline,
                                focusScale = 1.045f,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                onFocused = chromeCallbacks.onUserInteraction,
                            ) { focused ->
                                BasicText(
                                    text = item.label,
                                    maxLines = 1,
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = if (focused || item.active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. Minimal Pause Badge (when paused with controls hidden)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.showMinimalPause && !chrome.controlsVisible,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(160)),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 36.dp, bottom = 30.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0x9E0D1016))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(11.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(Color.White),
                    )
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(11.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(Color.White),
                    )
                }
                BasicText(
                    text = "已暂停",
                    style = TextStyle(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xF0FFFFFF),
                    ),
                )
            }
        }

        // 6. Slim Bottom Progress Bar (when controls hidden & enabled)
        if (!chrome.miniMode && chrome.showSlimProgress && !chrome.controlsVisible && chrome.durationMs > 0) {
            val frac = (chrome.positionMs.toFloat() / chrome.durationMs.toFloat()).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .align(Alignment.BottomCenter)
                    .background(Color(0x24FFFFFF)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(frac)
                        .fillMaxHeight()
                        .background(Color(0xCCFFFFFF)),
                )
            }
        }

        // 7. Loading / Buffering Pill (centered initial load or compact top-right optical pill)
        AnimatedVisibility(
            visible = !chrome.miniMode && chrome.showSpinner && !chrome.showError,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = if (chrome.spinnerCompactCorner) {
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 56.dp, end = 28.dp)
            } else {
                Modifier.align(Alignment.Center)
            },
        ) {
            ComposePlayerLoadingCard(
                compactCorner = chrome.spinnerCompactCorner,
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
                    TvObsidianFocusSurface(
                        onClick = chromeCallbacks.onErrorRetry,
                        focusRequester = errorRetryFocusRequester,
                        cornerRadius = 12.dp,
                        restColor = Color(0x2EFFFFFF),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                    ) { focused ->
                        BasicText(
                            text = "重试",
                            style = TextStyle(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                        )
                    }
                    if (chrome.hasAltLines) {
                        TvObsidianFocusSurface(
                            onClick = chromeCallbacks.onErrorSwitchLine,
                            focusRequester = errorSwitchLineFocusRequester,
                            cornerRadius = 12.dp,
                            restColor = Color(0x24FFFFFF),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                        ) { focused ->
                            BasicText(
                                text = "切换线路",
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                            )
                        }
                    }
                    TvObsidianFocusSurface(
                        onClick = chromeCallbacks.onErrorDecoder,
                        focusRequester = errorDecoderFocusRequester,
                        cornerRadius = 12.dp,
                        restColor = Color(0x24FFFFFF),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                    ) { focused ->
                        BasicText(
                            text = "切换内核",
                            style = TextStyle(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                        )
                    }
                    if (chrome.showLogQr) {
                        TvObsidianFocusSurface(
                            onClick = chromeCallbacks.onErrorLogQr,
                            cornerRadius = 12.dp,
                            restColor = Color(0x1EFFFFFF),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                        ) { focused ->
                            BasicText(
                                text = "扫码日志",
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                            )
                        }
                    }
                }
            }
        }

        // 9. Real-time Bitrate Sparkline Telemetry Capsule (top-left, clear of top-right clock)
        AnimatedVisibility(
            visible = state.visible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 28.dp, top = if (chrome.controlsVisible) 86.dp else 20.dp),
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
                            "${String.format("%.1f", state.bitrateMbps)} Mbps"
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
                            brush = Brush.verticalGradient(
                                listOf(Color(0x40FFFFFF), Color.Transparent),
                            ),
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
                            color = Color.White,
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
                        .background(Color(0x9906080B))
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
}

@Composable
private fun ComposePlayerTimelineRow(
    chrome: KinoComposePlayerChromeState,
    timelineFocusRequester: FocusRequester,
    onTogglePlayPause: () -> Unit,
    onSeekStep: (Int) -> Unit,
    onUserInteraction: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val progressFrac = if (!chrome.isLive && chrome.durationMs > 0) {
        (chrome.positionMs.toFloat() / chrome.durationMs.toFloat()).coerceIn(0f, 1f)
    } else if (chrome.isLive) {
        1f
    } else {
        0f
    }
    val bufferedFrac = if (!chrome.isLive && chrome.durationMs > 0) {
        (chrome.bufferedMs.toFloat() / chrome.durationMs.toFloat()).coerceIn(progressFrac, 1f)
    } else {
        progressFrac
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(timelineFocusRequester)
            .onFocusChanged { state ->
                focused = state.hasFocus
                if (state.hasFocus) onUserInteraction()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionLeft -> {
                        if (!chrome.isLive) {
                            onUserInteraction()
                            onSeekStep(-1)
                            true
                        } else {
                            false
                        }
                    }
                    Key.DirectionRight -> {
                        if (!chrome.isLive) {
                            onUserInteraction()
                            onSeekStep(1)
                            true
                        } else {
                            false
                        }
                    }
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
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (chrome.isPlaying) Color(0xFFFFFFFF) else Color(0x88FFFFFF)),
                )
                BasicText(
                    text = if (chrome.isLive) "直播" else chrome.elapsedText,
                    style = TextStyle(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xF5FFFFFF),
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
            BasicText(
                text = if (chrome.isLive) "实时信号" else chrome.totalText,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xB8FFFFFF),
                    fontFeatureSettings = "tnum",
                ),
            )
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (focused) 14.dp else 10.dp),
        ) {
            val barH = if (focused) 5.dp.toPx() else 3.dp.toPx()
            val cy = size.height * 0.5f
            val top = cy - barH * 0.5f
            val radius = CornerRadius(barH * 0.5f, barH * 0.5f)
            // Track background
            drawRoundRect(
                color = if (focused) Color(0x52FFFFFF) else Color(0x30FFFFFF),
                topLeft = Offset(0f, top),
                size = Size(size.width, barH),
                cornerRadius = radius,
            )
            // Buffered segment
            if (bufferedFrac > 0f) {
                drawRoundRect(
                    color = Color(0x58FFFFFF),
                    topLeft = Offset(0f, top),
                    size = Size(size.width * bufferedFrac, barH),
                    cornerRadius = radius,
                )
            }
            // Active progress segment
            if (progressFrac > 0f) {
                drawRoundRect(
                    color = KinoComposeTokens.FocusFillPearl,
                    topLeft = Offset(0f, top),
                    size = Size(size.width * progressFrac, barH),
                    cornerRadius = radius,
                )
            }
            // Pearl focus thumb
            if (focused && !chrome.isLive) {
                val thumbX = (size.width * progressFrac).coerceIn(6.dp.toPx(), size.width - 6.dp.toPx())
                drawCircle(
                    color = Color.White,
                    radius = 5.5.dp.toPx(),
                    center = Offset(thumbX, cy),
                )
            }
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

    if (compactCorner) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xB80E1117))
                .border(1.dp, Color(0x30FFFFFF), RoundedCornerShape(999.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Canvas(modifier = Modifier.size(16.dp)) {
                drawArc(
                    color = Color(0x2EFFFFFF),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = 2.dp.toPx()),
                )
                drawArc(
                    color = Color.White,
                    startAngle = sweepAngle,
                    sweepAngle = 110f,
                    useCenter = false,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            BasicText(
                text = speedText.ifBlank { headline.ifBlank { "缓冲中…" } },
                style = TextStyle(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xF0FFFFFF),
                    fontFeatureSettings = "tnum",
                ),
            )
        }
        return
    }

    Row(
        modifier = Modifier
            .widthIn(min = 260.dp, max = 460.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(KinoComposeTokens.LiquidGlassPanelBrush)
            .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(18.dp))
            .padding(horizontal = 22.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Canvas(modifier = Modifier.size(26.dp)) {
            drawArc(
                color = Color(0x2EFFFFFF),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = 2.6.dp.toPx()),
            )
            drawArc(
                color = Color.White,
                startAngle = sweepAngle,
                sweepAngle = 110f,
                useCenter = false,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = headline.ifBlank { "正在加载播放…" },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KinoComposeTokens.TextPrimary,
                ),
            )
            val subLine = listOf(subtitle, speedText).filter { it.isNotBlank() }.joinToString(" · ")
            if (subLine.isNotBlank()) {
                BasicText(
                    text = subLine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = 12.5.sp,
                        color = KinoComposeTokens.TextSecondary,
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
    private val _chromeState = MutableStateFlow(KinoComposePlayerChromeState())
    val chromeState: StateFlow<KinoComposePlayerChromeState> = _chromeState.asStateFlow()
    private var callbacks: KinoComposePlayerChromeCallbacks = KinoComposePlayerChromeCallbacks()
    private val history = ArrayDeque<Float>(24)
    private var composeView: ComposeView? = null
    private var focusTokenCounter = 0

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
            val hudState by telemetryState.collectAsState()
            val chrome by chromeState.collectAsState()
            KinoComposePlayerHudOverlay(
                state = hudState,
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
        val prev = _chromeState.value
        val next = transform(prev)
        if (next != prev) {
            _chromeState.value = next
            syncFocusability()
        }
    }

    fun requestFocusTarget(target: String) {
        focusTokenCounter++
        _chromeState.update {
            it.copy(
                focusRequestToken = focusTokenCounter,
                focusTarget = target,
            )
        }
        syncFocusability()
    }

    fun isErrorCardActive(): Boolean = chromeState.value.showError && !chromeState.value.miniMode

    fun hasFocusInside(): Boolean = composeView?.hasFocus() == true

    private fun syncFocusability() {
        val cv = composeView ?: return
        val c = chromeState.value
        val interactive = !c.miniMode &&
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
