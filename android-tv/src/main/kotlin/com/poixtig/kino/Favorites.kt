// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoJsonCodec
import org.json.JSONException
import org.json.JSONObject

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
        fun json(): JSONObject = KinoJsonCodec.encodeFavoriteEntry(this)
    }

    @JvmStatic
    fun read(raw: String?): MutableList<Entry> = KinoJsonCodec.decodeFavoritesList(raw, LIMIT)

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
        return KinoJsonCodec.encodeFavoritesList(list, LIMIT)
    }
}
