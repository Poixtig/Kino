// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern

/**
 * Source-advertised filter engine with multi-format TVBox/CSP/DRPY/T4 schema parsing, sub-category
 * resolution for MacCMS sources, remote-filter honoring verification, and local metadata fallback.
 */
internal object VideoFilters {
    private val RX_FILTER_TOKENS = Pattern.compile("[ /、,，;；|]+")
    private val RX_GENRE_TAIL = Pattern.compile("[片剧漫]$")
    private val RX_DELIM_STRIP = Pattern.compile("[ /、,，;；|]+")

    @JvmField val DIMENSIONS = arrayOf("class", "area", "year")
    @JvmField val LABELS = arrayOf("类型", "国家 / 地区", "年份")
    private const val MAX_REMOTE_GROUPS = 8

    private val ALLOWED_KEYS =
        setOf("class", "genre", "area", "region", "country", "year", "lang", "by", "letter")
    private val AREA_KEYS = setOf("area", "region", "country")
    private val CLASS_KEYS = setOf("class", "genre", "type", "cateid", "plot", "style")

    class Choice(
        @JvmField val label: String,
        @JvmField val value: String,
    )

    class Definition(
        @JvmField val dimension: String,
        @JvmField val key: String,
        @JvmField val label: String,
        @JvmField var remote: Boolean,
    ) {
        @JvmField val choices: MutableList<Choice> = ArrayList()

        init {
            choices.add(Choice("全部", ""))
        }

        fun labelFor(value: String?): String {
            if (value.isNullOrEmpty()) return "全部"
            for (choice in choices) {
                if (choice.value == value) return choice.label
            }
            return value
        }
    }

    class SubCategoryMatch(
        @JvmField val categoryId: String,
        @JvmField val categoryName: String,
        @JvmField val satisfiedDimension: String,
    )

    @JvmStatic
    fun allowedKey(key: String?): Boolean = key != null && ALLOWED_KEYS.contains(key)

    @JvmStatic
    fun dimension(key: String?, label: String?): String {
        val k = key?.trim()?.lowercase(Locale.ROOT) ?: ""
        val l = label?.trim() ?: ""
        if (k == "year" ||
            k == "yr" ||
            (k == "11" && (l.contains("年") || l.isEmpty())) ||
            l.contains("年份") ||
            l.contains("年代")
        ) {
            return "year"
        }
        if (AREA_KEYS.contains(k) ||
            l.contains("地区") ||
            l.contains("国家") ||
            l.contains("产地") ||
            l.contains("区域")
        ) {
            return "area"
        }
        if (CLASS_KEYS.contains(k) ||
            l.contains("类型") ||
            l.contains("题材") ||
            l.contains("剧情") ||
            l.contains("分类") ||
            l.contains("风格")
        ) {
            return "class"
        }
        return ""
    }

    private fun friendlyGroupLabel(key: String?, rawLabel: String?, canonicalDim: String): String {
        if (!rawLabel.isNullOrBlank()) {
            val trimmed = rawLabel.trim()
            if ("class" == canonicalDim && ("类型" == trimmed || "剧情" == trimmed)) return LABELS[0]
            if ("area" == canonicalDim && ("地区" == trimmed || "国家" == trimmed)) return LABELS[1]
            if ("year" == canonicalDim && ("年份" == trimmed || "年代" == trimmed)) return LABELS[2]
            return trimmed
        }
        if ("class" == canonicalDim) return LABELS[0]
        if ("area" == canonicalDim) return LABELS[1]
        if ("year" == canonicalDim) return LABELS[2]
        return when (key?.trim()?.lowercase(Locale.ROOT) ?: "") {
            "by", "sort", "order" -> "排序"
            "lang", "language" -> "语言"
            "letter", "alpha" -> "字母"
            "state", "status" -> "状态"
            "tag", "tags" -> "标签"
            else -> key?.trim() ?: "筛选"
        }
    }

