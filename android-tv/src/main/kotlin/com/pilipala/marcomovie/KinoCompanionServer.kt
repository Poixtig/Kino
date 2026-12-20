// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.poixtig.kino.core.KinoLanServerRuntime
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Persistent fixed-port LAN companion server for Kino Android TV.
 * Starts with MainActivity on port 9978 (fallback 9979..9985) so a phone can scan once,
 * bookmark the page, and seamlessly sync search, remote D-Pad, focused input text,
 * VOD config URLs, live stream subscriptions, and crash logs across the entire TV session.
 */
private val CLEAN_SLOT_REGEX = Regex("[^a-z0-9_-]")

object KinoCompanionServer {

    private const val BASE_PORT = 9978
    private const val MAX_PORT = 9985
    private const val MAX_BODY_BYTES = 1024 * 1024
    private const val MAX_UPLOAD_BYTES = 32 * 1024 * 1024
    private val uploadingFiles = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPort: Int = 0
    @Volatile
    private var lastLoggedPort: Int = -1

    @Volatile
    private var pairToken: String = ""
    @Volatile
    private var pairTokenExpiresAtMs: Long = 0L
    private const val PAIR_TOKEN_TTL_SEC = 24L * 3600L

    @Volatile
    private var cachedCompanionHtml: ByteArray? = null

    private const val PAIR_COOKIE_NAME = "kino_pair"

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var activityRef: WeakReference<MainActivity>? = null
    @Volatile
    private var cachedAdminHost: WeakReference<MainActivity>? = null
    @Volatile
    private var cachedAdminDelegate: TvRemoteConfigServer.AdminDelegate? = null

    private fun obtainAdminDelegate(a: MainActivity): TvRemoteConfigServer.AdminDelegate {
        val existing = cachedAdminDelegate
        if (existing != null && cachedAdminHost?.get() === a) return existing
        synchronized(this) {
            val again = cachedAdminDelegate
            if (again != null && cachedAdminHost?.get() === a) return again
            val created = TvRemoteConfigDialog.createAdminDelegate(a)
            cachedAdminHost = WeakReference(a)
            cachedAdminDelegate = created
            return created
        }
    }

    @Volatile
    private var lanSession: KinoLanServerRuntime.Session? = null

    fun interface PromptHandler {
        fun onText(text: String, clear: Boolean)
    }

    private class ActivePrompt(
        val token: String,
        val title: String,
        val hint: String,
        val initialValue: String,
        val handler: PromptHandler,
    )

    @Volatile
    private var activePrompt: ActivePrompt? = null

    private class ActiveRoute(
        val token: String,
        val route: String,
        val title: String,
        val targetPort: Int,
        val directSubUrl: String = "",
    )

    @Volatile
    private var activeRoute: ActiveRoute? = null
    @Volatile
    private var activeTabToken: String = ""
    @Volatile
    private var activeTabName: String = ""

    private val routePortMap = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private class ExportPayload(
        val html: String,
        val text: String,
        val filename: String,
    )

    private val exportPayloads = java.util.concurrent.ConcurrentHashMap<String, ExportPayload>()
    @Volatile
    private var cachedExportTemplate: String? = null

    @JvmStatic
    fun listeningPort(): Int {
        val ss = serverSocket
        if (!running || ss == null || ss.isClosed) return 0
        val actual = ss.localPort
        return if (actual > 0) actual else boundPort
    }

    @JvmStatic
    fun registerExportPage(
        slot: String,
        pageHeading: String,
        subtitle: String,
        bodyText: String,
        downloadFilename: String,
        githubUrl: String?,
    ): String {
        val cleanSlot = slot.trim().lowercase(Locale.ROOT).replace(CLEAN_SLOT_REGEX, "")
            .ifEmpty { "log" }
        val activePort = listeningPort()
        if (activePort <= 0) return ""
        val ip = findLanIpv4().ifEmpty { TvLanConfigBridge.findSiteLocalIpv4() }
        if (ip.isNullOrBlank()) return ""
        val dlHref = "/export/$cleanSlot/download"
        val gh = githubUrl.orEmpty().trim()
        val html = buildExportHtml(pageHeading, subtitle, bodyText, dlHref, gh)
        exportPayloads[cleanSlot] = ExportPayload(html, bodyText, downloadFilename)
        activeRoute = ActiveRoute(
            token = UUID.randomUUID().toString(),
            route = "export-$cleanSlot",
            title = pageHeading.trim().ifEmpty { "导出日志" },
            targetPort = 0,
            directSubUrl = "/export/$cleanSlot",
        )
        val exportUrl = "http://$ip:$activePort/export/$cleanSlot"
        AppLog.i("KinoCompanion", "Registered export page -> $exportUrl")
        return exportUrl
    }

