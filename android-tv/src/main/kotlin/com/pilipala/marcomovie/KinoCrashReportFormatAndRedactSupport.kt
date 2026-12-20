// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.PrintWriter
import java.io.StringWriter
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

internal object KinoCrashReportFormatAndRedactSupport {
    private val UNSAFE_FILENAME_REGEX = Regex("[^A-Za-z0-9_.-]")
    private val URL_REGEX = Regex("(?i)(https?|rtsp|rtmp|magnet|davs?|ftp)://[^\\s\"'<>()\\]]+")
    private val SECRET_KV_REGEX = Regex(
        "(?i)\\b(cookie|set-cookie|authorization|token|access_token|refresh_token|" +
            "password|passwd|pwd|secret|puus|bduss|stoken|api_key|apikey)" +
            "\\s*[:=]\\s*[^\\s,;\"'&\\r\\n]+",
    )
    private val BEARER_REGEX = Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}")
    private val GH_TOKEN_REGEX = Regex("(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})")
    private val LAN_IP_REGEX = Regex(
        "\\b(?:10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|" +
            "192\\.168\\.\\d{1,3}\\.\\d{1,3}|" +
            "172\\.(?:1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3})\\b",
    )
    private val FILE_PATH_REGEX = Regex(
        "(?i)(?:file://)?(?:/storage/emulated/[^\\s\"'<>]+|/sdcard/[^\\s\"'<>]+)",
    )

    @JvmStatic
    fun sanitize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var s = URL_REGEX.replace(raw, "[URL_REDACTED]")
        s = GH_TOKEN_REGEX.replace(s, "[TOKEN_REDACTED]")
        s = BEARER_REGEX.replace(s, "Bearer [REDACTED]")
        s = SECRET_KV_REGEX.replace(s, "\$1=[REDACTED]")
        s = LAN_IP_REGEX.replace(s, "[LAN_IP]")
        s = FILE_PATH_REGEX.replace(s, "[PATH_REDACTED]")
        return s
    }

    @JvmStatic
    fun computeFingerprint(kind: String?, exceptionType: String?, stackTrace: String?): String {
        var topFrame = ""
        if (!stackTrace.isNullOrEmpty()) {
            val lines = stackTrace.split('\n')
            for (line in lines) {
                val t = line.trim()
                if (t.startsWith("at com.pilipala.marcomovie.")) {
                    topFrame = t
                    break
                }
            }
            if (topFrame.isEmpty()) {
                for (line in lines) {
                    val t = line.trim()
                    if (t.startsWith("at ")) {
                        topFrame = t
                        break
                    }
                }
            }
        }
        val seed = "${kind ?: ""}|${exceptionType ?: ""}|$topFrame"
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(seed.toByteArray(StandardCharsets.UTF_8))
            val hex = StringBuilder(12)
            val n = minOf(6, digest.size)
            for (i in 0 until n) {
                hex.append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xff))
            }
            hex.toString()
        } catch (_: Exception) {
            String.format(Locale.US, "%08x", seed.hashCode())
        }
    }

    @JvmStatic
    fun formatStackTrace(error: Throwable?, maxStackChars: Int): String {
        if (error == null) return ""
        val sw = StringWriter(2048)
        val pw = PrintWriter(sw)
        error.printStackTrace(pw)
        pw.flush()
        val sanitized = sanitize(sw.toString())
        return if (sanitized.length > maxStackChars) {
            sanitized.substring(0, maxStackChars) + "\n... [truncated]"
        } else {
            sanitized
        }
    }

    @JvmStatic
    fun formatIssueTitle(reports: List<CrashReportStore.CrashReport>?): String {
        if (reports.isNullOrEmpty()) return "[Crash] Kino 异常反馈"
        val first = reports[0]
        val ed = if (first.edition == "android-mobile") "Mobile" else "TV"
        val ver = if (first.appVersion.isEmpty()) "unknown" else first.appVersion
        var sum = if (first.summary.isNullOrEmpty()) first.kindLabel() else first.summary
        if (sum.length > 72) sum = sum.substring(0, 72) + "…"
        val suffix = if (reports.size > 1) " (+${reports.size - 1}条)" else ""
        return "[Crash][$ed $ver] $sum$suffix"
    }

    @JvmStatic
    fun formatIssueMarkdown(reports: List<CrashReportStore.CrashReport>?): String {
        if (reports.isNullOrEmpty()) return ""
        val primary = reports[0]
        val sb = StringBuilder(4096)
        sb.append("<!-- crash-fingerprint: ").append(primary.fingerprint).append(" -->\n")
        sb.append("### 设备与版本信息\n")
        sb.append("| 字段 | 值 |\n| --- | --- |\n")
        sb.append("| 应用版本 | `")
            .append(primary.appVersion)
            .append("` (code ")
            .append(primary.appVersionCode)
            .append(", ")
            .append(primary.edition)
            .append(") |\n")
        sb.append("| 设备型号 | `")
            .append(primary.manufacturer)
            .append(' ')
            .append(primary.deviceModel)
            .append("` (board=`")
            .append(primary.board)
            .append("`, hw=`")
            .append(primary.hardware)
            .append("`, abi=`")
            .append(primary.abi)
            .append("`) |\n")
        sb.append("| 系统版本 | Android ")
            .append(primary.androidRelease)
            .append(" (API ")
            .append(primary.sdkInt)
            .append(") · 堆内存上限 ")
            .append(primary.memoryClassMb)
            .append(" MB |\n")
        if (primary.playbackSnapshot.isNotEmpty()) {
            sb.append("| 播放状态 | `").append(sanitize(primary.playbackSnapshot)).append("` |\n")
        }
        sb.append("| 崩溃指纹 | `").append(primary.fingerprint).append("` |\n\n")

        for (i in reports.indices) {
            val r = reports[i]
            sb.append("### 记录 #")
                .append(i + 1)
                .append(" · ")
                .append(r.displayTime())
                .append(" · ")
                .append(r.kindLabel())
                .append("\n")
            sb.append("- **页面**：").append(r.screen).append('\n')
            sb.append("- **摘要**：").append(sanitize(r.summary)).append("\n\n")
            if (r.stackTrace.isNotEmpty()) {
                sb.append("<details>\n<summary>异常堆栈 / 进程退出信息（已脱敏）</summary>\n\n```text\n")
                    .append(sanitize(r.stackTrace))
                    .append("\n```\n</details>\n\n")
            }
            if (r.recentLogs.isNotEmpty()) {
                sb.append("<details>\n<summary>最近运行日志（已脱敏）</summary>\n\n```text\n")
                    .append(sanitize(r.recentLogs))
                    .append("\n```\n</details>\n\n")
            }
        }
        sb.append("_由 Kino 客户端脱敏生成（不含片源链接、网盘凭证与个人隐私数据）。_\n")
        return sb.toString()
    }

    @JvmStatic
    fun buildGithubNewIssueUrl(
        reports: List<CrashReportStore.CrashReport>?,
        baseUrl: String,
        maxBodyChars: Int,
    ): String {
        val title = formatIssueTitle(reports)
        var body = formatIssueMarkdown(reports)
        if (body.length > maxBodyChars) {
            body = body.substring(0, maxBodyChars) +
                "\n\n...(完整日志已截断，请点击页面「一键复制完整日志」粘贴补充)"
        }
        return try {
            baseUrl +
                "?labels=" + URLEncoder.encode("bug,crash-report", "UTF-8") +
                "&title=" + URLEncoder.encode(title, "UTF-8") +
                "&body=" + URLEncoder.encode(body, "UTF-8")
        } catch (_: Exception) {
            baseUrl
        }
    }

    @JvmStatic
    fun sanitizeFileName(raw: String?): String {
        if (raw.isNullOrEmpty()) return "crash_${System.currentTimeMillis()}"
        return UNSAFE_FILENAME_REGEX.replace(raw, "_")
    }

    @JvmStatic
    fun buildIssueLabels(primary: CrashReportStore.CrashReport?): List<String> {
        val edition = if (primary != null && primary.edition == "android-mobile") {
            "android-mobile"
        } else {
            "android-tv"
        }
        return listOf("bug", "crash-report", edition)
    }
}
