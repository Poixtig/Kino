// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.live.KinoLiveDrawerChannelUiSupport

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-player translucent 3-column Live TV channel drawer invoked via `OK` / `DPAD_LEFT`
 * (or playback toolbar channel button) without interrupting live playback. Supports instant one-key
 * favorites, live DPAD `UP/DOWN` channel reordering, inline EPG progress bars, and LAN phone
 * QR channel drag-and-drop ordering via [LiveOrderServer].
 */
class TvLiveChannelDrawer private constructor() {
    class LiveOrderServer @Throws(IOException::class) constructor(
        lanHost: String?,
        groupName: String?,
        channels: List<LiveCatalog.Channel>?,
        defaultChannels: List<LiveCatalog.Channel>?,
        private val listener: Listener?,
    ) : Closeable {
        interface Listener {
            fun onOrderSaved(orderedKeys: List<String>)

            fun onOrderReset()
        }

        private val socket: ServerSocket
        private val host: String = if (lanHost.isNullOrBlank()) "127.0.0.1" else lanHost.trim()
        private val port: Int
        private val token: String
        private val expiresAtNanos: Long
        private val groupName: String = groupName ?: ""
        private val defaultKeys: MutableList<String>
        private val defaultNames: MutableList<String>
        private val currentKeys: MutableList<String>
        private val currentNames: MutableList<String>
        private val workers: KinoLanServerRuntime.Session

        @Volatile
        private var closed: Boolean = false

        @Throws(IOException::class)
        constructor(
            lanHost: String?,
            groupName: String?,
            channels: List<LiveCatalog.Channel>?,
            listener: Listener?,
        ) : this(lanHost, groupName, channels, channels, listener)

        init {
            this.currentKeys = ArrayList(LivePreferences.assignGroupChannelKeys(channels))
            this.currentNames = ArrayList(channels?.size ?: 0)
            if (channels != null) {
                for (ch in channels) {
                    this.currentNames.add(ch?.name ?: "")
                }
            }
            val defSrc = if (!defaultChannels.isNullOrEmpty()) defaultChannels else channels
            this.defaultKeys = ArrayList(LivePreferences.assignGroupChannelKeys(defSrc))
            this.defaultNames = ArrayList(defSrc?.size ?: 0)
            if (defSrc != null) {
                for (ch in defSrc) {
                    this.defaultNames.add(ch?.name ?: "")
                }
            }
            val rawToken = ByteArray(16)
            SecureRandom().nextBytes(rawToken)
            val tok = StringBuilder(32)
            for (b in rawToken) {
                val u = b.toInt() and 0xff
                tok.append(HEX_CHARS[u ushr 4])
                tok.append(HEX_CHARS[u and 0x0f])
            }
            this.token = tok.toString()
            this.expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)
            this.socket = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
            this.port = this.socket.localPort
            this.workers = KinoLanServerRuntime.openSession("kino-live-order-http", 3, 0)
            val accept =
                Thread(
                    {
                        while (!closed) {
                            try {
                                val client = socket.accept()
                                try {
                                    workers.execute { handle(client) }
                                } catch (_: RejectedExecutionException) {
                                    try {
                                        client.close()
                                    } catch (_: IOException) {
                                    }
                                }
                            } catch (_: IOException) {
                                break
                            }
                        }
                    },
                    "live-order-accept",
                )
            accept.isDaemon = true
            accept.start()
        }

        fun url(): String = "http://$host:$port/live-order/$token"

        fun port(): Int = port

