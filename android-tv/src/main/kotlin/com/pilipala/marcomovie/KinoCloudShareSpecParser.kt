// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONObject

/**
 * Pure parsing and URL-probing helpers extracted from [TvCloudShareResolver]:
 * Quark/UC share spec parsing (JSON / Base64 / mmquark URI / delimited tuples)
 * with precompiled patterns, plus cross-origin-safe UC non-VIP nag-clip probing.
 */
internal object KinoCloudShareSpecParser {

    private val HEX32_REGEX = Regex("[0-9a-fA-F]{32}")
    private val QUARK_FILE_TOKEN_REGEX = Regex("[A-Za-z0-9_+/=%-]{12,256}")
    private val QUARK_SHARE_ID_REGEX = Regex("[A-Za-z0-9]{8,24}")
    private val PASSCODE4_REGEX = Regex("[A-Za-z0-9]{4}")
    private val QUARK_SHARE_URL_PATTERN =
        Pattern.compile("(?i)(?:pan\\.quark\\.cn|drive\\.uc\\.cn)/s/([A-Za-z0-9]{8,24})")

    private val DELIMITER_SPECS: List<Pair<Boolean, Regex>> = listOf(
        false to Regex("\\+\\+"),
        false to Regex("\\*\\*\\*"),
        false to Regex("\\*"),
        true to Regex("\\|"), // skip pipe split for http(s):// URLs
        false to Regex("&&")
    )

