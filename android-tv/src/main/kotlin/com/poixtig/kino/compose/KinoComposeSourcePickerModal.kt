// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import com.poixtig.kino.MotionTokens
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.KinoSourcePickerSnapshotCache
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoSourceHost
import com.poixtig.kino.SourcePicker
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import kotlinx.coroutines.delay

/**
 * Unified Split-Pane Apple TV+ x Infuse Obsidian Glass Source Workbench for [SourcePicker].
 * - Single unified entry point for switching, batch multi-select (batch pin / batch group / batch delete),
 *   reordering, warehouse switching, subscriptions, health verify/clean, and trash restore.
 * - Opens scrolled and focused directly on the currently active source with zero per-card animation lag.
 */
internal object KinoComposeSourcePickerModal {

    fun show(
        a: KinoSourceHost,
        requestedGroup: String?,
        origin: SourcePicker.Origin?,
    ): Dialog {
        val snapState = mutableStateOf(a.obtainSourcePickerSnapshot())
        val initialSnap = snapState.value
        val initialGroup = if (!requestedGroup.isNullOrBlank() && initialSnap.rowsByGroup.containsKey(requestedGroup)) {
            requestedGroup
        } else {
            "全部"
        }
        val selectedGroupState = mutableStateOf(initialGroup)
        val batchModeState = mutableStateOf(false)
        val selectedKeysState = mutableStateOf<Set<String>>(emptySet())
        val pickingBatchGroupState = mutableStateOf(false)

        fun reloadSnapshotInPlace() {
            KinoSourcePickerSnapshotCache.invalidatePickerCache()
            val fresh = a.obtainSourcePickerSnapshot()
            snapState.value = fresh
            val validKeys = fresh.allRows.map { it.key }.toSet()
            selectedKeysState.value = selectedKeysState.value.intersect(validKeys)
            if (selectedGroupState.value != "全部" && !fresh.rowsByGroup.containsKey(selectedGroupState.value)) {
                selectedGroupState.value = "全部"
            }
        }

        val dlg = com.poixtig.kino.TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply { diagName = "compose-source-picker" }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val snap = snapState.value
            val activeGroup = selectedGroupState.value
            val batchMode = batchModeState.value
            val selectedKeys = selectedKeysState.value
            val pickingBatchGroup = pickingBatchGroupState.value
            val rows = remember(snap, activeGroup) {
                if (activeGroup == "全部") {
                    snap.allRows
                } else {
                    snap.rowsByGroup[activeGroup].orEmpty()
                }
            }
            val targetGroups = remember(snap) {
                val base = snap.filterGroups.filter { it != "全部" }.toMutableList()
                for (preset in listOf("电影", "剧集", "动漫", "综艺", "网盘", "4K", "备用")) {
                    if (preset !in base) base.add(preset)
                }
                base
            }
            val warehouseName = a.currentConfig?.warehouse?.trim().orEmpty()
            SourceWorkbenchContent(
                activity = a,
                warehouseName = warehouseName,
                siteCount = snap.siteCount,
                groups = snap.filterGroups,
                groupCounts = snap.groupCounts,
                targetGroups = targetGroups,
                activeGroup = activeGroup,
                batchMode = batchMode,
                selectedKeys = selectedKeys,
                pickingBatchGroup = pickingBatchGroup,
                rows = rows,
                multiGroupAllView = activeGroup == "全部" && snap.multiGroupAllView,
                onSelectGroup = {
                    selectedGroupState.value = it
                    pickingBatchGroupState.value = false
                },
                onToggleBatchMode = {
                    val next = !batchModeState.value
                    batchModeState.value = next
                    pickingBatchGroupState.value = false
                    if (!next) selectedKeysState.value = emptySet()
                },
                onSelectAllInGroup = {
                    val groupKeys = rows.map { it.key }.toSet()
                    if (groupKeys.isNotEmpty() && groupKeys.all { it in selectedKeysState.value }) {
                        selectedKeysState.value = selectedKeysState.value - groupKeys
                    } else {
                        selectedKeysState.value = selectedKeysState.value + groupKeys
                    }
                },
                onClearSelection = {
                    selectedKeysState.value = emptySet()
                    pickingBatchGroupState.value = false
                },
                onBatchPin = {
                    val picked = selectedKeysState.value
                    if (picked.isEmpty()) {
                        a.showToast("请先勾选要置顶的片源")
                    } else {
                        val allKeys = snap.allRows.map { it.key }
                        val pinned = allKeys.filter { it in picked }
                        val rest = allKeys.filter { it !in picked }
                        if (a.reorderSourceSites(pinned + rest)) {
                            a.showToast("已置顶 ${pinned.size} 个片源")
                            selectedKeysState.value = emptySet()
                            pickingBatchGroupState.value = false
                            reloadSnapshotInPlace()
                        }
                    }
                },
                onBatchDelete = {
                    val picked = selectedKeysState.value.toList()
                    if (picked.isEmpty()) {
                        a.showToast("请先勾选要删除的片源")
                    } else {
                        val removed = a.removeSourceSites(picked)
                        if (removed > 0) {
                            a.showToast("已删除 $removed 个片源，可在左侧回收站恢复")
                            selectedKeysState.value = emptySet()
                            pickingBatchGroupState.value = false
                            reloadSnapshotInPlace()
                        } else {
                            a.showToast("未能删除所选片源")
                        }
                    }
                },
                onToggleBatchGroupPicker = {
                    if (selectedKeysState.value.isEmpty()) {
                        a.showToast("请先勾选要分组的片源")
                    } else {
                        pickingBatchGroupState.value = !pickingBatchGroupState.value
                    }
                },
                onApplyBatchGroup = { newGroup ->
                    val picked = selectedKeysState.value.toList()
                    if (picked.isNotEmpty()) {
                        val updated = a.setSourceSitesGroup(picked, newGroup)
                        if (updated > 0) {
                            a.showToast("已将 $updated 个片源归入「$newGroup」")
                            selectedKeysState.value = emptySet()
                            pickingBatchGroupState.value = false
                            reloadSnapshotInPlace()
                        }
                    }
                },
                onClickSite = { row ->
                    if (batchMode) {
                        val cur = selectedKeysState.value
                        selectedKeysState.value = if (row.key in cur) cur - row.key else cur + row.key
                    } else {
                        a.handleSourceSiteSelected(dlg, origin, row, activeGroup)
                    }
                },
                onOpenReorder = {
                    if (a.currentConfig == null || a.currentConfig!!.sites.isEmpty()) {
                        a.showToast("暂无可调序的线路")
                    } else {
                        dlg.dismiss()
                        a.showSourceReorderDialog()
                    }
                },
                onOpenClean = {
                    dlg.dismiss()
                    a.showSourceCleanDialog {
                        KinoSourcePickerSnapshotCache.invalidatePickerCache()
                        a.refreshActiveScreen()
                    }
                },
                onOpenVerify = {
                    dlg.dismiss()
                    a.showSourceVerifyDialog {
                        KinoSourcePickerSnapshotCache.invalidatePickerCache()
                        a.refreshActiveScreen()
                    }
                },
                onOpenImport = {
                    dlg.dismiss()
                    a.openImportSourceModal()
                },
                onOpenWarehouses = {
                    dlg.dismiss()
                    a.showSourceWarehousesDialog()
                },
                onOpenSavedConfigs = {
                    dlg.dismiss()
                    a.showLegacySavedConfigsDialog()
                },
                onOpenRestore = {
                    dlg.dismiss()
                    a.showRestoreRemovedSourcesDialog()
                },
                onDismiss = { dlg.dismiss() },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dlg.setOnDismissListener {
            a.clearActiveSourceDialog(dlg)
            focusToken?.restore()
        }
        a.registerActiveSourceDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "source-picker-compose")
        dlg.show()
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = 5894
            }
            win.decorView.post {
                cv.isFocusable = true
                cv.isFocusableInTouchMode = false
                cv.requestFocus()
            }
        }
        return dlg
    }
}

