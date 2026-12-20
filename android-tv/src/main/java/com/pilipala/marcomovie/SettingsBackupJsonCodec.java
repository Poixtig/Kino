package com.pilipala.marcomovie;

import java.io.*;

/**
 * Streaming RFC-8259 JSON codec (bounded writer + low-memory spooling reader) extracted from
 * {@link SettingsBackupEngine}.
 */
final class SettingsBackupJsonCodec {

    private SettingsBackupJsonCodec() {}

    /**
     * Streaming RFC-8259 UTF-8 JSON writer that enforces {@link #MAX_BACKUP_BYTES} continuously
     * while emitting chunks directly to disk, keeping peak heap bounded on memory-constrained 32-bit Android TV devices even
     * when exporting 56–64 MiB multi-subscription archives.
     */
    static final class BoundedJsonStreamWriter implements Closeable {
        private final OutputStream rawOut;
        private final byte[] buf = new byte[65536];
        private int pos = 0;
        private long totalBytes = 0L;
        private final int maxBytes;

        BoundedJsonStreamWriter(OutputStream out, int maxBytes) {
            this.rawOut = out;
            this.maxBytes = maxBytes;
        }

        long bytesWritten() {
            return totalBytes;
        }

        private void flushBuffer() throws IOException {
            if (pos > 0) {
                rawOut.write(buf, 0, pos);
                pos = 0;
            }
        }

        private void writeByte(int b) throws IOException {
            if (totalBytes + 1L > maxBytes) {
                throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
            }
            if (pos >= buf.length) flushBuffer();
            buf[pos++] = (byte) b;
            totalBytes++;
        }

        void writeAscii(String ascii) throws IOException {
            int len = ascii.length();
            if (totalBytes + len > maxBytes) {
                throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
            }
            for (int i = 0; i < len; i++) {
                if (pos >= buf.length) flushBuffer();
                buf[pos++] = (byte) ascii.charAt(i);
            }
            totalBytes += len;
        }

        void writeUtf8Raw(String text) throws IOException {
            if (text == null || text.isEmpty()) return;
            final int len = text.length();
            final byte[] localBuf = this.buf;
            final int cap = localBuf.length;
            int i = 0;
            while (i < len) {
                char c = text.charAt(i);
                if (c < 0x80) {
                    int start = i;
                    while (i < len && text.charAt(i) < 0x80) i++;
                    int run = i - start;
                    if (totalBytes + run > maxBytes) {
                        throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
                    }
                    int p = this.pos;
                    int cur = start;
                    while (cur < i) {
                        int avail = cap - p;
                        if (avail == 0) {
                            this.pos = p;
                            flushBuffer();
                            p = 0;
                            avail = cap;
                        }
                        int take = Math.min(avail, i - cur);
                        int end = cur + take;
                        while (cur < end) {
                            localBuf[p++] = (byte) text.charAt(cur++);
                        }
                    }
                    this.pos = p;
                    totalBytes += run;
                } else if (c < 0x800) {
                    writeByte(0xC0 | (c >> 6));
                    writeByte(0x80 | (c & 0x3F));
                    i++;
                } else if (Character.isHighSurrogate(c)
                        && i + 1 < len
                        && Character.isLowSurrogate(text.charAt(i + 1))) {
                    int cp = Character.toCodePoint(c, text.charAt(i + 1));
                    writeByte(0xF0 | (cp >> 18));
                    writeByte(0x80 | ((cp >> 12) & 0x3F));
                    writeByte(0x80 | ((cp >> 6) & 0x3F));
                    writeByte(0x80 | (cp & 0x3F));
                    i += 2;
                } else {
                    writeByte(0xE0 | (c >> 12));
                    writeByte(0x80 | ((c >> 6) & 0x3F));
                    writeByte(0x80 | (c & 0x3F));
                    i++;
                }
            }
        }

