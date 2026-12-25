// Copyright (C) 2026 Poixtig
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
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
import com.poixtig.kino.DandanplayProvider
import com.poixtig.kino.DanmuProvider
import com.poixtig.kino.KinoOnlineSubtitleClient
import com.poixtig.kino.MainActivity
import com.poixtig.kino.PlayerBubble
import com.poixtig.kino.Prefs
import com.poixtig.kino.SubtitleOverlayView
import com.poixtig.kino.SubtitlePreferenceStore
import com.poixtig.kino.TvDanmuSearchDialog
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvOnlineSubtitleDialog
import com.poixtig.kino.TvPlayerToolbarOrder
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.TvSeriesScraper
import com.poixtig.kino.VideoFilters
import com.poixtig.kino.core.KinoCoroutines
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Pure Jetpack Compose TV Playback Tool Modals covering:
 * - Online Subtitle Search ([TvOnlineSubtitleDialog])
 * - Subtitle Style Drawer ([com.poixtig.kino.KinoPlaybackSubtitleStyleDrawer])
 * - Multi-Dimension Video Filter ([com.poixtig.kino.VideoFilterDialog])
 * - Danmu Search & Bind ([TvDanmuSearchDialog])
 * - Playback Toolbar Order ([com.poixtig.kino.TvToolbarOrderDialog])
 * - First-Play Remote Guide ([com.poixtig.kino.TvFirstPlayGuideOverlay])
 */
internal object KinoComposePlaybackToolModals {

