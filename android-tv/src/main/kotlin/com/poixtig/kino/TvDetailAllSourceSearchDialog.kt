// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.ArrayList
import java.util.HashSet
import java.util.LinkedHashMap

/**
 * Compact, scaled-down Global Search popup dialog launched from every TV detail screen's
 * `⌕ 全源搜索` action button.
 *
 * Runs concurrent multi-source search via [SearchCoordinator] + [TvSearchMatcher] across all
 * enabled searchable sites, streaming live source filter capsules and a grid of landscape result
 * cards directly in a floating TV modal without leaving the detail context.
 */
internal object TvDetailAllSourceSearchDialog {
    internal fun interface OnResultSelected {
        fun onSelected(site: Cms.Site, video: Cms.Video)
    }

    private const val BG_DIALOG: Int = TvDesignTokens.GLASS_PANEL_CINEMA_TOP
    private const val BORDER_DIALOG: Int = TvDesignTokens.STROKE_SPECULAR
    private const val BG_PILL: Int = TvDesignTokens.SURFACE_GLASS_LOW
    private const val BG_PILL_SELECTED: Int = TvDesignTokens.SURFACE_GLASS_HIGH
    private const val BORDER_PILL_SELECTED: Int = TvDesignTokens.STROKE_STRONG
    private const val BG_CARD: Int = TvDesignTokens.SURFACE_GLASS_LOW
    private const val TEXT_PRIMARY: Int = TvDesignTokens.TEXT_PRIMARY
    private const val TEXT_SECONDARY: Int = TvDesignTokens.TEXT_SECONDARY
    private const val TEXT_MUTED: Int = TvDesignTokens.TEXT_TERTIARY
    private const val TEXT_ON_LIGHT: Int = TvDesignTokens.TEXT_ON_FOCUS

    @JvmStatic
    fun cleanPopupSearchQuery(rawTitle: String?): String {
        return KinoDetailAllSourceSearchSupport.cleanPopupSearchQuery(rawTitle)
    }

    @JvmStatic
    fun computePopupColumns(dialogWidthDp: Float, fontScale: Float): Int {
        return KinoDetailAllSourceSearchSupport.computePopupColumns(dialogWidthDp, fontScale)
    }

    @JvmStatic
    fun computeDialogBoundsPx(screenW: Int, screenH: Int): IntArray {
        return KinoDetailAllSourceSearchSupport.computeDialogBoundsPx(screenW, screenH)
    }

    internal class ResultCardSize(
        gridWidth: Int,
        columns: Int,
        density: Float,
        fontScale: Float,
    ) {
        @JvmField val inset: Int = Math.max(1, Math.round(5f * density))
        @JvmField val gap: Int = Math.max(2, Math.round(7f * density))
        @JvmField val width: Int = Math.max(1, gridWidth / Math.max(1, columns) - gap)
        @JvmField val height: Int
        @JvmField val focusScale: Float
        @JvmField val posterWidth: Int
        @JvmField val posterHeight: Int

        init {
            // At large text sizes reserve room for two title lines, a release line and a source.
            val textHeight = Math.round((58f * Math.max(1f, fontScale) + 4f) * density)
            height = Math.max(Math.round(width / 1.98f), textHeight + inset * 2)
            // Even while two focus animations overlap, keep at least 3dp between their edges.
            focusScale = 1f + Math.min(0.025f, 4f * density / Math.max(width, height))
            val textSpace = Math.round(7f * density) + Math.ceil((52f * fontScale * density).toDouble()).toInt()
            posterWidth =
                Math.max(
                    1,
                    Math.min(
                        width - inset * 2 - textSpace,
                        Math.min(
                            Math.round((height - inset * 2) * 2f / 3f),
                            Math.round(width * 0.34f),
                        ),
                    ),
                )
            posterHeight = Math.min(height - inset * 2, Math.round(posterWidth * 1.5f))
        }
    }

    @JvmStatic
    fun resultSourceLabel(site: Cms.Site?): String {
        return KinoDetailAllSourceSearchSupport.resultSourceLabel(site)
    }

    @JvmStatic
    fun resultMeta(video: Cms.Video?): String {
        if (video == null) return ""
        return KinoDetailAllSourceSearchSupport.resultMeta(video)
    }

    @JvmStatic
    fun formatPopupStatus(
        finished: Int,
        total: Int,
        matchedSources: Int,
        totalHits: Int,
    ): String {
        return KinoDetailAllSourceSearchSupport.formatPopupStatus(
            finished,
            total,
            matchedSources,
            totalHits,
        )
    }

    @JvmStatic
    fun show(
        a: MainActivity?,
        rawTitle: String?,
        callback: OnResultSelected?,
    ): Dialog? {
        if (a == null || a.isFinishing) return null
        val query = cleanPopupSearchQuery(rawTitle)
        if (query.isEmpty()) {
            a.toast("缺少片名，无法发起全源搜索")
            return null
        }
        if (a.isTvDevice()) {
            return com.poixtig.kino.compose.KinoComposeAllSourceSearchModal.show(
                a,
                query,
                callback,
            )
        }
        return PopupSession(a, query, callback).show()
    }

