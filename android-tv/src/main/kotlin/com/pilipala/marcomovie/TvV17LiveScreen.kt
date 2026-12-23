// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Apple tvOS-inspired split-view Live TV hub. Loads straight into the active/merged source with
 * instant snapshot caching, favorite channels, hidden-group management, QR-assisted channel search,
 * 2-column glass channel cards, live EPG preview inspector, and D-pad/QR channel reordering.
 */
class TvV17LiveScreen(private val a: MainActivity) {

    class ReturnFocusState(
        sourceUrl: String?,
        groupName: String?,
        channelOrderKey: String?,
        channelName: String?,
        channelId: String?,
        firstStreamUrl: String?
    ) {
        @JvmField val sourceUrl: String = sourceUrl?.trim() ?: ""
        @JvmField val groupName: String = groupName?.trim() ?: ""
        @JvmField val channelOrderKey: String = channelOrderKey?.trim() ?: ""
        @JvmField val channelName: String = channelName?.trim() ?: ""
        @JvmField val channelId: String = channelId?.trim() ?: ""
        @JvmField val firstStreamUrl: String = firstStreamUrl?.trim() ?: ""
    }

    class ReturnFocusMatch(
        @JvmField val groupIndex: Int,
        groupName: String?,
        @JvmField val channelIndex: Int,
        channelOrderKey: String?
    ) {
        @JvmField val groupName: String = groupName ?: ""
        @JvmField val channelOrderKey: String = channelOrderKey ?: ""
    }

    private var pendingReturnFocus: ReturnFocusState? = null

    private var sources: List<LiveCatalog.Source> = ArrayList()
    private var activeSourceIdx = 0
    private var rawCatalog: LiveCatalog.Catalog? = null
    private var displayGroups: List<LiveCatalog.Group> = ArrayList()
    private var activeGroupIdx = 0
    private var activeGroupName = ""
    private var activePage = 0
    private var searchQuery = ""
    private var pendingFocusChannelKey = ""
    private var reorderMode = false
    private var reorderChannelKey = ""
    private var context: TvSearchContext? = null
    private var loadSerial = 0

