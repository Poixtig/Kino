// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Collections
import java.util.LinkedHashSet
import java.util.Locale

/**
 * Pure RFC 4648 Base64/Base64url, SHA-256 signature, origin normalization,
 * percent encoding/decoding, Retry-After parsing, and XML text helpers extracted
 * from [DandanplayProvider].
 */
internal object KinoDandanplayCodecAndUrlSupport {

    private val B64_STD =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()
    private val B64_URL =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()
    private val B64_URL_DEC = IntArray(128) { -1 }.apply {
        for (i in B64_URL.indices) {
            this[B64_URL[i].code] = i
        }
    }

    @JvmStatic
    fun base64UrlEncodeNoPad(input: ByteArray?): String = encodeBase64(input, B64_URL, false)

    @JvmStatic
    fun base64Encode(input: ByteArray?): String = encodeBase64(input, B64_STD, true)

    private fun encodeBase64(input: ByteArray?, alphabet: CharArray, pad: Boolean): String {
        if (input == null || input.isEmpty()) return ""
        val out = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i++].toInt() and 0xFF
            val hasB1 = i < input.size
            val b1 = if (hasB1) input[i++].toInt() and 0xFF else 0
            val hasB2 = i < input.size
            val b2 = if (hasB2) input[i++].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            out.append(alphabet[(triple ushr 18) and 0x3F])
            out.append(alphabet[(triple ushr 12) and 0x3F])
            if (hasB1) {
                out.append(alphabet[(triple ushr 6) and 0x3F])
            } else if (pad) {
                out.append('=')
            }
            if (hasB2) {
                out.append(alphabet[triple and 0x3F])
            } else if (pad) {
                out.append('=')
            }
        }
        return out.toString()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun base64UrlDecode(encoded: String?): ByteArray {
        if (encoded.isNullOrEmpty()) return ByteArray(0)
        val len = encoded.length
        val rem = len % 4
        if (rem == 1) {
            throw IOException("Invalid base64url length")
        }
        val outLen = (len / 4) * 3 + if (rem == 2) 1 else if (rem == 3) 2 else 0
        val out = ByteArray(outLen)
        var outPos = 0
        var i = 0
        while (i < len) {
            val c0 = decodeB64UrlChar(encoded[i++])
            val c1 = decodeB64UrlChar(encoded[i++])
            val c2 = if (i < len) decodeB64UrlChar(encoded[i++]) else -1
            val c3 = if (i < len) decodeB64UrlChar(encoded[i++]) else -1
            out[outPos++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            if (c2 >= 0 && outPos < outLen) {
                out[outPos++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
            }
            if (c3 >= 0 && outPos < outLen) {
                out[outPos++] = (((c2 and 0x03) shl 6) or c3).toByte()
            }
        }
        return out
    }

    @Throws(IOException::class)
    private fun decodeB64UrlChar(ch: Char): Int {
        val code = ch.code
        if (code >= 128 || B64_URL_DEC[code] < 0) {
            throw IOException("Invalid base64url character: $ch")
        }
        return B64_URL_DEC[code]
    }

    @JvmStatic
    fun sha256(input: ByteArray?): ByteArray {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.digest(input ?: ByteArray(0))
        } catch (e: NoSuchAlgorithmException) {
            throw IllegalStateException("SHA-256 unavailable", e)
        }
    }

    @JvmStatic
    fun computeOpenApiSignature(
        appId: String?,
        timestampSec: Long,
        urlPath: String?,
        appSecret: String?
    ): String {
        val path = if (urlPath.isNullOrEmpty()) "/" else urlPath
        val payload = "${appId}${timestampSec}${path}${appSecret}"
        return base64Encode(sha256(payload.toByteArray(StandardCharsets.UTF_8)))
    }

    @JvmStatic
    fun parseConfiguredOrigins(multilineUrls: String?, maxServers: Int): List<String> {
        if (multilineUrls == null || multilineUrls.trim().isEmpty()) {
            return Collections.emptyList()
        }
        val set = LinkedHashSet<String>()
        val lines = KinoScraperTextNormalizer.LINE_SPLIT_PAT.split(multilineUrls)
        for (line in lines) {
            if (set.size >= maxServers) break
            val normalized = normalizeOriginOrNull(line)
            if (normalized != null) {
                set.add(normalized)
            }
        }
        return Collections.unmodifiableList(ArrayList(set))
    }

    @JvmStatic
    fun normalizeOriginOrNull(raw: String?): String? {
        if (raw == null) return null
        var trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length - 1)
        }
        return try {
            val uri = URI.create(trimmed)
            val scheme = uri.scheme ?: return null
            val lowerScheme = scheme.lowercase(Locale.ROOT)
            if (lowerScheme != "http" && lowerScheme != "https") return null
            if (uri.rawUserInfo != null) return null
            if (uri.rawQuery != null || uri.rawFragment != null) return null
            val host = uri.host
            if (host.isNullOrEmpty()) return null
            val port = uri.port
            var path = uri.rawPath ?: ""
            while (path.endsWith("/")) {
                path = path.substring(0, path.length - 1)
            }
            val sb = StringBuilder()
            sb.append(lowerScheme).append("://").append(host.lowercase(Locale.ROOT))
            if (port != -1 &&
                !((lowerScheme == "http" && port == 80) ||
                    (lowerScheme == "https" && port == 443))
            ) {
                sb.append(':').append(port)
            }
            sb.append(path)
            sb.toString()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @JvmStatic
    fun percentEncode(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if ((v in 'A'.code..'Z'.code) ||
                (v in 'a'.code..'z'.code) ||
                (v in '0'.code..'9'.code) ||
                v == '-'.code ||
                v == '_'.code ||
                v == '.'.code ||
                v == '~'.code
            ) {
                sb.append(v.toChar())
            } else {
                sb.append('%')
                sb.append(Character.toUpperCase(Character.forDigit((v ushr 4) and 0xF, 16)))
                sb.append(Character.toUpperCase(Character.forDigit(v and 0xF, 16)))
            }
        }
        return sb.toString()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun percentDecode(encoded: String?): String {
        if (encoded.isNullOrEmpty()) return ""
        val out = ByteArrayOutputStream(encoded.length)
        val len = encoded.length
        var i = 0
        while (i < len) {
            val ch = encoded[i]
            if (ch == '%') {
                if (i + 2 >= len) throw IOException("Truncated percent escape")
                val hi = Character.digit(encoded[i + 1], 16)
                val lo = Character.digit(encoded[i + 2], 16)
                if (hi < 0 || lo < 0) throw IOException("Invalid percent escape")
                out.write((hi shl 4) or lo)
                i += 2
            } else {
                val utf8 = ch.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(utf8, 0, utf8.size)
            }
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun parseRetryAfterMs(headerValue: String?, defaultRetryAfterMs: Long): Long {
        if (headerValue == null || headerValue.trim().isEmpty()) {
            return defaultRetryAfterMs
        }
        return try {
            val sec = headerValue.trim().toLong()
            if (sec > 0) minOf(60000L, sec * 1000L) else defaultRetryAfterMs
        } catch (_: NumberFormatException) {
            defaultRetryAfterMs
        }
    }

    @JvmStatic
    fun normalizeMode(mode: Int): Int = if (mode == 4 || mode == 5) mode else 1

    @JvmStatic
    fun stripIllegalXmlChars(s: String): String {
        val sb = StringBuilder(s.length)
        for (i in 0 until s.length) {
            val ch = s[i]
            val code = ch.code
            if (code == 0x9 ||
                code == 0xA ||
                code == 0xD ||
                (code in 0x20..0xD7FF) ||
                (code in 0xE000..0xFFFD)
            ) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun unescapeXml(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var s = raw.trim()
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            s = s.substring(9, s.length - 3)
        }
        return s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
    }
}
