// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketException
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import org.json.JSONObject

/**
 * Pure HTTP framing, security validation, local proxy forwarding, and LAN IPv4 discovery helpers
 * extracted from [KinoCompanionServer] in Stage 7.
 */
internal object KinoCompanionHttpSupport {

    internal class HttpRequest(
        val method: String,
        val path: String,
        val rawPath: String,
        val contentType: String,
        val body: String,
        val bodyBytes: ByteArray,
        val bodyTooLarge: Boolean = false,
        val cookieHeader: String = "",
        val authHeader: String = "",
        val queryPair: String = "",
        val hostHeader: String = "",
        val originHeader: String = "",
        val secFetchSite: String = "",
        val unsupportedTransferEncoding: Boolean = false,
    )

    internal fun constantTimeEquals(a: String?, b: String?): Boolean {
        if (a == null || b == null || a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    internal fun appendQueryParam(url: String, key: String, value: String): String {
        val sep = if (url.contains('?')) '&' else '?'
        return "$url$sep$key=$value"
    }

    internal fun isIgnoredInterfaceName(rawName: String?): Boolean {
        val name = rawName?.lowercase(Locale.ROOT)?.trim().orEmpty()
        if (name.isEmpty() || name == "lo") return true
        return name.startsWith("tun") || name.startsWith("tap") || name.startsWith("utun") ||
            name.startsWith("wg") || name.startsWith("tailscale") || name.startsWith("zt") ||
            name.startsWith("clash") || name.startsWith("mihomo") || name.startsWith("meta") ||
            name.startsWith("sing") || name.startsWith("ppp") || name.startsWith("dummy") ||
            name.startsWith("rmnet") || name.startsWith("docker") || name.startsWith("veth") ||
            name.startsWith("p2p") || name.startsWith("ap") || name.startsWith("softap") ||
            name.startsWith("br") || name.startsWith("virbr") || name.startsWith("usb") ||
            name.startsWith("rndis")
    }

    internal fun normalizeHostIp(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var s = raw.trim()
        if (s.startsWith("[") && s.endsWith("]") && s.length > 2) {
            s = s.substring(1, s.length - 1)
        }
        val zoneIdx = s.indexOf('%')
        if (zoneIdx > 0) s = s.substring(0, zoneIdx)
        if (s.regionMatches(0, "::ffff:", 0, 7, ignoreCase = true)) {
            s = s.substring(7)
        }
        return s.trim()
    }

    internal fun findLanIpv4Candidates(context: Context? = null): List<String> {
        val ordered = LinkedHashSet<String>()
        if (context != null) {
            try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val active = cm?.activeNetwork
                if (active != null) {
                    val caps = cm.getNetworkCapabilities(active)
                    val isVpn = caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                    if (!isVpn) {
                        val lp = cm.getLinkProperties(active)
                        if (lp != null && !isIgnoredInterfaceName(lp.interfaceName)) {
                            for (la in lp.linkAddresses) {
                                val addr = la.address
                                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                    val host = normalizeHostIp(addr.hostAddress)
                                    if (isPrivateLanIpv4(host)) ordered.add(host)
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            val preferredExact = ArrayList<String>()
            val preferredPrefix = ArrayList<String>()
            val fallback = ArrayList<String>()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val ok = try {
                    iface.isUp && !iface.isLoopback && !iface.isVirtual
                } catch (_: SocketException) {
                    false
                }
                if (!ok) continue
                val name = iface.name?.lowercase(Locale.ROOT).orEmpty()
                if (isIgnoredInterfaceName(name)) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val host = normalizeHostIp(addr.hostAddress)
                    if (!isPrivateLanIpv4(host)) continue
                    when {
                        name == "eth0" || name == "wlan0" -> preferredExact.add(host)
                        name.startsWith("eth") || name.startsWith("wlan") -> preferredPrefix.add(host)
                        else -> fallback.add(host)
                    }
                }
            }
            ordered.addAll(preferredExact)
            ordered.addAll(preferredPrefix)
            ordered.addAll(fallback)
        } catch (_: Exception) {
        }
        return ordered.toList()
    }

    internal fun findLanIpv4(context: Context? = null): String =
        findLanIpv4Candidates(context).firstOrNull().orEmpty()

    private fun isPrivateLanIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        if (a == 192 && b == 168) return true
        if (a == 10) return true
        if (a == 172 && b in 16..31) return true
        return false
    }

    internal fun extractQueryParam(rawPath: String, key: String): String {
        val qIdx = rawPath.indexOf('?')
        if (qIdx < 0 || qIdx + 1 >= rawPath.length) return ""
        val query = rawPath.substring(qIdx + 1)
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq > 0 && part.substring(0, eq) == key) {
                return try {
                    URLDecoder.decode(part.substring(eq + 1), "UTF-8").trim()
                } catch (_: Exception) {
                    part.substring(eq + 1).trim()
                }
            }
        }
        return ""
    }

    internal fun extractCookie(cookieHeader: String, name: String): String {
        if (cookieHeader.isEmpty()) return ""
        for (part in cookieHeader.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0 && trimmed.substring(0, eq).trim() == name) {
                return trimmed.substring(eq + 1).trim()
            }
        }
        return ""
    }

