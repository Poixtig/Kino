// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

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
 * Authenticated encryption (`kino-bind-box-v1`) and QR URI codecs for LAN WebDAV
 * pairing between Kino clients. Uses pure HMAC-SHA256 subkey derivation, CTR-mode
 * keystream XOR, and Encrypt-then-MAC verification with constant-time tag checks.
 */
object WebdavBindCrypto {
    const val BIND_SCHEME_FRAGMENT: String = "kino-bind=v1"
    const val ALG: String = "kino-bind-box-v1"
    const val KEY_BYTES: Int = 32
    const val NONCE_BYTES: Int = 16

    private const val HMAC_ALGORITHM = "HmacSHA256"
    private const val TAG_BYTES = 32
    private const val ENC_DOMAIN = "kino-bind-v1-enc"
    private const val MAC_DOMAIN = "kino-bind-v1-mac"
    private const val MAC_PREFIX = "kino-bind-box-v1"

    private val SECURE_RNG = SecureRandom()
    private val BASE64URL_CHARS =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray()

    class ParsedBindTarget internal constructor(
        @JvmField val baseEndpointUrl: String,
        @JvmField val bindUrl: String,
        @JvmField val syncUrl: String,
        @JvmField val key: ByteArray,
    )

    @JvmStatic
    fun generateKey(): ByteArray = ByteArray(KEY_BYTES).also { SECURE_RNG.nextBytes(it) }

    @JvmStatic
    fun buildBindQrUrl(baseEndpointUrl: String?, key: ByteArray?): String {
        val base = baseEndpointUrl?.trim().orEmpty()
        require(base.isNotEmpty()) { "Missing baseEndpointUrl" }
        require(key != null && key.size == KEY_BYTES) { "Expected 32-byte key" }
        val withoutFragment = base.substringBefore('#')
        return "$withoutFragment#$BIND_SCHEME_FRAGMENT&k=${encodeBase64UrlNoPad(key)}"
    }

