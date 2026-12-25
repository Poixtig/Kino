// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.backup

import com.poixtig.kino.*

import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets

/**
 * Streaming JSON backup reader and saved-subscription payload validator extracted from
 * [SettingsBackupEngine]. Spools incoming streams to disk first to avoid 2x buffer doubling
 * on 32-bit Android TV heaps.
 */
object KinoBackupJsonAndValidationSupport {

    @JvmStatic
    @Throws(Exception::class)
    fun readBackupJson(input: InputStream?, maxBackupBytes: Long): JSONObject {
        if (input == null) throw IOException("无法打开备份文件")
        val tmpDir = File(System.getProperty("java.io.tmpdir", "."))
        if (!tmpDir.exists()) tmpDir.mkdirs()
        val spooled = File.createTempFile("kino-backup-in-", ".tmp", tmpDir)
        try {
            var total = 0L
            val buf = ByteArray(65536)
            FileOutputStream(spooled).use { out ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        total += n.toLong()
                        if (total > maxBackupBytes) {
                            throw IOException("响应超过大小限制")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total <= 0L) throw IOException("备份文件为空")
            var exact: ByteArray? = ByteArray(total.toInt())
            var offset = 0
            FileInputStream(spooled).use { ins ->
                val arr = exact ?: ByteArray(0)
                while (offset < arr.size) {
                    val n = ins.read(arr, offset, minOf(65536, arr.size - offset))
                    if (n < 0) break
                    offset += n
                }
            }
            var text: String? = String(exact ?: ByteArray(0), 0, offset, StandardCharsets.UTF_8)
            exact = null
            val clean = KinoConfigUnwrapper.withoutCommentsFast(text).trim()
            text = null
            if (!clean.startsWith("{")) throw IOException("备份文件格式无效")
            return JSONObject(clean)
        } finally {
            spooled.delete()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun validateSavedSubscriptionPayload(rawSub: String?, origin: String?, label: String?) {
        val trimmed = rawSub?.trim() ?: ""
        if (trimmed.isEmpty()) {
            throw IOException("订阅正文为空：$label")
        }
        if (Cms.utf8ByteLength(rawSub) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
            throw IOException("订阅正文超过 16 MB 限制：$label")
        }
        try {
            Cms.parseConfig(rawSub, origin)
        } catch (parseErr: IOException) {
            val subRoot = JSONObject(KinoConfigUnwrapper.withoutCommentsFast(trimmed))
            val lvs = subRoot.optJSONArray("lives")
            if (lvs == null || lvs.length() == 0) {
                throw parseErr
            }
        }
    }
}
