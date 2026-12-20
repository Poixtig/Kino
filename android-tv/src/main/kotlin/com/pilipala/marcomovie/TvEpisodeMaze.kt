/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** TVmaze public API. Cache compact search/season documents, never fetch a page per card. */
internal object TvEpisodeMaze {
    private val RX_POS_ID = Pattern.compile("[1-9][0-9]{0,9}")
    private val RX_IMDB_ID = Pattern.compile("tt[0-9]{5,12}")
    private val RX_GENERIC_EP_TITLE = Pattern.compile("(?i)Episode\\s+[0-9]+")
    private val RX_SHOW_PATH = Pattern.compile("/shows/[1-9][0-9]{0,9}")

    private const val ORIGIN = "https://api.tvmaze.com"
    const val IMAGE_ORIGIN = "https://static.tvmaze.com"

    @Volatile
    private var pauseUntil: Long = 0L

    fun interface Aliases {
        @Throws(Exception::class)
        fun of(id: String): JSONArray?
    }

    @JvmStatic
    @Throws(Exception::class)
    fun resolve(
        original: TvEpisodeMetadata,
        video: Cms.Video,
        names: List<String>,
        season: Int,
        number: Int,
        disk: TvPublicEpisodeCache?,
    ): TvEpisodeMetadata {
        if (season == 0 || number <= 0) return original
        var id = ""
        var premiere = ""
        val year = TvEpisodeMetadata.yearOf(video.year)
        for (name in names) {
            val results = document("/search/shows?q=" + URLEncoder.encode(name, "UTF-8"))
            val requiredYear = if (season > 1) "" else year
            id = TvEpisodeMetadata.exactSeries(results, name, requiredYear)
            if (id.isEmpty()) {
                id =
                    exactAlias(
                        results.optJSONArray("results"),
                        name,
                        requiredYear,
                    ) { candidate -> document("/shows/$candidate/akas").optJSONArray("rows") }
            }
            if (id.isNotEmpty()) {
                val rows = results.optJSONArray("results")
                if (rows != null) {
                    for (i in 0 until rows.length()) {
                        val show = rows.optJSONObject(i)
                        if (show != null && id == show.optString("id")) {
                            premiere = TvEpisodeMetadata.yearOf(show.optString("first_air_date"))
                        }
                    }
                }
                break
            }
        }
        return season(original, id, season, number, if (premiere == year) "" else year, disk)
    }

