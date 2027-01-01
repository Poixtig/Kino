/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.GZIPInputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * TVBox configuration payload unwrapper (GZIP, JPEG/PNG/GIF/WebP/BMP stego '**' Base64, '2423'
 * AES-CBC hex, and raw Base64 layers) extracted from [Cms].
 */
object KinoConfigUnwrapper {
    private val UTF8: Charset = Charset.forName("UTF-8")
    private val UTF16_LE: Charset = Charset.forName("UTF-16LE")
    private val UTF16_BE: Charset = Charset.forName("UTF-16BE")
    private val US_ASCII: Charset = Charset.forName("US-ASCII")
    private val ISO_8859_1: Charset = Charset.forName("ISO-8859-1")
    private val LINE_STREAM_PREFIXES = arrayOf(
        "http://", "https://", "rtmp://", "rtmps://", "rtsp://", "mms://", "proxy://"
    )

    private fun hasLineStreamEntry(text: String): Boolean {
        if (!text.contains("://")) return false
        var start = 0
        val len = text.length
        while (start < len) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = len
            val lineEnd = if (end > start && text[end - 1] == '\r') end - 1 else end
            val comma = text.indexOf(',', start)
            if (comma > start && comma < lineEnd && (comma - start) <= 64) {
                val afterComma = comma + 1
                for (prefix in LINE_STREAM_PREFIXES) {
                    if (text.regionMatches(afterComma, prefix, 0, prefix.length, ignoreCase = false)) {
                        return true
                    }
                }
            }
            start = end + 1
        }
        return false
    }
    private val BOM_PREFIX_REGEX = Regex("^\\uFEFF")
    private val WHITESPACE_REGEX = Regex("\\s+")

    @JvmStatic
    @Throws(IOException::class)
    fun gunzipIfNeeded(bytes: ByteArray?): ByteArray? {
        if (bytes != null
            && bytes.size >= 2
            && (bytes[0].toInt() and 0xff) == 0x1f
            && (bytes[1].toInt() and 0xff) == 0x8b
        ) {
            GZIPInputStream(ByteArrayInputStream(bytes)).use { gis ->
                ByteArrayOutputStream().use { bos ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = gis.read(buf)
                        if (n == -1) break
                        if (bos.size() + n > Cms.MAX_JSON) {
                            throw IOException("解压后内容超过大小限制")
                        }
                        bos.write(buf, 0, n)
                    }
                    return bos.toByteArray()
                }
            }
        }
        return bytes
    }

    private fun looksLikeConfigPayload(s: String?): Boolean {
        if (s == null) return false
        val t = s.trim().replaceFirst(BOM_PREFIX_REGEX, "")
        return t.startsWith("{")
            || t.startsWith("[")
            || t.startsWith("//")
            || t.startsWith("/*")
            || t.startsWith("#EXTM3U")
            || t.contains("#EXTINF:")
            || t.contains(",#genre#")
            || hasLineStreamEntry(t)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun document(rawBytes: ByteArray): String {
        val bytes = gunzipIfNeeded(rawBytes) ?: rawBytes
        if (bytes.size >= 2
            && (bytes[0].toInt() and 255) == 255
            && (bytes[1].toInt() and 255) == 216
        ) {
            var end = -1
            for (i in 2 until bytes.size - 1) {
                if ((bytes[i].toInt() and 255) == 255 && (bytes[i + 1].toInt() and 255) == 217) {
                    end = i + 2
                    break
                }
            }
            var marker = -1
            if (end >= 0) {
                val lim = minOf(bytes.size - 1, end + 128)
                for (i in end until lim) {
                    if (bytes[i] == '*'.code.toByte() && bytes[i + 1] == '*'.code.toByte()) {
                        marker = i + 2
                        break
                    }
                }
            }
            if (marker < 0) {
                for (i in bytes.size - 2 downTo 2) {
                    if (bytes[i] == '*'.code.toByte() && bytes[i + 1] == '*'.code.toByte()) {
                        marker = i + 2
                        break
                    }
                }
            }
            if (marker < 0) throw IOException("配置图片中没有受支持的 JSON 载荷")
            return unwrapConfigPayload(decodeBase64Range(bytes, marker, bytes.size))
        }
        val isBinaryImage =
            (bytes.size >= 4
                && (bytes[0].toInt() and 0xff) == 0x89
                && bytes[1] == 'P'.code.toByte()
                && bytes[2] == 'N'.code.toByte()
                && bytes[3] == 'G'.code.toByte())
                || (bytes.size >= 4
                && bytes[0] == 'G'.code.toByte()
                && bytes[1] == 'I'.code.toByte()
                && bytes[2] == 'F'.code.toByte()
                && bytes[3] == '8'.code.toByte())
                || (bytes.size >= 12
                && bytes[0] == 'R'.code.toByte()
                && bytes[1] == 'I'.code.toByte()
                && bytes[2] == 'F'.code.toByte()
                && bytes[3] == 'F'.code.toByte()
                && bytes[8] == 'W'.code.toByte()
                && bytes[9] == 'E'.code.toByte()
                && bytes[10] == 'B'.code.toByte()
                && bytes[11] == 'P'.code.toByte())
                || (bytes.size >= 2
                && bytes[0] == 'B'.code.toByte()
                && bytes[1] == 'M'.code.toByte())
        if (isBinaryImage) {
            for (i in bytes.size - 2 downTo 2) {
                if (bytes[i] == '*'.code.toByte() && bytes[i + 1] == '*'.code.toByte()) {
                    val decoded = unwrapConfigPayload(decodeBase64Range(bytes, i + 2, bytes.size))
                    if (looksLikeConfigPayload(decoded)) return decoded
                    break
                }
            }
        }
        val text =
            if (bytes.size >= 3
                && (bytes[0].toInt() and 255) == 0xEF
                && (bytes[1].toInt() and 255) == 0xBB
                && (bytes[2].toInt() and 255) == 0xBF
            ) {
                String(bytes, 3, bytes.size - 3, UTF8)
            } else if (bytes.size >= 2
                && (bytes[0].toInt() and 255) == 255
                && (bytes[1].toInt() and 255) == 254
            ) {
                String(bytes, 2, bytes.size - 2, UTF16_LE)
            } else if (bytes.size >= 2
                && (bytes[0].toInt() and 255) == 254
                && (bytes[1].toInt() and 255) == 255
            ) {
                String(bytes, 2, bytes.size - 2, UTF16_BE)
            } else {
                String(bytes, UTF8)
            }
        val trimmed = text.trim().replaceFirst(BOM_PREFIX_REGEX, "")
        if (Cms.looksLikeJsSpider(trimmed, "") || Cms.looksLikePySpider(trimmed, "")) return text
        return unwrapConfigPayload(text)
    }

    @JvmStatic
    fun unwrapConfigPayload(text: String?): String {
        if (text.isNullOrEmpty()) return text ?: ""
        var current: String = text
        for (pass in 0 until 3) {
            val trimmed = current.trim().replaceFirst(BOM_PREFIX_REGEX, "")
            if (trimmed.isEmpty()
                || trimmed.startsWith("{")
                || trimmed.startsWith("[")
                || trimmed.startsWith("/")
                || trimmed.startsWith("<")
            ) {
                return current
            }
            var changed = false
            val star = trimmed.lastIndexOf("**")
            if (star >= 0 && star + 2 < trimmed.length) {
                try {
                    val sub = trimmed.substring(star + 2).toByteArray(US_ASCII)
                    val decoded = decodeBase64Range(sub, 0, sub.size)
                    if (decoded != current
                        && (looksLikeConfigPayload(decoded)
                            || decoded.trim().replace(WHITESPACE_REGEX, "").startsWith("2423"))
                    ) {
                        current = decoded
                        changed = true
                    }
                } catch (_: Exception) {
                }
            }
            if (!changed) {
                val compactHex = trimmed.replace(WHITESPACE_REGEX, "")
                if (compactHex.startsWith("2423")
                    && compactHex.length > 36
                    && compactHex.length % 2 == 0
                ) {
                    try {
                        val decrypted = decryptHexAes(compactHex)
                        if (decrypted != null
                            && decrypted != current
                            && looksLikeConfigPayload(decrypted)
                        ) {
                            current = decrypted
                            changed = true
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            if (!changed && trimmed.regionMatches(0, "base64://", 0, 9, ignoreCase = true)) {
                try {
                    val sub = trimmed.substring(9).toByteArray(US_ASCII)
                    val decoded = decodeBase64Range(sub, 0, sub.size)
                    if (decoded != current
                        && (looksLikeConfigPayload(decoded)
                            || decoded.trim().replace(WHITESPACE_REGEX, "").startsWith("2423"))
                    ) {
                        current = decoded
                        changed = true
                    }
                } catch (_: Exception) {
                }
            }
            if (!changed
                && (trimmed.startsWith("eyJ")
                    || (trimmed.length >= 32 && !trimmed.contains(" ")))
            ) {
                try {
                    val sub = trimmed.toByteArray(US_ASCII)
                    val decoded = decodeBase64Range(sub, 0, sub.size)
                    if (decoded != current
                        && (looksLikeConfigPayload(decoded)
                            || decoded.trim().replace(WHITESPACE_REGEX, "").startsWith("2423"))
                    ) {
                        current = decoded
                        changed = true
                    }
                } catch (_: Exception) {
                }
            }
            if (!changed) break
        }
        return current
    }

    @JvmStatic
    fun isRetryableUaStatus(status: Int): Boolean {
        return status == 403
            || status == 406
            || status == 412
            || status == 418
            || status == 429
            || status == 503
    }

    @JvmStatic
    @Throws(IOException::class)
    fun withoutCommentsFast(source: String?): String {
        if (source.isNullOrEmpty()) return source ?: ""
        val nativeClean =
            com.poixtig.kino.media.KinoConfigNativeBridge.tryStripJsonComments(source)
        if (nativeClean != null) return nativeClean
        return Cms.withoutComments(source)
    }

    @Throws(IOException::class)
    private fun decodeBase64Range(bytes: ByteArray, start: Int, end: Int): String {
        val nativeDecoded =
            com.poixtig.kino.media.KinoConfigNativeBridge.tryDecodeBase64Range(
                bytes, start, end, Cms.MAX_JSON
            )
        if (nativeDecoded != null) return nativeDecoded
        val decoded = ByteArrayOutputStream()
        var bits = 0
        var count = 0
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in start until end) {
            var ch = (bytes[i].toInt() and 255).toChar()
            if (ch == '=') break
            if (Character.isWhitespace(ch)) continue
            if (ch == '-') ch = '+' else if (ch == '_') ch = '/'
            val v = alphabet.indexOf(ch)
            if (v < 0) throw IOException("配置图片中的 Base64 格式不受支持")
            bits = (bits shl 6) or v
            count += 6
            if (count >= 8) {
                count -= 8
                if (decoded.size() >= Cms.MAX_JSON) {
                    throw IOException("配置 Base64 载荷超过最大限制")
                }
                decoded.write((bits shr count) and 255)
            }
        }
        return String(decoded.toByteArray(), UTF8)
    }

    @Throws(Exception::class)
    private fun decryptHexAes(hex: String): String? {
        val raw = ByteArray(hex.length / 2)
        for (i in raw.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            raw[i] = ((hi shl 4) or lo).toByte()
        }
        val ascii = String(raw, ISO_8859_1)
        val endKey = ascii.indexOf("#$")
        if (!ascii.startsWith("$#") || endKey < 2 || ascii.length < endKey + 2 + 16) return null
        val keyPart = ascii.substring(2, endKey)
        val ivPart = ascii.substring(ascii.length - 13)
        val keyBytes = pad16(keyPart)
        val ivBytes = pad16(ivPart)
        val cipherLen = raw.size - (endKey + 2) - 13
        if (cipherLen <= 0 || cipherLen % 16 != 0) return null
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(keyBytes, "AES"),
            IvParameterSpec(ivBytes),
        )
        val out = cipher.doFinal(raw, endKey + 2, cipherLen)
        return String(out, UTF8)
    }

    private fun pad16(s: String): ByteArray {
        val sb = StringBuilder(s)
        while (sb.length < 16) sb.append('0')
        return sb.substring(0, 16).toByteArray(UTF8)
    }
}
