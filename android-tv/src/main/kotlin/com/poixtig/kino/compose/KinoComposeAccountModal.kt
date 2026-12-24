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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.AccountPanel
import com.poixtig.kino.AccountPanelDriveRoutingSupport
import com.poixtig.kino.CspEngine
import com.poixtig.kino.MainActivity
import com.poixtig.kino.ProxyAddress
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvLanConfigBridge
import com.poixtig.kino.TvRemoteConfigDialog
import kotlinx.coroutines.delay

/**
 * Pure Jetpack Compose TV modal for [AccountPanel] (11 cloud netdisks, live login status badges,
 * direct QR / UC TV dual-mode 扫码② routing, and LAN companion entry).
 */
internal object KinoComposeAccountModal {

    fun show(a: MainActivity): Dialog {
        a.worker.execute {
            try {
                a.ensureProxy(a.config)
                TvLanConfigBridge.arm(
                    a.application,
                    a.config,
                    CspEngine::proxy,
                    ProxyAddress.port,
                    TvLanConfigBridge.DEFAULT_ARM_MS,
                )
            } catch (_: Throwable) {
            }
        }

        val refreshTick = mutableIntStateOf(0)
        val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val tick = refreshTick.intValue
            val statuses = remember(tick) {
                AccountPanel.DRIVES.associate { spec ->
                    spec.key to AccountPanel.isDriveLoggedIn(a, spec.key)
                }
            }
            AccountModalContent(
                activity = a,
                drives = AccountPanel.DRIVES.toList(),
                loggedInMap = statuses,
                onClickDrive = { spec ->
                    AccountPanelDriveRoutingSupport.showDriveCardMenu(
                        a,
                        null,
                        spec,
                        AccountPanel.findConfigCenterSite(a),
                        Runnable { refreshTick.intValue++ },
                        null,
                    )
                },
                onOpenLanRemote = {
                    TvRemoteConfigDialog.show(a, Runnable { refreshTick.intValue++ }, "netdisk")
                },
                onDismiss = { dlg.dismiss() },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dlg.setOnDismissListener {
            if (a.accountDialog === dlg) a.accountDialog = null
            focusToken?.restore()
        }
        a.accountDialog = dlg
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "account-panel-compose")
        dlg.show()
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (a.isTvDevice()) {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = 5894
            }
        }
        return dlg
    }
}

@Composable
private fun AccountModalContent(
    activity: MainActivity,
    drives: List<AccountPanel.DriveSpec>,
    loggedInMap: Map<String, Boolean>,
    onClickDrive: (AccountPanel.DriveSpec) -> Unit,
    onOpenLanRemote: () -> Unit,
    onDismiss: () -> Unit,
) {
    val firstRequester = remember { FocusRequester() }
    val loggedCount = remember(loggedInMap) { loggedInMap.values.count { it } }

    LaunchedEffect(Unit) {
        delay(36L)
        try {
            firstRequester.requestFocus()
        } catch (_: Throwable) {
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xC804070D))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(22.dp))
                .background(KinoComposeTokens.BgElevated)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(22.dp))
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
                TvComposeFilterChip(label = "手机局域网配置", selected = false, onClick = onOpenLanRemote)
                TvComposeFilterChip(label = "✕ 关闭", selected = false, onClick = onDismiss)
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                itemsIndexed(drives, key = { _, d -> d.key }) { idx, spec ->
                    val loggedIn = loggedInMap[spec.key] == true
                    AccountDriveCard(
                        activity = activity,
                        spec = spec,
                        loggedIn = loggedIn,
                        focusRequester = if (idx == 0) firstRequester else null,
                        onClick = { onClickDrive(spec) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AccountDriveCard(
    activity: MainActivity,
    spec: AccountPanel.DriveSpec,
    loggedIn: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "accountDriveScale",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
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
                    focused -> Color.White
                    loggedIn -> Color(0x7722C55E)
                    else -> KinoComposeTokens.StrokeHairline
                },
                shape = RoundedCornerShape(16.dp),
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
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
                style = TextStyle(color = Color.White, fontSize = 15.5.sp, fontWeight = FontWeight.Bold),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (loggedIn) Color(0xFF4ADE80) else Color(0x66FFFFFF)),
                )
                BasicText(
                    text = if (loggedIn) "已登录" else "未登录",
                    style = TextStyle(
                        color = if (loggedIn) Color(0xFF86EFAC) else KinoComposeTokens.TextTertiary,
                        fontSize = 11.5.sp,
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
