// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import com.poixtig.kino.media.KinoTransportMode
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.min

/**
 * Session diagnostics, validated sequential disk prefetching, and cancellable passthrough
 * streaming extracted from [MediaDiskCache].
 */
internal object KinoMediaDiskCacheSupport {
    private const val STREAM_CHUNK_SIZE = 64 * 1024
    private val CRLF = byteArrayOf(13, 10)
    private val CHUNKED_EOF = "0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

    @JvmStatic
    fun extractSid(kcacheUrl: String?): String? {
        if (kcacheUrl == null) return null
        val idx = kcacheUrl.indexOf("/kcache/")
        if (idx < 0) return null
        var sid = kcacheUrl.substring(idx + "/kcache/".length)
        val q = sid.indexOf('?')
        if (q >= 0) sid = sid.substring(0, q)
        val slash = sid.indexOf('/')
        if (slash >= 0) sid = sid.substring(0, slash)
        return sid.ifEmpty { null }
    }

    @JvmStatic
    fun snapshotSessionDiag(
        s: MediaDiskCache.Session?,
        totalUpstreamBytes: Long,
        abi32: Boolean,
    ): MediaDiskCache.SessionDiagSnapshot? {
        if (s == null) return null
        val mode = s.modeController?.currentMode() ?: KinoTransportMode.TransportMode.STEADY
        val nowMs = SystemClock.elapsedRealtime()
        s.rateEstimator.sample(nowMs, totalUpstreamBytes)
        val rateBps = s.rateEstimator.bytesPerSec(nowMs)
        val hits = s.cacheHits.get()
        val misses = s.cacheMisses.get()
        val totalOps = hits + misses
        val hitPct = if (totalOps > 0) ((hits * 100L) / totalOps).toInt() else 0
        var host = MediaUpstreamClient.lastGlobalHost
        if (host.isNullOrEmpty()) {
            host = try {
                URI.create(s.url).host
            } catch (_: Throwable) {
                ""
            }
        }
        val effSlice =
            KinoTransportMode.resolveEffectiveSliceBytes(mode, s.knownContentLength, s.bitrateBps)
        val effLanes =
            KinoTransportMode.resolveEffectiveLanes(mode, s.knownContentLength, s.bitrateBps, abi32)
        return MediaDiskCache.SessionDiagSnapshot(
            s.id,
            s.providerName(),
            mode.code,
            if (s.bitrateBps > 0L) s.bitrateBps / 1000L else 0L,
            rateBps,
            host ?: "",
            effSlice,
            effLanes,
            MediaUpstreamClient.lastGlobalTtfbMs,
            s.retryCount.get(),
            hitPct,
        )
    }

