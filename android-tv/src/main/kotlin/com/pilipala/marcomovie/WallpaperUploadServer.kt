// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Short-lived, token-scoped LAN HTTP server that receives a phone-selected wallpaper image over
 * Wi-Fi. Pure JVM so offline unit checks can verify LAN/Host/Origin/payload-limit enforcement.
 */
internal class WallpaperUploadServer @Throws(IOException::class) constructor(
    @JvmField val receiver: Receiver,
    ttl: Long,
    bind: InetSocketAddress,
) : Closeable {
    @Throws(IOException::class)
    constructor(receiver: Receiver) : this(
        receiver,
        TimeUnit.MINUTES.toMillis(5),
        InetSocketAddress("0.0.0.0", 0),
    )

    fun interface Receiver {
        @Throws(Exception::class)
        fun apply(imageBytes: ByteArray)
    }

    @JvmField val socket: ServerSocket
    @JvmField val path: String
    @JvmField val expires: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttl)
    @JvmField @Volatile var closed: Boolean = false
    @JvmField val uploading: AtomicBoolean = AtomicBoolean()
    @JvmField val applied: AtomicBoolean = AtomicBoolean()
    @JvmField val requests: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("movie-wallpaper-request", 2, 0)

    init {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        path = "/wallpaper/${toHex(bytes)}"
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
                "movie-wallpaper-listener",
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
                s.soTimeout = 30000
                val input = s.getInputStream()
                val out = s.getOutputStream()
                val peer = s.inetAddress
                if (peer == null || (!peer.isSiteLocalAddress && !peer.isLoopbackAddress)) {
                    reply(out, 403, "text/plain", "仅允许局域网设备上传壁纸")
                    return
                }
                val first = ConfigTransferServer.line(input, 4096).split(' ')
                if (first.size != 3) return
                val headers = HashMap<String, String>()
                var total = 0
                while (true) {
                    val row = ConfigTransferServer.line(input, 4096)
                    total += row.length
                    if (total > 16384) throw IOException("Header limit")
                    if (row.isEmpty()) break
                    val colon = row.indexOf(':')
                    if (colon > 0) {
                        headers[row.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            row.substring(colon + 1).trim()
                    }
                }
                var reqPath = first[1]
                val qIdx = reqPath.indexOf('?')
                if (qIdx >= 0) reqPath = reqPath.substring(0, qIdx)
                val proxied =
                    peer.isLoopbackAddress &&
                        ConfigTransferServer.isValidInternalProxySecret(
                            headers["x-kino-proxy-secret"]
                        )
                val loopbackProxy = proxied && (reqPath == "/" || reqPath.isEmpty())
                if (reqPath != path && !loopbackProxy) {
                    reply(out, 404, "text/plain", "页面不存在")
                    return
                }
                if (expired()) {
                    reply(out, 410, "text/plain", "二维码已过期，请在电视上重新打开")
                    return
                }
                val host = headers["host"] ?: ""
                val expected = "${s.localAddress.hostAddress}:${socket.localPort}"
                if (host != expected) {
                    reply(out, 403, "text/plain", "请使用电视上的二维码地址")
                    return
                }
                if (first[0] == "GET") {
                    reply(out, 200, "text/html", uploadHtmlPage())
                    return
                }
                if (first[0] != "POST") {
                    reply(out, 405, "text/plain", "请求方式不支持")
                    return
                }
                if (!proxied) {
                    val secFetchSite = headers["sec-fetch-site"]
                    if (secFetchSite != null &&
                        !secFetchSite.equals("same-origin", ignoreCase = true) &&
                        !secFetchSite.equals("none", ignoreCase = true)
                    ) {
                        reply(out, 403, "text/plain", "跨站请求已拦截")
                        return
                    }
                    val origin = headers["origin"]
                    if (origin != null) {
                        if (origin != "http://$host") {
                            reply(out, 403, "text/plain", "页面来源不匹配")
                            return
                        }
                    } else if (!secFetchSite.equals("same-origin", ignoreCase = true)) {
                        reply(out, 403, "text/plain", "缺少来源校验信息")
                        return
                    }
                }
                if (headers.containsKey("transfer-encoding")) {
                    reply(out, 411, "text/plain", "请使用标准图片上传")
                    return
                }
                val length = headers["content-length"]?.toIntOrNull() ?: -1
                if (length < 16 || length > MAX_IMAGE_BYTES) {
                    reply(
                        out,
                        413,
                        "application/json",
                        """{"ok":false,"message":"图片大小需在 16 MB 以内"}""",
                    )
                    return
                }
                val body = ByteArray(length)
                var n = 0
                while (n < length) {
                    val got = input.read(body, n, length - n)
                    if (got < 0) throw EOFException()
                    n += got
                }
                if (!looksLikeSupportedImage(body)) {
                    reply(
                        out,
                        415,
                        "application/json",
                        """{"ok":false,"message":"仅支持 JPG、PNG、WebP 图片"}""",
                    )
                    return
                }
                if (!uploading.compareAndSet(false, true)) {
                    reply(
                        out,
                        409,
                        "application/json",
                        """{"ok":false,"message":"电视正在处理上一张壁纸，请稍候"}""",
                    )
                    return
                }
                try {
                    if (expired()) throw IOException("Expired")
                    receiver.apply(body)
                    applied.set(true)
                    reply(
                        out,
                        200,
                        "application/json",
                        """{"ok":true,"message":"壁纸已上传并同步到电视，可以关闭此页面"}""",
                    )
                } catch (_: Exception) {
                    reply(
                        out,
                        400,
                        "application/json",
                        """{"ok":false,"message":"图片无法解析，请更换一张 JPG/PNG/WebP 图片重试"}""",
                    )
                } finally {
                    uploading.set(false)
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, requests)
    }

    companion object {
        const val MAX_IMAGE_BYTES: Int = 16 * 1024 * 1024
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

        @JvmStatic
        fun looksLikeSupportedImage(data: ByteArray?): Boolean {
            if (data == null || data.size < 16) return false
            val b0 = data[0].toInt() and 0xff
            val b1 = data[1].toInt() and 0xff
            val b2 = data[2].toInt() and 0xff
            val b3 = data[3].toInt() and 0xff
            // JPEG
            if (b0 == 0xff && b1 == 0xd8 && b2 == 0xff) return true
            // PNG
            if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4e && b3 == 0x47) return true
            // WebP (RIFF....WEBP)
            if (b0 == 0x52 &&
                b1 == 0x49 &&
                b2 == 0x46 &&
                b3 == 0x46 &&
                data[8] == 'W'.code.toByte() &&
                data[9] == 'E'.code.toByte() &&
                data[10] == 'B'.code.toByte() &&
                data[11] == 'P'.code.toByte()
            ) {
                return true
            }
            // GIF
            if (b0 == 'G'.code && b1 == 'I'.code && b2 == 'F'.code && b3 == '8'.code) return true
            // BMP
            if (b0 == 'B'.code && b1 == 'M'.code) return true
            return false
        }

        @JvmStatic
        @Throws(IOException::class)
        fun reply(out: OutputStream, code: Int, type: String, text: String) {
            KinoLanServerRuntime.writeResponse(
                out,
                code,
                type,
                text,
                "Referrer-Policy: same-origin\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src blob: data:; connect-src 'self'; frame-ancestors 'none'\r\n",
            )
        }

        @JvmStatic
        fun uploadHtmlPage(): String =
            "<!doctype html><html lang=zh-CN><meta charset=utf-8>" +
                "<meta name=viewport content='width=device-width,initial-scale=1'>" +
                "<title>Kino 壁纸上传</title>" +
                "<style>" +
                "body{margin:0;min-height:100vh;background:radial-gradient(circle at 18% 15%,#1b3545,#0d0f14 68%);color:#f5f5f7;font:16px -apple-system,BlinkMacSystemFont,system-ui,sans-serif;padding:26px 20px;box-sizing:border-box}" +
                "main{max-width:460px;margin:4vh auto;background:rgba(28,32,42,.82);border:1px solid rgba(255,255,255,.14);border-radius:24px;padding:24px;box-shadow:0 24px 60px rgba(0,0,0,.45)}" +
                "h1{margin:0 0 8px;font-size:24px;font-weight:700;letter-spacing:-.02em}" +
                "p{margin:0 0 16px;line-height:1.6;color:#a9b2be;font-size:14px}" +
                ".drop{display:block;border:1.5px dashed rgba(255,255,255,.26);border-radius:18px;padding:22px 16px;text-align:center;cursor:pointer;background:rgba(255,255,255,.04);margin-bottom:14px}" +
                ".drop input{display:none}" +
                "#preview{display:none;width:100%;max-height:220px;object-fit:cover;border-radius:14px;margin:0 0 14px;border:1px solid rgba(255,255,255,.15)}" +
                "button{width:100%;border:0;border-radius:16px;padding:15px;font:600 16px inherit;background:#f5f5f7;color:#101013;cursor:pointer}" +
                "button:disabled{opacity:.45}" +
                ".msg{margin-top:14px;font-size:14px;color:#8cc8ff;min-height:20px;text-align:center}" +
                "</style>" +
                "<main>" +
                "<h1>替换电视首页壁纸</h1>" +
                "<p>从手机相册选择一张横版高清图片（JPG / PNG / WebP，16 MB 以内），自动适配电视 16:9 屏幕。</p>" +
                "<label class=drop><span id=pickText>点击选择手机相册图片</span><input id=file type=file accept='image/jpeg,image/png,image/webp,image/*'></label>" +
                "<img id=preview alt='壁纸预览'>" +
                "<button id=btn disabled>上传并设为电视壁纸</button>" +
                "<div id=msg class=msg></div>" +
                "</main>" +
                "<script>" +
                "const f=document.getElementById('file'),p=document.getElementById('preview'),b=document.getElementById('btn'),m=document.getElementById('msg'),t=document.getElementById('pickText');" +
                "let sel=null;" +
                "f.onchange=()=>{sel=f.files&&f.files[0];if(!sel){b.disabled=true;return;}t.textContent=sel.name+' ('+(sel.size/1024/1024).toFixed(2)+' MB)';p.src=URL.createObjectURL(sel);p.style.display='block';b.disabled=false;m.textContent='';};" +
                "b.onclick=async()=>{if(!sel)return;if(sel.size>16*1024*1024){m.textContent='图片超过 16 MB 限制，请压缩后再试';return;}b.disabled=true;m.textContent='正在上传到电视…';try{const r=await fetch(location.pathname,{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:sel});const j=await r.json().catch(()=>({ok:r.ok,message:r.ok?'壁纸已更新':'上传失败'}));m.textContent=j.message||'完成';if(!j.ok)b.disabled=false;}catch(e){m.textContent='网络中断，请确认与电视在同一局域网';b.disabled=false;}};" +
                "</script></html>"
    }
}
