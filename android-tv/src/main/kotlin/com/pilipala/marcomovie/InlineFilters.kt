// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Category-scoped TV filter panel: renders all source-advertised (or smart fallback) filter rows in
 * horizontally scrollable tracks with auto-centering D-pad focus, plus inline clear/collapse
 * controls, and folds into a compact summary bar while browsing the poster grid.
 */
internal class InlineFilters(screen: HomeScreen) : LinearLayout(screen.a) {
    @JvmField
    val home: HomeScreen = screen

    @JvmField
    val a: MainActivity = screen.a

    @JvmField
    val rows: MutableList<MutableList<View>> = ArrayList()

    @JvmField
    val choices: MutableMap<TextView, Array<String>> = LinkedHashMap()

    @JvmField
    var summaryRow: LinearLayout? = null

    @JvmField
    var summaryLabel: TextView? = null

    @JvmField
    var expandButton: TextView? = null

    @JvmField
    var resetButton: TextView? = null

    @JvmField
    var expandedClearBtn: TextView? = null

    @JvmField
    var expandedCollapseBtn: TextView? = null

    @JvmField
    var schema: String = ""

    @JvmField
    var mode: String = "none"

    init {
        orientation = VERTICAL
        tag = "home-inline-filters"
        setPadding(a.dp(12f), a.dp(8f), a.dp(10f), a.dp(8f))
        background = a.bg(0x7216161a, 18f)
        visibility = GONE
    }

    fun canShowForCurrentCategory(): Boolean =
        a.isTvDevice() &&
            home.snapshot != null &&
            !SourceController.isConfigOrNetdiskSite(home.site) &&
            home.state?.category?.isNotEmpty() == true

    fun clearViews() {
        if (hasFocus()) {
            val wasApplying = home.applyingFilters
            home.applyingFilters = true
            try {
                val ft = home.filterToggle
                val safe = if (ft != null && ft.isShown) ft else home.selectedTab()
                safe?.requestFocus()
            } finally {
                home.applyingFilters = wasApplying
            }
        }
        removeAllViews()
        rows.clear()
        choices.clear()
        summaryRow = null
        summaryLabel = null
        expandButton = null
        resetButton = null
        expandedClearBtn = null
        expandedCollapseBtn = null
    }

