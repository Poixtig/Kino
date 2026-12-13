package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Community intro/outro timestamp resolver using TheIntroDB v4 (with v3 fallback) and IntroDB.
 *
 * <p>Only returns verified community timestamps when a real match exists for the episode; never
 * guesses when community data is absent.
 */
final class TvCommunitySkipClient {
    static final String PREF_FILE = "tv_community_skip";
    static final String KEY_ENABLED = "community_skip_enabled";

    static final class SkipWindow {
        final int introStartSec;
        final int introEndSec;
        final int outroLeadSec;
        final String source;
        final long fetchedAtMs;

        SkipWindow(
                int introStartSec,
                int introEndSec,
                int outroLeadSec,
                String source,
                long fetchedAtMs) {
            this.introStartSec = Math.max(0, introStartSec);
            this.introEndSec = Math.max(0, introEndSec);
            this.outroLeadSec = Math.max(0, outroLeadSec);
            this.source = source == null ? "" : source;
            this.fetchedAtMs = fetchedAtMs;
        }

        boolean valid() {
            return introEndSec > 5 || outroLeadSec > 5;
        }
    }

    private static final LruCache<String, SkipWindow> CACHE = new LruCache<>(64);
    private static final long TTL_MS = 60L * 60L * 1000L;
    private static final long NEG_TTL_MS = 10L * 60L * 1000L;

