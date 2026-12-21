// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.frostwire.jlibtorrent.AlertListener
import com.frostwire.jlibtorrent.FileStorage
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.TorrentFlags
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import com.frostwire.jlibtorrent.alerts.AddTorrentAlert
import com.frostwire.jlibtorrent.alerts.Alert
import com.frostwire.jlibtorrent.alerts.AlertType
import com.frostwire.jlibtorrent.alerts.MetadataReceivedAlert
import com.frostwire.jlibtorrent.alerts.TorrentErrorAlert
import com.frostwire.jlibtorrent.swig.settings_pack
import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A single, cancellable torrent playback session. HTTP never serves unverified pieces. */
class MagnetStream @Throws(IOException::class) constructor(
    @JvmField val listener: Listener,
    directory: File,
    @JvmField val main: Handler?,
) : Closeable {

    fun interface Selection {
        fun select(listIndex: Int)
    }

    interface Listener {
        fun progress(message: String) {}

        /** Override to show a file picker; selection indexes refer to this filtered video list. */
        fun files(files: List<MediaFile>, suggestedIndex: Int, selection: Selection) {
            selection.select(suggestedIndex)
        }

        fun ready(url: String, mime: String, name: String)

        fun error(message: String)
    }

    class MediaFile(
        @JvmField val torrentIndex: Int,
        @JvmField val name: String,
        @JvmField val size: Long,
    ) {
        @JvmField val mime: String = mime(name)
    }

    @JvmField val directory: File = directory.canonicalFile
    @JvmField val closed = AtomicBoolean()
    @JvmField val errorSent = AtomicBoolean()
    @JvmField val control: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("kino-torrent-control", 1, 64)
    @JvmField val clients: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("kino-torrent-http", 4, 0)
    @JvmField val sockets: MutableSet<Socket> =
        Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    @JvmField val added = CountDownLatch(1)
    @JvmField val metadata = CountDownLatch(1)
    @JvmField val chosen = CountDownLatch(1)
    @JvmField val token: String = UUID.randomUUID().toString()

    @JvmField @Volatile var session: SessionManager? = null
    @JvmField @Volatile var handle: TorrentHandle? = null
    @JvmField @Volatile var info: TorrentInfo? = null
    @JvmField @Volatile var server: ServerSocket? = null
    @JvmField @Volatile var selected: MediaFile? = null
    @JvmField @Volatile var selection: Int = -1
    @JvmField @Volatile var nativeFailure: String? = null
    @JvmField @Volatile var ready: Boolean = false
    @JvmField @Volatile var selectedOffset: Long = 0L
    @JvmField @Volatile var pieceLength: Int = 0

    init {
        if (!this.directory.mkdirs() && !this.directory.isDirectory) {
            throw IOException("无法创建磁力播放缓存")
        }
    }

    @Throws(IOException::class)
    private constructor(context: Context, listener: Listener) : this(
        listener,
        File(
            context.applicationContext.cacheDir,
            "magnet-streams/session-${UUID.randomUUID()}",
        ),
        Handler(Looper.getMainLooper()),
    )

    fun dispatch(callback: Runnable) {
        if (closed.get()) return
        if (main == null) {
            if (!closed.get()) callback.run()
        } else {
            main.post {
                if (!closed.get()) callback.run()
            }
        }
    }

    fun status(message: String) {
        dispatch(Runnable { listener.progress(message) })
    }

    fun begin(magnet: String?, fixtureSettings: SessionParams?) {
        try {
            if (magnet == null ||
                !magnet.regionMatches(0, "magnet:?", 0, 8, ignoreCase = true) ||
                magnet.length > 32768
            ) {
                throw IOException("磁力地址格式不正确")
            }
            status("正在连接磁力网络，获取影片文件列表…")
            val params = fixtureSettings ?: SessionParams()
            params.setPosixDiskIO()
            val settings = params.settings
            settings.connectionsLimit(60)
            settings.activeDownloads(1)
            settings.activeSeeds(0)
            settings.uploadRateLimit(128 * 1024)
            settings.setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), false)
            settings.setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), false)
            // Bound metadata and peer bookkeeping on a television with little RAM.
            settings.setInteger(
                settings_pack.int_types.max_metadata_size.swigValue(),
                8 * 1024 * 1024,
            )
            settings.setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), 500)
            params.settings = settings
            val sm = SessionManager(false)
            session = sm
            sm.addListener(
                object : AlertListener {
                    override fun types(): IntArray =
                        intArrayOf(
                            AlertType.ADD_TORRENT.swig(),
                            AlertType.METADATA_RECEIVED.swig(),
                            AlertType.TORRENT_ERROR.swig(),
                        )

                    override fun alert(alert: Alert<*>) {
                        try {
                            if (closed.get()) return
                            // Alert handles borrow storage from the native alert queue.
                            // Reacquire an owned handle before keeping it past callback.
                            when (alert) {
                                is AddTorrentAlert -> {
                                    if (alert.error().value() != 0) {
                                        nativeFailure = alert.error().message()
                                        added.countDown()
                                        metadata.countDown()
                                        return
                                    }
                                    val found = sm.find(alert.params().infoHashes.best)
                                        ?: throw IOException("Native torrent handle is unavailable")
                                    handle = found
                                    found.unsetFlags(
                                        TorrentFlags.AUTO_MANAGED.or_(TorrentFlags.PAUSED),
                                    )
                                    found.resume()
                                    added.countDown()
                                }
                                is MetadataReceivedAlert -> {
                                    var h = handle
                                    if (h == null) {
                                        h = sm.find(alert.handle().infoHash())
                                        handle = h
                                    }
                                    if (h != null) {
                                        info = h.torrentFile()
                                    }
                                    metadata.countDown()
                                }
                                is TorrentErrorAlert -> {
                                    nativeFailure = alert.error().message()
                                    added.countDown()
                                    metadata.countDown()
                                }
                            }
                        } catch (error: Throwable) {
                            AppLog.w("MagnetStream", "alert callback failed", error)
                            nativeFailure = error.javaClass.simpleName
                            added.countDown()
                            metadata.countDown()
                        }
                    }
                },
            )
            sm.start(params)
            checkOpen()
            // Metadata is exchanged while payload downloading remains disabled.
            sm.download(
                magnet,
                directory,
                TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.SEQUENTIAL_DOWNLOAD),
            )
            if (!added.await(30, TimeUnit.SECONDS)) throw IOException("磁力任务创建超时")
            checkNative()
            if (!metadata.await(METADATA_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                throw IOException("暂未取得磁力文件列表，请检查是否有可连接的分享者")
            }
            checkNative()
            checkOpen()
            if (info == null) {
                val h = handle
                if (h != null) info = h.torrentFile()
            }
            val currentInfo = info
            if (currentInfo == null || !currentInfo.isValid) {
                throw IOException("磁力来源没有返回有效文件列表")
            }
            val files = videoFiles(currentInfo)
            if (files.isEmpty()) throw IOException("这个磁力任务中没有可播放的视频文件")
            var largest = 0
            for (i in 1 until files.size) {
                if (files[i].size > files[largest].size) largest = i
            }
            val suggested = largest
            val choices = Collections.unmodifiableList(files)
            status("请选择要播放的视频文件")
            dispatch(
                Runnable {
                    listener.files(
                        choices,
                        suggested,
                        Selection { index ->
                            if (index < 0 || index >= choices.size || closed.get()) return@Selection
                            if (selection < 0) {
                                selection = index
                                chosen.countDown()
                            }
                        },
                    )
                },
            )
            if (!chosen.await(5, TimeUnit.MINUTES)) throw IOException("尚未选择磁力中的视频文件")
            checkOpen()
            val sel = choices[selection]
            selected = sel
            if (sel.size > maxOf(0L, directory.usableSpace - 64L * 1024 * 1024)) {
                throw IOException("电视缓存空间不足以保存这个视频，请选择较小的文件")
            }
            selectPayload()
            startServer()
            status("正在缓冲磁力视频…")
            val initialBytes = minOf(sel.size, 512L * 1024L)
            var position = 0L
            while (position < initialBytes) {
                val piece = pieceAt(position)
                awaitPiece(piece, PIECE_TIMEOUT_MS)
                position =
                    minOf(initialBytes, ((piece + 1).toLong() * pieceLength) - selectedOffset)
            }
            checkOpen()
            ready = true
            val srv = server ?: throw IOException("磁力本地播放服务未启动")
            val url =
                "http://127.0.0.1:${srv.localPort}/stream/$token/" +
                    URLEncoder.encode(sel.name, "UTF-8").replace("+", "%20")
            dispatch(Runnable { listener.ready(url, sel.mime, sel.name) })
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            if (!closed.get()) fail("磁力播放已取消")
        } catch (error: Throwable) {
            AppLog.w("MagnetStream", "magnet session failed", error)
            if (!closed.get()) {
                fail(
                    if (error is IOException) error.message
                    else "磁力引擎无法启动：${error.javaClass.simpleName}",
                )
            }
        }
    }

    @Throws(IOException::class)
    fun videoFiles(torrent: TorrentInfo): List<MediaFile> {
        val storage = torrent.files()
        val count = storage.numFiles()
        if (count <= 0 || count > MAX_FILES) throw IOException("磁力文件数量超出播放器限制")
        val media = ArrayList<MediaFile>()
        for (i in 0 until count) {
            val path = storage.filePath(i)
            validateRelativePath(directory, path)
            if (storage.fileAbsolutePath(i) ||
                storage.fileFlags(i).and_(FileStorage.FLAG_SYMLINK).to_int() != 0
            ) {
                throw IOException("磁力文件包含不支持的路径")
            }
            if (storage.padFileAt(i) || storage.fileSize(i) <= 0) continue
            if (videoName(path)) media.add(MediaFile(i, path, storage.fileSize(i)))
        }
        return media
    }

    @Throws(IOException::class)
    fun selectPayload() {
        val currentInfo = info ?: throw IOException("磁力来源没有返回有效文件列表")
        val sel = selected ?: throw IOException("尚未选择磁力中的视频文件")
        val h = handle ?: throw IOException("磁力任务句柄不可用")
        val files = currentInfo.files()
        pieceLength = currentInfo.pieceLength()
        if (pieceLength <= 0 || pieceLength > 64 * 1024 * 1024) {
            throw IOException("磁力分片大小不受支持")
        }
        selectedOffset = files.fileOffset(sel.torrentIndex)
        val priorities = Priority.array(Priority.IGNORE, files.numFiles())
        priorities[sel.torrentIndex] = Priority.NORMAL
        h.prioritizeFiles(priorities)
        h.unsetFlags(
            TorrentFlags.UPLOAD_MODE.or_(TorrentFlags.AUTO_MANAGED).or_(TorrentFlags.PAUSED),
        )
        h.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        h.resume()
        prioritize(pieceAt(0))
        val last = pieceAt(sel.size - 1)
        h.piecePriority(last, Priority.SEVEN)
        h.setPieceDeadline(last, 1500)
    }

    fun pieceAt(filePosition: Long): Int {
        return ((selectedOffset + filePosition) / pieceLength).toInt()
    }

    fun prioritize(first: Int) {
        val h = handle ?: return
        val sel = selected ?: return
        if (info == null) return
        val last = pieceAt(sel.size - 1)
        val end = minOf(last, first + 12)
        for (piece in first..end) {
            if (!h.havePiece(piece)) {
                h.piecePriority(piece, Priority.SEVEN)
                h.setPieceDeadline(piece, (piece - first) * 150)
            }
        }
    }

    @Throws(IOException::class, InterruptedException::class)
    fun awaitPiece(piece: Int, timeout: Long) {
        val until = (System.nanoTime() / 1_000_000L) + timeout
        prioritize(piece)
        while (!closed.get()) {
            checkNative()
            val h = handle
            if (h != null && h.isValid && h.havePiece(piece)) return
            if ((System.nanoTime() / 1_000_000L) >= until) {
                throw IOException("视频分片缓冲超时，暂时没有可用的分享者")
            }
            Thread.sleep(80)
        }
        throw IOException("磁力播放已关闭")
    }

    @Throws(IOException::class)
    fun checkOpen() {
        if (closed.get()) throw IOException("磁力播放已关闭")
    }

    @Throws(IOException::class)
    fun checkNative() {
        val failure = nativeFailure
        if (failure != null) throw IOException("磁力任务错误：$failure")
    }

    @Throws(IOException::class)
    fun startServer() {
        val srv = ServerSocket()
        srv.reuseAddress = true
        srv.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        server = srv
        val accept =
            daemon("torrent-http-accept").newThread {
                while (!closed.get()) {
                    try {
                        val socket = srv.accept()
                        sockets.add(socket)
                        try {
                            clients.execute { serve(socket) }
                        } catch (_: RejectedExecutionException) {
                            sockets.remove(socket)
                            socket.close()
                        }
                    } catch (_: IOException) {
                        if (!closed.get()) fail("磁力本地播放服务已中断")
                    }
                }
            }
        accept.start()
    }

    fun serve(socket: Socket) {
        var headersSent = false
        try {
            socket.soTimeout = 15000
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val request = readLine(input, 4096)
            val fields = request.split(' ')
            if (fields.size != 3 || (fields[0] != "GET" && fields[0] != "HEAD")) {
                reply(output, 405, "Method Not Allowed", "")
                return
            }
            if (!fields[1].startsWith("/stream/$token/")) {
                reply(output, 404, "Not Found", "")
                return
            }
            val headers = HashMap<String, String>()
            var bytes = 0
            while (true) {
                val line = readLine(input, 8192)
                bytes += line.length
                if (bytes > 32768) throw IOException("HTTP headers exceed limit")
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                        line.substring(colon + 1).trim()
                }
            }
            val sel = selected
            if (sel == null) {
                reply(output, 503, "Service Unavailable", "")
                return
            }
            val range = parseRange(headers["range"], sel.size)
            if (range == null) {
                reply(
                    output,
                    416,
                    "Range Not Satisfiable",
                    "Content-Range: bytes */${sel.size}\r\n",
                )
                return
            }
            val start = range[0]
            val end = range[1]
            val partial = headers.containsKey("range")
            // Wait before emitting headers so an unavailable first piece produces
            // a truthful retryable HTTP error rather than a fake empty video.
            if (fields[0] == "GET") awaitPiece(pieceAt(start), PIECE_TIMEOUT_MS)
            val head =
                "HTTP/1.1 " +
                    (if (partial) "206 Partial Content" else "200 OK") +
                    "\r\nConnection: close\r\nAccept-Ranges: bytes\r\nContent-Type: " +
                    sel.mime +
                    "\r\nContent-Length: " +
                    (end - start + 1) +
                    "\r\nCache-Control: no-store\r\n" +
                    (if (partial) "Content-Range: bytes $start-$end/${sel.size}\r\n" else "") +
                    "\r\n"
            output.write(head.toByteArray(StandardCharsets.US_ASCII))
            headersSent = true
            if (fields[0] == "HEAD") {
                output.flush()
                return
            }
            val file = validateRelativePath(directory, sel.name)
            val buffer = ByteArray(READ_BUFFER)
            RandomAccessFile(file, "r").use { media ->
                var position = start
                while (position <= end && !closed.get()) {
                    val piece = pieceAt(position)
                    awaitPiece(piece, PIECE_TIMEOUT_MS)
                    val verifiedEnd =
                        minOf(end, ((piece + 1).toLong() * pieceLength) - selectedOffset - 1)
                    while (position <= verifiedEnd) {
                        val count = minOf(buffer.size.toLong(), verifiedEnd - position + 1).toInt()
                        media.seek(position)
                        media.readFully(buffer, 0, count)
                        output.write(buffer, 0, count)
                        position += count
                    }
                }
            }
            output.flush()
        } catch (_: Exception) {
            if (!headersSent) {
                try {
                    reply(
                        socket.getOutputStream(),
                        503,
                        "Service Unavailable",
                        "Retry-After: 2\r\n",
                    )
                } catch (_: Exception) {
                }
            }
        } finally {
            sockets.remove(socket)
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    fun fail(message: String?) {
        if (!errorSent.compareAndSet(false, true) || closed.get()) return
        val value = message ?: "磁力播放失败"
        if (main == null) listener.error(value) else main.post { listener.error(value) }
        close()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        added.countDown()
        metadata.countDown()
        chosen.countDown()
        val listenerSocket = server
        if (listenerSocket != null) {
            try {
                listenerSocket.close()
            } catch (_: IOException) {
            }
        }
        for (socket in sockets) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
        sockets.clear()
        clients.close()
        control.close()
        val cleanup =
            daemon("torrent-cleanup").newThread {
                val running = session
                if (running != null) {
                    try {
                        running.stop()
                    } catch (_: Throwable) {
                    }
                }
                try {
                    deleteOwned(directory, directory.canonicalPath + File.separator)
                } catch (_: IOException) {
                }
            }
        cleanup.start()
    }

    companion object {
        @JvmField val METADATA_TIMEOUT_MS: Long = 180000L
        @JvmField val PIECE_TIMEOUT_MS: Long = 45000L
        @JvmField val MAX_FILES: Int = 2000
        @JvmField val READ_BUFFER: Int = 64 * 1024

        @JvmStatic
        @Throws(IOException::class)
        fun start(context: Context, magnet: String?, listener: Listener): MagnetStream {
            val stream = MagnetStream(context, listener)
            stream.control.execute {
                if (Build.VERSION.SDK_INT < 26) {
                    stream.fail("磁力播放需要 Android 8 或更高版本。")
                    return@execute
                }
                stream.begin(magnet, null)
            }
            return stream
        }

        @JvmStatic
        fun daemon(name: String): ThreadFactory =
            ThreadFactory { task ->
                Thread(task, name).apply { isDaemon = true }
            }

        @JvmStatic
        @Throws(IOException::class)
        fun readLine(input: InputStream, limit: Int): String =
            KinoMagnetHttpAndPathSupport.readLine(input, limit)

        @JvmStatic
        @Throws(IOException::class)
        fun reply(output: OutputStream, code: Int, reason: String, extra: String) {
            KinoMagnetHttpAndPathSupport.reply(output, code, reason, extra)
        }

        @JvmStatic
        fun parseRange(header: String?, size: Long): LongArray? =
            KinoMagnetHttpAndPathSupport.parseRange(header, size)

        @JvmStatic
        @Throws(IOException::class)
        fun validateRelativePath(root: File, path: String): File =
            KinoMagnetHttpAndPathSupport.validateRelativePath(root, path)

        @JvmStatic
        fun videoName(name: String?): Boolean =
            name != null && KinoMagnetHttpAndPathSupport.videoName(name)

        @JvmStatic
        fun mime(name: String?): String = KinoMagnetHttpAndPathSupport.mime(name ?: "")

        @JvmStatic
        fun cleanStaleSessions(context: Context?) {
            if (context == null) return
            try {
                val root = File(context.applicationContext.cacheDir, "magnet-streams")
                if (!root.isDirectory) return
                val rootPrefix = root.canonicalPath + File.separator
                val children = root.listFiles() ?: return
                for (child in children) {
                    if (child == null || !child.name.startsWith("session-")) continue
                    try {
                        deleteOwned(child, rootPrefix)
                    } catch (_: IOException) {
                    }
                }
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun deleteOwned(file: File, prefix: String) {
            KinoMagnetHttpAndPathSupport.deleteOwned(file, prefix)
        }
    }
}
