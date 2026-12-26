// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.core.KinoJsonCodec
import org.json.JSONException
import org.json.JSONObject

/**
 * Persistent configuration store for TV navigation module ordering, visibility, and labels.
 * Isolated in its own SharedPreferences file ([PREF_FILE]) to keep core settings schemas stable.
 */
internal object TvNavConfig {
    const val PREF_FILE: String = "tv_nav_custom"
    const val KEY_CONFIG_JSON: String = "nav_modules_v1"
    const val MAX_LABEL_LEN: Int = 8

    private val CONTROL_CHARS = Regex("[\\p{Cntrl}\\r\\n\\t]+")
    private val COLLAPSE_SPACES = Regex("\\s+")

    private data class NavSpec(val key: String, val defaultLabel: String, val iconKind: Int)

    private val DEFAULT_SPECS: List<NavSpec> = listOf(
        NavSpec("nav-home", "首页", HomeDock.ICON_HOME),
        NavSpec("nav-sources", "片源", HomeDock.ICON_SOURCES),
        NavSpec("nav-search", "搜索", HomeDock.ICON_SEARCH),
        NavSpec("nav-history", "历史", HomeDock.ICON_HISTORY),
        NavSpec("nav-live", "直播", HomeDock.ICON_LIVE),
        NavSpec("nav-favorites", "收藏", HomeDock.ICON_FAVORITE),
        NavSpec("nav-accounts", "网盘", HomeDock.ICON_ACCOUNT),
        NavSpec("nav-settings", "设置", HomeDock.ICON_SETTINGS),
    )

    private val SPEC_BY_KEY: Map<String, NavSpec> = DEFAULT_SPECS.associateBy { it.key }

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

    @JvmStatic
    fun isAlwaysVisible(key: String?): Boolean = key == "nav-home" || key == "nav-settings"

    @JvmStatic
    fun defaultModules(): List<Module> =
        DEFAULT_SPECS.map { spec ->
            Module(spec.key, spec.defaultLabel, spec.defaultLabel, spec.iconKind, true)
        }

    @JvmStatic
    fun sanitizeLabel(raw: String?, fallback: String?): String {
        val defaultValue = fallback.orEmpty()
        if (raw == null) return defaultValue
        var clean = raw.replace(CONTROL_CHARS, " ").replace(COLLAPSE_SPACES, " ").trim()
        if (clean.isEmpty()) return defaultValue
        if (clean.length > MAX_LABEL_LEN) {
            var end = MAX_LABEL_LEN
            if (end > 0 && Character.isHighSurrogate(clean[end - 1])) {
                end -= 1
            }
            clean = if (end <= 0) "" else clean.substring(0, end).trim()
        }
        return clean.ifEmpty { defaultValue }
    }

    @JvmStatic
    @JvmOverloads
    fun normalize(
        orderedKeys: List<String>?,
        customLabels: Map<String, String>?,
        customVisibility: Map<String, Boolean>? = null,
    ): List<Module> {
        val result = ArrayList<Module>(DEFAULT_SPECS.size)
        val emitted = LinkedHashSet<String>(DEFAULT_SPECS.size)

        fun appendIfNew(spec: NavSpec) {
            if (!emitted.add(spec.key)) return
            var customLabel = customLabels?.get(spec.key)
            if (spec.key == "nav-favorites" && customLabel == "我的") {
                customLabel = spec.defaultLabel
            }
            val label =
                if (customLabel != null) sanitizeLabel(customLabel, spec.defaultLabel)
                else spec.defaultLabel
            val isVisible =
                isAlwaysVisible(spec.key) ||
                    customVisibility == null ||
                    customVisibility[spec.key] != false
            result.add(Module(spec.key, label, spec.defaultLabel, spec.iconKind, isVisible))
        }

        orderedKeys?.forEach { key -> SPEC_BY_KEY[key]?.let(::appendIfNew) }
        DEFAULT_SPECS.forEach(::appendIfNew)
        return result
    }

    @JvmStatic
    fun move(current: List<Module>?, fromIndex: Int, toIndex: Int): List<Module> {
        val list = ArrayList(current ?: defaultModules())
        if (list.isEmpty()) return defaultModules()
        val src = fromIndex.coerceIn(0, list.lastIndex)
        val dst = toIndex.coerceIn(0, list.lastIndex)
        if (src == dst) return list
        val moved = list.removeAt(src)
        list.add(dst, moved)
        return list
    }

    @JvmStatic
    fun rename(current: List<Module>?, key: String?, newLabel: String?): List<Module> =
        (current ?: defaultModules()).map { mod ->
            if (mod.key == key) {
                Module(
                    mod.key,
                    sanitizeLabel(newLabel, mod.defaultLabel),
                    mod.defaultLabel,
                    mod.iconKind,
                    mod.visible,
                )
            } else {
                mod
            }
        }

