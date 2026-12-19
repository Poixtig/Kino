/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.net.Uri
import androidx.media3.common.PlaybackException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.regex.Pattern

/**
 * Pure media codec/container/language formatters, container routing heuristics, and buffer profile
 * policies extracted from [MoviePlayer].
 */
object KinoMediaCodecFormatter {
    private val CHECK_PREFIX_REGEX = Regex("^✓\\s*")
    private val CONTAINER_EXT_PATTERN: Pattern =
        Pattern.compile("(?i)\\.(mkv|mp4|m4v|webm|avi|mov|flv|ts|m2ts)(?:$|[^a-z0-9])")

    private val QUERY_CONTAINER_EXT_PATTERN: Pattern =
        Pattern.compile("(?i)\\.(mkv|mp4|m4v|webm|avi|mov|flv|m2ts)(?:$|[^a-z0-9])")

    @JvmStatic
    fun shortVideoCodec(mime: String?): String {
        if (mime == null) return ""
        val m = mime.lowercase(Locale.ROOT)
        if (m.contains("dolby-vision") || m.contains("dvhe") || m.contains("dvh1")) return "杜比视界"
        if (m.contains("hevc") || m.contains("h265")) return "HEVC"
        if (m.contains("avc") || m.contains("h264")) return "H.264"
        if (m.contains("av01") || m.contains("av1")) return "AV1"
        if (m.contains("vp9")) return "VP9"
        if (m.contains("mp4v")) return "MPEG4"
        return ""
    }

    @JvmStatic
    fun formatChannelLayout(ch: Int): String {
        return when {
            ch == 8 -> "7.1"
            ch == 6 -> "5.1"
            ch == 2 -> "2.0"
            ch == 1 -> "1.0"
            ch > 0 -> "$ch 声道"
            else -> ""
        }
    }

    @JvmStatic
    fun detailedAudioCodec(mime: String?, codecs: String?): String {
        val m = mime?.lowercase(Locale.ROOT) ?: ""
        val c = codecs?.lowercase(Locale.ROOT) ?: ""
        if (m.contains("truehd") || c.contains("truehd") || c.contains("mlp")) return "杜比 TrueHD"
        if (m.contains("eac3-joc") || c.contains("ec+3")) return "杜比全景声"
        if (m.contains("eac3") || c.contains("ec-3")) return "杜比 E-AC-3"
        if (m.contains("ac3") || c.contains("ac-3")) return "杜比 AC-3"
        if (m.contains("dts.hd")
            || m.contains("dts-hd")
            || m.contains("dtshd")
            || c.contains("dtsh")
            || c.contains("dtsl")
        ) {
            return "DTS-HD"
        }
        if (m.contains("dts-x") || c.contains("dtsx")) return "DTS:X"
        if (m.contains("dts") || c.contains("dtsc")) return "DTS"
        if (m.contains("pcm") || m.contains("raw")) return "LPCM 无损"
        if (m.contains("flac")) return "FLAC 无损"
        if (m.contains("opus")) return "Opus"
        if (m.contains("mp4a") || m.contains("aac")) return "AAC"
        if (m.contains("mpeg") || m.contains("mp3")) return "MP3"
        return ""
    }

    @JvmStatic
    fun shortAudioCodec(mime: String?): String = detailedAudioCodec(mime, null)

    @JvmStatic
    fun detectKnownContainer(epName: String?, address: Uri?): String {
        var candidate = matchContainerToken(epName, CONTAINER_EXT_PATTERN)
        if (candidate.isNotEmpty()) return candidate
        if (address != null) {
            candidate = matchContainerToken(address.path, CONTAINER_EXT_PATTERN)
            if (candidate.isNotEmpty()) return candidate
            candidate = matchContainerToken(address.query, QUERY_CONTAINER_EXT_PATTERN)
            if (candidate.isNotEmpty()) return candidate
        }
        return ""
    }

    private fun matchContainerToken(input: String?, pattern: Pattern): String {
        if (input.isNullOrEmpty()) return ""
        val m = pattern.matcher(input)
        if (!m.find()) return ""
        val ext = m.group(1)?.lowercase(Locale.ROOT) ?: return ""
        return when (ext) {
            "mkv" -> "MKV"
            "mp4", "m4v" -> "MP4"
            "webm" -> "WebM"
            "avi" -> "AVI"
            "mov" -> "MOV"
            "flv" -> "FLV"
            "ts", "m2ts" -> "TS"
            else -> ""
        }
    }

