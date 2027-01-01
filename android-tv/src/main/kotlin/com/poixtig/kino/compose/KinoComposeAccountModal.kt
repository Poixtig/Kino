// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import com.poixtig.kino.MotionTokens
import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.AccountPanel
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoLibraryHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import androidx.compose.ui.focus.focusRestorer

/**
 * Pure Jetpack Compose TV modal for [AccountPanel] (11 cloud netdisks, live login status badges,
 * direct QR / UC TV dual-mode 扫码② routing, and LAN companion entry).
 * Uses deterministic 2-zone native [TvRemoteDialog.onDispatchDpadKey] focus with frame-0 highlight
 * and LazyGridState auto-scroll (zero FocusRequester/delay races).
 */
internal object KinoComposeAccountModal {

    private const val GRID_COLUMNS = 3

    fun show(a: KinoLibraryHost): Dialog {
        a.workerExecutor.execute {
            try {
                a.armLanAccountBridge()
            } catch (_: Throwable) {
            }
        }

        val drives = AccountPanel.DRIVES.toList()
        val refreshTick = mutableIntStateOf(0)
        // focusZone: 0 = header chips (0: 手机局域网配置, 1: 关闭), 1 = drive grid
        val focusZone = mutableIntStateOf(if (drives.isNotEmpty()) 1 else 0)
        val headerIdx = mutableIntStateOf(0)
        val gridIdx = mutableIntStateOf(0)

        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-account"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        fun triggerDrive(spec: AccountPanel.DriveSpec) {
            a.showDriveAccountMenu(spec) { refreshTick.intValue++ }
        }

        fun openLanRemote() {
            a.showNetdiskRemoteConfig { refreshTick.intValue++ }
        }

        dlg.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (focusZone.intValue == 0) {
                            if (headerIdx.intValue > 0) headerIdx.intValue = 0
                        } else {
                            val idx = gridIdx.intValue
                            if (idx % GRID_COLUMNS > 0) gridIdx.intValue = idx - 1
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (focusZone.intValue == 0) {
                            if (headerIdx.intValue < 1) headerIdx.intValue = 1
                        } else {
                            val idx = gridIdx.intValue
                            if (idx % GRID_COLUMNS < GRID_COLUMNS - 1 && idx + 1 < drives.size) {
                                gridIdx.intValue = idx + 1
                            }
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (focusZone.intValue == 1) {
                            val idx = gridIdx.intValue
                            if (idx >= GRID_COLUMNS) {
                                gridIdx.intValue = idx - GRID_COLUMNS
                            } else {
                                focusZone.intValue = 0
                                headerIdx.intValue = if (idx >= GRID_COLUMNS - 1) 1 else 0
                            }
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (focusZone.intValue == 0) {
                            if (drives.isNotEmpty()) {
                                focusZone.intValue = 1
                                gridIdx.intValue = if (headerIdx.intValue == 0) {
                                    0
                                } else {
                                    (GRID_COLUMNS - 1).coerceAtMost(drives.lastIndex)
                                }
                            }
                        } else if (drives.isNotEmpty()) {
                            val idx = gridIdx.intValue
                            val next = idx + GRID_COLUMNS
                            if (next < drives.size) {
                                gridIdx.intValue = next
                            } else if (idx / GRID_COLUMNS < (drives.size - 1) / GRID_COLUMNS) {
                                gridIdx.intValue = drives.lastIndex
                            }
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        TvFocusSound.onConfirmKey(a)
                        if (focusZone.intValue == 0) {
                            if (headerIdx.intValue == 0) openLanRemote() else TvDialogFocusCoordinator.safeDismiss(dlg)
                        } else {
                            drives.getOrNull(gridIdx.intValue)?.let { triggerDrive(it) }
                        }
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
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val tick = refreshTick.intValue
            val statuses = remember(tick) {
                drives.associate { spec ->
                    spec.key to a.isDriveAccountLoggedIn(spec.key)
                }
            }
            AccountModalContent(
                activity = a,
                drives = drives,
                loggedInMap = statuses,
                focusZone = focusZone.intValue,
                headerIdx = headerIdx.intValue,
                gridIdx = gridIdx.intValue,
                onClickDrive = { idx, spec ->
                    focusZone.intValue = 1
                    gridIdx.intValue = idx
                    triggerDrive(spec)
                },
                onOpenLanRemote = {
                    focusZone.intValue = 0
                    headerIdx.intValue = 0
                    openLanRemote()
                },
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAccountDialog(dlg)
            focusToken?.restore()
        }
        a.registerActiveAccountDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "account-panel-compose")
        TvDialogFocusCoordinator.safeShow(dlg)
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = 5894
            }
        }
        return dlg
    }
}

