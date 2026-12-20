// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

internal object KinoMagnetHttpAndPathSupport {
    private val RX_DRIVE_PREFIX: Pattern = Pattern.compile("^[A-Za-z]:.*")
    private val RX_VIDEO_EXT: Pattern =
        Pattern.compile(".*\\.(mp4|mkv|webm|avi|mov|m4v|ts|m2ts|mpg|mpeg|flv|iso)$")

    @JvmStatic
    @Throws(IOException::class)
    fun readLine(input: InputStream, limit: Int): String {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value == -1 || value == '\n'.code) break
            if (value != '\r'.code) bytes.write(value)
            if (bytes.size() > limit) throw IOException("HTTP line exceeds limit")
        }
        return bytes.toString("ISO-8859-1")
    }

    @JvmStatic
    @Throws(IOException::class)
    fun reply(output: OutputStream, code: Int, reason: String, extra: String) {
        output.write(
            ("HTTP/1.1 $code $reason\r\nConnection: close\r\nContent-Length: 0\r\n$extra\r\n")
                .toByteArray(StandardCharsets.US_ASCII),
        )
        output.flush()
    }

    @JvmStatic
    fun parseRange(header: String?, size: Long): LongArray? {
        if (size <= 0L) return null
        if (header == null) return longArrayOf(0L, size - 1L)
        if (!header.startsWith("bytes=") || header.indexOf(',') >= 0) return null
        val parts = header.substring(6).split("-", limit = 3)
        if (parts.size != 2) return null
        return try {
            val start: Long
            var end: Long
            if (parts[0].isEmpty()) {
                val suffix = parts[1].toLong()
                if (suffix <= 0L) return null
                start = maxOf(0L, size - suffix)
                end = size - 1L
            } else {
                start = parts[0].toLong()
                end = if (parts[1].isEmpty()) size - 1L else parts[1].toLong()
                if (start < 0L || start >= size || end < start) return null
                end = minOf(end, size - 1L)
            }
            longArrayOf(start, end)
        } catch (_: NumberFormatException) {
            null
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun validateRelativePath(root: File, path: String?): File {
        if (path.isNullOrEmpty() ||
            path.indexOf('\u0000') >= 0 ||
            path.startsWith("/") ||
            path.startsWith("\\") ||
            RX_DRIVE_PREFIX.matcher(path).matches()
        ) {
            throw IOException("磁力文件路径不受支持")
        }
        val normalized = path.replace('\\', '/')
        for (part in normalized.split("/")) {
            if (part == "..") throw IOException("磁力文件路径越界")
        }
        val file = File(root, normalized).canonicalFile
        val prefix = root.canonicalPath + File.separator
        if (!file.path.startsWith(prefix)) throw IOException("磁力文件路径越界")
        return file
    }

    @JvmStatic
    fun videoName(name: String): Boolean {
        return RX_VIDEO_EXT.matcher(name.lowercase(Locale.ROOT)).matches()
    }

    @JvmStatic
    fun mime(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        if (lower.endsWith(".iso")) return "application/octet-stream"
        if (lower.endsWith(".mkv")) return "video/x-matroska"
        if (lower.endsWith(".webm")) return "video/webm"
        if (lower.endsWith(".ts") || lower.endsWith(".m2ts")) return "video/mp2t"
        if (lower.endsWith(".avi")) return "video/x-msvideo"
        if (lower.endsWith(".flv")) return "video/x-flv"
        return "video/mp4"
    }

    @JvmStatic
    @Throws(IOException::class)
    fun deleteOwned(file: File, prefix: String) {
        val trimmedPrefix = prefix.substring(0, prefix.length - 1)
        val absolute = file.absolutePath
        if (absolute != trimmedPrefix && !absolute.startsWith(prefix)) return
        if (isSymlink(file)) {
            file.delete()
            return
        }
        val resolved = file.canonicalPath
        if (resolved != trimmedPrefix && !resolved.startsWith(prefix)) return
        if (file.isDirectory) {
            val children = file.listFiles()
            if (children != null) {
                for (child in children) deleteOwned(child, prefix)
            }
        }
        file.delete()
    }

    @Throws(IOException::class)
    private fun isSymlink(file: File): Boolean {
        val parent = file.parentFile
        val canon =
            if (parent == null) {
                file
            } else {
                File(parent.canonicalFile, file.name)
            }
        return canon.canonicalFile != canon.absoluteFile
    }
}
