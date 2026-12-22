// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

internal object KinoCatPawRelayHttpSupport {
    private const val MAX_REQUEST_BYTES = 32 * 1024
    private val RX_CRLF: Pattern = Pattern.compile("\r\n")

    @JvmStatic
    @Throws(IOException::class)
    fun readHttpRequest(input: InputStream): ByteArray? {
        val buf = ByteArrayOutputStream()
        var headerEnd = -1
        var contentLength = 0
        val chunk = ByteArray(1024)
        while (buf.size() < MAX_REQUEST_BYTES) {
            val read = input.read(chunk)
            if (read < 0) break
            buf.write(chunk, 0, read)
            val cur = buf.toByteArray()
            if (headerEnd < 0) {
                headerEnd = findHeaderEnd(cur)
                if (headerEnd >= 0) {
                    val hdrs = String(cur, 0, headerEnd, StandardCharsets.ISO_8859_1)
                    contentLength = parseContentLength(hdrs)
                    if (contentLength < 0 || headerEnd + contentLength > MAX_REQUEST_BYTES) {
                        return null
                    }
                }
            }
            if (headerEnd >= 0 && cur.size >= headerEnd + contentLength) {
                return cur
            }
        }
        return if (buf.size() > 0 && buf.size() <= MAX_REQUEST_BYTES) buf.toByteArray() else null
    }