    private fun unwrapJsonValue(raw: Any?): Any? {
        if (raw !is String) return raw
        val s = raw.trim()
        if (s.startsWith("{")) {
            try {
                return JSONObject(s)
            } catch (_: JSONException) {
            }
        } else if (s.startsWith("[")) {
            try {
                return JSONArray(s)
            } catch (_: JSONException) {
            }
        }
        return raw
    }

    private fun asGroupArray(entry: Any?): JSONArray? {
        val unwrapped = unwrapJsonValue(entry)
        if (unwrapped is JSONArray) return unwrapped
        if (unwrapped is JSONObject) return JSONArray().put(unwrapped)
        return null
    }

    private fun findCategoryName(root: JSONObject?, categoryId: String?): String {
        if (root == null || categoryId.isNullOrEmpty()) return ""
        val classes = root.optJSONArray("class") ?: return ""
        val trimmed = categoryId.trim()
        for (i in 0 until classes.length()) {
            val item = classes.optJSONObject(i) ?: continue
            val id = item.optString("type_id", "").trim()
            if (id == trimmed) {
                return item.optString("type_name", "").trim()
            }
        }
        return ""
    }

    private fun extractGroups(root: JSONObject?, category: String?): JSONArray? {
        if (root == null) return null
        var filters = unwrapJsonValue(root.opt("filters"))
        if (filters == null) filters = unwrapJsonValue(root.opt("filter"))
        if (filters is JSONArray) return filters
        if (filters !is JSONObject) return null
        val map = filters
        val cat = category ?: ""
        val trimmed = cat.trim()
        val catName = findCategoryName(root, trimmed)

        // 1. Exact ID, trimmed ID, or category type_name
        for (candidate in arrayOf(cat, trimmed, catName)) {
            if (candidate.isEmpty()) continue
            if (map.has(candidate)) {
                val found = asGroupArray(map.opt(candidate))
                if (found != null && found.length() > 0) return found
            }
        }
        // 2. Case-insensitive / trimmed key match
        val keys = map.keys()
        while (keys.hasNext()) {
            val k = keys.next() ?: continue
            val kt = k.trim()
            if ((trimmed.isNotEmpty() && kt.equals(trimmed, ignoreCase = true)) ||
                (catName.isNotEmpty() && kt.equals(catName, ignoreCase = true))
            ) {
                val found = asGroupArray(map.opt(k))
                if (found != null && found.length() > 0) return found
            }
        }
        // 3. Global wildcard fallback if provided by the source
        for (wildcard in arrayOf("all", "*")) {
            if (map.has(wildcard)) {
                val found = asGroupArray(map.opt(wildcard))
                if (found != null && found.length() > 0) return found
            }
        }
        return null
    }

