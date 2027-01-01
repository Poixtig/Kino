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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Prefs
import com.poixtig.kino.TvCacheManager
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.core.KinoAppHost
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Pure-Compose TV Liquid Glass operations modals:
 * 1. Built-in Cache Manager Modal (TvCacheManager)
 * 2. Live Source Health Verification Modal (TvSourceHealthTools)
 *
 * Replaces legacy Android View LinearLayout/FrameLayout/ScrollView AppDialog popups.
 */
internal object KinoComposeOpsToolModals {

    @Immutable
    data class CacheUiSnapshot(
        val loading: Boolean = true,
        val totalBytes: Long = 0L,
        val fileCount: Int = 0,
        val posterBytes: Long = 0L,
        val artworkBytes: Long = 0L,
        val snapshotBytes: Long = 0L,
        val mediaTempBytes: Long = 0L,
        val autoMode: Int = TvCacheManager.AUTO_ON_LIMIT,
        val limitMb: Int = 256,
        val lastFreedBytes: Long = 0L,
    )

    @Immutable
    data class VerifyRowUi(
        val key: String,
        val name: String,
        val badge: String,
        val tone: Int, // 0=ok, 1=empty, 2=unsupported, 3=fail
    )

    @Immutable
    data class VerifyUiSnapshot(
        val running: Boolean = true,
        val total: Int = 0,
        val checked: Int = 0,
        val okCount: Int = 0,
        val emptyCount: Int = 0,
        val failCount: Int = 0,
        val unsupportedCount: Int = 0,
        val rows: List<VerifyRowUi> = emptyList(),
    )

    private val ModalShape = RoundedCornerShape(KinoComposeTokens.RadiusModal)
    private val CardShape = RoundedCornerShape(KinoComposeTokens.RadiusCard)
    private val RowShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
    private val PillShape = RoundedCornerShape(KinoComposeTokens.RadiusPill)

    private fun configureWindow(dlg: Dialog) {
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
    }

    fun showCacheManagerModal(a: KinoAppHost, onChanged: Runnable?): Dialog {
        val ctx = a.asActivity()
        val uiState = mutableStateOf(CacheUiSnapshot())
        val busyState = mutableStateOf(false)

        fun reloadStats() {
            a.workerExecutor.execute {
                val report = TvCacheManager.measure(ctx)
                val mode = TvCacheManager.getAutoMode(ctx)
                val limitMb = TvCacheManager.getCacheLimitMb(ctx)
                val lastFreed = TvCacheManager.getLastAutoCleanFreed(ctx)
                a.uiHandler.post {
                    if (!a.isHostAlive()) return@post
                    uiState.value = CacheUiSnapshot(
                        loading = false,
                        totalBytes = report.totalBytes,
                        fileCount = report.fileCount,
                        posterBytes = report.posterBytes,
                        artworkBytes = report.artworkBytes,
                        snapshotBytes = report.snapshotBytes,
                        mediaTempBytes = report.mediaTempBytes,
                        autoMode = mode,
                        limitMb = limitMb,
                        lastFreedBytes = lastFreed,
                    )
                    busyState.value = false
                }
            }
        }

        fun runClean(category: String) {
            if (busyState.value) return
            busyState.value = true
            a.workerExecutor.execute {
                val outcome = TvCacheManager.cleanManual(a, category)
                a.uiHandler.post {
                    if (!a.isHostAlive()) return@post
                    a.showToast(outcome.message)
                    reloadStats()
                    onChanged?.run()
                }
            }
        }

        fun selectAutoMode(nextMode: Int) {
            TvCacheManager.setAutoMode(ctx, nextMode)
            a.showToast("已设置自动清理：${TvCacheManager.autoModeLabel(nextMode)}")
            if (nextMode == TvCacheManager.AUTO_ON_LIMIT && TvCacheManager.getCacheLimitMb(ctx) > 0) {
                a.workerExecutor.execute {
                    val trim = TvCacheManager.enforceLimitNow(ctx)
                    a.uiHandler.post {
                        if (!a.isHostAlive()) return@post
                        if (trim.freedBytes > 0L) a.showToast(trim.message)
                        reloadStats()
                        onChanged?.run()
                    }
                }
            } else {
                reloadStats()
                onChanged?.run()
            }
        }

        fun selectLimitMb(nextMb: Int) {
            TvCacheManager.setCacheLimitMb(ctx, nextMb)
            a.showToast("缓存上限已设为：${TvCacheManager.limitLabel(nextMb)}")
            if (nextMb > 0) {
                a.workerExecutor.execute {
                    val trim = TvCacheManager.enforceLimitNow(ctx)
                    a.uiHandler.post {
                        if (!a.isHostAlive()) return@post
                        if (trim.freedBytes > 0L) a.showToast(trim.message)
                        reloadStats()
                        onChanged?.run()
                    }
                }
            } else {
                reloadStats()
                onChanged?.run()
            }
        }

        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-cache-manager"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            CacheManagerModalContent(
                snapshot = uiState.value,
                busy = busyState.value,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onSelectAutoMode = ::selectAutoMode,
                onSelectLimitMb = ::selectLimitMb,
                onCleanCategory = ::runClean,
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAppDialog(dlg)
            focusToken?.restore()
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-cache-manager")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureWindow(dlg)
        reloadStats()
        return dlg
    }

