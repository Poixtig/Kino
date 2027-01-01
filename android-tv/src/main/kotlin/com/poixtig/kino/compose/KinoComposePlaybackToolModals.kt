// Copyright (C) 2026 Poixtig
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import java.util.Locale
import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.DandanplayProvider
import com.poixtig.kino.TvFocusSound
import java.util.concurrent.atomic.AtomicBoolean
import com.poixtig.kino.DanmuProvider
import com.poixtig.kino.KinoOnlineSubtitleClient
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.SubtitlePreferenceStore
import com.poixtig.kino.TvDanmuSearchDialog
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvOnlineSubtitleDialog
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.TvSeriesScraper
import com.poixtig.kino.core.KinoCoroutines
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusRestorer
import kotlinx.coroutines.CancellationException

/**
 * Pure Jetpack Compose TV Playback Tool Modals covering:
 * - Online Subtitle Search ([TvOnlineSubtitleDialog])
 * - Subtitle Style Drawer ([com.poixtig.kino.KinoPlaybackSubtitleStyleDrawer])
 * - Multi-Dimension Video Filter ([com.poixtig.kino.VideoFilterDialog])
 * - Danmu Search & Bind ([TvDanmuSearchDialog])
 * - Playback Toolbar Order ([com.poixtig.kino.TvToolbarOrderDialog])
 * - First-Play Remote Guide ([com.poixtig.kino.TvFirstPlayGuideOverlay])
 */
private val SUBTITLE_LANG_FILTERS = listOf(
    KinoOnlineSubtitleClient.LANG_ALL to "全部语言",
    KinoOnlineSubtitleClient.LANG_BILINGUAL to "中英双语",
    KinoOnlineSubtitleClient.LANG_CHS to "简体中文",
    KinoOnlineSubtitleClient.LANG_CHT to "繁体中文",
    KinoOnlineSubtitleClient.LANG_ENG to "英文",
)

internal object KinoComposePlaybackToolModals {

