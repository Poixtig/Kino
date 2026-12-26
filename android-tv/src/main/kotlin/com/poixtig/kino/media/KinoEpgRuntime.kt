// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.ArrayList
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicReference

/**
 * Structured Kotlin Coroutines runtime for asynchronous IPTV EPG guide fetching
 * and memory-pressure cache eviction coordination.
 *
 * Coalesces concurrent requests for the same EPG URL key so opening the live channel drawer
 * while an XMLTV fetch is already in flight joins the active download instead of canceling
 * and restarting it from byte 0.
 */
object KinoEpgRuntime {

    fun interface GuideCallback<G> {
        fun onLoaded(guide: G)
    }

    private class InFlightRequest<G>(
        val key: String,
        val job: Job,
        val waiters: MutableList<GuideCallback<G>> = ArrayList(),
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeFetchJob = AtomicReference<Job?>(null)
    private val inFlightLock = Any()
    private var inFlight: InFlightRequest<Any>? = null
    private val clearCacheHook = AtomicReference<Runnable?>(null)

    @JvmStatic
    fun registerClearCacheHook(hook: Runnable?) {
        clearCacheHook.set(hook)
    }

    @JvmStatic
    fun <G> launchEpgLoad(work: Callable<G?>, onLoaded: GuideCallback<G>) {
        launchEpgLoadCoalesced("", work, onLoaded)
    }

    @Suppress("UNCHECKED_CAST")
    @JvmStatic
    fun <G> launchEpgLoadCoalesced(
        key: String,
        work: Callable<G?>,
        onLoaded: GuideCallback<G>,
    ) {
        val normKey = key.trim()
        var prevToCancel: Job? = null
        synchronized(inFlightLock) {
            val cur = inFlight
            if (normKey.isNotEmpty() && cur != null && cur.key == normKey && cur.job.isActive) {
                cur.waiters.add(onLoaded as GuideCallback<Any>)
                return
            }
            if (cur != null) {
                prevToCancel = cur.job
                inFlight = null
            }
            lateinit var holder: InFlightRequest<Any>
            val job =
                scope.launch {
                    try {
                        val guide = work.call()
                        val callbacks: List<GuideCallback<Any>> = synchronized(inFlightLock) {
                            if (inFlight === holder) {
                                inFlight = null
                            }
                            ArrayList(holder.waiters)
                        }
                        if (guide == null) return@launch
                        mainHandler.post {
                            for (cb in callbacks) {
                                try {
                                    cb.onLoaded(guide)
                                } catch (_: Throwable) {
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        synchronized(inFlightLock) {
                            if (inFlight === holder) {
                                inFlight = null
                            }
                        }
                        throw cancelled
                    } catch (_: Throwable) {
                        synchronized(inFlightLock) {
                            if (inFlight === holder) {
                                inFlight = null
                            }
                        }
                    }
                }
            holder = InFlightRequest(normKey, job)
            holder.waiters.add(onLoaded as GuideCallback<Any>)
            inFlight = holder
            val oldAtomic = activeFetchJob.getAndSet(job)
            if (prevToCancel == null && oldAtomic !== job) {
                prevToCancel = oldAtomic
            }
        }
        prevToCancel?.cancel()
    }

    @JvmStatic
    fun cancelPending() {
        val jobToCancel: Job?
        synchronized(inFlightLock) {
            jobToCancel = inFlight?.job ?: activeFetchJob.getAndSet(null)
            inFlight = null
        }
        activeFetchJob.set(null)
        jobToCancel?.cancel()
    }

    @JvmStatic
    fun clearCaches() {
        cancelPending()
        try {
            clearCacheHook.get()?.run()
        } catch (_: Throwable) {
        }
    }
}
