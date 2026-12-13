package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.util.LruCache;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Local-only MDBList multi-source ratings client (IMDb, TMDB, Rotten Tomatoes, Popcornmeter,
 * Metacritic).
 *
 * <p>Stores the user's optional free MDBList API key in a dedicated SharedPreferences file
 * ({@code tv_mdblist_ratings}) with empty default and zero hardcoded credentials.
 */
final class TvMdbListClient {
    static final String PREF_FILE = "tv_mdblist_ratings";
    static final String KEY_API_KEY = "mdblist_api_key";

    private static final String API_BASE = "https://api.mdblist.com";
    private static final long CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long NEGATIVE_TTL_MS = 5L * 60L * 1000L;

    static final class RatingsResult {
        final double imdb;
        final double tmdb;
        final int rtTomato;
        final int rtPopcorn;
        final int metacritic;
        final long fetchedAtMs;

        RatingsResult(
                double imdb,
                double tmdb,
                int rtTomato,
                int rtPopcorn,
                int metacritic,
                long fetchedAtMs) {
            this.imdb = imdb;
            this.tmdb = tmdb;
            this.rtTomato = rtTomato;
            this.rtPopcorn = rtPopcorn;
            this.metacritic = metacritic;
            this.fetchedAtMs = fetchedAtMs;
        }

        boolean hasAnyScore() {
            return imdb >= 1.0
                    || tmdb >= 1.0
                    || (rtTomato >= 1 && rtTomato <= 100)
                    || (rtPopcorn >= 1 && rtPopcorn <= 100)
                    || (metacritic >= 1 && metacritic <= 100);
        }
    }

    private static final LruCache<String, RatingsResult> CACHE = new LruCache<>(64);
    private static final RatingsResult EMPTY = new RatingsResult(0.0, 0.0, -1, -1, -1, 0L);

