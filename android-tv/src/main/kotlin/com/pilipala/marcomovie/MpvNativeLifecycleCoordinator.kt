// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Pure-JVM lifecycle coordinator serializing libmpv native singleton creation and async
 * destruction without ever blocking the Android main thread.
 */
@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
internal open class MpvNativeLifecycleCoordinator(private val nativeLock: Any) {
    private val stateLock = Object()
    private var active = false
    private var destroying = false
    private var generation = 0L

    @Throws(MpvPlayer.MpvBusyTimeoutException::class, InterruptedException::class)
    fun acquireCreateLease(waitBudgetMs: Long, cancelled: MpvPlayer.CancelCheck?): Long {
        val budgetNs = TimeUnit.MILLISECONDS.toNanos(maxOf(1L, waitBudgetMs))
        val deadlineNs = System.nanoTime() + budgetNs
        synchronized(stateLock) {
            while (active || destroying) {
                if (cancelled != null && cancelled.isCancelled) {
                    throw InterruptedException("MPV creation cancelled")
                }
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) {
                    throw MpvPlayer.MpvBusyTimeoutException("旧 MPV 实例释放超时，回退兼容内核")
                }
                val sleepMs = minOf(50L, maxOf(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)))
                stateLock.wait(sleepMs)
            }
            if (cancelled != null && cancelled.isCancelled) {
                throw InterruptedException("MPV creation cancelled")
            }
            active = true
            generation++
            return generation
        }
    }

    @Throws(MpvPlayer.MpvBusyTimeoutException::class)
    fun tryAcquireCreateLeaseImmediate(): Long {
        synchronized(stateLock) {
            if (active || destroying) {
                throw MpvPlayer.MpvBusyTimeoutException("旧 MPV 实例正在释放，避免阻塞主线程")
            }
            active = true
            generation++
            return generation
        }
    }

    fun abortCreateLease(gen: Long) {
        synchronized(stateLock) {
            if (active && generation == gen) {
                active = false
                stateLock.notifyAll()
            }
        }
    }

    fun enqueueCommand(gen: Long, worker: Executor, command: Runnable) {
        worker.execute {
            synchronized(nativeLock) {
                synchronized(stateLock) {
                    if (!active || generation != gen) return@execute
                }
                command.run()
            }
        }
    }

    fun scheduleDestroy(gen: Long, pool: ExecutorService, nativeDestroy: Runnable): Future<*>? {
        synchronized(stateLock) {
            if (!active || generation != gen) return null
            active = false
            destroying = true
        }
        return pool.submit {
            try {
                synchronized(nativeLock) {
                    nativeDestroy.run()
                }
            } catch (err: RuntimeException) {
                AppLog.w("MpvPlayer", "nativeDestroy failed", err)
            } finally {
                synchronized(stateLock) {
                    destroying = false
                    stateLock.notifyAll()
                }
            }
        }
    }

    fun awaitIdle(timeoutMs: Long) {
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxOf(10L, timeoutMs))
        synchronized(stateLock) {
            while (destroying) {
                val remainingNs = deadlineNs - System.nanoTime()
                if (remainingNs <= 0L) return
                val sleepMs = minOf(50L, maxOf(1L, TimeUnit.NANOSECONDS.toMillis(remainingNs)))
                try {
                    stateLock.wait(sleepMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }

    fun isActive(): Boolean = synchronized(stateLock) { active }

    fun isDestroying(): Boolean = synchronized(stateLock) { destroying }

    fun isBusy(): Boolean = synchronized(stateLock) { active || destroying }
}
