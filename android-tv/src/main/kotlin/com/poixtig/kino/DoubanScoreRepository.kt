// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoArtworkRuntime
import com.poixtig.kino.core.KinoHttpClient
import com.poixtig.kino.scrape.KinoDoubanScoreParseAndCacheSupport
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * Throttled single-flight Douban rating cache and resolver for poster card grids.
 * Keeps memory bounded with an LRU map, persists atomically on disk, and isolates private-space
 * cards from both cache reads/writes and remote lookups.
 */
internal object DoubanScoreRepository {
    private const val CACHE_FILE = "douban-card-scores-v1.json"
    private const val MAX_CACHE_ENTRIES = 1600
    private const val HIT_TTL_MS = 14L * 24L * 3600L * 1000L
    private const val MISS_TTL_MS = 48L * 3600L * 1000L
    private const val MAX_CACHE_FILE_BYTES = 2 * 1024 * 1024
    private const val TAG_LOOKUP_KEY = 0x5F444253
    private const val TAG_BIND_TOKEN = 0x5F444254
    private const val TAG_SCOPE_TOKEN = 0x5F444255

    private val NEXT_BIND_TOKEN = AtomicInteger(1)
    private val NUMERIC_ID_RX = Pattern.compile("^\\d{5,12}$")
    private val MAIN_HANDLER = Handler(Looper.getMainLooper())

