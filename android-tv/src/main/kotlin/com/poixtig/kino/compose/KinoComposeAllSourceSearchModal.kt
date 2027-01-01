// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import androidx.compose.runtime.Immutable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import com.poixtig.kino.Cms
import com.poixtig.kino.GlobalSearchScreen
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoLibraryHost
import com.poixtig.kino.Prefs
import com.poixtig.kino.SearchCoordinator
import com.poixtig.kino.TvDetailAllSourceSearchDialog
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvSearchContext
import com.poixtig.kino.TvSearchMatcher
import androidx.compose.ui.focus.focusRestorer

@Immutable
internal data class ComposeAllSourceFilterTab(
    val key: String,
    val label: String,
    val count: Int,
)

@Immutable
internal data class ComposeAllSourceCard(
    val stableKey: String,
    val site: Cms.Site,
    val video: Cms.Video,
    val sourceLabel: String,
    val metaLine: String,
)

@Immutable
internal data class ComposeAllSourceUiState(
    val query: String = "",
    val headerMeta: String = "搜索中…",
    val statusLine: String = "正在并发检索全部来源…",
    val activeFilter: String = "",
    val filterTabs: List<ComposeAllSourceFilterTab> = emptyList(),
    val cards: List<ComposeAllSourceCard> = emptyList(),
    val searching: Boolean = true,
    val hasFailures: Boolean = false,
)

/**
 * Pure Jetpack Compose modal for TV "全源搜索", replacing legacy RecyclerView / Dialog Views in
 * [TvDetailAllSourceSearchDialog] while reusing [SearchCoordinator] and [TvSearchMatcher].
 */
internal object KinoComposeAllSourceSearchModal {