    @JvmStatic
    fun clearExportRoute(slot: String?) {
        val cleanSlot = slot?.trim()?.lowercase(Locale.ROOT)?.replace(CLEAN_SLOT_REGEX, "").orEmpty()
        val cur = activeRoute
        if (cur != null && (cleanSlot.isEmpty() || cur.route == "export-$cleanSlot")) {
            activeRoute = null
        }
    }

    private fun loadExportHtmlTemplate(): String {
        cachedExportTemplate?.let { return it }
        val act = activityRef?.get()
        if (act != null) {
            try {
                act.assets.open("companion/export.html").use { ins ->
                    val tpl = String(ins.readBytes(), StandardCharsets.UTF_8)
                    if (tpl.isNotEmpty()) {
                        cachedExportTemplate = tpl
                        return tpl
                    }
                }
            } catch (t: Throwable) {
                AppLog.w("KinoCompanion", "Failed to load assets/companion/export.html: ${t.message}")
            }
        }
        return "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><body><h3>{{TITLE}}</h3><p>{{SUBTITLE}}</p><a href='{{DOWNLOAD_HREF}}'>下载 .txt 文件</a><pre>{{BODY}}</pre></body></html>"
    }

    private fun buildExportHtml(
        heading: String,
        subtitle: String,
        bodyText: String,
        downloadHref: String,
        githubUrl: String,
    ): String {
        val escH = KinoLanServerRuntime.escapeHtml(heading)
        val escSub = KinoLanServerRuntime.escapeHtml(subtitle)
        val previewLimit = 200_000
        val previewText = if (bodyText.length > previewLimit) {
            bodyText.substring(bodyText.length - previewLimit) +
                "\n\n[网页预览已截取最新 200KB，点击上方「下载 .txt 文件」获取完整日志]"
        } else {
            bodyText
        }
        val escBody = KinoLanServerRuntime.escapeHtml(previewText)
        val escGh = KinoLanServerRuntime.escapeHtml(githubUrl)
        val ghBtn = if (githubUrl.isEmpty()) "" else
            "<a class=\"btn primary\" id=\"ghBtn\" href=\"$escGh\" target=\"_blank\" rel=\"noopener\">一键前往 GitHub 提交 Issue</a>"
        return loadExportHtmlTemplate()
            .replace("{{TITLE}}", escH)
            .replace("{{SUBTITLE}}", escSub)
            .replace("{{GH_BTN}}", ghBtn)
            .replace("{{DOWNLOAD_HREF}}", downloadHref)
            .replace("{{BODY}}", escBody)
    }

    @JvmStatic
    fun isRunning(): Boolean = listeningPort() > 0

    @JvmStatic
    fun registerActiveRoute(route: String?, title: String?, targetPort: Int): String {
        val cleanRoute = route?.trim()?.trim('/')?.ifEmpty { "panel" } ?: "panel"
        if (targetPort <= 0) return ""
        val token = UUID.randomUUID().toString()
        routePortMap[cleanRoute] = targetPort
        activeRoute = ActiveRoute(
            token = token,
            route = cleanRoute,
            title = title?.trim().orEmpty().ifEmpty { "电视同步操作" },
            targetPort = targetPort,
        )
        return token
    }

    @JvmStatic
    fun clearActiveRoute(token: String?) {
        if (token.isNullOrEmpty()) return
        val cur = activeRoute
        if (cur != null && cur.token == token) {
            activeRoute = null
        }
    }