    private fun createOverlayDialog(
        a: MainActivity,
        content: @Composable (dismiss: () -> Unit) -> Unit,
    ): Dialog {
        val dlg = TvRemoteDialog(a)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val composeView = KinoComposeHostBridge.createComposeView(a) {
            content {
                if (dlg.isShowing) dlg.dismiss()
            }
        }
        composeView.isFocusable = false
        composeView.isFocusableInTouchMode = false
        composeView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        composeView.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        )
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
        dlg.show()
        return dlg
    }

    fun showOnlineSubtitle(
        a: MainActivity,
        initialQuery: String,
        quickQueries: List<String>?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long,
        currentSaved: SubtitlePreferenceStore.ExternalBinding?,
        callback: TvOnlineSubtitleDialog.Callback?,
    ) {
        if (a.isFinishing || a.isDestroyed) return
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
        a: MainActivity,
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
        var status by remember { mutableStateOf("正在检索在线字幕…") }
        var loading by remember { mutableStateOf(false) }
        var downloading by remember { mutableStateOf(false) }
        val results = remember { mutableStateListOf<KinoOnlineSubtitleClient.Result>() }
        val scope = rememberCoroutineScope()
        var searchJob by remember { mutableStateOf<Job?>(null) }
        val searchBtnFocus = remember { FocusRequester() }

        fun runSearch(targetQuery: String) {
            val q = targetQuery.trim()
            if (q.isEmpty() && imdbId.isNullOrBlank()) {
                status = "请输入片名后再搜索"
                return
            }
            searchJob?.cancel()
            loading = true
            status = "正在并发检索「$q」…"
            searchJob = scope.launch {
                val found = try {
                    KinoCoroutines.onIo {
                        KinoOnlineSubtitleClient.search(q, imdbId, season, episode, videoDurationMs)
                    }
                } catch (_: Throwable) {
                    emptyList()
                }
                loading = false
                results.clear()
                results.addAll(found)
                status = if (found.isEmpty()) {
                    "未找到匹配字幕，可精简片名重试"
                } else {
                    "找到 ${found.size} 条字幕，点击直接下载挂载"
                }
            }
        }

        LaunchedEffect(Unit) {
            delay(40L)
            try {
                searchBtnFocus.requestFocus()
            } catch (_: Throwable) {
            }
            runSearch(query)
        }

        val filtered = remember(results.size, activeLang) {
            if (activeLang == KinoOnlineSubtitleClient.LANG_ALL) {
                results.toList()
            } else {
                results.filter { it.langBucket == activeLang }
            }
        }

        ModalBackdrop(onDismiss = onDismiss) {
            Column(
                modifier = Modifier
                    .widthIn(min = 680.dp, max = 880.dp)
                    .fillMaxHeight(0.84f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xF2121722))
                    .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        BasicText(
                            text = "在线字幕搜索",
                            style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                        )
                        BasicText(
                            text = status,
                            style = TextStyle(color = Color(0xFFA7B3C8), fontSize = 12.5.sp),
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
                        onSubmit = { if (!loading) runSearch(query) },
                        modifier = Modifier.weight(1f),
                    )
                    ModalPillButton(
                        text = if (loading) "搜索中…" else "搜索",
                        primary = true,
                        modifier = Modifier.focusRequester(searchBtnFocus),
                        onClick = { if (!loading) runSearch(query) },
                    )
                }

                if (quickQueries.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(quickQueries.take(6)) { qq ->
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

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val langs = listOf(
                        KinoOnlineSubtitleClient.LANG_ALL to "全部语言",
                        KinoOnlineSubtitleClient.LANG_BILINGUAL to "中英双语",
                        KinoOnlineSubtitleClient.LANG_CHS to "简体中文",
                        KinoOnlineSubtitleClient.LANG_CHT to "繁体中文",
                        KinoOnlineSubtitleClient.LANG_ENG to "英文",
                    )
                    items(langs) { (code, label) ->
                        ModalPillButton(
                            text = label,
                            selected = activeLang == code,
                            onClick = { activeLang = code },
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(filtered) { _, item ->
                        ModalListRow(
                            title = item.title.ifBlank { "未命名字幕" },
                            subtitle = listOfNotNull(
                                item.provider.takeIf { it.isNotBlank() },
                                item.format.uppercase().takeIf { it.isNotBlank() },
                                item.langLabel.takeIf { it.isNotBlank() },
                            ).joinToString(" · "),
                            onClick = {
                                if (downloading) return@ModalListRow
                                downloading = true
                                status = "正在下载并挂载：${item.title}…"
                                scope.launch {
                                    val mounted = try {
                                        KinoCoroutines.onIo {
                                            val subUri = KinoOnlineSubtitleClient.downloadToPersistent(a, item)
                                            val mime = KinoOnlineSubtitleClient.mimeForFormat(item.format)
                                            subUri to mime
                                        }
                                    } catch (_: Throwable) {
                                        null
                                    }
                                    downloading = false
                                    if (mounted != null) {
                                        callback?.onMounted(item, mounted.first, mounted.second, false)
                                        onDismiss()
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

    fun showSubtitleStyleDrawer(
        a: MainActivity,
        selectedIndex: Int,
        onSelect: PlayerBubble.IntAction,
    ) {
        if (a.isFinishing || a.isDestroyed) return
        val labels = SubtitleOverlayView.STYLE_LABELS
        createOverlayDialog(a) { dismiss ->
            var activeIdx by remember { mutableIntStateOf(selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))) }
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    firstFocus.requestFocus()
                } catch (_: Throwable) {
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x66080A10))
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                            dismiss()
                            true
                        } else {
                            false
                        }
                    }
                    .clickable(onClick = dismiss),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Column(
                    modifier = Modifier
                        .width(420.dp)
                        .fillMaxHeight()
                        .background(Color(0xEE111622))
                        .border(1.dp, Color(0x24FFFFFF))
                        .padding(horizontal = 24.dp, vertical = 28.dp)
                        .clickable(enabled = false, onClick = {}),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicText(
                        text = "字幕外观与样式 · 思源黑体",
                        style = TextStyle(color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold),
                    )
                    BasicText(
                        text = "上下移动实时预览，按确认键完成选择",
                        style = TextStyle(color = Color(0xFFA2AEC4), fontSize = 13.sp),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(labels.toList()) { idx, label ->
                            ModalListRow(
                                title = label,
                                subtitle = if (idx == activeIdx) "当前已选" else "",
                                selected = idx == activeIdx,
                                modifier = if (idx == activeIdx) Modifier.focusRequester(firstFocus) else Modifier,
                                onFocused = {
                                    if (activeIdx != idx) {
                                        activeIdx = idx
                                        onSelect.accept(idx)
                                    }
                                },
                                onClick = {
                                    activeIdx = idx
                                    onSelect.accept(idx)
                                    dismiss()
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    fun showVideoFilter(
        a: MainActivity,
        definitions: List<VideoFilters.Definition>,
        selections: MutableMap<String, String>,
        changed: Runnable?,
    ) {
        if (a.isFinishing || a.isDestroyed) return
        createOverlayDialog(a) { dismiss ->
            var revision by remember { mutableIntStateOf(0) }
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    firstFocus.requestFocus()
                } catch (_: Throwable) {
                }
            }
            ModalBackdrop(onDismiss = dismiss) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 660.dp, max = 880.dp)
                        .fillMaxHeight(0.78f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xF2121722))
                        .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(20.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        BasicText(
                            text = "分类筛选",
                            style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ModalPillButton(
                                text = "清除全部",
                                onClick = {
                                    selections.clear()
                                    revision++
                                    changed?.run()
                                },
                            )
                            ModalPillButton(
                                text = "完成",
                                primary = true,
                                modifier = Modifier.focusRequester(firstFocus),
                                onClick = dismiss,
                            )
                        }
                    }

                    val activeRev = revision
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        itemsIndexed(definitions) { _, def ->
                            val curVal = remember(activeRev, def.key) { selections[def.key].orEmpty() }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                BasicText(
                                    text = def.label.ifBlank { def.key },
                                    style = TextStyle(color = Color(0xFFB7C3D7), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    def.choices.forEach { choice ->
                                        val isSelected = curVal == choice.value
                                        ModalPillButton(
                                            text = choice.label,
                                            selected = isSelected,
                                            onClick = {
                                                if (choice.value.isEmpty()) {
                                                    selections.remove(def.key)
                                                } else {
                                                    selections[def.key] = choice.value
                                                }
                                                revision++
                                                changed?.run()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun showDanmuSearch(
        a: MainActivity,
        provider: DandanplayProvider,
        rawTitle: String?,
        episodeName: String?,
        callback: TvDanmuSearchDialog.SelectionCallback?,
    ): Dialog? {
        if (a.isFinishing || a.isDestroyed) return null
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
                    } catch (_: Throwable) {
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
                    } catch (_: Throwable) {
                        emptyList()
                    }
                    episodes.clear()
                    episodes.addAll(eps)
                    status = if (eps.isEmpty()) "该作品暂无可用弹幕分集" else "共 ${eps.size} 集，点击立即挂载弹幕"
                }
            }

            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    searchFocus.requestFocus()
                } catch (_: Throwable) {
                }
                if (query.isNotBlank()) doSearch(query)
            }

            ModalBackdrop(onDismiss = dismiss) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 740.dp, max = 940.dp)
                        .fillMaxHeight(0.84f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xF2121722))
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
                                style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                            )
                            BasicText(
                                text = status,
                                style = TextStyle(color = Color(0xFFA7B3C8), fontSize = 12.5.sp),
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
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(animes) { idx, hit ->
                                ModalListRow(
                                    title = hit.animeTitle.ifBlank { "未知作品" },
                                    subtitle = hit.typeDescription.orEmpty(),
                                    selected = idx == selectedAnimeIdx,
                                    onClick = { loadEpisodes(idx, hit) },
                                )
                            }
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(episodes) { _, ep ->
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

    fun showToolbarOrder(
        a: MainActivity,
        live: Boolean,
        onApplied: Runnable?,
        onBackToMore: Runnable?,
    ) {
        if (a.isFinishing || a.isDestroyed) return
        val prefs = a.prefs ?: return
        val modernStyle = prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0
        val orderKey = if (live) Prefs.TV_LIVE_TOOLBAR_ORDER else Prefs.TV_PLAYER_TOOLBAR_ORDER
        val initial = TvPlayerToolbarOrder.resolveOrder(TvPlayerToolbarOrder.saved(prefs, live), modernStyle, live)
        val pool = TvPlayerToolbarOrder.editableKeys(modernStyle, live)

        createOverlayDialog(a) { dismiss ->
            val items = remember { mutableStateListOf<String>().apply { addAll(initial) } }
            val firstFocus = remember { FocusRequester() }

            fun persist() {
                val existing = TvPlayerToolbarOrder.saved(prefs, live)
                val merged = TvPlayerToolbarOrder.mergeEditedOrder(existing, items, modernStyle)
                val edit = prefs.edit()
                if (live && existing.isNotEmpty()) {
                    edit.putString(Prefs.TV_LIVE_TOOLBAR_ORDER, existing)
                }
                edit.putString(orderKey, merged).apply()
                onApplied?.run()
            }

            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    firstFocus.requestFocus()
                } catch (_: Throwable) {
                }
            }

            ModalBackdrop(
                onDismiss = {
                    dismiss()
                    onBackToMore?.run()
                },
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 660.dp, max = 860.dp)
                        .fillMaxHeight(0.82f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xF2121722))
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
                                text = if (live) "直播工具栏排列" else "点播工具栏排列",
                                style = TextStyle(color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold),
                            )
                            BasicText(
                                text = "点击按钮即可上移、下移或增删工具栏项目",
                                style = TextStyle(color = Color(0xFFA7B3C8), fontSize = 12.5.sp),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ModalPillButton(
                                text = "恢复默认",
                                onClick = {
                                    items.clear()
                                    items.addAll(TvPlayerToolbarOrder.resolveOrder("", modernStyle, live))
                                    prefs.edit().putString(orderKey, "").apply()
                                    onApplied?.run()
                                },
                            )
                            ModalPillButton(
                                text = "完成",
                                primary = true,
                                modifier = Modifier.focusRequester(firstFocus),
                                onClick = {
                                    dismiss()
                                    onBackToMore?.run()
                                },
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(items) { idx, key ->
                            val pinned = TvPlayerToolbarOrder.isPinnedKey(key)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0x1AFFFFFF))
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                BasicText(
                                    text = "${idx + 1}. ${TvPlayerToolbarOrder.settingsLabel(key)}",
                                    modifier = Modifier.weight(1f),
                                    style = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium),
                                )
                                if (!pinned && idx > 0) {
                                    ModalPillButton(
                                        text = "上移",
                                        onClick = {
                                            if (TvPlayerToolbarOrder.moveItem(items, idx, -1)) persist()
                                        },
                                    )
                                }
                                if (!pinned && idx < items.size - 1) {
                                    ModalPillButton(
                                        text = "下移",
                                        onClick = {
                                            if (TvPlayerToolbarOrder.moveItem(items, idx, 1)) persist()
                                        },
                                    )
                                }
                                if (!pinned) {
                                    ModalPillButton(
                                        text = "移除",
                                        danger = true,
                                        onClick = {
                                            items.removeAt(idx)
                                            persist()
                                        },
                                    )
                                }
                            }
                        }
                    }

                    val hidden = pool.filter { !items.contains(it) }
                    if (hidden.isNotEmpty()) {
                        BasicText(
                            text = "可添加到工具栏：",
                            style = TextStyle(color = Color(0xFFA7B3C8), fontSize = 12.5.sp),
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(hidden) { addKey ->
                                ModalPillButton(
                                    text = "+ ${TvPlayerToolbarOrder.settingsLabel(addKey)}",
                                    onClick = {
                                        if (items.size < TvPlayerToolbarOrder.MAX_CUSTOM_TOOLBAR_ITEMS) {
                                            val moreIdx = items.indexOf(TvPlayerToolbarOrder.KEY_MORE)
                                            if (moreIdx >= 0) items.add(moreIdx, addKey) else items.add(addKey)
                                            persist()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun showFirstPlayGuide(
        a: MainActivity,
        onDismissed: () -> Unit,
    ) {
        if (a.isFinishing || a.isDestroyed) return
        createOverlayDialog(a) { dismiss ->
            val okFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                delay(40L)
                try {
                    okFocus.requestFocus()
                } catch (_: Throwable) {
                }
            }
            ModalBackdrop(
                onDismiss = {
                    dismiss()
                    onDismissed()
                },
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 560.dp, max = 720.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xF2121722))
                        .border(1.dp, Color(0x30FFFFFF), RoundedCornerShape(22.dp))
                        .padding(28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    BasicText(
                        text = "遥控器播放快捷操作",
                        style = TextStyle(color = Color.White, fontSize = 21.sp, fontWeight = FontWeight.Bold),
                    )
                    val tips = listOf(
                        "左 / 右方向键" to "快退 / 快进，长按加速拖动进度",
                        "上 / 下方向键" to "唤出工具栏、快速切换选集或线路",
                        "确认键（OK）" to "暂停 / 继续播放",
                        "菜单键" to "呼出字幕、音轨、倍速、弹幕与更多设置",
                    )
                    tips.forEach { (k, v) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x16FFFFFF))
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            BasicText(
                                text = k,
                                style = TextStyle(color = Color(0xFFEFF4FF), fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                            )
                            BasicText(
                                text = v,
                                style = TextStyle(color = Color(0xFFAAB6CA), fontSize = 13.5.sp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        ModalPillButton(
                            text = "知道了",
                            primary = true,
                            modifier = Modifier.focusRequester(okFocus),
                            onClick = {
                                dismiss()
                                onDismissed()
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    internal fun ModalBackdrop(
        onDismiss: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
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
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val showFocused = focused || forceFocusedVisual
        val shape = RoundedCornerShape(999.dp)
        val scale by animateFloatAsState(
            targetValue = if (showFocused) 1.015f else 1f,
            animationSpec = spring(dampingRatio = 0.80f, stiffness = 440f),
            label = "modalPillScale",
        )
        val bg = when {
            showFocused && danger -> Color(0xFFD84A4A)
            showFocused -> Color(0xFFF4F6FA)
            primary -> KinoComposeTokens.LiquidGlassButtonPrimary
            selected -> Color(0x33FFFFFF)
            danger -> Color(0x2AD84A4A)
            else -> KinoComposeTokens.LiquidGlassButtonRest
        }
        val fg = when {
            showFocused && danger -> Color.White
            showFocused -> Color(0xFF0C1018)
            danger -> Color(0xFFFFB2B2)
            else -> Color(0xFFF2F5FA)
        }
        Box(
            modifier = modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(bg)
                .border(
                    width = if (showFocused || selected) 1.5.dp else 1.dp,
                    color = if (showFocused) Color.White else if (selected) Color(0x88FFFFFF) else Color(0x38FFFFFF),
                    shape = shape,
                )
                .onFocusChanged { focused = it.isFocused || it.hasFocus }
                .tvConfirmKey(onClick = onClick)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 18.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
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
        onFocused: (() -> Unit)? = null,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val showFocused = focused || forceFocusedVisual
        val shape = RoundedCornerShape(14.dp)
        Row(
            modifier = modifier
                .fillMaxWidth()
                .clip(shape)
                .background(
                    when {
                        showFocused -> Color(0xFFF4F6FA)
                        selected -> Color(0x2EFFFFFF)
                        else -> Color(0x1AFFFFFF)
                    },
                )
                .border(
                    width = if (showFocused) 1.5.dp else 1.dp,
                    color = if (showFocused) Color.White else if (selected) Color(0x55FFFFFF) else Color(0x28FFFFFF),
                    shape = shape,
                )
                .onFocusChanged {
                    val now = it.isFocused || it.hasFocus
                    focused = now
                    if (now) onFocused?.invoke()
                }
                .tvConfirmKey(onClick = onClick)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                BasicText(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = if (showFocused) Color(0xFF0C1018) else Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
                if (subtitle.isNotBlank()) {
                    BasicText(
                        text = subtitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = if (showFocused) Color(0xFF3A4458) else Color(0xFFA0ACC2),
                            fontSize = 12.sp,
                        ),
                    )
                }
            }
        }
    }
}
