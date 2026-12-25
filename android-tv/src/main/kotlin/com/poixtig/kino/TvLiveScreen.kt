// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.text.InputType
import android.widget.EditText
import java.util.ArrayList
import java.util.Locale

/**
 * Single-track Jetpack Compose Android TV Live TV controller.
 * Manages live sources, EPG, favorites, blocked groups, and channel playback,
 * pushing state directly to [com.poixtig.kino.compose.KinoComposeLiveBridge].
 */
internal class TvLiveScreen(private val a: MainActivity) {
    private var context: TvSearchContext? = null
    private var sources: List<LiveCatalog.Source> = ArrayList()
    private var activeSourceIdx = 0
    private var rawCatalog: LiveCatalog? = null
    private var displayGroups: List<LiveCatalog.Group> = ArrayList()
    private var activeGroupIdx = 0
    private var activeGroupName = ""
    private var activePage = 0
    private var searchQuery = ""
    private var loadSerial = 0
    private var headerStatusText = ""
    private var reorderMode = false
    private var reorderChannelKey = ""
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

    private var pendingReturnFocus: ReturnFocusState? = null
    private var pendingFocusChannelKey = ""

    private val composeBridge: com.poixtig.kino.compose.KinoComposeLiveBridge =
        com.poixtig.kino.compose.KinoComposeLiveBridge(
            activity = a,
            actions = com.poixtig.kino.compose.KinoComposeLiveActions(
                onSelectSource = { idx -> selectFeed(idx) },
                onSelectGroup = { idx ->
                    if (idx in displayGroups.indices) {
                        activeGroupIdx = idx
                        activeGroupName = displayGroups[idx].name ?: ""
                        activePage = 0
                        syncCompose(false)
                    }
                },
                onPlayChannel = { ch, _ ->
                    val src = sources.getOrNull(activeSourceIdx)
                    val grp = displayGroups.getOrNull(activeGroupIdx)
                    playChannelImmediate(src, grp, ch, "")
                },
                onSearch = { onSearchActionClicked() },
                onRefresh = { loadActiveSource(true) },
                onManageGroups = { showGroupManagerDialog() },
                onBack = { a.onBackPressed() },
            ),
        )

    private fun syncCompose(loading: Boolean = false) {
        composeBridge.update(
            sources = sources,
            activeSourceIdx = activeSourceIdx,
            groups = displayGroups,
            activeGroupIdx = activeGroupIdx,
            loading = loading,
            statusText = headerStatusText,
        )
    }

    fun show() {
        a.renderPage("", "")
        context = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        sources = LiveController.sourcesFor(a)
        pendingReturnFocus = lastReturnFocus
        a.scroll?.let { a.root?.removeView(it) }

        if (sources.isEmpty()) {
            headerStatusText = "未配置直播源"
            composeBridge.mountIfTv()
            syncCompose(false)
            return
        }

        val lastUrl = a.prefs?.getString(Prefs.LIVE_LAST_SOURCE_URL, "") ?: ""
        activeSourceIdx = LivePreferences.resolveInitialSourceIndex(sources, lastUrl)
        composeBridge.mountIfTv()
        syncCompose(true)
        loadActiveSource(false)
    }

