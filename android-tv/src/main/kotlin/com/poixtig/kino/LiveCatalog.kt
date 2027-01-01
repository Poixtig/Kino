// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoSourceResilience
import com.poixtig.kino.media.KinoPlaylistNativeBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.charset.UnsupportedCharsetException
import java.util.ArrayList
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Parses operator-supplied live lists. A parsed stream is not a playback success. */
object LiveCatalog {
    const val MAX_BYTES: Int = 8 * 1024 * 1024
    const val MAX_CHANNELS: Int = 12000
    const val MAX_LINES: Int = 60000

    private val LIST_DELIM = Pattern.compile("[,\\s]+")
    private val CHARSET_PATTERN =
        Pattern.compile("charset\\s*=\\s*[\"']?([A-Za-z0-9_-]+)", Pattern.CASE_INSENSITIVE)
    private val WHITESPACE_RUN = Pattern.compile("\\s+")
    private val LINE_BREAK = Pattern.compile("\\r?\\n")
    private val STREAM_ALT_SPLIT = Pattern.compile("#(?=[A-Za-z][A-Za-z0-9+.-]*://)")
    private val INLINE_HEADER_TAG = Pattern.compile("@(?i:User-Agent|Referer|Cookie|Origin)=")
    private val LABEL_NO_QUERY = Pattern.compile("[^/?=&$]{1,40}")
    private val LABEL_WITH_QUERY = Pattern.compile("[^/?=&$#]{1,32}")
    private val ASCII_ONLY = Pattern.compile("[\\x00-\\x7F]+")
    private val LABEL_HINT =
        Pattern.compile("(?i).*(?:hd|sd|fhd|uhd|4k|8k|ipv[46]|line|bak|flv|hls|m3u8|\\d+p).*")
    private val HOST_PORT_PATH = Pattern.compile("^[A-Za-z0-9.-]+:\\d+/.*")
    private val SCHEME_URI = Pattern.compile("^[A-Za-z][A-Za-z0-9+.-]*://.*")
    private val SPECIAL_URI = Pattern.compile("^(?i:magnet|content|file|javascript):.*")
    private val BASE64_BODY = Pattern.compile("[A-Za-z0-9+/]+={0,2}")
    private val M3U_ATTR =
        Pattern.compile("([A-Za-z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s]+))")
    private val HEADER_KEY = Pattern.compile("[A-Za-z0-9_-]+")

    private fun stripBom(s: String?): String? {
        return if (s != null && s.isNotEmpty() && s[0] == '\uFEFF') s.substring(1) else s
    }

    class Source {
        @JvmField var name: String = "直播"
        @JvmField var url: String = ""
        @JvmField var origin: String = ""
        @JvmField var owner: String = "当前订阅"
        internal var feedKey: String = ""

        fun selectionKey(): String = feedKey.ifEmpty { url }

        @JvmField var timeoutMs: Int = 15000
        @JvmField var inline: Any? = null
        @JvmField var plugin: Cms.Site? = null
        @JvmField val headers: MutableMap<String, String> = LinkedHashMap()
        @JvmField val options: MutableMap<String, String> = LinkedHashMap()

        fun isLocalProxy(): Boolean {
            if (liveDirectoryQuery(url) != null) return false
            return ProxyAddress.isSourceProxy(url)
        }

        fun copy(): Source {
            val c = Source()
            c.name = name
            c.url = url
            c.origin = origin
            c.owner = owner
            c.feedKey = feedKey
            c.timeoutMs = timeoutMs
            c.inline = inline
            c.plugin = plugin
            c.headers.putAll(headers)
            c.options.putAll(options)
            return c
        }
    }

    fun interface PluginLoader {
        @Throws(Exception::class)
        fun load(site: Cms.Site, url: String): String
    }

    class Catalog {
        @JvmField var origin: String = ""
        @JvmField val groups: MutableList<Group> = ArrayList()
        @JvmField val options: MutableMap<String, String> = LinkedHashMap()
        @JvmField val warnings: MutableList<String> = ArrayList()

        fun channelCount(): Int {
            var n = 0
            for (g in groups) n += g.channels.size
            return n
        }

        fun streamCount(): Int {
            var n = 0
            for (g in groups) for (c in g.channels) n += c.streams.size
            return n
        }
    }

