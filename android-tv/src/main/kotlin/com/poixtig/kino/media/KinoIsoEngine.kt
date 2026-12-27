// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.poixtig.kino.core.KinoExecutors

import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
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
    internal const val M2TS_PACKET_SIZE = 192
    private const val TS_PACKET_SIZE = 188
    internal const val SYNC_SCAN_PACKETS = 16
    private const val STREAM_CHUNK = 256 * 1024
    private const val MAX_SESSIONS = 2
    private const val SESSION_CACHE_TTL_MS = 5L * 60L * 1000L

    fun interface LogSink {
        fun warn(tag: String, message: String)
    }

    internal val upstreamBytesCounter = java.util.concurrent.atomic.AtomicLong(0L)

    @JvmStatic
    fun totalUpstreamBytes(): Long = upstreamBytesCounter.get() + KinoRustStreamEngine.totalUpstreamBytes()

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

    @JvmField @Volatile var dvP7ToP81Enabled: Boolean = true
    @JvmField @Volatile var isoDualTrackDvEnabled: Boolean = false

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
            val probeClient = sharedIsoProbeClient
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
    private var lastMountedPlan: MountPlan? = null

    private val sharedIsoProbeClient: okhttp3.OkHttpClient by lazy {
        sharedIsoHttpClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private val isoWatchdogExec by lazy {
        KinoExecutors.newScheduledPool(
            namePrefix = "kino-iso-pmt-watchdog",
            coreThreads = 1,
            removeOnCancel = true,
        )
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
        val baseBytes = totalUpstreamBytes()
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
                        if (startupFirstFrameDone) return@schedule
                        val deltaBytes = max(0L, totalUpstreamBytes() - baseBytes)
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

    private fun loadDiskPlan(uri: Uri, expectedSig: String, playlistId: String?): MountPlan? =
        KinoIsoPlanCache.loadDiskPlan(uri, expectedSig, playlistId)

    private fun saveDiskPlan(uri: Uri, avdpSig: String, plan: MountPlan, playlistId: String?) =
        KinoIsoPlanCache.saveDiskPlan(uri, avdpSig, plan, playlistId)

    @JvmStatic
    fun inspectPlaylists(
        uri: Uri,
        requestHeaders: Map<String, String>?,
    ): IsoDiscManifest? {
        val baseKey = buildSessionKey(uri, requestHeaders, null)
        KinoIsoPlanCache.peekManifestMemory(baseKey)?.let { return it }
        val reader = openReader(uri, requestHeaders)
        return try {
            val avdpSig = readIsoSignature(reader)
            if (KinoIsoPlanCache.hasPlanCacheDir() && avdpSig.isNotEmpty()) {
                KinoIsoPlanCache.loadDiskManifest(uri, avdpSig)?.let { diskHit ->
                    KinoIsoPlanCache.storeManifestMemory(baseKey, diskHit)
                    return diskHit
                }
            }
            val scanned = KinoIsoPlanBuilder.scanManifest(reader, avdpSig) ?: return null
            KinoIsoPlanCache.storeManifestMemory(baseKey, scanned)
            if (KinoIsoPlanCache.hasPlanCacheDir() && avdpSig.isNotEmpty()) {
                KinoIsoPlanCache.saveDiskManifest(uri, avdpSig, scanned)
            }
            scanned
        } finally {
            runCatching { reader.close() }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun mount(
        uri: Uri,
        requestHeaders: Map<String, String>?,
        proxyPort: Int,
        proxyToken: String
    ): String = mount(uri, requestHeaders, proxyPort, proxyToken, null)

    @JvmStatic
    @Throws(IOException::class)
    fun mount(
        uri: Uri,
        requestHeaders: Map<String, String>?,
        proxyPort: Int,
        proxyToken: String,
        playlistId: String?
    ): String {
        if (proxyPort <= 0) throw IOException("LocalProxy not running")
        startupFirstFrameDone = false
        val normPlaylist = playlistId?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val baseKey = buildSessionKey(uri, requestHeaders, null)
        val cacheKey = buildSessionKey(uri, requestHeaders, normPlaylist)
        val cachedId = keyToSessionId[cacheKey]
        if (cachedId != null) {
            val existing = sessions[cachedId]
            if (existing != null && !existing.aborted.get() && (System.currentTimeMillis() - existing.createdAtMs) < SESSION_CACHE_TTL_MS) {
                lastMountedPlan = existing.plan
                return existing.rustMountedUrl
                    ?: "http://127.0.0.1:$proxyPort/iso/$cachedId/${existing.plan.virtualName}?_kino_token=$proxyToken"
            }
            keyToSessionId.remove(cacheKey, cachedId)
        }
        val reader = openReader(uri, requestHeaders)
        try {
            var cachedPlan = peekCachedPlan(cacheKey)
            var avdpSig = ""
            if (cachedPlan == null && KinoIsoPlanCache.hasPlanCacheDir()) {
                avdpSig = readIsoSignature(reader)
                cachedPlan = loadDiskPlan(uri, avdpSig, normPlaylist)
            }
            val plan = cachedPlan ?: parseIso(reader, normPlaylist)
            if (plan == null || plan.segments.isEmpty() || plan.totalLength <= 0L) {
                reader.close()
                throw IOException("No playable BDMV or VIDEO_TS stream found in ISO")
            }
            if (cachedPlan == null) {
                storeCachedPlan(cacheKey, plan)
                if (KinoIsoPlanCache.hasPlanCacheDir()) {
                    if (avdpSig.isEmpty()) avdpSig = readIsoSignature(reader)
                    saveDiskPlan(uri, avdpSig, plan, normPlaylist)
                }
            }
            val sessionManifest = KinoIsoPlanCache.peekManifestMemory(baseKey)
            lastMountedPlan = plan
            val planDurSec = if (plan.durationMinutes > 0) plan.durationMinutes.toLong() * 60L else 0L
            val planAvgBps = if (planDurSec > 0L && plan.totalLength > 0L) (plan.totalLength * 8L) / planDurSec else 0L
            evictOldSessions()
            val id = UUID.randomUUID().toString().replace("-", "")
            val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
            val rustEligible =
                (scheme == "http" || (scheme == "https" && !isPrivateLanHost(uri.host))) &&
                    KinoRustStreamEngine.isAvailable()
            val rustUrl = if (rustEligible) {
                val extentsJson = buildExtentsJson(plan.segments)
                KinoRustStreamEngine.registerIsoSession(
                    sid = id,
                    url = uri.toString(),
                    headers = requestHeaders,
                    extentsJson = extentsJson,
                    rawIsoLength = plan.totalLength,
                    totalLength = plan.totalLength,
                    bdav192 = plan.bdav192,
                    injectPat = plan.videoCodecSummary.contains("/NOPAT"),
                    isBdmv = plan.kind.startsWith("BDMV"),
                    mimeType = plan.mimeType,
                    virtualName = plan.virtualName,
                    bitrateBps = planAvgBps,
                    dvP7ToP81 = isoDualTrackDvEnabled && dvP7ToP81Enabled && plan.bdav192 && plan.kind.startsWith("BDMV"),
                )
            } else {
                null
            }
            if (rustUrl != null) {
                // Rust off-heap engine owns the streaming data plane; release JVM ISO block cache immediately.
                runCatching { reader.close() }
                sessions[id] = IsoSession(
                    id = id,
                    reader = reader,
                    plan = plan,
                    manifest = sessionManifest,
                    rustSid = id,
                    rustMountedUrl = rustUrl,
                )
                keyToSessionId[cacheKey] = id
                logWarn("BlurayIsoProxy", "ISO off-heap Rust stream armed: sid=$id mpls=${plan.mplsName} bdav192=${plan.bdav192} segs=${plan.segments.size}")
                return rustUrl
            }
            reader.setBitrateHintBps(planAvgBps)
            reader.enableStreamingMode()
            sessions[id] = IsoSession(id = id, reader = reader, plan = plan, manifest = sessionManifest)
            keyToSessionId[cacheKey] = id
            return "http://127.0.0.1:$proxyPort/iso/$id/${plan.virtualName}?_kino_token=$proxyToken"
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

    enum class IsoPlaylistRole {
        EPISODE,
        PLAY_ALL,
        FEATURE,
        EXTRA,
        DUPLICATE,
    }

    class IsoPlaylistClipInfo(
        @JvmField val name: String,
        @JvmField val inTimeMs: Long,
        @JvmField val outTimeMs: Long,
    )

    class IsoPlaylistItem(
        @JvmField val mplsName: String,
        @JvmField val displayLabel: String,
        @JvmField val role: IsoPlaylistRole,
        @JvmField val durationMs: Long,
        @JvmField val totalBytes: Long,
        @JvmField val clips: List<IsoPlaylistClipInfo>,
        @JvmField val audioCount: Int,
        @JvmField val subtitleCount: Int,
        @JvmField val videoSummary: String,
        @JvmField val isMultiAngle: Boolean,
        @JvmField val numAngles: Int,
        @JvmField val audioSummary: String,
        @JvmField val subtitleSummary: String,
    )

    class IsoDiscManifest(
        @JvmField val kind: String,
        @JvmField val avdpSig: String,
        @JvmField val defaultPlaylistId: String,
        @JvmField val playlists: List<IsoPlaylistItem>,
        @JvmField val featureCount: Int,
        @JvmField val hasMultipleEpisodes: Boolean,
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

    @JvmStatic
    fun getManifestForMountedUrl(mountedUrl: String?): IsoDiscManifest? =
        extractSession(mountedUrl)?.manifest

    @JvmStatic
    fun getActivePlaylistId(mountedUrl: String?): String =
        extractSession(mountedUrl)?.plan?.mplsName.orEmpty()

    private fun terminateSession(session: IsoSession) {
        session.aborted.set(true)
        session.rustSid?.let { KinoRustStreamEngine.cancelSessionById(it) }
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
        if (sessions.isEmpty()) {
            val f = activePmtWatchdog
            activePmtWatchdog = null
            if (f != null) {
                runCatching { f.cancel(false) }
            }
            lastMountedPlan = null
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
        val rustDiag = s.rustSid?.let { KinoRustStreamEngine.snapshotSessionDiag(it) }
        if (rustDiag != null) {
            return IsoRuntimeSnapshot(
                avgBitrateBps = avgBps,
                activeThreads = if (rustDiag.lanes > 0) rustDiag.lanes else tier.lanes,
                upstreamHost = rustDiag.host.ifEmpty { "-" },
                lastTtfbMs = rustDiag.ttfbMs,
                segmentCount = s.plan.segments.size,
                lastSliceBytes = rustDiag.sliceBytes,
                totalRetries = rustDiag.retries,
            )
        }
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
        if (stale.isNotEmpty()) {
            val staleSet = stale.toHashSet()
            val iter = keyToSessionId.entries.iterator()
            while (iter.hasNext()) {
                if (staleSet.contains(iter.next().value)) iter.remove()
            }
        }
        if (sessions.isEmpty()) {
            lastMountedPlan = null
        }
    }

    private fun storeCachedPlan(cacheKey: String, plan: MountPlan) =
        KinoIsoPlanCache.storeMemory(cacheKey, plan)

    private fun buildSessionKey(uri: Uri, headers: Map<String, String>?, playlistId: String? = null): String {
        val sb = StringBuilder(uri.toString())
        if (!headers.isNullOrEmpty()) {
            val keys = headers.keys.sorted()
            for (k in keys) {
                if (k.equals("range", ignoreCase = true)) continue
                sb.append('|').append(k.lowercase(Locale.ROOT)).append('=').append(headers[k].orEmpty())
            }
        }
        if (!playlistId.isNullOrBlank()) {
            sb.append("|mpls=").append(playlistId.trim().uppercase(Locale.ROOT))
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

    internal fun readRawSegments(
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

    internal data class M2tsSyncProbe(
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

    internal fun findBdav192SyncOffset(buf: ByteArray, len: Int, maxScanBytes: Int): Int =
        KinoIsoNativeBridge.findBdav192SyncOffset(buf, len, maxScanBytes)

    internal fun probeM2tsSync(reader: IsoReader, segments: List<Segment>): M2tsSyncProbe {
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
                            if (session.plan.videoCodecSummary.contains("/NOPAT") && donePkts > 0) {
                                val synPat = KinoIsoNativeBridge.buildSynthesizedPatPacket(0x0100)
                                var injected = 0
                                for (pi in 0 until donePkts) {
                                    val po = pi * TS_PACKET_SIZE
                                    if ((tsBuf[po].toInt() and 0xFF) == 0x47) {
                                        val pid = ((tsBuf[po + 1].toInt() and 0x1F) shl 8) or (tsBuf[po + 2].toInt() and 0xFF)
                                        if (pid == 0x1FFF) {
                                            System.arraycopy(synPat, 0, tsBuf, po, TS_PACKET_SIZE)
                                            injected++
                                            if (injected >= 2) break
                                        }
                                    }
                                }
                            }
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

    private fun parseIso(reader: IsoReader, playlistId: String? = null): MountPlan? =
        KinoIsoPlanBuilder.parseIso(reader, playlistId)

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

    private fun isPrivateLanHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (h.isEmpty()) return false
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan")) return true
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")) return true
        if (h.startsWith("172.")) {
            val dot = h.indexOf('.', 4)
            if (dot > 4) {
                val second = h.substring(4, dot).toIntOrNull() ?: -1
                if (second in 16..31) return true
            }
        }
        return false
    }

    private fun buildExtentsJson(segments: List<Segment>): String {
        val sb = StringBuilder(segments.size * 64 + 8)
        sb.append('[')
        for (i in segments.indices) {
            if (i > 0) sb.append(',')
            val s = segments[i]
            sb.append("{\"vs\":").append(s.virtualStart)
                .append(",\"ve\":").append(s.virtualEnd)
                .append(",\"off\":").append(s.isoOffset)
                .append(",\"len\":").append(s.length)
                .append(",\"sh\":").append(s.shift90k)
                .append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    private class IsoSession(
        val id: String,
        val reader: IsoReader,
        val plan: MountPlan,
        val manifest: IsoDiscManifest? = null,
        val rustSid: String? = null,
        val rustMountedUrl: String? = null,
        val createdAtMs: Long = System.currentTimeMillis(),
        val aborted: AtomicBoolean = AtomicBoolean(false),
        val activeStreams: MutableSet<Closeable> = Collections.newSetFromMap(ConcurrentHashMap<Closeable, Boolean>())
    )

}
