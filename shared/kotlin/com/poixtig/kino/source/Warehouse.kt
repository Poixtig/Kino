// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import java.io.IOException
import java.net.IDN
import java.net.MalformedURLException
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * Resolves multi-depot (nested warehouse) subscription catalogs with bounded
 * depth, request count, and wall-clock budget.
 */
object Warehouse {
    fun interface Reader {
        @Throws(Exception::class)
        fun read(url: String): String
    }

    fun interface Decoder {
        @Throws(Exception::class)
        fun decode(raw: String): JSONObject
    }

    fun interface Validator {
        @Throws(Exception::class)
        fun validate(raw: String, origin: String?)
    }

    const val DEPOTS: String = "_kino_depots"
    const val ORIGIN: String = "_kino_origin"
    const val ROOT: String = "_kino_warehouse"

    private const val MAX_ROWS_PER_FIELD = 256
    private const val MAX_NESTING_DEPTH = 6
    private const val MAX_FETCH_REQUESTS = 32
    private const val RESOLUTION_TIMEOUT_NS = 60_000_000_000L

    private val DEPOT_ARRAY_KEYS = arrayOf("urls", "storeHouse", "depots")
    private val RELATIVE_FILE_PATTERN = Regex("""[^\s]+\.[A-Za-z0-9]{1,8}(?:[?#].*)?""")

    @JvmStatic
    @Throws(Exception::class)
    fun depots(root: JSONObject, origin: String?): JSONArray {
        val result = JSONArray()
        val dedup = HashSet<String>()
        val baseUrl = origin?.takeIf { it.isNotEmpty() }?.let { runCatching { URL(it) }.getOrNull() }

        for (key in DEPOT_ARRAY_KEYS) {
            val list = root.optJSONArray(key) ?: continue
            val count = list.length().coerceAtMost(MAX_ROWS_PER_FIELD)
            for (idx in 0 until count) {
                val item = list.optJSONObject(idx) ?: continue
                val candidate = extractRawUrl(item)
                if (!isSupportedUrlRef(candidate)) continue
                val normalized = normalizeHttpUrl(candidate, baseUrl) ?: continue
                if (!dedup.add(normalized)) continue
                val displayName = extractDisplayName(item, result.length() + 1)
                result.put(JSONObject().put("name", displayName).put("url", normalized))
            }
        }
        return result
    }

