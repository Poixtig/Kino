// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONObject

/**
 * Disk storage, LRU eviction, atomic block/meta persistence, and HTTP Range/cache-key utilities
 * extracted from [MediaDiskCache].
 */
internal object MediaCacheDiskStore {
    private val RX_QUERY_OR_HASH: Pattern = Pattern.compile("[?#]")
    private const val MAX_READ_FILE_BYTES: Long = 16L * 1024L * 1024L
    private val HEX_LOWER = charArrayOf(
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f',
    )

    @JvmStatic
    fun cacheKeyFor(url: String?): String {
        if (url == null) return sha256("")
        try {
            val u = URI(url)
            val host = u.host
            val path = u.path
            if (host != null && path != null && path.length > 12) {
                val lower = host.lowercase(Locale.ROOT)
                val family =
                    when {
                        lower == "quark.cn" || lower.endsWith(".quark.cn") -> "quark"
                        lower == "uc.cn" || lower.endsWith(".uc.cn") -> "uc"
                        lower == "baidupcs.com" ||
                            lower.endsWith(".baidupcs.com") ||
                            lower == "pcs.baidu.com" ||
                            lower.endsWith(".baidu.com") -> "baidu"
                        else -> lower
                    }
                return sha256("$family|$path")
            }
        } catch (_: Exception) {
        }
        return sha256(url)
    }

    @JvmStatic
    fun isCacheableDirectUrl(url: String?, declaredMime: String?): Boolean {
        if (url == null || !Cms.isHttp(url)) return false
        if (HlsStreamProxy.looksLikeHls(url, declaredMime)) return false
        if (declaredMime != null && declaredMime.lowercase(Locale.ROOT).contains("dash")) {
            return false
        }
        try {
            val u = URI(url)
            if (ProxyAddress.isLoopbackHost(u.host)) return false
        } catch (_: Exception) {
            return false
        }
        val lower = RX_QUERY_OR_HASH.split(url, 2)[0].lowercase(Locale.ROOT)
        if (lower.contains("/proxy/play") || lower.contains("/proxy/")) {
            return false
        }
        if (lower.endsWith(".mpd") || lower.endsWith(".m3u8") || lower.endsWith(".m3u")) {
            return false
        }
        return true
    }

