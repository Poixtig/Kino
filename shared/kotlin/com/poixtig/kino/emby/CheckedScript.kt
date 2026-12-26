// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.emby

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

/**
 * Fetches and MD5-verifies sibling JavaScript/CommonJS script subscriptions
 * referenced via `.js.md5` or `.cjs.md5` checksum URLs.
 */
class CheckedScript private constructor(
    @JvmField val code: String,
    @JvmField val base: String,
) {
    private class VerificationException(message: String) : IOException(message)

    private data class FetchedPayload(val resolvedUri: URI, val bytes: ByteArray)

    companion object {
        private const val TOTAL_DEADLINE_NS = 25_000_000_000L
        private const val MAX_CONNECT_TIMEOUT_MS = 8_000
        private const val MAX_READ_TIMEOUT_MS = 10_000
        private const val MAX_REDIRECT_HOPS = 4
        private const val MAX_LOCATION_LENGTH = 8_192
        private const val MAX_CHECKSUM_BYTES = 1_024
        private const val MAX_BUNDLE_BYTES = 16 * 1024 * 1024
        private const val MAX_STANDALONE_BYTES = 2 * 1024 * 1024

        private val CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}]")
        private val BUNDLE_START_EXPORT = Pattern.compile(
            "\\b(?:module\\s{0,64}\\.\\s{0,64})?exports\\s{0,64}\\.\\s{0,64}start\\s{0,64}=(?!=)" +
                "|\\bmodule\\s{0,64}\\.\\s{0,64}exports\\s{0,64}=(?!=)\\s{0,64}\\{(?:[^{}]{0,1024},)?\\s{0,64}(?:start|'start'|\"start\")\\s{0,64}:",
        )

        private const val MD5_HEX = "[a-fA-F0-9]{32}"
        private val RAW_HEX_REGEX = Pattern.compile(MD5_HEX)
        private val GNU_CHECKSUM_REGEX = Pattern.compile("($MD5_HEX)[ \\t]+\\*?([^\\r\\n/]+)")
        private val BSD_CHECKSUM_REGEX = Pattern.compile("(?i)MD5[ \\t]*\\(([^()\\r\\n/]+)\\)[ \\t]*=[ \\t]*($MD5_HEX)")
        private const val JSON_FILE_FIELD = "\"file\"\\s*:\\s*\"([^\"\\\\/\\p{Cntrl}]+)\""
        private val JSON_CHECKSUM_REGEX = Pattern.compile(
            "\\{\\s*(?:$JSON_FILE_FIELD\\s*,\\s*)?\"(?:md5|MD5|hash|checksum)\"\\s*:\\s*\"($MD5_HEX)\"(?:\\s*,\\s*$JSON_FILE_FIELD)?\\s*\\}",
        )

        @JvmStatic
        fun matches(input: String?): Boolean {
            if (input.isNullOrEmpty()) return false
            return try {
                val lowerPath = URL(input).path.lowercase(Locale.US)
                lowerPath.endsWith(".js.md5") || lowerPath.endsWith(".cjs.md5")
            } catch (_: Exception) {
                false
            }
        }

        /** True when [input] points to a CatPaw/CatVod companion `index.config.js` or `.cjs` file. */
        @JvmStatic
        fun isConfigJs(input: String?): Boolean {
            if (input.isNullOrEmpty()) return false
            return try {
                val lowerPath = URL(input).path.lowercase(Locale.US)
                lowerPath.endsWith("/index.config.js") ||
                    lowerPath.endsWith("/index.config.cjs") ||
                    lowerPath == "index.config.js" ||
                    lowerPath == "index.config.cjs"
            } catch (_: Exception) {
                false
            }
        }

        /** True when [input] carries HTTP(S) userinfo credentials in its authority. */
        @JvmStatic
        fun hasCredentials(input: String?): Boolean {
            if (input == null) return false
            return try {
                val uri = URI(input.trim())
                val scheme = uri.scheme
                if (!"http".equals(scheme, ignoreCase = true) && !"https".equals(scheme, ignoreCase = true)) {
                    return false
                }
                !uri.rawUserInfo.isNullOrEmpty()
            } catch (_: Exception) {
                input.contains("://") && input.contains("@")
            }
        }

        /**
         * Produces sibling CatPaw bundle entry candidates for an `index.config.js` / `.cjs` URL,
         * retaining scheme, authority (including credentials), and query string.
         */
        @JvmStatic
        fun companionBundleCandidates(input: String?): Array<String> {
            if (input == null || !isConfigJs(input)) return emptyArray()
            return try {
                val uri = URI(input.trim())
                val rawPath = uri.rawPath ?: return emptyArray()
                val slashIdx = rawPath.lastIndexOf('/')
                val dirPath = if (slashIdx >= 0) rawPath.substring(0, slashIdx + 1) else "/"
                val basePrefix = "${uri.scheme}://${uri.rawAuthority}$dirPath"
                val querySuffix = uri.rawQuery?.let { "?$it" } ?: ""
                arrayOf(
                    "${basePrefix}index.js.md5$querySuffix",
                    "${basePrefix}index.cjs.md5$querySuffix",
                    "${basePrefix}index.js$querySuffix",
                    "${basePrefix}index.cjs$querySuffix",
                )
            } catch (_: Exception) {
                emptyArray()
            }
        }

        /** Identifies whether [code] is a multi-site CatPaw server bundle rather than a standalone script. */
        @JvmStatic
        fun isBundle(code: String?): Boolean {
            if (code == null) return false
            return code.contains("catServerFactory") &&
                (code.contains("catDartServerPort") || BUNDLE_START_EXPORT.matcher(code).find())
        }

        @JvmStatic
        @Throws(Exception::class)
        fun read(input: String?): CheckedScript {
            return try {
                downloadAndVerify(input ?: "")
            } catch (ex: VerificationException) {
                throw ex
            } catch (_: InterruptedIOException) {
                throw InterruptedIOException("脚本订阅读取超时或已取消")
            } catch (_: Exception) {
                throw IOException("脚本订阅读取失败，请检查地址与网络")
            }
        }

        @Throws(Exception::class)
        private fun downloadAndVerify(rawUrl: String): CheckedScript {
            val parsed = URI(rawUrl)
            val isHttps = "https".equals(parsed.scheme, ignoreCase = true)
            val isHttp = "http".equals(parsed.scheme, ignoreCase = true)
            if ((!isHttps && !isHttp) ||
                parsed.host == null ||
                !matches(rawUrl) ||
                parsed.port > 65535 ||
                parsed.port == 0
            ) {
                throw VerificationException("请输入有效的脚本订阅地址")
            }

            val authHeader = buildBasicAuthHeader(parsed, isHttps)
            val deadlineNs = System.nanoTime() + TOTAL_DEADLINE_NS

            val checksumUri = stripUserInfo(parsed, parsed.rawPath)
            val checksumResp = fetchBounded(checksumUri, authHeader, MAX_CHECKSUM_BYTES, deadlineNs)
            val resolvedPath = checksumResp.resolvedUri.rawPath
            val resolvedLower = resolvedPath.lowercase(Locale.US)
            if (!resolvedLower.endsWith(".js.md5") && !resolvedLower.endsWith(".cjs.md5")) {
                throw VerificationException("脚本订阅跳转后的地址不是校验文件")
            }

            val scriptUri = stripUserInfo(
                checksumResp.resolvedUri,
                resolvedPath.substring(0, resolvedPath.length - 4),
            )
            val scriptName = scriptUri.path.substring(scriptUri.path.lastIndexOf('/') + 1)
            val expectedMd5 = extractExpectedDigest(String(checksumResp.bytes, Charsets.UTF_8), scriptName)

            val scriptResp = fetchBounded(scriptUri, authHeader, MAX_BUNDLE_BYTES, deadlineNs)
            val actualMd5 = computeMd5Hex(scriptResp.bytes)
            if (!expectedMd5.equals(actualMd5, ignoreCase = true)) {
                throw VerificationException("脚本校验不一致，请稍后重新导入")
            }

            val sourceText = String(scriptResp.bytes, Charsets.UTF_8)
            if (scriptResp.bytes.size > MAX_STANDALONE_BYTES && !isBundle(sourceText)) {
                throw VerificationException("独立脚本超过 2 MB")
            }
            return CheckedScript(sourceText, scriptResp.resolvedUri.toASCIIString())
        }

        @Throws(VerificationException::class)
        private fun buildBasicAuthHeader(uri: URI, isHttps: Boolean): String? {
            val userInfo = uri.userInfo ?: return null
            if (!isHttps) {
                throw VerificationException("带账号密码的脚本订阅请使用 HTTPS")
            }
            val rawInfo = uri.rawUserInfo ?: ""
            val colonIdx = rawInfo.indexOf(':')
            if (colonIdx <= 0 ||
                rawInfo.substring(0, colonIdx).lowercase(Locale.US).contains("%3a") ||
                CONTROL_CHARS.matcher(userInfo).find()
            ) {
                throw VerificationException("请检查脚本订阅的账号和密码格式")
            }
            val encoded = Base64.encodeToString(userInfo.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            return "Basic $encoded"
        }

        @Throws(VerificationException::class)
        private fun extractExpectedDigest(rawText: String, expectedFilename: String): String {
            var trimmed = rawText.trim()
            if (trimmed.startsWith("\uFEFF")) {
                trimmed = trimmed.substring(1).trim()
            }
            if (RAW_HEX_REGEX.matcher(trimmed).matches()) {
                return trimmed
            }
            val gnu = GNU_CHECKSUM_REGEX.matcher(trimmed)
            if (gnu.matches() && expectedFilename == gnu.group(2)) {
                return gnu.group(1) ?: ""
            }
            val bsd = BSD_CHECKSUM_REGEX.matcher(trimmed)
            if (bsd.matches() && expectedFilename == bsd.group(1)) {
                return bsd.group(2) ?: ""
            }
            val json = JSON_CHECKSUM_REGEX.matcher(trimmed)
            if (json.matches()) {
                val fileBefore = json.group(1)
                val fileAfter = json.group(3)
                val singleFileField = fileBefore == null || fileAfter == null
                val matchesBefore = fileBefore == null || expectedFilename == fileBefore
                val matchesAfter = fileAfter == null || expectedFilename == fileAfter
                if (singleFileField && matchesBefore && matchesAfter) {
                    return json.group(2) ?: ""
                }
            }
            throw VerificationException("订阅没有返回有效的 MD5 摘要")
        }

        private fun computeMd5Hex(data: ByteArray): String {
            val digest = MessageDigest.getInstance("MD5").digest(data)
            val sb = StringBuilder(digest.size * 2)
            for (byte in digest) {
                sb.append(String.format(Locale.US, "%02x", byte.toInt() and 0xff))
            }
            return sb.toString()
        }

        @Throws(Exception::class)
        private fun stripUserInfo(uri: URI, rawPath: String): URI {
            val rawAuthority = uri.rawAuthority
            val hostPort = rawAuthority.substring(rawAuthority.lastIndexOf('@') + 1)
            val querySuffix = uri.rawQuery?.let { "?$it" } ?: ""
            return URI("${uri.scheme}://$hostPort$rawPath$querySuffix")
        }

        private fun effectiveHttpsPort(uri: URI): Int = if (uri.port == -1) 443 else uri.port

        @Throws(IOException::class)
        private fun remainingTimeoutMs(deadlineNs: Long, capMs: Int): Int {
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0L || Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
            return min(capMs.toLong(), max(1L, remainingNs / 1_000_000L)).toInt()
        }

        @Throws(Exception::class)
        private fun fetchBounded(
            initialUri: URI,
            authHeader: String?,
            maxBytes: Int,
            deadlineNs: Long,
        ): FetchedPayload {
            var currentUri = initialUri
            var redirectCount = 0

            while (true) {
                val connectMs = remainingTimeoutMs(deadlineNs, MAX_CONNECT_TIMEOUT_MS)
                val conn = currentUri.toURL().openConnection() as HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.useCaches = false
                    conn.connectTimeout = connectMs
                    conn.readTimeout = remainingTimeoutMs(deadlineNs, MAX_READ_TIMEOUT_MS)
                    conn.setRequestProperty("User-Agent", "okhttp/3.15")
                    if (authHeader != null) {
                        conn.setRequestProperty("Authorization", authHeader)
                    }

                    val code = conn.responseCode
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        val location = conn.getHeaderField("Location")
                        if (redirectCount >= MAX_REDIRECT_HOPS ||
                            location.isNullOrBlank() ||
                            location.length > MAX_LOCATION_LENGTH
                        ) {
                            throw VerificationException("脚本订阅跳转无效或次数过多")
                        }
                        val target = location.trim()
                        val resolved = currentUri.resolve(
                            URI(if (target.startsWith("?")) currentUri.rawPath + target else target),
                        )
                        val sameHttpsOrigin = "https".equals(initialUri.scheme, ignoreCase = true) &&
                            initialUri.scheme.equals(resolved.scheme, ignoreCase = true) &&
                            initialUri.host.equals(resolved.host, ignoreCase = true) &&
                            resolved.rawUserInfo == null &&
                            effectiveHttpsPort(initialUri) == effectiveHttpsPort(resolved)
                        if (!sameHttpsOrigin) {
                            throw VerificationException("仅允许脚本订阅在同一 HTTPS 来源内跳转")
                        }
                        currentUri = stripUserInfo(resolved, resolved.rawPath)
                        redirectCount++
                        continue
                    }

                    if (code == 401) {
                        throw VerificationException("脚本订阅认证失败（HTTP 401），请检查账号和密码")
                    }
                    if (code != 200) {
                        throw VerificationException("脚本订阅读取失败（HTTP $code）")
                    }

                    conn.inputStream.use { stream ->
                        val buffer = ByteArray(8_192)
                        val sink = ByteArrayOutputStream()
                        var bytesRead: Int
                        while (stream.read(buffer).also { bytesRead = it } != -1) {
                            remainingTimeoutMs(deadlineNs, MAX_READ_TIMEOUT_MS)
                            if (sink.size() + bytesRead > maxBytes) {
                                throw VerificationException("脚本订阅超过大小限制")
                            }
                            sink.write(buffer, 0, bytesRead)
                        }
                        remainingTimeoutMs(deadlineNs, MAX_READ_TIMEOUT_MS)
                        return FetchedPayload(currentUri, sink.toByteArray())
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }
    }
}