    private fun createOverlayDialog(
        a: KinoAppHost,
        diagName: String = "playback-tool-compose",
        onDispatchDpadKey: ((KeyEvent) -> Boolean)? = null,
        content: @Composable (dismiss: () -> Unit) -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply { this.diagName = diagName }
        if (onDispatchDpadKey != null) {
            dlg.onDispatchDpadKey = onDispatchDpadKey
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.let { win ->
            win.setWindowAnimations(0)
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val composeView = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            content {
                TvDialogFocusCoordinator.safeDismiss(dlg)
            }
        }
        composeView.isFocusable = false
        composeView.isFocusableInTouchMode = false
        composeView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        composeView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
        KinoComposeHostBridge.attachToDialog(a.asActivity(), dlg, composeView)
        dlg.setContentView(composeView)
        dlg.onWindowFocusGained = {
            composeView.post {
                composeView.getChildAt(0)?.requestFocus()
            }
        }
        dlg.setOnShowListener {
            composeView.post {
                composeView.getChildAt(0)?.requestFocus()
            }
        }
        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "playback-tool-compose")
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, false)
        }
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }

    fun showOnlineSubtitle(
        a: KinoAppHost,
        initialQuery: String,
        quickQueries: List<String>?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long,
        currentSaved: SubtitlePreferenceStore.ExternalBinding?,
        callback: TvOnlineSubtitleDialog.Callback?,
    ) {
        if (!a.isHostAlive()) return
        createOverlayDialog(a) { dismiss ->
            OnlineSubtitleContent(
                a = a,
                initialQuery = initialQuery,
                quickQueries = quickQueries.orEmpty(),
                imdbId = imdbId,
                season = season,
                episode = episode,
                videoDurationMs = videoDurationMs,
                currentSaved = currentSaved,
                callback = callback,
                onDismiss = dismiss,
            )
        }
    }

    @Composable
    private fun OnlineSubtitleContent(
        a: KinoAppHost,
        initialQuery: String,
        quickQueries: List<String>,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long,
        currentSaved: SubtitlePreferenceStore.ExternalBinding?,
        callback: TvOnlineSubtitleDialog.Callback?,
        onDismiss: () -> Unit,
    ) {
        var query by remember { mutableStateOf(initialQuery) }
        var activeLang by remember { mutableStateOf(KinoOnlineSubtitleClient.LANG_ALL) }
        var activeProvider by remember { mutableStateOf(KinoOnlineSubtitleClient.PROVIDER_ALL) }
        var status by remember { mutableStateOf("正在并发检索在线字幕…") }
        var loading by remember { mutableStateOf(false) }
        var downloading by remember { mutableStateOf(false) }
        val results = remember { mutableStateListOf<KinoOnlineSubtitleClient.Result>() }
        val providerStates = remember { mutableStateListOf<KinoOnlineSubtitleClient.ProviderProgress>() }
        val scope = rememberCoroutineScope()
        var searchJob by remember { mutableStateOf<Job?>(null) }
        var cancelToken by remember { mutableStateOf(AtomicBoolean(false)) }
        val searchBtnFocus = remember { FocusRequester() }

        fun stopSearch(userStopped: Boolean) {
            cancelToken.set(true)
            searchJob?.cancel()
            searchJob = null
            if (userStopped && loading) {
                loading = false
                status = if (results.isEmpty()) {
                    "已停止检索，可修改片名或点击快捷词重试"
                } else {
                    "已停止检索，当前已获取 ${results.size} 条字幕，可直接点击挂载"
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                cancelToken.set(true)
                searchJob?.cancel()
            }
        }

        fun runSearch(targetQuery: String) {
            val q = targetQuery.trim()
            if (q.isEmpty() && imdbId.isNullOrBlank()) {
                status = "请输入片名后再搜索"
                return
            }
            stopSearch(userStopped = false)
            val token = AtomicBoolean(false)
            cancelToken = token
            activeProvider = KinoOnlineSubtitleClient.PROVIDER_ALL
            results.clear()
            providerStates.clear()
            loading = true
            status = "正在实时并发检索「$q」（出结果即可直接点击挂载）…"
            searchJob = scope.launch {
                try {
                    KinoCoroutines.onIo {
                        KinoOnlineSubtitleClient.searchStreaming(
                            query = q,
                            imdbId = imdbId,
                            season = season,
                            episode = episode,
                            videoDurationMs = videoDurationMs,
                            cancelled = token,
                        ) { partialResults, progress, completed ->
                            if (token.get()) return@searchStreaming
                            scope.launch {
                                if (token.get()) return@launch
                                results.clear()
                                results.addAll(partialResults)
                                providerStates.clear()
                                providerStates.addAll(progress)
                                val searchingCount = progress.count { it.state == KinoOnlineSubtitleClient.STATE_SEARCHING }
                                if (completed) {
                                    loading = false
                                    status = if (partialResults.isEmpty()) {
                                        "未找到匹配字幕，可精简片名或尝试英文片名重试"
                                    } else {
                                        val hitProviders = progress.count { it.count > 0 }
                                        "检索完成：来自 $hitProviders 个源共 ${partialResults.size} 条字幕，点击直接下载挂载"
                                    }
                                } else {
                                    status = if (partialResults.isEmpty()) {
                                        "正在并发检索「$q」（$searchingCount 个字幕源检索中，可随时点停止）…"
                                    } else {
                                        "已找到 ${partialResults.size} 条字幕（还有 $searchingCount 个源检索中，可直接点击挂载）"
                                    }
                                }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    if (!token.get()) {
                        loading = false
                        if (results.isEmpty()) {
                            status = "检索异常，请重试"
                        }
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            runSearch(query)
        }

        val providerCounts = remember(results.size) {
            val map = LinkedHashMap<String, Int>()
            for (r in results) {
                val p = r.provider.ifBlank { "其他" }
                map[p] = (map[p] ?: 0) + 1
            }
            map
        }

        val filtered = remember(results.size, activeLang, activeProvider) {
            results.filter { item ->
                val langOk = activeLang == KinoOnlineSubtitleClient.LANG_ALL || item.langBucket == activeLang
                val provOk = activeProvider == KinoOnlineSubtitleClient.PROVIDER_ALL || item.provider == activeProvider
                langOk && provOk
            }
        }

        ModalBackdrop(onDismiss = onDismiss, initialFocusRequester = searchBtnFocus) {
            Column(
                modifier = Modifier
                    .widthIn(min = 680.dp, max = 880.dp)
                    .fillMaxHeight(0.84f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(KinoComposeTokens.LiquidGlassPanelBrush)
                    .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            text = "在线字幕搜索",
                            style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                        )
                        BasicText(
                            text = status,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = if (loading) KinoComposeTokens.StatusInfoBlue else KinoComposeTokens.TextSlateSecondary,
                                fontSize = 12.5.sp,
                            ),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (currentSaved != null) {
                            ModalPillButton(
                                text = "清除已挂字幕",
                                danger = true,
                                onClick = {
                                    callback?.onClearSaved()
                                    onDismiss()
                                },
                            )
                        }
                        ModalPillButton(text = "关闭", onClick = onDismiss)
                    }
                }

                if (providerStates.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(
                            items = providerStates,
                            key = { it.provider },
                            contentType = { "sub_provider_state" },
                        ) { ps ->
                            val (label, bg, fg) = when (ps.state) {
                                KinoOnlineSubtitleClient.STATE_DONE -> Triple(
                                    "${ps.provider} · ${ps.count}",
                                    Color(0x2A22C55E),
                                    KinoComposeTokens.StatusSuccessLight,
                                )
                                KinoOnlineSubtitleClient.STATE_SEARCHING -> Triple(
                                    "${ps.provider} 检索中…",
                                    Color(0x2A3B82F6),
                                    KinoComposeTokens.StatusInfoBlue,
                                )
                                KinoOnlineSubtitleClient.STATE_TIMEOUT -> Triple(
                                    "${ps.provider} 超时",
                                    Color(0x22EF4444),
                                    KinoComposeTokens.StatusDangerLight,
                                )
                                KinoOnlineSubtitleClient.STATE_COOLDOWN -> Triple(
                                    "${ps.provider} 冷却",
                                    KinoComposeTokens.SurfaceSlateTint,
                                    KinoComposeTokens.TextSlateMuted,
                                )
                                KinoOnlineSubtitleClient.STATE_SKIPPED -> Triple(
                                    "${ps.provider} 跳过",
                                    KinoComposeTokens.SurfaceSlateTint,
                                    KinoComposeTokens.TextSlateMuted,
                                )
                                else -> Triple(
                                    "${ps.provider} 0条",
                                    KinoComposeTokens.SurfaceSlateTint,
                                    KinoComposeTokens.TextIce,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(bg)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                BasicText(
                                    text = label,
                                    style = TextStyle(color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    KinoComposeQrInputField(
                        activity = a,
                        value = query,
                        onValueChange = { query = it },
                        promptTitle = "在线字幕搜索片名",
                        placeholder = "输入片名或手机扫码输入",
                        registerWhenUnfocused = true,
                        onSubmit = { runSearch(query) },
                        modifier = Modifier.weight(1f),
                    )
                    ModalPillButton(
                        text = if (loading) "停止" else "搜索",
                        primary = !loading,
                        danger = loading,
                        modifier = Modifier.focusRequester(searchBtnFocus),
                        onClick = {
                            if (loading) {
                                stopSearch(userStopped = true)
                            } else {
                                runSearch(query)
                            }
                        },
                    )
                }

                if (quickQueries.isNotEmpty()) {
                    LazyRow(modifier = Modifier.focusRestorer(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(
                            items = quickQueries.distinct().take(6),
                            key = { it },
                            contentType = { "quick_query" },
                        ) { qq ->
                            ModalPillButton(
                                text = qq,
                                onClick = {
                                    query = qq
                                    runSearch(qq)
                                },
                            )
                        }
                    }
                }

                LazyRow(modifier = Modifier.focusRestorer(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(
                        items = SUBTITLE_LANG_FILTERS,
                        key = { it.first },
                        contentType = { "sub_lang" },
                    ) { (code, label) ->
                        ModalPillButton(
                            text = label,
                            selected = activeLang == code,
                            onClick = { activeLang = code },
                        )
                    }
                    if (providerCounts.size > 1) {
                        item(key = "prov_all", contentType = "sub_prov") {
                            ModalPillButton(
                                text = "全部源(${results.size})",
                                selected = activeProvider == KinoOnlineSubtitleClient.PROVIDER_ALL,
                                onClick = { activeProvider = KinoOnlineSubtitleClient.PROVIDER_ALL },
                            )
                        }
                        providerCounts.entries.forEach { (prov, cnt) ->
                            item(key = "prov_$prov", contentType = "sub_prov") {
                                ModalPillButton(
                                    text = "$prov($cnt)",
                                    selected = activeProvider == prov,
                                    onClick = { activeProvider = prov },
                                )
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).focusRestorer(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (filtered.isEmpty() && loading) {
                        item(key = "sub_loading_hint", contentType = "sub_hint") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(KinoComposeTokens.SurfaceChipRest)
                                    .padding(horizontal = 18.dp, vertical = 22.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(
                                    text = "正在并发检索多站字幕，最快源返回后将立即显示…（可随时点击上方「停止」或切换片名）",
                                    style = TextStyle(color = KinoComposeTokens.TextCoolSecondary, fontSize = 13.5.sp),
                                )
                            }
                        }
                    }
                    itemsIndexed(
                        items = filtered,
                        key = { idx, item -> "${item.provider}_${item.url}_$idx" },
                        contentType = { _, _ -> "subtitle_item" },
                    ) { _, item ->
                        ModalListRow(
                            title = item.title.ifBlank { "未命名字幕" },
                            subtitle = listOfNotNull(
                                item.provider.takeIf { it.isNotBlank() },
                                item.format.uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
                                item.langLabel.takeIf { it.isNotBlank() },
                                item.durationMatchBadge(videoDurationMs).takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            onClick = {
                                if (downloading) return@ModalListRow
                                downloading = true
                                status = "正在下载并校验：${item.title}…"
                                scope.launch {
                                    var danmuBlockedMsg: String? = null
                                    val mounted = try {
                                        KinoCoroutines.onIo {
                                            val subUri = KinoOnlineSubtitleClient.downloadToPersistent(a.asActivity(), item)
                                            val mime = KinoOnlineSubtitleClient.mimeForFormat(item.format)
                                            subUri to mime
                                        }
                                    } catch (de: KinoOnlineSubtitleClient.DanmuSubtitleException) {
                                        danmuBlockedMsg = de.message
                                        null
                                    } catch (t: Throwable) {
                                        if (t is CancellationException) throw t
                                        null
                                    }
                                    downloading = false
                                    if (mounted != null) {
                                        stopSearch(userStopped = false)
                                        callback?.onMounted(item, mounted.first, mounted.second, false)
                                        onDismiss()
                                    } else if (!danmuBlockedMsg.isNullOrBlank()) {
                                        results.remove(item)
                                        status = danmuBlockedMsg
                                    } else {
                                        status = "字幕下载失败，请尝试其他条目"
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    fun showDanmuSearch(
        a: KinoAppHost,
        provider: DandanplayProvider,
        rawTitle: String?,
        episodeName: String?,
        callback: TvDanmuSearchDialog.SelectionCallback?,
    ): Dialog? {
        if (!a.isHostAlive()) return null
        val defaultQuery = TvSeriesScraper.cleanNetdiskDanmuQuery(rawTitle, episodeName)
        return createOverlayDialog(a) { dismiss ->
            var query by remember { mutableStateOf(defaultQuery) }
            var status by remember { mutableStateOf("输入剧名检索弹幕番剧与分集") }
            var selectedAnimeIdx by remember { mutableIntStateOf(-1) }
            val animes = remember { mutableStateListOf<DanmuProvider.AnimeHit>() }
            val episodes = remember { mutableStateListOf<DanmuProvider.Candidate>() }
            val searchFocus = remember { FocusRequester() }

            val scope = rememberCoroutineScope()
            var searchJob by remember { mutableStateOf<Job?>(null) }
            var episodesJob by remember { mutableStateOf<Job?>(null) }
            var activeToken by remember { mutableStateOf<DanmuProvider.CancellationToken?>(null) }

            DisposableEffect(Unit) {
                onDispose {
                    activeToken?.cancel()
                    searchJob?.cancel()
                    episodesJob?.cancel()
                }
            }

            fun doSearch(q: String) {
                val trimmed = q.trim()
                if (trimmed.isEmpty()) return
                activeToken?.cancel()
                searchJob?.cancel()
                status = "正在检索「$trimmed」…"
                val token = DanmuProvider.CancellationToken()
                activeToken = token
                searchJob = scope.launch {
                    val hits = try {
                        KinoCoroutines.onIo { provider.searchAnimes(trimmed, token) }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        emptyList()
                    }
                    animes.clear()
                    animes.addAll(hits)
                    episodes.clear()
                    selectedAnimeIdx = -1
                    status = if (hits.isEmpty()) "未找到匹配弹幕库条目" else "找到 ${hits.size} 部作品，选择左侧加载分集"
                }
            }

            fun loadEpisodes(idx: Int, hit: DanmuProvider.AnimeHit) {
                selectedAnimeIdx = idx
                activeToken?.cancel()
                episodesJob?.cancel()
                status = "正在加载「${hit.animeTitle}」分集列表…"
                val token = DanmuProvider.CancellationToken()
                activeToken = token
                episodesJob = scope.launch {
                    val eps = try {
                        KinoCoroutines.onIo { provider.listEpisodes(hit.sourceOrigin, hit.animeId, token) }
                    } catch (t: Throwable) {
                        if (t is CancellationException) throw t
                        emptyList()
                    }
                    episodes.clear()
                    episodes.addAll(eps)
                    status = if (eps.isEmpty()) "该作品暂无可用弹幕分集" else "共 ${eps.size} 集，点击立即挂载弹幕"
                }
            }

            LaunchedEffect(Unit) {
                if (query.isNotBlank()) doSearch(query)
            }

            ModalBackdrop(onDismiss = dismiss, initialFocusRequester = searchFocus) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 740.dp, max = 940.dp)
                        .fillMaxHeight(0.84f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(KinoComposeTokens.LiquidGlassPanelBrush)
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            BasicText(
                                text = "手动搜索弹幕",
                                style = TextStyle(color = KinoComposeTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                            )
                            BasicText(
                                text = status,
                                style = TextStyle(color = KinoComposeTokens.TextSlateSecondary, fontSize = 12.5.sp),
                            )
                        }
                        ModalPillButton(text = "关闭", onClick = dismiss)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KinoComposeQrInputField(
                            activity = a,
                            value = query,
                            onValueChange = { query = it },
                            promptTitle = "手动搜索弹幕片名",
                            placeholder = "输入作品名称或扫码输入",
                            registerWhenUnfocused = true,
                            onSubmit = { doSearch(query) },
                            modifier = Modifier.weight(1f),
                        )
                        ModalPillButton(
                            text = "搜索",
                            primary = true,
                            modifier = Modifier.focusRequester(searchFocus),
                            onClick = { doSearch(query) },
                        )
                    }

                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxHeight().focusRestorer(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = animes,
                                key = { idx, hit -> "${hit.animeTitle}_$idx" },
                                contentType = { _, _ -> "danmaku_anime" },
                            ) { idx, hit ->
                                ModalListRow(
                                    title = hit.animeTitle.ifBlank { "未知作品" },
                                    subtitle = hit.typeDescription.orEmpty(),
                                    selected = idx == selectedAnimeIdx,
                                    onClick = { loadEpisodes(idx, hit) },
                                )
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxHeight().focusRestorer(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = episodes,
                                key = { idx, ep -> "${ep.episodeTitle}_${ep.sourceOrigin}_$idx" },
                                contentType = { _, _ -> "danmaku_episode" },
                            ) { _, ep ->
                                ModalListRow(
                                    title = ep.episodeTitle.ifBlank { ep.animeTitle.ifBlank { "分集弹幕" } },
                                    subtitle = ep.sourceOrigin,
                                    onClick = {
                                        dismiss()
                                        callback?.onEpisodeSelected(ep)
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
    internal fun ModalBackdrop(
        onDismiss: () -> Unit,
        initialFocusRequester: FocusRequester? = null,
        content: @Composable () -> Unit,
    ) {
        var anyChildFocused by remember { mutableStateOf(false) }
        if (initialFocusRequester != null) {
            KinoWindowFocusedInitialFocus(
                initialFocusRequester,
                isAnyChildFocused = { anyChildFocused },
                targetRequester = { initialFocusRequester },
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    initialFocusRequester?.let { req ->
                        runCatching { req.requestFocus(); true }.getOrDefault(false)
                    } ?: false
                }
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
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
            content()
        }
    }

    @Composable
    internal fun ModalPillButton(
        text: String,
        modifier: Modifier = Modifier,
        primary: Boolean = false,
        selected: Boolean = false,
        danger: Boolean = false,
        forceFocusedVisual: Boolean = false,
        deterministicFocus: Boolean? = null,
        onClick: () -> Unit,
    ) {
        val soundHost = LocalContext.current as? KinoAppHost
        val onClickWithSound: () -> Unit = {
            TvFocusSound.onConfirmKey(soundHost)
            onClick()
        }
        var focused by remember { mutableStateOf(false) }
        val showFocused = deterministicFocus ?: (focused || forceFocusedVisual)
        val shape = RoundedCornerShape(999.dp)
        val bg = when {
            showFocused && danger -> Color(0xFFE5484D)
            showFocused -> KinoComposeTokens.FocusFillPearl
            selected -> KinoComposeTokens.BorderSubtle
            danger -> Color(0x22D84A4A)
            primary -> KinoComposeTokens.SurfaceChipSoft
            else -> KinoComposeTokens.SurfaceChipSoft
        }
        val fg = when {
            showFocused && danger -> KinoComposeTokens.TextPrimary
            showFocused -> KinoComposeTokens.ObsidianDeep
            danger -> Color(0xFFFFB4B4)
            primary -> KinoComposeTokens.SurfacePearlBright.copy(alpha = 0.93f)
            else -> KinoComposeTokens.TextIce.copy(alpha = 0.88f)
        }
        val borderColor = when {
            showFocused && danger -> Color.Transparent
            showFocused -> Color.Transparent
            else -> KinoComposeTokens.BorderSubtle
        }
        Box(
            modifier = modifier
                .clip(shape)
                .background(bg)
                .border(
                    width = 1.dp,
                    color = borderColor,
                    shape = shape,
                )
                .then(
                    if (deterministicFocus == null) {
                        Modifier
                            .onFocusChanged {
                                val now = it.isFocused || it.hasFocus
                                if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                                focused = now
                            }
                            .tvConfirmKey(onClick = onClickWithSound)
                    } else {
                        Modifier
                    },
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClickWithSound,
                )
                .padding(horizontal = 18.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = fg,
                    fontSize = 13.5.sp,
                    fontWeight = if (showFocused) FontWeight.Bold else FontWeight.Medium,
                ),
            )
        }
    }

    @Composable
    internal fun ModalListRow(
        title: String,
        subtitle: String,
        modifier: Modifier = Modifier,
        selected: Boolean = false,
        forceFocusedVisual: Boolean = false,
        deterministicFocus: Boolean? = null,
        onFocused: (() -> Unit)? = null,
        onClick: () -> Unit,
    ) {
        val soundHost = LocalContext.current as? KinoAppHost
        val onClickWithSound: () -> Unit = {
            TvFocusSound.onConfirmKey(soundHost)
            onClick()
        }
        var focused by remember { mutableStateOf(false) }
        val showFocused = deterministicFocus ?: (focused || forceFocusedVisual)
        val shape = RoundedCornerShape(14.dp)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(
                    when {
                        showFocused -> KinoComposeTokens.SurfacePearlBright
                        selected -> KinoComposeTokens.SurfaceChipSubtle
                        else -> KinoComposeTokens.FocusRimWhite.copy(alpha = 0.04f)
                    },
                )
                .border(
                    width = if (showFocused) 1.5.dp else if (selected) 1.dp else 0.dp,
                    color = if (showFocused) KinoComposeTokens.FocusRimWhite else if (selected) KinoComposeTokens.BorderSubtle else Color.Transparent,
                    shape = shape,
                )
                .then(
                    if (deterministicFocus == null) {
                        Modifier
                            .onFocusChanged {
                                val now = it.isFocused || it.hasFocus
                                if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                                focused = now
                                if (now) onFocused?.invoke()
                            }
                            .tvConfirmKey(onClick = onClickWithSound)
                    } else {
                        Modifier
                    },
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClickWithSound,
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (showFocused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.FocusFillPearl),
                )
            }
            val cleanTitle = title.trimStart('●', '•', '✓', ' ')
            Column(modifier = Modifier.weight(1f)) {
                BasicText(
                    text = cleanTitle.ifEmpty { title },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = if (showFocused) KinoComposeTokens.ObsidianDeep else KinoComposeTokens.SurfacePearlBright.copy(alpha = 0.91f),
                        fontSize = 14.5.sp,
                        fontWeight = if (showFocused || selected) FontWeight.Bold else FontWeight.Medium,
                    ),
                )
                if (subtitle.isNotBlank()) {
                    BasicText(
                        text = subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = if (showFocused) Color(0xFF334155) else KinoComposeTokens.TextSlateSecondary,
                            fontSize = 12.sp,
                        ),
                    )
                }
            }
        }
    }
}
