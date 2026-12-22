// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Native UC TV OpenAPI client for Android TV dual-scan acceleration ("UC 双端加速 / TV 原画 Token").
 *
 * Implements the UC TV OAuth QR authorization flow (`/oauth/authorize` -> `/oauth/code` ->
 * `/ucdrive/token`), automatic refresh-token rotation, and high-speed TV channel file resolution
 * (`/file?method=download` & `/file?method=streaming`) paired with UC Web Cookie share-saving.
 */
internal object TvUcTvOpenApi {
    const val OPEN_API_BASE = "https://open-api-drive.uc.cn"
    const val TOKEN_EXCHANGE_URL = "https://api.extscreen.com/ucdrive/token"
    const val CLIENT_ID = "5acf882d27b74502b7040b0c65519aa7"
    const val SIGN_KEY = "l3srvtd7p42l0d0x1u8d7yc8ye9kki4d"
    const val APP_VER = "1.6.8"
    const val CHANNEL = "UCTVOFFICIALWEB"
    const val UC_NON_VIP_NAG_MD5 = "ffc6341c056de41cf4ab95343d9c22fe"
    const val TV_UA =
        "Mozilla/5.0 (Linux; U; Android 13; zh-cn; M2004J7AC Build/UKQ1.231108.001) " +
            "AppleWebKit/533.1 (KHTML, like Gecko) Mobile Safari/533.1"

    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private const val MAX_CACHE_ENTRIES = 32
    private val REFRESHED_CACHE = ConcurrentHashMap<String, TokenBundle>()

    class SignedHeaders(
        @JvmField val headers: Map<String, String>,
        @JvmField val reqId: String,
        @JvmField val timestamp: String
    )

    class QrSession(queryToken: String?, deviceId: String?, qrPngBase64: String?) {
        @JvmField val queryToken: String = queryToken?.trim().orEmpty()
        @JvmField val deviceId: String = deviceId?.trim().orEmpty()
        @JvmField val qrPngBase64: String = qrPngBase64?.trim().orEmpty()
    }

    enum class PollState {
        WAITING,
        CONFIRMED,
        EXPIRED,
        ERROR
    }

    class PollResult(
        @JvmField val state: PollState,
        message: String?,
        credentialJson: String?
    ) {
        @JvmField val message: String = message ?: ""
        @JvmField val credentialJson: String = credentialJson ?: ""
    }

    class TokenBundle(
        accessToken: String?,
        refreshToken: String?,
        deviceId: String?,
        expiresAtMs: Long
    ) {
        @JvmField val accessToken: String = accessToken?.trim().orEmpty()
        @JvmField val refreshToken: String = refreshToken?.trim().orEmpty()
        @JvmField val deviceId: String = deviceId?.trim().orEmpty()
        @JvmField val expiresAtMs: Long = maxOf(0L, expiresAtMs)

        fun hasUsableToken(): Boolean = accessToken.isNotEmpty() || refreshToken.isNotEmpty()

        fun toCanonicalJson(): String = try {
            val obj = JSONObject()
            if (accessToken.isNotEmpty()) obj.put("access_token", accessToken)
            if (refreshToken.isNotEmpty()) obj.put("refresh_token", refreshToken)
            if (deviceId.isNotEmpty()) obj.put("device_id", deviceId)
            if (expiresAtMs > 0L) obj.put("expires_at_ms", expiresAtMs)
            obj.toString()
        } catch (_: JSONException) {
            ""
        }
    }

    class StreamVariant(
        @JvmField val url: String,
        @JvmField val label: String,
        @JvmField val rank: Int,
        @JvmField val height: Int,
        @JvmField val size: Long,
        durationSec: Int
    ) {
        @JvmField val durationSec: Int = maxOf(0, durationSec)

        constructor(url: String, label: String, rank: Int, height: Int, size: Long) : this(
            url, label, rank, height, size, 0
        )
    }

    private class HttpRes(val code: Int, body: String?) {
        val body: String = body ?: ""
    }

    private fun putCache(key: String, bundle: TokenBundle) {
        if (REFRESHED_CACHE.size >= MAX_CACHE_ENTRIES && !REFRESHED_CACHE.containsKey(key)) {
            REFRESHED_CACHE.clear()
        }
        REFRESHED_CACHE[key] = bundle
    }

    @JvmStatic
    fun generateDeviceId(): String =
        hexDigest("MD5", "${System.currentTimeMillis()}-${UUID.randomUUID()}")

    @JvmStatic
    fun buildSignedHeaders(
        method: String,
        pathname: String,
        deviceId: String,
        timestampMs: Long
    ): SignedHeaders =
        KinoUcTvOpenApiCodecSupport.buildSignedHeaders(method, pathname, deviceId, timestampMs)

