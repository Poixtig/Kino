// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Pure WebDAV / LAN endpoint normalization, Base64 encoding, collection depth,
 * and sync payload preservation helpers extracted from [CloudSync].
 */
internal object KinoCloudSyncUrlAndCodecSupport {

    private val BASE64_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()

    @JvmStatic
    fun backoffMsForFailures(failures: Int, baseBackoffMs: Long, maxBackoffMs: Long): Long {
        if (failures <= 0) return 0L
        val shift = minOf(failures - 1, 4)
        return minOf(maxBackoffMs, baseBackoffMs shl shift)
    }

    @JvmStatic
    fun isTruthyPrivateFlag(flag: Any?): Boolean {
        if (flag == null) return false
        if (flag is Boolean) return flag
        if (flag is Number) return flag.toInt() == 1
        val s = flag.toString().trim().lowercase(Locale.ROOT)
        return s == "true" || s == "1"
    }

    @JvmStatic
    fun resolveWebdavFileUrl(rawUrl: String?, defaultFile: String): String {
        if (rawUrl == null) throw IllegalArgumentException("请填写 WebDAV 服务器地址")
        var trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请填写 WebDAV 服务器地址")
        if (!trimmed.regionMatches(0, "http://", 0, 7, ignoreCase = true) &&
            !trimmed.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            trimmed = "https://$trimmed"
        }
        trimmed = trimmed.replace(" ", "%20")
        val uri = URI.create(trimmed)
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: ""
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("仅支持 HTTP 或 HTTPS WebDAV 地址")
        }
        val path = uri.path ?: (uri.rawPath ?: "")
        if (path.lowercase(Locale.ROOT).endsWith(".json")) {
            return trimmed
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: ""
        val isJianguoyun = isJianguoyunHost(host)
        var folderPrefix = ""
        if (isJianguoyun) {
            if (path.isEmpty() || path == "/") {
                folderPrefix = "dav/Kino/"
            } else if (path == "/dav" || path == "/dav/") {
                folderPrefix = "Kino/"
            }
        }
        return if (trimmed.endsWith("/")) {
            trimmed + folderPrefix + defaultFile
        } else {
            "$trimmed/$folderPrefix$defaultFile"
        }
    }

    @JvmStatic
    fun isJianguoyunHost(host: String?): Boolean {
        if (host == null) return false
        val h = host.lowercase(Locale.ROOT)
        return h == "jianguoyun.com" || h.endsWith(".jianguoyun.com")
    }

    @JvmStatic
    fun isWeakEtag(etag: String?): Boolean {
        if (etag == null) return false
        val t = etag.trim()
        return t.startsWith("W/") || t.startsWith("w/")
    }

    @JvmStatic
    fun extractHostKey(rawOrFileUrl: String?): String {
        if (rawOrFileUrl == null) return ""
        var t = rawOrFileUrl.trim().replace(" ", "%20")
        if (t.isEmpty()) return ""
        if (!t.regionMatches(0, "http://", 0, 7, ignoreCase = true) &&
            !t.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            t = "https://$t"
        }
        return try {
            val u = URI.create(t)
            val host = u.host
            if (host.isNullOrEmpty()) return ""
            val port = u.port
            if (port > 0) "${host.lowercase(Locale.ROOT)}:$port" else host.lowercase(Locale.ROOT)
        } catch (e: Exception) {
            AppLog.w("CloudSync", "Failed to extract WebDAV host key from URL", e)
            ""
        }
    }

