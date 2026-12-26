// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.backup

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.Reader
import kotlin.math.min

/**
 * Low-memory streaming RFC-8259 JSON encoder and decoder for Kino settings backups.
 *
 * Designed for 32-bit Android TV devices (192 MiB Dalvik heap): [BoundedJsonStreamWriter] flushes
 * directly to an [OutputStream] with a hard byte ceiling, while [BackupStreamReader] can spool
 * large string values directly to disk without materializing them on the JVM heap.
 */
internal object SettingsBackupJsonCodec {
    private const val EXPORT_LIMIT_ERROR = "备份文件超过 64 MB 上限，无法导出，原备份文件已保留"
    private const val SUBSCRIPTION_LIMIT_ERROR = "订阅正文超过 16 MB 限制"
    private const val WRITER_BUFFER_BYTES = 64 * 1024
    private const val READER_BUFFER_CHARS = 32 * 1024
    private const val SPOOL_BUFFER_BYTES = 32 * 1024

    private val LOWER_HEX = "0123456789abcdef".toByteArray(Charsets.US_ASCII)

    class BoundedJsonStreamWriter(
        private val rawOut: OutputStream,
        private val maxBytes: Int,
    ) : Closeable {
        private val buffer = ByteArray(WRITER_BUFFER_BYTES)
        private var buffered = 0
        private var writtenTotal = 0L

        fun bytesWritten(): Long = writtenTotal

        @Throws(IOException::class)
        private fun drainBuffer() {
            if (buffered > 0) {
                rawOut.write(buffer, 0, buffered)
                buffered = 0
            }
        }

        @Throws(IOException::class)
        private fun ensureQuota(extraBytes: Int) {
            if (writtenTotal + extraBytes > maxBytes) {
                throw IOException(EXPORT_LIMIT_ERROR)
            }
        }

        @Throws(IOException::class)
        fun writeByte(b: Int) {
            ensureQuota(1)
            if (buffered >= buffer.size) drainBuffer()
            buffer[buffered++] = b.toByte()
            writtenTotal++
        }

        @Throws(IOException::class)
        fun writeAscii(ascii: String) {
            val len = ascii.length
            ensureQuota(len)
            writeAsciiSlice(ascii, 0, len)
        }

        @Throws(IOException::class)
        private fun writeAsciiSlice(text: String, start: Int, endExclusive: Int) {
            val count = endExclusive - start
            if (count <= 0) return
            var cursor = start
            val cap = buffer.size
            var p = buffered
            while (cursor < endExclusive) {
                if (p == cap) {
                    buffered = p
                    drainBuffer()
                    p = 0
                }
                val chunk = min(cap - p, endExclusive - cursor)
                val limit = cursor + chunk
                while (cursor < limit) {
                    buffer[p++] = text[cursor++].code.toByte()
                }
            }
            buffered = p
            writtenTotal += count
        }

        @Throws(IOException::class)
        private fun writeUtf8CodePoint(codePoint: Int) {
            when {
                codePoint < 0x80 -> writeByte(codePoint)
                codePoint < 0x800 -> {
                    writeByte(0xC0 or (codePoint shr 6))
                    writeByte(0x80 or (codePoint and 0x3F))
                }
                codePoint <= 0xFFFF -> {
                    writeByte(0xE0 or (codePoint shr 12))
                    writeByte(0x80 or ((codePoint shr 6) and 0x3F))
                    writeByte(0x80 or (codePoint and 0x3F))
                }
                else -> {
                    writeByte(0xF0 or (codePoint shr 18))
                    writeByte(0x80 or ((codePoint shr 12) and 0x3F))
                    writeByte(0x80 or ((codePoint shr 6) and 0x3F))
                    writeByte(0x80 or (codePoint and 0x3F))
                }
            }
        }

        @Throws(IOException::class)
        fun writeUtf8Raw(text: String?) {
            if (text.isNullOrEmpty()) return
            val len = text.length
            var idx = 0
            while (idx < len) {
                val ch = text[idx]
                val code = ch.code
                if (code < 0x80) {
                    val runStart = idx
                    while (idx < len && text[idx].code < 0x80) idx++
                    ensureQuota(idx - runStart)
                    writeAsciiSlice(text, runStart, idx)
                } else if (Character.isHighSurrogate(ch) &&
                    idx + 1 < len &&
                    Character.isLowSurrogate(text[idx + 1])
                ) {
                    writeUtf8CodePoint(Character.toCodePoint(ch, text[idx + 1]))
                    idx += 2
                } else {
                    writeUtf8CodePoint(code)
                    idx++
                }
            }
        }

        @Throws(IOException::class)
        fun writeJsonString(value: String?) {
            if (value == null) {
                writeAscii("null")
                return
            }
            writeByte('"'.code)
            val len = value.length
            var idx = 0
            while (idx < len) {
                val ch = value[idx]
                val code = ch.code
                if (code in 0x20 until 0x80 && ch != '"' && ch != '\\') {
                    val runStart = idx
                    idx++
                    while (idx < len) {
                        val next = value[idx]
                        val nextCode = next.code
                        if (nextCode < 0x20 || nextCode >= 0x80 || next == '"' || next == '\\') break
                        idx++
                    }
                    ensureQuota(idx - runStart)
                    writeAsciiSlice(value, runStart, idx)
                    continue
                }
                idx++
                when (ch) {
                    '"' -> writeAscii("\\\"")
                    '\\' -> writeAscii("\\\\")
                    '\b' -> writeAscii("\\b")
                    '\u000C' -> writeAscii("\\f")
                    '\n' -> writeAscii("\\n")
                    '\r' -> writeAscii("\\r")
                    '\t' -> writeAscii("\\t")
                    else -> {
                        if (code < 0x20) {
                            writeByte('\\'.code)
                            writeByte('u'.code)
                            writeByte(LOWER_HEX[(code ushr 12) and 0xF].toInt())
                            writeByte(LOWER_HEX[(code ushr 8) and 0xF].toInt())
                            writeByte(LOWER_HEX[(code ushr 4) and 0xF].toInt())
                            writeByte(LOWER_HEX[code and 0xF].toInt())
                        } else if (Character.isHighSurrogate(ch) &&
                            idx < len &&
                            Character.isLowSurrogate(value[idx])
                        ) {
                            val cp = Character.toCodePoint(ch, value[idx++])
                            writeUtf8CodePoint(cp)
                        } else {
                            writeUtf8CodePoint(code)
                        }
                    }
                }
            }
            writeByte('"'.code)
        }

        @Throws(IOException::class)
        fun writeJsonValue(value: Any?) {
            when {
                value == null || value === JSONObject.NULL -> writeAscii("null")
                value is Boolean -> writeAscii(if (value) "true" else "false")
                value is Number -> {
                    val text = value.toString()
                    if (text == "NaN" || text == "Infinity" || text == "-Infinity") {
                        writeAscii("null")
                    } else {
                        writeAscii(text)
                    }
                }
                value is String -> writeJsonString(value)
                value is JSONObject || value is JSONArray -> writeUtf8Raw(value.toString())
                else -> writeJsonString(value.toString())
            }
        }

        @Throws(IOException::class)
        fun flush() {
            drainBuffer()
            rawOut.flush()
        }

        @Throws(IOException::class)
        override fun close() {
            flush()
            rawOut.close()
        }
    }