    fun show(
        a: KinoLibraryHost,
        query: String,
        callback: TvDetailAllSourceSearchDialog.OnResultSelected?,
    ): Dialog {
        val pageTicket = a.hostGeneration
        val searchContext = TvSearchContext(a.currentConfig, a.isPrivateMode, a.hostEngineEpoch)
        val uiState = mutableStateOf(ComposeAllSourceUiState(query = query))
        val results = LinkedHashMap<String, GlobalSearchScreen.SourceResult>()
        val allSites = ArrayList<Cms.Site>(a.collectUserSearchableSites())

        var closed = false
        var coordinator: SearchCoordinator? = null
        var searchSerial = 0
        var finished = 0
        var matched = 0

        fun alive(): Boolean =
            !closed && a.isHostAlive() && pageTicket == a.hostGeneration &&
                searchContext.matches(a.currentConfig, a.isPrivateMode, a.hostEngineEpoch)

        fun rebuildState() {
            val activeFilter = uiState.value.activeFilter
            val tabs = ArrayList<ComposeAllSourceFilterTab>()
            var totalHits = 0
            var failures = false
            val allHits = ArrayList<TvSearchMatcher.Hit>()

            for (res in results.values) {
                if (res.outcome == SearchCoordinator.Outcome.FAILED ||
                    res.outcome == SearchCoordinator.Outcome.TIMEOUT
                ) {
                    failures = true
                }
                if (res.videos.isNotEmpty()) {
                    val rawSiteHits = ArrayList<TvSearchMatcher.Hit>(res.videos.size)
                    for (v in res.videos) {
                        if (TvSearchMatcher.isSourceVideo(v)) {
                            rawSiteHits.add(TvSearchMatcher.Hit(res.site, v))
                        }
                    }
                    val hits = TvSearchMatcher.filterAndRankHits(rawSiteHits, query, false)
                    totalHits += hits.size
                    if (activeFilter.isEmpty() || activeFilter == res.site.key) {
                        allHits.addAll(hits)
                    }
                    if (hits.isNotEmpty()) {
                        tabs.add(
                            ComposeAllSourceFilterTab(
                                key = res.site.key,
                                label = TvDetailAllSourceSearchDialog.resultSourceLabel(res.site),
                                count = hits.size,
                            ),
                        )
                    }
                }
            }
            val rankedAllHits = TvSearchMatcher.filterAndRankHits(allHits, query, false)
            allHits.clear()
            allHits.addAll(rankedAllHits)
            tabs.add(0, ComposeAllSourceFilterTab("", "全部", totalHits))

            val cards = allHits.map { hit ->
                ComposeAllSourceCard(
                    stableKey = "${hit.site.key}:${hit.video.id}",
                    site = hit.site,
                    video = hit.video,
                    sourceLabel = TvDetailAllSourceSearchDialog.resultSourceLabel(hit.site),
                    metaLine = TvDetailAllSourceSearchDialog.resultMeta(hit.video),
                )
            }
            val totalSources = allSites.size
            val stillRunning = finished < totalSources
            uiState.value = uiState.value.copy(
                headerMeta = if (stillRunning) "$finished/$totalSources 源 · $totalHits 项" else "$totalHits 项",
                statusLine = TvDetailAllSourceSearchDialog.formatPopupStatus(
                    finished,
                    totalSources,
                    matched,
                    totalHits,
                ),
                filterTabs = tabs,
                cards = cards,
                searching = stillRunning,
                hasFailures = failures,
            )
        }

        fun startSearch(sitesToQuery: List<Cms.Site>) {
            coordinator?.close()
            val serial = ++searchSerial
            if (sitesToQuery.isEmpty()) {
                uiState.value = uiState.value.copy(
                    headerMeta = "0 项",
                    statusLine = "当前仓库没有可搜索来源，请检查订阅配置。",
                    searching = false,
                    hasFailures = false,
                )
                return
            }
            val threads = GlobalSearchScreen.computeEffectiveSearchThreads(
                a.hostPrefs.getInt(Prefs.SEARCH_THREADS, 8),
                true,
                false,
            )
            SearchCoordinator.configureMaxPoolThreads(16)
            SearchCoordinator.configureThreads(threads)
            val rawTimeoutMs = Prefs.clampSearchTimeoutSeconds(a.hostPrefs.getInt(Prefs.SEARCH_TIMEOUT, 20)) * 1000L
            val perSourceMs = if (sitesToQuery.size >= 60) minOf(7500L, rawTimeoutMs) else minOf(9500L, rawTimeoutMs)
            val sessionMs = SearchCoordinator.computeSessionTimeoutMs(sitesToQuery.size, perSourceMs, threads)

            val coord = SearchCoordinator(
                { site, keyword ->
                    if (Thread.currentThread().isInterrupted || !alive()) return@SearchCoordinator emptyList()
                    val listing = a.fetchAllSourceSearchPage(searchContext, site, keyword, 1)
                    if (listing?.videos == null) return@SearchCoordinator emptyList()
                    val seen = HashSet<String>()
                    val out = ArrayList<Cms.Video>()
                    for (v in listing.videos) {
                        if (TvSearchMatcher.isSourceVideo(v) && seen.add(v.id)) out.add(v)
                    }
                    out
                },
                { site, videos, outcome ->
                    a.uiHandler.post {
                        if (!alive() || serial != searchSerial) return@post
                        val retained = if (videos == null) emptyList() else ArrayList(videos)
                        val eff = if (outcome == SearchCoordinator.Outcome.RESULT && retained.isEmpty()) {
                            SearchCoordinator.Outcome.EMPTY
                        } else {
                            outcome
                        }
                        results[site.key] = GlobalSearchScreen.SourceResult(site, retained, eff, null)
                        finished++
                        if (eff == SearchCoordinator.Outcome.RESULT && retained.isNotEmpty()) {
                            matched++
                        }
                        rebuildState()
                    }
                },
                perSourceMs,
                sessionMs,
                24,
            )
            coordinator = coord
            coord.start(sitesToQuery, query)
        }

        val dlg = com.poixtig.kino.TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply { diagName = "compose-all-source" }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            AllSourceSearchModalContent(
                activity = a,
                state = uiState.value,
                onSelectFilter = { key ->
                    uiState.value = uiState.value.copy(activeFilter = key)
                    rebuildState()
                },
                onPickResult = { site, video ->
                    closed = true
                    coordinator?.close()
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    callback?.onSelected(site, video)
                },
                onRetryFailed = {
                    val retryList = results.values
                        .filter {
                            it.outcome == SearchCoordinator.Outcome.FAILED ||
                                it.outcome == SearchCoordinator.Outcome.TIMEOUT
                        }
                        .map { it.site }
                    if (retryList.isNotEmpty()) {
                        finished = maxOf(0, finished - retryList.size)
                        for (s in retryList) results.remove(s.key)
                        rebuildState()
                        startSearch(retryList)
                    }
                },
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            closed = true
            coordinator?.close()
            focusToken?.restore()
        }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "detail-all-source-search")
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
        }
        startSearch(allSites)
        return dlg
    }
}