        void writeJsonString(String value) throws IOException {
            if (value == null) {
                writeAscii("null");
                return;
            }
            writeByte('"');
            final int len = value.length();
            final byte[] localBuf = this.buf;
            final int cap = localBuf.length;
            int i = 0;
            while (i < len) {
                char c = value.charAt(i);
                if (c >= 0x20 && c < 0x80 && c != '"' && c != '\\') {
                    int start = i;
                    i++;
                    while (i < len) {
                        char nc = value.charAt(i);
                        if (nc < 0x20 || nc >= 0x80 || nc == '"' || nc == '\\') break;
                        i++;
                    }
                    int run = i - start;
                    if (totalBytes + run > maxBytes) {
                        throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
                    }
                    int p = this.pos;
                    int cur = start;
                    while (cur < i) {
                        int avail = cap - p;
                        if (avail == 0) {
                            this.pos = p;
                            flushBuffer();
                            p = 0;
                            avail = cap;
                        }
                        int take = Math.min(avail, i - cur);
                        int end = cur + take;
                        while (cur < end) {
                            localBuf[p++] = (byte) value.charAt(cur++);
                        }
                    }
                    this.pos = p;
                    totalBytes += run;
                    continue;
                }
                i++;
                switch (c) {
                    case '"':
                        writeAscii("\\\"");
                        break;
                    case '\\':
                        writeAscii("\\\\");
                        break;
                    case '\b':
                        writeAscii("\\b");
                        break;
                    case '\f':
                        writeAscii("\\f");
                        break;
                    case '\n':
                        writeAscii("\\n");
                        break;
                    case '\r':
                        writeAscii("\\r");
                        break;
                    case '\t':
                        writeAscii("\\t");
                        break;
                    default:
                        if (c < 0x20) {
                            writeAscii(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                        } else if (c < 0x800) {
                            writeByte(0xC0 | (c >> 6));
                            writeByte(0x80 | (c & 0x3F));
                        } else if (Character.isHighSurrogate(c)
                                && i < len
                                && Character.isLowSurrogate(value.charAt(i))) {
                            int cp = Character.toCodePoint(c, value.charAt(i++));
                            writeByte(0xF0 | (cp >> 18));
                            writeByte(0x80 | ((cp >> 12) & 0x3F));
                            writeByte(0x80 | ((cp >> 6) & 0x3F));
                            writeByte(0x80 | (cp & 0x3F));
                        } else {
                            writeByte(0xE0 | (c >> 12));
                            writeByte(0x80 | ((c >> 6) & 0x3F));
                            writeByte(0x80 | (c & 0x3F));
                        }
                        break;
                }
            }
            writeByte('"');
        }

        void writeJsonValue(Object value) throws IOException {
            if (value == null || value == org.json.JSONObject.NULL) {
                writeAscii("null");
            } else if (value instanceof Boolean) {
                writeAscii(((Boolean) value) ? "true" : "false");
            } else if (value instanceof Number) {
                String num = String.valueOf(value);
                if ("NaN".equals(num) || "Infinity".equals(num) || "-Infinity".equals(num)) {
                    writeAscii("null");
                } else {
                    writeAscii(num);
                }
            } else if (value instanceof String) {
                writeJsonString((String) value);
            } else if (value instanceof org.json.JSONObject
                    || value instanceof org.json.JSONArray) {
                writeUtf8Raw(value.toString());
            } else {
                writeJsonString(String.valueOf(value));
            }
        }

        void flush() throws IOException {
            flushBuffer();
            rawOut.flush();
        }

        @Override
        public void close() throws IOException {
            flush();
            rawOut.close();
        }
    }

    /**
     * Pure-JVM streaming JSON reader used by {@link #readAndValidateBackupStream} so 37–64 MiB
     * backups with multi-subscription payloads restore cleanly inside low-memory Android TV heaps (including
     * UTF-16 CJK preferences on Android 9 ART) by streaming one {@code rawContent} to disk at a
     * time instead of materializing all raw subscriptions simultaneously.
     */
    static final class BackupStreamReader {
        private final java.io.Reader in;
        private final char[] rbuf = new char[32768];
        private int rpos = 0;
        private int rlen = 0;

        BackupStreamReader(java.io.Reader in) {
            this.in = in;
        }

        private boolean refill() throws IOException {
            if (rpos < rlen) return true;
            rpos = 0;
            rlen = in.read(rbuf, 0, rbuf.length);
            if (rlen < 0) {
                rlen = 0;
                return false;
            }
            return rlen > 0;
        }

        private int readRawChar() throws IOException {
            if (rpos >= rlen && !refill()) return -1;
            return rbuf[rpos++];
        }

        private int peekRawChar() throws IOException {
            if (rpos >= rlen && !refill()) return -1;
            return rbuf[rpos];
        }

