// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import com.poixtig.kino.live.KinoLiveControllerPolicySupport

import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.emby.EmbyAccounts
import com.poixtig.kino.emby.EmbyLibrary
import com.poixtig.kino.media.KinoEpgRuntime
import com.poixtig.kino.media.KinoHlsPrefetcher
import com.poixtig.kino.media.KinoLiveChannelRace
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Collections
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Live TV source/group/channel browsing, HD multi-source aggregation, udpxy multicast rewrite,
 * Emby Live TV, XMLTV EPG/Catchup, numeric keypad overlay, and remote key bindings.
 */
internal object LiveController {
    private const val CATALOG_CACHE_TTL_MS = 15L * 60L * 1000L
    private val CATALOG_CACHE = object : LinkedHashMap<String, CachedCatalog>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedCatalog>?): Boolean =
            size > 3
    }

    private class CachedCatalog(
        val catalog: LiveCatalog.Catalog,
        val guide: LiveEpgService.Guide?,
        val loadedAtMs: Long
    )

    @JvmStatic
    fun clearCatalogCache() {
        synchronized(CATALOG_CACHE) {
            CATALOG_CACHE.clear()
        }
    }

    @JvmStatic
    fun trimMemory(level: Int) {
        val severe =
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (severe) {
            clearCatalogCache()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        ) {
            synchronized(CATALOG_CACHE) {
                while (CATALOG_CACHE.size > 1) {
                    val it = CATALOG_CACHE.entries.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
                // Drop strong Guide references held by cached catalogs so LiveEpgService trim frees EPG heap.
                val entries = ArrayList(CATALOG_CACHE.entries)
                for (entry in entries) {
                    val v = entry.value
                    if (v.guide != null) {
                        CATALOG_CACHE[entry.key] = CachedCatalog(v.catalog, null, v.loadedAtMs)
                    }
                }
            }
        }
    }

    private fun catalogCacheKey(a: MainActivity?, source: LiveCatalog.Source?): String {
        val url = source?.selectionKey().orEmpty()
        val udpxy = a?.prefs?.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        val preferHq = a?.prefs?.getBoolean(Prefs.LIVE_HIGH_QUALITY, true) ?: true
        val epg = a?.prefs?.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        val epoch = a?.engineEpoch ?: 0
        return KinoLiveControllerPolicySupport.catalogCacheKey(epoch, url, udpxy, preferHq, epg)
    }

    @JvmStatic
    fun peekCachedCatalog(a: MainActivity?, source: LiveCatalog.Source?): LiveCatalog.Catalog? {
        if (source == null) return null
        val key = catalogCacheKey(a, source)
        synchronized(CATALOG_CACHE) {
            val entry = CATALOG_CACHE[key]
            if (entry != null && System.currentTimeMillis() - entry.loadedAtMs <= CATALOG_CACHE_TTL_MS) {
                return entry.catalog
            }
        }
        return null
    }

    @JvmStatic
    fun peekCachedGuide(a: MainActivity?, source: LiveCatalog.Source?): LiveEpgService.Guide? {
        if (source == null) return null
        val key = catalogCacheKey(a, source)
        synchronized(CATALOG_CACHE) {
            val entry = CATALOG_CACHE[key]
            if (entry != null && System.currentTimeMillis() - entry.loadedAtMs <= CATALOG_CACHE_TTL_MS) {
                return entry.guide
            }
        }
        return null
    }

    @JvmStatic
    fun invalidateFeedCache() {
        synchronized(CATALOG_CACHE) {
            CATALOG_CACHE.clear()
        }
    }

    @JvmStatic
    fun liveFeedId(source: LiveCatalog.Source?): String =
        if (source == null) "" else KinoLiveControllerPolicySupport.liveFeedId(source)

    @JvmStatic
    fun rawSourcesFor(a: MainActivity?): List<LiveCatalog.Source> {
        if (a == null) return Collections.emptyList()
        val raw = a.config?.raw.orEmpty()
        val origin = a.config?.origin?.takeIf { it.isNotEmpty() } ?: a.configOrigin
        val customJson = a.prefs?.getString(Prefs.LIVE_SOURCES_JSON, "").orEmpty()
        val customUrl = a.prefs?.getString(Prefs.LIVE_URL, "").orEmpty()
        val customName = a.prefs?.getString(Prefs.LIVE_NAME, "自定义直播源").orEmpty()
        val out = ArrayList(LiveCatalog.sourcesFor(raw, origin, customJson, customUrl, customName))
        val prefs = a.prefs
        if (prefs != null && prefs.contains(Prefs.TV_DISABLED_LIVE_FEEDS)) {
            val disabled = prefs.getStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, emptySet()).orEmpty()
            val it = out.iterator()
            while (it.hasNext()) {
                if (disabled.contains(liveFeedId(it.next()))) it.remove()
            }
        }
        val sites = a.config?.sites
        if (sites != null) {
            val seenEmby = HashSet<String>()
            var insertPos = 0
            for (site in sites) {
                if (site?.api == null || !site.api.startsWith(EmbyLibrary.PREFIX)) continue
                val acct = site.api.substring(EmbyLibrary.PREFIX.length).trim()
                if (acct.isEmpty() || !seenEmby.add(acct)) continue
                val embyLive = LiveCatalog.Source()
                val baseName = site.name?.trim().orEmpty().ifEmpty { "Emby" }
                embyLive.name = "$baseName · 直播"
                embyLive.url = EmbyLibrary.LIVE_CATALOG_PREFIX + acct
                embyLive.origin = embyLive.url
                embyLive.owner = "Emby"
                out.add(insertPos++, embyLive)
            }
        }
        return out
    }

    @JvmStatic
    fun sourcesFor(a: MainActivity): List<LiveCatalog.Source> {
        val base = rawSourcesFor(a)
        if (base.size <= 1 || a.prefs == null || !a.prefs.getBoolean(Prefs.LIVE_MERGE_SOURCES, true)) {
            return base
        }
        val out = ArrayList<LiveCatalog.Source>(base.size + 1)
        val merged = LiveCatalog.Source()
        merged.owner = "全部订阅"
        merged.name = LiveQualityPolicy.MERGED_SOURCE_NAME
        merged.url = LiveQualityPolicy.MERGED_SOURCE_URL
        merged.origin = LiveQualityPolicy.MERGED_SOURCE_URL
        out.add(merged)
        out.addAll(base)
        return out
    }

    @JvmStatic
    fun streamLabelsFor(a: MainActivity?, channel: LiveCatalog.Channel?): Array<String> {
        val udpxy = a?.prefs?.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        val metricsRaw = a?.prefs?.getString(Prefs.LIVE_STREAM_METRICS, "").orEmpty()
        return KinoLiveControllerPolicySupport.streamLabelsFor(udpxy, metricsRaw, channel)
    }

    @JvmStatic
    fun liveSources(a: MainActivity) {
        if (a.isTvDevice()) {
            TvLiveScreen(a).show()
            return
        }
        a.renderPage("直播", "LIVE TV")
        val actions = a.row()
        a.addButton(actions, a.button("＋ 导入直播源 (M3U / TXT / JSON)", "live-import") {
            SourceController.showLiveImportDialog(a)
        })
        a.body?.let { bodyView ->
            bodyView.addView(actions)
            a.gap(bodyView, 10)
        }
        try {
            val sources = sourcesFor(a)
            if (sources.isEmpty()) {
                a.paragraph("当前没有直播频道列表。可点击上方「＋ 导入直播源」导入 M3U、TXT 或 JSON 直播源。")
                return
            }
            val cols = 3
            var row: LinearLayout? = null
            for (i in sources.indices) {
                if (i % cols == 0) {
                    row = a.row()
                    val rlp = LinearLayout.LayoutParams(-1, -2)
                    rlp.bottomMargin = a.dp(10f)
                    a.body?.addView(row, rlp)
                }
                val source = sources[i]
                val btn = a.button(source.name, "live-source:${source.name}") {
                    a.open(MainActivity.Screen { liveGroups(a, source) }, true)
                }
                val blp = LinearLayout.LayoutParams(0, -2, 1f)
                if (i % cols != cols - 1) blp.rightMargin = a.dp(10f)
                row?.addView(btn, blp)
            }
        } catch (e: Exception) {
            AppLog.w("LiveController", "parse live sources failed", e)
            a.paragraph("无法读取直播配置。")
        }
    }

    @JvmStatic
    fun liveGroups(a: MainActivity, source: LiveCatalog.Source) {
        a.renderPage(source.name, "LIVE CHANNELS")
        a.load("读取频道分组…", { loadCatalog(a, source) }) { catalog ->
            a.liveSession = LivePreferences.openSession(a, source, catalog)
            a.paragraph("${catalog.channelCount()} 个频道 · 选择分组")
            val cols = 4
            var row: LinearLayout? = null
            for (i in catalog.groups.indices) {
                if (i % cols == 0) {
                    row = a.row()
                    val rlp = LinearLayout.LayoutParams(-1, -2)
                    rlp.bottomMargin = a.dp(10f)
                    a.body?.addView(row, rlp)
                }
                val group = catalog.groups[i]
                val btn = a.button("${group.name}  ·  ${group.channels.size}", "group:${group.name}") {
                    a.open(MainActivity.Screen { liveChannels(a, source, group, 0) }, true)
                }
                val blp = LinearLayout.LayoutParams(0, -2, 1f)
                if (i % cols != cols - 1) blp.rightMargin = a.dp(10f)
                row?.addView(btn, blp)
            }
        }
    }

    @Throws(Exception::class)
    private fun loadSingleCatalog(a: MainActivity, source: LiveCatalog.Source): LiveCatalog.Catalog {
        if (source.url != null && source.url.startsWith(EmbyLibrary.LIVE_CATALOG_PREFIX)) {
            return loadEmbyLiveCatalog(a, source.url)
        }
        val effective = source.copy()
        if (effective.plugin != null || effective.isLocalProxy()) {
            if (!a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)) {
                throw IOException("请先启用来源扩展")
            }
            a.ensureProxy(a.config)
            if (effective.plugin == null) effective.url = LocalProxy.rewrite(effective.url)
        }
        return LiveCatalog.load(effective) { site, url -> a.engine(site).liveContent(url) }
    }

    @Throws(Exception::class)
    private fun loadEmbyLiveCatalog(a: MainActivity, catalogUrl: String): LiveCatalog.Catalog {
        val acct = EmbyLibrary.parseLiveAccount(catalogUrl)
        if (acct.isEmpty()) throw IOException("Emby 直播账户标识无效")
        val lib = EmbyAccounts.open(a, EmbyLibrary.PREFIX + acct)
        val rows = lib.liveChannels()
        if (rows.length() == 0) throw IOException("该 Emby 服务器未配置电视直播频道")
        val cat = LiveCatalog.Catalog()
        cat.origin = catalogUrl
        val groupMap = LinkedHashMap<String, LiveCatalog.Group>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val ch = LiveCatalog.Channel()
            ch.id = row.optString("id", "")
            ch.name = row.optString("name", "频道 ${i + 1}")
            ch.logo = row.optString("logo", "")
            val epg = row.optString("epg", "").trim()
            if (epg.isNotEmpty()) ch.options["epg"] = epg
            val num = row.optString("number", "").trim()
            if (num.isNotEmpty()) ch.options["number"] = num
            val s = LiveCatalog.Stream()
            s.url = row.optString("url", "")
            s.label = "Emby直连"
            if (s.url.isEmpty()) continue
            ch.streams.add(s)
            val rawGroup = row.optString("group", "").trim()
            val canon = LiveQualityPolicy.canonicalChannelName(ch.name)
            val grpName = LiveQualityPolicy.standardGroupForChannel(canon, rawGroup.ifEmpty { "Emby 直播" })
            val grp = groupMap.getOrPut(grpName) { LiveCatalog.Group().also { it.name = grpName } }
            grp.channels.add(ch)
        }
        cat.groups.addAll(groupMap.values)
        if (cat.channelCount() == 0) throw IOException("未能读取到有效的 Emby 直播频道")
        return cat
    }

    @JvmStatic
    @Throws(Exception::class)
    fun loadCatalog(a: MainActivity, source: LiveCatalog.Source): LiveCatalog.Catalog =
        loadCatalog(a, source, false)

    @JvmStatic
    @Throws(Exception::class)
    fun loadCatalog(
        a: MainActivity,
        source: LiveCatalog.Source,
        forceRefresh: Boolean
    ): LiveCatalog.Catalog {
        if (!forceRefresh) {
            peekCachedCatalog(a, source)?.let { return it }
        }
        val udpxy = a.prefs?.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        val preferHq = a.prefs?.getBoolean(Prefs.LIVE_HIGH_QUALITY, true) ?: true
        val hasIpv6 = LiveQualityPolicy.hasGlobalIpv6Connectivity()
        val metrics = LiveQualityPolicy.parseMetrics(a.prefs?.getString(Prefs.LIVE_STREAM_METRICS, "").orEmpty())
        if (LiveQualityPolicy.MERGED_SOURCE_URL == source.url) {
            val all = rawSourcesFor(a)
            if (all.isEmpty()) throw IOException("没有已启用的直播源")
            val concurrency = min(all.size, 6)
            val budget = ((all.size + concurrency - 1L) / concurrency) * 8500L
            val batch = KinoLiveChannelRace.fetchAllBounded(all, concurrency, budget) { item ->
                val bounded = item.copy()
                bounded.timeoutMs = min(bounded.timeoutMs, 8000)
                loadSingleCatalog(a, bounded)
            }
            val loaded = ArrayList<LiveQualityPolicy.NamedCatalog>()
            for (entry in batch.succeeded) {
                val cat = entry.result
                val feed = entry.source
                if (cat != null && cat.channelCount() > 0) {
                    loaded.add(LiveQualityPolicy.NamedCatalog("${feed.owner} · ${feed.name}", cat))
                }
            }
            val firstFailure = batch.firstFailure?.let { IOException("读取直播源失败", it) }
            if (loaded.isEmpty()) {
                if (firstFailure != null) throw firstFailure
                throw IOException("未能从任何直播源读取到有效频道")
            }
            val merged = LiveQualityPolicy.mergeCatalogs(loaded, udpxy, hasIpv6, metrics, preferHq)
            val guide = enrichCatalogWithEpg(a, merged)
            synchronized(CATALOG_CACHE) {
                CATALOG_CACHE[catalogCacheKey(a, source)] = CachedCatalog(merged, guide, System.currentTimeMillis())
            }
            return merged
        }
        val single = loadSingleCatalog(a, source)
        LiveQualityPolicy.rankCatalogInPlace(single, udpxy, hasIpv6, metrics, preferHq)
        val guide = enrichCatalogWithEpg(a, single)
        synchronized(CATALOG_CACHE) {
            CATALOG_CACHE[catalogCacheKey(a, source)] = CachedCatalog(single, guide, System.currentTimeMillis())
        }
        return single
    }

    private fun enrichCatalogWithEpg(a: MainActivity, catalog: LiveCatalog.Catalog?): LiveEpgService.Guide? {
        if (catalog == null || catalog.channelCount() == 0) return null
        val userEpg = a.prefs?.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        val epgUrl = LiveEpgService.firstEpgUrl(catalog, userEpg)
        if (epgUrl.isEmpty()) return null
        return try {
            val guide = LiveEpgService.load(epgUrl)
            LiveEpgService.applyGuideToCatalog(catalog, guide, System.currentTimeMillis())
            a.liveSession?.takeIf { it.catalog === catalog }?.epgGuide = guide
            guide
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun ensureEpgGuideAsync(a: MainActivity?, session: LiveSession?, onLoaded: Runnable?) {
        if (a == null || session?.catalog == null || session.epgGuide != null) return
        val userEpg = a.prefs?.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        val epgUrl = LiveEpgService.firstEpgUrl(session.catalog, userEpg)
        if (epgUrl.isEmpty()) return
        val ticket = a.generation
        KinoEpgRuntime.launchEpgLoadCoalesced(epgUrl, {
            val guide = enrichCatalogWithEpg(a, session.catalog)
            if (guide == null || guide.isEmpty()) return@launchEpgLoadCoalesced null
            synchronized(CATALOG_CACHE) {
                session.source?.let { src ->
                    val cacheKey = catalogCacheKey(a, src)
                    val prev = CATALOG_CACHE[cacheKey]
                    if (prev != null && prev.catalog === session.catalog) {
                        CATALOG_CACHE[cacheKey] = CachedCatalog(prev.catalog, guide, prev.loadedAtMs)
                    }
                }
            }
            guide
        }) { guide ->
            if (a.isFinishing || a.isDestroyed || a.generation != ticket) return@launchEpgLoadCoalesced
            session.epgGuide = guide
            onLoaded?.run()
        }
    }

    @JvmStatic
    fun liveChannels(
        a: MainActivity,
        source: LiveCatalog.Source,
        group: LiveCatalog.Group,
        page: Int
    ) {
        a.renderPage(group.name, "LIVE CHANNELS")
        val pageSize = 40
        val start = page * pageSize
        val end = min(group.channels.size, start + pageSize)
        val cols = 4
        var row: LinearLayout? = null
        for (i in start until end) {
            val offset = i - start
            if (offset % cols == 0) {
                row = a.row()
                val rlp = LinearLayout.LayoutParams(-1, -2)
                rlp.bottomMargin = a.dp(10f)
                a.body?.addView(row, rlp)
            }
            val channel = group.channels[i]
            val epg = channel.options["epg"]
            var label = if (channel.streams.size > 1) "${channel.name}  ·  ${channel.streams.size}源" else channel.name
            if (!epg.isNullOrBlank()) {
                var shortEpg = epg.trim()
                if (shortEpg.length > 14) shortEpg = "${shortEpg.substring(0, 14)}…"
                label = "$label\n$shortEpg"
            }
            val btn = a.button(label, "channel:$i") {
                if (channel.streams.size == 1) {
                    playLive(a, source, channel, channel.streams[0])
                } else {
                    val names = streamLabelsFor(a, channel)
                    AppDialog.Builder(a)
                        .setTitle(channel.name)
                        .setItems(names) { _, n ->
                            playLive(a, source, channel, channel.streams[n])
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            val blp = LinearLayout.LayoutParams(0, -2, 1f)
            if (offset % cols != cols - 1) blp.rightMargin = a.dp(10f)
            row?.addView(btn, blp)
        }
        val pages = a.row()
        if (page > 0) {
            a.addButton(pages, a.button("上一页", "previous") {
                a.open(MainActivity.Screen { liveChannels(a, source, group, page - 1) }, true)
            })
        }
        if (end < group.channels.size) {
            a.addButton(pages, a.button("下一页", "next") {
                a.open(MainActivity.Screen { liveChannels(a, source, group, page + 1) }, true)
            })
        }
        a.body?.addView(pages)
    }

    private fun isPlayableLiveUrl(rawUrl: String?): Boolean =
        KinoLiveControllerPolicySupport.isPlayableLiveUrl(rawUrl)

    private fun isDirectExoLiveUrl(rawUrl: String?): Boolean =
        KinoLiveControllerPolicySupport.isDirectExoLiveUrl(rawUrl)

    private fun resolveLivePlayerType(
        source: LiveCatalog.Source?,
        channel: LiveCatalog.Channel?,
        stream: LiveCatalog.Stream?
    ): Int = KinoLiveControllerPolicySupport.resolveLivePlayerType(source, channel, stream)

    @JvmStatic
    fun playFromCatalog(
        a: MainActivity,
        source: LiveCatalog.Source,
        catalog: LiveCatalog.Catalog,
        channel: LiveCatalog.Channel,
        stream: LiveCatalog.Stream?,
        context: TvSearchContext
    ) {
        if (!context.matches(a.config, a.privateMode, a.engineEpoch)) {
            a.notice("来源已更改，请重新打开直播。")
            return
        }
        if (stream == null || !channel.streams.contains(stream)) {
            a.notice("所选线路不在当前频道中。")
            return
        }
        try {
            a.liveSession = LivePreferences.openSessionForChannel(a, source, catalog, channel)
        } catch (_: IllegalArgumentException) {
            a.notice("频道列表已失效，请返回后重试。")
            return
        }
        playLive(a, source, channel, stream)
    }

    @JvmStatic
    fun playLive(
        a: MainActivity,
        source: LiveCatalog.Source,
        channel: LiveCatalog.Channel,
        stream: LiveCatalog.Stream?
    ) {
        cancelLiveStep(a)
        KinoHlsPrefetcher.clear()
        val udpxy = a.prefs?.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        val preferHq = a.prefs?.getBoolean(Prefs.LIVE_HIGH_QUALITY, true) ?: true
        a.liveSession?.takeIf { it.source === source }?.let { session ->
            session.index = session.channels.indexOf(channel)
        }
        TvLiveScreen.rememberLiveChannel(source, a.liveSession, channel)
        if (a.config != null) {
            try {
                a.ensureProxy(a.config)
            } catch (_: Exception) {
            }
        }
        var chosen = stream
        if (channel.streams.isNotEmpty() && (chosen == null || !isDirectExoLiveUrl(chosen.url))) {
            chosen = channel.streams.firstOrNull { isDirectExoLiveUrl(it.url) }
                ?: channel.streams.firstOrNull { isPlayableLiveUrl(it.url) }
                ?: channel.streams[0]
        }
        val activeStream = chosen ?: return

        var effectiveUrl = LiveQualityPolicy.rewriteMulticastUrl(activeStream.url, udpxy)
        var resolvedStream = activeStream
        if (LiveQualityPolicy.isMulticastUrl(effectiveUrl)) {
            var fallback: LiveCatalog.Stream? = null
            if (channel.streams.indexOf(activeStream) == 0) {
                for (cand in channel.streams) {
                    val rw = LiveQualityPolicy.rewriteMulticastUrl(cand.url, udpxy)
                    if (rw.isNotEmpty() && !LiveQualityPolicy.isMulticastUrl(rw)) {
                        fallback = cand
                        effectiveUrl = rw
                        break
                    }
                }
            }
            if (fallback != null) {
                resolvedStream = fallback
            } else {
                a.toast("此频道为运营商组播源，请在设置或直播管理中配置路由器 udpxy 网关地址")
                return
            }
        }

        a.activeLine = null
        a.activeEpisode = null
        a.resumeAt = 0
        val resolvedUrl = if (LiveQualityPolicy.isEmbyLiveUrl(effectiveUrl)) {
            effectiveUrl
        } else {
            LocalProxy.rewrite(effectiveUrl).orEmpty()
        }
        val site = Cms.Site()
        site.key = "live"
        site.name = source.name
        site.api = resolvedUrl
        site.type = 1
        site.playUrl = ""
        site.headers.putAll(resolvedStream.headers)
        val video = Cms.Video()
        video.title = channel.name
        val ep = Cms.Episode()
        ep.name = resolvedStream.label?.trim().orEmpty().ifEmpty { "直播" }
        ep.url = resolvedUrl
        ep.headers.putAll(resolvedStream.headers)
        try {
            ep.media.put("live", true)
            ep.media.put("livePreferHighQuality", preferHq)
            val playerType = resolveLivePlayerType(source, channel, resolvedStream)
            if (playerType > 0) ep.media.put("playerType", playerType)
            val kodiMime = LiveQualityPolicy.mimeFromKodiProps(resolvedStream.options)
            if (kodiMime.isNotEmpty()) ep.media.put("mimeType", kodiMime)
            LiveQualityPolicy.buildDrmFromKodiProps(resolvedStream.options)?.let { ep.media.put("drm", it) }
            if (channel.streams.size > 1) {
                val displayLabels = streamLabelsFor(a, channel)
                val qualities = JSONArray()
                var activeQualityIdx = 0
                for (i in channel.streams.indices) {
                    val cand = channel.streams[i]
                    val candUrl = LiveQualityPolicy.rewriteMulticastUrl(cand.url, udpxy)
                    if (candUrl.isEmpty() ||
                        LiveQualityPolicy.isMulticastUrl(candUrl) ||
                        candUrl.startsWith("webview://", ignoreCase = true)
                    ) continue
                    if (!isDirectExoLiveUrl(candUrl)) continue
                    if (cand === resolvedStream) activeQualityIdx = qualities.length()
                    val qObj = JSONObject()
                    qObj.put("name", if (i < displayLabels.size) displayLabels[i] else "线路 ${i + 1}")
                    qObj.put(
                        "url",
                        if (LiveQualityPolicy.isEmbyLiveUrl(candUrl)) candUrl else LocalProxy.rewrite(candUrl)
                    )
                    if (cand.headers.isNotEmpty()) qObj.put("headers", JSONObject(cand.headers as Map<*, *>))
                    val cMime = LiveQualityPolicy.mimeFromKodiProps(cand.options)
                    if (cMime.isNotEmpty()) qObj.put("mimeType", cMime)
                    LiveQualityPolicy.buildDrmFromKodiProps(cand.options)?.let { qObj.put("drm", it) }
                    qualities.put(qObj)
                }
                if (qualities.length() > 1) {
                    ep.media.put("qualities", qualities)
                    ep.media.put("_qualityIdx", activeQualityIdx)
                }
            }
        } catch (_: Exception) {
        }
        if (resolvedUrl.startsWith("webview://", ignoreCase = true)) {
            ep.url = resolvedUrl.substring(10).trim()
            site.api = ep.url
            PlaybackController.resolveWebPage(a, site, video, ep, "")
            return
        }
        if (LiveQualityPolicy.isEmbyLiveUrl(resolvedUrl)) {
            playEmbyLiveAsync(a, site, video, ep, resolvedUrl)
            return
        }
        openLivePlayerScreen(a, site, video, ep)
    }

    private fun openLivePlayerScreen(a: MainActivity, site: Cms.Site, video: Cms.Video, ep: Cms.Episode) {
        if (a.current?.player == true) {
            if (!Cms.isMedia(ep.url)) {
                PlaybackController.openPlayer(a, site, video, ep)
                return
            }
            val next = MainActivity.Screen { PlaybackController.playerPage(a, site, video, ep) }
            next.player = true
            a.current = next
            next.render?.run()
        } else {
            a.openPlayer(site, video, ep)
        }
    }

    @JvmStatic
    fun playEmbyLiveAsync(
        a: MainActivity,
        site: Cms.Site,
        video: Cms.Video,
        ep: Cms.Episode,
        embyLiveUrl: String
    ) {
        val acct = EmbyLibrary.parseLiveAccount(embyLiveUrl)
        if (acct.isEmpty()) {
            a.toast("Emby 直播频道账户无效")
            return
        }
        val ticket = a.generation
        val resolveSerial = ++a.playbackResolveSerial
        if (a.playStatus != null && a.current?.player == true) {
            a.playStatus?.text = "正在打开 Emby 直播流…"
        } else {
            a.toast("正在打开 Emby 直播流…")
        }
        a.worker.execute {
            try {
                val lib = EmbyAccounts.open(a, EmbyLibrary.PREFIX + acct)
                val resolved = lib.resolveLiveChannel(embyLiveUrl, false)
                val streamUrl = resolved.optString("url", "").trim()
                if (streamUrl.isEmpty()) throw IOException("Emby 未返回直播流地址")
                val embySession = resolved.optJSONObject("embySession")
                val headerObj = resolved.optJSONObject("header")
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation || resolveSerial != a.playbackResolveSerial) {
                        if (embySession != null) {
                            try {
                                lib.track(embySession).stop(0)
                            } catch (_: Exception) {
                            }
                        }
                        return@post
                    }
                    site.api = EmbyLibrary.PREFIX + acct
                    ep.url = streamUrl
                    ep.headers.clear()
                    if (headerObj != null) {
                        val keys = headerObj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val valStr = headerObj.optString(k, "")
                            if (valStr.isNotEmpty()) ep.headers[k] = valStr
                        }
                    }
                    site.headers.clear()
                    site.headers.putAll(ep.headers)
                    try {
                        if (embySession != null) ep.media.put("embySession", embySession)
                        else ep.media.remove("embySession")
                    } catch (_: Exception) {
                    }
                    openLivePlayerScreen(a, site, video, ep)
                }
            } catch (ex: Exception) {
                AppLog.w("LiveController", "resolve Emby live failed", ex)
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation || resolveSerial != a.playbackResolveSerial) {
                        return@post
                    }
                    if (!PlaybackController.tryAdvanceQualityOrLiveStream(a, ticket, site, video, ep)) {
                        a.toast("Emby 直播打开失败：${a.message(ex)}")
                    }
                }
            }
        }
    }

    @JvmStatic
    fun isLive(a: MainActivity): Boolean =
        "live" == a.playbackControls?.site?.key

    @JvmStatic
    fun liveStep(a: MainActivity, direction: Int): Boolean {
        val session = a.liveSession ?: return false
        if (!session.queueStep(direction)) return false
        a.pendingLiveStep?.let { a.ui.removeCallbacks(it) }
        val screen = a.current
        val step = Runnable {
            a.pendingLiveStep = null
            val target = session.takeQueuedStep()
            if (a.liveSession === session && a.current === screen && !a.isFinishing &&
                !a.isDestroyed && isLive(a) && a.playbackControls?.dialogOpen != true &&
                !TvLiveChannelDrawer.isShowing() && target >= 0 && target != session.index
            ) {
                tuneLive(a, target, 0)
            }
        }
        a.pendingLiveStep = step
        a.ui.postDelayed(step, 160L)
        return true
    }

    @JvmStatic
    fun cancelLiveStep(a: MainActivity) {
        a.pendingLiveStep?.let {
            a.ui.removeCallbacks(it)
            a.pendingLiveStep = null
        }
        a.liveSession?.takeQueuedStep()
    }

    @JvmStatic
    fun tuneLive(a: MainActivity, index: Int, stream: Int) {
        val session = a.liveSession ?: return
        if (index < 0 || index >= session.channels.size) return
        val channel = session.channels[index]
        val src = session.source ?: return
        playLive(a, src, channel, channel.streams[min(stream, channel.streams.size - 1)])
    }

    @JvmStatic
    fun chooseLiveChannel(a: MainActivity?) {
        val session = a?.liveSession ?: return
        cancelLiveStep(a)
        if (a.isTvDevice()) {
            TvLiveChannelDrawer.show(a)
            return
        }
        val labels = Array(session.channels.size) { i -> "${i + 1} · ${session.channels[i].name}" }
        a.playbackControls?.choose("选择频道", labels, session.index) { i -> tuneLive(a, i, 0) }
    }

    @JvmStatic
    fun chooseLiveStream(a: MainActivity) {
        val session = a.liveSession ?: return
        if (session.index < 0) return
        val c = session.channels[session.index]
        val labels = streamLabelsFor(a, c)
        var selected = 0
        val media = a.playbackControls?.resolved?.media
        if (media != null) {
            selected = max(0, min(labels.size - 1, media.optInt("_qualityIdx", 0)))
        }
        a.playbackControls?.choose("直播线路", labels, selected) { i -> tuneLive(a, session.index, i) }
    }

    @JvmStatic
    fun showEpgAndCatchupDialog(a: MainActivity?) {
        val session = a?.liveSession
        if (a == null || session == null || session.index < 0) {
            a?.toast("当前没有可查询节目单的直播频道")
            return
        }
        val channel = session.channels[session.index]
        val userEpg = a.prefs?.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        val epgUrl = LiveEpgService.firstEpgUrl(session.catalog, userEpg)
        session.epgGuide?.let {
            presentEpgDialog(a, channel, it)
            return
        }
        if (epgUrl.isEmpty()) {
            val inlineEpg = channel.options["epg"]?.trim().orEmpty()
            if (inlineEpg.isNotEmpty()) {
                a.toast("当前正在播出：$inlineEpg")
            } else {
                a.toast("未找到节目单，请在设置或直播管理中配置 XMLTV EPG 地址")
            }
            return
        }
        a.toast("正在加载节目单…")
        a.worker.execute {
            try {
                val guide = LiveEpgService.load(epgUrl)
                session.epgGuide = guide
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        presentEpgDialog(a, channel, guide)
                    }
                }
            } catch (ex: Exception) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        a.toast("节目单加载失败：${a.message(ex)}")
                    }
                }
            }
        }
    }

    private fun presentEpgDialog(a: MainActivity, channel: LiveCatalog.Channel, guide: LiveEpgService.Guide) {
        if (a.isFinishing || a.isDestroyed || a.playbackControls == null) return
        val nowMs = System.currentTimeMillis()
        val tvgName = channel.options["tvg-name"]
        val current = guide.currentProgram(channel.id, tvgName, channel.name, nowMs)
        val upcoming = guide.upcomingPrograms(channel.id, tvgName, channel.name, nowMs, 6)
        val canCatchup = LiveEpgService.supportsCatchup(channel)
        val days = LiveEpgService.catchupDays(channel)
        var past = guide.pastPrograms(channel.id, tvgName, channel.name, nowMs, days)
        if (past.size > 24) past = past.subList(0, 24)

        val labels = ArrayList<String>()
        val actionPrograms = ArrayList<LiveEpgService.Program?>()
        labels.add("● 返回实时直播 · ${channel.name}")
        actionPrograms.add(null)
        if (current != null) {
            labels.add("正在播出 · ${current.timeRangeLabel()}  ${current.title}")
            actionPrograms.add(null)
        }
        for (p in upcoming) {
            labels.add("预告 · ${p.timeRangeLabel()}  ${p.title}")
            actionPrograms.add(null)
        }
        for (p in past) {
            labels.add("${if (canCatchup) "⏪ 回看 · " else "已播 · "}${p.dayAndTimeLabel()}  ${p.title}")
            actionPrograms.add(if (canCatchup) p else null)
        }
        if (labels.size <= 1) {
            a.toast("该频道暂无匹配的 XMLTV 节目单记录")
            return
        }
        a.playbackControls?.choose(
            channel.name + if (canCatchup) " · 节目单与回看" else " · 节目单",
            labels.toTypedArray(),
            if (current != null) 1 else 0
        ) { idx ->
            if (idx == 0) {
                a.liveSession?.let { tuneLive(a, it.index, 0) }
                return@choose
            }
            val chosen = if (idx in actionPrograms.indices) actionPrograms[idx] else null
            if (chosen != null) playCatchupProgram(a, channel, chosen)
        }
    }

    private fun playCatchupProgram(a: MainActivity, channel: LiveCatalog.Channel, program: LiveEpgService.Program) {
        if (channel.streams.isEmpty()) return
        val udpxy = a.prefs?.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        val stream = channel.streams[0]
        val baseUrl = LiveQualityPolicy.rewriteMulticastUrl(stream.url, udpxy)
        val mode = LiveEpgService.optionIgnoreCase(channel.options, "catchup")
        val src = LiveEpgService.optionIgnoreCase(channel.options, "catchup-source")
        val catchupUrl = LiveEpgService.buildCatchupUrl(baseUrl, mode, src, program.startMs, program.stopMs, null)
        if (catchupUrl.isEmpty()) {
            a.toast("当前线路不支持回看模板拼接")
            return
        }
        val site = Cms.Site()
        site.key = "live"
        site.name = "回看"
        site.api = catchupUrl
        site.type = 1
        site.headers.putAll(stream.headers)
        val video = Cms.Video()
        video.title = "${channel.name} · 回看：${program.title}"
        val ep = Cms.Episode()
        ep.name = program.title
        ep.url = catchupUrl
        ep.headers.putAll(stream.headers)
        try {
            ep.media.put("live", false)
            ep.media.put("catchupReplay", true)
        } catch (_: Exception) {
        }
        a.resumeAt = 0
        openLivePlayerScreen(a, site, video, ep)
    }

    @JvmStatic
    fun clearLiveNumber(a: MainActivity) {
        a.ui.removeCallbacks(a.tuneLiveNumber)
        a.liveSession?.clear()
        a.root?.let { rootView -> rootView.findViewWithTag<TextView>("live-number")?.let { rootView.removeView(it) } }
    }

    @JvmStatic
    fun commitLiveNumber(a: MainActivity) {
        val session = a.liveSession
        if (!isLive(a) || session == null) {
            clearLiveNumber(a)
            return
        }
        cancelLiveStep(a)
        val index = session.selectedNumber()
        clearLiveNumber(a)
        if (index >= 0) tuneLive(a, index, 0) else a.toast("没有这个频道号")
    }

    @JvmStatic
    fun liveKey(a: MainActivity, event: KeyEvent): Boolean {
        val session = a.liveSession
        val controls = a.playbackControls
        if (!isLive(a) || a.miniMode || session == null ||
            controls == null || controls.dialogOpen || TvLiveChannelDrawer.isShowing()
        ) return false
        val key = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val digit = when (key) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> key - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> key - KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }
        if (digit >= 0) {
            if (down && event.repeatCount == 0) {
                cancelLiveStep(a)
                session.digit(digit)
                val rootView = a.root
                if (rootView != null) {
                    var label = rootView.findViewWithTag<TextView>("live-number")
                    if (label == null) {
                        label = a.text("", 30f, MainActivity.WHITE)
                        label.tag = "live-number"
                        label.setPadding(a.dp(18f), a.dp(10f), a.dp(18f), a.dp(10f))
                        label.background = a.bg(0xee25252b.toInt(), 18f)
                        val size = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)
                        size.setMargins(0, a.dp(30f), a.dp(40f), 0)
                        rootView.addView(label, size)
                    }
                    label.text = session.digits
                }
                a.ui.removeCallbacks(a.tuneLiveNumber)
                a.ui.postDelayed(a.tuneLiveNumber, 1200)
            }
            return true
        }
        if (session.digits.isNotEmpty() &&
            (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_BACK)
        ) {
            if (down && event.repeatCount == 0) {
                if (key == KeyEvent.KEYCODE_BACK) clearLiveNumber(a) else commitLiveNumber(a)
            }
            return true
        }
        val confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
        val chrome = a.playerChrome
        val terminalErr = chrome != null &&
            (chrome.terminalError || chrome.isErrorCardFocused(a.currentFocus))
        if (!terminalErr && session.digits.isEmpty() && key == KeyEvent.KEYCODE_MENU) {
            if (MainActivity.isMenuShortPress(event.action, event.isCanceled, event.flags)) {
                chooseLiveChannel(a)
            }
            return true
        }
        if (!a.controlsVisible && !terminalErr && session.digits.isEmpty() &&
            (key == KeyEvent.KEYCODE_DPAD_LEFT || confirm)
        ) {
            if (down && event.repeatCount == 0) chooseLiveChannel(a)
            return true
        }
        val up = key == KeyEvent.KEYCODE_CHANNEL_UP ||
            (!a.controlsVisible && !terminalErr && key == KeyEvent.KEYCODE_DPAD_UP)
        val lower = key == KeyEvent.KEYCODE_CHANNEL_DOWN ||
            (!a.controlsVisible && !terminalErr && key == KeyEvent.KEYCODE_DPAD_DOWN)
        if (up || lower) {
            if (down && event.repeatCount == 0) {
                clearLiveNumber(a)
                liveStep(
                    a,
                    when (key) {
                        KeyEvent.KEYCODE_CHANNEL_UP -> 1
                        KeyEvent.KEYCODE_CHANNEL_DOWN -> -1
                        else -> if (up) -1 else 1
                    }
                )
            }
            return true
        }
        return false
    }
}
