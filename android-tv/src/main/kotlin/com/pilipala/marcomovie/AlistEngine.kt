/* SPDX-License-Identifier: GPL-3.0-only */
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/**
 * Native AList v3 media library [SourceEngine].
 *
 * Supports public/guest mounts, username+password JWT auth (with automatic 401 refresh), static
 * token auth, folder passwords, recursive folder browsing via Marco Movie's `folder` route,
 * natural-sorted multi-episode folder grouping, automatic sibling subtitle discovery, direct stream
 * resolution, and AList search.
 */
internal class AlistEngine : SourceEngine {

    class MountConfig(
        id: String?,
        name: String?,
        baseUrl: String?,
        rootPath: String?,
        username: String?,
        password: String?,
        token: String?,
        folderPassword: String?
    ) {
        @JvmField val baseUrl: String = normalizeBaseUrl(baseUrl)
        @JvmField val rootPath: String = normalizePath(rootPath)
        @JvmField val id: String =
            if (!id.isNullOrBlank()) id.trim() else generateMountId(this.baseUrl, this.rootPath)
        @JvmField val name: String = run {
            val cleanName = name?.trim() ?: ""
            if (cleanName.isNotEmpty()) {
                cleanName
            } else if ("/" == this.rootPath) {
                defaultNameForUrl(this.baseUrl)
            } else {
                fileName(this.rootPath)
            }
        }
        @JvmField val username: String = username?.trim() ?: ""
        @JvmField val password: String = password ?: ""
        @JvmField val token: String = token?.trim() ?: ""
        @JvmField val folderPassword: String = folderPassword ?: ""

        fun apiUri(): String = PREFIX + id

        fun siteKey(): String = "alist_$id"

        @Throws(Exception::class)
        fun toJson(): JSONObject =
            JSONObject()
                .put("id", id)
                .put("name", name)
                .put("baseUrl", baseUrl)
                .put("rootPath", rootPath)
                .put("username", username)
                .put("password", password)
                .put("token", token)
                .put("folderPassword", folderPassword)

        companion object {
            @JvmStatic
            fun fromJson(o: JSONObject?): MountConfig? {
                if (o == null) return null
                val url = Cms.optSafeString(o, "baseUrl")
                if (url.trim().isEmpty()) return null
                return MountConfig(
                    Cms.optSafeString(o, "id"),
                    Cms.optSafeString(o, "name"),
                    url,
                    Cms.optSafeString(o, "rootPath", "/"),
                    Cms.optSafeString(o, "username"),
                    Cms.optSafeString(o, "password"),
                    Cms.optSafeString(o, "token"),
                    Cms.optSafeString(o, "folderPassword")
                )
            }
        }
    }

    class FsItem(
        name: String?,
        path: String?,
        @JvmField val isDir: Boolean,
        size: Long,
        thumb: String?,
        sign: String?,
        rawUrl: String?
    ) {
        @JvmField val name: String = name ?: ""
        @JvmField val path: String = normalizePath(path)
        @JvmField val size: Long = max(0L, size)
        @JvmField val thumb: String = thumb?.trim() ?: ""
        @JvmField val sign: String = sign?.trim() ?: ""
        @JvmField val rawUrl: String = rawUrl?.trim() ?: ""
    }

    class ListResult(items: List<FsItem>?, total: Int) {
        @JvmField val items: List<FsItem> = items ?: emptyList()
        @JvmField val total: Int = max(this.items.size, total)
    }

    class Client(@JvmField val config: MountConfig) {
        @Volatile
        private var activeToken: String = config.token

        // Bounded LRU directory cache to avoid unbounded heap growth on 32-bit TV devices.
        private val dirCache: MutableMap<String, List<FsItem>> =
            Collections.synchronizedMap(
                object : LinkedHashMap<String, List<FsItem>>(32, 0.75f, true) {
                    override fun removeEldestEntry(
                        eldest: MutableMap.MutableEntry<String, List<FsItem>>
                    ): Boolean = size > MAX_DIR_CACHE_ENTRIES
                }
            )