    @JvmStatic
    fun isAllowedRelayHost(rawReq: ByteArray?, lanIp: String?, relayPort: Int): Boolean {
        if (rawReq == null || lanIp == null) return false
        val headerEnd = findHeaderEnd(rawReq)
        if (headerEnd < 0) return false
        val hdrStr = String(rawReq, 0, headerEnd, StandardCharsets.ISO_8859_1)
        var hostVal: String? = null
        val lines = RX_CRLF.split(hdrStr)
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.lowercase(Locale.ROOT).startsWith("host:")) {
                hostVal = line.substring("host:".length).trim()
                break
            }
        }
        if (hostVal.isNullOrEmpty()) return false
        return hostVal.equals("$lanIp:$relayPort", ignoreCase = true) ||
            hostVal.equals(lanIp, ignoreCase = true)
    }

    @JvmStatic
    fun isAllowedRelayOrigin(rawReq: ByteArray?, lanIp: String?, relayPort: Int): Boolean {
        if (rawReq == null || lanIp == null) return false
        val headerEnd = findHeaderEnd(rawReq)
        if (headerEnd < 0) return false
        val hdrStr = String(rawReq, 0, headerEnd, StandardCharsets.ISO_8859_1)
        val lines = RX_CRLF.split(hdrStr)
        var originVal: String? = null
        var secFetchSite: String? = null
        for (i in 1 until lines.size) {
            val line = lines[i]
            val lower = line.lowercase(Locale.ROOT)
            if (lower.startsWith("origin:")) {
                originVal = line.substring("origin:".length).trim()
            } else if (lower.startsWith("sec-fetch-site:")) {
                secFetchSite = line.substring("sec-fetch-site:".length).trim()
            }
        }
        if (!secFetchSite.isNullOrEmpty() &&
            !secFetchSite.equals("same-origin", ignoreCase = true) &&
            !secFetchSite.equals("none", ignoreCase = true)
        ) {
            return false
        }
        if (!originVal.isNullOrEmpty()) {
            val expectedPort = "http://$lanIp:$relayPort"
            val expectedBare = "http://$lanIp"
            if (!originVal.equals(expectedPort, ignoreCase = true) &&
                !(relayPort == 80 && originVal.equals(expectedBare, ignoreCase = true))
            ) {
                return false
            }
        }
        return true
    }

    @JvmStatic
    fun rewriteRequestHeaders(
        raw: ByteArray,
        targetHost: String,
        targetOrigin: String,
    ): ByteArray {
        val headerEnd = findHeaderEnd(raw)
        if (headerEnd < 0) return raw
        val hdrStr = String(raw, 0, headerEnd, StandardCharsets.ISO_8859_1)
        val lines = RX_CRLF.split(hdrStr)
        val out = StringBuilder()
        var hasHost = false
        var hasOrigin = false
        var hasConnection = false
        for (i in lines.indices) {
            val line = lines[i]
            if (line.isEmpty()) continue
            val lower = line.lowercase(Locale.ROOT)
            if (i > 0 && lower.startsWith("host:")) {
                out.append("Host: ").append(targetHost).append("\r\n")
                hasHost = true
            } else if (i > 0 && lower.startsWith("origin:")) {
                out.append("Origin: ").append(targetOrigin).append("\r\n")
                hasOrigin = true
            } else if (i > 0 && lower.startsWith("connection:")) {
                out.append("Connection: close\r\n")
                hasConnection = true
            } else {
                out.append(line).append("\r\n")
            }
        }
        if (!hasHost) out.append("Host: ").append(targetHost).append("\r\n")
        if (!hasOrigin) out.append("Origin: ").append(targetOrigin).append("\r\n")
        if (!hasConnection) out.append("Connection: close\r\n")
        out.append("\r\n")
        val newHdr = out.toString().toByteArray(StandardCharsets.ISO_8859_1)
        val bodyLen = raw.size - headerEnd
        val result = ByteArray(newHdr.size + bodyLen)
        System.arraycopy(newHdr, 0, result, 0, newHdr.size)
        if (bodyLen > 0) {
            System.arraycopy(raw, headerEnd, result, newHdr.size, bodyLen)
        }
        return result
    }

    @JvmStatic
    fun rewriteResponseHost(
        rawResp: ByteArray,
        localHostPort: String,
        lanHostPort: String,
    ): ByteArray {
        val headerEnd = findHeaderEnd(rawResp)
        if (headerEnd < 0) return rawResp
        val hdrStr = String(rawResp, 0, headerEnd, StandardCharsets.ISO_8859_1)
        var rewrittenHdr = hdrStr.replace(localHostPort, lanHostPort)
        val lowerHdr = rewrittenHdr.lowercase(Locale.ROOT)
        val isText =
            lowerHdr.contains("content-type: text/") ||
                lowerHdr.contains("application/json") ||
                lowerHdr.contains("application/javascript")
        val chunked = isChunkedTransferEncoding(lowerHdr)
        var bodyBytes = ByteArray(rawResp.size - headerEnd)
        System.arraycopy(rawResp, headerEnd, bodyBytes, 0, bodyBytes.size)
        if (isText && bodyBytes.isNotEmpty() && !lowerHdr.contains("content-encoding:")) {
            if (chunked) {
                val decoded = decodeChunkedBody(bodyBytes)
                if (decoded != null) {
                    val bodyStr = String(decoded, StandardCharsets.UTF_8)
                    if (bodyStr.contains(localHostPort)) {
                        val updated =
                            bodyStr
                                .replace(localHostPort, lanHostPort)
                                .toByteArray(StandardCharsets.UTF_8)
                        bodyBytes = encodeChunkedBody(updated)
                    }
                }
            } else {
                val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)
                if (bodyStr.contains(localHostPort)) {
                    bodyBytes =
                        bodyStr
                            .replace(localHostPort, lanHostPort)
                            .toByteArray(StandardCharsets.UTF_8)
                    rewrittenHdr = replaceContentLength(rewrittenHdr, bodyBytes.size)
                }
            }
        }
        val hdrBytes = rewrittenHdr.toByteArray(StandardCharsets.ISO_8859_1)
        val out = ByteArray(hdrBytes.size + bodyBytes.size)
        System.arraycopy(hdrBytes, 0, out, 0, hdrBytes.size)
        System.arraycopy(bodyBytes, 0, out, hdrBytes.size, bodyBytes.size)
        return out
    }

    private fun isChunkedTransferEncoding(lowerHdr: String): Boolean {
        for (line in RX_CRLF.split(lowerHdr)) {
            if (line.startsWith("transfer-encoding:") && line.contains("chunked")) {
                return true
            }
        }
        return false
    }

    private fun decodeChunkedBody(raw: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream()
        var pos = 0
        while (pos < raw.size) {
            var lineEnd = -1
            for (i in pos until raw.size - 1) {
                if (raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte()) {
                    lineEnd = i
                    break
                }
            }
            if (lineEnd < 0) return null
            var sizeLine = String(raw, pos, lineEnd - pos, StandardCharsets.ISO_8859_1).trim()
            val semi = sizeLine.indexOf(';')
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi).trim()
            if (sizeLine.isEmpty()) return null
            val chunkSize = sizeLine.toIntOrNull(16) ?: return null
            pos = lineEnd + 2
            if (chunkSize < 0) return null
            if (chunkSize == 0) return out.toByteArray()
            if (pos + chunkSize + 2 > raw.size) return null
            out.write(raw, pos, chunkSize)
            pos += chunkSize
            if (raw[pos] != '\r'.code.toByte() || raw[pos + 1] != '\n'.code.toByte()) return null
            pos += 2
        }
        return null
    }

    private fun encodeChunkedBody(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        try {
            if (body.isNotEmpty()) {
                out.write("${Integer.toHexString(body.size)}\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                out.write(body)
                out.write("\r\n".toByteArray(StandardCharsets.ISO_8859_1))
            }
            out.write("0\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
        } catch (_: IOException) {
        }
        return out.toByteArray()
    }

    private fun replaceContentLength(headers: String, newLen: Int): String {
        val lines = RX_CRLF.split(headers, -1)
        val sb = StringBuilder()
        for (i in lines.indices) {
            val line = lines[i]
            if (line.lowercase(Locale.ROOT).startsWith("content-length:")) {
                sb.append("Content-Length: ").append(newLen)
            } else {
                sb.append(line)
            }
            if (i + 1 < lines.size) sb.append("\r\n")
        }
        return sb.toString()
    }

    private fun findHeaderEnd(data: ByteArray): Int {
        for (i in 0..data.size - 4) {
            if (data[i] == '\r'.code.toByte() &&
                data[i + 1] == '\n'.code.toByte() &&
                data[i + 2] == '\r'.code.toByte() &&
                data[i + 3] == '\n'.code.toByte()
            ) {
                return i + 4
            }
        }
        return -1
    }

    private fun parseContentLength(hdrs: String): Int {
        for (line in RX_CRLF.split(hdrs)) {
            if (line.lowercase(Locale.ROOT).startsWith("content-length:")) {
                return line.substring("content-length:".length).trim().toIntOrNull() ?: -1
            }
        }
        return 0
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readAllBoundedOrNull(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readAllBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < maxBytes) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, minOf(n, maxBytes - out.size()))
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun safeClose(c: Closeable?) {
        if (c == null) return
        try {
            c.close()
        } catch (_: Throwable) {
        }
    }
}
