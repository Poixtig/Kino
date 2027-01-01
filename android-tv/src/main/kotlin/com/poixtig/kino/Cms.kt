// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import com.poixtig.kino.source.Json
import com.poixtig.kino.source.Warehouse
import com.poixtig.kino.core.KinoCmsHttpClient
import com.poixtig.kino.core.KinoSiteHealthTracker
import com.poixtig.kino.core.KinoSourceResilience
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import com.poixtig.kino.core.KinoHttpClient
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.IDN
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern
import javax.net.ssl.SSLSocketFactory

/** A bounded, non-executing adapter for standard TVBox type-1 JSON CMS sites. */
object Cms {
    private val RX_QUERY_OR_HASH: Pattern = Pattern.compile("[?#]")
    private val PAT_JSON_HEADERS_SUFFIX: Pattern = Pattern.compile("(?i)@headers?=(\\{[^}]*\\})")
    private val PAT_INLINE_HEADER_KEY: Pattern =
        Pattern.compile("(?:@|\\|)(?i:Referer|User-Agent|Cookie|Origin|Authorization)=")
    private val PAT_JS_COMMONJS_EXPORT: Pattern =
        Pattern.compile("\\bmodule\\s*\\.\\s*exports\\b|\\bexports\\s*(?:\\.|\\[)")
    private val PAT_JS_ESM_SPIDER_EXPORT: Pattern =
        Pattern.compile(
            "\\bexport\\s+(?:(?:async\\s+)?function|const|let|var)\\s+(?:init|home|homeVod|category|search|detail|play)\\b"
        )
    private val PAT_JS_ESM_REEXPORT: Pattern = Pattern.compile("\\bexport\\s*(?:\\{|\\*)")
    private val PAT_DRPY_JS_EVAL_RETURN: Pattern = Pattern.compile("\\b__jsEvalReturn\\b")
    private val PAT_DRPY_MODULE_OR_EXPORT: Pattern =
        Pattern.compile(
            "\\b(?:module\\s*(?:\\.\\s*exports\\b|\\[)|exports\\s*(?:\\.|\\[))|(?:^|[;}\\n])\\s*export\\b"
        )
    private val PAT_DRPY_RULE_DECL: Pattern =
        Pattern.compile("(?:^|[;\\n])\\s*(?:var|let|const)\\s+rule\\s*=", Pattern.MULTILINE)
    private val PAT_SCRIPT_TITLE_FIELD: Pattern =
        Pattern.compile("(?:title|name)\\s*[:=]\\s*['\"]([^'\"\\r\\n]{1,32})['\"]")

    private val REGEX_BEFORE_KEYWORDS =
        setOf(
            "return", "throw", "case", "delete", "typeof", "void",
            "new", "in", "of", "yield", "await"
        )
    private val ALLOWED_SAFE_HEADERS =
        arrayOf("User-Agent", "Referer", "Cookie", "Origin", "Authorization")
    private val DIRECT_CMS_QUERY_PARAMS = setOf("ac", "t", "pg", "wd", "ids", "h")
    private val WAREHOUSE_FIELDS = arrayOf(Warehouse.ORIGIN, Warehouse.ROOT, Warehouse.DEPOTS)
    private val DISALLOWED_TYPE4_HEADERS =
        setOf("content-length", "transfer-encoding", "connection")
    private val EXT_PATH_FIELDS = arrayOf("json", "url", "rule", "site", "file", "config", "ext")

