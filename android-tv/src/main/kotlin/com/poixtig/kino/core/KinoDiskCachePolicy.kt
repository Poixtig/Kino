// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Structured Kotlin Coroutines disk cache trim coordinator and eviction watermark policy
 * for MediaDiskCache. Replaces dedicated idle trim threads with coalesced IO coroutines.
 */
object KinoDiskCachePolicy {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val trimMutex = Mutex()
    private val scheduledFlags = ConcurrentHashMap<String, AtomicBoolean>()

    @JvmStatic
    fun scheduleTrim(cacheKey: String, action: Runnable?) {
        if (action == null) return
        val fresh = AtomicBoolean(false)
        val flag = scheduledFlags.putIfAbsent(cacheKey, fresh) ?: fresh
        if (!flag.compareAndSet(false, true)) return
        scope.launch {
            try {
                trimMutex.withLock {
                    action.run()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            } finally {
                flag.set(false)
            }
        }
    }

    @JvmStatic
    fun computeTrimTargetBytes(maxBytes: Long, underMemoryPressure: Boolean): Long {
        if (maxBytes <= 0L) return 0L
        val ratio = if (underMemoryPressure) 0.70 else 0.85
        return max(0L, (maxBytes.toDouble() * ratio).toLong())
    }

    @JvmStatic
    fun shouldEvict(currentBytes: Long, maxBytes: Long): Boolean {
        if (maxBytes <= 0L) return currentBytes > 0L
        return currentBytes > maxBytes
    }
}
