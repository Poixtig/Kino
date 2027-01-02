/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.content.Context
import android.util.Base64
import com.poixtig.kino.catpaw.CatPawHost
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** App-owned DRPY rule caller. Remote Spider engines are never replaced by filename. */
internal class DrpyEngine @Throws(Exception::class) constructor(
    context: Context,
    config: Cms.Config?,
    site: Cms.Site,
    fetchedRule: String?,
) : SourceEngine {
    fun interface RuleReader {
        @Throws(Exception::class)
        fun read(address: String, headers: Map<String, String>): String
    }

    private val host: CatPawHost
    private val address: String
    private val description: JSONObject

    @Volatile
    private var active = false

    @Throws(Exception::class)
    constructor(context: Context, config: Cms.Config?, site: Cms.Site) : this(context, config, site, null)

    init {
        if (!eligible(site) && !Cms.looksLikeDrpyRule(fetchedRule)) {
            throw IOException("此来源不是已识别的 DRPY 规则")
        }
        host = CatPawHost(context)
        description =
            manifest(
                config,
                site,
                fetchedRule,
                context.filesDir.canonicalPath,
            ) { url, headers -> readRule(context, url, headers) }
        address = host.installDrpy(description)
    }

    companion object {
        @JvmStatic
        fun eligible(site: Cms.Site?): Boolean {
            if (site == null || site.type != 3) return false
            if ("csp_Drpy".equals(site.api, ignoreCase = true) ||
                "csp_LocalRule.js".equals(site.api, ignoreCase = true)
            ) {
                return true
            }
            val ext = site.ext
            return ext is JSONObject && Cms.looksLikeDrpyRule(ext.optString("_mm_entrySource"))
        }

        @JvmStatic
        @Throws(Exception::class)
        fun readRule(context: Context, address: String, headers: Map<String, String>): String {
            if (Cms.isHttp(address)) return Cms.fetch(address, headers)
            if (address.startsWith("file://")) {
                val file = File(URI(address)).canonicalFile
                val prefix = context.filesDir.canonicalPath + File.separator
                if (!file.isFile || !file.path.startsWith(prefix)) {
                    throw IOException("本地 DRPY 规则必须位于导入包目录内")
                }
                FileInputStream(file).use { input ->
                    return Cms.read(input, Cms.MAX_JSON)
                }
            }
            throw IOException("DRPY 规则需要 HTTP(S) 或已导入的本地文件")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun manifest(config: Cms.Config?, site: Cms.Site, reader: RuleReader): JSONObject =
            manifest(config, site, null, "", reader)

        @JvmStatic
        @Throws(Exception::class)
        fun manifest(
            config: Cms.Config?,
            site: Cms.Site,
            fetchedRule: String?,
            reader: RuleReader,
        ): JSONObject = manifest(config, site, fetchedRule, "", reader)

        @JvmStatic
        @Throws(Exception::class)
        fun manifest(
            config: Cms.Config?,
            site: Cms.Site,
            fetchedRule: String?,
            stateNamespace: String,
            reader: RuleReader,
        ): JSONObject {
            val base = config?.origin.orEmpty()
            val api = site.api.orEmpty()
            var origin = if (Cms.isHttp(api) || api.startsWith("file://")) api else base
            var rule: Any? = fetchedRule ?: site.ext
            if (rule is JSONObject) {
                val descriptor = rule
                if (descriptor.has("_mm_entrySource")) {
                    rule = descriptor.getString("_mm_entrySource")
                } else if (descriptor.has("rule")) {
                    rule = descriptor.get("rule")
                    if (descriptor.has("origin")) {
                        origin = Cms.resolve(base, descriptor.getString("origin"))
                    }
                }
            }
            if (rule is JSONObject) rule = "var rule = $rule;"
            if (rule !is String || rule.trim().isEmpty()) {
                throw IOException("DRPY 来源缺少规则内容或规则地址")
            }
            var code = rule.trim()
            if (!Cms.looksLikeDrpyRule(code)) {
                if (code.startsWith("{")) {
                    code = "var rule = ${JSONObject(code)};"
                } else {
                    val resolved = Cms.resolve(base, code)
                    if (!Cms.isHttp(resolved) && !resolved.startsWith("file://")) {
                        throw IOException("DRPY 扩展没有可读取的规则地址")
                    }
                    origin = resolved
                    code = reader.read(resolved, site.headers)
                }
            }
            if (!Cms.looksLikeDrpyRule(code)) {
                throw IOException("指定内容不是独立 DRPY 规则；不会替换远程 Spider 引擎")
            }
            val hasOrigin = Cms.isHttp(origin) || origin.startsWith("file://")
            // Legacy pasted sources can reuse a generic key without any address. Scope those by
            // content, and always separate the activity's public/private storage namespace.
            // Only the digest enters the shared host; local directory paths are never persisted.
            val identity =
                sourceId(
                    JSONArray()
                        .put(stateNamespace)
                        .put(base)
                        .put(site.key.orEmpty())
                        .put(origin)
                        .put(if (hasOrigin) "" else sourceId(code))
                        .toString(),
                )
            val headers = LinkedHashMap<String, String>(site.headers)
            if (Cms.isHttp(origin)) {
                val url = URL(Cms.normalizeHttp(origin))
                val rawUserInfo = url.userInfo
                if (rawUserInfo != null) {
                    val hasAuthorization =
                        headers.keys.any { it.equals("Authorization", ignoreCase = true) }
                    if (!hasAuthorization) {
                        val userInfo = URLDecoder.decode(rawUserInfo.replace("+", "%2B"), "UTF-8")
                        headers["Authorization"] =
                            "Basic " +
                            Base64.encodeToString(
                                userInfo.toByteArray(StandardCharsets.UTF_8),
                                Base64.NO_WRAP,
                            )
                    }
                }
                // The helper sees only a credential-free origin; auth is scoped by its HTTP bridge.
                origin = URL(url.protocol, url.host, url.port, url.file).toString()
            } else {
                origin = "pkg://$identity/main.js"
            }
            return JSONObject()
                .put("kind", "drpy")
                .put("version", 1)
                .put("runtime", CatPawHost.DRPY_RUNTIME)
                .put("sourceId", identity)
                .put("origin", origin)
                .put("rule", code)
                .put("headers", JSONObject(headers))
                .put("requestTimeoutMs", 10000)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun sourceId(key: String): String {
            val digest = StringBuilder(64)
            for (b in MessageDigest.getInstance("SHA-256").digest(key.toByteArray(StandardCharsets.UTF_8))) {
                digest.append(String.format(Locale.US, "%02x", b.toInt() and 255))
            }
            return digest.toString()
        }

        @JvmStatic
        @Throws(Exception::class)
        fun playback(raw: String, manifest: JSONObject): String {
            val result = JSONObject(raw)
            val defaults = LinkedHashMap<String, String>()
            val inherited = manifest.getJSONObject("headers")
            val inheritedKeys = inherited.keys()
            while (inheritedKeys.hasNext()) {
                val key = inheritedKeys.next()
                defaults[key] = inherited.getString(key)
            }
            // Mixed-origin quality arrays receive no implicit credentials. Each variant can still
            // provide explicit playback headers through the existing result contract.
            val target = if (result.opt("url") is String) result.optString("url") else ""
            val headers = Cms.inheritedHeaders(manifest.getString("origin"), target, defaults)
            var explicit: Any? = result.opt("header")
            if (explicit is String && explicit.isNotEmpty()) {
                explicit = JSONObject(explicit)
            }
            if (explicit is JSONObject) {
                val overrides = LinkedHashMap<String, String>()
                val keys = explicit.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (explicit.opt(key) is String) overrides[key] = explicit.getString(key)
                }
                Cms.mergeHeaders(headers, overrides)
            }
            result.put("header", JSONObject(headers))
            return result.toString()
        }
    }

    @Throws(Exception::class)
    private fun call(method: String, vararg args: Any?): String {
        active = true
        return host.post(
            address,
            JSONObject()
                .put("version", 1)
                .put("method", method)
                .put("args", JSONArray(args.asList())),
            object : CatPawHost.ConnectionObserver {
                @Throws(IOException::class)
                override fun opened(connection: HttpURLConnection) {
                    RequestScope.attach(connection)
                }

                override fun closed(connection: HttpURLConnection) {
                    RequestScope.detach(connection)
                }
            },
        )
    }

    @Throws(Exception::class)
    override fun home(): String = call("home", true)

    @Throws(Exception::class)
    override fun homeVideos(): String = call("homeVod")

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String = category(id, page, emptyMap())

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String =
        call("category", id ?: "", page, true, JSONObject(filters ?: emptyMap<String, String>()))

    @Throws(Exception::class)
    override fun detail(id: String?): String = call("detail", id ?: "")

    @Throws(Exception::class)
    override fun search(word: String?, page: Int): String = call("search", word ?: "", false, page)

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        playback(call("play", flag ?: "", id ?: "", JSONArray()), description)

    @Throws(Exception::class)
    override fun action(action: String?): String = call("action", action ?: "")

    override fun requiresExternalRuntime(): Boolean = true

    override fun close() {
        if (!active) return
        active = false
        try {
            host.release(address)
        } catch (_: Exception) {
        }
    }
}