        private fun handle(client: Socket) {
            try {
                client.use { s ->
                    s.soTimeout = 8000
                    if (!ConfigTransferServer.isAllowedLanPeer(s.inetAddress)) {
                        writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}")
                        return
                    }
                    val input = s.getInputStream()
                    val out = s.getOutputStream()
                    val reqLine = ConfigTransferServer.line(input, 2048)
                    if (reqLine.isNullOrEmpty()) return
                    val parts = reqLine.split(' ')
                    if (parts.size < 2) {
                        writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}")
                        return
                    }
                    val method = parts[0].trim()
                    var path = parts[1].trim()
                    val q = path.indexOf('?')
                    if (q >= 0) path = path.substring(0, q)

                    val headers = HashMap<String, String>()
                    for (i in 0 until 48) {
                        val h = ConfigTransferServer.line(input, 4096)
                        if (h.isNullOrEmpty()) break
                        val colon = h.indexOf(':')
                        if (colon > 0) {
                            headers[h.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                                h.substring(colon + 1).trim()
                        }
                    }
                    if (System.nanoTime() > expiresAtNanos) {
                        writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}")
                        return
                    }
                    val expectedHost = "$host:$port"
                    val reqHost = headers["host"]
                    if (reqHost != null &&
                        !reqHost.equals(expectedHost, ignoreCase = true) &&
                        !reqHost.equals("127.0.0.1:$port", ignoreCase = true) &&
                        !reqHost.equals("localhost:$port", ignoreCase = true)
                    ) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"host_mismatch\"}")
                        return
                    }

                    val base = "/live-order/$token"
                    if (method == "GET" && path == base) {
                        writeHtml(out, 200, buildEditorHtml(base))
                        return
                    }
                    if (method == "POST" && (path == "$base/save" || path == "$base/reset")) {
                        val secFetch = headers["sec-fetch-site"]
                        if (secFetch != null &&
                            !secFetch.equals("same-origin", ignoreCase = true) &&
                            !secFetch.equals("none", ignoreCase = true)
                        ) {
                            writeJson(out, 403, "{\"ok\":false,\"error\":\"cross_site\"}")
                            return
                        }
                        val origin = headers["origin"]
                        if (origin != null &&
                            !origin.equals("http://$expectedHost", ignoreCase = true) &&
                            !origin.equals("http://127.0.0.1:$port", ignoreCase = true) &&
                            !origin.equals("http://localhost:$port", ignoreCase = true)
                        ) {
                            writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_mismatch\"}")
                            return
                        }
                        val len =
                            try {
                                headers["content-length"]?.trim()?.toInt() ?: 0
                            } catch (_: NumberFormatException) {
                                writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}")
                                return
                            }
                        if (len < 0 || len > MAX_BODY) {
                            writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}")
                            return
                        }
                        val body = readExact(input, len)
                        if (path == "$base/reset") {
                            val resetItems: JSONArray
                            synchronized(this) {
                                currentKeys.clear()
                                currentKeys.addAll(defaultKeys)
                                currentNames.clear()
                                currentNames.addAll(defaultNames)
                                resetItems = buildItemsArray(currentKeys, currentNames)
                                listener?.onOrderReset()
                            }
                            val resp = JSONObject()
                            try {
                                resp.put("ok", true)
                                resp.put("items", resetItems)
                            } catch (_: Exception) {
                            }
                            writeJson(out, 200, resp.toString())
                            return
                        }
                        try {
                            val obj = JSONObject(body)
                            val arr = obj.optJSONArray("keys")
                            val keys = ArrayList<String>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val k = arr.optString(i, "").trim()
                                    if (k.isNotEmpty()) keys.add(k)
                                }
                            }
                            if (keys.isEmpty()) {
                                writeJson(out, 400, "{\"ok\":false,\"error\":\"empty keys\"}")
                                return
                            }
                            var saved = false
                            synchronized(this) {
                                val remaining = LinkedHashMap<String, String>()
                                for (i in currentKeys.indices) {
                                    remaining[currentKeys[i]] =
                                        if (i < currentNames.size) currentNames[i] else ""
                                }
                                val nextKeys = ArrayList<String>()
                                val nextNames = ArrayList<String>()
                                var matchedAny = false
                                for (k in keys) {
                                    val nm = remaining.remove(k)
                                    if (nm != null) {
                                        matchedAny = true
                                        nextKeys.add(k)
                                        nextNames.add(nm)
                                    }
                                }
                                if (matchedAny) {
                                    for ((rk, rv) in remaining) {
                                        nextKeys.add(rk)
                                        nextNames.add(rv)
                                    }
                                    if (nextKeys.isNotEmpty()) {
                                        currentKeys.clear()
                                        currentKeys.addAll(nextKeys)
                                        currentNames.clear()
                                        currentNames.addAll(nextNames)
                                        listener?.onOrderSaved(ArrayList(nextKeys))
                                        saved = true
                                    }
                                }
                            }
                            if (!saved) {
                                writeJson(out, 400, "{\"ok\":false,\"error\":\"invalid_keys\"}")
                                return
                            }
                            writeJson(out, 200, "{\"ok\":true}")
                        } catch (_: Exception) {
                            writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_json\"}")
                        }
                        return
                    }
                    writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}")
                }
            } catch (_: IOException) {
            }
        }

        private fun buildEditorHtml(basePath: String): String {
            val items: JSONArray =
                synchronized(this) { buildItemsArray(currentKeys, currentNames) }
            val safeJson = items.toString().replace("</", "<\\/")
            val safeGroup =
                groupName.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>" +
                "<title>频道排台 · " + safeGroup + "</title><style>" +
                "*{box-sizing:border-box}body{margin:0;padding:16px 14px 88px;font-family:-apple-system,sans-serif;background:#0d0f14;color:#f5f5f7}" +
                ".hdr{font-size:18px;font-weight:700;margin:0 0 6px}.sub{font-size:12px;color:#98a6bd;margin:0 0 14px}" +
                ".row{display:flex;align-items:center;gap:8px;padding:10px 12px;margin-bottom:8px;border-radius:12px;background:#161c26}" +
                ".idx{width:24px;font-size:12px;color:#98a6bd;font-weight:700}.nm{flex:1;font-size:14px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}" +
                ".btn{padding:6px 10px;border-radius:8px;border:0;background:rgba(255,255,255,.12);color:#f5f5f7;font-size:13px;font-weight:700}" +
                ".bar{position:fixed;left:0;right:0;bottom:0;padding:12px 14px;background:rgba(13,15,20,.95);display:flex;gap:10px}" +
                ".pri{flex:1;height:42px;border-radius:10px;border:0;background:#f5f5f7;color:#0d0f14;font-size:15px;font-weight:700}" +
                ".sec{flex:0 0 104px;height:42px;border-radius:10px;border:0;background:rgba(255,255,255,.14);color:#f5f5f7;font-size:14px;font-weight:700}" +
                "</style></head><body><div class='hdr'>频道排台 · " + safeGroup +
                "</div><p class='sub'>点击 ↑ / ↓ / 置顶调整顺序，保存后实时同步到电视。</p>" +
                "<div id='list'></div>" +
                "<div class='bar'><button class='sec' id='resetBtn'>恢复默认</button>" +
                "<button class='pri' id='saveBtn'>保存到电视</button></div>" +
                "<script>const BASE='" + basePath + "';let items=" + safeJson +
                ";const el=document.getElementById('list');" +
                "function mv(i,j){if(j<0||j>=items.length||i===j)return;const [x]=items.splice(i,1);items.splice(j,0,x);render();sync();}" +
                "function render(){el.innerHTML='';items.forEach((it,i)=>{const r=document.createElement('div');r.className='row';" +
                "const n=document.createElement('div');n.className='idx';n.textContent=i+1;" +
                "const t=document.createElement('div');t.className='nm';t.textContent=it.name;" +
                "const top=document.createElement('button');top.className='btn';top.textContent='置顶';top.onclick=()=>mv(i,0);" +
                "const up=document.createElement('button');up.className='btn';up.textContent='↑';up.onclick=()=>mv(i,i-1);" +
                "const dn=document.createElement('button');dn.className='btn';dn.textContent='↓';dn.onclick=()=>mv(i,i+1);" +
                "r.append(n,t,top,up,dn);el.appendChild(r);});}" +
                "async function sync(){await fetch(BASE+'/save',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({keys:items.map(x=>x.key)})});}" +
                "document.getElementById('saveBtn').onclick=sync;" +
                "document.getElementById('resetBtn').onclick=async()=>{const res=await fetch(BASE+'/reset',{method:'POST'});if(res.ok){const data=await res.json();if(data&&Array.isArray(data.items)){items=data.items;render();}}};" +
                "render();</script></body></html>"
        }

        override fun close() {
            closed = true
            try {
                socket.close()
            } catch (_: IOException) {
            }
            workers.close()
        }

        companion object {
            const val TTL_MS: Long = 10 * 60 * 1000L
            private const val MAX_BODY: Int = 64 * 1024
            private const val CSP: String =
                "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                    "connect-src 'self'; frame-ancestors 'none'"
            private val HEX_CHARS = "0123456789abcdef".toCharArray()

            private fun buildItemsArray(keys: List<String>, names: List<String>): JSONArray {
                val items = JSONArray()
                for (i in keys.indices) {
                    try {
                        val o = JSONObject()
                        o.put("key", keys[i])
                        o.put("name", if (i < names.size) names[i] else "")
                        items.put(o)
                    } catch (_: Exception) {
                    }
                }
                return items
            }

            @Throws(IOException::class)
            private fun readExact(input: InputStream, length: Int): String {
                if (length <= 0) return ""
                val out = ByteArrayOutputStream(length)
                val buf = ByteArray(minOf(4096, length))
                var remaining = length
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, remaining))
                    if (n < 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }

            @Throws(IOException::class)
            private fun writeHtml(out: OutputStream, code: Int, html: String) {
                val data = html.toByteArray(StandardCharsets.UTF_8)
                val head =
                    "HTTP/1.1 $code OK\r\n" +
                        "Content-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${data.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Security-Policy: $CSP\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.US_ASCII))
                out.write(data)
                out.flush()
            }

            @Throws(IOException::class)
            private fun writeJson(out: OutputStream, code: Int, json: String) {
                val data = json.toByteArray(StandardCharsets.UTF_8)
                val status =
                    when (code) {
                        200 -> "OK"
                        403 -> "Forbidden"
                        else -> "Error"
                    }
                val head =
                    "HTTP/1.1 $code $status\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${data.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Security-Policy: $CSP\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.US_ASCII))
                out.write(data)
                out.flush()
            }
        }
    }

    companion object {
        @JvmStatic
        fun isShowing(): Boolean =
            com.poixtig.kino.compose.KinoComposeLiveChannelDrawer.isShowing()

        @JvmStatic
        fun dismissIfShowing() {
            com.poixtig.kino.compose.KinoComposeLiveChannelDrawer.dismissIfShowing()
        }

        @JvmStatic
        fun show(a: MainActivity?) {
            if (a == null || a.isFinishing || a.liveSession == null) return
            dismissIfShowing()
            com.poixtig.kino.compose.KinoComposeLiveChannelDrawer.show(a)
        }

        @JvmStatic
        fun channelMonogramBgColor(channelName: String?): Int =
            KinoLiveDrawerChannelUiSupport.channelMonogramBgColor(channelName)

        @JvmStatic
        fun bindChannelLogo(
            a: MainActivity?,
            logoView: ImageView?,
            monoView: TextView?,
            logoUrl: String?,
        ) {
            KinoLiveDrawerChannelUiSupport.bindChannelLogo(a, logoView, monoView, logoUrl)
        }

        @JvmStatic
        fun formatRecentTimeSlotEpg(
            nowProg: LiveEpgService.Program?,
            nextProg: LiveEpgService.Program?,
            inlineEpg: String?,
            inlineNextEpg: String?,
        ): String =
            KinoLiveDrawerChannelUiSupport.formatRecentTimeSlotEpg(
                nowProg,
                nextProg,
                inlineEpg,
                inlineNextEpg,
            )

        @JvmStatic
        fun defaultGroupChannels(
            a: MainActivity?,
            rawCatalog: LiveCatalog.Catalog?,
            groupName: String?,
        ): List<LiveCatalog.Channel> = defaultGroupChannels(a, rawCatalog, groupName, false)

        @JvmStatic
        fun defaultGroupChannels(
            a: MainActivity?,
            rawCatalog: LiveCatalog.Catalog?,
            groupName: String?,
            playableOnly: Boolean,
        ): List<LiveCatalog.Channel> =
            if (a == null) {
                emptyList()
            } else {
                KinoLiveDrawerChannelUiSupport.defaultGroupChannels(
                    a,
                    rawCatalog,
                    groupName,
                    playableOnly,
                ) ?: emptyList()
            }

        /** Shared LAN QR channel ordering dialog used by both [TvLiveScreen] and drawer. */
        @JvmStatic
        fun showOrderQrDialog(
            a: MainActivity?,
            groupName: String?,
            channels: List<LiveCatalog.Channel>?,
            onChanged: Runnable?,
        ) {
            showOrderQrDialog(
                a,
                groupName,
                channels,
                defaultGroupChannels(a, a?.liveSession?.catalog, groupName),
                onChanged,
            )
        }

        @JvmStatic
        fun showOrderQrDialog(
            a: MainActivity?,
            groupName: String?,
            channels: List<LiveCatalog.Channel>?,
            defaultChannels: List<LiveCatalog.Channel>?,
            onChanged: Runnable?,
        ) {
            if (a == null || a.isFinishing || channels.isNullOrEmpty()) return
            val safeGroupName = groupName ?: ""
            val root = a.vertical()
            root.gravity = Gravity.CENTER_HORIZONTAL
            root.setPadding(a.dp(8f), a.dp(6f), a.dp(8f), a.dp(6f))

            val sub =
                a.text(
                    "手机与电视连接同一 Wi-Fi 后扫码，即可在手机网页拖动排序「$safeGroupName」并实时同步到电视。",
                    12.5f,
                    TvTheme.MUTED,
                )
            sub.gravity = Gravity.CENTER
            root.addView(sub, LinearLayout.LayoutParams(-1, -2))
            a.gap(root, 12)

            val qrImg = ImageView(a)
            val qrPx = a.dp(172f)
            val qrFrame = GradientDrawable()
            qrFrame.setColor(Color.WHITE)
            qrFrame.cornerRadius = a.dp(12f).toFloat()
            qrImg.background = qrFrame
            qrImg.setPadding(a.dp(8f), a.dp(8f), a.dp(8f), a.dp(8f))
            root.addView(qrImg, LinearLayout.LayoutParams(qrPx, qrPx))

            val urlTv = a.text("", 11f, 0xfff5f5f7.toInt())
            urlTv.gravity = Gravity.CENTER
            urlTv.setPadding(0, a.dp(8f), 0, a.dp(4f))
            root.addView(urlTv, LinearLayout.LayoutParams(-1, -2))

            val statusTv = a.text("等待手机连接…", 12f, 0xfff4f4f7.toInt())
            statusTv.gravity = Gravity.CENTER
            root.addView(statusTv, LinearLayout.LayoutParams(-1, -2))

            val serverRef = arrayOfNulls<LiveOrderServer>(1)
            try {
                val ip = PhoneConfigDialog.lanAddress()
                if (!ip.isNullOrEmpty()) {
                    val srv =
                        LiveOrderServer(
                            ip,
                            safeGroupName,
                            channels,
                            if (!defaultChannels.isNullOrEmpty()) defaultChannels else channels,
                            object : LiveOrderServer.Listener {
                                override fun onOrderSaved(orderedKeys: List<String>) {
                                    a.ui.post {
                                        if (a.isFinishing || a.isDestroyed) return@post
                                        LivePreferences.setGroupCustomOrderKeys(
                                            a,
                                            safeGroupName,
                                            orderedKeys,
                                        )
                                        statusTv.text = "已同步手机排台 ✓"
                                        onChanged?.run()
                                    }
                                }

                                override fun onOrderReset() {
                                    a.ui.post {
                                        if (a.isFinishing || a.isDestroyed) return@post
                                        LivePreferences.reorderChannel(
                                            a,
                                            safeGroupName,
                                            channels,
                                            0,
                                            LivePreferences.ORDER_RESET,
                                        )
                                        statusTv.text = "已恢复本组默认排序 ✓"
                                        onChanged?.run()
                                    }
                                }
                            },
                        )
                    serverRef[0] = srv
                    val companionToken =
                        KinoCompanionServer.registerActiveRoute("live", "直播频道管理", srv.port())
                    val companionUrl =
                        if (KinoCompanionServer.isRunning()) {
                            KinoCompanionServer.currentRouteUrl("live")
                        } else {
                            ""
                        }
                    val url = companionUrl.ifEmpty { srv.url() }
                    qrImg.tag = companionToken
                    val qr = TvQrInputHelper.renderQrBitmap(url, qrPx)
                    if (qr != null) qrImg.setImageBitmap(qr)
                    urlTv.text = url
                } else {
                    qrImg.visibility = View.GONE
                    urlTv.text = "未检测到局域网连接"
                    statusTv.text = "请先连接 Wi-Fi 或网线"
                    statusTv.setTextColor(TvTheme.MUTED)
                }
            } catch (_: Exception) {
                qrImg.visibility = View.GONE
                urlTv.text = "扫码服务启动失败"
                statusTv.text = "请使用遥控器上下键排台"
                statusTv.setTextColor(TvTheme.MUTED)
            }

            val qrDlg =
                AppDialog.Builder(a)
                    .setTitle("手机扫码排台 · $safeGroupName")
                    .setView(root)
                    .setPositiveButton("完成", null)
                    .create()
            qrDlg.setOnDismissListener {
                val tagToken = qrImg.tag
                if (tagToken is String) {
                    KinoCompanionServer.clearActiveRoute(tagToken)
                }
                serverRef[0]?.close()
                serverRef[0] = null
            }
            qrDlg.show()
        }
    }

    private fun applyDrawerShadow(
        view: TextView?,
        radius: Float,
        dx: Float,
        dy: Float,
        color: Int,
    ) {
        if (view != null && !TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(view, radius, dx, dy, color)
        }
    }
}