    @JvmStatic
    fun definitions(home: String?, category: String?, videos: List<Cms.Video>?): List<Definition> {
        val remoteList = ArrayList<Definition>()
        val usedDimensions = HashSet<String>()
        val usedKeys = HashSet<String>()
        try {
            val root = JSONObject(home ?: "{}")
            val groups = extractGroups(root, category)
            if (groups != null) {
                val groupLimit = minOf(groups.length(), 32)
                for (i in 0 until groupLimit) {
                    if (remoteList.size >= MAX_REMOTE_GROUPS) break
                    val group = groups.optJSONObject(i) ?: continue
                    val key = group.optString("key", "").trim()
                    val rawLabel = group.optString("name", group.optString("title", "")).trim()
                    if (key.isEmpty() || key.length > 64) continue
                    if (!usedKeys.add(key)) continue

                    val values =
                        group.optJSONArray("value")
                            ?: group.optJSONArray("values")
                            ?: group.optJSONArray("options")
                            ?: group.optJSONArray("list")
                            ?: continue

                    val canonicalDim = dimension(key, rawLabel)
                    val assignedDim =
                        when {
                            canonicalDim.isNotEmpty() && !usedDimensions.contains(canonicalDim) ->
                                canonicalDim
                            !usedDimensions.contains(key) -> key
                            else -> "ext:$key"
                        }
                    val displayLabel = friendlyGroupLabel(key, rawLabel, canonicalDim)
                    val def = Definition(assignedDim, key, displayLabel, true)
                    val seen = HashSet<String>()
                    seen.add("")
                    val valLimit = minOf(values.length(), 256)
                    for (n in 0 until valLimit) {
                        val item = values.optJSONObject(n)
                        val value: String
                        val name: String
                        if (item == null) {
                            value = values.optString(n, "").trim()
                            name = value
                        } else {
                            value =
                                item.optString("v", item.optString("value", item.optString("id", "")))
                                    .trim()
                            name =
                                item.optString(
                                        "n",
                                        item.optString("name", item.optString("title", value)),
                                    )
                                    .trim()
                        }
                        if (("全部" == name || "不限" == name) &&
                            (value.isEmpty() || "0" == value || "all".equals(value, ignoreCase = true))
                        ) {
                            continue
                        }
                        if (value.isNotEmpty() && name.isNotEmpty() && seen.add(value)) {
                            def.choices.add(Choice(name, value))
                        }
                    }
                    if (def.choices.size > 1) {
                        usedDimensions.add(assignedDim)
                        remoteList.add(def)
                    }
                }
            }
        } catch (_: JSONException) {
        }
        if (remoteList.isNotEmpty()) return remoteList

        val result = ArrayList<Definition>(DIMENSIONS.size)
        for (i in DIMENSIONS.indices) {
            val dim = DIMENSIONS[i]
            val def = Definition(dim, dim, LABELS[i], false)
            val values = LinkedHashSet<String>()
            if (dim == "class") {
                Collections.addAll(
                    values,
                    "剧情", "喜剧", "动作", "爱情", "科幻", "悬疑", "犯罪", "惊悚", "动画", "纪录片",
                )
            }
            if (dim == "area") {
                Collections.addAll(
                    values,
                    "中国大陆", "中国香港", "中国台湾", "美国", "英国", "日本", "韩国", "法国", "印度", "泰国",
                )
            }
            if (dim == "year") {
                val year = Calendar.getInstance().get(Calendar.YEAR)
                for (n in year downTo year - 15) values.add(n.toString())
            }
            if (videos != null) {
                for (video in videos) {
                    if (video == null) continue
                    val raw =
                        when (dim) {
                            "class" -> video.genre
                            "area" -> video.area
                            else -> video.year
                        }
                    if (raw != null) {
                        for (token in RX_FILTER_TOKENS.split(raw)) {
                            val value = token.trim()
                            if (value.isNotEmpty() && value.length <= 24 && values.size < 256) {
                                values.add(value)
                            }
                        }
                    }
                }
            }
            for (value in values) def.choices.add(Choice(value, value))
            result.add(def)
        }
        return result
    }

    @JvmStatic
    fun hasRemoteDefinitions(definitions: List<Definition>?): Boolean {
        if (definitions == null) return false
        return definitions.any { it.remote }
    }

    @JvmStatic
    @JvmOverloads
    fun remoteValues(
        definitions: List<Definition>?,
        selected: MutableMap<String, String>?,
        includeHttpCmsFallback: Boolean = false,
    ): MutableMap<String, String> {
        val values = LinkedHashMap<String, String>()
        if (definitions == null || selected == null) return values
        for (def in definitions) {
            val value = selected[def.dimension]
            if (value.isNullOrEmpty()) continue
            if (def.remote) {
                values[def.key] = value
            } else if (includeHttpCmsFallback && allowedKey(def.dimension)) {
                val queryValue =
                    if (def.dimension == "area") {
                        value
                            .replace("中国大陆", "大陆")
                            .replace("中国香港", "香港")
                            .replace("中国台湾", "台湾")
                    } else {
                        value
                    }
                values[def.dimension] = queryValue
            }
        }
        return values
    }

