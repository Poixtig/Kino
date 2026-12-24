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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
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
import com.poixtig.kino.KinoSourcePickerDepotDialogs
import com.poixtig.kino.KinoSourcePickerSnapshotCache
import com.poixtig.kino.KinoSourcePickerSubscriptionActions
import com.poixtig.kino.MainActivity
import com.poixtig.kino.SourcePicker
import com.poixtig.kino.SourceSiteManager
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvSourceHealthTools
import com.poixtig.kino.TvFocusSound
import kotlinx.coroutines.delay

/**
 * Pure Jetpack Compose TV modal for [SourcePicker] (unified site switcher, group filter,
 * warehouse switcher, subscription manager, and site management tools).
 */
internal object KinoComposeSourcePickerModal {

    fun show(
        a: MainActivity,
        requestedGroup: String?,
        origin: SourcePicker.Origin?,
    ): Dialog {
        val snap = KinoSourcePickerSnapshotCache.obtainSnapshot(a)
        val initialGroup = if (!requestedGroup.isNullOrBlank() && snap.rowsByGroup.containsKey(requestedGroup)) {
            requestedGroup
        } else {
            "全部"
        }
        val selectedGroupState = mutableStateOf(initialGroup)
        val manageModeState = mutableStateOf(false)

        val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val activeGroup = selectedGroupState.value
            val manageMode = manageModeState.value
            val rows = if (activeGroup == "全部") {
                snap.allRows
            } else {
                snap.rowsByGroup[activeGroup].orEmpty()
            }
            val warehouseName = a.config?.warehouse?.trim().orEmpty()
            SourcePickerModalContent(
                activity = a,
                warehouseName = warehouseName,
                siteCount = snap.siteCount,
                groups = snap.filterGroups,
                groupCounts = snap.groupCounts,
                activeGroup = activeGroup,
                manageMode = manageMode,
                rows = rows,
                multiGroupAllView = activeGroup == "全部" && snap.multiGroupAllView,
                onSelectGroup = { selectedGroupState.value = it },
                onToggleManageMode = { manageModeState.value = !manageModeState.value },
                onClickSite = { row ->
                    if (manageMode) {
                        dlg.dismiss()
                        a.config?.let { cfg -> SourceSiteManager.showSiteActionMenu(a, cfg, row.site, activeGroup) }
                    } else {
                        KinoSourcePickerSubscriptionActions.handleSiteCardSelected(
                            a,
                            dlg,
                            origin,
                            null,
                            row,
                            activeGroup,
                        )
                    }
                },
                onOpenVerify = {
                    dlg.dismiss()
                    TvSourceHealthTools.showVerifyDialog(a) { a.refresh() }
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
    manageMode: Boolean,
    rows: List<SourcePicker.SiteRow>,
    multiGroupAllView: Boolean,
    onSelectGroup: (String) -> Unit,
    onToggleManageMode: () -> Unit,
    onClickSite: (SourcePicker.SiteRow) -> Unit,
    onOpenVerify: () -> Unit,
    onOpenImport: () -> Unit,
    onOpenWarehouses: () -> Unit,
    onOpenSavedConfigs: () -> Unit,
    onOpenRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    val activeIdx = remember(rows) { rows.indexOfFirst { it.current }.coerceAtLeast(0) }
    val initialRequester = remember { FocusRequester() }

    LaunchedEffect(rows.isNotEmpty(), activeGroup) {
        if (rows.isNotEmpty()) {
            delay(36L)
            try {
                initialRequester.requestFocus()
            } catch (_: Throwable) {
            }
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
                .fillMaxWidth(0.86f)
                .fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(22.dp))
                .background(KinoComposeTokens.BgElevated)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(22.dp))
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header + Top Tools
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        text = if (manageMode) "管理模式：点击站点可编辑、分组、置顶或隐藏" else "共 $siteCount 条可用线路 · 确认键即时切换",
                        style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.sp),
                    )
                }
                TvComposeFilterChip(label = "一键核验", selected = false, onClick = onOpenVerify)
                TvComposeFilterChip(label = "导入片源", selected = false, onClick = onOpenImport)
                TvComposeFilterChip(label = "订阅列表", selected = false, onClick = onOpenSavedConfigs)
                TvComposeFilterChip(label = "切换仓库", selected = false, onClick = onOpenWarehouses)
                TvComposeFilterChip(label = if (manageMode) "完成管理" else "管理站点", selected = manageMode, onClick = onToggleManageMode)
                TvComposeFilterChip(label = "恢复已删", selected = false, onClick = onOpenRestore)
                TvComposeFilterChip(label = "✕ 关闭", selected = false, onClick = onDismiss)
            }

            // Group filter chips
            if (groups.size > 1) {
                LazyRow(
                    contentPadding = PaddingValues(vertical = 4.dp),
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

            // Site Grid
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
                        columns = GridCells.Adaptive(minSize = 178.dp),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(rows, key = { idx, r -> "${r.key}-$idx" }) { idx, row ->
                            SourceSiteGridCard(
                                activity = activity,
                                row = row,
                                subtitle = if (multiGroupAllView) row.subtitleMultiGroup else row.subtitleSingleGroup,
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

@Composable
private fun SourceSiteGridCard(
    activity: MainActivity,
    row: SourcePicker.SiteRow,
    subtitle: String,
    manageMode: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.035f else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "sourceCardScale",
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    focused -> KinoComposeTokens.SurfaceGlassHigh
                    row.current -> Color(0x2838BDF8)
                    else -> KinoComposeTokens.SurfaceGlassLow
                },
            )
            .border(
                width = if (focused) 1.6.dp else 1.dp,
                color = when {
                    focused -> Color.White
                    row.current -> Color(0x8838BDF8)
                    else -> KinoComposeTokens.StrokeHairline
                },
                shape = RoundedCornerShape(14.dp),
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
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
                modifier = Modifier.weight(1f),
                style = TextStyle(
                    color = if (row.available) Color.White else KinoComposeTokens.TextTertiary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            if (manageMode) {
                BasicText(
                    text = "管理",
                    style = TextStyle(color = Color(0xFF93C5FD), fontSize = 11.sp, fontWeight = FontWeight.Bold),
                )
            }
        }
        if (subtitle.isNotBlank()) {
            BasicText(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 11.5.sp),
            )
        }
    }
}
