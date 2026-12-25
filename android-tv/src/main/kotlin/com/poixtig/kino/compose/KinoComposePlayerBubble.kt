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
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.MainActivity
import com.poixtig.kino.PlayerBubble
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import kotlinx.coroutines.delay

/**
 * Pure Jetpack Compose TV in-player menu overlay replacing [PlayerBubble] native View popups
 * across episodes, lines/quality, speed, audio tracks, subtitles, decoder, skip tools, and more.
 */
internal object KinoComposePlayerBubble {

    fun showStructured(
        a: MainActivity,
        title: String?,
        statusBanner: String?,
        rows: List<PlayerBubble.Row>,
        initialFocusActionIndex: Int,
        action: PlayerBubble.IntAction?,
        closed: Runnable?,
        message: String?,
        onCancelBack: Runnable?,
    ): Dialog {
        val dlg = TvRemoteDialog(a)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var actionInvoked = false
        var backInvoked = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        var hostViewRef: ViewGroup? = null
        val windowFocusTick = mutableIntStateOf(0)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            PlayerBubbleOverlayContent(
                activity = a,
                title = title?.trim().orEmpty().ifEmpty { "播放菜单" },
                statusBanner = statusBanner?.trim().orEmpty(),
                message = message?.trim().orEmpty(),
                rows = rows,
                initialFocusActionIndex = initialFocusActionIndex,
                windowFocusTick = windowFocusTick.intValue,
                requestHostFocus = { hostViewRef?.getChildAt(0)?.requestFocus() },
                onSelectAction = { actionIdx ->
                    actionInvoked = true
                    dlg.dismiss()
                    action?.accept(actionIdx)
                },
                onBack = {
                    backInvoked = true
                    dlg.dismiss()
                },
            )
        }

        hostViewRef = cv
        cv.isFocusable = false
        cv.isFocusableInTouchMode = false
        cv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        dlg.onWindowFocusGained = {
            cv.post {
                cv.getChildAt(0)?.requestFocus()
                windowFocusTick.intValue++
            }
        }
        dlg.setOnShowListener {
            cv.post {
                cv.getChildAt(0)?.requestFocus()
                windowFocusTick.intValue++
            }
        }
        dlg.window?.let { w ->
            w.decorView.tag = "app-dialog"
            w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            closed?.run()
            if (!actionInvoked && backInvoked) {
                onCancelBack?.run()
            }
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        dlg.show()
        return dlg
    }
}

@Composable
private fun PlayerBubbleOverlayContent(
    activity: MainActivity,
    title: String,
    statusBanner: String,
    message: String,
    rows: List<PlayerBubble.Row>,
    initialFocusActionIndex: Int,
    windowFocusTick: Int,
    requestHostFocus: () -> Unit,
    onSelectAction: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberLazyListState()
    val focusIndex = remember(rows, initialFocusActionIndex) {
        val exact = rows.indexOfFirst { !it.header && it.actionIndex == initialFocusActionIndex }
        if (exact >= 0) {
            exact
        } else {
            val checkedIdx = rows.indexOfFirst { !it.header && it.checked }
            if (checkedIdx >= 0) checkedIdx else rows.indexOfFirst { !it.header }.coerceAtLeast(0)
        }
    }
    val targetFocusRequester = remember(focusIndex) { FocusRequester() }
    val anyFocused = remember { mutableStateOf(false) }
    val inputModeManager = LocalInputModeManager.current

    LaunchedEffect(focusIndex, rows.size, windowFocusTick) {
        if (rows.isNotEmpty()) {
            runCatching { listState.scrollToItem((focusIndex - 2).coerceAtLeast(0)) }
            val retryDelays = longArrayOf(16L, 64L, 150L, 280L)
            for (waitMs in retryDelays) {
                delay(waitMs)
                if (anyFocused.value) break
                runCatching {
                    requestHostFocus()
                    inputModeManager.requestInputMode(InputMode.Keyboard)
                    targetFocusRequester.requestFocus()
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.Back || ev.key == Key.Escape)
                ) {
                    onBack()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Column(
            modifier = Modifier
                .padding(end = 36.dp, top = 28.dp, bottom = 28.dp)
                .width(440.dp)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(24.dp))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(24.dp))
                .onFocusChanged { if (it.hasFocus) anyFocused.value = true }
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = "返回关闭",
                    style = TextStyle(
                        color = KinoComposeTokens.TextMuted,
                        fontSize = 12.sp,
                    ),
                )
            }

            if (statusBanner.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0x20FFFFFF))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    BasicText(
                        text = statusBanner,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = Color(0xFFD8E4F8),
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                        ),
                    )
                }
            }

            if (message.isNotEmpty()) {
                BasicText(
                    text = message,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = KinoComposeTokens.TextSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                    ),
                )
            }

            val firstActionIdx = remember(rows) { rows.indexOfFirst { !it.header } }
            val lastActionIdx = remember(rows) { rows.indexOfLast { !it.header } }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(rows) { index, row ->
                    if (row.header) {
                        BasicText(
                            text = row.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = KinoComposeTokens.TextMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = Modifier.padding(top = if (index == 0) 2.dp else 8.dp, start = 4.dp),
                        )
                    } else {
                        PlayerBubbleOptionRow(
                            activity = activity,
                            label = row.label.removePrefix("✓").trim(),
                            checked = row.checked,
                            focusRequester = if (index == focusIndex) targetFocusRequester else null,
                            forceFocusedVisual = index == focusIndex && !anyFocused.value,
                            isFirst = index == firstActionIdx,
                            isLast = index == lastActionIdx,
                            onClick = { onSelectAction(row.actionIndex) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerBubbleOptionRow(
    activity: MainActivity,
    label: String,
    checked: Boolean,
    focusRequester: FocusRequester?,
    forceFocusedVisual: Boolean = false,
    isFirst: Boolean = false,
    isLast: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val showFocused = focused || forceFocusedVisual
    val bg = when {
        showFocused -> KinoComposeTokens.FocusFillPearl
        checked -> Color(0x28FFFFFF)
        else -> Color(0x14FFFFFF)
    }
    val textColor = if (showFocused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
    val borderColor = when {
        showFocused -> Color.White
        checked -> Color(0x66FFFFFF)
        else -> Color(0x18FFFFFF)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (showFocused) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .onFocusChanged { focused = it.isFocused || it.hasFocus }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> isFirst
                    Key.DirectionDown -> isLast
                    else -> false
                }
            }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = textColor,
                fontSize = 15.sp,
                fontWeight = if (checked || showFocused) FontWeight.SemiBold else FontWeight.Normal,
                lineHeight = 20.sp,
            ),
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            BasicText(
                text = "✓",
                style = TextStyle(
                    color = if (showFocused) KinoComposeTokens.TextOnFocus else Color(0xFF93C5FD),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}
