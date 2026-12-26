// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoLanServerRuntime
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Ephemeral LAN HTTP server hosting Kino's mobile web administration console.
 * Enforces an ephemeral random port, 128-bit hex path token, bounded TTL, LAN-only peers,
 * strict Host/Origin/Sec-Fetch-Site CSRF guards, and a locked-down CSP policy.
 */
internal class TvRemoteConfigServer @Throws(IOException::class) constructor(
    lanHost: String?,
    private val delegate: AdminDelegate?,
) : Closeable {
    internal interface AdminDelegate {
        @Throws(Exception::class)
        fun buildStateJson(): JSONObject

        @Throws(Exception::class)
        fun handleNavAction(body: JSONObject): JSONObject

        @Throws(Exception::class)
        fun handleSubsAction(body: JSONObject): JSONObject

        @Throws(Exception::class)
        fun handleSitesAction(body: JSONObject): JSONObject

        @Throws(Exception::class)
        fun handleVerifyAction(body: JSONObject): JSONObject

        @Throws(Exception::class)
        fun getVerifyStatusJson(): JSONObject

        @Throws(Exception::class)
        fun handleCleanAction(body: JSONObject): JSONObject

        @Throws(Exception::class)
        fun handleSettingsSave(body: JSONObject): JSONObject

        @Throws(Exception::class)
        fun handleTmdbTest(body: JSONObject): JSONObject
    }

    private val host: String = lanHost?.trim().orEmpty().ifEmpty { "127.0.0.1" }
    private val token: String = generateHexToken()
    private val serverSocket: ServerSocket = ServerSocket(0, 16, InetAddress.getByName("0.0.0.0"))
    private val port: Int = serverSocket.localPort
    private val workers: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("tv-remote-admin-http", 6, 0)

    @Volatile private var expiresAtNanos: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)
    @Volatile private var closed: Boolean = false

    init {
        val acceptThread = Thread(
            {
                while (!closed) {
                    val client =
                        try {
                            serverSocket.accept()
                        } catch (_: IOException) {
                            break
                        }
                    try {
                        workers.execute { serveClient(client) }
                    } catch (_: RejectedExecutionException) {
                        try {
                            client.close()
                        } catch (_: IOException) {
                        }
                    }
                }
            },
            "tv-remote-admin-accept",
        )
        acceptThread.isDaemon = true
        acceptThread.start()
    }

    fun url(): String = "http://$host:$port/admin/$token"

    fun port(): Int = port

    fun basePath(): String = "/admin/$token"

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(serverSocket, workers)
    }

    private fun isExpired(): Boolean = System.nanoTime() > expiresAtNanos

    private fun serveClient(client: Socket) {
        try {
            client.use { sock ->
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val out = sock.getOutputStream()
                if (!ConfigTransferServer.isAllowedLanPeer(sock.inetAddress)) {
                    writeJson(out, 403, errorJson("lan_only"))
                    return
                }
                val input = sock.getInputStream()
                val reqLine = ConfigTransferServer.line(input, 2048)
                if (reqLine.isNullOrEmpty()) return
                val parts = reqLine.split(' ')
                if (parts.size < 2) {
                    writeJson(out, 400, errorJson("bad_request"))
                    return
                }

                val method = parts[0].trim()
                val path = parts[1].trim().substringBefore('?')
                val headers = readHeaders(input)

                if (isExpired()) {
                    writeJson(out, 410, errorJson("expired"))
                    return
                }
                if (!isAllowedHost(headers["host"])) {
                    writeJson(out, 403, errorJson("host_mismatch"))
                    return
                }

                val base = basePath()
                when {
                    method == "GET" && (path == base || path == "$base/") -> {
                        writeHtml(out, 200, buildConsoleHtml(base))
                    }
                    method == "GET" && path == "$base/api/state" -> {
                        writeGetResult(out) { delegate?.buildStateJson() ?: JSONObject() }
                    }
                    method == "GET" && path == "$base/api/verify/status" -> {
                        try {
                            val status = delegate?.getVerifyStatusJson() ?: JSONObject()
                            writeJson(out, 200, wrapOk(status))
                        } catch (_: Throwable) {
                            writeJson(out, 200, errorJson("verify_status_error"))
                        }
                    }
                    method == "POST" && path.startsWith("$base/api/") -> {
                        handlePostApi(path.removePrefix("$base/api/"), headers, input, out)
                    }
                    else -> writeJson(out, 404, errorJson("not_found"))
                }
            }
        } catch (_: Throwable) {
        }
    }

    @Throws(IOException::class)
    private fun writeGetResult(out: OutputStream, block: () -> JSONObject) {
        try {
            writeJson(out, 200, wrapOk(block()))
        } catch (err: Throwable) {
            writeJson(out, 200, throwableErrorJson(err))
        }
    }

    @Throws(IOException::class)
    private fun handlePostApi(
        route: String,
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ) {
        val csrfError = validateCsrfHeaders(headers)
        if (csrfError != null) {
            writeJson(out, 403, errorJson(csrfError))
            return
        }
        if ("transfer-encoding" in headers) {
            writeJson(out, 400, errorJson("chunked_not_supported"))
            return
        }
        val contentLength =
            headers["content-length"]?.let { raw ->
                raw.trim().toIntOrNull() ?: run {
                    writeJson(out, 400, errorJson("bad_length"))
                    return
                }
            } ?: 0
        if (contentLength !in 0..MAX_BODY_BYTES) {
            writeJson(out, 413, errorJson("payload_too_large"))
            return
        }

        val rawBody = KinoLanServerRuntime.readExactUtf8(input, contentLength)
        val reqJson =
            try {
                if (rawBody.isBlank()) JSONObject() else JSONObject(rawBody)
            } catch (_: Exception) {
                writeJson(out, 400, errorJson("invalid_json"))
                return
            }

        try {
            val activeDelegate = delegate
            val response =
                if (activeDelegate == null) {
                    JSONObject().put("ok", false).put("error", "no_delegate")
                } else {
                    routePostToDelegate(activeDelegate, route, reqJson)
                }
            if (response == null) {
                writeJson(out, 404, errorJson("not_found"))
            } else {
                writeJson(out, 200, response.toString())
            }
        } catch (err: Throwable) {
            writeJson(out, 200, throwableErrorJson(err))
        }
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = HashMap<String, String>(16)
        repeat(MAX_HEADER_LINES) {
            val line = ConfigTransferServer.line(input, 4096)
            if (line.isNullOrEmpty()) return headers
            val sep = line.indexOf(':')
            if (sep > 0) {
                headers[line.substring(0, sep).trim().lowercase(Locale.ROOT)] =
                    line.substring(sep + 1).trim()
            }
        }
        return headers
    }

    private fun isAllowedHost(reqHost: String?): Boolean {
        if (reqHost == null) return false
        return reqHost.equals("$host:$port", ignoreCase = true) ||
            reqHost.equals("127.0.0.1:$port", ignoreCase = true) ||
            reqHost.equals("localhost:$port", ignoreCase = true)
    }

    private fun validateCsrfHeaders(headers: Map<String, String>): String? {
        val secFetch = headers["sec-fetch-site"]
        if (secFetch != null &&
            !secFetch.equals("same-origin", ignoreCase = true) &&
            !secFetch.equals("none", ignoreCase = true)
        ) {
            return "cross_site"
        }
        val origin = headers["origin"]
        if (origin != null) {
            val allowed =
                origin.equals("http://$host:$port", ignoreCase = true) ||
                    origin.equals("http://127.0.0.1:$port", ignoreCase = true) ||
                    origin.equals("http://localhost:$port", ignoreCase = true)
            if (!allowed) return "origin_mismatch"
        } else if (!secFetch.equals("same-origin", ignoreCase = true)) {
            return "origin_required"
        }
        return null
    }

    companion object {
        const val TTL_MS: Long = 15 * 60 * 1000L
        private const val SOCKET_TIMEOUT_MS: Int = 30_000
        private const val MAX_HEADER_LINES: Int = 64
        private const val MAX_BODY_BYTES: Int = 256 * 1024
        private const val HEX_DIGITS: String = "0123456789abcdef"
        private const val CSP_HEADER: String =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                "connect-src 'self'; frame-ancestors 'none'"

        @JvmStatic
        fun dispatchAdminApi(
            delegate: AdminDelegate?,
            method: String?,
            apiSubPath: String?,
            bodyStr: String?,
        ): String {
            if (delegate == null) return errorJson("offline")
            val route = apiSubPath?.trim().orEmpty().trimStart('/')
            return try {
                when {
                    method.equals("GET", ignoreCase = true) -> {
                        when (route) {
                            "state" -> wrapOk(delegate.buildStateJson())
                            "verify/status" -> wrapOk(delegate.getVerifyStatusJson())
                            else -> errorJson("not_found")
                        }
                    }
                    method.equals("POST", ignoreCase = true) -> {
                        val req = if (bodyStr.isNullOrBlank()) JSONObject() else JSONObject(bodyStr)
                        val res = routePostToDelegate(delegate, route, req)
                            ?: return errorJson("unknown_endpoint")
                        if (!res.has("ok")) res.put("ok", true)
                        res.toString()
                    }
                    else -> errorJson("method_not_allowed")
                }
            } catch (err: Throwable) {
                throwableErrorJson(err)
            }
        }

        @JvmStatic
        fun buildConsoleHtml(basePath: String): String =
            KinoRemoteConfigConsoleHtmlSupport.buildConsoleHtml(basePath)

        @Throws(Exception::class)
        private fun routePostToDelegate(
            delegate: AdminDelegate,
            route: String,
            body: JSONObject,
        ): JSONObject? =
            when (route) {
                "nav" -> delegate.handleNavAction(body)
                "subs" -> delegate.handleSubsAction(body)
                "sites" -> delegate.handleSitesAction(body)
                "verify" -> delegate.handleVerifyAction(body)
                "clean" -> delegate.handleCleanAction(body)
                "settings" -> delegate.handleSettingsSave(body)
                "tmdb/test" -> delegate.handleTmdbTest(body)
                else -> null
            }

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

        private fun errorJson(code: String): String = "{\"ok\":false,\"error\":\"$code\"}"

        private fun throwableErrorJson(err: Throwable): String {
            val msg = err.message?.takeIf { it.isNotBlank() } ?: err.javaClass.simpleName
            return try {
                JSONObject().put("ok", false).put("error", msg).toString()
            } catch (_: Exception) {
                errorJson("internal_error")
            }
        }

        private fun wrapOk(data: JSONObject): String =
            try {
                JSONObject().put("ok", true).put("data", data).toString()
            } catch (_: Exception) {
                "{\"ok\":true,\"data\":{}}"
            }

        @Throws(IOException::class)
        private fun writeHtml(out: OutputStream, status: Int, html: String) {
            KinoLanServerRuntime.writeResponse(
                out,
                status,
                "text/html",
                html,
                "Content-Security-Policy: $CSP_HEADER\r\n",
            )
        }

        @Throws(IOException::class)
        private fun writeJson(out: OutputStream, status: Int, json: String) {
            KinoLanServerRuntime.writeResponse(out, status, "application/json", json, null)
        }
    }
}