    const val MAX_JSON = 16 * 1024 * 1024
    const val USER_AGENT = "okhttp/3.15"
    const val OKHTTP_LEGACY_USER_AGENT = "okhttp/3.12.11"
    const val SAFARI_USER_AGENT =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15"
    const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    const val TVBOX_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 11; TVBox) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/114.0.0.0 Safari/537.36"

    private val IMPORT_FALLBACK_UAS =
        arrayOf(TVBOX_USER_AGENT, OKHTTP_LEGACY_USER_AGENT, MOBILE_USER_AGENT, SAFARI_USER_AGENT)
    private val IMPORT_DOH_UAS =
        arrayOf(
            USER_AGENT,
            TVBOX_USER_AGENT,
            OKHTTP_LEGACY_USER_AGENT,
            MOBILE_USER_AGENT,
            SAFARI_USER_AGENT
        )
    private val FETCH_FALLBACK_UAS =
        arrayOf(
            TVBOX_USER_AGENT,
            OKHTTP_LEGACY_USER_AGENT,
            MOBILE_USER_AGENT,
            SAFARI_USER_AGENT,
            USER_AGENT
        )

    @JvmStatic
    fun setDohEndpointsForTest(vararg endpoints: String) {
        KinoDohDnsResolver.setDohEndpointsForTest(*endpoints)
    }

    @JvmStatic
    fun clearDohCacheForTest() {
        KinoDohDnsResolver.clearDohCacheForTest()
    }

    /**
     * Null-safe string reader for [JSONObject]. Android's built-in `JSONObject.optString`
     * converts `JSONObject.NULL` into the literal string `"null"`, which otherwise pollutes
     * `jar`, `ua`, `api`, and header fields.
     */
    @JvmStatic
    @JvmOverloads
    fun optSafeString(obj: JSONObject?, key: String?, fallback: String = ""): String {
        if (obj == null || key == null || obj.isNull(key)) return fallback
        val value = obj.opt(key)
        if (value == null || value === JSONObject.NULL || JSONObject.NULL == value) {
            return fallback
        }
        val str = value as? String ?: value.toString()
        if ("null".equals(str.trim(), ignoreCase = true)) return fallback
        return str
    }

    class Parse {
        @JvmField var name: String = ""
        @JvmField var url: String = ""
        @JvmField var type: Int = 0
        @JvmField val headers: MutableMap<String, String> = LinkedHashMap()
    }

    class SniffRule {
        @JvmField var name: String = ""
        @JvmField val hosts: MutableList<String> = ArrayList()
        @JvmField val regex: MutableList<String> = ArrayList()
        @JvmField val exclude: MutableList<String> = ArrayList()
        @JvmField var script: String = ""

        fun matchesHost(pageUrl: String?): Boolean {
            if (hosts.isEmpty()) return true
            var host = ""
            if (!pageUrl.isNullOrEmpty()) {
                try {
                    val h = URI(pageUrl).host
                    host = h?.lowercase(Locale.ROOT) ?: ""
                } catch (_: Exception) {
                }
            }
            if (host.isEmpty()) return false
            for (h in hosts) {
                if (h.trim().isEmpty()) continue
                val pattern = h.trim().lowercase(Locale.ROOT)
                if ("*" == pattern) return true
                if (pattern.startsWith("*.")) {
                    val suffix = pattern.substring(1)
                    if (host.endsWith(suffix) || host == pattern.substring(2)) return true
                } else if (host == pattern || host.endsWith(".$pattern") || host.contains(pattern)) {
                    return true
                }
            }
            return false
        }
    }

    class Config {
        @JvmField val sites: MutableList<Site> = ArrayList()
        @JvmField val parses: MutableList<Parse> = ArrayList()
        @JvmField val rules: MutableList<SniffRule> = ArrayList()
        @JvmField val ads: MutableList<String> = ArrayList()
        @JvmField var raw: String = ""
        @JvmField var spider: String = ""
        @JvmField var origin: String = ""
        @JvmField var warehouse: String = ""
        @JvmField var depots: JSONArray = JSONArray()
    }

    class Site {
        @JvmField var key: String = ""
        @JvmField var name: String = ""
        @JvmField var api: String = ""
        @JvmField var playUrl: String = ""
        @JvmField var jar: String = ""
        // null for standalone configurations. An empty value for a merged site forbids a fallback.
        @JvmField var ownerSpider: String = ""
        @JvmField var originalKey: String = ""
        @JvmField var originalApi: String = ""
        @JvmField var group: String = "默认分组"
        @JvmField var type: Int = 0
        @JvmField val headers: MutableMap<String, String> = LinkedHashMap()
        @JvmField var requiresParser: Boolean = false
        @JvmField var searchable: Boolean = true
        @JvmField var ext: Any? = null
        @JvmField var extTooLarge: Boolean = false

        fun defaultJar(config: Config?): String {
            ownerSpider?.let { return it }
            return config?.spider ?: ""
        }

        fun primaryJar(config: Config?): String =
            if (jar.trim().isEmpty()) defaultJar(config) else jar

        fun siteId(): String =
            if (originalKey.isNotEmpty()) originalKey else key

        fun isExtTooLarge(): Boolean {
            if (extTooLarge) return true
            val e = ext
            if (e is String) {
                return e.length > MAX_EXT_SIZE
            }
            if (e is JSONObject || e is JSONArray) {
                return e.toString().length > MAX_EXT_SIZE
            }
            return false
        }

        fun isNetdiskSite(): Boolean {
            val lowerApi = api.lowercase(Locale.ROOT)
            val lowerName = name.lowercase(Locale.ROOT)
            val lowerKey = key.lowercase(Locale.ROOT)
            if (lowerName.contains("秒播") ||
                lowerApi.startsWith("csp_wex") ||
                lowerApi.contains("ikanbot") ||
                lowerApi.contains("yiys")
            ) {
                return false
            }
            return lowerApi.contains("wogg") ||
                lowerApi.contains("ainew") ||
                lowerApi.contains("qwmkv") ||
                lowerApi.contains("soai") ||
                lowerApi.contains("sokaka") ||
                lowerApi.contains("seedhub") ||
                lowerApi.contains("pansou") ||
                lowerApi.contains("pansearch") ||
                lowerApi.contains("s_zps") ||
                lowerApi.contains("juju") ||
                lowerApi.contains("ypanso") ||
                lowerApi.contains("bpanso") ||
                lowerApi.contains("yiso") ||
                lowerApi.contains("panta") ||
                lowerApi.contains("mypan") ||
                lowerApi.contains("quark") ||
                lowerApi.contains("ucpan") ||
                lowerApi.contains("alipan") ||
                lowerApi.contains("pan123") ||
                lowerApi.contains("panbaidu") ||
                lowerKey.contains("mypan") ||
                lowerKey.contains("szps") ||
                lowerKey.contains("s_zps") ||
                lowerKey.contains("juju") ||
                lowerName.contains("聚剧") ||
                lowerName.contains("四盘") ||
                lowerName.contains("盘搜") ||
                lowerName.contains("搜盘") ||
                lowerName.contains("夸克") ||
                lowerName.contains("阿里") ||
                lowerName.contains("百度") ||
                lowerName.contains("迅雷") ||
                lowerName.contains("天翼") ||
                lowerName.contains("移动云") ||
                lowerName.contains("115") ||
                lowerName.contains("123盘") ||
                lowerName.contains("uc") ||
                lowerName.contains("玩偶") ||
                lowerName.contains("木偶") ||
                lowerName.contains("蜡笔") ||
                lowerName.contains("至臻") ||
                lowerName.contains("闪电") ||
                lowerName.contains("虎斑") ||
                lowerName.contains("二小") ||
                lowerName.contains("多多") ||
                lowerName.contains("欧哥") ||
                lowerName.contains("我的云盘") ||
                lowerName.contains("我的网盘") ||
                lowerName.contains("我的┃网盘") ||
                lowerName.contains("网盘") ||
                lowerName.contains("云盘") ||
                lowerApi.contains("alipansou") ||
                lowerApi.contains("tudou")
        }

        fun supported(): Boolean =
            "mydrive" != key &&
                (type == 0 || type == 1) &&
                isHttp(api) &&
                !isScriptOrJarApi(api) &&
                !isExtTooLarge()

        fun capabilityStatus(): String {
            if (isExtTooLarge()) {
                return STATUS_EXT_TOO_LARGE
            }
            if ("mydrive" == key) {
                return STATUS_UNSUPPORTED_TYPE
            }
            if (api.startsWith("emby://") ||
                api.startsWith("alist://") ||
                (type == 4 && isHttp(api) && !isScriptOrJarApi(api))
            ) {
                return STATUS_OK
            }
            if ((type == 3 || isScriptOrJarApi(api)) && isNetdiskSite()) {
                return STATUS_ADAPTER_MISSING
            }
            if (type == 3 ||
                isScriptOrJarApi(api) ||
                (type != 0 && type != 1 && type != 4 && jar.isNotEmpty())
            ) {
                return STATUS_NEEDS_JAR
            }
            if (type != 0 && type != 1 && type != 4) {
                return STATUS_UNSUPPORTED_TYPE
            }
            if (!isHttp(api)) {
                return STATUS_CUSTOM_SITE_URL
            }
            return STATUS_OK
        }

        fun playbackHint(): String {
            if (requiresParser && playUrl.trim().isEmpty()) {
                return capabilityReason(STATUS_PARSER_REQUIRED)
            }
            return ""
        }

        fun limitation(): String = capabilityReason(capabilityStatus())

        companion object {
            const val OWNER_SPIDER_FIELD = "_kino_owner_spider"
            const val STATUS_OK = "ok"
            const val STATUS_NEEDS_JAR = "needs-jar"
            const val STATUS_UNSUPPORTED_TYPE = "unsupported-type"
            const val STATUS_ADAPTER_MISSING = "adapter-missing"
            const val STATUS_EXT_TOO_LARGE = "ext-too-large"
            const val STATUS_CUSTOM_SITE_URL = "custom-site-url"
            const val STATUS_PARSER_REQUIRED = "parser-required"
            const val MAX_EXT_SIZE = 128 * 1024

            @JvmStatic
            fun capabilityReason(status: String?): String =
                when (status) {
                    STATUS_OK -> "正常可用"
                    STATUS_NEEDS_JAR -> "此来源需要 Spider / JS / JAR 运行环境，基础版尚未支持"
                    STATUS_UNSUPPORTED_TYPE -> "暂不支持此类型来源，已保留在列表中"
                    STATUS_ADAPTER_MISSING -> "此网盘源的原始插件尚未适配当前设备，无法读取原始网盘线路"
                    STATUS_EXT_TOO_LARGE -> "扩展参数超过大小上限，无法加载"
                    STATUS_CUSTOM_SITE_URL -> "此来源不是可直接请求的 HTTP(S) CMS"
                    STATUS_PARSER_REQUIRED -> "需要解析器，当前环境缺少可用解析配置"
                    else -> "此来源暂不可用"
                }
        }
    }

    class Category {
        @JvmField var id: String = ""
        @JvmField var name: String = ""

        constructor()

        constructor(id: String?, name: String?) {
            this.id = id ?: ""
            this.name = name ?: ""
        }
    }

    class Video {
        @JvmField var id: String = ""
        @JvmField var title: String = ""
        @JvmField var poster: String = ""
        @JvmField var backdrop: String = ""
        @JvmField var remarks: String = ""
        @JvmField var year: String = ""
        @JvmField var area: String = ""
        @JvmField var genre: String = ""
        @JvmField var actor: String = ""
        @JvmField var director: String = ""
        @JvmField var description: String = ""
        @JvmField var action: String = ""
        @JvmField var tag: String = ""
        @JvmField var doubanScore: String = ""
        @JvmField var doubanId: String = ""
        @JvmField var tmdbSeriesId: String = ""
        @JvmField var tvmazeSeriesId: String = ""
        @JvmField var imdbSeriesId: String = ""
        @JvmField var tvdbSeriesId: String = ""
        @JvmField var originalLanguage: String = ""
        @JvmField val aliases: MutableList<String> = ArrayList()
        @JvmField val lines: MutableList<Line> = ArrayList()
        @JvmField var hasPendingLinkNotice: Boolean = false
    }

    @JvmStatic
    fun parseValidDoubanScore(raw: String?): Double =
        KinoCmsUrlRules.parseValidDoubanScore(raw)

    class Line {
        @JvmField var name: String = ""
        @JvmField val episodes: MutableList<Episode> = ArrayList()
    }

    class Episode {
        @JvmField var name: String = ""
        @JvmField var url: String = ""
        @JvmField val headers: MutableMap<String, String> = LinkedHashMap()
        @JvmField var media: JSONObject = JSONObject()
        // Only set for an object attached to this exact source episode.
        @JvmField var details: JSONObject? = null
    }

    class Listing {
        @JvmField var page: Int = 1
        @JvmField var pageCount: Int = 1
        @JvmField val videos: MutableList<Video> = ArrayList()
    }

    class ImageRequest {
        @JvmField var url: String = ""
        @JvmField val headers: MutableMap<String, String> = LinkedHashMap()
    }

    private fun canonicalImageHeaderName(raw: String?): String {
        if (raw == null) return ""
        val t = raw.trim()
        if ("referer".equals(t, ignoreCase = true) || "referrer".equals(t, ignoreCase = true)) {
            return "Referer"
        }
        if ("user-agent".equals(t, ignoreCase = true) || "ua".equals(t, ignoreCase = true)) {
            return "User-Agent"
        }
        if ("cookie".equals(t, ignoreCase = true)) return "Cookie"
        if ("origin".equals(t, ignoreCase = true)) return "Origin"
        if ("authorization".equals(t, ignoreCase = true)) return "Authorization"
        return t
    }

    @JvmStatic
    fun imageRequest(value: String?): ImageRequest {
        val out = ImageRequest()
        if (value == null) {
            out.url = ""
            return out
        }
        var working = value
        // Support TVBox-style @Headers={...} / @Header={...} JSON suffix first
        val jsonHdrMatcher = PAT_JSON_HEADERS_SUFFIX.matcher(working)
        if (jsonHdrMatcher.find()) {
            try {
                val hdrObj = JSONObject(jsonHdrMatcher.group(1) ?: "{}")
                val keys = hdrObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val ck = canonicalImageHeaderName(k)
                    val v = hdrObj.optString(k, "").trim()
                    if (ck.isNotEmpty() && v.isNotEmpty()) out.headers[ck] = v
                }
            } catch (_: Exception) {
            }
            working = working.substring(0, jsonHdrMatcher.start()) +
                working.substring(jsonHdrMatcher.end())
        }
        out.url = working
        val m = PAT_INLINE_HEADER_KEY.matcher(working)
        var first = -1
        var key: String? = null
        var start = 0
        while (m.find()) {
            if (first < 0) first = m.start()
            if (key != null) {
                out.headers[canonicalImageHeaderName(key)] = working.substring(start, m.start())
            }
            key = working.substring(m.start() + 1, m.end() - 1)
            start = m.end()
        }
        if (key != null) {
            out.headers[canonicalImageHeaderName(key)] = working.substring(start)
            out.url = working.substring(0, first)
        }
        val it = out.headers.entries.iterator()
        while (it.hasNext()) {
            val v = it.next().value
            if (v.contains("\r") || v.contains("\n")) it.remove()
        }
        return out
    }

    @JvmStatic
    fun isMedia(value: String?): Boolean = KinoCmsUrlRules.isMedia(value)

    /** Recognize the public share viewer, without classifying downloads on the same provider. */
    @JvmStatic
    fun isNetdiskSharePage(value: String?): Boolean = KinoCmsUrlRules.isNetdiskSharePage(value)

    @JvmStatic
    fun isDirectStreamUrl(value: String?): Boolean = KinoCmsUrlRules.isDirectStreamUrl(value)

    @JvmStatic
    fun isHttp(value: String?): Boolean = KinoCmsUrlRules.isHttp(value)

    @JvmStatic
    fun sameOrigin(first: String?, second: String?): Boolean =
        KinoCmsUrlRules.sameOrigin(first, second)

    /** Source credentials belong to that origin; a play result may explicitly supply its own. */
    @JvmStatic
    fun inheritedHeaders(
        origin: String?,
        target: String?,
        input: Map<String, String>?
    ): MutableMap<String, String> = LinkedHashMap(KinoCmsUrlRules.inheritedHeaders(origin, target, input))

    @JvmStatic
    @Suppress("UNCHECKED_CAST")
    fun mergeHeaders(target: MutableMap<String, String>, overrides: Map<String, String>?) {
        KinoCmsUrlRules.mergeHeaders(
            target as MutableMap<String?, String?>,
            overrides as Map<String?, String?>?
        )
    }

    @JvmStatic
    @Throws(Exception::class)
    fun normalizeHttp(value: String): String {
        val u = URL(value)
        var host = u.host
        if (!host.startsWith("[")) host = IDN.toASCII(host)
        val rawFile = u.file
        val safeFile = StringBuilder(rawFile?.length ?: 0)
        if (rawFile != null) {
            var i = 0
            while (i < rawFile.length) {
                val cp = rawFile.codePointAt(i)
                val cc = Character.charCount(cp)
                if (cp <= 0x20 ||
                    cp >= 0x7f ||
                    cp == '{'.code ||
                    cp == '}'.code ||
                    cp == '|'.code ||
                    cp == '\\'.code ||
                    cp == '"'.code ||
                    cp == '^'.code ||
                    cp == '`'.code
                ) {
                    val utf8 = String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8)
                    for (b in utf8) {
                        safeFile.append('%').append(String.format(Locale.ROOT, "%02X", b.toInt() and 0xff))
                    }
                } else {
                    safeFile.appendCodePoint(cp)
                }
                i += cc
            }
        }
        return u.protocol +
            "://" +
            (if (u.userInfo != null) "${u.userInfo}@" else "") +
            host +
            (if (u.port >= 0) ":${u.port}" else "") +
            safeFile +
            (if (u.ref != null) "#${u.ref}" else "")
    }

    @JvmStatic
    fun fileUri(file: File): String = "file://" + file.toURI().rawPath

    /**
     * Converts TVBox / OK影视 `clan://localhost/...` or `clan://...` local storage URIs
     * (#41) into standard `file://` URIs rooted at external storage (`/sdcard`).
     */
    @JvmStatic
    fun normalizeClanUri(value: String?): String {
        if (value == null) return ""
        val trimmed = value.trim()
        if (!trimmed.regionMatches(0, "clan://", 0, 7, ignoreCase = true)) return value
        var rest = trimmed.substring(7)
        if (rest.regionMatches(0, "localhost/", 0, 10, ignoreCase = true)) {
            rest = rest.substring(10)
        } else if (rest.regionMatches(0, "127.0.0.1/", 0, 10, ignoreCase = true)) {
            rest = rest.substring(10)
        }
        while (rest.startsWith("/")) rest = rest.substring(1)
        if (rest.isEmpty() || rest.contains("..")) return value
        var sdcard: File? = null
        try {
            val dir =
                Class.forName("android.os.Environment")
                    .getMethod("getExternalStorageDirectory")
                    .invoke(null)
            if (dir is File) sdcard = dir
        } catch (_: Throwable) {
        }
        if (sdcard == null) sdcard = File("/sdcard")
        return fileUri(File(sdcard, rest))
    }

    /**
     * Preserves `file://` origins only for real filesystem URIs; `content://` document
     * picks keep an empty origin so relative paths are not rewritten against bogus
     * `file:///document/...` paths and imported configs remain eligible for ConfigLibrary & sync.
     */
    @JvmStatic
    fun localImportOrigin(scheme: String?, uriString: String?): String {
        if (uriString != null && uriString.trim().regionMatches(0, "clan://", 0, 7, ignoreCase = true)) {
            return normalizeClanUri(uriString)
        }
        if ("file".equals(scheme, ignoreCase = true) && uriString != null) {
            return uriString.trim()
        }
        return ""
    }

    @JvmStatic
    fun resolve(origin: String?, target: String?): String {
        if (target == null) return ""
        if (target.trim().regionMatches(0, "clan://", 0, 7, ignoreCase = true)) {
            return normalizeClanUri(target)
        }
        val effectiveOrigin =
            if (origin != null && origin.trim().regionMatches(0, "clan://", 0, 7, ignoreCase = true)) {
                normalizeClanUri(origin)
            } else {
                origin
            }
        if (target.isEmpty() ||
            target.startsWith("file://") ||
            target.startsWith("csp_") ||
            isHttp(target) ||
            effectiveOrigin == null ||
            (!isHttp(effectiveOrigin) && !effectiveOrigin.startsWith("file://"))
        ) {
            return target
        }
        return try {
            val resolved = URL(URL(effectiveOrigin), target)
            if ("file" == resolved.protocol && effectiveOrigin.startsWith("file://")) {
                fileUri(File(resolved.toURI()))
            } else {
                resolved.toString()
            }
        } catch (_: Exception) {
            target
        }
    }

    private fun stripBom(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed[0] == '\uFEFF') trimmed.substring(1).trim() else trimmed
    }

    private fun stripQueryOrHash(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        val q = url.indexOf('?')
        val h = url.indexOf('#')
        val cut = if (q < 0) h else if (h < 0) q else minOf(q, h)
        return if (cut < 0) url else url.substring(0, cut)
    }

    @JvmStatic
    fun stripLeadingDots(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        var i = 0
        val len = value.length
        while (i < len && value[i] == '.') i++
        return if (i == 0) value else value.substring(i)
    }

    private fun isHttpTokenName(name: String?): Boolean {
        if (name.isNullOrEmpty()) return false
        for (i in name.indices) {
            val c = name[i]
            val ok =
                (c in '0'..'9') ||
                    (c in 'A'..'Z') ||
                    (c in 'a'..'z') ||
                    "!#$%&'*+-.^_`|~".indexOf(c) >= 0
            if (!ok) return false
        }
        return true
    }

    @JvmStatic
    fun isIpv4Literal(host: String?): Boolean {
        if (host == null || host.length < 7 || host.length > 15) return false
        var groups = 0
        var digits = 0
        for (i in host.indices) {
            val c = host[i]
            if (c in '0'..'9') {
                if (++digits > 3) return false
            } else if (c == '.') {
                if (digits == 0 || ++groups > 3) return false
                digits = 0
            } else {
                return false
            }
        }
        return groups == 3 && digits in 1..3
    }

    @JvmStatic
    fun looksLikeJsSpider(text: String?, origin: String?): Boolean {
        val content = stripBom(text)
        if (content.startsWith("//bb")) return true
        if (content.startsWith("{") || content.startsWith("[") || content.startsWith("<")) {
            return false
        }
        val cleanOrigin = stripQueryOrHash(origin).lowercase(Locale.ROOT)
        if (cleanOrigin.endsWith(".js") || cleanOrigin.endsWith(".mjs")) return true
        if (text == null) return false
        val t = text.trim()
        return t.contains("__jsEvalReturn") ||
            t.contains("export default") ||
            PAT_JS_COMMONJS_EXPORT.matcher(t).find() ||
            PAT_JS_ESM_SPIDER_EXPORT.matcher(t).find() ||
            PAT_JS_ESM_REEXPORT.matcher(t).find() ||
            looksLikeDrpyRule(t)
    }

    @JvmStatic
    fun looksLikeDrpyRule(text: String?): Boolean {
        if (text == null) return false
        val content = scriptCode(text)
        if (PAT_DRPY_JS_EVAL_RETURN.matcher(content).find() ||
            PAT_DRPY_MODULE_OR_EXPORT.matcher(content).find()
        ) {
            return false
        }
        return PAT_DRPY_RULE_DECL.matcher(content).find()
    }

    /** Classification only: omit comments and literals, never evaluate downloaded code. */
    private fun scriptCode(source: String): String {
        val code = StringBuilder(source.length)
        var regexAllowed = true
        var i = 0
        val len = source.length
        while (i < len) {
            val c = source[i]
            val next = if (i + 1 < len) source[i + 1] else '\u0000'
            if (c == '/' && (next == '/' || next == '*')) {
                val line = next == '/'
                i += 2
                code.append(' ')
                while (i < len) {
                    val current = source[i++]
                    if (current == '\n') {
                        code.append('\n')
                        if (line) break
                    }
                    if (!line && current == '*' && i < len && source[i] == '/') {
                        i++
                        break
                    }
                }
                continue
            }
            if (c == '\'' || c == '"' || c == '`' || (c == '/' && regexAllowed)) {
                val quote = c
                var escaped = false
                var characterClass = false
                code.append(' ')
                i++
                while (i < len) {
                    val current = source[i++]
                    if (escaped) {
                        escaped = false
                        continue
                    }
                    if (current == '\\') {
                        escaped = true
                        continue
                    }
                    if (quote == '/') {
                        if (current == '[') characterClass = true
                        if (current == ']') characterClass = false
                    }
                    if (current == quote && !characterClass) break
                }
                regexAllowed = false
                continue
            }
            if (Character.isJavaIdentifierStart(c)) {
                val start = i++
                while (i < len && Character.isJavaIdentifierPart(source[i])) i++
                val token = source.substring(start, i)
                code.append(token)
                regexAllowed = REGEX_BEFORE_KEYWORDS.contains(token)
                continue
            }
            code.append(c)
            i++
            if (!Character.isWhitespace(c)) regexAllowed = "=(:,[!&|?;{}+*-~%<>".indexOf(c) >= 0
        }
        return code.toString()
    }

    @JvmStatic
    fun looksLikePySpider(text: String?, origin: String?): Boolean {
        val content = stripBom(text)
        if (content.startsWith("{") || content.startsWith("[") || content.startsWith("<")) {
            return false
        }
        val cleanOrigin = stripQueryOrHash(origin).lowercase(Locale.ROOT)
        if (cleanOrigin.endsWith(".py")) return true
        if (text == null) return false
        val t = text.trim()
        return (t.contains("class Spider") && t.contains("def ")) ||
            (t.contains("def homeContent") && t.contains("def playerContent"))
    }

    private fun extractScriptTitle(text: String?, origin: String?, prefix: String): String {
        if (text != null) {
            val m = PAT_SCRIPT_TITLE_FIELD.matcher(text)
            if (m.find()) return "$prefix · ${(m.group(1) ?: "").trim()}"
        }
        if (!origin.isNullOrEmpty()) {
            val path = stripQueryOrHash(origin)
            val slash = maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\'))
            var file = if (slash >= 0) path.substring(slash + 1) else path
            val dot = file.lastIndexOf('.')
            if (dot > 0) file = file.substring(0, dot)
            if (file.isNotEmpty()) return "$prefix · $file"
        }
        return "$prefix 扩展片源"
    }

    private fun appendStringList(target: MutableList<String>, raw: Any?) {
        if (raw == null || raw === JSONObject.NULL) return
        if (raw is JSONArray) {
            val limit = minOf(500, raw.length())
            for (i in 0 until limit) {
                val v = raw.optString(i, "").trim()
                if (v.isNotEmpty() && !"null".equals(v, ignoreCase = true)) target.add(v)
            }
        } else if (raw is String) {
            val s = raw.trim()
            if (s.isNotEmpty() && !"null".equals(s, ignoreCase = true)) target.add(s)
        }
    }

    private fun copySafeHeaders(target: MutableMap<String, String>, headerObj: Any?) {
        var obj = headerObj
        if (obj is String) {
            val str = obj.trim()
            if (str.startsWith("{")) {
                obj = try {
                    JSONObject(str)
                } catch (_: Exception) {
                    null
                }
            }
        }
        if (obj is JSONObject) {
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                val v = optSafeString(obj, k, "")
                if (k == null || v.isEmpty() || v.contains("\r") || v.contains("\n")) continue
                for (allowed in ALLOWED_SAFE_HEADERS) {
                    if (k.equals(allowed, ignoreCase = true)) {
                        target[allowed] = v
                        break
                    }
                }
            }
        }
    }

    /** Match CMS data, not just an endpoint-looking URL or an arbitrary JSON list. */
    private fun isDirectCmsResponse(root: JSONObject): Boolean {
        if (root.has("sites") || root.has("api") || root.has("lives") || Warehouse.isCatalog(root)) {
            return false
        }
        val videos = root.optJSONArray("list") ?: return false
        if (root.has("code")) {
            val code = root.optInt("code", -1)
            if (code != 0 && code != 1 && code != 200) return false
        }
        val vLimit = minOf(50, videos.length())
        for (i in 0 until vLimit) {
            val video = videos.optJSONObject(i)
            if (video != null &&
                !video.isNull("vod_id") &&
                !video.isNull("vod_name") &&
                optSafeString(video, "vod_id").trim().isNotEmpty() &&
                optSafeString(video, "vod_name").trim().isNotEmpty()
            ) {
                return true
            }
        }
        val categories = root.optJSONArray("class")
        if (categories != null) {
            val cLimit = minOf(500, categories.length())
            for (i in 0 until cLimit) {
                val category = categories.optJSONObject(i)
                if (category != null &&
                    !category.isNull("type_id") &&
                    !category.isNull("type_name") &&
                    optSafeString(category, "type_id").trim().isNotEmpty() &&
                    optSafeString(category, "type_name").trim().isNotEmpty()
                ) {
                    return true
                }
            }
        }
        return videos.length() == 0 &&
            root.optInt("code", -1) == 1 &&
            root.optInt("page", 0) > 0 &&
            root.optInt("pagecount", -1) >= 0 &&
            root.optInt("limit", 0) > 0 &&
            root.optInt("total", -1) == 0
    }

    @Throws(Exception::class)
    private fun directCmsConfig(response: JSONObject, origin: String?): JSONObject {
        if (origin == null || !isHttp(origin)) {
            throw IOException("这是采集接口返回的数据，请直接导入该接口的 HTTP(S) 地址")
        }
        val address = normalizeHttp(origin)
        val uri = URI(address)
        val api = StringBuilder(RX_QUERY_OR_HASH.split(address, 2)[0])
        val query = uri.rawQuery
        if (query != null) {
            var first = true
            for (part in query.split("&")) {
                if (part.isEmpty()) continue
                val key = URLDecoder.decode(part.split("=", limit = 2)[0], "UTF-8")
                if (DIRECT_CMS_QUERY_PARAMS.contains(key)) continue
                api.append(if (first) '?' else '&').append(part)
                first = false
            }
        }
        val endpoint = api.toString()
        val site =
            JSONObject()
                .put("key", "cms_" + UUID.nameUUIDFromBytes(endpoint.toByteArray(StandardCharsets.UTF_8)))
                .put("name", "采集源 · " + URL(endpoint).host)
                .put("type", 1)
                .put("api", endpoint)
                .put("searchable", 1)
        val config = JSONObject().put("sites", JSONArray().put(site))
        for (field in WAREHOUSE_FIELDS) {
            if (response.has(field)) config.put(field, response.get(field))
        }
        return config
    }

    @JvmStatic
    fun isHtml(s: String?): Boolean {
        if (s == null) return false
        val t = (if (s.startsWith("\uFEFF")) s.substring(1) else s).trim()
        return t.regionMatches(0, "<!doctype", 0, 9, ignoreCase = true) ||
            t.regionMatches(0, "<html", 0, 5, ignoreCase = true)
    }

    @JvmStatic
    fun isScriptOrJarApi(api: String?): Boolean {
        if (api == null) return false
        val lower = RX_QUERY_OR_HASH.split(api.trim().lowercase(Locale.ROOT), 2)[0]
        return lower.startsWith("csp_") ||
            lower.endsWith(".js") ||
            lower.endsWith(".mjs") ||
            lower.endsWith(".py") ||
            lower.endsWith(".jar")
    }

    @JvmStatic
    fun hasXmlInUrlPath(httpUrl: String?): Boolean {
        if (httpUrl == null) return false
        return try {
            val urlPath = URL(normalizeHttp(httpUrl)).path ?: return false
            val lowerPath = urlPath.lowercase(Locale.ROOT)
            lowerPath.contains("xml") || lowerPath.endsWith(".xml")
        } catch (_: Exception) {
            false
        }
    }

    /** Computes exact UTF-8 byte length without allocating a full byte[] copy for large payloads. */
    @JvmStatic
    fun utf8ByteLength(text: String?): Int {
        if (text == null) return 0
        val len = text.length
        var bytes = 0
        var i = 0
        while (i < len) {
            val c = text[i]
            when {
                c.code <= 0x7F -> bytes += 1
                c.code <= 0x7FF -> bytes += 2
                Character.isHighSurrogate(c) &&
                    i + 1 < len &&
                    Character.isLowSurrogate(text[i + 1]) -> {
                    bytes += 4
                    i++
                }
                else -> bytes += 3
            }
            i++
        }
        return bytes
    }

    private fun configExceedsLimit(text: String?): Boolean =
        // Every UTF-16 code unit expands to at most three UTF-8 bytes.
        text == null ||
            text.length > MAX_JSON ||
            (text.length > MAX_JSON / 3 && utf8ByteLength(text) > MAX_JSON)

    @JvmStatic
    @Throws(Exception::class)
    fun parseConfig(text: String?, origin: String?): Config = parseConfig(text, origin, null)

    // A merge consumes both the typed config and its decoded source object. Return that same
    // object for this one call without retaining multi-megabyte arbitrary fields in Cms.Config.
    @JvmStatic
    @Throws(Exception::class)
    fun parseConfig(textInput: String?, origin: String?, sourceObject: Array<JSONObject?>?): Config {
        if (configExceedsLimit(textInput)) {
            throw IOException("配置超过 16 MB 限制")
        }
        var text = unwrapConfigPayload(textInput)
        var trimmed = stripBom(text)
        if (isHtml(trimmed)) {
            throw IOException("地址返回的是网页而不是配置（可能需要登录或被拦截）")
        }
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            if (origin != null &&
                isHttp(origin) &&
                !trimmed.startsWith("/") &&
                (trimmed.startsWith("#EXTM3U") ||
                    trimmed.contains("#EXTINF:") ||
                    trimmed.contains(",#genre#"))
            ) {
                val synthetic = JSONObject()
                val lives = JSONArray()
                lives.put(JSONObject().put("name", "电视直播").put("url", origin))
                synthetic.put("lives", lives)
                val sites = JSONArray()
                sites.put(
                    JSONObject()
                        .put("key", "live-only-placeholder")
                        .put("name", "仅直播源 (请在直播页观看)")
                        .put("type", 3)
                        .put("api", "csp_LivePlaceholder")
                )
                synthetic.put("sites", sites)
                trimmed = synthetic.toString()
                text = trimmed
            } else if (looksLikeDrpyRule(trimmed) && origin.isNullOrEmpty()) {
                val rule =
                    JSONObject()
                        .put("key", "drpy_" + (trimmed.hashCode() and 0x7fffffff))
                        .put("name", extractScriptTitle(trimmed, "", "DRPY"))
                        .put("type", 3)
                        .put("api", "csp_LocalRule.js")
                        .put("ext", JSONObject().put("_mm_entrySource", trimmed))
                return parseConfig(
                    JSONObject().put("sites", JSONArray().put(rule)).toString(),
                    origin,
                    sourceObject
                )
            } else if (looksLikeJsSpider(trimmed, origin) &&
                origin != null &&
                (isHttp(origin) || origin.startsWith("file://"))
            ) {
                val title = extractScriptTitle(trimmed, origin, "JS")
                val siteObj =
                    JSONObject()
                        .put("key", "js_" + (origin.hashCode() and 0x7fffffff))
                        .put("name", title)
                        .put("type", 3)
                        .put("api", origin)
                        .put("ext", JSONObject().put("_mm_entrySource", trimmed))
                        .put("searchable", 1)
                val synth = JSONObject().put("sites", JSONArray().put(siteObj))
                return parseConfig(synth.toString(), origin, sourceObject)
            } else if (looksLikePySpider(trimmed, origin)) {
                val title = extractScriptTitle(trimmed, origin, "PY")
                val siteObj = JSONObject()
                val hashSeed = if (origin.isNullOrEmpty()) trimmed else origin
                siteObj.put("key", "py_" + (hashSeed.hashCode() and 0x7fffffff))
                siteObj.put("name", title)
                siteObj.put("type", 3)
                if (origin != null &&
                    RX_QUERY_OR_HASH.split(origin, 2)[0].lowercase(Locale.ROOT).endsWith(".py")
                ) {
                    siteObj.put("api", origin)
                } else {
                    siteObj.put("api", "csp_LocalPython")
                    siteObj.put("ext", trimmed)
                }
                siteObj.put("searchable", 1)
                val synth = JSONObject().put("sites", JSONArray().put(siteObj))
                return parseConfig(synth.toString(), origin, sourceObject)
            }
        }
        val json = withoutComments(trimmed)
        var root: JSONObject
        var arrayInput = json.trim().startsWith("[")
        if (arrayInput) {
            val array = JSONArray(json)
            if (!isSiteArray(array)) throw IOException("配置数组需要包含带 api 的来源对象")
            root = JSONObject().put("sites", array)
        } else {
            root = JSONObject(json)
        }
        if (isDirectCmsResponse(root)) {
            val directOrigin = optSafeString(root, Warehouse.ORIGIN, "").trim()
            root = directCmsConfig(root, if (directOrigin.isEmpty()) origin else directOrigin)
            text = root.toString()
            arrayInput = false
        }
        var sites = root.optJSONArray("sites")
        if (sites == null || sites.length() == 0) {
            sites = root.optJSONObject("data")?.optJSONArray("sites")
        }
        if ((sites == null || sites.length() == 0) &&
            root.has("api") &&
            optSafeString(root, "api", "").trim().isNotEmpty()
        ) {
            sites = JSONArray().put(root)
        }
        if (Warehouse.isCatalog(root)) {
            val resolved =
                Warehouse.resolve(
                    text,
                    origin,
                    { address -> fetchImport(address) },
                    { raw -> JSONObject(withoutComments(unwrapConfigPayload(raw))) },
                    { raw, base -> parseConfig(raw, base) }
                )
            return parseConfig(resolved, origin, sourceObject)
        }
        if ((sites == null || sites.length() == 0) &&
            (root.optJSONArray("lives")?.length() ?: 0) > 0
        ) {
            sites = JSONArray()
            sites.put(
                JSONObject()
                    .put("key", "live-only-placeholder")
                    .put("name", "仅直播配置 (请前往直播页)")
                    .put("type", 3)
                    .put("api", "csp_LivePlaceholder")
            )
        }
        if (sourceObject != null) sourceObject[0] = if (arrayInput) null else root
        return parseResolvedConfig(root, sites, text, origin, null)
    }

    /** Canonical JSON produced by the TV subscription merger has already been decoded. */
    @JvmStatic
    @Throws(Exception::class)
    fun parseMergedConfig(root: JSONObject, origin: String?): Config =
        parseMergedConfig(root, origin, null)

    @JvmStatic
    @Throws(Exception::class)
    fun parseMergedConfig(root: JSONObject, origin: String?, decodedRows: List<Site>?): Config {
        val text = root.toString()
        if (configExceedsLimit(text)) {
            throw IOException("配置超过 16 MB 限制")
        }
        return parseResolvedConfig(root, root.optJSONArray("sites"), text, origin, decodedRows)
    }

    private fun resolveConfigJar(origin: String?, declaration: String): String {
        val delimiter = declaration.lowercase(Locale.ROOT).indexOf(";md5;")
        if (delimiter < 0) return resolve(origin, declaration)
        return resolve(origin, declaration.substring(0, delimiter).trim()) +
            declaration.substring(delimiter).trim()
    }

    @Throws(Exception::class)
    private fun parseResolvedConfig(
        root: JSONObject,
        sites: JSONArray?,
        text: String,
        originInput: String?,
        decodedRows: List<Site>?
    ): Config {
        var origin = originInput
        val taggedOrigin = optSafeString(root, Warehouse.ORIGIN, "").trim()
        if (taggedOrigin.isNotEmpty()) origin = taggedOrigin
        if (sites == null || sites.length() == 0) throw IOException("配置中没有 sites 来源列表")
        val out = Config()
        out.raw = text
        out.origin = origin ?: ""
        out.warehouse = optSafeString(root, Warehouse.ROOT, "").trim()
        val directory = root.optJSONArray(Warehouse.DEPOTS)
        if (directory != null) out.depots = directory
        var rawSpider = optSafeString(root, "spider", "").trim()
        if (rawSpider.isEmpty()) rawSpider = optSafeString(root, "jar", "").trim()
        out.spider = if (rawSpider.isEmpty()) "" else resolveConfigJar(origin, rawSpider)
        val parses = root.optJSONArray("parses")
        if (parses != null) {
            val pLimit = minOf(100, parses.length())
            for (i in 0 until pLimit) {
                val pj = parses.optJSONObject(i) ?: continue
                val pUrl = optSafeString(pj, "url", "").trim()
                if (!isHttp(pUrl)) continue
                val p = Parse()
                val pName = optSafeString(pj, "name", "").trim()
                p.name = if (pName.isEmpty()) "解析 ${i + 1}" else pName
                p.url = pUrl
                p.type = Json.integer(pj, "type", 0)
                p.headers["User-Agent"] = USER_AGENT
                copySafeHeaders(p.headers, pj.opt("header"))
                copySafeHeaders(p.headers, pj.opt("headers"))
                val pExt = pj.optJSONObject("ext")
                if (pExt != null) {
                    copySafeHeaders(p.headers, pExt.opt("header"))
                    copySafeHeaders(p.headers, pExt.opt("headers"))
                }
                out.parses.add(p)
            }
        }
        val rulesArr = root.optJSONArray("rules")
        if (rulesArr != null) {
            val rLimit = minOf(200, rulesArr.length())
            for (i in 0 until rLimit) {
                val rj = rulesArr.optJSONObject(i) ?: continue
                val rule = SniffRule()
                rule.name = optSafeString(rj, "name", "").trim()
                rule.script = optSafeString(rj, "script", optSafeString(rj, "click", "")).trim()
                appendStringList(rule.hosts, rj.opt("hosts"))
                appendStringList(rule.hosts, rj.opt("host"))
                appendStringList(rule.regex, rj.opt("regex"))
                appendStringList(rule.exclude, rj.opt("exclude"))
                if (rule.hosts.isNotEmpty() ||
                    rule.regex.isNotEmpty() ||
                    rule.exclude.isNotEmpty() ||
                    rule.script.isNotEmpty()
                ) {
                    out.rules.add(rule)
                }
            }
        }
        appendStringList(out.ads, root.opt("ads"))
        var defaultJsonParseUrl = ""
        for (p in out.parses) {
            if (p.type == 1 || p.type == 2 || p.type == 3) {
                defaultJsonParseUrl = p.url
                break
            }
        }
        val keys = HashSet<String>()
        // Merged subscriptions commonly repeat one identical jar on hundreds of consecutive rows.
        var lastJar = rawSpider
        var lastResolvedJar = out.spider ?: ""
        for (i in 0 until sites.length()) {
            val j = sites.optJSONObject(i) ?: continue
            val decoded = decodedRows?.get(i)
            val s = decoded ?: Site()
            val decodedType = s.type
            val rawKey = optSafeString(j, "key", "").trim()
            s.key = if (rawKey.isEmpty()) "site-$i" else rawKey
            val rawName = optSafeString(j, "name", "").trim()
            s.name = if (rawName.isEmpty()) s.key else rawName
            if (!keys.add(s.key)) s.key = "${s.key}-$i"
            s.originalKey = s.key
            val rawGroup = optSafeString(j, "group", "").trim()
            s.group = if (rawGroup.isEmpty()) "默认分组" else rawGroup
            s.type = Json.integer(j, "type", -1)
            s.api = resolve(origin, optSafeString(j, "api", "").trim())
            s.originalApi = s.api
            val rawJar = optSafeString(j, "jar", "").trim()
            if (rawJar.isNotEmpty() && rawJar != lastJar) {
                lastJar = rawJar
                lastResolvedJar = resolveConfigJar(origin, rawJar)
            }
            s.jar = if (rawJar.isEmpty()) "" else lastResolvedJar
            s.ownerSpider =
                if (origin != null && origin.startsWith("kino-tv-multi://")) {
                    optSafeString(j, Site.OWNER_SPIDER_FIELD, "")
                } else {
                    ""
                }
            if (s.type == -1) {
                if (s.api.startsWith("csp_", ignoreCase = true) ||
                    s.jar.isNotEmpty() ||
                    isScriptOrJarApi(s.api)
                ) {
                    s.type = 3
                } else if (isHttp(s.api)) {
                    s.type = if (hasXmlInUrlPath(s.api)) 0 else 1
                }
            }
            // This is the same source row. Only its merged parser fallback and new origin can
            // change these fields; the merger does not alter headers, UA or the searchable flag.
            if (decoded != null && decodedType == s.type) {
                if (s.playUrl.isEmpty() && s.requiresParser) s.playUrl = defaultJsonParseUrl
                s.ext = resolveConfigExt(s.ext, origin)
                out.sites.add(s)
                continue
            }
            s.playUrl = optSafeString(j, "playUrl", "").trim()
            if (s.playUrl.isEmpty() &&
                (Json.integer(j, "parse", 0) == 1 || Json.integer(j, "jx", 0) == 1)
            ) {
                s.playUrl = defaultJsonParseUrl
            }
            s.searchable = Json.integer(j, "searchable", 1) != 0
            var rawExt = if (j.isNull("ext")) null else j.opt("ext")
            if (rawExt === JSONObject.NULL ||
                JSONObject.NULL == rawExt ||
                (rawExt is String && "null".equals(rawExt.trim(), ignoreCase = true))
            ) {
                rawExt = null
            }
            s.ext = resolveConfigExt(rawExt, origin)
            s.requiresParser =
                s.playUrl.isNotEmpty() ||
                    Json.integer(j, "parse", 0) == 1 ||
                    Json.integer(j, "jx", 0) == 1
            if (decoded != null) s.headers.clear()
            s.headers["User-Agent"] = USER_AGENT
            var h = if (j.isNull("headers")) null else j.opt("headers")
            if (h == null || h === JSONObject.NULL) {
                h = if (j.isNull("header")) null else j.opt("header")
            }
            copySafeHeaders(s.headers, j.opt("header"))
            copySafeHeaders(s.headers, j.opt("headers"))
            val ua = optSafeString(j, "ua", "").trim()
            if (ua.isNotEmpty() && !ua.contains("\r") && !ua.contains("\n")) {
                s.headers["User-Agent"] = ua
            }
            if (h is JSONObject) {
                val it = h.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = optSafeString(h, k, "").trim()
                    if (v.isEmpty() || v.contains("\r") || v.contains("\n")) continue
                    if (k.equals("User-Agent", ignoreCase = true) ||
                        k.equals("Referer", ignoreCase = true) ||
                        (s.type == 4 &&
                            isHttpTokenName(k) &&
                            !DISALLOWED_TYPE4_HEADERS.contains(k.lowercase(Locale.ROOT)))
                    ) {
                        s.headers[k] = v
                    }
                }
            }
            val extObj = s.ext as? JSONObject
            if (extObj != null) {
                copySafeHeaders(s.headers, extObj.opt("header"))
                copySafeHeaders(s.headers, extObj.opt("headers"))
                val extUa = optSafeString(extObj, "ua", "").trim()
                if (extUa.isNotEmpty() && !extUa.contains("\r") && !extUa.contains("\n")) {
                    s.headers["User-Agent"] = extUa
                }
            }
            out.sites.add(s)
        }
        if (out.sites.isEmpty()) throw IOException("配置没有可识别的站点")
        return out
    }

    private fun resolveConfigExt(ext: Any?, origin: String?): Any? {
        if (origin.isNullOrEmpty()) return ext
        if (ext is String) {
            val trimmed = ext.trim()
            if (trimmed.startsWith("./") || trimmed.startsWith("../")) return resolve(origin, trimmed)
            if (trimmed.startsWith("{") && trimmed.endsWith("}") &&
                (trimmed.contains("\"./") || trimmed.contains("\"../"))
            ) {
                try {
                    val obj = JSONObject(trimmed)
                    var mutated = false
                    for (field in EXT_PATH_FIELDS) {
                        val path = optSafeString(obj, field, "").trim()
                        if (path.startsWith("./") || path.startsWith("../")) {
                            obj.put(field, resolve(origin, path))
                            mutated = true
                        }
                    }
                    if (mutated) return obj.toString()
                } catch (_: Exception) {
                }
            }
        } else if (ext is JSONObject) {
            for (field in EXT_PATH_FIELDS) {
                val path = optSafeString(ext, field, "").trim()
                if (path.startsWith("./") || path.startsWith("../")) {
                    try {
                        ext.put(field, resolve(origin, path))
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return ext
    }

    @JvmStatic
    fun isSiteArray(entries: JSONArray): Boolean {
        if (entries.length() == 0) return false
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i)
            val api = item?.opt("api")
            if (api !is String || api.trim().isEmpty()) return false
        }
        return true
    }

    @JvmStatic
    @Throws(IOException::class)
    fun withoutComments(source: String?): String =
        CmsTlsAndCookieSupport.withoutComments(source ?: "")

    @JvmStatic
    @Throws(IOException::class)
    fun read(`in`: InputStream?, limit: Int): String =
        if (`in` == null) "" else document(KinoCmsHttpClient.readBoundedBytes(`in`, limit))

    @JvmStatic
    @Throws(IOException::class)
    fun gunzipIfNeeded(bytes: ByteArray): ByteArray =
        KinoConfigUnwrapper.gunzipIfNeeded(bytes) ?: bytes

    /** Some operator-provided TVBox configs are JPEG/PNG/GIF + '**' + Base64(JSON) or AES hex. */
    @JvmStatic
    @Throws(IOException::class)
    fun document(bytes: ByteArray): String = KinoConfigUnwrapper.document(bytes)

    /** Iteratively unwraps TVBox '**' Base64, '2423' AES-CBC hex, and raw Base64 config layers. */
    @JvmStatic
    fun unwrapConfigPayload(text: String?): String =
        KinoConfigUnwrapper.unwrapConfigPayload(text)

    @JvmStatic
    fun isRetryableUaStatus(status: Int): Boolean =
        KinoConfigUnwrapper.isRetryableUaStatus(status)

    private class NonRetryableFetchException : IOException {
        constructor(message: String) : super(message)
        constructor(cause: IOException) : super(cause.message, cause)
    }

    class HttpStatusException(@JvmField val status: Int) : IOException("来源返回 HTTP $status")

    @JvmStatic
    fun ensureApi23RootTrust() {
        CmsTlsAndCookieSupport.ensureApi23RootTrust()
    }

    @JvmStatic
    fun buildCompositeIsrgSocketFactory(): SSLSocketFactory? =
        CmsTlsAndCookieSupport.buildCompositeIsrgSocketFactory()

    class SniOverrideSocketFactory(delegate: SSLSocketFactory, sniHost: String) :
        CmsTlsAndCookieSupport.SniOverrideSocketFactory(delegate, sniHost)

    @JvmStatic
    @Throws(Exception::class)
    fun fetch(address: String, headers: Map<String, String>?): String =
        fetch(address, headers, null, USER_AGENT)

    @JvmStatic
    @Throws(Exception::class)
    fun fetch(
        address: String,
        headers: Map<String, String>?,
        form: Map<String, String>?
    ): String = fetch(address, headers, form, USER_AGENT)

    @JvmStatic
    @Throws(Exception::class)
    fun fetchImport(address: String): String {
        if (!isHttp(address)) throw IOException("只支持 HTTP(S) 地址")
        val candidates = KinoSourceResilience.expandGithubProxyCandidates(address)
        var lastErr: Exception? = null
        for (cand in candidates) {
            try {
                var raw = fetchImportSingle(cand)
                if (raw.startsWith("\uFEFF")) {
                    raw = raw.substring(1)
                }
                if (raw.trim().isNotEmpty()) {
                    KinoSourceResilience.saveSourceCache(address, raw)
                    return raw
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        val cached = KinoSourceResilience.readSourceCache(address)
        if (!cached.isNullOrBlank()) {
            AppLog.w("CmsImport", "使用本地热缓存配置兜底: $address")
            return cached
        }
        if (lastErr != null) throw lastErr
        throw IOException("无法读取配置源")
    }

    @Throws(Exception::class)
    private fun fetchImportSingle(address: String): String {
        if (!isHttp(address)) throw IOException("只支持 HTTP(S) 地址")
        var initialUrl = URL(normalizeHttp(address))
        val headers = LinkedHashMap<String, String>()
        if (initialUrl.userInfo != null) {
            val credentials =
                URLDecoder.decode(initialUrl.userInfo.replace("+", "%2B"), "UTF-8")
            headers["Authorization"] = basicAuthorization(credentials)
            initialUrl =
                URL(initialUrl.protocol, initialUrl.host, initialUrl.port, initialUrl.file)
        }
        var result: String? = null
        var firstErr: Exception? = null
        try {
            result = fetchOnce(initialUrl, headers, null, USER_AGENT, true, false)
            if (!isHtml(result)) {
                return result
            }
        } catch (fatal: NonRetryableFetchException) {
            (fatal.cause as? IOException)?.let { throw it }
            throw IOException(fatal.message)
        } catch (e: HttpStatusException) {
            if (!isRetryableUaStatus(e.status)) {
                throw e
            }
            firstErr = e
        } catch (transportErr: IOException) {
            val dohAddrs = resolveViaDoh(initialUrl.host)
            if (dohAddrs.isEmpty()) {
                throw transportErr
            }
            firstErr = transportErr
        }
        if (firstErr == null || firstErr is HttpStatusException) {
            for (ua in IMPORT_FALLBACK_UAS) {
                try {
                    result = fetchOnce(initialUrl, headers, null, ua, true, false)
                    if (!isHtml(result)) {
                        return result
                    }
                } catch (fatal: NonRetryableFetchException) {
                    (fatal.cause as? IOException)?.let { throw it }
                    throw IOException(fatal.message)
                } catch (e: HttpStatusException) {
                    if (!isRetryableUaStatus(e.status)) throw e
                    firstErr = e
                }
            }
            if (result != null && isHtml(result)) {
                throw IOException("地址返回的是网页而不是配置（可能需要登录或被拦截）")
            }
        }
        val dohAddrs = resolveViaDoh(initialUrl.host)
        if (dohAddrs.isNotEmpty()) {
            for (ua in IMPORT_DOH_UAS) {
                try {
                    result = fetchOnce(initialUrl, headers, null, ua, true, true)
                    if (!isHtml(result)) {
                        return result
                    }
                } catch (fatal: NonRetryableFetchException) {
                    (fatal.cause as? IOException)?.let { throw it }
                    throw IOException(fatal.message)
                } catch (e: HttpStatusException) {
                    if (!isRetryableUaStatus(e.status)) throw e
                    firstErr = e
                } catch (_: IOException) {
                }
            }
            if (result != null && isHtml(result)) {
                throw IOException("地址返回的是网页而不是配置（可能需要登录或被拦截）")
            }
        }
        if (firstErr != null) throw firstErr
        throw IOException("地址返回的是网页而不是配置（可能需要登录或被拦截）")
    }

    class RedirectCookie(
        @JvmField val name: String,
        @JvmField val value: String,
        @JvmField val domain: String,
        @JvmField val hostOnly: Boolean,
        @JvmField val path: String,
        @JvmField val secure: Boolean = false,
    ) {
        fun matches(target: URL): Boolean {
            if (secure && !target.protocol.equals("https", ignoreCase = true)) return false
            val targetHost = target.host.lowercase(Locale.ROOT)
            if (hostOnly) {
                if (targetHost != domain) return false
            } else {
                if (targetHost != domain && !targetHost.endsWith(".$domain")) return false
            }
            var targetPath = target.path
            if (targetPath.isNullOrEmpty()) targetPath = "/"
            if (path == "/" || targetPath == path) return true
            if (targetPath.startsWith(path)) {
                return path.endsWith("/") || targetPath[path.length] == '/'
            }
            return false
        }
    }

    @JvmStatic
    fun parseSetCookies(headerValues: List<String>?, requestUrl: URL): List<RedirectCookie> =
        CmsTlsAndCookieSupport.parseSetCookies(headerValues, requestUrl)

    @JvmStatic
    fun mergeRedirectCookies(
        headers: MutableMap<String, String>,
        cookies: Collection<RedirectCookie>,
        target: URL
    ) {
        CmsTlsAndCookieSupport.mergeRedirectCookies(headers, cookies, target)
    }

    /** A non-null form selects POST; redirects preserve the existing credential boundary. */
    @JvmStatic
    @Throws(Exception::class)
    fun fetch(
        address: String,
        headers: Map<String, String>?,
        form: Map<String, String>?,
        defaultUa: String?
    ): String {
        if (!isHttp(address)) throw IOException("只支持 HTTP(S) 地址")
        if (form == null) {
            val candidates = KinoSourceResilience.expandGithubProxyCandidates(address)
            if (candidates.size > 1) {
                var lastErr: Exception? = null
                for (cand in candidates) {
                    if (isFetchCancelled()) throw InterruptedIOException()
                    try {
                        return fetchSingle(cand, headers, null, defaultUa)
                    } catch (fatal: NonRetryableFetchException) {
                        (fatal.cause as? IOException)?.let { throw it }
                        throw IOException(fatal.message)
                    } catch (e: Exception) {
                        lastErr = e
                    }
                }
                if (lastErr != null) throw lastErr
            }
        }
        return fetchSingle(address, headers, form, defaultUa)
    }

    private fun isFetchCancelled(): Boolean =
        Thread.currentThread().isInterrupted || RequestScope.current()?.cancelled == true

    @Throws(Exception::class)
    private fun fetchSingle(
        address: String,
        headers: Map<String, String>?,
        form: Map<String, String>?,
        defaultUa: String?
    ): String {
        var initialUrl = URL(normalizeHttp(address))
        val baseForwarded = LinkedHashMap<String, String>()
        var body: ByteArray? = null
        if (form != null) {
            val encoded = StringBuilder()
            for ((k, v) in form) {
                if (encoded.isNotEmpty()) encoded.append('&')
                encoded.append(URLEncoder.encode(k, "UTF-8"))
                    .append('=')
                    .append(URLEncoder.encode(v, "UTF-8"))
            }
            body = encoded.toString().toByteArray(StandardCharsets.UTF_8)
        }
        if (headers != null) mergeHeaders(baseForwarded, headers)
        if (initialUrl.userInfo != null) {
            var explicit = false
            for (key in baseForwarded.keys) {
                if (key.equals("Authorization", ignoreCase = true)) {
                    explicit = true
                    break
                }
            }
            if (!explicit) {
                val credentials =
                    URLDecoder.decode(initialUrl.userInfo.replace("+", "%2B"), "UTF-8")
                baseForwarded["Authorization"] = basicAuthorization(credentials)
            }
            initialUrl =
                URL(initialUrl.protocol, initialUrl.host, initialUrl.port, initialUrl.file)
        }

        var callerUa: String? = null
        for ((k, v) in baseForwarded) {
            if ("User-Agent".equals(k, ignoreCase = true) && v.trim().isNotEmpty()) {
                callerUa = v
                break
            }
        }
        val fallbackDefaultUa = defaultUa ?: USER_AGENT
        val primaryUa = callerUa ?: fallbackDefaultUa

        var firstFailure: Exception
        try {
            return fetchOnce(initialUrl, baseForwarded, body, primaryUa, false, false)
        } catch (fatal: NonRetryableFetchException) {
            (fatal.cause as? IOException)?.let { throw it }
            throw IOException(fatal.message)
        } catch (httpErr: HttpStatusException) {
            if (!isRetryableUaStatus(httpErr.status)) throw httpErr
            firstFailure = httpErr
        } catch (interrupted: InterruptedIOException) {
            if (interrupted !is SocketTimeoutException || isFetchCancelled()) {
                throw interrupted
            }
            firstFailure = interrupted
        } catch (transportErr: IOException) {
            if (isFetchCancelled()) throw InterruptedIOException()
            firstFailure = transportErr
        }

        // Phase A: UA fallback (okhttp/3.15 -> Mobile Chrome UA -> TVBox UA -> Safari UA) when
        // blocked (403) or reset after TCP handshake (skip if host failed DNS or refused TCP).
        val tryUaFallback =
            firstFailure !is UnknownHostException &&
                firstFailure !is ConnectException &&
                firstFailure !is SocketTimeoutException
        if (tryUaFallback) {
            for (candidateUa in FETCH_FALLBACK_UAS) {
                if (candidateUa == primaryUa) continue
                if (isFetchCancelled()) throw InterruptedIOException()
                try {
                    return fetchOnce(initialUrl, baseForwarded, body, candidateUa, true, false)
                } catch (fatal: NonRetryableFetchException) {
                    (fatal.cause as? IOException)?.let { throw it }
                    throw IOException(fatal.message)
                } catch (httpErr: HttpStatusException) {
                    if (!isRetryableUaStatus(httpErr.status)) throw httpErr
                    firstFailure = httpErr
                } catch (ioErr: IOException) {
                    if (isFetchCancelled()) throw InterruptedIOException()
                    if (ioErr is UnknownHostException ||
                        ioErr is ConnectException ||
                        ioErr is SocketTimeoutException
                    ) {
                        break
                    }
                }
            }
        }

        if (isFetchCancelled()) throw InterruptedIOException()

        // Phase B: DoH resolution fallback against DNS pollution / blackhole / edge resets.
        val dohAddrs = resolveViaDoh(initialUrl.host)
        if (dohAddrs.isNotEmpty()) {
            val dohUas =
                if (primaryUa == MOBILE_USER_AGENT) {
                    arrayOf(primaryUa, TVBOX_USER_AGENT, SAFARI_USER_AGENT)
                } else {
                    arrayOf(primaryUa, MOBILE_USER_AGENT, TVBOX_USER_AGENT, SAFARI_USER_AGENT)
                }
            for (candidateUa in dohUas) {
                if (isFetchCancelled()) throw InterruptedIOException()
                try {
                    return fetchOnce(
                        initialUrl,
                        baseForwarded,
                        body,
                        candidateUa,
                        candidateUa != primaryUa,
                        true
                    )
                } catch (fatal: NonRetryableFetchException) {
                    (fatal.cause as? IOException)?.let { throw it }
                    throw IOException(fatal.message)
                } catch (httpErr: HttpStatusException) {
                    if (!isRetryableUaStatus(httpErr.status)) throw httpErr
                    firstFailure = httpErr
                } catch (ioErr: IOException) {
                    if (isFetchCancelled()) throw InterruptedIOException()
                    // Switching User-Agent cannot cure an unreachable or timing-out DoH endpoint.
                    if (ioErr is UnknownHostException ||
                        ioErr is ConnectException ||
                        ioErr is SocketTimeoutException
                    ) {
                        break
                    }
                }
            }
        }

        throw firstFailure
    }

    @Throws(Exception::class)
    private fun fetchOnce(
        startUrl: URL,
        initialHeaders: Map<String, String>,
        initialBody: ByteArray?,
        effectiveUa: String?,
        forceUaOverride: Boolean,
        useDoh: Boolean
    ): String {
        var next = startUrl
        var forwarded: MutableMap<String, String> = LinkedHashMap(initialHeaders)
        var body = initialBody
        val redirectCookies = LinkedHashMap<String, RedirectCookie>()
        var forceDirect = false
        var hop = 0
        while (hop < 5) {
            if (isFetchCancelled()) throw InterruptedIOException()
            var dohOverride: InetAddress? = null
            if (useDoh) {
                val addrs = resolveViaDoh(next.host)
                if (addrs.isNotEmpty()) dohOverride = addrs[0]
            }
            val canFallbackDirect =
                !forceDirect && dohOverride == null && hasActiveHttpProxy(next)
            val reqStartedAt = SystemClock.elapsedRealtime()
            if ("https".equals(next.protocol, ignoreCase = true)) {
                ensureApi23RootTrust()
            }
            val connectMs = KinoCmsHttpClient.recommendedConnectTimeoutMs(next.host, 6500)
            val readMs = KinoCmsHttpClient.recommendedReadTimeoutMs(next.host, 11000)
            val baseHttpClient = KinoHttpClient.withTimeouts(connectMs, readMs, 0, false)
            val needsDirectProxy = forceDirect || isLoopbackUrlHost(next.host)
            val httpClient =
                if (needsDirectProxy || dohOverride != null) {
                    val clientBuilder = baseHttpClient.newBuilder()
                    if (needsDirectProxy) {
                        clientBuilder.proxy(Proxy.NO_PROXY)
                    }
                    if (dohOverride != null) {
                        val pinned = listOf(dohOverride)
                        clientBuilder.dns(Dns { pinned })
                    }
                    clientBuilder.build()
                } else {
                    baseHttpClient
                }
            val rb = Request.Builder().url(next)
            val reqHeaders = LinkedHashMap<String, String>()
            reqHeaders["User-Agent"] = effectiveUa ?: USER_AGENT
            for ((k, v) in forwarded) {
                if (!k.equals("Accept-Encoding", ignoreCase = true)) {
                    reqHeaders[k] = v
                }
            }
            if (forceUaOverride && effectiveUa != null) {
                reqHeaders["User-Agent"] = effectiveUa
            }
            for ((k, v) in reqHeaders) {
                if (k.isNotEmpty()) rb.header(k, v)
            }
            if (body != null) {
                rb.post(body.toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType()))
            } else {
                rb.get()
            }
            val resp = try {
                KinoHttpClient.executeRequest(
                    client = httpClient,
                    request = rb.build(),
                    maxBytes = MAX_JSON,
                    includeErrorBody = false,
                    throwOnOverflow = true,
                )
            } catch (proxyIo: IOException) {
                val msg = proxyIo.message
                if (msg != null && (msg.contains("大小限制") || msg.contains("配置图片"))) {
                    throw NonRetryableFetchException(proxyIo)
                }
                if ((proxyIo is ConnectException || proxyIo is SocketTimeoutException) &&
                    canFallbackDirect
                ) {
                    forceDirect = true
                    continue
                }
                throw proxyIo
            }
            val status = resp.code
            if (canFallbackDirect && KinoCmsHttpClient.isRetryableGatewayStatus(status)) {
                forceDirect = true
                continue
            }
            val setCookies = resp.headers("Set-Cookie")
            val newCookies = parseSetCookies(if (setCookies.isEmpty()) null else setCookies, next)
            for (cookie in newCookies) {
                redirectCookies["${cookie.domain}|${cookie.hostOnly}|${cookie.path}|${cookie.name}"] =
                    cookie
            }
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                val loc = resp.location.ifBlank {
                    throw NonRetryableFetchException("重定向缺少地址")
                }
                val target = URL(next, loc)
                if (!isHttp(target.toString())) {
                    throw NonRetryableFetchException("不支持此重定向协议")
                }
                if (target.userInfo != null) {
                    throw NonRetryableFetchException("来源重定向不能注入登录凭据")
                }
                forwarded = inheritedHeaders(next.toString(), target.toString(), forwarded)
                mergeRedirectCookies(forwarded, redirectCookies.values, target)
                if (status == 301 || status == 302 || status == 303) body = null
                next = target
                hop++
                continue
            }
            if (status < 200 || status >= 300) {
                if (KinoCmsHttpClient.isRetryableStatus(status)) {
                    KinoSiteHealthTracker.recordFailure(next.host, "HTTP $status")
                }
                throw HttpStatusException(status)
            }
            KinoSiteHealthTracker.recordSuccess(
                next.host,
                maxOf(1L, SystemClock.elapsedRealtime() - reqStartedAt)
            )
            return try {
                read(resp.body.inputStream(), MAX_JSON)
            } catch (payloadErr: IOException) {
                val msg = payloadErr.message
                if (msg != null && (msg.contains("大小限制") || msg.contains("配置图片"))) {
                    throw NonRetryableFetchException(payloadErr)
                }
                throw payloadErr
            }
        }
        throw NonRetryableFetchException("来源重定向次数过多")
    }

    @JvmStatic
    fun resolveViaDoh(hostname: String?): List<InetAddress> =
        KinoDohDnsResolver.resolveViaDoh(hostname)

    // Keep this parser usable in the JVM checks and on Android 23 (java.util.Base64 is API 26).
    @JvmStatic
    @Throws(IOException::class)
    fun basicAuthorization(credentials: String): String {
        val input = credentials.toByteArray(StandardCharsets.UTF_8)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val result = StringBuilder("Basic ")
        var i = 0
        while (i < input.size) {
            val a = input[i].toInt() and 255
            val b = if (i + 1 < input.size) input[i + 1].toInt() and 255 else 0
            val c = if (i + 2 < input.size) input[i + 2].toInt() and 255 else 0
            result.append(alphabet[a shr 2])
                .append(alphabet[((a and 3) shl 4) or (b shr 4)])
                .append(if (i + 1 < input.size) alphabet[((b and 15) shl 2) or (c shr 6)] else '=')
                .append(if (i + 2 < input.size) alphabet[c and 63] else '=')
            i += 3
        }
        return result.toString()
    }

    @JvmStatic
    @Throws(Exception::class)
    fun query(address: String, vararg pairs: String): String {
        val u = URI(address)
        val existing = u.rawQuery
        val p = ArrayList<String>()
        val replaced = HashSet<String>()
        var i = 0
        while (i < pairs.size) {
            replaced.add(pairs[i])
            i += 2
        }
        if (existing != null) {
            for (part in existing.split("&")) {
                val key = URLDecoder.decode(part.split("=", limit = 2)[0], "UTF-8")
                if (!replaced.contains(key)) p.add(part)
            }
        }
        i = 0
        while (i < pairs.size) {
            p.add("${URLEncoder.encode(pairs[i], "UTF-8")}=${URLEncoder.encode(pairs[i + 1], "UTF-8")}")
            i += 2
        }
        val base = RX_QUERY_OR_HASH.split(address, 2)[0]
        val joined = StringBuilder()
        for (part in p) {
            if (joined.isNotEmpty()) joined.append('&')
            joined.append(part)
        }
        return "$base?$joined"
    }

    @JvmStatic
    @Throws(Exception::class)
    fun categories(json: String): List<Category> = KinoCmsVideoParser.categories(json)

    @JvmStatic
    fun searchTitle(v: Video?): String = if (v == null) "" else KinoCmsVideoParser.searchTitle(v)

    @JvmStatic
    fun hasEpisodeTarget(raw: String?): Boolean = KinoCmsVideoParser.hasEpisodeTarget(raw)

    @JvmStatic
    fun pendingLinkNotice(label: String?): Boolean = KinoCmsVideoParser.pendingLinkNotice(label)

    @JvmStatic
    fun pendingLine(line: Line?): Boolean = KinoCmsVideoParser.pendingLine(line)

    @JvmStatic
    fun hasReadyLines(video: Video?): Boolean = KinoCmsVideoParser.hasReadyLines(video)

    @JvmStatic
    fun hasPlayableLines(video: Video?): Boolean = KinoCmsVideoParser.hasPlayableLines(video)

    @JvmStatic
    @Throws(Exception::class)
    fun listing(json: String): Listing = KinoCmsVideoParser.listing(json)

    internal fun isLoopbackUrlHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        var bare = host.trim()
        if ("::1" == bare) return true
        if (bare.startsWith("[")) {
            val close = bare.indexOf(']')
            if (close < 0) return false
            bare = bare.substring(0, close + 1)
        } else {
            val colon = bare.indexOf(':')
            if (colon >= 0) bare = bare.substring(0, colon)
        }
        return "127.0.0.1" == bare || "localhost".equals(bare, ignoreCase = true) || "[::1]" == bare
    }

    private fun hasActiveHttpProxy(url: URL?): Boolean {
        if (url == null || isLoopbackUrlHost(url.host)) return false
        try {
            val selector = ProxySelector.getDefault() ?: return false
            val proxies = selector.select(url.toURI()) ?: return false
            for (p in proxies) {
                if (p != null && p.type() != Proxy.Type.DIRECT) return true
            }
        } catch (_: Exception) {
        }
        return false
    }

    @JvmStatic
    @Throws(Exception::class)
    fun assertMedia(address: String, headers: Map<String, String>?) {
        if (!isHttp(address)) throw IOException("此剧集不是 HTTP(S) 直连媒体，基础版不能播放")
        val normalized = normalizeHttp(address)
        if (normalized.startsWith("https://", ignoreCase = true)) {
            ensureApi23RootTrust()
        }
        val reqHeaders = LinkedHashMap<String, String>()
        reqHeaders["User-Agent"] = USER_AGENT
        if (headers != null) {
            reqHeaders.putAll(headers)
        }
        val resp = KinoHttpClient.request(
            method = "HEAD",
            url = normalized,
            headers = reqHeaders,
            connectMs = 7000,
            readMs = 10000,
            maxBytes = 0,
            followRedirects = true,
            includeErrorBody = false,
        )
        val status = resp.code
        val type = resp.header("Content-Type")
        if (type != null &&
            (type.lowercase(Locale.ROOT).contains("text/html") ||
                type.lowercase(Locale.ROOT).contains("application/json"))
        ) {
            throw IOException("剧集返回网页或 JSON，需要额外解析，基础版尚未支持")
        }
        if (status >= 400 && status != 405) throw IOException("媒体地址返回 HTTP $status")
    }
}
