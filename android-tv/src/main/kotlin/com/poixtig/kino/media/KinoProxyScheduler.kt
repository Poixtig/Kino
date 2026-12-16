// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.poixtig.kino.core.KinoImageBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

/**
 * Structured Kotlin Coroutines request scheduler and memory-aware backpressure controller
 * for LocalProxy. Replaces the dedicated local-proxy-req ThreadPoolExecutor with bounded
 * IO coroutines, adaptive socket buffer sizing, and instant cancellation on proxy shutdown.
 */
class KinoProxyScheduler {

    private val closed = AtomicBoolean(false)
    private val inFlightAndQueued = AtomicInteger(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val permits = Semaphore(MAX_CONCURRENT_REQUESTS)

    fun tryDispatch(action: Runnable?): Boolean {
        if (action == null || closed.get()) return false
        val limit =
            if (KinoImageBudget.isCriticalMemoryPressure()) {
                PRESSURE_TOTAL_LIMIT
            } else {
                NORMAL_TOTAL_LIMIT
            }
        val current = inFlightAndQueued.incrementAndGet()
        if (current > limit || closed.get()) {
            inFlightAndQueued.decrementAndGet()
            return false
        }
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
            } finally {
                inFlightAndQueued.decrementAndGet()
            }
        }
        return true
    }

    fun recommendedSendBufferBytes(): Int {
        return if (KinoImageBudget.isUnderMemoryPressure()) {
            PRESSURE_SEND_BUFFER_BYTES
        } else {
            NORMAL_SEND_BUFFER_BYTES
        }
    }

    fun activeCount(): Int = inFlightAndQueued.get()

    fun close() {
        if (closed.compareAndSet(false, true)) {
            scope.cancel()
        }
    }

    companion object {
        private const val MAX_CONCURRENT_REQUESTS = 20
        private const val NORMAL_TOTAL_LIMIT = 84
        private const val PRESSURE_TOTAL_LIMIT = 40
        private const val NORMAL_SEND_BUFFER_BYTES = 256 * 1024
        private const val PRESSURE_SEND_BUFFER_BYTES = 128 * 1024

        @JvmStatic
        fun computeAcceptRetryDelayMs(consecutiveErrors: Int): Long {
            val safe = if (consecutiveErrors < 1) 1 else consecutiveErrors
            return min(500L, 40L * safe.toLong())
        }
    }
}
