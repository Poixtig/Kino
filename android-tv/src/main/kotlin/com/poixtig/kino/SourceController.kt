// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.source.KinoSourceFormatAndActionSupport
import com.poixtig.kino.source.KinoSourceKeyCodec

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.catpaw.CatPawHost
import com.poixtig.kino.emby.CheckedScript
import com.poixtig.kino.emby.EmbyLibrary
import com.poixtig.kino.core.KinoSiteHealthTracker
import com.poixtig.kino.core.KinoSourceRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import com.poixtig.kino.core.SpiderRuntime

/**
 * Manages source engine lifecycles, detail loading, phonetic title indexing, and configuration /
 * subtitle / danmaku document imports.
 */
internal object SourceController {
    @JvmField
    val MAX_CACHED_ENGINES_TV = 14

    @JvmField
    val MAX_CACHED_ENGINES_MOBILE = 24

    // A live player or account dialog may finish using its existing engine. Reload it on the
    // first lookup after that use ends; a source with the same key in a later config is distinct.
    private val pendingAccountReload: MutableMap<SourceEngine, Boolean> =
        Collections.synchronizedMap(WeakHashMap())

    private val PROXY_LOCK = Any()
    private const val DETAIL_DISK_TTL_MS = 15L * 60L * 1000L

    @Volatile
    @JvmField
    var lastConfigActionAt = 0L

    @Volatile
    @JvmField
    var pendingConfigRefreshOnFocus = false

    internal class SavedState(
        @JvmField val config: Cms.Config?,
        @JvmField val configOrigin: String?
    )

    private class FetchedSpecOutcome(val spec: SubscriptionManager.ImportSpec) {
        var parsed: Cms.Config? = null
        var effectiveOrigin: String = ""
        var savedName: String = ""
        var error: Exception? = null
    }

    @JvmStatic
    fun maxCachedEngines(tvDevice: Boolean): Int =
        if (tvDevice) MAX_CACHED_ENGINES_TV else MAX_CACHED_ENGINES_MOBILE

