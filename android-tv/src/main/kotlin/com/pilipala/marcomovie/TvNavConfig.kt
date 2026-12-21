// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.regex.Pattern

/**
 * Persistent customization store for TV top/side navigation module ordering and display names.
 * Stored in a dedicated SharedPreferences file ([PREF_FILE]) so [Prefs.KEYS] remains strictly
 * invariant.
 */
internal object TvNavConfig {
    private val RX_CNTRL_SPACE = Pattern.compile("[\\p{Cntrl}\\r\\n\\t]+")
    private val RX_MULTI_SPACE = Pattern.compile("\\s+")
    const val PREF_FILE: String = "tv_nav_custom"
    const val KEY_CONFIG_JSON: String = "nav_modules_v1"
    const val MAX_LABEL_LEN: Int = 8

    class Module @JvmOverloads constructor(
        @JvmField val key: String,
        @JvmField val label: String,
        @JvmField val defaultLabel: String,
        @JvmField val iconKind: Int,
        visible: Boolean = true,
    ) {
        @JvmField val visible: Boolean = isAlwaysVisible(key) || visible

        fun isCustomizedName(): Boolean = label != defaultLabel
    }

    private val CANONICAL_KEYS =
        arrayOf(
            "nav-home",
            "nav-sources",
            "nav-search",
            "nav-history",
            "nav-live",
            "nav-favorites",
            "nav-accounts",
            "nav-settings",
        )

    private val CANONICAL_LABELS = arrayOf("首页", "片源", "搜索", "历史", "直播", "收藏", "网盘", "设置")

    private val CANONICAL_ICONS =
        intArrayOf(
            HomeDock.ICON_HOME,
            HomeDock.ICON_SOURCES,
            HomeDock.ICON_SEARCH,
            HomeDock.ICON_HISTORY,
            HomeDock.ICON_LIVE,
            HomeDock.ICON_FAVORITE,
            HomeDock.ICON_ACCOUNT,
            HomeDock.ICON_SETTINGS,
        )

    @JvmStatic
    fun isAlwaysVisible(key: String?): Boolean = "nav-home" == key || "nav-settings" == key

    @JvmStatic
    fun defaultModules(): List<Module> {
        val out = ArrayList<Module>(CANONICAL_KEYS.size)
        for (i in CANONICAL_KEYS.indices) {
            out.add(
                Module(
                    CANONICAL_KEYS[i],
                    CANONICAL_LABELS[i],
                    CANONICAL_LABELS[i],
                    CANONICAL_ICONS[i],
                ),
            )
        }
        return out
    }

    private fun canonicalIndex(key: String?): Int {
        if (key == null) return -1
        for (i in CANONICAL_KEYS.indices) {
            if (CANONICAL_KEYS[i] == key) return i
        }
        return -1
    }

    @JvmStatic
    fun sanitizeLabel(raw: String?, fallback: String?): String {
        val def = fallback ?: ""
        if (raw == null) return def
        var cleaned =
            RX_MULTI_SPACE.matcher(RX_CNTRL_SPACE.matcher(raw).replaceAll(" "))
                .replaceAll(" ")
                .trim()
        if (cleaned.isEmpty()) return def
        if (cleaned.length > MAX_LABEL_LEN) {
            var cut = MAX_LABEL_LEN
            if (cut > 0 && Character.isHighSurrogate(cleaned[cut - 1])) {
                cut--
            }
            cleaned = if (cut <= 0) "" else cleaned.substring(0, cut).trim()
        }
        return if (cleaned.isEmpty()) def else cleaned
    }

    @JvmStatic
    @JvmOverloads
    fun normalize(
        orderedKeys: List<String>?,
        customLabels: Map<String, String>?,
        customVisibility: Map<String, Boolean>? = null,
    ): List<Module> {
        val out = ArrayList<Module>(CANONICAL_KEYS.size)
        val seen = LinkedHashSet<String>()
        if (orderedKeys != null) {
            for (rawKey in orderedKeys) {
                val idx = canonicalIndex(rawKey)
                if (idx < 0 || !seen.add(CANONICAL_KEYS[idx])) continue
                val k = CANONICAL_KEYS[idx]
                val def = CANONICAL_LABELS[idx]
                var rawLbl = customLabels?.get(k)
                if ("nav-favorites" == k && "我的" == rawLbl) rawLbl = def
                val lbl = if (rawLbl != null) sanitizeLabel(rawLbl, def) else def
                val vis =
                    isAlwaysVisible(k) ||
                        customVisibility == null ||
                        customVisibility[k] != false
                out.add(Module(k, lbl, def, CANONICAL_ICONS[idx], vis))
            }
        }
        for (i in CANONICAL_KEYS.indices) {
            if (seen.add(CANONICAL_KEYS[i])) {
                val k = CANONICAL_KEYS[i]
                val def = CANONICAL_LABELS[i]
                var rawLbl = customLabels?.get(k)
                if ("nav-favorites" == k && "我的" == rawLbl) rawLbl = def
                val lbl = if (rawLbl != null) sanitizeLabel(rawLbl, def) else def
                val vis =
                    isAlwaysVisible(k) ||
                        customVisibility == null ||
                        customVisibility[k] != false
                out.add(Module(k, lbl, def, CANONICAL_ICONS[i], vis))
            }
        }
        return out
    }

    @JvmStatic
    fun move(current: List<Module>?, fromIndex: Int, toIndex: Int): List<Module> {
        val copy = ArrayList(current ?: defaultModules())
        if (copy.isEmpty()) return defaultModules()
        val from = fromIndex.coerceIn(0, copy.size - 1)
        val to = toIndex.coerceIn(0, copy.size - 1)
        if (from == to) return copy
        val item = copy.removeAt(from)
        copy.add(to, item)
        return copy
    }

