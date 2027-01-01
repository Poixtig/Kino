// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoHttpClient
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.URL
import java.util.ArrayDeque
import java.util.ArrayList
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/**
 * Cloud-drive HTTP Range lease resolver with OkHttp3 keep-alive handoff and bounded multi-lane
 * parallel range prefetching.
 */
internal object TvCloudLeaseStream {
    private const val MAX_REDIRECT_HOPS = 6
    private const val MAX_SLICE_RETRIES = 2

    private val LEASE_CLIENT: OkHttpClient by lazy {
        KinoHttpClient.withTimeouts(
            connectMs = 10_000,
            readMs = 25_000,
            callMs = 0,
            followRedirects = false,
        )
    }

    private data class OpenedConn(
        val call: Call,
        val response: Response,
        val code: Int,
        val finalUrl: String,
    )

    @JvmStatic
    @Throws(IOException::class)
    fun resolveLease(
        leaseId: String?,
        requestHeaders: Map<String, String>?,
    ): Array<Any>? {
        if (leaseId.isNullOrEmpty()) return null
        val lease = TvCloudShareResolver.LEASES[leaseId] ?: return null
        if (System.currentTimeMillis() > lease.expiresAtMs ||
            (lease.guard != null && !lease.guard.isCurrent())
        ) {
            TvCloudShareResolver.LEASES.remove(leaseId)
            return null
        }

        val rawRange = requestHeaders?.let { it["range"] ?: it["Range"] }
        val hasRange = !rawRange.isNullOrBlank()
        val parsedRange = if (hasRange) TvCloudShareResolver.parseClientRange(rawRange) else null
        val reqStart = parsedRange?.get(0) ?: 0L
        val reqEnd = parsedRange?.get(1) ?: -1L

        val canParallelProbe =
            (!hasRange || parsedRange != null) &&
                (reqEnd < 0L || (reqEnd - reqStart + 1L) >= TvCloudShareResolver.parallelMinSpanBytes)

        val upstreamRange =
            when {
                canParallelProbe ->
                    "bytes=$reqStart-${reqStart + TvCloudShareResolver.PARALLEL_SLICE_BYTES - 1L}"
                hasRange -> rawRange?.trim()
                else -> null
            }

        val opened = openWithRedirects(lease, upstreamRange, null) ?: return null
        val response = opened.response
        val code = opened.code
        val body = response.body
        if (body == null) {
            cancelAndClose(opened.call, response, null)
            return arrayOf(code, "application/octet-stream", ByteArray(0))
        }

        val rawStream = body.byteStream()
        val mime = response.header("Content-Type")?.takeIf { it.isNotBlank() }
            ?: "application/octet-stream"

        if (canParallelProbe && code == 206) {
            val cr = TvCloudShareResolver.parseContentRange(response.header("Content-Range"))
            if (cr != null && cr[0] == reqStart && cr[2] > 0L) {
                val totalLen = cr[2]
                val firstSliceEnd = cr[1]
                val clientEnd = if (reqEnd >= 0L) min(reqEnd, totalLen - 1L) else totalLen - 1L
                if (reqStart > clientEnd) {
                    cancelAndClose(opened.call, response, null)
                    val errHeaders = LinkedHashMap<String, String>()
                    errHeaders["Content-Range"] = "bytes */$totalLen"
                    return arrayOf(416, "application/octet-stream", ByteArray(0), errHeaders)
                }
                val clientLen = clientEnd - reqStart + 1L
                val status = if (hasRange) 206 else 200
                val headersOut = LinkedHashMap<String, String>()
                headersOut["Content-Length"] = clientLen.toString()
                headersOut["Accept-Ranges"] = "bytes"
                if (hasRange) {
                    headersOut["Content-Range"] = "bytes $reqStart-$clientEnd/$totalLen"
                }
                copyHeader(response, headersOut, "ETag")

                if (firstSliceEnd >= clientEnd) {
                    val singleStream: InputStream =
                        KeepAliveStream(rawStream, opened.call, response, clientLen)
                    return arrayOf(status, mime, singleStream, headersOut)
                }

                val lanes =
                    if (totalLen >= TvCloudShareResolver.parallelMinFileBytes &&
                        clientLen >= TvCloudShareResolver.parallelMinSpanBytes
                    ) {
                        TvCloudShareResolver.PARALLEL_LANES
                    } else {
                        1
                    }
                val parallelStream: InputStream =
                    ParallelRangeInputStream(
                        lease = lease,
                        firstCall = opened.call,
                        firstResponse = response,
                        firstStream = rawStream,
                        firstStart = reqStart,
                        firstEnd = firstSliceEnd,
                        finalEnd = clientEnd,
                        totalLength = totalLen,
                        lanes = lanes,
                    )
                return arrayOf(status, mime, parallelStream, headersOut)
            }
        }

        val headersOut = LinkedHashMap<String, String>()
        copyHeader(response, headersOut, "Content-Length")
        copyHeader(response, headersOut, "Content-Range")
        copyHeader(response, headersOut, "Accept-Ranges")
        copyHeader(response, headersOut, "ETag")
        val declaredLen = headersOut["Content-Length"]?.toLongOrNull() ?: -1L
        return arrayOf(
            code,
            mime,
            KeepAliveStream(rawStream, opened.call, response, declaredLen),
            headersOut,
        )
    }

