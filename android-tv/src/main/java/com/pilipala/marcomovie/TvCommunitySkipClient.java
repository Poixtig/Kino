package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.util.LruCache;
import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 5-layer intro/outro timestamp resolver:
 * 1. Embedded MKV/MP4 chapters (0ms local frame-accurate)
 * 2. TheIntroDB (v4 -> v3, TMDB ID)
 * 3. IntroDB.app (IMDb ID)
 * 4. AniSkip (MAL ID, 2-stage: with episodeLength then without episodeLength)
 * 5. Anime-Skip GraphQL (MAL ID, complements AniSkip for missing anime episodes)
 */
final class TvCommunitySkipClient {
    static final String PREF_FILE = "tv_community_skip";
    static final String KEY_ENABLED = "community_skip_enabled";
    private static final String TAG = "CommunitySkip";
    private static final String ANIME_SKIP_CLIENT_ID = "th2oogUKrgOf1J8w8i6x2027";
    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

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

        boolean hasBoth() {
            return introEndSec > 5 && outroLeadSec > 5;
        }
    }

    private static final LruCache<String, SkipWindow> CACHE = new LruCache<>(96);
    private static final LruCache<String, Integer> MAL_ID_CACHE = new LruCache<>(96);
    private static final LruCache<Integer, String> ANIME_SKIP_SHOW_CACHE = new LruCache<>(64);
    private static final long TTL_MS = 60L * 60L * 1000L;
    private static final long NEG_TTL_MS = 5L * 60L * 1000L;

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

    static SkipWindow resolveFromChapters(List<MoviePlayer.ChapterMark> chapters, int durationSec) {
        if (chapters == null || chapters.isEmpty()) return null;
        int introStartSec = 0;
        int introEndSec = 0;
        int outroLeadSec = 0;
        long now = System.currentTimeMillis();
        for (int i = 0; i < chapters.size(); i++) {
            MoviePlayer.ChapterMark ch = chapters.get(i);
            if (ch == null || ch.title.isEmpty()) continue;
            String norm = ch.title.toLowerCase(Locale.ROOT).trim();
            int len = ch.endSec - ch.startSec;
            boolean isIntro =
                    norm.equals("op")
                            || norm.startsWith("op ")
                            || norm.startsWith("op:")
                            || norm.contains("opening")
                            || norm.contains("intro")
                            || norm.contains("片头")
                            || norm.contains("片頭")
                            || norm.contains("オープニング")
                            || norm.equals("theme");
            boolean isOutro =
                    norm.equals("ed")
                            || norm.startsWith("ed ")
                            || norm.startsWith("ed:")
                            || norm.contains("ending")
                            || norm.contains("outro")
                            || norm.contains("credits")
                            || norm.contains("片尾")
                            || norm.contains("エンディング");
            if (isIntro
                    && introEndSec == 0
                    && ch.startSec <= 480
                    && len >= 20
                    && len <= 240
                    && (durationSec <= 0 || ch.endSec < durationSec - 60)) {
                introStartSec = ch.startSec;
                introEndSec = ch.endSec;
            } else if (isOutro
                    && outroLeadSec == 0
                    && durationSec > 180
                    && ch.startSec > durationSec / 2
                    && ch.startSec < durationSec - 5) {
                int lead = durationSec - ch.startSec;
                if (lead >= 15 && lead <= 360) {
                    outroLeadSec = lead;
                }
            }
        }
        if (introEndSec > 5 || outroLeadSec > 5) {
            return new SkipWindow(introStartSec, introEndSec, outroLeadSec, "内嵌章节", now);
        }
        return null;
    }

    static SkipWindow resolve(
            Context ctx,
            String title,
            String year,
            int seasonNumber,
            int episodeNumber,
            int durationSec) {
        return resolve(ctx, "", null, title, year, seasonNumber, episodeNumber, durationSec, null);
    }

    static SkipWindow resolve(
            Context ctx,
            Cms.Video item,
            String title,
            String year,
            int seasonNumber,
            int episodeNumber,
            int durationSec) {
        return resolve(ctx, "", item, title, year, seasonNumber, episodeNumber, durationSec, null);
    }

    static SkipWindow resolve(
            Context ctx,
            String siteKey,
            Cms.Video item,
            String title,
            String year,
            int seasonNumber,
            int episodeNumber,
            int durationSec,
            SkipWindow chapterHint) {
        if (ctx == null || !isEnabled(ctx) || title == null || title.trim().isEmpty()) {
            return chapterHint != null && chapterHint.valid() ? chapterHint : null;
        }
        if (chapterHint != null && chapterHint.hasBoth()) {
            return chapterHint;
        }
        if (episodeNumber <= 0) {
            return chapterHint != null && chapterHint.valid() ? chapterHint : null;
        }
        int season = Math.max(1, seasonNumber);
        String safeSiteKey = siteKey == null ? "" : siteKey.trim();
        String vidId = item != null && item.id != null ? item.id : "";
        SeriesScrapeStore.OverrideRecord ov =
                SeriesScrapeStore.load(ctx, safeSiteKey, vidId, title, year);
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
                SkipWindow merged = mergeWindows(chapterHint, cached.valid() ? cached : null, now);
                return merged != null && merged.valid() ? merged : null;
            }
        }
        try {
            String tmdbId = "";
            TvTmdbArtworkClient.ArtworkResult art = null;
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                art =
                        TvTmdbArtworkClient.resolveArtwork(
                                ctx, item, cleanTitle, effectiveYear, true, null);
            }
            if (ov != null
                    && "tmdb".equalsIgnoreCase(ov.metadataSource)
                    && ov.subjectId != null
                    && ov.subjectId.trim().matches("\\d+")) {
                tmdbId = ov.subjectId.trim();
            } else if (art != null && !art.tmdbId.isEmpty()) {
                tmdbId = art.tmdbId;
            }

            int querySeason =
                    (season == 1 && art != null && art.seasonNumber > 1)
                            ? art.seasonNumber
                            : season;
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

            SkipWindow win = chapterHint;
            String imdbId = "";
            if (!tmdbId.isEmpty() && (win == null || !win.hasBoth())) {
                // 2. TheIntroDB v4 -> v3
                SkipWindow tidb =
                        queryTheIntroDb(tmdbId, querySeason, queryEpisode, durationSec, now, "v4");
                if (tidb == null) {
                    tidb =
                            queryTheIntroDb(
                                    tmdbId, querySeason, queryEpisode, durationSec, now, "v3");
                }
                win = mergeWindows(win, tidb, now);

                // 3. IntroDB.app (merge missing intro or outro)
                if (win == null || !win.hasBoth()) {
                    imdbId = fetchTmdbImdbId(ctx, tmdbId);
                    if (!imdbId.isEmpty()) {
                        SkipWindow idb =
                                queryIntroDbApp(
                                        imdbId, querySeason, queryEpisode, durationSec, now);
                        win = mergeWindows(win, idb, now);
                    }
                }
            }

            // 4 & 5. Anime OP/ED multi-provider boost: AniSkip (2-stage) + Anime-Skip GraphQL
            if (win == null || !win.hasBoth()) {
                String searchName =
                        (art != null && !art.localizedWebLogoTitle.isEmpty())
                                ? art.localizedWebLogoTitle
                                : cleanTitle;
                int malId = resolveMalId(tmdbId, imdbId, searchName, effectiveYear);
                if (malId > 0) {
                    SkipWindow ani = queryAniSkip(malId, effectiveEpisode, durationSec, now);
                    if ((ani == null || !ani.valid()) && queryEpisode != effectiveEpisode) {
                        ani = queryAniSkip(malId, queryEpisode, durationSec, now);
                    }
                    win = mergeWindows(win, ani, now);

                    if (win == null || !win.hasBoth()) {
                        SkipWindow askip =
                                queryAnimeSkip(malId, effectiveEpisode, queryEpisode, durationSec, now);
                        win = mergeWindows(win, askip, now);
                    }
                }
                Log.i(
                        TAG,
                        "resolve title="
                                + cleanTitle
                                + " tmdb="
                                + tmdbId
                                + " mal="
                                + malId
                                + " s="
                                + querySeason
                                + " e="
                                + queryEpisode
                                + " absE="
                                + effectiveEpisode
                                + " hit="
                                + (win != null && win.valid() ? win.source : "none"));
            }

            if (win != null && win.valid()) {
                CACHE.put(cacheKey, win);
                return win;
            }
        } catch (Throwable ignored) {
        }
        CACHE.put(cacheKey, new SkipWindow(0, 0, 0, "", now));
        return chapterHint != null && chapterHint.valid() ? chapterHint : null;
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
                            + (bearer ? "" : ("?api_key=" + URLEncoder.encode(key, "UTF-8")));
            Request.Builder rb =
                    new Request.Builder()
                            .url(url)
                            .header("Accept", "application/json")
                            .header("User-Agent", "Kino-TV/1.0");
            if (bearer) rb.header("Authorization", "Bearer " + key);
            try (Response resp =
                    TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute()) {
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
        try {
            Request req =
                    new Request.Builder()
                            .url(urlStr)
                            .header("Accept", "application/json")
                            .header("User-Agent", "Kino-TV/1.0")
                            .build();
            try (Response resp =
                    TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(req).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) return null;
                return resp.body().string();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String httpPostJson(String urlStr, String jsonBody, String clientIdHeader) {
        try {
            Request.Builder rb =
                    new Request.Builder()
                            .url(urlStr)
                            .post(RequestBody.create(jsonBody, JSON_MEDIA))
                            .header("Accept", "application/json")
                            .header("User-Agent", "Kino-TV/1.0");
            if (clientIdHeader != null && !clientIdHeader.isEmpty()) {
                rb.header("X-Client-ID", clientIdHeader);
            }
            try (Response resp =
                    TvTmdbArtworkClient.getTmdbOkHttpClient().newCall(rb.build()).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) return null;
                return resp.body().string();
            }
        } catch (Throwable ignored) {
            return null;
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
            src =
                    primary.source.isEmpty()
                            ? secondary.source
                            : (primary.source + "+" + secondary.source);
        }
        return new SkipWindow(iStart, iEnd, oLead, src, now);
    }

    private static int resolveMalId(String tmdbId, String imdbId, String title, String year) {
        String cacheKey =
                (tmdbId != null && !tmdbId.isEmpty())
                        ? ("tmdb:" + tmdbId)
                        : ("title:" + (title == null ? "" : title.toLowerCase(Locale.ROOT)));
        Integer cached = MAL_ID_CACHE.get(cacheKey);
        if (cached != null && cached > 0) return cached;
        int mal = 0;
        try {
            // Tier 1: relations.yuna.moe (TMDB / IMDb -> MAL)
            if (tmdbId != null && !tmdbId.isEmpty()) {
                mal = extractMalId(httpGet("https://relations.yuna.moe/api/v2/ids?source=themoviedb&id=" + tmdbId));
            }
            if (mal <= 0 && imdbId != null && !imdbId.isEmpty()) {
                mal = extractMalId(httpGet("https://relations.yuna.moe/api/v2/ids?source=imdb&id=" + imdbId));
            }
            // Tier 2: AniList GraphQL search -> idMal
            if (mal <= 0 && title != null && !title.trim().isEmpty()) {
                mal = resolveMalIdViaAniList(title.trim());
            }
            // Tier 3: Jikan v4 anime search -> mal_id
            if (mal <= 0 && title != null && !title.trim().isEmpty()) {
                mal = resolveMalIdViaJikan(title.trim());
            }
        } catch (Throwable ignored) {
        }
        if (mal > 0) {
            MAL_ID_CACHE.put(cacheKey, mal);
        }
        return mal;
    }

    private static int resolveMalIdViaAniList(String title) {
        try {
            JSONObject vars = new JSONObject();
            vars.put("search", title);
            JSONObject payload = new JSONObject();
            payload.put("query", "query($search:String){Media(search:$search,type:ANIME){idMal}}");
            payload.put("variables", vars);
            String body = httpPostJson("https://graphql.anilist.co", payload.toString(), null);
            if (body == null || !body.trim().startsWith("{")) return 0;
            JSONObject data = new JSONObject(body).optJSONObject("data");
            JSONObject media = data != null ? data.optJSONObject("Media") : null;
            return media != null ? media.optInt("idMal", 0) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static int resolveMalIdViaJikan(String title) {
        try {
            String url =
                    "https://api.jikan.moe/v4/anime?q="
                            + URLEncoder.encode(title, "UTF-8")
                            + "&limit=3";
            String body = httpGet(url);
            if (body == null || !body.trim().startsWith("{")) return 0;
            JSONArray arr = new JSONObject(body).optJSONArray("data");
            if (arr == null || arr.length() == 0) return 0;
            JSONObject first = arr.optJSONObject(0);
            return first != null ? first.optInt("mal_id", 0) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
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
            String base =
                    "https://api.aniskip.com/v2/skip-times/"
                            + malId
                            + "/"
                            + episode
                            + "?types=op&types=ed&types=mixed-op&types=mixed-ed";
            // Stage 1: exact duration match (when duration is known)
            if (durationSec > 60) {
                SkipWindow exact =
                        parseAniSkipJson(httpGet(base + "&episodeLength=" + durationSec), durationSec, now);
                if (exact != null && exact.valid()) return exact;
            }
            // Stage 2: duration-agnostic fallback (handles Chinese rips with trimmed previews/recaps)
            return parseAniSkipJson(httpGet(base + "&episodeLength=0"), durationSec, now);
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
                int epLen =
                        durationSec > 60
                                ? durationSec
                                : (int) Math.round(item.optDouble("episodeLength", 0));
                if (("op".equals(type) || "mixed-op".equals(type))
                        && end > start + 5
                        && end <= 900
                        && (durationSec <= 60 || end < durationSec - 60)) {
                    if (introEndSec == 0) {
                        introStartSec = Math.max(0, start);
                        introEndSec = end;
                    }
                } else if (("ed".equals(type) || "mixed-ed".equals(type))
                        && epLen > 120
                        && start > epLen / 2
                        && start < epLen) {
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

    private static SkipWindow queryAnimeSkip(
            int malId, int absEpisode, int seasonEpisode, int durationSec, long now) {
        try {
            String showId = ANIME_SKIP_SHOW_CACHE.get(malId);
            if (showId == null) {
                JSONObject vars = new JSONObject();
                vars.put("malId", String.valueOf(malId));
                JSONObject payload = new JSONObject();
                payload.put(
                        "query",
                        "query($malId:String!){findShowsByExternalId(service:MAL,serviceId:$malId){id}}");
                payload.put("variables", vars);
                String body =
                        httpPostJson(
                                "https://api.anime-skip.com/graphql",
                                payload.toString(),
                                ANIME_SKIP_CLIENT_ID);
                if (body != null && body.trim().startsWith("{")) {
                    JSONObject data = new JSONObject(body).optJSONObject("data");
                    JSONArray shows =
                            data != null ? data.optJSONArray("findShowsByExternalId") : null;
                    if (shows != null && shows.length() > 0) {
                        JSONObject s0 = shows.optJSONObject(0);
                        showId = s0 != null ? s0.optString("id", "").trim() : "";
                    }
                }
                ANIME_SKIP_SHOW_CACHE.put(malId, showId == null ? "" : showId);
            }
            if (showId == null || showId.isEmpty()) return null;

            JSONObject epVars = new JSONObject();
            epVars.put("showId", showId);
            JSONObject epPayload = new JSONObject();
            epPayload.put(
                    "query",
                    "query($showId:ID!){findEpisodesByShowId(showId:$showId){number absoluteNumber timestamps{at type{name}}}}");
            epPayload.put("variables", epVars);
            String epBody =
                    httpPostJson(
                            "https://api.anime-skip.com/graphql",
                            epPayload.toString(),
                            ANIME_SKIP_CLIENT_ID);
            return parseAnimeSkipEpisodesJson(epBody, absEpisode, seasonEpisode, durationSec, now);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static SkipWindow parseAnimeSkipEpisodesJson(
            String body, int absEpisode, int seasonEpisode, int durationSec, long now) {
        if (body == null || !body.trim().startsWith("{")) return null;
        try {
            JSONObject data = new JSONObject(body).optJSONObject("data");
            JSONArray eps = data != null ? data.optJSONArray("findEpisodesByShowId") : null;
            if (eps == null || eps.length() == 0) return null;
            JSONObject matched = null;
            for (int i = 0; i < eps.length(); i++) {
                JSONObject ep = eps.optJSONObject(i);
                if (ep == null) continue;
                int absN = parseIntSafe(ep.optString("absoluteNumber", ""));
                int num = parseIntSafe(ep.optString("number", ""));
                if ((absN > 0 && absN == absEpisode) || (num > 0 && num == absEpisode)) {
                    matched = ep;
                    break;
                }
                if (matched == null && seasonEpisode > 0 && num == seasonEpisode) {
                    matched = ep;
                }
            }
            if (matched == null) return null;
            JSONArray ts = matched.optJSONArray("timestamps");
            if (ts == null || ts.length() == 0) return null;
            int introStartSec = 0;
            int introEndSec = 0;
            int outroLeadSec = 0;
            for (int i = 0; i < ts.length(); i++) {
                JSONObject t = ts.optJSONObject(i);
                if (t == null) continue;
                JSONObject typeObj = t.optJSONObject("type");
                String typeName =
                        typeObj != null
                                ? typeObj.optString("name", "").toLowerCase(Locale.ROOT)
                                : "";
                int at = (int) Math.round(t.optDouble("at", -1));
                if (at < 0) continue;
                int nextAt =
                        (i + 1 < ts.length() && ts.optJSONObject(i + 1) != null)
                                ? (int) Math.round(ts.optJSONObject(i + 1).optDouble("at", -1))
                                : durationSec;
                boolean isIntro =
                        typeName.contains("intro")
                                || typeName.contains("opening");
                boolean isOutro =
                        typeName.contains("credits")
                                || typeName.contains("ending")
                                || typeName.contains("outro");
                if (isIntro
                        && introEndSec == 0
                        && nextAt > at + 15
                        && nextAt <= 900
                        && (durationSec <= 60 || nextAt < durationSec - 60)) {
                    introStartSec = at;
                    introEndSec = nextAt;
                } else if (isOutro
                        && outroLeadSec == 0
                        && durationSec > 180
                        && at > durationSec / 2
                        && at < durationSec - 5) {
                    int lead = durationSec - at;
                    if (lead >= 15 && lead <= 360) {
                        outroLeadSec = lead;
                    }
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                return new SkipWindow(introStartSec, introEndSec, outroLeadSec, "Anime-Skip", now);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int parseIntSafe(String raw) {
        if (raw == null) return 0;
        String t = raw.trim();
        if (t.isEmpty()) return 0;
        try {
            return (int) Math.round(Double.parseDouble(t));
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
