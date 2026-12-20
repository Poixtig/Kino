// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.net.URI
import java.net.URLEncoder
import java.util.Locale

internal object KinoAlistPathAndMediaSupport {
    private val VIDEO_EXTS = arrayOf(
        ".mp4", ".mkv", ".m4v", ".webm", ".avi", ".mov", ".flv", ".ts", ".m2ts", ".rmvb", ".wmv",
        ".mpg", ".mpeg", ".3gp", ".m3u8", ".iso",
    )
    private val SUBTITLE_EXTS = arrayOf(".srt", ".ass", ".ssa", ".vtt")
    private val COVER_NAMES = arrayOf(
        "poster.jpg", "poster.png", "poster.webp",
        "cover.jpg", "cover.png",
        "folder.jpg", "folder.png",
        "fanart.jpg", "backdrop.jpg",
    )

    @JvmStatic
    fun parseMountId(api: String?, prefix: String): String {
        if (api == null) return ""
        return if (api.startsWith(prefix)) api.substring(prefix.length).trim() else api.trim()
    }

    @JvmStatic
    fun generateMountId(baseUrl: String?, rootPath: String?): String {
        val seed = "${normalizeBaseUrl(baseUrl)}|${normalizePath(rootPath)}"
        val hash = seed.hashCode() and 0x7fffffff
        return Integer.toHexString(hash)
    }

    @JvmStatic
    fun normalizeBaseUrl(raw: String?): String {
        if (raw == null) return ""
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length - 1)
        }
        return s
    }

    @JvmStatic
    fun defaultNameForUrl(baseUrl: String?): String {
        if (baseUrl.isNullOrEmpty()) return "AList"
        try {
            val u = URI.create(baseUrl)
            val host = u.host
            if (!host.isNullOrEmpty()) {
                return if (u.port > 0) "$host:${u.port}" else host
            }
        } catch (_: Exception) {
        }
        return "AList"
    }

    @JvmStatic
    fun normalizePath(raw: String?): String {
        if (raw == null || raw.trim().isEmpty()) return "/"
        var s = raw.trim().replace('\\', '/')
        while (s.contains("//")) {
            s = s.replace("//", "/")
        }
        if (!s.startsWith("/")) s = "/$s"
        while (s.length > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length - 1)
        }
        return s
    }

    @JvmStatic
    fun joinPath(parent: String?, child: String?): String {
        val p = normalizePath(parent)
        var c = child?.trim()?.replace('\\', '/') ?: ""
        while (c.startsWith("/")) c = c.substring(1)
        if (c.isEmpty()) return p
        return if (p == "/") "/$c" else "$p/$c"
    }

    @JvmStatic
    fun parentPath(path: String?): String {
        val p = normalizePath(path)
        val slash = p.lastIndexOf('/')
        return if (slash <= 0) "/" else p.substring(0, slash)
    }

    @JvmStatic
    fun fileName(path: String?): String {
        val p = normalizePath(path)
        val slash = p.lastIndexOf('/')
        return if (slash >= 0 && slash + 1 < p.length) p.substring(slash + 1) else p
    }

    @JvmStatic
    fun stripExtension(name: String?): String {
        if (name == null) return ""
        val dot = name.lastIndexOf('.')
        return if (dot > 0 && name.length - dot <= 6) name.substring(0, dot) else name
    }

    @JvmStatic
    fun isVideoFile(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        val lower = name.lowercase(Locale.ROOT)
        for (ext in VIDEO_EXTS) {
            if (lower.endsWith(ext)) return true
        }
        return false
    }

    @JvmStatic
    fun isSubtitleFile(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        val lower = name.lowercase(Locale.ROOT)
        for (ext in SUBTITLE_EXTS) {
            if (lower.endsWith(ext)) return true
        }
        return false
    }

    @JvmStatic
    fun isCoverImage(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        val lower = name.lowercase(Locale.ROOT)
        for (cover in COVER_NAMES) {
            if (lower == cover) return true
        }
        return false
    }

    @JvmStatic
    fun encodePathSegments(path: String?): String {
        val norm = normalizePath(path)
        if (norm == "/") return "/"
        val parts = norm.substring(1).split('/')
        val sb = StringBuilder()
        for (part in parts) {
            sb.append('/')
            try {
                sb.append(URLEncoder.encode(part, "UTF-8").replace("+", "%20"))
            } catch (_: Exception) {
                sb.append(part)
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun buildDirectDownloadUrl(baseUrl: String?, path: String?, sign: String?): String {
        val base = normalizeBaseUrl(baseUrl)
        if (base.isEmpty()) return ""
        var url = "$base/d${encodePathSegments(path)}"
        val trimmedSign = sign?.trim() ?: ""
        if (trimmedSign.isNotEmpty()) {
            url += try {
                "?sign=${URLEncoder.encode(trimmedSign, "UTF-8")}"
            } catch (_: Exception) {
                "?sign=$trimmedSign"
            }
        }
        return url
    }

    @JvmStatic
    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return ""
        if (bytes >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
        return "${bytes / 1024L} KB"
    }

    @JvmStatic
    fun naturalCompare(a: String?, b: String?): Int {
        val sa = a ?: ""
        val sb = b ?: ""
        var ia = 0
        var ib = 0
        val na = sa.length
        val nb = sb.length
        while (ia < na && ib < nb) {
            val ca = sa[ia]
            val cb = sb[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var za = ia
                while (za < na && sa[za] == '0') za++
                var zb = ib
                while (zb < nb && sb[zb] == '0') zb++
                var ea = za
                while (ea < na && sa[ea].isDigit()) ea++
                var eb = zb
                while (eb < nb && sb[eb].isDigit()) eb++
                val lenDiff = (ea - za) - (eb - zb)
                if (lenDiff != 0) return lenDiff
                for (k in 0 until (ea - za)) {
                    val diff = sa[za + k] - sb[zb + k]
                    if (diff != 0) return diff
                }
                ia = ea
                ib = eb
            } else {
                val diff = ca.lowercaseChar() - cb.lowercaseChar()
                if (diff != 0) return diff
                ia++
                ib++
            }
        }
        return (na - ia) - (nb - ib)
    }

    @JvmStatic
    fun subtitleSortWeight(name: String?): Int {
        val bucket = SubtitlePreferenceStore.detectLangBucket(name)
        return when (bucket) {
            "zh-hans-bi" -> 5
            "zh-hans" -> 4
            "zh" -> 3
            "zh-hant-bi", "zh-hant" -> 2
            else -> 1
        }
    }
}
