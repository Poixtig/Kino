// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoLanServerRuntime
import org.json.JSONObject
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
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Ephemeral token-scoped LAN HTTP server for TV QR mobile input (single-line, multiline,
 * password, numeric PIN, and optional file upload). Enforces LAN peer allowlisting, exact
 * Host matching, Origin/Sec-Fetch-Site CSRF guards, and internal companion proxy authentication.
 */
internal class RemoteInputServer @Throws(IOException::class) constructor(
    fieldSpec: FieldSpec?,
    handler: Listener?,
    fileHandler: FileListener?,
    ttlMs: Long,
    bind: InetSocketAddress,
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
        fileHint: String?,
    ) {
        @JvmField val title: String = title?.trim().orEmpty().ifEmpty { "手机扫码输入" }
        @JvmField val hint: String = hint?.trim().orEmpty()
        @JvmField val initialValue: String = if (password || initialValue == null) "" else initialValue
        @JvmField val multiline: Boolean = multiline && !numericPin && !password
        @JvmField val password: Boolean = password
        @JvmField val numericPin: Boolean = numericPin
        @JvmField val maxChars: Int =
            if (numericPin) {
                (if (maxChars > 0) maxChars else 4).coerceIn(1, 16)
            } else {
                (if (maxChars > 0) maxChars else DEFAULT_MAX_CHARS).coerceIn(1, 65536)
            }
        @JvmField val fileAccept: String = fileAccept?.trim().orEmpty()
        @JvmField val fileHint: String = fileHint?.trim().orEmpty()

        constructor(
            title: String?,
            hint: String?,
            initialValue: String?,
            multiline: Boolean,
            password: Boolean,
            numericPin: Boolean,
            maxChars: Int,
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
        TimeUnit.MINUTES.toMillis(DEFAULT_TTL_MINUTES),
        InetSocketAddress("0.0.0.0", 0),
    )

    @Throws(IOException::class)
    constructor(fieldSpec: FieldSpec?, handler: Listener?, fileHandler: FileListener?) : this(
        fieldSpec,
        handler,
        fileHandler,
        TimeUnit.MINUTES.toMillis(DEFAULT_TTL_MINUTES),
        InetSocketAddress("0.0.0.0", 0),
    )

    @Throws(IOException::class)
    constructor(
        fieldSpec: FieldSpec?,
        handler: Listener?,
        ttlMs: Long,
        bind: InetSocketAddress,
    ) : this(fieldSpec, handler, null, ttlMs, bind)

    init {
        require(fieldSpec != null && handler != null) { "fieldSpec and listener required" }
        spec = fieldSpec
        listener = handler
        fileListener = fileHandler
        expires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMs)
        path = "/input/${generateHexToken()}"

        val boundSocket = ServerSocket()
        var pool: KinoLanServerRuntime.Session? = null
        try {
            boundSocket.bind(bind)
            pool = KinoLanServerRuntime.openSession("movie-remote-input", 3, 0)
            socket = boundSocket
            requests = pool
            startAcceptLoop()
        } catch (err: Throwable) {
            closed = true
            KinoLanServerRuntime.closeQuietly(boundSocket, pool)
            throw err
        }
    }

    fun address(host: String): String = "http://$host:${socket.localPort}$path"

    fun port(): Int = socket.localPort

    fun expired(): Boolean = closed || System.nanoTime() >= expires

    fun serve(client: Socket) {
        try {
            client.use { sock ->
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val input = sock.getInputStream()
                val out = sock.getOutputStream()
                val peer = sock.inetAddress
                if (!ConfigTransferServer.isAllowedLanPeer(peer)) {
                    reply(out, 403, "text/plain", "仅允许同一局域网设备访问")
                    return
                }

                val requestLine = ConfigTransferServer.line(input, MAX_LINE_BYTES)
                if (requestLine.isNullOrEmpty()) return
                val parts = requestLine.split(' ')
                if (parts.size != 3) return

                val headers = readHeaders(input)
                val rawTarget = parts[1]
                val reqPath = rawTarget.substringBefore('?')
                val queryString = rawTarget.substringAfter('?', "")

                val proxied = peer.isLoopbackAddress &&
                    ConfigTransferServer.isValidInternalProxySecret(headers["x-kino-proxy-secret"])
                val isMain = reqPath == path || (proxied && (reqPath == "/" || reqPath.isEmpty()))
                val isPush = reqPath == "$path/push" || (proxied && reqPath == "/push")
                val isUpload = fileListener != null &&
                    (reqPath == "$path/upload" || (proxied && reqPath == "/upload"))

                if (!isMain && !isPush && !isUpload) {
                    reply(out, 404, "text/plain", "页面不存在")
                    return
                }
                if (expired()) {
                    reply(out, 410, "text/plain", "二维码已过期，请在电视上重新打开扫码图标")
                    return
                }

                val host = headers["host"].orEmpty()
                val expectedHost = "${sock.localAddress.hostAddress}:${socket.localPort}"
                if (host != expectedHost) {
                    reply(out, 403, "text/plain", "请使用电视屏幕上显示的扫码地址")
                    return
                }

                when (parts[0]) {
                    "GET" -> {
                        if (isMain) reply(out, 200, "text/html", renderPage(""))
                        else reply(out, 405, "text/plain", "请求方式不支持")
                    }
                    "POST" -> handlePost(proxied, isUpload, host, queryString, headers, input, out)
                    else -> reply(out, 405, "text/plain", "请求方式不支持")
                }
            }
        } catch (_: Exception) {
        }
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, requests)
    }

    private fun startAcceptLoop() {
        val thread = Thread(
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
            "movie-remote-input-listener",
        )
        thread.isDaemon = true
        thread.start()
    }

    @Throws(IOException::class)
    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = HashMap<String, String>(16)
        var consumed = 0
        while (true) {
            val row = ConfigTransferServer.line(input, MAX_LINE_BYTES) ?: break
            consumed += row.length
            if (consumed > MAX_HEADERS_BYTES) throw IOException("Header limit")
            if (row.isEmpty()) break
            val sep = row.indexOf(':')
            if (sep > 0) {
                headers[row.substring(0, sep).trim().lowercase(Locale.ROOT)] =
                    row.substring(sep + 1).trim()
            }
        }
        return headers
    }

    @Throws(IOException::class)
    private fun handlePost(
        proxied: Boolean,
        isUpload: Boolean,
        host: String,
        queryString: String,
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ) {
        if (!proxied) {
            val csrfFailure = checkCsrf(headers, host)
            if (csrfFailure != null) {
                reply(out, 403, "text/plain", csrfFailure)
                return
            }
        }
        if ("transfer-encoding" in headers) {
            reply(out, 415, "text/plain", "不支持分块编码")
            return
        }
        val contentLength = headers["content-length"]?.toIntOrNull() ?: -1

        if (isUpload) {
            handleUpload(contentLength, queryString, headers, input, out)
        } else {
            handleTextPush(contentLength, headers, input, out)
        }
    }

    private fun checkCsrf(headers: Map<String, String>, host: String): String? {
        val secFetch = headers["sec-fetch-site"]
        if (secFetch != null &&
            !secFetch.equals("same-origin", ignoreCase = true) &&
            !secFetch.equals("none", ignoreCase = true)
        ) {
            return "跨站请求已拦截"
        }
        val origin = headers["origin"]
        if (origin != null) {
            if (origin != "http://$host") return "来源校验未通过"
        } else if (!secFetch.equals("same-origin", ignoreCase = true)) {
            return "缺少来源校验信息"
        }
        return null
    }

    @Throws(IOException::class)
    private fun handleUpload(
        contentLength: Int,
        queryString: String,
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ) {
        if (contentLength <= 0) {
            reply(out, 400, "application/json", jsonError("请选择非空文件后再上传"))
            return
        }
        if (contentLength > MAX_FILE_BYTES) {
            reply(out, 413, "application/json", jsonError("文件过大，最大支持 8MB"))
            return
        }
        val payload = KinoRemoteInputHttpAndHtmlSupport.readFully(input, contentLength)
        var rawName = KinoRemoteInputHttpAndHtmlSupport.parseFormValue(queryString, "name")
        if (rawName.isEmpty()) {
            headers["x-file-name"]?.let { encoded ->
                rawName = try {
                    URLDecoder.decode(encoded, "UTF-8")
                } catch (_: Exception) {
                    encoded
                }
            }
        }
        val safeName = sanitizeFileName(rawName)
        try {
            val okMsg = fileListener?.onFile(safeName, payload)
            val resp = JSONObject()
                .put("ok", true)
                .put("message", okMsg?.takeIf { it.isNotBlank() } ?: "已成功导入 $safeName")
            reply(out, 200, "application/json", resp.toString())
        } catch (err: Exception) {
            val msg = err.message?.trim().orEmpty().ifEmpty { "文件解析失败" }
            reply(out, 400, "application/json", jsonError(msg))
        }
    }

    @Throws(IOException::class)
    private fun handleTextPush(
        contentLength: Int,
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ) {
        val contentType = headers["content-type"]?.lowercase(Locale.ROOT).orEmpty()
        val isJson = contentType.startsWith("application/json")
        val isForm = contentType.startsWith("application/x-www-form-urlencoded")
        if (!isJson && !isForm) {
            reply(out, 415, "text/plain", "请通过扫码页面提交内容")
            return
        }
        if (contentLength !in 0..MAX_BODY_BYTES) {
            reply(out, 413, "text/plain", "输入内容过长")
            return
        }

        val bodyText = String(
            KinoRemoteInputHttpAndHtmlSupport.readFully(input, contentLength),
            StandardCharsets.UTF_8,
        )
        val rawText: String
        val clear: Boolean
        if (isJson) {
            try {
                val obj = JSONObject(bodyText)
                rawText = obj.optString("text", "")
                clear = obj.optBoolean("clear", false)
            } catch (_: Exception) {
                reply(out, 400, "application/json", jsonError("请求格式无效"))
                return
            }
        } else {
            rawText = KinoRemoteInputHttpAndHtmlSupport.parseFormValue(bodyText, "text")
            clear = KinoRemoteInputHttpAndHtmlSupport.parseFormValue(bodyText, "clear") == "1"
        }

        val sanitized =
            if (clear) "" else sanitizeInput(rawText, spec.multiline, spec.numericPin, spec.maxChars)
        if (!clear && sanitized.isEmpty()) {
            if (isJson) reply(out, 400, "application/json", jsonError("请输入内容后再发送"))
            else reply(out, 400, "text/html", renderPage("请输入内容后再发送"))
            return
        }

        try {
            listener.onText(sanitized, clear)
            if (isJson) {
                reply(out, 200, "application/json", "{\"ok\":true}")
            } else {
                reply(out, 200, "text/html", renderPage(if (clear) "已清空电视输入框" else "已成功发送到电视"))
            }
        } catch (err: Exception) {
            val msg = err.message ?: "发送失败"
            if (isJson) reply(out, 500, "application/json", jsonError(msg))
            else reply(out, 500, "text/html", renderPage(msg))
        }
    }

    private fun renderPage(notice: String): String =
        KinoRemoteInputHttpAndHtmlSupport.renderPage(spec, fileListener != null, MAX_FILE_BYTES, notice)

    companion object {
        const val MAX_BODY_BYTES: Int = 128 * 1024
        @JvmField val MAX_FILE_BYTES: Int = LiveCatalog.MAX_BYTES
        const val DEFAULT_MAX_CHARS: Int = 8192

        private const val DEFAULT_TTL_MINUTES: Long = 10L
        private const val SOCKET_TIMEOUT_MS: Int = 30_000
        private const val MAX_LINE_BYTES: Int = 4_096
        private const val MAX_HEADERS_BYTES: Int = 16_384
        private const val HEX_DIGITS: String = "0123456789abcdef"

        @JvmStatic
        fun sanitizeInput(
            raw: String?,
            multiline: Boolean,
            numericPin: Boolean,
            maxChars: Int,
        ): String =
            KinoRemoteInputHttpAndHtmlSupport.sanitizeInput(raw, multiline, numericPin, maxChars)

        @JvmStatic
        fun sanitizeFileName(raw: String?): String =
            KinoRemoteInputHttpAndHtmlSupport.sanitizeFileName(raw)

        private fun generateHexToken(): String {
            val raw = ByteArray(16)
            SecureRandom().nextBytes(raw)
            val chars = CharArray(32)
            for (i in raw.indices) {
                val b = raw[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[b ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[b and 0x0F]
            }
            return String(chars)
        }

        private fun jsonError(message: String): String =
            try {
                JSONObject().put("ok", false).put("error", message).toString()
            } catch (_: Exception) {
                "{\"ok\":false,\"error\":\"error\"}"
            }

        @Throws(IOException::class)
        private fun reply(out: OutputStream, code: Int, contentType: String, body: String) {
            KinoLanServerRuntime.writeResponse(out, code, contentType, body, null)
        }
    }
}