    class BackupStreamReader(private val input: Reader) {
        private val charBuf = CharArray(READER_BUFFER_CHARS)
        private var pos = 0
        private var limit = 0

        @Throws(IOException::class)
        private fun fill(): Boolean {
            if (pos < limit) return true
            pos = 0
            val read = input.read(charBuf, 0, charBuf.size)
            limit = if (read > 0) read else 0
            return limit > 0
        }

        @Throws(IOException::class)
        fun readRawChar(): Int {
            if (pos >= limit && !fill()) return -1
            return charBuf[pos++].code
        }

        @Throws(IOException::class)
        private fun peekRaw(): Int {
            if (pos >= limit && !fill()) return -1
            return charBuf[pos].code
        }

        @Throws(IOException::class)
        fun peekTokenChar(): Int {
            while (true) {
                val c = peekRaw()
                if (c < 0) return -1
                if (c <= ' '.code || c == '\uFEFF'.code) {
                    readRawChar()
                    continue
                }
                if (c == '/'.code) {
                    skipComment()
                    continue
                }
                return c
            }
        }

        @Throws(IOException::class)
        private fun skipComment() {
            readRawChar() // consume '/'
            when (peekRaw()) {
                '/'.code -> {
                    readRawChar()
                    while (true) {
                        val ch = readRawChar()
                        if (ch < 0 || ch == '\n'.code || ch == '\r'.code) break
                    }
                }
                '*'.code -> {
                    readRawChar()
                    var prev = -1
                    while (true) {
                        val ch = readRawChar()
                        if (ch < 0) throw IOException("备份文件注释未闭合")
                        if (prev == '*'.code && ch == '/'.code) break
                        prev = ch
                    }
                }
                else -> throw IOException("备份文件 JSON 格式无效")
            }
        }

