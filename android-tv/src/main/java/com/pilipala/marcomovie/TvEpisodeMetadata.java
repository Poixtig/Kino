package com.pilipala.marcomovie;

import android.content.Context;

import com.pilipala.emby.EmbyAccounts;
import com.pilipala.emby.EmbyLibrary;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Descriptive media for one source episode. Never starts a playback session. */
final class TvEpisodeMetadata {
    final String title, overview, stillUrl, clipUrl;
    final List<String> frameUrls;
    final boolean temporarilyUnavailable;
    final String broadcastFacts;
    static final TvEpisodeMetadata EMPTY =
            new TvEpisodeMetadata("", "", "", "", Collections.<String>emptyList());
    private static final Pattern SPECIAL_ID =
            Pattern.compile(
                    "(?i)(?<![a-z0-9])S0+E0*([1-9][0-9]{0,3})(?![0-9a-z]|[-~至]\\s*(?:E)?[0-9])");
    private static final Pattern EPISODE_MARKER =
            Pattern.compile(
                    "(?i)(?:S[0-9]+E[0-9]+|(?:^|[^a-z0-9])EP?\\s*0*[1-9][0-9]*|第\\s*[一二两三四五六七八九十百零〇0-9]+\\s*[集话話]|^\\s*0*[1-9][0-9]{0,2}\\s*$)");
    private static final Pattern COMBINED =
            Pattern.compile("(?i)(?:E|第)\\s*[0-9]+\\s*(?:[-~～至/、+]\\s*(?:E|第)?|E)\\s*[0-9]+");
    private static final Pattern EMBY_ITEM = Pattern.compile("/Videos/([A-Za-z0-9_-]+)/stream$");
    private static final Pattern YEAR = Pattern.compile("(?:19|20)[0-9]{2}");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]{1,512}>");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("\\s+");
    private static final Pattern POSITIVE_ID = Pattern.compile("[1-9][0-9]{0,9}");
    private static final Pattern ISO_DATE = Pattern.compile("[0-9]{4}-[01][0-9]-[0-3][0-9]");
    private static final Pattern LOOKUP_NAME_BAD_CHARS = Pattern.compile(".*[/\\\\?#@=].*");
    private static final Pattern LOOKUP_NAME_MEDIA_EXT =
            Pattern.compile("(?i).*\\.(?:mkv|mp4|strm|m3u8|avi)$");
    private static final Pattern BOUND_TMDB_ID =
            Pattern.compile("(?i)(?:tmdb:(?:tv|movie):)?([1-9][0-9]{0,9})$");
    private static final Pattern TMDB_IMAGE_PATH =
            Pattern.compile("/[A-Za-z0-9_-]+\\.(?i:jpe?g|png|webp)");
    private static final Pattern TITLE_NORM_SEP = Pattern.compile("[\\s·:：_-]+");
    private static final Map<String, Timed> CACHE =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, Timed>(48, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Timed> eldest) {
                            return size() > 48;
                        }
                    });
    private static final SingleFlight<JSONObject> REQUESTS = new SingleFlight<>();

    private static final class Timed {
        final JSONObject value;
        final long expires;

        Timed(JSONObject value, long lifetime) {
            this.value = value;
            expires = (System.nanoTime() / 1_000_000L) + lifetime;
        }
    }

    private TvEpisodeMetadata(
            String title, String overview, String stillUrl, String clipUrl, List<String> frames) {
        this(title, overview, stillUrl, clipUrl, frames, false, "");
    }

    private TvEpisodeMetadata(
            String title,
            String overview,
            String stillUrl,
            String clipUrl,
            List<String> frames,
            boolean temporarilyUnavailable,
            String broadcastFacts) {
        this.broadcastFacts = broadcastFacts;
        this.temporarilyUnavailable = temporarilyUnavailable;
        this.title = title;
        this.overview = overview;
        this.stillUrl = stillUrl;
        this.clipUrl = clipUrl;
        frameUrls = Collections.unmodifiableList(frames);
    }

    static String text(JSONObject item, String field) {
        if (item == null || !(item.opt(field) instanceof String)) return "";
        String value = item.optString(field).trim();
        return "null".equalsIgnoreCase(value) ? "" : value;
    }

    private static String url(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        try {
            URI uri = URI.create(raw);
            if (uri.getHost() != null
                    && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme())
                            || "http".equalsIgnoreCase(uri.getScheme()))) return raw;
        } catch (IllegalArgumentException ignored) {
        }
        return "";
    }

    private static String synopsis(String raw) {
        String stripped =
                HTML_TAG.matcher(raw)
                        .replaceAll(" ")
                        .replace("&nbsp;", " ")
                        .replace("&amp;", "&");
        String cleaned = WHITESPACE_RUN.matcher(stripped).replaceAll(" ").trim();
        return cleaned.length() > 1600 ? cleaned.substring(0, 1600) : cleaned;
    }

    static TvEpisodeMetadata fromSource(Cms.Episode ep) {
        if (ep == null || ep.details == null) return EMPTY;
        JSONObject obj = ep.details;
        String still = url(text(obj, "still_url"));
        if (still.isEmpty()) still = url(text(obj, "thumb"));
        if (still.isEmpty()) still = url(text(obj, "image"));
        if (still.isEmpty()) still = url(text(obj, "pic"));
        List<String> frames = new ArrayList<>();
        JSONArray sequence = obj.optJSONArray("preview_frames");
        if (sequence == null) sequence = obj.optJSONArray("frame_urls");
        if (sequence != null) {
            for (int i = 0; i < Math.min(12, sequence.length()); i++) {
                String next = url(sequence.optString(i, ""));
                if (!next.isEmpty() && !frames.contains(next)) frames.add(next);
            }
        }
        // A source occasionally repeats its main-stream URL in the preview slot.
        String clip = url(text(obj, "preview_clip_url"));
        if (clip.equals(ep.url)) clip = "";
        String plot = text(obj, "overview");
        if (plot.isEmpty()) plot = text(obj, "summary");
        if (plot.isEmpty()) plot = text(obj, "description");
        if (plot.isEmpty()) plot = text(obj, "plot");
        return new TvEpisodeMetadata(text(obj, "title"), synopsis(plot), still, clip, frames)
                .withBroadcastFacts(obj, "air_date", "runtime");
    }

    TvEpisodeMetadata fill(String extraTitle, String extraOverview, String extraStill) {
        return new TvEpisodeMetadata(
                title.isEmpty() ? extraTitle : title,
                overview.isEmpty() ? synopsis(extraOverview) : overview,
                stillUrl.isEmpty() ? url(extraStill) : stillUrl,
                clipUrl,
                frameUrls,
                temporarilyUnavailable,
                broadcastFacts);
    }

    TvEpisodeMetadata withFallback(TvEpisodeMetadata other) {
        if (other == EMPTY) return this;
        TvEpisodeMetadata combined = fill(other.title, other.overview, other.stillUrl);
        return new TvEpisodeMetadata(
                combined.title,
                combined.overview,
                combined.stillUrl,
                clipUrl,
                frameUrls,
                temporarilyUnavailable
                        && (combined.overview.isEmpty() || combined.stillUrl.isEmpty()),
                broadcastFacts.isEmpty() ? other.broadcastFacts : broadcastFacts);
    }

    private boolean complete() {
        return !stillUrl.isEmpty() && !overview.isEmpty();
    }

    /** Season -1 is unresolved. It can only be inferred from a confirmed single-season work. */
    static int[] episodeNumbers(Cms.Episode ep, TvSeriesScraper.ScrapedEpisode scraped) {
        if (ep == null) return null;
        JSONObject obj = ep.details;
        int season = obj == null ? -1 : obj.optInt("season_number", -1);
        int number = obj == null ? -1 : obj.optInt("episode_number", -1);
        if (season < -1 || season > 999 || number > 9999 || number == 0) return null;
        String name = ep.name == null ? "" : ep.name.trim();
        if (COMBINED.matcher(name).find()) return null;
        if (scraped != null
                && (scraped.endEpisodeNumber > scraped.episodeNumber
                        || scraped.isVarietyPeriod
                        || !scraped.partTag.isEmpty())) return null;
        if (number > 0 && season >= 0) return new int[] {season, number};
        Matcher special = SPECIAL_ID.matcher(name);
        if (special.find()) return new int[] {0, Integer.parseInt(special.group(1))};
        if (scraped == null || scraped.isSpecial || TvSeriesScraper.isSpecialEpisode(name))
            return null;
        if (number < 1) {
            if (scraped.episodeNumber <= 0
                    || (!scraped.manualOverride && !EPISODE_MARKER.matcher(name).find()))
                return null;
            number = scraped.episodeNumber;
        }
        return new int[] {season >= 0 ? season : scraped.season, number};
    }

    /** Call on a bounded worker for a visible episode. */
    static TvEpisodeMetadata resolve(
            Context ctx,
            Cms.Site site,
            Cms.Video video,
            Cms.Episode ep,
            TvSeriesScraper.ScrapedEpisode scraped) {
        TvEpisodeMetadata source = fromSource(ep);
        TvEpisodeMetadata remembered = EMPTY;
        TvPublicEpisodeCache.Access access = null;
        if (ctx == null
                || site == null
                || video == null
                || ep == null
                || (!source.stillUrl.isEmpty() && !source.overview.isEmpty())
                || Thread.currentThread().isInterrupted()) return source;
        try {
            if (site.api != null && site.api.startsWith(EmbyLibrary.PREFIX)) {
                return emby(ctx, site, ep, source);
            }
            if (!(ctx instanceof MainActivity)) return source;
            MainActivity a = (MainActivity) ctx;
            if (!externalAllowed(
                    a.privateMode,
                    a.switchingPrivacy,
                    a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                    site)) return source;
            SeriesScrapeStore.OverrideRecord boundRec =
                    SeriesScrapeStore.load(
                            a,
                            site.key,
                            video.id,
                            video.title,
                            video.year);
            int[] identity = episodeNumbers(ep, scraped);
            if (identity == null) {
                if (isMovieItem(video, ep, boundRec) && TvTmdbArtworkClient.hasValidApiKey(a)) {
                    TvEpisodeMetadata movieMeta = fromTmdbMovie(a, source, video, ep, boundRec);
                    return movieMeta != null ? movieMeta : source;
                }
                return source;
            }
            List<String> names = lookupNames(video);
            if (names.isEmpty()
                    && extractBoundTmdbId(boundRec).isEmpty()
                    && video.tmdbSeriesId.isEmpty()
                    && video.tvmazeSeriesId.isEmpty()
                    && video.tvdbSeriesId.isEmpty()
                    && video.imdbSeriesId.isEmpty()) return source;
            boolean failed = false;
            access =
                    () ->
                            !Thread.currentThread().isInterrupted()
                                    && externalAllowed(
                                            a.privateMode,
                                            a.switchingPrivacy,
                                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                                            site);
            TvPublicEpisodeCache disk =
                    new TvPublicEpisodeCache(
                            a.getCacheDir(), access, video, names, identity[0], identity[1]);
            boolean tmdbEnabled = TvTmdbArtworkClient.hasValidApiKey(a);
            TvPublicEpisodeCache tmdbDisk =
                    tmdbEnabled
                                    && TvTmdbArtworkClient.getApiProxy(a).isEmpty()
                                    && TvTmdbArtworkClient.getImageProxy(a).isEmpty()
                            ? disk
                            : null;
            boolean hasManualTmdbBinding = !extractBoundTmdbId(boundRec).isEmpty();
            // Retrieve verified rows before a fresh search/cross-provider lookup can time out,
            // unless a manual TMDB override is bound (which must always take precedence over stale cache).
            if (!hasManualTmdbBinding) {
                TvEpisodeMetadata fresh =
                        source.withFallback(
                                disk.remembered(tmdbDisk != null, TvPublicEpisodeCache.FRESH));
                if (fresh.complete()) return access.allowed() ? fresh : fromSource(ep);
                remembered = disk.remembered(tmdbDisk != null, TvPublicEpisodeCache.RETAIN);
            }
            if (tmdbEnabled) {
                try {
                    source = fromTmdb(a, source, video, identity, names, tmdbDisk, boundRec);
                } catch (java.io.IOException failure) {
                    failed = true;
                }
            }
            if ((source.stillUrl.isEmpty() || source.overview.isEmpty())
                    && identity[0] != 0
                    && externalAllowed(
                            a.privateMode,
                            a.switchingPrivacy,
                            a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                            site)
                    && !Thread.currentThread().isInterrupted()) {
                try {
                    String bound = video.tmdbSeriesId == null ? "" : video.tmdbSeriesId;
                    if (!video.tvmazeSeriesId.isEmpty()) {
                        source =
                                TvEpisodeMaze.season(
                                        source,
                                        video.tvmazeSeriesId,
                                        identity[0],
                                        identity[1],
                                        "",
                                        disk);
                    } else if (!video.imdbSeriesId.isEmpty() || !video.tvdbSeriesId.isEmpty()) {
                        JSONObject ids =
                                new JSONObject()
                                        .put("id", bound)
                                        .put("imdb_id", video.imdbSeriesId)
                                        .put("tvdb_id", video.tvdbSeriesId);
                        source =
                                TvEpisodeMaze.resolveExternal(
                                        source, ids, bound, identity[0], identity[1], disk);
                    } else if (bound.isEmpty()) {
                        source =
                                TvEpisodeMaze.resolve(
                                        source, video, names, identity[0], identity[1], disk);
                    } else if (POSITIVE_ID.matcher(bound).matches()
                            && TvTmdbArtworkClient.hasValidApiKey(a)) {
                        JSONObject ids =
                                cached(
                                        "tmdb/external/"
                                                + TvTmdbArtworkClient.getApiBaseUrl(a)
                                                + "/"
                                                + bound,
                                        () ->
                                                TvTmdbArtworkClient.requestEpisodeMetadata(
                                                        a,
                                                        "/tv/" + bound + "/external_ids",
                                                        "zh-CN"));
                        if (ids == null) failed = true;
                        else
                            source =
                                    TvEpisodeMaze.resolveExternal(
                                            source, ids, bound, identity[0], identity[1], disk);
                    }
                } catch (java.io.IOException failure) {
                    failed = true;
                }
            }
            if (!externalAllowed(
                    a.privateMode,
                    a.switchingPrivacy,
                    a.prefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                    site)) return fromSource(ep);
            source = source.withFallback(remembered);
            return failed && (source.overview.isEmpty() || source.stillUrl.isEmpty())
                    ? source.failed()
                    : source;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unreachable) {
            return access != null && !access.allowed()
                    ? fromSource(ep)
                    : source.failed().withFallback(remembered);
        }
        return source;
    }

    private TvEpisodeMetadata failed() {
        return new TvEpisodeMetadata(
                title, overview, stillUrl, clipUrl, frameUrls, true, broadcastFacts);
    }

    TvEpisodeMetadata withBroadcastFacts(JSONObject row, String dateKey, String runtimeKey) {
        if (!broadcastFacts.isEmpty()) return this;
        String day = text(row, dateKey);
        String facts = ISO_DATE.matcher(day).matches() ? "首播 " + day : "";
        int minutes = row.optInt(runtimeKey, 0);
        if (minutes > 0 && minutes <= 600)
            facts += (facts.isEmpty() ? "" : " · ") + "片长 " + minutes + " 分钟";
        return withFacts(facts);
    }

    TvEpisodeMetadata withFacts(String facts) {
        if (facts.isEmpty() || !broadcastFacts.isEmpty()) return this;
        return new TvEpisodeMetadata(
                title, overview, stillUrl, clipUrl, frameUrls, temporarilyUnavailable, facts);
    }

    /**
     * External TMDB metadata lookups only send clean public title/year/TMDB-ID (never user tokens,
     * cookies, or private file paths). Allow all non-private sources (including netdisk, local
     * .py plugins, AList, WebDAV, and cookie-authenticated sites) unless privacy mode is active.
     */
    static boolean externalAllowed(
            boolean privateMode, boolean switching, boolean enabled, Cms.Site site) {
        if (privateMode || switching || !enabled || site == null) return false;
        String api = site.api == null ? "" : site.api.toLowerCase(Locale.ROOT);
        return !api.startsWith(EmbyLibrary.PREFIX);
    }

    static List<String> lookupNames(Cms.Video video) {
        List<String> names = new ArrayList<>();
        List<String> raw = new ArrayList<>();
        raw.add(video.title);
        raw.addAll(video.aliases);
        for (String entry : raw) {
            if (entry == null) continue;
            String name = entry.trim();
            if (name.length() < 2
                    || name.length() > 96
                    || LOOKUP_NAME_BAD_CHARS.matcher(name).matches()
                    || LOOKUP_NAME_MEDIA_EXT.matcher(name).matches()) continue;
            if (TvSeriesScraper.extractSeasonNumber(name) > 0)
                name = TvTmdbArtworkClient.stripSeasonQualifier(name);
            if (!names.contains(name)) names.add(name);
            if (names.size() == 3) break;
        }
        return names;
    }

    static String yearOf(String raw) {
        Matcher year = YEAR.matcher(raw == null ? "" : raw);
        return year.find() ? year.group() : "";
    }

    static String tmdbSearchPath(String name, int season, String year) throws Exception {
        String path = "/search/tv?query=" + URLEncoder.encode(name, "UTF-8");
        String y = yearOf(year);
        return y.isEmpty() ? path : path + (season > 1 ? "&year=" : "&first_air_date_year=") + y;
    }

    static String extractBoundTmdbId(SeriesScrapeStore.OverrideRecord bound) {
        if (bound == null || bound.subjectId == null) return "";
        String sid = bound.subjectId.trim();
        if (sid.isEmpty()) return "";
        if (POSITIVE_ID.matcher(sid).matches()) return sid;
        Matcher m = BOUND_TMDB_ID.matcher(sid);
        return m.find() ? m.group(1) : "";
    }

    static boolean isBoundMovie(SeriesScrapeStore.OverrideRecord bound) {
        if (bound == null || bound.subjectId == null) return false;
        return bound.subjectId.trim().toLowerCase(Locale.ROOT).startsWith("tmdb:movie:");
    }

    static boolean isBoundTv(SeriesScrapeStore.OverrideRecord bound) {
        if (bound == null || bound.subjectId == null) return false;
        return bound.subjectId.trim().toLowerCase(Locale.ROOT).startsWith("tmdb:tv:");
    }

    static boolean isMovieItem(
            Cms.Video video, Cms.Episode ep, SeriesScrapeStore.OverrideRecord bound) {
        if (video == null) return false;
        if (isBoundMovie(bound)) return true;
        if (isBoundTv(bound)) return false;
        return !ImmersivePoster.likelySeries(video);
    }

    static String exactMovie(JSONObject json, String title, String year) {
        JSONArray rows = json == null ? null : json.optJSONArray("results");
        if (rows == null || rows.length() == 0) return "";
        String query = norm(title);
        String requiredYear = yearOf(year);
        String exactFallback = "";
        String fuzzyFallback = "";
        for (int i = 0; i < Math.min(rows.length(), 10); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String id = row.optString("id");
            if (!POSITIVE_ID.matcher(id).matches()) continue;
            String n1 = norm(text(row, "title"));
            String n2 = norm(text(row, "original_title"));
            boolean yearMatch =
                    !requiredYear.isEmpty()
                            && text(row, "release_date").startsWith(requiredYear + "-");
            boolean titleMatch = query.equals(n1) || query.equals(n2);
            if (titleMatch) {
                if (!requiredYear.isEmpty()) {
                    if (yearMatch) return id;
                    if (exactFallback.isEmpty()) exactFallback = id;
                } else {
                    return id;
                }
            } else if (fuzzyFallback.isEmpty() && !query.isEmpty()) {
                boolean prefixOrContain =
                        (!n1.isEmpty() && (n1.contains(query) || query.contains(n1)))
                                || (!n2.isEmpty() && (n2.contains(query) || query.contains(n2)));
                if (prefixOrContain && (requiredYear.isEmpty() || yearMatch)) {
                    fuzzyFallback = id;
                }
            }
        }
        if (!exactFallback.isEmpty()) return exactFallback;
        return fuzzyFallback;
    }

    static TvEpisodeMetadata fromMovieJson(
            TvEpisodeMetadata source,
            JSONObject movie,
            String imageBase,
            String fallbackBackdrop,
            String fallbackSynopsis) {
        if (movie == null) return source;
        String mTitle = text(movie, "title");
        String tagline = text(movie, "tagline");
        String overview = text(movie, "overview");
        if (overview.isEmpty() && !tagline.isEmpty()) overview = tagline;
        if (overview.isEmpty() && fallbackSynopsis != null) overview = fallbackSynopsis.trim();

        String backdropPath = text(movie, "backdrop_path");
        String posterPath = text(movie, "poster_path");
        String still = "";
        if (TMDB_IMAGE_PATH.matcher(backdropPath).matches()) {
            still = imageBase + "/t/p/w780" + backdropPath;
        } else if (fallbackBackdrop != null && !fallbackBackdrop.trim().isEmpty()) {
            still = fallbackBackdrop.trim();
        } else if (TMDB_IMAGE_PATH.matcher(posterPath).matches()) {
            still = imageBase + "/t/p/w500" + posterPath;
        }

        String relDate = text(movie, "release_date");
        int runtime = movie.optInt("runtime", 0);
        StringBuilder facts = new StringBuilder();
        if (!relDate.isEmpty()) facts.append("上映 ").append(relDate);
        if (runtime > 0 && runtime < 600) {
            if (facts.length() > 0) facts.append(" · ");
            facts.append("片长 ").append(runtime).append(" 分钟");
        }
        if (!tagline.isEmpty() && !tagline.equals(overview) && !tagline.equals(mTitle)) {
            if (facts.length() > 0) facts.append(" · ");
            facts.append(tagline);
        }
        return source.fill(mTitle, overview, still).withFacts(facts.toString());
    }

    private static TvEpisodeMetadata fromTmdbMovie(
            Context ctx,
            TvEpisodeMetadata source,
            Cms.Video video,
            Cms.Episode ep,
            SeriesScrapeStore.OverrideRecord bound) {
        try {
            String id = isBoundMovie(bound) ? extractBoundTmdbId(bound) : "";
            if (id.isEmpty() && bound != null && !isBoundTv(bound)) {
                id = extractBoundTmdbId(bound);
            }
            List<String> names = lookupNames(video);
            if (bound != null
                    && bound.matchedTitle != null
                    && !bound.matchedTitle.trim().isEmpty()
                    && !names.contains(bound.matchedTitle.trim())) {
                names.add(0, bound.matchedTitle.trim());
            }
            if (id.isEmpty()) {
                for (String name : names) {
                    String y = yearOf(bound != null && !bound.year.isEmpty() ? bound.year : video.year);
                    String searchPath =
                            "/search/movie?query="
                                    + URLEncoder.encode(name, "UTF-8")
                                    + (y.isEmpty() ? "" : "&year=" + y);
                    JSONObject hits = tmdb(ctx, searchPath, "zh-CN");
                    id = exactMovie(hits, name, y);
                    if (id.isEmpty() && !y.isEmpty()) {
                        hits =
                                tmdb(
                                        ctx,
                                        "/search/movie?query=" + URLEncoder.encode(name, "UTF-8"),
                                        "zh-CN");
                        id = exactMovie(hits, name, "");
                    }
                    if (!id.isEmpty()) break;
                }
            }
            if (!POSITIVE_ID.matcher(id).matches()) {
                String fbTitle =
                        bound != null && !bound.matchedTitle.isEmpty()
                                ? bound.matchedTitle
                                : (video.title == null ? "" : video.title.trim());
                String fbStill =
                        bound != null && !bound.backdropUrl.isEmpty()
                                ? bound.backdropUrl
                                : (video.poster == null ? "" : video.poster.trim());
                String fbDesc =
                        bound != null && !bound.synopsis.isEmpty()
                                ? bound.synopsis
                                : (video.description == null ? "" : video.description.trim());
                return source.fill(fbTitle, fbDesc, fbStill);
            }
            String images = TvTmdbArtworkClient.getImageBaseUrl(ctx);
            String fbBackdrop = bound != null ? bound.backdropUrl : "";
            String fbSynopsis =
                    bound != null && !bound.synopsis.isEmpty()
                            ? bound.synopsis
                            : (video.description == null ? "" : video.description);
            String path = "/movie/" + id;
            TvEpisodeMetadata zh =
                    fromMovieJson(source, tmdb(ctx, path, "zh-CN"), images, fbBackdrop, "");
            if (!zh.overview.isEmpty() && !zh.stillUrl.isEmpty()) return zh;
            try {
                TvEpisodeMetadata tw =
                        fromMovieJson(EMPTY, tmdb(ctx, path, "zh-TW"), images, fbBackdrop, "");
                zh = zh.withFallback(tw);
            } catch (Exception ignored) {
            }
            if (!zh.overview.isEmpty() && !zh.stillUrl.isEmpty()) return zh;
            try {
                TvEpisodeMetadata enRaw =
                        fromMovieJson(EMPTY, tmdb(ctx, path, "en-US"), images, fbBackdrop, "");
                TvEpisodeMetadata en =
                        EMPTY.fill(
                                        enRaw.title,
                                        enRaw.overview.isEmpty() ? "" : "英文简介 · " + enRaw.overview,
                                        enRaw.stillUrl)
                                .withFacts(enRaw.broadcastFacts);
                zh = zh.withFallback(en);
            } catch (Exception ignored) {
            }
            if (zh.overview.isEmpty() && fbSynopsis != null && !fbSynopsis.trim().isEmpty()) {
                zh = zh.fill("", fbSynopsis.trim(), fbBackdrop);
            }
            return zh;
        } catch (Throwable ignored) {
            return source;
        }
    }

    private static TvEpisodeMetadata fromTmdb(
            Context ctx,
            TvEpisodeMetadata source,
            Cms.Video video,
            int[] identity,
            List<String> names,
            TvPublicEpisodeCache disk,
            SeriesScrapeStore.OverrideRecord bound)
            throws Exception {
        String id = !isBoundMovie(bound) ? extractBoundTmdbId(bound) : "";
        if (id.isEmpty() && video.tmdbSeriesId != null) {
            id = video.tmdbSeriesId.trim();
        }
        int seasonNumber = identity[0];
        if (id.isEmpty()) {
            List<String> tryNames = new ArrayList<>(names);
            if (bound != null
                    && bound.matchedTitle != null
                    && !bound.matchedTitle.trim().isEmpty()
                    && !tryNames.contains(bound.matchedTitle.trim())) {
                tryNames.add(0, bound.matchedTitle.trim());
            }
            for (String name : tryNames) {
                JSONObject hits =
                        tmdb(ctx, tmdbSearchPath(name, seasonNumber, video.year), "zh-CN");
                id = exactSeries(hits, name, seasonNumber > 1 ? "" : video.year);
                if (id.isEmpty() && !yearOf(video.year).isEmpty()) {
                    hits = tmdb(ctx, tmdbSearchPath(name, seasonNumber, ""), "zh-CN");
                    id = exactSeries(hits, name, "");
                }
                if (!id.isEmpty()) break;
            }
        }
        if (!POSITIVE_ID.matcher(id).matches()) return source;
        String showBackdrop = bound != null && bound.backdropUrl != null ? bound.backdropUrl.trim() : "";
        String images = TvTmdbArtworkClient.getImageBaseUrl(ctx);
        if (seasonNumber <= 0) {
            try {
                JSONObject series = tmdb(ctx, "/tv/" + id, "zh-CN");
                if (showBackdrop.isEmpty()) {
                    String bp = text(series, "backdrop_path");
                    if (TMDB_IMAGE_PATH.matcher(bp).matches()) {
                        showBackdrop = images + "/t/p/w780" + bp;
                    }
                }
            } catch (Exception ignored) {
            }
            if (seasonNumber < 0) seasonNumber = 1;
        }
        String path = "/tv/" + id + "/season/" + seasonNumber;
        TvEpisodeMetadata zhRow =
                fromSeason(EMPTY, tmdb(ctx, path, "zh-CN"), id, seasonNumber, identity[1], images);
        if (zhRow == EMPTY) return source;
        if (disk != null) disk.save("tmdb", "zh-CN", id, seasonNumber, zhRow);
        TvEpisodeMetadata zh = source.withFallback(zhRow);
        if (zh.overview.isEmpty() || zh.title.isEmpty()) {
            try {
                TvEpisodeMetadata twRow =
                        fromSeason(
                                EMPTY,
                                tmdb(ctx, path, "zh-TW"),
                                id,
                                seasonNumber,
                                identity[1],
                                images);
                if (twRow != EMPTY) zh = zh.withFallback(twRow);
            } catch (Exception ignored) {
            }
        }
        if (zh.overview.isEmpty()) {
            try {
                TvEpisodeMetadata raw =
                        fromSeason(
                                EMPTY,
                                tmdb(ctx, path, "en-US"),
                                id,
                                seasonNumber,
                                identity[1],
                                images);
                TvEpisodeMetadata en =
                        EMPTY.fill(
                                raw.title,
                                raw.overview.isEmpty() ? "" : "英文简介 · " + raw.overview,
                                raw.stillUrl);
                if (disk != null) disk.save("tmdb", "en-US", id, seasonNumber, en);
                zh = zh.withFallback(en);
            } catch (java.io.IOException unavailable) {
                zh = zh.failed();
            }
        }
        if (zh.stillUrl.isEmpty() && !showBackdrop.isEmpty()) {
            zh = zh.fill("", "", showBackdrop);
        }
        return zh;
    }

    private static TvEpisodeMetadata emby(
            Context ctx, Cms.Site site, Cms.Episode ep, TvEpisodeMetadata source) throws Exception {
        String playback = ep.url == null ? "" : ep.url;
        Matcher item = EMBY_ITEM.matcher(URI.create(playback).getPath());
        if (!item.find()) return source;
        EmbyLibrary library = EmbyAccounts.open(ctx, site.api);
        if (library.headersFor(playback).isEmpty()) return source;
        String id = item.group(1);
        JSONObject detail =
                cached("emby/" + library.accountId() + "/" + id, () -> library.detail(id));
        return fromEmbyDetail(source, id, detail);
    }

    static TvEpisodeMetadata fromEmbyDetail(
            TvEpisodeMetadata source, String id, JSONObject detail) {
        JSONArray list = detail == null ? null : detail.optJSONArray("list");
        JSONObject row = list == null ? null : list.optJSONObject(0);
        if (row == null || !id.equals(row.optString("vod_id"))) return source;
        String still = text(row, "vod_pic");
        // The common Emby library also emits a URL for items without a Primary image.
        if (still.contains("tag=#") || still.endsWith("tag=")) still = "";
        return source.fill(text(row, "vod_name"), text(row, "vod_content"), still);
    }

    static String norm(String title) {
        return TITLE_NORM_SEP.matcher(title.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    static String exactSeries(JSONObject json, String title, String year) {
        JSONArray rows = json == null ? null : json.optJSONArray("results");
        if (rows == null || rows.length() == 0) return "";
        String query = norm(title), found = "";
        Matcher y = YEAR.matcher(year == null ? "" : year);
        String requiredYear = y.find() ? y.group() : "";
        for (int i = 0; i < Math.min(rows.length(), 15); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null
                    || (!query.equals(norm(text(row, "name")))
                            && !query.equals(norm(text(row, "original_name"))))) continue;
            if (!requiredYear.isEmpty()
                    && !text(row, "first_air_date").startsWith(requiredYear + "-")) continue;
            String id = row.optString("id");
            if (!POSITIVE_ID.matcher(id).matches()) continue;
            if (found.isEmpty()) found = id;
            else if (!id.equals(found) && requiredYear.isEmpty()) return found;
        }
        return found;
    }

    static TvEpisodeMetadata fromSeason(
            TvEpisodeMetadata source,
            JSONObject season,
            String seriesId,
            int seasonNumber,
            int episodeNumber,
            String imageBase) {
        if (season == null || season.optInt("season_number", -1) != seasonNumber) return source;
        JSONArray eps = season.optJSONArray("episodes");
        if (eps == null) return source;
        JSONObject match = null;
        for (int i = 0; i < eps.length(); i++) {
            JSONObject row = eps.optJSONObject(i);
            if (row == null
                    || row.optInt("episode_number", -1) != episodeNumber
                    || row.optInt("season_number", -1) != seasonNumber) continue;
            if (row.has("show_id") && !seriesId.equals(row.optString("show_id"))) continue;
            if (match != null) return source;
            match = row;
        }
        if (match == null) return source;
        String path = text(match, "still_path");
        String still =
                TMDB_IMAGE_PATH.matcher(path).matches()
                        ? imageBase + "/t/p/w300" + path
                        : "";
        return source.fill(text(match, "name"), text(match, "overview"), still)
                .withBroadcastFacts(match, "air_date", "runtime");
    }

    private static JSONObject tmdb(Context ctx, String path, String language) throws Exception {
        JSONObject result =
                cached(
                        "tmdb/" + TvTmdbArtworkClient.getApiBaseUrl(ctx) + language + path,
                        () ->
                                compact(
                                        TvTmdbArtworkClient.requestEpisodeMetadata(
                                                ctx, path, language)));
        if (result == null) throw new java.io.IOException("episode metadata unavailable");
        return result;
    }

    /**
     * Discard credits, translations and cast portraits before retaining a season in a 32-bit TV.
     */
    static JSONObject compact(JSONObject json) throws Exception {
        if (json == null) return null;
        String listName = json.has("episodes") ? "episodes" : "results";
        JSONArray rows = json.optJSONArray(listName);
        JSONObject compact =
                new JSONObject(
                        json,
                        new String[] {
                            "id",
                            "title",
                            "original_title",
                            "tagline",
                            "overview",
                            "release_date",
                            "runtime",
                            "backdrop_path",
                            "poster_path",
                            "number_of_seasons",
                            "season_number",
                            "total_pages"
                        });
        if (rows == null) return compact;
        JSONArray items = new JSONArray();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            JSONObject keep =
                    new JSONObject(
                            row,
                            new String[] {
                                "id",
                                "show_id",
                                "season_number",
                                "episode_number",
                                "name",
                                "original_name",
                                "first_air_date",
                                "title",
                                "original_title",
                                "release_date",
                                "air_date",
                                "runtime",
                                "still_path"
                            });
            String plot = text(row, "overview");
            if (!plot.isEmpty()) keep.put("overview", synopsis(plot));
            items.put(keep);
        }
        return compact.put(listName, items);
    }

    static JSONObject cached(String key, Callable<JSONObject> fetch) throws Exception {
        Timed hit = CACHE.get(key);
        if (hit != null && hit.expires > (System.nanoTime() / 1_000_000L)) return hit.value;
        return REQUESTS.get(
                key,
                () -> {
                    Timed again = CACHE.get(key);
                    if (again != null && again.expires > (System.nanoTime() / 1_000_000L))
                        return again.value;
                    JSONObject value = fetch.call();
                    if (!Thread.currentThread().isInterrupted())
                        CACHE.put(key, new Timed(value, value == null ? 30_000L : 1_800_000L));
                    return value;
                });
    }
}
