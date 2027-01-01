// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address
import java.net.NetworkInterface
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin live TV quality optimization policy: channel name normalization, cross-source channel
 * aggregation, `udpxy` multicast-to-unicast rewriting, IPv6 reachability awareness, and
 * measured-resolution stream ranking.
 */
object LiveQualityPolicy {
    const val MERGED_SOURCE_URL = "kino://live-merged"
    const val MERGED_SOURCE_NAME = "智能聚合 · 高清优选"
    private const val MAX_METRICS_ENTRIES = 400
    private const val FAILURE_COOLDOWN_MS = 30L * 60L * 1000L

    @Volatile private var ipv6CheckedAtMs = 0L
    @Volatile private var cachedHasIpv6 = false

    private val CCTV_NUMERIC = Pattern.compile("(?i)^CCTV[-\\s_]*0*([1-9]|1[0-7])(?![0-9+]).*$")
    private val NOISE_BRACKETS = Pattern.compile(
        "(?i)[\\[\\(（【]\\s*(?:8K|4K|2K|UHD|FHD|HD|SD|1080[PI]?|720P?|576P?|480P?|" +
            "50FPS|60FPS|25FPS|HEVC|H\\.?265|H\\.?264|AVC|HDR|HLG|" +
            "超高清|超清|高清|标清|流畅|蓝光|原画|高码|低码|" +
            "IPV6|IPV4|V6|V4|组播|单播|备用|主线|专线|电信|联通|移动|广电|[0-9]+M)" +
            "[\\s/·\\-A-Z0-9]*[\\]\\)）】]"
    )
    private val TRAILING_QUALITY_TOKENS = Pattern.compile(
        "(?i)(?:[\\s\\-_·]+(?:FHD|UHD|HD|SD|1080[PI]?|720P?|576P?|HEVC|H\\.?265|" +
            "50FPS|60FPS|IPV6|IPV4|高清|超清|标清|蓝光|原画|高码|备用))+$"
    )
    private val VOLATILE_QUERY_KEY = Pattern.compile(
        "(?i)^(token|sign|signature|auth|auth_key|wssecret|wstime|txsecret|txtime|" +
            "timestamp|ts|t|expires|expire|nonce|salt)$"
    )
    private val CCTV_8K = Pattern.compile("^CCTV[-\\s_]*8K.*")
    private val CCTV_4K = Pattern.compile("^CCTV[-\\s_]*4K.*")
    private val CCTV_5_PLUS = Pattern.compile("^CCTV[-\\s_]*5\\+.*")
    private val CCTV_4 = Pattern.compile("^CCTV[-\\s_]*0*4(?![0-9]).*")
    private val WEISHI_4K = Pattern.compile("(?i).*卫视[-\\s]*4K.*")
    private val BRACKET_4K = Pattern.compile("(?i).*\\[\\s*4K\\s*\\].*")
    private val PREFIX_SEP = Pattern.compile("[\\s\\-_·]+")
    private val MULTI_SPACE = Pattern.compile("\\s{2,}")
    private val CLEARKEY_DELIM = Pattern.compile("[,;\\s]+")
    private val TOKEN_V6 = Pattern.compile(".*(?<![A-Z0-9])V6(?![A-Z0-9]).*")
    private val TOKEN_HD = Pattern.compile(".*(?<![A-Z])HD(?![A-Z]).*")
    private val TOKEN_SD = Pattern.compile(".*(?<![A-Z])SD(?![A-Z]).*")

    class Metrics {
        @JvmField var width = 0
        @JvmField var height = 0
        @JvmField var firstFrameMs = 0
        @JvmField var okAt = 0L
        @JvmField var failCount = 0
        @JvmField var failAt = 0L

        fun maxEdge(): Int = max(width, height)

        fun minEdge(): Int = if (width > 0 && height > 0) min(width, height) else 0

        fun resolutionBadge(): String {
            val longEdge = maxEdge()
            val shortEdge = minEdge()
            return when {
                longEdge >= 3800 || shortEdge >= 2000 -> "实测4K"
                longEdge >= 2500 || shortEdge >= 1400 -> "实测2K"
                longEdge >= 1900 || shortEdge >= 1000 -> "实测1080P"
                longEdge >= 1200 || shortEdge >= 700 -> "实测720P"
                longEdge > 0 -> "实测${height}P"
                else -> ""
            }
        }
    }

