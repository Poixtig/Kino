// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/**
 * Pure codec, signing, URL building, and response parsing helpers extracted from [TvUcTvOpenApi].
 */
internal object KinoUcTvOpenApiCodecSupport {
    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    @JvmStatic
    fun buildSignedHeaders(
        method: String?,
        pathname: String,
        deviceId: String?,
        timestampMs: Long,
    ): TvUcTvOpenApi.SignedHeaders {
        val normMethod = method?.trim()?.uppercase(Locale.ROOT) ?: "GET"
        val ts = timestampMs.toString()
        val reqId = hexDigest("MD5", (deviceId ?: "") + ts)
        val signInput = "$normMethod&$pathname&$ts&${TvUcTvOpenApi.SIGN_KEY}"
        val xPanToken = hexDigest("SHA-256", signInput)
        val headers = LinkedHashMap<String, String>(6)
        headers["Accept"] = "application/json, text/plain, */*"
        headers["User-Agent"] = TvUcTvOpenApi.TV_UA
        headers["x-pan-tm"] = ts
        headers["x-pan-token"] = xPanToken
        headers["x-pan-client-id"] = TvUcTvOpenApi.CLIENT_ID
        return TvUcTvOpenApi.SignedHeaders(headers, reqId, ts)
    }

    @JvmStatic
    @Throws(JSONException::class)
    fun buildTokenRequestBody(
        deviceId: String?,
        code: String?,
        refreshToken: String?,
        timestampMs: Long,
    ): JSONObject {
        val ts = timestampMs.toString()
        val reqId = hexDigest("MD5", (deviceId ?: "") + ts)
        val body = JSONObject()
        body.put("req_id", reqId)
        body.put("app_ver", TvUcTvOpenApi.APP_VER)
        body.put("device_id", deviceId)
        body.put("device_brand", "Xiaomi")
        body.put("platform", "tv")
        body.put("device_name", "M2004J7AC")
        body.put("device_model", "M2004J7AC")
        body.put("build_device", "M2004J7AC")
        body.put("build_product", "M2004J7AC")
        body.put("device_gpu", "Adreno (TM) 550")
        body.put("activity_rect", "{}")
        body.put("channel", TvUcTvOpenApi.CHANNEL)
        val cleanCode = code?.trim()
        if (!cleanCode.isNullOrEmpty()) {
            body.put("code", cleanCode)
        }
        val cleanRefresh = refreshToken?.trim()
        if (!cleanRefresh.isNullOrEmpty()) {
            body.put("refresh_token", cleanRefresh)
        }
        return body
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseTokenExchangeResponse(
        rawBody: String?,
        deviceId: String?,
        fallbackRefreshToken: String?,
        nowMs: Long,
    ): TvUcTvOpenApi.TokenBundle {
        val root = parseJsonSafe(rawBody)
            ?: throw IOException("UC TV 令牌服务响应不是有效的 JSON 对象")
        val tokenData = root.optJSONObject("data") ?: root

        val accessToken = optCleanString(tokenData, "access_token", "accessToken")
        val parsedRefresh = optCleanString(tokenData, "refresh_token", "refreshToken")
        val refreshToken =
            if (parsedRefresh.isNotEmpty()) parsedRefresh
            else (fallbackRefreshToken?.trim() ?: "")
        val expiresIn = optPositiveLong(tokenData, "expires_in", "expiresIn")
        val explicitExpiresAt = optPositiveLong(tokenData, "expires_at_ms", "expiresAtMs")
        val expiresAtMs = if (expiresIn > 0L) (nowMs + expiresIn * 1000L) else explicitExpiresAt

        if (accessToken.isEmpty() && refreshToken.isEmpty()) {
            val errMsg = optCleanString(root, "message", "error_info", "msg")
            throw IOException(errMsg.ifEmpty { "UC TV 令牌换取或刷新失败，请重新扫码授权" })
        }
        return TvUcTvOpenApi.TokenBundle(accessToken, refreshToken, deviceId, expiresAtMs)
    }

    @JvmStatic
    fun parseTokenBundle(raw: String?): TvUcTvOpenApi.TokenBundle? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed.length < 10) return null
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            val obj = parseJsonSafe(trimmed) ?: return null
            val dicts = ArrayList<JSONObject>(3)
            dicts.add(obj)
            when (val tvTok = obj.opt("tv_token")) {
                is JSONObject -> dicts.add(tvTok)
                is String -> parseJsonSafe(tvTok)?.let { dicts.add(it) }
            }
            obj.optJSONObject("data")?.let { dicts.add(it) }