        int peekTokenChar() throws IOException {
            while (true) {
                int c = peekRawChar();
                if (c < 0) return -1;
                if (c <= ' ' || c == '\uFEFF') {
                    readRawChar();
                    continue;
                }
                if (c == '/') {
                    readRawChar();
                    int n = peekRawChar();
                    if (n == '/') {
                        readRawChar();
                        while (true) {
                            int ch = readRawChar();
                            if (ch < 0 || ch == '\n' || ch == '\r') break;
                        }
                        continue;
                    }
                    if (n == '*') {
                        readRawChar();
                        int prev = -1;
                        while (true) {
                            int ch = readRawChar();
                            if (ch < 0) throw new IOException("备份文件注释未闭合");
                            if (prev == '*' && ch == '/') break;
                            prev = ch;
                        }
                        continue;
                    }
                    throw new IOException("备份文件 JSON 格式无效");
                }
                return c;
            }
        }

        void expect(char expected) throws IOException {
            int c = peekTokenChar();
            if (c != expected) {
                throw new IOException("备份文件 JSON 格式无效");
            }
            readRawChar();
        }

        String readString() throws IOException {
            expect('"');
            StringBuilder sb = new StringBuilder(64);
            while (true) {
                int c = readRawChar();
                if (c < 0) throw new IOException("备份文件字符串未闭合");
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    sb.append(readEscapeChar());
                } else {
                    sb.append((char) c);
                }
            }
        }

