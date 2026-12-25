// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Future
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject

/**
 * Interactive TV in-series scraping & episode-correction hub. Works uniformly for ALL resources
 * (subscription CMS/plugins, cloud drives, AList, Emby, and local USB drives) and can be launched
 * from either the TV Detail Screen or the Player menu.
 */
internal object TvSeriesScrapeDialog {

    private val HTTP =
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

    private val OFFSET_PRESETS = intArrayOf(-24, -12, -3, -2, -1, 0, 1, 2, 3, 12, 24, 36, 50)
    private const val MAX_SCRAPE_BODY_BYTES = 2 * 1024 * 1024

    internal class MediaCandidate(
        @JvmField val source: String, // "douban" or "bangumi" or "tmdb"
        @JvmField val subjectId: String,
        @JvmField val kind: String, // "tv" or "movie" or "anime"
        @JvmField val title: String,
        @JvmField val year: String,
        @JvmField val score: Double,
        @JvmField val totalEpisodes: Int,
        @JvmField val posterUrl: String,
        @JvmField val synopsis: String,
    ) {
        fun displayLabel(): String {
            val src = if ("bangumi" == source) "Bangumi" else "豆瓣"
            val sb = StringBuilder()
            sb.append('[').append(src).append("] ").append(title)
            if (year.isNotEmpty()) sb.append(" (").append(year).append(')')
            if (score > 0.1) sb.append(String.format(Locale.US, " · %.1f分", score))
            if (totalEpisodes > 0) sb.append(" · ").append(totalEpisodes).append('集')
            return sb.toString()
        }
    }

    @JvmStatic
    fun isLikelyMovieVideo(site: Cms.Site?, video: Cms.Video?, activeLine: Cms.Line?): Boolean {
        if (video == null) return false
        val tag = video.tag?.trim().orEmpty()
        if ("电影" == tag) return true
        val title = video.title?.trim().orEmpty()
        if (TvSeriesScraper.extractSeasonNumber(title) > 0) return false
        val epCount = activeLine?.episodes?.size
            ?: video.lines?.firstOrNull()?.episodes?.size
            ?: 0
        if (epCount == 1) {
            val remarks = video.remarks?.trim().orEmpty()
            val ongoingTv = remarks.contains("更新至") || remarks.contains("全") && (remarks.contains("集") || remarks.contains("话"))
            if (!ongoingTv) return true
        }
        return false
    }

    @JvmStatic
    fun show(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        onUpdated: Runnable?,
    ) {
        if (a == null || video == null) return
        showUnifiedManualScrapeModal(a, site, video, activeLine, onUpdated)
    }

    @JvmStatic
    fun showUnifiedManualScrapeModal(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        onUpdated: Runnable?,
    ) {
        if (a == null || video == null) return
        if (a.isTvDevice()) {
            val sKey = site?.key ?: ""
            val vId = video.id ?: ""
            val rTitle = video.title?.trim() ?: ""
            com.poixtig.kino.compose.KinoComposeScrapeModal.show(
                a = a,
                site = site,
                video = video,
                activeLine = activeLine,
                onUpdated = onUpdated,
                onApplyCandidate = { cand, record, seasonFilter ->
                    if ("tmdb" == cand.source && "movie" != cand.kind) {
                        pickTmdbSeasonAndApply(a, sKey, vId, rTitle, video, cand, record, onUpdated, seasonFilter)
                    } else {
                        applyCandidateAsync(a, sKey, vId, rTitle, video, cand, record, onUpdated, -1)
                    }
                },
                onOpenAdvancedTools = {
                    showLegacySeriesToolHub(a, site, video, activeLine, onUpdated)
                },
            )
            return
        }
        val siteKey = site?.key ?: ""
        val videoId = video.id ?: ""
        val rawTitle = video.title?.trim() ?: ""
        val existing = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)
        val record = existing ?: SeriesScrapeStore.OverrideRecord()
        val initialParsed =
            TvSeriesScraper.parseScrapeQuery(
                if (record.matchedTitle.isNotEmpty()) record.matchedTitle else rawTitle,
            )
        val inferredSeason =
            if (initialParsed.seasonNumber > 0) {
                initialParsed.seasonNumber
            } else {
                TvSeriesScraper.inferVideoSeasonNumber(video)
            }
        val defaultQuery =
            if (initialParsed.baseTitle.isNotEmpty()) {
                initialParsed.baseTitle
            } else {
                TvSeriesScraper.cleanWorkTitle(rawTitle)
            }
        val activeSeasonFilter = intArrayOf(inferredSeason)

        val root = a.vertical()
        root.clipChildren = false
        root.clipToPadding = false
        root.setPadding(a.dp(4f), a.dp(2f), a.dp(4f), a.dp(4f))

        // 1. Search bar row: [input + QR] + [搜索]
        val searchRow = a.row()
        searchRow.gravity = Gravity.CENTER_VERTICAL
        searchRow.clipChildren = false
        searchRow.clipToPadding = false

        val input = EditText(a)
        input.isSingleLine = true
        input.setText(defaultQuery)
        input.setSelection(defaultQuery.length)
        input.setTextColor(MainActivity.WHITE)
        input.setHintTextColor(0x88ffffff.toInt())
        input.hint = "输入片名关键词（TMDB 精准刮削）"
        input.setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
        input.background = a.bg(TvDesignTokens.SURFACE_GLASS_LOW, 12f).apply {
            setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
        }
        val inLp = LinearLayout.LayoutParams(0, -2, 1f)
        inLp.rightMargin = a.dp(10f)
        searchRow.addView(TvQrInputHelper.wrap(a, input, "手动刮削关键词"), inLp)

        val searchBtn = Button(a)
        searchBtn.text = "搜索"
        searchBtn.isAllCaps = false
        searchBtn.textSize = 13.5f
        searchBtn.setTextColor(MainActivity.WHITE)
        searchBtn.setPadding(a.dp(18f), a.dp(10f), a.dp(18f), a.dp(10f))
        DetailScreen.styleGlassButton(a, searchBtn, false, false)
        searchBtn.setOnFocusChangeListener { _, hasFocus ->
            DetailScreen.styleGlassButton(a, searchBtn, hasFocus, false)
        }
        searchRow.addView(searchBtn, LinearLayout.LayoutParams(-2, -2))
        root.addView(searchRow, LinearLayout.LayoutParams(-1, -2))

