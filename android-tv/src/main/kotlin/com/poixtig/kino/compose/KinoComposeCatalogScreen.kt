// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.delay

@Immutable
internal data class ComposeCatalogVideosState(
    val title: String,
    val subtitle: String,
    val page: Int,
    val pageCount: Int,
    val loading: Boolean,
    val errorMessage: String = "",
    val videos: List<Cms.Video> = emptyList(),
)

/**
 * Pure Jetpack Compose TV screens for [com.poixtig.kino.CatalogScreen] (category picker &
 * paginated video/folder grid).
 */
internal object KinoComposeCatalogScreen {

    fun mountCategories(
        a: KinoAppHost,
        site: Cms.Site,
        categories: List<Cms.Category>,
        onOpenCategory: (Cms.Category) -> Unit,
    ): Boolean {
        val root = a.hostRootView ?: return false
        return try {
            val cv = KinoComposeHostBridge.createComposeView(a) {
                CatalogCategoriesContent(
                    siteName = site.name.orEmpty(),
                    categories = categories,
                    onBack = { a.navigateBack() },
                    onOpenCategory = onOpenCategory,
                )
            }
            cv.tag = "primary"
            root.addView(cv, FrameLayout.LayoutParams(-1, -1))
            a.hostScrollView?.visibility = View.GONE
            a.hostBodyView?.visibility = View.GONE
            a.setTvInitialFocusView(cv)
            true
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeCatalog", "Compose categories mount failed", t)
            false
        }
    }

    fun mountVideosHost(
        a: KinoAppHost,
        initialState: ComposeCatalogVideosState,
        onOpenVideo: (Cms.Video) -> Unit,
        onPrevPage: () -> Unit,
        onNextPage: () -> Unit,
    ): ((ComposeCatalogVideosState) -> Unit)? {
        val root = a.hostRootView ?: return null
        val stateHolder = mutableStateOf(initialState)
        return try {
            val cv = KinoComposeHostBridge.createComposeView(a) {
                CatalogVideosContent(
                    activity = a,
                    state = stateHolder.value,
                    onBack = { a.navigateBack() },
                    onOpenVideo = onOpenVideo,
                    onPrevPage = onPrevPage,
                    onNextPage = onNextPage,
                )
            }
            cv.tag = "primary"
            root.addView(cv, FrameLayout.LayoutParams(-1, -1))
            a.hostScrollView?.visibility = View.GONE
            a.hostBodyView?.visibility = View.GONE
            a.setTvInitialFocusView(cv);
            { next: ComposeCatalogVideosState -> stateHolder.value = next }
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeCatalog", "Compose videos mount failed", t)
            null
        }
    }
}

