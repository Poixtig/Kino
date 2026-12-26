// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.content.DialogInterface
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.compose.KinoComposeScrapeModal
import com.poixtig.kino.compose.clearComposeEpisodeMetaCache
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoHttpClient
import com.poixtig.kino.core.KinoSettingsRepository
import com.poixtig.kino.scrape.KinoSeriesScrapeDialogSupport
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject

/**
 * Unified TV metadata scraping, season/episode alignment, and Danmu binding hub.
 */
internal object TvSeriesScrapeDialog {

    private val HTTP_CLIENT = KinoHttpClient.withTimeouts(
        connectMs = 6_000,
        readMs = 8_000,
        followRedirects = true,
    )

    private val OFFSET_CHOICES = intArrayOf(-24, -12, -3, -2, -1, 0, 1, 2, 3, 12, 24, 36, 50)
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val CACHE_TTL_MS = 10L * 60L * 1000L
    private const val CACHE_CAPACITY = 64
    private const val DEFAULT_TMDB_API_BASE = "https://api.themoviedb.org"
    private const val DEFAULT_TMDB_IMG_BASE = "https://image.tmdb.org"

    private val candidateCache = LinkedHashMap<String, CacheEntry>(32, 0.75f, true)
    private val scrapeExecutor: ExecutorService
        get() = KinoExecutors.racePool()

    private class CacheEntry(
        val candidates: List<MediaCandidate>,
        val timestampMs: Long,
    )

    private class TmdbEndpointConfig(
        val apiKey: String,
        val apiPrefix: String,
        val imgPrefix: String,
        val isBearer: Boolean,
    )

    private class TmdbSeasonMeta(
        val seasonNumber: Int,
        val name: String,
        val episodeCount: Int,
        val airYear: String,
        val posterUrl: String,
        val overview: String,
    )

    internal class MediaCandidate(
        @JvmField val source: String,
        @JvmField val subjectId: String,
        @JvmField val kind: String,
        @JvmField val title: String,
        @JvmField val year: String,
        @JvmField val score: Double,
        @JvmField val totalEpisodes: Int,
        @JvmField val posterUrl: String,
        @JvmField val synopsis: String,
    ) {
        fun displayLabel(): String {
            val tag = if ("bangumi" == source) "Bangumi" else "豆瓣"
            val sb = StringBuilder().append('[').append(tag).append("] ").append(title)
            if (year.isNotEmpty()) sb.append(" (").append(year).append(')')
            if (score > 0.1) sb.append(String.format(Locale.US, " · %.1f分", score))
            if (totalEpisodes > 0) sb.append(" · ").append(totalEpisodes).append('集')
            return sb.toString()
        }
    }

    @JvmStatic
    fun isLikelyMovieVideo(site: Cms.Site?, video: Cms.Video?, activeLine: Cms.Line?): Boolean {
        if (video == null) return false
        if ("电影" == video.tag?.trim().orEmpty()) return true
        val title = video.title?.trim().orEmpty()
        if (TvSeriesScraper.extractSeasonNumber(title) > 0) return false
        val epCount = activeLine?.episodes?.size
            ?: video.lines?.firstOrNull()?.episodes?.size
            ?: 0
        if (epCount == 1) {
            val remarks = video.remarks?.trim().orEmpty()
            val ongoingSeries = remarks.contains("更新至") ||
                (remarks.contains("全") && (remarks.contains("集") || remarks.contains("话")))
            if (!ongoingSeries) return true
        }
        return false
    }

    @JvmStatic
    fun show(
        a: KinoAppHost?,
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
        a: KinoAppHost?,
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        onUpdated: Runnable?,
    ) {
        if (a == null || video == null) return
        val siteKey = site?.key.orEmpty()
        val videoId = video.id.orEmpty()
        val rawTitle = video.title?.trim().orEmpty()
        KinoComposeScrapeModal.show(
            a = a,
            site = site,
            video = video,
            activeLine = activeLine,
            onUpdated = onUpdated,
            onApplyCandidate = { cand, record, seasonFilter ->
                if ("tmdb" == cand.source && "movie" != cand.kind) {
                    resolveTmdbSeasonAndApply(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, seasonFilter)
                } else {
                    commitCandidateAsync(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1)
                }
            },
            onOpenAdvancedTools = {
                openAdvancedToolsDialog(a, site, video, activeLine, onUpdated)
            },
        )
    }

    @JvmStatic
    fun applyOverrideToVideo(video: Cms.Video?, record: SeriesScrapeStore.OverrideRecord?) {
        KinoSeriesScrapeDialogSupport.applyOverrideToVideo(video, record)
    }

    @JvmStatic
    fun isAnimeHint(site: Cms.Site?, video: Cms.Video?): Boolean =
        KinoSeriesScrapeDialogSupport.isAnimeHint(site, video)

    @JvmStatic
    fun searchDoubanAndBangumi(query: String): List<MediaCandidate> =
        searchAllCandidatesProgressive(KinoSettingsRepository.appContextOrNull(), query, false, 0, null)

    @JvmStatic
    @JvmOverloads
    fun searchAllCandidates(
        a: Context?,
        query: String,
        preferAnime: Boolean,
        explicitTargetSeason: Int = 0,
    ): List<MediaCandidate> =
        searchAllCandidatesProgressive(a, query, preferAnime, explicitTargetSeason, null)

