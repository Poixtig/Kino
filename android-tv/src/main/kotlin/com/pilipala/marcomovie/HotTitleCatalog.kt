/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/**
 * Fetches and caches recent trending Chinese & global movie/TV titles from Douban public
 * collections so initials/pinyin search immediately suggests up-to-date selectable Chinese titles.
 */
internal object HotTitleCatalog {
    private val RX_WHITESPACE = Pattern.compile("\\s+")
    private const val CACHE_TTL_MS = 12L * 60L * 60L * 1000L
    private const val STALE_CACHE_MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L
    private const val CACHE_FILE = "hot_titles_v1.json"
    private val COLLECTIONS =
        arrayOf(
            "tv_hot",
            "movie_hot_gaia",
            "movie_showing",
            "tv_domestic",
            "tv_american",
            "tv_animation",
            "show_hot",
        )

    @Volatile
    private var memoryCache: List<String> = emptyList()

    @Volatile
    private var lastLoadedMs: Long = 0L

    private val fetchInFlight = AtomicBoolean(false)

    @JvmStatic
    fun cachedTitles(): List<String> = memoryCache

    @JvmStatic
    fun parseDoubanCollectionJson(json: String?): List<String> {
        val out = ArrayList<String>()
        if (json == null || !json.trim().startsWith("{")) return out
        try {
            val root = JSONObject(json)
            val items = root.optJSONArray("subject_collection_items") ?: root.optJSONArray("items")
                ?: return out
            val seen = LinkedHashSet<String>()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val title = cleanHotTitle(item.optString("title", ""))
                if (title.isNotEmpty() && seen.add(title)) {
                    out.add(title)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun cleanHotTitle(raw: String?): String {
        if (raw == null) return ""
        val t = RX_WHITESPACE.matcher(raw.trim()).replaceAll(" ")
        return if (t.length in 2..40) t else ""
    }

    /**
     * Populates the public-space phonetic index with cached and/or freshly fetched recent trending
     * movie and TV titles. Strictly no-op in private mode.
     */
    @JvmStatic
    fun ensureLoadedAsync(a: MainActivity?, onUpdatedUi: Runnable?) {
        if (a == null || a.privateMode || a.isFinishing) return
        val now = System.currentTimeMillis()
        val cached = memoryCache
        if (cached.isNotEmpty() && (now - lastLoadedMs) < CACHE_TTL_MS) {
            applyToIndex(a, cached, onUpdatedUi)
            return
        }
        if (!fetchInFlight.compareAndSet(false, true)) return
        val cacheFile = File(a.cacheDir, CACHE_FILE)
        try {
            a.worker.execute {
                try {
                    // 0. Instant curated seed warm-up so first keystrokes always have trending titles
                    try {
                        val seeded = TvCuratedHome.peekOrSeed(a)
                        if (seeded != null) {
                            val seedTitles = ArrayList<String>()
                            for (v in seeded.hotDramas) {
                                if (v?.title != null) seedTitles.add(v.title)
                            }
                            for (v in seeded.hotMovies) {
                                if (v?.title != null) seedTitles.add(v.title)
                            }
                            if (seedTitles.isNotEmpty()) {
                                applyToIndex(a, seedTitles, null)
                            }
                        }
                    } catch (_: Exception) {
                    }
                    // 1. Fast disk cache warm-up (fresh or stale-while-revalidate)
                    val savedAtRef = longArrayOf(0L)
                    val disk = readDiskCache(cacheFile, now, savedAtRef)
                    if (disk.isNotEmpty()) {
                        val immutableDisk = Collections.unmodifiableList(disk)
                        memoryCache = immutableDisk
                        val fresh = savedAtRef[0] > 0L && (now - savedAtRef[0]) < CACHE_TTL_MS
                        lastLoadedMs = if (fresh) savedAtRef[0] else 0L
                        applyToIndex(a, immutableDisk, onUpdatedUi)
                        if (fresh) return@execute
                    }
                    // 2. Fetch live recent trending collections from Douban Rexxar
                    val merged = LinkedHashSet<String>()
                    for (col in COLLECTIONS) {
                        val url =
                            "https://m.douban.com/rexxar/api/v2/subject_collection/$col/items?start=0&count=50"
                        val body = httpGet(url, "https://m.douban.com/movie/")
                        for (t in parseDoubanCollectionJson(body)) {
                            merged.add(t)
                        }
                        if (merged.size >= 320) break
                    }
                    if (merged.isNotEmpty()) {
                        val fresh = ArrayList(merged)
                        val immutableFresh = Collections.unmodifiableList(fresh)
                        val loadedAt = System.currentTimeMillis()
                        memoryCache = immutableFresh
                        lastLoadedMs = loadedAt
                        writeDiskCache(cacheFile, fresh, loadedAt)
                        applyToIndex(a, immutableFresh, onUpdatedUi)
                    }
                } catch (_: Exception) {
                } finally {
                    fetchInFlight.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            fetchInFlight.set(false)
        }
    }

    private fun applyToIndex(a: MainActivity?, titles: List<String>?, onUpdatedUi: Runnable?) {
        if (a == null || a.privateMode || titles.isNullOrEmpty()) return
        try {
            a.phoneticWork.execute {
                try {
                    if (a.phonetic == null) {
                        a.phoneticReady.await(6, TimeUnit.SECONDS)
                    }
                    val idx = a.phonetic
                    if (idx != null && !a.privateMode) {
                        idx.learnHotTitles(titles)
                        if (onUpdatedUi != null) {
                            a.ui.post {
                                if (!a.isFinishing && !a.privateMode) {
                                    onUpdatedUi.run()
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun readDiskCache(file: File?, now: Long, savedAtOut: LongArray?): List<String> {
        val out = ArrayList<String>()
        if (file == null || !file.exists() || file.length() > 512 * 1024L) return out
        try {
            val bytes =
                FileInputStream(file).use { input ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        bos.write(buf, 0, n)
                    }
                    bos.toByteArray()
                }
            val obj = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val savedAt = obj.optLong("savedAt", 0L)
            if (savedAt <= 0L || (now - savedAt) >= STALE_CACHE_MAX_AGE_MS) return out
            if (savedAtOut != null && savedAtOut.isNotEmpty()) savedAtOut[0] = savedAt
            val arr = obj.optJSONArray("titles") ?: return out
            for (i in 0 until arr.length()) {
                val t = cleanHotTitle(arr.optString(i, ""))
                if (t.isNotEmpty()) out.add(t)
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun writeDiskCache(file: File?, titles: List<String>?, savedAt: Long) {
        if (file == null || titles.isNullOrEmpty()) return
        val tmp = File(file.parentFile, "${file.name}.tmp")
        try {
            val obj = JSONObject()
            obj.put("savedAt", savedAt)
            val arr = JSONArray()
            for (t in titles) arr.put(t)
            obj.put("titles", arr)
            FileOutputStream(tmp).use { fos ->
                fos.write(obj.toString().toByteArray(StandardCharsets.UTF_8))
            }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { fos ->
                    fos.write(obj.toString().toByteArray(StandardCharsets.UTF_8))
                }
                tmp.delete()
            }
        } catch (_: Exception) {
            tmp.delete()
        }
    }

    private fun httpGet(urlStr: String, referer: String?): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.40",
                )
                setRequestProperty("Accept", "application/json, */*")
                setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
                if (!referer.isNullOrEmpty()) {
                    setRequestProperty("Referer", referer)
                }
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (out.size() + n > 1024 * 1024) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
