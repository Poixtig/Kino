// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.source.Json
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.TreeMap
import java.util.TreeSet

/**
 * Engine-accurate site route canonicalization (JSON, ext, headers, CSP jar) extracted from
 * [TvMultiSourceStore] with precompiled header-name regex and null-safe site parsing.
 */
internal object KinoMultiSourceRouteSignature {

    private val HEADER_NAME_REGEX = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    private val RELATIVE_EXT_FIELDS = arrayOf("json", "url", "rule")
    private val HEADER_CONTAINER_FIELDS = arrayOf("header", "headers")

    data class SiteRouteSignature(
        @JvmField val rawKey: String,
        @JvmField val type: Int,
        @JvmField val rawApi: String,
        @JvmField val resolvedApi: String,
        @JvmField val extSig: String,
        @JvmField val canonicalHeaders: String,
        @JvmField val effectiveJar: String,
        @JvmField val searchable: Boolean,
    ) {
        fun matches(cand: SiteRouteSignature?): Boolean {
            if (cand == null) return false
            if (rawKey != cand.rawKey) return false
            if (type != cand.type) return false
            if (searchable != cand.searchable) return false
            val hasExpectedApi = rawApi.isNotEmpty() || resolvedApi.isNotEmpty()
            if (hasExpectedApi) {
                val apiHit =
                    (rawApi.isNotEmpty() && (rawApi == cand.rawApi || rawApi == cand.resolvedApi)) ||
                        (resolvedApi.isNotEmpty() &&
                            (resolvedApi == cand.rawApi || resolvedApi == cand.resolvedApi))
                if (!apiHit) return false
            }
            if (extSig != cand.extSig) return false
            if (canonicalHeaders != cand.canonicalHeaders) return false
            if (type == 3 &&
                (effectiveJar.isNotEmpty() || cand.effectiveJar.isNotEmpty()) &&
                effectiveJar != cand.effectiveJar
            ) {
                return false
            }
            return true
        }
    }

    @JvmStatic
    fun canonicalJsonValue(value: Any?): String {
        if (value == null || value === JSONObject.NULL) return "null"
        if (value is JSONObject) {
            val keys = TreeSet<String>()
            val it = value.keys()
            while (it.hasNext()) keys.add(it.next())
            val sb = StringBuilder("{")
            var first = true
            for (k in keys) {
                if (!first) sb.append(',')
                first = false
                sb.append(JSONObject.quote(k)).append(':').append(canonicalJsonValue(value.opt(k)))
            }
            sb.append('}')
            return sb.toString()
        }
        if (value is JSONArray) {
            val sb = StringBuilder("[")
            for (i in 0 until value.length()) {
                if (i > 0) sb.append(',')
                sb.append(canonicalJsonValue(value.opt(i)))
            }
            sb.append(']')
            return sb.toString()
        }
        if (value is String) {
            return JSONObject.quote(value)
        }
        return value.toString()
    }

    private fun resolveRelativeJsonExtFields(obj: JSONObject, origin: String?): Any {
        if (origin.isNullOrBlank()) return obj
        return try {
            val copy = JSONObject(obj.toString())
            for (field in RELATIVE_EXT_FIELDS) {
                val rawVal = Cms.optSafeString(copy, field, null)?.trim()
                if (rawVal != null && (rawVal.startsWith("./") || rawVal.startsWith("../"))) {
                    copy.put(field, Cms.resolve(origin, rawVal))
                }
            }
            copy
        } catch (_: Throwable) {
            obj
        }
    }

