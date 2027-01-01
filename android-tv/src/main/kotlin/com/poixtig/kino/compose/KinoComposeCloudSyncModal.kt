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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import com.poixtig.kino.CloudSync
import com.poixtig.kino.CloudSyncDialog
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.Prefs
import com.poixtig.kino.TvDialogFocusCoordinator
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Pure Jetpack Compose TV modal for [CloudSyncDialog] (WebDAV credentials, auto-sync /
 * subscription-sync toggles, immediate cloud sync, and LAN direct sync entry).
 */
internal object KinoComposeCloudSyncModal {

    fun show(
        a: KinoAppHost,
        onSaveAndSync: (url: String, user: String, pass: String, passEdited: Boolean, autoSync: Boolean, syncSubs: Boolean) -> Unit,
        onOpenLanSync: () -> Unit,
    ): Dialog {
        val initialUrl = a.hostPrefs.getString(Prefs.WEBDAV_URL, "").orEmpty()
        val initialUser = a.hostPrefs.getString(Prefs.WEBDAV_USER, "").orEmpty()
        val initialAuto = a.hostPrefs.getBoolean(Prefs.WEBDAV_AUTO, true)
        val initialSubs = a.hostPrefs.getBoolean(Prefs.WEBDAV_SYNC_SUBS, true)
        val initialStatus = CloudSyncDialog.statusSummary(a)

        val dlg = com.poixtig.kino.TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply { diagName = "compose-cloud-sync" }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            CloudSyncModalContent(
                activity = a,
                initialUrl = initialUrl,
                initialUser = initialUser,
                initialAuto = initialAuto,
                initialSubs = initialSubs,
                statusSummary = initialStatus,
                onSaveAndSync = { u, usr, pwd, pwdEdited, auto, subs ->
                    val trimmed = u.trim()
                    if (trimmed.isEmpty()) {
                        a.showToast("请先填写 WebDAV 地址")
                        return@CloudSyncModalContent
                    }
                    try {
                        CloudSync.resolveWebdavFileUrl(trimmed)
                    } catch (ex: Exception) {
                        a.showToast(ex.message ?: "WebDAV 地址无效")
                        return@CloudSyncModalContent
                    }
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onSaveAndSync(trimmed, usr.trim(), pwd, pwdEdited, auto, subs)
                },
                onOpenLanSync = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onOpenLanSync()
                },
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener { focusToken?.restore() }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "cloud-sync-compose")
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
private fun CloudSyncModalContent(
    activity: KinoAppHost,
    initialUrl: String,
    initialUser: String,
    initialAuto: Boolean,
    initialSubs: Boolean,
    statusSummary: String,
    onSaveAndSync: (String, String, String, Boolean, Boolean, Boolean) -> Unit,
    onOpenLanSync: () -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf(initialUrl) }
    var user by remember { mutableStateOf(initialUser) }
    var pass by remember { mutableStateOf("") }
    var passEdited by remember { mutableStateOf(false) }
    var autoSync by remember { mutableStateOf(initialAuto) }
    var syncSubs by remember { mutableStateOf(initialSubs) }
    val syncBtnRequester = remember { FocusRequester() }
    var anyChildFocused by remember { mutableStateOf(false) }

    KinoWindowFocusedInitialFocus(
        isAnyChildFocused = { anyChildFocused },
        targetRequester = { syncBtnRequester },
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                runCatching { syncBtnRequester.requestFocus(); true }.getOrDefault(false)
            }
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
        val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
        Column(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .widthIn(min = 560.dp, max = 760.dp)
                .heightIn(max = maxModalHeight)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        text = "多端云同步（WebDAV / 局域网）",
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = "状态：$statusSummary",
                        style = TextStyle(color = KinoComposeTokens.TextIce, fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                    )
                }
                TvComposeFilterChip(label = "关闭", selected = false, onClick = onDismiss)
            }

            CloudInputField(activity = activity, label = "WebDAV 目录或文件地址", value = url, onValueChange = { url = it })
            CloudInputField(activity = activity, label = "账号 / 用户名（无认证可留空）", value = user, onValueChange = { user = it })
            CloudInputField(
                activity = activity,
                label = "密码 / 应用专用密码（留空保持原密码）",
                value = pass,
                password = true,
                onValueChange = {
                    pass = it
                    passEdited = true
                },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvComposeFilterChip(
                    label = "启动/退出自动同步",
                    selected = autoSync,
                    onClick = { autoSync = !autoSync },
                )
                TvComposeFilterChip(
                    label = "同步公开订阅源",
                    selected = syncSubs,
                    onClick = { syncSubs = !syncSubs },
                )
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvComposeFilterChip(
                    label = "保存并立即 WebDAV 云同步",
                    selected = true,
                    focusRequester = syncBtnRequester,
                    onClick = { onSaveAndSync(url, user, pass, passEdited, autoSync, syncSubs) },
                )
                TvComposeFilterChip(
                    label = "同局域网设备直连",
                    selected = false,
                    onClick = onOpenLanSync,
                )
            }
        }
    }
}

@Composable
private fun CloudInputField(
    activity: KinoAppHost,
    label: String,
    value: String,
    password: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        BasicText(
            text = label,
            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.sp),
        )
        KinoComposeQrInputField(
            activity = activity,
            value = value,
            onValueChange = onValueChange,
            promptTitle = label,
            placeholder = if (password) "输入密码或手机扫码填入" else "输入内容或手机扫码填入",
            password = password,
        )
    }
}
