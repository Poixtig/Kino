// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoUpdateAccelerator
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import kotlin.math.max

/** Separate network queue; installs only an official same-signed newer APK after explicit user action. */
internal class UpdateManager private constructor(
    c: Context,
    preferences: SharedPreferences,
    connection: Connector?,
    private val useOkHttpFeedRace: Boolean
) {
    internal class Release(o: JSONObject, channel: String?, mobile: Boolean) :
        UpdateRelease(o, channel ?: "", mobile)

    fun interface Connector {
        @Throws(Exception::class)
        fun open(address: String, offset: Long): HttpURLConnection
    }

    @JvmField val context: Context = c
    @JvmField val prefs: SharedPreferences = preferences
    @JvmField val worker: ThreadPoolExecutor = createUpdaterPool()
    @JvmField val main: Handler = Handler(Looper.getMainLooper())

    @JvmField @Volatile var available: Release? = null
    @JvmField @Volatile var message: String = "尚未检查更新"
    @JvmField @Volatile var busy: Boolean = false
    @JvmField @Volatile var downloading: Boolean = false
    @JvmField @Volatile var lastCheckFailed: Boolean = false
    @JvmField @Volatile var percent: Int = -1

    @Volatile private var cancel: Boolean = false
    private val taskGen = AtomicInteger(0)
    @Volatile private var activeConnection: HttpURLConnection? = null
    private val activeConnections = CopyOnWriteArraySet<HttpURLConnection>()
    private val activeCalls = CopyOnWriteArraySet<Call>()
    @Volatile private var activeWorkerThread: Thread? = null
    @Volatile private var activeWatchdog: Runnable? = null
    private var listener: Runnable? = null
    private var noticedCode: Long = 0L

    @JvmField val connector: Connector = connection ?: Connector { addr, off -> openTracked(addr, off) }

    private constructor(c: Context) : this(c, c.getSharedPreferences("updates", 0), null, true)

    constructor(c: Context, preferences: SharedPreferences, connection: Connector?) :
        this(c, preferences, connection, false)

    init {
        val code = installedCode(c)
        val old = prefs.getInt("installed_code", code)
        if (code > old) {
            prefs.edit()
                .putString("result", "已升级至 ${installedVersion(context)}。${bridgeNote()}")
                .remove("download_sha")
                .remove("pending_code")
                .apply()
            apk().delete()
        } else if (prefs.contains("pending_code")) {
            prefs.edit()
                .putString("result", "上次安装未完成，当前版本仍可使用。可重新选择安装。")
                .remove("pending_code")
                .apply()
        }
        prefs.edit().putInt("installed_code", code).apply()
        try {
            available = Release(
                JSONObject(prefs.getString("metadata", "") ?: ""),
                channel(),
                mobileEdition()
            )
        } catch (_: Exception) {
        }
        val avail = available
        if (avail != null && (avail.code <= code || avail.minSdk > Build.VERSION.SDK_INT)) {
            available = null
        }
        message = prefs.getString("result", "尚未检查更新") ?: "尚未检查更新"
    }

    fun cancelled(): Boolean = cancel

    fun resetCancellation() {
        cancel = false
    }

    private fun mobileEdition(): Boolean = mobileEdition(context)

    fun channel(): String =
        when (prefs.getString("channel", "stable")) {
            "preview" -> "preview"
            else -> "stable"
        }

    @Synchronized
    fun setChannel(value: String?) {
        if (value != "stable" && value != "preview") return
        if (channel() == value) return
        if (busy) cancel()
        prefs.edit().putString("channel", value).apply()
        clearOffer()
        noticedCode = 0L
        lastCheckFailed = false
        message = "已切换至${KinoUpdateScreenPolicySupport.channelName(value)}，正在检查更新…"
        changed()
        check(true)
    }

    fun mode(): String = prefs.getString("mode", "notify") ?: "notify"

    fun bridgeNote(): String = "配置、收藏与观看记录保留在本机。"

    @Synchronized
    fun listen(callback: Runnable?) {
        listener = callback
    }

    private fun changed() {
        main.post {
            val callback = synchronized(this) { listener }
            callback?.run()
        }
    }

    fun folder(): File {
        val f = File(context.cacheDir, "updates")
        f.mkdirs()
        return f
    }

    fun apk(): File = File(folder(), "release.apk")

    fun ready(): Boolean {
        val r = available ?: return false
        return r.code > installedCode(context) &&
            apk().isFile &&
            apk().length() == r.size &&
            r.sha == prefs.getString("download_sha", "")
    }

    fun consumeNotice(): Boolean {
        val r = available
        if (r == null ||
            r.code <= installedCode(context) ||
            noticedCode == r.code.toLong() ||
            mode() == "off"
        ) {
            return false
        }
        noticedCode = r.code.toLong()
        return true
    }

    fun setMode(value: String?) {
        if (value != "notify" && value != "download" && value != "off") return
        prefs.edit().putString("mode", value).apply()
        if (value == "off") cancel = true
        changed()
    }

    fun automatic() {
        if (mode() != "off" &&
            System.currentTimeMillis() - prefs.getLong("last_attempt", 0L) >= 6 * 60 * 60 * 1000L
        ) {
            check(false)
        }
    }

    @Synchronized
    fun check(manual: Boolean) {
        if (busy) return
        val myGen = taskGen.incrementAndGet()
        busy = true
        downloading = false
        lastCheckFailed = false
        cancel = false
        message = "正在并发检测更新源…"
        percent = -1
        changed()
        val ch = channel()
        prefs.edit().putLong("last_attempt", System.currentTimeMillis()).apply()
        AppLog.i(
            MIRROR_LOG_TAG,
            "开始检查更新 repo=${UpdatePolicy.REPO} channel=$ch local=${installedVersion(context)}(${installedCode(context)}) manual=$manual"
        )
        val checkWatchdog = Runnable {
            if (taskGen.get() == myGen && busy && !downloading) {
                AppLog.w(MIRROR_LOG_TAG, "检查更新超过总时限，主动中断所有在途请求")
                abortInFlightIo()
                if (taskGen.compareAndSet(myGen, myGen + 1)) {
                    lastCheckFailed = true
                    busy = false
                    downloading = false
                    percent = -1
                    message = "检查更新超时（所有镜像响应过慢），请点击重试"
                    changed()
                }
            }
        }
        activeWatchdog = checkWatchdog
        main.postDelayed(checkWatchdog, CHECK_TOTAL_DEADLINE_MS)
        worker.execute {
            activeWorkerThread = Thread.currentThread()
            try {
                val data = readRelease(ch, myGen)
                val r = Release(data, ch, mobileEdition())
                if (cancel || taskGen.get() != myGen) throw InterruptedIOException()
                lastCheckFailed = false
                if (!UpdatePolicy.newer(r.code, installedCode(context))) {
                    clearOffer()
                    if (taskGen.get() == myGen) {
                        message = "当前${KinoUpdateScreenPolicySupport.channelName(ch)}暂无更高版本（本机 ${installedVersion(context)}）"
                    }
                    AppLog.i(MIRROR_LOG_TAG, "当前已是最新 remote=${r.version}(${r.code})")
                } else if (r.minSdk > Build.VERSION.SDK_INT) {
                    clearOffer()
                    if (taskGen.get() == myGen) {
                        message = "发现新版，但其系统版本要求不适合本机，已停止下载"
                    }
                    AppLog.w(MIRROR_LOG_TAG, "新版不兼容本机 minSdk=${r.minSdk} sdk=${Build.VERSION.SDK_INT}")
                } else {
                    if (taskGen.get() != myGen) throw InterruptedIOException()
                    available = r
                    message = "发现新版 ${r.version}"
                    prefs.edit().putString("metadata", data.toString()).apply()
                    AppLog.i(
                        MIRROR_LOG_TAG,
                        "发现新版 remote=${r.version}(${r.code}) size=${r.size} mirrors=${r.downloads.size}"
                    )
                    if (mode() == "download" && !ready() && taskGen.get() == myGen) {
                        downloading = true
                        main.removeCallbacks(checkWatchdog)
                        downloadFile(r)
                    }
                }
            } catch (e: InterruptedIOException) {
                if (taskGen.get() == myGen) {
                    lastCheckFailed = !cancel
                    message =
                        if (cancel) "已取消检查更新"
                        else "检查更新超时（${summarizeFailure(e)}），请点击重试"
                }
                AppLog.w(MIRROR_LOG_TAG, "检查更新中断 cancel=$cancel", e)
            } catch (e: Throwable) {
                if (taskGen.get() == myGen) {
                    lastCheckFailed = true
                    message = "检查更新失败（${summarizeFailure(e)}），请点击重试；现有版本仍可使用"
                }
                AppLog.w(MIRROR_LOG_TAG, "检查更新失败", e)
            } finally {
                main.removeCallbacks(checkWatchdog)
                if (activeWorkerThread === Thread.currentThread()) {
                    activeWorkerThread = null
                }
                if (taskGen.get() == myGen) {
                    busy = false
                    downloading = false
                    percent = -1
                    changed()
                }
            }
        }
    }

    @Synchronized
    fun download() {
        val r = available
        if (busy || r == null) return
        if (r.minSdk > Build.VERSION.SDK_INT || r.code <= installedCode(context)) return
        val myGen = taskGen.incrementAndGet()
        busy = true
        downloading = true
        cancel = false
        message = "正在准备下载 ${r.version}…"
        changed()
        worker.execute {
            activeWorkerThread = Thread.currentThread()
            try {
                downloadFile(r)
            } catch (e: InterruptedIOException) {
                if (taskGen.get() == myGen) {
                    message = if (cancel) "下载已取消" else "下载超时，已保留进度，可再次下载继续"
                }
                AppLog.w(MIRROR_LOG_TAG, "下载中断 cancel=$cancel", e)
            } catch (e: Exception) {
                if (taskGen.get() == myGen) {
                    message = "下载或校验失败，未安装。请重试或从官方发布页下载"
                }
                AppLog.w(MIRROR_LOG_TAG, "所有线路下载失败", e)
            } finally {
                if (activeWorkerThread === Thread.currentThread()) {
                    activeWorkerThread = null
                }
                if (taskGen.get() == myGen) {
                    busy = false
                    downloading = false
                    percent = -1
                    changed()
                }
            }
        }
    }

    private fun clearOffer() {
        available = null
        prefs.edit().remove("metadata").remove("download_sha").apply()
        apk().delete()
    }

    @Synchronized
    fun cancel() {
        val wasDownloading = downloading
        cancel = true
        taskGen.incrementAndGet()
        val wd = activeWatchdog
        activeWatchdog = null
        if (wd != null) main.removeCallbacks(wd)
        abortInFlightIo()
        busy = false
        downloading = false
        percent = -1
        message = if (wasDownloading) "下载已取消" else "已取消检查更新"
        changed()
    }

    private fun abortInFlightIo() {
        for (call in activeCalls) {
            try {
                call.cancel()
            } catch (_: Throwable) {
            }
        }
        activeCalls.clear()
        val single = activeConnection
        activeConnection = null
        if (single != null) workerCancel(single)
        for (conn in activeConnections) {
            workerCancel(conn)
        }
        activeConnections.clear()
        val t = activeWorkerThread
        if (t != null) {
            try {
                t.interrupt()
            } catch (_: Throwable) {
            }
        }
    }

    private fun workerCancel(active: HttpURLConnection) {
        KinoExecutors.executeCleanup { active.disconnect() }
    }

    @Throws(Exception::class)
    private fun downloadFile(r: Release) {
        if (folder().usableSpace < r.size + 16 * 1024 * 1024L) throw IOException("space")
        val part = File(folder(), "release.part")
        if (r.sha != prefs.getString("partial_sha", "") || part.length() > r.size) {
            part.delete()
            prefs.edit().putString("partial_sha", r.sha).apply()
        }
        percent = (part.length() * 100 / r.size).toInt()
        var verified = false
        try {
            var failure: Exception? = null
            var valid = false
            message = "正在并发测速优选最快镜像…"
            changed()
            val sources = KinoUpdateAccelerator.rankMirrorsBySpeed(r.downloads)
            var source = 0
            while (source < sources.size && !valid) {
                val label = UpdatePolicy.mirrorLabel(sources[source])
                var attempt = 0
                while (attempt < 2 && part.length() < r.size) {
                    if (cancel) throw InterruptedIOException()
                    val beforeLen = part.length()
                    val t0 = SystemClock.elapsedRealtime()
                    message = "正在通过 $label 下载 ${r.version}"
                    changed()
                    AppLog.i(
                        MIRROR_LOG_TAG,
                        "下载线路 [${source + 1}/${sources.size}] $label 尝试#${attempt + 1} offset=$beforeLen/${r.size}"
                    )
                    try {
                        transfer(r, part, sources[source], label)
                        val elapsed = max(1L, SystemClock.elapsedRealtime() - t0)
                        val delta = max(0L, part.length() - beforeLen)
                        val kbps = (delta * 1000L / 1024L) / elapsed
                        AppLog.i(
                            MIRROR_LOG_TAG,
                            "下载完成 $label bytes=$delta 耗时=${elapsed}ms 均速=${kbps}KB/s"
                        )
                        failure = null
                    } catch (e: IOException) {
                        failure = e
                        val elapsed = max(1L, SystemClock.elapsedRealtime() - t0)
                        val delta = max(0L, part.length() - beforeLen)
                        AppLog.w(
                            MIRROR_LOG_TAG,
                            "下载失败 $label 尝试#${attempt + 1} 耗时=${elapsed}ms 已增=${delta}B -> 准备切换下一线路",
                            e
                        )
                        if (cancel) throw InterruptedIOException()
                        if (e.message?.contains("404") == true) break
                        if (sources.size > 1 && attempt == 0 && part.length() == beforeLen) break
                    }
                    attempt++
                }
                if (part.length() == r.size) {
                    try {
                        verifyApk(context, part, r)
                        valid = true
                        AppLog.i(MIRROR_LOG_TAG, "APK SHA-256 与签名校验通过 version=${r.version}")
                    } catch (e: Exception) {
                        failure = e
                        AppLog.w(MIRROR_LOG_TAG, "APK 校验失败，已丢弃文件准备重试其他镜像", e)
                        if (!part.delete()) throw IOException("discard invalid APK", e)
                    }
                }
                source++
            }
            if (!valid) {
                throw failure ?: IOException("short download")
            }
            if (cancel) throw InterruptedIOException()
            if (apk().exists() && !apk().delete()) throw IOException("replace")
            if (!part.renameTo(apk())) throw IOException("rename")
            prefs.edit().putString("download_sha", r.sha).remove("partial_sha").apply()
            message = "新版已下载并校验，选择“安装已下载版本”继续"
            verified = true
        } finally {
            if (cancel) {
                part.delete()
                prefs.edit().remove("partial_sha").apply()
            }
            if (!verified && !cancel && part.exists()) {
                message = "下载中断，已保留进度，可再次下载继续"
            }
        }
    }

    @Throws(Exception::class)
    private fun transfer(r: Release, part: File, address: String, label: String) {
        val offset = part.length()
        val conn = connector.open(address, offset)
        activeConnection = conn
        try {
            val code = conn.responseCode
            val start = UpdatePolicy.resumeOffset(
                offset,
                code,
                conn.getHeaderField("Content-Range"),
                r.size
            )
            AppLog.i(MIRROR_LOG_TAG, "连接成功 $label HTTP=$code start=$start/${r.size}")
            val declared = conn.contentLength.toLong()
            if (declared > 0 && declared != r.size - start) throw IOException("size")
            BufferedInputStream(conn.inputStream, 128 * 1024).use { input ->
                BufferedOutputStream(FileOutputStream(part, start > 0), 128 * 1024).use { out ->
                    val bytes = ByteArray(128 * 1024)
                    val speedGuard = KinoUpdateAccelerator.SlowMirrorGuard()
                    var total = start
                    var last = -1
                    while (true) {
                        val n = input.read(bytes)
                        if (n == -1) break
                        if (cancel) throw InterruptedIOException()
                        total += n
                        if (total > r.size) throw IOException("limit")
                        out.write(bytes, 0, n)
                        if (speedGuard.recordBytes(n)) {
                            out.flush()
                            throw IOException("slow mirror (${speedGuard.lastMeasuredKbps} KB/s)")
                        }
                        val now = (total * 100 / r.size).toInt()
                        if (now != last) {
                            last = now
                            percent = now
                            if (speedGuard.lastMeasuredKbps > 0) {
                                val rateStr =
                                    if (speedGuard.lastMeasuredKbps >= 1024) {
                                        String.format(Locale.US, "%.1f MB/s", speedGuard.lastMeasuredKbps / 1024.0)
                                    } else {
                                        "${speedGuard.lastMeasuredKbps} KB/s"
                                    }
                                message = "正在通过 $label 下载 ${r.version}（$rateStr）"
                            }
                            changed()
                        }
                    }
                    out.flush()
                    if (total != r.size) throw IOException("short download")
                }
            }
        } finally {
            activeConnection = null
            conn.disconnect()
        }
    }

    @Throws(Exception::class)
    private fun openTracked(address: String, offset: Long): HttpURLConnection =
        openInternal(address, offset, this)

    @Throws(Exception::class)
    private fun fetchFeedOkHttp(startUrl: String, myGen: Int, raceCalls: MutableSet<Call>): ByteArray {
        var address = startUrl
        for (hops in 0 until 6) {
            if (cancel || taskGen.get() != myGen) throw InterruptedIOException()
            if (!UpdatePolicy.transferUrl(address)) throw IOException("untrusted host")
            val req = Request.Builder()
                .url(address)
                .header("User-Agent", "Kino-Updater/1.0")
                .header("Accept-Encoding", "identity")
                .header("Cache-Control", "no-cache")
                .build()
            val call = FEED_CLIENT.newCall(req)
            raceCalls.add(call)
            activeCalls.add(call)
            try {
                call.execute().use { resp ->
                    val code = resp.code
                    if (code == 200) {
                        val body = resp.body ?: throw IOException("empty body")
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(4096)
                        body.byteStream().use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                if (out.size() + n > 32768) throw IOException("feed limit")
                                out.write(buf, 0, n)
                            }
                        }
                        return out.toByteArray()
                    }
                    if (KinoUpdateVerifyAndErrorSupport.isRedirectStatus(code)) {
                        val next = resp.header("Location") ?: throw IOException("redirect")
                        address = URI(address).resolve(next).toString()
                    } else {
                        throw IOException("HTTP $code")
                    }
                }
            } finally {
                raceCalls.remove(call)
                activeCalls.remove(call)
            }
        }
        throw IOException("redirect limit")
    }

    @Throws(Exception::class)
    private fun readRelease(channel: String, myGen: Int): JSONObject {
        val feeds = UpdatePolicy.feeds(channel, mobileEdition())
        if (feeds.isEmpty()) throw IOException("no update source")
        if (useOkHttpFeedRace) {
            return readReleaseConcurrent(feeds, channel, myGen)
        }
        var failure: Exception? = null
        val checkDeadline = SystemClock.elapsedRealtime() + CHECK_TOTAL_DEADLINE_MS
        for (i in feeds.indices) {
            val address = feeds[i]
            if (cancel || taskGen.get() != myGen) throw InterruptedIOException()
            if (i > 0 && SystemClock.elapsedRealtime() >= checkDeadline) {
                throw failure ?: SocketTimeoutException("检查更新总耗时超时")
            }
            try {
                val data = JSONObject(String(readFeed(address), StandardCharsets.UTF_8))
                Release(data, channel, mobileEdition())
                return data
            } catch (e: Exception) {
                failure = e
                if (cancel || taskGen.get() != myGen) throw InterruptedIOException()
            }
        }
        throw failure ?: IOException("no update source")
    }

    @Throws(Exception::class)
    private fun readReleaseConcurrent(feeds: Array<String>, channel: String, myGen: Int): JSONObject {
        val mobile = mobileEdition()
        val winner = AtomicReference<JSONObject?>()
        val lastErr = AtomicReference<Throwable?>()
        val remaining = AtomicInteger(feeds.size)
        val done = CountDownLatch(1)
        val raceCalls = CopyOnWriteArraySet<Call>()
        AppLog.i(MIRROR_LOG_TAG, "启动并发竞速探测 ${feeds.size} 个更新源")
        for (i in feeds.indices) {
            val address = feeds[i]
            val label = UpdatePolicy.mirrorLabel(address)
            val racer = Thread({
                val t0 = SystemClock.elapsedRealtime()
                try {
                    if (winner.get() != null || cancel || taskGen.get() != myGen) return@Thread
                    val raw = fetchFeedOkHttp(address, myGen, raceCalls)
                    val data = JSONObject(String(raw, StandardCharsets.UTF_8))
                    val parsed = Release(data, channel, mobile)
                    if (winner.compareAndSet(null, data)) {
                        val elapsed = max(1L, SystemClock.elapsedRealtime() - t0)
                        AppLog.i(
                            MIRROR_LOG_TAG,
                            "并发竞速命中 $label 耗时=${elapsed}ms version=${parsed.version}(${parsed.code})"
                        )
                        for (c in raceCalls) {
                            try {
                                c.cancel()
                            } catch (_: Throwable) {
                            }
                        }
                        done.countDown()
                    }
                } catch (e: Throwable) {
                    if (winner.get() == null) {
                        lastErr.set(e)
                        val elapsed = max(1L, SystemClock.elapsedRealtime() - t0)
                        AppLog.w(MIRROR_LOG_TAG, "更新源探测失败 $label 耗时=${elapsed}ms", e)
                    }
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        done.countDown()
                    }
                }
            }, "kino-feed-$i").apply { isDaemon = true }
            racer.start()
        }
        try {
            val finished = done.await(CHECK_TOTAL_DEADLINE_MS - 500L, TimeUnit.MILLISECONDS)
            if (cancel || taskGen.get() != myGen) throw InterruptedIOException()
            val result = winner.get()
            if (result != null) return result
            if (!finished) throw SocketTimeoutException("全部镜像并发探测超时")
            val err = lastErr.get()
            if (err is Exception) throw err
            throw IOException(err?.message ?: "no update source", err)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        } finally {
            for (c in raceCalls) {
                try {
                    c.cancel()
                } catch (_: Throwable) {
                }
                activeCalls.remove(c)
            }
            raceCalls.clear()
        }
    }

    @Throws(Exception::class)
    private fun readFeed(address: String): ByteArray {
        val c = connector.open(address, 0L)
        activeConnection = c
        return try {
            c.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val bytes = ByteArray(4096)
                while (true) {
                    val n = input.read(bytes)
                    if (n == -1) break
                    if (cancel) throw InterruptedIOException()
                    if (out.size() + n > 32768) throw IOException("feed limit")
                    out.write(bytes, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            activeConnections.remove(c)
            if (activeConnection === c) activeConnection = null
            c.disconnect()
        }
    }

    companion object {
        private const val MIRROR_LOG_TAG = "UpdateMirror"
        const val CHECK_CONNECT_TIMEOUT_MS: Int = 5000
        const val CHECK_READ_TIMEOUT_MS: Int = 6000
        const val CHECK_TOTAL_DEADLINE_MS: Long = 12000L

        private var instance: UpdateManager? = null

        @JvmStatic
        @Synchronized
        fun get(c: Context): UpdateManager {
            var cur = instance
            if (cur == null) {
                cur = UpdateManager(c.applicationContext)
                instance = cur
            }
            return cur
        }

        private fun createUpdaterPool(): ThreadPoolExecutor {
            val pool = ThreadPoolExecutor(
                4,
                4,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue()
            ) { r -> Thread(r, "kino-updater").apply { isDaemon = true } }
            pool.allowCoreThreadTimeOut(true)
            return pool
        }

        private val FEED_CLIENT: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CHECK_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(CHECK_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(8500L, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()

        @JvmStatic
        @Suppress("DEPRECATION")
        fun installedCode(c: Context): Int = try {
            c.packageManager.getPackageInfo(c.packageName, 0).versionCode
        } catch (_: Exception) {
            Int.MAX_VALUE
        }

        private fun mobileEdition(context: Context): Boolean = try {
            val info = context.packageManager.getApplicationInfo(
                context.packageName,
                PackageManager.GET_META_DATA
            )
            UpdatePolicy.mobileEdition(
                info.metaData?.getString("com.pilipala.marcomovie.EDITION")
            )
        } catch (e: PackageManager.NameNotFoundException) {
            throw IllegalStateException("无法识别安装版本", e)
        }

        @JvmStatic
        fun installedVersion(c: Context): String = try {
            c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "未知"
        } catch (_: Exception) {
            "未知"
        }

        @JvmStatic
        fun summarizeFailure(e: Throwable?): String =
            KinoUpdateVerifyAndErrorSupport.summarizeFailure(e)

        @JvmStatic
        @Suppress("DEPRECATION")
        @Throws(Exception::class)
        fun verifyApk(c: Context, file: File, r: Release) {
            if (file.length() != r.size || sha(file) != r.sha) throw IOException("digest")
            val pm = c.packageManager
            val flags =
                if (Build.VERSION.SDK_INT >= 28) {
                    PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                } else {
                    PackageManager.GET_SIGNATURES
                }
            val next = pm.getPackageArchiveInfo(
                file.absolutePath,
                flags or PackageManager.GET_META_DATA
            )
            val current = pm.getPackageInfo(c.packageName, flags)
            val appInfo = next?.applicationInfo
            if (next == null ||
                c.packageName != next.packageName ||
                next.versionCode != r.code ||
                next.versionCode <= current.versionCode ||
                r.version != next.versionName ||
                appInfo == null ||
                (Build.VERSION.SDK_INT >= 24 &&
                    (appInfo.minSdkVersion != r.minSdk || appInfo.minSdkVersion > Build.VERSION.SDK_INT))
            ) {
                throw IOException("package identity or compatibility")
            }
            val nextMobile = UpdatePolicy.mobileEdition(
                appInfo.metaData?.getString("com.pilipala.marcomovie.EDITION")
            )
            if (nextMobile != mobileEdition(c)) throw IOException("安装包类型不匹配")
            val a = packageSignatures(current)
            val b = packageSignatures(next)
            if (a.isEmpty() || a != b) throw IOException("signer")
        }

        private fun packageSignatures(info: PackageInfo?): Set<String> =
            KinoUpdateVerifyAndErrorSupport.packageSignatures(info)

        @JvmStatic
        @Throws(Exception::class)
        fun sha(file: File): String = KinoUpdateVerifyAndErrorSupport.sha256Hex(file)

        @JvmStatic
        @Throws(Exception::class)
        fun open(address: String): HttpURLConnection = openInternal(address, 0L, null)

        @Throws(Exception::class)
        private fun openInternal(
            startAddress: String,
            offset: Long,
            owner: UpdateManager?
        ): HttpURLConnection {
            var address = startAddress
            val readTimeoutMs = if (offset == 0L) CHECK_READ_TIMEOUT_MS else 12000
            for (hops in 0 until 6) {
                if (owner != null && owner.cancel) throw InterruptedIOException()
                if (!UpdatePolicy.transferUrl(address)) throw IOException("untrusted host")
                val c = URL(address).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = CHECK_CONNECT_TIMEOUT_MS
                c.readTimeout = readTimeoutMs
                if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
                c.setRequestProperty("User-Agent", "Kino-Updater/1.0")
                c.setRequestProperty("Accept-Encoding", "identity")
                c.useCaches = false
                if (owner != null) {
                    owner.activeConnection = c
                    owner.activeConnections.add(c)
                }
                val status = try {
                    c.responseCode
                } catch (e: Exception) {
                    if (owner != null) {
                        owner.activeConnections.remove(c)
                        if (owner.activeConnection === c) owner.activeConnection = null
                    }
                    c.disconnect()
                    throw e
                }
                if (status == 200 || (offset > 0 && status == 206)) return c
                if (owner != null) {
                    owner.activeConnections.remove(c)
                    if (owner.activeConnection === c) owner.activeConnection = null
                }
                if (KinoUpdateVerifyAndErrorSupport.isRedirectStatus(status)) {
                    val next = c.getHeaderField("Location")
                    c.disconnect()
                    if (next == null) throw IOException("redirect")
                    address = URI(address).resolve(next).toString()
                } else {
                    c.disconnect()
                    throw IOException("HTTP $status")
                }
            }
            throw IOException("redirect limit")
        }
    }
}
