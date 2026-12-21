// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Short-lived, token-scoped LAN HTTP server used as the QR fallback when automatic GitHub Issue
 * submission fails. Serves a mobile-friendly HTML page where the user can open a pre-filled GitHub
 * Issue with one tap, copy the full sanitized log, or download it as a `.txt` file.
 */
internal class CrashReportShareServer @Throws(IOException::class) constructor(
    pageHeading: String?,
    title: String?,
    bodyText: String?,
    downloadFilename: String?,
    githubNewIssueUrl: String?,
    ttlMs: Long,
    bind: InetSocketAddress,
) : Closeable {
    @JvmField val socket: ServerSocket
    @JvmField val path: String
    @JvmField val expires: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMs)
    @JvmField val title: String = title ?: ""
    @JvmField val pageHeading: String =
        if (pageHeading.isNullOrEmpty()) "Kino 日志导出（已脱敏）" else pageHeading
    @JvmField val markdownReport: String = bodyText ?: ""
    @JvmField val downloadFilename: String = sanitizeFilename(downloadFilename)
    @JvmField val githubNewIssueUrl: String = githubNewIssueUrl ?: ""
    @JvmField @Volatile var closed: Boolean = false

    @JvmField val requests: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("movie-crash-share", 2, 0)

    @Throws(IOException::class)
    constructor(reports: List<CrashReportStore.CrashReport>) : this(
        reports,
        TimeUnit.MINUTES.toMillis(5),
        InetSocketAddress("0.0.0.0", 0),
    )

    @Throws(IOException::class)
    constructor(
        pageHeading: String?,
        title: String?,
        bodyText: String?,
        downloadFilename: String?,
        githubNewIssueUrl: String?,
    ) : this(
        pageHeading,
        title,
        bodyText,
        downloadFilename,
        githubNewIssueUrl,
        TimeUnit.MINUTES.toMillis(5),
        InetSocketAddress("0.0.0.0", 0),
    )

    @Throws(IOException::class)
    constructor(
        reports: List<CrashReportStore.CrashReport>,
        ttlMs: Long,
        bind: InetSocketAddress,
    ) : this(
        "Kino 崩溃日志（已脱敏）",
        CrashReportStore.formatIssueTitle(reports),
        CrashReportStore.formatIssueMarkdown(reports),
        "Kino-crash-report.txt",
        CrashReportStore.buildGithubNewIssueUrl(reports),
        ttlMs,
        bind,
    )

    init {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        path = "/crash/${toHex(bytes)}"
        socket = ServerSocket()
        try {
            socket.bind(bind)
        } catch (e: IOException) {
            close()
            throw e
        }
        val accept =
            Thread(
                {
                    while (!closed) {
                        try {
                            val client = socket.accept()
                            try {
                                requests.execute { serve(client) }
                            } catch (_: RejectedExecutionException) {
                                try {
                                    client.close()
                                } catch (_: IOException) {
                                }
                            }
                        } catch (_: IOException) {
                            if (!closed) close()
                        }
                    }
                },
                "movie-crash-share-accept",
            )
        accept.isDaemon = true
        accept.start()
    }

    fun port(): Int = socket.localPort

    fun address(host: String): String = "http://$host:${socket.localPort}$path"

    fun expired(): Boolean = closed || System.nanoTime() >= expires

    fun serve(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 15000
                val input = s.getInputStream()
                val out = s.getOutputStream()
                val peer = s.inetAddress
                if (!ConfigTransferServer.isAllowedLanPeer(peer)) {
                    reply(out, 403, "text/plain; charset=utf-8", "仅允许局域网设备访问", null)
                    return
                }
                val requestLine = readLine(input, 4096)
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0]
                var reqPath = parts[1]
                val qIdx = reqPath.indexOf('?')
                if (qIdx >= 0) reqPath = reqPath.substring(0, qIdx)

                val headers = HashMap<String, String>()
                var headerBytes = 0
                while (true) {
                    val row = readLine(input, 4096)
                    headerBytes += row.length
                    if (headerBytes > 16384) throw IOException("Header too large")
                    if (row.isEmpty()) break
                    val colon = row.indexOf(':')
                    if (colon > 0) {
                        headers[row.substring(0, colon).trim().lowercase(Locale.US)] =
                            row.substring(colon + 1).trim()
                    }
                }
                if (expired()) {
                    reply(
                        out,
                        410,
                        "text/plain; charset=utf-8",
                        "二维码已过期，请在电视上重新打开崩溃日志反馈",
                        null,
                    )
                    return
                }
                if (method != "GET") {
                    reply(out, 405, "text/plain; charset=utf-8", "Method Not Allowed", null)
                    return
                }
                val isLoopbackProxy =
                    peer != null &&
                        peer.isLoopbackAddress &&
                        ConfigTransferServer.isValidInternalProxySecret(
                            headers["x-kino-proxy-secret"],
                        )
                val reqHost = headers["host"]
                val localPort = socket.localPort
                val expectedHost = "${s.localAddress.hostAddress}:$localPort"
                if (reqHost == null ||
                    (!reqHost.equals(expectedHost, ignoreCase = true) &&
                        !reqHost.equals("127.0.0.1:$localPort", ignoreCase = true) &&
                        !reqHost.equals("localhost:$localPort", ignoreCase = true))
                ) {
                    reply(out, 403, "text/plain; charset=utf-8", "Host 校验失败", null)
                    return
                }
                if (reqPath == path ||
                    (isLoopbackProxy && (reqPath == "/" || reqPath == "/crash"))
                ) {
                    reply(out, 200, "text/html; charset=utf-8", renderHtmlPage(), null)
                    return
                }
                if (reqPath == "$path/download" || (isLoopbackProxy && reqPath == "/download")) {
                    reply(
                        out,
                        200,
                        "text/plain; charset=utf-8",
                        markdownReport,
                        "attachment; filename=\"$downloadFilename\"",
                    )
                    return
                }
                reply(out, 404, "text/plain; charset=utf-8", "Not Found", null)
            }
        } catch (_: Exception) {
        }
    }

    private fun renderHtmlPage(): String {
        val escapedTitle = escapeHtml(title)
        val escapedBody = escapeHtml(markdownReport)
        val escapedIssueUrl = escapeHtml(githubNewIssueUrl)
        val downloadHref = escapeHtml("$path/download")
        val issueBtn =
            if (githubNewIssueUrl.isEmpty()) {
                ""
            } else {
                "<a class=\"btn primary\" id=\"ghBtn\" href=\"$escapedIssueUrl\" target=\"_blank\" rel=\"noopener\">一键前往 GitHub 提交 Issue</a>"
            }
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<title>Kino 崩溃日志提交</title>" +
            "<style>" +
            "body{margin:0;padding:18px;font-family:-apple-system,BlinkMacSystemFont,sans-serif;" +
            "background:#0c1118;color:#f1f5f9;line-height:1.55}" +
            ".card{max-width:720px;margin:0 auto;background:#141b26;border:1px solid #263244;" +
            "border-radius:16px;padding:18px}" +
            "h1{margin:0 0 6px;font-size:18px}p.sub{margin:0 0 14px;color:#94a3b8;font-size:13px}" +
            ".btns{display:flex;flex-wrap:wrap;gap:10px;margin-bottom:14px}" +
            "a.btn,button.btn{flex:1 1 160px;text-align:center;text-decoration:none;border:none;" +
            "border-radius:10px;padding:12px 14px;font-size:14px;font-weight:600;cursor:pointer}" +
            ".primary{background:#16a34a;color:#fff}.secondary{background:#2563eb;color:#fff}" +
            ".ghost{background:#1e293b;color:#e2e8f0;border:1px solid #334155}" +
            "#status{font-size:13px;color:#4ade80;min-height:20px;margin-bottom:8px}" +
            "pre{background:#090d14;border:1px solid #1e293b;border-radius:10px;padding:12px;" +
            "overflow:auto;max-height:55vh;font-size:12px;white-space:pre-wrap;word-break:break-all;color:#cbd5e1}" +
            "</style></head><body><div class=\"card\">" +
            "<h1>${escapeHtml(pageHeading)}</h1>" +
            "<p class=\"sub\">$escapedTitle · 不含片源地址与账号凭证</p>" +
            "<div class=\"btns\">$issueBtn" +
            "<button class=\"btn secondary\" id=\"copyBtn\" type=\"button\">复制完整日志</button>" +
            "<a class=\"btn ghost\" href=\"$downloadHref\">下载 .txt 文件</a>" +
            "</div><div id=\"status\"></div>" +
            "<pre id=\"logText\">$escapedBody</pre></div><script>" +
            "function copyLog(msg){var t=document.getElementById('logText').innerText;" +
            "var st=document.getElementById('status');" +
            "if(navigator.clipboard&&navigator.clipboard.writeText){" +
            "navigator.clipboard.writeText(t).then(function(){st.textContent=msg;}," +
            "function(){fallbackCopy(t,msg);});}else{fallbackCopy(t,msg);}}" +
            "function fallbackCopy(t,msg){var ta=document.createElement('textarea');" +
            "ta.value=t;ta.style.position='fixed';ta.style.opacity='0';document.body.appendChild(ta);" +
            "ta.select();try{document.execCommand('copy');document.getElementById('status').textContent=msg;}" +
            "catch(e){document.getElementById('status').textContent='请长按下方日志手动复制';}" +
            "document.body.removeChild(ta);}" +
            "document.getElementById('copyBtn').onclick=function(){copyLog('已复制完整脱敏日志，可直接粘贴发送');};" +
            "var gh=document.getElementById('ghBtn');if(gh){gh.onclick=function(){copyLog('已复制完整日志并打开 GitHub Issue 页面');};}" +
            "</script></body></html>"
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, requests)
    }

    companion object {
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        private fun toHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xff
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0f]
            }
            return String(out)
        }

        private fun sanitizeFilename(raw: String?): String {
            if (raw.isNullOrEmpty()) return "Kino-log-export.txt"
            val cleaned =
                raw.replace("\r", "").replace("\n", "").replace("\"", "").trim()
            return if (cleaned.isEmpty()) "Kino-log-export.txt" else cleaned
        }

        private fun escapeHtml(s: String): String = KinoLanServerRuntime.escapeHtml(s)

        @Throws(IOException::class)
        private fun reply(
            out: OutputStream,
            code: Int,
            contentType: String,
            body: String,
            contentDisposition: String?,
        ) {
            val extra =
                if (!contentDisposition.isNullOrEmpty()) {
                    "Content-Disposition: $contentDisposition\r\n"
                } else {
                    null
                }
            KinoLanServerRuntime.writeResponse(out, code, contentType, body, extra)
        }

        @Throws(IOException::class)
        private fun readLine(input: InputStream, maxLen: Int): String =
            KinoLanServerRuntime.readLine(input, maxLen)
    }
}
