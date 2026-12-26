// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Application
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException

/**
 * Off-screen Android WebView JavaScript fallback engine for async Promise/ES2022+/DOMParser
 * spiders that cannot execute inside QuickJS.
 *
 * Enforces SSRF blocking on loopback/LAN targets, isolated per-site SharedPreferences storage,
 * and API-23-safe [CountDownLatch] call bridging.
 */
class WebViewJsEngine @Throws(Exception::class) constructor(
    private val app: Application,
    config: Cms.Config?,
    private val site: Cms.Site,
) : SourceEngine {

    private class CallFuture {
        private val latch = CountDownLatch(1)
        @Volatile private var result: String? = null
        @Volatile private var error: Throwable? = null

        fun isDone(): Boolean = latch.count == 0L

        fun resolve(value: String?) {
            if (latch.count == 0L) return
            result = value
            latch.countDown()
        }

        fun reject(cause: Throwable) {
            if (latch.count == 0L) return
            error = cause
            latch.countDown()
        }

        @Throws(Exception::class)
        fun await(timeoutMs: Long): String {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw TimeoutException("timed out after ${timeoutMs}ms")
            }
            error?.let { err ->
                if (err is Exception) throw err
                throw IOException(err.message, err)
            }
            return result ?: ""
        }
    }

    private val credentials: Map<String, String> =
        NetdiskCookieSync.approvedCredentials(app, config, site)
    private val storage: SharedPreferences =
        app.getSharedPreferences("wvjs-source-${shortSha256(site.key)}", 0)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val proxyKey: String = UUID.randomUUID().toString().replace("-", "")
    private val inflight = ConcurrentHashMap<String, CallFuture>()
    private val seq = AtomicInteger(1)
    private var webView: WebView? = null
    @Volatile private var closed = false

    init {
        val scriptText = resolveScriptSource(site)
        if (scriptText.isBlank()) {
            throw IOException("WebView JS 引擎未能读取脚本源码")
        }
        if (JsEngine.isQuickJsBytecode(scriptText)) {
            throw IOException("QuickJS 字节码脚本无法在 WebView 引擎执行")
        }
        try {
            bootWebView()
            val cfg = JSONObject().apply {
                put("skey", site.key)
                put("stype", site.type)
                put("ext", NetdiskCookieSync.approvedExt(app, config, site) ?: "")
                put("proxyUrl", "${LocalProxy.address()}/proxy?do=js&site=$proxyKey")
            }
            val callId = nextCallId()
            val future = registerCall(callId)
            val loadJs =
                "window.__mmHost.load(" +
                    "${JSONObject.quote(callId)}," +
                    "${JSONObject.quote(scriptText)}," +
                    "${JSONObject.quote(cfg.toString())});"
            dispatchJs(loadJs)
            awaitCall(callId, future, DEFAULT_TIMEOUT_MS)

            LocalProxy.webViewJsProxy = LocalProxy.ScriptResolver { params ->
                proxyFor(params)?.let { src ->
                    arrayOfNulls<Any>(src.size).also { dst -> System.arraycopy(src, 0, dst, 0, src.size) }
                }
            }
            ACTIVE_ENGINES[proxyKey] = this
        } catch (err: Exception) {
            close()
            throw err
        }
    }

    @Throws(Exception::class)
    private fun resolveScriptSource(targetSite: Cms.Site): String {
        val extObj = targetSite.ext as? JSONObject
        if (extObj != null) {
            val embedded = Cms.optSafeString(extObj, "_mm_entrySource", "")
            if (embedded.isNotEmpty()) return embedded
        }
        if (Cms.isHttp(targetSite.api)) {
            return Cms.fetch(targetSite.api, targetSite.headers)
        }
        throw IOException("不支持的 WebView JS 地址")
    }

    @Throws(Exception::class)
    private fun bootWebView() {
        val cryptoAsset = loadAssetCached(app, "js-host/crypto-js.js")
        val hostAsset = loadAssetCached(app, "js-host/webview-drpy-host.js")
        val bootFuture = CallFuture()

        mainHandler.post {
            try {
                val wv = WebView(app)
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    if (Build.VERSION.SDK_INT >= 21) {
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                }
                wv.addJavascriptInterface(JsHostBridge(), "__mmBridge")
                wv.webViewClient =
                    if (Build.VERSION.SDK_INT >= 26) {
                        Api26SandboxClient(bootFuture, cryptoAsset, hostAsset)
                    } else {
                        SandboxWebViewClient(bootFuture, cryptoAsset, hostAsset)
                    }
                webView = wv
                wv.loadDataWithBaseURL(
                    "https://localhost/",
                    "<!doctype html><html><head><meta charset=\"utf-8\"></head><body></body></html>",
                    "text/html",
                    "utf-8",
                    null,
                )
            } catch (err: Throwable) {
                bootFuture.reject(err)
            }
        }

        try {
            bootFuture.await(10_000L)
        } catch (err: Exception) {
            throw IOException("WebView JS 环境初始化失败：${err.message}", err)
        }
    }

    private open inner class SandboxWebViewClient(
        private val ready: CallFuture,
        private val cryptoJs: String,
        private val hostJs: String,
    ) : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse? {
            val reqUrl = request?.url?.toString() ?: ""
            if (reqUrl.startsWith(VIRTUAL_LIB_PREFIX)) {
                val libName = reqUrl.substring(VIRTUAL_LIB_PREFIX.length)
                val assetPath =
                    when (libName) {
                        "cat-lib.mjs", "cat.js" -> "js-host/cat-lib.mjs"
                        "catvod.mjs" -> "js-host/catvod.mjs"
                        "cheerio-bridge.mjs" -> "js-host/cheerio-bridge.mjs"
                        "http-shim.mjs" -> "js-host/http-shim.mjs"
                        else -> null
                    }
                if (assetPath != null) {
                    try {
                        val stream = app.assets.open(assetPath)
                        val headers = hashMapOf("Access-Control-Allow-Origin" to "*")
                        return WebResourceResponse("text/javascript", "utf-8", 200, "OK", headers, stream)
                    } catch (_: IOException) {
                    }
                }
            }
            return super.shouldInterceptRequest(view, request)
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            if (ready.isDone()) return
            if (Build.VERSION.SDK_INT >= 19 && view != null) {
                view.evaluateJavascript("$cryptoJs\n;$hostJs\n;'ready';") {
                    ready.resolve("ok")
                }
            } else {
                ready.reject(IOException("WebView API 版本过低"))
            }
        }
    }

    private inner class Api26SandboxClient(
        ready: CallFuture,
        cryptoJs: String,
        hostJs: String,
    ) : SandboxWebViewClient(ready, cryptoJs, hostJs) {
        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?,
        ): Boolean {
            rejectAllPending("WebView JS 渲染进程已异常退出")
            close()
            return true
        }
    }

    private inner class JsHostBridge {
        private fun isBlockedHost(targetUrl: String): Boolean {
            return try {
                val host = URI(targetUrl).host
                if (host.isNullOrEmpty()) return true
                val lower = host.lowercase(Locale.ROOT)
                if (lower == "localhost" ||
                    lower.endsWith(".localhost") ||
                    lower == "0.0.0.0" ||
                    lower == "::1" ||
                    lower == "[::1]"
                ) {
                    return true
                }
                for (addr in InetAddress.getAllByName(host)) {
                    if (addr.isLoopbackAddress ||
                        addr.isAnyLocalAddress ||
                        addr.isLinkLocalAddress ||
                        addr.isSiteLocalAddress ||
                        ConfigTransferServer.isAllowedLanPeer(addr)
                    ) {
                        return true
                    }
                }
                false
            } catch (_: Throwable) {
                true
            }
        }

        @JavascriptInterface
        fun req(url: String?, optJson: String?): String {
            val out = JSONObject()
            try {
                if (url == null || !Cms.isHttp(url) || isBlockedHost(url)) {
                    return out.put("code", 0).put("content", "").toString()
                }
                val opts = if (optJson.isNullOrEmpty()) JSONObject() else JSONObject(optJson)
                val method = opts.optString("method", "GET").uppercase(Locale.ROOT)
                val bufferMode = opts.optInt("buffer", 0)
                val followRedirect = opts.optInt("redirect", 1) != 0
                val timeoutMs = opts.optInt("timeout", 15_000).coerceIn(2_000, 20_000).toLong()

                val baseClient = if (followRedirect) followHttpClient() else noFollowHttpClient()
                val client =
                    baseClient.newBuilder()
                        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                        .build()

                val reqBuilder = Request.Builder().url(url)
                var contentType: String? = null
                var hasUserAgent = false
                opts.optJSONObject("headers")?.let { hdrObj ->
                    val keys = hdrObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = hdrObj.optString(k, "")
                        if (k.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                        if (k.equals("Content-Type", ignoreCase = true)) contentType = v
                        if (v.isNotEmpty()) reqBuilder.header(k, v)
                    }
                }
                if (!hasUserAgent) reqBuilder.header("User-Agent", Cms.MOBILE_USER_AGENT)

                when (method) {
                    "POST", "PUT", "PATCH" -> {
                        val rawBody = if (opts.has("data")) opts.opt("data") else opts.opt("body")
                        val bodyText = rawBody?.toString() ?: ""
                        val postType = opts.optString("postType", "")
                        val resolvedMime =
                            contentType ?: if (postType.equals("form", ignoreCase = true)) {
                                "application/x-www-form-urlencoded; charset=utf-8"
                            } else {
                                "application/json; charset=utf-8"
                            }
                        reqBuilder.method(method, bodyText.toRequestBody(resolvedMime.toMediaTypeOrNull()))
                    }
                    "HEAD" -> reqBuilder.head()
                    else -> reqBuilder.get()
                }

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (isBlockedHost(resp.request.url.toString())) {
                        return out.put("code", 0).put("content", "").toString()
                    }
                    out.put("code", resp.code)
                    val respHdrs = JSONObject()
                    for (name in resp.headers.names()) {
                        respHdrs.put(name.lowercase(Locale.ROOT), resp.header(name))
                    }
                    out.put("headers", respHdrs)
                    val bytes = resp.body?.let { readCappedBytes(it.byteStream()) } ?: ByteArray(0)
                    when (bufferMode) {
                        2 -> out.put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                        1 -> {
                            if (bytes.size > 1024 * 1024) {
                                throw IOException("Binary array response exceeds 1 MiB limit; use buffer=2")
                            }
                            val arr = JSONArray()
                            for (b in bytes) arr.put(b.toInt() and 0xFF)
                            out.put("content", arr)
                        }
                        else -> out.put("content", String(bytes, StandardCharsets.UTF_8))
                    }
                }
            } catch (err: Exception) {
                try {
                    out.put("code", 0).put("content", "").put("error", err.message)
                } catch (_: Exception) {
                }
            }
            return out.toString()
        }

        private fun isProtectedCredentialKey(key: String): Boolean =
            NetdiskCookieSync.readScriptCredential(credentials, key, ':', "\u0000") != "\u0000"

        @JavascriptInterface
        fun localGet(key: String?): String =
            NetdiskCookieSync.readScriptCredential(
                credentials,
                key ?: "",
                ':',
                storage.getString(key, "") ?: "",
            )

        @JavascriptInterface
        fun localSet(key: String?, value: String?) {
            val k = key ?: return
            val v = value ?: ""
            if (k.isEmpty() || k.length > 256 || v.length > 65_536 || isProtectedCredentialKey(k)) {
                return
            }
            storage.edit().putString(k, v).apply()
        }

        @JavascriptInterface
        fun localDelete(key: String?) {
            val k = key ?: return
            if (k.isEmpty() || k.length > 256 || isProtectedCredentialKey(k)) return
            storage.edit().remove(k).apply()
        }

        @JavascriptInterface
        fun resolve(callId: String, result: String?) {
            inflight.remove(callId)?.resolve(result ?: "")
        }

        @JavascriptInterface
        fun reject(callId: String, message: String?) {
            inflight.remove(callId)?.reject(IOException(message ?: "WebView JS 执行异常"))
        }
    }

    private fun nextCallId(): String = "c${seq.getAndIncrement()}"

    private fun registerCall(callId: String): CallFuture =
        CallFuture().also { inflight[callId] = it }

    @Throws(IOException::class)
    private fun dispatchJs(script: String) {
        if (closed) throw IOException("WebView JS 引擎已关闭")
        mainHandler.post {
            val wv = webView
            if (!closed && wv != null) {
                wv.evaluateJavascript(script, null)
            }
        }
    }

    @Throws(Exception::class)
    private fun awaitCall(callId: String, future: CallFuture, timeoutMs: Long): String {
        return try {
            future.await(timeoutMs)
        } catch (err: Exception) {
            inflight.remove(callId)
            val cause = err.cause
            if (cause is Exception) throw cause
            if (err is IOException) throw err
            throw IOException("WebView JS 调用超时或失败：${err.message}", err)
        }
    }

    @Synchronized
    @Throws(Exception::class)
    private fun invokeHost(method: String, vararg args: Any?): String {
        if (closed) throw IOException("WebView JS 引擎已关闭")
        val payload = JSONArray()
        for (arg in args) payload.put(arg ?: JSONObject.NULL)
        val callId = nextCallId()
        val future = registerCall(callId)
        val script =
            "window.__mmHost.call(" +
                "${JSONObject.quote(callId)}," +
                "${JSONObject.quote(method)}," +
                "${JSONObject.quote(payload.toString())});"
        dispatchJs(script)
        return awaitCall(callId, future, DEFAULT_TIMEOUT_MS)
    }

    private fun rejectAllPending(reason: String) {
        val err = IOException(reason)
        for ((_, future) in inflight.entries) {
            future.reject(err)
        }
        inflight.clear()
    }

    @Throws(Exception::class)
    override fun home(): String = invokeHost("home", true)

    @Throws(Exception::class)
    override fun homeVideos(): String = invokeHost("homeVod")

    @Throws(Exception::class)
    override fun category(categoryId: String?, page: Int): String = category(categoryId, page, null)

    @Throws(Exception::class)
    override fun category(
        categoryId: String?,
        page: Int,
        filters: Map<String, String>?,
    ): String {
        val ext = if (filters == null) JSONObject() else JSONObject(filters)
        return invokeHost(
            "category",
            categoryId ?: "",
            page.toString(),
            !filters.isNullOrEmpty(),
            ext,
        )
    }

    @Throws(Exception::class)
    override fun detail(videoId: String?): String = invokeHost("detail", videoId ?: "")

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String =
        invokeHost("search", keyword ?: "", false, page.toString())

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        invokeHost("play", flag ?: "", id ?: "", JSONArray())

    @Throws(Exception::class)
    override fun action(action: String?): String = invokeHost("action", action ?: "")

    @Throws(Exception::class)
    fun proxy(params: Map<String, String>): Array<Any> {
        val raw = invokeHost("proxy", JSONObject(params))
        val arr = JSONArray(raw)
        val statusCode = arr.optInt(0, 200)
        val mimeType = arr.optString(1, "application/octet-stream")
        val bodyObj = arr.opt(2)
        val headersOut = LinkedHashMap<String, String>()
        arr.optJSONObject(3)?.let { hdrs ->
            val keys = hdrs.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headersOut[k] = hdrs.optString(k, "")
            }
        }
        val bytes: ByteArray =
            if (bodyObj is String && arr.optInt(4, 0) == 1) {
                Base64.decode(bodyObj, Base64.DEFAULT)
            } else {
                bodyObj?.toString()?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
            }
        return arrayOf(statusCode, mimeType, bytes, headersOut)
    }

    override fun requiresExternalRuntime(): Boolean = false

    override fun isClosed(): Boolean = closed

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        ACTIVE_ENGINES.remove(proxyKey)
        rejectAllPending("WebView JS 引擎已关闭")
        mainHandler.post {
            val wv = webView
            webView = null
            if (wv != null) {
                try {
                    wv.removeJavascriptInterface("__mmBridge")
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.destroy()
                } catch (_: Throwable) {
                }
            }
        }
    }

    companion object {
        private const val VIRTUAL_LIB_PREFIX = "https://localhost/__lib/"
        private const val DEFAULT_TIMEOUT_MS = 25_000L
        private const val MAX_RESPONSE_BYTES = 12 * 1024 * 1024

        private val ACTIVE_ENGINES = ConcurrentHashMap<String, WebViewJsEngine>()
        private val ASSET_TEXT_CACHE = ConcurrentHashMap<String, String>()
        @Volatile private var followClientRef: OkHttpClient? = null
        @Volatile private var noFollowClientRef: OkHttpClient? = null

        private val FALLBACK_ERROR_HINTS = arrayOf(
            "syntaxerror", "referenceerror", "typeerror", "promise", "settimeout",
            "domparser", "window", "document", "unexpected", "quickjs",
            "not a function", "not defined", "async", "es module",
        )

        private fun followHttpClient(): OkHttpClient {
            followClientRef?.let { return it }
            return synchronized(this) {
                followClientRef ?: MoviePlayer.mediaHttpClient()
                    .newBuilder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
                    .also { followClientRef = it }
            }
        }

        private fun noFollowHttpClient(): OkHttpClient {
            noFollowClientRef?.let { return it }
            return synchronized(this) {
                noFollowClientRef ?: MoviePlayer.mediaHttpClient()
                    .newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build()
                    .also { noFollowClientRef = it }
            }
        }

        @Throws(IOException::class)
        private fun loadAssetCached(app: Application, path: String): String {
            ASSET_TEXT_CACHE[path]?.let { return it }
            val content =
                app.assets.open(path).use { input ->
                    val sink = ByteArrayOutputStream(8192)
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        sink.write(buf, 0, n)
                    }
                    String(sink.toByteArray(), StandardCharsets.UTF_8)
                }
            ASSET_TEXT_CACHE.putIfAbsent(path, content)
            return content
        }

        @JvmStatic
        fun shouldFallbackFromJsError(error: Throwable?): Boolean {
            if (error == null) return false
            if (error is JsEngine.DrpyRuleDetected) return true
            if (error is UnknownHostException ||
                error is ConnectException ||
                error is SocketTimeoutException ||
                error is SSLException ||
                error is InterruptedException
            ) {
                return false
            }
            val msg = error.message ?: return true
            val lower = msg.lowercase(Locale.ROOT)
            if (lower.contains("来源返回 http") ||
                lower.contains("配置已更改") ||
                lower.contains("已关闭")
            ) {
                return false
            }
            return FALLBACK_ERROR_HINTS.any { lower.contains(it) }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun proxyFor(params: Map<String, String>): Array<Any>? {
            val key = params["site"] ?: return null
            val engine = ACTIVE_ENGINES[key]
            if (engine == null || engine.closed) return null
            return engine.proxy(params)
        }

        @Throws(IOException::class)
        private fun readCappedBytes(input: InputStream): ByteArray {
            val sink = ByteArrayOutputStream(8192)
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > MAX_RESPONSE_BYTES) break
                sink.write(buf, 0, n)
            }
            return sink.toByteArray()
        }

        private fun shortSha256(input: String?): String =
            try {
                val digest =
                    MessageDigest.getInstance("SHA-256")
                        .digest(input.toString().toByteArray(StandardCharsets.UTF_8))
                buildString(16) {
                    for (i in 0 until 8) {
                        append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
                    }
                }
            } catch (_: Exception) {
                Integer.toHexString(input.toString().hashCode())
            }
    }
}