    @JvmStatic
    fun hasLocal(definitions: List<Definition>?, selected: Map<String, String>?): Boolean =
        hasLocalExcluding(definitions, selected, null)

    @JvmStatic
    fun hasLocalExcluding(
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        excludedDimension: String?,
    ): Boolean {
        if (definitions == null || selected == null) return false
        for (def in definitions) {
            if (excludedDimension != null && excludedDimension == def.dimension) continue
            val value = selected[def.dimension]
            if (!def.remote && !value.isNullOrEmpty()) return true
        }
        return false
    }

    /**
     * Resolves a concrete sub-category from `categories` when the active category has no
     * server-side remote filter schema (e.g. MacCMS "电影" + "喜剧" -> "喜剧片", "连续剧" + "美国" ->
     * "欧美剧").
     */
    @JvmStatic
    fun resolveMatchingSubCategory(
        categories: List<Cms.Category>?,
        activeCategoryId: String?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
    ): SubCategoryMatch? {
        if (categories == null ||
            categories.size < 2 ||
            activeCategoryId.isNullOrEmpty() ||
            definitions == null ||
            selected.isNullOrEmpty()
        ) {
            return null
        }
        var activeName = ""
        for (c in categories) {
            if (c != null && activeCategoryId == c.id) {
                activeName = c.name?.trim() ?: ""
                break
            }
        }
        val family = mediaFamily(activeName)
        for (dim in arrayOf("class", "area")) {
            val def = findDefinition(definitions, dim)
            if (def == null || def.remote) continue
            val value = selected[dim]
            if (value.isNullOrEmpty()) continue
            val label = def.labelFor(value)
            var best: Cms.Category? = null
            var bestScore = 0
            for (candidate in categories) {
                if (candidate == null ||
                    candidate.id.isNullOrEmpty() ||
                    candidate.id == activeCategoryId
                ) {
                    continue
                }
                val cname = candidate.name?.trim() ?: ""
                if (cname.isEmpty()) continue
                val score = scoreSubCategoryCandidate(cname, family, dim, label)
                if (score > bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
            if (best != null) {
                return SubCategoryMatch(best.id, best.name, dim)
            }
        }
        return null
    }

    private fun findDefinition(definitions: List<Definition>, dimension: String): Definition? {
        for (def in definitions) {
            if (dimension == def.dimension) return def
        }
        return null
    }

    private fun mediaFamily(name: String?): String {
        if (name == null) return ""
        if (name.contains("电影") || name.endsWith("片")) return "movie"
        if (name.contains("剧")) return "drama"
        if (name.contains("动漫") || name.contains("动画")) return "anime"
        if (name.contains("综艺")) return "variety"
        return ""
    }

    private fun scoreSubCategoryCandidate(
        candidateName: String,
        parentFamily: String,
        dim: String,
        label: String,
    ): Int {
        val candFamily = mediaFamily(candidateName)
        if (parentFamily.isNotEmpty() && candFamily.isNotEmpty() && parentFamily != candFamily) {
            return 0
        }
        if ("class" == dim) {
            val stem = if (label.length > 2) RX_GENRE_TAIL.matcher(label).replaceAll("") else label
            if (stem.length < 2) return 0
            if (candidateName == label) return 100
            if ("movie" == parentFamily &&
                (candidateName == "${stem}片" || candidateName == "${stem}电影")
            ) {
                return 95
            }
            if ("drama" == parentFamily && candidateName == "${stem}剧") return 95
            if (candidateName.contains(stem)) {
                return if (parentFamily.isNotEmpty() && parentFamily == candFamily) 80 else 60
            }
            return 0
        }
        if ("area" == dim) {
            val normLabel = normalizeAreaText(label)
            val normCand = normalizeAreaText(candidateName)
            if (normCand == normLabel) return 100
            if (normCand.contains(normLabel)) {
                return if (parentFamily.isNotEmpty() && parentFamily == candFamily) 90 else 55
            }
        }
        return 0
    }

    /**
     * Detects when a remote source returned the exact same video ID sequence as the cached
     * unfiltered first page, proving it ignored the sent filter parameters.
     */
    @JvmStatic
    fun isIdenticalListing(unfiltered: List<Cms.Video>?, filtered: List<Cms.Video>?): Boolean {
        if (unfiltered == null || filtered == null) return false
        if (unfiltered.size < 4 || unfiltered.size != filtered.size) return false
        for (i in unfiltered.indices) {
            val idA = unfiltered[i]?.id ?: ""
            val idB = filtered[i]?.id ?: ""
            if (idA.isEmpty() || idA != idB) return false
        }
        return true
    }

    /**
     * Checks whether a remote source actually honored selected metadata filters (`year`, `area`,
     * `class`). When cards omit metadata we still trust the source (`true`); only when multiple
     * cards expose explicit metadata and zero match the requested filter do we return `false`.
     */
    @JvmStatic
    fun looksSourceHonored(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
    ): Boolean {
        if (videos.isNullOrEmpty() || definitions == null || selected.isNullOrEmpty()) return true
        for (def in definitions) {
            val value = selected[def.dimension]
            if (value.isNullOrEmpty()) continue
            if ("year" != def.dimension && "area" != def.dimension && "class" != def.dimension) {
                continue
            }
            val label = def.labelFor(value)
            var explicitCount = 0
            var matchCount = 0
            for (v in videos) {
                if (v == null) continue
                val field =
                    when (def.dimension) {
                        "year" -> v.year
                        "area" -> v.area
                        else -> v.genre
                    }
                val hasExplicit =
                    if ("class" == def.dimension) meaningfulGenre(field)
                    else !field.isNullOrBlank()
                if (!hasExplicit) continue
                explicitCount++
                if (matches(field, label, def.dimension)) matchCount++
            }
            if (explicitCount >= 3 && matchCount == 0) return false
        }
        return true
    }

    @JvmStatic
    fun apply(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
    ): List<Cms.Video> = applyInternal(videos, definitions, selected, false, null)

    @JvmStatic
    fun applyExcluding(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        excludedDimension: String?,
    ): List<Cms.Video> = applyInternal(videos, definitions, selected, false, excludedDimension)

    /**
     * Applies local metadata filtering even for dimensions marked `remote=true`, used as a verified
     * fallback when the remote server/spider ignored the requested filter parameters.
     */
    @JvmStatic
    fun applyAll(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        excludedDimension: String?,
    ): List<Cms.Video> = applyInternal(videos, definitions, selected, true, excludedDimension)

    private fun applyInternal(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        includeRemoteMetadataDims: Boolean,
        excludedDimension: String?,
    ): List<Cms.Video> {
        val result = ArrayList<Cms.Video>()
        if (videos == null) return result
        for (video in videos) {
            var match = true
            if (definitions != null && selected != null) {
                for (def in definitions) {
                    if (excludedDimension != null && excludedDimension == def.dimension) continue
                    val value = selected[def.dimension]
                    if (value.isNullOrEmpty()) continue
                    if (def.remote) {
                        if (!includeRemoteMetadataDims) continue
                        if ("class" != def.dimension &&
                            "area" != def.dimension &&
                            "year" != def.dimension
                        ) {
                            continue
                        }
                    }
                    if (!matchesVideo(video, def.labelFor(value), def.dimension)) {
                        match = false
                        break
                    }
                }
            }
            if (match) result.add(video)
        }
        return result
    }

    @JvmStatic
    fun hasAnyFilterableMetadata(videos: List<Cms.Video>?): Boolean {
        if (videos == null) return false
        for (v in videos) {
            if (v == null) continue
            if (!v.year.isNullOrBlank() || !v.area.isNullOrBlank() || meaningfulGenre(v.genre)) {
                return true
            }
        }
        return false
    }

    private fun meaningfulGenre(raw: String?): Boolean {
        if (raw == null) return false
        var cleaned =
            raw.replace("电影", "")
                .replace("电视剧", "")
                .replace("连续剧", "")
                .replace("剧集", "")
                .replace("综艺", "")
                .replace("动漫", "")
                .replace("影视", "")
        cleaned = RX_DELIM_STRIP.matcher(cleaned).replaceAll("").trim()
        return cleaned.isNotEmpty()
    }

    private fun joinFields(vararg parts: String?): String {
        val sb = StringBuilder()
        for (p in parts) {
            if (!p.isNullOrBlank()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(p.trim())
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun matchesVideo(video: Cms.Video?, label: String?, dimension: String): Boolean {
        if (video == null) return false
        if (dimension == "year") {
            return if (!video.year.isNullOrBlank()) {
                matches(video.year, label, "year")
            } else {
                matches(joinFields(video.remarks, video.tag, video.title), label, "year")
            }
        }
        if (dimension == "area") {
            return if (!video.area.isNullOrBlank()) {
                matches(video.area, label, "area")
            } else {
                matches(
                    joinFields(video.remarks, video.tag, video.description, video.title),
                    label,
                    "area",
                )
            }
        }
        if (meaningfulGenre(video.genre)) {
            return matches(video.genre, label, "class") ||
                matches(joinFields(video.tag, video.remarks), label, "class")
        }
        return matches(
            joinFields(video.genre, video.tag, video.remarks, video.description, video.title),
            label,
            "class",
        )
    }

    private fun normalizeAreaText(s: String): String =
        s.replace("中国大陆", "大陆")
            .replace("内地", "大陆")
            .replace("国产", "大陆")
            .replace("国语", "大陆")
            .replace("普通话", "大陆")
            .replace("中国香港", "香港")
            .replace("港剧", "香港")
            .replace("港片", "香港")
            .replace("粤语", "香港")
            .replace("中国台湾", "台湾")
            .replace("台剧", "台湾")
            .replace("欧美", "美国")
            .replace("好莱坞", "美国")
            .replace("美剧", "美国")
            .replace("韩剧", "韩国")
            .replace("韩语", "韩国")
            .replace("日剧", "日本")
            .replace("日语", "日本")
            .replace("日漫", "日本")
            .replace("英剧", "英国")
            .replace("泰剧", "泰国")

    private fun containsDigitBounded(haystack: String, needle: String): Boolean {
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            val beforeOk = idx == 0 || haystack[idx - 1] !in '0'..'9'
            val afterIdx = idx + needle.length
            val afterOk = afterIdx == haystack.length || haystack[afterIdx] !in '0'..'9'
            if (beforeOk && afterOk) return true
            idx = haystack.indexOf(needle, idx + 1)
        }
        return false
    }

    @JvmStatic
    fun matches(raw: String?, value: String?, dimension: String): Boolean {
        if (raw.isNullOrBlank() || value.isNullOrBlank()) return false
        var effectiveRaw: String = raw
        var effectiveVal: String = value
        if (dimension == "area") {
            effectiveRaw = normalizeAreaText(effectiveRaw)
            effectiveVal = normalizeAreaText(effectiveVal)
        }
        if (dimension == "year") {
            return containsDigitBounded(effectiveRaw, effectiveVal)
        }
        val lowerRaw = effectiveRaw.lowercase(Locale.ROOT)
        val lowerVal = effectiveVal.lowercase(Locale.ROOT)
        if (lowerRaw.contains(lowerVal)) return true
        if (dimension == "class" && lowerVal.length > 2) {
            val stem = RX_GENRE_TAIL.matcher(lowerVal).replaceAll("")
            if (stem.length >= 2 && lowerRaw.contains(stem)) return true
        }
        return false
    }
}
