// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import java.util.Locale
import java.util.Objects
import java.util.TreeMap
import java.util.regex.Pattern
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Legacy detail helpers retained for [TvDetailHost] episode rendering, related-season aggregation,
 * and shared glass pill controls.
 */
@Deprecated("Prefer TvDetailScreen for UI rendering; retain until TvDetailHost helpers migrate.")
internal object DetailScreen {
    private val TAG_DELIM_PATTERN: Pattern = Pattern.compile("[/,，、\\s]+")
    private val PREFIX_SPLIT_PATTERN: Pattern = Pattern.compile("[\\s:：·—\\-]+")
    private val TITLE_PUNCT_PATTERN: Pattern = Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。]")
    private val LEADING_SEP_PATTERN: Pattern = Pattern.compile("^[\\s:：·—\\-]+")
    private val BRACKET_NOISE_PATTERN: Pattern = Pattern.compile("\\[[^\\]]*\\]|【[^】]*】|\\([^)]*\\)|（[^）]*）")
    private val SEQUEL_SUFFIX_PATTERN: Pattern = Pattern.compile(
        "(?:[\\s:：·\\-—–]+)?(?:第\\s*([0-9一二三四五六七八九十]+)\\s*[部集]|[Pp]art\\s*([0-9]+|[IVX]+)|([2-9])|([ⅡⅢⅣⅤⅥⅦⅧⅨ])|(II|III|IV|VI|VII|VIII|IX))\\s*$",
    )
    private val SUBTITLE_SPLIT_PATTERN: Pattern = Pattern.compile("[:：·—–]|\\s+-\\s+")

    private var lastLineDpadHorizontalMs: Long = 0L

    @JvmStatic
    fun show(a: MainActivity, s: Cms.Site, listing: Cms.Video, ready: Cms.Video?) {
        if (a.redirectListing(s, listing)) return
        PlaybackControls.TV_DRAMA_SPEED_SESSION.onEnterDetailPage(s, ready ?: listing)
        TvDetailHost.show(a, s, listing, ready)
    }

    @JvmStatic
    fun toggleFavorite(a: MainActivity, site: Cms.Site, video: Cms.Video): Boolean =
        KinoDetailGlassButtonSupport.toggleFavorite(a, site, video)

    @JvmStatic
    fun bindFavoriteAction(a: MainActivity, s: Cms.Site, v: Cms.Video, favorite: Button) {
        KinoDetailGlassButtonSupport.bindFavoriteAction(a, s, v, favorite)
    }

    @JvmStatic
    fun glassNavButton(
        a: MainActivity,
        label: String,
        tag: String,
        activeAccent: Boolean,
        action: Runnable,
    ): Button = KinoDetailGlassButtonSupport.glassNavButton(a, label, tag, activeAccent, action)

    @JvmStatic
    fun reuseOrCreatePillDrawable(b: View, cornerRadius: Float): GradientDrawable =
        KinoDetailGlassButtonSupport.reuseOrCreatePillDrawable(b, cornerRadius)

    @JvmStatic
    fun applyButtonFocusScale(a: MainActivity, b: View, targetScale: Float, durationMs: Int) {
        KinoDetailGlassButtonSupport.applyButtonFocusScale(a, b, targetScale, durationMs)
    }

    @JvmStatic
    fun styleGlassButton(a: MainActivity, b: Button, focused: Boolean, activeAccent: Boolean) {
        KinoDetailGlassButtonSupport.styleGlassButton(a, b, focused, activeAccent)
    }

    @JvmStatic
    fun heroPlayButton(a: MainActivity, label: String, tag: String, action: Runnable): Button {
        val btn = a.button(label, tag, action).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
            minWidth = a.dp(240f)
            minimumWidth = a.dp(240f)
            minHeight = a.dp(46f)
            minimumHeight = a.dp(46f)
            setPadding(a.dp(32f), a.dp(9f), a.dp(32f), a.dp(9f))
            clipToOutline = false
            outlineProvider = null
        }
        styleHeroPlayButton(a, btn, false)
        btn.setOnFocusChangeListener { _, focused -> styleHeroPlayButton(a, btn, focused) }
        btn.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val height = bottom - top
            val bg = btn.background
            if (height > 0 && bg is GradientDrawable) bg.cornerRadius = height / 2f
        }
        return btn
    }

    @JvmStatic
    fun styleHeroPlayButton(a: MainActivity, b: Button, focused: Boolean) {
        val existingBg = b.background is GradientDrawable
        val padL = if (b.paddingLeft > 0) b.paddingLeft else a.dp(24f)
        val padT = if (b.paddingTop >= 0) b.paddingTop else a.dp(9f)
        val padR = if (b.paddingRight > 0) b.paddingRight else a.dp(24f)
        val padB = if (b.paddingBottom >= 0) b.paddingBottom else a.dp(9f)
        val h = if (b.height > 0) b.height else b.minimumHeight
        val drawable = reuseOrCreatePillDrawable(b, if (h > 0) h / 2f else a.dp(23f).toFloat())
        if (focused) {
            drawable.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
            drawable.setStroke(max(2, a.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
            b.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
            applyButtonFocusScale(a, b, if (a.reduced) 1f else TvDesignTokens.PILL_FOCUS_SCALE, 130)
        } else {
            drawable.setColor(TvDesignTokens.SURFACE_GLASS_MID)
            drawable.setStroke(max(1, a.dp(1.5f)), TvDesignTokens.STROKE_SPECULAR)
            b.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            applyButtonFocusScale(a, b, 1f, 130)
        }
        if (Build.VERSION.SDK_INT >= 21) b.elevation = 0f
        if (!existingBg) b.setPadding(padL, padT, padR, padB)
    }

    @JvmStatic
    fun collectMetaPills(v: Cms.Video): List<String> {
        val out = ArrayList<String>()
        if (!v.year.isNullOrBlank()) out.add(v.year.trim())
        if (!v.area.isNullOrBlank()) out.add(v.area.trim())
        if (!v.tag.isNullOrBlank()) {
            var tagCount = 0
            for (token in TAG_DELIM_PATTERN.split(v.tag)) {
                val cleaned = token.trim()
                if (cleaned.isNotEmpty() && !out.contains(cleaned)) {
                    out.add(cleaned)
                    if (++tagCount >= 3) break
                }
            }
        }
        when {
            !v.remarks.isNullOrBlank() -> out.add(v.remarks.trim())
            v.lines.isNotEmpty() && v.lines[0].episodes.isNotEmpty() -> out.add("共 ${v.lines[0].episodes.size} 集")
        }
        return out
    }

    @JvmStatic
    fun makeGlassMetaPill(a: MainActivity, text: String): TextView =
        a.text(text, 14f, 0xf0ffffff.toInt()).apply {
            isSingleLine = true
            setPadding(a.dp(11f), a.dp(4f), a.dp(11f), a.dp(4f))
            background = GradientDrawable().apply {
                cornerRadius = a.dp(8f).toFloat()
                setColor(0x521e1e22)
                setStroke(max(1, a.dp(1f)), 0x33ffffff)
            }
        }

    @JvmStatic
    fun buildFullSynopsisMessage(v: Cms.Video): String = buildString {
        if (!v.director.isNullOrBlank()) append("导演：").append(v.director.trim()).append('\n')
        if (!v.actor.isNullOrBlank()) append("主演：").append(v.actor.trim()).append('\n')
        if (isNotEmpty()) append('\n')
        append(v.description?.trim() ?: "")
    }

    @JvmStatic
    fun styleAppleShelfPill(a: MainActivity, b: Button, focused: Boolean, selected: Boolean) {
        val existingBg = b.background is GradientDrawable
        val drawable = reuseOrCreatePillDrawable(b, a.dp(19f).toFloat())
        val weakGpu = TvGlassTier.isWeakTvGpu()
        when {
            focused -> {
                drawable.setColor(TvTheme.FOCUS)
                drawable.setStroke(max(2, a.dp(2f)), TvTheme.FOCUS_STROKE)
                b.setTextColor(TvTheme.FOCUS_TEXT)
                if (!weakGpu) b.setTypeface(null, Typeface.BOLD)
                applyButtonFocusScale(a, b, if (a.reduced) 1f else 1.05f, 130)
            }
            selected -> {
                drawable.setColor(TvDesignTokens.SELECTED_UNFOCUSED)
                drawable.setStroke(max(1, a.dp(1.5f)), TvDesignTokens.SELECTED_UNFOCUSED_STROKE)
                b.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                if (!weakGpu) b.setTypeface(null, Typeface.BOLD)
                applyButtonFocusScale(a, b, 1f, 130)
            }
            else -> {
                drawable.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                drawable.setStroke(max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                b.setTextColor(TvDesignTokens.TEXT_SECONDARY)
                if (!weakGpu) b.setTypeface(null, Typeface.NORMAL)
                applyButtonFocusScale(a, b, 1f, 130)
            }
        }
        if (!existingBg) {
            if (weakGpu) b.setTypeface(null, Typeface.BOLD)
            b.setPadding(a.dp(16f), a.dp(7f), a.dp(16f), a.dp(7f))
        }
    }

    @JvmStatic
    fun makeCompactShelfAction(
        a: MainActivity,
        label: String,
        tag: String,
        active: Boolean,
        action: Runnable,
    ): Button {
        val btn = a.button(label, tag, action).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            minWidth = 0
            minimumWidth = 0
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minHeight = a.dp(34f)
            minimumHeight = a.dp(34f)
            isSelected = active
        }
        styleAppleShelfPill(a, btn, false, active)
        btn.setOnFocusChangeListener { _, focused -> styleAppleShelfPill(a, btn, focused, btn.isSelected) }
        return btn
    }

    @JvmStatic
    fun renderEpisodes(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video?,
        lineIndex: Int,
        page: Int,
        panel: LinearLayout,
        focusTag: String?,
    ) {
        panel.removeAllViews()
        if (video == null || video.lines.isNullOrEmpty()) {
            panel.addView(a.text("当前内容没有可选择的剧集。", 15f, MainActivity.MUTED))
            return
        }
        val activeLineIdx = lineIndex.coerceIn(0, video.lines.size - 1)
        val line = video.lines[activeLineIdx]
        if (line == null || line.episodes.isNullOrEmpty()) {
            panel.addView(a.text("当前线路暂无可播放剧集。", 15f, MainActivity.MUTED))
            return
        }

        val lineName = line.name ?: ""
        val override = SeriesScrapeStore.load(a, site?.key ?: "", video.id ?: "", video.title ?: "")
        val scrapedLine = TvSeriesScraper.scrapeLine(video.title ?: "", lineName, line.episodes, override)
        val descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false)
        val sortByScraped = if (override != null && override.sortPreferenceExplicit) {
            override.sortByScrapedEpisode
        } else {
            scrapedLine.sourceOrderScrambled
        }
        val hideSpecials = override != null && override.hideSpecials
        val hasScrapeOrder = override != null || scrapedLine.sourceOrderScrambled
        val orderedIndices = scrapedLine.orderedIndices(sortByScraped, hideSpecials, descending)
        val totalEpisodes = orderedIndices.size
        val boundPage = EpisodeSelection.boundPage(page, totalEpisodes)
        a.current?.selection?.select(lineName, boundPage, totalEpisodes)

        val bookmark = a.watchHistory().firstOrNull { entry ->
            entry != null && site != null && entry.site == site.key && entry.id == video.id
        }
        val bookmarkedEp = if (bookmark != null && lineName == bookmark.line) bookmark.episode else ""

        addLineSelectorSection(a, site, video, activeLineIdx, panel)

        val divider = View(a).apply { setBackgroundColor(0x1affffff) }
        panel.addView(
            divider,
            LinearLayout.LayoutParams(-1, max(1, a.dp(1f))).apply {
                topMargin = a.dp(4f)
                bottomMargin = a.dp(14f)
            },
        )

        val (scrapeBtn, orderBtn) = addEpisodeHeaderRow(
            a, site, video, line, activeLineIdx, scrapedLine, override, totalEpisodes, sortByScraped, descending, panel,
        )

        val pageSize = EpisodeSelection.pageSizeFor(totalEpisodes)
        val startIdx = boundPage * pageSize
        val endIdx = min(startIdx + pageSize, totalEpisodes)
        if (totalEpisodes > pageSize) {
            addEpisodeRangeBar(a, site, video, line, activeLineIdx, scrapedLine, orderedIndices, boundPage, pageSize, endIdx, totalEpisodes, panel)
        }

        var innerW = panel.width - panel.paddingLeft - panel.paddingRight
        if (innerW <= 0) innerW = a.windowWidth() - a.dp(96f)
        val compactGrid = TvCompactEpisodeGrid.forPage(a, scrapedLine, orderedIndices, startIdx, endIdx, hasScrapeOrder)
        val columns = compactGrid?.columns ?: episodeColumns(a, innerW)
        val renderToken = Any()
        panel.tag = renderToken

        val cellContainer = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        panel.addView(cellContainer, LinearLayout.LayoutParams(-1, -2))
        if (compactGrid == null) {
            cellContainer.addOnLayoutChangeListener { view, left, _, right, _, oldLeft, _, oldRight, _ ->
                val newW = right - left
                if (newW <= 0 || newW == oldRight - oldLeft || episodeColumns(a, newW) == columns) {
                    return@addOnLayoutChangeListener
                }
                view.post {
                    if (panel.tag !== renderToken || !view.isAttachedToWindow || episodeColumns(a, view.width) == columns) {
                        return@post
                    }
                    val focusedTag = panel.findFocus()?.tag as? String
                    renderEpisodes(a, site, video, activeLineIdx, boundPage, panel, focusedTag)
                    val target = focusedTag?.let { panel.findViewWithTag<View>(it) }
                    if (target != null && !target.hasFocus()) target.requestFocus()
                }
            }
        }

        appendEpisodeCells(
            a, site, video, line, scrapedLine, orderedIndices, hasScrapeOrder, bookmarkedEp,
            startIdx, endIdx, columns, compactGrid, cellContainer, panel, renderToken, a.generation, focusTag,
        )

        when {
            focusTag == "episodes-order" -> orderBtn.requestFocus()
            focusTag == "episodes-scrape" -> scrapeBtn.requestFocus()
            focusTag != null && focusTag.startsWith("episodes-range:") -> {
                panel.findViewWithTag<View>(focusTag)?.requestFocus()
            }
        }
    }

    private fun addLineSelectorSection(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        activeLineIdx: Int,
        panel: LinearLayout,
    ) {
        val header = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, a.dp(2f), 0, a.dp(10f))
        }
        header.addView(a.text("播放线路", 15f, 0xfff5f5f7.toInt()).apply { setTypeface(null, Typeface.BOLD) })
        header.addView(a.text("  ${video.lines.size} 条线路", 14f, 0x8cebebf5.toInt()), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(
            makeCompactShelfAction(a, "默认线路", "line-preferred", false) {
                SourcePreferences.chooseLine(a, video) {
                    val idx = SourcePreferences.lineIndex(a, video)
                    renderEpisodes(a, site, video, idx, 0, panel, null)
                    syncDetailCaption(a, video, idx)
                    panel.findViewWithTag<View>("detail-line:$idx")?.requestFocus()
                }
            },
        )
        panel.addView(header, LinearLayout.LayoutParams(-1, -2))

        val flow = CategoryFlow(a) {}.apply {
            tag = "detail-line-buttons"
            clipChildren = false
            clipToPadding = false
            setPadding(0, a.dp(2f), 0, a.dp(10f))
        }
        panel.addView(flow, LinearLayout.LayoutParams(-1, -2))

        for (i in video.lines.indices) {
            val candLine = video.lines[i] ?: continue
            val isSelected = i == activeLineIdx
            val candName = candLine.name ?: ""
            val badges = MediaBadgeView.extractForLineOnly(a, candLine, null)
            val spec = MediaBadges.formatDotJoined(badges, MediaBadgeView.LINE_PICKER_MAX_BADGES)
            val baseLabel = if (spec.isEmpty()) candName else "$candName · $spec"

            val btn = a.button(if (isSelected) "● $baseLabel" else baseLabel, "detail-line:$i") {
                renderEpisodes(a, site, video, i, 0, panel, null)
                syncDetailCaption(a, video, i)
                syncHeroSpecBadges(a, video, i)
                panel.findViewWithTag<View>("detail-line:$i")?.requestFocus()
            }.apply {
                this.isSelected = isSelected
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                minWidth = 0
                minimumWidth = 0
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                minHeight = a.dp(36f)
                minimumHeight = a.dp(36f)
            }
            styleAppleShelfPill(a, btn, false, isSelected)
            btn.setOnKeyListener { view, keyCode, event ->
                FocusMotion.key(a, view, keyCode, event)
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    lastLineDpadHorizontalMs = SystemClock.uptimeMillis()
                }
                false
            }
            btn.setOnFocusChangeListener { _, focused ->
                styleAppleShelfPill(a, btn, focused, isSelected)
                if (focused && a.isTvDevice() && !isSelected &&
                    SystemClock.uptimeMillis() - lastLineDpadHorizontalMs < 350L
                ) {
                    btn.postDelayed(
                        {
                            if (btn.hasFocus() && UiCompat.isAttached(btn) && !isSelected) btn.performClick()
                        },
                        120L,
                    )
                }
            }
            flow.addView(btn)
        }
    }

    private fun syncDetailCaption(a: MainActivity, video: Cms.Video, lineIdx: Int) {
        val captionView = a.root?.findViewWithTag<View>("detail-episode-file") as? TextView ?: return
        val targetLine = video.lines.getOrNull(lineIdx) ?: return
        val firstEp = targetLine.episodes.firstOrNull() ?: return
        val caption = TvDetailScreen.formatEpisodeFileCaption(targetLine, firstEp)
        captionView.text = caption
        captionView.visibility = if (caption.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun syncHeroSpecBadges(a: MainActivity, video: Cms.Video, lineIdx: Int) {
        val heroRow = a.root?.findViewWithTag<View>("detail-spec-badges") as? ViewGroup ?: return
        val targetLine = video.lines.getOrNull(lineIdx) ?: return
        heroRow.removeAllViews()
        val specs = MediaBadgeView.extractForHero(a, video.remarks, targetLine, null)
        val count = KinoObsidianBadges.populateSpecsIntoRow(a, heroRow, specs, MediaBadgeView.HERO_MAX_BADGES, a.dp(22f))
        heroRow.visibility = if (count > 0) View.VISIBLE else View.GONE
    }

    private fun addEpisodeHeaderRow(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        line: Cms.Line,
        lineIdx: Int,
        scrapedLine: TvSeriesScraper.ScrapedLine,
        override: SeriesScrapeStore.OverrideRecord?,
        totalEpisodes: Int,
        sortByScraped: Boolean,
        descending: Boolean,
        panel: LinearLayout,
    ): Pair<Button, Button> {
        val row = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, a.dp(10f))
        }
        row.addView(a.text("选集", 16f, 0xfff5f5f7.toInt()).apply { setTypeface(null, Typeface.BOLD) })
        val metaText = buildString {
            append("   共 ").append(totalEpisodes).append(if (scrapedLine.isVarietyLine) " 期" else " 集")
            if (sortByScraped) append(" · 已刮削排序")
            if (override != null && override.preferRawEpisodeNames) append(" · 原始名")
            if (override != null && override.episodeOffset != 0) {
                append(" · 偏移").append(if (override.episodeOffset > 0) "+" else "").append(override.episodeOffset)
            }
        }
        row.addView(a.text(metaText, 12.5f, 0x94ebebf5.toInt()), LinearLayout.LayoutParams(0, -2, 1f))

        val scrapeBtn = makeCompactShelfAction(a, "剧集刮削", "episodes-scrape", override != null) {
            TvSeriesScrapeDialog.show(a, site, video, line) {
                renderEpisodes(a, site, video, lineIdx, 0, panel, "episodes-scrape")
            }
        }
        row.addView(scrapeBtn, LinearLayout.LayoutParams(-2, a.dp(34f)).apply { rightMargin = a.dp(8f) })

        val orderBtn = makeCompactShelfAction(a, if (descending) "↓ 倒序" else "↑ 正序", "episodes-order", descending) {
            a.prefs.edit().putBoolean(Prefs.EPISODES_DESCENDING, !descending).apply()
            renderEpisodes(a, site, video, lineIdx, 0, panel, "episodes-order")
        }.apply {
            contentDescription = "选集排序：" + if (descending) "倒序，点击改为正序" else "正序，点击改为倒序"
        }
        row.addView(orderBtn)
        panel.addView(row, LinearLayout.LayoutParams(-1, -2))
        return scrapeBtn to orderBtn
    }

    private fun addEpisodeRangeBar(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        line: Cms.Line,
        lineIdx: Int,
        scrapedLine: TvSeriesScraper.ScrapedLine,
        orderedIndices: List<Int>,
        currentPage: Int,
        pageSize: Int,
        currentEnd: Int,
        totalEpisodes: Int,
        panel: LinearLayout,
    ) {
        val scroll = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
        }
        val row = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, a.dp(2f), 0, a.dp(12f))
        }
        val lineName = line.name ?: ""
        val pageCount = EpisodeSelection.pageCountFor(totalEpisodes)

        for (p in 0 until pageCount) {
            val segStart = p * pageSize
            val segEnd = min((p + 1) * pageSize, totalEpisodes)
            val segLabel = TvSeriesScraper.formatRangeLabel(scrapedLine, orderedIndices, segStart, segEnd)
            val segBtn = makeCompactShelfAction(a, segLabel, "episodes-range:$p", p == currentPage) {
                renderEpisodes(a, site, video, lineIdx, p, panel, "episodes-range:$p")
            }
            val lp = LinearLayout.LayoutParams(-2, a.dp(34f))
            if (p > 0) lp.leftMargin = a.dp(8f)
            row.addView(segBtn, lp)
        }
        if (currentPage > 0) {
            val prevBtn = makeCompactShelfAction(a, "‹ 上一组", "episodes-previous", false) {
                renderEpisodes(a, site, video, lineIdx, currentPage - 1, panel, null)
            }
            row.addView(prevBtn, LinearLayout.LayoutParams(-2, a.dp(34f)).apply { leftMargin = a.dp(10f) })
        }
        if (currentEnd < totalEpisodes) {
            val nextBtn = makeCompactShelfAction(a, "下一组 ›", "episodes-next", false) {
                renderEpisodes(a, site, video, lineIdx, currentPage + 1, panel, null)
                val nextOrig = orderedIndices[currentEnd]
                panel.findViewWithTag<View>("episode:${line.name}:$nextOrig")?.requestFocus()
            }
            row.addView(nextBtn, LinearLayout.LayoutParams(-2, a.dp(34f)).apply { leftMargin = a.dp(8f) })
        }
        val jumpBtn = makeCompactShelfAction(a, "跳组选集", "episodes-all", false) {
            val labels = Array<String?>(pageCount) { idx ->
                "${idx * pageSize + 1} – ${min((idx + 1) * pageSize, totalEpisodes)}"
            }
            AppDialog.Builder(a)
                .setTitle("跳到选集分组")
                .setItems(labels) { _, chosen ->
                    renderEpisodes(a, site, video, lineIdx, chosen, panel, "episode:$lineName:${orderedIndices[chosen * pageSize]}")
                }
                .setNegativeButton("取消", null)
                .show()
        }
        row.addView(jumpBtn, LinearLayout.LayoutParams(-2, a.dp(34f)).apply { leftMargin = a.dp(8f) })
        scroll.addView(row, FrameLayout.LayoutParams(-2, -2))
        panel.addView(scroll, LinearLayout.LayoutParams(-1, -2))
    }

    @JvmStatic
    fun episodeColumns(host: MainActivity, innerWidthPx: Int): Int {
        val dm = host.resources.displayMetrics
        val summaryPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TvEpisodeFocusCard.SUMMARY_SP, dm)
        return computeColumnsPerRow(innerWidthPx, dm.density, summaryPx)
    }

    @JvmStatic
    fun computeColumnsPerRow(innerWidthPx: Int, density: Float, summaryPx: Float): Int {
        val minCard = max((148 * density).roundToInt(), (16 * density).roundToInt() + ceil(10 * summaryPx).toInt())
        val gap = 2 * (5 * density).roundToInt()
        return ((max(0, innerWidthPx) + gap) / max(1, minCard + gap)).coerceIn(1, 5)
    }

    @JvmStatic
    fun episodeCard(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        line: Cms.Line,
        originalIndex: Int,
        episode: Cms.Episode,
        scraped: TvSeriesScraper.ScrapedEpisode?,
        scrapedOrder: Boolean,
        bookmarkedEpisode: String?,
        inPicker: Boolean,
        compact: TvCompactEpisodeGrid?,
        onFocus: View.OnFocusChangeListener?,
    ): View {
        val bookmarked = !bookmarkedEpisode.isNullOrEmpty() && bookmarkedEpisode == episode.name
        val parts = TvSeriesScraper.formatGridEpisodeCardParts(scraped, compact != null && bookmarked, scrapedOrder)
        val lineName = line.name ?: ""
        val tag = "episode:$lineName:$originalIndex"
        val playAction = Runnable {
            if (inPicker) TvDialogFocusCoordinator.safeDismiss(a.appDialog)
            val controls = a.playbackControls
            if (inPicker && controls != null && controls.video === video && a.playbackLayer != null) {
                PlaybackControls.markSleepTimerInPlaceSwitch()
                a.changeEpisode(site, video, line, episode, 0)
            } else {
                a.resumeAt = 0
                a.resolvePlayer(site, video, line, episode)
            }
        }
        val view: View = if (compact != null) {
            compact.button(a, tag, episode.name, parts, bookmarked, playAction)
        } else {
            TvEpisodeFocusCard(a, site, video, line).apply {
                val badge = buildString {
                    if (bookmarked) append("上次观看")
                    if (parts[1].isNotEmpty()) {
                        if (isNotEmpty()) append(" · ")
                        append(parts[1])
                    }
                }
                this.tag = tag
                bindEpisode(episode, scraped, parts[0], badge)
                setOnClickListener { playAction.run() }
            }
        }
        view.id = View.generateViewId()
        view.setOnFocusChangeListener { v, focused ->
            if (compact != null) TvCompactEpisodeGrid.style(a, v as Button, parts, focused, bookmarked)
            if (focused) {
                a.current?.let { cur ->
                    cur.focus = view.tag as String
                    cur.episodeFocus = originalIndex
                    cur.episodeFocusLine = lineName
                }
            }
            onFocus?.onFocusChange(v, focused)
        }
        return view
    }

    internal class EqualHeightEpisodeRow(a: MainActivity) : LinearLayout(a) {
        private var uniformCardHeightPx = 0

        init {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.TOP
            clipChildren = false
            clipToPadding = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            var tallest = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility != GONE && (child is TvEpisodeFocusCard || child is Button)) {
                    tallest = max(tallest, child.measuredHeight)
                }
            }
            uniformCardHeightPx = tallest
            if (tallest <= 0) return

            var maxSpan = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                if (child.measuredHeight != tallest) {
                    child.measure(
                        MeasureSpec.makeMeasureSpec(max(0, child.measuredWidth), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(tallest, MeasureSpec.EXACTLY),
                    )
                }
                val lp = child.layoutParams as? MarginLayoutParams
                val margins = if (lp != null) lp.topMargin + lp.bottomMargin else 0
                maxSpan = max(maxSpan, tallest + margins)
            }
            setMeasuredDimension(measuredWidth, resolveSize(maxSpan + paddingTop + paddingBottom, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val cardH = uniformCardHeightPx
            var cursorX = paddingLeft
            val topBase = paddingTop
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val lp = child.layoutParams as? MarginLayoutParams
                val ml = lp?.leftMargin ?: 0
                val mt = lp?.topMargin ?: 0
                val mr = lp?.rightMargin ?: 0
                val w = max(0, child.measuredWidth)
                val h = if (cardH > 0) cardH else child.measuredHeight
                cursorX += ml
                child.layout(cursorX, topBase + mt, cursorX + w, topBase + mt + h)
                cursorX += w + mr
            }
        }
    }

    @JvmStatic
    fun appendEpisodeCells(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        line: Cms.Line,
        scrapedLine: TvSeriesScraper.ScrapedLine,
        orderedIndices: List<Int>,
        hasOverrideOrScrambled: Boolean,
        bookmarkedEpisode: String?,
        start: Int,
        end: Int,
        columns: Int,
        compact: TvCompactEpisodeGrid?,
        cells: LinearLayout,
        panel: LinearLayout,
        token: Any,
        ticket: Int,
        focusTag: String?,
    ) {
        if (ticket != a.generation || panel.tag !== token) return
        var stop = min(end, start + columns * 4)
        if (focusTag != null && focusTag.startsWith("episode:")) {
            for (i in stop until end) {
                if (focusTag == "episode:${line.name}:${orderedIndices[i]}") {
                    stop = min(end, start + ((i - start) / columns + 1) * columns)
                    break
                }
            }
        }

        var currentRow: LinearLayout? = null
        val inPicker = panel is TvEpisodePickerView.Grid
        for (i in start until stop) {
            val col = (i - start) % columns
            if (col == 0) {
                currentRow = EqualHeightEpisodeRow(a)
                cells.addView(currentRow, LinearLayout.LayoutParams(-1, -2))
            }
            val origIdx = orderedIndices[i]
            val card = episodeCard(
                a, site, video, line, origIdx, line.episodes[origIdx], scrapedLine.atSourceIndex(origIdx),
                hasOverrideOrScrambled, bookmarkedEpisode, inPicker, compact, null,
            )
            val cellLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(if (col == 0) 0 else a.dp(5f), a.dp(5f), if (col == columns - 1) 0 else a.dp(5f), a.dp(6f))
            }
            currentRow?.addView(card, cellLp)
            if (focusTag != null && focusTag == card.tag) card.requestFocus()
        }

        if (currentRow != null) {
            val remainder = (stop - start) % columns
            if (remainder > 0) {
                for (col in remainder until columns) {
                    val spacerLp = LinearLayout.LayoutParams(0, 1, 1f).apply {
                        setMargins(if (col == 0) 0 else a.dp(5f), a.dp(5f), if (col == columns - 1) 0 else a.dp(5f), a.dp(6f))
                    }
                    currentRow.addView(View(a), spacerLp)
                }
            }
        }

        if (stop < end) {
            val nextStart = stop
            cells.postOnAnimation {
                appendEpisodeCells(
                    a, site, video, line, scrapedLine, orderedIndices, hasOverrideOrScrambled, bookmarkedEpisode,
                    nextStart, end, columns, compact, cells, panel, token, ticket, focusTag,
                )
            }
        } else if (!panel.hasFocus() && a.current?.focus?.startsWith("episode:") == true) {
            val activeFocus = a.currentFocus
            val activeTag = activeFocus?.tag
            if (activeFocus == null || activeTag == "detail-play" || activeTag == "detail-back") {
                a.current?.focus?.let { tag -> panel.findViewWithTag<View>(tag)?.requestFocus() }
            }
        }
    }

    internal class RelatedSeasons(
        @JvmField val currentSeasonNumber: Int,
        @JvmField val seasonNumbers: List<Int>?,
        @JvmField val videosBySeason: Map<Int, Cms.Video>,
        @JvmField val labelsBySeason: Map<Int, String>,
        @JvmField val isMovieSeries: Boolean = false,
    ) {
        fun count(): Int = seasonNumbers?.size ?: 0
    }

    @JvmStatic
    fun extractMainSeriesPrefix(title: String?): String {
        val trimmed = title?.trim() ?: return ""
        if (trimmed.isEmpty()) return ""
        val parts = PREFIX_SPLIT_PATTERN.split(trimmed, 2)
        if (parts.size >= 2 && parts[0].trim().length >= 2) return parts[0].trim()
        return trimmed
    }

    private fun canonicalSeasonKey(raw: String?): String =
        if (raw == null) "" else TITLE_PUNCT_PATTERN.matcher(raw.lowercase(Locale.ROOT)).replaceAll("").trim()

    private fun extractArcSubtitle(fullTitle: String?, prefix: String?): String {
        var text = fullTitle?.trim() ?: return ""
        if (!prefix.isNullOrEmpty() && text.startsWith(prefix)) {
            text = LEADING_SEP_PATTERN.matcher(text.substring(prefix.length).trim()).replaceFirst("").trim()
        }
        return text
    }

    @JvmStatic
    fun aggregateRelatedSeasons(
        currentVideo: Cms.Video?,
        candidates: List<Cms.Video>?,
        tmdbSpans: List<TvTmdbArtworkClient.SeasonSpan>?,
    ): RelatedSeasons? {
        if (currentVideo?.title == null || candidates.isNullOrEmpty()) return null
        val curMeta = com.poixtig.kino.ui.KinoAmbientExtractor.parseSeasonMeta(currentVideo.title)
        val baseTitle = curMeta.baseTitle?.trim() ?: ""
        val baseKey = canonicalSeasonKey(baseTitle)
        if (baseKey.isEmpty()) return null
        val mainPrefix = extractMainSeriesPrefix(baseTitle)
        val prefixKey = canonicalSeasonKey(mainPrefix)

        var curSeason = curMeta.seasonNumber
        var curLabel = curMeta.seasonLabel
        if (!curMeta.explicitSeason && !tmdbSpans.isNullOrEmpty()) {
            val arc = TvTmdbArtworkClient.matchSeasonByArcName(currentVideo.title, tmdbSpans)
            if (arc > 0) {
                curSeason = arc
                val sub = extractArcSubtitle(currentVideo.title, mainPrefix)
                curLabel = if (sub.isEmpty()) "第${arc}季" else "第${arc}季 · $sub"
            }
        }

        val bySeason = TreeMap<Int, Cms.Video>()
        val labels = TreeMap<Int, String>()
        bySeason[curSeason] = currentVideo
        labels[curSeason] = curLabel

        val curIsFilm = currentVideo.title.contains("剧场版") || currentVideo.title.contains("电影")
        for (cand in candidates) {
            val cTitle = cand?.title ?: continue
            if (!curIsFilm && (cTitle.contains("剧场版") || cTitle.contains("大电影") || cTitle.contains("OVA"))) {
                continue
            }
            val candMeta = com.poixtig.kino.ui.KinoAmbientExtractor.parseSeasonMeta(cTitle)
            val candKey = canonicalSeasonKey(candMeta.baseTitle)
            val exactMatch = baseKey == candKey
            val prefixMatch = prefixKey.length >= 2 && (candKey == prefixKey || candKey.startsWith(prefixKey))
            if (!exactMatch && !prefixMatch) continue

            var seasonNum = 0
            var seasonLabel = ""
            when {
                candMeta.explicitSeason -> {
                    seasonNum = candMeta.seasonNumber
                    seasonLabel = candMeta.seasonLabel
                }
                !tmdbSpans.isNullOrEmpty() -> {
                    val arc = TvTmdbArtworkClient.matchSeasonByArcName(cTitle, tmdbSpans)
                    if (arc > 0) {
                        seasonNum = arc
                        val sub = extractArcSubtitle(cTitle, mainPrefix)
                        seasonLabel = if (sub.isEmpty()) "第${arc}季" else "第${arc}季 · $sub"
                    } else if (candKey == prefixKey) {
                        seasonNum = 1
                        seasonLabel = "第1季"
                    }
                }
                exactMatch && curMeta.explicitSeason -> {
                    seasonNum = 1
                    seasonLabel = "第1季"
                }
            }
            if (seasonNum > 0 && !bySeason.containsKey(seasonNum)) {
                bySeason[seasonNum] = cand
                labels[seasonNum] = seasonLabel
            }
        }
        return if (bySeason.size >= 2) RelatedSeasons(curSeason, ArrayList(bySeason.keys), bySeason, labels, false) else null
    }

    private fun stripBracketNoise(raw: String?): String =
        if (raw.isNullOrBlank()) "" else BRACKET_NOISE_PATTERN.matcher(raw).replaceAll(" ").replace("  ", " ").trim()

    private fun parseOrdinalToken(token: String): Int = when (token.uppercase(Locale.ROOT)) {
        "1", "一", "I" -> 1
        "2", "二", "Ⅱ", "II" -> 2
        "3", "三", "Ⅲ", "III" -> 3
        "4", "四", "Ⅳ", "IV" -> 4
        "5", "五", "Ⅴ", "V" -> 5
        "6", "六", "Ⅵ", "VI" -> 6
        "7", "七", "Ⅶ", "VII" -> 7
        "8", "八", "Ⅷ", "VIII" -> 8
        "9", "九", "Ⅸ", "IX" -> 9
        "10", "十", "X" -> 10
        else -> token.toIntOrNull() ?: 0
    }

    private fun parseMovieInstallment(title: String?): Pair<String, Int> {
        if (title.isNullOrBlank()) return "" to 0
        val clean = stripBracketNoise(title)
        val matcher = SEQUEL_SUFFIX_PATTERN.matcher(clean)
        if (matcher.find()) {
            val base = clean.substring(0, matcher.start()).trim().trimEnd(':', '：', '·', '-', '—', '–')
            val token = (1..matcher.groupCount()).firstNotNullOfOrNull { g -> matcher.group(g)?.takeIf { it.isNotBlank() } } ?: ""
            val ordinal = parseOrdinalToken(token)
            if (base.length >= 2 && ordinal > 0) return base to ordinal
        }
        val split = SUBTITLE_SPLIT_PATTERN.split(clean, 2)
        if (split.size >= 2 && split[0].trim().length >= 2) return split[0].trim() to 0
        return clean to 1
    }

    @JvmStatic
    fun aggregateRelatedMovieSeries(
        currentVideo: Cms.Video?,
        candidates: List<Cms.Video>?,
    ): RelatedSeasons? {
        if (currentVideo?.title == null || candidates.isNullOrEmpty()) return null
        val (rawBase, curNum) = parseMovieInstallment(currentVideo.title)
        val baseKey = canonicalSeasonKey(rawBase)
        if (baseKey.length < 2) return null

        val matched = ArrayList<Pair<Cms.Video, Int>>()
        val seenIds = HashSet<String>()
        seenIds.add(currentVideo.id ?: currentVideo.title)
        matched.add(currentVideo to curNum)

        for (cand in candidates) {
            val cTitle = cand?.title?.trim() ?: continue
            if (!seenIds.add(cand.id ?: cTitle)) continue
            if (com.poixtig.kino.ui.KinoAmbientExtractor.parseSeasonMeta(cTitle).explicitSeason) continue
            val (cBase, cNum) = parseMovieInstallment(cTitle)
            val cBaseKey = canonicalSeasonKey(cBase)
            val cFullKey = canonicalSeasonKey(stripBracketNoise(cTitle))
            val matchesFranchise =
                cBaseKey == baseKey || (baseKey.length >= 3 && (cFullKey == baseKey || cFullKey.startsWith(baseKey)))
            if (matchesFranchise) matched.add(cand to cNum)
        }
        if (matched.size < 2) return null

        matched.sortWith(
            compareBy<Pair<Cms.Video, Int>>(
                { if (it.second > 0) it.second else 99 },
                { TvTmdbArtworkClient.parseYearInt(it.first.year).let { y -> if (y > 0) y else 9999 } },
                { it.first.title ?: "" },
            ),
        )

        val bySlot = TreeMap<Int, Cms.Video>()
        val labels = TreeMap<Int, String>()
        var currentSlot = 1
        matched.forEachIndexed { idx, (video, partNum) ->
            val slot = idx + 1
            if (Objects.equals(video.id, currentVideo.id)) currentSlot = slot
            val cleanTitle = stripBracketNoise(video.title).ifEmpty { video.title ?: "" }
            val yr = TvTmdbArtworkClient.parseYearInt(video.year)
            val yearSuffix = if (yr in 1900..2100) "（${yr}）" else ""
            bySlot[slot] = video
            labels[slot] = if (partNum > 0) "第${partNum}部 · $cleanTitle$yearSuffix" else "$cleanTitle$yearSuffix"
        }
        return RelatedSeasons(currentSlot, ArrayList(bySlot.keys), bySlot, labels, true)
    }

    @JvmStatic
    fun discoverTvRelatedSeasons(
        a: MainActivity?,
        site: Cms.Site?,
        currentVideo: Cms.Video?,
        anchor: View?,
        onFound: MainActivity.Done<RelatedSeasons>?,
    ) {
        if (a == null || site == null || currentVideo == null || anchor == null || onFound == null) return
        if (TvCuratedHome.isCuratedSite(site) || site.key == "cast") return

        val curMeta = com.poixtig.kino.ui.KinoAmbientExtractor.parseSeasonMeta(currentVideo.title)
        val isSeries = curMeta.explicitSeason || ImmersivePoster.likelySeries(currentVideo)
        val baseTitle = if (isSeries) (curMeta.baseTitle?.trim() ?: "") else parseMovieInstallment(currentVideo.title).first.trim()
        if (canonicalSeasonKey(baseTitle).length < 2) return

        val mainPrefix = extractMainSeriesPrefix(baseTitle)
        val ticket = a.generation
        val scope = TvSearchContext(a.config, a.privateMode, a.engineEpoch)

        anchor.postDelayed(
            {
                if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@postDelayed
                a.submitPage {
                    try {
                        val combined = ArrayList<Cms.Video>()
                        val primaryQuery = if (mainPrefix.isNotEmpty() && mainPrefix != baseTitle) mainPrefix else baseTitle
                        TvNativeCheckClient.fetchPage(a, scope, site, primaryQuery, 1).videos?.let { combined.addAll(it) }
                        if (primaryQuery != baseTitle) {
                            TvNativeCheckClient.fetchPage(a, scope, site, baseTitle, 1).videos?.let { combined.addAll(it) }
                        }
                        if (combined.isEmpty()) return@submitPage

                        val found = if (isSeries) {
                            var spans: List<TvTmdbArtworkClient.SeasonSpan> = Collections.emptyList()
                            if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                                val art = TvTmdbArtworkClient.resolveArtwork(a, currentVideo, primaryQuery, currentVideo.year, true, null)
                                if (art?.seasonSpans != null) spans = art.seasonSpans
                            }
                            aggregateRelatedSeasons(currentVideo, combined, spans)
                        } else {
                            aggregateRelatedMovieSeries(currentVideo, combined)
                        } ?: return@submitPage

                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@post
                            runCatching { onFound.accept(found) }
                        }
                    } catch (_: Throwable) {
                    }
                }
            },
            450L,
        )
    }

    @JvmStatic
    fun showTvSeasonsPopup(
        a: MainActivity?,
        site: Cms.Site?,
        currentVideo: Cms.Video?,
        seasons: RelatedSeasons?,
        fromPlayback: Boolean,
    ) {
        if (a == null || site == null || currentVideo == null || seasons == null || seasons.count() < 2) return
        val nums = seasons.seasonNumbers ?: return
        var activeIdx = 0
        val labels = Array<String?>(nums.size) { i ->
            val sNum = nums[i]
            val target = seasons.videosBySeason[sNum]
            val label = seasons.labelsBySeason[sNum]
            val isCurrent = (target != null && Objects.equals(target.id, currentVideo.id)) || sNum == seasons.currentSeasonNumber
            if (isCurrent) activeIdx = i
            if (isCurrent) "● $label（当前）" else label
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle(if (seasons.isMovieSeries) "同源系列影片" else "选择季数")
            .setSingleChoiceItems(labels, activeIdx) { _, which ->
                if (which !in nums.indices) return@setSingleChoiceItems
                val targetVid = seasons.videosBySeason[nums[which]] ?: return@setSingleChoiceItems
                if (Objects.equals(targetVid.id, currentVideo.id)) return@setSingleChoiceItems
                if (fromPlayback) {
                    PlaybackController.releasePlayer(a)
                    if (a.current?.player == true && a.back.isNotEmpty()) {
                        a.current = a.back.pop()
                    }
                    a.open(MainActivity.Screen { a.detail(site, targetVid, null) }, false)
                } else {
                    show(a, site, targetVid, null)
                }
            }
            .show()
    }

    @JvmStatic
    fun populateTvRelatedSeasons(
        a: MainActivity,
        site: Cms.Site,
        currentVideo: Cms.Video,
        seasonPanel: LinearLayout?,
    ) {
        populateTvRelatedSeasons(a, site, currentVideo, seasonPanel, null)
    }

    @JvmStatic
    fun populateTvRelatedSeasons(
        a: MainActivity,
        site: Cms.Site,
        currentVideo: Cms.Video,
        seasonPanel: LinearLayout?,
        onSeasonCount: MainActivity.Done<Int>?,
    ) {
        if (seasonPanel == null) return
        discoverTvRelatedSeasons(a, site, currentVideo, seasonPanel) { seasons ->
            seasonPanel.removeAllViews()
            a.gap(seasonPanel, 10)
            val flow = CategoryFlow(a) {}.apply {
                tag = "detail-season-buttons"
                val pad = a.dp(4f)
                setPadding(pad, pad, pad, pad)
            }
            seasonPanel.addView(flow, LinearLayout.LayoutParams(-1, -2))
            for (sNum in seasons.seasonNumbers ?: emptyList()) {
                val targetVid = seasons.videosBySeason[sNum] ?: continue
                val label = seasons.labelsBySeason[sNum] ?: ""
                val isCurrent = Objects.equals(targetVid.id, currentVideo.id) || sNum == seasons.currentSeasonNumber
                val btn = a.button(label, "detail-season:$sNum") {
                    if (!Objects.equals(targetVid.id, currentVideo.id)) show(a, site, targetVid, null)
                }.apply {
                    isSingleLine = true
                    minWidth = 0
                    minimumWidth = 0
                    minHeight = a.dp(36f)
                    minimumHeight = a.dp(36f)
                    setPadding(a.dp(14f), a.dp(6f), a.dp(14f), a.dp(6f))
                }
                if (isCurrent) {
                    btn.background = a.bg(0xff465c76.toInt(), 10f)
                    btn.setPadding(a.dp(14f), a.dp(6f), a.dp(14f), a.dp(6f))
                    btn.setOnFocusChangeListener { _, focused ->
                        FocusMotion.style(
                            a, btn, focused, 0xff465c76.toInt(), MainActivity.WHITE,
                            10, MainActivity.WHITE, MainActivity.DARK, true, 1.02f,
                        )
                        btn.setPadding(a.dp(14f), a.dp(6f), a.dp(14f), a.dp(6f))
                    }
                }
                flow.addView(btn)
            }
            if (onSeasonCount != null) runCatching { onSeasonCount.accept(seasons.count()) }
        }
    }
}