    private class PopupSession(
        val a: MainActivity,
        val query: String,
        val callback: OnResultSelected?,
    ) {
        val pageTicket: Int = a.generation
        val searchContext = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        val artworkScope: Int = ImageLoader.newScope()

        var dialog: Dialog? = null
        var focusToken: TvDialogFocusCoordinator.Token? = null
        var activeSearchGroup: String = ""
        var activeFilter: String = ""
        var closed: Boolean = false
        var navigatedToResult: Boolean = false
        var userMovedFocus: Boolean = false
        var initialCardFocused: Boolean = false
        var searchSerial: Int = 0
        var sourceCount: Int = 0
        var finished: Int = 0
        var matched: Int = 0
        var columns: Int = 5
        lateinit var cardSize: ResultCardSize

        val allAvailableSites = ArrayList<Cms.Site>()
        val searchSites = ArrayList<Cms.Site>()
        val results = LinkedHashMap<String, GlobalSearchScreen.SourceResult>()
        val filterButtons = LinkedHashMap<String, Button>()
        val rankedBySite = LinkedHashMap<String, MutableList<TvSearchMatcher.Hit>>()
        var rankedResults: List<TvSearchMatcher.Hit>? = null
        var renderedFilter: String? = null

        var coordinator: SearchCoordinator? = null
        var pendingRender: Runnable? = null

        lateinit var headerMeta: TextView
        lateinit var statusView: TextView
        lateinit var groupBtn: Button
        lateinit var closeBtn: Button
        lateinit var filterScroll: HorizontalScrollView
        lateinit var filterRow: LinearLayout
        lateinit var emptyBox: LinearLayout
        lateinit var emptyText: TextView
        lateinit var retryBtn: Button
        lateinit var recycler: RecyclerView
        lateinit var gridLayout: GridLayoutManager
        lateinit var adapter: CompactResultAdapter

        fun alive(): Boolean {
            return !closed &&
                !a.isFinishing &&
                pageTicket == a.generation &&
                searchContext.matches(a.config, a.privateMode, a.engineEpoch)
        }

        fun show(): Dialog {
            val density = Math.max(1f, a.resources.displayMetrics.density)
            val fontScale = Math.max(1f, a.resources.configuration.fontScale)
            val bounds = computeDialogBoundsPx(a.windowWidth(), a.windowHeight())
            val dialogW = bounds[0]
            val dialogH = bounds[1]
            val dialogWDp = dialogW / density
            columns = computePopupColumns(dialogWDp, fontScale)
            val innerPadPx = a.dp(18f)
            val gridContentWidth = dialogW - innerPadPx * 2 - a.dp(4f) * 2
            cardSize = ResultCardSize(gridContentWidth, columns, density, fontScale)

            val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
            dialog = dlg
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dlg.setCancelable(true)
            dlg.setCanceledOnTouchOutside(true)
            dlg.window?.decorView?.tag = "app-dialog"

            val backdrop = FrameLayout(a)
            backdrop.tag = "app-dialog"
            backdrop.setBackgroundColor(0xb804070d.toInt())
            backdrop.isClickable = true
            backdrop.setOnClickListener { dialog?.dismiss() }

            val root = a.vertical()
            root.tag = "detail-all-source-search-dialog"
            root.isClickable = true
            root.clipChildren = false
            root.clipToPadding = false
            root.setPadding(innerPadPx, a.dp(12f), innerPadPx, a.dp(10f))
            val rootBg =
                GradientDrawable().apply {
                    setColor(BG_DIALOG)
                    cornerRadius = a.dp(20f).toFloat()
                    setStroke(Math.max(1, a.dp(1f)), BORDER_DIALOG)
                }
            root.background = rootBg

            // Header with title, result count, source group and close action.
            val header = a.row()
            header.gravity = Gravity.CENTER_VERTICAL
            header.clipChildren = false
            header.clipToPadding = false

            val titleTv = a.text("全源搜索 · $query", 17f, TEXT_PRIMARY)
            titleTv.tag = "popup-search-title"
            titleTv.setTypeface(null, Typeface.BOLD)
            titleTv.isSingleLine = true
            titleTv.ellipsize = TextUtils.TruncateAt.END
            titleTv.includeFontPadding = false
            header.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))

