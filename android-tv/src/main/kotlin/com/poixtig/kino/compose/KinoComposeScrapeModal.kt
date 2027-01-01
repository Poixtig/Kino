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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.ImmersivePoster
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.SeriesScrapeStore
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvEpisodeMetadata
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvSeriesScrapeDialog
import com.poixtig.kino.TvSeriesScraper
import java.util.Locale
import androidx.compose.ui.focus.focusRestorer

@Immutable
internal data class ComposeScrapeUiState(
    val query: String = "",
    val filterKind: String = "all",
    val seasonFilter: Int = 0,
    val currentMatchedTitle: String = "",
    val currentSourceId: String = "",
    val statusText: String = "",
    val loading: Boolean = false,
    val candidates: List<TvSeriesScrapeDialog.MediaCandidate> = emptyList(),
)

/**
 * Pure Jetpack Compose TV modal for manual TMDB/Douban/Bangumi scraping & override binding,
 * replacing the legacy ScrollView/LinearLayout modal in [TvSeriesScrapeDialog].
 */
internal object KinoComposeScrapeModal {

    fun show(
        a: KinoAppHost,
        site: Cms.Site?,
        video: Cms.Video,
        activeLine: Cms.Line?,
        onUpdated: Runnable?,
        onApplyCandidate: (TvSeriesScrapeDialog.MediaCandidate, SeriesScrapeStore.OverrideRecord, Int) -> Unit,
        onOpenAdvancedTools: () -> Unit,
    ): Dialog {
        val siteKey = site?.key.orEmpty()
        val videoId = video.id.orEmpty()
        val rawTitle = video.title?.trim().orEmpty()
        val existing = SeriesScrapeStore.load(a.asActivity(), siteKey, videoId, rawTitle)
        val record = existing ?: SeriesScrapeStore.OverrideRecord()
        val isMovie = TvSeriesScrapeDialog.isLikelyMovieVideo(site, video, activeLine)
        val initialTitle = if (record.matchedTitle.isNotEmpty()) record.matchedTitle else rawTitle
        val initialParsed = TvSeriesScraper.parseScrapeQuery(initialTitle)
        val inferredSeason = if (isMovie) {
            0
        } else if (initialParsed.seasonNumber > 0) {
            initialParsed.seasonNumber
        } else {
            TvSeriesScraper.inferVideoSeasonNumber(video)
        }
        val defaultQuery = if (isMovie) {
            TvSeriesScraper.cleanWorkTitle(initialTitle).ifBlank { initialParsed.baseTitle }
        } else if (initialParsed.baseTitle.isNotEmpty()) {
            initialParsed.baseTitle
        } else {
            TvSeriesScraper.cleanWorkTitle(rawTitle)
        }
        val preferAnime = TvSeriesScrapeDialog.isAnimeHint(site, video)

        val uiState = mutableStateOf(
            ComposeScrapeUiState(
                query = defaultQuery,
                seasonFilter = inferredSeason,
                currentMatchedTitle = record.matchedTitle,
                currentSourceId = if (record.metadataSource.isNotBlank() && record.subjectId.isNotBlank()) {
                    "${record.metadataSource}:${record.subjectId}"
                } else {
                    record.subjectId
                },
                statusText = "正在检索「$defaultQuery」…",
                loading = true,
            ),
        )
        var searchSeq = 0
        var activeSearchJob: kotlinx.coroutines.Job? = null
        val ticket = a.hostGeneration

        fun executeSearch(rawInput: String, seasonOverride: Int = uiState.value.seasonFilter) {
            val q = rawInput.trim().ifBlank { defaultQuery }
            if (q.isBlank()) return
            val parsed = TvSeriesScraper.parseScrapeQuery(q)
            val movieMode = isMovie || uiState.value.filterKind == "movie"
            val resolvedSeason = if (movieMode) 0 else if (parsed.seasonNumber > 0) parsed.seasonNumber else seasonOverride
            val baseQuery = if (movieMode) q else parsed.baseTitle.ifBlank { q }
            val mySeq = ++searchSeq
            val seasonHint = if (resolvedSeason > 0) "（自动匹配第${resolvedSeason}季）" else ""
            uiState.value = uiState.value.copy(
                query = q,
                seasonFilter = resolvedSeason,
                loading = true,
                statusText = "正在检索「$baseQuery」$seasonHint…",
                candidates = emptyList(),
            )
            activeSearchJob?.cancel()
            activeSearchJob = com.poixtig.kino.core.KinoCoroutines.launchIo {
                val found = try {
                    TvSeriesScrapeDialog.searchAllCandidatesProgressive(
                        a = a.asActivity(),
                        query = baseQuery,
                        preferAnime = preferAnime,
                        explicitTargetSeason = resolvedSeason,
                        onPartial = { partial ->
                            a.uiHandler.post {
                                if (!a.isHostAlive() || ticket != a.hostGeneration || mySeq != searchSeq) return@post
                                uiState.value = uiState.value.copy(
                                    loading = false,
                                    candidates = partial,
                                    statusText = "已匹配 ${partial.size} 条结果，正在补充更多候选…",
                                )
                            }
                        },
                    )
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    emptyList()
                }
                com.poixtig.kino.core.KinoCoroutines.onMain {
                    if (!a.isHostAlive() || ticket != a.hostGeneration || mySeq != searchSeq) return@onMain
                    uiState.value = uiState.value.copy(
                        loading = false,
                        candidates = found,
                        statusText = if (found.isEmpty()) "未找到匹配条目，可尝试精简片名重新搜索。" else "共匹配 ${found.size} 条结果，确认键立即绑定",
                    )
                }
            }
        }

        val dlg = com.poixtig.kino.TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply { diagName = "compose-scrape-modal" }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            ScrapeModalContent(
                activity = a,
                state = uiState.value,
                onQueryChange = { uiState.value = uiState.value.copy(query = it) },
                onSearch = { executeSearch(uiState.value.query) },
                onSelectFilter = { kind ->
                    uiState.value = uiState.value.copy(
                        filterKind = kind,
                        seasonFilter = if (kind == "movie") 0 else uiState.value.seasonFilter,
                    )
                },
                onClearSeasonFilter = { executeSearch(uiState.value.query, 0) },
                onSelectCandidate = { cand ->
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onApplyCandidate(cand, record, uiState.value.seasonFilter)
                },
                onClearOverride = {
                    SeriesScrapeStore.remove(a.asActivity(), siteKey, videoId, rawTitle)
                    ImmersivePoster.invalidateCachedBackdrop(a.asActivity(), rawTitle, video.year)
                    TvEpisodeMetadata.clearCache()
                    clearComposeEpisodeMetaCache()
                    a.showToast("已清除手动刮削绑定")
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onUpdated?.run()
                },
                onOpenAdvancedTools = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onOpenAdvancedTools()
                },
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        cv.isFocusable = false
        cv.isFocusableInTouchMode = false
        cv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.onWindowFocusGained = {
            cv.post { cv.getChildAt(0)?.requestFocus() }
        }
        dlg.setOnShowListener {
            cv.post { cv.getChildAt(0)?.requestFocus() }
        }
        dlg.setOnDismissListener {
            activeSearchJob?.cancel()
            focusToken?.restore()
        }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "series-scrape-modal")
        TvDialogFocusCoordinator.safeShow(dlg)
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            win.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN,
            )
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = 5894
            }
        }
        a.uiHandler.post {
            if (dlg.isShowing && a.isHostAlive() && ticket == a.hostGeneration && searchSeq == 0) {
                executeSearch(defaultQuery, inferredSeason)
            }
        }
        return dlg
    }
}

