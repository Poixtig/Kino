// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Application
import android.net.Uri
import com.poixtig.kino.media.KinoHttpRouter
import com.poixtig.kino.media.KinoProxyScheduler
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.UnsupportedEncodingException
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.regex.Pattern
import kotlin.math.min

/** Independent loopback-only implementation of the observed CSP HTTP response ABI. */
class LocalProxy internal constructor(
    application: Application,
    source: Cms.Config?,
    private val scripts: ScriptResolver,
    private val sources: SourceResolver
) : Closeable {

    @JvmField val app: Application = application
    @JvmField @Volatile var config: Cms.Config? = source
    @JvmField val server: ServerSocket
    @JvmField val token: String = UUID.randomUUID().toString().replace("-", "")
    @JvmField val scheduler: KinoProxyScheduler = KinoProxyScheduler()
    internal val activeRequests: MutableMap<Socket, RequestScope> = ConcurrentHashMap()

    fun interface ScriptResolver {
        @Throws(Exception::class)
        fun resolve(params: Map<String, String>): Array<Any?>?
    }

    fun interface SourceResolver {
        @Throws(Exception::class)
        fun resolve(app: Application, config: Cms.Config?, params: Map<String, String>): Array<Any?>?
    }

    fun interface DanmakuConsumer {
        fun accept(path: String)
    }

    fun interface RouteHandler {
        @Throws(IOException::class)
        fun handle(
            path: String,
            method: String,
            queryParams: Map<String, String>,
            headers: Map<String, String>,
            out: OutputStream
        ): Boolean
    }

    @JvmField @Volatile var danmakuConsumer: DanmakuConsumer? = DanmakuConsumer { CspEngine.onPluginDanmaku(it) }
    @JvmField @Volatile var closed: Boolean = false

    constructor(application: Application, source: Cms.Config?) : this(
        application,
        source,
        ScriptResolver { resolveDefaultScript(it) },
        SourceResolver { app, cfg, params -> CspEngine.proxy(app, cfg, params) }
    )

    internal constructor(application: Application, source: Cms.Config?, scripts: ScriptResolver) : this(
        application,
        source,
        scripts,
        SourceResolver { app, cfg, params -> CspEngine.proxy(app, cfg, params) }
    )

    init {
        ProxyAddress.ensureLoopbackDirectProxySelector()
        server = bind()
        ProxyAddress.port = server.localPort
        ProxyAddress.token = token
        try {
            Class.forName("com.github.catvod.Proxy")
                .getMethod("set", Int::class.javaPrimitiveType)
                .invoke(null, ProxyAddress.port)
        } catch (_: Throwable) {
        }
        val accept = Thread({
            var consecutiveAcceptErrors = 0
            while (!closed) {
                try {
                    val socket = server.accept()
                    try {
                        socket.tcpNoDelay = true
                        socket.sendBufferSize = scheduler.recommendedSendBufferBytes()
                    } catch (_: Throwable) {
                    }
                    consecutiveAcceptErrors = 0
                    val scope = RequestScope()
                    activeRequests[socket] = scope
                    val accepted = !closed && scheduler.tryDispatch {
                        try {
                            scope.call {
                                serve(socket)
                                null
                            }
                        } catch (_: Exception) {
                        } finally {
                            scope.cancel()
                            activeRequests.remove(socket)
                            try {
                                socket.close()
                            } catch (_: IOException) {
                            }
                        }
                    }
                    if (!accepted) {
                        activeRequests.remove(socket)
                        scope.cancel()
                        socket.close()
                    }
                } catch (e: IOException) {
                    if (closed || server.isClosed) {
                        if (!closed) close()
                        break
                    }
                    consecutiveAcceptErrors++
                    AppLog.w("LocalProxy", "transient accept error #$consecutiveAcceptErrors", e)
                    if (consecutiveAcceptErrors >= 16) {
                        close()
                        break
                    }
                    try {
                        Thread.sleep(KinoProxyScheduler.computeAcceptRetryDelayMs(consecutiveAcceptErrors))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            }
        }, "movie-loopback-proxy")
        accept.isDaemon = true
        accept.start()
    }

    internal class BodyPayload(
        @JvmField val stream: InputStream,
        @JvmField val fixedBytes: ByteArray?
    )

    internal fun serve(socket: Socket) {
        try {
            socket.use { connection ->
                if (connection.inetAddress == null || !connection.inetAddress.isLoopbackAddress) return
                try {
                    connection.tcpNoDelay = true
                } catch (_: SocketException) {
                }
                connection.soTimeout = 30000
                val input = BufferedInputStream(connection.getInputStream(), 8192)
                val out = BufferedOutputStream(connection.getOutputStream(), 64 * 1024)
                var firstRequest = true
                var emptyLeadingLines = 0
                while (!closed) {
                    if (!firstRequest) {
                        connection.soTimeout = 5000
                    }
                    val requestLine = lineOrNull(input, 8192) ?: break
                    if (requestLine.isEmpty()) {
                        if (++emptyLeadingLines > 2) break
                        continue
                    }
                    emptyLeadingLines = 0
                    if (!firstRequest) {
                        connection.soTimeout = 30000
                    }
                    firstRequest = false
                    if (!serveSingleRequest(requestLine, input, out)) {
                        break
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    @Throws(IOException::class)
    private fun serveLocalContentUri(
        path: String,
        method: String,
        headers: Map<String, String>,
        out: OutputStream
    ): Boolean = KinoLocalFileEndpoints.serveLocalContentUri(
        this, LOCAL_CONTENT_URIS, path, method, headers, out
    )

    @Throws(IOException::class)
    private fun serveLocalTvFile(
        path: String,
        method: String,
        headers: Map<String, String>,
        requestToken: String?,
        out: OutputStream
    ): Boolean = KinoLocalFileEndpoints.serveLocalTvFile(
        app, token, path, method, headers, requestToken, out
    )

    @Throws(Exception::class)
    private fun serveSingleRequest(
        requestLine: String,
        input: InputStream,
        out: OutputStream
    ): Boolean {
        val request = requestLine.split(' ')
        if (request.size < 2) return false
        val method = request[0]
        val rawTarget = request[1]
        val protocol = if (request.size >= 3) request[2] else "HTTP/1.1"
        val qAt = rawTarget.indexOf('?')
        val path = if (qAt >= 0) rawTarget.substring(0, qAt) else rawTarget
        val query = if (qAt >= 0) rawTarget.substring(qAt + 1) else null
        val isActionRoute = "/action" == path && (method == "GET" || method == "POST")
        val isProxyRoute = "/proxy" == path && (method == "GET" || method == "HEAD")
        val isHlsRoute = ("/hls" == path || "/seg" == path || "/s.ts" == path) && (method == "GET" || method == "HEAD")
        val isDiskCacheRoute = path.startsWith("/kcache/") && (method == "GET" || method == "HEAD")
        val isLocalContentRoute = path.startsWith("/local-content/") && (method == "GET" || method == "HEAD")
        val isLocalTvFileRoute = path.startsWith("/file/") && (method == "GET" || method == "HEAD")
        val isIsoRoute = path.startsWith("/iso/") && (method == "GET" || method == "HEAD")
        if (!isProxyRoute && !isActionRoute && !isHlsRoute && !isDiskCacheRoute &&
            !isLocalContentRoute && !isLocalTvFileRoute && !isIsoRoute
        ) {
            AppLog.w("LocalProxy", "404 route method=$method path=$path", null)
            simple(out, 404, "Not found")
            return false
        }
        val headers = LinkedHashMap<String, String>()
        var params: MutableMap<String, String> = TreeMap(String.CASE_INSENSITIVE_ORDER)
        val queryParams = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        var duplicateQuery = false
        var size = 0
        while (true) {
            val h = lineOrNull(input, 8192) ?: return false
            size += h.length
            if (size > 32768) throw IOException("Headers too large")
            if (h.isEmpty()) break
            val at = h.indexOf(':')
            if (at > 0) {
                val rawKey = h.substring(0, at).trim()
                val lowerKey = rawKey.lowercase(Locale.ROOT)
                val value = h.substring(at + 1).trim()
                headers[lowerKey] = value
                params[rawKey] = value
            }
        }
        var postBody: ByteArray? = null
        if ("POST" == method) {
            var contentLen = 0
            val rawLen = headers["content-length"]
            if (!rawLen.isNullOrEmpty()) {
                try {
                    contentLen = rawLen.trim().toInt()
                } catch (_: NumberFormatException) {
                    simple(out, 400, "Invalid Content-Length")
                    return false
                }
            }
            if (contentLen < 0 || contentLen > 16384) {
                simple(out, 400, "Payload too large")
                return false
            }
            val buf = ByteArray(contentLen)
            var off = 0
            while (off < contentLen) {
                val r = input.read(buf, off, contentLen - off)
                if (r < 0) break
                off += r
            }
            postBody = if (off < contentLen) Arrays.copyOf(buf, off) else buf
        }
        val chunkedClient = "1" == headers.remove("x-movie-chunked-client")
        params.remove("x-movie-chunked-client")
        val connHeader = headers["connection"]
        val clientWantsClose = "close".equals(connHeader, ignoreCase = true) ||
            ("HTTP/1.0".equals(protocol, ignoreCase = true) && !"keep-alive".equals(connHeader, ignoreCase = true))

        if (query != null) {
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val p = pair.split('=', limit = 2)
                try {
                    val key = URLDecoder.decode(p[0], "UTF-8")
                    val value = if (p.size == 2) URLDecoder.decode(p[1], "UTF-8") else ""
                    if (queryParams.containsKey(key) && SCRIPT_RESERVED_KEYS.contains(key.lowercase(Locale.ROOT))) {
                        duplicateQuery = true
                    }
                    queryParams[key] = value
                    params[key] = value
                } catch (_: Exception) {
                    params[p[0]] = if (p.size == 2) p[1] else ""
                }
            }
        }
        if (isActionRoute && postBody != null && postBody.isNotEmpty()) {
            val bodyText = String(postBody, StandardCharsets.UTF_8).trim()
            if (bodyText.startsWith("{")) {
                try {
                    val bodyJson = JSONObject(bodyText)
                    val keys = bodyJson.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (!bodyJson.isNull(k)) params[k] = bodyJson.opt(k).toString()
                    }
                } catch (_: Exception) {
                }
            } else {
                for (pair in bodyText.split('&')) {
                    if (pair.isEmpty()) continue
                    val p = pair.split('=', limit = 2)
                    try {
                        val key = URLDecoder.decode(p[0], "UTF-8")
                        val value = if (p.size == 2) URLDecoder.decode(p[1], "UTF-8") else ""
                        params[key] = value
                    } catch (_: Exception) {
                    }
                }
            }
        }
        var requestToken = params.remove("_kino_token") ?: params.remove("_mm_token")
        val isJs = "js".equals(params["do"], ignoreCase = true) || "py".equals(params["do"], ignoreCase = true)
        if (isJs) {
            val route = queryParams["do"]
            val key = queryParams[if ("py".equals(route, ignoreCase = true)) "siteKey" else "site"]
            if (duplicateQuery ||
                !("js".equals(route, ignoreCase = true) || "py".equals(route, ignoreCase = true)) ||
                key == null ||
                !SCRIPT_KEY_PATTERN.matcher(key).matches()
            ) {
                simple(out, 400, "Invalid script route")
                return false
            }
            requestToken = queryParams["_kino_token"] ?: queryParams["_mm_token"]
        }
        if (isLocalTvFileRoute) {
            return serveLocalTvFile(path, method, headers, requestToken, out)
        }
        val requireToken = isJs || isHlsRoute || isDiskCacheRoute || isLocalContentRoute || isIsoRoute
        if (!ProxyAddress.isAllowedRequest(
                headers["host"],
                headers["origin"],
                headers["sec-fetch-site"],
                requestToken,
                token,
                requireToken
            )
        ) {
            AppLog.w("LocalProxy", "403 rejected method=$method path=$path", null)
            simple(out, 403, "Forbidden")
            return false
        }
        if (isLocalContentRoute) {
            return serveLocalContentUri(path, method, headers, out)
        }
        if (isHlsRoute) {
            val handler = hlsRouteHandler
            return KinoHttpRouter.dispatch(
                "HLS proxy",
                handler?.let { h ->
                    object : KinoHttpRouter.RouteDelegate {
                        override fun handle(
                            path: String,
                            method: String,
                            queryParams: Map<String, String>,
                            headers: Map<String, String>,
                            out: OutputStream,
                        ): Boolean = h.handle(path, method, queryParams, headers, out)
                    }
                },
                path, method, queryParams, headers, out
            )
        }
        if (isDiskCacheRoute) {
            val handler = diskCacheRouteHandler
            return KinoHttpRouter.dispatch(
                "Disk cache",
                handler?.let { h ->
                    object : KinoHttpRouter.RouteDelegate {
                        override fun handle(
                            path: String,
                            method: String,
                            queryParams: Map<String, String>,
                            headers: Map<String, String>,
                            out: OutputStream,
                        ): Boolean = h.handle(path, method, queryParams, headers, out)
                    }
                },
                path, method, queryParams, headers, out
            )
        }
        if (isIsoRoute) {
            val handler = isoRouteHandler
            return KinoHttpRouter.dispatch(
                "ISO proxy",
                handler?.let { h ->
                    object : KinoHttpRouter.RouteDelegate {
                        override fun handle(
                            path: String,
                            method: String,
                            queryParams: Map<String, String>,
                            headers: Map<String, String>,
                            out: OutputStream,
                        ): Boolean = h.handle(path, method, queryParams, headers, out)
                    }
                },
                path, method, queryParams, headers, out
            )
        }
        if (isActionRoute ||
            (("danmaku".equals(params["do"], ignoreCase = true) || "danmu".equals(params["do"], ignoreCase = true)) &&
                requestToken.isNullOrEmpty() &&
                (params["path"] != null || params["danmaku"] != null))
        ) {
            val actionDo = params["do"]
            val actionType = params["type"]
            var mediaPath = params["path"]
            if (mediaPath.isNullOrBlank()) mediaPath = params["url"]
            if (mediaPath.isNullOrBlank()) mediaPath = params["danmaku"]
            val isDanmakuPush = "danmaku".equals(actionDo, ignoreCase = true) ||
                "danmu".equals(actionDo, ignoreCase = true) ||
                ("refresh".equals(actionDo, ignoreCase = true) &&
                    ("danmaku".equals(actionType, ignoreCase = true) || "danmu".equals(actionType, ignoreCase = true))) ||
                (actionDo == null &&
                    ("danmaku".equals(actionType, ignoreCase = true) || "danmu".equals(actionType, ignoreCase = true)))
            if (isDanmakuPush && !mediaPath.isNullOrBlank()) {
                danmakuConsumer?.accept(mediaPath.trim())
                simple(out, 200, "ok")
                return false
            }
            if ("refresh".equals(actionDo, ignoreCase = true) &&
                "subtitle".equals(actionType, ignoreCase = true) &&
                !mediaPath.isNullOrBlank()
            ) {
                CspEngine.onPluginSubtitle(mediaPath.trim())
                simple(out, 200, "ok")
                return false
            }
            if (isActionRoute) {
                simple(out, 404, "Not found")
                return false
            }
        }
        if ("ck".equals(params["do"], ignoreCase = true)) {
            simple(out, 200, "ok")
            return false
        }
        val upstreamOrigin = headers.remove("x-movie-origin")
        params.remove("x-movie-origin")
        if (!upstreamOrigin.isNullOrEmpty()) {
            headers["origin"] = upstreamOrigin
            params["Origin"] = upstreamOrigin
        }
        val upstreamHost = headers.remove("x-movie-host")
        params.remove("x-movie-host")
        if (!upstreamHost.isNullOrEmpty()) {
            headers["host"] = upstreamHost
            params["Host"] = upstreamHost
        }
        headers["range"]?.let { headers["Range"] = it }
        headers["user-agent"]?.let { headers["User-Agent"] = it }
        headers["cookie"]?.let { headers["Cookie"] = it }
        headers["referer"]?.let { headers["Referer"] = it }
        params["request-headers"] = JSONObject(headers as Map<*, *>).toString()
        if (isJs) {
            val scriptParams = LinkedHashMap<String, String>(params)
            for ((hk, hv) in headers) {
                val key = hk.lowercase(Locale.ROOT)
                if (!SCRIPT_RESERVED_KEYS.contains(key)) scriptParams[key] = hv
            }
            val routeDo = queryParams["do"]?.lowercase(Locale.ROOT).orEmpty()
            scriptParams["do"] = routeDo
            val routeKey = if ("py" == routeDo) "siteKey" else "site"
            queryParams[routeKey]?.let { scriptParams[routeKey] = it }
            params = scriptParams
        }
        val doKey = params["do"]
        val isDanmuRoute = doKey != null && doKey.lowercase(Locale.ROOT).contains("danm")
        var resolveParams: Map<String, String> = params
        if (isDanmuRoute && !isJs) {
            val cleanDanmuParams = HashMap<String, String>()
            cleanDanmuParams["remote-addr"] = "127.0.0.1"
            cleanDanmuParams["http-client-ip"] = "127.0.0.1"
            headers["user-agent"]?.let { cleanDanmuParams["user-agent"] = it }
            for ((qk, qv) in queryParams) {
                if ("_kino_token".equals(qk, ignoreCase = true) || "_mm_token".equals(qk, ignoreCase = true)) continue
                cleanDanmuParams[qk] = qv
            }
            resolveParams = cleanDanmuParams
        }
        val response = try {
            if (isJs) scripts.resolve(params) else sources.resolve(app, config, resolveParams)
        } catch (e: Throwable) {
            AppLog.w("LocalProxy", "source proxy failed", e)
            simple(out, 502, "Source proxy failed")
            return false
        }
        if (response == null || response.size < 3 || response[0] !is Number) {
            simple(out, 502, "Invalid source response")
            return false
        }
        var code = (response[0] as Number).toInt()
        if (code < 100 || code > 599) code = 502
        val mime = response[1].toString()
        val bodyPayload = extractBody(response[2])
        var fixedBytes = bodyPayload.fixedBytes
        var body = bodyPayload.stream

        var contentLength = if (fixedBytes != null) fixedBytes.size.toLong() else -1L
        var contentRange: String? = null
        var hasAcceptRanges = false
        val extraHeaders = LinkedHashMap<String, String>()
        if (response.size > 3 && response[3] is Map<*, *>) {
            val respHeaders = response[3] as Map<*, *>
            val scriptHopHeaders = HashSet(BASE_SCRIPT_HOP_HEADERS)
            if (isJs) {
                for ((rk, rv) in respHeaders) {
                    if (rk.toString().equals("Connection", ignoreCase = true)) {
                        for (name in rv.toString().split(',')) {
                            scriptHopHeaders.add(name.trim().lowercase(Locale.ROOT))
                        }
                    }
                }
            }
            for ((rk, rv) in respHeaders) {
                val k = rk.toString()
                val v = rv.toString()
                if (!safe(k) || !safe(v)) continue
                val lowerK = k.lowercase(Locale.ROOT)
                if (isJs && (scriptHopHeaders.contains(lowerK) || lowerK.startsWith("access-control-"))) {
                    continue
                }
                when {
                    k.equals("Content-Length", ignoreCase = true) -> {
                        if (isJs) {
                            if (method == "HEAD") {
                                try {
                                    val declared = v.trim().toLong()
                                    if (declared < 0 || declared > 9007199254740991L) {
                                        throw NumberFormatException()
                                    }
                                    contentLength = declared
                                } catch (_: NumberFormatException) {
                                    closeQuietly(body)
                                    simple(out, 502, "Invalid script HEAD length")
                                    return false
                                }
                            }
                            continue
                        }
                        try {
                            val parsed = v.trim().toLong()
                            if (parsed >= 0) contentLength = parsed
                        } catch (_: NumberFormatException) {
                        }
                    }
                    k.equals("Content-Range", ignoreCase = true) -> {
                        contentRange = v.trim()
                        extraHeaders["Content-Range"] = contentRange
                    }
                    k.equals("Accept-Ranges", ignoreCase = true) -> {
                        hasAcceptRanges = true
                        extraHeaders["Accept-Ranges"] = v.trim()
                    }
                    !k.equals("Transfer-Encoding", ignoreCase = true) &&
                        !k.equals("Connection", ignoreCase = true) &&
                        !k.equals("Content-Type", ignoreCase = true) -> {
                        extraHeaders[k] = v
                    }
                }
            }
        }
        val cr = parseContentRange(contentRange)
        if (isJs && code == 206 && (cr == null ||
                fixedBytes == null ||
                contentRange == null ||
                !SCRIPT_CONTENT_RANGE_PATTERN.matcher(contentRange).matches() ||
                (!contentRange.endsWith("/*") && (cr[2] <= 0 || cr[1] >= cr[2])) ||
                (method != "HEAD" && cr[1] - cr[0] + 1 != fixedBytes.size.toLong()))
        ) {
            closeQuietly(body)
            simple(out, 502, "Invalid script byte range")
            return false
        }
        if (isJs && code == 206 && method == "HEAD" && cr != null) contentLength = cr[1] - cr[0] + 1
        if (isJs && code == 200) extraHeaders.remove("Content-Range")
        val clientReqEnd = parseClientRequestedEnd(headers["range"])
        var chainChunks = false
        if (cr != null) {
            if (contentLength < 0) {
                contentLength = (cr[1] - cr[0]) + 1L
            }
            if (!isJs && code == 206 && clientReqEnd >= cr[0] && cr[1] > clientReqEnd) {
                val clampedLen = (clientReqEnd - cr[0]) + 1L
                if (fixedBytes == null || fixedBytes.size >= clampedLen) {
                    cr[1] = clientReqEnd
                    contentRange = "bytes ${cr[0]}-${cr[1]}/${if (cr[2] > 0) cr[2].toString() else "*"}"
                    extraHeaders["Content-Range"] = contentRange
                    contentLength = clampedLen
                }
            }
            if (!chunkedClient && !isJs && code == 206 && cr[2] > 0) {
                val desiredEnd = if (clientReqEnd >= cr[0]) min(clientReqEnd, cr[2] - 1L) else cr[2] - 1L
                if (cr[1] < desiredEnd) {
                    chainChunks = true
                    extraHeaders["Content-Range"] = "bytes ${cr[0]}-$desiredEnd/${cr[2]}"
                    contentLength = (desiredEnd - cr[0]) + 1L
                }
            }
        }

        var prefetched: ByteArray? = null
        var prefetchedLen = 0
        if (fixedBytes == null &&
            (contentLength == 0L || isDanmuRoute) &&
            code == 200 &&
            method != "HEAD"
        ) {
            val probe = ByteArray(8192)
            val r = body.read(probe)
            if (r > 0) {
                prefetched = probe
                prefetchedLen = r
                if (contentLength == 0L) contentLength = -1L
            } else if (isDanmuRoute) {
                val fallbackBytes = tryDirectDanmuFallback(queryParams["url"])
                if (fallbackBytes != null && fallbackBytes.isNotEmpty()) {
                    closeQuietly(body)
                    body = ByteArrayInputStream(fallbackBytes)
                    fixedBytes = fallbackBytes
                    contentLength = fallbackBytes.size.toLong()
                }
            }
        }
        var keepAlive = !closed && !clientWantsClose && !chainChunks && scheduler.activeCount() < 28

        body.use { payload ->
            val head = StringBuilder("HTTP/1.1 ")
                .append(code)
                .append(' ')
                .append(reasonPhrase(code))
                .append("\r\nConnection: ")
                .append(if (keepAlive) "keep-alive" else "close")
                .append("\r\n")
            if (safe(mime)) head.append("Content-Type: ").append(mime).append("\r\n")
            if (!hasAcceptRanges && (!isJs || code == 206) && (code == 200 || code == 206)) {
                head.append("Accept-Ranges: bytes\r\n")
            }
            for ((ek, ev) in extraHeaders) {
                head.append(ek).append(": ").append(ev).append("\r\n")
            }
            val useChunked = contentLength < 0
            if (useChunked) {
                head.append("Transfer-Encoding: chunked\r\n\r\n")
            } else {
                head.append("Content-Length: ").append(contentLength).append("\r\n\r\n")
            }
            out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            if (method != "HEAD") {
                val buffer = ByteArray(64 * 1024)
                var n: Int
                if (useChunked) {
                    if (prefetched != null && prefetchedLen > 0) {
                        out.write((Integer.toHexString(prefetchedLen) + "\r\n").toByteArray(StandardCharsets.US_ASCII))
                        out.write(prefetched, 0, prefetchedLen)
                        out.write(CRLF)
                    }
                    while (payload.read(buffer).also { n = it } != -1) {
                        if (n == 0) continue
                        out.write((Integer.toHexString(n) + "\r\n").toByteArray(StandardCharsets.US_ASCII))
                        out.write(buffer, 0, n)
                        out.write(CRLF)
                    }
                    out.write(CHUNKED_EOF)
                } else {
                    var remaining = contentLength
                    var currentOffset = cr?.get(0) ?: 0L
                    if (prefetched != null && prefetchedLen > 0 && remaining > 0) {
                        val firstWrite = min(prefetchedLen.toLong(), remaining).toInt()
                        out.write(prefetched, 0, firstWrite)
                        remaining -= firstWrite
                        currentOffset += firstWrite
                    }
                    var n = 0
                    while (remaining > 0 &&
                        payload.read(buffer, 0, min(buffer.size.toLong(), remaining).toInt()).also { n = it } != -1
                    ) {
                        if (n == 0) continue
                        out.write(buffer, 0, n)
                        remaining -= n
                        currentOffset += n
                    }
                    while (chainChunks && remaining > 0 && !closed) {
                        val nextRange = "bytes=$currentOffset-${if (clientReqEnd >= currentOffset) clientReqEnd else ""}"
                        headers["range"] = nextRange
                        headers["Range"] = nextRange
                        params["Range"] = nextRange
                        params["request-headers"] = JSONObject(headers as Map<*, *>).toString()
                        val nextResp = if (isJs) scripts.resolve(params) else sources.resolve(app, config, params)
                        if (nextResp == null || nextResp.size < 3 || nextResp[0] !is Number) break
                        val nextCode = (nextResp[0] as Number).toInt()
                        if (nextCode != 206 && nextCode != 200) {
                            closeQuietly(nextResp[2])
                            break
                        }
                        var skipBytes = 0L
                        if (nextResp.size > 3) {
                            val nextCr = parseContentRange(extractHeaderIgnoreCase(nextResp[3], "Content-Range"))
                            if (nextCr != null) {
                                if (nextCr[0] > currentOffset || nextCr[1] < currentOffset) {
                                    closeQuietly(nextResp[2])
                                    break
                                }
                                skipBytes = currentOffset - nextCr[0]
                            }
                        }
                        val nextPayload = extractBody(nextResp[2])
                        var chunkRead = 0L
                        nextPayload.stream.use { nextStream ->
                            while (skipBytes > 0L) {
                                val skipped = nextStream.read(buffer, 0, min(buffer.size.toLong(), skipBytes).toInt())
                                if (skipped < 0) break
                                skipBytes -= skipped
                            }
                            if (skipBytes > 0L) return@use
                            while (remaining > 0 &&
                                nextStream.read(buffer, 0, min(buffer.size.toLong(), remaining).toInt()).also { n = it } != -1
                            ) {
                                if (n == 0) continue
                                out.write(buffer, 0, n)
                                remaining -= n
                                currentOffset += n
                                chunkRead += n
                            }
                        }
                        if (skipBytes > 0L || chunkRead <= 0L) break
                    }
                    if (remaining > 0L) keepAlive = false
                }
            }
            out.flush()
            return keepAlive
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            server.close()
        } catch (_: IOException) {
        }
        for ((socket, scope) in activeRequests.entries) {
            scope.cancel()
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
        activeRequests.clear()
        scheduler.close()
    }

    companion object {
        @JvmField @Volatile var nativePythonProxy: ScriptResolver? = null
        @JvmField @Volatile var webViewJsProxy: ScriptResolver? = null
        @JvmField @Volatile var hlsRouteHandler: RouteHandler? = null
        @JvmField @Volatile var diskCacheRouteHandler: RouteHandler? = null
        @JvmField @Volatile var isoRouteHandler: RouteHandler? = null

        private val LOCAL_CONTENT_URIS = ConcurrentHashMap<String, Uri>()
        private val LOCAL_CONTENT_ORDER = ConcurrentLinkedQueue<String>()
        private val SCRIPT_RESERVED_KEYS: Set<String> = Collections.unmodifiableSet(
            HashSet(listOf("do", "site", "sitekey", "_kino_token", "_mm_token"))
        )
        private val BASE_SCRIPT_HOP_HEADERS: Set<String> = Collections.unmodifiableSet(
            HashSet(
                listOf(
                    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
                    "te", "trailer", "transfer-encoding", "upgrade", "set-cookie", "set-cookie2"
                )
            )
        )
        private val SCRIPT_KEY_PATTERN = Pattern.compile("[a-f0-9]{32}")
        private val SCRIPT_CONTENT_RANGE_PATTERN = Pattern.compile("bytes [0-9]+-[0-9]+/([0-9]+|\\*)")
        private val CRLF = byteArrayOf(13, 10)
        private val CHUNKED_EOF = "0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

        @JvmStatic
        fun loopbackHost(host: String?): Boolean = ProxyAddress.isLoopbackHost(host)

        @JvmStatic
        fun registerContentUri(uri: Uri?): String {
            if (uri == null || ProxyAddress.port <= 0 || ProxyAddress.token == null) return ""
            val id = UUID.randomUUID().toString().replace("-", "")
            LOCAL_CONTENT_URIS[id] = uri
            LOCAL_CONTENT_ORDER.offer(id)
            while (LOCAL_CONTENT_URIS.size > 32) {
                val oldest = LOCAL_CONTENT_ORDER.poll() ?: break
                LOCAL_CONTENT_URIS.remove(oldest)
            }
            return "http://127.0.0.1:${ProxyAddress.port}/local-content/$id?_kino_token=${ProxyAddress.token}"
        }

        @Throws(Exception::class)
        private fun resolveDefaultScript(params: Map<String, String>): Array<Any?>? {
            if ("py".equals(params["do"], ignoreCase = true) && nativePythonProxy != null) {
                val nativeRes = nativePythonProxy?.resolve(params)
                if (nativeRes != null) return nativeRes
            }
            webViewJsProxy?.let { wp ->
                val webRes = wp.resolve(params)
                if (webRes != null) return webRes
            }
            return JsEngine.proxyFor(params)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun bind(): ServerSocket {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 9978))
                return socket
            } catch (_: BindException) {
                socket.close()
                val fallback = ServerSocket()
                try {
                    fallback.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
                    return fallback
                } catch (failure: IOException) {
                    fallback.close()
                    throw failure
                }
            } catch (error: IOException) {
                socket.close()
                throw error
            }
        }

        @JvmStatic
        fun address(): String = ProxyAddress.base()

        /** Only the CSP host's reserved /proxy URLs are relocated, never arbitrary loopback services. */
        @JvmStatic
        fun rewrite(value: String?): String =
            ProxyAddress.rewrite(value, ProxyAddress.port, ProxyAddress.token) ?: (value ?: "")

        @JvmStatic
        @Throws(IOException::class)
        fun line(input: InputStream, limit: Int): String = lineOrNull(input, limit) ?: ""

        @Throws(IOException::class)
        private fun lineOrNull(input: InputStream, limit: Int): String? {
            val b = ByteArrayOutputStream()
            var c: Int
            while (input.read().also { c = it } != -1) {
                if (c == '\n'.code) break
                if (c != '\r'.code) b.write(c)
                if (b.size() > limit) throw IOException("HTTP line too large")
            }
            if (c == -1 && b.size() == 0) return null
            return b.toString("UTF-8")
        }

        @JvmStatic
        @Throws(UnsupportedEncodingException::class)
        internal fun extractBody(raw: Any?): BodyPayload {
            if (raw is InputStream) return BodyPayload(raw, null)
            if (raw is ByteArray) return BodyPayload(ByteArrayInputStream(raw), raw)
            if (raw is ByteBuffer) {
                val buf = raw.slice()
                val b = ByteArray(buf.remaining())
                buf.get(b)
                return BodyPayload(ByteArrayInputStream(b), b)
            }
            val b = raw?.toString()?.toByteArray(StandardCharsets.UTF_8) ?: ByteArray(0)
            return BodyPayload(ByteArrayInputStream(b), b)
        }

        private fun extractHeaderIgnoreCase(headersObj: Any?, targetKey: String): String? =
            LocalProxyHttpSupport.extractHeaderIgnoreCase(headersObj, targetKey)

        @JvmStatic
        fun reasonPhrase(code: Int): String = LocalProxyHttpSupport.reasonPhrase(code)

        @JvmStatic
        fun parseContentRange(contentRange: String?): LongArray? =
            LocalProxyHttpSupport.parseContentRange(contentRange)

        private fun parseClientRequestedEnd(rangeHeader: String?): Long =
            LocalProxyHttpSupport.parseClientRequestedEnd(rangeHeader)

        /** Resolves loopback `/file/...` requests strictly inside whitelisted TV roots. */
        @JvmStatic
        fun resolveSandboxedTvFile(urlPath: String?, allowedTvRoots: List<File>?): File? =
            KinoLocalFileEndpoints.resolveSandboxedTvFile(urlPath, allowedTvRoots)

        private fun closeQuietly(maybeCloseable: Any?) {
            if (maybeCloseable is Closeable) {
                try {
                    maybeCloseable.close()
                } catch (_: Throwable) {
                }
            }
        }

        @JvmStatic
        fun encodeDanmakuUrl(raw: String?): String = LocalProxyHttpSupport.encodeDanmakuUrl(raw)

        @JvmStatic
        @Throws(IOException::class)
        fun decodeDanmakuResponseStream(rawStream: InputStream?, encoding: String?): String =
            LocalProxyHttpSupport.decodeDanmakuResponseStream(rawStream, encoding)

        private fun tryDirectDanmuFallback(rawUrl: String?): ByteArray? =
            LocalProxyHttpSupport.tryDirectDanmuFallback(rawUrl)

        @JvmStatic
        fun safe(s: String?): Boolean = LocalProxyHttpSupport.safe(s)

        @JvmStatic
        @Throws(IOException::class)
        fun simple(o: OutputStream, status: Int, message: String) {
            LocalProxyHttpSupport.simple(o, status, message)
        }
    }
}
