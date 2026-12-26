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
        val dlg = TvRemoteDialog(a.asActivity())
        dlg.diagName = diagName
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.let { win ->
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

    /**
     * Renders any standard [AppDialog] (no custom native [android.view.View]) in pure Jetpack Compose on TV.
     */
    fun attachStandardAppDialog(dialog: AppDialog) {
        val a = dialog.a
        val spec = dialog.spec
        dialog.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val itemsList = spec.labels?.map { it.orEmpty() } ?: emptyList()
        val orderedCodes = listOf(-2, -3, -1).filter { spec.buttons.containsKey(it) && !spec.buttons[it].isNullOrBlank() }

        val initialItemIdx = if (spec.selected in itemsList.indices) spec.selected else 0
        val focusBtnCode = if (spec.defaultFocusButton in orderedCodes) {
            spec.defaultFocusButton
        } else {
            orderedCodes.lastOrNull() ?: Int.MIN_VALUE
        }
        val initialBtnIdx = orderedCodes.indexOf(focusBtnCode).let {
            if (it >= 0) it else (orderedCodes.lastIndex.coerceAtLeast(0))
        }

        val activeItemFlow = MutableStateFlow(initialItemIdx)
        val activeBtnFlow = MutableStateFlow(initialBtnIdx)
        val inButtonZoneFlow = MutableStateFlow(itemsList.isEmpty() && orderedCodes.isNotEmpty())
        val msgScrollTickFlow = MutableStateFlow(0)
        val msgScrollDirFlow = MutableStateFlow(0)

        dialog.diagName = "app-dialog:${spec.title?.trim().orEmpty().take(24)}"
        dialog.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (inButtonZoneFlow.value && itemsList.isNotEmpty()) {
                            inButtonZoneFlow.value = false
                            activeItemFlow.value = itemsList.lastIndex
                            Snapshot.sendApplyNotifications()
                        } else if (!inButtonZoneFlow.value && itemsList.isNotEmpty()) {
                            if (activeItemFlow.value > 0) {
                                activeItemFlow.value -= 1
                                Snapshot.sendApplyNotifications()
                            } else {
                                TvFocusSound.onBoundaryHit(a)
                            }
                        } else if (!spec.message.isNullOrBlank()) {
                            msgScrollDirFlow.value = -1
                            msgScrollTickFlow.value += 1
                            Snapshot.sendApplyNotifications()
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (!inButtonZoneFlow.value && itemsList.isNotEmpty()) {
                            if (activeItemFlow.value < itemsList.lastIndex) {
                                activeItemFlow.value += 1
                                Snapshot.sendApplyNotifications()
                            } else if (orderedCodes.isNotEmpty()) {
                                inButtonZoneFlow.value = true
                                Snapshot.sendApplyNotifications()
                            } else {
                                TvFocusSound.onBoundaryHit(a)
                            }
                        } else if (!spec.message.isNullOrBlank()) {
                            msgScrollDirFlow.value = 1
                            msgScrollTickFlow.value += 1
                            Snapshot.sendApplyNotifications()
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && inButtonZoneFlow.value && activeBtnFlow.value > 0) {
                        activeBtnFlow.value -= 1
                        Snapshot.sendApplyNotifications()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && inButtonZoneFlow.value && activeBtnFlow.value < orderedCodes.lastIndex) {
                        activeBtnFlow.value += 1
                        Snapshot.sendApplyNotifications()
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                        if (!inButtonZoneFlow.value && itemsList.isNotEmpty()) {
                            val idx = activeItemFlow.value.coerceIn(0, itemsList.lastIndex)
                            if (dialog.isShowing) dialog.dismiss()
                            spec.pick?.onClick(dialog, idx)
                        } else if (orderedCodes.isNotEmpty()) {
                            val code = orderedCodes[activeBtnFlow.value.coerceIn(0, orderedCodes.lastIndex)]
                            if (dialog.isShowing) dialog.dismiss()
                            spec.callbacks[code]?.onClick(dialog, code)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        spec.cancel?.onCancel(dialog)
                        if (dialog.isShowing) dialog.dismiss()
                    }
                    true
                }
                else -> false
            }
        }

        val composeView = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            val listState = rememberLazyListState(
                initialFirstVisibleItemIndex = (initialItemIdx - 2).coerceAtLeast(0),
            )
            val msgScrollState = rememberScrollState()
            val curItemIdx by activeItemFlow.collectAsState()
            val curBtnIdx by activeBtnFlow.collectAsState()
            val curInButtons by inButtonZoneFlow.collectAsState()
            val curMsgTick by msgScrollTickFlow.collectAsState()

            LaunchedEffect(curItemIdx, itemsList.size) {
                if (itemsList.isEmpty() || curItemIdx !in itemsList.indices) return@LaunchedEffect
                val visible = listState.layoutInfo.visibleItemsInfo
                val isComfortablyVisible = visible.any {
                    it.index == curItemIdx &&
                        it.offset >= 0 &&
                        it.offset + it.size <= listState.layoutInfo.viewportEndOffset
                }
                if (!isComfortablyVisible) {
                    val firstVis = visible.firstOrNull()?.index ?: 0
                    val target = if (curItemIdx < firstVis) {
                        (curItemIdx - 1).coerceAtLeast(0)
                    } else {
                        (curItemIdx - 3).coerceAtLeast(0)
                    }
                    runCatching { listState.scrollToItem(target) }
                }
            }

            LaunchedEffect(curMsgTick) {
                if (curMsgTick > 0) {
                    val delta = msgScrollDirFlow.value * 180
                    val next = (msgScrollState.value + delta).coerceIn(0, msgScrollState.maxValue)
                    runCatching { msgScrollState.animateScrollTo(next) }
                }
            }

            KinoComposePlaybackToolModals.ModalBackdrop(
                onDismiss = {
                    spec.cancel?.onCancel(dialog)
                    if (dialog.isShowing) dialog.dismiss()
                },
            ) {
                val isCompactConfirm = itemsList.isEmpty() && !spec.wide && (spec.message?.length ?: 0) <= 100
                val cardShape = RoundedCornerShape(if (isCompactConfirm) 24.dp else 22.dp)
                Column(
                    modifier = Modifier
                        .widthIn(
                            min = if (isCompactConfirm) 340.dp else 440.dp,
                            max = if (isCompactConfirm) 384.dp else if (spec.wide) 740.dp else 540.dp,
                        )
                        .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.84f).coerceAtLeast(320f).dp)
                        .clip(cardShape)
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, cardShape)
                        .padding(
                            horizontal = if (isCompactConfirm) 28.dp else 24.dp,
                            vertical = if (isCompactConfirm) 24.dp else 22.dp,
                        ),
                    horizontalAlignment = if (isCompactConfirm) Alignment.CenterHorizontally else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(if (isCompactConfirm) 14.dp else 12.dp),
                ) {
                    if (!spec.title.isNullOrBlank()) {
                        BasicText(
                            text = spec.title.orEmpty(),
                            style = TextStyle(
                                color = Color.White,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                textAlign = if (isCompactConfirm) TextAlign.Center else TextAlign.Start,
                            ),
                            modifier = if (isCompactConfirm) Modifier.fillMaxWidth() else Modifier,
                        )
                    }
                    if (!spec.message.isNullOrBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(msgScrollState),
                            horizontalAlignment = if (isCompactConfirm) Alignment.CenterHorizontally else Alignment.Start,
                        ) {
                            BasicText(
                                text = spec.message.orEmpty(),
                                style = TextStyle(
                                    color = Color(0xFFDDE3EE),
                                    fontSize = 14.5.sp,
                                    lineHeight = 22.sp,
                                    textAlign = if (isCompactConfirm) TextAlign.Center else TextAlign.Start,
                                ),
                                modifier = if (isCompactConfirm) Modifier.fillMaxWidth() else Modifier,
                            )
                        }
                    }
                    if (itemsList.isNotEmpty()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(itemsList) { idx, label ->
                                KinoComposePlaybackToolModals.ModalListRow(
                                    title = label,
                                    subtitle = if (idx == spec.selected) "当前已选" else "",
                                    selected = idx == spec.selected,
                                    deterministicFocus = !curInButtons && idx == curItemIdx,
                                    onClick = {
                                        activeItemFlow.value = idx
                                        if (dialog.isShowing) dialog.dismiss()
                                        spec.pick?.onClick(dialog, idx)
                                    },
                                )
                            }
                        }
                    }
                    if (orderedCodes.isNotEmpty()) {
                        if (isCompactConfirm) Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = if (isCompactConfirm) Arrangement.spacedBy(12.dp) else Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            orderedCodes.forEachIndexed { idx, code ->
                                if (!isCompactConfirm && idx > 0) Spacer(modifier = Modifier.width(10.dp))
                                val label = spec.buttons[code].orEmpty()
                                val baseBtnMod = if (isCompactConfirm) Modifier.weight(1f).height(42.dp) else Modifier
                                KinoComposePlaybackToolModals.ModalPillButton(
                                    text = label,
                                    primary = code == -1,
                                    deterministicFocus = curInButtons && idx == curBtnIdx,
                                    modifier = baseBtnMod,
                                    onClick = {
                                        activeBtnFlow.value = idx
                                        if (dialog.isShowing) dialog.dismiss()
                                        spec.callbacks[code]?.onClick(dialog, code)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        composeView.isFocusable = false
        composeView.isFocusableInTouchMode = false
        composeView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        composeView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        dialog.setContentView(composeView)
    }

    fun showNavCustomize(
        a: KinoAppHost,
        onDone: Runnable?,
    ) {
        if (!a.isHostAlive()) return
        val initial = TvNavConfig.load(a.asActivity())
        createOverlayDialog(a) { dismiss ->
            val modules = remember { mutableStateListOf<TvNavConfig.Module>().apply { addAll(initial) } }
            val firstFocus = remember { FocusRequester() }

            fun commit(updated: List<TvNavConfig.Module>) {
                modules.clear()
                modules.addAll(updated)
                TvNavConfig.save(a.asActivity(), updated)
            }

            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    firstFocus.requestFocus()
                } catch (_: Throwable) {
                }
            }

            KinoComposePlaybackToolModals.ModalBackdrop(
                onDismiss = {
                    dismiss()
                    onDone?.run()
                },
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 660.dp, max = 860.dp)
                        .fillMaxHeight(0.82f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xF2121722))
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            BasicText(
                                text = "顶部导航栏自定义",
                                style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                            )
                            BasicText(
                                text = "调整首页顶部导航模块顺序与显示状态",
                                style = TextStyle(color = Color(0xFFA7B3C8), fontSize = 12.5.sp),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "恢复默认",
                                onClick = {
                                    TvNavConfig.reset(a.asActivity())
                                    val def = TvNavConfig.load(a.asActivity())
                                    modules.clear()
                                    modules.addAll(def)
                                },
                            )
                            KinoComposePlaybackToolModals.ModalPillButton(
                                text = "完成",
                                primary = true,
                                modifier = Modifier.focusRequester(firstFocus),
                                onClick = {
                                    dismiss()
                                    onDone?.run()
                                },
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(modules) { idx, mod ->
                            val locked = TvNavConfig.isAlwaysVisible(mod.key)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0x1AFFFFFF))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BasicText(
                                    text = "${idx + 1}. ${mod.label}",
                                    modifier = Modifier.weight(1f),
                                    style = TextStyle(
                                        color = if (mod.visible) Color.White else Color(0xFF7D899E),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                                if (idx > 0) {
                                    KinoComposePlaybackToolModals.ModalPillButton(
                                        text = "上移",
                                        onClick = { commit(TvNavConfig.move(modules, idx, idx - 1)) },
                                    )
                                }
                                if (idx < modules.size - 1) {
                                    KinoComposePlaybackToolModals.ModalPillButton(
                                        text = "下移",
                                        onClick = { commit(TvNavConfig.move(modules, idx, idx + 1)) },
                                    )
                                }
                                if (!locked) {
                                    KinoComposePlaybackToolModals.ModalPillButton(
                                        text = if (mod.visible) "已显示" else "已隐藏",
                                        selected = mod.visible,
                                        onClick = { commit(TvNavConfig.setVisible(modules, mod.key, !mod.visible)) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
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

    fun showRuntimeLogDialog(
        a: KinoAppHost,
        displayText: String,
        lineCount: Int,
        onExportQr: () -> Unit,
        onClear: () -> Unit,
    ) {
        if (!a.isHostAlive()) return
        val activeBtnFlow = MutableStateFlow(0)
        val logScrollTickFlow = MutableStateFlow(0)
        val logScrollDirFlow = MutableStateFlow(0)

        createOverlayDialog(
            a = a,
            diagName = "runtime-log",
            onDialogCreated = { dlg ->
                dlg.onDispatchDpadKey = { ev ->
                    when (ev.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (ev.action == KeyEvent.ACTION_DOWN) {
                                logScrollDirFlow.value = -1
                                logScrollTickFlow.value += 1
                                Snapshot.sendApplyNotifications()
                            }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (ev.action == KeyEvent.ACTION_DOWN) {
                                logScrollDirFlow.value = 1
                                logScrollTickFlow.value += 1
                                Snapshot.sendApplyNotifications()
                            }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            if (ev.action == KeyEvent.ACTION_DOWN && activeBtnFlow.value > 0) {
                                activeBtnFlow.value -= 1
                                Snapshot.sendApplyNotifications()
                            }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            if (ev.action == KeyEvent.ACTION_DOWN && activeBtnFlow.value < 2) {
                                activeBtnFlow.value += 1
                                Snapshot.sendApplyNotifications()
                            }
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                            if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                                when (activeBtnFlow.value) {
                                    0 -> {
                                        if (dlg.isShowing) dlg.dismiss()
                                        onExportQr()
                                    }
                                    1 -> {
                                        onClear()
                                        if (dlg.isShowing) dlg.dismiss()
                                    }
                                    else -> {
                                        if (dlg.isShowing) dlg.dismiss()
                                    }
                                }
                            }
                            true
                        }
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                            if (ev.action == KeyEvent.ACTION_UP) {
                                if (dlg.isShowing) dlg.dismiss()
                            }
                            true
                        }
                        else -> false
                    }
                }
            },
        ) { dismiss ->
            val scrollState = rememberScrollState()
            val curBtn by activeBtnFlow.collectAsState()
            val curScrollTick by logScrollTickFlow.collectAsState()

            LaunchedEffect(curScrollTick) {
                if (curScrollTick > 0) {
                    val delta = logScrollDirFlow.value * 260
                    val next = (scrollState.value + delta).coerceIn(0, scrollState.maxValue)
                    runCatching { scrollState.animateScrollTo(next) }
                }
            }

            KinoComposePlaybackToolModals.ModalBackdrop(onDismiss = dismiss) {
                val cardShape = RoundedCornerShape(22.dp)
                Column(
                    modifier = Modifier
                        .widthIn(min = 680.dp, max = 900.dp)
                        .fillMaxHeight(0.80f)
                        .clip(cardShape)
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, cardShape)
                        .padding(horizontal = 26.dp, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = "运行日志",
                            style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0x22FFFFFF))
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            BasicText(
                                text = if (lineCount > 0) "共 $lineCount 行 · 上下键滚动 · 左右键选按钮" else "暂无异常记录",
                                style = TextStyle(color = Color(0xFFB6C0D2), fontSize = 12.sp),
                            )
                        }
                    }

                    val logShape = RoundedCornerShape(14.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .clip(logShape)
                            .background(Color(0xFF080A0E))
                            .border(1.dp, Color(0x28FFFFFF), logShape)
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .verticalScroll(scrollState),
                    ) {
                        BasicText(
                            text = displayText,
                            style = TextStyle(
                                color = Color(0xFFE2E8F0),
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "扫码导出",
                            primary = true,
                            deterministicFocus = curBtn == 0,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                            onClick = {
                                activeBtnFlow.value = 0
                                dismiss()
                                onExportQr()
                            },
                        )
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "清空记录",
                            deterministicFocus = curBtn == 1,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                            onClick = {
                                activeBtnFlow.value = 1
                                onClear()
                                dismiss()
                            },
                        )
                        KinoComposePlaybackToolModals.ModalPillButton(
                            text = "关闭",
                            deterministicFocus = curBtn == 2,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                            onClick = {
                                activeBtnFlow.value = 2
                                dismiss()
                            },
                        )
                    }
                }
            }
        }
    }

}
