// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media


import android.net.Uri
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.max
import kotlin.math.min

/**
 * Kotlin zero-download Blu-ray (UDF 2.50 / BDMV MPLS) and DVD (ISO-9660 / VIDEO_TS) streaming
 * engine. Mounts local or HTTP Range {@code .iso} files without full download and serves the main
 * feature as a seekable loopback HTTP 206 stream at {@code /iso/<id>/main.m2ts}.
 */
object KinoIsoEngine {
    private const val SECTOR_SIZE = 2048
    private const val M2TS_PACKET_SIZE = 192
    private const val TS_PACKET_SIZE = 188
    private const val SYNC_SCAN_PACKETS = 16
    private const val STREAM_CHUNK = 64 * 1024
    private const val MAX_SESSIONS = 2
    private const val SESSION_CACHE_TTL_MS = 5L * 60L * 1000L

    fun interface LogSink {
        fun warn(tag: String, message: String)
    }

    @Volatile
    private var logSink: LogSink? = null

    @JvmStatic
    fun setLogSink(sink: LogSink?) {
        logSink = sink
    }

    private fun logWarn(tag: String, msg: String) {
        try {
            logSink?.warn(tag, msg)
        } catch (_: Throwable) {
        }
        try {
            android.util.Log.w(tag, msg)
        } catch (_: Throwable) {
        }
    }

    internal fun align192(offset: Long): Long =
        if (offset <= 0L) 0L else offset - (offset % M2TS_PACKET_SIZE.toLong())

    private fun formatHex32(buf: ByteArray, len: Int): String {
        val n = min(32, min(len, buf.size))
        if (n <= 0) return "<empty>"
        val sb = StringBuilder(n * 3)
        for (i in 0 until n) {
            if (i > 0) sb.append(' ')
            sb.append(String.format(Locale.US, "%02X", buf[i].toInt() and 0xFF))
        }
        return sb.toString()
    }

    private val sessions = ConcurrentHashMap<String, IsoSession>()
    private val keyToSessionId = ConcurrentHashMap<String, String>()

    @JvmStatic
    fun isIsoSource(
        uri: Uri?,
        episodeName: String?,
        fileName: String?,
        declaredMime: String?
    ): Boolean {
        val mime = declaredMime?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (mime == "application/x-iso9660-image" || mime.contains("iso9660")) return true
        if (endsWithIso(uri?.path)) return true
        if (uri != null && uri.isHierarchical && uri.encodedQuery != null) {
            if (endsWithIso(uri.getQueryParameter("filename")) ||
                endsWithIso(uri.getQueryParameter("fileName")) ||
                endsWithIso(uri.getQueryParameter("name")) ||
                endsWithIso(uri.getQueryParameter("path"))
            ) {
                return true
            }
        }
        return endsWithIso(episodeName) || endsWithIso(fileName)
    }

