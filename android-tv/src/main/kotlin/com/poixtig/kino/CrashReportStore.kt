// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import kotlin.math.abs
import com.poixtig.kino.core.SpiderRuntime

/**
 * Local crash report capture, privacy redaction, bounded storage, and GitHub Issue Markdown
 * formatting.
 *
 * Never records or surfaces reports while Privacy Space (`privateMode`) is active. Strict API 23
 * compatibility: all Android 11+ (`ApplicationExitInfo`) APIs are isolated in
 * [Api30ExitReasonHelper].
 */
internal object CrashReportStore {
    const val GITHUB_REPO = "Poixtig/Kino"
    const val RELAY_ENDPOINT = ""
    const val GITHUB_ISSUES_NEW_URL = "https://github.com/Poixtig/Kino/issues/new"

    const val DIR_NAME = "crash_reports"
    const val MAX_REPORTS = 5
    const val MAX_REPORT_BYTES = 180 * 1024
    const val MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L
    const val MAX_APPLOG_LINES = 300
    const val MAX_STACK_CHARS = 24_000
    const val MAX_GITHUB_URL_BODY_CHARS = 3400

    const val KIND_JAVA = "java_exception"
    const val KIND_NATIVE = "native_crash"
    const val KIND_LOW_MEMORY = "low_memory"
    const val KIND_ANR = "anr"
    const val KIND_DIAGNOSTIC = "manual_diagnostic"

    private val NEWLINE_PATTERN = Pattern.compile("\n")
    private val METHOD_NAME_PATTERN = Pattern.compile("[\\w.$<>]+")
    private val exitStateSerial = AtomicInteger()

    enum class ExitPhase {
        STARTUP,
        PLAYER_OPENING,
        PLAYER_PREPARED,
        PLAYER_RELEASE,
    }

    class CrashReport {
        @JvmField var id: String = ""
        @JvmField var timestampMs: Long = 0L
        @JvmField var kind: String = KIND_JAVA
        @JvmField var screen: String = "未知页面"
        @JvmField var summary: String = ""
        @JvmField var fingerprint: String = ""
        @JvmField var appVersion: String = ""
        @JvmField var appVersionCode: Int = 0
        @JvmField var edition: String = "android-tv"
        @JvmField var deviceModel: String = ""
        @JvmField var manufacturer: String = ""
        @JvmField var board: String = ""
        @JvmField var hardware: String = ""
        @JvmField var abi: String = ""
        @JvmField var androidRelease: String = ""
        @JvmField var sdkInt: Int = 0
        @JvmField var memoryClassMb: Int = 0
        @JvmField var playbackSnapshot: String = ""
        @JvmField var stackTrace: String = ""
        @JvmField var recentLogs: String = ""
        @JvmField var submitted: Boolean = false
        @JvmField var submittedIssueNumber: Int = 0
        @JvmField var submittedIssueUrl: String = ""

        @Throws(Exception::class)
        fun toJson(): JSONObject {
            val o = JSONObject()
            o.put("id", id)
            o.put("timestampMs", timestampMs)
            o.put("kind", kind)
            o.put("screen", screen)
            o.put("summary", summary)
            o.put("fingerprint", fingerprint)
            o.put("appVersion", appVersion)
            o.put("appVersionCode", appVersionCode)
            o.put("edition", edition)
            o.put("deviceModel", deviceModel)
            o.put("manufacturer", manufacturer)
            o.put("board", board)
            o.put("hardware", hardware)
            o.put("abi", abi)
            o.put("androidRelease", androidRelease)
            o.put("sdkInt", sdkInt)
            o.put("memoryClassMb", memoryClassMb)
            o.put("playbackSnapshot", playbackSnapshot)
            o.put("stackTrace", stackTrace)
            o.put("recentLogs", recentLogs)
            o.put("submitted", submitted)
            o.put("submittedIssueNumber", submittedIssueNumber)
            o.put("submittedIssueUrl", submittedIssueUrl)
            return o
        }

        fun displayTime(): String {
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)
            return fmt.format(Date(if (timestampMs > 0) timestampMs else System.currentTimeMillis()))
        }

