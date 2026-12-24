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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.MainActivity
import com.poixtig.kino.PlaybackControls
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import kotlinx.coroutines.delay

/**
 * Dedicated TV Episode Picker modal:
 * 1. Auto-focuses the current episode (or episode 1 if none) immediately on open.
 * 2. No Cancel/Close button — closes cleanly via Back key.
 * 3. Displays the exact number of episodes in the active line, keeping focus strictly inside
 *    the episode grid.
 * 4. Hard-clamps D-pad focus at top/bottom/left/right boundaries with [clipToBounds] and zero
 *    flashing top mask or content overflow.
 */
internal object KinoComposeEpisodePickerModal {

    fun show(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        line: Cms.Line,
        initialEpisodeIndex: Int,
        onDismiss: Runnable?,
    ): Dialog {
        val episodes = line.episodes ?: emptyList()
        val safeInitial = if (initialEpisodeIndex in episodes.indices) initialEpisodeIndex else 0

        val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null

        val cv = KinoComposeHostBridge.createComposeView(a) {
            EpisodePickerModalContent(
                activity = a,
                title = line.name?.trim().orEmpty().ifEmpty { "选集" },
                episodes = episodes,
                currentIndex = safeInitial,
                onSelectEpisode = { idx ->
                    val target = episodes.getOrNull(idx) ?: return@EpisodePickerModalContent
                    dlg.dismiss()
                    try {
                        target.media?.remove("_isoPlaylistId")
                        target.media?.remove("_isoPlaylistLabel")
                    } catch (_: Throwable) {
                    }
                    if (a.playbackControls != null && a.playbackControls?.video === video) {
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        a.changeEpisode(site, video, line, target, 0)
                    } else {
                        a.open(
                            MainActivity.Screen {
                                a.play(site, video, line, target, 0)
                            },
                            false,
                        )
                    }
                },
                onBack = {
                    if (dlg.isShowing) dlg.dismiss()
                },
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
            onDismiss?.run()
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        dlg.show()
        return dlg
    }
}

@Composable
private fun EpisodePickerModalContent(
    activity: MainActivity,
    title: String,
    episodes: List<Cms.Episode>,
    currentIndex: Int,
    onSelectEpisode: (Int) -> Unit,
    onBack: () -> Unit,
) {
    val total = episodes.size
    val columns = when {
        total <= 6 -> total.coerceAtLeast(1)
        total <= 12 -> 4
        else -> 5
    }
    val totalRows = if (total == 0) 0 else (total + columns - 1) / columns
    val safeTarget = if (total > 0) currentIndex.coerceIn(0, total - 1) else -1
    val gridState = rememberLazyGridState()
    val targetRequester = remember(safeTarget, total) { FocusRequester() }

    LaunchedEffect(safeTarget, total) {
        if (safeTarget in 0 until total) {
            // Scroll the target row cleanly into view, then land focus directly on the active episode
            val targetRowStart = (safeTarget / columns) * columns
            val scrollIdx = (targetRowStart - columns).coerceAtLeast(0)
            runCatching { gridState.scrollToItem(scrollIdx) }
            delay(28L)
            val focused = runCatching {
                targetRequester.requestFocus()
                true
            }.getOrDefault(false)
            if (!focused) {
                delay(64L)
                runCatching { targetRequester.requestFocus() }
            }
        }
    }

    val screenH = LocalConfiguration.current.screenHeightDp
    val maxPanelH = (screenH * 0.78f).coerceAtLeast(280f).dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x8804060C))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onBack,
            )
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyDown) {
                        true
                    } else if (ev.type == KeyEventType.KeyUp) {
                        onBack()
                        true
                    } else {
                        false
                    }
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 480.dp, max = 760.dp)
                .heightIn(max = maxPanelH)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF5111520))
                .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(22.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = "$title · 共 $total 集",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = "按返回键关闭",
                    style = TextStyle(
                        color = KinoComposeTokens.TextMuted,
                        fontSize = 12.sp,
                    ),
                )
            }

            if (total == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "暂无可选剧集",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 15.sp,
                        ),
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clipToBounds(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(episodes, key = { idx, _ -> idx }) { idx, ep ->
                        val row = idx / columns
                        val col = idx % columns
                        val isFirstRow = row == 0
                        val isLastRow = row == totalRows - 1
                        val isFirstCol = col == 0
                        val isLastCol = col == columns - 1 || idx == total - 1
                        val label = ep.name?.trim().orEmpty().ifEmpty { "第 ${idx + 1} 集" }

                        EpisodeGridCell(
                            activity = activity,
                            label = label,
                            isCurrent = idx == safeTarget,
                            focusRequester = if (idx == safeTarget) targetRequester else null,
                            isFirstRow = isFirstRow,
                            isLastRow = isLastRow,
                            isFirstCol = isFirstCol,
                            isLastCol = isLastCol,
                            onClick = { onSelectEpisode(idx) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeGridCell(
    activity: MainActivity,
    label: String,
    isCurrent: Boolean,
    focusRequester: FocusRequester?,
    isFirstRow: Boolean,
    isLastRow: Boolean,
    isFirstCol: Boolean,
    isLastCol: Boolean,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = tween(100, easing = FastOutSlowInEasing),
        label = "epCellScale",
    )
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        isCurrent -> Color(0x2EFFFFFF)
        else -> Color(0x16FFFFFF)
    }
    val stroke = when {
        focused -> Color.White
        isCurrent -> Color(0x70FFFFFF)
        else -> Color(0x1EFFFFFF)
    }
    val textColor = if (focused) KinoComposeTokens.TextOnFocus else Color.White

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(if (focused) 1.5.dp else 1.dp, stroke, RoundedCornerShape(12.dp))
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.key) {
                    Key.DirectionUp -> isFirstRow
                    Key.DirectionDown -> isLastRow
                    Key.DirectionLeft -> isFirstCol
                    Key.DirectionRight -> isLastCol
                    else -> false
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .padding(horizontal = 10.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = if (isCurrent) "● $label" else label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = textColor,
                fontSize = 14.sp,
                fontWeight = if (focused || isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center,
            ),
        )
    }
}
