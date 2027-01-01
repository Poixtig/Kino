// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2

import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/**
 * TV-only bridge to detail loading, concurrent multi-source discovery, warehouse switching,
 * favorites, and bookmark playback.
 */
object TvDetailHost {
    const val CURATED_MAX_SOURCES: Int = 4
    const val CURATED_MAX_CONCURRENCY: Int = 1

    const val INLINE_PRE_SEARCH_CONCURRENCY: Int = 8
    const val INLINE_PRE_SEARCH_MAX_SOURCES: Int = 16
    const val INLINE_PRE_SEARCH_SITE_TIMEOUT_MS: Int = 4500
    const val INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS: Int = 12000
    const val INLINE_DETAIL_PREFETCH_CAP: Int = 6
    private const val SESSION_CACHE_MAX_ENTRIES: Int = 8

    fun interface Valid {
        fun get(): Boolean
    }

    const val MAX_MATCHES_PER_SITE: Int = 3

    class SourceCandidate(
        @JvmField val site: Cms.Site,
        @JvmField val listing: Cms.Video,
        resolvedDetail: Cms.Video?,
        @JvmField val matchScore: Int,
        latencyMs: Long,
    ) {
        @Volatile
        @JvmField
        var resolvedDetail: Cms.Video? = resolvedDetail

        @JvmField
        val latencyMs: Long = maxOf(0L, latencyMs)

        @JvmField
        val qualityTag: String

        @JvmField
        val deliveryTag: String

        @Volatile
        @JvmField
        var detailLoading: Boolean = false

        init {
            val eff = resolvedDetail ?: listing
            val repLine =
                if (eff != null && eff.lines.isNotEmpty()) eff.lines[0] else null
            this.qualityTag =
                TvSeriesScraper.extractLineAndSourceQualityTag(
                    site.name,
                    eff?.remarks ?: "",
                    repLine,
                )
            this.deliveryTag = TvSeriesScraper.detectSourceDeliveryTag(site, repLine, eff)
        }

        fun hasIdentity(): Boolean {
            val v = listing ?: resolvedDetail
            return v != null && v.id.trim().isNotEmpty()
        }

        fun key(): String {
            val v = listing ?: resolvedDetail
            return TvSearchMatcher.stableKey(site.key, v?.id ?: "")
        }

        fun effectiveVideo(): Cms.Video? = resolvedDetail ?: listing

        fun episodeCount(): Int {
            val eff = effectiveVideo() ?: return 0
            var max = 0
            for (line in eff.lines) {
                if (line != null && line.episodes.size > max) {
                    max = line.episodes.size
                }
            }
            return max
        }

        fun withResolvedDetail(detail: Cms.Video?, updatedLatencyMs: Long): SourceCandidate {
            val lat = if (updatedLatencyMs > 0L) updatedLatencyMs else this.latencyMs
            return SourceCandidate(this.site, this.listing, detail, this.matchScore, lat)
        }
    }

