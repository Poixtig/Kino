// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Activity
import com.poixtig.kino.core.KinoAppHost

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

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
    private const val MAX_EXPORT_SLOTS = 8
    private const val PAIR_TOKEN_TTL_SEC = 24L * 3600L
    private const val PAIR_COOKIE_NAME = "kino_pair"
    private const val IDLE_AUTO_STOP_MS = 15L * 60L * 1000L
    private const val ACCEPT_POLL_TIMEOUT_MS = 60_000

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

    @Volatile
    private var cachedCompanionHtml: ByteArray? = null

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var lastClientConnectedAtMs: Long = 0L

    @Volatile
    private var startedAtMs: Long = 0L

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

    internal class ActivePrompt(
        val token: String,
        val title: String,
        val hint: String,
        val initialValue: String,
        val handler: PromptHandler,
    )

    @Volatile
    private var activePrompt: ActivePrompt? = null

    internal class ActiveRoute(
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

    private val routePortMap = ConcurrentHashMap<String, Int>()

    private class ExportPayload(
        val html: String,
        val text: String,
        val filename: String,
        val createdAtMs: Long,
    )

    private val exportPayloads = ConcurrentHashMap<String, ExportPayload>()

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
        val safeFilename = KinoCompanionApiHandlers.sanitizeDownloadFilename(downloadFilename)
        val safeBodyText =
            if (bodyText.length > 1024 * 1024) {
                bodyText.substring(0, 1024 * 1024) + "\n\n[内容过长，已截断]"
            } else {
                bodyText
            }
        val html = KinoCompanionApiHandlers.buildExportHtml(
            activityRef?.get(), pageHeading, subtitle, safeBodyText, dlHref, gh
        )
        val nowMs = System.currentTimeMillis()
        val it = exportPayloads.entries.iterator()
        while (it.hasNext()) {
            if (nowMs - it.next().value.createdAtMs > 30L * 60L * 1000L) it.remove()
        }
        if (exportPayloads.size >= MAX_EXPORT_SLOTS && !exportPayloads.containsKey(cleanSlot)) {
            val oldestKey = exportPayloads.entries.minByOrNull { it.value.createdAtMs }?.key
            if (oldestKey != null) exportPayloads.remove(oldestKey)
        }
        exportPayloads[cleanSlot] = ExportPayload(html, safeBodyText, safeFilename, nowMs)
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
            if (cur.targetPort > 0) routePortMap.remove(cur.route, cur.targetPort)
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
            } catch (e: Exception) {
                AppLog.w("KinoCompanion", "Failed to load assets/companion.html: ${e.message}")
            }
        }
        return "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><body style='background:#08090D;color:#f5f7fa;font-family:sans-serif;padding:24px'><h3>伴侣页资源未就绪</h3></body></html>"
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

    private fun tryBindPort(wildcardAddr: InetAddress, port: Int): ServerSocket? {
        var candidate: ServerSocket? = null
        return try {
            candidate = ServerSocket().apply {
                reuseAddress = true
                try {
                    bind(InetSocketAddress(port), 16)
                } catch (_: IOException) {
                    bind(InetSocketAddress(wildcardAddr, port), 16)
                }
            }
            candidate
        } catch (_: IOException) {
            try { candidate?.close() } catch (_: IOException) {}
            null
        } catch (_: RuntimeException) {
            try { candidate?.close() } catch (_: IOException) {}
            null
        }
    }

    @JvmStatic
    fun start(activity: Activity) {
        (activity as? MainActivity)?.let { start(it) }
    }

    @JvmStatic
    @Synchronized
    fun start(activity: MainActivity) {
        if (activity.privateMode) {
            stop()
            return
        }
        activityRef = WeakReference(activity)
        val existingSocket = serverSocket
        if (running && existingSocket != null && !existingSocket.isClosed) {
            startedAtMs = System.currentTimeMillis()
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
            val candidate = tryBindPort(wildcardAddr, port)
            if (candidate != null) {
                bound = candidate
                boundPort = candidate.localPort
                break
            }
        }
        if (bound == null) {
            val candidate = tryBindPort(wildcardAddr, 0)
            if (candidate != null) {
                bound = candidate
                boundPort = candidate.localPort
            }
        }
        if (bound == null || boundPort <= 0) {
            AppLog.w("KinoCompanion", "Unable to bind persistent companion 0.0.0.0:$BASE_PORT..$MAX_PORT")
            return
        }
        try { bound.soTimeout = ACCEPT_POLL_TIMEOUT_MS } catch (_: IOException) {}
        startedAtMs = System.currentTimeMillis()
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
    fun stopIfOwner(owner: MainActivity) {
        val current = activityRef?.get()
        if (current != null && current !== owner) return
        stop()
    }

    @JvmStatic
    @Synchronized
    fun stop() {
        running = false
        pairToken = ""
        pairTokenExpiresAtMs = 0L
        activityRef = null
        cachedAdminHost = null
        cachedAdminDelegate = null
        activePrompt = null
        activeRoute = null
        activeTabToken = ""
        activeTabName = ""
        routePortMap.clear()
        exportPayloads.clear()
        val ss = serverSocket
        serverSocket = null
        boundPort = 0
        val session = lanSession
        lanSession = null
        if (session != null) {
            try { session.close() } catch (_: Exception) {}
        }
        if (ss != null) {
            try { ss.close() } catch (_: IOException) {}
        }
    }

    @JvmStatic
    fun findLanIpv4(): String = KinoCompanionHttpSupport.findLanIpv4(activityRef?.get())

    @JvmStatic
    fun lastClientConnectedAt(): Long = lastClientConnectedAtMs

    @JvmStatic
    fun allLanUrls(initialTab: String? = null): List<String> {
        val port = listeningPort()
        if (port <= 0) return emptyList()
        val ips = KinoCompanionHttpSupport.findLanIpv4Candidates(activityRef?.get()).toMutableList()
        val fallback = TvLanConfigBridge.findSiteLocalIpv4()
        if (!fallback.isNullOrBlank() && !ips.contains(fallback)) ips.add(fallback)
        val tok = pairToken
        val cleanTab = initialTab?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return ips.map { ip ->
            val base = if (tok.isNotEmpty()) "http://$ip:$port/?pair=$tok" else "http://$ip:$port/"
            if (cleanTab.isNotEmpty()) appendQueryParam(base, "tab", cleanTab) else base
        }
    }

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
    fun showQrDialog(a: KinoAppHost) {
        showQrDialog(a, null)
    }

    @JvmStatic
    fun showQrDialog(a: KinoAppHost, initialTab: String?) {
        if (a.isPrivateMode) {
            a.showToast("隐私模式已开启，手机伴侣服务已暂停")
            return
        }
        start(a.asActivity())
        val baseUrl = currentUrl()
        val cleanTab = initialTab?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleanTab.isNotEmpty()) {
            activeTabName = cleanTab
            activeTabToken = System.currentTimeMillis().toString()
        }
        val url = if (baseUrl.isNotEmpty() && cleanTab.isNotEmpty()) {
            appendQueryParam(baseUrl, "tab", cleanTab)
        } else {
            baseUrl
        }
        val urls = allLanUrls(cleanTab).ifEmpty { if (url.isNotEmpty()) listOf(url) else emptyList() }
        KinoCompanionQrDialog.show(a, urls)
    }

    private fun maybeAutoStopWhenIdle() {
        if (!running) return
        if (activePrompt != null || activeRoute != null) return
        val a = activityRef?.get()
        val keepAlive = a != null && !a.isFinishing && !a.isDestroyed &&
            runCatching { a.prefs.getBoolean(Prefs.COMPANION_AUTO_START, false) }.getOrDefault(false)
        if (keepAlive) return
        val lastActive = maxOf(startedAtMs, lastClientConnectedAtMs)
        if (lastActive > 0L && System.currentTimeMillis() - lastActive >= IDLE_AUTO_STOP_MS) {
            AppLog.i("KinoCompanion", "Companion server idle for 15m; stopping automatically")
            stop()
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running && !ss.isClosed) {
            val client = try {
                ss.accept()
            } catch (_: java.net.SocketTimeoutException) {
                if (!running || ss.isClosed) break
                maybeAutoStopWhenIdle()
                continue
            } catch (_: IOException) {
                if (!running || ss.isClosed) break
                continue
            } catch (_: RuntimeException) {
                if (!running || ss.isClosed) break
                continue
            }
            val s = lanSession
            if (s != null && !s.isClosed()) {
                try {
                    s.execute(Runnable { handleClient(client) })
                } catch (_: Exception) {
                    try { client.close() } catch (_: IOException) {}
                }
            } else {
                try { client.close() } catch (_: IOException) {}
            }
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            try { socket.tcpNoDelay = true } catch (_: IOException) {}
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            if (!ConfigTransferServer.isAllowedLanPeer(socket.inetAddress)) {
                writeJson(output, 403, JSONObject().put("ok", false).put("error", "lan_only"))
                return
            }
            val req = readHttpRequest(input) ?: return
            if (req.unsupportedTransferEncoding) {
                writeJson(output, 415, JSONObject().put("ok", false).put("error", "unsupported_transfer_encoding"))
                return
            }
            if (req.bodyTooLarge) {
                writeJson(output, 413, JSONObject().put("ok", false).put("error", "上传内容超过大小限制（单次最大 32 MB）"))
                return
            }
            if (req.method == "OPTIONS") {
                writeResponse(output, 403, "text/plain; charset=utf-8", ByteArray(0))
                return
            }
            if (!isAllowedHostAndOrigin(socket, req)) {
                if (req.path.startsWith("/api/") || req.path.startsWith("/admin/api/")) {
                    writeJson(output, 403, JSONObject().put("ok", false).put("error", "forbidden_origin"))
                } else {
                    val denied = "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#09090b;color:#f5f5f7;font-family:-apple-system,sans-serif;padding:32px;text-align:center'><h3>请使用电视上的最新二维码访问</h3><p style='color:#a1a1aa;font-size:14px'>检测到局域网访问地址不匹配，请确认手机与电视在同一 Wi-Fi / 路由器下并重新扫码。</p></body></html>"
                    writeResponse(output, 403, "text/html; charset=utf-8", denied.toByteArray(StandardCharsets.UTF_8))
                }
                return
            }
            if (!isAuthorizedRequest(req)) {
                if (req.path.startsWith("/api/") || req.path.startsWith("/admin/api/")) {
                    writeJson(output, 401, JSONObject().put("ok", false).put("error", "pair_required"))
                } else {
                    val denied = "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#08090D;color:#f5f7fa;font-family:-apple-system,sans-serif;padding:32px;text-align:center'><h3>需要重新配对</h3><p style='color:#a1a1aa;font-size:14px'>请在电视端打开「全局手机伴侣」重新扫码访问。</p></body></html>"
                    writeResponse(output, 401, "text/html; charset=utf-8", denied.toByteArray(StandardCharsets.UTF_8))
                }
                return
            }
            lastClientConnectedAtMs = System.currentTimeMillis()
            val setPairCookie = if (constantTimeEquals(req.queryPair, pairToken)) pairCookieHeader() else ""
            dispatchAuthorizedRequest(output, req, setPairCookie)
        } catch (e: Exception) {
            AppLog.w("KinoCompanion", "handleClient error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            try {
                try { socket.shutdownOutput() } catch (_: IOException) {}
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun dispatchAuthorizedRequest(
        output: OutputStream,
        req: KinoCompanionHttpSupport.HttpRequest,
        setPairCookie: String,
    ) {
        val a = activityRef?.get()
        when {
            req.method == "HEAD" && (req.path == "/" || req.path == "/index.html") ->
                writeResponse(output, 200, "text/html; charset=utf-8", ByteArray(0), setPairCookie)
            req.method == "GET" && (req.path == "/" || req.path == "/index.html") ->
                writeResponse(output, 200, "text/html; charset=utf-8", loadCompanionHtmlBytes(), setPairCookie)
            req.method == "GET" && req.path == "/api/state" ->
                writeJson(
                    output,
                    200,
                    KinoCompanionApiHandlers.buildStateJson(
                        a, listeningPort(), activePrompt, activeTabToken, activeTabName, activeRoute
                    ),
                )
            req.method == "GET" && req.path == "/api/crash" -> {
                val rawMode = extractQueryParam(req.rawPath, "raw") == "1"
                val includeDevice = extractQueryParam(req.rawPath, "device") != "0"
                writeJson(output, 200, KinoCompanionApiHandlers.buildCrashJson(a, rawMode, includeDevice))
            }
            (req.method == "GET" || req.method == "HEAD") && req.path == "/api/crash/download" -> {
                val rawMode = extractQueryParam(req.rawPath, "raw") == "1"
                val includeDevice = extractQueryParam(req.rawPath, "device") != "0"
                val txt = KinoCompanionApiHandlers.buildFullLogText(a, rawMode, includeDevice)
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
                val nowMs = System.currentTimeMillis()
                if (rest.endsWith("/download")) {
                    val slot = rest.removeSuffix("/download").trim('/')
                    val payload = exportPayloads[slot]?.takeIf { nowMs - it.createdAtMs <= 30L * 60L * 1000L }
                    if (payload == null) exportPayloads.remove(slot)
                    if (payload != null) {
                        if (req.method == "HEAD") {
                            writeResponse(output, 200, "text/plain; charset=utf-8", ByteArray(0))
                        } else {
                            val safeName = KinoCompanionApiHandlers.sanitizeDownloadFilename(payload.filename)
                            KinoLanServerRuntime.writeResponse(
                                output,
                                200,
                                "text/plain; charset=utf-8",
                                payload.text,
                                "Content-Disposition: attachment; filename=\"$safeName\"\r\n",
                            )
                        }
                    } else {
                        writeResponse(output, 404, "text/plain; charset=utf-8", "日志已过期，请在电视上重新点击扫码导出".toByteArray(StandardCharsets.UTF_8))
                    }
                } else {
                    val slot = rest.trim('/')
                    val payload = exportPayloads[slot]?.takeIf { nowMs - it.createdAtMs <= 30L * 60L * 1000L }
                    if (payload == null) exportPayloads.remove(slot)
                    if (payload != null) {
                        val bytes = if (req.method == "HEAD") ByteArray(0) else payload.html.toByteArray(StandardCharsets.UTF_8)
                        writeResponse(output, 200, "text/html; charset=utf-8", bytes)
                    } else {
                        writeResponse(output, 404, "text/plain; charset=utf-8", "日志已过期，请在电视上重新点击扫码导出".toByteArray(StandardCharsets.UTF_8))
                    }
                }
            }
            req.method == "POST" && req.path == "/api/search" ->
                writeJson(output, 200, KinoCompanionApiHandlers.handleSearchPost(a, req.body))
            req.method == "POST" && req.path == "/api/text" ->
                writeJson(output, 200, KinoCompanionApiHandlers.handleTextPost(a, activePrompt, req.body))
            req.method == "POST" && req.path == "/api/key" ->
                writeJson(output, 200, KinoCompanionApiHandlers.handleKeyPost(a, req.body))
            req.method == "POST" && req.path == "/api/config" -> {
                if (a != null && a.privateMode) {
                    writeJson(output, 403, JSONObject().put("ok", false).put("error", "private_mode_locked"))
                } else {
                    writeJson(output, 200, KinoCompanionApiHandlers.handleConfigPost(a, req.body))
                }
            }
            req.method == "POST" && req.path == "/api/live" ->
                writeJson(output, 200, KinoCompanionApiHandlers.handleLivePost(a, req.body))
            req.method == "POST" && req.path == "/api/upload-files" -> {
                when {
                    a == null || a.isFinishing || a.isDestroyed ->
                        writeResponse(output, 503, "text/plain; charset=utf-8", "电视端未就绪，请先打开应用".toByteArray(StandardCharsets.UTF_8))
                    a.privateMode ->
                        writeResponse(output, 403, "text/plain; charset=utf-8", "隐私模式已开启，已暂停局域网导入".toByteArray(StandardCharsets.UTF_8))
                    else -> {
                        val res = KinoCompanionApiHandlers.handleFilesUpload(a, req.contentType, req.bodyBytes)
                        writeResponse(output, res.first, "text/plain; charset=utf-8", res.second.toByteArray(StandardCharsets.UTF_8))
                    }
                }
            }
            req.method == "GET" && (req.path == "/admin" || req.path == "/admin/") -> {
                if (a != null && a.privateMode) {
                    val locked = "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#0b0e14;color:#e5e7eb;font-family:-apple-system,sans-serif;padding:32px;text-align:center'><h3>隐私模式已开启</h3><p style='color:#9ca3af;font-size:14px'>为保护隐私，局域网全能控制台已暂停访问。请先在电视端退出隐私模式。</p></body></html>"
                    writeResponse(output, 403, "text/html; charset=utf-8", locked.toByteArray(StandardCharsets.UTF_8))
                } else {
                    val html = TvRemoteConfigServer.buildConsoleHtml("/admin")
                    writeResponse(output, 200, "text/html; charset=utf-8", html.toByteArray(StandardCharsets.UTF_8), setPairCookie)
                }
            }
            req.path.startsWith("/admin/api/") -> {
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
                if (a != null && a.privateMode) {
                    writeJson(output, 403, JSONObject().put("ok", false).put("error", "private_mode_locked"))
                    return
                }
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
                if (a != null && a.privateMode) {
                    writeJson(output, 403, JSONObject().put("ok", false).put("error", "private_mode_locked"))
                    return
                }
                val curRoute = activeRoute
                if (curRoute != null && curRoute.targetPort > 0) {
                    proxyToLocalServer(output, curRoute.targetPort, req.method, req.rawPath, req.contentType, req.bodyBytes)
                } else {
                    writeJson(output, 404, JSONObject().put("ok", false).put("error", "not_found"))
                }
            }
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