    /** Search includes localized titles even when the returned name is English. Verify the AKA. */
    @JvmStatic
    @Throws(Exception::class)
    fun exactAlias(rows: JSONArray?, name: String, year: String?, aliases: Aliases): String {
        if (rows == null || rows.length() > 3) return ""
        val cleanYear = year.orEmpty()
        val targetNorm = TvEpisodeMetadata.norm(name)
        var result = ""
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (cleanYear.isNotEmpty() &&
                cleanYear != TvEpisodeMetadata.yearOf(row.optString("first_air_date"))
            ) {
                continue
            }
            val id = row.optString("id")
            if (!RX_POS_ID.matcher(id).matches()) continue
            val items = aliases.of(id) ?: continue
            for (j in 0 until items.length()) {
                if (targetNorm == TvEpisodeMetadata.norm(items.optString(j))) {
                    if (result.isNotEmpty() && result != id) return ""
                    result = id
                    break
                }
            }
        }
        return result
    }

    @JvmStatic
    @Throws(Exception::class)
    fun resolveExternal(
        original: TvEpisodeMetadata,
        ids: JSONObject?,
        bound: String?,
        season: Int,
        number: Int,
        disk: TvPublicEpisodeCache?,
    ): TvEpisodeMetadata {
        val query = externalQuery(ids, bound)
        if (query.isEmpty()) return original
        return season(original, document(query).optString("showId"), season, number, "", disk)
    }

    @JvmStatic
    fun externalQuery(ids: JSONObject?, bound: String?): String {
        if (ids == null || bound == null || bound != ids.optString("id")) return ""
        val imdb = TvEpisodeMetadata.text(ids, "imdb_id")
        val tvdb = ids.optString("tvdb_id")
        if (RX_IMDB_ID.matcher(imdb).matches()) return "/lookup/shows?imdb=$imdb"
        if (RX_POS_ID.matcher(tvdb).matches()) return "/lookup/shows?thetvdb=$tvdb"
        return ""
    }

    @JvmStatic
    @Throws(Exception::class)
    fun season(
        original: TvEpisodeMetadata,
        id: String?,
        season: Int,
        number: Int,
        year: String?,
        disk: TvPublicEpisodeCache?,
    ): TvEpisodeMetadata {
        if (id == null || !RX_POS_ID.matcher(id).matches()) return original
        val meta = document("/shows/$id/seasons")
        val seasons = meta.optJSONArray("rows")
        val sId = seasonId(seasons, season, year)
        if (sId.isEmpty()) return original
        val actualSeason = if (season < 0) 1 else season
        val row =
            fromRows(
                TvEpisodeMetadata.EMPTY,
                document("/seasons/$sId/episodes").optJSONArray("rows"),
                id,
                actualSeason,
                number,
            )
        disk?.save("tvmaze", "en-US", id, actualSeason, row)
        return original.withFallback(row)
    }

    @JvmStatic
    fun seasonId(rows: JSONArray?, requested: Int, year: String?): String {
        if (rows == null || rows.length() == 0 || requested == 0) return ""
        if (requested < 0 && rows.length() != 1) return ""
        val cleanYear = year.orEmpty()
        val expectedSeason = if (requested < 0) 1 else requested
        var result = ""
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optInt("number", -1) != expectedSeason) continue
            if (requested > 1 &&
                cleanYear.isNotEmpty() &&
                TvEpisodeMetadata.yearOf(TvEpisodeMetadata.text(row, "premiereDate")) != cleanYear
            ) {
                return ""
            }
            val id = row.optString("id")
            if (result.isNotEmpty() || !RX_POS_ID.matcher(id).matches()) return ""
            result = id
        }
        return result
    }

    @JvmStatic
    fun fromRows(
        source: TvEpisodeMetadata,
        rows: JSONArray?,
        showId: String,
        season: Int,
        number: Int,
    ): TvEpisodeMetadata {
        if (rows == null) return source
        var found: JSONObject? = null
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optInt("season", -1) != season ||
                row.optInt("number", -1) != number ||
                row.optString("type") != "regular" ||
                row.optString("showId") != showId
            ) {
                continue
            }
            if (found != null) return source
            found = row
        }
        if (found == null) return source
        val plot = TvEpisodeMetadata.text(found, "summary")
        var title = TvEpisodeMetadata.text(found, "name")
        if (RX_GENERIC_EP_TITLE.matcher(title).matches()) title = ""
        return source.fill(
            title,
            if (plot.isEmpty()) "" else "英文简介 · $plot",
            TvEpisodeMetadata.text(found, "still"),
        ).withBroadcastFacts(found, "airdate", "runtime")
    }

    @Throws(Exception::class)
    private fun document(path: String): JSONObject {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        return TvEpisodeMetadata.cached("tvmaze/$path") { fetch(path) }
            ?: throw IOException("TVmaze unavailable")
    }

    @Throws(Exception::class)
    private fun fetch(path: String): JSONObject? {
        val now = System.nanoTime()
        if (Thread.currentThread().isInterrupted || (pauseUntil != 0L && now - pauseUntil < 0L)) {
            return null
        }
        val conn = URL(ORIGIN + path).openConnection() as HttpURLConnection
        conn.connectTimeout = 2200
        conn.readTimeout = 2800
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "Kino-AndroidTV/1.0 (episode metadata)")
        conn.setRequestProperty("Accept", "application/json")
        return try {
            val status = conn.responseCode
            if (status == 404) return JSONObject()
            if (path.startsWith("/lookup/") && (status == 301 || status == 302)) {
                var location = conn.getHeaderField("Location")
                if (location != null && location.startsWith("$ORIGIN/")) {
                    location = location.substring(ORIGIN.length)
                }
                return if (location != null && RX_SHOW_PATH.matcher(location).matches()) {
                    JSONObject().put("showId", location.substring(location.lastIndexOf('/') + 1))
                } else {
                    JSONObject()
                }
            }
            if (status == 429) {
                pauseUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                return null
            }
            if (status != 200 || conn.contentLength > 1024 * 1024) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val length = input.read(buffer)
                    if (length < 0) break
                    if (out.size() + length > 1024 * 1024 || Thread.currentThread().isInterrupted) {
                        return null
                    }
                    out.write(buffer, 0, length)
                }
                val body = String(out.toByteArray(), StandardCharsets.UTF_8)
                if (path.startsWith("/lookup/")) {
                    JSONObject().put("showId", JSONObject(body).optString("id"))
                } else {
                    compact(path, JSONArray(body))
                }
            }
        } catch (_: IOException) {
            null
        } finally {
            conn.disconnect()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun compact(path: String, raw: JSONArray): JSONObject {
        val rows = JSONArray()
        val search = path.startsWith("/search/")
        for (i in 0 until raw.length()) {
            val obj = raw.optJSONObject(i) ?: continue
            if (search) {
                val show = obj.optJSONObject("show")
                if (show != null) {
                    rows.put(
                        JSONObject()
                            .put("id", show.optString("id"))
                            .put("name", TvEpisodeMetadata.text(show, "name"))
                            .put("first_air_date", TvEpisodeMetadata.text(show, "premiered")),
                    )
                }
            } else if (path.endsWith("/akas")) {
                rows.put(TvEpisodeMetadata.text(obj, "name"))
            } else if (path.endsWith("/seasons")) {
                rows.put(JSONObject(obj, arrayOf("id", "number", "premiereDate")))
            } else {
                val links = obj.optJSONObject("_links")
                val show = links?.optJSONObject("show")
                val href = TvEpisodeMetadata.text(show, "href")
                if (!href.startsWith("$ORIGIN/") ||
                    !RX_SHOW_PATH.matcher(href.substring(ORIGIN.length)).matches()
                ) {
                    continue
                }
                val image = obj.optJSONObject("image")
                var pic = TvEpisodeMetadata.text(image, "medium")
                if (pic.isEmpty()) pic = TvEpisodeMetadata.text(image, "original")
                if (!pic.startsWith("$IMAGE_ORIGIN/uploads/images/")) pic = ""
                val summary = TvEpisodeMetadata.text(obj, "summary")
                val row =
                    JSONObject(
                        obj,
                        arrayOf("season", "number", "type", "name", "airdate", "runtime"),
                    )
                        .put("showId", href.substring(href.lastIndexOf('/') + 1))
                        .put("still", pic)
                        .put(
                            "summary",
                            if (summary.length > 1800) summary.substring(0, 1800) else summary,
                        )
                rows.put(row)
            }
        }
        return JSONObject().put(if (search) "results" else "rows", rows)
    }
}
