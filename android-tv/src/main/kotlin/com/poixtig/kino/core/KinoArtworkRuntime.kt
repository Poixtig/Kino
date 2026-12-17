// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.Process
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.ArrayDeque
import java.util.Collections
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Unified Kotlin Coroutines runtime for Android TV artwork, ClearLogo resolution, episode
 * metadata/still previews, seek-frame previews, and Douban score lookups.
 *
 * Replaces 9 separate ad-hoc Java ThreadPoolExecutors with a single auto-expiring bounded worker
 * backing pool and isolated limitedParallelism lanes, cutting native thread-stack overhead on
 * 32-bit Android TV devices while preserving per-subsystem concurrency and backpressure semantics.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object KinoArtworkRuntime {

    fun interface TrimCallback {
        fun onTrim(level: Int)
    }

    fun interface KeyDropCallback {
        fun onDrop(key: String)
    }

    private val workerSeq = AtomicInteger(1)
    private val httpSeq = AtomicInteger(1)

    private val backingPool: ThreadPoolExecutor =
        ThreadPoolExecutor(
            6,
            6,
            25L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue<Runnable>(),
        ) { runnable ->
            Thread(
                {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    } catch (_: Throwable) {
                    }
                    runnable.run()
                },
                "kino-art-worker-${workerSeq.getAndIncrement()}",
            ).apply { isDaemon = true }
        }.apply {
            allowCoreThreadTimeOut(true)
        }

    private val sharedDispatcher: CoroutineDispatcher = backingPool.asCoroutineDispatcher()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + sharedDispatcher + exceptionHandler)

    private val logoResolveDispatcher = sharedDispatcher.limitedParallelism(4)
    private val logoPrewarmDispatcher = sharedDispatcher.limitedParallelism(2)
    private val logoFetchDispatcher = sharedDispatcher.limitedParallelism(4)
    private val episodeLookupDispatcher = sharedDispatcher.limitedParallelism(2)
    private val episodeFrameDispatcher = sharedDispatcher.limitedParallelism(1)
    private val seekPreviewDispatcher = sharedDispatcher.limitedParallelism(1)
    private val scoreDiskDispatcher = sharedDispatcher.limitedParallelism(1)
    private val scoreFetchDispatcher = sharedDispatcher.limitedParallelism(2)

    private val logoResolveExecutor: ExecutorService =
        DispatcherExecutorService(scope, logoResolveDispatcher)
    private val logoPrewarmExecutor: Executor =
        Executor { command -> scope.launch(logoPrewarmDispatcher) { command.run() } }
    private val logoFetchExecutor: ExecutorService =
        DispatcherExecutorService(scope, logoFetchDispatcher)

    // Deadlock-free Dispatchers.IO lanes for ImmersivePoster / ImmersiveMetadataScraper
    // (total bounded concurrency 32 << Dispatchers.IO 64-thread cap; zero dedicated pools)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val heroActiveExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(4))
    private val hdBackdropExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(4))
    private val heroPrewarmExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(2))
    private val raceProbeExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(8))
    private val subProbeExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(8))
    private val ratingResolveExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(3))
    private val curatedPortraitExecutor: ExecutorService =
        DispatcherExecutorService(ioScope, Dispatchers.IO.limitedParallelism(2))
    private val heroPhotoReviewDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val pendingHeroPhotoReview = AtomicReference<Job?>(null)

    private val httpClientExecutor: ThreadPoolExecutor by lazy {
        ThreadPoolExecutor(
            8,
            8,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue<Runnable>(),
        ) { runnable ->
            Thread(
                {
                    try {
                        runnable.run()
                    } catch (_: RuntimeException) {
                    }
                },
                "kino-art-http-${httpSeq.getAndIncrement()}",
            ).apply {
                isDaemon = true
                setUncaughtExceptionHandler { _, _ -> }
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }
    }

    private val episodeLookupPending = AtomicInteger(0)
    private val episodeFramePending = AtomicInteger(0)
    private val stillDecodeBusy = AtomicBoolean(false)
    private val scoreDiskPending = AtomicInteger(0)

    private data class QueuedScoreTask(val key: String, val runnable: Runnable)

    private val scoreFetchLock = Any()
    private val scoreFetchQueue = ArrayDeque<QueuedScoreTask>()
    private var scoreFetchActive = 0
    private const val SCORE_FETCH_MAX_ACTIVE = 2
    private const val SCORE_FETCH_MAX_PENDING = 64

    private val trimCallbacks = CopyOnWriteArrayList<TrimCallback>()

    @JvmStatic
    fun httpExecutor(): ExecutorService = httpClientExecutor

    @JvmStatic
    fun logoPool(): ExecutorService = logoResolveExecutor

    @JvmStatic
    fun logoPrewarmPool(): Executor = logoPrewarmExecutor

    @JvmStatic
    fun logoFetchPool(): ExecutorService = logoFetchExecutor

    @JvmStatic
    fun heroPool(): ExecutorService = heroActiveExecutor

    @JvmStatic
    fun hdBackdropPool(): ExecutorService = hdBackdropExecutor

    @JvmStatic
    fun heroPrewarmPool(): ExecutorService = heroPrewarmExecutor

    @JvmStatic
    fun raceProbePool(): ExecutorService = raceProbeExecutor

    @JvmStatic
    fun subProbePool(): ExecutorService = subProbeExecutor

    @JvmStatic
    fun ratingPool(): ExecutorService = ratingResolveExecutor

    @JvmStatic
    fun curatedPortraitPool(): ExecutorService = curatedPortraitExecutor

    @JvmStatic
    fun submitLatestHeroPhotoReview(task: Runnable) {
        val job =
            ioScope.launch(heroPhotoReviewDispatcher) {
                task.run()
            }
        val prev = pendingHeroPhotoReview.getAndSet(job)
        if (prev != null && prev !== job) {
            prev.cancel()
        }
    }

    @JvmStatic
    fun submitEpisodeLookup(task: Runnable): Future<*> {
        return submitBounded(
            dispatcher = episodeLookupDispatcher,
            pendingCounter = episodeLookupPending,
            maxPending = 12,
            task = task,
        )
    }

    @JvmStatic
    fun submitEpisodeFrame(task: Runnable): Future<*> {
        return submitBounded(
            dispatcher = episodeFrameDispatcher,
            pendingCounter = episodeFramePending,
            maxPending = 8,
            task = task,
        )
    }

    @JvmStatic
    fun tryExecuteStillDecode(task: Runnable) {
        if (!stillDecodeBusy.compareAndSet(false, true)) {
            throw RejectedExecutionException("Still decoder busy")
        }
        try {
            scope.launch(Dispatchers.IO) {
                try {
                    task.run()
                } finally {
                    stillDecodeBusy.set(false)
                }
            }
        } catch (t: Throwable) {
            stillDecodeBusy.set(false)
            throw t
        }
    }

    @JvmStatic
    fun launchSeekPreview(task: Runnable) {
        scope.launch(seekPreviewDispatcher) {
            task.run()
        }
    }

    @JvmStatic
    fun submitScoreDiskIo(task: Runnable, onReject: Runnable?) {
        val current = scoreDiskPending.incrementAndGet()
        if (current > 8) {
            scoreDiskPending.decrementAndGet()
            onReject?.run()
            return
        }
        scope.launch(scoreDiskDispatcher) {
            try {
                task.run()
            } finally {
                scoreDiskPending.decrementAndGet()
            }
        }
    }

    @JvmStatic
    fun submitScoreFetch(key: String, task: Runnable, onDrop: KeyDropCallback?) {
        var droppedKey: String? = null
        var startNow: QueuedScoreTask? = null
        synchronized(scoreFetchLock) {
            if (scoreFetchActive < SCORE_FETCH_MAX_ACTIVE) {
                scoreFetchActive++
                startNow = QueuedScoreTask(key, task)
            } else {
                if (scoreFetchQueue.size >= SCORE_FETCH_MAX_PENDING) {
                    droppedKey = scoreFetchQueue.pollFirst()?.key
                }
                scoreFetchQueue.addLast(QueuedScoreTask(key, task))
            }
        }
        if (droppedKey != null) {
            onDrop?.onDrop(droppedKey!!)
        }
        if (startNow != null) {
            launchScoreFetchTask(startNow!!)
        }
    }

    private fun launchScoreFetchTask(initial: QueuedScoreTask) {
        scope.launch(scoreFetchDispatcher) {
            var current: QueuedScoreTask? = initial
            while (current != null) {
                try {
                    current.runnable.run()
                } catch (_: Throwable) {
                }
                current =
                    synchronized(scoreFetchLock) {
                        val next = scoreFetchQueue.pollFirst()
                        if (next == null) {
                            scoreFetchActive = maxOf(0, scoreFetchActive - 1)
                        }
                        next
                    }
            }
        }
    }

    @JvmStatic
    fun registerTrimCallback(callback: TrimCallback) {
        if (!trimCallbacks.contains(callback)) {
            trimCallbacks.add(callback)
        }
    }

    @JvmStatic
    fun dispatchTrim(level: Int) {
        for (cb in trimCallbacks) {
            try {
                cb.onTrim(level)
            } catch (_: Throwable) {
            }
        }
    }

    private fun submitBounded(
        dispatcher: CoroutineDispatcher,
        pendingCounter: AtomicInteger,
        maxPending: Int,
        task: Runnable,
    ): Future<*> {
        val current = pendingCounter.incrementAndGet()
        if (current > maxPending) {
            pendingCounter.decrementAndGet()
            throw RejectedExecutionException("Artwork queue saturated ($maxPending)")
        }
        val released = AtomicBoolean(false)
        val release = {
            if (released.compareAndSet(false, true)) {
                pendingCounter.decrementAndGet()
            }
        }
        val futureTask =
            object : FutureTask<Unit>(
                {
                    try {
                        task.run()
                    } finally {
                        release()
                    }
                },
                Unit,
            ) {
                @Volatile
                var job: Job? = null

                override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                    val cancelled = super.cancel(mayInterruptIfRunning)
                    if (cancelled) {
                        release()
                        job?.cancel()
                    }
                    return cancelled
                }
            }
        val job =
            scope.launch(dispatcher) {
                try {
                    if (!futureTask.isCancelled) {
                        futureTask.run()
                    }
                } finally {
                    release()
                }
            }
        futureTask.job = job
        return futureTask
    }

    private class DispatcherExecutorService(
        private val coroutineScope: CoroutineScope,
        private val dispatcher: CoroutineDispatcher,
    ) : AbstractExecutorService() {
        override fun shutdown() {}

        override fun shutdownNow(): List<Runnable> = Collections.emptyList()

        override fun isShutdown(): Boolean = false

        override fun isTerminated(): Boolean = false

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = false

        override fun execute(command: Runnable) {
            coroutineScope.launch(dispatcher) {
                command.run()
            }
        }
    }
}
