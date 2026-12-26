// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.PlayerBubble
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog

/**
 * Pure Jetpack Compose TV in-player menu overlay replacing [PlayerBubble] native View popups
 * across episodes, lines/quality, speed, audio tracks, subtitles, decoder, skip tools, and more.
 *
 * Uses a deterministic native [KeyEvent] index state machine via [TvRemoteDialog.onDispatchDpadKey]
 * so every playback menu highlights the active item on Frame 0 and responds on the very first DPAD
 * press regardless of Android 14 Dialog Touch Mode.
 */
internal object KinoComposePlayerBubble {

    fun showStructured(
        a: KinoAppHost,
        title: String?,
        statusBanner: String?,
        rows: List<PlayerBubble.Row>,
        initialFocusActionIndex: Int,
        action: PlayerBubble.IntAction?,
        closed: Runnable?,
        message: String?,
        onCancelBack: Runnable?,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity())
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val resolvedTitle = title?.trim().orEmpty().ifEmpty { "播放菜单" }
        dlg.diagName = "player-bubble:$resolvedTitle"

        var actionInvoked = false
        var backInvoked = false
        var focusToken: TvDialogFocusCoordinator.Token? = null

        val selectableIndices = rows.indices.filter { !rows[it].header }
        val initialRowIdx = run {
            val exact = rows.indexOfFirst { !it.header && it.actionIndex == initialFocusActionIndex }
            if (exact >= 0) {
                exact
            } else {
                val checkedIdx = rows.indexOfFirst { !it.header && it.checked }
                if (checkedIdx >= 0) checkedIdx else selectableIndices.firstOrNull() ?: 0
            }
        }
        val activeRowFlow = MutableStateFlow(initialRowIdx)

        fun triggerRow(rowIdx: Int) {
            val target = rows.getOrNull(rowIdx) ?: return
            if (target.header) return
            actionInvoked = true
            if (dlg.isShowing) dlg.dismiss()
            action?.accept(target.actionIndex)
        }

        fun closeWithBack() {
            backInvoked = true
            if (dlg.isShowing) dlg.dismiss()
        }

        dlg.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && selectableIndices.isNotEmpty()) {
                        val pos = selectableIndices.indexOf(activeRowFlow.value).let { if (it < 0) 0 else it }
                        if (pos > 0) {
                            activeRowFlow.value = selectableIndices[pos - 1]
                            Snapshot.sendApplyNotifications()
                        } else {
                            TvFocusSound.onBoundaryHit(a)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && selectableIndices.isNotEmpty()) {
                        val pos = selectableIndices.indexOf(activeRowFlow.value).let { if (it < 0) 0 else it }
                        if (pos < selectableIndices.lastIndex) {
                            activeRowFlow.value = selectableIndices[pos + 1]
                            Snapshot.sendApplyNotifications()
                        } else {
                            TvFocusSound.onBoundaryHit(a)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                        triggerRow(activeRowFlow.value)
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        closeWithBack()
                    }
                    true
                }
                else -> false
            }
        }

        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            val curActiveRow by activeRowFlow.collectAsState()
            PlayerBubbleOverlayContent(
                activity = a,
                title = resolvedTitle,
                statusBanner = statusBanner?.trim().orEmpty(),
                message = message?.trim().orEmpty(),
                rows = rows,
                activeRowIdx = curActiveRow,
                onSelectRow = { idx ->
                    activeRowFlow.value = idx
                    triggerRow(idx)
                },
            )
        }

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
    activity: KinoAppHost,
    title: String,
    statusBanner: String,
    message: String,
    rows: List<PlayerBubble.Row>,
    activeRowIdx: Int,
    onSelectRow: (Int) -> Unit,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (activeRowIdx - 2).coerceAtLeast(0),
    )

    LaunchedEffect(activeRowIdx, rows.size) {
        if (rows.isEmpty() || activeRowIdx !in rows.indices) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val isComfortablyVisible = visible.any {
            it.index == activeRowIdx &&
                it.offset >= 0 &&
                it.offset + it.size <= listState.layoutInfo.viewportEndOffset
        }
        if (!isComfortablyVisible) {
            val firstVis = visible.firstOrNull()?.index ?: 0
            val target = if (activeRowIdx < firstVis) {
                (activeRowIdx - 1).coerceAtLeast(0)
            } else {
                (activeRowIdx - 3).coerceAtLeast(0)
            }
            runCatching { listState.scrollToItem(target) }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim),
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
                            isActive = index == activeRowIdx,
                            onClick = { onSelectRow(index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerBubbleOptionRow(
    activity: KinoAppHost,
    label: String,
    checked: Boolean,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val bg = when {
        isActive -> Color.White
        checked -> Color(0x1EFFFFFF)
        else -> Color(0x12FFFFFF)
    }
    val textColor = if (isActive) Color(0xFF0A0B0F) else Color(0xE6EEF4FF)
    val borderColor = if (isActive) Color.White else Color(0x14FFFFFF)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (isActive) 2.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (checked) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (isActive) Color(0xFF0A0B0F) else Color(0xFF93C5FD)),
            )
        }
        BasicText(
            text = label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = textColor,
                fontSize = 15.sp,
                fontWeight = if (isActive || checked) FontWeight.Bold else FontWeight.Normal,
                lineHeight = 20.sp,
            ),
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            BasicText(
                text = "✓",
                style = TextStyle(
                    color = if (isActive) Color(0xFF0A0B0F) else Color(0xFF93C5FD),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
