// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
internal data class KinoComposeUpdateUiState(
    val heroVersionTitle: String,
    val heroMetaSubtitle: String,
    val statusText: String,
    val showProgress: Boolean,
    val progressPercent: Int,
    val primaryButtonLabel: String,
    val showSecondaryButton: Boolean,
    val secondaryButtonLabel: String,
    val notesHeading: String,
    val notesCountBadge: String,
    val notesItems: List<String>,
    val viewAllNotesLabel: String,
    val modeLabel: String,
    val channelLabel: String,
)

/**
 * Phase A flagship Jetpack Compose TV screen: Software Update Center.
 * Pure Apple TV+ x Infuse obsidian glass aesthetic, zero brand text/logo, zero shadow blooming,
 * physics-spring D-pad focus, and tabular numeral progress/version readouts.
 */
@Composable
internal fun KinoComposeUpdateScreen(
    state: KinoComposeUpdateUiState,
    onPrimaryClick: () -> Unit,
    onSecondaryClick: () -> Unit,
    onViewAllNotesClick: () -> Unit,
    onModeClick: () -> Unit,
    onInstallClick: () -> Unit,
    onChannelClick: () -> Unit,
) {
    val primaryFocusRequester = remember { FocusRequester() }
    val anyFocused = remember { mutableStateOf(false) }
    val inputModeManager = LocalInputModeManager.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(windowFocused) {
        if (!windowFocused || anyFocused.value) return@LaunchedEffect
        runCatching { inputModeManager.requestInputMode(InputMode.Keyboard) }
        primaryFocusRequester.requestFocusFrameSynced(maxFrames = 6)
    }

    val panelShape = RoundedCornerShape(20.dp)
    val pillShape = RoundedCornerShape(999.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { anyFocused.value = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyFocused.value }) {
                runCatching { inputModeManager.requestInputMode(InputMode.Keyboard) }
                runCatching { primaryFocusRequester.requestFocus(); true }.getOrDefault(false)
            }
            .padding(horizontal = 56.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        // Top Header Bar (zero logo, zero brand text)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = "软件更新",
                style = TextStyle(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = KinoComposeTokens.TextPrimary,
                ),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(pillShape)
                    .background(KinoComposeTokens.GlassMid, pillShape)
                    .border(1.dp, KinoComposeTokens.StrokeSpecular, pillShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                BasicText(
                    text = "镜像站优先 · 自动校验签名",
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = KinoComposeTokens.TextPrimary,
                    ),
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Main Two-Column Living-Room Dashboard
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(276.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Left Column: Version Status, Spring Progress & Actions
            Column(
                modifier = Modifier
                    .weight(1.05f)
                    .fillMaxHeight()
                    .clip(panelShape)
                    .background(KinoComposeTokens.LiquidGlassPanelBrush, panelShape)
                    .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, panelShape)
                    .padding(20.dp),
            ) {
                BasicText(
                    text = state.heroVersionTitle,
                    style = KinoComposeTokens.TabularTitle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                BasicText(
                    text = state.heroMetaSubtitle,
                    style = TextStyle(
                        fontSize = 12.5.sp,
                        color = KinoComposeTokens.TextSecondary,
                        fontFeatureSettings = "tnum",
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(modifier = Modifier.height(14.dp))

                BasicText(
                    text = state.statusText,
                    style = TextStyle(
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = KinoComposeTokens.TextPrimary,
                        fontFeatureSettings = "tnum",
                    ),
                )

                AnimatedVisibility(
                    visible = state.showProgress,
                    enter = fadeIn(),
                    exit = fadeOut(),
                ) {
                    val targetFraction = (state.progressPercent.coerceIn(0, 100) / 100f).coerceAtLeast(0.02f)
                    val animatedFraction = animateFloatAsState(
                        targetValue = targetFraction,
                        animationSpec = if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) snap() else spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessLow,
                        ),
                        label = "downloadProgress",
                    ).value
                    Column(modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText(
                                text = "下载进度",
                                style = TextStyle(fontSize = 12.sp, color = KinoComposeTokens.TextSecondary),
                                modifier = Modifier.weight(1f),
                            )
                            BasicText(
                                text = "${state.progressPercent.coerceIn(0, 100)}%",
                                style = TextStyle(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = KinoComposeTokens.TextPrimary,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(pillShape)
                                .background(KinoComposeTokens.GlassHigh, pillShape),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(animatedFraction)
                                    .fillMaxHeight()
                                    .clip(pillShape)
                                    .background(KinoComposeTokens.FocusFillPearl, pillShape),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvObsidianFocusSurface(
                        onClick = onPrimaryClick,
                        modifier = Modifier.weight(1.35f).height(46.dp),
                        focusRequester = primaryFocusRequester,
                        restColor = KinoComposeTokens.GlassMid,
                        restStroke = KinoComposeTokens.StrokeSpecular,
                        focusScale = 1.03f,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) { focused ->
                        BasicText(
                            text = state.primaryButtonLabel,
                            style = TextStyle(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (state.showSecondaryButton) {
                        TvObsidianFocusSurface(
                            onClick = onSecondaryClick,
                            modifier = Modifier.weight(0.95f).height(46.dp),
                            restColor = KinoComposeTokens.GlassLow,
                            restStroke = KinoComposeTokens.StrokeHairline,
                            focusScale = 1.025f,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) { focused ->
                            BasicText(
                                text = state.secondaryButtonLabel,
                                style = TextStyle(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Right Column: Compact Changelog Card
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(panelShape)
                    .background(KinoComposeTokens.LiquidGlassPanelBrush, panelShape)
                    .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, panelShape)
                    .padding(20.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(
                        text = state.notesHeading,
                        style = TextStyle(
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state.notesCountBadge.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(KinoComposeTokens.GlassMid, pillShape)
                                .border(1.dp, KinoComposeTokens.StrokeHairline, pillShape)
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                        ) {
                            BasicText(
                                text = state.notesCountBadge,
                                style = TextStyle(
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = KinoComposeTokens.TextSecondary,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    state.notesItems.forEach { item ->
                        BasicText(
                            text = item,
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                TvObsidianFocusSurface(
                    onClick = onViewAllNotesClick,
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    focusScale = 1.02f,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) { focused ->
                    BasicText(
                        text = state.viewAllNotesLabel,
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Bottom Settings Strip (3 Obsidian Spring-Focus Cells)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UpdateStripCell(
                title = "自动检查更新",
                value = state.modeLabel,
                onClick = onModeClick,
                modifier = Modifier.weight(1.1f),
            )
            UpdateStripCell(
                title = "安装本地安装包",
                value = "立即安装 ›",
                onClick = onInstallClick,
                modifier = Modifier.weight(1f),
            )
            UpdateStripCell(
                title = "更新通道",
                value = state.channelLabel,
                onClick = onChannelClick,
                modifier = Modifier.weight(0.95f),
            )
        }
    }
}

@Composable
private fun UpdateStripCell(
    title: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        modifier = modifier.height(48.dp),
        cornerRadius = 14.dp,
        restColor = KinoComposeTokens.GlassLow,
        restStroke = KinoComposeTokens.StrokeHairline,
        focusScale = 1.025f,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) { focused ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = title,
                style = TextStyle(
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                ),
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.width(8.dp))
            BasicText(
                text = value,
                style = TextStyle(
                    fontSize = 12.5.sp,
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
