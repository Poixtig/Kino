// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.KeyEvent
import android.view.Window
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import com.pilipala.catpaw.CatPawHost
import com.poixtig.kino.core.KinoExecutors
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.LinkedHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Explicit local settings entry; the source owns its login and configuration UI. */
internal object CatPawSettings {
    private const val TV_FOCUS_ASSIST_JS =
        "(function(){try{" +
            "if(!document.getElementById('marco-tv-focus-css')){" +
            "var s=document.createElement('style');s.id='marco-tv-focus-css';" +
            "s.textContent='*:focus{outline:3px solid #ffffff !important;outline-offset:2px !important;box-shadow:0 0 0 5px rgba(10,132,255,0.72) !important;}';" +
            "document.head&&document.head.appendChild(s);}" +
            "document.addEventListener('focusin',function(e){" +
            "if(e&&e.target&&e.target.scrollIntoView){" +
            "e.target.scrollIntoView({block:'center',inline:'nearest'});}},true);" +
            "}catch(_e){}})();"

    @JvmStatic
    fun available(a: MainActivity): Boolean {
        val cfg = a.config ?: return false
        for (site in cfg.sites) {
            if (site.api.startsWith("catpaw://")) return true
        }
        return false
    }

    @JvmStatic
    fun choose(a: MainActivity) {
        val cfg = a.config ?: return
        val bundles = LinkedHashMap<String?, Cms.Site>()
        for (site in cfg.sites) {
            if (site.api.startsWith("catpaw://")) {
                bundles[Uri.parse(site.api).host] = site
            }
        }
        val sites = ArrayList(bundles.values)
        if (sites.isEmpty()) return
        if (sites.size == 1) {
            open(a, sites[0])
            return
        }
        val names = Array(sites.size) { i -> sites[i].name }
        AppDialog.Builder(a)
            .setTitle("选择 CatPaw 订阅")
            .wrapChoices()
            .setItems(names) { _, index -> open(a, sites[index]) }
            .setNegativeButton("取消", null)
            .show()
    }

    @JvmStatic
    fun open(a: MainActivity, site: Cms.Site) {
        a.notice("正在打开 CatPaw 本机配置")
        a.worker.execute {
            try {
                val address = CatPawHost(a).settings(site.api)
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    val dialog: Dialog = TvRemoteDialog(a)
                    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
                    dialog.window?.let { win ->
                        win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                        win.decorView.tag = "app-dialog"
                        if (a.isTvDevice()) {
                            @Suppress("DEPRECATION")
                            win.decorView.systemUiVisibility = 5894
                        }
                    }

                    val page = a.vertical()
                    page.setBackgroundColor(TvV17Theme.BACKGROUND)

                    val web: WebView =
                        try {
                            WebView(a).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.loadWithOverviewMode = true
                                settings.useWideViewPort = true
                                isFocusable = true
                                isFocusableInTouchMode = true
                                webViewClient =
                                    object : WebViewClient() {
                                        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            url: String?
                                        ): Boolean {
                                            val scheme = if (url != null) Uri.parse(url).scheme else null
                                            return scheme != "https" && scheme != "http"
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            super.onPageFinished(view, url)
                                            if (a.isTvDevice() && view != null) {
                                                view.evaluateJavascript(TV_FOCUS_ASSIST_JS, null)
                                            }
                                        }
                                    }
                            }
                        } catch (unavailable: Throwable) {
                            AppLog.w("CatPawSettings", "System WebView unavailable", unavailable)
                            a.notice("当前系统缺少 WebView 组件，无法打开本机网页配置")
                            return@post
                        }

                    val activeRelay = AtomicReference<LanCatPawRelay?>(null)
                    val dialogDismissed = AtomicBoolean(false)

                    val topBar = a.vertical().apply {
                        clipChildren = false
                        clipToPadding = false
                        setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(8f))
                        background = TvV17Surface.panel(TvV17Theme(1f, 1f, a.reduced, false), 0f)
                    }

                    val toolbarScroll = HorizontalScrollView(a).apply {
                        isHorizontalScrollBarEnabled = false
                        clipChildren = false
                        clipToPadding = false
                    }
                    val btnRow = a.row().apply {
                        clipChildren = false
                        clipToPadding = false
                        gravity = Gravity.CENTER_VERTICAL
                    }

