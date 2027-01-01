// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import com.poixtig.kino.ProxyAddress
import com.poixtig.kino.RequestScope
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Cache
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Process-wide shared OkHttp 5 transport for Kino Android TV.
 *
 * Centralizes TCP/TLS connection pooling, HTTP/2 multiplexing, RFC 8305 Happy Eyeballs
 * (`fastFallback`), canonical signed-URL cache keys (`cacheUrlOverride`), [KinoNetworkDns],
 * [RequestScope] cancellation, and bounded response reading so feature modules share one
 * resilient transport stack.
 */
object KinoHttpClient {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val VOLATILE_CACHE_QUERY_KEYS = setOf(
        "token",
        "access_token",
        "auth_key",
        "sign",
        "sig",
        "signature",
        "expires",
        "expire",
        "exp",
        "e",
        "t",
        "ts",
        "timestamp",
        "nonce",
        "ossaccesskeyid",
        "x-oss-expires",
        "x-oss-signature",
        "x-oss-security-token",
        "x-oss-date",
        "x-oss-credential",
        "x-amz-expires",
        "x-amz-signature",
        "x-amz-security-token",
        "x-amz-date",
        "x-amz-credential",
        "q-sign-time",
        "q-key-time",
        "q-signature",
        "x-cos-security-token",
    )

    @Volatile
    private var sharedClient: OkHttpClient? = null
    private val timeoutClients = ConcurrentHashMap<String, OkHttpClient>()
    private const val MAX_TIMEOUT_CLIENTS = 32

    @Volatile
    private var diskCache: Cache? = null

    class Response @JvmOverloads constructor(
        @JvmField val code: Int,
        @JvmField val body: ByteArray,
        @JvmField val location: String = "",
        @JvmField val headers: Map<String, List<String>> = emptyMap(),
    ) {
        val isSuccessful: Boolean
            get() = code in 200..299

        fun bodyString(): String =
            if (body.isEmpty()) "" else String(body, StandardCharsets.UTF_8)

        fun header(name: String): String? {
            for ((k, values) in headers.entries) {
                if (k.equals(name, ignoreCase = true) && values.isNotEmpty()) {
                    return values[0]
                }
            }
            return null
        }

        fun headers(name: String): List<String> {
            val out = ArrayList<String>()
            for ((k, values) in headers.entries) {
                if (k.equals(name, ignoreCase = true)) {
                    out.addAll(values)
                }
            }
            return out
        }
    }

