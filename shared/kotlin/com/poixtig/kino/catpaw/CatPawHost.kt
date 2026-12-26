// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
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

/**
 * Localhost IPC transport and asset/bundle installer for the embedded CatPaw & DRPY
 * Node worker host. External callers only persist logical `catpaw://<sha256>/...` URIs;
 * ephemeral loopback ports and bearer secrets remain process-private.
 */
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

        private const val STARTUP_TIMEOUT_NS = 12_000_000_000L
        private const val BOOTSTRAP_RETRY_WINDOW_NS = 2_000_000_000L
        private const val MAX_ARTIFACT_BYTES = 16 * 1024 * 1024
        private const val MAX_RULE_BYTES = 6 * 1024 * 1024
        private const val MAX_REQUEST_BODY_BYTES = 4 * 1024 * 1024
        private const val MAX_CONFIG_BYTES = 2 * 1024 * 1024
        private const val MAX_EXTENSION_BYTES = 16 * 1024

        private val SHA256_HEX = Regex("[a-f0-9]{64}")
        private val SAFE_DRPY_ASSET = Regex("drpy[-A-Za-z0-9._]+")
        private val HTTP_HEADER_NAME = Regex("[!#\$%&'*+.^_`|~0-9A-Za-z-]+")
        private val DISALLOWED_HEADER_NAME =
            Regex("^(?:host|content-length|connection|transfer-encoding)$", RegexOption.IGNORE_CASE)

        private val REQUIRED_DRPY_FILES = arrayOf(
            "drpy-worker.cjs",
            "drpy-http.cjs",
            "drpy-schema.cjs",
            "drpy-core.js",
            "drpy-dependencies.js",
        )

        private val EXTRA_SUBSCRIPTION_FIELDS = arrayOf(
            "lives", "parses", "danmaku", "danmu", "danmakuApi", "danmuApi", "rules", "wallpaper",
        )

        private val ADAPTERS_WITHOUT_EXT = setOf(
            "dm84-v1", "auete-v1", "bttwoo-v1", "appgz-v1", "fy-v1",
        )

        private val ADAPTERS_REQUIRING_EXT = setOf("t4-v1", "apptt-v1")

        private val ADAPTERS_OPTIONAL_EXT = setOf(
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

        private val DRPY_ERROR_MESSAGES = mapOf(
            "drpy_verification_required" to "此片源需要完成网站验证码，暂时无法加载",
            "drpy_action_invalid" to "验证码已失效或格式不正确，请刷新后重试",
            "drpy_verification_unavailable" to "暂时无法获取验证码图片，请稍后重试",
            "drpy_unsupported_filter" to "此片源不支持当前筛选条件",
            "drpy_invalid_id" to "此片源的影片标识无效，请重新打开影片",
            "drpy_local_proxy_not_supported" to "此片源需要的本地代理暂不支持",
            "drpy_media_protocol" to "此片源返回的播放地址协议暂不支持",
            "drpy_media_unresolved" to "此片源暂未解析出可播放地址",
            "drpy_source_origin" to "此片源返回了不支持的跨站目录",
            "drpy_source_unavailable" to "此片源暂时无法访问",
            "drpy_source_response" to "此片源返回了无法识别的数据",
            "drpy_crypto_invalid" to "此片源的加密响应暂不兼容",
            "drpy_authentication_required" to "此片源的访问认证尚未通过",
            "drpy_filter_not_supported" to "此片源不支持当前筛选条件",
            "drpy_local_module_missing" to "本地规则包缺少依赖文件，请导入完整的规则包",
            "drpy_http_timeout" to "连接片源服务器超时，请稍后重试或切换其他片源",
            "drpy_http_connection_failed" to "无法连接片源服务器，该站点可能暂时离线或受当前网络限制",
            "drpy_http_response_failed" to "读取片源服务器响应失败，请稍后重试",
            "drpy_http_response_too_large" to "片源返回的数据超过大小上限",
            "drpy_http_encoding" to "片源响应编码异常，暂时无法解析",
            "drpy_http_headers" to "片源请求头格式不受支持",
            "drpy_http_method" to "片源请求方式不受支持",
            "drpy_http_body_too_large" to "片源请求体超过大小上限",
            "drpy_http_protocol" to "片源请求地址协议不受支持",
            "drpy_redirect_credentials" to "片源重定向包含不安全的认证信息",
            "drpy_http_redirect_limit" to "片源服务器重定向次数过多",
            "drpy_http_redirect" to "片源服务器返回了无效的重定向地址",
            "drpy_http_request" to "片源网络请求参数无效",
            "drpy_http_response" to "片源服务器返回了异常响应",
            "drpy_execution_timeout" to "片源脚本加载超时，请重试或切换其他片源",
            "drpy_source_failed" to "片源线路暂时无法返回有效数据，请稍后重试或切换其他片源",
            "drpy_host_error" to "片源本地运行环境处理失败，请重试",
            "drpy_storage_key" to "片源本地缓存键无效",
            "drpy_storage_action" to "片源本地缓存操作不受支持",
            "drpy_storage_limit" to "片源本地缓存超出容量限制",
            "drpy_random_size" to "片源随机参数长度无效",
            "drpy_rule_missing" to "片源规则尚未初始化完成，请重试",
            "drpy_async_result" to "片源异步响应格式异常",
            "drpy_result" to "片源返回结果超过大小上限或格式无效",
            "drpy_proxy_result" to "片源代理响应格式不受支持",
        )

        private var activeEndpoint: String? = null

        @JvmStatic
        fun isBundle(code: String?): Boolean = CheckedScript.isBundle(code)

        @Throws(InterruptedIOException::class)
        private fun ensureNotInterrupted() {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("插件解析已取消")
            }
        }

        @Throws(IOException::class)
        private fun readStreamBounded(input: InputStream, maxBytes: Int): ByteArray {
            input.use { stream ->
                val sink = ByteArrayOutputStream()
                val buf = ByteArray(8_192)
                var read: Int
                while (stream.read(buf).also { read = it } != -1) {
                    if (sink.size() + read > maxBytes) {
                        throw IOException("CatPaw 响应过大")
                    }
                    sink.write(buf, 0, read)
                }
                return sink.toByteArray()
            }
        }

        @Throws(IOException::class)
        private fun writeFileSynced(target: File, data: ByteArray) {
            FileOutputStream(target).use { out ->
                out.write(data)
                out.fd.sync()
            }
        }

        @Throws(Exception::class)
        private fun sha256Hex(data: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(data)
            val sb = StringBuilder(digest.size * 2)
            for (byte in digest) {
                sb.append(String.format(Locale.US, "%02x", byte.toInt() and 0xff))
            }
            return sb.toString()
        }
    }

    private val appContext: Context = context.applicationContext
    private val workspaceDir: File = File(this.appContext.filesDir, "catpaw")

    @Throws(Exception::class)
    fun resolve(address: String?): String {
        val uri = URI(address ?: "")
        val bundleHash = uri.host
        if (uri.scheme != "catpaw" ||
            bundleHash == null ||
            !SHA256_HEX.matches(bundleHash) ||
            uri.userInfo != null ||
            uri.port != -1
        ) {
            throw IOException("CatPaw 本机地址无效")
        }

        val path = uri.path ?: ""
        if (path.split('/').any { it == ".." || it == "." }) {
            throw IOException("CatPaw 路径无效")
        }

        val bundleDir = File(workspaceDir, bundleHash)
        val isDrpyBundle = File(bundleDir, "drpy.json").isFile
        if (!File(bundleDir, "index.cjs").isFile && !isDrpyBundle) {
            throw IOException("此设备没有对应的 CatPaw 服务包，请重新导入原订阅")
        }
        if (isDrpyBundle && path != "/api/drpy" && path != "/_release" && path != "/proxy") {
            throw IOException("DRPY 本机请求路径无效")
        }

        val querySuffix = uri.rawQuery?.let { "?$it" } ?: ""
        return "${ensureHostStarted()}/$bundleHash${uri.rawPath}$querySuffix"
    }

    @Throws(Exception::class)
    fun read(address: String): String = executeRequest(address, "GET", null, null, 0)

    @Throws(Exception::class)
    fun read(address: String, observer: ConnectionObserver?): String =
        executeRequest(address, "GET", null, observer, 0)

    @Throws(Exception::class)
    fun read(address: String, observer: ConnectionObserver?, readTimeoutMs: Int): String =
        executeRequest(address, "GET", null, observer, readTimeoutMs)

    @Throws(Exception::class)
    fun settings(address: String?): String {
        val logicalUri = URI(address ?: "")
        val responseJson = executeRequest("catpaw://${logicalUri.host}/_manage", "POST", null, null, 0)
        val manageUri = URI(JSONObject(responseJson).getString("url"))
        if (manageUri.scheme != "http" ||
            manageUri.host != "127.0.0.1" ||
            manageUri.path == null ||
            !manageUri.path.startsWith("/authorize/")
        ) {
            throw IOException("CatPaw 配置页面启动失败")
        }
        return manageUri.toString()
    }

    @Throws(Exception::class)
    fun post(address: String, body: JSONObject): String =
        executeRequest(address, "POST", body.toString().toByteArray(Charsets.UTF_8), null, 0)

    @Throws(Exception::class)
    fun post(address: String, body: JSONObject, observer: ConnectionObserver?): String =
        executeRequest(address, "POST", body.toString().toByteArray(Charsets.UTF_8), observer, 0)

    @Throws(Exception::class)
    fun post(address: String, body: JSONObject, observer: ConnectionObserver?, readTimeoutMs: Int): String =
        executeRequest(address, "POST", body.toString().toByteArray(Charsets.UTF_8), observer, readTimeoutMs)

    /** Stages a verified guard artifact for static rule extraction without executing DEX bytecode. */
    @Throws(Exception::class)
    fun bootstrapGuard(artifact: ByteArray, observer: ConnectionObserver?): JSONObject =
        bootstrapGuard(artifact, "dm84-v1", null, observer)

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
        ensureNotInterrupted()
        validateGuardAdapterArgs(adapter, extension, artifact)

        val artifactHash = stageGuardArtifact(artifact)
        val payload = JSONObject()
            .put("version", 1)
            .put("adapter", adapter)
            .put("artifactHash", artifactHash)
            .put("extension", extension)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val bootstrapUrl = "${ensureHostStarted()}/_port-bootstrap"
        val deadlineNs = System.nanoTime() + BOOTSTRAP_RETRY_WINDOW_NS
        var retryDelayMs = 80L

        while (true) {
            ensureNotInterrupted()
            try {
                return sendBootstrapRequest(bootstrapUrl, payload, observer)
            } catch (busy: BootstrapBusyException) {
                ensureNotInterrupted()
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) throw busy
                try {
                    Thread.sleep(min(retryDelayMs, max(1L, remainingNs / 1_000_000L)))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("插件解析已取消")
                }
                retryDelayMs = min(250L, retryDelayMs * 2L)
            }
        }
    }

    @Throws(Exception::class)
    fun release(address: String?) {
        val logicalUri = URI(address ?: "")
        executeRequest("catpaw://${logicalUri.host}/_release", "POST", null, null, 0)
    }

    @Throws(Exception::class)
    fun installDrpy(manifest: JSONObject): String {
        validateDrpyManifest(manifest)
        val serialized = manifest.toString().toByteArray(Charsets.UTF_8)
        if (serialized.size > MAX_ARTIFACT_BYTES) {
            throw IOException("DRPY 规则清单超过大小限制")
        }

        val bundleId = sha256Hex(serialized)
        val bundleDir = File(workspaceDir, bundleId)
        if (!bundleDir.isDirectory && !bundleDir.mkdirs()) {
            throw IOException("无法保存 DRPY 规则")
        }

        val manifestFile = File(bundleDir, "drpy.json")
        synchronized(CatPawHost::class.java) {
            if (manifestFile.isFile) {
                val existingHash = sha256Hex(readStreamBounded(FileInputStream(manifestFile), MAX_ARTIFACT_BYTES))
                if (existingHash != bundleId) {
                    throw IOException("已保存的 DRPY 规则校验失败")
                }
            } else {
                val tmpFile = File(bundleDir, "drpy.tmp")
                writeFileSynced(tmpFile, serialized)
                if (!tmpFile.renameTo(manifestFile)) {
                    throw IOException("DRPY 规则保存失败")
                }
            }
        }
        return "catpaw://$bundleId/api/drpy"
    }

    @Throws(Exception::class)
    fun install(source: String): String = install(source, null)

    @Throws(Exception::class)
    fun install(source: String, configSource: String?): String {
        if (!isBundle(source)) throw IOException("没有 CatPaw 服务入口")

        val codeBytes = source.toByteArray(Charsets.UTF_8)
        if (codeBytes.size > MAX_ARTIFACT_BYTES) {
            throw IOException("CatPaw 服务包超过大小限制")
        }

        val configBytes = configSource?.takeIf { it.isNotBlank() }?.toByteArray(Charsets.UTF_8)
        if (configBytes != null && configBytes.size > MAX_CONFIG_BYTES) {
            throw IOException("CatPaw 配置文件超过大小限制")
        }

        val bundleHash = sha256Hex(codeBytes)
        val bundleDir = File(workspaceDir, bundleHash)
        if (!bundleDir.isDirectory && !bundleDir.mkdirs()) {
            throw IOException("无法保存 CatPaw 服务包")
        }

        val entryScript = File(bundleDir, "index.cjs")
        if (!entryScript.exists()) {
            val staging = File(bundleDir, "index.tmp")
            writeFileSynced(staging, codeBytes)
            if (!staging.renameTo(entryScript)) {
                throw IOException("CatPaw 服务包保存失败")
            }
        }

        if (configBytes != null) {
            val configFile = File(bundleDir, "index.config.cjs")
            val configTmp = File(bundleDir, "index.config.tmp")
            writeFileSynced(configTmp, configBytes)
            if (!configTmp.renameTo(configFile)) {
                configFile.delete()
                if (!configTmp.renameTo(configFile)) {
                    throw IOException("CatPaw 配置文件保存失败")
                }
            }
        }

        val t4Doc = JSONObject(read("catpaw://$bundleHash/t4"))
        val videoSection = t4Doc.optJSONObject("video")
        val rawSites = t4Doc.optJSONArray("sites") ?: videoSection?.optJSONArray("sites")
            ?: throw IOException("CatPaw 没有可用的本机线路")

        val validSites = JSONArray()
        val expectedPrefix = "catpaw://$bundleHash/api/"
        for (idx in 0 until rawSites.length()) {
            val site = rawSites.optJSONObject(idx) ?: continue
            val api = site.optString("api")
            if (!api.startsWith(expectedPrefix)) continue
            site.put("key", "paw_" + site.optString("key", URI(api).path))
            site.put("type", 4)
            validSites.put(site)
        }
        if (validSites.length() == 0) {
            throw IOException("CatPaw 没有可用的本机线路")
        }

        val result = JSONObject().put("sites", validSites)
        for (field in EXTRA_SUBSCRIPTION_FIELDS) {
            val value = t4Doc.opt(field) ?: videoSection?.opt(field)
            if (value != null && value !== JSONObject.NULL) {
                result.put(field, value)
            }
        }
        return result.toString()
    }

    @Throws(Exception::class)
    private fun stageDrpyAssets() {
        val manifestRaw = readStreamBounded(appContext.assets.open("catpaw/drpy-assets.json"), 65_536)
        val manifest = JSONObject(String(manifestRaw, Charsets.UTF_8))
        if (manifest.optInt("version") != 1 || manifest.optString("runtime") != DRPY_RUNTIME) {
            throw IOException("DRPY 运行资源版本不匹配")
        }

        val entries = manifest.getJSONArray("files")
        if (entries.length() < 5 || entries.length() > 32) {
            throw IOException("DRPY 运行资源清单无效")
        }

        val verified = LinkedHashMap<String, ByteArray>()
        var totalSize = 0
        for (idx in 0 until entries.length()) {
            val item = entries.getJSONObject(idx)
            val filename = item.getString("name")
            val declaredSize = item.optLong("bytes", -1L)
            if (!SAFE_DRPY_ASSET.matches(filename) ||
                filename == "drpy-assets.json" ||
                verified.containsKey(filename) ||
                declaredSize <= 0L ||
                declaredSize > MAX_REQUEST_BODY_BYTES
            ) {
                throw IOException("DRPY 运行资源路径或大小无效")
            }

            val assetBytes = readStreamBounded(
                appContext.assets.open("catpaw/$filename"),
                MAX_REQUEST_BODY_BYTES,
            )
            if (assetBytes.size.toLong() != declaredSize || sha256Hex(assetBytes) != item.optString("sha256")) {
                throw IOException("DRPY 运行资源校验失败")
            }
            totalSize += assetBytes.size
            if (totalSize > MAX_ARTIFACT_BYTES) {
                throw IOException("DRPY 运行资源超过大小限制")
            }
            verified[filename] = assetBytes
        }

        for (required in REQUIRED_DRPY_FILES) {
            if (!verified.containsKey(required)) {
                throw IOException("DRPY 运行资源不完整")
            }
        }
        for ((name, bytes) in verified) {
            writeFileSynced(File(workspaceDir, name), bytes)
        }
    }

    @Throws(Exception::class)
    private fun ensureHostStarted(): String {
        synchronized(CatPawHost::class.java) {
            activeEndpoint?.let { return it }
            if (!workspaceDir.isDirectory && !workspaceDir.mkdirs()) {
                throw IOException("无法创建 CatPaw 本机目录")
            }
            for (coreFile in arrayOf("host.cjs", "fetch.cjs")) {
                val payload = readStreamBounded(appContext.assets.open("catpaw/$coreFile"), 1024 * 1024)
                writeFileSynced(File(workspaceDir, coreFile), payload)
            }
            stageDrpyAssets()

            val readyFile = File(workspaceDir, "ready.json")
            NodeRuntime.start(
                appContext,
                File(workspaceDir, "host.cjs").absolutePath,
                workspaceDir.absolutePath,
                readyFile.absolutePath,
            )

            val deadlineNs = System.nanoTime() + STARTUP_TIMEOUT_NS
            while (System.nanoTime() < deadlineNs) {
                if (readyFile.isFile) {
                    val readyJson = JSONObject(
                        String(readStreamBounded(FileInputStream(readyFile), 1_024), Charsets.UTF_8),
                    )
                    val port = readyJson.optInt("port")
                    val secret = readyJson.optString("secret")
                    if (port in 1..65_535 && SHA256_HEX.matches(secret)) {
                        val ep = "http://127.0.0.1:$port/$secret"
                        activeEndpoint = ep
                        runCatching { NodeRuntime.markHealthy(appContext, workspaceDir.absolutePath) }
                        return ep
                    }
                }
                Thread.sleep(40L)
            }
            throw IOException("CatPaw 本机服务启动失败")
        }
    }

    @Throws(IOException::class)
    private fun validateGuardAdapterArgs(adapter: String?, extension: String?, artifact: ByteArray) {
        val requiresExt = adapter != null && ADAPTERS_REQUIRING_EXT.contains(adapter)
        val optionalExt = adapter != null && ADAPTERS_OPTIONAL_EXT.contains(adapter)
        val withoutExt = adapter != null && ADAPTERS_WITHOUT_EXT.contains(adapter)
        if (!requiresExt && !optionalExt && !withoutExt) {
            throw IOException("未知插件移植适配器")
        }

        val extSize = extension?.toByteArray(Charsets.UTF_8)?.size ?: 0
        when {
            requiresExt -> {
                if (extension.isNullOrBlank() || extSize > MAX_EXTENSION_BYTES) {
                    throw IOException("插件扩展配置无效")
                }
            }
            optionalExt -> {
                if (extension != null && extSize > MAX_EXTENSION_BYTES) {
                    throw IOException("插件扩展配置无效")
                }
            }
            else -> {
                if (extension != null) {
                    throw IOException("插件扩展配置无效")
                }
            }
        }

        if (artifact.isEmpty() || artifact.size > MAX_ARTIFACT_BYTES) {
            throw IOException("移植插件包超过大小限制")
        }
    }

    @Throws(Exception::class)
    private fun stageGuardArtifact(artifact: ByteArray): String {
        val hash = sha256Hex(artifact)
        val importsDir = File(workspaceDir, "imports")
        synchronized(CatPawHost::class.java) {
            if (!importsDir.isDirectory && !importsDir.mkdirs()) {
                throw IOException("插件导入目录不可用")
            }
            val destFile = File(importsDir, "$hash.jar")
            if (destFile.isFile) {
                val storedHash = sha256Hex(readStreamBounded(FileInputStream(destFile), MAX_ARTIFACT_BYTES))
                if (storedHash != hash) {
                    throw IOException("已导入插件内容校验失败")
                }
            } else {
                val tempFile = File.createTempFile("import-", ".tmp", importsDir)
                try {
                    writeFileSynced(tempFile, artifact)
                    if (!tempFile.renameTo(destFile)) {
                        throw IOException("无法保存导入插件")
                    }
                    destFile.setReadOnly()
                } finally {
                    tempFile.delete()
                }
            }
        }
        return hash
    }

    @Throws(Exception::class)
    private fun sendBootstrapRequest(
        targetUrl: String,
        body: ByteArray,
        observer: ConnectionObserver?,
    ): JSONObject {
        ensureNotInterrupted()
        val conn = URL(targetUrl).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            observer?.opened(conn)
            conn.requestMethod = "POST"
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8_000
            conn.readTimeout = 10_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }

            val status = conn.responseCode
            val stream = if (status == 200) conn.inputStream else conn.errorStream
            val maxResp = if (status == 200) 8 * 1024 * 1024 else 65_536
            val rawText = if (stream == null) "{}" else String(readStreamBounded(stream, maxResp), Charsets.UTF_8)
            ensureNotInterrupted()

            val json = try {
                JSONObject(rawText)
            } catch (ex: JSONException) {
                throw IOException("插件移植服务响应格式无效", ex)
            }

            if (status == 422 && json.length() == 1 && json.optString("error") == "guard_artifact_unsupported") {
                throw UnsupportedGuardArtifactException()
            }
            if (status == 429 && json.length() == 1 && json.optString("error") == "bootstrap_busy") {
                throw BootstrapBusyException()
            }
            if (status != 200) {
                throw IOException("插件移植服务拒绝处理（HTTP $status）")
            }

            if (json.length() != 3 ||
                json.opt("version") !is Number ||
                json.getDouble("version") != 1.0 ||
                json.opt("rule") !is String ||
                json.opt("origin") !is String
            ) {
                throw IOException("插件移植服务响应字段无效")
            }

            val ruleText = json.getString("rule")
            if (ruleText.trim().isEmpty() || ruleText.toByteArray(Charsets.UTF_8).size > MAX_RULE_BYTES) {
                throw IOException("插件移植服务响应字段无效")
            }

            val originUri = URI(json.getString("origin"))
            if ((originUri.scheme != "http" && originUri.scheme != "https") ||
                originUri.host == null ||
                originUri.userInfo != null ||
                originUri.fragment != null ||
                originUri.toString().length > 8_192
            ) {
                throw IOException("插件移植服务返回无效来源")
            }
            return json
        } finally {
            observer?.closed(conn)
            conn.disconnect()
        }
    }

    @Throws(Exception::class)
    private fun executeRequest(
        address: String,
        method: String,
        body: ByteArray?,
        observer: ConnectionObserver?,
        readTimeoutMs: Int,
    ): String {
        val logicalUri = URI(address)
        val conn = URL(resolve(address)).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            observer?.opened(conn)
            conn.requestMethod = method
            conn.instanceFollowRedirects = false

            val defaultReadMs = if (logicalUri.path == "/api/drpy") 45_000 else 35_000
            val effectiveReadMs = if (readTimeoutMs > 0) min(defaultReadMs, readTimeoutMs) else defaultReadMs
            val effectiveConnectMs = if (readTimeoutMs > 0) min(8_000, effectiveReadMs) else 8_000
            conn.connectTimeout = max(500, effectiveConnectMs)
            conn.readTimeout = max(500, effectiveReadMs)

            if (body != null) {
                if (body.size > MAX_REQUEST_BODY_BYTES) {
                    throw IOException("DRPY 请求超过大小限制")
                }
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }

            val status = conn.responseCode
            if (logicalUri.path == "/api/drpy" && status == 422) {
                val errBody = conn.errorStream?.let {
                    String(readStreamBounded(it, 16 * 1024), Charsets.UTF_8)
                } ?: "{}"
                val errCode = runCatching { JSONObject(errBody).opt("error") as? String }.getOrNull()
                val friendly = errCode?.let { DRPY_ERROR_MESSAGES[it] }
                if (friendly != null) {
                    throw DrpySourceException(errCode, friendly)
                }
            }
            if (status != 200) {
                throw IOException("CatPaw 线路请求失败（HTTP $status）")
            }

            val responseText = String(readStreamBounded(conn.inputStream, MAX_ARTIFACT_BYTES), Charsets.UTF_8)
            val internalPrefix = "$activeEndpoint/${logicalUri.host}"
            return if (responseText.contains(internalPrefix)) {
                responseText.replace(internalPrefix, "catpaw://${logicalUri.host}")
            } else {
                responseText
            }
        } finally {
            observer?.closed(conn)
            conn.disconnect()
        }
    }

    @Throws(Exception::class)
    private fun validateDrpyManifest(manifest: JSONObject) {
        val ruleText = manifest.optString("rule")
        val headers = manifest.optJSONObject("headers")
        val originText = manifest.optString("origin")
        val timeoutMs = manifest.optInt("requestTimeoutMs", 10_000)

        if (manifest.optString("kind") != "drpy" ||
            manifest.optInt("version") != 1 ||
            manifest.optString("runtime") != DRPY_RUNTIME ||
            !SHA256_HEX.matches(manifest.optString("sourceId")) ||
            manifest.opt("rule") !is String ||
            ruleText.trim().isEmpty() ||
            ruleText.toByteArray(Charsets.UTF_8).size > MAX_RULE_BYTES ||
            manifest.opt("origin") !is String ||
            originText.length > 8_192 ||
            headers == null ||
            timeoutMs !in 100..15_000
        ) {
            throw IOException("DRPY 规则清单无效")
        }

        val originUri = URI(originText)
        val validScheme = originUri.scheme == "http" || originUri.scheme == "https" || originUri.scheme == "pkg"
        if (!validScheme ||
            originUri.host.isNullOrEmpty() ||
            originUri.userInfo != null ||
            originUri.fragment != null
        ) {
            throw IOException("DRPY 规则来源地址无效")
        }

        if (headers.length() > 64) {
            throw IOException("DRPY 请求头过多")
        }
        val iter = headers.keys()
        while (iter.hasNext()) {
            val headerKey = iter.next()
            val headerVal = headers.opt(headerKey)
            if (headerVal !is String ||
                !HTTP_HEADER_NAME.matches(headerKey) ||
                DISALLOWED_HEADER_NAME.matches(headerKey) ||
                headerVal.length > 8_192 ||
                headerVal.contains('\r') ||
                headerVal.contains('\n') ||
                headerVal.contains('\u0000')
            ) {
                throw IOException("DRPY 请求头无效")
            }
        }
    }
}