    @JvmStatic
    fun readableLanguage(lang: String?): String {
        if (lang == null) return ""
        val l = lang.trim().lowercase(Locale.ROOT)
        if (l.isEmpty() || l == "und" || l == "unknown") return ""
        if (l == "zh-hans" || l == "zh-cn" || l == "zh_cn" || l == "chs") return "简体中文"
        if (l == "zh-hant" || l == "zh-tw" || l == "zh_tw" || l == "zh-hk" || l == "cht") {
            return "繁体中文"
        }
        if (l == "yue" || l.startsWith("yue-")) return "粤语"
        if (l == "zh" || l.startsWith("zh-") || l == "zho" || l == "chi" || l == "cmn") return "中文"
        if (l == "en" || l.startsWith("en-") || l == "eng") return "英语"
        if (l == "ja" || l.startsWith("ja-") || l == "jpn") return "日语"
        if (l == "ko" || l.startsWith("ko-") || l == "kor") return "韩语"
        if (l == "fr" || l == "fre" || l == "fra") return "法语"
        if (l == "de" || l == "ger" || l == "deu") return "德语"
        if (l == "es" || l == "spa") return "西班牙语"
        if (l == "ru" || l == "rus") return "俄语"
        if (l == "th" || l == "tha") return "泰语"
        if (l == "vi" || l == "vie") return "越南语"
        return lang.trim()
    }

    @JvmStatic
    fun disambiguateDuplicateTrackLabels(labels: MutableList<String>) {
        val totals = HashMap<String, Int>()
        for (raw in labels) {
            val clean = raw.replaceFirst(CHECK_PREFIX_REGEX, "")
            val cur = totals[clean]
            totals[clean] = if (cur == null) 1 else cur + 1
        }
        val seen = HashMap<String, Int>()
        for (i in labels.indices) {
            val raw = labels[i]
            val checked = raw.startsWith("✓")
            val clean = if (checked) raw.replaceFirst(CHECK_PREFIX_REGEX, "") else raw
            val total = totals[clean]
            if (total != null && total > 1) {
                val prev = seen[clean]
                val ord = if (prev == null) 1 else prev + 1
                seen[clean] = ord
                val dot = clean.indexOf(" · ")
                val numbered =
                    if (dot > 0) {
                        clean.substring(0, dot) + " #" + ord + clean.substring(dot)
                    } else {
                        "$clean #$ord"
                    }
                labels[i] = (if (checked) "✓ " else "") + numbered
            }
        }
    }

    @JvmStatic
    fun isSystemPlayerUnsupportedContainer(
        url: String?,
        episodeName: String?,
        declaredMime: String?,
    ): Boolean {
        val mime = declaredMime?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (mime == "application/x-iso9660-image"
            || mime.contains("iso9660")
            || mime.contains("bdmv")
        ) {
            return true
        }
        var path = url?.trim()?.lowercase(Locale.ROOT) ?: ""
        val q = path.indexOf('?')
        if (q >= 0) path = path.substring(0, q)
        val h = path.indexOf('#')
        if (h >= 0) path = path.substring(0, h)
        val epLower = episodeName?.trim()?.lowercase(Locale.ROOT) ?: ""
        return path.endsWith(".iso")
            || path.endsWith(".bdmv")
            || path.endsWith(".m2ts")
            || path.endsWith(".mpls")
            || path.contains("/bdmv/")
            || path.endsWith("/index.bdmv")
            || epLower.endsWith(".iso")
            || epLower.endsWith(".m2ts")
            || epLower.contains("index.bdmv")
    }

    @JvmStatic
    fun retryUnverifiedManifest(
        ambiguousName: Boolean,
        verifiedType: Boolean,
        errorCode: Int,
    ): Boolean {
        return ambiguousName
            && !verifiedType
            && (errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
                || errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED)
    }

    @JvmStatic
    fun shouldRetryAsHlsFallback(mediaMime: String?, episodeName: String?, address: Uri?): Boolean {
        if (address == null) return false
        return shouldRetryAsHlsFallback(
            mediaMime,
            episodeName,
            address.scheme,
            address.host,
            address.path,
            address.query,
            address.toString(),
        )
    }