    @JvmStatic
    fun parseBindQrInput(rawInput: String?): ParsedBindTarget? {
        val trimmed = rawInput?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val extracted = if (trimmed.lowercase(Locale.ROOT).startsWith("kino://bind")) {
            parseCustomSchemeBind(trimmed)
        } else {
            parseFragmentBind(trimmed)
        } ?: return null

        val (rawEndpoint, encodedKey) = extracted
        if (rawEndpoint.isEmpty() || encodedKey.isEmpty()) return null

        val decodedKey = runCatching { decodeBase64Url(encodedKey) }.getOrNull() ?: return null
        if (decodedKey.size != KEY_BYTES) return null

        if (!isValidHttpEndpoint(rawEndpoint)) return null

        var cleanBase = rawEndpoint.trimEnd('/')
        cleanBase = when {
            cleanBase.endsWith("/bind") -> cleanBase.removeSuffix("/bind")
            cleanBase.endsWith("/sync") -> cleanBase.removeSuffix("/sync")
            else -> cleanBase
        }
        return ParsedBindTarget(
            baseEndpointUrl = cleanBase,
            bindUrl = "$cleanBase/bind",
            syncUrl = "$cleanBase/sync",
            key = decodedKey,
        )
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun sealJson(key: ByteArray?, payload: JSONObject?): String {
        requireNotNull(payload) { "Missing payload" }
        val nonce = ByteArray(NONCE_BYTES).also { SECURE_RNG.nextBytes(it) }
        return sealPlaintextWithNonce(key, nonce, payload.toString())
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun sealPlaintextWithNonce(key: ByteArray?, nonce: ByteArray?, plaintextJson: String?): String {
        require(key != null && key.size == KEY_BYTES) { "Expected 32-byte key" }
        require(nonce != null && nonce.size == NONCE_BYTES) { "Expected 16-byte nonce" }
        requireNotNull(plaintextJson) { "Missing plaintext" }

        val plaintextBytes = plaintextJson.toByteArray(Charsets.UTF_8)
        val encKey = hmacSha256(key, ENC_DOMAIN.toByteArray(Charsets.UTF_8))
        val macKey = hmacSha256(key, MAC_DOMAIN.toByteArray(Charsets.UTF_8))
        val ciphertext = applyHmacCtr(encKey, nonce, plaintextBytes)
        val macTag = computeEnvelopeMac(macKey, nonce, ciphertext)

        return JSONObject()
            .put("v", 1)
            .put("alg", ALG)
            .put("n", encodeBase64UrlNoPad(nonce))
            .put("c", encodeBase64UrlNoPad(ciphertext))
            .put("t", encodeBase64UrlNoPad(macTag))
            .toString()
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun openJson(key: ByteArray?, envelopeJson: String?): JSONObject =
        JSONObject(openPlaintext(key, envelopeJson))

    @JvmStatic
    @Throws(GeneralSecurityException::class, JSONException::class)
    fun openPlaintext(key: ByteArray?, envelopeJson: String?): String {
        if (key == null || key.size != KEY_BYTES) {
            throw GeneralSecurityException("Invalid bind key length")
        }
        if (envelopeJson.isNullOrBlank()) {
            throw GeneralSecurityException("Empty envelope")
        }

        val envelope = JSONObject(envelopeJson)
        if (envelope.optInt("v", 0) != 1 || envelope.optString("alg", "") != ALG) {
            throw GeneralSecurityException("Unsupported bind envelope version or algorithm")
        }

        val nonce = decodeBase64Url(envelope.optString("n", ""))
        val ciphertext = decodeBase64Url(envelope.optString("c", ""))
        val providedTag = decodeBase64Url(envelope.optString("t", ""))
        if (nonce.size != NONCE_BYTES || providedTag.size != TAG_BYTES) {
            throw GeneralSecurityException("Malformed bind envelope sizes")
        }

        val macKey = hmacSha256(key, MAC_DOMAIN.toByteArray(Charsets.UTF_8))
        val expectedTag = computeEnvelopeMac(macKey, nonce, ciphertext)
        if (!MessageDigest.isEqual(expectedTag, providedTag)) {
            throw GeneralSecurityException("Bind MAC verification failed")
        }

        val encKey = hmacSha256(key, ENC_DOMAIN.toByteArray(Charsets.UTF_8))
        val plaintext = applyHmacCtr(encKey, nonce, ciphertext)
        return String(plaintext, Charsets.UTF_8)
    }

    @JvmStatic
    @Throws(GeneralSecurityException::class)
    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(key, HMAC_ALGORITHM))
        return mac.doFinal(message)
    }

    @JvmStatic
    fun decodeKey(b64Url: String?): ByteArray {
        val bytes = decodeBase64Url(b64Url)
        require(bytes.size == KEY_BYTES) { "Expected 32-byte key" }
        return bytes
    }

    @JvmStatic
    fun encodeKey(key: ByteArray?): String = encodeBase64UrlNoPad(key)

    @JvmStatic
    fun encodeBase64UrlNoPad(data: ByteArray?): String {
        if (data == null || data.isEmpty()) return ""
        val out = StringBuilder((data.size * 4 + 2) / 3)
        var offset = 0
        while (offset < data.size) {
            val b0 = data[offset++].toInt() and 0xff
            val hasB1 = offset < data.size
            val b1 = if (hasB1) data[offset++].toInt() and 0xff else 0
            val hasB2 = offset < data.size
            val b2 = if (hasB2) data[offset++].toInt() and 0xff else 0

            out.append(BASE64URL_CHARS[b0 ushr 2])
            out.append(BASE64URL_CHARS[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            if (hasB1) {
                out.append(BASE64URL_CHARS[((b1 and 0x0f) shl 2) or (b2 ushr 6)])
            }
            if (hasB2) {
                out.append(BASE64URL_CHARS[b2 and 0x3f])
            }
        }
        return out.toString()
    }

    @JvmStatic
    fun decodeBase64Url(text: String?): ByteArray {
        requireNotNull(text) { "null base64url" }
        val clean = text.trim().trimEnd('=')
        if (clean.isEmpty()) return ByteArray(0)
        require((clean.length and 3) != 1) { "Invalid base64url length" }

        val output = ByteArray((clean.length * 3) / 4)
        var readIdx = 0
        var writeIdx = 0
        while (readIdx < clean.length) {
            val v0 = decodeBase64Char(clean[readIdx++])
            val v1 = decodeBase64Char(clean[readIdx++])
            val v2 = if (readIdx < clean.length) decodeBase64Char(clean[readIdx++]) else -1
            val v3 = if (readIdx < clean.length) decodeBase64Char(clean[readIdx++]) else -1

            output[writeIdx++] = ((v0 shl 2) or (v1 ushr 4)).toByte()
            if (v2 >= 0) {
                output[writeIdx++] = (((v1 and 0x0f) shl 4) or (v2 ushr 2)).toByte()
                if (v3 >= 0) {
                    output[writeIdx++] = (((v2 and 0x03) shl 6) or v3).toByte()
                }
            }
        }
        return output
    }

    private fun parseCustomSchemeBind(uriText: String): Pair<String, String>? {
        val queryStart = uriText.indexOf('?')
        if (queryStart < 0) return null
        val query = uriText.substring(queryStart + 1).substringBefore('#')
        var endpoint = ""
        var key = ""
        for (segment in query.split('&')) {
            val pair = segment.split('=', limit = 2)
            if (pair.size != 2) continue
            when (safeUrlDecode(pair[0])) {
                "u" -> endpoint = safeUrlDecode(pair[1]).trim()
                "k" -> key = safeUrlDecode(pair[1]).trim()
            }
        }
        return endpoint to key
    }

    private fun parseFragmentBind(uriText: String): Pair<String, String>? {
        val hashIdx = uriText.indexOf('#')
        if (hashIdx < 0) return null
        val endpoint = uriText.substring(0, hashIdx).trim()
        val fragment = uriText.substring(hashIdx + 1).trim()
        var key = ""
        for (segment in fragment.split('&')) {
            val pair = segment.split('=', limit = 2)
            if (pair.size == 2 && pair[0] == "k") {
                key = safeUrlDecode(pair[1]).trim()
            }
        }
        return endpoint to key
    }

    private fun isValidHttpEndpoint(url: String): Boolean {
        return try {
            val uri = URI.create(url)
            val scheme = uri.scheme
            val validScheme = "http".equals(scheme, ignoreCase = true) ||
                "https".equals(scheme, ignoreCase = true)
            validScheme && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    @Throws(GeneralSecurityException::class)
    private fun computeEnvelopeMac(macKey: ByteArray, nonce: ByteArray, ciphertext: ByteArray): ByteArray {
        val prefix = MAC_PREFIX.toByteArray(Charsets.UTF_8)
        val macInput = ByteArray(prefix.size + nonce.size + ciphertext.size)
        System.arraycopy(prefix, 0, macInput, 0, prefix.size)
        System.arraycopy(nonce, 0, macInput, prefix.size, nonce.size)
        System.arraycopy(ciphertext, 0, macInput, prefix.size + nonce.size, ciphertext.size)
        return hmacSha256(macKey, macInput)
    }

    @Throws(GeneralSecurityException::class)
    private fun applyHmacCtr(encKey: ByteArray, nonce: ByteArray, input: ByteArray): ByteArray {
        val output = ByteArray(input.size)
        val counterBlock = ByteArray(nonce.size + 4)
        System.arraycopy(nonce, 0, counterBlock, 0, nonce.size)

        var pos = 0
        var blockIndex = 0
        while (pos < input.size) {
            counterBlock[nonce.size] = ((blockIndex ushr 24) and 0xff).toByte()
            counterBlock[nonce.size + 1] = ((blockIndex ushr 16) and 0xff).toByte()
            counterBlock[nonce.size + 2] = ((blockIndex ushr 8) and 0xff).toByte()
            counterBlock[nonce.size + 3] = (blockIndex and 0xff).toByte()

            val keystream = hmacSha256(encKey, counterBlock)
            val chunk = min(keystream.size, input.size - pos)
            for (i in 0 until chunk) {
                output[pos + i] = (input[pos + i].toInt() xor keystream[i].toInt()).toByte()
            }
            pos += chunk
            blockIndex++
        }
        return output
    }

    private fun decodeBase64Char(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch - 'A'
        in 'a'..'z' -> ch - 'a' + 26
        in '0'..'9' -> ch - '0' + 52
        '-', '+' -> 62
        '_', '/' -> 63
        else -> throw IllegalArgumentException("Invalid base64url char: $ch")
    }

    private fun safeUrlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
