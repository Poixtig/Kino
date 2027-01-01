// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import com.poixtig.kino.MotionTokens
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.AppLog
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.Prefs
import com.poixtig.kino.SettingsScreen
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvSettingsRegistry
import androidx.compose.ui.focus.focusRestorer

@Immutable
internal sealed class ComposeSettingRow {
    @Immutable
    data class Section(val title: String) : ComposeSettingRow()
    @Immutable
    data class Action(
        val key: String,
        val title: String,
        val subtitle: String,
        val onClick: () -> Unit,
    ) : ComposeSettingRow()

    @Immutable
    data class Toggle(
        val key: String,
        val title: String,
        val subtitle: String,
        val checked: Boolean,
        val onToggle: (Boolean) -> Unit,
    ) : ComposeSettingRow()
}

/**
 * Pure Jetpack Compose 6-category split-pane Android TV Settings Center,
 * driven by a deterministic native [KeyEvent] 2-pane state machine so DPAD focus never drops
 * across category switches, list refreshes, or returning from modal dialogs.
 */
internal object KinoComposeSettingsScreen {

    private const val PANE_LEFT = 0
    private const val PANE_RIGHT = 1

    private var activeViewRef: java.lang.ref.WeakReference<android.view.View>? = null
    private var activeRefreshFn: ((Int?) -> Unit)? = null
    private var activeKeyHandler: ((KeyEvent) -> Boolean)? = null

    private fun rowKeyOf(row: ComposeSettingRow): String? = when (row) {
        is ComposeSettingRow.Action -> row.key
        is ComposeSettingRow.Toggle -> row.key
        is ComposeSettingRow.Section -> null
    }

    private fun rowTitleOf(row: ComposeSettingRow): String? = when (row) {
        is ComposeSettingRow.Action -> row.title
        is ComposeSettingRow.Toggle -> row.title
        is ComposeSettingRow.Section -> null
    }

    private fun actionableIndices(rows: List<ComposeSettingRow>): List<Int> =
        rows.indices.filter { rows[it] !is ComposeSettingRow.Section }

    fun isActiveOn(a: KinoAppHost): Boolean {
        val root = a.hostRootView ?: return false
        val view = activeViewRef?.get() ?: return false
        return view.parent === root && view.isAttachedToWindow && view.visibility == View.VISIBLE
    }

    fun dispatchTvKey(a: KinoAppHost, event: KeyEvent): Boolean {
        if (!isActiveOn(a)) return false
        val handler = activeKeyHandler ?: return false
        return handler(event)
    }

    fun onActivityWindowFocusGained(a: KinoAppHost) {
        if (!isActiveOn(a)) return
        val view = activeViewRef?.get() ?: return
        view.post {
            if (!isActiveOn(a)) return@post
            view.requestFocus()
            (view as? ViewGroup)?.getChildAt(0)?.requestFocus()
            activeRefreshFn?.invoke(null)
            AppLog.i("TvFocusDiag", "settings_focus_restored inTouch=${view.isInTouchMode}")
        }
    }

    fun tryRefreshInPlace(a: KinoAppHost, requestedCatIdx: Int?): Boolean {
        val root = a.hostRootView ?: return false
        val view = activeViewRef?.get() ?: return false
        if (view.parent !== root || !view.isAttachedToWindow) {
            activeViewRef = null
            activeRefreshFn = null
            activeKeyHandler = null
            return false
        }
        val fn = activeRefreshFn ?: return false
        fn(requestedCatIdx)
        return true
    }

