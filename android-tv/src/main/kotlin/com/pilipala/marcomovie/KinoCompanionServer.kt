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
import java.util.UUID

/**
 * Persistent fixed-port LAN companion server for Kino Android TV.
 * Starts with MainActivity on port 9978 (fallback 9979..9985) so a phone can scan once,
 * bookmark the page, and seamlessly sync search, remote D-Pad, focused input text,
 * VOD config URLs, live stream subscriptions, and crash logs across the entire TV session.
 */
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
        val cleanSlot = slot.trim().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9_-]"), "")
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
        val cleanSlot = slot?.trim()?.lowercase(Locale.ROOT)?.replace(Regex("[^a-z0-9_-]"), "").orEmpty()
        val cur = activeRoute
        if (cur != null && (cleanSlot.isEmpty() || cur.route == "export-$cleanSlot")) {
            activeRoute = null
        }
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
        return "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<title>$escH</title><style>" +
            "body{margin:0;padding:16px;font-family:-apple-system,BlinkMacSystemFont,sans-serif;background:#0c1118;color:#f1f5f9;line-height:1.55}" +
            ".card{max-width:760px;margin:0 auto;background:#141b26;border:1px solid #263244;border-radius:16px;padding:18px}" +
            "h1{margin:0 0 6px;font-size:18px}p.sub{margin:0 0 14px;color:#94a3b8;font-size:13px}" +
            ".btns{display:flex;flex-wrap:wrap;gap:10px;margin-bottom:14px}" +
            "a.btn,button.btn{flex:1 1 150px;text-align:center;text-decoration:none;border:none;border-radius:10px;padding:12px 14px;font-size:14px;font-weight:600;cursor:pointer}" +
            ".primary{background:#16a34a;color:#fff}.secondary{background:#2563eb;color:#fff}.ghost{background:#1e293b;color:#e2e8f0;border:1px solid #334155}" +
            "#status{font-size:13px;color:#4ade80;min-height:20px;margin-bottom:8px}" +
            "pre{background:#090d14;border:1px solid #1e293b;border-radius:10px;padding:12px;overflow:auto;max-height:60vh;font-size:12px;white-space:pre-wrap;word-break:break-all;color:#cbd5e1}" +
            "</style></head><body><div class=\"card\"><h1>$escH</h1>" +
            "<p class=\"sub\">$escSub · 不含片源地址与账号凭证</p>" +
            "<div class=\"btns\">$ghBtn" +
            "<button class=\"btn secondary\" id=\"copyBtn\" type=\"button\">一键复制完整日志</button>" +
            "<a class=\"btn ghost\" href=\"$downloadHref\">下载 .txt 文件</a>" +
            "</div><div id=\"status\"></div><pre id=\"logText\">$escBody</pre></div><script>" +
            "function copyLog(msg){var t=document.getElementById('logText').innerText;var st=document.getElementById('status');" +
            "if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(t).then(function(){st.textContent=msg;},function(){fb(t,msg);});}else{fb(t,msg);}}" +
            "function fb(t,msg){var ta=document.createElement('textarea');ta.value=t;ta.style.position='fixed';ta.style.opacity='0';document.body.appendChild(ta);ta.select();" +
            "try{document.execCommand('copy');document.getElementById('status').textContent=msg;}catch(e){document.getElementById('status').textContent='请长按下方日志手动复制';}document.body.removeChild(ta);}" +
            "document.getElementById('copyBtn').onclick=function(){copyLog('已复制完整脱敏日志，可直接粘贴发送');};" +
            "var gh=document.getElementById('ghBtn');if(gh){gh.onclick=function(){copyLog('已复制完整日志并打开 GitHub Issue 页面');};}" +
            "</script></body></html>"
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

    @JvmStatic
    fun currentRouteUrl(route: String?): String {
        val base = currentUrl()
        if (base.isEmpty()) return ""
        val cleanRoute = route?.trim()?.trim('/').orEmpty()
        return if (cleanRoute.isEmpty()) base else "${base}?route=$cleanRoute"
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
        activityRef = WeakReference(activity)
        if (running && serverSocket != null && !serverSocket!!.isClosed) {
            return
        }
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
        AppLog.i("KinoCompanion", "Persistent companion server listening on 0.0.0.0:$boundPort")
    }

    @JvmStatic
    @Synchronized
    fun stop() {
        running = false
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
    fun findLanIpv4(): String {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            var preferredExact = ""
            var preferredPrefix = ""
            var fallback = ""
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val ok = try {
                    iface.isUp && !iface.isLoopback && !iface.isVirtual
                } catch (_: SocketException) {
                    false
                }
                if (!ok) continue
                val name = iface.name?.lowercase(Locale.ROOT).orEmpty()
                if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("ppp") ||
                    name.startsWith("dummy") || name.startsWith("rmnet") || name.startsWith("docker") ||
                    name.startsWith("veth") || name.startsWith("p2p") || name == "lo"
                ) {
                    continue
                }
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (!isPrivateLanIpv4(host)) continue
                    when {
                        name == "wlan0" || name == "eth0" -> if (preferredExact.isEmpty()) preferredExact = host
                        name.startsWith("wlan") || name.startsWith("eth") -> if (preferredPrefix.isEmpty()) preferredPrefix = host
                        else -> if (fallback.isEmpty()) fallback = host
                    }
                }
            }
            return when {
                preferredExact.isNotEmpty() -> preferredExact
                preferredPrefix.isNotEmpty() -> preferredPrefix
                else -> fallback
            }
        } catch (_: Throwable) {
            return ""
        }
    }

    private fun isPrivateLanIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        if (a == 192 && b == 168) return true
        if (a == 10) return true
        if (a == 172 && b in 16..31) return true
        return false
    }

    @JvmStatic
    fun currentUrl(): String {
        val port = listeningPort()
        if (port <= 0) return ""
        val ip = findLanIpv4().ifEmpty { TvLanConfigBridge.findSiteLocalIpv4() }
        if (ip.isNullOrBlank()) return ""
        return "http://$ip:$port/"
    }

    @JvmStatic
    fun showQrDialog(a: MainActivity) {
        showQrDialog(a, null)
    }

    @JvmStatic
    fun showQrDialog(a: MainActivity, initialTab: String?) {
        start(a)
        val baseUrl = currentUrl()
        val cleanTab = initialTab?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleanTab.isNotEmpty()) {
            activeTabName = cleanTab
            activeTabToken = System.currentTimeMillis().toString()
        }
        val url = if (baseUrl.isNotEmpty() && cleanTab.isNotEmpty()) "${baseUrl}?tab=$cleanTab" else baseUrl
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
                text = url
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
                s.execute(Runnable { handleClient(client) })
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
            when {
                req.method == "OPTIONS" -> writeResponse(output, 204, "text/plain", ByteArray(0))
                req.method == "HEAD" && (req.path == "/" || req.path == "/index.html") ->
                    writeResponse(output, 200, "text/html; charset=utf-8", ByteArray(0))
                req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                    writeResponse(output, 200, "text/html; charset=utf-8", COMPANION_HTML.toByteArray(StandardCharsets.UTF_8))
                req.method == "GET" && req.path == "/api/state" ->
                    writeJson(output, 200, buildStateJson())
                req.method == "GET" && req.path == "/api/crash" ->
                    writeJson(output, 200, buildCrashJson())
                req.method == "GET" && req.path == "/api/crash/download" -> {
                    val txt = buildFullLogText()
                    val bytes = txt.toByteArray(StandardCharsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/plain; charset=utf-8\r\n" +
                        "Content-Disposition: attachment; filename=\"Kino-runtime-log.txt\"\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                    output.write(bytes)
                    output.flush()
                }
                req.method == "GET" && req.path == "/api/logs" ->
                    writeJson(output, 200, JSONObject().put("ok", true).put("logs", CrashReportStore.sanitize(AppLog.dump())))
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
                        writeResponse(output, 200, "text/html; charset=utf-8", html.toByteArray(StandardCharsets.UTF_8))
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
        obj.put("vodOrigin", vodOrigin)
        obj.put("liveUrl", liveUrl)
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

    private fun buildFullLogText(): String {
        val a = activityRef?.get()
        val sb = StringBuilder()
        try {
            val runtime = CrashReportStore.sanitize(AppLog.dump())
            sb.append("【运行日志（已脱敏）】\n")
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
                    sb.append("\n\n【崩溃日志（已脱敏）】\n")
                    sb.append(CrashReportStore.formatIssueMarkdown(reports))
                }
            } catch (_: Throwable) {
            }
        }
        return sb.toString()
    }

    private fun buildCrashJson(): JSONObject {
        return JSONObject().put("ok", true).put("report", buildFullLogText())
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

    private data class HttpRequest(
        val method: String,
        val path: String,
        val rawPath: String,
        val contentType: String,
        val body: String,
        val bodyBytes: ByteArray,
        val bodyTooLarge: Boolean = false,
    )

    private fun readHttpRequest(input: InputStream): HttpRequest? {
        val headerBuf = ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        var b: Int
        var headerBytes = 0
        while (headerBytes < 16 * 1024) {
            b = input.read()
            if (b == -1) break
            headerBuf.write(b)
            headerBytes++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                break
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val headerStr = headerBuf.toString("UTF-8")
        if (headerStr.isEmpty()) return null
        val lines = headerStr.split("\r\n")
        if (lines.isEmpty()) return null
        val parts = lines[0].split(" ")
        if (parts.size < 2) return null
        val method = parts[0].uppercase(Locale.ROOT)
        val rawPath = parts[1]
        var path = rawPath.substringBefore('?')
        while (path.startsWith("//")) path = path.substring(1)
        var contentLength = 0
        var contentType = ""
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (k.equals("Content-Length", ignoreCase = true)) {
                    contentLength = v.toIntOrNull() ?: 0
                } else if (k.equals("Content-Type", ignoreCase = true)) {
                    contentType = v
                }
            }
        }
        val bodyLimit = if (path.startsWith("/sub/") || path == "/api/upload-files") MAX_UPLOAD_BYTES else MAX_BODY_BYTES
        if (contentLength > bodyLimit) {
            return HttpRequest(method, path, rawPath, contentType, "", ByteArray(0), bodyTooLarge = true)
        }
        var body = ""
        var rawBody = ByteArray(0)
        if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(buf, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            rawBody = if (read == buf.size) buf else buf.copyOf(read)
            if (!contentType.startsWith("application/octet-stream", ignoreCase = true)) {
                body = String(rawBody, StandardCharsets.UTF_8)
            }
        }
        return HttpRequest(method, path, rawPath, contentType, body, rawBody, bodyTooLarge = false)
    }

    private fun proxyToLocalServer(
        output: OutputStream,
        targetPort: Int,
        method: String,
        targetPath: String,
        contentType: String,
        bodyBytes: ByteArray,
    ) {
        val cleanTarget = if (targetPath.startsWith("/")) targetPath else "/$targetPath"
        var conn: java.net.HttpURLConnection? = null
        try {
            val url = java.net.URL("http://127.0.0.1:$targetPort$cleanTarget")
            conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 4000
                readTimeout = 45000
                requestMethod = method
                if (contentType.isNotEmpty()) setRequestProperty("Content-Type", contentType)
                if (method != "GET" && method != "HEAD") {
                    doOutput = true
                    setFixedLengthStreamingMode(bodyBytes.size)
                }
            }
            if (method != "GET" && method != "HEAD" && bodyBytes.isNotEmpty()) {
                conn.outputStream.use { it.write(bodyBytes) }
            }
            val code = conn.responseCode
            val respType = conn.contentType ?: "text/html; charset=utf-8"
            val stream = if (code >= 400) conn.errorStream ?: conn.inputStream else conn.inputStream
            val respBytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            writeResponse(output, code, respType, respBytes)
        } catch (t: Throwable) {
            writeJson(output, 502, JSONObject().put("ok", false).put("error", "proxy_failed"))
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun writeJson(output: OutputStream, status: Int, json: JSONObject) {
        writeResponse(output, status, "application/json; charset=utf-8", json.toString().toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            409 -> "Conflict"
            413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"
            500 -> "Internal Server Error"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) {
            var off = 0
            while (off < body.size) {
                val chunk = minOf(16384, body.size - off)
                output.write(body, off, chunk)
                off += chunk
            }
        }
        output.flush()
    }

    private const val COMPANION_HTML = """<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover">
<meta name="theme-color" content="#09090b">
<title>Kino TV 全局伴侣</title>
<style>
:root{
  --bg:#09090b;--surface:#121216;--surface2:#18181d;--surface3:#222229;
  --line:rgba(255,255,255,.08);--line2:rgba(255,255,255,.15);
  --text:#f5f5f7;--muted:#8e8e93;--muted2:#636366;
  --accent:#0a84ff;--accent-soft:rgba(10,132,255,.16);
  --ok:#30d158;--warn:#ff9f0a;--danger:#ff453a;
  --r-lg:20px;--r-md:14px;--r-sm:10px;
}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
html,body{margin:0;padding:0;background:var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"SF Pro Text","PingFang SC","Segoe UI",Roboto,sans-serif;-webkit-font-smoothing:antialiased}
body{padding-bottom:calc(84px + env(safe-area-inset-bottom));min-height:100vh}
.wrap{max-width:560px;margin:0 auto;padding:0 16px}
.topbar{position:sticky;top:0;z-index:30;background:rgba(9,9,11,.82);backdrop-filter:blur(22px);-webkit-backdrop-filter:blur(22px);border-bottom:1px solid var(--line);padding:12px 16px 10px}
.topbar-in{max-width:560px;margin:0 auto}
.hdr{display:flex;align-items:center;justify-content:space-between;gap:10px}
.brand-row{display:flex;align-items:center;gap:10px}
.logo-mark{width:30px;height:30px;border-radius:9px;background:linear-gradient(145deg,#ffffff,#a1a1aa);color:#09090b;display:flex;align-items:center;justify-content:center;font-weight:800;font-size:15px;letter-spacing:-.5px;box-shadow:0 4px 14px rgba(255,255,255,.12)}
.brand{font-size:17px;font-weight:700;letter-spacing:-.2px}
.pill-status{display:inline-flex;align-items:center;gap:6px;font-size:12px;font-weight:600;padding:5px 11px;border-radius:999px;background:var(--surface2);border:1px solid var(--line);color:var(--text)}
.dot{width:7px;height:7px;border-radius:50%;background:var(--warn)}
.dot.on{background:var(--ok);box-shadow:0 0 8px rgba(48,209,88,.65)}
.dot.off{background:var(--danger)}
.tv-strip{margin-top:8px;display:flex;align-items:center;justify-content:space-between;gap:8px;font-size:12px;color:var(--muted);background:rgba(255,255,255,.035);border:1px solid var(--line);border-radius:10px;padding:7px 11px}
.tv-strip-txt{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.sync-banner{display:none;margin-top:8px;align-items:center;justify-content:space-between;gap:8px;background:var(--accent-soft);border:1px solid rgba(10,132,255,.4);border-radius:12px;padding:8px 12px;font-size:12.5px;color:#dbeafe}
.sync-banner button{border:0;background:var(--accent);color:#fff;font-size:12px;font-weight:600;padding:5px 11px;border-radius:999px;cursor:pointer}
main.wrap{padding-top:14px}
.page{display:none;animation:fadeIn .18s ease}
.page.active{display:block}
@keyframes fadeIn{from{opacity:0;transform:translateY(4px)}to{opacity:1;transform:none}}
.card{background:var(--surface);border:1px solid var(--line);border-radius:var(--r-lg);padding:16px;margin-bottom:14px}
.card-hd{display:flex;align-items:center;justify-content:space-between;gap:8px;margin-bottom:12px}
.card-title{font-size:15px;font-weight:700;letter-spacing:-.1px}
.card-sub{font-size:12px;color:var(--muted);margin-top:2px}
.sec-label{font-size:12px;font-weight:600;color:var(--muted);margin:12px 0 6px;display:block}
.sec-label:first-child{margin-top:0}
input,textarea,select{width:100%;background:var(--bg);color:var(--text);border:1px solid var(--line2);border-radius:12px;padding:11px 13px;font-size:14.5px;font-family:inherit;outline:none;transition:border-color .15s,box-shadow .15s}
input:focus,textarea:focus,select:focus{border-color:var(--accent);box-shadow:0 0 0 3px rgba(10,132,255,.18)}
.row{display:flex;gap:8px;align-items:center}
.row>*{min-width:0}
.btn{border:0;border-radius:12px;padding:11px 14px;font-size:14px;font-weight:600;font-family:inherit;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:6px;transition:transform .1s,opacity .15s,background .15s}
.btn:active{transform:scale(.97)}
.btn:disabled{opacity:.45;cursor:not-allowed}
.btn-pri{background:var(--text);color:#09090b}
.btn-acc{background:var(--accent);color:#fff}
.btn-sec{background:var(--surface2);color:var(--text);border:1px solid var(--line2)}
.btn-danger{background:rgba(255,69,58,.14);color:#ff6961;border:1px solid rgba(255,69,58,.3)}
.btn-sm{padding:7px 11px;font-size:12.5px;border-radius:9px}
.btn-full{width:100%;margin-top:10px}
.dpad-shell{margin:10px auto 14px;width:236px;height:236px;border-radius:50%;background:radial-gradient(circle at 50% 35%,#1d1d24,#111115);border:1px solid var(--line2);position:relative;box-shadow:inset 0 1px 0 rgba(255,255,255,.08),0 14px 36px rgba(0,0,0,.5)}
.dpad-btn{position:absolute;border:0;background:transparent;color:var(--text);font-size:18px;font-weight:700;cursor:pointer;display:flex;align-items:center;justify-content:center;border-radius:50%;transition:background .12s,transform .08s}
.dpad-btn:active{background:rgba(255,255,255,.14);transform:scale(.92)}
.d-up{top:10px;left:50%;transform:translateX(-50%);width:74px;height:62px}
.d-dn{bottom:10px;left:50%;transform:translateX(-50%);width:74px;height:62px}
.d-lt{left:10px;top:50%;transform:translateY(-50%);width:62px;height:74px}
.d-rt{right:10px;top:50%;transform:translateY(-50%);width:62px;height:74px}
.d-ok{top:50%;left:50%;transform:translate(-50%,-50%);width:86px;height:86px;background:linear-gradient(145deg,#2a2a33,#1b1b22);border:1px solid rgba(255,255,255,.16);font-size:15px;box-shadow:0 6px 18px rgba(0,0,0,.45)}
.d-ok:active{background:var(--text);color:#09090b;transform:translate(-50%,-50%) scale(.94)}
.quick-keys{display:grid;grid-template-columns:repeat(4,1fr);gap:8px}
.qk{padding:11px 6px;border-radius:12px;border:1px solid var(--line);background:var(--surface2);color:var(--text);font-size:12.5px;font-weight:600;cursor:pointer;text-align:center}
.qk:active{background:var(--surface3)}
.chips{display:flex;gap:6px;overflow-x:auto;padding-bottom:6px;margin-bottom:10px;scrollbar-width:none}
.chips::-webkit-scrollbar{display:none}
.chip{flex:0 0 auto;padding:6px 12px;border-radius:999px;border:1px solid var(--line);background:var(--surface2);color:var(--muted);font-size:12.5px;font-weight:600;cursor:pointer}
.chip.active{background:var(--text);color:#09090b;border-color:var(--text)}
.list{display:flex;flex-direction:column;gap:8px}
.item{background:var(--surface2);border:1px solid var(--line);border-radius:14px;padding:12px;display:flex;flex-direction:column;gap:8px}
.item-top{display:flex;align-items:center;justify-content:space-between;gap:10px}
.item-name{font-size:14px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.item-meta{font-size:11.5px;color:var(--muted);margin-top:2px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.item-acts{display:flex;flex-wrap:wrap;gap:6px}
.tag{display:inline-flex;align-items:center;padding:2px 8px;border-radius:999px;font-size:11px;font-weight:600;background:rgba(255,255,255,.07);color:var(--muted)}
.tag.ok{background:rgba(48,209,88,.14);color:#6ee7b7}
.tag.acc{background:var(--accent-soft);color:#93c5fd}
.tag.bad{background:rgba(255,69,58,.14);color:#fca5a5}
.switch{position:relative;width:44px;height:26px;flex:0 0 auto;cursor:pointer}
.switch input{opacity:0;width:0;height:0;position:absolute}
.slider{position:absolute;inset:0;border-radius:999px;background:#3a3a42;transition:.2s}
.slider:before{content:"";position:absolute;width:20px;height:20px;left:3px;top:3px;border-radius:50%;background:#fff;transition:.2s;box-shadow:0 2px 6px rgba(0,0,0,.35)}
.switch input:checked+.slider{background:var(--accent)}
.switch input:checked+.slider:before{transform:translateX(18px)}
.dropzone{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:6px;padding:18px 14px;border-radius:14px;border:1.5px dashed rgba(255,255,255,.22);background:rgba(255,255,255,.025);cursor:pointer;text-align:center}
.dropzone:active{background:rgba(255,255,255,.06)}
.prog{height:6px;border-radius:999px;background:var(--surface3);overflow:hidden;margin-top:8px}
.prog-bar{height:100%;width:0;background:var(--accent);transition:width .25s}
pre.logbox{background:#070709;border:1px solid var(--line);border-radius:12px;padding:11px;font-size:11.5px;max-height:240px;overflow:auto;white-space:pre-wrap;word-break:break-all;color:#cbd5e1;margin:8px 0 0}
.bnav{position:fixed;left:0;right:0;bottom:0;z-index:35;background:rgba(12,12,16,.88);backdrop-filter:blur(24px);-webkit-backdrop-filter:blur(24px);border-top:1px solid var(--line);padding:6px 8px calc(8px + env(safe-area-inset-bottom))}
.bnav-in{max-width:560px;margin:0 auto;display:grid;grid-template-columns:repeat(5,1fr);gap:4px}
.ntab{border:0;background:transparent;color:var(--muted);padding:6px 2px;border-radius:12px;cursor:pointer;display:flex;flex-direction:column;align-items:center;gap:3px;font-size:11px;font-weight:600;transition:color .15s,background .15s}
.ntab svg{width:20px;height:20px;stroke:currentColor;fill:none;stroke-width:1.8;stroke-linecap:round;stroke-linejoin:round}
.ntab.active{color:var(--text);background:rgba(255,255,255,.08)}
#routeOverlay{display:none;position:fixed;inset:0;z-index:50;background:var(--bg);flex-direction:column}
.ro-bar{display:flex;align-items:center;justify-content:space-between;gap:10px;padding:10px 14px;background:rgba(18,18,22,.94);backdrop-filter:blur(16px);border-bottom:1px solid var(--line)}
.ro-title{font-size:14px;font-weight:700;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
#routeFrame{flex:1;width:100%;border:0;background:var(--bg)}
#promptSheet{display:none;position:fixed;left:0;right:0;bottom:0;z-index:90;padding:14px 16px calc(18px + env(safe-area-inset-bottom));background:rgba(20,20,26,.96);backdrop-filter:blur(26px);-webkit-backdrop-filter:blur(26px);border-top:1px solid rgba(10,132,255,.45);box-shadow:0 -18px 48px rgba(0,0,0,.65)}
.ps-in{max-width:560px;margin:0 auto}
.ps-hd{display:flex;align-items:center;justify-content:space-between;margin-bottom:8px}
.ps-ttl{font-size:13.5px;font-weight:700;color:#93c5fd}
.toast{position:fixed;top:68px;left:50%;transform:translateX(-50%) translateY(-8px);z-index:100;background:rgba(28,28,34,.96);color:var(--text);padding:9px 16px;border-radius:999px;font-size:13px;font-weight:600;border:1px solid var(--line2);opacity:0;transition:opacity .18s,transform .18s;pointer-events:none;box-shadow:0 8px 24px rgba(0,0,0,.45)}
.toast.show{opacity:1;transform:translateX(-50%) translateY(0)}
.empty{text-align:center;color:var(--muted);font-size:13px;padding:24px 12px}
</style>
</head>
<body>
<header class="topbar">
  <div class="topbar-in">
    <div class="hdr">
      <div class="brand-row">
        <div class="logo-mark">K</div>
        <div class="brand">Kino 全局伴侣</div>
      </div>
      <div class="pill-status"><span class="dot" id="connDot"></span><span id="ver">连接中…</span></div>
    </div>
    <div class="tv-strip">
      <div class="tv-strip-txt" id="tvState">正在同步电视状态…（收藏书签免重扫）</div>
      <span class="tag" id="siteCountBadge">--</span>
    </div>
    <div class="sync-banner" id="syncBanner">
      <span id="syncBannerTxt">电视端已打开同步操作页</span>
      <button type="button" onclick="reopenActiveRoute()">立即前往</button>
    </div>
  </div>
</header>

<main class="wrap">
  <section class="page active" id="pg-remote">
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">电视全局搜索</div><div class="card-sub">输入片名、演员或关键词直接推送到电视</div></div>
      </div>
      <div class="row">
        <input id="q" placeholder="搜索电影、剧集、动漫…" onkeydown="if(event.key==='Enter')sendSearch()">
        <button class="btn btn-pri" style="flex:0 0 auto;padding:11px 18px" onclick="sendSearch()">搜索</button>
      </div>
    </div>
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">触控遥控器</div><div class="card-sub">局域网低延迟直控电视焦点与播放</div></div>
      </div>
      <div class="dpad-shell">
        <button class="dpad-btn d-up" onclick="sendKey('up')">▲</button>
        <button class="dpad-btn d-lt" onclick="sendKey('left')">◀</button>
        <button class="dpad-btn d-ok" onclick="sendKey('ok')">确认</button>
        <button class="dpad-btn d-rt" onclick="sendKey('right')">▶</button>
        <button class="dpad-btn d-dn" onclick="sendKey('down')">▼</button>
      </div>
      <div class="quick-keys">
        <button class="qk" onclick="sendKey('back')">返回</button>
        <button class="qk" onclick="sendKey('play_pause')">播放/暂停</button>
        <button class="qk" onclick="sendKey('menu')">菜单</button>
        <button class="qk" onclick="sendKey('home')">主页</button>
      </div>
    </div>
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">焦点输入框同步填字</div><div class="card-sub">向电视当前聚焦的任意输入框直接上屏</div></div>
      </div>
      <textarea id="txt" rows="3" placeholder="粘贴网盘 Cookie、代理地址、EPG 或任意文字…"></textarea>
      <button class="btn btn-sec btn-full" onclick="sendText()">同步上屏</button>
    </div>
  </section>

  <section class="page" id="pg-sources">
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">快速导入影视 / 直播源</div><div class="card-sub">支持 JSON、多仓链接、M3U / TXT 订阅</div></div>
      </div>
      <label class="sec-label">影视配置源地址</label>
      <div class="row">
        <input id="vodUrl" placeholder="https://...">
        <button class="btn btn-acc" style="flex:0 0 auto" onclick="sendConfig()">导入</button>
      </div>
      <label class="sec-label">电视直播源地址</label>
      <div class="row">
        <input id="liveUrl" placeholder="https://...">
        <button class="btn btn-sec" style="flex:0 0 auto" onclick="sendLive()">导入</button>
      </div>
      <label class="sec-label">手机本地文件直传（.zip / .py / .json / .js / .txt / .m3u / .m3u8）</label>
      <label class="dropzone" for="srcFiles">
        <strong style="font-size:13.5px" id="filePickLabel">点击选择手机本地源文件（可多选，单文件 ≤ 28 MB）</strong>
        <span style="font-size:11.5px;color:var(--muted)">导入时自动保留原有订阅与删除记录</span>
      </label>
      <input type="file" id="srcFiles" multiple accept=".zip,.py,.json,.js,.mjs,.txt,.m3u,.m3u8" style="display:none" onchange="onFilesPicked()">
      <button class="btn btn-pri btn-full" id="uploadFilesBtn" onclick="sendFiles()">上传并导入所选文件</button>
      <pre class="logbox" id="uploadFilesRes" style="display:none"></pre>
    </div>
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">已导入订阅与多仓</div><div class="card-sub" id="subsSummary">加载中…</div></div>
        <button class="btn btn-sec btn-sm" onclick="subAction('refreshAll',{})">全部刷新</button>
      </div>
      <div class="list" id="subsList"><div class="empty">正在读取订阅源…</div></div>
    </div>
  </section>

  <section class="page" id="pg-sites">
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">线路管理</div><div class="card-sub" id="sitesSummary">加载中…</div></div>
        <button class="btn btn-sec btn-sm" onclick="openAdmin('sites','拖拽排序与高级编辑')">拖拽排序</button>
      </div>
      <div class="row" style="margin-bottom:10px">
        <input id="siteSearch" placeholder="按线路名筛选…" oninput="renderSites()">
      </div>
      <div class="chips" id="groupChips"></div>
      <div class="list" id="sitesList"><div class="empty">正在读取线路…</div></div>
    </div>
    <div class="card" id="removedCard" style="display:none">
      <div class="card-hd">
        <div><div class="card-title">回收站（已删除线路）</div><div class="card-sub" id="removedSummary">已永久屏蔽，导入新源不会自动复活</div></div>
        <button class="btn btn-sec btn-sm" onclick="restoreSite(null)">全部恢复</button>
      </div>
      <div class="list" id="removedList"></div>
    </div>
  </section>

  <section class="page" id="pg-tools">
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">一键核验与清理</div><div class="card-sub" id="verifyStatusTxt">检测全量线路可用性与响应速度</div></div>
      </div>
      <div class="row">
        <button class="btn btn-acc" style="flex:1" id="verifyStartBtn" onclick="startVerify()">开始全量核验</button>
        <button class="btn btn-sec" id="verifyCancelBtn" style="display:none" onclick="cancelVerify()">停止</button>
      </div>
      <div class="prog" id="verifyProgWrap" style="display:none"><div class="prog-bar" id="verifyProgBar"></div></div>
      <div class="row" style="margin-top:10px;flex-wrap:wrap">
        <button class="btn btn-danger btn-sm" onclick="cleanAction('failedSites')">清理失效线路</button>
        <button class="btn btn-sec btn-sm" onclick="cleanAction('caches')">清理图片与播放缓存</button>
        <button class="btn btn-sec btn-sm" onclick="cleanAction('searchHistory')">清空搜索记录</button>
      </div>
    </div>
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">快捷控制台</div><div class="card-sub">免重扫直达导航编排与高级设置</div></div>
      </div>
      <div class="row" style="flex-wrap:wrap">
        <button class="btn btn-sec" style="flex:1 1 46%" onclick="openAdmin('nav','导航栏自定义')">导航栏自定义</button>
        <button class="btn btn-sec" style="flex:1 1 46%" onclick="openAdmin('subs','多仓高级管理')">多仓高级管理</button>
        <button class="btn btn-sec" style="flex:1 1 46%" onclick="openAdmin('health','核验与缓存策略')">缓存策略</button>
        <button class="btn btn-sec" style="flex:1 1 46%" onclick="openAdmin('settings','全部电视设置')">全部电视设置</button>
      </div>
    </div>
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">脱敏运行与崩溃日志</div><div class="card-sub">不含片源地址与账号凭证</div></div>
        <div class="row">
          <button class="btn btn-sec btn-sm" onclick="loadCrash()">刷新</button>
          <button class="btn btn-pri btn-sm" onclick="copyCrash()">复制</button>
          <a class="btn btn-acc btn-sm" style="text-decoration:none" href="/api/crash/download" download="Kino-runtime-log.txt">下载 .txt</a>
        </div>
      </div>
      <pre class="logbox" id="crashBox">点击「刷新」获取最新脱敏日志…</pre>
    </div>
  </section>

  <section class="page" id="pg-settings">
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">电视端全部设置</div><div class="card-sub">播放解码、字幕弹幕、TMDB 刮削、网络代理与隐私锁</div></div>
      </div>
      <div class="row" style="margin-bottom:10px">
        <button class="btn btn-acc" style="flex:1" onclick="openAdmin('settings','全部电视设置')">打开完整设置面板</button>
      </div>
      <div class="row">
        <button class="btn btn-sec" style="flex:1" onclick="testTmdb()">测试 TMDB 连通性</button>
        <button class="btn btn-sec" style="flex:1" onclick="loadAdminState(true)">刷新电视状态</button>
      </div>
      <div id="tmdbRes" style="font-size:12.5px;color:var(--muted);margin-top:8px;min-height:18px"></div>
    </div>
    <div class="card">
      <div class="card-hd">
        <div><div class="card-title">当前电视概览</div><div class="card-sub">实时同步自电视端</div></div>
      </div>
      <div class="list" id="overviewList"><div class="empty">正在读取配置概览…</div></div>
    </div>
  </section>
</main>

<nav class="bnav">
  <div class="bnav-in">
    <button class="ntab active" data-tab="remote" onclick="swTab('remote')">
      <svg viewBox="0 0 24 24"><rect x="6" y="2" width="12" height="20" rx="4"/><circle cx="12" cy="9" r="2.2"/><path d="M9 16h6"/></svg>
      <span>遥控</span>
    </button>
    <button class="ntab" data-tab="sources" onclick="swTab('sources')">
      <svg viewBox="0 0 24 24"><path d="M4 7h16M4 12h16M4 17h10"/><circle cx="18" cy="17" r="2"/></svg>
      <span>片源</span>
    </button>
    <button class="ntab" data-tab="sites" onclick="swTab('sites')">
      <svg viewBox="0 0 24 24"><rect x="3" y="4" width="8" height="7" rx="2"/><rect x="13" y="4" width="8" height="7" rx="2"/><rect x="3" y="13" width="8" height="7" rx="2"/><rect x="13" y="13" width="8" height="7" rx="2"/></svg>
      <span>线路</span>
    </button>
    <button class="ntab" data-tab="tools" onclick="swTab('tools')">
      <svg viewBox="0 0 24 24"><path d="M12 3v3m0 12v3M3 12h3m12 0h3M5.6 5.6l2.1 2.1m8.6 8.6 2.1 2.1m0-12.8-2.1 2.1m-8.6 8.6-2.1 2.1"/></svg>
      <span>工具</span>
    </button>
    <button class="ntab" data-tab="settings" onclick="swTab('settings')">
      <svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3"/><path d="M19.4 15a1.6 1.6 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.6 1.6 0 0 0-1.8-.3 1.6 1.6 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.6 1.6 0 0 0-1-1.5 1.6 1.6 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.6 1.6 0 0 0 .3-1.8 1.6 1.6 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.6 1.6 0 0 0 1.5-1 1.6 1.6 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.6 1.6 0 0 0 1.8.3h.1a1.6 1.6 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.6 1.6 0 0 0 1 1.5 1.6 1.6 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.6 1.6 0 0 0-.3 1.8v.1a1.6 1.6 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.6 1.6 0 0 0-1.5 1z"/></svg>
      <span>设置</span>
    </button>
  </div>
</nav>

<div id="routeOverlay">
  <div class="ro-bar">
    <div class="ro-title" id="routeTitle">已同步电视操作页</div>
    <button class="btn btn-sec btn-sm" onclick="exitRoute()">返回伴侣</button>
  </div>
  <iframe id="routeFrame"></iframe>
</div>

<div id="promptSheet">
  <div class="ps-in">
    <div class="ps-hd">
      <div class="ps-ttl" id="promptTitle">同步输入：电视等待输入</div>
      <button class="btn btn-sec btn-sm" onclick="sendPrompt(true)">清空</button>
    </div>
    <div class="row">
      <input id="promptInput" placeholder="在此输入或粘贴内容…" onkeydown="if(event.key==='Enter')sendPrompt(false)">
      <button class="btn btn-acc" style="flex:0 0 auto;padding:11px 18px" onclick="sendPrompt(false)">发送</button>
    </div>
  </div>
</div>

<div class="toast" id="toast"></div>
<script>
let manualAdminOpen=false;let lastTabToken='';
let activeTab='remote';
let adminData=null;
let selectedGroup='全部';
let lastPromptToken='';
let lastRouteToken='';
let lastRouteObj=null;
let dismissedRouteToken='';
let verifyTimer=null;

function esc(s){return String(s==null?'':s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;');}
function msg(s){const el=document.getElementById('toast');el.textContent=s;el.classList.add('show');clearTimeout(window._t);window._t=setTimeout(()=>el.classList.remove('show'),2300);}

function swTab(tab){
  activeTab=tab;
  document.querySelectorAll('.ntab').forEach(b=>b.classList.toggle('active',b.dataset.tab===tab));
  document.querySelectorAll('.page').forEach(p=>p.classList.toggle('active',p.id==='pg-'+tab));
  if(tab==='sources'||tab==='sites'||tab==='settings')loadAdminState(false);
  if(tab==='tools'){loadCrash();pollVerify();}
}

async function post(u,d){
  try{
    const r=await fetch(u,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(d||{})});
    const j=await r.json();
    msg(j.ok?(j.message||'已同步到电视'):(j.error||'操作失败'));
    return j;
  }catch(e){msg('连接电视失败，请确认同一 Wi-Fi');return {ok:false};}
}

async function adminApi(path,body){
  const opt=body===undefined?{method:'GET'}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)};
  const r=await fetch('/admin/api/'+path,opt);
  return await r.json();
}

function sendSearch(){const v=document.getElementById('q').value.trim();if(!v)return msg('请输入关键词');post('/api/search',{query:v});}
function sendText(){const v=document.getElementById('txt').value.trim();if(!v)return msg('请输入内容');post('/api/text',{text:v});}
function sendKey(k){post('/api/key',{key:k});}
async function sendConfig(){const v=document.getElementById('vodUrl').value.trim();if(!v)return msg('请输入影视源地址');const j=await post('/api/config',{url:v});if(j.ok)setTimeout(()=>loadAdminState(true),900);}
function sendLive(){const v=document.getElementById('liveUrl').value.trim();if(!v)return msg('请输入直播源地址');post('/api/live',{url:v});}
function onFilesPicked(){const f=document.getElementById('srcFiles').files||[];document.getElementById('filePickLabel').textContent=f.length?('已选择 '+f.length+' 个文件，点击下方按钮导入'):'点击选择手机本地源文件（可多选，单文件 ≤ 28 MB）';}

function sendFiles(){
  const inp=document.getElementById('srcFiles'),out=document.getElementById('uploadFilesRes'),btn=document.getElementById('uploadFilesBtn');
  const files=inp.files||[];const parts=[],errors=[];let totalBytes=0;
  const maxSingle=28*1024*1024,maxBatch=32*1024*1024;
  for(let i=0;i<files.length;i++){
    const f=files[i];
    if(!f.size||f.size>maxSingle){errors.push(f.name+'：文件为空或超过 28 MB');continue;}
    if(totalBytes+f.size>maxBatch){errors.push(f.name+'：单次总大小超过 32 MB，请分批上传');continue;}
    totalBytes+=f.size;parts.push(f.size+' '+encodeURIComponent(f.name)+'\n',f);
  }
  if(!parts.length){const tip=errors.join('\n')||'请先选择要导入的本地文件';out.style.display='block';out.textContent=tip;return msg(errors.length?'文件超出限制':'请先选择文件');}
  btn.disabled=true;out.style.display='block';out.textContent='正在上传并导入到电视…';
  const xhr=new XMLHttpRequest();xhr.open('POST','/api/upload-files');xhr.setRequestHeader('Content-Type','application/octet-stream');
  xhr.upload.onprogress=function(e){if(e.lengthComputable&&e.total>0)out.textContent='正在上传 '+Math.min(99,Math.round(e.loaded*100/e.total))+'%…';};
  xhr.onloadend=function(){
    btn.disabled=false;
    out.textContent=[xhr.responseText||'传输中断，请检查网络'].concat(errors).join('\n');
    if(xhr.status===200){inp.value='';onFilesPicked();msg('本地源文件已导入电视');setTimeout(()=>loadAdminState(true),900);}
    else msg('部分或全部文件导入失败');
  };
  xhr.send(new Blob(parts));
}

async function loadAdminState(showToast){
  try{
    const j=await adminApi('state');
    if(!j||!j.ok){if(j&&j.error==='private_mode_locked')msg('电视端已开启隐私模式');return;}
    adminData=j.data||j;
    renderSubs();
    renderSites();
    renderOverview();
    if(showToast)msg('已刷新电视数据');
  }catch(e){}
}

function renderSubs(){
  const listEl=document.getElementById('subsList');
  if(!adminData)return;
  const subs=Array.isArray(adminData.subs)?adminData.subs:((adminData.subs&&adminData.subs.items)||[]);
  document.getElementById('subsSummary').textContent='共 '+subs.length+' 个订阅源';
  if(!subs.length){listEl.innerHTML='<div class="empty">暂无订阅源，可在上方粘贴网址或上传本地文件</div>';return;}
  listEl.innerHTML=subs.map(s=>{
    const id=esc(s.id||'');const en=!!s.enabled;
    const kind=s.http?'在线':'本地';
    const cnt=(s.loadedSiteCount!=null?s.loadedSiteCount:s.totalSiteCount)!=null?((s.loadedSiteCount!=null?s.loadedSiteCount:s.totalSiteCount)+' 条线路'):'';
    return '<div class="item"><div class="item-top"><div style="min-width:0"><div class="item-name">'+esc(s.name||s.url||'未命名订阅')+'</div><div class="item-meta">'+kind+(cnt?' · '+cnt:'')+(s.currentDepot?' · 子仓：'+esc(s.currentDepot):'')+'</div></div>'
      +'<label class="switch"><input type="checkbox" '+(en?'checked':'')+' onchange="subAction(\'toggle\',{id:\''+id+'\',enabled:this.checked})"><span class="slider"></span></label></div>'
      +'<div class="item-acts">'
      +'<button class="btn btn-sec btn-sm" onclick="subAction(\'refresh\',{id:\''+id+'\'})">刷新</button>'
      +'<button class="btn btn-sec btn-sm" onclick="renameSub(\''+id+'\',\''+esc(s.name||'')+'\')">重命名</button>'
      +'<button class="btn btn-danger btn-sm" onclick="delSub(\''+id+'\',\''+esc(s.name||'')+'\')">删除</button>'
      +'</div></div>';
  }).join('');
}

async function subAction(action,payload){
  const j=await adminApi('subs',Object.assign({action:action},payload||{}));
  msg(j.ok?(j.message||'已更新订阅'):(j.error||'操作失败'));
  loadAdminState(false);
}
function renameSub(id,oldName){const n=prompt('输入新的订阅名称',oldName||'');if(n&&n.trim())subAction('rename',{id:id,name:n.trim()});}
function delSub(id,name){if(confirm('确定删除订阅「'+(name||id)+'」吗？'))subAction('delete',{id:id});}

function renderSites(){
  if(!adminData)return;
  const sObj=adminData.sites||{};
  const sites=Array.isArray(sObj)?sObj:(sObj.items||[]);
  const removed=sObj.removed||adminData.removedSites||[];
  const activeKey=adminData.currentSiteKey||sObj.activeKey||'';
  document.getElementById('siteCountBadge').textContent=sites.length+' 线路';
  document.getElementById('sitesSummary').textContent='共 '+sites.length+' 条可用线路'+(removed.length?(' · 回收站 '+removed.length+' 条'):'');

  const groups=['全部'];
  sites.forEach(x=>{const g=x.group||'默认';if(groups.indexOf(g)<0)groups.push(g);});
  if(groups.indexOf(selectedGroup)<0)selectedGroup='全部';
  document.getElementById('groupChips').innerHTML=groups.map(g=>'<button class="chip '+(g===selectedGroup?'active':'')+'" onclick="pickGroup(\''+esc(g)+'\')">'+esc(g)+'</button>').join('');

  const q=(document.getElementById('siteSearch').value||'').trim().toLowerCase();
  const filtered=sites.filter(x=>{
    if(selectedGroup!=='全部'&&(x.group||'默认')!==selectedGroup)return false;
    if(q&&String(x.name||'').toLowerCase().indexOf(q)<0)return false;
    return true;
  });
  const listEl=document.getElementById('sitesList');
  if(!filtered.length){listEl.innerHTML='<div class="empty">当前筛选下没有线路</div>';}
  else{
    listEl.innerHTML=filtered.slice(0,120).map(x=>{
      const k=esc(x.key||'');const isAct=!!x.current||(activeKey&&x.key===activeKey);const isPref=!!x.preferred;
      const meta=[x.group||'默认',x.originName||''].filter(Boolean).join(' · ');
      return '<div class="item"><div class="item-top"><div style="min-width:0"><div class="item-name">'+(isPref?'★ ':'')+esc(x.name||k)+'</div><div class="item-meta">'+esc(meta)+'</div></div>'
        +(isAct?'<span class="tag acc">使用中</span>':'<button class="btn btn-pri btn-sm" onclick="siteAction(\'select\',{key:\''+k+'\'})">切换</button>')
        +'</div><div class="item-acts">'
        +'<button class="btn btn-sec btn-sm" onclick="siteAction(\'prefer\',{key:\''+k+'\'})">'+(isPref?'取消置顶':'置顶优先')+'</button>'
        +'<button class="btn btn-sec btn-sm" onclick="siteAction(\'move\',{key:\''+k+'\',direction:\'up\'})">上移</button>'
        +'<button class="btn btn-sec btn-sm" onclick="siteAction(\'move\',{key:\''+k+'\',direction:\'down\'})">下移</button>'
        +'<button class="btn btn-danger btn-sm" onclick="siteAction(\'delete\',{keys:[\''+k+'\']})">删除</button>'
        +'</div></div>';
    }).join('');
  }

  const rc=document.getElementById('removedCard');
  if(removed.length){
    rc.style.display='block';
    document.getElementById('removedList').innerHTML=removed.map(r=>{
      const rid=esc(r.id||r.key||'');
      return '<div class="item"><div class="item-top"><div style="min-width:0"><div class="item-name">'+esc(r.name||rid)+'</div><div class="item-meta">'+esc(r.group||'已删除')+'</div></div>'
        +'<button class="btn btn-acc btn-sm" onclick="restoreSite(\''+rid+'\')">恢复</button></div></div>';
    }).join('');
  }else{rc.style.display='none';}
}

function pickGroup(g){selectedGroup=g;renderSites();}
async function siteAction(action,payload){
  const j=await adminApi('sites',Object.assign({action:action},payload||{}));
  msg(j.ok?(j.message||'已更新线路'):(j.error||'操作失败'));
  loadAdminState(false);
}
async function restoreSite(id){
  const j=await adminApi('sites',{action:'restore',id:id||''});
  msg(j.ok?(j.message||'已恢复线路'):(j.error||'恢复失败'));
  loadAdminState(false);
}

async function startVerify(){
  const j=await adminApi('verify',{action:'start'});
  msg(j.ok?'已启动全量核验':(j.error||'启动失败'));
  pollVerify();
}
async function cancelVerify(){await adminApi('verify',{action:'cancel'});msg('已停止核验');pollVerify();}
async function pollVerify(){
  clearTimeout(verifyTimer);
  try{
    const j=await adminApi('verify/status');
    const st=j.data||j;
    const running=!!st.running;
    const done=st.checked||0,tot=st.total||0;
    document.getElementById('verifyStartBtn').disabled=running;
    document.getElementById('verifyCancelBtn').style.display=running?'inline-flex':'none';
    document.getElementById('verifyProgWrap').style.display=(running||tot>0)?'block':'none';
    if(tot>0)document.getElementById('verifyProgBar').style.width=Math.min(100,Math.round(done*100/tot))+'%';
    if(running){
      document.getElementById('verifyStatusTxt').textContent='核验中：'+done+' / '+tot+'（正常 '+(st.okCount||0)+' · 异常 '+(st.failCount||0)+'）';
      verifyTimer=setTimeout(pollVerify,1200);
    }else if(tot>0){
      document.getElementById('verifyStatusTxt').textContent='上次核验完成：正常 '+(st.okCount||0)+' · 异常 '+(st.failCount||0);
    }
  }catch(e){}
}
async function cleanAction(action){
  const j=await adminApi('clean',{action:action});
  msg(j.ok?(j.message||'清理完成'):(j.error||'清理失败'));
  loadAdminState(false);
}
async function testTmdb(){
  const el=document.getElementById('tmdbRes');el.textContent='正在测试 TMDB 连通性…';
  try{
    const j=await adminApi('tmdb/test',{});
    el.textContent=j.ok?('✓ '+(j.message||'TMDB 连接正常')):('✕ '+(j.error||'测试失败'));
  }catch(e){el.textContent='✕ 请求失败';}
}
function renderOverview(){
  const el=document.getElementById('overviewList');
  if(!adminData)return;
  const subs=Array.isArray(adminData.subs)?adminData.subs:((adminData.subs&&adminData.subs.items)||[]);
  const sObj=adminData.sites||{};
  const sites=Array.isArray(sObj)?sObj:(sObj.items||[]);
  const removed=sObj.removed||adminData.removedSites||[];
  el.innerHTML=''
    +'<div class="item"><div class="item-top"><span class="item-name">订阅源总数</span><span class="tag">'+subs.length+' 个</span></div></div>'
    +'<div class="item"><div class="item-top"><span class="item-name">有效线路数</span><span class="tag ok">'+sites.length+' 条</span></div></div>'
    +'<div class="item"><div class="item-top"><span class="item-name">回收站屏蔽线路</span><span class="tag">'+removed.length+' 条</span></div></div>';
}

async function loadCrash(){try{const r=await fetch('/api/crash');const j=await r.json();document.getElementById('crashBox').textContent=j.report||'暂无崩溃日志记录';}catch(e){document.getElementById('crashBox').textContent='拉取失败';}}
function fallbackCopy(t){const ta=document.createElement('textarea');ta.value=t;ta.setAttribute('readonly','');ta.style.cssText='position:fixed;top:-9999px;left:-9999px;opacity:0';document.body.appendChild(ta);ta.focus();ta.select();try{ta.setSelectionRange(0,t.length);}catch(_){}let ok=false;try{ok=document.execCommand('copy');}catch(_){}document.body.removeChild(ta);msg(ok?'已复制完整脱敏日志':'复制受限，请点右侧「下载 .txt」');}
function copyCrash(){const t=document.getElementById('crashBox').textContent||'';if(!t||t.indexOf('点击「刷新」')===0)return msg('请先点「刷新」获取日志');if(navigator.clipboard&&window.isSecureContext){navigator.clipboard.writeText(t).then(()=>msg('已复制完整脱敏日志'),()=>fallbackCopy(t));}else{fallbackCopy(t);}}

function exitRoute(){
  manualAdminOpen=false;
  dismissedRouteToken=lastRouteToken;
  document.getElementById('routeOverlay').style.display='none';
  document.getElementById('routeFrame').src='about:blank';
  updateSyncBanner();
}
function reopenActiveRoute(){
  if(!lastRouteObj||!lastRouteObj.subUrl)return;
  manualAdminOpen=false;
  dismissedRouteToken='';
  openRouteFrame('同步：'+lastRouteObj.title,lastRouteObj.subUrl);
  updateSyncBanner();
}
function openRouteFrame(title,url){
  document.getElementById('routeTitle').textContent=title||'已同步电视操作页';
  document.getElementById('routeOverlay').style.display='flex';
  document.getElementById('routeFrame').src=url;
}
function openAdmin(tab,title){
  manualAdminOpen=true;
  openRouteFrame(title||'Kino 控制台','/admin?tab='+encodeURIComponent(tab||'sites'));
}
function updateSyncBanner(){
  const b=document.getElementById('syncBanner');
  if(lastRouteObj&&lastRouteObj.subUrl&&dismissedRouteToken===lastRouteObj.token){
    b.style.display='flex';
    document.getElementById('syncBannerTxt').textContent='电视正在显示：'+lastRouteObj.title;
  }else{b.style.display='none';}
}
function sendPrompt(clr){
  const el=document.getElementById('promptInput');
  const v=clr?'':el.value.trim();
  if(!clr&&!v)return msg('请输入内容');
  post('/api/text',{text:v,clear:clr});
  if(clr)el.value='';
}

async function poll(){
  try{
    const r=await fetch('/api/state');const s=await r.json();if(!s.ok)return;
    document.getElementById('connDot').className='dot on';
    document.getElementById('ver').textContent='v'+s.version+' · 在线';
    let h='电视：'+(s.screen||'主页');
    if(s.playingTitle)h+=' ｜ 播放：'+s.playingTitle;
    if(s.focusedInput)h+=' ｜ 输入框就绪';
    document.getElementById('tvState').textContent=h;

    if(s.activeTab&&s.activeTab.token&&s.activeTab.token!==lastTabToken){const firstInit=!lastTabToken;lastTabToken=s.activeTab.token;if(!firstInit&&s.activeTab.tab){go(s.activeTab.tab);if(s.activeTab.tab==='tools')loadCrash();}}
    const ps=document.getElementById('promptSheet'),pi=document.getElementById('promptInput');
    if(s.activePrompt){
      ps.style.display='block';
      document.getElementById('promptTitle').textContent='同步输入：'+s.activePrompt.title;
      pi.placeholder=s.activePrompt.hint||'在此输入或粘贴内容…';
      if(s.activePrompt.token!==lastPromptToken){
        lastPromptToken=s.activePrompt.token;
        if(s.activePrompt.value&&document.activeElement!==pi)pi.value=s.activePrompt.value;
      }
    }else{ps.style.display='none';lastPromptToken='';}

    const ro=document.getElementById('routeOverlay'),rf=document.getElementById('routeFrame');
    if(s.activeRoute&&s.activeRoute.subUrl){
      lastRouteObj=s.activeRoute;
      if(s.activeRoute.token!==lastRouteToken){
        lastRouteToken=s.activeRoute.token;
        dismissedRouteToken='';
        manualAdminOpen=false;
        const tabP=new URLSearchParams(location.search).get('tab');
        const target=s.activeRoute.subUrl+(tabP?((s.activeRoute.subUrl.indexOf('?')>=0?'&':'?')+'tab='+encodeURIComponent(tabP)):'');
        openRouteFrame('同步：'+s.activeRoute.title,target);
      }
      updateSyncBanner();
    }else{
      lastRouteObj=null;
      if(lastRouteToken){
        lastRouteToken='';dismissedRouteToken='';
        if(!manualAdminOpen){ro.style.display='none';rf.src='about:blank';}
      }
      updateSyncBanner();
    }
    const ve=document.getElementById('vodUrl');if(s.vodOrigin&&!ve.value&&document.activeElement!==ve)ve.placeholder=s.vodOrigin;
    const le=document.getElementById('liveUrl');if(s.liveUrl&&!le.value&&document.activeElement!==le)le.placeholder=s.liveUrl;
  }catch(e){
    document.getElementById('connDot').className='dot off';
    document.getElementById('ver').textContent='已断开';
  }
}

(function init(){
  const t=(new URLSearchParams(location.search).get('tab')||'').toLowerCase();
  if(t==='subs'||t==='sources')swTab('sources');
  else if(t==='sites')swTab('sites');
  else if(t==='health'||t==='tools')swTab('tools');
  else if(t==='settings')swTab('settings');
  else if(t==='nav')openAdmin('nav','导航栏自定义');
  poll();
  loadAdminState(false);
  setInterval(poll,1200);
})();
</script>
</body>
</html>"""
}