            headerMeta = a.text("搜索中…", 11.5f, TEXT_SECONDARY)
            headerMeta.isSingleLine = true
            headerMeta.includeFontPadding = false
            if (Build.VERSION.SDK_INT >= 21) headerMeta.fontFeatureSettings = "tnum"
            headerMeta.setPadding(a.dp(10f), a.dp(4f), a.dp(10f), a.dp(4f))
            val metaBg =
                GradientDrawable().apply {
                    setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                    setStroke(Math.max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                    cornerRadius = a.dp(12f).toFloat()
                }
            headerMeta.background = metaBg
            val metaLp = LinearLayout.LayoutParams(-2, -2)
            metaLp.leftMargin = a.dp(8f)
            metaLp.rightMargin = a.dp(10f)
            header.addView(headerMeta, metaLp)

            groupBtn = makeHeaderPill("全部聚合 ▾", "popup-search-group") { chooseGroup() }
            val gpLp = LinearLayout.LayoutParams(-2, a.dp(32f))
            gpLp.rightMargin = a.dp(6f)
            header.addView(groupBtn, gpLp)

            closeBtn = makeHeaderPill("✕ 关闭", "popup-search-close") { dialog?.dismiss() }
            header.addView(closeBtn, LinearLayout.LayoutParams(-2, a.dp(32f)))

            root.addView(header, LinearLayout.LayoutParams(-1, -2))

            // 2. Horizontal Source Filter Capsule Rail
            filterScroll = HorizontalScrollView(a)
            filterScroll.tag = "popup-search-filters"
            filterScroll.isHorizontalScrollBarEnabled = false
            filterScroll.clipChildren = true
            filterScroll.clipToPadding = true
            filterRow = a.row()
            filterRow.gravity = Gravity.CENTER_VERTICAL
            filterRow.clipChildren = false
            filterRow.clipToPadding = false
            filterRow.setPadding(a.dp(2f), a.dp(6f), a.dp(8f), a.dp(6f))
            filterScroll.addView(filterRow, FrameLayout.LayoutParams(-2, -2))
            val fsLp = LinearLayout.LayoutParams(-1, a.dp(38f))
            fsLp.topMargin = a.dp(4f)
            root.addView(filterScroll, fsLp)

            // 3. Status Line
            statusView = a.text("正在并发检索全部来源…", 11.5f, TEXT_MUTED)
            statusView.isSingleLine = true
            statusView.ellipsize = TextUtils.TruncateAt.END
            statusView.includeFontPadding = false
            val stLp = LinearLayout.LayoutParams(-1, -2)
            stLp.topMargin = a.dp(2f)
            stLp.bottomMargin = a.dp(4f)
            root.addView(statusView, stLp)

            // 4. Body (Empty / Searching State + Scaled-down Poster Grid)
            val bodyWrap = FrameLayout(a)
            bodyWrap.clipChildren = false
            bodyWrap.clipToPadding = false

            emptyBox = a.vertical()
            emptyBox.gravity = Gravity.CENTER_VERTICAL
            emptyBox.setPadding(a.dp(18f), a.dp(18f), a.dp(18f), a.dp(18f))
            val emptyBg =
                GradientDrawable().apply {
                    setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                    setStroke(Math.max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                    cornerRadius = a.dp(14f).toFloat()
                }
            emptyBox.background = emptyBg
            emptyText = a.text("正在全源并发检索「$query」…", 13.5f, TEXT_SECONDARY)
            emptyText.setLineSpacing(a.dp(3f).toFloat(), 1.12f)
            emptyBox.addView(emptyText, LinearLayout.LayoutParams(-1, -2))

            val emptyActions = a.row()
            emptyActions.gravity = Gravity.CENTER_VERTICAL
            emptyActions.clipChildren = false
            emptyActions.clipToPadding = false
            val eaLp = LinearLayout.LayoutParams(-1, -2)
            eaLp.topMargin = a.dp(12f)
            emptyBox.addView(emptyActions, eaLp)

            retryBtn = makeHeaderPill("重新搜索", "popup-search-retry") { startSearch() }
            retryBtn.visibility = View.GONE
            emptyActions.addView(retryBtn, LinearLayout.LayoutParams(-2, a.dp(36f)))

            bodyWrap.addView(emptyBox, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

            recycler = RecyclerView(a)
            recycler.tag = "popup-search-grid"
            recycler.setHasFixedSize(true)
            recycler.setItemViewCacheSize(8)
            recycler.itemAnimator = null
            recycler.clipToPadding = false
            recycler.clipChildren = true
            recycler.overScrollMode = View.OVER_SCROLL_NEVER
            recycler.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(10f))
            gridLayout = GridLayoutManager(a, columns)
            recycler.layoutManager = gridLayout
            recycler.addItemDecoration(
                object : RecyclerView.ItemDecoration() {
                    override fun getItemOffsets(
                        out: Rect,
                        view: View,
                        parent: RecyclerView,
                        state: RecyclerView.State,
                    ) {
                        val half = cardSize.gap / 2
                        out.set(half, half, cardSize.gap - half, cardSize.gap - half)
                    }
                },
            )
            adapter = CompactResultAdapter()
            recycler.adapter = adapter
            recycler.visibility = View.GONE
            bodyWrap.addView(recycler, FrameLayout.LayoutParams(-1, -1))

            root.addView(bodyWrap, LinearLayout.LayoutParams(-1, 0, 1f))

            val footerHint = a.text("↑↓←→ 选择结果  ·  确认键直达该源详情  ·  返回键关闭弹窗", 11.5f, TEXT_MUTED)
            footerHint.isSingleLine = true
            footerHint.gravity = Gravity.CENTER_HORIZONTAL
            val fhLp = LinearLayout.LayoutParams(-1, -2)
            fhLp.topMargin = a.dp(6f)
            root.addView(footerHint, fhLp)

            backdrop.addView(root, FrameLayout.LayoutParams(dialogW, dialogH, Gravity.CENTER))
            dlg.setContentView(
                backdrop,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            dlg.setOnDismissListener { cleanup() }

            allAvailableSites.clear()
            allAvailableSites.addAll(TvDetailHost.collectUserSearchableSites(a))
            refreshGroupButton()

            focusToken =
                TvDialogFocusCoordinator.captureAndRegister(
                    a,
                    dlg,
                    null,
                    "detail-all-source-search",
                )
            dlg.show()
            val win = dlg.window
            if (win != null) {
                win.decorView.tag = "app-dialog"
                win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                win.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                )
                if (a.isTvDevice()) {
                    @Suppress("DEPRECATION")
                    win.decorView.systemUiVisibility = 5894
                }
            }
            startSearch()
            val initialTab = filterButtons[""]
            TvDialogFocusCoordinator.ensureDialogInitialFocus(dlg, initialTab ?: closeBtn)
            return dlg
        }

        private fun makeHeaderPill(label: String, tag: String, action: (() -> Unit)?): Button {
            val b = Button(a)
            b.text = label
            b.tag = tag
            b.isAllCaps = false
            b.isSingleLine = true
            b.gravity = Gravity.CENTER
            b.includeFontPadding = false
            b.stateListAnimator = null
            b.outlineProvider = null
            b.minWidth = a.dp(56f)
            b.minimumWidth = a.dp(56f)
            b.minHeight = 0
            b.minimumHeight = 0
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            b.setTypeface(null, Typeface.BOLD)
            b.setPadding(a.dp(12f), 0, a.dp(12f), 0)
            val bg =
                GradientDrawable().apply {
                    cornerRadius = a.dp(16f).toFloat()
                    setColor(BG_PILL)
                }
            b.background = bg
            b.setTextColor(TEXT_PRIMARY)
            UiCompat.setDefaultFocusHighlightEnabled(b, false)
            b.isFocusable = true
            b.isFocusableInTouchMode = true
            b.isClickable = true
            b.setOnClickListener {
                if (alive()) action?.invoke()
            }
            b.setOnFocusChangeListener { _, focused ->
                if (focused) userMovedFocus = true
                stylePill(b, focused, b.isSelected)
            }
            b.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && (b === groupBtn || b === closeBtn)) {
                    return@setOnKeyListener focusActiveFilterPill() || focusFirstGridCard()
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP && b === retryBtn) {
                    return@setOnKeyListener focusActiveFilterPill()
                }
                false
            }
            return b
        }

        private fun stylePill(b: Button?, focused: Boolean, selected: Boolean) {
            val bg = b?.background as? GradientDrawable ?: return
            if (focused) {
                bg.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
                bg.setStroke(Math.max(2, a.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
                b.setTextColor(TEXT_ON_LIGHT)
                val sc = if (a.reduced) 1f else 1.025f
                b.animate().scaleX(sc).scaleY(sc).setDuration(if (a.reduced) 0L else 110L).start()
            } else {
                bg.setColor(if (selected) BG_PILL_SELECTED else BG_PILL)
                bg.setStroke(
                    Math.max(1, a.dp(1f)),
                    if (selected) BORDER_PILL_SELECTED else TvDesignTokens.STROKE_HAIRLINE,
                )
                b.setTextColor(if (selected) TEXT_PRIMARY else TEXT_SECONDARY)
                b.animate().scaleX(1f).scaleY(1f).setDuration(if (a.reduced) 0L else 110L).start()
            }
            if (Build.VERSION.SDK_INT >= 21) b.elevation = 0f
        }

        private fun refreshGroupButton() {
            val groups = GlobalSearchScreen.collectSearchableGroups(allAvailableSites)
            if (activeSearchGroup.isNotEmpty() && !groups.contains(activeSearchGroup)) {
                activeSearchGroup = ""
            }
            if (groups.size < 2) {
                activeSearchGroup = ""
                groupBtn.visibility = View.GONE
                return
            }
            groupBtn.visibility = View.VISIBLE
            groupBtn.text = if (activeSearchGroup.isEmpty()) "全部聚合 ▾" else "$activeSearchGroup ▾"
            groupBtn.isSelected = activeSearchGroup.isNotEmpty()
            stylePill(groupBtn, groupBtn.hasFocus(), groupBtn.isSelected)
        }

        private fun chooseGroup() {
            val groups = GlobalSearchScreen.collectSearchableGroups(allAvailableSites)
            if (groups.size < 2) return
            val labels = arrayOfNulls<String>(groups.size + 1)
            labels[0] =
                (if (activeSearchGroup.isEmpty()) "● " else "") +
                    "全部聚合（${allAvailableSites.size}）"
            for (i in groups.indices) {
                val g = groups[i]
                var cnt = 0
                for (s in allAvailableSites) {
                    if (g == SourcePicker.siteGroup(s)) cnt++
                }
                labels[i + 1] = (if (g == activeSearchGroup) "● " else "") + "$g（$cnt）"
            }
            AppDialog.Builder(a)
                .setTitle("选择搜索分组")
                .setItems(labels) { _, which ->
                    val next = if (which <= 0) "" else groups[which - 1]
                    if (next != activeSearchGroup) {
                        activeSearchGroup = next
                        refreshGroupButton()
                        startSearch()
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }

        private fun startSearch() {
            if (!alive()) return
            cancelInFlight()
            val serial = ++searchSerial
            results.clear()
            rankedResults = null
            filterButtons.clear()
            filterRow.removeAllViews()
            activeFilter = ""
            finished = 0
            matched = 0
            initialCardFocused = false
            userMovedFocus = false

            searchSites.clear()
            searchSites.addAll(
                GlobalSearchScreen.filterSitesByGroup(allAvailableSites, activeSearchGroup),
            )
            sourceCount = searchSites.size
            renderSearch()

            if (sourceCount == 0) {
                statusView.text = formatPopupStatus(0, 0, 0, 0)
                headerMeta.text = "0 项"
                emptyText.text = "当前仓库没有可搜索来源，请检查订阅配置。"
                emptyBox.visibility = View.VISIBLE
                recycler.visibility = View.GONE
                retryBtn.visibility = View.GONE
                return
            }

            val threads =
                GlobalSearchScreen.computeEffectiveSearchThreads(
                    a.prefs.getInt(Prefs.SEARCH_THREADS, 8),
                    true,
                    false,
                )
            SearchCoordinator.configureMaxPoolThreads(16)
            SearchCoordinator.configureThreads(threads)
            val rawTimeoutMs =
                Prefs.clampSearchTimeoutSeconds(a.prefs.getInt(Prefs.SEARCH_TIMEOUT, 20)) * 1000L
            val perSourceMs =
                if (sourceCount >= 60) Math.min(7500L, rawTimeoutMs) else Math.min(9500L, rawTimeoutMs)
            val sessionMs =
                SearchCoordinator.computeSessionTimeoutMs(sourceCount, perSourceMs, threads)

            val coord =
                SearchCoordinator(
                    { site, keyword -> searchSingleSite(site, keyword) },
                    { site, videos, outcome ->
                        a.ui.post {
                            if (!alive() || serial != searchSerial) return@post
                            val retained =
                                if (videos == null) emptyList() else ArrayList(videos)
                            if (retained.isNotEmpty()) {
                                rankedResults = null
                            }
                            val eff =
                                if (outcome == SearchCoordinator.Outcome.RESULT && retained.isEmpty()) {
                                    SearchCoordinator.Outcome.EMPTY
                                } else {
                                    outcome
                                }
                            results[site.key] =
                                GlobalSearchScreen.SourceResult(site, retained, eff, null)
                            finished++
                            if (eff == SearchCoordinator.Outcome.RESULT && retained.isNotEmpty()) {
                                matched++
                            }
                            scheduleRender(serial)
                        }
                    },
                    perSourceMs,
                    sessionMs,
                    24,
                )
            coordinator = coord
            coord.start(searchSites, query)
        }

        @Throws(Exception::class)
        private fun searchSingleSite(site: Cms.Site, keyword: String): List<Cms.Video> {
            if (Thread.currentThread().isInterrupted || !alive()) return emptyList()
            val listing = TvNativeCheckClient.fetchPage(a, searchContext, site, keyword, 1)
            if (listing == null || listing.videos == null) return emptyList()
            val videos = ArrayList<Cms.Video>()
            val seen = HashSet<String>()
            for (video in listing.videos) {
                if (TvSearchMatcher.isSourceVideo(video) && seen.add(video.id)) videos.add(video)
            }
            return videos
        }

        private fun scheduleRender(serial: Int) {
            if (pendingRender != null) return
            val runnable = Runnable {
                pendingRender = null
                if (!alive() || serial != searchSerial) return@Runnable
                renderSearch()
            }
            pendingRender = runnable
            a.ui.postDelayed(runnable, 100L)
        }

        private fun renderSearch() {
            val newResults = rankedResults == null
            if (newResults) {
                val ranked = TvSearchMatcher.sourceHits(results.values, "")
                rankedResults = ranked
                rankedBySite.clear()
                for (hit in ranked) {
                    var group = rankedBySite[hit.site.key]
                    if (group == null) {
                        group = ArrayList()
                        rankedBySite[hit.site.key] = group
                    }
                    group.add(hit)
                }
            }
            if (newResults || activeFilter != renderedFilter) renderFilters()
            renderedFilter = activeFilter
            renderResults()
        }

        private fun renderFilters() {
            val allCount = rankedResults?.size ?: 0
            val allBtn = filterButtons[""]
            if (allBtn == null) {
                val created = addFilterPill("", "全部 ($allCount)")
                created.isSelected = activeFilter.isEmpty()
                stylePill(created, created.hasFocus(), created.isSelected)
            } else {
                allBtn.text = "全部 ($allCount)"
                allBtn.isSelected = activeFilter.isEmpty()
                stylePill(allBtn, allBtn.hasFocus(), allBtn.isSelected)
            }

            for (source in results.values) {
                val site = source.site
                val group = rankedBySite[site.key] ?: continue
                val count = group.size
                val cleanBase = SourceDisplayName.format(site.name)
                var baseName = cleanBase.ifEmpty { site.key }
                if (baseName.length > 10) baseName = baseName.substring(0, 10)
                val label = "$baseName ($count)"
                val btn =
                    filterButtons[site.key] ?: addFilterPill(site.key, label)
                if (btn.text != label) btn.text = label
                btn.isSelected = site.key == activeFilter
                stylePill(btn, btn.hasFocus(), btn.isSelected)
            }
        }

        private fun addFilterPill(key: String, label: String): Button {
            val b = Button(a)
            b.text = label
            b.tag = "popup-filter:${key.ifEmpty { "all" }}"
            b.isAllCaps = false
            b.isSingleLine = true
            b.gravity = Gravity.CENTER
            b.includeFontPadding = false
            b.stateListAnimator = null
            b.outlineProvider = null
            b.minWidth = a.dp(54f)
            b.minimumWidth = a.dp(54f)
            b.minHeight = 0
            b.minimumHeight = 0
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            b.setTypeface(null, Typeface.BOLD)
            b.setPadding(a.dp(12f), 0, a.dp(12f), 0)
            val bg =
                GradientDrawable().apply {
                    cornerRadius = a.dp(15f).toFloat()
                    setColor(BG_PILL)
                }
            b.background = bg
            b.setTextColor(TEXT_PRIMARY)
            UiCompat.setDefaultFocusHighlightEnabled(b, false)
            b.isFocusable = true
            b.isFocusableInTouchMode = true
            b.setOnClickListener {
                if (!alive()) return@setOnClickListener
                if (key != activeFilter) {
                    activeFilter = key
                    renderSearch()
                }
            }
            b.setOnFocusChangeListener { _, focused ->
                if (focused) {
                    userMovedFocus = true
                    ensureFilterVisible(b)
                }
                stylePill(b, focused, key == activeFilter)
            }
            b.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    return@setOnKeyListener groupBtn.requestFocus() || closeBtn.requestFocus()
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (focusFirstGridCard()) return@setOnKeyListener true
                    if (retryBtn.visibility == View.VISIBLE) {
                        retryBtn.requestFocus()
                        return@setOnKeyListener true
                    }
                }
                false
            }
            val lp = LinearLayout.LayoutParams(-2, a.dp(30f))
            lp.rightMargin = a.dp(7f)
            filterRow.addView(b, lp)
            filterButtons[key] = b
            return b
        }

        private fun ensureFilterVisible(target: View?) {
            if (target == null) return
            filterScroll.post {
                val tx = Math.max(0, target.left - (filterScroll.width - target.width) / 2)
                filterScroll.smoothScrollTo(tx, 0)
            }
        }

        private fun focusActiveFilterPill(): Boolean {
            val tab = filterButtons[activeFilter] ?: filterButtons[""]
            if (tab != null && tab.isShown) {
                tab.requestFocus()
                return true
            }
            return false
        }

        private fun focusFirstGridCard(): Boolean {
            if (recycler.visibility != View.VISIBLE || adapter.itemCount == 0) return false
            val vh = recycler.findViewHolderForAdapterPosition(0)
            if (vh != null) {
                vh.itemView.requestFocus()
                return true
            }
            recycler.scrollToPosition(0)
            recycler.post {
                if (!alive()) return@post
                recycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
            return true
        }

        private fun renderResults() {
            val ranked = rankedResults ?: emptyList()
            val hits = if (activeFilter.isEmpty()) ranked else (rankedBySite[activeFilter] ?: emptyList())
            val allHitsCount = ranked.size
            statusView.text = formatPopupStatus(finished, sourceCount, matched, allHitsCount)
            headerMeta.text =
                if (finished < sourceCount) {
                    if (allHitsCount > 0) "$allHitsCount 项 · 搜索中" else "搜索中…"
                } else {
                    "$allHitsCount 项"
                }

            if (hits.isEmpty()) {
                recycler.visibility = View.GONE
                emptyBox.visibility = View.VISIBLE
                if (finished < sourceCount) {
                    emptyText.text = "正在搜索「$query」（已完成 $finished/$sourceCount 个来源）…"
                    retryBtn.visibility = View.GONE
                } else {
                    emptyText.text = "当前范围内没有来源返回「$query」的结果。"
                    retryBtn.visibility = View.VISIBLE
                }
                adapter.setItems(emptyList())
                return
            }

            emptyBox.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            adapter.setItems(hits)
            if (!initialCardFocused && !userMovedFocus) {
                initialCardFocused = true
                recycler.post {
                    if (alive() && !userMovedFocus) {
                        focusFirstGridCard()
                    }
                }
            }
        }

        private fun cancelInFlight() {
            pendingRender?.let {
                a.ui.removeCallbacks(it)
                pendingRender = null
            }
            coordinator?.let {
                it.close()
                coordinator = null
            }
        }

        private fun cleanup() {
            if (closed) return
            closed = true
            cancelInFlight()
            ImageLoader.cancelScope(a, artworkScope)
            for (i in 0 until recycler.childCount) {
                ImageLoader.unbindBitmapTarget(recycler.getChildAt(i))
            }
            TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, navigatedToResult)
        }

        private inner class CompactCardHolder(
            card: LinearLayout,
            val cardBg: GradientDrawable,
            val posterImg: ImageView,
            val sourceBadge: TextView,
            val noPoster: TextView,
            val titleView: TextView,
            val metaView: TextView,
        ) : RecyclerView.ViewHolder(card) {
            var bindSeq: Int = 0

            fun applyFocus(focused: Boolean) {
                if (focused) {
                    cardBg.setColor(0xe61a1e29.toInt())
                    cardBg.setStroke(Math.max(2, a.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
                    titleView.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                    val sc = if (a.reduced) 1f else cardSize.focusScale
                    itemView
                        .animate()
                        .scaleX(sc)
                        .scaleY(sc)
                        .setDuration(if (a.reduced) 0L else 115L)
                        .start()
                    if (Build.VERSION.SDK_INT >= 21) itemView.z = 0f
                } else {
                    cardBg.setColor(BG_CARD)
                    cardBg.setStroke(Math.max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                    titleView.setTextColor(TvDesignTokens.TEXT_SECONDARY)
                    itemView
                        .animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(if (a.reduced) 0L else 115L)
                        .start()
                    if (Build.VERSION.SDK_INT >= 21) itemView.z = 0f
                }
            }
        }

        private inner class CompactResultAdapter : RecyclerView.Adapter<CompactCardHolder>() {
            var items: List<TvSearchMatcher.Hit> = emptyList()
                private set

            init {
                setHasStableIds(true)
            }

            private fun hitStableKey(h: TvSearchMatcher.Hit?): String {
                if (h == null) return ""
                val sk = h.site?.key ?: ""
                val vid = h.video?.id ?: ""
                val vt = h.video?.title ?: ""
                return "$sk|$vid|$vt"
            }

            override fun getItemId(position: Int): Long {
                if (position < 0 || position >= items.size) return RecyclerView.NO_ID
                return hitStableKey(items[position]).hashCode().toLong() and 0xffffffffL
            }

            fun setItems(next: List<TvSearchMatcher.Hit>?) {
                val safeNext = if (next == null) emptyList() else ArrayList(next)
                val prev = items
                if (prev.isEmpty() && safeNext.isEmpty()) return
                val diff =
                    DiffUtil.calculateDiff(
                        object : DiffUtil.Callback() {
                            override fun getOldListSize(): Int = prev.size

                            override fun getNewListSize(): Int = safeNext.size

                            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                                return hitStableKey(prev[oldPos]) == hitStableKey(safeNext[newPos])
                            }

                            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                                val aRem = prev[oldPos].video?.remarks ?: ""
                                val bRem = safeNext[newPos].video?.remarks ?: ""
                                return aRem == bRem
                            }
                        },
                        false,
                    )
                items = safeNext
                diff.dispatchUpdatesTo(this)
            }

            override fun getItemCount(): Int = items.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CompactCardHolder {
                val card = a.row()
                card.gravity = Gravity.CENTER_VERTICAL
                card.setPadding(cardSize.inset, cardSize.inset, cardSize.inset, cardSize.inset)
                card.isFocusable = true
                card.isFocusableInTouchMode = true
                card.isClickable = true
                UiCompat.setDefaultFocusHighlightEnabled(card, false)
                val cardBg =
                    GradientDrawable().apply {
                        setColor(BG_CARD)
                        cornerRadius = a.dp(11f).toFloat()
                        setStroke(Math.max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                    }
                card.background = cardBg

                val posterFrame = FrameLayout(a)
                val placeholder =
                    GradientDrawable().apply {
                        setColor(TvDesignTokens.BG_ELEVATED)
                        cornerRadius = a.dp(8f).toFloat()
                    }
                posterFrame.background = placeholder
                if (Build.VERSION.SDK_INT >= 21) {
                    posterFrame.outlineProvider =
                        object : ViewOutlineProvider() {
                            override fun getOutline(v: View, outline: Outline) {
                                outline.setRoundRect(0, 0, v.width, v.height, a.dp(8f).toFloat())
                            }
                        }
                    posterFrame.clipToOutline = true
                }

                posterFrame.tag = "popup-result-art"
                val noPoster = a.text("暂无海报", 9.5f, TEXT_MUTED)
                noPoster.tag = "popup-result-art-fallback"
                noPoster.gravity = Gravity.CENTER
                posterFrame.addView(noPoster, FrameLayout.LayoutParams(-1, -1))
                val posterImg = ImageView(a)
                posterImg.scaleType = ImageView.ScaleType.FIT_CENTER
                posterFrame.addView(posterImg, FrameLayout.LayoutParams(-1, -1))
                card.addView(
                    posterFrame,
                    LinearLayout.LayoutParams(cardSize.posterWidth, cardSize.posterHeight),
                )

                val copy = a.vertical()
                copy.gravity = Gravity.CENTER_VERTICAL
                val copyLp = LinearLayout.LayoutParams(0, -1, 1f)
                copyLp.leftMargin = a.dp(7f)
                card.addView(copy, copyLp)

                val titleTv = a.text("", 13f, TEXT_PRIMARY)
                titleTv.tag = "popup-result-title"
                titleTv.setTypeface(null, Typeface.BOLD)
                titleTv.maxLines = 2
                titleTv.ellipsize = TextUtils.TruncateAt.END
                titleTv.includeFontPadding = false
                copy.addView(titleTv, LinearLayout.LayoutParams(-1, -2))

                val metaTv = a.text("", 10.5f, TEXT_SECONDARY)
                metaTv.tag = "popup-result-meta"
                metaTv.isSingleLine = true
                metaTv.ellipsize = TextUtils.TruncateAt.END
                metaTv.includeFontPadding = false
                val metaLp = LinearLayout.LayoutParams(-1, -2)
                metaLp.topMargin = a.dp(3f)
                copy.addView(metaTv, metaLp)

                val sourceBadge = a.text("", 10.5f, 0xffd1d5db.toInt())
                sourceBadge.tag = "popup-result-source"
                sourceBadge.isSingleLine = true
                sourceBadge.ellipsize = TextUtils.TruncateAt.END
                sourceBadge.includeFontPadding = false
                val srcLp = LinearLayout.LayoutParams(-1, -2)
                srcLp.topMargin = a.dp(2f)
                copy.addView(sourceBadge, srcLp)

                card.layoutParams =
                    RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        cardSize.height,
                    )
                return CompactCardHolder(
                    card,
                    cardBg,
                    posterImg,
                    sourceBadge,
                    noPoster,
                    titleTv,
                    metaTv,
                )
            }

            override fun onBindViewHolder(holder: CompactCardHolder, position: Int) {
                val hit = items[position]
                val site = hit.site
                val video = hit.video
                val seq = ++holder.bindSeq

                holder.itemView.tag = "popup-result:${hit.stableKey()}"
                holder.sourceBadge.text = resultSourceLabel(site)
                holder.titleView.text = video.title ?: ""
                val meta = resultMeta(video)
                holder.metaView.text = meta
                holder.metaView.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
                ImageLoader.unbindBitmapTarget(holder.posterImg)
                val cached =
                    ImageLoader.cachedPosterBitmap(
                        a,
                        video.poster,
                        cardSize.posterWidth,
                        cardSize.posterHeight,
                    )
                holder.noPoster.visibility = if (cached == null) View.VISIBLE else View.GONE
                holder.posterImg.setImageBitmap(cached)
                if (cached == null && !video.poster.isNullOrEmpty()) {
                    ImageLoader.loadPosterBitmap(
                        a,
                        video.poster,
                        cardSize.posterWidth,
                        cardSize.posterHeight,
                        pageTicket,
                        artworkScope,
                        holder.posterImg,
                    ) { bmp ->
                        if (alive() &&
                            holder.bindSeq == seq &&
                            !ImageLoader.isScopeCancelled(artworkScope)
                        ) {
                            holder.posterImg.setImageBitmap(bmp)
                            holder.noPoster.visibility = if (bmp == null) View.VISIBLE else View.GONE
                        }
                    }
                }

                holder.applyFocus(holder.itemView.hasFocus())
                holder.itemView.setOnFocusChangeListener { _, focused ->
                    if (focused) userMovedFocus = true
                    holder.applyFocus(focused)
                }
                holder.itemView.setOnClickListener {
                    if (!alive()) return@setOnClickListener
                    navigatedToResult = true
                    dialog?.dismiss()
                    callback?.onSelected(site, video)
                }
                holder.itemView.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION) return@setOnKeyListener false
                    val col = pos % Math.max(1, columns)
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && pos < columns) {
                        return@setOnKeyListener focusActiveFilterPill()
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && col == 0) {
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                        (col == columns - 1 || pos == items.size - 1)
                    ) {
                        return@setOnKeyListener true
                    }
                    false
                }
            }

            override fun onViewRecycled(holder: CompactCardHolder) {
                super.onViewRecycled(holder)
                holder.bindSeq++
                ImageLoader.unbindBitmapTarget(holder.posterImg)
                holder.posterImg.setImageBitmap(null)
            }
        }
    }
}
