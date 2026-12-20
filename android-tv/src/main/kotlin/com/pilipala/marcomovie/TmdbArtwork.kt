/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

/** TV-only, optional TMDB artwork lookup. Credentials are never attached to image requests. */
internal object TmdbArtwork {
    private val RX_HEX32 = Pattern.compile("(?i)[a-f0-9]{32}")
    private val RX_JWT = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
    private val RX_IMG_PATH = Pattern.compile("/[a-zA-Z0-9_-]{1,100}\\.(jpg|png|webp)")
    private const val KEY = "tmdb_read_credential"
    private const val API_PRIMARY = "https://api.themoviedb.org/3"
    private const val API_ALTERNATE = "https://api.tmdb.org/3"
    private const val KEY_ALTERNATE = "prefer_alternate_api"

    private val cache: MutableMap<String, Images> =
        object : LinkedHashMap<String, Images>(48, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Images>): Boolean = size > 48
        }

    @Volatile
    private var retryAfter: Long = 0L

    private fun storage(c: Context): SharedPreferences =
        c.getSharedPreferences("tv_artwork_credentials", Context.MODE_PRIVATE)

    @JvmStatic
    fun configured(c: Context): Boolean = storage(c).contains(KEY)

    @JvmStatic
    fun readStoredCredential(c: Context?): String {
        if (c == null) return ""
        return try {
            val encrypted = storage(c).getString(KEY, "")
            if (encrypted.isNullOrEmpty()) return ""
            SecureStorage.decrypt(encrypted)?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun configure(c: Context, input: String?) {
        val value = input?.trim().orEmpty()
        val editor = storage(c).edit()
        if (value.isEmpty()) {
            editor.remove(KEY)
        } else {
            if (!RX_HEX32.matcher(value).matches() && !RX_JWT.matcher(value).matches()) {
                throw IllegalArgumentException("请输入有效的 TMDB API Key 或 API Read Access Token")
            }
            editor.putString(KEY, SecureStorage.encrypt(value))
        }
        if (!editor.commit()) throw IOException("无法保存海报设置")
        retryAfter = 0L
        synchronized(cache) {
            cache.clear()
        }
    }

    class Images {
        @JvmField val ranked: MutableList<String> = ArrayList()
        @JvmField var portrait: String = ""
        @JvmField var backdropsLoaded: Boolean = false
        @JvmField var expires: Long = 0L
    }

    @JvmStatic
    fun match(results: JSONArray?, title: String?, year: String?, series: Boolean): JSONObject? {
        if (results == null) return null
        val q = SearchVariants.canonicalSearchKey(title)
        if (q.isEmpty()) return null
        val cleanYear = year.orEmpty()
        var best: JSONObject? = null
        var bestRank = -1
        var ambiguous = false
        for (i in 0 until results.length()) {
            val o = results.optJSONObject(i) ?: continue
            if (o.optLong("id") <= 0L || o.optBoolean("adult")) continue
            val kind = o.optString("media_type")
            val tv = kind == "tv"
            if (!tv && kind != "movie") continue
            val primaryName = SearchVariants.canonicalSearchKey(o.optString(if (tv) "name" else "title"))
            val origName =
                SearchVariants.canonicalSearchKey(
                    o.optString(if (tv) "original_name" else "original_title"),
                )
            if (q != primaryName && q != origName) continue
            val date = o.optString(if (tv) "first_air_date" else "release_date")
            if (cleanYear.isNotEmpty() && !date.startsWith("$cleanYear-")) continue
            val rank = if (tv == series) 1 else 0
            if (rank > bestRank) {
                best = o
                bestRank = rank
                ambiguous = false
            } else if (rank == bestRank && best != null && o.optLong("id") != best.optLong("id")) {
                ambiguous = true
            }
        }
        return if (ambiguous) null else best
    }

    @JvmStatic
    fun rank(backdrops: JSONArray?): Images {
        val out = Images()
        if (backdrops == null) return out
        val choices = ArrayList<JSONObject>()
        val limit = minOf(150, backdrops.length())
        for (i in 0 until limit) {
            val img = backdrops.optJSONObject(i) ?: continue
            val w = img.optInt("width")
            val h = img.optInt("height")
            if (w < 960 ||
                h < 480 ||
                w < h * 1.35 ||
                w > h * 2.45 ||
                !RX_IMG_PATH.matcher(img.optString("file_path")).matches()
            ) {
                continue
            }
            choices.add(img)
        }
        choices.sortWith { x, y -> score(y).compareTo(score(x)) }
        for (img in choices) {
            val url = "https://image.tmdb.org/t/p/original${img.optString("file_path")}"
            if (!out.ranked.contains(url)) out.ranked.add(url)
            if (out.ranked.size == 6) break
        }
        return out
    }

    private fun score(img: JSONObject): Int {
        val hd = if (img.optInt("width") >= 1920) 1000 else 0
        val language = if (img.optString("iso_639_1") == "zh") 750 else 0
        return hd + language + minOf(img.optInt("width"), 4096) / 16 + minOf(40, img.optInt("vote_count"))
    }

    @JvmStatic
    fun collect(
        a: MainActivity?,
        title: String,
        year: String?,
        series: Boolean,
        out: MutableSet<String>,
    ) {
        val images = lookup(a, title, year, series, needBackdrops = true)
        if (images != null) out.addAll(images.ranked)
    }

    @JvmStatic
    fun findPortrait(a: MainActivity?, title: String, year: String?, series: Boolean): String {
        val images = lookup(a, title, year, series, needBackdrops = false)
        return images?.portrait.orEmpty()
    }

    private fun lookup(
        a: MainActivity?,
        title: String,
        year: String?,
        series: Boolean,
        needBackdrops: Boolean,
    ): Images? {
        if (a == null || a.privateMode || !configured(a) || Thread.currentThread().isInterrupted) {
            return null
        }
        val now = SystemClock.elapsedRealtime()
        val cleanYear = year.orEmpty()
        val key = "$title#$cleanYear#$series"
        synchronized(cache) {
            val hit = cache[key]
            if (hit != null && hit.expires > now && (!needBackdrops || hit.backdropsLoaded)) {
                return hit
            }
        }
        if (now < retryAfter) return null
        return try {
            val encrypted = storage(a).getString(KEY, "").orEmpty()
            val token = SecureStorage.decrypt(encrypted)
            if (token.isNullOrEmpty()) return null
            val search =
                api(
                    a,
                    "/search/multi?language=zh-CN&include_adult=false&query=" +
                        URLEncoder.encode(title, "UTF-8"),
                    token,
                )
            val item = match(search.optJSONArray("results"), title, cleanYear, series)
            var images = Images()
            if (item != null && !Thread.currentThread().isInterrupted) {
                val route = "/${item.getString("media_type")}/${item.getLong("id")}/images"
                if (needBackdrops) images = rank(api(a, route, token).optJSONArray("backdrops"))
                val path = item.optString("poster_path")
                if (RX_IMG_PATH.matcher(path).matches()) {
                    images.portrait = "https://image.tmdb.org/t/p/w500$path"
                }
            }
            images.backdropsLoaded = item == null || needBackdrops
            images.expires = now + 30L * 60L * 1000L
            if (encrypted != storage(a).getString(KEY, "") || a.privateMode) return null
            synchronized(cache) {
                val prior = cache[key]
                if (prior == null ||
                    prior.expires <= now ||
                    images.backdropsLoaded ||
                    !prior.backdropsLoaded
                ) {
                    cache[key] = images
                }
            }
            images
        } catch (_: Exception) {
            if (!Thread.currentThread().isInterrupted) {
                retryAfter = maxOf(retryAfter, now + 15000L)
            }
            null
        }
    }

    @Throws(Exception::class)
    private fun api(context: Context, path: String, token: String): JSONObject {
        val preferences = storage(context)
        val first = if (preferences.getBoolean(KEY_ALTERNATE, false)) API_ALTERNATE else API_PRIMARY
        val fallback = if (first == API_PRIMARY) API_ALTERNATE else API_PRIMARY
        return try {
            request(first, path, token)
        } catch (connectionFailure: IOException) {
            if (connectionFailure is ApiStatusException || Thread.currentThread().isInterrupted) {
                throw connectionFailure
            }
            val response = request(fallback, path, token)
            preferences.edit().putBoolean(KEY_ALTERNATE, fallback == API_ALTERNATE).apply()
            response
        }
    }

    private class ApiStatusException(status: Int) : IOException("TMDB $status")

    @Throws(Exception::class)
    private fun request(endpoint: String, path: String, token: String): JSONObject {
        val isKey = RX_HEX32.matcher(token).matches()
        val query = if (isKey) (if (path.contains("?")) "&" else "?") + "api_key=$token" else ""
        val c = URL(endpoint + path + query).openConnection() as HttpURLConnection
        return try {
            c.instanceFollowRedirects = false
            c.connectTimeout = 2500
            c.readTimeout = 3500
            c.setRequestProperty("Accept", "application/json")
            if (!isKey) c.setRequestProperty("Authorization", "Bearer $token")
            val code = c.responseCode
            if (code != 200) {
                if (code == 401 || code == 403 || code == 429) {
                    retryAfter =
                        SystemClock.elapsedRealtime() + if (code == 429) 60000L else 300000L
                }
                throw ApiStatusException(code)
            }
            c.inputStream.use { input ->
                val bytes = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (Thread.currentThread().isInterrupted || bytes.size() + n > 1024 * 1024) {
                        throw InterruptedIOException()
                    }
                    bytes.write(buf, 0, n)
                }
                JSONObject(String(bytes.toByteArray(), StandardCharsets.UTF_8))
            }
        } finally {
            c.disconnect()
        }
    }
}
