// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.compose.KinoComposeLiveChannelDrawer
import com.poixtig.kino.core.KinoLanServerRuntime
import com.poixtig.kino.live.KinoLiveDrawerChannelUiSupport
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Live TV channel drawer facade and LAN QR channel-ordering server.
 *
 * Delegates the 3-column in-player drawer UI to [KinoComposeLiveChannelDrawer] and channel
 * presentation helpers to [KinoLiveDrawerChannelUiSupport], while hosting [LiveOrderServer] for
 * real-time phone-to-TV channel reordering over the local network.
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

        private val host: String = lanHost?.trim()?.takeIf { it.isNotEmpty() } ?: "127.0.0.1"
        private val groupTitle: String = groupName ?: ""
        private val token: String = generateHexToken()
        private val expiresAtNanos: Long =
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)
        private val serverSocket: ServerSocket =
            ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        private val listenPort: Int = serverSocket.localPort
        private val workers: KinoLanServerRuntime.Session =
            KinoLanServerRuntime.openSession("kino-live-order-http", 3, 0)

        private val defaultKeys: MutableList<String>
        private val defaultNames: MutableList<String>
        private val currentKeys: MutableList<String>
        private val currentNames: MutableList<String>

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
            currentKeys = ArrayList(LivePreferences.assignGroupChannelKeys(channels))
            currentNames = ArrayList(channels?.map { it?.name ?: "" } ?: emptyList())
            val baseline = if (!defaultChannels.isNullOrEmpty()) defaultChannels else channels
            defaultKeys = ArrayList(LivePreferences.assignGroupChannelKeys(baseline))
            defaultNames = ArrayList(baseline?.map { it?.name ?: "" } ?: emptyList())

            Thread(
                {
                    while (!closed) {
                        try {
                            val client = serverSocket.accept()
                            try {
                                workers.execute { serveClient(client) }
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
                "kino-live-order-accept",
            ).apply {
                isDaemon = true
                start()
            }
        }

        fun url(): String = "http://$host:$listenPort/live-order/$token"

        fun port(): Int = listenPort

        override fun close() {
            closed = true
            try {
                serverSocket.close()
            } catch (_: IOException) {
            }
            workers.close()
        }

        private fun serveClient(client: Socket) {
            try {
                client.use { socket ->
                    socket.soTimeout = 8000
                    val out = socket.getOutputStream()
                    if (!ConfigTransferServer.isAllowedLanPeer(socket.inetAddress)) {
                        sendJson(out, 403, """{"ok":false,"error":"lan_only"}""")
                        return
                    }
                    val input = socket.getInputStream()
                    val requestLine = ConfigTransferServer.line(input, 2048)
                    if (requestLine.isNullOrEmpty()) return
                    val parts = requestLine.split(' ')
                    if (parts.size < 2) {
                        sendJson(out, 400, """{"ok":false,"error":"bad_request"}""")
                        return
                    }
                    val method = parts[0].trim()
                    val path = parts[1].trim().substringBefore('?')

                    val headers = HashMap<String, String>()
                    repeat(48) {
                        val line = ConfigTransferServer.line(input, 4096)
                        if (line.isNullOrEmpty()) return@repeat
                        val sep = line.indexOf(':')
                        if (sep > 0) {
                            headers[line.substring(0, sep).trim().lowercase(Locale.ROOT)] =
                                line.substring(sep + 1).trim()
                        }
                    }

                    if (System.nanoTime() > expiresAtNanos) {
                        sendJson(out, 410, """{"ok":false,"error":"expired"}""")
                        return
                    }
                    if (!isAllowedHostHeader(headers["host"])) {
                        sendJson(out, 403, """{"ok":false,"error":"host_mismatch"}""")
                        return
                    }

                    val basePath = "/live-order/$token"
                    if (method == "GET" && path == basePath) {
                        sendHtml(out, 200, renderEditorHtml(basePath))
                        return
                    }
                    if (method == "POST" && (path == "$basePath/save" || path == "$basePath/reset")) {
                        handlePostMutation(path, basePath, headers, input, out)
                        return
                    }
                    sendJson(out, 404, """{"ok":false,"error":"not_found"}""")
                }
            } catch (_: IOException) {
            }
        }

        private fun isAllowedHostHeader(reqHost: String?): Boolean {
            if (reqHost == null) return true
            return reqHost.equals("$host:$listenPort", ignoreCase = true) ||
                reqHost.equals("127.0.0.1:$listenPort", ignoreCase = true) ||
                reqHost.equals("localhost:$listenPort", ignoreCase = true)
        }

        @Throws(IOException::class)
        private fun handlePostMutation(
            path: String,
            basePath: String,
            headers: Map<String, String>,
            input: InputStream,
            out: OutputStream,
        ) {
            val secFetch = headers["sec-fetch-site"]
            if (secFetch != null &&
                !secFetch.equals("same-origin", ignoreCase = true) &&
                !secFetch.equals("none", ignoreCase = true)
            ) {
                sendJson(out, 403, """{"ok":false,"error":"cross_site"}""")
                return
            }
            val origin = headers["origin"]
            if (origin != null &&
                !origin.equals("http://$host:$listenPort", ignoreCase = true) &&
                !origin.equals("http://127.0.0.1:$listenPort", ignoreCase = true) &&
                !origin.equals("http://localhost:$listenPort", ignoreCase = true)
            ) {
                sendJson(out, 403, """{"ok":false,"error":"origin_mismatch"}""")
                return
            }

            val contentLength =
                headers["content-length"]?.trim()?.toIntOrNull() ?: if (headers.containsKey("content-length")) {
                    sendJson(out, 400, """{"ok":false,"error":"bad_length"}""")
                    return
                } else {
                    0
                }
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                sendJson(out, 413, """{"ok":false,"error":"payload_too_large"}""")
                return
            }

            val body = readExactUtf8(input, contentLength)
            if (path == "$basePath/reset") {
                val resetItems =
                    synchronized(this) {
                        currentKeys.clear()
                        currentKeys.addAll(defaultKeys)
                        currentNames.clear()
                        currentNames.addAll(defaultNames)
                        listener?.onOrderReset()
                        toItemsJson(currentKeys, currentNames)
                    }
                val resp = JSONObject().apply {
                    put("ok", true)
                    put("items", resetItems)
                }
                sendJson(out, 200, resp.toString())
                return
            }

            try {
                val arr = JSONObject(body).optJSONArray("keys")
                val incomingKeys = ArrayList<String>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val key = arr.optString(i, "").trim()
                        if (key.isNotEmpty()) incomingKeys.add(key)
                    }
                }
                if (incomingKeys.isEmpty()) {
                    sendJson(out, 400, """{"ok":false,"error":"empty keys"}""")
                    return
                }
                val applied = applyCustomOrder(incomingKeys)
                if (!applied) {
                    sendJson(out, 400, """{"ok":false,"error":"invalid_keys"}""")
                    return
                }
                sendJson(out, 200, """{"ok":true}""")
            } catch (_: Exception) {
                sendJson(out, 400, """{"ok":false,"error":"bad_json"}""")
            }
        }

        private fun applyCustomOrder(incomingKeys: List<String>): Boolean {
            synchronized(this) {
                val remaining = LinkedHashMap<String, String>()
                for (i in currentKeys.indices) {
                    remaining[currentKeys[i]] = currentNames.getOrElse(i) { "" }
                }
                val reorderedKeys = ArrayList<String>()
                val reorderedNames = ArrayList<String>()
                var matchedAny = false
                for (key in incomingKeys) {
                    val name = remaining.remove(key)
                    if (name != null) {
                        matchedAny = true
                        reorderedKeys.add(key)
                        reorderedNames.add(name)
                    }
                }
                if (!matchedAny) return false
                for ((remKey, remName) in remaining) {
                    reorderedKeys.add(remKey)
                    reorderedNames.add(remName)
                }
                if (reorderedKeys.isEmpty()) return false
                currentKeys.clear()
                currentKeys.addAll(reorderedKeys)
                currentNames.clear()
                currentNames.addAll(reorderedNames)
                listener?.onOrderSaved(ArrayList(reorderedKeys))
                return true
            }
        }

        private fun renderEditorHtml(basePath: String): String {
            val itemsJson =
                synchronized(this) { toItemsJson(currentKeys, currentNames) }
                    .toString()
                    .replace("</", "<\\/")
            val escapedGroup =
                groupTitle.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>" +
                "<title>频道排台 · $escapedGroup</title><style>" +
                "*{box-sizing:border-box}" +
                "body{margin:0;padding:16px 14px 88px;font-family:-apple-system,sans-serif;background:#0E0E11;color:#F5F5F7}" +
                ".hdr{font-size:18px;font-weight:700;margin:0 0 6px}" +
                ".sub{font-size:12px;color:#9A9AA4;margin:0 0 14px}" +
                ".row{display:flex;align-items:center;gap:8px;padding:10px 12px;margin-bottom:8px;border-radius:12px;background:#16161A}" +
                ".idx{width:24px;font-size:12px;color:#9A9AA4;font-weight:700}" +
                ".nm{flex:1;font-size:14px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}" +
                ".btn{padding:6px 10px;border-radius:8px;border:0;background:rgba(255,255,255,.12);color:#F5F5F7;font-size:13px;font-weight:700}" +
                ".bar{position:fixed;left:0;right:0;bottom:0;padding:12px 14px;background:rgba(14,14,17,.95);display:flex;gap:10px}" +
                ".pri{flex:1;height:42px;border-radius:10px;border:0;background:#F5F5F7;color:#0E0E11;font-size:15px;font-weight:700}" +
                ".sec{flex:0 0 104px;height:42px;border-radius:10px;border:0;background:rgba(255,255,255,.14);color:#F5F5F7;font-size:14px;font-weight:700}" +
                "</style></head><body><div class='hdr'>频道排台 · $escapedGroup</div>" +
                "<p class='sub'>点击 ↑ / ↓ / 置顶调整顺序，保存后实时同步到电视。</p>" +
                "<div id='list'></div>" +
                "<div class='bar'><button class='sec' id='resetBtn'>恢复默认</button>" +
                "<button class='pri' id='saveBtn'>保存到电视</button></div>" +
                "<script>const BASE='$basePath';let items=$itemsJson;" +
                "const el=document.getElementById('list');" +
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

        companion object {
            const val TTL_MS: Long = 10 * 60 * 1000L
            private const val MAX_BODY_BYTES = 64 * 1024
            private const val CSP_HEADER =
                "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                    "connect-src 'self'; frame-ancestors 'none'"
            private val HEX = "0123456789abcdef".toCharArray()

            private fun generateHexToken(): String {
                val bytes = ByteArray(16)
                SecureRandom().nextBytes(bytes)
                val out = CharArray(32)
                for (i in bytes.indices) {
                    val v = bytes[i].toInt() and 0xFF
                    out[i * 2] = HEX[v ushr 4]
                    out[i * 2 + 1] = HEX[v and 0x0F]
                }
                return String(out)
            }

            private fun toItemsJson(keys: List<String>, names: List<String>): JSONArray {
                val arr = JSONArray()
                for (i in keys.indices) {
                    try {
                        arr.put(
                            JSONObject().apply {
                                put("key", keys[i])
                                put("name", names.getOrElse(i) { "" })
                            },
                        )
                    } catch (_: Exception) {
                    }
                }
                return arr
            }

            @Throws(IOException::class)
            private fun readExactUtf8(input: InputStream, length: Int): String {
                if (length <= 0) return ""
                val sink = ByteArrayOutputStream(length)
                val buf = ByteArray(minOf(4096, length))
                var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, left))
                    if (n < 0) break
                    sink.write(buf, 0, n)
                    left -= n
                }
                return String(sink.toByteArray(), StandardCharsets.UTF_8)
            }

            @Throws(IOException::class)
            private fun sendHtml(out: OutputStream, code: Int, html: String) {
                val body = html.toByteArray(StandardCharsets.UTF_8)
                val headers =
                    "HTTP/1.1 $code OK\r\n" +
                        "Content-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Security-Policy: $CSP_HEADER\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(headers.toByteArray(StandardCharsets.US_ASCII))
                out.write(body)
                out.flush()
            }

            @Throws(IOException::class)
            private fun sendJson(out: OutputStream, code: Int, json: String) {
                val body = json.toByteArray(StandardCharsets.UTF_8)
                val phrase =
                    when (code) {
                        200 -> "OK"
                        403 -> "Forbidden"
                        else -> "Error"
                    }
                val headers =
                    "HTTP/1.1 $code $phrase\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Security-Policy: $CSP_HEADER\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(headers.toByteArray(StandardCharsets.US_ASCII))
                out.write(body)
                out.flush()
            }
        }
    }

    companion object {
        @JvmStatic
        fun isShowing(): Boolean = KinoComposeLiveChannelDrawer.isShowing()

        @JvmStatic
        fun dismissIfShowing() {
            KinoComposeLiveChannelDrawer.dismissIfShowing()
        }

        @JvmStatic
        fun show(a: MainActivity?) {
            if (a == null || a.isFinishing || a.liveSession == null) return
            dismissIfShowing()
            KinoComposeLiveChannelDrawer.show(a)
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
            val label = groupName ?: ""
            val container = a.vertical().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(a.dp(8f), a.dp(6f), a.dp(8f), a.dp(6f))
            }

            val hintView =
                a.text(
                    "手机与电视连接同一 Wi-Fi 后扫码，即可在手机网页拖动排序「$label」并实时同步到电视。",
                    12.5f,
                    TvTheme.MUTED,
                ).apply { gravity = Gravity.CENTER }
            container.addView(hintView, LinearLayout.LayoutParams(-1, -2))
            a.gap(container, 12)

            val qrSize = a.dp(172f)
            val qrView = ImageView(a).apply {
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = a.dp(12f).toFloat()
                }
                setPadding(a.dp(8f), a.dp(8f), a.dp(8f), a.dp(8f))
            }
            container.addView(qrView, LinearLayout.LayoutParams(qrSize, qrSize))

            val urlView = a.text("", 11f, 0xFFF5F5F7.toInt()).apply {
                gravity = Gravity.CENTER
                setPadding(0, a.dp(8f), 0, a.dp(4f))
            }
            container.addView(urlView, LinearLayout.LayoutParams(-1, -2))

            val statusView = a.text("等待手机连接…", 12f, 0xFFF5F5F7.toInt()).apply {
                gravity = Gravity.CENTER
            }
            container.addView(statusView, LinearLayout.LayoutParams(-1, -2))

            var activeServer: LiveOrderServer? = null
            try {
                val lanIp = PhoneConfigDialog.lanAddress()
                if (!lanIp.isNullOrEmpty()) {
                    val baseline = if (!defaultChannels.isNullOrEmpty()) defaultChannels else channels
                    val server =
                        LiveOrderServer(
                            lanIp,
                            label,
                            channels,
                            baseline,
                            object : LiveOrderServer.Listener {
                                override fun onOrderSaved(orderedKeys: List<String>) {
                                    a.ui.post {
                                        if (a.isFinishing || a.isDestroyed) return@post
                                        LivePreferences.setGroupCustomOrderKeys(a, label, orderedKeys)
                                        statusView.text = "已同步手机排台 ✓"
                                        onChanged?.run()
                                    }
                                }

                                override fun onOrderReset() {
                                    a.ui.post {
                                        if (a.isFinishing || a.isDestroyed) return@post
                                        LivePreferences.reorderChannel(
                                            a,
                                            label,
                                            channels,
                                            0,
                                            LivePreferences.ORDER_RESET,
                                        )
                                        statusView.text = "已恢复本组默认排序 ✓"
                                        onChanged?.run()
                                    }
                                }
                            },
                        )
                    activeServer = server
                    val companionToken =
                        KinoCompanionServer.registerActiveRoute("live", "直播频道管理", server.port())
                    val companionUrl =
                        if (KinoCompanionServer.isRunning()) {
                            KinoCompanionServer.currentRouteUrl("live")
                        } else {
                            ""
                        }
                    val targetUrl = companionUrl.ifEmpty { server.url() }
                    qrView.tag = companionToken
                    TvQrInputHelper.renderQrBitmap(targetUrl, qrSize)?.let { qrView.setImageBitmap(it) }
                    urlView.text = targetUrl
                } else {
                    qrView.visibility = View.GONE
                    urlView.text = "未检测到局域网连接"
                    statusView.text = "请先连接 Wi-Fi 或网线"
                    statusView.setTextColor(TvTheme.MUTED)
                }
            } catch (_: Exception) {
                qrView.visibility = View.GONE
                urlView.text = "扫码服务启动失败"
                statusView.text = "请使用遥控器上下键排台"
                statusView.setTextColor(TvTheme.MUTED)
            }

            val dialog =
                AppDialog.Builder(a)
                    .setTitle("手机扫码排台 · $label")
                    .setView(container)
                    .setPositiveButton("完成", null)
                    .create()
            dialog.setOnDismissListener {
                val token = qrView.tag
                if (token is String) {
                    KinoCompanionServer.clearActiveRoute(token)
                }
                activeServer?.close()
                activeServer = null
            }
            dialog.show()
        }
    }
}
