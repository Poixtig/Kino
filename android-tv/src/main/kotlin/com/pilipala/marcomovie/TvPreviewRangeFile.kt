// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.regex.Pattern

/** Small, bounded random-access reader for public, seekable progressive media. */
internal class TvPreviewRangeFile @JvmOverloads constructor(
    private val url: URL,
    private val budget: Budget,
    private val playbackHeaders: Map<String, String> = emptyMap(),
) : Closeable {
    private val address: String = url.toExternalForm()
    private val pages: Pages
    private var bytes: ByteArray = ByteArray(0)
    private var first: Long = 0L
    private var length: Long = -1L
    private var validator: String? = null
    private var requests: Int = 0
    private val deadline: Long = System.nanoTime() + 3_000_000_000L

    /** Keep the MP4 header and six recent aligned blocks. Accessed only on the frame worker. */
    internal class Pages(val address: String) {
        var validator: String? = null
        var length: Long = -1L
        var first: ByteArray? = null
        var second: ByteArray? = null
        val pinnedTail = LinkedHashMap<Long, ByteArray>(4, 0.75f, true)
        val recent = LinkedHashMap<Long, ByteArray>(10, 0.75f, true)

        fun get(at: Long): ByteArray? {
            if (at == 0L) return first
            if (at == BLOCK.toLong()) return second
            return pinnedTail[at] ?: recent[at]
        }

        fun put(at: Long, bytes: ByteArray) {
            when {
                at == 0L -> first = bytes
                at == BLOCK.toLong() -> second = bytes
                length > BLOCK && at >= length - BLOCK * 2L && at % BLOCK == 0L -> {
                    pinnedTail[at] = bytes
                    if (pinnedTail.size > 2) {
                        pinnedTail.remove(pinnedTail.keys.iterator().next())
                    }
                }
                at % BLOCK == 0L -> {
                    recent[at] = bytes
                    if (recent.size > 8) {
                        recent.remove(recent.keys.iterator().next())
                    }
                }
            }
        }
    }

    internal class Budget @JvmOverloads constructor(
        @JvmField val userAgent: String? = null,
        @JvmField val seekHls: Boolean = false,
    ) {
        @Volatile internal var available: Int = 8 * 1024 * 1024
        @Volatile internal var cancelledFlag: Boolean = false
        private var current: HttpURLConnection? = null
        internal var sharedPages: Pages? = null

        fun active(): Boolean = !cancelledFlag && available > 0

        fun cancelled(): Boolean = cancelledFlag

        @Synchronized
        @Throws(IOException::class)
        fun attach(connection: HttpURLConnection) {
            if (cancelledFlag) throw IOException("Preview cancelled")
            current = connection
        }

        @Synchronized
        fun detach(connection: HttpURLConnection) {
            if (current === connection) current = null
        }

        @Synchronized
        fun cancel() {
            cancelledFlag = true
            val pending = current
            current = null
            if (pending != null) {
                try {
                    DISCONNECT.execute { pending.disconnect() }
                } catch (_: RejectedExecutionException) {
                }
            }
        }

        @Synchronized
        @Throws(IOException::class)
        fun charge(bytes: Int) {
            if (cancelledFlag || bytes > available) throw IOException("Preview budget exhausted")
            available -= bytes
        }

        companion object {
            private val DISCONNECT: Executor =
                KinoLanServerRuntime.openSession("kino-preview-disconnect", 1, 32)
        }
    }

    init {
        val shared = budget.sharedPages
        pages = if (shared != null && address == shared.address) shared else Pages(address)
        length = pages.length
        validator = pages.validator
    }

    @Throws(IOException::class)
    fun size(): Long {
        if (budget.cancelledFlag) throw IOException("Cancelled")
        if (length < 0L) {
            val diskCache = MediaDiskCache.currentInstance()
            if (diskCache != null) {
                val cachedLength = diskCache.cachedContentLength(address)
                if (cachedLength > 0L) {
                    length = cachedLength
                    return length
                }
            }
            fetch(0L)
        }
        return length
    }

    @Throws(IOException::class)
    fun read(position: Long, dest: ByteArray, offset: Int, count: Int): Int {
        if (position < 0L || offset < 0 || count < 0 || count > dest.size - offset) {
            throw IOException("Bad range")
        }
        if (budget.cancelledFlag) throw IOException("Cancelled")
        if (count == 0) return 0
        if (length >= 0L && position >= length) return -1
        if (position < first || position - first >= bytes.size) {
            val base = position - position % BLOCK
            val page = pages.get(base)
            if (page != null && position - base < page.size) {
                first = base
                bytes = page
            } else {
                val diskCache = MediaDiskCache.currentInstance()
                if (diskCache != null) {
                    val cached = diskCache.readCachedRange(address, position, dest, offset, count)
                    if (cached > 0) {
                        if (length < 0L) {
                            val cachedLength = diskCache.cachedContentLength(address)
                            if (cachedLength > 0L) length = cachedLength
                        }
                        return cached
                    }
                }
                fetch(if (page == null) base else position)
                if (position >= length) return -1
                // Some servers honor Range with fewer bytes than requested.
                if (position - first >= bytes.size) fetch(position)
            }
        }
        val start = (position - first).toInt()
        val n = minOf(count, bytes.size - start)
        System.arraycopy(bytes, start, dest, offset, n)
        return n
    }

    @Throws(IOException::class)
    private fun fetch(at: Long) {
        if (System.nanoTime() > deadline || !budget.active() || ++requests > 12) {
            throw IOException("Preview budget exhausted")
        }
        val limit = minOf(BLOCK, budget.available)
        var end = at + limit - 1L
        if (length >= 0L) end = minOf(end, length - 1L)
        val con = url.openConnection() as HttpURLConnection
        try {
            budget.attach(con)
            con.connectTimeout = 1500
            con.readTimeout = 1500
            con.instanceFollowRedirects = false
            con.useCaches = false
            for ((name, value) in playbackHeaders) {
                if (name.equals("User-Agent", ignoreCase = true) ||
                    name.equals("Referer", ignoreCase = true) ||
                    name.equals("Origin", ignoreCase = true) ||
                    name.equals("Authorization", ignoreCase = true) ||
                    name.equals("Cookie", ignoreCase = true) ||
                    name.equals("Accept", ignoreCase = true)
                ) {
                    con.setRequestProperty(name, value)
                }
            }
            con.setRequestProperty("Range", "bytes=$at-$end")
            con.setRequestProperty("Accept-Encoding", "identity")
            if (budget.userAgent != null) con.setRequestProperty("User-Agent", budget.userAgent)
            if (validator != null) con.setRequestProperty("If-Range", validator)
            if (con.responseCode != 206) throw IOException("Range unavailable")
            val range = con.getHeaderField("Content-Range") ?: ""
            val coding = con.getHeaderField("Content-Encoding")
            val m = RANGE.matcher(range)
            if (!m.matches() || (coding != null && !"identity".equals(coding, ignoreCase = true))) {
                throw IOException("Invalid range")
            }
            val start = (m.group(1) ?: throw IOException("Invalid range")).toLong()
            val last = (m.group(2) ?: throw IOException("Invalid range")).toLong()
            val total = (m.group(3) ?: throw IOException("Invalid range")).toLong()
            if (start != at ||
                last < at ||
                last > end ||
                total <= last ||
                (length >= 0L && length != total)
            ) {
                throw IOException("Inconsistent range")
            }
            val etag = con.getHeaderField("ETag")
            val version =
                if (etag != null && !etag.startsWith("W/")) {
                    etag
                } else {
                    con.getHeaderField("Last-Modified")
                }
            if (length >= 0L && (if (validator == null) version != null else validator != version)) {
                throw IOException("Media changed")
            }
            validator = version
            val part = ByteArray((last - start + 1L).toInt())
            budget.charge(part.size)
            con.inputStream.use { input ->
                var received = 0
                while (received < part.size) {
                    if (budget.cancelledFlag || System.nanoTime() > deadline) {
                        throw IOException("Preview expired")
                    }
                    val n = input.read(part, received, part.size - received)
                    if (n <= 0) throw IOException("Truncated preview range")
                    received += n
                }
            }
            length = total
            first = at
            bytes = part
            pages.put(at, part)
            // Without an entity validator only reuse pages inside this retriever.
            if (validator != null) {
                pages.validator = validator
                pages.length = total
                budget.sharedPages = pages
            }
        } catch (malformed: NumberFormatException) {
            throw IOException("Invalid range", malformed)
        } finally {
            budget.detach(con)
            con.disconnect()
        }
    }

    override fun close() {
        bytes = ByteArray(0)
    }

    companion object {
        private const val BLOCK: Int = 96 * 1024
        private val RANGE: Pattern =
            Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)", Pattern.CASE_INSENSITIVE)

        @JvmStatic
        fun isPublicFile(address: String?, headers: Map<String, String>?): Boolean {
            if (address == null) return false
            if (headers != null) {
                for (name in headers.keys) {
                    if (!name.equals("User-Agent", ignoreCase = true) &&
                        !name.equals("Accept", ignoreCase = true)
                    ) {
                        return false
                    }
                }
            }
            return try {
                val uri = URI.create(address)
                val path = (uri.path ?: return false).lowercase(Locale.ROOT)
                ("http".equals(uri.scheme, ignoreCase = true) ||
                    "https".equals(uri.scheme, ignoreCase = true)) &&
                    uri.host != null &&
                    uri.userInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    (path.endsWith(".mp4") || path.endsWith(".m4v")) &&
                    !path.contains("/proxy/") &&
                    !path.contains("/stream/")
            } catch (_: RuntimeException) {
                false
            }
        }

        // Called only for the URL selected by an active, unprotected playback session.
        @JvmStatic
        fun isPlaybackFile(address: String?): Boolean {
            if (address == null) return false
            return try {
                val uri = URI.create(address)
                val path = (uri.path ?: return false).lowercase(Locale.ROOT)
                ("http".equals(uri.scheme, ignoreCase = true) ||
                    "https".equals(uri.scheme, ignoreCase = true)) &&
                    uri.host != null &&
                    uri.userInfo == null &&
                    uri.rawFragment == null &&
                    (path.endsWith(".mp4") ||
                        path.endsWith(".m4v") ||
                        path.endsWith(".mkv") ||
                        path.endsWith(".webm") ||
                        path.endsWith(".mov") ||
                        path.endsWith(".ts") ||
                        path.endsWith(".m2ts") ||
                        path == "/proxy" ||
                        path.startsWith("/rstream/") ||
                        path.contains("/videos/") ||
                        path.contains("/stream") ||
                        path.contains("/download") ||
                        path.contains("/file") ||
                        path.contains("/s/") ||
                        path.contains("/p/"))
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
