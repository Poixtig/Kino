// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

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
 * Lightweight concurrent online title-suggestion client (iQIYI + Douban) for TV global search.
 * Uses a 128-entry in-memory LRU cache and strict shared 1.8s deadline so remote typing stays
 * responsive even on rapid keystrokes.
 */
internal object KinoSearchSuggestClient {
    private const val CONNECT_TIMEOUT_MS = 1400
    private const val READ_TIMEOUT_MS = 1600
    private const val RACE_WAIT_MS = 1800L
    private val CACHE = LruCache<String, List<String>>(128)
    private val POOL = createPool()

    private fun createPool(): ThreadPoolExecutor {
        val exec = ThreadPoolExecutor(
            2,
            4,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(8),
            ThreadFactory { r -> Thread(r, "kino-suggest").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardOldestPolicy(),
        )
        exec.allowCoreThreadTimeOut(true)
        return exec
    }

    @JvmStatic
    fun fetch(rawQuery: String?, limit: Int): List<String> {
        if (rawQuery == null) return emptyList()
        val q = rawQuery.trim()
        if (q.isEmpty() || q.length > 40) return emptyList()
        val cap = limit.coerceIn(1, 12)
        val cacheKey = q.lowercase(Locale.ROOT)
        CACHE.get(cacheKey)?.let { return copyCapped(it, cap) }

        var iqiyiFuture: Future<List<String>>? = null
        var doubanFuture: Future<List<String>>? = null
        try {
            iqiyiFuture = POOL.submit(Callable { fetchIqiyi(q) })
            doubanFuture = POOL.submit(Callable { fetchDouban(q) })
        } catch (_: Exception) {
            // Bounded pool rejected under extreme burst; return partial or empty safely.
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RACE_WAIT_MS)
        val merged = LinkedHashSet<String>()
        collect(iqiyiFuture, deadlineNs, merged)
        collect(doubanFuture, deadlineNs, merged)
        val out = ArrayList(merged)
        if (out.isNotEmpty()) {
            CACHE.put(cacheKey, Collections.unmodifiableList(out))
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
                if (clean.isNotEmpty() && clean.length <= 48) {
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

    private fun fetchDouban(query: String): List<String> = try {
        val url = "https://movie.douban.com/j/subject_suggest?q=${URLEncoder.encode(query, StandardCharsets.UTF_8.name())}"
        val body = httpGet(url)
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

    @Throws(Exception::class)
    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36",
            )
            setRequestProperty("Accept", "application/json,text/plain,*/*")
        }
        return try {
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
}
