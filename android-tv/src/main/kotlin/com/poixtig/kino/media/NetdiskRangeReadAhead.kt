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

        const val DEFAULT_UNKNOWN_PROXY_THREADS: Int = 6
        const val QUARK_RATE_LIMIT_THREADS: Int = 4

        /**
         * Gentle anti-risk cap when a Quark CDN URL carries `-500-` in its token.
         * Avoids choking 60-90 GiB 4K Blu-ray/Remux streams down to 2 threads while still
         * staying well below 16-thread bursts that can trigger Quark 429 throttling.
         */
        @JvmStatic
        fun resolveQuarkSoftCap(totalBytes: Long): Int = when {
            totalBytes >= 30L * GIB -> 8
            totalBytes >= 15L * GIB -> 6
            else -> QUARK_RATE_LIMIT_THREADS
        }
        private const val SIZE_CACHE_TTL_MS: Long = 5L * 60L * 1000L
        private const val SIZE_CACHE_MAX_ENTRIES: Int = 64
        private val THREAD_PARAM_REGEX = Regex("([?&]thread=)(\\d+)")
        private val QUARK_RATE_LIMIT_TOKEN_REGEX = Regex("(?:-500-0-0-0-|token=[^&]*-500-)")
        private val proxySizeCache = object : LinkedHashMap<String, Pair<Long, Long>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, Long>>?): Boolean {
                return size > SIZE_CACHE_MAX_ENTRIES
            }
        }

        @JvmStatic
        fun isQuarkRateLimitedUrl(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            return QUARK_RATE_LIMIT_TOKEN_REGEX.containsMatchIn(rawUrl)
        }

        private val QUARK_HIGH_SPEED_TOKEN_REGEX = Regex("token=[^&]*-(?:30720|51200|102400)-")

        @JvmStatic
        fun isQuarkHighSpeedToken(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            return !isQuarkRateLimitedUrl(rawUrl) && QUARK_HIGH_SPEED_TOKEN_REGEX.containsMatchIn(rawUrl)
        }

        /**
         * Unwraps a local spider `/kaiser?url=...&key=quark` proxy URL into its real upstream
         * `*.drive.quark.cn` direct URL so VOD playback can route through Kino's own `kcache`
         * sliding-window prefetcher instead of the spider's 512 KB chunk forwarder.
         */
        @JvmStatic
        fun unwrapQuarkKaiserUrl(rawUrl: String?): String? {
            if (rawUrl.isNullOrBlank() || !isLocalThreadProxyUrl(rawUrl)) return null
            return try {
                val u = android.net.Uri.parse(rawUrl.trim())
                val path = u.path?.lowercase(Locale.ROOT).orEmpty()
                if (!path.contains("kaiser")) return null
                val inner = u.getQueryParameter("url")?.trim().orEmpty()
                if (inner.isEmpty()) return null
                val innerUri = android.net.Uri.parse(inner)
                val scheme = innerUri.scheme?.lowercase(Locale.ROOT).orEmpty()
                if (scheme != "http" && scheme != "https") return null
                val host = innerUri.host?.lowercase(Locale.ROOT).orEmpty()
                val key = u.getQueryParameter("key")?.lowercase(Locale.ROOT).orEmpty()
                val type = u.getQueryParameter("type")?.lowercase(Locale.ROOT).orEmpty()
                val isQuarkHost = host == "drive.quark.cn" || host.endsWith(".drive.quark.cn")
                if (!isQuarkHost && key != "quark" && type != "quark") return null
                if (!isQuarkHost) return null
                inner
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * Fast 2-byte Range probe against an unwrapped Quark direct URL.
         * Returns true only on HTTP 200/206; returns false on 401/403/timeout so caller
         * can silently keep the original `/kaiser` proxy URL without breaking playback.
         */
        @JvmStatic
        fun probeDirectQuarkUrl(directUrl: String?, headers: Map<String, String>?): Boolean {
            if (directUrl.isNullOrBlank()) return false
            var conn: java.net.HttpURLConnection? = null
            return try {
                conn = java.net.URL(directUrl).openConnection() as java.net.HttpURLConnection
                conn.requestMethod = "GET"
                conn.connectTimeout = 2500
                conn.readTimeout = 3500
                conn.instanceFollowRedirects = true
                var hasUa = false
                if (headers != null) {
                    for ((k, v) in headers) {
                        if (k.equals("range", ignoreCase = true) || k.equals("host", ignoreCase = true)) continue
                        if (k.equals("user-agent", ignoreCase = true) && v.isNotBlank()) hasUa = true
                        conn.setRequestProperty(k, v)
                    }
                }
                if (!hasUa) {
                    conn.setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"
                    )
                }
                conn.setRequestProperty("Range", "bytes=0-1")
                val code = conn.responseCode
                try { conn.inputStream?.close() } catch (_: Throwable) {}
                code == 206 || code == 200
            } catch (_: Throwable) {
                false
            } finally {
                try { conn?.disconnect() } catch (_: Throwable) {}
            }
        }

        /**
         * 8-tier file-size adaptive concurrency allocator (fast startup + BD-100 ready, with
         * Quark -500/429/503 dynamic backoff preserving stability under rate-limited links):
         * - < 1 GiB / unknown : T1_MINI      (4 lanes,  8 MiB)
         * - 1..5 GiB          : T2_STD       (6 lanes, 12 MiB)
         * - 5..15 GiB         : T3_HIGH      (8 lanes, 16 MiB)
         * - 15..30 GiB        : T4_REMUX_S   (10 lanes, 24 MiB)
         * - 30..50 GiB        : T5_REMUX_L   (12 lanes, 32 MiB)
         * - 50..70 GiB        : T6_BD66      (14 lanes, 36 MiB)
         * - 70..90 GiB        : T7_BD100     (14 lanes, 40 MiB)
         * - >= 90 GiB         : T8_BD100_MAX (14 lanes, 44 MiB)
         * Automatically halves caps on low-heap (<=192 MiB) devices to prevent OOM.
         */
        @JvmStatic
        @JvmOverloads
        fun resolveTier(totalBytes: Long, maxHeapMb: Int = currentMaxHeapMb()): LaneTier {
            val raw = when {
                totalBytes >= 90L * GIB -> LaneTier("T8_BD100_MAX", 14, 44L * MIB)
                totalBytes >= 70L * GIB -> LaneTier("T7_BD100", 14, 40L * MIB)
                totalBytes >= 50L * GIB -> LaneTier("T6_BD66", 14, 36L * MIB)
                totalBytes >= 30L * GIB -> LaneTier("T5_REMUX_L", 12, 32L * MIB)
                totalBytes >= 15L * GIB -> LaneTier("T4_REMUX_S", 10, 24L * MIB)
                totalBytes >= 5L * GIB -> LaneTier("T3_HIGH", 8, 16L * MIB)
                totalBytes >= 1L * GIB -> LaneTier("T2_STD", 6, 12L * MIB)
                else -> LaneTier("T1_MINI", 4, 8L * MIB)
            }
            if (maxHeapMb in 1..192) {
                val safeLanes = max(2, min(6, raw.lanes / 2))
                val safeWindow = max(4L * MIB, min(16L * MIB, raw.maxInFlightBytes / 2L))
                return LaneTier(raw.name + "_LOWMEM", safeLanes, safeWindow)
            }
            return raw
        }

        @JvmStatic
        fun isLocalThreadProxyUrl(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            return try {
                val u = android.net.Uri.parse(rawUrl.trim())
                val host = u.host?.lowercase(Locale.ROOT).orEmpty()
                val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
                if (!loopback) return false
                val path = u.path?.lowercase(Locale.ROOT).orEmpty()
                path.contains("kaiser") || !u.getQueryParameter("thread").isNullOrBlank()
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun rewriteLocalProxyThreadParam(rawUrl: String, totalBytes: Long): String {
            if (!isLocalThreadProxyUrl(rawUrl)) return rawUrl
            val target = if (totalBytes > 0L) resolveTier(totalBytes).lanes else DEFAULT_UNKNOWN_PROXY_THREADS
            val match = THREAD_PARAM_REGEX.find(rawUrl) ?: return rawUrl
            val existing = match.groupValues[2].toIntOrNull() ?: 0
            if (existing in 1..target) return rawUrl
            return rawUrl.replaceRange(match.range, "${match.groupValues[1]}$target")
        }

        private fun rewriteThreadParamForce(rawUrl: String, target: Int): String {
            val match = THREAD_PARAM_REGEX.find(rawUrl) ?: return rawUrl
            return rawUrl.replaceRange(match.range, "${match.groupValues[1]}$target")
        }

        @JvmStatic
        fun resolveAdaptiveProxyUrl(rawUrl: String?, headers: Map<String, String>?): String {
            if (rawUrl.isNullOrBlank() || !isLocalThreadProxyUrl(rawUrl)) return rawUrl ?: ""
            val probeUrl = rewriteThreadParamForce(rawUrl, 1)
            val now = System.currentTimeMillis()
            var totalBytes = -1L
            var rateLimited = isQuarkRateLimitedUrl(rawUrl)
            synchronized(proxySizeCache) {
                val cached = proxySizeCache[probeUrl]
                if (cached != null && now - cached.second <= SIZE_CACHE_TTL_MS) {
                    totalBytes = cached.first
                }
            }
            if (totalBytes <= 0L) {
                try {
                    val conn = java.net.URL(probeUrl).openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 2500
                    conn.readTimeout = 3500
                    conn.instanceFollowRedirects = true
                    if (headers != null) {
                        for ((k, v) in headers) {
                            if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                                conn.setRequestProperty(k, v)
                            }
                        }
                    }
                    conn.setRequestProperty("Range", "bytes=0-0")
                    val code = conn.responseCode
                    val finalUrl = conn.url?.toString()
                    if (!rateLimited && isQuarkRateLimitedUrl(finalUrl)) {
                        rateLimited = true
                    }
                    val cr = conn.getHeaderField("Content-Range")
                    if (!cr.isNullOrBlank()) {
                        val slash = cr.lastIndexOf('/')
                        if (slash > 0 && slash + 1 < cr.length) {
                            val parsed = cr.substring(slash + 1).trim().toLongOrNull()
                            if (parsed != null && parsed > 0L) totalBytes = parsed
                        }
                    }
                    if (totalBytes <= 0L && code == 200) {
                        val cl = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                        if (cl > 0L) totalBytes = cl
                    }
                    try { conn.inputStream?.close() } catch (_: Throwable) {}
                    conn.disconnect()
                } catch (_: Throwable) {
                }
                if (totalBytes > 0L) {
                    synchronized(proxySizeCache) {
                        proxySizeCache[probeUrl] = Pair(totalBytes, now)
                    }
                }
            }
            val tier = if (totalBytes > 0L) resolveTier(totalBytes) else null
            val baseTarget = tier?.lanes ?: DEFAULT_UNKNOWN_PROXY_THREADS
            val targetThreads = if (rateLimited) min(baseTarget, resolveQuarkSoftCap(totalBytes)) else baseTarget
            val origMatch = THREAD_PARAM_REGEX.find(rawUrl)
            val origThreads = origMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
            val rewritten =
                if (origThreads in 1..targetThreads) rawUrl else rewriteThreadParamForce(rawUrl, targetThreads)
            val tierLabel = if (rateLimited) "QUARK_SOFT_CAP(${tier?.name ?: "UNKNOWN"})" else (tier?.name ?: "UNKNOWN_FALLBACK")
            val tInfo = if (origThreads > targetThreads) "$origThreads->$targetThreads" else "$targetThreads"
            logInfo(
                "RateTier",
                "proxy tier=$tierLabel size=${formatBytesGiB(totalBytes)} threads=$tInfo"
            )
            return rewritten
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
