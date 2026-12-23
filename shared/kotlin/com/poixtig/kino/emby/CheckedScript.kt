// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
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

/** A .js.md5 / .cjs.md5 URL describes a sibling file, not a JSON or TVBox API. */
class CheckedScript private constructor(
    @JvmField val code: String,
    @JvmField val base: String,
) {
    private class ImportError(reason: String) : IOException(reason)

    private class Response(val url: URI, val bytes: ByteArray)

    companion object {
        private val CONTROL = Pattern.compile("[\\p{Cntrl}]")
        private val START = Pattern.compile(
            "\\b(?:module\\s{0,64}\\.\\s{0,64})?exports\\s{0,64}\\.\\s{0,64}start\\s{0,64}=(?!=)" +
                "|\\bmodule\\s{0,64}\\.\\s{0,64}exports\\s{0,64}=(?!=)\\s{0,64}\\{(?:[^{}]{0,1024},)?\\s{0,64}(?:start|'start'|\"start\")\\s{0,64}:",
        )
        private const val HEX = "[a-fA-F0-9]{32}"
        private val HEX_PATTERN = Pattern.compile(HEX)
        private val GNU = Pattern.compile("($HEX)[ \\t]+\\*?([^\\r\\n/]+)")
        private val BSD = Pattern.compile("(?i)MD5[ \\t]*\\(([^()\\r\\n/]+)\\)[ \\t]*=[ \\t]*($HEX)")
        private const val FILE = "\"file\"\\s*:\\s*\"([^\"\\\\/\\p{Cntrl}]+)\""
        private val JSON = Pattern.compile(
            "\\{\\s*(?:$FILE\\s*,\\s*)?\"(?:md5|MD5|hash|checksum)\"\\s*:\\s*\"($HEX)\"(?:\\s*,\\s*$FILE)?\\s*\\}",
        )

        @JvmStatic
        fun matches(input: String?): Boolean {
            return try {
                val path = URL(input).path.lowercase(Locale.US)
                path.endsWith(".js.md5") || path.endsWith(".cjs.md5")
            } catch (_: Exception) {
                false
            }
        }

        /** True for CatPaw / CatVod companion config entry URLs (e.g. index.config.js / .cjs). */
        @JvmStatic
        fun isConfigJs(input: String?): Boolean {
            return try {
                val path = URL(input).path.lowercase(Locale.US)
                path.endsWith("/index.config.js") ||
                    path.endsWith("/index.config.cjs") ||
                    path == "index.config.js" ||
                    path == "index.config.cjs"
            } catch (_: Exception) {
                false
            }
        }

        /** True if the input URL contains userinfo credentials in the authority segment. */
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
         * Derives sibling CatPaw bundle entry URLs from an `index.config.js` /
         * `index.config.cjs` URL while preserving authority, credentials, and query parameters.
         */
        @JvmStatic
        fun companionBundleCandidates(input: String?): Array<String> {
            if (input == null || !isConfigJs(input)) return emptyArray()
            return try {
                val original = URI(input.trim())
                val rawPath = original.rawPath ?: return emptyArray()
                val slash = rawPath.lastIndexOf('/')
                val dir = if (slash >= 0) rawPath.substring(0, slash + 1) else "/"
                val prefix = "${original.scheme}://${original.rawAuthority}$dir"
                val query = if (original.rawQuery == null) "" else "?${original.rawQuery}"
                arrayOf(
                    "${prefix}index.js.md5$query",
                    "${prefix}index.cjs.md5$query",
                    "${prefix}index.js$query",
                    "${prefix}index.cjs$query",
                )
            } catch (_: Exception) {
                emptyArray()
            }
        }

        /** Shared with the local service host; Lite can classify without linking that API 21+ host. */
        @JvmStatic
        fun isBundle(code: String?): Boolean {
            return code != null &&
                code.contains("catServerFactory") &&
                (code.contains("catDartServerPort") || START.matcher(code).find())
        }

        @JvmStatic
        @Throws(Exception::class)
        fun read(input: String?): CheckedScript {
            return try {
                checked(input ?: "")
            } catch (safe: ImportError) {
                throw safe
            } catch (_: InterruptedIOException) {
                throw InterruptedIOException("脚本订阅读取超时或已取消")
            } catch (_: Exception) {
                throw IOException("脚本订阅读取失败，请检查地址与网络")
            }
        }

        @Throws(Exception::class)
        private fun checked(input: String): CheckedScript {
            val original = URI(input)
            val secure = "https".equals(original.scheme, ignoreCase = true)
            if ((!secure && !"http".equals(original.scheme, ignoreCase = true)) ||
                original.host == null ||
                !matches(input) ||
                original.port > 65535 ||
                original.port == 0
            ) {
                throw ImportError("请输入有效的脚本订阅地址")
            }
            val credentials = original.userInfo
            if (credentials != null && !secure) throw ImportError("带账号密码的脚本订阅请使用 HTTPS")
            if (credentials != null) {
                val raw = original.rawUserInfo
                val colon = raw.indexOf(':')
                if (colon <= 0 ||
                    raw.substring(0, colon).lowercase(Locale.US).contains("%3a") ||
                    CONTROL.matcher(credentials).find()
                ) {
                    throw ImportError("请检查脚本订阅的账号和密码格式")
                }
            }
            val auth = if (credentials == null) {
                null
            } else {
                "Basic " + Base64.encodeToString(credentials.toByteArray(charset("UTF-8")), Base64.NO_WRAP)
            }
            val deadline = System.nanoTime() + 25_000_000_000L
            val clean = withoutCredentials(original, original.rawPath)
            val checksum = fetch(clean, auth, 1024, deadline)
            val path = checksum.url.rawPath
            val lowerPath = path.lowercase(Locale.US)
            if (!lowerPath.endsWith(".js.md5") && !lowerPath.endsWith(".cjs.md5")) {
                throw ImportError("脚本订阅跳转后的地址不是校验文件")
            }
            val script = withoutCredentials(checksum.url, path.substring(0, path.length - 4))
            val filename = script.path.substring(script.path.lastIndexOf('/') + 1)
            val digest = parseDigest(String(checksum.bytes, charset("UTF-8")), filename)
            val body = fetch(script, auth, 16 * 1024 * 1024, deadline)
            val actual = StringBuilder()
            for (b in MessageDigest.getInstance("MD5").digest(body.bytes)) {
                actual.append(String.format(Locale.US, "%02x", b.toInt() and 255))
            }
            if (!digest.equals(actual.toString(), ignoreCase = true)) {
                throw ImportError("脚本校验不一致，请稍后重新导入")
            }
            val text = String(body.bytes, charset("UTF-8"))
            if (body.bytes.size > 2 * 1024 * 1024 && !isBundle(text)) {
                throw ImportError("独立脚本超过 2 MB")
            }
            return CheckedScript(text, body.url.toASCIIString())
        }

        @Throws(IOException::class)
        private fun parseDigest(raw: String, filename: String): String {
            var value = raw.trim()
            if (value.startsWith("\uFEFF")) value = value.substring(1).trim()
            if (HEX_PATTERN.matcher(value).matches()) return value
            val gnu = GNU.matcher(value)
            if (gnu.matches() && filename == gnu.group(2)) return gnu.group(1) ?: ""
            val bsd = BSD.matcher(value)
            if (bsd.matches() && filename == bsd.group(1)) return bsd.group(2) ?: ""
            val json = JSON.matcher(value)
            if (json.matches() &&
                (json.group(1) == null || json.group(3) == null) &&
                (json.group(1) == null || filename == json.group(1)) &&
                (json.group(3) == null || filename == json.group(3))
            ) {
                return json.group(2) ?: ""
            }
            throw ImportError("订阅没有返回有效的 MD5 摘要")
        }

        @Throws(Exception::class)
        private fun withoutCredentials(uri: URI, path: String): URI {
            val authority = uri.rawAuthority
            return URI(
                "${uri.scheme}://${authority.substring(authority.lastIndexOf('@') + 1)}$path" +
                    if (uri.rawQuery == null) "" else "?${uri.rawQuery}",
            )
        }

        private fun port(url: URI): Int = if (url.port == -1) 443 else url.port

        @Throws(IOException::class)
        private fun timeout(deadline: Long, maximum: Int): Int {
            val left = deadline - System.nanoTime()
            if (left <= 0L || Thread.currentThread().isInterrupted) throw InterruptedIOException()
            return min(maximum.toLong(), max(1L, left / 1_000_000L)).toInt()
        }

        @Throws(Exception::class)
        private fun fetch(initial: URI, auth: String?, limit: Int, deadline: Long): Response {
            var current = initial
            var hops = 0
            while (true) {
                val connect = timeout(deadline, 8000)
                val c = current.toURL().openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.useCaches = false
                    c.connectTimeout = connect
                    c.readTimeout = timeout(deadline, 10000)
                    c.setRequestProperty("User-Agent", "okhttp/3.15")
                    if (auth != null) c.setRequestProperty("Authorization", auth)
                    val status = c.responseCode
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        val location = c.getHeaderField("Location")
                        if (hops >= 4 || location == null || location.trim().isEmpty() || location.length > 8192) {
                            throw ImportError("脚本订阅跳转无效或次数过多")
                        }
                        val target = location.trim()
                        val next = current.resolve(
                            URI(if (target.startsWith("?")) current.rawPath + target else target),
                        )
                        if (!"https".equals(initial.scheme, ignoreCase = true) ||
                            !initial.scheme.equals(next.scheme, ignoreCase = true) ||
                            !initial.host.equals(next.host, ignoreCase = true) ||
                            next.rawUserInfo != null ||
                            port(initial) != port(next)
                        ) {
                            throw ImportError("仅允许脚本订阅在同一 HTTPS 来源内跳转")
                        }
                        current = withoutCredentials(next, next.rawPath)
                        hops++
                        continue
                    }
                    if (status == 401) throw ImportError("脚本订阅认证失败（HTTP 401），请检查账号和密码")
                    if (status != 200) throw ImportError("脚本订阅读取失败（HTTP $status）")
                    c.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var n: Int
                        while (input.read(buffer).also { n = it } != -1) {
                            timeout(deadline, 10000)
                            if (out.size() + n > limit) throw ImportError("脚本订阅超过大小限制")
                            out.write(buffer, 0, n)
                        }
                        timeout(deadline, 10000)
                        return Response(current, out.toByteArray())
                    }
                } finally {
                    c.disconnect()
                }
            }
        }
    }
}