        @Synchronized
        @Throws(IOException::class)
        private fun ensureToken(forceRefresh: Boolean): String {
            if (!forceRefresh && activeToken.isNotEmpty()) {
                return activeToken
            }
            if (config.token.isNotEmpty()) {
                activeToken = config.token
                return activeToken
            }
            if (config.username.isEmpty()) {
                return ""
            }
            try {
                val body =
                    JSONObject()
                        .put("username", config.username)
                        .put("password", config.password)
                val resp = rawPost("/api/auth/login", body, "")
                val code = resp.optInt("code", -1)
                if (code != 200) {
                    val msg = Cms.optSafeString(resp, "message", "登录失败")
                    throw IOException("AList 登录失败：$msg")
                }
                val data = resp.optJSONObject("data")
                val tok = if (data != null) Cms.optSafeString(data, "token") else ""
                if (tok.isEmpty()) {
                    throw IOException("AList 未返回有效登录凭据")
                }
                activeToken = tok
                return tok
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("AList 认证失败：${e.message}", e)
            }
        }

        @Throws(IOException::class)
        private fun rawPost(apiPath: String, payload: JSONObject, authToken: String?): JSONObject {
            val target = config.baseUrl + apiPath
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(target).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    instanceFollowRedirects = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", Cms.USER_AGENT)
                    if (!authToken.isNullOrEmpty()) {
                        setRequestProperty("Authorization", authToken)
                    }
                }
                val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { os -> os.write(bytes) }
                val status = conn.responseCode
                val input = if (status >= 400) conn.errorStream else conn.inputStream
                val text = readBoundedUtf8(input)
                if (text.isEmpty()) {
                    throw IOException("AList 服务返回空响应（HTTP $status）")
                }
                return JSONObject(text)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("AList 响应解析失败：${e.message}", e)
            } finally {
                conn?.disconnect()
            }
        }

        @Throws(IOException::class)
        private fun postApi(apiPath: String, payload: JSONObject): JSONObject {
            var tok = ensureToken(false)
            var resp = rawPost(apiPath, payload, tok)
            var code = resp.optInt("code", -1)
            if (code == 401 && config.username.isNotEmpty() && config.token.isEmpty()) {
                activeToken = ""
                tok = ensureToken(true)
                resp = rawPost(apiPath, payload, tok)
                code = resp.optInt("code", -1)
            }
            if (code != 200) {
                val msg = Cms.optSafeString(resp, "message", "错误码 $code")
                throw IOException("AList 接口异常：$msg")
            }
            return resp
        }

        @Throws(IOException::class)
        fun listDirectory(path: String?, page: Int, perPage: Int): ListResult {
            val norm = normalizePath(path)
            try {
                val payload =
                    JSONObject()
                        .put("path", norm)
                        .put("password", config.folderPassword)
                        .put("page", max(1, page))
                        .put("per_page", max(1, perPage))
                        .put("refresh", false)
                val resp = postApi("/api/fs/list", payload)
                val data = resp.optJSONObject("data")
                val items = ArrayList<FsItem>()
                var total = 0
                if (data != null) {
                    total = data.optInt("total", 0)
                    val content = data.optJSONArray("content")
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val o = content.optJSONObject(i) ?: continue
                            val isDir = o.optBoolean("is_dir", false)
                            val name = listingName(o, norm, isDir)
                            if (name.isEmpty()) continue
                            items.add(
                                FsItem(
                                    name,
                                    joinPath(norm, name),
                                    isDir,
                                    o.optLong("size", 0L),
                                    Cms.optSafeString(o, "thumb"),
                                    Cms.optSafeString(o, "sign"),
                                    Cms.optSafeString(o, "raw_url")
                                )
                            )
                        }
                    }
                }
                if (page == 1 && items.isNotEmpty()) {
                    dirCache[norm] = items
                }
                return ListResult(items, total)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("读取 AList 目录失败：${e.message}", e)
            }
        }

        @Throws(IOException::class)
        fun getFile(path: String?): FsItem {
            val norm = normalizePath(path)
            try {
                val payload =
                    JSONObject()
                        .put("path", norm)
                        .put("password", config.folderPassword)
                val resp = postApi("/api/fs/get", payload)
                val data = resp.optJSONObject("data") ?: throw IOException("AList 未返回文件详情")
                val name = Cms.optSafeString(data, "name", fileName(norm))
                return FsItem(
                    name,
                    norm,
                    data.optBoolean("is_dir", false),
                    data.optLong("size", 0L),
                    Cms.optSafeString(data, "thumb"),
                    Cms.optSafeString(data, "sign"),
                    Cms.optSafeString(data, "raw_url")
                )
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("获取 AList 文件地址失败：${e.message}", e)
            }
        }

        @Throws(IOException::class)
        fun searchFiles(keywords: String?, page: Int, perPage: Int): ListResult {
            val q = keywords?.trim() ?: ""
            if (q.isEmpty()) return ListResult(emptyList(), 0)
            try {
                val resp =
                    try {
                        postSearch(q, 2, page, perPage)
                    } catch (_: IOException) {
                        postSearch(q, 0, page, perPage)
                    }
                val data = resp.optJSONObject("data")
                val items = ArrayList<FsItem>()
                var total = 0
                if (data != null) {
                    total = data.optInt("total", 0)
                    val content = data.optJSONArray("content")
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val o = content.optJSONObject(i) ?: continue
                            val parent = Cms.optSafeString(o, "parent", config.rootPath)
                            val isDir = o.optBoolean("is_dir", false)
                            val name = listingName(o, parent, isDir)
                            if (name.isEmpty()) continue
                            if (!isDir && !isVideoFile(name)) continue
                            items.add(
                                FsItem(
                                    name,
                                    joinPath(parent, name),
                                    isDir,
                                    o.optLong("size", 0L),
                                    Cms.optSafeString(o, "thumb"),
                                    Cms.optSafeString(o, "sign"),
                                    Cms.optSafeString(o, "raw_url")
                                )
                            )
                        }
                    }
                }
                return ListResult(items, total)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("AList 搜索失败：${e.message}", e)
            }
        }

        @Throws(Exception::class)
        private fun postSearch(keywords: String, scope: Int, page: Int, perPage: Int): JSONObject {
            val payload =
                JSONObject()
                    .put("parent", config.rootPath)
                    .put("keywords", keywords)
                    .put("scope", scope)
                    .put("page", max(1, page))
                    .put("password", config.folderPassword)
                    .put("per_page", max(1, perPage))
            return postApi("/api/fs/search", payload)
        }

        @Throws(IOException::class)
        fun testConnection(): Int = listDirectory(config.rootPath, 1, 20).total

        fun cachedSiblings(dirPath: String?): List<FsItem>? = dirCache[normalizePath(dirPath)]

        fun resolvePlayableUrl(item: FsItem?): String {
            if (item == null) return ""
            if (item.rawUrl.isNotEmpty() && Cms.isHttp(item.rawUrl)) {
                return item.rawUrl
            }
            return buildDirectDownloadUrl(config.baseUrl, item.path, item.sign)
        }

        fun findFolderCover(items: List<FsItem>?): String {
            if (items == null) return ""
            for (item in items) {
                if (!item.isDir && isCoverImage(item.name)) {
                    return resolvePlayableUrl(item)
                }
            }
            return ""
        }

        companion object {
            @Throws(IOException::class)
            private fun readBoundedUtf8(input: InputStream?): String {
                if (input == null) return ""
                input.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n == -1) break
                        total += n
                        if (total > MAX_RESPONSE_BYTES) {
                            throw IOException("AList 响应体超过上限")
                        }
                        out.write(buf, 0, n)
                    }
                    return String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            }
        }
    }

    private val client: Client

    @Throws(Exception::class)
    constructor(activity: MainActivity, site: Cms.Site?) {
        val cfg =
            AlistAccounts.find(activity, site?.api ?: "")
                ?: throw IOException("未找到对应的 AList 挂载配置，请在「片源与直播 → 挂载 AList」重新添加")
        this.client = Client(cfg)
    }

    constructor(config: MountConfig) {
        this.client = Client(config)
    }

    @Throws(Exception::class)
    override fun home(): String {
        val res = client.listDirectory(client.config.rootPath, 1, 100)
        val classes = JSONArray()
        val rootPath = client.config.rootPath
        classes.put(
            JSONObject()
                .put("type_id", rootPath)
                .put("type_name", if ("/" == rootPath) "根目录" else fileName(rootPath))
        )
        val dirs = ArrayList<FsItem>()
        for (item in res.items) {
            if (item.isDir) dirs.add(item)
        }
        dirs.sortWith { a, b -> naturalCompare(a.name, b.name) }
        for (dir in dirs) {
            classes.put(JSONObject().put("type_id", dir.path).put("type_name", dir.name))
        }
        return JSONObject()
            .put("class", classes)
            .put("list", toVodArray(res.items, client.findFolderCover(res.items)))
            .toString()
    }

    @Throws(Exception::class)
    override fun homeVideos(): String = category(client.config.rootPath, 1)

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String {
        val targetPath =
            if (id.isNullOrBlank()) client.config.rootPath else normalizePath(id)
        val perPage = 60
        val safePage = max(1, page)
        val res = client.listDirectory(targetPath, safePage, perPage)
        val cover = client.findFolderCover(res.items)
        val pageCount = max(1, (res.total + perPage - 1) / perPage)
        return JSONObject()
            .put("page", safePage)
            .put("pagecount", pageCount)
            .put("limit", perPage)
            .put("total", res.total)
            .put("list", toVodArray(res.items, cover))
            .toString()
    }

    @Throws(Exception::class)
    override fun search(term: String?, page: Int): String {
        val perPage = 30
        val safePage = max(1, page)
        val res = client.searchFiles(term, safePage, perPage)
        val pageCount = max(1, (res.total + perPage - 1) / perPage)
        return JSONObject()
            .put("page", safePage)
            .put("pagecount", pageCount)
            .put("limit", perPage)
            .put("total", res.total)
            .put("list", toVodArray(res.items, ""))
            .toString()
    }

    @Throws(Exception::class)
    override fun detail(id: String?): String {
        val filePath = normalizePath(id)
        val parent = parentPath(filePath)
        val siblings: List<FsItem>? =
            try {
                client.listDirectory(parent, 1, 200).items
            } catch (_: Exception) {
                null
            }
        val videos = ArrayList<FsItem>()
        var cover = ""
        if (siblings != null) {
            cover = client.findFolderCover(siblings)
            for (item in siblings) {
                if (!item.isDir && isVideoFile(item.name)) {
                    videos.add(item)
                }
            }
            videos.sortWith { a, b -> naturalCompare(a.name, b.name) }
        }

        var target = videos.firstOrNull { filePath == it.path }
        if (target == null) {
            target = client.getFile(filePath)
            if (!target.isDir) {
                videos.add(0, target)
            }
        }

        val playUrl = StringBuilder()
        for (i in videos.indices) {
            val ep = videos[i]
            if (i > 0) playUrl.append('#')
            var epLabel = stripExtension(ep.name).replace("$", " ").replace("#", " ").trim()
            if (epLabel.isEmpty()) epLabel = "第${i + 1}集"
            playUrl.append(epLabel).append('$').append(ep.path)
        }

        val vodName: String
        val remarks: String
        if (videos.size > 1 && "/" != parent) {
            vodName = fileName(parent)
            remarks = "共 ${videos.size} 集 · AList"
        } else {
            vodName = stripExtension(target.name)
            val sz = formatFileSize(target.size)
            remarks = if (sz.isEmpty()) "AList 直连" else "$sz · AList"
        }
        val pic = if (target.thumb.isNotEmpty()) target.thumb else cover
        val vod =
            JSONObject()
                .put("vod_id", filePath)
                .put("vod_name", vodName)
                .put("vod_pic", pic)
                .put("vod_remarks", remarks)
                .put("vod_content", "AList 路径：$filePath")
                .put("vod_play_from", "AList 直连")
                .put("vod_play_url", playUrl.toString())
        return JSONObject().put("list", JSONArray().put(vod)).toString()
    }

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String {
        val filePath = normalizePath(id)
        val item = client.getFile(filePath)
        val directUrl = client.resolvePlayableUrl(item)
        if (directUrl.isEmpty()) {
            throw IOException("AList 未返回可播放直链")
        }
        val headers = JSONObject().put("User-Agent", Cms.USER_AGENT)
        val out =
            JSONObject()
                .put("parse", 0)
                .put("url", directUrl)
                .put("fileName", item.name)
                .put("header", headers)

        // Attach matching sibling external subtitles (.srt / .ass / .vtt) automatically
        val parent = parentPath(filePath)
        var siblings = client.cachedSiblings(parent)
        if (siblings == null) {
            siblings =
                try {
                    client.listDirectory(parent, 1, 200).items
                } catch (_: Exception) {
                    null
                }
        }
        val subs = matchSiblingSubtitles(item.name, siblings)
        if (subs.isNotEmpty()) {
            val subArr = JSONArray()
            val limit = min(4, subs.size)
            for (i in 0 until limit) {
                val sub = subs[i]
                val subUrl = client.resolvePlayableUrl(sub)
                if (subUrl.isEmpty()) continue
                val langBucket = SubtitlePreferenceStore.detectLangBucket(sub.name)
                val lang = if (langBucket.startsWith("zh")) "zh" else "und"
                subArr.put(
                    JSONObject()
                        .put("name", "外挂 · ${sub.name}")
                        .put("url", subUrl)
                        .put("language", lang)
                )
            }
            if (subArr.length() > 0) {
                out.put("subtitles", subArr)
            }
        }
        return out.toString()
    }

    @Throws(Exception::class)
    private fun toVodArray(items: List<FsItem>, folderCover: String): JSONArray {
        val dirs = ArrayList<FsItem>()
        val videos = ArrayList<FsItem>()
        for (item in items) {
            if (item.isDir) dirs.add(item)
            else if (isVideoFile(item.name)) videos.add(item)
        }
        dirs.sortWith { a, b -> naturalCompare(a.name, b.name) }
        videos.sortWith { a, b -> naturalCompare(a.name, b.name) }

        val arr = JSONArray()
        for (dir in dirs) {
            arr.put(
                JSONObject()
                    .put("vod_id", dir.path)
                    .put("vod_name", dir.name)
                    .put("vod_pic", dir.thumb)
                    .put("vod_tag", "folder")
            )
        }
        for (vid in videos) {
            val sz = formatFileSize(vid.size)
            arr.put(
                JSONObject()
                    .put("vod_id", vid.path)
                    .put("vod_name", stripExtension(vid.name))
                    .put("vod_pic", if (vid.thumb.isNotEmpty()) vid.thumb else folderCover)
                    .put("vod_remarks", if (sz.isEmpty()) "视频" else sz)
            )
        }
        return arr
    }

    override fun requiresExternalRuntime(): Boolean = false

    companion object {
        const val PREFIX = "alist://mount/"
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val MAX_DIR_CACHE_ENTRIES = 64

        @JvmStatic
        fun parseMountId(api: String?): String =
            KinoAlistPathAndMediaSupport.parseMountId(api, PREFIX)

        @JvmStatic
        fun generateMountId(baseUrl: String?, rootPath: String?): String =
            KinoAlistPathAndMediaSupport.generateMountId(baseUrl, rootPath)

        @JvmStatic
        fun normalizeBaseUrl(raw: String?): String =
            KinoAlistPathAndMediaSupport.normalizeBaseUrl(raw)

        @JvmStatic
        fun defaultNameForUrl(baseUrl: String?): String =
            KinoAlistPathAndMediaSupport.defaultNameForUrl(baseUrl)

        @JvmStatic
        fun normalizePath(raw: String?): String =
            KinoAlistPathAndMediaSupport.normalizePath(raw)

        @JvmStatic
        fun joinPath(parent: String?, child: String?): String =
            KinoAlistPathAndMediaSupport.joinPath(parent, child)

        @JvmStatic
        fun parentPath(path: String?): String =
            KinoAlistPathAndMediaSupport.parentPath(path)

        @JvmStatic
        fun fileName(path: String?): String =
            KinoAlistPathAndMediaSupport.fileName(path)

        private fun listingName(item: JSONObject, parent: String, directory: Boolean): String {
            val name = Cms.optSafeString(item, "name")
            if (directory && (name.trim().isEmpty() || "文件夹" == name)) {
                val path = normalizePath(Cms.optSafeString(item, "path"))
                if ("/" != path && parentPath(path) == normalizePath(parent)) {
                    return fileName(path)
                }
            }
            return name
        }

        @JvmStatic
        fun stripExtension(name: String?): String =
            KinoAlistPathAndMediaSupport.stripExtension(name)

        @JvmStatic
        fun isVideoFile(name: String?): Boolean =
            KinoAlistPathAndMediaSupport.isVideoFile(name)

        @JvmStatic
        fun isSubtitleFile(name: String?): Boolean =
            KinoAlistPathAndMediaSupport.isSubtitleFile(name)

        @JvmStatic
        fun isCoverImage(name: String?): Boolean =
            KinoAlistPathAndMediaSupport.isCoverImage(name)

        @JvmStatic
        fun encodePathSegments(path: String?): String =
            KinoAlistPathAndMediaSupport.encodePathSegments(path)

        @JvmStatic
        fun buildDirectDownloadUrl(baseUrl: String?, path: String?, sign: String?): String =
            KinoAlistPathAndMediaSupport.buildDirectDownloadUrl(baseUrl, path, sign)

        @JvmStatic
        fun formatFileSize(bytes: Long): String =
            KinoAlistPathAndMediaSupport.formatFileSize(bytes)

        /** Natural numeric-aware comparator so S01E2 sorts before S01E10. */
        @JvmStatic
        fun naturalCompare(a: String?, b: String?): Int =
            KinoAlistPathAndMediaSupport.naturalCompare(a, b)

        @JvmStatic
        fun matchSiblingSubtitles(videoName: String?, siblings: List<FsItem>?): MutableList<FsItem> {
            val matched = ArrayList<FsItem>()
            if (videoName == null || siblings == null || siblings.isEmpty()) return matched
            val stem = stripExtension(videoName).lowercase(Locale.ROOT)
            val videoEp = HistoryResumeMatcher.extractEpisodeNumber(videoName)
            var videoCount = 0
            val allSubs = ArrayList<FsItem>()
            for (item in siblings) {
                if (item.isDir) continue
                if (isVideoFile(item.name)) videoCount++
                else if (isSubtitleFile(item.name)) allSubs.add(item)
            }
            if (allSubs.isEmpty()) return matched
            for (sub in allSubs) {
                val subStem = stripExtension(sub.name).lowercase(Locale.ROOT)
                val stemMatch =
                    stem.isNotEmpty() && (subStem == stem || subStem.startsWith("$stem."))
                val epMatch =
                    videoEp > 0 && HistoryResumeMatcher.extractEpisodeNumber(sub.name) == videoEp
                val singleMovieSub = videoCount <= 1
                if (stemMatch || epMatch || singleMovieSub) {
                    matched.add(sub)
                }
            }
            matched.sortWith { x, y ->
                val sx = subtitleSortWeight(x.name)
                val sy = subtitleSortWeight(y.name)
                if (sx != sy) sy.compareTo(sx) else naturalCompare(x.name, y.name)
            }
            return matched
        }

        private fun subtitleSortWeight(name: String?): Int =
            KinoAlistPathAndMediaSupport.subtitleSortWeight(name)
    }
}
