// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONObject

/**
 * Pure QR drive metadata, Ali bizExt refresh-token parser, cookie-jar helpers,
 * JSON/JSONP parsers, and RFC 4648/URL Base64 decoder extracted from [TvNetdiskDirectQr].
 */
internal object KinoNetdiskDirectQrSupport {

    private val RX_WHITESPACE = Pattern.compile("\\s+")
    private val ALI_BIZ_EXT_CHARSETS = arrayOf("GBK", "UTF-8", "ISO-8859-1")

    @JvmStatic
    fun supports(driveKey: String?): Boolean {
        if (driveKey == null) return false
        val k = driveKey.trim().lowercase(Locale.ROOT)
        return k == "quark" || k == "uc" || k == "baidu" || k == "ali"
    }

    @JvmStatic
    fun scanPromptHint(driveKey: String?): String {
        if ("quark".equals(driveKey, ignoreCase = true)) return "夸克 App 扫码 · 支持全源同步"
        if ("uc".equals(driveKey, ignoreCase = true)) return "UC App 扫码① · 网页分享凭据"
        if ("baidu".equals(driveKey, ignoreCase = true)) return "百度网盘 App 扫码 · 支持全源同步"
        if ("ali".equals(driveKey, ignoreCase = true)) return "阿里云盘 App 扫码 · 支持全源同步"
        return "请使用手机 App 扫码登录"
    }

    @JvmStatic
    fun parseAliRefreshTokenFromBizExt(base64: String?): String {
        if (base64 == null || base64.trim().isEmpty()) return ""
        val raw = decodeBase64(base64.trim())
        if (raw.isEmpty()) return ""
        for (csName in ALI_BIZ_EXT_CHARSETS) {
            try {
                if (!Charset.isSupported(csName)) continue
                val root = JSONObject(String(raw, Charset.forName(csName)))
                val pds = root.optJSONObject("pds_login_result") ?: root
                var rt = pds.optString("refreshToken", "").trim()
                if (rt.isEmpty()) rt = pds.optString("refresh_token", "").trim()
                if (rt.isNotEmpty()) return rt
            } catch (_: Exception) {
            }
        }
        val ascii = String(raw, StandardCharsets.ISO_8859_1)
        var rt = extractJsonStringField(ascii, "refreshToken")
        if (rt.isEmpty()) rt = extractJsonStringField(ascii, "refresh_token")
        return rt
    }

    @JvmStatic
    fun extractJsonStringField(text: String, key: String): String {
        val marker = "\"$key\""
        val idx = text.indexOf(marker)
        if (idx < 0) return ""
        val colon = text.indexOf(':', idx + marker.length)
        if (colon < 0) return ""
        val q1 = text.indexOf('"', colon + 1)
        if (q1 < 0) return ""
        val q2 = text.indexOf('"', q1 + 1)
        if (q2 <= q1) return ""
        return text.substring(q1 + 1, q2).trim()
    }

    @JvmStatic
    fun collectSetCookies(conn: HttpURLConnection?, jar: MutableMap<String, String>?) {
        if (conn == null || jar == null) return
        val hdrs = conn.headerFields ?: return
        for ((hdrKey, values) in hdrs) {
            if (hdrKey != null && "Set-Cookie".equals(hdrKey, ignoreCase = true) && values != null) {
                for (raw in values) {
                    if (raw == null) continue
                    val semi = raw.indexOf(';')
                    val pair = if (semi >= 0) raw.substring(0, semi).trim() else raw.trim()
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        val k = pair.substring(0, eq).trim()
                        val v = pair.substring(eq + 1).trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) jar[k] = v
                    }
                }
            }
        }
    }

    @JvmStatic
    fun cookieIgnoreCase(jar: Map<String, String>?, key: String?): String {
        if (jar == null || key == null) return ""
        for ((k, v) in jar) {
            if (key.equals(k, ignoreCase = true) && v.isNotEmpty()) {
                return v.trim()
            }
        }
        return ""
    }

    @JvmStatic
    fun hasUsableQuarkOrUcCookie(cookie: String?): Boolean {
        if (cookie == null || cookie.trim().length < 12) return false
        val lower = cookie.lowercase(Locale.ROOT)
        return lower.contains("__pus=") || lower.contains("__puus=")
    }

    @JvmStatic
    fun formatCookieMap(jar: Map<String, String>?): String {
        if (jar == null || jar.isEmpty()) return ""
        val sb = StringBuilder()
        for ((k, v) in jar) {
            if (v.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append("; ")
            sb.append(k).append('=').append(v)
        }
        return sb.toString()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseJson(body: String?): JSONObject {
        return try {
            JSONObject(body?.trim() ?: "")
        } catch (_: Exception) {
            throw IOException("响应不是有效 JSON")
        }
    }

    @JvmStatic
    fun parseJsonSafe(body: String?): JSONObject? {
        if (body == null || body.trim().isEmpty()) return null
        return try {
            JSONObject(body.trim())
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseJsonpOrJson(body: String?): JSONObject {
        if (body == null) throw IOException("空响应")
        val t = body.trim()
        if (t.startsWith("{")) return parseJson(t)
        val open = t.indexOf('(')
        val close = t.lastIndexOf(')')
        if (open >= 0 && close > open) {
            return parseJson(t.substring(open + 1, close))
        }
        throw IOException("无法解析 JSONP 响应")
    }

    @JvmStatic
    fun urlEncode(s: String?): String {
        return try {
            URLEncoder.encode(s ?: "", "UTF-8")
        } catch (_: Exception) {
            s ?: ""
        }
    }

    @JvmStatic
    fun decodeBase64(input: String): ByteArray {
        val clean = RX_WHITESPACE.matcher(input).replaceAll("")
        val len = clean.length
        if (len == 0) return ByteArray(0)
        val out = ByteArrayOutputStream((len * 3) / 4)
        var buf = 0
        var bits = 0
        for (i in 0 until len) {
            val c = clean[i]
            if (c == '=') break
            val v =
                when {
                    c in 'A'..'Z' -> c - 'A'
                    c in 'a'..'z' -> c - 'a' + 26
                    c in '0'..'9' -> c - '0' + 52
                    c == '+' || c == '-' -> 62
                    c == '/' || c == '_' -> 63
                    else -> continue
                }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf shr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }
}
