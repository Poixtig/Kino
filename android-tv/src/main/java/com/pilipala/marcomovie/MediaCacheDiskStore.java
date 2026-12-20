// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Disk storage, LRU eviction, atomic block/meta persistence, and HTTP Range/cache-key utilities
 * extracted from {@link MediaDiskCache}.
 */
final class MediaCacheDiskStore {
    private static final java.util.regex.Pattern RX_QUERY_OR_HASH = java.util.regex.Pattern.compile("[?#]");
    private static final long MAX_READ_FILE_BYTES = 16L * 1024L * 1024L;

    private MediaCacheDiskStore() {}

    static String cacheKeyFor(String url) {
        if (url == null) return sha256("");
        try {
            URI u = new URI(url);
            String host = u.getHost();
            String path = u.getPath();
            if (host != null && path != null && path.length() > 12) {
                String lower = host.toLowerCase(Locale.ROOT);
                String family;
                if (lower.equals("quark.cn") || lower.endsWith(".quark.cn")) {
                    family = "quark";
                } else if (lower.equals("uc.cn") || lower.endsWith(".uc.cn")) {
                    family = "uc";
                } else if (lower.equals("baidupcs.com")
                        || lower.endsWith(".baidupcs.com")
                        || lower.equals("pcs.baidu.com")
                        || lower.endsWith(".baidu.com")) {
                    family = "baidu";
                } else {
                    family = lower;
                }
                return sha256(family + "|" + path);
            }
        } catch (Exception ignored) {
        }
        return sha256(url);
    }

    static boolean isCacheableDirectUrl(String url, String declaredMime) {
        if (url == null || !Cms.isHttp(url)) return false;
        if (HlsStreamProxy.looksLikeHls(url, declaredMime)) return false;
        if (declaredMime != null && declaredMime.toLowerCase(Locale.ROOT).contains("dash")) {
            return false;
        }
        try {
            URI u = new URI(url);
            if (ProxyAddress.isLoopbackHost(u.getHost())) return false;
        } catch (Exception ignored) {
            return false;
        }
        String lower = RX_QUERY_OR_HASH.split(url, 2)[0].toLowerCase(Locale.ROOT);
        if (lower.contains("/proxy/play") || lower.contains("/proxy/")) {
            return false;
        }
        if (lower.endsWith(".mpd") || lower.endsWith(".m3u8") || lower.endsWith(".m3u")) {
            return false;
        }
        return true;
    }

    static boolean sameHostIgnoreCase(String urlA, String urlB) {
        if (urlA == null || urlB == null) return false;
        try {
            String hostA = new URI(urlA).getHost();
            String hostB = new URI(urlB).getHost();
            return hostA != null && hostB != null && hostA.equalsIgnoreCase(hostB);
        } catch (Exception ignored) {
            return false;
        }
    }

