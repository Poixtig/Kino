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
 * Multi-provider online subtitle search & download helper for the in-player subtitle dialog.
 * Concurrently queries Xunlei Subtitle Oracle (fast direct Chinese/English keyword search with
 * duration metadata) and OpenSubtitles v3 Stremio API (IMDb-based movie & episode lookup), ranks
 * results by duration match + Chinese/bilingual priority, and unpacks .gz/.zip archives to UTF-8.
 */
final class KinoOnlineSubtitleClient {
    private static final long SEARCH_DEADLINE_MS = 9000L;
    private static final int MAX_CACHED_SUB_FILES = 24;
    private static final String BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36";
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
        final String langBucket; // "chs", "cht", "bilingual", "eng", "other"
        final String format;
        final String downloadUrl;
        final int downloads;
        final String provider;
        final long durationMs;

        Result(
                String title,
                String langLabel,
                String format,
                String downloadUrl,
                int downloads,
                String provider) {
            this(
                    title,
                    langLabel,
                    classifyLangBucket(title, langLabel),
                    format,
                    downloadUrl,
                    downloads,
                    provider,
                    0L);
        }

        Result(
                String title,
                String langLabel,
                String langBucket,
                String format,
                String downloadUrl,
                int downloads,
                String provider,
                long durationMs) {
            this.title = title == null ? "" : title.trim();
            this.langLabel = langLabel == null ? "" : langLabel.trim();
            this.langBucket = langBucket == null ? "other" : langBucket;
            this.format = format == null ? "srt" : format.trim().toLowerCase(Locale.ROOT);
            this.downloadUrl = downloadUrl == null ? "" : downloadUrl.trim();
            this.downloads = downloads;
            this.provider = provider == null ? "" : provider.trim();
            this.durationMs = Math.max(0L, durationMs);
        }

        String durationMatchBadge(long videoDurationMs) {
            if (videoDurationMs <= 60_000L || durationMs <= 60_000L) return "";
            long diffSec = Math.abs(durationMs - videoDurationMs) / 1000L;
            if (diffSec <= 15L) return "时长吻合";
            if (diffSec <= 60L) return "时差 " + diffSec + "s";
            long diffMin = diffSec / 60L;
            if (diffMin <= 10L) return "时差 " + diffMin + "m";
            return "时长不符";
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
        return search(query, imdbId, 0, 0, 0L);
    }

    static List<Result> search(
            String query, String imdbId, int season, int episode, long videoDurationMs) {
        String cleanQuery = query == null ? "" : query.trim();
        String cleanImdb = normalizeImdbId(imdbId);
        if (cleanQuery.isEmpty() && cleanImdb.isEmpty()) return Collections.emptyList();

        Future<List<Result>> xunleiFuture =
                !cleanQuery.isEmpty()
                        ? SEARCH_POOL.submit(() -> searchXunlei(cleanQuery))
                        : null;
        Future<List<Result>> openSubsV3Future =
                !cleanImdb.isEmpty()
                        ? SEARCH_POOL.submit(
                                () -> searchOpenSubtitlesV3(cleanImdb, season, episode))
                        : null;

        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SEARCH_DEADLINE_MS);
        Map<String, Result> dedup = new LinkedHashMap<>();
        collectResults(xunleiFuture, deadlineNs, dedup);
        collectResults(openSubsV3Future, deadlineNs, dedup);

