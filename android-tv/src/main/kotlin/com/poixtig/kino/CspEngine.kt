/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino
import com.poixtig.kino.danmu.DanmuOwnership

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.widget.Toast
import com.github.catvod.crawler.Spider
import com.github.catvod.crawler.SpiderApi
import com.poixtig.kino.core.KinoSourceResilience
import dalvik.system.BaseDexClassLoader
import dalvik.system.DexClassLoader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.SequenceInputStream
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Experimental ordinary CSP host. Never unwraps, patches, or bypasses plugin protection. */
class CspEngine @Throws(Exception::class) constructor(
    application: Application,
    config: Cms.Config,
    selected: Cms.Site,
) : SourceEngine {

    class PluginApplication(@JvmField val base: Application) : Application() {
        init {
            attachBaseContext(base)
        }

        override fun getApplicationContext(): Context = this

        override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
            base.registerActivityLifecycleCallbacks(callback)
        }

        override fun unregisterActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks) {
            base.unregisterActivityLifecycleCallbacks(callback)
        }

        override fun registerComponentCallbacks(callback: ComponentCallbacks) {
            base.registerComponentCallbacks(callback)
        }

        override fun unregisterComponentCallbacks(callback: ComponentCallbacks) {
            base.unregisterComponentCallbacks(callback)
        }

        override fun checkSelfPermission(permission: String): Int {
            if (isStoragePermission(permission) && hasGrantedAllFilesAccess()) {
                return PackageManager.PERMISSION_GRANTED
            }
            return base.checkSelfPermission(permission)
        }

        override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
            if (isStoragePermission(permission) && hasGrantedAllFilesAccess()) {
                return PackageManager.PERMISSION_GRANTED
            }
            return base.checkPermission(permission, pid, uid)
        }
    }

    class EngineException(message: String?, t: Throwable?) : Exception(message, t)

    private fun interface Call {
        @Throws(Exception::class)
        fun run(): String?
    }

    private class VerifiedArtifact(file: File, val sha256: String, val md5: String) {
        val path: String = file.absolutePath
        val length: Long = file.length()
        val lastModified: Long = file.lastModified()

        fun matches(file: File, expectedSha: String, expectedMd5: String): Boolean =
            file.exists()
                && path == file.absolutePath
                && length == file.length()
                && lastModified == file.lastModified()
                && sha256 == expectedSha
                && (expectedMd5.isEmpty() || expectedMd5 == md5)
    }

    @JvmField val app: Application
    @JvmField val site: Cms.Site
    @JvmField val spider: Spider
    @JvmField val pluginLock: Any
    @JvmField val pluginSha256: String
    @JvmField val pluginArtifact: File
    @JvmField val verifiedPanAccountStore: Boolean
    @Volatile private var homeWarmed = false

    init {
        app = wrapPluginApplication(application) ?: application
        site = selected
        if (!eligible(selected)) throw IOException("此来源不是实验 CSP JAR 接口支持的 csp_ 站点")
        try {
            var primaryJar = selected.primaryJar(config)
            val ownerDefault = selected.defaultJar(config)
            val requestedJar = primaryJar
            var artifact =
                try {
                    obtain(application, primaryJar)
                } catch (firstError: Exception) {
                    if (ownerDefault.isEmpty() || ownerDefault == primaryJar) {
                        throw firstError
                    }
                    primaryJar = ownerDefault
                    obtain(application, ownerDefault)
                }
            var resolvedSha = verifiedShaForFile(artifact) ?: digest(artifact, "SHA-256")
            var loader = loader(app, artifact, resolvedSha)
            loader.getResourceAsStream("classes.dex").use { resource ->
                if (resource == null && Cms.isHttp(primaryJar.split(";", limit = 2)[0])) {
                    // Only a missing loader resource warrants refreshing a downloaded artifact.
                    evictCachedArtifact(application, primaryJar, artifact, resolvedSha)
                    artifact = obtain(application, primaryJar)
                    resolvedSha = digest(artifact, "SHA-256")
                    loader = loader(app, artifact, resolvedSha)
                    loader.getResourceAsStream("classes.dex").use { refreshed ->
                        if (refreshed == null) throw IOException("插件类加载器无法读取原始资源")
                    }
                } else if (resource == null) {
                    throw IOException("插件类加载器无法读取原始资源")
                }
            }
            pluginSha256 = resolvedSha
            pluginArtifact = artifact
            pluginLock = Any()
            val className = "com.github.catvod.spider." + site.api.substring(4)
            val caller = Thread.currentThread()
            val previous = caller.contextClassLoader
            caller.contextClassLoader = loader
            var verifiedPan = false
            try {
                val candidate =
                    try {
                        loader.loadClass(className).getDeclaredConstructor().newInstance()
                    } catch (linkErr: Throwable) {
                        val isMissingDep =
                            linkErr is NoClassDefFoundError ||
                                linkErr is ClassNotFoundException ||
                                linkErr is LinkageError
                        if (isMissingDep && ownerDefault.isNotEmpty() && ownerDefault != primaryJar) {
                            val defaultArtifact = obtain(application, ownerDefault)
                            val defaultSha = verifiedShaForFile(defaultArtifact) ?: digest(defaultArtifact, "SHA-256")
                            val combinedKey = "${resolvedSha}_${defaultSha}"
                            val chainedLoader =
                                loaderWithExtraPath(
                                    app,
                                    artifact,
                                    defaultArtifact,
                                    combinedKey,
                                )
                            loader = chainedLoader
                            caller.contextClassLoader = chainedLoader
                            try {
                                chainedLoader.loadClass(className).getDeclaredConstructor().newInstance()
                            } catch (_: Throwable) {
                                val fallbackLoader = loader(app, defaultArtifact, defaultSha)
                                loader = fallbackLoader
                                resolvedSha = defaultSha
                                artifact = defaultArtifact
                                primaryJar = ownerDefault
                                caller.contextClassLoader = fallbackLoader
                                fallbackLoader.loadClass(className).getDeclaredConstructor().newInstance()
                            }
                        } else {
                            throw linkErr
                        }
                    }
                if (candidate !is Spider) throw IOException("插件父接口与当前宿主不兼容")
                spider = candidate
                spider.siteKey = site.key ?: ""
                synchronized(pluginLock) {
                    try {
                        spider.initApi(SpiderApi())
                    } catch (_: Throwable) {
                    }
                    val usingRequestedJar = primaryJar == requestedJar
                    var ext: Any? =
                        if (usingRequestedJar) {
                            NetdiskCookieSync.approvedExt(app, config, site)
                        } else {
                            site.ext
                        }
                    verifiedPan =
                        usingRequestedJar
                            && "767edff08eb9cd63c69e3a82059cd5b4cbed082d5aa377370c9f857fe00de6dd" ==
                                pluginSha256
                    // This Pan implementation fetches each provider field as a URL during init.
                    if (verifiedPan) {
                        var parent: Class<*>? = candidate.javaClass
                        while (parent != null) {
                            if ("com.github.catvod.spider.Pan" == parent.name) {
                                ext =
                                    NetdiskCookieSync.panFileExt(
                                        app,
                                        site.ext,
                                        NetdiskCookieSync.approvedCredentials(app, config, site),
                                    )
                                break
                            }
                            parent = parent.superclass
                        }
                    }
                    spider.init(app, ext?.toString() ?: "")
                }
            } finally {
                caller.contextClassLoader = previous
            }
            verifiedPanAccountStore = verifiedPan
            activeJarDeclaration = primaryJar
            activeProxyLoader = loader
            collectPluginLoaders(loader, spider)
            syncPluginProxyPort(loader, ProxyAddress.port)
            syncPluginActivity(loader, MainActivity.activeActivity)
            diagnostic("loaded", className, null)
        } catch (error: Throwable) {
            val cause = unwrap(error)
            if (!isCancellationSearchError(cause, RequestScope.current())) {
                diagnostic("load_failed", site.api, cause)
            }
            val detail = safePluginErrorDetail(cause)
            throw EngineException(
                "扩展引擎初始化失败：${cause.javaClass.simpleName}" +
                    (if (detail.isEmpty()) "" else "（$detail）") +
                    "。此来源尚未验证兼容。",
                cause,
            )
        }
    }

    @Throws(Exception::class)
    private fun call(operation: String, c: Call, cmsObject: Boolean = true): String {
        synchronized(pluginLock) {
            try {
                if (Thread.currentThread().isInterrupted || RequestScope.current()?.cancelled == true) {
                    throw InterruptedIOException("请求已取消")
                }
                syncAllPluginActivities(MainActivity.activeActivity)
                var result = c.run()
                var trimmed = (result ?: "").trim().removePrefix("\uFEFF").trim()
                if (trimmed.isEmpty()) {
                    throw IOException("插件返回空结果")
                }
                if (trimmed.startsWith("<")
                    || trimmed.regionMatches(0, "<!doctype", 0, 9, ignoreCase = true)
                ) {
                    throw IOException("站点返回了网页而非数据，可能被拦截或已失效")
                }
                if (cmsObject) {
                    if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                        val firstBrace = trimmed.indexOf('{')
                        val lastBrace = trimmed.lastIndexOf('}')
                        if (firstBrace >= 0 && lastBrace > firstBrace) {
                            trimmed = trimmed.substring(firstBrace, lastBrace + 1)
                        } else {
                            throw IOException("站点返回空数据或非 JSON 数据")
                        }
                    }
                    try {
                        JSONObject(trimmed)
                    } catch (je: JSONException) {
                        throw IOException("站点返回 JSON 格式损坏", je)
                    }
                    result = trimmed
                }
                diagnostic("${operation}_ok", site.api, null)
                return result ?: trimmed
            } catch (t: Throwable) {
                val error = unwrap(t)
                if (!isCancellationSearchError(error, RequestScope.current())) {
                    diagnostic("${operation}_failed", site.api, error)
                }
                throw EngineException(
                    "扩展来源请求失败：${error.javaClass.simpleName}。请检查来源或稍后重试。",
                    error,
                )
            }
        }
    }

    private fun ensureConfigHomeWarmed() {
        if (homeWarmed || !SourceController.isConfigOrNetdiskSite(site)) return
        homeWarmed = true
        try {
            spider.homeContent(true)
        } catch (_: Throwable) {
        }
    }

    @Throws(Exception::class)
    override fun home(): String {
        val res = call("home", { spider.homeContent(true) })
        homeWarmed = true
        return res
    }

    @Throws(Exception::class)
    override fun homeVideos(): String =
        call(
            "recommendations",
            {
                val raw = spider.homeVideoContent()
                if (raw.isNullOrBlank()) "{\"list\":[]}" else raw
            },
        )

    @Throws(Exception::class)
    override fun liveContent(url: String?): String =
        call("live", { spider.liveContent(url) }, cmsObject = false)

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String =
        category(id, page, Collections.emptyMap())

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String {
        val values = HashMap(filters ?: Collections.emptyMap())
        return call("category", { spider.categoryContent(id, page.toString(), true, values) })
    }

    @Throws(Exception::class)
    private fun requestSpiderDetail(id: String?): String? {
        // Some JARs consume or rewrite this list while resolving folders and detail actions.
        val ids = ArrayList<String>(1)
        ids.add(id ?: "")
        return spider.detailContent(ids)
    }

    @Throws(Exception::class)
    override fun detail(id: String?): String =
        call(
            "detail",
            {
                val spiderLoader = spider.javaClass.classLoader
                if (spiderLoader is DexClassLoader) {
                    activeProxyLoader = spiderLoader
                }
                initPluginProxy(spiderLoader)
                try {
                    requestSpiderDetail(id)
                } catch (t: Throwable) {
                    val cause = unwrap(t)
                    if (SourceController.isConfigOrNetdiskSite(site)
                        && cause.javaClass.simpleName.contains("JsonSyntax")
                    ) {
                        val act = spider.action(id)
                        if (act.isNullOrBlank()) "{\"list\":[]}" else act
                    } else if (t is OutOfMemoryError || cause is OutOfMemoryError) {
                        throw IOException("片源响应体积异常过大，已保护性中止")
                    } else if (t is Exception) {
                        throw t
                    } else {
                        throw RuntimeException(t)
                    }
                }
            },
        )

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String = search(keyword, page, false)

    @Throws(Exception::class)
    fun checkSearch(keyword: String?): String = search(keyword, 1, true)

    @Throws(Exception::class)
    private fun search(keyword: String?, page: Int, requireResponse: Boolean): String {
        val circuitKey = "${site.api.orEmpty()}|${site.key.orEmpty()}"
        if (!requireResponse && isSearchCircuitOpen(circuitKey)) {
            return "{\"list\":[]}"
        }
        return try {
            val out = call(
                "search",
                {
                var lastError: Throwable? = null
                var raw: String? = null
                if (page <= 1) {
                    var signatureUnsupported = false
                    try {
                        if (requireResponse
                            && spider.javaClass
                                .getMethod(
                                    "searchContent",
                                    String::class.java,
                                    Boolean::class.javaPrimitiveType,
                                )
                                .declaringClass == Spider::class.java
                        ) {
                            if (spider.javaClass
                                    .getMethod(
                                        "searchContent",
                                        String::class.java,
                                        Boolean::class.javaPrimitiveType,
                                        String::class.java,
                                    )
                                    .declaringClass == Spider::class.java
                            ) {
                                throw IOException("插件未提供搜索接口")
                            }
                            signatureUnsupported = true
                        } else {
                            raw = spider.searchContent(keyword, false)
                        }
                    } catch (unsupported: NoSuchMethodError) {
                        signatureUnsupported = true
                        lastError = unwrap(unsupported)
                    } catch (unsupported: UnsupportedOperationException) {
                        signatureUnsupported = true
                        lastError = unwrap(unsupported)
                    } catch (unsupported: AbstractMethodError) {
                        signatureUnsupported = true
                        lastError = unwrap(unsupported)
                    } catch (t: Throwable) {
                        lastError = unwrap(t)
                        if (lastError is NoSuchMethodException
                            || lastError is UnsupportedOperationException
                        ) {
                            signatureUnsupported = true
                        }
                    }
                    val canRetryThreeArg =
                        raw == null &&
                            lastError != null &&
                            lastError !is IOException &&
                            !isCancellationSearchError(lastError, RequestScope.current()) &&
                            try {
                                spider.javaClass.getMethod(
                                    "searchContent",
                                    String::class.java,
                                    Boolean::class.javaPrimitiveType,
                                    String::class.java,
                                ).declaringClass != Spider::class.java
                            } catch (_: Throwable) {
                                false
                            }
                    if (((signatureUnsupported || raw == null) && lastError == null)
                        || signatureUnsupported
                        || canRetryThreeArg
                    ) {
                        try {
                            val alt = spider.searchContent(keyword, false, "1")
                            if (!alt.isNullOrBlank()) {
                                raw = alt
                                lastError = null
                            }
                        } catch (t: Throwable) {
                            if (lastError == null) lastError = unwrap(t)
                        }
                    }
                } else {
                    try {
                        raw = spider.searchContent(keyword, false, page.toString())
                    } catch (t: Throwable) {
                        lastError = unwrap(t)
                    }
                }
                if (!raw.isNullOrBlank()) {
                    return@call raw
                }
                if (lastError != null) {
                    if (lastError is JSONException) {
                        val jm = lastError.message
                        if (jm != null
                            && (jm.contains("<!DOCTYPE")
                                || jm.contains("<html")
                                || jm.contains("End of input"))
                        ) {
                            if (!requireResponse) {
                                return@call "{\"list\":[]}"
                            }
                            throw IOException("站点返回了网页或空数据，可能被拦截或已失效", lastError)
                        }
                    }
                    if (lastError is Exception) throw lastError
                    throw IOException(lastError)
                }
                if (requireResponse) throw IOException("插件未返回搜索响应")
                "{\"list\":[]}"
            },
            )
            if (out.isNotBlank()) {
                recordSearchCircuitSuccess(circuitKey)
            }
            out
        } catch (t: Throwable) {
            if (!requireResponse) {
                recordSearchCircuitFailure(circuitKey, unwrap(t))
            }
            throw t
        }
    }

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        call(
            "player",
            {
                val spiderLoader = spider.javaClass.classLoader
                lastPlayerLoader = spiderLoader
                if (spiderLoader is DexClassLoader) {
                    activeProxyLoader = spiderLoader
                }
                initPluginProxy(spiderLoader)
                resolveSpiderPlayer(spider, flag, id)
            },
        )

    @Throws(Exception::class)
    override fun action(value: String?): String {
        synchronized(pluginLock) {
            return try {
                syncAllPluginActivities(MainActivity.activeActivity)
                ensureConfigHomeWarmed()
                spider.action(value) ?: ""
            } catch (error: Throwable) {
                val cause = unwrap(error)
                throw EngineException("来源交互失败：${cause.javaClass.simpleName}", cause)
            }
        }
    }

    override fun supportsCustomAction(): Boolean {
        return try {
            val apiLower = site.api?.lowercase(Locale.ROOT) ?: ""
            if (apiLower.contains("mydrive")
                || apiLower.contains("wexokconfig")
                || apiLower.contains("amns")
            ) {
                return true
            }
            if (apiLower.contains("panconfig") || apiLower.contains("wexconfig")) {
                return false
            }
            val target = unwrapSpiderDelegate(spider) ?: return false
            val m = target.javaClass.getMethod("action", String::class.java)
            val declaring = m.declaringClass
            if (declaring == Spider::class.java) return false
            val declName = declaring.name
            if (declName.endsWith("BaseSpiderGuard")) {
                val clsName = target.javaClass.name
                val innerName =
                    if (clsName.endsWith("Guard")) {
                        clsName.substring(0, clsName.length - 5)
                    } else {
                        clsName
                    }
                for (cl in collectPluginLoaders(target.javaClass.classLoader, spider)) {
                    try {
                        val innerCls = Class.forName(innerName, false, cl)
                        if (innerCls != target.javaClass) {
                            val im = innerCls.getMethod("action", String::class.java)
                            val idc = im.declaringClass
                            return idc != Spider::class.java && !idc.name.endsWith(".Spider")
                        }
                    } catch (_: Throwable) {
                    }
                }
                return true
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @Throws(Exception::class)
    override fun detailAction(id: String?): String {
        synchronized(pluginLock) {
            try {
                syncAllPluginActivities(MainActivity.activeActivity)
                ensureConfigHomeWarmed()
                val res = requestSpiderDetail(id)
                diagnostic("detail_action_ok", site.api, null)
                return res ?: ""
            } catch (error: Throwable) {
                try {
                    val fallback = spider.action(id)
                    diagnostic("detail_action_fallback_ok", site.api, null)
                    return fallback ?: ""
                } catch (_: Throwable) {
                }
                val cause = unwrap(error)
                diagnostic("detail_action_failed", site.api, cause)
                throw EngineException("来源交互失败：${cause.javaClass.simpleName}", cause)
            }
        }
    }

    override fun requiresExternalRuntime(): Boolean = true

    override fun close() {
        synchronized(pluginLock) {
            try {
                spider.destroy()
            } catch (e: Throwable) {
                AppLog.w("CspEngine", "destroy failed: ${site.api}", e)
            }
        }
    }

    fun diagnostic(state: String?, className: String?, error: Throwable?) {
        if (error != null) {
            val curScope = RequestScope.current()
            val cancelledIo =
                error is InterruptedIOException && curScope != null && curScope.cancelled
            if (!cancelledIo) {
                AppLog.w("CspEngine", "$state:$className", error)
            }
        }
        try {
            val j = JSONObject()
            j.put("state", state)
            j.put("class", className)
            j.put("error_type", if (error == null) JSONObject.NULL else error.javaClass.name)
            j.put("elapsed_ms", SystemClock.elapsedRealtime())
            if (error != null) {
                val stack = JSONArray()
                val elements = error.stackTrace
                for (i in 0 until min(8, elements.size)) {
                    stack.put("${elements[i].className}.${elements[i].methodName}")
                }
                j.put("frames", stack)
            }
            app.openFileOutput("csp-diagnostic.json", Context.MODE_PRIVATE).use { out ->
                out.write(j.toString(2).toByteArray(StandardCharsets.UTF_8))
            }
        } catch (_: Exception) {
        }
    }

    private class SearchCircuitState(
        @Volatile var consecutiveFailures: Int = 0,
        @Volatile var openUntilElapsedMs: Long = 0L,
        @Volatile var lastReason: String = "",
    )

    companion object {
        private const val CIRCUIT_FAST_COOLDOWN_MS = 300_000L
        private const val CIRCUIT_STD_COOLDOWN_MS = 120_000L
        private const val CIRCUIT_MAX_COOLDOWN_MS = 1_800_000L
        private const val CIRCUIT_STD_THRESHOLD = 2
        private val searchCircuits = ConcurrentHashMap<String, SearchCircuitState>()

        private fun isSearchCircuitOpen(circuitKey: String): Boolean {
            val state = searchCircuits[circuitKey] ?: return false
            val now = SystemClock.elapsedRealtime()
            if (state.openUntilElapsedMs > now) {
                return true
            }
            return false
        }

        private fun recordSearchCircuitSuccess(circuitKey: String) {
            val state = searchCircuits[circuitKey] ?: return
            synchronized(state) {
                state.consecutiveFailures = 0
                state.openUntilElapsedMs = 0L
                state.lastReason = ""
            }
        }

        private fun isFastTripSearchError(err: Throwable): Boolean {
            var cur: Throwable? = err
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur is ArrayIndexOutOfBoundsException ||
                    cur is IndexOutOfBoundsException ||
                    cur is NullPointerException ||
                    cur is NoClassDefFoundError ||
                    cur is ClassNotFoundException ||
                    cur is AbstractMethodError ||
                    cur is NoSuchMethodError ||
                    cur is IllegalStateException ||
                    cur is UnsatisfiedLinkError
                ) {
                    return true
                }
                val msg = cur.message.orEmpty()
                if (msg.contains("HTTP 403", ignoreCase = true) ||
                    (msg.contains("403") && msg.contains("鉴权")) ||
                    msg.contains("HTTP 401", ignoreCase = true) ||
                    msg.contains("HTTP 500", ignoreCase = true) ||
                    msg.contains("HTTP 502", ignoreCase = true) ||
                    msg.contains("HTTP 503", ignoreCase = true)
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }

        private fun isCancellationSearchError(err: Throwable, curScope: RequestScope?): Boolean {
            if (curScope != null && curScope.cancelled) return true
            if (Thread.currentThread().isInterrupted) return true
            var cur: Throwable? = err
            var depth = 0
            while (cur != null && depth < 4) {
                if (cur is InterruptedException || cur is InterruptedIOException) {
                    return true
                }
                val msg = cur.message.orEmpty()
                if (msg.contains("InterruptedException") || msg.contains("InterruptedIOException")) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }

        private fun recordSearchCircuitFailure(circuitKey: String, err: Throwable) {
            val curScope = RequestScope.current()
            if (isCancellationSearchError(err, curScope)) {
                return
            }
            var state = searchCircuits[circuitKey]
            if (state == null) {
                val created = SearchCircuitState()
                val prev = searchCircuits.putIfAbsent(circuitKey, created)
                state = prev ?: created
            }
            val now = SystemClock.elapsedRealtime()
            val fastTrip = isFastTripSearchError(err)
            val reason = "${err.javaClass.simpleName}: ${err.message.orEmpty().take(60)}"
            var openedFails = 0
            var openedCooldownSec = 0L
            synchronized(state) {
                state.consecutiveFailures += 1
                state.lastReason = reason
                val shouldOpen = fastTrip || state.consecutiveFailures >= CIRCUIT_STD_THRESHOLD
                if (shouldOpen && state.openUntilElapsedMs <= now) {
                    val baseMs = if (fastTrip) CIRCUIT_FAST_COOLDOWN_MS else CIRCUIT_STD_COOLDOWN_MS
                    val tripSteps = maxOf(0, state.consecutiveFailures - (if (fastTrip) 1 else CIRCUIT_STD_THRESHOLD))
                    val multiplier = 1L shl minOf(tripSteps, 4)
                    val cooldownMs = minOf(baseMs * multiplier, CIRCUIT_MAX_COOLDOWN_MS)
                    state.openUntilElapsedMs = now + cooldownMs
                    openedFails = state.consecutiveFailures
                    openedCooldownSec = cooldownMs / 1000L
                }
            }
            if (openedCooldownSec > 0L) {
                AppLog.w(
                    "CspCircuit",
                    "open key=$circuitKey fails=$openedFails cooldownSec=$openedCooldownSec reason=$reason",
                )
            }
        }

        private val RX_MD5_DELIM = Pattern.compile("(?i);md5;")
        private val RX_HTTP_URL = Pattern.compile("(?i)https?://\\S+")
        private val RX_ABI_TOKEN = Pattern.compile("[A-Za-z0-9_-]+")
        private val RX_SO_NAME = Pattern.compile("[A-Za-z0-9._+-]+\\.so")
        private val RX_CSP_API = Pattern.compile("[A-Za-z0-9_$.]+")
        private val RX_SHA256_HEX = Pattern.compile("[0-9a-f]{64}")
        private val RX_MD5_HEX = Pattern.compile("[0-9a-fA-F]{32}")

        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
        private val INIT_LOADER_METHODS = arrayOf("loader", "classLoader", "getClassLoader")
        private val INIT_CLASS_NAMES =
            arrayOf(
                "com.github.catvod.spider.Init",
                "com.github.catvod.spider.InitOrigin",
                "com.github.catvod.spider.AwInit",
            )
        private val PROXY_CLASS_NAMES =
            arrayOf("com.github.catvod.spider.Proxy", "com.github.catvod.spider.ProxyOrigin")
        private val JAR_DOWNLOAD_UAS =
            arrayOf(
                Cms.USER_AGENT,
                Cms.TVBOX_USER_AGENT,
                Cms.OKHTTP_LEGACY_USER_AGENT,
                Cms.MOBILE_USER_AGENT,
                Cms.SAFARI_USER_AGENT,
            )

        const val MAX_PLUGIN_BYTES = 64 * 1024 * 1024
        private const val MAX_NATIVE_EXTRACT_BYTES = 128L * 1024 * 1024

        @JvmField val LOADERS: MutableMap<String, DexClassLoader> = ConcurrentHashMap()
        private val LOADER_LOCK = Any()
        @JvmField
        val ALL_PLUGIN_LOADERS: MutableSet<ClassLoader> =
            Collections.synchronizedSet(LinkedHashSet())
        @JvmField
        val INITIALIZED_PROXY_LOADERS: MutableSet<ClassLoader> =
            Collections.synchronizedSet(LinkedHashSet())
        @JvmField @Volatile var activeJarDeclaration: String = ""
        @JvmField @Volatile var activeProxyLoader: DexClassLoader? = null
        @JvmField @Volatile var lastPlayerLoader: ClassLoader? = null
        @JvmField @Volatile var pluginAppWrapper: PluginApplication? = null
        @Volatile private var pendingPluginSubtitlePath = ""
        @Volatile private var pendingPluginSubtitleAtMs = 0L
        private val SYNCED_ACTIVITY_BY_LOADER = WeakHashMap<ClassLoader, WeakReference<Activity>>()
        private val ARTIFACT_LOCKS = ConcurrentHashMap<String, Any>()
        private val VERIFIED_CACHE = ConcurrentHashMap<String, VerifiedArtifact>()

        private fun toLowerHex(bytes: ByteArray): String {
            val chars = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[v ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
            }
            return String(chars)
        }

        @JvmStatic
        fun hasGrantedAllFilesAccess(): Boolean {
            if (Build.VERSION.SDK_INT >= 30) {
                return try {
                    Environment.isExternalStorageManager()
                } catch (_: Throwable) {
                    false
                }
            }
            return false
        }

        @JvmStatic
        fun isStoragePermission(permission: String?): Boolean {
            if (permission == null) return false
            return "android.permission.READ_EXTERNAL_STORAGE" == permission
                || "android.permission.WRITE_EXTERNAL_STORAGE" == permission
                || "android.permission.MANAGE_EXTERNAL_STORAGE" == permission
        }

        @JvmStatic
        fun wrapPluginApplication(app: Application?): Application? {
            if (app == null || app is PluginApplication) return app
            var current = pluginAppWrapper
            if (current != null && current.base === app) return current
            synchronized(CspEngine::class.java) {
                val existing = pluginAppWrapper
                if (existing == null || existing.base !== app) {
                    val created = PluginApplication(app)
                    pluginAppWrapper = created
                    return created
                }
                return existing
            }
        }

        @JvmStatic
        fun unwrapApplication(app: Application?): Application? =
            if (app is PluginApplication) app.base else app

        @JvmStatic fun proxyPort(): Int = if (ProxyAddress.port > 0) ProxyAddress.port else 9978

        @JvmStatic
        fun onPluginDanmaku(path: String?) {
            onPluginDanmaku(path, null)
        }

        @JvmStatic
        fun onPluginDanmaku(path: String?, explicitOwner: DanmuOwnership.RequestContext?) {
            if (path.isNullOrBlank()) return
            val resolution = DanmuOwnership.GLOBAL.onPluginPush(path, explicitOwner)
            if (!resolution.accepted || resolution.owner == null) {
                AppLog.w(
                    "CspEngine",
                    "Rejected plugin danmaku push (${resolution.rejectReason}) " +
                        DanmuProvider.FailureInfo.sanitizedDiagnostic(
                            "plugin_push_reject",
                            0,
                            "plugin",
                            0,
                        ),
                    null,
                )
                return
            }
            val trimmed = resolution.url
            val boundOwner = resolution.owner
            val activity = MainActivity.activeActivity
            if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                activity.ui.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (!DanmuOwnership.GLOBAL.isCurrentOwner(boundOwner)) return@post
                    activity.playbackControls?.applyExternalDanmaku(trimmed, boundOwner)
                }
            }
        }

        @JvmStatic
        fun onPluginSubtitle(path: String?) {
            if (path.isNullOrBlank()) return
            pendingPluginSubtitlePath = path.trim()
            pendingPluginSubtitleAtMs = SystemClock.elapsedRealtime()
        }

        @JvmStatic
        fun consumeRecentPluginSubtitle(maxAgeMs: Long): String {
            val p = pendingPluginSubtitlePath
            val at = pendingPluginSubtitleAtMs
            if (p.isEmpty()) return ""
            val age = SystemClock.elapsedRealtime() - at
            if (age < 0 || age > maxAgeMs) return ""
            pendingPluginSubtitlePath = ""
            pendingPluginSubtitleAtMs = 0L
            return p
        }

        @JvmStatic
        fun onPluginConfigRefreshed() {
            AccountPanel.onPluginConfigRefreshed()
        }

        @JvmStatic
        fun consumeRecentPluginDanmaku(maxAgeMs: Long): String =
            DanmuOwnership.GLOBAL.consumePending(DanmuOwnership.GLOBAL.activeContext(), maxAgeMs)

        @JvmStatic
        fun consumeRecentPluginDanmaku(
            expectedOwner: DanmuOwnership.RequestContext?,
            maxAgeMs: Long,
        ): String = DanmuOwnership.GLOBAL.consumePending(expectedOwner, maxAgeMs)

        private fun safePluginErrorDetail(cause: Throwable?): String {
            val raw = cause?.message?.trim() ?: return ""
            if (raw.isEmpty()) return ""
            val msg = RX_HTTP_URL.matcher(raw).replaceAll("<url>")
            return if (msg.length > 80) msg.substring(0, 80) + "…" else msg
        }

        private fun evictCachedArtifact(
            app: Application?,
            declaration: String?,
            artifact: File?,
            sha: String?,
        ) {
            try {
                if (!sha.isNullOrEmpty()) {
                    LOADERS.remove(sha)
                    VERIFIED_CACHE.remove(sha)
                }
                if (artifact != null && artifact.exists()) {
                    artifact.setWritable(true)
                    artifact.delete()
                }
                if (app != null && !declaration.isNullOrEmpty()) {
                    val baseApp = unwrapApplication(app) ?: app
                    val folder = File(baseApp.filesDir, "csp")
                    val key = hex(declaration.toByteArray(StandardCharsets.UTF_8))
                    val identity = File(folder, "selection-$key.txt")
                    if (identity.exists()) identity.delete()
                }
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun loaderWithExtraPath(
            application: Application,
            primaryArtifact: File,
            extraArtifact: File,
            combinedKey: String,
        ): DexClassLoader {
            synchronized(LOADER_LOCK) {
                val app = wrapPluginApplication(application) ?: application
                val existing = LOADERS[combinedKey]
                if (existing != null) {
                    collectPluginLoaders(existing, null)
                    syncPluginActivity(existing, MainActivity.activeActivity)
                    return existing
                }
                val optimized = File(app.codeCacheDir, "csp-opt")
                if (!optimized.exists() && !optimized.mkdirs()) {
                    throw IOException("无法创建插件私有目录")
                }
                val libPrimary =
                    extractNativeLibraries(
                        primaryArtifact,
                        File(app.filesDir, "csp-lib/$combinedKey-p"),
                        Build.SUPPORTED_ABIS,
                        isCurrentProcess64Bit(),
                    )
                val libExtra =
                    extractNativeLibraries(
                        extraArtifact,
                        File(app.filesDir, "csp-lib/$combinedKey-e"),
                        Build.SUPPORTED_ABIS,
                        isCurrentProcess64Bit(),
                    )
                val combinedLib =
                    listOfNotNull(libPrimary, libExtra)
                        .filter { it.isNotEmpty() }
                        .joinToString(File.pathSeparator)
                        .ifEmpty { null }
                val dexPath = primaryArtifact.absolutePath + File.pathSeparator + extraArtifact.absolutePath
                val chained = DexClassLoader(dexPath, optimized.absolutePath, combinedLib, app.classLoader)
                ALL_PLUGIN_LOADERS.add(chained)
                prepareHostStorage(app)
                LOADERS[combinedKey] = chained
                return chained
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun loader(application: Application, artifact: File, sha: String): DexClassLoader {
            synchronized(LOADER_LOCK) {
                val app = wrapPluginApplication(application) ?: application
                val existing = LOADERS[sha]
                if (existing != null) {
                    collectPluginLoaders(existing, null)
                    syncPluginActivity(existing, MainActivity.activeActivity)
                    return existing
                }
                val optimized = File(app.codeCacheDir, "csp-opt")
                if (!optimized.exists() && !optimized.mkdirs()) {
                    throw IOException("无法创建插件私有目录")
                }
                val librarySearchPath =
                    extractNativeLibraries(
                        artifact,
                        File(app.filesDir, "csp-lib/$sha"),
                        Build.SUPPORTED_ABIS,
                        isCurrentProcess64Bit(),
                    )
                val loader =
                    DexClassLoader(
                        artifact.absolutePath,
                        optimized.absolutePath,
                        librarySearchPath,
                        app.classLoader,
                    )
                ALL_PLUGIN_LOADERS.add(loader)
                prepareHostStorage(app)
                val before = lifecycleCallbacks(app)
                // Single-site JARs can implement only Spider.init(Context, String).
                var bootstrap: Method? = null
                try {
                    bootstrap =
                        loader
                            .loadClass("com.github.catvod.spider.Init")
                            .getMethod("init", Context::class.java)
                } catch (_: ClassNotFoundException) {
                    // The selected spider still has to load and initialize successfully.
                } catch (_: NoSuchMethodException) {
                }
                if (bootstrap != null) {
                    val caller = Thread.currentThread()
                    val previous = caller.contextClassLoader
                    caller.contextClassLoader = loader
                    try {
                        bootstrap.invoke(null, app)
                    } finally {
                        caller.contextClassLoader = previous
                    }
                }
                collectPluginLoaders(loader, null)
                syncPluginProxyPort(loader, ProxyAddress.port)
                replayForegroundActivity(app, before)
                syncPluginActivity(loader, MainActivity.activeActivity)
                LOADERS[sha] = loader
                return loader
            }
        }

        @JvmStatic
        fun isCurrentProcess64Bit(): Boolean =
            try {
                Process.is64Bit()
            } catch (_: Throwable) {
                val model = System.getProperty("sun.arch.data.model", "")
                when (model) {
                    "64" -> true
                    "32" -> false
                    else -> {
                        val arch = (System.getProperty("os.arch", "") ?: "").lowercase(Locale.ROOT)
                        arch.contains("64") || arch.contains("aarch64")
                    }
                }
            }

        @JvmStatic
        fun selectCompatibleAbis(supportedAbis: Array<String>?, is64Bit: Boolean): List<String> {
            if (supportedAbis == null || supportedAbis.isEmpty()) return Collections.emptyList()
            val result = ArrayList<String>()
            for (raw in supportedAbis) {
                if (raw == null) continue
                val abi = raw.trim()
                if (abi.isEmpty() || !RX_ABI_TOKEN.matcher(abi).matches()) continue
                val abi64 = abi.contains("64")
                if (abi64 == is64Bit && !result.contains(abi)) {
                    result.add(abi)
                }
            }
            return result
        }

        @JvmStatic
        @Throws(IOException::class)
        fun extractNativeLibraries(
            artifact: File?,
            baseDir: File?,
            supportedAbis: Array<String>?,
            is64Bit: Boolean,
        ): String? {
            if (artifact == null || !artifact.isFile || baseDir == null) return null
            val candidateAbis = selectCompatibleAbis(supportedAbis, is64Bit)
            if (candidateAbis.isEmpty()) return null

            ZipFile(artifact).use { zip ->
                val byAbi = LinkedHashMap<String, MutableMap<String, ZipEntry>>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    val fromLib = name.startsWith("lib/")
                    val fromJni = !fromLib && name.startsWith("jni/")
                    if (!fromLib && !fromJni) continue
                    val rest = name.substring(4)
                    val slash = rest.indexOf('/')
                    if (slash <= 0 || slash + 1 >= rest.length) continue
                    val abi = rest.substring(0, slash)
                    val soName = rest.substring(slash + 1)
                    if (abi.contains("..") || soName.contains("..")) {
                        throw IOException("插件原生库路径越界")
                    }
                    if (soName.indexOf('/') >= 0
                        || !RX_ABI_TOKEN.matcher(abi).matches()
                        || !RX_SO_NAME.matcher(soName).matches()
                    ) {
                        continue
                    }
                    val abiMap = byAbi.getOrPut(abi) { LinkedHashMap() }
                    // Prefer standard lib/<abi>/*.so over jni/<abi>/*.so if both exist
                    if (fromLib || !abiMap.containsKey(soName)) {
                        abiMap[soName] = entry
                    }
                }

                var selectedAbi: String? = null
                var selectedEntries: Map<String, ZipEntry>? = null
                for (candidate in candidateAbis) {
                    val found = byAbi[candidate]
                    if (!found.isNullOrEmpty()) {
                        selectedAbi = candidate
                        selectedEntries = found
                        break
                    }
                }
                if (selectedAbi == null || selectedEntries == null) return null

                val abiDir = File(baseDir, selectedAbi)
                if (abiDir.isDirectory && allNativeLibrariesPresent(abiDir, selectedEntries)) {
                    for (soName in selectedEntries.keys) {
                        val existingSo = File(abiDir, soName)
                        existingSo.setReadable(true, true)
                        existingSo.setExecutable(true, true)
                        existingSo.setReadOnly()
                    }
                    abiDir.setReadable(true, true)
                    abiDir.setExecutable(true, true)
                    abiDir.setReadOnly()
                    return abiDir.absolutePath
                }

                if (baseDir.exists()) baseDir.setWritable(true, true)
                if (abiDir.exists()) abiDir.setWritable(true, true)
                if (!abiDir.exists() && !abiDir.mkdirs()) {
                    throw IOException("无法创建插件原生库目录")
                }

                val canonicalPrefix = abiDir.canonicalPath + File.separator
                var totalExtracted = 0L
                val buf = ByteArray(8192)
                for ((soName, zipEntry) in selectedEntries) {
                    val target = File(abiDir, soName)
                    if (!target.canonicalPath.startsWith(canonicalPrefix)) {
                        throw IOException("插件原生库路径越界")
                    }
                    if (target.exists()) {
                        target.setWritable(true, true)
                        if (!target.delete()) {
                            throw IOException("无法更新插件原生库：$soName")
                        }
                    }
                    val temp = File.createTempFile("native-", ".tmp", abiDir)
                    try {
                        zip.getInputStream(zipEntry).use { input ->
                            FileOutputStream(temp).use { out ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n == -1) break
                                    checkRequest()
                                    totalExtracted += n
                                    if (totalExtracted > MAX_NATIVE_EXTRACT_BYTES) {
                                        throw IOException("插件原生库总大小超过限制")
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                        }
                        if (!temp.renameTo(target)) {
                            throw IOException("无法写入插件原生库：$soName")
                        }
                        target.setReadable(true, true)
                        target.setExecutable(true, true)
                        target.setReadOnly()
                    } finally {
                        if (temp.exists()) temp.delete()
                    }
                }

                abiDir.setReadable(true, true)
                abiDir.setExecutable(true, true)
                abiDir.setReadOnly()
                return abiDir.absolutePath
            }
        }

        private fun allNativeLibrariesPresent(
            abiDir: File,
            expected: Map<String, ZipEntry>,
        ): Boolean {
            for ((name, entry) in expected) {
                val so = File(abiDir, name)
                if (!so.isFile || !so.canRead()) return false
                val expectedSize = entry.size
                if (expectedSize >= 0 && so.length() != expectedSize) return false
            }
            return true
        }

        @JvmStatic
        fun collectPluginLoaders(
            rootLoader: ClassLoader?,
            spiderInstance: Any?,
        ): Set<ClassLoader> {
            val found = LinkedHashSet<ClassLoader>()
            if (rootLoader != null) {
                found.add(rootLoader)
                try {
                    val initClass = Class.forName("com.github.catvod.spider.Init", false, rootLoader)
                    for (methodName in INIT_LOADER_METHODS) {
                        try {
                            val m = initClass.getDeclaredMethod(methodName)
                            if (Modifier.isStatic(m.modifiers)
                                && ClassLoader::class.java.isAssignableFrom(m.returnType)
                            ) {
                                m.isAccessible = true
                                val inner = m.invoke(null)
                                if (inner is ClassLoader) found.add(inner)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    for (f in initClass.declaredFields) {
                        try {
                            if (Modifier.isStatic(f.modifiers)
                                && ClassLoader::class.java.isAssignableFrom(f.type)
                            ) {
                                f.isAccessible = true
                                val inner = f.get(null)
                                if (inner is ClassLoader) found.add(inner)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    for (dc in initClass.declaredClasses) {
                        for (f in dc.declaredFields) {
                            try {
                                if (Modifier.isStatic(f.modifiers)) {
                                    f.isAccessible = true
                                    val holder = f.get(null)
                                    if (holder is ClassLoader) {
                                        found.add(holder)
                                    } else if (holder != null) {
                                        for (hf in holder.javaClass.declaredFields) {
                                            try {
                                                hf.isAccessible = true
                                                val v = hf.get(holder)
                                                if (v is ClassLoader) found.add(v)
                                            } catch (_: Throwable) {
                                            }
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            if (spiderInstance != null) {
                val sc = spiderInstance.javaClass.classLoader
                if (sc != null) found.add(sc)
                var c: Class<*>? = spiderInstance.javaClass
                while (c != null && c != Any::class.java) {
                    for (f in c.declaredFields) {
                        try {
                            f.isAccessible = true
                            val value = f.get(spiderInstance)
                            if (value is ClassLoader) {
                                found.add(value)
                            } else if (value != null) {
                                val vc = value.javaClass.classLoader
                                if (vc is BaseDexClassLoader
                                    && vc !== CspEngine::class.java.classLoader
                                ) {
                                    found.add(vc)
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    c = c.superclass
                }
            }
            val active = MainActivity.activeActivity
            if (active != null) {
                val cbs = lifecycleCallbacks(active.application)
                if (cbs != null) {
                    for (cb in cbs) {
                        val cbCl = cb.javaClass.classLoader
                        if (cbCl is BaseDexClassLoader
                            && cbCl !== CspEngine::class.java.classLoader
                        ) {
                            found.add(cbCl)
                        }
                        for (f in cb.javaClass.declaredFields) {
                            try {
                                f.isAccessible = true
                                val innerCb = f.get(cb)
                                if (innerCb != null) {
                                    val icl = innerCb.javaClass.classLoader
                                    if (icl is BaseDexClassLoader
                                        && icl !== CspEngine::class.java.classLoader
                                    ) {
                                        found.add(icl)
                                    }
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            }
            ALL_PLUGIN_LOADERS.addAll(found)
            return found
        }

        /**
         * Synchronizes the foreground Activity across all already-loaded plugin ClassLoaders
         * without ever contending on {@code LOADER_LOCK} (which may be held during JAR download,
         * native extraction, or {@code Init.init()} on a background thread).
         */
        @JvmStatic
        fun syncAllPluginActivities(activity: Activity?) {
            if (activity == null || activity.isFinishing || activity.isDestroyed) return
            val snapshot = LinkedHashSet<ClassLoader>(LOADERS.values)
            synchronized(ALL_PLUGIN_LOADERS) {
                snapshot.addAll(ALL_PLUGIN_LOADERS)
            }
            val curPort = ProxyAddress.port
            for (loader in snapshot) {
                val alreadySynced =
                    synchronized(SYNCED_ACTIVITY_BY_LOADER) {
                        SYNCED_ACTIVITY_BY_LOADER[loader]?.get() === activity
                    }
                syncPluginProxyPort(loader, curPort)
                if (!alreadySynced) {
                    syncPluginActivity(loader, activity)
                    synchronized(SYNCED_ACTIVITY_BY_LOADER) {
                        SYNCED_ACTIVITY_BY_LOADER[loader] = WeakReference(activity)
                    }
                }
            }
        }

        @JvmStatic
        fun syncPluginActivity(loader: ClassLoader?, activity: Activity?) {
            if (loader == null || activity == null || activity.isFinishing || activity.isDestroyed) {
                return
            }
            for (cl in collectPluginLoaders(loader, null)) {
                for (initName in INIT_CLASS_NAMES) {
                    try {
                        val initClass = Class.forName(initName, false, cl)
                        syncSingleInitClass(initClass, activity)
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        private fun syncSingleInitClass(initClass: Class<*>?, activity: Activity?) {
            if (initClass == null || activity == null) return
            var instance: Any? = null
            try {
                val getMethod = initClass.getDeclaredMethod("get")
                getMethod.isAccessible = true
                instance = getMethod.invoke(null)
            } catch (_: Throwable) {
            }
            if (instance == null) {
                for (f in initClass.declaredFields) {
                    try {
                        if (Modifier.isStatic(f.modifiers) && initClass.isAssignableFrom(f.type)) {
                            f.isAccessible = true
                            instance = f.get(null)
                            if (instance != null) break
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            if (instance == null) {
                for (inner in initClass.declaredClasses) {
                    for (f in inner.declaredFields) {
                        try {
                            if (Modifier.isStatic(f.modifiers)
                                && initClass.isAssignableFrom(f.type)
                            ) {
                                f.isAccessible = true
                                instance = f.get(null)
                                if (instance != null) break
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    if (instance != null) break
                }
            }
            bindActivityFields(initClass, null, activity)
            if (instance != null) {
                bindActivityFields(initClass, instance, activity)
            }
            for (m in initClass.declaredMethods) {
                try {
                    val params = m.parameterTypes
                    if (params.size == 1
                        && params[0].isAssignableFrom(Activity::class.java)
                        && m.name.lowercase(Locale.ROOT).contains("activity")
                    ) {
                        m.isAccessible = true
                        if (Modifier.isStatic(m.modifiers)) {
                            m.invoke(null, activity)
                        } else if (instance != null) {
                            m.invoke(instance, activity)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        private fun bindActivityFields(clazz: Class<*>?, target: Any?, activity: Activity?) {
            if (clazz == null || activity == null) return
            for (f in clazz.declaredFields) {
                try {
                    val isStatic = Modifier.isStatic(f.modifiers)
                    if (target == null && !isStatic) continue
                    if (target != null && isStatic) continue
                    val type = f.type
                    when {
                        Activity::class.java.isAssignableFrom(type) -> {
                            f.isAccessible = true
                            f.set(target, activity)
                        }
                        Application::class.java.isAssignableFrom(type) -> {
                            f.isAccessible = true
                            f.set(target, wrapPluginApplication(activity.application))
                        }
                        WeakReference::class.java.isAssignableFrom(type) -> {
                            f.isAccessible = true
                            val current = f.get(target)
                            val refVal = if (current is WeakReference<*>) current.get() else null
                            if (refVal == null
                                || refVal is Activity
                                || f.name.lowercase(Locale.ROOT).contains("activity")
                            ) {
                                f.set(target, WeakReference(activity))
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }

        @JvmStatic
        fun initPluginProxy(loader: ClassLoader?) {
            if (loader == null) return
            for (cl in collectPluginLoaders(loader, null)) {
                if (!INITIALIZED_PROXY_LOADERS.add(cl)) continue
                for (proxyClassName in PROXY_CLASS_NAMES) {
                    try {
                        val proxyClass = Class.forName(proxyClassName, false, cl)
                        val initMethod = proxyClass.getMethod("init")
                        if (Modifier.isStatic(initMethod.modifiers)) {
                            initMethod.invoke(null)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        @JvmStatic
        fun syncPluginProxyPort(loader: ClassLoader?, port: Int) {
            if (port > 0) {
                try {
                    Class.forName("com.github.catvod.Proxy")
                        .getMethod("set", Int::class.javaPrimitiveType)
                        .invoke(null, port)
                } catch (_: Throwable) {
                }
            }
            if (loader == null || port <= 0) return
            for (cl in collectPluginLoaders(loader, null)) {
                for (proxyClassName in PROXY_CLASS_NAMES) {
                    try {
                        val proxyClass = Class.forName(proxyClassName, false, cl)
                        try {
                            proxyClass
                                .getMethod("set", Int::class.javaPrimitiveType)
                                .invoke(null, port)
                            continue
                        } catch (_: Throwable) {
                        }
                        var matchedNamedPort = false
                        var singleStaticIntField: Field? = null
                        var staticIntCount = 0
                        for (f in proxyClass.declaredFields) {
                            val mods = f.modifiers
                            if (Modifier.isStatic(mods)
                                && (f.type == Int::class.javaPrimitiveType
                                    || f.type == Int::class.javaObjectType)
                            ) {
                                if (!Modifier.isFinal(mods)) {
                                    singleStaticIntField = f
                                    staticIntCount++
                                }
                                if (f.name.lowercase(Locale.ROOT).contains("port")) {
                                    f.isAccessible = true
                                    if (f.type == Int::class.javaPrimitiveType) {
                                        f.setInt(null, port)
                                    } else {
                                        f.set(null, port)
                                    }
                                    matchedNamedPort = true
                                }
                            }
                        }
                        // ProGuarded CatVod JARs rename Proxy.port to a single `private static int a`.
                        if (!matchedNamedPort && staticIntCount == 1 && singleStaticIntField != null) {
                            singleStaticIntField.isAccessible = true
                            if (singleStaticIntField.type == Int::class.javaPrimitiveType) {
                                singleStaticIntField.setInt(null, port)
                            } else {
                                singleStaticIntField.set(null, port)
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        /**
         * Extensions written for TVBox-style hosts expect the usual private folders and a "tv"
         * database directory to exist. Missing ones made the extension's own setup stop half way.
         */
        @JvmStatic
        fun prepareHostStorage(app: Application) {
            try {
                val files = app.filesDir
                val cache = app.cacheDir
                if (files != null && !files.exists()) files.mkdirs()
                if (cache != null && !cache.exists()) cache.mkdirs()
                if (files != null) {
                    val privateTv = File(files, "TV")
                    if (!privateTv.exists()) privateTv.mkdirs()
                }
                val extFiles = app.getExternalFilesDir(null)
                if (extFiles != null) {
                    val extAppTv = File(extFiles, "TV")
                    if (!extAppTv.exists()) extAppTv.mkdirs()
                }
                val canWriteExternal =
                    hasGrantedAllFilesAccess()
                        || Build.VERSION.SDK_INT < 23
                        || app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                            PackageManager.PERMISSION_GRANTED
                if (canWriteExternal) {
                    val extRoot = Environment.getExternalStorageDirectory()
                    if (extRoot != null) {
                        val sharedTv = File(extRoot, "TV")
                        if (!sharedTv.exists()) sharedTv.mkdirs()
                    }
                }
                val database = app.getDatabasePath("tv")
                val folder = database.parentFile
                if (folder != null && !folder.exists()) folder.mkdirs()
            } catch (error: Throwable) {
                AppLog.w("CspEngine", "prepare host storage failed", error)
            }
        }

        @JvmStatic
        @Suppress("UNCHECKED_CAST")
        fun lifecycleCallbacks(app: Application?): List<Any>? {
            try {
                val raw = unwrapApplication(app) ?: return null
                val field = Application::class.java.getDeclaredField("mActivityLifecycleCallbacks")
                field.isAccessible = true
                val value = field.get(raw)
                if (value is List<*>) {
                    synchronized(value) {
                        return ArrayList(value as List<Any>)
                    }
                }
            } catch (_: Throwable) {
            }
            return null
        }

        /**
         * The extension registers lifecycle callbacks when it is first loaded, which is after the
         * app screen is already open. Tell only those new callbacks about the visible screen, so
         * login dialogs have a window to attach to instead of crashing on a missing activity.
         */
        @JvmStatic
        fun replayForegroundActivity(app: Application, before: List<Any>?) {
            if (before == null) return
            val rawApp = unwrapApplication(app) ?: return
            val after = lifecycleCallbacks(rawApp) ?: return
            val rawCallbacks = ArrayList<Application.ActivityLifecycleCallbacks>()
            for (callback in after) {
                if (!before.contains(callback)
                    && callback is Application.ActivityLifecycleCallbacks
                ) {
                    rawCallbacks.add(callback)
                }
            }
            val mainHandler = Handler(Looper.getMainLooper())
            if (rawCallbacks.isNotEmpty()) {
                mainHandler.post {
                    val added = ArrayList<Application.ActivityLifecycleCallbacks>(rawCallbacks.size)
                    for (rawCb in rawCallbacks) {
                        val safeCb = wrapLifecycleCallback(rawCb)
                        try {
                            rawApp.unregisterActivityLifecycleCallbacks(rawCb)
                            rawApp.registerActivityLifecycleCallbacks(safeCb)
                        } catch (_: Throwable) {
                        }
                        added.add(safeCb)
                    }
                    val activity = MainActivity.activeActivity
                    if (activity == null || activity.isFinishing || activity.isDestroyed) return@post
                    for (callback in added) {
                        try {
                            callback.onActivityCreated(activity, null)
                            callback.onActivityStarted(activity)
                            callback.onActivityResumed(activity)
                        } catch (error: Throwable) {
                            AppLog.w("CspEngine", "extension lifecycle replay failed", error)
                        }
                    }
                }
            }
            mainHandler.postDelayed({ syncAllPluginActivities(MainActivity.activeActivity) }, 350L)
        }

        private fun wrapLifecycleCallback(
            delegate: Application.ActivityLifecycleCallbacks,
        ): Application.ActivityLifecycleCallbacks {
            val dcl = delegate.javaClass.classLoader
            if (dcl is BaseDexClassLoader && dcl !== CspEngine::class.java.classLoader) {
                ALL_PLUGIN_LOADERS.add(dcl)
            }
            return object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(a: Activity, b: Bundle?) {
                    try {
                        delegate.onActivityCreated(a, b)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivityCreated failed", e)
                    }
                }

                override fun onActivityStarted(a: Activity) {
                    try {
                        delegate.onActivityStarted(a)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivityStarted failed", e)
                    }
                }

                override fun onActivityResumed(a: Activity) {
                    try {
                        delegate.onActivityResumed(a)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivityResumed failed", e)
                    }
                }

                override fun onActivityPaused(a: Activity) {
                    if (MainActivity.activeActivity != null && MainActivity.activeActivity !== a) {
                        return
                    }
                    try {
                        delegate.onActivityPaused(a)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivityPaused failed", e)
                    }
                }

                override fun onActivityStopped(a: Activity) {
                    if (MainActivity.activeActivity != null && MainActivity.activeActivity !== a) {
                        return
                    }
                    try {
                        delegate.onActivityStopped(a)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivityStopped failed", e)
                    }
                }

                override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {
                    try {
                        delegate.onActivitySaveInstanceState(a, b)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivitySaveInstanceState failed", e)
                    }
                }

                override fun onActivityDestroyed(a: Activity) {
                    if (MainActivity.activeActivity != null && MainActivity.activeActivity !== a) {
                        return
                    }
                    try {
                        delegate.onActivityDestroyed(a)
                    } catch (e: Throwable) {
                        AppLog.w("CspEngine", "plugin onActivityDestroyed failed", e)
                    }
                }
            }
        }

        @JvmStatic
        fun eligible(s: Cms.Site?): Boolean =
            s != null
                && s.type == 3
                && s.api != null
                && s.api.startsWith("csp_")
                && RX_CSP_API.matcher(s.api.substring(4)).matches()

        @JvmStatic
        fun resetActiveProxy() {
            activeProxyLoader = null
            activeJarDeclaration = ""
        }

        private fun isUsableProxyResult(res: Array<Any?>?): Boolean {
            if (res == null || res.size < 3) return false
            val code = res[0]
            if (code is Number && code.toInt() >= 400) return false
            val body = res[2] ?: return false
            return when (body) {
                is String -> body.trim().isNotEmpty()
                is ByteArray -> body.isNotEmpty()
                is ByteArrayInputStream -> body.available() > 0
                else -> true
            }
        }

        @Throws(Throwable::class)
        private fun invokeProxyOnLoader(
            rootLoader: ClassLoader,
            params: Map<String, String>?,
        ): Array<Any?>? {
            var last: Throwable? = null
            var fallbackResult: Array<Any?>? = null
            val doVal = if (params == null) "" else params["do"].toString()
            val isDanmuRoute = doVal.lowercase(Locale.ROOT).contains("danm")
            for (cl in collectPluginLoaders(rootLoader, null)) {
                for (proxyClassName in PROXY_CLASS_NAMES) {
                    try {
                        val proxyCls = Class.forName(proxyClassName, false, cl)
                        val m = proxyCls.getMethod("proxy", Map::class.java)
                        val raw = m.invoke(null, params)
                        if (raw is Array<*>) {
                            @Suppress("UNCHECKED_CAST")
                            var arr = raw as Array<Any?>
                            var nonEmptyStream = true
                            if (isDanmuRoute && arr.size > 2 && arr[2] is InputStream) {
                                val input = arr[2] as InputStream
                                try {
                                    val peek = ByteArray(4096)
                                    val read = input.read(peek)
                                    if (read <= 0) {
                                        nonEmptyStream = false
                                        try {
                                            input.close()
                                        } catch (_: Throwable) {
                                        }
                                        arr = arr.clone()
                                        arr[2] = ByteArrayInputStream(ByteArray(0))
                                    } else {
                                        arr = arr.clone()
                                        arr[2] =
                                            SequenceInputStream(
                                                ByteArrayInputStream(peek, 0, read),
                                                input,
                                            )
                                    }
                                } catch (peekErr: Throwable) {
                                    nonEmptyStream = false
                                    last = peekErr
                                }
                            }
                            if (nonEmptyStream && isUsableProxyResult(arr)) return arr
                            if (fallbackResult == null) fallbackResult = arr
                        }
                    } catch (_: ClassNotFoundException) {
                    } catch (_: NoSuchMethodException) {
                    } catch (ite: InvocationTargetException) {
                        last = unwrap(ite)
                    } catch (t: Throwable) {
                        last = t
                    }
                }
            }
            if (fallbackResult != null) return fallbackResult
            if (last != null) throw last
            return null
        }

        @JvmStatic
        @Throws(Exception::class)
        fun proxy(
            app: Application,
            config: Cms.Config?,
            params: Map<String, String>?,
        ): Array<Any?>? {
            val candidates = LinkedHashSet<ClassLoader>()
            lastPlayerLoader?.let { candidates.add(it) }
            val activeProxy = activeProxyLoader
            if (activeProxy != null) {
                candidates.add(activeProxy)
            } else if (activeJarDeclaration.trim().isNotEmpty()) {
                try {
                    val artifact = obtain(app, activeJarDeclaration)
                    val sha = verifiedShaForFile(artifact) ?: digest(artifact, "SHA-256")
                    val loaded = loader(app, artifact, sha)
                    activeProxyLoader = loaded
                    candidates.add(loaded)
                } catch (_: Exception) {
                }
            }
            if (config != null && !config.spider.isNullOrBlank()) {
                try {
                    val mainArtifact = obtain(app, config.spider)
                    val sha = verifiedShaForFile(mainArtifact) ?: digest(mainArtifact, "SHA-256")
                    val mainLoader = loader(app, mainArtifact, sha)
                    candidates.add(mainLoader)
                    if (activeProxyLoader == null) activeProxyLoader = mainLoader
                } catch (e: Exception) {
                    if (candidates.isEmpty()) throw e
                }
            }
            synchronized(ALL_PLUGIN_LOADERS) {
                candidates.addAll(ALL_PLUGIN_LOADERS)
            }
            // playerContent may call its own HTTP proxy synchronously. Holding its
            // catalogue lock here would deadlock that reentrant network request.
            var lastError: Throwable? = null
            var fallbackResult: Array<Any?>? = null
            for (candidate in candidates) {
                syncPluginProxyPort(candidate, ProxyAddress.port)
                initPluginProxy(candidate)
                syncPluginActivity(candidate, MainActivity.activeActivity)
                try {
                    val res = invokeProxyOnLoader(candidate, params)
                    if (isUsableProxyResult(res)) return res
                    if (fallbackResult == null && res != null) fallbackResult = res
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            if (fallbackResult != null) return fallbackResult
            if (lastError != null) throw IOException("来源代理执行失败", lastError)
            return null
        }

        @JvmStatic
        fun unwrapSpiderDelegate(root: Spider?): Spider? {
            if (root == null) return null
            var current: Spider = root
            for (depth in 0 until 4) {
                var next: Spider? = null
                var c: Class<*>? = current.javaClass
                while (c != null && c != Any::class.java && c != Spider::class.java) {
                    for (f in c.declaredFields) {
                        if (Modifier.isStatic(f.modifiers)) continue
                        try {
                            f.isAccessible = true
                            val value = f.get(current)
                            if (value is Spider && value !== current) {
                                next = value
                                break
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    if (next != null) break
                    c = c.superclass
                }
                if (next == null) break
                current = next
            }
            return current
        }

        @JvmStatic
        @Throws(Exception::class)
        fun resolveSpiderPlayer(spider: Spider, flag: String?, id: String?): String {
            var lastError: Throwable? = null
            var raw: String? = null
            for (attempt in 0 until 2) {
                try {
                    raw = spider.playerContent(flag, id, Collections.emptyList())
                    if (!raw.isNullOrBlank()) break
                } catch (t: Throwable) {
                    lastError = unwrap(t)
                    if (PlaybackFailure.requiresNetdiskLogin(lastError.message)) {
                        return loginRequiredPlayerResult()
                    }
                    if (attempt == 0) {
                        try {
                            Thread.sleep(150L)
                        } catch (ie: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw ie
                        }
                    }
                }
            }
            val value = raw?.trim() ?: ""
            if (value.startsWith("{")) {
                val sub = consumeRecentPluginSubtitle(25000L)
                if (sub.isEmpty()) return value
                val result = JSONObject(value)
                if (!result.has("subs") && !result.has("subtitles")) {
                    result.put(
                        "subs",
                        JSONArray().put(JSONObject().put("name", "插件外挂字幕").put("url", sub)),
                    )
                }
                return result.toString()
            }
            return unstructuredPlayerResult(value, id, lastError)
        }

        @Throws(JSONException::class)
        private fun loginRequiredPlayerResult(): String =
            JSONObject()
                .put("url", "")
                .put("parse", 0)
                .put("msg", "来源提示需要登录，请检查对应账号的登录状态")
                .toString()

        @Throws(Exception::class)
        private fun unstructuredPlayerResult(
            initialValue: String,
            id: String?,
            lastError: Throwable?,
        ): String {
            var value = initialValue
            if (value.isEmpty()) {
                if (lastError is Exception) throw lastError
                if (lastError != null) throw IOException(lastError)
                // Some direct-link spiders implement playerContent as a no-op.
                value = id?.trim() ?: ""
            } else if (!Cms.isMedia(value) && !value.startsWith("magnet:?")) {
                var message = "来源未返回有效的播放地址"
                if (value.length <= 200
                    && !value.startsWith("<")
                    && !value.startsWith("[")
                    && !value.startsWith("{")
                    && !value.contains("\n")
                    && !value.contains("\r")
                    && "null" != value
                    && "false" != value
                ) {
                    if (PlaybackFailure.requiresNetdiskLogin(value)) {
                        return loginRequiredPlayerResult()
                    }
                    message = CrashReportStore.sanitize(value)
                }
                return JSONObject().put("url", "").put("parse", 0).put("msg", message).toString()
            }
            if (Cms.isNetdiskSharePage(value)) {
                return JSONObject()
                    .put("url", "")
                    .put("parse", 0)
                    .put("msg", "来源返回了网盘分享页，请重试或切换线路")
                    .toString()
            }
            val direct = Cms.isMedia(value) || value.startsWith("magnet:?")
            return JSONObject().put("url", if (direct) value else "").put("parse", 0).toString()
        }

        @JvmStatic
        fun unwrap(t: Throwable): Throwable {
            var cur = t
            while (cur is InvocationTargetException) {
                cur = cur.cause ?: break
            }
            return cur
        }

        @JvmStatic
        @Throws(Exception::class)
        fun digest(file: File, algorithm: String): String {
            val d = MessageDigest.getInstance(algorithm)
            FileInputStream(file).use { input ->
                val b = ByteArray(8192)
                while (true) {
                    val n = input.read(b)
                    if (n == -1) break
                    d.update(b, 0, n)
                }
            }
            return toLowerHex(d.digest())
        }

        private fun verifiedShaForFile(file: File?): String? {
            if (file == null || !file.exists()) return null
            val abs = file.absolutePath
            val len = file.length()
            val mtime = file.lastModified()
            for (v in VERIFIED_CACHE.values) {
                if (abs == v.path
                    && len == v.length
                    && mtime == v.lastModified
                    && v.sha256.isNotEmpty()
                ) {
                    return v.sha256
                }
            }
            return null
        }

        @JvmStatic
        @Throws(Exception::class)
        fun verifyCachedArtifact(cached: File, sha: String, expectedMd5: String): Boolean {
            if (!cached.exists()) return false
            val v = VERIFIED_CACHE[sha]
            if (v != null && v.matches(cached, sha, expectedMd5)) return true
            val actualSha = digest(cached, "SHA-256")
            if (sha != actualSha) return false
            val actualMd5 = if (expectedMd5.isEmpty()) "" else digest(cached, "MD5")
            if (expectedMd5.isNotEmpty() && expectedMd5 != actualMd5) return false
            VERIFIED_CACHE[sha] = VerifiedArtifact(cached, actualSha, actualMd5)
            return true
        }

        /**
         * Routing hint only. The selector is written after verification in obtain(); loading still
         * verifies the JAR.
         */
        @JvmStatic
        fun selectedContentId(filesDir: File, declaration: String): String? {
            return try {
                val address = RX_MD5_DELIM.split(declaration, 2)[0]
                if (address.startsWith("file:")) {
                    val local = File(URI.create(address)).canonicalFile
                    return if (local.path.startsWith(filesDir.canonicalPath + File.separator)) {
                        verifiedShaForFile(local)
                    } else {
                        null
                    }
                }
                if (!Cms.isHttp(address)) return null
                val folder = File(filesDir, "csp")
                val choice =
                    File(
                        folder,
                        "selection-${hex(declaration.toByteArray(StandardCharsets.UTF_8))}.txt",
                    )
                if (!choice.isFile || choice.length() != 64L) return null
                FileInputStream(choice).use { input ->
                    val id = Cms.read(input, 64)
                    if (RX_SHA256_HEX.matcher(id).matches() && File(folder, "$id.jar").isFile) {
                        id
                    } else {
                        null
                    }
                }
            } catch (_: Exception) {
                null
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun obtain(app: Context, declaration: String?): File {
            if (declaration.isNullOrBlank()) throw IOException("配置没有声明 spider 插件")
            val parts = RX_MD5_DELIM.split(declaration, 2)
            val address = parts[0].trim()
            val md5Token = if (parts.size == 2) parts[1].split(";", limit = 2)[0].trim() else ""
            // An explicit checksum is mandatory when ;md5; is declared.
            if (parts.size == 2 && !RX_MD5_HEX.matcher(md5Token).matches()) {
                throw IOException("插件 MD5 声明无效")
            }
            val expected = if (parts.size == 2) md5Token.lowercase(Locale.ROOT) else ""
            if (address.startsWith("file:")) {
                val localFile = File(URI.create(address))
                val allowedPrefix = app.filesDir.canonicalPath + File.separator
                if (!localFile.exists() || !localFile.canonicalPath.startsWith(allowedPrefix)) {
                    throw IOException("本地 spider 插件不存在或不在受保护目录内")
                }
                if (expected.isNotEmpty() && expected != digest(localFile, "MD5")) {
                    throw IOException("插件 MD5 与配置不一致，已拒绝加载")
                }
                ZipFile(localFile).use { zip ->
                    if (zip.getEntry("classes.dex") == null) {
                        throw IOException("本地插件不含 classes.dex")
                    }
                }
                return localFile
            }
            if (!Cms.isHttp(address)) throw IOException("spider 需要 HTTP(S) 插件地址")
            val prefs = com.poixtig.kino.core.KinoSettingsRepository.bind(app)
            val onlyHttps = prefs.getBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false)
            val isCleartextHttp = address.lowercase(Locale.ROOT).startsWith("http://")
            if (onlyHttps && isCleartextHttp) {
                throw IOException(
                    "安全策略已阻止加载明文 HTTP 插件，请使用 HTTPS 链接或在设置中关闭「仅允许 HTTPS 插件」: $address",
                )
            }
            if (isCleartextHttp && expected.isEmpty()) {
                AppLog.w("CspEngine", "安全警告：正在从明文 HTTP 地址加载未校验 MD5 的 Spider 插件: $address")
                Handler(Looper.getMainLooper()).post {
                    try {
                        Toast.makeText(
                                app,
                                "安全提示：正在从明文 HTTP 地址加载未校验的插件 ($address)",
                                Toast.LENGTH_LONG,
                            )
                            .show()
                    } catch (_: Throwable) {
                    }
                }
            }
            val folder = File(app.filesDir, "csp")
            if (!folder.exists() && !folder.mkdirs()) throw IOException("插件目录不可用")
            val key = hex(declaration.toByteArray(StandardCharsets.UTF_8))
            val lock =
                ARTIFACT_LOCKS[key]
                    ?: run {
                        val candidate = Any()
                        ARTIFACT_LOCKS.putIfAbsent(key, candidate) ?: candidate
                    }
            synchronized(lock) {
                val identity = File(folder, "selection-$key.txt")
                if (identity.exists()) {
                    val sha = FileInputStream(identity).use { input -> Cms.read(input, 128).trim() }
                    if (RX_SHA256_HEX.matcher(sha).matches()) {
                        val cached = File(folder, "$sha.jar")
                        if (verifyCachedArtifact(cached, sha, expected)) return cached
                    }
                }
                val temp = File.createTempFile("incoming-", ".tmp", folder)
                try {
                    var mirrorCandidates =
                        if (expected.isNotEmpty()) {
                            KinoSourceResilience.expandGithubProxyCandidates(address)
                        } else {
                            Collections.singletonList(address)
                        }
                    if (mirrorCandidates.isEmpty()) {
                        mirrorCandidates = Collections.singletonList(address)
                    }
                    var validJarDownloaded = false
                    var actualMd5 = ""
                    var lastDownloadErr: Exception? = null
                    outerMirror@ for (mirrorAddress in mirrorCandidates) {
                        if (onlyHttps && mirrorAddress.lowercase(Locale.ROOT).startsWith("http://")) {
                            continue
                        }
                        for (ua in JAR_DOWNLOAD_UAS) {
                            checkRequest()
                            try {
                                var next = URL(Cms.normalizeHttp(mirrorAddress))
                                var authorization: String? = null
                                if (next.userInfo != null) {
                                    authorization =
                                        Cms.basicAuthorization(
                                            URLDecoder.decode(
                                                next.userInfo.replace("+", "%2B"),
                                                "UTF-8",
                                            ),
                                        )
                                    next = URL(next.protocol, next.host, next.port, next.file)
                                }
                                var done = false
                                var forceDirect = false
                                var redirect = 0
                                while (redirect < 5 && !done) {
                                    checkRequest()
                                    val canFallbackDirect =
                                        !forceDirect && ProxyAddress.hasActiveHttpProxy(next)
                                    val c = ProxyAddress.openHttpConnection(next, forceDirect)
                                    c.connectTimeout = 12000
                                    c.readTimeout = 20000
                                    c.instanceFollowRedirects = false
                                    c.setRequestProperty("User-Agent", ua)
                                    if (authorization != null) {
                                        c.setRequestProperty("Authorization", authorization)
                                    }
                                    RequestScope.attach(c)
                                    try {
                                        val code =
                                            try {
                                                c.responseCode
                                            } catch (proxyIo: ConnectException) {
                                                if (canFallbackDirect) {
                                                    forceDirect = true
                                                    continue
                                                }
                                                throw proxyIo
                                            } catch (proxyIo: SocketTimeoutException) {
                                                if (canFallbackDirect) {
                                                    forceDirect = true
                                                    continue
                                                }
                                                throw proxyIo
                                            }
                                        if (canFallbackDirect
                                            && ProxyAddress.shouldRetryDirectAfterStatus(code)
                                        ) {
                                            forceDirect = true
                                            continue
                                        }
                                        if (code == 301
                                            || code == 302
                                            || code == 303
                                            || code == 307
                                            || code == 308
                                        ) {
                                            val loc =
                                                c.getHeaderField("Location")
                                                    ?: throw IOException("插件重定向无地址")
                                            val target = URL(next, loc)
                                            if (!Cms.isHttp(target.toString())) {
                                                throw IOException("插件重定向协议不受支持")
                                            }
                                            if (onlyHttps
                                                && target.protocol.equals("http", ignoreCase = true)
                                            ) {
                                                throw IOException(
                                                    "安全策略已阻止插件重定向至明文 HTTP 地址: $target",
                                                )
                                            }
                                            if (target.userInfo != null) {
                                                throw IOException("插件重定向不能注入登录凭据")
                                            }
                                            if (!Cms.sameOrigin(next.toString(), target.toString())) {
                                                authorization = null
                                            }
                                            next = target
                                            redirect++
                                            continue
                                        }
                                        if (code < 200 || code >= 300) {
                                            throw IOException("插件下载失败 HTTP $code")
                                        }
                                        c.inputStream.use { input ->
                                            FileOutputStream(temp).use { out ->
                                                val b = ByteArray(8192)
                                                var total = 0
                                                while (true) {
                                                    val n = input.read(b)
                                                    if (n == -1) break
                                                    checkRequest()
                                                    total += n
                                                    if (total > MAX_PLUGIN_BYTES) {
                                                        throw IOException("插件超过 64 MB 限制")
                                                    }
                                                    out.write(b, 0, n)
                                                }
                                            }
                                        }
                                        done = true
                                    } finally {
                                        RequestScope.detach(c)
                                        c.disconnect()
                                    }
                                    redirect++
                                }
                                if (!done) throw IOException("插件重定向次数过多")
                                // Verify ZIP / classes.dex before MD5 so HTML UA-gate pages trigger
                                // UA fallback.
                                val hasDex =
                                    try {
                                        ZipFile(temp).use { zip ->
                                            zip.getEntry("classes.dex") != null
                                        }
                                    } catch (zipErr: Exception) {
                                        throw IOException("插件不是有效 ZIP/JAR（可能被防盗链拦截）", zipErr)
                                    }
                                if (!hasDex) {
                                    throw IOException("插件不含 classes.dex")
                                }
                                actualMd5 = if (expected.isEmpty()) "" else digest(temp, "MD5")
                                if (expected.isNotEmpty() && expected != actualMd5) {
                                    throw IOException("插件 MD5 与配置不一致，已拒绝加载")
                                }
                                validJarDownloaded = true
                                break@outerMirror
                            } catch (err: Exception) {
                                lastDownloadErr = err
                                val msg = err.message ?: ""
                                if (msg.contains("MD5 与配置不一致")
                                    || msg.contains("不含 classes.dex")
                                    || msg.contains("超过 64 MB")
                                    || msg.contains("安全策略已阻止")
                                    || err is UnknownHostException
                                    || err is ConnectException
                                    || err is SocketTimeoutException
                                ) {
                                    break
                                }
                            }
                        }
                    }
                    if (!validJarDownloaded) {
                        if (lastDownloadErr != null) throw lastDownloadErr
                        throw IOException("插件下载失败")
                    }
                    val sha = digest(temp, "SHA-256")
                    val artifact = File(folder, "$sha.jar")
                    if (artifact.exists()) {
                        if (!verifyCachedArtifact(artifact, sha, expected)) {
                            throw IOException("缓存插件摘要不一致")
                        }
                    } else if (!temp.renameTo(artifact)) {
                        throw IOException("无法保存插件")
                    }
                    artifact.setReadOnly()
                    VERIFIED_CACHE[sha] = VerifiedArtifact(artifact, sha, actualMd5)
                    FileOutputStream(identity).use { out ->
                        out.write(sha.toByteArray(StandardCharsets.UTF_8))
                    }
                    return artifact
                } finally {
                    temp.delete()
                }
            }
        }

        @Throws(IOException::class)
        private fun checkRequest() {
            val scope = RequestScope.current()
            if (scope != null) {
                scope.check()
            } else if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun hex(bytes: ByteArray): String =
            toLowerHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}
