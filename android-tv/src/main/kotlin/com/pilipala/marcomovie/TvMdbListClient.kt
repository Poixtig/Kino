// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.util.LruCache
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

/**
 * Local-only MDBList multi-source ratings client (IMDb, TMDB, Rotten Tomatoes, Popcornmeter,
 * Metacritic).
 *
 * Resolves TMDB ID via [TvTmdbArtworkClient] first (so Chinese/Japanese titles match accurately
 * via the user's configured TMDB proxy), then queries MDBList's `/tmdb/{type}/{id}` endpoint
 * directly. Zero hardcoded credentials.
 */
internal object TvMdbListClient {
    private val NON_DIGIT_PAT: Pattern = Pattern.compile("[^0-9]")
    private val DIGITS_ONLY_PAT: Pattern = Pattern.compile("\\d+")
    const val PREF_FILE = "tv_mdblist_ratings"
    const val KEY_API_KEY = "mdblist_api_key"

    private const val API_BASE = "https://api.mdblist.com"
    private const val CACHE_TTL_MS = 30L * 60L * 1000L
    private const val NEGATIVE_TTL_MS = 5L * 60L * 1000L
    private const val MAX_BODY_BYTES = 512 * 1024

    internal class RatingsResult(
        @JvmField val imdb: Double,
        @JvmField val tmdb: Double,
        @JvmField val rtTomato: Int,
        @JvmField val rtPopcorn: Int,
        @JvmField val metacritic: Int,
        @JvmField val fetchedAtMs: Long
    ) {
        fun hasAnyScore(): Boolean =
            imdb >= 1.0 ||
                tmdb >= 1.0 ||
                rtTomato in 1..100 ||
                rtPopcorn in 1..100 ||
                metacritic in 1..100
    }

    internal class AnchorMeta(
        originalTitle: String?,
        year: String?,
        countries: String?,
        genres: String?,
        @JvmField val episodesCount: Int
    ) {
        @JvmField
        val originalTitle: String = originalTitle?.trim() ?: ""

        @JvmField
        val year: String = year?.trim() ?: ""

        @JvmField
        val countries: String = countries?.trim() ?: ""

        @JvmField
        val genres: String = genres?.trim() ?: ""
    }

    private val CACHE = LruCache<String, RatingsResult>(64)

    @JvmStatic
    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    @JvmStatic
    fun apiKey(ctx: Context?): String {
        if (ctx == null) return ""
        return prefs(ctx).getString(KEY_API_KEY, "")?.trim() ?: ""
    }

    @JvmStatic
    fun hasApiKey(ctx: Context?): Boolean = apiKey(ctx).isNotEmpty()

    @JvmStatic
    fun saveApiKey(ctx: Context?, key: String?) {
        if (ctx == null) return
        val clean = key?.trim() ?: ""
        prefs(ctx).edit().putString(KEY_API_KEY, clean).apply()
        CACHE.evictAll()
    }

    @JvmStatic
    fun statusSummary(ctx: Context?): String =
        if (hasApiKey(ctx)) {
            "已配置本机 Key · 展示 IMDb / TMDB / 烂番茄 / 爆米花 / Metacritic"
        } else {
            "未配置（可选）· 填入 mdblist.com 免费 API Key 解锁多元评分"
        }