private val WorkbenchModalShape = RoundedCornerShape(KinoComposeTokens.RadiusModal)
private val SidebarPanelShape = RoundedCornerShape(16.dp)
private val SidebarItemShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
private val SourceCardShape = RoundedCornerShape(12.dp)
private val ModePillShape = RoundedCornerShape(999.dp)
private val BatchBarShape = RoundedCornerShape(12.dp)

@Composable
private fun SourceWorkbenchContent(
    activity: KinoAppHost,
    warehouseName: String,
    siteCount: Int,
    groups: List<String>,
    groupCounts: Map<String, Int>,
    targetGroups: List<String>,
    activeGroup: String,
    batchMode: Boolean,
    selectedKeys: Set<String>,
    pickingBatchGroup: Boolean,
    rows: List<SourcePicker.SiteRow>,
    multiGroupAllView: Boolean,
    onSelectGroup: (String) -> Unit,
    onToggleBatchMode: () -> Unit,
    onSelectAllInGroup: () -> Unit,
    onClearSelection: () -> Unit,
    onBatchPin: () -> Unit,
    onBatchDelete: () -> Unit,
    onToggleBatchGroupPicker: () -> Unit,
    onApplyBatchGroup: (String) -> Unit,
    onClickSite: (SourcePicker.SiteRow) -> Unit,
    onOpenReorder: () -> Unit,
    onOpenClean: () -> Unit,
    onOpenVerify: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenWarehouses: () -> Unit,
    onOpenSavedConfigs: () -> Unit,
    onOpenRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val activeIdx = remember(rows) { rows.indexOfFirst { it.current }.coerceAtLeast(0) }
    val initialScrollIdx = remember(activeIdx) { (activeIdx - 3).coerceAtLeast(0) }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialScrollIdx)
    val initialRequester = remember { FocusRequester() }
    val firstGroupRequester = remember { FocusRequester() }
    val batchBarRequester = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    var anyChildFocused by remember { mutableStateOf(false) }
    var gridReady by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val enterProgress = 1f

    // Wait for the Dialog window to actually gain window focus and the grid to finish its first
    // layout pass before requesting Compose focus (eliminates dead initial D-pad presses).
    LaunchedEffect(rows.isNotEmpty(), activeIdx, windowFocused, gridReady) {
        if (!windowFocused) return@LaunchedEffect
        if (!focusedOnce || !anyChildFocused) {
            if (rows.isNotEmpty()) {
                runCatching { gridState.scrollToItem((activeIdx - 3).coerceAtLeast(0)) }
                withFrameNanos { }
                for (attempt in 0 until 8) {
                    if (anyChildFocused) {
                        focusedOnce = true
                        break
                    }
                    if (attempt > 0) delay(16L)
                    runCatching { initialRequester.requestFocus() }
                    withFrameNanos { }
                    if (anyChildFocused) {
                        focusedOnce = true
                        break
                    }
                }
            }
            if (!anyChildFocused) {
                runCatching { firstGroupRequester.requestFocus() }
                withFrameNanos { }
                if (anyChildFocused) focusedOnce = true
            }
        }
    }

    val allInGroupSelected = rows.isNotEmpty() && rows.all { it.key in selectedKeys }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim.copy(alpha = 0.82f * enterProgress))
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && !anyChildFocused &&
                    (ev.key == Key.DirectionUp || ev.key == Key.DirectionDown ||
                        ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight)
                ) {
                    // Recover focus without swallowing the user's first directional press so
                    // navigation responds immediately on the very first click.
                    runCatching { initialRequester.requestFocus() }
                        .onFailure { runCatching { firstGroupRequester.requestFocus() } }
                }
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    if (pickingBatchGroup) {
                        onToggleBatchGroupPicker()
                    } else if (batchMode) {
                        onToggleBatchMode()
                    } else {
                        onDismiss()
                    }
                    true
                } else if (ev.type == KeyEventType.KeyUp && ev.key == Key.Menu) {
                    if (!batchMode) {
                        onToggleBatchMode()
                    } else {
                        runCatching { batchBarRequester.requestFocus() }
                    }
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .fillMaxHeight(0.86f)
                .graphicsLayer {
                    val s = 0.965f + 0.035f * enterProgress
                    scaleX = s
                    scaleY = s
                    alpha = enterProgress
                }
                .clip(WorkbenchModalShape)
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, WorkbenchModalShape)
                .padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // ==================== LEFT SIDEBAR: Groups & Quick Management ====================
            Column(
                modifier = Modifier
                    .width(214.dp)
                    .fillMaxHeight()
                    .clip(SidebarPanelShape)
                    .background(KinoComposeTokens.SurfaceGlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, SidebarPanelShape)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    BasicText(
                        text = "片源管理",
                        maxLines = 1,
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = if (warehouseName.isNotBlank()) "$warehouseName · $siteCount 源" else "共 $siteCount 条可用线路",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(KinoComposeTokens.StrokeHairline),
                )

                // Vertical Group List
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    itemsIndexed(groups, key = { _, g -> "side-grp-$g" }, contentType = { _, _ -> "source-side-group" }) { idx, g ->
                        val count = groupCounts[g] ?: 0
                        SidebarNavItem(
                            label = g,
                            trailing = count.toString(),
                            selected = activeGroup == g,
                            focusRequester = if (idx == 0) firstGroupRequester else null,
                            onFocused = { if (focusedOnce && activeGroup != g) onSelectGroup(g) },
                            onClick = { onSelectGroup(g) },
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(KinoComposeTokens.StrokeHairline),
                )

                // Compact Management Shortcuts (3 clean pairs)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        SidebarMiniAction("导入片源", Modifier.weight(1f), onOpenImport)
                        SidebarMiniAction("切换仓库", Modifier.weight(1f), onOpenWarehouses)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        SidebarMiniAction("订阅列表", Modifier.weight(1f), onOpenSavedConfigs)
                        SidebarMiniAction("回收站", Modifier.weight(1f), onOpenRestore)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        SidebarMiniAction("一键核验", Modifier.weight(1f), onOpenVerify)
                        SidebarMiniAction("一键清理", Modifier.weight(1f), onOpenClean)
                    }
                }
            }

            // ==================== RIGHT STAGE: Simple Header + Optional Batch Bar + 3-Col Grid ====================
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Header Strip (only 3 crystal-clear actions: Batch Multi-Select / Reorder / Close)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            text = if (activeGroup == "全部") "全部片源 (${rows.size})" else "$activeGroup (${rows.size})",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                        BasicText(
                            text = if (batchMode) {
                                "已勾选 ${selectedKeys.size} 个 · 点卡片勾选，按菜单键直达操作栏，按返回键退出"
                            } else {
                                "选择片源切换，或进入「批量操作」多选管理"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = if (batchMode) Color(0xFFE2E8F0) else KinoComposeTokens.TextSecondary,
                                fontSize = 12.sp,
                            ),
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompactModePill(
                            label = if (batchMode) "完成批量" else "批量操作",
                            active = batchMode,
                            activeBg = Color(0x2EFFFFFF),
                            onClick = onToggleBatchMode,
                        )
                        CompactModePill(
                            label = "自由调序",
                            active = false,
                            activeBg = KinoComposeTokens.GlassHigh,
                            onClick = onOpenReorder,
                        )
                        CompactModePill(
                            label = "关闭",
                            active = false,
                            activeBg = KinoComposeTokens.GlassHigh,
                            onClick = onDismiss,
                        )
                    }
                }

                // In-Place Batch Operations Bar (appears cleanly only when batchMode is active)
                if (batchMode) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(BatchBarShape)
                            .background(KinoComposeTokens.GlassLow)
                            .border(1.dp, Color(0x40FFFFFF), BatchBarShape)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            item("b-all") {
                                CompactModePill(
                                    label = if (allInGroupSelected) "取消全选本组" else "全选本组",
                                    active = allInGroupSelected,
                                    activeBg = KinoComposeTokens.GlassHigh,
                                    focusRequester = batchBarRequester,
                                    onClick = onSelectAllInGroup,
                                )
                            }
                            item("b-pin") {
                                CompactModePill(
                                    label = if (selectedKeys.isNotEmpty()) "批量置顶 (${selectedKeys.size})" else "批量置顶",
                                    active = false,
                                    activeBg = Color(0x28FFFFFF),
                                    onClick = onBatchPin,
                                )
                            }
                            item("b-grp") {
                                CompactModePill(
                                    label = if (selectedKeys.isNotEmpty()) "批量分组 (${selectedKeys.size})" else "批量分组",
                                    active = pickingBatchGroup,
                                    activeBg = Color(0x33F5C451),
                                    onClick = onToggleBatchGroupPicker,
                                )
                            }
                            item("b-del") {
                                CompactModePill(
                                    label = if (selectedKeys.isNotEmpty()) "批量删除 (${selectedKeys.size})" else "批量删除",
                                    active = selectedKeys.isNotEmpty(),
                                    activeBg = Color(0x44FF453A),
                                    onClick = onBatchDelete,
                                )
                            }
                            if (selectedKeys.isNotEmpty()) {
                                item("b-clr") {
                                    CompactModePill(
                                        label = "清空勾选",
                                        active = false,
                                        activeBg = KinoComposeTokens.GlassLow,
                                        onClick = onClearSelection,
                                    )
                                }
                            }
                        }

                        // Inline target group picker when "批量分组" is tapped
                        if (pickingBatchGroup) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                item("bg-lbl") {
                                    BasicText(
                                        text = "归入分组：",
                                        style = TextStyle(
                                            color = KinoComposeTokens.CinemaGold,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    )
                                }
                                itemsIndexed(targetGroups, key = { _, g -> "tgrp-$g" }, contentType = { _, _ -> "source-target-group" }) { _, g ->
                                    CompactModePill(
                                        label = g,
                                        active = false,
                                        activeBg = KinoComposeTokens.GlassHigh,
                                        onClick = { onApplyBatchGroup(g) },
                                    )
                                }
                            }
                        }
                    }
                }

                // 3-Column Lightweight Rich Source Cards
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (rows.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            BasicText(
                                text = "当前分组暂无片源，请在左侧点击「导入片源」或「切换仓库」",
                                style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 14.sp),
                            )
                        }
                    } else {
                        LazyVerticalGrid(
                            state = gridState,
                            columns = GridCells.Fixed(3),
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .onGloballyPositioned { if (!gridReady) gridReady = true },
                        ) {
                            itemsIndexed(rows, key = { _, r -> r.key }, contentType = { _, _ -> "source-picker-row" }) { idx, row ->
                                SourceWorkbenchCard(
                                    row = row,
                                    subtitle = if (multiGroupAllView) row.subtitleMultiGroup else row.subtitleSingleGroup,
                                    batchMode = batchMode,
                                    checked = row.key in selectedKeys,
                                    focusRequester = if (idx == activeIdx) initialRequester else null,
                                    onClick = {
                                        TvFocusSound.onConfirmKey(activity)
                                        onClickSite(row)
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

@Composable
private fun SidebarNavItem(
    label: String,
    trailing: String,
    selected: Boolean,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        selected -> KinoComposeTokens.GlassHigh
        else -> Color.Transparent
    }
    val stroke = when {
        focused -> KinoComposeTokens.FocusRimWhite
        selected -> KinoComposeTokens.StrokeSpecular
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SidebarItemShape)
            .background(bg, SidebarItemShape)
            .border(if (focused) 2.dp else 1.dp, stroke, SidebarItemShape)
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged {
                focused = it.hasFocus
                if (it.hasFocus) onFocused()
            }
            .tvConfirmKey(enabled = true, onClick = onClick)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = 13.sp,
                fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Medium,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
            ),
            modifier = Modifier.weight(1f),
        )
        BasicText(
            text = trailing,
            maxLines = 1,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextMuted,
            ),
        )
    }
}

