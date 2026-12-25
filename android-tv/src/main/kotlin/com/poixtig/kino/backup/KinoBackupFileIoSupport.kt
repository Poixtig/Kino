// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.backup

import com.poixtig.kino.*

import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Low-memory streaming file I/O, atomic replace, and structural JSON readback checks
 * for [SettingsBackupEngine]. Extracted to keep backup orchestration cleanly separated
 * from filesystem durability mechanics.
 */
internal object KinoBackupFileIoSupport {

    private const val STREAM_BUFFER_BYTES = 65536

    /** Streaming structural & size readback check for a staged backup temp file (zero DOM heap). */
    @JvmStatic
    @Throws(IOException::class)
    fun verifyStagedBackupFile(file: File?, maxBytes: Int): Long {
        if (file == null || !file.isFile) throw IOException("暂存备份文件不存在")
        val len = file.length()
        if (len <= 2L) throw IOException("暂存备份文件为空")
        if (len > maxBytes) {
            throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
        }
        var total = 0L
        var depth = 0
        var inStr = false
        var esc = false
        var sawStart = false
        var finishedRoot = false
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
                }
                for (i in 0 until n) {
                    val b = buf[i].toInt() and 0xFF
                    if (inStr) {
                        if (esc) {
                            esc = false
                        } else if (b == '\\'.code) {
                            esc = true
                        } else if (b == '"'.code) {
                            inStr = false
                        }
                        continue
                    }
                    if (finishedRoot) {
                        if (b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) {
                            throw IOException("暂存备份 JSON 尾部存在异常数据")
                        }
                        continue
                    }
                    if (!sawStart) {
                        if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) {
                            continue
                        }
                        if (b != '{'.code) throw IOException("暂存备份格式无效")
                        sawStart = true
                        depth = 1
                        continue
                    }
                    when (b) {
                        '"'.code -> inStr = true
                        '{'.code, '['.code -> depth++
                        '}'.code, ']'.code -> {
                            depth--
                            if (depth < 0) throw IOException("暂存备份 JSON 结构损坏")
                            if (depth == 0) finishedRoot = true
                        }
                    }
                }
            }
        }
        if (!sawStart || !finishedRoot || inStr || depth != 0) {
            throw IOException("暂存备份校验未通过，原备份文件已保留")
        }
        return total
    }

    @JvmStatic
    @Throws(IOException::class)
    fun encodeBackupBytes(backup: JSONObject?, maxBytes: Int): ByteArray {
        if (backup == null) throw IOException("备份内容为空")
        val data = backup.toString().toByteArray(StandardCharsets.UTF_8)
        if (data.size > maxBytes) {
            throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
        }
        return data
    }

    @JvmStatic
    @Throws(IOException::class)
    fun streamFileToOutput(src: File, out: OutputStream) {
        val buf = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(src).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) out.write(buf, 0, n)
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun atomicMoveOrCopyToFile(src: File, target: File) {
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("无法创建目标目录")
        }
        if (src.renameTo(target)) {
            return
        }
        atomicCopyToFile(src, target)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun atomicCopyToFile(src: File, target: File) {
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("无法创建目标目录")
        }
        val tmp = File.createTempFile("backup-safe-", ".tmp", parent)
        try {
            FileInputStream(src).use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) {
                val bak = File(parent, target.name + ".bak")
                if (target.isFile) {
                    if (bak.exists()) bak.delete()
                    if (!target.renameTo(bak)) {
                        throw IOException("无法安全替换目标备份文件，原文件已保留")
                    }
                    if (!tmp.renameTo(target)) {
                        bak.renameTo(target)
                        throw IOException("无法安全替换目标备份文件，原文件已保留")
                    }
                    bak.delete()
                } else {
                    throw IOException("无法写入目标备份文件")
                }
            }
        } finally {
            tmp.delete()
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readFileBytesBounded(file: File, maxBytes: Int): ByteArray {
        val len = file.length()
        if (len > maxBytes) throw IOException("订阅正文超过 16 MB 限制")
        val exact = ByteArray(len.toInt())
        var off = 0
        FileInputStream(file).use { input ->
            while (off < exact.size) {
                val n = input.read(exact, off, minOf(STREAM_BUFFER_BYTES, exact.size - off))
                if (n < 0) break
                off += n
            }
        }
        return exact
    }
}
