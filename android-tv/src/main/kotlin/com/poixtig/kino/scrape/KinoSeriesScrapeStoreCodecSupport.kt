// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.scrape

import com.poixtig.kino.*

import com.poixtig.kino.SeriesScrapeStore.OverrideRecord
import org.json.JSONException
import org.json.JSONObject

internal object KinoSeriesScrapeStoreCodecSupport {
    @JvmStatic
    fun primaryKey(siteKey: String?, videoId: String?): String {
        val s = siteKey?.trim() ?: ""
        val v = videoId?.trim() ?: ""
        if (s.isEmpty() || v.isEmpty()) return ""
        return "item:$s::$v"
    }

    @JvmStatic
    fun titleKey(title: String?): String {
        val core = TvSeriesScraper.normalizeCoreKey(title)
        return if (core.isEmpty()) "" else "title:$core"
    }

    @JvmStatic
    fun parseMapJson(raw: String?): MutableMap<String, OverrideRecord> {
        val map = LinkedHashMap<String, OverrideRecord>()
        if (raw == null || raw.trim().isEmpty()) return map
        try {
            val root = JSONObject(raw)
            val it = root.keys()
            while (it.hasNext()) {
                val k = it.next()
                val r = OverrideRecord.fromJson(k, root.optJSONObject(k))
                if (r != null && !r.isEmpty()) {
                    map[k] = r
                }
            }
        } catch (_: JSONException) {
        }
        return map
    }

    @JvmStatic
    fun serializeMapJson(map: Map<String, OverrideRecord>?): String {
        val root = JSONObject()
        if (map != null) {
            for ((k, v) in map) {
                if (k == null || v == null || v.isEmpty()) continue
                try {
                    root.put(k, v.toJson())
                } catch (_: JSONException) {
                }
            }
        }
        return root.toString()
    }

    @JvmStatic
    fun safeStr(obj: JSONObject?, key: String, fallback: String): String {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback
        val v = obj.optString(key, fallback)
        return if (v == null || "null".equals(v.trim(), ignoreCase = true)) fallback else v.trim()
    }
}
