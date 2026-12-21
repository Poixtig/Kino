// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.source

import java.io.UnsupportedEncodingException
import java.net.URI
import java.net.URLDecoder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.min

/**
 * Pure HMAC-SHA256 authenticated encryption (`marco-bind-box-v1`) and QR URI codecs for
 * direct LAN WebDAV binding between mobile, TV, and desktop Marco Movie clients.
 *
 * Compatible with Android API 14+, standard JVM unit runners, Dart `package:crypto`, and
 * Swift `CryptoKit`.
 */
object WebdavBindCrypto {
    const val BIND_SCHEME_FRAGMENT: String = "marco-bind=v1"
    const val ALG: String = "marco-bind-box-v1"
    const val KEY_BYTES: Int = 32
    const val NONCE_BYTES: Int = 16
    private const val ENC_INFO = "marco-bind-v1-enc"
    private const val MAC_INFO = "marco-bind-v1-mac"
    private const val MAC_LABEL = "marco-bind-box-v1"
    private val RNG = SecureRandom()
    private val B64URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()

    class ParsedBindTarget internal constructor(
        @JvmField val baseEndpointUrl: String,
        @JvmField val bindUrl: String,
        @JvmField val syncUrl: String,
        @JvmField val key: ByteArray,
    )

    @JvmStatic
    fun generateKey(): ByteArray {
        val k = ByteArray(KEY_BYTES)
        RNG.nextBytes(k)
        return k
    }

    @JvmStatic
    fun buildBindQrUrl(baseEndpointUrl: String?, key: ByteArray?): String {
        if (baseEndpointUrl == null || baseEndpointUrl.trim().isEmpty()) {
            throw IllegalArgumentException("Missing baseEndpointUrl")
        }
        if (key == null || key.size != KEY_BYTES) {
            throw IllegalArgumentException("Expected 32-byte key")
        }
        var cleanBase = baseEndpointUrl.trim()
        val hashIdx = cleanBase.indexOf('#')
        if (hashIdx >= 0) {
            cleanBase = cleanBase.substring(0, hashIdx)
        }
        return "$cleanBase#$BIND_SCHEME_FRAGMENT&k=${encodeBase64UrlNoPad(key)}"
    }

