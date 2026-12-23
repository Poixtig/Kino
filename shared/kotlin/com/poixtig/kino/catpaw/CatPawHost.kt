// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.catpaw

import android.content.Context
import com.poixtig.kino.emby.CheckedScript
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/** On-device CatPaw transport. Persist logical URLs, never the local capability or port. */
class CatPawHost(context: Context) {
    class UnsupportedGuardArtifactException internal constructor() :
        IOException("此插件版本尚未提供本机移植适配")

    class DrpySourceException(
        @JvmField val code: String?,
        message: String?,
    ) : IOException(message)

    private class BootstrapBusyException : IOException("插件解析繁忙（bootstrap_busy）")

    interface ConnectionObserver {
        @Throws(IOException::class)
        fun opened(connection: HttpURLConnection)
        fun closed(connection: HttpURLConnection)
    }

    companion object {
        const val DRPY_RUNTIME: String = "drpy2-ca23ffdb-1"

        private val SHA256_HEX_REGEX = Regex("[a-f0-9]{64}")
        private val DRPY_ASSET_NAME_REGEX = Regex("drpy[-A-Za-z0-9._]+")
        private val HTTP_HEADER_KEY_REGEX = Regex("[!#\$%&'*+.^_`|~0-9A-Za-z-]+")
        private val FORBIDDEN_HEADER_KEY_REGEX =
            Regex("^(?:host|content-length|connection|transfer-encoding)$", RegexOption.IGNORE_CASE)

        private val NO_EXT_GUARD_ADAPTERS = setOf(
            "dm84-v1", "auete-v1", "bttwoo-v1", "appgz-v1", "fy-v1",
        )

        private val REQUIRED_EXT_GUARD_ADAPTERS = setOf("t4-v1", "apptt-v1")

        private val OPTIONAL_EXT_GUARD_ADAPTERS = setOf(
            "jpys-v1", "jpj-v1", "nmyswv-v1", "hmys-v1", "app99-v1", "appsx-v1",
            "newcz-v1", "libvio-v1", "ygp-v1", "kanqiu-v1", "doubao-v1", "livegz-v1",
            "alllive-v1", "tingshu275-v1", "yueting-v1", "seedhub-v1", "szps-v1",
            "ypanso-v1", "bpanso-v1", "kkss-v1", "uuss-v1", "jumitv-v1", "wexappv7-v1",
            "wexguazi-v1", "wexduboku-v1", "wexwencai-v1", "wexfengye-v1", "wexjianpian-v1",
            "wexjuxiafan-v1", "wexrebo-v1", "wexbobo-v1", "wexikanbot-v1", "wexyiys-v1",
            "wexhanxiaoquan-v1", "wexduoduo-v1", "wexhuban-v1", "wexkuaiying-v1",
            "wexlabi-v1", "wexmuou-v1", "wexshandian-v1", "wexxiaopan-v1", "wexzhizhen-v1",
            "wexwogg-v1", "wexhuajuan-v1", "wexjutou-v1", "wexzhinan-v1", "wexwoniu-v1",
            "wexpianku-v1", "wexqiwei-v1", "wexyidong-v1", "wexaipanso-v1", "wexhaiyin-v1",
            "wexquanpan-v1", "wexkaka-v1", "wexmodu-v1", "wexhaokan-v1", "wexqimiao-v1",
            "wexkuwoa-v1", "wexqingting-v1", "wexsportguazi-v1", "wexkafei-v1",
            "wexkanqiutong-v1", "wexkanqiu-v1", "wexwwe-v1",
        )

        private var endpoint: String? = null

        @JvmStatic
        fun isBundle(code: String?): Boolean = CheckedScript.isBundle(code)

        private fun drpyErrorMessage(code: String?): String? = when (code) {
            "drpy_verification_required" -> "此片源需要完成网站验证码，暂时无法加载"
            "drpy_action_invalid" -> "验证码已失效或格式不正确，请刷新后重试"
            "drpy_verification_unavailable" -> "暂时无法获取验证码图片，请稍后重试"
            "drpy_unsupported_filter" -> "此片源不支持当前筛选条件"
            "drpy_invalid_id" -> "此片源的影片标识无效，请重新打开影片"
            "drpy_local_proxy_not_supported" -> "此片源需要的本地代理暂不支持"
            "drpy_media_protocol" -> "此片源返回的播放地址协议暂不支持"
            "drpy_media_unresolved" -> "此片源暂未解析出可播放地址"
            "drpy_source_origin" -> "此片源返回了不支持的跨站目录"
            "drpy_source_unavailable" -> "此片源暂时无法访问"
            "drpy_source_response" -> "此片源返回了无法识别的数据"
            "drpy_crypto_invalid" -> "此片源的加密响应暂不兼容"
            "drpy_authentication_required" -> "此片源的访问认证尚未通过"
            "drpy_filter_not_supported" -> "此片源不支持当前筛选条件"
            "drpy_local_module_missing" -> "本地规则包缺少依赖文件，请导入完整的规则包"
            "drpy_http_timeout" -> "连接片源服务器超时，请稍后重试或切换其他片源"
            "drpy_http_connection_failed" -> "无法连接片源服务器，该站点可能暂时离线或受当前网络限制"
            "drpy_http_response_failed" -> "读取片源服务器响应失败，请稍后重试"
            "drpy_http_response_too_large" -> "片源返回的数据超过大小上限"
            "drpy_http_encoding" -> "片源响应编码异常，暂时无法解析"
            "drpy_http_headers" -> "片源请求头格式不受支持"
            "drpy_http_method" -> "片源请求方式不受支持"
            "drpy_http_body_too_large" -> "片源请求体超过大小上限"
            "drpy_http_protocol" -> "片源请求地址协议不受支持"
            "drpy_redirect_credentials" -> "片源重定向包含不安全的认证信息"
            "drpy_http_redirect_limit" -> "片源服务器重定向次数过多"
            "drpy_http_redirect" -> "片源服务器返回了无效的重定向地址"
            "drpy_http_request" -> "片源网络请求参数无效"
            "drpy_http_response" -> "片源服务器返回了异常响应"
            "drpy_execution_timeout" -> "片源脚本加载超时，请重试或切换其他片源"
            "drpy_source_failed" -> "片源线路暂时无法返回有效数据，请稍后重试或切换其他片源"
            "drpy_host_error" -> "片源本地运行环境处理失败，请重试"
            "drpy_storage_key" -> "片源本地缓存键无效"
            "drpy_storage_action" -> "片源本地缓存操作不受支持"
            "drpy_storage_limit" -> "片源本地缓存超出容量限制"
            "drpy_random_size" -> "片源随机参数长度无效"
            "drpy_rule_missing" -> "片源规则尚未初始化完成，请重试"
            "drpy_async_result" -> "片源异步响应格式异常"
            "drpy_result" -> "片源返回结果超过大小上限或格式无效"
            "drpy_proxy_result" -> "片源代理响应格式不受支持"
            else -> null
        }

        @Throws(InterruptedIOException::class)
        private fun checkBootstrapInterrupted() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("插件解析已取消")
        }

