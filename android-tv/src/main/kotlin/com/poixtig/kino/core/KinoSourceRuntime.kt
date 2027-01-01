// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Structured Kotlin Coroutines runtime for source page loading, generation-scoped cancellation,
 * and serialized asynchronous source engine teardown.
 */
object KinoSourceRuntime {

    fun interface ResultCallback<T> {
        fun onResult(value: T)
    }

    fun interface ErrorCallback {
        fun onError(error: Throwable)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val closeMutex = Mutex()
    private val generationJobs = ConcurrentHashMap<Int, CopyOnWriteArrayList<Job>>()

    @JvmStatic
    fun closeAsync(action: Runnable?) {
        if (action == null) return
        scope.launch {
            closeMutex.withLock {
                try {
                    action.run()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
            }
        }
    }

    @JvmStatic
    fun <T> launchPage(
        generation: Int,
        siteKey: String?,
        timeoutMs: Long,
        work: Callable<T>,
        onSuccess: ResultCallback<T>,
        onError: ErrorCallback,
    ): Job {
        val fresh = CopyOnWriteArrayList<Job>()
        val bucket = generationJobs.putIfAbsent(generation, fresh) ?: fresh
        lateinit var job: Job
        job =
            scope.launch {
                val startedAt = SystemClock.elapsedRealtime()
                try {
                    val effectiveTimeoutMs =
                        if (timeoutMs > 0L && !siteKey.isNullOrBlank()) {
                            KinoSiteHealthTracker.recommendedTimeoutMs(siteKey, timeoutMs)
                        } else {
                            timeoutMs
                        }
                    val value =
                        if (effectiveTimeoutMs > 0L) {
                            withTimeout(effectiveTimeoutMs) { work.call() }
                        } else {
                            work.call()
                        }
                    if (!siteKey.isNullOrBlank()) {
                        KinoSiteHealthTracker.recordSuccess(
                            siteKey,
                            SystemClock.elapsedRealtime() - startedAt,
                        )
                    }
                    mainHandler.post {
                        try {
                            onSuccess.onResult(value)
                        } catch (_: Throwable) {
                        }
                    }
                } catch (timeout: TimeoutCancellationException) {
                    if (!siteKey.isNullOrBlank()) {
                        KinoSiteHealthTracker.recordFailure(siteKey, "timeout")
                    }
                    mainHandler.post {
                        try {
                            onError.onError(timeout)
                        } catch (_: Throwable) {
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    if (!siteKey.isNullOrBlank()) {
                        KinoSiteHealthTracker.recordFailure(siteKey, error.message)
                    }
                    mainHandler.post {
                        try {
                            onError.onError(error)
                        } catch (_: Throwable) {
                        }
                    }
                } finally {
                    bucket.remove(job)
                    if (bucket.isEmpty()) {
                        generationJobs.remove(generation, bucket)
                    }
                }
            }
        bucket.add(job)
        cancelStaleGenerations(generation)
        return job
    }

    @JvmStatic
    fun cancelGeneration(generation: Int) {
        val jobs = generationJobs.remove(generation) ?: return
        for (job in jobs) {
            job.cancel()
        }
    }

    @JvmStatic
    fun cancelAllPageJobs() {
        val keys = generationJobs.keys.toList()
        for (gen in keys) {
            cancelGeneration(gen)
        }
    }

    private fun cancelStaleGenerations(currentGeneration: Int) {
        for (gen in generationJobs.keys) {
            if (gen < currentGeneration) {
                cancelGeneration(gen)
            }
        }
    }
}
