// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.Gravity
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.Prefs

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
 * Lightweight Jetpack Compose overlay sitting cleanly above the native hardware SurfaceView
 * so 4K HDR / ISO playback remains zero-drop. Renders:
 * 1. A real-time monochrome bitrate sparkline telemetry capsule (zero shadow bloom).
 * 2. A translucent obsidian side drawer for live WYSIWYG subtitle size/offset/style tuning.
 */
@Composable
internal fun KinoComposePlayerHudOverlay(
    state: KinoComposePlayerTelemetryState,
    actions: KinoComposePlayerHudActions,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        // Real-time Bitrate Sparkline Capsule (top-left, clear of top-right clock)
        AnimatedVisibility(
            visible = state.visible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 28.dp, top = 20.dp),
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

                // Pure monochrome Canvas sparkline waveform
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
                    BasicText(
                        text = state.fpsLabel.ifBlank { "FPS —" },
                        style = TextStyle(
                            fontSize = 11.sp,
                            color = KinoComposeTokens.TextMuted,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                    BasicText(
                        text = state.bufferLabel.ifBlank { "缓冲正常" },
                        style = TextStyle(
                            fontSize = 11.sp,
                            color = KinoComposeTokens.TextMuted,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }
        }

        // Live WYSIWYG Subtitle Tuning Side Drawer (right edge)
        AnimatedVisibility(
            visible = state.drawerVisible,
            enter = slideInHorizontally { it / 2 } + fadeIn(),
            exit = slideOutHorizontally { it / 2 } + fadeOut(),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 24.dp, top = 36.dp, bottom = 36.dp),
        ) {
            Column(
                modifier = Modifier
                    .width(292.dp)
                    .fillMaxHeight(0.78f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.PanelBrush)
                    .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(20.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        text = "字幕实时调节",
                        style = TextStyle(
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                    )
                    TvObsidianFocusSurface(
                        onClick = actions.onCloseDrawer,
                        cornerRadius = 999.dp,
                        restColor = KinoComposeTokens.GlassLow,
                        restStroke = KinoComposeTokens.StrokeHairline,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) { focused ->
                        BasicText(
                            text = "收起",
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }
                }

                // Subtitle Size Stepper
                DrawerStepperRow(
                    label = "字号",
                    valueText = "${state.subtitleSizeSp} sp",
                    onMinus = { actions.onAdjustSubtitleSize(-2) },
                    onPlus = { actions.onAdjustSubtitleSize(2) },
                )

                // Subtitle Vertical Offset Stepper
                DrawerStepperRow(
                    label = "底部高度",
                    valueText = "${state.subtitleBottomPct} dp",
                    onMinus = { actions.onAdjustSubtitleBottom(-6) },
                    onPlus = { actions.onAdjustSubtitleBottom(6) },
                )

                // Subtitle Style Cycle
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        text = "背景样式",
                        style = TextStyle(
                            fontSize = 13.5.sp,
                            color = KinoComposeTokens.TextSecondary,
                        ),
                    )
                    TvObsidianFocusSurface(
                        onClick = actions.onCycleSubtitleStyle,
                        cornerRadius = 11.dp,
                        restColor = KinoComposeTokens.GlassMid,
                        restStroke = KinoComposeTokens.StrokeSpecular,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) { focused ->
                        BasicText(
                            text = state.subtitleStyleLabel,
                            style = TextStyle(
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                BasicText(
                    text = "调节结果即时生效，可直接观察底层画面字幕变化。",
                    style = TextStyle(
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = KinoComposeTokens.TextMuted,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DrawerStepperRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                fontSize = 13.5.sp,
                color = KinoComposeTokens.TextSecondary,
            ),
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
 * Mounts and drives [KinoComposePlayerHudOverlay] on top of the playback overlay container.
 */
internal class KinoComposePlayerHudBridge(private val activity: KinoAppHost) {
    private val state: MutableState<KinoComposePlayerTelemetryState> =
        mutableStateOf(KinoComposePlayerTelemetryState())
    private val history = ArrayDeque<Float>(24)
    private var composeView: ComposeView? = null

    fun mount(playbackLayer: FrameLayout) {
        if (!activity.isTvMode()) return
        if (composeView != null && composeView?.parent === playbackLayer) return
        com.poixtig.kino.core.KinoSettingsRepository.bind(activity.asActivity())
        val actions = KinoComposePlayerHudActions(
            onAdjustSubtitleSize = { delta ->
                val cur = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity()).subtitleSizeSp
                val next = com.poixtig.kino.core.KinoSettingsRepository.setSubtitleSizeSp(activity.asActivity(), cur + delta)
                state.value = state.value.copy(subtitleSizeSp = next)
            },
            onAdjustSubtitleBottom = { delta ->
                val cur = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity()).subtitleBottomPct
                val next = com.poixtig.kino.core.KinoSettingsRepository.setSubtitleBottomPct(activity.asActivity(), cur + delta)
                state.value = state.value.copy(subtitleBottomPct = next)
            },
            onCycleSubtitleStyle = {
                val cur = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity()).subtitleStyle
                val next = com.poixtig.kino.core.KinoSettingsRepository.setSubtitleStyle(activity.asActivity(), cur + 1)
                state.value = state.value.copy(subtitleStyleLabel = styleLabel(next))
            },
            onCloseDrawer = {
                state.value = state.value.copy(drawerVisible = false)
            },
        )
        val cv = KinoComposeHostBridge.createComposeView(activity.asActivity()) {
            KinoComposePlayerHudOverlay(state = state.value, actions = actions)
        }
        cv.isFocusable = false
        val lp = FrameLayout.LayoutParams(-1, -1, Gravity.FILL)
        playbackLayer.addView(cv, lp)
        composeView = cv
        syncPrefs()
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
        state.value = state.value.copy(
            visible = visible,
            bitrateMbps = bitrateMbps,
            bitrateHistory = history.toList(),
            resolutionLabel = resolutionLabel,
            fpsLabel = fpsLabel,
            bufferLabel = bufferLabel,
        )
    }

    fun toggleSubtitleDrawer(show: Boolean) {
        syncPrefs()
        state.value = state.value.copy(drawerVisible = show)
        composeView?.isFocusable = show
    }

    private fun syncPrefs() {
        val cfg = com.poixtig.kino.core.KinoSettingsRepository.current(activity.asActivity())
        state.value = state.value.copy(
            subtitleSizeSp = cfg.subtitleSizeSp,
            subtitleBottomPct = cfg.subtitleBottomPct,
            subtitleStyleLabel = styleLabel(cfg.subtitleStyle),
        )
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
