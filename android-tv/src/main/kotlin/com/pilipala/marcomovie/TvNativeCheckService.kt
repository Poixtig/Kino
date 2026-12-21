// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import com.poixtig.kino.core.KinoExecutors
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import org.json.JSONObject

/** Keeps native search outside the TV UI process. Health checks remain serial. */
class TvNativeCheckService : Service() {
    private val engine: ExecutorService =
        KinoExecutors.newBoundedPool("tv-native-check-engine", 1, 30L)
    private val pageWorkers: ThreadPoolExecutor = createPageWorkers()
    private val pages = ConcurrentHashMap<IBinder, FutureTask<Void>>()
    private var proxy: LocalProxy? = null

    private val inbox = Messenger(
        Handler(Looper.getMainLooper()) { msg ->
            when {
                msg.what == SEARCH && msg.replyTo != null -> {
                    val id = msg.arg1
                    val data = msg.data
                    val reply = msg.replyTo
                    try {
                        engine.execute { search(data, id, reply) }
                    } catch (_: RejectedExecutionException) {
                    }
                }
                msg.what == SEARCH_PAGE && msg.replyTo != null -> {
                    enqueuePage(msg.replyTo.binder, msg.data)
                }
                msg.what == CANCEL_PAGE && msg.replyTo != null -> {
                    val task = pages.remove(msg.replyTo.binder)
                    if (task != null) {
                        task.cancel(true)
                        pageWorkers.remove(task)
                    }
                }
            }
            true
        }
    )

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 28) {
            WebView.setDataDirectorySuffix("tv_source_check")
        }
    }

    override fun onBind(intent: Intent?): IBinder = inbox.binder

    private fun open(site: Cms.Site, data: Bundle): SourceEngine {
        val cfg = Cms.Config()
        cfg.origin = data.getString("origin") ?: ""
        cfg.spider = data.getString("spider") ?: ""
        cfg.sites.add(site)
        synchronized(this) {
            val current = proxy
            if (current == null) {
                proxy = LocalProxy(application, cfg)
            } else {
                current.config = cfg
            }
        }
        return CspEngine(application, cfg, site)
    }

    private fun enqueuePage(owner: IBinder, data: Bundle) {
        val write: ParcelFileDescriptor = data.getParcelable("output") ?: return
        val task = object : FutureTask<Void>(Callable<Void> {
            val until = data.getLong("until")
            if (!TvNativeSearchPage.canRun(until, SystemClock.elapsedRealtime())) return@Callable null
            val site = unpack(data)
            if (!handles(site)) return@Callable null
            if (Log.isLoggable("MarcoSearchIPC", Log.DEBUG)) {
                Log.d("MarcoSearchIPC", "page started in source_check")
            }
            val source = open(site, data)
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { stream ->
                    if (!TvNativeSearchPage.canRun(until, SystemClock.elapsedRealtime())) return@Callable null
                    val raw = source.search(data.getString("term"), data.getInt("page"))
                    if (TvNativeSearchPage.canRun(until, SystemClock.elapsedRealtime())) {
                        TvNativeSearchPage.write(raw, stream)
                    }
                }
            } finally {
                source.close()
            }
            null
        }) {
            override fun done() {
                pages.remove(owner, this)
                closeQuietly(write)
            }
        }
        // Each bound client owns one page. Cancelling its work never calls into another plugin.
        if (pages.putIfAbsent(owner, task) != null) {
            task.cancel(false)
            closeQuietly(write)
            return
        }
        try {
            pageWorkers.execute(task)
        } catch (_: RejectedExecutionException) {
            pages.remove(owner, task)
            task.cancel(false)
            closeQuietly(write)
        }
    }

    private fun search(b: Bundle, id: Int, target: Messenger) {
        try {
            reply(target, STARTED, id, null)
        } catch (_: RemoteException) {
            return
        }
        var source: SourceEngine? = null
        val result = Bundle()
        try {
            val site = unpack(b)
            source = open(site, b)
            val raw =
                if (source is CspEngine) {
                    source.checkSearch(TvSourceCheck.TERM)
                } else {
                    source.search(TvSourceCheck.TERM, 1)
                }
            val videos = TvSourceCheck.parse(raw)
            result.putString(
                "state",
                (if (videos.isEmpty()) TvSourceCheck.State.EMPTY else TvSourceCheck.State.HIT).name
            )
            result.putString(
                "evidence",
                if (videos.isEmpty()) "native-empty-v1" else TvSourceCheck.evidence(videos)
            )
        } catch (error: Exception) {
            result.putString("state", TvSourceCheck.error(error).name)
        } catch (error: LinkageError) {
            result.putString("state", TvSourceCheck.error(error).name)
        } finally {
            try {
                reply(target, RESULT, id, result)
            } catch (_: RemoteException) {
            }
            source?.close()
        }
    }

    override fun onDestroy() {
        for (task in pages.values) task.cancel(true)
        pageWorkers.shutdownNow()
        engine.shutdownNow()
        // A native plugin can ignore interruption. No other component lives in this private process.
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    companion object {
        const val SEARCH = 1
        const val STARTED = 2
        const val RESULT = 3
        const val SEARCH_PAGE = 4
        const val CANCEL_PAGE = 5

        private fun createPageWorkers(): ThreadPoolExecutor {
            val seq = AtomicInteger(1)
            val pool = ThreadPoolExecutor(
                2,
                2,
                30L,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(16)
            ) { r ->
                Thread(r, "tv-native-page-${seq.getAndIncrement()}").apply { isDaemon = true }
            }
            pool.allowCoreThreadTimeOut(true)
            return pool
        }

        private fun closeQuietly(fd: ParcelFileDescriptor) {
            try {
                fd.close()
            } catch (_: IOException) {
            }
        }

        @JvmStatic
        fun handles(site: Cms.Site): Boolean =
            CspEngine.eligible(site) && !JsEngine.eligible(site)

        @JvmStatic
        fun request(config: Cms.Config, site: Cms.Site): Bundle {
            val b = Bundle()
            b.putString("spider", site.defaultJar(config))
            b.putString("origin", config.origin)
            b.putString("api", site.api)
            b.putString("jar", site.jar)
            b.putString("key", site.key)
            b.putString("originalKey", site.originalKey)
            b.putString("originalApi", site.originalApi)
            b.putString("name", site.name)
            b.putString("playUrl", site.playUrl)
            b.putBoolean("requiresParser", site.requiresParser)
            val headers = Bundle()
            val siteHeaders = site.headers
            if (siteHeaders != null) {
                for ((name, value) in siteHeaders) {
                    headers.putString(name, value)
                }
            }
            b.putBundle("headers", headers)
            val ext = site.ext
            if (ext != null) {
                b.putString("ext", ext.toString())
                b.putInt("kind", if (ext is JSONObject) 1 else if (ext is JSONArray) 2 else 0)
            }
            return b
        }

        @Throws(Exception::class)
        private fun unpack(b: Bundle): Cms.Site {
            val s = Cms.Site()
            s.type = 3
            s.key = b.getString("key") ?: ""
            s.originalKey = b.getString("originalKey") ?: ""
            s.originalApi = b.getString("originalApi") ?: ""
            s.api = b.getString("api") ?: ""
            s.jar = b.getString("jar") ?: ""
            s.name = b.getString("name") ?: ""
            s.playUrl = b.getString("playUrl") ?: ""
            s.requiresParser = b.getBoolean("requiresParser")
            val headers = b.getBundle("headers")
            if (headers != null) {
                for (name in headers.keySet()) {
                    headers.getString(name)?.let { s.headers[name] = it }
                }
            }
            val ext = b.getString("ext")
            s.ext = when (b.getInt("kind")) {
                1 -> JSONObject(ext)
                2 -> JSONArray(ext)
                else -> ext
            }
            return s
        }

        @Throws(RemoteException::class)
        private fun reply(target: Messenger, what: Int, id: Int, result: Bundle?) {
            val msg = Message.obtain(null, what)
            msg.arg1 = id
            if (result != null) msg.data = result
            target.send(msg)
        }
    }
}