    fun render() {
        if (!canShowForCurrentCategory()) {
            if (mode != "none") {
                clearViews()
                mode = "none"
                schema = ""
            }
            visibility = GONE
            return
        }
        val st = home.state ?: return
        val definitions = home.filterDefinitions()
        if (st.filtersExpanded) {
            val remoteBacked = VideoFilters.hasRemoteDefinitions(definitions)
            val signature =
                KinoInlineFiltersPolicySupport.buildSchemaSignature(definitions, remoteBacked)
            if (mode != "expanded" || signature != schema) {
                val focus =
                    if (hasFocus() && a.currentFocus != null) {
                        a.currentFocus?.tag?.toString()
                    } else {
                        null
                    }
                clearViews()
                mode = "expanded"
                schema = signature
                setPadding(a.dp(12f), a.dp(8f), a.dp(10f), a.dp(8f))
                val panelBg = a.bg(TvDesignTokens.SURFACE_GLASS_HIGH, 18f)
                panelBg.setStroke(max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                background = panelBg

                val header = a.row()
                header.gravity = Gravity.CENTER_VERTICAL
                header.setPadding(a.dp(2f), 0, a.dp(2f), a.dp(6f))
                val badge = a.text(
                    if (remoteBacked) "来源筛选" else "智能筛选",
                    10.5f * home.navScale,
                    TvDesignTokens.TEXT_PRIMARY
                )
                badge.setTypeface(null, Typeface.BOLD)
                badge.isSingleLine = true
                badge.setPadding(a.dp(8f), a.dp(2.5f), a.dp(8f), a.dp(2.5f))
                badge.background = a.bg(TvDesignTokens.SURFACE_GLASS_MID, 999f).apply {
                    setStroke(max(1, a.dp(1f)), TvDesignTokens.STROKE_SPECULAR)
                }
                header.addView(badge, LayoutParams(-2, -2))

                val hint = a.text(
                    if (remoteBacked) {
                        "  点选下方条件实时刷新 · 片单中连按三次上键回到分类"
                    } else {
                        "  自动匹配子分类或本地资料 · 片单中连按三次上键回到分类"
                    },
                    11f * home.navScale,
                    0xb8cfcfd6.toInt()
                )
                hint.isSingleLine = true
                hint.ellipsize = TextUtils.TruncateAt.END
                header.addView(hint, LayoutParams(0, -2, 1f))
                addView(header, LayoutParams(-1, -2))

                for (def in definitions) addRow(def)
                addExpandedFooterRow()

                if (focus != null && focus.startsWith("home-filter")) {
                    findViewWithTag<View>(focus)?.requestFocus()
                }
            }
            expandedClearBtn?.let { btn ->
                btn.text =
                    if (st.selectedFilters.isEmpty()) {
                        "清空筛选"
                    } else {
                        "清空筛选 (${st.selectedFilters.size})"
                    }
                styleAction(btn)
            }
            expandedCollapseBtn?.let { styleAction(it) }
            visibility = VISIBLE
            for (button in choices.keys) style(button)
            return
        }
        if (st.selectedFilters.isEmpty()) {
            if (mode != "none") {
                clearViews()
                mode = "none"
                schema = ""
            }
            visibility = GONE
            return
        }
        val summary = KinoInlineFiltersPolicySupport.buildSummaryText(
            definitions, st.selectedFilters
        )
        if (mode != "summary" || summaryRow == null) {
            clearViews()
            mode = "summary"
            schema = ""
            setPadding(a.dp(14f), a.dp(5f), a.dp(8f), a.dp(5f))
            val barBg = a.bg(TvDesignTokens.SURFACE_GLASS_MID, 16f)
            barBg.setStroke(max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
            background = barBg
            val row = a.row()
            row.tag = "home-filter-summary"
            row.gravity = Gravity.CENTER_VERTICAL
            summaryRow = row

            val label = a.text("", 12f * home.navScale, 0xffefeff2.toInt())
            label.tag = "home-filter-summary-text"
            label.isSingleLine = true
            label.includeFontPadding = false
            label.ellipsize = TextUtils.TruncateAt.END
            row.addView(label, LayoutParams(0, -2, 1f))
            summaryLabel = label

            val expBtn = actionChip("修改筛选", "home-filter-expand") {
                val wasApplying = home.applyingFilters
                home.applyingFilters = true
                try {
                    home.state?.filtersExpanded = true
                    render()
                    home.updateTabs()
                    home.wireNavigation()
                    firstSelectedChip()?.requestFocus()
                } finally {
                    home.applyingFilters = wasApplying
                }
            }
            val expandLp = LayoutParams(-2, a.dp((30 * home.navScale).roundToInt().toFloat()))
            expandLp.leftMargin = a.dp(10f)
            row.addView(expBtn, expandLp)
            expandButton = expBtn

            val rstBtn = actionChip("清空", "home-filter-reset") {
                home.state?.selectedFilters?.clear()
                home.state?.filtersExpanded = false
                home.applyFilters()
            }
            val resetLp = LayoutParams(-2, a.dp((30 * home.navScale).roundToInt().toFloat()))
            resetLp.leftMargin = a.dp(6f)
            row.addView(rstBtn, resetLp)
            resetButton = rstBtn
            addView(row, LayoutParams(-1, -2))
        }
        summaryLabel?.text = summary
        expandButton?.let { styleAction(it) }
        resetButton?.let { styleAction(it) }
        visibility = VISIBLE
    }

    private fun addExpandedFooterRow() {
        val footer = a.row()
        footer.gravity = Gravity.CENTER_VERTICAL
        footer.setPadding(a.dp((82 * home.navScale).roundToInt().toFloat()), a.dp(4f), 0, a.dp(2f))
        val clearBtn = actionChip("清空筛选", "home-filter-reset") {
            val stNow = home.state
            if (stNow != null && stNow.selectedFilters.isNotEmpty()) {
                stNow.selectedFilters.clear()
                home.applyFilters()
            }
        }
        val clearLp = LayoutParams(-2, a.dp((30 * home.navScale).roundToInt().toFloat()))
        clearLp.rightMargin = a.dp(8f)
        footer.addView(clearBtn, clearLp)
        expandedClearBtn = clearBtn

        val collapseBtn = actionChip("收起筛选", "home-filter-collapse") {
            home.state?.filtersExpanded = false
            render()
            home.updateTabs()
            home.wireNavigation()
            val ft = home.filterToggle
            val fallback = if (ft != null && ft.isShown) ft else home.selectedTab()
            fallback?.requestFocus()
        }
        footer.addView(collapseBtn, LayoutParams(-2, a.dp((30 * home.navScale).roundToInt().toFloat())))
        expandedCollapseBtn = collapseBtn
        addView(footer, LayoutParams(-1, -2))
        rows.add(arrayListOf(clearBtn, collapseBtn))
    }

    fun actionChip(label: String, tag: String, action: Runnable): TextView {
        val button = a.text(label, 11.5f * home.navScale, MainActivity.WHITE)
        button.gravity = Gravity.CENTER
        button.isSingleLine = true
        button.includeFontPadding = false
        button.setPadding(a.dp(12f), 0, a.dp(12f), 0)
        home.focusable(button, tag)
        UiCompat.setDefaultFocusHighlightEnabled(button, false)
        button.setOnClickListener { action.run() }
        button.setOnFocusChangeListener { _, focused ->
            styleAction(button)
            if (focused) post { home.wireNavigation() }
        }
        return button
    }

    fun styleAction(button: TextView) {
        KinoInlineFiltersPolicySupport.styleAction(a, button)
    }

    fun addRow(def: VideoFilters.Definition) {
        val row = a.row()
        row.gravity = Gravity.CENTER_VERTICAL
        val title = a.text(def.label, 11.5f * home.navScale, MainActivity.MUTED)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        row.addView(title, LayoutParams(a.dp((82 * home.navScale).roundToInt().toFloat()), -2))
        val viewport = HorizontalScrollView(a)
        viewport.isHorizontalScrollBarEnabled = false
        viewport.overScrollMode = OVER_SCROLL_NEVER
        viewport.isSmoothScrollingEnabled = true
        viewport.isFocusable = false
        val options = a.row()
        options.gravity = Gravity.CENTER_VERTICAL
        val line: MutableList<View> = ArrayList()
        rows.add(line)
        for (index in def.choices.indices) {
            val choice = def.choices[index]
            val button = a.text(choice.label, 12f * home.navScale, MainActivity.WHITE)
            button.gravity = Gravity.CENTER
            button.isSingleLine = true
            button.includeFontPadding = false
            button.setPadding(a.dp(12f), 0, a.dp(12f), 0)
            home.focusable(button, "home-filter:${def.dimension}:$index")
            UiCompat.setDefaultFocusHighlightEnabled(button, false)
            choices[button] = arrayOf(def.dimension, choice.value)
            button.setOnClickListener {
                val stNow = home.state ?: return@setOnClickListener
                val current = stNow.selectedFilters[def.dimension] ?: ""
                when {
                    choice.value.isEmpty() -> {
                        if (current.isEmpty()) return@setOnClickListener
                        stNow.selectedFilters.remove(def.dimension)
                    }
                    choice.value == current -> {
                        stNow.selectedFilters.remove(def.dimension)
                    }
                    else -> {
                        stNow.selectedFilters[def.dimension] = choice.value
                    }
                }
                home.applyFilters()
            }
            button.setOnFocusChangeListener { _, focused ->
                style(button)
                if (focused) {
                    viewport.post {
                        val vw = viewport.width
                        if (vw <= 0) return@post
                        val targetX = KinoInlineFiltersPolicySupport.computeCenteredScrollTarget(
                            vw, options.width, button.left, button.width
                        )
                        if (a.reduced) viewport.scrollTo(targetX, 0)
                        else viewport.smoothScrollTo(targetX, 0)
                    }
                    post { home.wireNavigation() }
                }
            }
            val size = LayoutParams(-2, a.dp((32 * home.navScale).roundToInt().toFloat()))
            size.rightMargin = a.dp(5f)
            options.addView(button, size)
            line.add(button)
        }
        viewport.addView(options, android.widget.FrameLayout.LayoutParams(-2, -1))
        row.addView(viewport, LayoutParams(0, a.dp((38 * home.navScale).roundToInt().toFloat()), 1f))
        addView(row, LayoutParams(-1, -2))
    }

    fun style(button: TextView) {
        val selected = home.state?.selectedFilters ?: return
        KinoInlineFiltersPolicySupport.styleChoice(
            a, button, choices[button], selected
        )
    }

    fun expanded(): Boolean = visibility == VISIBLE && mode == "expanded" && rows.isNotEmpty()

    fun summaryShown(): Boolean =
        visibility == VISIBLE && mode == "summary" && expandButton != null && resetButton != null

    fun entryChip(rowIndex: Int): View? = KinoInlineFiltersPolicySupport.entryChip(rows, rowIndex)

    fun firstSelectedChip(): View? = KinoInlineFiltersPolicySupport.firstSelectedChip(rows)

    fun nearest(line: List<View>, from: View): View? =
        KinoInlineFiltersPolicySupport.nearest(line, from)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        home.wireNavigation()
    }
}
