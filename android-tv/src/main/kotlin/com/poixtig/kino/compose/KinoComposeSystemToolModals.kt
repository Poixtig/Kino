// Copyright (C) 2026 Poixtig
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.content.Context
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.AppDialog
import com.poixtig.kino.KinoTmdbSettingsDialog
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.PrivacyPin
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvNavConfig
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvTmdbArtworkClient
import com.poixtig.kino.core.KinoCoroutines
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure Jetpack Compose TV System & Config Tool Modals covering:
 * - Standard [AppDialog] (all title + message + items + action button dialogs on TV)
 * - Top Navigation Bar Customization ([com.poixtig.kino.TvNavCustomizeDialog])
 * - TMDB API & Proxy Settings ([KinoTmdbSettingsDialog])
 * - Privacy Space PIN Keypad ([com.poixtig.kino.PrivacySpace])
 */
internal object KinoComposeSystemToolModals {

    private fun createOverlayDialog(
        a: KinoAppHost,
        diagName: String = "system-tool",
        onDialogCreated: ((TvRemoteDialog) -> Unit)? = null,
        onDismiss: (() -> Unit)? = null,
        content: @Composable (dismiss: () -> Unit) -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.diagName = diagName
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.let { win ->
            win.setWindowAnimations(0)
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val composeView = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            content {
                if (dlg.isShowing) dlg.dismiss()
            }
        }
        composeView.isFocusable = false
        composeView.isFocusableInTouchMode = false
        composeView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        composeView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        dlg.setContentView(composeView)
        KinoComposeHostBridge.attachToDialog(a.asActivity(), dlg, composeView)
        dlg.onWindowFocusGained = {
            composeView.post {
                composeView.getChildAt(0)?.requestFocus()
            }
        }
        dlg.setOnShowListener {
            composeView.post {
                composeView.getChildAt(0)?.requestFocus()
            }
        }
        onDialogCreated?.invoke(dlg)
        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "system-tool-compose")
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, false)
            onDismiss?.invoke()
        }
        dlg.show()
        return dlg
    }

    fun showTmdbSettings(
        a: KinoAppHost,
        onSaved: Runnable?,
    ) {
        if (!a.isHostAlive()) return
        createOverlayDialog(a) { dismiss ->
            var apiKey by remember { mutableStateOf(TvTmdbArtworkClient.getApiKey(a.asActivity())) }
            var apiProxy by remember { mutableStateOf(TvTmdbArtworkClient.getApiProxy(a.asActivity())) }
            var imgProxy by remember { mutableStateOf(TvTmdbArtworkClient.getImageProxy(a.asActivity())) }
            var testStatus by remember { mutableStateOf("") }
            var testing by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            val saveFocus = remember { FocusRequester() }

            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    saveFocus.requestFocus()
                } catch (_: Throwable) {
                }
            }

            KinoComposePlaybackToolModals.ModalBackdrop(onDismiss = dismiss) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 660.dp, max = 820.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xF2121722))
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BasicText(
                        text = "TMDB 高清剧照与官方艺术字",
                        style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    )
                    BasicText(
                        text = "配置个人 TMDB v3 API Key（或 v4 Token）后，首页与详情页优先拉取官方高清横版剧照与透明艺术字（ClearLogo）。",
                        style = TextStyle(color = Color(0xFFA7B3C8), fontSize = 13.sp, lineHeight = 19.sp),
                    )

                    TmdbField(a, "TMDB API Key / Bearer Token", apiKey, "留空则停用 TMDB") { apiKey = it }
                    TmdbField(a, "可选：TMDB API 反代域名", apiProxy, "留空直连官方接口（内置 DoH 解析）") { apiProxy = it }
                    TmdbField(a, "可选：TMDB 图片反代域名", imgProxy, "留空直连 image.tmdb.org") { imgProxy = it }

                    if (testStatus.isNotBlank()) {
                        BasicText(
                            text = testStatus,
                            style = TextStyle(color = Color(0xFFD6E2F5), fontSize = 13.sp),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = if (testing) "测试中…" else "测试连通性",
                            onClick = {
                                if (testing) return@ModalPillButton
                                testing = true
                                testStatus = "正在连接 TMDB 接口…"
                                scope.launch {
                                    val ok = try {
                                        KinoCoroutines.onIo {
                                            KinoTmdbSettingsDialog.probeConfiguration(apiKey, apiProxy)
                                        }
                                    } catch (_: Throwable) {
                                        false
                                    }
                                    testing = false
                                    testStatus = if (ok) "✓ 连接成功，TMDB 接口与 Key 均有效" else "✕ 连接失败，请检查 Key 或反代域名"
                                }
                            },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "清空配置",
                                danger = true,
                                onClick = {
                                    TvTmdbArtworkClient.saveConfig(a.asActivity(), "", "", "")
                                    a.showToast("已清空 TMDB 配置")
                                    dismiss()
                                    onSaved?.run()
                                },
                            )
                            KinoComposePlaybackToolModals.ModalPillButton(text = "取消", onClick = dismiss)
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "保存",
                                primary = true,
                                modifier = Modifier.focusRequester(saveFocus),
                                onClick = {
                                    TvTmdbArtworkClient.saveConfig(a.asActivity(), apiKey, apiProxy, imgProxy)
                                    a.showToast(
                                        if (TvTmdbArtworkClient.hasValidApiKey(a.asActivity())) {
                                            "已保存 TMDB 高清剧照与 ClearLogo 配置"
                                        } else {
                                            "已保存（当前未启用 TMDB Key）"
                                        },
                                    )
                                    dismiss()
                                    onSaved?.run()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun TmdbField(
        activity: KinoAppHost,
        label: String,
        value: String,
        placeholder: String,
        onChange: (String) -> Unit,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            BasicText(
                text = label,
                style = TextStyle(color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
            )
            KinoComposeQrInputField(
                activity = activity,
                value = value,
                onValueChange = onChange,
                promptTitle = label,
                placeholder = placeholder,
            )
        }
    }

    fun showPrivacyPin(
        a: KinoAppHost,
        setup: Boolean,
        onDismiss: () -> Unit,
        onPinSubmitted: (pin: String, confirmPin: String, onResult: (ok: Boolean, error: String?) -> Unit) -> Unit,
    ): Dialog? {
        if (!a.isHostAlive()) return null
        return createOverlayDialog(a, onDismiss = onDismiss) { dismiss ->
            var pin by remember { mutableStateOf("") }
            var confirmPin by remember { mutableStateOf("") }
            var step by remember { mutableIntStateOf(0) } // 0 = enter pin, 1 = confirm pin (setup only)
            var busy by remember { mutableStateOf(false) }
            var errorMsg by remember { mutableStateOf("") }
            val key1Focus = remember { FocusRequester() }

            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    key1Focus.requestFocus()
                } catch (_: Throwable) {
                }
            }

            fun onDigit(d: String) {
                if (busy) return
                errorMsg = ""
                if (d == "⌫") {
                    if (step == 0 && pin.isNotEmpty()) pin = pin.dropLast(1)
                    else if (step == 1 && confirmPin.isNotEmpty()) confirmPin = confirmPin.dropLast(1)
                    return
                }
                if (step == 0 && pin.length < 4) {
                    pin += d
                    if (pin.length == 4) {
                        if (setup) {
                            step = 1
                        } else {
                            busy = true
                            onPinSubmitted(pin, "") { ok, err ->
                                busy = false
                                if (ok) {
                                    dismiss()
                                } else {
                                    pin = ""
                                    errorMsg = err ?: "密码错误，请重新输入"
                                }
                            }
                        }
                    }
                } else if (step == 1 && confirmPin.length < 4) {
                    confirmPin += d
                    if (confirmPin.length == 4) {
                        if (pin != confirmPin) {
                            pin = ""
                            confirmPin = ""
                            step = 0
                            errorMsg = "两次输入的密码不一致，请重试"
                        } else {
                            busy = true
                            onPinSubmitted(pin, confirmPin) { ok, err ->
                                busy = false
                                if (ok) {
                                    dismiss()
                                } else {
                                    pin = ""
                                    confirmPin = ""
                                    step = 0
                                    errorMsg = err ?: "设置密码失败，请重试"
                                }
                            }
                        }
                    }
                }
            }

            val currentLen = if (step == 0) pin.length else confirmPin.length
            KinoComposePlaybackToolModals.ModalBackdrop(onDismiss = dismiss) {
                Column(
                    modifier = Modifier
                        .width(420.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(22.dp))
                        .padding(26.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    BasicText(
                        text = when {
                            setup && step == 0 -> "设置隐私空间密码"
                            setup && step == 1 -> "再次输入确认密码"
                            else -> "进入隐私空间"
                        },
                        style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    )
                    BasicText(
                        text = errorMsg.ifBlank {
                            if (setup) "4 位数字密码，私密订阅不进入公开备份" else "请输入 4 位数字密码"
                        },
                        style = TextStyle(
                            color = if (errorMsg.isNotBlank()) Color(0xFFFF8E8E) else Color(0xFFA7B3C8),
                            fontSize = 13.sp,
                        ),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        repeat(4) { i ->
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(if (i < currentLen) Color.White else Color(0x28FFFFFF))
                                    .border(1.dp, Color(0x55FFFFFF), CircleShape),
                            )
                        }
                    }
                    val rows = listOf(
                        listOf("1", "2", "3"),
                        listOf("4", "5", "6"),
                        listOf("7", "8", "9"),
                        listOf("取消", "0", "⌫"),
                    )
                    rows.forEachIndexed { rIdx, row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            row.forEachIndexed { cIdx, key ->
                                KinoComposePlaybackToolModals.ModalPillButton(
                                    text = key,
                                    modifier = Modifier
                                        .width(96.dp)
                                        .let { if (rIdx == 0 && cIdx == 0) it.focusRequester(key1Focus) else it },
                                    onClick = {
                                        if (key == "取消") dismiss() else onDigit(key)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

}
