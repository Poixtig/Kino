// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Collections
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Structured Kotlin Coroutines storage runtime replacing scattered single-threaded
 * persistence ExecutorServices (ConfigStore, WatchHistory, CloudSync) with lightweight
 * Mutex-serialized coroutine lanes and debounced flush scheduling on Dispatchers.IO.
 */
object KinoStorageRuntime {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeLane = ThreadLocal<String>()
    private val debouncedJobs = ConcurrentHashMap<String, Job>()

    @JvmStatic
    fun createSerialExecutor(laneName: String): ExecutorService {
        return CoroutineSerialExecutor(laneName)
    }

    @JvmStatic
    fun isOnLane(laneName: String?): Boolean {
        if (laneName.isNullOrBlank()) return false
        return laneName == activeLane.get()
    }

    @JvmStatic
    fun scheduleDebounced(key: String, delayMs: Long, action: Runnable?): Job? {
        if (action == null) return null
        val job =
            scope.launch {
                try {
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    action.run()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
            }
        val prev = debouncedJobs.put(key, job)
        prev?.cancel()
        return job
    }

    @JvmStatic
    fun cancelDebounced(key: String) {
        debouncedJobs.remove(key)?.cancel()
    }

    private class CoroutineSerialExecutor(private val laneName: String) : AbstractExecutorService() {
        private val mutex = Mutex()
        private val shutdownFlag = AtomicBoolean(false)

        override fun execute(command: Runnable) {
            if (shutdownFlag.get()) {
                throw RejectedExecutionException("KinoStorageRuntime lane '$laneName' is shut down")
            }
            scope.launch {
                mutex.withLock {
                    val prev = activeLane.get()
                    activeLane.set(laneName)
                    try {
                        command.run()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                    } finally {
                        if (prev == null) {
                            activeLane.remove()
                        } else {
                            activeLane.set(prev)
                        }
                    }
                }
            }
        }

        override fun shutdown() {
            shutdownFlag.set(true)
        }

        override fun shutdownNow(): List<Runnable> {
            shutdownFlag.set(true)
            return Collections.emptyList()
        }

        override fun isShutdown(): Boolean = shutdownFlag.get()

        override fun isTerminated(): Boolean = shutdownFlag.get()

        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = shutdownFlag.get()
    }
}