    @JvmStatic
    fun isCatalog(json: JSONObject): Boolean {
        val hasSites = (json.optJSONArray("sites")?.length() ?: 0) > 0
        val hasLives = (json.optJSONArray("lives")?.length() ?: 0) > 0
        if (hasSites || hasLives || json.has("api")) return false
        return DEPOT_ARRAY_KEYS.any { json.has(it) }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun resolve(
        raw: String,
        origin: String?,
        reader: Reader,
        decoder: Decoder,
        validator: Validator,
    ): String {
        val parsedRoot = decoder.decode(raw)
        if (!isCatalog(parsedRoot)) {
            validator.validate(raw, origin)
            return raw
        }
        val traversal = CatalogTraversal(reader, decoder, validator)
        if (origin != null) traversal.visitedUrls.add(origin)
        val resolvedLeaf = traversal.descend(parsedRoot, origin, prefixLabel = "", depth = 0)
        val mergedDepots = JSONArray().apply {
            traversal.collectedDepots.values.forEach { put(it) }
        }
        return resolvedLeaf
            .put(DEPOTS, mergedDepots)
            .put(ROOT, origin ?: "")
            .toString()
    }

    /** Preserves the full warehouse directory and root reference when switching to a child depot. */
    @JvmStatic
    @Throws(Exception::class)
    fun retainDirectory(
        selectedRaw: String,
        selectedOrigin: String?,
        previousRaw: String,
        decoder: Decoder,
    ): String {
        val previousDoc = decoder.decode(previousRaw)
        val selectedDoc = decoder.decode(selectedRaw)
        val mergedByUrl = LinkedHashMap<String, JSONObject>()

        for (doc in arrayOf(previousDoc, selectedDoc)) {
            val depotList = doc.optJSONArray(DEPOTS) ?: continue
            for (idx in 0 until depotList.length()) {
                val item = depotList.optJSONObject(idx) ?: continue
                mergedByUrl[item.optString("url")] = item
            }
        }

        val combined = JSONArray().apply {
            mergedByUrl.values.forEach { put(it) }
        }
        return selectedDoc
            .put(DEPOTS, combined)
            .put(ROOT, previousDoc.optString(ROOT))
            .put(ORIGIN, selectedDoc.optString(ORIGIN, selectedOrigin ?: ""))
            .toString()
    }

    private fun extractRawUrl(row: JSONObject): String =
        Json.str(row, "url", "")
            .ifEmpty { Json.str(row, "sourceUrl", "") }
            .ifEmpty { Json.str(row, "api", "") }

    private fun extractDisplayName(row: JSONObject, fallbackIndex: Int): String =
        Json.str(row, "name", "")
            .ifEmpty { Json.str(row, "sourceName", "仓库 $fallbackIndex") }

    private fun isSupportedUrlRef(raw: String): Boolean {
        if (raw.isEmpty()) return false
        return raw.startsWith("http://") ||
            raw.startsWith("https://") ||
            raw.startsWith("/") ||
            raw.startsWith("./") ||
            raw.startsWith("../") ||
            RELATIVE_FILE_PATTERN.matches(raw)
    }

    private fun normalizeHttpUrl(raw: String, baseUrl: URL?): String? {
        return try {
            val resolved = if (baseUrl == null) URL(raw) else URL(baseUrl, raw)
            val proto = resolved.protocol
            if ((proto != "http" && proto != "https") ||
                resolved.userInfo != null ||
                resolved.host.isEmpty()
            ) {
                return null
            }
            URL(proto, IDN.toASCII(resolved.host), resolved.port, resolved.file).toString()
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: MalformedURLException) {
            null
        }
    }

    private class CatalogTraversal(
        private val reader: Reader,
        private val decoder: Decoder,
        private val validator: Validator,
    ) {
        val visitedUrls = HashSet<String>()
        val collectedDepots = LinkedHashMap<String, JSONObject>()
        private val deadlineNs: Long = System.nanoTime() + RESOLUTION_TIMEOUT_NS
        private var fetchCount: Int = 0

        @Throws(Exception::class)
        fun descend(node: JSONObject, origin: String?, prefixLabel: String, depth: Int): JSONObject {
            if (depth >= MAX_NESTING_DEPTH) {
                throw IOException("多仓嵌套超过 6 层")
            }
            val children = depots(node, origin)
            for (idx in 0 until children.length()) {
                val entry = children.getJSONObject(idx)
                if (prefixLabel.isNotEmpty()) {
                    entry.put("name", "$prefixLabel / ${entry.optString("name")}")
                }
                val entryUrl = entry.optString("url")
                if (!collectedDepots.containsKey(entryUrl)) {
                    collectedDepots[entryUrl] = entry
                }
            }

            for (idx in 0 until children.length()) {
                if (isBudgetExhausted()) break
                val entry = children.getJSONObject(idx)
                val targetUrl = entry.optString("url")
                if (!visitedUrls.add(targetUrl)) continue
                fetchCount++
                try {
                    val payload = reader.read(targetUrl)
                    val parsed = decoder.decode(payload)
                    if (isCatalog(parsed)) {
                        return descend(parsed, targetUrl, entry.optString("name"), depth + 1)
                    }
                    validator.validate(payload, targetUrl)
                    return parsed.put(ORIGIN, targetUrl)
                } catch (_: Exception) {
                    // Try the next sibling depot when this branch is unreachable or malformed.
                }
            }
            throw IOException("多仓没有可读取的子仓库，地址失效或存在循环引用")
        }

        private fun isBudgetExhausted(): Boolean =
            fetchCount >= MAX_FETCH_REQUESTS ||
                System.nanoTime() >= deadlineNs ||
                Thread.currentThread().isInterrupted
    }
}
