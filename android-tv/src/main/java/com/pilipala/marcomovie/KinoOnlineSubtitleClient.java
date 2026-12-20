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
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Multi-provider online subtitle search, automatic IMDb ID resolution, persistent local storage,
 * ZIP extraction, and UTF-8 normalization for Kino TV.
 *
 * <p>Live-verified concurrent providers:
 * <ul>
 *   <li>Xunlei Subtitle Oracle ({@code api-shoulei-ssl.xunlei.com/oracle/subtitle})</li>
 *   <li>OpenSubtitles v3 Stremio ({@code opensubtitles-v3.strem.io}, unlocked for all titles via
 *       automatic IMDb Suggest ID mapping)</li>
 *   <li>SubtitleCat ({@code www.subtitlecat.com}, direct zh-CN / zh-TW / en {@code .srt})</li>
 *   <li>YIFY Subtitles ({@code yifysubtitles.ch}, movie Chinese/English {@code .zip} auto-unzip)</li>
 * </ul>
 */
final class KinoOnlineSubtitleClient {
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";
    private static final int CONNECT_TIMEOUT_MS = 5500;
    private static final int READ_TIMEOUT_MS = 7000;
    private static final int MAX_SUBTITLE_BYTES = 12 * 1024 * 1024;
    private static final int MAX_SAVED_SUB_FILES = 50;

    static final String LANG_ALL = "all";
    static final String LANG_CHS = "chs";
    static final String LANG_CHT = "cht";
    static final String LANG_BILINGUAL = "bilingual";
    static final String LANG_ENG = "eng";
    static final String LANG_OTHER = "other";

    static final String PROVIDER_ALL = "all";
    static final String PROVIDER_XUNLEI = "迅雷";
    static final String PROVIDER_OPENSUB = "OpenSub";
    static final String PROVIDER_SUBCAT = "SubtitleCat";
    static final String PROVIDER_YIFY = "YIFY";

