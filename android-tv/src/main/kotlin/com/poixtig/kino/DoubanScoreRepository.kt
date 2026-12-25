// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.scrape.KinoDoubanScoreParseAndCacheSupport

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import com.poixtig.kino.core.KinoArtworkRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import com.poixtig.kino.core.KinoHttpClient
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

/**
 * Lightweight, throttled, persistent Douban rating cache & resolver dedicated to poster card grids
 * (Home, Library "片库", and Search "搜索"). Avoids Rotten Tomatoes scraping and protects detail-page
 * rating pools while ensuring every eligible show/movie card displays a crisp Douban rating badge.
 */
internal object DoubanScoreRepository {
    private const val CACHE_FILE = "douban-card-scores-v1.json"
    private const val MAX_CACHE_ENTRIES = 1600
    private const val HIT_TTL_MS = 14L * 24 * 3600 * 1000L
    private const val MISS_TTL_MS = 48L * 3600 * 1000L
    private const val MAX_CACHE_FILE_BYTES = 2 * 1024 * 1024
    private const val TAG_LOOKUP_KEY = 0x5f444253 // "DBS"
    private const val TAG_BIND_TOKEN = 0x5f444254 // "DBT"
    private const val TAG_SCOPE_TOKEN = 0x5f444255 // "DBU"
    private val NEXT_BIND_TOKEN = AtomicInteger(1)
    private val NUMERIC_ID_PATTERN = Pattern.compile("^\\d{5,12}$")
    private val MAIN_HANDLER = Handler(Looper.getMainLooper())

    class CacheEntry(
        @JvmField val score: Double, // 0.0 means negative miss
        @JvmField val updatedAtMs: Long,
    ) {
        fun isExpired(nowMs: Long): Boolean {
            val ttl = if (score >= 2.0) HIT_TTL_MS else MISS_TTL_MS
            return (nowMs - updatedAtMs) > ttl
        }
    }