    @JvmStatic
    fun showSettingsDialog(a: MainActivity?, onSaved: Runnable?) {
        if (a == null || a.isFinishing) return
        val box = LinearLayout(a)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(a.dp(20f), a.dp(8f), a.dp(20f), a.dp(6f))

        val input = EditText(a)
        input.isSingleLine = true
        input.inputType =
            InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        input.hint = "输入 MDBList API Key（留空即关闭）"
        input.setText(apiKey(a))
        input.setSelection(input.text.length)
        box.addView(
            TvQrInputHelper.wrap(a, input, "MDBList API Key", false, true, false, null),
            LinearLayout.LayoutParams(-1, -2)
        )

        AppDialog.Builder(a)
            .setTitle("MDBList 多元评分")
            .setMessage(
                "详情页默认支持豆瓣评分。在 mdblist.com 登录后于 Preferences 免费申请 API Key" +
                    " 填在这里，即可额外显示 IMDb、TMDB、烂番茄、爆米花与 Metacritic" +
                    " 评分。仅保存在本机，可手机扫码快速填字。"
            )
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val value = input.text.toString().trim()
                saveApiKey(a, value)
                a.toast(if (value.isEmpty()) "已清除 MDBList API Key" else "已保存 MDBList API Key")
                onSaved?.run()
            }
            .setNeutralButton("清除") { _, _ ->
                saveApiKey(a, "")
                a.toast("已清除 MDBList API Key")
                onSaved?.run()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @JvmStatic
    fun invalidateCache() {
        CACHE.evictAll()
    }

    @JvmStatic
    fun isStrictCandidateMatch(
        wantTitle: String?,
        wantYear: String?,
        wantTv: Boolean,
        candTitle: String?,
        candYear: Int,
        candType: String?
    ): Boolean = isAnchoredCandidateMatch(
        wantTitle, wantYear, wantTv, null, candTitle, candYear, candType, ""
    )

    @JvmStatic
    fun isAnchoredCandidateMatch(
        wantTitle: String?,
        wantYear: String?,
        wantTv: Boolean,
        anchor: AnchorMeta?,
        candTitle: String?,
        candYear: Int,
        candType: String?,
        candCountry: String?
    ): Boolean = KinoMdbListMatchAndParseSupport.isAnchoredCandidateMatch(
        wantTitle, wantYear, wantTv, anchor, candTitle, candYear, candType, candCountry
    )

    @JvmStatic
    fun fetchRatings(ctx: Context?, title: String?, year: String?, isTv: Boolean): RatingsResult? {
        val ov = if (ctx != null && title != null) SeriesScrapeStore.load(ctx, "", "", title) else null
        return fetchRatings(ctx, title, year, isTv, ov, null)
    }

    @JvmStatic
    fun fetchRatings(
        ctx: Context?,
        title: String?,
        year: String?,
        isTv: Boolean,
        override: SeriesScrapeStore.OverrideRecord?
    ): RatingsResult? = fetchRatings(ctx, title, year, isTv, override, null)

    @JvmStatic
    fun fetchRatings(
        ctx: Context?,
        title: String?,
        year: String?,
        isTv: Boolean,
        override: SeriesScrapeStore.OverrideRecord?,
        anchor: AnchorMeta?
    ): RatingsResult? {
        val key = apiKey(ctx)
        if (key.isEmpty() || title.isNullOrBlank()) return null
        val effectiveTitle =
            if (!override?.matchedTitle.isNullOrBlank()) override!!.matchedTitle.trim() else title
        val effectiveYear = when {
            !override?.year.isNullOrBlank() -> override!!.year.trim()
            anchor != null && anchor.year.isNotEmpty() -> anchor.year
            else -> year
        }
        val effectiveIsTv = isTv || (anchor != null && anchor.episodesCount > 1)
        var cleanTitle = TvSeriesScraper.cleanWorkTitle(effectiveTitle)
        if (cleanTitle.isEmpty()) cleanTitle = effectiveTitle.trim()
        var cleanYear =
            if (effectiveYear == null) "" else NON_DIGIT_PAT.matcher(effectiveYear).replaceAll("")
        if (cleanYear.length > 4) cleanYear = cleanYear.substring(0, 4)
        val ovTag =
            if (!override?.subjectId.isNullOrBlank()) {
                "|${override!!.metadataSource}:${override.subjectId.trim()}"
            } else {
                ""
            }
        val anchorTag =
            if (anchor != null && anchor.originalTitle.isNotEmpty()) {
                "|orig:${anchor.originalTitle.lowercase(Locale.ROOT)}"
            } else {
                ""
            }
        val cacheKey =
            (if (effectiveIsTv) "show|" else "movie|") +
                cleanTitle.lowercase(Locale.ROOT) +
                "|" +
                cleanYear +
                ovTag +
                anchorTag
        val now = System.currentTimeMillis()
        val cached = CACHE.get(cacheKey)
        if (cached != null) {
            val ttl = if (cached.hasAnyScore()) CACHE_TTL_MS else NEGATIVE_TTL_MS
            if (now - cached.fetchedAtMs < ttl) {
                return if (cached.hasAnyScore()) cached else null
            }
        }
        try {
            // Path 0: User manually bound a TMDB entry -> query exact TMDB ID directly
            if (override != null &&
                "tmdb".equals(override.metadataSource, ignoreCase = true) &&
                override.subjectId != null &&
                DIGITS_ONLY_PAT.matcher(override.subjectId.trim()).matches()
            ) {
                val tid = override.subjectId.trim()
                val primaryType = if (effectiveIsTv) "show" else "movie"
                val altType = if (effectiveIsTv) "movie" else "show"
                var direct = fetchByTmdbId(key, primaryType, tid, now)
                if (direct == null || !direct.hasAnyScore()) {
                    direct = fetchByTmdbId(key, altType, tid, now)
                }
                if (direct != null && direct.hasAnyScore()) {
                    CACHE.put(cacheKey, direct)
                    return direct
                }
            }

            // Path A: Resolve TMDB ID via TvTmdbArtworkClient and query /tmdb/{type}/{id}
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                val alts =
                    if (anchor != null && anchor.originalTitle.isNotEmpty()) {
                        arrayListOf(anchor.originalTitle)
                    } else {
                        null
                    }
                val art =
                    TvTmdbArtworkClient.resolveArtwork(ctx, cleanTitle, cleanYear, effectiveIsTv, alts)
                if (art != null && art.tmdbId.isNotEmpty()) {
                    val mdbType = if ("tv".equals(art.mediaType, ignoreCase = true)) "show" else "movie"
                    val direct = fetchByTmdbId(key, mdbType, art.tmdbId, now)
                    if (direct != null && direct.hasAnyScore()) {
                        CACHE.put(cacheKey, direct)
                        return direct
                    }
                }
            }

            // Path B: Fallback search on MDBList with anchored verification
            val mediaType = if (effectiveIsTv) "show" else "movie"
            val queries = ArrayList<String>(2)
            if (anchor != null &&
                anchor.originalTitle.isNotEmpty() &&
                !anchor.originalTitle.equals(cleanTitle, ignoreCase = true)
            ) {
                queries.add(anchor.originalTitle)
            }
            queries.add(cleanTitle)
            for (queryText in queries) {
                val q = StringBuilder(API_BASE)
                    .append("/search/")
                    .append(mediaType)
                    .append("?query=")
                    .append(URLEncoder.encode(queryText, "UTF-8"))
                    .append("&limit=5&apikey=")
                    .append(URLEncoder.encode(key, "UTF-8"))
                if (cleanYear.length == 4) q.append("&year=").append(cleanYear)
                val searchBody = httpGet(q.toString(), 4500)
                val hits =
                    if (searchBody != null && searchBody.trim().startsWith("{")) {
                        JSONObject(searchBody).optJSONArray("search")
                    } else {
                        null
                    }
                if (hits == null || hits.length() == 0) continue
                var best: JSONObject? = null
                for (i in 0 until hits.length()) {
                    val cand = hits.optJSONObject(i) ?: continue
                    val candTitle = cand.optString("title", "").trim()
                    val candYear = cand.optInt("year", 0)
                    val candType = cand.optString("type", mediaType)
                    val candCountry = cand.optString("country", "")
                    if (isAnchoredCandidateMatch(
                            cleanTitle,
                            cleanYear,
                            effectiveIsTv,
                            anchor,
                            candTitle,
                            candYear,
                            candType,
                            candCountry
                        )
                    ) {
                        best = cand
                        break
                    }
                }
                if (best == null) continue
                val tmdbId = best.optInt("tmdbid", 0)
                val imdbId = best.optString("imdbid", "").trim()
                var parsed: RatingsResult? = null
                if (tmdbId > 0) {
                    parsed = fetchByTmdbId(key, mediaType, tmdbId.toString(), now)
                } else if (imdbId.isNotEmpty()) {
                    val url =
                        "$API_BASE/imdb/$mediaType/${URLEncoder.encode(imdbId, "UTF-8")}" +
                            "?apikey=${URLEncoder.encode(key, "UTF-8")}"
                    val body = httpGet(url, 4500)
                    if (body != null && body.trim().startsWith("{")) {
                        parsed = parseRatings(JSONObject(body), now)
                    }
                }
                if (parsed != null && parsed.hasAnyScore()) {
                    CACHE.put(cacheKey, parsed)
                    return parsed
                }
            }
        } catch (_: Exception) {
        }
        CACHE.put(cacheKey, RatingsResult(0.0, 0.0, -1, -1, -1, now))
        return null
    }