        fun kindLabel(): String =
            when (kind) {
                KIND_NATIVE -> "Native 底层崩溃"
                KIND_LOW_MEMORY -> "内存不足 (OOM/LMK)"
                KIND_ANR -> "无响应 (ANR)"
                KIND_DIAGNOSTIC -> "运行诊断日志"
                else -> "应用异常闪退"
            }

        companion object {
            @JvmStatic
            fun fromJson(o: JSONObject?): CrashReport? {
                if (o == null) return null
                val r = CrashReport()
                r.id = o.optString("id", "")
                r.timestampMs = o.optLong("timestampMs", 0L)
                r.kind = o.optString("kind", KIND_JAVA)
                r.screen = o.optString("screen", "未知页面")
                r.summary = o.optString("summary", "")
                r.fingerprint = o.optString("fingerprint", "")
                r.appVersion = o.optString("appVersion", "")
                r.appVersionCode = o.optInt("appVersionCode", 0)
                r.edition = o.optString("edition", "android-tv")
                r.deviceModel = o.optString("deviceModel", "")
                r.manufacturer = o.optString("manufacturer", "")
                r.board = o.optString("board", "")
                r.hardware = o.optString("hardware", "")
                r.abi = o.optString("abi", "")
                r.androidRelease = o.optString("androidRelease", "")
                r.sdkInt = o.optInt("sdkInt", 0)
                r.memoryClassMb = o.optInt("memoryClassMb", 0)
                r.playbackSnapshot = o.optString("playbackSnapshot", "")
                r.stackTrace = o.optString("stackTrace", "")
                r.recentLogs = o.optString("recentLogs", "")
                r.submitted = o.optBoolean("submitted", false)
                r.submittedIssueNumber = o.optInt("submittedIssueNumber", 0)
                r.submittedIssueUrl = o.optString("submittedIssueUrl", "")
                return if (r.id.isEmpty()) null else r
            }
        }
    }

    @JvmStatic
    fun reportDir(filesDir: File?): File = File(filesDir, DIR_NAME)

    /** Strips URLs, tokens, cookies, credentials, LAN IPs, and storage paths before writing. */
    @JvmStatic
    fun sanitize(raw: String?): String = KinoCrashReportFormatAndRedactSupport.sanitize(raw)

    @JvmStatic
    fun computeFingerprint(kind: String?, exceptionType: String?, stackTrace: String?): String =
        KinoCrashReportFormatAndRedactSupport.computeFingerprint(kind, exceptionType, stackTrace)

    @JvmStatic
    fun formatStackTrace(error: Throwable?): String =
        KinoCrashReportFormatAndRedactSupport.formatStackTrace(error, MAX_STACK_CHARS)

    @JvmStatic
    fun collectSanitizedAppLogs(maxLines: Int): String {
        val all = AppLog.entries()
        if (all.isEmpty()) return ""
        val start = maxOf(0, all.size - maxOf(1, maxLines))
        val sb = StringBuilder()
        for (i in start until all.size) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(sanitize(all[i]))
        }
        return sb.toString()
    }

    /**
     * Synchronously captures an uncaught Java crash on the crashing thread before handing control
     * to the system default uncaught exception handler.
     */
    @JvmStatic
    fun recordUncaughtCrash(activity: MainActivity?, thread: Thread?, error: Throwable?) {
        if (activity == null || activity.privateMode || error == null) return
        try {
            val filesDir = activity.filesDir ?: return
            val report = createBaseReport(activity, KIND_JAVA)
            report.screen = detectScreenLabel(activity)
            val baseSnap = capturePlaybackSnapshot(activity)
        val spiderSnap = SpiderRuntime.formatDiagnosticSummary()
        report.playbackSnapshot = if (baseSnap.isEmpty()) "spider={$spiderSnap}" else "$baseSnap | spider={$spiderSnap}"
            var exName = error.javaClass.simpleName
            if (exName.isEmpty()) exName = error.javaClass.name
            var msg = sanitize(error.message)
            if (msg.length > 120) msg = "${msg.substring(0, 120)}…"
            report.summary = "${report.screen} · $exName${if (msg.isEmpty()) "" else ": $msg"}"
            val threadName = if (thread == null) "?" else sanitize(thread.name)
            report.stackTrace = "Thread: $threadName\n${formatStackTrace(error)}"
            report.fingerprint = computeFingerprint(KIND_JAVA, exName, report.stackTrace)
            report.recentLogs = collectSanitizedAppLogs(MAX_APPLOG_LINES)
            saveReport(filesDir, report)
        } catch (_: Throwable) {
            // Never throw inside an uncaught exception handler.
        }
    }

    /** Creates a manual sanitized diagnostic snapshot (never written inside Privacy Space). */
    @JvmStatic
    fun buildManualDiagnostic(activity: MainActivity): CrashReport {
        val report = createBaseReport(activity, KIND_DIAGNOSTIC)
        report.screen = "设置 · 运行诊断"
        report.summary = "手动反馈运行诊断日志"
        report.playbackSnapshot = capturePlaybackSnapshot(activity)
        report.stackTrace = "(用户手动导出当前运行态日志，无未捕获异常堆栈)"
        report.fingerprint =
            computeFingerprint(
                KIND_DIAGNOSTIC,
                "${report.appVersion}_${report.sdkInt}",
                report.deviceModel,
            )
        report.recentLogs = collectSanitizedAppLogs(MAX_APPLOG_LINES)
        return report
    }

    private fun createBaseReport(activity: MainActivity, kind: String): CrashReport {
        val r = CrashReport()
        val now = System.currentTimeMillis()
        r.timestampMs = now
        r.kind = kind
        r.id = "crash_${now}_${String.format(Locale.US, "%04x", (now and 0xffff).toInt())}"
        try {
            r.appVersion = UpdateManager.installedVersion(activity)
            r.appVersionCode = UpdateManager.installedCode(activity)
            r.edition = if (activity.isTvDevice()) "android-tv" else "android-mobile"
        } catch (_: Throwable) {
        }
        r.deviceModel = safeStr(Build.MODEL)
        r.manufacturer = safeStr(Build.MANUFACTURER)
        r.board = safeStr(Build.BOARD)
        r.hardware = safeStr(Build.HARDWARE)
        r.androidRelease = safeStr(Build.VERSION.RELEASE)
        r.sdkInt = Build.VERSION.SDK_INT
        @Suppress("DEPRECATION")
        r.abi =
            if (Build.VERSION.SDK_INT >= 21 && !Build.SUPPORTED_ABIS.isNullOrEmpty()) {
                safeStr(Build.SUPPORTED_ABIS[0])
            } else {
                safeStr(Build.CPU_ABI)
            }
        try {
            val am = activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) r.memoryClassMb = am.memoryClass
        } catch (_: Throwable) {
        }
        return r
    }

    private fun detectScreenLabel(a: MainActivity): String {
        return try {
            val cur = a.current ?: return "启动中"
            when {
                cur.player -> if (a.isLive()) "直播播放页" else "点播播放页"
                cur.home -> "首页"
                a.searchScreen != null -> "搜索页"
                else -> "详情/浏览页"
            }
        } catch (_: Throwable) {
            "未知页面"
        }
    }

    private fun capturePlaybackSnapshot(a: MainActivity): String {
        return try {
            val sb = StringBuilder()
            val prefs = a.prefs
            if (prefs != null) {
                val engine = prefs.getInt(Prefs.PLAYER_ENGINE, 0)
                val dec = prefs.getInt(Prefs.DECODER_MODE, 0)
                val out = prefs.getInt(Prefs.VIDEO_OUTPUT, 0)
                sb.append("engine=").append(engine)
                    .append(", decoder=").append(dec)
                    .append(", output=").append(out)
            }
            val player = a.player
            if (player != null) {
                sb.append(", prepared=").append(a.prepared)
                sb.append(", hdr=").append(player.isHdrVideo())
                val res = sanitize(player.videoResolution())
                if (res.isNotEmpty()) sb.append(", res=").append(res)
            }
            sb.toString()
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * On Android 11+ (API 30+), imports recent Native crashes / LMK OOM kills / ANRs from
     * [ActivityManager.getHistoricalProcessExitReasons] so even native/LMK exits (e.g. Android 14
     * TV boxes) can be reviewed and reported on next launch.
     */
    @JvmStatic
    fun collectHistoricalExitReasons(activity: MainActivity?) {
        if (activity == null || activity.privateMode || Build.VERSION.SDK_INT < 30) return
        try {
            Api30ExitReasonHelper.collect(activity)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun notePlayerState(activity: MainActivity, phase: ExitPhase) {
        val prefs = activity.prefs
        var activeEngine = prefs?.getInt(Prefs.PLAYER_ENGINE, 0) ?: 0
        when (activity.player) {
            is MpvPlayer -> activeEngine = 3
            is SystemPlayer -> activeEngine = 1
            null -> {}
            else -> activeEngine = 0
        }
        noteExitState(activity, phase, activeEngine, prefs?.getInt(Prefs.DECODER_MODE, 0) ?: 0)
    }

    @JvmStatic
    fun noteExitState(activity: MainActivity, phase: ExitPhase, engine: Int, decoder: Int) {
        if (Build.VERSION.SDK_INT < 30) return
        val state = if (activity.privateMode) null else encodeExitState(phase, engine, decoder)
        val serial = exitStateSerial.incrementAndGet()
        activity.worker.execute {
            if (serial == exitStateSerial.get()) {
                Api30ExitReasonHelper.updateState(activity, state, serial)
            }
        }
    }

    @JvmStatic
    fun encodeExitState(phase: ExitPhase, engine: Int, decoder: Int): ByteArray =
        byteArrayOf(
            'M'.code.toByte(),
            'M'.code.toByte(),
            1,
            phase.ordinal.toByte(),
            (if (engine in 0..3) engine else -1).toByte(),
            (if (decoder in 0..2) decoder else -1).toByte(),
        )

    @JvmStatic
    fun describeExitState(state: ByteArray?): String {
        val phases = ExitPhase.values()
        if (state == null ||
            state.size != 6 ||
            state[0] != 'M'.code.toByte() ||
            state[1] != 'M'.code.toByte() ||
            state[2] != 1.toByte() ||
            state[3] < 0 ||
            state[3] >= phases.size
        ) {
            return ""
        }
        val engines = arrayOf("Exo", "System", "IJK", "MPV")
        val decoders = arrayOf("Auto", "Hardware", "Software preferred")
        val out = StringBuilder(phases[state[3].toInt()].name)
        val engIdx = state[4].toInt()
        if (engIdx in engines.indices) {
            out.append(" / Requested engine: ").append(engines[engIdx])
        }
        val decIdx = state[5].toInt()
        if (decIdx in decoders.indices) {
            out.append(" / Requested decoder: ").append(decoders[decIdx])
        }
        return out.toString()
    }

    /** Only Java frame names from the main thread enter a user-reviewable ANR report. */
    @JvmStatic
    @Throws(IOException::class)
    fun mainThreadFrames(trace: InputStream?): String {
        if (trace == null) return ""
        val buffer = ByteArray(96 * 1024)
        var total = 0
        while (total < buffer.size) {
            val n = trace.read(buffer, total, buffer.size - total)
            if (n <= 0) break
            total += n
        }
        val frames = StringBuilder()
        var main = false
        var count = 0
        for (raw in NEWLINE_PATTERN.split(String(buffer, 0, total, StandardCharsets.UTF_8))) {
            val line = raw.trim()
            if (line.startsWith("\"")) {
                if (main) break
                main = line.startsWith("\"main\"")
            } else if (main && line.startsWith("at ")) {
                val end = line.indexOf('(')
                if (end in 4..240) {
                    val method = line.substring(3, end)
                    if (METHOD_NAME_PATTERN.matcher(method).matches()) {
                        frames.append("\n  at ").append(method)
                        if (++count == 16) break
                    }
                }
            }
        }
        return frames.toString()
    }

    private object Api30ExitReasonHelper {
        private var writtenState: ByteArray? = null

        @Synchronized
        fun updateState(context: Context, state: ByteArray?, serial: Int) {
            if (serial != exitStateSerial.get() || Arrays.equals(writtenState, state)) return
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    am.setProcessStateSummary(state)
                    writtenState = state
                }
            } catch (_: RuntimeException) {
                // Some television variants restrict or throttle process summaries.
            }
        }

        fun collect(activity: MainActivity) {
            if (Build.VERSION.SDK_INT < 30) return
            val am = activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val prefs = activity.prefs
            val filesDir = activity.filesDir
            if (am == null || prefs == null || filesDir == null) return
            val lastSeenTs = prefs.getLong(Prefs.CRASH_LAST_EXIT_TS, 0L)
            val reasons = am.getHistoricalProcessExitReasons(activity.packageName, 0, 5)
            if (reasons.isNullOrEmpty()) return

            val existing = ArrayList(loadReports(filesDir))
            var newestTs = lastSeenTs
            for (info in reasons) {
                if (info == null) continue
                val ts = info.timestamp
                if (ts <= lastSeenTs) continue
                if (ts > newestTs) newestTs = ts
                val reason = info.reason
                val kind =
                    when (reason) {
                        ApplicationExitInfo.REASON_CRASH_NATIVE -> KIND_NATIVE
                        ApplicationExitInfo.REASON_LOW_MEMORY -> KIND_LOW_MEMORY
                        ApplicationExitInfo.REASON_ANR -> KIND_ANR
                        else -> continue
                    }
                // Dedupe if a Java uncaught crash already captured the same process death (±5s).
                val nearExisting = existing.any { abs(it.timestampMs - ts) <= 5000L }
                if (nearExisting) continue

                val r = createBaseReport(activity, kind)
                r.timestampMs = ts
                r.id = "exit_${ts}_${String.format(Locale.US, "%04x", reason and 0xffff)}"
                r.screen = "上次运行进程异常终止"
                var desc = sanitize(info.description)
                if (desc.length > 140) desc = "${desc.substring(0, 140)}…"
                r.summary =
                    "${r.kindLabel()} (status=${info.status}${if (desc.isEmpty()) ")" else ", $desc)"}"
                r.stackTrace =
                    "ProcessExitReason: $reason\n" +
                        "Status/Signal: ${info.status}\n" +
                        "PSS(KB): ${info.pss} / RSS(KB): ${info.rss}" +
                        (if (desc.isEmpty()) "" else "\nDescription: $desc")
                val state = describeExitState(info.processStateSummary)
                if (state.isNotEmpty()) r.stackTrace += "\nLast playback state: $state"
                var frames = ""
                if (reason == ApplicationExitInfo.REASON_ANR) {
                    try {
                        info.traceInputStream?.use { input -> frames = mainThreadFrames(input) }
                    } catch (_: Exception) {
                        // Some television firmware supplies an exit reason without a trace.
                    }
                    r.stackTrace +=
                        if (frames.isEmpty()) "\nMain thread: no Java frames available from Android"
                        else "\nMain thread:$frames"
                }
                r.fingerprint = computeFingerprint(kind, "reason_${reason}_sig_${info.status}", frames)
                saveReport(filesDir, r)
                existing.add(r)
            }
            if (newestTs > lastSeenTs) {
                prefs.edit().putLong(Prefs.CRASH_LAST_EXIT_TS, newestTs).apply()
            }
        }
    }

    @JvmStatic
    @Synchronized
    fun saveReport(filesDir: File?, report: CrashReport?) {
        if (filesDir == null || report == null) return
        val dir = reportDir(filesDir)
        if (!dir.exists() && !dir.mkdirs()) return
        try {
            val data = encodeBoundedJson(report)
            val target = File(dir, "${sanitizeFileName(report.id)}.json")
            val tmp = File(dir, "${target.name}.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(data)
                out.flush()
            }
            if (!tmp.renameTo(target)) {
                // Fallback direct overwrite on filesystems where rename over existing fails.
                FileOutputStream(target).use { out ->
                    out.write(data)
                    out.flush()
                }
                tmp.delete()
            }
            pruneReports(filesDir, System.currentTimeMillis())
        } catch (_: Exception) {
        }
    }

    @Throws(Exception::class)
    private fun encodeBoundedJson(report: CrashReport): ByteArray {
        var raw = report.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        if (raw.size <= MAX_REPORT_BYTES) return raw
        if (report.recentLogs.length > 2048) {
            report.recentLogs = report.recentLogs.substring(report.recentLogs.length - 2048)
            raw = report.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        }
        if (raw.size > MAX_REPORT_BYTES && report.stackTrace.length > 4096) {
            report.stackTrace =
                "${report.stackTrace.substring(0, 4096)}\n... [truncated to 60KB budget]"
            raw = report.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        }
        return raw
    }

    @JvmStatic
    @Synchronized
    fun loadReports(filesDir: File?): List<CrashReport> {
        val list = ArrayList<CrashReport>()
        if (filesDir == null) return list
        pruneReports(filesDir, System.currentTimeMillis())
        val dir = reportDir(filesDir)
        val files = dir.listFiles() ?: return list
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".json")) continue
            try {
                val bytes = readAllBytes(f, MAX_REPORT_BYTES + 4096)
                val obj = JSONObject(String(bytes, StandardCharsets.UTF_8))
                val r = CrashReport.fromJson(obj)
                if (r != null) list.add(r)
            } catch (_: Exception) {
                f.delete()
            }
        }
        list.sortWith { a, b -> b.timestampMs.compareTo(a.timestampMs) }
        return list
    }

    @JvmStatic
    fun loadUnsubmittedReports(filesDir: File?): List<CrashReport> {
        return loadReports(filesDir).filter { !it.submitted }
    }

    @JvmStatic
    @Synchronized
    fun markSubmitted(
        filesDir: File?,
        reports: List<CrashReport>?,
        issueNumber: Int,
        issueUrl: String?,
    ) {
        if (filesDir == null || reports == null) return
        for (r in reports) {
            if (r.id.isEmpty()) continue
            r.submitted = true
            r.submittedIssueNumber = issueNumber
            r.submittedIssueUrl = issueUrl ?: ""
            if (KIND_DIAGNOSTIC != r.kind) {
                saveReport(filesDir, r)
            }
        }
    }

    @JvmStatic
    @Synchronized
    fun clearAll(filesDir: File?) {
        if (filesDir == null) return
        val dir = reportDir(filesDir)
        val files = dir.listFiles() ?: return
        for (f in files) {
            f.delete()
        }
    }

    @JvmStatic
    @Synchronized
    fun pruneReports(filesDir: File?, nowMs: Long) {
        val dir = reportDir(filesDir)
        val files = dir.listFiles()
        if (files == null || files.isEmpty()) return
        val valid = ArrayList<File>()
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".json")) {
                f.delete()
                continue
            }
            if (nowMs - f.lastModified() > MAX_AGE_MS && f.lastModified() > 0) {
                f.delete()
                continue
            }
            valid.add(f)
        }
        if (valid.size <= MAX_REPORTS) return
        valid.sortWith { a, b -> b.lastModified().compareTo(a.lastModified()) }
        for (i in MAX_REPORTS until valid.size) {
            valid[i].delete()
        }
    }

    @JvmStatic
    fun formatIssueTitle(reports: List<CrashReport>?): String =
        KinoCrashReportFormatAndRedactSupport.formatIssueTitle(reports)

    @JvmStatic
    fun formatIssueMarkdown(reports: List<CrashReport>?): String =
        KinoCrashReportFormatAndRedactSupport.formatIssueMarkdown(reports)

    @JvmStatic
    fun buildGithubNewIssueUrl(reports: List<CrashReport>?): String =
        KinoCrashReportFormatAndRedactSupport.buildGithubNewIssueUrl(
            reports,
            GITHUB_ISSUES_NEW_URL,
            MAX_GITHUB_URL_BODY_CHARS,
        )

    private fun sanitizeFileName(raw: String?): String =
        KinoCrashReportFormatAndRedactSupport.sanitizeFileName(raw)

    private fun safeStr(s: String?): String = s?.trim() ?: ""

    @Throws(IOException::class)
    private fun readAllBytes(file: File, maxBytes: Int): ByteArray {
        FileInputStream(file).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) throw IOException("Crash report exceeds size limit")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    @JvmStatic
    fun buildIssueLabels(primary: CrashReport?): List<String> =
        KinoCrashReportFormatAndRedactSupport.buildIssueLabels(primary)
}
