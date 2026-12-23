// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * In-place site switch anchor alignment, inline filter toggling, and category tab-strip rendering
 * extracted from [HomeScreen].
 */
internal object HomeScreenSwitchAndTabSupport {

    @JvmStatic
    fun applySwitchAnchorStep(
        h: HomeScreen,
        anchor: HomeSourceSwitchAnchor,
        consumeNow: Boolean,
    ): Boolean {
        val a = h.a
        if (!h.active() || h.pendingSwitchAnchor != anchor) return false
        val siteKey = h.site?.key ?: ""
        if (!anchor.canApplyFocus(h.ticket, h.sourceSwitchSerial, siteKey, h.hasModalDialogOpen())) {
            return false
        }
        var layoutMeasured = false
        val scroll = a.scroll
        val source = h.source
        if (scroll != null && scroll.childCount > 0 && source != null) {
            val scrollChild = scroll.getChildAt(0)
            val contentH = scrollChild.height
            val viewportH = scroll.height
            layoutMeasured = contentH > 0 && viewportH > 0 && source.height > 0
            val desiredY = if (layoutMeasured) {
                HomeSourceSwitchAnchor.computeAlignedScrollY(
                    h.viewTopInScrollContent(source),
                    anchor.anchorRelTopPx,
                    contentH,
                    viewportH,
                )
            } else {
                anchor.fallbackScrollY
            }
            if (scroll is TvScrollView) {
                scroll.suppressNextReveal = true
            }
            scroll.scrollTo(0, desiredY)
            a.homeDock?.syncScrollYImmediate(desiredY)
            h.syncBackdropScrollState(desiredY)
            h.ambient?.setScrollReveal(
                HomeAmbient.computeScrollReveal(desiredY, h.curatedHeroHeightPx),
            )
            a.current?.scroll = desiredY
        }
        if (source != null && source.isShown && source.isFocusable) {
            if (scroll is TvScrollView) {
                scroll.suppressNextReveal = true
            }
            source.requestFocus()
            a.autoFocus = source
            a.current?.focus = "source-switcher"
        }
        if (consumeNow && layoutMeasured) {
            anchor.consume()
        }
        return layoutMeasured
    }

