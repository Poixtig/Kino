// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoHttpClient
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.Locale

/**
 * Bounded random-access HTTP Range reader for seekable progressive media previews.
 * Enforces strict byte budgets, request limits, entity validator consistency, and
 * block-aligned in-memory caching for container header/tail probing.
 */
internal class TvPreviewRangeFile @JvmOverloads constructor(
    private val url: URL,
    private val budget: Budget,
    private val playbackHeaders: Map<String, String> = emptyMap(),
) : Closeable {
    private val address: String = url.toExternalForm()
    private val pageCache: Pages
    private var windowBytes: ByteArray = ByteArray(0)
    private var windowStart: Long = 0L
    private var totalLength: Long = -1L
    private var entityValidator: String? = null
    private var requestCount: Int = 0
    private val deadlineNanos: Long = System.nanoTime() + DEADLINE_NANOS

    /** Caches the first two blocks, pinned tail blocks, and recent aligned pages. */
    internal class Pages(val address: String) {
        var validator: String? = null
        var length: Long = -1L
        var first: ByteArray? = null
        var second: ByteArray? = null
        val pinnedTail = LinkedHashMap<Long, ByteArray>(4, 0.75f, true)
        val recent = LinkedHashMap<Long, ByteArray>(10, 0.75f, true)

        fun get(at: Long): ByteArray? =
            when (at) {
                0L -> first
                BLOCK_BYTES.toLong() -> second
                else -> pinnedTail[at] ?: recent[at]
            }

        fun put(at: Long, bytes: ByteArray) {
            when {
                at == 0L -> first = bytes
                at == BLOCK_BYTES.toLong() -> second = bytes
                length > BLOCK_BYTES && at >= length - BLOCK_BYTES * 2L && at % BLOCK_BYTES == 0L -> {
                    pinnedTail[at] = bytes
                    evictOldest(pinnedTail, MAX_PINNED_TAIL_PAGES)
                }
                at % BLOCK_BYTES == 0L -> {
                    recent[at] = bytes
                    evictOldest(recent, MAX_RECENT_PAGES)
                }
            }
        }

        private fun evictOldest(map: LinkedHashMap<Long, ByteArray>, maxEntries: Int) {
            while (map.size > maxEntries) {
                val oldestKey = map.keys.firstOrNull() ?: break
                map.remove(oldestKey)
            }
        }
    }

    internal class Budget @JvmOverloads constructor(
        @JvmField val userAgent: String? = null,
        @JvmField val seekHls: Boolean = false,
        @JvmField val headers: Map<String, String> = emptyMap(),
    ) {
        @Volatile internal var available: Int = DEFAULT_BUDGET_BYTES
        @Volatile internal var cancelledFlag: Boolean = false
        private var activeCall: Call? = null
        internal var sharedPages: Pages? = null

        fun active(): Boolean = !cancelledFlag && available > 0

        fun cancelled(): Boolean = cancelledFlag

        @Synchronized
        @Throws(IOException::class)
        fun attach(call: Call) {
            if (cancelledFlag) throw IOException("Preview cancelled")
            activeCall = call
        }

        @Synchronized
        fun detach(call: Call) {
            if (activeCall === call) activeCall = null
        }

        @Synchronized
        fun cancel() {
            cancelledFlag = true
            val pending = activeCall
            activeCall = null
            if (pending != null) {
                try {
                    pending.cancel()
                } catch (_: Throwable) {
                }
            }
        }

        @Synchronized
        @Throws(IOException::class)
        fun charge(bytes: Int) {
            if (cancelledFlag || bytes > available) throw IOException("Preview budget exhausted")
            available -= bytes
        }
    }

    init {
        val shared = budget.sharedPages
        pageCache = if (shared != null && shared.address == address) shared else Pages(address)
        totalLength = pageCache.length
        entityValidator = pageCache.validator
    }

    @Throws(IOException::class)
    fun size(): Long {
        if (budget.cancelledFlag) throw IOException("Cancelled")
        if (totalLength < 0L) {
            val cachedLen = MediaDiskCache.currentInstance()?.cachedContentLength(address) ?: -1L
            if (cachedLen > 0L) {
                totalLength = cachedLen
                return totalLength
            }
            fetchBlock(0L)
        }
        return totalLength
    }

    @Throws(IOException::class)
    fun read(position: Long, dest: ByteArray, offset: Int, count: Int): Int {
        if (position < 0L || offset < 0 || count < 0 || count > dest.size - offset) {
            throw IOException("Bad range")
        }
        if (budget.cancelledFlag) throw IOException("Cancelled")
        if (count == 0) return 0
        if (totalLength >= 0L && position >= totalLength) return -1

        if (position < windowStart || position - windowStart >= windowBytes.size) {
            val alignedBase = position - (position % BLOCK_BYTES)
            val cachedPage = pageCache.get(alignedBase)
            if (cachedPage != null && position - alignedBase < cachedPage.size) {
                windowStart = alignedBase
                windowBytes = cachedPage
            } else {
                val diskHit = readFromDiskCache(position, dest, offset, count)
                if (diskHit > 0) return diskHit

                fetchBlock(if (cachedPage == null) alignedBase else position)
                if (position >= totalLength) return -1
                if (position - windowStart >= windowBytes.size) {
                    fetchBlock(position)
                }
            }
        }

        val relOffset = (position - windowStart).toInt()
        val toCopy = minOf(count, windowBytes.size - relOffset)
        System.arraycopy(windowBytes, relOffset, dest, offset, toCopy)
        return toCopy
    }

    override fun close() {
        windowBytes = ByteArray(0)
    }

    private fun readFromDiskCache(position: Long, dest: ByteArray, offset: Int, count: Int): Int {
        val diskCache = MediaDiskCache.currentInstance() ?: return 0
        val readCount = diskCache.readCachedRange(address, position, dest, offset, count)
        if (readCount > 0 && totalLength < 0L) {
            val cachedLen = diskCache.cachedContentLength(address)
            if (cachedLen > 0L) totalLength = cachedLen
        }
        return readCount
    }

    @Throws(IOException::class)
    private fun fetchBlock(startOffset: Long) {
        if (System.nanoTime() > deadlineNanos || !budget.active() || ++requestCount > MAX_REQUESTS) {
            throw IOException("Preview budget exhausted")
        }
        val maxSpan = minOf(BLOCK_BYTES, budget.available)
        var endOffset = startOffset + maxSpan - 1L
        if (totalLength >= 0L) endOffset = minOf(endOffset, totalLength - 1L)

        var targetUrl = url
        var inflightCall: Call? = null
        try {
            var response: Response? = null
            repeat(MAX_REDIRECT_HOPS) {
                val call = buildRangeCall(targetUrl, startOffset, endOffset)
                inflightCall = call
                budget.attach(call)
                val step = call.execute()
                if (step.code in REDIRECT_CODES) {
                    val location = step.header("Location")
                    step.close()
                    budget.detach(call)
                    inflightCall = null
                    if (location == null) throw IOException("Range unavailable")
                    targetUrl = URL(targetUrl, location)
                } else {
                    response = step
                    return@repeat
                }
            }
            val finalResponse = response ?: throw IOException("Range unavailable")
            finalResponse.use { resp -> consumePartialResponse(resp, startOffset, endOffset) }
        } catch (ex: NumberFormatException) {
            throw IOException("Invalid range", ex)
        } finally {
            inflightCall?.let { budget.detach(it) }
        }
    }

    @Throws(IOException::class)
    private fun consumePartialResponse(resp: Response, expectedStart: Long, requestedEnd: Long) {
        if (resp.code != 206) throw IOException("Range unavailable")
        val contentEncoding = resp.header("Content-Encoding")
        if (contentEncoding != null && !contentEncoding.equals("identity", ignoreCase = true)) {
            throw IOException("Invalid range")
        }
        val match = CONTENT_RANGE_REGEX.matchEntire(resp.header("Content-Range").orEmpty())
            ?: throw IOException("Invalid range")

        val rangeStart = match.groupValues[1].toLong()
        val rangeLast = match.groupValues[2].toLong()
        val rangeTotal = match.groupValues[3].toLong()
        if (rangeStart != expectedStart ||
            rangeLast < expectedStart ||
            rangeLast > requestedEnd ||
            rangeTotal <= rangeLast ||
            (totalLength >= 0L && totalLength != rangeTotal)
        ) {
            throw IOException("Inconsistent range")
        }

        val strongEtag = resp.header("ETag")?.takeUnless { it.startsWith("W/") }
        val nextValidator = strongEtag ?: resp.header("Last-Modified")
        if (totalLength >= 0L && entityValidator != nextValidator) {
            throw IOException("Media changed")
        }
        entityValidator = nextValidator

        val payload = ByteArray((rangeLast - rangeStart + 1L).toInt())
        budget.charge(payload.size)
        val body = resp.body ?: throw IOException("Truncated preview range")
        body.byteStream().use { stream ->
            var filled = 0
            while (filled < payload.size) {
                if (budget.cancelledFlag || System.nanoTime() > deadlineNanos) {
                    throw IOException("Preview expired")
                }
                val n = stream.read(payload, filled, payload.size - filled)
                if (n <= 0) throw IOException("Truncated preview range")
                filled += n
            }
        }

        totalLength = rangeTotal
        windowStart = expectedStart
        windowBytes = payload
        pageCache.put(expectedStart, payload)
        if (entityValidator != null) {
            pageCache.validator = entityValidator
            pageCache.length = rangeTotal
            budget.sharedPages = pageCache
        }
    }

    private fun buildRangeCall(targetUrl: URL, start: Long, end: Long): Call {
        val reqBuilder = Request.Builder().url(targetUrl.toString()).get()
        for ((name, value) in playbackHeaders) {
            if (name.lowercase(Locale.ROOT) in FORWARDED_HEADERS) {
                reqBuilder.header(name, value)
            }
        }
        reqBuilder.header("Range", "bytes=$start-$end")
        reqBuilder.header("Accept-Encoding", "identity")
        reqBuilder.header("Cache-Control", "no-cache")
        budget.userAgent?.let { reqBuilder.header("User-Agent", it) }
        entityValidator?.let { reqBuilder.header("If-Range", it) }
        val client = KinoHttpClient.withTimeouts(TIMEOUT_MS.toInt(), TIMEOUT_MS.toInt(), 0, false)
        return client.newCall(reqBuilder.build())
    }

    companion object {
        private const val BLOCK_BYTES: Int = 96 * 1024
        private const val DEFAULT_BUDGET_BYTES: Int = 8 * 1024 * 1024
        private const val DEADLINE_NANOS: Long = 3_000_000_000L
        private const val TIMEOUT_MS: Long = 2000L
        private const val MAX_REQUESTS: Int = 12
        private const val MAX_REDIRECT_HOPS: Int = 4
        private const val MAX_PINNED_TAIL_PAGES: Int = 2
        private const val MAX_RECENT_PAGES: Int = 8

        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val FORWARDED_HEADERS =
            setOf("user-agent", "referer", "origin", "authorization", "cookie", "accept")
        private val CONTENT_RANGE_REGEX =
            Regex("bytes (\\d+)-(\\d+)/(\\d+)", RegexOption.IGNORE_CASE)

        @JvmStatic
        fun isPublicFile(address: String?, headers: Map<String, String>?): Boolean {
            if (address == null) return false
            if (headers != null && headers.keys.any {
                    !it.equals("User-Agent", ignoreCase = true) &&
                        !it.equals("Accept", ignoreCase = true)
                }
            ) {
                return false
            }
            return try {
                val uri = URI.create(address)
                val path = uri.path?.lowercase(Locale.ROOT) ?: return false
                val schemeOk =
                    "http".equals(uri.scheme, ignoreCase = true) ||
                        "https".equals(uri.scheme, ignoreCase = true)
                schemeOk &&
                    uri.host != null &&
                    uri.userInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    (path.endsWith(".mp4") || path.endsWith(".m4v")) &&
                    !path.contains("/proxy/") &&
                    !path.contains("/stream/")
            } catch (_: RuntimeException) {
                false
            }
        }

        @JvmStatic
        fun isPlaybackFile(address: String?): Boolean {
            if (address == null) return false
            return try {
                val uri = URI.create(address)
                val schemeOk =
                    "http".equals(uri.scheme, ignoreCase = true) ||
                        "https".equals(uri.scheme, ignoreCase = true)
                schemeOk && uri.host != null && uri.userInfo == null && uri.rawFragment == null
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