    private static final Pattern IMDB_ID_PATTERN = Pattern.compile("tt\\d{5,12}");
    private static final Pattern SUBCAT_PAGE_LINK =
            Pattern.compile("href=\"(subs/[^\"]+\\.html)\"[^>]*>([^<]+)<", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUBCAT_SRT_LINK =
            Pattern.compile("href=\"(/subs/[^\"]+\\.srt)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern YIFY_ROW =
            Pattern.compile(
                    "<span class=\"sub-lang\">([^<]+)</span>.*?href=\"(/subtitles/[^\"]+)\"[^>]*>(.*?)</a>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern SEASON_EP_SUFFIX =
            Pattern.compile("(?i)\\s+S\\d{1,2}E\\d{1,3}.*$");
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    private static final Pattern ASS_CUE_PATTERN =
            Pattern.compile(
                    "(Dialogue:\\s*\\d+\\s*,\\s*)(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{2})(\\s*,\\s*)(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{2})");
    private static final Pattern SRT_VTT_CUE_PATTERN =
            Pattern.compile(
                    "(\\d{2}):(\\d{2}):(\\d{2})([,.])(\\d{3})(\\s*-->\\s*)(\\d{2}):(\\d{2}):(\\d{2})([,.])(\\d{3})");

    static final class ImdbHint {
        final String imdbId;
        final String enTitle;

        ImdbHint(String imdbId, String enTitle) {
            this.imdbId = imdbId == null ? "" : imdbId.trim();
            this.enTitle = enTitle == null ? "" : enTitle.trim();
        }
    }

    static final class Result {
        final String title;
        final String langLabel;
        final String langBucket;
        final String format;
        final String url;
        final String provider;
        final long durationMs;
        final int rankScore;

        Result(
                String title,
                String langLabel,
                String langBucket,
                String format,
                String url,
                String provider,
                long durationMs,
                int rankScore) {
            this.title = title == null ? "" : title.trim();
            this.langLabel = langLabel == null ? "" : langLabel.trim();
            this.langBucket = langBucket == null ? LANG_OTHER : langBucket;
            this.format = format == null || format.trim().isEmpty() ? "srt" : format.trim().toLowerCase(Locale.ROOT);
            this.url = url == null ? "" : url.trim();
            this.provider = provider == null ? "" : provider.trim();
            this.durationMs = Math.max(0L, durationMs);
            this.rankScore = rankScore;
        }

        String durationMatchBadge(long videoDurationMs) {
            if (videoDurationMs <= 0L || durationMs <= 0L) return "";
            long diffSec = Math.abs(durationMs - videoDurationMs) / 1000L;
            if (diffSec <= 15L) return "时长吻合";
            if (diffSec <= 90L) return "时长接近";
            return "";
        }
    }

    private KinoOnlineSubtitleClient() {}

    /**
     * Builds quick 1-click search keyword chips so TV users rarely need to type on D-pad.
     */
    static List<String> buildQuickQueries(
            String rawTitle, String matchedTitle, String enTitle, int season, int episode) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        String m = matchedTitle == null ? "" : matchedTitle.trim();
        String r = rawTitle == null ? "" : rawTitle.trim();
        String e = enTitle == null ? "" : enTitle.trim();
        if (!m.isEmpty()) set.add(m);
        if (!r.isEmpty() && !r.equalsIgnoreCase(m)) set.add(r);
        if (!e.isEmpty() && !e.equalsIgnoreCase(m) && !e.equalsIgnoreCase(r)) set.add(e);
        if (season > 0 && episode > 0 && !m.isEmpty()) {
            set.add(String.format(Locale.US, "%s S%02dE%02d", m, season, episode));
        }
        return new ArrayList<>(set);
    }

    /**
     * Fast (~150ms) IMDb Suggestion API lookup that works with both Chinese and English titles
     * (e.g. "三傻大闹宝莱坞" -> tt1187043 / "3 Idiots"), unlocking OpenSubtitles v3 and YIFY for all
     * netdisk titles that lack local IMDb metadata.
     */
    static ImdbHint resolveImdbHint(String query) {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return new ImdbHint("", "");
        try {
            // Strip season/episode suffix for title lookup
            String baseTitle = SEASON_EP_SUFFIX.matcher(q).replaceAll("").trim();
            if (baseTitle.isEmpty()) baseTitle = q;
            String api =
                    "https://v3.sg.media-imdb.com/suggestion/x/"
                            + URLEncoder.encode(baseTitle, "UTF-8")
                            + ".json";
            String body = httpGetString(api, 3500, 4000);
            if (body == null || body.isEmpty()) return new ImdbHint("", "");
            JSONObject root = new JSONObject(body);
            JSONArray d = root.optJSONArray("d");
            if (d == null || d.length() == 0) return new ImdbHint("", "");
            for (int i = 0; i < Math.min(d.length(), 5); i++) {
                JSONObject item = d.optJSONObject(i);
                if (item == null) continue;
                String id = item.optString("id", "").trim();
                if (IMDB_ID_PATTERN.matcher(id).matches()) {
                    String enTitle = item.optString("l", "").trim();
                    return new ImdbHint(id, enTitle);
                }
            }
        } catch (Throwable ignored) {
        }
        return new ImdbHint("", "");
    }

    /**
     * Concurrent 4-provider search with automatic IMDb ID resolution, deduplication, and
     * Chinese-first + duration-aware ranking.
     */
    static List<Result> search(
            String query, String imdbId, int season, int episode, long videoDurationMs) {
        final String cleanQuery = query == null ? "" : query.trim();
        String resolvedImdb = imdbId == null ? "" : imdbId.trim();
        String resolvedEnTitle = "";

        if ((resolvedImdb.isEmpty() || !IMDB_ID_PATTERN.matcher(resolvedImdb).matches())
                && !cleanQuery.isEmpty()) {
            ImdbHint hint = resolveImdbHint(cleanQuery);
            if (!hint.imdbId.isEmpty()) resolvedImdb = hint.imdbId;
            if (!hint.enTitle.isEmpty()) resolvedEnTitle = hint.enTitle;
        }
        final String finalImdb = resolvedImdb;
        final String finalEnTitle = resolvedEnTitle;

        final List<Result> merged = Collections.synchronizedList(new ArrayList<Result>());
        final CountDownLatch latch = new CountDownLatch(4);

        // Provider 1: Xunlei Oracle (primary Chinese/bilingual source)
        Thread t1 =
                new Thread(
                        () -> {
                            try {
                                if (!cleanQuery.isEmpty()) {
                                    List<Result> xl = searchXunlei(cleanQuery, videoDurationMs);
                                    merged.addAll(xl);
                                    if (xl.size() < 4
                                            && !finalEnTitle.isEmpty()
                                            && !finalEnTitle.equalsIgnoreCase(cleanQuery)) {
                                        merged.addAll(searchXunlei(finalEnTitle, videoDurationMs));
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                latch.countDown();
                            }
                        },
                        "sub-xunlei");

        // Provider 2: OpenSubtitles v3 Stremio (unlocked for all titles via IMDb auto-mapping)
        Thread t2 =
                new Thread(
                        () -> {
                            try {
                                if (!finalImdb.isEmpty()) {
                                    merged.addAll(
                                            searchOpenSubV3(
                                                    finalImdb, season, episode, videoDurationMs));
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                latch.countDown();
                            }
                        },
                        "sub-opensub");

        // Provider 3: SubtitleCat (direct zh-CN / zh-TW / en .srt)
        Thread t3 =
                new Thread(
                        () -> {
                            try {
                                String q = !finalEnTitle.isEmpty() ? finalEnTitle : cleanQuery;
                                if (!q.isEmpty()) {
                                    merged.addAll(searchSubtitleCat(q, videoDurationMs));
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                latch.countDown();
                            }
                        },
                        "sub-subcat");

        // Provider 4: YIFY Subtitles (movies only, Chinese + English .zip)
        Thread t4 =
                new Thread(
                        () -> {
                            try {
                                if (!finalImdb.isEmpty() && season <= 0 && episode <= 0) {
                                    merged.addAll(searchYify(finalImdb, videoDurationMs));
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                latch.countDown();
                            }
                        },
                        "sub-yify");

        t1.start();
        t2.start();
        t3.start();
        t4.start();
        try {
            latch.await(7500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }

        // Deduplicate by URL and sort by descending rankScore
        List<Result> dedup = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>();
        synchronized (merged) {
            for (Result r : merged) {
                if (r == null || r.url.isEmpty()) continue;
                if (seenUrls.add(r.url)) {
                    dedup.add(r);
                }
            }
        }
        Collections.sort(
                dedup,
                new Comparator<Result>() {
                    @Override
                    public int compare(Result a, Result b) {
                        return Integer.compare(b.rankScore, a.rankScore);
                    }
                });
        if (dedup.size() > 80) {
            return new ArrayList<>(dedup.subList(0, 80));
        }
        return dedup;
    }

    private static List<Result> searchXunlei(String query, long videoDurationMs) throws Exception {
        List<Result> out = new ArrayList<>();
        String api =
                "https://api-shoulei-ssl.xunlei.com/oracle/subtitle?name="
                        + URLEncoder.encode(query, "UTF-8");
        String body = httpGetString(api, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        if (body == null || body.isEmpty()) return out;
        JSONObject root = new JSONObject(body);
        JSONArray data = root.optJSONArray("data");
        if (data == null) return out;
        for (int i = 0; i < data.length() && out.size() < 40; i++) {
            JSONObject item = data.optJSONObject(i);
            if (item == null) continue;
            String url = item.optString("url", "").trim();
            if (url.isEmpty() || !url.startsWith("http")) continue;
            String name = item.optString("name", "").trim();
            String ext = item.optString("ext", "").trim().toLowerCase(Locale.ROOT);
            if (ext.isEmpty()) ext = inferFormatFromUrl(url);
            if (!isSupportedTextFormat(ext)) continue;
            long durMs = item.optLong("duration", 0L);
            JSONArray langs = item.optJSONArray("languages");
            StringBuilder langRaw = new StringBuilder();
            if (langs != null) {
                for (int j = 0; j < langs.length(); j++) {
                    String l = langs.optString(j, "").trim();
                    if (!l.isEmpty()) {
                        if (langRaw.length() > 0) langRaw.append("/");
                        langRaw.append(l);
                    }
                }
            }
            String bucket = classifyLangBucket(name, langRaw.toString());
            String langLabel = displayLangLabel(bucket, langRaw.toString());
            int score = computeRankScore(bucket, ext, durMs, videoDurationMs, 25);
            String title = name.isEmpty() ? (query + "." + ext) : name;
            out.add(new Result(title, langLabel, bucket, ext, url, PROVIDER_XUNLEI, durMs, score));
        }
        return out;
    }

    private static List<Result> searchOpenSubV3(
            String imdbId, int season, int episode, long videoDurationMs) throws Exception {
        List<Result> out = new ArrayList<>();
        String id = imdbId.trim();
        if (!id.startsWith("tt")) return out;
        String endpoint;
        if (season > 0 && episode > 0) {
            endpoint =
                    "https://opensubtitles-v3.strem.io/subtitles/series/"
                            + id
                            + ":"
                            + season
                            + ":"
                            + episode
                            + ".json";
        } else {
            endpoint = "https://opensubtitles-v3.strem.io/subtitles/movie/" + id + ".json";
        }
        String body = httpGetString(endpoint, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        if (body == null || body.isEmpty()) return out;
        JSONObject root = new JSONObject(body);
        JSONArray subs = root.optJSONArray("subtitles");
        if (subs == null) return out;
        for (int i = 0; i < subs.length() && out.size() < 35; i++) {
            JSONObject item = subs.optJSONObject(i);
            if (item == null) continue;
            String url = item.optString("url", "").trim();
            if (url.isEmpty() || !url.startsWith("http")) continue;
            String lang = item.optString("lang", "").trim().toLowerCase(Locale.ROOT);
            String fileName = item.optString("subtitleFileName", "").trim();
            if (fileName.isEmpty()) fileName = item.optString("id", "subtitle");
            String ext = inferFormatFromUrl(fileName);
            if (ext.isEmpty()) ext = "srt";
            String bucket = classifyLangBucket(fileName, lang);
            // Keep Chinese, bilingual, and English tracks first; cap other languages to avoid noise
            if (LANG_OTHER.equals(bucket) && out.size() >= 18) continue;
            String langLabel = displayLangLabel(bucket, lang);
            int score = computeRankScore(bucket, ext, 0L, videoDurationMs, 18);
            out.add(new Result(fileName, langLabel, bucket, ext, url, PROVIDER_OPENSUB, 0L, score));
        }
        return out;
    }

    private static List<Result> searchSubtitleCat(String query, long videoDurationMs)
            throws Exception {
        List<Result> out = new ArrayList<>();
        String searchUrl =
                "https://www.subtitlecat.com/index.php?search="
                        + URLEncoder.encode(query, "UTF-8");
        String html = httpGetString(searchUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        if (html == null || html.isEmpty()) return out;

        Matcher m = SUBCAT_PAGE_LINK.matcher(html);
        List<String[]> pages = new ArrayList<>();
        while (m.find() && pages.size() < 2) {
            String rel = m.group(1);
            String title = stripHtml(m.group(2));
            if (rel != null && !rel.isEmpty()) {
                pages.add(new String[] {rel, title});
            }
        }
        for (String[] p : pages) {
            String pageHtml =
                    httpGetString(
                            "https://www.subtitlecat.com/" + p[0],
                            CONNECT_TIMEOUT_MS,
                            READ_TIMEOUT_MS);
            if (pageHtml == null || pageHtml.isEmpty()) continue;
            Matcher sm = SUBCAT_SRT_LINK.matcher(pageHtml);
            int addedForPage = 0;
            while (sm.find() && addedForPage < 8) {
                String srtRel = sm.group(1);
                if (srtRel == null || srtRel.isEmpty()) continue;
                String low = srtRel.toLowerCase(Locale.ROOT);
                String bucket;
                String langHint;
                if (low.contains("-zh-cn") || low.contains("-zh-hans") || low.contains("-zh.")) {
                    bucket = LANG_CHS;
                    langHint = "zh-CN";
                } else if (low.contains("-zh-tw") || low.contains("-zh-hant")) {
                    bucket = LANG_CHT;
                    langHint = "zh-TW";
                } else if (low.contains("-en.") || low.contains("-orig")) {
                    bucket = LANG_ENG;
                    langHint = "en";
                } else {
                    continue;
                }
                String fullUrl = "https://www.subtitlecat.com" + srtRel;
                String displayTitle = p[1].isEmpty() ? query : p[1];
                int score = computeRankScore(bucket, "srt", 0L, videoDurationMs, 14);
                out.add(
                        new Result(
                                displayTitle,
                                displayLangLabel(bucket, langHint),
                                bucket,
                                "srt",
                                fullUrl,
                                PROVIDER_SUBCAT,
                                0L,
                                score));
                addedForPage++;
            }
        }
        return out;
    }

    private static List<Result> searchYify(String imdbId, long videoDurationMs) throws Exception {
        List<Result> out = new ArrayList<>();
        if (!imdbId.startsWith("tt")) return out;
        String html =
                httpGetString(
                        "https://yifysubtitles.ch/movie-imdb/" + imdbId,
                        CONNECT_TIMEOUT_MS,
                        READ_TIMEOUT_MS);
        if (html == null || html.isEmpty()) return out;
        Matcher m = YIFY_ROW.matcher(html);
        while (m.find() && out.size() < 20) {
            String lang = stripHtml(m.group(1));
            String href = m.group(2);
            String rawName = stripHtml(m.group(3));
            String lowLang = lang.toLowerCase(Locale.ROOT);
            if (!lowLang.contains("chinese") && !lowLang.contains("english")) continue;
            if (href == null || !href.startsWith("/subtitles/")) continue;
            String slug = href.substring("/subtitles/".length());
            String zipUrl = "https://yifysubtitles.ch/subtitle/" + slug + ".zip";
            String bucket = classifyLangBucket(rawName, lang);
            int score = computeRankScore(bucket, "srt", 0L, videoDurationMs, 12);
            String title = rawName.isEmpty() ? slug : rawName;
            out.add(
                    new Result(
                            title,
                            displayLangLabel(bucket, lang),
                            bucket,
                            "srt",
                            zipUrl,
                            PROVIDER_YIFY,
                            0L,
                            score));
        }
        return out;
    }

    static String classifyLangBucket(String title, String langHint) {
        String combined =
                ((title == null ? "" : title) + " " + (langHint == null ? "" : langHint))
                        .toLowerCase(Locale.ROOT);
        boolean hasChs =
                combined.contains("简体")
                        || combined.contains("简中")
                        || combined.contains("chs")
                        || combined.contains("zh-cn")
                        || combined.contains("zh-hans")
                        || combined.contains("sc")
                        || combined.contains("gb");
        boolean hasCht =
                combined.contains("繁体")
                        || combined.contains("繁體")
                        || combined.contains("繁中")
                        || combined.contains("cht")
                        || combined.contains("zh-tw")
                        || combined.contains("zh-hant")
                        || combined.contains("big5");
        boolean hasZhGeneric =
                combined.contains("中文")
                        || combined.contains("chinese")
                        || combined.contains("zho")
                        || combined.contains("chi")
                        || combined.contains("zh");
        boolean hasEng =
                combined.contains("英文")
                        || combined.contains("英语")
                        || combined.contains("english")
                        || combined.contains("eng")
                        || combined.contains("en");
        boolean explicitBilingual =
                combined.contains("双语")
                        || combined.contains("雙語")
                        || combined.contains("中英")
                        || combined.contains("简英")
                        || combined.contains("繁英")
                        || combined.contains("chs&eng")
                        || combined.contains("chs.eng")
                        || combined.contains("cht&eng");
        if (explicitBilingual || ((hasChs || hasCht || hasZhGeneric) && hasEng)) {
            return LANG_BILINGUAL;
        }
        if (hasChs) return LANG_CHS;
        if (hasCht) return LANG_CHT;
        if (hasZhGeneric) return LANG_CHS;
        if (hasEng) return LANG_ENG;
        return LANG_OTHER;
    }

    private static String displayLangLabel(String bucket, String rawHint) {
        if (LANG_BILINGUAL.equals(bucket)) return "中英双语";
        if (LANG_CHS.equals(bucket)) return "简体中文";
        if (LANG_CHT.equals(bucket)) return "繁体中文";
        if (LANG_ENG.equals(bucket)) return "英文";
        return rawHint == null || rawHint.isEmpty() ? "其他语言" : rawHint;
    }

    private static int computeRankScore(
            String bucket, String ext, long subDurMs, long videoDurMs, int providerBonus) {
        int score = providerBonus;
        if (LANG_BILINGUAL.equals(bucket)) score += 120;
        else if (LANG_CHS.equals(bucket)) score += 110;
        else if (LANG_CHT.equals(bucket)) score += 90;
        else if (LANG_ENG.equals(bucket)) score += 50;
        else score += 10;

        if ("ass".equals(ext) || "ssa".equals(ext)) score += 12;
        else if ("srt".equals(ext)) score += 10;
        else if ("vtt".equals(ext)) score += 6;

        if (videoDurMs > 0L && subDurMs > 0L) {
            long diffSec = Math.abs(subDurMs - videoDurMs) / 1000L;
            if (diffSec <= 15L) score += 45;
            else if (diffSec <= 90L) score += 20;
            else if (diffSec > 300L) score -= 20;
        }
        return score;
    }

    private static boolean isSupportedTextFormat(String ext) {
        return "srt".equals(ext)
                || "ass".equals(ext)
                || "ssa".equals(ext)
                || "vtt".equals(ext)
                || "sub".equals(ext)
                || "zip".equals(ext);
    }

    private static String inferFormatFromUrl(String urlOrName) {
        if (urlOrName == null) return "srt";
        String low = urlOrName.toLowerCase(Locale.ROOT);
        int q = low.indexOf('?');
        if (q >= 0) low = low.substring(0, q);
        if (low.endsWith(".ass")) return "ass";
        if (low.endsWith(".ssa")) return "ssa";
        if (low.endsWith(".vtt")) return "vtt";
        if (low.endsWith(".srt")) return "srt";
        if (low.endsWith(".zip")) return "zip";
        return "srt";
    }

    static String mimeForFormat(String format) {
        String f = format == null ? "" : format.toLowerCase(Locale.ROOT);
        if ("ass".equals(f) || "ssa".equals(f)) return "text/x-ssa";
        if ("vtt".equals(f)) return "text/vtt";
        return "application/x-subrip";
    }

    static File savedSubtitleDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "saved_subs");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    static Uri downloadToCache(Context ctx, Result item) throws Exception {
        return downloadToPersistent(ctx, item);
    }

    /**
     * Downloads the subtitle (automatically unzipping {@code .zip} archives if needed), normalizes
     * encoding to UTF-8, stores it in {@code filesDir/saved_subs/} with LRU pruning, and returns
     * its {@code file://} {@link Uri}.
     */
    static Uri downloadToPersistent(Context ctx, Result item) throws Exception {
        if (item == null || item.url.isEmpty()) throw new IllegalArgumentException("字幕地址为空");
        byte[] raw = httpGetBytes(item.url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS + 4000);
        if (raw == null || raw.length == 0) throw new IllegalStateException("字幕内容为空");

        String ext = item.format;
        byte[] subBytes = raw;
        if (raw.length >= 4 && raw[0] == 0x50 && raw[1] == 0x4B) {
            ExtractedSub ex = extractSubtitleFromZip(raw);
            if (ex == null) throw new IllegalStateException("压缩包中未找到支持的字幕文件");
            subBytes = ex.bytes;
            ext = ex.ext;
        }
        if (ext == null || ext.isEmpty() || "zip".equals(ext)) ext = "srt";

        byte[] utf8 = normalizeSubtitleToUtf8(subBytes, ext);
        File dir = savedSubtitleDir(ctx);
        String name = "sub_" + shortHash(item.url) + "." + ext;
        File out = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(utf8);
        }
        out.setLastModified(System.currentTimeMillis());
        pruneSavedSubtitles(dir);
        return Uri.fromFile(out);
    }

    /**
     * Saves a subtitle uploaded from the user's phone via LAN QR into {@code filesDir/saved_subs/}
     * after normalizing encoding to UTF-8.
     */
    static Uri saveUploadedSubtitle(Context ctx, String fileName, byte[] rawBytes)
            throws Exception {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new IllegalArgumentException("上传的字幕文件为空");
        }
        String ext = inferFormatFromUrl(fileName);
        byte[] subBytes = rawBytes;
        if (rawBytes.length >= 4 && rawBytes[0] == 0x50 && rawBytes[1] == 0x4B) {
            ExtractedSub ex = extractSubtitleFromZip(rawBytes);
            if (ex == null) throw new IllegalStateException("压缩包中未找到支持的字幕文件");
            subBytes = ex.bytes;
            ext = ex.ext;
        }
        if (ext.isEmpty() || "zip".equals(ext)) ext = "srt";
        byte[] utf8 = normalizeSubtitleToUtf8(subBytes, ext);
        File dir = savedSubtitleDir(ctx);
        String safeKey = (fileName == null ? "upload" : fileName) + "_" + System.currentTimeMillis();
        File out = new File(dir, "up_" + shortHash(safeKey) + "." + ext);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(utf8);
        }
        out.setLastModified(System.currentTimeMillis());
        pruneSavedSubtitles(dir);
        return Uri.fromFile(out);
    }

    private static void pruneSavedSubtitles(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= MAX_SAVED_SUB_FILES) return;
            Arrays.sort(
                    files,
                    new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return Long.compare(a.lastModified(), b.lastModified());
                        }
                    });
            int removeCount = files.length - MAX_SAVED_SUB_FILES;
            for (int i = 0; i < removeCount; i++) {
                files[i].delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static final class ExtractedSub {
        final byte[] bytes;
        final String ext;

        ExtractedSub(byte[] bytes, String ext) {
            this.bytes = bytes;
            this.ext = ext;
        }
    }

    private static ExtractedSub extractSubtitleFromZip(byte[] zipBytes) throws Exception {
        ExtractedSub best = null;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName() == null ? "" : entry.getName().toLowerCase(Locale.ROOT);
                String ext = inferFormatFromUrl(name);
                if (!("srt".equals(ext) || "ass".equals(ext) || "ssa".equals(ext) || "vtt".equals(ext))) {
                    continue;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while ((n = zis.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_SUBTITLE_BYTES) break;
                    bos.write(buf, 0, n);
                }
                byte[] data = bos.toByteArray();
                if (best == null || data.length > best.bytes.length) {
                    best = new ExtractedSub(data, ext);
                }
            }
        }
        return best;
    }

    private static String shortHash(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.US, "%02x", dig[i] & 0xff));
            }
            return sb.toString();
        } catch (Throwable e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String stripHtml(String s) {
        if (s == null) return "";
        String unescaped =
                HTML_TAG_PATTERN.matcher(s)
                        .replaceAll(" ")
                        .replace("&amp;", "&")
                        .replace("&quot;", "\"")
                        .replace("&#39;", "'")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">");
        return WHITESPACE_RUN.matcher(unescaped).replaceAll(" ").trim();
    }

    private static String httpGetString(String urlStr, int connectMs, int readMs) throws Exception {
        byte[] b = httpGetBytes(urlStr, connectMs, readMs);
        return b == null ? "" : new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] httpGetBytes(String urlStr, int connectMs, int readMs) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "*/*");
        try {
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code);
            }
            try (InputStream is = conn.getInputStream();
                    ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_SUBTITLE_BYTES) break;
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    // ---- Pure-JVM Subtitle Encoding Normalization (tested by run_kino_regression_checks.py) ----

