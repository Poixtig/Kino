// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.PlayerBubble
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.delay

/**
 * Pure Jetpack Compose TV in-player menu overlay using native Compose TV focus
 * (matching [KinoComposeScrapeModal]) so every single short DPAD tap moves focus
 * immediately on Android 14 TV without dialog redraw throttling.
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

        fun triggerRow(rowIdx: Int) {
            val target = rows.getOrNull(rowIdx) ?: return
            if (target.header) return
            actionInvoked = true
            if (dlg.isShowing) dlg.dismiss()
            action?.accept(target.actionIndex)
        }

        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            PlayerBubbleOverlayContent(
                activity = a,
                title = resolvedTitle,
                statusBanner = statusBanner?.trim().orEmpty(),
                message = message?.trim().orEmpty(),
                rows = rows,
                initialRowIdx = initialRowIdx,
                onSelectRow = { idx -> triggerRow(idx) },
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
        KinoComposeHostBridge.attachToDialog(a.asActivity(), dlg, cv)
        dlg.window?.let { w ->
            w.decorView.tag = "app-dialog"
            w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.onWindowFocusGained = {
            cv.post { cv.getChildAt(0)?.requestFocus() }
        }
        dlg.setOnShowListener {
            cv.post { cv.getChildAt(0)?.requestFocus() }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            closed?.run()
            if (!actionInvoked) {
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
    initialRowIdx: Int,
    onSelectRow: (Int) -> Unit,
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (initialRowIdx - 2).coerceAtLeast(0),
    )
    val initialFocusRequester = remember { FocusRequester() }

    LaunchedEffect(rows.size, initialRowIdx) {
        if (rows.isNotEmpty() && initialRowIdx in rows.indices) {
            delay(40)
            runCatching { initialFocusRequester.requestFocus() }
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
                            label = row.label.trimStart('✓', '●', '•', ' '),
                            checked = row.checked,
                            focusRequester = if (index == initialRowIdx) initialFocusRequester else null,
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
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var isFocused by remember { mutableStateOf(false) }
    val bg = when {
        isFocused -> Color.White
        checked -> Color(0x1EFFFFFF)
        else -> Color(0x12FFFFFF)
    }
    val textColor = if (isFocused) Color(0xFF0A0B0F) else Color(0xE6EEF4FF)
    val borderColor = if (isFocused) Color.White else Color(0x14FFFFFF)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (isFocused) 2.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .onFocusChanged { isFocused = it.isFocused || it.hasFocus }
            .tvConfirmKey(onClick = {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            })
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
                    .background(if (isFocused) Color(0xFF0A0B0F) else Color(0xFF93C5FD)),
            )
        }
        BasicText(
            text = label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = textColor,
                fontSize = 15.sp,
                fontWeight = if (isFocused || checked) FontWeight.Bold else FontWeight.Normal,
                lineHeight = 20.sp,
            ),
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            BasicText(
                text = "✓",
                style = TextStyle(
                    color = if (isFocused) Color(0xFF0A0B0F) else Color(0xFF93C5FD),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}
