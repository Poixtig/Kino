// Copyright (C) 2026 Pilipala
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
 * Legacy detail screen helpers — primary TV presentation is unified in [TvDetailScreen].
 *
 * Kept only for the 3 helper entry points still invoked by [TvDetailHost]:
 * `renderEpisodes`, `discoverTvRelatedSeasons`, and `showTvSeasonsPopup` (plus shared pill helpers
 * delegated to [KinoDetailGlassButtonSupport]). Migrate those before deleting this file.
 */
@Deprecated("Prefer TvDetailScreen for UI rendering; retain until TvDetailHost helpers migrate.")
internal object DetailScreen {
    private val RX_TAG_SPLIT = Pattern.compile("[/,，、\\s]+")
    private val RX_PREFIX_SPLIT = Pattern.compile("[\\s:：·—\\-]+")
    private val RX_TITLE_PUNCT = Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。]")
    private val RX_LEADING_SEP = Pattern.compile("^[\\s:：·—\\-]+")
    private var lastLineHorizontalDpadTime = 0L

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
        val b = a.button(label, tag, action)
        b.isSingleLine = true
        b.ellipsize = TextUtils.TruncateAt.END
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        b.setTypeface(null, Typeface.BOLD)
        b.minWidth = a.dp(240f)
        b.minimumWidth = a.dp(240f)
        b.minHeight = a.dp(46f)
        b.minimumHeight = a.dp(46f)
        b.setPadding(a.dp(32f), a.dp(9f), a.dp(32f), a.dp(9f))
        b.clipToOutline = false
        b.outlineProvider = null
        styleHeroPlayButton(a, b, false)
        b.setOnFocusChangeListener { _, focus -> styleHeroPlayButton(a, b, focus) }
        b.addOnLayoutChangeListener { _, _, t, _, bot, _, _, _, _ ->
            val h = bot - t
            val bg = b.background
            if (h > 0 && bg is GradientDrawable) {
                bg.cornerRadius = h / 2f
            }
        }
        return b
    }

    @JvmStatic
    fun styleHeroPlayButton(a: MainActivity, b: Button, focused: Boolean) {
        val hadBg = b.background is GradientDrawable
        val pl = if (b.paddingLeft > 0) b.paddingLeft else a.dp(24f)
        val pt = if (b.paddingTop >= 0) b.paddingTop else a.dp(9f)
        val pr = if (b.paddingRight > 0) b.paddingRight else a.dp(24f)
        val pb = if (b.paddingBottom >= 0) b.paddingBottom else a.dp(9f)
        val h = if (b.height > 0) b.height else b.minimumHeight
        val d = reuseOrCreatePillDrawable(b, if (h > 0) h / 2f else a.dp(23f).toFloat())
        if (focused) {
            d.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
            d.setStroke(max(2, a.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
            b.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
            val scale = if (a.reduced) 1f else TvDesignTokens.PILL_FOCUS_SCALE
            applyButtonFocusScale(a, b, scale, 130)
            if (Build.VERSION.SDK_INT >= 21) {
                b.elevation = 0f
            }
        } else {
            d.setColor(TvDesignTokens.SURFACE_GLASS_MID)
            d.setStroke(max(1, a.dp(1.5f)), TvDesignTokens.STROKE_SPECULAR)
            b.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            applyButtonFocusScale(a, b, 1f, 130)
            if (Build.VERSION.SDK_INT >= 21) {
                b.elevation = 0f
            }
        }
        if (!hadBg) {
            b.setPadding(pl, pt, pr, pb)
        }
    }

    @JvmStatic
    fun collectMetaPills(v: Cms.Video): List<String> {
        val pills = ArrayList<String>()
        if (!v.year.isNullOrBlank()) pills.add(v.year.trim())
        if (!v.area.isNullOrBlank()) pills.add(v.area.trim())
        if (!v.tag.isNullOrBlank()) {
            val parts = RX_TAG_SPLIT.split(v.tag)
            var added = 0
            for (p in parts) {
                val clean = p.trim()
                if (clean.isNotEmpty() && !pills.contains(clean)) {
                    pills.add(clean)
                    if (++added >= 3) break
                }
            }
        }
        if (!v.remarks.isNullOrBlank()) {
            pills.add(v.remarks.trim())
        } else if (v.lines.isNotEmpty() && v.lines[0].episodes.isNotEmpty()) {
            pills.add("共 ${v.lines[0].episodes.size} 集")
        }
        return pills
    }

    @JvmStatic
    fun makeGlassMetaPill(a: MainActivity, text: String): TextView {
        val tv = a.text(text, 14f, 0xf0ffffff.toInt())
        tv.isSingleLine = true
        tv.setPadding(a.dp(11f), a.dp(4f), a.dp(11f), a.dp(4f))
        val bg = GradientDrawable().apply {
            cornerRadius = a.dp(8f).toFloat()
            setColor(0x521e1e22)
            setStroke(max(1, a.dp(1f)), 0x33ffffff)
        }
        tv.background = bg
        return tv
    }

    @JvmStatic
    fun buildFullSynopsisMessage(v: Cms.Video): String {
        val sb = StringBuilder()
        if (!v.director.isNullOrBlank()) {
            sb.append("导演：").append(v.director.trim()).append('\n')
        }
        if (!v.actor.isNullOrBlank()) {
            sb.append("主演：").append(v.actor.trim()).append('\n')
        }
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(v.description?.trim() ?: "")
        return sb.toString()
    }

    @JvmStatic
    fun styleAppleShelfPill(a: MainActivity, b: Button, focused: Boolean, selected: Boolean) {
        val hadBg = b.background is GradientDrawable
        val d = reuseOrCreatePillDrawable(b, a.dp(19f).toFloat())
        val weak = TvGlassTier.isWeakTvGpu()
        when {
            focused -> {
                d.setColor(TvTheme.FOCUS)
                d.setStroke(max(2, a.dp(2f)), TvTheme.FOCUS_STROKE)
                b.setTextColor(TvTheme.FOCUS_TEXT)
                if (!weak) b.setTypeface(null, Typeface.BOLD)
                applyButtonFocusScale(a, b, if (a.reduced) 1f else 1.05f, 130)
            }
            selected -> {
                d.setColor(TvDesignTokens.SELECTED_UNFOCUSED)
                d.setStroke(max(1, a.dp(1.5f)), TvDesignTokens.SELECTED_UNFOCUSED_STROKE)
                b.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                if (!weak) b.setTypeface(null, Typeface.BOLD)
                applyButtonFocusScale(a, b, 1f, 130)
            }
            else -> {
                d.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                d.setStroke(max(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                b.setTextColor(TvDesignTokens.TEXT_SECONDARY)
                if (!weak) b.setTypeface(null, Typeface.NORMAL)
                applyButtonFocusScale(a, b, 1f, 130)
            }
        }
        if (!hadBg) {
            if (weak) b.setTypeface(null, Typeface.BOLD)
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
        val b = a.button(label, tag, action)
        b.isSingleLine = true
        b.ellipsize = TextUtils.TruncateAt.END
        b.minWidth = 0
        b.minimumWidth = 0
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        b.minHeight = a.dp(34f)
        b.minimumHeight = a.dp(34f)
        b.isSelected = active
        styleAppleShelfPill(a, b, false, active)
        b.setOnFocusChangeListener { _, focus -> styleAppleShelfPill(a, b, focus, b.isSelected) }
        return b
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
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            panel.addView(a.text("当前内容没有可选择的剧集。", 15f, MainActivity.MUTED))
            return
        }
        val safeLineIdx = max(0, min(lineIndex, video.lines.size - 1))
        val line = video.lines[safeLineIdx]
        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
            panel.addView(a.text("当前线路暂无可播放剧集。", 15f, MainActivity.MUTED))
            return
        }
        val safeLineName = line.name ?: ""
        val siteKey = site?.key ?: ""
        val videoId = video.id ?: ""
        val rawTitle = video.title ?: ""
        val scrapeOverride = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)
        val scrapedLine = TvSeriesScraper.scrapeLine(rawTitle, safeLineName, line.episodes, scrapeOverride)
        val descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false)
        val sortByScraped =
            if (scrapeOverride != null && scrapeOverride.sortPreferenceExplicit) {
                scrapeOverride.sortByScrapedEpisode
            } else {
                scrapedLine.sourceOrderScrambled
            }
        val hideSpecials = scrapeOverride != null && scrapeOverride.hideSpecials
        val hasOverrideOrScrambled = scrapeOverride != null || scrapedLine.sourceOrderScrambled
        val orderedIndices = scrapedLine.orderedIndices(sortByScraped, hideSpecials, descending)
        val totalEpisodes = orderedIndices.size
        val safePage = EpisodeSelection.boundPage(page, totalEpisodes)
        a.current?.selection?.select(safeLineName, safePage, totalEpisodes)
        var currentBookmark: WatchHistory.Entry? = null
        for (entry in a.watchHistory()) {
            if (entry != null && site != null && Objects.equals(entry.site, site.key) && Objects.equals(entry.id, video.id)) {
                currentBookmark = entry
                break
            }
        }
        val bookmarkedEpisode =
            if (currentBookmark != null && safeLineName == currentBookmark.line) currentBookmark.episode else ""

        val lineHeader = a.row()
        lineHeader.gravity = Gravity.CENTER_VERTICAL
        lineHeader.setPadding(0, a.dp(2f), 0, a.dp(10f))
        val lineTitle = a.text("播放线路", 15f, 0xfff5f5f7.toInt())
        lineTitle.setTypeface(null, Typeface.BOLD)
        lineHeader.addView(lineTitle)
        val lineSub = a.text("  ${video.lines.size} 条线路", 14f, 0x8cebebf5.toInt())
        lineHeader.addView(lineSub, LinearLayout.LayoutParams(0, -2, 1f))
        val prefLineBtn =
            makeCompactShelfAction(a, "默认线路", "line-preferred", false) {
                SourcePreferences.chooseLine(a, video) {
                    val targetIdx = SourcePreferences.lineIndex(a, video)
                    renderEpisodes(a, site, video, targetIdx, 0, panel, null)
                    val epFile = a.root!!.findViewWithTag<View>("detail-episode-file")
                    if (epFile is TextView && targetIdx < video.lines.size && video.lines[targetIdx].episodes.isNotEmpty()) {
                        val cap = TvDetailScreen.formatEpisodeFileCaption(video.lines[targetIdx], video.lines[targetIdx].episodes[0])
                        epFile.text = cap
                        epFile.visibility = if (cap.isEmpty()) View.GONE else View.VISIBLE
                    }
                    panel.findViewWithTag<View>("detail-line:$targetIdx")?.requestFocus()
                }
            }
        lineHeader.addView(prefLineBtn)
        panel.addView(lineHeader, LinearLayout.LayoutParams(-1, -2))

        val sources = CategoryFlow(a) {}
        sources.tag = "detail-line-buttons"
        sources.clipChildren = false
        sources.clipToPadding = false
        sources.setPadding(0, a.dp(2f), 0, a.dp(10f))
        panel.addView(sources, LinearLayout.LayoutParams(-1, -2))
        for (n in video.lines.indices) {
            val index = n
            val selected = n == safeLineIdx
            val candidateLine = video.lines[n] ?: continue
            val candName = candidateLine.name ?: ""
            val lineBadges = MediaBadgeView.extractForLineOnly(a, candidateLine, null)
            val lineSpec = MediaBadges.formatDotJoined(lineBadges, MediaBadgeView.LINE_PICKER_MAX_BADGES)
            val lineBaseLabel = if (lineSpec.isEmpty()) candName else "$candName · $lineSpec"
            val choice =
                a.button(if (selected) "● $lineBaseLabel" else lineBaseLabel, "detail-line:$n") {
                    renderEpisodes(a, site, video, index, 0, panel, null)
                    val epFile = a.root!!.findViewWithTag<View>("detail-episode-file")
                    if (epFile is TextView && video.lines[index].episodes.isNotEmpty()) {
                        val cap = TvDetailScreen.formatEpisodeFileCaption(video.lines[index], video.lines[index].episodes[0])
                        epFile.text = cap
                        epFile.visibility = if (cap.isEmpty()) View.GONE else View.VISIBLE
                    }
                    val heroSpec = a.root!!.findViewWithTag<View>("detail-spec-badges")
                    if (heroSpec is ViewGroup) {
                        heroSpec.removeAllViews()
                        val specs = MediaBadgeView.extractForHero(a, video.remarks, video.lines[index], null)
                        val added = KinoObsidianBadges.populateSpecsIntoRow(
                            a,
                            heroSpec,
                            specs,
                            MediaBadgeView.HERO_MAX_BADGES,
                            a.dp(22f),
                        )
                        heroSpec.visibility = if (added > 0) View.VISIBLE else View.GONE
                    }
                    panel.findViewWithTag<View>("detail-line:$index")?.requestFocus()
                }
            choice.isSelected = selected
            choice.isSingleLine = true
            choice.ellipsize = TextUtils.TruncateAt.END
            choice.minWidth = 0
            choice.minimumWidth = 0
            choice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            choice.minHeight = a.dp(36f)
            choice.minimumHeight = a.dp(36f)
            styleAppleShelfPill(a, choice, false, selected)
            choice.setOnKeyListener { v, keyCode, event ->
                FocusMotion.key(a, v, keyCode, event)
                if (event.action == KeyEvent.ACTION_DOWN
                    && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    lastLineHorizontalDpadTime = SystemClock.uptimeMillis()
                }
                false
            }
            choice.setOnFocusChangeListener { _, focus ->
                styleAppleShelfPill(a, choice, focus, selected)
                if (focus
                    && a.isTvDevice()
                    && !selected
                    && SystemClock.uptimeMillis() - lastLineHorizontalDpadTime < 350L
                ) {
                    choice.postDelayed(
                        {
                            if (choice.hasFocus() && UiCompat.isAttached(choice) && !selected) {
                                choice.performClick()
                            }
                        },
                        120L,
                    )
                }
            }
            sources.addView(choice)
        }

        val divider = View(a)
        divider.setBackgroundColor(0x1affffff)
        val divLp = LinearLayout.LayoutParams(-1, max(1, a.dp(1f)))
        divLp.topMargin = a.dp(4f)
        divLp.bottomMargin = a.dp(14f)
        panel.addView(divider, divLp)

        val orderRow = a.row()
        orderRow.gravity = Gravity.CENTER_VERTICAL
        orderRow.setPadding(0, 0, 0, a.dp(10f))

        val epHeader = a.text("选集", 16f, 0xfff5f5f7.toInt())
        epHeader.setTypeface(null, Typeface.BOLD)
        orderRow.addView(epHeader)

        val countSb = StringBuilder()
        countSb.append("   共 ").append(totalEpisodes).append(if (scrapedLine.isVarietyLine) " 期" else " 集")
        if (sortByScraped) countSb.append(" · 已刮削排序")
        if (scrapeOverride != null && scrapeOverride.preferRawEpisodeNames) countSb.append(" · 原始名")
        if (scrapeOverride != null && scrapeOverride.episodeOffset != 0) {
            countSb.append(" · 偏移").append(if (scrapeOverride.episodeOffset > 0) "+" else "").append(scrapeOverride.episodeOffset)
        }
        val count = a.text(countSb.toString(), 12.5f, 0x94ebebf5.toInt())
        orderRow.addView(count, LinearLayout.LayoutParams(0, -2, 1f))

        val scrapeEpBtn =
            makeCompactShelfAction(a, "剧集刮削", "episodes-scrape", scrapeOverride != null) {
                TvSeriesScrapeDialog.show(a, site, video, line) {
                    renderEpisodes(a, site, video, safeLineIdx, 0, panel, "episodes-scrape")
                }
            }
        val scrapeLp = LinearLayout.LayoutParams(-2, a.dp(34f))
        scrapeLp.rightMargin = a.dp(8f)
        orderRow.addView(scrapeEpBtn, scrapeLp)

        val order =
            makeCompactShelfAction(a, if (descending) "↓ 倒序" else "↑ 正序", "episodes-order", descending) {
                val next = !descending
                a.prefs.edit().putBoolean(Prefs.EPISODES_DESCENDING, next).apply()
                renderEpisodes(a, site, video, safeLineIdx, 0, panel, "episodes-order")
            }
        order.contentDescription = "选集排序：" + if (descending) "倒序，点击改为正序" else "正序，点击改为倒序"
        orderRow.addView(order)
        panel.addView(orderRow, LinearLayout.LayoutParams(-1, -2))

        val epPageSize = EpisodeSelection.pageSizeFor(totalEpisodes)
        val start = safePage * epPageSize
        val end = min(start + epPageSize, totalEpisodes)

        if (totalEpisodes > epPageSize) {
            val rangeScroll = HorizontalScrollView(a)
            rangeScroll.isHorizontalScrollBarEnabled = false
            rangeScroll.clipChildren = false
            rangeScroll.clipToPadding = false
            val pages = a.row()
            pages.gravity = Gravity.CENTER_VERTICAL
            pages.clipChildren = false
            pages.clipToPadding = false
            pages.setPadding(0, a.dp(2f), 0, a.dp(12f))

            val pageCount = EpisodeSelection.pageCountFor(totalEpisodes)
            for (p in 0 until pageCount) {
                val targetPage = p
                val pStartIdx = p * epPageSize
                val pEndIdx = min((p + 1) * epPageSize, totalEpisodes)
                val segLabel = TvSeriesScraper.formatRangeLabel(scrapedLine, orderedIndices, pStartIdx, pEndIdx)
                val seg =
                    makeCompactShelfAction(a, segLabel, "episodes-range:$p", p == safePage) {
                        renderEpisodes(a, site, video, safeLineIdx, targetPage, panel, "episodes-range:$targetPage")
                    }
                val segLp = LinearLayout.LayoutParams(-2, a.dp(34f))
                if (p > 0) segLp.leftMargin = a.dp(8f)
                pages.addView(seg, segLp)
            }

            if (safePage > 0) {
                val prevBtn =
                    makeCompactShelfAction(a, "‹ 上一组", "episodes-previous", false) {
                        renderEpisodes(a, site, video, safeLineIdx, safePage - 1, panel, null)
                    }
                val lp = LinearLayout.LayoutParams(-2, a.dp(34f))
                lp.leftMargin = a.dp(10f)
                pages.addView(prevBtn, lp)
            }
            if (end < totalEpisodes) {
                val nextBtn =
                    makeCompactShelfAction(a, "下一组 ›", "episodes-next", false) {
                        renderEpisodes(a, site, video, safeLineIdx, safePage + 1, panel, null)
                        val nextOrig = orderedIndices[end]
                        panel.findViewWithTag<View>("episode:${line.name}:$nextOrig")?.requestFocus()
                    }
                val lp = LinearLayout.LayoutParams(-2, a.dp(34f))
                lp.leftMargin = a.dp(8f)
                pages.addView(nextBtn, lp)
            }
            val allBtn =
                makeCompactShelfAction(a, "跳组选集", "episodes-all", false) {
                    val labels = Array<String?>(pageCount) { n ->
                        "${n * epPageSize + 1} – ${min((n + 1) * epPageSize, totalEpisodes)}"
                    }
                    AppDialog.Builder(a)
                        .setTitle("跳到选集分组")
                        .setItems(labels) { _, n ->
                            renderEpisodes(
                                a,
                                site,
                                video,
                                safeLineIdx,
                                n,
                                panel,
                                "episode:$safeLineName:${orderedIndices[n * epPageSize]}",
                            )
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            val allLp = LinearLayout.LayoutParams(-2, a.dp(34f))
            allLp.leftMargin = a.dp(8f)
            pages.addView(allBtn, allLp)

            rangeScroll.addView(pages, FrameLayout.LayoutParams(-2, -2))
            panel.addView(rangeScroll, LinearLayout.LayoutParams(-1, -2))
        }

        var width = panel.width - panel.paddingLeft - panel.paddingRight
        if (width <= 0) width = a.windowWidth() - a.dp(96f)
        val compact = TvCompactEpisodeGrid.forPage(a, scrapedLine, orderedIndices, start, end, hasOverrideOrScrambled)
        val columns = compact?.columns ?: episodeColumns(a, width)
        val batchToken = Any()
        panel.tag = batchToken
        val cells = a.vertical()
        cells.clipChildren = false
        cells.clipToPadding = false
        panel.addView(cells, LinearLayout.LayoutParams(-1, -2))
        if (compact == null) {
            cells.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
                if (r - l <= 0 || r - l == or - ol || episodeColumns(a, r - l) == columns) return@addOnLayoutChangeListener
                v.post {
                    if (panel.tag !== batchToken || !v.isAttachedToWindow || episodeColumns(a, v.width) == columns) {
                        return@post
                    }
                    val current = panel.findFocus()
                    val keep = current?.tag as? String
                    renderEpisodes(a, site, video, safeLineIdx, safePage, panel, keep)
                    val target = if (keep == null) null else panel.findViewWithTag<View>(keep)
                    if (target != null && !target.hasFocus()) target.requestFocus()
                }
            }
        }
        appendEpisodeCells(
            a,
            site,
            video,
            line,
            scrapedLine,
            orderedIndices,
            hasOverrideOrScrambled,
            bookmarkedEpisode,
            start,
            end,
            columns,
            compact,
            cells,
            panel,
            batchToken,
            a.generation,
            focusTag,
        )
        when {
            "episodes-order" == focusTag -> order.requestFocus()
            "episodes-scrape" == focusTag -> scrapeEpBtn.requestFocus()
            focusTag != null && focusTag.startsWith("episodes-range:") -> {
                panel.findViewWithTag<View>(focusTag)?.requestFocus()
            }
        }
    }

    @JvmStatic
    fun episodeColumns(host: MainActivity, innerWidthPx: Int): Int {
        val metrics = host.resources.displayMetrics
        val summaryPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TvEpisodeFocusCard.SUMMARY_SP, metrics)
        return computeColumnsPerRow(innerWidthPx, metrics.density, summaryPx)
    }

    @JvmStatic
    fun computeColumnsPerRow(innerWidthPx: Int, density: Float, summaryPx: Float): Int {
        val minCard = max((148 * density).roundToInt(), (16 * density).roundToInt() + ceil(10 * summaryPx).toInt())
        val gap = 2 * (5 * density).roundToInt()
        return max(1, min(5, (max(0, innerWidthPx) + gap) / max(1, minCard + gap)))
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
        val play = Runnable {
            if (inPicker && a.appDialog != null) a.appDialog!!.dismiss()
            val controls = a.playbackControls
            if (inPicker && controls != null && controls.video === video && a.playbackLayer != null) {
                PlaybackControls.markSleepTimerInPlaceSwitch()
                a.changeEpisode(site, video, line, episode, 0)
            } else {
                a.resumeAt = 0
                a.resolvePlayer(site, video, line, episode)
            }
        }
        val card: View =
            if (compact != null) {
                compact.button(a, tag, episode.name, parts, bookmarked, play)
            } else {
                TvEpisodeFocusCard(a, site, video, line).also { rich ->
                    var state = if (bookmarked) "上次观看" else ""
                    if (parts[1].isNotEmpty()) state = if (state.isEmpty()) parts[1] else "$state · ${parts[1]}"
                    rich.tag = tag
                    rich.bindEpisode(episode, scraped, parts[0], state)
                    rich.setOnClickListener { play.run() }
                }
            }
        card.id = View.generateViewId()
        card.setOnFocusChangeListener { v, focused ->
            if (compact != null) {
                TvCompactEpisodeGrid.style(a, v as Button, parts, focused, bookmarked)
            }
            if (focused && a.current != null) {
                a.current!!.focus = card.tag as String
                a.current!!.episodeFocus = originalIndex
                a.current!!.episodeFocusLine = lineName
            }
            onFocus?.onFocusChange(v, focused)
        }
        return card
    }

    internal class EqualHeightEpisodeRow(a: MainActivity) : LinearLayout(a) {
        private var resolvedCardHeightPx = 0

        init {
            orientation = HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.TOP
            clipChildren = false
            clipToPadding = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            var maxCardH = 0
            val count = childCount
            for (i in 0 until count) {
                val ch = getChildAt(i)
                if (ch.visibility == GONE) continue
                if ((ch is TvEpisodeFocusCard || ch is Button) && ch.measuredHeight > maxCardH) {
                    maxCardH = ch.measuredHeight
                }
            }
            resolvedCardHeightPx = maxCardH
            if (maxCardH <= 0) return
            var maxRowSpanH = 0
            for (i in 0 until count) {
                val ch = getChildAt(i)
                if (ch.visibility == GONE) continue
                if (ch.measuredHeight != maxCardH) {
                    val childWSpec = MeasureSpec.makeMeasureSpec(max(0, ch.measuredWidth), MeasureSpec.EXACTLY)
                    val childHSpec = MeasureSpec.makeMeasureSpec(maxCardH, MeasureSpec.EXACTLY)
                    ch.measure(childWSpec, childHSpec)
                }
                val mlp = ch.layoutParams as? MarginLayoutParams
                val vertMargins = if (mlp != null) mlp.topMargin + mlp.bottomMargin else 0
                val span = maxCardH + vertMargins
                if (span > maxRowSpanH) maxRowSpanH = span
            }
            val finalH = resolveSize(maxRowSpanH + paddingTop + paddingBottom, heightMeasureSpec)
            setMeasuredDimension(measuredWidth, finalH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val cardH = resolvedCardHeightPx
            var x = paddingLeft
            val padTop = paddingTop
            val count = childCount
            for (i in 0 until count) {
                val ch = getChildAt(i)
                if (ch.visibility == GONE) continue
                val mlp = ch.layoutParams as? MarginLayoutParams
                val lm = mlp?.leftMargin ?: 0
                val tm = mlp?.topMargin ?: 0
                val rm = mlp?.rightMargin ?: 0
                val childW = max(0, ch.measuredWidth)
                val childH = if (cardH > 0) cardH else ch.measuredHeight
                x += lm
                val childTop = padTop + tm
                ch.layout(x, childTop, x + childW, childTop + childH)
                x += childW + rm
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
        val batchSize = columns * 4
        var stop = min(end, start + batchSize)
        if (focusTag != null && focusTag.startsWith("episode:")) {
            for (i in stop until end) {
                if (focusTag == "episode:${line.name}:${orderedIndices[i]}") {
                    stop = min(end, start + ((i - start) / columns + 1) * columns)
                    break
                }
            }
        }
        val nextStart = stop
        var row: LinearLayout? = null
        for (i in start until stop) {
            val col = (i - start) % columns
            if (col == 0) {
                row = EqualHeightEpisodeRow(a)
                cells.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            val originalIndex = orderedIndices[i]
            val episode = line.episodes[originalIndex]
            val scrapedEp = scrapedLine.atSourceIndex(originalIndex)
            val card =
                episodeCard(
                    a,
                    site,
                    video,
                    line,
                    originalIndex,
                    episode,
                    scrapedEp,
                    hasOverrideOrScrambled,
                    bookmarkedEpisode,
                    panel is TvEpisodePickerView.Grid,
                    compact,
                    null,
                )
            val cell = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            cell.setMargins(
                if (col == 0) 0 else a.dp(5f),
                a.dp(5f),
                if (col == columns - 1) 0 else a.dp(5f),
                a.dp(6f),
            )
            row!!.addView(card, cell)
            if (focusTag != null && focusTag == card.tag) card.requestFocus()
        }
        if (row != null) {
            val rem = (stop - start) % columns
            if (rem > 0) {
                for (n in rem until columns) {
                    val spacer = View(a)
                    val sp = LinearLayout.LayoutParams(0, 1, 1f)
                    sp.setMargins(
                        if (n == 0) 0 else a.dp(5f),
                        a.dp(5f),
                        if (n == columns - 1) 0 else a.dp(5f),
                        a.dp(6f),
                    )
                    row.addView(spacer, sp)
                }
            }
        }
        if (stop < end) {
            cells.postOnAnimation {
                appendEpisodeCells(
                    a,
                    site,
                    video,
                    line,
                    scrapedLine,
                    orderedIndices,
                    hasOverrideOrScrambled,
                    bookmarkedEpisode,
                    nextStart,
                    end,
                    columns,
                    compact,
                    cells,
                    panel,
                    token,
                    ticket,
                    focusTag,
                )
            }
        } else if (!panel.hasFocus()
            && a.current != null
            && a.current!!.focus != null
            && a.current!!.focus!!.startsWith("episode:")
        ) {
            val focus = a.currentFocus
            val tag = focus?.tag
            if (focus == null || "detail-play" == tag || "detail-back" == tag) {
                panel.findViewWithTag<View>(a.current!!.focus)?.requestFocus()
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
        if (title == null) return ""
        val t = title.trim()
        if (t.isEmpty()) return ""
        val parts = RX_PREFIX_SPLIT.split(t, 2)
        if (parts.size >= 2) {
            val p = parts[0].trim()
            if (p.length >= 2) return p
        }
        return t
    }

    private fun normalizeSeasonKey(raw: String?): String {
        if (raw == null) return ""
        return RX_TITLE_PUNCT.matcher(raw.lowercase(Locale.ROOT)).replaceAll("").trim()
    }

    private fun extractArcSubtitle(fullTitle: String?, prefix: String?): String {
        if (fullTitle == null) return ""
        var t = fullTitle.trim()
        if (!prefix.isNullOrEmpty() && t.startsWith(prefix)) {
            t = t.substring(prefix.length).trim()
            t = RX_LEADING_SEP.matcher(t).replaceFirst("").trim()
        }
        return t
    }

    @JvmStatic
    fun aggregateRelatedSeasons(
        currentVideo: Cms.Video?,
        candidates: List<Cms.Video>?,
        tmdbSpans: List<TvTmdbArtworkClient.SeasonSpan>?,
    ): RelatedSeasons? {
        if (currentVideo?.title == null || candidates.isNullOrEmpty()) return null
        val curMeta = MobileDetailScreen.parseSeasonMeta(currentVideo.title)
        val baseTitle = curMeta.baseTitle?.trim() ?: ""
        val baseKey = normalizeSeasonKey(baseTitle)
        val mainPrefix = extractMainSeriesPrefix(baseTitle)
        val prefixKey = normalizeSeasonKey(mainPrefix)
        if (baseKey.isEmpty()) return null

        var curSeason = curMeta.seasonNumber
        var curLabel = curMeta.seasonLabel
        if (!curMeta.explicit && !tmdbSpans.isNullOrEmpty()) {
            val arcS = TvTmdbArtworkClient.matchSeasonByArcName(currentVideo.title, tmdbSpans)
            if (arcS > 0) {
                curSeason = arcS
                val sub = extractArcSubtitle(currentVideo.title, mainPrefix)
                curLabel = if (sub.isEmpty()) "第${arcS}季" else "第${arcS}季 · $sub"
            }
        }

        val bySeason = TreeMap<Int, Cms.Video>()
        val labels = TreeMap<Int, String>()
        bySeason[curSeason] = currentVideo
        labels[curSeason] = curLabel

        val curIsMovie = currentVideo.title.contains("剧场版") || currentVideo.title.contains("电影")
        for (cand in candidates) {
            if (cand?.title == null) continue
            if (!curIsMovie && (cand.title.contains("剧场版") || cand.title.contains("大电影") || cand.title.contains("OVA"))) {
                continue
            }
            val candMeta = MobileDetailScreen.parseSeasonMeta(cand.title)
            val candKey = normalizeSeasonKey(candMeta.baseTitle)
            val exactBase = baseKey == candKey
            val prefixMatch =
                prefixKey.length >= 2 && (candKey == prefixKey || candKey.startsWith(prefixKey))
            if (!exactBase && !prefixMatch) continue

            var candSeason = 0
            var candLabel = ""
            if (candMeta.explicit) {
                candSeason = candMeta.seasonNumber
                candLabel = candMeta.seasonLabel
            } else if (!tmdbSpans.isNullOrEmpty()) {
                val arcS = TvTmdbArtworkClient.matchSeasonByArcName(cand.title, tmdbSpans)
                if (arcS > 0) {
                    candSeason = arcS
                    val sub = extractArcSubtitle(cand.title, mainPrefix)
                    candLabel = if (sub.isEmpty()) "第${arcS}季" else "第${arcS}季 · $sub"
                } else if (candKey == prefixKey) {
                    candSeason = 1
                    candLabel = "第1季"
                }
            } else if (exactBase && curMeta.explicit) {
                candSeason = 1
                candLabel = "第1季"
            }

            if (candSeason <= 0) continue
            if (!bySeason.containsKey(candSeason)) {
                bySeason[candSeason] = cand
                labels[candSeason] = candLabel
            }
        }
        if (bySeason.size < 2) return null
        return RelatedSeasons(curSeason, ArrayList(bySeason.keys), bySeason, labels, false)
    }

    private val RX_MOVIE_BRACKET_NOISE = Pattern.compile("\\[[^\\]]*\\]|【[^】]*】|\\([^)]*\\)|（[^）]*）")
    private val RX_MOVIE_SEQUEL_SUFFIX = Pattern.compile(
        "(?:[\\s:：·\\-—–]+)?(?:第\\s*([0-9一二三四五六七八九十]+)\\s*[部集]|[Pp]art\\s*([0-9]+|[IVX]+)|([2-9])|([ⅡⅢⅣⅤⅥⅦⅧⅨ])|(II|III|IV|VI|VII|VIII|IX))\\s*$",
    )
    private val RX_MOVIE_SUBTITLE_SPLIT = Pattern.compile("[:：·—–]|\\s+-\\s+")

    private fun stripMovieBracketNoise(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return RX_MOVIE_BRACKET_NOISE.matcher(raw).replaceAll(" ").replace("  ", " ").trim()
    }

    private fun parseMovieInstallment(title: String?): Pair<String, Int> {
        if (title.isNullOrBlank()) return "" to 0
        val clean = stripMovieBracketNoise(title)
        val m = RX_MOVIE_SEQUEL_SUFFIX.matcher(clean)
        if (m.find()) {
            val base = clean.substring(0, m.start()).trim().trimEnd(':', '：', '·', '-', '—', '–')
            val numTok = (1..m.groupCount()).firstNotNullOfOrNull { g -> m.group(g)?.takeIf { it.isNotBlank() } } ?: ""
            val num = when (numTok.uppercase(Locale.ROOT)) {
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
                else -> numTok.toIntOrNull() ?: 0
            }
            if (base.length >= 2 && num > 0) return base to num
        }
        val subParts = RX_MOVIE_SUBTITLE_SPLIT.split(clean, 2)
        if (subParts.size >= 2 && subParts[0].trim().length >= 2) {
            return subParts[0].trim() to 0
        }
        return clean to 1
    }

    @JvmStatic
    fun aggregateRelatedMovieSeries(
        currentVideo: Cms.Video?,
        candidates: List<Cms.Video>?,
    ): RelatedSeasons? {
        if (currentVideo?.title == null || candidates.isNullOrEmpty()) return null
        val (rawBase, curNum) = parseMovieInstallment(currentVideo.title)
        val baseKey = normalizeSeasonKey(rawBase)
        if (baseKey.length < 2) return null

        val matched = ArrayList<Pair<Cms.Video, Int>>()
        val seenIds = HashSet<String>()
        val curId = currentVideo.id ?: currentVideo.title
        seenIds.add(curId)
        matched.add(currentVideo to curNum)

        for (cand in candidates) {
            val cTitle = cand?.title?.trim() ?: continue
            val cId = cand.id ?: cTitle
            if (!seenIds.add(cId)) continue
            val cMeta = MobileDetailScreen.parseSeasonMeta(cTitle)
            if (cMeta.explicit) continue
            val (cBase, cNum) = parseMovieInstallment(cTitle)
            val cBaseKey = normalizeSeasonKey(cBase)
            val cFullKey = normalizeSeasonKey(stripMovieBracketNoise(cTitle))
            val sameFranchise =
                cBaseKey == baseKey ||
                    (baseKey.length >= 3 && (cFullKey == baseKey || cFullKey.startsWith(baseKey)))
            if (!sameFranchise) continue
            matched.add(cand to cNum)
        }
        if (matched.size < 2) return null

        matched.sortWith(
            compareBy<Pair<Cms.Video, Int>>(
                { if (it.second > 0) it.second else 99 },
                { TvTmdbArtworkClient.parseYearInt(it.first.year).let { y -> if (y > 0) y else 9999 } },
                { it.first.title ?: "" },
            )
        )

        val bySlot = TreeMap<Int, Cms.Video>()
        val labels = TreeMap<Int, String>()
        var curSlot = 1
        matched.forEachIndexed { idx, (vid, partNum) ->
            val slot = idx + 1
            if (Objects.equals(vid.id, currentVideo.id)) curSlot = slot
            val cleanTitle = stripMovieBracketNoise(vid.title).ifEmpty { vid.title ?: "" }
            val yr = TvTmdbArtworkClient.parseYearInt(vid.year)
            val yrSuffix = if (yr in 1900..2100) "（${yr}）" else ""
            val label =
                if (partNum > 0) "第${partNum}部 · $cleanTitle$yrSuffix"
                else "$cleanTitle$yrSuffix"
            bySlot[slot] = vid
            labels[slot] = label
        }
        return RelatedSeasons(curSlot, ArrayList(bySlot.keys), bySlot, labels, true)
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
        if (TvCuratedHome.isCuratedSite(site) || "cast" == site.key) return
        val curMeta = MobileDetailScreen.parseSeasonMeta(currentVideo.title)
        val isTvSeries = curMeta.explicit || ImmersivePoster.likelySeries(currentVideo)
        val (movieBase, _) = parseMovieInstallment(currentVideo.title)
        val baseTitle = if (isTvSeries) (curMeta.baseTitle?.trim() ?: "") else movieBase.trim()
        val baseKey = normalizeSeasonKey(baseTitle)
        if (baseKey.length < 2) return
        val mainPrefix = extractMainSeriesPrefix(baseTitle)
        val ticket = a.generation
        val searchScope = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        anchor.postDelayed(
            {
                if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@postDelayed
                a.submitPage {
                    try {
                        val combined = ArrayList<Cms.Video>()
                        val primaryQuery =
                            if (mainPrefix.isNotEmpty() && mainPrefix != baseTitle) mainPrefix else baseTitle
                        val foundPrimary = TvNativeCheckClient.fetchPage(a, searchScope, site, primaryQuery, 1).videos
                        if (foundPrimary != null) combined.addAll(foundPrimary)
                        if (primaryQuery != baseTitle) {
                            val foundBase = TvNativeCheckClient.fetchPage(a, searchScope, site, baseTitle, 1).videos
                            if (foundBase != null) combined.addAll(foundBase)
                        }
                        if (combined.isEmpty()) return@submitPage

                        val result = if (isTvSeries) {
                            var tmdbSpans: List<TvTmdbArtworkClient.SeasonSpan> = Collections.emptyList()
                            if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                                val art = TvTmdbArtworkClient.resolveArtwork(a, currentVideo, primaryQuery, currentVideo.year, true, null)
                                if (art?.seasonSpans != null) tmdbSpans = art.seasonSpans
                            }
                            aggregateRelatedSeasons(currentVideo, combined, tmdbSpans)
                        } else {
                            aggregateRelatedMovieSeries(currentVideo, combined)
                        } ?: return@submitPage
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@post
                            try {
                                onFound.accept(result)
                            } catch (_: Throwable) {
                            }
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
        val items = Array<String?>(nums.size) { i ->
            val sNum = nums[i]
            val target = seasons.videosBySeason[sNum]
            val label = seasons.labelsBySeason[sNum]
            val active = (target != null && Objects.equals(target.id, currentVideo.id)) || sNum == seasons.currentSeasonNumber
            if (active) activeIdx = i
            if (active) "● $label（当前）" else label
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle(if (seasons.isMovieSeries) "同源系列影片" else "选择季数")
            .setSingleChoiceItems(items, activeIdx) { _, which ->
                if (which < 0 || which >= nums.size) return@setSingleChoiceItems
                val sNum = nums[which]
                val targetVid = seasons.videosBySeason[sNum] ?: return@setSingleChoiceItems
                if (Objects.equals(targetVid.id, currentVideo.id)) return@setSingleChoiceItems
                if (fromPlayback) {
                    PlaybackController.releasePlayer(a)
                    if (a.current != null && a.current!!.player && a.back.isNotEmpty()) {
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
            val flow = CategoryFlow(a) {}
            flow.tag = "detail-season-buttons"
            flow.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))
            seasonPanel.addView(flow, LinearLayout.LayoutParams(-1, -2))
            for (sNum in seasons.seasonNumbers ?: emptyList()) {
                val targetVid = seasons.videosBySeason[sNum] ?: continue
                val sLabel = seasons.labelsBySeason[sNum] ?: ""
                val active = Objects.equals(targetVid.id, currentVideo.id) || sNum == seasons.currentSeasonNumber
                val btn =
                    a.button(sLabel, "detail-season:$sNum") {
                        if (!Objects.equals(targetVid.id, currentVideo.id)) {
                            show(a, site, targetVid, null)
                        }
                    }
                btn.isSingleLine = true
                btn.minWidth = 0
                btn.minimumWidth = 0
                btn.minHeight = a.dp(36f)
                btn.minimumHeight = a.dp(36f)
                btn.setPadding(a.dp(14f), a.dp(6f), a.dp(14f), a.dp(6f))
                if (active) {
                    btn.background = a.bg(0xff465c76.toInt(), 10f)
                    btn.setPadding(a.dp(14f), a.dp(6f), a.dp(14f), a.dp(6f))
                    btn.setOnFocusChangeListener { _, f ->
                        FocusMotion.style(
                            a,
                            btn,
                            f,
                            0xff465c76.toInt(),
                            MainActivity.WHITE,
                            10,
                            MainActivity.WHITE,
                            MainActivity.DARK,
                            true,
                            1.02f,
                        )
                        btn.setPadding(a.dp(14f), a.dp(6f), a.dp(14f), a.dp(6f))
                    }
                }
                flow.addView(btn)
            }
            if (onSeasonCount != null) {
                try {
                    onSeasonCount.accept(seasons.count())
                } catch (_: Throwable) {
                }
            }
        }
    }
}