    // Pinned split-view UI slots
    private var headerStatusBadge: TextView? = null
    private var searchPillLabel: TextView? = null
    private var reorderHeaderLabel: TextView? = null
    private var sourceRail: LinearLayout? = null
    private var groupRail: LinearLayout? = null
    private var channelScroll: TvScrollView? = null
    private var channelPane: LinearLayout? = null
    private var inspectorLogoMono: TextView? = null
    private var inspectorLogoImg: ImageView? = null
    private var inspectorFavBadge: TextView? = null
    private var inspectorTitle: TextView? = null
    private var inspectorNowLabel: TextView? = null
    private var inspectorNowTitle: TextView? = null
    private var inspectorProgressTrack: View? = null
    private var inspectorProgressFill: View? = null
    private var inspectorNextLabel: TextView? = null
    private var inspectorNextTitle: TextView? = null
    private var inspectorTagsRow: LinearLayout? = null
    private var inspectorFavBtn: LinearLayout? = null
    private var inspectorFavBtnLabel: TextView? = null
    private var inspectorReorderBtn: LinearLayout? = null
    private var inspectorReorderBtnLabel: TextView? = null
    private var inspectorQrOrderBtn: LinearLayout? = null
    private var firstChannelFocusTarget: View? = null
    private var lastFocusedChannelView: View? = null
    private var activeGroupButton: View? = null
    private var inspectedChannel: LiveCatalog.Channel? = null
    private var inspectedChannelOrderKey = ""
    private val composeBridge: com.pilipala.marcomovie.compose.KinoComposeLiveBridge =
        com.pilipala.marcomovie.compose.KinoComposeLiveBridge(
            activity = a,
            actions = com.pilipala.marcomovie.compose.KinoComposeLiveActions(
                onSelectSource = { idx -> selectFeed(idx) },
                onSelectGroup = { idx ->
                    if (idx in displayGroups.indices) {
                        activeGroupIdx = idx
                        activeGroupName = displayGroups[idx].name ?: ""
                        activePage = 0
                        renderChannelGrid(false)
                        syncCompose()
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
            statusText = headerStatusBadge?.text?.toString().orEmpty(),
        )
    }

    fun show() {
        a.renderPage("", "")
        context = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        sources = LiveController.sourcesFor(a)
        pendingReturnFocus = lastReturnFocus

        a.scroll?.let { a.root!!.removeView(it) }

        val shell = a.vertical()
        shell.tag = "v17-live-shell"
        shell.clipChildren = false
        shell.clipToPadding = false
        shell.setPadding(a.dp(48f), a.dp(24f), a.dp(48f), a.dp(20f))
        a.root!!.addView(shell, FrameLayout.LayoutParams(-1, -1))

        buildHeader(shell)
        a.gap(shell, 16)

        if (sources.isEmpty()) {
            buildEmptyState(shell)
            composeBridge.mountIfTv(shell)
            syncCompose(false)
            return
        }

        val lastUrl = a.prefs?.getString(Prefs.LIVE_LAST_SOURCE_URL, "") ?: ""
        activeSourceIdx = LivePreferences.resolveInitialSourceIndex(sources, lastUrl)
        buildSourceRail(shell)
        buildSplitBody(shell)
        composeBridge.mountIfTv(shell)
        syncCompose(true)
        loadActiveSource(false)
    }

    private fun buildHeader(shell: LinearLayout) {
        val header = a.row()
        header.gravity = Gravity.CENTER_VERTICAL
        header.clipChildren = false
        header.clipToPadding = false

        val title = a.text("电视直播", 30f, TvV17Theme.TEXT)
        title.setTypeface(null, Typeface.BOLD)
        header.addView(title, LinearLayout.LayoutParams(-2, -2))

        val statusBadge = a.text("准备就绪", 12f, TvDesignTokens.TEXT_SECONDARY)
        TvDesignTokens.applyTabularNums(statusBadge)
        statusBadge.setSingleLine(true)
        statusBadge.ellipsize = TextUtils.TruncateAt.END
        statusBadge.maxWidth = a.dp(240f)
        statusBadge.setPadding(a.dp(12f), a.dp(5f), a.dp(12f), a.dp(5f))
        statusBadge.background =
            TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dp(999f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        headerStatusBadge = statusBadge
        val badgeLp = LinearLayout.LayoutParams(-2, -2)
        badgeLp.leftMargin = a.dp(14f)
        header.addView(statusBadge, badgeLp)

        header.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))

        if (sources.isNotEmpty()) {
            val searchBtn = headerActionPill("搜索频道", "v17-live-search") { onSearchActionClicked() }
            searchPillLabel = searchBtn.getChildAt(0) as? TextView
            addHeaderPill(header, searchBtn)

            val reorderBtn =
                headerActionPill("↕ 排台", "v17-live-reorder") { toggleReorderModeFromCurrent() }
            reorderHeaderLabel = reorderBtn.getChildAt(0) as? TextView
            addHeaderPill(header, reorderBtn)

            addHeaderPill(
                header,
                headerActionPill("分组管理", "v17-live-manage-groups") { showGroupManagerDialog() }
            )
            addHeaderPill(
                header,
                headerActionPill("刷新", "v17-live-refresh") { loadActiveSource(true) }
            )
        }
        addHeaderPill(
            header,
            headerActionPill("＋ 导入源", "v17-live-import") {
                SourceController.showLiveImportDialog(a)
            }
        )

        val clock = TvPageSurface.clock(a)
        clock.setTypeface(null, Typeface.BOLD)
        val clkLp = LinearLayout.LayoutParams(-2, -2)
        clkLp.leftMargin = a.dp(14f)
        header.addView(clock, clkLp)

        shell.addView(header, LinearLayout.LayoutParams(-1, -2))
    }

    private fun addHeaderPill(header: LinearLayout, pill: View) {
        val lp = LinearLayout.LayoutParams(-2, a.dp(36f))
        lp.leftMargin = a.dp(8f)
        header.addView(pill, lp)
    }

    private fun headerActionPill(label: String, tag: String, onClick: () -> Unit): LinearLayout {
        val pill = a.row()
        pill.tag = tag
        pill.gravity = Gravity.CENTER
        pill.isFocusable = true
        pill.isFocusableInTouchMode = true
        pill.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(pill, false)
        pill.setPadding(a.dp(14f), 0, a.dp(14f), 0)
        pill.background = TvPageSurface.controls(a, 999, false)

        val tv = a.text(label, 12.5f, 0xebffffff.toInt())
        tv.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        tv.setSingleLine(true)
        tv.includeFontPadding = false
        pill.addView(tv, LinearLayout.LayoutParams(-2, -2))

        a.pressFeedback(pill)
        pill.setOnClickListener { onClick() }
        pill.setOnFocusChangeListener { _, focused ->
            FocusMotion.unclipAncestors(pill)
            tv.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            UiCompat.setElevation(pill, 0f)
            pill.animate()
                .scaleX(if (focused) TvDesignTokens.PILL_FOCUS_SCALE else 1f)
                .scaleY(if (focused) TvDesignTokens.PILL_FOCUS_SCALE else 1f)
                .setDuration(if (a.reduced) 0L else 120L)
                .start()
        }
        return pill
    }

    private fun buildEmptyState(shell: LinearLayout) {
        val centerHost = FrameLayout(a)
        val card = a.vertical()
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.setPadding(a.dp(40f), a.dp(36f), a.dp(40f), a.dp(34f))
        card.background = TvPageSurface.panel(a)
        UiCompat.setElevation(card, 0f)

        val emblem = BroadcastGlyph(a, 0xfff5f5f7.toInt())
        card.addView(emblem, LinearLayout.LayoutParams(a.dp(56f), a.dp(56f)))
        a.gap(card, 16)

        val heading = a.text("尚未添加电视直播源", 22f, TvV17Theme.TEXT)
        heading.setTypeface(null, Typeface.BOLD)
        card.addView(heading)
        a.gap(card, 8)

        val sub =
            a.text(
                "支持导入多份 M3U、TXT (#genre#) 与 JSON 直播源，自动聚合同名频道、支持 IPv6 优选、udpxy 组播转单播与 XMLTV 实时节目单。",
                14f,
                TvV17Theme.MUTED
            )
        sub.gravity = Gravity.CENTER
        sub.setLineSpacing(a.dp(4f).toFloat(), 1f)
        card.addView(sub)
        a.gap(card, 22)

        val importBtn: Button =
            a.navButton("＋ 导入电视直播源", "v17-live-empty-import") {
                SourceController.showLiveImportDialog(a)
            }
        importBtn.setPadding(a.dp(28f), a.dp(12f), a.dp(28f), a.dp(12f))
        card.addView(importBtn, LinearLayout.LayoutParams(-2, -2))

        centerHost.addView(card, FrameLayout.LayoutParams(a.dp(560f), -2, Gravity.CENTER))
        shell.addView(centerHost, LinearLayout.LayoutParams(-1, 0, 1f))
        a.ui.post { importBtn.requestFocus() }
    }

    private fun buildSplitBody(shell: LinearLayout) {
        val columns = a.row()
        columns.gravity = Gravity.TOP
        columns.clipChildren = false
        columns.clipToPadding = false
        shell.addView(columns, LinearLayout.LayoutParams(-1, 0, 1f))

        // Left rail: Channel Groups
        val groupScroll = TvScrollView(a)
        groupScroll.isVerticalScrollBarEnabled = false
        groupScroll.clipChildren = false
        groupScroll.clipToPadding = false
        UiCompat.setDefaultFocusHighlightEnabled(groupScroll, false)
        val rail = a.vertical()
        rail.tag = "v17-live-group-rail"
        rail.clipChildren = false
        rail.clipToPadding = false
        rail.setPadding(a.dp(2f), a.dp(4f), a.dp(6f), a.dp(18f))
        groupRail = rail
        groupScroll.addView(rail, FrameLayout.LayoutParams(-1, -2))
        val leftLp = LinearLayout.LayoutParams(a.dp(206f), -1)
        leftLp.rightMargin = a.dp(20f)
        columns.addView(groupScroll, leftLp)

        // Center stage: 2-column Glass Channel Grid
        val chScroll = TvScrollView(a)
        chScroll.isVerticalScrollBarEnabled = false
        chScroll.clipChildren = false
        chScroll.clipToPadding = false
        UiCompat.setDefaultFocusHighlightEnabled(chScroll, false)
        channelScroll = chScroll
        val pane = a.vertical()
        pane.tag = "v17-live-channel-pane"
        pane.clipChildren = false
        pane.clipToPadding = false
        pane.setPadding(a.dp(4f), a.dp(4f), a.dp(8f), a.dp(24f))
        channelPane = pane
        chScroll.addView(pane, FrameLayout.LayoutParams(-1, -2))
        val centerLp = LinearLayout.LayoutParams(0, -1, 1f)
        centerLp.rightMargin = a.dp(20f)
        columns.addView(chScroll, centerLp)

        // Right floating Inspector Preview Card
        val inspector = buildInspectorCard()
        columns.addView(inspector, LinearLayout.LayoutParams(a.dp(266f), -2))
    }

    private fun buildInspectorCard(): LinearLayout {
        val card = a.vertical()
        card.tag = "v17-live-inspector"
        card.setPadding(a.dp(20f), a.dp(20f), a.dp(20f), a.dp(18f))
        card.background = TvPageSurface.panel(a)
        UiCompat.setElevation(card, 0f)

        val topRow = a.row()
        topRow.gravity = Gravity.CENTER_VERTICAL

        val logoSlot = FrameLayout(a)
        logoSlot.background =
            TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_MID, a.dp(14f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        val logoMono = a.text("TV", 18f, 0xffe8e8eb.toInt())
        logoMono.setTypeface(null, Typeface.BOLD)
        logoMono.gravity = Gravity.CENTER
        inspectorLogoMono = logoMono
        logoSlot.addView(logoMono, FrameLayout.LayoutParams(-1, -1))
        val logoImg = ImageView(a)
        logoImg.scaleType = ImageView.ScaleType.FIT_CENTER
        logoImg.setPadding(a.dp(6f), a.dp(6f), a.dp(6f), a.dp(6f))
        inspectorLogoImg = logoImg
        logoSlot.addView(logoImg, FrameLayout.LayoutParams(-1, -1))
        val logoLp = LinearLayout.LayoutParams(a.dp(56f), a.dp(56f))
        logoLp.rightMargin = a.dp(12f)
        topRow.addView(logoSlot, logoLp)

        val titleCol = a.vertical()
        val pillRow = a.row()
        pillRow.gravity = Gravity.CENTER_VERTICAL
        val liveDot = a.text("● LIVE", 10.5f, TvDesignTokens.TEXT_PRIMARY)
        liveDot.setTypeface(null, Typeface.BOLD)
        liveDot.setPadding(a.dp(8f), a.dp(2f), a.dp(8f), a.dp(2f))
        liveDot.background =
            TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(999f).toFloat(), TvDesignTokens.STROKE_SPECULAR, a.dp(1f))
        pillRow.addView(liveDot)

        val favBadge = a.text("★ 已收藏", 10.5f, TvDesignTokens.TEXT_PRIMARY)
        favBadge.setTypeface(null, Typeface.BOLD)
        favBadge.setPadding(a.dp(8f), a.dp(2f), a.dp(8f), a.dp(2f))
        favBadge.background =
            TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(999f).toFloat(), TvDesignTokens.STROKE_STRONG, a.dp(1f))
        val favLp = LinearLayout.LayoutParams(-2, -2)
        favLp.leftMargin = a.dp(6f)
        favBadge.visibility = View.GONE
        inspectorFavBadge = favBadge
        pillRow.addView(favBadge, favLp)
        titleCol.addView(pillRow)

        val inspTitle = a.text("选择频道开始观看", 18f, TvV17Theme.TEXT)
        inspTitle.setTypeface(null, Typeface.BOLD)
        inspTitle.maxLines = 2
        inspTitle.ellipsize = TextUtils.TruncateAt.END
        inspTitle.setPadding(0, a.dp(6f), 0, 0)
        inspectorTitle = inspTitle
        titleCol.addView(inspTitle)
        topRow.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(topRow, LinearLayout.LayoutParams(-1, -2))

        val divider = View(a)
        divider.setBackgroundColor(0x1effffff)
        val divLp = LinearLayout.LayoutParams(-1, maxOf(1, a.dp(1f)))
        divLp.topMargin = a.dp(14f)
        divLp.bottomMargin = a.dp(14f)
        card.addView(divider, divLp)

        val nowLabel = a.text("正在播出", 11.5f, 0xfff5f5f7.toInt())
        nowLabel.setTypeface(null, Typeface.BOLD)
        inspectorNowLabel = nowLabel
        card.addView(nowLabel)

        val nowTitle = a.text("暂无实时节目单", 14.5f, TvV17Theme.TEXT)
        nowTitle.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        nowTitle.maxLines = 2
        nowTitle.ellipsize = TextUtils.TruncateAt.END
        nowTitle.setPadding(0, a.dp(4f), 0, a.dp(8f))
        inspectorNowTitle = nowTitle
        card.addView(nowTitle)

        val progressBar = FrameLayout(a)
        inspectorProgressTrack = progressBar
        progressBar.background = TvV17Surface.rounded(0x24ffffff, a.dp(999f).toFloat(), 0, 0)
        val progressFill = View(a)
        progressFill.background =
            TvV17Surface.rounded(0xfff5f5f7.toInt(), a.dp(999f).toFloat(), 0, 0)
        inspectorProgressFill = progressFill
        progressBar.addView(progressFill, FrameLayout.LayoutParams(0, -1))
        progressBar.visibility = View.GONE
        val pbLp = LinearLayout.LayoutParams(-1, a.dp(4f))
        pbLp.bottomMargin = a.dp(12f)
        card.addView(progressBar, pbLp)

        val nextLabel = a.text("即将播出", 11.5f, TvV17Theme.MUTED)
        nextLabel.visibility = View.GONE
        inspectorNextLabel = nextLabel
        card.addView(nextLabel)

        val nextTitle = a.text("", 13f, 0xd4eeeef1.toInt())
        nextTitle.maxLines = 2
        nextTitle.ellipsize = TextUtils.TruncateAt.END
        nextTitle.setPadding(0, a.dp(3f), 0, a.dp(12f))
        nextTitle.visibility = View.GONE
        inspectorNextTitle = nextTitle
        card.addView(nextTitle)

        val tagsRow = a.vertical()
        inspectorTagsRow = tagsRow
        card.addView(tagsRow, LinearLayout.LayoutParams(-1, -2))

        val actionRow = a.row()
        actionRow.gravity = Gravity.CENTER_VERTICAL
        actionRow.clipChildren = false
        actionRow.clipToPadding = false
        val actRowLp = LinearLayout.LayoutParams(-1, -2)
        actRowLp.topMargin = a.dp(12f)

        val favBtn =
            buildInspectorActionPill("★ 收藏", "v17-live-inspector-fav") {
                toggleFavoriteForInspected()
            }
        inspectorFavBtn = favBtn
        inspectorFavBtnLabel = favBtn.getChildAt(0) as? TextView
        val favBtnLp = LinearLayout.LayoutParams(0, a.dp(32f), 1f)
        favBtnLp.rightMargin = a.dp(6f)
        actionRow.addView(favBtn, favBtnLp)

        val reorderBtn =
            buildInspectorActionPill("↕ 排台", "v17-live-inspector-reorder") {
                toggleReorderModeFromCurrent()
            }
        inspectorReorderBtn = reorderBtn
        inspectorReorderBtnLabel = reorderBtn.getChildAt(0) as? TextView
        val reBtnLp = LinearLayout.LayoutParams(0, a.dp(32f), 1f)
        actionRow.addView(reorderBtn, reBtnLp)
        card.addView(actionRow, actRowLp)

        val qrOrderBtn =
            buildInspectorActionPill("手机扫码排台", "v17-live-inspector-qr-order") {
                openQrOrderForActiveGroup()
            }
        inspectorQrOrderBtn = qrOrderBtn
        val qrOrderLp = LinearLayout.LayoutParams(-1, a.dp(32f))
        qrOrderLp.topMargin = a.dp(6f)
        card.addView(qrOrderBtn, qrOrderLp)

        val divider2 = View(a)
        divider2.setBackgroundColor(0x1affffff)
        val div2Lp = LinearLayout.LayoutParams(-1, maxOf(1, a.dp(1f)))
        div2Lp.topMargin = a.dp(12f)
        div2Lp.bottomMargin = a.dp(8f)
        card.addView(divider2, div2Lp)

        val legend = a.text("确认 播台 · 菜单 收藏/排台/置顶", 11.5f, 0x99eeeef1.toInt())
        legend.setLineSpacing(a.dp(3f).toFloat(), 1f)
        card.addView(legend)
        return card
    }

