// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoLanServerRuntime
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
import org.json.JSONObject

/**
 * Ephemeral LAN HTTP server hosting the All-in-One Android TV Mobile Web Admin Console.
 *
 * Security posture matches [NavCustomizeServer] and [ConfigTransferServer]: random ephemeral port,
 * 128-bit hex path token, bounded TTL, LAN-peer restriction, strict Host/Origin & Sec-Fetch-Site
 * CSRF validation, CSP header, and zero external web assets.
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

    private val host: String = if (lanHost == null || lanHost.trim().isEmpty()) "127.0.0.1" else lanHost.trim()
    private val token: String
    private val socket: ServerSocket
    private val port: Int
    private val workers: KinoLanServerRuntime.Session

    @Volatile
    private var expiresAtNanos: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)

    @Volatile
    private var closed: Boolean = false

    init {
        val rawToken = ByteArray(16)
        SecureRandom().nextBytes(rawToken)
        val tok = StringBuilder(32)
        for (b in rawToken) {
            val v = b.toInt() and 0xFF
            tok.append(HEX_LOWER[v ushr 4])
            tok.append(HEX_LOWER[v and 0x0F])
        }
        token = tok.toString()
        socket = ServerSocket(0, 16, InetAddress.getByName("0.0.0.0"))
        port = socket.localPort
        workers = KinoLanServerRuntime.openSession("tv-remote-admin-http", 6, 0)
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
                "tv-remote-admin-accept",
            )
        accept.isDaemon = true
        accept.start()
    }

    fun url(): String = "http://$host:$port/admin/$token"

    fun port(): Int = port

    fun basePath(): String = "/admin/$token"

    private fun expired(): Boolean = System.nanoTime() > expiresAtNanos

    private fun handle(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 30_000
                if (!ConfigTransferServer.isAllowedLanPeer(s.inetAddress)) {
                    writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}")
                    return
                }
                val input = s.getInputStream()
                val out = s.getOutputStream()
                val requestLine = ConfigTransferServer.line(input, 2048)
                if (requestLine.isNullOrEmpty()) return
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}")
                    return
                }
                val method = parts[0].trim()
                var path = parts[1].trim()
                val q = path.indexOf('?')
                if (q >= 0) path = path.substring(0, q)

                val headers = HashMap<String, String>()
                for (i in 0 until 64) {
                    val h = ConfigTransferServer.line(input, 4096)
                    if (h.isNullOrEmpty()) break
                    val colon = h.indexOf(':')
                    if (colon > 0) {
                        headers[h.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            h.substring(colon + 1).trim()
                    }
                }

                if (expired()) {
                    writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}")
                    return
                }

                val expectedHost = "$host:$port"
                val reqHost = headers["host"]
                if (reqHost == null ||
                    (!reqHost.equals(expectedHost, ignoreCase = true) &&
                        !reqHost.equals("127.0.0.1:$port", ignoreCase = true) &&
                        !reqHost.equals("localhost:$port", ignoreCase = true))
                ) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"host_mismatch\"}")
                    return
                }

                val base = basePath()
                if (method == "GET" && (path == base || path == "$base/")) {
                    writeHtml(out, 200, buildConsoleHtml(base))
                    return
                }
                if (method == "GET" && path == "$base/api/state") {
                    try {
                        val st = delegate?.buildStateJson() ?: JSONObject()
                        writeJson(out, 200, wrapOk(st))
                    } catch (err: Throwable) {
                        val msg =
                            err.message?.takeIf { it.trim().isNotEmpty() } ?: err.javaClass.simpleName
                        val errObj = JSONObject()
                        try {
                            errObj.put("ok", false).put("error", msg)
                        } catch (_: Exception) {
                        }
                        writeJson(out, 200, errObj.toString())
                    }
                    return
                }
                if (method == "GET" && path == "$base/api/verify/status") {
                    try {
                        val vs = delegate?.getVerifyStatusJson() ?: JSONObject()
                        writeJson(out, 200, wrapOk(vs))
                    } catch (_: Throwable) {
                        writeJson(out, 200, "{\"ok\":false,\"error\":\"verify_status_error\"}")
                    }
                    return
                }
                if (method == "POST" && path.startsWith("$base/api/")) {
                    val secFetch = headers["sec-fetch-site"]
                    if (secFetch != null &&
                        !secFetch.equals("same-origin", ignoreCase = true) &&
                        !secFetch.equals("none", ignoreCase = true)
                    ) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"cross_site\"}")
                        return
                    }
                    val origin = headers["origin"]
                    if (origin != null) {
                        if (!origin.equals("http://$expectedHost", ignoreCase = true) &&
                            !origin.equals("http://127.0.0.1:$port", ignoreCase = true) &&
                            !origin.equals("http://localhost:$port", ignoreCase = true)
                        ) {
                            writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_mismatch\"}")
                            return
                        }
                    } else if (!secFetch.equals("same-origin", ignoreCase = true)) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_required\"}")
                        return
                    }
                    if (headers.containsKey("transfer-encoding")) {
                        writeJson(out, 400, "{\"ok\":false,\"error\":\"chunked_not_supported\"}")
                        return
                    }
                    val len =
                        try {
                            val cl = headers["content-length"]
                            if (cl != null) cl.trim().toInt() else 0
                        } catch (_: NumberFormatException) {
                            writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}")
                            return
                        }
                    if (len < 0 || len > MAX_BODY) {
                        writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}")
                        return
                    }
                    val rawBody = readExact(input, len)
                    val reqJson =
                        try {
                            if (rawBody.trim().isEmpty()) JSONObject() else JSONObject(rawBody)
                        } catch (_: Exception) {
                            writeJson(out, 400, "{\"ok\":false,\"error\":\"invalid_json\"}")
                            return
                        }
                    val route = path.substring("$base/api/".length)
                    try {
                        val res = dispatchPost(route, reqJson)
                        if (res == null) {
                            writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}")
                        } else {
                            writeJson(out, 200, res.toString())
                        }
                    } catch (err: Throwable) {
                        val msg =
                            err.message?.takeIf { it.trim().isNotEmpty() } ?: err.javaClass.simpleName
                        val errObj = JSONObject()
                        try {
                            errObj.put("ok", false).put("error", msg)
                        } catch (_: Exception) {
                        }
                        writeJson(out, 200, errObj.toString())
                    }
                    return
                }
                writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}")
            }
        } catch (_: Throwable) {
        }
    }

    @Throws(Exception::class)
    private fun dispatchPost(route: String, req: JSONObject): JSONObject? {
        val activeDelegate = delegate ?: return JSONObject().put("ok", false).put("error", "no_delegate")
        return when (route) {
            "nav" -> activeDelegate.handleNavAction(req)
            "subs" -> activeDelegate.handleSubsAction(req)
            "sites" -> activeDelegate.handleSitesAction(req)
            "verify" -> activeDelegate.handleVerifyAction(req)
            "clean" -> activeDelegate.handleCleanAction(req)
            "settings" -> activeDelegate.handleSettingsSave(req)
            "tmdb/test" -> activeDelegate.handleTmdbTest(req)
            else -> null
        }
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, workers)
    }

    companion object {
        const val TTL_MS: Long = 15 * 60 * 1000L
        private const val MAX_BODY: Int = 256 * 1024
        private const val CSP: String =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                "connect-src 'self'; frame-ancestors 'none'"
        private val HEX_LOWER = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
        )

        /**
         * Stateless admin API dispatcher shared by both the ephemeral QR server and the persistent
         * global phone companion server (`/admin/api/<route>`).
         */
        @JvmStatic
        fun dispatchAdminApi(
            delegate: AdminDelegate?,
            method: String?,
            apiSubPath: String?,
            bodyStr: String?,
        ): String {
            if (delegate == null) return "{\"ok\":false,\"error\":\"offline\"}"
            var sub = apiSubPath?.trim() ?: ""
            while (sub.startsWith("/")) sub = sub.substring(1)
            try {
                if ("GET".equals(method, ignoreCase = true)) {
                    if (sub == "state") return wrapOk(delegate.buildStateJson())
                    if (sub == "verify/status") return wrapOk(delegate.getVerifyStatusJson())
                    return "{\"ok\":false,\"error\":\"not_found\"}"
                }
                if ("POST".equals(method, ignoreCase = true)) {
                    val req =
                        if (bodyStr == null || bodyStr.trim().isEmpty()) {
                            JSONObject()
                        } else {
                            JSONObject(bodyStr)
                        }
                    var res: JSONObject? =
                        when (sub) {
                            "nav" -> delegate.handleNavAction(req)
                            "subs" -> delegate.handleSubsAction(req)
                            "sites" -> delegate.handleSitesAction(req)
                            "verify" -> delegate.handleVerifyAction(req)
                            "clean" -> delegate.handleCleanAction(req)
                            "settings" -> delegate.handleSettingsSave(req)
                            "tmdb/test" -> delegate.handleTmdbTest(req)
                            else -> return "{\"ok\":false,\"error\":\"unknown_endpoint\"}"
                        }
                    if (res == null) res = JSONObject().put("ok", true)
                    if (!res.has("ok")) res.put("ok", true)
                    return res.toString()
                }
            } catch (err: Throwable) {
                val msg = err.message?.takeIf { it.trim().isNotEmpty() } ?: err.javaClass.simpleName
                try {
                    return JSONObject().put("ok", false).put("error", msg).toString()
                } catch (_: Exception) {
                }
            }
            return "{\"ok\":false,\"error\":\"method_not_allowed\"}"
        }

        private fun wrapOk(data: JSONObject): String =
            try {
                JSONObject().put("ok", true).put("data", data).toString()
            } catch (_: Exception) {
                "{\"ok\":true,\"data\":{}}"
            }

        @Throws(IOException::class)
        private fun readExact(input: InputStream, length: Int): String =
            KinoLanServerRuntime.readExactUtf8(input, length)

        @Throws(IOException::class)
        private fun writeHtml(out: OutputStream, code: Int, html: String) {
            KinoLanServerRuntime.writeResponse(
                out,
                code,
                "text/html",
                html,
                "Content-Security-Policy: $CSP\r\n",
            )
        }

        @Throws(IOException::class)
        private fun writeJson(out: OutputStream, code: Int, json: String) {
            KinoLanServerRuntime.writeResponse(out, code, "application/json", json, null)
        }

        @JvmStatic
        fun buildConsoleHtml(basePath: String): String =
            KinoRemoteConfigConsoleHtmlSupport.buildConsoleHtml(basePath)
    }
}
