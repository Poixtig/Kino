// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Category listing, paginated video grid browsing, and watch history management extracted from
 * [MainActivity].
 */
internal object CatalogScreen {
    private const val LISTING_CACHE_TTL_MS: Long = 5L * 60L * 1000L
    private const val LISTING_CACHE_MAX: Int = 24

    private fun interface ListingPairRenderer {
        fun render(pair: Array<Any?>)
    }

    private class CachedListing(
        val listing: Cms.Listing,
        val savedAtMs: Long,
    )

    private val LISTING_CACHE: MutableMap<String, CachedListing> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, CachedListing>(LISTING_CACHE_MAX + 1, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, CachedListing>?,
                ): Boolean {
                    return size > LISTING_CACHE_MAX
                }
            },
        )

    private fun listingCacheKey(
        a: MainActivity,
        s: Cms.Site,
        cat: String?,
        page: Int,
        search: String?,
    ): String {
        return KinoCatalogScreenPolicySupport.listingCacheKey(
            a.engineEpoch.toLong(),
            s,
            cat,
            page,
            search,
        )
    }

    /** Modern 10-foot Chinese page header replacing legacy ASCII eyebrows and 82x32dp back buttons. */
    @JvmStatic
    fun categories(a: MainActivity, s: Cms.Site) {
        PlaybackControls.resetTvSessionSpeed()
        a.prefs.edit().putString(Prefs.SELECTED_SITE, s.key).apply()
        a.renderPage("", "")

        a.load(
            "正在读取分类…",
            { Cms.categories(a.engine(s).home()) },
        ) { cats ->
            if (cats.isEmpty()) {
                a.notice("来源没有返回分类，可尝试“最新内容”或搜索。")
                return@load
            }
            com.poixtig.kino.compose.KinoComposeCatalogScreen.mountCategories(
                a,
                s,
                cats,
            ) { c ->
                a.open(MainActivity.Screen { videos(a, s, c.id, c.name, 1, null) }, true)
            }
        }
    }

    @JvmStatic
    fun probeEmptyFolderDetail(
        selected: SourceEngine?,
        folderId: String?,
        fallbackTitle: String?,
    ): Cms.Video? {
        if (selected == null || folderId.isNullOrBlank()) return null
        return try {
            val raw = selected.detail(folderId.trim())
            if (raw.isNullOrBlank()) return null
            val det = Cms.listing(raw)
            if (det == null || det.videos.isEmpty()) return null
            val v = det.videos[0]
            if (v == null || v.lines == null || v.lines.isEmpty()) return null
            if (v.id.isNullOrBlank()) v.id = folderId.trim()
            if (v.title.isNullOrBlank() && !fallbackTitle.isNullOrBlank()) {
                v.title = fallbackTitle.trim()
            }
            v.tag = ""
            v
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun videos(
        a: MainActivity,
        s: Cms.Site,
        cat: String?,
        title: String?,
        page: Int,
        search: String?,
    ) {
        PlaybackControls.resetTvSessionSpeed()
        a.renderPage("", "")

        val cacheKey = listingCacheKey(a, s, cat, page, search)
        val updateComposeVideos =
            com.poixtig.kino.compose.KinoComposeCatalogScreen.mountVideosHost(
                a = a,
                initialState = com.poixtig.kino.compose.ComposeCatalogVideosState(
                    title = title ?: "",
                    subtitle = "${s.name} · 第 $page 页",
                    page = page,
                    pageCount = 0,
                    loading = true,
                ),
                onOpenVideo = { v ->
                    if ("folder" == v.tag) {
                        a.open(MainActivity.Screen { videos(a, s, v.id, v.title, 1, null) }, true)
                    } else {
                        a.detail(s, v)
                    }
                },
                onPrevPage = {
                    if (page > 1) {
                        a.open(MainActivity.Screen { videos(a, s, cat, title, page - 1, search) }, false)
                    }
                },
                onNextPage = {
                    a.open(MainActivity.Screen { videos(a, s, cat, title, page + 1, search) }, false)
                },
            )
        val renderListingPair = ListingPairRenderer { pair ->
            val fallbackVideo = pair[1] as Cms.Video?
            if (fallbackVideo != null) {
                a.detail(s, fallbackVideo)
                return@ListingPairRenderer
            }
            val list = pair[0] as Cms.Listing?
            updateComposeVideos?.invoke(
                com.poixtig.kino.compose.ComposeCatalogVideosState(
                    title = title ?: "",
                    subtitle = "${s.name} · 第 $page 页",
                    page = page,
                    pageCount = list?.pageCount ?: 0,
                    loading = false,
                    videos = list?.videos ?: emptyList(),
                ),
            )
        }

        val cached = LISTING_CACHE[cacheKey]
        if (cached != null &&
            cached.listing.videos != null &&
            cached.listing.videos.isNotEmpty() &&
            SystemClock.elapsedRealtime() - cached.savedAtMs <= LISTING_CACHE_TTL_MS
        ) {
            renderListingPair.render(arrayOf<Any?>(cached.listing, null))
            return
        }

        a.load(
            "正在读取影片…",
            {
                val selected = a.engine(s)
                var listing: Cms.Listing? = null
                var categoryErr: Exception? = null
                try {
                    listing =
                        Cms.listing(
                            if (search != null) {
                                selected.search(search, page)
                            } else {
                                selected.category(cat, page)
                            },
                        )
                } catch (err: Exception) {
                    if (search != null || page != 1 || cat.isNullOrBlank()) {
                        throw err
                    }
                    categoryErr = err
                }
                if (search == null &&
                    page == 1 &&
                    (listing == null || listing.videos.isEmpty()) &&
                    !cat.isNullOrBlank()
                ) {
                    val detailFallback = probeEmptyFolderDetail(selected, cat, title)
                    if (detailFallback != null) {
                        return@load arrayOf<Any?>(listing, detailFallback)
                    }
                }
                if (categoryErr != null) throw categoryErr
                if (listing != null && listing.videos != null && listing.videos.isNotEmpty()) {
                    LISTING_CACHE[cacheKey] =
                        CachedListing(listing, SystemClock.elapsedRealtime())
                }
                arrayOf<Any?>(listing, null)
            },
        ) { pair -> renderListingPair.render(pair) }
    }

    @JvmStatic
    fun historyLabel(e: WatchHistory.Entry?): String {
        return KinoCatalogScreenPolicySupport.formatHistoryLabel(e)
    }

    @JvmStatic
    fun collectAlternativeHistorySites(a: MainActivity?, failedSiteKey: String?): List<Cms.Site> {
        if (a?.config?.sites == null) {
            return emptyList()
        }
        val selectedKey = a.prefs.getString(Prefs.SELECTED_SITE, "")
        val pool =
            TvDetailHost.cardSearchSites(
                a,
                TvDetailHost.collectUserSearchableSites(a),
                selectedKey,
            )
        return TvDetailHost.selectPreSearchSources(pool, selectedKey, failedSiteKey, pool.size)
    }

    @JvmStatic
    fun hasAlternativeHistorySources(a: MainActivity?, failedSiteKey: String?): Boolean {
        return collectAlternativeHistorySites(a, failedSiteKey).isNotEmpty()
    }

    @JvmStatic
    fun resumeHistory(a: MainActivity?, e: WatchHistory.Entry?) {
        if (a == null || e == null) return
        if (a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null &&
            !a.privateMode
        ) {
            val msState = a.multiSourceStore.readState()
            if (msState.initialized) {
                val lib = ConfigLibrary(a.configStore.directory)
                val res = a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib)
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED &&
                    res.activeSite != null &&
                    a.available(res.activeSite)
                ) {
                    openHistoryOnSite(a, e, res.activeSite)
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION &&
                    res.subscription != null
                ) {
                    val sub = res.subscription
                    val targetStableKey = res.stableSiteKey
                    AppDialog.Builder(a)
                        .setTitle("「${SourceDisplayName.format(a, sub.name)}」当前已停用")
                        .setMessage(
                            "这条观看历史来自已停用的订阅源「${SourceDisplayName.format(a, sub.name)}」。可直接重新启用来源并继续播放，或从其他已启用片源查找。",
                        )
                        .setPositiveButton("启用来源") { _, _ ->
                            try {
                                a.multiSourceStore.setSubscriptionEnabled(sub.id, true)
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(
                                    built,
                                    false,
                                    0,
                                    0,
                                    "已重新启用「${SourceDisplayName.format(a, sub.name)}」",
                                )
                                val target = findSiteByKey(a.config, targetStableKey)
                                if (target != null && a.available(target)) {
                                    openHistoryOnSite(a, e, target)
                                }
                            } catch (err: Exception) {
                                a.notice("启用来源失败：${a.message(err)}")
                            }
                        }
                        .setNeutralButton("选择其他来源") { _, _ ->
                            if (!e.title.isNullOrBlank()) {
                                a.openSearch(e.title)
                            }
                        }
                        .setNegativeButton("保留记录", null)
                        .show()
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE &&
                    res.subscription != null
                ) {
                    val sub = res.subscription
                    val rawKey = res.rawSiteKey
                    val targetStableKey = res.stableSiteKey
                    AppDialog.Builder(a)
                        .setTitle("线路「${SourceDisplayName.format(a, res.siteName)}」已停用")
                        .setMessage("该历史记录对应的线路已单独停用。可重新启用该线路并继续观看，或从其他来源搜索。")
                        .setPositiveButton("启用线路") { _, _ ->
                            try {
                                a.multiSourceStore.setSiteDisabled(sub.id, rawKey, false)
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(
                                    built,
                                    false,
                                    0,
                                    0,
                                    "已重新启用线路「${SourceDisplayName.format(a, res.siteName)}」",
                                )
                                val target = findSiteByKey(a.config, targetStableKey)
                                if (target != null && a.available(target)) {
                                    openHistoryOnSite(a, e, target)
                                }
                            } catch (err: Exception) {
                                a.notice("启用线路失败：${a.message(err)}")
                            }
                        }
                        .setNeutralButton("选择其他来源") { _, _ ->
                            if (!e.title.isNullOrBlank()) {
                                a.openSearch(e.title)
                            }
                        }
                        .setNegativeButton("保留记录", null)
                        .show()
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS &&
                    !res.candidates.isEmpty()
                ) {
                    val labels =
                        Array<String?>(res.candidates.size) { i ->
                            val c = res.candidates[i]
                            c.subscription.name +
                                " · " +
                                c.siteName +
                                if (c.subscription.enabled) "" else "（已停用）"
                        }
                    AppDialog.Builder(a)
                        .setTitle("选择该历史记录的来源")
                        .setMessage("多个订阅存在同名片源，为避免串源，请选择具体来源打开：")
                        .setItems(labels) { _, idx ->
                            val pick = res.candidates[idx]
                            try {
                                if (!pick.subscription.enabled) {
                                    a.multiSourceStore.setSubscriptionEnabled(pick.subscription.id, true)
                                }
                                if (pick.siteDisabled) {
                                    a.multiSourceStore.setSiteDisabled(
                                        pick.subscription.id,
                                        pick.rawSiteKey,
                                        false,
                                    )
                                }
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(built, false, 0, 0, "")
                                val target = findSiteByKey(a.config, pick.stableSiteKey)
                                if (target != null && a.available(target)) {
                                    openHistoryOnSite(a, e, target)
                                }
                            } catch (err: Exception) {
                                a.notice("打开来源失败：${a.message(err)}")
                            }
                        }
                        .setNegativeButton("保留记录", null)
                        .show()
                    return
                }
            }
        }
        if (a.config == null) {
            val origin = a.prefs?.getString(Prefs.ORIGIN, "")
            if (!origin.isNullOrBlank()) {
                a.toast("正在加载片源配置，请稍后再点击继续观看")
            } else {
                a.notice("当前尚未导入片源配置，导入片源后即可继续观看该历史记录。")
            }
            return
        }
        val site = findSiteByKey(a.config, e.site)
        if (site == null || !a.available(site)) {
            if (!e.title.isNullOrBlank() && hasAlternativeHistorySources(a, e.site)) {
                resumeHistoryFromAlternativeSources(a, e, e.site, "原片源不在当前订阅中", false)
                return
            }
            if (!e.title.isNullOrBlank()) {
                AppDialog.Builder(a)
                    .setTitle("原片源不在当前订阅中")
                    .setMessage("这条观看记录来自其他设备或旧订阅源，是否在当前片库中全网搜索「${e.title}」？")
                    .setPositiveButton("全网搜索") { _, _ -> a.openSearch(e.title) }
                    .setNegativeButton("保留记录", null)
                    .show()
                return
            }
            a.notice("这条记录的来源已不可用，记录仍保留在本机。")
            return
        }
        openHistoryOnSite(a, e, site)
    }

    private fun resolvePreferredHistorySite(a: MainActivity?, e: WatchHistory.Entry?): Cms.Site? {
        if (a == null || e == null || a.config == null) return null
        if (a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null &&
            !a.privateMode
        ) {
            try {
                val msState = a.multiSourceStore.readState()
                if (msState.initialized) {
                    val lib = ConfigLibrary(a.configStore.directory)
                    val res = a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib)
                    if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED &&
                        res.activeSite != null &&
                        a.available(res.activeSite)
                    ) {
                        return res.activeSite
                    }
                    if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION ||
                        res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE ||
                        res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS
                    ) {
                        return null
                    }
                }
            } catch (_: Throwable) {
            }
        }
        val direct = findSiteByKey(a.config, e.site)
        return if (direct != null && a.available(direct)) direct else null
    }

    @JvmStatic
    fun prefetchHistoryEntry(a: MainActivity?, e: WatchHistory.Entry?) {
        if (a == null || e == null || a.privateMode || "live" == e.site) return
        val site = resolvePreferredHistorySite(a, e) ?: return
        val rawId = e.id?.trim() ?: ""
        val shareUrl = e.shareUrl
        val id =
            if ((rawId.isEmpty() || rawId == "0" || rawId == "1") && !shareUrl.isNullOrBlank()) {
                shareUrl.trim()
            } else {
                e.id
            }
        val trimmedId = id?.trim() ?: ""
        if (trimmedId.isEmpty() || trimmedId == "0" || trimmedId == "1") return
        val v = Cms.Video()
        v.id = id ?: ""
        v.title = e.title ?: ""
        v.poster = e.poster ?: ""
        SourceController.prefetchDetail(a, site, v)
    }

    private fun findSiteByKey(cfg: Cms.Config?, key: String?): Cms.Site? {
        if (cfg == null || key == null) return null
        for (s in cfg.sites) {
            if (s != null && key == s.key) return s
        }
        return null
    }

    private fun openHistoryOnSite(a: MainActivity, e: WatchHistory.Entry, selected: Cms.Site) {
        val forwarded = WatchHistory.cloneEntry(e)
        if (forwarded != null && !selected.key.isNullOrEmpty()) {
            if (selected.key != e.site && !e.id.isNullOrEmpty()) {
                a.pendingHistoryMigration =
                    WatchHistory.PendingMigration(e.key(), selected.key, e.id)
            }
            forwarded.site = selected.key
        }
        a.historyFallbackBookmark = forwarded
        a.historyFallbackInFlight = false
        val listing = Cms.Video()
        val rawId = e.id?.trim() ?: ""
        val shareUrl = e.shareUrl
        listing.id = (
            if ((rawId.isEmpty() || rawId == "0" || rawId == "1") && !shareUrl.isNullOrBlank()) {
                shareUrl.trim()
            } else {
                e.id
            }) ?: ""
        listing.title = e.title ?: ""
        listing.poster = e.poster ?: ""
        val cached = TvDetailHost.peekCachedDetail(a, selected, listing.id)
        if (cached != null) {
            a.open(MainActivity.Screen { a.detail(selected, listing, cached) }, true)
        } else {
            a.open(MainActivity.Screen { a.detail(selected, listing) }, true)
        }
    }

    private fun interface HistoryDetailResult {
        fun accept(detail: Cms.Video?)
    }

    private class AltHistoryHit(
        val site: Cms.Site,
        val video: Cms.Video,
        val score: Int,
    )

    @JvmStatic
    fun resumeHistoryFromAlternativeSources(
        a: MainActivity?,
        rawBookmark: WatchHistory.Entry?,
        failedSiteKey: String?,
        reason: String?,
        replaceCurrentScreen: Boolean,
    ) {
        if (a == null || rawBookmark == null || a.isFinishing || a.isDestroyed) return
        val bookmark = WatchHistory.cloneEntry(rawBookmark) ?: return
        val title = bookmark.title?.trim() ?: ""
        if (title.isEmpty()) {
            a.historyFallbackInFlight = false
            a.notice("该观看记录缺少片名，无法自动匹配其他片源。")
            return
        }
        val work = Cms.Video()
        work.title = title
        val candidates = collectAlternativeHistorySites(a, failedSiteKey)
        if (candidates.isEmpty()) {
            a.historyFallbackInFlight = false
            AppDialog.Builder(a)
                .setTitle("原片源暂不可用")
                .setMessage("$reason，当前没有其他可用片源可自动切换，是否前往全网搜索「$title」？")
                .setPositiveButton("全网搜索") { _, _ -> a.openSearch(title) }
                .setNegativeButton("保留记录", null)
                .show()
            return
        }

        a.historyFallbackInFlight = true
        val ctx = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        val ticket = a.generation
        val cancelled = AtomicBoolean(false)
        val resolvedOk = AtomicBoolean(false)
        val coordRef = arrayOfNulls<SearchCoordinator>(1)

        val statusState =
            androidx.compose.runtime.mutableStateOf(
                "$reason，正在从其他 ${candidates.size} 个片源自动匹配《$title》…",
            )
        val cancelFallback: () -> Unit = {
            cancelled.set(true)
            a.historyFallbackInFlight = false
            coordRef[0]?.close()
        }
        val progressDialog =
            com.poixtig.kino.compose.KinoComposeUtilityModals.showSourceCheckProgress(
                a = a,
                title = "自动切换可用片源",
                subtitle = "",
                progressState = statusState,
                buttonLabel = "取消",
                onStopAndView = cancelFallback,
                onDismiss = cancelFallback,
            )

        val hits = ArrayList<AltHistoryHit>()
        val finishedCount = intArrayOf(0)
        val detailChecking = booleanArrayOf(false)
        val tryNextHitRef = arrayOfNulls<Runnable>(1)

        val handleAllExhausted = Runnable {
            if (cancelled.get() || resolvedOk.get() || a.isFinishing || a.isDestroyed) return@Runnable
            a.historyFallbackInFlight = false
            coordRef[0]?.close()
            TvDialogFocusCoordinator.safeDismiss(progressDialog)
            AppDialog.Builder(a)
                .setTitle("未找到可直接续播的备用源")
                .setMessage("已尝试当前订阅中的其他片源，暂未匹配到《$title》的可播剧集。是否打开全网搜索手动挑选？")
                .setPositiveButton("全网搜索") { _, _ -> a.openSearch(title) }
                .setNegativeButton("保留记录", null)
                .show()
        }

        tryNextHitRef[0] = Runnable {
            if (cancelled.get() ||
                resolvedOk.get() ||
                detailChecking[0] ||
                a.isFinishing || a.isDestroyed ||
                !ctx.matches(a.config, a.privateMode, a.engineEpoch)
            ) {
                return@Runnable
            }
            if (hits.isEmpty()) {
                if (finishedCount[0] >= candidates.size) handleAllExhausted.run()
                return@Runnable
            }
            detailChecking[0] = true
            val hit = hits.removeAt(0)
            statusState.value =
                "已匹配到「${SourceDisplayName.format(a, hit.site.name)}」，正在拉取剧集并恢复上次进度…"
            val verifyDetail = HistoryDetailResult { detail ->
                detailChecking[0] = false
                if (cancelled.get() || resolvedOk.get() || a.isFinishing || a.isDestroyed) return@HistoryDetailResult
                if (ticket != a.generation || !ctx.matches(a.config, a.privateMode, a.engineEpoch)) {
                    TvDialogFocusCoordinator.safeDismiss(progressDialog)
                    return@HistoryDetailResult
                }
                val sameWork =
                    TvDetailHost.detailMatchesListing(hit.video, detail) &&
                        TvDetailHost.sameEdition(work, detail)
                val readyVideo = if (sameWork) detail else null
                val matched =
                    if (sameWork) {
                        HistoryResumeMatcher.matchAlternativeEpisode(detail, bookmark)
                    } else {
                        null
                    }
                if (readyVideo != null && matched != null) {
                    if (readyVideo.poster.isNullOrEmpty()) {
                        readyVideo.poster =
                            (if (hit.video.poster.isNullOrEmpty()) bookmark.poster else hit.video.poster) ?: ""
                    }
                    resolvedOk.set(true)
                    coordRef[0]?.close()
                    TvDialogFocusCoordinator.safeDismiss(progressDialog)
                    val resumePos = bookmark.resume()
                    val oldKey = bookmark.key()
                    val migration =
                        WatchHistory.PendingMigration(oldKey, hit.site.key, readyVideo.id)
                    a.pendingHistoryMigration =
                        if (migration.matchesTarget(hit.site.key, readyVideo.id)) {
                            migration
                        } else {
                            null
                        }
                    a.historyFallbackBookmark = null
                    a.resumeAt = resumePos
                    if (replaceCurrentScreen && a.current != null && a.current?.player != true) {
                        a.open(
                            MainActivity.Screen { a.detail(hit.site, readyVideo, readyVideo) },
                            false,
                        )
                    } else if (a.current?.player != true) {
                        a.open(
                            MainActivity.Screen { a.detail(hit.site, readyVideo, readyVideo) },
                            true,
                        )
                    }
                    val epName = matched.episode.name?.trim() ?: ""
                    val epHint = if (epName.isNotEmpty()) " · $epName" else ""
                    val posHint =
                        if (resumePos > 0) "（续播 ${PlaybackController.formatTime(resumePos)}）" else ""
                    a.toast("原源已失效，已自动切换至「${hit.site.name}」$epHint$posHint")
                    a.resolvePlayer(hit.site, readyVideo, matched.line, matched.episode)
                } else {
                    tryNextHitRef[0]?.let { next -> a.ui.post(next) }
                }
            }
            if (HistoryResumeMatcher.matchAlternativeEpisode(hit.video, bookmark) != null) {
                verifyDetail.accept(hit.video)
            } else {
                a.loadDetail(
                    hit.site,
                    hit.video.id,
                    { detail -> verifyDetail.accept(detail) },
                    { verifyDetail.accept(null) },
                )
            }
        }

        val maxConc = Math.max(2, Math.min(4, a.prefs.getInt(Prefs.SEARCH_THREADS, 8)))
        SearchCoordinator.configureThreads(a.prefs.getInt(Prefs.SEARCH_THREADS, 8))
        val requestMs = TvDetailHost.cardSearchRequestMs(a, candidates.size)
        val coordinator =
            SearchCoordinator(
                { site, q -> TvDetailHost.searchCardMatches(a, ctx, site, work, q) },
                { site, videos, _ ->
                    a.ui.post {
                        if (cancelled.get() || resolvedOk.get() || a.isFinishing || a.isDestroyed) return@post
                        if (ticket != a.generation ||
                            !ctx.matches(a.config, a.privateMode, a.engineEpoch)
                        ) {
                            TvDialogFocusCoordinator.safeDismiss(progressDialog)
                            return@post
                        }
                        finishedCount[0]++
                        for (candidate in videos) {
                            hits.add(
                                AltHistoryHit(
                                    site,
                                    candidate,
                                    HistoryResumeMatcher.scoreTitleMatch(bookmark, candidate),
                                ),
                            )
                        }
                        hits.sortWith { x, y -> Integer.compare(y.score, x.score) }
                        if (!detailChecking[0]) {
                            statusState.value =
                                KinoCatalogScreenPolicySupport.formatAlternativeSearchStatus(
                                    title,
                                    finishedCount[0],
                                    candidates.size,
                                )
                            tryNextHitRef[0]?.run()
                        }
                    }
                },
                requestMs,
                SearchCoordinator.computeSessionTimeoutMs(candidates.size, requestMs, maxConc),
                8,
                maxConc,
            )
        coordRef[0] = coordinator
        coordinator.start(candidates, title)
    }

    @JvmStatic
    fun playBookmark(
        a: MainActivity,
        site: Cms.Site,
        video: Cms.Video,
        bookmark: WatchHistory.Entry,
    ) {
        val matched = HistoryResumeMatcher.matchEpisode(video, bookmark)
        if (matched == null) {
            a.notice("上次的线路或集数已变更，请在下方重新选集。")
            return
        }
        val forwarded = WatchHistory.cloneEntry(bookmark)
        if (forwarded != null && !site.key.isNullOrEmpty()) {
            if (KinoCatalogScreenPolicySupport.shouldCreateHistoryMigration(
                    bookmark,
                    site.key,
                    a.pendingHistoryMigration != null,
                )
            ) {
                a.pendingHistoryMigration =
                    WatchHistory.PendingMigration(bookmark.key(), site.key, bookmark.id)
            }
            forwarded.site = site.key
        }
        a.historyFallbackBookmark = forwarded
        a.historyFallbackInFlight = false
        a.resumeAt = bookmark.resume()
        a.resolvePlayer(site, video, matched.line, matched.episode)
    }

    @JvmStatic
    fun invalidateTvHistoryHost(a: MainActivity?) {
        TvHistoryPage.invalidateTvHistoryHost(a)
    }

    @JvmStatic
    fun prewarmTvHistoryThemeAsync(a: MainActivity?) {
        TvHistoryPage.prewarmTvHistoryThemeAsync(a)
    }

    @JvmStatic
    fun prewarmTvHistoryOnIdle(a: MainActivity?) {
        TvHistoryPage.prewarmTvHistoryOnIdle(a)
    }

    @JvmStatic
    fun historyPage(a: MainActivity?) {
        if (a == null) return
        TvHistoryPage.historyPage(a)
    }

    @JvmStatic
    fun historyEntriesFingerprint(entries: List<WatchHistory.Entry>?): String {
        return TvHistoryPage.historyEntriesFingerprint(entries)
    }
}
