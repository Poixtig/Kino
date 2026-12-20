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
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Local-only MDBList multi-source ratings client (IMDb, TMDB, Rotten Tomatoes, Popcornmeter,
 * Metacritic).
 *
 * <p>Resolves TMDB ID via {@link TvTmdbArtworkClient} first (so Chinese/Japanese titles match
 * accurately via the user's configured TMDB proxy), then queries MDBList's {@code /tmdb/{type}/{id}}
 * endpoint directly. Zero hardcoded credentials.
 */
final class TvMdbListClient {
    private static final java.util.regex.Pattern NON_DIGIT_PAT = java.util.regex.Pattern.compile("[^0-9]");
    private static final java.util.regex.Pattern DIGITS_ONLY_PAT = java.util.regex.Pattern.compile("\\d+");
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

    static final class AnchorMeta {
        final String originalTitle;
        final String year;
        final String countries;
        final String genres;
        final int episodesCount;

        AnchorMeta(
                String originalTitle,
                String year,
                String countries,
                String genres,
                int episodesCount) {
            this.originalTitle = originalTitle == null ? "" : originalTitle.trim();
            this.year = year == null ? "" : year.trim();
            this.countries = countries == null ? "" : countries.trim();
            this.genres = genres == null ? "" : genres.trim();
            this.episodesCount = episodesCount;
        }
    }

    static void invalidateCache() {
        CACHE.evictAll();
    }

    /**
     * Strict + cross-language anchored verification guard:
     * - CJK vs CJK: requires exact normalized title equality (blocks "请记得我" vs "请记住我").
     * - CJK vs Latin/English (e.g. MDBList returning "Joy of Life" for "庆余年"): matches when
     *   candidate equals Douban's originalTitle, OR when year (±1) + media type + country align.
     */
    static boolean isStrictCandidateMatch(
            String wantTitle,
            String wantYear,
            boolean wantTv,
            String candTitle,
            int candYear,
            String candType) {
        return isAnchoredCandidateMatch(
                wantTitle, wantYear, wantTv, null, candTitle, candYear, candType, "");
    }

    static boolean isAnchoredCandidateMatch(
            String wantTitle,
            String wantYear,
            boolean wantTv,
            AnchorMeta anchor,
            String candTitle,
            int candYear,
            String candType,
            String candCountry) {
        return KinoMdbListMatchAndParseSupport.isAnchoredCandidateMatch(
                wantTitle, wantYear, wantTv, anchor, candTitle, candYear, candType, candCountry);
    }

    static RatingsResult fetchRatings(Context ctx, String title, String year, boolean isTv) {
        SeriesScrapeStore.OverrideRecord ov =
                ctx != null && title != null ? SeriesScrapeStore.load(ctx, "", "", title) : null;
        return fetchRatings(ctx, title, year, isTv, ov, null);
    }

    static RatingsResult fetchRatings(
            Context ctx,
            String title,
            String year,
            boolean isTv,
            SeriesScrapeStore.OverrideRecord override) {
        return fetchRatings(ctx, title, year, isTv, override, null);
    }

    static RatingsResult fetchRatings(
            Context ctx,
            String title,
            String year,
            boolean isTv,
            SeriesScrapeStore.OverrideRecord override,
            AnchorMeta anchor) {
        String key = apiKey(ctx);
        if (key.isEmpty() || title == null || title.trim().isEmpty()) return null;
        String effectiveTitle =
                override != null && override.matchedTitle != null && !override.matchedTitle.trim().isEmpty()
                        ? override.matchedTitle.trim()
                        : title;
        String effectiveYear =
                override != null && override.year != null && !override.year.trim().isEmpty()
                        ? override.year.trim()
                        : (anchor != null && !anchor.year.isEmpty() ? anchor.year : year);
        boolean effectiveIsTv = isTv;
        if (anchor != null && anchor.episodesCount > 1) {
            effectiveIsTv = true;
        }
        String cleanTitle = TvSeriesScraper.cleanWorkTitle(effectiveTitle);
        if (cleanTitle.isEmpty()) cleanTitle = effectiveTitle.trim();
        String cleanYear = effectiveYear == null ? "" : NON_DIGIT_PAT.matcher(effectiveYear).replaceAll("");
        if (cleanYear.length() > 4) cleanYear = cleanYear.substring(0, 4);
        String ovTag =
                override != null && override.subjectId != null && !override.subjectId.trim().isEmpty()
                        ? ("|" + override.metadataSource + ":" + override.subjectId.trim())
                        : "";
        String anchorTag =
                anchor != null && !anchor.originalTitle.isEmpty()
                        ? ("|orig:" + anchor.originalTitle.toLowerCase(Locale.ROOT))
                        : "";
        String cacheKey =
                (effectiveIsTv ? "show|" : "movie|")
                        + cleanTitle.toLowerCase(Locale.ROOT)
                        + "|"
                        + cleanYear
                        + ovTag
                        + anchorTag;
        long now = System.currentTimeMillis();
        RatingsResult cached = CACHE.get(cacheKey);
        if (cached != null) {
            long ttl = cached.hasAnyScore() ? CACHE_TTL_MS : NEGATIVE_TTL_MS;
            if (now - cached.fetchedAtMs < ttl) {
                return cached.hasAnyScore() ? cached : null;
            }
        }
        try {
            // Path 0: User manually bound a TMDB entry in 纠偏 -> query exact TMDB ID directly
            // (try primary mediaType first, then fallback to alternate show<->movie so manual pick NEVER misses)
            if (override != null
                    && "tmdb".equalsIgnoreCase(override.metadataSource)
                    && override.subjectId != null
                    && DIGITS_ONLY_PAT.matcher(override.subjectId.trim()).matches()) {
                String tid = override.subjectId.trim();
                String primaryType = effectiveIsTv ? "show" : "movie";
                String altType = effectiveIsTv ? "movie" : "show";
                RatingsResult direct = fetchByTmdbId(key, primaryType, tid, now);
                if (direct == null || !direct.hasAnyScore()) {
                    direct = fetchByTmdbId(key, altType, tid, now);
                }
                if (direct != null && direct.hasAnyScore()) {
                    CACHE.put(cacheKey, direct);
                    return direct;
                }
            }

            // Path A (Primary, works for Chinese/Japanese/English titles): resolve TMDB ID via
            // TvTmdbArtworkClient (passing Douban originalTitle as altTitle!) and query MDBList /tmdb/{type}/{id}
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                java.util.List<String> alts = null;
                if (anchor != null && !anchor.originalTitle.isEmpty()) {
                    alts = new java.util.ArrayList<>(1);
                    alts.add(anchor.originalTitle);
                }
                TvTmdbArtworkClient.ArtworkResult art =
                        TvTmdbArtworkClient.resolveArtwork(
                                ctx, cleanTitle, cleanYear, effectiveIsTv, alts);
                if (art != null && !art.tmdbId.isEmpty()) {
                    String mdbType = "tv".equalsIgnoreCase(art.mediaType) ? "show" : "movie";
                    RatingsResult direct = fetchByTmdbId(key, mdbType, art.tmdbId, now);
                    if (direct != null && direct.hasAnyScore()) {
                        CACHE.put(cacheKey, direct);
                        return direct;
                    }
                }
            }

            // Path B (Fallback when TMDB key isn't configured or TMDB search missed):
            // search MDBList using Douban originalTitle first (if available), then cleanTitle, with anchored verification
            String mediaType = effectiveIsTv ? "show" : "movie";
            java.util.List<String> queries = new java.util.ArrayList<>(2);
            if (anchor != null && !anchor.originalTitle.isEmpty() && !anchor.originalTitle.equalsIgnoreCase(cleanTitle)) {
                queries.add(anchor.originalTitle);
            }
            queries.add(cleanTitle);
            for (String queryText : queries) {
                StringBuilder q = new StringBuilder(API_BASE)
                        .append("/search/")
                        .append(mediaType)
                        .append("?query=")
                        .append(URLEncoder.encode(queryText, "UTF-8"))
                        .append("&limit=5&apikey=")
                        .append(URLEncoder.encode(key, "UTF-8"));
                if (cleanYear.length() == 4) q.append("&year=").append(cleanYear);
                String searchBody = httpGet(q.toString(), 4500);
                JSONArray hits =
                        (searchBody != null && searchBody.trim().startsWith("{"))
                                ? new JSONObject(searchBody).optJSONArray("search")
                                : null;
                if (hits == null || hits.length() == 0) continue;
                JSONObject best = null;
                for (int i = 0; i < hits.length(); i++) {
                    JSONObject cand = hits.optJSONObject(i);
                    if (cand == null) continue;
                    String candTitle = cand.optString("title", "").trim();
                    int candYear = cand.optInt("year", 0);
                    String candType = cand.optString("type", mediaType);
                    String candCountry = cand.optString("country", "");
                    if (isAnchoredCandidateMatch(
                            cleanTitle,
                            cleanYear,
                            effectiveIsTv,
                            anchor,
                            candTitle,
                            candYear,
                            candType,
                            candCountry)) {
                        best = cand;
                        break;
                    }
                }
                if (best == null) continue;
                int tmdbId = best.optInt("tmdbid", 0);
                String imdbId = best.optString("imdbid", "").trim();
                RatingsResult parsed = null;
                if (tmdbId > 0) {
                    parsed = fetchByTmdbId(key, mediaType, String.valueOf(tmdbId), now);
                } else if (!imdbId.isEmpty()) {
                    String url =
                            API_BASE
                                    + "/imdb/"
                                    + mediaType
                                    + "/"
                                    + URLEncoder.encode(imdbId, "UTF-8")
                                    + "?apikey="
                                    + URLEncoder.encode(key, "UTF-8");
                    String body = httpGet(url, 4500);
                    if (body != null && body.trim().startsWith("{")) {
                        parsed = parseRatings(new JSONObject(body), now);
                    }
                }
                if (parsed != null && parsed.hasAnyScore()) {
                    CACHE.put(cacheKey, parsed);
                    return parsed;
                }
            }
        } catch (Throwable ignored) {
        }
        CACHE.put(cacheKey, new RatingsResult(0.0, 0.0, -1, -1, -1, now));
        return null;
    }

    private static RatingsResult fetchByTmdbId(String key, String mdbType, String tmdbId, long now) {
        try {
            String url =
                    API_BASE
                            + "/tmdb/"
                            + mdbType
                            + "/"
                            + URLEncoder.encode(tmdbId, "UTF-8")
                            + "?apikey="
                            + URLEncoder.encode(key, "UTF-8");
            String body = httpGet(url, 5000);
            if (body != null && body.trim().startsWith("{")) {
                RatingsResult res = parseRatings(new JSONObject(body), now);
                if (res.hasAnyScore()) return res;
            }
            // Fallback legacy endpoint https://mdblist.com/api/?apikey=...&tm=...&m=...
            String legacyUrl =
                    "https://mdblist.com/api/?apikey="
                            + URLEncoder.encode(key, "UTF-8")
                            + "&tm="
                            + URLEncoder.encode(tmdbId, "UTF-8")
                            + "&m="
                            + mdbType;
            String legacyBody = httpGet(legacyUrl, 5000);
            if (legacyBody != null && legacyBody.trim().startsWith("{")) {
                return parseRatings(new JSONObject(legacyBody), now);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static RatingsResult parseRatings(JSONObject root, long now) {
        return KinoMdbListMatchAndParseSupport.parseRatings(root, now);
    }

    private static String httpGet(String urlStr, int timeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            Cms.ensureApi23RootTrust();
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Kino-TV/1.0");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            try (InputStream in = conn.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (out.size() + n > 512 * 1024) break;
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