    @JvmStatic
    @Throws(JSONException::class)
    fun buildTokenRequestBody(
        deviceId: String,
        code: String?,
        refreshToken: String?,
        timestampMs: Long
    ): JSONObject =
        KinoUcTvOpenApiCodecSupport.buildTokenRequestBody(deviceId, code, refreshToken, timestampMs)

    @JvmStatic
    @Throws(IOException::class)
    fun parseTokenExchangeResponse(
        rawBody: String?,
        deviceId: String,
        fallbackRefreshToken: String?,
        nowMs: Long
    ): TokenBundle =
        KinoUcTvOpenApiCodecSupport.parseTokenExchangeResponse(
            rawBody, deviceId, fallbackRefreshToken, nowMs
        )

    /**
     * Parses a stored `uc_tv` credential (either canonical JSON with `access_token` /
     * `refresh_token` / `device_id` or a raw opaque refresh token string). Rejects UC web cookies
     * (`__pus=` / `__puus=`) so PC cookie and TV token never mix.
     */
    @JvmStatic
    fun parseTokenBundle(raw: String?): TokenBundle? =
        KinoUcTvOpenApiCodecSupport.parseTokenBundle(raw)

    @JvmStatic
    @Throws(IOException::class)
    fun startQrSession(existingDeviceId: String?): QrSession {
        val deviceId =
            existingDeviceId?.trim()?.takeIf { it.isNotEmpty() } ?: generateDeviceId()
        val pathname = "/oauth/authorize"
        val signed = buildSignedHeaders("GET", pathname, deviceId, System.currentTimeMillis())
        val query = LinkedHashMap<String, String>(baseDeviceQuery(signed.reqId, "", deviceId))
        query["auth_type"] = "code"
        query["client_id"] = CLIENT_ID
        query["scope"] = "netdisk"
        query["qrcode"] = "1"
        query["qr_width"] = "460"
        query["qr_height"] = "460"
        val url = buildOpenApiUrl(pathname, query)
        val res = httpRequest("GET", url, signed.headers, null)
        if (res.code < 200 || res.code >= 300) {
            throw IOException("获取 UC TV 二维码失败（HTTP ${res.code}）")
        }
        val root = parseJsonSafe(res.body) ?: throw IOException("UC TV 二维码响应解析失败")
        val status = root.optInt("status", -1)
        var rawQr = root.optString("qr_data", "").replace("\r", "").replace("\n", "").trim()
        if (rawQr.lowercase(Locale.ROOT).startsWith("data:image/")) {
            val comma = rawQr.indexOf(',')
            if (comma >= 0) rawQr = rawQr.substring(comma + 1).trim()
        }
        val queryToken = root.optString("query_token", "").trim()
        if (status != 0 || rawQr.isEmpty() || queryToken.isEmpty()) {
            val errMsg = optCleanString(root, "error_info", "message", "msg")
            throw IOException(errMsg.ifEmpty { "获取 UC TV 扫码二维码失败" })
        }
        return QrSession(queryToken, deviceId, rawQr)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun pollQrSession(session: QrSession?): PollResult {
        if (session == null || session.queryToken.isEmpty()) {
            return PollResult(PollState.ERROR, "UC TV 扫码会话无效", "")
        }
        val deviceId = session.deviceId.ifEmpty { generateDeviceId() }
        val pathname = "/oauth/code"
        val signed = buildSignedHeaders("GET", pathname, deviceId, System.currentTimeMillis())
        val query = LinkedHashMap<String, String>(baseDeviceQuery(signed.reqId, "", deviceId))
        query["client_id"] = CLIENT_ID
        query["scope"] = "netdisk"
        query["query_token"] = session.queryToken
        val url = buildOpenApiUrl(pathname, query)
        val res = httpRequest("GET", url, signed.headers, null)
        return interpretPollCodeResponse(res.code, res.body, deviceId, true)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun interpretPollCodeResponse(
        httpCode: Int,
        rawBody: String?,
        deviceId: String,
        exchangeOnCode: Boolean
    ): PollResult {
        val root = parseJsonSafe(rawBody)
        if (root == null) {
            val msg = if (httpCode < 200 || httpCode >= 300) {
                "UC TV 扫码状态查询失败（HTTP $httpCode）"
            } else {
                "UC TV 扫码响应异常"
            }
            return PollResult(PollState.ERROR, msg, "")
        }
        val status = root.optInt("status", -1)
        val errno = root.optInt("errno", -1)
        val errorInfo = optCleanString(root, "error_info", "message", "msg")
        var code = root.optString("code", "").trim()
        if (code.isEmpty()) {
            code = root.optJSONObject("data")?.optString("code", "")?.trim().orEmpty()
        }
        if (httpCode in 200..299 && status == 0 && code.isNotEmpty()) {
            if (!exchangeOnCode) {
                return PollResult(PollState.CONFIRMED, "UC TV 授权码已获取", code)
            }
            val exchanged = exchangeCodeForToken(deviceId, code)
            return PollResult(
                PollState.CONFIRMED, "UC TV 原画极速令牌已授权", exchanged.toCanonicalJson()
            )
        }
        // UC OpenAPI returns HTTP 400 with errno=11003 ("用户未确认授权") while awaiting QR scan.
        if (errno == 11003 ||
            errorInfo.contains("未确认") ||
            errorInfo.contains("未扫码") ||
            errorInfo.contains("等待")
        ) {
            return PollResult(PollState.WAITING, "UC 浏览器扫码 · 等待手机确认…", "")
        }
        if (errorInfo.contains("过期") || errorInfo.contains("失效")) {
            return PollResult(PollState.EXPIRED, "UC TV 二维码已过期 · 按确定键刷新", "")
        }
        if (httpCode < 200 || httpCode >= 300) {
            return PollResult(
                PollState.ERROR,
                errorInfo.ifEmpty { "UC TV 扫码状态查询失败（HTTP $httpCode）" },
                ""
            )
        }
        return PollResult(PollState.ERROR, errorInfo.ifEmpty { "UC TV 扫码授权失败" }, "")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun exchangeCodeForToken(deviceId: String, code: String): TokenBundle = try {
        val now = System.currentTimeMillis()
        val body = buildTokenRequestBody(deviceId, code, null, now)
        val headers = LinkedHashMap<String, String>()
        headers["Accept"] = "application/json, text/plain, */*"
        headers["Content-Type"] = "application/json; charset=utf-8"
        headers["User-Agent"] = TV_UA
        val res = httpRequest("POST", TOKEN_EXCHANGE_URL, headers, body.toString())
        if (res.code < 200 || res.code >= 300) {
            throw IOException("UC TV 令牌换取失败（HTTP ${res.code}）")
        }
        parseTokenExchangeResponse(res.body, deviceId, "", now)
    } catch (e: JSONException) {
        throw IOException("构造 UC TV 令牌请求失败", e)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun refreshToken(refreshToken: String?, deviceId: String?): TokenBundle {
        val cleanRefresh = refreshToken?.trim().orEmpty()
        if (cleanRefresh.isEmpty()) {
            throw IOException("缺少 UC TV 刷新令牌")
        }
        val effectiveDeviceId =
            deviceId?.trim()?.takeIf { it.isNotEmpty() } ?: generateDeviceId()
        return try {
            val now = System.currentTimeMillis()
            val body = buildTokenRequestBody(effectiveDeviceId, null, cleanRefresh, now)
            val headers = LinkedHashMap<String, String>()
            headers["Accept"] = "application/json, text/plain, */*"
            headers["Content-Type"] = "application/json; charset=utf-8"
            headers["User-Agent"] = TV_UA
            val res = httpRequest("POST", TOKEN_EXCHANGE_URL, headers, body.toString())
            if (res.code < 200 || res.code >= 300) {
                throw IOException("UC TV 令牌刷新失败（HTTP ${res.code}）")
            }
            parseTokenExchangeResponse(res.body, effectiveDeviceId, cleanRefresh, now)
        } catch (e: JSONException) {
            throw IOException("构造 UC TV 刷新请求失败", e)
        }
    }

    /**
     * Resolves a saved UC file via UC TV OpenAPI (`/file?method=download` or `method=streaming`)
     * using a cached/auto-refreshed TV access token keyed by the raw vaulted credential so
     * [NetdiskCookieSync] grant fingerprints remain untouched.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun requestTvFile(method: String, fid: String?, rawGrantedUcTv: String?): JSONObject? {
        if (fid.isNullOrBlank() || rawGrantedUcTv == null) return null
        val cacheKey = hexDigest("SHA-256", rawGrantedUcTv.trim())
        var current = REFRESHED_CACHE[cacheKey] ?: parseTokenBundle(rawGrantedUcTv)
        if (current == null || !current.hasUsableToken()) return null
        if (current.deviceId.isEmpty()) {
            current = TokenBundle(
                current.accessToken, current.refreshToken, generateDeviceId(), current.expiresAtMs
            )
            putCache(cacheKey, current)
        }
        val now = System.currentTimeMillis()
        var didRefresh = false
        if (current.accessToken.isEmpty() ||
            (current.expiresAtMs > 0L && current.expiresAtMs <= now + 60_000L)
        ) {
            if (current.refreshToken.isNotEmpty()) {
                try {
                    current = refreshToken(current.refreshToken, current.deviceId)
                    putCache(cacheKey, current)
                    didRefresh = true
                } catch (refreshErr: IOException) {
                    AppLog.w(
                        "CloudPlayback",
                        "UC TV token initial refresh failed: ${refreshErr.message}"
                    )
                }
            }
        }
        for (attempt in 0 until 2) {
            val cur = current ?: return null
            if (cur.accessToken.isEmpty()) return null
            val signed = buildSignedHeaders(
                "GET", "/file", cur.deviceId, System.currentTimeMillis()
            )
            val query = LinkedHashMap<String, String>()
            query["method"] = method
            query["group_by"] = "source"
            query["fid"] = fid.trim()
            query["resolution"] = "low,normal,high,super,2k,4k"
            query["support"] = "dolby_vision"
            query.putAll(baseDeviceQuery(signed.reqId, cur.accessToken, cur.deviceId))
            val url = buildOpenApiUrl("/file", query)
            val res = httpRequest("GET", url, signed.headers, null)
            val parsed = parseJsonSafe(res.body)
            val status = parsed?.optInt("status", 0) ?: -1
            val errno = parsed?.optInt("errno", parsed.optInt("code", 0)) ?: -1
            val errInfo =
                if (parsed != null) optCleanString(parsed, "error_info", "message", "msg") else ""
            val lowerErr = errInfo.lowercase(Locale.ROOT)
            val expired = res.code == 401 ||
                errno == 10001 ||
                lowerErr.contains("access_token") ||
                lowerErr.contains("invalid token") ||
                errInfo.contains("过期")
            if (expired && attempt == 0 && !didRefresh && cur.refreshToken.isNotEmpty()) {
                didRefresh = true
                val refreshed = refreshToken(cur.refreshToken, cur.deviceId)
                current = refreshed
                putCache(cacheKey, refreshed)
                continue
            }
            if (res.code < 200 || res.code >= 300 || parsed == null) {
                AppLog.w("CloudPlayback", "UC TV /file($method) failed http=${res.code}")
                return null
            }
            if (status != 0 && status != 200) {
                AppLog.w("CloudPlayback", "UC TV /file($method) rejected status=$status errno=$errno")
                return null
            }
            return parsed
        }
        return null
    }

    @JvmStatic
    fun extractDownloadUrl(payload: JSONObject?): String = extractDownloadUrl(payload, 0L)

    @JvmStatic
    fun extractDownloadUrl(payload: JSONObject?, expectedSize: Long): String =
        KinoUcTvOpenApiCodecSupport.extractDownloadUrl(payload, expectedSize)

    @JvmStatic
    fun extractStreamingVariants(payload: JSONObject?): List<StreamVariant> =
        KinoUcTvOpenApiCodecSupport.extractStreamingVariants(payload)

    @JvmStatic
    fun clearRefreshedCache() {
        REFRESHED_CACHE.clear()
    }

    private fun baseDeviceQuery(
        reqId: String,
        accessToken: String,
        deviceId: String
    ): Map<String, String> =
        KinoUcTvOpenApiCodecSupport.baseDeviceQuery(reqId, accessToken, deviceId)

    @JvmStatic
    fun buildOpenApiUrl(pathname: String, query: Map<String, String>): String =
        KinoUcTvOpenApiCodecSupport.buildOpenApiUrl(pathname, query)

    @Throws(IOException::class)
    private fun httpRequest(
        method: String,
        urlStr: String,
        headers: Map<String, String>?,
        jsonBody: String?
    ): HttpRes {
        val conn = ProxyAddress.openHttpConnection(URL(urlStr))
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = false
            if (headers != null) {
                for ((k, v) in headers) {
                    if (k != null && v != null) conn.setRequestProperty(k, v)
                }
            }
            if (jsonBody != null) {
                conn.doOutput = true
                val payload = jsonBody.toByteArray(StandardCharsets.UTF_8)
                conn.outputStream.use { os -> os.write(payload) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                ?: return HttpRes(code, "")
            stream.use { input ->
                val baos = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (total < MAX_RESPONSE_BYTES) {
                    val toRead = minOf(buf.size, MAX_RESPONSE_BYTES - total)
                    val n = input.read(buf, 0, toRead)
                    if (n == -1) break
                    baos.write(buf, 0, n)
                    total += n
                }
                return HttpRes(code, String(baos.toByteArray(), StandardCharsets.UTF_8))
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun optCleanString(obj: JSONObject, vararg keys: String): String =
        KinoUcTvOpenApiCodecSupport.optCleanString(obj, *keys)

    private fun parseJsonSafe(raw: String?): JSONObject? =
        KinoUcTvOpenApiCodecSupport.parseJsonSafe(raw)

    private fun hexDigest(algorithm: String, text: String): String =
        KinoUcTvOpenApiCodecSupport.hexDigest(algorithm, text)
}
