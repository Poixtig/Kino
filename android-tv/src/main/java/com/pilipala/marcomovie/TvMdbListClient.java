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
    private static final java.util.regex.Pattern COUNTRY_SPLIT_PAT = java.util.regex.Pattern.compile("[/、,，\\s]+");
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

    private static boolean containsCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch >= 0x4E00 && ch <= 0x9FFF)
                    || (ch >= 0x3400 && ch <= 0x4DBF)
                    || (ch >= 0x3040 && ch <= 0x30FF)
                    || (ch >= 0xAC00 && ch <= 0xD7AF)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeRegionCode(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.contains("中国大陆") || s.contains("内地") || s.equals("cn") || s.contains("china")) return "CN";
        if (s.contains("中国香港") || s.contains("香港") || s.equals("hk") || s.contains("hong kong")) return "HK";
        if (s.contains("中国台湾") || s.contains("台湾") || s.equals("tw") || s.contains("taiwan")) return "TW";
        if (s.contains("美国") || s.equals("us") || s.equals("usa") || s.contains("united states")) return "US";
        if (s.contains("日本") || s.equals("jp") || s.contains("japan")) return "JP";
        if (s.contains("韩国") || s.equals("kr") || s.contains("korea")) return "KR";
        if (s.contains("英国") || s.equals("gb") || s.equals("uk") || s.contains("united kingdom")) return "GB";
        if (s.contains("法国") || s.equals("fr") || s.contains("france")) return "FR";
        if (s.contains("德国") || s.equals("de") || s.contains("germany")) return "DE";
        if (s.contains("泰国") || s.equals("th") || s.contains("thailand")) return "TH";
        if (s.contains("印度") || s.equals("in") || s.contains("india")) return "IN";
        return "";
    }

    private static boolean isRegionCompatible(String anchorCountries, String candCountry) {
        if (anchorCountries == null || anchorCountries.trim().isEmpty()) return true;
        if (candCountry == null || candCountry.trim().isEmpty()) return true;
        String candCode = normalizeRegionCode(candCountry);
        if (candCode.isEmpty()) return true;
        String[] parts = COUNTRY_SPLIT_PAT.split(anchorCountries);
        boolean anyKnown = false;
        for (String part : parts) {
            String code = normalizeRegionCode(part);
            if (code.isEmpty()) continue;
            anyKnown = true;
            if (code.equals(candCode)) return true;
            // Mainland China / HK / TW co-productions frequently appear as CN/HK/TW on TMDB/MDBList
            boolean anchorGreaterChina = "CN".equals(code) || "HK".equals(code) || "TW".equals(code);
            boolean candGreaterChina = "CN".equals(candCode) || "HK".equals(candCode) || "TW".equals(candCode);
            if (anchorGreaterChina && candGreaterChina) return true;
        }
        return !anyKnown;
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
        if (wantTitle == null || candTitle == null) return false;
        String normWant = ImmersivePoster.normalizeForStrictCompare(wantTitle);
        String normCand = ImmersivePoster.normalizeForStrictCompare(candTitle);
        if (normWant.isEmpty() || normCand.isEmpty()) return false;
        if (candType != null && !candType.trim().isEmpty()) {
            String ct = candType.trim().toLowerCase(Locale.ROOT);
            boolean candIsTv = "show".equals(ct) || "tv".equals(ct) || "series".equals(ct);
            boolean candIsMovie = "movie".equals(ct) || "film".equals(ct);
            if (wantTv && candIsMovie) return false;
            if (!wantTv && candIsTv) return false;
        }
        int wantYearInt = 0;
        if (wantYear != null && wantYear.length() >= 4) {
            try {
                wantYearInt = Integer.parseInt(wantYear.substring(0, 4));
            } catch (Throwable ignored) {
            }
        }
        if (wantYearInt > 1900 && candYear > 1900 && Math.abs(wantYearInt - candYear) > 1) {
            return false;
        }
        if (anchor != null && !isRegionCompatible(anchor.countries, candCountry)) {
            return false;
        }
        // 1. Direct normalized title match (or season-stripped base title match)
        if (normWant.equals(normCand)) return true;
        String wantBase =
                ImmersivePoster.normalizeForStrictCompare(
                        TvTmdbArtworkClient.stripSeasonQualifier(wantTitle));
        String candBase =
                ImmersivePoster.normalizeForStrictCompare(
                        TvTmdbArtworkClient.stripSeasonQualifier(candTitle));
        if (!wantBase.isEmpty() && wantBase.length() >= 2 && wantBase.equals(candBase)) {
            return true;
        }
        // 2. Match against Douban anchor originalTitle / English title
        if (anchor != null && !anchor.originalTitle.isEmpty()) {
            String normOrig = ImmersivePoster.normalizeForStrictCompare(anchor.originalTitle);
            String normOrigBase =
                    ImmersivePoster.normalizeForStrictCompare(
                            TvTmdbArtworkClient.stripSeasonQualifier(anchor.originalTitle));
            if (!normOrig.isEmpty()
                    && (normOrig.equals(normCand)
                            || (!normOrigBase.isEmpty() && normOrigBase.equals(candBase)))) {
                return true;
            }
        }
        // 3. Cross-language fallback: when querying CJK and MDBList returns a Latin/English title,
        //    accept ONLY if year is verified (±1) AND country/region is compatible (and anchor exists).
        if (containsCjk(wantTitle)
                && !containsCjk(candTitle)
                && wantYearInt > 1900
                && candYear > 1900
                && Math.abs(wantYearInt - candYear) <= 1
                && anchor != null
                && !anchor.countries.isEmpty()
                && isRegionCompatible(anchor.countries, candCountry)) {
            return true;
        }
        return false;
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
