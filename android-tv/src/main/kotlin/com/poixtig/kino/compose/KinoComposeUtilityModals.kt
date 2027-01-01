// Copyright (C) 2026 Poixtig
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.CrashReportStore
import com.poixtig.kino.KinoCompanionServer
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvRemoteDialog
import kotlinx.coroutines.delay
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

/**
 * Pure Jetpack Compose TV Utility, QR, Source-Check & Crash-Diagnostic Modals covering:
 * - [com.poixtig.kino.TvSourceCheckDialog] live progress modal
 * - [com.poixtig.kino.WallpaperUploadDialog] QR upload modal
 * - [com.poixtig.kino.KinoCompanionQrDialog] multi-NIC companion QR modal
 * - [com.poixtig.kino.PhoneConfigDialog] phone config & LAN sync receiver QR modals
 * - [com.poixtig.kino.CrashReportDialog] crash report multi-select review & QR export modals
 */
internal object KinoComposeUtilityModals {

    private fun createUtilityDialog(
        a: KinoAppHost,
        keepScreenOn: Boolean = false,
        onDismiss: (() -> Unit)? = null,
        content: @Composable (dismiss: () -> Unit) -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.let { win ->
            win.setWindowAnimations(0)
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            if (keepScreenOn) {
                win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val composeView = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            content {
                TvDialogFocusCoordinator.safeDismiss(dlg)
            }
        }
        composeView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        dlg.setContentView(composeView)
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, composeView)
        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "utility-tool-compose")
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, false)
            onDismiss?.invoke()
        }
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }

    fun showSourceCheckProgress(
        a: KinoAppHost,
        title: String,
        subtitle: String,
        progressState: MutableState<String>,
        onStopAndView: () -> Unit,
        onDismiss: () -> Unit,
        buttonLabel: String = "停止并查看结果",
    ): Dialog {
        return createUtilityDialog(a, keepScreenOn = true, onDismiss = onDismiss) { dismiss ->
            val stopFocus = remember { FocusRequester() }
            KinoComposePlaybackToolModals.ModalBackdrop(
                onDismiss = {
                    dismiss()
                    onStopAndView()
                },
                initialFocusRequester = stopFocus,
            ) {
                val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
                Column(
                    modifier = Modifier
                        .widthIn(min = 520.dp, max = 660.dp)
                        .heightIn(max = maxModalHeight)
                        .clip(RoundedCornerShape(20.dp))
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(KinoComposeTokens.StatusSuccessGreen),
                        )
                        BasicText(
                            text = title,
                            style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                        )
                    }
                    if (subtitle.isNotBlank()) {
                        BasicText(
                            text = subtitle,
                            style = TextStyle(color = KinoComposeTokens.TextSlateSecondary, fontSize = 13.5.sp, lineHeight = 20.sp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(KinoComposeTokens.SurfaceChipFaint)
                            .border(1.dp, KinoComposeTokens.BorderSubtle, RoundedCornerShape(14.dp))
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        BasicText(
                            text = progressState.value,
                            style = TextStyle(color = Color(0xFFF2F5FA), fontSize = 14.5.sp, lineHeight = 22.sp),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = buttonLabel,
                            primary = true,
                            modifier = Modifier.focusRequester(stopFocus),
                            onClick = {
                                dismiss()
                                onStopAndView()
                            },
                        )
                    }
                }
            }
        }
    }

    fun showQrCard(
        a: KinoAppHost,
        title: String,
        subtitle: String,
        qrBitmap: Bitmap?,
        urlDisplay: String,
        qrImageUrl: String? = null,
        footerTip: String,
        quickActions: List<Pair<String, () -> Unit>> = emptyList(),
        neutralLabel: String? = null,
        onNeutral: (() -> Unit)? = null,
        positiveLabel: String? = null,
        onPositive: (() -> Unit)? = null,
        negativeLabel: String = "关闭",
        onNegative: (() -> Unit)? = null,
        focusPositive: Boolean = false,
        keepScreenOn: Boolean = false,
        onDismiss: () -> Unit = {},
    ): Dialog {
        return createUtilityDialog(a, keepScreenOn = keepScreenOn, onDismiss = onDismiss) { dismiss ->
            val primaryFocus = remember { FocusRequester() }
            val wide = quickActions.isNotEmpty()
            KinoComposePlaybackToolModals.ModalBackdrop(
                onDismiss = dismiss,
                initialFocusRequester = primaryFocus,
            ) {
                val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
                Column(
                    modifier = Modifier
                        .widthIn(min = if (wide) 720.dp else 540.dp, max = if (wide) 860.dp else 680.dp)
                        .heightIn(max = maxModalHeight)
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.SurfaceChipSelected, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                        .verticalScroll(rememberScrollState())
                        .padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    BasicText(
                        text = title,
                        style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val qrImageBitmap = remember(qrBitmap) { qrBitmap?.asImageBitmap() }
                            if (qrImageBitmap != null) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(KinoComposeTokens.FocusFillPearl)
                                        .padding(10.dp),
                                ) {
                                    Image(
                                        bitmap = qrImageBitmap,
                                        contentDescription = title,
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.size(if (wide) 168.dp else 188.dp),
                                    )
                                }
                            } else if (!qrImageUrl.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(KinoComposeTokens.FocusFillPearl)
                                        .padding(10.dp),
                                ) {
                                    KinoPosterImage(
                                        activity = a,
                                        url = qrImageUrl,
                                        targetWidthPx = 420,
                                        targetHeightPx = 420,
                                        modifier = Modifier.size(if (wide) 168.dp else 188.dp),
                                        placeholderColor = KinoComposeTokens.FocusFillPearl,
                                    )
                                }
                            }
                            if (footerTip.isNotBlank()) {
                                BasicText(
                                    text = footerTip,
                                    style = TextStyle(
                                        color = KinoComposeTokens.TextSlateMuted,
                                        fontSize = 12.sp,
                                        textAlign = TextAlign.Center,
                                    ),
                                    modifier = Modifier.widthIn(max = 210.dp),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (subtitle.isNotBlank()) {
                                BasicText(
                                    text = subtitle,
                                    style = TextStyle(color = Color(0xFFD6E0EE), fontSize = 13.5.sp, lineHeight = 20.sp),
                                )
                            }
                            if (urlDisplay.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusControl))
                                        .background(Color(0x24000000))
                                        .border(1.dp, KinoComposeTokens.BorderSoft, RoundedCornerShape(KinoComposeTokens.RadiusControl))
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                ) {
                                    BasicText(
                                        text = urlDisplay,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        style = TextStyle(
                                            color = KinoComposeTokens.SurfacePearlBright,
                                            fontSize = 12.5.sp,
                                            fontFamily = FontFamily.Monospace,
                                        ),
                                    )
                                }
                            }
                            if (quickActions.isNotEmpty()) {
                                val topRow = quickActions.take(3)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    topRow.forEach { (label, action) ->
                                        KinoComposePlaybackToolModals.ModalPillButton(
                                            text = label,
                                            modifier = Modifier.weight(1f),
                                            onClick = {
                                                dismiss()
                                                action()
                                            },
                                        )
                                    }
                                }
                                if (quickActions.size > 3) {
                                    quickActions.drop(3).forEach { (label, action) ->
                                        KinoComposePlaybackToolModals.ModalPillButton(
                                            text = label,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = {
                                                dismiss()
                                                action()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!neutralLabel.isNullOrBlank()) {
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = neutralLabel,
                                onClick = {
                                    dismiss()
                                    onNeutral?.invoke()
                                },
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        if (!positiveLabel.isNullOrBlank()) {
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = positiveLabel,
                                primary = focusPositive,
                                modifier = if (focusPositive) Modifier.focusRequester(primaryFocus) else Modifier,
                                onClick = {
                                    dismiss()
                                    onPositive?.invoke()
                                },
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = negativeLabel,
                            primary = !focusPositive,
                            modifier = if (!focusPositive) Modifier.focusRequester(primaryFocus) else Modifier,
                            onClick = {
                                dismiss()
                                onNegative?.invoke()
                            },
                        )
                    }
                }
            }
        }
    }

    fun showCompanionQr(
        a: KinoAppHost,
        urls: List<String>,
        renderQr: (String, Int) -> Bitmap?,
    ): Dialog {
        val openedAtMs = System.currentTimeMillis()
        val qrSizePx = a.dpPx(210f)
        return createUtilityDialog(a, keepScreenOn = false) { dismiss ->
            var currentIdx by remember { mutableIntStateOf(0) }
            var connected by remember { mutableStateOf(false) }
            val closeFocus = remember { FocusRequester() }

            LaunchedEffect(urls) {
                if (urls.isEmpty()) return@LaunchedEffect
                while (true) {
                    delay(1200L)
                    if (KinoCompanionServer.lastClientConnectedAt() >= openedAtMs) {
                        connected = true
                        break
                    }
                }
            }

            val targetUrl = if (urls.isNotEmpty()) urls[currentIdx % urls.size] else ""
            val qrImageBitmap = remember(targetUrl) {
                if (targetUrl.isNotEmpty()) renderQr(targetUrl, qrSizePx)?.asImageBitmap() else null
            }
            val displayBase = targetUrl.substringBefore("?")
            val nicHint = if (urls.size > 1) {
                "（网卡 ${currentIdx + 1}/${urls.size} · 已启用配对令牌）"
            } else {
                "（已启用配对令牌，请扫码访问）"
            }

            KinoComposePlaybackToolModals.ModalBackdrop(
                onDismiss = dismiss,
                initialFocusRequester = closeFocus,
            ) {
                val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
                Column(
                    modifier = Modifier
                        .widthIn(min = 520.dp, max = 660.dp)
                        .heightIn(max = maxModalHeight)
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.SurfaceChipSelected, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                        .verticalScroll(rememberScrollState())
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BasicText(
                        text = "手机全局伴侣",
                        style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    )
                    BasicText(
                        text = "扫码一次即可在手机端遥控、导出运行日志、推送影视/直播源或同步输入文字",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSlateSecondary,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        ),
                    )
                    if (qrImageBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(KinoComposeTokens.FocusFillPearl)
                                .padding(10.dp),
                        ) {
                            Image(
                                bitmap = qrImageBitmap,
                                contentDescription = "手机全局伴侣二维码",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(204.dp),
                            )
                        }
                        BasicText(
                            text = displayBase + nicHint,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = Color(0xFFE5EAF2),
                                fontSize = 13.5.sp,
                                fontFamily = FontFamily.Monospace,
                                textAlign = TextAlign.Center,
                            ),
                        )
                        BasicText(
                            text = if (connected) {
                                "手机已连接 · 局域网通道正常"
                            } else {
                                "等待手机扫码连接 · 请确认与电视在同一 Wi-Fi / 路由器下"
                            },
                            style = TextStyle(
                                color = if (connected) KinoComposeTokens.StatusSuccessLight else KinoComposeTokens.TextSlateMuted,
                                fontSize = 12.5.sp,
                                fontWeight = if (connected) FontWeight.Bold else FontWeight.Normal,
                                textAlign = TextAlign.Center,
                            ),
                        )
                    } else {
                        BasicText(
                            text = "未能检测到可用局域网 IP，请检查电视 Wi-Fi 或网线连接。",
                            style = TextStyle(color = KinoComposeTokens.StatusDangerLight, fontSize = 13.5.sp),
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (urls.size > 1) {
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "切换网卡地址 (${currentIdx + 1}/${urls.size})",
                                onClick = { currentIdx = (currentIdx + 1) % urls.size },
                            )
                        }
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "关闭（服务保持后台运行）",
                            primary = true,
                            modifier = Modifier.focusRequester(closeFocus),
                            onClick = dismiss,
                        )
                    }
                }
            }
        }
    }

    fun showCrashReportReview(
        a: KinoAppHost,
        reports: List<CrashReportStore.CrashReport>,
        manual: Boolean,
        onQrExport: (List<CrashReportStore.CrashReport>) -> Unit,
        onSubmitGithub: (List<CrashReportStore.CrashReport>) -> Unit,
        onClearAll: () -> Unit,
    ): Dialog {
        val initialSelected = BooleanArray(reports.size) { i ->
            !reports[i].submitted || (manual && i == 0)
        }
        if (initialSelected.none { it } && initialSelected.isNotEmpty()) {
            initialSelected[0] = true
        }
        return createUtilityDialog(a) { dismiss ->
            val checked = remember { mutableStateListOf<Boolean>().apply { addAll(initialSelected.toList()) } }
            val exportFocus = remember { FocusRequester() }

            fun selectedReports(): List<CrashReportStore.CrashReport> =
                reports.filterIndexed { idx, _ -> checked.getOrNull(idx) == true }

            KinoComposePlaybackToolModals.ModalBackdrop(
                onDismiss = dismiss,
                initialFocusRequester = exportFocus,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 660.dp, max = 840.dp)
                        .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.84f).coerceAtLeast(320f).dp)
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.SurfaceChipSelected, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BasicText(
                        text = if (manual) "崩溃日志与问题反馈" else "上次异常退出 · 提交崩溃日志",
                        style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    )
                    BasicText(
                        text = if (manual) {
                            "勾选要提交的脱敏日志（已自动隐藏来源地址、网盘凭证与隐私信息）。优先自动创建 GitHub Issue，失败时自动切换手机扫码。"
                        } else {
                            "检测到上次异常退出，已记录脱敏崩溃日志（不含来源链接与账号信息）。勾选后可一键提交排查，失败时自动切换扫码导出。"
                        },
                        style = TextStyle(color = KinoComposeTokens.TextSlateSecondary, fontSize = 13.sp, lineHeight = 19.sp),
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .focusRestorer(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            items = reports,
                            key = { idx, r -> "${r.id}_$idx" },
                            contentType = { _, _ -> "crash_report" },
                        ) { idx, r ->
                            val isChecked = checked.getOrNull(idx) == true
                            val statusTag = if (r.submitted) {
                                if (r.submittedIssueNumber > 0) " [已提交 #${r.submittedIssueNumber}]" else " [已提交]"
                            } else {
                                ""
                            }
                            KinoComposePlaybackToolModals.ModalListRow(
                                title = "${r.displayTime()} · ${r.summary}$statusTag",
                                subtitle = "${r.kindLabel()} · ${r.deviceModel} · Android ${r.androidRelease} (API ${r.sdkInt})",
                                selected = isChecked,
                                onClick = {
                                    if (idx in checked.indices) {
                                        checked[idx] = !checked[idx]
                                    }
                                },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "清空记录",
                            danger = true,
                            onClick = {
                                dismiss()
                                onClearAll()
                            },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "关闭",
                                onClick = dismiss,
                            )
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "提交 GitHub",
                                onClick = {
                                    val chosen = selectedReports()
                                    if (chosen.isEmpty()) {
                                        a.showToast("请至少勾选一条日志")
                                    } else {
                                        dismiss()
                                        onSubmitGithub(chosen)
                                    }
                                },
                            )
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "扫码导出所选",
                                primary = true,
                                modifier = Modifier.focusRequester(exportFocus),
                                onClick = {
                                    val chosen = selectedReports()
                                    if (chosen.isEmpty()) {
                                        a.showToast("请至少勾选一条日志")
                                    } else {
                                        dismiss()
                                        onQrExport(chosen)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
