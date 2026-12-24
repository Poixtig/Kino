// Copyright (C) 2026 Pilipala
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
 * Loopback HLS proxy with real-time 64 KiB MPEG-TS sync detection (strips fake PNG/GIF/JPEG
 * disguise headers without full-segment buffering), nested playlist/key URI rewriting, and opt-in
 * heuristic discontinuity ad-block stripping.
 *
 * Pure playlist parsing, URI resolution, MPEG-TS sync probing, and VOD ad-block stripping live in
 * [KinoHlsPlaylistRewriter].
 */
object HlsStreamProxy {
    private val QUERY_OR_HASH_PAT = Pattern.compile("[?#]")

    @JvmField val PROBE_LIMIT: Int = 256 * 1024
    @JvmField val TS_PACKET_SIZE: Int = 188

    private const val MAX_SESSIONS = 64
    private const val MAX_SESSION_URLS = 4096
    private const val SINGLE_FLIGHT_MAX_BYTES = 6 * 1024 * 1024
    private val CRLF = byteArrayOf(13, 10)
    private val CHUNKED_EOF = "0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)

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
            val existing = urlToId[url]
            if (existing != null) return existing
            val assigned = nextId.getAndIncrement()
            val raced = urlToId.putIfAbsent(url, assigned)
            if (raced != null) return raced
            idToUrl[assigned] = url
            // Bound Live HLS segment URL maps so 24/7 IPTV sessions never leak memory.
            if (idToUrl.size > MAX_SESSION_URLS) {
                val cutoff = assigned - (MAX_SESSION_URLS / 2)
                for ((key, value) in idToUrl.entries) {
                    if (key < cutoff) {
                        if (idToUrl.remove(key, value)) {
                            urlToId.remove(value, key)
                        }
                    }
                }
            }
            return assigned
        }

        fun resolveId(index: Int): String? = idToUrl[index]
    }

    private val SESSIONS: MutableMap<String, Session> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, Session>(32, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Session>): Boolean {
                    return size > MAX_SESSIONS
                }
            },
        )

    private val IN_FLIGHT_SEGMENTS = ConcurrentHashMap<String, SegmentFlight>()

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

    @JvmStatic
    fun looksLikeHls(url: String?, declaredMime: String?): Boolean {
        if (declaredMime != null && declaredMime.lowercase(Locale.ROOT).contains("mpegurl")) {
            return true
        }
        if (url == null || !Cms.isHttp(url)) return false
        val lower = url.lowercase(Locale.ROOT)
        if (ProxyAddress.isLoopbackHost(safeHost(url)) &&
            (lower.contains("/hls?") || lower.contains("/seg?"))
        ) {
            return false
        }
        val path = QUERY_OR_HASH_PAT.split(lower, 2)[0]
        return path.endsWith(".m3u8") ||
            path.endsWith(".m3u") ||
            lower.contains(".m3u8?") ||
            lower.contains(".m3u8&")
    }

    private fun safeHost(url: String): String {
        return try {
            URI(url).host ?: ""
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    fun register(playlistUrl: String, headers: Map<String, String>?, stripAds: Boolean): String {
        LocalProxy.hlsRouteHandler =
            LocalProxy.RouteHandler { path, method, queryParams, requestHeaders, out ->
                handle(path, method, queryParams, requestHeaders, out)
            }
        val sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
        val session = Session(sid, headers, stripAds)
        val rootId = session.registerUrl(playlistUrl)
        SESSIONS[sid] = session
        return buildLocalUrl("/hls", sid, rootId, false)
    }

    @JvmStatic
    fun buildLocalUrl(route: String, sid: String, targetId: Int, raw: Boolean): String {
        val sb =
            StringBuilder(ProxyAddress.base())
                .append(route)
                .append("?sid=")
                .append(sid)
                .append("&t=")
                .append(targetId)
        if (raw) sb.append("&raw=1")
        val tok = ProxyAddress.token
        if (!tok.isNullOrEmpty()) {
            sb.append("&_mm_token=").append(tok)
        }
        return sb.toString()
    }

    /**
     * Locates the first MPEG-TS sync byte (`0x47`) aligned on a 188-byte packet stride. Returns `0`
     * if the buffer already begins with TS packets or if no valid TS sync stride is present (e.g.,
     * fMP4 / AAC / WebVTT segments).
     */
    @JvmStatic
    fun findTsSyncOffset(buf: ByteArray, length: Int): Int {
        return KinoHlsPlaylistRewriter.findTsSyncOffset(buf, length)
    }

    @JvmStatic
    fun resolveUrl(baseUrl: String?, relative: String?): String {
        return KinoHlsPlaylistRewriter.resolveUrl(baseUrl, relative)
    }

    @JvmStatic
    fun rewritePlaylist(
        content: String,
        baseUrl: String,
        stripAds: Boolean,
        rewriter: LinkRewriter,
    ): String {
        return KinoHlsPlaylistRewriter.rewritePlaylist(content, baseUrl, stripAds, rewriter)
    }

    @JvmStatic
    fun stripDiscontinuityAds(lines: List<String>, baseUrl: String): List<String> {
        return KinoHlsPlaylistRewriter.stripDiscontinuityAds(lines, baseUrl)
    }

    @JvmStatic
    fun stripMinorityClusterAds(lines: List<String>, baseUrl: String): List<String> {
        return KinoHlsPlaylistRewriter.stripMinorityClusterAds(lines, baseUrl)
    }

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
        val targetStr = queryParams["t"]
        if (sid == null || targetStr == null) {
            LocalProxy.simple(out, 400, "Missing HLS session parameters")
            return false
        }
        val session = SESSIONS[sid]
        if (session == null) {
            LocalProxy.simple(out, 404, "HLS session expired")
            return false
        }
        val targetId =
            try {
                targetStr.toInt()
            } catch (_: NumberFormatException) {
                LocalProxy.simple(out, 400, "Invalid HLS target")
                return false
            }
        val targetUrl = session.resolveId(targetId)
        if (targetUrl == null || !Cms.isHttp(targetUrl)) {
            LocalProxy.simple(out, 404, "HLS target not found")
            return false
        }
        if ("/hls" == path) {
            return servePlaylist(session, targetUrl, method, out)
        }
        val raw = "1" == queryParams["raw"]
        val rangeHdr = requestHeaders?.get("range")
        if (!raw && "HEAD" != method && rangeHdr.isNullOrEmpty()) {
            scheduleNextSegmentPrefetch(session, targetId + 1)
            scheduleNextSegmentPrefetch(session, targetId + 2)
            scheduleNextSegmentPrefetch(session, targetId + 3)
            val cached = KinoHlsPrefetcher.take(session.id, targetId)
            if (cached != null) {
                val hdr =
                    "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: ${cached.contentType}" +
                        "\r\nContent-Length: ${cached.bytes.size}\r\n\r\n"
                out.write(hdr.toByteArray(StandardCharsets.ISO_8859_1))
                out.write(cached.bytes)
                out.flush()
                return false
            }
        }
        return serveSegment(session, targetUrl, method, raw, requestHeaders, out)
    }

    private fun scheduleNextSegmentPrefetch(session: Session, nextId: Int) {
        val nextUrl = session.resolveId(nextId)
        if (nextUrl == null || !Cms.isHttp(nextUrl)) return
        val lower = QUERY_OR_HASH_PAT.split(nextUrl, 2)[0].lowercase(Locale.ROOT)
        if (lower.endsWith(".m3u8") || lower.endsWith(".key") || lower.endsWith(".vtt")) return
        KinoHlsPrefetcher.prefetch(
            session.id,
            nextId,
            nextUrl,
            object : KinoHlsPrefetcher.SegmentFetcher {
                override fun fetch(url: String): KinoHlsPrefetcher.CachedSegment? {
                    return try {
                        MediaDiskCache.openUpstreamCall(url, session.headers, null).use { up ->
                            val resp = up.response
                            val body = resp.body
                            if (resp.code >= 400 || body == null) return null
                            val ct = resp.header("Content-Type")
                            var safeCt = if (ct != null && LocalProxy.safe(ct)) ct else "video/mp2t"
                            val expectedLen = parseOkHttpContentLength(resp)
                            var bytes = readAllBounded(body.byteStream(), 4 * 1024 * 1024)
                            if (bytes.isEmpty() || (expectedLen > 0 && bytes.size < expectedLen)) {
                                return null
                            }
                    val finalPath =
                        QUERY_OR_HASH_PAT.split(resp.request.url.toString(), 2)[0]
                            .lowercase(Locale.ROOT)
                    val skipProbe =
                        finalPath.endsWith(".m4s") ||
                            finalPath.endsWith(".mp4") ||
                            finalPath.endsWith(".key") ||
                            finalPath.endsWith(".vtt")
                    if (!skipProbe) {
                        val syncOff = findTsSyncOffset(bytes, bytes.size)
                        if (syncOff > 0 && syncOff < bytes.size) {
                            val stripped = ByteArray(bytes.size - syncOff)
                            System.arraycopy(bytes, syncOff, stripped, 0, stripped.size)
                            bytes = stripped
                            safeCt = "video/mp2t"
                        }
                    }
                            KinoHlsPrefetcher.CachedSegment(bytes, safeCt)
                        }
                    } catch (_: Throwable) {
                        null
                    }
                }
            },
        )
    }

    @Throws(IOException::class)
    private fun servePlaylist(
        session: Session,
        targetUrl: String,
        method: String,
        out: OutputStream,
    ): Boolean {
        MediaDiskCache.openUpstreamCall(targetUrl, session.headers, null).use { up ->
            val resp = up.response
            val code = resp.code
            val finalUrl = resp.request.url.toString()
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream playlist HTTP $code")
                return false
            }
            val body = resp.body
            val rawBytes =
                if (body != null) readAllBounded(body.byteStream(), 8 * 1024 * 1024)
                else ByteArray(0)
            val text = String(rawBytes, StandardCharsets.UTF_8)
            val warmSegIds = intArrayOf(-1, -1)
            val rewritten =
                rewritePlaylist(text, finalUrl, session.stripAds) { resolved, isPlaylist, isRaw ->
                    val id = session.registerUrl(resolved)
                    if (!isPlaylist && !isRaw) {
                        if (warmSegIds[0] < 0) warmSegIds[0] = id
                        else if (warmSegIds[1] < 0) warmSegIds[1] = id
                    }
                    buildLocalUrl(if (isPlaylist) "/hls" else "/seg", session.id, id, isRaw)
                }
            val payload = rewritten.toByteArray(StandardCharsets.UTF_8)
            val headers =
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\n" +
                    "Connection: close\r\n" +
                    "Content-Length: ${payload.size}\r\n\r\n"
            out.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
            if ("HEAD" != method) {
                out.write(payload)
            }
            out.flush()
            if ("HEAD" != method) {
                if (warmSegIds[0] >= 0) scheduleNextSegmentPrefetch(session, warmSegIds[0])
                if (warmSegIds[1] >= 0) scheduleNextSegmentPrefetch(session, warmSegIds[1])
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
        val canCoalesce = "GET" == method && range == null && !raw
        val flightKey = if (canCoalesce) "${session.id}|$targetUrl" else null
        var joinedFlight: SegmentFlight? = null
        var ownFlight: SegmentFlight? = null
        if (flightKey != null) {
            val candidate = SegmentFlight()
            val existing = IN_FLIGHT_SEGMENTS.putIfAbsent(flightKey, candidate)
            if (existing != null) {
                existing.waiters.incrementAndGet()
                joinedFlight = existing
            } else {
                ownFlight = candidate
            }
        }
        if (joinedFlight != null) {
            try {
                if (joinedFlight.done.await(12, TimeUnit.SECONDS)) {
                    val data = joinedFlight.payload
                    if (data != null && joinedFlight.statusCode in 200..299) {
                        val mime = joinedFlight.contentType ?: "video/mp2t"
                        val head =
                            "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: $mime" +
                                "\r\nContent-Length: ${data.size}\r\n\r\n"
                        out.write(head.toByteArray(StandardCharsets.ISO_8859_1))
                        out.write(data)
                        out.flush()
                        return false
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        try {
            MediaDiskCache.openUpstreamCall(targetUrl, session.headers, range).use { up ->
                val resp = up.response
                val code = resp.code
                if (code >= 400) {
                    LocalProxy.simple(out, code, "Upstream segment HTTP $code")
                    return false
                }
                val contentType = resp.header("Content-Type")
                val upstreamLength = parseOkHttpContentLength(resp)
                val contentRange = resp.header("Content-Range")
                if ("HEAD" == method) {
                    val head =
                        StringBuilder("HTTP/1.1 ")
                            .append(code)
                            .append(if (code == 206) " Partial Content" else " OK")
                            .append("\r\nConnection: close\r\nContent-Type: ")
                            .append(
                                if (contentType != null && LocalProxy.safe(contentType)) contentType
                                else "video/mp2t",
                            )
                            .append("\r\n")
                    if (upstreamLength >= 0) {
                        head.append("Content-Length: ").append(upstreamLength).append("\r\n")
                    }
                    head.append("\r\n")
                    out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
                    out.flush()
                    return false
                }

                val finalUrl = resp.request.url.toString()
                val lowerPath = QUERY_OR_HASH_PAT.split(finalUrl, 2)[0].lowercase(Locale.ROOT)
                val nonZeroRange = range != null && !range.trim().startsWith("bytes=0-", ignoreCase = true)
                val skipProbe =
                    raw ||
                        nonZeroRange ||
                        lowerPath.endsWith(".m4s") ||
                        lowerPath.endsWith(".mp4") ||
                        lowerPath.endsWith(".key") ||
                        lowerPath.endsWith(".vtt")

                val body = resp.body
                val baseStream: InputStream =
                    body?.byteStream() ?: ByteArrayInputStream(ByteArray(0))
                baseStream.use { upstream ->
                    var bodyStream: InputStream = upstream
                    var strippedOffset = 0
                    if (!skipProbe) {
                        val probe = ByteArray(PROBE_LIMIT)
                        val filled = readFullyUpTo(upstream, probe, probe.size)
                        strippedOffset = findTsSyncOffset(probe, filled)
                        val prefixStream =
                            ByteArrayInputStream(
                                probe,
                                strippedOffset,
                                maxOf(0, filled - strippedOffset),
                            )
                        bodyStream = SequenceInputStream(prefixStream, upstream)
                    }

                    val responseMime =
                        if (strippedOffset > 0) {
                            "video/mp2t"
                        } else if (contentType != null && LocalProxy.safe(contentType)) {
                            contentType
                        } else {
                            "video/mp2t"
                        }
                    val finalLength =
                        if (upstreamLength >= 0) maxOf(0L, upstreamLength - strippedOffset)
                        else -1L
                    val head =
                        StringBuilder("HTTP/1.1 ")
                            .append(code)
                            .append(if (code == 206) " Partial Content" else " OK")
                            .append("\r\nConnection: close\r\nContent-Type: ")
                            .append(responseMime)
                            .append("\r\n")
                    if (contentRange != null && strippedOffset == 0 && LocalProxy.safe(contentRange)) {
                        head.append("Content-Range: ").append(contentRange).append("\r\n")
                    }
                    if (finalLength >= 0) {
                        head.append("Content-Length: ").append(finalLength).append("\r\n\r\n")
                    } else {
                        head.append("Transfer-Encoding: chunked\r\n\r\n")
                    }
                    out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))

                    var flightCapture: ByteArrayOutputStream? =
                        if (ownFlight != null &&
                            (finalLength < 0 || finalLength <= SINGLE_FLIGHT_MAX_BYTES)
                        ) {
                            ByteArrayOutputStream(
                                if (finalLength > 0) minOf(finalLength, 256L * 1024L).toInt()
                                else 64 * 1024,
                            )
                        } else {
                            null
                        }
                    val buf = ByteArray(64 * 1024)
                    var completedFullBody = true
                    if (finalLength >= 0) {
                        var remaining = finalLength
                        while (remaining > 0) {
                            val n =
                                bodyStream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                            if (n == -1) break
                            if (n > 0) {
                                MediaDiskCache.recordUpstreamBytes(n)
                                out.write(buf, 0, n)
                                val cap = flightCapture
                                if (cap != null) {
                                    if (cap.size() + n <= SINGLE_FLIGHT_MAX_BYTES) {
                                        cap.write(buf, 0, n)
                                    } else {
                                        flightCapture = null
                                    }
                                }
                                remaining -= n
                            }
                        }
                        if (remaining > 0) {
                            completedFullBody = false
                        }
                    } else {
                        while (true) {
                            val n = bodyStream.read(buf)
                            if (n == -1) break
                            if (n == 0) continue
                            MediaDiskCache.recordUpstreamBytes(n)
                            out.write(
                                "${Integer.toHexString(n)}\r\n".toByteArray(StandardCharsets.US_ASCII),
                            )
                            out.write(buf, 0, n)
                            out.write(CRLF)
                            val cap = flightCapture
                            if (cap != null) {
                                if (cap.size() + n <= SINGLE_FLIGHT_MAX_BYTES) {
                                    cap.write(buf, 0, n)
                                } else {
                                    flightCapture = null
                                }
                            }
                        }
                        out.write(CHUNKED_EOF)
                    }
                    out.flush()
                    val cap = flightCapture
                    if (ownFlight != null &&
                        cap != null &&
                        completedFullBody &&
                        ownFlight.waiters.get() > 0
                    ) {
                        ownFlight.statusCode = code
                        ownFlight.contentType = responseMime
                        ownFlight.payload = cap.toByteArray()
                    }
                    return false
                }
            }
        } finally {
            if (ownFlight != null && flightKey != null) {
                IN_FLIGHT_SEGMENTS.remove(flightKey, ownFlight)
                ownFlight.done.countDown()
            }
        }
    }

    private fun parseOkHttpContentLength(resp: Response): Long {
        val header = resp.header("Content-Length")
        if (header != null) {
            try {
                return header.trim().toLong()
            } catch (_: NumberFormatException) {
            }
        }
        return resp.body?.contentLength() ?: -1L
    }

    @Throws(IOException::class)
    private fun readFullyUpTo(input: InputStream, dst: ByteArray, maxBytes: Int): Int {
        var total = 0
        while (total < maxBytes) {
            val n = input.read(dst, total, maxBytes - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    @Throws(IOException::class)
    private fun readAllBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(8192)
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            total += n
            if (total > maxBytes) throw IOException("HLS response too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
