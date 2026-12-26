// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.Process
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionHandler
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared bounded background pools and canonical executor factories for Android TV.
 *
 * Replaces ad-hoc `ThreadPoolExecutor` / `Executors.new*` instantiations across
 * feature and engine modules so daemon flags, thread naming, core-thread timeout,
 * and background priorities are enforced uniformly in one place.
 */
object KinoExecutors {
    private val ioPool: ThreadPoolExecutor =
        createBoundedPool("kino-io", maxThreads = 6, keepAliveSeconds = 30L, backgroundPriority = true)

    private val netdiskPool: ThreadPoolExecutor =
        createBoundedPool("kino-netdisk", maxThreads = 4, keepAliveSeconds = 30L, backgroundPriority = true)

    private val cleanupPool: ThreadPoolExecutor =
        createBoundedPool("kino-cleanup", maxThreads = 2, keepAliveSeconds = 30L, backgroundPriority = true)

    private val sharedRacePool: ThreadPoolExecutor =
        createBoundedPool("kino-race", maxThreads = 6, keepAliveSeconds = 20L, backgroundPriority = true)

    @JvmStatic
    fun executeIo(task: Runnable) {
        ioPool.execute(task)
    }

    @JvmStatic
    fun executeNetdisk(task: Runnable) {
        netdiskPool.execute(task)
    }

    @JvmStatic
    fun executeCleanup(task: Runnable) {
        cleanupPool.execute(task)
    }

    @JvmStatic
    fun racePool(): ExecutorService = sharedRacePool

    @JvmStatic
    fun newBoundedPool(
        namePrefix: String,
        maxThreads: Int,
        keepAliveSeconds: Long,
    ): ExecutorService =
        createBoundedPool(
            namePrefix = namePrefix,
            maxThreads = maxThreads.coerceAtLeast(1),
            keepAliveSeconds = keepAliveSeconds.coerceAtLeast(5L),
            backgroundPriority = false,
        )

    @JvmStatic
    fun newBackgroundBoundedPool(
        namePrefix: String,
        maxThreads: Int,
        keepAliveSeconds: Long,
    ): ThreadPoolExecutor =
        createBoundedPool(
            namePrefix = namePrefix,
            maxThreads = maxThreads.coerceAtLeast(1),
            keepAliveSeconds = keepAliveSeconds.coerceAtLeast(5L),
            backgroundPriority = true,
        )

    @JvmStatic
    @JvmOverloads
    fun newThreadPool(
        namePrefix: String,
        coreThreads: Int,
        maxThreads: Int = coreThreads,
        keepAliveSeconds: Long = 30L,
        queue: BlockingQueue<Runnable> = LinkedBlockingQueue(),
        backgroundPriority: Boolean = false,
        numbered: Boolean = true,
        allowCoreTimeout: Boolean = true,
        rejectionHandler: RejectedExecutionHandler? = null,
        swallowRuntimeExceptions: Boolean = false,
        ignoreUncaughtExceptions: Boolean = false,
        threadSeq: AtomicInteger? = null,
        onThreadCreated: ((Thread) -> Unit)? = null,
    ): ThreadPoolExecutor {
        val core = coreThreads.coerceAtLeast(0)
        val max = maxThreads.coerceAtLeast(core.coerceAtLeast(1))
        val factory = createThreadFactory(
            namePrefix = namePrefix,
            backgroundPriority = backgroundPriority,
            numbered = numbered,
            swallowRuntimeExceptions = swallowRuntimeExceptions,
            ignoreUncaughtExceptions = ignoreUncaughtExceptions,
            threadSeq = threadSeq,
            onThreadCreated = onThreadCreated,
        )
        val pool = if (rejectionHandler != null) {
            ThreadPoolExecutor(core, max, keepAliveSeconds.coerceAtLeast(1L), TimeUnit.SECONDS, queue, factory, rejectionHandler)
        } else {
            ThreadPoolExecutor(core, max, keepAliveSeconds.coerceAtLeast(1L), TimeUnit.SECONDS, queue, factory)
        }
        if (allowCoreTimeout && core > 0) {
            pool.allowCoreThreadTimeOut(true)
        }
        return pool
    }