    @JvmStatic
    fun declaredEpgUrls(catalog: Catalog?): List<String> {
        if (catalog == null) return emptyList()
        val urls = LinkedHashSet<String>()
        val keys = arrayOf("x-tvg-url", "url-tvg", "tvg-url", "epg")
        for (key in keys) {
            val raw = catalog.options[key]
            if (raw.isNullOrBlank()) continue
            for (part in LIST_DELIM.split(raw.trim())) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue
                val resolved = resolve(catalog.origin, trimmed)
                if (Cms.isHttp(resolved)) urls.add(resolved)
            }
        }
        return ArrayList(urls)
    }

    class Group {
        @JvmField var name: String? = null
        @JvmField val channels: MutableList<Channel> = ArrayList()
    }

    class Channel {
        @JvmField var name: String = ""
        @JvmField var id: String = ""
        @JvmField var logo: String = ""
        @JvmField val streams: MutableList<Stream> = ArrayList()
        @JvmField val options: MutableMap<String, String> = LinkedHashMap()
    }

    class Stream {
        @JvmField var url: String = ""
        @JvmField var label: String = ""
        @JvmField val headers: MutableMap<String, String> = LinkedHashMap()
        @JvmField val options: MutableMap<String, String> = LinkedHashMap()

        fun isHttp(): Boolean = Cms.isHttp(url)
    }

    @JvmStatic
    fun sourcesFor(
        configRaw: String?,
        configOrigin: String?,
        customUrl: String?,
        customName: String?,
    ): List<Source> {
        return sourcesFor(configRaw, configOrigin, "", customUrl, customName)
    }

    @JvmStatic
    fun sourcesFor(
        configRaw: String?,
        configOrigin: String?,
        customSourcesJson: String?,
        customUrl: String?,
        customName: String?,
    ): List<Source> {
        val out = ArrayList<Source>()
        val customs =
            LiveQualityPolicy.parseCustomSources(customSourcesJson, customUrl, customName)
        for (item in customs) {
            if (item.url.isEmpty()) continue
            val custom = Source()
            custom.owner = "手动导入"
            custom.name = item.name.ifEmpty { "自定义直播源" }
            custom.url = item.url
            custom.origin = item.url
            custom.headers["User-Agent"] = Cms.USER_AGENT
            out.add(custom)
        }
        if (!configRaw.isNullOrEmpty()) {
            try {
                out.addAll(sources(configRaw, configOrigin))
            } catch (_: Exception) {
            }
        }
        return out
    }

    @JvmStatic
    @Throws(Exception::class)
    fun appendSubscriptionFeeds(
        merged: JSONArray,
        lives: Any?,
        owner: String,
        origin: String,
        spider: String?,
    ) {
        if (lives == null || lives === JSONObject.NULL) return
        val entries = if (lives is JSONArray) lives else JSONArray().put(lives)
        for (i in 0 until entries.length()) {
            val raw = entries.opt(i)
            if (raw !is JSONObject && raw !is String) continue
            val feed =
                if (raw is JSONObject) {
                    JSONObject(raw.toString())
                } else {
                    JSONObject().put("url", raw).put("name", "直播 ${i + 1}")
                }
            if (!feed.has("_mmLiveOwner")) feed.put("_mmLiveOwner", owner)
            if (!feed.has("_mmLiveBase")) feed.put("_mmLiveBase", origin)
            if (feed.optString("api").isNotEmpty() && feed.optString("jar").isEmpty()) {
                feed.put("jar", spider ?: "")
            }
            merged.put(feed)
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun sources(configJson: String?, origin: String?): List<Source> {
        if (configJson == null || configJson.length > MAX_BYTES) {
            throw IOException("直播配置为空或超过大小限制")
        }
        val root = JSONTokener(Cms.withoutComments(stripBom(configJson))).nextValue()
        val value = if (root is JSONObject) root.opt("lives") else root
        if (value == null || value === JSONObject.NULL) return emptyList()
        val list = if (value is JSONArray) value else JSONArray().put(value)
        val out = ArrayList<Source>()
        for (i in 0 until list.length()) {
            val item = list.opt(i)
            val s = Source()
            s.origin = origin ?: ""
            if (item is String) {
                s.name = "直播 ${i + 1}"
                s.url = resolve(origin, item)
            } else if (item is JSONObject) {
                s.name = item.optString("name", "直播 ${i + 1}")
                s.origin = item.optString("_mmLiveBase", s.origin)
                s.owner = item.optString("_mmLiveOwner", s.owner)
                if (s.owner.trim().isEmpty()) s.owner = "当前订阅"
                s.feedKey =
                    "feed:" +
                        UUID.nameUUIDFromBytes(
                            "${s.origin}\n$item".toByteArray(StandardCharsets.UTF_8),
                        )
                s.options.putAll(attributes(item))
                s.options.remove("_mmLiveOwner")
                s.options.remove("_mmLiveBase")
                copyHeaders(s.headers, item.opt("headers"))
                copyHeaders(s.headers, item.opt("header"))
                header(s.headers, "User-Agent", item.optString("ua", ""))
                header(s.headers, "Referer", item.optString("referer", ""))
                header(s.headers, "Origin", item.optString("origin", ""))
                val seconds = item.optInt("timeout", 15)
                s.timeoutMs = Math.max(1000, Math.min(30000, seconds * 1000))
                s.url = resolve(s.origin, item.optString("url", ""))
                if (item.optString("api", "").trim().isNotEmpty()) {
                    // liveContent owns this argument; it may be an opaque ID, not a URL.
                    s.url = item.optString("url", "")
                    val definition = JSONObject(item.toString())
                    val identity = "${s.origin}\n$i\n$item"
                    definition.put(
                        "key",
                        "live-plugin:" +
                            UUID.nameUUIDFromBytes(identity.toByteArray(StandardCharsets.UTF_8)),
                    )
                    definition.put("type", 3)
                    definition.put("header", JSONObject(s.headers))
                    if (!definition.has("jar") || definition.optString("jar").isEmpty()) {
                        definition.put(
                            "jar",
                            if (root is JSONObject) root.optString("spider", "") else "",
                        )
                    }
                    s.plugin =
                        Cms.parseConfig(
                                JSONObject().put("sites", JSONArray().put(definition)).toString(),
                                s.origin,
                            )
                            .sites[0]
                    val pluginExt = s.plugin?.ext
                    if (pluginExt is String) {
                        if (pluginExt.startsWith("./") || pluginExt.startsWith("../")) {
                            s.plugin?.ext = Cms.resolve(s.origin, pluginExt)
                        }
                    }
                }
                if (item.has("groups") || item.has("channels")) {
                    val groups = item.optJSONArray("groups")
                    val channels = item.optJSONArray("channels")
                    if (s.plugin == null ||
                        (groups != null && groups.length() > 0) ||
                        (channels != null && channels.length() > 0)
                    ) {
                        s.inline = item
                    }
                }
            } else {
                continue
            }
            if (!s.headers.containsKey("User-Agent")) s.headers["User-Agent"] = Cms.USER_AGENT
            if (s.inline != null && s.plugin == null) {
                s.inline = separateDirectories(s.inline, s, out, 0)
            }
            if (s.inline != null || s.url.isNotEmpty() || s.plugin != null) out.add(s)
            if (out.size > MAX_CHANNELS) throw IOException("直播目录数量过多")
        }
        return out
    }

    @JvmStatic
    @JvmOverloads
    @Throws(Exception::class)
    fun load(source: Source, loader: PluginLoader? = null): Catalog {
        if (source.inline != null) {
            return parse(source.inline.toString(), source.origin, source.headers)
        }
        val plugin = source.plugin
        if (plugin != null) {
            if (loader == null) throw IOException("此直播目录需要来源扩展引擎")
            return parse(loader.load(plugin, source.url), source.origin, source.headers)
        }
        val sourceUrl = liveDirectoryUrl(source.url, source.origin)
        if (sourceUrl != null && sourceUrl.startsWith("file://")) {
            val localFile = File(URI.create(sourceUrl))
            FileInputStream(localFile).use { input ->
                return parse(Cms.read(input, MAX_BYTES), sourceUrl, source.headers)
            }
        }
        if (!Cms.isHttp(sourceUrl)) throw IOException("直播列表地址不是 HTTP(S)")
        val candidates = KinoSourceResilience.expandGithubProxyCandidates(sourceUrl)
        var lastErr: Exception? = null
        for (cand in candidates) {
            try {
                val payload = fetchHttpPayload(cand, source.timeoutMs.toLong(), source.headers)
                if (payload.trim().isNotEmpty()) {
                    KinoSourceResilience.saveSourceCache(sourceUrl, payload)
                    return parse(payload, sourceUrl, source.headers)
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        val cached = KinoSourceResilience.readSourceCache(sourceUrl)
        if (!cached.isNullOrBlank()) {
            AppLog.w("LiveCatalog", "使用本地热缓存直播表兜底: $sourceUrl")
            return parse(cached, sourceUrl, source.headers)
        }
        if (lastErr != null) throw lastErr
        throw IOException("无法加载直播列表")
    }

    @Throws(Exception::class)
    private fun fetchHttpPayload(
        sourceUrl: String,
        timeoutMs: Long,
        sourceHeaders: Map<String, String>,
    ): String {
        var next = URL(Cms.normalizeHttp(sourceUrl))
        val deadline = System.nanoTime() + timeoutMs * 1000000L
        val requestHeaders = LinkedHashMap(sourceHeaders)

        var forceDirect = false
        var hop = 0
        while (hop < 6) {
            hop++
            val remaining = (deadline - System.nanoTime()) / 1000000L
            if (remaining <= 0) throw SocketTimeoutException("直播列表请求超时")
            val canFallbackDirect = !forceDirect && ProxyAddress.hasActiveHttpProxy(next)
            val connection = ProxyAddress.openHttpConnection(next, forceDirect)
            connection.connectTimeout = Math.min(remaining, 12000L).toInt()
            connection.readTimeout = Math.min(remaining, 12000L).toInt()
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept-Encoding", "gzip")
            for ((k, v) in ProxyAddress.requestHeaders(next.toString(), requestHeaders)) {
                connection.setRequestProperty(k, v)
            }
            try {
                RequestScope.attach(connection)
                val status =
                    try {
                        connection.responseCode
                    } catch (proxyIo: ConnectException) {
                        if (canFallbackDirect) {
                            forceDirect = true
                            hop--
                            continue
                        }
                        throw proxyIo
                    } catch (proxyIo: SocketTimeoutException) {
                        if (canFallbackDirect) {
                            forceDirect = true
                            hop--
                            continue
                        }
                        throw proxyIo
                    }
                if (canFallbackDirect && ProxyAddress.shouldRetryDirectAfterStatus(status)) {
                    forceDirect = true
                    hop--
                    continue
                }
                if (status == 301 ||
                    status == 302 ||
                    status == 303 ||
                    status == 307 ||
                    status == 308
                ) {
                    val location =
                        connection.getHeaderField("Location")
                            ?: throw IOException("直播列表重定向没有地址")
                    val target = URL(next, location)
                    if (!Cms.isHttp(target.toString())) {
                        throw IOException("直播列表重定向协议不受支持")
                    }
                    if (!sameOrigin(next, target)) {
                        val keys = requestHeaders.keys.iterator()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            if (key.equals("Cookie", ignoreCase = true) ||
                                key.equals("Authorization", ignoreCase = true)
                            ) {
                                keys.remove()
                            }
                        }
                    }
                    next = target
                    continue
                }
                if (status < 200 || status >= 300) throw IOException("直播列表返回 HTTP $status")
                val mime = connection.contentType
                var input: InputStream = connection.inputStream
                if ("gzip".equals(connection.contentEncoding, ignoreCase = true)) {
                    input = GZIPInputStream(input)
                }
                val bytes =
                    input.use { stream ->
                        ByteArrayOutputStream().use { out ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val n = stream.read(buffer)
                                if (n == -1) break
                                if (System.nanoTime() > deadline) {
                                    throw SocketTimeoutException("直播列表请求超时")
                                }
                                if (out.size() + n > MAX_BYTES) {
                                    throw IOException("直播列表超过 8 MB")
                                }
                                out.write(buffer, 0, n)
                            }
                            out.toByteArray()
                        }
                    }
                var explicitCharset: String? = null
                if (mime != null) {
                    val m = CHARSET_PATTERN.matcher(mime)
                    if (m.find()) explicitCharset = m.group(1)
                }
                return try {
                    decodePayloadBytes(bytes, explicitCharset)
                } catch (e: UnsupportedCharsetException) {
                    throw IOException("直播列表字符编码不受支持", e)
                }
            } finally {
                RequestScope.detach(connection)
                connection.disconnect()
            }
        }
        throw IOException("直播列表重定向次数过多")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun decodePayloadBytes(bytes: ByteArray?, explicitCharset: String?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val gzipMagic =
            bytes.size >= 2 && (bytes[0].toInt() and 0xff) == 0x1f && (bytes[1].toInt() and 0xff) == 0x8b
        val utf16Bom =
            bytes.size >= 2 &&
                (((bytes[0].toInt() and 0xff) == 0xff && (bytes[1].toInt() and 0xff) == 0xfe) ||
                    ((bytes[0].toInt() and 0xff) == 0xfe && (bytes[1].toInt() and 0xff) == 0xff))
        val imageCarrier =
            (bytes.size >= 2 && (bytes[0].toInt() and 0xff) == 0xff && (bytes[1].toInt() and 0xff) == 0xd8) ||
                (bytes.size >= 4 &&
                    (bytes[0].toInt() and 0xff) == 0x89 &&
                    bytes[1] == 'P'.code.toByte() &&
                    bytes[2] == 'N'.code.toByte() &&
                    bytes[3] == 'G'.code.toByte()) ||
                (bytes.size >= 4 &&
                    bytes[0] == 'G'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte() &&
                    bytes[3] == '8'.code.toByte())
        if (gzipMagic || utf16Bom || imageCarrier) {
            return Cms.document(bytes)
        }
        if (!explicitCharset.isNullOrBlank()) {
            return String(bytes, Charset.forName(explicitCharset.trim()))
        }
        if (isValidUtf8(bytes)) {
            return String(bytes, StandardCharsets.UTF_8)
        }
        for (fallback in arrayOf("GB18030", "GBK")) {
            try {
                if (Charset.isSupported(fallback)) {
                    return String(bytes, Charset.forName(fallback))
                }
            } catch (_: Exception) {
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean {
        return try {
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun parse(
        rawText: String?,
        origin: String?,
        inheritedHeaders: Map<String, String>?,
    ): Catalog {
        if (rawText == null || rawText.length > MAX_BYTES) {
            throw IOException("直播列表为空或超过大小限制")
        }
        var text = (stripBom(rawText) ?: "").trim()
        if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            try {
                val unwrapped = JSONTokener(text).nextValue()
                if (unwrapped is String) {
                    text = (stripBom(unwrapped) ?: "").trim()
                }
            } catch (_: Exception) {
            }
        }
        if (!text.startsWith("{") &&
            !text.startsWith("[") &&
            !text.startsWith("#EXTM3U") &&
            !text.startsWith("<") &&
            !text.contains("#EXTINF:") &&
            !text.contains(",#genre#") &&
            (!text.contains("://") || text.contains("**"))
        ) {
            try {
                val doc = (stripBom(Cms.document(text.toByteArray(StandardCharsets.UTF_8))) ?: "").trim()
                if (doc != text &&
                    (doc.startsWith("{") ||
                        doc.startsWith("[") ||
                        doc.startsWith("#EXTM3U") ||
                        doc.contains("#EXTINF:") ||
                        doc.contains("://"))
                ) {
                    text = doc
                } else {
                    var candidate = text
                    val star = candidate.lastIndexOf("**")
                    if (star >= 0 && star + 2 < candidate.length) {
                        candidate = candidate.substring(star + 2).trim()
                    }
                    val encoded =
                        WHITESPACE_RUN.matcher(candidate)
                            .replaceAll("")
                            .replace('-', '+')
                            .replace('_', '/')
                    val alphabet =
                        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
                    val decoded = ByteArrayOutputStream()
                    var bits = 0
                    var count = 0
                    for (i in encoded.indices) {
                        val ch = encoded[i]
                        if (ch == '=') break
                        val v = alphabet.indexOf(ch)
                        if (v < 0) break
                        bits = (bits shl 6) or v
                        count += 6
                        if (count >= 8) {
                            count -= 8
                            decoded.write((bits shr count) and 255)
                        }
                    }
                    val str =
                        (stripBom(String(decoded.toByteArray(), StandardCharsets.UTF_8)) ?: "").trim()
                    if (str.startsWith("#EXTM3U") ||
                        str.contains("#EXTINF:") ||
                        str.contains(",#genre#") ||
                        str.contains("://") ||
                        str.startsWith("{") ||
                        str.startsWith("[")
                    ) {
                        text = str
                    }
                }
            } catch (_: Exception) {
            }
        }
        val out = Catalog()
        out.origin = origin ?: ""
        val lower = text.substring(0, Math.min(100, text.length)).lowercase(Locale.ROOT)
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html")) {
            throw IOException("直播列表返回网页，未读取到频道")
        }
        if (text.startsWith("{") || text.startsWith("[")) {
            val root = JSONTokener(Cms.withoutComments(text)).nextValue()
            parseJson(root, "默认", out, inheritedHeaders, 0)
        } else {
            if (text.contains("#EXT-X-TARGETDURATION:") ||
                text.contains("#EXT-X-STREAM-INF:") ||
                text.contains("#EXT-X-MEDIA-SEQUENCE:")
            ) {
                throw IOException("此地址返回 HLS 播放清单，不是直播频道目录")
            }
            parseText(text, out, inheritedHeaders)
        }
        if (out.channelCount() == 0) throw IOException("直播列表没有可识别的频道")
        return out
    }

    @Throws(Exception::class)
    private fun parseJson(
        item: Any?,
        group: String,
        out: Catalog,
        inherited: Map<String, String>?,
        depth: Int,
    ) {
        if (depth > 8) throw IOException("直播分组层级过深")
        if (item is JSONArray) {
            for (i in 0 until item.length()) {
                parseJson(item.opt(i), group, out, inherited, depth + 1)
            }
            return
        }
        if (item !is JSONObject) return
        val headers = LinkedHashMap<String, String>()
        if (inherited != null) headers.putAll(inherited)
        copyHeaders(headers, item.opt("headers"))
        copyHeaders(headers, item.opt("header"))
        header(headers, "User-Agent", item.optString("ua", ""))
        header(headers, "Referer", item.optString("referer", ""))
        header(headers, "Origin", item.optString("origin", ""))
        if (item.has("lives")) {
            parseJson(item.opt("lives"), group, out, headers, depth + 1)
            return
        }
        if (item.has("groups")) {
            parseJson(item.opt("groups"), group, out, headers, depth + 1)
            return
        }
        if (item.has("channels")) {
            parseJson(
                item.opt("channels"),
                item.optString("name", item.optString("group", group)),
                out,
                headers,
                depth + 1,
            )
            return
        }
        val channel = Channel()
        channel.name = item.optString("name", item.optString("title", "未命名频道"))
        channel.logo = resolve(out.origin, item.optString("logo", item.optString("tvg-logo", "")))
        channel.id = item.optString("id", item.optString("tvg-id", ""))
        channel.options.putAll(attributes(item))
        val urls = if (item.has("urls")) item.opt("urls") else item.opt("url")
        val a = if (urls is JSONArray) urls else JSONArray().put(urls)
        for (i in 0 until a.length()) {
            val u = a.opt(i)
            if (u == null || u === JSONObject.NULL) continue
            if (u is JSONObject) {
                val hs = LinkedHashMap(headers)
                copyHeaders(hs, u.opt("headers"))
                copyHeaders(hs, u.opt("header"))
                val streamsList = streams(u.optString("url"), out.origin, hs)
                for (stream in streamsList) {
                    stream.label = u.optString("name", stream.label)
                    stream.options.putAll(attributes(u))
                }
                channel.streams.addAll(streamsList)
            } else {
                channel.streams.addAll(streams(u.toString(), out.origin, headers))
            }
        }
        add(out, item.optString("group", item.optString("group-title", group)), channel)
    }

    @Throws(Exception::class)
    private fun parseText(text: String, out: Catalog, inherited: Map<String, String>?) {
        val groupIndex = HashMap<String, Group>()
        for (g in out.groups) {
            val gName = g.name
            if (gName != null) groupIndex[gName] = g
        }
        val channelTotal = intArrayOf(out.channelCount())
        val sinkErr = arrayOfNulls<IOException>(1)
        val nativeStatus =
            KinoPlaylistNativeBridge.tryParsePlaylistUtf8(
                text,
                MAX_LINES,
                MAX_CHANNELS,
                object : KinoPlaylistNativeBridge.PlaylistSink {
                    override fun onCatalogOption(key: String, value: String) {
                        out.options[key] = value
                    }

                    override fun onEntry(
                        isM3u: Boolean,
                        group: String,
                        name: String,
                        id: String,
                        logo: String,
                        rawUrlLine: String,
                        attrs: Map<String, String>,
                        localHeaders: Map<String, String>,
                        opts: Map<String, String>,
                    ) {
                        if (sinkErr[0] != null) return
                        val ch = Channel()
                        ch.name = name
                        ch.id = id
                        ch.logo = if (isM3u) resolve(out.origin, logo) else ""
                        if (attrs.isNotEmpty()) ch.options.putAll(attrs)
                        val hs = LinkedHashMap<String, String>()
                        if (inherited != null) hs.putAll(inherited)
                        if (isM3u) {
                            header(hs, "User-Agent", ch.options["http-user-agent"])
                            header(hs, "Referer", ch.options["http-referrer"])
                        }
                        if (localHeaders.isNotEmpty()) {
                            for ((k, v) in localHeaders) header(hs, k, v)
                        }
                        ch.streams.addAll(streams(rawUrlLine, out.origin, hs))
                        if (opts.isNotEmpty()) {
                            for (st in ch.streams) st.options.putAll(opts)
                        }
                        if (ch.streams.isEmpty()) return
                        if (channelTotal[0] >= MAX_CHANNELS) {
                            sinkErr[0] = IOException("直播频道超过 12000 个")
                            return
                        }
                        val gName = if (group.isNullOrEmpty()) "默认" else group
                        var target = groupIndex[gName]
                        if (target == null) {
                            target = Group()
                            target.name = gName
                            out.groups.add(target)
                            groupIndex[gName] = target
                        }
                        target.channels.add(ch)
                        channelTotal[0]++
                    }

                    override fun onTrailingPendingWarning() {
                        out.warnings.add("末尾频道缺少播放地址")
                    }
                },
            )
        if (nativeStatus == KinoPlaylistNativeBridge.STATUS_TOO_MANY_LINES) {
            throw IOException("直播列表行数过多")
        }
        if (nativeStatus == KinoPlaylistNativeBridge.STATUS_TOO_MANY_CHANNELS) {
            throw IOException("直播频道超过 12000 个")
        }
        sinkErr[0]?.let { throw it }
        if (nativeStatus == KinoPlaylistNativeBridge.STATUS_OK) return

        val lines = LINE_BREAK.split(text)
        if (lines.size > MAX_LINES) throw IOException("直播列表行数过多")
        val m3u = text.startsWith("#EXTM3U") || text.contains("#EXTINF:")
        var group = "默认"
        var pending: Channel? = null
        val local = LinkedHashMap<String, String>()
        val opts = LinkedHashMap<String, String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U")) {
                out.options.putAll(attrs(line))
                continue
            }
            if (line.startsWith("#EXTINF:")) {
                val comma = unquotedComma(line)
                val metadata = if (comma < 0) line else line.substring(0, comma)
                val attrsMap = attrs(metadata)
                pending = Channel()
                pending.options.putAll(attrsMap)
                val tvgName = attrsMap["tvg-name"]
                val trailing = if (comma < 0) "" else line.substring(comma + 1).trim()
                pending.name =
                    when {
                        trailing.isNotEmpty() -> trailing
                        !tvgName.isNullOrBlank() -> tvgName.trim()
                        else -> "未命名频道"
                    }
                pending.logo = resolve(out.origin, attrsMap["tvg-logo"] ?: "")
                pending.id = attrsMap["tvg-id"] ?: ""
                group = attrsMap["group-title"] ?: "默认"
                continue
            }
            if (line.startsWith("#EXTGRP:")) {
                group = line.substring(8).trim()
                continue
            }
            if (line.startsWith("#EXTVLCOPT:")) {
                val option = line.substring(11)
                val eq = option.indexOf('=')
                if (eq > 0) {
                    val key = option.substring(0, eq).trim()
                    val value = option.substring(eq + 1).trim()
                    opts[key] = value
                    if (key.equals("http-user-agent", ignoreCase = true)) {
                        header(local, "User-Agent", value)
                    }
                    if (key.equals("http-referrer", ignoreCase = true) ||
                        key.equals("http-referer", ignoreCase = true)
                    ) {
                        header(local, "Referer", value)
                    }
                    if (key.equals("http-cookie", ignoreCase = true)) {
                        header(local, "Cookie", value)
                    }
                }
                continue
            }
            if (line.startsWith("#KODIPROP:")) {
                val option = line.substring(10)
                val eq = option.indexOf('=')
                if (eq > 0) opts[option.substring(0, eq)] = option.substring(eq + 1)
                continue
            }
            if (line.startsWith("#")) continue
            val hs = LinkedHashMap<String, String>()
            if (inherited != null) hs.putAll(inherited)
            if (m3u && pending != null) {
                header(hs, "User-Agent", pending.options["http-user-agent"])
                header(hs, "Referer", pending.options["http-referrer"])
            }
            hs.putAll(local)
            if (m3u) {
                if (pending == null) {
                    pending = Channel()
                    pending.name = "频道 ${out.channelCount() + 1}"
                }
                pending.streams.addAll(streams(line, out.origin, hs))
                for (s in pending.streams) s.options.putAll(opts)
                add(out, group, pending)
                pending = null
                local.clear()
                opts.clear()
            } else {
                val comma = line.indexOf(',')
                if (comma <= 0) continue
                val name = line.substring(0, comma).trim()
                val address = line.substring(comma + 1).trim()
                if (address.equals("#genre#", ignoreCase = true)) {
                    group = name
                    continue
                }
                val channel = Channel()
                channel.name = name
                channel.streams.addAll(streams(address, out.origin, hs))
                add(out, group, channel)
            }
        }
        if (pending != null) out.warnings.add("末尾频道缺少播放地址")
    }

    private fun streams(
        value: String?,
        origin: String,
        inherited: Map<String, String>?,
    ): List<Stream> {
        val out = ArrayList<Stream>()
        if (value == null) return out
        // A fragment is not automatically an alternative stream: split only before a scheme.
        for (rawPart in STREAM_ALT_SPLIT.split(value.trim())) {
            var part = rawPart
            if (part.isEmpty()) continue
            val s = Stream()
            if (inherited != null) s.headers.putAll(inherited)
            val pipe = part.indexOf('|')
            if (pipe >= 0) {
                val query = part.substring(pipe + 1)
                part = part.substring(0, pipe)
                for (pair in query.split('&')) {
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        val k = decode(pair.substring(0, eq))
                        val v = decode(pair.substring(eq + 1))
                        s.options[k] = v
                        header(s.headers, k, v)
                    }
                }
            }
            val headersMatcher = INLINE_HEADER_TAG.matcher(part)
            var first = -1
            var start = 0
            var key: String? = null
            while (headersMatcher.find()) {
                if (first < 0) first = headersMatcher.start()
                if (key != null) header(s.headers, key, part.substring(start, headersMatcher.start()))
                key = part.substring(headersMatcher.start() + 1, headersMatcher.end() - 1)
                start = headersMatcher.end()
            }
            if (key != null) {
                header(s.headers, key, part.substring(start))
                part = part.substring(0, first)
            }
            val dollar = part.lastIndexOf('$')
            val schemeSep = part.indexOf("://")
            if (dollar > (if (schemeSep >= 0) schemeSep + 3 else 0) &&
                dollar + 1 < part.length &&
                part[dollar + 1] != '{'
            ) {
                val tail = part.substring(dollar + 1).trim()
                val hasQuery = part.indexOf('?') >= 0 && dollar > part.indexOf('?')
                val looksLikeLabel =
                    if (!hasQuery) {
                        LABEL_NO_QUERY.matcher(tail).matches()
                    } else {
                        LABEL_WITH_QUERY.matcher(tail).matches() &&
                            (!ASCII_ONLY.matcher(tail).matches() ||
                                LABEL_HINT.matcher(tail).matches())
                    }
                if (looksLikeLabel) {
                    s.label = tail
                    part = part.substring(0, dollar)
                }
            }
            s.url = resolve(origin, part.trim())
            if (s.url.isNotEmpty()) out.add(s)
        }
        return out
    }

    @Throws(IOException::class)
    private fun add(out: Catalog, group: String?, channel: Channel) {
        if (channel.streams.isEmpty()) return
        if (out.channelCount() >= MAX_CHANNELS) throw IOException("直播频道超过 12000 个")
        var target: Group? = null
        for (g in out.groups) {
            if (g.name == group) {
                target = g
                break
            }
        }
        if (target == null) {
            target = Group()
            target.name = if (group.isNullOrEmpty()) "默认" else group
            out.groups.add(target)
        }
        target.channels.add(channel)
    }

    private fun resolve(origin: String?, rawValue: String?): String {
        if (rawValue.isNullOrBlank()) return ""
        val value = rawValue.trim()
        if (value.startsWith("//")) {
            val scheme =
                if (origin != null && origin.regionMatches(0, "https:", 0, 6, ignoreCase = true)) {
                    "https:"
                } else {
                    "http:"
                }
            return scheme + value
        }
        if (HOST_PORT_PATH.matcher(value).matches()) {
            return "http://$value"
        }
        if (SCHEME_URI.matcher(value).matches() || SPECIAL_URI.matcher(value).matches()) {
            return value
        }
        return try {
            Cms.resolve(origin, value)
        } catch (_: Exception) {
            value
        }
    }

    /** TVBox's do=live&type=txt wrapper points at a catalogue, not a video or JAR. */
    private fun liveDirectoryQuery(value: String?): Map<String, String>? {
        if (value == null || value.length > 16384) return null
        val query =
            if (value.startsWith("proxy://")) {
                val q = value.substring(8)
                if (q.startsWith("?")) q.substring(1) else q
            } else {
                try {
                    val url = URL(value)
                    if ((url.protocol != "http" && url.protocol != "https") ||
                        (url.host != "127.0.0.1" &&
                            url.host != "localhost" &&
                            url.host != "[::1]") ||
                        url.path != "/proxy"
                    ) {
                        return null
                    }
                    url.query
                } catch (_: Exception) {
                    return null
                }
            } ?: return null
        val values = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq < 0) continue
            val key = decode(pair.substring(0, eq))
            // URI query '+' is literal: standard Base64 can contain it.
            val decoded = decode(pair.substring(eq + 1).replace("+", "%2B"))
            if (values.containsKey(key)) values["duplicate"] = "true"
            values[key] = decoded
        }
        return if (values["do"] == "live" && values["type"] == "txt") values else null
    }

    @Throws(IOException::class)
    private fun liveDirectoryUrl(value: String?, origin: String?): String? {
        val query = liveDirectoryQuery(value) ?: return value
        val rawExt = query["ext"]
        if (rawExt.isNullOrBlank() || query.containsKey("duplicate")) {
            throw IOException("直播目录包装地址缺少有效 ext 参数")
        }
        var ext = rawExt.trim()
        if (!Cms.isHttp(ext) &&
            !ext.startsWith("file://") &&
            !ext.startsWith("./") &&
            !ext.startsWith("../")
        ) {
            // Keep API 23 compatibility: java.util.Base64 requires Android API 26.
            val encoded =
                WHITESPACE_RUN.matcher(ext)
                    .replaceAll("")
                    .replace('-', '+')
                    .replace('_', '/')
            if (!BASE64_BODY.matcher(encoded).matches() ||
                encoded.length % 4 == 1 ||
                (encoded.contains("=") && encoded.length % 4 != 0)
            ) {
                throw IOException("直播目录 ext 不是有效的地址或 Base64")
            }
            val decoded = ByteArrayOutputStream()
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            var bits = 0
            var count = 0
            for (i in encoded.indices) {
                val ch = encoded[i]
                if (ch == '=') break
                bits = (bits shl 6) or alphabet.indexOf(ch)
                count += 6
                if (count >= 8) {
                    count -= 8
                    decoded.write((bits shr count) and 255)
                }
            }
            ext = String(decoded.toByteArray(), StandardCharsets.UTF_8).trim()
        }
        val target = resolve(origin, ext)
        if (Cms.isHttp(target)) return target
        if (target.startsWith("file://") && origin != null && origin.startsWith("file://")) {
            return target
        }
        throw IOException("直播目录 ext 必须指向 HTTP(S) 或本地包内的列表")
    }

    /** Split directory placeholders from ordinary inline channels without discarding either. */
    @Throws(Exception::class)
    private fun separateDirectories(
        item: Any?,
        parent: Source,
        directories: MutableList<Source>,
        depth: Int,
    ): Any? {
        if (depth > 8) throw IOException("直播分组层级过深")
        if (item is JSONArray) {
            val remaining = JSONArray()
            for (i in 0 until item.length()) {
                val next = separateDirectories(item.opt(i), parent, directories, depth + 1)
                if (next != null) remaining.put(next)
            }
            return if (remaining.length() == 0) null else remaining
        }
        if (item !is JSONObject) return item
        val obj = JSONObject(item.toString())
        val scoped = Source()
        scoped.name = obj.optString("name", obj.optString("group", parent.name))
        scoped.origin = parent.origin
        scoped.owner = parent.owner
        scoped.feedKey = parent.selectionKey()
        scoped.timeoutMs =
            if (obj.has("timeout")) {
                Math.max(1000, Math.min(30000, obj.optInt("timeout", 15) * 1000))
            } else {
                parent.timeoutMs
            }
        scoped.headers.putAll(parent.headers)
        scoped.options.putAll(parent.options)
        scoped.options.putAll(attributes(obj))
        copyHeaders(scoped.headers, obj.opt("headers"))
        copyHeaders(scoped.headers, obj.opt("header"))
        header(scoped.headers, "User-Agent", obj.optString("ua", ""))
        header(scoped.headers, "Referer", obj.optString("referer", ""))
        header(scoped.headers, "Origin", obj.optString("origin", ""))
        val children =
            when {
                obj.has("groups") -> "groups"
                obj.has("channels") -> "channels"
                else -> ""
            }
        if (children.isNotEmpty()) {
            val remaining = separateDirectories(obj.opt(children), scoped, directories, depth + 1)
                ?: return null
            obj.put(children, remaining)
            return obj
        }
        val urls = if (obj.has("urls")) obj.opt("urls") else obj.opt("url")
        val entries = if (urls is JSONArray) urls else JSONArray().put(urls)
        val remaining = JSONArray()
        var extracted = false
        for (i in 0 until entries.length()) {
            val entry = entries.opt(i)
            val url =
                when (entry) {
                    is JSONObject -> entry.optString("url", "")
                    is String -> entry
                    else -> ""
                }
            if (liveDirectoryQuery(url) == null) {
                remaining.put(entry)
                continue
            }
            val directory = Source()
            directory.name = scoped.name
            directory.url = url
            directory.origin = scoped.origin
            directory.owner = scoped.owner
            directory.feedKey =
                "dir:" +
                    UUID.nameUUIDFromBytes(
                        "${scoped.selectionKey()}\n$entry".toByteArray(StandardCharsets.UTF_8),
                    )
            directory.timeoutMs = scoped.timeoutMs
            directory.headers.putAll(scoped.headers)
            directory.options.putAll(scoped.options)
            if (entry is JSONObject) {
                directory.name = entry.optString("name", directory.name)
                copyHeaders(directory.headers, entry.opt("headers"))
                copyHeaders(directory.headers, entry.opt("header"))
            }
            directories.add(directory)
            if (directories.size > MAX_CHANNELS) throw IOException("直播目录数量过多")
            extracted = true
        }
        if (!extracted) return obj
        if (remaining.length() == 0) return null
        obj.remove("url")
        obj.put("urls", remaining)
        return obj
    }

    private fun attrs(value: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val m = M3U_ATTR.matcher(value)
        while (m.find()) {
            val key = (m.group(1) ?: continue).lowercase(Locale.ROOT)
            val v = m.group(2) ?: m.group(3) ?: m.group(4) ?: ""
            out[key] = v
        }
        return out
    }

    private fun unquotedComma(value: String): Int {
        var quote = '\u0000'
        for (i in value.indices) {
            val c = value[i]
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'
            } else if (c == '"' || c == '\'') {
                quote = c
            } else if (c == ',') {
                return i
            }
        }
        return -1
    }

    private fun attributes(obj: JSONObject): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key)
            if (value != null &&
                value !== JSONObject.NULL &&
                value !is JSONObject &&
                value !is JSONArray
            ) {
                out[key] = value.toString()
            }
        }
        return out
    }

    private fun copyHeaders(target: MutableMap<String, String>, rawValue: Any?) {
        val value =
            if (rawValue is String) {
                try {
                    JSONObject(rawValue)
                } catch (_: Exception) {
                    return
                }
            } else {
                rawValue
            }
        if (value is JSONObject) {
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                header(target, key, value.optString(key))
            }
        }
    }

    private fun header(target: MutableMap<String, String>, key: String?, value: String?) {
        if (key == null ||
            value.isNullOrEmpty() ||
            !HEADER_KEY.matcher(key).matches() ||
            value.contains('\r') ||
            value.contains('\n')
        ) {
            return
        }
        var canonical = key
        for (known in arrayOf("User-Agent", "Referer", "Cookie", "Origin", "Authorization")) {
            if (key.equals(known, ignoreCase = true)) {
                canonical = known
                break
            }
        }
        if (canonical != null && value != null) target[canonical] = value
    }

    private fun decode(value: String): String {
        return try {
            URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            value
        }
    }

    private fun sameOrigin(a: URL, b: URL): Boolean {
        return a.protocol.equals(b.protocol, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port
    }
}