    private fun generatePairToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(Character.forDigit(v ushr 4, 16))
            sb.append(Character.forDigit(v and 0x0F, 16))
        }
        return sb.toString()
    }

    @JvmStatic
    fun currentPairToken(): String = pairToken

    private fun constantTimeEquals(a: String?, b: String?): Boolean =
        KinoCompanionHttpSupport.constantTimeEquals(a, b)

    private fun appendQueryParam(url: String, key: String, value: String): String =
        KinoCompanionHttpSupport.appendQueryParam(url, key, value)

    private fun loadCompanionHtmlBytes(): ByteArray {
        cachedCompanionHtml?.let { return it }
        val act = activityRef?.get()
        if (act != null) {
            try {
                act.assets.open("companion.html").use { ins ->
                    val bytes = ins.readBytes()
                    if (bytes.isNotEmpty()) {
                        cachedCompanionHtml = bytes
                        return bytes
                    }
                }
            } catch (t: Throwable) {
                AppLog.w("KinoCompanion", "Failed to load assets/companion.html: ${t.message}")
            }
        }
        return "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><body style='background:#09090b;color:#f5f5f7;font-family:sans-serif;padding:24px'><h3>Kino TV 伴侣页资源未就绪</h3></body></html>"
            .toByteArray(StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun currentRouteUrl(route: String?): String {
        val base = currentUrl()
        if (base.isEmpty()) return ""
        val cleanRoute = route?.trim()?.trim('/').orEmpty()
        return if (cleanRoute.isEmpty()) base else appendQueryParam(base, "route", cleanRoute)
    }

    @JvmStatic
    fun registerActivePrompt(
        title: String?,
        hint: String?,
        initialValue: String?,
        handler: PromptHandler?,
    ): String {
        if (handler == null) return ""
        val token = UUID.randomUUID().toString()
        activePrompt = ActivePrompt(
            token = token,
            title = title?.trim().orEmpty().ifEmpty { "电视输入框" },
            hint = hint?.trim().orEmpty(),
            initialValue = initialValue.orEmpty(),
            handler = handler,
        )
        return token
    }

    @JvmStatic
    fun clearActivePrompt(token: String?) {
        if (token.isNullOrEmpty()) return
        val cur = activePrompt
        if (cur != null && cur.token == token) {
            activePrompt = null
        }
    }

    @JvmStatic
    @Synchronized
    fun start(activity: MainActivity) {
        if (activity.privateMode) {
            stop()
            return
        }
        activityRef = WeakReference(activity)
        val ss = serverSocket
        if (running && ss != null && !ss.isClosed) {
            if (pairToken.isEmpty() || System.currentTimeMillis() >= pairTokenExpiresAtMs) {
                pairToken = generatePairToken()
                pairTokenExpiresAtMs = System.currentTimeMillis() + PAIR_TOKEN_TTL_SEC * 1000L
            }
            return
        }
        pairToken = generatePairToken()
        pairTokenExpiresAtMs = System.currentTimeMillis() + PAIR_TOKEN_TTL_SEC * 1000L
        var bound: ServerSocket? = null
        val wildcardAddr = InetAddress.getByName("0.0.0.0")
        val localProxyPort = ProxyAddress.port
        for (port in BASE_PORT..MAX_PORT) {
            if (port == localProxyPort) continue
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(wildcardAddr, port), 16)
                bound = ss
                boundPort = ss.localPort
                break
            } catch (_: Throwable) {
            }
        }
        if (bound == null) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(wildcardAddr, 0), 16)
                bound = ss
                boundPort = ss.localPort
            } catch (_: Throwable) {
            }
        }
        if (bound == null || boundPort <= 0) {
            AppLog.w("KinoCompanion", "Unable to bind persistent companion 0.0.0.0:$BASE_PORT..$MAX_PORT")
            return
        }
        serverSocket = bound
        running = true
        val socketRef = bound
        val session = KinoLanServerRuntime.openSession("KinoCompanion", 8, 32)
        lanSession = session
        Thread({ acceptLoop(socketRef) }, "kino-companion-accept").apply {
            isDaemon = true
            start()
        }
        if (lastLoggedPort != boundPort) {
            lastLoggedPort = boundPort
            AppLog.i("KinoCompanion", "Persistent companion server listening on 0.0.0.0:$boundPort")
        }
    }

    @JvmStatic
    @Synchronized
    fun stop() {
        running = false
        pairToken = ""
        pairTokenExpiresAtMs = 0L
        activePrompt = null
        val ss = serverSocket
        serverSocket = null
        boundPort = 0
        val session = lanSession
        lanSession = null
        if (session != null) {
            try { session.close() } catch (_: Throwable) {}
        }
        if (ss != null) {
            try {
                ss.close()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun findLanIpv4(): String = KinoCompanionHttpSupport.findLanIpv4()

    @JvmStatic
    fun currentUrl(): String {
        val port = listeningPort()
        if (port <= 0) return ""
        val ip = findLanIpv4().ifEmpty { TvLanConfigBridge.findSiteLocalIpv4() }
        if (ip.isNullOrBlank()) return ""
        val tok = pairToken
        return if (tok.isNotEmpty()) "http://$ip:$port/?pair=$tok" else "http://$ip:$port/"
    }

    @JvmStatic
    fun showQrDialog(a: MainActivity) {
        showQrDialog(a, null)
    }

    @JvmStatic
    fun showQrDialog(a: MainActivity, initialTab: String?) {
        if (a.privateMode) {
            a.toast("隐私模式已开启，手机伴侣服务已暂停")
            return
        }
        start(a)
        val baseUrl = currentUrl()
        val cleanTab = initialTab?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleanTab.isNotEmpty()) {
            activeTabName = cleanTab
            activeTabToken = System.currentTimeMillis().toString()
        }
        val url = if (baseUrl.isNotEmpty() && cleanTab.isNotEmpty()) appendQueryParam(baseUrl, "tab", cleanTab) else baseUrl
        val dialog = Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = a.dp(24f)
            setPadding(pad, a.dp(20f), pad, a.dp(20f))
            background = GradientDrawable().apply {
                setColor(0xff141821.toInt())
                cornerRadius = a.dp(18f).toFloat()
                setStroke(a.dp(1f), 0x33ffffff)
            }
        }

        val title = TextView(a).apply {
            text = "Kino 手机全局伴侣"
            setTextColor(0xfff5f7fb.toInt())
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(title)

        val subtitle = TextView(a).apply {
            text = "扫码一次并收藏书签，以后在电视任何页面免重扫：搜索、遥控、推送影视/直播源、焦点输入框填字全通用"
            setTextColor(0xffa7b2c6.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, a.dp(8f), 0, a.dp(14f))
        }
        root.addView(subtitle)

        if (url.isNotEmpty()) {
            val qrSize = a.dp(210f)
            val qrBmp = generateQrBitmap(url, qrSize)
            if (qrBmp != null) {
                val img = ImageView(a).apply {
                    setImageBitmap(qrBmp)
                    val p = a.dp(10f)
                    setPadding(p, p, p, p)
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = a.dp(12f).toFloat()
                    }
                }
                val lp = LinearLayout.LayoutParams(qrSize, qrSize).apply {
                    bottomMargin = a.dp(12f)
                }
                root.addView(img, lp)
            }
            val urlView = TextView(a).apply {
                text = url.substringBefore("?") + "（已启用配对令牌，请扫码访问）"
                setTextColor(0xFFE8ECF2.toInt())
                textSize = 15f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                isSingleLine = false
                maxLines = 3
                setPadding(0, 0, 0, a.dp(14f))
            }
            root.addView(urlView)
        } else {
            val err = TextView(a).apply {
                text = "未检测到局域网 Wi-Fi / 有线 IP，请确认电视与手机在同一网络后重试。"
                setTextColor(0xfff87171.toInt())
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, a.dp(12f), 0, a.dp(16f))
            }
            root.addView(err)
        }

        val closeBtn = Button(a).apply {
            text = "关闭（服务保持后台运行）"
            setTextColor(0xff14161b.toInt())
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(0xfff5f7fb.toInt())
                cornerRadius = a.dp(10f).toFloat()
            }
            setPadding(a.dp(22f), a.dp(10f), a.dp(22f), a.dp(10f))
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(closeBtn)

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        closeBtn.requestFocus()
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val offset = y * w
                for (x in 0 until w) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: Throwable) {
                if (!running || ss.isClosed) break
                continue
            }
            val s = lanSession
            if (s != null && !s.isClosed()) {
                try {
                    s.execute(Runnable { handleClient(client) })
                } catch (_: Throwable) {
                    try { client.close() } catch (_: Throwable) {}
                }
            } else {
                try { client.close() } catch (_: Throwable) {}
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            try { socket.tcpNoDelay = true } catch (_: Throwable) {}
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            if (!ConfigTransferServer.isAllowedLanPeer(socket.inetAddress)) {
                writeJson(output, 403, JSONObject().put("ok", false).put("error", "lan_only"))
                return
            }
            val req = readHttpRequest(input) ?: return
            if (req.bodyTooLarge) {
                writeJson(output, 413, JSONObject().put("ok", false).put("error", "上传内容超过大小限制（单次最大 32 MB）"))
                return
            }
            if (req.method == "OPTIONS") {
                writeResponse(output, 403, "text/plain; charset=utf-8", ByteArray(0))
                return
            }
            if (!isAllowedHostAndOrigin(socket, req)) {
                writeJson(output, 403, JSONObject().put("ok", false).put("error", "forbidden_origin"))
                return
            }
            val authorized = isAuthorizedRequest(req)
            if (!authorized) {
                if (req.path.startsWith("/api/") || req.path.startsWith("/admin/api/")) {
                    writeJson(output, 401, JSONObject().put("ok", false).put("error", "pair_required"))
                } else {
                    val denied = "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#09090b;color:#f5f5f7;font-family:-apple-system,sans-serif;padding:32px;text-align:center'><h3>需要重新配对</h3><p style='color:#a1a1aa;font-size:14px'>请在电视端打开 Kino「全局手机伴侣」重新扫码访问。</p></body></html>"
                    writeResponse(output, 401, "text/html; charset=utf-8", denied.toByteArray(StandardCharsets.UTF_8))
                }
                return
            }
            val setPairCookie = if (constantTimeEquals(req.queryPair, pairToken)) pairCookieHeader() else ""
            when {
                req.method == "HEAD" && (req.path == "/" || req.path == "/index.html") ->
                    writeResponse(output, 200, "text/html; charset=utf-8", ByteArray(0), setPairCookie)
                req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                    writeResponse(output, 200, "text/html; charset=utf-8", loadCompanionHtmlBytes(), setPairCookie)
                req.method == "GET" && req.path == "/api/state" ->
                    writeJson(output, 200, buildStateJson())
                req.method == "GET" && req.path == "/api/crash" -> {
                    val rawMode = extractQueryParam(req.rawPath, "raw") == "1"
                    val includeDevice = extractQueryParam(req.rawPath, "device") != "0"
                    writeJson(output, 200, buildCrashJson(rawMode, includeDevice))
                }
                (req.method == "GET" || req.method == "HEAD") && req.path == "/api/crash/download" -> {
                    val rawMode = extractQueryParam(req.rawPath, "raw") == "1"
                    val includeDevice = extractQueryParam(req.rawPath, "device") != "0"
                    val txt = buildFullLogText(rawMode, includeDevice)
                    val dlName = if (rawMode) "Kino-log-raw.txt" else "Kino-log-sanitized.txt"
                    val bytes = txt.toByteArray(StandardCharsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Disposition: attachment; filename=\"$dlName\"\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "X-Content-Type-Options: nosniff\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                    if (req.method != "HEAD") {
                        output.write(bytes)
                    }
                    output.flush()
                }
                req.method == "GET" && req.path == "/api/logs" -> {
                    val rawMode = extractQueryParam(req.rawPath, "raw") == "1"
                    val includeDevice = extractQueryParam(req.rawPath, "device") != "0"
                    val dumped = AppLog.dump(includeDevice)
                    val logs = if (rawMode) dumped else CrashReportStore.sanitize(dumped)
                    writeJson(output, 200, JSONObject().put("ok", true).put("raw", rawMode).put("device", includeDevice).put("logs", logs))
                }
                (req.method == "GET" || req.method == "HEAD") && req.path.startsWith("/export/") -> {
                    val rest = req.path.removePrefix("/export/")
                    if (rest.endsWith("/download")) {
                        val slot = rest.removeSuffix("/download").trim('/')
                        val payload = exportPayloads[slot]
                        if (payload != null) {
                            if (req.method == "HEAD") {
                                writeResponse(output, 200, "text/plain; charset=utf-8", ByteArray(0))
                            } else {
                                KinoLanServerRuntime.writeResponse(
                                    output,
                                    200,
                                    "text/plain; charset=utf-8",
                                    payload.text,
                                    "Content-Disposition: attachment; filename=\"${payload.filename}\"\r\n",
                                )
                            }
                        } else {
                            writeResponse(output, 404, "text/plain; charset=utf-8", "日志已过期，请在电视上重新点击扫码导出".toByteArray(StandardCharsets.UTF_8))
                        }
                    } else {
                        val slot = rest.trim('/')
                        val payload = exportPayloads[slot]
                        if (payload != null) {
                            val bytes = if (req.method == "HEAD") ByteArray(0) else payload.html.toByteArray(StandardCharsets.UTF_8)
                            writeResponse(output, 200, "text/html; charset=utf-8", bytes)
                        } else {
                            writeResponse(output, 404, "text/plain; charset=utf-8", "日志已过期，请在电视上重新点击扫码导出".toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                }
                req.method == "POST" && req.path == "/api/search" ->
                    writeJson(output, 200, handleSearchPost(req.body))
                req.method == "POST" && req.path == "/api/text" ->
                    writeJson(output, 200, handleTextPost(req.body))
                req.method == "POST" && req.path == "/api/key" ->
                    writeJson(output, 200, handleKeyPost(req.body))
                req.method == "POST" && req.path == "/api/config" -> {
                    val a = activityRef?.get()
                    if (a != null && a.privateMode) {
                        writeJson(output, 403, JSONObject().put("ok", false).put("error", "private_mode_locked"))
                    } else {
                        writeJson(output, 200, handleConfigPost(req.body))
                    }
                }
                req.method == "POST" && req.path == "/api/live" ->
                    writeJson(output, 200, handleLivePost(req.body))
                req.method == "POST" && req.path == "/api/upload-files" -> {
                    val a = activityRef?.get()
                    when {
                        a == null || a.isFinishing || a.isDestroyed ->
                            writeResponse(output, 503, "text/plain; charset=utf-8", "电视端未就绪，请先打开 Kino".toByteArray(StandardCharsets.UTF_8))
                        a.privateMode ->
                            writeResponse(output, 403, "text/plain; charset=utf-8", "隐私模式已开启，已暂停局域网导入".toByteArray(StandardCharsets.UTF_8))
                        else -> {
                            val res = handleFilesUpload(a, req.contentType, req.bodyBytes)
                            writeResponse(output, res.first, "text/plain; charset=utf-8", res.second.toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                }
                req.method == "GET" && (req.path == "/admin" || req.path == "/admin/") -> {
                    val a = activityRef?.get()
                    if (a != null && a.privateMode) {
                        val locked = "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#0b0e14;color:#e5e7eb;font-family:-apple-system,sans-serif;padding:32px;text-align:center'><h3>隐私模式已开启</h3><p style='color:#9ca3af;font-size:14px'>为保护隐私，局域网全能控制台已暂停访问。请先在电视端退出隐私模式。</p></body></html>"
                        writeResponse(output, 403, "text/html; charset=utf-8", locked.toByteArray(StandardCharsets.UTF_8))
                    } else {
                        val html = TvRemoteConfigServer.buildConsoleHtml("/admin")
                        writeResponse(output, 200, "text/html; charset=utf-8", html.toByteArray(StandardCharsets.UTF_8), setPairCookie)
                    }
                }
                req.path.startsWith("/admin/api/") -> {
                    val a = activityRef?.get()
                    val statusAndJson = when {
                        a == null || a.isFinishing || a.isDestroyed ->
                            200 to "{\"ok\":false,\"error\":\"tv_offline\"}"
                        a.privateMode ->
                            403 to "{\"ok\":false,\"error\":\"private_mode_locked\"}"
                        else -> {
                            val subApi = req.path.removePrefix("/admin/api/")
                            200 to TvRemoteConfigServer.dispatchAdminApi(
                                obtainAdminDelegate(a),
                                req.method,
                                subApi,
                                req.body,
                            )
                        }
                    }
                    writeResponse(output, statusAndJson.first, "application/json; charset=utf-8", statusAndJson.second.toByteArray(StandardCharsets.UTF_8))
                }
                req.path.startsWith("/sub/") -> {
                    val rest = req.rawPath.removePrefix("/sub/")
                    val slash = rest.indexOf('/')
                    val routeName = if (slash >= 0) rest.substring(0, slash) else rest.substringBefore('?')
                    val subRaw = if (slash >= 0) rest.substring(slash) else "/"
                    val curRoute = activeRoute
                    val targetPort = when {
                        curRoute != null && curRoute.route == routeName -> curRoute.targetPort
                        else -> routePortMap[routeName] ?: 0
                    }
                    if (targetPort > 0) {
                        proxyToLocalServer(output, targetPort, req.method, subRaw, req.contentType, req.bodyBytes)
                    } else {
                        writeJson(output, 404, JSONObject().put("ok", false).put("error", "route_inactive"))
                    }
                }
                else -> {
                    val curRoute = activeRoute
                    if (curRoute != null && curRoute.targetPort > 0) {
                        proxyToLocalServer(output, curRoute.targetPort, req.method, req.rawPath, req.contentType, req.bodyBytes)
                    } else {
                        writeJson(output, 404, JSONObject().put("ok", false).put("error", "not_found"))
                    }
                }
            }
        } catch (t: Throwable) {
            AppLog.w("KinoCompanion", "handleClient error: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            try {
                runCatching { socket.shutdownOutput() }
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun buildStateJson(): JSONObject {
        val obj = JSONObject()
        val a = activityRef?.get()
        if (a == null || a.isFinishing) {
            return obj.put("ok", false).put("screen", "offline")
        }
        val screenName = when {
            a.player != null -> "播放器"
            a.searchScreen != null -> "全局搜索"
            else -> "浏览 / 首页"
        }
        val focusedInput = try {
            a.currentFocus is EditText
        } catch (_: Throwable) {
            false
        }
        val vodOrigin = try {
            a.configOrigin ?: ""
        } catch (_: Throwable) {
            ""
        }
        val liveUrl = try {
            a.prefs?.getString(Prefs.LIVE_URL, "") ?: ""
        } catch (_: Throwable) {
            ""
        }
        val playingTitle = try {
            a.playbackControls?.video?.title ?: ""
        } catch (_: Throwable) {
            ""
        }
        obj.put("ok", true)
        obj.put("version", UpdateManager.installedVersion(a))
        obj.put("screen", screenName)
        obj.put("focusedInput", focusedInput)
        obj.put("playingTitle", playingTitle)
        obj.put("vodConfigured", vodOrigin.isNotBlank())
        obj.put("liveConfigured", liveUrl.isNotBlank())
        obj.put("port", listeningPort())
        val prompt = activePrompt
        if (prompt != null) {
            val pObj = JSONObject()
            pObj.put("token", prompt.token)
            pObj.put("title", prompt.title)
            pObj.put("hint", prompt.hint)
            pObj.put("value", prompt.initialValue)
            obj.put("activePrompt", pObj)
        }
        val tTok = activeTabToken
        val tName = activeTabName
        if (tTok.isNotEmpty() && tName.isNotEmpty()) {
            obj.put("activeTab", JSONObject().put("token", tTok).put("tab", tName))
        }
        val route = activeRoute
        if (route != null && (route.targetPort > 0 || route.directSubUrl.isNotEmpty())) {
            val rObj = JSONObject()
            rObj.put("token", route.token)
            rObj.put("route", route.route)
            rObj.put("title", route.title)
            rObj.put("subUrl", route.directSubUrl.ifEmpty { "/sub/${route.route}/" })
            obj.put("activeRoute", rObj)
        }
        return obj
    }

    private fun buildFullLogText(raw: Boolean = false, includeDeviceInfo: Boolean = true): String {
        val a = activityRef?.get()
        val sb = StringBuilder()
        try {
            val rawDump = AppLog.dump(includeDeviceInfo)
            val runtime = if (raw) rawDump else CrashReportStore.sanitize(rawDump)
            sb.append(if (raw) "【运行日志（无损完整版，含原始资源地址）】\n" else "【运行日志（已脱敏）】\n")
            sb.append(if (runtime.isNullOrEmpty()) "当前运行正常，暂无异常或告警记录。" else runtime)
        } catch (t: Throwable) {
            sb.append("读取运行日志失败：").append(t.message)
        }
        if (a != null) {
            try {
                var reports = CrashReportStore.loadUnsubmittedReports(a.filesDir)
                if (reports == null || reports.isEmpty()) {
                    reports = CrashReportStore.loadReports(a.filesDir)
                }
                if (reports != null && reports.isNotEmpty()) {
                    sb.append(if (raw) "\n\n【崩溃日志】\n" else "\n\n【崩溃日志（已脱敏）】\n")
                    sb.append(CrashReportStore.formatIssueMarkdown(reports))
                }
            } catch (_: Throwable) {
            }
        }
        return sb.toString()
    }

    private fun buildCrashJson(raw: Boolean = false, includeDeviceInfo: Boolean = true): JSONObject {
        return JSONObject()
            .put("ok", true)
            .put("raw", raw)
            .put("device", includeDeviceInfo)
            .put("report", buildFullLogText(raw, includeDeviceInfo))
    }

    private fun handleSearchPost(body: String): JSONObject {
        val a = activityRef?.get() ?: return JSONObject().put("ok", false).put("error", "tv_offline")
        val kw = try {
            SearchInputServer.sanitizeKeyword(JSONObject(body).optString("query", ""))
        } catch (_: Throwable) {
            ""
        }
        if (kw.isEmpty()) return JSONObject().put("ok", false).put("error", "empty_query")
        a.runOnUiThread {
            if (!a.isFinishing) {
                a.openSearch(kw)
                Toast.makeText(a, "手机推送搜索：$kw", Toast.LENGTH_SHORT).show()
            }
        }
        return JSONObject().put("ok", true).put("message", "已推送到电视搜索：$kw")
    }

    private fun handleTextPost(body: String): JSONObject {
        val a = activityRef?.get() ?: return JSONObject().put("ok", false).put("error", "tv_offline")
        val req = try {
            JSONObject(body)
        } catch (_: Throwable) {
            JSONObject()
        }
        val clear = req.optBoolean("clear", false)
        val text = if (clear) "" else req.optString("text", "").trim()
        if (!clear && text.isEmpty()) return JSONObject().put("ok", false).put("error", "empty_text")
        val prompt = activePrompt
        if (prompt != null) {
            a.runOnUiThread {
                if (!a.isFinishing) {
                    prompt.handler.onText(text, clear)
                }
            }
            return JSONObject().put("ok", true).put("message", if (clear) "已清空电视输入框" else "已同步填入：${prompt.title}")
        }
        if (clear) return JSONObject().put("ok", false).put("error", "no_active_prompt")
        a.runOnUiThread {
            if (a.isFinishing) return@runOnUiThread
            val focused = a.currentFocus
            if (focused is EditText) {
                focused.setText(text)
                focused.setSelection(text.length)
                Toast.makeText(a, "已同步填入电视输入框", Toast.LENGTH_SHORT).show()
            } else {
                a.openSearch(text)
                Toast.makeText(a, "当前无焦点输入框，已转为搜索：$text", Toast.LENGTH_SHORT).show()
            }
        }
        return JSONObject().put("ok", true).put("message", "已同步发送至电视")
    }

    private fun handleKeyPost(body: String): JSONObject {
        val a = activityRef?.get() ?: return JSONObject().put("ok", false).put("error", "tv_offline")
        val action = try {
            JSONObject(body).optString("key", "").lowercase(Locale.ROOT)
        } catch (_: Throwable) {
            ""
        }
        val keyCode = when (action) {
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "ok", "center" -> KeyEvent.KEYCODE_DPAD_CENTER
            "back" -> KeyEvent.KEYCODE_BACK
            "menu" -> KeyEvent.KEYCODE_MENU
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> 0
        }
        if (keyCode == 0) return JSONObject().put("ok", false).put("error", "unknown_key")
        a.runOnUiThread {
            if (!a.isFinishing) {
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            }
        }
        return JSONObject().put("ok", true)
    }

    private fun handleConfigPost(body: String): JSONObject {
        val a = activityRef?.get() ?: return JSONObject().put("ok", false).put("error", "tv_offline")
        val url = try {
            JSONObject(body).optString("url", "").trim()
        } catch (_: Throwable) {
            ""
        }
        if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return JSONObject().put("ok", false).put("error", "请输入有效的 http/https 影视配置源地址")
        }
        a.runOnUiThread {
            if (a.isFinishing) return@runOnUiThread
            Toast.makeText(a, "正在加载手机推送的影视源…", Toast.LENGTH_SHORT).show()
            a.load(
                "连接手机推送的影视配置源…",
                {
                    val raw = SourceController.fetchImport(a, url)
                    Cms.parseConfig(raw, SourceController.importOrigin(url))
                },
                { cfg ->
                    a.saveConfig(cfg, SourceController.importOrigin(url))
                    Toast.makeText(a, "影视源已更新并生效", Toast.LENGTH_SHORT).show()
                },
            )
        }
        return JSONObject().put("ok", true).put("message", "已推送影视源到电视，正在加载生效")
    }

    private fun handleLivePost(body: String): JSONObject {
        val a = activityRef?.get() ?: return JSONObject().put("ok", false).put("error", "tv_offline")
        val raw = try {
            JSONObject(body).optString("url", "").trim()
        } catch (_: Throwable) {
            ""
        }
        if (raw.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "请输入直播订阅链接或频道内容")
        }
        a.runOnUiThread {
            if (!a.isFinishing) {
                Toast.makeText(a, "正在导入手机推送的直播源…", Toast.LENGTH_SHORT).show()
                SourceController.importLiveTextOrUrl(a, raw)
            }
        }
        return JSONObject().put("ok", true).put("message", "已推送直播源到电视，正在解析导入")
    }

    private fun handleFilesUpload(
        a: MainActivity,
        contentType: String,
        bodyBytes: ByteArray,
    ): Pair<Int, String> {
        if (!contentType.startsWith("application/octet-stream", ignoreCase = true)) {
            return 415 to "请使用手机传源页面选择文件上传"
        }
        if (bodyBytes.isEmpty()) {
            return 400 to "请选择要导入的文件"
        }
        if (!uploadingFiles.compareAndSet(false, true)) {
            return 409 to "电视正在导入文件，请稍候重试"
        }
        return try {
            val importerLatch = java.util.concurrent.CountDownLatch(1)
            val importerRef = java.util.concurrent.atomic.AtomicReference<TvLocalSourceImporter?>()
            a.runOnUiThread {
                try {
                    if (!a.isFinishing && !a.isDestroyed && !a.privateMode) {
                        importerRef.set(TvLocalSourceImporter(a))
                    }
                } catch (_: Throwable) {
                } finally {
                    importerLatch.countDown()
                }
            }
            if (!importerLatch.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                return 500 to "电视端响应超时，请重试"
            }
            val files = importerRef.get() ?: return 409 to "电视端当前不可导入"
            val result = ConfigTransferServer.importFramedDocuments(
                bodyBytes,
                object : ConfigTransferServer.DocumentImporter {
                    override fun add(name: String, bytes: ByteArray) {
                        files.add(name, bytes, "", false)
                    }

                    override fun finish() {
                        files.refresh()
                        a.runOnUiThread {
                            if (!a.isFinishing && !a.isDestroyed) {
                                Toast.makeText(a, "手机本地源文件已导入并刷新", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
            )
            (if (result.imported == 0) 400 else 200) to result.message
        } catch (t: Throwable) {
            AppLog.w("KinoCompanion", "handleFilesUpload failed: ${t.message}")
            500 to "导入失败：${t.message ?: "请检查文件格式后重试"}"
        } finally {
            uploadingFiles.set(false)
        }
    }

    private fun extractQueryParam(rawPath: String, key: String): String =
        KinoCompanionHttpSupport.extractQueryParam(rawPath, key)

    private fun isAllowedHostAndOrigin(socket: Socket, req: KinoCompanionHttpSupport.HttpRequest): Boolean =
        KinoCompanionHttpSupport.isAllowedHostAndOrigin(socket, boundPort, req)

    private fun isAuthorizedRequest(req: KinoCompanionHttpSupport.HttpRequest): Boolean {
        val expected = pairToken
        if (expected.isEmpty() || System.currentTimeMillis() >= pairTokenExpiresAtMs) return false
        if (constantTimeEquals(req.queryPair, expected)) return true
        if (constantTimeEquals(KinoCompanionHttpSupport.extractCookie(req.cookieHeader, PAIR_COOKIE_NAME), expected)) return true
        if (constantTimeEquals(KinoCompanionHttpSupport.extractBearerToken(req.authHeader), expected)) return true
        return false
    }

    private fun pairCookieHeader(): String =
        "Set-Cookie: $PAIR_COOKIE_NAME=$pairToken; HttpOnly; SameSite=Strict; Max-Age=$PAIR_TOKEN_TTL_SEC; Path=/\r\n"

    private fun readHttpRequest(input: InputStream): KinoCompanionHttpSupport.HttpRequest? =
        KinoCompanionHttpSupport.readHttpRequest(input, MAX_BODY_BYTES, MAX_UPLOAD_BYTES)

    private fun proxyToLocalServer(
        output: OutputStream,
        targetPort: Int,
        method: String,
        targetPath: String,
        contentType: String,
        bodyBytes: ByteArray,
    ) = KinoCompanionHttpSupport.proxyToLocalServer(output, targetPort, method, targetPath, contentType, bodyBytes)

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject) =
        KinoCompanionHttpSupport.writeJson(output, status, json)

    private fun writeResponse(
        output: OutputStream,
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: String = "",
    ) = KinoCompanionHttpSupport.writeResponse(output, status, contentType, body, extraHeaders)
}