    private val SESSION_CACHE_LOCK = Any()
    private val SESSION_SOURCE_CACHE: LinkedHashMap<String, MutableList<SourceCandidate>> =
        object : LinkedHashMap<String, MutableList<SourceCandidate>>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MutableList<SourceCandidate>>?,
            ): Boolean = size > SESSION_CACHE_MAX_ENTRIES
        }

    private val RECENT_DETAIL_CACHE: LinkedHashMap<String, Cms.Video> =
        object : LinkedHashMap<String, Cms.Video>(24, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cms.Video>?): Boolean =
                size > 24
        }

    private fun recentDetailKey(epoch: Int, siteKey: String?, vodId: String?): String =
        "$epoch|${siteKey.orEmpty()}|${vodId.orEmpty()}"

    @JvmStatic
    fun cacheResolvedDetail(a: MainActivity?, site: Cms.Site?, detail: Cms.Video?) {
        if (a == null || site == null || detail == null) return
        val sk = site.key?.trim().orEmpty()
        val vid = detail.id?.trim().orEmpty()
        if (sk.isEmpty() || vid.isEmpty() || !Cms.hasReadyLines(detail)) return
        synchronized(SESSION_CACHE_LOCK) {
            RECENT_DETAIL_CACHE[recentDetailKey(a.engineEpoch, sk, vid)] = detail
        }
    }

    @JvmStatic
    fun peekCachedDetail(a: MainActivity?, site: Cms.Site?, vodId: String?): Cms.Video? {
        if (a == null || site == null) return null
        val sk = site.key?.trim().orEmpty()
        val vid = vodId?.trim().orEmpty()
        if (sk.isEmpty() || vid.isEmpty()) return null
        synchronized(SESSION_CACHE_LOCK) {
            val hit = RECENT_DETAIL_CACHE[recentDetailKey(a.engineEpoch, sk, vid)]
            return if (hit != null && Cms.hasReadyLines(hit)) hit else null
        }
    }

    @JvmStatic
    fun trimMemory(level: Int) {
        val severe =
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (severe) {
            synchronized(SESSION_CACHE_LOCK) {
                SESSION_SOURCE_CACHE.clear()
                RECENT_DETAIL_CACHE.clear()
            }
        }
    }

    private val SESSION_SEASON_MARKER_PATTERN: Pattern =
        Pattern.compile(
            "(?i)(?:第\\s*(?:0*\\d{1,2}|[一二三四五六七八九十两兩]{1,3})\\s*季|season\\s*0*\\d{1,2}|(?<![a-z0-9])s0*\\d{1,2}(?=$|[^a-z0-9]))",
        )
    private val TRAILING_SEQUEL_NUMERAL_PATTERN: Pattern =
        Pattern.compile("^(.*?[^\\d\\s])\\s*([1-9]\\d?)$")

    @JvmStatic
    fun buildSessionSourceKey(a: MainActivity?, title: String?): String =
        buildSessionSourceKey(a?.engineEpoch ?: 0, title)

    @JvmStatic
    fun buildSessionSourceKey(engineEpoch: Int, title: String?): String {
        val work = WorkTitle(title)
        return "$engineEpoch|${work.core}|S${work.season}"
    }

    class WorkTitle(title: String?) {
        @JvmField val core: String
        @JvmField val season: Int

        init {
            val raw = title ?: ""
            val cleaned = TvSeriesScraper.cleanWorkTitle(raw)
            var extractedSeason = TvSeriesScraper.extractSeasonNumber(cleaned)
            var base = cleaned
            if (extractedSeason > 0) {
                val stripped = SESSION_SEASON_MARKER_PATTERN.matcher(cleaned).replaceAll(" ").trim()
                if (stripped.isNotEmpty()) {
                    base = stripped
                }
            } else {
                val m = TRAILING_SEQUEL_NUMERAL_PATTERN.matcher(cleaned)
                if (m.find()) {
                    val candidateBase = m.group(1)?.trim().orEmpty()
                    val num = m.group(2)?.toIntOrNull() ?: 0
                    if (candidateBase.isNotEmpty() && num in 1..20) {
                        base = candidateBase
                        extractedSeason = num
                    }
                }
            }
            var normalizedCore = TvSeriesScraper.normalizeCoreKey(base)
            if (normalizedCore.isEmpty()) {
                normalizedCore = TvSeriesScraper.normalizeCoreKey(cleaned)
            }
            this.core = normalizedCore
            this.season = extractedSeason
        }
    }

    // Without a year the same display title may identify two remakes. Keep the lookup
    // within the original detail/player model instead of sharing a title-only bucket.
    private val UNDATED_WORKS: MutableMap<Cms.Video, Long> = WeakHashMap()
    private var undatedWorkSerial: Long = 0L

    private fun workCacheKey(epoch: Int, title: String?, work: Cms.Video): String {
        val key = buildSessionSourceKey(epoch, title) + "|Y"
        val year = TvCuratedHome.extractYearInt(work.year)
        if (year > 0) return key + year
        synchronized(SESSION_CACHE_LOCK) {
            var serial = UNDATED_WORKS[work]
            if (serial == null) {
                serial = ++undatedWorkSerial
                UNDATED_WORKS[work] = serial
            }
            return "$key?$serial"
        }
    }

    @JvmStatic
    fun publishAggregatedSource(a: MainActivity?, title: String?, candidate: SourceCandidate?) {
        publishAggregatedSource(a?.engineEpoch ?: 0, title, candidate)
    }

    @JvmStatic
    fun publishAggregatedSource(engineEpoch: Int, title: String?, candidate: SourceCandidate?) {
        publishAggregatedSource(
            engineEpoch,
            title,
            candidate?.effectiveVideo(),
            candidate,
        )
    }

    @JvmStatic
    fun publishAggregatedSource(
        engineEpoch: Int,
        title: String?,
        queryWork: Cms.Video?,
        candidate: SourceCandidate?,
    ) {
        if (candidate == null ||
            !candidate.hasIdentity() ||
            title == null ||
            title.trim().isEmpty()
        ) {
            return
        }
        if (queryWork == null) return
        val cacheKey = workCacheKey(engineEpoch, title, queryWork)
        synchronized(SESSION_CACHE_LOCK) {
            val list = SESSION_SOURCE_CACHE.getOrPut(cacheKey) { ArrayList() }
            var at = -1
            var count = 0
            val candAlias = candidate.site.siteId()
            for (i in list.indices) {
                val old = list[i]
                if (old.site.key != candidate.site.key) {
                    if (candAlias.isNotEmpty() && candAlias == old.site.siteId()) return
                    continue
                }
                count++
                if (old.key() == candidate.key()) at = i
            }
            if (at >= 0) {
                list[at] = mergeSameCandidate(list[at], candidate)
            } else if (count < MAX_MATCHES_PER_SITE) {
                list.add(candidate)
            } else {
                // Reserve a slot for a newly confirmed direct user selection.
                var worst = -1
                for (i in list.indices) {
                    val old = list[i]
                    if (old.site.key == candidate.site.key &&
                        (worst < 0 || compareCandidates(old, list[worst]) > 0)
                    ) {
                        worst = i
                    }
                }
                if (worst >= 0 && compareCandidates(candidate, list[worst]) < 0) {
                    list[worst] = candidate
                }
            }
            list.sortWith(Comparator(::compareCandidates))
        }
    }

    @JvmStatic
    fun getCachedAggregatedSources(a: MainActivity?, target: Cms.Video?): List<SourceCandidate> =
        getCachedAggregatedSources(a?.engineEpoch ?: 0, target)

    @JvmStatic
    fun getCachedAggregatedSources(epoch: Int, target: Cms.Video?): List<SourceCandidate> {
        if (target == null) return Collections.emptyList()
        val key = workCacheKey(epoch, target.title, target)
        synchronized(SESSION_CACHE_LOCK) {
            val cached = SESSION_SOURCE_CACHE[key]
            return if (cached == null) Collections.emptyList() else ArrayList(cached)
        }
    }

    @JvmStatic
    fun getCachedAggregatedSources(epoch: Int, title: String?): List<SourceCandidate> {
        // Title-only diagnostic callers can reuse a single unambiguous edition.
        val prefix = buildSessionSourceKey(epoch, title) + "|Y"
        synchronized(SESSION_CACHE_LOCK) {
            var found: List<SourceCandidate>? = null
            for ((k, v) in SESSION_SOURCE_CACHE) {
                if (!k.startsWith(prefix)) continue
                if (found != null) return Collections.emptyList()
                found = v
            }
            return if (found == null) Collections.emptyList() else ArrayList(found)
        }
    }

    private fun mergeSameCandidate(
        old: SourceCandidate,
        fresh: SourceCandidate,
    ): SourceCandidate {
        val merged =
            SourceCandidate(
                fresh.site,
                fresh.listing ?: old.listing,
                fresh.resolvedDetail ?: old.resolvedDetail,
                maxOf(fresh.matchScore, old.matchScore),
                if (fresh.latencyMs > 0L) fresh.latencyMs else old.latencyMs,
            )
        merged.detailLoading = fresh.detailLoading
        return merged
    }

    @JvmStatic
    fun compareCandidates(a: SourceCandidate?, b: SourceCandidate?): Int =
        KinoDetailMatchingPolicy.compareCandidates(a, b)

    @JvmStatic
    fun sameEdition(target: Cms.Video?, candidate: Cms.Video?): Boolean =
        KinoDetailCandidateMatchSupport.sameEdition(target, candidate)

    @JvmStatic
    fun detailMatchesCandidate(
        request: SourceCandidate?,
        detail: Cms.Video?,
        siblings: Iterable<SourceCandidate>?,
    ): Boolean =
        KinoDetailCandidateMatchSupport.detailMatchesCandidate(
            request,
            detail,
            siblings ?: emptyList(),
        )

    @JvmStatic
    fun detailMatchesListing(listing: Cms.Video?, detail: Cms.Video?): Boolean =
        KinoDetailCandidateMatchSupport.detailMatchesListing(listing, detail)

    @JvmStatic
    fun rankedSiteMatches(
        site: Cms.Site?,
        target: Cms.Video?,
        raw: List<Cms.Video>?,
    ): List<Cms.Video> =
        if (site == null) {
            emptyList()
        } else {
            KinoDetailCandidateMatchSupport.rankedSiteMatches(site, target, raw)
        }

    @JvmStatic
    fun markDetailResolved(a: MainActivity?, title: String?, site: Cms.Site?, detail: Cms.Video?) {
        if (site == null || detail == null) return
        cacheResolvedDetail(a, site, detail)
        val effectiveTitle =
            if (!title.isNullOrBlank()) title else detail.title
        if (effectiveTitle.trim().isEmpty()) return
        publishAggregatedSource(
            a,
            effectiveTitle,
            SourceCandidate(site, detail, detail, 1000, 0L),
        )
    }

    class PreSearchSession(@JvmField val sessionSerial: Int) {
        @JvmField val cancelled: AtomicBoolean = AtomicBoolean(false)
        @JvmField val byKey: LinkedHashMap<String, SourceCandidate> = LinkedHashMap()
        @JvmField val siteAliases: MutableMap<String, String> = LinkedHashMap()
        @JvmField val latencyBySiteKey: ConcurrentHashMap<String, Long> = ConcurrentHashMap()

        @Volatile
        @JvmField
        var coordinator: SearchCoordinator? = null

        @JvmField
        var queryWork: Cms.Video? = null

        @Volatile
        @JvmField
        var filterSubscriptionId: String = ""

        @JvmField
        var detailPrefetchedCount: Int = 0

        @JvmField
        var completedCount: Int = 0

        @JvmField
        var totalPlanned: Int = 0

        @Volatile
        @JvmField
        var bindFirstPlayable: Boolean = false

        @Volatile
        @JvmField
        var detailBoundFlag: BooleanArray? = null

        @Volatile
        @JvmField
        var onAutoBindBoundCallback: Runnable? = null

        @Volatile
        @JvmField
        var retryAutoBindRef: Runnable? = null

        @Volatile
        @JvmField
        var failedBindKeys: MutableSet<String>? = null

        @Volatile
        @JvmField
        var inFlightManualSerial: Int = -1

        fun cancel() {
            cancelled.set(true)
            val c = coordinator
            coordinator = null
            c?.close()
        }

        @Synchronized
        fun upsert(cand: SourceCandidate?): Boolean {
            if (cand == null || !cand.hasIdentity()) return false
            val k = cand.key()
            val alias = cand.site.siteId()
            if (alias.isNotEmpty()) {
                val owner = siteAliases[alias]
                if (owner != null && owner != cand.site.key) return false
                siteAliases[alias] = cand.site.key
            }
            val old = byKey[k]
            if (old == null) {
                var count = 0
                var worst: SourceCandidate? = null
                for (existing in byKey.values) {
                    if (existing.site.key != cand.site.key) continue
                    count++
                    if (worst == null || compareCandidates(existing, worst) > 0) worst = existing
                }
                if (count >= MAX_MATCHES_PER_SITE) {
                    val worstCand = worst
                    if (worstCand == null || compareCandidates(cand, worstCand) >= 0) return false
                    byKey.remove(worstCand.key())
                }
            }
            byKey[k] = if (old == null) cand else mergeSameCandidate(old, cand)
            return true
        }

        @Synchronized
        fun accepts(request: SourceCandidate?, detail: Cms.Video?): Boolean =
            detailMatchesCandidate(request, detail, byKey.values)

        @Synchronized
        fun nextSameSite(current: SourceCandidate?): SourceCandidate? {
            val failed = failedBindKeys ?: return null
            if (current == null) return null
            val currentKey = current.key()
            for (c in candidates(current.site.key)) {
                if (c.site.key == current.site.key &&
                    c.key() != currentKey &&
                    !failed.contains(c.key())
                ) {
                    return c
                }
            }
            return null
        }

        @Synchronized
        fun snapshot(activeSiteKey: String?): List<SourceCandidate> {
            val result = ArrayList<SourceCandidate>()
            val seen = HashSet<String>()
            val sorted = candidates(activeSiteKey)
            val failed = failedBindKeys
            for (c in sorted) {
                if (failed != null && failed.contains(c.key())) continue
                if (seen.add(c.site.key)) result.add(c)
            }
            for (c in sorted) {
                if (seen.add(c.site.key)) result.add(c)
            }
            return result
        }

        @Synchronized
        fun candidates(activeSiteKey: String?): List<SourceCandidate> {
            val out = ArrayList(byKey.values)
            val hasActive = !activeSiteKey.isNullOrEmpty()
            out.sortWith { x, y ->
                val xActive = hasActive && activeSiteKey == x.site.key
                val yActive = hasActive && activeSiteKey == y.site.key
                if (xActive != yActive) {
                    if (xActive) -1 else 1
                } else {
                    compareCandidates(x, y)
                }
            }
            return out
        }
    }

    @JvmStatic
    fun readyLineIndex(lines: List<Cms.Line>?, desired: Int): Int =
        KinoDetailMatchingPolicy.readyLineIndex(lines, desired)

    @JvmStatic
    fun initialSelection(
        video: Cms.Video?,
        bookmark: WatchHistory.Entry?,
        preferred: String?,
        saved: EpisodeSelection?,
        descending: Boolean,
    ): IntArray =
        KinoDetailWarehouseAndSelectionHelper.initialSelection(
            video,
            bookmark,
            preferred,
            saved,
            descending,
        )

    @JvmStatic
    fun formatHistoryCaption(
        a: MainActivity?,
        bookmark: WatchHistory.Entry?,
        episodeFileCaption: String?,
    ): String =
        if (a == null) {
            ""
        } else {
            KinoDetailMetadataAndPlaybackLabelSupport.formatHistoryCaption(
                a,
                bookmark,
                episodeFileCaption,
            )
        }

    @JvmStatic
    fun primaryPlayLabel(bm: WatchHistory.Entry?): String =
        KinoDetailMetadataAndPlaybackLabelSupport.primaryPlayLabel(bm)

    @JvmStatic
    fun resolveActiveEpisode(line: Cms.Line?, bookmark: WatchHistory.Entry?): Cms.Episode? =
        KinoDetailMetadataAndPlaybackLabelSupport.resolveActiveEpisode(line, bookmark)

    @JvmStatic
    fun resolveHistoryFallbackBookmark(
        matchedBookmark: WatchHistory.Entry?,
        pendingFallback: WatchHistory.Entry?,
        site: Cms.Site?,
        video: Cms.Video?,
    ): WatchHistory.Entry? =
        KinoDetailMetadataAndPlaybackLabelSupport.resolveHistoryFallbackBookmark(
            matchedBookmark,
            pendingFallback,
            site,
            video,
        )

    @JvmStatic
    fun findBookmark(a: MainActivity?, site: Cms.Site?, video: Cms.Video?): WatchHistory.Entry? {
        if (a == null || site == null || video == null) return null
        var aliasMatch: WatchHistory.Entry? = null
        for (entry in a.watchHistory()) {
            if (entry == null || video.id != entry.id) continue
            if (site.key == entry.site) {
                return entry
            }
            if (aliasMatch == null &&
                TvMultiSourceStore.siteMatchesHistoryKey(a, site, entry.site)
            ) {
                aliasMatch = entry
            }
        }
        return aliasMatch
    }

    @JvmStatic
    fun isGenericPlaceholderVodId(id: String?): Boolean =
        KinoDetailMetadataAndPlaybackLabelSupport.isGenericPlaceholderVodId(id)

    @JvmStatic
    fun mergeListingFallback(target: Cms.Video?, fallback: Cms.Video?) {
        mergeListingFallback(target, fallback, true)
    }

    @JvmStatic
    fun mergeListingFallback(
        target: Cms.Video?,
        fallback: Cms.Video?,
        sameSourceItem: Boolean,
    ) {
        KinoDetailMetadataAndPlaybackLabelSupport.mergeListingFallback(
            target,
            fallback,
            sameSourceItem,
        )
    }

    @JvmStatic
    fun hasPlayableLines(video: Cms.Video?): Boolean = Cms.hasPlayableLines(video)

    @JvmStatic
    fun buildEpisodesButtonLabel(video: Cms.Video?, lineIdx: Int): String =
        KinoDetailMetadataAndPlaybackLabelSupport.buildEpisodesButtonLabel(video, lineIdx)

    @JvmStatic
    fun showEpisodesDialog(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        initialLine: Int,
        initialPage: Int,
        onDismiss: Runnable?,
    ) {
        if (a == null || video == null || video.lines.isEmpty()) {
            a?.toast("该来源没有可播放线路")
            return
        }
        val safeLine = initialLine.coerceIn(0, video.lines.size - 1)
        TvNativeEpisodeSheet.show(a, site, video, safeLine, onDismiss)
    }

    private fun showEpisodesPopup(
        a: MainActivity,
        site: Cms.Site,
        video: Cms.Video,
        bookmark: WatchHistory.Entry?,
        screen: MainActivity.Screen,
        ui: TvDetailScreen,
    ) {
        if (!hasPlayableLines(video)) {
            a.toast("该来源没有可播放线路")
            return
        }
        val selection =
            initialSelection(
                video,
                bookmark,
                a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                screen.selection,
                a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
            )
        showEpisodesDialog(a, site, video, selection[0], selection[1]) {
            if (!hasPlayableLines(video)) return@showEpisodesDialog
            val updated =
                initialSelection(
                    video,
                    bookmark,
                    a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                    screen.selection,
                    a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
                )
            val activeLine = video.lines[updated[0]]
            val activeEp = resolveActiveEpisode(activeLine, bookmark)
            ui.updateEpisodeCaption(
                TvDetailScreen.formatEpisodeFileCaption(activeLine, activeEp),
                buildEpisodesButtonLabel(video, updated[0]),
            )
        }
    }

    @JvmStatic
    internal fun bindSeasonPopupDiscovery(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        ui: TvDetailScreen?,
    ) {
        if (a == null || site == null || video == null || ui == null) return
        ui.setSeasonsAction(null, null)
        DetailScreen.discoverTvRelatedSeasons(a, site, video, ui.view) { seasons ->
            ui.setDetectedSeasonCount(seasons.count(), seasons.isMovieSeries)
            val btnText = if (seasons.isMovieSeries) "☰ 系列 · 共 ${seasons.count()} 部" else "☰ 选季 · 共 ${seasons.count()} 季"
            ui.setSeasonsAction(btnText) {
                DetailScreen.showTvSeasonsPopup(a, site, video, seasons, false)
            }
        }
    }

    private fun openScrapeAndSkipDialog(
        a: MainActivity,
        valid: Valid,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        screen: MainActivity.Screen,
        ui: TvDetailScreen,
    ) {
        if (!valid.get() || TvCuratedHome.isCuratedSite(activeSite[0])) {
            a.toast("正在匹配可播放片源，稍后即可设置")
            return
        }
        val s = activeSite[0]
        val v = activeVideo[0]
        val sel =
            if (hasPlayableLines(v)) {
                initialSelection(
                    v,
                    activeBookmark[0],
                    a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                    screen.selection,
                    a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
                )
            } else {
                intArrayOf(0, 0)
            }
        val curLine = if (hasPlayableLines(v)) v.lines[sel[0]] else null
        TvSeriesScrapeDialog.show(a, s, v, curLine) {
            if (!valid.get()) return@show
            val ov = SeriesScrapeStore.load(a, s.key, v.id, v.title)
            if (ov != null) {
                TvSeriesScrapeDialog.applyOverrideToVideo(v, ov)
            }
            val updatedLine = if (hasPlayableLines(v)) v.lines[sel[0]] else null
            val updatedEp = resolveActiveEpisode(updatedLine, activeBookmark[0])
            val fc = TvDetailScreen.formatEpisodeFileCaption(updatedLine, updatedEp)
            ui.bindResolvedVideo(
                s,
                v,
                activeBookmark[0],
                com.poixtig.kino.data.KinoFavoritesRepository.contains(a, s.key, v.id),
                primaryPlayLabel(activeBookmark[0]),
                buildEpisodesButtonLabel(v, sel[0]),
                fc,
                formatHistoryCaption(a, activeBookmark[0], fc),
            )
            ui.refreshArtworkAfterScrapeUpdate(ov)
        }
    }

    @JvmStatic
    fun resolveCurrentWarehouseLabel(a: MainActivity?): String {
        if (a != null && a.multiSourceStore != null && a.configStore != null && !a.privateMode) {
            try {
                return a.multiSourceStore.resolveActiveWarehouseLabel(
                    ConfigLibrary(a.configStore.directory),
                    a.config,
                )
            } catch (_: Throwable) {
            }
        }
        return if (a != null && a.multiSourceStore != null) {
            a.multiSourceStore.resolveActiveWarehouseLabel(null, a.config)
        } else {
            "默认片库"
        }
    }

    /**
     * Filters searchable sites to a specific subscription warehouse when requested, or keeps all
     * enabled warehouses aggregated when [subscriptionId] is empty (default).
     */
    @JvmStatic
    fun filterSitesBySubscription(
        sites: List<Cms.Site>?,
        subscriptionId: String?,
    ): List<Cms.Site> = KinoDetailCandidateMatchSupport.filterSitesBySubscription(sites, subscriptionId)

    @JvmStatic
    fun resolveAggregateWarehouseLabel(
        a: MainActivity?,
        activeSubFilterId: String?,
        activeSubFilterName: String?,
    ): String =
        KinoDetailCandidateMatchSupport.resolveAggregateWarehouseLabel(
            a,
            activeSubFilterId,
            activeSubFilterName,
        )

    private fun switchToSourceCandidateInPlace(
        a: MainActivity,
        ui: TvDetailScreen,
        screen: MainActivity.Screen,
        valid: Valid,
        session: PreSearchSession?,
        cand: SourceCandidate?,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        activeSourceRequestSerial: IntArray,
        sessionQuery: String,
        manualSelection: Boolean,
        onBoundCallback: Runnable?,
        onFailedCallback: Runnable?,
    ) {
        if (session == null) return
        TvDetailHostSearchAndSwitchSupport.switchToSourceCandidateInPlace(
            a,
            ui,
            screen,
            valid,
            session,
            cand,
            activeSite,
            activeVideo,
            activeBookmark,
            activeSourceRequestSerial,
            sessionQuery,
            manualSelection,
            onBoundCallback,
            onFailedCallback,
        )
    }

    private fun startConcurrentPreSearch(
        a: MainActivity,
        ui: TvDetailScreen,
        valid: Valid,
        context: TvSearchContext,
        targetVideo: Cms.Video,
        query: String,
        session: PreSearchSession,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        screen: MainActivity.Screen,
        bindFirstPlayable: Boolean,
        detailBoundFlag: BooleanArray,
        activeSourceRequestSerial: IntArray,
        onBoundCallback: Runnable?,
    ) {
        TvDetailHostSearchAndSwitchSupport.startConcurrentPreSearch(
            a,
            ui,
            valid,
            context,
            targetVideo,
            query,
            session,
            activeSite,
            activeVideo,
            activeBookmark,
            screen,
            bindFirstPlayable,
            detailBoundFlag,
            activeSourceRequestSerial,
            onBoundCallback,
        )
    }

    @JvmStatic
    internal fun prefetchCandidateDetail(
        a: MainActivity?,
        ui: TvDetailScreen,
        valid: Valid,
        context: TvSearchContext,
        cacheEpoch: Int,
        title: String,
        session: PreSearchSession,
        cand: SourceCandidate?,
        activeSite: Array<Cms.Site>,
    ) {
        if (a == null || cand == null || cand.listing == null) return
        if (a.isFinishing ||
            a.isDestroyed ||
            session.cancelled.get() ||
            !valid.get() ||
            !context.matches(a.config, a.privateMode, a.engineEpoch)
        ) {
            return
        }
        a.loadDetail(
            cand.site,
            cand.listing.id,
            { detail ->
                if (a.isFinishing ||
                    a.isDestroyed ||
                    session.cancelled.get() ||
                    !valid.get() ||
                    !context.matches(a.config, a.privateMode, a.engineEpoch) ||
                    !Cms.hasReadyLines(detail) ||
                    !session.accepts(cand, detail) ||
                    !sameEdition(session.queryWork, detail)
                ) {
                    return@loadDetail
                }
                mergeListingFallback(detail, cand.listing)
                val resolved = cand.withResolvedDetail(detail, 0L)
                session.upsert(resolved)
                publishAggregatedSource(cacheEpoch, title, session.queryWork, resolved)
                ui.updateSourceCandidates(session.snapshot(activeSite[0].key))
            },
            {},
        )
    }

    private fun showWarehouseSwitcher(
        a: MainActivity,
        ui: TvDetailScreen,
        screen: MainActivity.Screen,
        contextRef: Array<TvSearchContext>,
        valid: Valid,
        sessionRef: Array<PreSearchSession?>,
        sessionSerialRef: IntArray,
        activeSourceRequestSerial: IntArray,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        query: String,
    ) {
        KinoDetailWarehouseAndSelectionHelper.showWarehouseSwitcher(
            a,
            ui,
            screen,
            contextRef,
            valid,
            sessionRef,
            sessionSerialRef,
            activeSourceRequestSerial,
            activeSite,
            activeVideo,
            activeBookmark,
            query,
        )
    }

    @JvmStatic
    internal fun invokeSwitchWarehouseInPlace(
        a: MainActivity?,
        ui: TvDetailScreen,
        screen: MainActivity.Screen,
        contextRef: Array<TvSearchContext>,
        valid: Valid,
        sessionRef: Array<PreSearchSession?>,
        sessionSerialRef: IntArray,
        activeSourceRequestSerial: IntArray,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        query: String,
        picked: TvMultiSourceStore.WarehouseOption?,
    ) {
        switchWarehouseInPlace(
            a,
            ui,
            screen,
            contextRef,
            valid,
            sessionRef,
            sessionSerialRef,
            activeSourceRequestSerial,
            activeSite,
            activeVideo,
            activeBookmark,
            query,
            picked,
        )
    }

    @JvmStatic
    internal fun invokeStartConcurrentPreSearch(
        a: MainActivity,
        ui: TvDetailScreen,
        valid: Valid,
        context: TvSearchContext,
        targetVideo: Cms.Video,
        query: String,
        session: PreSearchSession,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        screen: MainActivity.Screen,
        bindFirstPlayable: Boolean,
        detailBoundFlag: BooleanArray,
        activeSourceRequestSerial: IntArray,
        onBoundCallback: Runnable?,
    ) {
        startConcurrentPreSearch(
            a,
            ui,
            valid,
            context,
            targetVideo,
            query,
            session,
            activeSite,
            activeVideo,
            activeBookmark,
            screen,
            bindFirstPlayable,
            detailBoundFlag,
            activeSourceRequestSerial,
            onBoundCallback,
        )
    }

    private fun switchWarehouseInPlace(
        a: MainActivity?,
        ui: TvDetailScreen,
        screen: MainActivity.Screen,
        contextRef: Array<TvSearchContext>,
        valid: Valid,
        sessionRef: Array<PreSearchSession?>,
        sessionSerialRef: IntArray,
        activeSourceRequestSerial: IntArray,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        query: String,
        picked: TvMultiSourceStore.WarehouseOption?,
    ) {
        if (a == null ||
            picked == null ||
            a.worker == null ||
            a.ui == null ||
            a.configStore == null ||
            a.multiSourceStore == null ||
            !valid.get()
        ) {
            return
        }
        val nextSerial = ++sessionSerialRef[0]
        ui.setPreSearchStatus("正在切换至「${picked.displayLabel()}」并搜索《$query》…")

        a.worker.execute {
            try {
                val lib = ConfigLibrary(a.configStore.directory)
                if (!a.privateMode && !a.multiSourceStore.readState().initialized) {
                    a.multiSourceStore.ensureMigrated(
                        lib,
                        a.config?.raw ?: "",
                        a.configOrigin,
                        a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: "",
                    )
                }
                val built: TvMultiSourceStore.EffectiveBuild =
                    if (picked.kind == TvMultiSourceStore.WarehouseOption.KIND_DEPOT) {
                        val rawLeaf = SourceController.fetchImport(a, picked.depotUrl)
                        val leafCfg = Cms.parseConfig(rawLeaf, picked.depotUrl)
                        a.multiSourceStore.switchDepotAndBuild(
                            lib,
                            picked.subscriptionId,
                            picked.warehouseRoot,
                            leafCfg,
                            a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: "",
                            { cfg, st -> SourceController.available(a, cfg, st) },
                            System.currentTimeMillis(),
                        )
                    } else {
                        a.multiSourceStore.activateSubscriptionAndBuild(
                            lib,
                            picked.subscriptionId,
                            a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: "",
                            { cfg, st -> SourceController.available(a, cfg, st) },
                        )
                    }
                a.ui.post {
                    if (a.isFinishing ||
                        a.isDestroyed ||
                        !valid.get() ||
                        sessionSerialRef[0] != nextSerial
                    ) {
                        return@post
                    }
                    if (built.stale) {
                        ui.setPreSearchStatus("仓库配置已变更，保留现有线路")
                        a.toast("仓库配置已变更，请重试")
                        return@post
                    }
                    sessionRef[0]?.cancel()
                    val nextSession = PreSearchSession(nextSerial)
                    sessionRef[0] = nextSession
                    activeSourceRequestSerial[0]++

                    a.applyMultiSourceEffectiveBuild(
                        built,
                        false,
                        0,
                        0,
                        "已切换仓库：${picked.displayLabel()}",
                    )
                    // Refresh TvSearchContext after applyMultiSourceEffectiveBuild advances engineEpoch
                    contextRef[0] = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
                    if (!valid.get()) return@post

                    activeBookmark[0] = null
                    activeSite[0] = TvCuratedHome.curatedSite()
                    val clearedVideo = Cms.Video()
                    val prev = activeVideo[0]
                    clearedVideo.id = prev.id
                    clearedVideo.title = prev.title
                    clearedVideo.poster = prev.poster
                    clearedVideo.year = prev.year
                    clearedVideo.area = prev.area
                    clearedVideo.tag = prev.tag
                    clearedVideo.remarks = prev.remarks
                    clearedVideo.doubanScore = prev.doubanScore
                    clearedVideo.description = prev.description
                    clearedVideo.actor = prev.actor
                    clearedVideo.director = prev.director
                    activeVideo[0] = clearedVideo
                    screen.selection.line = ""
                    screen.selection.page = 0
                    screen.selection.selected = false
                    ui.setSeasonsAction(null, null)
                    ui.updateSourceCandidates(Collections.emptyList())
                    ui.bindResolvedVideo(
                        activeSite[0],
                        clearedVideo,
                        null,
                        false,
                        "正在匹配片源…",
                        "☰ 选集",
                        "",
                        "",
                    )
                    ui.play.isEnabled = false
                    ui.play.text = "正在匹配片源…"
                    ui.setLoadingStatus("正在新仓库中并发匹配片源…")
                    ui.setWarehouseControl(resolveCurrentWarehouseLabel(a)) {
                        showWarehouseSwitcher(
                            a,
                            ui,
                            screen,
                            contextRef,
                            valid,
                            sessionRef,
                            sessionSerialRef,
                            activeSourceRequestSerial,
                            activeSite,
                            activeVideo,
                            activeBookmark,
                            query,
                        )
                    }
                    val boundInNewDepot = booleanArrayOf(false)
                    startConcurrentPreSearch(
                        a,
                        ui,
                        valid,
                        contextRef[0],
                        clearedVideo,
                        query,
                        nextSession,
                        activeSite,
                        activeVideo,
                        activeBookmark,
                        screen,
                        true,
                        boundInNewDepot,
                        activeSourceRequestSerial,
                        null,
                    )
                }
            } catch (e: Exception) {
                a.ui.post {
                    if (a.isFinishing ||
                        a.isDestroyed ||
                        !valid.get() ||
                        sessionSerialRef[0] != nextSerial
                    ) {
                        return@post
                    }
                    ui.setPreSearchStatus("切换仓库失败，保留现有线路")
                    a.notice("切换仓库失败：${a.message(e)}")
                }
            }
        }
    }

    private fun buildManualSourceSelectListener(
        a: MainActivity,
        ui: TvDetailScreen,
        screen: MainActivity.Screen,
        valid: Valid,
        sessionRef: Array<PreSearchSession?>,
        activeSite: Array<Cms.Site>,
        activeVideo: Array<Cms.Video>,
        activeBookmark: Array<WatchHistory.Entry?>,
        activeSourceRequestSerial: IntArray,
        query: String,
    ): TvDetailScreen.SourceSelectListener {
        lateinit var listener: TvDetailScreen.SourceSelectListener
        listener = TvDetailScreen.SourceSelectListener { cand ->
            val activeSess = sessionRef[0]
            val expectedManualSerial = activeSourceRequestSerial[0] + 1
            if (activeSess != null) {
                activeSess.inFlightManualSerial = expectedManualSerial
            }
            switchToSourceCandidateInPlace(
                a,
                ui,
                screen,
                valid,
                activeSess,
                cand,
                activeSite,
                activeVideo,
                activeBookmark,
                activeSourceRequestSerial,
                query,
                true,
                {
                    if (activeSess != null &&
                        activeSess.inFlightManualSerial == expectedManualSerial
                    ) {
                        activeSess.inFlightManualSerial = -1
                    }
                    if (activeSess != null) {
                        val boundFlag = activeSess.detailBoundFlag
                        val wasBound = boundFlag != null && boundFlag[0]
                        if (boundFlag != null) {
                            boundFlag[0] = true
                        }
                        if (!wasBound) {
                            activeSess.onAutoBindBoundCallback?.run()
                        }
                    }
                },
                {
                    if (activeSess != null &&
                        activeSess.inFlightManualSerial == expectedManualSerial
                    ) {
                        activeSess.inFlightManualSerial = -1
                    }
                    if (activeSess != null && !activeSess.cancelled.get()) {
                        val failed = activeSess.failedBindKeys
                        if (cand != null && failed != null) {
                            failed.add(cand.key())
                            val next = activeSess.nextSameSite(cand)
                            ui.updateSourceCandidates(activeSess.snapshot(activeSite[0].key))
                            if (next != null) {
                                listener.onSelect(next)
                                return@switchToSourceCandidateInPlace
                            }
                        }
                        val boundFlag = activeSess.detailBoundFlag
                        if (activeSess.bindFirstPlayable &&
                            boundFlag != null &&
                            !boundFlag[0] &&
                            TvCuratedHome.isCuratedSite(activeSite[0])
                        ) {
                            activeSess.retryAutoBindRef?.run()
                        }
                    }
                },
            )
        }
        return listener
    }

    @JvmStatic
    fun show(a: MainActivity, site: Cms.Site, listing: Cms.Video, ready: Cms.Video?) {
        show(a, site, listing, ready, null, null)
    }

    @JvmStatic
    fun show(
        a: MainActivity,
        site: Cms.Site,
        listing: Cms.Video,
        ready: Cms.Video?,
        verifiedBackdrop: String?,
        verifiedLogoUrl: String?,
    ) {
        val paintStart = TvEpisodeFirstPaint.start()
        a.renderPage(listing.title.ifEmpty { "详情" }, "")
        val screen = a.current ?: return
        val ticket = a.generation
        val detailRoot = a.root
        val contextRef = arrayOf(TvSearchContext(a.config, a.privateMode, a.engineEpoch))
        val valid = Valid {
            a.current === screen &&
                (ticket == a.generation || (detailRoot != null && a.root === detailRoot)) &&
                !a.isFinishing && !a.isDestroyed &&
                contextRef[0].matches(a.config, a.privateMode, a.engineEpoch)
        }

        val initialVideo = ready ?: listing
        mergeListingFallback(initialVideo, listing)
        PlaybackController.clearMismatchedHistoryMigration(a, site, initialVideo)
        a.historyFallbackBookmark?.let { fb ->
            val fbTitle = fb.title?.trim().orEmpty()
            val curTitle = initialVideo.title.trim()
            if (fbTitle.isNotEmpty() && curTitle.isNotEmpty() &&
                !fbTitle.equals(curTitle, ignoreCase = true) &&
                fb.id != initialVideo.id
            ) {
                a.historyFallbackBookmark = null
            }
        }
        val savedOv = SeriesScrapeStore.load(a, site.key, initialVideo.id, initialVideo.title)
        if (savedOv != null) {
            TvSeriesScrapeDialog.applyOverrideToVideo(initialVideo, savedOv)
        }
        val activeSite = arrayOf(site)
        val activeVideo = arrayOf(initialVideo)
        val sameSiteHistoryRetried = booleanArrayOf(false)
        val initBm =
            resolveHistoryFallbackBookmark(
                findBookmark(a, site, initialVideo),
                a.historyFallbackBookmark,
                site,
                initialVideo,
            )
        val activeBookmark = arrayOf<WatchHistory.Entry?>(initBm)
        val initiallyPlayable = Cms.hasReadyLines(initialVideo)

        val initSel =
            if (initiallyPlayable) {
                initialSelection(
                    initialVideo,
                    activeBookmark[0],
                    a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                    screen.selection,
                    a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
                )
            } else {
                intArrayOf(0, 0)
            }
        val initLine = if (initiallyPlayable) initialVideo.lines[initSel[0]] else null
        val initEp = resolveActiveEpisode(initLine, activeBookmark[0])
        val initFileCaption = TvDetailScreen.formatEpisodeFileCaption(initLine, initEp)
        val initHistoryCaption = formatHistoryCaption(a, activeBookmark[0], initFileCaption)
        val initContinueCaption =
            TvDetailScreen.formatContinuePlaySubtitle(
                activeBookmark[0],
                initFileCaption,
                initHistoryCaption,
            )
        val initPlayLabel =
            if (!initiallyPlayable) "正在获取线路…" else primaryPlayLabel(activeBookmark[0])

        val sessionSerialRef = intArrayOf(1)
        val activeSourceRequestSerial = intArrayOf(0)
        val initialRequestSerial = activeSourceRequestSerial[0]
        val sessionRef = arrayOf<PreSearchSession?>(PreSearchSession(1))
        val holder = arrayOfNulls<TvDetailScreen>(1)
        var resolvedBackdrop = verifiedBackdrop
        var resolvedLogo = verifiedLogoUrl
        if (resolvedBackdrop.isNullOrBlank() || resolvedLogo.isNullOrBlank()) {
            val pre = ImmersivePoster.peekResolvedArtwork(a, site.key, initialVideo)
            if (pre != null) {
                if (resolvedBackdrop.isNullOrBlank()) {
                    resolvedBackdrop = pre.backdropUrl
                }
                if (resolvedLogo.isNullOrBlank()) {
                    resolvedLogo = pre.logoUrl
                }
            }
        }

        val ui =
            TvDetailScreen(
                a,
                site,
                initialVideo,
                resolvedBackdrop,
                resolvedLogo,
                com.poixtig.kino.data.KinoFavoritesRepository.contains(
                    a,
                    site.key,
                    initialVideo.id,
                ),
                initiallyPlayable,
                initPlayLabel,
                buildEpisodesButtonLabel(initialVideo, initSel[0]),
                if (initContinueCaption.isNotEmpty()) initContinueCaption else initFileCaption,
                if (initContinueCaption.isNotEmpty()) "" else initHistoryCaption,
                object : TvDetailScreen.Actions {
                    override fun back() {
                        sessionRef[0]?.cancel()
                        if (valid.get()) a.onBackPressed()
                    }

                    override fun play() {
                        val s = activeSite[0]
                        val v = activeVideo[0]
                        if (!valid.get() ||
                            TvCuratedHome.isCuratedSite(s) ||
                            !hasPlayableLines(v)
                        ) {
                            return
                        }
                        val bm = activeBookmark[0]
                        val sel =
                            initialSelection(
                                v,
                                bm,
                                a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                                screen.selection,
                                a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
                            )
                        val line = v.lines[sel[0]]
                        val ep = resolveActiveEpisode(line, bm) ?: return
                        val match =
                            if (bm == null) null else HistoryResumeMatcher.matchEpisode(v, bm)
                        if (match != null && match.line === line && match.episode === ep) {
                            a.playBookmark(s, v, bm)
                        } else {
                            a.resolvePlayer(s, v, line, ep)
                        }
                    }

                    override fun episodes() {
                        if (!valid.get() || TvCuratedHome.isCuratedSite(activeSite[0])) {
                            return
                        }
                        val targetUi = holder[0] ?: return
                        showEpisodesPopup(
                            a,
                            activeSite[0],
                            activeVideo[0],
                            activeBookmark[0],
                            screen,
                            targetUi,
                        )
                    }

                    override fun favorite() {
                        if (!valid.get()) return
                        if (TvCuratedHome.isCuratedSite(activeSite[0])) {
                            a.toast("正在匹配可播放片源，稍后即可收藏")
                            return
                        }
                        holder[0]?.setFavorite(
                            DetailScreen.toggleFavorite(a, activeSite[0], activeVideo[0]),
                        )
                    }

                    override fun synopsis() {
                        if (valid.get()) {
                            AppDialog.Builder(a)
                                .setTitle(activeVideo[0].title)
                                .setMessage(DetailScreen.buildFullSynopsisMessage(activeVideo[0]))
                                .setPositiveButton("关闭", null)
                                .show()
                        }
                    }
                },
            )
        holder[0] = ui
        if (!resolvedLogo.isNullOrBlank()) {
            ui.setTitleLogoUrl(resolvedLogo)
        }
        if (activeBookmark[0] != null) ui.setBookmark(activeBookmark[0])
        ui.setScrapeAction {
            openScrapeAndSkipDialog(a, valid, activeSite, activeVideo, activeBookmark, screen, ui)
        }
        ui.setAllSourceSearchAction {
            if (!valid.get()) return@setAllSourceSearchAction
            val q = activeVideo[0].title.ifEmpty { initialVideo.title }
            TvDetailAllSourceSearchDialog.show(a, q) { pickedSite, pickedVideo ->
                a.openListing(pickedSite, pickedVideo)
            }
        }

        val query = initialVideo.title.trim()
        ui.setWarehouseControl(resolveAggregateWarehouseLabel(a, "", "")) {
            showWarehouseSwitcher(
                a,
                ui,
                screen,
                contextRef,
                valid,
                sessionRef,
                sessionSerialRef,
                activeSourceRequestSerial,
                activeSite,
                activeVideo,
                activeBookmark,
                query,
            )
        }
        ui.setSourceSelectListener(
            buildManualSourceSelectListener(
                a,
                ui,
                screen,
                valid,
                sessionRef,
                activeSite,
                activeVideo,
                activeBookmark,
                activeSourceRequestSerial,
                query,
            ),
        )
        ui.view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}

                override fun onViewDetachedFromWindow(v: View) {
                    sessionRef[0]?.cancel()
                }
            },
        )

        if (!TvCuratedHome.isCuratedSite(site)) {
            val primaryCand =
                SourceCandidate(
                    site,
                    initialVideo,
                    if (initiallyPlayable) initialVideo else null,
                    1000,
                    0L,
                )
            sessionRef[0]?.upsert(primaryCand)
            if (initiallyPlayable) {
                markDetailResolved(a, initialVideo.title, site, initialVideo)
            }
            sessionRef[0]?.let { ui.updateSourceCandidates(it.snapshot(site.key)) }
        }

        // Mount immediately so entering detail is instant
        mountDetail(a, ui, paintStart, initiallyPlayable)

        if (!initiallyPlayable) {
            ui.setSourceLoading("正在获取播放线路…")
            if (screen.focus == null || screen.focus == "detail-back") {
                screen.focus = "detail-favorite"
            }
        } else {
            bindSeasonPopupDiscovery(a, site, initialVideo, ui)
            if (screen.focus == null || screen.focus == "detail-back") {
                screen.focus = "detail-play"
            }
        }
        a.restore(screen)

        val deferPreSearchForHistory = !initiallyPlayable && activeBookmark[0] != null
        val preSearchStarted = booleanArrayOf(false)
        val launchPreSearchIfNeeded = Runnable {
            if (preSearchStarted[0] || query.isEmpty() || !valid.get()) return@Runnable
            preSearchStarted[0] = true
            startConcurrentPreSearch(
                a,
                ui,
                valid,
                contextRef[0],
                activeVideo[0],
                query,
                requireNotNull(sessionRef[0]),
                activeSite,
                activeVideo,
                activeBookmark,
                screen,
                false,
                booleanArrayOf(Cms.hasReadyLines(activeVideo[0])),
                activeSourceRequestSerial,
                null,
            )
        }
        if (!deferPreSearchForHistory) {
            launchPreSearchIfNeeded.run()
        }

        lateinit var bindInPlace: MainActivity.Done<Cms.Video>
        bindInPlace = MainActivity.Done { resolved ->
            if (!valid.get() ||
                activeSourceRequestSerial[0] != initialRequestSerial ||
                resolved == null
            ) {
                return@Done
            }
            mergeListingFallback(resolved, listing)
            val ov = SeriesScrapeStore.load(a, site.key, resolved.id, resolved.title)
            if (ov != null) TvSeriesScrapeDialog.applyOverrideToVideo(resolved, ov)
            activeVideo[0] = resolved
            var bm =
                resolveHistoryFallbackBookmark(
                    findBookmark(a, site, resolved),
                    a.historyFallbackBookmark,
                    site,
                    resolved,
                )
            if (bm == null &&
                sameSiteHistoryRetried[0] &&
                activeBookmark[0] != null &&
                activeBookmark[0]?.site == site.key
            ) {
                bm = activeBookmark[0]
            }
            activeBookmark[0] = bm
            val playable = hasPlayableLines(resolved)
            val sel =
                if (playable) {
                    initialSelection(
                        resolved,
                        bm,
                        a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                        screen.selection,
                        a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
                    )
                } else {
                    intArrayOf(0, 0)
                }
            val activeLine = if (playable) resolved.lines[sel[0]] else null
            val activeEpisode = resolveActiveEpisode(activeLine, bm)
            val fileCap = TvDetailScreen.formatEpisodeFileCaption(activeLine, activeEpisode)
            val histCap = formatHistoryCaption(a, bm, fileCap)
            if (Cms.hasReadyLines(resolved)) {
                val sess = sessionRef[0]
                if (sess != null) {
                    sess.upsert(SourceCandidate(site, resolved, resolved, 1000, 0L))
                    markDetailResolved(a, resolved.title, site, resolved)
                    launchPreSearchIfNeeded.run()
                    val snap = sess.snapshot(site.key)
                    if (resolved.title.trim().isNotEmpty() &&
                        buildSessionSourceKey(a, resolved.title) != buildSessionSourceKey(a, query)
                    ) {
                        for (sc in snap) {
                            publishAggregatedSource(a.engineEpoch, resolved.title, resolved, sc)
                        }
                    }
                    ui.updateSourceCandidates(snap)
                }
            }
            ui.bindResolvedVideo(
                site,
                resolved,
                bm,
                com.poixtig.kino.data.KinoFavoritesRepository.contains(a, site.key, resolved.id),
                primaryPlayLabel(bm),
                buildEpisodesButtonLabel(resolved, sel[0]),
                fileCap,
                histCap,
            )
            if (resolved.hasPendingLinkNotice && !Cms.hasReadyLines(resolved)) {
                ui.setSourceFailure("该来源标记线路待补链，可重试本源或查找其它片源")
                return@Done
            }
            if (!playable) {
                var pendingFallback = a.historyFallbackBookmark
                if (pendingFallback != null &&
                    !PlaybackController.matchesHistoryFallbackBookmark(
                        pendingFallback,
                        site,
                        resolved,
                    )
                ) {
                    a.historyFallbackBookmark = null
                    pendingFallback = null
                }
                val fallbackBm =
                    resolveHistoryFallbackBookmark(bm, pendingFallback, site, resolved)
                if (fallbackBm != null && site.searchable && !sameSiteHistoryRetried[0]) {
                    sameSiteHistoryRetried[0] = true
                    tryRecoverSameSiteHistoryDetail(
                        a,
                        site,
                        fallbackBm,
                        contextRef[0],
                        valid,
                        activeSourceRequestSerial,
                        initialRequestSerial,
                        listing,
                        ui,
                        activeBookmark,
                        bindInPlace,
                    ) {
                        if (!a.historyFallbackInFlight &&
                            CatalogScreen.hasAlternativeHistorySources(a, site.key)
                        ) {
                            a.historyFallbackBookmark = null
                            CatalogScreen.resumeHistoryFromAlternativeSources(
                                a,
                                fallbackBm,
                                site.key,
                                "原片源暂无可播放线路",
                                true,
                            )
                            return@tryRecoverSameSiteHistoryDetail
                        }
                        ui.setSourceFailure("该来源没有返回可播放线路，可在下方片源轨切换其他片源")
                    }
                    return@Done
                }
                if (fallbackBm != null &&
                    !a.historyFallbackInFlight &&
                    CatalogScreen.hasAlternativeHistorySources(a, site.key)
                ) {
                    a.historyFallbackBookmark = null
                    CatalogScreen.resumeHistoryFromAlternativeSources(
                        a,
                        fallbackBm,
                        site.key,
                        "原片源暂无可播放线路",
                        true,
                    )
                    return@Done
                }
                val altCand = sessionRef[0]?.snapshot(site.key)?.firstOrNull {
                    it.site.key != site.key && it.hasIdentity()
                }
                if (altCand != null && sessionRef[0] != null) {
                    TvDetailHostSearchAndSwitchSupport.switchToSourceCandidateInPlace(
                        a,
                        ui,
                        screen,
                        valid,
                        requireNotNull(sessionRef[0]),
                        altCand,
                        activeSite,
                        activeVideo,
                        activeBookmark,
                        activeSourceRequestSerial,
                        query,
                        false,
                        { focusReadyPlayIfAtEntry(a, screen, ui) },
                        { ui.setSourceFailure("该来源没有返回可播放线路，可在下方片源轨切换其他片源") },
                    )
                } else {
                    ui.setSourceFailure("该来源没有返回可播放线路，可在下方片源轨切换其他片源")
                }
            } else {
                ui.setLoadingStatus("")
                bindSeasonPopupDiscovery(a, site, resolved, ui)
                focusReadyPlayIfAtEntry(a, screen, ui)
            }
        }

        val onDetailError = MainActivity.Done<Throwable> { error ->
            if (!valid.get() || activeSourceRequestSerial[0] != initialRequestSerial) {
                return@Done
            }
            var pendingFallback = a.historyFallbackBookmark
            if (pendingFallback != null &&
                !PlaybackController.matchesHistoryFallbackBookmark(
                    pendingFallback,
                    site,
                    initialVideo,
                )
            ) {
                a.historyFallbackBookmark = null
                pendingFallback = null
            }
            val fallbackBm =
                resolveHistoryFallbackBookmark(
                    activeBookmark[0],
                    pendingFallback,
                    site,
                    initialVideo,
                )
            if (fallbackBm != null && site.searchable && !sameSiteHistoryRetried[0]) {
                sameSiteHistoryRetried[0] = true
                tryRecoverSameSiteHistoryDetail(
                    a,
                    site,
                    fallbackBm,
                    contextRef[0],
                    valid,
                    activeSourceRequestSerial,
                    initialRequestSerial,
                    listing,
                    ui,
                    activeBookmark,
                    bindInPlace,
                ) {
                    if (!a.historyFallbackInFlight &&
                        CatalogScreen.hasAlternativeHistorySources(a, site.key)
                    ) {
                        a.historyFallbackBookmark = null
                        CatalogScreen.resumeHistoryFromAlternativeSources(
                            a,
                            fallbackBm,
                            site.key,
                            "原片源加载失败",
                            true,
                        )
                        return@tryRecoverSameSiteHistoryDetail
                    }
                    ui.setSourceFailure(a.message(error))
                }
                return@Done
            }
            if (fallbackBm != null &&
                !a.historyFallbackInFlight &&
                CatalogScreen.hasAlternativeHistorySources(a, site.key)
            ) {
                a.historyFallbackBookmark = null
                CatalogScreen.resumeHistoryFromAlternativeSources(
                    a,
                    fallbackBm,
                    site.key,
                    "原片源加载失败",
                    true,
                )
                return@Done
            }
            val altCand = sessionRef[0]?.snapshot(site.key)?.firstOrNull {
                it.site.key != site.key && it.hasIdentity()
            }
            if (altCand != null && sessionRef[0] != null) {
                TvDetailHostSearchAndSwitchSupport.switchToSourceCandidateInPlace(
                    a,
                    ui,
                    screen,
                    valid,
                    requireNotNull(sessionRef[0]),
                    altCand,
                    activeSite,
                    activeVideo,
                    activeBookmark,
                    activeSourceRequestSerial,
                    query,
                    false,
                    { focusReadyPlayIfAtEntry(a, screen, ui) },
                    { ui.setSourceFailure(a.message(error)) },
                )
            } else {
                ui.setSourceFailure(a.message(error))
            }
        }

        if (ready != null) {
            try {
                bindInPlace.accept(ready)
            } catch (e: Throwable) {
                AppLog.w("TvDetailHost", "bindInPlace ready detail failed", e)
                a.notice("详情数据无法显示，请返回后重试。")
            }
        } else if (initiallyPlayable) {
            if (!a.reduced && listing.description.trim().isEmpty()) {
                ui.setLoadingStatus("正在补全详情…")
                a.loadDetail(site, listing.id, bindInPlace, onDetailError)
            }
        } else if (activeBookmark[0] != null &&
            site.searchable &&
            isGenericPlaceholderVodId(listing.id)
        ) {
            sameSiteHistoryRetried[0] = true
            val placeholderBm = activeBookmark[0] ?: return
            tryRecoverSameSiteHistoryDetail(
                a,
                site,
                placeholderBm,
                contextRef[0],
                valid,
                activeSourceRequestSerial,
                initialRequestSerial,
                listing,
                ui,
                activeBookmark,
                bindInPlace,
            ) {
                if (!a.historyFallbackInFlight &&
                    CatalogScreen.hasAlternativeHistorySources(a, site.key)
                ) {
                    a.historyFallbackBookmark = null
                    CatalogScreen.resumeHistoryFromAlternativeSources(
                        a,
                        placeholderBm,
                        site.key,
                        "原片源暂无可播放线路",
                        true,
                    )
                    return@tryRecoverSameSiteHistoryDetail
                }
                ui.setSourceFailure("该来源没有返回可播放线路")
            }
        } else {
            if (a.historyFallbackBookmark != null && listing.id.trim().isNotEmpty()) {
                val staleKey = "${a.engineEpoch}:${site.key.length}:${site.key}${listing.id}"
                a.detailCache.remove(staleKey)
                SourceController.invalidateDetailDiskCache(a, site, listing.id)
            }
            a.loadDetail(site, listing.id, bindInPlace, onDetailError)
        }
    }

    private fun tryRecoverSameSiteHistoryDetail(
        a: MainActivity,
        site: Cms.Site,
        fallbackBm: WatchHistory.Entry,
        context: TvSearchContext,
        valid: Valid,
        activeSourceRequestSerial: IntArray,
        expectedRequestSerial: Int,
        listingFallback: Cms.Video,
        ui: TvDetailScreen,
        activeBookmark: Array<WatchHistory.Entry?>,
        bindInPlace: MainActivity.Done<Cms.Video>,
        onRecoverFailed: Runnable,
    ) {
        KinoDetailSourceSelectionAndRecovery.tryRecoverSameSiteHistoryDetail(
            a,
            site,
            fallbackBm,
            context,
            valid,
            activeSourceRequestSerial,
            expectedRequestSerial,
            listingFallback,
            ui,
            activeBookmark,
            bindInPlace,
            onRecoverFailed,
        )
    }

    @JvmStatic
    fun openCurated(a: MainActivity?, curated: Cms.Video?) {
        openCurated(a, curated, true, null, null)
    }

    @JvmStatic
    fun openCurated(a: MainActivity?, curated: Cms.Video?, pushHistory: Boolean) {
        openCurated(a, curated, pushHistory, null, null)
    }

    @JvmStatic
    fun openCurated(
        a: MainActivity?,
        curated: Cms.Video?,
        verifiedBackdrop: String?,
        verifiedLogoUrl: String?,
    ) {
        openCurated(a, curated, true, verifiedBackdrop, verifiedLogoUrl)
    }

    @JvmStatic
    fun openCurated(
        a: MainActivity?,
        curated: Cms.Video?,
        pushHistory: Boolean,
        verifiedBackdrop: String?,
        verifiedLogoUrl: String?,
    ) {
        if (a == null || curated == null || curated.title.trim().isEmpty()) {
            return
        }
        a.open(
            MainActivity.Screen {
                showCurated(a, curated, verifiedBackdrop, verifiedLogoUrl)
            },
            pushHistory,
        )
    }

    @JvmStatic
    fun selectCuratedSearchSources(
        prioritizedSources: List<Cms.Site>?,
        selectedSiteKey: String?,
        maxCount: Int,
    ): List<Cms.Site> =
        KinoDetailSourceSelectionAndRecovery.selectCuratedSearchSources(
            prioritizedSources,
            selectedSiteKey,
            maxCount,
        )

    @JvmStatic
    fun selectPreSearchSources(
        prioritizedSources: List<Cms.Site>?,
        primarySiteKey: String?,
        excludeSiteKey: String?,
        maxCount: Int,
    ): List<Cms.Site> =
        KinoDetailSourceSelectionAndRecovery.selectPreSearchSources(
            prioritizedSources,
            primarySiteKey,
            excludeSiteKey,
            maxCount,
        )

    @JvmStatic
    fun collectUserSearchableSites(a: MainActivity?): List<Cms.Site> =
        KinoDetailSourceSelectionAndRecovery.collectUserSearchableSites(a)

    @JvmStatic
    fun cardSearchSites(
        a: MainActivity?,
        sites: List<Cms.Site>?,
        preferredKey: String?,
    ): List<Cms.Site> =
        KinoDetailSourceSelectionAndRecovery.cardSearchSites(a, sites, preferredKey)

    @JvmStatic
    fun cardSearchRequestMs(a: MainActivity?, siteCount: Int): Long =
        KinoDetailSourceSelectionAndRecovery.cardSearchRequestMs(a, siteCount)

    @JvmStatic
    @Throws(Exception::class)
    fun searchCardMatches(
        a: MainActivity,
        context: TvSearchContext,
        site: Cms.Site,
        target: Cms.Video,
        query: String,
    ): List<Cms.Video> =
        KinoDetailSourceSelectionAndRecovery.searchCardMatches(a, context, site, target, query)

    private fun showCurated(
        a: MainActivity,
        curated: Cms.Video,
        verifiedBackdrop: String?,
        verifiedLogoUrl: String?,
    ) {
        val paintStart = TvEpisodeFirstPaint.start()
        val query = curated.title.trim()
        a.renderPage(query.ifEmpty { "热门推荐" }, "")
        val screen = a.current ?: return
        val ticket = a.generation
        val detailRoot = a.root
        val contextRef = arrayOf(TvSearchContext(a.config, a.privateMode, a.engineEpoch))
        val valid = Valid {
            a.current === screen &&
                (ticket == a.generation || (detailRoot != null && a.root === detailRoot)) &&
                !a.isFinishing && !a.isDestroyed &&
                contextRef[0].matches(a.config, a.privateMode, a.engineEpoch)
        }

        // Always clear stale fallback bookmark from any previous video when opening a new curated detail
        a.historyFallbackBookmark = null
        val activeSite = arrayOf(TvCuratedHome.curatedSite())
        val activeVideo = arrayOf(curated)
        val activeBookmark = arrayOfNulls<WatchHistory.Entry>(1)
        val detailBound = booleanArrayOf(false)
        val sessionSerialRef = intArrayOf(1)
        val activeSourceRequestSerial = intArrayOf(0)
        val sessionRef = arrayOf<PreSearchSession?>(PreSearchSession(1))
        val holder = arrayOfNulls<TvDetailScreen>(1)
        var resolvedBackdrop = verifiedBackdrop
        var resolvedLogo = verifiedLogoUrl
        if (resolvedBackdrop.isNullOrBlank() || resolvedLogo.isNullOrBlank()) {
            val pre = ImmersivePoster.peekResolvedArtwork(a, curated)
            if (pre != null) {
                if (resolvedBackdrop.isNullOrBlank()) {
                    resolvedBackdrop = pre.backdropUrl
                }
                if (resolvedLogo.isNullOrBlank()) {
                    resolvedLogo = pre.logoUrl
                }
            }
        }

        val ui =
            TvDetailScreen(
                a,
                activeSite[0],
                curated,
                resolvedBackdrop,
                resolvedLogo,
                false,
                false,
                "正在匹配片源…",
                "☰ 选集",
                "",
                "",
                object : TvDetailScreen.Actions {
                    override fun back() {
                        sessionRef[0]?.cancel()
                        if (valid.get()) a.onBackPressed()
                    }

                    override fun play() {
                        val v = activeVideo[0]
                        val s = activeSite[0]
                        if (!valid.get() ||
                            TvCuratedHome.isCuratedSite(s) ||
                            !hasPlayableLines(v)
                        ) {
                            return
                        }
                        val bm = activeBookmark[0]
                        val sel =
                            initialSelection(
                                v,
                                bm,
                                a.prefs.getString(Prefs.PREFERRED_LINE, ""),
                                screen.selection,
                                a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
                            )
                        val line = v.lines[sel[0]]
                        val ep = resolveActiveEpisode(line, bm) ?: return
                        val match =
                            if (bm == null) null else HistoryResumeMatcher.matchEpisode(v, bm)
                        if (match != null && match.line === line && match.episode === ep) {
                            a.playBookmark(s, v, bm)
                        } else {
                            a.resolvePlayer(s, v, line, ep)
                        }
                    }

                    override fun episodes() {
                        if (!valid.get() || TvCuratedHome.isCuratedSite(activeSite[0])) {
                            return
                        }
                        val targetUi = holder[0] ?: return
                        showEpisodesPopup(
                            a,
                            activeSite[0],
                            activeVideo[0],
                            activeBookmark[0],
                            screen,
                            targetUi,
                        )
                    }

                    override fun favorite() {
                        if (!valid.get()) return
                        if (TvCuratedHome.isCuratedSite(activeSite[0])) {
                            a.toast("正在匹配可播放片源，稍后即可收藏")
                            return
                        }
                        holder[0]?.setFavorite(
                            DetailScreen.toggleFavorite(a, activeSite[0], activeVideo[0]),
                        )
                    }

                    override fun synopsis() {
                        if (valid.get()) {
                            AppDialog.Builder(a)
                                .setTitle(activeVideo[0].title)
                                .setMessage(DetailScreen.buildFullSynopsisMessage(activeVideo[0]))
                                .setPositiveButton("关闭", null)
                                .show()
                        }
                    }
                },
            )
        holder[0] = ui
        if (!resolvedLogo.isNullOrBlank()) {
            ui.setTitleLogoUrl(resolvedLogo)
        }
        ui.setScrapeAction {
            openScrapeAndSkipDialog(a, valid, activeSite, activeVideo, activeBookmark, screen, ui)
        }
        ui.setAllSourceSearchAction {
            if (!valid.get()) return@setAllSourceSearchAction
            val q = activeVideo[0].title.ifEmpty { curated.title }
            TvDetailAllSourceSearchDialog.show(a, q) { pickedSite, pickedVideo ->
                a.openListing(pickedSite, pickedVideo)
            }
        }
        ui.setWarehouseControl(resolveAggregateWarehouseLabel(a, "", "")) {
            showWarehouseSwitcher(
                a,
                ui,
                screen,
                contextRef,
                valid,
                sessionRef,
                sessionSerialRef,
                activeSourceRequestSerial,
                activeSite,
                activeVideo,
                activeBookmark,
                query,
            )
        }
        ui.setSourceSelectListener(
            buildManualSourceSelectListener(
                a,
                ui,
                screen,
                valid,
                sessionRef,
                activeSite,
                activeVideo,
                activeBookmark,
                activeSourceRequestSerial,
                query,
            ),
        )

        ui.view.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}

                override fun onViewDetachedFromWindow(v: View) {
                    sessionRef[0]?.cancel()
                }
            },
        )

        mountDetail(a, ui, paintStart, false)
        screen.focus = "detail-favorite"
        a.restore(screen)

        val allSources = collectUserSearchableSites(a)
        if (allSources.isEmpty()) {
            ui.play.text = "暂无片源"
            ui.setLoadingStatus("尚未配置可用片源，可点击下方「换仓」或前往设置导入")
            ui.setPreSearchStatus("当前仓库暂无可搜索片源")
            return
        }

        ui.setLoadingStatus("正在并发匹配片源…")
        startConcurrentPreSearch(
            a,
            ui,
            valid,
            contextRef[0],
            curated,
            query,
            requireNotNull(sessionRef[0]),
            activeSite,
            activeVideo,
            activeBookmark,
            screen,
            true,
            detailBound,
            activeSourceRequestSerial,
        ) { focusReadyPlayIfAtEntry(a, screen, ui) }
    }

    private fun mountDetail(
        a: MainActivity,
        ui: TvDetailScreen,
        started: Long,
        playable: Boolean,
    ) {
        val rootView = a.root ?: return
        rootView.removeView(a.scroll)
        if (!a.reduced) {
            ui.view.alpha = 0f
            ui.view.scaleX = 0.985f
            ui.view.scaleY = 0.985f
        }
        rootView.addView(ui.view, FrameLayout.LayoutParams(-1, -1))
        if (!a.reduced) {
            ui.view
                .animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
        TvEpisodeFirstPaint.attach(ui.view, started, playable)
        a.scroll = ui.scroll
        a.body = ui.content
    }

    private fun focusReadyPlayIfAtEntry(
        a: MainActivity,
        screen: MainActivity.Screen,
        ui: TvDetailScreen,
    ) {
        val focused = a.currentFocus
        if (focused != null && !isPendingEntryFocusTag(focused.tag)) return
        screen.focus = "detail-play"
        ui.play.requestFocus()
    }

    @JvmStatic
    fun isPendingEntryFocusTag(tag: Any?): Boolean =
        tag == "detail-play" || tag == "detail-back" || tag == "detail-favorite"
}