    class CacheEntry(
        @JvmField val score: Double,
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
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>): Boolean =
                size > MAX_CACHE_ENTRIES
        }

    private val DISK_LOAD_STARTED = AtomicBoolean(false)
    @Volatile private var lastDiskSaveMs: Long = 0L
    private val DISK_SAVE_SCHEDULED = AtomicBoolean(false)

    private class BadgeWaiter(
        host: KinoAppHost,
        badge: TextView,
        val bindToken: Int,
        val scopeToken: Int,
    ) {
        val hostRef = WeakReference(host)
        val badgeRef = WeakReference(badge)
        val activityGeneration: Int = host.hostGeneration
    }

    private val INFLIGHT = ConcurrentHashMap<String, CopyOnWriteArrayList<BadgeWaiter>>()

    @JvmStatic
    fun normalizeLookupKey(rawTitle: String?, rawYear: String?): String =
        KinoDoubanScoreParseAndCacheSupport.normalizeLookupKey(rawTitle, rawYear)

    @JvmStatic
    fun extractYear(raw: String?): String =
        KinoDoubanScoreParseAndCacheSupport.extractYear(raw)

    @JvmStatic
    fun extractImmediateScore(v: Cms.Video?): Double =
        KinoDoubanScoreParseAndCacheSupport.extractImmediateScore(v)

    @JvmStatic
    fun formatBadgeText(score: Double): String =
        KinoDoubanScoreParseAndCacheSupport.formatBadgeText(score)

    @JvmStatic
    fun seedScore(context: Context?, rawTitle: String?, rawYear: String?, score: Double) {
        if (score < 2.0 || score > 9.9) return
        val key = normalizeLookupKey(rawTitle, rawYear)
        if (key.isEmpty()) return
        ensureDiskLoadedAsync(context)
        val now = System.currentTimeMillis()
        synchronized(CACHE_LOCK) {
            CACHE[key] = CacheEntry(score, now)
            val sep = key.indexOf('#')
            if (sep > 0) {
                val bare = key.substring(0, sep)
                if (!CACHE.containsKey(bare)) CACHE[bare] = CacheEntry(score, now)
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
            val direct = CACHE[key]
            if (direct != null && !direct.isExpired(now)) return direct
            val sep = key.indexOf('#')
            if (sep > 0) {
                val bare = CACHE[key.substring(0, sep)]
                if (bare != null && bare.score >= 2.0 && !bare.isExpired(now)) return bare
            }
        }
        return null
    }

    @JvmStatic
    fun unbindBadge(badge: TextView?) {
        if (badge == null) return
        val prevKey = badge.getTag(TAG_LOOKUP_KEY)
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
        if (prevKey is String) {
            INFLIGHT[prevKey]?.let { waiters ->
                for (waiter in waiters) {
                    val tv = waiter.badgeRef.get()
                    if (tv == null || tv === badge) waiters.remove(waiter)
                }
            }
        }
    }

    @JvmStatic
    fun shouldAllowRemoteLookup(privateMode: Boolean): Boolean = !privateMode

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
    ): Boolean = KinoDoubanScoreParseAndCacheSupport.shouldDeliverToWaiter(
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

    @JvmStatic
    @JvmOverloads
    fun bindBadge(
        a: KinoAppHost?,
        badge: TextView?,
        video: Cms.Video?,
        scopeToken: Int = 0,
    ) {
        if (a == null || badge == null || video == null) return
        val title = video.title?.trim().orEmpty()
        if (title.isEmpty()) {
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

        var immediate = extractImmediateScore(video)
        if (immediate < 2.0 && !a.isPrivateMode) {
            val ratings = ImmersivePoster.extractImmediateRatings(video)
            if (ratings != null && ratings.douban >= 2.0) immediate = ratings.douban
        }
        if (immediate >= 2.0) {
            badge.text = formatBadgeText(immediate)
            badge.visibility = View.VISIBLE
            if (video.doubanScore.isNullOrEmpty()) {
                video.doubanScore = String.format(Locale.US, "%.1f", immediate)
            }
            if (!a.isPrivateMode) seedScore(a.asActivity(), title, video.year, immediate)
            return
        }

        if (!shouldAllowRemoteLookup(a.isPrivateMode)) {
            badge.visibility = View.GONE
            return
        }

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

        badge.visibility = View.GONE
        if (ImageLoader.isScopeCancelled(scopeToken)) return

        val waiter = BadgeWaiter(a, badge, bindToken, scopeToken)
        INFLIGHT[key]?.let { existing ->
            existing.add(waiter)
            return
        }
        val created = CopyOnWriteArrayList<BadgeWaiter>().apply { add(waiter) }
        INFLIGHT.putIfAbsent(key, created)?.let { existing ->
            existing.add(waiter)
            return
        }

        if (a.asActivity().isFinishing || a.asActivity().isDestroyed || ImageLoader.isScopeCancelled(scopeToken)) {
            INFLIGHT.remove(key, created)
            return
        }

        val appCtx = a.appContext
        val cleanTitle = TvSeriesScraper.cleanWorkTitle(title)
        val year = extractYear(video.year)
        val doubanId = video.doubanId?.trim().orEmpty()

        val task = Runnable {
            var score = 0.0
            try {
                score = fetchRemoteScore(cleanTitle, year, doubanId)
            } catch (_: Throwable) {
            } finally {
                val now = System.currentTimeMillis()
                synchronized(CACHE_LOCK) {
                    CACHE[key] = CacheEntry(score, now)
                    if (score >= 2.0) {
                        val sep = key.indexOf('#')
                        if (sep > 0) CACHE[key.substring(0, sep)] = CacheEntry(score, now)
                    }
                }
                scheduleDiskSave(appCtx)
                val targets = INFLIGHT.remove(key)
                if (score >= 2.0) {
                    video.doubanScore = String.format(Locale.US, "%.1f", score)
                }
                if (score >= 2.0 && !targets.isNullOrEmpty()) {
                    val label = formatBadgeText(score)
                    MAIN_HANDLER.post { deliverScoreToWaiters(targets, key, label) }
                }
            }
        }
        KinoArtworkRuntime.submitScoreFetch(key, task) { droppedKey -> INFLIGHT.remove(droppedKey) }
    }

    private fun deliverScoreToWaiters(
        targets: List<BadgeWaiter>,
        key: String,
        label: String,
    ) {
        for (target in targets) {
            val host = target.hostRef.get() ?: continue
            val tv = target.badgeRef.get() ?: continue
            val valid = shouldDeliverToWaiter(
                activityFinishing = host.asActivity().isFinishing || host.asActivity().isDestroyed,
                privateMode = host.isPrivateMode,
                currentActivityGeneration = host.hostGeneration,
                waiterActivityGeneration = target.activityGeneration,
                waiterBindToken = target.bindToken,
                waiterScopeToken = target.scopeToken,
                scopeCancelled = ImageLoader.isScopeCancelled(target.scopeToken),
                viewAttached = tv.isAttachedToWindow,
                viewLookupKey = tv.getTag(TAG_LOOKUP_KEY),
                expectedKey = key,
                viewBindToken = tv.getTag(TAG_BIND_TOKEN),
            )
            if (!valid) continue
            tv.text = label
            if (tv.visibility != View.VISIBLE) {
                tv.alpha = 0f
                tv.visibility = View.VISIBLE
                tv.animate().alpha(1f).setDuration(MotionTokens.DURATION_FAST_MS.toLong()).start()
            }
        }
    }

    private fun fetchRemoteScore(cleanTitle: String?, year: String?, doubanId: String?): Double {
        if (!doubanId.isNullOrEmpty() && NUMERIC_ID_RX.matcher(doubanId).matches()) {
            val direct = fetchSubjectScore(doubanId)
            if (direct >= 2.0) return direct
        }
        if (cleanTitle.isNullOrBlank()) return 0.0
        val core = TvSeriesScraper.normalizeCoreKey(cleanTitle)
        if (core.isEmpty()) return 0.0

        try {
            val q = if (!year.isNullOrEmpty()) "$cleanTitle $year" else cleanTitle
            val url = "https://m.douban.com/rexxar/api/v2/search/weixin?q=${URLEncoder.encode(q, "UTF-8")}&start=0&count=6"
            val score = parseRexxarSearchBestScore(httpGet(url, "https://m.douban.com/search/"), core, year)
            if (score >= 2.0) return score
        } catch (_: Exception) {
        }

        try {
            val url = "https://movie.douban.com/j/subject_suggest?q=${URLEncoder.encode(cleanTitle, "UTF-8")}"
            val body = httpGet(url, "https://movie.douban.com/")
            if (body.trim().startsWith("[")) {
                val arr = JSONArray(body)
                var matchedId = ""
                val limit = minOf(arr.length(), 6)
                for (i in 0 until limit) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val subId = obj.optString("id", "").trim()
                    if (subId.isEmpty() || !NUMERIC_ID_RX.matcher(subId).matches()) continue
                    val candCore = TvSeriesScraper.normalizeCoreKey(obj.optString("title", ""))
                    val titleMatch = candCore == core ||
                        (candCore.length >= 2 && (candCore.contains(core) || core.contains(candCore)))
                    if (!titleMatch) continue
                    val itemYear = extractYear(obj.optString("year", ""))
                    if (year.isNullOrEmpty() || itemYear.isEmpty() || year == itemYear) {
                        matchedId = subId
                        break
                    }
                    if (matchedId.isEmpty()) matchedId = subId
                }
                if (matchedId.isNotEmpty()) return fetchSubjectScore(matchedId)
            }
        } catch (_: Exception) {
        }
        return 0.0
    }

    @JvmStatic
    fun parseRexxarSearchBestScore(jsonBody: String?, targetCore: String?, year: String?): Double =
        KinoDoubanScoreParseAndCacheSupport.parseRexxarSearchBestScore(jsonBody, targetCore, year)

    private fun fetchSubjectScore(subjectId: String): Double {
        for (kind in arrayOf("movie", "tv")) {
            try {
                val body = httpGet(
                    "https://m.douban.com/rexxar/api/v2/$kind/$subjectId",
                    "https://m.douban.com/movie/subject/$subjectId/",
                )
                if (body.isBlank()) continue
                val value = JSONObject(body).optJSONObject("rating")?.optDouble("value", 0.0) ?: 0.0
                if (value in 2.0..9.9) return value
            } catch (_: Exception) {
            }
        }
        return 0.0
    }

    @Throws(Exception::class)
    private fun httpGet(url: String, referer: String?): String {
        val headers = LinkedHashMap<String, String>(3)
        headers["User-Agent"] =
            "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        if (!referer.isNullOrEmpty()) headers["Referer"] = referer
        headers["Accept"] = "application/json, text/plain, */*"
        val resp = KinoHttpClient.get(
            url = url,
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
                    val file = File(appCtx.filesDir, CACHE_FILE)
                    if (!file.exists() || !file.canRead() || file.length() > MAX_CACHE_FILE_BYTES) return@submitScoreDiskIo
                    val raw = FileInputStream(file).use { input ->
                        val out = ByteArrayOutputStream(minOf(file.length().toInt().coerceAtLeast(256), MAX_CACHE_FILE_BYTES))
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
                            if (!CACHE.containsKey(k)) CACHE[k] = v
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
    fun serializeCacheJson(source: Map<String, CacheEntry>): String =
        KinoDoubanScoreParseAndCacheSupport.serializeCacheJson(source)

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
                    val snapshot = synchronized(CACHE_LOCK) { LinkedHashMap(CACHE) }
                    val payload = serializeCacheJson(snapshot).toByteArray(StandardCharsets.UTF_8)
                    val target = File(appCtx.filesDir, CACHE_FILE)
                    val staging = File(appCtx.filesDir, "$CACHE_FILE.tmp")
                    FileOutputStream(staging).use { out ->
                        out.write(payload)
                        out.flush()
                    }
                    if (!staging.renameTo(target)) {
                        FileOutputStream(target).use { out ->
                            out.write(payload)
                            out.flush()
                        }
                        staging.delete()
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
