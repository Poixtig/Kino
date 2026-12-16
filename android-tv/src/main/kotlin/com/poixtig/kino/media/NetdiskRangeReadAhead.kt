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
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * Structured-concurrency parallel HTTP 206 read-ahead engine with 6-tier file-size adaptive
 * concurrency (4..14 lanes, 8..44 MiB window) and automatic 429/503 soft rate-limit backoff.
 */
class NetdiskRangeReadAhead @JvmOverloads constructor(
    start: Long,
    private val limit: Long,
    private val stride: Int,
    private val reader: SliceReader,
    maxLanes: Int = resolveTier(limit).lanes,
    maxInFlightBytes: Long = resolveTier(limit).maxInFlightBytes,
) : AutoCloseable {

    fun interface SliceReader {
        @Throws(IOException::class)
        fun read(start: Long, count: Int): ByteArray?
    }

    fun interface LogSink {
        fun info(tag: String, message: String)
    }

    data class LaneTier(
        val name: String,
        val lanes: Int,
        val maxInFlightBytes: Long,
    )

    companion object {
        const val MAX_LANES = 14
        const val MIN_BACKOFF_LANES = 4
        const val MAX_INFLIGHT_BYTES = 44L * 1024L * 1024L
        const val SLICE_TIMEOUT_MS = 8_000L

        private const val MIB = 1024L * 1024L
        private const val GIB = 1024L * MIB

        @Volatile
        private var logSink: LogSink? = null

        @JvmStatic
        fun setLogSink(sink: LogSink?) {
            logSink = sink
        }

        private fun logInfo(tag: String, msg: String) {
            try {
                logSink?.info(tag, msg)
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        fun currentMaxHeapMb(): Int {
            return try {
                val mb = (Runtime.getRuntime().maxMemory() / MIB).toInt()
                if (mb > 0) mb else 256
            } catch (_: Throwable) {
                256
            }
        }

        /**
         * 6-tier file-size adaptive concurrency allocator:
         * - < 1 GiB / unknown : LITE  (4 lanes,  8 MiB)
         * - 1..5 GiB          : STD   (6 lanes, 12 MiB)
         * - 5..20 GiB         : HIGH  (8 lanes, 20 MiB)
         * - 20..45 GiB        : REMUX (10 lanes, 28 MiB)
         * - 45..70 GiB        : BD66  (12 lanes, 36 MiB)
         * - >= 70 GiB         : BD100 (14 lanes, 44 MiB)
         * Automatically halves caps on low-heap (<=192 MiB) devices to prevent OOM.
         */
        @JvmStatic
        @JvmOverloads
        fun resolveTier(totalBytes: Long, maxHeapMb: Int = currentMaxHeapMb()): LaneTier {
            val raw = when {
                totalBytes >= 70L * GIB -> LaneTier("BD100", 14, 44L * MIB)
                totalBytes >= 45L * GIB -> LaneTier("BD66", 12, 36L * MIB)
                totalBytes >= 20L * GIB -> LaneTier("REMUX", 10, 28L * MIB)
                totalBytes >= 5L * GIB -> LaneTier("HIGH", 8, 20L * MIB)
                totalBytes >= 1L * GIB -> LaneTier("STD", 6, 12L * MIB)
                else -> LaneTier("LITE", 4, 8L * MIB)
            }
            if (maxHeapMb in 1..192) {
                val safeLanes = max(2, min(6, raw.lanes / 2))
                val safeWindow = max(4L * MIB, min(16L * MIB, raw.maxInFlightBytes / 2L))
                return LaneTier(raw.name + "_LOWMEM", safeLanes, safeWindow)
            }
            return raw
        }

        @JvmStatic
        fun formatBytesGiB(bytes: Long): String {
            if (bytes <= 0L) return "unknown"
            return if (bytes >= GIB) {
                String.format(Locale.US, "%.2fGB", bytes.toDouble() / GIB.toDouble())
            } else {
                String.format(Locale.US, "%.1fMB", bytes.toDouble() / MIB.toDouble())
            }
        }

        @JvmStatic
        fun isSuitableSlice(total: Long, size: Long): Boolean =
            total >= 32L * 1024L * 1024L && size in (64L * 1024L)..(4L * 1024L * 1024L)

        @JvmStatic
        fun isRateLimitThrowable(t: Throwable?): Boolean {
            var cur = t
            while (cur != null) {
                val msg = cur.message ?: ""
                if (msg.contains("429") || msg.contains("503") || msg.contains("Too Many Requests")) {
                    return true
                }
                cur = cur.cause
            }
            return false
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val effectiveLanes = AtomicInteger(max(2, min(MAX_LANES, maxLanes)))
    private val boundedInFlightBytes: Long = max(4L * MIB, min(MAX_INFLIGHT_BYTES, maxInFlightBytes))
    private val pending = ArrayDeque<Deferred<ByteArray?>>()
    private var nextConsume: Long = start
    private var nextRequest: Long = start

    private fun currentMaxPending(): Int {
        val lanes = effectiveLanes.get()
        return if (stride > 0) {
            min(lanes, max(2, (boundedInFlightBytes / stride.toLong()).toInt()))
        } else {
            lanes
        }
    }

    fun onRateLimited(reason: String) {
        val before = effectiveLanes.get()
        val after = max(MIN_BACKOFF_LANES, before - 2)
        if (after < before && effectiveLanes.compareAndSet(before, after)) {
            logInfo(
                "RateTier",
                "Rate-limit backoff ($reason): lanes $before -> $after (total=${formatBytesGiB(limit)})"
            )
        }
    }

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
        val maxPending = currentMaxPending()
        while (pending.size < maxPending && nextRequest < limit) {
            val startPos = nextRequest
            val count = min(stride.toLong(), limit - startPos).toInt()
            val job = scope.async {
                try {
                    reader.read(startPos, count)
                } catch (t: Throwable) {
                    if (isRateLimitThrowable(t)) {
                        onRateLimited(t.message ?: "HTTP 429/503")
                    }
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
