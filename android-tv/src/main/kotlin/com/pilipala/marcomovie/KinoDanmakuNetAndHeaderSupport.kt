// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.marcomovie.DanmuProvider.DanmuItem
import java.net.URL
import java.util.Locale

internal object KinoDanmakuNetAndHeaderSupport {
    @JvmStatic
    fun sanitizeDanmakuHeaders(
        danmakuUrl: String?,
        videoUrl: String?,
        videoHeaders: Map<String, String>?,
    ): Map<String, String> {
        if (videoHeaders.isNullOrEmpty()) return emptyMap()
        val sameOrigin = sameHttpOrigin(danmakuUrl, videoUrl)
        val clean = LinkedHashMap<String, String>()
        for ((k, v) in videoHeaders) {
            if (k.isNullOrEmpty() || v.isNullOrEmpty()) continue
            val lower = k.lowercase(Locale.ROOT)
            if (lower == "range" ||
                lower == "if-range" ||
                lower == "host" ||
                lower == "origin" ||
                lower == "content-length" ||
                lower == "accept-encoding"
            ) {
                continue
            }
            if (!sameOrigin &&
                (lower == "cookie" || lower == "authorization" || lower == "referer" || lower == "user-agent")
            ) {
                continue
            }
            clean[k] = v
        }
        return clean
    }

    @JvmStatic
    fun sameHttpOrigin(aUrl: String?, bUrl: String?): Boolean {
        if (aUrl.isNullOrEmpty() || bUrl.isNullOrEmpty()) return false
        return try {
            val u1 = URL(aUrl)
            val u2 = URL(bUrl)
            if (!u1.protocol.equals(u2.protocol, ignoreCase = true)) return false
            if (!u1.host.equals(u2.host, ignoreCase = true)) return false
            val p1 = if (u1.port > 0) u1.port else u1.defaultPort
            val p2 = if (u2.port > 0) u2.port else u2.defaultPort
            p1 == p2
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun describeUrlForLog(url: String?): String {
        if (url.isNullOrEmpty()) return "<empty>"
        return try {
            val u = URL(url)
            val query = u.query
            var qHint = ""
            if (!query.isNullOrEmpty()) {
                val amp = query.indexOf('&')
                qHint = "?" + if (amp > 0) query.substring(0, amp) else query
                if (qHint.length > 48) qHint = qHint.substring(0, 48)
            }
            val portPart = if (u.port > 0) ":${u.port}" else ""
            "${u.protocol}://${u.host}$portPart${u.path}$qHint"
        } catch (_: Exception) {
            if (url.length > 48) url.substring(0, 48) else url
        }
    }

    @JvmStatic
    fun convertLegacyComments(values: List<DanmakuData.Comment>?): List<DanmuItem> {
        if (values.isNullOrEmpty()) return emptyList()
        val items = ArrayList<DanmuItem>(values.size)
        for (i in values.indices) {
            val c = values[i]
            items.add(
                DanmuItem(
                    "legacy_${i}_${c.time}",
                    c.time,
                    DandanplayProvider.normalizeMode(c.mode),
                    c.color and 0xFFFFFF,
                    c.text,
                ),
            )
        }
        return items
    }
}