    @JvmStatic
    fun canonicalExtSignature(
        ext: Any?,
        origin: String?,
        type: Int,
        alreadyParsedByCms: Boolean,
    ): String {
        if (ext == null || ext === JSONObject.NULL) return ""
        var effectiveExt: Any = ext
        if (!alreadyParsedByCms) {
            when (ext) {
                is String -> {
                    if ("null".equals(ext.trim(), ignoreCase = true)) return ""
                    if (!origin.isNullOrEmpty() &&
                        (ext.startsWith("./") || ext.startsWith("../"))
                    ) {
                        try {
                            val resolved = Cms.resolve(origin, ext)
                            if (!resolved.isNullOrEmpty()) {
                                effectiveExt = resolved
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
                is JSONObject -> {
                    effectiveExt = resolveRelativeJsonExtFields(ext, origin)
                }
            }
        }
        val rawValue = effectiveExt.toString()
        if (Cms.isHttp(rawValue)) {
            return "remote:" + rawValue.trim()
        }
        val trimmed = rawValue.trim()
        if (trimmed.isEmpty() || "null".equals(trimmed, ignoreCase = true)) {
            return ""
        }
        val transport = if (type == 4) (if (trimmed.length > 1000) "post:" else "get:") else ""
        if (effectiveExt is JSONObject || effectiveExt is JSONArray) {
            return transport + "json:" + canonicalJsonValue(effectiveExt)
        }
        if (trimmed.startsWith("{")) {
            try {
                return transport + "json:" + canonicalJsonValue(JSONObject(trimmed))
            } catch (_: Throwable) {
            }
        } else if (trimmed.startsWith("[")) {
            try {
                return transport + "json:" + canonicalJsonValue(JSONArray(trimmed))
            } catch (_: Throwable) {
            }
        }
        return transport + "literal:" + trimmed
    }

    @JvmStatic
    fun canonicalHeadersSignature(parsed: Cms.Site?, rawObj: JSONObject?, type: Int): String {
        val normalized = TreeMap<String, String>()
        val parsedHeaders = parsed?.headers
        if (!parsedHeaders.isNullOrEmpty()) {
            for ((kRaw, vRaw) in parsedHeaders.entries) {
                if (kRaw == null || vRaw == null) continue
                val k = kRaw.trim().lowercase(Locale.ROOT)
                val v = vRaw.trim()
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    normalized[k] = v
                }
            }
        } else {
            normalized["user-agent"] = Cms.USER_AGENT
            if (rawObj != null) {
                for (field in HEADER_CONTAINER_FIELDS) {
                    val hObj = if (rawObj.isNull(field)) null else rawObj.opt(field)
                    if (hObj is JSONObject) {
                        val it = hObj.keys()
                        while (it.hasNext()) {
                            val k = it.next()
                            val v = Cms.optSafeString(hObj, k, "").trim()
                            if (v.isEmpty() || v.contains("\r") || v.contains("\n")) continue
                            val lk = k.trim().lowercase(Locale.ROOT)
                            if (lk == "user-agent" ||
                                lk == "referer" ||
                                (type == 4 &&
                                    HEADER_NAME_REGEX.matches(k) &&
                                    lk != "content-length" &&
                                    lk != "transfer-encoding" &&
                                    lk != "connection")
                            ) {
                                normalized[lk] = v
                            }
                        }
                    }
                }
                val ua = Cms.optSafeString(rawObj, "ua", "").trim()
                if (ua.isNotEmpty() && !ua.contains("\r") && !ua.contains("\n")) {
                    normalized["user-agent"] = ua
                }
            }
        }
        val sb = StringBuilder()
        for ((k, v) in normalized.entries) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(k).append('=').append(v)
        }
        return sb.toString()
    }

    @JvmStatic
    fun extractSiteRoutes(
        subId: String?,
        rawJson: String?,
        origin: String?,
    ): List<SiteRouteSignature> {
        val out = ArrayList<SiteRouteSignature>()
        val parsedByKey = LinkedHashMap<String, Cms.Site>()
        var configSpider = ""
        try {
            val parsed = Cms.parseConfig(rawJson, origin)
            configSpider = parsed.spider?.trim().orEmpty()
            val parsedSites = parsed.sites
            if (parsedSites != null) {
                for (s in parsedSites) {
                    if (s == null || s.key.isNullOrEmpty()) continue
                    val rk = TvMultiSourceStore.stripOwnStableSuffix(subId, s.key).trim()
                    if (rk.isNotEmpty() &&
                        rk != "live-only-placeholder" &&
                        s.api != "csp_LivePlaceholder"
                    ) {
                        parsedByKey[rk] = s
                    }
                }
            }
        } catch (_: Throwable) {
        }
        val emittedKeys = HashSet<String>()
        try {
            val root = TvMultiSourceStore.parseRootOrEmpty(rawJson)
            if (configSpider.isEmpty()) {
                configSpider = Cms.optSafeString(root, "spider", "").trim()
            }
            val sites = root.optJSONArray("sites")
            if (sites != null) {
                for (i in 0 until sites.length()) {
                    val o = sites.optJSONObject(i) ?: continue
                    val rk =
                        TvMultiSourceStore.stripOwnStableSuffix(subId, o.optString("key", ""))
                            .trim()
                    val rawApi = Cms.optSafeString(o, "api", "").trim()
                    if (rk.isEmpty() ||
                        rk == "live-only-placeholder" ||
                        rawApi == "csp_LivePlaceholder"
                    ) {
                        continue
                    }
                    val parsed = parsedByKey[rk]
                    val type = parsed?.type ?: o.optInt("type", 0)
                    val resolvedApi =
                        if (parsed?.api != null && parsed.api.trim().isNotEmpty()) {
                            parsed.api.trim()
                        } else {
                            rawApi
                        }
                    val extObj = if (parsed != null) parsed.ext else o.opt("ext")
                    val extSig = canonicalExtSignature(extObj, origin, type, parsed != null)
                    val headersSig = canonicalHeadersSignature(parsed, o, type)
                    var effJar = ""
                    if (type == 3) {
                        val siteJar =
                            if (parsed?.jar != null) {
                                parsed.jar.trim()
                            } else {
                                Cms.optSafeString(o, "jar", "").trim()
                            }
                        if (siteJar.isNotEmpty()) {
                            effJar = siteJar
                        } else if (parsed != null && CspEngine.eligible(parsed)) {
                            effJar = configSpider
                        }
                    }
                    val searchable = parsed?.searchable ?: (Json.integer(o, "searchable", 1) != 0)
                    out.add(
                        SiteRouteSignature(
                            rk,
                            type,
                            rawApi,
                            resolvedApi,
                            extSig,
                            headersSig,
                            effJar,
                            searchable,
                        ),
                    )
                    emittedKeys.add(rk)
                }
            }
        } catch (_: Throwable) {
        }
        for ((rk, s) in parsedByKey.entries) {
            if (emittedKeys.contains(rk)) continue
            val api = s.api?.trim().orEmpty()
            val extSig = canonicalExtSignature(s.ext, origin, s.type, true)
            val headersSig = canonicalHeadersSignature(s, null, s.type)
            var effJar = ""
            if (s.type == 3) {
                val siteJar = s.jar?.trim().orEmpty()
                effJar =
                    if (siteJar.isNotEmpty()) {
                        siteJar
                    } else if (CspEngine.eligible(s)) {
                        configSpider
                    } else {
                        ""
                    }
            }
            out.add(
                SiteRouteSignature(
                    rk,
                    s.type,
                    api,
                    api,
                    extSig,
                    headersSig,
                    effJar,
                    s.searchable,
                ),
            )
        }
        return out
    }
}
