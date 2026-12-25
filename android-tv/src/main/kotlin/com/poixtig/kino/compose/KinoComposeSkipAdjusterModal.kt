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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.core.KinoPlaybackHost
import com.poixtig.kino.PlaybackControls
import com.poixtig.kino.PlaybackDialogs
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog

/**
 * Pure Jetpack Compose TV Intro/Outro Skip Adjuster Modal replacing
 * [PlaybackDialogs.showSkipAdjuster] native View inflation on Android TV.
 * Uses deterministic 2D native [TvRemoteDialog.onDispatchDpadKey] state machine
 * for instant frame-0 white-pill focus and zero FocusRequester/delay races.
 */
internal object KinoComposeSkipAdjusterModal {

    private val STEP_ITEMS = listOf(-15 to "-15s", -5 to "-5s", 5 to "+5s", 15 to "+15s")
    private val PRESET_ITEMS = listOf(0 to "关闭", 60 to "1 分钟", 90 to "1 分 30 秒", 120 to "2 分钟", 150 to "2 分 30 秒")

    fun show(
        a: KinoPlaybackHost,
        site: Cms.Site,
        video: Cms.Video,
        intro: Boolean,
        currentPlayerPosMs: Int,
        currentPlayerDurMs: Int,
        onChanged: Runnable?,
    ): Dialog {
        val savedSec = if (intro) {
            a.getVideoSkipSeconds(site, video, true)
        } else {
            a.getVideoSkipSeconds(site, video, false)
        }
        val captureSec = PlaybackControls.captureSkipSecondsFromPlayback(
            intro,
            currentPlayerPosMs,
            currentPlayerDurMs,
        )
        val hasCapture = captureSec > 0
        val actionRowIdx = if (hasCapture) 3 else 2

        val secState = mutableIntStateOf(savedSec.coerceIn(0, 600))
        // Default focus on "保存生效" (actionRowIdx, col 0) on frame 0
        val focusRow = mutableIntStateOf(actionRowIdx)
        val focusCol = mutableIntStateOf(0)

        fun rowSize(row: Int): Int = when {
            row == 0 -> STEP_ITEMS.size
            row == 1 -> PRESET_ITEMS.size
            hasCapture && row == 2 -> 1
            else -> 2
        }

        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-skip-adjuster"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        fun applySave() {
            a.setVideoSkipSeconds(site, video, intro, secState.intValue)
            dlg.dismiss()
            onChanged?.run()
        }

        dlg.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        val c = focusCol.intValue
                        if (c > 0) focusCol.intValue = c - 1
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        val maxC = rowSize(focusRow.intValue) - 1
                        if (focusCol.intValue < maxC) focusCol.intValue = focusCol.intValue + 1
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        val r = focusRow.intValue
                        if (r > 0) {
                            val nextR = r - 1
                            focusRow.intValue = nextR
                            focusCol.intValue = focusCol.intValue.coerceAtMost(rowSize(nextR) - 1)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        val r = focusRow.intValue
                        if (r < actionRowIdx) {
                            val nextR = r + 1
                            focusRow.intValue = nextR
                            focusCol.intValue = focusCol.intValue.coerceAtMost(rowSize(nextR) - 1)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        TvFocusSound.onConfirmKey(a)
                        val r = focusRow.intValue
                        val c = focusCol.intValue
                        when {
                            r == 0 -> {
                                val delta = STEP_ITEMS.getOrNull(c)?.first ?: 0
                                secState.intValue = (secState.intValue + delta).coerceIn(0, 600)
                            }
                            r == 1 -> {
                                val preset = PRESET_ITEMS.getOrNull(c)?.first ?: 0
                                secState.intValue = preset
                            }
                            hasCapture && r == 2 -> {
                                secState.intValue = captureSec.coerceIn(0, 600)
                            }
                            r == actionRowIdx && c == 0 -> applySave()
                            else -> dlg.dismiss()
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP) dlg.dismiss()
                    true
                }
                else -> false
            }
        }

        a.attachPlaybackSubmenuDialog(dlg)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            SkipAdjusterContent(
                intro = intro,
                sec = secState.intValue,
                captureSec = captureSec,
                focusRow = focusRow.intValue,
                focusCol = focusCol.intValue,
                actionRowIdx = actionRowIdx,
                onUpdateSec = { nextSec -> secState.intValue = nextSec.coerceIn(0, 600) },
                onSave = { applySave() },
                onClose = { dlg.dismiss() },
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
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            a.detachPlaybackSubmenuDialog(dlg)
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        dlg.show()
        return dlg
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SkipAdjusterContent(
        intro: Boolean,
        sec: Int,
        captureSec: Int,
        focusRow: Int,
        focusCol: Int,
        actionRowIdx: Int,
        onUpdateSec: (Int) -> Unit,
        onSave: () -> Unit,
        onClose: () -> Unit,
    ) {
        fun formatSec(s: Int): String =
            if (s <= 0) "关闭（0 秒）" else String.format("%d 分 %02d 秒（%ds）", s / 60, s % 60, s)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x9E000000)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 500.dp, max = 560.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xF511131A))
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(24.dp))
                    .padding(horizontal = 26.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                BasicText(
                    text = if (intro) "跳过片头设置" else "跳过片尾设置",
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                BasicText(
                    text = "当前设定：${formatSec(sec)}",
                    style = TextStyle(
                        color = Color(0xFF93C5FD),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    STEP_ITEMS.forEachIndexed { colIdx, (delta, lbl) ->
                        TvComposeFilterChip(
                            label = lbl,
                            selected = false,
                            forceFocusedVisual = focusRow == 0 && focusCol == colIdx,
                            onClick = { onUpdateSec(sec + delta) },
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PRESET_ITEMS.forEachIndexed { colIdx, (preset, lbl) ->
                        TvComposeFilterChip(
                            label = lbl,
                            selected = sec == preset,
                            forceFocusedVisual = focusRow == 1 && focusCol == colIdx,
                            onClick = { onUpdateSec(preset) },
                        )
                    }
                }

                if (captureSec > 0) {
                    TvComposeFilterChip(
                        label = if (intro) {
                            "设为当前进度（${captureSec}s）"
                        } else {
                            "设为当前剩余时长（${captureSec}s）"
                        },
                        selected = sec == captureSec,
                        forceFocusedVisual = focusRow == 2 && focusCol == 0,
                        onClick = { onUpdateSec(captureSec) },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvComposeFilterChip(
                        label = "保存生效",
                        selected = true,
                        forceFocusedVisual = focusRow == actionRowIdx && focusCol == 0,
                        onClick = onSave,
                    )
                    TvComposeFilterChip(
                        label = "取消",
                        selected = false,
                        forceFocusedVisual = focusRow == actionRowIdx && focusCol == 1,
                        onClick = onClose,
                    )
                }
            }
        }
    }
}
