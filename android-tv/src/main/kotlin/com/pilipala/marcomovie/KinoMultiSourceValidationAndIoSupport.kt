// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Multi-source backup state validation, JSON root parsing, and atomic state file I/O
 * extracted from [TvMultiSourceStore].
 */
internal object KinoMultiSourceValidationAndIoSupport {

    @JvmStatic
    @Throws(IOException::class)
    fun validateBackupStateJson(stateJson: JSONObject?): TvMultiSourceStore.State {
        if (stateJson == null) throw IOException("备份中的多源状态为空")
        val initialized = stateJson.optBoolean("initialized", false)
        val parsed = TvMultiSourceStore.State.fromJson(stateJson)
        if (!initialized) return parsed
        if (!stateJson.has("subscriptions") || stateJson.isNull("subscriptions")) {
            throw IOException("备份中的多源订阅列表缺失")
        }
        val rawSubsObj = stateJson.opt("subscriptions")
        if (rawSubsObj !is JSONArray) {
            throw IOException("备份中的多源订阅列表格式无效")
        }
        val seenIds = HashSet<String>()
        for (i in 0 until rawSubsObj.length()) {
            val item = rawSubsObj.optJSONObject(i)
                ?: throw IOException("备份中的第 ${i + 1} 条订阅状态无效")
            val id = item.optString("id", "").trim()
            if (id.isEmpty()) {
                throw IOException("备份中的第 ${i + 1} 条订阅状态缺少 ID")
            }
            if (!seenIds.add(id)) {
                throw IOException("备份中的订阅状态存在重复 ID：$id")
            }
            if (item.has("disabledSiteKeys") && !item.isNull("disabledSiteKeys")) {
                val disabledObj = item.opt("disabledSiteKeys")
                if (disabledObj !is JSONArray) {
                    throw IOException("备份中的线路开关格式无效：$id")
                }
                for (j in 0 until disabledObj.length()) {
                    val k = disabledObj.opt(j)
                    if (k !is String || k.trim().isEmpty()) {
                        throw IOException("备份中的线路开关包含无效项：$id")
                    }
                }
            }
        }
        if (parsed.subscriptions.size != rawSubsObj.length()) {
            throw IOException("备份中的多源订阅记录不完整")
        }
        return parsed
    }

    @JvmStatic
    fun deriveFriendlyName(origin: String?, parsed: Cms.Config?, fallback: String?): String? {
        val derived = SubscriptionManager.deriveGroupName("", origin, parsed, 1, null)
        return if (derived == null || derived.trim().isEmpty()) fallback else derived.trim()
    }

    @JvmStatic
    fun parseRootOrEmpty(raw: String?): JSONObject {
        if (raw == null || raw.trim().isEmpty()) return JSONObject()
        try {
            val clean = KinoConfigUnwrapper.withoutCommentsFast(raw).trim()
            if (clean.startsWith("{")) return JSONObject(clean)
        } catch (_: Throwable) {
        }
        return JSONObject()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readText(file: File, limit: Int): String {
        if (file.length() > limit) throw IOException("多源状态文件过大")
        FileInputStream(file).use { input ->
            ByteArrayOutputStream().use { out ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (out.size() + n > limit) throw IOException("多源状态文件过大")
                    out.write(buf, 0, n)
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeAtomic(directory: File, target: File, raw: String) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("无法创建多源配置目录")
        }
        val pending = File.createTempFile("tv-multisource-", ".tmp", directory)
        try {
            FileOutputStream(pending).use { out ->
                out.write(raw.toByteArray(StandardCharsets.UTF_8))
                out.fd.sync()
            }
            if (!pending.renameTo(target)) {
                val backup = File(directory, target.name + ".bak")
                if (!target.isFile ||
                    (backup.exists() && !backup.delete()) ||
                    !target.renameTo(backup)
                ) {
                    throw IOException("无法保存多源配置，原文件已保留")
                }
                if (!pending.renameTo(target)) {
                    backup.renameTo(target)
                    throw IOException("无法保存多源配置，原文件已保留")
                }
                backup.delete()
            }
        } finally {
            pending.delete()
        }
    }
}
