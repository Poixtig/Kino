// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import org.json.JSONObject

/**
 * Cookie map parsing/formatting, safe JSON parsing, HTTPS URL normalization, and Quark
 * resolution ranking helpers extracted from [TvCloudShareResolver].
 */
internal object KinoCloudShareCookieAndUrlSupport {

    @JvmStatic
    fun parseCookieMap(cookie: String?): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (cookie == null || cookie.trim().isEmpty()) return out
        for (part in cookie.split(';')) {
            val t = part.trim()
            val eq = t.indexOf('=')
            if (eq <= 0) continue
            val k = t.substring(0, eq).trim()
            val v = t.substring(eq + 1).trim()
            if (k.isNotEmpty()) out[k] = v
        }
        return out
    }

    @JvmStatic
    fun formatCookieMap(cookies: Map<String, String>?): String {
        if (cookies == null || cookies.isEmpty()) return ""
        val sb = StringBuilder()
        for ((k, v) in cookies) {
            if (k.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append("; ")
            sb.append(k).append('=').append(v)
        }
        return sb.toString()
    }

    @JvmStatic
    fun cookieValueIgnoreCase(cookies: Map<String, String>?, name: String?): String {
        if (cookies == null || name == null) return ""
        for ((k, v) in cookies) {
            if (name.equals(k, ignoreCase = true)) {
                return v.trim()
            }
        }
        return ""
    }

    @JvmStatic
    fun parseJsonSafe(raw: String?): JSONObject? {
        if (raw == null) return null
        val t = raw.trim()
        if (!t.startsWith("{")) return null
        return try {
            JSONObject(t)
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun normalizeHttpsUrl(address: String?): String? {
        if (address == null || address.trim().isEmpty()) return null
        val clean = address.trim()
        return try {
            val uri = URI.create(clean)
            if (uri.host == null || uri.userInfo != null) return null
            if (uri.port != -1 && uri.port != 443 && uri.port != 80) return null
            if ("http".equals(uri.scheme, ignoreCase = true)) {
                return "https" + clean.substring(clean.indexOf(':'))
            }
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            clean
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @JvmStatic
    fun quarkResolutionRank(res: String?): Int {
        return when (res?.trim()?.lowercase(Locale.ROOT) ?: "") {
            "4k" -> 6
            "2k" -> 5
            "super" -> 4
            "high" -> 3
            "normal" -> 2
            else -> 1
        }
    }

    @JvmStatic
    fun formatQuarkResLabel(res: String?): String {
        if ("4k".equals(res, ignoreCase = true)) return "4K"
        if ("2k".equals(res, ignoreCase = true)) return "2K"
        if ("super".equals(res, ignoreCase = true)) return "超清 1080P"
        if ("high".equals(res, ignoreCase = true)) return "高清 720P"
        if ("low".equals(res, ignoreCase = true)) return "标清"
        return if (res.isNullOrEmpty()) "流畅" else res.uppercase(Locale.ROOT)
    }

    @JvmStatic
    fun urlEncode(s: String?): String {
        return try {
            URLEncoder.encode(s ?: "", "UTF-8")
        } catch (_: Exception) {
            ""
        }
    }
}