    @JvmStatic
    fun parseQuarkShareSpec(rawId: String?): TvCloudShareResolver.QuarkShareSpec? {
        if (rawId == null) return null
        var trimmed = rawId.trim()
        if (trimmed.isEmpty()) return null

        if ((trimmed.startsWith("%7B") || trimmed.startsWith("%7b")) && trimmed.length <= 8192) {
            try {
                val decoded = URLDecoder.decode(trimmed, "UTF-8").trim()
                if (decoded.startsWith("{")) trimmed = decoded
            } catch (_: Exception) {
            }
        } else if (trimmed.startsWith("eyJ") &&
            trimmed.indexOf('.') < 0 &&
            trimmed.length >= 16
        ) {
            try {
                val decoded = decodeBase64Loose(trimmed)
                if (decoded.size >= 2 && decoded[0] == '{'.code.toByte()) {
                    trimmed = String(decoded, StandardCharsets.UTF_8).trim()
                }
            } catch (_: Exception) {
            }
        }

        if (trimmed.startsWith("{")) {
            return try {
                val obj = JSONObject(trimmed)
                var fid = optNonNullString(obj, "fid", "file_id", "fileId")
                if (fid.isEmpty()) {
                    val candId = optNonNullString(obj, "id")
                    if (isHex32(candId)) fid = candId
                }
                var shareId = optNonNullString(
                    obj,
                    "sId",
                    "sid",
                    "pwd_id",
                    "pwdId",
                    "share_id",
                    "shareId",
                    "share"
                )
                if (shareId.isEmpty()) {
                    shareId = extractQuarkShareIdFromUrl(
                        optNonNullString(obj, "url", "share_url", "shareUrl")
                    )
                }
                val shareToken = decodeUrlTokenIfEncoded(
                    optNonNullString(obj, "sToken", "stoken", "share_token", "shareToken")
                )
                val fileToken = optNonNullString(
                    obj,
                    "share_fid_token",
                    "fid_token",
                    "fidToken",
                    "fileToken",
                    "file_token"
                )
                val pdirFid = optNonNullString(
                    obj,
                    "pdir_fid",
                    "pdirFid",
                    "parent",
                    "parent_fid",
                    "pdir"
                )
                val passcode = optNonNullString(obj, "passcode", "pwd", "share_pwd", "code")
                val size = obj.optLong("size", 0L)
                if (shareId.isNotEmpty() && fid.isNotEmpty()) {
                    TvCloudShareResolver.QuarkShareSpec(
                        shareId, fid, shareToken, fileToken, pdirFid, passcode, size, false
                    )
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        if (trimmed.regionMatches(0, "mmquark://", 0, 10, ignoreCase = true)) {
            return try {
                val u = URI.create(trimmed)
                val q = u.rawQuery
                if (q.isNullOrEmpty()) return null
                val map = LinkedHashMap<String, String>()
                for (pair in q.split('&')) {
                    if (pair.isEmpty()) continue
                    val kv = pair.split("=", limit = 2)
                    map[URLDecoder.decode(kv[0], "UTF-8")] =
                        if (kv.size == 2) URLDecoder.decode(kv[1], "UTF-8") else ""
                }
                val shareId = if (map.containsKey("pwd_id")) map["pwd_id"] else map["sId"]
                val fid = map["fid"]
                if (!shareId.isNullOrEmpty() && !fid.isNullOrEmpty()) {
                    TvCloudShareResolver.QuarkShareSpec(
                        shareId,
                        fid,
                        map["stoken"],
                        map["share_fid_token"],
                        map["pdir_fid"],
                        map["passcode"],
                        0L,
                        false
                    )
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        val isHttpUrl = trimmed.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
            trimmed.regionMatches(0, "https://", 0, 8, ignoreCase = true)

        for ((skipForHttp, delimiterRegex) in DELIMITER_SPECS) {
            if (skipForHttp && isHttpUrl) continue
            val rawParts = delimiterRegex.split(trimmed)
            if (rawParts.size < 3) continue
            val parts = Array(rawParts.size) { i -> rawParts[i].trim() }

            for (i in 0 until parts.size - 2) {
                if (isHex32(parts[i]) && isQuarkFileToken(parts[i + 1])) {
                    val sid = if (isQuarkShareIdToken(parts[i + 2])) {
                        parts[i + 2]
                    } else {
                        extractQuarkShareIdFromUrl(parts[i + 2])
                    }
                    if (sid.isNotEmpty()) {
                        val st = if (i + 3 < parts.size) decodeUrlTokenIfEncoded(parts[i + 3]) else ""
                        return TvCloudShareResolver.QuarkShareSpec(
                            sid,
                            parts[i],
                            st,
                            parts[i + 1],
                            "0",
                            "",
                            0L,
                            isHex32(parts[i + 1])
                        )
                    }
                }
            }

            for (i in 0 until parts.size - 3) {
                val sid = if (isQuarkShareIdToken(parts[i])) {
                    parts[i]
                } else {
                    extractQuarkShareIdFromUrl(parts[i])
                }
                if (sid.isNotEmpty() && isHex32(parts[i + 2]) && isQuarkFileToken(parts[i + 3])) {
                    val middle = decodeUrlTokenIfEncoded(parts[i + 1])
                    val pass = if (PASSCODE4_REGEX.matches(middle)) middle else ""
                    val st = if (pass.isEmpty()) middle else ""
                    return TvCloudShareResolver.QuarkShareSpec(
                        sid,
                        parts[i + 2],
                        st,
                        parts[i + 3],
                        "0",
                        pass,
                        0L,
                        isHex32(parts[i + 3])
                    )
                }
            }

            for (i in 0 until parts.size - 2) {
                val sid = if (isQuarkShareIdToken(parts[i])) {
                    parts[i]
                } else {
                    extractQuarkShareIdFromUrl(parts[i])
                }
                if (sid.isNotEmpty() && isHex32(parts[i + 1]) && isQuarkFileToken(parts[i + 2])) {
                    val st = if (i + 3 < parts.size) decodeUrlTokenIfEncoded(parts[i + 3]) else ""
                    return TvCloudShareResolver.QuarkShareSpec(
                        sid,
                        parts[i + 1],
                        st,
                        parts[i + 2],
                        "0",
                        "",
                        0L,
                        isHex32(parts[i + 2])
                    )
                }
            }

            // Also support CatPaw/Wex ordered share tuples:
            // [..., shareId/url, fid(hex32), ...] or [..., fid(hex32), ..., shareId/url, ...]
            var foundSid = ""
            var foundFid = ""
            var foundFt = ""
            var foundSt = ""
            for (p in parts) {
                if (p.isEmpty()) continue
                val urlSid = extractQuarkShareIdFromUrl(p)
                if (foundSid.isEmpty() && urlSid.isNotEmpty()) {
                    foundSid = urlSid
                    continue
                }
                if (foundFid.isEmpty() && isHex32(p)) {
                    foundFid = p
                    continue
                }
                if (foundSid.isEmpty() && isQuarkShareIdToken(p) && p.length >= 10) {
                    foundSid = p
                    continue
                }
                if (foundFid.isNotEmpty() && foundFt.isEmpty() && isQuarkFileToken(p)) {
                    foundFt = p
                    continue
                }
                if (foundSt.isEmpty() && p.length in 16..256 && p.contains("=")) {
                    foundSt = decodeUrlTokenIfEncoded(p)
                }
            }
            if (foundSid.isNotEmpty() && foundFid.isNotEmpty()) {
                return TvCloudShareResolver.QuarkShareSpec(
                    foundSid, foundFid, foundSt, foundFt, "0", "", 0L, isHex32(foundFt)
                )
            }
        }
        return null
    }

    @JvmStatic
    fun isUcNonVipNagClipUrl(
        targetUrl: String?,
        headers: Map<String, String>?,
        expectedSize: Long
    ): Boolean {
        if (targetUrl.isNullOrBlank()) return false
        val initialTrimmed = targetUrl.trim()
        if (initialTrimmed.contains(TvUcTvOpenApi.UC_NON_VIP_NAG_MD5, ignoreCase = true)) {
            return true
        }
        var conn: HttpURLConnection? = null
        try {
            val initialUrl = URL(initialTrimmed)
            val initialProto = initialUrl.protocol?.lowercase(Locale.ROOT)
            val initialHost = initialUrl.host?.lowercase(Locale.ROOT)
            val initialPort = if (initialUrl.port != -1) initialUrl.port else initialUrl.defaultPort
            var current = initialTrimmed
            for (hop in 0 until 4) {
                val hopUrl = URL(current)
                val proto = hopUrl.protocol?.lowercase(Locale.ROOT)
                if (proto != "http" && proto != "https") {
                    return false
                }
                val hopPort = if (hopUrl.port != -1) hopUrl.port else hopUrl.defaultPort
                val sameOrigin = initialHost != null &&
                    initialProto == proto &&
                    initialHost == hopUrl.host?.lowercase(Locale.ROOT) &&
                    initialPort == hopPort
                conn = ProxyAddress.openHttpConnection(hopUrl)
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 2500
                conn.readTimeout = 3000
                if (headers != null) {
                    for ((k, v) in headers) {
                        if (k.isNullOrEmpty() || v.isNullOrEmpty()) continue
                        if (!sameOrigin &&
                            ("Cookie".equals(k, ignoreCase = true) ||
                                "Authorization".equals(k, ignoreCase = true))
                        ) {
                            continue
                        }
                        conn.setRequestProperty(k, v)
                    }
                }
                conn.setRequestProperty("Range", "bytes=0-0")
                val code = conn.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    conn = null
                    if (loc.isNullOrBlank()) return false
                    current = URL(hopUrl, loc.trim()).toString()
                    if (current.contains(TvUcTvOpenApi.UC_NON_VIP_NAG_MD5, ignoreCase = true)) {
                        return true
                    }
                    continue
                }
                val etag = conn.getHeaderField("ETag")
                if (etag != null) {
                    val cleanEtag = etag
                        .replace("W/", "")
                        .replace("\"", "")
                        .trim()
                        .lowercase(Locale.ROOT)
                    if (TvUcTvOpenApi.UC_NON_VIP_NAG_MD5 == cleanEtag) {
                        return true
                    }
                }
                val totalSize = parseTotalBytesFromHeaders(conn)
                if (totalSize > 0L) {
                    if (expectedSize >= 50_000_000L && totalSize < expectedSize / 4L) {
                        return true
                    }
                    if (totalSize < 12_000_000L) {
                        return true
                    }
                }
                return false
            }
        } catch (_: Throwable) {
        } finally {
            conn?.disconnect()
        }
        return false
    }

    private fun parseTotalBytesFromHeaders(conn: HttpURLConnection?): Long {
        if (conn == null) return -1L
        val cr = conn.getHeaderField("Content-Range")
        if (cr != null) {
            val slash = cr.lastIndexOf('/')
            if (slash > 0 && slash + 1 < cr.length) {
                try {
                    val total = cr.substring(slash + 1).trim().toLong()
                    if (total > 0L) return total
                } catch (_: NumberFormatException) {
                }
            }
        }
        val cl = conn.getHeaderField("Content-Length")
        if (cl != null) {
            try {
                val len = cl.trim().toLong()
                if (len > 1L) return len
            } catch (_: NumberFormatException) {
            }
        }
        return -1L
    }

    @JvmStatic
    fun isHex32(s: String?): Boolean = s != null && HEX32_REGEX.matches(s)

    @JvmStatic
    fun isQuarkFileToken(s: String?): Boolean =
        s != null &&
            QUARK_FILE_TOKEN_REGEX.matches(s) &&
            !s.regionMatches(0, "http", 0, 4, ignoreCase = true)

    @JvmStatic
    fun isQuarkShareIdToken(s: String?): Boolean =
        s != null && QUARK_SHARE_ID_REGEX.matches(s) && !isHex32(s)

    @JvmStatic
    fun extractQuarkShareIdFromUrl(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val m = QUARK_SHARE_URL_PATTERN.matcher(raw)
        return if (m.find()) m.group(1) ?: "" else ""
    }

    @JvmStatic
    fun optNonNullString(obj: JSONObject?, vararg keys: String?): String {
        if (obj == null) return ""
        for (key in keys) {
            if (key == null || !obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            if (value is String) {
                val s = value.trim()
                if (s.isNotEmpty() && !"null".equals(s, ignoreCase = true)) return s
            }
        }
        return ""
    }

    @JvmStatic
    fun decodeBase64Loose(input: String?): ByteArray {
        if (input.isNullOrEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream((input.length * 3) / 4)
        var buf = 0
        var bits = 0
        for (i in 0 until input.length) {
            val c = input[i]
            if (c == '=') break
            val v = when (c) {
                in 'A'..'Z' -> c - 'A'
                in 'a'..'z' -> c - 'a' + 26
                in '0'..'9' -> c - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> continue
            }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf shr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun decodeUrlTokenIfEncoded(raw: String?): String {
        if (raw.isNullOrEmpty() || raw.indexOf('%') < 0) return raw ?: ""
        return try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Exception) {
            raw
        }
    }
}