    private fun endsWithIso(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        var clean = raw.trim().lowercase(Locale.ROOT)
        val q = clean.indexOf('?')
        if (q >= 0) clean = clean.substring(0, q)
        val h = clean.indexOf('#')
        if (h >= 0) clean = clean.substring(0, h)
        return clean.endsWith(".iso")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun mount(
        uri: Uri,
        requestHeaders: Map<String, String>?,
        proxyPort: Int,
        proxyToken: String
    ): String {
        if (proxyPort <= 0) throw IOException("LocalProxy not running")
        val cacheKey = buildSessionKey(uri, requestHeaders)
        val cachedId = keyToSessionId[cacheKey]
        if (cachedId != null) {
            val existing = sessions[cachedId]
            if (existing != null && !existing.aborted.get() && (System.currentTimeMillis() - existing.createdAtMs) < SESSION_CACHE_TTL_MS) {
                return "http://127.0.0.1:$proxyPort/iso/$cachedId/${existing.plan.virtualName}?_mm_token=$proxyToken"
            }
            keyToSessionId.remove(cacheKey, cachedId)
        }
        val reader = openReader(uri, requestHeaders)
        try {
            val cachedPlan = peekCachedPlan(cacheKey)
            val plan = cachedPlan ?: parseIso(reader)
            if (plan == null || plan.segments.isEmpty() || plan.totalLength <= 0L) {
                reader.close()
                throw IOException("No playable BDMV or VIDEO_TS stream found in ISO")
            }
            if (cachedPlan == null) {
                storeCachedPlan(cacheKey, plan)
            }
            reader.enableStreamingMode()
            val firstSeg = plan.segments.firstOrNull()
            if (firstSeg != null && firstSeg.length > 0L) {
                reader.warmStart(firstSeg.isoOffset)
            }
            evictOldSessions()
            val id = UUID.randomUUID().toString().replace("-", "")
            sessions[id] = IsoSession(id, reader, plan)
            keyToSessionId[cacheKey] = id
            return "http://127.0.0.1:$proxyPort/iso/$id/${plan.virtualName}?_mm_token=$proxyToken"
        } catch (e: Throwable) {
            runCatching { reader.close() }
            if (e is IOException) throw e
            throw IOException("Failed to mount ISO: ${e.message}", e)
        }
    }

    class IsoStreamMeta(
        @JvmField val pid: Int,
        @JvmField val languageCode: String,
        @JvmField val codecName: String,
        @JvmField val channelLayout: String,
        @JvmField val role: String,
    )

    private fun extractSession(mountedUrl: String?): IsoSession? {
        if (mountedUrl.isNullOrEmpty()) return null
        val idx = mountedUrl.indexOf("/iso/")
        if (idx < 0) return null
        val rest = mountedUrl.substring(idx + 5)
        val slash = rest.indexOf('/')
        val id = if (slash > 0) rest.substring(0, slash) else rest
        return sessions[id]
    }

    @JvmStatic
    fun getAudioMetadata(mountedUrl: String?): List<IsoStreamMeta> =
        extractSession(mountedUrl)?.plan?.audioStreams ?: emptyList()

    @JvmStatic
    fun getSubtitleMetadata(mountedUrl: String?): List<IsoStreamMeta> =
        extractSession(mountedUrl)?.plan?.pgsStreams ?: emptyList()

    @JvmStatic
    fun abortSession(mountedUrl: String?) {
        val session = extractSession(mountedUrl) ?: return
        session.aborted.set(true)
        for (stream in session.activeStreams) {
            runCatching { stream.close() }
        }
        session.activeStreams.clear()
        runCatching { session.reader.abortActiveCalls() }
        sessions.remove(session.id, session)
        val iter = keyToSessionId.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value == session.id) iter.remove()
        }
    }

    @JvmStatic
    fun describeSession(mountedUrl: String?): String {
        val s = extractSession(mountedUrl) ?: return "unknown"
        val gb = s.plan.totalLength.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val mplsPart = if (s.plan.mplsName.isNotEmpty()) "${s.plan.mplsName}, " else ""
        val durPart = if (s.plan.durationMinutes > 0) "${s.plan.durationMinutes}m, " else ""
        return String.format(
            Locale.US,
            "%s (%s%s%d segs, %.2f GiB, audio=%d, pgs=%d)",
            s.plan.kind,
            mplsPart,
            durPart,
            s.plan.segments.size,
            gb,
            s.plan.audioStreams.size,
            s.plan.pgsStreams.size
        )
    }

    private data class CachedIsoPlan(val plan: MountPlan, val cachedAtMs: Long)
    private val planCache = java.util.concurrent.ConcurrentHashMap<String, CachedIsoPlan>()
    private const val PLAN_CACHE_TTL_MS = 60L * 60L * 1000L

    private fun peekCachedPlan(cacheKey: String): MountPlan? {
        val hit = planCache[cacheKey] ?: return null
        if (System.currentTimeMillis() - hit.cachedAtMs > PLAN_CACHE_TTL_MS) {
            planCache.remove(cacheKey, hit)
            return null
        }
        return hit.plan
    }

    private fun storeCachedPlan(cacheKey: String, plan: MountPlan) {
        if (planCache.size >= 24) {
            var oldestKey: String? = null
            var oldestTime = Long.MAX_VALUE
            for (entry in planCache.entries) {
                if (entry.value.cachedAtMs < oldestTime) {
                    oldestTime = entry.value.cachedAtMs
                    oldestKey = entry.key
                }
            }
            if (oldestKey != null) planCache.remove(oldestKey)
        }
        planCache[cacheKey] = CachedIsoPlan(plan, System.currentTimeMillis())
    }

    private fun buildSessionKey(uri: Uri, headers: Map<String, String>?): String {
        val sb = StringBuilder(uri.toString())
        if (!headers.isNullOrEmpty()) {
            val keys = headers.keys.sorted()
            for (k in keys) {
                if (k.equals("range", ignoreCase = true)) continue
                sb.append('|').append(k.lowercase(Locale.ROOT)).append('=').append(headers[k].orEmpty())
            }
        }
        return sb.toString()
    }

    private fun evictOldSessions() {
        while (sessions.size >= MAX_SESSIONS) {
            val oldest = sessions.entries.minByOrNull { it.value.createdAtMs }?.key ?: break
            sessions.remove(oldest)?.let { runCatching { it.reader.close() } }
            val iter = keyToSessionId.entries.iterator()
            while (iter.hasNext()) {
                if (iter.next().value == oldest) iter.remove()
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun handleRoute(
        path: String?,
        method: String?,
        headers: Map<String, String>,
        out: OutputStream
    ): Boolean {
        if (path == null || !path.startsWith("/iso/")) return false
        val rest = path.substring(5)
        val slash = rest.indexOf('/')
        val id = if (slash > 0) rest.substring(0, slash) else rest
        val session = sessions[id]
        if (session == null) {
            writeStatus(out, 404, "ISO session not found")
            return false
        }
        val total = session.plan.totalLength
        var start = 0L
        var end = total - 1L
        var partial = false
        val rangeHeader = headers["range"]
        if (rangeHeader != null && rangeHeader.lowercase(Locale.ROOT).startsWith("bytes=")) {
            var spec = rangeHeader.substring(6).trim()
            val comma = spec.indexOf(',')
            if (comma >= 0) spec = spec.substring(0, comma).trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val a = spec.substring(0, dash).trim()
                val b = spec.substring(dash + 1).trim()
                runCatching {
                    if (a.isEmpty() && b.isNotEmpty()) {
                        start = max(0L, total - b.toLong())
                    } else {
                        start = a.toLong()
                        if (b.isNotEmpty()) end = min(total - 1L, b.toLong())
                    }
                    partial = true
                }
            }
        }
        if (partial && session.plan.kind.startsWith("BDMV") && !session.plan.bdav192 && start > 0L) {
            start = align192(start)
            if (end < start) end = min(total - 1L, start + M2TS_PACKET_SIZE - 1L)
        }
        if (start < 0L || start >= total || end < start) {
            val resp =
                "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    "Content-Range: bytes */$total\r\n" +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n"
            out.write(resp.toByteArray(StandardCharsets.US_ASCII))
            out.flush()
            return false
        }
        val length = end - start + 1L
        val sb = StringBuilder(256)
        sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: ").append(session.plan.mimeType).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        if (partial) {
            sb.append("Content-Range: bytes ").append(start).append('-').append(end)
                .append('/').append(total).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        out.flush()
        if ("HEAD".equals(method, ignoreCase = true)) return false

        streamVirtualRange(session, start, length, out)
        out.flush()
        return false
    }

    private fun readRawSegments(
        reader: IsoReader,
        segments: List<Segment>,
        rawOffset: Long,
        dst: ByteArray,
        wantLen: Int
    ): Int {
        var cursor = rawOffset
        var dstPos = 0
        var left = wantLen.toLong()
        for (seg in segments) {
            if (left <= 0L) break
            if (cursor >= seg.virtualEnd) continue
            val inSegOffset = max(0L, cursor - seg.virtualStart)
            var toRead = min(left, seg.length - inSegOffset)
            var isoPos = seg.isoOffset + inSegOffset
            while (toRead > 0L) {
                val want = min(toRead, (dst.size - dstPos).toLong()).toInt()
                if (want <= 0) break
                val got = reader.readAt(isoPos, dst, dstPos, want)
                if (got <= 0) return dstPos
                isoPos += got
                cursor += got
                dstPos += got
                left -= got
                toRead -= got
            }
        }
        return dstPos
    }

    private data class M2tsSyncProbe(
        val isBdav192: Boolean,
        val isTs188: Boolean,
        val syncOffset: Int,
        val first32Hex: String
    )

    private fun findBdav192SyncOffset(buf: ByteArray, len: Int, maxScanBytes: Int): Int {
        val limit = min(maxScanBytes, len - M2TS_PACKET_SIZE * 2 - 5)
        if (limit < 0) return -1
        for (off in 0..limit) {
            if ((buf[off + 4].toInt() and 0xFF) == 0x47 &&
                (buf[off + 4 + M2TS_PACKET_SIZE].toInt() and 0xFF) == 0x47 &&
                (buf[off + 4 + M2TS_PACKET_SIZE * 2].toInt() and 0xFF) == 0x47
            ) {
                return off
            }
        }
        return -1
    }

    private fun probeM2tsSync(reader: IsoReader, segments: List<Segment>): M2tsSyncProbe {
        val scanWindow = M2TS_PACKET_SIZE * SYNC_SCAN_PACKETS
        val sample = ByteArray(scanWindow + M2TS_PACKET_SIZE * 3)
        val got = readRawSegments(reader, segments, 0L, sample, sample.size)
        val hex32 = formatHex32(sample, got)
        if (got < M2TS_PACKET_SIZE * 2 + 5) {
            logWarn("BlurayIsoProxy", "疑似 AACS 加密原盘或扇区偏移异常 (read=$got, first32=$hex32)")
            return M2tsSyncProbe(false, false, -1, hex32)
        }
        if ((sample[4].toInt() and 0xFF) == 0x47 &&
            (sample[4 + M2TS_PACKET_SIZE].toInt() and 0xFF) == 0x47 &&
            (sample[4 + M2TS_PACKET_SIZE * 2].toInt() and 0xFF) == 0x47
        ) {
            return M2tsSyncProbe(true, false, 0, hex32)
        }
        if ((sample[0].toInt() and 0xFF) == 0x47 &&
            (sample[TS_PACKET_SIZE].toInt() and 0xFF) == 0x47 &&
            (sample[TS_PACKET_SIZE * 2].toInt() and 0xFF) == 0x47
        ) {
            return M2tsSyncProbe(false, true, 0, hex32)
        }
        val shifted = findBdav192SyncOffset(sample, got, scanWindow)
        if (shifted >= 0) {
            logWarn("BlurayIsoProxy", "BDMV .m2ts 首包偏移修正: syncOffset=$shifted bytes (first32=$hex32)")
            return M2tsSyncProbe(true, false, shifted, hex32)
        }
        logWarn("BlurayIsoProxy", "疑似 AACS 加密原盘或扇区偏移异常: 首 ${scanWindow}B 未命中 0x47 同步字节 (first32=$hex32)")
        return M2tsSyncProbe(false, false, -1, hex32)
    }

    private fun streamVirtualRange(
        session: IsoSession,
        virtualOffset: Long,
        remaining: Long,
        out: OutputStream
    ) {
        if (session.aborted.get()) return
        session.activeStreams.add(out)
        try {
            if (session.plan.bdav192) {
                val packetCount = session.plan.rawTotalLength / M2TS_PACKET_SIZE.toLong()
                val batchPackets = 512
                val rawBuf = ByteArray(batchPackets * M2TS_PACKET_SIZE)
                val tsBuf = ByteArray(batchPackets * TS_PACKET_SIZE)
                var pktIdx = virtualOffset / TS_PACKET_SIZE.toLong()
                var inPktOff = (virtualOffset % TS_PACKET_SIZE.toLong()).toInt()
                var left = remaining
                var persistentShift = 0
                while (left > 0L && pktIdx < packetCount && !session.aborted.get()) {
                    val pktsToRead = min(batchPackets.toLong(), packetCount - pktIdx).toInt()
                    val alignedRawOffset = align192(pktIdx * M2TS_PACKET_SIZE.toLong()) + persistentShift
                    val gotRaw = readRawSegments(
                        session.reader,
                        session.plan.segments,
                        alignedRawOffset,
                        rawBuf,
                        pktsToRead * M2TS_PACKET_SIZE
                    )
                    if (session.aborted.get()) return
                    var syncShift = 0
                    if (gotRaw >= 5 && (rawBuf[4].toInt() and 0xFF) != 0x47) {
                        val found = findBdav192SyncOffset(rawBuf, gotRaw, M2TS_PACKET_SIZE * SYNC_SCAN_PACKETS)
                        if (found < 0) {
                            val hex32 = formatHex32(rawBuf, gotRaw)
                            logWarn(
                                "BlurayIsoProxy",
                                "疑似 AACS 加密原盘或扇区偏移异常: seek offset=$alignedRawOffset 未命中 0x47 (first32=$hex32)"
                            )
                            return
                        }
                        syncShift = found
                        persistentShift += found
                    }
                    val usableRaw = gotRaw - syncShift
                    val gotPkts = usableRaw / M2TS_PACKET_SIZE
                    if (gotPkts <= 0) return
                    for (i in 0 until gotPkts) {
                        System.arraycopy(
                            rawBuf,
                            syncShift + i * M2TS_PACKET_SIZE + 4,
                            tsBuf,
                            i * TS_PACKET_SIZE,
                            TS_PACKET_SIZE
                        )
                    }
                    val avail = gotPkts * TS_PACKET_SIZE - inPktOff
                    if (avail <= 0) return
                    val emit = min(left, avail.toLong()).toInt()
                    out.write(tsBuf, inPktOff, emit)
                    inPktOff = 0
                    pktIdx += gotPkts
                    left -= emit
                }
                return
            }
            val buf = ByteArray(STREAM_CHUNK)
            var cursor = virtualOffset
            var left = remaining
            for (seg in session.plan.segments) {
                if (left <= 0L || session.aborted.get()) break
                if (cursor >= seg.virtualEnd) continue
                val inSegOffset = max(0L, cursor - seg.virtualStart)
                var toRead = min(left, seg.length - inSegOffset)
                var isoPos = seg.isoOffset + inSegOffset
                while (toRead > 0L && !session.aborted.get()) {
                    val want = min(buf.size.toLong(), toRead).toInt()
                    val got = session.reader.readAt(isoPos, buf, 0, want)
                    if (got <= 0 || session.aborted.get()) return
                    out.write(buf, 0, got)
                    isoPos += got
                    cursor += got
                    left -= got
                    toRead -= got
                }
            }
        } finally {
            session.activeStreams.remove(out)
        }
    }

    private fun writeStatus(out: OutputStream, code: Int, msg: String) {
        val body = msg.toByteArray(StandardCharsets.UTF_8)
        val header =
            "HTTP/1.1 $code $msg\r\nContent-Type: text/plain\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun openReader(uri: Uri, headers: Map<String, String>?): IsoReader {
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme == "file" || scheme.isEmpty()) {
            val path = uri.path ?: throw IOException("Empty ISO path")
            return LocalFileIsoReader(File(path))
        }
        if (scheme == "http" || scheme == "https") {
            return HttpRangeIsoReader(uri.toString(), headers)
        }
        throw IOException("Unsupported ISO scheme: $scheme")
    }

    private fun parseIso(reader: IsoReader): MountPlan? {
        val fs = tryMountUdf(reader) ?: tryMountIso9660(reader) ?: return null
        return buildBdmvPlan(reader, fs) ?: buildDvdPlan(fs)
    }

    private fun buildBdmvPlan(reader: IsoReader, fs: IsoFs): MountPlan? {
        val streams = fs.listDir("BDMV/STREAM") ?: return null
        val streamMap = linkedMapOf<String, FsEntry>()
        for (e in streams) {
            if (!e.isDir && e.size > 0L) streamMap[e.name.uppercase(Locale.ROOT)] = e
        }
        if (streamMap.isEmpty()) return null

        val largestStream = streamMap.values
            .filter { it.name.uppercase(Locale.ROOT).endsWith(".M2TS") }
            .maxByOrNull { it.size }
        val largestStreamBytes = largestStream?.size ?: 0L
        val halfLargestBytes = largestStreamBytes / 2L
        val minFeatureTicks = 300L * 45_000L // 5 minutes at 45 kHz
        val fastFeatureTicks = 2400L * 45_000L // 40 minutes at 45 kHz — instant early-exit threshold
        val playlists = runCatching { fs.listDir("BDMV/PLAYLIST").orEmpty() }
            .getOrDefault(emptyList())
            .filter { !it.isDir && it.name.uppercase(Locale.ROOT).endsWith(".MPLS") && it.size in 58L..(4L * 1024L * 1024L) }
            .sortedWith(compareByDescending<FsEntry> {
                val upper = it.name.uppercase(Locale.ROOT)
                upper == "00800.MPLS" || upper == "00000.MPLS" || upper == "00001.MPLS"
            }.thenByDescending { it.size })
            .take(24)
        var bestClips: List<String>? = null
        var bestMplsName = ""
        var bestAudioStreams: List<IsoStreamMeta> = emptyList()
        var bestPgsStreams: List<IsoStreamMeta> = emptyList()
        var bestBytes = -1L
        var bestTicks = -1L

        fun considerPlaylist(p: FsEntry, info: MplsInfo) {
            if (info.clips.isEmpty() || !info.clips.all { streamMap.containsKey("$it.M2TS") }) return
            val totalBytes = info.clips.distinct().sumOf { streamMap["$it.M2TS"]?.size ?: 0L }
            if (totalBytes <= 0L) return
            if (info.durationTicks < minFeatureTicks && totalBytes < halfLargestBytes) return
            if (largestStreamBytes >= 256L * 1024L * 1024L && totalBytes < halfLargestBytes) return
            val better = when {
                bestClips == null -> true
                totalBytes != bestBytes -> totalBytes > bestBytes
                else -> info.durationTicks > bestTicks
            }
            if (better) {
                bestBytes = totalBytes
                bestTicks = info.durationTicks
                bestClips = info.clips
                bestMplsName = p.name.uppercase(Locale.ROOT)
                bestAudioStreams = info.audioStreams
                bestPgsStreams = info.pgsStreams
            }
        }

        // Fast-path: probe canonical main-feature playlists first; exit immediately on a verified hit!
        var fastHit = false
        val remaining = mutableListOf<FsEntry>()
        for (p in playlists) {
            val up = p.name.uppercase(Locale.ROOT)
            if (!fastHit && (up == "00800.MPLS" || up == "00000.MPLS" || up == "00001.MPLS")) {
                val info = runCatching { parseMpls(fs.readFile(p)) }.getOrNull()
                if (info != null) {
                    considerPlaylist(p, info)
                    if (bestClips != null && bestBytes >= largestStreamBytes && bestTicks >= fastFeatureTicks) {
                        fastHit = true
                        break
                    }
                }
            } else {
                remaining.add(p)
            }
        }
        // Fallback: probe remaining top playlists in parallel (4-wide batches) instead of 256 serial HTTP calls.
        if (!fastHit && remaining.isNotEmpty()) {
            val parsedBatch = runBlocking(Dispatchers.IO) {
                remaining.chunked(4).flatMap { group ->
                    group.map { p ->
                        async {
                            p to runCatching { parseMpls(fs.readFile(p)) }.getOrNull()
                        }
                    }.awaitAll()
                }
            }
            for ((p, info) in parsedBatch) {
                if (info != null) considerPlaylist(p, info)
            }
        }
        val durationMinutes = if (bestTicks > 0L) (bestTicks / (45_000L * 60L)).toInt() else 0

        val chosen = mutableListOf<FsEntry>()
        if (bestClips != null && bestBytes >= halfLargestBytes) {
            for (clip in bestClips) streamMap["$clip.M2TS"]?.let { chosen.add(it) }
        }
        if (chosen.isEmpty() && largestStream != null) {
            bestMplsName = ""
            bestAudioStreams = emptyList()
            bestPgsStreams = emptyList()
            chosen.add(largestStream)
        }
        // Only fetch CLIPINF when MPLS STN_table did not already provide audio/PGS metadata (saves HTTP round-trips).
        if (bestAudioStreams.isEmpty() || bestPgsStreams.isEmpty()) {
            val firstClipKey = chosen.firstOrNull()?.name?.uppercase(Locale.ROOT)?.removeSuffix(".M2TS").orEmpty()
            if (firstClipKey.isNotEmpty()) {
                val clpiEntry = runCatching { fs.listDir("BDMV/CLIPINF").orEmpty() }
                    .getOrDefault(emptyList())
                    .firstOrNull { !it.isDir && it.name.equals("$firstClipKey.CLPI", ignoreCase = true) && it.size in 40L..(4L * 1024L * 1024L) }
                if (clpiEntry != null) {
                    val clpiParsed = runCatching { parseClpiProgramInfo(fs.readFile(clpiEntry)) }.getOrNull()
                    if (clpiParsed != null) {
                        bestAudioStreams = mergeStreamMeta(bestAudioStreams, clpiParsed.first)
                        bestPgsStreams = mergeStreamMeta(bestPgsStreams, clpiParsed.second)
                    }
                }
            }
        }
        if (chosen.isEmpty()) return null
        val rawPlan = buildPlan("BDMV", "main.m2ts", "video/mp2t", chosen).copy(
            mplsName = bestMplsName,
            durationMinutes = durationMinutes,
            audioStreams = bestAudioStreams,
            pgsStreams = bestPgsStreams,
        )
        if (rawPlan.segments.isEmpty() || rawPlan.totalLength <= 0L) return null
        val syncProbe = probeM2tsSync(reader, rawPlan.segments)
        if (!syncProbe.isBdav192 && !syncProbe.isTs188) {
            throw IOException("疑似 AACS 加密原盘或扇区偏移异常 (first32=${syncProbe.first32Hex})")
        }
        if (!syncProbe.isBdav192) return rawPlan
        val alignedSegments = mutableListOf<Segment>()
        var cursor = 0L
        for ((idx, entry) in chosen.withIndex()) {
            val clipShift = if (idx == 0) {
                syncProbe.syncOffset.toLong()
            } else if (syncProbe.syncOffset == 0) {
                // Standard BDAV 192-byte clips all align at byte 0; skip 15-30 redundant HTTP probes on seamless-branching discs!
                0L
            } else {
                val clipSegs = buildPlan("BDMV", entry.name, "video/mp2t", listOf(entry)).segments
                val clipBuf = ByteArray(M2TS_PACKET_SIZE * SYNC_SCAN_PACKETS + M2TS_PACKET_SIZE * 3)
                val clipGot = readRawSegments(reader, clipSegs, 0L, clipBuf, clipBuf.size)
                val found = if (clipGot >= 5 && (clipBuf[4].toInt() and 0xFF) == 0x47) {
                    0
                } else {
                    max(0, findBdav192SyncOffset(clipBuf, clipGot, M2TS_PACKET_SIZE * SYNC_SCAN_PACKETS))
                }
                found.toLong()
            }
            var skip = clipShift
            var left = align192(max(0L, entry.size - clipShift))
            for (ext in entry.extents) {
                if (left <= 0L) break
                if (skip >= ext.length) {
                    skip -= ext.length
                    continue
                }
                val extStart = ext.isoOffset + skip
                val extAvail = ext.length - skip
                skip = 0L
                val take = min(left, extAvail)
                if (take <= 0L) continue
                alignedSegments.add(Segment(cursor, cursor + take, extStart, take))
                cursor += take
                left -= take
            }
        }
        val packetCount = cursor / M2TS_PACKET_SIZE.toLong()
        if (packetCount <= 0L) return rawPlan
        return MountPlan(
            kind = "BDMV-TS",
            virtualName = "main.ts",
            mimeType = "video/mp2t",
            segments = alignedSegments,
            totalLength = packetCount * 188L,
            bdav192 = true,
            rawTotalLength = packetCount * 192L,
            mplsName = bestMplsName,
            durationMinutes = durationMinutes,
            audioStreams = bestAudioStreams,
            pgsStreams = bestPgsStreams,
        )
    }

    private fun buildDvdPlan(fs: IsoFs): MountPlan? {
        val vobs = fs.listDir("VIDEO_TS") ?: return null
        val groups = linkedMapOf<String, MutableList<FsEntry>>()
        for (e in vobs) {
            if (e.isDir || e.size <= 0L) continue
            val up = e.name.uppercase(Locale.ROOT)
            if (up.startsWith("VTS_") && up.endsWith(".VOB") && up.length == 12 && !up.endsWith("_0.VOB")) {
                groups.getOrPut(up.substring(4, 6)) { mutableListOf() }.add(e)
            }
        }
        val best = groups.values.maxByOrNull { g -> g.sumOf { it.size } } ?: return null
        if (best.isEmpty()) return null
        best.sortBy { it.name.uppercase(Locale.ROOT) }
        return buildPlan("DVD", "main.vob", "video/mpeg", best)
    }

    private fun buildPlan(
        kind: String,
        virtualName: String,
        mime: String,
        entries: List<FsEntry>
    ): MountPlan {
        val segments = mutableListOf<Segment>()
        var cursor = 0L
        for (entry in entries) {
            var left = entry.size
            for (ext in entry.extents) {
                if (left <= 0L) break
                val take = min(left, ext.length)
                if (take <= 0L) continue
                segments.add(Segment(cursor, cursor + take, ext.isoOffset, take))
                cursor += take
                left -= take
            }
        }
        return MountPlan(kind, virtualName, mime, segments, cursor)
    }

    private fun readEntryBytes(
        physicalReader: IsoReader,
        metaReader: IsoReader?,
        entry: FsEntry
    ): ByteArray {
        entry.inlineData?.let { return it }
        val out = ByteArray(entry.size.toInt())
        var pos = 0
        for (ext in entry.extents) {
            if (pos >= out.size) break
            val src = if (ext.inMetaPartition && metaReader != null) metaReader else physicalReader
            val want = min((out.size - pos).toLong(), ext.length).toInt()
            var got = 0
            while (got < want) {
                val n = src.readAt(ext.isoOffset + got, out, pos + got, want - got)
                if (n <= 0) break
                got += n
            }
            pos += got
        }
        return out
    }

    private fun parseMpls(data: ByteArray): MplsInfo? {
        if (data.size < 58) return null
        if (data[0] != 'M'.code.toByte() || data[1] != 'P'.code.toByte() ||
            data[2] != 'L'.code.toByte() || data[3] != 'S'.code.toByte()
        ) return null
        val playListStart = u32be(data, 8)
        if (playListStart <= 0 || playListStart + 10 > data.size) return null
        val numItems = u16be(data, playListStart + 6)
        var off = playListStart + 10
        val clips = mutableListOf<String>()
        var ticks = 0L
        var audioStreams: List<IsoStreamMeta> = emptyList()
        var pgsStreams: List<IsoStreamMeta> = emptyList()
        for (i in 0 until numItems) {
            if (off + 2 > data.size) break
            val itemLen = u16be(data, off)
            off += 2
            if (itemLen < 22 || off + itemLen > data.size) break
            val clipName = String(data, off, 5, StandardCharsets.US_ASCII).uppercase(Locale.ROOT)
            val inTime = u32beUnsigned(data, off + 12)
            val outTime = u32beUnsigned(data, off + 16)
            if (outTime > inTime) ticks += (outTime - inTime)
            clips.add(clipName)
            if (i == 0) {
                runCatching {
                    val parsed = parsePlayItemStn(data, off, off + itemLen)
                    audioStreams = parsed.first
                    pgsStreams = parsed.second
                }
            }
            off += itemLen
        }
        return MplsInfo(clips, ticks, audioStreams, pgsStreams)
    }

    private fun parsePlayItemStn(
        data: ByteArray,
        itemStart: Int,
        itemEnd: Int
    ): Pair<List<IsoStreamMeta>, List<IsoStreamMeta>> {
        if (itemStart + 34 > itemEnd) return Pair(emptyList(), emptyList())
        val isMultiAngle = ((data[itemStart + 10].toInt() and 0x10) != 0)
        var pos = itemStart + 32
        if (isMultiAngle) {
            if (pos + 2 > itemEnd) return Pair(emptyList(), emptyList())
            val numAngles = data[pos].toInt() and 0xFF
            pos += 2
            if (numAngles > 1) {
                pos += (numAngles - 1) * 10
            }
        }
        if (pos + 16 > itemEnd) return Pair(emptyList(), emptyList())
        val stnLen = u16be(data, pos)
        val stnEnd = min(itemEnd, pos + 2 + stnLen)
        val numVideo = data[pos + 4].toInt() and 0xFF
        val numAudio = data[pos + 5].toInt() and 0xFF
        val numPg = data[pos + 6].toInt() and 0xFF
        val numIg = data[pos + 7].toInt() and 0xFF
        val numSecAudio = data[pos + 8].toInt() and 0xFF
        var cur = pos + 16

        fun readStream(): Pair<Int, Pair<Int, ByteArray>>? {
            if (cur >= stnEnd) return null
            val entryLen = data[cur].toInt() and 0xFF
            cur += 1
            if (cur + entryLen > stnEnd) return null
            val streamType = if (entryLen >= 1) (data[cur].toInt() and 0xFF) else 0
            val pid = when (streamType) {
                1 -> if (entryLen >= 3) u16be(data, cur + 1) else 0
                2 -> if (entryLen >= 5) u16be(data, cur + 3) else 0
                3, 4 -> if (entryLen >= 4) u16be(data, cur + 2) else 0
                else -> if (entryLen >= 3) u16be(data, cur + 1) else 0
            }
            cur += entryLen
            if (cur >= stnEnd) return null
            val attrLen = data[cur].toInt() and 0xFF
            cur += 1
            if (cur + attrLen > stnEnd) return null
            val coding = if (attrLen >= 1) (data[cur].toInt() and 0xFF) else 0
            val attrBytes = data.copyOfRange(cur, cur + attrLen)
            cur += attrLen
            return Pair(pid, Pair(coding, attrBytes))
        }

        fun decodeAudioMeta(pid: Int, coding: Int, attr: ByteArray, isSecondary: Boolean): IsoStreamMeta {
            val fmt = if (attr.size >= 2) ((attr[1].toInt() ushr 4) and 0x0F) else 0
            val lang = if (attr.size >= 5) {
                String(attr, 2, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
            } else ""
            val codecName = when (coding) {
                0x80 -> "LPCM 无损"
                0x81 -> "Dolby Digital (AC-3)"
                0x82 -> "DTS"
                0x83 -> "Dolby TrueHD"
                0x84 -> "Dolby Digital Plus (E-AC-3)"
                0x85 -> "DTS-HD HR"
                0x86 -> "DTS-HD MA"
                0xA1 -> "Dolby Digital Plus"
                0xA2 -> "DTS Express"
                else -> ""
            }
            val channels = when (fmt) {
                1 -> "1.0"
                3 -> "2.0"
                6 -> "5.1"
                12 -> "7.1"
                else -> ""
            }
            val role = if (isSecondary || coding == 0xA1 || coding == 0xA2) "评论/副轨" else ""
            return IsoStreamMeta(pid, lang, codecName, channels, role)
        }

        repeat(numVideo) { readStream() }
        val audios = mutableListOf<IsoStreamMeta>()
        repeat(numAudio) {
            val st = readStream() ?: return@repeat
            audios.add(decodeAudioMeta(st.first, st.second.first, st.second.second, false))
        }
        val pgs = mutableListOf<IsoStreamMeta>()
        repeat(numPg) {
            val st = readStream() ?: return@repeat
            val pid = st.first
            val coding = st.second.first
            val attr = st.second.second
            val lang = if (attr.size >= 4) {
                String(attr, 1, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
            } else ""
            val label = if (coding == 0x92) "TextST 字幕" else "PGS 图形字幕"
            pgs.add(IsoStreamMeta(pid, lang, label, "", ""))
        }
        repeat(numIg) { readStream() }
        repeat(numSecAudio) {
            val st = readStream() ?: return@repeat
            audios.add(decodeAudioMeta(st.first, st.second.first, st.second.second, true))
        }
        return Pair(audios, pgs)
    }

    private fun parseClpiProgramInfo(data: ByteArray): Pair<List<IsoStreamMeta>, List<IsoStreamMeta>>? {
        if (data.size < 40) return null
        if (data[0] != 'H'.code.toByte() || data[1] != 'D'.code.toByte() ||
            data[2] != 'M'.code.toByte() || data[3] != 'V'.code.toByte()
        ) return null
        val progStart = u32be(data, 12)
        if (progStart <= 0 || progStart + 6 > data.size) return null
        val progLen = u32be(data, progStart)
        val progEnd = min(data.size, progStart + 4 + progLen)
        var off = progStart + 5
        if (off >= progEnd) return null
        val numPrograms = data[off].toInt() and 0xFF
        off += 1
        val audios = mutableListOf<IsoStreamMeta>()
        val pgs = mutableListOf<IsoStreamMeta>()
        for (p in 0 until numPrograms) {
            if (off + 8 > progEnd) break
            off += 6 // spn_program_sequence_start (4) + program_map_pid (2)
            val numStreams = data[off].toInt() and 0xFF
            off += 2 // num_streams_in_ps (1) + num_groups (1)
            for (s in 0 until numStreams) {
                if (off + 3 > progEnd) break
                val pid = u16be(data, off)
                off += 2
                val attrLen = data[off].toInt() and 0xFF
                off += 1
                if (off + attrLen > progEnd) break
                val coding = if (attrLen >= 1) (data[off].toInt() and 0xFF) else 0
                when (coding) {
                    in 0x80..0x86, 0xA1, 0xA2 -> {
                        val fmt = if (attrLen >= 2) ((data[off + 1].toInt() ushr 4) and 0x0F) else 0
                        val lang = if (attrLen >= 5) {
                            String(data, off + 2, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
                        } else ""
                        val codecName = when (coding) {
                            0x80 -> "LPCM 无损"
                            0x81 -> "Dolby Digital (AC-3)"
                            0x82 -> "DTS"
                            0x83 -> "Dolby TrueHD"
                            0x84 -> "Dolby Digital Plus (E-AC-3)"
                            0x85 -> "DTS-HD HR"
                            0x86 -> "DTS-HD MA"
                            0xA1 -> "Dolby Digital Plus"
                            0xA2 -> "DTS Express"
                            else -> ""
                        }
                        val ch = when (fmt) { 1 -> "1.0"; 3 -> "2.0"; 6 -> "5.1"; 12 -> "7.1"; else -> "" }
                        val role = if (coding == 0xA1 || coding == 0xA2) "评论/副轨" else ""
                        audios.add(IsoStreamMeta(pid, lang, codecName, ch, role))
                    }
                    0x90, 0x91, 0x92 -> {
                        val lang = if (attrLen >= 4) {
                            String(data, off + 1, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
                        } else ""
                        val label = if (coding == 0x92) "TextST 字幕" else "PGS 图形字幕"
                        pgs.add(IsoStreamMeta(pid, lang, label, "", ""))
                    }
                }
                off += attrLen
            }
        }
        return Pair(audios, pgs)
    }

    private fun mergeStreamMeta(
        primary: List<IsoStreamMeta>,
        secondary: List<IsoStreamMeta>
    ): List<IsoStreamMeta> {
        if (primary.isEmpty()) return secondary
        if (secondary.isEmpty()) return primary
        val byPid = secondary.associateBy { it.pid }
        val merged = primary.map { p ->
            val s = byPid[p.pid]
            if (s == null) p else IsoStreamMeta(
                pid = p.pid,
                languageCode = p.languageCode.ifEmpty { s.languageCode },
                codecName = p.codecName.ifEmpty { s.codecName },
                channelLayout = p.channelLayout.ifEmpty { s.channelLayout },
                role = p.role.ifEmpty { s.role }
            )
        }.toMutableList()
        val seenPids = merged.map { it.pid }.toHashSet()
        for (s in secondary) {
            if (s.pid !in seenPids) merged.add(s)
        }
        return merged
    }

    private fun tryMountUdf(reader: IsoReader): IsoFs? {
        return try {
            val avdp = reader.readSector(256) ?: return null
            if (u16le(avdp, 0) != 2) return null
            val mvdsLen = u32le(avdp, 16).toInt()
            val mvdsLoc = u32le(avdp, 20).toInt()
            val sectors = min(64, max(1, mvdsLen / SECTOR_SIZE))
            var partStart = -1L
            var fsdBlock = -1
            var fsdPartRef = 0
            var metaFileLoc = -1L
            var metaMirrorLoc = -1L
            var metaPartIndex = -1

            for (i in 0 until sectors) {
                val sec = reader.readSector((mvdsLoc + i).toLong()) ?: break
                when (u16le(sec, 0)) {
                    8 -> break
                    5 -> partStart = u32le(sec, 188)
                    6 -> {
                        fsdBlock = u32le(sec, 252).toInt()
                        fsdPartRef = u16le(sec, 256)
                        val mtLen = u32le(sec, 264).toInt()
                        val nPm = u32le(sec, 268).toInt()
                        var off = 440
                        var pmIdx = 0
                        while (pmIdx < nPm && off + 2 <= min(sec.size, 440 + mtLen)) {
                            val mapType = sec[off].toInt() and 0xFF
                            val mapLen = sec[off + 1].toInt() and 0xFF
                            if (mapLen <= 0 || off + mapLen > sec.size) break
                            if (mapType == 2 && mapLen >= 64) {
                                val id = String(sec, off + 5, 22, StandardCharsets.US_ASCII)
                                if (id.contains("UDF Metadata")) {
                                    metaPartIndex = pmIdx
                                    metaFileLoc = u32le(sec, off + 40)
                                    metaMirrorLoc = u32le(sec, off + 44)
                                }
                            }
                            off += mapLen
                            pmIdx++
                        }
                    }
                }
            }
            if (partStart < 0L || fsdBlock < 0) return null

            var metaReader: IsoReader? = null
            if (metaPartIndex >= 0 && (fsdPartRef == metaPartIndex || metaFileLoc in 0L until 0xFFFFFFFFL)) {
                val loc = when {
                    metaFileLoc in 0L until 0xFFFFFFFFL -> metaFileLoc
                    metaMirrorLoc in 0L until 0xFFFFFFFFL -> metaMirrorLoc
                    else -> -1L
                }
                if (loc >= 0L) {
                    val metaEntry = parseUdfFileEntry(reader, partStart, -1, "meta", false, loc.toInt(), usePhysicalOffset = true)
                    if (metaEntry != null && metaEntry.extents.isNotEmpty()) {
                        metaReader = ExtentIsoReader(reader, metaEntry.extents)
                    }
                }
            }

            val activeMetaReader = metaReader ?: reader
            val fsdSectorIdx = if (metaReader != null && fsdPartRef == metaPartIndex) fsdBlock.toLong() else (partStart + fsdBlock)
            var fsd = activeMetaReader.readSector(fsdSectorIdx)
            if ((fsd == null || u16le(fsd, 0) != 256) && metaReader != null) {
                // Fallback to physical partition if FSD wasn't in metadata partition
                fsd = reader.readSector(partStart + fsdBlock)
                if (fsd != null && u16le(fsd, 0) == 256) {
                    metaReader = null
                }
            }
            if (fsd == null || u16le(fsd, 0) != 256) {
                android.util.Log.w("KinoIsoEngine", "UDF FSD tag mismatch (partStart=$partStart, fsdBlock=$fsdBlock, meta=${metaReader != null})")
                return null
            }
            val rootIcb = u32le(fsd, 404).toInt()
            UdfFs(reader, metaReader, partStart, metaPartIndex, rootIcb)
        } catch (t: Throwable) {
            android.util.Log.w("KinoIsoEngine", "tryMountUdf error: ${t.message}")
            null
        }
    }

    private fun parseUdfFileEntry(
        secReader: IsoReader,
        partStart: Long,
        metaPartIndex: Int,
        name: String,
        isDir: Boolean,
        icbBlock: Int,
        usePhysicalOffset: Boolean
    ): FsEntry? {
        val sectorNum = if (usePhysicalOffset) partStart + icbBlock else icbBlock.toLong()
        val sec = secReader.readSector(sectorNum) ?: return null
        val extended = when (u16le(sec, 0)) {
            261 -> false
            266 -> true
            else -> return null
        }
        val adType = u16le(sec, 34) and 0x07
        val infoLen = u64le(sec, 56)
        val lEa = u32le(sec, if (extended) 208 else 168).toInt()
        var lAd = u32le(sec, if (extended) 212 else 172).toInt()
        val adOff = (if (extended) 216 else 176) + lEa
        if (adOff + lAd > sec.size) lAd = max(0, sec.size - adOff)

        if (adType == 3) {
            val inline = sec.copyOfRange(adOff, adOff + min(infoLen.toInt(), lAd))
            return FsEntry(name, isDir, inline.size.toLong(), emptyList(), inline, icbBlock)
        }
        val extents = mutableListOf<Extent>()
        val step = if (adType == 0) 8 else if (adType == 1) 16 else 0
        if (step > 0) {
            var curBuf = sec
            var curOff = adOff
            var curLen = lAd
            var chainDepth = 0
            while (chainDepth < 64) {
                var continued = false
                var p = curOff
                while (p + step <= curOff + curLen) {
                    val rawLen = u32le(curBuf, p)
                    val extType = (rawLen ushr 30).toInt() and 0x03
                    val len = rawLen and 0x3FFFFFFFL
                    val loc = u32le(curBuf, p + 4)
                    val inMeta = when {
                        usePhysicalOffset || metaPartIndex < 0 -> false
                        adType == 1 -> u16le(curBuf, p + 8) == metaPartIndex
                        else -> isDir
                    }
                    val baseOffset = if (inMeta) 0L else partStart
                    if (extType == 3 && len > 0L) {
                        val nextSecNum = if (usePhysicalOffset) partStart + loc else loc
                        val nextSec = secReader.readSector(nextSecNum)
                        if (nextSec != null && u16le(nextSec, 0) == 258) {
                            val contAdLen = min(u32le(nextSec, 20).toInt(), max(0, nextSec.size - 24))
                            curBuf = nextSec
                            curOff = 24
                            curLen = contAdLen
                            chainDepth++
                            continued = true
                        }
                        break
                    }
                    if (len > 0L && extType == 0) {
                        extents.add(Extent((baseOffset + loc) * SECTOR_SIZE, len, inMeta))
                    }
                    p += step
                }
                if (!continued) break
            }
        }
        return FsEntry(name, isDir, infoLen, extents, null, icbBlock)
    }

    private class ExtentIsoReader(
        private val backing: IsoReader,
        private val extents: List<Extent>
    ) : IsoReader {
        override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int {
            var cursor = 0L
            for (ext in extents) {
                if (offset < cursor + ext.length) {
                    val inExt = offset - cursor
                    val toRead = min(len.toLong(), ext.length - inExt).toInt()
                    return backing.readAt(ext.isoOffset + inExt, dst, dstOff, toRead)
                }
                cursor += ext.length
            }
            return -1
        }

        override fun close() {}
    }

    private class UdfFs(
        private val physicalReader: IsoReader,
        private val metaReader: IsoReader?,
        private val partStart: Long,
        private val metaPartIndex: Int,
        private val rootIcb: Int
    ) : IsoFs {
        private val icbReader: IsoReader = metaReader ?: physicalReader

        override fun readFile(entry: FsEntry): ByteArray =
            readEntryBytes(physicalReader, metaReader, entry)

        override fun listDir(path: String): List<FsEntry>? {
            var icb = rootIcb
            for (part in path.split('/')) {
                if (part.isEmpty()) continue
                val match = readDir(icb).firstOrNull { it.isDir && it.name.equals(part, true) }
                    ?: return null
                icb = match.udfIcbBlock
            }
            return readDir(icb)
        }

        private fun readDir(dirIcb: Int): List<FsEntry> {
            val dirEntry = parseUdfFileEntry(icbReader, partStart, metaPartIndex, "dir", true, dirIcb, usePhysicalOffset = metaReader == null)
                ?: return emptyList()
            val dirBytes = readEntryBytes(physicalReader, metaReader, dirEntry)
            val out = mutableListOf<FsEntry>()
            var off = 0
            while (off + 38 <= dirBytes.size) {
                if (u16le(dirBytes, off) != 257) break
                val chars = dirBytes[off + 18].toInt() and 0xFF
                val lFi = dirBytes[off + 19].toInt() and 0xFF
                val childIcb = u32le(dirBytes, off + 24).toInt()
                val lIu = u16le(dirBytes, off + 36)
                val nameOff = off + 38 + lIu
                if (nameOff + lFi > dirBytes.size) break
                val isParent = (chars and 0x08) != 0
                val isDeleted = (chars and 0x04) != 0
                val isDir = (chars and 0x02) != 0
                if (!isParent && !isDeleted && lFi > 0) {
                    val name = decodeOstaCs0(dirBytes, nameOff, lFi)
                    if (name.isNotEmpty()) {
                        parseUdfFileEntry(icbReader, partStart, metaPartIndex, name, isDir, childIcb, usePhysicalOffset = metaReader == null)
                            ?.let { out.add(it) }
                    }
                }
                val recLen = ((38 + lIu + lFi) + 3) and 3.inv()
                if (recLen <= 0) break
                off += recLen
            }
            return out
        }

        private fun decodeOstaCs0(data: ByteArray, off: Int, len: Int): String {
            if (len <= 1) return ""
            return when (data[off].toInt() and 0xFF) {
                8 -> String(data, off + 1, len - 1, StandardCharsets.ISO_8859_1)
                16 -> String(data, off + 1, len - 1, StandardCharsets.UTF_16BE)
                else -> String(data, off, len, StandardCharsets.ISO_8859_1)
            }
        }
    }

    private fun tryMountIso9660(reader: IsoReader): IsoFs? {
        return try {
            val pvd = reader.readSector(16) ?: return null
            if (pvd[0] != 1.toByte() || pvd[1] != 'C'.code.toByte() || pvd[2] != 'D'.code.toByte() ||
                pvd[3] != '0'.code.toByte() || pvd[4] != '0'.code.toByte() || pvd[5] != '1'.code.toByte()
            ) return null
            Iso9660Fs(reader, u32le(pvd, 158), u32le(pvd, 166))
        } catch (_: IOException) {
            null
        }
    }

    private class Iso9660Fs(
        private val reader: IsoReader,
        private val rootLba: Long,
        private val rootSize: Long
    ) : IsoFs {
        override fun readFile(entry: FsEntry): ByteArray = readEntryBytes(reader, null, entry)
        override fun listDir(path: String): List<FsEntry>? {
            var lba = rootLba
            var size = rootSize
            for (part in path.split('/')) {
                if (part.isEmpty()) continue
                val match = readDir(lba, size).firstOrNull { it.isDir && it.name.equals(part, true) }
                    ?: return null
                val firstExt = match.extents.firstOrNull() ?: return null
                lba = firstExt.isoOffset / SECTOR_SIZE
                size = match.size
            }
            return readDir(lba, size)
        }

        private fun readDir(lba: Long, size: Long): List<FsEntry> {
            val len = min(size, 2L * 1024L * 1024L).toInt()
            val data = ByteArray(len)
            var got = 0
            while (got < len) {
                val n = reader.readAt(lba * SECTOR_SIZE + got, data, got, len - got)
                if (n <= 0) break
                got += n
            }
            val out = mutableListOf<FsEntry>()
            var off = 0
            while (off < got) {
                val recLen = data[off].toInt() and 0xFF
                if (recLen == 0) {
                    off = ((off / SECTOR_SIZE) + 1) * SECTOR_SIZE
                    continue
                }
                if (off + recLen > got || recLen < 34) break
                val extLba = u32le(data, off + 2)
                val extSize = u32le(data, off + 10)
                val flags = data[off + 25].toInt() and 0xFF
                val idLen = data[off + 32].toInt() and 0xFF
                if (idLen > 0 && off + 33 + idLen <= got) {
                    if (!(idLen == 1 && (data[off + 33] == 0.toByte() || data[off + 33] == 1.toByte()))) {
                        var raw = String(data, off + 33, idLen, StandardCharsets.ISO_8859_1)
                        val semi = raw.indexOf(';')
                        if (semi >= 0) raw = raw.substring(0, semi)
                        if (raw.endsWith('.')) raw = raw.dropLast(1)
                        out.add(
                            FsEntry(
                                raw,
                                (flags and 2) != 0,
                                extSize,
                                listOf(Extent(extLba * SECTOR_SIZE, extSize)),
                                null,
                                0
                            )
                        )
                    }
                }
                off += recLen
            }
            return out
        }
    }

    private interface IsoReader : Closeable {
        fun enableStreamingMode() {}
        fun warmStart(firstIsoOffset: Long) {}
        fun abortActiveCalls() {}

        @Throws(IOException::class)
        fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int

        @Throws(IOException::class)
        fun readSector(lba: Long): ByteArray? {
            val sec = ByteArray(SECTOR_SIZE)
            var got = 0
            while (got < SECTOR_SIZE) {
                val n = readAt(lba * SECTOR_SIZE + got, sec, got, SECTOR_SIZE - got)
                if (n <= 0) return null
                got += n
            }
            return sec
        }
    }

    private class LocalFileIsoReader(file: File) : IsoReader {
        private val raf = RandomAccessFile(file, "r")

        @Synchronized
        override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int {
            raf.seek(offset)
            return raf.read(dst, dstOff, len)
        }

        override fun close() = raf.close()
    }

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

    private val sharedIsoHttpClient: OkHttpClient by lazy {
        val disp = okhttp3.Dispatcher().apply {
            maxRequests = 12
            maxRequestsPerHost = 6
        }
        OkHttpClient.Builder()
            .dispatcher(disp)
            .connectionPool(okhttp3.ConnectionPool(6, 45, TimeUnit.SECONDS))
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private class HttpRangeIsoReader(
        private val url: String,
        headers: Map<String, String>?
    ) : IsoReader {
        private val reqHeaders: Map<String, String> = headers?.toMap() ?: emptyMap()
        private val blockSize = 1024 * 1024 // 1 MiB blocks halve HTTP Range round-trips for 4K UHD Blu-ray
        private val maxBlocks = 6 // 6 MiB bounded sliding read-ahead window (32-bit 192MB heap safe)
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
                if (streamingMode) {
                    prefetchAhead(idx + 1L)
                    prefetchAhead(idx + 2L)
                    prefetchAhead(idx + 3L)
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
            if (blockIdx < 0L) return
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
            val reqBuilder = Request.Builder().url(url)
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
                        try { Thread.sleep(250L) } catch (_: InterruptedException) { break }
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
    }

    private interface IsoFs {
        @Throws(IOException::class)
        fun listDir(path: String): List<FsEntry>?

        @Throws(IOException::class)
        fun readFile(entry: FsEntry): ByteArray
    }

    private data class Extent(val isoOffset: Long, val length: Long, val inMetaPartition: Boolean = false)

    private class FsEntry(
        val name: String,
        val isDir: Boolean,
        val size: Long,
        val extents: List<Extent>,
        val inlineData: ByteArray?,
        val udfIcbBlock: Int
    )

    private data class Segment(
        val virtualStart: Long,
        val virtualEnd: Long,
        val isoOffset: Long,
        val length: Long
    )

    private data class MountPlan(
        val kind: String,
        val virtualName: String,
        val mimeType: String,
        val segments: List<Segment>,
        val totalLength: Long,
        val bdav192: Boolean = false,
        val rawTotalLength: Long = totalLength,
        val mplsName: String = "",
        val durationMinutes: Int = 0,
        val audioStreams: List<IsoStreamMeta> = emptyList(),
        val pgsStreams: List<IsoStreamMeta> = emptyList()
    )

    private data class MplsInfo(
        val clips: List<String>,
        val durationTicks: Long,
        val audioStreams: List<IsoStreamMeta> = emptyList(),
        val pgsStreams: List<IsoStreamMeta> = emptyList()
    )

    private class IsoSession(
        val id: String,
        val reader: IsoReader,
        val plan: MountPlan,
        val createdAtMs: Long = System.currentTimeMillis(),
        val aborted: AtomicBoolean = AtomicBoolean(false),
        val activeStreams: MutableSet<Closeable> = Collections.newSetFromMap(ConcurrentHashMap<Closeable, Boolean>())
    )

    private fun u16le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun u32le(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24)

    private fun u64le(b: ByteArray, o: Int): Long = u32le(b, o) or (u32le(b, o + 4) shl 32)

    private fun u16be(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun u32be(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun u32beUnsigned(b: ByteArray, o: Int): Long = u32be(b, o).toLong() and 0xFFFFFFFFL
}