    @JvmStatic
    fun searchAllCandidatesProgressive(
        a: Context?,
        query: String,
        preferAnime: Boolean,
        explicitTargetSeason: Int = 0,
        onPartial: ((List<MediaCandidate>) -> Unit)? = null,
    ): List<MediaCandidate> {
        val merged = ArrayList<MediaCandidate>()
        if (a == null || !TvTmdbArtworkClient.hasValidApiKey(a)) return merged
        val parsed = TvSeriesScraper.parseScrapeQuery(query)
        val baseTitle = parsed.baseTitle.ifEmpty { TvSeriesScraper.cleanWorkTitle(query) }
        if (baseTitle.isEmpty()) return merged
        val targetSeason = if (explicitTargetSeason > 0) explicitTargetSeason else parsed.seasonNumber
        val targetYear = parsed.year.ifEmpty { KinoSeriesScrapeDialogSupport.extractOptionalYear(query) }
        val cacheKey = "${baseTitle.lowercase()}|$targetSeason|$preferAnime|$targetYear"

        val now = System.currentTimeMillis()
        synchronized(candidateCache) {
            val cached = candidateCache[cacheKey]
            if (cached != null && (now - cached.timestampMs) < CACHE_TTL_MS) {
                return ArrayList(cached.candidates)
            }
        }

        val altPrefix = TvTmdbArtworkClient.extractAnimeShortPrefix(baseTitle)
        val runSecondary = altPrefix.isNotEmpty() && altPrefix != baseTitle

        val primaryTask: Future<List<MediaCandidate>> =
            scrapeExecutor.submit<List<MediaCandidate>> { queryTmdbCandidates(a, baseTitle) }
        val secondaryTask: Future<List<MediaCandidate>>? = if (runSecondary) {
            scrapeExecutor.submit<List<MediaCandidate>> { queryTmdbCandidates(a, altPrefix) }
        } else {
            null
        }

        val seen = HashSet<String>()
        val primaryHits = awaitFuture(primaryTask, 4_000L)
        for (item in primaryHits) {
            if (seen.add("${item.source}:${item.subjectId}")) merged.add(item)
        }
        sortCandidates(merged, baseTitle, targetSeason, targetYear, preferAnime)

        if (merged.isNotEmpty() && onPartial != null && secondaryTask != null) {
            onPartial(ArrayList(merged))
        }

        if (secondaryTask != null) {
            val secondaryHits = awaitFuture(secondaryTask, 2_200L)
            var changed = false
            for (item in secondaryHits) {
                if (seen.add("${item.source}:${item.subjectId}")) {
                    merged.add(item)
                    changed = true
                }
            }
            if (changed) {
                sortCandidates(merged, baseTitle, targetSeason, targetYear, preferAnime)
            }
        }

        if (merged.isNotEmpty()) {
            synchronized(candidateCache) {
                if (candidateCache.size >= CACHE_CAPACITY) {
                    val eldestKey = candidateCache.entries.iterator().next().key
                    candidateCache.remove(eldestKey)
                }
                candidateCache[cacheKey] = CacheEntry(ArrayList(merged), System.currentTimeMillis())
            }
        }
        return merged
    }

