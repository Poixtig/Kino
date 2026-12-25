// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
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
import com.poixtig.kino.MainActivity
import com.poixtig.kino.Prefs
import com.poixtig.kino.SettingsScreen
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvSettingsRegistry
import kotlinx.coroutines.delay

internal sealed class ComposeSettingRow {
    data class Section(val title: String) : ComposeSettingRow()
    data class Action(
        val key: String,
        val title: String,
        val subtitle: String,
        val onClick: () -> Unit,
    ) : ComposeSettingRow()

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
 * replacing legacy LinearLayout / ScrollView inflation inside [SettingsScreen].
 */
internal object KinoComposeSettingsScreen {

    private var activeViewRef: java.lang.ref.WeakReference<android.view.View>? = null
    private var activeRefreshFn: ((Int?) -> Unit)? = null

    fun tryRefreshInPlace(a: MainActivity, requestedCatIdx: Int?): Boolean {
        val root = a.root ?: return false
        val view = activeViewRef?.get() ?: return false
        if (view.parent !== root || !view.isAttachedToWindow) {
            activeViewRef = null
            activeRefreshFn = null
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
        val root = a.root ?: return false
        val selectedCatState = mutableIntStateOf(initialCategoryIndex.coerceIn(0, TvSettingsRegistry.CATEGORY_COUNT - 1))
        val rowsState = mutableStateOf(collectRows(selectedCatState.intValue))
        val refreshTick = mutableIntStateOf(0)

        fun refreshCurrentCategory(overrideCatIdx: Int? = null) {
            if (overrideCatIdx != null && overrideCatIdx in 0 until TvSettingsRegistry.CATEGORY_COUNT) {
                selectedCatState.intValue = overrideCatIdx
            }
            rowsState.value = collectRows(selectedCatState.intValue)
            refreshTick.intValue++
        }

        return try {
            val cv = KinoComposeHostBridge.createComposeView(a) {
                val catIdx = selectedCatState.intValue
                val spec = TvSettingsRegistry.specAt(catIdx)
                SettingsSplitPaneContent(
                    activity = a,
                    selectedCatIndex = catIdx,
                    categoryTitle = spec.title,
                    categorySubtitle = spec.subtitle,
                    rows = rowsState.value,
                    targetRowTag = targetRowTag,
                    onSelectCategory = { nextIdx ->
                        if (nextIdx != selectedCatState.intValue) {
                            selectedCatState.intValue = nextIdx
                            a.prefs?.edit()?.putString(
                                Prefs.TV_SETTINGS_LAST_CATEGORY,
                                TvSettingsRegistry.specAt(nextIdx).id,
                            )?.apply()
                            rowsState.value = collectRows(nextIdx)
                        }
                    },
                    onActionInvoked = { row ->
                        row.onClick()
                        a.ui.postDelayed({ refreshCurrentCategory() }, 180L)
                    },
                    onToggleInvoked = { row, checked ->
                        row.onToggle(checked)
                        refreshCurrentCategory()
                    },
                    onBack = { a.onBackPressed() },
                )
            }
            cv.tag = "primary"
            root.addView(cv, FrameLayout.LayoutParams(-1, -1))
            activeViewRef = java.lang.ref.WeakReference(cv)
            activeRefreshFn = { catOverride -> refreshCurrentCategory(catOverride) }
            a.scroll?.visibility = View.GONE
            a.body?.visibility = View.GONE
            a.tvInitialFocus = cv
            true
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeSettings", "Compose settings mount failed", t)
            false
        }
    }
}

@Composable
private fun SettingsSplitPaneContent(
    activity: MainActivity,
    selectedCatIndex: Int,
    categoryTitle: String,
    categorySubtitle: String,
    rows: List<ComposeSettingRow>,
    targetRowTag: String?,
    onSelectCategory: (Int) -> Unit,
    onActionInvoked: (ComposeSettingRow.Action) -> Unit,
    onToggleInvoked: (ComposeSettingRow.Toggle, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val categories = TvSettingsRegistry.CATEGORIES
    val sidebarRequesters = remember { List(categories.size) { FocusRequester() } }
    val firstRightRequester = remember { FocusRequester() }
    val targetRowRequester = remember { FocusRequester() }
    val firstFocusableIdx = remember(rows) {
        rows.indexOfFirst { it !is ComposeSettingRow.Section }
    }
    val targetIdx = remember(rows, targetRowTag) {
        if (targetRowTag.isNullOrBlank()) -1
        else rows.indexOfFirst {
            (it is ComposeSettingRow.Action && it.key == targetRowTag) ||
                (it is ComposeSettingRow.Toggle && it.key == targetRowTag)
        }
    }

    LaunchedEffect(Unit) {
        delay(36L)
        try {
            if (targetIdx >= 0) {
                targetRowRequester.requestFocus()
            } else if (selectedCatIndex in sidebarRequesters.indices) {
                sidebarRequesters[selectedCatIndex].requestFocus()
            }
        } catch (_: Throwable) {
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .padding(horizontal = 42.dp, vertical = 28.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.Back || ev.key == Key.Escape)
                ) {
                    onBack()
                    true
                } else {
                    false
                }
            },
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // Left category rail
        Column(
            modifier = Modifier
                .width(232.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(20.dp))
                .background(KinoComposeTokens.SurfaceGlassLow)
                .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp))
                .padding(horizontal = 14.dp, vertical = 18.dp)
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionRight && firstFocusableIdx >= 0) {
                        try {
                            firstRightRequester.requestFocus()
                        } catch (_: Throwable) {
                        }
                        true
                    } else {
                        false
                    }
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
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
                TvComposeFilterChip(label = "返回", selected = false, onClick = onBack)
            }
            Spacer(modifier = Modifier.height(6.dp))
            categories.forEachIndexed { idx, spec ->
                SettingsSidebarItem(
                    activity = activity,
                    categoryIndex = idx,
                    title = spec.title,
                    selected = idx == selectedCatIndex,
                    focusRequester = sidebarRequesters[idx],
                    onFocused = { onSelectCategory(idx) },
                    onClick = {
                        onSelectCategory(idx)
                        if (firstFocusableIdx >= 0) {
                            try {
                                firstRightRequester.requestFocus()
                            } catch (_: Throwable) {
                            }
                        }
                    },
                )
            }
        }

        // Right settings detail pane
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                        if (selectedCatIndex in sidebarRequesters.indices) {
                            try {
                                sidebarRequesters[selectedCatIndex].requestFocus()
                            } catch (_: Throwable) {
                            }
                        }
                        true
                    } else {
                        false
                    }
                },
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
            LazyColumn(
                contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp, start = 4.dp, end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                itemsIndexed(rows, key = { idx, item ->
                    when (item) {
                        is ComposeSettingRow.Section -> "sec-${item.title}-$idx"
                        is ComposeSettingRow.Action -> "act-${item.key}-$idx"
                        is ComposeSettingRow.Toggle -> "tog-${item.key}-$idx"
                    }
                }) { idx, row ->
                    val req = when {
                        idx == targetIdx -> targetRowRequester
                        idx == firstFocusableIdx -> firstRightRequester
                        else -> null
                    }
                    when (row) {
                        is ComposeSettingRow.Section -> {
                            BasicText(
                                text = row.title,
                                style = TextStyle(
                                    color = Color(0xFF93C5FD),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp, start = 4.dp),
                            )
                        }
                        is ComposeSettingRow.Action -> {
                            SettingsActionRowCard(
                                activity = activity,
                                rowKey = row.key,
                                title = row.title,
                                subtitle = row.subtitle,
                                focusRequester = req,
                                onClick = { onActionInvoked(row) },
                            )
                        }
                        is ComposeSettingRow.Toggle -> {
                            SettingsToggleRowCard(
                                activity = activity,
                                rowKey = row.key,
                                title = row.title,
                                subtitle = row.subtitle,
                                checked = row.checked,
                                focusRequester = req,
                                onToggle = { onToggleInvoked(row, !row.checked) },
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
    activity: MainActivity,
    categoryIndex: Int,
    title: String,
    selected: Boolean,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "settingsSideScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(13.dp))
            .background(
                when {
                    focused -> Color.White
                    selected -> KinoComposeTokens.SurfaceGlassHigh
                    else -> Color.Transparent
                },
            )
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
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
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        KinoSettingIconTile(
            glyph = categoryGlyphForIndex(categoryIndex),
            focused = focused,
            tileSize = 30.dp,
            iconSize = 16.dp,
            onLightFocus = true,
        )
        BasicText(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = if (focused) Color(0xFF0A0C10) else Color.White,
                fontSize = 15.sp,
                fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun SettingsActionRowCard(
    activity: MainActivity,
    rowKey: String,
    title: String,
    subtitle: String,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.015f else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "settingsRowScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(15.dp))
            .background(if (focused) KinoComposeTokens.SurfaceGlassHigh else KinoComposeTokens.SurfaceGlassLow)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else KinoComposeTokens.StrokeHairline,
                shape = RoundedCornerShape(15.dp),
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(activity)
                    onClick()
                },
            )
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KinoSettingIconTile(
            glyph = settingGlyphForRow(rowKey, title),
            focused = focused,
            tileSize = 36.dp,
            iconSize = 19.dp,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = Color.White, fontSize = 15.5.sp, fontWeight = FontWeight.Bold),
            )
            if (subtitle.isNotBlank()) {
                BasicText(
                    text = subtitle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.5.sp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        BasicText(
            text = "›",
            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
private fun SettingsToggleRowCard(
    activity: MainActivity,
    rowKey: String,
    title: String,
    subtitle: String,
    checked: Boolean,
    focusRequester: FocusRequester?,
    onToggle: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.015f else 1f,
        animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        label = "settingsToggleScale",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 20.dp else 2.dp,
        animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
        label = "settingsSwitchThumb",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(15.dp))
            .background(if (focused) KinoComposeTokens.SurfaceGlassHigh else KinoComposeTokens.SurfaceGlassLow)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) Color.White else KinoComposeTokens.StrokeHairline,
                shape = RoundedCornerShape(15.dp),
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(activity)
                    onToggle()
                },
            )
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        KinoSettingIconTile(
            glyph = settingGlyphForRow(rowKey, title),
            focused = focused,
            tileSize = 36.dp,
            iconSize = 19.dp,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            BasicText(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = Color.White, fontSize = 15.5.sp, fontWeight = FontWeight.Bold),
            )
            if (subtitle.isNotBlank()) {
                BasicText(
                    text = subtitle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.5.sp),
                )
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Box(
            modifier = Modifier
                .width(46.dp)
                .height(26.dp)
                .clip(CircleShape)
                .background(if (checked) Color(0xFFEAEFF7) else Color(0x36FFFFFF))
                .border(1.dp, if (checked) Color(0xCCFFFFFF) else Color(0x38FFFFFF), CircleShape),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(if (checked) Color(0xFF0E131D) else Color(0xF0FFFFFF)),
            )
        }
    }
}
