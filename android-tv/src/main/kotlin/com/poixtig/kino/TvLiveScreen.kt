// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.widget.EditText
import android.widget.LinearLayout
import com.poixtig.kino.compose.KinoComposeLiveActions
import com.poixtig.kino.compose.KinoComposeLiveBridge
import com.poixtig.kino.live.KinoLiveReturnFocusSupport

/**
 * Jetpack Compose Live TV screen controller.
 *
 * Manages live playlist sources, group filtering, search, channel ordering, favorites, and
 * playback return-focus restoration, synchronizing view state into [KinoComposeLiveBridge].
 */
internal class TvLiveScreen(private val a: MainActivity) {
    internal class ReturnFocusState(
        sourceUrl: String?,
        groupName: String?,
        channelOrderKey: String?,
        channelName: String?,
        channelId: String?,
        firstStreamUrl: String?,
    ) {
        @JvmField val sourceUrl: String = sourceUrl?.trim() ?: ""
        @JvmField val groupName: String = groupName?.trim() ?: ""
        @JvmField val channelOrderKey: String = channelOrderKey?.trim() ?: ""
        @JvmField val channelName: String = channelName?.trim() ?: ""
        @JvmField val channelId: String = channelId?.trim() ?: ""
        @JvmField val firstStreamUrl: String = firstStreamUrl?.trim() ?: ""
    }

    internal class ReturnFocusMatch(
        @JvmField val groupIndex: Int,
        groupName: String?,
        @JvmField val channelIndex: Int,
        channelOrderKey: String?,
    ) {
        @JvmField val groupName: String = groupName ?: ""
        @JvmField val channelOrderKey: String = channelOrderKey ?: ""
    }

    private var searchContext: TvSearchContext? = null
    private var sources: List<LiveCatalog.Source> = emptyList()
    private var activeSourceIdx = 0
    private var rawCatalog: LiveCatalog.Catalog? = null
    private var displayGroups: List<LiveCatalog.Group> = emptyList()
    private var activeGroupIdx = 0
    private var activeGroupName = ""
    private var activePage = 0
    private var searchQuery = ""
    private var loadSerial = 0
    private var headerStatus = ""
    private var reorderMode = false
    private var reorderChannelKey = ""
    private var pendingReturnFocus: ReturnFocusState? = null
    private var pendingFocusChannelKey = ""

    private val composeBridge =
        KinoComposeLiveBridge(
            activity = a,
            actions = KinoComposeLiveActions(
                onSelectSource = { idx -> switchSource(idx) },
                onSelectGroup = { idx ->
                    if (idx in displayGroups.indices) {
                        activeGroupIdx = idx
                        activeGroupName = displayGroups[idx].name ?: ""
                        activePage = 0
                        pushComposeState(loading = false)
                    }
                },
                onPlayChannel = { channel, _ ->
                    launchChannel(
                        source = sources.getOrNull(activeSourceIdx),
                        group = displayGroups.getOrNull(activeGroupIdx),
                        channel = channel,
                        orderKey = "",
                    )
                },
                onSearch = { openSearchDialogOrClear() },
                onRefresh = { fetchActiveSource(forceRefresh = true) },
                onManageGroups = { openGroupVisibilityDialog() },
                onBack = { a.onBackPressed() },
            ),
        )

    fun show() {
        a.renderPage("", "")
        searchContext = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        sources = LiveController.sourcesFor(a)
        pendingReturnFocus = lastReturnFocus
        a.scroll?.let { a.root?.removeView(it) }

        if (sources.isEmpty()) {
            headerStatus = "未配置直播源"
            composeBridge.mountIfTv()
            pushComposeState(loading = false)
            return
        }

        val lastSourceUrl = a.prefs?.getString(Prefs.LIVE_LAST_SOURCE_URL, "") ?: ""
        activeSourceIdx = LivePreferences.resolveInitialSourceIndex(sources, lastSourceUrl)
        composeBridge.mountIfTv()
        fetchActiveSource(forceRefresh = false)
    }