    private fun fetchByTmdbId(
        key: String,
        mdbType: String,
        tmdbId: String,
        now: Long
    ): RatingsResult? {
        return try {
            val url =
                "$API_BASE/tmdb/$mdbType/${URLEncoder.encode(tmdbId, "UTF-8")}" +
                    "?apikey=${URLEncoder.encode(key, "UTF-8")}"
            val body = httpGet(url, 5000)
            if (body != null && body.trim().startsWith("{")) {
                val res = parseRatings(JSONObject(body), now)
                if (res.hasAnyScore()) return res
            }
            val legacyUrl =
                "https://mdblist.com/api/?apikey=${URLEncoder.encode(key, "UTF-8")}" +
                    "&tm=${URLEncoder.encode(tmdbId, "UTF-8")}&m=$mdbType"
            val legacyBody = httpGet(legacyUrl, 5000)
            if (legacyBody != null && legacyBody.trim().startsWith("{")) {
                parseRatings(JSONObject(legacyBody), now)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRatings(root: JSONObject, now: Long): RatingsResult =
        KinoMdbListMatchAndParseSupport.parseRatings(root, now)

    @Throws(Exception::class)
    private fun httpGet(urlStr: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        try {
            Cms.ensureApi23RootTrust()
            conn = ProxyAddress.openHttpConnection(URL(urlStr))
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "Kino-TV/1.0")
            RequestScope.attach(conn)
            if (conn.responseCode != 200) return null
            conn.inputStream.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    if (out.size() + n > MAX_BODY_BYTES) return null
                    out.write(buf, 0, n)
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } finally {
            if (conn != null) {
                RequestScope.detach(conn)
                conn.disconnect()
            }
        }
    }
}
