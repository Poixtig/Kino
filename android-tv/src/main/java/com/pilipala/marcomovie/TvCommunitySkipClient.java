package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Community intro/outro timestamp resolver (TheIntroDB + IntroDB).
 *
 * <p>Only returns verified community timestamps when a real match exists for the episode; if none
 * of the providers have data for the show/episode, returns {@code null} and never guesses.
 */
final class TvCommunitySkipClient {
    static final String PREF_FILE = "tv_community_skip";
    static final String KEY_ENABLED = "community_skip_enabled";

    static final class SkipWindow {
        final int introEndSec;
        final int outroLeadSec;
        final String source;
        final long fetchedAtMs;

        SkipWindow(int introEndSec, int outroLeadSec, String source, long fetchedAtMs) {
            this.introEndSec = introEndSec;
            this.outroLeadSec = outroLeadSec;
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
            // Resolve TMDB ID first (fast cache hit if detail page already resolved it)
            String tmdbId = "";
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                TvTmdbArtworkClient.ArtworkResult art =
                        TvTmdbArtworkClient.resolveArtwork(ctx, cleanTitle, year, true, null);
                if (art != null && !art.tmdbId.isEmpty()) {
                    tmdbId = art.tmdbId;
                }
            }
            if (tmdbId.isEmpty()) {
                CACHE.put(cacheKey, new SkipWindow(0, 0, "", now));
                return null;
            }

            // Provider 1: TheIntroDB (supports TMDB ID directly)
            SkipWindow win = queryTheIntroDb(tmdbId, season, episodeNumber, durationSec, now);
            if (win != null && win.valid()) {
                CACHE.put(cacheKey, win);
                return win;
            }

            // Provider 2: IntroDB (supports TMDB ID via query parameter)
            win = queryIntroDb(tmdbId, season, episodeNumber, durationSec, now);
            if (win != null && win.valid()) {
                CACHE.put(cacheKey, win);
                return win;
            }
        } catch (Throwable ignored) {
        }
        CACHE.put(cacheKey, new SkipWindow(0, 0, "", now));
        return null;
    }

    private static SkipWindow queryTheIntroDb(
            String tmdbId, int season, int episode, int durationSec, long now) {
        try {
            String url =
                    "https://api.theintrodb.org/v1/media?tmdb_id="
                            + tmdbId
                            + "&season="
                            + season
                            + "&episode="
                            + episode;
            String body = httpGet(url, 3500);
            if (body == null || body.isEmpty() || !body.trim().startsWith("{")) return null;
            JSONObject root = new JSONObject(body);
            int introEnd = 0;
            int outroLead = 0;
            JSONObject intro = root.optJSONObject("intro");
            if (intro != null) {
                double endMs = intro.optDouble("end_ms", 0.0);
                double endSec = intro.optDouble("end_sec", 0.0);
                if (endMs > 5000.0) introEnd = (int) Math.round(endMs / 1000.0);
                else if (endSec > 5.0) introEnd = (int) Math.round(endSec);
            }
            JSONObject credits = root.optJSONObject("credits");
            if (credits == null) credits = root.optJSONObject("outro");
            if (credits != null && durationSec > 120) {
                double startMs = credits.optDouble("start_ms", 0.0);
                double startSec = credits.optDouble("start_sec", 0.0);
                int cStart = startMs > 10000.0 ? (int) Math.round(startMs / 1000.0) : (int) Math.round(startSec);
                if (cStart > 60 && durationSec > cStart) {
                    int lead = durationSec - cStart;
                    if (lead >= 10 && lead <= 360) outroLead = lead;
                }
            }
            if (introEnd > 5 && introEnd <= 360 || outroLead > 5) {
                return new SkipWindow(
                        Math.min(360, Math.max(0, introEnd)),
                        Math.min(360, Math.max(0, outroLead)),
                        "TheIntroDB",
                        now);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static SkipWindow queryIntroDb(
            String tmdbId, int season, int episode, int durationSec, long now) {
        try {
            String url =
                    "https://api.introdb.app/segments?tmdb_id="
                            + tmdbId
                            + "&season="
                            + season
                            + "&episode="
                            + episode;
            String body = httpGet(url, 3500);
            if (body == null || body.isEmpty()) return null;
            String trimmed = body.trim();
            JSONArray segments = null;
            if (trimmed.startsWith("[")) {
                segments = new JSONArray(trimmed);
            } else if (trimmed.startsWith("{")) {
                JSONObject obj = new JSONObject(trimmed);
                segments = obj.optJSONArray("segments");
                if (segments == null) {
                    double endSec = obj.optDouble("end_sec", 0.0);
                    if (endSec > 5.0 && endSec <= 360.0) {
                        return new SkipWindow((int) Math.round(endSec), 0, "IntroDB", now);
                    }
                }
            }
            if (segments == null) return null;
            int introEnd = 0;
            int outroLead = 0;
            for (int i = 0; i < segments.length(); i++) {
                JSONObject seg = segments.optJSONObject(i);
                if (seg == null) continue;
                String kind = seg.optString("type", seg.optString("category", "")).toLowerCase(Locale.ROOT);
                double start = seg.optDouble("start_sec", seg.optDouble("start", 0.0));
                double end = seg.optDouble("end_sec", seg.optDouble("end", 0.0));
                if ((kind.contains("intro") || kind.contains("op")) && end > 5.0 && end <= 360.0) {
                    introEnd = (int) Math.round(end);
                } else if ((kind.contains("outro") || kind.contains("credit") || kind.contains("ed"))
                        && durationSec > 120
                        && start > 60.0
                        && durationSec > start) {
                    int lead = durationSec - (int) Math.round(start);
                    if (lead >= 10 && lead <= 360) outroLead = lead;
                }
            }
            if (introEnd > 5 || outroLead > 5) {
                return new SkipWindow(introEnd, outroLead, "IntroDB", now);
            }
        } catch (Throwable ignored) {
        }
        return null;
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
            if (conn.getResponseCode() != 200) return null;
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 128 * 1024) break;
            }
            in.close();
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
