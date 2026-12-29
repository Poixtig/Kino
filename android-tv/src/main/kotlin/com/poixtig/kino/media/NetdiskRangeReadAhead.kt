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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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

    fun interface ProgressCallback {
        fun onBytes(delta: Int)
    }

    fun interface ProgressSliceReader {
        @Throws(IOException::class)
        fun read(start: Long, count: Int, onProgress: ProgressCallback): ByteArray?
    }

    enum class KaiserProvider {
        QUARK,
        UC,
        BAIDU,
    }

    data class UnwrappedKaiser(
        val provider: KaiserProvider,
        val url: String,
    )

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
        const val SLICE_TIMEOUT_MS = 10_000L
        const val STALL_TIMEOUT_MS = 10_000L
        const val MAX_SLICE_RETRIES = 2
        const val QUARK_DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"
        const val UC_DEFAULT_UA =
            "Mozilla/5.0 (Linux; U; Android 13; zh-cn; M2004J7AC Build/UKQ1.231108.001) AppleWebKit/533.1 (KHTML, like Gecko) Mobile Safari/533.1"
        const val BAIDU_DEFAULT_UA = "netdisk;P2SP;3.0.10.22" 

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
         * Unwraps a local spider `/kaiser?url=...` proxy URL into its real upstream direct URL
         * for both Quark (`*.drive.quark.cn`) and UC (`*.uc.cn` / `*.pds.uc.cn`) so VOD playback
         * routes through Kino's own `kcache` HTTP/1.1 parallel engine instead of the spider's
         * chunk forwarder.
         */
        @JvmStatic
        fun unwrapKaiserUrl(rawUrl: String?): UnwrappedKaiser? {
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
                val isQuarkHost = host == "drive.quark.cn" || host.endsWith(".drive.quark.cn") || host == "pds.quark.cn" || host.endsWith(".pds.quark.cn")
                if (isQuarkHost) return UnwrappedKaiser(KaiserProvider.QUARK, inner)
                val isUcHost = host == "uc.cn" || host.endsWith(".uc.cn")
                if (isUcHost) return UnwrappedKaiser(KaiserProvider.UC, inner)
                val isBaiduHost = host == "baidupcs.com" || host.endsWith(".baidupcs.com") || host == "pcs.baidu.com"
                if (isBaiduHost) return UnwrappedKaiser(KaiserProvider.BAIDU, inner)
                null
            } catch (_: Throwable) {
                null
            }
        }

        /** Backward-compatible Quark-only wrapper around [unwrapKaiserUrl]. */
        @JvmStatic
        fun unwrapQuarkKaiserUrl(rawUrl: String?): String? {
            val res = unwrapKaiserUrl(rawUrl)
            return if (res != null && res.provider == KaiserProvider.QUARK) res.url else null
        }

        /**
         * Fast 2-byte Range probe against an unwrapped Quark or UC direct URL.
         * Returns true only on HTTP 200/206; returns false on 401/403/timeout so caller
         * can silently keep the original `/kaiser` proxy URL without breaking playback.
         */
        @JvmStatic
        fun probeDirectNetdiskUrl(
            directUrl: String?,
            headers: Map<String, String>?,
            provider: KaiserProvider,
        ): Boolean {
            if (directUrl.isNullOrBlank()) return false
            return try {
                val reqHeaders = LinkedHashMap<String, String>()
                var hasUa = false
                var hasReferer = false
                if (headers != null) {
                    for ((k, v) in headers) {
                        if (k.equals("range", ignoreCase = true) || k.equals("host", ignoreCase = true)) continue
                        if (k.equals("user-agent", ignoreCase = true) && v.isNotBlank()) hasUa = true
                        if (k.equals("referer", ignoreCase = true) && v.isNotBlank()) hasReferer = true
                        reqHeaders[k] = v
                    }
                }
                if (!hasUa) {
                    reqHeaders["User-Agent"] = when (provider) {
                        KaiserProvider.UC -> UC_DEFAULT_UA
                        KaiserProvider.BAIDU -> BAIDU_DEFAULT_UA
                        KaiserProvider.QUARK -> QUARK_DEFAULT_UA
                    }
                }
                if (!hasReferer) {
                    reqHeaders["Referer"] = when (provider) {
                        KaiserProvider.UC -> "https://drive.uc.cn/"
                        KaiserProvider.BAIDU -> "https://pan.baidu.com/"
                        KaiserProvider.QUARK -> "https://pan.quark.cn/"
                    }
                }
                reqHeaders["Range"] = "bytes=0-1"
                val resp = com.poixtig.kino.core.KinoHttpClient.get(
                    url = directUrl,
                    headers = reqHeaders,
                    connectMs = 2500,
                    readMs = 3500,
                    maxBytes = 2,
                    followRedirects = true,
                    includeErrorBody = false,
                )
                if (resp.code != 206 && resp.code != 200) return false
                val ct = resp.header("Content-Type")?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val isNonMediaText =
                    ct.startsWith("text/html") ||
                        ct.startsWith("text/plain") ||
                        ct.startsWith("application/json") ||
                        ct.startsWith("application/xml") ||
                        ct.startsWith("text/xml")
                if (isNonMediaText) {
                    com.poixtig.kino.AppLog.w(
                        "PlaybackRoute",
                        "Direct netdisk probe rejected non-media Content-Type=$ct code=${resp.code}",
                    )
                    return false
                }
                true
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun probeDirectQuarkUrl(directUrl: String?, headers: Map<String, String>?): Boolean {
            return probeDirectNetdiskUrl(directUrl, headers, KaiserProvider.QUARK)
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

        /**
         * Bitrate-aware adaptive concurrency tiering: takes the higher of file-size tier and
         * average-bitrate tier so shorter high-bitrate 4K/Remux/ISO titles (e.g. 48 GiB 81m @
         * 85 Mbps) receive the same lane budget as longer 78 GiB titles.
         */
        @JvmStatic
        @JvmOverloads
        fun resolveTierForMedia(
            totalBytes: Long,
            bitrateBps: Long,
            maxHeapMb: Int = currentMaxHeapMb(),
        ): LaneTier {
            val sizeTier = resolveTier(totalBytes, maxHeapMb)
            if (bitrateBps <= 0L) return sizeTier
            val rawBitrate = when {
                bitrateBps >= 75_000_000L -> LaneTier("T7_BD100_BR", 14, 40L * MIB)
                bitrateBps >= 55_000_000L -> LaneTier("T6_BD66_BR", 14, 36L * MIB)
                bitrateBps >= 35_000_000L -> LaneTier("T5_REMUX_L_BR", 12, 32L * MIB)
                bitrateBps >= 20_000_000L -> LaneTier("T4_REMUX_S_BR", 10, 24L * MIB)
                bitrateBps >= 10_000_000L -> LaneTier("T3_HIGH_BR", 8, 16L * MIB)
                else -> LaneTier("T2_STD_BR", 6, 12L * MIB)
            }
            val bitrateTier = if (maxHeapMb in 1..192) {
                val safeLanes = max(2, min(6, rawBitrate.lanes / 2))
                val safeWindow = max(4L * MIB, min(16L * MIB, rawBitrate.maxInFlightBytes / 2L))
                LaneTier(rawBitrate.name + "_LOWMEM", safeLanes, safeWindow)
            } else {
                rawBitrate
            }
            return if (bitrateTier.lanes > sizeTier.lanes ||
                (bitrateTier.lanes == sizeTier.lanes && bitrateTier.maxInFlightBytes > sizeTier.maxInFlightBytes)
            ) {
                bitrateTier
            } else {
                sizeTier
            }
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
                    val rb = okhttp3.Request.Builder().url(probeUrl).get()
                    if (headers != null) {
                        for ((k, v) in headers) {
                            if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                                rb.header(k, v)
                            }
                        }
                    }
                    rb.header("Range", "bytes=0-0")
                    val client = com.poixtig.kino.core.KinoHttpClient.withTimeouts(2500, 3500, 0, true)
                    client.newCall(rb.build()).execute().use { resp ->
                        val code = resp.code
                        val finalUrl = resp.request.url.toString()
                        if (!rateLimited && isQuarkRateLimitedUrl(finalUrl)) {
                            rateLimited = true
                        }
                        val cr = resp.header("Content-Range")
                        if (!cr.isNullOrBlank()) {
                            val slash = cr.lastIndexOf('/')
                            if (slash > 0 && slash + 1 < cr.length) {
                                val parsed = cr.substring(slash + 1).trim().toLongOrNull()
                                if (parsed != null && parsed > 0L) totalBytes = parsed
                            }
                        }
                        if (totalBytes <= 0L && code == 200) {
                            val cl = resp.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                            if (cl > 0L) totalBytes = cl
                        }
                    }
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

    private class SliceTask(
        val offset: Long,
        val count: Int,
        val lastProgressMs: AtomicLong,
        val job: Deferred<ByteArray?>,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val effectiveLanes = AtomicInteger(max(2, min(MAX_LANES, maxLanes)))
    private val boundedInFlightBytes: Long = max(4L * MIB, min(MAX_INFLIGHT_BYTES, maxInFlightBytes))
    private val pending = ArrayDeque<SliceTask>()
    private val completed = ConcurrentHashMap<Long, ByteArray>()
    private var progressReader: ProgressSliceReader? = null
    private var nextConsume: Long = start
    private var nextRequest: Long = start

    fun setProgressReader(pr: ProgressSliceReader?) {
        progressReader = pr
    }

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

    private fun launchSlice(startPos: Long, count: Int): SliceTask {
        val lastProgress = AtomicLong(System.currentTimeMillis())
        val progressCb = ProgressCallback { delta ->
            if (delta > 0) {
                lastProgress.set(System.currentTimeMillis())
            }
        }
        val job = scope.async {
            var attempt = 0
            var result: ByteArray? = null
            while (attempt <= MAX_SLICE_RETRIES) {
                try {
                    lastProgress.set(System.currentTimeMillis())
                    val pr = progressReader
                    val data = if (pr != null) {
                        pr.read(startPos, count, progressCb)
                    } else {
                        reader.read(startPos, count)
                    }
                    if (data != null && data.isNotEmpty()) {
                        lastProgress.set(System.currentTimeMillis())
                        result = data
                        break
                    }
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    if (isRateLimitThrowable(t)) {
                        onRateLimited(t.message ?: "HTTP 429/503")
                    }
                }
                attempt++
                if (attempt <= MAX_SLICE_RETRIES) {
                    kotlinx.coroutines.delay(if (attempt == 1) 300L else 800L)
                }
            }
            if (result != null && startPos != nextConsume && completed.size < currentMaxPending() + 2) {
                completed[startPos] = result
            }
            result
        }
        return SliceTask(startPos, count, lastProgress, job)
    }

    @Throws(IOException::class)
    fun take(offset: Long): ByteArray? {
        if (offset != nextConsume) return null
        val preDone = completed.remove(offset)
        if (preDone != null) {
            if (pending.peekFirst()?.offset == offset) {
                pending.removeFirst()
            }
            nextConsume += preDone.size
            fill()
            return preDone
        }
        fill()
        val first = pending.peekFirst() ?: return null
        return try {
            val bytes = runBlocking {
                while (true) {
                    val done = withTimeoutOrNull(500L) { first.job.await() }
                    if (done != null || first.job.isCompleted) {
                        return@runBlocking done
                    }
                    val stalledMs = System.currentTimeMillis() - first.lastProgressMs.get()
                    if (stalledMs >= STALL_TIMEOUT_MS) {
                        return@runBlocking null
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
            pending.removeFirst()
            completed.remove(offset)
            if (bytes != null) {
                nextConsume += bytes.size
                fill()
                bytes
            } else {
                // Retry only the stalled head slice once without aborting sibling lanes.
                runCatching { first.job.cancel() }
                val retryTask = launchSlice(first.offset, first.count)
                val retryBytes = runBlocking {
                    while (true) {
                        val done = withTimeoutOrNull(500L) { retryTask.job.await() }
                        if (done != null || retryTask.job.isCompleted) {
                            return@runBlocking done
                        }
                        if (System.currentTimeMillis() - retryTask.lastProgressMs.get() >= STALL_TIMEOUT_MS) {
                            return@runBlocking null
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }
                if (retryBytes != null) {
                    nextConsume += retryBytes.size
                    fill()
                    retryBytes
                } else {
                    runCatching { retryTask.job.cancel() }
                    null
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted during Kotlin range read")
        } catch (_: Throwable) {
            pending.removeFirst()
            runCatching { first.job.cancel() }
            null
        }
    }

    private fun fill() {
        val maxPending = currentMaxPending()
        while (pending.size < maxPending && nextRequest < limit) {
            val startPos = nextRequest
            val count = min(stride.toLong(), limit - startPos).toInt()
            pending.addLast(launchSlice(startPos, count))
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
            val task = pending.removeFirst()
            runCatching { task.job.cancel() }
        }
        completed.clear()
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
