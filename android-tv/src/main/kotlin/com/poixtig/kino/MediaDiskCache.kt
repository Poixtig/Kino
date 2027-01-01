// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoExecutors
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.poixtig.kino.core.KinoDiskCachePolicy
import com.poixtig.kino.core.NetdiskResolveCache
import com.poixtig.kino.media.KinoPlaybackStageTracker
import com.poixtig.kino.media.KinoTransportMode
import com.poixtig.kino.media.NetdiskRangeReadAhead
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Persistent 2 MiB block-aligned HTTP Range disk cache for direct VOD streams.
 *
 * Stores blocks on disk under `<cacheDir>/media-cache-v2/<sha256>/b_<index>.bin` with bounded
 * LRU eviction, full HTTP 206 Range serving, and automatic 416 non-Range fallback for upstream
 * servers that reject partial requests.
 */
class MediaDiskCache(
    private val rootDir: File?,
    maxBytes: Long
) {
    private class InflightSlice(
        val start: Long,
        val len: Int,
        val future: Future<ByteArray?>,
        val doneSignal: Any
    )

    class SessionDiagSnapshot internal constructor(
        @JvmField val sid: String,
        @JvmField val provider: String,
        @JvmField val modeCode: String,
        @JvmField val bitrateKbps: Long,
        @JvmField val rateBytesPerSec: Long,
        @JvmField val host: String,
        @JvmField val sliceBytes: Int,
        @JvmField val lanes: Int,
        @JvmField val ttfbMs: Long,
        @JvmField val retries: Int,
        @JvmField val cacheHitPercent: Int
    )

    class Session(
        @JvmField val id: String,
        url: String,
        headers: Map<String, String>?,
        @JvmField val cacheKey: String
    ) {
        @Volatile
        @JvmField
        var url: String = url

        @Volatile
        @JvmField
        var headers: Map<String, String> = if (headers == null) {
            Collections.emptyMap()
        } else {
            Collections.unmodifiableMap(LinkedHashMap(headers))
        }

        @Volatile
        @JvmField
        var fallbackUrl: String? = null

        @Volatile
        @JvmField
        var fallbackHeaders: Map<String, String>? = null

        @Volatile
        @JvmField
        var fallbackToProxy = false

        @Volatile
        @JvmField
        var directVerified = false

        @JvmField
        val deliveredCloudSlices = AtomicInteger(0)

        @JvmField
        val quark: Boolean

        @JvmField
        val baidu: Boolean

        @JvmField
        val uc: Boolean

        @Volatile
        @JvmField
        var cancelled = false

        @JvmField
        val activeCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap())

        @Volatile
        @JvmField
        var knownContentLength = -1L

        @Volatile
        @JvmField
        var modeController: KinoTransportMode.ModeController? = null

        @JvmField
        val rateEstimator = KinoTransportMode.RateEstimator(5_000L)

        @Volatile
        @JvmField
        var lastModeEvalMs = 0L

        @Volatile
        @JvmField
        var lastEvalRetryCount = 0

        @Volatile
        @JvmField
        var lastLoggedMode: String? = null

        @Volatile
        @JvmField
        var lastLoggedTier: String? = null

        @Volatile
        @JvmField
        var bitrateBps = 0L

        @JvmField
        val retryCount = AtomicInteger(0)

        @JvmField
        val cacheHits = AtomicInteger(0)

        @JvmField
        val cacheMisses = AtomicInteger(0)

        init {
            var isQuark = matchHost(url, "quark.cn")
            var isBaidu = matchHost(url, "baidupcs.com") || matchHost(url, "pcs.baidu.com")
            var isUc = matchHost(url, "uc.cn")
            for ((k, hv) in this.headers) {
                if ("Referer".equals(k, ignoreCase = true) || "Origin".equals(k, ignoreCase = true)) {
                    isQuark = isQuark || matchHost(hv, "quark.cn")
                    isBaidu = isBaidu || matchHost(hv, "baidupcs.com") || matchHost(hv, "pcs.baidu.com")
                    isUc = isUc || matchHost(hv, "uc.cn")
                }
            }
            this.quark = isQuark
            this.baidu = isBaidu
            this.uc = isUc
        }

        fun providerName(): String = when {
            quark -> "quark"
            uc -> "uc"
            baidu -> "baidu"
            else -> "direct"
        }

        fun isMajorNetdisk(): Boolean = !fallbackToProxy && (quark || baidu || uc)

        companion object {
            @JvmStatic
            fun matchHost(value: String?, suffix: String?): Boolean {
                if (value == null || suffix == null) return false
                return try {
                    val host = URI(value).host ?: return false
                    val lower = host.lowercase(Locale.ROOT)
                    lower == suffix || lower.endsWith(".$suffix")
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    class RateLimitedException(message: String) : IOException(message)

    class Meta {
        @JvmField
        var contentLength = -1L

        @JvmField
        var contentType = "application/octet-stream"

        @JvmField
        var rangeSupported = true

        @JvmField
        var cappedRanges = false
    }

    class UpstreamCall(
        @JvmField val call: Call,
        @JvmField val response: Response,
        @JvmField val cancelHook: Runnable
    ) : Closeable {
        @Volatile
        @JvmField
        var ownerSession: Session? = null

        fun bindSession(s: Session?): UpstreamCall {
            ownerSession = s
            if (s != null) {
                if (s.cancelled) {
                    try {
                        call.cancel()
                    } catch (_: Throwable) {
                    }
                } else {
                    s.activeCalls.add(call)
                }
            }
            return this
        }

        override fun close() {
            ownerSession?.activeCalls?.remove(call)
            RequestScope.offCancel(cancelHook)
            try {
                response.close()
            } catch (_: Throwable) {
            }
        }
    }

    @field:Volatile
    var maxBytes: Long = Math.max(0L, maxBytes)
        set(value) {
            field = Math.max(0L, value)
        }

    private val sessions: MutableMap<String, Session> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Session>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Session>?): Boolean {
                return size > MAX_SESSIONS
            }
        }
    )

    private val pendingBlocks = ConcurrentHashMap<String, ByteArray>()
    private val pendingWritePermits = Semaphore(if (is32BitProcess()) 4 else MAX_PENDING_BLOCKS)
    private val clearGeneration = AtomicLong(0L)
    private val diskWriteExecutor = createDiskWriteExecutor()

    init {
        if (this.rootDir != null && !this.rootDir.exists()) {
            this.rootDir.mkdirs()
        }
    }

    fun cachedContentLength(url: String?): Long {
        if (url == null || rootDir == null) return -1L
        val entryDir = File(rootDir, cacheKeyFor(url))
        if (!entryDir.isDirectory) return -1L
        val meta = loadMeta(entryDir)
        return if (meta != null && meta.contentLength > 0) meta.contentLength else -1L
    }

    fun readCachedRange(
        url: String?,
        position: Long,
        dest: ByteArray,
        offset: Int,
        count: Int
    ): Int {
        if (url == null || rootDir == null || position < 0 || count <= 0) return -1
        val entryDir = File(rootDir, cacheKeyFor(url))
        if (!entryDir.isDirectory) return -1
        val meta = loadMeta(entryDir)
        if (meta == null || meta.contentLength <= 0 || position >= meta.contentLength) return -1
        val blockIndex = position / BLOCK_SIZE.toLong()
        return try {
            val block = readCachedBlock(entryDir, blockIndex, meta.contentLength) ?: return -1
            val blockOffset = (position - blockIndex * BLOCK_SIZE.toLong()).toInt()
            if (blockOffset < 0 || blockOffset >= block.size) return -1
            val n = Math.min(count, block.size - blockOffset)
            System.arraycopy(block, blockOffset, dest, offset, n)
            n
        } catch (_: IOException) {
            -1
        }
    }

    @JvmOverloads
    fun register(
        url: String,
        headers: Map<String, String>?,
        fallbackUrl: String? = null,
        fallbackHeaders: Map<String, String>? = null
    ): String {
        LocalProxy.diskCacheRouteHandler =
            LocalProxy.RouteHandler { path, method, _, reqHeaders, out ->
                handleRoute(path, method, reqHeaders, out)
            }
        val sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
        val key = cacheKeyFor(url)
        val session = Session(sid, url, headers, key)
        if (!fallbackUrl.isNullOrBlank()) {
            session.fallbackUrl = fallbackUrl.trim()
            session.fallbackHeaders = if (fallbackHeaders == null) {
                Collections.emptyMap()
            } else {
                Collections.unmodifiableMap(LinkedHashMap(fallbackHeaders))
            }
        }
        sessions[sid] = session
        val tok = ProxyAddress.token
        val sb = StringBuilder(ProxyAddress.base()).append("/kcache/").append(sid)
        if (!tok.isNullOrEmpty()) {
            sb.append("?_kino_token=").append(tok)
        }
        return sb.toString()
    }

    fun getSession(sid: String?): Session? = if (sid == null) null else sessions[sid]

    fun cancelSessionByUrl(kcacheUrl: String?) {
        val sid = extractSid(kcacheUrl) ?: return
        val s = sessions.remove(sid)
        if (s != null) {
            s.cancelled = true
            for (c in s.activeCalls) {
                try {
                    c.cancel()
                } catch (_: Throwable) {
                }
            }
            s.activeCalls.clear()
        }
    }

    fun configureBitrate(kcacheUrl: String?, bitrateBps: Long) {
        if (bitrateBps <= 0L) return
        val sid = extractSid(kcacheUrl) ?: return
        val s = sessions[sid]
        if (s != null) {
            s.bitrateBps = bitrateBps
            s.modeController = KinoTransportMode.ModeController(bitrateBps, transportModePref)
        }
    }

    fun snapshotSessionDiag(sid: String?): SessionDiagSnapshot? {
        if (sid == null) return null
        return KinoMediaDiskCacheSupport.snapshotSessionDiag(
            getSession(sid),
            totalUpstreamBytes(),
            is32BitProcess()
        )
    }

    fun currentTransportMode(sid: String?): KinoTransportMode.TransportMode {
        val s = getSession(sid)
        return s?.modeController?.currentMode() ?: KinoTransportMode.TransportMode.STEADY
    }

    fun sessionContentLength(sid: String?): Long {
        val s = getSession(sid) ?: return -1L
        if (s.knownContentLength > 0L) return s.knownContentLength
        if (rootDir == null) return -1L
        val m = loadMeta(File(rootDir, s.cacheKey))
        return if (m != null && m.contentLength > 0L) m.contentLength else -1L
    }

    /**
     * Single-connection sequential disk prefetcher used by NetdiskAheadPrefetcher (P1-1).
     * Skips already-cached 2 MiB blocks, writes missing full blocks to disk without holding heap,
     * and throws RateLimitedException on HTTP 429/503 without degrading main playback lanes.
     */
    @Throws(IOException::class)
    fun prefetchRange(sid: String?, fromByte: Long, toByteInclusive: Long, sliceBytes: Int) {
        if (maxBytes <= 0L || rootDir == null) return
        val session = getSession(sid)
        if (session == null || session.cancelled || session.fallbackToProxy) return
        val entryDir = File(rootDir, session.cacheKey)
        val meta = loadMeta(entryDir)
        if (meta == null || meta.contentLength <= 0L || !meta.rangeSupported) return
        KinoMediaDiskCacheSupport.prefetchRange(
            this, session, entryDir, meta, fromByte, toByteInclusive, sliceBytes
        )
    }

    @Throws(IOException::class)
    fun handle(
        path: String?,
        method: String?,
        requestHeaders: Map<String, String>?,
        out: OutputStream
    ): Boolean {
        if (path == null || !path.startsWith("/kcache/")) {
            LocalProxy.simple(out, 404, "Not found")
            return false
        }
        var sid = path.substring("/kcache/".length)
        val slash = sid.indexOf('/')
        if (slash >= 0) sid = sid.substring(0, slash)
        val session = getSession(sid)
        if (session == null) {
            LocalProxy.simple(out, 404, "Cache session expired")
            return false
        }
        val rangeHeader = requestHeaders?.get("range")
        return serveSession(session, method, rangeHeader, out)
    }

    @Throws(IOException::class)
    fun serveSession(
        session: Session,
        method: String?,
        rangeHeader: String?,
        out: OutputStream
    ): Boolean {
        val entryDir = File(rootDir, session.cacheKey)
        if (!entryDir.exists()) entryDir.mkdirs()

        val meta = loadMeta(entryDir)
            ?: return serveCold(session, entryDir, method, rangeHeader, out)
        return serveWithMeta(session, entryDir, method, rangeHeader, out, meta, null, -1L)
    }

    @Throws(IOException::class)
    private fun serveWithMeta(
        session: Session,
        entryDir: File,
        method: String?,
        rangeHeader: String?,
        out: OutputStream,
        meta: Meta?,
        initial: UpstreamCall?,
        initialEnd: Long
    ): Boolean {
        touchMeta(entryDir)

        if (meta == null || meta.contentLength <= 0 || !meta.rangeSupported) {
            return passthroughStream(session, method, rangeHeader, out)
        }

        val total = meta.contentLength
        session.knownContentLength = total
        var start = 0L
        var end = total - 1L
        var isPartial = false
        if (!rangeHeader.isNullOrBlank()) {
            val parsed = parseRangeHeader(rangeHeader, total)
            if (parsed == null) {
                val resp = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    "Content-Range: bytes */$total\r\n" +
                    "Connection: close\r\nContent-Length: 0\r\n\r\n"
                out.write(resp.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
                return false
            }
            start = parsed[0]
            end = parsed[1]
            isPartial = true
        }

        val length = (end - start) + 1L
        val head = StringBuilder("HTTP/1.1 ")
            .append(if (isPartial) "206 Partial Content" else "200 OK")
            .append("\r\nConnection: close\r\nAccept-Ranges: bytes\r\nContent-Type: ")
            .append(if (LocalProxy.safe(meta.contentType)) meta.contentType else "application/octet-stream")
            .append("\r\nContent-Length: ")
            .append(length)
            .append("\r\n")
        if (isPartial) {
            head.append("Content-Range: bytes ")
                .append(start)
                .append('-')
                .append(end)
                .append('/')
                .append(total)
                .append("\r\n")
        }
        head.append("\r\n")
        out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
        if ("HEAD" == method) {
            out.flush()
            return false
        }

        var pos = start
        if (initial != null) {
            // The metadata and the first bytes belong to the same validated 206 response.
            // Feed the player as bytes arrive; the normal block writer keeps completed blocks.
            val initialBody = initial.response.body
            if (initialBody == null) {
                initial.close()
                throw IOException("Empty initial media body")
            }
            pos = pumpUpstreamAndCacheBlocks(
                entryDir,
                meta,
                initialBody.byteStream(),
                0L,
                start,
                end,
                initialEnd / BLOCK_SIZE,
                initialEnd,
                out
            )
            initial.close()
            if (pos <= start) throw IOException("Empty initial media range")
        }
        while (pos <= end) {
            val blockIndex = pos / BLOCK_SIZE
            val offsetInBlock = (pos % BLOCK_SIZE).toInt()
            val cached = readCachedBlock(entryDir, blockIndex, total)
            if (cached != null) {
                session.cacheHits.incrementAndGet()
                if (offsetInBlock >= cached.size) break
                val available = cached.size - offsetInBlock
                val toWrite = Math.min(available.toLong(), (end - pos) + 1L).toInt()
                out.write(cached, offsetInBlock, toWrite)
                pos += toWrite
                if (pos > end) {
                    out.flush()
                }
                continue
            }
            session.cacheMisses.incrementAndGet()
            // Bound filesystem lookups before the first byte; use a 128 MiB sliding span for
            // major netdisks to eliminate the every-16-MiB batch-drain stall on 100+ Mbps Remuxes.
            val maxSpanBlocks = if (session.isMajorNetdisk() && !meta.cappedRanges) {
                CLOUD_SLIDING_MAX_BLOCKS
            } else {
                7L
            }
            val endBlock = Math.min(end / BLOCK_SIZE.toLong(), blockIndex + maxSpanBlocks)
            var lastMissBlock = blockIndex
            while (lastMissBlock + 1L <= endBlock && !hasCachedBlock(entryDir, lastMissBlock + 1L)) {
                lastMissBlock++
            }
            val advancedTo = streamContiguousMiss(
                session, entryDir, meta, pos, end, blockIndex, lastMissBlock, out
            )
            if (advancedTo <= pos) break
            pos = advancedTo
        }
        out.flush()
        scheduleTrimAsync()
        return false
    }

    private fun scheduleTrimAsync() {
        val key = rootDir?.absolutePath ?: "media-disk-cache"
        KinoDiskCachePolicy.scheduleTrim(key) { trimIfNeeded() }
    }

    fun hasCachedBlock(entryDir: File, blockIndex: Long): Boolean {
        if (pendingBlocks.containsKey(pendingBlockKey(entryDir, blockIndex))) return true
        val blockFile = File(entryDir, "b_$blockIndex.bin")
        return blockFile.isFile && blockFile.length() > 0
    }

    @Throws(IOException::class)
    private fun readCachedBlock(entryDir: File, blockIndex: Long, total: Long): ByteArray? {
        val expected = Math.min(BLOCK_SIZE.toLong(), total - blockIndex * BLOCK_SIZE.toLong())
        val pending = pendingBlocks[pendingBlockKey(entryDir, blockIndex)]
        if (pending != null && pending.size.toLong() == expected) {
            return pending
        }
        val blockFile = File(entryDir, "b_$blockIndex.bin")
        if (expected > 0 && blockFile.length() == expected) {
            return try {
                val bytes = readFile(blockFile)
                if (bytes.size.toLong() == expected) bytes else null
            } catch (_: FileNotFoundException) {
                null
            }
        }
        return null
    }

    fun enqueueBlockWrite(entryDir: File, blockIndex: Long, data: ByteArray?) {
        if (maxBytes <= 0 || data == null || data.isEmpty()) return
        val key = pendingBlockKey(entryDir, blockIndex)
        if (pendingBlocks.containsKey(key)) return
        // Best-effort non-blocking disk cache enqueue: never stall video delivery waiting for slow TV flash.
        if (!pendingWritePermits.tryAcquire()) return
        if (pendingBlocks.putIfAbsent(key, data) != null) {
            pendingWritePermits.release()
            return
        }
        val target = File(entryDir, "b_$blockIndex.bin")
        val enqueuedGen = clearGeneration.get()
        try {
            diskWriteExecutor.execute {
                try {
                    if (clearGeneration.get() != enqueuedGen) return@execute
                    writeAtomically(target, data)
                    touchMeta(entryDir)
                    if ((blockIndex and 15L) == 0L) scheduleTrimAsync()
                } catch (_: Throwable) {
                } finally {
                    pendingBlocks.remove(key, data)
                    pendingWritePermits.release()
                }
            }
        } catch (_: Throwable) {
            pendingBlocks.remove(key, data)
            pendingWritePermits.release()
        }
    }

    @Throws(IOException::class)
    private fun streamContiguousMiss(
        session: Session,
        entryDir: File,
        meta: Meta,
        startPos: Long,
        endPos: Long,
        firstMissBlock: Long,
        lastMissBlock: Long,
        out: OutputStream
    ): Long {
        val missStart = if (meta.cappedRanges) startPos else firstMissBlock * BLOCK_SIZE.toLong()
        val fullAlignEnd = Math.min(meta.contentLength - 1L, (lastMissBlock + 1L) * BLOCK_SIZE.toLong() - 1L)
        if (missStart > fullAlignEnd) return startPos
        val windowEnd = Math.min(fullAlignEnd, endPos)
        val isTailMetadataProbe = meta.contentLength > 16L * 1024L * 1024L &&
            missStart >= meta.contentLength - 8L * 1024L * 1024L
        if (session.isMajorNetdisk() &&
            !meta.cappedRanges &&
            !isTailMetadataProbe &&
            meta.rangeSupported &&
            meta.contentLength >= CLOUD_MIN_FILE_BYTES &&
            (windowEnd - startPos + 1L) >= CLOUD_MIN_SPAN_BYTES
        ) {
            return streamCloudParallelMiss(
                session, entryDir, meta, startPos, endPos, windowEnd, lastMissBlock, out
            )
        }
        val tryParallel = !session.fallbackToProxy &&
            !meta.cappedRanges &&
            !isTailMetadataProbe &&
            meta.rangeSupported &&
            meta.contentLength >= PARALLEL_MIN_FILE_BYTES &&
            (windowEnd - missStart + 1L) >= 2L * PARALLEL_SLICE_BYTES.toLong()
        var alignEnd = if (tryParallel) {
            Math.min(fullAlignEnd, missStart + PARALLEL_SLICE_BYTES.toLong() - 1L)
        } else {
            fullAlignEnd
        }
        var parallelSlice = 0
        val rangeSpec = if (alignEnd == meta.contentLength - 1L) {
            "bytes=$missStart-"
        } else {
            "bytes=$missStart-$alignEnd"
        }

        openUpstreamCall(session, rangeSpec).use { up ->
            val code = up.response.code
            if (code == 416) {
                up.close()
                return streamMissWithoutRange(
                    session, entryDir, meta, startPos, endPos, missStart, fullAlignEnd, out
                )
            }
            if (code != 206 && code != 200) {
                throw IOException("Upstream block HTTP $code")
            }
            val body = up.response.body ?: throw IOException("Upstream empty body")
            if (code == 206) {
                val cr = LocalProxy.parseContentRange(up.response.header("Content-Range"))
                if (cr != null && cr[0] != missStart) {
                    throw IOException("Upstream Content-Range mismatch: expected $missStart got ${cr[0]}")
                }
                if (cr != null && cr[1] < alignEnd) {
                    if (cr[1] < cr[0]) throw IOException("Invalid upstream range")
                    meta.cappedRanges = true
                    if (cr[1] < startPos) {
                        // The origin capped this aligned response before the requested offset.
                        // Retry once at the exact client position; a matching range now covers it.
                        up.close()
                        return streamContiguousMiss(
                            session, entryDir, meta, startPos, endPos, firstMissBlock, lastMissBlock, out
                        )
                    }
                    alignEnd = cr[1]
                }
                if (cr != null && cr[2] == meta.contentLength) {
                    val size = cr[1] - cr[0] + 1
                    if (!session.fallbackToProxy &&
                        (tryParallel || meta.cappedRanges || session.isMajorNetdisk()) &&
                        QuarkRangeReadAhead.suitableSlice(cr[2], size)
                    ) {
                        parallelSlice = size.toInt()
                    }
                }
            } else {
                if (missStart > 2L * 1024L * 1024L) {
                    throw IOException("Upstream ignored Range for offset $missStart")
                }
                skipExact(body.byteStream(), missStart)
            }
            var pos = pumpUpstreamAndCacheBlocks(
                entryDir, meta, body.byteStream(), missStart, startPos, endPos, lastMissBlock, alignEnd, out
            )
            if (parallelSlice == 0 || pos != alignEnd + 1 || pos > windowEnd) return pos
            val etag = up.response.header("ETag")
            up.close()
            val cacheTier = NetdiskRangeReadAhead.resolveTier(meta.contentLength)
            if (cacheTier.name != session.lastLoggedTier) {
                session.lastLoggedTier = cacheTier.name
                AppLog.i(
                    "RateTier",
                    "kcache tier=${cacheTier.name}" +
                        " size=${NetdiskRangeReadAhead.formatBytesGiB(meta.contentLength)}" +
                        " lanes=${cacheTier.lanes}" +
                        " window=${cacheTier.maxInFlightBytes / (1024L * 1024L)}MiB"
                )
            }
            QuarkRangeReadAhead(
                pos,
                windowEnd + 1,
                parallelSlice,
                cacheTier.lanes,
                cacheTier.maxInFlightBytes
            ) { offset, count ->
                readQuarkRange(session, meta.contentLength, etag, offset, count)
            }.use { ahead ->
                while (pos <= windowEnd) {
                    val bytes = ahead.take(pos) ?: break
                    pos = pumpUpstreamAndCacheBlocks(
                        entryDir,
                        meta,
                        ByteArrayInputStream(bytes),
                        pos,
                        pos,
                        endPos,
                        lastMissBlock,
                        pos + bytes.size - 1,
                        out
                    )
                }
            }
            return pos
        }
    }

    @Throws(IOException::class)
    private fun streamCloudParallelMiss(
        session: Session,
        entryDir: File,
        meta: Meta,
        startPos: Long,
        endPos: Long,
        windowEnd: Long,
        lastMissBlock: Long,
        out: OutputStream
    ): Long {
        if (session.modeController == null &&
            transportModePref == KinoTransportMode.PREF_AUTO &&
            session.isMajorNetdisk() &&
            meta.contentLength >= AUTO_BURST_MIN_FILE_BYTES
        ) {
            session.modeController = KinoTransportMode.ModeController(48_000_000L, transportModePref)
        }
        var activeMode = session.modeController?.currentMode() ?: KinoTransportMode.TransportMode.STEADY
        val abi32 = is32BitProcess()
        val initLanes = KinoTransportMode.resolveEffectiveLanes(
            activeMode, meta.contentLength, session.bitrateBps, abi32
        )
        val initSlice = KinoTransportMode.resolveEffectiveSliceBytes(
            activeMode, meta.contentLength, session.bitrateBps
        )
        if (activeMode.code != session.lastLoggedMode) {
            session.lastLoggedMode = activeMode.code
            AppLog.i(
                "RateTier",
                "kcache mode=${activeMode.code}" +
                    " lanes=$initLanes" +
                    " slice=$initSlice" +
                    " window=${initLanes.toLong() * initSlice.toLong()}" +
                    " size=${NetdiskRangeReadAhead.formatBytesGiB(meta.contentLength)}"
            )
        }
        val inflight = ArrayDeque<InflightSlice>()
        var nextLaunch = startPos
        var pos = startPos
        try {
            while (pos <= windowEnd) {
                RequestScope.checkCurrent()
                if (session.cancelled) {
                    throw InterruptedIOException("kcache session cancelled")
                }
                val ctrl = session.modeController
                if (ctrl != null) {
                    val synced = ctrl.currentMode()
                    if (synced != activeMode) {
                        activeMode = synced
                        session.lastLoggedMode = activeMode.code
                    }
                }
                val nowMs = SystemClock.elapsedRealtime()
                session.rateEstimator.sample(nowMs, totalUpstreamBytes())
                if (ctrl != null && nowMs - session.lastModeEvalMs >= 5_000L) {
                    session.lastModeEvalMs = nowMs
                    val rateBps = session.rateEstimator.bytesPerSec(nowMs)
                    val curRetries = session.retryCount.get()
                    val recentRetries = Math.max(0, curRetries - session.lastEvalRetryCount)
                    session.lastEvalRetryCount = curRetries
                    val nextMode = ctrl.evaluate(nowMs, rateBps, recentRetries)
                    if (nextMode != activeMode) {
                        val prevCode = activeMode.code
                        activeMode = nextMode
                        session.lastLoggedMode = activeMode.code
                        val effLanes = KinoTransportMode.resolveEffectiveLanes(
                            activeMode, meta.contentLength, session.bitrateBps, abi32
                        )
                        val effSliceK = KinoTransportMode.resolveEffectiveSliceBytes(
                            activeMode, meta.contentLength, session.bitrateBps
                        ) / 1024
                        AppLog.i(
                            "PlaybackRoute",
                            "modeSwitch sid=${session.id} $prevCode->${activeMode.code}" +
                                " lanes=$effLanes slice=${effSliceK}K rate=${rateBps / 1024L}KBps" +
                                " retries=$recentRetries reason=${ctrl.lastSwitchReason()}"
                        )
                        if (activeMode == KinoTransportMode.TransportMode.RESCUE) {
                            KinoPlaybackStageTracker.setStage("当前网盘线路较慢，已自动切入稳健预载模式…")
                        }
                    }
                }
                val fullLanes = KinoTransportMode.resolveEffectiveLanes(
                    activeMode, meta.contentLength, session.bitrateBps, abi32
                )
                val deliveredSoFar = session.deliveredCloudSlices.get()
                val targetLanes = when (deliveredSoFar) {
                    0 -> Math.min(fullLanes, 2)
                    1 -> Math.min(fullLanes, 6)
                    else -> fullLanes
                }
                val targetSlice = KinoTransportMode.resolveEffectiveSliceBytes(
                    activeMode, meta.contentLength, session.bitrateBps
                )
                while (inflight.size < targetLanes && nextLaunch <= windowEnd) {
                    val sliceStart = nextLaunch
                    val sliceLen = Math.min(targetSlice.toLong(), windowEnd - sliceStart + 1L).toInt()
                    nextLaunch += sliceLen
                    try {
                        val doneSignal = Any()
                        val fut = object : FutureTask<ByteArray?>({
                            readCloudSliceWithRetry(session, meta.contentLength, sliceStart, sliceLen)
                        }) {
                            override fun done() {
                                synchronized(doneSignal) {
                                    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
                                    (doneSignal as Object).notifyAll()
                                }
                            }
                        }
                        CLOUD_POOL.execute(fut)
                        inflight.addLast(InflightSlice(sliceStart, sliceLen, fut, doneSignal))
                    } catch (_: RejectedExecutionException) {
                        nextLaunch -= sliceLen
                        break
                    }
                }
                val head = inflight.pollFirst() ?: break
                val bytes = awaitCloudSliceWithHedge(session, meta.contentLength, head)
                if (bytes == null || bytes.isEmpty()) {
                    // Cancel remaining parallel slices and fall back to a single-lane Range
                    // request from the exact failed offset so seeks never suffer silent EOF.
                    while (inflight.isNotEmpty()) {
                        inflight.pollFirst()?.future?.cancel(true)
                    }
                    val fallbackEnd = Math.min(windowEnd, endPos)
                    val fallbackRange = if (fallbackEnd >= meta.contentLength - 1L) {
                        "bytes=$pos-"
                    } else {
                        "bytes=$pos-$fallbackEnd"
                    }
                    for (fbTry in 0 until 2) {
                        openUpstreamCall(session, fallbackRange).use { up ->
                            val fbCode = up.response.code
                            val warmFallback = session.fallbackUrl
                            if (fbCode >= 400 && fbCode != 416 &&
                                !session.directVerified && warmFallback != null
                            ) {
                                AppLog.w(
                                    "PlaybackRoute",
                                    "kcache warm direct HTTP $fbCode; falling back to proxy URL"
                                )
                                session.url = warmFallback
                                session.headers = session.fallbackHeaders ?: Collections.emptyMap()
                                session.fallbackToProxy = true
                                session.fallbackUrl = null
                                session.fallbackHeaders = null
                                return@use
                            }
                            val fbBody = up.response.body
                            if ((fbCode == 206 || fbCode == 200) && fbBody != null) {
                                session.directVerified = true
                                session.fallbackUrl = null
                                session.fallbackHeaders = null
                                var fbAlignEnd = fallbackEnd
                                if (fbCode == 206) {
                                    val fbCr = LocalProxy.parseContentRange(up.response.header("Content-Range"))
                                    if (fbCr != null) {
                                        if (fbCr[0] != pos || fbCr[1] < pos) {
                                            throw IOException(
                                                "Cloud fallback Content-Range mismatch at $pos: got ${fbCr[0]}-${fbCr[1]}"
                                            )
                                        }
                                        fbAlignEnd = Math.min(fallbackEnd, fbCr[1])
                                    }
                                } else if (pos > 0L) {
                                    skipExact(fbBody.byteStream(), pos)
                                }
                                pos = pumpUpstreamAndCacheBlocks(
                                    entryDir, meta, fbBody.byteStream(), pos, pos, endPos, lastMissBlock, fbAlignEnd, out
                                )
                            } else {
                                throw IOException("Cloud slice fallback HTTP $fbCode at $pos")
                            }
                            return@streamCloudParallelMiss pos
                        }
                    }
                    break
                }
                if ((pos % BLOCK_SIZE.toLong()) == 0L &&
                    (bytes.size == BLOCK_SIZE || pos + bytes.size.toLong() == meta.contentLength) &&
                    pos + bytes.size.toLong() - 1L <= endPos
                ) {
                    out.write(bytes, 0, bytes.size)
                    enqueueBlockWrite(entryDir, pos / BLOCK_SIZE.toLong(), bytes)
                    pos += bytes.size
                } else {
                    pos = pumpUpstreamAndCacheBlocks(
                        entryDir,
                        meta,
                        ByteArrayInputStream(bytes),
                        pos,
                        pos,
                        endPos,
                        lastMissBlock,
                        pos + bytes.size - 1L,
                        out
                    )
                }
                session.deliveredCloudSlices.incrementAndGet()
            }
            return pos
        } finally {
            while (inflight.isNotEmpty()) {
                inflight.pollFirst()?.future?.cancel(true)
            }
        }
    }

    @Throws(IOException::class)
    private fun streamMissWithoutRange(
        session: Session,
        entryDir: File,
        meta: Meta,
        startPos: Long,
        endPos: Long,
        missStart: Long,
        alignEnd: Long,
        out: OutputStream
    ): Long {
        if (missStart > 2L * 1024L * 1024L) {
            throw IOException("Upstream rejected Range for tail offset $missStart")
        }
        openUpstreamCall(session, null).use { retry ->
            val code = retry.response.code
            if (code < 200 || code >= 300) {
                throw IOException("Upstream fallback HTTP $code")
            }
            val body = retry.response.body ?: throw IOException("Upstream fallback empty body")
            val input = body.byteStream()
            skipExact(input, missStart)
            return pumpUpstreamAndCacheBlocks(
                entryDir, meta, input, missStart, startPos, endPos, alignEnd / BLOCK_SIZE.toLong(), alignEnd, out
            )
        }
    }

    @Throws(IOException::class)
    private fun pumpUpstreamAndCacheBlocks(
        entryDir: File,
        meta: Meta,
        input: InputStream,
        initialStreamPos: Long,
        clientPos: Long,
        endPos: Long,
        lastMissBlock: Long,
        alignEnd: Long,
        out: OutputStream
    ): Long {
        var streamPos = initialStreamPos
        var curPos = clientPos
        var curBlockIdx = streamPos / BLOCK_SIZE.toLong()
        val leadingPartial = (streamPos % BLOCK_SIZE.toLong()).toInt()
        var skipCacheBytes = if (leadingPartial == 0) 0 else BLOCK_SIZE - leadingPartial
        if (skipCacheBytes > 0) curBlockIdx++
        var blockFilled = 0
        var blockBuf: ByteArray? = null
        val ioBuf = ByteArray(STREAM_CHUNK_SIZE)
        var firstFlushed = false
        val drainPartialFinalBlock = alignEnd > endPos && (alignEnd - endPos) <= BLOCK_SIZE.toLong()
        while (true) {
            RequestScope.checkCurrent()
            val n = input.read(ioBuf)
            if (n < 0) break
            if (n == 0) continue
            if (input !is ByteArrayInputStream) {
                recordUpstreamBytes(n)
            }

            val chunkStart = streamPos
            val chunkEnd = streamPos + n.toLong() - 1L
            if (curPos <= endPos && chunkEnd >= curPos) {
                val srcOff = Math.max(0L, curPos - chunkStart).toInt()
                val sendEnd = Math.min(endPos, chunkEnd)
                val sendLen = (sendEnd - curPos + 1L).toInt()
                if (sendLen > 0) {
                    out.write(ioBuf, srcOff, sendLen)
                    curPos += sendLen
                    if (!firstFlushed) {
                        out.flush()
                        firstFlushed = true
                    }
                }
            }

            if (maxBytes > 0) {
                // A range-limited origin may resume inside a block. Its missing prefix must
                // never be written as zeroes into a later cached read.
                var off = Math.min(skipCacheBytes, n)
                skipCacheBytes -= off
                while (off < n) {
                    if (blockBuf == null) {
                        val blockStart = curBlockIdx * BLOCK_SIZE.toLong()
                        val targetLen = Math.min(BLOCK_SIZE.toLong(), meta.contentLength - blockStart).toInt()
                        if (targetLen <= 0 || blockStart + targetLen - 1L > alignEnd) break
                        blockBuf = ByteArray(targetLen)
                        blockFilled = 0
                    }
                    val copy = Math.min(n - off, blockBuf.size - blockFilled)
                    System.arraycopy(ioBuf, off, blockBuf, blockFilled, copy)
                    blockFilled += copy
                    off += copy
                    if (blockFilled == blockBuf.size) {
                        enqueueBlockWrite(entryDir, curBlockIdx, blockBuf)
                        blockBuf = null
                        curBlockIdx++
                        blockFilled = 0
                    }
                }
            }
            streamPos += n

            if (curPos > endPos) {
                out.flush()
                if (!drainPartialFinalBlock || streamPos > alignEnd || curBlockIdx > lastMissBlock) {
                    break
                }
            }
        }
        return curPos
    }

    @Throws(IOException::class)
    private fun serveCold(
        session: Session,
        entryDir: File,
        method: String?,
        rangeHeader: String?,
        out: OutputStream
    ): Boolean {
        val initialEnd = initialRangeEnd(method, rangeHeader)
        var requestedEnd = Math.max(BLOCK_SIZE - 1L, initialEnd)
        val probeCap = if (session.isMajorNetdisk()) {
            COLD_NETDISK_PROBE_BYTES.toLong() - 1L
        } else {
            CLOUD_SLICE.toLong() - 1L
        }
        requestedEnd = Math.min(requestedEnd, probeCap)
        val meta = Meta()
        var handoffUp: UpstreamCall? = null
        var handoffEnd = -1L
        while (true) {
            var up: UpstreamCall? = null
            var transferred = false
            try {
                up = openUpstreamCall(session, "bytes=0-$requestedEnd")
                val resp = up.response
                val code = resp.code
                val httpFallback = session.fallbackUrl
                if (code >= 400 && code != 416 && httpFallback != null) {
                    AppLog.w("PlaybackRoute", "kcache direct HTTP $code; falling back to proxy URL")
                    session.url = httpFallback
                    session.headers = session.fallbackHeaders ?: Collections.emptyMap()
                    session.fallbackToProxy = true
                    session.fallbackUrl = null
                    session.fallbackHeaders = null
                    continue
                }
                if ((code == 400 || code == 413 || code == 416) && requestedEnd > BLOCK_SIZE - 1L) {
                    // Some servers only accept a smaller initial Range.
                    requestedEnd = BLOCK_SIZE - 1L
                    continue
                }
                val ct = resp.header("Content-Type")
                if (!ct.isNullOrBlank()) meta.contentType = ct.trim()
                val body = resp.body
                if (code == 206 && body != null) {
                    val cr = LocalProxy.parseContentRange(resp.header("Content-Range"))
                    if (cr != null && cr[2] > 0) {
                        if (cr[0] != 0L) throw IOException("Unexpected upstream probe offset")
                        val expectedEnd = Math.min(requestedEnd, cr[2] - 1)
                        val length = body.contentLength()
                        if (cr[1] > expectedEnd || (length >= 0 && length != cr[1] + 1)) {
                            throw IOException("Inconsistent upstream probe range")
                        }
                        // Direct URL succeeded with valid HTTP 206; clear proxy fallback so a
                        // later downstream ExoPlayer socket close/seek never triggers fallback.
                        session.directVerified = true
                        session.fallbackUrl = null
                        session.fallbackHeaders = null
                        meta.contentLength = cr[2]
                        meta.rangeSupported = true
                        meta.cappedRanges = cr[1] < expectedEnd
                        if (initialEnd >= 0 && length >= 0) {
                            saveMeta(entryDir, meta)
                            handoffUp = up
                            handoffEnd = cr[1]
                            transferred = true
                            break
                        }
                        val firstSize = Math.min(BLOCK_SIZE.toLong(), meta.contentLength).toInt()
                        val firstBlock = readExactUpTo(body.byteStream(), firstSize)
                        if (maxBytes > 0 && firstBlock.size == firstSize) {
                            writeAtomically(File(entryDir, "b_0.bin"), firstBlock)
                        }
                        saveMeta(entryDir, meta)
                    }
                } else if (code == 200 && body != null) {
                    session.directVerified = true
                    session.fallbackUrl = null
                    session.fallbackHeaders = null
                    val len = parseOkHttpContentLength(resp)
                    meta.contentLength = len
                    meta.rangeSupported = "bytes".equals(resp.header("Accept-Ranges"), ignoreCase = true)
                    if (len > 0 && len <= BLOCK_SIZE) {
                        val whole = readExactUpTo(body.byteStream(), len.toInt())
                        meta.contentLength = whole.size.toLong()
                        meta.rangeSupported = true
                        if (maxBytes > 0 && whole.isNotEmpty()) {
                            writeAtomically(File(entryDir, "b_0.bin"), whole)
                        }
                        saveMeta(entryDir, meta)
                    }
                } else if (code == 416) {
                    meta.rangeSupported = false
                }
                break
            } catch (directErr: IOException) {
                val ioFallback = session.fallbackUrl
                if (!session.cancelled && ioFallback != null) {
                    AppLog.w(
                        "PlaybackRoute",
                        "kcache direct IO error (${directErr.javaClass.simpleName}); falling back to proxy URL"
                    )
                    session.url = ioFallback
                    session.headers = session.fallbackHeaders ?: Collections.emptyMap()
                    session.fallbackToProxy = true
                    session.fallbackUrl = null
                    session.fallbackHeaders = null
                    continue
                }
                throw directErr
            } finally {
                if (up != null && !transferred) {
                    up.close()
                }
            }
        }
        if (handoffUp != null) {
            handoffUp.use { up ->
                return serveWithMeta(session, entryDir, method, rangeHeader, out, meta, up, handoffEnd)
            }
        }
        return serveWithMeta(session, entryDir, method, rangeHeader, out, meta, null, -1L)
    }

    @Throws(IOException::class)
    private fun passthroughStream(
        session: Session,
        method: String?,
        rangeHeader: String?,
        out: OutputStream
    ): Boolean = KinoMediaDiskCacheSupport.passthroughStream(session, method ?: "GET", rangeHeader, out)

    @Synchronized
    fun trimIfNeeded() {
        MediaCacheDiskStore.trimIfNeeded(rootDir, maxBytes)
    }

    @Synchronized
    fun clear() {
        clearGeneration.incrementAndGet()
        pendingBlocks.clear()
        MediaCacheDiskStore.clear(rootDir)
    }

    fun totalCachedBytes(): Long = MediaCacheDiskStore.directoryBytes(rootDir)

    companion object {
        const val BLOCK_SIZE = 2 * 1024 * 1024
        private const val STREAM_CHUNK_SIZE = 64 * 1024
        private const val PARALLEL_SLICE_BYTES = 2 * 1024 * 1024
        private const val PARALLEL_MIN_FILE_BYTES = 32L * 1024L * 1024L
        private const val CLOUD_SLICE = 512 * 1024
        private const val CLOUD_SLIDING_MAX_BLOCKS = 63L
        private const val CLOUD_HEDGE_TIMEOUT_MS = 1_200L
        private const val CLOUD_HEDGE_MAX_WAIT_MS = 12_000L
        private const val COLD_NETDISK_PROBE_BYTES = 64 * 1024
        private const val AUTO_BURST_MIN_FILE_BYTES = 15L * 1024L * 1024L * 1024L
        private const val CLOUD_MIN_FILE_BYTES = 16L * 1024L * 1024L
        private const val CLOUD_MIN_SPAN_BYTES = 1024L * 1024L
        private const val MAX_PENDING_BLOCKS = 8
        private const val MAX_SESSIONS = 64

        @Volatile
        private var sharedCloudParallelClient: OkHttpClient? = null
        private val CLOUD_THREAD_SEQ = AtomicInteger(1)
        private val CLOUD_POOL: ThreadPoolExecutor by lazy { createCloudPool() }
        private val CLOUD_HEDGE_POOL: ThreadPoolExecutor by lazy { createCloudHedgePool() }
        private val UPSTREAM_BYTES_TRANSFERRED = AtomicLong(0L)

        @Volatile
        private var shared: MediaDiskCache? = null

        @Volatile
        private var transportModePref = 0

        init {
            NetdiskResolveCache.setOnResignListener { clearRedirectCache() }
        }

        private fun is32BitProcess(): Boolean {
            try {
                return !Process.is64Bit()
            } catch (_: Throwable) {
            }
            try {
                val abis64 = Build.SUPPORTED_64_BIT_ABIS
                if (abis64 != null) return abis64.isEmpty()
            } catch (_: Throwable) {
            }
            val arch = System.getProperty("os.arch", "")
            return arch != null && !arch.contains("64")
        }

        private fun createCloudHedgePool(): ThreadPoolExecutor =
            KinoExecutors.newThreadPool(
                namePrefix = "kino-tv-cloud-hedge",
                coreThreads = 2,
                maxThreads = 4,
                keepAliveSeconds = 30L,
                queue = LinkedBlockingQueue(8),
                rejectionHandler = ThreadPoolExecutor.DiscardPolicy(),
                threadSeq = CLOUD_THREAD_SEQ,
            )

        private fun createCloudPool(): ThreadPoolExecutor =
            KinoExecutors.newThreadPool(
                namePrefix = "kino-tv-cloud-cache",
                coreThreads = 12,
                maxThreads = 12,
                keepAliveSeconds = 30L,
                queue = LinkedBlockingQueue(64),
                rejectionHandler = ThreadPoolExecutor.CallerRunsPolicy(),
                threadSeq = CLOUD_THREAD_SEQ,
            )

        private fun createDiskWriteExecutor(): ThreadPoolExecutor =
            KinoExecutors.newThreadPool(
                namePrefix = "kino-tv-cache-writer",
                coreThreads = 1,
                maxThreads = 1,
                keepAliveSeconds = 30L,
                queue = LinkedBlockingQueue(MAX_PENDING_BLOCKS * 2),
                numbered = false,
                rejectionHandler = ThreadPoolExecutor.AbortPolicy(),
            )

        private fun getCloudParallelClient(): OkHttpClient {
            sharedCloudParallelClient?.let { return it }
            synchronized(MediaDiskCache::class.java) {
                val existing = sharedCloudParallelClient
                if (existing != null) return existing
                val created = MoviePlayer.mediaHttpClient()
                    .newBuilder()
                    .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                    .build()
                sharedCloudParallelClient = created
                return created
            }
        }

        @JvmStatic
        fun totalUpstreamBytes(): Long = UPSTREAM_BYTES_TRANSFERRED.get()

        @JvmStatic
        fun recordUpstreamBytes(bytes: Int) {
            if (bytes > 0) UPSTREAM_BYTES_TRANSFERRED.addAndGet(bytes.toLong())
        }

        @JvmStatic
        fun clearRedirectCache() {
            MediaUpstreamClient.clearRedirectCache()
        }

        @JvmStatic
        fun setTransportModePref(prefMode: Int) {
            transportModePref = Math.max(0, Math.min(2, prefMode))
        }

        @JvmStatic
        fun getInstance(cacheDir: File?, maxMb: Int): MediaDiskCache {
            val cap = Math.max(0L, maxMb.toLong()) * 1024L * 1024L
            shared?.let { existing ->
                existing.maxBytes = cap
                return existing
            }
            synchronized(MediaDiskCache::class.java) {
                val existing = shared
                if (existing != null) {
                    existing.maxBytes = cap
                    return existing
                }
                val created = MediaDiskCache(File(cacheDir, "media-cache-v2"), cap)
                shared = created
                val legacyDir = File(cacheDir, "media-cache")
                if (legacyDir.exists()) {
                    com.poixtig.kino.core.KinoCoroutines.launchIo {
                        MediaCacheDiskStore.deleteRecursive(legacyDir)
                    }
                }
                return created
            }
        }

        @JvmStatic
        fun currentInstance(): MediaDiskCache? = shared

        @JvmStatic
        fun cacheKeyFor(url: String?): String = MediaCacheDiskStore.cacheKeyFor(url)

        @JvmStatic
        fun isCacheableDirectUrl(url: String?, declaredMime: String?): Boolean =
            MediaCacheDiskStore.isCacheableDirectUrl(url, declaredMime)

        @JvmStatic
        fun extractSid(kcacheUrl: String?): String? = KinoMediaDiskCacheSupport.extractSid(kcacheUrl)

        @JvmStatic
        @Throws(IOException::class)
        fun handleRoute(
            path: String?,
            method: String?,
            requestHeaders: Map<String, String>?,
            out: OutputStream
        ): Boolean {
            val cache = currentInstance()
            if (cache == null) {
                LocalProxy.simple(out, 404, "Disk cache unavailable")
                return false
            }
            return cache.handle(path, method, requestHeaders, out)
        }

        private fun pendingBlockKey(entryDir: File, blockIndex: Long): String =
            "${entryDir.name}:$blockIndex"

        @Throws(IOException::class)
        private fun awaitCloudSliceWithHedge(
            session: Session,
            total: Long,
            head: InflightSlice
        ): ByteArray? {
            if (session.fallbackToProxy) {
                return try {
                    head.future.get()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Interrupted waiting for cloud slice")
                } catch (_: ExecutionException) {
                    null
                }
            }
            return try {
                head.future.get(CLOUD_HEDGE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted waiting for cloud slice")
            } catch (_: ExecutionException) {
                null
            } catch (_: TimeoutException) {
                if (session.cancelled) {
                    head.future.cancel(true)
                    throw InterruptedIOException("kcache session cancelled")
                }
                var hedge: Future<ByteArray?>? = null
                try {
                    val hedgeTask = object : FutureTask<ByteArray?>(java.util.concurrent.Callable {
                        if (session.cancelled) return@Callable null
                        try {
                            val d = readCloudSlice(session, total, head.start, head.len)
                            if (d != null && d.size == head.len) d else null
                        } catch (_: IOException) {
                            null
                        }
                    }) {
                        override fun done() {
                            synchronized(head.doneSignal) {
                                @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
                                (head.doneSignal as Object).notifyAll()
                            }
                        }
                    }
                    CLOUD_HEDGE_POOL.execute(hedgeTask)
                    hedge = hedgeTask
                } catch (_: RejectedExecutionException) {
                }
                val deadline = SystemClock.elapsedRealtime() + CLOUD_HEDGE_MAX_WAIT_MS
                var primaryDone = false
                var hedgeDone = false
                try {
                    while (!session.cancelled && SystemClock.elapsedRealtime() < deadline) {
                        if (!primaryDone && head.future.isDone) {
                            primaryDone = true
                            val res = safeGetDone(head.future)
                            if (res != null && res.isNotEmpty()) {
                                hedge?.cancel(true)
                                return res
                            }
                        }
                        if (!hedgeDone && (hedge == null || hedge.isDone)) {
                            hedgeDone = true
                            val res = if (hedge != null) safeGetDone(hedge) else null
                            if (res != null && res.isNotEmpty()) {
                                head.future.cancel(true)
                                return res
                            }
                        }
                        if (primaryDone && hedgeDone) return null
                        try {
                            synchronized(head.doneSignal) {
                                val primaryReady = !primaryDone && head.future.isDone
                                val hedgeReady = !hedgeDone && (hedge == null || hedge.isDone)
                                if (!session.cancelled && !primaryReady && !hedgeReady) {
                                    val rem = deadline - SystemClock.elapsedRealtime()
                                    if (rem > 0L) {
                                        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
                                        (head.doneSignal as Object).wait(Math.min(rem, 40L))
                                    }
                                }
                            }
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw InterruptedIOException("Interrupted waiting for hedged cloud slice")
                        }
                    }
                    head.future.cancel(true)
                    hedge?.cancel(true)
                    null
                } finally {
                    if (!head.future.isDone) head.future.cancel(true)
                    if (hedge != null && !hedge.isDone) hedge.cancel(true)
                }
            }
        }

        private fun safeGetDone(f: Future<ByteArray?>): ByteArray? {
            return try {
                f.get()
            } catch (_: Throwable) {
                null
            }
        }

        private fun readCloudSliceWithRetry(
            session: Session,
            total: Long,
            start: Long,
            count: Int
        ): ByteArray? {
            for (attempt in 0 until 2) {
                if (session.cancelled || Thread.currentThread().isInterrupted) return null
                try {
                    val data = readCloudSlice(session, total, start, count)
                    if (data != null && data.size == count) return data
                } catch (_: java.io.InterruptedIOException) {
                    return null
                } catch (_: IOException) {
                    if (session.cancelled || Thread.currentThread().isInterrupted) return null
                }
                if (session.cancelled || Thread.currentThread().isInterrupted) return null
                if (attempt == 0) {
                    session.retryCount.incrementAndGet()
                    try {
                        Thread.sleep(300L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return null
                    }
                }
            }
            return null
        }

        @Throws(IOException::class)
        private fun readCloudSlice(
            session: Session,
            total: Long,
            start: Long,
            count: Int
        ): ByteArray? {
            val end = start + count - 1L
            openUpstreamCallWithClient(
                getCloudParallelClient(),
                session.url,
                session.headers,
                "bytes=$start-$end"
            ).use { up ->
                up.bindSession(session)
                val response = up.response
                val statusCode = response.code
                if (statusCode == 429 || statusCode == 503) {
                    throw IOException("Upstream rate limited HTTP $statusCode")
                }
                val cr = LocalProxy.parseContentRange(response.header("Content-Range"))
                val body = response.body
                if (statusCode != 206 || cr == null || cr[0] != start || cr[1] < start ||
                    cr[1] > end || cr[2] != total || body == null
                ) {
                    return null
                }
                val actualCount = (cr[1] - start + 1L).toInt()
                if (actualCount <= 0 || actualCount > count) return null
                if (!session.directVerified) {
                    session.directVerified = true
                    session.fallbackUrl = null
                    session.fallbackHeaders = null
                }
                val bytes = ByteArray(actualCount)
                val input = body.byteStream()
                var read = 0
                while (read < actualCount && !session.cancelled && !Thread.currentThread().isInterrupted) {
                    val n = input.read(bytes, read, actualCount - read)
                    if (n <= 0) return null
                    recordUpstreamBytes(n)
                    read += n
                }
                return if (read == actualCount) bytes else null
            }
        }

        @Throws(IOException::class)
        private fun readQuarkRange(
            session: Session,
            total: Long,
            etag: String?,
            start: Long,
            count: Int
        ): ByteArray? {
            val end = start + count - 1
            openUpstreamCall(session, "bytes=$start-$end").use { up ->
                val response = up.response
                val statusCode = response.code
                if (statusCode == 429 || statusCode == 503) {
                    throw IOException("Upstream rate limited HTTP $statusCode")
                }
                val cr = LocalProxy.parseContentRange(response.header("Content-Range"))
                val body = response.body
                if (statusCode != 206 || cr == null || cr[0] != start || cr[1] != end ||
                    cr[2] != total || (etag != null && etag != response.header("ETag")) ||
                    body == null
                ) {
                    return null
                }
                val bytes = ByteArray(count)
                val input = body.byteStream()
                var read = 0
                while (read < count && !session.cancelled && !Thread.currentThread().isInterrupted) {
                    val n = input.read(bytes, read, count - read)
                    if (n <= 0) return null
                    recordUpstreamBytes(n)
                    read += n
                }
                return if (read == count) bytes else null
            }
        }

        @Throws(IOException::class)
        private fun skipExact(input: InputStream, bytesToSkip: Long) {
            if (bytesToSkip <= 0L) return
            val discard = ByteArray(16384)
            var rem = bytesToSkip
            while (rem > 0L) {
                RequestScope.checkCurrent()
                val n = input.read(discard, 0, Math.min(discard.size.toLong(), rem).toInt())
                if (n < 0) throw IOException("Upstream EOF while skipping")
                rem -= n
            }
        }

        private fun initialRangeEnd(method: String?, rangeHeader: String?): Long {
            if ("GET" != method) return -1L
            val range = if (rangeHeader.isNullOrBlank()) {
                longArrayOf(0L, Long.MAX_VALUE - 1L)
            } else {
                parseRangeHeader(rangeHeader, Long.MAX_VALUE)
            }
            if (range == null || range[0] != 0L) return -1L
            val lastBlock = Math.min(7L, range[1] / BLOCK_SIZE)
            return (lastBlock + 1L) * BLOCK_SIZE - 1L
        }

        @JvmStatic
        @Throws(IOException::class)
        fun openUpstreamCall(session: Session?, rangeHeader: String?): UpstreamCall {
            if (session == null) {
                throw IOException("kcache session missing")
            }
            if (session.cancelled) {
                throw InterruptedIOException("kcache session cancelled")
            }
            val up = MediaUpstreamClient.openUpstreamCallWithClient(
                MoviePlayer.mediaHttpClient(),
                session.url,
                session.headers,
                rangeHeader
            )
            return up.bindSession(session)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun openUpstreamCall(
            url: String,
            headers: Map<String, String>?,
            rangeHeader: String?
        ): UpstreamCall = MediaUpstreamClient.openUpstreamCallWithClient(
            MoviePlayer.mediaHttpClient(), url, headers, rangeHeader
        )

        @Throws(IOException::class)
        private fun openUpstreamCallWithClient(
            client: OkHttpClient,
            url: String,
            headers: Map<String, String>?,
            rangeHeader: String?
        ): UpstreamCall = MediaUpstreamClient.openUpstreamCallWithClient(client, url, headers, rangeHeader)

        @JvmStatic
        @Throws(IOException::class)
        fun openCloudParallelSlice(session: Session, rangeHeader: String?): UpstreamCall =
            openUpstreamCallWithClient(getCloudParallelClient(), session.url, session.headers, rangeHeader)

        @JvmStatic
        fun parseOkHttpContentLength(resp: Response): Long =
            MediaUpstreamClient.parseOkHttpContentLength(resp)

        @JvmStatic
        fun parseRangeHeader(rangeHeader: String?, total: Long): LongArray? =
            MediaCacheDiskStore.parseRangeHeader(rangeHeader, total)

        private fun loadMeta(entryDir: File): Meta? = MediaCacheDiskStore.loadMeta(entryDir)

        private fun saveMeta(entryDir: File, meta: Meta) = MediaCacheDiskStore.saveMeta(entryDir, meta)

        private fun touchMeta(entryDir: File) = MediaCacheDiskStore.touchMeta(entryDir)

        @Throws(IOException::class)
        private fun readExactUpTo(input: InputStream, maxBytes: Int): ByteArray =
            MediaCacheDiskStore.readExactUpTo(input, maxBytes)

        @Throws(IOException::class)
        private fun readFile(file: File): ByteArray = MediaCacheDiskStore.readFile(file)

        @Throws(IOException::class)
        private fun writeAtomically(target: File, data: ByteArray) =
            MediaCacheDiskStore.writeAtomically(target, data)
    }
}
