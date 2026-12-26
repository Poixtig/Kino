// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.Calendar
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern

/**
 * Multi-schema catalog filter engine supporting TVBox/CSP/DRPY/T4 remote filter definitions,
 * MacCMS sub-category mapping, remote filter honoring detection, and local metadata filtering.
 */
internal object VideoFilters {
    private val TOKEN_SPLIT_PAT = Pattern.compile("[ /、,，;；|]+")
    private val GENRE_SUFFIX_PAT = Pattern.compile("[片剧漫]$")

    @JvmField val DIMENSIONS = arrayOf("class", "area", "year")
    @JvmField val LABELS = arrayOf("类型", "国家 / 地区", "年份")

    private const val MAX_REMOTE_GROUPS = 8
    private val ALLOWED_KEYS =
        setOf("class", "genre", "area", "region", "country", "year", "lang", "by", "letter")
    private val AREA_KEYS = setOf("area", "region", "country")
    private val CLASS_KEYS = setOf("class", "genre", "type", "cateid", "plot", "style")

    private val DEFAULT_CLASSES = arrayOf(
        "剧情", "喜剧", "动作", "爱情", "科幻", "悬疑", "犯罪", "惊悚", "动画", "纪录片",
    )
    private val DEFAULT_AREAS = arrayOf(
        "中国大陆", "中国香港", "中国台湾", "美国", "英国", "日本", "韩国", "法国", "印度", "泰国",
    )
    private val GENERIC_GENRE_WORDS = arrayOf(
        "电影", "电视剧", "连续剧", "剧集", "综艺", "动漫", "影视",
    )
    private val AREA_ALIASES = arrayOf(
        "中国大陆" to "大陆",
        "内地" to "大陆",
        "国产" to "大陆",
        "国语" to "大陆",
        "普通话" to "大陆",
        "中国香港" to "香港",
        "港剧" to "香港",
        "港片" to "香港",
        "粤语" to "香港",
        "中国台湾" to "台湾",
        "台剧" to "台湾",
        "欧美" to "美国",
        "好莱坞" to "美国",
        "美剧" to "美国",
        "韩剧" to "韩国",
        "韩语" to "韩国",
        "日剧" to "日本",
        "日语" to "日本",
        "日漫" to "日本",
        "英剧" to "英国",
        "泰剧" to "泰国",
    )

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
            return choices.firstOrNull { it.value == value }?.label ?: value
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
        return when {
            k == "year" ||
                k == "yr" ||
                (k == "11" && (l.contains("年") || l.isEmpty())) ||
                l.contains("年份") ||
                l.contains("年代") -> "year"
            AREA_KEYS.contains(k) ||
                l.contains("地区") ||
                l.contains("国家") ||
                l.contains("产地") ||
                l.contains("区域") -> "area"
            CLASS_KEYS.contains(k) ||
                l.contains("类型") ||
                l.contains("题材") ||
                l.contains("剧情") ||
                l.contains("分类") ||
                l.contains("风格") -> "class"
            else -> ""
        }
    }

    @JvmStatic
    fun definitions(home: String?, category: String?, videos: List<Cms.Video>?): List<Definition> {
        val remoteDefs = parseRemoteDefinitions(home, category)
        if (remoteDefs.isNotEmpty()) return remoteDefs

        val fallback = ArrayList<Definition>(DIMENSIONS.size)
        for (i in DIMENSIONS.indices) {
            val dim = DIMENSIONS[i]
            val def = Definition(dim, dim, LABELS[i], false)
            val values = LinkedHashSet<String>()
            when (dim) {
                "class" -> Collections.addAll(values, *DEFAULT_CLASSES)
                "area" -> Collections.addAll(values, *DEFAULT_AREAS)
                "year" -> {
                    val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                    for (yr in currentYear downTo currentYear - 15) values.add(yr.toString())
                }
            }
            if (videos != null) {
                for (video in videos) {
                    if (video == null) continue
                    val field =
                        when (dim) {
                            "class" -> video.genre
                            "area" -> video.area
                            else -> video.year
                        } ?: continue
                    for (rawToken in TOKEN_SPLIT_PAT.split(field)) {
                        val token = rawToken.trim()
                        if (token.isNotEmpty() && token.length <= 24 && values.size < 256) {
                            values.add(token)
                        }
                    }
                }
            }
            for (v in values) def.choices.add(Choice(v, v))
            fallback.add(def)
        }
        return fallback
    }

    @JvmStatic
    fun hasRemoteDefinitions(definitions: List<Definition>?): Boolean =
        definitions?.any { it.remote } ?: false

    @JvmStatic
    @JvmOverloads
    fun remoteValues(
        definitions: List<Definition>?,
        selected: MutableMap<String, String>?,
        includeHttpCmsFallback: Boolean = false,
    ): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (definitions == null || selected == null) return out
        for (def in definitions) {
            val chosen = selected[def.dimension]
            if (chosen.isNullOrEmpty()) continue
            if (def.remote) {
                out[def.key] = chosen
            } else if (includeHttpCmsFallback && allowedKey(def.dimension)) {
                out[def.dimension] =
                    if (def.dimension == "area") {
                        chosen
                            .replace("中国大陆", "大陆")
                            .replace("中国香港", "香港")
                            .replace("中国台湾", "台湾")
                    } else {
                        chosen
                    }
            }
        }
        return out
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
        return definitions.any { def ->
            def.dimension != excludedDimension &&
                !def.remote &&
                !selected[def.dimension].isNullOrEmpty()
        }
    }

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
        val activeName =
            categories.firstOrNull { it != null && it.id == activeCategoryId }?.name?.trim() ?: ""
        val parentFamily = detectMediaFamily(activeName)

        for (dim in arrayOf("class", "area")) {
            val def = definitions.firstOrNull { it.dimension == dim }
            if (def == null || def.remote) continue
            val chosen = selected[dim]
            if (chosen.isNullOrEmpty()) continue
            val label = def.labelFor(chosen)

            var bestCategory: Cms.Category? = null
            var bestScore = 0
            for (cand in categories) {
                if (cand == null || cand.id.isNullOrEmpty() || cand.id == activeCategoryId) continue
                val candName = cand.name?.trim() ?: ""
                if (candName.isEmpty()) continue
                val score = scoreSubCategory(candName, parentFamily, dim, label)
                if (score > bestScore) {
                    bestScore = score
                    bestCategory = cand
                }
            }
            if (bestCategory != null) {
                return SubCategoryMatch(bestCategory.id, bestCategory.name, dim)
            }
        }
        return null
    }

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

    @JvmStatic
    fun looksSourceHonored(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
    ): Boolean {
        if (videos.isNullOrEmpty() || definitions == null || selected.isNullOrEmpty()) return true
        for (def in definitions) {
            val chosen = selected[def.dimension]
            if (chosen.isNullOrEmpty()) continue
            if (def.dimension !in DIMENSIONS) continue
            val label = def.labelFor(chosen)
            var explicit = 0
            var matched = 0
            for (video in videos) {
                if (video == null) continue
                val value =
                    when (def.dimension) {
                        "year" -> video.year
                        "area" -> video.area
                        else -> video.genre
                    }
                val hasValue =
                    if (def.dimension == "class") isMeaningfulGenre(value) else !value.isNullOrBlank()
                if (!hasValue) continue
                explicit++
                if (matches(value, label, def.dimension)) matched++
            }
            if (explicit >= 3 && matched == 0) return false
        }
        return true
    }

    @JvmStatic
    fun apply(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
    ): List<Cms.Video> = filterVideos(videos, definitions, selected, includeRemote = false, excludedDim = null)

    @JvmStatic
    fun applyExcluding(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        excludedDimension: String?,
    ): List<Cms.Video> =
        filterVideos(videos, definitions, selected, includeRemote = false, excludedDim = excludedDimension)

    @JvmStatic
    fun applyAll(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        excludedDimension: String?,
    ): List<Cms.Video> =
        filterVideos(videos, definitions, selected, includeRemote = true, excludedDim = excludedDimension)

    @JvmStatic
    fun hasAnyFilterableMetadata(videos: List<Cms.Video>?): Boolean {
        if (videos == null) return false
        return videos.any { v ->
            v != null && (!v.year.isNullOrBlank() || !v.area.isNullOrBlank() || isMeaningfulGenre(v.genre))
        }
    }

    @JvmStatic
    fun matchesVideo(video: Cms.Video?, label: String?, dimension: String): Boolean {
        if (video == null) return false
        return when (dimension) {
            "year" ->
                if (!video.year.isNullOrBlank()) {
                    matches(video.year, label, "year")
                } else {
                    matches(joinNonBlank(video.remarks, video.tag, video.title), label, "year")
                }
            "area" ->
                if (!video.area.isNullOrBlank()) {
                    matches(video.area, label, "area")
                } else {
                    matches(
                        joinNonBlank(video.remarks, video.tag, video.description, video.title),
                        label,
                        "area",
                    )
                }
            else ->
                if (isMeaningfulGenre(video.genre)) {
                    matches(video.genre, label, "class") ||
                        matches(joinNonBlank(video.tag, video.remarks), label, "class")
                } else {
                    matches(
                        joinNonBlank(video.genre, video.tag, video.remarks, video.description, video.title),
                        label,
                        "class",
                    )
                }
        }
    }

    @JvmStatic
    fun matches(raw: String?, value: String?, dimension: String): Boolean {
        if (raw.isNullOrBlank() || value.isNullOrBlank()) return false
        val lhs = if (dimension == "area") canonicalizeArea(raw) else raw
        val rhs = if (dimension == "area") canonicalizeArea(value) else value
        if (dimension == "year") return containsBoundedDigits(lhs, rhs)

        val lowerLhs = lhs.lowercase(Locale.ROOT)
        val lowerRhs = rhs.lowercase(Locale.ROOT)
        if (lowerLhs.contains(lowerRhs)) return true
        if (dimension == "class" && lowerRhs.length > 2) {
            val stem = GENRE_SUFFIX_PAT.matcher(lowerRhs).replaceAll("")
            if (stem.length >= 2 && lowerLhs.contains(stem)) return true
        }
        return false
    }

    private fun parseRemoteDefinitions(home: String?, category: String?): List<Definition> {
        val out = ArrayList<Definition>()
        val usedDims = HashSet<String>()
        val usedKeys = HashSet<String>()
        try {
            val root = JSONObject(home ?: "{}")
            val groups = extractFilterGroups(root, category) ?: return out
            val limit = minOf(groups.length(), 32)
            for (i in 0 until limit) {
                if (out.size >= MAX_REMOTE_GROUPS) break
                val group = groups.optJSONObject(i) ?: continue
                val key = group.optString("key", "").trim()
                val rawLabel = group.optString("name", group.optString("title", "")).trim()
                if (key.isEmpty() || key.length > 64 || !usedKeys.add(key)) continue

                val values =
                    group.optJSONArray("value")
                        ?: group.optJSONArray("values")
                        ?: group.optJSONArray("options")
                        ?: group.optJSONArray("list")
                        ?: continue

                val canonical = dimension(key, rawLabel)
                val assignedDim =
                    when {
                        canonical.isNotEmpty() && !usedDims.contains(canonical) -> canonical
                        !usedDims.contains(key) -> key
                        else -> "ext:$key"
                    }
                val def = Definition(assignedDim, key, resolveGroupLabel(key, rawLabel, canonical), true)
                val seenVals = hashSetOf("")
                val valLimit = minOf(values.length(), 256)
                for (n in 0 until valLimit) {
                    val item = values.optJSONObject(n)
                    val value: String
                    val name: String
                    if (item == null) {
                        value = values.optString(n, "").trim()
                        name = value
                    } else {
                        value = item.optString("v", item.optString("value", item.optString("id", ""))).trim()
                        name = item.optString("n", item.optString("name", item.optString("title", value))).trim()
                    }
                    val isDefaultAll =
                        (name == "全部" || name == "不限") &&
                            (value.isEmpty() || value == "0" || value.equals("all", ignoreCase = true))
                    if (!isDefaultAll && value.isNotEmpty() && name.isNotEmpty() && seenVals.add(value)) {
                        def.choices.add(Choice(name, value))
                    }
                }
                if (def.choices.size > 1) {
                    usedDims.add(assignedDim)
                    out.add(def)
                }
            }
        } catch (_: JSONException) {
        }
        return out
    }

    private fun resolveGroupLabel(key: String?, rawLabel: String?, canonicalDim: String): String {
        if (!rawLabel.isNullOrBlank()) {
            val trimmed = rawLabel.trim()
            if (canonicalDim == "class" && (trimmed == "类型" || trimmed == "剧情")) return LABELS[0]
            if (canonicalDim == "area" && (trimmed == "地区" || trimmed == "国家")) return LABELS[1]
            if (canonicalDim == "year" && (trimmed == "年份" || trimmed == "年代")) return LABELS[2]
            return trimmed
        }
        return when (canonicalDim) {
            "class" -> LABELS[0]
            "area" -> LABELS[1]
            "year" -> LABELS[2]
            else ->
                when (key?.trim()?.lowercase(Locale.ROOT) ?: "") {
                    "by", "sort", "order" -> "排序"
                    "lang", "language" -> "语言"
                    "letter", "alpha" -> "字母"
                    "state", "status" -> "状态"
                    "tag", "tags" -> "标签"
                    else -> key?.trim() ?: "筛选"
                }
        }
    }

    private fun unwrapJson(raw: Any?): Any? {
        if (raw !is String) return raw
        val trimmed = raw.trim()
        return try {
            when {
                trimmed.startsWith("{") -> JSONObject(trimmed)
                trimmed.startsWith("[") -> JSONArray(trimmed)
                else -> raw
            }
        } catch (_: JSONException) {
            raw
        }
    }

    private fun coerceGroupArray(entry: Any?): JSONArray? =
        when (val unwrapped = unwrapJson(entry)) {
            is JSONArray -> unwrapped
            is JSONObject -> JSONArray().put(unwrapped)
            else -> null
        }

    private fun lookupCategoryName(root: JSONObject, categoryId: String): String {
        if (categoryId.isEmpty()) return ""
        val classes = root.optJSONArray("class") ?: return ""
        for (i in 0 until classes.length()) {
            val item = classes.optJSONObject(i) ?: continue
            if (item.optString("type_id", "").trim() == categoryId) {
                return item.optString("type_name", "").trim()
            }
        }
        return ""
    }

    private fun extractFilterGroups(root: JSONObject, category: String?): JSONArray? {
        val raw = unwrapJson(root.opt("filters")) ?: unwrapJson(root.opt("filter"))
        if (raw is JSONArray) return raw
        if (raw !is JSONObject) return null

        val cat = category ?: ""
        val trimmed = cat.trim()
        val catName = lookupCategoryName(root, trimmed)

        for (candidate in arrayOf(cat, trimmed, catName)) {
            if (candidate.isEmpty() || !raw.has(candidate)) continue
            val arr = coerceGroupArray(raw.opt(candidate))
            if (arr != null && arr.length() > 0) return arr
        }

        val keys = raw.keys()
        while (keys.hasNext()) {
            val k = keys.next() ?: continue
            val kt = k.trim()
            if ((trimmed.isNotEmpty() && kt.equals(trimmed, ignoreCase = true)) ||
                (catName.isNotEmpty() && kt.equals(catName, ignoreCase = true))
            ) {
                val arr = coerceGroupArray(raw.opt(k))
                if (arr != null && arr.length() > 0) return arr
            }
        }

        for (wildcard in arrayOf("all", "*")) {
            if (!raw.has(wildcard)) continue
            val arr = coerceGroupArray(raw.opt(wildcard))
            if (arr != null && arr.length() > 0) return arr
        }
        return null
    }

    private fun filterVideos(
        videos: List<Cms.Video>?,
        definitions: List<Definition>?,
        selected: Map<String, String>?,
        includeRemote: Boolean,
        excludedDim: String?,
    ): List<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (videos == null) return out
        for (video in videos) {
            var keep = true
            if (definitions != null && selected != null) {
                for (def in definitions) {
                    if (def.dimension == excludedDim) continue
                    val value = selected[def.dimension]
                    if (value.isNullOrEmpty()) continue
                    if (def.remote && (!includeRemote || def.dimension !in DIMENSIONS)) continue
                    if (!matchesVideo(video, def.labelFor(value), def.dimension)) {
                        keep = false
                        break
                    }
                }
            }
            if (keep) out.add(video)
        }
        return out
    }

    private fun detectMediaFamily(name: String?): String {
        if (name == null) return ""
        return when {
            name.contains("电影") || name.endsWith("片") -> "movie"
            name.contains("剧") -> "drama"
            name.contains("动漫") || name.contains("动画") -> "anime"
            name.contains("综艺") -> "variety"
            else -> ""
        }
    }

    private fun scoreSubCategory(
        candidateName: String,
        parentFamily: String,
        dim: String,
        label: String,
    ): Int {
        val candFamily = detectMediaFamily(candidateName)
        if (parentFamily.isNotEmpty() && candFamily.isNotEmpty() && parentFamily != candFamily) {
            return 0
        }
        if (dim == "class") {
            val stem = if (label.length > 2) GENRE_SUFFIX_PAT.matcher(label).replaceAll("") else label
            if (stem.length < 2) return 0
            return when {
                candidateName == label -> 100
                parentFamily == "movie" && (candidateName == "${stem}片" || candidateName == "${stem}电影") -> 95
                parentFamily == "drama" && candidateName == "${stem}剧" -> 95
                candidateName.contains(stem) ->
                    if (parentFamily.isNotEmpty() && parentFamily == candFamily) 80 else 60
                else -> 0
            }
        }
        if (dim == "area") {
            val normLabel = canonicalizeArea(label)
            val normCand = canonicalizeArea(candidateName)
            return when {
                normCand == normLabel -> 100
                normCand.contains(normLabel) ->
                    if (parentFamily.isNotEmpty() && parentFamily == candFamily) 90 else 55
                else -> 0
            }
        }
        return 0
    }

    private fun isMeaningfulGenre(raw: String?): Boolean {
        if (raw == null) return false
        var stripped: String = raw
        for (word in GENERIC_GENRE_WORDS) stripped = stripped.replace(word, "")
        return TOKEN_SPLIT_PAT.matcher(stripped).replaceAll("").trim().isNotEmpty()
    }

    private fun joinNonBlank(vararg parts: String?): String =
        parts.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.joinToString(" ")

    private fun canonicalizeArea(text: String): String {
        var result = text
        for ((from, to) in AREA_ALIASES) {
            result = result.replace(from, to)
        }
        return result
    }

    private fun containsBoundedDigits(haystack: String, needle: String): Boolean {
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            val leftOk = idx == 0 || haystack[idx - 1] !in '0'..'9'
            val rightIdx = idx + needle.length
            val rightOk = rightIdx == haystack.length || haystack[rightIdx] !in '0'..'9'
            if (leftOk && rightOk) return true
            idx = haystack.indexOf(needle, idx + 1)
        }
        return false
    }
}