    private TvMdbListClient() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
    }

    static String apiKey(Context ctx) {
        if (ctx == null) return "";
        String v = prefs(ctx).getString(KEY_API_KEY, "");
        return v == null ? "" : v.trim();
    }

    static boolean hasApiKey(Context ctx) {
        return !apiKey(ctx).isEmpty();
    }

    static void saveApiKey(Context ctx, String key) {
        if (ctx == null) return;
        String clean = key == null ? "" : key.trim();
        prefs(ctx).edit().putString(KEY_API_KEY, clean).apply();
        CACHE.evictAll();
    }

    static String statusSummary(Context ctx) {
        return hasApiKey(ctx)
                ? "已配置本机 Key · 展示 IMDb / TMDB / 烂番茄 / 爆米花 / Metacritic"
                : "未配置（可选）· 填入 mdblist.com 免费 API Key 解锁多元评分";
    }

    static void showSettingsDialog(MainActivity a, Runnable onSaved) {
        if (a == null || a.isFinishing()) return;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(6));

        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint("输入 MDBList API Key（留空即关闭）");
        input.setText(apiKey(a));
        input.setSelection(input.getText().length());
        box.addView(
                TvQrInputHelper.wrap(a, input, "MDBList API Key", false, true, false, null),
                new LinearLayout.LayoutParams(-1, -2));

        new AppDialog.Builder(a)
                .setTitle("MDBList 多元评分")
                .setMessage(
                        "详情页默认支持豆瓣评分。在 mdblist.com 登录后于 Preferences 免费申请 API Key"
                                + " 填在这里，即可额外显示 IMDb、TMDB、烂番茄、爆米花与 Metacritic"
                                + " 评分。仅保存在本机，可手机扫码快速填字。")
                .setView(box)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            String val = input.getText().toString().trim();
                            saveApiKey(a, val);
                            a.toast(val.isEmpty() ? "已清除 MDBList API Key" : "已保存 MDBList API Key");
                            if (onSaved != null) onSaved.run();
                        })
                .setNeutralButton(
                        "清除",
                        (d, w) -> {
                            saveApiKey(a, "");
                            a.toast("已清除 MDBList API Key");
                            if (onSaved != null) onSaved.run();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    static RatingsResult fetchRatings(Context ctx, String title, String year, boolean isTv) {
        String key = apiKey(ctx);
        if (key.isEmpty() || title == null || title.trim().isEmpty()) return null;
        String cleanTitle = title.trim();
        String cleanYear = year == null ? "" : year.replaceAll("[^0-9]", "");
        if (cleanYear.length() > 4) cleanYear = cleanYear.substring(0, 4);
        String cacheKey =
                (isTv ? "show|" : "movie|")
                        + cleanTitle.toLowerCase(Locale.ROOT)
                        + "|"
                        + cleanYear;
        long now = System.currentTimeMillis();
        RatingsResult cached = CACHE.get(cacheKey);
        if (cached != null) {
            long ttl = cached.hasAnyScore() ? CACHE_TTL_MS : NEGATIVE_TTL_MS;
            if (now - cached.fetchedAtMs < ttl) {
                return cached.hasAnyScore() ? cached : null;
            }
        }
        try {
            // Step 1: Search MDBList to get exact imdb/tmdb id
            String mediaType = isTv ? "show" : "movie";
            StringBuilder q = new StringBuilder(API_BASE)
                    .append("/search/")
                    .append(mediaType)
                    .append("?query=")
                    .append(URLEncoder.encode(cleanTitle, "UTF-8"))
                    .append("&limit=5&apikey=")
                    .append(URLEncoder.encode(key, "UTF-8"));
            if (cleanYear.length() == 4) {
                q.append("&year=").append(cleanYear);
            }
            String searchBody = httpGet(q.toString(), 4500);
            if (searchBody == null || searchBody.isEmpty()) {
                CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
                return null;
            }
            JSONObject searchJson = new JSONObject(searchBody);
            JSONArray hits = searchJson.optJSONArray("search");
            if (hits == null || hits.length() == 0) {
                // Retry opposite mediaType once if ambiguous
                String altType = isTv ? "movie" : "show";
                String altUrl =
                        API_BASE
                                + "/search/"
                                + altType
                                + "?query="
                                + URLEncoder.encode(cleanTitle, "UTF-8")
                                + "&limit=5&apikey="
                                + URLEncoder.encode(key, "UTF-8");
                if (cleanYear.length() == 4) altUrl += "&year=" + cleanYear;
                String altBody = httpGet(altUrl, 4000);
                if (altBody != null && !altBody.isEmpty()) {
                    hits = new JSONObject(altBody).optJSONArray("search");
                    if (hits != null && hits.length() > 0) mediaType = altType;
                }
            }
            if (hits == null || hits.length() == 0) {
                CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
                return null;
            }

            JSONObject best = pickBestHit(hits, cleanTitle, cleanYear);
            if (best == null) {
                CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
                return null;
            }
            String imdbId = best.optString("imdbid", "").trim();
            int tmdbId = best.optInt("tmdbid", 0);
            String detailUrl;
            if (!imdbId.isEmpty()) {
                detailUrl =
                        API_BASE
                                + "/imdb/"
                                + mediaType
                                + "/"
                                + URLEncoder.encode(imdbId, "UTF-8")
                                + "?apikey="
                                + URLEncoder.encode(key, "UTF-8");
            } else if (tmdbId > 0) {
                detailUrl =
                        API_BASE
                                + "/tmdb/"
                                + mediaType
                                + "/"
                                + tmdbId
                                + "?apikey="
                                + URLEncoder.encode(key, "UTF-8");
            } else {
                CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
                return null;
            }

            String detailBody = httpGet(detailUrl, 4500);
            if (detailBody == null || detailBody.isEmpty()) {
                CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
                return null;
            }
            RatingsResult parsed = parseRatings(new JSONObject(detailBody), now);
            CACHE.put(cacheKey, parsed);
            return parsed.hasAnyScore() ? parsed : null;
        } catch (Throwable ignored) {
            CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
            return null;
        }
    }

    private static JSONObject pickBestHit(JSONArray hits, String title, String year) {
        String normTitle = title.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}]+", "");
        JSONObject best = null;
        int bestScore = Integer.MIN_VALUE;
        for (int i = 0; i < hits.length(); i++) {
            JSONObject obj = hits.optJSONObject(i);
            if (obj == null) continue;
            int s = 0;
            String t = obj.optString("title", "").toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}]+", "");
            if (t.equals(normTitle)) s += 50;
            else if (t.contains(normTitle) || normTitle.contains(t)) s += 20;
            int y = obj.optInt("year", 0);
            if (year.length() == 4 && y > 0) {
                try {
                    int targetY = Integer.parseInt(year);
                    int diff = Math.abs(y - targetY);
                    if (diff == 0) s += 40;
                    else if (diff == 1) s += 15;
                    else s -= diff * 10;
                } catch (NumberFormatException ignored) {
                }
            }
            s += Math.min(20, obj.optInt("score", 0) / 5);
            if (s > bestScore) {
                bestScore = s;
                best = obj;
            }
        }
        return best;
    }

    private static RatingsResult parseRatings(JSONObject root, long now) {
        double imdb = 0.0;
        double tmdb = 0.0;
        int rtTomato = -1;
        int rtPopcorn = -1;
        int metacritic = -1;
        JSONArray ratings = root.optJSONArray("ratings");
        if (ratings != null) {
            for (int i = 0; i < ratings.length(); i++) {
                JSONObject r = ratings.optJSONObject(i);
                if (r == null) continue;
                String src = r.optString("source", "").toLowerCase(Locale.ROOT);
                double val = r.optDouble("value", -1.0);
                int score = r.optInt("score", -1);
                if ("imdb".equals(src) && val >= 1.0 && val <= 10.0) {
                    imdb = val;
                } else if ("tmdb".equals(src)) {
                    if (val >= 1.0 && val <= 10.0) tmdb = val;
                    else if (score >= 10 && score <= 100) tmdb = score / 10.0;
                } else if ("tomatoes".equals(src)) {
                    int pct = val >= 1.0 && val <= 100.0 ? (int) Math.round(val) : score;
                    if (pct >= 1 && pct <= 100) rtTomato = pct;
                } else if ("tomatoesaudience".equals(src) || "popcorn".equals(src)) {
                    int pct = val >= 1.0 && val <= 100.0 ? (int) Math.round(val) : score;
                    if (pct >= 1 && pct <= 100) rtPopcorn = pct;
                } else if ("metacritic".equals(src)) {
                    int mc = val >= 1.0 && val <= 100.0 ? (int) Math.round(val) : score;
                    if (mc >= 1 && mc <= 100) metacritic = mc;
                }
            }
        }
        return new RatingsResult(imdb, tmdb, rtTomato, rtPopcorn, metacritic, now);
    }

    private static String httpGet(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            if (conn instanceof HttpsURLConnection) {
                SSLSocketFactory sf = Cms.ensureApi23RootTrust();
                if (sf != null) ((HttpsURLConnection) conn).setSSLSocketFactory(sf);
            }
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Kino-TV/1.0");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 512 * 1024) break;
            }
            in.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
