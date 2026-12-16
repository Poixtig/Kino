// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Structured Kotlin Coroutines coordinator for TV playback sessions & playback resolution.
 * - Serializes hardware-sensitive player initialization under a coroutine Mutex
 * - Scopes delayed retry/clock callbacks to the active session ID
 * - Consolidates playback resolution (6-way) and native destroy serialization (1-way) onto
 *   Kotlinx Coroutines 1.11.0 Dispatchers.IO.limitedParallelism(...) with zero idle OS threads.
 */
object KinoPlaybackSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val initMutex = Mutex()
    private val activeSessionId = AtomicInteger(0)
    private val sessionJobs = ConcurrentHashMap<Int, CopyOnWriteArrayList<Job>>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val resolvePool: ExecutorService =
        CoroutineExecutorService(Dispatchers.IO.limitedParallelism(6))

    @OptIn(ExperimentalCoroutinesApi::class)
    private val serialNativePool: ExecutorService =
        CoroutineExecutorService(Dispatchers.IO.limitedParallelism(1))

    @JvmStatic
    fun resolveExecutor(): ExecutorService = resolvePool

    @JvmStatic
    fun serialNativeExecutor(): ExecutorService = serialNativePool

    @JvmStatic
    fun beginSession(sessionId: Int) {
        val previous = activeSessionId.getAndSet(sessionId)
        if (previous != sessionId) {
            cancelSession(previous)
        }
        cancelStaleSessions(sessionId)
    }

    @JvmStatic
    fun endSession(sessionId: Int) {
        activeSessionId.compareAndSet(sessionId, sessionId + 1)
        cancelSession(sessionId)
        KinoStallRecoveryPolicy.clearSession(sessionId)
    }

    @JvmStatic
    fun isSessionActive(sessionId: Int): Boolean {
        return activeSessionId.get() == sessionId
    }

    @JvmStatic
    fun launchInit(sessionId: Int, action: Runnable?): Job? {
        if (action == null) return null
        val fresh = CopyOnWriteArrayList<Job>()
        val bucket = sessionJobs.putIfAbsent(sessionId, fresh) ?: fresh
        lateinit var job: Job
        job =
            scope.launch {
                try {
                    initMutex.withLock {
                        if (activeSessionId.get() != sessionId) return@withLock
                        action.run()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                } finally {
                    bucket.remove(job)
                    if (bucket.isEmpty()) {
                        sessionJobs.remove(sessionId, bucket)
                    }
                }
            }
        bucket.add(job)
        return job
    }

    @JvmStatic
    fun scheduleOnMain(sessionId: Int, delayMs: Long, action: Runnable?): Job? {
        if (action == null) return null
        val fresh = CopyOnWriteArrayList<Job>()
        val bucket = sessionJobs.putIfAbsent(sessionId, fresh) ?: fresh
        lateinit var job: Job
        job =
            scope.launch {
                try {
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    if (activeSessionId.get() != sessionId) return@launch
                    mainHandler.post {
                        if (activeSessionId.get() == sessionId) {
                            try {
                                action.run()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } finally {
                    bucket.remove(job)
                    if (bucket.isEmpty()) {
                        sessionJobs.remove(sessionId, bucket)
                    }
                }
            }
        bucket.add(job)
        return job
    }

    @JvmStatic
    fun cancelSession(sessionId: Int) {
        val jobs = sessionJobs.remove(sessionId) ?: return
        for (job in jobs) {
            job.cancel()
        }
    }

    @JvmStatic
    fun clearAll() {
        val keys = sessionJobs.keys.toList()
        for (key in keys) {
            cancelSession(key)
        }
        KinoStallRecoveryPolicy.clearAll()
    }

    private fun cancelStaleSessions(currentSessionId: Int) {
        for (id in sessionJobs.keys) {
            if (id < currentSessionId) {
                cancelSession(id)
            }
        }
    }

    private class CoroutineExecutorService(
        dispatcher: CoroutineDispatcher,
    ) : AbstractExecutorService() {
        private val execScope = CoroutineScope(SupervisorJob() + dispatcher)

        override fun execute(command: Runnable) {
            execScope.launch {
                command.run()
            }
        }

        override fun shutdown() {
            // Shared process-lifetime coroutine dispatcher; intentionally no-op.
        }

        override fun shutdownNow(): MutableList<Runnable> = Collections.emptyList()

        override fun isShutdown(): Boolean = false

        override fun isTerminated(): Boolean = false

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = false
    }
}
