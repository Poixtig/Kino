// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern

/** Normalizes playback metadata returned by a source, without persisting signed URLs. */
internal object MediaOptions {
    private val RX_INLINE_HEADER_KEY: Pattern =
        Pattern.compile("@(?i:Referer|User-Agent|Cookie|Origin|Authorization)=")
    private val TRIPLE_DOLLAR_PAT: Pattern = Pattern.compile("\\$\\$\\$")
    private val HEADER_KEY_PAT: Pattern = Pattern.compile("[A-Za-z0-9-]+")
    private val QUERY_OR_HASH_PAT: Pattern = Pattern.compile("[?#]")

    private val MESSAGE_KEYS = arrayOf("msg", "message", "tip")
    private val UA_KEYS = arrayOf("User-Agent", "UA", "ua")
    private val REFERER_KEYS = arrayOf("Referer", "referer")
    private val DANMAKU_KEYS = arrayOf("danmaku", "dm", "danmu", "danmuku", "barrage")
    private val MIME_KEYS = arrayOf("mimeType", "type", "format")

    // Kept for a single automatic recovery chain, even if a detail refresh or parser
    // replaces the episode object. A new user play starts with a fresh retry budget.
    private val RECOVERY_KEYS = arrayOf(
        "_lineHopCount",
        "_triedLines",
        "_freshReResolve",
        "_ioReconnectCount",
        "_eofReconnectCount",
        "_exoToMpvFallback",
        "_isoMpvFallback",
        "_mpvFallback",
        "_detectedIso"
    )

    @JvmStatic
    fun playerMessage(result: JSONObject?): String {
        if (result == null) return ""
        for (key in MESSAGE_KEYS) {
            val value = result.opt(key)
            if (value !is String) continue
            val message = value.trim()
            if (message.isNotEmpty() &&
                !"ok".equals(message, ignoreCase = true) &&
                !"success".equals(message, ignoreCase = true) &&
                "成功" != message
            ) {
                return message
            }
        }
        return ""
    }

    @JvmStatic
    @Throws(Exception::class)
    fun episode(site: Cms.Site, original: Cms.Episode, result: JSONObject): Cms.Episode {
        val out = Cms.Episode()
        out.name = original.name
        out.media = JSONObject(result.toString())
        if (!original.name.isNullOrEmpty()) {
            out.media.put("_episodeName", original.name)
        }
        copyRecoveryState(original, out)
        val qualities = JSONArray()
        val parserRequested = result.optInt("parse", 0) != 0 || result.optInt("jx", 0) != 0
        out.url = extractPlayUrl(result.opt("url"), qualities, parserRequested)
        if (out.url.isEmpty() &&
            !parserRequested &&
            Cms.isMedia(result.optString("playUrl")) &&
            !Cms.isNetdiskSharePage(result.optString("playUrl"))
        ) {
            out.url = ProxyAddress.rewrite(result.optString("playUrl").trim()) ?: ""
        }
        if (qualities.length() > 0) {
            for (i in 0 until qualities.length()) {
                val q = qualities.optJSONObject(i) ?: continue
                val inlineHeaders = LinkedHashMap<String, String>()
                val cleanUrl = stripInlineHeaders(q.optString("url", ""), inlineHeaders)
                if (cleanUrl.isNotEmpty()) {
                    q.put("url", cleanUrl)
                }
                if (inlineHeaders.isNotEmpty()) {
                    val qHeaders = q.optJSONObject("headers") ?: JSONObject()
                    for ((k, v) in inlineHeaders) {
                        qHeaders.put(k, v)
                    }
                    q.put("headers", qHeaders)
                }
            }
            out.media.put("qualities", qualities)
        }
        out.headers.putAll(Cms.inheritedHeaders(site.api, out.url, site.headers))
        Cms.mergeHeaders(
            out.headers, Cms.inheritedHeaders(original.url, out.url, original.headers)
        )
        var headerVal = result.opt("header")
        if (headerVal is String) {
            try {
                headerVal = JSONObject(headerVal)
            } catch (_: JSONException) {
            }
        }
        if (headerVal is JSONObject) headers(out.headers, headerVal)
        for (key in UA_KEYS) {
            val v = result.optString(key)
            if (v.isNotEmpty()) put(out.headers, "User-Agent", v)
        }
        for (key in REFERER_KEYS) {
            val v = result.optString(key)
            if (v.isNotEmpty()) put(out.headers, "Referer", v)
        }
        var subtitles = result.opt("subtitles")
            ?: result.opt("subs")
            ?: result.opt("subt")
            ?: result.opt("sub")
        if (subtitles is String) {
            val text = subtitles.trim()
            try {
                subtitles = when {
                    text.startsWith("[") -> JSONArray(text)
                    text.startsWith("{") -> JSONObject(text)
                    else -> text
                }
            } catch (_: JSONException) {
            }
        }
        val normalized = JSONArray()
        if (subtitles is JSONArray) {
            for (i in 0 until subtitles.length()) {
                subtitle(normalized, subtitles.opt(i), out.url)
            }
        } else if (subtitles != null) {
            subtitle(normalized, subtitles, out.url)
        }
        out.media.put("subtitles", normalized)
        val danmakuUrls = extractDanmakuUrls(result)
        if (danmakuUrls.isNotEmpty()) {
            out.media.put("danmaku", danmakuUrls[0])
            val dmArr = JSONArray()
            for (u in danmakuUrls) dmArr.put(u)
            out.media.put("danmakuList", dmArr)
        } else {
            out.media.remove("danmaku")
            out.media.remove("danmakuList")
        }
        out.url = stripInlineHeaders(out.url, out.headers)
        return out
    }

