package com.pilipala.marcomovie;

import android.content.Context;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Multi-provider online subtitle search & download helper for the in-player subtitle menu.
 * Concurrently queries OpenSubtitles and ASSRT (Shooter-compatible) public search endpoints,
 * prioritizes Chinese/bilingual tracks, and automatically unpacks .gz and .zip subtitle archives.
 */
final class KinoOnlineSubtitleClient {
    private static final long SEARCH_DEADLINE_MS = 9000L;
    private static final int MAX_CACHED_SUB_FILES = 24;
    private static final ThreadPoolExecutor SEARCH_POOL = createSearchPool();

    private static ThreadPoolExecutor createSearchPool() {
        ThreadPoolExecutor exec =
                new ThreadPoolExecutor(
                        2,
                        4,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(8),
                        new ThreadFactory() {
                            @Override
                            public Thread newThread(Runnable r) {
                                Thread t = new Thread(r, "kino-sub-search");
                                t.setDaemon(true);
                                return t;
                            }
                        },
                        new ThreadPoolExecutor.DiscardOldestPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    static final class Result {
        final String title;
        final String langLabel;
        final String format;
        final String downloadUrl;
        final int downloads;
        final String provider;

        Result(
                String title,
                String langLabel,
                String format,
                String downloadUrl,
                int downloads,
                String provider) {
            this.title = title;
            this.langLabel = langLabel;
            this.format = format;
            this.downloadUrl = downloadUrl;
            this.downloads = downloads;
            this.provider = provider == null ? "" : provider;
        }

        String displayLabel() {
            String fmt = format.isEmpty() ? "SUB" : format.toUpperCase(Locale.ROOT);
            String lang = langLabel.isEmpty() ? "未知语言" : langLabel;
            String src = provider.isEmpty() ? "" : ("[" + provider + "] ");
            return src + lang + " · " + fmt + " · " + title;
        }
    }

    private KinoOnlineSubtitleClient() {}

    static List<Result> search(String query, String imdbId) {
        String cleanQuery = query == null ? "" : query.trim();
        String cleanImdb = imdbId == null ? "" : imdbId.replace("tt", "").trim();
        if (cleanQuery.isEmpty() && cleanImdb.isEmpty()) return Collections.emptyList();

        Future<List<Result>> openSubsFuture =
                SEARCH_POOL.submit(() -> searchOpenSubtitles(cleanQuery, cleanImdb));
        Future<List<Result>> assrtFuture =
                SEARCH_POOL.submit(() -> searchAssrt(cleanQuery));

        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SEARCH_DEADLINE_MS);
        Map<String, Result> dedup = new LinkedHashMap<>();
        collectResults(assrtFuture, deadlineNs, dedup);
        collectResults(openSubsFuture, deadlineNs, dedup);

        List<Result> out = new ArrayList<>(dedup.values());
        Collections.sort(
                out,
                (a, b) -> {
                    int aZh = "中文".equals(a.langLabel) ? 1 : 0;
                    int bZh = "中文".equals(b.langLabel) ? 1 : 0;
                    if (aZh != bZh) return Integer.compare(bZh, aZh);
                    return Integer.compare(b.downloads, a.downloads);
                });
        return out.size() <= 32 ? out : out.subList(0, 32);
    }

    private static void collectResults(
            Future<List<Result>> future, long deadlineNs, Map<String, Result> out) {
        if (future == null) return;
        try {
            long remNs = deadlineNs - System.nanoTime();
            List<Result> list =
                    remNs <= 0L
                            ? (future.isDone() ? future.get(1L, TimeUnit.MILLISECONDS) : null)
                            : future.get(remNs, TimeUnit.NANOSECONDS);
            if (list == null) {
                future.cancel(true);
                return;
            }
            for (Result r : list) {
                if (r != null && !r.downloadUrl.isEmpty() && !out.containsKey(r.downloadUrl)) {
                    out.put(r.downloadUrl, r);
                }
            }
        } catch (Throwable ignored) {
            future.cancel(true);
        }
    }

    private static List<Result> searchOpenSubtitles(String cleanQuery, String cleanImdb) {
        try {
            StringBuilder urlSb = new StringBuilder("https://rest.opensubtitles.org/search");
            if (!cleanImdb.isEmpty() && cleanImdb.matches("\\d+")) {
                urlSb.append("/imdbid-").append(cleanImdb);
            }
            if (!cleanQuery.isEmpty()) {
                String encoded = URLEncoder.encode(cleanQuery, "UTF-8").replace("+", "%20");
                urlSb.append("/query-").append(encoded);
            }
            urlSb.append("/sublanguageid-chi,zho,eng");
            HttpURLConnection conn = (HttpURLConnection) new URL(urlSb.toString()).openConnection();
            conn.setConnectTimeout(6500);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "TemporaryUserAgent");
            conn.setRequestProperty("Accept", "application/json");
            try {
                if (conn.getResponseCode() != 200) return Collections.emptyList();
                String body;
                try (InputStream is = conn.getInputStream()) {
                    body = readUtf8(is);
                }
                JSONArray arr = new JSONArray(body);
                List<Result> out = new ArrayList<>();
                for (int i = 0; i < arr.length() && out.size() < 20; i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String dl = o.optString("SubDownloadLink", "").trim();
                    String name = o.optString("SubFileName", "").trim();
                    if (dl.isEmpty() || name.isEmpty()) continue;
                    String langId = o.optString("ISO639", "").trim().toLowerCase(Locale.ROOT);
                    String langName = o.optString("LanguageName", "").trim();
                    if ("zh".equals(langId) || langName.toLowerCase(Locale.ROOT).contains("chinese")) {
                        langName = "中文";
                    } else if ("en".equals(langId)
                            || langName.toLowerCase(Locale.ROOT).contains("english")) {
                        langName = "英语";
                    }
                    String fmt = o.optString("SubFormat", "srt").trim().toLowerCase(Locale.ROOT);
                    int cnt = o.optInt("SubDownloadsCnt", 0);
                    out.add(new Result(name, langName, fmt, dl, cnt, "OpenSub"));
                }
                return out;
            } finally {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<Result> searchAssrt(String cleanQuery) {
        if (cleanQuery.isEmpty()) return Collections.emptyList();
        try {
            String url =
                    "https://api.assrt.net/v1/sub/search?q="
                            + URLEncoder.encode(cleanQuery, "UTF-8")
                            + "&cnt=12&pos=0&is_file=0";
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7500);
            conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36");
            conn.setRequestProperty("Accept", "application/json");
            try {
                if (conn.getResponseCode() != 200) return Collections.emptyList();
                String body;
                try (InputStream is = conn.getInputStream()) {
                    body = readUtf8(is);
                }
                JSONObject root = new JSONObject(body);
                JSONObject sub = root.optJSONObject("sub");
                if (sub == null) return Collections.emptyList();
                JSONArray subs = sub.optJSONArray("subs");
                if (subs == null) return Collections.emptyList();
                List<Result> out = new ArrayList<>();
                for (int i = 0; i < subs.length() && out.size() < 8; i++) {
                    JSONObject o = subs.optJSONObject(i);
                    if (o == null) continue;
                    int id = o.optInt("id", 0);
                    if (id <= 0) continue;
                    String title = o.optString("native_name", "").trim();
                    if (title.isEmpty()) title = o.optString("videoname", "").trim();
                    if (title.isEmpty()) continue;
                    String subtype = o.optString("subtype", "srt").trim().toLowerCase(Locale.ROOT);
                    String fmt = "srt";
                    if (subtype.contains("ass")) fmt = "ass";
                    else if (subtype.contains("ssa")) fmt = "ssa";
                    else if (subtype.contains("vtt")) fmt = "vtt";
                    String detailUrl = fetchAssrtDownloadUrl(id);
                    if (detailUrl.isEmpty()) continue;
                    int vote = o.optInt("vote_score", 0);
                    out.add(new Result(title, "中文", fmt, detailUrl, vote + 500, "伪射手"));
                }
                return out;
            } finally {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static String fetchAssrtDownloadUrl(int subId) {
        try {
            String url = "https://api.assrt.net/v1/sub/detail?id=" + subId;
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36");
            try {
                if (conn.getResponseCode() != 200) return "";
                String body;
                try (InputStream is = conn.getInputStream()) {
                    body = readUtf8(is);
                }
                JSONObject root = new JSONObject(body);
                JSONObject sub = root.optJSONObject("sub");
                if (sub == null) return "";
                JSONArray subs = sub.optJSONArray("subs");
                if (subs == null || subs.length() == 0) return "";
                JSONObject first = subs.optJSONObject(0);
                if (first == null) return "";
                String dl = first.optString("url", "").trim();
                if (!dl.isEmpty()) return dl;
                JSONArray files = first.optJSONArray("filelist");
                if (files != null && files.length() > 0) {
                    JSONObject f0 = files.optJSONObject(0);
                    if (f0 != null) return f0.optString("url", "").trim();
                }
                return "";
            } finally {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    static Uri downloadToCache(Context context, Result item) throws Exception {
        if (context == null || item == null || item.downloadUrl.isEmpty()) {
            throw new IllegalArgumentException("Invalid subtitle item");
        }
        File dir = new File(context.getCacheDir(), "online_subs");
        if (!dir.exists()) dir.mkdirs();
        pruneSubtitleCacheDir(dir);
        HttpURLConnection conn = (HttpURLConnection) new URL(item.downloadUrl).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "TemporaryUserAgent");
        byte[] rawBytes;
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("Subtitle HTTP " + code);
            }
            try (InputStream raw = conn.getInputStream()) {
                rawBytes = readBytesBounded(raw, 8 * 1024 * 1024);
            }
        } finally {
            conn.disconnect();
        }
        if (rawBytes.length == 0) {
            throw new IllegalStateException("Empty subtitle payload");
        }

        // Detect ZIP archive (PK\x03\x04) and extract the best Chinese/bilingual subtitle entry.
        if (rawBytes.length >= 4
                && rawBytes[0] == 0x50
                && rawBytes[1] == 0x4B
                && rawBytes[2] == 0x03
                && rawBytes[3] == 0x04) {
            ExtractedSub best = extractBestFromZip(rawBytes);
            if (best != null && best.bytes.length > 0) {
                File outFile =
                        new File(
                                dir,
                                "sub_"
                                        + (item.downloadUrl.hashCode() & 0x7fffffff)
                                        + "."
                                        + best.ext);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(normalizeSubtitleToUtf8(best.bytes));
                }
                return Uri.fromFile(outFile);
            }
        }

        boolean isGzip =
                item.downloadUrl.toLowerCase(Locale.ROOT).endsWith(".gz")
                        || (rawBytes.length >= 2
                                && (rawBytes[0] & 0xFF) == 0x1F
                                && (rawBytes[1] & 0xFF) == 0x8B);
        byte[] finalBytes = rawBytes;
        if (isGzip) {
            try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(rawBytes))) {
                finalBytes = readBytesBounded(gis, 8 * 1024 * 1024);
            }
        }
        String ext = item.format.isEmpty() ? "srt" : item.format;
        File outFile = new File(dir, "sub_" + (item.downloadUrl.hashCode() & 0x7fffffff) + "." + ext);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(normalizeSubtitleToUtf8(finalBytes));
        }
        return Uri.fromFile(outFile);
    }

    private static void pruneSubtitleCacheDir(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= MAX_CACHED_SUB_FILES) return;
            java.util.Arrays.sort(
                    files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            int removeCount = files.length - 16;
            for (int i = 0; i < removeCount; i++) {
                if (files[i] != null && files[i].isFile()) {
                    files[i].delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class ExtractedSub {
        final String ext;
        final byte[] bytes;

        ExtractedSub(String ext, byte[] bytes) {
            this.ext = ext;
            this.bytes = bytes;
        }
    }

    private static ExtractedSub extractBestFromZip(byte[] zipBytes) {
        ExtractedSub best = null;
        int bestScore = Integer.MIN_VALUE;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName() == null ? "" : entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                String ext = null;
                int score = 0;
                if (lower.endsWith(".ass")) {
                    ext = "ass";
                    score += 30;
                } else if (lower.endsWith(".ssa")) {
                    ext = "ssa";
                    score += 25;
                } else if (lower.endsWith(".srt")) {
                    ext = "srt";
                    score += 20;
                } else if (lower.endsWith(".vtt")) {
                    ext = "vtt";
                    score += 15;
                }
                if (ext == null) continue;
                if (lower.contains("chs")
                        || lower.contains("简体")
                        || lower.contains("sc")
                        || lower.contains("zh")) {
                    score += 40;
                } else if (lower.contains("cht") || lower.contains("繁体") || lower.contains("tc")) {
                    score += 20;
                }
                if (lower.contains("双语") || lower.contains("chs&eng") || lower.contains("eng&chs")) {
                    score += 15;
                }
                byte[] data = readBytesBounded(zis, 4 * 1024 * 1024);
                if (data.length > 0 && score > bestScore) {
                    bestScore = score;
                    best = new ExtractedSub(ext, data);
                }
            }
        } catch (Throwable ignored) {
        }
        return best;
    }

    static String mimeForFormat(String fmt) {
        String f = fmt == null ? "" : fmt.trim().toLowerCase(Locale.ROOT);
        if ("ass".equals(f) || "ssa".equals(f)) return "text/x-ssa";
        if ("vtt".equals(f)) return "text/vtt";
        return "application/x-subrip";
    }

    private static byte[] readBytesBounded(InputStream is, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = is.read(buf)) > 0) {
            int take = Math.min(n, maxBytes - total);
            if (take > 0) {
                bos.write(buf, 0, take);
                total += take;
            }
            if (total >= maxBytes) break;
        }
        return bos.toByteArray();
    }