    private val CACHE_LOCK = Any()
    private val CACHE: LinkedHashMap<String, CacheEntry> =
        object : LinkedHashMap<String, CacheEntry>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>): Boolean {
                return size > MAX_CACHE_ENTRIES
            }
        }
    private val DISK_LOAD_STARTED = AtomicBoolean(false)
    @Volatile private var lastDiskSaveMs: Long = 0L
    private val DISK_SAVE_SCHEDULED = AtomicBoolean(false)

    private class BadgeWaiter(
        host: com.poixtig.kino.core.KinoAppHost,
        badge: TextView,
        val bindToken: Int,
        val scopeToken: Int,
    ) {
        val hostRef = WeakReference(host)
        val badgeRef = WeakReference(badge)
        val activityGeneration: Int = host.hostGeneration
    }

    private val INFLIGHT = ConcurrentHashMap<String, CopyOnWriteArrayList<BadgeWaiter>>()

    private class FetchTask(val key: String, private val body: Runnable) : Runnable {
        override fun run() {
            body.run()
        }
    }

    @JvmStatic
    fun normalizeLookupKey(rawTitle: String?, rawYear: String?): String {
        return KinoDoubanScoreParseAndCacheSupport.normalizeLookupKey(rawTitle, rawYear)
    }

    @JvmStatic
    fun extractYear(raw: String?): String {
        return KinoDoubanScoreParseAndCacheSupport.extractYear(raw)
    }

    @JvmStatic
    fun extractImmediateScore(v: Cms.Video?): Double {
        return KinoDoubanScoreParseAndCacheSupport.extractImmediateScore(v)
    }

    @JvmStatic
    fun formatBadgeText(score: Double): String {
        return KinoDoubanScoreParseAndCacheSupport.formatBadgeText(score)
    }

    @JvmStatic
    fun seedScore(context: Context?, rawTitle: String?, rawYear: String?, score: Double) {
        if (score < 2.0 || score > 9.9) return
        val key = normalizeLookupKey(rawTitle, rawYear)
        if (key.isEmpty()) return
        ensureDiskLoadedAsync(context)
        val now = System.currentTimeMillis()
        synchronized(CACHE_LOCK) {
            CACHE[key] = CacheEntry(score, now)
            val hashIdx = key.indexOf('#')
            val bareKey = if (hashIdx >= 0) key.substring(0, hashIdx) else ""
            if (bareKey.isNotEmpty() && !CACHE.containsKey(bareKey)) {
                CACHE[bareKey] = CacheEntry(score, now)
            }
        }
        scheduleDiskSave(context)
    }

    @JvmStatic
    fun getCached(context: Context?, key: String?): CacheEntry? {
        if (key.isNullOrEmpty()) return null
        ensureDiskLoadedAsync(context)
        val now = System.currentTimeMillis()
        synchronized(CACHE_LOCK) {
            val hit = CACHE[key]
            if (hit != null && !hit.isExpired(now)) return hit
            val hash = key.indexOf('#')
            if (hash > 0) {
                val bare = CACHE[key.substring(0, hash)]
                if (bare != null && bare.score >= 2.0 && !bare.isExpired(now)) return bare
            }
        }
        return null
    }

    /**
     * Unbinds a badge [TextView] from any pending or previous Douban score lookup. Leaves
     * `badge.getTag()` (`"card-douban-score"`) intact for view discovery.
     */
    @JvmStatic
    fun unbindBadge(badge: TextView?) {
        if (badge == null) return
        val oldKey = badge.getTag(TAG_LOOKUP_KEY)
        badge.setTag(TAG_LOOKUP_KEY, null)
        badge.setTag(TAG_BIND_TOKEN, null)
        badge.setTag(TAG_SCOPE_TOKEN, null)
        try {
            badge.animate().cancel()
        } catch (_: Throwable) {
        }
        badge.alpha = 1f
        badge.text = ""
        badge.visibility = View.GONE
        if (oldKey is String) {
            val waiters = INFLIGHT[oldKey]
            if (waiters != null) {
                for (waiter in waiters) {
                    val tv = waiter.badgeRef.get()
                    if (tv == null || tv === badge) {
                        waiters.remove(waiter)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun shouldAllowRemoteLookup(privateMode: Boolean): Boolean = !privateMode

    /**
     * Validates an individual single-flight waiter against its own page generation, artwork scope,
     * attachment state, lookup key, and bind token so a stale page leaving never blocks a newer
     * page's card for the same title from receiving the completed Douban score.
     */
    @JvmStatic
    fun shouldDeliverToWaiter(
        activityFinishing: Boolean,
        privateMode: Boolean,
        currentActivityGeneration: Int,
        waiterActivityGeneration: Int,
        waiterBindToken: Int,
        @Suppress("UNUSED_PARAMETER") waiterScopeToken: Int,
        scopeCancelled: Boolean,
        viewAttached: Boolean,
        viewLookupKey: Any?,
        expectedKey: String?,
        viewBindToken: Any?,
    ): Boolean {
        return KinoDoubanScoreParseAndCacheSupport.shouldDeliverToWaiter(
            activityFinishing,
            privateMode,
            currentActivityGeneration,
            waiterActivityGeneration,
            waiterBindToken,
            scopeCancelled,
            viewAttached,
            viewLookupKey,
            expectedKey,
            viewBindToken,
        )
    }

    /**
     * Binds a poster card's Douban badge [TextView] to a [Cms.Video]. Displays known or cached
     * scores synchronously in 0ms; otherwise queues a throttled background Douban lookup and
     * populates the badge safely if the card is still attached and bound to the same video.
     */
    @JvmStatic
    @JvmOverloads
    fun bindBadge(
        a: com.poixtig.kino.core.KinoAppHost?,
        badge: TextView?,
        video: Cms.Video?,
        scopeToken: Int = 0,
    ) {
        if (a == null || badge == null || video == null) return
        val title = video.title
        if (title == null || title.trim().isEmpty()) {
            unbindBadge(badge)
            return
        }
        val key = normalizeLookupKey(title, video.year)
        if (key.isEmpty()) {
            unbindBadge(badge)
            return
        }
        val bindToken = NEXT_BIND_TOKEN.incrementAndGet()
        badge.setTag(TAG_LOOKUP_KEY, key)
        badge.setTag(TAG_BIND_TOKEN, bindToken)
        badge.setTag(TAG_SCOPE_TOKEN, scopeToken)

        // 1. Immediate score from CMS payload / remarks / ImmersivePoster memory cache
        var immediate = extractImmediateScore(video)
        if (immediate < 2.0 && !a.isPrivateMode) {
            val ir = ImmersivePoster.extractImmediateRatings(video)
            if (ir != null && ir.douban >= 2.0) immediate = ir.douban
        }
        if (immediate >= 2.0) {
            badge.text = formatBadgeText(immediate)
            badge.visibility = View.VISIBLE
            if (video.doubanScore.isNullOrEmpty()) {
                video.doubanScore = String.format(Locale.US, "%.1f", immediate)
            }
            if (!a.isPrivateMode) {
                seedScore(a.asActivity(), title, video.year, immediate)
            }
            return
        }

        // Private space cards never touch public rating caches or emit remote Douban lookups.
        if (!shouldAllowRemoteLookup(a.isPrivateMode)) {
            badge.visibility = View.GONE
            return
        }

        // 2. Check our persistent disk/memory card cache
        val cached = getCached(a.asActivity(), key)
        if (cached != null) {
            if (cached.score >= 2.0) {
                badge.text = formatBadgeText(cached.score)
                badge.visibility = View.VISIBLE
                video.doubanScore = String.format(Locale.US, "%.1f", cached.score)
            } else {
                badge.visibility = View.GONE
            }
            return
        }

        // 3. Throttled single-flight async lookup
        badge.visibility = View.GONE
        if (ImageLoader.isScopeCancelled(scopeToken)) return
        val appCtx = a.appContext
        val cleanTitle = TvSeriesScraper.cleanWorkTitle(title)
        val year = extractYear(video.year)
        val doubanId = video.doubanId?.trim() ?: ""

        val waiter = BadgeWaiter(a, badge, bindToken, scopeToken)
        val waiters = INFLIGHT[key]
        if (waiters != null) {
            waiters.add(waiter)
            return
        }
        val created = CopyOnWriteArrayList<BadgeWaiter>()
        created.add(waiter)
        val existing = INFLIGHT.putIfAbsent(key, created)
        if (existing != null) {
            existing.add(waiter)
            return
        }

        val task =
            FetchTask(
                key,
                Runnable {
                    var resolved = 0.0
                    try {
                        resolved = fetchRemoteDoubanScore(cleanTitle, year, doubanId)
                    } catch (_: Throwable) {
                    } finally {
                        val now = System.currentTimeMillis()
                        synchronized(CACHE_LOCK) {
                            CACHE[key] = CacheEntry(resolved, now)
                            if (resolved >= 2.0) {
                                val hash = key.indexOf('#')
                                if (hash > 0) {
                                    CACHE[key.substring(0, hash)] = CacheEntry(resolved, now)
                                }
                            }
                        }
                        scheduleDiskSave(appCtx)
                        val finalScore = resolved
                        val targets = INFLIGHT.remove(key)
                        if (finalScore >= 2.0) {
                            video.doubanScore = String.format(Locale.US, "%.1f", finalScore)
                        }
                        if (finalScore >= 2.0 && !targets.isNullOrEmpty()) {
                            val label = formatBadgeText(finalScore)
                            MAIN_HANDLER.post {
                                for (target in targets) {
                                    val host = target.hostRef.get()
                                    val tv = target.badgeRef.get()
                                    if (host == null || tv == null) continue
                                    val scopeCancelled =
                                        ImageLoader.isScopeCancelled(target.scopeToken)
                                    if (!shouldDeliverToWaiter(
                                            host.asActivity().isFinishing,
                                            host.isPrivateMode,
                                            host.hostGeneration,
                                            target.activityGeneration,
                                            target.bindToken,
                                            target.scopeToken,
                                            scopeCancelled,
                                            tv.isAttachedToWindow,
                                            tv.getTag(TAG_LOOKUP_KEY),
                                            key,
                                            tv.getTag(TAG_BIND_TOKEN),
                                        )
                                    ) {
                                        continue
                                    }
                                    tv.text = label
                                    if (tv.visibility != View.VISIBLE) {
                                        tv.alpha = 0f
                                        tv.visibility = View.VISIBLE
                                        tv.animate().alpha(1f).setDuration(150).start()
                                    }
                                }
                            }
                        }
                    }
                },
            )
        if (a.asActivity().isFinishing || ImageLoader.isScopeCancelled(scopeToken)) {
            INFLIGHT.remove(key, created)
            return
        }
        KinoArtworkRuntime.submitScoreFetch(task.key, task) { droppedKey ->
            INFLIGHT.remove(droppedKey)
        }
    }

    private fun fetchRemoteDoubanScore(cleanTitle: String?, year: String?, doubanId: String?): Double {
        if (!doubanId.isNullOrEmpty() && NUMERIC_ID_PATTERN.matcher(doubanId).matches()) {
            val byId = fetchScoreBySubjectId(doubanId)
            if (byId >= 2.0) return byId
        }
        if (cleanTitle == null || cleanTitle.trim().isEmpty()) return 0.0
        val targetCore = TvSeriesScraper.normalizeCoreKey(cleanTitle)
        if (targetCore.isEmpty()) return 0.0

        // Fast path: Douban Rexxar search JSON (returns rating.value directly in 1 round-trip!)
        try {
            val query = if (!year.isNullOrEmpty()) "$cleanTitle $year" else cleanTitle
            val url =
                "https://m.douban.com/rexxar/api/v2/search/weixin?q=" +
                    URLEncoder.encode(query, "UTF-8") +
                    "&start=0&count=6"
            val body = httpGet(url, "https://m.douban.com/search/")
            val best = parseRexxarSearchBestScore(body, targetCore, year)
            if (best >= 2.0) return best
        } catch (_: Exception) {
        }

        // Secondary fallback: subject_suggest -> single subject rating fetch
        try {
            val url =
                "https://movie.douban.com/j/subject_suggest?q=" +
                    URLEncoder.encode(cleanTitle, "UTF-8")
            val body = httpGet(url, "https://movie.douban.com/")
            if (body.trim().startsWith("[")) {
                val arr = JSONArray(body)
                var matchedId = ""
                val limit = minOf(arr.length(), 6)
                for (i in 0 until limit) {
                    val o = arr.optJSONObject(i) ?: continue
                    val title = o.optString("title", "")
                    val subId = o.optString("id", "").trim()
                    val itemYear = extractYear(o.optString("year", ""))
                    if (subId.isEmpty() || !NUMERIC_ID_PATTERN.matcher(subId).matches()) continue
                    val candCore = TvSeriesScraper.normalizeCoreKey(title)
                    if (candCore == targetCore ||
                        (candCore.length >= 2 &&
                            (candCore.contains(targetCore) || targetCore.contains(candCore)))
                    ) {
                        if (year.isNullOrEmpty() || itemYear.isEmpty() || year == itemYear) {
                            matchedId = subId
                            break
                        }
                        if (matchedId.isEmpty()) matchedId = subId
                    }
                }
                if (matchedId.isNotEmpty()) {
                    return fetchScoreBySubjectId(matchedId)
                }
            }
        } catch (_: Exception) {
        }
        return 0.0
    }

    @JvmStatic
    fun parseRexxarSearchBestScore(jsonBody: String?, targetCore: String?, year: String?): Double {
        return KinoDoubanScoreParseAndCacheSupport.parseRexxarSearchBestScore(
            jsonBody,
            targetCore,
            year,
        )
    }

    private fun fetchScoreBySubjectId(subjectId: String): Double {
        for (kind in arrayOf("movie", "tv")) {
            try {
                val url = "https://m.douban.com/rexxar/api/v2/$kind/$subjectId"
                val body = httpGet(url, "https://m.douban.com/movie/subject/$subjectId/")
                if (body.trim().isEmpty()) continue
                val obj = JSONObject(body)
                val rating = obj.optJSONObject("rating")
                if (rating != null) {
                    val v = rating.optDouble("value", 0.0)
                    if (v >= 2.0 && v <= 9.9) return v
                }
            } catch (_: Exception) {
            }
        }
        return 0.0
    }

    @Throws(Exception::class)
    private fun httpGet(urlStr: String, referer: String?): String {
        val headers = LinkedHashMap<String, String>(3)
        headers["User-Agent"] =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        if (!referer.isNullOrEmpty()) {
            headers["Referer"] = referer
        }
        headers["Accept"] = "application/json, text/plain, */*"
        val resp = KinoHttpClient.get(
            url = urlStr,
            headers = headers,
            connectMs = 4500,
            readMs = 5000,
            maxBytes = 256 * 1024,
        )
        return if (resp.code == 200) resp.bodyString() else ""
    }

    private fun ensureDiskLoadedAsync(context: Context?) {
        if (context == null || !DISK_LOAD_STARTED.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: return
        KinoArtworkRuntime.submitScoreDiskIo(
            {
                try {
                    val f = File(appCtx.filesDir, CACHE_FILE)
                    if (!f.exists() || !f.canRead() || f.length() > MAX_CACHE_FILE_BYTES) return@submitScoreDiskIo
                    val raw =
                        FileInputStream(f).use { input ->
                            val out = ByteArrayOutputStream(minOf(f.length().toInt().coerceAtLeast(256), MAX_CACHE_FILE_BYTES))
                            val buf = ByteArray(8192)
                            var total = 0
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                total += n
                                if (total > MAX_CACHE_FILE_BYTES) return@submitScoreDiskIo
                                out.write(buf, 0, n)
                            }
                            if (total == 0) return@submitScoreDiskIo
                            String(out.toByteArray(), StandardCharsets.UTF_8)
                        }
                    val parsed = LinkedHashMap<String, CacheEntry>()
                    parseCacheJsonInto(raw, parsed)
                    if (parsed.isEmpty()) return@submitScoreDiskIo
                    synchronized(CACHE_LOCK) {
                        for ((k, v) in parsed) {
                            if (!CACHE.containsKey(k)) {
                                CACHE[k] = v
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            },
            null,
        )
    }

    @JvmStatic
    fun parseCacheJsonInto(raw: String?, target: MutableMap<String, CacheEntry>) {
        KinoDoubanScoreParseAndCacheSupport.parseCacheJsonInto(raw, target)
    }

    @JvmStatic
    fun serializeCacheJson(source: Map<String, CacheEntry>): String {
        return KinoDoubanScoreParseAndCacheSupport.serializeCacheJson(source)
    }

    private fun scheduleDiskSave(context: Context?) {
        if (context == null) return
        val now = System.currentTimeMillis()
        if (now - lastDiskSaveMs < 4000L && DISK_SAVE_SCHEDULED.get()) return
        if (!DISK_SAVE_SCHEDULED.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        if (appCtx == null) {
            DISK_SAVE_SCHEDULED.set(false)
            return
        }
        KinoArtworkRuntime.submitScoreDiskIo(
            {
                try {
                    val snapshot: Map<String, CacheEntry> =
                        synchronized(CACHE_LOCK) { LinkedHashMap(CACHE) }
                    val payload = serializeCacheJson(snapshot)
                    val payloadBytes = payload.toByteArray(StandardCharsets.UTF_8)
                    val target = File(appCtx.filesDir, CACHE_FILE)
                    val tmp = File(appCtx.filesDir, "$CACHE_FILE.tmp")
                    FileOutputStream(tmp).use { out ->
                        out.write(payloadBytes)
                        out.flush()
                    }
                    if (!tmp.renameTo(target)) {
                        FileOutputStream(target).use { out ->
                            out.write(payloadBytes)
                            out.flush()
                        }
                        tmp.delete()
                    }
                    lastDiskSaveMs = System.currentTimeMillis()
                } catch (_: Throwable) {
                } finally {
                    DISK_SAVE_SCHEDULED.set(false)
                }
            },
            { DISK_SAVE_SCHEDULED.set(false) },
        )
    }
}
