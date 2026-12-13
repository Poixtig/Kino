package com.pilipala.marcomovie;

import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lightweight concurrent online title-suggestion client (iQIYI + Douban) for TV global search.
 * Uses a 128-entry in-memory LRU cache and strict 1.8s timeout so remote typing stays instant.
 */
final class KinoSearchSuggestClient {
    private static final int CONNECT_TIMEOUT_MS = 1400;
    private static final int READ_TIMEOUT_MS = 1600;
    private static final long RACE_WAIT_MS = 1800L;
    private static final LruCache<String, List<String>> CACHE = new LruCache<>(128);
    private static final ExecutorService POOL =
            Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "kino-suggest");
                        t.setDaemon(true);
                        return t;
                    });

    private KinoSearchSuggestClient() {}

    static List<String> fetch(String rawQuery, int limit) {
        if (rawQuery == null) return Collections.emptyList();
        String q = rawQuery.trim();
        if (q.isEmpty() || q.length() > 40) return Collections.emptyList();
        int cap = Math.max(1, Math.min(12, limit));
        String cacheKey = q.toLowerCase(Locale.ROOT);
        List<String> cached = CACHE.get(cacheKey);
        if (cached != null) {
            return cached.size() <= cap ? cached : cached.subList(0, cap);
        }
        Future<List<String>> iqiyiFuture = POOL.submit(() -> fetchIqiyi(q));
        Future<List<String>> doubanFuture = POOL.submit(() -> fetchDouban(q));
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        collect(iqiyiFuture, merged);
        collect(doubanFuture, merged);
        List<String> out = new ArrayList<>(merged);
        if (!out.isEmpty()) {
            CACHE.put(cacheKey, out);
        }
        return out.size() <= cap ? out : out.subList(0, cap);
    }

    private static void collect(Future<List<String>> f, LinkedHashSet<String> out) {
        try {
            List<String> items = f.get(RACE_WAIT_MS, TimeUnit.MILLISECONDS);
            if (items != null) {
                for (String s : items) {
                    if (s != null) {
                        String clean = s.trim();
                        if (!clean.isEmpty() && clean.length() <= 48) {
                            out.add(clean);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            f.cancel(true);
        }
    }

    private static List<String> fetchIqiyi(String query) {
        try {
            String url =
                    "https://suggest.video.iqiyi.com/?if=mobile&key="
                            + URLEncoder.encode(query, "UTF-8");
            String body = httpGet(url);
            if (body.isEmpty()) return Collections.emptyList();
            JSONObject root = new JSONObject(body);
            JSONArray arr = root.optJSONArray("data");
            if (arr == null) return Collections.emptyList();
            List<String> list = new ArrayList<>();
            for (int i = 0; i < arr.length() && list.size() < 8; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String name = o.optString("name", "").trim();
                if (!name.isEmpty()) list.add(name);
            }
            return list;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static List<String> fetchDouban(String query) {
        try {
            String url =
                    "https://movie.douban.com/j/subject_suggest?q="
                            + URLEncoder.encode(query, "UTF-8");
            String body = httpGet(url);
            if (body.isEmpty()) return Collections.emptyList();
            JSONArray arr = new JSONArray(body);
            List<String> list = new ArrayList<>();
            for (int i = 0; i < arr.length() && list.size() < 8; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String title = o.optString("title", "").trim();
                if (!title.isEmpty()) list.add(title);
            }
            return list;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14; TV) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36");
        conn.setRequestProperty("Accept", "application/json,text/plain,*/*");
        try {
            if (conn.getResponseCode() != 200) return "";
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = is.read(buf)) > 0 && total < 128 * 1024) {
                    bos.write(buf, 0, n);
                    total += n;
                }
                return bos.toString(StandardCharsets.UTF_8.name());
            }
        } finally {
            conn.disconnect();
        }
    }
}
