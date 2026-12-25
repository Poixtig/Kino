// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoHttpClient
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
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * HTTP Range lease resolution, keep-alive connection handoff, and multi-lane parallel range
 * prefetch stream extracted from [TvCloudShareResolver], backed by the shared [KinoHttpClient]
 * OkHttp3 connection pool.
 */
internal object TvCloudLeaseStream {
    private val LEASE_CLIENT: OkHttpClient by lazy {
        KinoHttpClient.withTimeouts(
            connectMs = 10_000,
            readMs = 25_000,
            callMs = 0,
            followRedirects = false,
        )
    }

    private class OpenedConn(
        val call: Call,
        val response: Response,
        val code: Int,
        val finalUrl: String,
    )

    private fun copyHeaderIfPresent(
        response: Response,
        out: MutableMap<String, String>,
        name: String,
    ) {
        val value = response.header(name)
        if (!value.isNullOrBlank()) {
            out[name] = value.trim()
        }
    }

    @Throws(IOException::class)
    private fun openLeaseConnection(
        lease: TvCloudShareResolver.StreamLease,
        rangeHeader: String?,
        activeSet: MutableSet<Call>?,
    ): OpenedConn? {
        val cached = lease.cachedResolvedUrl()
        if (cached != null) {
            try {
                val direct = openSingleUrl(lease, cached, rangeHeader, activeSet)
                if (direct != null) {
                    if (direct.code == 401 ||
                        direct.code == 403 ||
                        direct.code == 404 ||
                        direct.code == 410
                    ) {
                        lease.invalidateResolvedUrl()
                        closeQuietlyCancel(direct.call, direct.response, activeSet)
                    } else if (direct.code in 300..399) {
                        lease.invalidateResolvedUrl()
                        closeQuietlyCancel(direct.call, direct.response, activeSet)
                    } else {
                        return direct
                    }
                }
            } catch (_: IOException) {
                lease.invalidateResolvedUrl()
            }
        }
        var current = lease.upstreamUrl
        for (hop in 0 until 6) {
            val step = openSingleUrl(lease, current, rangeHeader, activeSet) ?: return null
            val code = step.code
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val loc = step.response.header("Location")
                closeQuietlyCancel(step.call, step.response, activeSet)
                if (loc.isNullOrBlank()) return null
                current = URL(URL(current), loc.trim()).toString()
                continue
            }
            if (code in 200..299) {
                lease.cacheResolvedUrl(current)
            }
            return step
        }
        return null
    }

    @Throws(IOException::class)
    private fun openSingleUrl(
        lease: TvCloudShareResolver.StreamLease,
        targetUrl: String,
        rangeHeader: String?,
        activeSet: MutableSet<Call>?,
    ): OpenedConn {
        val url = URL(targetUrl)
        val rb = Request.Builder().url(targetUrl).get()
        val host = url.host?.lowercase(Locale.ROOT) ?: ""
        val allowCookie =
            lease.cookieDomainSuffix.isNotEmpty() && host.endsWith(lease.cookieDomainSuffix)
        for ((k, v) in lease.headers) {
            if ("cookie".equals(k, ignoreCase = true) && !allowCookie) continue
            if (k.isNotEmpty()) rb.header(k, v)
        }
        rb.header("Accept-Encoding", "identity")
        if (!rangeHeader.isNullOrBlank()) {
            rb.header("Range", rangeHeader.trim())
        }
        val call = LEASE_CLIENT.newCall(rb.build())
        if (activeSet != null) {
            synchronized(activeSet) {
                activeSet.add(call)
            }
        }
        return try {
            val response = call.execute()
            OpenedConn(call, response, response.code, targetUrl)
        } catch (err: IOException) {
            closeQuietlyCancel(call, null, activeSet)
            throw err
        }
    }

    private fun closeQuietlyCancel(
        call: Call?,
        response: Response?,
        activeSet: MutableSet<Call>?,
    ) {
        if (call != null && activeSet != null) {
            synchronized(activeSet) {
                activeSet.remove(call)
            }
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
        var rawRange: String? = null
        if (requestHeaders != null) {
            rawRange = requestHeaders["range"] ?: requestHeaders["Range"]
        }
        val hasRange = !rawRange.isNullOrBlank()
        val clientRange = if (hasRange) TvCloudShareResolver.parseClientRange(rawRange) else null
        val reqStart = clientRange?.get(0) ?: 0L
        val reqEnd = clientRange?.get(1) ?: -1L
        val eligibleParallelProbe =
            (!hasRange || clientRange != null) &&
                (reqEnd < 0 || (reqEnd - reqStart + 1L) >= TvCloudShareResolver.parallelMinSpanBytes)

        val upstreamRange =
            if (eligibleParallelProbe) {
                "bytes=$reqStart-${reqStart + TvCloudShareResolver.PARALLEL_SLICE_BYTES - 1L}"
            } else if (hasRange) {
                rawRange!!.trim()
            } else {
                null
            }

        val opened = openLeaseConnection(lease, upstreamRange, null) ?: return null
        val response = opened.response
        val code = opened.code
        val body = response.body
        if (body == null) {
            closeQuietlyCancel(opened.call, response, null)
            return arrayOf(code, "application/octet-stream", ByteArray(0))
        }
        val rawStream = body.byteStream()
        var mime = response.header("Content-Type")
        if (mime.isNullOrBlank()) mime = "application/octet-stream"

        if (eligibleParallelProbe && code == 206) {
            val cr = TvCloudShareResolver.parseContentRange(response.header("Content-Range"))
            if (cr != null && cr[0] == reqStart && cr[2] > 0) {
                val total = cr[2]
                val firstEnd = cr[1]
                val clientEnd = if (reqEnd >= 0) min(reqEnd, total - 1L) else total - 1L
                if (reqStart > clientEnd) {
                    closeQuietlyCancel(opened.call, response, null)
                    val errHeaders = LinkedHashMap<String, String>()
                    errHeaders["Content-Range"] = "bytes */$total"
                    return arrayOf(416, "application/octet-stream", ByteArray(0), errHeaders)
                }
                val clientLen = clientEnd - reqStart + 1L
                val responseCode = if (hasRange) 206 else 200
                val respHeaders = LinkedHashMap<String, String>()
                respHeaders["Content-Length"] = clientLen.toString()
                respHeaders["Accept-Ranges"] = "bytes"
                if (hasRange) {
                    respHeaders["Content-Range"] = "bytes $reqStart-$clientEnd/$total"
                }
                copyHeaderIfPresent(response, respHeaders, "ETag")

                if (firstEnd >= clientEnd) {
                    val bounded: InputStream = KeepAliveStream(rawStream, opened.call, response, clientLen)
                    return arrayOf(responseCode, mime, bounded, respHeaders)
                }
                val lanes =
                    if (total >= TvCloudShareResolver.parallelMinFileBytes &&
                        clientLen >= TvCloudShareResolver.parallelMinSpanBytes
                    ) {
                        TvCloudShareResolver.PARALLEL_LANES
                    } else {
                        1
                    }
                val parallel: InputStream =
                    ParallelRangeInputStream(
                        lease,
                        opened.call,
                        response,
                        rawStream,
                        reqStart,
                        firstEnd,
                        clientEnd,
                        total,
                        lanes,
                    )
                return arrayOf(responseCode, mime, parallel, respHeaders)
            }
        }

        val respHeaders = LinkedHashMap<String, String>()
        copyHeaderIfPresent(response, respHeaders, "Content-Length")
        copyHeaderIfPresent(response, respHeaders, "Content-Range")
        copyHeaderIfPresent(response, respHeaders, "Accept-Ranges")
        copyHeaderIfPresent(response, respHeaders, "ETag")
        var declaredLen = -1L
        val cl = respHeaders["Content-Length"]
        if (cl != null) {
            try {
                declaredLen = cl.toLong()
            } catch (_: NumberFormatException) {
            }
        }
        return arrayOf(code, mime, KeepAliveStream(rawStream, opened.call, response, declaredLen), respHeaders)
    }

    /**
     * Preserves OkHttp's connection pool when a stream is read completely to EOF, and cancels
     * promptly if the consumer closes early (e.g. player seek/exit).
     */
    private class KeepAliveStream(
        input: InputStream,
        private val call: Call,
        private val response: Response,
        private val expectedBytes: Long,
    ) : FilterInputStream(input) {
        private var readBytes: Long = 0L
        private var reachedEof: Boolean = false
        private var closed: Boolean = false

        @Throws(IOException::class)
        override fun read(): Int {
            if (expectedBytes >= 0 && readBytes >= expectedBytes) {
                reachedEof = true
                return -1
            }
            val b = super.read()
            if (b < 0) {
                reachedEof = true
            } else {
                readBytes++
                if (expectedBytes >= 0 && readBytes >= expectedBytes) reachedEof = true
            }
            return b
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            var want = len
            if (expectedBytes >= 0) {
                val rem = expectedBytes - readBytes
                if (rem <= 0) {
                    reachedEof = true
                    return -1
                }
                if (want > rem) want = rem.toInt()
            }
            val n = super.read(b, off, want)
            if (n < 0) {
                reachedEof = true
            } else {
                readBytes += n
                if (expectedBytes >= 0 && readBytes >= expectedBytes) reachedEof = true
            }
            return n
        }

        @Throws(IOException::class)
        override fun close() {
            if (closed) return
            closed = true
            if (!reachedEof) {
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
     * Bounded multi-lane parallel range prefetcher for cloud-drive streams (Quark/UC).
     *
     * Streams the already-opened initial slice immediately while prefetching up to [lanes]
     * concurrent 512 KiB slices ahead (bounded to 3 MiB in-flight RAM at 6 lanes). Cancels all
     * active calls promptly on [close].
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
        private val lanes: Int = max(1, min(TvCloudShareResolver.PARALLEL_LANES, lanes))
        private val closed = AtomicBoolean(false)
        private val activeCalls = HashSet<Call>()
        private val queue = ArrayDeque<Future<ByteArray>>()
        private val oneByte = ByteArray(1)

        private var firstCall: Call? = firstCall
        private var firstResponse: Response? = firstResponse
        private var firstStream: InputStream? = firstStream
        private var firstRemaining: Long = (firstEnd - firstStart) + 1L
        private var nextPrefetchStart: Long = firstEnd + 1L

        private var currentBuf: ByteArray? = null
        private var currentPos: Int = 0
        private var cursor: Long = firstStart

        init {
            synchronized(activeCalls) {
                activeCalls.add(firstCall)
            }
            fillPrefetchWindow()
        }

        private fun fillPrefetchWindow() {
            while (!closed.get() && queue.size < lanes && nextPrefetchStart <= finalEnd) {
                val sliceStart = nextPrefetchStart
                val sliceEnd =
                    min(finalEnd, sliceStart + TvCloudShareResolver.PARALLEL_SLICE_BYTES - 1L)
                nextPrefetchStart = sliceEnd + 1L
                try {
                    queue.addLast(
                        TvCloudShareResolver.PREFETCH_POOL.submit<ByteArray> {
                            fetchSlice(sliceStart, sliceEnd)
                        },
                    )
                } catch (_: Throwable) {
                    nextPrefetchStart = sliceStart
                    break
                }
            }
        }

        @Throws(IOException::class)
        private fun fetchSlice(sliceStart: Long, sliceEnd: Long): ByteArray {
            val expected = (sliceEnd - sliceStart + 1L).toInt()
            val buf = ByteArray(expected)
            var filled = 0
            var retries = 0
            while (filled < expected) {
                if (closed.get() || Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Cloud range prefetch cancelled")
                }
                if (lease.guard != null && !lease.guard.isCurrent()) {
                    throw IOException("Cloud lease invalidated")
                }
                val reqFrom = sliceStart + filled
                val rangeHeader = "bytes=$reqFrom-$sliceEnd"
                var opened: OpenedConn? = null
                var reachedChunkEof = false
                try {
                    opened = openLeaseConnection(lease, rangeHeader, activeCalls)
                        ?: throw IOException("Cloud range open failed")
                    val code = opened.code
                    if (code != 206 && !(code == 200 && reqFrom == 0L)) {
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
                    var chunkLen = expected - filled
                    if (cr != null) {
                        if (cr[0] != reqFrom || cr[2] != totalLength) {
                            throw IOException("Cloud range mismatch")
                        }
                        chunkLen = min(chunkLen.toLong(), cr[1] - cr[0] + 1L).toInt()
                    }
                    var got = 0
                    val body = opened.response.body ?: throw IOException("Empty cloud range body")
                    body.byteStream().use { input ->
                        while (got < chunkLen) {
                            if (closed.get() || Thread.currentThread().isInterrupted) {
                                throw InterruptedIOException("Cloud range cancelled")
                            }
                            val n = input.read(buf, filled + got, chunkLen - got)
                            if (n < 0) break
                            got += n
                        }
                        if (got == chunkLen) {
                            reachedChunkEof = true
                        }
                    }
                    if (got <= 0) {
                        throw IOException("Empty cloud range response")
                    }
                    filled += got
                    synchronized(activeCalls) {
                        activeCalls.remove(opened.call)
                    }
                    if (!reachedChunkEof) {
                        closeQuietlyCancel(opened.call, opened.response, activeCalls)
                    } else {
                        try {
                            opened.response.close()
                        } catch (_: Throwable) {
                        }
                    }
                } catch (err: IOException) {
                    if (opened != null) {
                        closeQuietlyCancel(opened.call, opened.response, activeCalls)
                    }
                    if (closed.get() || Thread.currentThread().isInterrupted) {
                        throw InterruptedIOException("Cloud range cancelled")
                    }
                    if (++retries <= 2) {
                        lease.invalidateResolvedUrl()
                        continue
                    }
                    throw err
                }
            }
            return buf
        }

        @Throws(IOException::class)
        override fun read(): Int {
            val n = read(oneByte, 0, 1)
            return if (n < 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (closed.get()) return -1
            if (cursor > finalEnd) return -1

            val fs = firstStream
            if (fs != null) {
                if (firstRemaining > 0) {
                    val want = min(len.toLong(), firstRemaining).toInt()
                    val n = fs.read(b, off, want)
                    if (n > 0) {
                        firstRemaining -= n
                        cursor += n
                        if (firstRemaining <= 0) finishFirstStream(true)
                        return n
                    }
                    if (n < 0) {
                        val missingStart = cursor
                        finishFirstStream(false)
                        if (missingStart < nextPrefetchStart) {
                            val gap = fetchSlice(missingStart, nextPrefetchStart - 1L)
                            currentBuf = gap
                            currentPos = 0
                        }
                    }
                } else {
                    finishFirstStream(true)
                }
            }

            while (currentBuf == null || currentPos >= currentBuf!!.size) {
                if (cursor > finalEnd || closed.get()) return -1
                fillPrefetchWindow()
                val next = queue.pollFirst() ?: return -1
                fillPrefetchWindow()
                try {
                    currentBuf = next.get()
                    currentPos = 0
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Cloud range interrupted")
                } catch (e: ExecutionException) {
                    val cause = e.cause
                    if (cause is IOException) throw cause
                    throw IOException("Cloud range prefetch failed", cause)
                }
            }

            val buf = currentBuf!!
            val avail = buf.size - currentPos
            val copy = min(min(len, avail).toLong(), (finalEnd - cursor) + 1L).toInt()
            System.arraycopy(buf, currentPos, b, off, copy)
            currentPos += copy
            cursor += copy
            if (currentPos >= buf.size) {
                currentBuf = null
                currentPos = 0
            }
            return copy
        }

        private fun finishFirstStream(normalEof: Boolean) {
            val s = firstStream
            val c = firstCall
            val r = firstResponse
            firstStream = null
            firstCall = null
            firstResponse = null
            if (c != null) {
                synchronized(activeCalls) {
                    activeCalls.remove(c)
                }
            }
            if (!normalEof && c != null) {
                try {
                    c.cancel()
                } catch (_: Throwable) {
                }
            }
            if (s != null) {
                try {
                    s.close()
                } catch (_: Throwable) {
                }
            }
            if (r != null) {
                try {
                    r.close()
                } catch (_: Throwable) {
                }
            }
        }

        @Throws(IOException::class)
        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            for (f in queue) {
                f.cancel(true)
            }
            queue.clear()
            currentBuf = null
            finishFirstStream(firstRemaining <= 0)
            val toClose: List<Call>
            synchronized(activeCalls) {
                toClose = ArrayList(activeCalls)
                activeCalls.clear()
            }
            for (c in toClose) {
                try {
                    c.cancel()
                } catch (_: Throwable) {
                }
            }
        }
    }
}