    @JvmStatic
    fun copyRecoveryState(previous: Cms.Episode?, next: Cms.Episode?) {
        if (next == null || next.media == null || previous === next) return
        val source = previous?.media
        if (source === next.media) return
        for (key in RECOVERY_KEYS) {
            if (source == null || !source.has(key)) {
                next.media.remove(key)
            } else {
                try {
                    next.media.put(key, source.get(key))
                } catch (_: JSONException) {
                }
            }
        }
    }

    @JvmStatic
    fun extractDanmakuUrl(result: JSONObject?): String {
        val urls = extractDanmakuUrls(result)
        return if (urls.isEmpty()) "" else urls[0]
    }

    @JvmStatic
    fun extractDanmakuUrls(result: JSONObject?): List<String> {
        if (result == null) return Collections.emptyList()
        val urls = LinkedHashSet<String>()
        for (key in DANMAKU_KEYS) {
            val v = result.opt(key)
            if (v != null && v !== JSONObject.NULL) {
                collectDanmakuCandidates(v, urls)
            }
        }
        val extra = result.optJSONObject("extra")
        if (extra != null) {
            for (key in DANMAKU_KEYS) {
                val v = extra.opt(key)
                if (v != null && v !== JSONObject.NULL) {
                    collectDanmakuCandidates(v, urls)
                }
            }
        }
        return ArrayList(urls)
    }

    private fun collectDanmakuCandidates(raw: Any?, out: MutableSet<String>) {
        if (raw == null || raw === JSONObject.NULL) return
        when (raw) {
            is String -> {
                val s = raw.trim()
                if (s.isEmpty()) return
                if (s.startsWith("[")) {
                    try {
                        collectDanmakuCandidates(JSONArray(s), out)
                        return
                    } catch (_: JSONException) {
                    }
                } else if (s.startsWith("{")) {
                    try {
                        collectDanmakuCandidates(JSONObject(s), out)
                        return
                    } catch (_: JSONException) {
                    }
                }
                if (s.contains("$$$")) {
                    for (part in TRIPLE_DOLLAR_PAT.split(s)) {
                        collectDanmakuCandidates(part, out)
                    }
                    return
                }
                if (s.contains("\$http://") || s.contains("\$https://") || s.contains("\$proxy://")) {
                    for (entry in s.split('#')) {
                        val dollar = entry.indexOf('$')
                        val cand = if (dollar >= 0) entry.substring(dollar + 1).trim() else entry.trim()
                        if (cand.isNotEmpty()) {
                            val rewritten = ProxyAddress.rewrite(cand)
                            if (!rewritten.isNullOrEmpty()) out.add(rewritten)
                        }
                    }
                    return
                }
                val rewritten = ProxyAddress.rewrite(s)
                if (!rewritten.isNullOrEmpty()) out.add(rewritten)
            }
            is JSONObject -> {
                val u = raw.optString(
                    "url",
                    raw.optString("uri", raw.optString("src", raw.optString("path", "")))
                ).trim()
                if (u.isNotEmpty()) {
                    collectDanmakuCandidates(u, out)
                }
            }
            is JSONArray -> {
                for (i in 0 until raw.length()) {
                    collectDanmakuCandidates(raw.opt(i), out)
                }
            }
        }
    }

