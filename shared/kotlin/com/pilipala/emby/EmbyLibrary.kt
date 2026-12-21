// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.emby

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

/** Emby REST client shared by Android standard and API 14 Lite. */
class EmbyLibrary @Throws(Exception::class) constructor(session: JSONObject) {
    companion object {
        const val PREFIX: String = "emby://account/"
        const val LIVE_CATALOG_PREFIX: String = "mmemby://live-catalog?account="
        const val LIVE_PLAY_PREFIX: String = "mmemby://live?"
        private const val PAGE_SIZE = 40

        private val IMAGE_PRIMARY_PATH_REGEX = Regex(".*/Items/[a-zA-Z0-9_-]+/Images/Primary")
        private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200D\\uFEFF]")
        private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")
        private val LEADING_SLASHES_REGEX = Regex("^/+")
        private val TRAILING_SLASHES_REGEX = Regex("/+$")
        private val SEGMENT_ID_REGEX = Regex("[a-zA-Z0-9_-]+")

        @JvmStatic
        fun parseLiveAccount(url: String?): String {
            if (url == null) return ""
            return try {
                val u = URI(url.trim())
                if (!"mmemby".equals(u.scheme, ignoreCase = true)) return ""
                val host = u.host
                if (!"live".equals(host, ignoreCase = true) && !"live-catalog".equals(host, ignoreCase = true)) {
                    return ""
                }
                val q = query(u.rawQuery)
                q["account"]?.trim() ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JvmStatic
        fun parseLiveChannelId(url: String?): String {
            if (url == null) return ""
            return try {
                val u = URI(url.trim())
                if (!"mmemby".equals(u.scheme, ignoreCase = true) ||
                    !"live".equals(u.host, ignoreCase = true)
                ) {
                    return ""
                }
                val q = query(u.rawQuery)
                q["id"]?.trim() ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun accountKey(session: JSONObject): String {
            val rawBase = session.getString("base")
            val normBase = if (rawBase.lowercase(Locale.US).endsWith("/emby")) {
                normalize(rawBase)
            } else {
                normalizeRoot(rawBase)
            }
            val identity = "$normBase\n${session.getString("user")}"
            val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(charset("UTF-8")))
            val key = StringBuilder()
            for (value in digest) {
                key.append(String.format(Locale.US, "%02x", value.toInt() and 255))
            }
            return key.toString()
        }

        private fun cleanInput(raw: String?): String {
            if (raw == null) return ""
            return ZERO_WIDTH_REGEX.replace(raw, "")
                .replace('\uFF1A', ':')
                .replace('\uFF0F', '/')
                .trim()
        }

        @JvmStatic
        @Throws(Exception::class)
        fun composeServerAddress(
            useHttps: Boolean,
            hostOrUrl: String?,
            port: String?,
            path: String?,
        ): String {
            var raw = cleanInput(hostOrUrl)
            if (raw.isEmpty()) throw IOException("请输入 Emby 服务器地址")
            val lower = raw.lowercase(Locale.US)
            val webIdx = lower.indexOf("/web/")
            if (webIdx > 0) {
                raw = raw.substring(0, webIdx)
            } else if (lower.endsWith("/web")) {
                raw = raw.substring(0, raw.length - 4)
            }
            val hasScheme = SCHEME_PREFIX_REGEX.matches(raw)
            val sub = TRAILING_SLASHES_REGEX.replace(LEADING_SLASHES_REGEX.replace(cleanInput(path), ""), "")
            val portStr = cleanInput(port)
            var explicitPort = -1
            if (portStr.isNotEmpty()) {
                explicitPort = portStr.toIntOrNull() ?: -1
                if (explicitPort < 1 || explicitPort > 65535) {
                    throw IOException("端口号需为 1–65535 的数字")
                }
            }
            val candidate = if (hasScheme) {
                raw
            } else {
                (if (useHttps) "https://" else "http://") + LEADING_SLASHES_REGEX.replace(raw, "")
            }
            val url = URL(candidate)
            val proto = url.protocol.lowercase(Locale.US)
            if (!("http" == proto || "https" == proto) || url.host.isEmpty() || url.userInfo != null) {
                throw IOException("请输入有效的 Emby 服务器域名或 IP")
            }
            var targetPort = url.port
            if (targetPort < 0) {
                if (explicitPort > 0) {
                    targetPort = explicitPort
                } else if (!hasScheme && "http" == proto) {
                    targetPort = 8096
                }
            }
            var urlPath = if (url.path == null) "" else TRAILING_SLASHES_REGEX.replace(url.path, "")
            if (urlPath.isEmpty() && sub.isNotEmpty()) {
                urlPath = "/$sub"
            }
            return (if (targetPort > 0) URL(proto, url.host, targetPort, urlPath) else URL(proto, url.host, urlPath))
                .toExternalForm()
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
            var cleaned = cleanInput(raw)
            if (cleaned.isEmpty()) throw IOException("请输入 Emby 服务器根地址")
            val hash = cleaned.indexOf('#')
            if (hash >= 0 && cleaned.lowercase(Locale.US).contains("/web/")) {
                cleaned = cleaned.substring(0, hash)
            }
            val lower = cleaned.lowercase(Locale.US)
            val webIdx = lower.indexOf("/web/")
            if (webIdx > 0) {
                cleaned = TRAILING_SLASHES_REGEX.replace(cleaned.substring(0, webIdx), "")
            } else if (lower.endsWith("/web")) {
                cleaned = TRAILING_SLASHES_REGEX.replace(cleaned.substring(0, cleaned.length - 4), "")
            }
            if (!SCHEME_PREFIX_REGEX.matches(cleaned)) {
                cleaned = "http://$cleaned"
            }
            val url = URL(cleaned)
            if (!(url.protocol == "http" || url.protocol == "https") ||
                url.host.isEmpty() ||
                url.userInfo != null ||
                url.query != null ||
                url.ref != null
            ) {
                throw IOException("请输入 Emby 服务器根地址")
            }
            return TRAILING_SLASHES_REGEX.replace(url.toExternalForm(), "")
        }

        private fun effectivePort(uri: URI): Int {
            val port = uri.port
            if (port > 0) return port
            return if ("https".equals(uri.scheme, ignoreCase = true)) 443 else 80
        }

        private fun isAllowedRedirect(origin: URI?, next: URI?): Boolean {
            if (origin == null || next == null) return false
            val s1 = origin.scheme
            val s2 = next.scheme
            val h1 = origin.host
            val h2 = next.host
            if (s1 == null || s2 == null || h1 == null || h2 == null) return false
            if (!("http".equals(s2, ignoreCase = true) || "https".equals(s2, ignoreCase = true))) return false
            if (!h1.equals(h2, ignoreCase = true)) return false
            if (s1.equals(s2, ignoreCase = true)) {
                return effectivePort(origin) == effectivePort(next)
            }
            return "http".equals(s1, ignoreCase = true) && "https".equals(s2, ignoreCase = true)
        }

        private fun probeHttpEmbyHint(httpsBase: String): String {
            try {
                val u = URL(httpsBase)
                val ports = if (u.port > 0 && u.port != 443 && u.port != 8096) {
                    intArrayOf(u.port, 8096)
                } else {
                    intArrayOf(8096)
                }
                val p = if (u.path == null) "" else TRAILING_SLASHES_REGEX.replace(u.path, "")
                for (port in ports) {
                    val probe = URL("http", u.host, port, "$p/System/Info/Public").toExternalForm()
                    val c = URL(probe).openConnection() as HttpURLConnection
                    try {
                        c.instanceFollowRedirects = false
                        c.connectTimeout = 3000
                        c.readTimeout = 3000
                        c.setRequestProperty("Accept", "application/json")
                        if (c.responseCode in 200..299) {
                            c.inputStream.use { input ->
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(4096)
                                var n: Int
                                while (input.read(buf).also { n = it } != -1 && out.size() < 65536) {
                                    out.write(buf, 0, n)
                                }
                                val info = JSONObject(out.toString("UTF-8"))
                                if (info.has("Id") || info.has("ServerName")) {
                                    val sName = info.optString("ServerName", "").trim()
                                    val label = if (sName.isNotEmpty()) "「$sName」" else "Emby 服务"
                                    return "该服务器未开启 HTTPS，已在 http://${u.host}:$port 检测到 $label，请切换为 HTTP（端口 $port）后重试"
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        c.disconnect()
                    }
                }
            } catch (_: Exception) {
            }
            return ""
        }

        @Throws(IOException::class)
        private fun segment(value: String): String {
            if (!SEGMENT_ID_REGEX.matches(value)) throw IOException("Emby 媒体或账户编号无效")
            return value
        }

        @Throws(Exception::class)
        private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

        @Throws(Exception::class)
        private fun request(url: String, device: String, token: String, body: JSONObject?): JSONObject {
            var currentUrl = url
            val originUri = URI(url)
            val authHeader =
                "MediaBrowser Client=\"Marco Movie\", Device=\"Android\", DeviceId=\"$device\", Version=\"1.0.0\"" +
                    if (token.isNotEmpty()) ", Token=\"$token\"" else ""
            for (hop in 0 until 6) {
                val c = URL(currentUrl).openConnection() as HttpURLConnection
                try {
                    c.instanceFollowRedirects = false
                    c.connectTimeout = 10000
                    c.readTimeout = 15000
                    c.setRequestProperty("Authorization", authHeader)
                    c.setRequestProperty("X-Emby-Authorization", authHeader)
                    c.setRequestProperty("User-Agent", "MarcoMovie/1.0")
                    if (token.isNotEmpty()) c.setRequestProperty("X-Emby-Token", token)
                    c.setRequestProperty("Accept", "application/json")
                    if (body != null) {
                        c.requestMethod = "POST"
                        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        c.doOutput = true
                        c.outputStream.use { it.write(body.toString().toByteArray(charset("UTF-8"))) }
                    }
                    val status = c.responseCode
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        val loc = c.getHeaderField("Location")
                        if (loc.isNullOrBlank()) {
                            throw IOException("Emby 重定向地址缺失（HTTP $status）")
                        }
                        val nextUrl = URL(URL(currentUrl), loc.trim())
                        if (!isAllowedRedirect(originUri, nextUrl.toURI())) {
                            throw IOException("Emby 拒绝跨源或降级重定向，请检查服务器地址")
                        }
                        currentUrl = nextUrl.toExternalForm()
                        continue
                    }
                    if (status == 401 || status == 403) throw IOException("Emby 拒绝访问，请检查账号或重新登录")
                    if (status < 200 || status >= 300) throw IOException("Emby 请求失败（HTTP $status）")
                    c.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            if (out.size() + n > 4 * 1024 * 1024) throw IOException("Emby 响应过大")
                            out.write(buf, 0, n)
                        }
                        return if (out.size() == 0) JSONObject() else JSONObject(out.toString("UTF-8"))
                    }
                } finally {
                    c.disconnect()
                }
            }
            throw IOException("Emby 重定向次数过多")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun login(address: String?, name: String, password: String, device: String): JSONObject {
            val trimmedInput = cleanInput(address)
            val rawHasScheme = SCHEME_PREFIX_REGEX.matches(trimmedInput)
            val bareRoot = normalizeRoot(trimmedInput)
            val userSpecifiedEmby = bareRoot.lowercase(Locale.US).endsWith("/emby")
            val candidates = ArrayList<String>()
            if (userSpecifiedEmby) {
                candidates.add(bareRoot)
            } else {
                candidates.add("$bareRoot/emby")
                candidates.add(bareRoot)
            }
            val bareUrl = URL(bareRoot)
            if (!rawHasScheme && bareUrl.port < 0 && "http".equals(bareUrl.protocol, ignoreCase = true)) {
                val host8096 = TRAILING_SLASHES_REGEX.replace(
                    URL("http", bareUrl.host, 8096, bareUrl.path).toExternalForm(),
                    "",
                )
                if (!userSpecifiedEmby) candidates.add("$host8096/emby")
                candidates.add(host8096)
            }
            val authBody = JSONObject().put("Username", name).put("Pw", password)
            var activeBase = candidates[0]
            var response: JSONObject? = null
            var lastErr: Exception? = null
            for (cand in candidates) {
                try {
                    response = request("$cand/Users/AuthenticateByName", device, "", authBody)
                    activeBase = cand
                    break
                } catch (sslEx: SSLException) {
                    lastErr = sslEx
                    if (cand.startsWith("https://")) {
                        val hint = probeHttpEmbyHint(cand)
                        if (hint.isNotEmpty()) throw IOException(hint)
                    }
                    throw sslEx
                } catch (err: Exception) {
                    lastErr = err
                    val msg = err.message
                    if (msg != null && msg.contains("拒绝访问")) throw err
                }
            }
            if (response == null) {
                if (lastErr != null) throw lastErr
                throw IOException("无法连接到 Emby 服务器")
            }
            val token = response.getString("AccessToken")
            if (token.isEmpty()) throw IOException("Emby 未返回登录凭据")
            val userId = segment(response.getJSONObject("User").getString("Id"))
            return JSONObject()
                .put("base", activeBase)
                .put("bareRoot", !activeBase.lowercase(Locale.US).endsWith("/emby"))
                .put("token", token)
                .put("device", device)
                .put("user", userId)
        }

        @Throws(Exception::class)
        private fun query(raw: String?): MutableMap<String, String> {
            val values = LinkedHashMap<String, String>()
            if (raw == null) return values
            for (entry in raw.split('&')) {
                val pair = entry.split('=', limit = 2)
                values[URLDecoder.decode(pair[0], "UTF-8")] =
                    if (pair.size == 2) URLDecoder.decode(pair[1], "UTF-8") else ""
            }
            return values
        }

        @Throws(Exception::class)
        private fun queryString(values: Map<String, String>): String {
            val out = StringBuilder()
            for ((k, v) in values) {
                if (out.isNotEmpty()) out.append('&')
                out.append(encode(k)).append('=').append(encode(v))
            }
            return out.toString()
        }
    }

    private val account: String = accountKey(session)
    private val base: String
    private val user: String
    private val token: String
    private val device: String

    init {
        val rawBase = session.getString("base")
        base = if (session.optBoolean("bareRoot", false)) normalizeRoot(rawBase) else normalize(rawBase)
        user = segment(session.getString("user"))
        token = session.getString("token")
        device = session.getString("device")
    }

    fun accountId(): String = account

    @Throws(Exception::class)
    fun imageHeaders(address: String?): MutableMap<String, String> {
        val safeAddr = address ?: ""
        val url = URL(safeAddr)
        val hashIdx = safeAddr.indexOf('#')
        val cleanAddr = if (hashIdx < 0) safeAddr else safeAddr.substring(0, hashIdx)
        if (!cleanAddr.startsWith("$base/Items/") || !IMAGE_PRIMARY_PATH_REGEX.matches(url.path ?: "")) {
            throw IOException("Emby 海报地址与账户不匹配")
        }
        val h = HashMap<String, String>()
        h["X-Emby-Token"] = token
        return h
    }

    @Throws(Exception::class)
    fun headersFor(address: String?): MutableMap<String, String> {
        val h = HashMap<String, String>()
        if (address != null && address.startsWith("$base/Videos/")) h["X-Emby-Token"] = token
        return h
    }

    @Throws(Exception::class)
    fun resolve(address: String?, legacyPlayer: Boolean): JSONObject {
        val safeAddr = address ?: ""
        val original = URI(safeAddr)
        val prefix = "${URI(base).path}/Videos/"
        if (headersFor(address).isEmpty() || original.path == null || !original.path.startsWith(prefix)) {
            throw IOException("Emby 播放地址与账户不匹配")
        }
        val rest = original.path.substring(prefix.length)
        val end = rest.indexOf('/')
        if (end < 1) throw IOException("Emby 剧集编号无效")
        val id = segment(rest.substring(0, end))
        val q = query(original.rawQuery)
        val wanted = q["MediaSourceId"] ?: id
        val profile = JSONObject()
            .put("Name", "Marco Movie")
            .put("MaxStreamingBitrate", 80000000)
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
            .put(
                "TranscodingProfiles",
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
                ),
            )
        val body = JSONObject()
            .put("UserId", user)
            .put("IsPlayback", true)
            .put("AutoOpenLiveStream", false)
            .put("EnableDirectPlay", !legacyPlayer)
            .put("EnableDirectStream", true)
            .put("EnableTranscoding", true)
            .put("MaxStreamingBitrate", 80000000)
            .put("DeviceProfile", profile)
        if (wanted != id) body.put("MediaSourceId", wanted)
        val info = request("$base/Items/$id/PlaybackInfo", device, token, body)
        if (info.optString("ErrorCode").isNotEmpty()) throw IOException("Emby 无法为当前账号或设备提供播放方案")
        val sources = info.optJSONArray("MediaSources")
        var source: JSONObject? = null
        if (sources != null) {
            for (i in 0 until sources.length()) {
                val candidate = sources.optJSONObject(i)
                if (candidate != null && wanted == candidate.optString("Id")) source = candidate
            }
        }
        if (source == null && wanted == id && sources != null && sources.length() > 0) {
            source = sources.optJSONObject(0)
        }
        if (source == null || source.optString("Id").isEmpty()) {
            throw IOException("Emby 未返回所选媒体版本")
        }
        if (source.optBoolean("RequiresOpening")) throw IOException("当前 Emby 资源需要实时流打开协议")
        val session = info.optString("PlaySessionId")
        val sourceId = source.getString("Id")
        if (session.isEmpty()) throw IOException("Emby 播放会话缺失")
        val direct = source.optBoolean("SupportsDirectStream") || source.optBoolean("SupportsDirectPlay")
        val params = LinkedHashMap<String, String>()
        val stream: String
        if (direct) {
            stream = "$base/Videos/$id/stream"
            params["Static"] = "true"
        } else {
            if (!source.optBoolean("SupportsTranscoding") || source.optString("TranscodingUrl").isEmpty()) {
                throw IOException("Emby 没有可用的直连或转码方案")
            }
            val target = URL(URL("$base/"), source.getString("TranscodingUrl")).toURI().normalize()
            val server = URI(base)
            if (!server.scheme.equals(target.scheme, ignoreCase = true) ||
                !server.authority.equals(target.authority, ignoreCase = true) ||
                target.userInfo != null ||
                target.path == null ||
                !target.path.startsWith(prefix)
            ) {
                throw IOException("Emby 转码地址与服务器不匹配")
            }
            params.putAll(query(target.rawQuery))
            for (key in ArrayList(params.keys)) {
                if (key.equals("api_key", ignoreCase = true) || key.equals("x-emby-token", ignoreCase = true)) {
                    params.remove(key)
                }
            }
            stream = URI(target.scheme, target.authority, target.path, null, null).toString()
        }
        params["MediaSourceId"] = sourceId
        params["PlaySessionId"] = session
        params["DeviceId"] = device
        val metadata = JSONObject()
            .put("ItemId", id)
            .put("MediaSourceId", sourceId)
            .put("PlaySessionId", session)
            .put("PlayMethod", if (direct) "DirectStream" else "Transcode")
            .put("CanSeek", true)
        return JSONObject()
            .put("parse", 0)
            .put("url", "$stream?${queryString(params)}")
            .put("header", JSONObject(headersFor(stream) as Map<*, *>))
            .put("embySession", metadata)
    }

    @Throws(Exception::class)
    fun report(
        metadata: JSONObject,
        event: String,
        positionMs: Long,
        paused: Boolean,
        stopped: Boolean,
    ) {
        val body = JSONObject(metadata.toString())
            .put("PositionTicks", max(0L, positionMs) * 10000L)
            .put("IsPaused", paused)
            .put("EventName", event)
        val suffix = if (stopped) "/Stopped" else if (event == "Start") "" else "/Progress"
        try {
            request("$base/Sessions/Playing$suffix", device, token, body)
        } finally {
            if (stopped) {
                val liveStreamId = metadata.optString("LiveStreamId", "").trim()
                if (liveStreamId.isNotEmpty()) {
                    try {
                        request(
                            "$base/LiveTv/LiveStreams/Close",
                            device,
                            token,
                            JSONObject().put("LiveStreamId", liveStreamId),
                        )
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    /** Fetches Live TV channels (with CurrentProgram EPG) from Emby or Jellyfin. */
    @Throws(Exception::class)
    fun liveChannels(): JSONArray {
        val out = JSONArray()
        var start = 0
        val limit = 200
        while (start < 2000) {
            val path =
                "/LiveTv/Channels?UserId=$user&AddCurrentProgram=true&EnableUserData=false&Limit=$limit&StartIndex=$start"
            val resp = get(path)
            val items = resp.optJSONArray("Items")
            if (items == null || items.length() == 0) break
            for (i in 0 until items.length()) {
                val row = items.optJSONObject(i) ?: continue
                val rawId = row.optString("Id", "").trim()
                if (rawId.isEmpty()) continue
                val id = segment(rawId)
                var name = row.optString("Name", "").trim()
                if (name.isEmpty()) name = "频道 ${out.length() + 1}"
                val number = row.optString("Number", row.optString("ChannelNumber", "")).trim()
                val tag = row.optJSONObject("ImageTags")?.optString("Primary", "") ?: ""
                val logo = if (tag.isNotEmpty()) {
                    "$base/Items/$id/Images/Primary?maxWidth=300&tag=${encode(tag)}#mm-emby=$account"
                } else {
                    ""
                }
                var epg = ""
                val prog = row.optJSONObject("CurrentProgram")
                if (prog != null) {
                    val pName = prog.optString("Name", "").trim()
                    val pEp = prog.optString("EpisodeTitle", "").trim()
                    if (pName.isNotEmpty()) {
                        epg = if (pEp.isNotEmpty() && !pEp.equals(pName, ignoreCase = true)) {
                            "$pName · $pEp"
                        } else {
                            pName
                        }
                    }
                }
                var group = ""
                val tags = row.optJSONArray("Tags")
                if (tags != null && tags.length() > 0) {
                    group = tags.optString(0, "").trim()
                }
                out.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", name)
                        .put("number", number)
                        .put("logo", logo)
                        .put("epg", epg)
                        .put("group", group)
                        .put("url", "${LIVE_PLAY_PREFIX}account=${encode(account)}&id=${encode(id)}"),
                )
            }
            start += items.length()
            val total = resp.optInt("TotalRecordCount", start)
            if (items.length() < limit || start >= total) break
        }
        return out
    }

    /** Resolves an Emby / Jellyfin Live TV channel into a playable stream URL with live session metadata. */
    @Throws(Exception::class)
    fun resolveLiveChannel(rawIdOrUri: String?, legacyPlayer: Boolean): JSONObject {
        var id = rawIdOrUri?.trim() ?: ""
        if (id.startsWith(LIVE_PLAY_PREFIX)) {
            val acct = parseLiveAccount(id)
            if (acct.isNotEmpty() && acct != account) {
                throw IOException("Emby 直播频道与当前账户不匹配")
            }
            id = parseLiveChannelId(id)
        }
        id = segment(id)
        val profile = JSONObject()
            .put("Name", "Marco Movie Live")
            .put("MaxStreamingBitrate", 80000000)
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
            .put(
                "TranscodingProfiles",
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
                ),
            )
        val body = JSONObject()
            .put("UserId", user)
            .put("IsPlayback", true)
            .put("AutoOpenLiveStream", true)
            .put("EnableDirectPlay", true)
            .put("EnableDirectStream", true)
            .put("EnableTranscoding", true)
            .put("MaxStreamingBitrate", 80000000)
            .put("DeviceProfile", profile)
        val info = request("$base/Items/$id/PlaybackInfo", device, token, body)
        if (info.optString("ErrorCode").isNotEmpty()) {
            throw IOException("Emby 无法打开此直播频道（${info.optString("ErrorCode")}）")
        }
        val sources = info.optJSONArray("MediaSources")
        if (sources == null || sources.length() == 0) {
            throw IOException("Emby 未返回可用的直播流来源")
        }
        var source = sources.optJSONObject(0) ?: throw IOException("Emby 直播流信息无效")
        val session = info.optString("PlaySessionId", "")
        var liveStreamId = source.optString("LiveStreamId", "").trim()
        if (liveStreamId.isEmpty() &&
            source.optBoolean("RequiresOpening", false) &&
            source.optString("OpenToken", "").trim().isNotEmpty()
        ) {
            val openReq = JSONObject()
                .put("OpenToken", source.optString("OpenToken").trim())
                .put("UserId", user)
                .put("PlaySessionId", session)
                .put("ItemId", id)
                .put("EnableDirectPlay", true)
                .put("EnableDirectStream", true)
                .put("DeviceProfile", profile)
            val opened = request("$base/LiveTv/LiveStreams/Open", device, token, openReq)
            val openedSource = opened.optJSONObject("MediaSource")
            if (openedSource != null) {
                source = openedSource
                liveStreamId = source.optString("LiveStreamId", "").trim()
            }
        }
        val sourceId = source.optString("Id", id)
        val direct = source.optBoolean("SupportsDirectStream", false) ||
            source.optBoolean("SupportsDirectPlay", false)
        val directRel = source.optString("DirectStreamUrl", "").trim()
        val transRel = source.optString("TranscodingUrl", "").trim()
        val rawPath = source.optString("Path", "").trim()

        val streamUrl: String
        val outHeaders = LinkedHashMap<String, String>()
        val playMethod: String
        if (direct && directRel.isNotEmpty()) {
            streamUrl = resolveSameOriginLiveUrl(directRel, sourceId, session, liveStreamId)
            outHeaders["X-Emby-Token"] = token
            playMethod = "DirectStream"
        } else if (!direct && transRel.isNotEmpty()) {
            streamUrl = resolveSameOriginLiveUrl(transRel, sourceId, session, liveStreamId)
            outHeaders["X-Emby-Token"] = token
            playMethod = "Transcode"
        } else if (direct && liveStreamId.isNotEmpty()) {
            val params = LinkedHashMap<String, String>()
            params["Static"] = "true"
            params["MediaSourceId"] = sourceId
            params["LiveStreamId"] = liveStreamId
            if (session.isNotEmpty()) params["PlaySessionId"] = session
            params["DeviceId"] = device
            streamUrl = "$base/Videos/$id/stream?${queryString(params)}"
            outHeaders["X-Emby-Token"] = token
            playMethod = "DirectStream"
        } else if (transRel.isNotEmpty()) {
            streamUrl = resolveSameOriginLiveUrl(transRel, sourceId, session, liveStreamId)
            outHeaders["X-Emby-Token"] = token
            playMethod = "Transcode"
        } else if (direct &&
            (rawPath.startsWith("http://", ignoreCase = true) ||
                rawPath.startsWith("https://", ignoreCase = true))
        ) {
            streamUrl = rawPath
            playMethod = "DirectPlay"
            val reqHeaders = source.optJSONObject("RequiredHttpHeaders")
            if (reqHeaders != null) {
                val keys = reqHeaders.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = reqHeaders.optString(k, "")
                    if (v.isNotEmpty()) outHeaders[k] = v
                }
            }
            if (isSameOriginUrl(rawPath)) {
                outHeaders["X-Emby-Token"] = token
            }
        } else {
            throw IOException("Emby 直播频道没有可用的直连或转码地址")
        }
        val metadata = JSONObject()
            .put("ItemId", id)
            .put("MediaSourceId", sourceId)
            .put("PlaySessionId", session)
            .put("PlayMethod", playMethod)
            .put("CanSeek", false)
        if (liveStreamId.isNotEmpty()) {
            metadata.put("LiveStreamId", liveStreamId)
        }
        return JSONObject()
            .put("parse", 0)
            .put("url", streamUrl)
            .put("header", JSONObject(outHeaders as Map<*, *>))
            .put("embySession", metadata)
    }

    private fun isSameOriginUrl(candidate: String): Boolean {
        return try {
            val server = URI(base)
            val target = URI(candidate)
            server.scheme.equals(target.scheme, ignoreCase = true) &&
                server.authority.equals(target.authority, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    @Throws(Exception::class)
    private fun resolveSameOriginLiveUrl(
        relOrAbs: String,
        sourceId: String,
        session: String,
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
        params.putAll(query(target.rawQuery))
        for (key in ArrayList(params.keys)) {
            if (key.equals("api_key", ignoreCase = true) || key.equals("x-emby-token", ignoreCase = true)) {
                params.remove(key)
            }
        }
        if (sourceId.isNotEmpty() && !params.containsKey("MediaSourceId")) params["MediaSourceId"] = sourceId
        if (session.isNotEmpty() && !params.containsKey("PlaySessionId")) params["PlaySessionId"] = session
        if (liveStreamId.isNotEmpty() && !params.containsKey("LiveStreamId")) params["LiveStreamId"] = liveStreamId
        if (!params.containsKey("DeviceId")) params["DeviceId"] = device
        val cleanPath = URI(target.scheme, target.authority, target.path, null, null).toString()
        return if (params.isEmpty()) cleanPath else "$cleanPath?${queryString(params)}"
    }

    fun track(metadata: JSONObject): Reporter = Reporter(this, metadata)

    /** Coalesces telemetry so slow servers cannot create an unbounded per-player queue. */
    class Reporter internal constructor(
        private val library: EmbyLibrary,
        private val metadata: JSONObject,
    ) : Runnable {
        companion object {
            private val EXECUTOR = ThreadPoolExecutor(
                0,
                1,
                15,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(32),
                ThreadFactory { work ->
                    Thread(work, "emby-checkin").apply { isDaemon = true }
                },
            )
        }

        private var running = false
        private var pending = false
        private var stopped = false
        private var started = false
        private var paused = false
        private var position = 0L
        private var lastUpdate = -10000L
        private val began = System.nanoTime()
        private var event = "TimeUpdate"

        @Synchronized
        fun matches(other: JSONObject?): Boolean {
            return !stopped &&
                other != null &&
                metadata.optString("PlaySessionId") == other.optString("PlaySessionId")
        }

        @Synchronized
        fun update(positionMs: Long, isPaused: Boolean) {
            if (stopped) return
            position = max(0L, positionMs)
            val changed = paused != isPaused
            paused = isPaused
            val now = (System.nanoTime() - began) / 1_000_000L
            if (!changed && now - lastUpdate < 10000L) return
            lastUpdate = now
            event = if (changed) (if (paused) "Pause" else "Unpause") else "TimeUpdate"
            pending = true
            schedule()
        }

        @Synchronized
        fun stop(positionMs: Long) {
            if (stopped) return
            stopped = true
            position = max(0L, positionMs)
            pending = true
            schedule()
        }

        private fun schedule() {
            if (running) return
            running = true
            try {
                EXECUTOR.execute(this)
            } catch (_: RejectedExecutionException) {
                running = false
            }
        }

        override fun run() {
            while (true) {
                var at: Long
                var pause: Boolean
                var stop: Boolean
                var why: String
                synchronized(this) {
                    if (!pending) {
                        running = false
                        return
                    }
                    pending = false
                    at = position
                    pause = paused
                    stop = stopped
                    why = if (started) event else "Start"
                }
                try {
                    library.report(metadata, why, at, pause, stop)
                    synchronized(this) {
                        if (!stop) started = true
                    }
                } catch (_: Exception) {
                }
            }
        }
    }

    @Throws(Exception::class)
    private fun get(path: String): JSONObject = request(base + path, device, token, null)

    @Throws(Exception::class)
    private fun card(i: JSONObject): JSONObject {
        val id = segment(i.getString("Id"))
        val tag = i.optJSONObject("ImageTags")?.optString("Primary") ?: ""
        val out = JSONObject()
            .put("vod_id", id)
            .put("vod_name", i.optString("Name"))
            .put("vod_year", i.optString("ProductionYear"))
            .put("vod_content", i.optString("Overview"))
            .put("vod_pic", "$base/Items/$id/Images/Primary?maxWidth=500&tag=${encode(tag)}#mm-emby=$account")
        val rating = i.optDouble("CommunityRating", 0.0)
        if (rating in 2.0..9.9) {
            out.put("vod_douban_score", String.format(Locale.US, "%.1f", rating))
        }
        return out
    }

    @Throws(Exception::class)
    fun home(): JSONObject {
        val views = get("/Users/$user/Views").getJSONArray("Items")
        val groups = JSONArray()
        for (i in 0 until views.length()) {
            val row = views.getJSONObject(i)
            groups.put(
                JSONObject()
                    .put("type_id", row.getString("Id"))
                    .put("type_name", row.optString("Name")),
            )
        }
        return JSONObject().put("class", groups).put("list", JSONArray())
    }

    @Throws(Exception::class)
    fun list(parent: String?, query: String?, page: Int): JSONObject {
        val start = max(0, page - 1) * PAGE_SIZE
        var path =
            "/Users/$user/Items?Recursive=true&IncludeItemTypes=Movie,Series,Video&Fields=Overview,ProductionYear,CommunityRating&Limit=$PAGE_SIZE&StartIndex=$start"
        if (!parent.isNullOrEmpty()) path += "&ParentId=${segment(parent)}"
        if (!query.isNullOrEmpty()) path += "&SearchTerm=${encode(query)}"
        val response = get(path)
        val rows = response.getJSONArray("Items")
        val cards = JSONArray()
        for (i in 0 until rows.length()) cards.put(card(rows.getJSONObject(i)))
        return JSONObject()
            .put("list", cards)
            .put("page", page)
            .put(
                "pagecount",
                max(
                    page,
                    (response.optInt("TotalRecordCount", start + rows.length()) + PAGE_SIZE - 1) / PAGE_SIZE,
                ),
            )
    }

    @Throws(Exception::class)
    fun detail(id: String?): JSONObject {
        val safeId = id ?: ""
        val item = get("/Users/$user/Items/${segment(safeId)}?Fields=MediaSources,Overview")
        val video = card(item)
        val lines = ArrayList<String>()
        if (item.optString("Type") == "Series") {
            var start = 0
            while (start < 10000) {
                val page = get("/Shows/${segment(safeId)}/Episodes?UserId=$user&Fields=MediaSources&Limit=200&StartIndex=$start")
                val episodes = page.getJSONArray("Items")
                for (i in 0 until episodes.length()) addEpisode(lines, episodes.getJSONObject(i))
                start += episodes.length()
                if (episodes.length() == 0 || start >= page.optInt("TotalRecordCount", start)) break
            }
        } else {
            addEpisode(lines, item)
        }
        val flat = StringBuilder()
        for (e in lines) {
            if (flat.isNotEmpty()) flat.append('#')
            flat.append(e)
        }
        return JSONObject().put(
            "list",
            JSONArray().put(video.put("vod_play_from", "Emby").put("vod_play_url", flat.toString())),
        )
    }

    @Throws(Exception::class)
    private fun addEpisode(episodes: MutableList<String>, item: JSONObject) {
        val id = segment(item.getString("Id"))
        var source = id
        val media = item.optJSONArray("MediaSources")
        if (media != null && media.length() > 0) {
            source = media.getJSONObject(0).optString("Id", id)
        }
        var label = item.optString("Name", "正片").replace('#', '＃').replace('$', '＄')
        if (item.has("ParentIndexNumber") && item.has("IndexNumber")) {
            label = "S${item.getInt("ParentIndexNumber")}E${item.getInt("IndexNumber")} $label"
        }
        episodes.add("$label\$$base/Videos/$id/stream?Static=true&MediaSourceId=${encode(source)}")
    }
}