    private fun pushComposeState(loading: Boolean) {
        composeBridge.update(
            sources = sources,
            activeSourceIdx = activeSourceIdx,
            groups = displayGroups,
            activeGroupIdx = activeGroupIdx,
            loading = loading,
            statusText = headerStatus,
        )
    }

    private fun resetGroupSelection() {
        activeGroupIdx = 0
        activeGroupName = ""
        activePage = 0
        reorderMode = false
        reorderChannelKey = ""
    }

    private fun switchSource(index: Int) {
        if (index == activeSourceIdx) return
        activeSourceIdx = index
        searchQuery = ""
        rawCatalog = null
        fetchActiveSource(forceRefresh = false)
    }

    private fun fetchActiveSource(forceRefresh: Boolean) {
        if (sources.isEmpty()) return
        activeSourceIdx = activeSourceIdx.coerceIn(0, sources.size - 1)
        val source = sources[activeSourceIdx]
        if (a.prefs != null && source.url != null) {
            a.prefs.edit().putString(Prefs.LIVE_LAST_SOURCE_URL, source.selectionKey()).apply()
        }

        val serial = ++loadSerial
        headerStatus = if (forceRefresh) "正在刷新 ${source.name}…" else "正在加载 ${source.name}…"

        if (!forceRefresh) {
            val cached = LiveController.peekCachedCatalog(a, source)
            if (cached != null) {
                applyLoadedCatalog(source, cached)
                return
            }
        }

        pushComposeState(loading = true)
        val gen = a.generation
        val ctx = searchContext
        a.submitPage {
            try {
                val loaded = LiveController.loadCatalog(a, source, forceRefresh)
                a.ui.post {
                    if (serial != loadSerial ||
                        gen != a.generation ||
                        a.isFinishing ||
                        a.isDestroyed ||
                        ctx == null ||
                        !ctx.matches(a.config, a.privateMode, a.engineEpoch)
                    ) {
                        return@post
                    }
                    applyLoadedCatalog(source, loaded)
                    if (forceRefresh) {
                        a.toast("已刷新 ${loaded.channelCount()} 个直播频道")
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    if (serial != loadSerial || gen != a.generation || a.isFinishing || a.isDestroyed) return@post
                    headerStatus = "加载失败：${a.message(err)}"
                    pushComposeState(loading = false)
                    a.notice("读取直播源失败：${a.message(err)}")
                }
            }
        }
    }

    private fun applyLoadedCatalog(source: LiveCatalog.Source, catalog: LiveCatalog.Catalog) {
        rawCatalog = catalog
        val session = LivePreferences.openSession(a, source, catalog)
        session.epgGuide = LiveController.peekCachedGuide(a, source)
        a.liveSession = session
        resetGroupSelection()
        rebuildGroups()
    }

    private fun refreshHeaderStatus() {
        val catalog = rawCatalog ?: return
        val source = sources.getOrNull(activeSourceIdx)
        val hiddenCount = LivePreferences.loadBlockedGroups(a).size
        val sourceTitle = source?.name ?: "直播源"
        headerStatus =
            when {
                reorderMode -> "↕ 排台模式：上下键移动 · 确认完成 · 菜单置顶/重置"
                searchQuery.isNotEmpty() -> {
                    val count = displayGroups.firstOrNull()?.channels?.size ?: 0
                    "搜索「$searchQuery」· $count 频道"
                }
                else ->
                    "$sourceTitle · ${catalog.channelCount()} 频道" +
                        if (hiddenCount > 0) "（隐藏 $hiddenCount 类）" else ""
            }
        pushComposeState(loading = false)
    }

    private fun rebuildGroups() {
        val catalog = rawCatalog ?: return
        val favs = LivePreferences.loadFavorites(a)
        val blocked = LivePreferences.loadBlockedGroups(a)
        val orders = LivePreferences.loadGroupOrders(a)
        displayGroups = LivePreferences.buildDisplayGroups(catalog, favs, blocked, searchQuery, orders)

        a.liveSession?.let { session ->
            if (session.catalog === catalog) {
                session.refresh(favs, blocked, orders)
            }
        }

        val pending = pendingReturnFocus
        if (pending != null && searchQuery.isEmpty() && displayGroups.isNotEmpty()) {
            val activeUrl = sources.getOrNull(activeSourceIdx)?.url?.trim() ?: ""
            val sourceMatches =
                pending.sourceUrl.isEmpty() || activeUrl.isEmpty() || activeUrl == pending.sourceUrl
            if (sourceMatches) {
                resolveReturnFocus(displayGroups, pending)?.let { match ->
                    activeGroupIdx = match.groupIndex
                    activeGroupName = match.groupName
                    activePage = match.channelIndex / PAGE_SIZE
                    pendingFocusChannelKey = match.channelOrderKey
                }
            }
            pendingReturnFocus = null
        }

        val prevGroupName = activeGroupName
        activeGroupIdx = resolveActiveGroupIndex(displayGroups, activeGroupName, activeGroupIdx)
        activeGroupName = displayGroups.getOrNull(activeGroupIdx)?.name ?: ""

        if (reorderMode &&
            !KinoLiveScreenStateAndEpgSupport.isReorderStillValid(
                displayGroups,
                activeGroupIdx,
                activeGroupName,
                prevGroupName,
                reorderChannelKey,
            )
        ) {
            reorderMode = false
            reorderChannelKey = ""
        }

        if (pendingFocusChannelKey.isNotEmpty() && displayGroups.isNotEmpty()) {
            val page =
                KinoLiveScreenStateAndEpgSupport.findPageForChannelKey(
                    displayGroups[activeGroupIdx].channels,
                    pendingFocusChannelKey,
                    PAGE_SIZE,
                )
            if (page >= 0) activePage = page
        }

        refreshHeaderStatus()
    }

    private fun launchChannel(
        source: LiveCatalog.Source?,
        group: LiveCatalog.Group?,
        channel: LiveCatalog.Channel?,
        orderKey: String,
    ) {
        val ctx = searchContext
        if (ctx == null || !ctx.matches(a.config, a.privateMode, a.engineEpoch)) {
            a.notice("来源已更改，请重新打开直播。")
            return
        }
        if (channel == null || channel.streams.isEmpty()) {
            a.notice("此频道没有可播放的线路。")
            return
        }
        rememberReturnFocus(
            source?.url ?: "",
            group?.name ?: activeGroupName,
            orderKey,
            channel,
        )
        val catalog = rawCatalog
        if (source != null && catalog != null) {
            LiveController.playFromCatalog(a, source, catalog, channel, channel.streams[0], ctx)
        }
    }

    private fun openSearchDialogOrClear() {
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            resetGroupSelection()
            rebuildGroups()
            return
        }

        val box = a.vertical().apply {
            setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(4f))
        }
        box.addView(
            a.text("支持按频道名或当前节目名称检索（可点击右侧二维码图标手机扫码输入）：", 13f, MainActivity.MUTED),
        )
        a.gap(box, 10)

