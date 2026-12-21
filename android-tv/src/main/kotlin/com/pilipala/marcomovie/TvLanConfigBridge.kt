// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Application
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Time-bounded LAN gateway for Android TV spider web configuration pages (such as cookie/QR helper
 * pages returned on `http://127.0.0.1:9978/proxy?do=...`). Keeps [LocalProxy] strictly bound to
 * `127.0.0.1`, accepts only private/site-local LAN clients while armed, and allows only non-media
 * spider `/proxy` configuration routes.
 */
internal object TvLanConfigBridge {
    const val DEFAULT_ARM_MS: Long = 15L * 60L * 1000L
    private const val MAX_BODY_BYTES = 32 * 1024
    private val BLOCKED_DO_VALUES: Set<String> = hashSetOf(
        "js",
        "py",
        "hls",
        "seg",
        "kcache",
        "local-content",
        "action",
        "danmaku",
        "danmu",
        "refresh"
    )

    @Volatile
    private var activeApp: Application? = null

    @Volatile
    private var activeConfig: Cms.Config? = null

    @Volatile
    private var activeSources: LocalProxy.SourceResolver? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundHost = ""

    @Volatile
    private var boundPort = 0

    @Volatile
    private var armedUntilNano = 0L

    @Volatile
    private var acceptThread: Thread? = null

    private var requestPool: com.poixtig.kino.core.KinoLanServerRuntime.Session? = null

    @JvmStatic
    @Synchronized
    fun arm(
        app: Application?,
        config: Cms.Config?,
        sources: LocalProxy.SourceResolver?,
        port: Int,
        durationMs: Long
    ): String {
        if (port <= 0) return ""
        val lanIp = findSiteLocalIpv4()
        return armOnHost(app, config, sources, lanIp, port, durationMs)
    }

    @JvmStatic
    @Synchronized
    fun armOnHost(
        app: Application?,
        config: Cms.Config?,
        sources: LocalProxy.SourceResolver?,
        hostIp: String?,
        port: Int,
        durationMs: Long
    ): String {
        if (hostIp.isNullOrBlank() || port < 0) return ""
        val cleanHost = hostIp.trim()
        val ttlMs = max(10_000L, if (durationMs > 0) durationMs else DEFAULT_ARM_MS)
        activeApp = app
        activeConfig = config
        activeSources = sources ?: LocalProxy.SourceResolver { a, c, p -> CspEngine.proxy(a, c, p) }
        armedUntilNano = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMs)