    static String decodeSubtitleText(byte[] raw) {
        if (raw == null || raw.length == 0) return "";
        if (raw.length >= 3
                && (raw[0] & 0xff) == 0xef
                && (raw[1] & 0xff) == 0xbb
                && (raw[2] & 0xff) == 0xbf) {
            return new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8);
        }
        if (raw.length >= 2 && (raw[0] & 0xff) == 0xff && (raw[1] & 0xff) == 0xfe) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        if (raw.length >= 2 && (raw[0] & 0xff) == 0xfe && (raw[1] & 0xff) == 0xff) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16BE);
        }
        String[] candidates = {"UTF-8", "GB18030", "Big5"};
        for (String csName : candidates) {
            try {
                CharsetDecoder dec =
                        Charset.forName(csName)
                                .newDecoder()
                                .onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT);
                return dec.decode(ByteBuffer.wrap(raw)).toString();
            } catch (Throwable ignored) {
            }
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    static byte[] normalizeSubtitleToUtf8(byte[] raw, String ext) {
        String text = decodeSubtitleText(raw);
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** Returns a compact summary like "已存 4 份 · 312 KB" or "" if empty. */
    static String savedSubtitleSummary(Context ctx) {
        try {
            File dir = savedSubtitleDir(ctx);
            File[] files = dir.listFiles();
            if (files == null || files.length == 0) return "";
            int count = 0;
            long bytes = 0L;
            for (File f : files) {
                if (f != null && f.isFile() && !f.getName().startsWith("shift_")) {
                    count++;
                    bytes += f.length();
                }
            }
            if (count == 0) return "";
            long kb = Math.max(1L, bytes / 1024L);
            return "已存 " + count + " 份 · " + kb + " KB";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Deletes saved local subtitle files except {@code keepPath}, returning count deleted. */
    static int clearSavedSubtitleFiles(Context ctx, String keepPath) {
        int removed = 0;
        try {
            File dir = savedSubtitleDir(ctx);
            File[] files = dir.listFiles();
            if (files == null) return 0;
            String keep = keepPath == null ? "" : keepPath.trim();
            for (File f : files) {
                if (f == null || !f.isFile()) continue;
                if (!keep.isEmpty() && keep.equals(f.getAbsolutePath())) continue;
                if (f.delete()) removed++;
            }
        } catch (Throwable ignored) {
        }
        return removed;
    }

    /**
     * Produces a time-shifted copy of {@code sourceFile} when {@code delayMs != 0}, or returns
     * {@code Uri.fromFile(sourceFile)} directly when {@code delayMs == 0}.
     */
    static Uri applyDelayToSavedFile(Context ctx, File sourceFile, String format, long delayMs)
            throws Exception {
        if (sourceFile == null || !sourceFile.isFile()) {
            throw new IllegalArgumentException("字幕文件不存在");
        }
        if (delayMs == 0L) return Uri.fromFile(sourceFile);
        byte[] raw = readFileBytes(sourceFile);
        String text = decodeSubtitleText(raw);
        String shifted = shiftSubtitleTimestamps(text, format, delayMs);
        String ext = (format == null || format.trim().isEmpty()) ? "srt" : format.trim().toLowerCase(Locale.ROOT);
        File dir = savedSubtitleDir(ctx);
        File out = new File(dir, "shift_" + shortHash(sourceFile.getName() + "_" + delayMs) + "." + ext);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(shifted.getBytes(StandardCharsets.UTF_8));
        }
        return Uri.fromFile(out);
    }

    private static byte[] readFileBytes(File f) throws Exception {
        try (InputStream is = new java.io.FileInputStream(f);
                ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            int total = 0;
            while ((n = is.read(buf)) > 0) {
                total += n;
                if (total > MAX_SUBTITLE_BYTES) break;
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }

    /**
     * Pure-JVM subtitle timestamp shifter supporting SRT ({@code HH:MM:SS,mmm}), WebVTT
     * ({@code HH:MM:SS.mmm}), and ASS/SSA ({@code H:MM:SS.cc}). Clamps negative timestamps to 0.
     */
    static String shiftSubtitleTimestamps(String text, String ext, long delayMs) {
        if (text == null || text.isEmpty() || delayMs == 0L) return text == null ? "" : text;
        String fmt = ext == null ? "srt" : ext.trim().toLowerCase(Locale.ROOT);
        if ("ass".equals(fmt) || "ssa".equals(fmt)) {
            Matcher m = ASS_CUE_PATTERN.matcher(text);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                long t1 =
                        Math.max(
                                0L,
                                (Long.parseLong(m.group(2)) * 3600L
                                                        + Long.parseLong(m.group(3)) * 60L
                                                        + Long.parseLong(m.group(4)))
                                                * 1000L
                                        + Long.parseLong(m.group(5)) * 10L
                                        + delayMs);
                long t2 =
                        Math.max(
                                0L,
                                (Long.parseLong(m.group(7)) * 3600L
                                                        + Long.parseLong(m.group(8)) * 60L
                                                        + Long.parseLong(m.group(9)))
                                                * 1000L
                                        + Long.parseLong(m.group(10)) * 10L
                                        + delayMs);
                String rep =
                        Matcher.quoteReplacement(
                                m.group(1)
                                        + formatAssTime(t1)
                                        + m.group(6)
                                        + formatAssTime(t2));
                m.appendReplacement(sb, rep);
            }
            m.appendTail(sb);
            return sb.toString();
        }
        // SRT and WebVTT cue lines
        Matcher m = SRT_VTT_CUE_PATTERN.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            long t1 =
                    Math.max(
                            0L,
                            (Long.parseLong(m.group(1)) * 3600L
                                                    + Long.parseLong(m.group(2)) * 60L
                                                    + Long.parseLong(m.group(3)))
                                            * 1000L
                                    + Long.parseLong(m.group(5))
                                    + delayMs);
            long t2 =
                    Math.max(
                            0L,
                            (Long.parseLong(m.group(7)) * 3600L
                                                    + Long.parseLong(m.group(8)) * 60L
                                                    + Long.parseLong(m.group(9)))
                                            * 1000L
                                    + Long.parseLong(m.group(11))
                                    + delayMs);
            String rep =
                    Matcher.quoteReplacement(
                            formatSrtTime(t1, m.group(4))
                                    + m.group(6)
                                    + formatSrtTime(t2, m.group(10)));
            m.appendReplacement(sb, rep);
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String formatSrtTime(long ms, String sep) {
        long h = ms / 3600000L;
        long m = (ms % 3600000L) / 60000L;
        long s = (ms % 60000L) / 1000L;
        long rem = ms % 1000L;
        return String.format(Locale.US, "%02d:%02d:%02d%s%03d", h, m, s, sep, rem);
    }

    private static String formatAssTime(long ms) {
        long h = ms / 3600000L;
        long m = (ms % 3600000L) / 60000L;
        long s = (ms % 60000L) / 1000L;
        long cs = (ms % 1000L) / 10L;
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, cs);
    }

}
