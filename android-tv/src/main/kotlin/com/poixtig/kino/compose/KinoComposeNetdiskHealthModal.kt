// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.TvFocusSound
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.KinoNetdiskHealthChecker
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.core.KinoCoroutines
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Pure Jetpack Compose modal for netdisk account health & latency diagnostics.
 * Replaces legacy LinearLayout/Button Dialog with deterministic native DPAD focus
 * and lifecycle-cancelled [KinoCoroutines] probing.
 */
internal object KinoComposeNetdiskHealthModal {
    fun show(a: KinoAppHost) {
        if (!a.isHostAlive()) return

        val loadingState = mutableStateOf(true)
        val reportsState = mutableStateOf<List<KinoNetdiskHealthChecker.DriveReport>>(emptyList())
        // 0 = 重新体检, 1 = 关闭 (default focus on 关闭)
        val activeBtn = mutableIntStateOf(1)
        var probeJob: Job? = null

        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.diagName = "netdisk-health"
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        fun runProbe() {
            probeJob?.cancel()
            loadingState.value = true
            probeJob = KinoCoroutines.launchIo {
                val reports = KinoNetdiskHealthChecker.probeAll(a.appContext)
                if (a.isHostAlive() && dlg.isShowing) {
                    KinoCoroutines.onMain {
                        if (a.isHostAlive() && dlg.isShowing) {
                            reportsState.value = reports
                            loadingState.value = false
                        }
                    }
                }
            }
        }

        dlg.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) activeBtn.intValue = 0
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) activeBtn.intValue = 1
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        if (activeBtn.intValue == 0) runProbe() else TvDialogFocusCoordinator.safeDismiss(dlg)
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP) TvDialogFocusCoordinator.safeDismiss(dlg)
                    true
                }
                else -> false
            }
        }

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            NetdiskHealthModalContent(
                loading = loadingState.value,
                reports = reportsState.value,
                activeBtnIndex = activeBtn.intValue,
                onRetry = { runProbe() },
                onClose = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.window?.let { w ->
            w.decorView.tag = "app-dialog"
            w.setWindowAnimations(0)
            w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.setOnDismissListener {
            probeJob?.cancel()
            TvDialogFocusCoordinator.release(focusToken)
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        runProbe()
    }
}

@Composable
private fun NetdiskHealthModalContent(
    loading: Boolean,
    reports: List<KinoNetdiskHealthChecker.DriveReport>,
    activeBtnIndex: Int,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim),
        contentAlignment = Alignment.Center,
    ) {
        val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .widthIn(min = 500.dp, max = 580.dp)
                .heightIn(max = maxModalHeight)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(
                text = "网盘账号一键体检与测速",
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            BasicText(
                text = "并行检测夸克 / UC / 百度 Cookie 有效性、会员状态与接口首字节延迟",
                style = TextStyle(
                    color = KinoComposeTokens.TextSecondary,
                    fontSize = 13.sp,
                ),
            )

            if (loading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(KinoComposeTokens.SurfaceChipRest)
                        .padding(horizontal = 14.dp, vertical = 16.dp),
                ) {
                    BasicText(
                        text = "正在并行检测夸克、UC、百度网盘节点，请稍候...",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 14.sp,
                        ),
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (r in reports) {
                        val badgeBg = when {
                            !r.loggedIn -> KinoComposeTokens.SurfaceChipRest
                            r.valid -> KinoComposeTokens.LiquidGlassButtonPrimary
                            else -> KinoComposeTokens.StatusWarningSurface
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(badgeBg)
                                .border(1.dp, KinoComposeTokens.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BasicText(
                                text = "${r.displayName}  ·  ${r.tierLabel}",
                                style = TextStyle(
                                    color = KinoComposeTokens.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            BasicText(
                                text = r.detail,
                                style = TextStyle(
                                    color = KinoComposeTokens.TextSecondary,
                                    fontSize = 12.5.sp,
                                ),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HealthActionPill(
                    label = "重新体检",
                    focused = activeBtnIndex == 0,
                    onClick = onRetry,
                    modifier = Modifier.padding(end = 10.dp),
                )
                HealthActionPill(
                    label = "关闭",
                    focused = activeBtnIndex == 1,
                    onClick = onClose,
                )
            }
        }
    }
}

@Composable
private fun HealthActionPill(
    label: String,
    focused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.LiquidGlassButtonRest
    val border = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderElevated
    val textColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
    val soundHost = LocalContext.current as? KinoAppHost
    val onClickWithSound: () -> Unit = {
        TvFocusSound.onConfirmKey(soundHost)
        onClick()
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(if (focused) 1.5.dp else 1.dp, border, RoundedCornerShape(999.dp))
            .tvConfirmKey(onClick = onClickWithSound)
            .focusable()
            .clickable(onClick = onClickWithSound)
            .padding(horizontal = 20.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = textColor,
                fontSize = 13.5.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            ),
        )
    }
}
