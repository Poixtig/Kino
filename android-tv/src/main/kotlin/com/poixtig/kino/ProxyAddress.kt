// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.media.KinoRustStreamEngine
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** Pure URL routing and request validation for the reserved source proxy endpoint. */
internal object ProxyAddress {
    @JvmField @Volatile var port: Int = 9978
    @JvmField @Volatile var token: String = ""

    @JvmStatic
    fun base(): String = "http://127.0.0.1:$port"

    /** Recognize only the source endpoint that rewrite() can route to this listener. */
    @JvmStatic
    fun isSourceProxy(address: String?): Boolean = isListenerAddress(rewrite(address))

    /**
     * Recognizes ONLY this app's active in-process local media/HLS proxy endpoints (matching the
     * actual bound loopback listener port and exact parsed route path), never external URLs that
     * merely contain "/kcache/" or "/hls?sid=" in their path or query parameters.
     */
    @JvmStatic
    @JvmOverloads
    fun isInProcessMediaProxy(address: String?, activePort: Int = port): Boolean {
        if (address.isNullOrBlank()) return false
        if (KinoRustStreamEngine.isRustStreamUrl(address)) return true
        if (activePort <= 0) return false
        return try {
            val uri = URI(address.trim())
            if (!"http".equals(uri.scheme, ignoreCase = true)) return false
            if (!isLoopbackHost(uri.host)) return false
            if (uri.port != activePort) return false
            val path = uri.path
            if (path.isNullOrEmpty()) return false
            if ((path.startsWith("/kcache/") && path.length > "/kcache/".length) ||
                (path.startsWith("/iso/") && path.length > "/iso/".length)
            ) {
                return true
            }
            if (path == "/hls") {
                val rawQuery = uri.rawQuery
                if (!rawQuery.isNullOrEmpty()) {
                    for (pair in rawQuery.split('&')) {
                        val eq = pair.indexOf('=')
                        if (eq > 0 && pair.substring(0, eq) == "sid" && eq + 1 < pair.length) {
                            return true
                        }
                    }
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun isListenerAddress(address: String?): Boolean {
        if (address == null) return false
        return try {
            val uri = URI(address)
            "http".equals(uri.scheme, ignoreCase = true) &&
                isLoopbackHost(uri.host) &&
                uri.port == port &&
                uri.path == "/proxy"
        } catch (_: Exception) {
            false
        }
    }

    /** A source's Origin/Host are upstream metadata, not the local HTTP authority. */
    @JvmStatic
    fun requestHeaders(address: String?, original: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap(original)
        val activeToken = token
        if (!isListenerAddress(address) || activeToken.isEmpty() || address == null) return out
        try {
            val query = URI(address).rawQuery
            var matches = 0
            if (query != null) {
                for (pair in query.split('&')) {
                    val parts = pair.split('=', limit = 2)
                    val keyName = URLDecoder.decode(parts[0], "UTF-8")
                    if ("_kino_token".equals(keyName, ignoreCase = true) || "_mm_token".equals(keyName, ignoreCase = true)) {
                        if (parts.size != 2 || activeToken != URLDecoder.decode(parts[1], "UTF-8")) {
                            return out
                        }
                        matches++
                    }
                }
            }
            if (matches != 1) return out
        } catch (_: Exception) {
            return out
        }
        var origin: String? = null
        var host: String? = null
        val it = out.entries.iterator()
        while (it.hasNext()) {
            val header = it.next()
            val name = header.key
            when {
                name.equals("Origin", ignoreCase = true) -> {
                    origin = header.value
                    it.remove()
                }
                name.equals("Host", ignoreCase = true) -> {
                    host = header.value
                    it.remove()
                }
                name.equals("X-Movie-Origin", ignoreCase = true) ||
                    name.equals("X-Movie-Host", ignoreCase = true) -> it.remove()
            }
        }
        if (!origin.isNullOrEmpty()) out["X-Movie-Origin"] = origin
        if (!host.isNullOrEmpty()) out["X-Movie-Host"] = host
        return out
    }

    @JvmStatic
    fun rewrite(value: String?): String? = rewrite(value, port, token)

    @JvmStatic
    fun rewrite(value: String?, port: Int): String? = rewrite(value, port, "")

    @JvmStatic
    fun rewrite(value: String?, port: Int, sessionToken: String?): String? {
        if (value == null || port !in 1..65535) return value
        return try {
            var trimmed = value.trim()
            if (trimmed.regionMatches(0, "proxy://", 0, 8, ignoreCase = true)) {
                var rest = trimmed.substring(8)
                while (rest.startsWith("/") || rest.startsWith("?")) rest = rest.substring(1)
                trimmed = "http://127.0.0.1:9978/proxy" + if (rest.isEmpty()) "" else "?$rest"
            }
            val candidate =
                trimmed
                    .replace("http://127.0.0.1:-1/", "http://127.0.0.1:9978/")
                    .replace("http://localhost:-1/", "http://localhost:9978/")
                    .replace("http://127.0.0.1:0/", "http://127.0.0.1:9978/")
                    .replace("http://localhost:0/", "http://localhost:9978/")
            val uri = URI(sanitizePathAndQuery(candidate))
            val host = uri.host
            val original = uri.port
            val validPort = original == port || original == 0 || original in 9978..9999
            if (!"http".equals(uri.scheme, ignoreCase = true) ||
                !isLoopbackHost(host) ||
                uri.path != "/proxy" ||
                !validPort
            ) {
                return value
            }
            var query = uri.rawQuery
            if (!sessionToken.isNullOrEmpty() && (query == null || (!query.contains("_kino_token=") && !query.contains("_mm_token=")))) {
                query = (if (query.isNullOrEmpty()) "" else "$query&") + "_kino_token=$sessionToken"
            }
            "http://127.0.0.1:$port${uri.rawPath}" +
                (if (query == null) "" else "?$query") +
                (if (uri.rawFragment == null) "" else "#${uri.rawFragment}")
        } catch (_: Exception) {
            value
        }
    }

    @JvmStatic
    fun sanitizePathAndQuery(url: String?): String {
        if (url == null) return ""
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return url
        val pathStart = url.indexOf('/', schemeEnd + 3)
        if (pathStart < 0) return url
        var firstUnsafe = -1
        for (i in pathStart until url.length) {
            if (escapeForPathChar(url[i]) != null) {
                firstUnsafe = i
                break
            }
        }
        if (firstUnsafe < 0) return url
        val sb = StringBuilder(url.length + 16)
        sb.append(url, 0, firstUnsafe)
        for (i in firstUnsafe until url.length) {
            val ch = url[i]
            val esc = escapeForPathChar(ch)
            if (esc != null) sb.append(esc) else sb.append(ch)
        }
        return sb.toString()
    }

    private fun escapeForPathChar(ch: Char): String? =
        when (ch) {
            '[' -> "%5B"
            ']' -> "%5D"
            '|' -> "%7C"
            '{' -> "%7B"
            '}' -> "%7D"
            '"' -> "%22"
            '<' -> "%3C"
            '>' -> "%3E"
            '\\' -> "%5C"
            '^' -> "%5E"
            '`' -> "%60"
            ' ' -> "%20"
            else -> null
        }

    private fun isValidIpv4Loopback(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4 || parts[0] != "127") return false
        for (i in 1..3) {
            val seg = parts[i]
            if (seg.isEmpty() || seg.length > 3) return false
            var valNum = 0
            for (ch in seg) {
                if (ch < '0' || ch > '9') return false
                valNum = valNum * 10 + (ch - '0')
            }
            if (valNum > 255) return false
        }
        return true
    }

    @JvmStatic
    fun isLoopbackHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        var bare = host.trim()
        if (bare.startsWith("[")) {
            val close = bare.indexOf(']')
            if (close < 0) return false
            bare = bare.substring(1, close)
        } else {
            val firstColon = bare.indexOf(':')
            if (firstColon >= 0 && bare.indexOf(':', firstColon + 1) < 0) {
                bare = bare.substring(0, firstColon)
            }
        }
        val lower = bare.lowercase(java.util.Locale.ROOT)
        if (lower == "localhost" || lower.endsWith(".localhost")) return true
        if (isValidIpv4Loopback(lower)) return true
        if (lower == "::1" || lower == "0:0:0:0:0:0:0:1") return true
        if (lower.startsWith("::ffff:")) {
            val mapped = lower.substring("::ffff:".length)
            if (isValidIpv4Loopback(mapped)) return true
        }
        return false
    }

    @JvmStatic
    fun shouldRetryDirectAfterStatus(status: Int): Boolean =
        status == 502 || status == 503 || status == 504

    @JvmStatic
    fun hasActiveHttpProxy(url: URL?): Boolean {
        if (url == null || isLoopbackHost(url.host)) return false
        try {
            val selector = ProxySelector.getDefault() ?: return false
            val proxies = selector.select(url.toURI()) ?: return false
            for (p in proxies) {
                if (p != null && p.type() != Proxy.Type.DIRECT) return true
            }
        } catch (_: Exception) {
        }
        return false
    }

    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class)
    fun openHttpConnection(url: URL, forceDirect: Boolean = false): HttpURLConnection {
        val conn = if (forceDirect || isLoopbackHost(url.host)) {
            url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        } else {
            url.openConnection() as HttpURLConnection
        }
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        return conn
    }

    @JvmStatic
    @Synchronized
    fun ensureLoopbackDirectProxySelector() {
        val current = ProxySelector.getDefault()
        if (current is LoopbackDirectProxySelector) return
        ProxySelector.setDefault(LoopbackDirectProxySelector(current))
    }

    private class LoopbackDirectProxySelector(private val delegate: ProxySelector?) :
        ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            if (uri != null && isLoopbackHost(uri.host)) {
                return listOf(Proxy.NO_PROXY)
            }
            if (delegate != null) {
                val selected = delegate.select(uri)
                if (!selected.isNullOrEmpty()) return selected
            }
            return listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            if (delegate != null && (uri == null || !isLoopbackHost(uri.host))) {
                delegate.connectFailed(uri, sa, ioe)
            }
        }
    }

    /**
     * Rejects DNS-rebinding Host headers, cross-origin browser requests, and mismatched session
     * tokens.
     */
    @JvmStatic
    fun isAllowedRequest(
        hostHeader: String?,
        originHeader: String?,
        secFetchSite: String?,
        requestToken: String?,
        expectedToken: String?,
        requireToken: Boolean,
    ): Boolean {
        if (!hostHeader.isNullOrEmpty() && !isLoopbackHost(hostHeader)) return false
        if (!originHeader.isNullOrEmpty()) return false
        if (!secFetchSite.isNullOrEmpty() &&
            !secFetchSite.trim().equals("none", ignoreCase = true) &&
            !secFetchSite.trim().equals("same-origin", ignoreCase = true)
        ) {
            return false
        }
        if (!expectedToken.isNullOrEmpty()) {
            val expectedBytes = expectedToken.toByteArray(StandardCharsets.UTF_8)
            val requestBytes = requestToken?.toByteArray(StandardCharsets.UTF_8)
            if (requireToken) {
                return requestBytes != null && MessageDigest.isEqual(expectedBytes, requestBytes)
            }
            if (!requestToken.isNullOrEmpty()) {
                return requestBytes != null && MessageDigest.isEqual(expectedBytes, requestBytes)
            }
        }
        return true
    }
}