    fun mount(
        settings: SettingsScreen,
        initialCategoryIndex: Int,
        targetRowTag: String?,
        collectRows: (Int) -> List<ComposeSettingRow>,
    ): Boolean {
        val a = settings.a
        val root = a.hostRootView ?: return false
        val initCat = initialCategoryIndex.coerceIn(0, TvSettingsRegistry.CATEGORY_COUNT - 1)
        val selectedCatState = mutableIntStateOf(initCat)
        val initialRows = collectRows(initCat)
        val rowsState = mutableStateOf(initialRows)
        val lastRowKeyPerCat = HashMap<Int, String>()
        val lastRowTitlePerCat = HashMap<Int, String>()
        val lastRowIdxPerCat = HashMap<Int, Int>()

        val initialTargetIdx = if (targetRowTag.isNullOrBlank()) {
            -1
        } else {
            initialRows.indexOfFirst { rowKeyOf(it) == targetRowTag }
        }
        val initialActionable = actionableIndices(initialRows)
        val activePaneState = mutableIntStateOf(if (initialTargetIdx >= 0) PANE_RIGHT else PANE_LEFT)
        val activeRightIdxState = mutableIntStateOf(
            if (initialTargetIdx >= 0) initialTargetIdx else (initialActionable.firstOrNull() ?: -1),
        )
        if (activeRightIdxState.intValue in initialRows.indices) {
            val initRow = initialRows[activeRightIdxState.intValue]
            rowKeyOf(initRow)?.takeIf { it.isNotBlank() }?.let { lastRowKeyPerCat[initCat] = it }
            rowTitleOf(initRow)?.takeIf { it.isNotBlank() }?.let { lastRowTitlePerCat[initCat] = it }
            lastRowIdxPerCat[initCat] = activeRightIdxState.intValue
        }

        fun resolveRightIndex(catIdx: Int, rows: List<ComposeSettingRow>): Int {
            val acts = actionableIndices(rows)
            if (acts.isEmpty()) return -1
            val savedKey = lastRowKeyPerCat[catIdx]
            if (!savedKey.isNullOrBlank()) {
                val found = rows.indexOfFirst { rowKeyOf(it) == savedKey }
                if (found >= 0) return found
            }
            val savedTitle = lastRowTitlePerCat[catIdx]
            if (!savedTitle.isNullOrBlank()) {
                val foundByTitle = rows.indexOfFirst { rowTitleOf(it) == savedTitle }
                if (foundByTitle >= 0) return foundByTitle
            }
            val savedIdx = lastRowIdxPerCat[catIdx]
            if (savedIdx != null) {
                return acts.minByOrNull { kotlin.math.abs(it - savedIdx) } ?: acts.first()
            }
            return acts.first()
        }

        fun rememberActiveRightKey(catIdx: Int, rows: List<ComposeSettingRow>, idx: Int) {
            if (idx in rows.indices) {
                val r = rows[idx]
                rowKeyOf(r)?.takeIf { it.isNotBlank() }?.let { lastRowKeyPerCat[catIdx] = it }
                rowTitleOf(r)?.takeIf { it.isNotBlank() }?.let { lastRowTitlePerCat[catIdx] = it }
                lastRowIdxPerCat[catIdx] = idx
            }
        }

        fun selectCategory(nextIdx: Int) {
            val clamped = nextIdx.coerceIn(0, TvSettingsRegistry.CATEGORY_COUNT - 1)
            if (clamped != selectedCatState.intValue) {
                selectedCatState.intValue = clamped
                a.hostPrefs.edit()?.putString(
                    Prefs.TV_SETTINGS_LAST_CATEGORY,
                    TvSettingsRegistry.specAt(clamped).id,
                )?.apply()
                val nextRows = collectRows(clamped)
                rowsState.value = nextRows
                activeRightIdxState.intValue = resolveRightIndex(clamped, nextRows)
            }
        }

        fun refreshCurrentCategory(overrideCatIdx: Int? = null) {
            if (overrideCatIdx != null && overrideCatIdx in 0 until TvSettingsRegistry.CATEGORY_COUNT) {
                selectedCatState.intValue = overrideCatIdx
            }
            val cat = selectedCatState.intValue
            val refreshed = collectRows(cat)
            rowsState.value = refreshed
            val resolved = resolveRightIndex(cat, refreshed)
            activeRightIdxState.intValue = resolved
            if (resolved < 0 && activePaneState.intValue == PANE_RIGHT) {
                activePaneState.intValue = PANE_LEFT
            }
        }

        fun invokeRowAt(idx: Int) {
            val rows = rowsState.value
            val row = rows.getOrNull(idx) ?: return
            rememberActiveRightKey(selectedCatState.intValue, rows, idx)
            when (row) {
                is ComposeSettingRow.Action -> {
                    TvFocusSound.onConfirmKey(a)
                    row.onClick()
                    a.uiHandler.postDelayed({
                        val act = a.asActivity()
                        if (!act.isFinishing && !act.isDestroyed && act.hasWindowFocus()) {
                            refreshCurrentCategory()
                        }
                    }, 180L)
                }
                is ComposeSettingRow.Toggle -> {
                    TvFocusSound.onConfirmKey(a)
                    row.onToggle(!row.checked)
                    refreshCurrentCategory()
                }
                is ComposeSettingRow.Section -> Unit
            }
        }

        val keyHandler: (KeyEvent) -> Boolean = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (activePaneState.intValue == PANE_LEFT) {
                            if (selectedCatState.intValue > 0) {
                                selectCategory(selectedCatState.intValue - 1)
                            }
                        } else {
                            val rows = rowsState.value
                            val acts = actionableIndices(rows)
                            val pos = acts.indexOf(activeRightIdxState.intValue).let { if (it < 0) 0 else it }
                            if (pos > 0) {
                                val nextIdx = acts[pos - 1]
                                activeRightIdxState.intValue = nextIdx
                                rememberActiveRightKey(selectedCatState.intValue, rows, nextIdx)
                            }
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN) {
                        if (activePaneState.intValue == PANE_LEFT) {
                            if (selectedCatState.intValue < TvSettingsRegistry.CATEGORY_COUNT - 1) {
                                selectCategory(selectedCatState.intValue + 1)
                            }
                        } else {
                            val rows = rowsState.value
                            val acts = actionableIndices(rows)
                            val pos = acts.indexOf(activeRightIdxState.intValue).let { if (it < 0) 0 else it }
                            if (pos < acts.lastIndex) {
                                val nextIdx = acts[pos + 1]
                                activeRightIdxState.intValue = nextIdx
                                rememberActiveRightKey(selectedCatState.intValue, rows, nextIdx)
                            }
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && activePaneState.intValue == PANE_LEFT) {
                        val rows = rowsState.value
                        val resolved = resolveRightIndex(selectedCatState.intValue, rows)
                        if (resolved >= 0) {
                            activeRightIdxState.intValue = resolved
                            rememberActiveRightKey(selectedCatState.intValue, rows, resolved)
                            activePaneState.intValue = PANE_RIGHT
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && activePaneState.intValue == PANE_RIGHT) {
                        activePaneState.intValue = PANE_LEFT
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                        if (activePaneState.intValue == PANE_LEFT) {
                            val rows = rowsState.value
                            val resolved = resolveRightIndex(selectedCatState.intValue, rows)
                            if (resolved >= 0) {
                                TvFocusSound.onConfirmKey(a)
                                activeRightIdxState.intValue = resolved
                                rememberActiveRightKey(selectedCatState.intValue, rows, resolved)
                                activePaneState.intValue = PANE_RIGHT
                            }
                        } else {
                            invokeRowAt(activeRightIdxState.intValue)
                        }
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        TvFocusSound.onBackKey(a)
                        a.navigateBack()
                    }
                    true
                }
                else -> false
            }
        }

