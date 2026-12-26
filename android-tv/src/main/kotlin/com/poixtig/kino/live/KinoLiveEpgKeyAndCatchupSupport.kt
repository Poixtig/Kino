// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.live

import com.poixtig.kino.*

import java.io.IOException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * EPG channel matching keys, traditional-to-simplified character normalization, EPG URL
 * normalization, and Kodi/TiviMate catchup URL template expansion extracted from [LiveEpgService].
 */
internal object KinoLiveEpgKeyAndCatchupSupport {

    private val CATCHUP_FMT_CACHE: ThreadLocal<HashMap<String, SimpleDateFormat>> =
        object : ThreadLocal<HashMap<String, SimpleDateFormat>>() {
            override fun initialValue(): HashMap<String, SimpleDateFormat> = HashMap(8)
        }

    private fun cachedCatchupFormat(spec: String): SimpleDateFormat {
        val map = CATCHUP_FMT_CACHE.get() ?: HashMap<String, SimpleDateFormat>(8).also { CATCHUP_FMT_CACHE.set(it) }
        val existing = map[spec]
        if (existing != null) return existing
        if (map.size >= 16) map.clear()
        val created = SimpleDateFormat(spec, Locale.ROOT)
        map[spec] = created
        return created
    }

    private val CATCHUP_TOKEN: Pattern = Pattern.compile("\\$\\{\\(([be])\\)([^}]+)\\}")
    private val PER_CHANNEL_TEMPLATE: Pattern =
        Pattern.compile(
            "(?i)(?:\\{(?:name|channel|tvg[-_]?name|date|day)\\}|%7b(?:name|channel|tvg[-_]?name|date|day)%7d|/diyp(?:[/?]|$)|[?&]ch=)",
        )

