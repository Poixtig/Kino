// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import android.net.Uri
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-lane HTTP Range reader for remote Blu-ray / DVD `.iso` files:
 * - Adaptive 1 MiB / 2 MiB slice parallel prefetch with 32-bit process 12-lane OOM scaling
 * - Hedged tail-latency fallback, lazy lane ramp-up, and direct single-stream escalation
 * - Shared OkHttp connection pool and bounded block LRU cache for UDF/ISO-9660 directory parsing
 */
private class PendingBlock {
    private val lock = Object()
    @Volatile private var done = false
    private var data: ByteArray? = null
    private var error: IOException? = null

    fun complete(bytes: ByteArray?, err: IOException?) {
        synchronized(lock) {
            data = bytes
            error = err
            done = true
            lock.notifyAll()
        }
    }

    @Throws(IOException::class)
    fun await(timeoutMs: Long): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (!done) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) return null
                try {
                    lock.wait(rem)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("ISO block read interrupted", ie)
                }
            }
            error?.let { throw it }
            return data
        }
    }
}

internal val sharedIsoHttpClient: OkHttpClient by lazy {
    com.poixtig.kino.MoviePlayerSupport.mediaHttpClient().newBuilder()
        .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()
}

private val sharedIsoStreamClient: OkHttpClient by lazy {
    sharedIsoHttpClient.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(7, TimeUnit.SECONDS)
        .build()
}

private val sharedIsoProxySliceClient: OkHttpClient by lazy {
    sharedIsoHttpClient.newBuilder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
}

private val sharedIsoLongStreamClient: OkHttpClient by lazy {
    sharedIsoHttpClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
}

