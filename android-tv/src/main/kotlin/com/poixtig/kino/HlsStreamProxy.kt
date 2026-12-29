// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.media.KinoHlsPrefetcher
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

/**
 * Kino loopback HLS proxy.
 *
 * Rewrites master/media playlists and encryption keys through the local loopback server, strips
 * disguised image headers before MPEG-TS sync bytes (`0x47`), prefetches upcoming segments, and
 * coalesces concurrent identical segment fetches via an API-23-safe [CountDownLatch] single-flight
 * map.
 */
object HlsStreamProxy {
    private val QUERY_FRAGMENT_SPLIT = Pattern.compile("[?#]")

    @JvmField val PROBE_LIMIT: Int = 256 * 1024
    @JvmField val TS_PACKET_SIZE: Int = 188

    private const val MAX_SESSIONS = 64
    private const val MAX_SESSION_URLS = 4096
    private const val MAX_PLAYLIST_BYTES = 8 * 1024 * 1024
    private const val MAX_PREFETCH_BYTES = 4 * 1024 * 1024
    private const val SINGLE_FLIGHT_CAP_BYTES = 6 * 1024 * 1024
    private const val STREAM_CHUNK_BYTES = 64 * 1024
    private const val FLIGHT_AWAIT_SECONDS = 12L

