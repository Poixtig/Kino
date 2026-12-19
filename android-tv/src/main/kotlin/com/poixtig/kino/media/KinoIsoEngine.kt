// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media


import android.net.Uri
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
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

    private val upstreamBytesCounter = java.util.concurrent.atomic.AtomicLong(0L)

    @JvmStatic
    fun totalUpstreamBytes(): Long = upstreamBytesCounter.get()

    @Volatile
    private var lastSliceWarnMs: Long = 0L

    private fun logSliceWarnThrottled(msg: String) {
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
        if (dir != null) {
            runCatching { if (!dir.exists()) dir.mkdirs() }
            planCacheDir = dir
        }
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

    private fun readIsoSignature(reader: IsoReader): String {
        return runCatching {
            val buf = ByteArray(16)
            val n = reader.readAt(256L * SECTOR_SIZE, buf, 0, 16)
            if (n >= 6) {
                formatHex32(buf, n)
            } else {
                val n2 = reader.readAt(16L * SECTOR_SIZE, buf, 0, 16)
                if (n2 >= 6) formatHex32(buf, n2) else ""
            }
        }.getOrDefault("")
    }

    private fun diskPlanFile(uri: Uri): File? {
        val dir = planCacheDir ?: return null
        val path = uri.path.orEmpty()
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (path.isEmpty()) return null
        val raw = "$host|$path"
        val hash =
            try {
                val md = java.security.MessageDigest.getInstance("SHA-256")
                val d = md.digest(raw.toByteArray(StandardCharsets.UTF_8))
                val sb = StringBuilder(d.size * 2)
                for (b in d) sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
                sb.toString()
            } catch (_: Throwable) {
                Integer.toHexString(raw.hashCode())
            }
        return File(dir, "$hash.json")
    }

    private fun loadDiskPlan(uri: Uri, expectedSig: String): MountPlan? {
        if (expectedSig.isEmpty()) return null
        val file = diskPlanFile(uri) ?: return null
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > 24L * 60L * 60L * 1000L) {
            runCatching { file.delete() }
            return null
        }
        return runCatching {
            val obj = org.json.JSONObject(file.readText(StandardCharsets.UTF_8))
            if (obj.optString("avdpSig", "") != expectedSig) return@runCatching null
            val segArr = obj.optJSONArray("segments") ?: return@runCatching null
            val segs = ArrayList<Segment>(segArr.length())
            for (i in 0 until segArr.length()) {
                val s = segArr.getJSONObject(i)
                segs.add(
                    Segment(
                        virtualStart = s.getLong("vs"),
                        virtualEnd = s.getLong("ve"),
                        isoOffset = s.getLong("off"),
                        length = s.getLong("len"),
                        shift90k = s.optLong("sh", 0L),
                    )
                )
            }
            if (segs.isEmpty()) return@runCatching null
            val audios = ArrayList<IsoStreamMeta>()
            val aArr = obj.optJSONArray("audioStreams")
            if (aArr != null) {
                for (i in 0 until aArr.length()) {
                    val a = aArr.getJSONObject(i)
                    audios.add(
                        IsoStreamMeta(
                            a.optInt("pid"),
                            a.optString("lang"),
                            a.optString("codec"),
                            a.optString("ch"),
                            a.optString("role"),
                        )
                    )
                }
            }
            val pgs = ArrayList<IsoStreamMeta>()
            val pArr = obj.optJSONArray("pgsStreams")
            if (pArr != null) {
                for (i in 0 until pArr.length()) {
                    val g = pArr.getJSONObject(i)
                    pgs.add(
                        IsoStreamMeta(
                            g.optInt("pid"),
                            g.optString("lang"),
                            g.optString("codec"),
                            g.optString("ch"),
                            g.optString("role"),
                        )
                    )
                }
            }
            if (obj.optInt("schemaVersion", 1) < 2) return@runCatching null
            val epT = obj.optJSONArray("epT")
            val epP = obj.optJSONArray("epP")
            val epDur = obj.optLong("epDur", 0L)
            val restoredSeek =
                if (epT != null && epP != null && epT.length() >= 8 && epT.length() == epP.length() && epDur > 0L) {
                    val tArr = LongArray(epT.length()) { idx -> epT.optLong(idx, 0L) }
                    val pArr = LongArray(epP.length()) { idx -> epP.optLong(idx, 0L) }
                    IsoSeekIndex(tArr, pArr, epDur)
                } else {
                    null
                }
            MountPlan(
                kind = obj.optString("kind", "BDMV"),
                virtualName = obj.optString("virtualName", "main.m2ts"),
                mimeType = obj.optString("mimeType", "video/mp2t"),
                segments = segs,
                totalLength = obj.getLong("totalLength"),
                bdav192 = obj.optBoolean("bdav192", false),
                rawTotalLength = obj.optLong("rawTotalLength", obj.getLong("totalLength")),
                mplsName = obj.optString("mplsName", ""),
                durationMinutes = obj.optInt("durationMinutes", 0),
                audioStreams = audios,
                pgsStreams = pgs,
                seekIndex = restoredSeek,
                videoCodecSummary = obj.optString("videoCodecSummary", ""),
                preferMpv = obj.optBoolean("preferMpv", false),
            )
        }.getOrNull()
    }

    private fun saveDiskPlan(uri: Uri, avdpSig: String, plan: MountPlan) {
        if (avdpSig.isEmpty()) return
        val file = diskPlanFile(uri) ?: return
        runCatching {
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val segArr = org.json.JSONArray()
            for (s in plan.segments) {
                segArr.put(
                    org.json.JSONObject()
                        .put("vs", s.virtualStart)
                        .put("ve", s.virtualEnd)
                        .put("off", s.isoOffset)
                        .put("len", s.length)
                        .put("sh", s.shift90k)
                )
            }
            val aArr = org.json.JSONArray()
            for (a in plan.audioStreams) {
                aArr.put(
                    org.json.JSONObject()
                        .put("pid", a.pid)
                        .put("lang", a.languageCode)
                        .put("codec", a.codecName)
                        .put("ch", a.channelLayout)
                        .put("role", a.role)
                )
            }
            val pArr = org.json.JSONArray()
            for (g in plan.pgsStreams) {
                pArr.put(
                    org.json.JSONObject()
                        .put("pid", g.pid)
                        .put("lang", g.languageCode)
                        .put("codec", g.codecName)
                        .put("ch", g.channelLayout)
                        .put("role", g.role)
                )
            }
            val obj =
                org.json.JSONObject()
                    .put("schemaVersion", 2)
                    .put("avdpSig", avdpSig)
                    .put("kind", plan.kind)
                    .put("virtualName", plan.virtualName)
                    .put("mimeType", plan.mimeType)
                    .put("totalLength", plan.totalLength)
                    .put("bdav192", plan.bdav192)
                    .put("rawTotalLength", plan.rawTotalLength)
                    .put("mplsName", plan.mplsName)
                    .put("durationMinutes", plan.durationMinutes)
                    .put("videoCodecSummary", plan.videoCodecSummary)
                    .put("preferMpv", plan.preferMpv)
                    .put("segments", segArr)
                    .put("audioStreams", aArr)
                    .put("pgsStreams", pArr)
            val si = plan.seekIndex
            if (si != null && si.timesUs.size >= 8 && si.timesUs.size == si.positions.size && si.durationUs > 0L) {
                val epT = org.json.JSONArray()
                val epP = org.json.JSONArray()
                val step = max(1, si.timesUs.size / 4096)
                var i = 0
                while (i < si.timesUs.size) {
                    epT.put(si.timesUs[i])
                    epP.put(si.positions[i])
                    i += step
                }
                obj.put("epT", epT).put("epP", epP).put("epDur", si.durationUs)
            }
            file.writeText(obj.toString(), StandardCharsets.UTF_8)
        }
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

    @JvmStatic
    fun trimIdleCaches() {
        planCache.clear()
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
        val stride = if (isBdav192) M2TS_PACKET_SIZE else TS_PACKET_SIZE
        val tsLead = if (isBdav192) 4 else 0
        if (syncOffset < 0 || len < syncOffset + stride) {
            return TsCodecScan("NO_PMT", true, -1)
        }
        val pmtPids = LinkedHashSet<Int>()
        // Pass 1: find PAT (PID 0x0000) -> collect PMT PIDs
        var pos = syncOffset
        while (pos + stride <= len) {
            val pkt = pos + tsLead
            if ((buf[pkt].toInt() and 0xFF) == 0x47) {
                val pusi = (buf[pkt + 1].toInt() and 0x40) != 0
                val pid = ((buf[pkt + 1].toInt() and 0x1F) shl 8) or (buf[pkt + 2].toInt() and 0xFF)
                if (pid == 0x0000 && pusi) {
                    val afc = (buf[pkt + 3].toInt() ushr 4) and 0x03
                    if ((afc and 0x01) != 0) {
                        var off = pkt + 4
                        if ((afc and 0x02) != 0) {
                            val afLen = buf[off].toInt() and 0xFF
                            off += 1 + afLen
                        }
                        if (off < pkt + TS_PACKET_SIZE) {
                            val ptr = buf[off].toInt() and 0xFF
                            off += 1 + ptr
                            if (off + 8 <= pkt + TS_PACKET_SIZE && (buf[off].toInt() and 0xFF) == 0x00) {
                                val secLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
                                val secEnd = min(pkt + TS_PACKET_SIZE, off + 3 + secLen - 4)
                                var entry = off + 8
                                while (entry + 4 <= secEnd) {
                                    val progNum = ((buf[entry].toInt() and 0xFF) shl 8) or (buf[entry + 1].toInt() and 0xFF)
                                    val pmtPid = ((buf[entry + 2].toInt() and 0x1F) shl 8) or (buf[entry + 3].toInt() and 0xFF)
                                    if (progNum != 0 && pmtPid != 0) {
                                        pmtPids.add(pmtPid)
                                    }
                                    entry += 4
                                }
                            }
                        }
                    }
                }
            }
            pos += stride
        }
        if (pmtPids.isEmpty()) {
            // Blu-ray default PMT PID fallback (0x0100) in case PAT was outside window
            pmtPids.add(0x0100)
        }
        // Pass 2: find PMT (table_id 0x02) -> inspect video stream types
        val videoCodecs = LinkedHashSet<String>()
        var foundPmtPid = -1
        pos = syncOffset
        while (pos + stride <= len) {
            val pkt = pos + tsLead
            if ((buf[pkt].toInt() and 0xFF) == 0x47) {
                val pusi = (buf[pkt + 1].toInt() and 0x40) != 0
                val pid = ((buf[pkt + 1].toInt() and 0x1F) shl 8) or (buf[pkt + 2].toInt() and 0xFF)
                if (pid in pmtPids && pusi) {
                    val afc = (buf[pkt + 3].toInt() ushr 4) and 0x03
                    if ((afc and 0x01) != 0) {
                        var off = pkt + 4
                        if ((afc and 0x02) != 0) {
                            val afLen = buf[off].toInt() and 0xFF
                            off += 1 + afLen
                        }
                        if (off < pkt + TS_PACKET_SIZE) {
                            val ptr = buf[off].toInt() and 0xFF
                            off += 1 + ptr
                            if (off + 12 <= pkt + TS_PACKET_SIZE && (buf[off].toInt() and 0xFF) == 0x02) {
                                foundPmtPid = pid
                                val secLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
                                val progInfoLen = ((buf[off + 10].toInt() and 0x0F) shl 8) or (buf[off + 11].toInt() and 0xFF)
                                val secEnd = min(pkt + TS_PACKET_SIZE, off + 3 + secLen - 4)
                                var es = off + 12 + progInfoLen
                                while (es + 5 <= secEnd) {
                                    val streamType = buf[es].toInt() and 0xFF
                                    val esInfoLen = ((buf[es + 3].toInt() and 0x0F) shl 8) or (buf[es + 4].toInt() and 0xFF)
                                    when (streamType) {
                                        0x1B -> videoCodecs.add("H264")
                                        0x24 -> videoCodecs.add("HEVC")
                                        0xEA -> videoCodecs.add("VC1")
                                        0x02 -> videoCodecs.add("MPEG2")
                                        0x01 -> videoCodecs.add("MPEG1")
                                        0x20 -> videoCodecs.add("MVC")
                                    }
                                    es += 5 + esInfoLen
                                }
                                if (videoCodecs.isNotEmpty()) break
                            }
                        }
                    }
                }
            }
            pos += stride
        }
        if (foundPmtPid < 0) {
            // Do not force MPV on NO_PMT alone (PAT/PMT may appear later in stream);
            // log for diagnostics and let Pre-PMT Fail-Fast handle genuine zero-PMT discs.
            return TsCodecScan("NO_PMT", false, -1)
        }
        if (videoCodecs.isEmpty()) {
            return TsCodecScan("NO_VIDEO", false, foundPmtPid)
        }
        val summary = videoCodecs.joinToString("+")
        val hasExoSupported = ("H264" in videoCodecs) || ("HEVC" in videoCodecs) || ("MPEG2" in videoCodecs)
        val preferMpv = !hasExoSupported && ("VC1" in videoCodecs || "MVC" in videoCodecs)
        return TsCodecScan(summary, preferMpv, foundPmtPid)
    }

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
                            for (i in 0 until fullPkts) {
                                val srcOff = i * M2TS_PACKET_SIZE + 4
                                val dstOff = i * TS_PACKET_SIZE
                                System.arraycopy(rawBuf, srcOff, tsBuf, dstOff, TS_PACKET_SIZE)
                                if ((tsBuf[dstOff].toInt() and 0xFF) == 0x47) {
                                    val pid =
                                        ((tsBuf[dstOff + 1].toInt() and 0x1F) shl 8) or
                                            (tsBuf[dstOff + 2].toInt() and 0xFF)
                                    if (pid == 0x1015) {
                                        // Strip UHD Blu-ray Dolby Vision Enhancement Layer (PID 0x1015)
                                        // to MPEG-TS Null Packet (PID 0x1FFF) to prevent black-screen
                                        // track confusion and save ~10-15% of ExoPlayer buffer memory.
                                        tsBuf[dstOff + 1] = 0x1F.toByte()
                                        tsBuf[dstOff + 2] = 0xFF.toByte()
                                        tsBuf[dstOff + 3] = 0x10.toByte()
                                    } else if (shift90k != 0L) {
                                        shiftTsPacket(tsBuf, dstOff, shift90k)
                                    }
                                }
                            }
                            val consumed = fullPkts * M2TS_PACKET_SIZE
                            carryLen = totalRaw - consumed
                            if (carryLen > 0) {
                                System.arraycopy(rawBuf, consumed, rawBuf, 0, carryLen)
                            }
                            val avail = fullPkts * TS_PACKET_SIZE - inPktOff
                            if (avail > 0) {
                                val emit = min(left, avail.toLong()).toInt()
                                out.write(tsBuf, inPktOff, emit)
                                inPktOff = 0
                                pktIdx += fullPkts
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
            maxRequests = 80
            maxRequestsPerHost = 32
        }
        OkHttpClient.Builder()
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
            .dispatcher(disp)
            .connectionPool(okhttp3.ConnectionPool(24, 5, TimeUnit.MINUTES))
            .dns(com.poixtig.kino.core.KinoNetworkDns)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val sharedIsoStreamClient: OkHttpClient by lazy {
        sharedIsoHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .build()
    }

    private val sharedIsoProxySliceClient: OkHttpClient by lazy {
        sharedIsoHttpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private val sharedIsoLongStreamClient: OkHttpClient by lazy {
        sharedIsoHttpClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private class HttpRangeIsoReader(
        private val url: String,
        headers: Map<String, String>?
    ) : IsoReader {
        @Volatile private var bitrateHintBps: Long = 0L
        @Volatile private var lastTtfbMsVal: Long = 0L
        @Volatile private var lastSliceBytesVal: Int = 0
        @Volatile private var liveLanesVal: Int = 0
        private val retryCounter = java.util.concurrent.atomic.AtomicInteger(0)

        override fun setBitrateHintBps(bps: Long) {
            if (bps > 0L) bitrateHintBps = bps
        }

        override fun lastTtfbMs(): Long = lastTtfbMsVal
        override fun lastSliceBytes(): Int = lastSliceBytesVal
        override fun totalRetries(): Int = retryCounter.get()
        override fun liveLanes(): Int = liveLanesVal

        override fun upstreamHostHint(): String? = runCatching {
            val u = Uri.parse(url)
            val h = u.host
            if ((h == "127.0.0.1" || h == "localhost") && u.path?.lowercase(Locale.ROOT)?.contains("kaiser") == true) {
                val inner = u.getQueryParameter("url")
                if (!inner.isNullOrBlank()) {
                    val ih = Uri.parse(inner).host
                    if (!ih.isNullOrBlank()) return@runCatching ih
                }
            }
            h
        }.getOrNull()
        private val reqHeaders: Map<String, String> = headers?.toMap() ?: emptyMap()
        private val blockSize = 128 * 1024 // 128 KiB lightweight blocks for fast UDF / MPLS metadata parsing
        private val maxBlocks = 16 // 2 MiB bounded metadata cache (video streaming uses persistent HTTP Range streams)
        private val isLoopbackProxy: Boolean = runCatching {
            val u = Uri.parse(url)
            val host = u.host?.lowercase(Locale.ROOT).orEmpty()
            (host == "127.0.0.1" || host == "localhost") && u.path == "/proxy"
        }.getOrDefault(false)
        private val isLocalMultiThreadProxy: Boolean = runCatching {
            val u = Uri.parse(url)
            val host = u.host?.lowercase(Locale.ROOT).orEmpty()
            val loopback = host == "127.0.0.1" || host == "localhost" || host == "::1"
            if (!loopback) {
                false
            } else {
                val path = u.path?.lowercase(Locale.ROOT).orEmpty()
                path.contains("kaiser") || !u.getQueryParameter("thread").isNullOrBlank()
            }
        }.getOrDefault(false)
        private val proxyOriginalThreads: Int = runCatching {
            if (!isLocalMultiThreadProxy) 0 else Uri.parse(url).getQueryParameter("thread")?.toIntOrNull() ?: 0
        }.getOrDefault(0)
        private val metadataUrl: String = rewriteProxyThreadParam(url, 1)

        private fun rewriteProxyThreadParam(rawUrl: String, targetThreads: Int): String {
            if (!isLocalMultiThreadProxy || targetThreads <= 0) return rawUrl
            if (proxyOriginalThreads in 1..targetThreads) return rawUrl
            val pattern = Regex("([?&]thread=)\\d+")
            val match = pattern.find(rawUrl) ?: return rawUrl
            return rawUrl.replaceRange(match.range, "${match.groupValues[1]}$targetThreads")
        }

        private fun proxySliceUrlForLanes(lanes: Int): String {
            if (!isLocalMultiThreadProxy || lanes <= 1) return url
            val orig = if (proxyOriginalThreads > 0) proxyOriginalThreads else 16
            val perLane = max(1, (orig + lanes - 1) / lanes)
            return rewriteProxyThreadParam(url, perLane)
        }
        @Volatile private var cachedDirectUrl: String? = null
        @Volatile private var cachedDirectUrlExpiresMs: Long = 0L
        @Volatile private var observedProxyChunkSize: Int = 0
        @Volatile private var directUpgradedOnce: Boolean = false
        @Volatile private var lastUpgradeAtMs: Long = 0L
        @Volatile private var lastLoggedIsoTier: String? = null

        private fun resolveStreamingUrl(): String {
            val cached = cachedDirectUrl
            if (cached != null && System.currentTimeMillis() < cachedDirectUrlExpiresMs) {
                return cached
            }
            return url
        }

        private fun invalidateDirectUrlCache() {
            cachedDirectUrl = null
            cachedDirectUrlExpiresMs = 0L
        }

        override fun openStream(offset: Long, length: Long, tierSizeHint: Long): InputStream {
            if (isLocalMultiThreadProxy && length >= 2L * 1024L * 1024L) {
                return LazyProxyDirectInputStream(offset, length, tierSizeHint)
            }
            if (length >= 2L * 1024L * 1024L) {
                return if (offset > 0L) {
                    LazyDirectParallelInputStream(offset, length, tierSizeHint)
                } else {
                    ParallelIsoPrefetchInputStream(offset, length, tierSizeHint)
                }
            }
            val base = ResumableRangeInputStream(offset, length)
            return if (length >= 512L * 1024L) {
                AsyncPrefetchInputStream(base, chunkSize = 128 * 1024, maxQueuedChunks = 16)
            } else {
                base
            }
        }


        /**
         * Absorbs short ExoPlayer {@code TsBinarySearchSeeker} PCR probes (typically 64-320 KiB)
         * over a single lightweight {@code thread=1} range request before escalating to the full
         * multi-thread {@code PROXY_DIRECT} + 16 MiB async prefetcher. Prevents 5-9 seek probes
         * from launching 40-72 parallel netdisk connections and triggering rate-limit stalls.
         */
        private inner class LazyProxyDirectInputStream(
            private val startOffset: Long,
            private val totalLength: Long,
            private val tierSizeHint: Long
        ) : InputStream() {
            private val skipProbe =
                directUpgradedOnce && (System.currentTimeMillis() - lastUpgradeAtMs) < 30_000L
            private val probeThreshold = if (skipProbe) 0L else min(128L * 1024L, totalLength)
            private var bytesRead = 0L
            private var probeStream: InputStream? =
                if (probeThreshold > 0L) {
                    ResumableRangeInputStream(
                        startOffset,
                        probeThreshold,
                        openEndedRange = false,
                        streamUrl = metadataUrl
                    )
                } else {
                    null
                }
            private var upgradedStream: InputStream? = null
            @Volatile private var closed = false
            private val oneByte = ByteArray(1)

            private fun ensureUpgraded(): InputStream? {
                if (closed) return null
                upgradedStream?.let { return it }
                val remaining = totalLength - bytesRead
                if (remaining <= 0L) return null
                runCatching { probeStream?.close() }
                probeStream = null
                val effectiveTierBytes = max(totalLength, tierSizeHint)
                val tier = NetdiskRangeReadAhead.resolveTierForMedia(effectiveTierBytes, bitrateHintBps)
                val rateLimited = NetdiskRangeReadAhead.isQuarkRateLimitedUrl(url)
                if (totalLength > 4L * 1024L * 1024L) {
                    KinoPlaybackStageTracker.setStage(
                        "正在加载蓝光主片 (${NetdiskRangeReadAhead.formatBytesGiB(effectiveTierBytes)})…"
                    )
                }
                val sustainedLanes =
                    if (!rateLimited && effectiveTierBytes >= 45L * 1024L * 1024L * 1024L) {
                        min(12, tier.lanes + 2)
                    } else {
                        tier.lanes
                    }
                val tierCap =
                    if (rateLimited) min(tier.lanes, NetdiskRangeReadAhead.resolveQuarkSoftCap(effectiveTierBytes))
                    else sustainedLanes
                val targetThreads =
                    if (proxyOriginalThreads > 0) min(proxyOriginalThreads, tierCap) else tierCap
                liveLanesVal = targetThreads
                val streamUrl = rewriteProxyThreadParam(url, targetThreads)
                if (totalLength > 4L * 1024L * 1024L) {
                    val totalSuffix =
                        if (effectiveTierBytes > totalLength) {
                            " total=${NetdiskRangeReadAhead.formatBytesGiB(effectiveTierBytes)}"
                        } else {
                            ""
                        }
                    val tInfo =
                        if (proxyOriginalThreads > targetThreads) {
                            " threads=$proxyOriginalThreads->$targetThreads"
                        } else {
                            " threads=$targetThreads"
                        }
                    val tierSig = "PROXY_DIRECT(${tier.name})|$targetThreads"
                    if (tierSig != lastLoggedIsoTier) {
                        lastLoggedIsoTier = tierSig
                        runCatching {
                            android.util.Log.i(
                                "RateTier",
                                "iso tier=PROXY_DIRECT(${tier.name}) size=${NetdiskRangeReadAhead.formatBytesGiB(totalLength)}$totalSuffix window=16MiB$tInfo"
                            )
                        }
                    }
                }
                directUpgradedOnce = true
                lastUpgradeAtMs = System.currentTimeMillis()
                val base =
                    ResumableRangeInputStream(
                        startOffset + bytesRead,
                        remaining,
                        openEndedRange = true,
                        streamUrl = streamUrl
                    )
                val fast = AsyncPrefetchInputStream(base, chunkSize = 256 * 1024, maxQueuedChunks = 64)
                upgradedStream = fast
                return fast
            }

            override fun read(): Int {
                val n = read(oneByte, 0, 1)
                return if (n < 0) -1 else (oneByte[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (closed || len <= 0) return if (closed) -1 else 0
                if (bytesRead >= totalLength) return -1
                if (upgradedStream == null && bytesRead < probeThreshold) {
                    val ps = probeStream
                    if (ps != null) {
                        val n = ps.read(b, off, len)
                        if (n > 0) {
                            bytesRead += n.toLong()
                            return n
                        }
                    }
                    if (bytesRead >= totalLength) return -1
                }
                val fast = ensureUpgraded() ?: return -1
                val n = fast.read(b, off, len)
                if (n > 0) bytesRead += n.toLong()
                return n
            }

            override fun close() {
                closed = true
                runCatching { probeStream?.close() }
                runCatching { upgradedStream?.close() }
                probeStream = null
                upgradedStream = null
            }
        }

        /**
         * Absorbs short ExoPlayer {@code TsBinarySearchSeeker} PCR probes (typically 64-256 KiB)
         * on direct cloud-drive streams (when {@code offset > 0}) over a single bounded Range
         * request before escalating to {@link ParallelIsoPrefetchInputStream}. Eliminates wasted
         * multi-lane prefetch bursts during binary-search seeks on EP_map-less Blu-ray ISOs.
         */
        private inner class LazyDirectParallelInputStream(
            private val startOffset: Long,
            private val totalLength: Long,
            private val tierSizeHint: Long
        ) : InputStream() {
            private val probeThreshold = min(256L * 1024L, totalLength)
            private var bytesRead = 0L
            private var probeStream: InputStream? =
                if (probeThreshold > 0L) {
                    ResumableRangeInputStream(
                        startOffset,
                        probeThreshold,
                        openEndedRange = false
                    )
                } else {
                    null
                }
            private var upgradedStream: InputStream? = null
            @Volatile private var closed = false
            private val oneByte = ByteArray(1)

            private fun ensureUpgraded(): InputStream? {
                if (closed || aborted) return null
                upgradedStream?.let { return it }
                val remaining = totalLength - bytesRead
                if (remaining <= 0L) return null
                runCatching { probeStream?.close() }
                probeStream = null
                val parallel = ParallelIsoPrefetchInputStream(
                    startOffset + bytesRead,
                    remaining,
                    tierSizeHint
                )
                upgradedStream = parallel
                return parallel
            }

            override fun read(): Int {
                val n = read(oneByte, 0, 1)
                return if (n < 0) -1 else (oneByte[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (closed || aborted) return -1
                if (len <= 0) return 0
                if (bytesRead >= totalLength) return -1
                if (upgradedStream == null && bytesRead < probeThreshold) {
                    val ps = probeStream
                    if (ps != null) {
                        val n = ps.read(b, off, len)
                        if (n > 0) {
                            bytesRead += n.toLong()
                            return n
                        }
                    }
                    if (bytesRead >= totalLength) return -1
                }
                val parallel = ensureUpgraded() ?: return -1
                val n = parallel.read(b, off, len)
                if (n > 0) bytesRead += n.toLong()
                return n
            }

            override fun close() {
                closed = true
                runCatching { probeStream?.close() }
                runCatching { upgradedStream?.close() }
                probeStream = null
                upgradedStream = null
            }
        }

        /**
         * 6-lane parallel HTTP 206 Range prefetcher (6 × 1 MiB = 6 MiB bounded read-ahead) for
         * high-bitrate 40–90 GiB (80–150 Mbps) Blu-ray ISOs. Saturates cloud-drive / NAS bandwidth
         * when single TCP streams throttle, bounds per-slice head-of-line latency with 12s call
         * timeouts, recycles buffers to avoid GC pauses, and recovers individual failed slices
         * locally without permanently downgrading the remaining stream to 1 lane.
         */
        private inner class ParallelIsoPrefetchInputStream(
            startOffset: Long,
            totalLength: Long,
            tierSizeHint: Long = totalLength,
            maxLanesOverride: Int = 0
        ) : InputStream() {
            private val effectiveTierBytes = max(totalLength, tierSizeHint)
            private val is32BitAbi = runCatching { android.os.Build.SUPPORTED_64_BIT_ABIS.isEmpty() }.getOrDefault(false)
            private val laneTier = NetdiskRangeReadAhead.resolveTierForMedia(effectiveTierBytes, bitrateHintBps)
            private val baseMaxLanes = if (maxLanesOverride > 0) min(maxLanesOverride, laneTier.lanes) else laneTier.lanes
            // On 32-bit TVs with high-bitrate ISOs (laneTier > 8), prefer 1 MiB slices × up to 12 lanes
            // (12 MiB in-flight, less RAM than 8 × 2 MiB = 16 MiB) so per-connection netdisk caps
            // don't bottleneck 40-95 Mbps Blu-ray playback.
            private val sliceSize =
                if (!isLocalMultiThreadProxy && effectiveTierBytes >= 8L * 1024L * 1024L * 1024L) {
                    if (is32BitAbi && baseMaxLanes > 8) 1024 * 1024 else 2 * 1024 * 1024
                } else {
                    1024 * 1024
                }
            private val maxLanes =
                when {
                    sliceSize >= 2 * 1024 * 1024 && is32BitAbi -> min(baseMaxLanes, 8)
                    is32BitAbi -> min(baseMaxLanes, 12)
                    else -> baseMaxLanes
                }
            private val proxyLaneUrl: String =
                if (maxLanesOverride > 0 && isLocalMultiThreadProxy) proxySliceUrlForLanes(maxLanes) else url
            @Volatile private var activeLanes = maxLanes
            private val endExclusive = startOffset + totalLength
            init {
                liveLanesVal = maxLanes
                lastSliceBytesVal = sliceSize
                if (totalLength > 4L * 1024L * 1024L) {
                    val totalSuffix =
                        if (effectiveTierBytes > totalLength) {
                            " total=${NetdiskRangeReadAhead.formatBytesGiB(effectiveTierBytes)}"
                        } else {
                            ""
                        }
                    val tierLabel = if (maxLanesOverride > 0) "PROXY_${maxLanes}LANE" else laneTier.name
                    val windowMiB =
                        if (maxLanesOverride > 0 && isLocalMultiThreadProxy) maxLanes.toLong()
                        else if (maxLanesOverride > 0) maxLanes * 2L
                        else laneTier.maxInFlightBytes / (1024L * 1024L)
                    val threadSuffix =
                        if (maxLanesOverride > 0 && isLocalMultiThreadProxy && proxyOriginalThreads > 0) {
                            val perLane = max(1, (proxyOriginalThreads + maxLanes - 1) / maxLanes)
                            " perLaneThread=$perLane/$proxyOriginalThreads"
                        } else {
                            ""
                        }
                    val tierSig = "$tierLabel|$maxLanes|$windowMiB$threadSuffix"
                    if (tierSig != lastLoggedIsoTier) {
                        lastLoggedIsoTier = tierSig
                        runCatching {
                            android.util.Log.i(
                                "RateTier",
                                "iso tier=$tierLabel size=${NetdiskRangeReadAhead.formatBytesGiB(totalLength)}$totalSuffix lanes=$maxLanes window=${windowMiB}MiB$threadSuffix"
                            )
                        }
                    }
                }
            }
            private val laneScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            private val myCalls = Collections.newSetFromMap(ConcurrentHashMap<okhttp3.Call, Boolean>())
            private val pending = java.util.ArrayDeque<Triple<Long, Int, kotlinx.coroutines.Deferred<ByteArray?>>>()
            private val bufferPool = java.util.concurrent.ArrayBlockingQueue<ByteArray>(if (is32BitAbi || sliceSize >= 2 * 1024 * 1024) min(maxLanes, 4) else maxLanes + 2)
            private var nextRequest = startOffset
            private var sliceIndex = 0
            private var curOffset = startOffset
            private var bytesDelivered = 0L
            private var curBuf: ByteArray? = null

            private fun targetLanesForProgress(): Int {
                return when {
                    bytesDelivered < 256L * 1024L -> min(activeLanes, 2)
                    bytesDelivered < 1024L * 1024L -> min(activeLanes, 6)
                    else -> activeLanes
                }
            }
            private var curLen = 0
            private var curPos = 0
            private var fallback: InputStream? = null
            @Volatile private var closed = false
            private val oneByte = ByteArray(1)

            private fun nextSliceSize(): Int {
                if (isLocalMultiThreadProxy) {
                    return when (sliceIndex) {
                        0, 1 -> 256 * 1024
                        2, 3 -> 512 * 1024
                        else -> 1024 * 1024
                    }
                }
                val proxyChunk = observedProxyChunkSize
                if (isLoopbackProxy && proxyChunk in (256 * 1024)..sliceSize && sliceIndex >= 4) {
                    return proxyChunk
                }
                return when (sliceIndex) {
                    0, 1 -> 256 * 1024
                    2, 3 -> 512 * 1024
                    4, 5 -> 1024 * 1024
                    else -> sliceSize
                }
            }

            private fun fetchSingleSliceFallback(from: Long, count: Int): ByteArray? {
                if (closed || aborted || count <= 0) return null
                return try {
                    ResumableRangeInputStream(from, count.toLong()).use { ins ->
                        val buf = if (count == sliceSize) borrowBuffer() else ByteArray(count)
                        var pos = 0
                        while (pos < count && !closed && !aborted) {
                            val n = ins.read(buf, pos, count - pos)
                            if (n < 0) break
                            if (n == 0) continue
                            pos += n
                        }
                        when {
                            pos == count -> buf
                            pos > 0 -> {
                                val trimmed = buf.copyOf(pos)
                                recycleBuffer(buf)
                                trimmed
                            }
                            else -> {
                                recycleBuffer(buf)
                                null
                            }
                        }
                    }
                } catch (_: Throwable) {
                    null
                }
            }

            private fun cancelMyCalls() {
                for (call in myCalls) {
                    runCatching { call.cancel() }
                    activeCalls.remove(call)
                }
                myCalls.clear()
            }

            private fun borrowBuffer(): ByteArray = bufferPool.poll() ?: ByteArray(sliceSize)

            private fun recycleBuffer(buf: ByteArray?) {
                if (buf != null && buf.size == sliceSize && !closed && !aborted) {
                    bufferPool.offer(buf)
                }
            }

            private suspend fun fetchSlice(from: Long, count: Int, callSlot: java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>? = null): ByteArray? {
                val buf = if (count == sliceSize) borrowBuffer() else ByteArray(count)
                var pos = 0
                var subErrors = 0
                while (pos < count && !closed && !aborted) {
                    val curFrom = from + pos
                    val targetUrl = if (isLocalMultiThreadProxy) proxyLaneUrl else resolveStreamingUrl()
                    val rb = Request.Builder().url(targetUrl)
                    var hasUa = false
                    for ((k, v) in reqHeaders) {
                        if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                            if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                            rb.header(k, v)
                        }
                    }
                    if (!hasUa) {
                        rb.header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36")
                    }
                    if (isLoopbackProxy && targetUrl == url) {
                        // Signal LocalProxy to skip serial chainChunks and preserve HTTP Keep-Alive
                        // so ISO 6-lane throughput matches 90GB MKV QuarkRangeReadAhead speed.
                        rb.header("X-Movie-Chunked-Client", "1")
                    }
                    rb.header("Range", "bytes=$curFrom-${from + count - 1}")
                    val req = rb.build()
                    val sliceClient = if (isLocalMultiThreadProxy) sharedIsoProxySliceClient else sharedIsoStreamClient
                    val call = sliceClient.newCall(req)
                    callSlot?.set(call)
                    myCalls.add(call)
                    activeCalls.add(call)
                    if (closed || aborted) {
                        myCalls.remove(call)
                        activeCalls.remove(call)
                        runCatching { call.cancel() }
                        recycleBuffer(buf)
                        return null
                    }
                    var gotThisCall = 0
                    var hardFail = false
                    try {
                        val t0 = android.os.SystemClock.elapsedRealtime()
                        call.execute().use { resp ->
                            lastTtfbMsVal = max(1L, android.os.SystemClock.elapsedRealtime() - t0)
                            lastSliceBytesVal = count
                            val code = resp.code
                            if (code == 429 || code == 503) {
                                retryCounter.incrementAndGet()
                                val prev = activeLanes
                                val next = max(NetdiskRangeReadAhead.MIN_BACKOFF_LANES, prev - 2)
                                if (next < prev) {
                                    activeLanes = next
                                    liveLanesVal = next
                                    logWarn("RateTier", "iso HTTP $code backoff: lanes $prev -> $next")
                                }
                            } else if (code == 403 || code == 404 || code == 410) {
                                logSliceWarnThrottled("iso slice HTTP $code at offset $curFrom")
                                if (targetUrl != url) {
                                    invalidateDirectUrlCache()
                                } else {
                                    hardFail = true
                                }
                            } else if (code != 206 && !(code == 200 && curFrom == 0L)) {
                                logSliceWarnThrottled("iso slice unexpected HTTP $code at offset $curFrom")
                            } else if (code == 206 || (code == 200 && curFrom == 0L)) {
                                val finalUrl = resp.request.url.toString()
                                if (finalUrl != url && !finalUrl.contains("127.0.0.1") && !finalUrl.contains("localhost")) {
                                    cachedDirectUrl = finalUrl
                                    cachedDirectUrlExpiresMs = System.currentTimeMillis() + 180_000L
                                }
                                val body = resp.body
                                if (body != null) {
                                    body.byteStream().use { ins ->
                                        while (pos < count && !closed && !aborted) {
                                            val n = ins.read(buf, pos, count - pos)
                                            if (n < 0) break
                                            if (n == 0) continue
                                            pos += n
                                            gotThisCall += n
                                            upstreamBytesCounter.addAndGet(n.toLong())
                                        }
                                    }
                                }
                                if (isLoopbackProxy && gotThisCall in (256 * 1024) until count && observedProxyChunkSize == 0) {
                                    observedProxyChunkSize = gotThisCall
                                }
                            }
                        }
                    } catch (err: Throwable) {
                        if (targetUrl != url) invalidateDirectUrlCache()
                        if (closed || aborted) {
                            recycleBuffer(buf)
                            return null
                        }
                        logSliceWarnThrottled("iso slice err=${err.javaClass.simpleName}: ${err.message} at offset $curFrom")
                    } finally {
                        myCalls.remove(call)
                        activeCalls.remove(call)
                    }
                    if (pos == count) return buf
                    if (pos > 0 && from + pos >= endExclusive) {
                        val trimmed = buf.copyOf(pos)
                        recycleBuffer(buf)
                        return trimmed
                    }
                    if (hardFail) break
                    if (gotThisCall <= 0) {
                        subErrors++
                        if (subErrors > 1) break
                        delay(80L * subErrors)
                    } else {
                        subErrors = 0
                    }
                }
                if (pos > 0) {
                    val trimmed = buf.copyOf(pos)
                    recycleBuffer(buf)
                    return trimmed
                }
                recycleBuffer(buf)
                return null
            }

            private fun fillLanes() {
                val laneCap = targetLanesForProgress()
                while (!closed && !aborted && pending.size < laneCap && nextRequest < endExclusive) {
                    val startPos = nextRequest
                    val targetSlice = nextSliceSize()
                    val count = min(targetSlice.toLong(), endExclusive - startPos).toInt()
                    sliceIndex++
                    nextRequest += count
                    val slot = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
                    val job = laneScope.async { fetchSlice(startPos, count, slot) }
                    job.invokeOnCompletion { if (job.isCancelled) runCatching { slot.get()?.cancel() } }
                    pending.addLast(Triple(startPos, count, job))
                }
            }

            private fun switchToFallback(): InputStream {
                fallback?.let { return it }
                cancelMyCalls()
                laneScope.cancel()
                pending.clear()
                bufferPool.clear()
                val rem = max(0L, endExclusive - curOffset)
                val fb = AsyncPrefetchInputStream(
                    ResumableRangeInputStream(curOffset, rem),
                    chunkSize = 128 * 1024,
                    maxQueuedChunks = 32
                )
                fallback = fb
                return fb
            }

            override fun read(): Int {
                val n = read(oneByte, 0, 1)
                return if (n <= 0) -1 else (oneByte[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len <= 0) return 0
                if (closed || aborted || curOffset >= endExclusive) return -1
                fallback?.let { return it.read(b, off, len) }
                while (true) {
                    val c = curBuf
                    if (c != null && curPos < curLen) {
                        val copy = min(len, curLen - curPos)
                        System.arraycopy(c, curPos, b, off, copy)
                        curPos += copy
                        curOffset += copy
                        bytesDelivered += copy
                        if (curPos >= curLen) {
                            curBuf = null
                            curLen = 0
                            curPos = 0
                            recycleBuffer(c)
                        }
                        return copy
                    }
                    if (closed || aborted || curOffset >= endExclusive) return -1
                    fillLanes()
                    val head = pending.pollFirst() ?: return -1
                    var data = try {
                        runBlocking {
                            if (isLocalMultiThreadProxy) {
                                // Local multi-thread proxies (/kaiser) already fan out upstream threads;
                                // skip speculative duplicate hedges to avoid amplifying upstream load.
                                head.third.await()
                            } else {
                                val hedgeTriggerMs = when {
                                    bytesDelivered < 2L * 1024L * 1024L -> 1_500L
                                    head.second >= 2 * 1024 * 1024 -> 4_000L
                                    else -> 2_500L
                                }
                                withTimeoutOrNull(hedgeTriggerMs) { head.third.await() }
                                    ?: run {
                                        // Speculative hedged retry when head-of-line slice stalls >0.9s/1.2s;
                                        // bounded to 10s so a hung socket never stalls ExoPlayer for 12+ seconds.
                                        val hedgeSlot = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>(null)
                                        val hedge = laneScope.async { fetchSlice(head.first, head.second, hedgeSlot) }
                                        hedge.invokeOnCompletion { if (hedge.isCancelled) runCatching { hedgeSlot.get()?.cancel() } }
                                        val raced = withTimeoutOrNull(10_000L) {
                                            val winner = select<ByteArray?> {
                                                head.third.onAwait { it }
                                                hedge.onAwait { it }
                                            }
                                            if (winner != null && winner.isNotEmpty()) {
                                                if (!head.third.isCompleted) head.third.cancel()
                                                if (!hedge.isCompleted) hedge.cancel()
                                                winner
                                            } else if (!head.third.isCompleted) {
                                                head.third.await()
                                            } else {
                                                hedge.await()
                                            }
                                        }
                                        if (raced == null || raced.isEmpty()) {
                                            if (!head.third.isCompleted) head.third.cancel()
                                            if (!hedge.isCompleted) hedge.cancel()
                                        }
                                        raced
                                    }
                            }
                        }
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    } catch (_: Throwable) {
                        null
                    }
                    if (closed || aborted) return -1
                    if (data == null || data.isEmpty()) {
                        retryCounter.incrementAndGet()
                        invalidateDirectUrlCache()
                        data = fetchSingleSliceFallback(head.first, head.second)
                    }
                    if (closed || aborted) return -1
                    if (data == null || data.isEmpty()) {
                        // Retry once more locally without permanently downgrading all 6 lanes to 1 TCP stream.
                        data = fetchSingleSliceFallback(head.first, min(head.second, 512 * 1024))
                    }
                    if (closed || aborted) return -1
                    if (data == null || data.isEmpty()) {
                        logSliceWarnThrottled("iso parallel lane stalled at offset ${head.first}; switching to single-lane prefetch")
                        return switchToFallback().read(b, off, len)
                    }
                    // If a partial slice was returned (e.g. proxy sub-chunk), re-queue the remainder
                    // ahead of subsequent lanes so stream byte continuity stays 100% intact.
                    if (data.size < head.second && head.first + data.size < endExclusive) {
                        val remStart = head.first + data.size
                        val remCount = head.second - data.size
                        val remJob = laneScope.async { fetchSlice(remStart, remCount) }
                        pending.addFirst(Triple(remStart, remCount, remJob))
                    }
                    curBuf = data
                    curLen = data.size
                    curPos = 0
                    fillLanes()
                }
            }

            override fun close() {
                if (closed) return
                closed = true
                cancelMyCalls()
                runCatching { laneScope.cancel() }
                pending.clear()
                curBuf = null
                bufferPool.clear()
                runCatching { fallback?.close() }
                fallback = null
            }
        }

        /**
         * Pooled-buffer producer-consumer read-ahead ring buffer (zero per-chunk allocation churn).
         * Releases all queued buffers immediately on close() or session abort.
         */
        private inner class AsyncPrefetchInputStream(
            private val upstream: InputStream,
            private val chunkSize: Int = 128 * 1024,
            maxQueuedChunks: Int = 32
        ) : InputStream() {
            private val eofSentinel = ByteArray(0)
            private val queue = java.util.concurrent.ArrayBlockingQueue<Pair<ByteArray, Int>>(maxQueuedChunks)
            private val pool = java.util.concurrent.ArrayBlockingQueue<ByteArray>(maxQueuedChunks + 2)
            @Volatile private var closed = false
            @Volatile private var upstreamError: IOException? = null
            private var curChunk: ByteArray? = null
            private var curLen = 0
            private var curPos = 0
            private val oneByte = ByteArray(1)
            private val producer: Thread = Thread({
                try {
                    while (!closed && !aborted) {
                        val buf = pool.poll() ?: ByteArray(chunkSize)
                        var filled = 0
                        while (filled < chunkSize && !closed && !aborted) {
                            val n = upstream.read(buf, filled, chunkSize - filled)
                            if (n < 0) break
                            if (n == 0) continue
                            filled += n
                        }
                        if (filled <= 0) break
                        val item = Pair(buf, filled)
                        while (!closed && !aborted) {
                            if (queue.offer(item, 150L, TimeUnit.MILLISECONDS)) break
                        }
                    }
                } catch (e: IOException) {
                    if (!closed && !aborted) upstreamError = e
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (t: Throwable) {
                    if (!closed && !aborted) upstreamError = IOException("ISO prefetch failed: ${t.message}", t)
                } finally {
                    runCatching { upstream.close() }
                    val eofItem = Pair(eofSentinel, 0)
                    while (!queue.offer(eofItem)) {
                        if (closed || aborted) break
                        queue.poll()
                    }
                }
            }, "kino-iso-prefetch").apply {
                isDaemon = true
                start()
            }

            override fun read(): Int {
                val n = read(oneByte, 0, 1)
                return if (n <= 0) -1 else (oneByte[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len <= 0) return 0
                if (closed || aborted) return -1
                while (true) {
                    val c = curChunk
                    if (c != null && curPos < curLen) {
                        val copy = min(len, curLen - curPos)
                        System.arraycopy(c, curPos, b, off, copy)
                        curPos += copy
                        if (curPos >= curLen) {
                            curChunk = null
                            curLen = 0
                            curPos = 0
                            if (!closed && !aborted) pool.offer(c)
                        }
                        return copy
                    }
                    if (closed || aborted) return -1
                    val next = try {
                        queue.poll(250L, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return -1
                    } ?: continue
                    if (next.first === eofSentinel) {
                        val err = upstreamError
                        if (err != null && !closed && !aborted) throw err
                        return -1
                    }
                    curChunk = next.first
                    curLen = next.second
                    curPos = 0
                }
            }

            override fun close() {
                if (closed) return
                closed = true
                producer.interrupt()
                runCatching { upstream.close() }
                queue.clear()
                pool.clear()
                curChunk = null
                curLen = 0
            }
        }

        private inner class ResumableRangeInputStream(
            startOffset: Long,
            private val totalLength: Long,
            private val openEndedRange: Boolean = false,
            private val streamUrl: String = url
        ) : InputStream() {
            private var curOffset = startOffset
            private var remaining = totalLength
            @Volatile private var closed = false
            @Volatile private var currentCall: okhttp3.Call? = null
            private var currentResp: okhttp3.Response? = null
            private var currentBody: InputStream? = null
            private val oneByte = ByteArray(1)

            private fun buildRequest(from: Long, toInclusive: Long): Request {
                val rb = Request.Builder().url(streamUrl)
                var hasUa = false
                for ((k, v) in reqHeaders) {
                    if (!k.equals("range", ignoreCase = true) && !k.equals("host", ignoreCase = true)) {
                        if (k.equals("user-agent", ignoreCase = true)) hasUa = true
                        rb.header(k, v)
                    }
                }
                if (!hasUa) {
                    rb.header("User-Agent", "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36")
                }
                if (openEndedRange) {
                    rb.header("Range", "bytes=$from-")
                } else {
                    rb.header("Range", "bytes=$from-$toInclusive")
                }
                return rb.build()
            }

            private fun closeCurrent() {
                val body = currentBody
                val resp = currentResp
                val call = currentCall
                currentBody = null
                currentResp = null
                currentCall = null
                if (call != null) {
                    activeCalls.remove(call)
                    runCatching { call.cancel() }
                }
                runCatching { body?.close() }
                runCatching { resp?.close() }
            }

            @Throws(IOException::class)
            private fun ensureConnected() {
                if (currentBody != null) return
                if (closed || aborted) throw IOException("ISO stream aborted")
                val endInclusive = curOffset + remaining - 1L
                val call = sharedIsoLongStreamClient.newCall(buildRequest(curOffset, endInclusive))
                currentCall = call
                activeCalls.add(call)
                val resp = try {
                    call.execute()
                } catch (e: IOException) {
                    activeCalls.remove(call)
                    currentCall = null
                    throw e
                }
                val code = resp.code
                if (code != 206 && !(code == 200 && curOffset == 0L)) {
                    resp.close()
                    activeCalls.remove(call)
                    currentCall = null
                    throw IOException("ISO stream HTTP $code at offset $curOffset")
                }
                val body = resp.body
                if (body == null) {
                    resp.close()
                    activeCalls.remove(call)
                    currentCall = null
                    throw IOException("Empty ISO stream response at offset $curOffset")
                }
                currentResp = resp
                currentBody = body.byteStream()
            }

            override fun read(): Int {
                val n = read(oneByte, 0, 1)
                return if (n <= 0) -1 else (oneByte[0].toInt() and 0xFF)
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (remaining <= 0L || closed || aborted) return -1
                val want = min(len.toLong(), remaining).toInt()
                if (want <= 0) return 0
                var lastErr: IOException? = null
                for (attempt in 0 until 6) {
                    if (closed || aborted) return -1
                    try {
                        ensureConnected()
                        val n = currentBody?.read(b, off, want) ?: -1
                        if (n > 0) {
                            upstreamBytesCounter.addAndGet(n.toLong())
                            curOffset += n
                            remaining -= n
                            if (remaining <= 0L) closeCurrent()
                            return n
                        }
                        // Premature upstream EOF before remaining == 0: reconnect seamlessly from curOffset
                        closeCurrent()
                        if (remaining <= 0L) return -1
                    } catch (e: IOException) {
                        closeCurrent()
                        if (closed || aborted) return -1
                        lastErr = e
                        logSliceWarnThrottled("iso single-stream err=${e.javaClass.simpleName}: ${e.message} at offset $curOffset")
                    }
                    if (attempt < 5) {
                        val backoffMs = min(1500L, 150L * (attempt + 1))
                        try {
                            Thread.sleep(backoffMs)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            return -1
                        }
                    }
                }
                if (lastErr != null) throw lastErr
                return -1
            }

            override fun close() {
                closed = true
                closeCurrent()
            }
        }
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
                if (!streamingMode && lastSeqBlockIdx == idx - 1L) {
                    prefetchAhead(idx + 1L)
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
            val reqBuilder = Request.Builder().url(metadataUrl)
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
                                    if (n > 0) upstreamBytesCounter.addAndGet(n.toLong())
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

    private data class Segment(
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