@Composable
private fun AccountModalContent(
    activity: KinoAppHost,
    drives: List<AccountPanel.DriveSpec>,
    loggedInMap: Map<String, Boolean>,
    focusZone: Int,
    headerIdx: Int,
    gridIdx: Int,
    onClickDrive: (Int, AccountPanel.DriveSpec) -> Unit,
    onOpenLanRemote: () -> Unit,
    onDismiss: () -> Unit,
) {
    val loggedCount = remember(loggedInMap) { loggedInMap.values.count { it } }
    val gridState = rememberLazyGridState()

    LaunchedEffect(focusZone, gridIdx) {
        if (focusZone == 1 && gridIdx in drives.indices) {
            gridState.kinoScrollToItem(gridIdx)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        text = "网盘账号中心",
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = "已登录 $loggedCount / ${drives.size} 个网盘 · 确认键扫码登录或管理凭证",
                        style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.sp),
                    )
                }
                TvComposeFilterChip(
                    label = "手机局域网配置",
                    selected = false,
                    forceFocusedVisual = focusZone == 0 && headerIdx == 0,
                    onClick = onOpenLanRemote,
                )
                TvComposeFilterChip(
                    label = "关闭",
                    selected = false,
                    forceFocusedVisual = focusZone == 0 && headerIdx == 1,
                    onClick = onDismiss,
                )
            }

            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
            ) {
                itemsIndexed(drives, key = { _, d -> d.key }, contentType = { _, _ -> "account-drive-row" }) { idx, spec ->
                    val loggedIn = loggedInMap[spec.key] == true
                    AccountDriveCard(
                        activity = activity,
                        spec = spec,
                        loggedIn = loggedIn,
                        focused = focusZone == 1 && gridIdx == idx,
                        onClick = { onClickDrive(idx, spec) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountDriveCard(
    activity: KinoAppHost,
    spec: AccountPanel.DriveSpec,
    loggedIn: Boolean,
    focused: Boolean,
    onClick: () -> Unit,
) {
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = if (weakGpu) snap() else tween(durationMillis = MotionTokens.DURATION_MICRO_MS, easing = FastOutSlowInEasing),
        label = "accountDriveScale",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
            }
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    focused -> KinoComposeTokens.SurfaceGlassHigh
                    loggedIn -> Color(0x2222C55E)
                    else -> KinoComposeTokens.SurfaceGlassLow
                },
            )
            .border(
                width = if (focused) 1.6.dp else 1.dp,
                color = when {
                    focused -> KinoComposeTokens.FocusRimWhite
                    loggedIn -> Color(0x7722C55E)
                    else -> KinoComposeTokens.StrokeHairline
                },
                shape = RoundedCornerShape(16.dp),
            )
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(activity)
                    onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(
                text = spec.providerName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
                style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 15.5.sp, fontWeight = FontWeight.Bold),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (loggedIn) KinoComposeTokens.StatusSuccessGreen else Color(0x66FFFFFF)),
                )
                BasicText(
                    text = if (loggedIn) "已登录" else "未登录",
                    style = TextStyle(
                        color = if (loggedIn) KinoComposeTokens.StatusSuccessLight else KinoComposeTokens.TextTertiary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
        BasicText(
            text = spec.lineSubtitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.sp),
        )
    }
}