    fun showSourceVerifyModal(
        a: KinoAppHost,
        state: MutableState<VerifyUiSnapshot>,
        onCleanFailed: () -> Unit,
        onOpenRemoteHealth: () -> Unit,
        onDismissed: (handedOff: Boolean) -> Unit,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-source-verify"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handedOff = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            SourceVerifyModalContent(
                snapshot = state.value,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onCleanFailed = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onCleanFailed()
                },
                onOpenRemoteHealth = {
                    handedOff = true
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onOpenRemoteHealth()
                },
                onClose = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAppDialog(dlg)
            focusToken?.restore()
            onDismissed(handedOff)
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-source-verify")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureWindow(dlg)
        return dlg
    }

    @Composable
    private fun CacheManagerModalContent(
        snapshot: CacheUiSnapshot,
        busy: Boolean,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onSelectAutoMode: (Int) -> Unit,
        onSelectLimitMb: (Int) -> Unit,
        onCleanCategory: (String) -> Unit,
        onDismiss: () -> Unit,
    ) {
        val primaryRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused

        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                primaryRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val ratio = remember(snapshot.totalBytes, snapshot.limitMb) {
            if (snapshot.limitMb > 0) {
                min(1f, snapshot.totalBytes / max(1L, snapshot.limitMb * 1024L * 1024L).toFloat())
            } else {
                0f
            }
        }
        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface
        val fillColor = when {
            ratio >= 0.92f -> KinoComposeTokens.StatusDangerRed
            ratio >= 0.72f -> KinoComposeTokens.StatusWarningAmber
            else -> KinoComposeTokens.FocusFillPearl
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    primaryRequester.requestFocus()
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
                    .widthIn(min = 680.dp, max = 840.dp)
                    .heightIn(max = maxModalHeight)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderElevated, ModalShape)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        BasicText(
                            text = "内置缓存管理",
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        BasicText(
                            text = "仅清理可重建缓存，保留收藏、观看历史、来源配置与网盘登录态",
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                            ),
                        )
                    }
                    OpsPillButton(
                        label = "关闭",
                        accent = false,
                        onClick = {
                            onSoundConfirm()
                            onDismiss()
                        },
                    )
                }

                // Storage meter card with zero-recomposition graphicsLayer progress bar
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CardShape)
                        .background(KinoComposeTokens.GlassLow)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, CardShape)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = if (snapshot.loading) {
                                "正在统计缓存占用…"
                            } else {
                                "当前已用 ${TvCacheManager.formatBytes(snapshot.totalBytes)}（${snapshot.fileCount} 个文件）"
                            },
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        BasicText(
                            text = if (snapshot.limitMb > 0) {
                                "上限 ${snapshot.limitMb} MB · ${(ratio * 100f).roundToInt()}%"
                            } else {
                                "不限容量"
                            },
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(PillShape)
                            .background(KinoComposeTokens.BorderSubtle),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = ratio.coerceIn(0f, 1f)
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                }
                                .clip(PillShape)
                                .background(fillColor),
                        )
                    }
                    BasicText(
                        text = buildString {
                            append("海报封面 ").append(TvCacheManager.formatBytes(snapshot.posterBytes))
                            append("  ·  剧照艺术字 ").append(TvCacheManager.formatBytes(snapshot.artworkBytes))
                            append("  ·  片单快照 ").append(TvCacheManager.formatBytes(snapshot.snapshotBytes))
                            append("  ·  播放临时 ").append(TvCacheManager.formatBytes(snapshot.mediaTempBytes))
                            if (snapshot.lastFreedBytes > 0L) {
                                append("\n最近自动清理已释放 ").append(TvCacheManager.formatBytes(snapshot.lastFreedBytes))
                            }
                        },
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }

                // Inline Auto-Clean Mode selector (eliminates nested secondary AppDialog)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(
                        text = "自动清理策略",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().focusRestorer(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            items = TvCacheManager.AUTO_MODE_VALUES.toList(),
                            key = { _, v -> "auto-$v" },
                            contentType = { _, _ -> "cache-policy-pill" },
                        ) { idx, modeVal ->
                            OpsPillButton(
                                label = TvCacheManager.AUTO_MODE_LABELS.getOrElse(idx) { TvCacheManager.autoModeLabel(modeVal) },
                                accent = snapshot.autoMode == modeVal,
                                compact = true,
                                onClick = {
                                    onSoundConfirm()
                                    onSelectAutoMode(modeVal)
                                },
                            )
                        }
                    }
                }

                // Inline Cache Limit selector (eliminates nested secondary AppDialog)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(
                        text = "缓存空间上限（超限时自动按最久未使用裁剪至 75%）",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().focusRestorer(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            items = TvCacheManager.LIMIT_MB_VALUES.toList(),
                            key = { _, v -> "limit-$v" },
                            contentType = { _, _ -> "cache-limit-pill" },
                        ) { idx, mbVal ->
                            OpsPillButton(
                                label = TvCacheManager.LIMIT_MB_LABELS.getOrElse(idx) { TvCacheManager.limitLabel(mbVal) },
                                accent = snapshot.limitMb == mbVal,
                                compact = true,
                                onClick = {
                                    onSoundConfirm()
                                    onSelectLimitMb(mbVal)
                                },
                            )
                        }
                    }
                }

                // Manual clean action row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OpsPillButton(
                        label = if (busy) "清理中…" else "一键清理全部缓存",
                        accent = true,
                        focusRequester = primaryRequester,
                        modifier = Modifier.weight(1.35f),
                        onClick = {
                            onSoundConfirm()
                            onCleanCategory(TvCacheManager.CATEGORY_ALL)
                        },
                    )
                    OpsPillButton(
                        label = "仅清海报剧照",
                        accent = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onSoundConfirm()
                            onCleanCategory(TvCacheManager.CATEGORY_IMAGES)
                        },
                    )
                    OpsPillButton(
                        label = "仅清片单快照",
                        accent = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onSoundConfirm()
                            onCleanCategory(TvCacheManager.CATEGORY_SNAPSHOTS)
                        },
                    )
                    OpsPillButton(
                        label = "仅清播放临时",
                        accent = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onSoundConfirm()
                            onCleanCategory(TvCacheManager.CATEGORY_MEDIA_TEMP)
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun SourceVerifyModalContent(
        snapshot: VerifyUiSnapshot,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onCleanFailed: () -> Unit,
        onOpenRemoteHealth: () -> Unit,
        onClose: () -> Unit,
    ) {
        val primaryRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused

        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                primaryRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val progress = remember(snapshot.checked, snapshot.total) {
            if (snapshot.total <= 0) 0f else (snapshot.checked.toFloat() / snapshot.total.toFloat()).coerceIn(0f, 1f)
        }
        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    primaryRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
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
                    .widthIn(min = 680.dp, max = 840.dp)
                    .fillMaxHeight(0.84f)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderElevated, ModalShape)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BasicText(
                            text = if (snapshot.running) {
                                "一键核验线路 · ${snapshot.checked} / ${snapshot.total}"
                            } else {
                                "核验完成（共 ${snapshot.total} 条线路）"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        BasicText(
                            text = "正常 ${snapshot.okCount}  ·  空数据 ${snapshot.emptyCount}  ·  失效/超时 ${snapshot.failCount}  ·  不可用 ${snapshot.unsupportedCount}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OpsPillButton(
                            label = "一键清理失效源",
                            accent = true,
                            focusRequester = primaryRequester,
                            onClick = {
                                onSoundConfirm()
                                onCleanFailed()
                            },
                        )
                        OpsPillButton(
                            label = "手机扫码明细",
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onOpenRemoteHealth()
                            },
                        )
                        OpsPillButton(
                            label = "关闭",
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onClose()
                            },
                        )
                    }
                }

                // Zero-recomposition progress bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(PillShape)
                        .background(KinoComposeTokens.BorderSubtle),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = progress
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .clip(PillShape)
                            .background(
                                if (snapshot.running) KinoComposeTokens.StatusInfoBlue else KinoComposeTokens.StatusEmerald,
                            ),
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .focusRestorer(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(
                        items = snapshot.rows,
                        key = { idx, r -> "${r.key}-$idx" },
                        contentType = { _, _ -> "source-verify-row" },
                    ) { _, row ->
                        var focused by remember { mutableStateOf(false) }
                        val badgeColor = when (row.tone) {
                            0 -> KinoComposeTokens.StatusEmerald
                            1 -> KinoComposeTokens.StatusWarningAmber
                            2 -> KinoComposeTokens.TextSecondary
                            else -> KinoComposeTokens.StatusDangerLight
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RowShape)
                                .background(if (focused) KinoComposeTokens.SurfaceChipHover else KinoComposeTokens.GlassLow)
                                .border(
                                    width = if (focused) 1.5.dp else 1.dp,
                                    color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline,
                                    shape = RowShape,
                                )
                                .onFocusChanged { focused = it.isFocused }
                                .focusable()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText(
                                text = row.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                                style = TextStyle(
                                    color = KinoComposeTokens.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            )
                            BasicText(
                                text = row.badge,
                                maxLines = 1,
                                style = TextStyle(
                                    color = badgeColor,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun OpsPillButton(
        label: String,
        accent: Boolean,
        compact: Boolean = false,
        focusRequester: FocusRequester? = null,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val bg = when {
            focused && accent -> KinoComposeTokens.StatusEmeraldSoft
            focused -> KinoComposeTokens.BorderBright
            accent -> KinoComposeTokens.StatusEmeraldSurface
            else -> KinoComposeTokens.GlassLow
        }
        val border = when {
            focused -> KinoComposeTokens.FocusRimWhite
            accent -> KinoComposeTokens.StatusEmerald
            else -> KinoComposeTokens.BorderSubtle
        }
        Box(
            modifier = modifier
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .clip(PillShape)
                .background(bg)
                .border(if (focused) 1.5.dp else 1.dp, border, PillShape)
                .onFocusChanged { focused = it.isFocused }
                .tvConfirmKey(onClick = onClick)
                .focusable()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .focusable()
                .padding(
                    horizontal = if (compact) 12.dp else 14.dp,
                    vertical = if (compact) 7.dp else 10.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = if (compact) 12.sp else 13.sp,
                    fontWeight = if (focused || accent) FontWeight.SemiBold else FontWeight.Medium,
                ),
            )
        }
    }

    @Immutable
    data class LiveActionRow(
        val id: String,
        val title: String,
        val badge: String,
        val highlighted: Boolean = false,
    )

    fun showLiveActionListModal(
        a: KinoAppHost,
        title: String,
        buildSummary: () -> String,
        buildRows: () -> List<LiveActionRow>,
        onRowClick: (index: Int, refresh: () -> Unit) -> Unit,
        negativeLabel: String = "关闭",
        onCancel: (() -> Unit)? = null,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-live-action-list"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val versionState = mutableIntStateOf(0)
        val triggerRefresh = {
            versionState.intValue = versionState.intValue + 1
        }

        val cv = KinoComposeHostBridge.createComposeView(a) {
            LiveActionListModalContent(
                title = title,
                version = versionState.intValue,
                buildSummary = buildSummary,
                buildRows = buildRows,
                negativeLabel = negativeLabel,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onRowClick = { idx -> onRowClick(idx, triggerRefresh) },
                onClose = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onCancel?.invoke()
                },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAppDialog(dlg)
            focusToken?.restore()
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-live-action-list")
        TvDialogFocusCoordinator.safeShow(dlg)
        dlg.window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }
        return dlg
    }

    @Composable
    private fun LiveActionListModalContent(
        title: String,
        version: Int,
        buildSummary: () -> String,
        buildRows: () -> List<LiveActionRow>,
        negativeLabel: String,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onRowClick: (Int) -> Unit,
        onClose: () -> Unit,
    ) {
        val summary = remember(version) { buildSummary() }
        val rows = remember(version) { buildRows() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val firstRowRequester = remember { FocusRequester() }
        val closeRequester = remember { FocusRequester() }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused

        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                if (rows.isNotEmpty()) {
                    firstRowRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
                } else {
                    closeRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
                }
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface
        val modalShape = RoundedCornerShape(KinoComposeTokens.RadiusModal)
        val rowShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
        val pillShape = RoundedCornerShape(KinoComposeTokens.RadiusPill)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    if (rows.isNotEmpty()) firstRowRequester.requestFocus() else closeRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        onClose()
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
                    .widthIn(min = 660.dp, max = 820.dp)
                    .heightIn(max = maxModalHeight)
                    .clip(modalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderElevated, modalShape)
                    .padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(
                        text = title,
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    if (summary.isNotBlank()) {
                        BasicText(
                            text = summary,
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                            ),
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .focusRestorer(),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    itemsIndexed(
                        items = rows,
                        key = { _, row -> row.id },
                        contentType = { _, _ -> "live-action-row" },
                    ) { index, row ->
                        var focused by remember { mutableStateOf(false) }
                        val rowBg = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassLow
                        val rowBorder = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle
                        val titleColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
                        val badgeBg = when {
                            focused -> Color(0x1F000000)
                            row.highlighted -> Color(0x33FFFFFF)
                            else -> KinoComposeTokens.SurfaceChipSubtle
                        }
                        val badgeColor = when {
                            focused -> KinoComposeTokens.TextOnFocus
                            row.highlighted -> KinoComposeTokens.TextPrimary
                            else -> KinoComposeTokens.TextSecondary
                        }
                        val mod = if (index == 0) {
                            Modifier.fillMaxWidth().focusRequester(firstRowRequester)
                        } else {
                            Modifier.fillMaxWidth()
                        }
                        Row(
                            modifier = mod
                                .clip(rowShape)
                                .background(rowBg)
                                .border(if (focused) 1.5.dp else 1.dp, rowBorder, rowShape)
                                .onFocusChanged { focused = it.isFocused }
                                .tvConfirmKey {
                                        onSoundConfirm()
                                        onRowClick(index)
                                }
                                .focusable()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {
                                        onSoundConfirm()
                                        onRowClick(index)
                                    },
                                )
                                .focusable()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText(
                                text = row.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 12.dp),
                                style = TextStyle(
                                    color = titleColor,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (focused) FontWeight.Bold else FontWeight.Normal,
                                ),
                            )
                            Box(
                                modifier = Modifier
                                    .clip(pillShape)
                                    .background(badgeBg)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(
                                    text = row.badge,
                                    maxLines = 1,
                                    style = TextStyle(
                                        color = badgeColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                    ),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    var closeFocused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .focusRequester(closeRequester)
                            .clip(pillShape)
                            .background(if (closeFocused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassLow)
                            .border(
                                width = if (closeFocused) 1.5.dp else 1.dp,
                                color = if (closeFocused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle,
                                shape = pillShape,
                            )
                            .onFocusChanged { closeFocused = it.isFocused }
                            .tvConfirmKey {
                                    onSoundConfirm()
                                    onClose()
                            }
                            .focusable()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    onSoundConfirm()
                                    onClose()
                                },
                            )
                            .focusable()
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            text = negativeLabel,
                            style = TextStyle(
                                color = if (closeFocused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }
            }
        }
    }
}