        @Throws(IOException::class)
        private fun bytes(input: InputStream, maximum: Int): ByteArray {
            input.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var count: Int
                while (stream.read(buffer).also { count = it } != -1) {
                    if (output.size() + count > maximum) throw IOException("CatPaw 响应过大")
                    output.write(buffer, 0, count)
                }
                return output.toByteArray()
            }
        }

        @Throws(IOException::class)
        private fun write(file: File, content: ByteArray) {
            FileOutputStream(file).use { stream ->
                stream.write(content)
                stream.fd.sync()
            }
        }

        @Throws(Exception::class)
        private fun hash(content: ByteArray): String {
            val digest = StringBuilder()
            for (b in MessageDigest.getInstance("SHA-256").digest(content)) {
                digest.append(String.format(Locale.US, "%02x", b.toInt() and 255))
            }
            return digest.toString()
        }
    }

    private val context: Context = context.applicationContext
    private val root: File = File(this.context.filesDir, "catpaw")

    @Throws(Exception::class)
    private fun stageDrpyAssets() {
        val manifest = JSONObject(
            String(bytes(context.assets.open("catpaw/drpy-assets.json"), 65536), charset("UTF-8")),
        )
        if (manifest.optInt("version") != 1 || DRPY_RUNTIME != manifest.optString("runtime")) {
            throw IOException("DRPY 运行资源版本不匹配")
        }
        val files = manifest.getJSONArray("files")
        if (files.length() < 5 || files.length() > 32) throw IOException("DRPY 运行资源清单无效")
        val verified = LinkedHashMap<String, ByteArray>()
        var total = 0
        for (i in 0 until files.length()) {
            val entry = files.getJSONObject(i)
            val name = entry.getString("name")
            val size = entry.optLong("bytes", -1)
            if (!DRPY_ASSET_NAME_REGEX.matches(name) ||
                name == "drpy-assets.json" ||
                verified.containsKey(name) ||
                size <= 0 ||
                size > 4 * 1024 * 1024
            ) {
                throw IOException("DRPY 运行资源路径或大小无效")
            }
            val data = bytes(context.assets.open("catpaw/$name"), 4 * 1024 * 1024)
            if (data.size.toLong() != size || hash(data) != entry.optString("sha256")) {
                throw IOException("DRPY 运行资源校验失败")
            }
            total += data.size
            if (total > 16 * 1024 * 1024) throw IOException("DRPY 运行资源超过大小限制")
            verified[name] = data
        }
        for (required in arrayOf(
            "drpy-worker.cjs",
            "drpy-http.cjs",
            "drpy-schema.cjs",
            "drpy-core.js",
            "drpy-dependencies.js",
        )) {
            if (!verified.containsKey(required)) throw IOException("DRPY 运行资源不完整")
        }
        for ((name, data) in verified) {
            write(File(root, name), data)
        }
    }

    @Throws(Exception::class)
    private fun start(): String {
        synchronized(CatPawHost::class.java) {
            endpoint?.let { return it }
            if (!root.isDirectory && !root.mkdirs()) throw IOException("无法创建 CatPaw 本机目录")
            for (name in arrayOf("host.cjs", "fetch.cjs")) {
                write(File(root, name), bytes(context.assets.open("catpaw/$name"), 1024 * 1024))
            }
            stageDrpyAssets()
            val ready = File(root, "ready.json")
            NodeRuntime.start(
                context,
                File(root, "host.cjs").absolutePath,
                root.absolutePath,
                ready.absolutePath,
            )
            val deadline = System.nanoTime() + 12_000_000_000L
            while (System.nanoTime() < deadline) {
                if (ready.isFile) {
                    val state = JSONObject(String(bytes(FileInputStream(ready), 1024), charset("UTF-8")))
                    val port = state.optInt("port")
                    val secret = state.optString("secret")
                    if (port in 1..65535 && SHA256_HEX_REGEX.matches(secret)) {
                        val ep = "http://127.0.0.1:$port/$secret"
                        endpoint = ep
                        try {
                            NodeRuntime.markHealthy(context, root.absolutePath)
                        } catch (_: Throwable) {
                        }
                        return ep
                    }
                }
                Thread.sleep(40)
            }
            throw IOException("CatPaw 本机服务启动失败")
        }
    }

    @Throws(Exception::class)
    fun resolve(address: String?): String {
        val uri = URI(address ?: "")
        val hash = uri.host
        if ("catpaw" != uri.scheme ||
            hash == null ||
            !SHA256_HEX_REGEX.matches(hash) ||
            uri.userInfo != null ||
            uri.port != -1
        ) {
            throw IOException("CatPaw 本机地址无效")
        }
        val path = uri.path ?: ""
        for (part in path.split('/')) {
            if (part == ".." || part == ".") throw IOException("CatPaw 路径无效")
        }
        val folder = File(root, hash)
        val drpy = File(folder, "drpy.json").isFile
        if (!File(folder, "index.cjs").isFile && !drpy) {
            throw IOException("此设备没有对应的 CatPaw 服务包，请重新导入原订阅")
        }
        if (drpy && path != "/api/drpy" && path != "/_release" && path != "/proxy") {
            throw IOException("DRPY 本机请求路径无效")
        }
        return start() + "/" + hash + uri.rawPath + (if (uri.rawQuery == null) "" else "?${uri.rawQuery}")
    }

    @Throws(Exception::class)
    fun read(address: String): String = read(address, "GET")

    @Throws(Exception::class)
    fun read(address: String, observer: ConnectionObserver?): String = read(address, "GET", null, observer, 0)

    @Throws(Exception::class)
    fun read(address: String, observer: ConnectionObserver?, readTimeoutMs: Int): String =
        read(address, "GET", null, observer, readTimeoutMs)

    @Throws(Exception::class)
    fun settings(address: String?): String {
        val logical = URI(address ?: "")
        val raw = read("catpaw://${logical.host}/_manage", "POST")
        val url = URI(JSONObject(raw).getString("url"))
        if ("http" != url.scheme ||
            "127.0.0.1" != url.host ||
            url.path == null ||
            !url.path.startsWith("/authorize/")
        ) {
            throw IOException("CatPaw 配置页面启动失败")
        }
        return url.toString()
    }

    @Throws(Exception::class)
    private fun read(address: String, method: String): String = read(address, method, null)

    @Throws(Exception::class)
    fun post(address: String, body: JSONObject): String =
        read(address, "POST", body.toString().toByteArray(charset("UTF-8")))

    @Throws(Exception::class)
    fun post(address: String, body: JSONObject, observer: ConnectionObserver?): String =
        read(address, "POST", body.toString().toByteArray(charset("UTF-8")), observer, 0)

    @Throws(Exception::class)
    fun post(address: String, body: JSONObject, observer: ConnectionObserver?, readTimeoutMs: Int): String =
        read(address, "POST", body.toString().toByteArray(charset("UTF-8")), observer, readTimeoutMs)

    /** Decode only a reviewed imported artifact; never execute its Android bytecode. */
    @Throws(Exception::class)
    fun bootstrapGuard(artifact: ByteArray, observer: ConnectionObserver?): JSONObject =
        bootstrapGuard(artifact, "dm84-v1", observer)

    @Throws(Exception::class)
    fun bootstrapGuard(artifact: ByteArray, adapter: String?, observer: ConnectionObserver?): JSONObject =
        bootstrapGuard(artifact, adapter, null, observer)

    @Throws(Exception::class)
    fun bootstrapGuard(
        artifact: ByteArray,
        adapter: String?,
        extension: String?,
        observer: ConnectionObserver?,
    ): JSONObject {
        checkBootstrapInterrupted()
        val requiresExt = adapter != null && REQUIRED_EXT_GUARD_ADAPTERS.contains(adapter)
        val optionalExt = adapter != null && OPTIONAL_EXT_GUARD_ADAPTERS.contains(adapter)
        if (!requiresExt && !optionalExt && (adapter == null || !NO_EXT_GUARD_ADAPTERS.contains(adapter))) {
            throw IOException("未知插件移植适配器")
        }
        if (requiresExt) {
            if (extension == null ||
                extension.trim().isEmpty() ||
                extension.toByteArray(charset("UTF-8")).size > 16 * 1024
            ) {
                throw IOException("插件扩展配置无效")
            }
        } else if (optionalExt) {
            if (extension != null && extension.toByteArray(charset("UTF-8")).size > 16 * 1024) {
                throw IOException("插件扩展配置无效")
            }
        } else if (extension != null) {
            throw IOException("插件扩展配置无效")
        }
        if (artifact.isEmpty() || artifact.size > 16 * 1024 * 1024) {
            throw IOException("移植插件包超过大小限制")
        }
        val artifactHash = hash(artifact)
        val imports = File(root, "imports")
        synchronized(CatPawHost::class.java) {
            if (!imports.isDirectory && !imports.mkdirs()) throw IOException("插件导入目录不可用")
            val stored = File(imports, "$artifactHash.jar")
            if (stored.isFile) {
                if (hash(bytes(FileInputStream(stored), 16 * 1024 * 1024)) != artifactHash) {
                    throw IOException("已导入插件内容校验失败")
                }
            } else {
                val temporary = File.createTempFile("import-", ".tmp", imports)
                try {
                    write(temporary, artifact)
                    if (!temporary.renameTo(stored)) throw IOException("无法保存导入插件")
                    stored.setReadOnly()
                } finally {
                    temporary.delete()
                }
            }
        }
        val body = JSONObject()
            .put("version", 1)
            .put("adapter", adapter)
            .put("artifactHash", artifactHash)
            .put("extension", extension)
            .toString()
            .toByteArray(charset("UTF-8"))
        val target = start() + "/_port-bootstrap"
        val deadline = System.nanoTime() + 2_000_000_000L
        var backoffMs = 80
        while (true) {
            checkBootstrapInterrupted()
            try {
                return requestBootstrap(target, body, observer)
            } catch (busy: BootstrapBusyException) {
                checkBootstrapInterrupted()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw busy
                try {
                    Thread.sleep(min(backoffMs.toLong(), max(1L, remaining / 1_000_000L)))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("插件解析已取消")
                }
                backoffMs = min(250, backoffMs * 2)
            }
        }
    }

    @Throws(Exception::class)
    private fun requestBootstrap(
        target: String,
        body: ByteArray,
        observer: ConnectionObserver?,
    ): JSONObject {
        checkBootstrapInterrupted()
        val connection = URL(target).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            observer?.opened(connection)
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8000
            connection.readTimeout = 10000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val response = if (status == 200) connection.inputStream else connection.errorStream
            val raw = if (response == null) {
                "{}"
            } else {
                String(
                    bytes(response, if (status == 200) 8 * 1024 * 1024 else 65536),
                    charset("UTF-8"),
                )
            }
            checkBootstrapInterrupted()
            val result = try {
                JSONObject(raw)
            } catch (malformed: JSONException) {
                throw IOException("插件移植服务响应格式无效", malformed)
            }
            if (status == 422 &&
                result.length() == 1 &&
                "guard_artifact_unsupported" == result.optString("error")
            ) {
                throw UnsupportedGuardArtifactException()
            }
            if (status == 429 &&
                result.length() == 1 &&
                "bootstrap_busy" == result.optString("error")
            ) {
                throw BootstrapBusyException()
            }
            if (status != 200) throw IOException("插件移植服务拒绝处理（HTTP $status）")
            if (result.length() != 3 ||
                result.opt("version") !is Number ||
                result.getDouble("version") != 1.0 ||
                result.opt("rule") !is String ||
                result.opt("origin") !is String ||
                result.getString("rule").trim().isEmpty() ||
                result.getString("rule").toByteArray(charset("UTF-8")).size > 6 * 1024 * 1024
            ) {
                throw IOException("插件移植服务响应字段无效")
            }
            val origin = URI(result.getString("origin"))
            if (!("http" == origin.scheme || "https" == origin.scheme) ||
                origin.host == null ||
                origin.userInfo != null ||
                origin.fragment != null ||
                origin.toString().length > 8192
            ) {
                throw IOException("插件移植服务返回无效来源")
            }
            return result
        } finally {
            observer?.closed(connection)
            connection.disconnect()
        }
    }

    @Throws(Exception::class)
    fun release(address: String?) {
        val logical = URI(address ?: "")
        read("catpaw://${logical.host}/_release", "POST")
    }

    @Throws(Exception::class)
    private fun read(address: String, method: String, body: ByteArray?): String =
        read(address, method, body, null, 0)

    @Throws(Exception::class)
    private fun read(
        address: String,
        method: String,
        body: ByteArray?,
        observer: ConnectionObserver?,
        readTimeoutMs: Int,
    ): String {
        val logical = URI(address)
        val connection = URL(resolve(address)).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            observer?.opened(connection)
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            val defaultRead = if ("/api/drpy" == logical.path) 45000 else 35000
            val effectiveRead = if (readTimeoutMs > 0) min(defaultRead, readTimeoutMs) else defaultRead
            val effectiveConnect = if (readTimeoutMs > 0) min(8000, effectiveRead) else 8000
            connection.connectTimeout = max(500, effectiveConnect)
            connection.readTimeout = max(500, effectiveRead)
            if (body != null) {
                if (body.size > 4 * 1024 * 1024) throw IOException("DRPY 请求超过大小限制")
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            if ("/api/drpy" == logical.path && status == 422) {
                val input = connection.errorStream
                val rawError = if (input == null) "{}" else String(bytes(input, 16 * 1024), charset("UTF-8"))
                var code: String? = null
                try {
                    val value = JSONObject(rawError).opt("error")
                    if (value is String) code = value
                } catch (_: JSONException) {
                }
                val message = drpyErrorMessage(code)
                if (message != null) throw DrpySourceException(code, message)
            }
            if (status != 200) throw IOException("CatPaw 线路请求失败（HTTP $status）")
            val raw = String(bytes(connection.inputStream, 16 * 1024 * 1024), charset("UTF-8"))
            val needle = "${endpoint}/${logical.host}"
            return if (raw.contains(needle)) raw.replace(needle, "catpaw://${logical.host}") else raw
        } finally {
            observer?.closed(connection)
            connection.disconnect()
        }
    }

    @Throws(Exception::class)
    fun installDrpy(manifest: JSONObject): String {
        val rule = manifest.optString("rule")
        val headers = manifest.optJSONObject("headers")
        val origin = manifest.optString("origin")
        val timeout = manifest.optInt("requestTimeoutMs", 10000)
        if ("drpy" != manifest.optString("kind") ||
            manifest.optInt("version") != 1 ||
            DRPY_RUNTIME != manifest.optString("runtime") ||
            !SHA256_HEX_REGEX.matches(manifest.optString("sourceId")) ||
            manifest.opt("rule") !is String ||
            rule.trim().isEmpty() ||
            rule.toByteArray(charset("UTF-8")).size > 6 * 1024 * 1024 ||
            manifest.opt("origin") !is String ||
            origin.length > 8192 ||
            headers == null ||
            timeout < 100 ||
            timeout > 15000
        ) {
            throw IOException("DRPY 规则清单无效")
        }
        val location = URI(origin)
        if (!("http" == location.scheme || "https" == location.scheme || "pkg" == location.scheme) ||
            location.host == null ||
            location.host.isEmpty() ||
            location.userInfo != null ||
            location.fragment != null
        ) {
            throw IOException("DRPY 规则来源地址无效")
        }
        if (headers.length() > 64) throw IOException("DRPY 请求头过多")
        val keys = headers.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = headers.opt(key)
            if (value !is String ||
                !HTTP_HEADER_KEY_REGEX.matches(key) ||
                FORBIDDEN_HEADER_KEY_REGEX.matches(key) ||
                value.length > 8192 ||
                value.contains("\r") ||
                value.contains("\n") ||
                value.contains("\u0000")
            ) {
                throw IOException("DRPY 请求头无效")
            }
        }
        val content = manifest.toString().toByteArray(charset("UTF-8"))
        if (content.size > 16 * 1024 * 1024) throw IOException("DRPY 规则清单超过大小限制")
        val id = hash(content)
        val folder = File(root, id)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("无法保存 DRPY 规则")
        val target = File(folder, "drpy.json")
        synchronized(CatPawHost::class.java) {
            if (target.isFile) {
                if (hash(bytes(FileInputStream(target), 16 * 1024 * 1024)) != id) {
                    throw IOException("已保存的 DRPY 规则校验失败")
                }
            } else {
                val staging = File(folder, "drpy.tmp")
                write(staging, content)
                if (!staging.renameTo(target)) throw IOException("DRPY 规则保存失败")
            }
        }
        return "catpaw://$id/api/drpy"
    }

    @Throws(Exception::class)
    fun install(source: String): String = install(source, null)

    @Throws(Exception::class)
    fun install(source: String, configSource: String?): String {
        if (!isBundle(source)) throw IOException("没有 CatPaw 服务入口")
        val code = source.toByteArray(charset("UTF-8"))
        if (code.size > 16 * 1024 * 1024) throw IOException("CatPaw 服务包超过大小限制")
        var cfgBytes: ByteArray? = null
        if (!configSource.isNullOrBlank()) {
            cfgBytes = configSource.toByteArray(charset("UTF-8"))
            if (cfgBytes.size > 2 * 1024 * 1024) throw IOException("CatPaw 配置文件超过大小限制")
        }
        val digest = StringBuilder()
        for (b in MessageDigest.getInstance("SHA-256").digest(code)) {
            digest.append(String.format(Locale.US, "%02x", b.toInt() and 255))
        }
        val hash = digest.toString()
        val folder = File(root, hash)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("无法保存 CatPaw 服务包")
        val script = File(folder, "index.cjs")
        if (!script.exists()) {
            val staging = File(folder, "index.tmp")
            write(staging, code)
            if (!staging.renameTo(script)) throw IOException("CatPaw 服务包保存失败")
        }
        if (cfgBytes != null) {
            val cfgFile = File(folder, "index.config.cjs")
            val cfgStage = File(folder, "index.config.tmp")
            write(cfgStage, cfgBytes)
            if (!cfgStage.renameTo(cfgFile)) {
                cfgFile.delete()
                if (!cfgStage.renameTo(cfgFile)) throw IOException("CatPaw 配置文件保存失败")
            }
        }
        val raw = JSONObject(read("catpaw://$hash/t4"))
        val videoObj = raw.optJSONObject("video")
        var sites = raw.optJSONArray("sites")
        if (sites == null && videoObj != null) sites = videoObj.optJSONArray("sites")
        if (sites == null) throw IOException("CatPaw 没有可用的本机线路")
        val valid = JSONArray()
        for (i in 0 until sites.length()) {
            val site = sites.optJSONObject(i)
            if (site == null || !site.optString("api").startsWith("catpaw://$hash/api/")) continue
            site.put("key", "paw_" + site.optString("key", URI(site.getString("api")).path))
            site.put("type", 4)
            valid.put(site)
        }
        if (valid.length() == 0) throw IOException("CatPaw 没有可用的本机线路")
        val out = JSONObject().put("sites", valid)
        for (extraKey in arrayOf(
            "lives", "parses", "danmaku", "danmu", "danmakuApi", "danmuApi", "rules", "wallpaper",
        )) {
            var extra = raw.opt(extraKey)
            if (extra == null && videoObj != null) extra = videoObj.opt(extraKey)
            if (extra != null && extra !== JSONObject.NULL) out.put(extraKey, extra)
        }
        return out.toString()
    }
}
