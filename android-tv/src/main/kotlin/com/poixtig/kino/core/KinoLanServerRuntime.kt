package com.poixtig.kino.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared auto-expiring Kotlin Coroutines runtime for Kino's 8 local LAN helper HTTP servers
 * (config transfer, crash report sharing, nav customization, remote input, search QR, LAN config
 * bridge, remote admin config, and wallpaper upload).
 *
 * Replaces 8 separate per-server ThreadPoolExecutors with one bounded, zero-core-thread daemon
 * backing pool and isolated per-server Sessions that preserve concurrency limits, backpressure
 * rejection, and clean per-session cancellation on close().
 */
@OptIn(ExperimentalCoroutinesApi::class)
object KinoLanServerRuntime {

    private val workerSeq = AtomicInteger(1)

    private val backingPool: ThreadPoolExecutor =
        ThreadPoolExecutor(
            0,
            8,
            20L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue<Runnable>(),
        ) { runnable ->
            Thread(runnable, "kino-lan-worker-${workerSeq.getAndIncrement()}").apply {
                isDaemon = true
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }

    private val sharedDispatcher: CoroutineDispatcher = backingPool.asCoroutineDispatcher()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }

    @JvmStatic
    fun openSession(name: String, maxConcurrency: Int, maxPending: Int): Session {
        val safeConcurrency = maxOf(1, minOf(8, maxConcurrency))
        val safePending = maxOf(0, maxPending)
        return Session(name, safeConcurrency, safePending)
    }

    class Session internal constructor(
        private val name: String,
        maxConcurrency: Int,
        maxPending: Int,
    ) : Closeable {
        private val closed = AtomicBoolean(false)
        private val inFlight = AtomicInteger(0)
        private val maxTotal = maxConcurrency + maxPending
        private val supervisor = SupervisorJob()
        private val lane = sharedDispatcher.limitedParallelism(maxConcurrency)
        private val scope = CoroutineScope(supervisor + lane + exceptionHandler)

        fun execute(task: Runnable) {
            if (closed.get()) {
                throw RejectedExecutionException("$name session is closed")
            }
            val current = inFlight.incrementAndGet()
            if (current > maxTotal) {
                inFlight.decrementAndGet()
                throw RejectedExecutionException("$name concurrency cap reached ($maxTotal)")
            }
            try {
                scope.launch {
                    try {
                        task.run()
                    } finally {
                        inFlight.decrementAndGet()
                    }
                }
            } catch (t: Throwable) {
                inFlight.decrementAndGet()
                throw t
            }
        }

        fun isClosed(): Boolean = closed.get()

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                supervisor.cancel()
            }
        }
    }
}