            val accessToken =
                firstValidToken(
                    dicts,
                    "access_token",
                    "accessToken",
                    "tv_access_token",
                    "tvAccessToken",
                )
            val refreshToken =
                firstValidToken(
                    dicts,
                    "refresh_token",
                    "refreshToken",
                    "tv_refresh_token",
                    "tvRefreshToken",
                    "uc_refresh_token",
                    "uc_token",
                    "token",
                )
            val deviceId =
                firstValidToken(
                    dicts,
                    "device_id",
                    "deviceId",
                    "tv_device_id",
                    "tvDeviceId",
                    "Wex_ucpan_device_id",
                )
            var expiresAtMs = 0L
            for (d in dicts) {
                expiresAtMs =
                    optPositiveLong(d, "expires_at_ms", "expiresAtMs", "expires_at", "expiresAt")
                if (expiresAtMs > 0L) break
            }
            if (accessToken.isEmpty() && refreshToken.isEmpty()) return null
            return TvUcTvOpenApi.TokenBundle(accessToken, refreshToken, deviceId, expiresAtMs)
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.contains("__pus=") ||
            lower.contains("__puus=") ||
            lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("./") ||
            lower.startsWith("/") ||
            trimmed.indexOf(';') >= 0 ||
            trimmed.indexOf(' ') >= 0
        ) {
            return null
        }
        return TvUcTvOpenApi.TokenBundle("", trimmed, "", 0L)
    }

    @JvmStatic
    fun extractDownloadUrl(payload: JSONObject?, expectedSize: Long): String {
        if (payload == null) return ""
        val dataObj = payload.optJSONObject("data")
        if (dataObj != null) {
            val direct = extractCleanDownloadCandidate(dataObj, expectedSize)
            if (direct.isNotEmpty()) return direct
            val list = dataObj.optJSONArray("list")
            if (list != null && list.length() > 0) {
                val first = list.optJSONObject(0)
                if (first != null) {
                    val candidate = extractCleanDownloadCandidate(first, expectedSize)
                    if (candidate.isNotEmpty()) return candidate
                }
            }
        }
        val dataArr = payload.optJSONArray("data")
        if (dataArr != null && dataArr.length() > 0) {
            val first = dataArr.optJSONObject(0)
            if (first != null) {
                val direct = extractCleanDownloadCandidate(first, expectedSize)
                if (direct.isNotEmpty()) return direct
            }
        }
        return extractCleanDownloadCandidate(payload, expectedSize)
    }

    private fun extractCleanDownloadCandidate(obj: JSONObject?, expectedSize: Long): String {
        if (obj == null) return ""
        val url = normalizeHttpsOrHttpUrl(optCleanString(obj, "download_url", "url"))
        if (url.isEmpty()) return ""
        val md5 = optCleanString(obj, "md5")
        if (TvUcTvOpenApi.UC_NON_VIP_NAG_MD5.equals(md5, ignoreCase = true) ||
            url.lowercase(Locale.ROOT).contains(TvUcTvOpenApi.UC_NON_VIP_NAG_MD5)
        ) {
            return ""
        }
        val actualSize = obj.optLong("size", 0L)
        if (actualSize > 0L && expectedSize > 0L && actualSize != expectedSize) {
            return ""
        }
        val duration = obj.optInt("duration", 0)
        if (duration > 0 && duration <= 75 && expectedSize >= 50_000_000L) {
            return ""
        }
        return url
    }

    @JvmStatic
    fun extractStreamingVariants(payload: JSONObject?): MutableList<TvUcTvOpenApi.StreamVariant> {
        var out = ArrayList<TvUcTvOpenApi.StreamVariant>()
        if (payload == null) return out
        val dataObj = payload.optJSONObject("data") ?: return out
        val rows = dataObj.optJSONArray("video_info") ?: dataObj.optJSONArray("video_list") ?: return out
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.has("available") && !row.optBoolean("available", true)) continue
            val nested = row.optJSONObject("video_info") ?: row
            if (nested.has("available") && !nested.optBoolean("available", true)) continue
            var url = normalizeHttpsOrHttpUrl(optCleanString(nested, "url"))
            if (url.isEmpty()) url = normalizeHttpsOrHttpUrl(optCleanString(row, "url"))
            if (url.isEmpty()) continue
            var md5 = optCleanString(nested, "md5")
            if (md5.isEmpty()) md5 = optCleanString(row, "md5")
            if (TvUcTvOpenApi.UC_NON_VIP_NAG_MD5.equals(md5, ignoreCase = true) ||
                url.lowercase(Locale.ROOT).contains(TvUcTvOpenApi.UC_NON_VIP_NAG_MD5)
            ) {
                continue
            }
            var res = optCleanString(row, "resolution")
            if (res.isEmpty()) res = optCleanString(nested, "resolution")
            val lowerRes = res.lowercase(Locale.ROOT)
            val height = nested.optInt("height", row.optInt("height", 0))
            val size = nested.optLong("size", row.optLong("size", 0L))
            val duration = nested.optInt("duration", row.optInt("duration", 0))
            val rank = resolutionRank(lowerRes, height)
            val label = resolutionLabel(lowerRes, height)
            out.add(TvUcTvOpenApi.StreamVariant(url, label, rank, height, size, duration))
        }
        if (out.any { it.durationSec >= 180 }) {
            val filtered = ArrayList<TvUcTvOpenApi.StreamVariant>(out.size)
            for (v in out) {
                if (v.durationSec in 1..75) continue
                filtered.add(v)
            }
            if (filtered.isNotEmpty()) out = filtered
        }
        out.sortWith { a, b ->
            if (a.rank != b.rank) b.rank.compareTo(a.rank)
            else if (a.height != b.height) b.height.compareTo(a.height)
            else b.size.compareTo(a.size)
        }
        return out
    }

    @JvmStatic
    fun baseDeviceQuery(
        reqId: String,
        accessToken: String?,
        deviceId: String,
    ): MutableMap<String, String> {
        val q = LinkedHashMap<String, String>(16)
        q["req_id"] = reqId
        q["access_token"] = accessToken ?: ""
        q["app_ver"] = TvUcTvOpenApi.APP_VER
        q["device_id"] = deviceId
        q["device_brand"] = "Xiaomi"
        q["platform"] = "tv"
        q["device_name"] = "M2004J7AC"
        q["device_model"] = "M2004J7AC"
        q["build_device"] = "M2004J7AC"
        q["build_product"] = "M2004J7AC"
        q["device_gpu"] = "Adreno (TM) 550"
        q["activity_rect"] = "{}"
        q["channel"] = TvUcTvOpenApi.CHANNEL
        return q
    }

    @JvmStatic
    fun buildOpenApiUrl(pathname: String, query: Map<String, String>?): String {
        val sb = StringBuilder(TvUcTvOpenApi.OPEN_API_BASE).append(pathname)
        if (!query.isNullOrEmpty()) {
            sb.append('?')
            var first = true
            for ((k, v) in query) {
                if (!first) sb.append('&')
                first = false
                sb.append(urlEncode(k)).append('=').append(urlEncode(v))
            }
        }
        return sb.toString()
    }

    private fun resolutionRank(lowerRes: String, height: Int): Int =
        when (lowerRes) {
            "4k" -> 6
            "2k" -> 5
            "super" -> 4
            "high" -> 3
            "low" -> 2
            "normal" -> 1
            else -> if (height > 0) maxOf(1, height / 360) else 1
        }

    private fun resolutionLabel(lowerRes: String, height: Int): String =
        when (lowerRes) {
            "4k" -> "TV 4K"
            "2k" -> "TV 2K"
            "super" -> "TV 1080P"
            "high" -> "TV 720P"
            "low" -> "TV 标清"
            "normal" -> "TV 流畅"
            else -> if (height > 0) "TV ${height}P" else "UC TV 极速"
        }

    private fun normalizeHttpsOrHttpUrl(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = raw.trim()
        return try {
            val uri = URI.create(clean)
            val scheme = uri.scheme
            if (!"https".equals(scheme, ignoreCase = true) && !"http".equals(scheme, ignoreCase = true)) {
                return ""
            }
            if (uri.host == null || uri.userInfo != null) "" else clean
        } catch (_: IllegalArgumentException) {
            ""
        }
    }

    private fun firstValidToken(dicts: List<JSONObject>, vararg keys: String): String {
        for (dict in dicts) {
            val v = optCleanString(dict, *keys)
            if (v.isNotEmpty() && !v.startsWith("{") && !v.startsWith("http")) {
                val lv = v.lowercase(Locale.ROOT)
                if (!lv.contains("__pus=") && !lv.contains("__puus=")) {
                    return v
                }
            }
        }
        return ""
    }

    @JvmStatic
    fun optCleanString(obj: JSONObject?, vararg keys: String?): String {
        if (obj == null) return ""
        for (key in keys) {
            if (key == null || !obj.has(key) || obj.isNull(key)) continue
            val value = obj.opt(key)
            if (value is String) {
                val s = value.trim()
                if (s.isNotEmpty() && !"null".equals(s, ignoreCase = true)) return s
            }
        }
        for (key in keys) {
            if (key == null) continue
            val it = obj.keys()
            while (it.hasNext()) {
                val actual = it.next()
                if (!key.equals(actual, ignoreCase = true) || obj.isNull(actual)) continue
                val value = obj.opt(actual)
                if (value is String) {
                    val s = value.trim()
                    if (s.isNotEmpty() && !"null".equals(s, ignoreCase = true)) return s
                }
            }
        }
        return ""
    }

    @JvmStatic
    fun optPositiveLong(obj: JSONObject?, vararg keys: String?): Long {
        if (obj == null) return 0L
        for (key in keys) {
            if (key == null || !obj.has(key) || obj.isNull(key)) continue
            when (val value = obj.opt(key)) {
                is Number -> {
                    val n = value.toLong()
                    if (n > 0L) return n
                }
                is String -> {
                    val n = value.trim().toLongOrNull()
                    if (n != null && n > 0L) return n
                }
            }
        }
        return 0L
    }

    @JvmStatic
    fun parseJsonSafe(raw: String?): JSONObject? {
        if (raw == null) return null
        val t = raw.trim()
        if (!t.startsWith("{")) return null
        return try {
            JSONObject(t)
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun hexDigest(algorithm: String, text: String?): String {
        return try {
            val bytes =
                MessageDigest.getInstance(algorithm)
                    .digest((text ?: "").toByteArray(StandardCharsets.UTF_8))
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xff
                chars[i * 2] = HEX_CHARS[v ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[v and 0x0f]
            }
            String(chars)
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }

    @JvmStatic
    fun urlEncode(s: String?): String {
        return try {
            URLEncoder.encode(s ?: "", "UTF-8")
        } catch (_: Exception) {
            ""
        }
    }
}
