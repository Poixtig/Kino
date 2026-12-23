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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.MainActivity
import com.poixtig.kino.PlaybackControls
import com.poixtig.kino.PlaybackDialogs
import com.poixtig.kino.TvDialogFocusCoordinator
import kotlinx.coroutines.delay

/**
 * Pure Jetpack Compose TV Intro/Outro Skip Adjuster Modal replacing
 * [PlaybackDialogs.showSkipAdjuster] native View inflation on Android TV.
 */
internal object KinoComposeSkipAdjusterModal {

    fun show(
        a: MainActivity,
        site: Cms.Site,
        video: Cms.Video,
        intro: Boolean,
        currentPlayerPosMs: Int,
        currentPlayerDurMs: Int,
        onChanged: Runnable?,
    ): Dialog {
        val savedSec = if (intro) {
            PlaybackDialogs.getVideoIntro(a, site, video)
        } else {
            PlaybackDialogs.getVideoOutro(a, site, video)
        }
        val captureSec = PlaybackControls.captureSkipSecondsFromPlayback(
            intro,
            currentPlayerPosMs,
            currentPlayerDurMs,
        )

        val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val owner = a.playbackControls
        if (owner != null) {
            owner.activeDialog?.dismiss()
            owner.activeDialog = dlg
            owner.dialogOpen = true
            owner.hideButtonTooltip(true)
            a.hideControls?.let { a.ui.removeCallbacks(it) }
        }

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            SkipAdjusterContent(
                intro = intro,
                initialSec = savedSec,
                captureSec = captureSec,
                onSave = { nextSec ->
                    PlaybackDialogs.setVideoSkip(a, site, video, intro, nextSec)
                    dlg.dismiss()
                    onChanged?.run()
                },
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
            if (owner != null && owner.activeDialog === dlg) {
                owner.activeDialog = null
                owner.dialogOpen = false
                a.scheduleHide()
                if (a.controlsVisible) owner.restoreToolbarFocusAfterSubmenu()
            }
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        dlg.show()
        return dlg
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkipAdjusterContent(
    intro: Boolean,
    initialSec: Int,
    captureSec: Int,
    onSave: (Int) -> Unit,
    onClose: () -> Unit,
) {
    var sec by remember { mutableIntStateOf(initialSec.coerceIn(0, 600)) }
    val saveFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(60)
        try {
            saveFocus.requestFocus()
        } catch (_: Throwable) {
        }
    }

    fun formatSec(s: Int): String =
        if (s <= 0) "关闭（0 秒）" else String.format("%d 分 %02d 秒（%ds）", s / 60, s % 60, s)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x9E000000))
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
                listOf(-15 to "-15s", -5 to "-5s", 5 to "+5s", 15 to "+15s").forEach { (delta, lbl) ->
                    TvComposeFilterChip(
                        label = lbl,
                        selected = false,
                        onClick = { sec = (sec + delta).coerceIn(0, 600) },
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(0 to "关闭", 60 to "1 分钟", 90 to "1 分 30 秒", 120 to "2 分钟", 150 to "2 分 30 秒").forEach { (preset, lbl) ->
                    TvComposeFilterChip(
                        label = lbl,
                        selected = sec == preset,
                        onClick = { sec = preset },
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
                    onClick = { sec = captureSec.coerceIn(0, 600) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvComposeFilterChip(
                    label = "保存生效",
                    selected = true,
                    focusRequester = saveFocus,
                    onClick = { onSave(sec) },
                )
                TvComposeFilterChip(
                    label = "取消",
                    selected = false,
                    onClick = onClose,
                )
            }
        }
    }
}