    internal fun extractBearerToken(authHeader: String): String {
        val trimmed = authHeader.trim()
        return if (trimmed.length > 7 && trimmed.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) {
            trimmed.substring(7).trim()
        } else {
            ""
        }
    }

    internal fun isAllowedLanHostHeader(hostHeader: String?, localRawIp: String?, boundPort: Int): Boolean {
        val host = hostHeader?.trim().orEmpty()
        if (host.isEmpty() || boundPort <= 0) return false
        val normalizedLocal = normalizeHostIp(localRawIp).ifEmpty { "127.0.0.1" }
        val expectedHost = "$normalizedLocal:$boundPort"
        if (host.equals(expectedHost, ignoreCase = true) ||
            host.equals("127.0.0.1:$boundPort", ignoreCase = true) ||
            host.equals("localhost:$boundPort", ignoreCase = true)
        ) {
            return true
        }
        val colon = host.lastIndexOf(':')
        if (colon > 0 && host.substring(colon + 1) == boundPort.toString()) {
            val reqIp = normalizeHostIp(host.substring(0, colon))
            if (isPrivateLanIpv4(reqIp) && findLanIpv4Candidates(null).any { it == reqIp }) {
                return true
            }
        }
        return false
    }

    internal fun isAllowedHostAndOrigin(socket: Socket, boundPort: Int, req: HttpRequest): Boolean {
        val localRawIp = socket.localAddress?.hostAddress
        val host = req.hostHeader.trim()
        if (!isAllowedLanHostHeader(host, localRawIp, boundPort)) return false
        if (req.method == "POST" || req.method == "PUT" || req.method == "DELETE") {
            val sf = req.secFetchSite
            if (sf.isNotEmpty() && !sf.equals("same-origin", ignoreCase = true) && !sf.equals("none", ignoreCase = true)) {
                return false
            }
            val origin = req.originHeader.trim()
            if (origin.isNotEmpty()) {
                val normalizedLocal = normalizeHostIp(localRawIp).ifEmpty { "127.0.0.1" }
                val originOk =
                    origin.equals("http://$host", ignoreCase = true) ||
                        origin.equals("http://$normalizedLocal:$boundPort", ignoreCase = true) ||
                        origin.equals("http://127.0.0.1:$boundPort", ignoreCase = true) ||
                        origin.equals("http://localhost:$boundPort", ignoreCase = true)
                if (!originOk) return false
            }
        }
        return true
    }

