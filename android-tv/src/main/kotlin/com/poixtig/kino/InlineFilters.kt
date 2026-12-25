// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost
import android.graphics.drawable.GradientDrawable

/**
 * Category-scoped TV filter panel: renders all source-advertised (or smart fallback) filter rows in
 * horizontally scrollable tracks with auto-centering D-pad focus, plus inline clear/collapse
 * controls, and folds into a compact summary bar while browsing the poster grid.
 */
internal class InlineFilters(screen: HomeScreen) : LinearLayout(screen.a) {
    @JvmField
    val home: HomeScreen = screen

    @JvmField
    val a: KinoAppHost = screen.a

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
        setPadding(a.dpPx(12f), a.dpPx(8f), a.dpPx(10f), a.dpPx(8f))
        background = filterBg(a, 0x7216161a, 18f)
        visibility = GONE
    }

    fun canShowForCurrentCategory(): Boolean =
        a.isTvMode() &&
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
                    if (hasFocus() && a.asActivity().currentFocus != null) {
                        a.asActivity().currentFocus?.tag?.toString()
                    } else {
                        null
                    }
                clearViews()
                mode = "expanded"
                schema = signature
                setPadding(a.dpPx(12f), a.dpPx(8f), a.dpPx(10f), a.dpPx(8f))
                val panelBg = filterBg(a, TvDesignTokens.SURFACE_GLASS_HIGH, 18f)
                panelBg.setStroke(max(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE)
                background = panelBg

                val header = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
                header.gravity = Gravity.CENTER_VERTICAL
                header.setPadding(a.dpPx(2f), 0, a.dpPx(2f), a.dpPx(6f))
                val badge = filterText(a, 
                    if (remoteBacked) "来源筛选" else "智能筛选",
                    10.5f * home.navScale,
                    TvDesignTokens.TEXT_PRIMARY
                )
                badge.setTypeface(null, Typeface.BOLD)
                badge.isSingleLine = true
                badge.setPadding(a.dpPx(8f), a.dpPx(2.5f), a.dpPx(8f), a.dpPx(2.5f))
                badge.background = filterBg(a, TvDesignTokens.SURFACE_GLASS_MID, 999f).apply {
                    setStroke(max(1, a.dpPx(1f)), TvDesignTokens.STROKE_SPECULAR)
                }
                header.addView(badge, LayoutParams(-2, -2))

                val hint = filterText(a, 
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
            setPadding(a.dpPx(14f), a.dpPx(5f), a.dpPx(8f), a.dpPx(5f))
            val barBg = filterBg(a, TvDesignTokens.SURFACE_GLASS_MID, 16f)
            barBg.setStroke(max(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE)
            background = barBg
            val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            row.tag = "home-filter-summary"
            row.gravity = Gravity.CENTER_VERTICAL
            summaryRow = row

            val label = filterText(a, "", 12f * home.navScale, 0xffefeff2.toInt())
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
            val expandLp = LayoutParams(-2, a.dpPx((30 * home.navScale).roundToInt().toFloat()))
            expandLp.leftMargin = a.dpPx(10f)
            row.addView(expBtn, expandLp)
            expandButton = expBtn

            val rstBtn = actionChip("清空", "home-filter-reset") {
                home.state?.selectedFilters?.clear()
                home.state?.filtersExpanded = false
                home.applyFilters()
            }
            val resetLp = LayoutParams(-2, a.dpPx((30 * home.navScale).roundToInt().toFloat()))
            resetLp.leftMargin = a.dpPx(6f)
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
        val footer = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        footer.gravity = Gravity.CENTER_VERTICAL
        footer.setPadding(a.dpPx((82 * home.navScale).roundToInt().toFloat()), a.dpPx(4f), 0, a.dpPx(2f))
        val clearBtn = actionChip("清空筛选", "home-filter-reset") {
            val stNow = home.state
            if (stNow != null && stNow.selectedFilters.isNotEmpty()) {
                stNow.selectedFilters.clear()
                home.applyFilters()
            }
        }
        val clearLp = LayoutParams(-2, a.dpPx((30 * home.navScale).roundToInt().toFloat()))
        clearLp.rightMargin = a.dpPx(8f)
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
        footer.addView(collapseBtn, LayoutParams(-2, a.dpPx((30 * home.navScale).roundToInt().toFloat())))
        expandedCollapseBtn = collapseBtn
        addView(footer, LayoutParams(-1, -2))
        rows.add(arrayListOf(clearBtn, collapseBtn))
    }

    fun actionChip(label: String, tag: String, action: Runnable): TextView {
        val button = filterText(a, label, 11.5f * home.navScale, 0xfff5f5f7.toInt())
        button.gravity = Gravity.CENTER
        button.isSingleLine = true
        button.includeFontPadding = false
        button.setPadding(a.dpPx(12f), 0, a.dpPx(12f), 0)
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
        val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        row.gravity = Gravity.CENTER_VERTICAL
        val title = filterText(a, def.label, 11.5f * home.navScale, 0xffa1a1aa.toInt())
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        row.addView(title, LayoutParams(a.dpPx((82 * home.navScale).roundToInt().toFloat()), -2))
        val viewport = HorizontalScrollView(a.asActivity())
        viewport.isHorizontalScrollBarEnabled = false
        viewport.overScrollMode = OVER_SCROLL_NEVER
        viewport.isSmoothScrollingEnabled = true
        viewport.isFocusable = false
        val options = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        options.gravity = Gravity.CENTER_VERTICAL
        val line: MutableList<View> = ArrayList()
        rows.add(line)
        for (index in def.choices.indices) {
            val choice = def.choices[index]
            val button = filterText(a, choice.label, 12f * home.navScale, 0xfff5f5f7.toInt())
            button.gravity = Gravity.CENTER
            button.isSingleLine = true
            button.includeFontPadding = false
            button.setPadding(a.dpPx(12f), 0, a.dpPx(12f), 0)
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
                        if (a.isReducedMotion) viewport.scrollTo(targetX, 0)
                        else viewport.smoothScrollTo(targetX, 0)
                    }
                    post { home.wireNavigation() }
                }
            }
            val size = LayoutParams(-2, a.dpPx((32 * home.navScale).roundToInt().toFloat()))
            size.rightMargin = a.dpPx(5f)
            options.addView(button, size)
            line.add(button)
        }
        viewport.addView(options, android.widget.FrameLayout.LayoutParams(-2, -1))
        row.addView(viewport, LayoutParams(0, a.dpPx((38 * home.navScale).roundToInt().toFloat()), 1f))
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

    private fun filterBg(host: KinoAppHost, color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = host.dpPx(radius).toFloat()
        }

    private fun filterText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
