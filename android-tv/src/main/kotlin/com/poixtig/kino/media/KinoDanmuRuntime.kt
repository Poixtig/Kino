// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Structured Kotlin Coroutines runtime for danmaku segment fetching, seek debouncing,
 * and memory-pressure cache trimming. Replaces per-instance workerPool and scheduler
 * thread pools in DanmuSegmentCache with bounded Dispatchers.IO coroutines.
 */
class KinoDanmuRuntime {

    class SeekHandle internal constructor(private val job: Job) {
        fun cancel() {
            job.cancel()
        }

        fun isDone(): Boolean = !job.isActive
    }

    private val closed = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(MAX_CONCURRENT_FETCHES)

    fun launchSegmentWork(action: Runnable?) {
        if (action == null || closed.get()) return
        scope.launch {
            try {
                permits.withPermit {
                    if (!closed.get()) {
                        action.run()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    fun scheduleSeekDebounce(delayMs: Long, action: Runnable): SeekHandle {
        val job =
            scope.launch {
                try {
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    if (!closed.get()) {
                        action.run()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
            }
        return SeekHandle(job)
    }

    fun close() {
        if (closed.compareAndSet(false, true)) {
            scope.cancel()
        }
    }

    companion object {
        private const val MAX_CONCURRENT_FETCHES = 2
        private val trimHooks = CopyOnWriteArrayList<WeakReference<Runnable>>()

        @JvmStatic
        fun registerTrimHook(hook: Runnable?) {
            if (hook == null) return
            pruneDeadHooks()
            trimHooks.add(WeakReference(hook))
        }

        @JvmStatic
        fun unregisterTrimHook(hook: Runnable?) {
            if (hook == null) return
            for (ref in trimHooks) {
                val target = ref.get()
                if (target == null || target === hook) {
                    trimHooks.remove(ref)
                }
            }
        }

        @JvmStatic
        fun trimAllCaches() {
            for (ref in trimHooks) {
                val hook = ref.get()
                if (hook == null) {
                    trimHooks.remove(ref)
                } else {
                    try {
                        hook.run()
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        private fun pruneDeadHooks() {
            for (ref in trimHooks) {
                if (ref.get() == null) {
                    trimHooks.remove(ref)
                }
            }
        }
    }
}
