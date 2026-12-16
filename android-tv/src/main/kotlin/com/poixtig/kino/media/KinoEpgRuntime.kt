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
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicReference

/**
 * Structured Kotlin Coroutines runtime for asynchronous IPTV EPG guide fetching
 * and memory-pressure cache eviction coordination.
 */
object KinoEpgRuntime {

    fun interface GuideCallback<G> {
        fun onLoaded(guide: G)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeFetchJob = AtomicReference<Job?>(null)
    private val clearCacheHook = AtomicReference<Runnable?>(null)

    @JvmStatic
    fun registerClearCacheHook(hook: Runnable?) {
        clearCacheHook.set(hook)
    }

    @JvmStatic
    fun <G> launchEpgLoad(work: Callable<G?>, onLoaded: GuideCallback<G>) {
        val job =
            scope.launch {
                try {
                    val guide = work.call() ?: return@launch
                    mainHandler.post {
                        try {
                            onLoaded.onLoaded(guide)
                        } catch (_: Throwable) {
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
            }
        val prev = activeFetchJob.getAndSet(job)
        prev?.cancel()
    }

    @JvmStatic
    fun cancelPending() {
        activeFetchJob.getAndSet(null)?.cancel()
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
