// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min

/**
 * Structured Kotlin Coroutines fan-out loader for merged IPTV live source catalogs.
 * Replaces ad-hoc per-load FixedThreadPools with Semaphore-bounded Dispatchers.IO coroutines
 * and cooperative budget timeouts.
 */
object KinoLiveChannelRace {

    fun interface SourceLoader<S, R> {
        @Throws(Exception::class)
        fun load(source: S): R?
    }

    class BatchResult<S, R>(
        val succeeded: List<LoadedItem<S, R>>,
        val firstFailure: Throwable?,
    )

    class LoadedItem<S, R>(
        val source: S,
        val result: R,
    )

    @JvmStatic
    fun <S, R> fetchAllBounded(
        sources: List<S>?,
        maxConcurrency: Int,
        budgetMs: Long,
        loader: SourceLoader<S, R>,
    ): BatchResult<S, R> {
        if (sources == null || sources.isEmpty()) {
            return BatchResult(emptyList(), null)
        }
        val permits = Semaphore(max(1, min(maxConcurrency, sources.size)))
        val safeBudgetMs = max(2_000L, min(budgetMs, 15_000L))
        val firstError = AtomicReference<Throwable?>(null)
        val results = arrayOfNulls<Any?>(sources.size)

        runBlocking(Dispatchers.IO) {
            withTimeoutOrNull(safeBudgetMs) {
                coroutineScope {
                    val jobs =
                        sources.mapIndexed { idx, src ->
                            async {
                                permits.withPermit {
                                    try {
                                        val loaded = loader.load(src)
                                        if (loaded != null) {
                                            results[idx] = loaded
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (err: Throwable) {
                                        firstError.compareAndSet(null, err)
                                    }
                                }
                            }
                        }
                    for (job in jobs) {
                        try {
                            job.await()
                        } catch (_: CancellationException) {
                        }
                    }
                }
            }
        }

        val collected = ArrayList<LoadedItem<S, R>>()
        for (i in sources.indices) {
            @Suppress("UNCHECKED_CAST")
            val item = results[i] as R?
            if (item != null) {
                collected.add(LoadedItem(sources[i], item))
            }
        }
        return BatchResult(collected, firstError.get())
    }
}