    private fun copyHeader(
        response: Response,
        target: MutableMap<String, String>,
        name: String,
    ) {
        val value = response.header(name)?.trim()
        if (!value.isNullOrEmpty()) target[name] = value
    }

    @Throws(IOException::class)
    private fun openWithRedirects(
        lease: TvCloudShareResolver.StreamLease,
        rangeHeader: String?,
        activeCalls: MutableSet<Call>?,
    ): OpenedConn? {
        val cachedUrl = lease.cachedResolvedUrl()
        if (cachedUrl != null) {
            try {
                val direct = executeRequest(lease, cachedUrl, rangeHeader, activeCalls)
                val status = direct.code
                val expiredOrRedirect =
                    status == 401 || status == 403 || status == 404 || status == 410 ||
                        status in 300..399
                if (expiredOrRedirect) {
                    lease.invalidateResolvedUrl()
                    cancelAndClose(direct.call, direct.response, activeCalls)
                } else {
                    return direct
                }
            } catch (_: IOException) {
                lease.invalidateResolvedUrl()
            }
        }

        var currentUrl = lease.upstreamUrl
        repeat(MAX_REDIRECT_HOPS) {
            val step = executeRequest(lease, currentUrl, rangeHeader, activeCalls)
            val code = step.code
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = step.response.header("Location")?.trim()
                cancelAndClose(step.call, step.response, activeCalls)
                if (location.isNullOrEmpty()) return null
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                if (code in 200..299) {
                    lease.cacheResolvedUrl(currentUrl)
                }
                return step
            }
        }
        return null
    }

    @Throws(IOException::class)
    private fun executeRequest(
        lease: TvCloudShareResolver.StreamLease,
        targetUrl: String,
        rangeHeader: String?,
        activeCalls: MutableSet<Call>?,
    ): OpenedConn {
        val parsedUrl = URL(targetUrl)
        val host = parsedUrl.host?.lowercase(Locale.ROOT) ?: ""
        val permitCookie =
            lease.cookieDomainSuffix.isNotEmpty() && host.endsWith(lease.cookieDomainSuffix)

        val builder = Request.Builder().url(targetUrl).get()
        for ((key, value) in lease.headers) {
            if (key.equals("cookie", ignoreCase = true) && !permitCookie) continue
            if (key.isNotEmpty()) builder.header(key, value)
        }
        builder.header("Accept-Encoding", "identity")
        if (!rangeHeader.isNullOrBlank()) {
            builder.header("Range", rangeHeader.trim())
        }

        val call = LEASE_CLIENT.newCall(builder.build())
        if (activeCalls != null) {
            synchronized(activeCalls) { activeCalls.add(call) }
        }
        return try {
            val resp = call.execute()
            OpenedConn(call, resp, resp.code, targetUrl)
        } catch (err: IOException) {
            cancelAndClose(call, null, activeCalls)
            throw err
        }
    }

    private fun cancelAndClose(
        call: Call?,
        response: Response?,
        activeCalls: MutableSet<Call>?,
    ) {
        if (call != null && activeCalls != null) {
            synchronized(activeCalls) { activeCalls.remove(call) }
        }
        try {
            call?.cancel()
        } catch (_: Throwable) {
        }
        try {
            response?.close()
        } catch (_: Throwable) {
        }
    }

    /**
     * Releases OkHttp connections back to the pool on normal EOF and cancels immediately when
     * closed early during seek or teardown.
     */
    private class KeepAliveStream(
        input: InputStream,
        private val call: Call,
        private val response: Response,
        private val expectedBytes: Long,
    ) : FilterInputStream(input) {
        private var consumed = 0L
        private var finished = false
        private var closed = false

        @Throws(IOException::class)
        override fun read(): Int {
            if (expectedBytes >= 0L && consumed >= expectedBytes) {
                finished = true
                return -1
            }
            val b = super.read()
            if (b < 0) {
                finished = true
            } else {
                consumed++
                if (expectedBytes >= 0L && consumed >= expectedBytes) finished = true
            }
            return b
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var targetLen = len
            if (expectedBytes >= 0L) {
                val rem = expectedBytes - consumed
                if (rem <= 0L) {
                    finished = true
                    return -1
                }
                if (targetLen > rem) targetLen = rem.toInt()
            }
            val n = super.read(b, off, targetLen)
            if (n < 0) {
                finished = true
            } else {
                consumed += n
                if (expectedBytes >= 0L && consumed >= expectedBytes) finished = true
            }
            return n
        }

        @Throws(IOException::class)
        override fun close() {
            if (closed) return
            closed = true
            if (!finished) {
                try {
                    call.cancel()
                } catch (_: Throwable) {
                }
            }
            try {
                super.close()
            } finally {
                try {
                    response.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Bounded multi-lane range prefetcher for cloud-drive playback.
     */
    private class ParallelRangeInputStream(
        private val lease: TvCloudShareResolver.StreamLease,
        firstCall: Call,
        firstResponse: Response,
        firstStream: InputStream,
        firstStart: Long,
        firstEnd: Long,
        private val finalEnd: Long,
        private val totalLength: Long,
        lanes: Int,
    ) : InputStream() {
        private val laneCount = max(1, min(TvCloudShareResolver.PARALLEL_LANES, lanes))
        private val closed = AtomicBoolean(false)
        private val activeCalls = HashSet<Call>()
        private val pendingSlices = ArrayDeque<Future<ByteArray>>()
        private val singleByte = ByteArray(1)

        private var initialCall: Call? = firstCall
        private var initialResponse: Response? = firstResponse
        private var initialStream: InputStream? = firstStream
        private var initialRemaining: Long = (firstEnd - firstStart) + 1L
        private var nextPrefetchOffset: Long = firstEnd + 1L

        private var currentSlice: ByteArray? = null
        private var slicePos: Int = 0
        private var streamCursor: Long = firstStart

        init {
            synchronized(activeCalls) { activeCalls.add(firstCall) }
            refillWindow()
        }

        private fun refillWindow() {
            while (!closed.get() &&
                pendingSlices.size < laneCount &&
                nextPrefetchOffset <= finalEnd
            ) {
                val start = nextPrefetchOffset
                val end = min(finalEnd, start + TvCloudShareResolver.PARALLEL_SLICE_BYTES - 1L)
                nextPrefetchOffset = end + 1L
                try {
                    pendingSlices.addLast(
                        TvCloudShareResolver.PREFETCH_POOL.submit<ByteArray> {
                            downloadSlice(start, end)
                        },
                    )
                } catch (_: Throwable) {
                    nextPrefetchOffset = start
                    break
                }
            }
        }

        @Throws(IOException::class)
        private fun downloadSlice(sliceStart: Long, sliceEnd: Long): ByteArray {
            val expectedLen = (sliceEnd - sliceStart + 1L).toInt()
            val out = ByteArray(expectedLen)
            var filled = 0
            var retries = 0

            while (filled < expectedLen) {
                if (closed.get() || Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Cloud range prefetch cancelled")
                }
                if (lease.guard != null && !lease.guard.isCurrent()) {
                    throw IOException("Cloud lease invalidated")
                }
                val from = sliceStart + filled
                val rangeHeader = "bytes=$from-$sliceEnd"
                var opened: OpenedConn? = null
                var completeChunk = false
                try {
                    opened = openWithRedirects(lease, rangeHeader, activeCalls)
                        ?: throw IOException("Cloud range open failed")
                    val code = opened.code
                    if (code != 206 && !(code == 200 && from == 0L)) {
                        throw IOException("Cloud range HTTP $code")
                    }
                    val cr =
                        if (code == 206) {
                            TvCloudShareResolver.parseContentRange(
                                opened.response.header("Content-Range"),
                            )
                        } else {
                            null
                        }
                    var want = expectedLen - filled
                    if (cr != null) {
                        if (cr[0] != from || cr[2] != totalLength) {
                            throw IOException("Cloud range mismatch")
                        }
                        want = min(want.toLong(), cr[1] - cr[0] + 1L).toInt()
                    }
                    val body = opened.response.body ?: throw IOException("Empty cloud range body")
                    var received = 0
                    body.byteStream().use { stream ->
                        while (received < want) {
                            if (closed.get() || Thread.currentThread().isInterrupted) {
                                throw InterruptedIOException("Cloud range cancelled")
                            }
                            val n = stream.read(out, filled + received, want - received)
                            if (n < 0) break
                            received += n
                        }
                        completeChunk = received == want
                    }
                    if (received <= 0) throw IOException("Empty cloud range response")
                    filled += received
                    synchronized(activeCalls) { activeCalls.remove(opened.call) }
                    if (!completeChunk) {
                        cancelAndClose(opened.call, opened.response, activeCalls)
                    } else {
                        try {
                            opened.response.close()
                        } catch (_: Throwable) {
                        }
                    }
                } catch (err: IOException) {
                    if (opened != null) {
                        cancelAndClose(opened.call, opened.response, activeCalls)
                    }
                    if (closed.get() || Thread.currentThread().isInterrupted) {
                        throw InterruptedIOException("Cloud range cancelled")
                    }
                    if (++retries <= MAX_SLICE_RETRIES) {
                        lease.invalidateResolvedUrl()
                        continue
                    }
                    throw err
                }
            }
            return out
        }

        @Throws(IOException::class)
        override fun read(): Int {
            val n = read(singleByte, 0, 1)
            return if (n < 0) -1 else (singleByte[0].toInt() and 0xFF)
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (closed.get() || streamCursor > finalEnd) return -1

            val first = initialStream
            if (first != null) {
                if (initialRemaining > 0L) {
                    val want = min(len.toLong(), initialRemaining).toInt()
                    val n = first.read(b, off, want)
                    if (n > 0) {
                        initialRemaining -= n
                        streamCursor += n
                        if (initialRemaining <= 0L) releaseInitialStream(true)
                        return n
                    }
                    if (n < 0) {
                        val gapStart = streamCursor
                        releaseInitialStream(false)
                        if (gapStart < nextPrefetchOffset) {
                            currentSlice = downloadSlice(gapStart, nextPrefetchOffset - 1L)
                            slicePos = 0
                        }
                    }
                } else {
                    releaseInitialStream(true)
                }
            }

            while (currentSlice == null || slicePos >= (currentSlice?.size ?: 0)) {
                if (streamCursor > finalEnd || closed.get()) return -1
                refillWindow()
                val future = pendingSlices.pollFirst() ?: return -1
                refillWindow()
                try {
                    currentSlice = future.get()
                    slicePos = 0
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Cloud range interrupted")
                } catch (err: ExecutionException) {
                    val cause = err.cause
                    if (cause is IOException) throw cause
                    throw IOException("Cloud range prefetch failed", cause)
                }
            }

            val buf = currentSlice ?: return -1
            val available = buf.size - slicePos
            val toCopy = min(min(len, available).toLong(), (finalEnd - streamCursor) + 1L).toInt()
            System.arraycopy(buf, slicePos, b, off, toCopy)
            slicePos += toCopy
            streamCursor += toCopy
            if (slicePos >= buf.size) {
                currentSlice = null
                slicePos = 0
            }
            return toCopy
        }

        private fun releaseInitialStream(normalEof: Boolean) {
            val stream = initialStream
            val call = initialCall
            val resp = initialResponse
            initialStream = null
            initialCall = null
            initialResponse = null
            if (call != null) {
                synchronized(activeCalls) { activeCalls.remove(call) }
                if (!normalEof) {
                    try {
                        call.cancel()
                    } catch (_: Throwable) {
                    }
                }
            }
            try {
                stream?.close()
            } catch (_: Throwable) {
            }
            try {
                resp?.close()
            } catch (_: Throwable) {
            }
        }

        @Throws(IOException::class)
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            for (future in pendingSlices) {
                future.cancel(true)
            }
            pendingSlices.clear()
            currentSlice = null
            releaseInitialStream(initialRemaining <= 0L)
            val remainingCalls: List<Call>
            synchronized(activeCalls) {
                remainingCalls = ArrayList(activeCalls)
                activeCalls.clear()
            }
            for (call in remainingCalls) {
                try {
                    call.cancel()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