        return try {
            val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
                val catIdx = selectedCatState.intValue
                val spec = TvSettingsRegistry.specAt(catIdx)
                SettingsSplitPaneContent(
                    activity = a,
                    selectedCatIndex = catIdx,
                    activePane = activePaneState.intValue,
                    activeRightIdx = activeRightIdxState.intValue,
                    categoryTitle = spec.title,
                    categorySubtitle = spec.subtitle,
                    rows = rowsState.value,
                    onSelectCategory = { nextIdx ->
                        activePaneState.intValue = PANE_LEFT
                        selectCategory(nextIdx)
                    },
                    onEnterRightPane = {
                        val rows = rowsState.value
                        val resolved = resolveRightIndex(selectedCatState.intValue, rows)
                        if (resolved >= 0) {
                            activeRightIdxState.intValue = resolved
                            activePaneState.intValue = PANE_RIGHT
                        }
                    },
                    onInvokeRow = { idx ->
                        activePaneState.intValue = PANE_RIGHT
                        activeRightIdxState.intValue = idx
                        invokeRowAt(idx)
                    },
                    onBack = { a.navigateBack() },
                )
            }
            cv.tag = "primary"
            root.addView(cv, FrameLayout.LayoutParams(-1, -1))
            activeViewRef = java.lang.ref.WeakReference(cv)
            activeRefreshFn = { catOverride -> refreshCurrentCategory(catOverride) }
            activeKeyHandler = keyHandler
            a.hostScrollView?.visibility = View.GONE
            a.hostBodyView?.visibility = View.GONE
            a.setTvInitialFocusView(cv)
            true
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeSettings", "Compose settings mount failed", t)
            false
        }
    }
}

