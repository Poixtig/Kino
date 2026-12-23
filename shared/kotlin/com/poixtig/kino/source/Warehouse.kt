// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import java.io.IOException
import java.net.IDN
import java.net.MalformedURLException
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/** Bounded nested catalog traversal shared by standard Android and API 14 Lite. */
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

    private val RELATIVE_FILE_EXT_REGEX = Regex("[^\\s]+\\.[a-zA-Z0-9]{1,8}(?:[?#].*)?")

    @JvmStatic
    @Throws(Exception::class)
    fun depots(root: JSONObject, origin: String?): JSONArray {
        val out = JSONArray()
        val seen = HashSet<String>()
        val fields = arrayOf("urls", "storeHouse", "depots")
        for (field in fields) {
            val rows = root.optJSONArray(field) ?: continue
            for (i in 0 until min(256, rows.length())) {
                val row = rows.optJSONObject(i) ?: continue
                val raw =
                    Json.str(row, "url", "")
                        .ifEmpty { Json.str(row, "sourceUrl", "") }
                        .ifEmpty { Json.str(row, "api", "") }
                if (raw.isEmpty() ||
                    !(raw.startsWith("http://") ||
                        raw.startsWith("https://") ||
                        raw.startsWith("/") ||
                        raw.startsWith("./") ||
                        raw.startsWith("../") ||
                        RELATIVE_FILE_EXT_REGEX.matches(raw))
                ) {
                    continue
                }
                try {
                    val u = if (origin.isNullOrEmpty()) URL(raw) else URL(URL(origin), raw)
                    if (!("http" == u.protocol || "https" == u.protocol) ||
                        u.userInfo != null ||
                        u.host.isEmpty()
                    ) {
                        continue
                    }
                    val url = URL(u.protocol, IDN.toASCII(u.host), u.port, u.file).toString()
                    if (!seen.add(url)) continue
                    val name =
                        Json.str(row, "name", "")
                            .ifEmpty { Json.str(row, "sourceName", "仓库 ${out.length() + 1}") }
                    out.put(JSONObject().put("name", name).put("url", url))
                } catch (_: IllegalArgumentException) {
                } catch (_: MalformedURLException) {
                }
            }
        }
        return out
    }

    @JvmStatic
    fun isCatalog(json: JSONObject): Boolean {
        val sites = json.optJSONArray("sites")
        val lives = json.optJSONArray("lives")
        return (sites == null || sites.length() == 0) &&
            (lives == null || lives.length() == 0) &&
            !json.has("api") &&
            (json.has("urls") || json.has("storeHouse") || json.has("depots"))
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
        val json = decoder.decode(raw)
        if (!isCatalog(json)) {
            validator.validate(raw, origin)
            return raw
        }
        val walk = Walk(reader, decoder, validator)
        if (origin != null) walk.seen.add(origin)
        val leaf = walk.visit(json, origin, "", 0)
        val directories = JSONArray()
        for (entry in walk.entries.values) directories.put(entry)
        return leaf.put(DEPOTS, directories).put(ROOT, origin ?: "").toString()
    }

    /** Preserve the root and other branches when the user selects a child warehouse. */
    @JvmStatic
    @Throws(Exception::class)
    fun retainDirectory(
        selectedRaw: String,
        selectedOrigin: String?,
        previousRaw: String,
        decoder: Decoder,
    ): String {
        val old = decoder.decode(previousRaw)
        val selected = decoder.decode(selectedRaw)
        val entries = LinkedHashMap<String, JSONObject>()
        for (document in arrayOf(old, selected)) {
            val rows = document.optJSONArray(DEPOTS) ?: continue
            for (i in 0 until rows.length()) {
                val entry = rows.optJSONObject(i) ?: continue
                entries[entry.optString("url")] = entry
            }
        }
        val rows = JSONArray()
        for (entry in entries.values) rows.put(entry)
        return selected.put(DEPOTS, rows)
            .put(ROOT, old.optString(ROOT))
            .put(ORIGIN, selected.optString(ORIGIN, selectedOrigin ?: ""))
            .toString()
    }

    private class Walk(
        val reader: Reader,
        val decoder: Decoder,
        val validator: Validator,
    ) {
        val seen = HashSet<String>()
        val entries = LinkedHashMap<String, JSONObject>()
        val deadline: Long = System.nanoTime() + 60_000_000_000L
        var requests: Int = 0

        @Throws(Exception::class)
        fun visit(root: JSONObject, origin: String?, parent: String, depth: Int): JSONObject {
            if (depth >= 6) throw IOException("多仓嵌套超过 6 层")
            val rows = depots(root, origin)
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (parent.isNotEmpty()) row.put("name", "$parent / ${row.optString("name")}")
                val u = row.optString("url")
                if (!entries.containsKey(u)) entries[u] = row
            }
            for (i in 0 until rows.length()) {
                if (requests >= 32 ||
                    System.nanoTime() >= deadline ||
                    Thread.currentThread().isInterrupted
                ) {
                    break
                }
                val row = rows.getJSONObject(i)
                val url = row.optString("url")
                if (!seen.add(url)) continue
                requests++
                try {
                    val raw = reader.read(url)
                    val parsed = decoder.decode(raw)
                    if (isCatalog(parsed)) {
                        return visit(parsed, url, row.optString("name"), depth + 1)
                    }
                    validator.validate(raw, url)
                    return parsed.put(ORIGIN, url)
                } catch (_: Exception) {
                }
            }
            throw IOException("多仓没有可读取的子仓库，地址失效或存在循环引用")
        }
    }
}
