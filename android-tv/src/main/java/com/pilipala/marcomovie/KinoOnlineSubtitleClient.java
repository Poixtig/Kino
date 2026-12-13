package com.pilipala.marcomovie;

import android.content.Context;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lightweight online subtitle search & download helper for the in-player subtitle menu.
 * Queries OpenSubtitles public REST search endpoint without requiring a user API key.
 */
final class KinoOnlineSubtitleClient {
    static final class Result {
        final String title;
        final String langLabel;
        final String format;
        final String downloadUrl;
        final int downloads;

        Result(String title, String langLabel, String format, String downloadUrl, int downloads) {
            this.title = title;
            this.langLabel = langLabel;
            this.format = format;
            this.downloadUrl = downloadUrl;
            this.downloads = downloads;
        }

        String displayLabel() {
            String fmt = format.isEmpty() ? "SUB" : format.toUpperCase(Locale.ROOT);
            String lang = langLabel.isEmpty() ? "未知语言" : langLabel;
            return lang + " · " + fmt + " · " + title;
        }
    }

    private KinoOnlineSubtitleClient() {}

    static List<Result> search(String query, String imdbId) {
        String cleanQuery = query == null ? "" : query.trim();
        String cleanImdb = imdbId == null ? "" : imdbId.replace("tt", "").trim();
        if (cleanQuery.isEmpty() && cleanImdb.isEmpty()) return Collections.emptyList();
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
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "TemporaryUserAgent");
            conn.setRequestProperty("Accept", "application/json");
            if (conn.getResponseCode() != 200) return Collections.emptyList();
            String body;
            try (InputStream is = conn.getInputStream()) {
                body = readUtf8(is);
            }
            JSONArray arr = new JSONArray(body);
            List<Result> out = new ArrayList<>();
            for (int i = 0; i < arr.length() && out.size() < 24; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String dl = o.optString("SubDownloadLink", "").trim();
                String name = o.optString("SubFileName", "").trim();
                if (dl.isEmpty() || name.isEmpty()) continue;
                String langId = o.optString("ISO639", "").trim().toLowerCase(Locale.ROOT);
                String langName = o.optString("LanguageName", "").trim();
                if ("zh".equals(langId) || langName.toLowerCase(Locale.ROOT).contains("chinese")) {
                    langName = "中文";
                } else if ("en".equals(langId) || langName.toLowerCase(Locale.ROOT).contains("english")) {
                    langName = "英语";
                }
                String fmt = o.optString("SubFormat", "srt").trim().toLowerCase(Locale.ROOT);
                int cnt = o.optInt("SubDownloadsCnt", 0);
                out.add(new Result(name, langName, fmt, dl, cnt));
            }
            Collections.sort(
                    out,
                    (a, b) -> {
                        int aZh = "中文".equals(a.langLabel) ? 1 : 0;
                        int bZh = "中文".equals(b.langLabel) ? 1 : 0;
                        if (aZh != bZh) return Integer.compare(bZh, aZh);
                        return Integer.compare(b.downloads, a.downloads);
                    });
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    static Uri downloadToCache(Context context, Result item) throws Exception {
        if (context == null || item == null || item.downloadUrl.isEmpty()) {
            throw new IllegalArgumentException("Invalid subtitle item");
        }
        File dir = new File(context.getCacheDir(), "online_subs");
        if (!dir.exists()) dir.mkdirs();
        String ext = item.format.isEmpty() ? "srt" : item.format;
        File outFile = new File(dir, "sub_" + Math.abs(item.downloadUrl.hashCode()) + "." + ext);
        HttpURLConnection conn = (HttpURLConnection) new URL(item.downloadUrl).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "TemporaryUserAgent");
        try (InputStream raw = conn.getInputStream();
                InputStream decoded =
                        item.downloadUrl.endsWith(".gz") ? new GZIPInputStream(raw) : raw;
                FileOutputStream fos = new FileOutputStream(outFile)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = decoded.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
        }
        return Uri.fromFile(outFile);
    }

    static String mimeForFormat(String fmt) {
        String f = fmt == null ? "" : fmt.trim().toLowerCase(Locale.ROOT);
        if ("ass".equals(f) || "ssa".equals(f)) return "text/x-ssa";
        if ("vtt".equals(f)) return "text/vtt";
        return "application/x-subrip";
    }

    private static String readUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString(StandardCharsets.UTF_8.name());
    }
}
