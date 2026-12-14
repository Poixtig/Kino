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
        return resolve(ctx, null, title, year, seasonNumber, episodeNumber, durationSec);
    }

    static SkipWindow resolve(
            Context ctx,
            Cms.Video item,
            String title,
            String year,
            int seasonNumber,
            int episodeNumber,
            int durationSec) {
        if (ctx == null || !isEnabled(ctx) || title == null || title.trim().isEmpty()) return null;
        if (episodeNumber <= 0) return null;
        int season = Math.max(1, seasonNumber);
        String vidId = item != null && item.id != null ? item.id : "";
        SeriesScrapeStore.OverrideRecord ov =
                SeriesScrapeStore.load(ctx, "", vidId, title, year);
        String effectiveTitle =
                ov != null && ov.matchedTitle != null && !ov.matchedTitle.trim().isEmpty()
                        ? ov.matchedTitle.trim()
                        : title;
        String effectiveYear =
                ov != null && ov.year != null && !ov.year.trim().isEmpty()
                        ? ov.year.trim()
                        : year;
        String cleanTitle = TvSeriesScraper.cleanWorkTitle(effectiveTitle);
        if (cleanTitle.isEmpty()) cleanTitle = effectiveTitle.trim();
        int effectiveEpisode =
                ov != null && ov.episodeOffset != 0
                        ? Math.max(1, episodeNumber + ov.episodeOffset)
                        : episodeNumber;
        String cacheKey =
                cleanTitle.toLowerCase(Locale.ROOT)
                        + "|s"
                        + season
                        + "e"
                        + effectiveEpisode
                        + (ov != null && !ov.subjectId.isEmpty() ? ("|" + ov.subjectId) : "");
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
            TvTmdbArtworkClient.ArtworkResult art = null;
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                art = TvTmdbArtworkClient.resolveArtwork(ctx, item, cleanTitle, effectiveYear, true, null);
            }
            if (ov != null
                    && "tmdb".equalsIgnoreCase(ov.metadataSource)
                    && ov.subjectId != null
                    && ov.subjectId.trim().matches("\\d+")) {
                tmdbId = ov.subjectId.trim();
            } else if (art != null && !art.tmdbId.isEmpty()) {
                tmdbId = art.tmdbId;
            }

            int querySeason = (season == 1 && art != null && art.seasonNumber > 1) ? art.seasonNumber : season;
            int queryEpisode = effectiveEpisode;
            int sourceEpCount = 0;
            if (item != null && item.lines != null) {
                for (Cms.Line ln : item.lines) {
                    if (ln != null && ln.episodes != null && ln.episodes.size() > sourceEpCount) {
                        sourceEpCount = ln.episodes.size();
                    }
                }
            }
            if (art != null && art.seasonSpans != null && !art.seasonSpans.isEmpty()) {
                if (season >= 2 && sourceEpCount >= 4 && (ov == null || ov.episodeOffset == 0)) {
                    TvTmdbArtworkClient.MergedSeasonPlan merged =
                            TvTmdbArtworkClient.resolveMergedSeasonSplit(
                                    art.seasonSpans, season, sourceEpCount, effectiveYear);
                    if (merged != null) {
                        querySeason = merged.tmdbSeason;
                        queryEpisode = effectiveEpisode + merged.episodeOffset;
                    }
                } else if (season == 1) {
                    int s1Eps = 0;
                    for (TvTmdbArtworkClient.SeasonSpan sp : art.seasonSpans) {
                        if (sp.seasonNumber == 1) {
                            s1Eps = sp.episodeCount;
                            break;
                        }
                    }
                    if (s1Eps > 0 && effectiveEpisode > s1Eps) {
                        int[] mapped =
                                TvTmdbArtworkClient.mapAbsoluteEpisodeToSeason(
                                        art.seasonSpans, effectiveEpisode);
                        querySeason = mapped[0];
                        queryEpisode = mapped[1];
                    }
                }
            }

            SkipWindow win = null;
            String imdbId = "";
            if (!tmdbId.isEmpty()) {
                // 1. Primary: TheIntroDB v4 -> v3
                win = queryTheIntroDb(tmdbId, querySeason, queryEpisode, durationSec, now, "v4");
                if (win == null) {
                    win = queryTheIntroDb(tmdbId, querySeason, queryEpisode, durationSec, now, "v3");
                }
                // 2. Secondary: IntroDB (merge missing intro or outro if TheIntroDB only had one)
                if (win == null || win.introEndSec <= 5 || win.outroLeadSec <= 5) {
                    imdbId = fetchTmdbImdbId(ctx, tmdbId);
                    if (!imdbId.isEmpty()) {
                        SkipWindow idb =
                                queryIntroDbApp(imdbId, querySeason, queryEpisode, durationSec, now);
                        win = mergeWindows(win, idb, now);
                    }
                }
            }
            // 3. Tertiary (Anime OP/ED boost): AniSkip via Yuna TMDB/IMDb -> MAL ID mapping
            // AniSkip uses absolute episode number for long-running anime (e.g. One Piece 1050)
            if (win == null || (win.introEndSec <= 5 && win.outroLeadSec <= 5)) {
                int malId = resolveMalId(tmdbId, imdbId);
                if (malId > 0) {
                    SkipWindow ani = queryAniSkip(malId, effectiveEpisode, durationSec, now);
                    if ((ani == null || !ani.valid()) && queryEpisode != effectiveEpisode) {
                        ani = queryAniSkip(malId, queryEpisode, durationSec, now);
                    }
                    win = mergeWindows(win, ani, now);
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

    static String formatSec(int sec) {
        int s = Math.max(0, sec);
        int m = s / 60;
        int r = s % 60;
        return String.format(Locale.US, "%02d:%02d", m, r);
    }

    static String formatRange(int startSec, int endSec) {
        return formatSec(startSec) + "–" + formatSec(endSec);
    }

    static SkipWindow mergeWindows(SkipWindow primary, SkipWindow secondary, long now) {
        if (primary == null || !primary.valid()) return secondary;
        if (secondary == null || !secondary.valid()) return primary;
        int iStart = primary.introEndSec > 5 ? primary.introStartSec : secondary.introStartSec;
        int iEnd = primary.introEndSec > 5 ? primary.introEndSec : secondary.introEndSec;
        int oLead = primary.outroLeadSec > 5 ? primary.outroLeadSec : secondary.outroLeadSec;
        String src = primary.source;
        if ((primary.introEndSec <= 5 && secondary.introEndSec > 5)
                || (primary.outroLeadSec <= 5 && secondary.outroLeadSec > 5)) {
            src = primary.source.isEmpty() ? secondary.source : (primary.source + "+" + secondary.source);
        }
        return new SkipWindow(iStart, iEnd, oLead, src, now);
    }

    private static int resolveMalId(String tmdbId, String imdbId) {
        try {
            if (tmdbId != null && !tmdbId.isEmpty()) {
                String body = httpGet("https://relations.yuna.moe/api/v2/ids?source=themoviedb&id=" + tmdbId);
                int mal = extractMalId(body);
                if (mal > 0) return mal;
            }
            if (imdbId != null && !imdbId.isEmpty()) {
                String body = httpGet("https://relations.yuna.moe/api/v2/ids?source=imdb&id=" + imdbId);
                int mal = extractMalId(body);
                if (mal > 0) return mal;
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    static int extractMalId(String body) {
        if (body == null || !body.trim().startsWith("{")) return 0;
        try {
            JSONObject obj = new JSONObject(body);
            int mal = obj.optInt("myanimelist", 0);
            if (mal > 0) return mal;
            return obj.optInt("mal", 0);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static SkipWindow queryAniSkip(int malId, int episode, int durationSec, long now) {
        try {
            StringBuilder url =
                    new StringBuilder("https://api.aniskip.com/v2/skip-times/")
                            .append(malId)
                            .append("/")
                            .append(episode)
                            .append("?types=op&types=ed&types=mixed-op&types=mixed-ed");
            if (durationSec > 60) {
                url.append("&episodeLength=").append(durationSec);
            }
            return parseAniSkipJson(httpGet(url.toString()), durationSec, now);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static SkipWindow parseAniSkipJson(String body, int durationSec, long now) {
        if (body == null || !body.trim().startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(body);
            if (!root.optBoolean("found", false)) return null;
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) return null;
            int introStartSec = 0;
            int introEndSec = 0;
            int outroLeadSec = 0;
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String type = item.optString("skipType", "").toLowerCase(Locale.ROOT);
                JSONObject interval = item.optJSONObject("interval");
                if (interval == null) continue;
                int start = (int) Math.round(interval.optDouble("startTime", 0));
                int end = (int) Math.round(interval.optDouble("endTime", 0));
                int epLen = durationSec > 60 ? durationSec : (int) Math.round(item.optDouble("episodeLength", 0));
                if (("op".equals(type) || "mixed-op".equals(type)) && end > start + 5 && end <= 900) {
                    if (introEndSec == 0) {
                        introStartSec = Math.max(0, start);
                        introEndSec = end;
                    }
                } else if (("ed".equals(type) || "mixed-ed".equals(type)) && epLen > 120 && start > epLen / 2 && start < epLen) {
                    int lead = epLen - start;
                    if (lead >= 15 && lead <= 360 && outroLeadSec == 0) {
                        outroLeadSec = lead;
                    }
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                return new SkipWindow(introStartSec, introEndSec, outroLeadSec, "AniSkip", now);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

}
