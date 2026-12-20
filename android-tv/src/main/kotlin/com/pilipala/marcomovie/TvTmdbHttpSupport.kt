// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.os.Build
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/**
 * TMDB DoH IP-override connection pool, bad-IP cooldown tracking, bounded OkHttp/HttpURLConnection
 * JSON & image fetching, and connectivity probe extracted from [TvTmdbArtworkClient].
 */
internal object TvTmdbHttpSupport {
    private const val MAX_JSON_BYTES = 2L * 1024 * 1024
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    private fun badIpKey(host: String?, ip: InetAddress?): String =
        "${host?.lowercase(Locale.ROOT) ?: ""}|${ip?.hostAddress ?: "sys"}"

    @JvmStatic
    fun isBadIp(host: String?, ip: InetAddress?, now: Long): Boolean {
        if (host == null || ip == null) return false
        val key = badIpKey(host, ip)
        val until = TvTmdbArtworkClient.BAD_HOST_IP_UNTIL[key] ?: return false
        if (until > now) return true
        TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.remove(key, until)
        return false
    }

    @JvmStatic
    fun markHostIpFailed(host: String?, ip: InetAddress?) {
        if (host.isNullOrEmpty() || ip == null) return
        val lower = host.lowercase(Locale.ROOT)
        TvTmdbArtworkClient.GOOD_HOST_IP.remove(lower, ip)
        if (TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.size > 128) {
            TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.clear()
        }
        TvTmdbArtworkClient.BAD_HOST_IP_UNTIL[badIpKey(lower, ip)] =
            System.currentTimeMillis() + TvTmdbArtworkClient.BAD_IP_TTL_MS
    }

    @JvmStatic
    fun markLastHostIpFailed(host: String?) {
        if (host.isNullOrEmpty()) return
        val last = TvTmdbArtworkClient.LAST_HOST_IP[host.lowercase(Locale.ROOT)]
        if (last != null) {
            markHostIpFailed(host, last)
        }
    }

    /**
     * Opens an HTTP/HTTPS connection with built-in DoH resolution (delegated to
     * [Cms.resolveViaDoh]) and API 23 ISRG Root X1 trust support. Never embeds literal DNS
     * resolver IPs.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun openDohConnection(
        url: URL,
        preferDohFirst: Boolean,
        connectMs: Int,
        readMs: Int
    ): HttpURLConnection {
        Cms.ensureApi23RootTrust()
        val host = url.host
        var overrideIp: InetAddress? = null
        if (preferDohFirst && !host.isNullOrEmpty()) {
            val lower = host.lowercase(Locale.ROOT)
            val now = System.currentTimeMillis()
            val good = TvTmdbArtworkClient.GOOD_HOST_IP[lower]
            if (good != null && !isBadIp(lower, good, now)) {
                overrideIp = good
            } else {
                val resolved = Cms.resolveViaDoh(host)
                if (resolved != null) {
                    for (ip in resolved) {
                        if (ip != null && !isBadIp(lower, ip, now)) {
                            overrideIp = ip
                            break
                        }
                    }
                    if (overrideIp == null && resolved.isNotEmpty()) {
                        overrideIp = resolved[0]
                    }
                }
            }
            if (overrideIp != null) {
                TvTmdbArtworkClient.LAST_HOST_IP[lower] = overrideIp
            }
        }
        val conn = openConnectionWithIpOverride(url, overrideIp)
        conn.connectTimeout = connectMs
        conn.readTimeout = readMs
        return conn
    }

    @Throws(IOException::class)
    private fun openConnectionWithIpOverride(url: URL, overrideIp: InetAddress?): HttpURLConnection {
        if (overrideIp == null) {
            return ProxyAddress.openHttpConnection(url)
        }
        val originalHost = url.host
        val port = url.port
        val ipLiteral =
            if (overrideIp is Inet6Address) "[${overrideIp.hostAddress}]"
            else overrideIp.hostAddress
        val hostHeader =
            if (port >= 0 && port != url.defaultPort) "$originalHost:$port"
            else originalHost
        if ("https".equals(url.protocol, ignoreCase = true)) {
            val rewritten = URL("https", ipLiteral, port, url.file)
            val https = ProxyAddress.openHttpConnection(rewritten) as HttpsURLConnection
            var baseFactory = HttpsURLConnection.getDefaultSSLSocketFactory()
            if (Build.VERSION.SDK_INT < 24) {
                val compat = Cms.buildCompositeIsrgSocketFactory()
                if (compat != null) baseFactory = compat
            }
            https.sslSocketFactory = Cms.SniOverrideSocketFactory(baseFactory, originalHost)
            https.setHostnameVerifier { _, session ->
                HttpsURLConnection.getDefaultHostnameVerifier().verify(originalHost, session)
            }
            https.setRequestProperty("Host", hostHeader)
            return https
        }
        val rewritten = URL("http", ipLiteral, port, url.file)
        val http = ProxyAddress.openHttpConnection(rewritten)
        http.setRequestProperty("Host", hostHeader)
        return http
    }

    @JvmStatic
    fun shouldUseDohForHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val lower = host.lowercase(Locale.ROOT)
        return lower == "api.themoviedb.org" ||
            lower == "image.tmdb.org" ||
            lower.endsWith(".themoviedb.org") ||
            lower.endsWith(".tmdb.org")
    }

    /** Relative paths are produced by the TV episode metadata resolver, never by a source. */
    @JvmStatic
    @Throws(Exception::class)
    fun requestEpisodeMetadata(
        ctx: Context?,
        relativePath: String,
        language: String?
    ): JSONObject? {
        val key = TvTmdbArtworkClient.getApiKey(ctx)
        if (key.length < 16) return null
        val bearer = TvTmdbArtworkClient.isBearerToken(key)
        val sep = if (relativePath.contains("?")) "&" else "?"
        val lang = if (language == "en-US") "en-US" else "zh-CN"
        val keyParam = if (bearer) "" else "&api_key=${URLEncoder.encode(key, "UTF-8")}"
        val address = "${TvTmdbArtworkClient.getApiBaseUrl(ctx)}/3$relativePath${sep}language=$lang$keyParam"
        val response = httpGetApiJsonDetailed(address, if (bearer) key else "", 2200, 2800)
        if (response.isDefinitiveNotFound) return JSONObject()
        return if (response.isSuccessJson) JSONObject(response.body) else null
    }