    @JvmStatic
    fun parseBindQrInput(rawInput: String?): ParsedBindTarget? {
        if (rawInput == null) return null
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        var endpoint = ""
        var keyB64 = ""

        if (trimmed.lowercase(Locale.ROOT).startsWith("marcomovie://bind")) {
            val qIdx = trimmed.indexOf('?')
            if (qIdx < 0) return null
            var query = trimmed.substring(qIdx + 1)
            val hashIdx = query.indexOf('#')
            if (hashIdx >= 0) query = query.substring(0, hashIdx)
            for (part in query.split('&')) {
                val kv = part.split('=', limit = 2)
                if (kv.size != 2) continue
                val name = urlDecode(kv[0])
                val value = urlDecode(kv[1])
                if ("u" == name) endpoint = value.trim()
                else if ("k" == name) keyB64 = value.trim()
            }
        } else {
            val hashIdx = trimmed.indexOf('#')
            if (hashIdx < 0) return null
            endpoint = trimmed.substring(0, hashIdx).trim()
            val frag = trimmed.substring(hashIdx + 1).trim()
            for (part in frag.split('&')) {
                val kv = part.split('=', limit = 2)
                if (kv.size == 2 && "k" == kv[0]) {
                    keyB64 = urlDecode(kv[1]).trim()
                }
            }
        }

        if (endpoint.isEmpty() || keyB64.isEmpty()) return null
        val key = try {
            decodeBase64Url(keyB64)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (key.size != KEY_BYTES) return null

        try {
            val uri = URI.create(endpoint)
            val scheme = uri.scheme
            if (scheme == null ||
                (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true))
            ) {
                return null
            }
            if (uri.host == null || uri.host.trim().isEmpty()) {
                return null
            }
        } catch (_: Exception) {
            return null
        }

        var base = endpoint
        while (base.endsWith("/")) {
            base = base.substring(0, base.length - 1)
        }
        if (base.endsWith("/bind")) {
            base = base.substring(0, base.length - "/bind".length)
        } else if (base.endsWith("/sync")) {
            base = base.substring(0, base.length - "/sync".length)
        }
        return ParsedBindTarget(base, "$base/bind", "$base/sync", key)
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun sealJson(key: ByteArray?, payload: JSONObject?): String {
        if (payload == null) throw IllegalArgumentException("Missing payload")
        val nonce = ByteArray(NONCE_BYTES)
        RNG.nextBytes(nonce)
        return sealPlaintextWithNonce(key, nonce, payload.toString())
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun sealPlaintextWithNonce(key: ByteArray?, nonce: ByteArray?, plaintextJson: String?): String {
        if (key == null || key.size != KEY_BYTES) {
            throw IllegalArgumentException("Expected 32-byte key")
        }
        if (nonce == null || nonce.size != NONCE_BYTES) {
            throw IllegalArgumentException("Expected 16-byte nonce")
        }
        if (plaintextJson == null) throw IllegalArgumentException("Missing plaintext")
        val pt = utf8(plaintextJson)
        val encKey = hmacSha256(key, utf8(ENC_INFO))
        val macKey = hmacSha256(key, utf8(MAC_INFO))
        val ct = xorCtr(encKey, nonce, pt)
        val tag = computeTag(macKey, nonce, ct)

        val env = JSONObject()
        env.put("v", 1)
        env.put("alg", ALG)
        env.put("n", encodeBase64UrlNoPad(nonce))
        env.put("c", encodeBase64UrlNoPad(ct))
        env.put("t", encodeBase64UrlNoPad(tag))
        return env.toString()
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun openJson(key: ByteArray?, envelopeJson: String?): JSONObject {
        val raw = openPlaintext(key, envelopeJson)
        return JSONObject(raw)
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun openPlaintext(key: ByteArray?, envelopeJson: String?): String {
        if (key == null || key.size != KEY_BYTES) {
            throw GeneralSecurityException("Invalid bind key length")
        }
        if (envelopeJson == null || envelopeJson.trim().isEmpty()) {
            throw GeneralSecurityException("Empty envelope")
        }
        val env = JSONObject(envelopeJson)
        if (env.optInt("v", 0) != 1 || ALG != env.optString("alg", "")) {
            throw GeneralSecurityException("Unsupported bind envelope version or algorithm")
        }
        val nonce = decodeBase64Url(env.optString("n", ""))
        val ct = decodeBase64Url(env.optString("c", ""))
        val tag = decodeBase64Url(env.optString("t", ""))
        if (nonce.size != NONCE_BYTES || tag.size != 32) {
            throw GeneralSecurityException("Malformed bind envelope sizes")
        }
        val macKey = hmacSha256(key, utf8(MAC_INFO))
        val expectedTag = computeTag(macKey, nonce, ct)
        if (!MessageDigest.isEqual(expectedTag, tag)) {
            throw GeneralSecurityException("Bind MAC verification failed")
        }
        val encKey = hmacSha256(key, utf8(ENC_INFO))
        val pt = xorCtr(encKey, nonce, ct)
        return try {
            String(pt, charset("UTF-8"))
        } catch (impossible: UnsupportedEncodingException) {
            throw IllegalStateException(impossible)
        }
    }

    @Throws(GeneralSecurityException::class)
    private fun computeTag(macKey: ByteArray, nonce: ByteArray, ct: ByteArray): ByteArray {
        val label = utf8(MAC_LABEL)
        val input = ByteArray(label.size + nonce.size + ct.size)
        System.arraycopy(label, 0, input, 0, label.size)
        System.arraycopy(nonce, 0, input, label.size, nonce.size)
        System.arraycopy(ct, 0, input, label.size + nonce.size, ct.size)
        return hmacSha256(macKey, input)
    }

    @Throws(GeneralSecurityException::class)
    private fun xorCtr(encKey: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        val blockInput = ByteArray(nonce.size + 4)
        System.arraycopy(nonce, 0, blockInput, 0, nonce.size)
        var offset = 0
        var counter = 0
        while (offset < data.size) {
            blockInput[nonce.size] = ((counter ushr 24) and 0xff).toByte()
            blockInput[nonce.size + 1] = ((counter ushr 16) and 0xff).toByte()
            blockInput[nonce.size + 2] = ((counter ushr 8) and 0xff).toByte()
            blockInput[nonce.size + 3] = (counter and 0xff).toByte()
            val ks = hmacSha256(encKey, blockInput)
            val take = min(ks.size, data.size - offset)
            for (i in 0 until take) {
                out[offset + i] = (data[offset + i].toInt() xor ks[i].toInt()).toByte()
            }
            offset += take
            counter++
        }
        return out
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message)
    }

    @JvmStatic
    fun decodeKey(b64Url: String?): ByteArray {
        val raw = decodeBase64Url(b64Url)
        if (raw.size != KEY_BYTES) {
            throw IllegalArgumentException("Expected 32-byte key")
        }
        return raw
    }

    @JvmStatic
    fun encodeKey(key: ByteArray?): String = encodeBase64UrlNoPad(key)

    @JvmStatic
    fun encodeBase64UrlNoPad(data: ByteArray?): String {
        if (data == null) return ""
        val sb = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xff
            val b1 = if (i < data.size) (data[i++].toInt() and 0xff) else -1
            val b2 = if (i < data.size) (data[i++].toInt() and 0xff) else -1
            sb.append(B64URL_ALPHABET[b0 ushr 2])
            sb.append(B64URL_ALPHABET[((b0 and 0x03) shl 4) or (if (b1 >= 0) (b1 ushr 4) else 0)])
            if (b1 >= 0) {
                sb.append(B64URL_ALPHABET[((b1 and 0x0f) shl 2) or (if (b2 >= 0) (b2 ushr 6) else 0)])
            }
            if (b2 >= 0) {
                sb.append(B64URL_ALPHABET[b2 and 0x3f])
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun decodeBase64Url(text: String?): ByteArray {
        if (text == null) throw IllegalArgumentException("null base64url")
        var s = text.trim()
        while (s.endsWith("=")) {
            s = s.substring(0, s.length - 1)
        }
        val len = s.length
        if (len == 0) return ByteArray(0)
        if ((len and 3) == 1) throw IllegalArgumentException("Invalid base64url length")
        val outLen = (len * 3) / 4
        val out = ByteArray(outLen)
        var i = 0
        var j = 0
        while (i < len) {
            val c0 = b64Val(s[i++])
            val c1 = b64Val(s[i++])
            val c2 = if (i < len) b64Val(s[i++]) else -1
            val c3 = if (i < len) b64Val(s[i++]) else -1
            out[j++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
            if (c2 >= 0) {
                out[j++] = (((c1 and 0x0f) shl 4) or (c2 ushr 2)).toByte()
                if (c3 >= 0) {
                    out[j++] = (((c2 and 0x03) shl 6) or c3).toByte()
                }
            }
        }
        return out
    }

    private fun b64Val(c: Char): Int = when (c) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '-', '+' -> 62
        '_', '/' -> 63
        else -> throw IllegalArgumentException("Invalid base64url char: $c")
    }

    private fun urlDecode(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: UnsupportedEncodingException) {
        s
    }

    private fun utf8(s: String): ByteArray = try {
        s.toByteArray(charset("UTF-8"))
    } catch (impossible: UnsupportedEncodingException) {
        throw IllegalStateException(impossible)
    }
}