    private fun buildInspectorActionPill(
        label: String,
        tag: String,
        onClick: () -> Unit
    ): LinearLayout {
        val pill = a.row()
        pill.tag = tag
        pill.id = View.generateViewId()
        pill.gravity = Gravity.CENTER
        pill.isFocusable = true
        pill.isFocusableInTouchMode = true
        pill.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(pill, false)
        pill.setPadding(a.dp(8f), 0, a.dp(8f), 0)
        pill.background = TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dp(10f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))

        val tv = a.text(label, 11.5f, TvDesignTokens.TEXT_PRIMARY)
        tv.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        tv.setSingleLine(true)
        tv.includeFontPadding = false
        pill.addView(tv, LinearLayout.LayoutParams(-2, -2))

        a.pressFeedback(pill)
        pill.setOnClickListener { onClick() }
        pill.setOnFocusChangeListener { _, focused ->
            FocusMotion.unclipAncestors(pill)
            TvV17Surface.applyRounded(
                pill,
                if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW,
                a.dp(10f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                a.dp(if (focused) 2f else 1f)
            )
            tv.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            UiCompat.setElevation(pill, 0f)
        }
        pill.setOnKeyListener { v, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                event.action == KeyEvent.ACTION_DOWN &&
                (v === inspectorFavBtn || v === inspectorQrOrderBtn)
            ) {
                val target = lastFocusedChannelView ?: firstChannelFocusTarget
                if (target != null && target.isShown) {
                    target.requestFocus()
                    return@setOnKeyListener true
                }
            }
            false
        }
        return pill
    }

    private fun loadActiveSource(forceRefresh: Boolean) {
        if (sources.isEmpty()) return
        activeSourceIdx = activeSourceIdx.coerceIn(0, sources.size - 1)
        val source = sources[activeSourceIdx]
        if (a.prefs != null && source.url != null) {
            a.prefs.edit().putString(Prefs.LIVE_LAST_SOURCE_URL, source.selectionKey()).apply()
        }
        val serial = ++loadSerial
        sourceRail?.let { rail ->
            for (i in 0 until rail.childCount) {
                val chip = rail.getChildAt(i)
                chip.isSelected = source.owner.contentEquals(chip.contentDescription)
            }
        }
        headerStatusBadge?.text =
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

        groupRail?.removeAllViews()
        val pane = channelPane ?: return
        pane.removeAllViews()
        val loadingMsg = a.text("正在读取频道列表与节目单…", 15f, TvV17Theme.TEXT_SECONDARY)
        loadingMsg.setPadding(a.dp(12f), a.dp(16f), a.dp(12f), a.dp(10f))
        pane.addView(loadingMsg)
        for (sk in 0 until 6) {
            val skCard = a.vertical()
            skCard.background =
                TvV17Surface.restPill(a.dp(TvV17Theme.RADIUS_CARD_DP.toFloat()).toFloat())
            skCard.setPadding(a.dp(14f), a.dp(12f), a.dp(14f), a.dp(12f))
            skCard.alpha = maxOf(0.32f, 0.78f - sk * 0.08f)
            val titleBar = View(a)
            titleBar.background = TvV17Surface.rounded(0x28ececef, a.dp(4f).toFloat(), 0, 0)
            skCard.addView(
                titleBar,
                LinearLayout.LayoutParams(a.dp(if (sk % 2 == 0) 156f else 124f), a.dp(13f))
            )
            val subBar = View(a)
            subBar.background = TvV17Surface.rounded(0x18ececef, a.dp(4f).toFloat(), 0, 0)
            val slp = LinearLayout.LayoutParams(a.dp(if (sk % 2 == 0) 220f else 188f), a.dp(10f))
            slp.topMargin = a.dp(8f)
            skCard.addView(subBar, slp)
            val clp = LinearLayout.LayoutParams(-1, -2)
            clp.bottomMargin = a.dp(8f)
            pane.addView(skCard, clp)
        }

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
                    headerStatusBadge?.text = "加载失败"
                    val chPane = channelPane ?: return@post
                    chPane.removeAllViews()
                    val errCard = a.vertical()
                    errCard.setPadding(a.dp(24f), a.dp(22f), a.dp(24f), a.dp(22f))
                    errCard.background = glassSurface(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, 18f, TvDesignTokens.STROKE_SPECULAR)
                    val msg = a.text("读取直播源失败：${a.message(err)}", 15f, TvDesignTokens.TEXT_PRIMARY)
                    errCard.addView(msg)
                    a.gap(errCard, 14)
                    val retry =
                        a.navButton("重新加载", "v17-live-retry") { loadActiveSource(true) }
                    errCard.addView(retry, LinearLayout.LayoutParams(-2, -2))
                    chPane.addView(errCard, LinearLayout.LayoutParams(-1, -2))
                    a.ui.post { retry.requestFocus() }
                }
            }
        }
    }

    private fun updateHeaderStatus() {
        syncCompose(false)
        val cat = rawCatalog ?: return
        val badge = headerStatusBadge ?: return
        val source =
            if (activeSourceIdx in sources.indices) sources[activeSourceIdx] else null
        val hiddenCount = LivePreferences.loadBlockedGroups(a).size
        val srcName = source?.name ?: "直播源"
        val status =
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
        badge.text = status
        searchPillLabel?.text = if (searchQuery.isEmpty()) "搜索频道" else "清除搜索 ×"
        reorderHeaderLabel?.text = if (reorderMode) "完成排台 ✓" else "↕ 排台"
        inspectorReorderBtnLabel?.text = if (reorderMode) "完成排台" else "↕ 排台"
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
        renderGroupRail()
        renderChannelGrid(true)
            syncCompose(false)
    }

    private fun renderGroupRail() {
        val rail = groupRail ?: return
        rail.removeAllViews()
        activeGroupButton = null
        if (displayGroups.isEmpty()) {
            val empty = a.text("无可用分组", 13f, TvV17Theme.MUTED)
            empty.setPadding(a.dp(12f), a.dp(16f), a.dp(12f), a.dp(12f))
            rail.addView(empty)
            return
        }
        for (i in displayGroups.indices) {
            val gIdx = i
            val group = displayGroups[i]
            val isFavGroup = LivePreferences.FAVORITES_GROUP_NAME == group.name
            val pill = a.row()
            pill.tag = "v17-live-group:$i"
            pill.gravity = Gravity.CENTER_VERTICAL
            pill.isFocusable = true
            pill.isFocusableInTouchMode = true
            pill.isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(pill, false)
            pill.setPadding(a.dp(14f), a.dp(11f), a.dp(12f), a.dp(11f))

            val dot = View(a)
            val dotLp = LinearLayout.LayoutParams(a.dp(6f), a.dp(6f))
            dotLp.rightMargin = a.dp(9f)
            pill.addView(dot, dotLp)

            val label = a.text(group.name, 14f, TvV17Theme.TEXT)
            label.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            label.setSingleLine(true)
            label.ellipsize = TextUtils.TruncateAt.END
            pill.addView(label, LinearLayout.LayoutParams(0, -2, 1f))

            val count = a.text(group.channels.size.toString(), 11.5f, TvV17Theme.MUTED)
            count.setPadding(a.dp(6f), 0, 0, 0)
            pill.addView(count, LinearLayout.LayoutParams(-2, -2))

            val selected = gIdx == activeGroupIdx
            if (selected) activeGroupButton = pill
            styleGroupPill(pill, dot, label, count, selected, false, isFavGroup)

            pill.setOnClickListener {
                if (activeGroupIdx != gIdx) {
                    activeGroupIdx = gIdx
                    activeGroupName = group.name ?: "" ?: ""
                    activePage = 0
                    reorderMode = false
                    reorderChannelKey = ""
                    updateHeaderStatus()
                    refreshGroupRailHighlights()
                    renderChannelGrid(false)
                }
                firstChannelFocusTarget?.requestFocus()
            }
            val canHide = !isFavGroup && LivePreferences.SEARCH_GROUP_NAME != group.name
            val hideAction: (() -> Unit)? = if (canHide) ({ confirmHideGroup(group.name ?: "") }) else null
            val menuRelease = if (canHide) TvMenuAction.Release() else null
            pill.setOnFocusChangeListener { _, focused ->
                if (!focused) menuRelease?.reset()
                FocusMotion.unclipAncestors(pill)
                if (focused && activeGroupIdx != gIdx) {
                    activeGroupIdx = gIdx
                    activeGroupName = group.name ?: ""
                    activePage = 0
                    reorderMode = false
                    reorderChannelKey = ""
                    activeGroupButton = pill
                    updateHeaderStatus()
                    refreshGroupRailHighlights()
                    renderChannelGrid(false)
                } else {
                    styleGroupPill(
                        pill,
                        dot,
                        label,
                        count,
                        gIdx == activeGroupIdx,
                        focused,
                        isFavGroup
                    )
                }
            }
            pill.setOnKeyListener { v, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    firstChannelFocusTarget != null
                ) {
                    menuRelease?.reset()
                    firstChannelFocusTarget?.requestFocus()
                    return@setOnKeyListener true
                }
                if (canHide && keyCode == KeyEvent.KEYCODE_MENU) {
                    if (!v.hasFocus() || !v.isShown) {
                        menuRelease?.reset()
                        return@setOnKeyListener true
                    }
                    if (menuRelease != null &&
                        menuRelease.key(
                            event.action,
                            event.repeatCount,
                            event.downTime,
                            event.isCanceled
                        )
                    ) {
                        hideAction?.invoke()
                    }
                    return@setOnKeyListener true
                }
                menuRelease?.reset()
                false
            }
            if (canHide && hideAction != null) {
                pill.setOnLongClickListener {
                    hideAction()
                    true
                }
            }
            val lp = LinearLayout.LayoutParams(-1, a.dp(44f))
            lp.bottomMargin = a.dp(6f)
            rail.addView(pill, lp)
        }
    }

    private fun refreshGroupRailHighlights() {
        val rail = groupRail ?: return
        val limit = minOf(rail.childCount, displayGroups.size)
        for (i in 0 until limit) {
            val pill = rail.getChildAt(i) as? LinearLayout ?: continue
            if (pill.childCount < 3) continue
            val dot = pill.getChildAt(0)
            val label = pill.getChildAt(1) as? TextView ?: continue
            val count = pill.getChildAt(2) as? TextView ?: continue
            val isFav = LivePreferences.FAVORITES_GROUP_NAME == displayGroups[i].name
            val selected = i == activeGroupIdx
            if (selected) activeGroupButton = pill
            styleGroupPill(pill, dot, label, count, selected, pill.hasFocus(), isFav)
        }
    }

    private fun styleGroupPill(
        pill: LinearLayout,
        dot: View,
        label: TextView,
        count: TextView,
        selected: Boolean,
        focused: Boolean,
        isFavGroup: Boolean
    ) {
        val bgColor = if (focused) TvDesignTokens.FOCUS_FILL_PEARL else if (selected) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
        val border = if (focused) TvDesignTokens.FOCUS_RIM_WHITE else if (selected) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE
        pill.background = TvV17Surface.rounded(bgColor, a.dp(13f).toFloat(), border, a.dp(if (focused) 2f else 1f))
        TvDesignTokens.applyTabularNums(count)
        label.setTextColor(
            when {
                focused -> TvDesignTokens.TEXT_ON_FOCUS
                selected || isFavGroup -> TvDesignTokens.TEXT_PRIMARY
                else -> TvDesignTokens.TEXT_SECONDARY
            }
        )
        count.setTextColor(
            when {
                focused -> 0xaa0b0c10.toInt()
                selected -> TvDesignTokens.TEXT_PRIMARY
                else -> TvDesignTokens.TEXT_TERTIARY
            }
        )
        val dotColor =
            when {
                focused -> TvDesignTokens.TEXT_ON_FOCUS
                selected || isFavGroup -> TvDesignTokens.FOCUS_FILL_PEARL
                else -> Color.TRANSPARENT
            }
        dot.background = TvV17Surface.rounded(dotColor, a.dp(999f).toFloat(), 0, 0)
        UiCompat.setElevation(pill, 0f)
        pill.animate()
            .scaleX(if (focused) TvDesignTokens.PILL_FOCUS_SCALE else 1f)
            .scaleY(if (focused) TvDesignTokens.PILL_FOCUS_SCALE else 1f)
            .setDuration(if (a.reduced) 0L else 110L)
            .start()
    }

    private fun renderChannelGrid(moveInitialFocus: Boolean) {
        val pane = channelPane ?: return
        pane.removeAllViews()
        firstChannelFocusTarget = null
        lastFocusedChannelView = null
        var pendingFocusTarget: View? = null
        channelScroll?.scrollTo(0, 0)

        if (displayGroups.isEmpty()) {
            val empty = a.text("所有分组均已隐藏，点击顶部「分组管理」可恢复。", 15f, TvV17Theme.MUTED)
            empty.setPadding(a.dp(12f), a.dp(24f), a.dp(12f), a.dp(12f))
            pane.addView(empty)
            updateInspector(null, "")
            return
        }
        val group = displayGroups[activeGroupIdx]
        if (group.channels.isEmpty()) {
            val empty =
                a.text(
                    if (searchQuery.isEmpty()) "此分组暂无频道。" else "没有找到匹配「$searchQuery」的频道。",
                    15f,
                    TvV17Theme.MUTED
                )
            empty.setPadding(a.dp(12f), a.dp(24f), a.dp(12f), a.dp(12f))
            pane.addView(empty)
            updateInspector(null, "")
            return
        }

        val maxPage = (group.channels.size - 1) / PAGE_SIZE
        activePage = activePage.coerceIn(0, maxPage)
        val start = activePage * PAGE_SIZE
        val end = minOf(group.channels.size, start + PAGE_SIZE)
        val favs = LivePreferences.loadFavorites(a)
        val source = sources[activeSourceIdx]
        val orderKeys = LivePreferences.assignGroupChannelKeys(group.channels)

        var currentRow: LinearLayout? = null
        for (i in start until end) {
            val localIdx = i - start
            if (localIdx % 2 == 0) {
                val row = a.row()
                row.clipChildren = false
                row.clipToPadding = false
                val rlp = LinearLayout.LayoutParams(-1, -2)
                rlp.bottomMargin = a.dp(10f)
                pane.addView(row, rlp)
                currentRow = row
            }
            val ch = group.channels[i]
            val orderKey = if (i < orderKeys.size) orderKeys[i] else ""
            val isFav = LivePreferences.isFavorite(favs, ch)
            val isLeftCol = localIdx % 2 == 0
            val isRightEdge = !isLeftCol || i == end - 1
            val card =
                buildChannelCard(source, group, ch, i, orderKey, isFav, isLeftCol, isRightEdge)
            if (firstChannelFocusTarget == null) firstChannelFocusTarget = card
            if (pendingFocusChannelKey.isNotEmpty() && pendingFocusChannelKey == orderKey) {
                pendingFocusTarget = card
            }
            val clp = LinearLayout.LayoutParams(0, a.dp(76f), 1f)
            if (isLeftCol) clp.rightMargin = a.dp(10f)
            currentRow?.addView(card, clp)
        }
        if ((end - start) % 2 == 1) {
            currentRow?.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        }

        if (maxPage > 0) {
            val pager = a.row()
            pager.gravity = Gravity.CENTER_VERTICAL
            pager.setPadding(0, a.dp(6f), 0, a.dp(6f))
            if (activePage > 0) {
                val prev =
                    a.navButton("← 上一页", "v17-live-prev") {
                        activePage--
                        renderChannelGrid(true)
                    }
                val plp = LinearLayout.LayoutParams(-2, -2)
                plp.rightMargin = a.dp(10f)
                pager.addView(prev, plp)
            }
            val pageInfo =
                a.text("第 ${activePage + 1} / ${maxPage + 1} 页", 12.5f, TvV17Theme.MUTED)
            val ilp = LinearLayout.LayoutParams(-2, -2)
            ilp.rightMargin = a.dp(10f)
            pager.addView(pageInfo, ilp)
            if (activePage < maxPage) {
                val next =
                    a.navButton("下一页 →", "v17-live-next") {
                        activePage++
                        renderChannelGrid(true)
                    }
                pager.addView(next, LinearLayout.LayoutParams(-2, -2))
            }
            pane.addView(pager, LinearLayout.LayoutParams(-1, -2))
        }

        var initialInspected = group.channels[start]
        var initialKey = if (start < orderKeys.size) orderKeys[start] else ""
        if (pendingFocusTarget != null) {
            for (i in start until end) {
                val k = if (i < orderKeys.size) orderKeys[i] else ""
                if (pendingFocusChannelKey == k) {
                    initialInspected = group.channels[i]
                    initialKey = k
                    break
                }
            }
        }
        updateInspector(initialInspected, initialKey)
        val target =
            pendingFocusTarget ?: if (moveInitialFocus) firstChannelFocusTarget else null
        pendingFocusChannelKey = ""
        if (target != null) {
            lastFocusedChannelView = target
            val shouldScrollToTarget = target !== firstChannelFocusTarget
            a.ui.post {
                val scroll = channelScroll
                if (shouldScrollToTarget && scroll != null && target.isAttachedToWindow) {
                    var targetTop = 0
                    var cur: View? = target
                    while (cur != null && cur !== scroll) {
                        targetTop += cur.top
                        cur = cur.parent as? View
                    }
                    val viewH = scroll.height
                    val scrollY = maxOf(0, targetTop - maxOf(a.dp(88f), viewH / 3))
                    scroll.scrollTo(0, scrollY)
                }
                target.requestFocus()
            }
        }
    }

    private fun buildChannelCard(
        source: LiveCatalog.Source,
        group: LiveCatalog.Group,
        channel: LiveCatalog.Channel,
        index: Int,
        orderKey: String,
        isFav: Boolean,
        isLeftCol: Boolean,
        isRightEdge: Boolean
    ): LinearLayout {
        val isGrabbed =
            reorderMode &&
                orderKey.isNotEmpty() &&
                orderKey == reorderChannelKey &&
                LivePreferences.SEARCH_GROUP_NAME != group.name
        val card = a.row()
        card.tag = "v17-live-channel:$index"
        card.gravity = Gravity.CENTER_VERTICAL
        card.isFocusable = true
        card.isFocusableInTouchMode = true
        card.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(card, false)
        card.setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
        card.background =
            if (isGrabbed) {
                TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(15f).toFloat(), TvDesignTokens.FOCUS_RIM_WHITE, a.dp(2f))
            } else {
                glassSurface(TvDesignTokens.SURFACE_GLASS_LOW, 15f, TvDesignTokens.STROKE_HAIRLINE)
            }

        // Logo / Monogram avatar
        val logoBox = FrameLayout(a)
        logoBox.background =
            TvV17Surface.rounded(
                TvLiveChannelDrawer.channelMonogramBgColor(channel.name),
                a.dp(11f).toFloat(),
                0x1effffff,
                a.dp(1f)
            )
        val mono = a.text(LivePreferences.channelMonogram(channel.name), 13f, 0xffefeff2.toInt())
        mono.setTypeface(null, Typeface.BOLD)
        mono.gravity = Gravity.CENTER
        logoBox.addView(mono, FrameLayout.LayoutParams(-1, -1))
        val trimmedLogo = channel.logo?.trim() ?: ""
        if (trimmedLogo.isNotEmpty()) {
            val logo = ImageView(a)
            logo.scaleType = ImageView.ScaleType.FIT_CENTER
            logo.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))
            logoBox.addView(logo, FrameLayout.LayoutParams(-1, -1))
            TvLiveChannelDrawer.bindChannelLogo(a, logo, mono, trimmedLogo)
        }
        val logoLp = LinearLayout.LayoutParams(a.dp(42f), a.dp(42f))
        logoLp.rightMargin = a.dp(11f)
        card.addView(logoBox, logoLp)

        // Channel title + EPG line
        val copy = a.vertical()
        val titleStr = (if (isFav) "★ " else "") + channel.name
        val nameView = a.text(titleStr, 14.5f, TvV17Theme.TEXT)
        nameView.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        nameView.setSingleLine(true)
        nameView.ellipsize = TextUtils.TruncateAt.END
        copy.addView(nameView)

        var liveProg: LiveEpgService.Program? = null
        var nextProg: LiveEpgService.Program? = null
        val guide = a.liveSession?.epgGuide
        if (guide != null) {
            val nowMs = System.currentTimeMillis()
            val tvgName = channel.options["tvg-name"]
            liveProg = guide.currentProgram(channel.id, tvgName, channel.name, nowMs)
            if (liveProg == null) {
                val up = guide.upcomingPrograms(channel.id, tvgName, channel.name, nowMs, 1)
                if (up.isNotEmpty()) nextProg = up[0]
            }
        }
        val recentSlotEpg =
            TvLiveChannelDrawer.formatRecentTimeSlotEpg(
                liveProg,
                nextProg,
                channel.options["epg"],
                channel.options["epg-next"]
            )
        val subStr =
            when {
                isGrabbed -> "↕ 移动中 · 上下键调序 · 确认完成"
                recentSlotEpg.isNotEmpty() -> recentSlotEpg
                channel.streams.size > 1 -> "${channel.streams.size} 条高清备份线路"
                else -> "实时直播流"
            }
        val subView =
            a.text(subStr, 11.5f, if (isGrabbed) 0xfff5f5f7.toInt() else 0x99eeeef1.toInt())
        subView.setSingleLine(true)
        subView.ellipsize = TextUtils.TruncateAt.END
        subView.setPadding(0, a.dp(3f), 0, 0)
        copy.addView(subView)
        card.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))

        // Micro capability pill
        var metaPill: TextView? = null
        val metaLabel =
            when {
                isGrabbed -> "移动中"
                LiveEpgService.supportsCatchup(channel) -> "回看"
                channel.streams.size > 1 -> "${channel.streams.size}线"
                else -> ""
            }
        if (metaLabel.isNotEmpty()) {
            val mp =
                a.text(metaLabel, TvDesignTokens.CAPTION_META_SP, if (isGrabbed) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            TvDesignTokens.applyTabularNums(mp)
            mp.setTypeface(null, Typeface.BOLD)
            mp.setPadding(a.dp(7f), a.dp(3f), a.dp(7f), a.dp(3f))
            mp.background =
                TvV17Surface.rounded(
                    if (isGrabbed) 0xfff4f4f7.toInt() else 0x22f5f5f7,
                    a.dp(999f).toFloat(),
                    0,
                    0
                )
            val mpLp = LinearLayout.LayoutParams(-2, -2)
            mpLp.leftMargin = a.dp(6f)
            card.addView(mp, mpLp)
            metaPill = mp
        }
        val pillRef = metaPill

        a.pressFeedback(card)
        card.setOnClickListener {
            if (isGrabbed) {
                reorderMode = false
                reorderChannelKey = ""
                pendingFocusChannelKey = orderKey
                rebuildDisplay()
                return@setOnClickListener
            }
            playChannelImmediate(source, group, channel, orderKey)
        }
        val menuAction = { showChannelContextMenu(source, group, channel, index, orderKey) }
        val menuRelease = TvMenuAction.Release()
        card.setOnLongClickListener {
            menuAction()
            true
        }
        card.setOnFocusChangeListener { _, focused ->
            if (!focused) menuRelease.reset()
            FocusMotion.unclipAncestors(card)
            if (isGrabbed) {
                TvV17Surface.applyRounded(
                    card,
                    if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_HIGH,
                    a.dp(15f).toFloat(),
                    TvDesignTokens.FOCUS_RIM_WHITE,
                    a.dp(2f)
                )
                nameView.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
                subView.setTextColor(if (focused) 0xaa0b0c10.toInt() else TvDesignTokens.TEXT_PRIMARY)
                TvV17Surface.applyRounded(
                    logoBox,
                    if (focused) 0x1a0b0c10 else TvDesignTokens.SURFACE_GLASS_MID,
                    a.dp(11f).toFloat(),
                    if (focused) 0x260b0c10 else TvDesignTokens.STROKE_HAIRLINE,
                    a.dp(1f)
                )
                mono.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            } else {
                card.background =
                    if (focused) {
                        TvV17Surface.focusPill(a.dp(15f).toFloat())
                    } else {
                        glassSurface(TvDesignTokens.SURFACE_GLASS_LOW, 15f, TvDesignTokens.STROKE_HAIRLINE)
                    }
                nameView.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
                subView.setTextColor(if (focused) 0xaa0b0c10.toInt() else TvDesignTokens.TEXT_SECONDARY)
                logoBox.background =
                    TvV17Surface.rounded(
                        if (focused) 0x140b0c10 else TvLiveChannelDrawer.channelMonogramBgColor(channel.name),
                        a.dp(11f).toFloat(),
                        if (focused) 0x260b0c10 else TvDesignTokens.STROKE_HAIRLINE,
                        a.dp(1f)
                    )
                mono.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
                if (pillRef != null) {
                    pillRef.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
                    pillRef.background =
                        TvV17Surface.rounded(
                            if (focused) 0x1c0b0c10 else TvDesignTokens.SURFACE_GLASS_MID,
                            a.dp(999f).toFloat(),
                            if (focused) 0 else TvDesignTokens.STROKE_HAIRLINE,
                            if (focused) 0 else a.dp(1f)
                        )
                }
            }
            UiCompat.setElevation(card, 0f)
            card.animate()
                .scaleX(if (focused) 1.03f else 1f)
                .scaleY(if (focused) 1.03f else 1f)
                .setDuration(if (a.reduced) 0L else 115L)
                .start()
            if (focused) {
                lastFocusedChannelView = card
                updateInspector(channel, orderKey)
            }
        }
        card.setOnKeyListener { v, keyCode, event ->
            if (isGrabbed) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        LivePreferences.reorderChannel(
                            a,
                            group.name,
                            group.channels,
                            index,
                            LivePreferences.ORDER_UP
                        )
                        pendingFocusChannelKey = orderKey
                        rebuildDisplay()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        LivePreferences.reorderChannel(
                            a,
                            group.name,
                            group.channels,
                            index,
                            LivePreferences.ORDER_DOWN
                        )
                        pendingFocusChannelKey = orderKey
                        rebuildDisplay()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    ) {
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        keyCode == KeyEvent.KEYCODE_ENTER ||
                        keyCode == KeyEvent.KEYCODE_BACK
                    ) {
                        reorderMode = false
                        reorderChannelKey = ""
                        pendingFocusChannelKey = orderKey
                        rebuildDisplay()
                        return@setOnKeyListener true
                    }
                }
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    return@setOnKeyListener true
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    if (!v.hasFocus() || !v.isShown) {
                        menuRelease.reset()
                        return@setOnKeyListener true
                    }
                    if (menuRelease.key(
                            event.action,
                            event.repeatCount,
                            event.downTime,
                            event.isCanceled
                        )
                    ) {
                        menuAction()
                    }
                    return@setOnKeyListener true
                }
                menuRelease.reset()
                return@setOnKeyListener false
            }
            if ((keyCode == KeyEvent.KEYCODE_BOOKMARK ||
                    keyCode == KeyEvent.KEYCODE_PROG_YELLOW ||
                    keyCode == KeyEvent.KEYCODE_STAR) &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0
            ) {
                val nowFav = LivePreferences.toggleFavorite(a, channel)
                a.toast(if (nowFav) "★ 已收藏：${channel.name}" else "已取消收藏：${channel.name}")
                pendingFocusChannelKey = orderKey
                rebuildDisplay()
                return@setOnKeyListener true
            }
            if (isLeftCol &&
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                event.action == KeyEvent.ACTION_DOWN &&
                activeGroupButton != null
            ) {
                menuRelease.reset()
                activeGroupButton?.requestFocus()
                return@setOnKeyListener true
            }
            if (isRightEdge &&
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                event.action == KeyEvent.ACTION_DOWN &&
                inspectorFavBtn?.isShown == true
            ) {
                menuRelease.reset()
                inspectorFavBtn?.requestFocus()
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (!v.hasFocus() || !v.isShown) {
                    menuRelease.reset()
                    return@setOnKeyListener true
                }
                if (menuRelease.key(
                        event.action,
                        event.repeatCount,
                        event.downTime,
                        event.isCanceled
                    )
                ) {
                    menuAction()
                }
                return@setOnKeyListener true
            }
            menuRelease.reset()
            false
        }
        return card
    }

    private fun updateInspector(channel: LiveCatalog.Channel?, orderKey: String?) {
        inspectedChannel = channel
        inspectedChannelOrderKey = orderKey ?: ""
        val titleView = inspectorTitle ?: return
        if (channel == null) {
            inspectorLogoMono?.text = "TV"
            inspectorLogoImg?.setImageDrawable(null)
            inspectorFavBadge?.visibility = View.GONE
            inspectorFavBtnLabel?.text = "★ 收藏"
            titleView.text = "选择频道开始观看"
            inspectorNowLabel?.text = "正在播出"
            inspectorNowTitle?.text = "暂无频道"
            inspectorProgressTrack?.visibility = View.GONE
            inspectorNextLabel?.visibility = View.GONE
            inspectorNextTitle?.visibility = View.GONE
            inspectorTagsRow?.removeAllViews()
            return
        }
        inspectorLogoMono?.text = LivePreferences.channelMonogram(channel.name)
        TvLiveChannelDrawer.bindChannelLogo(a, inspectorLogoImg, inspectorLogoMono, channel.logo)
        val fav = LivePreferences.isFavorite(LivePreferences.loadFavorites(a), channel)
        inspectorFavBadge?.visibility = if (fav) View.VISIBLE else View.GONE
        inspectorFavBtnLabel?.text = if (fav) "★ 已收藏" else "☆ 收藏"
        titleView.text = channel.name

        // Live EPG + progress bar
        val nowMs = System.currentTimeMillis()
        val guide = a.liveSession?.epgGuide
        val liveProg =
            guide?.currentProgram(channel.id, channel.options["tvg-name"], channel.name, nowMs)
        val epgState =
            KinoLiveScreenStateAndEpgSupport.formatInspectorEpgState(
                liveProg,
                channel.options["epg"],
                nowMs,
                a.dp(226f),
                a.dp(6f)
            )
        inspectorNowLabel?.text = epgState.nowLabel
        inspectorNowTitle?.text = epgState.nowTitle
        if (epgState.showProgress) {
            inspectorProgressTrack?.visibility = View.VISIBLE
            inspectorProgressFill?.let { fill ->
                val flp = fill.layoutParams
                flp.width = epgState.progressWidthPx
                fill.layoutParams = flp
            }
        } else {
            inspectorProgressTrack?.visibility = View.GONE
        }

        var nextXmltv: LiveEpgService.Program? = null
        if (guide != null) {
            val up =
                guide.upcomingPrograms(
                    channel.id,
                    channel.options["tvg-name"],
                    channel.name,
                    nowMs,
                    1
                )
            if (up.isNotEmpty()) nextXmltv = up[0]
        }
        val nextText =
            KinoLiveScreenStateAndEpgSupport.formatInspectorNextEpg(
                nextXmltv,
                channel.options["epg-next"]
            )
        if (nextText.isNotEmpty()) {
            inspectorNextLabel?.visibility = View.VISIBLE
            inspectorNextTitle?.visibility = View.VISIBLE
            inspectorNextTitle?.text = nextText
        } else {
            inspectorNextLabel?.visibility = View.GONE
            inspectorNextTitle?.visibility = View.GONE
        }

        val tagsRow = inspectorTagsRow ?: return
        tagsRow.removeAllViews()
        val labels = LiveController.streamLabelsFor(a, channel)
        if (labels.isNotEmpty()) {
            addInspectorMeta(tagsRow, "优选线路", labels[0], 0xfff5f5f7.toInt())
        }
        if (labels.size > 1) {
            addInspectorMeta(
                tagsRow,
                "备份线路",
                "共 ${labels.size} 条，断流自动切换",
                0xfff5f5f7.toInt()
            )
        }
        if (LiveEpgService.supportsCatchup(channel)) {
            addInspectorMeta(tagsRow, "回看时移", "支持（播放中按菜单打开）", TvDesignTokens.TEXT_PRIMARY)
        }
    }

    private fun addInspectorMeta(parent: LinearLayout, key: String, value: String, valueColor: Int) {
        val row = a.row()
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, a.dp(3f), 0, a.dp(3f))
        val k = a.text(key, 11.5f, TvV17Theme.MUTED)
        row.addView(k, LinearLayout.LayoutParams(a.dp(58f), -2))
        val v = a.text(value, 12f, valueColor)
        v.setSingleLine(true)
        v.ellipsize = TextUtils.TruncateAt.END
        row.addView(v, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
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

    private fun buildSourceRail(shell: LinearLayout) {
        val strip = HorizontalScrollView(a)
        strip.isHorizontalScrollBarEnabled = false
        strip.isFocusable = false
        strip.tag = "v17-live-source-rail"
        val rail = a.row()
        rail.gravity = Gravity.CENTER_VERTICAL
        sourceRail = rail
        strip.addView(rail)
        val owners = LinkedHashMap<String, MutableList<Int>>()
        for (i in sources.indices) {
            val owner = sources[i].owner
            owners.getOrPut(owner) { ArrayList() }.add(i)
        }
        for ((name, ids) in owners) {
            val pill =
                headerActionPill(
                    truncateLabel(name, 14) + if (ids.size > 1) " · ${ids.size} ▾" else "",
                    "v17-live-owner"
                ) {
                    if (ids.size == 1) {
                        selectFeed(ids[0])
                        return@headerActionPill
                    }
                    val labels = Array(ids.size) { idx -> sources[ids[idx]].name }
                    AppDialog.Builder(a)
                        .setTitle("$name · 直播源")
                        .setSingleChoiceItems(labels, ids.indexOf(activeSourceIdx)) { _, i ->
                            selectFeed(ids[i])
                        }
                        .setNegativeButton("返回", null)
                        .show()
                }
            pill.contentDescription = name
            (pill.getChildAt(0) as? TextView)?.apply {
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = a.dp(180f)
            }
            addHeaderPill(rail, pill)
        }
        shell.addView(strip, LinearLayout.LayoutParams(-1, a.dp(44f)))
        a.gap(shell, 6)
    }

    private fun selectFeed(index: Int) {
        if (index == activeSourceIdx) return
        activeSourceIdx = index
        searchQuery = ""
        rawCatalog = null
        updateInspector(null, "")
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
        input.background = TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(12f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        input.setOnFocusChangeListener { _, focused ->
            input.background = TvV17Surface.rounded(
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

    private fun glassSurface(fill: Int, radiusDp: Float, stroke: Int): GradientDrawable {
        val reducedTrans = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val bg = if (reducedTrans) TvV17Theme.OPAQUE_SURFACE else fill
        return TvV17Surface.rounded(bg, a.dp(radiusDp).toFloat(), stroke, a.dp(1f))
    }

    /** Lightweight vector broadcast-signal emblem for the Live TV empty hero state. */
    private class BroadcastGlyph(ctx: Context, color: Int) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeCap = Paint.Cap.ROUND
        }
        private val arc = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val cx = w * 0.5f
            val cy = h * 0.54f
            val r = minOf(w, h) * 0.42f

            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, r * 0.16f, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(2.5f, r * 0.11f)
            for (scale in ARC_SCALES) {
                val rad = r * scale
                arc.set(cx - rad, cy - rad, cx + rad, cy + rad)
                canvas.drawArc(arc, -42f, 84f, false, paint)
                canvas.drawArc(arc, 138f, 84f, false, paint)
            }
            canvas.drawLine(cx, cy + r * 0.22f, cx, cy + r * 0.85f, paint)
            canvas.drawLine(cx - r * 0.36f, cy + r * 0.85f, cx + r * 0.36f, cy + r * 0.85f, paint)
        }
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
