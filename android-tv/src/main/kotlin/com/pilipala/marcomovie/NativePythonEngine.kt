// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Application
import android.os.Build
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.zip.ZipInputStream

/**
 * Built-in native CPython 3.11 source engine using `libmarco_python.so` + `libpython3.11.so`.
 * Supports full Python 3.11 syntax, stdlib, requests, SSL/TLS with certifi CA roots, pure-Python
 * AES/Crypto, and HTML/XPath/BeautifulSoup spiders.
 */
class NativePythonEngine @Throws(Exception::class) constructor(
    application: Application,
    config: Cms.Config,
    selected: Cms.Site
) : SourceEngine {

    private val app: Application
    private val site: Cms.Site
    private val proxyKey: String = UUID.randomUUID().toString().replace("-", "")
    private val instanceKey: String
    private val scriptPath: String
    private val extString: String
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "movie-native-python").apply { isDaemon = true }
    }

    @Volatile
    private var closed = false

    @Volatile
    private var hungUntilMs = 0L

    init {
        if (!isAvailable()) {
            throw IOException("设备未加载内置 CPython 3.11 运行时")
        }
        this.app = application
        this.site = selected
        this.instanceKey = "${selected.key}:${proxyKey.substring(0, 8)}"
        ensureRuntimeInitialized(application)
        this.scriptPath = materializeScript(application, selected)
        val ext = NetdiskCookieSync.approvedExt(app, config, site)
        this.extString = if ("csp_LocalPython" == site.api || ext == null) "" else ext.toString()
        LocalProxy.nativePythonProxy = LocalProxy.ScriptResolver { params -> proxyFor(params)?.let { arr -> arrayOfNulls<Any>(arr.size).also { System.arraycopy(arr, 0, it, 0, arr.size) } } }
        ACTIVE[proxyKey] = this
        try {
            callPython("init", JSONArray())
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    private fun proxyBaseUrl(): String {
        var base = "${LocalProxy.address()}/proxy?do=py&siteKey=$proxyKey"
        val token = ProxyAddress.token
        if (!token.isNullOrEmpty()) {
            base += "&_mm_token=$token"
        }
        return base
    }

    @Throws(Exception::class)
    private fun callPython(method: String, args: JSONArray): String {
        val timeoutMs = if ("init" == method) INIT_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
        return runBounded(timeoutMs) {
            val raw = nativeCall(
                utf8(instanceKey),
                utf8(scriptPath),
                utf8(extString),
                utf8(proxyBaseUrl()),
                utf8(method),
                utf8(args.toString())
            )
            val env = parseEnvelope(raw)
            if (!env.optBoolean("ok", false)) {
                throw IOException("Python 源执行失败：${env.optString("error", "unknown")}")
            }
            env.optString("data", "{}")
        }
    }

    @Throws(Exception::class)
    private fun <T> runBounded(task: Callable<T>): T = runBounded(DEFAULT_TIMEOUT_MS, task)

    @Throws(Exception::class)
    private fun <T> runBounded(timeoutMs: Long, task: Callable<T>): T {
        if (closed) throw IOException("Python 来源已关闭")
        val now = System.currentTimeMillis()
        if (hungUntilMs > now) {
            throw IOException("Python 片源上次响应超时，正在冷却中，请稍后重试或切换其他源")
        }
        val future = executor.submit(task)
        return try {
            val res = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            hungUntilMs = 0L
            res
        } catch (te: TimeoutException) {
            hungUntilMs = System.currentTimeMillis() + HUNG_COOLDOWN_MS
            future.cancel(true)
            throw IOException("Python 片源响应超时，请稍后重试或切换其他源", te)
        } catch (e: Exception) {
            future.cancel(true)
            val cause = e.cause
            if (cause is Exception) throw cause
            throw IOException("Python 来源调用超时或中断", e)
        }
    }

    @Throws(Exception::class)
    override fun home(): String = callPython("homeContent", JSONArray().put(true))

    @Throws(Exception::class)
    override fun homeVideos(): String = callPython("homeVideoContent", JSONArray())

    @Throws(Exception::class)
    override fun category(categoryId: String?, page: Int): String = category(categoryId, page, null)

    @Throws(Exception::class)
    override fun category(
        categoryId: String?,
        page: Int,
        filters: Map<String, String>?
    ): String {
        val ext = if (filters == null) JSONObject() else JSONObject(filters)
        val args = JSONArray()
            .put(categoryId ?: "")
            .put(page.toString())
            .put(!filters.isNullOrEmpty())
            .put(ext)
        return callPython("categoryContent", args)
    }

    @Throws(Exception::class)
    override fun detail(videoId: String?): String {
        val ids = JSONArray().put(videoId ?: "")
        return callPython("detailContent", JSONArray().put(ids))
    }

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String {
        val args = JSONArray().put(keyword ?: "").put(false).put(page.toString())
        return callPython("searchContent", args)
    }

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String {
        val args = JSONArray().put(flag ?: "").put(id ?: "").put(JSONArray())
        return callPython("playerContent", args)
    }

    @Throws(Exception::class)
    override fun action(action: String?): String =
        callPython("action", JSONArray().put(action ?: ""))

    @Throws(Exception::class)
    internal fun proxy(params: Map<String, String>): Array<Any> = runBounded {
        val raw = nativeProxy(utf8(instanceKey), utf8(JSONObject(params).toString()))
        val env = parseEnvelope(raw)
        if (!env.optBoolean("ok", false)) {
            throw IOException("Python localProxy 失败：${env.optString("error", "unknown")}")
        }
        val code = env.optInt("code", 200)
        val mime = env.optString("mime", "application/octet-stream")
        val body = Base64.decode(env.optString("body_b64", ""), Base64.DEFAULT)
        val headers = LinkedHashMap<String, String>()
        val hdrs = env.optJSONObject("headers")
        if (hdrs != null) {
            val keys = hdrs.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headers[k] = hdrs.optString(k, "")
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
            val keyToRelease = instanceKey
            try {
                executor.execute {
                    try {
                        nativeRelease(utf8(keyToRelease))
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
            }
        }
        executor.shutdown()
    }

    companion object {
        private val RX_QUERY_OR_HASH: Pattern = Pattern.compile("[?#]")
        private const val INIT_TIMEOUT_MS = 18000L
        private const val DEFAULT_TIMEOUT_MS = 28000L
        private const val HUNG_COOLDOWN_MS = 8000L

        private val ACTIVE = ConcurrentHashMap<String, NativePythonEngine>()
        private val INIT_LOCK = Any()

        @Volatile
        private var nativeAvailable: Boolean? = null

        @Volatile
        private var runtimeReady = false

        @JvmStatic
        private external fun nativeInit(
            homeDir: ByteArray,
            stdlibZip: ByteArray,
            dynloadDir: ByteArray,
            siteDir: ByteArray,
            runnerDir: ByteArray,
            cacertPath: ByteArray
        ): ByteArray?

        @JvmStatic
        private external fun nativeCall(
            siteKey: ByteArray,
            scriptPath: ByteArray,
            extJson: ByteArray,
            proxyBase: ByteArray,
            methodName: ByteArray,
            argsJson: ByteArray
        ): ByteArray?

        @JvmStatic
        private external fun nativeProxy(
            siteKey: ByteArray,
            paramsJson: ByteArray
        ): ByteArray?

        @JvmStatic
        private external fun nativeRelease(siteKey: ByteArray)

        @JvmStatic
        fun eligible(s: Cms.Site?): Boolean {
            if (s == null || s.type != 3) return false
            if ("csp_LocalPython" == s.api && s.ext is String) return true
            if (s.api != null
                && (s.api.startsWith("py_")
                    || (s.api.startsWith("csp_") && s.jar.isNullOrBlank()))
                && s.ext is String
            ) {
                val cleanExt = RX_QUERY_OR_HASH.split((s.ext as String).trim(), 2)[0]
                    .lowercase(Locale.ROOT)
                if (cleanExt.endsWith(".py")) return true
            }
            if (s.api != null && (Cms.isHttp(s.api) || s.api.startsWith("file://"))) {
                val clean = RX_QUERY_OR_HASH.split(s.api, 2)[0].lowercase(Locale.ROOT)
                if (clean.endsWith(".py")) return true
            }
            return false
        }

        @JvmStatic
        fun isAvailable(): Boolean {
            nativeAvailable?.let { return it }
            synchronized(INIT_LOCK) {
                nativeAvailable?.let { return it }
                val ok = try {
                    System.loadLibrary("python3.11")
                    System.loadLibrary("marco_python")
                    true
                } catch (_: Throwable) {
                    false
                }
                nativeAvailable = ok
                return ok
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun proxyFor(params: Map<String, String>): Array<Any>? {
            val key = params["siteKey"] ?: params["site"] ?: return null
            val engine = ACTIVE[key]
            if (engine == null || engine.closed) return null
            return engine.proxy(params)
        }

        @Throws(IOException::class)
        private fun ensureRuntimeInitialized(app: Application) {
            if (runtimeReady) return
            synchronized(INIT_LOCK) {
                if (runtimeReady) return
                val root = File(app.filesDir, "python311")
                val versionFile = File(root, ".version")
                val expectedVersion = readAssetText(app, "python-native/runtime-version.txt").trim()
                val currentVersion = if (versionFile.isFile) readFileText(versionFile).trim() else ""

                val stdlibZip = File(root, "stdlib-pyc.zip")
                val siteDir = File(root, "site-packages")
                val dynloadDir = File(root, "lib-dynload")
                val runnerDir = File(root, "runner")
                val cacert = File(siteDir, "certifi/cacert.pem")

                if (expectedVersion != currentVersion
                    || !stdlibZip.isFile
                    || !cacert.isFile
                    || !File(runnerDir, "android_runner.py").isFile
                ) {
                    deleteRecursive(root)
                    root.mkdirs()
                    copyAssetToFile(app, "python-native/stdlib-pyc.zip", stdlibZip)
                    extractAssetZip(app, "python-native/site-packages.zip", siteDir)
                    val abi = chooseDynloadAbi(app)
                    extractAssetZip(app, "python-native/lib-dynload-$abi.zip", dynloadDir)
                    copyAssetToFile(
                        app,
                        "python-native/android_runner.py",
                        File(runnerDir, "android_runner.py")
                    )
                    copyAssetToFile(
                        app,
                        "python-native/base/spider.py",
                        File(runnerDir, "base/spider.py")
                    )
                    val baseInit = File(runnerDir, "base/__init__.py")
                    if (!baseInit.exists()) {
                        baseInit.parentFile?.mkdirs()
                        writeBytes(baseInit, ByteArray(0))
                    }
                    writeBytes(versionFile, expectedVersion.toByteArray(StandardCharsets.UTF_8))
                }

                val initResultBytes = nativeInit(
                    utf8(root.absolutePath),
                    utf8(stdlibZip.absolutePath),
                    utf8(dynloadDir.absolutePath),
                    utf8(siteDir.absolutePath),
                    utf8(runnerDir.absolutePath),
                    utf8(cacert.absolutePath)
                )
                val status = parseEnvelope(initResultBytes)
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
            hasArm32Asset: Boolean
        ): String {
            // Always match the running process bitness (Process.is64Bit()), never a 64-bit SoC's
            // Build.SUPPORTED_ABIS when running a 32-bit APK, to avoid dlopen/SIGABRT mismatches.
            if (process64Bit) {
                if (hasArm64Asset) return "arm64-v8a"
            } else {
                if (hasArm32Asset) return "armeabi-v7a"
            }
            if (supportedAbis != null) {
                for (abi in supportedAbis) {
                    if ("arm64-v8a" == abi && process64Bit && hasArm64Asset) return "arm64-v8a"
                    if ("armeabi-v7a" == abi && !process64Bit && hasArm32Asset) return "armeabi-v7a"
                }
            }
            return if (process64Bit) "arm64-v8a" else "armeabi-v7a"
        }

        private fun chooseDynloadAbi(app: Application): String = selectDynloadAbi(
            Build.SUPPORTED_ABIS,
            CspEngine.isCurrentProcess64Bit(),
            assetExists(app, "python-native/lib-dynload-arm64-v8a.zip"),
            assetExists(app, "python-native/lib-dynload-armeabi-v7a.zip")
        )

        private fun assetExists(app: Application, path: String): Boolean =
            try {
                app.assets.open(path).use { true }
            } catch (_: IOException) {
                false
            }

        @Throws(Exception::class)
        private fun materializeScript(app: Application, s: Cms.Site): String {
            val extStr = s.ext as? String
            val pyAliasWithExtScript = s.api != null
                && s.api.startsWith("py_")
                && extStr != null
                && RX_QUERY_OR_HASH.split(extStr.trim(), 2)[0]
                    .lowercase(Locale.ROOT)
                    .endsWith(".py")
            if (("csp_LocalPython" == s.api || pyAliasWithExtScript) && extStr != null) {
                val extPath = extStr.trim()
                val local = localScriptFile(extPath)
                if (local.isFile) return local.absolutePath
                if (Cms.isHttp(extPath)) {
                    return downloadScript(app, s.key, extPath, s.headers)
                }
            }
            if (s.api != null && s.api.startsWith("file://")) {
                val local = localScriptFile(s.api)
                if (local.isFile) return local.absolutePath
            }
            if (Cms.isHttp(s.api)) {
                return downloadScript(app, s.key, s.api, s.headers)
            }
            throw IOException("无法定位 Python 爬虫脚本地址")
        }

        @JvmStatic
        fun localScriptFile(path: String): File {
            if (!path.startsWith("file://")) return File(path)
            return try {
                File(URI(path))
            } catch (_: URISyntaxException) {
                // Older local subscriptions sometimes stored unescaped spaces in an absolute path.
                File(path.substring("file://".length))
            }
        }

        @Throws(Exception::class)
        private fun downloadScript(
            app: Application,
            siteKey: String,
            url: String,
            headers: Map<String, String>?
        ): String {
            val code = Cms.fetch(url, headers)
            if (code.isNullOrBlank()) {
                throw IOException("Python 爬虫脚本内容为空")
            }
            val dir = File(app.cacheDir, "python-spiders/${sha16("$siteKey:$url")}")
            dir.mkdirs()
            val target = File(dir, "spider.py")
            writeBytes(target, code.toByteArray(StandardCharsets.UTF_8))
            return target.absolutePath
        }

        private fun utf8(text: String?): ByteArray =
            (text ?: "").toByteArray(StandardCharsets.UTF_8)

        @Throws(IOException::class)
        private fun parseEnvelope(raw: ByteArray?): JSONObject {
            if (raw == null || raw.isEmpty()) {
                throw IOException("Empty native Python response")
            }
            return try {
                JSONObject(String(raw, StandardCharsets.UTF_8))
            } catch (e: Exception) {
                throw IOException("Malformed native Python response", e)
            }
        }

        @Throws(IOException::class)
        private fun readAssetText(app: Application, assetPath: String): String =
            app.assets.open(assetPath).use { input ->
                val out = ByteArrayOutputStream(256)
                val buf = ByteArray(1024)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }

        @Throws(IOException::class)
        private fun readFileText(file: File): String =
            FileInputStream(file).use { input ->
                val out = ByteArrayOutputStream(256)
                val buf = ByteArray(1024)
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }

        @Throws(IOException::class)
        private fun copyAssetToFile(app: Application, assetPath: String, dst: File) {
            dst.parentFile?.mkdirs()
            app.assets.open(assetPath).use { input ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        out.write(buf, 0, n)
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun extractAssetZip(app: Application, assetPath: String, dstDir: File) {
            dstDir.mkdirs()
            val canonicalRoot = dstDir.canonicalPath + File.separator
            app.assets.open(assetPath).use { input ->
                ZipInputStream(input).use { zis ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val entry = zis.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val outFile = File(dstDir, entry.name)
                        if (!outFile.canonicalPath.startsWith(canonicalRoot)) {
                            throw IOException("Unsafe zip entry: ${entry.name}")
                        }
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            while (true) {
                                val n = zis.read(buf)
                                if (n == -1) break
                                fos.write(buf, 0, n)
                            }
                        }
                        zis.closeEntry()
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun writeBytes(dst: File, data: ByteArray) {
            dst.parentFile?.mkdirs()
            FileOutputStream(dst).use { it.write(data) }
        }

        private fun deleteRecursive(file: File?) {
            if (file == null || !file.exists()) return
            if (file.isDirectory) {
                file.listFiles()?.forEach { deleteRecursive(it) }
            }
            file.delete()
        }

        private fun sha16(input: String): String {
            return try {
                val md = MessageDigest.getInstance("SHA-256")
                val digest = md.digest(input.toByteArray(StandardCharsets.UTF_8))
                val sb = StringBuilder(16)
                for (i in 0 until 8) {
                    sb.append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
                }
                sb.toString()
            } catch (_: Exception) {
                Integer.toHexString(input.hashCode())
            }
        }
    }
}