    static long[] parseRangeHeader(String rangeHeader, long total) {
        if (rangeHeader == null || total <= 0) return null;
        String s = rangeHeader.trim();
        if (!s.regionMatches(true, 0, "bytes=", 0, 6)) return null;
        String spec = s.substring(6).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (startPart.isEmpty()) {
                long suffix = Long.parseLong(endPart);
                if (suffix <= 0) return null;
                start = Math.max(0L, total - suffix);
                end = total - 1L;
            } else {
                start = Long.parseLong(startPart);
                end =
                        endPart.isEmpty()
                                ? total - 1L
                                : Math.min(total - 1L, Long.parseLong(endPart));
            }
            if (start < 0 || start >= total || end < start) return null;
            return new long[] {start, end};
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    static void trimIfNeeded(File rootDir, long maxBytes) {
        if (rootDir == null || !rootDir.isDirectory()) return;
        File[] children = rootDir.listFiles();
        if (children == null || children.length == 0) return;
        long total = 0L;
        List<File> dirs = new ArrayList<>();
        for (File child : children) {
            if (child.isDirectory()) {
                dirs.add(child);
                total += directoryBytes(child);
            }
        }
        if (total <= maxBytes) return;
        Collections.sort(
                dirs,
                new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return Long.compare(entryLastUsed(a), entryLastUsed(b));
                    }
                });
        for (File dir : dirs) {
            if (total <= maxBytes) break;
            long size = directoryBytes(dir);
            deleteRecursive(dir);
            total -= size;
        }
    }

    static void clear(File rootDir) {
        if (rootDir == null || !rootDir.isDirectory()) return;
        File[] children = rootDir.listFiles();
        if (children == null) return;
        for (File child : children) {
            deleteRecursive(child);
        }
    }

    static long entryLastUsed(File dir) {
        File meta = new File(dir, "meta.json");
        return meta.isFile() ? meta.lastModified() : dir.lastModified();
    }

    static long directoryBytes(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return file.length();
        File[] list = file.listFiles();
        if (list == null) return 0L;
        long sum = 0L;
        for (File item : list) sum += directoryBytes(item);
        return sum;
    }

    static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] list = file.listFiles();
            if (list != null) {
                for (File item : list) deleteRecursive(item);
            }
        }
        file.delete();
    }

    static MediaDiskCache.Meta loadMeta(File entryDir) {
        File file = new File(entryDir, "meta.json");
        if (!file.isFile()) return null;
        try {
            JSONObject obj = new JSONObject(new String(readFile(file), StandardCharsets.UTF_8));
            MediaDiskCache.Meta meta = new MediaDiskCache.Meta();
            meta.contentLength = obj.optLong("contentLength", -1L);
            meta.contentType = obj.optString("contentType", "application/octet-stream");
            meta.rangeSupported = obj.optBoolean("rangeSupported", true);
            meta.cappedRanges = obj.optBoolean("cappedRanges", false);
            return meta;
        } catch (Exception ignored) {
            return null;
        }
    }

    static void saveMeta(File entryDir, MediaDiskCache.Meta meta) {
        try {
            JSONObject obj =
                    new JSONObject()
                            .put("contentLength", meta.contentLength)
                            .put("contentType", meta.contentType)
                            .put("rangeSupported", meta.rangeSupported)
                            .put("cappedRanges", meta.cappedRanges);
            writeAtomically(
                    new File(entryDir, "meta.json"),
                    obj.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    static void touchMeta(File entryDir) {
        File meta = new File(entryDir, "meta.json");
        if (meta.isFile()) {
            meta.setLastModified(System.currentTimeMillis());
        }
    }

    static byte[] readExactUpTo(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 65536));
        byte[] buf = new byte[16384];
        int remaining = maxBytes;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) break;
            if (n > 0) {
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
        return out.toByteArray();
    }

    static byte[] readSliceFromFull(InputStream in, long skip, int length) throws IOException {
        byte[] discard = new byte[16384];
        long rem = skip;
        while (rem > 0) {
            int n = in.read(discard, 0, (int) Math.min(discard.length, rem));
            if (n < 0) return new byte[0];
            rem -= n;
        }
        return readExactUpTo(in, length);
    }

    static byte[] readFile(File file) throws IOException {
        long len = file.length();
        if (len < 0L || len > MAX_READ_FILE_BYTES) {
            throw new IOException("Cached file size out of safe bounds: " + len);
        }
        byte[] data = new byte[(int) len];
        int offset = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            while (offset < data.length) {
                int n = in.read(data, offset, data.length - offset);
                if (n < 0) break;
                offset += n;
            }
        }
        if (offset == data.length) return data;
        byte[] trimmed = new byte[offset];
        System.arraycopy(data, 0, trimmed, 0, offset);
        return trimmed;
    }

    static void writeAtomically(File target, byte[] data) throws IOException {
        File tmp =
                new File(
                        target.getParentFile(),
                        target.getName() + "." + Thread.currentThread().getId() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        } catch (IOException err) {
            tmp.delete();
            throw err;
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(data);
            } finally {
                tmp.delete();
            }
        }
    }

    static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
