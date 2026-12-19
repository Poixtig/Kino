// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Application
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Sandboxed `/file/*` and `/local-content/*` loopback endpoints extracted from [LocalProxy].
 *
 * Properly handles RFC 9110 suffix byte ranges (`bytes=-N`) for MP4 `moov` / MKV `Cues` seeking
 * on SAF `content://` streams and returns `416 Range Not Satisfiable` for out-of-bounds ranges.
 */
internal object KinoLocalFileEndpoints {
    private const val MAX_TV_FILE_BYTES = 512L * 1024L

    private val ALLOWED_TV_EXTENSIONS = setOf(
        ".txt",
        ".json",
        ".quark",
        ".uc",
        ".ali",
        ".baidu",
        ".115",
        ".189",
        ".139",
        ".123",
        ".thunder",
        ".bili",
    )

    @JvmStatic
    fun resolveSandboxedTvFile(urlPath: String?, allowedTvRoots: List<File>?): File? {
        if (urlPath == null || !urlPath.startsWith("/file/") || allowedTvRoots == null) {
            return null
        }
        var rel = try {
            URLDecoder.decode(urlPath.substring("/file/".length), "UTF-8")
        } catch (_: Throwable) {
            return null
        }.trim()
        while (rel.startsWith("/")) {
            rel = rel.substring(1)
        }
        if (rel.isEmpty() || rel.indexOf('\u0000') >= 0 || rel.contains("..") || rel.contains("\\")) {
            return null
        }
        var lower = rel.lowercase(Locale.ROOT)
        if (lower.startsWith("tv/")) {
            rel = rel.substring(3)
            lower = rel.lowercase(Locale.ROOT)
        } else if (lower.startsWith("tvbox/tv/")) {
            rel = rel.substring(9)
            lower = rel.lowercase(Locale.ROOT)
        }
        if (rel.isEmpty()) return null

        val dot = lower.lastIndexOf('.')
        if (dot < 0 || !ALLOWED_TV_EXTENSIONS.contains(lower.substring(dot))) {
            return null
        }

        val singleSlash = rel.indexOf('/')
        val bareFileName =
            if (singleSlash > 0 && rel.indexOf('/', singleSlash + 1) < 0) {
                rel.substring(singleSlash + 1)
            } else {
                null
            }

        for (root in allowedTvRoots) {
            if (!root.isDirectory) continue
            try {
                val rootCanon = root.canonicalPath
                val prefix = rootCanon + File.separator
                val candidate = File(root, rel)
                if (candidate.canonicalPath.startsWith(prefix) &&
                    candidate.isFile &&
                    candidate.length() <= MAX_TV_FILE_BYTES
                ) {
                    return candidate
                }
                if (!bareFileName.isNullOrEmpty()) {
                    val bare = File(root, bareFileName)
                    if (bare.canonicalPath.startsWith(prefix) &&
                        bare.isFile &&
                        bare.length() <= MAX_TV_FILE_BYTES
                    ) {
                        return bare
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return null
    }

    @JvmStatic
    @Throws(IOException::class)
    fun serveLocalContentUri(
        proxy: LocalProxy,
        localContentUris: Map<String, Uri>,
        path: String,
        method: String,
        headers: Map<String, String>,
        out: OutputStream,
    ): Boolean {
        val id = path.substring("/local-content/".length)
        val uri = localContentUris[id]
        val app = proxy.app
        if (uri == null || app == null) {
            LocalProxy.simple(out, 404, "Content URI not found")
            return false
        }
        var pfd: ParcelFileDescriptor? = null
        try {
            pfd = app.contentResolver.openFileDescriptor(uri, "r")
            if (pfd == null) {
                LocalProxy.simple(out, 404, "Unreadable content URI")
                return false
            }
            val total = pfd.statSize
            val range = headers["range"]
            var start = 0L
            var end = if (total > 0L) total - 1L else -1L
            var partial = false

            if (range != null && range.regionMatches(0, "bytes=", 0, 6, ignoreCase = true)) {
                var spec = range.substring(6).trim()
                val comma = spec.indexOf(',')
                if (comma >= 0) spec = spec.substring(0, comma).trim()
                val dash = spec.indexOf('-')
                if (dash >= 0) {
                    val sPart = spec.substring(0, dash).trim()
                    val ePart = spec.substring(dash + 1).trim()
                    try {
                        if (sPart.isEmpty() && ePart.isNotEmpty() && total > 0L) {
                            val suffix = ePart.toLong()
                            if (suffix <= 0L) {
                                writeRangeNotSatisfiable(out, total)
                                return false
                            }
                            start = max(0L, total - suffix)
                            end = total - 1L
                            partial = true
                        } else if (sPart.isNotEmpty()) {
                            start = max(0L, sPart.toLong())
                            if (ePart.isNotEmpty()) {
                                end = ePart.toLong()
                            }
                            partial = true
                        }
                    } catch (_: NumberFormatException) {
                    }
                }
            }

            if (total > 0L) {
                if (end < 0L || end >= total) end = total - 1L
                if (partial && (start >= total || end < start)) {
                    writeRangeNotSatisfiable(out, total)
                    return false
                }
            } else {
                start = 0L
                end = -1L
                partial = false
            }
            val length = if (total > 0L && end >= start) end - start + 1L else -1L

            val hdr = StringBuilder(192)
            if (partial && total > 0L) {
                hdr.append("HTTP/1.1 206 Partial Content\r\n")
                hdr.append("Content-Range: bytes ")
                    .append(start)
                    .append('-')
                    .append(end)
                    .append('/')
                    .append(total)
                    .append("\r\n")
            } else {
                hdr.append("HTTP/1.1 200 OK\r\n")
            }
            hdr.append("Content-Type: application/octet-stream\r\n")
            hdr.append("Accept-Ranges: bytes\r\n")
            if (length >= 0L) hdr.append("Content-Length: ").append(length).append("\r\n")
            hdr.append("Connection: close\r\n\r\n")
            out.write(hdr.toString().toByteArray(StandardCharsets.US_ASCII))
            if ("HEAD".equals(method, ignoreCase = true)) {
                out.flush()
                return false
            }
            FileInputStream(pfd.fileDescriptor).use { fis ->
                if (start > 0L) {
                    fis.channel.position(start)
                }
                val buf = ByteArray(64 * 1024)
                var remaining = length
                while (!proxy.closed && (remaining < 0L || remaining > 0L)) {
                    val toRead =
                        if (remaining < 0L) buf.size else min(buf.size.toLong(), remaining).toInt()
                    val n = fis.read(buf, 0, toRead)
                    if (n < 0) break
                    if (n > 0) {
                        out.write(buf, 0, n)
                        if (remaining > 0L) remaining -= n
                    }
                }
            }
            out.flush()
            return false
        } finally {
            if (pfd != null) {
                try {
                    pfd.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private fun writeRangeNotSatisfiable(out: OutputStream, total: Long) {
        val resp =
            "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                "Content-Range: bytes */$total\r\n" +
                "Connection: close\r\n" +
                "Content-Length: 0\r\n\r\n"
        out.write(resp.toByteArray(StandardCharsets.US_ASCII))
        out.flush()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun serveLocalTvFile(
        app: Application?,
        token: String,
        path: String,
        method: String,
        headers: Map<String, String>,
        requestToken: String?,
        out: OutputStream,
    ): Boolean {
        if (!ProxyAddress.isAllowedRequest(
                headers["host"],
                headers["origin"],
                headers["sec-fetch-site"],
                requestToken,
                token,
                false,
            )
        ) {
            LocalProxy.simple(out, 403, "Forbidden")
            return false
        }
        val roots = ArrayList<File>(4)
        if (app != null) {
            app.filesDir?.let { roots.add(File(it, "TV")) }
            app.getExternalFilesDir(null)?.let { roots.add(File(it, "TV")) }
            app.cacheDir?.let { roots.add(File(it, "TV")) }
        }
        try {
            roots.add(File(Environment.getExternalStorageDirectory(), "TV"))
        } catch (_: Throwable) {
        }
        val target = resolveSandboxedTvFile(path, roots)
        if (target == null) {
            LocalProxy.simple(out, 404, "Not found")
            return false
        }
        var data = ByteArray(target.length().toInt())
        FileInputStream(target).use { fis ->
            var off = 0
            while (off < data.size) {
                val r = fis.read(data, off, data.size - off)
                if (r < 0) break
                off += r
            }
            if (off < data.size) data = data.copyOf(off)
        }
        val contentType =
            if (target.name.lowercase(Locale.ROOT).endsWith(".json")) {
                "application/json; charset=utf-8"
            } else {
                "text/plain; charset=utf-8"
            }
        val hdr =
            "HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n"
        out.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        if (!"HEAD".equals(method, ignoreCase = true)) {
            out.write(data)
        }
        out.flush()
        return false
    }
}