    @JvmStatic
    fun looksLikePlayableUrl(s: String?): Boolean {
        if (s == null) return false
        val t = s.trim()
        if (t.isEmpty()) return false
        return Cms.isMedia(t) ||
            t.startsWith("magnet:?") ||
            t.regionMatches(0, "proxy://", 0, 8, ignoreCase = true) ||
            t.regionMatches(0, "push://", 0, 7, ignoreCase = true) ||
            t.startsWith("http://") ||
            t.startsWith("https://")
    }

    private fun normalizeCandidateUrl(raw: String?, parserRequested: Boolean): String {
        if (raw == null) return ""
        val t = raw.trim()
        if (t.isEmpty() || (!parserRequested && Cms.isNetdiskSharePage(t))) return ""
        return ProxyAddress.rewrite(t) ?: ""
    }

    private fun extractPlayUrl(
        rawUrl: Any?,
        qualities: JSONArray,
        parserRequested: Boolean
    ): String {
        if (rawUrl == null || rawUrl === JSONObject.NULL) return ""
        when (rawUrl) {
            is String -> {
                val s = rawUrl.trim()
                if (s.startsWith("[")) {
                    try {
                        return extractPlayUrl(JSONArray(s), qualities, parserRequested)
                    } catch (_: JSONException) {
                    }
                } else if (s.startsWith("{")) {
                    try {
                        return extractPlayUrl(JSONObject(s), qualities, parserRequested)
                    } catch (_: JSONException) {
                    }
                }
                return normalizeCandidateUrl(s, parserRequested)
            }
            is JSONObject -> {
                if (rawUrl.has("urls")) {
                    return extractPlayUrl(rawUrl.opt("urls"), qualities, parserRequested)
                }
                if (rawUrl.has("values")) {
                    return extractPlayUrl(rawUrl.opt("values"), qualities, parserRequested)
                }
                val u = rawUrl.optString("url", rawUrl.optString("playUrl", "")).trim()
                return normalizeCandidateUrl(u, parserRequested)
            }
            is JSONArray -> {
                if (rawUrl.length() == 0) return ""
                // Case 1: Array of JSONObjects [{"name":"...", "url":"..."}, ...]
                if (rawUrl.opt(0) is JSONObject) {
                    var firstUrl = ""
                    for (i in 0 until rawUrl.length()) {
                        val item = rawUrl.optJSONObject(i) ?: continue
                        val name = item.optString("name", item.optString("label", "线路 ${i + 1}"))
                        val u = normalizeCandidateUrl(item.optString("url", ""), parserRequested)
                        if (u.isNotEmpty()) {
                            if (firstUrl.isEmpty()) firstUrl = u
                            try {
                                qualities.put(JSONObject().put("name", name).put("url", u))
                            } catch (_: JSONException) {
                            }
                        }
                    }
                    return firstUrl
                }
                // Case 2: CatVod alternating ["代理原画", "https://...", "直连原画", "https://..."]
                if (rawUrl.length() >= 2 &&
                    !looksLikePlayableUrl(rawUrl.optString(0, "")) &&
                    looksLikePlayableUrl(rawUrl.optString(1, ""))
                ) {
                    var firstUrl = ""
                    var i = 0
                    while (i + 1 < rawUrl.length()) {
                        val label = rawUrl.optString(i, "画质 ${i / 2 + 1}").trim()
                        val u = normalizeCandidateUrl(rawUrl.optString(i + 1, ""), parserRequested)
                        if (u.isNotEmpty()) {
                            if (firstUrl.isEmpty()) firstUrl = u
                            try {
                                qualities.put(
                                    JSONObject()
                                        .put("name", label.ifEmpty { "画质 ${i / 2 + 1}" })
                                        .put("url", u)
                                )
                            } catch (_: JSONException) {
                            }
                        }
                        i += 2
                    }
                    if (firstUrl.isNotEmpty()) return firstUrl
                }
                // Case 3: Plain array of URLs ["https://media.example/1.m3u8"]
                var firstUrl = ""
                for (i in 0 until rawUrl.length()) {
                    val cand = normalizeCandidateUrl(rawUrl.optString(i, ""), parserRequested)
                    if (looksLikePlayableUrl(cand)) {
                        if (firstUrl.isEmpty()) firstUrl = cand
                        try {
                            qualities.put(
                                JSONObject()
                                    .put("name", "画质 ${qualities.length() + 1}")
                                    .put("url", cand)
                            )
                        } catch (_: JSONException) {
                        }
                    }
                }
                return firstUrl
            }
        }
        return ""
    }

