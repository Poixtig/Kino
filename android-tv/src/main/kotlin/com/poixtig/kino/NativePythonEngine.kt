// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Application
import android.os.Build
import android.util.Base64
import com.poixtig.kino.core.KinoExecutors
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Embedded native CPython 3.11 spider engine backed by `libkino_python.so` + `libpython3.11.so`.
 * Extracts versioned stdlib/site-packages/dynload assets matching the live process ABI and
 * serializes script calls with bounded timeouts and hung-script cooldowns.
 */
class NativePythonEngine @Throws(Exception::class) constructor(
    application: Application,
    config: Cms.Config,
    selected: Cms.Site,
) : SourceEngine {

    private val app: Application
    private val site: Cms.Site
    private val proxyKey: String = UUID.randomUUID().toString().replace("-", "")
    private val instanceKey: String
    private val scriptPath: String
    private val extString: String
    private val executor: ExecutorService = KinoExecutors.newSingleThreadPool("kino-native-python")

    @Volatile private var closed = false
    @Volatile private var hungUntilMs = 0L

    init {
        if (!isAvailable()) throw IOException("设备未加载内置 CPython 3.11 运行时")
        app = application
        site = selected
        instanceKey = "${selected.key}:${proxyKey.substring(0, 8)}"
        ensureRuntimeReady(application)
        scriptPath = resolveScriptFile(application, selected)
        val approved = NetdiskCookieSync.approvedExt(app, config, site)
        extString = if (site.api == "csp_LocalPython" || approved == null) "" else approved.toString()
        LocalProxy.nativePythonProxy = LocalProxy.ScriptResolver { params ->
            proxyFor(params)?.let { arr -> arrayOfNulls<Any>(arr.size).also { System.arraycopy(arr, 0, it, 0, arr.size) } }
        }
        ACTIVE[proxyKey] = this
        try {
            invokePython("init", JSONArray())
        } catch (err: Exception) {
            close()
            throw err
        }
    }

    private fun buildProxyBaseUrl(): String {
        val base = "${LocalProxy.address()}/proxy?do=py&siteKey=$proxyKey"
        val token = ProxyAddress.token
        return if (token.isNullOrEmpty()) base else "$base&_kino_token=$token"
    }

    @Throws(Exception::class)
    private fun invokePython(method: String, args: JSONArray): String {
        val timeout = if (method == "init") INIT_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
        return executeBounded(timeout) {
            val raw = nativeCall(
                utf8(instanceKey),
                utf8(scriptPath),
                utf8(extString),
                utf8(buildProxyBaseUrl()),
                utf8(method),
                utf8(args.toString()),
            )
            val envelope = decodeEnvelope(raw)
            if (!envelope.optBoolean("ok", false)) {
                throw IOException("Python 源执行失败：${envelope.optString("error", "unknown")}")
            }
            envelope.optString("data", "{}")
        }
    }

    @Throws(Exception::class)
    private fun <T> executeBounded(timeoutMs: Long = DEFAULT_TIMEOUT_MS, task: Callable<T>): T {
        if (closed) throw IOException("Python 来源已关闭")
        if (hungUntilMs > System.currentTimeMillis()) {
            throw IOException("Python 片源上次响应超时，正在冷却中，请稍后重试或切换其他源")
        }
        val future = executor.submit(task)
        return try {
            val out = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            hungUntilMs = 0L
            out
        } catch (te: TimeoutException) {
            hungUntilMs = System.currentTimeMillis() + HUNG_COOLDOWN_MS
            future.cancel(true)
            throw IOException("Python 片源响应超时，请稍后重试或切换其他源", te)
        } catch (e: Exception) {
            future.cancel(true)
            val root = e.cause
            if (root is Exception) throw root
            throw IOException("Python 来源调用超时或中断", e)
        }
    }

    @Throws(Exception::class)
    override fun home(): String = invokePython("homeContent", JSONArray().put(true))

    @Throws(Exception::class)
    override fun homeVideos(): String = invokePython("homeVideoContent", JSONArray())

    @Throws(Exception::class)
    override fun category(categoryId: String?, page: Int): String = category(categoryId, page, null)

    @Throws(Exception::class)
    override fun category(categoryId: String?, page: Int, filters: Map<String, String>?): String {
        val ext = if (filters == null) JSONObject() else JSONObject(filters)
        val args = JSONArray()
            .put(categoryId.orEmpty())
            .put(page.toString())
            .put(!filters.isNullOrEmpty())
            .put(ext)
        return invokePython("categoryContent", args)
    }

    @Throws(Exception::class)
    override fun detail(videoId: String?): String =
        invokePython("detailContent", JSONArray().put(JSONArray().put(videoId.orEmpty())))

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String =
        invokePython("searchContent", JSONArray().put(keyword.orEmpty()).put(false).put(page.toString()))

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        invokePython("playerContent", JSONArray().put(flag.orEmpty()).put(id.orEmpty()).put(JSONArray()))

    @Throws(Exception::class)
    override fun action(action: String?): String =
        invokePython("action", JSONArray().put(action.orEmpty()))

    @Throws(Exception::class)
    internal fun proxy(params: Map<String, String>): Array<Any> = executeBounded {
        val raw = nativeProxy(utf8(instanceKey), utf8(JSONObject(params).toString()))
        val envelope = decodeEnvelope(raw)
        if (!envelope.optBoolean("ok", false)) {
            throw IOException("Python localProxy 失败：${envelope.optString("error", "unknown")}")
        }
        val code = envelope.optInt("code", 200)
        val mime = envelope.optString("mime", "application/octet-stream")
        val body = Base64.decode(envelope.optString("body_b64", ""), Base64.DEFAULT)
        val headers = LinkedHashMap<String, String>()
        envelope.optJSONObject("headers")?.let { obj ->
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headers[k] = obj.optString(k, "")
            }
        }
        arrayOf(code, mime, body, headers)
    }

    override fun requiresExternalRuntime(): Boolean = false

    override fun isClosed(): Boolean = closed

    override fun close() {
        if (closed) return
        closed = true
        ACTIVE.remove(proxyKey)
        if (runtimeReady) {
            val key = instanceKey
            try {
                executor.execute {
                    try {
                        nativeRelease(utf8(key))
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
        }
        executor.shutdown()
    }

    companion object {
        private val QUERY_OR_HASH_RX: Pattern = Pattern.compile("[?#]")
        private const val INIT_TIMEOUT_MS = 18_000L
        private const val DEFAULT_TIMEOUT_MS = 28_000L
        private const val HUNG_COOLDOWN_MS = 8_000L

        private val ACTIVE = ConcurrentHashMap<String, NativePythonEngine>()
        private val INIT_LOCK = Any()
        @Volatile private var nativeAvailable: Boolean? = null
        @Volatile private var runtimeReady = false

        @JvmStatic
        private external fun nativeInit(
            homeDir: ByteArray,
            stdlibZip: ByteArray,
            dynloadDir: ByteArray,
            siteDir: ByteArray,
            runnerDir: ByteArray,
            cacertPath: ByteArray,
        ): ByteArray?

        @JvmStatic
        private external fun nativeCall(
            siteKey: ByteArray,
            scriptPath: ByteArray,
            extJson: ByteArray,
            proxyBase: ByteArray,
            methodName: ByteArray,
            argsJson: ByteArray,
        ): ByteArray?

        @JvmStatic
        private external fun nativeProxy(siteKey: ByteArray, paramsJson: ByteArray): ByteArray?

        @JvmStatic
        private external fun nativeRelease(siteKey: ByteArray)

        @JvmStatic
        fun eligible(s: Cms.Site?): Boolean {
            if (s == null || s.type != 3) return false
            if (s.api == "csp_LocalPython" && s.ext is String) return true
            val api = s.api ?: return false
            if ((api.startsWith("py_") || (api.startsWith("csp_") && s.jar.isNullOrBlank())) && s.ext is String) {
                val extClean = QUERY_OR_HASH_RX.split((s.ext as String).trim(), 2)[0].lowercase(Locale.ROOT)
                if (extClean.endsWith(".py")) return true
            }
            if (Cms.isHttp(api) || api.startsWith("file://")) {
                val apiClean = QUERY_OR_HASH_RX.split(api, 2)[0].lowercase(Locale.ROOT)
                if (apiClean.endsWith(".py")) return true
            }
            return false
        }

        @JvmStatic
        fun isAvailable(): Boolean {
            nativeAvailable?.let { return it }
            synchronized(INIT_LOCK) {
                nativeAvailable?.let { return it }
                val loaded = try {
                    System.loadLibrary("python3.11")
                    System.loadLibrary("kino_python")
                    true
                } catch (_: Throwable) {
                    false
                }
                nativeAvailable = loaded
                return loaded
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun proxyFor(params: Map<String, String>): Array<Any>? {
            val key = params["siteKey"] ?: params["site"] ?: return null
            val engine = ACTIVE[key] ?: return null
            return if (engine.closed) null else engine.proxy(params)
        }

        @Throws(IOException::class)
        private fun ensureRuntimeReady(app: Application) {
            if (runtimeReady) return
            synchronized(INIT_LOCK) {
                if (runtimeReady) return
                val root = File(app.filesDir, "python311")
                val versionFile = File(root, ".version")
                val expectedVer = readAssetUtf8(app, "python-native/runtime-version.txt").trim()
                val installedVer = if (versionFile.isFile) readFileUtf8(versionFile).trim() else ""

                val stdlibZip = File(root, "stdlib-pyc.zip")
                val siteDir = File(root, "site-packages")
                val dynloadDir = File(root, "lib-dynload")
                val runnerDir = File(root, "runner")
                val cacert = File(siteDir, "certifi/cacert.pem")

                if (expectedVer != installedVer ||
                    !stdlibZip.isFile ||
                    !cacert.isFile ||
                    !File(runnerDir, "android_runner.py").isFile
                ) {
                    deleteTree(root)
                    root.mkdirs()
                    copyAsset(app, "python-native/stdlib-pyc.zip", stdlibZip)
                    unzipAsset(app, "python-native/site-packages.zip", siteDir)
                    val abi = pickDynloadAbi(app)
                    unzipAsset(app, "python-native/lib-dynload-$abi.zip", dynloadDir)
                    copyAsset(app, "python-native/android_runner.py", File(runnerDir, "android_runner.py"))
                    copyAsset(app, "python-native/base/spider.py", File(runnerDir, "base/spider.py"))
                    val baseInit = File(runnerDir, "base/__init__.py")
                    if (!baseInit.exists()) writeAllBytes(baseInit, ByteArray(0))
                    writeAllBytes(versionFile, expectedVer.toByteArray(StandardCharsets.UTF_8))
                }

                val status = decodeEnvelope(
                    nativeInit(
                        utf8(root.absolutePath),
                        utf8(stdlibZip.absolutePath),
                        utf8(dynloadDir.absolutePath),
                        utf8(siteDir.absolutePath),
                        utf8(runnerDir.absolutePath),
                        utf8(cacert.absolutePath),
                    ),
                )
                if (!status.optBoolean("ok", false)) {
                    throw IOException("内置 Python 初始化失败：${status.optString("error", "unknown")}")
                }
                runtimeReady = true
            }
        }

        @JvmStatic
        fun selectDynloadAbi(
            supportedAbis: Array<String>?,
            process64Bit: Boolean,
            hasArm64Asset: Boolean,
            hasArm32Asset: Boolean,
        ): String {
            if (process64Bit && hasArm64Asset) return "arm64-v8a"
            if (!process64Bit && hasArm32Asset) return "armeabi-v7a"
            if (supportedAbis != null) {
                for (abi in supportedAbis) {
                    if (abi == "arm64-v8a" && process64Bit && hasArm64Asset) return "arm64-v8a"
                    if (abi == "armeabi-v7a" && !process64Bit && hasArm32Asset) return "armeabi-v7a"
                }
            }
            return if (process64Bit) "arm64-v8a" else "armeabi-v7a"
        }

        private fun pickDynloadAbi(app: Application): String = selectDynloadAbi(
            Build.SUPPORTED_ABIS,
            CspEngine.isCurrentProcess64Bit(),
            hasAsset(app, "python-native/lib-dynload-arm64-v8a.zip"),
            hasAsset(app, "python-native/lib-dynload-armeabi-v7a.zip"),
        )

        private fun hasAsset(app: Application, path: String): Boolean = try {
            app.assets.open(path).use { true }
        } catch (_: IOException) {
            false
        }

        @Throws(Exception::class)
        private fun resolveScriptFile(app: Application, s: Cms.Site): String {
            val extStr = s.ext as? String
            val pyAlias = s.api?.startsWith("py_") == true &&
                extStr != null &&
                QUERY_OR_HASH_RX.split(extStr.trim(), 2)[0].lowercase(Locale.ROOT).endsWith(".py")
            if ((s.api == "csp_LocalPython" || pyAlias) && extStr != null) {
                val trimmed = extStr.trim()
                val local = localScriptFile(trimmed)
                if (local.isFile) return local.absolutePath
                if (Cms.isHttp(trimmed)) return fetchRemoteScript(app, s.key, trimmed, s.headers)
            }
            if (s.api?.startsWith("file://") == true) {
                val local = localScriptFile(s.api)
                if (local.isFile) return local.absolutePath
            }
            if (Cms.isHttp(s.api)) return fetchRemoteScript(app, s.key, s.api, s.headers)
            throw IOException("无法定位 Python 爬虫脚本地址")
        }

        @JvmStatic
        fun localScriptFile(path: String): File {
            if (!path.startsWith("file://")) return File(path)
            return try {
                File(URI(path))
            } catch (_: URISyntaxException) {
                File(path.substring("file://".length))
            }
        }

        @Throws(Exception::class)
        private fun fetchRemoteScript(
            app: Application,
            siteKey: String,
            url: String,
            headers: Map<String, String>?,
        ): String {
            val code = Cms.fetch(url, headers)
            if (code.isNullOrBlank()) throw IOException("Python 爬虫脚本内容为空")
            val dir = File(app.cacheDir, "python-spiders/${sha16("$siteKey:$url")}")
            dir.mkdirs()
            val out = File(dir, "spider.py")
            writeAllBytes(out, code.toByteArray(StandardCharsets.UTF_8))
            return out.absolutePath
        }

        private fun utf8(text: String?): ByteArray = text.orEmpty().toByteArray(StandardCharsets.UTF_8)

        @Throws(IOException::class)
        private fun decodeEnvelope(raw: ByteArray?): JSONObject {
            if (raw == null || raw.isEmpty()) throw IOException("Empty native Python response")
            return try {
                JSONObject(String(raw, StandardCharsets.UTF_8))
            } catch (e: Exception) {
                throw IOException("Malformed native Python response", e)
            }
        }

        @Throws(IOException::class)
        private fun readAssetUtf8(app: Application, path: String): String =
            app.assets.open(path).use { input ->
                val out = ByteArrayOutputStream(256)
                val buf = ByteArray(1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }

        @Throws(IOException::class)
        private fun readFileUtf8(file: File): String =
            FileInputStream(file).use { input ->
                val out = ByteArrayOutputStream(256)
                val buf = ByteArray(1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }

        @Throws(IOException::class)
        private fun copyAsset(app: Application, assetPath: String, dst: File) {
            dst.parentFile?.mkdirs()
            app.assets.open(assetPath).use { input ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun unzipAsset(app: Application, assetPath: String, dstDir: File) {
            dstDir.mkdirs()
            val rootPrefix = dstDir.canonicalPath + File.separator
            app.assets.open(assetPath).use { input ->
                ZipInputStream(input).use { zis ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val target = File(dstDir, entry.name)
                        if (!target.canonicalPath.startsWith(rootPrefix)) {
                            throw IOException("Unsafe zip entry: ${entry.name}")
                        }
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n < 0) break
                                fos.write(buf, 0, n)
                            }
                        }
                        zis.closeEntry()
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun writeAllBytes(dst: File, data: ByteArray) {
            dst.parentFile?.mkdirs()
            FileOutputStream(dst).use { it.write(data) }
        }

        private fun deleteTree(file: File?) {
            if (file == null || !file.exists()) return
            if (file.isDirectory) file.listFiles()?.forEach { deleteTree(it) }
            file.delete()
        }

        private fun sha16(input: String): String = try {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
            buildString(16) {
                for (i in 0 until 8) append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
            }
        } catch (_: Exception) {
            Integer.toHexString(input.hashCode())
        }
    }
}