    class CustomLiveSource(name: String?, url: String?) {
        @JvmField val name: String = name?.trim().orEmpty()
        @JvmField val url: String = url?.trim().orEmpty()
    }

    class NamedCatalog(sourceName: String?, @JvmField val catalog: LiveCatalog.Catalog?) {
        @JvmField val sourceName: String = sourceName?.trim().orEmpty()
    }

    private class IndexedStream(
        val stream: LiveCatalog.Stream,
        val originalIndex: Int,
        val score: Int
    )

    /** Normalizes a channel title so variants across subscriptions merge into one logical channel. */
    @JvmStatic
    fun canonicalChannelName(rawName: String?): String {
        if (rawName == null) return "未命名频道"
        var s = rawName.trim()
        if (s.isEmpty()) return "未命名频道"
        s = NOISE_BRACKETS.matcher(s).replaceAll(" ").trim()
        val upper = s.uppercase(Locale.ROOT)

        if (upper.startsWith("CCTV")) {
            if (CCTV_8K.matcher(upper).matches()) return "CCTV-8K"
            if (CCTV_4K.matcher(upper).matches()) return "CCTV-4K"
            if (CCTV_5_PLUS.matcher(upper).matches() || upper.contains("CCTV5+")) return "CCTV-5+"
            if (CCTV_4.matcher(upper).matches()) {
                if (s.contains("欧洲") || upper.contains("EURO")) return "CCTV-4欧洲"
                if (s.contains("美洲") || upper.contains("AMER")) return "CCTV-4美洲"
                return "CCTV-4"
            }
            val m = CCTV_NUMERIC.matcher(s)
            if (m.matches()) {
                val num = m.group(1)
                if (num != null) return "CCTV-${num.toInt()}"
            }
        }

        if (upper.startsWith("CGTN")) {
            return when {
                s.contains("纪录") || upper.contains("DOC") -> "CGTN纪录"
                s.contains("法语") || upper.contains("FRAN") -> "CGTN法语"
                s.contains("西语") || s.contains("西班牙") || upper.contains("ESP") -> "CGTN西语"
                s.contains("阿语") || s.contains("阿拉伯") || upper.contains("ARAB") -> "CGTN阿语"
                s.contains("俄语") || upper.contains("RUS") -> "CGTN俄语"
                else -> "CGTN"
            }
        }

        val stripped = TRAILING_QUALITY_TOKENS.matcher(s).replaceAll("").trim()
        if (stripped.isNotEmpty()) s = stripped

        if (s.contains("卫视")) {
            val dedicated4k = WEISHI_4K.matcher(s).matches() && !BRACKET_4K.matcher(rawName).matches()
            val idx = s.indexOf("卫视")
            val prefix = PREFIX_SEP.matcher(s.substring(0, idx)).replaceAll("").trim()
            if (prefix.isNotEmpty() && prefix.length <= 8) {
                return if (dedicated4k) "${prefix}卫视4K" else "${prefix}卫视"
            }
        }

        return MULTI_SPACE.matcher(s).replaceAll(" ").trim()
    }

    @JvmStatic
    fun standardGroupForChannel(canonicalName: String?, originalGroup: String?): String {
        if (canonicalName != null) {
            if (canonicalName.startsWith("CCTV-") || canonicalName.startsWith("CGTN")) {
                return "央视频道"
            }
            if (canonicalName.endsWith("卫视") || canonicalName.endsWith("卫视4K")) {
                return "卫视频道"
            }
        }
        val g = originalGroup?.trim().orEmpty()
        return g.ifEmpty { "精选频道" }
    }

    @JvmStatic
    fun isMulticastUrl(url: String?): Boolean {
        if (url == null) return false
        val t = url.trim().lowercase(Locale.ROOT)
        return t.startsWith("rtp://") || t.startsWith("udp://")
    }

    @JvmStatic
    fun isEmbyLiveUrl(url: String?): Boolean =
        url?.trim()?.lowercase(Locale.ROOT)?.startsWith("mmemby://live?") == true

    @JvmStatic
    fun isClearKeyScheme(scheme: String?): Boolean {
        if (scheme == null) return false
        val s = scheme.trim().lowercase(Locale.ROOT)
        return s == "clearkey" || s == "org.w3.clearkey" || s == "e2719d58-a985-b3c9-781a-b030af78d30e"
    }