    @JvmStatic
    fun stripInlineHeaders(rawUrl: String?, headers: MutableMap<String, String>): String {
        if (rawUrl.isNullOrEmpty()) return ""
        var url = rawUrl.trim()
        val pipe = url.indexOf('|')
        if (pipe > 0) {
            val tail = url.substring(pipe + 1)
            url = url.substring(0, pipe).trim()
            for (pair in tail.split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = pair.substring(0, eq).trim()
                    val v = pair.substring(eq + 1).trim()
                    put(headers, k, v)
                }
            }
        }
        val m = RX_INLINE_HEADER_KEY.matcher(url)
        var first = -1
        var start = 0
        var key: String? = null
        while (m.find()) {
            if (first < 0) first = m.start()
            if (key != null) put(headers, key, url.substring(start, m.start()))
            key = url.substring(m.start() + 1, m.end() - 1)
            start = m.end()
        }
        if (key != null) {
            put(headers, key, url.substring(start))
            url = url.substring(0, first).trim()
        }
        return ProxyAddress.rewrite(url) ?: ""
    }

    @JvmStatic
    fun put(target: MutableMap<String, String>, key: String?, value: String?) {
        if (key == null || value == null) return
        if (!HEADER_KEY_PAT.matcher(key).matches() || value.contains('\r') || value.contains('\n')) {
            return
        }
        val it = target.keys.iterator()
        while (it.hasNext()) {
            if (it.next().equals(key, ignoreCase = true)) it.remove()
        }
        target[key] = value
    }

    @JvmStatic
    fun headers(target: MutableMap<String, String>, obj: JSONObject?) {
        if (obj == null) return
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            put(target, key, obj.optString(key))
        }
    }

    @JvmStatic
    @Throws(JSONException::class)
    fun subtitle(target: JSONArray, value: Any?, origin: String?) {
        val item = when (value) {
            is JSONObject -> JSONObject(value.toString())
            is String -> JSONObject().put("url", value)
            else -> return
        }
        var url = item.optString("url", item.optString("uri"))
        if (!origin.isNullOrEmpty()) {
            try {
                url = URL(URL(origin), url).toString()
            } catch (_: Exception) {
            }
        }
        if (!Cms.isHttp(url) && !url.startsWith("content://") && !url.startsWith("file://")) return
        item.put("url", url)
        if (!item.has("name")) item.put("name", item.optString("label", "外挂字幕"))
        target.put(item)
    }

    @JvmStatic
    fun subtitleMime(uri: String?, declared: String?): String {
        if (!declared.isNullOrEmpty()) return declared
        val raw = uri ?: return "application/x-subrip"
        val path = QUERY_OR_HASH_PAT.split(raw, 2)[0].lowercase(Locale.ROOT)
        return when {
            path.endsWith(".vtt") -> "text/vtt"
            path.endsWith(".ass") || path.endsWith(".ssa") -> "text/x-ssa"
            path.endsWith(".sup") || path.endsWith(".pgs") -> "application/pgs"
            path.endsWith(".ttml") || path.endsWith(".xml") -> "application/ttml+xml"
            else -> "application/x-subrip"
        }
    }

    @JvmStatic
    fun mime(options: JSONObject?): String? {
        if (options == null) return null
        for (key in MIME_KEYS) {
            val raw = options.optString(key, "")
            val semi = raw.indexOf(';')
            val type = (if (semi >= 0) raw.substring(0, semi) else raw).trim().lowercase(Locale.ROOT)
            if (type == "hls" ||
                type == "m3u8" ||
                type == "application/x-mpegurl" ||
                type == "application/vnd.apple.mpegurl" ||
                type == "audio/mpegurl" ||
                type == "audio/x-mpegurl"
            ) {
                return "application/x-mpegURL"
            }
            if (type == "dash" || type == "mpd") return "application/dash+xml"
            if (type.contains('/') && type != "application/octet-stream") return type
        }
        return null
    }
}
