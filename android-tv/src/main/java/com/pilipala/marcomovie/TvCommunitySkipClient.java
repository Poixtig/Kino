package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;
import android.util.LruCache;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Multi-source concurrent intro/outro timestamp resolver with duration verification:
 * 1. Embedded MKV/MP4 chapters (0ms local frame-accurate, high confidence)
 * 2. SkipDB (api.skipdb.tv, IMDb ID, duration-aware conservative shift)
 * 3. IntroDB.app (api.introdb.app, IMDb ID, confidence + recap)
 * 4. TheIntroDB (v4 preferred with TVDB/TMDB ID + duration_ms + details=true -> v3 fallback)
 * 5. AniSkip (MAL ID via ARM season-aware + yuna.moe + AniList + Jikan, duration checked)
 * 6. Anime-Skip GraphQL (MAL ID, complements AniSkip)
 * 7. Same-season neighbor fallback (medium confidence, manual prompt only)
 */
final class TvCommunitySkipClient {
    static final String PREF_FILE = "tv_community_skip";
    static final String KEY_ENABLED = "community_skip_enabled";
    private static final String TAG = "CommunitySkip";
    private static final String ANIME_SKIP_CLIENT_ID = "th2oogUKrgOf1J8w8i6x2027";
    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");

    static final int CONFIDENCE_REJECTED = 0;
    static final int CONFIDENCE_MEDIUM = 1;
    static final int CONFIDENCE_HIGH = 2;

    static final int DURATION_EXACT_TOLERANCE_SEC = 15;
    static final int DURATION_MAX_TOLERANCE_SEC = 90;

    static final class ExternalIds {
        final String imdbId;
        final String tvdbId;

        ExternalIds(String imdbId, String tvdbId) {
            this.imdbId = imdbId == null ? "" : imdbId.trim();
            this.tvdbId = tvdbId == null ? "" : tvdbId.trim();
        }
    }

    static final class SkipWindow {
        final int introStartSec;
        final int introEndSec;
        final int outroLeadSec;
        final String source;
        final long fetchedAtMs;
        final int confidence;
        final int referenceDurationSec;
        final boolean seasonNeighborFallback;
        final boolean durationRejected;
        final String checkedSources;

        SkipWindow(
                int introStartSec,
                int introEndSec,
                int outroLeadSec,
                String source,
                long fetchedAtMs) {
            this(
                    introStartSec,
                    introEndSec,
                    outroLeadSec,
                    source,
                    fetchedAtMs,
                    CONFIDENCE_HIGH,
                    0,
                    false,
                    false,
                    "");
        }

        SkipWindow(
                int introStartSec,
                int introEndSec,
                int outroLeadSec,
                String source,
                long fetchedAtMs,
                int confidence,
                int referenceDurationSec,
                boolean seasonNeighborFallback,
                boolean durationRejected,
                String checkedSources) {
            this.introStartSec = Math.max(0, introStartSec);
            this.introEndSec = Math.max(0, introEndSec);
            this.outroLeadSec = Math.max(0, outroLeadSec);
            this.source = source == null ? "" : source;
            this.fetchedAtMs = fetchedAtMs;
            this.confidence = confidence;
            this.referenceDurationSec = Math.max(0, referenceDurationSec);
            this.seasonNeighborFallback = seasonNeighborFallback;
            this.durationRejected = durationRejected;
            this.checkedSources = checkedSources == null ? "" : checkedSources;
        }

        boolean valid() {
            return !durationRejected
                    && confidence > CONFIDENCE_REJECTED
                    && (introEndSec > 5 || outroLeadSec > 5);
        }

        boolean hasBoth() {
            return valid() && introEndSec > 5 && outroLeadSec > 5;
        }

        boolean isManualPromptOnly() {
            return confidence == CONFIDENCE_MEDIUM || seasonNeighborFallback;
        }
    }

