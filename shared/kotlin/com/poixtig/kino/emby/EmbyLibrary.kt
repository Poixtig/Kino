// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.emby

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/**
 * Emby / Jellyfin REST API client supporting account authentication, catalog browsing,
 * VOD playback info resolution, Live TV channel enumeration/opening, and coalesced
 * playback progress telemetry.
 */
class EmbyLibrary @Throws(Exception::class) constructor(session: JSONObject) {
    companion object {
        const val PREFIX: String = "emby://account/"
        const val LIVE_CATALOG_PREFIX: String = "mmemby://live-catalog?account="
        const val LIVE_PLAY_PREFIX: String = "mmemby://live?"

        private const val PAGE_SIZE = 40
        private const val MAX_BITRATE = 140_000_000
        private const val VIEWS_CACHE_TTL_MS = 60_000L
        private const val MAX_REDIRECT_HOPS = 6
        private const val MAX_JSON_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val MAX_LIVE_CHANNELS = 2_000
        private const val MAX_EPISODES = 10_000
        private const val TICKS_PER_MS = 10_000L

        private val PRIMARY_IMAGE_PATH = Regex(".*/Items/[A-Za-z0-9_-]+/Images/Primary")
        private val INVISIBLE_CHARS = Regex("[\\u200B-\\u200D\\uFEFF]")
        private val HAS_URI_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*://.*")
        private val LEADING_SLASHES = Regex("^/+")
        private val TRAILING_SLASHES = Regex("/+$")
        private val SAFE_ID_SEGMENT = Regex("[A-Za-z0-9_-]+")

        @JvmStatic
        fun parseLiveAccount(url: String?): String {
            if (url == null) return ""
            return runCatching {
                val uri = URI(url.trim())
                if (!"mmemby".equals(uri.scheme, ignoreCase = true)) return ""
                val host = uri.host
                val validHost = "live".equals(host, ignoreCase = true) ||
                    "live-catalog".equals(host, ignoreCase = true)
                if (!validHost) return ""
                parseQueryMap(uri.rawQuery)["account"]?.trim().orEmpty()
            }.getOrDefault("")
        }

        @JvmStatic
        fun parseLiveChannelId(url: String?): String {
            if (url == null) return ""
            return runCatching {
                val uri = URI(url.trim())
                if (!"mmemby".equals(uri.scheme, ignoreCase = true) ||
                    !"live".equals(uri.host, ignoreCase = true)
                ) {
                    return ""
                }
                parseQueryMap(uri.rawQuery)["id"]?.trim().orEmpty()
            }.getOrDefault("")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun accountKey(session: JSONObject): String {
            val rawBase = session.getString("base")
            val canonicalBase = if (rawBase.lowercase(Locale.US).endsWith("/emby")) {
                normalize(rawBase)
            } else {
                normalizeRoot(rawBase)
            }
            val seed = "$canonicalBase\n${session.getString("user")}"
            val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
            val hex = StringBuilder(digest.size * 2)
            for (byte in digest) {
                hex.append(String.format(Locale.US, "%02x", byte.toInt() and 0xff))
            }
            return hex.toString()
        }

        @JvmStatic
        @Throws(Exception::class)
        fun composeServerAddress(
            useHttps: Boolean,
            hostOrUrl: String?,
            port: String?,
            path: String?,
        ): String {
            var sanitizedHost = sanitizeUserInput(hostOrUrl)
            if (sanitizedHost.isEmpty()) {
                throw IOException("请输入 Emby 服务器地址")
            }
            sanitizedHost = stripEmbyWebSuffix(sanitizedHost)

            val explicitScheme = HAS_URI_SCHEME.matches(sanitizedHost)
            val subPath = TRAILING_SLASHES.replace(LEADING_SLASHES.replace(sanitizeUserInput(path), ""), "")

            val portText = sanitizeUserInput(port)
            val requestedPort = if (portText.isNotEmpty()) {
                val parsedPort = portText.toIntOrNull() ?: -1
                if (parsedPort !in 1..65_535) {
                    throw IOException("端口号需为 1–65535 的数字")
                }
                parsedPort
            } else {
                -1
            }

            val fullCandidate = if (explicitScheme) {
                sanitizedHost
            } else {
                val prefix = if (useHttps) "https://" else "http://"
                prefix + LEADING_SLASHES.replace(sanitizedHost, "")
            }

            val parsedUrl = URL(fullCandidate)
            val protocol = parsedUrl.protocol.lowercase(Locale.US)
            if ((protocol != "http" && protocol != "https") ||
                parsedUrl.host.isEmpty() ||
                parsedUrl.userInfo != null
            ) {
                throw IOException("请输入有效的 Emby 服务器域名或 IP")
            }

            val finalPort = when {
                parsedUrl.port >= 0 -> parsedUrl.port
                requestedPort > 0 -> requestedPort
                !explicitScheme && protocol == "http" -> 8096
                else -> -1
            }

            var finalPath = parsedUrl.path?.let { TRAILING_SLASHES.replace(it, "") }.orEmpty()
            if (finalPath.isEmpty() && subPath.isNotEmpty()) {
                finalPath = "/$subPath"
            }
            val built = if (finalPort > 0) {
                URL(protocol, parsedUrl.host, finalPort, finalPath)
            } else {
                URL(protocol, parsedUrl.host, finalPath)
            }
            return built.toExternalForm()
        }

        @JvmStatic
        @Throws(Exception::class)
        internal fun normalize(raw: String?): String {
            val root = normalizeRoot(raw)
            return if (root.lowercase(Locale.US).endsWith("/emby")) root else "$root/emby"
        }

        @JvmStatic
        @Throws(Exception::class)
        internal fun normalizeRoot(raw: String?): String {
            var cleaned = sanitizeUserInput(raw)
            if (cleaned.isEmpty()) {
                throw IOException("请输入 Emby 服务器根地址")
            }
            val hashIdx = cleaned.indexOf('#')
            if (hashIdx >= 0 && cleaned.lowercase(Locale.US).contains("/web/")) {
                cleaned = cleaned.substring(0, hashIdx)
            }
            cleaned = TRAILING_SLASHES.replace(stripEmbyWebSuffix(cleaned), "")
            if (!HAS_URI_SCHEME.matches(cleaned)) {
                cleaned = "http://$cleaned"
            }

            val parsedUrl = URL(cleaned)
            val validProto = parsedUrl.protocol == "http" || parsedUrl.protocol == "https"
            if (!validProto ||
                parsedUrl.host.isEmpty() ||
                parsedUrl.userInfo != null ||
                parsedUrl.query != null ||
                parsedUrl.ref != null
            ) {
                throw IOException("请输入 Emby 服务器根地址")
            }
            return TRAILING_SLASHES.replace(parsedUrl.toExternalForm(), "")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun login(address: String?, name: String, password: String, device: String): JSONObject {
            val cleaned = sanitizeUserInput(address)
            val hadExplicitScheme = HAS_URI_SCHEME.matches(cleaned)
            val rootUrl = normalizeRoot(cleaned)
            val alreadyHasEmby = rootUrl.lowercase(Locale.US).endsWith("/emby")

            val baseCandidates = ArrayList<String>()
            if (alreadyHasEmby) {
                baseCandidates.add(rootUrl)
            } else {
                baseCandidates.add("$rootUrl/emby")
                baseCandidates.add(rootUrl)
            }

            val parsedRoot = URL(rootUrl)
            if (!hadExplicitScheme &&
                parsedRoot.port < 0 &&
                "http".equals(parsedRoot.protocol, ignoreCase = true)
            ) {
                val fallback8096 = TRAILING_SLASHES.replace(
                    URL("http", parsedRoot.host, 8096, parsedRoot.path).toExternalForm(),
                    "",
                )
                if (!alreadyHasEmby) baseCandidates.add("$fallback8096/emby")
                baseCandidates.add(fallback8096)
            }

            val credentials = JSONObject().put("Username", name).put("Pw", password)
            var matchedBase = baseCandidates[0]
            var authResponse: JSONObject? = null
            var lastFailure: Exception? = null

            for (candidate in baseCandidates) {
                try {
                    authResponse = executeJsonRequest(
                        url = "$candidate/Users/AuthenticateByName",
                        deviceId = device,
                        accessToken = "",
                        postBody = credentials,
                    )
                    matchedBase = candidate
                    break
                } catch (sslErr: SSLException) {
                    lastFailure = sslErr
                    if (candidate.startsWith("https://")) {
                        val hint = detectPlainHttpEmbyHint(candidate)
                        if (hint.isNotEmpty()) throw IOException(hint)
                    }
                    throw sslErr
                } catch (err: Exception) {
                    lastFailure = err
                    if (err.message?.contains("拒绝访问") == true) throw err
                }
            }

            val resp = authResponse ?: throw (lastFailure ?: IOException("无法连接到 Emby 服务器"))
            val accessToken = resp.getString("AccessToken")
            if (accessToken.isEmpty()) {
                throw IOException("Emby 未返回登录凭据")
            }
            val userId = requireSafeSegment(resp.getJSONObject("User").getString("Id"))
            return JSONObject()
                .put("base", matchedBase)
                .put("bareRoot", !matchedBase.lowercase(Locale.US).endsWith("/emby"))
                .put("token", accessToken)
                .put("device", device)
                .put("user", userId)
        }

        private fun sanitizeUserInput(raw: String?): String {
            if (raw == null) return ""
            return INVISIBLE_CHARS.replace(raw, "")
                .replace('\uFF1A', ':')
                .replace('\uFF0F', '/')
                .trim()
        }

        private fun stripEmbyWebSuffix(input: String): String {
            val lower = input.lowercase(Locale.US)
            val webSlash = lower.indexOf("/web/")
            return when {
                webSlash > 0 -> input.substring(0, webSlash)
                lower.endsWith("/web") -> input.substring(0, input.length - 4)
                else -> input
            }
        }

        private fun resolveEffectivePort(uri: URI): Int {
            if (uri.port > 0) return uri.port
            return if ("https".equals(uri.scheme, ignoreCase = true)) 443 else 80
        }

        private fun isSafeRedirect(origin: URI?, next: URI?): Boolean {
            if (origin == null || next == null) return false
            val s1 = origin.scheme ?: return false
            val s2 = next.scheme ?: return false
            val h1 = origin.host ?: return false
            val h2 = next.host ?: return false
            if (!"http".equals(s2, ignoreCase = true) && !"https".equals(s2, ignoreCase = true)) {
                return false
            }
            if (!h1.equals(h2, ignoreCase = true)) return false
            if (s1.equals(s2, ignoreCase = true)) {
                return resolveEffectivePort(origin) == resolveEffectivePort(next)
            }
            return "http".equals(s1, ignoreCase = true) && "https".equals(s2, ignoreCase = true)
        }

        private fun detectPlainHttpEmbyHint(httpsBase: String): String {
            return runCatching {
                val parsed = URL(httpsBase)
                val probePorts = if (parsed.port > 0 && parsed.port != 443 && parsed.port != 8096) {
                    intArrayOf(parsed.port, 8096)
                } else {
                    intArrayOf(8096)
                }
                val basePath = parsed.path?.let { TRAILING_SLASHES.replace(it, "") }.orEmpty()
                for (port in probePorts) {
                    val probeUrl = URL("http", parsed.host, port, "$basePath/System/Info/Public").toExternalForm()
                    val conn = URL(probeUrl).openConnection() as HttpURLConnection
                    try {
                        conn.instanceFollowRedirects = false
                        conn.connectTimeout = 3_000
                        conn.readTimeout = 3_000
                        conn.setRequestProperty("Accept", "application/json")
                        if (conn.responseCode in 200..299) {
                            conn.inputStream.use { stream ->
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(4_096)
                                var n: Int
                                while (stream.read(buf).also { n = it } != -1 && out.size() < 65_536) {
                                    out.write(buf, 0, n)
                                }
                                val info = JSONObject(out.toString("UTF-8"))
                                if (info.has("Id") || info.has("ServerName")) {
                                    val serverName = info.optString("ServerName", "").trim()
                                    val title = if (serverName.isNotEmpty()) "「$serverName」" else "Emby 服务"
                                    return "该服务器未开启 HTTPS，已在 http://${parsed.host}:$port 检测到 $title，请切换为 HTTP（端口 $port）后重试"
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        conn.disconnect()
                    }
                }
                ""
            }.getOrDefault("")
        }

        @Throws(IOException::class)
        private fun requireSafeSegment(value: String): String {
            if (!SAFE_ID_SEGMENT.matches(value)) {
                throw IOException("Emby 媒体或账户编号无效")
            }
            return value
        }

        @Throws(Exception::class)
        private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

        @Throws(Exception::class)
        private fun executeJsonRequest(
            url: String,
            deviceId: String,
            accessToken: String,
            postBody: JSONObject?,
        ): JSONObject {
            var currentUrl = url
            val originUri = URI(url)
            val authValue = buildString {
                append("MediaBrowser Client=\"Kino\", Device=\"Android\", DeviceId=\"")
                append(deviceId)
                append("\", Version=\"1.0.0\"")
                if (accessToken.isNotEmpty()) {
                    append(", Token=\"")
                    append(accessToken)
                    append('"')
                }
            }

            repeat(MAX_REDIRECT_HOPS) {
                val conn = URL(currentUrl).openConnection() as HttpURLConnection
                try {
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 15_000
                    conn.setRequestProperty("Authorization", authValue)
                    conn.setRequestProperty("X-Emby-Authorization", authValue)
                    conn.setRequestProperty("User-Agent", "Kino/1.0")
                    if (accessToken.isNotEmpty()) {
                        conn.setRequestProperty("X-Emby-Token", accessToken)
                    }
                    conn.setRequestProperty("Accept", "application/json")

                    if (postBody != null) {
                        conn.requestMethod = "POST"
                        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        conn.doOutput = true
                        conn.outputStream.use { it.write(postBody.toString().toByteArray(Charsets.UTF_8)) }
                    }

                    val status = conn.responseCode
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        val location = conn.getHeaderField("Location")
                        if (location.isNullOrBlank()) {
                            throw IOException("Emby 重定向地址缺失（HTTP $status）")
                        }
                        val nextUrl = URL(URL(currentUrl), location.trim())
                        if (!isSafeRedirect(originUri, nextUrl.toURI())) {
                            throw IOException("Emby 拒绝跨源或降级重定向，请检查服务器地址")
                        }
                        currentUrl = nextUrl.toExternalForm()
                        return@repeat
                    }

                    if (status == 401 || status == 403) {
                        throw IOException("Emby 拒绝访问，请检查账号或重新登录")
                    }
                    if (status !in 200..299) {
                        throw IOException("Emby 请求失败（HTTP $status）")
                    }

                    conn.inputStream.use { stream ->
                        val sink = ByteArrayOutputStream()
                        val buf = ByteArray(8_192)
                        var read: Int
                        while (stream.read(buf).also { read = it } != -1) {
                            if (sink.size() + read > MAX_JSON_RESPONSE_BYTES) {
                                throw IOException("Emby 响应过大")
                            }
                            sink.write(buf, 0, read)
                        }
                        return if (sink.size() == 0) JSONObject() else JSONObject(sink.toString("UTF-8"))
                    }
                } finally {
                    conn.disconnect()
                }
            }
            throw IOException("Emby 重定向次数过多")
        }

        @Throws(Exception::class)
        private fun parseQueryMap(rawQuery: String?): MutableMap<String, String> {
            val result = LinkedHashMap<String, String>()
            if (rawQuery.isNullOrEmpty()) return result
            for (part in rawQuery.split('&')) {
                val kv = part.split('=', limit = 2)
                val key = URLDecoder.decode(kv[0], "UTF-8")
                val value = if (kv.size == 2) URLDecoder.decode(kv[1], "UTF-8") else ""
                result[key] = value
            }
            return result
        }

        @Throws(Exception::class)
        private fun encodeQueryMap(values: Map<String, String>): String {
            val sb = StringBuilder()
            for ((k, v) in values) {
                if (sb.isNotEmpty()) sb.append('&')
                sb.append(urlEncode(k)).append('=').append(urlEncode(v))
            }
            return sb.toString()
        }
    }

    private val account: String = accountKey(session)
    private val base: String
    private val user: String
    private val token: String
    private val device: String

    @Volatile
    private var cachedHomeJson: String? = null

    @Volatile
    private var cachedHomeAtMs: Long = 0L

    init {
        val rawBase = session.getString("base")
        base = if (session.optBoolean("bareRoot", false)) normalizeRoot(rawBase) else normalize(rawBase)
        user = requireSafeSegment(session.getString("user"))
        token = session.getString("token")
        device = session.getString("device")
    }

    fun accountId(): String = account

    @Throws(Exception::class)
    fun imageHeaders(address: String?): MutableMap<String, String> {
        val raw = address.orEmpty()
        val parsed = URL(raw)
        val withoutFragment = raw.substringBefore('#')
        if (!withoutFragment.startsWith("$base/Items/") || !PRIMARY_IMAGE_PATH.matches(parsed.path.orEmpty())) {
            throw IOException("Emby 海报地址与账户不匹配")
        }
        return HashMap<String, String>().apply { put("X-Emby-Token", token) }
    }

    @Throws(Exception::class)
    fun headersFor(address: String?): MutableMap<String, String> {
        val headers = HashMap<String, String>()
        if (address != null && address.startsWith("$base/Videos/")) {
            headers["X-Emby-Token"] = token
        }
        return headers
    }

    @Throws(Exception::class)
    fun resolve(address: String?, legacyPlayer: Boolean): JSONObject {
        val raw = address.orEmpty()
        val uri = URI(raw)
        val videosPrefix = "${URI(base).path}/Videos/"
        if (headersFor(address).isEmpty() || uri.path == null || !uri.path.startsWith(videosPrefix)) {
            throw IOException("Emby 播放地址与账户不匹配")
        }

        val tail = uri.path.substring(videosPrefix.length)
        val slash = tail.indexOf('/')
        if (slash < 1) throw IOException("Emby 剧集编号无效")

        val itemId = requireSafeSegment(tail.substring(0, slash))
        val wantedSourceId = parseQueryMap(uri.rawQuery)["MediaSourceId"] ?: itemId

        val deviceProfile = buildVodDeviceProfile(legacyPlayer)
        val playbackReq = JSONObject()
            .put("UserId", user)
            .put("IsPlayback", true)
            .put("AutoOpenLiveStream", false)
            .put("EnableDirectPlay", !legacyPlayer)
            .put("EnableDirectStream", true)
            .put("EnableTranscoding", true)
            .put("MaxStreamingBitrate", MAX_BITRATE)
            .put("DeviceProfile", deviceProfile)
        if (wantedSourceId != itemId) {
            playbackReq.put("MediaSourceId", wantedSourceId)
        }

        val info = executeJsonRequest("$base/Items/$itemId/PlaybackInfo", device, token, playbackReq)
        if (info.optString("ErrorCode").isNotEmpty()) {
            throw IOException("Emby 无法为当前账号或设备提供播放方案")
        }

        val sources = info.optJSONArray("MediaSources")
        val selectedSource = selectMediaSource(sources, wantedSourceId, itemId)
            ?: throw IOException("Emby 未返回所选媒体版本")

        if (selectedSource.optBoolean("RequiresOpening")) {
            throw IOException("当前 Emby 资源需要实时流打开协议")
        }

        val playSessionId = info.optString("PlaySessionId")
        val resolvedSourceId = selectedSource.getString("Id")
        if (playSessionId.isEmpty()) {
            throw IOException("Emby 播放会话缺失")
        }

        val useDirect = selectedSource.optBoolean("SupportsDirectStream") ||
            selectedSource.optBoolean("SupportsDirectPlay")
        val queryParams = LinkedHashMap<String, String>()
        val streamEndpoint: String

        if (useDirect) {
            streamEndpoint = "$base/Videos/$itemId/stream"
            queryParams["Static"] = "true"
        } else {
            val transcodeRel = selectedSource.optString("TranscodingUrl")
            if (!selectedSource.optBoolean("SupportsTranscoding") || transcodeRel.isEmpty()) {
                throw IOException("Emby 没有可用的直连或转码方案")
            }
            val resolvedUri = URL(URL("$base/"), transcodeRel).toURI().normalize()
            val serverUri = URI(base)
            if (!serverUri.scheme.equals(resolvedUri.scheme, ignoreCase = true) ||
                !serverUri.authority.equals(resolvedUri.authority, ignoreCase = true) ||
                resolvedUri.userInfo != null ||
                resolvedUri.path == null ||
                !resolvedUri.path.startsWith(videosPrefix)
            ) {
                throw IOException("Emby 转码地址与服务器不匹配")
            }
            queryParams.putAll(parseQueryMap(resolvedUri.rawQuery))
            stripTokenQueryParams(queryParams)
            streamEndpoint = URI(resolvedUri.scheme, resolvedUri.authority, resolvedUri.path, null, null).toString()
        }

        queryParams["MediaSourceId"] = resolvedSourceId
        queryParams["PlaySessionId"] = playSessionId
        queryParams["DeviceId"] = device

        val sessionMeta = JSONObject()
            .put("ItemId", itemId)
            .put("MediaSourceId", resolvedSourceId)
            .put("PlaySessionId", playSessionId)
            .put("PlayMethod", if (useDirect) "DirectStream" else "Transcode")
            .put("CanSeek", true)

        return JSONObject()
            .put("parse", 0)
            .put("url", "$streamEndpoint?${encodeQueryMap(queryParams)}")
            .put("header", JSONObject(headersFor(streamEndpoint) as Map<*, *>))
            .put("embySession", sessionMeta)
    }

    @Throws(Exception::class)
    fun report(
        metadata: JSONObject,
        event: String,
        positionMs: Long,
        paused: Boolean,
        stopped: Boolean,
    ) {
        val payload = JSONObject(metadata.toString())
            .put("PositionTicks", max(0L, positionMs) * TICKS_PER_MS)
            .put("IsPaused", paused)
            .put("EventName", event)

        val endpointSuffix = when {
            stopped -> "/Stopped"
            event == "Start" -> ""
            else -> "/Progress"
        }

        try {
            executeJsonRequest("$base/Sessions/Playing$endpointSuffix", device, token, payload)
        } finally {
            if (stopped) {
                val liveStreamId = metadata.optString("LiveStreamId", "").trim()
                if (liveStreamId.isNotEmpty()) {
                    runCatching {
                        executeJsonRequest(
                            "$base/LiveTv/LiveStreams/Close",
                            device,
                            token,
                            JSONObject().put("LiveStreamId", liveStreamId),
                        )
                    }
                }
            }
        }
    }

    /** Enumerates Live TV channels with active EPG program info from Emby/Jellyfin. */
    @Throws(Exception::class)
    fun liveChannels(): JSONArray {
        val channels = JSONArray()
        var offset = 0
        val batchLimit = 200

        while (offset < MAX_LIVE_CHANNELS) {
            val path =
                "/LiveTv/Channels?UserId=$user&AddCurrentProgram=true&EnableUserData=false&Limit=$batchLimit&StartIndex=$offset"
            val page = getJson(path)
            val items = page.optJSONArray("Items")
            if (items == null || items.length() == 0) break

            for (idx in 0 until items.length()) {
                val row = items.optJSONObject(idx) ?: continue
                val rawId = row.optString("Id", "").trim()
                if (rawId.isEmpty()) continue
                val channelId = requireSafeSegment(rawId)
                val title = row.optString("Name", "").trim().ifEmpty { "频道 ${channels.length() + 1}" }
                val number = row.optString("Number", row.optString("ChannelNumber", "")).trim()
                val primaryTag = row.optJSONObject("ImageTags")?.optString("Primary", "").orEmpty()
                val logoUrl = if (primaryTag.isNotEmpty()) {
                    "$base/Items/$channelId/Images/Primary?maxWidth=300&tag=${urlEncode(primaryTag)}#mm-emby=$account"
                } else {
                    ""
                }

                val epgSummary = formatCurrentProgram(row.optJSONObject("CurrentProgram"))
                val groupName = row.optJSONArray("Tags")
                    ?.takeIf { it.length() > 0 }
                    ?.optString(0, "")
                    ?.trim()
                    .orEmpty()

                channels.put(
                    JSONObject()
                        .put("id", channelId)
                        .put("name", title)
                        .put("number", number)
                        .put("logo", logoUrl)
                        .put("epg", epgSummary)
                        .put("group", groupName)
                        .put("url", "${LIVE_PLAY_PREFIX}account=${urlEncode(account)}&id=${urlEncode(channelId)}"),
                )
            }

            offset += items.length()
            val totalCount = page.optInt("TotalRecordCount", offset)
            if (items.length() < batchLimit || offset >= totalCount) break
        }
        return channels
    }

    /** Resolves an Emby/Jellyfin Live TV channel into a playable stream URL and session metadata. */
    @Throws(Exception::class)
    fun resolveLiveChannel(rawIdOrUri: String?, legacyPlayer: Boolean): JSONObject {
        var channelId = rawIdOrUri?.trim().orEmpty()
        if (channelId.startsWith(LIVE_PLAY_PREFIX)) {
            val targetAccount = parseLiveAccount(channelId)
            if (targetAccount.isNotEmpty() && targetAccount != account) {
                throw IOException("Emby 直播频道与当前账户不匹配")
            }
            channelId = parseLiveChannelId(channelId)
        }
        channelId = requireSafeSegment(channelId)

        val liveProfile = buildLiveDeviceProfile(legacyPlayer)
        val reqBody = JSONObject()
            .put("UserId", user)
            .put("IsPlayback", true)
            .put("AutoOpenLiveStream", true)
            .put("EnableDirectPlay", true)
            .put("EnableDirectStream", true)
            .put("EnableTranscoding", true)
            .put("MaxStreamingBitrate", MAX_BITRATE)
            .put("DeviceProfile", liveProfile)

        val info = executeJsonRequest("$base/Items/$channelId/PlaybackInfo", device, token, reqBody)
        if (info.optString("ErrorCode").isNotEmpty()) {
            throw IOException("Emby 无法打开此直播频道（${info.optString("ErrorCode")}）")
        }

        val sources = info.optJSONArray("MediaSources")
        if (sources == null || sources.length() == 0) {
            throw IOException("Emby 未返回可用的直播流来源")
        }

        var activeSource = sources.optJSONObject(0) ?: throw IOException("Emby 直播流信息无效")
        val playSessionId = info.optString("PlaySessionId", "")
        var liveStreamId = activeSource.optString("LiveStreamId", "").trim()

        if (liveStreamId.isEmpty() &&
            activeSource.optBoolean("RequiresOpening", false) &&
            activeSource.optString("OpenToken", "").trim().isNotEmpty()
        ) {
            val openBody = JSONObject()
                .put("OpenToken", activeSource.optString("OpenToken").trim())
                .put("UserId", user)
                .put("PlaySessionId", playSessionId)
                .put("ItemId", channelId)
                .put("EnableDirectPlay", true)
                .put("EnableDirectStream", true)
                .put("DeviceProfile", liveProfile)
            val opened = executeJsonRequest("$base/LiveTv/LiveStreams/Open", device, token, openBody)
            opened.optJSONObject("MediaSource")?.let { openedSource ->
                activeSource = openedSource
                liveStreamId = activeSource.optString("LiveStreamId", "").trim()
            }
        }

        val sourceId = activeSource.optString("Id", channelId)
        val supportsDirect = activeSource.optBoolean("SupportsDirectStream", false) ||
            activeSource.optBoolean("SupportsDirectPlay", false)
        val directRel = activeSource.optString("DirectStreamUrl", "").trim()
        val transcodeRel = activeSource.optString("TranscodingUrl", "").trim()
        val rawPath = activeSource.optString("Path", "").trim()

        val streamUrl: String
        val streamHeaders = LinkedHashMap<String, String>()
        val playMethod: String

        when {
            supportsDirect && directRel.isNotEmpty() -> {
                streamUrl = resolveSameOriginLiveUrl(directRel, sourceId, playSessionId, liveStreamId)
                streamHeaders["X-Emby-Token"] = token
                playMethod = "DirectStream"
            }
            !supportsDirect && transcodeRel.isNotEmpty() -> {
                streamUrl = resolveSameOriginLiveUrl(transcodeRel, sourceId, playSessionId, liveStreamId)
                streamHeaders["X-Emby-Token"] = token
                playMethod = "Transcode"
            }
            supportsDirect && liveStreamId.isNotEmpty() -> {
                val params = LinkedHashMap<String, String>().apply {
                    put("Static", "true")
                    put("MediaSourceId", sourceId)
                    put("LiveStreamId", liveStreamId)
                    if (playSessionId.isNotEmpty()) put("PlaySessionId", playSessionId)
                    put("DeviceId", device)
                }
                streamUrl = "$base/Videos/$channelId/stream?${encodeQueryMap(params)}"
                streamHeaders["X-Emby-Token"] = token
                playMethod = "DirectStream"
            }
            transcodeRel.isNotEmpty() -> {
                streamUrl = resolveSameOriginLiveUrl(transcodeRel, sourceId, playSessionId, liveStreamId)
                streamHeaders["X-Emby-Token"] = token
                playMethod = "Transcode"
            }
            supportsDirect &&
                (rawPath.startsWith("http://", ignoreCase = true) ||
                    rawPath.startsWith("https://", ignoreCase = true)) -> {
                streamUrl = rawPath
                playMethod = "DirectPlay"
                activeSource.optJSONObject("RequiredHttpHeaders")?.let { reqHeaders ->
                    val iter = reqHeaders.keys()
                    while (iter.hasNext()) {
                        val key = iter.next()
                        val value = reqHeaders.optString(key, "")
                        if (value.isNotEmpty()) streamHeaders[key] = value
                    }
                }
                if (isSameServerOrigin(rawPath)) {
                    streamHeaders["X-Emby-Token"] = token
                }
            }
            else -> throw IOException("Emby 直播频道没有可用的直连或转码地址")
        }

        val sessionMeta = JSONObject()
            .put("ItemId", channelId)
            .put("MediaSourceId", sourceId)
            .put("PlaySessionId", playSessionId)
            .put("PlayMethod", playMethod)
            .put("CanSeek", false)
        if (liveStreamId.isNotEmpty()) {
            sessionMeta.put("LiveStreamId", liveStreamId)
        }

        return JSONObject()
            .put("parse", 0)
            .put("url", streamUrl)
            .put("header", JSONObject(streamHeaders as Map<*, *>))
            .put("embySession", sessionMeta)
    }

    fun track(metadata: JSONObject): Reporter = Reporter(this, metadata)

    /** Coalesces playback progress events onto a single bounded daemon worker. */
    class Reporter internal constructor(
        private val library: EmbyLibrary,
        private val metadata: JSONObject,
    ) : Runnable {
        companion object {
            private const val MIN_UPDATE_INTERVAL_MS = 10_000L

            private val CHECKIN_EXECUTOR = ThreadPoolExecutor(
                0,
                1,
                15L,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(32),
                ThreadFactory { task ->
                    Thread(task, "emby-checkin").apply { isDaemon = true }
                },
            )
        }

        private var active = false
        private var dirty = false
        private var stopped = false
        private var reportedStart = false
        private var paused = false
        private var currentPositionMs = 0L
        private var lastScheduledMs = -MIN_UPDATE_INTERVAL_MS
        private val startedAtNs = System.nanoTime()
        private var pendingEvent = "TimeUpdate"

        @Synchronized
        fun matches(other: JSONObject?): Boolean =
            !stopped &&
                other != null &&
                metadata.optString("PlaySessionId") == other.optString("PlaySessionId")

        @Synchronized
        fun update(positionMs: Long, isPaused: Boolean) {
            if (stopped) return
            currentPositionMs = max(0L, positionMs)
            val pauseToggled = paused != isPaused
            paused = isPaused
            val elapsedMs = (System.nanoTime() - startedAtNs) / 1_000_000L
            if (!pauseToggled && elapsedMs - lastScheduledMs < MIN_UPDATE_INTERVAL_MS) return
            lastScheduledMs = elapsedMs
            pendingEvent = when {
                pauseToggled && paused -> "Pause"
                pauseToggled -> "Unpause"
                else -> "TimeUpdate"
            }
            dirty = true
            enqueueIfIdle()
        }

        @Synchronized
        fun stop(positionMs: Long) {
            if (stopped) return
            stopped = true
            currentPositionMs = max(0L, positionMs)
            dirty = true
            enqueueIfIdle()
        }

        private fun enqueueIfIdle() {
            if (active) return
            active = true
            try {
                CHECKIN_EXECUTOR.execute(this)
            } catch (_: RejectedExecutionException) {
                active = false
            }
        }

        override fun run() {
            while (true) {
                val snapshotPos: Long
                val snapshotPaused: Boolean
                val snapshotStopped: Boolean
                val snapshotEvent: String
                synchronized(this) {
                    if (!dirty) {
                        active = false
                        return
                    }
                    dirty = false
                    snapshotPos = currentPositionMs
                    snapshotPaused = paused
                    snapshotStopped = stopped
                    snapshotEvent = if (reportedStart) pendingEvent else "Start"
                }
                try {
                    library.report(metadata, snapshotEvent, snapshotPos, snapshotPaused, snapshotStopped)
                    synchronized(this) {
                        if (!snapshotStopped) reportedStart = true
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    @Throws(Exception::class)
    fun home(): JSONObject {
        val now = System.currentTimeMillis()
        val cached = cachedHomeJson
        if (cached != null && now - cachedHomeAtMs in 0L..VIEWS_CACHE_TTL_MS) {
            return JSONObject(cached)
        }
        val views = getJson("/Users/$user/Views").getJSONArray("Items")
        val categories = JSONArray()
        for (idx in 0 until views.length()) {
            val view = views.getJSONObject(idx)
            categories.put(
                JSONObject()
                    .put("type_id", view.getString("Id"))
                    .put("type_name", view.optString("Name")),
            )
        }
        val result = JSONObject().put("class", categories).put("list", JSONArray())
        cachedHomeJson = result.toString()
        cachedHomeAtMs = now
        return result
    }

    @Throws(Exception::class)
    fun list(parent: String?, query: String?, page: Int): JSONObject {
        val startIndex = max(0, page - 1) * PAGE_SIZE
        val pathBuilder = StringBuilder(
            "/Users/$user/Items?Recursive=true&IncludeItemTypes=Movie,Series,Video&Fields=Overview,ProductionYear,CommunityRating&Limit=$PAGE_SIZE&StartIndex=$startIndex",
        )
        if (!parent.isNullOrEmpty()) {
            pathBuilder.append("&ParentId=").append(requireSafeSegment(parent))
        }
        if (!query.isNullOrEmpty()) {
            pathBuilder.append("&SearchTerm=").append(urlEncode(query))
        } else {
            pathBuilder.append("&SortBy=DateCreated,SortName&SortOrder=Descending")
        }

        val response = getJson(pathBuilder.toString())
        val items = response.getJSONArray("Items")
        val cards = JSONArray()
        for (idx in 0 until items.length()) {
            cards.put(toVodCard(items.getJSONObject(idx)))
        }

        val totalRecords = response.optInt("TotalRecordCount", startIndex + items.length())
        val pageCount = max(page, (totalRecords + PAGE_SIZE - 1) / PAGE_SIZE)
        return JSONObject()
            .put("list", cards)
            .put("page", page)
            .put("pagecount", pageCount)
    }

    @Throws(Exception::class)
    fun detail(id: String?): JSONObject {
        val itemId = requireSafeSegment(id.orEmpty())
        val item = getJson("/Users/$user/Items/$itemId?Fields=MediaSources,Overview")
        val card = toVodCard(item)
        val episodeEntries = ArrayList<String>()

        if (item.optString("Type") == "Series") {
            var offset = 0
            while (offset < MAX_EPISODES) {
                val page = getJson("/Shows/$itemId/Episodes?UserId=$user&Fields=MediaSources&Limit=200&StartIndex=$offset")
                val episodes = page.getJSONArray("Items")
                for (idx in 0 until episodes.length()) {
                    appendEpisodeEntry(episodeEntries, episodes.getJSONObject(idx))
                }
                offset += episodes.length()
                if (episodes.length() == 0 || offset >= page.optInt("TotalRecordCount", offset)) break
            }
        } else {
            appendEpisodeEntry(episodeEntries, item)
        }

        val playUrl = episodeEntries.joinToString("#")
        return JSONObject().put(
            "list",
            JSONArray().put(
                card.put("vod_play_from", "Emby").put("vod_play_url", playUrl),
            ),
        )
    }

    @Throws(Exception::class)
    private fun getJson(path: String): JSONObject = executeJsonRequest(base + path, device, token, null)

    @Throws(Exception::class)
    private fun toVodCard(item: JSONObject): JSONObject {
        val itemId = requireSafeSegment(item.getString("Id"))
        val primaryTag = item.optJSONObject("ImageTags")?.optString("Primary").orEmpty()
        val picUrl = if (primaryTag.isNotEmpty()) {
            "$base/Items/$itemId/Images/Primary?maxWidth=500&tag=${urlEncode(primaryTag)}#mm-emby=$account"
        } else {
            ""
        }
        val card = JSONObject()
            .put("vod_id", itemId)
            .put("vod_name", item.optString("Name"))
            .put("vod_year", item.optString("ProductionYear"))
            .put("vod_content", item.optString("Overview"))
            .put("vod_pic", picUrl)

        val rating = item.optDouble("CommunityRating", 0.0)
        if (rating in 2.0..9.9) {
            card.put("vod_douban_score", String.format(Locale.US, "%.1f", rating))
        }
        return card
    }

    private fun formatMediaSourceBadge(source: JSONObject): String {
        val parts = ArrayList<String>(2)
        val rawName = source.optString("Name", "").trim().replace('#', '＃').replace('$', '＄')
        val sizeBytes = source.optLong("Size", 0L)
        if (rawName.isNotEmpty()) {
            parts.add(if (rawName.length > 28) rawName.substring(0, 28) else rawName)
        }
        if (sizeBytes >= 100L * 1024L * 1024L) {
            val gb = sizeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            parts.add(String.format(Locale.US, "%.1fGB", gb))
        }
        return parts.joinToString(" · ")
    }

    @Throws(Exception::class)
    private fun appendEpisodeEntry(target: MutableList<String>, item: JSONObject) {
        val itemId = requireSafeSegment(item.getString("Id"))
        val mediaSources = item.optJSONArray("MediaSources")
        var baseLabel = item.optString("Name", "正片").replace('#', '＃').replace('$', '＄')
        if (item.has("ParentIndexNumber") && item.has("IndexNumber")) {
            baseLabel = "S${item.getInt("ParentIndexNumber")}E${item.getInt("IndexNumber")} $baseLabel"
        }
        if (mediaSources != null && mediaSources.length() > 1) {
            val cap = minOf(mediaSources.length(), 6)
            for (idx in 0 until cap) {
                val srcObj = mediaSources.optJSONObject(idx) ?: continue
                val sourceId = srcObj.optString("Id", "").trim().ifEmpty { continue }
                val badge = formatMediaSourceBadge(srcObj)
                val label = if (badge.isNotEmpty()) "$baseLabel [$badge]" else "$baseLabel [版本${idx + 1}]"
                target.add("$label\$$base/Videos/$itemId/stream?Static=true&MediaSourceId=${urlEncode(sourceId)}")
            }
            if (target.isNotEmpty()) return
        }
        val sourceId = if (mediaSources != null && mediaSources.length() > 0) {
            mediaSources.getJSONObject(0).optString("Id", itemId)
        } else {
            itemId
        }
        target.add("$baseLabel\$$base/Videos/$itemId/stream?Static=true&MediaSourceId=${urlEncode(sourceId)}")
    }

    private fun buildVodDeviceProfile(legacyPlayer: Boolean): JSONObject =
        JSONObject()
            .put("Name", "Kino")
            .put("MaxStreamingBitrate", MAX_BITRATE)
            .put(
                "DirectPlayProfiles",
                JSONArray().put(
                    JSONObject()
                        .put("Type", "Video")
                        .put("Container", if (legacyPlayer) "mp4,m4v" else "mp4,m4v,mkv,mov,ts,m2ts,webm,avi,flv")
                        .put("VideoCodec", if (legacyPlayer) "h264" else "h264,hevc,h265,vp9,av1,mpeg4,mpeg2video,vc1")
                        .put("AudioCodec", if (legacyPlayer) "aac,mp3" else "aac,mp3,ac3,eac3,dts,truehd,flac,opus,vorbis,pcm,alac"),
                ),
            )
            .put("TranscodingProfiles", buildHlsTranscodingProfiles())

    private fun buildLiveDeviceProfile(legacyPlayer: Boolean): JSONObject =
        JSONObject()
            .put("Name", "Kino Live")
            .put("MaxStreamingBitrate", MAX_BITRATE)
            .put(
                "DirectPlayProfiles",
                JSONArray().put(
                    JSONObject()
                        .put("Type", "Video")
                        .put("Container", if (legacyPlayer) "ts,mp4,m3u8" else "ts,mpegts,mp4,m4v,mkv,hls,m3u8")
                        .put("VideoCodec", if (legacyPlayer) "h264" else "h264,hevc,h265,mpeg2video")
                        .put("AudioCodec", if (legacyPlayer) "aac,mp3" else "aac,mp3,mp2,ac3,eac3"),
                ),
            )
            .put("TranscodingProfiles", buildHlsTranscodingProfiles())

    private fun buildHlsTranscodingProfiles(): JSONArray =
        JSONArray().put(
            JSONObject()
                .put("Type", "Video")
                .put("Container", "ts")
                .put("Protocol", "hls")
                .put("VideoCodec", "h264")
                .put("AudioCodec", "aac")
                .put("Context", "Streaming")
                .put("MaxAudioChannels", "2")
                .put("MinSegments", 1),
        )

    private fun selectMediaSource(sources: JSONArray?, wantedId: String, itemId: String): JSONObject? {
        if (sources == null || sources.length() == 0) return null
        var matched: JSONObject? = null
        for (idx in 0 until sources.length()) {
            val candidate = sources.optJSONObject(idx) ?: continue
            if (candidate.optString("Id") == wantedId) {
                matched = candidate
            }
        }
        if (matched == null && wantedId == itemId) {
            matched = sources.optJSONObject(0)
        }
        return matched?.takeIf { it.optString("Id").isNotEmpty() }
    }

    private fun stripTokenQueryParams(params: MutableMap<String, String>) {
        val toRemove = params.keys.filter {
            it.equals("api_key", ignoreCase = true) || it.equals("x-emby-token", ignoreCase = true)
        }
        for (key in toRemove) params.remove(key)
    }

    private fun formatCurrentProgram(program: JSONObject?): String {
        if (program == null) return ""
        val title = program.optString("Name", "").trim()
        if (title.isEmpty()) return ""
        val episodeTitle = program.optString("EpisodeTitle", "").trim()
        return if (episodeTitle.isNotEmpty() && !episodeTitle.equals(title, ignoreCase = true)) {
            "$title · $episodeTitle"
        } else {
            title
        }
    }

    private fun isSameServerOrigin(candidateUrl: String): Boolean {
        return runCatching {
            val server = URI(base)
            val target = URI(candidateUrl)
            server.scheme.equals(target.scheme, ignoreCase = true) &&
                server.authority.equals(target.authority, ignoreCase = true)
        }.getOrDefault(false)
    }

    @Throws(Exception::class)
    private fun resolveSameOriginLiveUrl(
        relOrAbs: String,
        sourceId: String,
        playSessionId: String,
        liveStreamId: String,
    ): String {
        val target = URL(URL("$base/"), relOrAbs).toURI().normalize()
        val server = URI(base)
        if (!server.scheme.equals(target.scheme, ignoreCase = true) ||
            !server.authority.equals(target.authority, ignoreCase = true) ||
            target.userInfo != null
        ) {
            throw IOException("Emby 直播流地址与服务器不匹配")
        }

        val params = LinkedHashMap<String, String>()
        params.putAll(parseQueryMap(target.rawQuery))
        stripTokenQueryParams(params)
        if (sourceId.isNotEmpty() && !params.containsKey("MediaSourceId")) params["MediaSourceId"] = sourceId
        if (playSessionId.isNotEmpty() && !params.containsKey("PlaySessionId")) params["PlaySessionId"] = playSessionId
        if (liveStreamId.isNotEmpty() && !params.containsKey("LiveStreamId")) params["LiveStreamId"] = liveStreamId
        if (!params.containsKey("DeviceId")) params["DeviceId"] = device

        val basePath = URI(target.scheme, target.authority, target.path, null, null).toString()
        return if (params.isEmpty()) basePath else "$basePath?${encodeQueryMap(params)}"
    }
}