        val input = EditText(a).apply {
            setSingleLine(true)
            hint = "例如：CCTV / 卫视 / 4K / 体育"
            setTextColor(TvDesignTokens.TEXT_PRIMARY)
            setHintTextColor(TvDesignTokens.TEXT_TERTIARY)
            textSize = 14.5f
            setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
            background = TvSurface.rounded(
                TvDesignTokens.SURFACE_GLASS_HIGH,
                a.dp(12f).toFloat(),
                TvDesignTokens.STROKE_HAIRLINE,
                a.dp(1f),
            )
            setOnFocusChangeListener { _, focused ->
                background = TvSurface.rounded(
                    TvDesignTokens.SURFACE_GLASS_HIGH,
                    a.dp(12f).toFloat(),
                    if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                    a.dp(if (focused) 2f else 1f),
                )
            }
        }
        val wrapped = TvQrInputHelper.wrap(a, input, "搜索直播频道") ?: input
        box.addView(wrapped, LinearLayout.LayoutParams(-1, -2))

        AppDialog.Builder(a)
            .setTitle("搜索直播频道")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索") { _, _ ->
                searchQuery = input.text?.toString()?.trim() ?: ""
                resetGroupSelection()
                rebuildGroups()
            }
            .show()
    }

    private fun openGroupVisibilityDialog() {
        val catalog = rawCatalog
        if (catalog == null || catalog.groups.isEmpty()) {
            a.toast("当前直播源暂无可管理的分组")
            return
        }
        val blocked = LivePreferences.loadBlockedGroups(a)
        val labels = Array(catalog.groups.size) { idx ->
            val group = catalog.groups[idx]
            val isHidden = blocked.contains(group.name)
            val prefix = if (isHidden) "" else "●  "
            val suffix = if (isHidden) "  ·  已隐藏" else ""
            "$prefix${group.name}  (${group.channels.size})$suffix"
        }
        val dialogBuilder =
            AppDialog.Builder(a)
                .setTitle("频道分组显示管理（点击切换显示/隐藏）")
                .setItems(labels) { _, which ->
                    val name = catalog.groups[which].name
                    val hidden = LivePreferences.toggleBlockedGroup(a, name)
                    a.toast(if (hidden) "已隐藏分组：$name" else "已恢复显示：$name")
                    resetGroupSelection()
                    rebuildGroups()
                }
                .setNegativeButton("完成", null)

        if (blocked.isNotEmpty()) {
            dialogBuilder.setNeutralButton("全部恢复显示") { _, _ ->
                LivePreferences.clearBlockedGroups(a)
                a.toast("已恢复全部直播分组")
                resetGroupSelection()
                rebuildGroups()
            }
        }
        dialogBuilder.show()
    }

    companion object {
        private const val PAGE_SIZE = 48

        @Volatile
        private var lastReturnFocus: ReturnFocusState? = null

        @JvmStatic
        fun resolveActiveGroupIndex(
            groups: List<LiveCatalog.Group>?,
            preferredGroupName: String?,
            fallbackIdx: Int,
        ): Int =
            KinoLiveScreenStateAndEpgSupport.resolveActiveGroupIndex(
                groups,
                preferredGroupName,
                fallbackIdx,
            )

        @JvmStatic
        fun clearReturnFocus() {
            lastReturnFocus = null
        }

        @JvmStatic
        fun peekReturnFocus(): ReturnFocusState? = lastReturnFocus

        @JvmStatic
        fun rememberReturnFocus(
            sourceUrl: String?,
            groupName: String?,
            orderKey: String?,
            channel: LiveCatalog.Channel?,
        ) {
            if (channel == null) return
            val firstUrl = channel.streams?.firstOrNull()?.url ?: ""
            lastReturnFocus =
                ReturnFocusState(
                    sourceUrl = sourceUrl,
                    groupName = groupName,
                    channelOrderKey = orderKey,
                    channelName = channel.name,
                    channelId = channel.id,
                    firstStreamUrl = firstUrl,
                )
        }

        @JvmStatic
        fun rememberLiveChannel(
            source: LiveCatalog.Source?,
            session: LiveSession?,
            channel: LiveCatalog.Channel?,
        ) {
            if (channel == null) return
            val srcUrl = source?.url?.trim() ?: ""
            val prev = lastReturnFocus
            val preferredGroup =
                if (prev != null && (srcUrl.isEmpty() || srcUrl == prev.sourceUrl)) {
                    prev.groupName
                } else {
                    ""
                }
            val pair =
                KinoLiveReturnFocusSupport.findChannelGroupAndOrderKey(
                    session?.groups,
                    preferredGroup,
                    channel,
                )
            rememberReturnFocus(srcUrl, pair[0], pair[1], channel)
        }

        @JvmStatic
        fun resolveReturnFocus(
            displayGroups: List<LiveCatalog.Group>?,
            state: ReturnFocusState?,
        ): ReturnFocusMatch? =
            KinoLiveReturnFocusSupport.resolveReturnFocus(displayGroups, state)
    }
}
