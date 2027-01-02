// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoExecutors
import android.app.Application
import android.content.SharedPreferences
import android.text.TextUtils
import android.util.Base64
import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.JSObject
import com.whl.quickjs.wrapper.QuickJSContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream

/** Independent QuickJS host for user-provided ES-module spiders and DRPY rules. */
class JsEngine @JvmOverloads constructor(
    private val app: Application,
    config: Cms.Config?,
    private val site: Cms.Site,
    timeoutMillis: Long = 45000L
) : SourceEngine {

    /** Dispatch handoff after the normal cached download, before any rule execution. */
    internal class DrpyRuleDetected(
        @JvmField val source: String
    ) : IOException("独立 DRPY 规则需要本机规则宿主")

    internal class BytecodeProbe(
        @JvmField val catopMagic: Boolean,
        @JvmField val rawLength: Int,
        @JvmField val originalVersionByte: Int,
        private val payload: ByteArray
    ) {
        fun toQuickJsBytecode(runtimeBcVersion: Byte): ByteArray {
            if (catopMagic) {
                val adapted = ByteArray(payload.size - 4)
                adapted[0] = runtimeBcVersion
                System.arraycopy(payload, 5, adapted, 1, payload.size - 5)
                return adapted
            }
            return payload.clone()
        }
    }

    private class OperationState {
        @Volatile
        var operation: QuickJsDeadline.Operation? = null

        fun cancel() {
            operation?.cancel()
        }
    }

    private fun interface HostCall {
        @Throws(Exception::class)
        fun run(args: Array<Any?>): Any?
    }

    private val proxyKey: String = UUID.randomUUID().toString().replace("-", "")
    private val storage: SharedPreferences
    private val executor: ExecutorService = KinoExecutors.newSingleThreadPool("movie-js-source")
    private val modules = HashMap<String, String>()
    private val approvedExt: Any?
    private val approvedNetdiskCredentials: Map<String, String>
    private val cookies = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
    private var context: QuickJSContext? = null
    private var nativeDeadline: QuickJsDeadline? = null
    private val operationTimeoutMillis: Long

    @Volatile
    private var activeOperation: OperationState? = null
    @Volatile
    private var closed = false
    @Volatile
    private var deadline = 0L
    private var catApi = false
    private var pythonSource = false
    private var catvodModule = false
    @Volatile
    private var initialized = false
    @Volatile
    private var failedOperation = false
    @Volatile
    private var lastHostCancellation: Exception? = null

    init {
        if (timeoutMillis < 100 || timeoutMillis > 45000) {
            throw IllegalArgumentException("Invalid source operation deadline")
        }
        operationTimeoutMillis = timeoutMillis
        approvedExt = NetdiskCookieSync.approvedExt(app, config, site)
        approvedNetdiskCredentials = NetdiskCookieSync.approvedCredentials(app, config, site)
        storage = app.getSharedPreferences("js-source-" + hash(site.key), 0)
        if (!eligible(site)) throw IOException("这个来源不是支持的 JavaScript 模块地址")
        try {
            execute<Unit> {
                initialize()
            }
        } catch (e: Exception) {
            failedOperation = true
            close()
            throw e
        }
    }

    @Throws(Exception::class)
    private fun <T> execute(job: Callable<T>): T {
        if (closed) throw IOException("JavaScript 来源已关闭")
        val scope = RequestScope.current()
        val operation = OperationState()
        val pending: Future<T> = executor.submit(Callable {
            val run = Callable { runOperation(job, operation) }
            if (scope == null) run.call() else scope.call(run)
        })
        val waitBudgetMs = maxOf(operationTimeoutMillis + 3_000L, 6_000L)
        try {
            return pending.get(waitBudgetMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            failedOperation = true
            operation.cancel()
            pending.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: TimeoutException) {
            failedOperation = true
            operation.cancel()
            pending.cancel(true)
            close()
            throw IOException("JavaScript 来源请求超时；请切换来源", e)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is Exception) throw cause
            throw IOException(
                "JavaScript 运行异常：" + (cause?.javaClass?.simpleName ?: "Unknown"),
                cause
            )
        }
    }

    private fun armDeadline() {
        val state = activeOperation
        val nd = nativeDeadline
        if (nd == null || state == null) return
        val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        state.operation = nd.begin(Math.max(1L, remaining))
        val scope = RequestScope.current()
        if (closed || Thread.currentThread().isInterrupted || scope?.cancelled == true) {
            state.cancel()
        }
    }

    @Throws(Exception::class)
    private fun <T> runOperation(job: Callable<T>, state: OperationState): T {
        if (closed) throw IOException("JavaScript 来源已关闭")
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(operationTimeoutMillis)
        activeOperation = state
        lastHostCancellation = null
        val cancelled = Runnable { state.cancel() }
        RequestScope.onCancel(cancelled)
        var unhandledCatvodFailure = false
        try {
            armDeadline()
            return job.call()
        } catch (failure: Exception) {
            if (catvodModule) {
                failedOperation = true
                unhandledCatvodFailure = true
            }
            throw failure
        } catch (failure: Error) {
            if (catvodModule) {
                failedOperation = true
                unhandledCatvodFailure = true
            }
            throw failure
        } finally {
            RequestScope.offCancel(cancelled)
            val reason = state.operation?.finish() ?: 0
            activeOperation = null
            if (reason != 0) {
                failedOperation = true
                close()
                throw IOException(
                    if (reason == 1) "脚本执行超过时间限制，已关闭此来源；请重试重新加载"
                    else "脚本请求已取消，已关闭此来源；请重试重新加载"
                )
            }
            if (unhandledCatvodFailure) close()
        }
    }

    @Throws(IOException::class)
    private fun checkBudget() {
        if (closed || Thread.currentThread().isInterrupted || System.nanoTime() > deadline) {
            throw IOException("JavaScript 请求已取消或超时")
        }
    }

    @Throws(Exception::class)
    private fun initialize() {
        QuickJSLoader.init()
        val ctx = QuickJSContext.create()
        context = ctx
        nativeDeadline = QuickJsDeadline(ctx)
        armDeadline()
        ctx.setMemoryLimit(48 * 1024 * 1024)
        ctx.setMaxStackSize(512 * 1024)
        val global = ctx.globalObject
        bind(global, "__hostRequest") { a -> request(string(a, 0), string(a, 1)) }
        global.setProperty(
            "__hostCatvodRequest",
            JSCallFunction { args ->
                try {
                    request(string(args, 0), string(args, 1), true)
                } catch (failure: Exception) {
                    // Throw on the JavaScript side so net.req/json can implement
                    // their error contract without depending on JNI exception mapping.
                    "{\"__movieTransportError\":" +
                        JSONObject.quote("CatVod request failed: " + failure.javaClass.simpleName) +
                        "}"
                }
            }
        )
        bind(global, "__hostStorage") { a ->
            val ns = string(a, 1)
            val field = string(a, 2)
            val key = ns + "\n" + field
            val operation = string(a, 0)
            if (operation == "get") {
                NetdiskCookieSync.readScriptCredential(
                    approvedNetdiskCredentials,
                    key,
                    '\n',
                    storage.getString(key, "") ?: ""
                )
            } else {
                val isReservedCredential =
                    NetdiskCookieSync.readScriptCredential(approvedNetdiskCredentials, key, '\n', "\u0000") != "\u0000"
                val valStr = if (operation == "delete") "" else string(a, 3)
                if (isReservedCredential || key.length > 256 || valStr.length > 65536) {
                    ""
                } else {
                    if (operation == "delete") storage.edit().remove(key).apply()
                    else storage.edit().putString(key, valStr).apply()
                    ""
                }
            }
        }
        bind(global, "__hostHtml") { a -> html(string(a, 0), string(a, 1), string(a, 2)) }
        bind(global, "__hostJoin") { a ->
            val base = string(a, 0)
            val part = string(a, 1)
            if (part.isEmpty()) base
            else if (Cms.isHttp(part) || part.startsWith("magnet:") || part.startsWith("data:")) part
            else {
                try {
                    URL(URL(base), part).toString()
                } catch (e: Exception) {
                    part
                }
            }
        }
        bind(global, "__hostBase64") { a ->
            val encode = java.lang.Boolean.TRUE == a[1]
            if (encode) {
                Base64.encodeToString(
                    string(a, 0).toByteArray(StandardCharsets.ISO_8859_1),
                    Base64.NO_WRAP
                )
            } else {
                String(
                    Base64.decode(string(a, 0), Base64.DEFAULT),
                    StandardCharsets.ISO_8859_1
                )
            }
        }
        bind(global, "__hostEncode") { a -> URLEncoder.encode(string(a, 0), string(a, 1)) }
        bind(global, "__hostDecode") { a -> URLDecoder.decode(string(a, 0), string(a, 1)) }
        bind(global, "__hostSleep") { a ->
            val ms = (a[0] as Number).toLong()
            if (ms < 0 || ms > 5000) throw IOException("脚本等待超过限制")
            Thread.sleep(ms)
            checkBudget()
            null
        }
        global.setProperty("__proxyAddress", proxyAddress(false))
        ctx.evaluate(asset("js-host/bootstrap.js"), "host-bootstrap.js")
        ctx.evaluate(proxyHelpers(), "host-proxy.js")
        ctx.evaluate(
            "(()=>{const request=__hostCatvodRequest,base=" +
                JSONObject.quote(proxyAddress(false)) +
                ";const proxy=params=>{let url=base;for(const key of Object.keys(params)){" +
                "if(['do','site','sitekey','_kino_token','_mm_token'].includes(key.toLowerCase()))throw new TypeError('reserved proxy parameter');" +
                "if(typeof params[key]!=='string')throw new TypeError('proxy values must be strings');" +
                "url+='&'+encodeURIComponent(key)+'='+encodeURIComponent(params[key]);}return url;};" +
                "Object.defineProperty(globalThis,'__movieCatvodBridge',{value:Object.freeze({siteKey:" +
                JSONObject.quote(proxyKey) +
                ",request:(url,options)=>{const result=JSON.parse(request(url,JSON.stringify(options)));" +
                "if(result.__movieTransportError)throw new Error(result.__movieTransportError);return result;}," +
                "proxyUrl:params=>proxy(params)}),writable:false,configurable:false});})();",
            "catvod-bridge.js"
        )
        ctx.evaluate(asset("js-host/module-interop.js"), "module-interop.js")
        ctx.evaluate(asset("js-host/crypto-js.js"), "crypto-js.js")
        ctx.setModuleLoader(object : QuickJSContext.DefaultModuleLoader() {
            override fun moduleNormalizeName(parent: String, name: String): String {
                return normalizeModuleName(parent, name)
            }

            override fun getModuleStringCode(name: String): String {
                return try {
                    module(name)
                } catch (e: Exception) {
                    if (isCancellationOrTimeout(e)) {
                        lastHostCancellation = e
                    }
                    throw IllegalStateException("JS module load failed: " + e.javaClass.simpleName, e)
                }
            }
        })
        val inlinePython = "csp_LocalPython" == site.api
        val checkedScript = site.ext is JSONObject && (site.ext as JSONObject).has("_mm_entrySource")
        if (checkedScript) {
            modules[site.api] = Cms.optSafeString(site.ext as JSONObject, "_mm_entrySource", "")
        }
        val spiderOptions = JSONObject()
            .put("rawExtension", if (site.ext is String) site.ext else JSONObject.NULL)
            .toString()
        val pythonPackage = if (!inlinePython &&
            stripQueryOrFragment(site.api).lowercase(Locale.ROOT).endsWith(".py")
        ) {
            LocalSourcePackage.pythonPackage(app.filesDir, site.api)
        } else {
            null
        }
        val source = when {
            pythonPackage != null -> pythonPackage.source
            inlinePython -> site.ext as String
            else -> module(site.api)
        }
        if (!inlinePython && !isQuickJsBytecode(source) && Cms.looksLikeDrpyRule(source)) {
            throw DrpyRuleDetected(source)
        }
        catApi = !isQuickJsBytecode(source) &&
            source.contains("__jsEvalReturn") &&
            !isEsModule(source)
        if (inlinePython || stripQueryOrFragment(site.api).lowercase(Locale.ROOT).endsWith(".py")) {
            throw IOException("Python 爬虫源由内置 CPython 3.11 引擎原生运行")
        } else {
            try {
                when {
                    isQuickJsBytecode(source) -> initializeBytecodeSpider(source, spiderOptions)
                    catApi -> {
                        ctx.evaluate(source, site.api)
                        ctx.evaluate(
                            "globalThis.__movieSpider=__movieSelectSpider(__jsEvalReturn(),{preserveInit:true});"
                        )
                    }
                    isEsModule(source) -> {
                        ctx.evaluateModule(
                            "import * as spider from " +
                                JSONObject.quote(site.api) +
                                ";globalThis.__movieSpider=__movieSelectSpider(spider," +
                                spiderOptions +
                                ");",
                            site.api + ".host-entry.mjs"
                        )
                        if (java.lang.Boolean.TRUE == global.getProperty("__movieCatApi")) {
                            catApi = true
                        }
                    }
                    isCommonJs(source) -> {
                        bind(global, "__hostCommonJsModule") { args ->
                            commonJsModule(string(args, 0), string(args, 1))
                        }
                        ctx.evaluate(
                            "globalThis.__movieSpider=__movieSelectSpider(__movieLoadCommonJS(" +
                                JSONObject.quote(site.api) +
                                ",(name,parent)=>JSON.parse(__hostCommonJsModule(name,parent)))," +
                                spiderOptions +
                                ");void 0;",
                            "commonjs-entry.js"
                        )
                    }
                    !checkedScript && !hasRecognizedScriptExtension(site.api) -> {
                        throw IOException("脚本类型无法识别：未检测到有效的 JavaScript Spider 入口")
                    }
                    else -> {
                        throw IOException("脚本没有兼容的 Spider 模块入口；DRPY rule 需要对应宿主适配")
                    }
                }
            } catch (e: Exception) {
                if (!checkedScript && !hasRecognizedScriptExtension(site.api)) {
                    throw rethrowOrWrapScriptLoadFailure(site, false, false, e, lastHostCancellation)
                }
                lastHostCancellation?.let { throw it }
                throw e
            }
        }
        val ext: Any = if (inlinePython || checkedScript || approvedExt == null) "" else approvedExt
        var value = if (ext is JSONObject || ext is JSONArray) {
            ext.toString()
        } else {
            JSONObject.quote(ext.toString())
        }
        if (catApi) value = "{stype:3,skey:" + JSONObject.quote(site.key) + ",ext:" + value + "}"
        try {
            evaluateSettled(
                ctx,
                "(async()=>{if(typeof __movieSpider.init==='function') await __movieSpider.init(" +
                    value +
                    ");if(typeof __movieSpider.getRule==='function'){const r=await __movieSpider.getRule();if(!r||(!r.host&&!r.title&&!r.class_name))throw new Error('DRPY rule failed to initialize');}})()",
                "source-init.js"
            )
        } catch (e: Exception) {
            if (!inlinePython && !checkedScript && !hasRecognizedScriptExtension(site.api)) {
                throw rethrowOrWrapScriptLoadFailure(site, false, false, e, lastHostCancellation)
            }
            lastHostCancellation?.let { throw it }
            throw e
        }
        checkBudget()
        initialized = true
    }

    @Throws(Exception::class)
    private fun initializeBytecodeSpider(source: String, spiderOptions: String) {
        val ctx = context ?: throw IOException("JavaScript 上下文未初始化")
        val probe = probeQuickJsBytecode(source)
        val probeCompiled = ctx.compile("0;", "bc-version-probe.js")
        val runtimeBcVersion: Byte =
            if (probeCompiled != null && probeCompiled.isNotEmpty()) probeCompiled[0] else 2.toByte()
        val entryBytecode = probe.toQuickJsBytecode(runtimeBcVersion)
        ctx.setModuleLoader(object : QuickJSContext.BytecodeModuleLoader() {
            override fun moduleNormalizeName(parent: String, name: String): String {
                return normalizeModuleName(parent, name)
            }

            override fun getModuleBytecode(name: String): ByteArray {
                return try {
                    if (name == site.api) return entryBytecode
                    val modSource = module(name)
                    if (isQuickJsBytecode(modSource)) {
                        decodeQuickJsBytecode(modSource, runtimeBcVersion)
                    } else {
                        ctx.compileModule(modSource, name)
                    }
                } catch (e: Exception) {
                    if (isCancellationOrTimeout(e)) {
                        lastHostCancellation = e
                    }
                    throw IllegalStateException(
                        "JS bytecode module load failed: " + e.javaClass.simpleName,
                        e
                    )
                }
            }
        })
        try {
            try {
                ctx.evaluateModule(
                    "import * as spider from " +
                        JSONObject.quote(site.api) +
                        ";globalThis.__movieSpider=__movieSelectSpider(spider," +
                        spiderOptions +
                        ");",
                    site.api + ".host-entry.mjs"
                )
            } catch (moduleErr: Exception) {
                ctx.execute(entryBytecode)
                ctx.evaluate(
                    "if(typeof __jsEvalReturn==='function'){" +
                        "globalThis.__movieCatApi=true;" +
                        "globalThis.__movieSpider=__movieSelectSpider(__jsEvalReturn(),{preserveInit:true});" +
                        "}else if(globalThis.__JS_SPIDER__){" +
                        "if(globalThis.__JS_SPIDER__.is_cat)globalThis.__movieCatApi=true;" +
                        "globalThis.__movieSpider=__movieSelectSpider(globalThis.__JS_SPIDER__," +
                        spiderOptions +
                        ");" +
                        "}else{throw new Error(" +
                        JSONObject.quote(moduleErr.message.toString()) +
                        ");}",
                    "bytecode-global-entry.js"
                )
            }
            if (java.lang.Boolean.TRUE == ctx.globalObject.getProperty("__movieCatApi")) {
                catApi = true
            }
        } catch (e: Exception) {
            lastHostCancellation?.let { throw it }
            val tag = if (probe.catopMagic) "//bb/CATOP" else "//bb/v" + probe.originalVersionByte
            throw IOException(
                "QuickJS 预编译字节码 (" +
                    tag +
                    ", runtime v" +
                    (runtimeBcVersion.toInt() and 0xff) +
                    ") 与当前宿主引擎字节码格式不兼容: " +
                    e.message,
                e
            )
        }
    }

    @Throws(Exception::class)
    private fun commonJsModule(reference: String, parent: String): String {
        if (!(reference.startsWith(".") || Cms.isHttp(reference) || reference.startsWith("file://"))) {
            throw IOException("CommonJS 不提供 Node 内置模块：$reference")
        }
        val resolved = Cms.resolve(parent, reference)
        val candidates = commonJsCandidates(resolved)
        var missing: Exception? = null
        for (candidate in candidates) {
            try {
                return JSONObject()
                    .put("name", candidate)
                    .put("source", module(candidate))
                    .toString()
            } catch (error: FileNotFoundException) {
                missing = error
            } catch (error: IOException) {
                // A missing local candidate may use another standard suffix.
                // Do not turn a network/auth/timeout error into unrelated requests.
                if (!candidate.startsWith("file://") || File(URI.create(candidate)).exists()) {
                    throw error
                }
                missing = error
            }
        }
        throw IOException("CommonJS 依赖未找到：$reference", missing)
    }

    private fun bind(global: JSObject, name: String, call: HostCall) {
        global.setProperty(
            name,
            JSCallFunction { args ->
                try {
                    checkBudget()
                    call.run(args)
                } catch (e: Exception) {
                    if (isCancellationOrTimeout(e)) {
                        lastHostCancellation = e
                    }
                    throw IllegalStateException(e.message, e)
                }
            }
        )
    }

    @Throws(IOException::class)
    private fun asset(path: String): String {
        app.assets.open(path).use { input ->
            return String(read(input, 1024 * 1024), StandardCharsets.UTF_8)
        }
    }

    private fun tryAsset(path: String): String? {
        return try {
            asset(path)
        } catch (_: IOException) {
            null
        }
    }

    @Throws(Exception::class)
    private fun module(name: String): String {
        modules[name]?.let { return it }
        if (modules.size >= 64) throw IOException("JS 模块数量超过限制")
        val libTarget = resolveAssetLibTarget(name)
        var found: String? = null
        when {
            name == "catvod" -> {
                catvodModule = true
                found = asset("js-host/catvod.mjs")
            }
            name == "kino:catvod-crypto" || name == "marco:catvod-crypto" -> {
                found = "const module={exports:{}};let exports=module.exports;\n" +
                    asset("js-host/crypto-js.js") +
                    "\nexport default module.exports;"
            }
            libTarget != null -> {
                found = if (libTarget.startsWith("asset:")) {
                    asset(libTarget.substring(6))
                } else {
                    libTarget.substring(7)
                }
            }
            name.startsWith("assets://js-host/") -> {
                found = asset(name.substring(9))
            }
            name.startsWith("assets://js/lib/") -> {
                var rel = stripQueryOrFragment(name.substring("assets://js/lib/".length))
                while (rel.startsWith("/")) rel = rel.substring(1)
                if (rel.isEmpty() || rel.contains("..")) {
                    throw IOException("不支持的 JS 公共库路径")
                }
                found = tryAsset("js/lib/$rel")
                if (found == null && site.api != null && site.api.startsWith("file://")) {
                    val baseDir = File(URI.create(site.api)).canonicalFile.parentFile
                    val allowedPrefix = app.filesDir.canonicalPath + File.separator
                    val baseName = rel.substring(rel.lastIndexOf('/') + 1)
                    for (sub in arrayOf("lib/$rel", baseName)) {
                        val candidate = File(baseDir, sub).canonicalFile
                        if (candidate.isFile && candidate.path.startsWith(allowedPrefix)) {
                            FileInputStream(candidate).use { input ->
                                found = String(read(input, 2 * 1024 * 1024), StandardCharsets.UTF_8)
                            }
                            break
                        }
                    }
                }
                if (found == null && Cms.isHttp(site.api)) {
                    val baseName = rel.substring(rel.lastIndexOf('/') + 1)
                    val libUrl = URL(URL(site.api), "lib/$rel").toString()
                    val flatUrl = URL(URL(site.api), baseName).toString()
                    found = try {
                        download(libUrl)
                    } catch (notInLibDir: FileNotFoundException) {
                        if (flatUrl == libUrl) throw notInLibDir
                        download(flatUrl)
                    }
                }
                if (found == null) {
                    throw FileNotFoundException("未找到 JS 公共依赖库：$name")
                }
            }
            Cms.isHttp(name) -> found = download(name)
            name.startsWith("file://") -> {
                val localFile = File(URI.create(name))
                val allowedPrefix = app.filesDir.canonicalPath + File.separator
                if (!localFile.isFile || !localFile.canonicalPath.startsWith(allowedPrefix)) {
                    throw IOException("本地 JS 模块路径不可用")
                }
                FileInputStream(localFile).use { input ->
                    found = String(read(input, 2 * 1024 * 1024), StandardCharsets.UTF_8)
                }
            }
            else -> throw IOException("不支持的 JS 模块路径")
        }
        val resolved = found ?: throw IOException("不支持的 JS 模块路径")
        modules[name] = resolved
        return resolved
    }

    @Throws(Exception::class)
    private fun download(address: String): String {
        val cache = File(app.cacheDir, "js-modules")
        cache.mkdirs()
        val cached = File(cache, hash(address) + ".js")
        if (cached.isFile && System.currentTimeMillis() - cached.lastModified() < 24 * 60 * 60 * 1000L) {
            FileInputStream(cached).use { input ->
                return String(read(input, 2 * 1024 * 1024), StandardCharsets.UTF_8)
            }
        }
        val response = JSONObject(request(address, "{}"))
        val code = response.getInt("code")
        if (code == 404) throw FileNotFoundException("JS 模块返回 HTTP 404")
        if (code < 200 || code >= 300) throw IOException("JS 模块返回 HTTP $code")
        val codeText = response.getString("content")
        if (codeText.length > 2 * 1024 * 1024) throw IOException("JS 模块超过大小限制")
        if (codeText.trim().lowercase(Locale.ROOT).startsWith("<!doctype html")) {
            throw IOException("JS 模块返回网页")
        }
        FileOutputStream(cached).use { out ->
            out.write(codeText.toByteArray(StandardCharsets.UTF_8))
        }
        return codeText
    }

    @Throws(Exception::class)
    private fun request(address: String, options: String, catvod: Boolean = false): String {
        checkBudget()
        val opts = JSONObject(if (options.isEmpty()) "{}" else options)
        if (catvod) validateCatvodOptions(opts)
        var inputHeaders = opts.optJSONObject("headers")
        var method = opts.optString("method", "GET").uppercase(Locale.ROOT)
        if (!ALLOWED_METHODS.contains(method) && !(catvod && method == "OPTIONS")) {
            throw IOException("不支持的请求方式")
        }
        val requestDeadline = if (catvod && opts.has("callTimeout")) {
            Math.min(
                deadline,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(opts.getLong("callTimeout"))
            )
        } else {
            deadline
        }
        var next = URL(Cms.normalizeHttp(address))
        var urlAuthorization: String? = null
        if (next.userInfo != null) {
            val credentials = URLDecoder.decode(next.userInfo.replace("+", "%2B"), "UTF-8")
            urlAuthorization = "Basic " + Base64.encodeToString(
                credentials.toByteArray(StandardCharsets.UTF_8),
                Base64.NO_WRAP
            )
            // Credentials belong in the header, never in a transport or returned response URL.
            next = URL(next.protocol, next.host, next.port, next.file)
        }
        var forwardCookies = !catvod
        var body: ByteArray? = null
        var payload = opts.opt("body")
        if (payload == null) payload = opts.opt("data")
        val maxRequestBytes = 6 * 1024 * 1024
        if (opts.has("bodyBase64")) {
            val encodedValue = opts.opt("bodyBase64")
            if (opts.has("data") || opts.has("body") || encodedValue !is String) {
                throw IOException("脚本二进制请求体参数无效")
            }
            if (encodedValue.length > ((maxRequestBytes + 2) / 3) * 4) {
                throw IOException("脚本请求体过大")
            }
            if (encodedValue.length % 4 != 0 || NON_BASE64_CHAR.matcher(encodedValue).find()) {
                throw IOException("脚本二进制请求体 Base64 无效")
            }
            body = try {
                Base64.decode(encodedValue, Base64.DEFAULT)
            } catch (invalid: IllegalArgumentException) {
                throw IOException("脚本二进制请求体 Base64 无效", invalid)
            }
            if (Base64.encodeToString(body, Base64.NO_WRAP) != encodedValue) {
                throw IOException("脚本二进制请求体 Base64 无效")
            }
        } else if (payload is JSONObject) {
            val postType = opts.optString("postType", "").trim().lowercase(Locale.ROOT)
            var explicitContentType = ""
            if (inputHeaders != null) {
                val hKeys = inputHeaders.keys()
                while (hKeys.hasNext()) {
                    val hk = hKeys.next()
                    if ("content-type".equals(hk, ignoreCase = true)) {
                        explicitContentType = inputHeaders.optString(hk, "").lowercase(Locale.ROOT)
                        break
                    }
                }
            }
            val sendAsForm = "form" == postType ||
                "form-data" == postType ||
                explicitContentType.contains("application/x-www-form-urlencoded")
            if (sendAsForm) {
                val form = StringBuilder()
                val keys = payload.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (form.isNotEmpty()) form.append('&')
                    form.append(URLEncoder.encode(key, "UTF-8"))
                        .append('=')
                        .append(URLEncoder.encode(payload.optString(key), "UTF-8"))
                }
                body = form.toString().toByteArray(StandardCharsets.UTF_8)
            } else {
                body = payload.toString().toByteArray(StandardCharsets.UTF_8)
                if (explicitContentType.isEmpty()) {
                    if (inputHeaders == null) inputHeaders = JSONObject()
                    inputHeaders.put("Content-Type", "application/json; charset=UTF-8")
                }
            }
        } else if (payload != null && payload !== JSONObject.NULL) {
            body = payload.toString().toByteArray(StandardCharsets.UTF_8)
        }
        if (body != null && body.size > maxRequestBytes) throw IOException("脚本请求体过大")
        if (catvod && body != null && (method == "GET" || method == "HEAD")) {
            throw IOException("CatVod 请求方法不能携带正文")
        }
        for (redirect in 0 until 6) {
            checkBudget()
            if (catvod && System.nanoTime() >= requestDeadline) {
                throw SocketTimeoutException("CatVod 请求超时")
            }
            val connection = ProxyAddress.openHttpConnection(next)
            connection.instanceFollowRedirects = false
            val remaining = Math.max(
                1L,
                TimeUnit.NANOSECONDS.toMillis(requestDeadline - System.nanoTime())
            ).toInt()
            val requested = opts.optInt("timeout", 15000)
            val timeout = Math.max(
                1,
                Math.min(remaining, Math.min(if (requested > 0) requested else 15000, 20000))
            )
            connection.connectTimeout = timeout
            connection.readTimeout = timeout
            connection.requestMethod = method
            connection.setRequestProperty("User-Agent", Cms.USER_AGENT)
            var explicitAuthorization = false
            if (inputHeaders != null) {
                val keys = inputHeaders.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val v = inputHeaders.optString(key)
                    if (!key.contains("\r") && !key.contains("\n") &&
                        !v.contains("\r") && !v.contains("\n")
                    ) {
                        connection.setRequestProperty(key, v)
                        if (key.equals("Authorization", ignoreCase = true)) {
                            explicitAuthorization = true
                        }
                    }
                }
            }
            if (!explicitAuthorization && urlAuthorization != null) {
                connection.setRequestProperty("Authorization", urlAuthorization)
            }
            val uri = next.toURI()
            if (forwardCookies) {
                for ((k, v) in cookies.get(uri, HashMap())) {
                    if (v.isNotEmpty() && connection.getRequestProperty(k) == null) {
                        connection.setRequestProperty(k, TextUtils.join("; ", v))
                    }
                }
            }
            var transportDeadline: ScheduledFuture<*>? = null
            try {
                RequestScope.attach(connection)
                if (catvod) {
                    transportDeadline = REQUEST_TIMEOUTS.schedule(
                        { connection.disconnect() },
                        remaining.toLong(),
                        TimeUnit.MILLISECONDS
                    )
                }
                if (body != null && method != "GET" && method != "HEAD") {
                    connection.doOutput = true
                    connection.outputStream.use { output ->
                        output.write(body)
                    }
                }
                val code = connection.responseCode
                if (!catvod) cookies.put(uri, connection.headerFields)
                if (REDIRECT_CODES.contains(code) && opts.optInt("redirect", 1) != 0) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("JS 重定向缺少地址")
                    val redirected = URL(next, location)
                    if (!Cms.isHttp(redirected.toString())) throw IOException("JS 重定向协议不支持")
                    if (redirected.userInfo != null) {
                        throw IOException("JS 重定向地址不能包含用户名密码")
                    }
                    val nextPort = if (next.port < 0) next.defaultPort else next.port
                    val redirPort = if (redirected.port < 0) redirected.defaultPort else redirected.port
                    val sameOrigin = next.protocol.equals(redirected.protocol, ignoreCase = true) &&
                        next.host.equals(redirected.host, ignoreCase = true) &&
                        nextPort == redirPort
                    if (!sameOrigin) {
                        urlAuthorization = null
                        forwardCookies = false
                        if (inputHeaders != null) {
                            val forwarded = JSONObject()
                            val keys = inputHeaders.keys()
                            while (keys.hasNext()) {
                                val key = keys.next()
                                if (!key.equals("Authorization", ignoreCase = true) &&
                                    !key.equals("Proxy-Authorization", ignoreCase = true) &&
                                    !key.equals("Cookie", ignoreCase = true) &&
                                    !key.equals("Cookie2", ignoreCase = true)
                                ) {
                                    forwarded.put(key, inputHeaders.opt(key))
                                }
                            }
                            inputHeaders = forwarded
                        }
                    }
                    next = redirected
                    if (code == 303 || (code == 302 && method == "POST")) {
                        method = "GET"
                        body = null
                    }
                    continue
                }
                val headers = JSONObject()
                for ((k, v) in connection.headerFields) {
                    if (k != null) {
                        headers.put(k.lowercase(Locale.ROOT), TextUtils.join(", ", v))
                    }
                }
                var stream: InputStream? = if (code >= 400) connection.errorStream else connection.inputStream
                val compression = connection.contentEncoding
                if (stream != null && "gzip".equals(compression, ignoreCase = true)) {
                    stream = GZIPInputStream(stream)
                } else if (stream != null && "deflate".equals(compression, ignoreCase = true)) {
                    stream = InflaterInputStream(stream)
                }
                val bytes = if (stream == null) {
                    ByteArray(0)
                } else {
                    stream.use { input ->
                        read(input, if (catvod) 6 * 1024 * 1024 else 8 * 1024 * 1024)
                    }
                }
                if (catvod && System.nanoTime() >= requestDeadline) {
                    throw SocketTimeoutException("CatVod 请求超时")
                }
                val response = JSONObject()
                response.put("code", code)
                response.put("headers", headers)
                response.put("url", next.toString())
                val bufferMode = opts.optInt("buffer", 0)
                when (bufferMode) {
                    2 -> response.put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    1 -> {
                        if (bytes.size > 1024 * 1024) {
                            throw IOException("Binary array response exceeds 1 MiB limit; use buffer=2")
                        }
                        val numbers = JSONArray()
                        for (b in bytes) numbers.put(b.toInt() and 255)
                        response.put("content", numbers)
                    }
                    else -> {
                        var encoding = opts.optString("encoding", "UTF-8")
                        val charset = CHARSET_PATTERN.matcher(headers.optString("content-type"))
                        if (charset.find()) {
                            encoding = (charset.group(1) ?: "UTF-8").replace("\"", "")
                        }
                        if (!Charset.isSupported(encoding)) encoding = "UTF-8"
                        response.put("content", String(bytes, Charset.forName(encoding)))
                    }
                }
                return response.toString()
            } finally {
                if (transportDeadline != null) {
                    transportDeadline.cancel(false)
                    // API 23-compatible removal avoids retaining completed connections
                    // (and their buffers) until the original operation deadline.
                    if (transportDeadline is Runnable) {
                        REQUEST_TIMEOUTS.remove(transportDeadline)
                    }
                }
                RequestScope.detach(connection)
                connection.disconnect()
            }
        }
        throw IOException("JS 请求重定向过多")
    }

    @Throws(Exception::class)
    private fun call(function: String, vararg args: Any?): String {
        return execute(Callable {
            val a = JSONArray()
            for (value in args) a.put(value)
            var invocation = "(()=>{const fn=__movieSpider[" +
                JSONObject.quote(function) +
                "];if(typeof fn!=='function')throw new Error('Spider API is missing: ' + " +
                JSONObject.quote(function) +
                ");return fn.apply(__movieSpider," +
                a.toString() +
                ");})()"
            if (function == "proxy") {
                invocation = "Promise.resolve($invocation).then(__movieEncodeProxyResult)"
            }
            val ctx = context ?: throw IOException("JavaScript 来源已关闭")
            val result = evaluateSettled(ctx, invocation, "source-$function.js")
            checkBudget()
            if (result !is String || result.isEmpty()) {
                throw IOException("JS 来源未返回数据")
            }
            result
        })
    }

    @Throws(Exception::class)
    override fun home(): String = call("home", true)

    @Throws(Exception::class)
    override fun homeVideos(): String = call("homeVod")

    @Throws(Exception::class)
    override fun liveContent(url: String?): String = call("liveContent", url ?: "")

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String = category(id, page, Collections.emptyMap())

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String =
        call("category", id ?: "", page, true, JSONObject(filters ?: emptyMap<String, String>()))

    @Throws(Exception::class)
    override fun detail(id: String?): String =
        call("detail", if (catApi) JSONArray().put(id ?: "") else (id ?: ""))

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String = call("search", keyword ?: "", false, page)

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        normalizePlayerResult(call("play", flag ?: "", id ?: "", JSONArray()))

    @Throws(Exception::class)
    override fun action(action: String?): String = call("action", action ?: "")

    override fun requiresExternalRuntime(): Boolean = true

    @Throws(Exception::class)
    fun proxy(params: Map<String, String>): Array<Any> =
        decodeProxyResponse(call("proxy", JSONObject(params)))

    private fun proxyAddress(python: Boolean): String {
        return ProxyAddress.base() +
            "/proxy?do=" +
            (if (python) "py&siteKey=" else "js&site=") +
            proxyKey +
            (if (ProxyAddress.token.isEmpty()) "" else "&_kino_token=" + ProxyAddress.token)
    }

    internal fun activate() {
        synchronized(ACTIVE) {
            if (closed) throw IllegalStateException("JS source closed")
            val previous = CURRENT.put(site.key, this)
            ACTIVE[proxyKey] = this
            if (previous != null && previous !== this) previous.close()
        }
    }

    override fun isClosed(): Boolean = closed

    override fun close() {
        synchronized(ACTIVE) {
            if (closed) return
            closed = true
            ACTIVE.remove(proxyKey, this)
            CURRENT.remove(site.key, this)
        }
        val running = activeOperation
        val destroySource = initialized && catvodModule && !failedOperation && running == null
        running?.cancel()
        try {
            executor.execute {
                try {
                    val ctx = context
                    val nd = nativeDeadline
                    if (destroySource && !failedOperation && ctx != null && nd != null) {
                        val cleanup = nd.begin(Math.min(500L, operationTimeoutMillis))
                        try {
                            // Route is already revoked and all host calls reject closed sources.
                            // Cleanup cannot start new network work or revive a cancelled source.
                            evaluateSettled(
                                ctx,
                                "typeof __movieSpider.destroy==='function'?__movieSpider.destroy():undefined",
                                "source-destroy.js"
                            )
                        } finally {
                            cleanup.finish()
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    nativeDeadline?.close()
                    nativeDeadline = null
                    context?.destroy()
                    context = null
                    modules.clear()
                    try {
                        cookies.cookieStore.removeAll()
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
        executor.shutdown()
    }

    companion object {
        private val RX_AND_AND = Pattern.compile("&&")
        private val RX_DASH_DASH = Pattern.compile("--")
        private val ACTIVE = ConcurrentHashMap<String, JsEngine>()
        private val CURRENT = ConcurrentHashMap<String, JsEngine>()

        @JvmStatic
        fun trimIdleEngines(keepSiteKey: String? = null) {
            val toClose = ArrayList<JsEngine>()
            synchronized(ACTIVE) {
                for ((k, eng) in CURRENT) {
                    if (keepSiteKey == null || k != keepSiteKey) {
                        toClose.add(eng)
                    }
                }
            }
            for (eng in toClose) {
                try {
                    eng.close()
                } catch (_: Throwable) {
                }
            }
        }
        private val REQUEST_TIMEOUTS = createRequestTimeouts()
        private val LINE_BREAK = Pattern.compile("\\r?\\n")
        private val COMMONJS_PATTERN =
            Pattern.compile("\\b(?:module\\s*\\.\\s*exports\\b|exports\\s*(?:\\.|\\[))")
        private val ESMODULE_PATTERN = Pattern.compile(
            "(?:^|[;\\n])\\s*(?:export\\s*(?:default\\b|(?:async\\s+)?function\\b|class\\b|const\\b|let\\b|var\\b|\\{|\\*)|import(?=\\s|['\"{*]))",
            Pattern.MULTILINE
        )
        private val SCRIPT_EXT_PATTERN = Pattern.compile(".*\\.(m?js|py)")
        private val ASSET_JS_JSON_EXT = Pattern.compile(".*\\.(m?js|json)$")
        private val HEADER_NAME_LOWER = Pattern.compile("[!#$%&'*+.^_`|~0-9a-z-]+")
        private val HEADER_VALUE_INVALID = Pattern.compile("(?s).*[\\r\\n\\x00].*")
        private val NON_BASE64_CHAR = Pattern.compile("[^A-Za-z0-9+/=]")
        private val CHARSET_PATTERN = Pattern.compile("charset=([^;\\s]+)", Pattern.CASE_INSENSITIVE)
        private val ALT_OR_SPLIT = Pattern.compile("\\|\\|")
        private val WHITESPACE_RUN = Pattern.compile("\\s+")
        private val CSS_EQ_PATTERN = Pattern.compile("^(.*?):eq\\((-?\\d+)\\)$")
        private val MEDIA_PATH_EXT = Pattern.compile(".*\\.(mp4|m3u8|mpd|flv|m4a|mp3|webm)$")
        private val MIME_TYPE_PATTERN = Pattern.compile(
            "[!#$%&'*+.^_`|~0-9A-Za-z-]+/[!#$%&'*+.^_`|~0-9A-Za-z-]+(?: *;[^\\r\\n]*)?"
        )
        private val CONTROL_OR_NON_ASCII = Pattern.compile("[\\x00-\\x1f\\x7f-\\uffff]")
        private val HEADER_NAME_TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        private val PROXY_HEADER_VALUE_INVALID =
            Pattern.compile("[\\x00-\\x08\\x0a-\\x1f\\x7f\\u0100-\\uffff]")
        private val DATA_BASE64_PREFIX = Pattern.compile("data:[\\x20-\\x7e]*;base64")
        private val BASE64_WS = Pattern.compile("[ \\t\\r\\n]")
        private val BASE64_STRICT = Pattern.compile("[A-Za-z0-9+/]*={0,2}")

        private val CATVOD_OPTION_KEYS = setOf(
            "method", "headers", "buffer", "redirect", "timeout", "cookie", "bodyBase64", "callTimeout"
        )
        private val CATVOD_FORBIDDEN_HEADERS = setOf(
            "host", "content-length", "connection", "transfer-encoding",
            "upgrade", "trailer", "te", "proxy-connection"
        )
        private val ALLOWED_METHODS = setOf("GET", "POST", "HEAD", "PUT", "DELETE", "PATCH")
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        private fun stripBomAndTrim(s: String): String {
            val t = s.trim()
            return if (t.isNotEmpty() && t[0] == '\uFEFF') t.substring(1).trim() else t
        }

        private fun stripQueryOrFragment(s: String): String {
            val q = s.indexOf('?')
            val h = s.indexOf('#')
            var end = s.length
            if (q in 0 until end) end = q
            if (h in 0 until end) end = h
            return if (end == s.length) s else s.substring(0, end)
        }

        private fun createRequestTimeouts(): ScheduledThreadPoolExecutor =
            KinoExecutors.newScheduledPool(
                namePrefix = "movie-catvod-http-deadline",
                coreThreads = 1,
                removeOnCancel = true,
            )

        @JvmStatic
        fun isQuickJsBytecode(source: String?): Boolean {
            if (source == null) return false
            return stripBomAndTrim(source).startsWith("//bb")
        }

        @JvmStatic
        @Throws(IOException::class)
        internal fun probeQuickJsBytecode(source: String?): BytecodeProbe {
            if (source == null || !isQuickJsBytecode(source)) {
                throw IOException("不是有效的 QuickJS //bb 字节码脚本")
            }
            val trimmed = stripBomAndTrim(source)
            val body = trimmed.substring(4)
            val b64 = StringBuilder(body.length)
            for (line in LINE_BREAK.split(body)) {
                val cleanLine = line.trim()
                if (cleanLine.isEmpty()) continue
                if (cleanLine.startsWith("//") || cleanLine.startsWith("/*")) break
                for (i in 0 until cleanLine.length) {
                    val ch = cleanLine[i]
                    if (!Character.isWhitespace(ch)) b64.append(ch)
                }
            }
            if (b64.isEmpty()) {
                throw IOException("QuickJS //bb 字节码内容为空")
            }
            val raw = decodePureBase64(b64.toString(), 4 * 1024 * 1024)
            val isCatop = raw.size >= 6 &&
                raw[0] == 'C'.code.toByte() &&
                raw[1] == 'A'.code.toByte() &&
                raw[2] == 'T'.code.toByte() &&
                raw[3] == 'O'.code.toByte() &&
                raw[4] == 'P'.code.toByte()
            if (isCatop) {
                return BytecodeProbe(true, raw.size, -1, raw)
            }
            if (raw.size < 2) {
                throw IOException("QuickJS //bb 字节码载荷过短或已损坏")
            }
            return BytecodeProbe(false, raw.size, raw[0].toInt() and 0xff, raw)
        }

        @JvmStatic
        @Throws(IOException::class)
        internal fun decodeQuickJsBytecode(source: String?, runtimeBcVersion: Byte): ByteArray {
            return probeQuickJsBytecode(source).toQuickJsBytecode(runtimeBcVersion)
        }

        @Throws(IOException::class)
        private fun decodePureBase64(encoded: String, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream(Math.min(encoded.length, 65536))
            var bits = 0
            var count = 0
            var seenPad = false
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            for (i in 0 until encoded.length) {
                var ch = encoded[i]
                if (ch == '=') {
                    seenPad = true
                    continue
                }
                if (seenPad) {
                    throw IOException("QuickJS //bb 字节码 Base64 填充格式无效")
                }
                if (ch == '-') ch = '+'
                else if (ch == '_') ch = '/'
                val v = alphabet.indexOf(ch)
                if (v < 0) {
                    throw IOException("QuickJS //bb 字节码 Base64 包含非法字符")
                }
                bits = (bits shl 6) or v
                count += 6
                if (count >= 8) {
                    count -= 8
                    if (out.size() + 1 > maxBytes) {
                        throw IOException("QuickJS //bb 字节码超过大小限制")
                    }
                    out.write((bits shr count) and 0xff)
                }
            }
            if (count >= 6 || (count > 0 && ((bits and ((1 shl count) - 1)) != 0))) {
                throw IOException("QuickJS //bb 字节码 Base64 尾字节截断")
            }
            return out.toByteArray()
        }

        @JvmStatic
        internal fun resolveAssetLibTarget(moduleName: String?): String? {
            if (moduleName == null || !moduleName.startsWith("assets://js/lib/")) return null
            val rawRel = stripQueryOrFragment(moduleName.substring("assets://js/lib/".length))
            val slash = rawRel.lastIndexOf('/')
            val file = (if (slash >= 0) rawRel.substring(slash + 1) else rawRel).lowercase(Locale.ROOT)
            return when (file) {
                "cat.js", "cat.mjs", "cat.min.js" -> "asset:js-host/cat-lib.mjs"
                "utils.js", "utils.mjs", "util.js", "common.js" -> "asset:js-host/utils-lib.mjs"
                "lodash.min.js", "lodash.js", "underscore.min.js", "underscore.js" ->
                    "asset:js-host/lodash-shim.mjs"
                "cheerio.min.js", "cheerio.js" -> "asset:js-host/cheerio-bridge.mjs"
                "jsonpath.min.js", "jsonpath.js", "jsonpath-plus.min.js" ->
                    "asset:js-host/jsonpath.mjs"
                "http.js", "net.js", "request.js" -> "asset:js-host/http-shim.mjs"
                "crypto-js.js", "crypto-js.min.js", "crypto.js" ->
                    "inline:export const CryptoJS = globalThis.CryptoJS;" +
                        " export const Crypto = globalThis.CryptoJS;" +
                        " export default globalThis.CryptoJS;"
                "uri.min.js", "uri.js" ->
                    "inline:import {Uri} from 'assets://js-host/cat-lib.mjs';" +
                        " export {Uri}; export default Uri;"
                "jinja.js", "jinja2.js", "jinja.min.js" ->
                    "inline:import {jinja2} from 'assets://js-host/cheerio-bridge.mjs';" +
                        " export {jinja2}; export default jinja2;"
                else -> null
            }
        }

        @JvmStatic
        internal fun isCommonJs(source: String): Boolean = COMMONJS_PATTERN.matcher(source).find()

        @JvmStatic
        internal fun isEsModule(source: String): Boolean = ESMODULE_PATTERN.matcher(source).find()

        @JvmStatic
        fun eligible(s: Cms.Site?): Boolean {
            if (s == null) return false
            if (s.type == 3 && "csp_LocalPython" == s.api && s.ext is String) return true
            val checkedScript = s.ext is JSONObject &&
                Cms.optSafeString(s.ext as JSONObject, "_mm_entrySource", "").isNotEmpty()
            if (s.type != 3) return false
            if (checkedScript) return true
            val api = s.api ?: return false
            if (api.trim().lowercase(Locale.ROOT).startsWith("csp_")) return false
            if (api.startsWith("file://")) {
                return SCRIPT_EXT_PATTERN.matcher(stripQueryOrFragment(api).lowercase(Locale.ROOT))
                    .matches()
            }
            if (Cms.isHttp(api)) {
                val clean = stripQueryOrFragment(api)
                if (clean.lowercase(Locale.ROOT).endsWith(".jar")) return false
                try {
                    val path = URL(clean).path
                    if (path != null && path.lowercase(Locale.ROOT).endsWith(".jar")) return false
                } catch (_: MalformedURLException) {
                    return false
                }
                return true
            }
            return false
        }

        @JvmStatic
        internal fun hasRecognizedScriptExtension(api: String?): Boolean {
            if (api == null) return false
            val clean = stripQueryOrFragment(api.trim()).lowercase(Locale.ROOT)
            return clean.endsWith(".js") || clean.endsWith(".mjs") || clean.endsWith(".py")
        }

        @JvmStatic
        internal fun isCancellationOrTimeout(error: Throwable?): Boolean {
            if (Thread.currentThread().isInterrupted) return true
            if (RequestScope.current()?.cancelled == true) return true
            var cur = error
            var depth = 0
            while (cur != null && depth < 16) {
                if (cur is InterruptedIOException ||
                    cur is InterruptedException ||
                    cur is CancellationException ||
                    cur is TimeoutException
                ) {
                    return true
                }
                val msg = cur.message
                if (msg != null && (msg.contains("请求已取消") ||
                        msg.contains("脚本执行超过时间限制") ||
                        msg.contains("来源请求超时") ||
                        msg.contains("来源已关闭"))
                ) {
                    return true
                }
                if (cur.cause === cur) break
                cur = cur.cause
                depth++
            }
            return false
        }

        @JvmStatic
        internal fun rethrowOrWrapScriptLoadFailure(
            site: Cms.Site?,
            inlinePython: Boolean,
            checkedScript: Boolean,
            cause: Exception?,
            recordedHostCancellation: Exception?
        ): Exception {
            if (recordedHostCancellation != null) return recordedHostCancellation
            if (cause != null && isCancellationOrTimeout(cause)) {
                var cur: Throwable? = cause
                var depth = 0
                while (cur != null && depth < 16) {
                    if (cur is InterruptedIOException ||
                        cur is InterruptedException ||
                        cur is CancellationException ||
                        cur is TimeoutException
                    ) {
                        return cur as Exception
                    }
                    if (cur.cause === cur) break
                    cur = cur.cause
                    depth++
                }
                return cause
            }
            return wrapScriptLoadFailure(site, inlinePython, checkedScript, cause)
        }

        @JvmStatic
        internal fun wrapScriptLoadFailure(
            site: Cms.Site?,
            inlinePython: Boolean,
            checkedScript: Boolean,
            cause: Exception?
        ): IOException {
            if (cause != null && isCancellationOrTimeout(cause)) {
                if (cause is IOException) return cause
                var cur = cause.cause
                var depth = 0
                while (cur != null && depth < 16) {
                    if (cur is IOException) return cur
                    if (cur.cause === cur) break
                    cur = cur.cause
                    depth++
                }
                val interrupted = InterruptedIOException(cause.message)
                interrupted.initCause(cause)
                return interrupted
            }
            if (!inlinePython && !checkedScript && (site == null || !hasRecognizedScriptExtension(site.api))) {
                if (cause is IOException && cause.message?.contains("脚本类型无法识别") == true) {
                    return cause
                }
                val detail = cause?.message ?: ""
                val msg = if (detail.trim().isEmpty()) {
                    "脚本类型无法识别：无扩展名来源按 JavaScript 执行失败"
                } else {
                    "脚本类型无法识别：$detail"
                }
                return if (cause == null) IOException(msg) else IOException(msg, cause)
            }
            if (cause is IOException) return cause
            return IOException(cause?.message ?: "脚本加载失败", cause)
        }

        private fun normalizeModuleName(parent: String, name: String): String {
            if (name == "catvod" || name == "kino:catvod-crypto" || name == "marco:catvod-crypto") return name
            if (name.startsWith("assets://") || Cms.isHttp(name) || name.startsWith("file://")) {
                return name
            }
            return try {
                Cms.resolve(parent, name)
            } catch (_: Exception) {
                name
            }
        }

        @JvmStatic
        internal fun commonJsCandidates(resolved: String): Array<String> {
            val path = URI.create(resolved).path
            if (path != null && ASSET_JS_JSON_EXT.matcher(path.lowercase(Locale.ROOT)).matches()) {
                return arrayOf(resolved)
            }
            val query = resolved.indexOf('?')
            val fragment = resolved.indexOf('#')
            var end = resolved.length
            if (query >= 0) end = Math.min(end, query)
            if (fragment >= 0) end = Math.min(end, fragment)
            val base = resolved.substring(0, end)
            val suffix = resolved.substring(end)
            return arrayOf(
                resolved,
                "$base.js$suffix",
                "$base.json$suffix",
                "$base/index.js$suffix"
            )
        }

        private fun string(a: Array<Any?>, i: Int): String =
            if (i < a.size && a[i] != null) a[i].toString() else ""

        @Throws(IOException::class)
        private fun validateCatvodOptions(options: JSONObject) {
            var names = options.keys()
            while (names.hasNext()) {
                if (!CATVOD_OPTION_KEYS.contains(names.next())) {
                    throw IOException("CatVod 请求参数不支持")
                }
            }
            if (options.opt("method") !is String ||
                options.opt("headers") !is JSONObject ||
                java.lang.Boolean.FALSE != options.opt("cookie")
            ) {
                throw IOException("CatVod 请求参数格式错误")
            }
            for (key in arrayOf("buffer", "redirect", "timeout", "callTimeout")) {
                if (key == "callTimeout" && !options.has(key)) continue
                val number = options.opt(key)
                if (number !is Int && number !is Long) {
                    throw IOException("CatVod 请求数值参数错误")
                }
                val value = (number as Number).toLong()
                val invalid = when (key) {
                    "buffer" -> value != 2L
                    "redirect" -> value < 0 || value > 1
                    else -> value < 1 || value > Int.MAX_VALUE
                }
                if (invalid) throw IOException("CatVod 请求数值参数越界")
            }
            val headers = options.optJSONObject("headers")
                ?: throw IOException("CatVod 请求头格式不支持")
            if (headers.toString().length > 32768) throw IOException("CatVod 请求头过大")
            names = headers.keys()
            while (names.hasNext()) {
                val name = names.next()
                val value = headers.opt(name)
                if (!HEADER_NAME_LOWER.matcher(name).matches() ||
                    value !is String ||
                    HEADER_VALUE_INVALID.matcher(value).matches() ||
                    CATVOD_FORBIDDEN_HEADERS.contains(name)
                ) {
                    throw IOException("CatVod 请求头格式不支持")
                }
            }
        }

        @Throws(IOException::class)
        private fun read(input: InputStream, limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                if (out.size() + n > limit) throw IOException("JS 响应超过大小限制")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun hash(value: String): String {
            return try {
                val bytes = MessageDigest.getInstance("SHA-256")
                    .digest(value.toByteArray(StandardCharsets.UTF_8))
                val s = StringBuilder(bytes.size * 2)
                for (b in bytes) s.append(String.format(Locale.ROOT, "%02x", b.toInt() and 255))
                s.toString()
            } catch (e: Exception) {
                throw IllegalStateException(e)
            }
        }

        @Throws(Exception::class)
        private fun html(source: String?, expression: String?, kind: String?): String {
            val many = "many" == kind
            if (expression == null || expression.trim().isEmpty()) {
                return if (many) "[]" else ""
            }
            val doc = Jsoup.parse(source ?: "")
            val alternatives = ALT_OR_SPLIT.split(expression)
            for (alt in alternatives) {
                val expr = alt?.trim() ?: ""
                if (expr.isEmpty()) continue
                try {
                    val res = evalSingleHtmlExpr(doc, expr, many)
                    if (many) {
                        if (res != "[]") return res
                    } else {
                        if (res.isNotEmpty()) return res
                    }
                } catch (_: Exception) {
                }
            }
            return if (many) "[]" else ""
        }

        @Throws(Exception::class)
        private fun evalSingleHtmlExpr(doc: Document, expr: String, many: Boolean): String {
            val parts = RX_AND_AND.split(expr)
            var elements = Elements(doc)
            val end = if (many) parts.size else Math.max(0, parts.size - 1)
            for (i in 0 until end) {
                val rawStep = parts[i].trim()
                if (rawStep.isEmpty()) continue
                elements = selectStepWithExclusionsAndEq(elements, rawStep)
                if (elements.isEmpty()) break
                if (!many && elements.size > 1) {
                    elements.first()?.let { elements = Elements(it) }
                }
            }
            if (many) {
                val a = JSONArray()
                for (element in elements) a.put(element.outerHtml())
                return a.toString()
            }
            if (elements.isEmpty()) return ""
            var first: Element = elements.first() ?: return ""
            var attribute = if (parts.isEmpty()) "Text" else parts[parts.size - 1].trim()
            var regex: String? = null
            if (parts.size >= 3) {
                val last = parts[parts.size - 1].trim()
                val prev = parts[parts.size - 2].trim()
                if (last.isNotEmpty() && prev.isNotEmpty() &&
                    (last.contains("(") || last.contains("\\") ||
                        last.startsWith("/") || last.contains(".*") || last.contains("+"))
                ) {
                    // Re-evaluate up to parts.size - 2 as selector chain and treat last as regex
                    var reSel = Elements(doc)
                    for (i in 0 until parts.size - 2) {
                        val s = parts[i].trim()
                        if (s.isEmpty()) continue
                        reSel = selectStepWithExclusionsAndEq(reSel, s)
                        if (reSel.isEmpty()) break
                        if (reSel.size > 1) reSel.first()?.let { reSel = Elements(it) }
                    }
                    if (reSel.isEmpty()) return ""
                    first = reSel.first() ?: return ""
                    attribute = prev
                    regex = last
                }
            }
            var extracted: String? = when {
                attribute.equals("Text", ignoreCase = true) -> first.text()
                attribute.equals("Html", ignoreCase = true) -> first.html()
                else -> first.attr(attribute)
            }
            if (regex != null && !extracted.isNullOrEmpty()) {
                try {
                    val m = Pattern.compile(regex).matcher(extracted)
                    if (m.find()) {
                        extracted = if (m.groupCount() >= 1) m.group(1) else m.group(0)
                    }
                } catch (_: Exception) {
                }
            }
            return extracted ?: ""
        }

        private fun selectStepWithExclusionsAndEq(roots: Elements, rawStep: String): Elements {
            val exclSplit = RX_DASH_DASH.split(rawStep)
            val mainSel = exclSplit[0].trim()
            var selected = Elements()
            when {
                mainSel.isEmpty() -> selected.addAll(roots)
                mainSel.contains(":eq(") -> selected = selectWithEqTokens(roots, mainSel)
                else -> {
                    for (root in roots) {
                        selected.addAll(root.select(mainSel))
                    }
                }
            }
            if (exclSplit.size <= 1 || selected.isEmpty()) return selected
            val cleaned = Elements()
            for (el in selected) {
                val clone = el.clone()
                for (e in 1 until exclSplit.size) {
                    val ex = exclSplit[e].trim()
                    if (ex.isNotEmpty()) {
                        try {
                            clone.select(ex).remove()
                        } catch (_: Exception) {
                        }
                    }
                }
                cleaned.add(clone)
            }
            return cleaned
        }

        private fun selectWithEqTokens(roots: Elements, mainSel: String): Elements {
            val tokens = WHITESPACE_RUN.split(mainSel.trim())
            var current = roots
            for (tok in tokens) {
                if (tok.isEmpty()) continue
                val m = CSS_EQ_PATTERN.matcher(tok)
                val next = Elements()
                if (m.matches()) {
                    val css = (m.group(1) ?: "").trim()
                    val idx = (m.group(2) ?: "0").toInt()
                    val query = if (css.isEmpty()) "*" else css
                    for (root in current) {
                        val found = root.select(query)
                        val actual = if (idx < 0) found.size + idx else idx
                        if (actual in 0 until found.size) {
                            next.add(found[actual])
                        }
                    }
                } else {
                    for (root in current) {
                        next.addAll(root.select(tok))
                    }
                }
                current = next
                if (current.isEmpty()) break
            }
            return current
        }

        @JvmStatic
        internal fun evaluateSettled(runtime: QuickJSContext, expression: String, name: String): Any? {
            // wrapper-android 3.2.3 calls JS_ExecutePendingJob before evaluate() returns.
            // The second evaluation reads the settled value without spinning or using timers.
            runtime.evaluate("__movieBeginCall(()=> ($expression));void 0;", name)
            return runtime.evaluate("__movieFinishCall()", "$name.result")
        }

        /** DRPY may retain its sniff flag after lazy has already resolved a media URL. */
        @JvmStatic
        @Throws(JSONException::class)
        internal fun normalizePlayerResult(response: String): String {
            val result = JSONObject(response)
            if (result.optInt("parse", 0) != 1 ||
                result.optInt("jx", -1) != 0 ||
                result.optString("playUrl", "").isNotEmpty()
            ) {
                return response
            }
            val url = result.optString("url", "")
            if (!Cms.isHttp(url)) return response
            try {
                val path = URL(url).path.lowercase(Locale.ROOT)
                if (MEDIA_PATH_EXT.matcher(path).matches()) {
                    result.put("parse", 0)
                    return result.toString()
                }
            } catch (_: MalformedURLException) {
            }
            return response
        }

        /** Kept at the host boundary so ordinary scripts cannot serialize typed bytes as objects. */
        @JvmStatic
        internal fun proxyHelpers(): String {
            return "globalThis.getProxy=function(local=true){if(typeof local!=='boolean')throw new TypeError('local must be boolean');return __proxyAddress;};\n" +
                "globalThis.proxyUrl=function(params={}){if(params===null)params={};" +
                "if(typeof params!=='object'||Array.isArray(params))throw new TypeError('proxy params must be an object');" +
                "let url=__proxyAddress;for(const key of Object.keys(params)){" +
                "if(['do','site','sitekey','_kino_token','_mm_token'].includes(key.toLowerCase()))throw new TypeError('reserved proxy parameter');" +
                "if(!['string','number','boolean'].includes(typeof params[key]))throw new TypeError('proxy values must be scalar');" +
                "url+='&'+encodeURIComponent(key)+'='+encodeURIComponent(params[key]);}return url;};\n" +
                "globalThis.__movieEncodeProxyResult=function(value){" +
                "if(!Array.isArray(value)||value.length<3||value.length>5)return value;" +
                "if(value.length===5&&value[4]!==0&&value[4]!==1)throw new TypeError('invalid proxy encoding flag');" +
                "if(value.length>3&&value[3]!=null&&(typeof value[3]!=='object'||Array.isArray(value[3])))throw new TypeError('invalid proxy response headers');" +
                "const body=value[2];const bytes=body instanceof ArrayBuffer?new Uint8Array(body):" +
                "ArrayBuffer.isView(body)?new Uint8Array(body.buffer,body.byteOffset,body.byteLength):null;" +
                "if(!bytes)return value;if(bytes.length>6*1024*1024)throw new Error('proxy body too large');" +
                "const alphabet='ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';const chunks=[];let part='';" +
                "for(let i=0;i<bytes.length;i+=3){const a=bytes[i],b=bytes[i+1]||0,c=bytes[i+2]||0;" +
                "part+=alphabet[a>>2]+alphabet[((a&3)<<4)|(b>>4)]+(i+1<bytes.length?alphabet[((b&15)<<2)|(c>>6)]:'=')+(i+2<bytes.length?alphabet[c&63]:'=');" +
                "if(part.length>=4096){chunks.push(part);part='';}}chunks.push(part);" +
                "return [value[0],value[1],chunks.join(''),value[3]==null?{}:value[3],1];};"
        }

        /** Buffered script ABI only; native JAR streams remain handled by LocalProxy. */
        @JvmStatic
        @Throws(IOException::class)
        internal fun decodeProxyResponse(raw: String?): Array<Any> {
            val limit = 6 * 1024 * 1024
            try {
                if (raw == null || raw.length > 25 * 1024 * 1024) throw IOException("脚本代理响应过大")
                val result = JSONArray(raw)
                if (result.length() < 3 || result.length() > 5) throw IOException("脚本代理返回格式错误")
                val status = result.get(0)
                val mime = result.get(1)
                if ((status !is Int && status !is Long) ||
                    (status as Number).toLong() < 200 ||
                    status.toLong() > 599 ||
                    mime !is String ||
                    mime.length > 256 ||
                    !MIME_TYPE_PATTERN.matcher(mime).matches() ||
                    CONTROL_OR_NON_ASCII.matcher(mime).find()
                ) {
                    throw IOException("脚本代理状态或类型无效")
                }
                val flag: Any = if (result.length() == 5) result.get(4) else 0
                if ((flag !is Int && flag !is Long) ||
                    ((flag as Number).toLong() != 0L && flag.toLong() != 1L)
                ) {
                    throw IOException("脚本代理编码标记无效")
                }
                val headers = LinkedHashMap<String, String>()
                val rawHeaders = if (result.length() > 3) result.get(3) else JSONObject.NULL
                if (rawHeaders !== JSONObject.NULL) {
                    if (rawHeaders !is JSONObject || rawHeaders.length() > 64) {
                        throw IOException("脚本代理响应头无效")
                    }
                    val names = HashSet<String>()
                    var size = 0
                    val keys = rawHeaders.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        val value = rawHeaders.get(key)
                        if (!HEADER_NAME_TOKEN.matcher(key).matches() ||
                            value !is String ||
                            PROXY_HEADER_VALUE_INVALID.matcher(value).find() ||
                            !names.add(key.lowercase(Locale.ROOT))
                        ) {
                            throw IOException("脚本代理响应头无效")
                        }
                        size += key.toByteArray(StandardCharsets.UTF_8).size +
                            value.toByteArray(StandardCharsets.UTF_8).size
                        if (size > 16 * 1024) throw IOException("脚本代理响应头过大")
                        headers[key] = value
                    }
                }
                val content = result.get(2)
                val bytes: ByteArray = when (content) {
                    is JSONArray -> {
                        if (content.length() > limit) throw IOException("脚本代理正文过大")
                        ByteArray(content.length()).also { arr ->
                            for (i in arr.indices) {
                                val value = content.get(i)
                                if ((value !is Int && value !is Long) ||
                                    (value as Number).toLong() < 0 ||
                                    value.toLong() > 255
                                ) {
                                    throw IOException("脚本代理二进制正文无效")
                                }
                                arr[i] = value.toInt().toByte()
                            }
                        }
                    }
                    is String -> {
                        var value = content
                        if (flag.toInt() == 1) {
                            val encodedLimit = ((limit + 2) / 3) * 4
                            if (value.length > encodedLimit + 1280) throw IOException("脚本代理正文过大")
                            if (value.startsWith("data:")) {
                                val comma = value.indexOf(',')
                                if (comma < 0 || comma > 256 ||
                                    !DATA_BASE64_PREFIX.matcher(value.substring(0, comma)).matches()
                                ) {
                                    throw IOException("脚本代理 Base64 正文无效")
                                }
                                value = value.substring(comma + 1)
                            }
                            value = BASE64_WS.matcher(value).replaceAll("")
                            if (value.length > encodedLimit ||
                                value.length % 4 != 0 ||
                                !BASE64_STRICT.matcher(value).matches()
                            ) {
                                throw IOException("脚本代理 Base64 正文无效")
                            }
                            val decoded = try {
                                Base64.decode(value, Base64.DEFAULT)
                            } catch (_: IllegalArgumentException) {
                                throw IOException("脚本代理 Base64 正文无效")
                            }
                            if (Base64.encodeToString(decoded, Base64.NO_WRAP) != value) {
                                throw IOException("脚本代理 Base64 正文无效")
                            }
                            decoded
                        } else {
                            if (value.length > limit) throw IOException("脚本代理正文过大")
                            value.toByteArray(StandardCharsets.UTF_8)
                        }
                    }
                    else -> throw IOException("脚本代理正文必须是文字或字节数组")
                }
                if (bytes.size > limit) throw IOException("脚本代理正文过大")
                return arrayOf(status.toInt(), mime, bytes, headers)
            } catch (_: JSONException) {
                // JSON parser diagnostics can contain private source URLs or tokens.
                throw IOException("脚本代理返回格式错误")
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun proxyFor(params: Map<String, String>): Array<Any?> {
            val python = "py".equals(params["do"], ignoreCase = true)
            val key = params[if (python) "siteKey" else "site"]
            val engine = if (key == null) null else ACTIVE[key]
            if (engine == null) throw IOException("JS 代理来源尚未打开")
            if (engine.closed || engine.pythonSource != python) throw IOException("脚本代理来源已失效")
            val res = engine.proxy(params)
            return Array<Any?>(res.size) { res[it] }
        }
    }
}
