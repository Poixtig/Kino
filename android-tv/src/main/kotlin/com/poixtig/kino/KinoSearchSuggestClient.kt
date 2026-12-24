// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Lightweight concurrent online title-suggestion & hot-trending client (Douban + TMDB + iQIYI fallback)
 * for TV global search.
 * Uses a 128-entry in-memory LRU cache, 15-minute hot-word cache, and strict shared 1.8s deadline
 * so remote typing stays responsive even on rapid keystrokes.
 */
internal object KinoSearchSuggestClient {
    private const val CONNECT_TIMEOUT_MS = 1400
    private const val READ_TIMEOUT_MS = 1600
    private const val RACE_WAIT_MS = 1800L
    private const val HOT_CACHE_TTL_MS = 15L * 60L * 1000L
    private val CACHE = LruCache<String, List<String>>(128)
    private val POOL = createPool()

    @Volatile
    private var cachedHotTitles: List<String> = emptyList()

    @Volatile
    private var cachedHotAtMs: Long = 0L

    private fun createPool(): ThreadPoolExecutor {
        val exec = ThreadPoolExecutor(
            2,
            6,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(12),
            ThreadFactory { r -> Thread(r, "kino-suggest").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardOldestPolicy(),
        )
        exec.allowCoreThreadTimeOut(true)
        return exec
    }

    @JvmStatic
    fun fetch(rawQuery: String?, limit: Int): List<String> = fetch(null, rawQuery, limit)

    @JvmStatic
    fun fetch(ctx: Context?, rawQuery: String?, limit: Int): List<String> {
        if (rawQuery == null) return emptyList()
        val q = rawQuery.trim()
        if (q.isEmpty() || q.length > 40) return emptyList()
        val cap = limit.coerceIn(1, 12)
        val hasTmdb = ctx != null && TvTmdbArtworkClient.hasValidApiKey(ctx)
        val cacheKey = (if (hasTmdb) "t:" else "d:") + q.lowercase(Locale.ROOT)
        CACHE.get(cacheKey)?.let { return copyCapped(it, cap) }

        var doubanFuture: Future<List<String>>? = null
        var tmdbFuture: Future<List<String>>? = null
        var iqiyiFuture: Future<List<String>>? = null
        try {
            doubanFuture = POOL.submit(Callable { fetchDoubanSuggest(q) })
            if (hasTmdb) {
                tmdbFuture = POOL.submit(Callable { fetchTmdbSuggest(ctx, q) })
            }
            iqiyiFuture = POOL.submit(Callable { fetchIqiyi(q) })
        } catch (_: Exception) {
            // Bounded pool rejected under extreme burst; return partial or empty safely.
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RACE_WAIT_MS)
        val merged = LinkedHashSet<String>()
        collect(doubanFuture, deadlineNs, merged)
        collect(tmdbFuture, deadlineNs, merged)
        collect(iqiyiFuture, deadlineNs, merged)
        val out = ArrayList(merged)
        if (out.isNotEmpty()) {
            CACHE.put(cacheKey, Collections.unmodifiableList(out))
        }
        return copyCapped(out, cap)
    }

    /**
     * Fetches hot/trending movie & TV titles concurrently from Douban and TMDB (if configured),
     * cached in memory for 15 minutes.
     */
    @JvmStatic
    fun fetchHotTrending(ctx: Context?, limit: Int = 12): List<String> {
        val cap = limit.coerceIn(1, 16)
        val now = SystemClock.uptimeMillis()
        val existing = cachedHotTitles
        if (existing.isNotEmpty() && now - cachedHotAtMs in 0L..HOT_CACHE_TTL_MS) {
            return copyCapped(existing, cap)
        }
        val hasTmdb = ctx != null && TvTmdbArtworkClient.hasValidApiKey(ctx)
        var doubanTvFuture: Future<List<String>>? = null
        var doubanMovieFuture: Future<List<String>>? = null
        var tmdbTrendFuture: Future<List<String>>? = null
        try {
            doubanTvFuture = POOL.submit(Callable { fetchDoubanHot("tv") })
            doubanMovieFuture = POOL.submit(Callable { fetchDoubanHot("movie") })
            if (hasTmdb) {
                tmdbTrendFuture = POOL.submit(Callable { fetchTmdbTrending(ctx) })
            }
        } catch (_: Exception) {
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2600L)
        val merged = LinkedHashSet<String>()
        collect(doubanTvFuture, deadlineNs, merged)
        collect(tmdbTrendFuture, deadlineNs, merged)
        collect(doubanMovieFuture, deadlineNs, merged)
        val out = ArrayList(merged)
        if (out.isNotEmpty()) {
            cachedHotTitles = Collections.unmodifiableList(out)
            cachedHotAtMs = SystemClock.uptimeMillis()
        }
        return copyCapped(out, cap)
    }

    private fun copyCapped(src: List<String>?, cap: Int): List<String> {
        if (src.isNullOrEmpty()) return emptyList()
        return ArrayList(src.subList(0, minOf(src.size, cap)))
    }

    private fun collect(f: Future<List<String>>?, deadlineNs: Long, out: LinkedHashSet<String>) {
        if (f == null) return
        try {
            val remNs = deadlineNs - System.nanoTime()
            val items =
                if (remNs <= 0L) {
                    if (f.isDone) f.get(1L, TimeUnit.MILLISECONDS) else null
                } else {
                    f.get(remNs, TimeUnit.NANOSECONDS)
                }
            if (items == null) {
                f.cancel(true)
                return
            }
            for (s in items) {
                val clean = s.trim()
                if (clean.isNotEmpty() && clean.length <= 28) {
                    out.add(clean)
                }
            }
        } catch (_: InterruptedException) {
            f.cancel(true)
            Thread.currentThread().interrupt()
        } catch (_: Exception) {
            f.cancel(true)
        }
    }

    private fun fetchIqiyi(query: String): List<String> = try {
        val url = "https://suggest.video.iqiyi.com/?if=mobile&key=${URLEncoder.encode(query, StandardCharsets.UTF_8.name())}"
        val body = httpGet(url)
        if (body.isEmpty()) emptyList()
        else {
            val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
            val list = ArrayList<String>()
            var i = 0
            while (i < arr.length() && list.size < 8) {
                val name = arr.optJSONObject(i)?.optString("name", "")?.trim().orEmpty()
                if (name.isNotEmpty()) list.add(name)
                i++
            }
            list
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun fetchDoubanSuggest(query: String): List<String> = try {
        val url = "https://movie.douban.com/j/subject_suggest?q=${URLEncoder.encode(query, StandardCharsets.UTF_8.name())}"
        val body = httpGet(url, referer = "https://movie.douban.com/")
        if (body.isEmpty()) emptyList()
        else {
            val arr = JSONArray(body)
            val list = ArrayList<String>()
            var i = 0
            while (i < arr.length() && list.size < 8) {
                val title = arr.optJSONObject(i)?.optString("title", "")?.trim().orEmpty()
                if (title.isNotEmpty()) list.add(title)
                i++
            }
            list
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun fetchDoubanHot(type: String): List<String> = try {
        val url = "https://movie.douban.com/j/search_subjects?type=$type&tag=%E7%83%AD%E9%97%A8&page_limit=10&page_start=0"
        val body = httpGet(url, referer = "https://movie.douban.com/")
        if (body.isEmpty()) emptyList()
        else {
            val arr = JSONObject(body).optJSONArray("subjects") ?: return emptyList()
            val list = ArrayList<String>()
            var i = 0
            while (i < arr.length() && list.size < 8) {
                val title = arr.optJSONObject(i)?.optString("title", "")?.trim().orEmpty()
                if (title.isNotEmpty()) list.add(title)
                i++
            }
            list
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun fetchTmdbSuggest(ctx: Context?, query: String): List<String> {
        if (ctx == null) return emptyList()
        val key = TvTmdbArtworkClient.getApiKey(ctx)
        if (key.length < 16) return emptyList()
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val base = TvTmdbArtworkClient.getApiBaseUrl(ctx).trimEnd('/')
        val isBearer = key.startsWith("eyJ") || key.length > 48
        val urlStr = if (isBearer) {
            "$base/3/search/multi?language=zh-CN&include_adult=false&query=$encoded"
        } else {
            "$base/3/search/multi?api_key=$key&language=zh-CN&include_adult=false&query=$encoded"
        }
        return parseTmdbResults(httpGetTmdb(urlStr, if (isBearer) key else null))
    }

    private fun fetchTmdbTrending(ctx: Context?): List<String> {
        if (ctx == null) return emptyList()
        val key = TvTmdbArtworkClient.getApiKey(ctx)
        if (key.length < 16) return emptyList()
        val base = TvTmdbArtworkClient.getApiBaseUrl(ctx).trimEnd('/')
        val isBearer = key.startsWith("eyJ") || key.length > 48
        val urlStr = if (isBearer) {
            "$base/3/trending/all/week?language=zh-CN"
        } else {
            "$base/3/trending/all/week?api_key=$key&language=zh-CN"
        }
        return parseTmdbResults(httpGetTmdb(urlStr, if (isBearer) key else null))
    }

    private fun parseTmdbResults(body: String): List<String> = try {
        if (body.isEmpty()) emptyList()
        else {
            val arr = JSONObject(body).optJSONArray("results") ?: return emptyList()
            val list = ArrayList<String>()
            var i = 0
            while (i < arr.length() && list.size < 8) {
                val obj = arr.optJSONObject(i)
                val mediaType = obj?.optString("media_type", "") ?: ""
                if (mediaType != "person") {
                    val title = obj?.optString("title", "")?.trim().orEmpty()
                        .ifEmpty { obj?.optString("name", "")?.trim().orEmpty() }
                    if (title.isNotEmpty()) list.add(title)
                }
                i++
            }
            list
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun httpGetTmdb(urlStr: String, bearerToken: String?): String = try {
        val u = URL(urlStr)
        val conn = if (TvTmdbArtworkClient.shouldUseDohForHost(u.host)) {
            TvTmdbArtworkClient.openDohConnection(u, true, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        } else {
            (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
        }
        conn.setRequestProperty("Accept", "application/json")
        if (!bearerToken.isNullOrEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer $bearerToken")
        }
        readConnectionBody(conn)
    } catch (_: Exception) {
        ""
    }

    @Throws(Exception::class)
    private fun httpGet(urlStr: String, referer: String? = null): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36",
            )
            setRequestProperty("Accept", "application/json,text/plain,*/*")
            if (!referer.isNullOrEmpty()) {
                setRequestProperty("Referer", referer)
            }
        }
        return readConnectionBody(conn)
    }

    private fun readConnectionBody(conn: HttpURLConnection): String = try {
        if (conn.responseCode != 200) ""
        else conn.inputStream.use { stream ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (total < 128 * 1024) {
                val n = stream.read(buf)
                if (n <= 0) break
                bos.write(buf, 0, n)
                total += n
            }
            bos.toString(StandardCharsets.UTF_8.name())
        }
    } finally {
        conn.disconnect()
    }
}
