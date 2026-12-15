// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayDeque
import kotlin.math.max
import kotlin.math.min

/**
 * Structured-concurrency parallel HTTP 206 read-ahead engine tuned for 32-bit Android TV (192 MB
 * Dalvik heap) and Quark/Baidu/UC CDN rate-limit protection:
 * - Caps concurrency to 3-4 lanes and 12 MiB in-flight memory to prevent CDN throttling & GC spikes.
 * - Enforces an 8s per-slice timeout so a stalled CDN lane never deadlocks ExoPlayer for 30s.
 */
class NetdiskRangeReadAhead @JvmOverloads constructor(
    start: Long,
    private val limit: Long,
    private val stride: Int,
    private val reader: SliceReader,
    maxLanes: Int = MAX_LANES,
) : AutoCloseable {

    fun interface SliceReader {
        @Throws(IOException::class)
        fun read(start: Long, count: Int): ByteArray?
    }

    companion object {
        const val MAX_LANES = 4
        const val MAX_INFLIGHT_BYTES = 12L * 1024L * 1024L
        const val SLICE_TIMEOUT_MS = 8_000L

        @JvmStatic
        fun isSuitableSlice(total: Long, size: Long): Boolean =
            total >= 32L * 1024L * 1024L && size in (64L * 1024L)..(4L * 1024L * 1024L)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val effectiveLanes = max(2, min(MAX_LANES, maxLanes))
    private val maxPending: Int =
        if (stride > 0) min(effectiveLanes, max(2, (MAX_INFLIGHT_BYTES / stride).toInt()))
        else effectiveLanes

    private val pending = ArrayDeque<Deferred<ByteArray?>>()
    private var nextConsume: Long = start
    private var nextRequest: Long = start

    @Throws(IOException::class)
    fun take(offset: Long): ByteArray? {
        if (offset != nextConsume) return null
        fill()
        val first = pending.peekFirst() ?: return null
        return try {
            val bytes = runBlocking { withTimeoutOrNull(SLICE_TIMEOUT_MS) { first.await() } }
            pending.removeFirst()
            if (bytes != null) {
                nextConsume += bytes.size
                fill()
            } else {
                first.cancel()
            }
            bytes
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted during Kotlin range read")
        } catch (_: Throwable) {
            pending.removeFirst()
            first.cancel()
            null
        }
    }

    private fun fill() {
        while (pending.size < maxPending && nextRequest < limit) {
            val startPos = nextRequest
            val count = min(stride.toLong(), limit - startPos).toInt()
            val job = scope.async {
                try {
                    reader.read(startPos, count)
                } catch (_: Throwable) {
                    null
                }
            }
            pending.addLast(job)
            nextRequest += count
        }
    }

    /**
     * Immediately cancels all in-flight read-ahead slices (e.g. on audio track switch or large seek)
     * so stale ranges stop consuming CDN bandwidth.
     */
    @Synchronized
    fun abortInFlight() {
        while (pending.isNotEmpty()) {
            val job = pending.removeFirst()
            runCatching { job.cancel() }
        }
        nextRequest = nextConsume
    }

    @Synchronized
    fun reposition(newOffset: Long) {
        abortInFlight()
        nextConsume = newOffset
        nextRequest = newOffset
    }

    override fun close() {
        abortInFlight()
        scope.cancel()
    }
}