    @JvmStatic
    fun fetchDoubanDetail(kind: String, subjectId: String?): JSONObject? {
        if (subjectId.isNullOrEmpty()) return null
        return try {
            val url = "https://m.douban.com/rexxar/api/v2/$kind/$subjectId"
            val body = executeGet(
                url = url,
                referer = "https://m.douban.com/",
                userAgent = "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36",
            )
            if (body.trim().startsWith("{")) JSONObject(body) else null
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun fetchBangumiEpisodeTitles(subjectId: String?): Map<Int, String> {
        val result = LinkedHashMap<Int, String>()
        if (subjectId.isNullOrEmpty()) return result
        try {
            val encodedId = URLEncoder.encode(subjectId, StandardCharsets.UTF_8.name())
            val url = "https://api.bgm.tv/v0/episodes?subject_id=$encodedId&type=0&limit=100"
            val body = executeGet(url = url, referer = null, userAgent = "Kino/0.0.1 (AndroidTV)")
            if (body.isEmpty()) return result
            val data = JSONObject(body).optJSONArray("data") ?: return result
            for (i in 0 until data.length()) {
                val ep = data.optJSONObject(i) ?: continue
                val num = ep.optDouble("ep", ep.optDouble("sort", 0.0)).roundToInt()
                if (num <= 0) continue
                val title = ep.optString("name_cn", "").trim()
                    .ifEmpty { ep.optString("name", "").trim() }
                if (title.isNotEmpty()) result[num] = title
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun openAdvancedToolsDialog(
        a: KinoAppHost?,
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        onUpdated: Runnable?,
    ) {
        if (a == null || video == null) return
        val siteKey = site?.key.orEmpty()
        val videoId = video.id.orEmpty()
        val rawTitle = video.title?.trim().orEmpty()

        val recordBox = arrayOf(
            SeriesScrapeStore.load(a.asActivity(), siteKey, videoId, rawTitle)
                ?: SeriesScrapeStore.OverrideRecord()
        )
        val resolvedLine = activeLine ?: video.lines?.firstOrNull()
        val episodes: List<Cms.Episode> = resolvedLine?.episodes ?: emptyList()
        val scrapedBox = arrayOf(TvSeriesScraper.scrapeLine(rawTitle, episodes, recordBox[0]))

        val container = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(4f), a.dpPx(4f), a.dpPx(4f), a.dpPx(4f))
        }

        val summaryTv = buildLabel(
            a,
            KinoSeriesScrapeDialogSupport.buildStatusSummary(rawTitle, episodes, scrapedBox[0], recordBox[0]),
            13f,
            0xFFD0D6E2.toInt(),
        ).apply {
            setLineSpacing(a.dpPx(3f).toFloat(), 1f)
            setPadding(a.dpPx(4f), 0, a.dpPx(4f), a.dpPx(10f))
        }
        container.addView(summaryTv, LinearLayout.LayoutParams(-1, -2))

        val rowCount = 8
        val titleLabels = arrayOfNulls<TextView>(rowCount)
        val badgeLabels = arrayOfNulls<TextView>(rowCount)
        val rowViews = arrayOfNulls<LinearLayout>(rowCount)

        val rowTitles = arrayOf(
            "手动刮削剧集（TMDB）",
            "集数整体偏移校正",
            "↕ 按刮削集数智能排序",
            "选集标题显示",
            "隐藏预告 / 花絮 / SP 特辑",
            "手动校正单集集号",
            "绑定精准弹幕番剧（解决弹幕错集）",
            "↺ 清除本剧刮削覆盖（恢复自动识别）",
        )

        val refreshUi = Runnable {
            val rec = recordBox[0]
            scrapedBox[0] = TvSeriesScraper.scrapeLine(rawTitle, episodes, rec)
            val sc = scrapedBox[0]
            val sortActive = if (rec.sortPreferenceExplicit) rec.sortByScrapedEpisode else sc.sourceOrderScrambled
            summaryTv.text = KinoSeriesScrapeDialogSupport.buildStatusSummary(rawTitle, episodes, sc, rec)

            val offsetBadge = when {
                rec.episodeOffset == 0 -> "0（无偏移）"
                rec.episodeOffset > 0 -> "+${rec.episodeOffset}"
                else -> rec.episodeOffset.toString()
            }
            val badges = arrayOf(
                if (rec.metadataSource.isEmpty()) "去搜索" else "TMDB",
                offsetBadge,
                if (sortActive) "已开启" else "已关闭",
                if (rec.preferRawEpisodeNames) "原始清理名" else "精简刮削名",
                if (rec.hideSpecials) "已隐藏" else "全部显示",
                if (rec.episodeNumberOverrides.isEmpty()) "未校正" else "已校正 ${rec.episodeNumberOverrides.size} 集",
                if (rec.danmuAnimeId.isEmpty()) "未绑定" else "已绑定",
                "重置",
            )
            val highlights = booleanArrayOf(
                rec.metadataSource.isNotEmpty(),
                rec.episodeOffset != 0,
                sortActive,
                rec.preferRawEpisodeNames,
                rec.hideSpecials,
                rec.episodeNumberOverrides.isNotEmpty(),
                rec.danmuAnimeId.isNotEmpty(),
                false,
            )
            for (i in 0 until rowCount) {
                titleLabels[i]?.text = rowTitles[i]
                badgeLabels[i]?.text = badges[i]
                rowViews[i]?.let { row ->
                    applyOptionRowStyle(a, row, titleLabels[i], badgeLabels[i], row.hasFocus(), highlights[i])
                }
            }
        }

        for (index in 0 until rowCount) {
            val row = LinearLayout(a.asActivity()).apply {
                orientation = LinearLayout.HORIZONTAL
                isBaselineAligned = false
                tag = "scrape-opt:$index"
                gravity = Gravity.CENTER_VERTICAL
                setPadding(a.dpPx(14f), a.dpPx(10f), a.dpPx(14f), a.dpPx(10f))
                minimumHeight = a.dpPx(44f)
                isFocusable = true
                isFocusableInTouchMode = false
                isClickable = true
            }
            UiCompat.setDefaultFocusHighlightEnabled(row, false)

            val titleTv = buildLabel(a, "", 13.5f, 0xFFF5F5F7.toInt()).apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(titleTv, LinearLayout.LayoutParams(0, -2, 1f))

            val badgeTv = buildLabel(a, "", 12f, 0xFFD0D6E2.toInt()).apply {
                isSingleLine = true
                setTypeface(null, Typeface.BOLD)
                setPadding(a.dpPx(10f), a.dpPx(4f), a.dpPx(10f), a.dpPx(4f))
            }
            val badgeLp = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = a.dpPx(10f) }
            row.addView(badgeTv, badgeLp)

            rowViews[index] = row
            titleLabels[index] = titleTv
            badgeLabels[index] = badgeTv

            row.setOnFocusChangeListener { _, _ -> refreshUi.run() }
            row.setOnClickListener {
                val rec = recordBox[0]
                val subUpdated = Runnable {
                    refreshUi.run()
                    onUpdated?.run()
                }
                when (index) {
                    0 -> showUnifiedManualScrapeModal(a, site, video, resolvedLine, subUpdated)
                    1 -> openOffsetDialog(a, siteKey, videoId, rawTitle, rec, subUpdated)
                    2 -> {
                        val currentSort = if (rec.sortPreferenceExplicit) {
                            rec.sortByScrapedEpisode
                        } else {
                            scrapedBox[0].sourceOrderScrambled
                        }
                        rec.sortPreferenceExplicit = true
                        rec.sortByScrapedEpisode = !currentSort
                        persistOverride(a, siteKey, videoId, rawTitle, rec)
                        a.showToast(if (rec.sortByScrapedEpisode) "已开启按刮削集数智能排序" else "已切换为片源原始顺序")
                        refreshUi.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                    3 -> {
                        rec.preferRawEpisodeNames = !rec.preferRawEpisodeNames
                        persistOverride(a, siteKey, videoId, rawTitle, rec)
                        a.showToast(
                            if (rec.preferRawEpisodeNames) "已切换为原始清理名显示（适合复杂综艺/合集）"
                            else "已恢复自动刮削精简名显示"
                        )
                        refreshUi.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                    4 -> {
                        rec.hideSpecials = !rec.hideSpecials
                        persistOverride(a, siteKey, videoId, rawTitle, rec)
                        a.showToast(if (rec.hideSpecials) "已隐藏预告与特辑" else "已恢复显示全部条目")
                        refreshUi.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                    5 -> openEpisodeOverrideList(a, siteKey, videoId, rawTitle, resolvedLine, rec, subUpdated)
                    6 -> openDanmuBindingDialog(a, siteKey, videoId, rawTitle, rec, subUpdated)
                    7 -> {
                        SeriesScrapeStore.remove(a.asActivity(), siteKey, videoId, rawTitle)
                        recordBox[0] = SeriesScrapeStore.OverrideRecord()
                        a.showToast("已清除本剧刮削覆盖，恢复自动识别")
                        refreshUi.run()
                        row.requestFocus()
                        onUpdated?.run()
                    }
                }
            }
            val rowLp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dpPx(6f) }
            container.addView(row, rowLp)
        }

        refreshUi.run()

        AppDialog.Builder(a)
            .setTitle("剧集内刮削与集数校正")
            .setWide(true)
            .setView(container)
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun persistOverride(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        record: SeriesScrapeStore.OverrideRecord,
    ) {
        TvMdbListClient.invalidateCache()
        SeriesScrapeStore.save(a.asActivity(), siteKey, videoId, rawTitle, record)
    }

    private fun applyOptionRowStyle(
        a: KinoAppHost,
        row: LinearLayout,
        titleTv: TextView?,
        badgeTv: TextView?,
        focused: Boolean,
        positive: Boolean,
    ) {
        row.background = TvSurface.rounded(
            if (focused) 0xFFF5F5F7.toInt() else 0x18FFFFFF,
            a.dpPx(12f).toFloat(),
            if (focused) 0xFFFFFFFF.toInt() else 0x24FFFFFF,
            maxOf(1, a.dpPx(if (focused) 1.5f else 1f)),
        )
        val scale = if (focused && !a.isReducedMotion) 1.012f else 1f
        row.scaleX = scale
        row.scaleY = scale
        titleTv?.let {
            it.setTextColor(if (focused) 0xFF101013.toInt() else 0xFFF5F5F7.toInt())
            it.setTypeface(null, if (focused) Typeface.BOLD else Typeface.NORMAL)
        }
        badgeTv?.let {
            when {
                focused -> {
                    it.background = TvSurface.rounded(0x1F000000, a.dpPx(999f).toFloat(), 0x33000000, 1)
                    it.setTextColor(0xFF101013.toInt())
                }
                positive -> {
                    it.background = TvSurface.rounded(0x33FFFFFF, a.dpPx(999f).toFloat(), 0x73FFFFFF, 1)
                    it.setTextColor(0xFFE8ECF2.toInt())
                }
                else -> {
                    it.background = TvSurface.rounded(0x1EFFFFFF, a.dpPx(999f).toFloat(), 0x26FFFFFF, 1)
                    it.setTextColor(0xFFD0D6E2.toInt())
                }
            }
        }
    }

    private fun openOffsetDialog(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        var selectedIdx = 5
        val items = Array<String?>(OFFSET_CHOICES.size) { i ->
            val v = OFFSET_CHOICES[i]
            if (v == record.episodeOffset) selectedIdx = i
            when {
                v == 0 -> "0（不偏移 / 默认）"
                v > 0 -> "+$v 集（例如源第1集实际为第${1 + v}集）"
                else -> "$v 集（例如源多出 ${-v} 个前导项）"
            }
        }
        AppDialog.Builder(a)
            .setTitle("集数整体偏移校正")
            .setMessage("当多季连播或片源缺少前导集导致整体错位时，可统一修正显示集号与弹幕匹配集号。")
            .setSingleChoiceItems(items, selectedIdx) { _, idx ->
                record.episodeOffset = OFFSET_CHOICES[idx]
                persistOverride(a, siteKey, videoId, rawTitle, record)
                val toastMsg = if (record.episodeOffset == 0) {
                    "已恢复集数偏移为 0"
                } else {
                    "已设置集数偏移：${if (record.episodeOffset > 0) "+" else ""}${record.episodeOffset}"
                }
                a.showToast(toastMsg)
                onUpdated?.run()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openEpisodeOverrideList(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        line: Cms.Line?,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        val eps = line?.episodes
        if (eps.isNullOrEmpty()) {
            a.showToast("当前线路没有可校正的剧集")
            return
        }
        val scraped = TvSeriesScraper.scrapeLine(rawTitle, eps, record)
        val count = minOf(scraped.episodes.size, 200)
        val items = Array<String?>(count) { i ->
            val ep = scraped.episodes[i]
            val parsedLabel = when {
                ep.isSpecial -> "特辑：${ep.specialLabel}"
                ep.episodeNumber > 0 -> ep.cleanDisplayLabel + if (ep.manualOverride) "（已手动指定）" else ""
                else -> "未识别集号"
            }
            "${i + 1}. ${ep.rawName}  →  $parsedLabel"
        }
        AppDialog.Builder(a)
            .setTitle("选择要校正集号的条目")
            .setWide(true)
            .setItems(items) { _, idx ->
                openSingleEpisodeEditor(a, siteKey, videoId, rawTitle, idx, scraped.episodes[idx], record, onUpdated)
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun openSingleEpisodeEditor(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        sourceIndex: Int,
        current: TvSeriesScraper.ScrapedEpisode?,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        val input = EditText(a.asActivity()).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            isSingleLine = true
            setTextColor(0xFFF5F5F7.toInt())
            setHintTextColor(0x88FFFFFF.toInt())
            hint = "输入真实集号（如 5，留空则恢复自动识别）"
            if (current != null && current.episodeNumber > 0) {
                setText(current.episodeNumber.toString())
                setSelection(text.length)
            }
            setPadding(a.dpPx(14f), a.dpPx(10f), a.dpPx(14f), a.dpPx(10f))
            background = buildRoundedBg(a, 0x28FFFFFF, 12f)
        }
        val wrapper = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(4f), a.dpPx(4f), a.dpPx(4f), a.dpPx(4f))
            addView(TvQrInputHelper.wrap(a, input, "单集真实集号"), LinearLayout.LayoutParams(-1, -2))
        }

        AppDialog.Builder(a)
            .setTitle("校正单集集号")
            .setMessage("原始条目：${current?.rawName.orEmpty()}")
            .setView(wrapper)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.isEmpty()) {
                    record.episodeNumberOverrides.remove(sourceIndex)
                    a.showToast("已清除该集手动覆盖")
                } else {
                    val parsed = TvSeriesScraper.parsePositiveInt(raw)
                    if (parsed <= 0 || parsed > 5000) {
                        a.showToast("请输入 1–5000 之间的有效集号")
                        return@setPositiveButton
                    }
                    record.episodeNumberOverrides[sourceIndex] = parsed
                    a.showToast("已将该集校正为第 $parsed 集")
                }
                persistOverride(a, siteKey, videoId, rawTitle, record)
                onUpdated?.run()
            }
            .setNegativeButton("取消", null)
            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
            .show()
    }

    private fun resolveTmdbSeasonAndApply(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        video: Cms.Video?,
        cand: MediaCandidate,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
        preferredSeason: Int = 0,
    ) {
        a.showToast(
            if (preferredSeason > 0) "正在定位「${cand.title}」第 $preferredSeason 季…"
            else "正在获取「${cand.title}」季数列表…"
        )
        val gen = a.hostGeneration
        a.workerExecutor.execute {
            val seasons = loadTmdbSeasons(a, cand.subjectId)
            a.uiHandler.post {
                if (!a.isHostAlive() || gen != a.hostGeneration) return@post
                if (seasons.isEmpty()) {
                    commitCandidateAsync(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1)
                    return@post
                }
                if (preferredSeason > 0) {
                    val exact = seasons.firstOrNull { it.seasonNumber == preferredSeason }
                    if (exact != null) {
                        commitCandidateAsync(
                            a, siteKey, videoId, rawTitle, video,
                            mergeSeasonCandidate(cand, exact), record, onUpdated, exact.seasonNumber,
                        )
                        return@post
                    }
                }
                if (seasons.size == 1) {
                    commitCandidateAsync(
                        a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, seasons[0].seasonNumber,
                    )
                    return@post
                }

                var maxSourceEps = 0
                video?.lines?.forEach { ln ->
                    val count = ln?.episodes?.size ?: 0
                    if (count > maxSourceEps) maxSourceEps = count
                }
                val offerAll = seasons.size >= 2
                val headOffset = if (offerAll) 1 else 0
                val labels = arrayOfNulls<String>(seasons.size + headOffset)
                if (offerAll) labels[0] = "整部合集（自动跨季映射全部分集名称）"
                for (i in seasons.indices) {
                    val s = seasons[i]
                    val sb = StringBuilder()
                    when {
                        s.name.isNotEmpty() -> sb.append(s.name)
                        s.seasonNumber == 0 -> sb.append("特别篇")
                        else -> sb.append("第 ").append(s.seasonNumber).append(" 季")
                    }
                    if (s.episodeCount > 0) sb.append(" · ").append(s.episodeCount).append('集')
                    if (s.airYear.isNotEmpty()) sb.append(" · ").append(s.airYear)
                    labels[i + headOffset] = sb.toString()
                }

                AppDialog.Builder(a)
                    .setTitle("选择季数 · ${cand.title}")
                    .setItems(labels) { _, which ->
                        if (offerAll && which == 0) {
                            record.episodeOffset = 0
                            commitCandidateAsync(a, siteKey, videoId, rawTitle, video, cand, record, onUpdated, -1)
                            return@setItems
                        }
                        val idx = which - headOffset
                        if (idx !in seasons.indices) return@setItems
                        val chosen = seasons[idx]
                        val seasonCand = mergeSeasonCandidate(cand, chosen)
                        if (chosen.seasonNumber > 0 && maxSourceEps >= 6 && chosen.episodeCount >= maxSourceEps + 6) {
                            val secondHalfOffset = maxOf(1, chosen.episodeCount - maxSourceEps)
                            val splitChoices = arrayOf(
                                "前半段（第 1–$maxSourceEps 集）",
                                "后半段（第 ${secondHalfOffset + 1}–${chosen.episodeCount} 集 · 自动偏移 +$secondHalfOffset）",
                                "整季（不拆分 · 共 ${chosen.episodeCount} 集）",
                            )
                            AppDialog.Builder(a)
                                .setTitle("TMDB 合并季分段 · ${cand.title}")
                                .setItems(splitChoices) { _, splitIdx ->
                                    record.episodeOffset = if (splitIdx == 1) secondHalfOffset else 0
                                    commitCandidateAsync(
                                        a, siteKey, videoId, rawTitle, video,
                                        seasonCand, record, onUpdated, chosen.seasonNumber,
                                    )
                                }
                                .setNegativeButton("取消", null)
                                .show()
                            return@setItems
                        }
                        commitCandidateAsync(
                            a, siteKey, videoId, rawTitle, video,
                            seasonCand, record, onUpdated, chosen.seasonNumber,
                        )
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }

    private fun mergeSeasonCandidate(base: MediaCandidate, season: TmdbSeasonMeta): MediaCandidate =
        MediaCandidate(
            source = base.source,
            subjectId = base.subjectId,
            kind = base.kind,
            title = base.title,
            year = season.airYear.ifEmpty { base.year },
            score = base.score,
            totalEpisodes = if (season.episodeCount > 0) season.episodeCount else base.totalEpisodes,
            posterUrl = season.posterUrl.ifEmpty { base.posterUrl },
            synopsis = season.overview.ifEmpty { base.synopsis },
        )

    private fun commitCandidateAsync(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        video: Cms.Video?,
        cand: MediaCandidate,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
        tmdbSeasonNumber: Int = -1,
    ) {
        val seasonTag = if (tmdbSeasonNumber > 0) " 第${tmdbSeasonNumber}季" else ""
        a.showToast("正在同步「${cand.title}$seasonTag」分集信息…")
        a.workerExecutor.execute {
            var epTitles: Map<Int, String> = LinkedHashMap()
            var poster = cand.posterUrl
            var synopsis = cand.synopsis
            var score = cand.score
            var totalEps = cand.totalEpisodes
            var year = cand.year

            when {
                "tmdb" == cand.source && tmdbSeasonNumber >= 0 -> {
                    epTitles = loadTmdbSeasonEpisodeTitles(a, cand.subjectId, tmdbSeasonNumber)
                    if (epTitles.isNotEmpty() && totalEps <= 0) totalEps = epTitles.size
                }
                "bangumi" == cand.source -> {
                    epTitles = fetchBangumiEpisodeTitles(cand.subjectId)
                }
                "douban" == cand.source -> {
                    val detail = fetchDoubanDetail(cand.kind, cand.subjectId)
                    if (detail != null) {
                        detail.optString("intro", "").trim().takeIf { it.isNotEmpty() }?.let { synopsis = it }
                        detail.optJSONObject("pic")?.optString("large", "")?.trim()
                            ?.takeIf { it.isNotEmpty() }?.let { poster = it }
                        val ratingVal = detail.optJSONObject("rating")?.optDouble("value", 0.0) ?: 0.0
                        if (ratingVal > 0.0) score = ratingVal
                        val epCnt = detail.optInt("episodes_count", 0)
                        if (epCnt > 0) totalEps = epCnt
                        detail.optString("year", "").trim().takeIf { it.isNotEmpty() }?.let { year = it }
                    }
                }
            }

            val sameSubject = cand.subjectId == record.subjectId && cand.source == record.metadataSource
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

            var backdropUrl = if (sameSubject) record.backdropUrl else ""
            var logoUrl = ""
            if (TvTmdbArtworkClient.hasValidApiKey(a.asActivity())) {
                val targetSeason = TvSeriesScraper.parseScrapeQuery(rawTitle).seasonNumber
                var artwork: TvTmdbArtworkClient.ArtworkResult? = null
                if ("tmdb".equals(cand.source, ignoreCase = true) && cand.subjectId.trim().isNotEmpty()) {
                    artwork = TvTmdbArtworkClient.resolveArtworkById(
                        a.asActivity(),
                        if ("movie" == cand.kind) "movie" else "tv",
                        cand.subjectId,
                        cand.title,
                        targetSeason,
                    )
                }
                if (artwork == null) {
                    val queryTitle = TvSeriesScraper.parseScrapeQuery(cand.title).baseTitle.ifEmpty { cand.title }
                    artwork = TvTmdbArtworkClient.resolveArtwork(
                        a.asActivity(), queryTitle, year, "movie" != cand.kind,
                    )
                }
                if (artwork != null) {
                    backdropUrl = when {
                        artwork.hasBackdrop() -> artwork.backdropUrl
                        artwork.backdropOriginalUrl.isNotEmpty() -> artwork.backdropOriginalUrl
                        artwork.seasonPosterUrl.isNotEmpty() -> artwork.seasonPosterUrl
                        else -> backdropUrl
                    }
                    if (artwork.seasonPosterUrl.isNotEmpty()) record.posterUrl = artwork.seasonPosterUrl
                    if (artwork.overview.isNotEmpty() && record.synopsis.isEmpty()) record.synopsis = artwork.overview
                    if (artwork.hasLogo()) logoUrl = artwork.logoUrl
                }
            }
            if (logoUrl.isEmpty()) {
                val galleryLogo = TvClearLogoResolver.findPreferredGalleryLogo(cand.title, year, "movie" != cand.kind)
                logoUrl = when {
                    !galleryLogo.isNullOrEmpty() -> galleryLogo
                    sameSubject -> record.logoUrl
                    else -> ""
                }
            }

            record.backdropUrl = backdropUrl
            record.logoUrl = logoUrl
            TvMdbListClient.invalidateCache()
            TvEpisodeMetadata.clearCache()
            clearComposeEpisodeMetaCache()
            ImmersivePoster.invalidateCachedBackdrop(a.asActivity(), rawTitle, video?.year.orEmpty())
            ImmersivePoster.invalidateCachedBackdrop(a.asActivity(), cand.title, year)
            SeriesScrapeStore.save(a.asActivity(), siteKey, videoId, rawTitle, record)
            if (record.backdropUrl.isNotEmpty() || record.logoUrl.isNotEmpty()) {
                SeriesScrapeStore.saveArtworkOverride(
                    a.asActivity(), siteKey, videoId, cand.title, record.backdropUrl, record.logoUrl,
                )
            }

            val syncedCount = epTitles.size
            a.uiHandler.post {
                if (!a.isHostAlive()) return@post
                applyOverrideToVideo(video, record)
                val suffix = if (syncedCount > 0) " · 已同步 $syncedCount 集官方标题" else ""
                a.showToast("已绑定「${cand.title}」$suffix")
                onUpdated?.run()
            }
        }
    }

    private fun openDanmuBindingDialog(
        a: KinoAppHost,
        siteKey: String,
        videoId: String,
        rawTitle: String,
        record: SeriesScrapeStore.OverrideRecord,
        onUpdated: Runnable?,
    ) {
        val provider = DanmuSettingsPanel.loadConfig(a.asActivity(), a.isTvMode()).createProvider()
        if (provider.configuredOrigins.isEmpty()) {
            a.showToast("尚未配置弹幕服务源，请先在播放器的「弹幕设置」中填写弹幕服务器地址")
            return
        }
        val initialQuery = record.danmuTitleOverride
            .ifEmpty { record.matchedTitle }
            .ifEmpty { TvSeriesScraper.cleanWorkTitle(rawTitle) }

        val input = EditText(a.asActivity()).apply {
            isSingleLine = true
            setText(initialQuery)
            setSelection(initialQuery.length)
            setTextColor(0xFFF5F5F7.toInt())
            setHintTextColor(0x88FFFFFF.toInt())
            hint = "输入番剧 / 剧集名称搜索弹幕库"
            setPadding(a.dpPx(14f), a.dpPx(10f), a.dpPx(14f), a.dpPx(10f))
            background = buildRoundedBg(a, 0x28FFFFFF, 12f)
        }
        val wrapper = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(4f), a.dpPx(4f), a.dpPx(4f), a.dpPx(4f))
            addView(TvQrInputHelper.wrap(a, input, "弹幕番剧名称"), LinearLayout.LayoutParams(-1, -2))
        }

        AppDialog.Builder(a)
            .setTitle("绑定精准弹幕番剧")
            .setMessage("绑定后，本剧所有剧集都将固定从所选番剧按刮削后的真实集号拉取弹幕。")
            .setView(wrapper)
            .setPositiveButton("搜索弹幕库") { _, _ ->
                val keyword = input.text.toString().trim().ifEmpty { initialQuery }
                a.showToast("正在检索弹幕番剧「$keyword」…")
                a.workerExecutor.execute {
                    try {
                        val token = DanmuProvider.CancellationToken()
                        val matches = provider.matchOrSearch(DanmuProvider.MatchQuery(keyword, "", 0, 0L), token)
                        val deduped = LinkedHashMap<String, DanmuProvider.Candidate>()
                        matches?.forEach { cand ->
                            if (cand != null && !cand.animeId.isNullOrEmpty()) {
                                val key = "${cand.sourceOrigin}|${cand.animeId}"
                                if (!deduped.containsKey(key)) deduped[key] = cand
                            }
                        }
                        val animeList = ArrayList(deduped.values)
                        a.uiHandler.post {
                            if (!a.isHostAlive()) return@post
                            if (animeList.isEmpty()) {
                                a.showToast("弹幕库未找到匹配番剧，请更换关键词")
                                return@post
                            }
                            val labels = Array(animeList.size) { idx ->
                                val item = animeList[idx]
                                "${item.animeTitle}  (ID: ${item.animeId})"
                            }
                            AppDialog.Builder(a)
                                .setTitle("选择要绑定的弹幕番剧")
                                .setWide(true)
                                .setItems(labels) { _, idx ->
                                    val chosen = animeList[idx]
                                    record.danmuAnimeId = chosen.animeId
                                    record.danmuTitleOverride = chosen.animeTitle
                                    record.danmuOrigin = chosen.sourceOrigin
                                    persistOverride(a, siteKey, videoId, rawTitle, record)
                                    a.showToast("已绑定弹幕番剧：${chosen.animeTitle}")
                                    onUpdated?.run()
                                }
                                .setNegativeButton("取消", null)
                                .show()
                        }
                    } catch (e: Exception) {
                        AppLog.w("TvSeriesScrapeDialog", "Danmu search failed", e)
                        a.uiHandler.post { a.showToast("弹幕番剧搜索失败，请检查弹幕服务地址") }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
            .show()
    }

    private fun resolveTmdbConfig(ctx: Context): TmdbEndpointConfig? {
        val key = TvTmdbArtworkClient.getApiKey(ctx)
        if (key.isNullOrEmpty()) return null
        val apiBase = TvTmdbArtworkClient.getApiBaseUrl(ctx)?.ifEmpty { DEFAULT_TMDB_API_BASE }?.trimEnd('/')
            ?: DEFAULT_TMDB_API_BASE
        val imgBase = TvTmdbArtworkClient.getImageBaseUrl(ctx)?.ifEmpty { DEFAULT_TMDB_IMG_BASE }?.trimEnd('/')
            ?: DEFAULT_TMDB_IMG_BASE
        val apiPrefix = if (apiBase.endsWith("/3")) apiBase else "$apiBase/3"
        val imgPrefix = if (imgBase.endsWith("/t/p")) imgBase else "$imgBase/t/p"
        return TmdbEndpointConfig(key, apiPrefix, imgPrefix, TvTmdbArtworkClient.isBearerToken(key))
    }

    private fun executeTmdbGet(cfg: TmdbEndpointConfig, pathAndQuery: String): String? {
        val url = if (cfg.isBearer) {
            "${cfg.apiPrefix}$pathAndQuery"
        } else {
            val sep = if (pathAndQuery.contains('?')) "&" else "?"
            "${cfg.apiPrefix}$pathAndQuery${sep}api_key=${URLEncoder.encode(cfg.apiKey, "UTF-8")}"
        }
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Kino-TV/1.0")
        if (cfg.isBearer) reqBuilder.header("Authorization", "Bearer ${cfg.apiKey}")
        TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(reqBuilder.build()).execute().use { resp ->
            return if (resp.isSuccessful) readBoundedUtf8(resp.body, MAX_RESPONSE_BYTES) else null
        }
    }

    private fun loadTmdbSeasons(a: KinoAppHost, tmdbId: String?): List<TmdbSeasonMeta> {
        val seasons = ArrayList<TmdbSeasonMeta>()
        val specials = ArrayList<TmdbSeasonMeta>()
        if (tmdbId.isNullOrEmpty()) return seasons
        try {
            val cfg = resolveTmdbConfig(a.asActivity()) ?: return seasons
            val body = executeTmdbGet(cfg, "/tv/$tmdbId?language=zh-CN") ?: return seasons
            val arr = JSONObject(body).optJSONArray("seasons") ?: return seasons
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val num = obj.optInt("season_number", -1)
                if (num < 0) continue
                val epCnt = obj.optInt("episode_count", 0)
                val name = obj.optString("name", "").trim()
                val airDate = obj.optString("air_date", "").trim()
                val airYear = if (airDate.length >= 4) airDate.substring(0, 4) else ""
                val posterPath = obj.optString("poster_path", "").trim()
                val poster = if (posterPath.startsWith("/")) "${cfg.imgPrefix}/w342$posterPath" else ""
                val overview = obj.optString("overview", "").trim()
                val meta = TmdbSeasonMeta(num, name, epCnt, airYear, poster, overview)
                if (num == 0) {
                    if (epCnt > 0) specials.add(meta)
                } else {
                    seasons.add(meta)
                }
            }
            seasons.addAll(specials)
        } catch (_: Throwable) {
        }
        return seasons
    }

    private fun loadTmdbSeasonEpisodeTitles(
        a: KinoAppHost,
        tmdbId: String?,
        seasonNumber: Int,
    ): Map<Int, String> {
        val titles = LinkedHashMap<Int, String>()
        if (tmdbId.isNullOrEmpty() || seasonNumber < 0) return titles
        try {
            val cfg = resolveTmdbConfig(a.asActivity()) ?: return titles
            val body = executeTmdbGet(cfg, "/tv/$tmdbId/season/$seasonNumber?language=zh-CN") ?: return titles
            val eps = JSONObject(body).optJSONArray("episodes") ?: return titles
            for (i in 0 until eps.length()) {
                val obj = eps.optJSONObject(i) ?: continue
                val num = obj.optInt("episode_number", i + 1)
                val name = obj.optString("name", "").trim()
                if (num > 0 && name.isNotEmpty()) titles[num] = name
            }
        } catch (_: Throwable) {
        }
        return titles
    }

    private fun queryTmdbCandidates(ctx: Context, query: String): List<MediaCandidate> {
        val results = ArrayList<MediaCandidate>()
        try {
            val cfg = resolveTmdbConfig(ctx) ?: return results
            val seen = HashSet<String>()
            val multiHits = queryTmdbEndpoint(cfg, "search/multi", "", query, 12)
            for (c in multiHits) {
                if (seen.add("${c.kind}:${c.subjectId}")) results.add(c)
            }
            if (query.trim().length <= 4 || results.size < 4) {
                for (c in queryTmdbEndpoint(cfg, "search/movie", "movie", query, 8)) {
                    if (seen.add("${c.kind}:${c.subjectId}")) results.add(c)
                }
                for (c in queryTmdbEndpoint(cfg, "search/tv", "tv", query, 8)) {
                    if (seen.add("${c.kind}:${c.subjectId}")) results.add(c)
                }
            }
        } catch (_: Throwable) {
        }
        return results
    }

    private fun queryTmdbEndpoint(
        cfg: TmdbEndpointConfig,
        endpoint: String,
        forcedType: String,
        query: String,
        limit: Int,
    ): List<MediaCandidate> {
        val list = ArrayList<MediaCandidate>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val body = executeTmdbGet(cfg, "/$endpoint?language=zh-CN&include_adult=false&query=$encoded")
                ?: return list
            val arr = JSONObject(body).optJSONArray("results") ?: return list
            for (i in 0 until arr.length()) {
                if (list.size >= limit) break
                val obj = arr.optJSONObject(i) ?: continue
                val mediaType = forcedType.ifEmpty { obj.optString("media_type", "") }
                if (mediaType != "tv" && mediaType != "movie") continue
                val title = if (mediaType == "movie") {
                    obj.optString("title", "").trim()
                } else {
                    obj.optString("name", "").trim()
                }
                if (title.isEmpty()) continue
                val date = if (mediaType == "movie") {
                    obj.optString("release_date", "")
                } else {
                    obj.optString("first_air_date", "")
                }
                val year = if (date.length >= 4) date.substring(0, 4) else ""
                val posterPath = obj.optString("poster_path", "").trim()
                val poster = if (posterPath.startsWith("/")) "${cfg.imgPrefix}/w342$posterPath" else ""
                var animated = false
                val genres = obj.optJSONArray("genre_ids")
                if (genres != null) {
                    for (g in 0 until genres.length()) {
                        if (genres.optInt(g) == 16) {
                            animated = true
                            break
                        }
                    }
                }
                val kind = when {
                    mediaType == "movie" -> "movie"
                    animated -> "anime"
                    else -> "tv"
                }
                list.add(
                    MediaCandidate(
                        source = "tmdb",
                        subjectId = obj.optInt("id").toString(),
                        kind = kind,
                        title = title,
                        year = year,
                        score = obj.optDouble("vote_average", 0.0),
                        totalEpisodes = 0,
                        posterUrl = poster,
                        synopsis = obj.optString("overview", "").trim(),
                    ),
                )
            }
        } catch (_: Throwable) {
        }
        return list
    }

    private fun awaitFuture(future: Future<List<MediaCandidate>>, timeoutMs: Long): List<MediaCandidate> {
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            future.cancel(true)
            emptyList()
        }
    }

    private fun sortCandidates(
        items: MutableList<MediaCandidate>,
        baseTitle: String,
        targetSeason: Int,
        targetYear: String,
        preferAnime: Boolean,
    ) {
        if (items.size <= 1) return
        items.sortWith { a, b ->
            val sa = KinoSeriesScrapeDialogSupport.scoreCandidateWithSeason(
                baseTitle, baseTitle, targetSeason, targetYear, preferAnime, a,
            )
            val sb = KinoSeriesScrapeDialogSupport.scoreCandidateWithSeason(
                baseTitle, baseTitle, targetSeason, targetYear, preferAnime, b,
            )
            sb.compareTo(sa)
        }
    }

    @Throws(IOException::class)
    private fun executeGet(url: String, referer: String?, userAgent: String): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/plain, */*")
        if (!referer.isNullOrEmpty()) builder.header("Referer", referer)
        HTTP_CLIENT.newCall(builder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return ""
            return readBoundedUtf8(resp.body, MAX_RESPONSE_BYTES).orEmpty()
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
                val read = input.read(buf)
                if (read == -1) break
                if (out.size() + read > maxBytes) return null
                out.write(buf, 0, read)
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        }
    }

    private fun buildRoundedBg(host: KinoAppHost, color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = host.dpPx(radiusDp).toFloat()
        }

    private fun buildLabel(host: KinoAppHost, content: String?, sizeSp: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = content
            setTextColor(color)
            textSize = sizeSp
            fontFeatureSettings = "kern"
        }
}