    @JvmStatic
    fun shouldRetryAsHlsFallback(
        mediaMime: String?,
        episodeName: String?,
        scheme: String?,
        host: String?,
        path: String?,
        query: String?,
        fullUrl: String?,
    ): Boolean {
        if (!mediaMime.isNullOrEmpty()) return false
        if (!"http".equals(scheme, ignoreCase = true) && !"https".equals(scheme, ignoreCase = true)) {
            return false
        }
        val fullLower = fullUrl?.lowercase(Locale.ROOT) ?: ""
        if (fullLower.contains("m3u8") || fullLower.contains("hls")) return true
        if (matchContainerToken(episodeName, CONTAINER_EXT_PATTERN).isNotEmpty()
            || matchContainerToken(path, CONTAINER_EXT_PATTERN).isNotEmpty()
            || matchContainerToken(query, QUERY_CONTAINER_EXT_PATTERN).isNotEmpty()
        ) {
            return false
        }
        val hostLower = host?.lowercase(Locale.ROOT) ?: ""
        if (isCloudDriveOrLocalProxyHost(hostLower, fullLower)) return false
        return true
    }

    @JvmStatic
    fun isCloudDriveOrLocalProxyContainer(address: Uri?, fullLower: String?): Boolean {
        if (fullLower.isNullOrEmpty()) return false
        if (fullLower.contains("m3u8") || fullLower.contains(".mpd")) return false
        val host = address?.host?.lowercase(Locale.ROOT) ?: ""
        return isCloudDriveOrLocalProxyHost(host, fullLower)
    }

    private fun isCloudDriveOrLocalProxyHost(host: String, fullLower: String): Boolean {
        if (fullLower.isEmpty()) return false
        if (fullLower.contains("m3u8") || fullLower.contains(".mpd")) return false
        if ((host == "127.0.0.1" || host == "localhost")
            && (fullLower.contains("/proxy") || fullLower.contains("/iso/"))
        ) {
            return true
        }
        return host.contains("quark.cn")
            || host.contains("uc.cn")
            || host.contains("aliyundrive")
            || host.contains("alipan")
            || host.contains("baidupcs")
            || host.contains("pcs.baidu")
            || host.contains("115.com")
            || host.contains("115cdn")
            || host.contains("123pan")
            || host.contains("189.cn")
            || host.contains("139.com")
            || host.contains("xunlei")
            || host.contains("pikpak")
            || host.contains("mypikpak")
            || fullLower.contains("/dav/")
            || fullLower.contains("webdav")
    }

    @JvmStatic
    fun sanitizeHeadersForAddress(
        address: Uri?,
        sourceHeaders: Map<String, String>,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>(sourceHeaders)
        if (address != null && ProxyAddress.isLoopbackHost(address.host)) {
            val originIt = out.entries.iterator()
            while (originIt.hasNext()) {
                val e = originIt.next()
                if ("Origin".equals(e.key, ignoreCase = true)) {
                    val v = e.value
                    originIt.remove()
                    if (v.isNotEmpty()) out["X-Movie-Origin"] = v
                    break
                }
            }
            val hostIt = out.entries.iterator()
            while (hostIt.hasNext()) {
                val e = hostIt.next()
                if ("Host".equals(e.key, ignoreCase = true)) {
                    val v = e.value
                    hostIt.remove()
                    if (v.isNotEmpty()) out["X-Movie-Host"] = v
                    break
                }
            }
        }
        return out
    }

    @JvmStatic
    fun resolveLoadControlProfile(
        memoryClassMb: Int,
        lowRamDevice: Boolean,
        userBufferSeconds: Int,
        ijkMode: Boolean,
    ): MoviePlayer.LoadControlProfile {
        if (lowRamDevice || (memoryClassMb in 1..128)) {
            return MoviePlayer.LoadControlProfile(
                6000,
                15000,
                if (ijkMode) 400 else 500,
                if (ijkMode) 800 else 1000,
                16 * 1024 * 1024,
                false,
                0,
            )
        }
        if (memoryClassMb in 1..511) {
            return MoviePlayer.LoadControlProfile(
                15000,
                30000,
                if (ijkMode) 800 else 1000,
                if (ijkMode) 1800 else 2000,
                48 * 1024 * 1024,
                true,
                2000,
            )
        }
        val clampedSec = maxOf(50, minOf(150, if (userBufferSeconds > 0) userBufferSeconds else 50))
        val maxBufferMs = clampedSec * 1000
        return MoviePlayer.LoadControlProfile(
            50000,
            maxBufferMs,
            if (ijkMode) 1000 else 1500,
            if (ijkMode) 2000 else 2500,
            128 * 1024 * 1024,
            true,
            2000,
        )
    }

    @JvmStatic
    fun isPrematureProgressiveEnd(live: Boolean, positionMs: Int, durationMs: Int): Boolean {
        return !live
            && durationMs >= 60_000
            && positionMs >= 5_000
            && positionMs < durationMs - 15_000
    }

    @JvmStatic
    fun isSocketTimeout(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is SocketTimeoutException) return true
            cur = cur.cause
            depth++
        }
        return false
    }
}
