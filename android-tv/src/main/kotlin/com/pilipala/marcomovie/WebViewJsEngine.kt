// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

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
 * Off-screen Chromium WebView JavaScript fallback engine for async Promise/ES2022+/DOMParser
 * spiders that fail inside the lightweight QuickJS sandbox.
 */
class WebViewJsEngine @Throws(Exception::class) constructor(
    private val app: Application,
    config: Cms.Config?,
    private val site: Cms.Site,
) : SourceEngine {

    private class PendingSlot {
        private val latch = CountDownLatch(1)
        @Volatile private var value: String? = null
        @Volatile private var failure: Throwable? = null

        fun isDone(): Boolean = latch.count == 0L

        fun complete(result: String?) {
            if (latch.count == 0L) return
            value = result
            latch.countDown()
        }

        fun completeExceptionally(error: Throwable) {
            if (latch.count == 0L) return
            failure = error
            latch.countDown()
        }

        @Throws(Exception::class)
        fun get(timeoutMs: Long): String {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw TimeoutException("timed out after ${timeoutMs}ms")
            }
            val err = failure
            if (err != null) {
                if (err is Exception) throw err
                throw IOException(err.message, err)
            }
            return value ?: ""
        }
    }

    private val approvedNetdiskCredentials: Map<String, String> =
        NetdiskCookieSync.approvedCredentials(app, config, site)
    private val storage: SharedPreferences =
        app.getSharedPreferences("wvjs-source-${sha16(site.key)}", 0)
    private val main = Handler(Looper.getMainLooper())
    private val proxyKey = UUID.randomUUID().toString().replace("-", "")
    private val pending = ConcurrentHashMap<String, PendingSlot>()
    private val callIds = AtomicInteger(1)
    private var webView: WebView? = null
    @Volatile private var closed = false

    init {
        val sourceCode = loadSourceScript(site)
        if (sourceCode.trim().isEmpty()) {
            throw IOException("WebView JS 引擎未能读取脚本源码")
        }
        if (JsEngine.isQuickJsBytecode(sourceCode)) {
            throw IOException("QuickJS 字节码脚本无法在 WebView 引擎执行")
        }
        try {
            initWebView()
            val cfg = JSONObject()
            cfg.put("skey", site.key)
            cfg.put("stype", site.type)
            val ext = NetdiskCookieSync.approvedExt(app, config, site)
            cfg.put("ext", ext ?: "")
            cfg.put("proxyUrl", "${LocalProxy.address()}/proxy?do=js&site=$proxyKey")
            val callId = nextCallId()
            val future = registerFuture(callId)
            val js =
                "window.__mmHost.load(" +
                    JSONObject.quote(callId) + "," +
                    JSONObject.quote(sourceCode) + "," +
                    JSONObject.quote(cfg.toString()) + ");"
            evalOnMain(js)
            awaitFuture(callId, future, DEFAULT_TIMEOUT_MS)
            LocalProxy.webViewJsProxy = LocalProxy.ScriptResolver { params -> proxyFor(params)?.let { arr -> arrayOfNulls<Any>(arr.size).also { System.arraycopy(arr, 0, it, 0, arr.size) } } }
            ACTIVE[proxyKey] = this
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    @Throws(Exception::class)
    private fun loadSourceScript(s: Cms.Site): String {
        val ext = s.ext
        if (ext is JSONObject) {
            val embedded = Cms.optSafeString(ext, "_mm_entrySource", "")
            if (embedded.isNotEmpty()) return embedded
        }
        if (Cms.isHttp(s.api)) {
            return Cms.fetch(s.api, s.headers)
        }
        throw IOException("不支持的 WebView JS 地址")
    }

    @Throws(Exception::class)
    private fun initWebView() {
        val cryptoJs = readAssetCached(app, "js-host/crypto-js.js")
        val hostJs = readAssetCached(app, "js-host/webview-drpy-host.js")
        val ready = PendingSlot()
        main.post {
            try {
                val wv = WebView(app)
                val settings = wv.settings
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                if (Build.VERSION.SDK_INT >= 21) {
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                }
                wv.addJavascriptInterface(HostBridge(), "__mmBridge")
                wv.webViewClient = createWebViewClient(ready, cryptoJs, hostJs)
                webView = wv
                wv.loadDataWithBaseURL(
                    "https://localhost/",
                    "<!doctype html><html><head><meta charset=\"utf-8\"></head><body></body></html>",
                    "text/html",
                    "utf-8",
                    null,
                )
            } catch (error: Throwable) {
                ready.completeExceptionally(error)
            }
        }
        try {
            ready.get(10000L)
        } catch (e: Exception) {
            throw IOException("WebView JS 环境初始化失败：${e.message}", e)
        }
    }

    private fun createWebViewClient(
        ready: PendingSlot,
        cryptoJs: String,
        hostJs: String,
    ): WebViewClient {
        return if (Build.VERSION.SDK_INT >= 26) {
            Api26WebViewClient(ready, cryptoJs, hostJs)
        } else {
            BaseWebViewClient(ready, cryptoJs, hostJs)
        }
    }

    private open inner class BaseWebViewClient(
        private val ready: PendingSlot,
        private val cryptoJs: String,
        private val hostJs: String,
    ) : WebViewClient() {

        override fun shouldInterceptRequest(
            view: WebView?,
            request: WebResourceRequest?,
        ): WebResourceResponse? {
            val reqUrl = request?.url?.toString() ?: ""
            if (reqUrl.startsWith("https://localhost/__lib/")) {
                val name = reqUrl.substring("https://localhost/__lib/".length)
                val assetPath =
                    when (name) {
                        "cat-lib.mjs", "cat.js" -> "js-host/cat-lib.mjs"
                        "catvod.mjs" -> "js-host/catvod.mjs"
                        "cheerio-bridge.mjs" -> "js-host/cheerio-bridge.mjs"
                        "http-shim.mjs" -> "js-host/http-shim.mjs"
                        else -> null
                    }
                if (assetPath != null) {
                    try {
                        val input = app.assets.open(assetPath)
                        val hdrs = HashMap<String, String>()
                        hdrs["Access-Control-Allow-Origin"] = "*"
                        return WebResourceResponse("text/javascript", "utf-8", 200, "OK", hdrs, input)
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
                    ready.complete("ok")
                }
            } else {
                ready.completeExceptionally(IOException("WebView API 版本过低"))
            }
        }
    }

    private inner class Api26WebViewClient(
        ready: PendingSlot,
        cryptoJs: String,
        hostJs: String,
    ) : BaseWebViewClient(ready, cryptoJs, hostJs) {
        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?,
        ): Boolean {
            failAllPending("WebView JS 渲染进程已异常退出")
            close()
            return true
        }
    }

    private inner class HostBridge {
        private fun isBlockedLocalTarget(targetUrl: String): Boolean {
            return try {
                val h = URI(targetUrl).host
                if (h.isNullOrEmpty()) return true
                val lower = h.lowercase(Locale.ROOT)
                if (lower == "localhost" ||
                    lower.endsWith(".localhost") ||
                    lower == "0.0.0.0" ||
                    lower == "::1" ||
                    lower == "[::1]"
                ) {
                    return true
                }
                val addrs = InetAddress.getAllByName(h)
                for (addr in addrs) {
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
                if (url == null || !Cms.isHttp(url) || isBlockedLocalTarget(url)) {
                    return out.put("code", 0).put("content", "").toString()
                }
                val opt = if (optJson.isNullOrEmpty()) JSONObject() else JSONObject(optJson)
                val method = opt.optString("method", "GET").uppercase(Locale.ROOT)
                val bufferMode = opt.optInt("buffer", 0)
                val redirect = opt.optInt("redirect", 1)
                val timeoutMs = maxOf(2000, minOf(20000, opt.optInt("timeout", 15000)))
                val baseClient = if (redirect != 0) followClient() else noFollowClient()
                val client =
                    baseClient
                        .newBuilder()
                        .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        .build()
                val reqBuilder = Request.Builder().url(url)
                val hdrs = opt.optJSONObject("headers")
                var contentType: String? = null
                var hasUa = false
                if (hdrs != null) {
                    val keys = hdrs.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = hdrs.optString(k, "")
                        if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                        if (k.equals("Content-Type", ignoreCase = true)) contentType = v
                        if (v.isNotEmpty()) reqBuilder.header(k, v)
                    }
                }
                if (!hasUa) reqBuilder.header("User-Agent", Cms.MOBILE_USER_AGENT)
                when (method) {
                    "POST", "PUT", "PATCH" -> {
                        val rawData = if (opt.has("data")) opt.opt("data") else opt.opt("body")
                        val bodyStr = rawData?.toString() ?: ""
                        val postType = opt.optString("postType", "")
                        val mediaType =
                            (contentType
                                ?: if ("form".equals(postType, ignoreCase = true)) {
                                    "application/x-www-form-urlencoded; charset=utf-8"
                                } else {
                                    "application/json; charset=utf-8"
                                })
                                .toMediaTypeOrNull()
                        reqBuilder.method(method, bodyStr.toRequestBody(mediaType))
                    }
                    "HEAD" -> reqBuilder.head()
                    else -> reqBuilder.get()
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (isBlockedLocalTarget(resp.request.url.toString())) {
                        return out.put("code", 0).put("content", "").toString()
                    }
                    out.put("code", resp.code)
                    val respHeaders = JSONObject()
                    for (name in resp.headers.names()) {
                        respHeaders.put(name.lowercase(Locale.ROOT), resp.header(name))
                    }
                    out.put("headers", respHeaders)
                    val body = resp.body
                    val raw = if (body == null) ByteArray(0) else readBounded(body.byteStream())
                    when (bufferMode) {
                        2 -> out.put("content", Base64.encodeToString(raw, Base64.NO_WRAP))
                        1 -> {
                            if (raw.size > 1024 * 1024) {
                                throw java.io.IOException("Binary array response exceeds 1 MiB limit; use buffer=2")
                            }
                            val arr = JSONArray()
                            for (b in raw) arr.put(b.toInt() and 0xFF)
                            out.put("content", arr)
                        }
                        else -> out.put("content", String(raw, StandardCharsets.UTF_8))
                    }
                }
            } catch (error: Exception) {
                try {
                    out.put("code", 0).put("content", "").put("error", error.message)
                } catch (_: Exception) {
                }
            }
            return out.toString()
        }

        @JavascriptInterface
        fun localGet(key: String?): String {
            return NetdiskCookieSync.readScriptCredential(
                approvedNetdiskCredentials,
                key ?: "",
                ':',
                storage.getString(key, "") ?: "",
            )
        }

        private fun isReservedKey(key: String): Boolean =
            NetdiskCookieSync.readScriptCredential(approvedNetdiskCredentials, key, ':', "\u0000") != "\u0000"

        @JavascriptInterface
        fun localSet(key: String?, value: String?) {
            val k = key ?: return
            val v = value ?: ""
            if (k.isEmpty() || k.length > 256 || v.length > 65536 || isReservedKey(k)) return
            storage.edit().putString(k, v).apply()
        }

        @JavascriptInterface
        fun localDelete(key: String?) {
            val k = key ?: return
            if (k.isEmpty() || k.length > 256 || isReservedKey(k)) return
            storage.edit().remove(k).apply()
        }

        @JavascriptInterface
        fun resolve(callId: String, result: String?) {
            pending.remove(callId)?.complete(result ?: "")
        }

        @JavascriptInterface
        fun reject(callId: String, message: String?) {
            pending.remove(callId)?.completeExceptionally(
                IOException(message ?: "WebView JS 执行异常"),
            )
        }
    }

    private fun nextCallId(): String = "c${callIds.getAndIncrement()}"

    private fun registerFuture(callId: String): PendingSlot {
        val future = PendingSlot()
        pending[callId] = future
        return future
    }

    @Throws(IOException::class)
    private fun evalOnMain(js: String) {
        if (closed) throw IOException("WebView JS 引擎已关闭")
        main.post {
            val wv = webView
            if (!closed && wv != null) {
                wv.evaluateJavascript(js, null)
            }
        }
    }

    @Throws(Exception::class)
    private fun awaitFuture(callId: String, future: PendingSlot, timeoutMs: Long): String {
        return try {
            future.get(timeoutMs)
        } catch (e: Exception) {
            pending.remove(callId)
            val cause = e.cause
            if (cause is Exception) throw cause
            if (e is IOException) throw e
            throw IOException("WebView JS 调用超时或失败：${e.message}", e)
        }
    }

    @Synchronized
    @Throws(Exception::class)
    private fun invoke(method: String, vararg args: Any?): String {
        if (closed) throw IOException("WebView JS 引擎已关闭")
        val arr = JSONArray()
        for (arg in args) arr.put(arg ?: JSONObject.NULL)
        val callId = nextCallId()
        val future = registerFuture(callId)
        val js =
            "window.__mmHost.call(" +
                JSONObject.quote(callId) + "," +
                JSONObject.quote(method) + "," +
                JSONObject.quote(arr.toString()) + ");"
        evalOnMain(js)
        return awaitFuture(callId, future, DEFAULT_TIMEOUT_MS)
    }

    private fun failAllPending(reason: String) {
        val error = IOException(reason)
        for ((_, slot) in pending.entries) {
            slot.completeExceptionally(error)
        }
        pending.clear()
    }

    @Throws(Exception::class)
    override fun home(): String = invoke("home", true)

    @Throws(Exception::class)
    override fun homeVideos(): String = invoke("homeVod")

    @Throws(Exception::class)
    override fun category(categoryId: String?, page: Int): String = category(categoryId, page, null)

    @Throws(Exception::class)
    override fun category(
        categoryId: String?,
        page: Int,
        filters: Map<String, String>?,
    ): String {
        val ext = if (filters == null) JSONObject() else JSONObject(filters)
        return invoke(
            "category",
            categoryId ?: "",
            page.toString(),
            !filters.isNullOrEmpty(),
            ext,
        )
    }

    @Throws(Exception::class)
    override fun detail(videoId: String?): String = invoke("detail", videoId ?: "")

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String =
        invoke("search", keyword ?: "", false, page.toString())

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        invoke("play", flag ?: "", id ?: "", JSONArray())

    @Throws(Exception::class)
    override fun action(action: String?): String = invoke("action", action ?: "")

    @Throws(Exception::class)
    fun proxy(params: Map<String, String>): Array<Any> {
        val map = JSONObject(params)
        val raw = invoke("proxy", map)
        val arr = JSONArray(raw)
        val code = arr.optInt(0, 200)
        val mime = arr.optString(1, "application/octet-stream")
        val body = arr.opt(2)
        val headers = LinkedHashMap<String, String>()
        val hdrs = arr.optJSONObject(3)
        if (hdrs != null) {
            val keys = hdrs.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headers[k] = hdrs.optString(k, "")
            }
        }
        val payload: ByteArray =
            if (body is String && arr.optInt(4, 0) == 1) {
                Base64.decode(body, Base64.DEFAULT)
            } else {
                body?.toString()?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
            }
        return arrayOf(code, mime, payload, headers)
    }

    override fun requiresExternalRuntime(): Boolean = false

    override fun isClosed(): Boolean = closed

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        ACTIVE.remove(proxyKey)
        failAllPending("WebView JS 引擎已关闭")
        main.post {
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
        private const val DEFAULT_TIMEOUT_MS = 25000L
        private const val MAX_RESPONSE_BYTES = 12 * 1024 * 1024
        private val ACTIVE = ConcurrentHashMap<String, WebViewJsEngine>()
        @Volatile private var cachedFollowClient: OkHttpClient? = null
        @Volatile private var cachedNoFollowClient: OkHttpClient? = null
        private val ASSET_CACHE = ConcurrentHashMap<String, String>()

        private fun followClient(): OkHttpClient {
            cachedFollowClient?.let { return it }
            return synchronized(this) {
                cachedFollowClient ?: MoviePlayer.mediaHttpClient()
                    .newBuilder()
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .build()
                    .also { cachedFollowClient = it }
            }
        }

        private fun noFollowClient(): OkHttpClient {
            cachedNoFollowClient?.let { return it }
            return synchronized(this) {
                cachedNoFollowClient ?: MoviePlayer.mediaHttpClient()
                    .newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build()
                    .also { cachedNoFollowClient = it }
            }
        }

        @Throws(IOException::class)
        private fun readAssetCached(app: Application, path: String): String {
            ASSET_CACHE[path]?.let { return it }
            val loaded =
                app.assets.open(path).use { input ->
                    val out = ByteArrayOutputStream(8192)
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                    }
                    String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            ASSET_CACHE.putIfAbsent(path, loaded)
            return loaded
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
            return lower.contains("syntaxerror") ||
                lower.contains("referenceerror") ||
                lower.contains("typeerror") ||
                lower.contains("promise") ||
                lower.contains("settimeout") ||
                lower.contains("domparser") ||
                lower.contains("window") ||
                lower.contains("document") ||
                lower.contains("unexpected") ||
                lower.contains("quickjs") ||
                lower.contains("not a function") ||
                lower.contains("not defined") ||
                lower.contains("async") ||
                lower.contains("es module")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun proxyFor(params: Map<String, String>): Array<Any>? {
            val key = params["site"] ?: return null
            val engine = ACTIVE[key]
            if (engine == null || engine.closed) return null
            return engine.proxy(params)
        }

        @Throws(IOException::class)
        private fun readBounded(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream(8192)
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > MAX_RESPONSE_BYTES) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun sha16(input: String?): String {
            return try {
                val md = MessageDigest.getInstance("SHA-256")
                val digest = md.digest(input.toString().toByteArray(StandardCharsets.UTF_8))
                val sb = StringBuilder()
                for (i in 0 until 8) {
                    sb.append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
                }
                sb.toString()
            } catch (_: Exception) {
                Integer.toHexString(input.toString().hashCode())
            }
        }
    }
}