    @JvmStatic
    @JvmOverloads
    fun newSingleThreadPool(
        name: String,
        backgroundPriority: Boolean = false,
        onThreadCreated: ((Thread) -> Unit)? = null,
    ): ExecutorService =
        Executors.newSingleThreadExecutor(
            createThreadFactory(
                namePrefix = name,
                backgroundPriority = backgroundPriority,
                numbered = false,
                swallowRuntimeExceptions = false,
                ignoreUncaughtExceptions = false,
                threadSeq = null,
                onThreadCreated = onThreadCreated,
            )
        )

    @JvmStatic
    @JvmOverloads
    fun newScheduledPool(
        namePrefix: String,
        coreThreads: Int = 1,
        removeOnCancel: Boolean = true,
        numbered: Boolean = false,
    ): ScheduledThreadPoolExecutor =
        ScheduledThreadPoolExecutor(
            coreThreads.coerceAtLeast(1),
            createThreadFactory(
                namePrefix = namePrefix,
                backgroundPriority = false,
                numbered = numbered,
                swallowRuntimeExceptions = false,
                ignoreUncaughtExceptions = false,
                threadSeq = null,
                onThreadCreated = null,
            ),
        ).apply {
            removeOnCancelPolicy = removeOnCancel
        }

    @JvmStatic
    @JvmOverloads
    fun newOkHttpPool(
        namePrefix: String,
        maxThreads: Int = Int.MAX_VALUE,
        keepAliveSeconds: Long = 60L,
        threadFactory: ThreadFactory? = null,
    ): ThreadPoolExecutor {
        val factory = threadFactory ?: createThreadFactory(
            namePrefix = namePrefix,
            backgroundPriority = false,
            numbered = true,
            swallowRuntimeExceptions = false,
            ignoreUncaughtExceptions = false,
            threadSeq = null,
            onThreadCreated = null,
        )
        return ThreadPoolExecutor(
            0,
            maxThreads.coerceAtLeast(1),
            keepAliveSeconds.coerceAtLeast(5L),
            TimeUnit.SECONDS,
            SynchronousQueue(),
            factory,
        )
    }

    private fun createBoundedPool(
        namePrefix: String,
        maxThreads: Int,
        keepAliveSeconds: Long,
        backgroundPriority: Boolean,
    ): ThreadPoolExecutor =
        newThreadPool(
            namePrefix = namePrefix,
            coreThreads = maxThreads,
            maxThreads = maxThreads,
            keepAliveSeconds = keepAliveSeconds,
            backgroundPriority = backgroundPriority,
            numbered = true,
            allowCoreTimeout = true,
        )

    private fun createThreadFactory(
        namePrefix: String,
        backgroundPriority: Boolean,
        numbered: Boolean,
        swallowRuntimeExceptions: Boolean,
        ignoreUncaughtExceptions: Boolean,
        threadSeq: AtomicInteger?,
        onThreadCreated: ((Thread) -> Unit)?,
    ): ThreadFactory {
        val nextId = threadSeq ?: AtomicInteger(1)
        return ThreadFactory { runnable ->
            val target = if (backgroundPriority || swallowRuntimeExceptions) {
                Runnable {
                    if (backgroundPriority) {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                        } catch (_: Throwable) {
                        }
                    }
                    if (swallowRuntimeExceptions) {
                        try {
                            runnable.run()
                        } catch (_: RuntimeException) {
                        }
                    } else {
                        runnable.run()
                    }
                }
            } else {
                runnable
            }
            val threadName = if (numbered) "$namePrefix-${nextId.getAndIncrement()}" else namePrefix
            Thread(target, threadName).apply {
                isDaemon = true
                if (ignoreUncaughtExceptions) {
                    setUncaughtExceptionHandler { _, _ -> }
                }
                onThreadCreated?.invoke(this)
            }
        }
    }
}