@Composable
private fun ScrapeModalContent(
    activity: KinoAppHost,
    state: ComposeScrapeUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSelectFilter: (String) -> Unit,
    onClearSeasonFilter: () -> Unit,
    onSelectCandidate: (TvSeriesScrapeDialog.MediaCandidate) -> Unit,
    onClearOverride: () -> Unit,
    onOpenAdvancedTools: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fieldRequester = remember { FocusRequester() }
    val searchBtnRequester = remember { FocusRequester() }
    val firstCandRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var fieldFocused by remember { mutableStateOf(false) }
    var userEdited by remember { mutableStateOf(false) }
    var focusedOnce by remember { mutableStateOf(false) }

    val filtered = remember(state.candidates, state.filterKind) {
        when (state.filterKind) {
            "tv" -> state.candidates.filter { it.kind != "movie" }
            "movie" -> state.candidates.filter { it.kind == "movie" }
            else -> state.candidates
        }
    }

    var anyChildFocused by remember { mutableStateOf(false) }

    KinoWindowFocusedInitialFocus(
        filtered.isNotEmpty(),
        isAnyChildFocused = { anyChildFocused || fieldFocused || userEdited },
        targetRequester = { if (filtered.isNotEmpty()) firstCandRequester else searchBtnRequester },
        fallbackRequester = { searchBtnRequester },
    )
    LaunchedEffect(filtered.isNotEmpty()) {
        if (filtered.isNotEmpty() && !focusedOnce && !fieldFocused && !userEdited) {
            if (firstCandRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })) {
                focusedOnce = true
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim)
            .onFocusChanged { anyChildFocused = it.hasFocus }
            .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                val target = if (filtered.isNotEmpty()) firstCandRequester else searchBtnRequester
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
                .fillMaxWidth(0.76f)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    BasicText(
                        text = "手动精准刮削",
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    if (state.currentMatchedTitle.isNotBlank()) {
                        BasicText(
                            text = "当前绑定：${state.currentMatchedTitle}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 12.sp),
                        )
                    }
                }
                TvComposeFilterChip(label = "集数偏移", selected = false, onClick = onOpenAdvancedTools)
                if (state.currentMatchedTitle.isNotBlank()) {
                    TvComposeFilterChip(label = "清除绑定", selected = false, onClick = onClearOverride)
                }
                TvComposeFilterChip(label = "关闭", selected = false, onClick = onDismiss)
            }

            // Search bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                KinoComposeQrInputField(
                    activity = activity,
                    value = state.query,
                    onValueChange = {
                        userEdited = true
                        onQueryChange(it)
                    },
                    promptTitle = "手动精准刮削片名",
                    placeholder = "输入准确片名或扫码输入",
                    registerWhenUnfocused = true,
                    imeAction = ImeAction.Search,
                    focusRequester = fieldRequester,
                    onSubmit = {
                        keyboardController?.hide()
                        onSearch()
                    },
                    modifier = Modifier.weight(1f),
                )
                TvComposeFilterChip(
                    label = "搜索",
                    selected = true,
                    focusRequester = searchBtnRequester,
                    onClick = {
                        keyboardController?.hide()
                        userEdited = false
                        focusedOnce = false
                        onSearch()
                    },
                )
            }

            // Filter tabs + season chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvComposeFilterChip(label = "全部", selected = state.filterKind == "all", onClick = { onSelectFilter("all") })
                TvComposeFilterChip(label = "剧集", selected = state.filterKind == "tv", onClick = { onSelectFilter("tv") })
                TvComposeFilterChip(label = "电影", selected = state.filterKind == "movie", onClick = { onSelectFilter("movie") })
                if (state.seasonFilter > 0) {
                    TvComposeFilterChip(
                        label = "第${state.seasonFilter}季 ✕",
                        selected = true,
                        onClick = onClearSeasonFilter,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                BasicText(
                    text = state.statusText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = KinoComposeTokens.TextTertiary, fontSize = 12.sp),
                )
            }

            // Candidates list
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (filtered.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText(
                            text = if (state.loading) "正在向 TMDB 检索候选条目…" else "暂无匹配条目",
                            style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 14.sp),
                        )
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize().focusRestorer(),
                    ) {
                        itemsIndexed(filtered, key = { idx, c -> "${c.source}:${c.subjectId}:$idx" }, contentType = { _, _ -> "scrape-candidate-row" }) { idx, cand ->
                            ScrapeCandidateRow(
                                activity = activity,
                                cand = cand,
                                isCurrent = state.currentSourceId.isNotBlank() && (state.currentSourceId == cand.subjectId || state.currentSourceId == "${cand.source}:${cand.subjectId}"),
                                seasonFilter = state.seasonFilter,
                                focusRequester = if (idx == 0) firstCandRequester else null,
                                onClick = {
                                    TvFocusSound.onConfirmKey(activity)
                                    onSelectCandidate(cand)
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
private fun ScrapeCandidateRow(
    activity: KinoAppHost,
    cand: TvSeriesScrapeDialog.MediaCandidate,
    isCurrent: Boolean,
    seasonFilter: Int,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.015f else 1f,
        animationSpec = if (weakGpu) snap() else tween(durationMillis = MotionTokens.DURATION_MICRO_MS, easing = FastOutSlowInEasing),
        label = "scrapeCandScale",
    )
    val srcLabel = when (cand.source) {
        "tmdb" -> "TMDB"
        "bangumi" -> "Bangumi"
        else -> "豆瓣"
    }
    val kindLabel = when (cand.kind) {
        "movie" -> "电影"
        "anime" -> "动漫"
        else -> "剧集"
    }
    val metaText = remember(cand, seasonFilter) {
        buildString {
            append(srcLabel).append(" · ").append(kindLabel)
            if (cand.year.isNotEmpty()) append(" · ").append(cand.year)
            if (cand.score > 0.1) append(" · ★ ").append(String.format(Locale.US, "%.1f", cand.score))
            if (cand.totalEpisodes > 0) append(" · ").append(cand.totalEpisodes).append('集')
            if (seasonFilter > 0 && cand.source == "tmdb" && cand.kind != "movie") {
                append(" · 自动定位第").append(seasonFilter).append('季')
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                val sc = scaleState.value
                scaleX = sc
                scaleY = sc
            }
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) KinoComposeTokens.SurfaceGlassHigh else KinoComposeTokens.SurfaceGlassLow)
            .border(
                width = if (focused) 1.6.dp else 1.dp,
                color = when {
                    focused -> KinoComposeTokens.FocusRimWhite
                    isCurrent -> KinoComposeTokens.StrokeStrong
                    else -> KinoComposeTokens.StrokeHairline
                },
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
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(74.dp)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusBadge))
                .background(KinoComposeTokens.GlassLow),
        ) {
            KinoPosterImage(
                activity = activity,
                url = cand.posterUrl,
                targetWidthPx = activity.dpPx(52f),
                targetHeightPx = activity.dpPx(74f),
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                text = cand.title + if (isCurrent) "  [当前]" else "",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            BasicText(
                text = metaText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = Color(0xFF9FB0C8), fontSize = 12.5.sp),
            )
            if (cand.synopsis.isNotBlank()) {
                BasicText(
                    text = cand.synopsis,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(color = Color(0xBBCBD5E1), fontSize = 12.sp),
                )
            }
        }
    }
}