    private val CRLF_BYTES = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte())
    private val CHUNKED_TERMINATOR = "0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

    class Session(
        @JvmField val id: String,
        headers: Map<String, String>?,
        @JvmField val stripAds: Boolean,
    ) {
        @JvmField val headers: Map<String, String> =
            if (headers == null) Collections.emptyMap()
            else Collections.unmodifiableMap(LinkedHashMap(headers))

        @JvmField val idToUrl = ConcurrentHashMap<Int, String>()
        @JvmField val urlToId = ConcurrentHashMap<String, Int>()
        @JvmField val nextId = AtomicInteger(0)

        fun registerUrl(url: String): Int {
            urlToId[url]?.let { return it }
            val candidateId = nextId.getAndIncrement()
            val winner = urlToId.putIfAbsent(url, candidateId)
            if (winner != null) return winner
            idToUrl[candidateId] = url
            evictOldUrlsIfNeeded(candidateId)
            return candidateId
        }

        fun resolveId(index: Int): String? = idToUrl[index]

        private fun evictOldUrlsIfNeeded(latestId: Int) {
            if (idToUrl.size <= MAX_SESSION_URLS) return
            val threshold = latestId - (MAX_SESSION_URLS / 2)
            for ((idx, storedUrl) in idToUrl.entries) {
                if (idx < threshold && idToUrl.remove(idx, storedUrl)) {
                    urlToId.remove(storedUrl, idx)
                }
            }
        }
    }

    private class SegmentFlight {
        val done = CountDownLatch(1)
        val waiters = AtomicInteger(0)
        @Volatile var payload: ByteArray? = null
        @Volatile var contentType: String? = null
        @Volatile var statusCode: Int = 0
    }

    fun interface LinkRewriter {
        fun rewrite(resolvedUrl: String, playlist: Boolean, raw: Boolean): String
    }

    private val SESSIONS: MutableMap<String, Session> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Session>(32, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, Session>,
                ): Boolean = size > MAX_SESSIONS
            },
        )

    private val IN_FLIGHT_SEGMENTS = ConcurrentHashMap<String, SegmentFlight>()

    @JvmStatic
    fun looksLikeHls(url: String?, declaredMime: String?): Boolean {
        if (declaredMime != null && declaredMime.lowercase(Locale.ROOT).contains("mpegurl")) {
            return true
        }
        if (url == null || !Cms.isHttp(url)) return false
        val lower = url.lowercase(Locale.ROOT)
        if (ProxyAddress.isLoopbackHost(extractHost(url)) &&
            (lower.contains("/hls?") || lower.contains("/seg?") || lower.contains("/s.ts?"))
        ) {
            return false
        }
        val cleanPath = stripQueryAndFragment(lower)
        return cleanPath.endsWith(".m3u8") ||
            cleanPath.endsWith(".m3u") ||
            lower.contains(".m3u8?") ||
            lower.contains(".m3u8&")
    }

    @JvmStatic
    fun register(playlistUrl: String, headers: Map<String, String>?, stripAds: Boolean): String {
        LocalProxy.hlsRouteHandler =
            LocalProxy.RouteHandler { path, method, queryParams, requestHeaders, out ->
                handle(path, method, queryParams, requestHeaders, out)
            }
        val sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
        val session = Session(sid, headers, stripAds)
        val entryId = session.registerUrl(playlistUrl)
        SESSIONS[sid] = session
        return buildLocalUrl("/hls", sid, entryId, false)
    }

    @JvmStatic
    fun buildLocalUrl(route: String, sid: String, targetId: Int, raw: Boolean): String {
        return buildString {
            append(ProxyAddress.base())
            append(route)
            append("?sid=").append(sid)
            append("&t=").append(targetId)
            if (raw) append("&raw=1")
            val tok = ProxyAddress.token
            if (!tok.isNullOrEmpty()) {
                append("&_kino_token=").append(tok)
            }
        }
    }

    @JvmStatic
    fun findTsSyncOffset(buf: ByteArray, length: Int): Int =
        KinoHlsPlaylistRewriter.findTsSyncOffset(buf, length)

    @JvmStatic
    fun resolveUrl(baseUrl: String?, relative: String?): String =
        KinoHlsPlaylistRewriter.resolveUrl(baseUrl, relative)

    @JvmStatic
    fun rewritePlaylist(
        content: String,
        baseUrl: String,
        stripAds: Boolean,
        rewriter: LinkRewriter,
    ): String = KinoHlsPlaylistRewriter.rewritePlaylist(content, baseUrl, stripAds, rewriter)

    @JvmStatic
    fun stripDiscontinuityAds(lines: List<String>, baseUrl: String): List<String> =
        KinoHlsPlaylistRewriter.stripDiscontinuityAds(lines, baseUrl)

    @JvmStatic
    fun stripMinorityClusterAds(lines: List<String>, baseUrl: String): List<String> =
        KinoHlsPlaylistRewriter.stripMinorityClusterAds(lines, baseUrl)

    @JvmStatic
    @Throws(IOException::class)
    fun handle(
        path: String,
        method: String,
        queryParams: Map<String, String>,
        requestHeaders: Map<String, String>?,
        out: OutputStream,
    ): Boolean {
        val sid = queryParams["sid"]
        val targetParam = queryParams["t"]
        if (sid == null || targetParam == null) {
            LocalProxy.simple(out, 400, "Missing HLS session parameters")
            return false
        }
        val session = SESSIONS[sid]
        if (session == null) {
            LocalProxy.simple(out, 404, "HLS session expired")
            return false
        }
        val targetId = targetParam.toIntOrNull()
        if (targetId == null) {
            LocalProxy.simple(out, 400, "Invalid HLS target")
            return false
        }
        val targetUrl = session.resolveId(targetId)
        if (targetUrl == null || !Cms.isHttp(targetUrl)) {
            LocalProxy.simple(out, 404, "HLS target not found")
            return false
        }
        if (path == "/hls") {
            return servePlaylist(session, targetUrl, method, out)
        }
        val raw = queryParams["raw"] == "1"
        val rangeHdr = requestHeaders?.get("range")
        if (!raw && method != "HEAD" && rangeHdr.isNullOrEmpty()) {
            enqueuePrefetch(session, targetId + 1)
            enqueuePrefetch(session, targetId + 2)
            enqueuePrefetch(session, targetId + 3)
            val cached = KinoHlsPrefetcher.take(session.id, targetId)
            if (cached != null) {
                writeFixedResponse(out, cached.contentType, cached.bytes)
                return false
            }
        }
        return serveSegment(session, targetUrl, method, raw, requestHeaders, out)
    }

    private fun extractHost(url: String): String =
        try {
            URI(url).host ?: ""
        } catch (_: Exception) {
            ""
        }

    private fun stripQueryAndFragment(url: String): String =
        QUERY_FRAGMENT_SPLIT.split(url, 2)[0]

    private fun isNonTsExtension(lowerPath: String): Boolean =
        lowerPath.endsWith(".m4s") ||
            lowerPath.endsWith(".mp4") ||
            lowerPath.endsWith(".key") ||
            lowerPath.endsWith(".vtt")

    private fun sanitizeMime(mime: String?, fallback: String = "video/mp2t"): String =
        if (mime != null && LocalProxy.safe(mime)) mime else fallback

    @Throws(IOException::class)
    private fun writeFixedResponse(out: OutputStream, mime: String, payload: ByteArray) {
        val header =
            "HTTP/1.1 200 OK\r\n" +
                "Connection: close\r\n" +
                "Content-Type: $mime\r\n" +
                "Content-Length: ${payload.size}\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(payload)
        out.flush()
    }

    private fun enqueuePrefetch(session: Session, segmentId: Int) {
        val nextUrl = session.resolveId(segmentId)
        if (nextUrl == null || !Cms.isHttp(nextUrl)) return
        val lowerPath = stripQueryAndFragment(nextUrl).lowercase(Locale.ROOT)
        if (lowerPath.endsWith(".m3u8") || lowerPath.endsWith(".key") || lowerPath.endsWith(".vtt")) {
            return
        }
        KinoHlsPrefetcher.prefetch(
            session.id,
            segmentId,
            nextUrl,
            object : KinoHlsPrefetcher.SegmentFetcher {
                override fun fetch(url: String): KinoHlsPrefetcher.CachedSegment? =
                    fetchSegmentForPrefetch(session, url)
            },
        )
    }

    private fun fetchSegmentForPrefetch(
        session: Session,
        url: String,
    ): KinoHlsPrefetcher.CachedSegment? {
        return try {
            MediaDiskCache.openUpstreamCall(url, session.headers, null).use { upstream ->
                val resp = upstream.response
                val body = resp.body
                if (resp.code >= 400 || body == null) return null
                var mime = sanitizeMime(resp.header("Content-Type"))
                val expectedLen = resolveContentLength(resp)
                var data = readBounded(body.byteStream(), MAX_PREFETCH_BYTES)
                if (data.isEmpty() || (expectedLen > 0L && data.size < expectedLen)) {
                    return null
                }
                val resolvedPath =
                    stripQueryAndFragment(resp.request.url.toString()).lowercase(Locale.ROOT)
                if (!isNonTsExtension(resolvedPath)) {
                    val offset = findTsSyncOffset(data, data.size)
                    if (offset > 0 && offset < data.size) {
                        data = data.copyOfRange(offset, data.size)
                        mime = "video/mp2t"
                    }
                }
                KinoHlsPrefetcher.CachedSegment(data, mime)
            }
        } catch (_: Throwable) {
            null
        }
    }

    @Throws(IOException::class)
    private fun servePlaylist(
        session: Session,
        targetUrl: String,
        method: String,
        out: OutputStream,
    ): Boolean {
        MediaDiskCache.openUpstreamCall(targetUrl, session.headers, null).use { upstream ->
            val resp = upstream.response
            if (resp.code >= 400) {
                LocalProxy.simple(out, resp.code, "Upstream playlist HTTP ${resp.code}")
                return false
            }
            val finalUrl = resp.request.url.toString()
            val rawBytes =
                resp.body?.let { readBounded(it.byteStream(), MAX_PLAYLIST_BYTES) } ?: ByteArray(0)
            val rawText = String(rawBytes, StandardCharsets.UTF_8)
            val isVodPlaylist = rawText.contains("#EXT-X-ENDLIST", ignoreCase = true)
            val segmentIds = ArrayList<Int>(16)
            val rewritten =
                rewritePlaylist(rawText, finalUrl, session.stripAds) { resolved, isPlaylist, isRaw ->
                    val assignedId = session.registerUrl(resolved)
                    if (!isPlaylist && !isRaw) {
                        segmentIds.add(assignedId)
                    }
                    buildLocalUrl(if (isPlaylist) "/hls" else if (isRaw) "/seg" else "/s.ts", session.id, assignedId, isRaw)
                }
            val bodyBytes = rewritten.toByteArray(StandardCharsets.UTF_8)
            val headers =
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n\r\n"
            out.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
            if (method != "HEAD") {
                out.write(bodyBytes)
            }
            out.flush()
            if (method != "HEAD" && segmentIds.isNotEmpty()) {
                // VOD playlists start at segment 0; live playlists start near the live edge (~3 segments from end).
                val startIdx = if (isVodPlaylist) 0 else maxOf(0, segmentIds.size - 3)
                enqueuePrefetch(session, segmentIds[startIdx])
                if (startIdx + 1 < segmentIds.size) {
                    enqueuePrefetch(session, segmentIds[startIdx + 1])
                }
            }
            return false
        }
    }

    @Throws(IOException::class)
    private fun serveSegment(
        session: Session,
        targetUrl: String,
        method: String,
        raw: Boolean,
        requestHeaders: Map<String, String>?,
        out: OutputStream,
    ): Boolean {
        val range = requestHeaders?.get("range")
        val coalesce = method == "GET" && range == null && !raw
        val flightKey = if (coalesce) "${session.id}|$targetUrl" else null
        var joinedFlight: SegmentFlight? = null
        var ownFlight: SegmentFlight? = null

        if (flightKey != null) {
            val fresh = SegmentFlight()
            val existing = IN_FLIGHT_SEGMENTS.putIfAbsent(flightKey, fresh)
            if (existing != null) {
                existing.waiters.incrementAndGet()
                joinedFlight = existing
            } else {
                ownFlight = fresh
            }
        }

        if (joinedFlight != null && tryServeCoalescedFlight(joinedFlight, out)) {
            return false
        }

        try {
            return streamUpstreamSegment(session, targetUrl, method, raw, range, ownFlight, out)
        } finally {
            if (ownFlight != null && flightKey != null) {
                IN_FLIGHT_SEGMENTS.remove(flightKey, ownFlight)
                ownFlight.done.countDown()
            }
        }
    }

    @Throws(IOException::class)
    private fun tryServeCoalescedFlight(flight: SegmentFlight, out: OutputStream): Boolean {
        try {
            if (flight.done.await(FLIGHT_AWAIT_SECONDS, TimeUnit.SECONDS)) {
                val data = flight.payload
                if (data != null && flight.statusCode in 200..299) {
                    writeFixedResponse(out, flight.contentType ?: "video/mp2t", data)
                    return true
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return false
    }

    @Throws(IOException::class)
    private fun streamUpstreamSegment(
        session: Session,
        targetUrl: String,
        method: String,
        raw: Boolean,
        range: String?,
        ownFlight: SegmentFlight?,
        out: OutputStream,
    ): Boolean {
        MediaDiskCache.openUpstreamCall(targetUrl, session.headers, range).use { upstream ->
            val resp = upstream.response
            val code = resp.code
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream segment HTTP $code")
                return false
            }
            val rawMime = resp.header("Content-Type")
            val upstreamLen = resolveContentLength(resp)
            val contentRange = resp.header("Content-Range")
            val statusPhrase = if (code == 206) "Partial Content" else "OK"

            if (method == "HEAD") {
                val head = buildString {
                    append("HTTP/1.1 ").append(code).append(' ').append(statusPhrase).append("\r\n")
                    append("Connection: close\r\n")
                    append("Content-Type: ").append(sanitizeMime(rawMime)).append("\r\n")
                    if (upstreamLen >= 0L) {
                        append("Content-Length: ").append(upstreamLen).append("\r\n")
                    }
                    append("\r\n")
                }
                out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
                out.flush()
                return false
            }

            val lowerPath =
                stripQueryAndFragment(resp.request.url.toString()).lowercase(Locale.ROOT)
            val nonZeroRange =
                range != null && !range.trim().startsWith("bytes=0-", ignoreCase = true)
            val skipProbe = raw || nonZeroRange || isNonTsExtension(lowerPath)

            val rawStream: InputStream =
                resp.body?.byteStream() ?: ByteArrayInputStream(ByteArray(0))
            rawStream.use { source ->
                var streamToCopy: InputStream = source
                var strippedOffset = 0
                if (!skipProbe) {
                    val probeBuf = ByteArray(PROBE_LIMIT)
                    val filled = readAtMost(source, probeBuf, probeBuf.size)
                    strippedOffset = findTsSyncOffset(probeBuf, filled)
                    val prefix =
                        ByteArrayInputStream(
                            probeBuf,
                            strippedOffset,
                            maxOf(0, filled - strippedOffset),
                        )
                    streamToCopy = SequenceInputStream(prefix, source)
                }

                val responseMime =
                    if (strippedOffset > 0) "video/mp2t" else sanitizeMime(rawMime)
                val finalLen =
                    if (upstreamLen >= 0L) maxOf(0L, upstreamLen - strippedOffset) else -1L
                val responseCode = if (strippedOffset > 0 && code == 206) 200 else code
                val responsePhrase = if (responseCode == 206) "Partial Content" else "OK"

                val head = buildString {
                    append("HTTP/1.1 ").append(responseCode).append(' ').append(responsePhrase).append("\r\n")
                    append("Connection: close\r\n")
                    append("Content-Type: ").append(responseMime).append("\r\n")
                    if (contentRange != null && strippedOffset == 0 && LocalProxy.safe(contentRange)) {
                        append("Content-Range: ").append(contentRange).append("\r\n")
                    }
                    if (finalLen >= 0L) {
                        append("Content-Length: ").append(finalLen).append("\r\n\r\n")
                    } else {
                        append("Transfer-Encoding: chunked\r\n\r\n")
                    }
                }
                out.write(head.toByteArray(StandardCharsets.ISO_8859_1))

                var capture: ByteArrayOutputStream? =
                    if (ownFlight != null && (finalLen < 0L || finalLen <= SINGLE_FLIGHT_CAP_BYTES)) {
                        val initCap =
                            if (finalLen > 0L) minOf(finalLen, 256L * 1024L).toInt() else 64 * 1024
                        ByteArrayOutputStream(initCap)
                    } else {
                        null
                    }

                val copyBuf = ByteArray(STREAM_CHUNK_BYTES)
                var complete = true
                if (finalLen >= 0L) {
                    var remaining = finalLen
                    while (remaining > 0L) {
                        val readSize = minOf(copyBuf.size.toLong(), remaining).toInt()
                        val n = streamToCopy.read(copyBuf, 0, readSize)
                        if (n == -1) break
                        if (n > 0) {
                            MediaDiskCache.recordUpstreamBytes(n)
                            out.write(copyBuf, 0, n)
                            capture = appendToCapture(capture, copyBuf, n)
                            remaining -= n
                        }
                    }
                    if (remaining > 0L) complete = false
                } else {
                    while (true) {
                        val n = streamToCopy.read(copyBuf)
                        if (n == -1) break
                        if (n == 0) continue
                        MediaDiskCache.recordUpstreamBytes(n)
                        out.write("${Integer.toHexString(n)}\r\n".toByteArray(StandardCharsets.US_ASCII))
                        out.write(copyBuf, 0, n)
                        out.write(CRLF_BYTES)
                        capture = appendToCapture(capture, copyBuf, n)
                    }
                    out.write(CHUNKED_TERMINATOR)
                }
                out.flush()

                if (ownFlight != null &&
                    capture != null &&
                    complete &&
                    ownFlight.waiters.get() > 0
                ) {
                    ownFlight.statusCode = code
                    ownFlight.contentType = responseMime
                    ownFlight.payload = capture.toByteArray()
                }
                return false
            }
        }
    }

    private fun appendToCapture(
        capture: ByteArrayOutputStream?,
        buf: ByteArray,
        length: Int,
    ): ByteArrayOutputStream? {
        if (capture == null) return null
        return if (capture.size() + length <= SINGLE_FLIGHT_CAP_BYTES) {
            capture.write(buf, 0, length)
            capture
        } else {
            null
        }
    }

    private fun resolveContentLength(resp: Response): Long {
        val headerVal = resp.header("Content-Length")?.trim()?.toLongOrNull()
        if (headerVal != null) return headerVal
        return resp.body?.contentLength() ?: -1L
    }

    @Throws(IOException::class)
    private fun readAtMost(input: InputStream, target: ByteArray, limit: Int): Int {
        var offset = 0
        while (offset < limit) {
            val n = input.read(target, offset, limit - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    @Throws(IOException::class)
    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val sink = ByteArrayOutputStream(8192)
        val scratch = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(scratch)
            if (n == -1) break
            total += n
            if (total > limit) throw IOException("HLS response too large")
            sink.write(scratch, 0, n)
        }
        return sink.toByteArray()
    }
}