    /**
     * Auto-detects subtitle text encoding (UTF-8 BOM, UTF-16LE/BE BOM, strict UTF-8, GB18030/GBK)
     * and returns decoded text without garbled Chinese characters.
     */
    static String decodeSubtitleText(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        // UTF-8 BOM
        if (raw.length >= 3
                && (raw[0] & 0xFF) == 0xEF
                && (raw[1] & 0xFF) == 0xBB
                && (raw[2] & 0xFF) == 0xBF) {
            return new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8);
        }
        // UTF-16LE BOM
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFF && (raw[1] & 0xFF) == 0xFE) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        // UTF-16BE BOM
        if (raw.length >= 2 && (raw[0] & 0xFF) == 0xFE && (raw[1] & 0xFF) == 0xFF) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
        }
        // Strict UTF-8 validation
        try {
            CharsetDecoder decoder =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(raw)).toString();
        } catch (CharacterCodingException ignored) {
            // Fall through to GB18030 (superset of GBK/GB2312)
        }
        try {
            return new String(raw, Charset.forName("GB18030"));
        } catch (Exception ignored) {
            return new String(raw, StandardCharsets.UTF_8);
        }
    }

    static byte[] normalizeSubtitleToUtf8(byte[] raw) {
        if (raw == null || raw.length == 0) return new byte[0];
        return decodeSubtitleText(raw).getBytes(StandardCharsets.UTF_8);
    }

    private static String readUtf8(InputStream is) throws Exception {
        return decodeSubtitleText(readBytesBounded(is, 2 * 1024 * 1024));
    }
}