    private fun closeEnginesAsync(toClose: List<SourceEngine>?) {
        if (toClose.isNullOrEmpty()) return
        KinoSourceRuntime.closeAsync {
            for (e in toClose) {
                try {
                    e.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    @JvmStatic
    fun importOrigin(address: String): String {
        if (CheckedScript.matches(address) || CheckedScript.isConfigJs(address)) {
            return ""
        }
        return address
    }

    private fun fetchOptionalSiblingConfig(scriptUrl: String?): String? {
        if (scriptUrl == null || scriptUrl.trim().isEmpty()) return null
        try {
            val u = URI(scriptUrl.trim())
            val rawPath = u.rawPath ?: return null
            val slash = rawPath.lastIndexOf('/')
            val dir = if (slash >= 0) rawPath.substring(0, slash + 1) else "/"
            val query = if (u.rawQuery == null) "" else "?" + u.rawQuery
            val cfgUrl = u.scheme + "://" + u.rawAuthority + dir + "index.config.js" + query
            val raw = Cms.fetchImport(cfgUrl)
            if (raw != null && raw.trim().isNotEmpty() && raw.length <= 2 * 1024 * 1024) {
                return raw
            }
        } catch (_: Exception) {
        }
        return null
    }

    @JvmStatic
    @Throws(Exception::class)
    fun fetchImport(context: Context?, address: String): String {
        if (CheckedScript.isConfigJs(address)) {
            var configCode: String? = null
            try {
                configCode = Cms.fetchImport(address)
            } catch (_: Exception) {
            }
            var lastErr: Exception? = null
            for (candidate in CheckedScript.companionBundleCandidates(address)) {
                try {
                    val bundleCode = if (CheckedScript.matches(candidate)) {
                        CheckedScript.read(candidate).code
                    } else {
                        Cms.fetchImport(candidate)
                    }
                    if (context != null && CheckedScript.isBundle(bundleCode)) {
                        return CatPawHost(context).install(bundleCode, configCode)
                    }
                } catch (e: Exception) {
                    lastErr = e
                }
            }
            if (lastErr != null) throw lastErr
            throw IOException("未能从该配置地址定位到可用的 CatPaw 服务包")
        }
        if (CheckedScript.matches(address)) {
            val script = CheckedScript.read(address)
            if (context != null && CheckedScript.isBundle(script.code)) {
                val cfgCode = fetchOptionalSiblingConfig(script.base)
                return CatPawHost(context).install(script.code, cfgCode)
            }
            if (!Cms.looksLikeJsSpider(script.code, "")) {
                throw IOException("已校验的文件没有兼容的来源入口")
            }
            val site = JSONObject()
                .put("key", "script_" + script.base.hashCode())
                .put("name", URL(script.base).host)
                .put("type", 3)
                .put("api", script.base)
                .put("ext", JSONObject().put("_mm_entrySource", script.code))
            return JSONObject().put("sites", JSONArray().put(site)).toString()
        }
        val raw = Cms.fetchImport(address)
        if (context != null && CheckedScript.isBundle(raw)) {
            val cfgCode = fetchOptionalSiblingConfig(address)
            return CatPawHost(context).install(raw, cfgCode)
        }
        return raw
    }

    @JvmStatic
    fun available(a: MainActivity?, s: Cms.Site?): Boolean =
        available(a, a?.config, s)

    @JvmStatic
    fun available(a: MainActivity?, cfg: Cms.Config?, s: Cms.Site?): Boolean {
        if (s == null) return false
        val api = s.api ?: ""
        return api.startsWith(EmbyLibrary.PREFIX) ||
            api.startsWith(AlistEngine.PREFIX) ||
            CatPawEngine.eligible(s) ||
            HttpT4Engine.eligible(s) ||
            s.supported() ||
            (a != null && a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true) &&
                ((CspEngine.eligible(s) && s.primaryJar(cfg).isNotEmpty()) ||
                    ((NativePythonEngine.eligible(s) || JsEngine.eligible(s)) && cfg != null)))
    }

    @JvmStatic
    fun siteSupportSummary(a: MainActivity?, cfg: Cms.Config?, s: Cms.Site?): String =
        if (a == null) "" else KinoSourceFormatAndActionSupport.siteSupportSummary(a, cfg, s)

    /**
     * Detects removed heavy runtimes (CatPaw Node / Drpy / Guard) in this lightweight TV-only build
     * so search can skip them immediately and manual selection shows a clear Chinese notice.
     */
    @JvmStatic
    fun unsupportedRuntimeReason(s: Cms.Site?): String = ""

    @JvmStatic
    @Throws(Exception::class)
    fun engine(a: MainActivity, s: Cms.Site): SourceEngine = engine(a, s, null)

    /**
     * Evicts idle non-playing VOD engines after netdisk credentials sync so newly added or cached
     * sources immediately reload with updated cookies/tokens.
     */
    @JvmStatic
    fun evictIdleVodEnginesForCookieSync(a: MainActivity?): Int {
        if (a == null) return 0
        val evicted = ArrayList<SourceEngine>()
        synchronized(a) {
            a.engineEpoch++
            if (a.engines.isEmpty()) return 0
            val it = a.engines.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val key = entry.key
                if (accountEngineInUse(a, key)) {
                    pendingAccountReload[entry.value] = true
                    continue
                }
                evicted.add(entry.value)
                it.remove()
            }
        }
        if (evicted.isNotEmpty()) {
            closeEnginesAsync(evicted)
        }
        return evicted.size
    }

    private fun accountEngineInUse(a: MainActivity, key: String): Boolean {
        if (a.player != null || a.current?.player == true) {
            val playingKey = if (a.playbackControls?.site != null) {
                a.playbackControls?.site?.key
            } else if (a.prefs != null) {
                a.prefs.getString(Prefs.SELECTED_SITE, "")
            } else {
                ""
            }
            if (key == playingKey) return true
        }
        if (a.accountDialog?.isShowing != true) return false
        if (a.prefs != null && key == a.prefs.getString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, "")) {
            return true
        }
        val cfgSites = a.config?.sites
        if (cfgSites != null) {
            for (site in cfgSites) {
                if (site != null && key == site.key) return isDedicatedConfigSite(site)
            }
        }
        return false
    }

    @JvmStatic
    @Throws(Exception::class)
    fun engine(a: MainActivity, s: Cms.Site?, context: TvSearchContext?): SourceEngine {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (s == null) throw IOException("来源配置无效")
        val snapshot: Cms.Config?
        val epoch: Int
        var retired: SourceEngine? = null
        synchronized(a) {
            if (context != null && !context.matches(a.config, a.privateMode, a.engineEpoch)) {
                throw IOException("搜索上下文已失效")
            }
            var existing = a.engines[s.key]
            if (existing != null &&
                ((existing is QueuedSourceEngine && existing.isWedged()) ||
                    (pendingAccountReload.containsKey(existing) && !accountEngineInUse(a, s.key)))
            ) {
                val reason = if (existing is QueuedSourceEngine && existing.isWedged()) "wedged" else "account_reload"
                pendingAccountReload.remove(existing)
                a.engines.remove(s.key)
                SpiderRuntime.recordEviction(s.key, reason)
                retired = existing
                existing = null
            }
            if (existing != null) return existing
            snapshot = a.config
            epoch = a.engineEpoch
        }
        retired?.let { closeEnginesAsync(Collections.singletonList(it)) }
        return a.engineInitializations.get("$epoch:${s.key}") {
            synchronized(a) {
                if (epoch != a.engineEpoch) throw IOException("配置已更改，请重新选择来源")
                if (context != null && !context.matches(a.config, a.privateMode, a.engineEpoch)) {
                    throw IOException("搜索上下文已失效")
                }
                val existing = a.engines[s.key]
                if (existing != null) return@get existing
            }
            val unsupportedReason = unsupportedRuntimeReason(s)
            if (unsupportedReason.isNotEmpty()) {
                throw IOException(unsupportedReason)
            }
            if (!s.supported() &&
                !HttpT4Engine.eligible(s) &&
                snapshot != null &&
                a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
            ) {
                ensureProxy(a, snapshot)
            }
            val raw: SourceEngine = KinoSpiderDispatcher.createEngine(a, snapshot, s)
            val created: SourceEngine = KinoSpiderDispatcher.wrapWithRuntime(s.key, raw)
            var evicted: MutableList<SourceEngine>? = null
            var accepted = false
            synchronized(a) {
                if (epoch == a.engineEpoch &&
                    (context == null || context.matches(a.config, a.privateMode, a.engineEpoch))
                ) {
                    if (raw is JsEngine) raw.activate()
                    a.engines[s.key] = created
                    accepted = true
                    val cap = maxCachedEngines(a.isTvDevice())
                    if (a.engines.size > cap) {
                        val selectedKey = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
                        val configCenterKey =
                            a.prefs?.getString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, "") ?: ""
                        val evictedList = ArrayList<SourceEngine>()
                        evicted = evictedList
                        val it = a.engines.entries.iterator()
                        while (a.engines.size > cap && it.hasNext()) {
                            val entry = it.next()
                            val ek = entry.key
                            if (ek == s.key || ek == selectedKey || ek == configCenterKey) {
                                continue
                            }
                            SpiderRuntime.recordEviction(ek, "lru")
                            evictedList.add(entry.value)
                            it.remove()
                        }
                    }
                }
            }
            if (!evicted.isNullOrEmpty()) {
                closeEnginesAsync(evicted)
            }
            if (accepted) return@get created
            created.close()
            throw IOException("配置已更改，请重新选择来源")
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun ensureProxy(a: MainActivity, snapshot: Cms.Config?) {
        synchronized(PROXY_LOCK) {
            val proxy = a.localProxy
            if (proxy == null || proxy.closed) {
                a.localProxy = LocalProxy(a.application, snapshot)
            } else if (snapshot != null) {
                proxy.config = snapshot
            }
        }
    }

    @JvmStatic
    fun closeEngines(a: MainActivity) {
        a.markerHost?.abort()
        GlobalSearchScreen.invalidateContext(a)
        a.liveSession = null
        CspEngine.resetActiveProxy()
        a.detailPrefetch?.cancel(true)
        a.detailCache.clear()
        a.homeData.clear()
        a.localProxy?.close()
        a.localProxy = null
        val old: List<SourceEngine>
        synchronized(a) {
            a.engineEpoch++
            old = ArrayList(a.engines.values)
            a.engines.clear()
            SpiderRuntime.resetForEpoch()
        }
        if (old.isNotEmpty()) closeEnginesAsync(old)
    }

    @JvmStatic
    fun isDedicatedConfigSite(site: Cms.Site?): Boolean =
        KinoSourceKeyCodec.isDedicatedConfigSite(site)

    @JvmStatic
    fun isConfigOrNetdiskSite(site: Cms.Site?): Boolean =
        KinoSourceKeyCodec.isConfigOrNetdiskSite(site)

    @JvmStatic
    fun isConfigOrNetdiskActionCard(site: Cms.Site?, v: Cms.Video?): Boolean =
        KinoSourceKeyCodec.isConfigOrNetdiskActionCard(site, v)

    @JvmStatic
    fun looksLikePersonalNetdiskMediaFile(title: String?, remarks: String?, id: String?): Boolean =
        KinoSourceKeyCodec.looksLikePersonalNetdiskMediaFile(title, remarks, id)

    private fun detailDiskFile(a: MainActivity?, site: Cms.Site?, id: String?): File? {
        if (a == null || a.privateMode || a.reduced || site == null || id.isNullOrEmpty()) {
            return null
        }
        if (isConfigOrNetdiskSite(site)) return null
        if (site.api != null && site.api.contains("fixture.test")) return null
        val cacheRoot = a.cacheDir ?: return null
        val dir = File(cacheRoot, "detail_v1")
        val material = (site.key ?: "") + "\u0000" + id
        var h1 = 1125899906842597L
        for (i in 0 until material.length) {
            h1 = h1 * 31L + material[i].code
        }
        val name = java.lang.Long.toHexString(h1) + "_" + Integer.toHexString(material.hashCode()) + ".json"
        return File(dir, name)
    }

    private fun readDetailDiskCache(a: MainActivity?, site: Cms.Site?, id: String?): String? {
        val f = detailDiskFile(a, site, id) ?: return null
        if (!f.isFile || f.length() < 16 || f.length() > 1024 * 1024) return null
        val age = System.currentTimeMillis() - f.lastModified()
        if (age < 0 || age > DETAIL_DISK_TTL_MS) return null
        return try {
            FileInputStream(f).use { input ->
                val out = ByteArrayOutputStream(f.length().toInt())
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeDetailDiskCache(a: MainActivity?, site: Cms.Site?, id: String?, raw: String?) {
        if (raw == null || raw.length < 16 || raw.length > 1024 * 1024) return
        val f = detailDiskFile(a, site, id) ?: return
        try {
            val dir = f.parentFile
            if (dir != null && !dir.isDirectory) dir.mkdirs()
            FileOutputStream(f).use { fos ->
                fos.write(raw.toByteArray(StandardCharsets.UTF_8))
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun invalidateDetailDiskCache(a: MainActivity?, site: Cms.Site?, id: String?) {
        val f = detailDiskFile(a, site, id)
        if (f != null && f.isFile) {
            try {
                f.delete()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun updateDetailDiskCache(a: MainActivity?, site: Cms.Site?, id: String?, raw: String?) {
        if (a == null || a.privateMode) return
        writeDetailDiskCache(a, site, id, raw)
    }

    @JvmStatic
    fun prefetchDetail(a: MainActivity?, site: Cms.Site?, video: Cms.Video?) {
        if (a == null || a.reduced || site == null || video == null || video.id.isNullOrEmpty()) return
        if (isConfigOrNetdiskSite(site) || isConfigOrNetdiskActionCard(site, video)) return
        if (ListingRoute.isRedirect(video.tag, video.action, video.id)) return
        if (SearchCoordinator.isSiteWedged(site.key)) return
        // Speculation must never initialize a new source, and keeps at most one in-flight request.
        // Already-initialized engines (including TV CSP/JS sites) may safely prefetch while
        // idle so pressing OK opens the detail page immediately.
        val source: SourceEngine = synchronized(a) { a.engines[site.key] } ?: return
        if (a.detailPrefetch?.isDone == false) return
        if (Cms.hasReadyLines(video) && !video.description.isNullOrBlank()) return
        val epoch = a.engineEpoch
        val privateAtStart = a.privateMode
        val id = video.id
        val key = "$epoch:${site.key.length}:${site.key}$id"
        if (a.detailCache.get(key) != null) return
        a.detailPrefetch = RequestScope.submit(a.details) {
            try {
                if (a.detailCache.get(key) != null) return@submit
                val disk = usableDetailResponse(readDetailDiskCache(a, site, id))
                if (disk != null && epoch == a.engineEpoch) {
                    a.detailCache.put(key, disk)
                    return@submit
                }
                a.detailFlights.get(key) {
                    val cached = usableDetailResponse(a.detailCache.get(key))
                    if (cached != null) return@get cached
                    val phases = LongArray(2)
                    val fetched = SourceGate.measured(phases) { source.detail(id) }
                    if (fetched != null && epoch == a.engineEpoch && usableDetailResponse(fetched) != null) {
                        a.detailCache.put(key, fetched)
                        if (!privateAtStart && !a.privateMode) {
                            writeDetailDiskCache(a, site, id, fetched)
                        }
                    }
                    fetched
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun usableDetailResponse(raw: String?): String? {
        if (raw == null) return null
        return try {
            val listing = Cms.listing(raw)
            if (listing.videos.isNotEmpty() && Cms.hasReadyLines(listing.videos[0])) raw else null
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    @JvmOverloads
    fun loadDetail(
        a: MainActivity,
        site: Cms.Site,
        id: String,
        done: MainActivity.Done<Cms.Video>,
        onError: MainActivity.Done<Throwable>? = null,
        refresh: Boolean = false
    ) {
        val ticket = a.generation
        val epoch = a.engineEpoch
        val detailContext = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        val key = "$epoch:${site.key.length}:${site.key}$id"
        val timing = DetailRequest()
        val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        val deadlineRef = arrayOfNulls<com.poixtig.kino.core.KinoSearchAggregator.DeadlineHandle>(1)
        val requestRef = arrayOfNulls<Future<*>>(1)
        val detailTimeoutMs = KinoSiteHealthTracker.recommendedTimeoutMs(site.key, 12_000L)
            .coerceIn(5_000L, 14_000L)
        val request: Future<*> = RequestScope.submit(a.details) {
            try {
                timing.dispatched = SystemClock.elapsedRealtime()
                val skipDetailCache = refresh || site.isNetdiskSite()
                var raw = if (skipDetailCache) null else usableDetailResponse(a.detailCache.get(key))
                if (raw == null && !skipDetailCache) {
                    val disk = usableDetailResponse(readDetailDiskCache(a, site, id))
                    if (disk != null) {
                        raw = disk
                        if (detailContext.matches(a.config, a.privateMode, a.engineEpoch)) {
                            a.detailCache.put(key, disk)
                        }
                    }
                }
                timing.cached = raw != null
                if (raw == null) {
                    val phases = LongArray(2)
                    raw = a.detailFlights.get(if (refresh) "manual-refresh:$key" else key) {
                        val cached = if (skipDetailCache) null else usableDetailResponse(a.detailCache.get(key))
                        if (cached != null) return@get cached
                        val source = engine(a, site, detailContext)
                        timing.engineReady = SystemClock.elapsedRealtime()
                        SourceGate.measured(phases) { source.detail(id) }
                    }
                    if (timing.engineReady == 0L) timing.engineReady = SystemClock.elapsedRealtime()
                    timing.gateWaitNanos = phases[0]
                    timing.delegateNanos = phases[1]
                    timing.returned = SystemClock.elapsedRealtime()
                } else {
                    val nowMs = SystemClock.elapsedRealtime()
                    timing.engineReady = nowMs
                    timing.returned = nowMs
                }
                if (Thread.currentThread().isInterrupted) return@submit
                val listing = Cms.listing(raw)
                if (listing.videos.isEmpty()) throw IOException("来源没有返回影片详情")
                timing.parsed = SystemClock.elapsedRealtime()
                if (!timing.cached) {
                    KinoSiteHealthTracker.recordSuccess(
                        site.key,
                        Math.max(1L, timing.returned - timing.dispatched)
                    )
                }
                val video = listing.videos[0]
                if (video.id.isNullOrBlank()) {
                    video.id = id.trim()
                }
                if (!timing.cached &&
                    !site.isNetdiskSite() &&
                    Cms.hasReadyLines(video) &&
                    detailContext.matches(a.config, a.privateMode, a.engineEpoch)
                ) {
                    a.detailCache.put(key, raw)
                    if (!a.privateMode) {
                        writeDetailDiskCache(a, site, id, raw)
                    }
                }
                deadlineRef[0]?.cancel()
                if (!settled.compareAndSet(false, true)) return@submit
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation ||
                        !detailContext.matches(a.config, a.privateMode, a.engineEpoch)
                    ) return@post
                    try {
                        done.accept(video)
                        a.root?.postOnAnimation { timing.ready() }
                    } catch (_: Throwable) {
                        a.paragraph("详情数据无法显示，请返回后重试。")
                    }
                }
            } catch (error: Throwable) {
                deadlineRef[0]?.cancel()
                if (Thread.currentThread().isInterrupted && settled.get()) return@submit
                if (!settled.compareAndSet(false, true)) return@submit
                KinoSiteHealthTracker.recordFailure(site.key, error.message)
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation ||
                        !detailContext.matches(a.config, a.privateMode, a.engineEpoch)
                    ) return@post
                    if (onError != null) {
                        try {
                            onError.accept(error)
                            return@post
                        } catch (_: Throwable) {
                        }
                    }
                    val state = a.root?.findViewWithTag<View>("detail-loading")
                    if (state is TextView) {
                        state.visibility = View.VISIBLE
                        state.text = a.message(error)
                    }
                    val target = if (state != null && state.parent is LinearLayout) {
                        state.parent as LinearLayout
                    } else {
                        a.body
                    }
                    a.addButton(target, a.button("重试", "primary") { a.refresh() })
                }
            }
        }
        requestRef[0] = request
        deadlineRef[0] = com.poixtig.kino.core.KinoSearchAggregator.scheduleDeadline(detailTimeoutMs) {
            if (!settled.compareAndSet(false, true)) return@scheduleDeadline
            requestRef[0]?.cancel(true)
            KinoSiteHealthTracker.recordFailure(site.key, "detail-timeout")
            val timeoutErr = java.net.SocketTimeoutException("片源详情加载超时")
            a.ui.post {
                if (a.isFinishing || a.isDestroyed || ticket != a.generation ||
                    !detailContext.matches(a.config, a.privateMode, a.engineEpoch)
                ) return@post
                if (onError != null) {
                    try {
                        onError.accept(timeoutErr)
                        return@post
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        for (i in a.pageRequests.size - 1 downTo 0) {
            if (a.pageRequests[i].isDone) a.pageRequests.removeAt(i)
        }
        a.pageRequests.add(request)
    }

    @JvmStatic
    fun <T> load(
        a: MainActivity,
        label: String,
        task: MainActivity.Work<T>,
        done: MainActivity.Done<T>
    ) {
        val ticket = a.generation
        val loading = a.text(label, 17f, MainActivity.MUTED)
        a.body?.addView(loading)
        KinoSourceRuntime.launchPage(
            ticket,
            null,
            25_000L,
            { task.run() },
            { value ->
                if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@launchPage
                a.body?.removeView(loading)
                try {
                    done.accept(value)
                } catch (_: Throwable) {
                    a.notice("数据格式不符合此版本支持的格式。")
                }
            },
            { e ->
                if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@launchPage
                val bodyView = a.body
                bodyView?.removeView(loading)
                a.paragraph(a.message(e))
                if (bodyView != null) {
                    a.addButton(bodyView, a.button("重试", "primary") { a.refresh() })
                }
            }
        )
    }

    @JvmStatic
    fun message(e: Throwable?): String = KinoSourceFormatAndActionSupport.message(e)

    @JvmStatic
    fun learnTitles(a: MainActivity, videos: List<Cms.Video>?) {
        if (a.privateMode || a.switchingPrivacy) return
        if (a.phonetic == null || videos.isNullOrEmpty()) return
        for (video in videos) {
            if (!video.title.isNullOrEmpty()) a.pendingTitles.add(video.title)
        }
        while (a.pendingTitles.size > 400) {
            a.pendingTitles.remove(a.pendingTitles.iterator().next())
        }
        a.ui.removeCallbacks(a.learnPendingTitles)
        a.ui.postDelayed(a.learnPendingTitles, 500)
    }

    @JvmStatic
    fun learnPendingTitles(a: MainActivity) {
        val titles = ArrayList(a.pendingTitles)
        a.pendingTitles.clear()
        val index = a.phonetic
        val target = a.prefs
        if (index == null || titles.isEmpty() || a.privateMode || a.switchingPrivacy) return
        val context = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        a.phoneticWork.execute {
            if (!context.matches(a.config, a.privateMode, a.engineEpoch)) return@execute
            val prepared = index.prepareTitles(titles)
            if (!context.matches(a.config, a.privateMode, a.engineEpoch)) return@execute
            // Commit on the UI thread with the space switch, not between worker checks.
            // A stale worker may finish parsing, but cannot mutate an index or persist it.
            a.ui.post {
                if (a.isDestroyed || a.isFinishing || a.switchingPrivacy ||
                    a.phonetic !== index ||
                    !context.matches(a.config, a.privateMode, a.engineEpoch)
                ) return@post
                // Merge with the latest committed cache here. Multiple workers can finish
                // before either UI commit; a worker's earlier snapshot would lose a batch.
                val values = LinkedHashSet<String>()
                try {
                    val previous = JSONArray(target.getString(Prefs.PHONETIC_PUBLIC_TITLES_V2, "[]"))
                    for (i in 0 until previous.length()) values.add(previous.optString(i))
                } catch (_: Exception) {
                }
                values.addAll(titles)
                while (values.size > 400) values.remove(values.iterator().next())
                index.learnPrepared(prepared)
                target.edit()
                    .putString(Prefs.PHONETIC_PUBLIC_TITLES_V2, JSONArray(values).toString())
                    .apply()
            }
        }
    }

    @JvmStatic
    fun onActivityFocusChanged(a: MainActivity?, focus: Boolean) {
        if (a == null) return
        if (!focus) {
            if (SystemClock.elapsedRealtime() - lastConfigActionAt < 15000) {
                pendingConfigRefreshOnFocus = true
            }
            return
        }
        if (pendingConfigRefreshOnFocus) {
            pendingConfigRefreshOnFocus = false
            a.ui.postDelayed({ refreshCurrentConfigCategory(a, null) }, 250)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun refreshCurrentConfigCategory(a: MainActivity?, targetSite: Cms.Site?, forceAnySite: Boolean = false) {
        val screen = a?.current
        val cfg = a?.config
        if (a == null || a.isFinishing || a.isDestroyed || screen == null || !screen.home || cfg == null) {
            return
        }
        val selKey = a.prefs.getString(Prefs.SELECTED_SITE, "")
        var currentSite: Cms.Site? = null
        for (s in cfg.sites) {
            if (s.key == selKey) {
                currentSite = s
                break
            }
        }
        if (currentSite == null || (!forceAnySite && !isConfigOrNetdiskSite(currentSite))) return
        if (targetSite != null && targetSite.key != null && targetSite.key != currentSite.key) {
            return
        }
        a.detailCache.clear()
        a.homeData.remove(currentSite.key)
        screen.retainedHome?.reloadCurrentCategory()
    }

    @JvmStatic
    fun isInternalActionCode(s: String?, action: String?): Boolean {
        if (s == null) return true
        val trimmed = s.trim()
        if (trimmed.isEmpty()) return true
        if (action != null && trimmed.equals(action.trim(), ignoreCase = true)) return true
        return "LoginShow".equals(trimmed, ignoreCase = true) ||
            "pushCkShow".equals(trimmed, ignoreCase = true) ||
            "panSortShow".equals(trimmed, ignoreCase = true) ||
            "panSourceSortShow".equals(trimmed, ignoreCase = true) ||
            "null".equals(trimmed, ignoreCase = true) ||
            "{}" == trimmed ||
            "[]" == trimmed
    }

    @JvmStatic
    fun invokeConfigPlayerAction(a: MainActivity, site: Cms.Site, flag: String, id: String) {
        lastConfigActionAt = SystemClock.elapsedRealtime()
        pendingConfigRefreshOnFocus = false
        CspEngine.syncAllPluginActivities(a)
        PluginDialogStyler.watch(a)
        val ticket = a.generation
        a.worker.execute {
            try {
                CspEngine.syncAllPluginActivities(a)
                val eng = a.engine(site)
                if (a.isTvDevice()) {
                    try {
                        ensureProxy(a, a.config)
                        TvLanConfigBridge.arm(
                            a.application,
                            a.config,
                            { app, config, params -> CspEngine.proxy(app, config, params) },
                            ProxyAddress.port,
                            TvLanConfigBridge.DEFAULT_ARM_MS
                        )
                    } catch (_: Throwable) {
                    }
                }
                CspEngine.syncAllPluginActivities(a)
                val resp = eng.player(flag, id)
                a.ui.post {
                    if (ticket != a.generation || a.isFinishing || a.isDestroyed) return@post
                    a.ui.postDelayed({
                        if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@postDelayed
                        if (!a.hasWindowFocus()) {
                            pendingConfigRefreshOnFocus = true
                        } else {
                            refreshCurrentConfigCategory(a, site)
                        }
                    }, 550)
                    if (resp == null || resp.trim().isEmpty()) return@post
                    try {
                        val obj = JSONObject(resp)
                        val msg = obj.optString("msg", obj.optString("message", ""))
                        if (msg.isNotEmpty() && !isInternalActionCode(msg, id)) {
                            a.notice(msg)
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (error: Throwable) {
                a.ui.post {
                    if (ticket == a.generation) a.notice(a.message(error))
                }
            }
        }
    }

    @JvmStatic
    @JvmOverloads
    fun sourceAction(
        a: MainActivity,
        site: Cms.Site?,
        action: String,
        preferDetail: Boolean = false
    ) {
        if (site == null) return
        val trimmedAction = action.trim()
        if (trimmedAction.startsWith("{")) {
            try {
                val directJson = JSONObject(trimmedAction)
                if (KinoSourceFormatAndActionSupport.isClientPromptActionJson(directJson)) {
                    if (handleStructuredActionJson(a, site, directJson)) return
                }
            } catch (_: Throwable) {
            }
        }
        a.detailCache.clear()
        lastConfigActionAt = SystemClock.elapsedRealtime()
        pendingConfigRefreshOnFocus = false
        CspEngine.syncAllPluginActivities(a)
        PluginDialogStyler.watch(a)
        val ticket = a.generation
        a.worker.execute {
            try {
                CspEngine.syncAllPluginActivities(a)
                val eng = a.engine(site)
                if (a.isTvDevice()) {
                    try {
                        ensureProxy(a, a.config)
                        TvLanConfigBridge.arm(
                            a.application,
                            a.config,
                            { app, config, params -> CspEngine.proxy(app, config, params) },
                            ProxyAddress.port,
                            TvLanConfigBridge.DEFAULT_ARM_MS
                        )
                    } catch (_: Throwable) {
                    }
                }
                CspEngine.syncAllPluginActivities(a)
                var actResp: String? = null
                var detailFallback = false
                var primaryErr: Throwable? = null
                if (preferDetail) {
                    try {
                        actResp = eng.detailAction(action)
                        detailFallback = true
                    } catch (e: Throwable) {
                        primaryErr = e
                    }
                    if (isEmptyActionResponse(actResp) && eng.supportsCustomAction()) {
                        try {
                            val alt = eng.action(action)
                            if (!isEmptyActionResponse(alt)) {
                                actResp = alt
                                detailFallback = false
                                primaryErr = null
                            }
                        } catch (e: Throwable) {
                            if (primaryErr == null) primaryErr = e
                        }
                    }
                } else if (eng.supportsCustomAction()) {
                    try {
                        actResp = eng.action(action)
                    } catch (e: Throwable) {
                        primaryErr = e
                    }
                    if (isEmptyActionResponse(actResp)) {
                        try {
                            val alt = eng.detailAction(action)
                            if (!isEmptyActionResponse(alt)) {
                                actResp = alt
                                detailFallback = true
                                primaryErr = null
                            }
                        } catch (e: Throwable) {
                            if (primaryErr == null) primaryErr = e
                        }
                    }
                } else {
                    actResp = eng.detailAction(action)
                    detailFallback = true
                }
                if (actResp == null && primaryErr != null) throw primaryErr
                val response = actResp
                val usedDetailFallback = detailFallback
                a.ui.post {
                    if (ticket != a.generation || a.isFinishing || a.isDestroyed) return@post
                    a.ui.postDelayed({
                        if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@postDelayed
                        if (!a.hasWindowFocus()) {
                            pendingConfigRefreshOnFocus = true
                        } else if (usedDetailFallback) {
                            refreshCurrentConfigCategory(a, site)
                        }
                    }, 550)
                    if (response == null || response.trim().isEmpty()) return@post
                    try {
                        val result = JSONObject(response)
                        if (result.has("list")) {
                            val list = Cms.listing(response)
                            if (usedDetailFallback) {
                                if (list.videos.size == 1) {
                                    val v = list.videos[0]
                                    val targetLine = v.lines.firstOrNull {
                                        "Config".equals(it.name, ignoreCase = true) && it.episodes.isNotEmpty()
                                    } ?: v.lines.firstOrNull { it.episodes.isNotEmpty() }
                                    if (targetLine != null) {
                                        if (targetLine.episodes.size == 1) {
                                            invokeConfigPlayerAction(a, site, targetLine.name, targetLine.episodes[0].url)
                                        } else {
                                            val epNames = Array(targetLine.episodes.size) { i ->
                                                targetLine.episodes[i].name
                                            }
                                            AppDialog.Builder(a)
                                                .setTitle(if (!v.title.isNullOrEmpty()) v.title else site.name)
                                                .setItems(epNames) { _, idx ->
                                                    invokeConfigPlayerAction(
                                                        a,
                                                        site,
                                                        targetLine.name,
                                                        targetLine.episodes[idx].url
                                                    )
                                                }
                                                .setNegativeButton("关闭", null)
                                                .show()
                                        }
                                        return@post
                                    }
                                }
                                return@post
                            }
                            if (list.videos.size == 1 &&
                                (list.videos[0].title.contains("刷新配置中心") ||
                                    "配置中心" == list.videos[0].remarks)
                            ) {
                                return@post
                            }
                            val titles = Array(list.videos.size) { i -> list.videos[i].title }
                            AppDialog.Builder(a)
                                .setTitle(site.name)
                                .setItems(titles) { _, index ->
                                    a.openListing(site, list.videos[index])
                                }
                                .setNegativeButton("关闭", null)
                                .show()
                        } else if (handleStructuredActionJson(a, site, result)) {
                            return@post
                        } else {
                            val msg = result.optString("msg", result.optString("message", result.optString("toast", "")))
                            if (msg.isNotEmpty() && !isInternalActionCode(msg, action)) {
                                a.notice(msg)
                            } else if (!usedDetailFallback && !isInternalActionCode(response, action)) {
                                a.notice(response)
                            }
                        }
                    } catch (_: Throwable) {
                        if (!usedDetailFallback && !isInternalActionCode(response, action)) {
                            a.notice(response)
                        }
                    }
                }
            } catch (error: Throwable) {
                a.ui.post {
                    if (ticket == a.generation) a.notice(a.message(error))
                }
            }
        }
    }

    /**
     * Renders TVBox / FongMi / OK structured JSON action responses inside a strictly bounded
     * native [AppDialog] instead of dumping raw JSON text.
     */
    private fun isEmptyActionResponse(raw: String?): Boolean {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty() || t == "{}" || t == "[]" || t.equals("null", ignoreCase = true)) return true
        if (!t.startsWith("{")) return false
        return try {
            val j = JSONObject(t)
            if (isStructuredActionJson(j)) return false
            if (j.optString("msg", "").isNotBlank() ||
                j.optString("message", "").isNotBlank() ||
                j.optString("toast", "").isNotBlank()
            ) {
                return false
            }
            val list = j.optJSONArray("list")
            list != null && list.length() == 0
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun isStructuredActionJson(result: JSONObject?): Boolean =
        KinoSourceFormatAndActionSupport.isStructuredActionJson(result)

    @JvmStatic
    fun handleStructuredActionJson(a: MainActivity, site: Cms.Site, result: JSONObject): Boolean =
        KinoSourceActionAndAutoUpdater.handleStructuredActionJson(a, site, result)

    @JvmStatic
    fun isStubDocumentPicker(packageName: String?, className: String?): Boolean =
        KinoSourceFormatAndActionSupport.isStubDocumentPicker(packageName, className)

    private fun tryLaunchSystemDocumentPicker(
        a: MainActivity,
        action: String,
        requestCode: Int
    ): Boolean {
        return try {
            val intent = Intent(action).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                if (requestCode == 41) putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            val ri = a.packageManager.resolveActivity(intent, 0)
            if (ri == null || ri.activityInfo == null ||
                isStubDocumentPicker(ri.activityInfo.packageName, ri.activityInfo.name)
            ) {
                return false
            }
            a.startActivityForResult(intent, requestCode)
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun pickDocument(a: MainActivity, requestCode: Int, missingPickerNotice: String) {
        if (tryLaunchSystemDocumentPicker(a, Intent.ACTION_OPEN_DOCUMENT, requestCode)) return
        if (requestCode == 41 || requestCode == 47) {
            if (tryLaunchSystemDocumentPicker(a, Intent.ACTION_GET_CONTENT, requestCode)) return
            LocalConfigBrowser.open(a, requestCode == 47)
            return
        }
        a.notice(missingPickerNotice)
    }

    @JvmStatic
    fun addressImportDialog(a: MainActivity) {
        var existingOrigin = a.prefs.getString(Prefs.ORIGIN, "") ?: ""
        if (SubscriptionManager.isMergedOrigin(existingOrigin)) existingOrigin = ""
        val hasExisting = (a.config?.sites?.isNotEmpty() == true) ||
            (a.isTvDevice() && !a.privateMode && a.multiSourceStore != null &&
                a.multiSourceStore.readState().subscriptions.isNotEmpty())
        val existingOriginFinal = existingOrigin
        com.poixtig.kino.compose.KinoComposeDialogInputs.showTextInputModal(
            a = a,
            title = "导入配置",
            subtitle = "支持每行一个配置地址，多源导入后自动分组管理",
            fieldLabel = "配置地址",
            initialValue = existingOrigin,
            placeholder = "https://…/config.json（支持每行一个，多源自动分组）",
            singleLine = false,
            positiveLabel = "导入地址",
            negativeLabel = "取消",
            neutralLabel = "选择本地文件",
            onNeutral = { a.pickConfig() },
            toggleLabel = if (hasExisting) "追加到现有片源并按源自动分组（多源线路同时显示；取消勾选则替换）" else null,
            toggleInitialChecked = true,
            onConfirmWithToggle = { rawAddress, appendChecked ->
                val specs: List<SubscriptionManager.ImportSpec> = try {
                    SubscriptionManager.parseImportSpecsStrict(rawAddress)
                } catch (err: Exception) {
                    a.toast(err.message ?: "请输入 HTTP(S) 配置地址")
                    return@showTextInputModal false
                }
                val useTvMultiSource = !a.privateMode &&
                    a.multiSourceStore != null &&
                    a.multiSourceStore.readState().initialized
                val refreshingSameSingle = !useTvMultiSource &&
                    specs.size == 1 &&
                    existingOriginFinal.isNotEmpty() &&
                    existingOriginFinal == specs[0].url.trim()
                val appendMerge = hasExisting && appendChecked && !refreshingSameSingle
                if (specs.size == 1 && !appendMerge && !useTvMultiSource) {
                    val onlyUrl = specs[0].url
                    a.open(
                        MainActivity.Screen(Runnable {
                            a.renderPage("正在导入", "IMPORT CONFIGURATION")
                            a.load(
                                "连接配置并读取来源…",
                                {
                                    val raw = fetchImport(a, onlyUrl)
                                    Cms.parseConfig(raw, importOrigin(onlyUrl))
                                },
                                { c -> a.saveConfig(c, importOrigin(onlyUrl)) }
                            )
                        }),
                        true
                    )
                    return@showTextInputModal true
                }
                val pageTitle = if (appendMerge) "多源分组导入" else "导入并替换片源"
                val pageSub = if (appendMerge) "MULTI-SOURCE IMPORT" else "IMPORT CONFIGURATION"
                a.open(
                    MainActivity.Screen(Runnable {
                        a.renderPage(pageTitle, pageSub)
                        a.load(
                            if (specs.size == 1) "连接配置并读取来源…"
                            else "正在读取 ${specs.size} 个订阅源并自动分组…",
                            { fetchAndMergeImportSpecs(a, specs, appendMerge) },
                            { merged ->
                                a.saveConfig(merged.config, merged.origin)
                                a.toast(
                                    if (appendMerge) {
                                        "已导入 ${merged.sourceCount} 个源并自动分组（共 ${merged.config.sites.size} 条线路）"
                                    } else {
                                        "已切换为新片源（共 ${merged.config.sites.size} 条线路，旧源已保留在管理订阅源）"
                                    }
                                )
                            }
                        )
                    }),
                    true
                )
                true
            },
        )
    }

    @JvmStatic
    fun extractGroupRawJson(cfg: Cms.Config?, groupName: String?): String =
        KinoSourceFormatAndActionSupport.extractGroupRawJson(cfg, groupName)

    /**
     * Fetches one or more subscription URLs (optionally appending onto the currently active
     * config), persists each individual HTTP subscription in [ConfigLibrary], and merges all
     * bundles into an auto-grouped [Cms.Config].
     */
    @JvmStatic
    @Throws(Exception::class)
    fun fetchAndMergeImportSpecs(
        a: MainActivity,
        specs: List<SubscriptionManager.ImportSpec>?,
        appendToExisting: Boolean
    ): SubscriptionManager.MergedResult {
        if (specs.isNullOrEmpty()) {
            throw IOException("请至少提供一个有效的订阅地址")
        }
        val library = ConfigLibrary(a.configStore.directory)
        val now = System.currentTimeMillis()
        val fetchedOutcomes = ArrayList<FetchedSpecOutcome>(specs.size)
        if (specs.size <= 1) {
            for (spec in specs) {
                val o = FetchedSpecOutcome(spec)
                try {
                    val origin = importOrigin(spec.url)
                    val fetched = fetchImport(a, spec.url)
                    val parsed = Cms.parseConfig(fetched, origin)
                    o.parsed = parsed
                    o.effectiveOrigin = when {
                        parsed.warehouse.isNotEmpty() -> parsed.warehouse
                        parsed.origin.isNotEmpty() -> parsed.origin
                        else -> origin
                    }
                    o.savedName = if (spec.name.isNotEmpty()) spec.name else configName(parsed)
                } catch (err: Exception) {
                    o.error = err
                }
                fetchedOutcomes.add(o)
            }
        } else {
            val poolSize = Math.min(6, specs.size)
            val batchPool =
                com.poixtig.kino.core.KinoExecutors.newBoundedPool("batch-import-fetch", poolSize, 15L)
            val futures = ArrayList<Future<FetchedSpecOutcome>>(specs.size)
            try {
                for (spec in specs) {
                    futures.add(batchPool.submit<FetchedSpecOutcome> {
                        val o = FetchedSpecOutcome(spec)
                        try {
                            val origin = importOrigin(spec.url)
                            val fetched = fetchImport(a, spec.url)
                            val parsed = Cms.parseConfig(fetched, origin)
                            o.parsed = parsed
                            o.effectiveOrigin = when {
                                parsed.warehouse.isNotEmpty() -> parsed.warehouse
                                parsed.origin.isNotEmpty() -> parsed.origin
                                else -> origin
                            }
                            o.savedName = if (spec.name.isNotEmpty()) spec.name else configName(parsed)
                        } catch (err: Exception) {
                            o.error = err
                        }
                        o
                    })
                }
                val batchDeadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(25L)
                for (i in futures.indices) {
                    val spec = specs[i]
                    val f = futures[i]
                    var o = FetchedSpecOutcome(spec)
                    try {
                        val remNs = batchDeadlineNs - System.nanoTime()
                        if (remNs <= 0L) {
                            if (f.isDone) {
                                o = f.get(1L, TimeUnit.MILLISECONDS)
                            } else {
                                f.cancel(true)
                                o.error = IOException("读取子仓库超时 (25s): ${spec.url}")
                            }
                        } else {
                            o = f.get(remNs, TimeUnit.NANOSECONDS)
                        }
                    } catch (err: Exception) {
                        f.cancel(true)
                        o.error = if (err is TimeoutException) {
                            IOException("读取子仓库超时 (25s): ${spec.url}")
                        } else {
                            err
                        }
                    }
                    fetchedOutcomes.add(o)
                }
            } finally {
                batchPool.shutdownNow()
            }
        }
        val useTvMultiSource = !a.privateMode &&
            a.multiSourceStore != null &&
            a.multiSourceStore.readState().initialized
        if (useTvMultiSource) {
            var succeeded = 0
            var lastError: Exception? = null
            val importedSubIds = LinkedHashSet<String>()
            for (o in fetchedOutcomes) {
                val parsed = o.parsed
                if (o.error != null || parsed == null) {
                    lastError = o.error
                    AppLog.w("SourceController", "Batch import source failed: ${o.spec.url}", o.error)
                    continue
                }
                try {
                    val rec = a.multiSourceStore.registerSubscription(
                        library,
                        parsed.raw,
                        o.effectiveOrigin,
                        o.savedName,
                        true,
                        now
                    )
                    if (rec != null && rec.id.isNotEmpty()) importedSubIds.add(rec.id)
                    succeeded++
                } catch (err: Exception) {
                    lastError = err
                    AppLog.w("SourceController", "Batch import source failed: ${o.spec.url}", err)
                }
            }
            if (succeeded == 0) {
                if (lastError != null) throw lastError
                throw IOException("未能成功读取任何订阅源，请检查地址与网络")
            }
            if (!appendToExisting && importedSubIds.isNotEmpty()) {
                a.multiSourceStore.enableOnlySubscriptions(importedSubIds)
            }
            val built = a.multiSourceStore.buildEffectiveConfig(
                library,
                a.prefs.getString(Prefs.PREFERRED_SITE, "")
            ) { cfg, st -> available(a, cfg, st) }
            val enabledNames = ArrayList<String>()
            for (r in a.multiSourceStore.readState().subscriptions) {
                if (r.enabled && !r.name.isNullOrEmpty()) enabledNames.add(r.name)
            }
            return SubscriptionManager.MergedResult(
                built.config,
                if (built.config != null && built.config.raw != null) built.config.raw else "",
                built.effectiveOrigin,
                enabledNames,
                Math.max(1, built.enabledSubscriptionCount)
            )
        }
        val ordered = LinkedHashMap<String, SubscriptionManager.SourceBundle>()

        val existingRaw = a.config?.raw
        if (appendToExisting && !existingRaw.isNullOrBlank()) {
            val existingMeta = SubscriptionManager.readMultiSourceMeta(existingRaw)
            if (existingMeta.isNotEmpty()) {
                val byOrigin = HashMap<String, ConfigLibrary.Entry>()
                try {
                    for (e in library.entries()) {
                        if (e.origin.isNotEmpty()) {
                            byOrigin[e.origin.trim()] = e
                        }
                    }
                } catch (_: Exception) {
                }
                for (m in existingMeta) {
                    val saved = byOrigin[m.url]
                    val mapKey = if (m.url.isEmpty()) "existing:${ordered.size}" else m.url
                    if (saved != null) {
                        try {
                            val raw = library.raw(saved)
                            ordered[mapKey] = SubscriptionManager.SourceBundle(
                                m.name, m.url, raw, saved.updated
                            )
                            continue
                        } catch (_: Exception) {
                        }
                    }
                    // Fallback: preserve existing sites for this group directly from active config
                    // so local/unindexed subscription lines are never dropped when appending.
                    val synthRaw = extractGroupRawJson(a.config, m.name)
                    if (synthRaw.isNotEmpty()) {
                        ordered[mapKey] = SubscriptionManager.SourceBundle(
                            m.name, m.url, synthRaw, m.updated
                        )
                    }
                }
            }
            if (ordered.isEmpty()) {
                val prevOrigin = a.configOrigin?.trim() ?: ""
                val prevName = configName(a.config)
                val mapKey = if (prevOrigin.isEmpty()) "existing:0" else prevOrigin
                ordered[mapKey] = SubscriptionManager.SourceBundle(
                    prevName, prevOrigin, existingRaw, now
                )
            }
        }

        var succeeded = 0
        var lastError: Exception? = null
        for (o in fetchedOutcomes) {
            val parsed = o.parsed
            if (o.error != null || parsed == null) {
                lastError = o.error
                AppLog.w("SourceController", "Batch import source failed: ${o.spec.url}", o.error)
                continue
            }
            try {
                val effectiveOrigin = o.effectiveOrigin
                val savedName = o.savedName
                if (Cms.isHttp(effectiveOrigin)) {
                    try {
                        library.remember(parsed.raw, effectiveOrigin, savedName, "", now)
                    } catch (_: Exception) {
                    }
                }
                if (!a.privateMode && a.multiSourceStore != null &&
                    a.multiSourceStore.readState().initialized
                ) {
                    try {
                        a.multiSourceStore.registerSubscription(
                            library,
                            parsed.raw,
                            effectiveOrigin,
                            if (o.spec.name.isEmpty()) savedName else o.spec.name,
                            true,
                            now
                        )
                    } catch (err: Exception) {
                        AppLog.w("SourceController", "registerSubscription failed", err)
                    }
                }
                val mapKey = if (effectiveOrigin.isEmpty()) "spec:${ordered.size}" else effectiveOrigin
                ordered[mapKey] = SubscriptionManager.SourceBundle(
                    if (o.spec.name.isEmpty()) savedName else o.spec.name,
                    effectiveOrigin,
                    parsed.raw,
                    now
                )
                succeeded++
            } catch (err: Exception) {
                lastError = err
                AppLog.w("SourceController", "Batch import source failed: ${o.spec.url}", err)
            }
        }
        if (succeeded == 0) {
            if (lastError != null) throw lastError
            throw IOException("未能成功读取任何订阅源，请检查地址与网络")
        }
        return SubscriptionManager.mergeSources(ArrayList(ordered.values))
    }

    /**
     * Merges user-selected saved subscriptions from [ConfigLibrary] into auto-grouped tabs.
     */
    @JvmStatic
    fun mergeSavedSubscriptions(a: MainActivity?, chosen: List<ConfigLibrary.Entry>?) {
        if (a == null || chosen.isNullOrEmpty()) return
        val library = ConfigLibrary(a.configStore.directory)
        a.toast("正在合并 ${chosen.size} 个订阅并自动分组…")
        a.worker.execute {
            try {
                val bundles = ArrayList<SubscriptionManager.SourceBundle>()
                for (entry in chosen) {
                    val raw = library.raw(entry)
                    bundles.add(
                        SubscriptionManager.SourceBundle(
                            entry.name, entry.origin, raw, entry.updated
                        )
                    )
                }
                val merged = SubscriptionManager.mergeSources(bundles)
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    try {
                        saveConfig(a, merged.config, merged.origin)
                        a.toast(
                            "已合并 ${merged.sourceCount} 个订阅并自动分组（共 ${merged.config.sites.size} 条线路）"
                        )
                        SourcePicker.show(a)
                    } catch (err: Exception) {
                        a.notice("合并保存失败：" + a.message(err))
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        a.notice("合并订阅失败：" + a.message(err))
                    }
                }
            }
        }
    }

    @JvmStatic
    fun subscriptionAutoUpdateSummary(a: MainActivity?): String =
        KinoSourceFormatAndActionSupport.subscriptionAutoUpdateSummary(a)

    @JvmStatic
    fun formatShortTimestamp(epochMs: Long): String =
        KinoSourceFormatAndActionSupport.formatShortTimestamp(epochMs)

    /**
     * Checks imported HTTP(S) subscriptions daily (every 24h) or on explicit manual request,
     * refreshes stale configs atomically without interrupting active video playback, and preserves
     * user site edits and multi-source groups.
     */
    @JvmStatic
    fun runDailyAutoUpdateIfNeeded(a: MainActivity, force: Boolean) {
        KinoSourceActionAndAutoUpdater.runDailyAutoUpdateIfNeeded(a, force)
    }

    @JvmStatic
    fun onActivityResult(a: MainActivity, request: Int, result: Int, data: Intent?) {
        if (request == UpdateScreen.INSTALL) {
            UpdateScreen.result(a)
            return
        }
        if (request == LocalDriveScanner.REQ_LOCAL_DRIVE_TREE) {
            if (result == Activity.RESULT_OK && data?.data != null) {
                TvLocalDriveScreen.onTreeSelected(a, data)
            }
            return
        }
        if (request in 44..46) {
            if (result == Activity.RESULT_OK && data?.data != null) {
                SettingsScreen.result(a, request, data.data)
            }
            return
        }
        val pickedUri = if (result == Activity.RESULT_OK) data?.data else null
        if (request == 43 && pickedUri != null) {
            val controls = a.playbackControls
            if (controls != null) {
                val file = pickedUri
                a.worker.execute {
                    try {
                        a.contentResolver.openInputStream(file).use { input ->
                            val text = Cms.read(input, 8 * 1024 * 1024)
                            a.ui.post {
                                if (controls === a.playbackControls) {
                                    controls.loadLocalDanmakuText(text)
                                }
                            }
                        }
                    } catch (error: Exception) {
                        AppLog.w("SourceController", "load danmaku file failed", error)
                        a.ui.post { a.notice("弹幕文件无法读取。") }
                    }
                }
            }
            return
        }
        if (request == 42 && pickedUri != null) {
            val subtitle = pickedUri
            val activePlayer = if (a.prepared) a.player else null
            if (activePlayer != null) {
                var name = "外挂字幕"
                try {
                    a.contentResolver.query(
                        subtitle,
                        arrayOf(OpenableColumns.DISPLAY_NAME),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
                    }
                } catch (_: Exception) {
                }
                try {
                    activePlayer.addExternalSubtitle(subtitle, name, MediaOptions.subtitleMime(name, ""))
                    a.toast("已导入字幕")
                } catch (error: Exception) {
                    AppLog.w("SourceController", "load subtitle file failed", error)
                    a.notice("字幕无法读取，请选择 SRT、VTT、ASS 或 TTML 文件。")
                }
            }
            return
        }
        if ((request == 41 || request == 47) && result == Activity.RESULT_OK && data != null) {
            TvLocalSourceImporter.importSelection(a, data, request == 47)
        }
    }

    @JvmStatic
    fun pickLiveSource(a: MainActivity) {
        KinoSourceLiveImportDialogs.pickLiveSource(a)
    }

    @JvmStatic
    fun upsertCustomLiveSource(a: MainActivity, name: String, url: String) {
        KinoSourceLiveImportDialogs.upsertCustomLiveSource(a, name, url)
    }

    @JvmStatic
    fun showUdpxyDialog(a: MainActivity) {
        KinoSourceLiveImportDialogs.showUdpxyDialog(a)
    }

    @JvmStatic
    fun showEpgDialog(a: MainActivity) {
        KinoSourceLiveImportDialogs.showEpgDialog(a)
    }

    @JvmStatic
    fun showLiveImportDialog(a: MainActivity) {
        KinoSourceLiveImportDialogs.showLiveImportDialog(a)
    }

    @JvmStatic
    fun stripFileExtension(fileName: String?): String =
        KinoSourceLiveImportDialogs.stripFileExtension(fileName)

    @JvmStatic
    @Throws(Exception::class)
    fun importLiveFileBytesSync(a: MainActivity, fileName: String, rawBytes: ByteArray): String =
        KinoSourceLiveImportDialogs.importLiveFileBytesSync(a, fileName, rawBytes)

    @JvmStatic
    fun importLiveTextOrUrl(a: MainActivity, rawInput: String) {
        KinoSourceLiveImportDialogs.importLiveTextOrUrl(a, rawInput)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun mergeOrSaveConfig(a: MainActivity, incoming: Cms.Config?, origin: String?, merge: Boolean) {
        if (incoming == null) return
        SourceControllerConfigPersistence.mergeOrSaveConfig(a, incoming, origin, merge)
    }

    @JvmStatic
    fun pointerStoreFor(a: MainActivity): ConfigStore.PointerStore =
        SourceControllerConfigPersistence.pointerStoreFor(a)

    @JvmStatic
    @Throws(Exception::class)
    @JvmOverloads
    fun saveConfig(
        a: MainActivity,
        c: Cms.Config,
        origin: String?,
        appendToExisting: Boolean = false
    ) {
        if (appendToExisting) {
            SourceControllerConfigPersistence.saveConfig(a, c, origin, true)
        } else {
            SourceControllerConfigPersistence.saveConfig(a, c, origin)
        }
    }

    @JvmStatic
    fun configName(config: Cms.Config?): String =
        SourceControllerConfigPersistence.configName(config)

    @JvmStatic
    @Throws(Exception::class)
    fun rememberConfig(a: MainActivity, library: ConfigLibrary) {
        SourceControllerConfigPersistence.rememberConfig(a, library)
    }
}
