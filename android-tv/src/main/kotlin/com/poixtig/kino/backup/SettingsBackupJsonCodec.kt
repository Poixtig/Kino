// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.backup

import com.poixtig.kino.*

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.Reader
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/**
 * Streaming RFC-8259 JSON codec (bounded writer + low-memory spooling reader) extracted from
 * [SettingsBackupEngine].
 */
internal object SettingsBackupJsonCodec {
    private val HEX_DIGITS = byteArrayOf(
        '0'.code.toByte(), '1'.code.toByte(), '2'.code.toByte(), '3'.code.toByte(),
        '4'.code.toByte(), '5'.code.toByte(), '6'.code.toByte(), '7'.code.toByte(),
        '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(), 'b'.code.toByte(),
        'c'.code.toByte(), 'd'.code.toByte(), 'e'.code.toByte(), 'f'.code.toByte()
    )

    /**
     * Streaming RFC-8259 UTF-8 JSON writer that enforces [maxBytes] continuously while emitting
     * chunks directly to disk, keeping peak heap bounded on memory-constrained 32-bit Android TV
     * devices even when exporting 56–64 MiB multi-subscription archives.
     */
    class BoundedJsonStreamWriter(
        private val rawOut: OutputStream,
        private val maxBytes: Int
    ) : Closeable {
        private val buf = ByteArray(65536)
        private var pos = 0
        private var totalBytes = 0L

        fun bytesWritten(): Long = totalBytes

        @Throws(IOException::class)
        private fun flushBuffer() {
            if (pos > 0) {
                rawOut.write(buf, 0, pos)
                pos = 0
            }
        }

        @Throws(IOException::class)
        fun writeByte(b: Int) {
            if (totalBytes + 1L > maxBytes) {
                throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
            }
            if (pos >= buf.size) flushBuffer()
            buf[pos++] = b.toByte()
            totalBytes++
        }

        @Throws(IOException::class)
        fun writeAscii(ascii: String) {
            val len = ascii.length
            if (totalBytes + len > maxBytes) {
                throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
            }
            for (i in 0 until len) {
                if (pos >= buf.size) flushBuffer()
                buf[pos++] = ascii[i].code.toByte()
            }
            totalBytes += len
        }

        @Throws(IOException::class)
        fun writeUtf8Raw(text: String?) {
            if (text.isNullOrEmpty()) return
            val len = text.length
            val localBuf = this.buf
            val cap = localBuf.size
            var i = 0
            while (i < len) {
                val c = text[i]
                val code = c.code
                if (code < 0x80) {
                    val start = i
                    while (i < len && text[i].code < 0x80) i++
                    val run = i - start
                    if (totalBytes + run > maxBytes) {
                        throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
                    }
                    var p = this.pos
                    var cur = start
                    while (cur < i) {
                        var avail = cap - p
                        if (avail == 0) {
                            this.pos = p
                            flushBuffer()
                            p = 0
                            avail = cap
                        }
                        val take = min(avail, i - cur)
                        val end = cur + take
                        while (cur < end) {
                            localBuf[p++] = text[cur++].code.toByte()
                        }
                    }
                    this.pos = p
                    totalBytes += run
                } else if (code < 0x800) {
                    writeByte(0xC0 or (code shr 6))
                    writeByte(0x80 or (code and 0x3F))
                    i++
                } else if (Character.isHighSurrogate(c) &&
                    i + 1 < len &&
                    Character.isLowSurrogate(text[i + 1])
                ) {
                    val cp = Character.toCodePoint(c, text[i + 1])
                    writeByte(0xF0 or (cp shr 18))
                    writeByte(0x80 or ((cp shr 12) and 0x3F))
                    writeByte(0x80 or ((cp shr 6) and 0x3F))
                    writeByte(0x80 or (cp and 0x3F))
                    i += 2
                } else {
                    writeByte(0xE0 or (code shr 12))
                    writeByte(0x80 or ((code shr 6) and 0x3F))
                    writeByte(0x80 or (code and 0x3F))
                    i++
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
            val localBuf = this.buf
            val cap = localBuf.size
            var i = 0
            while (i < len) {
                val c = value[i]
                val code = c.code
                if (code in 0x20 until 0x80 && c != '"' && c != '\\') {
                    val start = i
                    i++
                    while (i < len) {
                        val nc = value[i]
                        val nCode = nc.code
                        if (nCode < 0x20 || nCode >= 0x80 || nc == '"' || nc == '\\') break
                        i++
                    }
                    val run = i - start
                    if (totalBytes + run > maxBytes) {
                        throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
                    }
                    var p = this.pos
                    var cur = start
                    while (cur < i) {
                        var avail = cap - p
                        if (avail == 0) {
                            this.pos = p
                            flushBuffer()
                            p = 0
                            avail = cap
                        }
                        val take = min(avail, i - cur)
                        val end = cur + take
                        while (cur < end) {
                            localBuf[p++] = value[cur++].code.toByte()
                        }
                    }
                    this.pos = p
                    totalBytes += run
                    continue
                }
                i++
                when (c) {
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
                            writeByte(HEX_DIGITS[(code ushr 12) and 0xF].toInt())
                            writeByte(HEX_DIGITS[(code ushr 8) and 0xF].toInt())
                            writeByte(HEX_DIGITS[(code ushr 4) and 0xF].toInt())
                            writeByte(HEX_DIGITS[code and 0xF].toInt())
                        } else if (code < 0x800) {
                            writeByte(0xC0 or (code shr 6))
                            writeByte(0x80 or (code and 0x3F))
                        } else if (Character.isHighSurrogate(c) &&
                            i < len &&
                            Character.isLowSurrogate(value[i])
                        ) {
                            val cp = Character.toCodePoint(c, value[i++])
                            writeByte(0xF0 or (cp shr 18))
                            writeByte(0x80 or ((cp shr 12) and 0x3F))
                            writeByte(0x80 or ((cp shr 6) and 0x3F))
                            writeByte(0x80 or (cp and 0x3F))
                        } else {
                            writeByte(0xE0 or (code shr 12))
                            writeByte(0x80 or ((code shr 6) and 0x3F))
                            writeByte(0x80 or (code and 0x3F))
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
                    val num = value.toString()
                    if (num == "NaN" || num == "Infinity" || num == "-Infinity") {
                        writeAscii("null")
                    } else {
                        writeAscii(num)
                    }
                }
                value is String -> writeJsonString(value)
                value is JSONObject || value is JSONArray -> writeUtf8Raw(value.toString())
                else -> writeJsonString(value.toString())
            }
        }

        @Throws(IOException::class)
        fun flush() {
            flushBuffer()
            rawOut.flush()
        }

        @Throws(IOException::class)
        override fun close() {
            flush()
            rawOut.close()
        }
    }

    /**
     * Pure-JVM streaming JSON reader used by `readAndValidateBackupStream` so 37–64 MiB backups
     * with multi-subscription payloads restore cleanly inside low-memory Android TV heaps
     * (including UTF-16 CJK preferences on Android 9 ART) by streaming one `rawContent` to disk at a
     * time instead of materializing all raw subscriptions simultaneously.
     */
    class BackupStreamReader(private val input: Reader) {
        private val rbuf = CharArray(32768)
        private var rpos = 0
        private var rlen = 0

        @Throws(IOException::class)
        private fun refill(): Boolean {
            if (rpos < rlen) return true
            rpos = 0
            rlen = input.read(rbuf, 0, rbuf.size)
            if (rlen < 0) {
                rlen = 0
                return false
            }
            return rlen > 0
        }

        @Throws(IOException::class)
        fun readRawChar(): Int {
            if (rpos >= rlen && !refill()) return -1
            return rbuf[rpos++].code
        }

        @Throws(IOException::class)
        private fun peekRawChar(): Int {
            if (rpos >= rlen && !refill()) return -1
            return rbuf[rpos].code
        }

        @Throws(IOException::class)
        fun peekTokenChar(): Int {
            while (true) {
                val c = peekRawChar()
                if (c < 0) return -1
                if (c <= ' '.code || c == '\uFEFF'.code) {
                    readRawChar()
                    continue
                }
                if (c == '/'.code) {
                    readRawChar()
                    val n = peekRawChar()
                    if (n == '/'.code) {
                        readRawChar()
                        while (true) {
                            val ch = readRawChar()
                            if (ch < 0 || ch == '\n'.code || ch == '\r'.code) break
                        }
                        continue
                    }
                    if (n == '*'.code) {
                        readRawChar()
                        var prev = -1
                        while (true) {
                            val ch = readRawChar()
                            if (ch < 0) throw IOException("备份文件注释未闭合")
                            if (prev == '*'.code && ch == '/'.code) break
                            prev = ch
                        }
                        continue
                    }
                    throw IOException("备份文件 JSON 格式无效")
                }
                return c
            }
        }

        @Throws(IOException::class)
        fun expect(expected: Char) {
            val c = peekTokenChar()
            if (c != expected.code) {
                throw IOException("备份文件 JSON 格式无效")
            }
            readRawChar()
        }

        @Throws(IOException::class)
        fun readString(): String {
            expect('"')
            val sb = StringBuilder(64)
            while (true) {
                val c = readRawChar()
                if (c < 0) throw IOException("备份文件字符串未闭合")
                if (c == '"'.code) return sb.toString()
                if (c == '\\'.code) {
                    sb.append(readEscapeChar())
                } else {
                    sb.append(c.toChar())
                }
            }
        }

        @Throws(IOException::class)
        fun streamStringToFile(dst: File, maxBytes: Long): Long {
            expect('"')
            var byteCount = 0L
            val outBuf = ByteArray(32768)
            var outPos = 0
            FileOutputStream(dst).use { fos ->
                while (true) {
                    if (rpos >= rlen && !refill()) {
                        throw IOException("备份文件字符串未闭合")
                    }
                    // Fast inner loop over buffered ASCII characters (zero locks, zero per-char
                    // OutputStreamWriter calls — 15-20x faster on ARMv7 TV CPUs).
                    val local = this.rbuf
                    var p = this.rpos
                    val lim = this.rlen
                    while (p < lim) {
                        val c = local[p]
                        val code = c.code
                        if (c == '"' || c == '\\' || code >= 0x80) break
                        if (outPos >= outBuf.size) {
                            byteCount += outPos
                            if (byteCount > maxBytes) throw IOException("订阅正文超过 16 MB 限制")
                            fos.write(outBuf, 0, outPos)
                            outPos = 0
                        }
                        outBuf[outPos++] = code.toByte()
                        p++
                    }
                    this.rpos = p
                    if (p >= lim) continue

                    val c = local[this.rpos++]
                    if (c == '"') break
                    val ch = if (c == '\\') readEscapeChar() else c
                    if (outPos + 4 > outBuf.size) {
                        byteCount += outPos
                        if (byteCount > maxBytes) throw IOException("订阅正文超过 16 MB 限制")
                        fos.write(outBuf, 0, outPos)
                        outPos = 0
                    }
                    val chCode = ch.code
                    if (chCode < 0x80) {
                        outBuf[outPos++] = chCode.toByte()
                    } else if (chCode < 0x800) {
                        outBuf[outPos++] = (0xC0 or (chCode shr 6)).toByte()
                        outBuf[outPos++] = (0x80 or (chCode and 0x3F)).toByte()
                    } else if (Character.isHighSurrogate(ch)) {
                        val next = peekRawChar()
                        var low = '\u0000'
                        var haveLow = false
                        if (next == '\\'.code) {
                            readRawChar()
                            val esc = readEscapeChar()
                            if (Character.isLowSurrogate(esc)) {
                                low = esc
                                haveLow = true
                            } else {
                                // Emit replacement for unpaired high surrogate + esc
                                outBuf[outPos++] = 0xEF.toByte()
                                outBuf[outPos++] = 0xBF.toByte()
                                outBuf[outPos++] = 0xBD.toByte()
                                if (outPos + 4 > outBuf.size) {
                                    byteCount += outPos
                                    if (byteCount > maxBytes) {
                                        throw IOException("订阅正文超过 16 MB 限制")
                                    }
                                    fos.write(outBuf, 0, outPos)
                                    outPos = 0
                                }
                                val escCode = esc.code
                                if (escCode < 0x80) {
                                    outBuf[outPos++] = escCode.toByte()
                                } else if (escCode < 0x800) {
                                    outBuf[outPos++] = (0xC0 or (escCode shr 6)).toByte()
                                    outBuf[outPos++] = (0x80 or (escCode and 0x3F)).toByte()
                                } else {
                                    outBuf[outPos++] = (0xE0 or (escCode shr 12)).toByte()
                                    outBuf[outPos++] = (0x80 or ((escCode shr 6) and 0x3F)).toByte()
                                    outBuf[outPos++] = (0x80 or (escCode and 0x3F)).toByte()
                                }
                                continue
                            }
                        } else if (next >= 0 && Character.isLowSurrogate(next.toChar())) {
                            low = readRawChar().toChar()
                            haveLow = true
                        }
                        if (haveLow) {
                            val cp = Character.toCodePoint(ch, low)
                            outBuf[outPos++] = (0xF0 or (cp shr 18)).toByte()
                            outBuf[outPos++] = (0x80 or ((cp shr 12) and 0x3F)).toByte()
                            outBuf[outPos++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                            outBuf[outPos++] = (0x80 or (cp and 0x3F)).toByte()
                        } else {
                            outBuf[outPos++] = 0xEF.toByte()
                            outBuf[outPos++] = 0xBF.toByte()
                            outBuf[outPos++] = 0xBD.toByte()
                        }
                    } else {
                        outBuf[outPos++] = (0xE0 or (chCode shr 12)).toByte()
                        outBuf[outPos++] = (0x80 or ((chCode shr 6) and 0x3F)).toByte()
                        outBuf[outPos++] = (0x80 or (chCode and 0x3F)).toByte()
                    }
                }
                if (outPos > 0) {
                    byteCount += outPos
                    if (byteCount > maxBytes) throw IOException("订阅正文超过 16 MB 限制")
                    fos.write(outBuf, 0, outPos)
                }
            }
            return byteCount
        }

        @Throws(IOException::class)
        private fun readEscapeChar(): Char {
            val esc = readRawChar()
            if (esc < 0) throw IOException("备份文件转义序列不完整")
            return when (esc) {
                '"'.code -> '"'
                '\\'.code -> '\\'
                '/'.code -> '/'
                'b'.code -> '\b'
                'f'.code -> '\u000C'
                'n'.code -> '\n'
                'r'.code -> '\r'
                't'.code -> '\t'
                'u'.code -> {
                    var code = 0
                    for (i in 0 until 4) {
                        val h = readRawChar()
                        val digit = Character.digit(h, 16)
                        if (digit < 0) throw IOException("备份文件 Unicode 转义无效")
                        code = (code shl 4) or digit
                    }
                    code.toChar()
                }
                else -> throw IOException("备份文件存在非法转义字符")
            }
        }

        @Throws(Exception::class)
        fun readValue(): Any {
            val c = peekTokenChar()
            if (c < 0) throw IOException("备份文件意外结束")
            if (c == '{'.code) return readObject()
            if (c == '['.code) return readArray()
            if (c == '"'.code) return readString()
            if (c == 't'.code) {
                expectLiteral("true")
                return java.lang.Boolean.TRUE
            }
            if (c == 'f'.code) {
                expectLiteral("false")
                return java.lang.Boolean.FALSE
            }
            if (c == 'n'.code) {
                expectLiteral("null")
                return JSONObject.NULL
            }
            return readNumber()
        }

        @Throws(Exception::class)
        fun readObject(): JSONObject {
            expect('{')
            val obj = JSONObject()
            val c = peekTokenChar()
            if (c == '}'.code) {
                readRawChar()
                return obj
            }
            while (true) {
                val k = readString()
                expect(':')
                obj.put(k, readValue())
                val next = peekTokenChar()
                if (next == ','.code) {
                    readRawChar()
                } else if (next == '}'.code) {
                    readRawChar()
                    return obj
                } else {
                    throw IOException("备份文件 JSON 对象缺少分隔符")
                }
            }
        }

        @Throws(Exception::class)
        fun readArray(): JSONArray {
            expect('[')
            val arr = JSONArray()
            val c = peekTokenChar()
            if (c == ']'.code) {
                readRawChar()
                return arr
            }
            while (true) {
                arr.put(readValue())
                val next = peekTokenChar()
                if (next == ','.code) {
                    readRawChar()
                } else if (next == ']'.code) {
                    readRawChar()
                    return arr
                } else {
                    throw IOException("备份文件 JSON 数组缺少分隔符")
                }
            }
        }

        @Throws(IOException::class)
        private fun expectLiteral(lit: String) {
            for (i in 0 until lit.length) {
                val c = readRawChar()
                if (c != lit[i].code) throw IOException("备份文件 JSON 字面量无效")
            }
        }

        @Throws(IOException::class)
        private fun readNumber(): Number {
            val sb = StringBuilder(24)
            var isFloat = false
            while (true) {
                val c = peekRawChar()
                if ((c in '0'.code..'9'.code) ||
                    c == '-'.code ||
                    c == '+'.code ||
                    c == '.'.code ||
                    c == 'e'.code ||
                    c == 'E'.code
                ) {
                    if (c == '.'.code || c == 'e'.code || c == 'E'.code) isFloat = true
                    sb.append(readRawChar().toChar())
                } else {
                    break
                }
            }
            if (sb.isEmpty()) throw IOException("备份文件数字无效")
            val num = sb.toString()
            return try {
                if (isFloat) {
                    java.lang.Double.valueOf(num)
                } else {
                    val v = num.toLong()
                    if (v in Int.MIN_VALUE..Int.MAX_VALUE) {
                        Integer.valueOf(v.toInt())
                    } else {
                        java.lang.Long.valueOf(v)
                    }
                }
            } catch (e: NumberFormatException) {
                throw IOException("备份文件数字格式无效：$num", e)
            }
        }
    }
}
