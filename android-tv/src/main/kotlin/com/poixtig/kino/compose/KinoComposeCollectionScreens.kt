// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import java.util.Locale
import androidx.compose.runtime.Immutable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Favorites
import com.poixtig.kino.LocalMediaLibrary
import com.poixtig.kino.core.KinoAppHost
import androidx.compose.ui.focus.focusRestorer

/**
 * Full Jetpack Compose Android TV Favorites wall.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeFavoritesScreen(
    activity: KinoAppHost,
    entries: List<Favorites.Entry>,
    privateMode: Boolean,
    onOpenEntry: (Favorites.Entry) -> Unit,
    onCloudSync: () -> Unit,
    onBack: () -> Unit,
) {
    val firstCardRequester = remember { FocusRequester() }
    val backRequester = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    var anyChildFocused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused

    LaunchedEffect(windowFocused, entries.isNotEmpty()) {
        if (!windowFocused || focusedOnce || anyChildFocused) return@LaunchedEffect
        val target = if (entries.isNotEmpty()) firstCardRequester else backRequester
        if (target.requestFocusFrameSynced(maxFrames = 6)) {
            focusedOnce = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                val target = if (entries.isNotEmpty()) firstCardRequester else backRequester
                runCatching { target.requestFocus() }
                    .onFailure { runCatching { backRequester.requestFocus() } }
            }
            .padding(horizontal = 48.dp, vertical = 26.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    onBack()
                    true
                } else {
                    false
                }
            },
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(
                text = "我的收藏",
                style = TextStyle(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = KinoComposeTokens.TextPrimary,
                ),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(KinoComposeTokens.GlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                BasicText(
                    text = if (entries.isEmpty()) "暂无片单" else "${entries.size} 部",
                    style = KinoComposeTokens.TabularCaption,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            if (!privateMode) {
                TvObsidianFocusSurface(
                    onClick = onCloudSync,
                    cornerRadius = 999.dp,
                    restColor = KinoComposeTokens.GlassLow,
                    restStroke = KinoComposeTokens.StrokeHairline,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
                ) { focused ->
                    BasicText(
                        text = "多端云同步",
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                        ),
                    )
                }
            }
            TvObsidianFocusSurface(
                onClick = onBack,
                focusRequester = backRequester,
                cornerRadius = 999.dp,
                restColor = KinoComposeTokens.GlassLow,
                restStroke = KinoComposeTokens.StrokeHairline,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
            ) { focused ->
                BasicText(
                    text = "返回",
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                    ),
                )
            }
        }

        if (entries.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.GlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = "把喜欢的内容留在这里。打开影片详情，选择“收藏”即可加入。",
                    style = TextStyle(
                        fontSize = 15.sp,
                        color = KinoComposeTokens.TextSecondary,
                    ),
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                modifier = Modifier
                    .fillMaxSize()
                    .focusRestorer(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp, start = 4.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                itemsIndexed(
                    items = entries,
                    key = { idx, e -> "fav:${e.key()}:$idx" },
                    contentType = { _, _ -> "favorite-poster-card" },
                ) { idx, entry ->
                    TvComposePosterCard(
                        activity = activity,
                        title = entry.title,
                        posterUrl = entry.poster,
                        onClick = { onOpenEntry(entry) },
                        focusRequester = if (idx == 0) firstCardRequester else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Immutable
internal data class KinoComposeLocalDriveUiState(
    val items: List<LocalMediaLibrary.LocalVideoItem> = emptyList(),
    val driveLabels: List<String> = emptyList(),
    val selectedDrive: String = "",
    val scanning: Boolean = false,
    val statusText: String = "",
)

/**
 * Full Jetpack Compose Android TV Local Drive / USB Media Library screen.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeLocalDriveScreen(
    activity: KinoAppHost,
    state: KinoComposeLocalDriveUiState,
    onSelectDrive: (String) -> Unit,
    onOpenItem: (LocalMediaLibrary.LocalVideoItem) -> Unit,
    onScanRefresh: () -> Unit,
    onPickDirectory: () -> Unit,
    onBack: () -> Unit,
) {
    val firstCardRequester = remember { FocusRequester() }
    val scanRequester = remember { FocusRequester() }
    var focusedOnce by remember { mutableStateOf(false) }
    var anyChildFocused by remember { mutableStateOf(false) }
    val windowFocused = LocalWindowInfo.current.isWindowFocused

    val filtered = remember(state.items, state.selectedDrive) {
        if (state.selectedDrive.isBlank()) {
            state.items
        } else {
            state.items.filter { it.driveLabel == state.selectedDrive }
        }
    }

    LaunchedEffect(windowFocused, filtered.isNotEmpty()) {
        if (!windowFocused || focusedOnce || anyChildFocused) return@LaunchedEffect
        val target = if (filtered.isNotEmpty()) firstCardRequester else scanRequester
        if (target.requestFocusFrameSynced(maxFrames = 6)) {
            focusedOnce = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                val target = if (filtered.isNotEmpty()) firstCardRequester else scanRequester
                runCatching { target.requestFocus() }
                    .onFailure { runCatching { scanRequester.requestFocus() } }
            }
            .padding(horizontal = 48.dp, vertical = 26.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    onBack()
                    true
                } else {
                    false
                }
            },
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(
                text = "本地硬盘",
                style = TextStyle(
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = KinoComposeTokens.TextPrimary,
                ),
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(KinoComposeTokens.GlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(999.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                BasicText(
                    text = state.statusText.ifBlank { "${filtered.size} 部影片" },
                    style = KinoComposeTokens.TabularCaption,
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            TvObsidianFocusSurface(
                onClick = onScanRefresh,
                focusRequester = scanRequester,
                cornerRadius = 999.dp,
                restColor = KinoComposeTokens.GlassMid,
                restStroke = KinoComposeTokens.StrokeSpecular,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
            ) { focused ->
                BasicText(
                    text = if (state.scanning) "扫描中…" else "扫描硬盘",
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                    ),
                )
            }
            TvObsidianFocusSurface(
                onClick = onPickDirectory,
                cornerRadius = 999.dp,
                restColor = KinoComposeTokens.GlassLow,
                restStroke = KinoComposeTokens.StrokeHairline,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
            ) { focused ->
                BasicText(
                    text = "选择目录",
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                    ),
                )
            }
            TvObsidianFocusSurface(
                onClick = onBack,
                cornerRadius = 999.dp,
                restColor = KinoComposeTokens.GlassLow,
                restStroke = KinoComposeTokens.StrokeHairline,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 9.dp),
            ) { focused ->
                BasicText(
                    text = "返回",
                    style = TextStyle(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                    ),
                )
            }
        }

        if (state.driveLabels.size > 1) {
            val distinctDriveLabels = remember(state.driveLabels) { state.driveLabels.distinct() }
            val driveItemCounts = remember(state.items) {
                state.items.groupingBy { it.driveLabel }.eachCount()
            }
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRestorer(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "drive-all", contentType = "drive-filter-chip") {
                    TvComposeFilterChip(
                        label = "全部存储",
                        selected = state.selectedDrive.isBlank(),
                        countText = "${state.items.size}",
                        onClick = { onSelectDrive("") },
                    )
                }
                items(
                    items = distinctDriveLabels,
                    key = { label -> "drive:$label" },
                    contentType = { "drive-filter-chip" },
                ) { label ->
                    TvComposeFilterChip(
                        label = label,
                        selected = state.selectedDrive == label,
                        countText = "${driveItemCounts[label] ?: 0}",
                        onClick = { onSelectDrive(label) },
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.GlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = if (state.scanning) "正在扫描外接硬盘与本地影片目录…" else "暂未扫描到本地影片，请插入 U 盘或点击“选择目录”。",
                    style = TextStyle(
                        fontSize = 15.sp,
                        color = KinoComposeTokens.TextSecondary,
                    ),
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                modifier = Modifier
                    .fillMaxSize()
                    .focusRestorer(),
                contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp, start = 4.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                itemsIndexed(
                    items = filtered,
                    key = { idx, item -> "local:${item.id}:$idx" },
                    contentType = { _, _ -> "local-poster-card" },
                ) { idx, item ->
                    val badge = when {
                        item.doubanScore > 0.0 -> "豆瓣 ${String.format(Locale.ROOT, "%.1f", item.doubanScore)}"
                        item.remarks.isNotBlank() -> item.remarks
                        item.isSeries && item.episodes.isNotEmpty() -> "共 ${item.episodes.size} 集"
                        else -> ""
                    }
                    TvComposePosterCard(
                        activity = activity,
                        title = item.title.ifBlank { item.rawTitle },
                        posterUrl = item.posterUrl,
                        subtitle = item.driveLabel,
                        topBadge = badge,
                        bottomBadge = item.year,
                        onClick = { onOpenItem(item) },
                        focusRequester = if (idx == 0) firstCardRequester else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

internal class KinoComposeLocalDriveBridge(
    private val activity: KinoAppHost,
    private val onOpenItem: (LocalMediaLibrary.LocalVideoItem) -> Unit,
    private val onScanRefresh: () -> Unit,
    private val onPickDirectory: () -> Unit,
    private val onBack: () -> Unit,
) {
    private val state: MutableState<KinoComposeLocalDriveUiState> =
        mutableStateOf(KinoComposeLocalDriveUiState())
    private var composeView: ComposeView? = null

    fun mountIfTv() {
        val root = activity.hostRootView ?: return
        if (composeView != null && composeView?.parent === root) return
        val cv = KinoComposeHostBridge.createComposeView(activity) {
            KinoComposeLocalDriveScreen(
                activity = activity,
                state = state.value,
                onSelectDrive = { label -> state.value = state.value.copy(selectedDrive = label) },
                onOpenItem = onOpenItem,
                onScanRefresh = onScanRefresh,
                onPickDirectory = onPickDirectory,
                onBack = onBack,
            )
        }
        cv.tag = "local-drive-compose"
        root.addView(cv, FrameLayout.LayoutParams(-1, -1))
        activity.hostScrollView?.visibility = View.GONE
        composeView = cv
    }

    fun update(items: List<LocalMediaLibrary.LocalVideoItem>, scanning: Boolean, statusText: String) {
        if (composeView == null) return
        val drives = items.map { it.driveLabel }.filter { it.isNotBlank() }.distinct()
        state.value = state.value.copy(
            items = items,
            driveLabels = drives,
            scanning = scanning,
            statusText = statusText,
        )
    }
}
