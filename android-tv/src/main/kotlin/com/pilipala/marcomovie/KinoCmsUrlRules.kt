// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONObject
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern

/**
 * Pure URL classification, Douban score parsing, HTTP header inheritance/merging, cloud drive
 * detection, and HTTP Range/Content-Range parsing extracted from [Cms] and [TvCloudShareResolver].
 */
object KinoCmsUrlRules {

    private val DOUBAN_SCORE_PATTERN: Pattern = Pattern.compile("([1-9]\\.[0-9]|10\\.0|[2-9])")
    private val SHARE_PATH: Pattern = Pattern.compile("/s/[A-Za-z0-9_-]+/?")
    private val INLINE_PLAY_HEADER: Pattern =
        Pattern.compile("@(?i:Referer|User-Agent|Cookie|Origin|Authorization)=")
    private val CLOUD189_PATH: Pattern = Pattern.compile("/t/[A-Za-z0-9_-]+/?")
    private val CAIYUN_W_PATH: Pattern = Pattern.compile("/w/i/[A-Za-z0-9_-]+/?")
    private val CAIYUN_M_QUERY: Pattern = Pattern.compile("[A-Za-z0-9_-]+(?:&.*)?")
    private val ALIPAN_FOLDER_PATH: Pattern =
        Pattern.compile("/s/[A-Za-z0-9_-]+/folder/[A-Za-z0-9_-]+/?")
    private val PAN123_PATH: Pattern = Pattern.compile("/s/[A-Za-z0-9_-]+(?:\\.html)?/?")

