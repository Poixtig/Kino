// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import java.io.FilterInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.WeakHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Owned by one background worker. Each binding has its own mailbox so late replies cannot cross runs. */
internal class TvNativeCheckClient(context: Context) : AutoCloseable {
    private val context: Context = context.applicationContext
    private var binding: Binding? = null
    private var remote: Messenger? = null
    private var sequence: Int = 0

    private class Binding : ServiceConnection {
        val events = LinkedBlockingQueue<Message>()
        val reply =
            Messenger(
                Handler(Looper.getMainLooper()) { msg ->
                    events.offer(Message.obtain(msg))
                    true
                },
            )

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            events.offer(Message.obtain(null, CONNECTED, Messenger(service)))
        }

        override fun onServiceDisconnected(name: ComponentName) {
            events.offer(Message.obtain(null, LOST))
        }
    }

    private fun interface Current {
        fun valid(): Boolean
    }

    @Throws(InterruptedException::class)
    private fun connect(): Boolean {
        if (binding != null) return remote != null
        val next = Binding()
        if (!context.bindService(
                Intent(context, TvNativeCheckService::class.java),
                next,
                Context.BIND_AUTO_CREATE,
            )
        ) {
            return false
        }
        binding = next
        val ready = next.events.poll(10, TimeUnit.SECONDS)
        if (ready == null || ready.what != CONNECTED) {
            close()
            return false
        }
        remote = ready.obj as? Messenger
        if (remote == null) {
            close()
            return false
        }
        return true
    }

    @Throws(Exception::class)
    private fun searchPage(
        config: Cms.Config,
        site: Cms.Site,
        term: String,
        page: Int,
        scope: Current,
    ): String {
        if (!connect()) throw IOException("来源搜索进程未能连接")
        if (!scope.valid() || Thread.currentThread().isInterrupted) {
            throw InterruptedException()
        }
        val activeBinding = binding ?: throw IOException("来源搜索进程未能连接")
        val activeRemote = remote ?: throw IOException("来源搜索进程未能连接")
        val query = Message.obtain(null, TvNativeCheckService.SEARCH_PAGE)
        query.replyTo = activeBinding.reply
        val data = TvNativeCheckService.request(config, site)
        data.putString("term", term)
        data.putInt("page", page)
        val until = SystemClock.elapsedRealtime() + 30_000L
        data.putLong("until", until)
        val pipe = ParcelFileDescriptor.createPipe()
        var completed = false
        try {
            ParcelFileDescriptor.AutoCloseInputStream(pipe[0]).use { input ->
                pipe[1].use { write ->
                    data.putParcelable("output", write)
                    query.data = data
                    activeRemote.send(query)
                    // Only the service holds a writer now. Process death gives the reader EOF.
                    write.close()
                    val fd = StructPollfd().apply {
                        this.fd = pipe[0].fileDescriptor
                        this.events = OsConstants.POLLIN.toShort()
                    }
                    val fds = arrayOf(fd)
                    val pageJson =
                        TvNativeSearchPage.read(
                            object : FilterInputStream(input) {
                                @Throws(IOException::class)
                                private fun await() {
                                    while (!Thread.currentThread().isInterrupted && scope.valid()) {
                                        val left = until - SystemClock.elapsedRealtime()
                                        if (left <= 0L) throw SocketTimeoutException("来源搜索超时")
                                        try {
                                            if (Os.poll(fds, minOf(150L, left).toInt()) > 0) return
                                        } catch (e: ErrnoException) {
                                            if (e.errno != OsConstants.EINTR) throw IOException(e)
                                        }
                                    }
                                    throw InterruptedIOException("已取消来源搜索")
                                }

                                @Throws(IOException::class)
                                override fun read(): Int {
                                    await()
                                    return super.read()
                                }

                                @Throws(IOException::class)
                                override fun read(b: ByteArray, off: Int, n: Int): Int {
                                    await()
                                    return super.read(b, off, n)
                                }
                            },
                        )
                    completed = true
                    if (Log.isLoggable("KinoSearchIPC", Log.DEBUG)) {
                        Log.d("KinoSearchIPC", "page received")
                    }
                    return pageJson
                }
            }
        } finally {
            if (!completed) {
                if (Log.isLoggable("KinoSearchIPC", Log.DEBUG)) {
                    Log.d("KinoSearchIPC", "page interrupted or unavailable")
                }
                val cancel = Message.obtain(null, TvNativeCheckService.CANCEL_PAGE)
                cancel.replyTo = activeBinding.reply
                try {
                    activeRemote.send(cancel)
                } catch (_: RemoteException) {
                }
            }
        }
    }

    @Throws(InterruptedException::class)
    fun search(config: Cms.Config, site: Cms.Site, pass: String): TvSourceCheck.Result {
        var started = 0L
        var state = TvSourceCheck.State.BUSY
        try {
            if (!connect()) return TvSourceCheck.Result(state, 0L, pass, "")
            val activeBinding = binding ?: return TvSourceCheck.Result(state, 0L, pass, "")
            val activeRemote = remote ?: return TvSourceCheck.Result(state, 0L, pass, "")
            val id = ++sequence
            val query = Message.obtain(null, TvNativeCheckService.SEARCH)
            query.arg1 = id
            query.replyTo = activeBinding.reply
            query.data = TvNativeCheckService.request(config, site)
            activeRemote.send(query)
            var until = SystemClock.elapsedRealtime() + 10_000L
            while (true) {
                val event =
                    activeBinding.events.poll(
                        maxOf(0L, until - SystemClock.elapsedRealtime()),
                        TimeUnit.MILLISECONDS,
                    )
                if (event == null || event.what == LOST || event.what == CONNECTED) {
                    if (started > 0L) {
                        state =
                            if (event == null) {
                                TvSourceCheck.State.TIMEOUT
                            } else {
                                TvSourceCheck.State.ENGINE_EXIT
                            }
                    }
                    break
                }
                if (event.arg1 != id) continue
                if (event.what == TvNativeCheckService.STARTED) {
                    started = SystemClock.elapsedRealtime()
                    until = started + 8_000L
                } else if (event.what == TvNativeCheckService.RESULT && started > 0L) {
                    val body = event.data
                    val stateName = body.getString("state", "FAILED") ?: "FAILED"
                    state =
                        try {
                            TvSourceCheck.State.valueOf(stateName)
                        } catch (_: IllegalArgumentException) {
                            TvSourceCheck.State.FAILED
                        }
                    return TvSourceCheck.Result(
                        state,
                        SystemClock.elapsedRealtime() - started,
                        pass,
                        body.getString("evidence", "") ?: "",
                    )
                }
            }
        } catch (_: RemoteException) {
            if (started > 0L) state = TvSourceCheck.State.ENGINE_EXIT
        }
        close()
        return TvSourceCheck.Result(
            state,
            if (started == 0L) 0L else SystemClock.elapsedRealtime() - started,
            pass,
            "",
        )
    }

    override fun close() {
        val current = binding
        binding = null
        remote = null
        if (current != null) {
            try {
                context.unbindService(current)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    companion object {
        private const val CONNECTED: Int = -1
        private const val LOST: Int = -2
        private val families = WeakHashMap<Cms.Config, TvNativeSearchPage.Family>()

        private fun family(cfg: Cms.Config): TvNativeSearchPage.Family {
            synchronized(families) {
                return families.getOrPut(cfg) { TvNativeSearchPage.Family(cfg) }
            }
        }

        private fun useWorker(a: MainActivity, cfg: Cms.Config?, site: Cms.Site?): Boolean {
            if (cfg == null || site == null || !TvNativeCheckService.handles(site)) return false
            if (TvNativeSearchPage.affected(site.type, site.api)) return true
            // Existing private-space engines retain their own configuration and account state.
            if (a.privateMode) return false
            val candidates = family(cfg)
            val files = a.application.filesDir
            val cached =
                TvNativeSearchPage.Family.Cache { declaration ->
                    CspEngine.selectedContentId(files, declaration)
                }
            val now = SystemClock.elapsedRealtime()
            return candidates.contains(site.primaryJar(cfg), cached, now) ||
                candidates.contains(site.defaultJar(cfg), cached, now)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun fetchPage(
            activity: MainActivity,
            scope: TvSearchContext?,
            site: Cms.Site,
            term: String,
            page: Int,
        ): Cms.Listing {
            val snapshot = activity.config
            if (scope == null ||
                !scope.matches(snapshot, activity.privateMode, activity.engineEpoch) ||
                Thread.currentThread().isInterrupted
            ) {
                throw InterruptedException()
            }
            val raw: String
            if (snapshot != null && activity.isTvDevice() && useWorker(activity, snapshot, site)) {
                if (!activity.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)) {
                    throw IOException("此来源的扩展插件已关闭")
                }
                TvNativeCheckClient(activity).use { client ->
                    raw =
                        client.searchPage(snapshot, site, term, page) {
                            scope.matches(activity.config, activity.privateMode, activity.engineEpoch)
                        }
                }
            } else {
                val direct = SourceController.engine(activity, site, scope)
                if (!scope.matches(activity.config, activity.privateMode, activity.engineEpoch) ||
                    Thread.currentThread().isInterrupted
                ) {
                    throw InterruptedException()
                }
                raw = direct.search(term, page)
            }
            if (!scope.matches(activity.config, activity.privateMode, activity.engineEpoch) ||
                Thread.currentThread().isInterrupted
            ) {
                throw InterruptedException()
            }
            return Cms.listing(raw)
        }
    }
}