    internal fun readHttpRequest(
        input: InputStream,
        maxBodyBytes: Int,
        maxUploadBytes: Int,
    ): HttpRequest? {
        val headerBuf = ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var b: Int
        var headerBytes = 0
        while (headerBytes < 16 * 1024) {
            b = input.read()
            if (b == -1) break
            headerBuf.write(b)
            headerBytes++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                break
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val headerStr = headerBuf.toString("UTF-8")
        if (headerStr.isEmpty()) return null
        val lines = headerStr.split("\r\n")
        if (lines.isEmpty()) return null
        val parts = lines[0].split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val rawPath = parts[1]
        var path = rawPath.substringBefore('?')
        while (path.startsWith("//")) path = path.substring(1)
        var contentLength = 0L
        var contentType = ""
        var cookieHeader = ""
        var authHeader = ""
        var hostHeader = ""
        var originHeader = ""
        var secFetchSite = ""
        var unsupportedTransferEncoding = false
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.equals("Content-Length", ignoreCase = true)) {
                    val parsedLen = v.toLongOrNull()
                    contentLength = if (parsedLen == null || parsedLen < 0L) Long.MAX_VALUE else parsedLen
                } else if (k.equals("Transfer-Encoding", ignoreCase = true)) {
                    if (v.isNotEmpty() && !v.equals("identity", ignoreCase = true)) {
                        unsupportedTransferEncoding = true
                    }
                } else if (k.equals("Content-Type", ignoreCase = true)) {
                    contentType = v
                } else if (k.equals("Cookie", ignoreCase = true)) {
                    cookieHeader = v
                } else if (k.equals("Authorization", ignoreCase = true)) {
                    authHeader = v
                } else if (k.equals("Host", ignoreCase = true)) {
                    hostHeader = v
                } else if (k.equals("Origin", ignoreCase = true)) {
                    originHeader = v
                } else if (k.equals("Sec-Fetch-Site", ignoreCase = true)) {
                    secFetchSite = v
                }
            }
        }
        val queryPair = extractQueryParam(rawPath, "pair")
        if (unsupportedTransferEncoding) {
            return HttpRequest(
                method, path, rawPath, contentType, "", ByteArray(0),
                bodyTooLarge = false, cookieHeader = cookieHeader, authHeader = authHeader,
                queryPair = queryPair, hostHeader = hostHeader, originHeader = originHeader,
                secFetchSite = secFetchSite, unsupportedTransferEncoding = true,
            )
        }
        val bodyLimit = if (path.startsWith("/sub/") || path == "/api/upload-files") maxUploadBytes else maxBodyBytes
        if (contentLength > bodyLimit.toLong()) {
            return HttpRequest(
                method, path, rawPath, contentType, "", ByteArray(0),
                bodyTooLarge = true, cookieHeader = cookieHeader, authHeader = authHeader,
                queryPair = queryPair, hostHeader = hostHeader, originHeader = originHeader,
                secFetchSite = secFetchSite,
            )
        }
        var body = ""
        var rawBody = ByteArray(0)
        val clampedLen = contentLength.toInt()
        if (clampedLen > 0) {
            val buf = ByteArray(clampedLen)
            var read = 0
            while (read < clampedLen) {
                val n = input.read(buf, read, clampedLen - read)
                if (n <= 0) break
                read += n
            }
            rawBody = if (read == buf.size) buf else buf.copyOf(read)
            if (!contentType.startsWith("application/octet-stream", ignoreCase = true)) {
                body = String(rawBody, StandardCharsets.UTF_8)
            }
        }
        return HttpRequest(
            method, path, rawPath, contentType, body, rawBody,
            bodyTooLarge = false, cookieHeader = cookieHeader, authHeader = authHeader,
            queryPair = queryPair, hostHeader = hostHeader, originHeader = originHeader,
            secFetchSite = secFetchSite,
        )
    }

    private const val MAX_PROXY_RESPONSE_BYTES = 16 * 1024 * 1024

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal fun proxyToLocalServer(
        output: OutputStream,
        targetPort: Int,
        method: String,
        targetPath: String,
        contentType: String,
        bodyBytes: ByteArray,
    ) {
        val cleanTarget = if (targetPath.startsWith("/")) targetPath else "/$targetPath"
        var conn: HttpURLConnection? = null
        try {
            val url = URL("http://127.0.0.1:$targetPort$cleanTarget")
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 4000
                readTimeout = 45000
                requestMethod = method
                setRequestProperty("X-Kino-Proxy-Secret", ConfigTransferServer.INTERNAL_PROXY_SECRET)
                if (contentType.isNotEmpty()) setRequestProperty("Content-Type", contentType)
                if (method != "GET" && method != "HEAD") {
                    doOutput = true
                    setFixedLengthStreamingMode(bodyBytes.size)
                }
            }
            if (method != "GET" && method != "HEAD" && bodyBytes.isNotEmpty()) {
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            val respType = conn.contentType ?: "text/html; charset=utf-8"
            val stream = if (code >= 400) conn.errorStream ?: conn.inputStream else conn.inputStream
            val respBytes = if (stream == null) {
                ByteArray(0)
            } else {
                stream.use { readBoundedBytes(it, MAX_PROXY_RESPONSE_BYTES) } ?: run {
                    writeJson(output, 502, JSONObject().put("ok", false).put("error", "proxy_response_too_large"))
                    return
                }
            }
            writeResponse(output, code, respType, respBytes)
        } catch (_: Exception) {
            writeJson(output, 502, JSONObject().put("ok", false).put("error", "proxy_failed"))
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    internal fun writeJson(output: OutputStream, status: Int, json: JSONObject) {
        writeResponse(output, status, "application/json; charset=utf-8", json.toString().toByteArray(StandardCharsets.UTF_8))
    }

    internal fun writeResponse(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: String = "",
    ) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"
            500 -> "Internal Server Error"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            if (extraHeaders.isNotEmpty()) append(extraHeaders)
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) {
            var off = 0
            while (off < body.size) {
                val chunk = minOf(16384, body.size - off)
                output.write(body, off, chunk)
                off += chunk
            }
        }
        output.flush()
    }
}