        // 2. Filter tabs: [全部] [剧集] [电影] (TMDB-only, monochrome frosted glass)
        val filterRow = a.row()
        filterRow.gravity = Gravity.CENTER_VERTICAL
        val filterRowLp = LinearLayout.LayoutParams(-1, -2)
        filterRowLp.topMargin = a.dp(10f)
        filterRowLp.bottomMargin = a.dp(8f)
        val filterKeys = arrayOf("all", "tv", "movie")
        val filterLabels = arrayOf("全部", "剧集", "电影")
        val activeFilter = arrayOf("all")
        val filterBtns = arrayOfNulls<Button>(filterKeys.size)
        val allCandidates = ArrayList<MediaCandidate>()
        val listContainer = a.vertical()
        val statusTv = a.text("正在检索 TMDB…", 13f, 0xffc7cdd8.toInt())
        statusTv.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(6f))
        val dlgRef = arrayOfNulls<AppDialog>(1)

        val renderListRef = arrayOfNulls<Runnable>(1)
        val refreshFilterStyles = Runnable {
            for (i in filterKeys.indices) {
                val btn = filterBtns[i] ?: continue
                val selected = filterKeys[i] == activeFilter[0]
                val focused = btn.hasFocus()
                val bg = GradientDrawable()
                bg.cornerRadius = a.dp(18f).toFloat()
                if (focused) {
                    bg.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
                    bg.setStroke(maxOf(2, a.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
                    btn.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
                } else if (selected) {
                    bg.setColor(TvDesignTokens.SURFACE_GLASS_HIGH)
                    bg.setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_STRONG)
                    btn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                } else {
                    bg.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                    bg.setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
                    btn.setTextColor(TvDesignTokens.TEXT_SECONDARY)
                }
                btn.background = bg
                UiCompat.setElevation(btn, 0f)
            }
        }

        for (i in filterKeys.indices) {
            val idx = i
            val b = Button(a)
            b.text = filterLabels[i]
            b.isAllCaps = false
            b.textSize = 12.5f
            b.minHeight = 0
            b.minimumHeight = 0
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(a.dp(13f), a.dp(6f), a.dp(13f), a.dp(6f))
            b.setOnClickListener {
                activeFilter[0] = filterKeys[idx]
                refreshFilterStyles.run()
                renderListRef[0]?.run()
            }
            b.setOnFocusChangeListener { _, _ -> refreshFilterStyles.run() }
            val bLp = LinearLayout.LayoutParams(-2, -2)
            if (i > 0) bLp.leftMargin = a.dp(6f)
            filterRow.addView(b, bLp)
            filterBtns[i] = b
        }
        val seasonChipBtn = Button(a)
        seasonChipBtn.isAllCaps = false
        seasonChipBtn.textSize = 12f
        seasonChipBtn.minHeight = 0
        seasonChipBtn.minimumHeight = 0
        seasonChipBtn.minWidth = 0
        seasonChipBtn.minimumWidth = 0
        seasonChipBtn.setPadding(a.dp(11f), a.dp(6f), a.dp(11f), a.dp(6f))
        val refreshSeasonChip = Runnable {
            val sNum = activeSeasonFilter[0]
            if (sNum > 0) {
                seasonChipBtn.visibility = View.VISIBLE
                seasonChipBtn.text = "第 $sNum 季 ×"
                val focused = seasonChipBtn.hasFocus()
                val bg = GradientDrawable()
                bg.cornerRadius = a.dp(18f).toFloat()
                if (focused) {
                    bg.setColor(0xffffffff.toInt())
                    bg.setStroke(a.dp(2f), 0xffffffff.toInt())
                    seasonChipBtn.setTextColor(0xff090c14.toInt())
                } else {
                    bg.setColor(0x36ffffff)
                    bg.setStroke(a.dp(1f), 0x99ffffff.toInt())
                    seasonChipBtn.setTextColor(0xffffffff.toInt())
                }
                seasonChipBtn.background = bg
            } else {
                seasonChipBtn.visibility = View.GONE
            }
        }
        seasonChipBtn.setOnFocusChangeListener { _, _ -> refreshSeasonChip.run() }
        val sChipLp = LinearLayout.LayoutParams(-2, -2)
        sChipLp.leftMargin = a.dp(12f)
        filterRow.addView(seasonChipBtn, sChipLp)
        refreshSeasonChip.run()
        refreshFilterStyles.run()
        root.addView(filterRow, filterRowLp)
        root.addView(statusTv, LinearLayout.LayoutParams(-1, -2))

        // 3. Scrollable rich candidate list
        val scroll = ScrollView(a)
        scroll.isVerticalScrollBarEnabled = true
        listContainer.setPadding(a.dp(2f), a.dp(2f), a.dp(2f), a.dp(4f))
        scroll.addView(listContainer, LinearLayout.LayoutParams(-1, -2))
        val scrollLp = LinearLayout.LayoutParams(-1, a.dp(340f))
        root.addView(scroll, scrollLp)

        renderListRef[0] = Runnable {
            listContainer.removeAllViews()
            val filtered = ArrayList<MediaCandidate>()
            for (c in allCandidates) {
                if ("all" == activeFilter[0]) {
                    filtered.add(c)
                } else if ("movie" == activeFilter[0] && "movie" == c.kind) {
                    filtered.add(c)
                } else if ("tv" == activeFilter[0] && "movie" != c.kind) {
                    filtered.add(c)
                }
            }
            if (filtered.isEmpty()) {
                if (allCandidates.isEmpty() && !TvTmdbArtworkClient.hasValidApiKey(a)) {
                    statusTv.text = "未配置 TMDB API Key，请先在「设置 → 刮削与海报」配置后使用"
                } else {
                    statusTv.text =
                        if (allCandidates.isEmpty()) {
                            "未检索到 TMDB 匹配作品，请缩短或修改关键词后点击「搜索」"
                        } else {
                            "当前分类下无匹配项（全部 ${allCandidates.size} 条）"
                        }
                }
                statusTv.visibility = View.VISIBLE
                return@Runnable
            }
            statusTv.text = "共 ${filtered.size} 条（TMDB）· 点击即应用"
            statusTv.visibility = View.VISIBLE
            for (cand in filtered) {
                val isCurrent =
                    record.subjectId.isNotEmpty() &&
                        record.subjectId == cand.subjectId &&
                        record.metadataSource == cand.source
                val row = a.row()
                row.isFocusable = true
                row.isClickable = true
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(a.dp(10f), a.dp(8f), a.dp(10f), a.dp(8f))
                val cardBg = GradientDrawable()
                cardBg.setColor(if (isCurrent) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW)
                cardBg.cornerRadius = a.dp(10f).toFloat()
                cardBg.setStroke(maxOf(1, a.dp(1f)), if (isCurrent) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE)
                row.background = cardBg
                UiCompat.setElevation(row, 0f)
                row.setOnFocusChangeListener { v, hasFocus ->
                    cardBg.setColor(
                        if (hasFocus) 0xe61a1e29.toInt()
                        else if (isCurrent) TvDesignTokens.SURFACE_GLASS_HIGH
                        else TvDesignTokens.SURFACE_GLASS_LOW,
                    )
                    cardBg.setStroke(
                        maxOf(1, a.dp(if (hasFocus) 2f else 1f)),
                        if (hasFocus) TvDesignTokens.FOCUS_RIM_WHITE
                        else if (isCurrent) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE,
                    )
                    v.scaleX = if (hasFocus) 1.012f else 1f
                    v.scaleY = if (hasFocus) 1.012f else 1f
                }

                val posterView = ImageView(a)
                posterView.scaleType = ImageView.ScaleType.CENTER_CROP
                val posterBg = GradientDrawable()
                posterBg.setColor(0xff1b2130.toInt())
                posterBg.cornerRadius = a.dp(6f).toFloat()
                posterView.background = posterBg
                posterView.clipToOutline = true
                val pLp = LinearLayout.LayoutParams(a.dp(52f), a.dp(74f))
                pLp.rightMargin = a.dp(12f)
                row.addView(posterView, pLp)
                if (cand.posterUrl.isNotEmpty()) {
                    ImageLoader.loadPosterBitmap(
                        a,
                        cand.posterUrl,
                        a.dp(52f),
                        a.dp(74f),
                        a.generation,
                    ) { bmp ->
                        if (bmp != null && !bmp.isRecycled) posterView.setImageBitmap(bmp)
                    }
                }

                val infoCol = a.vertical()
                val titleStr = cand.title + if (isCurrent) "  [当前]" else ""
                val titleTv =
                    a.text(
                        titleStr,
                        15f,
                        TvDesignTokens.TEXT_PRIMARY,
                    )
                titleTv.typeface = Typeface.DEFAULT_BOLD
                titleTv.maxLines = 1
                titleTv.ellipsize = TextUtils.TruncateAt.END
                infoCol.addView(titleTv)

                val srcLabel =
                    when (cand.source) {
                        "tmdb" -> "TMDB"
                        "bangumi" -> "Bangumi"
                        else -> "豆瓣"
                    }
                val kindLabel =
                    when (cand.kind) {
                        "movie" -> "电影"
                        "anime" -> "动漫"
                        else -> "剧集"
                    }
                val meta = StringBuilder(srcLabel).append(" · ").append(kindLabel)
                if (cand.year.isNotEmpty()) meta.append(" · ").append(cand.year)
                if (cand.score > 0.1) {
                    meta.append(" · ★ ").append(String.format(Locale.US, "%.1f", cand.score))
                }
                if (cand.totalEpisodes > 0) meta.append(" · ").append(cand.totalEpisodes).append('集')
                val wantS = activeSeasonFilter[0]
                if (wantS > 0) {
                    if ("tmdb" == cand.source && "movie" != cand.kind) {
                        meta.append(" · 自动定位第").append(wantS).append('季')
                    } else if (TvSeriesScraper.parseScrapeQuery(cand.title).seasonNumber == wantS) {
                        meta.append(" · 匹配第").append(wantS).append('季')
                    }
                }
                val metaTv = a.text(meta.toString(), 12.2f, 0xff9fb0c8.toInt())
                metaTv.setPadding(0, a.dp(3f), 0, 0)
                infoCol.addView(metaTv)

                if (cand.synopsis.isNotEmpty()) {
                    val synTv = a.text(cand.synopsis, 11.8f, 0xbbcbd5e1.toInt())
                    synTv.maxLines = 2
                    synTv.ellipsize = TextUtils.TruncateAt.END
                    synTv.setPadding(0, a.dp(3f), 0, 0)
                    infoCol.addView(synTv)
                }

                row.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))
                row.setOnClickListener {
                    dlgRef[0]?.dismiss()
                    if ("tmdb" == cand.source && "movie" != cand.kind) {
                        pickTmdbSeasonAndApply(
                            a,
                            siteKey,
                            videoId,
                            rawTitle,
                            video,
                            cand,
                            record,
                            onUpdated,
                            activeSeasonFilter[0],
                        )
                    } else {
                        applyCandidateAsync(
                            a,
                            siteKey,
                            videoId,
                            rawTitle,
                            video,
                            cand,
                            record,
                            onUpdated,
                            -1,
                        )
                    }
                }
                val rLp = LinearLayout.LayoutParams(-1, -2)
                rLp.bottomMargin = a.dp(8f)
                listContainer.addView(row, rLp)
            }
        }

        val searchSeq = intArrayOf(0)
        val executeSearch = Runnable {
            var q = input.text.toString().trim()
            if (q.isEmpty()) q = defaultQuery
            if (q.isEmpty()) return@Runnable
            val parsedInput = TvSeriesScraper.parseScrapeQuery(q)
            if (parsedInput.seasonNumber > 0) {
                activeSeasonFilter[0] = parsedInput.seasonNumber
                refreshSeasonChip.run()
            }
            val baseQuerySnap = if (parsedInput.baseTitle.isNotEmpty()) parsedInput.baseTitle else q
            val targetSeasonSnap = activeSeasonFilter[0]
            val mySeq = ++searchSeq[0]
            val ticket = a.generation
            val preferAnime = isAnimeHint(site, video)
            val seasonHint = if (targetSeasonSnap > 0) "（自动匹配第${targetSeasonSnap}季）" else ""
            statusTv.text = "正在检索「$baseQuerySnap」$seasonHint…"
            statusTv.visibility = View.VISIBLE
            listContainer.removeAllViews()
            a.worker.execute {
                val found = searchAllCandidates(a, baseQuerySnap, preferAnime, targetSeasonSnap)
                a.ui.post {
                    if (a.isFinishing || ticket != a.generation || mySeq != searchSeq[0]) return@post
                    allCandidates.clear()
                    allCandidates.addAll(found)
                    renderListRef[0]?.run()
                }
            }
        }
        seasonChipBtn.setOnClickListener {
            activeSeasonFilter[0] = 0
            refreshSeasonChip.run()
            executeSearch.run()
        }

        searchBtn.setOnClickListener { executeSearch.run() }
        input.setOnEditorActionListener { _, _, _ ->
            executeSearch.run()
            true
        }

        val b =
            AppDialog.Builder(a)
                .setTitle("手动刮削")
                .setView(root)
                .setPositiveButton("不使用刮削") { _, _ ->
                    SeriesScrapeStore.remove(a, siteKey, videoId, rawTitle)
                    a.toast("已恢复片源默认信息")
                    onUpdated?.run()
                }
                .setNeutralButton("集数/排序修正") { _, _ ->
                    showLegacySeriesToolHub(a, site, video, activeLine, onUpdated)
                }
                .setNegativeButton("关闭", null)
        dlgRef[0] = b.show()
        executeSearch.run()
    }

    private fun showLegacySeriesToolHub(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        onUpdated: Runnable?,
    ) {
        if (a == null || video == null) return
        val siteKey = site?.key ?: ""
        val videoId = video.id ?: ""
        val rawTitle = video.title?.trim() ?: ""

        val existing = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)
        val recordRef = arrayOf(existing ?: SeriesScrapeStore.OverrideRecord())

        val line =
            activeLine
                ?: if (video.lines != null && video.lines.isNotEmpty()) video.lines[0] else null
        val episodes: List<Cms.Episode> = line?.episodes ?: emptyList()
        val scrapedRef = arrayOf(TvSeriesScraper.scrapeLine(rawTitle, episodes, recordRef[0]))

        val body = a.vertical()
        body.clipChildren = false
        body.clipToPadding = false
        body.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))

        val summaryView =
            a.text(
                buildStatusSummary(rawTitle, episodes, scrapedRef[0], recordRef[0]),
                13f,
                0xffd0d6e2.toInt(),
            )
        summaryView.setLineSpacing(a.dp(3f).toFloat(), 1f)
        summaryView.setPadding(a.dp(4f), 0, a.dp(4f), a.dp(10f))
        body.addView(summaryView, LinearLayout.LayoutParams(-1, -2))

        val titleViews = arrayOfNulls<TextView>(8)
        val badgeViews = arrayOfNulls<TextView>(8)
        val rowViews = arrayOfNulls<LinearLayout>(8)

        val refreshRows = Runnable {
            val rec = recordRef[0]
            scrapedRef[0] = TvSeriesScraper.scrapeLine(rawTitle, episodes, rec)
            val sc = scrapedRef[0]
            val effectiveSort =
                if (rec.sortPreferenceExplicit) rec.sortByScrapedEpisode else sc.sourceOrderScrambled
            summaryView.text = buildStatusSummary(rawTitle, episodes, sc, rec)

            val offsetText =
                if (rec.episodeOffset == 0) {
                    "0（无偏移）"
                } else {
                    (if (rec.episodeOffset > 0) "+" else "") + rec.episodeOffset
                }
            val titles =
                arrayOf(
                    "手动刮削剧集（TMDB）",
                    "集数整体偏移校正",
                    "↕ 按刮削集数智能排序",
                    "选集标题显示",
                    "隐藏预告 / 花絮 / SP 特辑",
                    "手动校正单集集号",
                    "绑定精准弹幕番剧（解决弹幕错集）",
                    "↺ 清除本剧刮削覆盖（恢复自动识别）",
                )
            val badges =
                arrayOf(
                    if (rec.metadataSource.isEmpty()) "去搜索" else "TMDB",
                    offsetText,
                    if (effectiveSort) "已开启" else "已关闭",
                    if (rec.preferRawEpisodeNames) "原始清理名" else "精简刮削名",
                    if (rec.hideSpecials) "已隐藏" else "全部显示",
                    if (rec.episodeNumberOverrides.isEmpty()) {
                        "未校正"
                    } else {
                        "已校正 ${rec.episodeNumberOverrides.size} 集"
                    },
                    if (rec.danmuAnimeId.isEmpty()) "未绑定" else "已绑定",
                    "重置",
                )
            val positiveBadges =
                booleanArrayOf(
                    rec.metadataSource.isNotEmpty(),
                    rec.episodeOffset != 0,
                    effectiveSort,
                    rec.preferRawEpisodeNames,
                    rec.hideSpecials,
                    rec.episodeNumberOverrides.isNotEmpty(),
                    rec.danmuAnimeId.isNotEmpty(),
                    false,
                )
            for (i in 0 until 8) {
                titleViews[i]?.text = titles[i]
                badgeViews[i]?.text = badges[i]
                val rv = rowViews[i]
                if (rv != null) {
                    styleScrapeRow(
                        a,
                        rv,
                        titleViews[i],
                        badgeViews[i],
                        rv.hasFocus(),
                        positiveBadges[i],
                    )
                }
            }
        }

        for (i in 0 until 8) {
            val which = i
            val row = a.row()
            row.tag = "scrape-opt:$i"
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
            row.minimumHeight = a.dp(44f)
            row.isFocusable = true
            row.isFocusableInTouchMode = false
            row.isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(row, false)

            val titleTv = a.text("", 13.5f, MainActivity.WHITE)
            titleTv.isSingleLine = true
            titleTv.ellipsize = TextUtils.TruncateAt.END
            row.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))

            val badgeTv = a.text("", 12f, 0xffd0d6e2.toInt())
            badgeTv.isSingleLine = true
            badgeTv.setTypeface(null, Typeface.BOLD)
            badgeTv.setPadding(a.dp(10f), a.dp(4f), a.dp(10f), a.dp(4f))
            val blp = LinearLayout.LayoutParams(-2, -2)
            blp.leftMargin = a.dp(10f)
            row.addView(badgeTv, blp)

            rowViews[i] = row
            titleViews[i] = titleTv
            badgeViews[i] = badgeTv

            row.setOnFocusChangeListener { _, _ -> refreshRows.run() }
            row.setOnClickListener {
                val rec = recordRef[0]
                val onSubUpdated = Runnable {
                    refreshRows.run()
                    onUpdated?.run()
                }
                when (which) {
                    0 -> showUnifiedManualScrapeModal(a, site, video, line, onSubUpdated)
                    1 -> showOffsetPicker(a, siteKey, videoId, rawTitle, rec, onSubUpdated)
                    2 -> {
                        val curSort =
                            if (rec.sortPreferenceExplicit) {
                                rec.sortByScrapedEpisode
                            } else {
                                scrapedRef[0].sourceOrderScrambled
                            }
                        rec.sortPreferenceExplicit = true
                        rec.sortByScrapedEpisode = !curSort
                        TvMdbListClient.invalidateCache()
                        SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec)
                        a.toast(
                            if (rec.sortByScrapedEpisode) "已开启按刮削集数智能排序" else "已切换为片源原始顺序",
                        )
                        refreshRows.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                    3 -> {
                        rec.preferRawEpisodeNames = !rec.preferRawEpisodeNames
                        TvMdbListClient.invalidateCache()
                        SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec)
                        a.toast(
                            if (rec.preferRawEpisodeNames) {
                                "已切换为原始清理名显示（适合复杂综艺/合集）"
                            } else {
                                "已恢复自动刮削精简名显示"
                            },
                        )
                        refreshRows.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                    4 -> {
                        rec.hideSpecials = !rec.hideSpecials
                        TvMdbListClient.invalidateCache()
                        SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec)
                        a.toast(if (rec.hideSpecials) "已隐藏预告与特辑" else "已恢复显示全部条目")
                        refreshRows.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                    5 ->
                        showEpisodeManualCorrectList(
                            a,
                            siteKey,
                            videoId,
                            rawTitle,
                            line,
                            rec,
                            onSubUpdated,
                        )
                    6 -> showDanmuAnimeBinder(a, siteKey, videoId, rawTitle, rec, onSubUpdated)
                    7 -> {
                        SeriesScrapeStore.remove(a, siteKey, videoId, rawTitle)
                        recordRef[0] = SeriesScrapeStore.OverrideRecord()
                        a.toast("已清除本剧刮削覆盖，恢复自动识别")
                        refreshRows.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                }
            }
            val rlp = LinearLayout.LayoutParams(-1, -2)
            rlp.bottomMargin = a.dp(6f)
            body.addView(row, rlp)
        }
        refreshRows.run()

        AppDialog.Builder(a)
            .setTitle("剧集内刮削与集数校正")
            .setWide(true)
            .setView(body)
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun buildStatusSummary(
        rawTitle: String,
        episodes: List<Cms.Episode>,
        scraped: TvSeriesScraper.ScrapedLine,
        record: SeriesScrapeStore.OverrideRecord,
    ): String =
        KinoSeriesScrapeDialogSupport.buildStatusSummary(rawTitle, episodes, scraped, record)

    private fun styleScrapeRow(
        a: MainActivity,
        row: LinearLayout,
        titleTv: TextView?,
        badgeTv: TextView?,
        focused: Boolean,
        positive: Boolean,
    ) {
        row.background =
            TvSurface.rounded(
                if (focused) 0xfff5f5f7.toInt() else 0x18ffffff,
                a.dp(12f).toFloat(),
                if (focused) 0xffffffff.toInt() else 0x24ffffff,
                maxOf(1, a.dp(if (focused) 1.5f else 1f)),
            )
        row.scaleX = if (focused && !a.reduced) 1.012f else 1f
        row.scaleY = if (focused && !a.reduced) 1.012f else 1f
        if (titleTv != null) {
            titleTv.setTextColor(if (focused) MainActivity.DARK else MainActivity.WHITE)
            titleTv.setTypeface(null, if (focused) Typeface.BOLD else Typeface.NORMAL)
        }
        if (badgeTv != null) {
            if (focused) {
                badgeTv.background =
                    TvSurface.rounded(0x1f000000, a.dp(999f).toFloat(), 0x33000000, 1)
                badgeTv.setTextColor(MainActivity.DARK)
            } else if (positive) {
                badgeTv.background =
                    TvSurface.rounded(0x33FFFFFF, a.dp(999f).toFloat(), 0x73FFFFFF, 1)
                badgeTv.setTextColor(0xFFE8ECF2.toInt())
            } else {
                badgeTv.background =
                    TvSurface.rounded(0x1effffff, a.dp(999f).toFloat(), 0x26ffffff, 1)
                badgeTv.setTextColor(0xffd0d6e2.toInt())
            }
        }
    }

    private fun showOffsetPicker(
        a: MainActivity,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        val labels = arrayOfNulls<String>(OFFSET_PRESETS.size)
        var checked = 5
        for (i in OFFSET_PRESETS.indices) {
            val v = OFFSET_PRESETS[i]
            if (v == record.episodeOffset) checked = i
            labels[i] =
                when {
                    v == 0 -> "0（不偏移 / 默认）"
                    v > 0 -> "+$v 集（例如源第1集实际为第${1 + v}集）"
                    else -> "$v 集（例如源多出 ${-v} 个前导项）"
                }
        }
        AppDialog.Builder(a)
            .setTitle("集数整体偏移校正")
            .setMessage("当多季连播或片源缺少前导集导致整体错位时，可统一修正显示集号与弹幕匹配集号。")
            .setSingleChoiceItems(labels, checked) { _, idx ->
                record.episodeOffset = OFFSET_PRESETS[idx]
                TvMdbListClient.invalidateCache()
                SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record)
                a.toast(
                    if (record.episodeOffset == 0) {
                        "已恢复集数偏移为 0"
                    } else {
                        "已设置集数偏移：${if (record.episodeOffset > 0) "+" else ""}${record.episodeOffset}"
                    },
                )
                onUpdated?.run()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEpisodeManualCorrectList(
        a: MainActivity,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        line: Cms.Line?,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
            a.toast("当前线路没有可校正的剧集")
            return
        }
        val scraped = TvSeriesScraper.scrapeLine(rawTitle, line.episodes, record)
        val count = minOf(scraped.episodes.size, 200)
        val labels = arrayOfNulls<String>(count)
        for (i in 0 until count) {
            val ep = scraped.episodes[i]
            val recognized =
                if (ep.isSpecial) {
                    "特辑：${ep.specialLabel}"
                } else if (ep.episodeNumber > 0) {
                    ep.cleanDisplayLabel + if (ep.manualOverride) "（已手动指定）" else ""
                } else {
                    "未识别集号"
                }
            labels[i] = "${i + 1}. ${ep.rawName}  →  $recognized"
        }
        AppDialog.Builder(a)
            .setTitle("选择要校正集号的条目")
            .setWide(true)
            .setItems(labels) { _, idx ->
                showSingleEpisodeNumberInput(
                    a,
                    siteKey,
                    videoId,
                    rawTitle,
                    line,
                    idx,
                    scraped.episodes[idx],
                    record,
                    onUpdated,
                )
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun showSingleEpisodeNumberInput(
        a: MainActivity,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        @Suppress("UNUSED_PARAMETER") line: Cms.Line?,
        sourceIndex: Int,
        current: TvSeriesScraper.ScrapedEpisode?,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        val input = EditText(a)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.isSingleLine = true
        input.setTextColor(MainActivity.WHITE)
        input.setHintTextColor(0x88ffffff.toInt())
        input.hint = "输入真实集号（如 5，留空则恢复自动识别）"
        if (current != null && current.episodeNumber > 0) {
            input.setText(current.episodeNumber.toString())
            input.setSelection(input.text.length)
        }
        input.setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
        input.background = a.bg(0x28ffffff, 12f)
        val box = a.vertical()
        box.clipChildren = false
        box.clipToPadding = false
        box.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))
        box.addView(TvQrInputHelper.wrap(a, input, "单集真实集号"), LinearLayout.LayoutParams(-1, -2))

        AppDialog.Builder(a)
            .setTitle("校正单集集号")
            .setMessage("原始条目：${current?.rawName ?: ""}")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val valStr = input.text.toString().trim()
                if (valStr.isEmpty()) {
                    record.episodeNumberOverrides.remove(sourceIndex)
                    a.toast("已清除该集手动覆盖")
                } else {
                    val num = TvSeriesScraper.parsePositiveInt(valStr)
                    if (num <= 0 || num > 5000) {
                        a.toast("请输入 1–5000 之间的有效集号")
                        return@setPositiveButton
                    }
                    record.episodeNumberOverrides[sourceIndex] = num
                    a.toast("已将该集校正为第 $num 集")
                }
                TvMdbListClient.invalidateCache()
                SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record)
                onUpdated?.run()
            }
            .setNegativeButton("取消", null)
            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
            .show()
    }

    private class TmdbSeasonInfo(
        val seasonNumber: Int,
        name: String?,
        val episodeCount: Int,
        airYear: String?,
        posterUrl: String?,
        overview: String?,
    ) {
        val name: String = name ?: ""
        val airYear: String = airYear ?: ""
        val posterUrl: String = posterUrl ?: ""
        val overview: String = overview ?: ""
    }

    private fun pickTmdbSeasonAndApply(
        a: MainActivity,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        video: Cms.Video?,
        cand: MediaCandidate,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
        preferredSeason: Int = 0,
    ) {
        a.toast(
            if (preferredSeason > 0) {
                "正在定位「${cand.title}」第 $preferredSeason 季…"
            } else {
                "正在获取「${cand.title}」季数列表…"
            },
        )
        val ticket = a.generation
        a.worker.execute {
            val seasons = fetchTmdbSeasons(a, cand.subjectId)
            a.ui.post {
                if (a.isFinishing || ticket != a.generation) return@post
                if (seasons.isEmpty()) {
                    applyCandidateAsync(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1)
                    return@post
                }
                // Auto-apply matched season directly without forcing a second modal!
                if (preferredSeason > 0) {
                    for (s in seasons) {
                        if (s.seasonNumber == preferredSeason) {
                            val seasonCand =
                                MediaCandidate(
                                    cand.source,
                                    cand.subjectId,
                                    cand.kind,
                                    cand.title,
                                    if (s.airYear.isEmpty()) cand.year else s.airYear,
                                    cand.score,
                                    if (s.episodeCount > 0) s.episodeCount else cand.totalEpisodes,
                                    if (s.posterUrl.isEmpty()) cand.posterUrl else s.posterUrl,
                                    if (s.overview.isEmpty()) cand.synopsis else s.overview,
                                )
                            applyCandidateAsync(
                                a,
                                siteKey,
                                videoId,
                                rawTitle,
                                video,
                                seasonCand,
                                record,
                                onUpdated,
                                s.seasonNumber,
                            )
                            return@post
                        }
                    }
                }
                if (seasons.size == 1) {
                    applyCandidateAsync(
                        a,
                        siteKey,
                        videoId,
                        rawTitle,
                        video,
                        cand,
                        record,
                        onUpdated,
                        seasons[0].seasonNumber,
                    )
                    return@post
                }
                var sourceEps = 0
                if (video?.lines != null) {
                    for (ln in video.lines) {
                        if (ln?.episodes != null && ln.episodes.size > sourceEps) {
                            sourceEps = ln.episodes.size
                        }
                    }
                }
                val srcEpSnap = sourceEps
                val offerFullSeries = seasons.size >= 2
                val offsetIdx = if (offerFullSeries) 1 else 0
                val labels = arrayOfNulls<String>(seasons.size + offsetIdx)
                if (offerFullSeries) {
                    labels[0] = "整部合集（自动跨季映射全部分集名称）"
                }
                for (i in seasons.indices) {
                    val s = seasons[i]
                    val sb = StringBuilder()
                    if (s.name.isNotEmpty()) {
                        sb.append(s.name)
                    } else if (s.seasonNumber == 0) {
                        sb.append("特别篇")
                    } else {
                        sb.append("第 ").append(s.seasonNumber).append(" 季")
                    }
                    if (s.episodeCount > 0) sb.append(" · ").append(s.episodeCount).append('集')
                    if (s.airYear.isNotEmpty()) sb.append(" · ").append(s.airYear)
                    labels[i + offsetIdx] = sb.toString()
                }
                AppDialog.Builder(a)
                    .setTitle("选择季数 · ${cand.title}")
                    .setItems(labels) { _, which ->
                        if (offerFullSeries && which == 0) {
                            record.episodeOffset = 0
                            applyCandidateAsync(
                                a,
                                siteKey,
                                videoId,
                                rawTitle,
                                video,
                                cand,
                                record,
                                onUpdated,
                                -1,
                            )
                            return@setItems
                        }
                        val sIdx = which - offsetIdx
                        if (sIdx in seasons.indices) {
                            val picked = seasons[sIdx]
                            val seasonCand =
                                MediaCandidate(
                                    cand.source,
                                    cand.subjectId,
                                    cand.kind,
                                    cand.title,
                                    if (picked.airYear.isEmpty()) cand.year else picked.airYear,
                                    cand.score,
                                    if (picked.episodeCount > 0) picked.episodeCount else cand.totalEpisodes,
                                    if (picked.posterUrl.isEmpty()) cand.posterUrl else picked.posterUrl,
                                    if (picked.overview.isEmpty()) cand.synopsis else picked.overview,
                                )
                            if (picked.seasonNumber > 0 && srcEpSnap >= 6 && picked.episodeCount >= srcEpSnap + 6) {
                                val secondOffset = maxOf(1, picked.episodeCount - srcEpSnap)
                                val splitOpts =
                                    arrayOf(
                                        "前半段（第 1–$srcEpSnap 集）",
                                        "后半段（第 ${secondOffset + 1}–${picked.episodeCount} 集 · 自动偏移 +$secondOffset）",
                                        "整季（不拆分 · 共 ${picked.episodeCount} 集）",
                                    )
                                AppDialog.Builder(a)
                                    .setTitle("TMDB 合并季分段 · ${cand.title}")
                                    .setItems(splitOpts) { _, splitIdx ->
                                        record.episodeOffset = if (splitIdx == 1) secondOffset else 0
                                        applyCandidateAsync(
                                            a,
                                            siteKey,
                                            videoId,
                                            rawTitle,
                                            video,
                                            seasonCand,
                                            record,
                                            onUpdated,
                                            picked.seasonNumber,
                                        )
                                    }
                                    .setNegativeButton("取消", null)
                                    .show()
                                return@setItems
                            }
                            applyCandidateAsync(
                                a,
                                siteKey,
                                videoId,
                                rawTitle,
                                video,
                                seasonCand,
                                record,
                                onUpdated,
                                picked.seasonNumber,
                            )
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    private fun fetchTmdbSeasons(a: MainActivity, tmdbId: String?): List<TmdbSeasonInfo> {
        val out = ArrayList<TmdbSeasonInfo>()
        val specials = ArrayList<TmdbSeasonInfo>()
        try {
            val key = TvTmdbArtworkClient.getApiKey(a)
            if (key.isNullOrEmpty() || tmdbId.isNullOrEmpty()) return out
            var apiBase = TvTmdbArtworkClient.getApiBaseUrl(a)
            var imgBase = TvTmdbArtworkClient.getImageBaseUrl(a)
            if (apiBase.isNullOrEmpty()) apiBase = "https://api.themoviedb.org"
            if (imgBase.isNullOrEmpty()) imgBase = "https://image.tmdb.org"
            apiBase = apiBase.trimEnd('/')
            imgBase = imgBase.trimEnd('/')
            val pathPrefix = if (apiBase.endsWith("/3")) "" else "/3"
            val imgPrefix = if (imgBase.endsWith("/t/p")) imgBase else "$imgBase/t/p"
            val bearer = TvTmdbArtworkClient.isBearerToken(key)
            val url =
                "$apiBase$pathPrefix/tv/$tmdbId?language=zh-CN" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(key, "UTF-8")}"
            val rb =
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0")
            if (bearer) rb.header("Authorization", "Bearer $key")
            var body: String? = null
            TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute().use { resp ->
                if (resp.isSuccessful) body = readBoundedUtf8(resp.body, MAX_SCRAPE_BODY_BYTES)
            }
            if (body.isNullOrEmpty()) return out
            val root = JSONObject(body!!)
            val seasons = root.optJSONArray("seasons") ?: return out
            for (i in 0 until seasons.length()) {
                val s = seasons.optJSONObject(i) ?: continue
                val sNum = s.optInt("season_number", -1)
                if (sNum < 0) continue
                val epCnt = s.optInt("episode_count", 0)
                val name = s.optString("name", "").trim()
                val air = s.optString("air_date", "").trim()
                val airYear = if (air.length >= 4) air.substring(0, 4) else ""
                val posterPath = s.optString("poster_path", "").trim()
                val poster = if (posterPath.startsWith("/")) "$imgPrefix/w342$posterPath" else ""
                val overview = s.optString("overview", "").trim()
                val info = TmdbSeasonInfo(sNum, name, epCnt, airYear, poster, overview)
                if (sNum == 0) {
                    if (epCnt > 0) specials.add(info)
                } else {
                    out.add(info)
                }
            }
            out.addAll(specials)
        } catch (_: Throwable) {
        }
        return out
    }

    private fun fetchTmdbSeasonEpisodeTitles(
        a: MainActivity,
        tmdbId: String?,
        seasonNumber: Int,
    ): Map<Int, String> {
        val out = LinkedHashMap<Int, String>()
        try {
            val key = TvTmdbArtworkClient.getApiKey(a)
            if (key.isNullOrEmpty() || tmdbId.isNullOrEmpty() || seasonNumber < 0) {
                return out
            }
            var apiBase = TvTmdbArtworkClient.getApiBaseUrl(a)
            if (apiBase.isNullOrEmpty()) apiBase = "https://api.themoviedb.org"
            apiBase = apiBase.trimEnd('/')
            val pathPrefix = if (apiBase.endsWith("/3")) "" else "/3"
            val bearer = TvTmdbArtworkClient.isBearerToken(key)
            val url =
                "$apiBase$pathPrefix/tv/$tmdbId/season/$seasonNumber?language=zh-CN" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(key, "UTF-8")}"
            val rb =
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0")
            if (bearer) rb.header("Authorization", "Bearer $key")
            var body: String? = null
            TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute().use { resp ->
                if (resp.isSuccessful) body = readBoundedUtf8(resp.body, MAX_SCRAPE_BODY_BYTES)
            }
            if (body.isNullOrEmpty()) return out
            val root = JSONObject(body!!)
            val eps = root.optJSONArray("episodes") ?: return out
            for (i in 0 until eps.length()) {
                val ep = eps.optJSONObject(i) ?: continue
                val num = ep.optInt("episode_number", i + 1)
                val name = ep.optString("name", "").trim()
                if (num > 0 && name.isNotEmpty()) {
                    out[num] = name
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun applyCandidateAsync(
        a: MainActivity,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        video: Cms.Video?,
        cand: MediaCandidate,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
        tmdbSeasonNumber: Int = -1,
    ) {
        val seasonSuffix = if (tmdbSeasonNumber > 0) " 第${tmdbSeasonNumber}季" else ""
        a.toast("正在同步「${cand.title}$seasonSuffix」分集信息…")
        a.worker.execute {
            var epTitles: Map<Int, String> = LinkedHashMap()
            var poster = cand.posterUrl
            var synopsis = cand.synopsis
            var score = cand.score
            var totalEps = cand.totalEpisodes
            var year = cand.year

            if ("tmdb" == cand.source && tmdbSeasonNumber >= 0) {
                epTitles = fetchTmdbSeasonEpisodeTitles(a, cand.subjectId, tmdbSeasonNumber)
                if (epTitles.isNotEmpty() && totalEps <= 0) {
                    totalEps = epTitles.size
                }
            } else if ("bangumi" == cand.source) {
                epTitles = fetchBangumiEpisodeTitles(cand.subjectId)
            } else if ("douban" == cand.source) {
                val detail = fetchDoubanDetail(cand.kind, cand.subjectId)
                if (detail != null) {
                    val intro = detail.optString("intro", "").trim()
                    if (intro.isNotEmpty()) synopsis = intro
                    val pic = detail.optJSONObject("pic")
                    if (pic != null) {
                        val large = pic.optString("large", "").trim()
                        if (large.isNotEmpty()) poster = large
                    }
                    val rating = detail.optJSONObject("rating")
                    if (rating != null && rating.optDouble("value", 0.0) > 0) {
                        score = rating.optDouble("value", score)
                    }
                    val epCnt = detail.optInt("episodes_count", 0)
                    if (epCnt > 0) totalEps = epCnt
                    val y = detail.optString("year", "").trim()
                    if (y.isNotEmpty()) year = y
                }
            }

            val sameWork =
                cand.subjectId == record.subjectId && cand.source == record.metadataSource
            record.matchedTitle = cand.title
            record.metadataSource = cand.source
            record.subjectId = cand.subjectId
            record.posterUrl = poster
            record.synopsis = synopsis
            record.year = year
            record.doubanScore = score
            record.totalEpisodes = totalEps
            record.danmuTitleOverride = cand.title
            if (epTitles.isNotEmpty()) {
                record.officialEpisodeTitles.clear()
                record.officialEpisodeTitles.putAll(epTitles)
            }
            var backdropUrl: String? = if (sameWork) record.backdropUrl else ""
            var logoUrl = ""
            if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                val artParsed = TvSeriesScraper.parseScrapeQuery(rawTitle)
                val artTargetSeason = artParsed.seasonNumber
                var tmdb: TvTmdbArtworkClient.ArtworkResult? = null
                if ("tmdb".equals(cand.source, ignoreCase = true) && cand.subjectId.trim().isNotEmpty()) {
                    tmdb =
                        TvTmdbArtworkClient.resolveArtworkById(
                            a,
                            if ("movie" == cand.kind) "movie" else "tv",
                            cand.subjectId,
                            cand.title,
                            artTargetSeason,
                        )
                }
                if (tmdb == null) {
                    val candParsed = TvSeriesScraper.parseScrapeQuery(cand.title)
                    val artQueryTitle =
                        if (candParsed.baseTitle.isNotEmpty()) candParsed.baseTitle else cand.title
                    tmdb =
                        TvTmdbArtworkClient.resolveArtwork(
                            a,
                            artQueryTitle,
                            year,
                            "movie" != cand.kind,
                        )
                }
                if (tmdb != null) {
                    if (tmdb.hasBackdrop()) {
                        backdropUrl = tmdb.backdropUrl
                    } else if (tmdb.backdropOriginalUrl.isNotEmpty()) {
                        backdropUrl = tmdb.backdropOriginalUrl
                    } else if (tmdb.seasonPosterUrl.isNotEmpty()) {
                        backdropUrl = tmdb.seasonPosterUrl
                    }
                    if (tmdb.seasonPosterUrl.isNotEmpty()) {
                        record.posterUrl = tmdb.seasonPosterUrl
                    }
                    if (tmdb.overview.isNotEmpty() && record.synopsis.isEmpty()) {
                        record.synopsis = tmdb.overview
                    }
                    if (tmdb.hasLogo()) logoUrl = tmdb.logoUrl
                }
            }
            if (logoUrl.isEmpty()) {
                val galleryUrl =
                    TvClearLogoResolver.findPreferredGalleryLogo(
                        cand.title,
                        year,
                        "movie" != cand.kind,
                    )
                if (!galleryUrl.isNullOrEmpty()) {
                    logoUrl = galleryUrl
                } else if (sameWork) {
                    logoUrl = record.logoUrl
                }
            }
            record.backdropUrl = backdropUrl ?: ""
            record.logoUrl = logoUrl
            TvMdbListClient.invalidateCache()
            TvEpisodeMetadata.clearCache()
            com.poixtig.kino.compose.clearComposeEpisodeMetaCache()
            ImmersivePoster.invalidateCachedBackdrop(a, rawTitle, video?.year ?: "")
            ImmersivePoster.invalidateCachedBackdrop(a, cand.title, year)
            SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record)
            if (record.backdropUrl.isNotEmpty() || record.logoUrl.isNotEmpty()) {
                SeriesScrapeStore.saveArtworkOverride(
                    a,
                    siteKey,
                    videoId,
                    cand.title,
                    record.backdropUrl,
                    record.logoUrl,
                )
            }

            val hydratedCount = epTitles.size
            a.ui.post {
                if (a.isFinishing) return@post
                applyOverrideToVideo(video, record)
                var msg = "已绑定「${cand.title}」"
                if (hydratedCount > 0) {
                    msg += " · 已同步 $hydratedCount 集官方标题"
                }
                a.toast(msg)
                onUpdated?.run()
            }
        }
    }

    @JvmStatic
    fun applyOverrideToVideo(video: Cms.Video?, record: SeriesScrapeStore.OverrideRecord?) {
        KinoSeriesScrapeDialogSupport.applyOverrideToVideo(video, record)
    }

    private fun showDanmuAnimeBinder(
        a: MainActivity,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        val cfg = DanmuSettingsPanel.loadConfig(a, a.isTvDevice())
        val provider = cfg.createProvider()
        if (provider.configuredOrigins.isEmpty()) {
            a.toast("尚未配置弹幕服务源，请先在播放器的「弹幕设置」中填写弹幕服务器地址")
            return
        }
        val defaultQuery =
            if (record.danmuTitleOverride.isNotEmpty()) {
                record.danmuTitleOverride
            } else if (record.matchedTitle.isNotEmpty()) {
                record.matchedTitle
            } else {
                TvSeriesScraper.cleanWorkTitle(rawTitle)
            }
        val input = EditText(a)
        input.isSingleLine = true
        input.setText(defaultQuery)
        input.setSelection(defaultQuery.length)
        input.setTextColor(MainActivity.WHITE)
        input.setHintTextColor(0x88ffffff.toInt())
        input.hint = "输入番剧 / 剧集名称搜索弹幕库"
        input.setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
        input.background = a.bg(0x28ffffff, 12f)
        val box = a.vertical()
        box.clipChildren = false
        box.clipToPadding = false
        box.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))
        box.addView(TvQrInputHelper.wrap(a, input, "弹幕番剧名称"), LinearLayout.LayoutParams(-1, -2))

        AppDialog.Builder(a)
            .setTitle("绑定精准弹幕番剧")
            .setMessage("绑定后，本剧所有剧集都将固定从所选番剧按刮削后的真实集号拉取弹幕。")
            .setView(box)
            .setPositiveButton("搜索弹幕库") { _, _ ->
                val typed = input.text.toString().trim()
                val q = typed.ifEmpty { defaultQuery }
                a.toast("正在检索弹幕番剧「$q」…")
                a.worker.execute {
                    try {
                        val token = DanmuProvider.CancellationToken()
                        val found =
                            provider.matchOrSearch(DanmuProvider.MatchQuery(q, "", 0, 0L), token)
                        val uniqueAnime = LinkedHashMap<String, DanmuProvider.Candidate>()
                        if (found != null) {
                            for (c in found) {
                                if (c == null || c.animeId.isNullOrEmpty()) continue
                                val k = "${c.sourceOrigin}|${c.animeId}"
                                if (!uniqueAnime.containsKey(k)) {
                                    uniqueAnime[k] = c
                                }
                            }
                        }
                        val animeList = ArrayList(uniqueAnime.values)
                        a.ui.post {
                            if (a.isFinishing) return@post
                            if (animeList.isEmpty()) {
                                a.toast("弹幕库未找到匹配番剧，请更换关键词")
                                return@post
                            }
                            val opts =
                                Array(animeList.size) { i ->
                                    val c = animeList[i]
                                    "${c.animeTitle}  (ID: ${c.animeId})"
                                }
                            AppDialog.Builder(a)
                                .setTitle("选择要绑定的弹幕番剧")
                                .setWide(true)
                                .setItems(opts) { _, idx ->
                                    val picked = animeList[idx]
                                    record.danmuAnimeId = picked.animeId
                                    record.danmuTitleOverride = picked.animeTitle
                                    record.danmuOrigin = picked.sourceOrigin
                                    TvMdbListClient.invalidateCache()
                                    SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, record)
                                    a.toast("已绑定弹幕番剧：${picked.animeTitle}")
                                    onUpdated?.run()
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        }
                    } catch (e: Exception) {
                        AppLog.w("TvSeriesScrapeDialog", "Danmu search failed", e)
                        a.ui.post { a.toast("弹幕番剧搜索失败，请检查弹幕服务地址") }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
            .show()
    }

    @JvmStatic
    fun isAnimeHint(site: Cms.Site?, video: Cms.Video?): Boolean =
        KinoSeriesScrapeDialogSupport.isAnimeHint(site, video)

    @JvmStatic
    fun searchDoubanAndBangumi(query: String): List<MediaCandidate> =
        searchAllCandidates(MainActivity.activeActivity, query, false)

    private class CachedScrapeEntry(
        val items: List<MediaCandidate>,
        val savedAtMs: Long,
    )

    private const val SCRAPE_CACHE_TTL_MS = 10L * 60L * 1000L
    private const val SCRAPE_CACHE_MAX_ENTRIES = 64
    private val SCRAPE_CACHE = LinkedHashMap<String, CachedScrapeEntry>(32, 0.75f, true)
    private val SCRAPE_POOL: ThreadPoolExecutor = ThreadPoolExecutor(
        4,
        4,
        20L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { r ->
        Thread(r, "kino-scrape-io").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

    @JvmStatic
    @JvmOverloads
    fun searchAllCandidates(
        a: MainActivity?,
        query: String,
        preferAnime: Boolean,
        explicitTargetSeason: Int = 0,
    ): List<MediaCandidate> =
        searchAllCandidatesProgressive(a, query, preferAnime, explicitTargetSeason, null)

    @JvmStatic
    fun searchAllCandidatesProgressive(
        a: MainActivity?,
        query: String,
        preferAnime: Boolean,
        explicitTargetSeason: Int = 0,
        onPartial: ((List<MediaCandidate>) -> Unit)? = null,
    ): List<MediaCandidate> {
        val merged = ArrayList<MediaCandidate>()
        if (a == null || !TvTmdbArtworkClient.hasValidApiKey(a)) return merged
        val parsed = TvSeriesScraper.parseScrapeQuery(query)
        val baseTitle =
            if (parsed.baseTitle.isNotEmpty()) parsed.baseTitle else TvSeriesScraper.cleanWorkTitle(query)
        if (baseTitle.isEmpty()) return merged
        val targetSeason =
            if (explicitTargetSeason > 0) explicitTargetSeason else parsed.seasonNumber
        val targetYear = if (parsed.year.isNotEmpty()) parsed.year else extractOptionalYear(query)
        val cacheKey = "${baseTitle.lowercase()}|$targetSeason|$preferAnime|$targetYear"
        val now = System.currentTimeMillis()
        synchronized(SCRAPE_CACHE) {
            val hit = SCRAPE_CACHE[cacheKey]
            if (hit != null && (now - hit.savedAtMs) < SCRAPE_CACHE_TTL_MS) {
                return ArrayList(hit.items)
            }
        }

        val shortPrefix = TvTmdbArtworkClient.extractAnimeShortPrefix(baseTitle)
        val hasAltPrefix = shortPrefix.isNotEmpty() && shortPrefix != baseTitle

        // Fire primary and short-prefix TMDB searches concurrently instead of sequential waterfall
        val primaryFuture: Future<List<MediaCandidate>> =
            SCRAPE_POOL.submit<List<MediaCandidate>> { searchTmdb(a, baseTitle) }
        val secondaryFuture: Future<List<MediaCandidate>>? = if (hasAltPrefix) {
            SCRAPE_POOL.submit<List<MediaCandidate>> { searchTmdb(a, shortPrefix) }
        } else {
            null
        }

        val seenKeys = HashSet<String>()
        val primaryList = try {
            primaryFuture.get(4000L, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            primaryFuture.cancel(true)
            emptyList()
        }
        for (c in primaryList) {
            if (seenKeys.add("${c.source}:${c.subjectId}")) merged.add(c)
        }
        if (merged.size > 1) {
            merged.sortWith { c1, c2 ->
                val sa = scoreCandidateWithSeason(baseTitle, baseTitle, targetSeason, targetYear, preferAnime, c1)
                val sb = scoreCandidateWithSeason(baseTitle, baseTitle, targetSeason, targetYear, preferAnime, c2)
                sb.compareTo(sa)
            }
        }
        // Deliver primary results immediately so UI renders list without waiting for secondary enrichment
        if (merged.isNotEmpty() && onPartial != null && secondaryFuture != null) {
            onPartial(ArrayList(merged))
        }

        if (secondaryFuture != null) {
            val secondaryList = try {
                secondaryFuture.get(2200L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                secondaryFuture.cancel(true)
                emptyList()
            }
            var addedExtra = false
            for (c in secondaryList) {
                if (seenKeys.add("${c.source}:${c.subjectId}")) {
                    merged.add(c)
                    addedExtra = true
                }
            }
            if (addedExtra && merged.size > 1) {
                merged.sortWith { c1, c2 ->
                    val sa = scoreCandidateWithSeason(baseTitle, baseTitle, targetSeason, targetYear, preferAnime, c1)
                    val sb = scoreCandidateWithSeason(baseTitle, baseTitle, targetSeason, targetYear, preferAnime, c2)
                    sb.compareTo(sa)
                }
            }
        }

        if (merged.isNotEmpty()) {
            synchronized(SCRAPE_CACHE) {
                if (SCRAPE_CACHE.size >= SCRAPE_CACHE_MAX_ENTRIES) {
                    val eldest = SCRAPE_CACHE.entries.iterator().next().key
                    SCRAPE_CACHE.remove(eldest)
                }
                SCRAPE_CACHE[cacheKey] = CachedScrapeEntry(ArrayList(merged), System.currentTimeMillis())
            }
        }
        return merged
    }

    private fun scoreCandidateWithSeason(
        scoringQuery: String,
        baseTitle: String,
        targetSeason: Int,
        targetYear: String,
        preferAnime: Boolean,
        c: MediaCandidate,
    ): Int =
        KinoSeriesScrapeDialogSupport.scoreCandidateWithSeason(
            scoringQuery,
            baseTitle,
            targetSeason,
            targetYear,
            preferAnime,
            c,
        )

    private fun searchTmdbEndpoint(
        apiBase: String,
        pathPrefix: String,
        imgPrefix: String,
        key: String,
        bearer: Boolean,
        endpoint: String,
        forcedType: String,
        query: String,
        maxItems: Int,
    ): List<MediaCandidate> {
        val out = ArrayList<MediaCandidate>()
        try {
            val url =
                "$apiBase$pathPrefix/$endpoint?language=zh-CN&include_adult=false&query=${URLEncoder.encode(query, "UTF-8")}" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(key, "UTF-8")}"
            val rb =
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0")
            if (bearer) rb.header("Authorization", "Bearer $key")
            var body: String? = null
            TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    body = readBoundedUtf8(resp.body, MAX_SCRAPE_BODY_BYTES)
                }
            }
            if (body.isNullOrEmpty()) return out
            val root = JSONObject(body!!)
            val results = root.optJSONArray("results") ?: return out
            for (i in 0 until results.length()) {
                if (out.size >= maxItems) break
                val obj = results.optJSONObject(i) ?: continue
                val mediaType = forcedType.ifEmpty { obj.optString("media_type", "") }
                if ("tv" != mediaType && "movie" != mediaType) continue
                val title =
                    if ("movie" == mediaType) {
                        obj.optString("title", "").trim()
                    } else {
                        obj.optString("name", "").trim()
                    }
                if (title.isEmpty()) continue
                val dateStr =
                    if ("movie" == mediaType) {
                        obj.optString("release_date", "")
                    } else {
                        obj.optString("first_air_date", "")
                    }
                val year = if (dateStr.length >= 4) dateStr.substring(0, 4) else ""
                val posterPath = obj.optString("poster_path", "").trim()
                val poster = if (posterPath.startsWith("/")) "$imgPrefix/w342$posterPath" else ""
                var isAnimation = false
                val genres = obj.optJSONArray("genre_ids")
                if (genres != null) {
                    for (g in 0 until genres.length()) {
                        if (genres.optInt(g) == 16) {
                            isAnimation = true
                            break
                        }
                    }
                }
                val kind = if ("movie" == mediaType) "movie" else if (isAnimation) "anime" else "tv"
                val score = obj.optDouble("vote_average", 0.0)
                val overview = obj.optString("overview", "").trim()
                val id = obj.optInt("id").toString()
                out.add(MediaCandidate("tmdb", id, kind, title, year, score, 0, poster, overview))
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun searchTmdb(a: MainActivity, query: String): List<MediaCandidate> {
        val out = ArrayList<MediaCandidate>()
        try {
            val key = TvTmdbArtworkClient.getApiKey(a)
            if (key.isNullOrEmpty()) return out
            var apiBase = TvTmdbArtworkClient.getApiBaseUrl(a)
            var imgBase = TvTmdbArtworkClient.getImageBaseUrl(a)
            if (apiBase.isNullOrEmpty()) apiBase = "https://api.themoviedb.org"
            if (imgBase.isNullOrEmpty()) imgBase = "https://image.tmdb.org"
            apiBase = apiBase.trimEnd('/')
            imgBase = imgBase.trimEnd('/')
            val pathPrefix = if (apiBase.endsWith("/3")) "" else "/3"
            val imgPrefix = if (imgBase.endsWith("/t/p")) imgBase else "$imgBase/t/p"
            val bearer = TvTmdbArtworkClient.isBearerToken(key)
            val seen = HashSet<String>()
            // For short titles like 《一一》, /search/multi top slots are often crowded by "person" hits;
            // query /search/movie + /search/tv directly alongside /search/multi so famous short titles always appear.
            val multi = searchTmdbEndpoint(apiBase, pathPrefix, imgPrefix, key, bearer, "search/multi", "", query, 12)
            for (c in multi) {
                if (seen.add("${c.kind}:${c.subjectId}")) out.add(c)
            }
            if (query.trim().length <= 4 || out.size < 4) {
                val movies = searchTmdbEndpoint(apiBase, pathPrefix, imgPrefix, key, bearer, "search/movie", "movie", query, 8)
                for (c in movies) {
                    if (seen.add("${c.kind}:${c.subjectId}")) out.add(c)
                }
                val tvs = searchTmdbEndpoint(apiBase, pathPrefix, imgPrefix, key, bearer, "search/tv", "tv", query, 8)
                for (c in tvs) {
                    if (seen.add("${c.kind}:${c.subjectId}")) out.add(c)
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun extractOptionalYear(raw: String): String =
        KinoSeriesScrapeDialogSupport.extractOptionalYear(raw)

    @JvmStatic
    fun fetchDoubanDetail(kind: String, subjectId: String?): JSONObject? {
        if (subjectId.isNullOrEmpty()) return null
        try {
            val url = "https://m.douban.com/rexxar/api/v2/$kind/$subjectId"
            val body =
                httpGet(
                    url,
                    "https://m.douban.com/",
                    "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36",
                )
            if (body.trim().startsWith("{")) {
                return JSONObject(body)
            }
        } catch (_: Exception) {
        }
        return null
    }

    @JvmStatic
    fun fetchBangumiEpisodeTitles(subjectId: String?): Map<Int, String> {
        val map = LinkedHashMap<Int, String>()
        if (subjectId.isNullOrEmpty()) return map
        try {
            val url =
                "https://api.bgm.tv/v0/episodes?subject_id=" +
                    URLEncoder.encode(subjectId, StandardCharsets.UTF_8.name()) +
                    "&type=0&limit=100"
            val body = httpGet(url, null, "Kino/0.0.1 (AndroidTV)")
            if (body.isEmpty()) return map
            val root = JSONObject(body)
            val data = root.optJSONArray("data") ?: return map
            for (i in 0 until data.length()) {
                val ep = data.optJSONObject(i) ?: continue
                val epNum = ep.optDouble("ep", ep.optDouble("sort", 0.0)).roundToInt()
                if (epNum <= 0) continue
                val nameCn = ep.optString("name_cn", "").trim()
                val name = nameCn.ifEmpty { ep.optString("name", "").trim() }
                if (name.isNotEmpty()) {
                    map[epNum] = name
                }
            }
        } catch (_: Exception) {
        }
        return map
    }

    @Throws(IOException::class)
    private fun httpGet(url: String, referer: String?, ua: String): String =
        httpGetWithCookie(url, referer, ua, null)

    @Throws(IOException::class)
    private fun httpGetWithCookie(
        url: String,
        referer: String?,
        ua: String,
        cookie: String?,
    ): String {
        val rb =
            Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept", "application/json, text/plain, */*")
        if (!referer.isNullOrEmpty()) {
            rb.header("Referer", referer)
        }
        if (!cookie.isNullOrEmpty()) {
            rb.header("Cookie", cookie)
        }
        HTTP.newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful) return ""
            return readBoundedUtf8(resp.body, MAX_SCRAPE_BODY_BYTES) ?: ""
        }
    }

    @Throws(IOException::class)
    private fun readBoundedUtf8(body: ResponseBody?, maxBytes: Int): String? {
        if (body == null || maxBytes <= 0) return null
        if (body.contentLength() > maxBytes) return null
        body.byteStream().use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                if (out.size() + n > maxBytes) return null
                out.write(buf, 0, n)
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }
}
