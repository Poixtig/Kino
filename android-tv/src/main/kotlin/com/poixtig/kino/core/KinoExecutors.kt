// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared bounded background pools for Android TV.
 *
 * Replaces unbounded cached pools and ad-hoc one-shot threads so bursty spider
 * searches, probes, and teardown tasks cannot spike thread count or native
 * stack memory. Core threads time out when idle to reclaim stacks.
 */
object KinoExecutors {
    private val ioPool: ThreadPoolExecutor =
        createBoundedPool("kino-io", maxThreads = 6, keepAliveSeconds = 30L, backgroundPriority = true)

    private val netdiskPool: ThreadPoolExecutor =
        createBoundedPool("kino-netdisk", maxThreads = 4, keepAliveSeconds = 30L, backgroundPriority = true)

    private val cleanupPool: ThreadPoolExecutor =
        createBoundedPool("kino-cleanup", maxThreads = 2, keepAliveSeconds = 30L, backgroundPriority = true)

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
    fun newBoundedPool(
        namePrefix: String,
        maxThreads: Int,
        keepAliveSeconds: Long
    ): ExecutorService =
        createBoundedPool(
            namePrefix = namePrefix,
            maxThreads = maxThreads.coerceAtLeast(1),
            keepAliveSeconds = keepAliveSeconds.coerceAtLeast(5L),
            backgroundPriority = false
        )

    private fun createBoundedPool(
        namePrefix: String,
        maxThreads: Int,
        keepAliveSeconds: Long,
        backgroundPriority: Boolean
    ): ThreadPoolExecutor {
        val nextId = AtomicInteger(1)
        val factory = ThreadFactory { runnable ->
            val target = if (backgroundPriority) {
                Runnable {
                    try {
                        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    } catch (_: Throwable) {
                    }
                    runnable.run()
                }
            } else {
                runnable
            }
            Thread(target, "$namePrefix-${nextId.getAndIncrement()}").apply {
                isDaemon = true
            }
        }
        return ThreadPoolExecutor(
            maxThreads,
            maxThreads,
            keepAliveSeconds,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            factory
        ).apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