        val currentSocket = serverSocket
        if (currentSocket != null
            && !currentSocket.isClosed
            && cleanHost == boundHost
            && (port == boundPort || (port == 0 && boundPort > 0))
        ) {
            return cleanHost
        }
        closeSocketOnly()
        return try {
            val next = ServerSocket()
            next.reuseAddress = true
            next.bind(InetSocketAddress(InetAddress.getByName(cleanHost), port))
            serverSocket = next
            boundHost = cleanHost
            boundPort = next.localPort
            ensurePool()
            startAcceptLoop(next)
            cleanHost
        } catch (err: IOException) {
            AppLog.w(
                "TvLanConfigBridge",
                "Unable to bind LAN config listener on $cleanHost:$port",
                err
            )
            closeSocketOnly()
            ""
        }
    }

    @JvmStatic
    @Synchronized
    fun boundPortForTest(): Int = boundPort

    @JvmStatic
    fun armAndRewriteUrl(
        app: Application?,
        config: Cms.Config?,
        sources: LocalProxy.SourceResolver?,
        port: Int,
        rawUrl: String?
    ): String {
        if (!isLocalProxyConfigUrl(rawUrl)) return ""
        val lanIp = arm(app, config, sources, port, DEFAULT_ARM_MS)
        if (lanIp.isEmpty()) return ""
        val effectivePort = if (boundPort > 0) boundPort else port
        return rewriteToLanConfigUrl(rawUrl, lanIp, effectivePort) ?: ""
    }

    @JvmStatic
    @Synchronized
    fun disarm() {
        armedUntilNano = 0L
        activeApp = null
        activeConfig = null
        activeSources = null
        closeSocketOnly()
        requestPool?.close()
        requestPool = null
    }

    @Synchronized
    private fun ensurePool() {
        val current = requestPool
        if (current != null && !current.isClosed()) return
        requestPool =
            com.poixtig.kino.core.KinoLanServerRuntime.openSession("tv-lan-config", 6, 32)
    }

    private fun closeSocketOnly() {
        val existing = serverSocket
        serverSocket = null
        boundHost = ""
        boundPort = 0
        if (existing != null) {
            try {
                existing.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun startAcceptLoop(srv: ServerSocket) {
        val t = Thread({
            while (serverSocket === srv && !srv.isClosed) {
                try {
                    val client = srv.accept()
                    val pool = requestPool
                    if (pool == null || pool.isClosed()) {
                        closeQuietly(client)
                        continue
                    }
                    try {
                        pool.execute { handleClient(srv, client) }
                    } catch (_: RejectedExecutionException) {
                        closeQuietly(client)
                    }
                } catch (_: IOException) {
                    break
                }
            }
        }, "tv-lan-config-accept").apply { isDaemon = true }
        acceptThread = t
        t.start()
    }

    @JvmStatic
    fun isSiteLocalOrLoopback(addr: InetAddress?): Boolean =
        addr != null && (addr.isSiteLocalAddress || addr.isLoopbackAddress)

    @JvmStatic
    fun isArmedNow(): Boolean = System.nanoTime() <= armedUntilNano

    @JvmStatic
    fun isAllowedLanConfigRoute(path: String?, params: Map<String, String>?): Boolean {
        if ("/proxy" != path) return false
        if (params == null) return true
        val doParam = params["do"]
        if (doParam != null) {
            val lower = doParam.trim().lowercase(Locale.ROOT)
            if (BLOCKED_DO_VALUES.contains(lower)) return false
        }
        return true
    }

    private fun normalizePortPlaceholder(rawUrl: String?): String {
        if (rawUrl == null) return ""
        return rawUrl.trim().replace(":-1/", ":9978/").replace(":0/", ":9978/")
    }

    @JvmStatic
    fun isLocalProxyConfigUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val sanitized = ProxyAddress.sanitizePathAndQuery(normalizePortPlaceholder(rawUrl))
            val uri = URI(sanitized)
            if (!"http".equals(uri.scheme, ignoreCase = true)) return false
            if ("/proxy" != uri.path) return false
            val host = uri.host
            if (!isLocalOrPrivateHost(host)) return false
            val port = uri.port
            val activePort = ProxyAddress.port
            val validPort = port == activePort || port == -1 || port == 0 || (port in 9978..9999)
            if (!validPort) return false
            val q = uri.rawQuery
            if (!q.isNullOrEmpty()) {
                for (pair in q.split('&')) {
                    val eq = pair.indexOf('=')
                    val k = if (eq >= 0) pair.substring(0, eq) else pair
                    val v = if (eq >= 0) pair.substring(eq + 1) else ""
                    if ("do".equals(k, ignoreCase = true)) {
                        val doVal = URLDecoder.decode(v, "UTF-8").trim().lowercase(Locale.ROOT)
                        if (BLOCKED_DO_VALUES.contains(doVal)) return false
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun rewriteToLanConfigUrl(rawUrl: String?, lanIp: String?, proxyPort: Int): String? {
        if (lanIp.isNullOrBlank() || proxyPort <= 0) return null
        if (!isLocalProxyConfigUrl(rawUrl)) return null
        return try {
            val uri = URI(ProxyAddress.sanitizePathAndQuery(normalizePortPlaceholder(rawUrl)))
            val rawQuery = uri.rawQuery
            val cleanQuery = StringBuilder()
            if (!rawQuery.isNullOrEmpty()) {
                for (pair in rawQuery.split('&')) {
                    if (pair.isEmpty()) continue
                    val eq = pair.indexOf('=')
                    val key = if (eq >= 0) pair.substring(0, eq) else pair
                    if ("_mm_token".equals(key, ignoreCase = true)) continue
                    if (cleanQuery.isNotEmpty()) cleanQuery.append('&')
                    cleanQuery.append(pair)
                }
            }
            buildString {
                append("http://")
                append(lanIp.trim())
                append(':')
                append(proxyPort)
                append(uri.rawPath)
                if (cleanQuery.isNotEmpty()) append('?').append(cleanQuery)
                if (uri.rawFragment != null) append('#').append(uri.rawFragment)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isLocalOrPrivateHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        if (ProxyAddress.isLoopbackHost(host)) return true
        val bare = host.trim()
        if (bare.startsWith("10.") || bare.startsWith("192.168.")) return true
        if (bare.startsWith("172.")) {
            val parts = bare.split('.')
            if (parts.size == 4) {
                val second = parts[1].toIntOrNull() ?: return false
                return second in 16..31
            }
        }
        return false
    }

    @JvmStatic
    fun findSiteLocalIpv4(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            var preferredExact = ""
            var preferredPrefix = ""
            var fallback = ""
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val usable = try {
                    !iface.isLoopback && iface.isUp && !iface.isVirtual
                } catch (_: SocketException) {
                    false
                }
                if (!usable) continue
                val name = iface.name?.lowercase(Locale.ROOT) ?: ""
                if (name.startsWith("tun")
                    || name.startsWith("tap")
                    || name.startsWith("ppp")
                    || name.startsWith("dummy")
                    || name.startsWith("rmnet")
                    || name.startsWith("docker")
                    || name.startsWith("veth")
                    || name.startsWith("p2p")
                    || "lo" == name
                ) {
                    continue
                }
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress
                        if (host.isNullOrEmpty() || !isLocalOrPrivateHost(host)) continue
                        if ("wlan0" == name || "eth0" == name) {
                            if (preferredExact.isEmpty()) preferredExact = host
                        } else if (name.startsWith("wlan") || name.startsWith("eth")) {
                            if (preferredPrefix.isEmpty()) preferredPrefix = host
                        } else if (fallback.isEmpty()) {
                            fallback = host
                        }
                    }
                }
            }
            when {
                preferredExact.isNotEmpty() -> preferredExact
                preferredPrefix.isNotEmpty() -> preferredPrefix
                else -> fallback
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun handleClient(srv: ServerSocket, socket: Socket) {
        try {
            socket.use { conn ->
                if (serverSocket !== srv || !isArmedNow()) return
                if (!isSiteLocalOrLoopback(conn.inetAddress)) return
                conn.soTimeout = 20_000
                try {
                    conn.tcpNoDelay = true
                } catch (_: SocketException) {
                }
                val input = BufferedInputStream(conn.getInputStream(), 8192)
                val out = BufferedOutputStream(conn.getOutputStream(), 32 * 1024)

                val requestLine = readLineOrNull(input, 8192)
                if (requestLine.isNullOrEmpty()) return
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.ROOT)
                val rawTarget = parts[1]
                val qAt = rawTarget.indexOf('?')
                val path = if (qAt >= 0) rawTarget.substring(0, qAt) else rawTarget
                val query = if (qAt >= 0) rawTarget.substring(qAt + 1) else null

                val headers = LinkedHashMap<String, String>()
                val params = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
                var headerBytes = 0
                while (true) {
                    val line = readLineOrNull(input, 8192) ?: return
                    headerBytes += line.length
                    if (headerBytes > 32768) {
                        LocalProxy.simple(out, 400, "Headers too large")
                        return
                    }
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val k = line.substring(0, colon).trim()
                        val v = line.substring(colon + 1).trim()
                        headers[k.lowercase(Locale.ROOT)] = v
                        params[k] = v
                    }
                }

                if ("/favicon.ico" == path) {
                    out.write(
                        "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                            .toByteArray(StandardCharsets.US_ASCII)
                    )
                    out.flush()
                    return
                }
                if ("GET" != method && "HEAD" != method && "POST" != method) {
                    LocalProxy.simple(out, 405, "Method Not Allowed")
                    return
                }

                if (!query.isNullOrEmpty()) {
                    parseFormPairs(query, params)
                }

                if ("POST" == method) {
                    var contentLen = 0
                    val rawLen = headers["content-length"]
                    if (!rawLen.isNullOrEmpty()) {
                        val parsed = rawLen.trim().toIntOrNull()
                        if (parsed == null) {
                            LocalProxy.simple(out, 400, "Invalid Content-Length")
                            return
                        }
                        contentLen = parsed
                    }
                    if (contentLen < 0 || contentLen > MAX_BODY_BYTES) {
                        LocalProxy.simple(out, 400, "Payload too large")
                        return
                    }
                    val bodyBytes = ByteArray(contentLen)
                    var off = 0
                    while (off < contentLen) {
                        val r = input.read(bodyBytes, off, contentLen - off)
                        if (r < 0) break
                        off += r
                    }
                    if (off > 0) {
                        val bodyStr = String(bodyBytes, 0, off, StandardCharsets.UTF_8)
                        params["body"] = bodyStr
                        val trimmed = bodyStr.trim()
                        if (trimmed.startsWith("{")) {
                            try {
                                val json = JSONObject(trimmed)
                                val keys = json.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    if (!json.isNull(k)) params[k] = json.opt(k).toString()
                                }
                            } catch (_: Exception) {
                            }
                        } else {
                            parseFormPairs(bodyStr, params)
                        }
                    }
                }

                params.remove("_mm_token")
                if (!isAllowedLanConfigRoute(path, params)) {
                    LocalProxy.simple(out, 403, "Forbidden")
                    return
                }

                params["method"] = method
                conn.inetAddress?.hostAddress?.let { params["remote-addr"] = it }
                params["request-headers"] = JSONObject(headers as Map<*, *>).toString()

                val resolver = activeSources
                val appCtx = activeApp
                if (resolver == null || appCtx == null) {
                    LocalProxy.simple(out, 503, "Config bridge unavailable")
                    return
                }
                val response = try {
                    resolver.resolve(appCtx, activeConfig, params)
                } catch (err: Throwable) {
                    AppLog.w("TvLanConfigBridge", "Spider LAN config failed", err)
                    LocalProxy.simple(out, 502, "Source config failed")
                    return
                }
                if (response == null || response.size < 3 || response[0] !is Number) {
                    LocalProxy.simple(out, 404, "Not found")
                    return
                }
                var code = (response[0] as Number).toInt()
                if (code < 100 || code > 599) code = 502
                val mime = response[1].toString()
                val payload = LocalProxy.extractBody(response[2])
                val len = payload.fixedBytes?.size?.toLong() ?: -1L

                val head = StringBuilder("HTTP/1.1 ")
                    .append(code)
                    .append(' ')
                    .append(LocalProxy.reasonPhrase(code))
                    .append("\r\nConnection: close\r\n")
                if (LocalProxy.safe(mime)) {
                    head.append("Content-Type: ").append(mime).append("\r\n")
                }
                if (response.size > 3 && response[3] is Map<*, *>) {
                    for ((rawK, rawV) in (response[3] as Map<*, *>)) {
                        val k = rawK.toString()
                        val v = rawV.toString()
                        if (!LocalProxy.safe(k) || !LocalProxy.safe(v)) continue
                        if (!k.equals("Connection", ignoreCase = true)
                            && !k.equals("Transfer-Encoding", ignoreCase = true)
                            && !k.equals("Content-Type", ignoreCase = true)
                            && !k.equals("Content-Length", ignoreCase = true)
                        ) {
                            head.append(k).append(": ").append(v).append("\r\n")
                        }
                    }
                }
                if (len >= 0) head.append("Content-Length: ").append(len).append("\r\n")
                head.append("\r\n")
                out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
                if ("HEAD" != method && payload.stream != null) {
                    payload.stream.use { bodyStream ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val r = bodyStream.read(buf)
                            if (r == -1) break
                            out.write(buf, 0, r)
                        }
                    }
                }
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun parseFormPairs(raw: String, params: MutableMap<String, String>) {
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            try {
                params[URLDecoder.decode(rawKey, "UTF-8")] =
                    if (eq >= 0) URLDecoder.decode(rawVal, "UTF-8") else ""
            } catch (_: Exception) {
                params[rawKey] = rawVal
            }
        }
    }

    @Throws(IOException::class)
    private fun readLineOrNull(input: InputStream, limit: Int): String? {
        val b = ByteArrayOutputStream()
        var c: Int
        while (true) {
            c = input.read()
            if (c == -1 || c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > limit) throw IOException("HTTP line too large")
        }
        if (c == -1 && b.size() == 0) return null
        return b.toString("UTF-8")
    }

    private fun closeQuietly(socket: Socket?) {
        if (socket != null) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }
}