@Composable
private fun AllSourceSearchModalContent(
    activity: KinoAppHost,
    state: ComposeAllSourceUiState,
    onSelectFilter: (String) -> Unit,
    onPickResult: (Cms.Site, Cms.Video) -> Unit,
    onRetryFailed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val closeRequester = remember { FocusRequester() }
    val firstCardRequester = remember { FocusRequester() }
    var autoFocusedCard by remember { mutableStateOf(false) }
    var anyChildFocused by remember { mutableStateOf(false) }

    KinoWindowFocusedInitialFocus(
        state.cards.isNotEmpty(),
        isAnyChildFocused = { anyChildFocused },
        targetRequester = { if (state.cards.isNotEmpty()) firstCardRequester else closeRequester },
        fallbackRequester = { closeRequester },
    )
    LaunchedEffect(state.cards.isNotEmpty()) {
        if (state.cards.isNotEmpty() && !autoFocusedCard) {
            if (firstCardRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })) {
                autoFocusedCard = true
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                val target = if (state.cards.isNotEmpty()) firstCardRequester else closeRequester
                runCatching { target.requestFocus(); true }.getOrDefault(false)
            }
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
                .fillMaxWidth(0.90f)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicText(
                    text = "全源搜索 · ${state.query}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(KinoComposeTokens.SurfaceGlassLow)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, CircleShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    BasicText(
                        text = state.headerMeta,
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
                if (state.hasFailures) {
                    TvComposeFilterChip(
                        label = "重试失败源",
                        selected = false,
                        onClick = onRetryFailed,
                    )
                }
                TvComposeFilterChip(
                    label = "关闭",
                    selected = false,
                    focusRequester = closeRequester,
                    onClick = onDismiss,
                )
            }

            // Source filter capsules
            if (state.filterTabs.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.focusRestorer(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(state.filterTabs, key = { _, t -> "src-${t.key}" }, contentType = { _, _ -> "allsrc-tab" }) { _, tab ->
                        TvComposeFilterChip(
                            label = "${tab.label} ${tab.count}",
                            selected = state.activeFilter == tab.key,
                            onClick = { onSelectFilter(tab.key) },
                        )
                    }
                }
            }

            // Status line
            BasicText(
                text = state.statusLine,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = KinoComposeTokens.TextTertiary, fontSize = 12.sp),
            )

            // Results grid or empty state
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.cards.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText(
                            text = if (state.searching) "正在并发检索全部启用片源…" else "未检索到匹配片源，可尝试重试失败来源。",
                            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 14.sp),
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 230.dp),
                        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize().focusRestorer(),
                    ) {
                        itemsIndexed(state.cards, key = { idx, c -> "${c.stableKey}-$idx" }, contentType = { _, _ -> "allsrc-card" }) { idx, card ->
                            AllSourceResultCard(
                                activity = activity,
                                card = card,
                                focusRequester = if (idx == 0) firstCardRequester else null,
                                onClick = {
                                    TvFocusSound.onConfirmKey(activity)
                                    onPickResult(card.site, card.video)
                                },
                            )
                        }
                    }
                }
            }

            BasicText(
                text = "↑↓←→ 选择结果  ·  确认键直达该源详情  ·  返回键关闭弹窗",
                style = TextStyle(color = KinoComposeTokens.TextTertiary, fontSize = 12.sp),
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun AllSourceResultCard(
    activity: KinoAppHost,
    card: ComposeAllSourceCard,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        animationSpec = if (weakGpu) snap() else tween(durationMillis = MotionTokens.DURATION_REDUCED_HUD_FADE_MS, easing = FastOutSlowInEasing),
        label = "allSourceCardScale",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .graphicsLayer {
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
            }
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) KinoComposeTokens.SurfaceGlassHigh else KinoComposeTokens.SurfaceGlassLow)
            .border(
                width = if (focused) 1.6.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline,
                shape = RoundedCornerShape(14.dp),
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .tvConfirmKey(onClick = onClick)
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(54.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                .background(KinoComposeTokens.GlassLow),
        ) {
            KinoPosterImage(
                activity = activity,
                url = card.video.poster.orEmpty(),
                targetWidthPx = activity.dpPx(54f),
                targetHeightPx = activity.dpPx(80f),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BasicText(
                text = card.video.title.orEmpty(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            if (card.metaLine.isNotBlank()) {
                BasicText(
                    text = card.metaLine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.sp),
                )
            }
            BasicText(
                text = card.sourceLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextIce,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
        }
    }
}