@Composable
private fun CatalogCategoriesContent(
    siteName: String,
    categories: List<Cms.Category>,
    onBack: () -> Unit,
    onOpenCategory: (Cms.Category) -> Unit,
) {
    val firstRequester = remember { FocusRequester() }
    LaunchedEffect(categories.isNotEmpty()) {
        if (categories.isNotEmpty()) {
            delay(32L)
            try {
                firstRequester.requestFocus()
            } catch (_: Throwable) {
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .padding(horizontal = 48.dp, vertical = 28.dp)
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
        CatalogHeaderRow(
            title = siteName.ifBlank { "分类目录" },
            meta = "${categories.size} 个分类",
            onBack = onBack,
        )
        val catGridState = rememberLazyGridState()
        LazyVerticalGrid(
            state = catGridState,
            columns = GridCells.Fixed(4),
            contentPadding = PaddingValues(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            itemsIndexed(categories, key = { idx, c -> "${c.id}-$idx" }, contentType = { _, _ -> "catalog-category-tab" }) { idx, cat ->
                TvComposeFilterChip(
                    label = cat.name,
                    selected = false,
                    focusRequester = if (idx == 0) firstRequester else null,
                    onClick = { onOpenCategory(cat) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun CatalogVideosContent(
    activity: KinoAppHost,
    state: ComposeCatalogVideosState,
    onBack: () -> Unit,
    onOpenVideo: (Cms.Video) -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
) {
    val gridState = rememberLazyGridState()
    val cardRequesters = remember { HashMap<Int, FocusRequester>() }
    fun requesterAt(idx: Int): FocusRequester = cardRequesters.getOrPut(idx) { FocusRequester() }
    var lastFocusedIdx by remember { mutableIntStateOf(0) }
    var lastPage by remember { mutableIntStateOf(state.page) }

    LaunchedEffect(state.page) {
        if (lastPage != state.page) {
            lastPage = state.page
            lastFocusedIdx = 0
            cardRequesters.clear()
            runCatching { gridState.scrollToItem(0) }
        }
    }

    LaunchedEffect(state.videos.size, state.page) {
        if (state.videos.isNotEmpty()) {
            delay(32L)
            val targetIdx = lastFocusedIdx.coerceIn(0, state.videos.lastIndex)
            val restored = runCatching { requesterAt(targetIdx).requestFocus(); true }.getOrDefault(false)
            if (!restored) {
                runCatching { requesterAt(0).requestFocus() }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .padding(horizontal = 48.dp, vertical = 24.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    onBack()
                    true
                } else if (ev.type == KeyEventType.KeyDown && (ev.key == Key.PageDown || ev.key == Key.ChannelDown)) {
                    if (!state.loading && (state.pageCount <= 0 || state.page < state.pageCount)) {
                        onNextPage()
                    }
                    true
                } else if (ev.type == KeyEventType.KeyDown && (ev.key == Key.PageUp || ev.key == Key.ChannelUp)) {
                    if (!state.loading && state.page > 1) {
                        onPrevPage()
                    }
                    true
                } else {
                    false
                }
            },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CatalogHeaderRow(
            title = state.title,
            meta = state.subtitle,
            onBack = onBack,
            trailingActions = {
                if (state.page > 1) {
                    TvComposeFilterChip(label = "上一页", selected = false, onClick = onPrevPage)
                }
                if (state.pageCount <= 0 || state.page < state.pageCount) {
                    TvComposeFilterChip(label = "下一页", selected = false, onClick = onNextPage)
                }
            },
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText(
                            text = "正在加载片单…",
                            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 15.sp),
                        )
                    }
                }
                state.errorMessage.isNotBlank() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText(
                            text = state.errorMessage,
                            style = TextStyle(color = Color(0xFFFCA5A5), fontSize = 14.sp),
                        )
                    }
                }
                state.videos.isEmpty() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText(
                            text = "这一页没有影片。",
                            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 15.sp),
                        )
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = 146.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(state.videos, key = { idx, v -> "${v.id}-$idx" }, contentType = { _, _ -> "catalog-video-card" }) { idx, video ->
                            TvComposePosterCard(
                                activity = activity,
                                title = video.title.orEmpty(),
                                posterUrl = video.poster.orEmpty(),
                                topBadge = video.remarks.orEmpty(),
                                bottomBadge = video.year.orEmpty(),
                                cardWidth = 142.dp,
                                focusRequester = requesterAt(idx),
                                onFocused = { lastFocusedIdx = idx },
                                onClick = { onOpenVideo(video) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogHeaderRow(
    title: String,
    meta: String,
    onBack: () -> Unit,
    trailingActions: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicText(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                color = KinoComposeTokens.TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
            ),
        )
        if (meta.isNotBlank()) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(KinoComposeTokens.SurfaceGlassLow)
                    .border(1.dp, KinoComposeTokens.StrokeHairline, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                BasicText(
                    text = meta,
                    maxLines = 1,
                    style = TextStyle(
                        color = KinoComposeTokens.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        trailingActions()
        TvComposeFilterChip(label = "‹ 返回", selected = false, onClick = onBack)
    }
}
