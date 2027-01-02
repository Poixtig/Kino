// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import org.json.JSONObject

/** TVBox type-4 HTTP API. This is a protocol adapter, not a remote plugin host. */
class HttpT4Engine(private val site: Cms.Site) : SourceEngine {
    private var extensionCache: String? = null

    init {
        if (!eligible(site)) throw IllegalArgumentException("Unsupported T4 source")
    }

    @Synchronized
    @Throws(Exception::class)
    private fun extension(): String {
        extensionCache?.let { return it }
        var value = if (site.ext == null || site.ext === JSONObject.NULL) "" else site.ext.toString()
        if (Cms.isHttp(value)) {
            value = Cms.fetch(value, Cms.inheritedHeaders(site.api, value, site.headers))
        }
        val trimmed = value.trim()
        extensionCache = trimmed
        return trimmed
    }

    @Throws(Exception::class)
    private fun call(vararg pairs: String): String {
        val ext = extension()
        val params = LinkedHashMap<String, String>()
        var i = 0
        while (i < pairs.size) {
            params[pairs[i]] = pairs[i + 1]
            i += 2
        }
        if (ext.isNotEmpty()) params["extend"] = ext
        val flat = Array(params.size * 2) { "" }
        var idx = 0
        for ((k, v) in params) {
            flat[idx++] = k
            flat[idx++] = v
        }
        val raw =
            if (ext.length > 1000) Cms.fetch(site.api, site.headers, params)
            else Cms.fetch(Cms.query(site.api, *flat), site.headers)
        // HTML/error pages must not turn into an apparently empty catalogue.
        return JSONObject(raw).toString()
    }

    @Throws(Exception::class)
    override fun home(): String = call("filter", "true")

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String = category(id, page, emptyMap())

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String {
        // Android 6 has no java.util.Base64. The shared codec is API-23 safe.
        val encoded =
            Cms.basicAuthorization(JSONObject(filters ?: emptyMap<String, String>()).toString())
                .substring(6)
                .replace('+', '-')
                .replace('/', '_')
        return call("ac", "detail", "t", id ?: "", "pg", page.toString(), "ext", encoded)
    }

    @Throws(Exception::class)
    override fun detail(id: String?): String = call("ac", "detail", "ids", id ?: "")

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String =
        call("wd", keyword ?: "", "quick", "false", "pg", page.toString())

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String = call("play", id ?: "", "flag", flag ?: "")

    @Throws(Exception::class)
    override fun action(action: String?): String {
        val raw = action?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        if (raw.startsWith("{")) {
            try {
                val obj = JSONObject(raw)
                val aid = obj.optString("actionId", "").trim()
                if (aid.isNotEmpty()) {
                    return call("ac", "action", "action", aid, "value", raw)
                }
            } catch (_: Exception) {
            }
        }
        return call("ac", "action", "action", raw)
    }

    override fun requiresExternalRuntime(): Boolean = false

    companion object {
        @JvmStatic
        fun eligible(site: Cms.Site): Boolean = site.type == 4 && Cms.isHttp(site.api)
    }
}