        List<Result> out = new ArrayList<>(dedup.values());
        Collections.sort(
                out,
                (a, b) -> {
                    int sa = rankScore(a, videoDurationMs);
                    int sb = rankScore(b, videoDurationMs);
                    if (sa != sb) return Integer.compare(sb, sa);
                    return Integer.compare(b.downloads, a.downloads);
                });
        return out.size() <= 48 ? out : out.subList(0, 48);
    }

    private static int rankScore(Result r, long videoDurationMs) {
        int score = 0;
        if (videoDurationMs > 60_000L && r.durationMs > 60_000L) {
            long diffSec = Math.abs(r.durationMs - videoDurationMs) / 1000L;
            if (diffSec <= 15L) score += 120;
            else if (diffSec <= 60L) score += 65;
            else if (diffSec <= 300L) score += 15;
            else if (diffSec > 600L) score -= 90;
        }
        if ("bilingual".equals(r.langBucket)) score += 45;
        else if ("chs".equals(r.langBucket)) score += 40;
        else if ("cht".equals(r.langBucket)) score += 30;
        else if ("eng".equals(r.langBucket)) score += 10;

        if ("ass".equals(r.format) || "ssa".equals(r.format)) score += 12;
        else if ("srt".equals(r.format)) score += 10;
        else if ("vtt".equals(r.format)) score += 6;
        return score;
    }

    static String normalizeImdbId(String imdbId) {
        if (imdbId == null) return "";
        String t = imdbId.trim().toLowerCase(Locale.ROOT);
        if (t.isEmpty()) return "";
        if (t.startsWith("tt") && t.substring(2).matches("\\d+")) return t;
        if (t.matches("\\d+")) return "tt" + t;
        return "";
    }

    static String classifyLangBucket(String title, String rawLang) {
        String s = ((title == null ? "" : title) + " " + (rawLang == null ? "" : rawLang))
                .toLowerCase(Locale.ROOT);
        boolean hasChs =
                s.contains("简体")
                        || s.contains("简中")
                        || s.contains("chs")
                        || s.contains(".sc.")
                        || s.contains("_sc.")
                        || s.contains("zhs")
                        || s.contains("zh-cn")
                        || s.contains("gb");
        boolean hasCht =
                s.contains("繁体")
                        || s.contains("繁中")
                        || s.contains("cht")
                        || s.contains(".tc.")
                        || s.contains("_tc.")
                        || s.contains("zht")
                        || s.contains("zh-tw")
                        || s.contains("zh-hk")
                        || s.contains("big5");
        boolean hasEng =
                s.contains("英文")
                        || s.contains("英语")
                        || s.contains("eng")
                        || s.contains("english");
        boolean hasBilingual =
                s.contains("双语")
                        || s.contains("中英")
                        || s.contains("英中")
                        || s.contains("chs&eng")
                        || s.contains("eng&chs")
                        || s.contains("cht&eng")
                        || s.contains("chs.eng")
                        || s.contains("cht.eng")
                        || ((hasChs || hasCht) && hasEng);
        if (hasBilingual) return "bilingual";
        if (hasChs) return "chs";
        if (hasCht) return "cht";
        if (s.contains("中文")
                || s.contains("国语")
                || s.contains("chn")
                || s.contains("chi")
                || s.contains("zho")
                || s.contains("chinese")) {
            return "chs";
        }
        if (hasEng) return "eng";
        return "other";
    }

    private static String bucketToLabel(String bucket, String fallback) {
        if ("bilingual".equals(bucket)) return "双语";
        if ("chs".equals(bucket)) return "简体";
        if ("cht".equals(bucket)) return "繁体";
        if ("eng".equals(bucket)) return "英文";
        return fallback != null && !fallback.isEmpty() ? fallback : "其他";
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

    private static List<Result> searchXunlei(String cleanQuery) {
        try {
            String url =
                    "https://api-shoulei-ssl.xunlei.com/oracle/subtitle?name="
                            + URLEncoder.encode(cleanQuery, "UTF-8");
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7500);
            conn.setRequestProperty("User-Agent", BROWSER_UA);
            conn.setRequestProperty("Accept", "application/json");
            try {
                if (conn.getResponseCode() != 200) return Collections.emptyList();
                String body;
                try (InputStream is = conn.getInputStream()) {
                    body = readUtf8(is);
                }
                JSONObject root = new JSONObject(body);
                JSONArray data = root.optJSONArray("data");
                if (data == null || data.length() == 0) return Collections.emptyList();
                List<Result> out = new ArrayList<>();
                for (int i = 0; i < data.length() && out.size() < 40; i++) {
                    JSONObject o = data.optJSONObject(i);
                    if (o == null) continue;
                    String dl = o.optString("url", "").trim();
                    String name = o.optString("name", "").trim();
                    if (dl.isEmpty() || name.isEmpty()) continue;
                    String ext = o.optString("ext", "").trim().toLowerCase(Locale.ROOT);
                    if (ext.isEmpty()) ext = inferFormatFromName(name);
                    if (!isSupportedSubtitleExt(ext)) continue;
                    StringBuilder langSb = new StringBuilder();
                    JSONArray langs = o.optJSONArray("languages");
                    if (langs != null) {
                        for (int j = 0; j < langs.length(); j++) {
                            String lv = langs.optString(j, "").trim();
                            if (!lv.isEmpty()) {
                                if (langSb.length() > 0) langSb.append("/");
                                langSb.append(lv);
                            }
                        }
                    }
                    String rawLang = langSb.toString();
                    String bucket = classifyLangBucket(name, rawLang);
                    String langLabel = bucketToLabel(bucket, rawLang);
                    long durMs = o.optLong("duration", 0L);
                    int score = o.optInt("score", 0);
                    out.add(new Result(name, langLabel, bucket, ext, dl, score, "迅雷", durMs));
                }
                return out;
            } finally {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<Result> searchOpenSubtitlesV3(
            String cleanImdb, int season, int episode) {
        try {
            String path;
            if (season > 0 && episode > 0) {
                path = "series/" + cleanImdb + ":" + season + ":" + episode + ".json";
            } else {
                path = "movie/" + cleanImdb + ".json";
            }
            String url = "https://opensubtitles-v3.strem.io/subtitles/" + path;
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(7500);
            conn.setRequestProperty("User-Agent", BROWSER_UA);
            conn.setRequestProperty("Accept", "application/json");
            try {
                if (conn.getResponseCode() != 200) return Collections.emptyList();
                String body;
                try (InputStream is = conn.getInputStream()) {
                    body = readUtf8(is);
                }
                JSONObject root = new JSONObject(body);
                JSONArray subs = root.optJSONArray("subtitles");
                if (subs == null || subs.length() == 0) return Collections.emptyList();
                List<Result> out = new ArrayList<>();
                int zhCount = 0;
                int engCount = 0;
                for (int i = 0; i < subs.length() && out.size() < 20; i++) {
                    JSONObject o = subs.optJSONObject(i);
                    if (o == null) continue;
                    String dl = o.optString("url", "").trim();
                    String lang = o.optString("lang", "").trim().toLowerCase(Locale.ROOT);
                    if (dl.isEmpty()) continue;
                    String bucket;
                    if (lang.equals("zht") || lang.equals("zh-tw") || lang.equals("zh-hk")) {
                        bucket = "cht";
                        if (++zhCount > 12) continue;
                    } else if (lang.startsWith("zh") || lang.equals("chi") || lang.equals("zho")) {
                        bucket = "chs";
                        if (++zhCount > 12) continue;
                    } else if (lang.equals("eng") || lang.startsWith("en")) {
                        bucket = "eng";
                        if (++engCount > 6) continue;
                    } else {
                        continue;
                    }
                    String id = o.optString("id", String.valueOf(i + 1)).trim();
                    String label = bucketToLabel(bucket, lang);
                    String title =
                            cleanImdb
                                    + (season > 0 && episode > 0
                                            ? String.format(Locale.US, " S%02dE%02d", season, episode)
                                            : "")
                                    + " #"
                                    + id;
                    out.add(new Result(title, label, bucket, "srt", dl, 100 - i, "OpenSub", 0L));
                }
                return out;
            } finally {
                conn.disconnect();
            }
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static String inferFormatFromName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".ass")) return "ass";
        if (lower.endsWith(".ssa")) return "ssa";
        if (lower.endsWith(".vtt")) return "vtt";
        return "srt";
    }

    private static boolean isSupportedSubtitleExt(String ext) {
        return "srt".equals(ext)
                || "ass".equals(ext)
                || "ssa".equals(ext)
                || "vtt".equals(ext)
                || "zip".equals(ext)
                || "gz".equals(ext);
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
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", BROWSER_UA);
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
        String ext = item.format.isEmpty() || "zip".equals(item.format) || "gz".equals(item.format)
                ? "srt"
                : item.format;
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