@Composable
private fun SettingsSplitPaneContent(
    activity: KinoAppHost,
    selectedCatIndex: Int,
    activePane: Int,
    activeRightIdx: Int,
    categoryTitle: String,
    categorySubtitle: String,
    rows: List<ComposeSettingRow>,
    onSelectCategory: (Int) -> Unit,
    onEnterRightPane: () -> Unit,
    onInvokeRow: (Int) -> Unit,
    onBack: () -> Unit,
) {
    KinoEnsureTvKeyboardModeOnWindowFocus()
    val categories = TvSettingsRegistry.CATEGORIES
    val listState = rememberLazyListState()

    LaunchedEffect(selectedCatIndex) {
        if (activeRightIdx >= 0 && activeRightIdx in rows.indices) {
            listState.kinoSnapToItem((activeRightIdx - 1).coerceAtLeast(0))
        } else {
            listState.kinoSnapToItem(0)
        }
    }

    LaunchedEffect(activePane, activeRightIdx, rows.size) {
        if (activePane != 1 || activeRightIdx !in rows.indices) return@LaunchedEffect
        val visible = listState.layoutInfo.visibleItemsInfo
        val isComfortablyVisible = visible.any {
            it.index == activeRightIdx &&
                it.offset >= 0 &&
                it.offset + it.size <= listState.layoutInfo.viewportEndOffset
        }
        if (!isComfortablyVisible) {
            val firstVis = visible.firstOrNull()?.index ?: 0
            val target = if (activeRightIdx < firstVis) {
                (activeRightIdx - 1).coerceAtLeast(0)
            } else {
                (activeRightIdx - 3).coerceAtLeast(0)
            }
            listState.kinoScrollToItem(target)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .padding(horizontal = 48.dp, vertical = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // Left category rail (tvOS 26 Frosted Obsidian Glass Rail)
        Column(
            modifier = Modifier
                .width(238.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(Color(0xB80D1118))
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 14.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = "设置",
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = "返回退出",
                    style = TextStyle(
                        color = KinoComposeTokens.TextMuted,
                        fontSize = 12.sp,
                    ),
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onBack,
                    ),
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            categories.forEachIndexed { idx, spec ->
                SettingsSidebarItem(
                    activity = activity,
                    categoryIndex = idx,
                    title = spec.title,
                    selected = idx == selectedCatIndex,
                    isActiveFocus = activePane == 0 && idx == selectedCatIndex,
                    onClick = {
                        onSelectCategory(idx)
                        onEnterRightPane()
                    },
                )
            }
        }

        // Right settings detail pane
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                text = categoryTitle,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            if (categorySubtitle.isNotBlank()) {
                BasicText(
                    text = categorySubtitle,
                    style = TextStyle(
                        color = KinoComposeTokens.TextSecondary,
                        fontSize = 13.sp,
                    ),
                )
            }
            val stableRowKeys = remember(rows) {
                val seen = HashMap<String, Int>(rows.size)
                rows.map { item ->
                    val base = when (item) {
                        is ComposeSettingRow.Section -> "sec-${item.title}"
                        is ComposeSettingRow.Action -> "act-${item.key}"
                        is ComposeSettingRow.Toggle -> "tog-${item.key}"
                    }
                    val count = (seen[base] ?: 0) + 1
                    seen[base] = count
                    if (count == 1) base else "$base#$count"
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp, start = 4.dp, end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
            ) {
                itemsIndexed(
                    items = rows,
                    key = { idx, _ -> stableRowKeys[idx] },
                    contentType = { _, item ->
                        when (item) {
                            is ComposeSettingRow.Section -> "setting-section"
                            is ComposeSettingRow.Action -> "setting-action"
                            is ComposeSettingRow.Toggle -> "setting-toggle"
                        }
                    },
                ) { idx, row ->
                    val isRowFocused = activePane == 1 && idx == activeRightIdx
                    when (row) {
                        is ComposeSettingRow.Section -> {
                            BasicText(
                                text = row.title,
                                style = TextStyle(
                                    color = Color(0x94CBD5E1),
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.8.sp,
                                ),
                                modifier = Modifier.padding(top = 14.dp, bottom = 4.dp, start = 6.dp),
                            )
                        }
                        is ComposeSettingRow.Action -> {
                            SettingsActionRowCard(
                                rowKey = row.key,
                                title = row.title,
                                subtitle = row.subtitle,
                                focused = isRowFocused,
                                onClick = { onInvokeRow(idx) },
                            )
                        }
                        is ComposeSettingRow.Toggle -> {
                            SettingsToggleRowCard(
                                rowKey = row.key,
                                title = row.title,
                                subtitle = row.subtitle,
                                checked = row.checked,
                                focused = isRowFocused,
                                onToggle = { onInvokeRow(idx) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSidebarItem(
    activity: KinoAppHost,
    categoryIndex: Int,
    title: String,
    selected: Boolean,
    isActiveFocus: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    isActiveFocus -> KinoComposeTokens.FocusFillPearl
                    selected -> KinoComposeTokens.ContentSeparator
                    else -> Color.Transparent
                },
            )
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(activity)
                    onClick()
                },
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        KinoSettingIconTile(
            glyph = categoryGlyphForIndex(categoryIndex),
            focused = isActiveFocus,
            tileSize = 30.dp,
            iconSize = 16.dp,
            onLightFocus = true,
        )
        BasicText(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = when {
                    isActiveFocus -> KinoComposeTokens.TextOnFocus
                    selected -> KinoComposeTokens.TextPrimary
                    else -> KinoComposeTokens.TextMutedCool
                },
                fontSize = 15.sp,
                fontWeight = if (isActiveFocus || selected) FontWeight.Bold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun SettingsActionRowCard(
    rowKey: String,
    title: String,
    subtitle: String,
    focused: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KinoComposeTokens.RadiusCard))
            .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.ContentSurfaceRest)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else Color.Transparent,
                shape = RoundedCornerShape(KinoComposeTokens.RadiusCard),
            )
            .tvConfirmKey(onClick = onClick)
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KinoSettingIconTile(
            glyph = settingGlyphForRow(rowKey, title),
            focused = focused,
            tileSize = 36.dp,
            iconSize = 19.dp,
            onLightFocus = true,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            if (subtitle.isNotBlank()) {
                BasicText(
                    text = subtitle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextSecondary,
                        fontSize = 12.5.sp,
                    ),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        BasicText(
            text = "›",
            style = TextStyle(
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextTertiary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
            ),
        )
    }
}

@Composable
private fun SettingsToggleRowCard(
    rowKey: String,
    title: String,
    subtitle: String,
    checked: Boolean,
    focused: Boolean,
    onToggle: () -> Unit,
) {
    val thumbOffsetState = animateDpAsState(
        targetValue = if (checked) 20.dp else 2.dp,
        animationSpec = if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) snap() else tween(durationMillis = MotionTokens.DURATION_FAST_MS, easing = FastOutSlowInEasing),
        label = "settingsSwitchThumb",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(KinoComposeTokens.RadiusCard))
            .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.ContentSurfaceRest)
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else Color.Transparent,
                shape = RoundedCornerShape(KinoComposeTokens.RadiusCard),
            )
            .tvConfirmKey(onClick = onToggle)
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggle,
            )
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KinoSettingIconTile(
            glyph = settingGlyphForRow(rowKey, title),
            focused = focused,
            tileSize = 36.dp,
            iconSize = 19.dp,
            onLightFocus = true,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            if (subtitle.isNotBlank()) {
                BasicText(
                    text = subtitle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextSecondaryOnFocus else KinoComposeTokens.TextSecondary,
                        fontSize = 12.5.sp,
                    ),
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Box(
            modifier = Modifier
                .width(46.dp)
                .height(26.dp)
                .clip(CircleShape)
                .background(
                    when {
                        focused && checked -> KinoComposeTokens.SwitchDark
                        focused -> Color(0x330E131D)
                        checked -> KinoComposeTokens.SwitchTrackOn
                        else -> KinoComposeTokens.BorderElevated
                    },
                )
                .border(
                    1.dp,
                    if (focused) Color(0x550E131D) else if (checked) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderElevated,
                    CircleShape,
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbOffsetState.value.roundToPx(), 0) }
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            focused && checked -> KinoComposeTokens.FocusFillPearl
                            focused -> KinoComposeTokens.SwitchDark
                            checked -> KinoComposeTokens.SwitchDark
                            else -> KinoComposeTokens.FocusFillPearl
                        },
                    ),
            )
        }
    }
}