    @JvmStatic
    fun resolveLanSyncEndpoint(rawInput: String?): String {
        if (rawInput == null) throw IllegalArgumentException("请输入对方设备的局域网同步地址")
        var trimmed = rawInput.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请输入对方设备的局域网同步地址")
        if (!trimmed.regionMatches(0, "http://", 0, 7, ignoreCase = true) &&
            !trimmed.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        trimmed = trimmed.replace(" ", "%20")
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length - 1)
        }
        val uri = URI.create(trimmed)
        val host = uri.host
        if (host.isNullOrEmpty()) {
            throw IllegalArgumentException("局域网同步地址缺少主机 IP")
        }
        return if (trimmed.endsWith("/sync")) trimmed else "$trimmed/sync"
    }

    @JvmStatic
    fun base64EncodeUtf8(value: String): String {
        val data = value.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i++].toInt() and 0xff
            val b1 = if (i < data.size) data[i++].toInt() and 0xff else -1
            val b2 = if (i < data.size) data[i++].toInt() and 0xff else -1
            sb.append(BASE64_ALPHABET[b0 ushr 2])
            if (b1 < 0) {
                sb.append(BASE64_ALPHABET[(b0 and 0x03) shl 4])
                sb.append("==")
            } else if (b2 < 0) {
                sb.append(BASE64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                sb.append(BASE64_ALPHABET[(b1 and 0x0f) shl 2])
                sb.append('=')
            } else {
                sb.append(BASE64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                sb.append(BASE64_ALPHABET[((b1 and 0x0f) shl 2) or (b2 ushr 6)])
                sb.append(BASE64_ALPHABET[b2 and 0x3f])
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun webdavWritePayload(remote: String?, merged: String, expectedSchema: String): String {
        if (remote == null || remote.trim().isEmpty()) return merged
        val original: JsonObject = JsonParser.parseString(remote).asJsonObject
        val result: JsonObject = JsonParser.parseString(merged).asJsonObject
        if (!result.has("schema") || expectedSchema != result.get("schema").asString) {
            throw IllegalArgumentException("无法生成有效的同步文件")
        }
        val schema: JsonElement? =
            if (original.has("schema")) original.get("schema") else original.get("format")
        val syncDocument =
            schema != null && schema.isJsonPrimitive && expectedSchema == schema.asString
        for ((name, value) in original.entrySet()) {
            if (result.has(name) || (!syncDocument && name != "emby_accounts")) continue
            result.add(name, value)
        }
        val originalTombs = original.get("tombstones")
        if (syncDocument && originalTombs != null && originalTombs.isJsonObject) {
            val resultTombs = result.getAsJsonObject("tombstones")
            for ((key, value) in originalTombs.asJsonObject.entrySet()) {
                if (!CloudSync.Tombstones.owns(key)) {
                    resultTombs.add(key, value)
                }
            }
        }
        return result.toString()
    }

    @JvmStatic
    fun formatWebdavWriteError(code: Int): String {
        return when (code) {
            412 -> "WebDAV 写入冲突 (HTTP 412)：文件已被其他设备修改，重试后仍冲突"
            404, 409 ->
                "WebDAV 写入失败 (HTTP $code)：目标文件夹不存在或不可写。坚果云请在地址后加一个文件夹名，例如 https://dav.jianguoyun.com/dav/Kino/"
            405 -> "WebDAV 写入失败 (HTTP 405)：服务器不允许写入"
            423 -> "WebDAV 写入失败 (HTTP 423)：文件被锁定"
            507 -> "WebDAV 写入失败 (HTTP 507)：空间不足"
            else -> "WebDAV 写入失败 (HTTP $code)"
        }
    }

    @JvmStatic
    fun baseCollectionDepth(rawBaseUrl: String?, fileUri: URI?): Int {
        if (fileUri == null) return 0
        val parentSegs = extractParentSegments(fileUri)
        if (parentSegs.isEmpty()) return 0

        val host = fileUri.host?.lowercase(Locale.ROOT) ?: ""
        if (isJianguoyunHost(host) && "dav".equals(parentSegs[0], ignoreCase = true)) {
            var skip = 1
            val baseSegs = extractDirectorySegmentsFromRawBase(rawBaseUrl)
            if (baseSegs.isNotEmpty() &&
                baseSegs.size < parentSegs.size &&
                isSegmentPrefix(baseSegs, parentSegs)
            ) {
                skip = maxOf(skip, baseSegs.size)
            }
            return skip
        }
        if (parentSegs.size >= 4 &&
            "remote.php".equals(parentSegs[0], ignoreCase = true) &&
            "dav".equals(parentSegs[1], ignoreCase = true) &&
            "files".equals(parentSegs[2], ignoreCase = true)
        ) {
            var skip = 4
            val baseSegs = extractDirectorySegmentsFromRawBase(rawBaseUrl)
            if (baseSegs.isNotEmpty() &&
                baseSegs.size < parentSegs.size &&
                isSegmentPrefix(baseSegs, parentSegs)
            ) {
                skip = maxOf(skip, baseSegs.size)
            }
            return skip
        }
        if (parentSegs.size >= 2 &&
            "remote.php".equals(parentSegs[0], ignoreCase = true) &&
            "webdav".equals(parentSegs[1], ignoreCase = true)
        ) {
            var skip = 2
            val baseSegs = extractDirectorySegmentsFromRawBase(rawBaseUrl)
            if (baseSegs.isNotEmpty() &&
                baseSegs.size < parentSegs.size &&
                isSegmentPrefix(baseSegs, parentSegs)
            ) {
                skip = maxOf(skip, baseSegs.size)
            }
            return skip
        }

        val baseSegs = extractDirectorySegmentsFromRawBase(rawBaseUrl)
        if (baseSegs.isNotEmpty() &&
            baseSegs.size < parentSegs.size &&
            isSegmentPrefix(baseSegs, parentSegs)
        ) {
            return baseSegs.size
        }
        return 0
    }

    @JvmStatic
    fun extractParentSegments(fileUri: URI): List<String> {
        val out = ArrayList<String>()
        val rawPath = fileUri.rawPath
        if (rawPath.isNullOrEmpty()) return out
        val lastSlash = rawPath.lastIndexOf('/')
        if (lastSlash <= 0) return out
        val parentPath = rawPath.substring(0, lastSlash + 1)
        for (part in parentPath.split('/')) {
            if (part.isNotEmpty()) {
                out.add(part)
            }
        }
        return out
    }

    @JvmStatic
    fun extractDirectorySegmentsFromRawBase(rawBaseUrl: String?): List<String> {
        val out = ArrayList<String>()
        if (rawBaseUrl == null) return out
        var t = rawBaseUrl.trim()
        if (t.isEmpty()) return out
        if (!t.regionMatches(0, "http://", 0, 7, ignoreCase = true) &&
            !t.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            t = "https://$t"
        }
        t = t.replace(" ", "%20")
        try {
            val u = URI.create(URI.create(t).toASCIIString())
            val rawPath = u.rawPath
            if (rawPath.isNullOrEmpty()) return out
            if (rawPath.lowercase(Locale.ROOT).endsWith(".json")) return out
            for (part in rawPath.split('/')) {
                if (part.isNotEmpty()) {
                    out.add(part)
                }
            }
        } catch (e: Exception) {
            AppLog.w("CloudSync", "Failed to parse base URL segments", e)
        }
        return out
    }

    @JvmStatic
    fun isSegmentPrefix(prefix: List<String>, full: List<String>): Boolean {
        if (prefix.size > full.size) return false
        for (i in prefix.indices) {
            if (!prefix[i].equals(full[i], ignoreCase = true)) {
                return false
            }
        }
        return true
    }

    @JvmStatic
    fun toAsciiRequestUrl(targetUrl: String?): String {
        if (targetUrl == null) return ""
        val normalized = targetUrl.trim().replace(" ", "%20")
        return try {
            URI.create(normalized).toASCIIString()
        } catch (_: Exception) {
            try {
                val raw = URL(normalized)
                val rebuilt =
                    URI(
                        raw.protocol,
                        raw.userInfo,
                        raw.host,
                        raw.port,
                        raw.path,
                        raw.query,
                        raw.ref
                    )
                rebuilt.toASCIIString()
            } catch (_: Exception) {
                normalized
            }
        }
    }
}