    @JvmStatic
    fun rename(current: List<Module>?, key: String?, newLabel: String?): List<Module> {
        val source = current ?: defaultModules()
        val out = ArrayList<Module>(source.size)
        for (m in source) {
            if (m.key == key) {
                out.add(
                    Module(
                        m.key,
                        sanitizeLabel(newLabel, m.defaultLabel),
                        m.defaultLabel,
                        m.iconKind,
                        m.visible,
                    ),
                )
            } else {
                out.add(m)
            }
        }
        return out
    }

    @JvmStatic
    fun setVisible(current: List<Module>?, key: String?, visible: Boolean): List<Module> {
        val source = current ?: defaultModules()
        val out = ArrayList<Module>(source.size)
        for (m in source) {
            if (m.key == key) {
                val effVis = isAlwaysVisible(m.key) || visible
                out.add(Module(m.key, m.label, m.defaultLabel, m.iconKind, effVis))
            } else {
                out.add(m)
            }
        }
        return out
    }

    @JvmStatic
    fun visibleModules(all: List<Module>?): List<Module> {
        val src = if (all.isNullOrEmpty()) defaultModules() else all
        val out = ArrayList<Module>(src.size)
        for (m in src) {
            if (m != null && (m.visible || isAlwaysVisible(m.key))) {
                out.add(m)
            }
        }
        return if (out.isEmpty()) defaultModules() else out
    }

    @JvmStatic
    fun isDefault(modules: List<Module>?): Boolean {
        if (modules == null || modules.size != CANONICAL_KEYS.size) return true
        for (i in CANONICAL_KEYS.indices) {
            val m = modules[i]
            if (CANONICAL_KEYS[i] != m.key ||
                CANONICAL_LABELS[i] != m.label ||
                !m.visible
            ) {
                return false
            }
        }
        return true
    }

    @JvmStatic
    fun toJson(modules: List<Module>?): String {
        val safe = normalizeFromModules(modules)
        val arr = JSONArray()
        for (m in safe) {
            try {
                val o = JSONObject()
                o.put("key", m.key)
                o.put("label", m.label)
                o.put("defaultLabel", m.defaultLabel)
                o.put("visible", m.visible)
                o.put("locked", isAlwaysVisible(m.key))
                arr.put(o)
            } catch (_: JSONException) {
            }
        }
        return try {
            JSONObject().put("items", arr).toString()
        } catch (_: JSONException) {
            "{\"items\":[]}"
        }
    }

    private fun normalizeFromModules(modules: List<Module>?): List<Module> {
        if (modules.isNullOrEmpty()) return defaultModules()
        val keys = ArrayList<String>(modules.size)
        val labels = LinkedHashMap<String, String>()
        val vis = LinkedHashMap<String, Boolean>()
        for (m in modules) {
            if (m == null || m.key == null) continue
            keys.add(m.key)
            labels[m.key] = m.label
            vis[m.key] = m.visible
        }
        return normalize(keys, labels, vis)
    }

    @JvmStatic
    fun parseJson(raw: String?): List<Module> {
        if (raw.isNullOrBlank()) return defaultModules()
        return try {
            val trimmed = raw.trim()
            val arr =
                if (trimmed.startsWith("[")) {
                    JSONArray(trimmed)
                } else {
                    JSONObject(trimmed).optJSONArray("items")
                }
            if (arr == null || arr.length() == 0) return defaultModules()
            val keys = ArrayList<String>(arr.length())
            val labels = LinkedHashMap<String, String>()
            val vis = LinkedHashMap<String, Boolean>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val k = item.optString("key", "").trim()
                if (k.isEmpty()) continue
                keys.add(k)
                val lbl = item.optString("label", "")
                if (lbl.trim().isNotEmpty() && !labels.containsKey(k)) {
                    labels[k] = lbl
                }
                if (item.has("visible") && !vis.containsKey(k)) {
                    vis[k] = item.optBoolean("visible", true)
                }
            }
            normalize(keys, labels, vis)
        } catch (_: JSONException) {
            defaultModules()
        }
    }

    @JvmStatic
    fun load(context: Context?): List<Module> {
        if (context == null) return defaultModules()
        return try {
            val sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            val raw = sp.getString(KEY_CONFIG_JSON, "")
            parseJson(raw)
        } catch (_: Exception) {
            defaultModules()
        }
    }

    @JvmStatic
    fun save(context: Context?, modules: List<Module>?) {
        if (context == null) return
        val safe = normalizeFromModules(modules)
        val sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        if (isDefault(safe)) {
            sp.edit().remove(KEY_CONFIG_JSON).apply()
        } else {
            sp.edit().putString(KEY_CONFIG_JSON, toJson(safe)).apply()
        }
    }

    @JvmStatic
    fun reset(context: Context?) {
        if (context == null) return
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_CONFIG_JSON)
            .apply()
    }

    @JvmStatic
    fun signature(context: Context?): String {
        if (context == null) return ""
        return try {
            context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .getString(KEY_CONFIG_JSON, "") ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    fun summaryLabel(context: Context?): String {
        val modules = load(context)
        if (isDefault(modules)) return "默认顺序、显示与名称"
        val shown = visibleModules(modules)
        val sb = StringBuilder()
        if (shown.size < modules.size) {
            sb.append("显示 ").append(shown.size).append('/').append(modules.size).append(" · ")
        }
        val show = minOf(4, shown.size)
        for (i in 0 until show) {
            if (i > 0) sb.append(" · ")
            sb.append(shown[i].label)
        }
        if (shown.size > show) sb.append("…")
        return sb.toString()
    }
}
