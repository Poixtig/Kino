package com.poixtig.kino.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.ArrayList
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared auto-expiring Kotlin Coroutines runtime for Kino's local LAN HTTP servers, spider
 * gateway, DLNA cast HTTP listener, magnet local proxy, and serial download metadata persistence.
 *
 * Replaces separate per-service ThreadPoolExecutors and non-expiring single-thread executors with
 * one bounded, zero-core-thread daemon backing pool and isolated per-service Sessions.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object KinoLanServerRuntime {

    private val workerSeq = AtomicInteger(1)

    private val backingPool: ThreadPoolExecutor =
        ThreadPoolExecutor(
            0,
            10,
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
        val safeConcurrency = maxOf(1, minOf(10, maxConcurrency))
        val safePending = maxOf(0, maxPending)
        return Session(name, safeConcurrency, safePending)
    }

    class Session internal constructor(
        private val name: String,
        maxConcurrency: Int,
        maxPending: Int,
    ) : Closeable, Executor {
        private val closed = AtomicBoolean(false)
        private val inFlight = AtomicInteger(0)
        private val maxTotal = maxConcurrency + maxPending
        private val supervisor = SupervisorJob()
        private val lane = sharedDispatcher.limitedParallelism(maxConcurrency)
        private val scope = CoroutineScope(supervisor + lane + exceptionHandler)
        private val pendingTasks: MutableSet<Runnable> =
            Collections.newSetFromMap(ConcurrentHashMap<Runnable, Boolean>())

        override fun execute(task: Runnable) {
            if (closed.get()) {
                throw RejectedExecutionException("$name session is closed")
            }
            val current = inFlight.incrementAndGet()
            if (current > maxTotal) {
                inFlight.decrementAndGet()
                throw RejectedExecutionException("$name concurrency cap reached ($maxTotal)")
            }
            pendingTasks.add(task)
            try {
                scope.launch {
                    try {
                        if (pendingTasks.remove(task) && !closed.get()) {
                            task.run()
                        }
                    } finally {
                        pendingTasks.remove(task)
                        inFlight.decrementAndGet()
                    }
                }
            } catch (t: Throwable) {
                pendingTasks.remove(task)
                inFlight.decrementAndGet()
                throw t
            }
        }

        fun isClosed(): Boolean = closed.get()

        fun closeAndDrain(): List<Runnable> {
            closed.set(true)
            supervisor.cancel()
            val drained = ArrayList<Runnable>()
            val it = pendingTasks.iterator()
            while (it.hasNext()) {
                val r = it.next()
                it.remove()
                drained.add(r)
            }
            return drained
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                supervisor.cancel()
                pendingTasks.clear()
            }
        }
    }
}
