// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Pure HTTP protocol parsing, response formatting, and danmaku stream decoding helpers extracted
 * from [LocalProxy].
 */
internal object LocalProxyHttpSupport {
    private val HEX_DIGITS = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'A', 'B', 'C', 'D', 'E', 'F',
    )

    @JvmStatic
    fun extractHeaderIgnoreCase(headersObj: Any?, targetKey: String?): String? {
        if (headersObj !is Map<*, *> || targetKey == null) return null
        for ((key, value) in headersObj.entries) {
            if (key != null && key.toString().equals(targetKey, ignoreCase = true) && value != null) {
                return value.toString()
            }
        }
        return null
    }

    @JvmStatic
    fun reasonPhrase(code: Int): String =
        when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            301 -> "Moved Permanently"
            302 -> "Found"
            303 -> "See Other"
            307 -> "Temporary Redirect"
            308 -> "Permanent Redirect"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            416 -> "Range Not Satisfiable"
            502 -> "Bad Gateway"
            else -> "Response"
        }

    @JvmStatic
    fun parseContentRange(contentRange: String?): LongArray? {
        if (contentRange == null) return null
        val s = contentRange.trim()
        if (!s.regionMatches(0, "bytes ", 0, 6, ignoreCase = true)) return null
        val slash = s.indexOf('/')
        val rangePart = (if (slash > 6) s.substring(6, slash) else s.substring(6)).trim()
        val totalPart = if (slash > 6) s.substring(slash + 1).trim() else "*"
        val dash = rangePart.indexOf('-')
        if (dash <= 0 || dash >= rangePart.length - 1) return null
        return try {
            val start = rangePart.substring(0, dash).trim().toLong()
            val end = rangePart.substring(dash + 1).trim().toLong()
            val total = if (totalPart == "*") -1L else totalPart.toLong()
            if (end >= start && start >= 0L) longArrayOf(start, end, total) else null
        } catch (_: NumberFormatException) {
            null
        }
    }

    @JvmStatic
    fun parseClientRequestedEnd(rangeHeader: String?): Long {
        if (rangeHeader == null) return -1L
        val s = rangeHeader.trim()
        if (!s.regionMatches(0, "bytes=", 0, 6, ignoreCase = true)) return -1L
        val dash = s.indexOf('-', 6)
        if (dash < 0 || dash >= s.length - 1) return -1L
        var endPart = s.substring(dash + 1).trim()
        val comma = endPart.indexOf(',')
        if (comma >= 0) endPart = endPart.substring(0, comma).trim()
        if (endPart.isEmpty()) return -1L
        return try {
            endPart.toLong()
        } catch (_: NumberFormatException) {
            -1L
        }
    }

    @JvmStatic
    fun encodeDanmakuUrl(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val sanitized = ProxyAddress.sanitizePathAndQuery(raw.trim())
        val schemeEnd = sanitized.indexOf("://")
        if (schemeEnd < 0) return sanitized
        val pathStart = sanitized.indexOf('/', schemeEnd + 3)
        if (pathStart < 0) return sanitized
        val prefix = sanitized.substring(0, pathStart)
        val tail = sanitized.substring(pathStart)
        val sb = StringBuilder(sanitized.length + 16)
        sb.append(prefix)
        var i = 0
        while (i < tail.length) {
            val cp = tail.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (cp in 0x21..0x7F) {
                sb.append(cp.toChar())
            } else {
                val utf8 = tail.substring(i, i + charCount).toByteArray(StandardCharsets.UTF_8)
                for (b in utf8) {
                    val v = b.toInt() and 0xFF
                    sb.append('%')
                    sb.append(HEX_DIGITS[v ushr 4])
                    sb.append(HEX_DIGITS[v and 0x0F])
                }
            }
            i += charCount
        }
        return sb.toString()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decodeDanmakuResponseStream(rawStream: InputStream?, encoding: String?): String {
        if (rawStream == null) return ""
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        while (true) {
            val read = rawStream.read(chunk)
            if (read == -1) break
            total += read
            if (total > 8 * 1024 * 1024) throw IOException("弹幕文件过大")
            buffer.write(chunk, 0, read)
        }
        val bytes = buffer.toByteArray()
        if (bytes.isEmpty()) return ""
        val enc = encoding?.lowercase(Locale.ROOT) ?: ""
        if (enc.contains("gzip") ||
            (bytes.size >= 2 && (bytes[0].toInt() and 0xFF) == 0x1F && (bytes[1].toInt() and 0xFF) == 0x8B)
        ) {
            try {
                GZIPInputStream(ByteArrayInputStream(bytes)).use { gz ->
                    return Cms.read(gz, 8 * 1024 * 1024)
                }
            } catch (_: Exception) {
            }
        }
        var firstNonSpace: Byte = 0
        for (b in bytes) {
            val c = b.toInt().toChar()
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n') {
                firstNonSpace = b
                break
            }
        }
        val firstChar = firstNonSpace.toInt().toChar()
        if (enc.contains("deflate") || (firstChar != '<' && firstChar != '{' && firstChar != '[')) {
            for (nowrap in booleanArrayOf(true, false)) {
                // Explicitly release native zlib z_stream: InflaterInputStream does NOT call
                // inflater.end() when constructed with a caller-owned Inflater instance.
                val inflater = Inflater(nowrap)
                try {
                    InflaterInputStream(ByteArrayInputStream(bytes), inflater).use { inf ->
                        val inflated = Cms.read(inf, 8 * 1024 * 1024)
                        val trimmed = inflated.trim()
                        if (trimmed.startsWith("<") ||
                            trimmed.startsWith("{") ||
                            trimmed.startsWith("[")
                        ) {
                            return inflated
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    inflater.end()
                }
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun tryDirectDanmuFallback(rawUrl: String?): ByteArray? {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null
        val candidate = rawUrl.trim()
        if (!Cms.isHttp(candidate)) return null
        return try {
            val u = URL(encodeDanmakuUrl(candidate))
            if (LocalProxy.loopbackHost(u.host)) {
                return null
            }
            val conn = ProxyAddress.openHttpConnection(u)
            try {
                conn.connectTimeout = 8000
                conn.readTimeout = 12000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT)
                conn.setRequestProperty("Accept", "*/*")
                conn.setRequestProperty("Accept-Encoding", "gzip, deflate")
                val status = conn.responseCode
                if (status !in 200..299) {
                    return null
                }
                val text =
                    conn.inputStream.use { input ->
                        decodeDanmakuResponseStream(input, conn.contentEncoding)
                    }
                val trimmed = text.trim()
                val looksLikeDanmaku =
                    trimmed.startsWith("<?xml") ||
                        trimmed.startsWith("<i") ||
                        trimmed.startsWith("<d ") ||
                        trimmed.startsWith("<danmaku") ||
                        trimmed.startsWith("{") ||
                        trimmed.startsWith("[")
                if (looksLikeDanmaku && trimmed.isNotEmpty()) {
                    text.toByteArray(StandardCharsets.UTF_8)
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun safe(s: String?): Boolean = s != null && s.indexOf('\r') < 0 && s.indexOf('\n') < 0

    @JvmStatic
    @Throws(IOException::class)
    fun simple(o: OutputStream, status: Int, message: String?) {
        val b = (message ?: "").toByteArray(StandardCharsets.UTF_8)
        val header =
            "HTTP/1.1 $status ${reasonPhrase(status)}\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Connection: close\r\n" +
                "Content-Length: ${b.size}\r\n\r\n"
        o.write(header.toByteArray(StandardCharsets.US_ASCII))
        o.write(b)
        o.flush()
    }
}