    /**
     * Single-connection sequential disk prefetcher used by NetdiskAheadPrefetcher.
     * Validates `Content-Range` on every HTTP 206 slice before persisting to disk so a
     * misbehaving CDN cannot corrupt cached 2 MiB blocks.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun prefetchRange(
        cache: MediaDiskCache,
        session: MediaDiskCache.Session,
        entryDir: File,
        meta: MediaDiskCache.Meta,
        fromByte: Long,
        toByteInclusive: Long,
        sliceBytes: Int,
    ) {
        val total = meta.contentLength
        val blockSize = MediaDiskCache.BLOCK_SIZE.toLong()
        val startBlock = max(0L, fromByte / blockSize)
        val endBlock = min((total - 1L) / blockSize, toByteInclusive / blockSize)
        val step = max(256 * 1024, min(MediaDiskCache.BLOCK_SIZE, sliceBytes))
        var fetchedBlocks = 0
        var b = startBlock
        while (b <= endBlock && fetchedBlocks < 4) {
            if (session.cancelled || Thread.currentThread().isInterrupted) return
            if (cache.hasCachedBlock(entryDir, b)) {
                b++
                continue
            }
            val blockStart = b * blockSize
            val blockLen = min(blockSize, total - blockStart).toInt()
            if (blockLen <= 0) break
            val blockData = ByteArray(blockLen)
            var filled = 0
            while (filled < blockLen) {
                if (session.cancelled || Thread.currentThread().isInterrupted) return
                val want = min(step, blockLen - filled)
                val reqStart = blockStart + filled
                val reqEnd = reqStart + want - 1L
                MediaDiskCache.openCloudParallelSlice(session, "bytes=$reqStart-$reqEnd").use { up ->
                    up.bindSession(session)
                    val code = up.response.code()
                    if (code == 429 || code == 503) {
                        throw MediaDiskCache.RateLimitedException("Prefetch HTTP $code")
                    }
                    val body = activeUp.response.body()
                    if (code != 206 || body == null) {
                        return
                    }
                    val cr = LocalProxy.parseContentRange(up.response.header("Content-Range"))
                    if (cr == null || cr[0] != reqStart || cr[1] < reqEnd || cr[2] != total) {
                        return
                    }
                    val input = body.byteStream()
                    var got = 0
                    while (got < want) {
                        if (session.cancelled || Thread.currentThread().isInterrupted) return
                        val n = input.read(blockData, filled + got, want - got)
                        if (n < 0) return
                        if (n == 0) continue
                        MediaDiskCache.recordUpstreamBytes(n)
                        got += n
                    }
                    filled += got
                }
            }
            if (filled == blockLen) {
                cache.enqueueBlockWrite(entryDir, b, blockData)
                fetchedBlocks++
            }
            b++
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun passthroughStream(
        session: MediaDiskCache.Session,
        method: String,
        rangeHeader: String?,
        out: OutputStream,
    ): Boolean {
        var up: MediaDiskCache.UpstreamCall? = MediaDiskCache.openUpstreamCall(session, rangeHeader)
        try {
            var activeUp = up ?: return false
            var code = activeUp.response.code()
            if (code == 416 && rangeHeader != null) {
                activeUp.close()
                up = null
                activeUp = MediaDiskCache.openUpstreamCall(session, null)
                up = activeUp
                code = activeUp.response.code()
            }
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream HTTP $code")
                return false
            }
            val ct = activeUp.response.header("Content-Type")
            val len = MediaDiskCache.parseOkHttpContentLength(activeUp.response)
            val cr = activeUp.response.header("Content-Range")
            val head = StringBuilder(256)
                .append("HTTP/1.1 ")
                .append(code)
                .append(if (code == 206) " Partial Content" else " OK")
                .append("\r\nConnection: close\r\nContent-Type: ")
                .append(if (ct != null && LocalProxy.safe(ct)) ct else "application/octet-stream")
                .append("\r\n")
            if (cr != null && LocalProxy.safe(cr)) {
                head.append("Content-Range: ").append(cr).append("\r\n")
            }
            if (len >= 0L) {
                head.append("Content-Length: ").append(len).append("\r\n\r\n")
            } else {
                head.append("Transfer-Encoding: chunked\r\n\r\n")
            }
            out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
            val body = up.response.body()
            if ("HEAD" != method && body != null) {
                val buf = ByteArray(STREAM_CHUNK_SIZE)
                val input = body.byteStream()
                if (len >= 0L) {
                    var rem = len
                    while (rem > 0L) {
                        RequestScope.checkCurrent()
                        val n = input.read(buf, 0, min(buf.size.toLong(), rem).toInt())
                        if (n < 0) break
                        if (n > 0) {
                            MediaDiskCache.recordUpstreamBytes(n)
                            out.write(buf, 0, n)
                            rem -= n
                        }
                    }
                } else {
                    while (true) {
                        RequestScope.checkCurrent()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        MediaDiskCache.recordUpstreamBytes(n)
                        out.write(
                            (Integer.toHexString(n) + "\r\n").toByteArray(StandardCharsets.US_ASCII),
                        )
                        out.write(buf, 0, n)
                        out.write(CRLF)
                    }
                    out.write(CHUNKED_EOF)
                }
            }
            out.flush()
            return false
        } finally {
            up?.close()
        }
    }
}