    // -------------------------------------------------------------------------
    // Cms pure helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun parseValidDoubanScore(raw: String?): Double {
        if (raw == null) return 0.0
        val s = raw.trim()
        if (s.isEmpty() || s == "0" || s == "0.0" || s == "0.00") return 0.0
        val m = DOUBAN_SCORE_PATTERN.matcher(s)
        if (!m.find()) return 0.0
        return try {
            val v = m.group(1)?.toDouble() ?: return 0.0
            if (v in 2.0..9.9) v else 0.0
        } catch (_: NumberFormatException) {
            0.0
        }
    }

    @JvmStatic
    fun isHttp(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false
        return try {
            val u = URL(value)
            (u.protocol == "http" || u.protocol == "https") && !u.host.isNullOrEmpty()
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun isMedia(value: String?): Boolean {
        if (isHttp(value)) return true
        if (value == null) return false
        val lower = value.trim().lowercase(Locale.ROOT)
        return lower.startsWith("rtsp://") ||
            lower.startsWith("rtsps://") ||
            lower.startsWith("rtmp://") ||
            lower.startsWith("rtmps://") ||
            lower.startsWith("rtmpt://") ||
            lower.startsWith("rtmpe://") ||
            lower.startsWith("rtmfp://") ||
            lower.startsWith("mms://") ||
            lower.startsWith("mmsh://") ||
            lower.startsWith("mmst://") ||
            lower.startsWith("udp://") ||
            lower.startsWith("rtp://") ||
            lower.startsWith("srt://") ||
            lower.startsWith("rist://") ||
            lower.startsWith("webrtc://") ||
            lower.startsWith("proxy://") ||
            lower.startsWith("file://") ||
            lower.startsWith("content://")
    }

    @JvmStatic
    fun isNetdiskSharePage(value: String?): Boolean {
        if (value == null) return false
        var address = value.trim()
        val pipe = address.indexOf('|')
        if (pipe >= 0) address = address.substring(0, pipe)
        val header = INLINE_PLAY_HEADER.matcher(address)
        if (header.find()) address = address.substring(0, header.start())
        return try {
            val uri = URI(address.trim())
            val scheme = uri.scheme
            var host = uri.host
            val path = uri.rawPath
            if (host == null ||
                path == null ||
                !("https".equals(scheme, ignoreCase = true) || "http".equals(scheme, ignoreCase = true))
            ) {
                return false
            }
            host = host.lowercase(Locale.ROOT)
            if (host.endsWith(".")) host = host.substring(0, host.length - 1)
            when (host) {
                "pan.baidu.com", "yun.baidu.com" -> {
                    if (path == "/share/init" ||
                        path == "/wap/init" ||
                        path == "/share/link" ||
                        path == "/wap/link"
                    ) {
                        hasShareQueryValue(uri, "surl") || hasShareQueryValue(uri, "shareid")
                    } else {
                        SHARE_PATH.matcher(path).matches()
                    }
                }
                "cloud.189.cn" -> {
                    CLOUD189_PATH.matcher(path).matches() ||
                        (path == "/web/share" && hasShareQueryValue(uri, "code"))
                }
                "caiyun.139.com", "yun.139.com" -> {
                    CAIYUN_W_PATH.matcher(path).matches() ||
                        (path == "/m/i" &&
                            uri.rawQuery != null &&
                            CAIYUN_M_QUERY.matcher(uri.rawQuery).matches())
                }
                "alipan.com", "www.alipan.com", "aliyundrive.com", "www.aliyundrive.com" -> {
                    SHARE_PATH.matcher(path).matches() ||
                        ALIPAN_FOLDER_PATH.matcher(path).matches()
                }
                "123pan.com", "www.123pan.com",
                "123pan.cn", "www.123pan.cn",
                "123684.com", "www.123684.com",
                "123865.com", "www.123865.com",
                "123912.com", "www.123912.com",
                "123592.com", "www.123592.com" -> {
                    PAN123_PATH.matcher(path).matches()
                }
                "pan.quark.cn",
                "drive.uc.cn",
                "fast.uc.cn",
                "pan.xunlei.com",
                "115.com",
                "115cdn.com",
                "anxia.com",
                "mypikpak.com" -> SHARE_PATH.matcher(path).matches()
                else -> false
            }
        } catch (_: URISyntaxException) {
            false
        }
    }

    private fun hasShareQueryValue(uri: URI, key: String): Boolean {
        val query = uri.rawQuery ?: return false
        val prefix = "$key="
        for (pair in query.split('&')) {
            if (pair.startsWith(prefix) && pair.length > prefix.length) return true
        }
        return false
    }

    @JvmStatic
    fun isDirectStreamUrl(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false
        val lower = value.trim().lowercase(Locale.ROOT)
        if (lower.startsWith("rtsp://") ||
            lower.startsWith("rtsps://") ||
            lower.startsWith("rtmp://") ||
            lower.startsWith("rtmps://") ||
            lower.startsWith("rtmpt://") ||
            lower.startsWith("rtmpe://") ||
            lower.startsWith("rtmfp://") ||
            lower.startsWith("udp://") ||
            lower.startsWith("rtp://") ||
            lower.startsWith("mms://") ||
            lower.startsWith("mmsh://") ||
            lower.startsWith("mmst://") ||
            lower.startsWith("srt://") ||
            lower.startsWith("rist://") ||
            lower.startsWith("webrtc://") ||
            lower.startsWith("proxy://") ||
            lower.startsWith("file://") ||
            lower.startsWith("content://") ||
            lower.startsWith("magnet:?")
        ) {
            return true
        }
        if (!isHttp(value)) return false
        val qIdx = lower.indexOf('?')
        val hIdx = lower.indexOf('#')
        val cut = when {
            qIdx >= 0 && hIdx >= 0 -> minOf(qIdx, hIdx)
            qIdx >= 0 -> qIdx
            hIdx >= 0 -> hIdx
            else -> lower.length
        }
        val path = lower.substring(0, cut)
        return path.endsWith(".m3u8") ||
            path.endsWith(".iso") ||
            path.endsWith(".mp4") ||
            path.endsWith(".flv") ||
            path.endsWith(".mkv") ||
            path.endsWith(".ts") ||
            path.endsWith(".m2ts") ||
            path.endsWith(".webm") ||
            path.endsWith(".mpd") ||
            path.endsWith(".mov") ||
            path.endsWith(".avi") ||
            lower.contains(".m3u8?") ||
            lower.contains(".mp4?") ||
            lower.contains(".flv?") ||
            lower.contains("/proxy?")
    }

    @JvmStatic
    fun sameOrigin(first: String?, second: String?): Boolean {
        if (!isHttp(first) || !isHttp(second)) return false
        return try {
            val a = URL(first)
            val b = URL(second)
            val ap = if (a.port < 0) a.defaultPort else a.port
            val bp = if (b.port < 0) b.defaultPort else b.port
            a.protocol.equals(b.protocol, ignoreCase = true) &&
                a.host.equals(b.host, ignoreCase = true) &&
                ap == bp
        } catch (_: MalformedURLException) {
            false
        }
    }

    @JvmStatic
    fun inheritedHeaders(
        origin: String?,
        target: String?,
        input: Map<String, String>?
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (input == null || input.isEmpty()) return out
        val same = sameOrigin(origin, target)
        for ((key, value) in input) {
            if (key.isNullOrEmpty()) continue
            if (same ||
                !(key.equals("Authorization", ignoreCase = true) ||
                    key.equals("Proxy-Authorization", ignoreCase = true) ||
                    key.equals("Cookie", ignoreCase = true) ||
                    key.equals("Cookie2", ignoreCase = true))
            ) {
                out[key] = value
            }
        }
        return out
    }

    @JvmStatic
    fun mergeHeaders(target: MutableMap<String?, String?>?, overrides: Map<String?, String?>?) {
        if (target == null || overrides == null || overrides.isEmpty()) return
        for ((overrideKey, overrideVal) in overrides) {
            if (overrideKey.isNullOrEmpty()) continue
            val it = target.keys.iterator()
            while (it.hasNext()) {
                val existing = it.next()
                if (existing != null && existing.equals(overrideKey, ignoreCase = true)) {
                    it.remove()
                }
            }
            target[overrideKey] = overrideVal
        }
    }

    // -------------------------------------------------------------------------
    // TvCloudShareResolver pure helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun detectDriveFromLineName(flag: String?): String {
        if (flag == null || flag.trim().isEmpty()) return ""
        val lower = flag.trim().lowercase(Locale.ROOT)
        if (lower.contains("夸父") ||
            lower.contains("夸克") ||
            lower.contains("quark") ||
            lower.contains("kuake")
        ) {
            return "quark"
        }
        if (lower.contains("优汐") ||
            lower.contains("优视") ||
            lower.contains("ucpan") ||
            lower.contains("uc4k") ||
            lower.contains("ucgo") ||
            lower.startsWith("uc") ||
            lower.contains(" uc") ||
            lower.contains("_uc") ||
            lower.contains("-uc")
        ) {
            return "uc"
        }
        if (lower.contains("嘟嘟") || lower.contains("百度") || lower.contains("baidu")) {
            return "baidu"
        }
        if (lower.contains("阿狸") ||
            lower.contains("阿里") ||
            lower.contains("aliyun") ||
            lower.contains("alipan")
        ) {
            return "ali"
        }
        if (lower.contains("115")) return "115"
        if (lower.contains("天翼") || lower.contains("189") || lower.contains("tianyi")) return "189"
        if (lower.contains("移动") ||
            lower.contains("139") ||
            lower.contains("和彩云") ||
            lower.contains("ydyun")
        ) {
            return "139"
        }
        if (lower.contains("123")) return "123"
        if (lower.contains("迅雷") || lower.contains("thunder") || lower.contains("xunlei")) {
            return "thunder"
        }
        if (lower.contains("光鸭") || lower.contains("pikpak") || lower.contains("guangya")) {
            return "pikpak"
        }
        return ""
    }

    @JvmStatic
    fun isFtyLocalProxyUrl(address: String?): Boolean {
        if (address == null || address.trim().isEmpty()) return false
        return try {
            val normalized = Cms.normalizeHttp(address.trim())
            val uri = URI.create(normalized)
            "http".equals(uri.scheme, ignoreCase = true) &&
                "127.0.0.1" == uri.host &&
                uri.userInfo == null &&
                uri.port in 6677..6999
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun parseClientRange(rangeHeader: String?): LongArray? {
        if (rangeHeader == null) return null
        val s = rangeHeader.trim()
        if (!s.regionMatches(0, "bytes=", 0, 6, ignoreCase = true)) return null
        val spec = s.substring(6).trim()
        if (spec.isEmpty() || spec.indexOf(',') >= 0) return null
        val dash = spec.indexOf('-')
        if (dash <= 0) return null
        return try {
            val start = spec.substring(0, dash).trim().toLong()
            val endStr = spec.substring(dash + 1).trim()
            val end = if (endStr.isEmpty()) -1L else endStr.toLong()
            if (start < 0L || (end >= 0L && end < start)) null else longArrayOf(start, end)
        } catch (_: NumberFormatException) {
            null
        }
    }

    @JvmStatic
    fun parseContentRange(header: String?): LongArray? {
        if (header == null) return null
        val s = header.trim()
        if (!s.regionMatches(0, "bytes ", 0, 6, ignoreCase = true)) return null
        val body = s.substring(6).trim()
        val slash = body.indexOf('/')
        if (slash <= 0 || slash + 1 >= body.length) return null
        val totalStr = body.substring(slash + 1).trim()
        if (totalStr == "*") return null
        val span = body.substring(0, slash).trim()
        val dash = span.indexOf('-')
        if (dash <= 0 || dash + 1 >= span.length) return null
        return try {
            val start = span.substring(0, dash).trim().toLong()
            val end = span.substring(dash + 1).trim().toLong()
            val total = totalStr.toLong()
            if (start < 0L || end < start || total <= end) null else longArrayOf(start, end, total)
        } catch (_: NumberFormatException) {
            null
        }
    }

    @JvmStatic
    fun shouldPreferOriginalOverTranscoded4k(
        topTranscoded: JSONObject?,
        hwSupportsAvc4k60: Boolean
    ): Boolean {
        if (hwSupportsAvc4k60 || topTranscoded == null) return false
        val res = topTranscoded.optString("resolution", "").trim().lowercase(Locale.ROOT)
        val vi = topTranscoded.optJSONObject("video_info")
        val width = vi?.optInt("width", 0) ?: 0
        val fps = vi?.optDouble("fps", 0.0) ?: 0.0
        val codec = vi?.let {
            it.optString("video_codec", it.optString("codec", it.optString("vcodec", "")))
                .trim()
                .lowercase(Locale.ROOT)
        }.orEmpty()
        val is4k = res == "4k" || width >= 3000
        if (!is4k) return false
        val isHevc = codec.contains("265") ||
            codec.contains("hevc") ||
            codec.contains("hev1") ||
            codec.contains("hvc1")
        if (isHevc) return false
        return fps <= 0.0 || fps > 32.0
    }
}