    @JvmStatic
    fun compactMatchKey(raw: String?): String {
        if (raw == null || raw.trim().isEmpty()) return ""
        var canon = LiveQualityPolicy.canonicalChannelName(raw)
        if (canon == null || canon.isEmpty()) canon = raw.trim()
        val simplified = normalizeTraditionalChannelChars(canon).lowercase(Locale.ROOT)
        val sb = StringBuilder(simplified.length)
        for (i in simplified.indices) {
            val c = simplified[i]
            if (c == '+' || c in '0'..'9' || c in 'a'..'z' || c >= '\u4e00') {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun relaxedMatchKey(raw: String?): String {
        var key = compactMatchKey(raw)
        if (key.isEmpty()) return ""
        if (key.startsWith("cqtv") && key.length > 4) {
            key = "重庆" + key.substring(4)
        } else if (key.startsWith("btv") && key.length > 3) {
            key = "北京" + key.substring(3)
        } else if (key == "sdetv" || key == "山东教育卫视" || key == "山东教育台") {
            return "山东教育"
        } else if (key == "新疆兵团卫视") {
            return "兵团卫视"
        }
        if ((key.endsWith("卫视4k") || key.endsWith("卫视8k")) && !key.startsWith("cctv")) {
            key = key.substring(0, key.length - 2)
        }
        if (key.endsWith("电视台") && key.length > 4) {
            key = key.substring(0, key.length - 3)
        } else if (key.endsWith("频道") && key.length > 3) {
            key = key.substring(0, key.length - 2)
        } else if (key.endsWith("台") && key.length > 3 && !key.endsWith("卫视台")) {
            key = key.substring(0, key.length - 1)
        } else if (key.endsWith("卫视台") && key.length > 3) {
            key = key.substring(0, key.length - 1)
        }
        return key
    }

    @JvmStatic
    fun normalizeTraditionalChannelChars(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        val sb = StringBuilder(s.length)
        for (i in s.indices) {
            val c =
                when (val ch = s[i]) {
                    '衛' -> '卫'
                    '視' -> '视'
                    '臺' -> '台'
                    '鳳' -> '凤'
                    '綜' -> '综'
                    '體' -> '体'
                    '聞' -> '闻'
                    '電' -> '电'
                    '紀' -> '纪'
                    '錄' -> '录'
                    '頻' -> '频'
                    '劇' -> '剧'
                    '國' -> '国'
                    '華' -> '华'
                    '東' -> '东'
                    '廣' -> '广'
                    '遼' -> '辽'
                    '寧' -> '宁'
                    '陝' -> '陕'
                    '蘇' -> '苏'
                    '雲' -> '云'
                    '貴' -> '贵'
                    '齊' -> '齐'
                    '魯' -> '鲁'
                    '樂' -> '乐'
                    '藝' -> '艺'
                    '戲' -> '戏'
                    '經' -> '经'
                    '財' -> '财'
                    '訊' -> '讯'
                    '資' -> '资'
                    '灣' -> '湾'
                    '線' -> '线'
                    else -> ch
                }
            sb.append(c)
        }
        return sb.toString()
    }

    @JvmStatic
    fun candidateEpgUrls(catalog: LiveCatalog.Catalog?, userEpgUrl: String?): List<String> {
        if (userEpgUrl != null && userEpgUrl.trim().isNotEmpty()) {
            val out = LinkedHashSet<String>()
            for (part in KinoScraperTextNormalizer.URL_LIST_SPLIT_PAT.split(userEpgUrl.trim())) {
                val candidate = part.trim()
                if (Cms.isHttp(candidate)) out.add(candidate)
            }
            if (out.isNotEmpty()) return ArrayList(out)
            return Collections.singletonList(userEpgUrl.trim())
        }
        return LiveCatalog.declaredEpgUrls(catalog)
    }

    @JvmStatic
    fun joinEpgUrls(urls: List<String>?): String {
        if (urls == null || urls.isEmpty()) return ""
        val sb = StringBuilder()
        for (u in urls) {
            if (u.trim().isEmpty()) continue
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(u.trim())
        }
        return sb.toString()
    }

    @JvmStatic
    fun isPerChannelEpgUrl(url: String?): Boolean {
        return url != null && PER_CHANNEL_TEMPLATE.matcher(url.trim()).find()
    }

    @JvmStatic
    @Throws(Exception::class)
    fun normalizeEpgUrlForStorage(raw: String?): String {
        if (raw == null || raw.trim().isEmpty()) return ""
        val normalized = LinkedHashSet<String>()
        for (part in KinoScraperTextNormalizer.URL_LIST_SPLIT_PAT.split(raw.trim())) {
            val candidate = part.trim()
            if (candidate.isEmpty()) continue
            if (!Cms.isHttp(candidate)) {
                throw IOException("EPG 地址须以 http:// 或 https:// 开头")
            }
            val safe = candidate.replace("{", "__LBRACE__").replace("}", "__RBRACE__")
            val norm =
                Cms.normalizeHttp(safe)
                    .replace("__LBRACE__", "{")
                    .replace("__RBRACE__", "}")
            normalized.add(norm)
        }
        if (normalized.isEmpty()) throw IOException("EPG 地址无效")
        return joinEpgUrls(ArrayList(normalized))
    }

    @JvmStatic
    fun supportsCatchup(channel: LiveCatalog.Channel?): Boolean {
        if (channel == null) return false
        val mode = optionIgnoreCase(channel.options, "catchup")
        val source = optionIgnoreCase(channel.options, "catchup-source")
        return mode.isNotEmpty() || source.isNotEmpty()
    }

    @JvmStatic
    fun catchupDays(channel: LiveCatalog.Channel?): Int {
        if (channel == null) return 7
        val raw = optionIgnoreCase(channel.options, "catchup-days")
        return try {
            val n = raw.trim().toInt()
            n.coerceIn(1, 14)
        } catch (_: Exception) {
            7
        }
    }

    @JvmStatic
    fun buildCatchupUrl(
        liveStreamUrl: String?,
        catchupMode: String?,
        catchupSource: String?,
        startMs: Long,
        stopMs: Long,
        tz: TimeZone?,
    ): String {
        if (liveStreamUrl == null || liveStreamUrl.trim().isEmpty() || startMs <= 0L) return ""
        val baseUrl = liveStreamUrl.trim()
        var mode = catchupMode?.trim()?.lowercase(Locale.ROOT) ?: ""
        var src = catchupSource?.trim() ?: ""
        val endMs = if (stopMs > startMs) stopMs else startMs + 3600L * 1000L
        val zone = tz ?: TimeZone.getDefault()

        if (src.isEmpty()) {
            when (mode) {
                "shift" -> {
                    src = "?utc=\${start}&lutc=\${end}"
                    mode = "append"
                }
                "flussonic" -> {
                    val replaced =
                        KinoScraperTextNormalizer.FLUSSONIC_PLAYLIST_PAT
                            .matcher(baseUrl)
                            .replaceFirst("/timeshift_abs-${startMs / 1000L}.m3u8")
                    if (replaced != baseUrl) return replaced
                    src = "?utc=\${start}&lutc=\${end}"
                    mode = "append"
                }
                else -> return ""
            }
        }

        val rendered = expandCatchupTemplate(src, startMs, endMs, zone)
        if (mode == "append" ||
            (mode.isEmpty() && (rendered.startsWith("?") || rendered.startsWith("&")))
        ) {
            if (rendered.startsWith("?") && baseUrl.contains("?")) {
                return baseUrl + "&" + rendered.substring(1)
            }
            if (!rendered.startsWith("?") && !rendered.startsWith("&") && !baseUrl.endsWith("/")) {
                return baseUrl + (if (baseUrl.contains("?")) "&" else "?") + rendered
            }
            return baseUrl + rendered
        }
        if (rendered.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
            rendered.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            return rendered
        }
        return try {
            URI.create(baseUrl).resolve(rendered).toString()
        } catch (_: Exception) {
            baseUrl + rendered
        }
    }

    @JvmStatic
    fun expandCatchupTemplate(
        template: String,
        startMs: Long,
        endMs: Long,
        zone: TimeZone,
    ): String {
        val startSec = startMs / 1000L
        val endSec = endMs / 1000L
        val durSec = maxOf(60L, endSec - startSec)
        val sb = StringBuffer()
        val m = CATCHUP_TOKEN.matcher(template)
        while (m.find()) {
            val isEnd = "e" == m.group(1)
            val spec = m.group(2) ?: ""
            val ts = if (isEnd) endMs else startMs
            val value =
                if ("timestamp".equals(spec, ignoreCase = true)) {
                    (ts / 1000L).toString()
                } else {
                    val fmt = cachedCatchupFormat(spec)
                    fmt.timeZone = zone
                    fmt.format(Date(ts))
                }
            m.appendReplacement(sb, Matcher.quoteReplacement(value))
        }
        m.appendTail(sb)
        var out = sb.toString()
        out = out.replace("\${start}", startSec.toString())
        out = out.replace("{start}", startSec.toString())
        out = out.replace("{utc}", startSec.toString())
        out = out.replace("\${end}", endSec.toString())
        out = out.replace("{end}", endSec.toString())
        out = out.replace("{utcend}", endSec.toString())
        out = out.replace("\${duration}", durSec.toString())
        out = out.replace("{duration}", durSec.toString())
        val cal = Calendar.getInstance(zone, Locale.ROOT)
        cal.timeInMillis = startMs
        out = out.replace("{Y}", String.format(Locale.ROOT, "%04d", cal.get(Calendar.YEAR)))
        out = out.replace("{m}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.MONTH) + 1))
        out = out.replace("{d}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.DAY_OF_MONTH)))
        out = out.replace("{H}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.HOUR_OF_DAY)))
        out = out.replace("{M}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.MINUTE)))
        out = out.replace("{S}", String.format(Locale.ROOT, "%02d", cal.get(Calendar.SECOND)))
        return out
    }

    @JvmStatic
    fun optionIgnoreCase(map: Map<String, String>?, key: String?): String {
        if (map == null || key == null) return ""
        for ((k, v) in map) {
            if (key.equals(k, ignoreCase = true)) {
                return v.trim()
            }
        }
        return ""
    }
}
