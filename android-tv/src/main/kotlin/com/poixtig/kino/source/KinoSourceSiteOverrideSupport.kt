// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import com.poixtig.kino.*

import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Pure site-override, profile-key, removed-site map, and group collection helpers
 * extracted from [SourceSiteManager].
 */
internal object KinoSourceSiteOverrideSupport {

    private val PRESET_GROUPS = arrayOf("常用秒播", "4K网盘", "备用线路")

    @JvmStatic
    fun profileKey(origin: String?): String = "source-picker:" + (origin ?: "")

    @JvmStatic
    fun loadGlobalRemoved(a: com.poixtig.kino.core.KinoAppHost?, key: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (a == null) return out
        val raw = a.hostPrefs.getString(key, "")
        if (raw == null || raw.trim().isEmpty()) return out
        try {
            val obj = JSONObject(raw)
            val it = obj.keys()
            while (it.hasNext()) {
                val id = it.next()
                if (id == null || id.trim().isEmpty()) continue
                val name = obj.optString(id, "").trim()
                val trimmedId = id.trim()
                out[trimmedId] = if (name.isEmpty()) trimmedId else name
            }
        } catch (_: JSONException) {
        }
        return out
    }

    @JvmStatic
    fun saveGlobalRemoved(a: com.poixtig.kino.core.KinoAppHost?, key: String, map: Map<String, String>?) {
        if (a == null) return
        val obj = JSONObject()
        if (map != null) {
            for ((k, v) in map) {
                if (k.trim().isEmpty()) continue
                try {
                    val trimmedKey = k.trim()
                    val title = if (v.trim().isEmpty()) trimmedKey else v.trim()
                    obj.put(trimmedKey, title)
                } catch (_: JSONException) {
                }
            }
        }
        a.hostPrefs.edit().putString(key, obj.toString()).apply()
    }

    @JvmStatic
    fun siteGroup(site: Cms.Site?, defaultGroup: String): String {
        if (site == null || site.group == null || site.group.trim().isEmpty()) {
            return defaultGroup
        }
        return site.group.trim()
    }

    @JvmStatic
    fun applySiteOverride(site: Cms.Site?, ov: JSONObject?) {
        if (site == null || ov == null) return
        if (ov.has("name")) {
            val n = ov.optString("name", "").trim()
            if (n.isNotEmpty()) site.name = n
        }
        if (ov.has("group")) {
            val g = ov.optString("group", "").trim()
            if (g.isNotEmpty()) site.group = g
        }
        if (ov.has("api")) {
            val nextApi = ov.optString("api", "").trim()
            if (nextApi.isNotEmpty()) {
                site.api = nextApi
                val lower = nextApi.lowercase(Locale.ROOT)
                if ((lower.startsWith("http://") || lower.startsWith("https://")) &&
                    !lower.endsWith(".js") &&
                    !lower.endsWith(".mjs") &&
                    !lower.endsWith(".py") &&
                    !lower.endsWith(".jar") &&
                    site.type != 0 &&
                    site.type != 1 &&
                    site.type != 4
                ) {
                    site.type = if (lower.contains("xml")) 0 else 1
                }
            }
        }
        if (ov.has("playUrl")) {
            site.playUrl = ov.optString("playUrl", "").trim()
            site.requiresParser = site.playUrl.isNotEmpty()
        }
        if (ov.has("ext")) {
            val extStr = ov.optString("ext", "")
            val trimmed = extStr.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                site.ext = try {
                    JSONObject(trimmed)
                } catch (_: JSONException) {
                    extStr
                }
            } else {
                site.ext = extStr
            }
            site.extTooLarge = extStr.length > Cms.Site.MAX_EXT_SIZE
        }
        if (ov.has("searchable")) {
            site.searchable = ov.optBoolean("searchable", site.searchable)
        }
    }

    @JvmStatic
    fun applyEditsToConfig(
        config: Cms.Config?,
        saved: JSONObject?,
        globalRemovedIds: Set<String>?
    ) {
        if (config == null || config.sites == null) return
        val removed: JSONArray? = saved?.optJSONArray("removed")
        val order: JSONArray? = saved?.optJSONArray("order")
        val overrides: JSONObject? = saved?.optJSONObject("overrides")
        val allRemoved = LinkedHashSet<String>()
        if (removed != null) {
            for (i in 0 until removed.length()) {
                val id = removed.optString(i, "").trim()
                if (id.isNotEmpty()) allRemoved.add(id)
            }
        }
        if (globalRemovedIds != null) {
            for (id in globalRemovedIds) {
                val t = id.trim()
                if (t.isNotEmpty()) allRemoved.add(t)
            }
        }
        val byKey = LinkedHashMap<String, Cms.Site>()
        for (site in config.sites) {
            val id = site.siteId()
            if (allRemoved.contains(id) ||
                (site.key != null && site.key.isNotEmpty() && allRemoved.contains(site.key))
            ) {
                continue
            }
            if (overrides != null) {
                var ov = overrides.optJSONObject(id)
                if (ov == null && id != site.key) {
                    ov = overrides.optJSONObject(site.key)
                }
                if (ov != null) applySiteOverride(site, ov)
            }
            byKey[id] = site
        }
        config.sites.clear()
        if (order != null) {
            for (i in 0 until order.length()) {
                val site = byKey.remove(order.optString(i))
                if (site != null) config.sites.add(site)
            }
        }
        config.sites.addAll(byKey.values)
    }

    @JvmStatic
    fun collectGroups(
        config: Cms.Config?,
        includePresets: Boolean,
        defaultGroup: String
    ): List<String> {
        val groups = ArrayList<String>()
        groups.add(defaultGroup)
        if (config != null) {
            for (s in config.sites) {
                val g = siteGroup(s, defaultGroup)
                if (!groups.contains(g)) groups.add(g)
            }
        }
        if (includePresets) {
            for (preset in PRESET_GROUPS) {
                if (!groups.contains(preset)) groups.add(preset)
            }
        }
        return groups
    }
}