    /**
     * Attaches an optional HTTP disk cache (used together with OkHttp 5 `cacheUrlOverride`)
     * for artwork and metadata requests. Safe to call early during app startup.
     */
    @JvmStatic
    @JvmOverloads
    fun configureDiskCache(cacheDir: File, maxBytes: Long = 32L * 1024 * 1024) {
        if (diskCache != null) return
        synchronized(this) {
            if (diskCache != null) return
            try {
                if (!cacheDir.exists()) {
                    cacheDir.mkdirs()
                }
                val cache = Cache(cacheDir, maxOf(4L * 1024 * 1024, maxBytes))
                diskCache = cache
                sharedClient?.let { current ->
                    sharedClient = current.newBuilder().cache(cache).build()
                    timeoutClients.clear()
                }
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Computes a canonical [HttpUrl] by stripping volatile signing/expiry query parameters
     * (e.g. `token`, `sign`, `expires`, `x-oss-*`, `x-amz-*`) so OkHttp 5's
     * [Request.Builder.cacheUrlOverride] can reuse cached entries across signed CDN/netdisk URLs.
     * Returns null when the URL has no volatile query parameters or cannot be parsed.
     */
    @JvmStatic
    fun canonicalCacheUrl(rawUrl: String?): HttpUrl? {
        if (rawUrl.isNullOrBlank()) return null
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        if (parsed.querySize == 0) return null
        var stripped = false
        val builder = parsed.newBuilder().query(null)
        for (i in 0 until parsed.querySize) {
            val name = parsed.queryParameterName(i)
            val lower = name.lowercase(Locale.ROOT)
            if (lower in VOLATILE_CACHE_QUERY_KEYS ||
                lower.startsWith("x-oss-") ||
                lower.startsWith("x-amz-") ||
                lower.startsWith("x-cos-")
            ) {
                stripped = true
            } else {
                builder.addQueryParameter(name, parsed.queryParameterValue(i))
            }
        }
        return if (stripped) builder.build() else null
    }

    /** Applies OkHttp 5 [Request.Builder.cacheUrlOverride] when [rawUrl] contains volatile signing params. */
    @JvmStatic
    fun applyCacheUrlOverride(rb: Request.Builder, rawUrl: String?): Request.Builder {
        val canonical = canonicalCacheUrl(rawUrl)
        if (canonical != null) {
            rb.cacheUrlOverride(canonical)
        }
        return rb
    }

    @JvmStatic
    fun baseClient(): OkHttpClient {
        val existing = sharedClient
        if (existing != null) return existing
        return synchronized(this) {
            sharedClient?.let { return it }
            ProxyAddress.ensureLoopbackDirectProxySelector()
            val dispatcher = Dispatcher(KinoExecutors.newBoundedPool("kino-http", 24, 60L))
            dispatcher.maxRequests = 48
            dispatcher.maxRequestsPerHost = 10
            val builder = OkHttpClient.Builder()
                .dns(KinoNetworkDns)
                .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
                .dispatcher(dispatcher)
                .connectTimeout(5_000, TimeUnit.MILLISECONDS)
                .readTimeout(8_000, TimeUnit.MILLISECONDS)
                .writeTimeout(8_000, TimeUnit.MILLISECONDS)
                .fastFallback(true)
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
            diskCache?.let { builder.cache(it) }
            val created = builder.build()
            sharedClient = created
            created
        }
    }

    @JvmStatic
    @JvmOverloads
    fun withTimeouts(
        connectMs: Int,
        readMs: Int,
        callMs: Int = 0,
        followRedirects: Boolean = true,
    ): OkHttpClient {
        val cMs = maxOf(400, connectMs)
        val rMs = maxOf(500, readMs)
        val kMs = if (callMs > 0) maxOf(800, callMs) else 0
        val key = "$cMs:$rMs:$kMs:$followRedirects"
        timeoutClients[key]?.let { return it }
        val builder = baseClient().newBuilder()
            .connectTimeout(cMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(rMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(rMs.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .callTimeout(kMs.toLong(), TimeUnit.MILLISECONDS)
        val built = builder.build()
        if (timeoutClients.size >= MAX_TIMEOUT_CLIENTS) {
            timeoutClients.clear()
        }
        return timeoutClients.putIfAbsent(key, built) ?: built
    }

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun get(
        url: String,
        headers: Map<String, String>? = null,
        connectMs: Int = 5_000,
        readMs: Int = 8_000,
        maxBytes: Int = 2 * 1024 * 1024,
        followRedirects: Boolean = true,
        includeErrorBody: Boolean = false,
        throwOnOverflow: Boolean = false,
        useCanonicalCacheUrl: Boolean = false,
    ): Response {
        val trimmed = url.trim()
        val rb = Request.Builder().url(trimmed).get()
        if (useCanonicalCacheUrl) {
            applyCacheUrlOverride(rb, trimmed)
        }
        applyHeaders(rb, headers)
        val client = withTimeouts(connectMs, readMs, 0, followRedirects)
        return executeRequest(client, rb.build(), maxBytes, includeErrorBody, throwOnOverflow)
    }

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun getWithClient(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>? = null,
        maxBytes: Int = 2 * 1024 * 1024,
        includeErrorBody: Boolean = false,
        throwOnOverflow: Boolean = false,
        useCanonicalCacheUrl: Boolean = false,
    ): Response {
        val trimmed = url.trim()
        val rb = Request.Builder().url(trimmed).get()
        if (useCanonicalCacheUrl) {
            applyCacheUrlOverride(rb, trimmed)
        }
        applyHeaders(rb, headers)
        return executeRequest(client, rb.build(), maxBytes, includeErrorBody, throwOnOverflow)
    }

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun postJson(
        url: String,
        jsonBody: ByteArray,
        headers: Map<String, String>? = null,
        connectMs: Int = 8_000,
        readMs: Int = 12_000,
        maxBytes: Int = 2 * 1024 * 1024,
        followRedirects: Boolean = false,
        includeErrorBody: Boolean = true,
        throwOnOverflow: Boolean = false,
    ): Response {
        val rb = Request.Builder()
            .url(url.trim())
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
        applyHeaders(rb, headers)
        val client = withTimeouts(connectMs, readMs, 0, followRedirects)
        return executeRequest(client, rb.build(), maxBytes, includeErrorBody, throwOnOverflow)
    }

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun request(
        method: String,
        url: String,
        bodyBytes: ByteArray? = null,
        contentType: String? = null,
        headers: Map<String, String>? = null,
        connectMs: Int = 8_000,
        readMs: Int = 12_000,
        maxBytes: Int = 2 * 1024 * 1024,
        followRedirects: Boolean = false,
        includeErrorBody: Boolean = true,
        throwOnOverflow: Boolean = false,
        onCallCreated: ((Call) -> Unit)? = null,
    ): Response {
        val mediaType = contentType?.toMediaTypeOrNull()
        val reqBody = bodyBytes?.toRequestBody(mediaType)
        val rb = Request.Builder().url(url.trim())
        if (method.equals("GET", ignoreCase = true) && reqBody == null) {
            rb.get()
        } else if (method.equals("HEAD", ignoreCase = true) && reqBody == null) {
            rb.head()
        } else {
            rb.method(method.uppercase(Locale.ROOT), reqBody ?: ByteArray(0).toRequestBody(mediaType))
        }
        applyHeaders(rb, headers)
        val client = withTimeouts(connectMs, readMs, 0, followRedirects)
        return executeRequest(client, rb.build(), maxBytes, includeErrorBody, throwOnOverflow, onCallCreated)
    }

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun executeRequest(
        client: OkHttpClient,
        request: Request,
        maxBytes: Int,
        includeErrorBody: Boolean = false,
        throwOnOverflow: Boolean = false,
        onCallCreated: ((Call) -> Unit)? = null,
    ): Response {
        RequestScope.checkCurrent()
        val call: Call = client.newCall(request)
        onCallCreated?.invoke(call)
        val cancelHook = Runnable {
            try {
                call.cancel()
            } catch (_: Throwable) {
            }
        }
        RequestScope.onCancel(cancelHook)
        return try {
            call.execute().use { resp ->
                val code = resp.code
                val location = resp.header("Location") ?: ""
                val respHeaders = resp.headers.toMultimap()
                val ok = code in 200..299
                if (!ok && !includeErrorBody) {
                    return Response(code, ByteArray(0), location, respHeaders)
                }
                val body = resp.body
                val contentLen = body.contentLength()
                if (throwOnOverflow && maxBytes > 0 && contentLen > maxBytes) {
                    throw IOException("响应超出大小限制")
                }
                val initCap = if (contentLen in 1 until (256 * 1024)) contentLen.toInt() else 8192
                val out = ByteArrayOutputStream(initCap)
                val buf = ByteArray(8192)
                var total = 0
                body.byteStream().use { input ->
                    while (true) {
                        if (Thread.currentThread().isInterrupted) {
                            call.cancel()
                            throw InterruptedIOException("Request cancelled")
                        }
                        val n = input.read(buf)
                        if (n == -1) break
                        if (maxBytes > 0 && total + n > maxBytes) {
                            if (throwOnOverflow) {
                                call.cancel()
                                throw IOException("响应超出大小限制")
                            }
                            val remaining = maxBytes - total
                            if (remaining > 0) {
                                out.write(buf, 0, remaining)
                            }
                            call.cancel()
                            break
                        }
                        out.write(buf, 0, n)
                        total += n
                    }
                }
                Response(code, out.toByteArray(), location, respHeaders)
            }
        } finally {
            RequestScope.offCancel(cancelHook)
        }
    }

    private fun applyHeaders(rb: Request.Builder, headers: Map<String, String>?) {
        if (headers == null) return
        for ((k, v) in headers.entries) {
            if (k.isNotEmpty()) {
                rb.header(k, v)
            }
        }
    }
}