internal class HttpRangeIsoReader(
    private val url: String,
    headers: Map<String, String>?
) : IsoReader {
    @Volatile private var bitrateHintBps: Long = 0L
    @Volatile private var lastTtfbMsVal: Long = 0L
    @Volatile private var lastSliceBytesVal: Int = 0
    @Volatile private var liveLanesVal: Int = 0
    private val retryCounter = java.util.concurrent.atomic.AtomicInteger(0)

    override fun setBitrateHintBps(bps: Long) {
        if (bps > 0L) bitrateHintBps = bps
    }

    override fun lastTtfbMs(): Long = lastTtfbMsVal
    override fun lastSliceBytes(): Int = lastSliceBytesVal
    override fun totalRetries(): Int = retryCounter.get()
    override fun liveLanes(): Int = liveLanesVal

    override fun upstreamHostHint(): String? = runCatching {
        val u = Uri.parse(url)
        val h = u.host
        if ((h == "127.0.0.1" || h == "localhost") && u.path?.lowercase(Locale.ROOT)?.contains("kaiser") == true) {
            val inner = u.getQueryParameter("url")
            if (!inner.isNullOrBlank()) {
                val ih = Uri.parse(inner).host
                if (!ih.isNullOrBlank()) return@runCatching ih
            }
        }
        h
    }.getOrNull()
    private val reqHeaders: Map<String, String> = headers?.toMap() ?: emptyMap()
    private val blockSize = 128 * 1024 // 128 KiB lightweight blocks for fast UDF / MPLS metadata parsing
    private val maxBlocks = 16 // 2 MiB bounded metadata cache (video streaming uses persistent HTTP Range streams)
    private val isLoopbackProxy: Boolean = runCatching {
        val u = Uri.parse(url)
        val host = u.host?.lowercase(Locale.ROOT).orEmpty()
        (host == "127.0.0.1" || host == "localhost") && u.path == "/proxy"
    }.getOrDefault(false)
    private val isLocalMultiThreadProxy: Boolean = runCatching {
        val u = Uri.parse(url)
        val host = u.host?.lowercase(Locale.ROOT).orEmpty()
        val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
        if (!loopback) {
            false
        } else {
            val path = u.path?.lowercase(Locale.ROOT).orEmpty()
            path.contains("kaiser") || !u.getQueryParameter("thread").isNullOrBlank()
        }
    }.getOrDefault(false)
    private val proxyOriginalThreads: Int = runCatching {
        if (!isLocalMultiThreadProxy) 0 else Uri.parse(url).getQueryParameter("thread")?.toIntOrNull() ?: 0
    }.getOrDefault(0)
    private val metadataUrl: String = rewriteProxyThreadParam(url, 1)

    private fun rewriteProxyThreadParam(rawUrl: String, targetThreads: Int): String {
        if (!isLocalMultiThreadProxy || targetThreads <= 0) return rawUrl
        if (proxyOriginalThreads in 1..targetThreads) return rawUrl
        val match = THREAD_PARAM_REGEX.find(rawUrl) ?: return rawUrl
        return rawUrl.replaceRange(match.range, "${match.groupValues[1]}$targetThreads")
    }

    private fun proxySliceUrlForLanes(lanes: Int): String {
        if (!isLocalMultiThreadProxy || lanes <= 1) return url
        val orig = if (proxyOriginalThreads > 0) proxyOriginalThreads else 16
        val perLane = max(1, (orig + lanes - 1) / lanes)
        return rewriteProxyThreadParam(url, perLane)
    }
    @Volatile private var cachedDirectUrl: String? = null
    @Volatile private var cachedDirectUrlExpiresMs: Long = 0L
    @Volatile private var observedProxyChunkSize: Int = 0
    @Volatile private var directUpgradedOnce: Boolean = false
    @Volatile private var lastUpgradeAtMs: Long = 0L
    @Volatile private var lastLoggedIsoTier: String? = null

    private fun resolveStreamingUrl(): String {
        val cached = cachedDirectUrl
        if (cached != null && System.currentTimeMillis() < cachedDirectUrlExpiresMs) {
            return cached
        }
        return url
    }

    private fun invalidateDirectUrlCache() {
        cachedDirectUrl = null
        cachedDirectUrlExpiresMs = 0L
    }

    override fun openStream(offset: Long, length: Long, tierSizeHint: Long): InputStream {
        if (isLocalMultiThreadProxy && length >= 2L * 1024L * 1024L) {
            return LazyProxyDirectInputStream(offset, length, tierSizeHint)
        }
        if (length >= 2L * 1024L * 1024L) {
            return if (offset > 0L) {
                LazyDirectParallelInputStream(offset, length, tierSizeHint)
            } else {
                ParallelIsoPrefetchInputStream(offset, length, tierSizeHint)
            }
        }
        val base = ResumableRangeInputStream(offset, length)
        return if (length >= 512L * 1024L) {
            AsyncPrefetchInputStream(base, chunkSize = 128 * 1024, maxQueuedChunks = 16)
        } else {
            base
        }
    }


    /**
     * Absorbs short ExoPlayer {@code TsBinarySearchSeeker} PCR probes (typically 64-320 KiB)
     * over a single lightweight {@code thread=1} range request before escalating to the full
     * multi-thread {@code PROXY_DIRECT} + 16 MiB async prefetcher. Prevents 5-9 seek probes
     * from launching 40-72 parallel netdisk connections and triggering rate-limit stalls.
     */
    private inner class LazyProxyDirectInputStream(
        private val startOffset: Long,
        private val totalLength: Long,
        private val tierSizeHint: Long
    ) : InputStream() {
        private val skipProbe =
            directUpgradedOnce && (System.currentTimeMillis() - lastUpgradeAtMs) < 30_000L
        private val probeThreshold = if (skipProbe) 0L else min(128L * 1024L, totalLength)
        private var bytesRead = 0L
        private var probeStream: InputStream? =
            if (probeThreshold > 0L) {
                ResumableRangeInputStream(
                    startOffset,
                    probeThreshold,
                    openEndedRange = false,
                    streamUrl = metadataUrl
                )
            } else {
                null
            }
        private var upgradedStream: InputStream? = null
        @Volatile private var closed = false
        private val oneByte = ByteArray(1)

        private fun ensureUpgraded(): InputStream? {
            if (closed) return null
            upgradedStream?.let { return it }
            val remaining = totalLength - bytesRead
            if (remaining <= 0L) return null
            runCatching { probeStream?.close() }
            probeStream = null
            val effectiveTierBytes = max(totalLength, tierSizeHint)
            val tier = NetdiskRangeReadAhead.resolveTierForMedia(effectiveTierBytes, bitrateHintBps)
            val rateLimited = NetdiskRangeReadAhead.isQuarkRateLimitedUrl(url)
            if (totalLength > 4L * 1024L * 1024L) {
                KinoPlaybackStageTracker.setStage(
                    "正在加载蓝光主片 (${NetdiskRangeReadAhead.formatBytesGiB(effectiveTierBytes)})…"
                )
            }
            val sustainedLanes =
                if (!rateLimited && effectiveTierBytes >= 45L * 1024L * 1024L * 1024L) {
                    min(12, tier.lanes + 2)
                } else {
                    tier.lanes
                }
            val tierCap =
                if (rateLimited) min(tier.lanes, NetdiskRangeReadAhead.resolveQuarkSoftCap(effectiveTierBytes))
                else sustainedLanes
            val targetThreads =
                if (proxyOriginalThreads > 0) min(proxyOriginalThreads, tierCap) else tierCap
            liveLanesVal = targetThreads
            val streamUrl = rewriteProxyThreadParam(url, targetThreads)
            if (totalLength > 4L * 1024L * 1024L) {
                val totalSuffix =
                    if (effectiveTierBytes > totalLength) {
                        " total=${NetdiskRangeReadAhead.formatBytesGiB(effectiveTierBytes)}"
                    } else {
                        ""
                    }
                val tInfo =
                    if (proxyOriginalThreads > targetThreads) {
                        " threads=$proxyOriginalThreads->$targetThreads"
                    } else {
                        " threads=$targetThreads"
                    }
                val tierSig = "PROXY_DIRECT(${tier.name})|$targetThreads"
                if (tierSig != lastLoggedIsoTier) {
                    lastLoggedIsoTier = tierSig
                    runCatching {
                        android.util.Log.i(
                            "RateTier",
                            "iso tier=PROXY_DIRECT(${tier.name}) size=${NetdiskRangeReadAhead.formatBytesGiB(totalLength)}$totalSuffix window=16MiB$tInfo"
                        )
                    }
                }
            }
            directUpgradedOnce = true
            lastUpgradeAtMs = System.currentTimeMillis()
            val base =
                ResumableRangeInputStream(
                    startOffset + bytesRead,
                    remaining,
                    openEndedRange = true,
                    streamUrl = streamUrl
                )
            val fast = AsyncPrefetchInputStream(base, chunkSize = 256 * 1024, maxQueuedChunks = 64)
            upgradedStream = fast
            return fast
        }

        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n < 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed || len <= 0) return if (closed) -1 else 0
            if (bytesRead >= totalLength) return -1
            if (upgradedStream == null && bytesRead < probeThreshold) {
                val ps = probeStream
                if (ps != null) {
                    val n = ps.read(b, off, len)
                    if (n > 0) {
                        bytesRead += n.toLong()
                        return n
                    }
                }
                if (bytesRead >= totalLength) return -1
            }
            val fast = ensureUpgraded() ?: return -1
            val n = fast.read(b, off, len)
            if (n > 0) bytesRead += n.toLong()
            return n
        }

        override fun close() {
            closed = true
            runCatching { probeStream?.close() }
            runCatching { upgradedStream?.close() }
            probeStream = null
            upgradedStream = null
        }
    }

    /**
     * Absorbs short ExoPlayer {@code TsBinarySearchSeeker} PCR probes (typically 64-256 KiB)
     * on direct cloud-drive streams (when {@code offset > 0}) over a single bounded Range
     * request before escalating to {@link ParallelIsoPrefetchInputStream}. Eliminates wasted
     * multi-lane prefetch bursts during binary-search seeks on EP_map-less Blu-ray ISOs.
     */
    private inner class LazyDirectParallelInputStream(
        private val startOffset: Long,
        private val totalLength: Long,
        private val tierSizeHint: Long
    ) : InputStream() {
        private val probeThreshold = min(256L * 1024L, totalLength)
        private var bytesRead = 0L
        private var probeStream: InputStream? =
            if (probeThreshold > 0L) {
                ResumableRangeInputStream(
                    startOffset,
                    probeThreshold,
                    openEndedRange = false
                )
            } else {
                null
            }
        private var upgradedStream: InputStream? = null
        @Volatile private var closed = false
        private val oneByte = ByteArray(1)

        private fun ensureUpgraded(): InputStream? {
            if (closed || aborted) return null
            upgradedStream?.let { return it }
            val remaining = totalLength - bytesRead
            if (remaining <= 0L) return null
            runCatching { probeStream?.close() }
            probeStream = null
            val parallel = ParallelIsoPrefetchInputStream(
                startOffset + bytesRead,
                remaining,
                tierSizeHint
            )
            upgradedStream = parallel
            return parallel
        }

        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n < 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed || aborted) return -1
            if (len <= 0) return 0
            if (bytesRead >= totalLength) return -1
            if (upgradedStream == null && bytesRead < probeThreshold) {
                val ps = probeStream
                if (ps != null) {
                    val n = ps.read(b, off, len)
                    if (n > 0) {
                        bytesRead += n.toLong()
                        return n
                    }
                }
                if (bytesRead >= totalLength) return -1
            }
            val parallel = ensureUpgraded() ?: return -1
            val n = parallel.read(b, off, len)
            if (n > 0) bytesRead += n.toLong()
            return n
        }

        override fun close() {
            closed = true
            runCatching { probeStream?.close() }
            runCatching { upgradedStream?.close() }
            probeStream = null
            upgradedStream = null
        }
    }

    /**
     * 6-lane parallel HTTP 206 Range prefetcher (6 × 1 MiB = 6 MiB bounded read-ahead) for
     * high-bitrate 40–90 GiB (80–150 Mbps) Blu-ray ISOs. Saturates cloud-drive / NAS bandwidth
     * when single TCP streams throttle, bounds per-slice head-of-line latency with 12s call
     * timeouts, recycles buffers to avoid GC pauses, and recovers individual failed slices
     * locally without permanently downgrading the remaining stream to 1 lane.
     */
    private inner class ParallelIsoPrefetchInputStream(
        startOffset: Long,
        totalLength: Long,
        tierSizeHint: Long = totalLength,
        maxLanesOverride: Int = 0
    ) : InputStream() {
        private val effectiveTierBytes = max(totalLength, tierSizeHint)
        private val is32BitAbi = runCatching { !android.os.Process.is64Bit() }
            .getOrElse { runCatching { android.os.Build.SUPPORTED_64_BIT_ABIS.isEmpty() }.getOrDefault(false) }
        private val laneTier = NetdiskRangeReadAhead.resolveTierForMedia(effectiveTierBytes, bitrateHintBps)
        private val baseMaxLanes = if (maxLanesOverride > 0) min(maxLanesOverride, laneTier.lanes) else laneTier.lanes
        // On 32-bit TVs with high-bitrate ISOs (laneTier > 8), prefer 1 MiB slices × up to 12 lanes
        // (12 MiB in-flight, less RAM than 8 × 2 MiB = 16 MiB) so per-connection netdisk caps
        // don't bottleneck 40-95 Mbps Blu-ray playback.
        private val sliceSize =
            if (!isLocalMultiThreadProxy && effectiveTierBytes >= 8L * 1024L * 1024L * 1024L) {
                if (is32BitAbi && baseMaxLanes > 8) 1024 * 1024 else 2 * 1024 * 1024
            } else {
                1024 * 1024
            }
        private val maxLanes =
            when {
                sliceSize >= 2 * 1024 * 1024 && is32BitAbi -> min(baseMaxLanes, 8)
                is32BitAbi -> min(baseMaxLanes, 12)
                else -> baseMaxLanes
            }
        private val proxyLaneUrl: String =
            if (maxLanesOverride > 0 && isLocalMultiThreadProxy) proxySliceUrlForLanes(maxLanes) else url
        @Volatile private var activeLanes = maxLanes
        private val endExclusive = startOffset + totalLength
        init {
            liveLanesVal = maxLanes
            lastSliceBytesVal = sliceSize
            if (totalLength > 4L * 1024L * 1024L) {
                val totalSuffix =
                    if (effectiveTierBytes > totalLength) {
                        " total=${NetdiskRangeReadAhead.formatBytesGiB(effectiveTierBytes)}"
                    } else {
                        ""
                    }
                val tierLabel = if (maxLanesOverride > 0) "PROXY_${maxLanes}LANE" else laneTier.name
                val windowMiB =
                    if (maxLanesOverride > 0 && isLocalMultiThreadProxy) maxLanes.toLong()
                    else if (maxLanesOverride > 0) maxLanes * 2L
                    else laneTier.maxInFlightBytes / (1024L * 1024L)
                val threadSuffix =
                    if (maxLanesOverride > 0 && isLocalMultiThreadProxy && proxyOriginalThreads > 0) {
                        val perLane = max(1, (proxyOriginalThreads + maxLanes - 1) / maxLanes)
                        " perLaneThread=$perLane/$proxyOriginalThreads"
                    } else {
                        ""
                    }
                val tierSig = "$tierLabel|$maxLanes|$windowMiB$threadSuffix"
                if (tierSig != lastLoggedIsoTier) {
                    lastLoggedIsoTier = tierSig
                    runCatching {
                        android.util.Log.i(
                            "RateTier",
                            "iso tier=$tierLabel size=${NetdiskRangeReadAhead.formatBytesGiB(totalLength)}$totalSuffix lanes=$maxLanes window=${windowMiB}MiB$threadSuffix"
                        )
                    }
                }
            }
        }
        private val laneScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val myCalls = Collections.newSetFromMap(ConcurrentHashMap<okhttp3.Call, Boolean>())
        private val pending = java.util.ArrayDeque<Triple<Long, Int, kotlinx.coroutines.Deferred<ByteArray?>>>()
        private val bufferPool = java.util.concurrent.ArrayBlockingQueue<ByteArray>(if (is32BitAbi || sliceSize >= 2 * 1024 * 1024) min(maxLanes, 4) else maxLanes + 2)
        private var nextRequest = startOffset
        private var sliceIndex = 0
        private var curOffset = startOffset
        private var bytesDelivered = 0L
        private var curBuf: ByteArray? = null

        private val isMidStreamSeek = startOffset >= 4L * 1024L * 1024L && totalLength > 4L * 1024L * 1024L

        private fun targetLanesForProgress(): Int {
            if (isMidStreamSeek) {
                return when {
                    bytesDelivered < 512L * 1024L -> min(activeLanes, 6)
                    else -> activeLanes
                }
            }
            return when {
                bytesDelivered < 256L * 1024L -> min(activeLanes, 2)
                bytesDelivered < 1024L * 1024L -> min(activeLanes, 6)
                else -> activeLanes
            }
        }
        private var curLen = 0
        private var curPos = 0
        private var fallback: InputStream? = null
        @Volatile private var closed = false
        private val oneByte = ByteArray(1)

        private fun nextSliceSize(): Int {
            if (isLocalMultiThreadProxy) {
                return when (sliceIndex) {
                    0, 1 -> 256 * 1024
                    2, 3 -> 512 * 1024
                    else -> 1024 * 1024
                }
            }
            val proxyChunk = observedProxyChunkSize
            if (isLoopbackProxy && proxyChunk in (256 * 1024)..sliceSize && sliceIndex >= 4) {
                return proxyChunk
            }
            if (isMidStreamSeek) {
                return when (sliceIndex) {
                    0, 1 -> 512 * 1024
                    else -> sliceSize
                }
            }
            return when (sliceIndex) {
                0, 1 -> 256 * 1024
                2, 3 -> 512 * 1024
                4, 5 -> 1024 * 1024
                else -> sliceSize
            }
        }

        private fun fetchSingleSliceFallback(from: Long, count: Int): ByteArray? {
            if (closed || aborted || count <= 0) return null
            return try {
                ResumableRangeInputStream(from, count.toLong()).use { ins ->
                    val buf = if (count == sliceSize) borrowBuffer() else ByteArray(count)
                    var pos = 0
                    while (pos < count && !closed && !aborted) {
                        val n = ins.read(buf, pos, count - pos)
                        if (n < 0) break
                        if (n == 0) continue
                        pos += n
                    }
                    when {
                        pos == count -> buf
                        pos > 0 -> {
                            val trimmed = buf.copyOf(pos)
                            recycleBuffer(buf)
                            trimmed
                        }
                        else -> {
                            recycleBuffer(buf)
                            null
                        }
                    }
                }
            } catch (_: Throwable) {
                null
            }
        }

        private fun cancelMyCalls() {
            for (call in myCalls) {
                runCatching { call.cancel() }
                activeCalls.remove(call)
            }
            myCalls.clear()
        }

        private fun borrowBuffer(): ByteArray = bufferPool.poll() ?: ByteArray(sliceSize)

        private fun recycleBuffer(buf: ByteArray?) {
            if (buf != null && buf.size == sliceSize && !closed && !aborted) {
                bufferPool.offer(buf)
            }
        }

        private suspend fun fetchSlice(from: Long, count: Int, callSlot: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>? = null): ByteArray? {
            val buf = if (count == sliceSize) borrowBuffer() else ByteArray(count)
            var pos = 0
            var subErrors = 0
            while (pos < count && !closed && !aborted) {
                val curFrom = from + pos
                val targetUrl = if (isLocalMultiThreadProxy) proxyLaneUrl else resolveStreamingUrl()
                val rb = Request.Builder().url(targetUrl)
                var hasUa = false
                for ((k, v) in reqHeaders) {
                    if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                        if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                        rb.header(k, v)
                    }
                }
                if (!hasUa) {
                    rb.header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36")
                }
                if (isLoopbackProxy && targetUrl == url) {
                    // Signal LocalProxy to skip serial chainChunks and preserve HTTP Keep-Alive
                    // so ISO 6-lane throughput matches 90GB MKV QuarkRangeReadAhead speed.
                    rb.header("X-Movie-Chunked-Client", "1")
                }
                rb.header("Range", "bytes=$curFrom-${from + count - 1}")
                val req = rb.build()
                val sliceClient = if (isLocalMultiThreadProxy) sharedIsoProxySliceClient else sharedIsoStreamClient
                val call = sliceClient.newCall(req)
                callSlot?.set(call)
                myCalls.add(call)
                activeCalls.add(call)
                if (closed || aborted) {
                    myCalls.remove(call)
                    activeCalls.remove(call)
                    runCatching { call.cancel() }
                    recycleBuffer(buf)
                    return null
                }
                var gotThisCall = 0
                var hardFail = false
                try {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    call.execute().use { resp ->
                        lastTtfbMsVal = max(1L, android.os.SystemClock.elapsedRealtime() - t0)
                        lastSliceBytesVal = count
                        val code = resp.code
                        if (code == 429 || code == 503) {
                            retryCounter.incrementAndGet()
                            val prev = activeLanes
                            val next = max(NetdiskRangeReadAhead.MIN_BACKOFF_LANES, prev - 2)
                            if (next < prev) {
                                activeLanes = next
                                liveLanesVal = next
                                KinoIsoEngine.logWarn("RateTier", "iso HTTP $code backoff: lanes $prev -> $next")
                            }
                        } else if (code == 403 || code == 404 || code == 410) {
                            KinoIsoEngine.logSliceWarnThrottled("iso slice HTTP $code at offset $curFrom")
                            if (targetUrl != url) {
                                invalidateDirectUrlCache()
                            } else {
                                hardFail = true
                            }
                        } else if (code != 206 && !(code == 200 && curFrom == 0L)) {
                            KinoIsoEngine.logSliceWarnThrottled("iso slice unexpected HTTP $code at offset $curFrom")
                        } else if (code == 206 || (code == 200 && curFrom == 0L)) {
                            val finalUrl = resp.request.url.toString()
                            if (finalUrl != url && !finalUrl.contains("127.0.0.1") && !finalUrl.contains("localhost")) {
                                cachedDirectUrl = finalUrl
                                cachedDirectUrlExpiresMs = System.currentTimeMillis() + 180_000L
                            }
                            val body = resp.body
                            if (body != null) {
                                body.byteStream().use { ins ->
                                    while (pos < count && !closed && !aborted) {
                                        val n = ins.read(buf, pos, count - pos)
                                        if (n < 0) break
                                        if (n == 0) continue
                                        pos += n
                                        gotThisCall += n
                                        KinoIsoEngine.upstreamBytesCounter.addAndGet(n.toLong())
                                    }
                                }
                            }
                            if (isLoopbackProxy && gotThisCall in (256 * 1024) until count && observedProxyChunkSize == 0) {
                                observedProxyChunkSize = gotThisCall
                            }
                        }
                    }
                } catch (err: Throwable) {
                    if (targetUrl != url) invalidateDirectUrlCache()
                    if (closed || aborted) {
                        recycleBuffer(buf)
                        return null
                    }
                    KinoIsoEngine.logSliceWarnThrottled("iso slice err=${err.javaClass.simpleName}: ${err.message} at offset $curFrom")
                } finally {
                    myCalls.remove(call)
                    activeCalls.remove(call)
                }
                if (pos == count) return buf
                if (pos > 0 && from + pos >= endExclusive) {
                    val trimmed = buf.copyOf(pos)
                    recycleBuffer(buf)
                    return trimmed
                }
                if (hardFail) break
                if (gotThisCall <= 0) {
                    subErrors++
                    if (subErrors > 1) break
                    delay(80L * subErrors)
                } else {
                    subErrors = 0
                }
            }
            if (pos > 0) {
                val trimmed = buf.copyOf(pos)
                recycleBuffer(buf)
                return trimmed
            }
            recycleBuffer(buf)
            return null
        }

        private fun fillLanes() {
            val laneCap = targetLanesForProgress()
            while (!closed && !aborted && pending.size < laneCap && nextRequest < endExclusive) {
                val startPos = nextRequest
                val targetSlice = nextSliceSize()
                val count = min(targetSlice.toLong(), endExclusive - startPos).toInt()
                sliceIndex++
                nextRequest += count
                val slot = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
                val job = laneScope.async { fetchSlice(startPos, count, slot) }
                job.invokeOnCompletion { if (job.isCancelled) runCatching { slot.get()?.cancel() } }
                pending.addLast(Triple(startPos, count, job))
            }
        }

        private fun switchToFallback(): InputStream {
            fallback?.let { return it }
            cancelMyCalls()
            laneScope.cancel()
            pending.clear()
            bufferPool.clear()
            val rem = max(0L, endExclusive - curOffset)
            val fb = AsyncPrefetchInputStream(
                ResumableRangeInputStream(curOffset, rem),
                chunkSize = 128 * 1024,
                maxQueuedChunks = 32
            )
            fallback = fb
            return fb
        }

        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n <= 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (closed || aborted || curOffset >= endExclusive) return -1
            fallback?.let { return it.read(b, off, len) }
            while (true) {
                val c = curBuf
                if (c != null && curPos < curLen) {
                    val copy = min(len, curLen - curPos)
                    System.arraycopy(c, curPos, b, off, copy)
                    curPos += copy
                    curOffset += copy
                    bytesDelivered += copy
                    if (curPos >= curLen) {
                        curBuf = null
                        curLen = 0
                        curPos = 0
                        recycleBuffer(c)
                    }
                    return copy
                }
                if (closed || aborted || curOffset >= endExclusive) return -1
                fillLanes()
                val head = pending.pollFirst() ?: return -1
                var data = try {
                    runBlocking {
                        if (isLocalMultiThreadProxy) {
                            // Local multi-thread proxies (/kaiser) already fan out upstream threads;
                            // skip speculative duplicate hedges to avoid amplifying upstream load.
                            head.third.await()
                        } else {
                            val hedgeTriggerMs = when {
                                bytesDelivered < 2L * 1024L * 1024L -> 1_500L
                                head.second >= 2 * 1024 * 1024 -> 4_000L
                                else -> 2_500L
                            }
                            withTimeoutOrNull(hedgeTriggerMs) { head.third.await() }
                                ?: run {
                                    // Speculative hedged retry when head-of-line slice stalls >0.9s/1.2s;
                                    // bounded to 10s so a hung socket never stalls ExoPlayer for 12+ seconds.
                                    val hedgeSlot = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
                                    val hedge = laneScope.async { fetchSlice(head.first, head.second, hedgeSlot) }
                                    hedge.invokeOnCompletion { if (hedge.isCancelled) runCatching { hedgeSlot.get()?.cancel() } }
                                    val raced = withTimeoutOrNull(10_000L) {
                                        val winner = select<ByteArray?> {
                                            head.third.onAwait { it }
                                            hedge.onAwait { it }
                                        }
                                        if (winner != null && winner.isNotEmpty()) {
                                            if (!head.third.isCompleted) head.third.cancel()
                                            if (!hedge.isCompleted) hedge.cancel()
                                            winner
                                        } else if (!head.third.isCompleted) {
                                            head.third.await()
                                        } else {
                                            hedge.await()
                                        }
                                    }
                                    if (raced == null || raced.isEmpty()) {
                                        if (!head.third.isCompleted) head.third.cancel()
                                        if (!hedge.isCompleted) hedge.cancel()
                                    }
                                    raced
                                }
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return -1
                } catch (_: Throwable) {
                    null
                }
                if (closed || aborted) return -1
                if (data == null || data.isEmpty()) {
                    retryCounter.incrementAndGet()
                    invalidateDirectUrlCache()
                    data = fetchSingleSliceFallback(head.first, head.second)
                }
                if (closed || aborted) return -1
                if (data == null || data.isEmpty()) {
                    // Retry once more locally without permanently downgrading all 6 lanes to 1 TCP stream.
                    data = fetchSingleSliceFallback(head.first, min(head.second, 512 * 1024))
                }
                if (closed || aborted) return -1
                if (data == null || data.isEmpty()) {
                    KinoIsoEngine.logSliceWarnThrottled("iso parallel lane stalled at offset ${head.first}; switching to single-lane prefetch")
                    return switchToFallback().read(b, off, len)
                }
                // If a partial slice was returned (e.g. proxy sub-chunk), re-queue the remainder
                // ahead of subsequent lanes so stream byte continuity stays 100% intact.
                if (data.size < head.second && head.first + data.size < endExclusive) {
                    val remStart = head.first + data.size
                    val remCount = head.second - data.size
                    val remJob = laneScope.async { fetchSlice(remStart, remCount) }
                    pending.addFirst(Triple(remStart, remCount, remJob))
                }
                curBuf = data
                curLen = data.size
                curPos = 0
                fillLanes()
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            cancelMyCalls()
            runCatching { laneScope.cancel() }
            pending.clear()
            curBuf = null
            bufferPool.clear()
            runCatching { fallback?.close() }
            fallback = null
        }
    }

    /**
     * Pooled-buffer producer-consumer read-ahead ring buffer (zero per-chunk allocation churn).
     * Releases all queued buffers immediately on close() or session abort.
     */
    private inner class AsyncPrefetchInputStream(
        private val upstream: InputStream,
        private val chunkSize: Int = 128 * 1024,
        maxQueuedChunks: Int = 32
    ) : InputStream() {
        private val eofSentinel = ByteArray(0)
        private val queue = java.util.concurrent.ArrayBlockingQueue<Pair<ByteArray, Int>>(maxQueuedChunks)
        private val pool = java.util.concurrent.ArrayBlockingQueue<ByteArray>(maxQueuedChunks + 2)
        @Volatile private var closed = false
        @Volatile private var upstreamError: IOException? = null
        private var curChunk: ByteArray? = null
        private var curLen = 0
        private var curPos = 0
        private val oneByte = ByteArray(1)
        private val producer: Thread = Thread({
            try {
                while (!closed && !aborted) {
                    val buf = pool.poll() ?: ByteArray(chunkSize)
                    var filled = 0
                    while (filled < chunkSize && !closed && !aborted) {
                        val n = upstream.read(buf, filled, chunkSize - filled)
                        if (n < 0) break
                        if (n == 0) continue
                        filled += n
                    }
                    if (filled <= 0) break
                    val item = Pair(buf, filled)
                    while (!closed && !aborted) {
                        if (queue.offer(item, 150L, TimeUnit.MILLISECONDS)) break
                    }
                }
            } catch (e: IOException) {
                if (!closed && !aborted) upstreamError = e
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                if (!closed && !aborted) upstreamError = IOException("ISO prefetch failed: ${t.message}", t)
            } finally {
                runCatching { upstream.close() }
                val eofItem = Pair(eofSentinel, 0)
                while (!queue.offer(eofItem)) {
                    if (closed || aborted) break
                    queue.poll()
                }
            }
        }, "kino-iso-prefetch").apply {
            isDaemon = true
            start()
        }

        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n <= 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            if (closed || aborted) return -1
            while (true) {
                val c = curChunk
                if (c != null && curPos < curLen) {
                    val copy = min(len, curLen - curPos)
                    System.arraycopy(c, curPos, b, off, copy)
                    curPos += copy
                    if (curPos >= curLen) {
                        curChunk = null
                        curLen = 0
                        curPos = 0
                        if (!closed && !aborted) pool.offer(c)
                    }
                    return copy
                }
                if (closed || aborted) return -1
                val next = try {
                    queue.poll(250L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return -1
                } ?: continue
                if (next.first === eofSentinel) {
                    val err = upstreamError
                    if (err != null && !closed && !aborted) throw err
                    return -1
                }
                curChunk = next.first
                curLen = next.second
                curPos = 0
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            producer.interrupt()
            runCatching { upstream.close() }
            queue.clear()
            pool.clear()
            curChunk = null
            curLen = 0
        }
    }

    private inner class ResumableRangeInputStream(
        startOffset: Long,
        private val totalLength: Long,
        private val openEndedRange: Boolean = false,
        private val streamUrl: String = url
    ) : InputStream() {
        private var curOffset = startOffset
        private var remaining = totalLength
        @Volatile private var closed = false
        @Volatile private var currentCall: okhttp3.Call? = null
        private var currentResp: okhttp3.Response? = null
        private var currentBody: InputStream? = null
        private val oneByte = ByteArray(1)

        private fun buildRequest(from: Long, toInclusive: Long): Request {
            val rb = Request.Builder().url(streamUrl)
            var hasUa = false
            for ((k, v) in reqHeaders) {
                if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                    if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                    rb.header(k, v)
                }
            }
            if (!hasUa) {
                rb.header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36")
            }
            if (openEndedRange) {
                rb.header("Range", "bytes=$from-")
            } else {
                rb.header("Range", "bytes=$from-$toInclusive")
            }
            return rb.build()
        }

        private fun closeCurrent() {
            val body = currentBody
            val resp = currentResp
            val call = currentCall
            currentBody = null
            currentResp = null
            currentCall = null
            if (call != null) {
                activeCalls.remove(call)
                runCatching { call.cancel() }
            }
            runCatching { body?.close() }
            runCatching { resp?.close() }
        }

        @Throws(IOException::class)
        private fun ensureConnected() {
            if (currentBody != null) return
            if (closed || aborted) throw IOException("ISO stream aborted")
            val endInclusive = curOffset + remaining - 1L
            val call = sharedIsoLongStreamClient.newCall(buildRequest(curOffset, endInclusive))
            currentCall = call
            activeCalls.add(call)
            val resp = try {
                call.execute()
            } catch (e: IOException) {
                activeCalls.remove(call)
                currentCall = null
                throw e
            }
            val code = resp.code
            if (code != 206 && !(code == 200 && curOffset == 0L)) {
                resp.close()
                activeCalls.remove(call)
                currentCall = null
                throw IOException("ISO stream HTTP $code at offset $curOffset")
            }
            val body = resp.body
            if (body == null) {
                resp.close()
                activeCalls.remove(call)
                currentCall = null
                throw IOException("Empty ISO stream response at offset $curOffset")
            }
            currentResp = resp
            currentBody = body.byteStream()
        }

        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n <= 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L || closed || aborted) return -1
            val want = min(len.toLong(), remaining).toInt()
            if (want <= 0) return 0
            var lastErr: IOException? = null
            for (attempt in 0 until 6) {
                if (closed || aborted) return -1
                try {
                    ensureConnected()
                    val n = currentBody?.read(b, off, want) ?: -1
                    if (n > 0) {
                        KinoIsoEngine.upstreamBytesCounter.addAndGet(n.toLong())
                        curOffset += n
                        remaining -= n
                        if (remaining <= 0L) closeCurrent()
                        return n
                    }
                    // Premature upstream EOF before remaining == 0: reconnect seamlessly from curOffset
                    closeCurrent()
                    if (remaining <= 0L) return -1
                } catch (e: IOException) {
                    closeCurrent()
                    if (closed || aborted) return -1
                    lastErr = e
                    KinoIsoEngine.logSliceWarnThrottled("iso single-stream err=${e.javaClass.simpleName}: ${e.message} at offset $curOffset")
                }
                if (attempt < 5) {
                    val backoffMs = min(1500L, 150L * (attempt + 1))
                    try {
                        Thread.sleep(backoffMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    }
                }
            }
            if (lastErr != null) throw lastErr
            return -1
        }

        override fun close() {
            closed = true
            closeCurrent()
        }
    }
    private val prefetchJob = SupervisorJob()
    private val prefetchScope = CoroutineScope(prefetchJob + Dispatchers.IO)
    private val inflight = ConcurrentHashMap<Long, PendingBlock>()
    private val activeCalls = Collections.newSetFromMap(ConcurrentHashMap<okhttp3.Call, Boolean>())
    @Volatile private var aborted = false
    @Volatile private var streamingMode = false
    @Volatile private var lastSeqBlockIdx = -2L
    private val cache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
            size > maxBlocks
    }

    override fun enableStreamingMode() {
        streamingMode = true
    }

    override fun warmStart(firstIsoOffset: Long) {
        if (aborted || firstIsoOffset < 0L) return
        val startIdx = firstIsoOffset / blockSize
        prefetchAhead(startIdx)
        prefetchAhead(startIdx + 1L)
        prefetchAhead(startIdx + 2L)
    }

    override fun abortActiveCalls() {
        aborted = true
        for (call in activeCalls) {
            runCatching { call.cancel() }
        }
        activeCalls.clear()
        val err = IOException("ISO stream aborted")
        for (pending in inflight.values) {
            pending.complete(null, err)
        }
        inflight.clear()
    }

    override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int {
        if (len <= blockSize) {
            val idx = offset / blockSize
            val inBlock = (offset % blockSize).toInt()
            var block = synchronized(cache) { cache[idx] }
            if (block == null) {
                val pending = inflight[idx]
                if (pending != null) {
                    block = pending.await(22_000L)
                }
            }
            if (block == null) {
                val ours = PendingBlock()
                val existing = inflight.putIfAbsent(idx, ours)
                if (existing != null) {
                    block = existing.await(22_000L)
                } else {
                    try {
                        val fetched = fetchRange(idx * blockSize.toLong(), blockSize)
                        if (fetched.isNotEmpty()) {
                            synchronized(cache) { cache[idx] = fetched }
                        }
                        ours.complete(fetched, null)
                        block = fetched
                    } catch (ioe: IOException) {
                        ours.complete(null, ioe)
                        throw ioe
                    } catch (t: Throwable) {
                        val ioe = IOException("ISO range read failed: ${t.message}", t)
                        ours.complete(null, ioe)
                        throw ioe
                    } finally {
                        inflight.remove(idx, ours)
                    }
                }
            }
            if (block == null || block.isEmpty()) return -1
            if (!streamingMode && lastSeqBlockIdx == idx - 1L) {
                prefetchAhead(idx + 1L)
            }
            lastSeqBlockIdx = idx
            if (inBlock >= block.size) return -1
            val copy = min(len, block.size - inBlock)
            System.arraycopy(block, inBlock, dst, dstOff, copy)
            return copy
        }
        val direct = fetchRange(offset, len)
        if (direct.isEmpty()) return -1
        val copy = min(len, direct.size)
        System.arraycopy(direct, 0, dst, dstOff, copy)
        return copy
    }

    private fun prefetchAhead(blockIdx: Long) {
        if (aborted || blockIdx < 0L) return
        val alreadyCached = synchronized(cache) { cache.containsKey(blockIdx) }
        if (alreadyCached) return
        val pending = PendingBlock()
        if (inflight.putIfAbsent(blockIdx, pending) != null) return
        prefetchScope.launch {
            try {
                val data = fetchRange(blockIdx * blockSize.toLong(), blockSize)
                if (data.isNotEmpty()) {
                    synchronized(cache) { cache[blockIdx] = data }
                }
                pending.complete(data, null)
            } catch (cancelled: CancellationException) {
                pending.complete(null, null)
                throw cancelled
            } catch (ioe: IOException) {
                pending.complete(null, ioe)
            } catch (_: Throwable) {
                pending.complete(null, null)
            } finally {
                inflight.remove(blockIdx, pending)
            }
        }
    }

    private val httpClient: OkHttpClient
        get() = sharedIsoHttpClient

    private fun fetchRange(start: Long, count: Int): ByteArray {
        val reqBuilder = Request.Builder().url(metadataUrl)
        var hasUa = false
        for ((k, v) in reqHeaders) {
            if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                reqBuilder.header(k, v)
            }
        }
        if (!hasUa) {
            reqBuilder.header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36")
        }
        reqBuilder.header("Range", "bytes=$start-${start + count - 1}")
        val request = reqBuilder.build()
        var lastErr: IOException? = null
        for (attempt in 0..1) {
            if (aborted) throw IOException("ISO stream aborted")
            val call = httpClient.newCall(request)
            activeCalls.add(call)
            try {
                call.execute().use { resp ->
                    val code = resp.code
                    if (code == 416) return ByteArray(0)
                    if (code != 206 && code != 200) {
                        throw IOException("ISO HTTP Range failed: HTTP $code at offset $start")
                    }
                    if (code == 200 && start > 0L) {
                        throw IOException("ISO server ignored Range header (HTTP 200 at offset $start)")
                    }
                    val body = resp.body ?: return ByteArray(0)
                    return try {
                        body.byteStream().use { input ->
                            val out = ByteArray(count)
                            var pos = 0
                            while (pos < count) {
                                val n = input.read(out, pos, count - pos)
                                if (n < 0) break
                                pos += n
                                if (n > 0) KinoIsoEngine.upstreamBytesCounter.addAndGet(n.toLong())
                            }
                            if (pos == count) out else out.copyOf(pos)
                        }
                    } catch (_: EOFException) {
                        ByteArray(0)
                    }
                }
            } catch (e: IOException) {
                lastErr = e
                if (aborted) throw e
                if (attempt == 0) {
                    try {
                        Thread.sleep(250L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
            } finally {
                activeCalls.remove(call)
            }
        }
        throw lastErr ?: IOException("ISO HTTP Range failed at offset $start")
    }

    override fun close() {
        aborted = true
        runCatching { prefetchJob.cancel() }
        runCatching { abortActiveCalls() }
        synchronized(cache) { cache.clear() }
    }

    companion object {
        private val THREAD_PARAM_REGEX = Regex("([?&]thread=)\\d+")
    }
}
