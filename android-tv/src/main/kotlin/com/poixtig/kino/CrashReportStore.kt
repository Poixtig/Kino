// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.poixtig.kino.core.SpiderRuntime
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

/**
 * Bounded local crash-report store, privacy-safe log collector, Android 11+ exit-reason importer,
 * and GitHub Issue Markdown bridge. Never records or exposes reports while Privacy Space is active.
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

    private val LINE_SPLIT_PAT = Pattern.compile("\n")
    private val FRAME_METHOD_PAT = Pattern.compile("[\\w.$<>]+")
    private val exitStateSeq = AtomicInteger()

    private val ENGINE_LABELS = arrayOf("Exo", "System", "IJK", "MPV")
    private val DECODER_LABELS = arrayOf("Auto", "Hardware", "Software preferred")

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
        fun toJson(): JSONObject =
            JSONObject().apply {
                put("id", id)
                put("timestampMs", timestampMs)
                put("kind", kind)
                put("screen", screen)
                put("summary", summary)
                put("fingerprint", fingerprint)
                put("appVersion", appVersion)
                put("appVersionCode", appVersionCode)
                put("edition", edition)
                put("deviceModel", deviceModel)
                put("manufacturer", manufacturer)
                put("board", board)
                put("hardware", hardware)
                put("abi", abi)
                put("androidRelease", androidRelease)
                put("sdkInt", sdkInt)
                put("memoryClassMb", memoryClassMb)
                put("playbackSnapshot", playbackSnapshot)
                put("stackTrace", stackTrace)
                put("recentLogs", recentLogs)
                put("submitted", submitted)
                put("submittedIssueNumber", submittedIssueNumber)
                put("submittedIssueUrl", submittedIssueUrl)
            }

        fun displayTime(): String {
            val ts = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
            return SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(ts))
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
                val report = CrashReport().apply {
                    id = o.optString("id", "")
                    timestampMs = o.optLong("timestampMs", 0L)
                    kind = o.optString("kind", KIND_JAVA)
                    screen = o.optString("screen", "未知页面")
                    summary = o.optString("summary", "")
                    fingerprint = o.optString("fingerprint", "")
                    appVersion = o.optString("appVersion", "")
                    appVersionCode = o.optInt("appVersionCode", 0)
                    edition = o.optString("edition", "android-tv")
                    deviceModel = o.optString("deviceModel", "")
                    manufacturer = o.optString("manufacturer", "")
                    board = o.optString("board", "")
                    hardware = o.optString("hardware", "")
                    abi = o.optString("abi", "")
                    androidRelease = o.optString("androidRelease", "")
                    sdkInt = o.optInt("sdkInt", 0)
                    memoryClassMb = o.optInt("memoryClassMb", 0)
                    playbackSnapshot = o.optString("playbackSnapshot", "")
                    stackTrace = o.optString("stackTrace", "")
                    recentLogs = o.optString("recentLogs", "")
                    submitted = o.optBoolean("submitted", false)
                    submittedIssueNumber = o.optInt("submittedIssueNumber", 0)
                    submittedIssueUrl = o.optString("submittedIssueUrl", "")
                }
                return report.takeIf { it.id.isNotEmpty() }
            }
        }
    }

    @JvmStatic
    fun reportDir(filesDir: File?): File = File(filesDir, DIR_NAME)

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
        val entries = AppLog.entries()
        if (entries.isEmpty()) return ""
        val start = maxOf(0, entries.size - maxOf(1, maxLines))
        return buildString {
            for (i in start until entries.size) {
                if (isNotEmpty()) append('\n')
                append(sanitize(entries[i]))
            }
        }
    }

    @JvmStatic
    fun recordUncaughtCrash(activity: MainActivity?, thread: Thread?, error: Throwable?) {
        if (activity == null || activity.privateMode || error == null) return
        try {
            val filesDir = activity.filesDir ?: return
            val report = buildBaseReport(activity, KIND_JAVA)
            report.screen = resolveScreenLabel(activity)
            val playbackSnap = buildPlaybackSnapshot(activity)
            val spiderSnap = SpiderRuntime.formatDiagnosticSummary()
            report.playbackSnapshot =
                if (playbackSnap.isEmpty()) "spider={$spiderSnap}"
                else "$playbackSnap | spider={$spiderSnap}"

            val exName = error.javaClass.simpleName.ifEmpty { error.javaClass.name }
            val cleanMsg =
                sanitize(error.message).let { if (it.length > 120) "${it.substring(0, 120)}…" else it }
            report.summary =
                "${report.screen} · $exName${if (cleanMsg.isEmpty()) "" else ": $cleanMsg"}"
            val threadLabel = if (thread == null) "?" else sanitize(thread.name)
            report.stackTrace = "Thread: $threadLabel\n${formatStackTrace(error)}"
            report.fingerprint = computeFingerprint(KIND_JAVA, exName, report.stackTrace)
            report.recentLogs = collectSanitizedAppLogs(MAX_APPLOG_LINES)
            saveReport(filesDir, report)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun buildManualDiagnostic(activity: MainActivity): CrashReport {
        val report = buildBaseReport(activity, KIND_DIAGNOSTIC)
        report.screen = "设置 · 运行诊断"
        report.summary = "手动反馈运行诊断日志"
        report.playbackSnapshot = buildPlaybackSnapshot(activity)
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
        val engine =
            when (activity.player) {
                is MpvPlayer -> 3
                is SystemPlayer -> 1
                null -> prefs?.getInt(Prefs.PLAYER_ENGINE, 0) ?: 0
                else -> 0
            }
        noteExitState(activity, phase, engine, prefs?.getInt(Prefs.DECODER_MODE, 0) ?: 0)
    }

    @JvmStatic
    fun noteExitState(activity: MainActivity, phase: ExitPhase, engine: Int, decoder: Int) {
        if (Build.VERSION.SDK_INT < 30) return
        val encoded = if (activity.privateMode) null else encodeExitState(phase, engine, decoder)
        val serial = exitStateSeq.incrementAndGet()
        activity.worker.execute {
            if (serial == exitStateSeq.get()) {
                Api30ExitReasonHelper.updateState(activity, encoded, serial)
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
        return buildString {
            append(phases[state[3].toInt()].name)
            val engIdx = state[4].toInt()
            if (engIdx in ENGINE_LABELS.indices) {
                append(" / Requested engine: ").append(ENGINE_LABELS[engIdx])
            }
            val decIdx = state[5].toInt()
            if (decIdx in DECODER_LABELS.indices) {
                append(" / Requested decoder: ").append(DECODER_LABELS[decIdx])
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun mainThreadFrames(trace: InputStream?): String {
        if (trace == null) return ""
        val buf = ByteArray(96 * 1024)
        var filled = 0
        while (filled < buf.size) {
            val n = trace.read(buf, filled, buf.size - filled)
            if (n <= 0) break
            filled += n
        }
        val out = StringBuilder()
        var inMain = false
        var frameCount = 0
        for (rawLine in LINE_SPLIT_PAT.split(String(buf, 0, filled, StandardCharsets.UTF_8))) {
            val line = rawLine.trim()
            if (line.startsWith("\"")) {
                if (inMain) break
                inMain = line.startsWith("\"main\"")
            } else if (inMain && line.startsWith("at ")) {
                val paren = line.indexOf('(')
                if (paren in 4..240) {
                    val method = line.substring(3, paren)
                    if (FRAME_METHOD_PAT.matcher(method).matches()) {
                        out.append("\n  at ").append(method)
                        if (++frameCount == 16) break
                    }
                }
            }
        }
        return out.toString()
    }

    @JvmStatic
    @Synchronized
    fun saveReport(filesDir: File?, report: CrashReport?) {
        if (filesDir == null || report == null) return
        val dir = reportDir(filesDir)
        if (!dir.exists() && !dir.mkdirs()) return
        try {
            val payload = encodeWithinBudget(report)
            val target = File(dir, "${sanitizeFileName(report.id)}.json")
            val tmp = File(dir, "${target.name}.tmp")
            FileOutputStream(tmp).use {
                it.write(payload)
                it.flush()
            }
            if (!tmp.renameTo(target)) {
                FileOutputStream(target).use {
                    it.write(payload)
                    it.flush()
                }
                tmp.delete()
            }
            pruneReports(filesDir, System.currentTimeMillis())
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    @Synchronized
    fun loadReports(filesDir: File?): List<CrashReport> {
        val loaded = ArrayList<CrashReport>()
        if (filesDir == null) return loaded
        pruneReports(filesDir, System.currentTimeMillis())
        val files = reportDir(filesDir).listFiles() ?: return loaded
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".json")) continue
            try {
                val bytes = readBoundedFile(file, MAX_REPORT_BYTES + 4096)
                val report = CrashReport.fromJson(JSONObject(String(bytes, StandardCharsets.UTF_8)))
                if (report != null) loaded.add(report)
            } catch (_: Exception) {
                file.delete()
            }
        }
        loaded.sortWith { a, b -> b.timestampMs.compareTo(a.timestampMs) }
        return loaded
    }

    @JvmStatic
    fun loadUnsubmittedReports(filesDir: File?): List<CrashReport> =
        loadReports(filesDir).filter { !it.submitted }

    @JvmStatic
    @Synchronized
    fun markSubmitted(
        filesDir: File?,
        reports: List<CrashReport>?,
        issueNumber: Int,
        issueUrl: String?,
    ) {
        if (filesDir == null || reports == null) return
        for (report in reports) {
            if (report.id.isEmpty()) continue
            report.submitted = true
            report.submittedIssueNumber = issueNumber
            report.submittedIssueUrl = issueUrl ?: ""
            if (report.kind != KIND_DIAGNOSTIC) {
                saveReport(filesDir, report)
            }
        }
    }

    @JvmStatic
    @Synchronized
    fun clearAll(filesDir: File?) {
        if (filesDir == null) return
        reportDir(filesDir).listFiles()?.forEach { it.delete() }
    }

    @JvmStatic
    @Synchronized
    fun pruneReports(filesDir: File?, nowMs: Long) {
        val files = reportDir(filesDir).listFiles()
        if (files.isNullOrEmpty()) return
        val kept = ArrayList<File>()
        for (file in files) {
            if (!file.isFile || !file.name.endsWith(".json")) {
                file.delete()
                continue
            }
            if (file.lastModified() > 0L && nowMs - file.lastModified() > MAX_AGE_MS) {
                file.delete()
                continue
            }
            kept.add(file)
        }
        if (kept.size <= MAX_REPORTS) return
        kept.sortWith { a, b -> b.lastModified().compareTo(a.lastModified()) }
        for (i in MAX_REPORTS until kept.size) {
            kept[i].delete()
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

    @JvmStatic
    fun buildIssueLabels(primary: CrashReport?): List<String> =
        KinoCrashReportFormatAndRedactSupport.buildIssueLabels(primary)

    private fun buildBaseReport(activity: MainActivity, kind: String): CrashReport {
        val now = System.currentTimeMillis()
        val report = CrashReport().apply {
            timestampMs = now
            this.kind = kind
            id = "crash_${now}_${String.format(Locale.US, "%04x", (now and 0xFFFF).toInt())}"
            deviceModel = trimOrEmpty(Build.MODEL)
            manufacturer = trimOrEmpty(Build.MANUFACTURER)
            board = trimOrEmpty(Build.BOARD)
            hardware = trimOrEmpty(Build.HARDWARE)
            androidRelease = trimOrEmpty(Build.VERSION.RELEASE)
            sdkInt = Build.VERSION.SDK_INT
            @Suppress("DEPRECATION")
            abi =
                if (Build.VERSION.SDK_INT >= 21 && !Build.SUPPORTED_ABIS.isNullOrEmpty()) {
                    trimOrEmpty(Build.SUPPORTED_ABIS[0])
                } else {
                    trimOrEmpty(Build.CPU_ABI)
                }
        }
        try {
            report.appVersion = UpdateManager.installedVersion(activity)
            report.appVersionCode = UpdateManager.installedCode(activity)
            report.edition = if (activity.isTvDevice()) "android-tv" else "android-mobile"
        } catch (_: Throwable) {
        }
        try {
            val am = activity.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) report.memoryClassMb = am.memoryClass
        } catch (_: Throwable) {
        }
        return report
    }

    private fun resolveScreenLabel(activity: MainActivity): String =
        try {
            val current = activity.current
            when {
                current == null -> "启动中"
                current.player -> if (activity.isLive()) "直播播放页" else "点播播放页"
                current.home -> "首页"
                activity.searchScreen != null -> "搜索页"
                else -> "详情/浏览页"
            }
        } catch (_: Throwable) {
            "未知页面"
        }

    private fun buildPlaybackSnapshot(activity: MainActivity): String =
        try {
            buildString {
                activity.prefs?.let { prefs ->
                    append("engine=").append(prefs.getInt(Prefs.PLAYER_ENGINE, 0))
                    append(", decoder=").append(prefs.getInt(Prefs.DECODER_MODE, 0))
                    append(", output=").append(prefs.getInt(Prefs.VIDEO_OUTPUT, 0))
                }
                activity.player?.let { player ->
                    append(", prepared=").append(activity.prepared)
                    append(", hdr=").append(player.isHdrVideo())
                    val res = sanitize(player.videoResolution())
                    if (res.isNotEmpty()) append(", res=").append(res)
                }
            }
        } catch (_: Throwable) {
            ""
        }

    @Throws(Exception::class)
    private fun encodeWithinBudget(report: CrashReport): ByteArray {
        var encoded = report.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        if (encoded.size <= MAX_REPORT_BYTES) return encoded
        if (report.recentLogs.length > 2048) {
            report.recentLogs = report.recentLogs.substring(report.recentLogs.length - 2048)
            encoded = report.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        }
        if (encoded.size > MAX_REPORT_BYTES && report.stackTrace.length > 4096) {
            report.stackTrace =
                "${report.stackTrace.substring(0, 4096)}\n... [truncated to 60KB budget]"
            encoded = report.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        }
        return encoded
    }

    private fun sanitizeFileName(raw: String?): String =
        KinoCrashReportFormatAndRedactSupport.sanitizeFileName(raw)

    private fun trimOrEmpty(text: String?): String = text?.trim() ?: ""

    @Throws(IOException::class)
    private fun readBoundedFile(file: File, limitBytes: Int): ByteArray {
        FileInputStream(file).use { input ->
            val sink = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                total += n
                if (total > limitBytes) throw IOException("Crash report exceeds size limit")
                sink.write(buf, 0, n)
            }
            return sink.toByteArray()
        }
    }

    private object Api30ExitReasonHelper {
        private var lastWrittenState: ByteArray? = null

        @Synchronized
        fun updateState(context: Context, state: ByteArray?, serial: Int) {
            if (serial != exitStateSeq.get() || Arrays.equals(lastWrittenState, state)) return
            try {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    am.setProcessStateSummary(state)
                    lastWrittenState = state
                }
            } catch (_: RuntimeException) {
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
                if (existing.any { abs(it.timestampMs - ts) <= 5000L }) continue

                val report = buildBaseReport(activity, kind)
                report.timestampMs = ts
                report.id = "exit_${ts}_${String.format(Locale.US, "%04x", reason and 0xFFFF)}"
                report.screen = "上次运行进程异常终止"
                val desc =
                    sanitize(info.description).let {
                        if (it.length > 140) "${it.substring(0, 140)}…" else it
                    }
                report.summary =
                    "${report.kindLabel()} (status=${info.status}${if (desc.isEmpty()) ")" else ", $desc)"}"
                report.stackTrace = buildString {
                    append("ProcessExitReason: ").append(reason)
                    append("\nStatus/Signal: ").append(info.status)
                    append("\nPSS(KB): ").append(info.pss).append(" / RSS(KB): ").append(info.rss)
                    if (desc.isNotEmpty()) append("\nDescription: ").append(desc)
                    val stateText = describeExitState(info.processStateSummary)
                    if (stateText.isNotEmpty()) append("\nLast playback state: ").append(stateText)
                }

                var anrFrames = ""
                if (reason == ApplicationExitInfo.REASON_ANR) {
                    try {
                        info.traceInputStream?.use { anrFrames = mainThreadFrames(it) }
                    } catch (_: Exception) {
                    }
                    report.stackTrace +=
                        if (anrFrames.isEmpty()) {
                            "\nMain thread: no Java frames available from Android"
                        } else {
                            "\nMain thread:$anrFrames"
                        }
                }
                report.fingerprint =
                    computeFingerprint(kind, "reason_${reason}_sig_${info.status}", anrFrames)
                saveReport(filesDir, report)
                existing.add(report)
            }
            if (newestTs > lastSeenTs) {
                prefs.edit().putLong(Prefs.CRASH_LAST_EXIT_TS, newestTs).apply()
            }
        }
    }
}
