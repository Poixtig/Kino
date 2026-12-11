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
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayDeque
import kotlin.math.max
import kotlin.math.min

/**
 * Structured-concurrency 6-lane parallel HTTP 206 read-ahead engine.
 *
 * <p>Tuned for 32-bit Android TV devices with constrained Dalvik heap: caps total in-flight read-ahead
 * memory to 24 MB across up to 6 concurrent coroutine lanes, and cancels all pending fetches
 * immediately on seek/close so stale sockets never starve new playback.
 */
class NetdiskRangeReadAhead(
    start: Long,
    private val limit: Long,
    private val stride: Int,
    private val reader: SliceReader
) : AutoCloseable {

    fun interface SliceReader {
        @Throws(IOException::class)
        fun read(start: Long, count: Int): ByteArray?
    }

    companion object {
        const val MAX_LANES = 6
        const val MAX_INFLIGHT_BYTES = 24L * 1024L * 1024L

        @JvmStatic
        fun isSuitableSlice(total: Long, size: Long): Boolean =
            total >= 32L * 1024L * 1024L && size in (64L * 1024L)..(4L * 1024L * 1024L)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val maxPending: Int =
        if (stride > 0) min(MAX_LANES, max(2, (MAX_INFLIGHT_BYTES / stride).toInt()))
        else MAX_LANES

    private val pending = ArrayDeque<Deferred<ByteArray?>>()
    private var nextConsume: Long = start
    private var nextRequest: Long = start

    @Throws(IOException::class)
    fun take(offset: Long): ByteArray? {
        if (offset != nextConsume) return null
        fill()
        val first = pending.peekFirst() ?: return null
        return try {
            val bytes = runBlocking { first.await() }
            pending.removeFirst()
            if (bytes != null) {
                nextConsume += bytes.size
                fill()
            }
            bytes
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted during Kotlin range read")
        } catch (_: Throwable) {
            pending.removeFirst()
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

    override fun close() {
        scope.cancel()
        pending.clear()
    }
}
