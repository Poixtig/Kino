// Copyright (C) 2026 Pilipala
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
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Short-lived, token-scoped LAN HTTP server for TV QR mobile input on any text field (URL,
 * credentials, device name, multiline rule/M3U, or numeric PIN). Enforces LAN peer checks, Host
 * header validation, and Origin / Sec-Fetch-Site CSRF guards.
 */
internal class RemoteInputServer @Throws(IOException::class) constructor(
    fieldSpec: FieldSpec?,
    handler: Listener?,
    fileHandler: FileListener?,
    ttlMs: Long,
    bind: InetSocketAddress
) : Closeable {
    class FieldSpec(
        title: String?,
        hint: String?,
        initialValue: String?,
        multiline: Boolean,
        password: Boolean,
        numericPin: Boolean,
        maxChars: Int,
        fileAccept: String?,
        fileHint: String?
    ) {
        @JvmField val title: String =
            if (title.isNullOrBlank()) "手机扫码输入" else title.trim()
        @JvmField val hint: String = hint?.trim() ?: ""
        @JvmField val initialValue: String = if (password || initialValue == null) "" else initialValue
        @JvmField val multiline: Boolean = multiline && !numericPin && !password
        @JvmField val password: Boolean = password
        @JvmField val numericPin: Boolean = numericPin
        @JvmField val maxChars: Int =
            if (numericPin) {
                Math.max(1, Math.min(16, if (maxChars > 0) maxChars else 4))
            } else {
                Math.max(1, Math.min(65536, if (maxChars > 0) maxChars else DEFAULT_MAX_CHARS))
            }
        @JvmField val fileAccept: String = fileAccept?.trim() ?: ""
        @JvmField val fileHint: String = fileHint?.trim() ?: ""

        constructor(
            title: String?,
            hint: String?,
            initialValue: String?,
            multiline: Boolean,
            password: Boolean,
            numericPin: Boolean,
            maxChars: Int
        ) : this(title, hint, initialValue, multiline, password, numericPin, maxChars, "", "")
    }

    fun interface Listener {
        @Throws(Exception::class)
        fun onText(text: String, clear: Boolean)
    }

    fun interface FileListener {
        @Throws(Exception::class)
        fun onFile(fileName: String, data: ByteArray): String?
    }

    @JvmField val socket: ServerSocket
    @JvmField val path: String
    @JvmField val expires: Long
    @JvmField val spec: FieldSpec
    @JvmField val listener: Listener
    @JvmField val fileListener: FileListener?
    @JvmField @Volatile var closed: Boolean = false
    @JvmField val requests: KinoLanServerRuntime.Session

    @Throws(IOException::class)
    constructor(fieldSpec: FieldSpec?, handler: Listener?) : this(
        fieldSpec,
        handler,
        null,
        TimeUnit.MINUTES.toMillis(10),
        InetSocketAddress("0.0.0.0", 0)
    )

    @Throws(IOException::class)
    constructor(fieldSpec: FieldSpec?, handler: Listener?, fileHandler: FileListener?) : this(
        fieldSpec,
        handler,
        fileHandler,
        TimeUnit.MINUTES.toMillis(10),
        InetSocketAddress("0.0.0.0", 0)
    )

    @Throws(IOException::class)
    constructor(
        fieldSpec: FieldSpec?,
        handler: Listener?,
        ttlMs: Long,
        bind: InetSocketAddress
    ) : this(fieldSpec, handler, null, ttlMs, bind)

    init {
        if (fieldSpec == null || handler == null) {
            throw IllegalArgumentException("fieldSpec and listener required")
        }
        spec = fieldSpec
        listener = handler
        fileListener = fileHandler
        expires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMs)
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val hexChars = CharArray(32)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xff
            hexChars[i * 2] = HEX_DIGITS[v ushr 4]
            hexChars[i * 2 + 1] = HEX_DIGITS[v and 0x0f]
        }
        path = "/input/" + String(hexChars)

        val srvSocket = ServerSocket()
        var session: KinoLanServerRuntime.Session? = null
        try {
            srvSocket.bind(bind)
            session = KinoLanServerRuntime.openSession("movie-remote-input", 3, 0)
            socket = srvSocket
            requests = session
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
                    "movie-remote-input-listener"
                )
            accept.isDaemon = true
            accept.start()
        } catch (t: Throwable) {
            closed = true
            KinoLanServerRuntime.closeQuietly(srvSocket, session)
            throw t
        }
    }

    fun address(host: String): String = "http://$host:${socket.localPort}$path"

    fun port(): Int = socket.localPort

    fun expired(): Boolean = closed || System.nanoTime() >= expires

    fun serve(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 30000
                val input = s.getInputStream()
                val out = s.getOutputStream()
                val peer = s.inetAddress
                if (!ConfigTransferServer.isAllowedLanPeer(peer)) {
                    reply(out, 403, "text/plain", "仅允许同一局域网设备访问")
                    return
                }
                val requestLine = ConfigTransferServer.line(input, 4096)
                if (requestLine.isNullOrEmpty()) return
                val first = requestLine.split(" ")
                if (first.size != 3) return
                val headers = HashMap<String, String>()
                var total = 0
                while (true) {
                    val row = ConfigTransferServer.line(input, 4096) ?: break
                    total += row.length
                    if (total > 16384) throw IOException("Header limit")
                    if (row.isEmpty()) break
                    val colon = row.indexOf(':')
                    if (colon > 0) {
                        headers[row.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            row.substring(colon + 1).trim()
                    }
                }
                val rawTarget = first[1]
                val qIdx = rawTarget.indexOf('?')
                val reqPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                val queryString = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
                val proxied =
                    peer.isLoopbackAddress &&
                        ConfigTransferServer.isValidInternalProxySecret(
                            headers["x-kino-proxy-secret"]
                        )
                val isMain = reqPath == path || (proxied && (reqPath == "/" || reqPath.isEmpty()))
                val isPush = reqPath == "$path/push" || (proxied && reqPath == "/push")
                val isUpload =
                    fileListener != null &&
                        (reqPath == "$path/upload" || (proxied && reqPath == "/upload"))
                if (!isMain && !isPush && !isUpload) {
                    reply(out, 404, "text/plain", "页面不存在")
                    return
                }
                if (expired()) {
                    reply(out, 410, "text/plain", "二维码已过期，请在电视上重新打开扫码图标")
                    return
                }
                val host = headers["host"] ?: ""
                val expected = "${s.localAddress.hostAddress}:${socket.localPort}"
                if (host != expected) {
                    reply(out, 403, "text/plain", "请使用电视屏幕上显示的扫码地址")
                    return
                }
                val method = first[0]
                if (method == "GET") {
                    if (isMain) {
                        reply(out, 200, "text/html", renderPage(""))
                        return
                    }
                    reply(out, 405, "text/plain", "请求方式不支持")
                    return
                }
                if (method != "POST") {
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
                            reply(out, 403, "text/plain", "来源校验未通过")
                            return
                        }
                    } else if (!secFetchSite.equals("same-origin", ignoreCase = true)) {
                        reply(out, 403, "text/plain", "缺少来源校验信息")
                        return
                    }
                }
                if (headers.containsKey("transfer-encoding")) {
                    reply(out, 415, "text/plain", "不支持分块编码")
                    return
                }
                val length =
                    try {
                        (headers["content-length"] ?: "-1").toInt()
                    } catch (_: NumberFormatException) {
                        -1
                    }
                if (isUpload) {
                    if (length <= 0) {
                        reply(
                            out,
                            400,
                            "application/json",
                            "{\"ok\":false,\"error\":\"请选择非空文件后再上传\"}"
                        )
                        return
                    }
                    if (length > MAX_FILE_BYTES) {
                        reply(
                            out,
                            413,
                            "application/json",
                            "{\"ok\":false,\"error\":\"文件过大，最大支持 8MB\"}"
                        )
                        return
                    }
                    val fileBytes = readFully(input, length)
                    var rawName = parseFormValue(queryString, "name")
                    val xFileName = headers["x-file-name"]
                    if (rawName.isEmpty() && xFileName != null) {
                        rawName =
                            try {
                                URLDecoder.decode(xFileName, "UTF-8")
                            } catch (_: Exception) {
                                xFileName
                            }
                    }
                    val fileName = sanitizeFileName(rawName)
                    try {
                        val okMsg = fileListener!!.onFile(fileName, fileBytes)
                        val resp = JSONObject()
                        try {
                            resp.put("ok", true)
                            resp.put(
                                "message",
                                if (okMsg.isNullOrBlank()) "已成功导入 $fileName" else okMsg
                            )
                        } catch (_: Exception) {
                        }
                        reply(out, 200, "application/json", resp.toString())
                    } catch (err: Exception) {
                        val msg =
                            if (err.message.isNullOrBlank()) "文件解析失败" else err.message!!.trim()
                        val resp = JSONObject()
                        try {
                            resp.put("ok", false)
                            resp.put("error", msg)
                        } catch (_: Exception) {
                        }
                        reply(out, 400, "application/json", resp.toString())
                    }
                    return
                }
                val contentType = headers["content-type"]?.lowercase(Locale.ROOT) ?: ""
                val isJson = contentType.startsWith("application/json")
                val isForm = contentType.startsWith("application/x-www-form-urlencoded")
                if (!isJson && !isForm) {
                    reply(out, 415, "text/plain", "请通过扫码页面提交内容")
                    return
                }
                if (length < 0 || length > MAX_BODY_BYTES) {
                    reply(out, 413, "text/plain", "输入内容过长")
                    return
                }
                val body = readFully(input, length)
                val bodyText = String(body, StandardCharsets.UTF_8)
                val rawText: String
                val clear: Boolean
                if (isJson) {
                    try {
                        val obj = JSONObject(bodyText)
                        rawText = obj.optString("text", "")
                        clear = obj.optBoolean("clear", false)
                    } catch (_: Exception) {
                        reply(
                            out,
                            400,
                            "application/json",
                            "{\"ok\":false,\"error\":\"请求格式无效\"}"
                        )
                        return
                    }
                } else {
                    rawText = parseFormValue(bodyText, "text")
                    clear = parseFormValue(bodyText, "clear") == "1"
                }
                val sanitized =
                    if (clear) {
                        ""
                    } else {
                        sanitizeInput(rawText, spec.multiline, spec.numericPin, spec.maxChars)
                    }
                if (!clear && sanitized.isEmpty()) {
                    if (isJson) {
                        reply(
                            out,
                            400,
                            "application/json",
                            "{\"ok\":false,\"error\":\"请输入内容后再发送\"}"
                        )
                    } else {
                        reply(out, 400, "text/html", renderPage("请输入内容后再发送"))
                    }
                    return
                }
                try {
                    listener.onText(sanitized, clear)
                    if (isJson) {
                        reply(out, 200, "application/json", "{\"ok\":true}")
                    } else {
                        reply(
                            out,
                            200,
                            "text/html",
                            renderPage(if (clear) "已清空电视输入框" else "已成功发送到电视")
                        )
                    }
                } catch (err: Exception) {
                    val msg = err.message ?: "发送失败"
                    if (isJson) {
                        val resp = JSONObject()
                        try {
                            resp.put("ok", false)
                            resp.put("error", msg)
                        } catch (_: Exception) {
                        }
                        reply(out, 500, "application/json", resp.toString())
                    } else {
                        reply(out, 500, "text/html", renderPage(msg))
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun renderPage(notice: String): String {
        return KinoRemoteInputHttpAndHtmlSupport.renderPage(
            spec,
            fileListener != null,
            MAX_FILE_BYTES,
            notice
        )
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, requests)
    }

    companion object {
        const val MAX_BODY_BYTES = 128 * 1024
        @JvmField val MAX_FILE_BYTES = LiveCatalog.MAX_BYTES
        const val DEFAULT_MAX_CHARS = 8192
        private val HEX_DIGITS = "0123456789abcdef".toCharArray()

        @JvmStatic
        fun sanitizeInput(
            raw: String?,
            multiline: Boolean,
            numericPin: Boolean,
            maxChars: Int
        ): String {
            return KinoRemoteInputHttpAndHtmlSupport.sanitizeInput(
                raw,
                multiline,
                numericPin,
                maxChars
            )
        }

        @JvmStatic
        fun sanitizeFileName(raw: String?): String {
            return KinoRemoteInputHttpAndHtmlSupport.sanitizeFileName(raw)
        }

        @Throws(IOException::class)
        private fun readFully(input: InputStream, length: Int): ByteArray {
            return KinoRemoteInputHttpAndHtmlSupport.readFully(input, length)
        }

        private fun parseFormValue(body: String, key: String): String {
            return KinoRemoteInputHttpAndHtmlSupport.parseFormValue(body, key)
        }

        @Throws(IOException::class)
        private fun reply(out: OutputStream, code: Int, contentType: String, body: String) {
            KinoLanServerRuntime.writeResponse(out, code, contentType, body, null)
        }
    }
}