    @JvmStatic
    fun alignSwitchAnchorIfActive(h: HomeScreen, consumeAfterAlign: Boolean) {
        val a = h.a
        val anchor = h.pendingSwitchAnchor ?: return
        val curKey = h.site?.key ?: ""
        if (!anchor.canApplyFocus(h.ticket, h.sourceSwitchSerial, curKey, h.hasModalDialogOpen())) {
            h.detachPendingAnchorLayoutListener()
            return
        }
        applySwitchAnchorStep(h, anchor, false)
        h.detachPendingAnchorLayoutListener()
        val host: View? = a.scroll ?: a.body
        if (host == null) {
            if (consumeAfterAlign) anchor.consume()
            return
        }
        var settled = false
        val finalizeAlign = Runnable {
            if (settled) return@Runnable
            settled = true
            h.detachPendingAnchorLayoutListener()
            applySwitchAnchorStep(h, anchor, consumeAfterAlign)
            if (consumeAfterAlign && !anchor.consumed && h.pendingSwitchAnchor == anchor) {
                anchor.consume()
            }
        }
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (settled) {
                h.detachPendingAnchorLayoutListener()
                return@OnGlobalLayoutListener
            }
            if (!h.active() || h.pendingSwitchAnchor != anchor) {
                settled = true
                h.detachPendingAnchorLayoutListener()
                return@OnGlobalLayoutListener
            }
            if (!anchor.canApplyFocus(
                    h.ticket,
                    h.sourceSwitchSerial,
                    h.site?.key ?: "",
                    h.hasModalDialogOpen(),
                )
            ) {
                settled = true
                h.detachPendingAnchorLayoutListener()
                return@OnGlobalLayoutListener
            }
            finalizeAlign.run()
        }
        h.pendingAnchorLayoutListener = listener
        h.pendingAnchorLayoutHost = host
        try {
            host.viewTreeObserver.addOnGlobalLayoutListener(listener)
        } catch (_: RuntimeException) {
            h.pendingAnchorLayoutListener = null
            h.pendingAnchorLayoutHost = null
        }
        host.post(finalizeAlign)
    }

    @JvmStatic
    fun switchSiteInPlace(
        h: HomeScreen,
        nextSite: Cms.Site?,
        anchorRelTopPx: Int,
        fallbackScrollY: Int,
    ) {
        val a = h.a
        if (!h.active() || nextSite == null) return
        val libraryHost = h.sourceLibraryHost
        if (libraryHost != null && libraryHost.visibility != View.VISIBLE) {
            libraryHost.visibility = View.VISIBLE
        }
        h.libraryAction?.visibility = View.GONE
        h.detachPendingAnchorLayoutListener()
        h.cancelGrid()
        h.pendingTabSwitch?.let {
            a.ui.removeCallbacks(it)
            h.pendingTabSwitch = null
        }
        a.cancelPageRequests()
        h.request++
        h.gridEpoch++
        h.sourceSwitchSerial++
        h.busy = false
        h.pendingFocus = null

        h.site = nextSite
        h.snapshot = null
        val nextState = HomeScreen.State(nextSite.key)
        nextState.engineEpoch = a.engineEpoch
        h.state = nextState
        a.current?.let { cur ->
            cur.homeState = nextState
            cur.focus = "source-switcher"
        }
        h.pendingSwitchAnchor = HomeSourceSwitchAnchor(
            h.ticket,
            h.sourceSwitchSerial,
            nextSite.key,
            "source-switcher",
            anchorRelTopPx,
            fallbackScrollY,
        )

        h.source?.let { src ->
            val cleanNext = SourceDisplayName.format(a, nextSite.name)
            src.text = cleanNext
            src.contentDescription = "当前线路：$cleanNext，按确认键切换"
        }
        h.filterToggle?.let { toggle ->
            toggle.visibility =
                if (SourceController.isConfigOrNetdiskSite(nextSite)) View.GONE else View.VISIBLE
            h.updateFilterToggle()
        }
        h.filters?.removeAllViews()
        h.tabs.clear()
        h.tabIds.clear()
        h.inlineFilters?.let { inf ->
            inf.clearViews()
            inf.mode = "none"
            inf.schema = ""
            inf.visibility = View.GONE
        }
        h.clearGrid()
        h.earlier?.visibility = View.GONE
        h.more?.visibility = View.GONE
        h.status?.let { st ->
            st.text = "正在加载 ${nextSite.name}…"
            st.visibility = View.VISIBLE
        }
        h.wireNavigation()
        h.composeBridge.sync()
        alignSwitchAnchorIfActive(h, false)

        val saved = a.homeData[nextSite.key]
        if (saved != null &&
            saved.videos.isNotEmpty() &&
            System.currentTimeMillis() - saved.time < 300_000L
        ) {
            h.snapshot = saved
            h.renderSnapshot()
            return
        }
        if (!a.reduced && (nextSite.api == null || !nextSite.api.contains("fixture.test"))) {
            val disk = HomeScreen.readDiskSnapshot(a, nextSite.key)
            if (disk != null && disk.videos.isNotEmpty()) {
                h.snapshot = disk
                a.homeData[nextSite.key] = disk
                h.renderSnapshot()
                if (HomeScreen.needsLibraryRefresh(disk, a.isTvDevice())) {
                    h.refreshHomeSilently()
                }
                return
            }
        }
        h.loadHome()
    }

    @JvmStatic
    fun showFilters(h: HomeScreen) {
        val a = h.a
        val snapshot = h.snapshot ?: return
        val st = h.state ?: return
        if (SourceController.isConfigOrNetdiskSite(h.site)) return
        if (a.isTvDevice()) {
            if (st.category.isEmpty() && snapshot.categories.isNotEmpty()) {
                val wasApplying = h.applyingFilters
                h.applyingFilters = true
                try {
                    val firstCat = snapshot.categories[0].id
                    st.category = firstCat
                    st.filtersExpanded = true
                    st.ready = false
                    h.busy = false
                    h.choose(firstCat, false)
                    h.inlineFilters?.firstSelectedChip()?.requestFocus()
                } finally {
                    h.applyingFilters = wasApplying
                }
                return
            }
            if (st.category.isEmpty()) {
                a.toast("当前线路暂无可筛选的分类")
                return
            }
            val wasApplying = h.applyingFilters
            h.applyingFilters = true
            try {
                st.filtersExpanded = !st.filtersExpanded
                h.inlineFilters?.render()
                updateTabs(h)
                h.wireNavigation()
                if (st.filtersExpanded) {
                    h.inlineFilters?.firstSelectedChip()?.requestFocus()
                }
            } finally {
                h.applyingFilters = wasApplying
            }
            return
        }
        VideoFilterDialog.show(a, h.filterDefinitions(), st.selectedFilters) {
            h.applyFilters()
        }
    }

    @JvmStatic
    fun applyFilters(h: HomeScreen) {
        val a = h.a
        val st = h.state ?: return
        var category = st.category
        val snapshot = h.snapshot
        if (category.isEmpty() &&
            st.selectedFilters.isNotEmpty() &&
            snapshot != null &&
            snapshot.categories.isNotEmpty()
        ) {
            category = snapshot.categories[0].id
        }
        val currentFocus = a.currentFocus
        val currentTag = currentFocus?.tag?.toString() ?: ""
        val fromSummaryReset = currentTag == "home-filter-reset" && !st.filtersExpanded
        val selTab = h.selectedTab()
        val selTabTag = selTab?.tag?.toString() ?: "home-video:0"
        val focusTag = when {
            currentTag.startsWith("home-filter:") ||
                (currentTag == "home-filter-reset" && st.filtersExpanded) -> currentTag
            a.isTvDevice() -> if (fromSummaryReset) "home-video:0" else selTabTag
            else -> "home-filters"
        }
        h.applyingFilters = true
        try {
            if (fromSummaryReset) {
                selTab?.requestFocus()
            }
            st.category = category
            st.ready = false
            h.busy = false
            a.current?.focus = focusTag
            h.choose(category, false)
            if (fromSummaryReset) {
                val firstCard = a.root?.findViewWithTag<View>("home-video:0")
                if (firstCard != null) firstCard.requestFocus()
                else h.pendingFocus = "home-video:0"
            } else {
                a.root?.findViewWithTag<View>(focusTag)?.requestFocus()
            }
        } finally {
            h.applyingFilters = false
        }
    }

    @JvmStatic
    fun addTab(h: HomeScreen, label: String, id: String, index: Int) {
        val a = h.a
        val button = h.pill(label, "home-tab:$index") {
            h.pendingTabSwitch?.let {
                a.ui.removeCallbacks(it)
                h.pendingTabSwitch = null
            }
            h.choose(id, true)
        }
        h.tabIds[button] = id
        button.setOnFocusChangeListener { _, focused ->
            styleTab(h, button)
            h.filters?.invalidate()
            if (!focused || h.buildingTabs || h.applyingFilters || !h.active()) return@setOnFocusChangeListener
            h.filters?.selection?.select(button)
            scrollCategoryIntoView(h, button)
            h.pendingTabSwitch?.let {
                a.ui.removeCallbacks(it)
                h.pendingTabSwitch = null
            }
            if (id != h.state?.category) {
                if (a.reduced) {
                    h.choose(id, true)
                } else {
                    val switchTask = Runnable {
                        h.pendingTabSwitch = null
                        if (button.hasFocus() && h.active() && id != h.state?.category) {
                            h.choose(id, true)
                        }
                    }
                    h.pendingTabSwitch = switchTask
                    a.ui.postDelayed(switchTask, 110L)
                }
            }
        }
        addTabView(h, button)
    }

    @JvmStatic
    fun addTabView(h: HomeScreen, button: TextView) {
        val a = h.a
        button.setSingleLine(true)
        button.maxLines = 1
        button.ellipsize = null
        button.minHeight = a.dp((36f * h.navScale).roundToInt().toFloat())
        val padH = a.dp((16f * h.navScale).roundToInt().toFloat())
        val padV = a.dp((9f * h.navScale).roundToInt().toFloat())
        button.setPadding(padH, padV, padH, padV)
        h.filters?.addView(button, ViewGroup.LayoutParams(-2, -2))
        h.tabs.add(button)
    }

    @JvmStatic
    fun styleTab(h: HomeScreen, b: TextView) {
        val id = h.tabIds[b]
        val selected = h.state?.category == id
        styleCategory(h, b, selected)
        b.contentDescription = b.text
    }

    @JvmStatic
    fun styleCategory(h: HomeScreen, b: TextView, selected: Boolean) {
        b.isSelected = selected
        val focused = b.hasFocus()
        val idleFill = if (selected) TvDesignTokens.SURFACE_GLASS_MID else TvDesignTokens.SURFACE_GLASS_LOW
        val idleStroke = if (selected) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE
        val idleText = if (selected) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY
        FocusMotion.style(
            h.a,
            b,
            focused,
            idleFill,
            TvDesignTokens.FOCUS_FILL_PEARL,
            TvDesignTokens.RADIUS_PILL_DP,
            idleText,
            TvDesignTokens.TEXT_ON_FOCUS,
            true,
            TvDesignTokens.PILL_FOCUS_SCALE,
        )
        if (!focused) {
            b.background = TvV17Surface.rounded(
                idleFill,
                h.a.dp(TvDesignTokens.RADIUS_PILL_DP.toFloat()).toFloat(),
                idleStroke,
                maxOf(1, h.a.dp(1f)),
            )
        }
        b.setTypeface(null, if (focused || selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        if (selected) {
            h.filters?.selection?.select(b)
            scrollCategoryIntoView(h, b)
        }
    }

    @JvmStatic
    fun scrollCategoryIntoView(h: HomeScreen, tab: View?) {
        val scroller = h.categoryScroll ?: return
        if (tab == null) return
        scroller.post {
            val activeScroller = h.categoryScroll ?: return@post
            val filters = h.filters ?: return@post
            if (!tab.isAttachedToWindow) return@post
            val focus = h.a.currentFocus
            if (if (h.tabs.contains(focus)) focus != tab else !tab.isSelected) return@post
            val vw = activeScroller.width
            if (vw <= 0) return@post
            val maxScroll = max(0, filters.width - vw)
            val desired = if (tab.width >= vw) {
                tab.left
            } else {
                tab.left - (vw - tab.width) / 2
            }
            val targetX = max(0, min(maxScroll, desired))
            if (h.a.reduced) activeScroller.scrollTo(targetX, 0)
            else activeScroller.smoothScrollTo(targetX, 0)
        }
    }

    @JvmStatic
    fun collapseFiltersForBrowsing(h: HomeScreen) {
        val st = h.state
        if (h.buildingTabs || h.applyingFilters || st == null || !st.filtersExpanded) {
            return
        }
        st.filtersExpanded = false
        h.inlineFilters?.render()
        updateTabs(h)
        h.wireNavigation()
        h.a.body?.post {
            if (!h.active()) return@post
            h.wireNavigation()
            val focused = h.a.currentFocus
            val scroll = h.a.scroll
            if (focused != null && scroll is TvScrollView) {
                scroll.reveal(focused)
            }
        }
    }

    @JvmStatic
    fun updateTabs(h: HomeScreen) {
        val a = h.a
        for (v in h.tabs) {
            val b = v as TextView
            if (h.tabIds[b] != null) {
                styleTab(h, b)
            } else if ("home-filters" == b.tag) {
                val st = h.state
                val baseLabel = if (st == null || st.selectedFilters.isEmpty()) {
                    "筛选"
                } else {
                    "筛选 · ${st.selectedFilters.size}"
                }
                val suffix = if (a.isTvDevice()) {
                    if (st?.filtersExpanded == true) "  ⌃" else "  ⌄"
                } else {
                    ""
                }
                b.text = baseLabel + suffix
                b.contentDescription =
                    "${if (st?.filtersExpanded == true) "收起" else "展开"}类型、国家地区、年份筛选"
            } else {
                var hidden = false
                var name = "更多分类"
                val categories = h.snapshot?.categories
                if (categories != null) {
                    val visibleLimit = if (SourceController.isConfigOrNetdiskSite(h.site)) {
                        min(16, categories.size)
                    } else {
                        4
                    }
                    val curCategory = h.state?.category
                    for (i in visibleLimit until categories.size) {
                        if (categories[i].id == curCategory) {
                            hidden = true
                            name = categories[i].name
                            break
                        }
                    }
                }
                b.text = "$name  ⌄"
                if (hidden) {
                    styleCategory(h, b, true)
                } else {
                    b.isSelected = false
                    FocusMotion.style(
                        a,
                        b,
                        b.hasFocus(),
                        0xff24242b.toInt(),
                        0xff36363e.toInt(),
                        (17f * h.navScale).roundToInt(),
                        MainActivity.WHITE,
                        MainActivity.WHITE,
                        true,
                        1.02f,
                    )
                }
            }
        }
        h.inlineFilters?.render()
        h.updateFilterToggle()
    }
}
