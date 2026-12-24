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
import com.poixtig.kino.KinoSourcePickerDepotDialogs
import com.poixtig.kino.KinoSourcePickerSnapshotCache
import com.poixtig.kino.KinoSourcePickerSubscriptionActions
import com.poixtig.kino.MainActivity
import com.poixtig.kino.SourcePicker
import com.poixtig.kino.SourceSiteManager
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvSourceHealthTools
import kotlinx.coroutines.delay

/**
 * Pure Jetpack Compose TV modal for [SourcePicker] (unified site switcher, group filter,
 * one-click delete, one-click reorder, one-click clean/verify, warehouse switcher, and subscriptions).
 * Optimized for zero per-card animation/layer overhead so large 100+ site catalogs scroll at 60fps.
 */
internal object KinoComposeSourcePickerModal {

    private const val MODE_SWITCH = 0
    private const val MODE_DELETE = 1
    private const val MODE_MANAGE = 2

    fun show(
        a: MainActivity,
        requestedGroup: String?,
        origin: SourcePicker.Origin?,
    ): Dialog {
        val snapState = mutableStateOf(KinoSourcePickerSnapshotCache.obtainSnapshot(a))
        val initialSnap = snapState.value
        val initialGroup = if (!requestedGroup.isNullOrBlank() && initialSnap.rowsByGroup.containsKey(requestedGroup)) {
            requestedGroup
        } else {
            "全部"
        }
        val selectedGroupState = mutableStateOf(initialGroup)
        val actionModeState = mutableIntStateOf(MODE_SWITCH)

        fun reloadSnapshotInPlace() {
            KinoSourcePickerSnapshotCache.invalidatePickerCache()
            val fresh = KinoSourcePickerSnapshotCache.obtainSnapshot(a)
            snapState.value = fresh
            if (selectedGroupState.value != "全部" && !fresh.rowsByGroup.containsKey(selectedGroupState.value)) {
                selectedGroupState.value = "全部"
            }
        }

        val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val snap = snapState.value
            val activeGroup = selectedGroupState.value
            val actionMode = actionModeState.intValue
            val rows = remember(snap, activeGroup) {
                if (activeGroup == "全部") {
                    snap.allRows
                } else {
                    snap.rowsByGroup[activeGroup].orEmpty()
                }
            }
            val warehouseName = a.config?.warehouse?.trim().orEmpty()
            SourcePickerModalContent(
                activity = a,
                warehouseName = warehouseName,
                siteCount = snap.siteCount,
                groups = snap.filterGroups,
                groupCounts = snap.groupCounts,
                activeGroup = activeGroup,
                actionMode = actionMode,
                rows = rows,
                multiGroupAllView = activeGroup == "全部" && snap.multiGroupAllView,
                onSelectGroup = { selectedGroupState.value = it },
                onToggleDeleteMode = {
                    actionModeState.intValue = if (actionModeState.intValue == MODE_DELETE) MODE_SWITCH else MODE_DELETE
                },
                onToggleManageMode = {
                    actionModeState.intValue = if (actionModeState.intValue == MODE_MANAGE) MODE_SWITCH else MODE_MANAGE
                },
                onClickSite = { row ->
                    when (actionMode) {
                        MODE_DELETE -> {
                            val removed = SourceSiteManager.removeSitesProgrammatic(a, listOf(row.key))
                            if (removed > 0) {
                                a.toast("已删除「${row.name}」，可在回收站恢复")
                                reloadSnapshotInPlace()
                            } else {
                                a.toast("未能删除「${row.name}」")
                            }
                        }
                        MODE_MANAGE -> {
                            dlg.dismiss()
                            a.config?.let { cfg -> SourceSiteManager.showSiteActionMenu(a, cfg, row.site, activeGroup) }
                        }
                        else -> {
                            KinoSourcePickerSubscriptionActions.handleSiteCardSelected(
                                a,
                                dlg,
                                origin,
                                null,
                                row,
                                activeGroup,
                            )
                        }
                    }
                },
                onOpenReorder = {
                    if (a.config == null || a.config!!.sites.isEmpty()) {
                        a.toast("暂无可调序的线路")
                    } else {
                        dlg.dismiss()
                        SourceSiteManager.showReorderModeDialog(a, a.config, null)
                    }
                },
                onOpenClean = {
                    dlg.dismiss()
                    TvSourceHealthTools.showCleanDialog(a) {
                        KinoSourcePickerSnapshotCache.invalidatePickerCache()
                        a.refresh()
                    }
                },
                onOpenVerify = {
                    dlg.dismiss()
                    TvSourceHealthTools.showVerifyDialog(a) {
                        KinoSourcePickerSnapshotCache.invalidatePickerCache()
                        a.refresh()
                    }
                },
                onOpenImport = {
                    dlg.dismiss()
                    a.importDialog()
                },
                onOpenWarehouses = {
                    dlg.dismiss()
                    KinoSourcePickerDepotDialogs.showWarehouses(a)
                },
                onOpenSavedConfigs = {
                    dlg.dismiss()
                    KinoSourcePickerDepotDialogs.showLegacySavedConfigs(a)
                },
                onOpenRestore = {
                    dlg.dismiss()
                    a.config?.let { cfg -> SourceSiteManager.showRestoreRemovedDialog(a, cfg) }
                },
                onDismiss = { dlg.dismiss() },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dlg.setOnDismissListener {
            if (a.sourceDialog === dlg) a.sourceDialog = null
            focusToken?.restore()
        }
        a.sourceDialog = dlg
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "source-picker-compose")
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
private fun SourcePickerModalContent(
    activity: MainActivity,
    warehouseName: String,
    siteCount: Int,
    groups: List<String>,
    groupCounts: Map<String, Int>,
    activeGroup: String,
    actionMode: Int,
    rows: List<SourcePicker.SiteRow>,
    multiGroupAllView: Boolean,
    onSelectGroup: (String) -> Unit,
    onToggleDeleteMode: () -> Unit,
    onToggleManageMode: () -> Unit,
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
    val initialScrollIdx = remember(activeIdx) { (activeIdx - 4).coerceAtLeast(0) }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialScrollIdx)
    val initialRequester = remember { FocusRequester() }
    var focusedOnce by remember(activeGroup) { mutableStateOf(false) }

    LaunchedEffect(rows.isNotEmpty(), activeGroup, activeIdx) {
        if (rows.isNotEmpty() && !focusedOnce) {
            gridState.scrollToItem((activeIdx - 4).coerceAtLeast(0))
            for (attempt in 0 until 8) {
                delay(if (attempt == 0) 32L else 40L)
                val ok = runCatching {
                    initialRequester.requestFocus()
                    true
                }.getOrDefault(false)
                if (ok) {
                    focusedOnce = true
                    break
                }
            }
        }
    }

    val deleteMode = actionMode == 1
    val manageMode = actionMode == 2

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xC804070D))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    if (deleteMode) {
                        onToggleDeleteMode()
                    } else if (manageMode) {
                        onToggleManageMode()
                    } else {
                        onDismiss()
                    }
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(22.dp))
                .background(KinoComposeTokens.BgElevated)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(22.dp))
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Title Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        text = if (warehouseName.isNotBlank()) "片源切换 · $warehouseName" else "片源切换",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = when {
                            deleteMode -> "一键删除模式：点击任意片源立即移除（按返回退出删除模式，可在回收站恢复）"
                            manageMode -> "站点管理模式：点击任意片源可编辑名称、分组、置顶或隐藏"
                            else -> "共 $siteCount 条可用线路 · 确认键即时切换"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = if (deleteMode) Color(0xFFFF8A80) else KinoComposeTokens.TextSecondary,
                            fontSize = 12.sp,
                        ),
                    )
                }
                TvComposeFilterChip(label = "✕ 关闭", selected = false, onClick = onDismiss)
            }

            // Action Toolbar (scrollable so nothing ever crowds or clips)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                item(key = "tool-delete") {
                    TvComposeFilterChip(
                        label = if (deleteMode) "退出删除" else "一键删除",
                        selected = deleteMode,
                        onClick = onToggleDeleteMode,
                    )
                }
                item(key = "tool-reorder") {
                    TvComposeFilterChip(label = "一键调序", selected = false, onClick = onOpenReorder)
                }
                item(key = "tool-clean") {
                    TvComposeFilterChip(label = "一键清理", selected = false, onClick = onOpenClean)
                }
                item(key = "tool-verify") {
                    TvComposeFilterChip(label = "一键核验", selected = false, onClick = onOpenVerify)
                }
                item(key = "tool-manage") {
                    TvComposeFilterChip(
                        label = if (manageMode) "完成管理" else "管理站点",
                        selected = manageMode,
                        onClick = onToggleManageMode,
                    )
                }
                item(key = "tool-restore") {
                    TvComposeFilterChip(label = "回收站", selected = false, onClick = onOpenRestore)
                }
                item(key = "tool-import") {
                    TvComposeFilterChip(label = "导入片源", selected = false, onClick = onOpenImport)
                }
                item(key = "tool-subs") {
                    TvComposeFilterChip(label = "订阅列表", selected = false, onClick = onOpenSavedConfigs)
                }
                item(key = "tool-warehouse") {
                    TvComposeFilterChip(label = "切换仓库", selected = false, onClick = onOpenWarehouses)
                }
            }

            // Group filter chips
            if (groups.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(groups, key = { _, g -> "grp-$g" }) { _, g ->
                        val count = groupCounts[g] ?: 0
                        TvComposeFilterChip(
                            label = "$g $count",
                            selected = activeGroup == g,
                            onClick = { onSelectGroup(g) },
                        )
                    }
                }
            }

            // Ultra-lightweight 4-column Site Grid (zero per-card scale animations or GPU layers)
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (rows.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText(
                            text = "当前分组暂无片源，请点击上方「导入片源」添加配置。",
                            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 14.sp),
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(4),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(rows, key = { _, r -> r.key }) { idx, row ->
                            SourceSiteGridCard(
                                row = row,
                                subtitle = if (multiGroupAllView) row.subtitleMultiGroup else row.subtitleSingleGroup,
                                deleteMode = deleteMode,
                                manageMode = manageMode,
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

private val SourceCardShape = RoundedCornerShape(12.dp)

@Composable
private fun SourceSiteGridCard(
    row: SourcePicker.SiteRow,
    subtitle: String,
    deleteMode: Boolean,
    manageMode: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val bgColor = when {
        focused && deleteMode -> Color(0x55FF3B30)
        focused -> KinoComposeTokens.SurfaceGlassHigh
        row.current -> Color(0x2838BDF8)
        else -> KinoComposeTokens.SurfaceGlassLow
    }
    val borderColor = when {
        focused && deleteMode -> Color(0xFFFF6961)
        focused -> Color.White
        row.current -> Color(0x8838BDF8)
        else -> KinoComposeTokens.StrokeHairline
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor, SourceCardShape)
            .border(width = if (focused) 1.6.dp else 1.dp, color = borderColor, shape = SourceCardShape)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (row.current) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF38BDF8)),
                )
            }
            BasicText(
                text = row.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = if (row.current || focused) FontWeight.Bold else FontWeight.Medium,
                ),
                modifier = Modifier.weight(1f),
            )
            if (deleteMode) {
                BasicText(
                    text = "删除",
                    style = TextStyle(color = Color(0xFFFF8A80), fontSize = 11.sp, fontWeight = FontWeight.Bold),
                )
            } else if (manageMode) {
                BasicText(
                    text = "管理",
                    style = TextStyle(color = KinoComposeTokens.CinemaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                )
            }
        }
        if (subtitle.isNotBlank()) {
            BasicText(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) Color(0xDDF1F5F9) else KinoComposeTokens.TextTertiary,
                    fontSize = 11.5.sp,
                ),
            )
        }
    }
}