    @JvmStatic
    fun setVisible(current: List<Module>?, key: String?, visible: Boolean): List<Module> =
        (current ?: defaultModules()).map { mod ->
            if (mod.key == key) {
                Module(
                    mod.key,
                    mod.label,
                    mod.defaultLabel,
                    mod.iconKind,
                    isAlwaysVisible(mod.key) || visible,
                )
            } else {
                mod
            }
        }

    @JvmStatic
    fun visibleModules(all: List<Module>?): List<Module> {
        val source = if (all.isNullOrEmpty()) defaultModules() else all
        val filtered = source.filter { it.visible || isAlwaysVisible(it.key) }
        return filtered.ifEmpty { defaultModules() }
    }

    @JvmStatic
    fun isDefault(modules: List<Module>?): Boolean {
        if (modules == null || modules.size != DEFAULT_SPECS.size) return true
        return DEFAULT_SPECS.indices.all { i ->
            val spec = DEFAULT_SPECS[i]
            val mod = modules[i]
            mod.key == spec.key && mod.label == spec.defaultLabel && mod.visible
        }
    }

    @JvmStatic
    fun toJson(modules: List<Module>?): String {
        val safe = normalizeFromModules(modules)
        val items = KinoJsonCodec.encodeArray(safe) { mod ->
            JSONObject()
                .put("key", mod.key)
                .put("label", mod.label)
                .put("defaultLabel", mod.defaultLabel)
                .put("visible", mod.visible)
                .put("locked", isAlwaysVisible(mod.key))
        }
        return try {
            JSONObject().put("items", items).toString()
        } catch (_: JSONException) {
            "{\"items\":[]}"
        }
    }

    @JvmStatic
    fun parseJson(raw: String?): List<Module> {
        if (raw.isNullOrBlank()) return defaultModules()
        val trimmed = raw.trim()
        val array =
            if (trimmed.startsWith("[")) {
                KinoJsonCodec.parseArrayOrNull(trimmed)
            } else {
                KinoJsonCodec.parseObjectOrNull(trimmed)?.optJSONArray("items")
            }
        if (array == null || array.length() == 0) return defaultModules()

        val keys = ArrayList<String>(array.length())
        val labels = LinkedHashMap<String, String>()
        val visibility = LinkedHashMap<String, Boolean>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val key = KinoJsonCodec.optSafeString(item, "key").trim()
            if (key.isEmpty()) continue
            keys.add(key)
            val label = KinoJsonCodec.optSafeString(item, "label")
            if (label.isNotBlank() && key !in labels) {
                labels[key] = label
            }
            if (item.has("visible") && key !in visibility) {
                visibility[key] = item.optBoolean("visible", true)
            }
        }
        return normalize(keys, labels, visibility)
    }

    @JvmStatic
    fun load(context: Context?): List<Module> {
        if (context == null) return defaultModules()
        return try {
            val prefs = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            parseJson(prefs.getString(KEY_CONFIG_JSON, ""))
        } catch (_: Exception) {
            defaultModules()
        }
    }

    @JvmStatic
    fun save(context: Context?, modules: List<Module>?) {
        if (context == null) return
        val normalized = normalizeFromModules(modules)
        val editor = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE).edit()
        if (isDefault(normalized)) {
            editor.remove(KEY_CONFIG_JSON).apply()
        } else {
            editor.putString(KEY_CONFIG_JSON, toJson(normalized)).apply()
        }
    }

    @JvmStatic
    fun reset(context: Context?) {
        context?.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            ?.edit()
            ?.remove(KEY_CONFIG_JSON)
            ?.apply()
    }

    @JvmStatic
    fun signature(context: Context?): String {
        if (context == null) return ""
        return try {
            context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .getString(KEY_CONFIG_JSON, "")
                .orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    fun summaryLabel(context: Context?): String {
        val all = load(context)
        if (isDefault(all)) return "默认顺序、显示与名称"
        val shown = visibleModules(all)
        val preview = shown.take(4).joinToString(" · ") { it.label }
        val suffix = if (shown.size > 4) "…" else ""
        val prefix = if (shown.size < all.size) "显示 ${shown.size}/${all.size} · " else ""
        return "$prefix$preview$suffix"
    }

    private fun normalizeFromModules(modules: List<Module>?): List<Module> {
        if (modules.isNullOrEmpty()) return defaultModules()
        val keys = ArrayList<String>(modules.size)
        val labels = LinkedHashMap<String, String>()
        val visibility = LinkedHashMap<String, Boolean>()
        for (mod in modules) {
            keys.add(mod.key)
            labels[mod.key] = mod.label
            visibility[mod.key] = mod.visible
        }
        return normalize(keys, labels, visibility)
    }
}