    private TvCommunitySkipClient() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        return prefs(ctx).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    static SkipWindow resolve(
            Context ctx,
            String title,
            String year,
            int seasonNumber,
            int episodeNumber,
            int durationSec) {
        if (ctx == null || !isEnabled(ctx) || title == null || title.trim().isEmpty()) return null;
        if (episodeNumber <= 0) return null;
        int season = Math.max(1, seasonNumber);
        String cleanTitle = TvSeriesScraper.cleanWorkTitle(title);
        if (cleanTitle.isEmpty()) cleanTitle = title.trim();
        String cacheKey =
                cleanTitle.toLowerCase(Locale.ROOT)
                        + "|s"
                        + season
                        + "e"
                        + episodeNumber;
        long now = System.currentTimeMillis();
        SkipWindow cached = CACHE.get(cacheKey);
        if (cached != null) {
            long ttl = cached.valid() ? TTL_MS : NEG_TTL_MS;
            if (now - cached.fetchedAtMs < ttl) {
                return cached.valid() ? cached : null;
            }
        }
        try {
            String tmdbId = "";
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                TvTmdbArtworkClient.ArtworkResult art =
                        TvTmdbArtworkClient.resolveArtwork(ctx, cleanTitle, year, true, null);
                if (art != null && !art.tmdbId.isEmpty()) {
                    tmdbId = art.tmdbId;
                }
            }
            if (tmdbId.isEmpty()) {
                CACHE.put(cacheKey, new SkipWindow(0, 0, 0, "", now));
                return null;
            }
            // Primary: TheIntroDB v4 (live) -> fallback to v3
            SkipWindow win = queryTheIntroDb(tmdbId, season, episodeNumber, durationSec, now, "v4");
            if (win == null) {
                win = queryTheIntroDb(tmdbId, season, episodeNumber, durationSec, now, "v3");
            }
            // Secondary: IntroDB (api.introdb.app/segments) via TMDB external_ids imdb_id
            if (win == null) {
                String imdbId = fetchTmdbImdbId(ctx, tmdbId);
                if (!imdbId.isEmpty()) {
                    win = queryIntroDbApp(imdbId, season, episodeNumber, durationSec, now);
                }
            }
            if (win != null && win.valid()) {
                CACHE.put(cacheKey, win);
                return win;
            }
        } catch (Throwable ignored) {
        }
        CACHE.put(cacheKey, new SkipWindow(0, 0, 0, "", now));
        return null;
    }

    private static SkipWindow queryTheIntroDb(
            String tmdbId, int season, int episode, int durationSec, long now, String apiVersion) {
        try {
            String url =
                    "https://api.theintrodb.org/"
                            + apiVersion
                            + "/media?tmdb_id="
                            + tmdbId
                            + "&season="
                            + season
                            + "&episode="
                            + episode;
            String body = httpGet(url);
            if (body == null || !body.trim().startsWith("{")) return null;
            JSONObject root = new JSONObject(body);
            int introStartSec = 0;
            int introEndSec = 0;
            int outroLeadSec = 0;
            JSONArray intros = root.optJSONArray("intro");
            if (intros != null && intros.length() > 0) {
                JSONObject seg = intros.optJSONObject(0);
                if (seg != null) {
                    long startMs = seg.isNull("start_ms") ? 0L : seg.optLong("start_ms", 0L);
                    long endMs = seg.isNull("end_ms") ? 0L : seg.optLong("end_ms", 0L);
                    if (endMs > 5_000L && endMs < 600_000L) {
                        introStartSec = (int) (Math.max(0L, startMs) / 1000L);
                        introEndSec = (int) (endMs / 1000L);
                    }
                }
            }
            JSONArray credits = root.optJSONArray("credits");
            if (credits != null && credits.length() > 0 && durationSec > 180) {
                JSONObject seg = credits.optJSONObject(0);
                if (seg != null && !seg.isNull("start_ms")) {
                    int startSec = (int) (seg.optLong("start_ms", 0L) / 1000L);
                    if (startSec > 120 && startSec < durationSec - 5) {
                        int lead = durationSec - startSec;
                        if (lead >= 10 && lead <= 600) {
                            outroLeadSec = lead;
                        }
                    }
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                return new SkipWindow(introStartSec, introEndSec, outroLeadSec, "TheIntroDB", now);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String fetchTmdbImdbId(Context ctx, String tmdbId) {
        try {
            String key = TvTmdbArtworkClient.getApiKey(ctx);
            if (key == null || key.isEmpty()) return "";
            String apiBase = TvTmdbArtworkClient.getApiBaseUrl(ctx);
            if (apiBase == null || apiBase.isEmpty()) apiBase = "https://api.themoviedb.org";
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length() - 1);
            String pathPrefix = apiBase.endsWith("/3") ? "" : "/3";
            boolean bearer = TvTmdbArtworkClient.isBearerToken(key);
            String url =
                    apiBase
                            + pathPrefix
                            + "/tv/"
                            + tmdbId
                            + "/external_ids"
                            + (bearer ? "" : ("?api_key=" + java.net.URLEncoder.encode(key, "UTF-8")));
            Request.Builder rb = new Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "Kino-TV/1.0");
            if (bearer) rb.header("Authorization", "Bearer " + key);
            try (Response resp = TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    JSONObject obj = new JSONObject(resp.body().string());
                    String imdb = obj.optString("imdb_id", "").trim();
                    if (imdb.startsWith("tt")) return imdb;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static SkipWindow queryIntroDbApp(
            String imdbId, int season, int episode, int durationSec, long now) {
        try {
            String url =
                    "https://api.introdb.app/segments?imdb_id="
                            + imdbId
                            + "&season="
                            + season
                            + "&episode="
                            + episode;
            String body = httpGet(url);
            if (body == null || !body.trim().startsWith("{")) return null;
            JSONObject root = new JSONObject(body);
            int introStartSec = 0;
            int introEndSec = 0;
            int outroLeadSec = 0;
            JSONObject intro = root.optJSONObject("intro");
            if (intro != null && !root.optBoolean("no_intro", false)) {
                int endSec = (int) Math.round(intro.optDouble("end_sec", 0.0));
                int startSec = (int) Math.round(intro.optDouble("start_sec", 0.0));
                if (endSec <= 0) {
                    endSec = (int) (intro.optLong("end_ms", 0L) / 1000L);
                    startSec = (int) (intro.optLong("start_ms", 0L) / 1000L);
                }
                if (endSec > 5 && endSec < 600) {
                    introStartSec = Math.max(0, startSec);
                    introEndSec = endSec;
                }
            }
            JSONObject outro = root.optJSONObject("outro");
            if (outro != null && !root.optBoolean("no_outro", false) && durationSec > 180) {
                int startSec = (int) Math.round(outro.optDouble("start_sec", 0.0));
                if (startSec <= 0) {
                    startSec = (int) (outro.optLong("start_ms", 0L) / 1000L);
                }
                if (startSec > 120 && startSec < durationSec - 5) {
                    int lead = durationSec - startSec;
                    if (lead >= 10 && lead <= 600) outroLeadSec = lead;
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                return new SkipWindow(introStartSec, introEndSec, outroLeadSec, "IntroDB", now);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String httpGet(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4500);
            conn.setReadTimeout(4500);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "Kino-TV/1.0");
            if (conn.getResponseCode() != 200) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toString("UTF-8");
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
