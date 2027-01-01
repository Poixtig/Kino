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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.launch

/**
 * Pure-Compose TV Liquid Glass modals for Source Management sub-workflows:
 * 1. Continuous D-Pad Reorder Modal (自由调序)
 * 2. Single Source Edit Modal (单条线路编辑)
 * 3. Reusable Multi-Select Checklist Modal (合并订阅/子仓库多选)
 *
 * Replaces legacy Android View ScrollView/EditText/CheckBox AppDialog popups.
 */
internal object KinoComposeSourceToolsModal {

    @Immutable
    data class ReorderSiteItem(
        val key: String,
        val displayName: String,
        val group: String,
        val badge: String = "",
    )

    @Immutable
    data class EditSiteDraft(
        val name: String,
        val group: String,
        val api: String,
        val playUrl: String,
        val ext: String,
        val searchable: Boolean,
    )

    private val ModalShape = RoundedCornerShape(KinoComposeTokens.RadiusModal)
    private val RowShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
    private val PillShape = RoundedCornerShape(999.dp)
    private val FieldShape = RoundedCornerShape(10.dp)

    private fun configureDialogWindow(dlg: Dialog, needsIme: Boolean = false) {
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (needsIme) {
                win.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            } else {
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
        }
    }

    fun showReorderModal(
        a: KinoAppHost,
        items: List<ReorderSiteItem>,
        initialSiteKey: String?,
        onSave: (List<String>) -> Unit,
        onCancel: () -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-source-reorder"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handled = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            ReorderModalContent(
                initialItems = items,
                initialSiteKey = initialSiteKey,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onSoundMove = { TvFocusSound.onComposeFocusMoved(a) },
                onSave = { orderedKeys ->
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onSave(orderedKeys)
                    }
                },
                onCancel = {
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onCancel()
                    }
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
            if (!handled) {
                handled = true
                onCancel()
            }
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-source-reorder")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureDialogWindow(dlg, needsIme = false)
        return dlg
    }

    fun showEditSiteModal(
        a: KinoAppHost,
        title: String,
        initial: EditSiteDraft,
        presetGroups: List<String>,
        hasOverride: Boolean,
        onSave: (EditSiteDraft) -> Unit,
        onResetOverride: (() -> Unit)?,
        onCancel: () -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-source-edit"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handled = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            EditSiteModalContent(
                title = title,
                initial = initial,
                presetGroups = presetGroups,
                hasOverride = hasOverride,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onSave = { draft ->
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onSave(draft)
                    }
                },
                onResetOverride = if (hasOverride && onResetOverride != null) {
                    {
                        if (!handled) {
                            handled = true
                            TvDialogFocusCoordinator.safeDismiss(dlg)
                            onResetOverride()
                        }
                    }
                } else {
                    null
                },
                onCancel = {
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onCancel()
                    }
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
            if (!handled) {
                handled = true
                onCancel()
            }
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-source-edit")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureDialogWindow(dlg, needsIme = true)
        return dlg
    }

    fun showMultiSelectModal(
        a: KinoAppHost,
        title: String,
        subtitle: String,
        labels: List<String>,
        initialChecked: BooleanArray,
        positiveLabel: String,
        negativeLabel: String,
        onConfirm: (BooleanArray) -> Unit,
        onCancel: () -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-source-multiselect"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handled = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            MultiSelectModalContent(
                title = title,
                subtitle = subtitle,
                labels = labels,
                initialChecked = initialChecked,
                positiveLabel = positiveLabel,
                negativeLabel = negativeLabel,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onConfirm = { picked ->
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onConfirm(picked)
                    }
                },
                onCancel = {
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onCancel()
                    }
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
            if (!handled) {
                handled = true
                onCancel()
            }
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-source-multiselect")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureDialogWindow(dlg, needsIme = false)
        return dlg
    }

    @Composable
    private fun ReorderModalContent(
        initialItems: List<ReorderSiteItem>,
        initialSiteKey: String?,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onSoundMove: () -> Unit,
        onSave: (List<String>) -> Unit,
        onCancel: () -> Unit,
    ) {
        val working = remember(initialItems) {
            mutableStateListOf<ReorderSiteItem>().apply { addAll(initialItems) }
        }
        var grabbedIndex by remember { mutableIntStateOf(-1) }
        var dirty by remember { mutableStateOf(false) }
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused

        val startIndex = remember(initialItems, initialSiteKey) {
            val idx = if (initialSiteKey.isNullOrEmpty()) 0 else initialItems.indexOfFirst { it.key == initialSiteKey }
            if (idx >= 0) idx else 0
        }
        val initialRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val rowRequesters = remember(initialItems.size) { List(initialItems.size) { FocusRequester() } }

        LaunchedEffect(isWindowFocused) {
            if (!isWindowFocused) return@LaunchedEffect
            if (startIndex > 0) {
                listState.kinoSnapToItem(startIndex)
            }
            val target = rowRequesters.getOrNull(startIndex) ?: initialRequester
            target.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
        }

        fun moveGrabbedTo(targetIdx: Int) {
            if (grabbedIndex !in working.indices) return
            val clamped = targetIdx.coerceIn(0, working.lastIndex)
            if (clamped == grabbedIndex) return
            val item = working.removeAt(grabbedIndex)
            working.add(clamped, item)
            grabbedIndex = clamped
            dirty = true
            onSoundMove()
            scope.launch {
                listState.kinoSnapToItem((clamped - 2).coerceAtLeast(0))
                rowRequesters.getOrNull(clamped)?.requestFocusFrameSynced(maxFrames = 3)
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.ScrimDeep)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    (rowRequesters.getOrNull(startIndex) ?: initialRequester).requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        if (grabbedIndex >= 0) {
                            grabbedIndex = -1
                            onSoundConfirm()
                        } else if (dirty) {
                            onSave(working.map { it.key })
                        } else {
                            onCancel()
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
                    .widthIn(min = 660.dp, max = 820.dp)
                    .fillMaxHeight(0.84f)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderMedium, ModalShape)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BasicText(
                            text = "连续调序模式 · ${working.size} 条线路",
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        BasicText(
                            text = if (grabbedIndex >= 0) {
                                "已抓取第 ${grabbedIndex + 1} 条：↑/↓ 连续移动，← 置顶 / → 置底，按确认键放下"
                            } else {
                                "按「确认键」抓取线路，↑/↓ 移动，← 置顶 / → 置底，再按「确认键」放下"
                            },
                            style = TextStyle(
                                color = if (grabbedIndex >= 0) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                            ),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolPillButton(
                            label = "完成并保存",
                            accent = true,
                            focusRequester = if (working.isEmpty()) initialRequester else null,
                            onClick = {
                                onSoundConfirm()
                                onSave(working.map { it.key })
                            },
                        )
                        ToolPillButton(
                            label = "取消",
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onCancel()
                            },
                        )
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .focusRestorer(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(working, key = { _, item -> item.key }, contentType = { _, _ -> "reorder-site-row" }) { index, item ->
                        val isGrabbed = index == grabbedIndex
                        var focused by remember { mutableStateOf(false) }
                        val rowRequester = rowRequesters.getOrNull(index)
                        val bgColor = when {
                            isGrabbed -> Color(0x38F5C451)
                            focused -> KinoComposeTokens.SurfaceChipSelected
                            else -> KinoComposeTokens.SurfaceGlassTint
                        }
                        val borderColor = when {
                            isGrabbed -> KinoComposeTokens.CinemaGold
                            focused -> KinoComposeTokens.FocusRimWhite
                            else -> KinoComposeTokens.ContentSeparator
                        }
                        val borderWidth = if (isGrabbed || focused) 1.5.dp else 1.dp

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (rowRequester != null) Modifier.focusRequester(rowRequester) else Modifier)
                                .clip(RowShape)
                                .background(bgColor)
                                .border(borderWidth, borderColor, RowShape)
                                .onFocusChanged { focused = it.isFocused }
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type != KeyEventType.KeyDown || !isGrabbed) return@onPreviewKeyEvent false
                                    when (ev.key) {
                                        Key.DirectionUp -> {
                                            moveGrabbedTo(index - 1)
                                            true
                                        }
                                        Key.DirectionDown -> {
                                            moveGrabbedTo(index + 1)
                                            true
                                        }
                                        Key.DirectionLeft -> {
                                            moveGrabbedTo(0)
                                            true
                                        }
                                        Key.DirectionRight -> {
                                            moveGrabbedTo(working.lastIndex)
                                            true
                                        }
                                        else -> false
                                    }
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    onSoundConfirm()
                                    grabbedIndex = if (isGrabbed) -1 else index
                                }
                                .focusable()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    text = if (isGrabbed) "↕ ${index + 1}" else "${index + 1}.",
                                    style = TextStyle(
                                        color = if (isGrabbed) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextSecondary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                                BasicText(
                                    text = item.displayName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        color = KinoComposeTokens.TextPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = if (isGrabbed || focused) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (item.group.isNotBlank()) {
                                    BasicText(
                                        text = item.group,
                                        style = TextStyle(
                                            color = KinoComposeTokens.TextSecondary,
                                            fontSize = 12.sp,
                                        ),
                                    )
                                }
                                if (isGrabbed) {
                                    BasicText(
                                        text = "抓取中",
                                        style = TextStyle(
                                            color = KinoComposeTokens.CinemaGold,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    )
                                } else if (item.badge.isNotBlank()) {
                                    BasicText(
                                        text = item.badge,
                                        style = TextStyle(
                                            color = KinoComposeTokens.StatusEmerald,
                                            fontSize = 12.sp,
                                        ),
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
    private fun EditSiteModalContent(
        title: String,
        initial: EditSiteDraft,
        presetGroups: List<String>,
        hasOverride: Boolean,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onSave: (EditSiteDraft) -> Unit,
        onResetOverride: (() -> Unit)?,
        onCancel: () -> Unit,
    ) {
        var name by remember(initial) { mutableStateOf(initial.name) }
        var group by remember(initial) { mutableStateOf(initial.group) }
        var api by remember(initial) { mutableStateOf(initial.api) }
        var playUrl by remember(initial) { mutableStateOf(initial.playUrl) }
        var ext by remember(initial) { mutableStateOf(initial.ext) }
        var searchable by remember(initial) { mutableStateOf(initial.searchable) }
        var errorHint by remember { mutableStateOf<String?>(null) }

        val firstRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                firstRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.ScrimDeep)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    firstRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        onCancel()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 680.dp, max = 820.dp)
                    .fillMaxHeight(0.86f)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderMedium, ModalShape)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BasicText(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GlassTextField(
                        label = "线路名称",
                        value = name,
                        placeholder = "输入线路显示名称",
                        singleLine = true,
                        focusRequester = firstRequester,
                        onValueChange = {
                            name = it
                            errorHint = null
                        },
                    )
                    GlassTextField(
                        label = "所属分组",
                        value = group,
                        placeholder = "默认分组",
                        singleLine = true,
                        onValueChange = { group = it },
                    )
                    if (presetGroups.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            itemsIndexed(presetGroups, key = { _, g -> g }, contentType = { _, _ -> "edit-group-chip" }) { _, g ->
                                ToolPillButton(
                                    label = g,
                                    accent = group.trim() == g,
                                    compact = true,
                                    onClick = {
                                        onSoundConfirm()
                                        group = g
                                    },
                                )
                            }
                        }
                    }
                    GlassTextField(
                        label = "接口地址 / Spider API",
                        value = api,
                        placeholder = "https://… 或 csp_…",
                        singleLine = true,
                        onValueChange = {
                            api = it
                            errorHint = null
                        },
                    )
                    GlassTextField(
                        label = "解析地址 PlayUrl（可选）",
                        value = playUrl,
                        placeholder = "留空则使用默认解析",
                        singleLine = true,
                        onValueChange = { playUrl = it },
                    )
                    GlassTextField(
                        label = "扩展参数 Ext（可选）",
                        value = ext,
                        placeholder = "自定义扩展参数或规则地址",
                        singleLine = false,
                        onValueChange = { ext = it },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = "允许该线路参与全局搜索",
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 13.5.sp,
                            ),
                        )
                        ToolPillButton(
                            label = if (searchable) "✓ 已开启搜索" else "○ 已关闭搜索",
                            accent = searchable,
                            compact = true,
                            onClick = {
                                onSoundConfirm()
                                searchable = !searchable
                            },
                        )
                    }

                    errorHint?.let { hintText ->
                        BasicText(
                            text = hintText,
                            style = TextStyle(
                                color = KinoComposeTokens.StatusDangerRed,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasOverride && onResetOverride != null) {
                            ToolPillButton(
                                label = "恢复原始",
                                accent = false,
                                onClick = {
                                    onSoundConfirm()
                                    onResetOverride()
                                },
                            )
                        }
                        ToolPillButton(
                            label = "取消",
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onCancel()
                            },
                        )
                        ToolPillButton(
                            label = "保存修改",
                            accent = true,
                            onClick = {
                                val cleanName = name.trim()
                                val cleanApi = api.trim()
                                if (cleanName.isEmpty() || cleanApi.isEmpty()) {
                                    errorHint = "线路名称与接口地址不能为空"
                                    return@ToolPillButton
                                }
                                onSoundConfirm()
                                onSave(
                                    EditSiteDraft(
                                        name = cleanName,
                                        group = group.trim(),
                                        api = cleanApi,
                                        playUrl = playUrl.trim(),
                                        ext = ext,
                                        searchable = searchable,
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun MultiSelectModalContent(
        title: String,
        subtitle: String,
        labels: List<String>,
        initialChecked: BooleanArray,
        positiveLabel: String,
        negativeLabel: String,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onConfirm: (BooleanArray) -> Unit,
        onCancel: () -> Unit,
    ) {
        val checkedState = remember(labels.size) {
            mutableStateListOf<Boolean>().apply {
                for (i in labels.indices) {
                    add(if (i < initialChecked.size) initialChecked[i] else false)
                }
            }
        }
        val selectedCount = checkedState.count { it }
        val allSelected = labels.isNotEmpty() && selectedCount == labels.size

        val firstRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                firstRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.ScrimDeep)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    firstRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        onCancel()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = 620.dp, max = 760.dp)
                    .fillMaxHeight(0.80f)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderMedium, ModalShape)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BasicText(
                            text = title,
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        BasicText(
                            text = "$subtitle · 已勾选 $selectedCount / ${labels.size}",
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                            ),
                        )
                    }
                    ToolPillButton(
                        label = if (allSelected) "取消全选" else "全选",
                        accent = allSelected,
                        compact = true,
                        onClick = {
                            onSoundConfirm()
                            val target = !allSelected
                            for (i in checkedState.indices) checkedState[i] = target
                        },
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
                    itemsIndexed(labels, key = { i, l -> "$i-$l" }, contentType = { _, _ -> "multiselect-row" }) { index, label ->
                        val picked = checkedState.getOrNull(index) == true
                        var focused by remember { mutableStateOf(false) }
                        val bgColor = when {
                            focused -> Color(0x2BFFFFFF)
                            picked -> Color(0x2434C759)
                            else -> KinoComposeTokens.SurfaceGlassTint
                        }
                        val borderColor = when {
                            focused -> KinoComposeTokens.FocusRimWhite
                            picked -> KinoComposeTokens.StatusEmerald
                            else -> KinoComposeTokens.ContentSeparator
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (index == 0) Modifier.focusRequester(firstRequester) else Modifier)
                                .clip(RowShape)
                                .background(bgColor)
                                .border(if (focused) 1.5.dp else 1.dp, borderColor, RowShape)
                                .onFocusChanged { focused = it.isFocused }
                                .tvConfirmKey {
                                    onSoundConfirm()
                                    if (index in checkedState.indices) {
                                        checkedState[index] = !checkedState[index]
                                    }
                                }
                                .focusable()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    onSoundConfirm()
                                    if (index in checkedState.indices) {
                                        checkedState[index] = !checkedState[index]
                                    }
                                }
                                .focusable()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText(
                                text = if (picked) "✓" else "○",
                                style = TextStyle(
                                    color = if (picked) KinoComposeTokens.StatusEmerald else KinoComposeTokens.TextSecondary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            BasicText(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = KinoComposeTokens.TextPrimary,
                                    fontSize = 14.5.sp,
                                    fontWeight = if (focused || picked) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ToolPillButton(
                            label = negativeLabel,
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onCancel()
                            },
                        )
                        ToolPillButton(
                            label = "$positiveLabel ($selectedCount)",
                            accent = selectedCount > 0,
                            onClick = {
                                onSoundConfirm()
                                onConfirm(BooleanArray(checkedState.size) { i -> checkedState[i] })
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun GlassTextField(
        label: String,
        value: String,
        placeholder: String,
        singleLine: Boolean,
        focusRequester: FocusRequester? = null,
        onValueChange: (String) -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                text = label,
                style = TextStyle(
                    color = KinoComposeTokens.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = if (singleLine) 42.dp else 72.dp)
                    .clip(FieldShape)
                    .background(if (focused) KinoComposeTokens.SurfaceChipHover else KinoComposeTokens.SurfaceChipRest)
                    .border(
                        width = if (focused) 1.5.dp else 1.dp,
                        color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle,
                        shape = FieldShape,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    BasicText(
                        text = placeholder,
                        style = TextStyle(
                            color = KinoComposeTokens.TextWhite70,
                            fontSize = 13.5.sp,
                        ),
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = singleLine,
                    cursorBrush = SolidColor(KinoComposeTokens.CinemaGold),
                    textStyle = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 13.5.sp,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                        .onFocusChanged { focused = it.isFocused },
                )
            }
        }
    }

    @Composable
    private fun ToolPillButton(
        label: String,
        accent: Boolean,
        compact: Boolean = false,
        focusRequester: FocusRequester? = null,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val bg = when {
            focused && accent -> Color(0xCC34C759)
            focused -> KinoComposeTokens.BorderBright
            accent -> KinoComposeTokens.StatusEmeraldSurface
            else -> KinoComposeTokens.GlassLow
        }
        val border = when {
            focused -> KinoComposeTokens.FocusRimWhite
            accent -> KinoComposeTokens.StatusEmerald
            else -> KinoComposeTokens.SurfaceChipSelected
        }
        Box(
            modifier = Modifier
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
                    horizontal = if (compact) 12.dp else 16.dp,
                    vertical = if (compact) 6.dp else 9.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = label,
                maxLines = 1,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = if (compact) 12.sp else 13.sp,
                    fontWeight = if (focused || accent) FontWeight.SemiBold else FontWeight.Medium,
                ),
            )
        }
    }
}