    @JvmStatic
    fun sameHostIgnoreCase(urlA: String?, urlB: String?): Boolean {
        if (urlA == null || urlB == null) return false
        return try {
            val hostA = URI(urlA).host
            val hostB = URI(urlB).host
            hostA != null && hostB != null && hostA.equals(hostB, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun parseRangeHeader(rangeHeader: String?, total: Long): LongArray? {
        if (rangeHeader == null || total <= 0L) return null
        val s = rangeHeader.trim()
        if (!s.regionMatches(0, "bytes=", 0, 6, ignoreCase = true)) return null
        var spec = s.substring(6).trim()
        val comma = spec.indexOf(',')
        if (comma >= 0) spec = spec.substring(0, comma).trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        return try {
            val start: Long
            val end: Long
            if (startPart.isEmpty()) {
                val suffix = endPart.toLong()
                if (suffix <= 0L) return null
                start = maxOf(0L, total - suffix)
                end = total - 1L
            } else {
                start = startPart.toLong()
                end = if (endPart.isEmpty()) total - 1L else minOf(total - 1L, endPart.toLong())
            }
            if (start < 0L || start >= total || end < start) null else longArrayOf(start, end)
        } catch (_: NumberFormatException) {
            null
        }
    }

    @JvmStatic
    fun trimIfNeeded(rootDir: File?, maxBytes: Long) {
        if (rootDir == null || !rootDir.isDirectory) return
        val children = rootDir.listFiles() ?: return
        if (children.isEmpty()) return
        var total = 0L
        val dirs = ArrayList<File>()
        for (child in children) {
            if (child.isDirectory) {
                dirs.add(child)
                total += directoryBytes(child)
            }
        }
        if (total <= maxBytes) return
        dirs.sortWith(Comparator { a, b -> entryLastUsed(a).compareTo(entryLastUsed(b)) })
        for (dir in dirs) {
            if (total <= maxBytes) break
            val size = directoryBytes(dir)
            deleteRecursive(dir)
            total -= size
        }
    }

    @JvmStatic
    fun clear(rootDir: File?) {
        if (rootDir == null || !rootDir.isDirectory) return
        val children = rootDir.listFiles() ?: return
        for (child in children) {
            deleteRecursive(child)
        }
    }

    @JvmStatic
    fun entryLastUsed(dir: File): Long {
        val meta = File(dir, "meta.json")
        return if (meta.isFile) meta.lastModified() else dir.lastModified()
    }

    @JvmStatic
    fun directoryBytes(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        val list = file.listFiles() ?: return 0L
        var sum = 0L
        for (item in list) sum += directoryBytes(item)
        return sum
    }

    @JvmStatic
    fun deleteRecursive(file: File?) {
        if (file == null || !file.exists()) return
        if (file.isDirectory) {
            val list = file.listFiles()
            if (list != null) {
                for (item in list) deleteRecursive(item)
            }
        }
        file.delete()
    }

    @JvmStatic
    fun loadMeta(entryDir: File): MediaDiskCache.Meta? {
        val file = File(entryDir, "meta.json")
        if (!file.isFile) return null
        return try {
            val obj = JSONObject(String(readFile(file), StandardCharsets.UTF_8))
            val meta = MediaDiskCache.Meta()
            meta.contentLength = obj.optLong("contentLength", -1L)
            meta.contentType = obj.optString("contentType", "application/octet-stream")
            meta.rangeSupported = obj.optBoolean("rangeSupported", true)
            meta.cappedRanges = obj.optBoolean("cappedRanges", false)
            meta
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun saveMeta(entryDir: File, meta: MediaDiskCache.Meta) {
        try {
            val obj =
                JSONObject()
                    .put("contentLength", meta.contentLength)
                    .put("contentType", meta.contentType)
                    .put("rangeSupported", meta.rangeSupported)
                    .put("cappedRanges", meta.cappedRanges)
            writeAtomically(
                File(entryDir, "meta.json"),
                obj.toString().toByteArray(StandardCharsets.UTF_8),
            )
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun touchMeta(entryDir: File) {
        val meta = File(entryDir, "meta.json")
        if (meta.isFile) {
            meta.setLastModified(System.currentTimeMillis())
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readExactUpTo(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(maxBytes, 65536))
        val buf = ByteArray(16384)
        var remaining = maxBytes
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) break
            if (n > 0) {
                out.write(buf, 0, n)
                remaining -= n
            }
        }
        return out.toByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readSliceFromFull(input: InputStream, skip: Long, length: Int): ByteArray {
        val discard = ByteArray(16384)
        var rem = skip
        while (rem > 0L) {
            val n = input.read(discard, 0, minOf(discard.size.toLong(), rem).toInt())
            if (n < 0) return ByteArray(0)
            rem -= n
        }
        return readExactUpTo(input, length)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readFile(file: File): ByteArray {
        val len = file.length()
        if (len < 0L || len > MAX_READ_FILE_BYTES) {
            throw IOException("Cached file size out of safe bounds: $len")
        }
        val data = ByteArray(len.toInt())
        var offset = 0
        FileInputStream(file).use { input ->
            while (offset < data.size) {
                val n = input.read(data, offset, data.size - offset)
                if (n < 0) break
                offset += n
            }
        }
        if (offset == data.size) return data
        return data.copyOf(offset)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeAtomically(target: File, data: ByteArray) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, "${target.name}.${Thread.currentThread().id}.tmp")
        try {
            FileOutputStream(tmp).use { out -> out.write(data) }
        } catch (err: IOException) {
            tmp.delete()
            throw err
        }
        if (!tmp.renameTo(target)) {
            try {
                FileOutputStream(target).use { out -> out.write(data) }
            } finally {
                tmp.delete()
            }
        }
    }

    @JvmStatic
    fun sha256(input: String): String =
        try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(input.toByteArray(StandardCharsets.UTF_8))
            val chars = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val v = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_LOWER[v ushr 4]
                chars[i * 2 + 1] = HEX_LOWER[v and 0x0F]
            }
            String(chars)
        } catch (_: Exception) {
            Integer.toHexString(input.hashCode())
        }
}