@Composable
private fun SidebarMiniAction(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .clip(SidebarItemShape)
            .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassLow, SidebarItemShape)
            .border(1.dp, if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline, SidebarItemShape)
            .onFocusChanged { focused = it.hasFocus }
            .tvConfirmKey(enabled = true, onClick = onClick)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
            ),
        )
    }
}

@Composable
private fun CompactModePill(
    label: String,
    active: Boolean,
    activeBg: Color,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val bg = when {
        focused -> KinoComposeTokens.FocusFillPearl
        active -> activeBg
        else -> KinoComposeTokens.GlassLow
    }
    val stroke = when {
        focused -> KinoComposeTokens.FocusRimWhite
        active -> KinoComposeTokens.StrokeSpecular
        else -> KinoComposeTokens.StrokeHairline
    }
    Box(
        modifier = Modifier
            .clip(ModePillShape)
            .background(bg, ModePillShape)
            .border(1.dp, stroke, ModePillShape)
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged { focused = it.hasFocus }
            .tvConfirmKey(enabled = true, onClick = onClick)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = if (focused || active) FontWeight.Bold else FontWeight.Medium,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
            ),
        )
    }
}

@Composable
private fun SourceWorkbenchCard(
    row: SourcePicker.SiteRow,
    subtitle: String,
    batchMode: Boolean,
    checked: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val bgColor = when {
        focused -> KinoComposeTokens.FocusFillPearl
        checked -> Color(0x28FFFFFF)
        row.current -> Color(0x28F5C451)
        else -> KinoComposeTokens.GlassLow
    }
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        checked -> Color(0xCCFFFFFF)
        row.current -> KinoComposeTokens.CinemaGold
        else -> KinoComposeTokens.StrokeHairline
    }
    val dotColor = when {
        focused -> KinoComposeTokens.TextOnFocus
        row.current -> KinoComposeTokens.CinemaGold
        else -> Color(0xFF34D399)
    }

    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val cardScaleState = animateFloatAsState(
        targetValue = if (focused) 1.032f else 1f,
        animationSpec = if (weakGpu) snap() else tween(durationMillis = MotionTokens.DURATION_MICRO_MS, easing = FastOutSlowInEasing),
        label = "sourceCardScale",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val sc = cardScaleState.value
                scaleX = sc
                scaleY = sc
            }
            .clip(SourceCardShape)
            .background(bgColor, SourceCardShape)
            .border(if (focused) 2.4.dp else if (checked || row.current) 1.5.dp else 1.dp, if (focused) KinoComposeTokens.FocusRimWhite else borderColor, SourceCardShape)
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged { focused = it.hasFocus }
            .tvConfirmKey(enabled = true, onClick = onClick)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (batchMode) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                        .background(
                            when {
                                checked && focused -> KinoComposeTokens.TextOnFocus
                                checked -> Color(0xFFEAEFF7)
                                else -> Color.Transparent
                            },
                        )
                        .border(
                            1.2.dp,
                            if (focused) KinoComposeTokens.TextOnFocus else if (checked) Color(0xFFEAEFF7) else KinoComposeTokens.StrokeSpecular,
                            RoundedCornerShape(KinoComposeTokens.RadiusBadge),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (checked) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.TextOnFocus),
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            BasicText(
                text = row.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = if (focused || row.current || checked) FontWeight.Bold else FontWeight.SemiBold,
                ),
                modifier = Modifier.weight(1f),
            )
            if (!batchMode && row.current) {
                BasicText(
                    text = "当前",
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.CinemaGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
        BasicText(
            text = subtitle.ifBlank { "可用线路" },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = if (focused) KinoComposeTokens.TextOnFocus.copy(alpha = 0.72f) else KinoComposeTokens.TextMuted,
                fontSize = 12.sp,
            ),
        )
    }
}