                    val backBtn = a.navButton("‹ 返回", "catpaw-settings-back") { dialog.dismiss() }
                    val webBackBtn =
                        a.navButton("网页后退", "catpaw-web-back") {
                            if (web.canGoBack()) web.goBack() else a.toast("当前已是配置首页")
                        }
                    val reloadBtn = a.navButton("刷新", "catpaw-web-reload") { web.reload() }
                    val focusWebBtn = a.navButton("聚焦网页", "catpaw-web-focus") { web.requestFocus() }
                    val phoneAssistBtn =
                        a.navButton("手机扫码代配", "catpaw-phone-assist") {
                            openLanPhoneAssist(a, site, activeRelay, dialogDismissed)
                        }

                    val barBtns = arrayOf(backBtn, webBackBtn, reloadBtn, focusWebBtn, phoneAssistBtn)
                    for (i in barBtns.indices) {
                        val b = barBtns[i]
                        b.textSize = 14f
                        b.setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(6f))
                        val blp = LinearLayout.LayoutParams(-2, a.dp(36f))
                        if (i + 1 < barBtns.size) blp.rightMargin = a.dp(8f)
                        btnRow.addView(b, blp)
                    }
                    toolbarScroll.addView(btnRow)
                    topBar.addView(toolbarScroll, LinearLayout.LayoutParams(-1, -2))

                    if (a.isTvDevice()) {
                        val guide =
                            a.text(
                                "遥控提示：按「聚焦网页」后用方向键切换网页控件，按「菜单键」跳回顶栏，复杂表单推荐点击「手机扫码代配」。",
                                11.5f,
                                TvV17Theme.MUTED
                            )
                        guide.setPadding(a.dp(2f), a.dp(6f), a.dp(2f), 0)
                        topBar.addView(guide, LinearLayout.LayoutParams(-1, -2))
                    }
                    page.addView(topBar, LinearLayout.LayoutParams(-1, -2))
                    page.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))

                    dialog.setOnKeyListener { _, keyCode, event ->
                        if (event == null || event.action != KeyEvent.ACTION_UP) {
                            return@setOnKeyListener false
                        }
                        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) {
                            web.goBack()
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_MENU) {
                            backBtn.requestFocus()
                            return@setOnKeyListener true
                        }
                        false
                    }
                    val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dialog, null, null)
                    dialog.setContentView(page)
                    dialog.setOnDismissListener {
                        dialogDismissed.set(true)
                        activeRelay.getAndSet(null)?.close()
                        web.stopLoading()
                        web.destroy()
                        TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, false)
                    }
                    dialog.show()
                    dialog.window?.setLayout(-1, -1)
                    web.loadUrl(address)
                    if (a.isTvDevice()) {
                        backBtn.post { backBtn.requestFocus() }
                    }
                }
            } catch (_: Exception) {
                a.ui.post { a.notice("无法打开本机配置，请确认 CatPaw 订阅已成功导入") }
            }
        }
    }

    private fun openLanPhoneAssist(
        a: MainActivity,
        site: Cms.Site,
        activeRelayHolder: AtomicReference<LanCatPawRelay?>,
        parentDismissed: AtomicBoolean
    ) {
        a.toast("正在准备手机局域网代配通道…")
        a.worker.execute {
            try {
                if (parentDismissed.get()) return@execute
                val lanIp = PhoneConfigDialog.lanAddress()
                val localAuthUrl = CatPawHost(a).settings(site.api)
                val uri = Uri.parse(localAuthUrl)
                val targetPort = uri.port
                val path = uri.encodedPath
                if (targetPort <= 0 || path.isNullOrEmpty()) {
                    throw IOException("Invalid CatPaw local URL")
                }
                val query = uri.encodedQuery
                val targetPath = if (!query.isNullOrEmpty()) "$path?$query" else path
                val relay = LanCatPawRelay(lanIp, targetPort)
                if (parentDismissed.get()) {
                    relay.close()
                    return@execute
                }
                activeRelayHolder.getAndSet(relay)?.close()
                val lanUrl = "http://$lanIp:${relay.port}$targetPath"
                a.ui.post {
                    if (parentDismissed.get()) {
                        relay.close()
                        activeRelayHolder.compareAndSet(relay, null)
                        return@post
                    }
                    showLanAssistDialog(a, lanUrl, relay, activeRelayHolder)
                }
            } catch (_: Throwable) {
                a.ui.post { showOfflineAssistGuide(a) }
            }
        }
    }

    private fun showLanAssistDialog(
        a: MainActivity,
        lanUrl: String,
        relay: LanCatPawRelay,
        activeRelayHolder: AtomicReference<LanCatPawRelay?>
    ) {
        if (a.isFinishing || a.isDestroyed) {
            relay.close()
            activeRelayHolder.compareAndSet(relay, null)
            return
        }
        val box = a.vertical()
        box.gravity = Gravity.CENTER_HORIZONTAL
        val tip =
            a.text(
                "1. 确保手机与电视连接同一 Wi-Fi / 局域网\n2. 手机浏览器扫码或访问下方地址完成 CatPaw 配置\n3. 提交后电视端关闭本窗口即可生效：",
                13f,
                0xffd8e0ea.toInt()
            )
        tip.setLineSpacing(a.dp(3f).toFloat(), 1f)
        tip.setPadding(0, 0, 0, a.dp(10f))
        box.addView(tip, LinearLayout.LayoutParams(-1, -2))

        val sz = a.dp(156f)
        val iv = ImageView(a)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val frame = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = a.dp(12f).toFloat()
        }
        iv.background = frame
        val pad = a.dp(8f)
        iv.setPadding(pad, pad, pad, pad)
        try {
            val bmp = TvQrInputHelper.renderQrBitmap(lanUrl, sz)
            if (bmp != null) iv.setImageBitmap(bmp)
        } catch (_: Exception) {
        }
        box.addView(iv, LinearLayout.LayoutParams(sz + pad * 2, sz + pad * 2))

        val urlView = a.text(lanUrl, 12f, 0xffe6e8ec.toInt())
        urlView.gravity = Gravity.CENTER
        urlView.setPadding(0, a.dp(8f), 0, 0)
        box.addView(urlView, LinearLayout.LayoutParams(-1, -2))

        val dlg =
            AppDialog.Builder(a)
                .setTitle("CatPaw 手机扫码代配")
                .setView(box)
                .setNegativeButton("关闭代配", null)
                .create()
        dlg.setOnDismissListener {
            relay.close()
            activeRelayHolder.compareAndSet(relay, null)
        }
        dlg.show()
    }

    private fun showOfflineAssistGuide(a: MainActivity) {
        if (a.isFinishing || a.isDestroyed) return
        AppDialog.Builder(a)
            .setTitle("局域网手机代配指引")
            .setMessage(
                "暂未检测到可用局域网 IP。\n\n" +
                    "1. 请先确认电视已连接家庭 Wi-Fi 或有线局域网。\n" +
                    "2. 您仍可点击顶栏「聚焦网页」直接用电视遥控器方向键操作 CatPaw 页面。\n" +
                    "3. 若需批量填写复杂表单，连网后点击「手机扫码代配」即可在手机浏览器中完成。"
            )
            .setNegativeButton("知道了", null)
            .show()
    }

    /**
     * Bounded site-local HTTP relay forwarding LAN phone requests to CatPawHost's 127.0.0.1 server
     * while rewriting Host/Origin headers to satisfy host.cjs local-only checks.
     */
    class LanCatPawRelay @Throws(IOException::class) constructor(
        @JvmField val lanIp: String,
        @JvmField val targetPort: Int
    ) : Closeable {
        @JvmField val port: Int
        private val serverSocket: ServerSocket
        private val clientPool: ExecutorService
        @Volatile private var closed: Boolean = false

        init {
            val srv = ServerSocket(0, 16, InetAddress.getByName(lanIp))
            var pool: ExecutorService? = null
            try {
                pool = KinoExecutors.newBoundedPool("catpaw-lan-req", 4, 30L)
                serverSocket = srv
                clientPool = pool
                port = srv.localPort
                val acceptThread = Thread({ acceptLoop() }, "catpaw-lan-relay-$port")
                acceptThread.isDaemon = true
                acceptThread.start()
            } catch (t: Throwable) {
                closed = true
                safeClose(srv)
                pool?.shutdownNow()
                throw t
            }
        }

        private fun acceptLoop() {
            while (!closed) {
                try {
                    val client = serverSocket.accept()
                    val remote = client.inetAddress
                    if (remote == null || (!remote.isSiteLocalAddress && !remote.isLoopbackAddress)) {
                        safeClose(client)
                        continue
                    }
                    try {
                        clientPool.execute { handleClient(client) }
                    } catch (_: Throwable) {
                        safeClose(client)
                    }
                } catch (_: IOException) {
                    if (closed) break
                }
            }
        }

        private fun handleClient(client: Socket) {
            var upstream: Socket? = null
            try {
                client.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(client.getInputStream())
                val reqBytes = readHttpRequest(input)
                if (reqBytes == null || reqBytes.isEmpty()) {
                    return
                }
                if (!isAllowedRelayHost(reqBytes, lanIp, port) ||
                    !KinoCatPawRelayHttpSupport.isAllowedRelayOrigin(reqBytes, lanIp, port)
                ) {
                    val cliOut = client.getOutputStream()
                    cliOut.write(
                        ("HTTP/1.1 403 Forbidden\r\n" +
                            "Content-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: 9\r\n" +
                            "Connection: close\r\n\r\n" +
                            "Forbidden").toByteArray(StandardCharsets.ISO_8859_1)
                    )
                    cliOut.flush()
                    return
                }
                val rewrittenReq =
                    rewriteRequestHeaders(
                        reqBytes,
                        "127.0.0.1:$targetPort",
                        "http://127.0.0.1:$targetPort"
                    )

                upstream = Socket("127.0.0.1", targetPort)
                upstream.soTimeout = SOCKET_TIMEOUT_MS
                val upOut = upstream.getOutputStream()
                upOut.write(rewrittenReq)
                upOut.flush()

                val rawResp =
                    KinoCatPawRelayHttpSupport.readAllBoundedOrNull(upstream.getInputStream(), 512 * 1024)
                val cliOut = client.getOutputStream()
                if (rawResp == null) {
                    cliOut.write(
                        ("HTTP/1.1 502 Bad Gateway\r\n" +
                            "Content-Type: text/plain; charset=utf-8\r\n" +
                            "Content-Length: 18\r\n" +
                            "Connection: close\r\n\r\n" +
                            "Response too large").toByteArray(StandardCharsets.ISO_8859_1)
                    )
                    cliOut.flush()
                    return
                }
                val finalResp =
                    rewriteResponseHost(rawResp, "127.0.0.1:$targetPort", "$lanIp:$port")
                cliOut.write(finalResp)
                cliOut.flush()
            } catch (_: Throwable) {
            } finally {
                safeClose(upstream)
                safeClose(client)
            }
        }

        override fun close() {
            closed = true
            safeClose(serverSocket)
            clientPool.shutdownNow()
        }

        companion object {
            private const val SOCKET_TIMEOUT_MS = 10000

            @Throws(IOException::class)
            private fun readHttpRequest(input: InputStream): ByteArray? {
                return KinoCatPawRelayHttpSupport.readHttpRequest(input)
            }

            @JvmStatic
            fun isAllowedRelayHost(rawReq: ByteArray, lanIp: String, relayPort: Int): Boolean {
                return KinoCatPawRelayHttpSupport.isAllowedRelayHost(rawReq, lanIp, relayPort)
            }

            @JvmStatic
            fun rewriteRequestHeaders(
                raw: ByteArray,
                targetHost: String,
                targetOrigin: String
            ): ByteArray {
                return KinoCatPawRelayHttpSupport.rewriteRequestHeaders(raw, targetHost, targetOrigin)
            }

            @JvmStatic
            fun rewriteResponseHost(
                rawResp: ByteArray,
                localHostPort: String,
                lanHostPort: String
            ): ByteArray {
                return KinoCatPawRelayHttpSupport.rewriteResponseHost(
                    rawResp,
                    localHostPort,
                    lanHostPort
                )
            }

            @Throws(IOException::class)
            private fun readAllBounded(input: InputStream, maxBytes: Int): ByteArray {
                return KinoCatPawRelayHttpSupport.readAllBounded(input, maxBytes)
            }

            private fun safeClose(c: Closeable?) {
                KinoCatPawRelayHttpSupport.safeClose(c)
            }
        }
    }
}
