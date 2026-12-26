// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Application
import com.poixtig.kino.core.KinoLanServerRuntime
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
import org.json.JSONObject

/**
 * Time-bounded LAN configuration bridge for TV spider setup pages (`/proxy?do=...`).
 * Keeps [LocalProxy] bound strictly to loopback, restricts peer access to site-local/loopback
 * addresses while armed, and blocks all media/runtime proxy routes.
 */
internal object TvLanConfigBridge {
    const val DEFAULT_ARM_MS: Long = 15L * 60L * 1000L
    private const val MAX_BODY_BYTES = 32 * 1024
    private const val MAX_HEADER_BYTES = 32 * 1024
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
        "refresh",
    )

    @Volatile private var activeApp: Application? = null
    @Volatile private var activeConfig: Cms.Config? = null
    @Volatile private var activeSources: LocalProxy.SourceResolver? = null
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var boundHost = ""
    @Volatile private var boundPort = 0
    @Volatile private var armedUntilNano = 0L
    @Volatile private var acceptThread: Thread? = null
    private var requestPool: KinoLanServerRuntime.Session? = null

    @JvmStatic
    @Synchronized
    fun arm(
        app: Application?,
        config: Cms.Config?,
        sources: LocalProxy.SourceResolver?,
        port: Int,
        durationMs: Long,
    ): String {
        if (port <= 0) return ""
        return armOnHost(app, config, sources, findSiteLocalIpv4(), port, durationMs)
    }

    @JvmStatic
    @Synchronized
    fun armOnHost(
        app: Application?,
        config: Cms.Config?,
        sources: LocalProxy.SourceResolver?,
        hostIp: String?,
        port: Int,
        durationMs: Long,
    ): String {
        if (hostIp.isNullOrBlank() || port < 0) return ""
        val host = hostIp.trim()
        val ttl = max(10_000L, if (durationMs > 0L) durationMs else DEFAULT_ARM_MS)
        activeApp = app
        activeConfig = config
        activeSources = sources ?: LocalProxy.SourceResolver { a, c, p -> CspEngine.proxy(a, c, p) }
        armedUntilNano = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttl)

        val current = serverSocket
        if (current != null && !current.isClosed && host == boundHost &&
            (port == boundPort || (port == 0 && boundPort > 0))
        ) {
            return host
        }
        closeListenerSocket()
        return try {
            val srv = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(InetAddress.getByName(host), port))
            }
            serverSocket = srv
            boundHost = host
            boundPort = srv.localPort
            ensureRequestPool()
            spawnAcceptLoop(srv)
            host
        } catch (err: IOException) {
            AppLog.w("TvLanConfigBridge", "Unable to bind LAN config listener on $host:$port", err)
            closeListenerSocket()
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
        rawUrl: String?,
    ): String {
        if (!isLocalProxyConfigUrl(rawUrl)) return ""
        val lanIp = arm(app, config, sources, port, DEFAULT_ARM_MS)
        if (lanIp.isEmpty()) return ""
        val effectivePort = if (boundPort > 0) boundPort else port
        return rewriteToLanConfigUrl(rawUrl, lanIp, effectivePort).orEmpty()
    }

    @JvmStatic
    @Synchronized
    fun disarm() {
        armedUntilNano = 0L
        activeApp = null
        activeConfig = null
        activeSources = null
        closeListenerSocket()
        requestPool?.close()
        requestPool = null
    }

    @Synchronized
    private fun ensureRequestPool() {
        val existing = requestPool
        if (existing != null && !existing.isClosed()) return
        requestPool = KinoLanServerRuntime.openSession("tv-lan-config", 6, 32)
    }

    private fun closeListenerSocket() {
        val old = serverSocket
        serverSocket = null
        boundHost = ""
        boundPort = 0
        if (old != null) {
            try {
                old.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun spawnAcceptLoop(srv: ServerSocket) {
        val thread = Thread({
            while (serverSocket === srv && !srv.isClosed) {
                try {
                    val client = srv.accept()
                    val pool = requestPool
                    if (pool == null || pool.isClosed()) {
                        closeQuietly(client)
                        continue
                    }
                    try {
                        pool.execute { serveClient(srv, client) }
                    } catch (_: RejectedExecutionException) {
                        closeQuietly(client)
                    }
                } catch (_: IOException) {
                    break
                }
            }
        }, "kino-lan-config-accept").apply { isDaemon = true }
        acceptThread = thread
        thread.start()
    }

    @JvmStatic
    fun isSiteLocalOrLoopback(addr: InetAddress?): Boolean =
        addr != null && (addr.isSiteLocalAddress || addr.isLoopbackAddress)

    @JvmStatic
    fun isArmedNow(): Boolean = System.nanoTime() <= armedUntilNano

    @JvmStatic
    fun isAllowedLanConfigRoute(path: String?, params: Map<String, String>?): Boolean {
        if (path != "/proxy") return false
        val doVal = params?.get("do")?.trim()?.lowercase(Locale.ROOT) ?: return true
        return !BLOCKED_DO_VALUES.contains(doVal)
    }

    private fun fixPlaceholderPort(rawUrl: String?): String =
        rawUrl.orEmpty().trim().replace(":-1/", ":9978/").replace(":0/", ":9978/")

    @JvmStatic
    fun isLocalProxyConfigUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val uri = URI(ProxyAddress.sanitizePathAndQuery(fixPlaceholderPort(rawUrl)))
            if (!"http".equals(uri.scheme, ignoreCase = true) || uri.path != "/proxy") return false
            if (!isPrivateOrLoopbackHost(uri.host)) return false
            val port = uri.port
            val active = ProxyAddress.port
            if (port != active && port != -1 && port != 0 && port !in 9978..9999) return false
            val query = uri.rawQuery
            if (!query.isNullOrEmpty()) {
                for (pair in query.split('&')) {
                    val eq = pair.indexOf('=')
                    val key = if (eq >= 0) pair.substring(0, eq) else pair
                    if ("do".equals(key, ignoreCase = true)) {
                        val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
                        val decoded = URLDecoder.decode(rawVal, "UTF-8").trim().lowercase(Locale.ROOT)
                        if (BLOCKED_DO_VALUES.contains(decoded)) return false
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
        if (lanIp.isNullOrBlank() || proxyPort <= 0 || !isLocalProxyConfigUrl(rawUrl)) return null
        return try {
            val uri = URI(ProxyAddress.sanitizePathAndQuery(fixPlaceholderPort(rawUrl)))
            val cleanQuery = StringBuilder()
            uri.rawQuery?.split('&')?.forEach { pair ->
                if (pair.isEmpty()) return@forEach
                val eq = pair.indexOf('=')
                val key = if (eq >= 0) pair.substring(0, eq) else pair
                if ("_kino_token".equals(key, ignoreCase = true) || "_mm_token".equals(key, ignoreCase = true)) {
                    return@forEach
                }
                if (cleanQuery.isNotEmpty()) cleanQuery.append('&')
                cleanQuery.append(pair)
            }
            buildString {
                append("http://").append(lanIp.trim()).append(':').append(proxyPort).append(uri.rawPath)
                if (cleanQuery.isNotEmpty()) append('?').append(cleanQuery)
                if (uri.rawFragment != null) append('#').append(uri.rawFragment)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun isPrivateOrLoopbackHost(host: String?): Boolean {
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
    fun findSiteLocalIpv4(): String = try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        var exact = ""
        var prefix = ""
        var fallback = ""
        if (interfaces != null) {
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val ok = try { !iface.isLoopback && iface.isUp && !iface.isVirtual } catch (_: SocketException) { false }
                if (!ok) continue
                val name = iface.name?.lowercase(Locale.ROOT).orEmpty()
                if (isVirtualInterfaceName(name)) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress
                        if (ip.isNullOrEmpty() || !isPrivateOrLoopbackHost(ip)) continue
                        when {
                            name == "wlan0" || name == "eth0" -> if (exact.isEmpty()) exact = ip
                            name.startsWith("wlan") || name.startsWith("eth") -> if (prefix.isEmpty()) prefix = ip
                            else -> if (fallback.isEmpty()) fallback = ip
                        }
                    }
                }
            }
        }
        when {
            exact.isNotEmpty() -> exact
            prefix.isNotEmpty() -> prefix
            else -> fallback
        }
    } catch (_: Exception) {
        ""
    }

    private fun isVirtualInterfaceName(name: String): Boolean =
        name == "lo" ||
            name.startsWith("tun") ||
            name.startsWith("tap") ||
            name.startsWith("ppp") ||
            name.startsWith("dummy") ||
            name.startsWith("rmnet") ||
            name.startsWith("docker") ||
            name.startsWith("veth") ||
            name.startsWith("p2p")

    private fun serveClient(srv: ServerSocket, socket: Socket) {
        try {
            socket.use { conn ->
                if (serverSocket !== srv || !isArmedNow() || !isSiteLocalOrLoopback(conn.inetAddress)) return
                conn.soTimeout = 20_000
                try { conn.tcpNoDelay = true } catch (_: SocketException) { }
                val input = BufferedInputStream(conn.getInputStream(), 8192)
                val out = BufferedOutputStream(conn.getOutputStream(), 32 * 1024)

                val reqLine = readHeaderLine(input, 8192) ?: return
                val tokens = reqLine.split(' ')
                if (tokens.size < 2) return
                val method = tokens[0].uppercase(Locale.ROOT)
                val target = tokens[1]
                val qIdx = target.indexOf('?')
                val path = if (qIdx >= 0) target.substring(0, qIdx) else target
                val query = if (qIdx >= 0) target.substring(qIdx + 1) else null

                val headers = LinkedHashMap<String, String>()
                val params = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
                var headerBytes = 0
                while (true) {
                    val line = readHeaderLine(input, 8192) ?: return
                    headerBytes += line.length
                    if (headerBytes > MAX_HEADER_BYTES) {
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

                if (path == "/favicon.ico") {
                    out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    out.flush()
                    return
                }
                if (method != "GET" && method != "HEAD" && method != "POST") {
                    LocalProxy.simple(out, 405, "Method Not Allowed")
                    return
                }
                if (!query.isNullOrEmpty()) decodeFormPairs(query, params)

                if (method == "POST") {
                    val contentLen = headers["content-length"]?.trim()?.let { raw ->
                        raw.toIntOrNull() ?: run {
                            LocalProxy.simple(out, 400, "Invalid Content-Length")
                            return
                        }
                    } ?: 0
                    if (contentLen < 0 || contentLen > MAX_BODY_BYTES) {
                        LocalProxy.simple(out, 400, "Payload too large")
                        return
                    }
                    val bodyBytes = ByteArray(contentLen)
                    var readTotal = 0
                    while (readTotal < contentLen) {
                        val n = input.read(bodyBytes, readTotal, contentLen - readTotal)
                        if (n < 0) break
                        readTotal += n
                    }
                    if (readTotal > 0) {
                        val bodyText = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)
                        params["body"] = bodyText
                        val trimmed = bodyText.trim()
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
                            decodeFormPairs(bodyText, params)
                        }
                    }
                }

                params.remove("_kino_token")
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
                val rawCode = (response[0] as Number).toInt()
                val code = if (rawCode in 100..599) rawCode else 502
                val mime = response[1].toString()
                val payload = LocalProxy.extractBody(response[2])
                val len = payload.fixedBytes?.size?.toLong() ?: -1L

                val head = StringBuilder("HTTP/1.1 ")
                    .append(code).append(' ').append(LocalProxy.reasonPhrase(code))
                    .append("\r\nConnection: close\r\n")
                if (LocalProxy.safe(mime)) head.append("Content-Type: ").append(mime).append("\r\n")
                if (response.size > 3 && response[3] is Map<*, *>) {
                    for ((rk, rv) in response[3] as Map<*, *>) {
                        val k = rk.toString()
                        val v = rv.toString()
                        if (!LocalProxy.safe(k) || !LocalProxy.safe(v)) continue
                        if (!k.equals("Connection", true) &&
                            !k.equals("Transfer-Encoding", true) &&
                            !k.equals("Content-Type", true) &&
                            !k.equals("Content-Length", true)
                        ) {
                            head.append(k).append(": ").append(v).append("\r\n")
                        }
                    }
                }
                if (len >= 0L) head.append("Content-Length: ").append(len).append("\r\n")
                head.append("\r\n")
                out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
                if (method != "HEAD" && payload.stream != null) {
                    payload.stream.use { stream ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = stream.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                out.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun decodeFormPairs(raw: String, params: MutableMap<String, String>) {
        for (pair in raw.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rk = if (eq >= 0) pair.substring(0, eq) else pair
            val rv = if (eq >= 0) pair.substring(eq + 1) else ""
            try {
                params[URLDecoder.decode(rk, "UTF-8")] = if (eq >= 0) URLDecoder.decode(rv, "UTF-8") else ""
            } catch (_: Exception) {
                params[rk] = rv
            }
        }
    }

    @Throws(IOException::class)
    private fun readHeaderLine(input: InputStream, limit: Int): String? {
        val out = ByteArrayOutputStream()
        var ch: Int
        while (true) {
            ch = input.read()
            if (ch == -1 || ch == '\n'.code) break
            if (ch != '\r'.code) out.write(ch)
            if (out.size() > limit) throw IOException("HTTP line too large")
        }
        return if (ch == -1 && out.size() == 0) null else out.toString("UTF-8")
    }

    private fun closeQuietly(socket: Socket?) {
        if (socket == null) return
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }
}
