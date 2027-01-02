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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalInputModeManager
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
import androidx.compose.ui.focus.focusRestorer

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
        val primaryModeState = mutableStateOf(false)
        val batchModeState = mutableStateOf(false)
        val selectedKeysState = mutableStateOf<Set<String>>(emptySet())
        val pickingBatchGroupState = mutableStateOf(false)
        val trashModeState = mutableStateOf(false)
        val trashBatchModeState = mutableStateOf(false)
        val selectedTrashIdsState = mutableStateOf<Set<String>>(emptySet())
        val removedSitesState = mutableStateOf(a.listRemovedSources())
        val deviceProfileState = mutableStateOf(com.poixtig.kino.KinoDeviceProfiler.probeCached())
        if (deviceProfileState.value == null) {
            com.poixtig.kino.KinoDeviceProfiler.probeAsync(a) { probed ->
                deviceProfileState.value = probed
            }
        }

        fun reloadSnapshotInPlace() {
            KinoSourcePickerSnapshotCache.invalidatePickerCache()
            val fresh = a.obtainSourcePickerSnapshot()
            snapState.value = fresh
            val freshRemoved = a.listRemovedSources()
            removedSitesState.value = freshRemoved
            val validTrashIds = freshRemoved.map { it.first }.toSet()
            selectedTrashIdsState.value = selectedTrashIdsState.value.intersect(validTrashIds)
            if (freshRemoved.isEmpty() && trashModeState.value) {
                trashModeState.value = false
                trashBatchModeState.value = false
            }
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
        val windowFocusEpochState = mutableIntStateOf(0)
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val snap = snapState.value
            val activeGroup = selectedGroupState.value
            val primaryMode = primaryModeState.value
            val batchMode = batchModeState.value
            val primaryCount = remember(snap) { snap.allRows.count { it.primaryRank != Int.MAX_VALUE } }
            val selectedKeys = selectedKeysState.value
            val pickingBatchGroup = pickingBatchGroupState.value
            val trashMode = trashModeState.value
            val trashBatchMode = trashBatchModeState.value
            val selectedTrashIds = selectedTrashIdsState.value
            val removedSites = removedSitesState.value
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
            val deviceProfile = deviceProfileState.value
            SourceWorkbenchContent(
                activity = a,
                deviceProfile = deviceProfile,
                warehouseName = warehouseName,
                siteCount = snap.siteCount,
                groups = snap.filterGroups,
                groupCounts = snap.groupCounts,
                targetGroups = targetGroups,
                activeGroup = activeGroup,
                primaryMode = primaryMode,
                primaryCount = primaryCount,
                batchMode = batchMode,
                selectedKeys = selectedKeys,
                pickingBatchGroup = pickingBatchGroup,
                trashMode = trashMode,
                trashBatchMode = trashBatchMode,
                selectedTrashIds = selectedTrashIds,
                removedSites = removedSites,
                rows = rows,
                multiGroupAllView = activeGroup == "全部" && snap.multiGroupAllView,
                onSelectGroup = {
                    trashModeState.value = false
                    trashBatchModeState.value = false
                    selectedTrashIdsState.value = emptySet()
                    selectedGroupState.value = it
                    pickingBatchGroupState.value = false
                },
                onTogglePrimaryMode = {
                    val next = !primaryModeState.value
                    primaryModeState.value = next
                    if (next) {
                        batchModeState.value = false
                        pickingBatchGroupState.value = false
                        selectedKeysState.value = emptySet()
                        trashModeState.value = false
                        trashBatchModeState.value = false
                    }
                },
                onClearPrimarySources = {
                    val cleared = a.clearPrimarySourceSites()
                    if (cleared > 0) {
                        a.showToast("已清空 $cleared 个优先主源（将跟随上次选择）")
                        reloadSnapshotInPlace()
                    } else {
                        a.showToast("当前尚未设置优先主源")
                    }
                },
                onBatchSetPrimary = {
                    val picked = selectedKeysState.value.toList()
                    if (picked.isEmpty()) {
                        a.showToast("请先勾选要设为优先主源的片源")
                    } else {
                        val added = a.addPrimarySourceSites(picked)
                        if (added > 0) {
                            a.showToast("已将 $added 个片源设为优先主源（热门/点片最先匹配）")
                            selectedKeysState.value = emptySet()
                            pickingBatchGroupState.value = false
                            reloadSnapshotInPlace()
                        }
                    }
                },
                onToggleBatchMode = {
                    val next = !batchModeState.value
                    batchModeState.value = next
                    pickingBatchGroupState.value = false
                    if (next) primaryModeState.value = false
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
                    if (primaryMode) {
                        val nowPrimary = a.togglePrimarySourceSite(row.site)
                        a.showToast(
                            if (nowPrimary) "已将「${row.name}」设为优先主源（点片/热门最先匹配）"
                            else "已取消「${row.name}」的优先主源",
                        )
                        reloadSnapshotInPlace()
                    } else if (batchMode) {
                        val cur = selectedKeysState.value
                        selectedKeysState.value = if (row.key in cur) cur - row.key else cur + row.key
                    } else {
                        a.handleSourceSiteSelected(dlg, origin, row, activeGroup)
                    }
                },
                onOpenReorder = {
                    if (a.currentConfig?.sites.isNullOrEmpty()) {
                        a.showToast("暂无可调序的线路")
                    } else {
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        a.showSourceReorderDialog()
                    }
                },
                onOpenClean = {
                    val beforeActiveKey = snapState.value.allRows.firstOrNull { it.current }?.key.orEmpty()
                    a.showSourceCleanDialog {
                        KinoSourcePickerSnapshotCache.invalidatePickerCache()
                        reloadSnapshotInPlace()
                        val afterActiveKey = snapState.value.allRows.firstOrNull { it.current }?.key.orEmpty()
                        if (beforeActiveKey.isNotEmpty() && afterActiveKey != beforeActiveKey) {
                            a.refreshActiveScreen()
                        }
                    }
                },
                onOpenVerify = {
                    val beforeActiveKey = snapState.value.allRows.firstOrNull { it.current }?.key.orEmpty()
                    a.showSourceVerifyDialog {
                        KinoSourcePickerSnapshotCache.invalidatePickerCache()
                        reloadSnapshotInPlace()
                        val afterActiveKey = snapState.value.allRows.firstOrNull { it.current }?.key.orEmpty()
                        if (beforeActiveKey.isNotEmpty() && afterActiveKey != beforeActiveKey) {
                            a.refreshActiveScreen()
                        }
                    }
                },
                onOpenImport = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    a.openImportSourceModal()
                },
                onOpenWarehouses = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    a.showSourceWarehousesDialog()
                },
                onOpenSavedConfigs = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    a.showLegacySavedConfigsDialog()
                },
                onOpenRestore = {
                    val freshRemoved = a.listRemovedSources()
                    removedSitesState.value = freshRemoved
                    if (freshRemoved.isEmpty()) {
                        a.showToast("回收站为空，没有已删除的片源")
                        trashModeState.value = false
                    } else {
                        primaryModeState.value = false
                        batchModeState.value = false
                        pickingBatchGroupState.value = false
                        trashModeState.value = !trashModeState.value
                    }
                },
                onToggleTrashBatchMode = {
                    val next = !trashBatchModeState.value
                    trashBatchModeState.value = next
                    if (!next) selectedTrashIdsState.value = emptySet()
                },
                onToggleTrashSelectAll = {
                    val allIds = removedSitesState.value.map { it.first }.toSet()
                    selectedTrashIdsState.value =
                        if (allIds.isNotEmpty() && allIds.all { it in selectedTrashIdsState.value }) {
                            emptySet()
                        } else {
                            allIds
                        }
                },
                onRestoreSelectedTrash = {
                    val picked = selectedTrashIdsState.value.toList()
                    if (picked.isEmpty()) {
                        a.showToast("请先勾选要恢复的片源")
                    } else {
                        var restoredTotal = 0
                        for (id in picked) {
                            restoredTotal += a.restoreRemovedSource(id)
                        }
                        if (restoredTotal > 0) {
                            a.showToast("已批量恢复 $restoredTotal 个片源")
                            selectedTrashIdsState.value = emptySet()
                            trashBatchModeState.value = false
                            reloadSnapshotInPlace()
                        } else {
                            a.showToast("未能恢复所选片源")
                        }
                    }
                },
                onRestoreSite = { siteId, title ->
                    if (trashBatchModeState.value) {
                        val cur = selectedTrashIdsState.value
                        selectedTrashIdsState.value = if (siteId in cur) cur - siteId else cur + siteId
                    } else {
                        val restored = a.restoreRemovedSource(siteId)
                        if (restored > 0) {
                            a.showToast("已恢复片源：$title")
                            reloadSnapshotInPlace()
                        } else {
                            a.showToast("未能恢复该片源")
                        }
                    }
                },
                onRestoreAll = {
                    val restored = a.restoreRemovedSource(null)
                    if (restored > 0) {
                        a.showToast("已全部恢复 $restored 个片源")
                        trashModeState.value = false
                        trashBatchModeState.value = false
                        selectedTrashIdsState.value = emptySet()
                        reloadSnapshotInPlace()
                    }
                },
                onExitTrashMode = {
                    trashModeState.value = false
                    trashBatchModeState.value = false
                    selectedTrashIdsState.value = emptySet()
                },
                windowFocusEpoch = windowFocusEpochState.intValue,
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dlg.onWindowFocusGained = {
            windowFocusEpochState.intValue = windowFocusEpochState.intValue + 1
        }
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveSourceDialog(dlg)
            focusToken?.restore()
        }
        a.registerActiveSourceDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "source-picker-compose")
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
            // Let Compose's window-focused LaunchedEffect focus the active source card directly
            // without stealing initial View focus onto the left sidebar.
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
    deviceProfile: com.poixtig.kino.KinoDeviceProfiler.DeviceProfile?,
    warehouseName: String,
    siteCount: Int,
    groups: List<String>,
    groupCounts: Map<String, Int>,
    targetGroups: List<String>,
    activeGroup: String,
    primaryMode: Boolean,
    primaryCount: Int,
    batchMode: Boolean,
    selectedKeys: Set<String>,
    pickingBatchGroup: Boolean,
    trashMode: Boolean,
    trashBatchMode: Boolean,
    selectedTrashIds: Set<String>,
    removedSites: List<Pair<String, String>>,
    rows: List<SourcePicker.SiteRow>,
    multiGroupAllView: Boolean,
    onSelectGroup: (String) -> Unit,
    onTogglePrimaryMode: () -> Unit,
    onClearPrimarySources: () -> Unit,
    onBatchSetPrimary: () -> Unit,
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
    onToggleTrashBatchMode: () -> Unit,
    onToggleTrashSelectAll: () -> Unit,
    onRestoreSelectedTrash: () -> Unit,
    onRestoreSite: (String, String) -> Unit,
    onRestoreAll: () -> Unit,
    onExitTrashMode: () -> Unit,
    windowFocusEpoch: Int = 0,
    onDismiss: () -> Unit,
) {
    val activeIdx = remember(rows) { rows.indexOfFirst { it.current }.coerceAtLeast(0) }
    val initialScrollIdx = remember(activeIdx) { (activeIdx - 3).coerceAtLeast(0) }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialScrollIdx)
    val initialRequester = remember { FocusRequester() }
    val firstTrashRequester = remember { FocusRequester() }
    val firstGroupRequester = remember { FocusRequester() }
    val batchBarRequester = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    var initialCardFocused by remember { mutableStateOf(false) }
    var anyChildFocused by remember { mutableStateOf(false) }
    var gridReady by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val inputModeManager = LocalInputModeManager.current
    val enterProgress = 1f

    // Force TV keyboard input mode and land focus strictly on the active source card leaf
    // (never settling for unhighlighted container focus) so Press 0 shows a clear focus pill.
    LaunchedEffect(rows.isNotEmpty(), activeIdx, windowFocused, gridReady, trashMode, windowFocusEpoch) {
        inputModeManager.ensureTvKeyboardMode()
        withFrameNanos { }
        if (trashMode) {
            if (removedSites.isNotEmpty()) {
                firstTrashRequester.requestFocusFrameSynced(maxFrames = 8, isFocused = { anyChildFocused })
            } else {
                firstGroupRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
            return@LaunchedEffect
        }
        if (!focusedOnce || !anyChildFocused) {
            if (rows.isNotEmpty()) {
                if (!focusedOnce) {
                    gridState.kinoSnapToItem((activeIdx - 3).coerceAtLeast(0))
                    withFrameNanos { }
                }
                var landed = initialRequester.requestFocusFrameSynced(
                    maxFrames = 10,
                    isFocused = { initialCardFocused },
                )
                if (!landed && !initialCardFocused) {
                    gridState.kinoSnapToItem(activeIdx.coerceAtLeast(0))
                    withFrameNanos { }
                    landed = initialRequester.requestFocusFrameSynced(
                        maxFrames = 8,
                        isFocused = { initialCardFocused },
                    )
                }
                if (landed || initialCardFocused) {
                    focusedOnce = true
                }
            }
            if (!focusedOnce && !initialCardFocused && !anyChildFocused) {
                val grpLanded = firstGroupRequester.requestFocusFrameSynced(
                    maxFrames = 6,
                    isFocused = { anyChildFocused },
                )
                if (grpLanded || anyChildFocused) {
                    focusedOnce = true
                }
            }
        }
    }

    val allInGroupSelected = rows.isNotEmpty() && rows.all { it.key in selectedKeys }
    val compatByKey = remember(deviceProfile, rows) {
        if (deviceProfile == null) {
            emptyMap()
        } else {
            val map = HashMap<String, com.poixtig.kino.KinoSmartAdvisor.SourceCompatBadge>(rows.size)
            for (r in rows) {
                com.poixtig.kino.KinoSmartAdvisor.classifySourceCompatibility(deviceProfile, r)?.let { badge ->
                    map[r.key] = badge
                }
            }
            map
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                if (trashMode && removedSites.isNotEmpty()) {
                    runCatching { firstTrashRequester.requestFocus(); true }.getOrElse {
                        runCatching { firstGroupRequester.requestFocus(); true }.getOrDefault(false)
                    }
                } else {
                    runCatching { initialRequester.requestFocus(); true }.getOrElse {
                        runCatching { firstGroupRequester.requestFocus(); true }.getOrDefault(false)
                    }
                }
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    if (trashMode && trashBatchMode) {
                        onToggleTrashBatchMode()
                    } else if (trashMode) {
                        onExitTrashMode()
                    } else if (pickingBatchGroup) {
                        onToggleBatchGroupPicker()
                    } else if (primaryMode) {
                        onTogglePrimaryMode()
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
                    modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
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
                        SidebarMiniAction(
                            label = if (removedSites.isNotEmpty()) "回收站 (${removedSites.size})" else "回收站",
                            modifier = Modifier.weight(1f),
                            onClick = onOpenRestore,
                        )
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
                            text = when {
                                trashMode -> "回收站 (${removedSites.size})"
                                activeGroup == "全部" -> "全部片源 (${rows.size})"
                                else -> "$activeGroup (${rows.size})"
                            },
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
                            text = when {
                                trashMode && trashBatchMode -> "已勾选 ${selectedTrashIds.size} 个 · 点卡片勾选，再点「恢复所选」批量还原"
                                trashMode -> "单点片源立即恢复，或点「批量勾选」/「全部恢复」"
                                primaryMode -> "已设 $primaryCount 个优先主源 · 点卡片切换 ★ 优先顺位（点片/热门最先匹配），按返回退出"
                                batchMode -> "已勾选 ${selectedKeys.size} 个 · 点卡片勾选，按菜单键直达操作栏，按返回键退出"
                                else -> "点片源切换；点「★ 优先主源」可设点击影视时最先匹配的源"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = if (primaryMode) KinoComposeTokens.CinemaGold else if (batchMode || trashMode) KinoComposeTokens.TextIce else KinoComposeTokens.TextSecondary,
                                fontSize = 12.sp,
                            ),
                        )
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (trashMode) {
                            if (removedSites.isNotEmpty()) {
                                CompactModePill(
                                    label = if (trashBatchMode) "取消勾选" else "批量勾选",
                                    active = trashBatchMode,
                                    activeBg = KinoComposeTokens.BorderMedium,
                                    onClick = onToggleTrashBatchMode,
                                )
                                if (trashBatchMode) {
                                    val allTrashPicked = removedSites.all { it.first in selectedTrashIds }
                                    CompactModePill(
                                        label = if (allTrashPicked) "取消全选" else "全选",
                                        active = allTrashPicked,
                                        activeBg = KinoComposeTokens.GlassHigh,
                                        onClick = onToggleTrashSelectAll,
                                    )
                                    CompactModePill(
                                        label = "↺ 恢复所选 (${selectedTrashIds.size})",
                                        active = selectedTrashIds.isNotEmpty(),
                                        activeBg = KinoComposeTokens.StatusEmeraldSurface,
                                        onClick = onRestoreSelectedTrash,
                                    )
                                } else {
                                    CompactModePill(
                                        label = "↺ 全部恢复 (${removedSites.size})",
                                        active = true,
                                        activeBg = KinoComposeTokens.StatusEmeraldSurface,
                                        onClick = onRestoreAll,
                                    )
                                }
                            }
                            CompactModePill(
                                label = "← 返回片源",
                                active = false,
                                activeBg = KinoComposeTokens.GlassHigh,
                                onClick = onExitTrashMode,
                            )
                        } else {
                            CompactModePill(
                                label = when {
                                    primaryMode -> "完成主源 ($primaryCount)"
                                    primaryCount > 0 -> "★ 优先主源 ($primaryCount)"
                                    else -> "★ 优先主源"
                                },
                                active = primaryMode || primaryCount > 0,
                                activeBg = KinoComposeTokens.CinemaGold.copy(alpha = if (primaryMode) 0.34f else 0.18f),
                                onClick = onTogglePrimaryMode,
                            )
                            if (primaryMode && primaryCount > 0) {
                                CompactModePill(
                                    label = "清空主源",
                                    active = false,
                                    activeBg = KinoComposeTokens.GlassHigh,
                                    onClick = onClearPrimarySources,
                                )
                            }
                            CompactModePill(
                                label = if (batchMode) "完成批量" else "批量操作",
                                active = batchMode,
                                activeBg = KinoComposeTokens.BorderMedium,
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
                }

                // In-Place Batch Operations Bar (appears cleanly only when batchMode is active)
                if (batchMode) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(BatchBarShape)
                            .background(KinoComposeTokens.GlassLow)
                            .border(1.dp, KinoComposeTokens.BorderStrong, BatchBarShape)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LazyRow(
                            modifier = Modifier.focusRestorer(),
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
                            item("b-primary") {
                                CompactModePill(
                                    label = if (selectedKeys.isNotEmpty()) "★ 设为优先主源 (${selectedKeys.size})" else "★ 设为优先主源",
                                    active = selectedKeys.isNotEmpty(),
                                    activeBg = KinoComposeTokens.CinemaGold.copy(alpha = 0.28f),
                                    onClick = onBatchSetPrimary,
                                )
                            }
                            item("b-pin") {
                                CompactModePill(
                                    label = if (selectedKeys.isNotEmpty()) "批量置顶 (${selectedKeys.size})" else "批量置顶",
                                    active = false,
                                    activeBg = KinoComposeTokens.SurfaceChipSelected,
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
                                modifier = Modifier.focusRestorer(),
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

                // 3-Column Lightweight Rich Source Cards (or Unified Native Trash Grid)
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (trashMode) {
                        if (removedSites.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                BasicText(
                                    text = "回收站已清空，按返回键回到片源列表",
                                    style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 14.sp),
                                )
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(3),
                                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize().focusRestorer(),
                            ) {
                                itemsIndexed(removedSites, key = { _, pair -> "trash_${pair.first}" }, contentType = { _, _ -> "source-trash-card" }) { idx, (siteId, title) ->
                                    TrashSourceCard(
                                        title = title,
                                        siteId = siteId,
                                        batchMode = trashBatchMode,
                                        checked = siteId in selectedTrashIds,
                                        focusRequester = if (idx == 0) firstTrashRequester else null,
                                        onClick = {
                                            TvFocusSound.onConfirmKey(activity)
                                            onRestoreSite(siteId, title)
                                        },
                                    )
                                }
                            }
                        }
                    } else if (rows.isEmpty()) {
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
                                .onPlaced { if (!gridReady) gridReady = true },
                        ) {
                            itemsIndexed(rows, key = { _, r -> r.key }, contentType = { _, _ -> "source-picker-row" }) { idx, row ->
                                val compatBadge = compatByKey[row.key]
                                SourceWorkbenchCard(
                                    row = row,
                                    subtitle = if (multiGroupAllView) row.subtitleMultiGroup else row.subtitleSingleGroup,
                                    compatBadge = compatBadge,
                                    primaryMode = primaryMode,
                                    batchMode = batchMode,
                                    checked = row.key in selectedKeys,
                                    focusRequester = if (idx == activeIdx) initialRequester else null,
                                    onFocused = { if (idx == activeIdx) initialCardFocused = true },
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
    compatBadge: com.poixtig.kino.KinoSmartAdvisor.SourceCompatBadge?,
    primaryMode: Boolean,
    batchMode: Boolean,
    checked: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val isPrimary = row.primaryRank != Int.MAX_VALUE
    val bgColor = when {
        focused -> KinoComposeTokens.FocusFillPearl
        checked -> KinoComposeTokens.SurfaceChipSelected
        row.current -> Color(0x28F5C451)
        isPrimary -> KinoComposeTokens.CinemaGold.copy(alpha = 0.14f)
        else -> KinoComposeTokens.GlassLow
    }
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        checked -> KinoComposeTokens.TextWhite80
        row.current || isPrimary -> KinoComposeTokens.CinemaGold
        else -> KinoComposeTokens.StrokeHairline
    }
    val dotColor = when {
        focused -> KinoComposeTokens.TextOnFocus
        row.current || isPrimary -> KinoComposeTokens.CinemaGold
        else -> KinoComposeTokens.StatusEmerald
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
            .border(if (focused) 2.4.dp else if (checked || row.current || isPrimary) 1.5.dp else 1.dp, if (focused) KinoComposeTokens.FocusRimWhite else borderColor, SourceCardShape)
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged {
                focused = it.hasFocus
                if (it.hasFocus) onFocused()
            }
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
                                checked -> KinoComposeTokens.SwitchTrackOn
                                else -> Color.Transparent
                            },
                        )
                        .border(
                            1.2.dp,
                            if (focused) KinoComposeTokens.TextOnFocus else if (checked) KinoComposeTokens.SwitchTrackOn else KinoComposeTokens.StrokeSpecular,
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
            if (!batchMode && isPrimary) {
                BasicText(
                    text = if (row.current) "★ 主源${row.primaryRank + 1}·当前" else "★ 主源${row.primaryRank + 1}",
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.CinemaGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            } else if (!batchMode && primaryMode) {
                BasicText(
                    text = "☆ 设主源",
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            } else if (!batchMode && row.current) {
                BasicText(
                    text = "当前",
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.CinemaGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            } else if (!batchMode && compatBadge != null) {
                val badgeColor = when (compatBadge.level) {
                    com.poixtig.kino.KinoSmartAdvisor.SourceCompatLevel.RECOMMENDED -> KinoComposeTokens.StatusEmerald
                    com.poixtig.kino.KinoSmartAdvisor.SourceCompatLevel.HEAVY -> KinoComposeTokens.CinemaGold
                }
                BasicText(
                    text = compatBadge.label,
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus.copy(alpha = 0.85f) else badgeColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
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


@Composable
private fun TrashSourceCard(
    title: String,
    siteId: String,
    batchMode: Boolean,
    checked: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val cardScaleState = animateFloatAsState(
        targetValue = if (focused) 1.032f else 1f,
        animationSpec = if (weakGpu) snap() else tween(durationMillis = MotionTokens.DURATION_MICRO_MS, easing = FastOutSlowInEasing),
        label = "trashCardScale",
    )
    val bgColor = when {
        focused -> KinoComposeTokens.FocusFillPearl
        checked -> KinoComposeTokens.SurfaceChipSelected
        else -> KinoComposeTokens.GlassLow
    }
    val borderColor = when {
        focused -> KinoComposeTokens.FocusRimWhite
        checked -> KinoComposeTokens.FocusRimWhite
        else -> KinoComposeTokens.StrokeHairline
    }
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
            .border(if (focused) 2.4.dp else 1.dp, borderColor, SourceCardShape)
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
                                checked -> KinoComposeTokens.SwitchTrackOn
                                else -> Color.Transparent
                            },
                        )
                        .border(
                            1.2.dp,
                            if (focused) KinoComposeTokens.TextOnFocus else if (checked) KinoComposeTokens.SwitchTrackOn else KinoComposeTokens.StrokeSpecular,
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
                        .background(if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.StatusWarningAmber),
                )
            }
            BasicText(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            BasicText(
                text = if (siteId != title) siteId else "已移除片源",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextMuted,
                    fontSize = 12.sp,
                ),
                modifier = Modifier.weight(1f),
            )
            BasicText(
                text = if (batchMode) (if (checked) "✓ 已选" else "点击勾选") else "↺ 恢复",
                maxLines = 1,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.StatusEmerald,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}