    @JvmStatic
    fun normalizeClearKeyJwkJson(rawLicenseKey: String?): String? {
        if (rawLicenseKey == null) return null
        val trimmed = rawLicenseKey.trim()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        if (trimmed.startsWith("{")) {
            return try {
                val jwk = JSONObject(trimmed)
                val keys = jwk.optJSONArray("keys")
                if (keys != null && keys.length() > 0) {
                    if (!jwk.has("type")) jwk.put("type", "temporary")
                    jwk.toString()
                } else {
                    null
                }
            } catch (_: Exception) {
                null
            }
        }
        val keys = JSONArray()
        for (entry in CLEARKEY_DELIM.split(trimmed)) {
            val colon = entry.indexOf(':')
            if (colon <= 0 || colon >= entry.length - 1) continue
            val kidBytes = decodeHex16(entry.substring(0, colon)) ?: continue
            val keyBytes = decodeHex16(entry.substring(colon + 1)) ?: continue
            try {
                keys.put(
                    JSONObject()
                        .put("kty", "oct")
                        .put("kid", base64UrlNoPad(kidBytes))
                        .put("k", base64UrlNoPad(keyBytes))
                )
            } catch (_: Exception) {
            }
        }
        if (keys.length() == 0) return null
        return try {
            JSONObject().put("keys", keys).put("type", "temporary").toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeHex16(raw: String?): ByteArray? {
        if (raw == null) return null
        val hex = raw.replace("-", "").trim()
        if (hex.length != 32) return null
        val out = ByteArray(16)
        for (i in 0 until 16) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun base64UrlNoPad(data: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val sb = StringBuilder((data.size * 4 + 2) / 3)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xFF
            val b1 = if (i < data.size) data[i++].toInt() and 0xFF else -1
            val b2 = if (i < data.size) data[i++].toInt() and 0xFF else -1
            sb.append(alphabet[b0 ushr 2])
            if (b1 < 0) {
                sb.append(alphabet[(b0 and 0x03) shl 4])
            } else {
                sb.append(alphabet[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                if (b2 < 0) {
                    sb.append(alphabet[(b1 and 0x0F) shl 2])
                } else {
                    sb.append(alphabet[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                    sb.append(alphabet[b2 and 0x3F])
                }
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun mimeFromKodiProps(options: Map<String, String>?): String {
        if (options.isNullOrEmpty()) return ""
        var manifest = ""
        for ((k, v) in options) {
            if (k.equals("inputstream.adaptive.manifest_type", ignoreCase = true)) {
                manifest = v.trim().lowercase(Locale.ROOT)
                break
            }
        }
        return when (manifest) {
            "mpd", "dash" -> "application/dash+xml"
            "hls" -> "application/x-mpegURL"
            "ism", "smooth" -> "application/vnd.ms-sstr+xml"
            else -> ""
        }
    }

    @JvmStatic
    fun buildDrmFromKodiProps(options: Map<String, String>?): JSONObject? {
        if (options.isNullOrEmpty()) return null
        var licenseType = ""
        var licenseKey = ""
        for ((rawK, rawV) in options) {
            val k = rawK.trim().lowercase(Locale.ROOT)
            if (k == "inputstream.adaptive.license_type") {
                licenseType = rawV.trim()
            } else if (k == "inputstream.adaptive.license_key") {
                licenseKey = rawV.trim()
            }
        }
        if (licenseType.isEmpty() || licenseKey.isEmpty()) return null
        try {
            val drm = JSONObject()
            val scheme = if (isClearKeyScheme(licenseType)) "clearkey" else licenseType
            drm.put("scheme", scheme)
            if (isClearKeyScheme(licenseType)) {
                val jwk = normalizeClearKeyJwkJson(licenseKey)
                if (jwk != null) {
                    drm.put("clearKeyJson", jwk)
                    return drm
                }
            }
            val sections = licenseKey.split('|')
            val urlPart = sections[0].trim()
            if (urlPart.startsWith("http://", ignoreCase = true) ||
                urlPart.startsWith("https://", ignoreCase = true)
            ) {
                drm.put("licenseUrl", urlPart)
                if (sections.size >= 2 && sections[1].trim().isNotEmpty()) {
                    val headers = JSONObject()
                    for (kv in sections[1].split('&')) {
                        val eq = kv.indexOf('=')
                        if (eq > 0) {
                            val hk = kv.substring(0, eq).trim()
                            val hv = kv.substring(eq + 1).trim()
                            if (hk.isNotEmpty() && hv.isNotEmpty()) headers.put(hk, hv)
                        }
                    }
                    if (headers.length() > 0) drm.put("headers", headers)
                }
                return drm
            }
        } catch (_: Exception) {
        }
        return null
    }

    @JvmStatic
    fun normalizeUdpxyBase(raw: String?): String {
        if (raw == null) return ""
        var t = raw.trim()
        if (t.isEmpty()) return ""
        if (!t.startsWith("http://", ignoreCase = true) && !t.startsWith("https://", ignoreCase = true)) {
            t = "http://$t"
        }
        while (t.endsWith("/")) t = t.substring(0, t.length - 1)
        val lower = t.lowercase(Locale.ROOT)
        if (lower.endsWith("/rtp") || lower.endsWith("/udp")) {
            t = t.substring(0, t.length - 4)
        }
        val uri = try {
            URI.create(t)
        } catch (_: Exception) {
            throw IllegalArgumentException("组播代理地址格式无效")
        }
        val scheme = uri.scheme
        val host = uri.host
        if (scheme == null ||
            (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) ||
            host.isNullOrEmpty()
        ) {
            throw IllegalArgumentException("请输入有效的 udpxy 地址（例如 http://…:4022）")
        }
        return t
    }

    @JvmStatic
    fun rewriteMulticastUrl(rawUrl: String?, udpxyBase: String?): String {
        if (rawUrl == null) return ""
        val trimmed = rawUrl.trim()
        if (!isMulticastUrl(trimmed)) return trimmed
        val base = try {
            normalizeUdpxyBase(udpxyBase)
        } catch (_: Exception) {
            return trimmed
        }
        if (base.isEmpty()) return trimmed
        val proto = trimmed.substring(0, 3).lowercase(Locale.ROOT)
        var rest = trimmed.substring(6).trim()
        if (rest.startsWith("@")) rest = rest.substring(1)
        while (rest.startsWith("/")) rest = rest.substring(1)
        if (rest.isEmpty()) return trimmed
        return "$base/$proto/$rest"
    }

    @JvmStatic
    fun isIpv6LiteralUrl(url: String?): Boolean {
        if (url == null) return false
        val t = url.trim()
        val schemeIdx = t.indexOf("://")
        if (schemeIdx < 0) return false
        var after = t.substring(schemeIdx + 3)
        val at = after.indexOf('@')
        val slash = after.indexOf('/')
        if (at >= 0 && (slash < 0 || at < slash)) {
            after = after.substring(at + 1)
        }
        return after.startsWith("[")
    }

    @JvmStatic
    fun isIpv6Stream(url: String?, label: String?): Boolean {
        if (isIpv6LiteralUrl(url)) return true
        val combined = "${url.orEmpty()} ${label.orEmpty()}".uppercase(Locale.ROOT)
        return combined.contains("IPV6") || TOKEN_V6.matcher(combined).matches()
    }

    @JvmStatic
    fun hasGlobalIpv6Connectivity(): Boolean {
        val now = System.currentTimeMillis()
        if (now - ipv6CheckedAtMs < 60000L) return cachedHasIpv6
        var found = false
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements() && !found) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet6Address &&
                        !addr.isLoopbackAddress &&
                        !addr.isLinkLocalAddress &&
                        !addr.isSiteLocalAddress &&
                        !addr.isMulticastAddress
                    ) {
                        val raw = addr.address
                        if (raw != null && raw.size == 16 && (raw[0].toInt() and 0xE0) == 0x20) {
                            found = true
                            break
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        cachedHasIpv6 = found
        ipv6CheckedAtMs = now
        return found
    }

    @JvmStatic
    fun scoreStream(
        stream: LiveCatalog.Stream?,
        channelHint: String?,
        udpxyBase: String?,
        hasIpv6: Boolean,
        metricsMap: Map<String, Metrics>?,
        preferHighQuality: Boolean,
        nowMs: Long
    ): Int {
        if (stream == null || stream.url.isNullOrEmpty()) return -10000
        val rawUrl = stream.url.trim()
        val rawMulticast = isMulticastUrl(rawUrl)
        val effectiveUrl = rewriteMulticastUrl(rawUrl, udpxyBase)
        if (rawMulticast && isMulticastUrl(effectiveUrl)) return -5000
        if (!hasIpv6 && isIpv6LiteralUrl(effectiveUrl)) return -4000
        var score = 0
        if (rawMulticast && !isMulticastUrl(effectiveUrl)) {
            score += 2800
        } else if (isEmbyLiveUrl(rawUrl)) {
            score += 2600
        }
        val m = metricsMap?.get(metricKey(effectiveUrl))
        if (m != null) {
            if (m.failCount > 0 && nowMs - m.failAt <= FAILURE_COOLDOWN_MS) {
                score -= 2000 * min(4, m.failCount)
            }
            val longEdge = m.maxEdge()
            val shortEdge = m.minEdge()
            when {
                longEdge >= 3800 || shortEdge >= 2000 -> score += if (preferHighQuality) 3200 else 1200
                longEdge >= 2500 || shortEdge >= 1400 -> score += if (preferHighQuality) 2700 else 1100
                longEdge >= 1900 || shortEdge >= 1000 -> score += if (preferHighQuality) 2400 else 1000
                longEdge >= 1200 || shortEdge >= 700 -> score += 900
                longEdge > 0 -> score += 200
            }
            when {
                m.firstFrameMs in 1..900 -> score += 360
                m.firstFrameMs in 901..2000 -> score += 200
                m.firstFrameMs in 2001..3500 -> score += 80
                m.firstFrameMs > 5000 -> score -= 350
            }
        }

        if (preferHighQuality) {
            val combined = "${stream.label.orEmpty()} ${channelHint.orEmpty()} $rawUrl".uppercase(Locale.ROOT)
            val measuredLow = m != null && m.maxEdge() > 0 && m.maxEdge() < 1500
            if (!measuredLow) {
                when {
                    combined.contains("8K") || combined.contains("4K") ||
                        combined.contains("UHD") || combined.contains("2160") -> score += 1800
                    combined.contains("1080") || combined.contains("FHD") ||
                        combined.contains("蓝光") || combined.contains("原画") ||
                        combined.contains("超清") || combined.contains("HEVC") ||
                        combined.contains("50FPS") || combined.contains("60FPS") -> score += 1300
                    combined.contains("高清") || TOKEN_HD.matcher(combined).matches() -> score += 550
                }
            }
            if (combined.contains("720") || combined.contains("标清") ||
                combined.contains("流畅") || TOKEN_SD.matcher(combined).matches()
            ) {
                score -= 300
            }
            if (hasIpv6 && isIpv6Stream(effectiveUrl, stream.label)) score += 450
        }
        return score
    }

    @JvmStatic
    fun rankStreams(
        streams: List<LiveCatalog.Stream>?,
        channelHint: String?,
        udpxyBase: String?,
        hasIpv6: Boolean,
        metricsMap: Map<String, Metrics>?,
        preferHighQuality: Boolean
    ): List<LiveCatalog.Stream> {
        if (streams == null || streams.size <= 1) {
            return if (streams == null) Collections.emptyList() else ArrayList(streams)
        }
        val nowMs = System.currentTimeMillis()
        val indexed = ArrayList<IndexedStream>(streams.size)
        for (i in streams.indices) {
            val s = streams[i]
            indexed.add(
                IndexedStream(
                    s, i,
                    scoreStream(s, channelHint, udpxyBase, hasIpv6, metricsMap, preferHighQuality, nowMs)
                )
            )
        }
        indexed.sortWith { a, b ->
            if (b.score != a.score) b.score.compareTo(a.score) else a.originalIndex.compareTo(b.originalIndex)
        }
        return indexed.mapTo(ArrayList(indexed.size)) { it.stream }
    }

    @JvmStatic
    fun extractStaticQualityTag(label: String?, url: String?): String {
        val s = "${label.orEmpty()} ${url.orEmpty()}".uppercase(Locale.ROOT)
        return when {
            s.contains("8K") -> "8K"
            s.contains("4K") || s.contains("UHD") || s.contains("2160") -> "4K"
            s.contains("1080") || s.contains("FHD") || s.contains("蓝光") || s.contains("原画") -> "1080P"
            s.contains("720") -> "720P"
            s.contains("超清") || s.contains("高清") || TOKEN_HD.matcher(s).matches() -> "HD"
            else -> ""
        }
    }

    @JvmStatic
    fun formatStreamDisplayLabel(
        index: Int,
        stream: LiveCatalog.Stream?,
        udpxyBase: String?,
        metricsMap: Map<String, Metrics>?
    ): String {
        val sb = StringBuilder()
        val baseLabel = stream?.label?.trim().orEmpty()
        sb.append(baseLabel.ifEmpty { "线路 ${index + 1}" })
        if (stream == null) return sb.toString()
        val rawUrl = stream.url?.trim().orEmpty()
        val effectiveUrl = rewriteMulticastUrl(rawUrl, udpxyBase)
        val tags = ArrayList<String>()
        val upperBase = baseLabel.uppercase(Locale.ROOT)
        when {
            isMulticastUrl(rawUrl) -> tags.add(if (isMulticastUrl(effectiveUrl)) "组播(需udpxy)" else "组播单播")
            isEmbyLiveUrl(rawUrl) -> if (!upperBase.contains("EMBY")) tags.add("Emby直连")
            isIpv6Stream(effectiveUrl, baseLabel) && !upperBase.contains("IPV6") -> tags.add("IPv6")
        }
        if (buildDrmFromKodiProps(stream.options) != null && !upperBase.contains("CLEARKEY")) {
            tags.add("DASH高清")
        }
        val measured = metricsMap?.get(metricKey(effectiveUrl))?.resolutionBadge().orEmpty()
        if (measured.isNotEmpty()) {
            tags.add(measured)
        } else {
            val qTag = extractStaticQualityTag(baseLabel, rawUrl)
            if (qTag.isNotEmpty() && !upperBase.contains(qTag)) tags.add(qTag)
        }
        for (tag in tags) sb.append(" · ").append(tag)
        return sb.toString()
    }

    @JvmStatic
    fun mergeCatalogs(
        inputs: List<NamedCatalog>?,
        udpxyBase: String?,
        hasIpv6: Boolean,
        metricsMap: Map<String, Metrics>?,
        preferHighQuality: Boolean
    ): LiveCatalog.Catalog {
        val merged = LiveCatalog.Catalog()
        merged.origin = MERGED_SOURCE_URL
        val groupMap = LinkedHashMap<String, LiveCatalog.Group>()
        for (preset in arrayOf("央视频道", "卫视频道")) {
            val g = LiveCatalog.Group()
            g.name = preset
            groupMap[preset] = g
        }
        val channelByCanonical = LinkedHashMap<String, LiveCatalog.Channel>()
        val seenUrlsByCanonical = LinkedHashMap<String, MutableSet<String>>()

        if (inputs != null) {
            for (named in inputs) {
                val cat = named.catalog ?: continue
                if (!merged.options.containsKey("x-tvg-url") && cat.options.containsKey("x-tvg-url")) {
                    cat.options["x-tvg-url"]?.let { merged.options["x-tvg-url"] = it }
                }
                for (srcGroup in cat.groups) {
                    for (srcCh in srcGroup.channels) {
                        if (srcCh.streams.isEmpty()) continue
                        val canon = canonicalChannelName(srcCh.name)
                        val targetGroupName = standardGroupForChannel(canon, srcGroup.name)
                        var target = channelByCanonical[canon]
                        if (target == null) {
                            target = LiveCatalog.Channel()
                            target.name = canon
                            target.id = srcCh.id
                            target.logo = srcCh.logo
                            target.options.putAll(srcCh.options)
                            channelByCanonical[canon] = target
                            seenUrlsByCanonical[canon] = HashSet()
                            val grp = groupMap.getOrPut(targetGroupName) {
                                LiveCatalog.Group().also { it.name = targetGroupName }
                            }
                            grp.channels.add(target)
                        } else {
                            if (target.logo.isEmpty() && srcCh.logo.isNotEmpty()) target.logo = srcCh.logo
                            if (target.id.isEmpty() && srcCh.id.isNotEmpty()) target.id = srcCh.id
                            for (optKey in arrayOf("epg", "tvg-name", "catchup", "catchup-source", "catchup-days")) {
                                val incomingVal = srcCh.options[optKey]?.trim().orEmpty()
                                val currentVal = target.options[optKey]?.trim().orEmpty()
                                if (incomingVal.isNotEmpty() && currentVal.isEmpty()) {
                                    target.options[optKey] = incomingVal
                                }
                            }
                        }
                        val seenUrls = seenUrlsByCanonical.getOrPut(canon) { HashSet() }
                        val rawBadgeHint = extractStaticQualityTag(srcCh.name, "")
                        for (s in srcCh.streams) {
                            val sUrl = s?.url?.trim().orEmpty()
                            if (sUrl.isEmpty()) continue
                            val dedupKey = rewriteMulticastUrl(sUrl, udpxyBase)
                            if (!seenUrls.add(dedupKey)) continue
                            val copy = LiveCatalog.Stream()
                            copy.url = s.url
                            copy.headers.putAll(s.headers)
                            copy.options.putAll(s.options)
                            val lbl = StringBuilder()
                            if (named.sourceName.isNotEmpty()) lbl.append(named.sourceName)
                            val streamLabel = s.label?.trim().orEmpty()
                            if (streamLabel.isNotEmpty()) {
                                if (lbl.isNotEmpty()) lbl.append(' ')
                                lbl.append(streamLabel)
                            } else if (rawBadgeHint.isNotEmpty()) {
                                if (lbl.isNotEmpty()) lbl.append(' ')
                                lbl.append(rawBadgeHint)
                            }
                            copy.label = lbl.toString()
                            target.streams.add(copy)
                        }
                    }
                }
            }
        }

        for (g in groupMap.values) {
            if (g.channels.isEmpty()) continue
            if ("央视频道" == g.name) {
                g.channels.sortWith { a, b -> cctvSortOrder(a.name).compareTo(cctvSortOrder(b.name)) }
            }
            for (ch in g.channels) {
                val ranked = rankStreams(ch.streams, ch.name, udpxyBase, hasIpv6, metricsMap, preferHighQuality)
                ch.streams.clear()
                ch.streams.addAll(ranked)
            }
            merged.groups.add(g)
        }
        return merged
    }

    private fun cctvSortOrder(name: String?): Int {
        if (name == null) return 999
        return when (name) {
            "CCTV-4K" -> 18
            "CCTV-8K" -> 19
            "CCTV-5+" -> 6
            "CCTV-4欧洲" -> 41
            "CCTV-4美洲" -> 42
            else -> when {
                name.startsWith("CCTV-") -> try {
                    val n = name.substring(5).toInt()
                    if (n <= 5) n else n + 1
                } catch (_: Exception) {
                    500
                }
                name.startsWith("CGTN") -> 100
                else -> 500
            }
        }
    }

    @JvmStatic
    fun rankCatalogInPlace(
        catalog: LiveCatalog.Catalog?,
        udpxyBase: String?,
        hasIpv6: Boolean,
        metricsMap: Map<String, Metrics>?,
        preferHighQuality: Boolean
    ) {
        if (catalog == null) return
        for (g in catalog.groups) {
            for (ch in g.channels) {
                if (ch.streams.size <= 1) continue
                val ranked = rankStreams(ch.streams, ch.name, udpxyBase, hasIpv6, metricsMap, preferHighQuality)
                ch.streams.clear()
                ch.streams.addAll(ranked)
            }
        }
    }

    @JvmStatic
    fun metricKey(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        val trimmed = rawUrl.trim()
        var normalized = trimmed
        try {
            val qIdx = trimmed.indexOf('?')
            if (qIdx > 0) {
                val hashIdx = trimmed.indexOf('#', qIdx)
                val prefix = trimmed.substring(0, qIdx)
                val query = if (hashIdx > qIdx) trimmed.substring(qIdx + 1, hashIdx) else trimmed.substring(qIdx + 1)
                val kept = ArrayList<String>()
                for (part in query.split('&')) {
                    if (part.isEmpty()) continue
                    val eq = part.indexOf('=')
                    val k = if (eq > 0) part.substring(0, eq) else part
                    if (!VOLATILE_QUERY_KEY.matcher(k).matches()) kept.add(part)
                }
                kept.sort()
                normalized = if (kept.isEmpty()) prefix else "$prefix?${kept.joinToString("&")}"
            }
        } catch (_: Exception) {
        }
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(normalized.toByteArray(StandardCharsets.UTF_8))
            val hex = StringBuilder(24)
            for (i in 0 until 12) {
                hex.append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
            }
            hex.toString()
        } catch (_: Exception) {
            Integer.toHexString(normalized.hashCode())
        }
    }

    @JvmStatic
    fun parseMetrics(rawJson: String?): MutableMap<String, Metrics> {
        val out = LinkedHashMap<String, Metrics>()
        if (rawJson.isNullOrBlank()) return out
        try {
            val root = JSONObject(rawJson)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = root.optJSONObject(k) ?: continue
                val m = Metrics()
                m.width = max(0, item.optInt("w", 0))
                m.height = max(0, item.optInt("h", 0))
                m.firstFrameMs = max(0, item.optInt("ms", 0))
                m.okAt = max(0L, item.optLong("ok", 0L))
                m.failCount = max(0, item.optInt("fc", 0))
                m.failAt = max(0L, item.optLong("fa", 0L))
                out[k] = m
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun encodeMetrics(map: Map<String, Metrics>?): String {
        val root = JSONObject()
        if (map.isNullOrEmpty()) return "{}"
        var entries: List<Map.Entry<String, Metrics>> = ArrayList(map.entries)
        if (entries.size > MAX_METRICS_ENTRIES) {
            entries = entries.sortedWith { a, b ->
                max(b.value.okAt, b.value.failAt).compareTo(max(a.value.okAt, a.value.failAt))
            }.subList(0, MAX_METRICS_ENTRIES)
        }
        for ((k, m) in entries) {
            try {
                val item = JSONObject()
                if (m.width > 0) item.put("w", m.width)
                if (m.height > 0) item.put("h", m.height)
                if (m.firstFrameMs > 0) item.put("ms", m.firstFrameMs)
                if (m.okAt > 0) item.put("ok", m.okAt)
                if (m.failCount > 0) item.put("fc", m.failCount)
                if (m.failAt > 0) item.put("fa", m.failAt)
                root.put(k, item)
            } catch (_: Exception) {
            }
        }
        return root.toString()
    }

    @JvmStatic
    fun recordStreamSuccess(
        existingJson: String?,
        url: String?,
        width: Int,
        height: Int,
        firstFrameMs: Int,
        nowMs: Long
    ): String {
        val key = metricKey(url)
        if (key.isEmpty()) return existingJson ?: "{}"
        val map = parseMetrics(existingJson)
        val m = map[key] ?: Metrics()
        if (width > 0) m.width = width
        if (height > 0) m.height = height
        if (firstFrameMs > 0) m.firstFrameMs = firstFrameMs
        m.okAt = nowMs
        m.failCount = 0
        m.failAt = 0L
        map[key] = m
        return encodeMetrics(map)
    }

    @JvmStatic
    fun recordStreamFailure(existingJson: String?, url: String?, nowMs: Long): String {
        val key = metricKey(url)
        if (key.isEmpty()) return existingJson ?: "{}"
        val map = parseMetrics(existingJson)
        val m = map[key] ?: Metrics()
        m.failCount = min(10, m.failCount + 1)
        m.failAt = nowMs
        map[key] = m
        return encodeMetrics(map)
    }

    @JvmStatic
    fun parseCustomSources(
        sourcesJson: String?,
        legacyUrl: String?,
        legacyName: String?
    ): MutableList<CustomLiveSource> {
        val out = ArrayList<CustomLiveSource>()
        val seenUrls = HashSet<String>()
        if (!sourcesJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(sourcesJson)
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val u = item.optString("url", "").trim()
                    val n = item.optString("name", "自定义直播 ${i + 1}").trim()
                    if (u.isNotEmpty() && seenUrls.add(u)) {
                        out.add(CustomLiveSource(n.ifEmpty { "自定义直播源" }, u))
                    }
                }
            } catch (_: Exception) {
            }
        }
        val legU = legacyUrl?.trim().orEmpty()
        if (legU.isNotEmpty() && seenUrls.add(legU)) {
            val legN = legacyName?.trim().orEmpty()
            out.add(0, CustomLiveSource(legN.ifEmpty { "自定义直播源" }, legU))
        }
        return out
    }

    @JvmStatic
    fun encodeCustomSources(sources: List<CustomLiveSource>?): String {
        val arr = JSONArray()
        if (sources != null) {
            val seen = HashSet<String>()
            for (s in sources) {
                if (s.url.isEmpty() || !seen.add(s.url)) continue
                try {
                    arr.put(
                        JSONObject()
                            .put("name", s.name.ifEmpty { "自定义直播源" })
                            .put("url", s.url)
                    )
                } catch (_: Exception) {
                }
            }
        }
        return arr.toString()
    }
}