    private static final LruCache<String, SkipWindow> CACHE = new LruCache<>(96);
    private static final LruCache<String, SkipWindow> SEASON_REF_CACHE = new LruCache<>(64);
    private static final LruCache<String, ExternalIds> EXTERNAL_IDS_CACHE = new LruCache<>(96);
    private static final LruCache<String, Integer> MAL_ID_CACHE = new LruCache<>(96);
    private static final LruCache<Integer, String> ANIME_SKIP_SHOW_CACHE = new LruCache<>(64);
    private static final long TTL_MS = 60L * 60L * 1000L;
    private static final long NEG_TTL_MS = 5L * 60L * 1000L;
    private static final long PER_SOURCE_TIMEOUT_MS = 3500L;
    private static final long RACE_BUDGET_MS = 4200L;

    private static final ExecutorService SKIP_POOL =
            Executors.newFixedThreadPool(
                    4,
                    r -> {
                        Thread t = new Thread(r, "kino-skip-race");
                        t.setDaemon(true);
                        return t;
                    });

    private static volatile OkHttpClient skipHttpClient;

    private TvCommunitySkipClient() {}

    static void clearCache() {
        CACHE.evictAll();
        SEASON_REF_CACHE.evictAll();
    }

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

    static int evaluateDurationConfidence(
            int localDurSec, int refDurSec, boolean adjusted, boolean neighborFallback) {
        if (neighborFallback) return CONFIDENCE_MEDIUM;
        if (localDurSec > 60 && refDurSec > 60) {
            int diff = Math.abs(localDurSec - refDurSec);
            if (diff > DURATION_MAX_TOLERANCE_SEC) return CONFIDENCE_REJECTED;
            if (diff > DURATION_EXACT_TOLERANCE_SEC || adjusted) return CONFIDENCE_MEDIUM;
            return CONFIDENCE_HIGH;
        }
        return adjusted ? CONFIDENCE_MEDIUM : CONFIDENCE_HIGH;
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
                            || norm.contains("主题曲")
                            || norm.contains("主題曲")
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
                            || norm.contains("演职员")
                            || norm.contains("演職員")
                            || norm.contains("下集预告")
                            || norm.contains("下集預告")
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
            return new SkipWindow(
                    introStartSec,
                    introEndSec,
                    outroLeadSec,
                    "内嵌章节",
                    now,
                    CONFIDENCE_HIGH,
                    durationSec,
                    false,
                    false,
                    "内嵌章节");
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

    /**
     * Lightweight read-only probe for the detail screen badge (never blocks playback).
     */
    static SkipWindow peekOrProbeSeriesSupport(
            Context ctx,
            String siteKey,
            Cms.Video item,
            String title,
            String year,
            int seasonNumber,
            int episodeNumber) {
        if (ctx == null || !isEnabled(ctx) || title == null || title.trim().isEmpty()) return null;
        int ep = Math.max(1, episodeNumber);
        SkipWindow win = resolve(ctx, siteKey, item, title, year, Math.max(1, seasonNumber), ep, 0, null);
        return (win != null && win.valid()) ? win : null;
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
        int durBucket = durationSec > 60 ? (durationSec / 15) : 0;
        String cacheKey =
                cleanTitle.toLowerCase(Locale.ROOT)
                        + "|s"
                        + season
                        + "e"
                        + effectiveEpisode
                        + "|d"
                        + durBucket
                        + (ov != null && !ov.subjectId.isEmpty() ? ("|" + ov.subjectId) : "");
        long now = System.currentTimeMillis();
        SkipWindow cached = CACHE.get(cacheKey);
        if (cached != null) {
            long ttl = (cached.valid() || cached.durationRejected) ? TTL_MS : NEG_TTL_MS;
            if (now - cached.fetchedAtMs < ttl) {
                if (cached.durationRejected && (chapterHint == null || !chapterHint.valid())) {
                    return cached;
                }
                SkipWindow merged = mergeWindows(chapterHint, cached.valid() ? cached : null, now);
                if (merged != null && merged.valid()) return merged;
                return cached.checkedSources.isEmpty() ? null : cached;
            }
        }
        String checkedSummary = "SkipDB · IntroDB · TheIntroDB";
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

            final ExternalIds extIds =
                    !tmdbId.isEmpty() ? fetchTmdbExternalIds(ctx, tmdbId) : new ExternalIds("", "");
            final String imdbId = extIds.imdbId;
            final String tvdbId = extIds.tvdbId;
            final String finalTmdbId = tmdbId;
            final int fSeason = querySeason;
            final int fEpisode = queryEpisode;
            final int fAbsEpisode = effectiveEpisode;
            final String searchName =
                    (art != null && !art.localizedWebLogoTitle.isEmpty())
                            ? art.localizedWebLogoTitle
                            : cleanTitle;
            final String fYear = effectiveYear;

            // Concurrent multi-source race: SkipDB + IntroDB.app + TheIntroDB + Anime(AniSkip/Anime-Skip)
            Future<SkipWindow> skipDbFut =
                    !imdbId.isEmpty()
                            ? SKIP_POOL.submit(
                                    () -> querySkipDb(imdbId, fSeason, fEpisode, durationSec, now))
                            : null;
            Future<SkipWindow> introDbFut =
                    !imdbId.isEmpty()
                            ? SKIP_POOL.submit(
                                    () -> queryIntroDbApp(imdbId, fSeason, fEpisode, durationSec, now))
                            : null;
            Future<SkipWindow> theIntroDbFut =
                    (!finalTmdbId.isEmpty() || !tvdbId.isEmpty() || !imdbId.isEmpty())
                            ? SKIP_POOL.submit(
                                    () ->
                                            queryTheIntroDbBest(
                                                    finalTmdbId,
                                                    tvdbId,
                                                    imdbId,
                                                    fSeason,
                                                    fEpisode,
                                                    durationSec,
                                                    now))
                            : null;
            Future<SkipWindow> animeFut =
                    SKIP_POOL.submit(
                            () ->
                                    queryAnimeProviders(
                                            finalTmdbId,
                                            imdbId,
                                            searchName,
                                            fYear,
                                            fSeason,
                                            fAbsEpisode,
                                            fEpisode,
                                            durationSec,
                                            now));

            long deadline = System.currentTimeMillis() + RACE_BUDGET_MS;
            SkipWindow skipDbWin = awaitFuture(skipDbFut, deadline);
            SkipWindow introDbWin = awaitFuture(introDbFut, deadline);
            SkipWindow theIntroDbWin = awaitFuture(theIntroDbFut, deadline);
            SkipWindow animeWin = awaitFuture(animeFut, deadline);

            List<String> queriedNames = new ArrayList<>();
            if (skipDbFut != null) queriedNames.add("SkipDB");
            if (introDbFut != null) queriedNames.add("IntroDB");
            if (theIntroDbFut != null) queriedNames.add("TheIntroDB");
            queriedNames.add("AniSkip");
            queriedNames.add("Anime-Skip");
            checkedSummary = joinNames(queriedNames);

            boolean anyDurationRejected =
                    (skipDbWin != null && skipDbWin.durationRejected)
                            || (introDbWin != null && introDbWin.durationRejected)
                            || (theIntroDbWin != null && theIntroDbWin.durationRejected)
                            || (animeWin != null && animeWin.durationRejected);

            SkipWindow win = chapterHint;
            if (skipDbWin != null && skipDbWin.valid()) win = mergeWindows(win, skipDbWin, now);
            if (introDbWin != null && introDbWin.valid()) win = mergeWindows(win, introDbWin, now);
            if (theIntroDbWin != null && theIntroDbWin.valid()) {
                win = mergeWindows(win, theIntroDbWin, now);
            }
            if (animeWin != null && animeWin.valid()) win = mergeWindows(win, animeWin, now);

            String seasonRefKey =
                    (!finalTmdbId.isEmpty() ? ("tmdb:" + finalTmdbId) : cleanTitle.toLowerCase(Locale.ROOT))
                            + "|s"
                            + fSeason;

            if (win != null && win.valid()) {
                if (!win.seasonNeighborFallback && !win.source.contains("内嵌章节")) {
                    SEASON_REF_CACHE.put(seasonRefKey, win);
                }
                SkipWindow tagged =
                        new SkipWindow(
                                win.introStartSec,
                                win.introEndSec,
                                win.outroLeadSec,
                                win.source,
                                now,
                                win.confidence,
                                win.referenceDurationSec,
                                win.seasonNeighborFallback,
                                false,
                                checkedSummary);
                CACHE.put(cacheKey, tagged);
                Log.i(
                        TAG,
                        "resolve title="
                                + cleanTitle
                                + " tmdb="
                                + finalTmdbId
                                + " s="
                                + fSeason
                                + " e="
                                + fEpisode
                                + " dur="
                                + durationSec
                                + " conf="
                                + tagged.confidence
                                + " hit="
                                + tagged.source);
                return tagged;
            }

            if (anyDurationRejected) {
                SkipWindow rej =
                        new SkipWindow(
                                0,
                                0,
                                0,
                                "",
                                now,
                                CONFIDENCE_REJECTED,
                                0,
                                false,
                                true,
                                checkedSummary);
                CACHE.put(cacheKey, rej);
                Log.i(TAG, "resolve title=" + cleanTitle + " durationRejected=true");
                return rej;
            }

            // Same-season neighbor fallback (medium confidence -> manual prompt only)
            SkipWindow neighbor = SEASON_REF_CACHE.get(seasonRefKey);
            if (neighbor == null && fEpisode > 1 && !imdbId.isEmpty()) {
                SkipWindow ep1 = querySkipDb(imdbId, fSeason, 1, durationSec, now);
                if (ep1 == null || !ep1.valid()) {
                    ep1 = queryIntroDbApp(imdbId, fSeason, 1, durationSec, now);
                }
                if (ep1 != null && ep1.valid()) {
                    neighbor = ep1;
                    SEASON_REF_CACHE.put(seasonRefKey, ep1);
                }
            }
            if (neighbor != null && neighbor.valid()) {
                SkipWindow refWin =
                        new SkipWindow(
                                neighbor.introStartSec,
                                neighbor.introEndSec,
                                neighbor.outroLeadSec,
                                neighbor.source + " · 同季参考",
                                now,
                                CONFIDENCE_MEDIUM,
                                neighbor.referenceDurationSec,
                                true,
                                false,
                                checkedSummary);
                CACHE.put(cacheKey, refWin);
                return refWin;
            }
        } catch (Throwable ignored) {
        }
        SkipWindow miss =
                new SkipWindow(0, 0, 0, "", now, CONFIDENCE_REJECTED, 0, false, false, checkedSummary);
        CACHE.put(cacheKey, miss);
        return chapterHint != null && chapterHint.valid() ? chapterHint : miss;
    }

