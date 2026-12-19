// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Pure HTTP protocol parsing, response formatting, and danmaku stream decoding helpers extracted
 * from {@link LocalProxy}.
 */
final class LocalProxyHttpSupport {
    private LocalProxyHttpSupport() {}

    static String extractHeaderIgnoreCase(Object headersObj, String targetKey) {
        if (!(headersObj instanceof Map)) return null;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) headersObj).entrySet()) {
            if (e.getKey() != null
                    && String.valueOf(e.getKey()).equalsIgnoreCase(targetKey)
                    && e.getValue() != null) {
                return String.valueOf(e.getValue());
            }
        }
        return null;
    }

    static String reasonPhrase(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 206:
                return "Partial Content";
            case 301:
                return "Moved Permanently";
            case 302:
                return "Found";
            case 303:
                return "See Other";
            case 307:
                return "Temporary Redirect";
            case 308:
                return "Permanent Redirect";
            case 400:
                return "Bad Request";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 416:
                return "Range Not Satisfiable";
            case 502:
                return "Bad Gateway";
            default:
                return "Response";
        }
    }

    static long[] parseContentRange(String contentRange) {
        if (contentRange == null) return null;
        String s = contentRange.trim();
        if (!s.regionMatches(true, 0, "bytes ", 0, 6)) return null;
        int slash = s.indexOf('/');
        String rangePart = (slash > 6 ? s.substring(6, slash) : s.substring(6)).trim();
        String totalPart = slash > 6 ? s.substring(slash + 1).trim() : "*";
        int dash = rangePart.indexOf('-');
        if (dash <= 0 || dash >= rangePart.length() - 1) return null;
        try {
            long start = Long.parseLong(rangePart.substring(0, dash).trim());
            long end = Long.parseLong(rangePart.substring(dash + 1).trim());
            long total = "*".equals(totalPart) ? -1L : Long.parseLong(totalPart);
            if (end >= start && start >= 0) return new long[] {start, end, total};
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    static long parseClientRequestedEnd(String rangeHeader) {
        if (rangeHeader == null) return -1L;
        String s = rangeHeader.trim();
        if (!s.regionMatches(true, 0, "bytes=", 0, 6)) return -1L;
        int dash = s.indexOf('-', 6);
        if (dash < 0 || dash >= s.length() - 1) return -1L;
        String endPart = s.substring(dash + 1).trim();
        int comma = endPart.indexOf(',');
        if (comma >= 0) endPart = endPart.substring(0, comma).trim();
        if (endPart.isEmpty()) return -1L;
        try {
            return Long.parseLong(endPart);
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    static String encodeDanmakuUrl(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String sanitized = ProxyAddress.sanitizePathAndQuery(raw.trim());
        int schemeEnd = sanitized.indexOf("://");
        if (schemeEnd < 0) return sanitized;
        int pathStart = sanitized.indexOf('/', schemeEnd + 3);
        if (pathStart < 0) return sanitized;
        String prefix = sanitized.substring(0, pathStart);
        String tail = sanitized.substring(pathStart);
        StringBuilder sb = new StringBuilder(sanitized.length() + 16);
        sb.append(prefix);
        for (int i = 0; i < tail.length(); i++) {
            char ch = tail.charAt(i);
            if (ch < 0x80 && ch > 0x20) {
                sb.append(ch);
            } else {
                byte[] utf8 = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
                for (byte b : utf8) {
                    sb.append(String.format(Locale.ROOT, "%%%02X", b & 0xff));
                }
            }
        }
        return sb.toString();
    }

    static String decodeDanmakuResponseStream(InputStream rawStream, String encoding)
            throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int total = 0;
        int read;
        while ((read = rawStream.read(chunk)) != -1) {
            total += read;
            if (total > 8 * 1024 * 1024) throw new IOException("弹幕文件过大");
            buffer.write(chunk, 0, read);
        }
        byte[] bytes = buffer.toByteArray();
        if (bytes.length == 0) return "";
        String enc = encoding == null ? "" : encoding.toLowerCase(Locale.ROOT);
        if (enc.contains("gzip")
                || (bytes.length >= 2 && (bytes[0] & 0xff) == 0x1f && (bytes[1] & 0xff) == 0x8b)) {
            try (InputStream gz = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                return Cms.read(gz, 8 * 1024 * 1024);
            } catch (Exception ignored) {
            }
        }
        byte firstNonSpace = 0;
        for (byte b : bytes) {
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                firstNonSpace = b;
                break;
            }
        }
        if (enc.contains("deflate")
                || (firstNonSpace != '<' && firstNonSpace != '{' && firstNonSpace != '[')) {
            for (boolean nowrap : new boolean[] {true, false}) {
                // Explicitly release native zlib z_stream: InflaterInputStream does NOT call
                // inflater.end() when constructed with a caller-owned Inflater instance.
                Inflater inflater = new Inflater(nowrap);
                try (InputStream inf =
                        new InflaterInputStream(new ByteArrayInputStream(bytes), inflater)) {
                    String inflated = Cms.read(inf, 8 * 1024 * 1024);
                    String trimmed = inflated.trim();
                    if (trimmed.startsWith("<")
                            || trimmed.startsWith("{")
                            || trimmed.startsWith("[")) {
                        return inflated;
                    }
                } catch (Exception ignored) {
                } finally {
                    inflater.end();
                }
            }
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    static byte[] tryDirectDanmuFallback(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String candidate = rawUrl.trim();
        if (!Cms.isHttp(candidate)) return null;
        try {
            URL u = new URL(encodeDanmakuUrl(candidate));
            if (LocalProxy.loopbackHost(u.getHost())) {
                return null;
            }
            HttpURLConnection conn = ProxyAddress.openHttpConnection(u);
            try {
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(12000);
                conn.setInstanceFollowRedirects(true);
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("Accept-Encoding", "gzip, deflate");
                int status = conn.getResponseCode();
                if (status < 200 || status >= 300) {
                    return null;
                }
                String text;
                try (InputStream in = conn.getInputStream()) {
                    text = decodeDanmakuResponseStream(in, conn.getContentEncoding());
                }
                String trimmed = text == null ? "" : text.trim();
                boolean looksLikeDanmaku =
                        trimmed.startsWith("<?xml")
                                || trimmed.startsWith("<i")
                                || trimmed.startsWith("<d ")
                                || trimmed.startsWith("<danmaku")
                                || trimmed.startsWith("{")
                                || trimmed.startsWith("[");
                if (looksLikeDanmaku && !trimmed.isEmpty()) {
                    return text.getBytes(StandardCharsets.UTF_8);
                }
                return null;
            } finally {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean safe(String s) {
        return s != null && s.indexOf('\r') < 0 && s.indexOf('\n') < 0;
    }

    static void simple(OutputStream o, int status, String message) throws IOException {
        byte[] b = message.getBytes(StandardCharsets.UTF_8);
        o.write(
                ("HTTP/1.1 "
                                + status
                                + " "
                                + reasonPhrase(status)
                                + "\r\n"
                                + "Content-Type: text/plain; charset=utf-8\r\n"
                                + "Connection: close\r\n"
                                + "Content-Length: "
                                + b.length
                                + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
        o.write(b);
        o.flush();
    }
}
