// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicReference

/**
 * Structured Kotlin Coroutines coordinator for global multi-source search aggregation:
 * - Coroutine-backed deadline & control scheduling (replaces dedicated timer thread in SearchCoordinator)
 * - Health-aware dispatch ordering (moves degraded sites behind healthy sites via KinoSiteHealthTracker)
 * - Structured title suggestion lookup with automatic stale-ticket cancellation
 * - Lightweight IO dispatch for search dictionary prewarm
 * - Search outcome telemetry feedback into KinoSiteHealthTracker
 */
object KinoSearchAggregator {

    class DeadlineHandle internal constructor(private val job: Job) {
        fun cancel() {
            job.cancel()
        }

        fun isDone(): Boolean {
            return !job.isActive
        }
    }

    fun interface KeyExtractor<T> {
        fun keyOf(item: T): String?
    }

    fun interface SuggestionCallback {
        fun onSuggestions(values: List<String>)
    }

    private val controlScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeSuggestionJob = AtomicReference<Job?>(null)

    @JvmStatic
    fun scheduleDeadline(delayMs: Long, action: Runnable): DeadlineHandle {
        val job =
            controlScope.launch {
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
        return DeadlineHandle(job)
    }

    @JvmStatic
    fun dispatchControl(action: Runnable) {
        controlScope.launch {
            try {
                action.run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun launchIo(action: Runnable) {
        ioScope.launch {
            try {
                action.run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun <T> prioritizeHealthyFirst(items: List<T>?, extractor: KeyExtractor<T>): List<T> {
        if (items == null || items.size <= 1) return items ?: emptyList()
        val fastHealthy = ArrayList<Pair<Long, T>>()
        val unknownHealthy = ArrayList<T>()
        val slowHealthy = ArrayList<Pair<Long, T>>()
        val degraded = ArrayList<T>()
        for (item in items) {
            val key = extractor.keyOf(item)
            if (KinoSiteHealthTracker.isDegraded(key)) {
                degraded.add(item)
            } else {
                val lat = KinoSiteHealthTracker.averageLatencyMs(key)
                when {
                    lat in 1L..2_499L -> fastHealthy.add(lat to item)
                    lat >= 2_500L -> slowHealthy.add(lat to item)
                    else -> unknownHealthy.add(item)
                }
            }
        }
        if (fastHealthy.isEmpty() && slowHealthy.isEmpty() && degraded.isEmpty()) return items
        fastHealthy.sortBy { it.first }
        slowHealthy.sortBy { it.first }
        val ordered = ArrayList<T>(items.size)
        for ((_, item) in fastHealthy) ordered.add(item)
        ordered.addAll(unknownHealthy)
        for ((_, item) in slowHealthy) ordered.add(item)
        ordered.addAll(degraded)
        return ordered
    }

    @JvmStatic
    fun recordSiteOutcome(siteKey: String?, elapsedMs: Long, succeeded: Boolean, reason: String?) {
        if (siteKey.isNullOrBlank()) return
        if (succeeded) {
            KinoSiteHealthTracker.recordSuccess(siteKey, elapsedMs)
        } else {
            KinoSiteHealthTracker.recordFailure(siteKey, reason)
        }
    }

    @JvmStatic
    fun launchSuggestion(
        work: Callable<List<String>>,
        onSuggestions: SuggestionCallback,
    ) {
        cancelSuggestions()
        val job =
            ioScope.launch {
                try {
                    val values = work.call() ?: emptyList()
                    mainHandler.post {
                        try {
                            onSuggestions.onSuggestions(values)
                        } catch (_: Throwable) {
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                }
            }
        val prev = activeSuggestionJob.getAndSet(job)
        prev?.cancel()
    }

    @JvmStatic
    fun cancelSuggestions() {
        val prev = activeSuggestionJob.getAndSet(null)
        prev?.cancel()
    }
}