    private static SkipWindow awaitFuture(Future<SkipWindow> fut, long deadlineMs) {
        if (fut == null) return null;
        long rem = Math.max(50L, deadlineMs - System.currentTimeMillis());
        try {
            return fut.get(rem, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            fut.cancel(true);
            return null;
        }
    }

    private static String joinNames(List<String> names) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) sb.append(" · ");
            sb.append(names.get(i));
        }
        return sb.toString();
    }

    private static SkipWindow queryAnimeProviders(
            String tmdbId,
            String imdbId,
            String searchName,
            String year,
            int querySeason,
            int absEpisode,
            int seasonEpisode,
            int durationSec,
            long now) {
        int malId = resolveMalId(tmdbId, imdbId, searchName, year, querySeason);
        if (malId <= 0) return null;
        SkipWindow ani = queryAniSkip(malId, seasonEpisode, durationSec, now);
        if ((ani == null || !ani.valid()) && absEpisode != seasonEpisode) {
            ani = queryAniSkip(malId, absEpisode, durationSec, now);
        }
        if (ani != null && ani.hasBoth()) return ani;
        SkipWindow askip = queryAnimeSkip(malId, absEpisode, seasonEpisode, durationSec, now);
        return mergeWindows(ani, askip, now);
    }

    static SkipWindow parseSkipDbJson(String body, int durationSec, long now) {
        if (body == null || !body.trim().startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject segs = root.optJSONObject("segments");
            if (segs == null) return null;
            int introStartSec = 0;
            int introEndSec = 0;
            int outroLeadSec = 0;
            boolean adjusted = false;
            int refDurSec = 0;

            JSONObject recap = segs.optJSONObject("recap");
            int recapStart = -1;
            int recapEnd = -1;
            if (recap != null) {
                int rs = (int) (recap.optLong("start_ms", 0L) / 1000L);
                int re = (int) (recap.optLong("end_ms", 0L) / 1000L);
                if (re > rs + 5 && re <= 600) {
                    recapStart = Math.max(0, rs);
                    recapEnd = re;
                }
            }

            JSONObject intro = segs.optJSONObject("intro");
            if (intro != null) {
                long sMs = intro.optLong("start_ms", 0L);
                long eMs = intro.optLong("end_ms", 0L);
                if (eMs > 5_000L && eMs < 600_000L && eMs > sMs + 5_000L) {
                    introStartSec = (int) (Math.max(0L, sMs) / 1000L);
                    introEndSec = (int) (eMs / 1000L);
                    if (intro.optBoolean("adjusted", false)
                            || !"exact".equalsIgnoreCase(intro.optString("match", "exact"))) {
                        adjusted = true;
                    }
                }
            }
            // Merge adjacent recap + intro (gap <= 15s)
            if (introEndSec > 5 && recapEnd > 0 && introStartSec >= recapEnd && (introStartSec - recapEnd) <= 15) {
                introStartSec = recapStart;
            }

            JSONObject outro = segs.optJSONObject("outro");
            if (outro != null) {
                int startSec = (int) (outro.optLong("start_ms", 0L) / 1000L);
                int endSec = (int) (outro.optLong("end_ms", 0L) / 1000L);
                if (endSec > 180) refDurSec = endSec;
                int baseDur = refDurSec > 180 ? refDurSec : durationSec;
                if (baseDur > 180 && startSec > 120 && startSec < baseDur - 5) {
                    int lead = baseDur - startSec;
                    if (lead >= 10 && lead <= 600) {
                        outroLeadSec = lead;
                        if (outro.optBoolean("adjusted", false)
                                || !"exact".equalsIgnoreCase(outro.optString("match", "exact"))) {
                            adjusted = true;
                        }
                    }
                }
            }

            if (introEndSec > 5 || outroLeadSec > 5) {
                int conf = evaluateDurationConfidence(durationSec, refDurSec, adjusted, false);
                if (conf == CONFIDENCE_REJECTED) {
                    return new SkipWindow(0, 0, 0, "SkipDB", now, CONFIDENCE_REJECTED, refDurSec, false, true, "");
                }
                return new SkipWindow(
                        introStartSec,
                        introEndSec,
                        outroLeadSec,
                        "SkipDB",
                        now,
                        conf,
                        refDurSec,
                        false,
                        false,
                        "");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static SkipWindow querySkipDb(
            String imdbId, int season, int episode, int durationSec, long now) {
        try {
            StringBuilder url =
                    new StringBuilder("https://api.skipdb.tv/api/segments?imdb_id=")
                            .append(imdbId)
                            .append("&season=")
                            .append(season)
                            .append("&episode=")
                            .append(episode)
                            .append("&adjust=conservative");
            if (durationSec > 60) {
                url.append("&duration=").append(durationSec);
            }
            return parseSkipDbJson(httpGet(url.toString()), durationSec, now);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static SkipWindow queryTheIntroDbBest(
            String tmdbId,
            String tvdbId,
            String imdbId,
            int season,
            int episode,
            int durationSec,
            long now) {
        SkipWindow v4 =
                queryTheIntroDb(tmdbId, tvdbId, imdbId, season, episode, durationSec, now, "v4");
        if (v4 != null && (v4.valid() || v4.durationRejected)) return v4;
        return queryTheIntroDb(tmdbId, "", imdbId, season, episode, durationSec, now, "v3");
    }

    private static SkipWindow queryTheIntroDb(
            String tmdbId,
            String tvdbId,
            String imdbId,
            int season,
            int episode,
            int durationSec,
            long now,
            String apiVersion) {
        try {
            StringBuilder url =
                    new StringBuilder("https://api.theintrodb.org/")
                            .append(apiVersion)
                            .append("/media?");
            if ("v4".equals(apiVersion) && tvdbId != null && !tvdbId.isEmpty()) {
                url.append("tvdb_id=").append(tvdbId);
            } else if (tmdbId != null && !tmdbId.isEmpty()) {
                url.append("tmdb_id=").append(tmdbId);
            } else if (imdbId != null && !imdbId.isEmpty()) {
                url.append("imdb_id=").append(imdbId);
            } else {
                return null;
            }
            url.append("&season=").append(season).append("&episode=").append(episode);
            if ("v4".equals(apiVersion)) {
                url.append("&details=true");
                if (durationSec > 60) {
                    url.append("&duration_ms=").append((long) durationSec * 1000L);
                }
            }
            String body = httpGet(url.toString());
            return parseTheIntroDbJson(body, durationSec, now);
        } catch (Throwable ignored) {
        }
        return null;
    }

    static SkipWindow parseTheIntroDbJson(String body, int durationSec, long now) {
        if (body == null || !body.trim().startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(body);
            int introStartSec = 0;
            int introEndSec = 0;
            int outroLeadSec = 0;
            int refDurSec = 0;
            long groupDurMs = root.optLong("groupDurationMs", 0L);
            if (groupDurMs <= 0L) groupDurMs = root.optLong("group_duration_ms", 0L);
            if (groupDurMs > 60_000L) refDurSec = (int) (groupDurMs / 1000L);

            int recapStart = -1;
            int recapEnd = -1;
            JSONArray recaps = root.optJSONArray("recap");
            if (recaps != null && recaps.length() > 0) {
                JSONObject seg = recaps.optJSONObject(0);
                if (seg != null && !seg.isNull("end_ms")) {
                    int rs = (int) (Math.max(0L, seg.isNull("start_ms") ? 0L : seg.optLong("start_ms", 0L)) / 1000L);
                    int re = (int) (seg.optLong("end_ms", 0L) / 1000L);
                    if (re > rs + 5 && re <= 600) {
                        recapStart = rs;
                        recapEnd = re;
                    }
                }
            }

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
            if (introEndSec > 5 && recapEnd > 0 && introStartSec >= recapEnd && (introStartSec - recapEnd) <= 15) {
                introStartSec = recapStart;
            }

            JSONArray credits = root.optJSONArray("credits");
            int baseDur = refDurSec > 180 ? refDurSec : durationSec;
            if (credits != null && credits.length() > 0 && baseDur > 180) {
                JSONObject seg = credits.optJSONObject(0);
                if (seg != null && !seg.isNull("start_ms")) {
                    int startSec = (int) (seg.optLong("start_ms", 0L) / 1000L);
                    if (startSec > 120 && startSec < baseDur - 5) {
                        int lead = baseDur - startSec;
                        if (lead >= 10 && lead <= 600) {
                            outroLeadSec = lead;
                        }
                    }
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                int conf = evaluateDurationConfidence(durationSec, refDurSec, false, false);
                if (conf == CONFIDENCE_REJECTED) {
                    return new SkipWindow(0, 0, 0, "TheIntroDB", now, CONFIDENCE_REJECTED, refDurSec, false, true, "");
                }
                return new SkipWindow(
                        introStartSec,
                        introEndSec,
                        outroLeadSec,
                        "TheIntroDB",
                        now,
                        conf,
                        refDurSec,
                        false,
                        false,
                        "");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ExternalIds fetchTmdbExternalIds(Context ctx, String tmdbId) {
        ExternalIds cached = EXTERNAL_IDS_CACHE.get(tmdbId);
        if (cached != null) return cached;
        String imdb = "";
        String tvdb = "";
        try {
            String key = TvTmdbArtworkClient.getApiKey(ctx);
            if (key == null || key.isEmpty()) return new ExternalIds("", "");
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
            try (Response resp = getSkipHttpClient().newCall(rb.build()).execute()) {
                if (resp.isSuccessful() && resp.body() != null) {
                    JSONObject obj = new JSONObject(resp.body().string());
                    String rawImdb = obj.optString("imdb_id", "").trim();
                    if (rawImdb.startsWith("tt")) imdb = rawImdb;
                    long tvdbNum = obj.optLong("tvdb_id", 0L);
                    if (tvdbNum > 0L) tvdb = String.valueOf(tvdbNum);
                }
            }
        } catch (Throwable ignored) {
        }
        ExternalIds result = new ExternalIds(imdb, tvdb);
        if (!imdb.isEmpty() || !tvdb.isEmpty()) {
            EXTERNAL_IDS_CACHE.put(tmdbId, result);
        }
        return result;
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
            int refDurSec = 0;

            int recapStart = -1;
            int recapEnd = -1;
            JSONObject recap = root.optJSONObject("recap");
            if (recap != null && !root.optBoolean("no_recap", false)) {
                int rs = (int) Math.round(recap.optDouble("start_sec", 0.0));
                int re = (int) Math.round(recap.optDouble("end_sec", 0.0));
                if (re <= 0) {
                    re = (int) (recap.optLong("end_ms", 0L) / 1000L);
                    rs = (int) (recap.optLong("start_ms", 0L) / 1000L);
                }
                if (re > rs + 5 && re <= 600) {
                    recapStart = Math.max(0, rs);
                    recapEnd = re;
                }
            }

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
            if (introEndSec > 5 && recapEnd > 0 && introStartSec >= recapEnd && (introStartSec - recapEnd) <= 15) {
                introStartSec = recapStart;
            }

            JSONObject outro = root.optJSONObject("outro");
            if (outro != null && !root.optBoolean("no_outro", false)) {
                int startSec = (int) Math.round(outro.optDouble("start_sec", 0.0));
                int endSec = (int) Math.round(outro.optDouble("end_sec", 0.0));
                if (startSec <= 0) {
                    startSec = (int) (outro.optLong("start_ms", 0L) / 1000L);
                }
                if (endSec <= 0) {
                    endSec = (int) (outro.optLong("end_ms", 0L) / 1000L);
                }
                if (endSec > 180) refDurSec = endSec;
                int baseDur = refDurSec > 180 ? refDurSec : durationSec;
                if (baseDur > 180 && startSec > 120 && startSec < baseDur - 5) {
                    int lead = baseDur - startSec;
                    if (lead >= 10 && lead <= 600) outroLeadSec = lead;
                }
            }
            if (introEndSec > 5 || outroLeadSec > 5) {
                int conf = evaluateDurationConfidence(durationSec, refDurSec, false, false);
                if (conf == CONFIDENCE_REJECTED) {
                    return new SkipWindow(0, 0, 0, "IntroDB", now, CONFIDENCE_REJECTED, refDurSec, false, true, "");
                }
                return new SkipWindow(
                        introStartSec,
                        introEndSec,
                        outroLeadSec,
                        "IntroDB",
                        now,
                        conf,
                        refDurSec,
                        false,
                        false,
                        "");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static OkHttpClient getSkipHttpClient() {
        OkHttpClient c = skipHttpClient;
        if (c == null) {
            c =
                    TvTmdbArtworkClient.getTmdbOkHttpClient()
                            .newBuilder()
                            .connectTimeout(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            .readTimeout(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            .callTimeout(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                            .build();
            skipHttpClient = c;
        }
        return c;
    }

    private static String httpGet(String urlStr) {
        try {
            Request req =
                    new Request.Builder()
                            .url(urlStr)
                            .header("Accept", "application/json")
                            .header("User-Agent", "Kino-TV/1.0")
                            .build();
            try (Response resp = getSkipHttpClient().newCall(req).execute()) {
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
            try (Response resp = getSkipHttpClient().newCall(rb.build()).execute()) {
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
        if (primary == null || !primary.valid()) return (secondary != null && secondary.valid()) ? secondary : null;
        if (secondary == null || !secondary.valid()) return primary;
        int iStart = primary.introEndSec > 5 ? primary.introStartSec : secondary.introStartSec;
        int iEnd = primary.introEndSec > 5 ? primary.introEndSec : secondary.introEndSec;
        int oLead = primary.outroLeadSec > 5 ? primary.outroLeadSec : secondary.outroLeadSec;
        int conf = Math.min(primary.confidence, secondary.confidence);
        int refDur = primary.referenceDurationSec > 0 ? primary.referenceDurationSec : secondary.referenceDurationSec;
        String src = primary.source;
        if ((primary.introEndSec <= 5 && secondary.introEndSec > 5)
                || (primary.outroLeadSec <= 5 && secondary.outroLeadSec > 5)) {
            src =
                    primary.source.isEmpty()
                            ? secondary.source
                            : (primary.source + "+" + secondary.source);
        }
        return new SkipWindow(
                iStart,
                iEnd,
                oLead,
                src,
                now,
                conf,
                refDur,
                primary.seasonNeighborFallback && secondary.seasonNeighborFallback,
                false,
                !primary.checkedSources.isEmpty() ? primary.checkedSources : secondary.checkedSources);
    }

    private static int resolveMalId(
            String tmdbId, String imdbId, String title, String year, int seasonNumber) {
        String cacheKey =
                (tmdbId != null && !tmdbId.isEmpty())
                        ? ("tmdb:" + tmdbId + ":s" + Math.max(1, seasonNumber))
                        : ("title:" + (title == null ? "" : title.toLowerCase(Locale.ROOT)));
        Integer cached = MAL_ID_CACHE.get(cacheKey);
        if (cached != null && cached > 0) return cached;
        int mal = 0;
        try {
            // Tier 1: ARM (arm.haglund.dev) season-aware TMDB -> MAL mapping
            if (tmdbId != null && !tmdbId.isEmpty()) {
                mal =
                        extractMalIdFromArm(
                                httpGet("https://arm.haglund.dev/api/v2/themoviedb?id=" + tmdbId),
                                Math.max(1, seasonNumber));
            }
            // Tier 2: relations.yuna.moe (TMDB / IMDb -> MAL)
            if (mal <= 0 && tmdbId != null && !tmdbId.isEmpty()) {
                mal = extractMalId(httpGet("https://relations.yuna.moe/api/v2/ids?source=themoviedb&id=" + tmdbId));
            }
            if (mal <= 0 && imdbId != null && !imdbId.isEmpty()) {
                mal = extractMalId(httpGet("https://relations.yuna.moe/api/v2/ids?source=imdb&id=" + imdbId));
            }
            // Tier 3: AniList GraphQL search -> idMal
            if (mal <= 0 && title != null && !title.trim().isEmpty()) {
                mal = resolveMalIdViaAniList(title.trim());
            }
            // Tier 4: Jikan v4 anime search -> mal_id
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

    static int extractMalIdFromArm(String body, int targetSeason) {
        if (body == null || !body.trim().startsWith("[")) return 0;
        try {
            JSONArray arr = new JSONArray(body);
            int fallbackMal = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                int mal = item.optInt("myanimelist", 0);
                if (mal <= 0) continue;
                if (fallbackMal <= 0) fallbackMal = mal;
                int s = item.optInt("themoviedb-season", 0);
                if (s > 0 && s == targetSeason) {
                    return mal;
                }
            }
            return targetSeason <= 1 ? fallbackMal : 0;
        } catch (Throwable ignored) {
            return 0;
        }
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
            if (durationSec > 60) {
                SkipWindow exact =
                        parseAniSkipJson(httpGet(base + "&episodeLength=" + durationSec), durationSec, now);
                if (exact != null && (exact.valid() || exact.durationRejected)) return exact;
            }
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
            int refDurSec = 0;
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String type = item.optString("skipType", "").toLowerCase(Locale.ROOT);
                JSONObject interval = item.optJSONObject("interval");
                if (interval == null) continue;
                int start = (int) Math.round(interval.optDouble("startTime", 0));
                int end = (int) Math.round(interval.optDouble("endTime", 0));
                int itemEpLen = (int) Math.round(item.optDouble("episodeLength", 0));
                if (itemEpLen > 60 && refDurSec <= 0) refDurSec = itemEpLen;
                int epLen = itemEpLen > 120 ? itemEpLen : durationSec;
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
                int conf = evaluateDurationConfidence(durationSec, refDurSec, false, false);
                if (conf == CONFIDENCE_REJECTED) {
                    return new SkipWindow(0, 0, 0, "AniSkip", now, CONFIDENCE_REJECTED, refDurSec, false, true, "");
                }
                return new SkipWindow(
                        introStartSec,
                        introEndSec,
                        outroLeadSec,
                        "AniSkip",
                        now,
                        conf,
                        refDurSec,
                        false,
                        false,
                        "");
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
                return new SkipWindow(
                        introStartSec,
                        introEndSec,
                        outroLeadSec,
                        "Anime-Skip",
                        now,
                        CONFIDENCE_HIGH,
                        0,
                        false,
                        false,
                        "");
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