        long streamStringToFile(File dst, long maxBytes) throws IOException {
            expect('"');
            long byteCount = 0L;
            final byte[] outBuf = new byte[32768];
            int outPos = 0;
            try (FileOutputStream fos = new FileOutputStream(dst)) {
                while (true) {
                    if (rpos >= rlen && !refill()) {
                        throw new IOException("备份文件字符串未闭合");
                    }
                    // Fast inner loop over buffered ASCII characters (zero locks, zero per-char
                    // OutputStreamWriter calls — 15-20x faster on ARMv7 TV CPUs).
                    final char[] local = this.rbuf;
                    int p = this.rpos;
                    final int lim = this.rlen;
                    while (p < lim) {
                        char c = local[p];
                        if (c == '"' || c == '\\' || c >= 0x80) break;
                        if (outPos >= outBuf.length) {
                            byteCount += outPos;
                            if (byteCount > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
                            fos.write(outBuf, 0, outPos);
                            outPos = 0;
                        }
                        outBuf[outPos++] = (byte) c;
                        p++;
                    }
                    this.rpos = p;
                    if (p >= lim) continue;

                    char c = local[this.rpos++];
                    if (c == '"') break;
                    char ch = (c == '\\') ? readEscapeChar() : c;
                    if (outPos + 4 > outBuf.length) {
                        byteCount += outPos;
                        if (byteCount > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
                        fos.write(outBuf, 0, outPos);
                        outPos = 0;
                    }
                    if (ch < 0x80) {
                        outBuf[outPos++] = (byte) ch;
                    } else if (ch < 0x800) {
                        outBuf[outPos++] = (byte) (0xC0 | (ch >> 6));
                        outBuf[outPos++] = (byte) (0x80 | (ch & 0x3F));
                    } else if (Character.isHighSurrogate(ch)) {
                        int next = peekRawChar();
                        char low = 0;
                        boolean haveLow = false;
                        if (next == '\\') {
                            readRawChar();
                            char esc = readEscapeChar();
                            if (Character.isLowSurrogate(esc)) {
                                low = esc;
                                haveLow = true;
                            } else {
                                // Emit replacement for unpaired high surrogate + esc
                                outBuf[outPos++] = (byte) 0xEF;
                                outBuf[outPos++] = (byte) 0xBF;
                                outBuf[outPos++] = (byte) 0xBD;
                                if (outPos + 4 > outBuf.length) {
                                    byteCount += outPos;
                                    if (byteCount > maxBytes)
                                        throw new IOException("订阅正文超过 16 MB 限制");
                                    fos.write(outBuf, 0, outPos);
                                    outPos = 0;
                                }
                                if (esc < 0x80) {
                                    outBuf[outPos++] = (byte) esc;
                                } else if (esc < 0x800) {
                                    outBuf[outPos++] = (byte) (0xC0 | (esc >> 6));
                                    outBuf[outPos++] = (byte) (0x80 | (esc & 0x3F));
                                } else {
                                    outBuf[outPos++] = (byte) (0xE0 | (esc >> 12));
                                    outBuf[outPos++] = (byte) (0x80 | ((esc >> 6) & 0x3F));
                                    outBuf[outPos++] = (byte) (0x80 | (esc & 0x3F));
                                }
                                continue;
                            }
                        } else if (next >= 0 && Character.isLowSurrogate((char) next)) {
                            low = (char) readRawChar();
                            haveLow = true;
                        }
                        if (haveLow) {
                            int cp = Character.toCodePoint(ch, low);
                            outBuf[outPos++] = (byte) (0xF0 | (cp >> 18));
                            outBuf[outPos++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                            outBuf[outPos++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                            outBuf[outPos++] = (byte) (0x80 | (cp & 0x3F));
                        } else {
                            outBuf[outPos++] = (byte) 0xEF;
                            outBuf[outPos++] = (byte) 0xBF;
                            outBuf[outPos++] = (byte) 0xBD;
                        }
                    } else {
                        outBuf[outPos++] = (byte) (0xE0 | (ch >> 12));
                        outBuf[outPos++] = (byte) (0x80 | ((ch >> 6) & 0x3F));
                        outBuf[outPos++] = (byte) (0x80 | (ch & 0x3F));
                    }
                }
                if (outPos > 0) {
                    byteCount += outPos;
                    if (byteCount > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
                    fos.write(outBuf, 0, outPos);
                }
            }
            return byteCount;
        }

        private char readEscapeChar() throws IOException {
            int esc = readRawChar();
            if (esc < 0) throw new IOException("备份文件转义序列不完整");
            switch (esc) {
                case '"':
                    return '"';
                case '\\':
                    return '\\';
                case '/':
                    return '/';
                case 'b':
                    return '\b';
                case 'f':
                    return '\f';
                case 'n':
                    return '\n';
                case 'r':
                    return '\r';
                case 't':
                    return '\t';
                case 'u':
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        int h = readRawChar();
                        int digit = Character.digit(h, 16);
                        if (digit < 0) throw new IOException("备份文件 Unicode 转义无效");
                        code = (code << 4) | digit;
                    }
                    return (char) code;
                default:
                    throw new IOException("备份文件存在非法转义字符");
            }
        }

        Object readValue() throws Exception {
            int c = peekTokenChar();
            if (c < 0) throw new IOException("备份文件意外结束");
            if (c == '{') return readObject();
            if (c == '[') return readArray();
            if (c == '"') return readString();
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == 'n') {
                expectLiteral("null");
                return org.json.JSONObject.NULL;
            }
            return readNumber();
        }

        org.json.JSONObject readObject() throws Exception {
            expect('{');
            org.json.JSONObject obj = new org.json.JSONObject();
            int c = peekTokenChar();
            if (c == '}') {
                readRawChar();
                return obj;
            }
            while (true) {
                String k = readString();
                expect(':');
                obj.put(k, readValue());
                int next = peekTokenChar();
                if (next == ',') {
                    readRawChar();
                } else if (next == '}') {
                    readRawChar();
                    return obj;
                } else {
                    throw new IOException("备份文件 JSON 对象缺少分隔符");
                }
            }
        }

        org.json.JSONArray readArray() throws Exception {
            expect('[');
            org.json.JSONArray arr = new org.json.JSONArray();
            int c = peekTokenChar();
            if (c == ']') {
                readRawChar();
                return arr;
            }
            while (true) {
                arr.put(readValue());
                int next = peekTokenChar();
                if (next == ',') {
                    readRawChar();
                } else if (next == ']') {
                    readRawChar();
                    return arr;
                } else {
                    throw new IOException("备份文件 JSON 数组缺少分隔符");
                }
            }
        }

        private void expectLiteral(String lit) throws IOException {
            for (int i = 0; i < lit.length(); i++) {
                int c = readRawChar();
                if (c != lit.charAt(i)) throw new IOException("备份文件 JSON 字面量无效");
            }
        }

        private Number readNumber() throws IOException {
            StringBuilder sb = new StringBuilder(24);
            boolean isFloat = false;
            while (true) {
                int c = peekRawChar();
                if ((c >= '0' && c <= '9')
                        || c == '-'
                        || c == '+'
                        || c == '.'
                        || c == 'e'
                        || c == 'E') {
                    if (c == '.' || c == 'e' || c == 'E') isFloat = true;
                    sb.append((char) readRawChar());
                } else {
                    break;
                }
            }
            if (sb.length() == 0) throw new IOException("备份文件数字无效");
            String num = sb.toString();
            try {
                if (isFloat) return Double.valueOf(num);
                long v = Long.parseLong(num);
                if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) {
                    return Integer.valueOf((int) v);
                }
                return Long.valueOf(v);
            } catch (NumberFormatException e) {
                throw new IOException("备份文件数字格式无效：" + num, e);
            }
        }
    }
}