    @JvmStatic
    fun httpGetApiJson(
        urlStr: String,
        bearerToken: String?,
        connectMs: Int,
        readMs: Int
    ): String? {
        val res = httpGetApiJsonDetailed(urlStr, bearerToken, connectMs, readMs)
        return if (res.isSuccessJson) res.body else null
    }

    @JvmStatic
    fun httpGetApiJsonDetailed(
        urlStr: String,
        bearerToken: String?,
        connectMs: Int,
        readMs: Int
    ): TvTmdbArtworkClient.ApiJsonResponse {
        val callerScope = RequestScope.current()
        if (TvTmdbArtworkClient.isCallerCancelled(callerScope)) {
            return TvTmdbArtworkClient.ApiJsonResponse(0, null, true, true)
        }
        val u = try {
            URL(urlStr)
        } catch (e: Exception) {
            TvTmdbArtworkClient.lastProbeError = "bad_url:${e.message}"
            return TvTmdbArtworkClient.ApiJsonResponse(0, null, true, false)
        }
        // Use OkHttp3 with custom DoH Dns so the real hostname stays in the URL (preserving exact
        // TLS SNI on Android 9+ where HttpsURLConnection strips SNI for IP-literal URLs).
        var activeCall: Call? = null
        var cancelHook: Runnable? = null
        try {
            val client = TvTmdbArtworkClient.getTmdbOkHttpClient()
                .newBuilder()
                .connectTimeout(connectMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(readMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
            val rb = Request.Builder()
                .url(u)
                .header("Accept", "application/json")
                .header("User-Agent", Cms.USER_AGENT)
            if (!bearerToken.isNullOrEmpty()) {
                rb.header("Authorization", "Bearer $bearerToken")
            }
            val callRef = client.newCall(rb.build())
            activeCall = callRef
            val hook = Runnable { callRef.cancel() }
            cancelHook = hook
            RequestScope.onCancel(hook)
            val latch = CountDownLatch(1)
            val respRef = AtomicReference<Response?>()
            val errRef = AtomicReference<IOException?>()
            callRef.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    errRef.set(e)
                    latch.countDown()
                }

                override fun onResponse(call: Call, response: Response) {
                    respRef.set(response)
                    latch.countDown()
                }
            })
            try {
                latch.await()
            } catch (_: InterruptedException) {
                callRef.cancel()
                Thread.currentThread().interrupt()
                return TvTmdbArtworkClient.ApiJsonResponse(0, null, true, true)
            }
            errRef.get()?.let { throw it }
            respRef.get().use { resp ->
                if (resp == null) {
                    return TvTmdbArtworkClient.ApiJsonResponse(
                        0, null, true, TvTmdbArtworkClient.isCallerCancelled(callerScope)
                    )
                }
                val code = resp.code
                if (TvTmdbArtworkClient.isCallerCancelled(callerScope)) {
                    return TvTmdbArtworkClient.ApiJsonResponse(code, null, true, true)
                }
                if (code == 404) {
                    TvTmdbArtworkClient.lastProbeError = "http_404"
                    return TvTmdbArtworkClient.ApiJsonResponse(404, null, false, false)
                }
                if (code !in 200..299) {
                    TvTmdbArtworkClient.lastProbeError = "http_$code"
                    return TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false)
                }
                val rbBody = resp.body
                if (rbBody == null) {
                    TvTmdbArtworkClient.lastProbeError = "empty_body"
                    return TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false)
                }
                if (rbBody.contentLength() > MAX_JSON_BYTES ||
                    rbBody.source().request(MAX_JSON_BYTES + 1)
                ) {
                    TvTmdbArtworkClient.lastProbeError = "body_too_large"
                    return TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false)
                }
                val body = String(rbBody.bytes(), StandardCharsets.UTF_8)
                val trimmed = body.trim()
                if (!trimmed.startsWith("{")) {
                    TvTmdbArtworkClient.lastProbeError = "non_json_body"
                    return TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false)
                }
                try {
                    JSONObject(trimmed)
                } catch (_: JSONException) {
                    TvTmdbArtworkClient.lastProbeError = "invalid_json"
                    return TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false)
                }
                TvTmdbArtworkClient.lastProbeError = ""
                return TvTmdbArtworkClient.ApiJsonResponse(code, body, false, false)
            }
        } catch (e: Exception) {
            val wasInterrupted =
                TvTmdbArtworkClient.isCallerCancelled(callerScope) ||
                    (e is InterruptedIOException && e !is SocketTimeoutException)
            TvTmdbArtworkClient.lastProbeError = "${e.javaClass.simpleName}:${e.message}"
            return TvTmdbArtworkClient.ApiJsonResponse(0, null, true, wasInterrupted)
        } finally {
            cancelHook?.let { RequestScope.offCancel(it) }
            if (activeCall != null && TvTmdbArtworkClient.isCallerCancelled(callerScope)) {
                activeCall.cancel()
            }
        }
    }

    @JvmStatic
    fun fetchImageBytes(ctx: Context?, rawUrl: String?, connectMs: Int, readMs: Int): ByteArray? {
        if (rawUrl.isNullOrBlank()) return null
        var currentUrl = TvTmdbArtworkClient.rewriteImageUrl(ctx, rawUrl)
        if (currentUrl.startsWith("//")) currentUrl = "https:$currentUrl"
        try {
            val u = URL(currentUrl)
            if (shouldUseDohForHost(u.host)) {
                val client = TvTmdbArtworkClient.getTmdbOkHttpClient()
                    .newBuilder()
                    .connectTimeout(connectMs.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(readMs.toLong(), TimeUnit.MILLISECONDS)
                    .build()
                val req = Request.Builder()
                    .url(u)
                    .header("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8")
                    .header("User-Agent", Cms.USER_AGENT)
                    .build()
                val call = client.newCall(req)
                val cancelHook = Runnable { call.cancel() }
                RequestScope.onCancel(cancelHook)
                try {
                    call.execute().use { resp ->
                        val rb = resp.body
                        if (!resp.isSuccessful || rb == null) return null
                        if (rb.contentLength() > MAX_IMAGE_BYTES) return null
                        val data = readBoundedBytes(rb.byteStream(), MAX_IMAGE_BYTES)
                        return if (data != null && data.isNotEmpty()) data else null
                    }
                } finally {
                    RequestScope.offCancel(cancelHook)
                }
            }
        } catch (_: Exception) {
            return null
        }
        // Non-TMDB URLs (e.g. Emby / local server): use standard HttpURLConnection with headers
        for (hop in 0 until 4) {
            var conn: HttpURLConnection? = null
            try {
                val u = URL(currentUrl)
                conn = ProxyAddress.openHttpConnection(u)
                conn.connectTimeout = connectMs
                conn.readTimeout = readMs
                RequestScope.attach(conn)
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8")
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT)
                val embyHeaders = ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl)
                for ((k, v) in embyHeaders) {
                    conn.setRequestProperty(k, v)
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, embyHeaders)
                val code = conn.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank()) return null
                    currentUrl = URL(u, loc.trim()).toString()
                    continue
                }
                if (code !in 200..299) return null
                conn.inputStream.use { stream ->
                    return readBoundedBytes(stream, MAX_IMAGE_BYTES)
                }
            } catch (_: Exception) {
                return null
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn)
                    conn.disconnect()
                }
            }
        }
        return null
    }

    @JvmStatic
    fun testConnectivity(apiKey: String?, apiProxy: String?): Boolean {
        val k = apiKey?.trim() ?: ""
        if (k.isEmpty()) return false
        val ap = TvTmdbArtworkClient.normalizeProxyBase(apiProxy)
        val base = ap.ifEmpty { TvTmdbArtworkClient.DEFAULT_API_BASE }
        val bearer = TvTmdbArtworkClient.isBearerToken(k)
        val probeUrl = "$base/3/configuration${if (bearer) "" else "?api_key=${safeUrlEncode(k)}"}"
        val res = httpGetApiJson(probeUrl, if (bearer) k else "", 2800, 3200)
        return res != null && res.contains("\"images\"") && res.contains("secure_base_url")
    }

    @Throws(IOException::class)
    private fun readBoundedBytes(input: InputStream?, maxBytes: Int): ByteArray? {
        if (input == null || maxBytes <= 0) return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            if (out.size() + n > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun safeUrlEncode(s: String): String =
        try {
            URLEncoder.encode(s, "UTF-8")
        } catch (_: Exception) {
            ""
        }
}
