// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media


import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.Request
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
    private const val STREAM_CHUNK = 256 * 1024
    private const val MAX_SESSIONS = 2
    private const val SESSION_CACHE_TTL_MS = 5L * 60L * 1000L

    fun interface LogSink {
        fun warn(tag: String, message: String)
    }

    internal val upstreamBytesCounter = java.util.concurrent.atomic.AtomicLong(0L)

    @JvmStatic
    fun totalUpstreamBytes(): Long = upstreamBytesCounter.get()

    @Volatile
    private var lastSliceWarnMs: Long = 0L

    internal fun logSliceWarnThrottled(msg: String) {
        val now = System.currentTimeMillis()
        if (now - lastSliceWarnMs >= 3000L) {
            lastSliceWarnMs = now
            logWarn("UpstreamHttp", msg)
        }
    }

    @Volatile
    private var logSink: LogSink? = null

    @JvmStatic
    fun setLogSink(sink: LogSink?) {
        logSink = sink
    }

    internal fun logWarn(tag: String, msg: String) {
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

    internal fun formatHex32(buf: ByteArray, len: Int): String {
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
        if (mime == "application/x-iso9660-image" || mime.contains("iso9660") || mime == "video/x-iso" || mime.endsWith("/x-iso")) return true
        if (endsWithIso(uri?.path)) return true
        if (uri != null && uri.isHierarchical && uri.encodedQuery != null) {
            if (endsWithIso(uri.getQueryParameter("filename")) ||
                endsWithIso(uri.getQueryParameter("fileName")) ||
                endsWithIso(uri.getQueryParameter("name")) ||
                endsWithIso(uri.getQueryParameter("path"))
            ) {
                return true
            }
            val nestedUrl = uri.getQueryParameter("url")
            if (!nestedUrl.isNullOrBlank()) {
                if (endsWithIso(nestedUrl)) return true
                val inner = runCatching { Uri.parse(nestedUrl) }.getOrNull()
                if (inner != null && (endsWithIso(inner.path) ||
                        endsWithIso(inner.getQueryParameter("filename")) ||
                        endsWithIso(inner.getQueryParameter("fileName")) ||
                        endsWithIso(inner.getQueryParameter("name")))
                ) {
                    return true
                }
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
        if (clean.endsWith(".iso")) return true
        val idx = clean.indexOf(".iso")
        if (idx > 0 && idx + 4 < clean.length) {
            val next = clean[idx + 4]
            if (next == ' ' || next == '[' || next == '(' || next == '·' || next == '|' || next == '-' || next == '_') {
                return true
            }
        }
        return false
    }

    /**
     * Lightweight 2 KiB magic probe to detect extensionless cloud-drive ISO direct links:
     * checks UDF AVDP at sector 256 (byte offset 524,288, tag == 2) or ISO-9660 PVD at sector 16
     * (byte offset 32,768, bytes 1..5 == "CD001").
     */
    private const val MAX_ENTRY_BYTES = 8L * 1024L * 1024L

    @Volatile
    private var lastDiagnosticMessage: String = ""

    @JvmStatic
    fun consumeLastDiagnosticMessage(): String {
        val msg = lastDiagnosticMessage
        lastDiagnosticMessage = ""
        return msg
    }

    /**
     * Detects pseudo-ISO files that are actually Matroska/WebM (EBML) or MP4/MOV containers
     * renamed with a .iso suffix, so the player can fall back to direct playback immediately.
     */
    @JvmStatic
    fun isPseudoIsoHeader(head: ByteArray?): Boolean {
        if (head == null || head.size < 8) return false
        val isEbml = (head[0].toInt() and 0xFF) == 0x1A &&
            (head[1].toInt() and 0xFF) == 0x45 &&
            (head[2].toInt() and 0xFF) == 0xDF &&
            (head[3].toInt() and 0xFF) == 0xA3
        if (isEbml) return true
        val isFtyp = head[4] == 'f'.code.toByte() &&
            head[5] == 't'.code.toByte() &&
            head[6] == 'y'.code.toByte() &&
            head[7] == 'p'.code.toByte()
        return isFtyp
    }

    @JvmStatic
    fun diagnoseFailureReason(t: Throwable?): String {
        val raw = t?.message.orEmpty()
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            raw.contains("安全上限") || lower.contains("outofmemory") ->
                "蓝光 ISO 元数据过大或异常，已中止加载防止闪退"
            lower.contains("403") || lower.contains("410") || lower.contains("forbidden") ->
                "网盘直链已失效或拒绝访问，请刷新重试"
            lower.contains("timeout") || lower.contains("timed out") ->
                "远程 ISO 读取超时，请检查网络或切换线路"
            lower.contains("not an iso") || lower.contains("no playlist") || lower.contains("bdmv") ->
                "未识别到有效蓝光/DVD 目录，已切换直连模式"
            else -> "远程 ISO 解析失败，已尝试切换直连模式"
        }
    }

    @JvmStatic
    fun probeIsIsoMagic(uri: Uri?, requestHeaders: Map<String, String>?): Boolean {
        if (uri == null) return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme == "file" || scheme.isEmpty()) {
            val path = uri.path ?: return false
            val f = File(path)
            if (!f.isFile || f.length() < 64L * 1024L) return false
            return runCatching {
                RandomAccessFile(f, "r").use { raf ->
                    val head = ByteArray(12)
                    if (raf.read(head) >= 8 && isPseudoIsoHeader(head)) {
                        lastDiagnosticMessage = "检测到伪 ISO（MKV/MP4 容器），已切换直连模式"
                        return@use false
                    }
                    if (f.length() >= 257L * SECTOR_SIZE) {
                        val avdp = ByteArray(16)
                        raf.seek(256L * SECTOR_SIZE)
                        if (raf.read(avdp) >= 2 && u16le(avdp, 0) == 2) return@use true
                    }
                    val pvd = ByteArray(16)
                    raf.seek(16L * SECTOR_SIZE)
                    raf.read(pvd) >= 6 &&
                        pvd[0] == 1.toByte() && pvd[1] == 'C'.code.toByte() && pvd[2] == 'D'.code.toByte() &&
                        pvd[3] == '0'.code.toByte() && pvd[4] == '0'.code.toByte() && pvd[5] == '1'.code.toByte()
                }
            }.getOrDefault(false)
        }
        if (scheme != "http" && scheme != "https") return false
        return runCatching {
            val probeClient = sharedIsoHttpClient.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
            fun fetchProbe(offset: Long, len: Int): ByteArray? {
                val rb = Request.Builder().url(uri.toString())
                var hasUa = false
                if (requestHeaders != null) {
                    for ((k, v) in requestHeaders) {
                        if (!k.equals("range", true) && !k.equals("host", true)) {
                            if (k.equals("user-agent", true)) hasUa = true
                            rb.header(k, v)
                        }
                    }
                }
                if (!hasUa) rb.header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36")
                rb.header("Range", "bytes=$offset-${offset + len - 1}")
                probeClient.newCall(rb.build()).execute().use { resp ->
                    if (resp.code != 206) return null
                    val body = resp.body ?: return null
                    val out = ByteArray(len)
                    body.byteStream().use { ins ->
                        var pos = 0
                        while (pos < len) {
                            val n = ins.read(out, pos, len - pos)
                            if (n < 0) break
                            pos += n
                        }
                        return if (pos >= 6) out.copyOf(pos) else null
                    }
                }
            }
            val avdp = fetchProbe(256L * SECTOR_SIZE, 16)
            if (avdp != null && avdp.size >= 2 && u16le(avdp, 0) == 2) return@runCatching true
            val pvd = fetchProbe(16L * SECTOR_SIZE, 16)
            pvd != null && pvd.size >= 6 &&
                pvd[0] == 1.toByte() && pvd[1] == 'C'.code.toByte() && pvd[2] == 'D'.code.toByte() &&
                pvd[3] == '0'.code.toByte() && pvd[4] == '0'.code.toByte() && pvd[5] == '1'.code.toByte()
        }.getOrDefault(false)
    }

    @Volatile
    private var planCacheDir: File? = null

    @Volatile
    private var lastMountedPlan: MountPlan? = null

    private val isoWatchdogExec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "kino-iso-pmt-watchdog").apply { isDaemon = true }
    }

    @Volatile private var startupFirstFrameDone = false
    @Volatile
    private var activePmtWatchdog: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile
    private var startupTimeoutListener: Runnable? = null

    @JvmStatic
    fun setPlanCacheDir(dir: File?) {
        KinoIsoPlanCache.setPlanCacheDir(dir)
    }

    @JvmStatic
    fun prewarm(
        uri: Uri,
        requestHeaders: Map<String, String>?,
        proxyPort: Int,
        proxyToken: String,
    ) {
        if (proxyPort <= 0) return
        runCatching { mount(uri, requestHeaders, proxyPort, proxyToken) }
    }

    /**
     * Arms an 8-second post-PMT early-exit watchdog (P1-4). If no video first frame renders
     * within 8 seconds of PMT parsing, logs IsoStartupTimeout and displays actionable bitrate
     * vs measured throughput guidance instead of waiting indefinitely.
     */
    @JvmStatic
    fun onIsoPmtParsed() {
        if (startupFirstFrameDone) return
        val prev = activePmtWatchdog
        activePmtWatchdog = null
        if (prev != null) {
            runCatching { prev.cancel(false) }
        }
        val baseBytes = upstreamBytesCounter.get()
        val plan = lastMountedPlan
        val avgMbps =
            if (plan != null && plan.totalLength > 0L && plan.durationMinutes > 0) {
                (plan.totalLength.toDouble() * 8.0) / (plan.durationMinutes.toDouble() * 60.0 * 1_000_000.0)
            } else {
                0.0
            }
        try {
            activePmtWatchdog =
                isoWatchdogExec.schedule(
                    {
                        val deltaBytes = max(0L, upstreamBytesCounter.get() - baseBytes)
                        val speedMBs = deltaBytes.toDouble() / (8.0 * 1024.0 * 1024.0)
                        val neededMBs = avgMbps / 8.0
                        val hint =
                            if (avgMbps > 0.5 && speedMBs >= neededMBs) {
                                String.format(
                                    Locale.US,
                                    "原盘多轨解析较慢（码率 %.1f Mbps，网速 %.2f MB/s 充足），正在自动精简音轨兼容起播…",
                                    avgMbps,
                                    speedMBs,
                                )
                            } else if (avgMbps > 0.5) {
                                String.format(
                                    Locale.US,
                                    "原盘平均码率 %.1f Mbps，当前链路实测 %.2f MB/s，建议切换 1080p 或换线",
                                    avgMbps,
                                    speedMBs,
                                )
                            } else {
                                String.format(
                                    Locale.US,
                                    "原盘起播较慢（实测 %.2f MB/s），建议切换 1080p 或换线",
                                    speedMBs,
                                )
                            }
                        logWarn("IsoStartupTimeout", hint)
                        KinoPlaybackStageTracker.setStage(hint)
                        if (avgMbps > 0.5 && speedMBs >= neededMBs) {
                            val cb = startupTimeoutListener
                            if (cb != null) {
                                runCatching { cb.run() }
                            }
                        }
                    },
                    8L,
                    TimeUnit.SECONDS,
                )
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun setStartupTimeoutListener(listener: Runnable?) {
        startupTimeoutListener = listener
    }

    @JvmStatic
    fun getLastMountedSignature(): String {
        val plan = lastMountedPlan ?: return ""
        return if (plan.totalLength > 0L) {
            "iso-sig:${plan.totalLength}:${plan.durationMinutes}"
        } else {
            ""
        }
    }

    @JvmStatic
    fun onIsoFirstFrameRendered() {
        startupFirstFrameDone = true
        val f = activePmtWatchdog
        activePmtWatchdog = null
        if (f != null) {
            runCatching { f.cancel(false) }
        }
    }

    private fun readIsoSignature(reader: IsoReader): String =
        KinoIsoPlanCache.readIsoSignature(reader)

    private fun loadDiskPlan(uri: Uri, expectedSig: String): MountPlan? =
        KinoIsoPlanCache.loadDiskPlan(uri, expectedSig)

    private fun saveDiskPlan(uri: Uri, avdpSig: String, plan: MountPlan) =
        KinoIsoPlanCache.saveDiskPlan(uri, avdpSig, plan)

    @JvmStatic
    @Throws(IOException::class)
    fun mount(
        uri: Uri,
        requestHeaders: Map<String, String>?,
        proxyPort: Int,
        proxyToken: String
    ): String {
        if (proxyPort <= 0) throw IOException("LocalProxy not running")
        startupFirstFrameDone = false
        val cacheKey = buildSessionKey(uri, requestHeaders)
        val cachedId = keyToSessionId[cacheKey]
        if (cachedId != null) {
            val existing = sessions[cachedId]
            if (existing != null && !existing.aborted.get() && (System.currentTimeMillis() - existing.createdAtMs) < SESSION_CACHE_TTL_MS) {
                lastMountedPlan = existing.plan
                return "http://127.0.0.1:$proxyPort/iso/$cachedId/${existing.plan.virtualName}?_mm_token=$proxyToken"
            }
            keyToSessionId.remove(cacheKey, cachedId)
        }
        val reader = openReader(uri, requestHeaders)
        try {
            var cachedPlan = peekCachedPlan(cacheKey)
            var avdpSig = ""
            if (cachedPlan == null && planCacheDir != null) {
                avdpSig = readIsoSignature(reader)
                cachedPlan = loadDiskPlan(uri, avdpSig)
            }
            val plan = cachedPlan ?: parseIso(reader)
            if (plan == null || plan.segments.isEmpty() || plan.totalLength <= 0L) {
                reader.close()
                throw IOException("No playable BDMV or VIDEO_TS stream found in ISO")
            }
            if (cachedPlan == null) {
                storeCachedPlan(cacheKey, plan)
                if (planCacheDir != null) {
                    if (avdpSig.isEmpty()) avdpSig = readIsoSignature(reader)
                    saveDiskPlan(uri, avdpSig, plan)
                }
            }
            lastMountedPlan = plan
            val planDurSec = if (plan.durationMinutes > 0) plan.durationMinutes.toLong() * 60L else 0L
            val planAvgBps = if (planDurSec > 0L && plan.totalLength > 0L) (plan.totalLength * 8L) / planDurSec else 0L
            reader.setBitrateHintBps(planAvgBps)
            reader.enableStreamingMode()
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
    fun getSeekIndex(mountedUrl: String?): IsoSeekIndex? =
        extractSession(mountedUrl)?.plan?.seekIndex

    private fun terminateSession(session: IsoSession) {
        session.aborted.set(true)
        for (stream in session.activeStreams) {
            runCatching { stream.close() }
        }
        session.activeStreams.clear()
        runCatching { session.reader.abortActiveCalls() }
        runCatching { session.reader.close() }
    }

    @JvmStatic
    fun abortSession(mountedUrl: String?) {
        val session = extractSession(mountedUrl) ?: return
        terminateSession(session)
        sessions.remove(session.id, session)
        val iter = keyToSessionId.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value == session.id) iter.remove()
        }
    }

    data class IsoRuntimeSnapshot(
        val avgBitrateBps: Long,
        val activeThreads: Int,
        val upstreamHost: String,
        val lastTtfbMs: Long,
        val segmentCount: Int,
        val lastSliceBytes: Int = 0,
        val totalRetries: Int = 0,
    )

    @JvmStatic
    fun getRuntimeSnapshot(mountedUrl: String?): IsoRuntimeSnapshot? {
        val s = extractSession(mountedUrl) ?: return null
        val durationSec =
            if (s.plan.durationMinutes > 0) s.plan.durationMinutes.toLong() * 60L else 0L
        val avgBps =
            if (durationSec > 0L && s.plan.totalLength > 0L) {
                (s.plan.totalLength * 8L) / durationSec
            } else {
                0L
            }
        val tier = NetdiskRangeReadAhead.resolveTierForMedia(s.plan.totalLength, avgBps)
        val host =
            runCatching {
                val u = s.reader.upstreamHostHint()
                if (!u.isNullOrEmpty()) u else "-"
            }.getOrDefault("-")
        val liveLanes = s.reader.liveLanes()
        return IsoRuntimeSnapshot(
            avgBitrateBps = avgBps,
            activeThreads = if (liveLanes > 0) liveLanes else tier.lanes,
            upstreamHost = host,
            lastTtfbMs = s.reader.lastTtfbMs(),
            segmentCount = s.plan.segments.size,
            lastSliceBytes = s.reader.lastSliceBytes(),
            totalRetries = s.reader.totalRetries(),
        )
    }

    @JvmStatic
    fun prefersMpvForUrl(mountedUrl: String?): Boolean =
        extractSession(mountedUrl)?.plan?.preferMpv == true

    @JvmStatic
    fun videoCodecSummary(mountedUrl: String?): String =
        extractSession(mountedUrl)?.plan?.videoCodecSummary.orEmpty()

    @JvmStatic
    fun describeSession(mountedUrl: String?): String {
        val s = extractSession(mountedUrl) ?: return "unknown"
        val gb = s.plan.totalLength.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val mplsPart = if (s.plan.mplsName.isNotEmpty()) "${s.plan.mplsName}, " else ""
        val durPart = if (s.plan.durationMinutes > 0) "${s.plan.durationMinutes}m, " else ""
        val codecPart = if (s.plan.videoCodecSummary.isNotEmpty()) ", codec=${s.plan.videoCodecSummary}" else ""
        return String.format(
            Locale.US,
            "%s (%s%s%d segs, %.2f GiB, audio=%d, pgs=%d, ep=%d%s)",
            s.plan.kind,
            mplsPart,
            durPart,
            s.plan.segments.size,
            gb,
            s.plan.audioStreams.size,
            s.plan.pgsStreams.size,
            s.plan.seekIndex?.timesUs?.size ?: 0,
            codecPart
        )
    }

    private fun peekCachedPlan(cacheKey: String): MountPlan? =
        KinoIsoPlanCache.peekMemory(cacheKey)

    @JvmStatic
    fun trimIdleCaches() {
        KinoIsoPlanCache.clearMemory()
        val now = System.currentTimeMillis()
        val stale = ArrayList<String>()
        for (entry in sessions.entries) {
            if (entry.value.aborted.get() || (now - entry.value.createdAtMs) > SESSION_CACHE_TTL_MS) {
                stale.add(entry.key)
            }
        }
        for (id in stale) {
            sessions.remove(id)?.let { terminateSession(it) }
        }
    }

    private fun storeCachedPlan(cacheKey: String, plan: MountPlan) =
        KinoIsoPlanCache.storeMemory(cacheKey, plan)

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
            sessions.remove(oldest)?.let { terminateSession(it) }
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

    data class TsCodecScan(
        val videoCodecSummary: String,
        val preferMpv: Boolean,
        val pmtPid: Int
    )

    private data class M2tsSyncProbe(
        val isBdav192: Boolean,
        val isTs188: Boolean,
        val syncOffset: Int,
        val first32Hex: String,
        val codecScan: TsCodecScan = TsCodecScan("", false, -1)
    )

    /**
     * Scans an already-fetched initial M2TS/TS buffer for PAT (PID 0x0000) -> PMT -> video
     * elementary stream type. Uses zero additional network requests and lets ExoPlayer fail-fast
     * (<1s) directly into MPV loopback TS for unsupported codecs (e.g. VC-1 0xEA) or streams with
     * no PAT/PMT in the opening probe window.
     */
    @JvmStatic
    fun scanTsPatPmtAndCodec(
        buf: ByteArray,
        len: Int,
        isBdav192: Boolean,
        syncOffset: Int
    ): TsCodecScan {
        return KinoIsoNativeBridge.scanTsPatPmtAndCodec(
            buf = buf,
            len = len,
            isBdav192 = isBdav192,
            syncOffset = syncOffset,
        ) { aacsCount, scrambledCount, pmtPid ->
            logWarn(
                "BlurayIsoProxy",
                "检测到加密/加扰 TS 包 (aacs=$aacsCount, scrambled=$scrambledCount, pmt=$pmtPid)"
            )
        }
    }

    private fun findBdav192SyncOffset(buf: ByteArray, len: Int, maxScanBytes: Int): Int =
        KinoIsoNativeBridge.findBdav192SyncOffset(buf, len, maxScanBytes)

    private fun probeM2tsSync(reader: IsoReader, segments: List<Segment>): M2tsSyncProbe {
        val scanWindow = M2TS_PACKET_SIZE * SYNC_SCAN_PACKETS
        // Read up to 64 KiB (single cached block, 0 extra HTTP round-trips) so PAT/PMT pre-scan sees opening GOP
        val sample = ByteArray(max(65536, scanWindow + M2TS_PACKET_SIZE * 3))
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
            return M2tsSyncProbe(true, false, 0, hex32, scanTsPatPmtAndCodec(sample, got, true, 0))
        }
        if ((sample[0].toInt() and 0xFF) == 0x47 &&
            (sample[TS_PACKET_SIZE].toInt() and 0xFF) == 0x47 &&
            (sample[TS_PACKET_SIZE * 2].toInt() and 0xFF) == 0x47
        ) {
            return M2tsSyncProbe(false, true, 0, hex32, scanTsPatPmtAndCodec(sample, got, false, 0))
        }
        val shifted = findBdav192SyncOffset(sample, got, scanWindow)
        if (shifted >= 0) {
            logWarn("BlurayIsoProxy", "BDMV .m2ts 首包偏移修正: syncOffset=$shifted bytes (first32=$hex32)")
            return M2tsSyncProbe(true, false, shifted, hex32, scanTsPatPmtAndCodec(sample, got, true, shifted))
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
                val batchPackets = 1360 // 1360 * 192 = 261,120 bytes (~256 KiB aligned to BDAV packets)
                val rawBuf = ByteArray(batchPackets * M2TS_PACKET_SIZE)
                val tsBuf = ByteArray(batchPackets * TS_PACKET_SIZE)
                var pktIdx = virtualOffset / TS_PACKET_SIZE.toLong()
                var inPktOff = (virtualOffset % TS_PACKET_SIZE.toLong()).toInt()
                var rawCursor = pktIdx * M2TS_PACKET_SIZE.toLong()
                var left = remaining
                var carryLen = 0
                for (seg in session.plan.segments) {
                    if (left <= 0L || session.aborted.get()) break
                    if (rawCursor >= seg.virtualEnd) continue
                    val inSegOffset = max(0L, rawCursor - seg.virtualStart)
                    val neededPkts = (inPktOff.toLong() + left + TS_PACKET_SIZE - 1L) / TS_PACKET_SIZE.toLong()
                    val maxRawNeeded = max(0L, neededPkts * M2TS_PACKET_SIZE.toLong() - carryLen.toLong())
                    val segBytesToRead = min(seg.length - inSegOffset, maxRawNeeded)
                    if (segBytesToRead <= 0L) continue
                    val segStream = session.reader.openStream(seg.isoOffset + inSegOffset, segBytesToRead, session.plan.rawTotalLength)
                    session.activeStreams.add(segStream)
                    try {
                        var segRem = segBytesToRead
                        val shift90k = seg.shift90k
                        while (left > 0L && segRem > 0L && !session.aborted.get()) {
                            val space = rawBuf.size - carryLen
                            val toRead = min(space.toLong(), segRem).toInt()
                            val n = segStream.read(rawBuf, carryLen, toRead)
                            if (n < 0) break
                            if (n == 0) continue
                            segRem -= n
                            rawCursor += n
                            val totalRaw = carryLen + n
                            val fullPkts = totalRaw / M2TS_PACKET_SIZE
                            if (fullPkts <= 0) {
                                carryLen = totalRaw
                                continue
                            }
                            val strippedPkts = KinoIsoNativeBridge.stripBdav192To188(
                                rawBuf = rawBuf,
                                rawLen = fullPkts * M2TS_PACKET_SIZE,
                                outBuf = tsBuf,
                                shift90k = shift90k,
                            )
                            val donePkts = if (strippedPkts > 0) strippedPkts else fullPkts
                            val consumed = donePkts * M2TS_PACKET_SIZE
                            carryLen = totalRaw - consumed
                            if (carryLen > 0) {
                                System.arraycopy(rawBuf, consumed, rawBuf, 0, carryLen)
                            }
                            val avail = donePkts * TS_PACKET_SIZE - inPktOff
                            if (avail > 0) {
                                val emit = min(left, avail.toLong()).toInt()
                                out.write(tsBuf, inPktOff, emit)
                                inPktOff = 0
                                pktIdx += donePkts
                                left -= emit
                            }
                        }
                    } finally {
                        session.activeStreams.remove(segStream)
                        runCatching { segStream.close() }
                    }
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
                val toRead = min(left, seg.length - inSegOffset)
                if (toRead <= 0L) continue
                val segStream = session.reader.openStream(seg.isoOffset + inSegOffset, toRead, session.plan.rawTotalLength)
                session.activeStreams.add(segStream)
                try {
                    var segRem = toRead
                    while (segRem > 0L && !session.aborted.get()) {
                        val want = min(buf.size.toLong(), segRem).toInt()
                        val got = segStream.read(buf, 0, want)
                        if (got < 0 || session.aborted.get()) break
                        if (got == 0) continue
                        out.write(buf, 0, got)
                        cursor += got
                        left -= got
                        segRem -= got
                    }
                } finally {
                    session.activeStreams.remove(segStream)
                    runCatching { segStream.close() }
                }
            }
        } finally {
            session.activeStreams.remove(out)
        }
    }

    /**
     * In-place shifts 33-bit PCR (Adaptation Field) and 33-bit PTS/DTS (PES header) by {@code shift90k}
     * modulo 2^33 so multi-clip seamless-branching Blu-ray MPLS playlists present a continuous timeline.
     */
    internal fun shiftTsPacket(buf: ByteArray, off: Int, shift90k: Long) =
        KinoBlurayMetadataParser.shiftTsPacket(buf, off, shift90k)

    internal fun parseClpiEpMap(data: ByteArray): List<Pair<Long, Long>> =
        KinoBlurayMetadataParser.parseClpiEpMap(data)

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
        var bestClips: List<MplsClip>? = null
        var bestMplsName = ""
        var bestAudioStreams: List<IsoStreamMeta> = emptyList()
        var bestPgsStreams: List<IsoStreamMeta> = emptyList()
        var bestBytes = -1L
        var bestTicks = -1L

        fun considerPlaylist(p: FsEntry, info: MplsInfo) {
            if (info.clips.isEmpty() || !info.clips.all { streamMap.containsKey("${it.name}.M2TS") }) return
            val totalBytes = info.clips.map { it.name }.distinct().sumOf { streamMap["$it.M2TS"]?.size ?: 0L }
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
                val info = runCatching { KinoBlurayMetadataParser.parseMpls(fs.readFile(p)) }.getOrNull()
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
                            p to runCatching { KinoBlurayMetadataParser.parseMpls(fs.readFile(p)) }.getOrNull()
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
        val chosenTimings = mutableListOf<MplsClip?>()
        if (bestClips != null && bestBytes >= halfLargestBytes) {
            for (clip in bestClips!!) {
                streamMap["${clip.name}.M2TS"]?.let {
                    chosen.add(it)
                    chosenTimings.add(clip)
                }
            }
        }
        if (chosen.isEmpty() && largestStream != null) {
            bestMplsName = ""
            bestAudioStreams = emptyList()
            bestPgsStreams = emptyList()
            chosen.add(largestStream)
            chosenTimings.add(null)
        }
        // Only fetch CLIPINF when MPLS STN_table did not already provide audio/PGS metadata (saves HTTP round-trips).
        if (bestAudioStreams.isEmpty() || bestPgsStreams.isEmpty()) {
            val firstClipKey = chosen.firstOrNull()?.name?.uppercase(Locale.ROOT)?.removeSuffix(".M2TS").orEmpty()
            if (firstClipKey.isNotEmpty()) {
                val clpiEntry = runCatching { fs.listDir("BDMV/CLIPINF").orEmpty() }
                    .getOrDefault(emptyList())
                    .firstOrNull { !it.isDir && it.name.equals("$firstClipKey.CLPI", ignoreCase = true) && it.size in 40L..(4L * 1024L * 1024L) }
                if (clpiEntry != null) {
                    val clpiParsed = runCatching { KinoBlurayMetadataParser.parseClpiProgramInfo(fs.readFile(clpiEntry)) }.getOrNull()
                    if (clpiParsed != null) {
                        bestAudioStreams = KinoBlurayMetadataParser.mergeStreamMeta(bestAudioStreams, clpiParsed.first)
                        bestPgsStreams = KinoBlurayMetadataParser.mergeStreamMeta(bestPgsStreams, clpiParsed.second)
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
        if (!syncProbe.isBdav192) {
            return rawPlan.copy(
                videoCodecSummary = syncProbe.codecScan.videoCodecSummary,
                preferMpv = syncProbe.codecScan.preferMpv,
            )
        }
        val alignedSegments = mutableListOf<Segment>()
        val firstInTime45k = chosenTimings.firstOrNull()?.inTime45k ?: 0L
        var accDuration45k = 0L
        var cursor = 0L
        val clipMetaForEp = mutableListOf<Triple<String, Long, Pair<Long, Long>>>()
        for ((idx, entry) in chosen.withIndex()) {
            val timing = chosenTimings.getOrNull(idx)
            val clipStartPacket = cursor / M2TS_PACKET_SIZE.toLong()
            val clipStartAcc45k = accDuration45k
            val clipIn45k = timing?.inTime45k ?: 0L
            clipMetaForEp.add(
                Triple(
                    entry.name.uppercase(Locale.ROOT).removeSuffix(".M2TS"),
                    clipStartPacket,
                    Pair(clipStartAcc45k, clipIn45k)
                )
            )
            val shift90k = if (timing != null && chosen.size > 1 && timing.inTime45k > 0L) {
                ((accDuration45k + firstInTime45k) - timing.inTime45k) * 2L
            } else {
                0L
            }
            if (timing != null && timing.outTime45k > timing.inTime45k) {
                accDuration45k += (timing.outTime45k - timing.inTime45k)
            }
            val clipShift = if (idx == 0) {
                syncProbe.syncOffset.toLong()
            } else if (syncProbe.syncOffset == 0) {
                // Standard BDAV 192-byte clips all align at byte 0; skip redundant HTTP probes on seamless-branching discs!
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
                val prev = alignedSegments.lastOrNull()
                if (prev != null &&
                    prev.shift90k == shift90k &&
                    prev.isoOffset + prev.length == extStart &&
                    prev.virtualEnd == cursor
                ) {
                    alignedSegments[alignedSegments.lastIndex] = prev.copy(
                        virtualEnd = cursor + take,
                        length = prev.length + take
                    )
                } else {
                    alignedSegments.add(Segment(cursor, cursor + take, extStart, take, shift90k))
                }
                cursor += take
                left -= take
            }
        }
        val packetCount = cursor / M2TS_PACKET_SIZE.toLong()
        if (packetCount <= 0L) return rawPlan
        val totalLen188 = packetCount * 188L
        val seekIndex = runCatching {
            KinoBlurayMetadataParser.buildClpiSeekIndex(fs, clipMetaForEp, accDuration45k, totalLen188)
        }.getOrNull()
        return MountPlan(
            kind = "BDMV-TS",
            virtualName = "main.ts",
            mimeType = "video/mp2t",
            segments = alignedSegments,
            totalLength = totalLen188,
            bdav192 = true,
            rawTotalLength = packetCount * 192L,
            mplsName = bestMplsName,
            durationMinutes = durationMinutes,
            audioStreams = bestAudioStreams,
            pgsStreams = bestPgsStreams,
            seekIndex = seekIndex,
            videoCodecSummary = syncProbe.codecScan.videoCodecSummary,
            preferMpv = syncProbe.codecScan.preferMpv,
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

    internal fun readEntryBytesInternal(
        physicalReader: IsoReader,
        metaReader: IsoReader?,
        entry: FsEntry
    ): ByteArray {
        entry.inlineData?.let { return it }
        if (entry.size < 0L || entry.size > MAX_ENTRY_BYTES) {
            throw IOException("ISO 元数据节点超出 8 MiB 安全上限（${entry.size} B），已中止防止内存溢出")
        }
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

    internal data class Segment(
        val virtualStart: Long,
        val virtualEnd: Long,
        val isoOffset: Long,
        val length: Long,
        val shift90k: Long = 0L
    )

    data class IsoSeekIndex(
        @JvmField val timesUs: LongArray,
        @JvmField val positions: LongArray,
        @JvmField val durationUs: Long
    )

    internal data class MountPlan(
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
        val pgsStreams: List<IsoStreamMeta> = emptyList(),
        val seekIndex: IsoSeekIndex? = null,
        val videoCodecSummary: String = "",
        val preferMpv: Boolean = false
    )

    private class IsoSession(
        val id: String,
        val reader: IsoReader,
        val plan: MountPlan,
        val createdAtMs: Long = System.currentTimeMillis(),
        val aborted: AtomicBoolean = AtomicBoolean(false),
        val activeStreams: MutableSet<Closeable> = Collections.newSetFromMap(ConcurrentHashMap<Closeable, Boolean>())
    )

}
