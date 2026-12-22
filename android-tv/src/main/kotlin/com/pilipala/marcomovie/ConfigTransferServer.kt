// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.source.WebdavBindCrypto
import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern

/** Short-lived, token-scoped LAN configuration and sync receiver; separate from playback proxy. */
internal class ConfigTransferServer private constructor(
    @JvmField val importer: BatchImporter?,
    @JvmField val syncHandler: SyncHandler?,
    ttl: Long,
    bind: InetSocketAddress,
    @Suppress("UNUSED_PARAMETER") internalFlag: Boolean,
) : Closeable {

    fun interface Importer {
        @Throws(Exception::class)
        fun apply(address: String)
    }

    fun interface BatchImporter {
        @Throws(Exception::class)
        fun apply(address: String, appendMerge: Boolean)
    }

    fun interface FileImporter {
        @Throws(Exception::class)
        fun apply(json: String)
    }

    interface DocumentImporter {
        @Throws(Exception::class)
        fun add(name: String, bytes: ByteArray)

        @Throws(Exception::class)
        fun finish()
    }

    fun interface SyncHandler {
        @Throws(Exception::class)
        fun sync(remotePayloadJson: String?): String?
    }

    fun interface BindHandler {
        @Throws(Exception::class)
        fun handleBind(method: String, bindKey: ByteArray, requestBody: String): String?
    }

    class FramedImportResult(
        @JvmField val imported: Int,
        @JvmField val total: Int,
        @JvmField val message: String,
    )

    @Volatile @JvmField var fileImporter: FileImporter? = null
    @Volatile @JvmField var documentImporter: DocumentImporter? = null
    @Volatile @JvmField var bindHandler: BindHandler? = null
    @Volatile @JvmField var closed: Boolean = false

    @JvmField val socket: ServerSocket
    @JvmField val path: String
    @JvmField val bindKey: ByteArray
    @JvmField val expires: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttl)
    @JvmField val importing: AtomicBoolean = AtomicBoolean()
    @JvmField val applied: AtomicBoolean = AtomicBoolean()
    @JvmField val requests: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("movie-config-request", 2, 0)

    @Throws(IOException::class)
    constructor(handler: Importer?) : this(
        wrapImporter(handler),
        null,
        TimeUnit.MINUTES.toMillis(5),
        InetSocketAddress("0.0.0.0", 0),
        true,
    )

    @Throws(IOException::class)
    constructor(handler: Importer?, sync: SyncHandler?) : this(
        wrapImporter(handler),
        sync,
        TimeUnit.MINUTES.toMillis(5),
        InetSocketAddress("0.0.0.0", 0),
        true,
    )

    @Throws(IOException::class)
    constructor(handler: Importer?, ttl: Long, bind: InetSocketAddress) : this(
        wrapImporter(handler),
        null,
        ttl,
        bind,
        true,
    )

    @Throws(IOException::class)
    constructor(handler: Importer?, sync: SyncHandler?, ttl: Long, bind: InetSocketAddress) : this(
        wrapImporter(handler),
        sync,
        ttl,
        bind,
        true,
    )

    init {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val key = StringBuilder(32)
        for (b in bytes) key.append(String.format(Locale.ROOT, "%02x", b.toInt() and 255))
        path = "/configure/$key"
        bindKey = WebdavBindCrypto.generateKey()
        socket = ServerSocket()
        socket.bind(bind)
        val accept =
            Thread(
                {
                    while (!closed) {
                        try {
                            val client = socket.accept()
                            try {
                                requests.execute { serve(client) }
                            } catch (_: RejectedExecutionException) {
                                client.close()
                            }
                        } catch (_: IOException) {
                            if (!closed) close()
                        }
                    }
                },
                "movie-config-listener",
            )
        accept.isDaemon = true
        accept.start()
    }

    fun withFileImporter(handler: FileImporter?): ConfigTransferServer {
        fileImporter = handler
        return this
    }

    fun withDocuments(handler: DocumentImporter?): ConfigTransferServer {
        documentImporter = handler
        return this
    }

    fun withBindHandler(handler: BindHandler?): ConfigTransferServer {
        bindHandler = handler
        return this
    }

    fun port(): Int = socket.localPort

    fun address(host: String): String = "http://$host:${socket.localPort}$path"

    fun bindQrAddress(host: String): String = WebdavBindCrypto.buildBindQrUrl(address(host), bindKey)

    fun expired(): Boolean = closed || System.nanoTime() >= expires

    fun serve(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 20000
                val input = BufferedInputStream(s.getInputStream(), 4096)
                val out = s.getOutputStream()
                val peer = s.inetAddress
                if (!isAllowedLanPeer(peer)) {
                    reply(out, 403, "text/plain", "仅允许局域网连接")
                    return
                }
                val first = line(input, 4096).split(' ')
                if (first.size != 3) return
                val headers = HashMap<String, String>()
                var total = 0
                while (true) {
                    val row = line(input, 4096)
                    total += row.length
                    if (total > 16384) throw IOException("Header limit")
                    if (row.isEmpty()) break
                    val colon = row.indexOf(':')
                    if (colon > 0) {
                        headers[row.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            row.substring(colon + 1).trim()
                    }
                }
                val proxied =
                    peer != null &&
                        peer.isLoopbackAddress &&
                        isValidInternalProxySecret(headers["x-kino-proxy-secret"])
                var reqPath = first[1]
                val qIdx = reqPath.indexOf('?')
                if (qIdx >= 0) reqPath = reqPath.substring(0, qIdx)
                val isRootPage = reqPath == path || (proxied && reqPath == "/")
                val isSyncRequest =
                    syncHandler != null && (reqPath == "$path/sync" || (proxied && reqPath == "/sync"))
                val isBindRequest =
                    bindHandler != null && (reqPath == "$path/bind" || (proxied && reqPath == "/bind"))
                val uploadScript =
                    documentImporter != null &&
                        (reqPath == "$path/upload.js" || (proxied && reqPath == "/upload.js"))
                val batch =
                    documentImporter != null &&
                        (reqPath == "$path/files" || (proxied && reqPath == "/files"))
                if (!isRootPage && !isSyncRequest && !isBindRequest && !uploadScript && !batch) {
                    reply(out, 404, "text/plain", "页面不存在")
                    return
                }
                if (expired()) {
                    reply(out, 410, "text/plain", "二维码已过期，请在设备上重新打开")
                    return
                }
                val host = headers["host"] ?: ""
                if (!KinoCompanionHttpSupport.isAllowedLanHostHeader(host, s.localAddress?.hostAddress, socket.localPort)) {
                    reply(out, 403, "text/plain", "请使用设备上的二维码地址")
                    return
                }
                if (isBindRequest) {
                    serveBind(first[0], headers, input, out)
                    return
                }
                if (isSyncRequest) {
                    serveSync(first[0], headers, host, input, out)
                    return
                }
                if (uploadScript) {
                    if ("GET" == first[0]) {
                        reply(out, 200, "application/javascript", uploadScript())
                    } else {
                        reply(out, 405, "text/plain", "请求方式不支持")
                    }
                    return
                }
                if (!batch && first[0] == "GET") {
                    reply(
                        out,
                        200,
                        "text/html",
                        if (importer == null) syncOnlyPage() else page("", proxied),
                        proxied,
                    )
                    return
                }
                if (importer == null) {
                    reply(out, 405, "text/plain", "此接收码仅用于局域网多端同步")
                    return
                }
                if (first[0] != "POST") {
                    reply(out, 405, "text/plain", "请求方式不支持")
                    return
                }
                val origin = headers["origin"]
                if (origin != null && origin != "http://$host") {
                    reply(out, 403, "text/plain", "页面来源不匹配")
                    return
                }
                val contentType = headers["content-type"] ?: ""
                if (batch) {
                    receiveDocuments(headers, input, out)
                    return
                }
                val activeFileImporter = fileImporter
                val file = activeFileImporter != null && "application/json".equals(contentType, ignoreCase = true)
                if ((!file && !contentType.startsWith("application/x-www-form-urlencoded")) ||
                    headers.containsKey("transfer-encoding")
                ) {
                    reply(out, 415, "text/plain", "请使用配置页面提交")
                    return
                }
                val length =
                    try {
                        (headers["content-length"] ?: "-1").toInt()
                    } catch (_: NumberFormatException) {
                        -1
                    }
                if (length <= 0 || length > (if (file) 4 * 1024 * 1024 else 32768)) {
                    reply(out, 413, "text/plain", "内容为空或超出大小限制")
                    return
                }
                val body = ByteArray(length)
                var n = 0
                while (n < length) {
                    val got = input.read(body, n, length - n)
                    if (got < 0) throw EOFException()
                    n += got
                }
                var address = ""
                var appendMerge = false
                if (!file) {
                    for (pair in String(body, StandardCharsets.UTF_8).split('&')) {
                        val p = pair.split('=', limit = 2)
                        val field = URLDecoder.decode(p[0], "UTF-8")
                        if (field == "address" && p.size == 2) {
                            address = URLDecoder.decode(p[1], "UTF-8").trim()
                        } else if (field == "merge" && p.size == 2) {
                            val mv = URLDecoder.decode(p[1], "UTF-8").trim()
                            appendMerge =
                                "1" == mv ||
                                    "true".equals(mv, ignoreCase = true) ||
                                    "on".equals(mv, ignoreCase = true)
                        }
                    }
                    try {
                        address = SubscriptionManager.validateTransferAddressInput(address)
                    } catch (_: Exception) {
                        reply(
                            out,
                            400,
                            "text/html",
                            page("请输入有效的 HTTP 或 HTTPS 配置地址（多源请每行粘贴一个地址）", proxied),
                            proxied,
                        )
                        return
                    }
                }
                if (applied.get()) {
                    reply(out, 409, "text/html", page("电视已完成导入，请关闭此页面", proxied), proxied)
                    return
                }
                if (!importing.compareAndSet(false, true)) {
                    reply(out, 409, "text/html", page("正在导入，请稍候查看电视", proxied), proxied)
                    return
                }
                try {
                    if (applied.get()) {
                        reply(out, 409, "text/html", page("电视已完成导入，请关闭此页面", proxied), proxied)
                        return
                    }
                    if (expired()) throw IOException()
                    if (file && activeFileImporter != null) {
                        activeFileImporter.apply(String(body, StandardCharsets.UTF_8))
                    } else {
                        importer.apply(address, appendMerge)
                    }
                    applied.set(true)
                    reply(out, 200, "text/html", page("配置已导入电视，可以关闭此页面", proxied), proxied)
                } catch (_: Exception) {
                    reply(out, 400, "text/html", page("导入未完成，请检查配置地址与电视网络后重试", proxied), proxied)
                } finally {
                    importing.set(false)
                }
            }
        } catch (_: Exception) {
        }
    }

    @Throws(IOException::class)
    private fun receiveDocuments(
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ) {
        val docImporter = documentImporter
        if (docImporter == null ||
            !"application/octet-stream".equals(headers["content-type"], ignoreCase = true) ||
            headers.containsKey("transfer-encoding")
        ) {
            reply(out, 415, "text/plain", "请使用配置页面选择文件")
            return
        }
        var remaining =
            try {
                (headers["content-length"] ?: "-1").toLong()
            } catch (_: NumberFormatException) {
                -1L
            }
        if (remaining <= 0L) {
            reply(out, 400, "text/plain", "请选择文件")
            return
        }
        if (applied.get() || !importing.compareAndSet(false, true)) {
            reply(out, 409, "text/plain", "本次扫码已导入或正在导入文件")
            return
        }
        var good = 0
        var total = 0
        val details = StringBuilder()
        try {
            if (applied.get() || expired()) {
                reply(out, 409, "text/plain", "本次扫码已结束")
                return
            }
            while (remaining > 0L) {
                if (expired()) throw IOException("扫码已过期")
                val row = line(input, 4096)
                remaining -= row.length + 1L
                val space = row.indexOf(' ')
                if (space <= 0) throw IOException("文件信息不完整")
                val size = row.substring(0, space).toInt()
                val name = URLDecoder.decode(row.substring(space + 1), "UTF-8")
                if (name.isEmpty() ||
                    name.length > 255 ||
                    size <= 0 ||
                    size > MAX_FILE_BYTES ||
                    size > remaining ||
                    RX_BAD_NAME.matcher(name).matches()
                ) {
                    throw IOException("文件名称或大小无效")
                }
                val bytes = ByteArray(size)
                DataInputStream(input).readFully(bytes)
                remaining -= size
                total++
                try {
                    docImporter.add(name, bytes)
                    good++
                } catch (error: Exception) {
                    details.append("\n")
                        .append(name)
                        .append("：")
                        .append(error.message ?: "无法导入")
                }
            }
        } catch (_: Exception) {
            details.append("\n").append("传输未完成，请重新选择剩余文件")
        } finally {
            if (good > 0) {
                applied.set(true)
                try {
                    docImporter.finish()
                } catch (_: Exception) {
                    details.append("\n片源已保存，刷新失败")
                }
            }
            importing.set(false)
        }
        reply(
            out,
            if (good == 0) 400 else 200,
            "text/plain",
            "已导入 $good/$total 个文件$details",
        )
    }

    @Throws(IOException::class)
    private fun serveSync(
        method: String,
        headers: Map<String, String>,
        host: String,
        input: InputStream,
        out: OutputStream,
    ) {
        val handler = syncHandler ?: run {
            reply(out, 404, "text/plain", "页面不存在")
            return
        }
        val origin = headers["origin"]
        if (origin != null && origin != "http://$host") {
            reply(out, 403, "text/plain", "来源不匹配")
            return
        }
        if ("GET" == method) {
            if (!importing.compareAndSet(false, true)) {
                reply(out, 409, "text/plain", "正在同步中，请稍候")
                return
            }
            try {
                if (expired()) throw IOException("Session expired")
                val payload = handler.sync(null)
                reply(out, 200, "application/json", payload ?: "{}")
            } catch (_: Exception) {
                reply(out, 500, "text/plain", "读取本机同步数据失败")
            } finally {
                importing.set(false)
            }
            return
        }
        if ("POST" != method) {
            reply(out, 405, "text/plain", "请求方式不支持")
            return
        }
        val contentType = (headers["content-type"] ?: "").lowercase(Locale.ROOT)
        if (!contentType.startsWith("application/json") || headers.containsKey("transfer-encoding")) {
            reply(out, 415, "text/plain", "仅接受 JSON 同步数据")
            return
        }
        val length =
            try {
                (headers["content-length"] ?: "-1").toInt()
            } catch (_: NumberFormatException) {
                -1
            }
        if (length < 0 || length > MAX_SYNC_BYTES) {
            reply(out, 413, "text/plain", "同步数据超出大小限制")
            return
        }
        val body = ByteArray(length)
        var n = 0
        while (n < length) {
            val got = input.read(body, n, length - n)
            if (got < 0) throw EOFException()
            n += got
        }
        if (!importing.compareAndSet(false, true)) {
            reply(out, 409, "text/plain", "正在同步中，请稍候")
            return
        }
        try {
            if (expired()) throw IOException("Session expired")
            val merged = handler.sync(String(body, StandardCharsets.UTF_8))
            reply(out, 200, "application/json", merged ?: "{}")
        } catch (_: Exception) {
            reply(out, 400, "text/plain", "同步合并失败")
        } finally {
            importing.set(false)
        }
    }

    @Throws(IOException::class)
    private fun serveBind(
        method: String,
        headers: Map<String, String>,
        input: InputStream,
        out: OutputStream,
    ) {
        val handler = bindHandler ?: run {
            reply(out, 404, "text/plain", "页面不存在")
            return
        }
        val origin = headers["origin"]
        if (!origin.isNullOrEmpty()) {
            reply(out, 403, "text/plain", "禁止跨站绑定")
            return
        }
        var bodyStr = ""
        if ("POST" == method) {
            val contentType = (headers["content-type"] ?: "").lowercase(Locale.ROOT)
            if (!contentType.startsWith("application/json") || headers.containsKey("transfer-encoding")) {
                reply(out, 415, "text/plain", "仅接受 JSON 绑定请求")
                return
            }
            val length =
                try {
                    (headers["content-length"] ?: "-1").toInt()
                } catch (_: NumberFormatException) {
                    -1
                }
            if (length < 2 || length > 65536) {
                reply(out, 413, "text/plain", "绑定请求大小不合法")
                return
            }
            val body = ByteArray(length)
            var n = 0
            while (n < length) {
                val got = input.read(body, n, length - n)
                if (got < 0) throw EOFException()
                n += got
            }
            bodyStr = String(body, StandardCharsets.UTF_8)
        } else if ("GET" != method) {
            reply(out, 405, "text/plain", "请求方式不支持")
            return
        }
        try {
            if (expired()) throw IOException("Session expired")
            val resp = handler.handleBind(method, bindKey, bodyStr)
            reply(out, 200, "application/json", resp ?: "{}")
        } catch (_: Exception) {
            reply(out, 400, "text/plain", "绑定处理失败")
        }
    }

    fun page(note: String): String = page(note, false)

    fun page(note: String, proxied: Boolean): String {
        val scriptSrc = if (proxied) "upload.js" else "$path/upload.js"
        return "<!doctype html><html lang=zh-CN><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Kino 配置</title><style>body{margin:0;background:#0d0e12;color:#f5f5f7;font:16px system-ui;padding:22px}main{max-width:520px;margin:2vh auto}h1{font-size:26px;margin:0 0 10px}p{line-height:1.65;color:#b4b6be;font-size:14px}textarea,button{box-sizing:border-box;width:100%;border:0;border-radius:16px;padding:14px 16px;font:inherit;margin:8px 0}textarea{background:#1b1d24;color:#f5f5f7;border:1px solid #2c2f3a;min-height:112px;resize:vertical}button{background:#f5f5f7;color:#101013;font-weight:600;cursor:pointer}button:disabled{opacity:.5}label.opt{display:flex;align-items:center;gap:10px;color:#d8dce6;font-size:14px;margin:6px 2px 10px}label.opt input{width:18px;height:18px}.card{margin-top:18px;padding:16px;border-radius:16px;background:#16181f;border:1px solid #2a2d38}.card h2{margin:0 0 6px;font-size:16px;color:#f5f5f7}.card p{margin:0 0 10px;font-size:13px;color:#a0a4b0}input[type=file]{display:block;width:100%;box-sizing:border-box;padding:12px;border-radius:12px;background:#1e2029;color:#e5e7eb;border:1px dashed #3e4252;font-size:13px;margin:8px 0}.note{color:#e5e7eb;font-weight:500}#result{white-space:pre-wrap;font-size:13px;color:#d1d5db;margin:8px 0 0;line-height:1.6}</style><main><h1>Kino 扫码传源</h1><p>粘贴 1 个或多个自行获取的配置地址到下方（每行一个，可选「分组名,网址」格式），多源导入将自动按源分组。</p><p class=note>" +
            note +
            "</p><form method=post accept-charset=UTF-8><textarea name=address required maxlength=16384 autocomplete=off autocapitalize=off spellcheck=false placeholder='粘贴配置地址，支持多行导入多个源，如：&#10;源A,https://source-a.example/a.json&#10;源B,https://source-b.example/b.json'></textarea><label class=opt><input type=checkbox name=merge value=1 checked>保留电视已有片源并追加新源（默认开启）</label><button>导入网址到电视</button></form><section class=card><h2>上传本地文件到电视</h2><p>支持 .zip / .py / .json / .js / .mjs / .txt / .m3u / .m3u8，可多选（单文件最大 28 MB）。</p><input type=file id=cfg multiple accept='.zip,.py,.json,.js,.mjs,.txt,.m3u,.m3u8'><button type=button id=send>上传并导入所选文件</button><pre id=result role=status></pre></section>" +
            "<script src='" +
            scriptSrc +
            "'></script><p>本产品仅为工具，不内置影视资源。此页面只在本次扫码配置期间可用。</p></main></html>"
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, requests)
    }

    companion object {
        private val RX_BAD_NAME = Pattern.compile("(?s).*[\\p{Cntrl}/\\\\].*")
        const val MAX_SYNC_BYTES: Int = 8 * 1024 * 1024
        const val MAX_FILE_BYTES: Int = 28 * 1024 * 1024

        @JvmField val INTERNAL_PROXY_SECRET: String = generateInternalProxySecret()

        private fun wrapImporter(handler: Importer?): BatchImporter? {
            if (handler == null) return null
            return BatchImporter { address, _ -> handler.apply(address) }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun withBatchImporter(handler: BatchImporter?, sync: SyncHandler?): ConfigTransferServer =
            ConfigTransferServer(
                handler,
                sync,
                TimeUnit.MINUTES.toMillis(5),
                InetSocketAddress("0.0.0.0", 0),
                true,
            )

        private fun generateInternalProxySecret(): String {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            val sb = StringBuilder(32)
            for (b in bytes) sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xff))
            return sb.toString()
        }

        @JvmStatic
        fun isValidInternalProxySecret(candidate: String?): Boolean {
            if (candidate.isNullOrEmpty()) return false
            return MessageDigest.isEqual(
                INTERNAL_PROXY_SECRET.toByteArray(StandardCharsets.UTF_8),
                candidate.toByteArray(StandardCharsets.UTF_8),
            )
        }

        @JvmStatic
        fun isAllowedLanPeer(peer: InetAddress?): Boolean {
            if (peer == null) return false
            if (peer.isSiteLocalAddress || peer.isLoopbackAddress || peer.isLinkLocalAddress) {
                return true
            }
            val raw = peer.address
            if (raw != null && raw.size == 4) {
                val b0 = raw[0].toInt() and 0xff
                val b1 = raw[1].toInt() and 0xff
                if (b0 == 100 && b1 in 64..127) return true
            }
            if (raw != null && raw.size == 16 && (raw[0].toInt() and 0xfe) == 0xfc) {
                return true
            }
            return false
        }

        @JvmStatic
        fun importFramedDocuments(payload: ByteArray?, importer: DocumentImporter): FramedImportResult {
            if (payload == null || payload.isEmpty()) {
                return FramedImportResult(0, 0, "请选择文件")
            }
            var good = 0
            var total = 0
            val details = StringBuilder()
            var remaining = payload.size.toLong()
            try {
                ByteArrayInputStream(payload).use { input ->
                    while (remaining > 0L) {
                        val row = line(input, 4096)
                        remaining -= row.length + 1L
                        val space = row.indexOf(' ')
                        if (space <= 0) throw IOException("文件信息不完整")
                        val size = row.substring(0, space).toInt()
                        val name = URLDecoder.decode(row.substring(space + 1), "UTF-8")
                        if (name.isEmpty() ||
                            name.length > 255 ||
                            size <= 0 ||
                            size > MAX_FILE_BYTES ||
                            size > remaining ||
                            RX_BAD_NAME.matcher(name).matches()
                        ) {
                            throw IOException("文件名称或大小无效")
                        }
                        val bytes = ByteArray(size)
                        DataInputStream(input).readFully(bytes)
                        remaining -= size
                        total++
                        try {
                            importer.add(name, bytes)
                            good++
                        } catch (error: Exception) {
                            details.append("\n")
                                .append(name)
                                .append("：")
                                .append(error.message ?: "无法导入")
                        }
                    }
                }
            } catch (_: Exception) {
                details.append("\n").append("传输未完成，请重新选择剩余文件")
            } finally {
                if (good > 0) {
                    try {
                        importer.finish()
                    } catch (_: Exception) {
                        details.append("\n片源已保存，刷新失败")
                    }
                }
            }
            return FramedImportResult(good, total, "已导入 $good/$total 个文件$details")
        }

        @JvmStatic
        fun syncOnlyPage(): String =
            "<!doctype html><html lang=zh-CN><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Kino 局域网同步</title><style>body{margin:0;background:#101013;color:#f5f5f7;font:17px system-ui;padding:28px}main{max-width:520px;margin:8vh auto}h1{font-size:28px}p{line-height:1.7;color:#bfbfc7}code{display:block;background:#22232a;padding:14px;border-radius:12px;color:#5ac8fa;word-break:break-all}</style><main><h1>Kino 局域网同步已就绪</h1><p>请复制当前浏览器地址栏链接，在另一台设备的 Kino「设置 → 多端网络同步 → 连接局域网其他设备」中粘贴并点击同步。</p></main></html>"

        @JvmStatic
        @Throws(IOException::class)
        fun line(input: InputStream, max: Int): String {
            val b = ByteArrayOutputStream()
            while (true) {
                val c = input.read()
                if (c == -1) break
                if (c == '\n'.code) break
                if (c != '\r'.code) b.write(c)
                if (b.size() > max) throw IOException("Line limit")
            }
            return String(b.toByteArray(), StandardCharsets.ISO_8859_1)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun reply(out: OutputStream, code: Int, type: String, text: String) {
            reply(out, code, type, text, false)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun reply(out: OutputStream, code: Int, type: String, text: String, allowFrameSelf: Boolean) {
            val framePolicy = if (allowFrameSelf) "'self'" else "'none'"
            KinoLanServerRuntime.writeResponse(
                out,
                code,
                type,
                text,
                "Referrer-Policy: same-origin\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; connect-src 'self'; form-action 'self'; frame-ancestors $framePolicy\r\n",
            )
        }

        @JvmStatic
        fun uploadScript(): String =
            "document.getElementById('send').onclick=function(){" +
                "var files=document.getElementById('cfg').files,s=document.getElementById('result'),b=this,parts=[],errors=[];" +
                "for(var i=0;i<files.length;i++){var f=files[i];if(!f.size||f.size>" +
                MAX_FILE_BYTES +
                "){errors.push(f.name+'：文件为空或超过 28 MB');continue;}parts.push(f.size+' '+encodeURIComponent(f.name)+'\\n',f);}" +
                "if(!parts.length){s.textContent=errors.join('\\n')||'请选择文件';return;}" +
                "b.disabled=true;s.textContent='正在上传并导入…';var x=new XMLHttpRequest();" +
                "var base=location.pathname.replace(/\\/+$/,'');" +
                "x.open('POST',base+'/files');x.setRequestHeader('Content-Type','application/octet-stream');" +
                "x.upload.onprogress=function(e){if(e.lengthComputable&&e.total>0){var pct=Math.min(99,Math.round(e.loaded*100/e.total));s.textContent='正在上传 '+pct+'%…';}};" +
                "x.onloadend=function(){b.disabled=x.status===200;s.textContent=[x.responseText||'传输中断，请重试'].concat(errors).join('\\n');};" +
                "x.send(new Blob(parts));};"
    }
}