    private fun onSearchActionClicked() {
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            rebuildDisplay()
            return
        }
        val input = EditText(a).apply {
            hint = "输入频道名，如 CCTV / 卫视 / 电影"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        AppDialog.Builder(a)
            .setTitle("搜索直播频道")
            .setView(input)
            .setPositiveButton("搜索") { _, _ ->
                searchQuery = input.text?.toString()?.trim() ?: ""
                rebuildDisplay()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun loadActiveSource(forceRefresh: Boolean) {
        if (sources.isEmpty()) return
        activeSourceIdx = activeSourceIdx.coerceIn(0, sources.size - 1)
        val source = sources[activeSourceIdx]
        if (a.prefs != null && source.url != null) {
            a.prefs.edit().putString(Prefs.LIVE_LAST_SOURCE_URL, source.selectionKey()).apply()
        }
        val serial = ++loadSerial
        headerStatusText =
            if (forceRefresh) "正在刷新 ${source.name}…" else "正在加载 ${source.name}…"

        if (!forceRefresh) {
            val cached = LiveController.peekCachedCatalog(a, source)
            if (cached != null) {
                rawCatalog = cached
                val session = LivePreferences.openSession(a, source, cached)
                session.epgGuide = LiveController.peekCachedGuide(a, source)
                a.liveSession = session
                activeGroupIdx = 0
                activeGroupName = ""
                activePage = 0
                reorderMode = false
                reorderChannelKey = ""
                rebuildDisplay()
                return
            }
        }

        syncCompose(true)
        val ticket = a.generation
        val ctx = context
        a.submitPage {
            try {
                val loaded = LiveController.loadCatalog(a, source, forceRefresh)
                a.ui.post {
                    if (serial != loadSerial ||
                        ticket != a.generation ||
                        a.isFinishing ||
                        ctx == null ||
                        !ctx.matches(a.config, a.privateMode, a.engineEpoch)
                    ) {
                        return@post
                    }
                    rawCatalog = loaded
                    val session = LivePreferences.openSession(a, source, loaded)
                    session.epgGuide = LiveController.peekCachedGuide(a, source)
                    a.liveSession = session
                    activeGroupIdx = 0
                    activeGroupName = ""
                    activePage = 0
                    reorderMode = false
                    reorderChannelKey = ""
                    rebuildDisplay()
                    if (forceRefresh) {
                        a.toast("已刷新 ${loaded.channelCount()} 个直播频道")
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    if (serial != loadSerial || ticket != a.generation || a.isFinishing) {
                        return@post
                    }
                    headerStatusText = "加载失败：${a.message(err)}"
                    syncCompose(false)
                    a.notice("读取直播源失败：${a.message(err)}")
                }
            }
        }
    }

    private fun updateHeaderStatus() {
        val cat = rawCatalog ?: return
        val source = if (activeSourceIdx in sources.indices) sources[activeSourceIdx] else null
        val hiddenCount = LivePreferences.loadBlockedGroups(a).size
        val srcName = source?.name ?: "直播源"
        headerStatusText =
            when {
                reorderMode -> "↕ 排台模式：上下键移动 · 确认完成 · 菜单置顶/重置"
                searchQuery.isNotEmpty() -> {
                    val count = if (displayGroups.isEmpty()) 0 else displayGroups[0].channels.size
                    "搜索「$searchQuery」· $count 频道"
                }
                else ->
                    "$srcName · ${cat.channelCount()} 频道" +
                        if (hiddenCount > 0) "（隐藏 $hiddenCount 类）" else ""
            }
        syncCompose(false)
    }

    private fun rebuildDisplay() {
        val cat = rawCatalog ?: return
        val favs = LivePreferences.loadFavorites(a)
        val blocked = LivePreferences.loadBlockedGroups(a)
        val orders = LivePreferences.loadGroupOrders(a)
        displayGroups =
            LivePreferences.buildDisplayGroups(cat, favs, blocked, searchQuery, orders)

        a.liveSession?.let { session ->
            if (session.catalog === cat) {
                session.refresh(favs, blocked, orders)
            }
        }

        val pending = pendingReturnFocus
        if (pending != null && searchQuery.isEmpty() && displayGroups.isNotEmpty()) {
            val activeSrcUrl =
                if (activeSourceIdx in sources.indices) {
                    sources[activeSourceIdx]?.url?.trim() ?: ""
                } else {
                    ""
                }
            val srcMatches =
                pending.sourceUrl.isEmpty() ||
                    activeSrcUrl.isEmpty() ||
                    activeSrcUrl == pending.sourceUrl
            if (srcMatches) {
                val match = resolveReturnFocus(displayGroups, pending)
                if (match != null) {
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
        activeGroupName = if (displayGroups.isEmpty()) "" else displayGroups[activeGroupIdx].name ?: ""

        if (reorderMode &&
            !KinoLiveScreenStateAndEpgSupport.isReorderStillValid(
                displayGroups,
                activeGroupIdx,
                activeGroupName,
                prevGroupName,
                reorderChannelKey
            )
        ) {
            reorderMode = false
            reorderChannelKey = ""
        }

        if (pendingFocusChannelKey.isNotEmpty() && displayGroups.isNotEmpty()) {
            val foundPage =
                KinoLiveScreenStateAndEpgSupport.findPageForChannelKey(
                    displayGroups[activeGroupIdx].channels,
                    pendingFocusChannelKey,
                    PAGE_SIZE
                )
            if (foundPage >= 0) activePage = foundPage
        }

        updateHeaderStatus()
            syncCompose(false)
    }

    private fun playChannelImmediate(
        source: LiveCatalog.Source?,
        group: LiveCatalog.Group?,
        channel: LiveCatalog.Channel?,
        orderKey: String
    ) {
        val ctx = context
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
            channel
        )
        val cat = rawCatalog
        if (source != null && cat != null) {
            LiveController.playFromCatalog(a, source, cat, channel, channel.streams[0], ctx)
        }
    }

    private fun toggleFavoriteForInspected() {
        val ch = inspectedChannel
        if (ch == null) {
            a.toast("请先选择一个频道")
            return
        }
        val nowFav = LivePreferences.toggleFavorite(a, ch)
        a.toast(if (nowFav) "★ 已收藏：${ch.name}" else "已取消收藏：${ch.name}")
        pendingFocusChannelKey = inspectedChannelOrderKey
        rebuildDisplay()
    }

    private fun toggleReorderModeFromCurrent() {
        if (activeGroupIdx !in displayGroups.indices) return
        val curGroup = displayGroups[activeGroupIdx]
        if (LivePreferences.SEARCH_GROUP_NAME == curGroup.name || curGroup.channels.isEmpty()) {
            a.toast("当前分组暂不支持排台")
            return
        }
        if (reorderMode) {
            reorderMode = false
            reorderChannelKey = ""
            pendingFocusChannelKey = inspectedChannelOrderKey
            rebuildDisplay()
            return
        }
        var targetKey = inspectedChannelOrderKey
        if (targetKey.isEmpty()) {
            targetKey = LivePreferences.channelOrderKeyAt(curGroup.channels, 0)
        }
        reorderMode = true
        reorderChannelKey = targetKey
        pendingFocusChannelKey = targetKey
        a.toast("已进入排台模式：按上下键移动频道，确认键完成")
        rebuildDisplay()
    }

    private fun openQrOrderForActiveGroup() {
        if (activeGroupIdx !in displayGroups.indices) return
        val curGroup = displayGroups[activeGroupIdx]
        if (LivePreferences.SEARCH_GROUP_NAME == curGroup.name || curGroup.channels.isEmpty()) {
            a.toast("搜索结果不支持扫码排台")
            return
        }
        TvLiveChannelDrawer.showOrderQrDialog(
            a,
            curGroup.name,
            curGroup.channels,
            TvLiveChannelDrawer.defaultGroupChannels(a, rawCatalog, curGroup.name)
        ) { rebuildDisplay() }
    }

    private fun showChannelContextMenu(
        source: LiveCatalog.Source,
        group: LiveCatalog.Group?,
        channel: LiveCatalog.Channel?,
        channelIdx: Int,
        orderKey: String
    ) {
        if (channel == null) return
        val fav = LivePreferences.isFavorite(LivePreferences.loadFavorites(a), channel)
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        items.add(if (fav) "取消收藏此频道" else "★ 收藏到置顶「收藏频道」")
        actions.add {
            val nowFav = LivePreferences.toggleFavorite(a, channel)
            a.toast(if (nowFav) "已收藏频道：${channel.name}" else "已取消收藏：${channel.name}")
            pendingFocusChannelKey = orderKey
            rebuildDisplay()
        }
        if (channel.streams.size > 1) {
            items.add("选择播放线路（共 ${channel.streams.size} 条）")
            actions.add { showStreamPickerDialog(source, channel) }
        }
        val curGroupName = group?.name ?: ""
        val canOrder =
            group != null &&
                curGroupName.isNotEmpty() &&
                LivePreferences.SEARCH_GROUP_NAME != curGroupName
        if (canOrder && group != null) {
            items.add(if (reorderMode) "完成频道排台" else "↕ 调整频道顺序（遥控器上下键）")
            actions.add {
                reorderMode = !reorderMode
                reorderChannelKey = if (reorderMode) orderKey else ""
                pendingFocusChannelKey = orderKey
                rebuildDisplay()
            }
            items.add("⬆ 置顶此频道")
            actions.add {
                LivePreferences.reorderChannel(
                    a,
                    curGroupName,
                    group.channels,
                    channelIdx,
                    LivePreferences.ORDER_TOP
                )
                pendingFocusChannelKey = orderKey
                rebuildDisplay()
            }
            items.add("⬇ 置底此频道")
            actions.add {
                LivePreferences.reorderChannel(
                    a,
                    curGroupName,
                    group.channels,
                    channelIdx,
                    LivePreferences.ORDER_BOTTOM
                )
                pendingFocusChannelKey = orderKey
                rebuildDisplay()
            }
            items.add("手机扫码拖动排台")
            actions.add {
                TvLiveChannelDrawer.showOrderQrDialog(
                    a,
                    curGroupName,
                    group.channels,
                    TvLiveChannelDrawer.defaultGroupChannels(a, rawCatalog, curGroupName)
                ) { rebuildDisplay() }
            }
            items.add("↺ 恢复本组默认排序")
            actions.add {
                LivePreferences.reorderChannel(
                    a,
                    curGroupName,
                    group.channels,
                    channelIdx,
                    LivePreferences.ORDER_RESET
                )
                reorderMode = false
                reorderChannelKey = ""
                pendingFocusChannelKey = orderKey
                a.toast("已恢复「$curGroupName」默认排序")
                rebuildDisplay()
            }
        }
        val canHideGroup =
            curGroupName.isNotEmpty() &&
                LivePreferences.FAVORITES_GROUP_NAME != curGroupName &&
                LivePreferences.SEARCH_GROUP_NAME != curGroupName
        if (canHideGroup) {
            items.add("隐藏当前分组「$curGroupName」")
            actions.add { confirmHideGroup(curGroupName) }
        }
        AppDialog.Builder(a)
            .setTitle(channel.name)
            .setItems(items.toTypedArray()) { _, which ->
                if (which in actions.indices) {
                    actions[which]()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showStreamPickerDialog(
        source: LiveCatalog.Source,
        channel: LiveCatalog.Channel
    ) {
        val labels = LiveController.streamLabelsFor(a, channel)
        AppDialog.Builder(a)
            .setTitle("${channel.name} · 选择线路")
            .setItems(labels) { _, index ->
                val cat = rawCatalog
                val ctx = context
                if (source != null && cat != null && ctx != null) {
                    LiveController.playFromCatalog(
                        a,
                        source,
                        cat,
                        channel,
                        channel.streams[index],
                        ctx
                    )
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }


    private fun selectFeed(index: Int) {
        if (index == activeSourceIdx) return
        activeSourceIdx = index
        searchQuery = ""
        rawCatalog = null
        loadActiveSource(false)
    }

    private fun onSearchActionClicked() {
        if (searchQuery.isNotEmpty()) {
            searchQuery = ""
            activeGroupIdx = 0
            activeGroupName = ""
            activePage = 0
            reorderMode = false
            reorderChannelKey = ""
            rebuildDisplay()
            return
        }
        val box = a.vertical()
        box.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(4f))
        val tip = a.text("支持按频道名或当前节目名称检索（可点击右侧二维码图标手机扫码输入）：", 13f, MainActivity.MUTED)
        box.addView(tip)
        a.gap(box, 10)
        val input = EditText(a)
        input.setSingleLine(true)
        input.hint = "例如：CCTV / 卫视 / 4K / 体育"
        input.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        input.setHintTextColor(TvDesignTokens.TEXT_TERTIARY)
        input.textSize = 14.5f
        input.setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
        input.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(12f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        input.setOnFocusChangeListener { _, focused ->
            input.background = TvSurface.rounded(
                TvDesignTokens.SURFACE_GLASS_HIGH,
                a.dp(12f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                a.dp(if (focused) 2f else 1f),
            )
        }
        val wrapped = TvQrInputHelper.wrap(a, input, "搜索直播频道") ?: input
        box.addView(wrapped, LinearLayout.LayoutParams(-1, -2))
        AppDialog.Builder(a)
            .setTitle("搜索直播频道")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索") { _, _ ->
                searchQuery = input.text?.toString()?.trim() ?: ""
                activeGroupIdx = 0
                activeGroupName = ""
                activePage = 0
                reorderMode = false
                reorderChannelKey = ""
                rebuildDisplay()
            }
            .show()
    }

    private fun confirmHideGroup(groupName: String) {
        AppDialog.Builder(a)
            .setTitle("隐藏分组「$groupName」？")
            .setMessage("隐藏后该分类下的频道将不再显示，可随时点击顶部「分组管理」恢复显示。")
            .setNegativeButton("取消", null)
            .setPositiveButton("隐藏分组") { _, _ ->
                LivePreferences.toggleBlockedGroup(a, groupName)
                a.toast("已隐藏分组：$groupName")
                activeGroupIdx = 0
                activeGroupName = ""
                activePage = 0
                reorderMode = false
                reorderChannelKey = ""
                rebuildDisplay()
            }
            .show()
    }

    private fun showGroupManagerDialog() {
        val cat = rawCatalog
        if (cat == null || cat.groups.isEmpty()) {
            a.toast("当前直播源暂无可管理的分组")
            return
        }
        val blocked = LivePreferences.loadBlockedGroups(a)
        val labels =
            Array(cat.groups.size) { i ->
                val g = cat.groups[i]
                val isBlocked = blocked.contains(g.name)
                "${if (isBlocked) "✕ [已隐藏]  " else "✓  "}${g.name}  (${g.channels.size})"
            }
        val b =
            AppDialog.Builder(a)
                .setTitle("频道分组显示管理（点击切换显示/隐藏）")
                .setItems(labels) { _, which ->
                    val gName = cat.groups[which].name
                    val nowHidden = LivePreferences.toggleBlockedGroup(a, gName)
                    a.toast(if (nowHidden) "已隐藏分组：$gName" else "已恢复显示：$gName")
                    activeGroupIdx = 0
                    activeGroupName = ""
                    activePage = 0
                    reorderMode = false
                    reorderChannelKey = ""
                    rebuildDisplay()
                }
                .setNegativeButton("完成", null)
        if (blocked.isNotEmpty()) {
            b.setNeutralButton("全部恢复显示") { _, _ ->
                LivePreferences.clearBlockedGroups(a)
                a.toast("已恢复全部直播分组")
                activeGroupIdx = 0
                activeGroupName = ""
                activePage = 0
                reorderMode = false
                reorderChannelKey = ""
                rebuildDisplay()
            }
        }
        b.show()
    }


    companion object {
        private const val PAGE_SIZE = 48
        private val ARC_SCALES = floatArrayOf(0.48f, 0.82f)

        @Volatile
        private var lastReturnFocus: ReturnFocusState? = null

        @JvmStatic
        fun resolveActiveGroupIndex(
            groups: List<LiveCatalog.Group>?,
            preferredGroupName: String?,
            fallbackIdx: Int
        ): Int =
            KinoLiveScreenStateAndEpgSupport.resolveActiveGroupIndex(
                groups,
                preferredGroupName,
                fallbackIdx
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
            channel: LiveCatalog.Channel?
        ) {
            if (channel == null) return
            val streamUrl =
                if (channel.streams != null &&
                    channel.streams.isNotEmpty() &&
                    channel.streams[0] != null
                ) {
                    channel.streams[0].url
                } else {
                    ""
                }
            lastReturnFocus =
                ReturnFocusState(
                    sourceUrl,
                    groupName,
                    orderKey,
                    channel.name,
                    channel.id,
                    streamUrl
                )
        }

        @JvmStatic
        fun rememberLiveChannel(
            source: LiveCatalog.Source?,
            session: LiveSession?,
            channel: LiveCatalog.Channel?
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
                    channel
                )
            rememberReturnFocus(srcUrl, pair[0], pair[1], channel)
        }

        @JvmStatic
        fun resolveReturnFocus(
            displayGroups: List<LiveCatalog.Group>?,
            state: ReturnFocusState?
        ): ReturnFocusMatch? =
            KinoLiveReturnFocusSupport.resolveReturnFocus(displayGroups, state)

        private fun truncateLabel(text: String?, max: Int): String =
            KinoLiveScreenStateAndEpgSupport.truncateLabel(text, max)
    }
}
