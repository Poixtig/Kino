// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.min

/** Local title references only; refresh details before playback. */
internal object Favorites {
    const val LIMIT = 300

    class Entry {
        @JvmField
        var site: String = ""

        @JvmField
        var id: String = ""

        @JvmField
        var title: String = ""

        @JvmField
        var poster: String = ""

        fun key(): String = "$site\n$id"

        fun video(): Cms.Video {
            val v = Cms.Video()
            v.id = id
            v.title = title
            v.poster = poster
            v.remarks = ""
            v.action = ""
            v.tag = ""
            return v
        }

        @Throws(JSONException::class)
        fun json(): JSONObject = JSONObject()
            .put("site", site)
            .put("id", id)
            .put("title", title)
            .put("poster", poster)
    }

    @JvmStatic
    fun read(raw: String?): MutableList<Entry> {
        val out = ArrayList<Entry>()
        if (raw.isNullOrEmpty()) return out
        val seen = HashSet<String>()
        try {
            val list = JSONArray(raw)
            var i = 0
            while (i < list.length() && out.size < LIMIT) {
                val o = list.optJSONObject(i)
                i++
                if (o == null) continue
                val e = Entry()
                e.site = o.optString("site")
                e.id = o.optString("id")
                e.title = o.optString("title")
                e.poster = o.optString("poster")
                if (e.site.isNotEmpty() && e.id.isNotEmpty() && seen.add(e.key())) {
                    out.add(e)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun contains(raw: String?, site: String?, id: String?): Boolean {
        if (site == null || id == null) return false
        for (e in read(raw)) {
            if (e.site == site && e.id == id) return true
        }
        return false
    }

    @JvmStatic
    fun toggle(raw: String?, site: String?, video: Cms.Video?): String {
        val list = read(raw)
        if (site != null && video != null) {
            val targetId = video.id ?: ""
            var removed = false
            val it = list.iterator()
            while (it.hasNext()) {
                val cur = it.next()
                if (cur.site == site && cur.id == targetId) {
                    it.remove()
                    removed = true
                }
            }
            if (!removed) {
                val e = Entry()
                e.site = site
                e.id = targetId
                e.title = video.title ?: ""
                e.poster = video.poster ?: ""
                list.add(0, e)
            }
        }
        val out = JSONArray()
        val limit = min(LIMIT, list.size)
        for (i in 0 until limit) {
            try {
                out.put(list[i].json())
            } catch (_: Exception) {
            }
        }
        return out.toString()
    }
}
