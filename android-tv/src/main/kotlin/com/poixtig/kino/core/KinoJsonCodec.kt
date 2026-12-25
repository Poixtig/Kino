// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import com.poixtig.kino.Cms
import com.poixtig.kino.Favorites
import com.poixtig.kino.WatchHistory
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight, zero-dependency, API-23-safe typed JSON codec over [org.json].
 *
 * Centralizes schema-consistent DTO encoding/decoding and null-safe field extraction
 * for high-traffic domain models ([WatchHistory.Entry], [Favorites.Entry], [Cms.Video],
 * [Cms.Category]) without adding reflection or third-party serialization overhead to APK size.
 */
object KinoJsonCodec {

    @JvmStatic
    fun parseObjectOrNull(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return try {
            JSONObject(raw.trim())
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun parseArrayOrNull(raw: String?): JSONArray? {
        if (raw.isNullOrBlank()) return null
        return try {
            JSONArray(raw.trim())
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    @JvmOverloads
    fun optSafeString(obj: JSONObject?, key: String, fallback: String = ""): String {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback
        val raw = obj.optString(key, fallback)
        return if (raw == "null") fallback else raw
    }

    @JvmStatic
    @JvmOverloads
    fun optNonNegativeInt(obj: JSONObject?, key: String, fallback: Int = 0): Int {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return max(0, fallback)
        return max(0, obj.optInt(key, fallback))
    }

    @JvmStatic
    @JvmOverloads
    fun optNonNegativeLong(obj: JSONObject?, key: String, fallback: Long = 0L): Long {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return max(0L, fallback)
        return max(0L, obj.optLong(key, fallback))
    }

    inline fun <T> encodeArray(
        items: List<T>,
        limit: Int = items.size,
        encode: (T) -> JSONObject?,
    ): JSONArray {
        val out = JSONArray()
        val cap = min(max(0, limit), items.size)
        for (i in 0 until cap) {
            try {
                val obj = encode(items[i])
                if (obj != null) out.put(obj)
            } catch (_: Exception) {
            }
        }
        return out
    }

    inline fun <T> decodeArray(
        arr: JSONArray?,
        limit: Int = Int.MAX_VALUE,
        decode: (JSONObject) -> T?,
    ): MutableList<T> {
        val out = ArrayList<T>()
        if (arr == null || limit <= 0) return out
        var i = 0
        while (i < arr.length() && out.size < limit) {
            val o = arr.optJSONObject(i)
            i++
            if (o == null) continue
            val item = decode(o)
            if (item != null) out.add(item)
        }
        return out
    }

    // ── WatchHistory.Entry ───────────────────────────────────────────────────

    @JvmStatic
    @Throws(JSONException::class)
    fun encodeWatchHistoryEntry(entry: WatchHistory.Entry): JSONObject {
        val obj = JSONObject()
            .put("site", entry.site)
            .put("id", entry.id)
            .put("title", entry.title)
            .put("poster", entry.poster)
            .put("line", entry.line)
            .put("episode", entry.episode)
            .put("index", entry.index)
            .put("position", entry.position)
            .put("duration", entry.duration)
            .put("updated", entry.updated)
        val share = entry.shareUrl
        if (!share.isNullOrEmpty()) {
            obj.put("shareUrl", share)
        }
        return obj
    }

    @JvmStatic
    fun decodeWatchHistoryEntry(o: JSONObject?): WatchHistory.Entry? {
        if (o == null) return null
        val entry = WatchHistory.Entry().apply {
            site = optSafeString(o, "site")
            id = optSafeString(o, "id")
            title = optSafeString(o, "title")
            poster = optSafeString(o, "poster")
            line = optSafeString(o, "line")
            episode = optSafeString(o, "episode")
            shareUrl = optSafeString(o, "shareUrl")
            index = optNonNegativeInt(o, "index")
            position = optNonNegativeInt(o, "position")
            duration = optNonNegativeInt(o, "duration")
            updated = o.optLong("updated")
        }
        return if (!entry.site.isNullOrEmpty() && !entry.id.isNullOrEmpty()) entry else null
    }

    @JvmStatic
    @JvmOverloads
    fun encodeWatchHistoryList(
        entries: List<WatchHistory.Entry>,
        limit: Int = WatchHistory.LIMIT,
    ): String = encodeArray(entries, limit) { encodeWatchHistoryEntry(it) }.toString()

    // ── Favorites.Entry ──────────────────────────────────────────────────────

    @JvmStatic
    @Throws(JSONException::class)
    internal fun encodeFavoriteEntry(entry: Favorites.Entry): JSONObject =
        JSONObject()
            .put("site", entry.site)
            .put("id", entry.id)
            .put("title", entry.title)
            .put("poster", entry.poster)

    @JvmStatic
    internal fun decodeFavoriteEntry(o: JSONObject?): Favorites.Entry? {
        if (o == null) return null
        val entry = Favorites.Entry().apply {
            site = optSafeString(o, "site")
            id = optSafeString(o, "id")
            title = optSafeString(o, "title")
            poster = optSafeString(o, "poster")
        }
        return if (entry.site.isNotEmpty() && entry.id.isNotEmpty()) entry else null
    }

    @JvmStatic
    @JvmOverloads
    internal fun encodeFavoritesList(
        entries: List<Favorites.Entry>,
        limit: Int = Favorites.LIMIT,
    ): String = encodeArray(entries, limit) { encodeFavoriteEntry(it) }.toString()

    @JvmStatic
    @JvmOverloads
    internal fun decodeFavoritesList(
        raw: String?,
        limit: Int = Favorites.LIMIT,
    ): MutableList<Favorites.Entry> {
        val out = ArrayList<Favorites.Entry>()
        val arr = parseArrayOrNull(raw) ?: return out
        val seen = HashSet<String>()
        var i = 0
        while (i < arr.length() && out.size < limit) {
            val o = arr.optJSONObject(i)
            i++
            val entry = decodeFavoriteEntry(o) ?: continue
            if (seen.add(entry.key())) {
                out.add(entry)
            }
        }
        return out
    }

    // ── Cms.Category & Cms.Video (Summary / Snapshot DTO) ───────────────────

    @JvmStatic
    @Throws(JSONException::class)
    fun encodeCategory(category: Cms.Category): JSONObject =
        JSONObject()
            .put("id", category.id)
            .put("name", category.name)

    @JvmStatic
    fun decodeCategory(o: JSONObject?): Cms.Category? {
        if (o == null) return null
        val id = optSafeString(o, "id")
        val name = optSafeString(o, "name")
        return if (id.isNotEmpty() && name.isNotEmpty()) Cms.Category(id, name) else null
    }

    @JvmStatic
    fun encodeCategoryList(categories: List<Cms.Category>): JSONArray =
        encodeArray(categories) { encodeCategory(it) }

    @JvmStatic
    fun decodeCategoryList(arr: JSONArray?): MutableList<Cms.Category> =
        decodeArray(arr) { decodeCategory(it) }

    @JvmStatic
    @Throws(JSONException::class)
    fun encodeVideoSummary(video: Cms.Video): JSONObject =
        JSONObject()
            .put("id", video.id)
            .put("title", video.title)
            .put("poster", video.poster)
            .put("remarks", video.remarks)
            .put("year", video.year)
            .put("area", video.area)
            .put("genre", video.genre)
            .put("actor", video.actor)
            .put("director", video.director)
            .put("description", video.description)
            .put("tag", video.tag)
            .put("action", video.action)
            .put("doubanScore", video.doubanScore)
            .put("doubanId", video.doubanId)

    @JvmStatic
    fun decodeVideoSummary(o: JSONObject?): Cms.Video? {
        if (o == null) return null
        val id = optSafeString(o, "id")
        val title = optSafeString(o, "title")
        if (id.isEmpty() || title.isEmpty()) return null
        return Cms.Video().apply {
            this.id = id
            this.title = title
            this.poster = optSafeString(o, "poster")
            this.remarks = optSafeString(o, "remarks")
            this.year = optSafeString(o, "year")
            this.area = optSafeString(o, "area")
            this.tag = optSafeString(o, "tag")
            this.genre = optSafeString(o, "genre", this.tag)
            this.actor = optSafeString(o, "actor")
            this.director = optSafeString(o, "director")
            this.description = optSafeString(o, "description")
            this.action = optSafeString(o, "action")
            this.doubanScore = optSafeString(o, "doubanScore")
            this.doubanId = optSafeString(o, "doubanId")
        }
    }

    @JvmStatic
    @JvmOverloads
    fun encodeVideoSummaryList(
        videos: List<Cms.Video>,
        limit: Int = videos.size,
    ): JSONArray = encodeArray(videos, limit) { encodeVideoSummary(it) }

    @JvmStatic
    @JvmOverloads
    fun decodeVideoSummaryList(
        arr: JSONArray?,
        limit: Int = Int.MAX_VALUE,
    ): MutableList<Cms.Video> = decodeArray(arr, limit) { decodeVideoSummary(it) }
}