        @Throws(IOException::class)
        fun expect(expected: Char) {
            if (peekTokenChar() != expected.code) {
                throw IOException("备份文件 JSON 格式无效")
            }
            readRawChar()
        }

        @Throws(IOException::class)
        fun readString(): String {
            expect('"')
            val out = StringBuilder(64)
            while (true) {
                val c = readRawChar()
                if (c < 0) throw IOException("备份文件字符串未闭合")
                if (c == '"'.code) return out.toString()
                out.append(if (c == '\\'.code) readEscape() else c.toChar())
            }
        }

        @Throws(IOException::class)
        fun streamStringToFile(dst: File, maxBytes: Long): Long {
            expect('"')
            val outBuf = ByteArray(SPOOL_BUFFER_BYTES)
            var outLen = 0
            var totalWritten = 0L

            fun flushSpool(fos: FileOutputStream) {
                if (outLen <= 0) return
                totalWritten += outLen
                if (totalWritten > maxBytes) throw IOException(SUBSCRIPTION_LIMIT_ERROR)
                fos.write(outBuf, 0, outLen)
                outLen = 0
            }

            fun emitUtf8(fos: FileOutputStream, cp: Int) {
                if (outLen + 4 > outBuf.size) flushSpool(fos)
                when {
                    cp < 0x80 -> outBuf[outLen++] = cp.toByte()
                    cp < 0x800 -> {
                        outBuf[outLen++] = (0xC0 or (cp shr 6)).toByte()
                        outBuf[outLen++] = (0x80 or (cp and 0x3F)).toByte()
                    }
                    cp <= 0xFFFF -> {
                        outBuf[outLen++] = (0xE0 or (cp shr 12)).toByte()
                        outBuf[outLen++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                        outBuf[outLen++] = (0x80 or (cp and 0x3F)).toByte()
                    }
                    else -> {
                        outBuf[outLen++] = (0xF0 or (cp shr 18)).toByte()
                        outBuf[outLen++] = (0x80 or ((cp shr 12) and 0x3F)).toByte()
                        outBuf[outLen++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                        outBuf[outLen++] = (0x80 or (cp and 0x3F)).toByte()
                    }
                }
            }

            FileOutputStream(dst).use { fos ->
                while (true) {
                    if (pos >= limit && !fill()) {
                        throw IOException("备份文件字符串未闭合")
                    }
                    // Fast path for contiguous plain ASCII runs inside charBuf
                    val local = charBuf
                    var p = pos
                    val lim = limit
                    while (p < lim) {
                        val ch = local[p]
                        val code = ch.code
                        if (ch == '"' || ch == '\\' || code >= 0x80) break
                        if (outLen >= outBuf.size) flushSpool(fos)
                        outBuf[outLen++] = code.toByte()
                        p++
                    }
                    pos = p
                    if (p >= lim) continue

                    val next = local[pos++]
                    if (next == '"') break
                    val decoded = if (next == '\\') readEscape() else next
                    if (Character.isHighSurrogate(decoded)) {
                        val following = peekRaw()
                        if (following == '\\'.code) {
                            readRawChar()
                            val esc = readEscape()
                            if (Character.isLowSurrogate(esc)) {
                                emitUtf8(fos, Character.toCodePoint(decoded, esc))
                            } else {
                                emitUtf8(fos, 0xFFFD)
                                emitUtf8(fos, esc.code)
                            }
                        } else if (following >= 0 && Character.isLowSurrogate(following.toChar())) {
                            val low = readRawChar().toChar()
                            emitUtf8(fos, Character.toCodePoint(decoded, low))
                        } else {
                            emitUtf8(fos, 0xFFFD)
                        }
                    } else {
                        emitUtf8(fos, decoded.code)
                    }
                }
                flushSpool(fos)
            }
            return totalWritten
        }

        @Throws(IOException::class)
        private fun readEscape(): Char {
            val ch = readRawChar()
            if (ch < 0) throw IOException("备份文件转义序列不完整")
            return when (ch) {
                '"'.code -> '"'
                '\\'.code -> '\\'
                '/'.code -> '/'
                'b'.code -> '\b'
                'f'.code -> '\u000C'
                'n'.code -> '\n'
                'r'.code -> '\r'
                't'.code -> '\t'
                'u'.code -> {
                    var value = 0
                    repeat(4) {
                        val digit = Character.digit(readRawChar(), 16)
                        if (digit < 0) throw IOException("备份文件 Unicode 转义无效")
                        value = (value shl 4) or digit
                    }
                    value.toChar()
                }
                else -> throw IOException("备份文件存在非法转义字符")
            }
        }

        @Throws(Exception::class)
        fun readValue(): Any {
            return when (peekTokenChar()) {
                -1 -> throw IOException("备份文件意外结束")
                '{'.code -> readObject()
                '['.code -> readArray()
                '"'.code -> readString()
                't'.code -> {
                    expectWord("true")
                    java.lang.Boolean.TRUE
                }
                'f'.code -> {
                    expectWord("false")
                    java.lang.Boolean.FALSE
                }
                'n'.code -> {
                    expectWord("null")
                    JSONObject.NULL
                }
                else -> readNumber()
            }
        }

        @Throws(Exception::class)
        fun readObject(): JSONObject {
            expect('{')
            val obj = JSONObject()
            if (peekTokenChar() == '}'.code) {
                readRawChar()
                return obj
            }
            while (true) {
                val key = readString()
                expect(':')
                obj.put(key, readValue())
                when (peekTokenChar()) {
                    ','.code -> readRawChar()
                    '}'.code -> {
                        readRawChar()
                        return obj
                    }
                    else -> throw IOException("备份文件 JSON 对象缺少分隔符")
                }
            }
        }

        @Throws(Exception::class)
        fun readArray(): JSONArray {
            expect('[')
            val arr = JSONArray()
            if (peekTokenChar() == ']'.code) {
                readRawChar()
                return arr
            }
            while (true) {
                arr.put(readValue())
                when (peekTokenChar()) {
                    ','.code -> readRawChar()
                    ']'.code -> {
                        readRawChar()
                        return arr
                    }
                    else -> throw IOException("备份文件 JSON 数组缺少分隔符")
                }
            }
        }

        @Throws(IOException::class)
        private fun expectWord(word: String) {
            for (ch in word) {
                if (readRawChar() != ch.code) throw IOException("备份文件 JSON 字面量无效")
            }
        }

        @Throws(IOException::class)
        private fun readNumber(): Number {
            val sb = StringBuilder(24)
            var floating = false
            while (true) {
                val c = peekRaw()
                val isDigitOrSign =
                    (c in '0'.code..'9'.code) || c == '-'.code || c == '+'.code
                val isFloatChar = c == '.'.code || c == 'e'.code || c == 'E'.code
                if (isDigitOrSign || isFloatChar) {
                    if (isFloatChar) floating = true
                    sb.append(readRawChar().toChar())
                } else {
                    break
                }
            }
            if (sb.isEmpty()) throw IOException("备份文件数字无效")
            val token = sb.toString()
            return try {
                if (floating) {
                    java.lang.Double.valueOf(token)
                } else {
                    val longVal = token.toLong()
                    if (longVal in Int.MIN_VALUE..Int.MAX_VALUE) {
                        Integer.valueOf(longVal.toInt())
                    } else {
                        java.lang.Long.valueOf(longVal)
                    }
                }
            } catch (err: NumberFormatException) {
                throw IOException("备份文件数字格式无效：$token", err)
            }
        }
    }
}
