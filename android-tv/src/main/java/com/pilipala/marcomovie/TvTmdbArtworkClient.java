package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Build;
import android.text.InputType;
import android.util.LruCache;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Tier-1 TMDB v3/v4 artwork & ClearLogo resolver.
 *
 * <p>Stores user-supplied TMDB API key and optional API/image proxy domains in its own {@code
 * tv_tmdb_artwork} SharedPreferences file (keeping {@link Prefs#KEYS} strictly untouched at 46
 * keys, with empty first-run defaults and zero hardcoded secrets). Delegates DNS-over-HTTPS
 * resolution to {@link Cms#resolveViaDoh(String)} and API 23 ISRG Root X1 trust to {@link
 * Cms#ensureApi23RootTrust()}.
 */
final class TvTmdbArtworkClient {
    private static final Pattern RX_EPISODE_COUNT_META = Pattern.compile(".*第\\s*\\d+\\s*[集话期].*");
    private static final Pattern RX_IMDB_TT = Pattern.compile("(?i)tt\\d{7,9}");
    private static final Pattern RX_DIGITS_ONLY = Pattern.compile("\\d+");
    private static final Pattern RX_YEAR_4 = Pattern.compile("\\d{4}");

    static final String PREF_FILE = "tv_tmdb_artwork";
    static final String KEY_API_KEY = "tmdb_api_key";
    static final String KEY_API_PROXY = "tmdb_api_proxy";
    static final String KEY_IMAGE_PROXY = "tmdb_image_proxy";

    static final String DEFAULT_API_BASE = "https://api.themoviedb.org";
    static final String DEFAULT_IMAGE_BASE = "https://image.tmdb.org";
    private static final long CACHE_TTL_MS = 30L * 60L * 1000L;
    private static final long NEGATIVE_TTL_MS = 5L * 60L * 1000L;

    static final class SeasonSpan {
        final int seasonNumber;
        final int episodeCount;
        final String airYear;
        final double voteAverage;
        final String name;

        SeasonSpan(int seasonNumber, int episodeCount, String airYear, double voteAverage) {
            this(seasonNumber, episodeCount, airYear, voteAverage, "");
        }

        SeasonSpan(int seasonNumber, int episodeCount, String airYear, double voteAverage, String name) {
            this.seasonNumber = Math.max(0, seasonNumber);
            this.episodeCount = Math.max(0, episodeCount);
            this.airYear = airYear == null ? "" : airYear.trim();
            this.voteAverage = voteAverage > 0.0 ? voteAverage : 0.0;
            this.name = name == null ? "" : name.trim();
        }
    }

    static final class MergedSeasonPlan {
        final int tmdbSeason;
        final int episodeOffset;
        final boolean isSplitHalf;

        MergedSeasonPlan(int tmdbSeason, int episodeOffset, boolean isSplitHalf) {
            this.tmdbSeason = Math.max(1, tmdbSeason);
            this.episodeOffset = Math.max(0, episodeOffset);
            this.isSplitHalf = isSplitHalf;
        }
    }

    static final class ArtworkResult {
        final String tmdbId;
        final String mediaType;
        final String backdropUrl;
        final String backdropOriginalUrl;
        final String logoUrl;
        final String localizedWebLogoTitle;
        final boolean simplifiedLogo;
        final int width;
        final int height;
        final long fetchedAtMs;
        final int seasonNumber;
        final String seasonYear;
        final double seasonVoteAverage;
        final int seasonEpisodeCount;
        final String seasonPosterUrl;
        final List<SeasonSpan> seasonSpans;

        ArtworkResult(
                String tmdbId,
                String mediaType,
                String backdropUrl,
                String backdropOriginalUrl,
                String logoUrl,
                String localizedWebLogoTitle,
                boolean simplifiedLogo,
                int width,
                int height,
                long fetchedAtMs) {
            this(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOriginalUrl,
                    logoUrl,
                    localizedWebLogoTitle,
                    simplifiedLogo,
                    width,
                    height,
                    fetchedAtMs,
                    0,
                    "",
                    0.0,
                    0,
                    "",
                    java.util.Collections.emptyList());
        }

        ArtworkResult(
                String tmdbId,
                String mediaType,
                String backdropUrl,
                String backdropOriginalUrl,
                String logoUrl,
                String localizedWebLogoTitle,
                boolean simplifiedLogo,
                int width,
                int height,
                long fetchedAtMs,
                int seasonNumber,
                String seasonYear,
                double seasonVoteAverage,
                int seasonEpisodeCount,
                String seasonPosterUrl,
                List<SeasonSpan> seasonSpans) {
            this.tmdbId = tmdbId == null ? "" : tmdbId;
            this.mediaType = mediaType == null ? "" : mediaType;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.backdropOriginalUrl = backdropOriginalUrl == null ? "" : backdropOriginalUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.localizedWebLogoTitle = localizedWebLogoTitle;
            this.simplifiedLogo = simplifiedLogo;
            this.width = width;
            this.height = height;
            this.fetchedAtMs = fetchedAtMs;
            this.seasonNumber = Math.max(0, seasonNumber);
            this.seasonYear = seasonYear == null ? "" : seasonYear.trim();
            this.seasonVoteAverage = seasonVoteAverage > 0.0 ? seasonVoteAverage : 0.0;
            this.seasonEpisodeCount = Math.max(0, seasonEpisodeCount);
            this.seasonPosterUrl = seasonPosterUrl == null ? "" : seasonPosterUrl.trim();
            this.seasonSpans = seasonSpans == null
                    ? java.util.Collections.emptyList()
                    : java.util.Collections.unmodifiableList(new ArrayList<>(seasonSpans));
        }

        boolean hasBackdrop() {
            return !backdropUrl.isEmpty();
        }

        boolean hasLogo() {
            return !logoUrl.isEmpty();
        }

        boolean hasAnyArtwork() {
            return hasBackdrop() || hasLogo();
        }

        ArtworkResult withLogo(String url, boolean simplified) {
            return new ArtworkResult(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOriginalUrl,
                    url,
                    localizedWebLogoTitle,
                    simplified,
                    width,
                    height,
                    fetchedAtMs,
                    seasonNumber,
                    seasonYear,
                    seasonVoteAverage,
                    seasonEpisodeCount,
                    seasonPosterUrl,
                    seasonSpans);
        }
    }

    private static final LruCache<String, ArtworkResult> ARTWORK_CACHE = new LruCache<>(128);
    private static final LruCache<String, Map<Integer, String>> SEASON_EP_TITLES_CACHE =
            new LruCache<>(96);
    private static final LruCache<ArtworkResult, ArtworkResult> LOCALIZED_LOGOS =
            new LruCache<>(128);
    private static final SingleFlight<ArtworkResult> LOCALE_FLIGHT = new SingleFlight<>();
    private static final ConcurrentHashMap<String, Long> NEGATIVE_CACHE_UNTIL =
            new ConcurrentHashMap<>();
    private static final SingleFlight<FetchOutcome> IN_FLIGHT = new SingleFlight<>();
    static final ConcurrentHashMap<String, InetAddress> GOOD_HOST_IP =
            new ConcurrentHashMap<>();
    static final ConcurrentHashMap<String, InetAddress> LAST_HOST_IP =
            new ConcurrentHashMap<>();
    static final ConcurrentHashMap<String, Long> BAD_HOST_IP_UNTIL =
            new ConcurrentHashMap<>();
    static final long BAD_IP_TTL_MS = 10L * 60L * 1000L;
    static volatile String lastProbeError = "";
    private static volatile okhttp3.OkHttpClient tmdbOkClient;

    static okhttp3.OkHttpClient getTmdbOkHttpClient() {
        okhttp3.OkHttpClient existing = tmdbOkClient;
        if (existing != null) return existing;
        synchronized (TvTmdbArtworkClient.class) {
            if (tmdbOkClient != null) return tmdbOkClient;
            Cms.ensureApi23RootTrust();
            okhttp3.Dns dohDns =
                    hostname -> {
                        if (shouldUseDohForHost(hostname)) {
                            List<InetAddress> doh = Cms.resolveViaDoh(hostname);
                            if (doh != null && !doh.isEmpty()) {
                                List<InetAddress> ordered = new ArrayList<>();
                                Set<String> seen = new LinkedHashSet<>();
                                String lower = hostname.toLowerCase(Locale.ROOT);
                                long now = System.currentTimeMillis();
                                InetAddress good = GOOD_HOST_IP.get(lower);
                                if (good != null
                                        && !TvTmdbHttpSupport.isBadIp(lower, good, now)
                                        && seen.add(good.getHostAddress())) {
                                    ordered.add(good);
                                }
                                for (InetAddress ip : doh) {
                                    if (ip != null
                                            && !TvTmdbHttpSupport.isBadIp(lower, ip, now)
                                            && seen.add(ip.getHostAddress())) {
                                        ordered.add(ip);
                                    }
                                }
                                if (ordered.isEmpty()) {
                                    ordered.addAll(doh);
                                }
                                return ordered;
                            }
                        }
                        return okhttp3.Dns.SYSTEM.lookup(hostname);
                    };
            final java.util.concurrent.atomic.AtomicInteger okSeq =
                    new java.util.concurrent.atomic.AtomicInteger(1);
            java.util.concurrent.ThreadPoolExecutor okExec =
                    new java.util.concurrent.ThreadPoolExecutor(
                            0,
                            16,
                            30L,
                            java.util.concurrent.TimeUnit.SECONDS,
                            new java.util.concurrent.SynchronousQueue<Runnable>(),
                            r -> {
                                Thread t = new Thread(r, "tmdb-okhttp-" + okSeq.getAndIncrement());
                                t.setDaemon(true);
                                return t;
                            });
            okhttp3.Dispatcher dispatcher = new okhttp3.Dispatcher(okExec);
            dispatcher.setMaxRequests(16);
            dispatcher.setMaxRequestsPerHost(8);
            okhttp3.OkHttpClient.Builder b =
                    new okhttp3.OkHttpClient.Builder()
                            .dispatcher(dispatcher)
                            .dns(dohDns)
                            .connectTimeout(3200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .readTimeout(4200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .writeTimeout(3200, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .retryOnConnectionFailure(true)
                            .connectionPool(
                                    new okhttp3.ConnectionPool(
                                            6, 3, java.util.concurrent.TimeUnit.MINUTES));
            if (Build.VERSION.SDK_INT < 24) {
                try {
                    SSLSocketFactory compat = Cms.buildCompositeIsrgSocketFactory();
                    if (compat != null) {
                        javax.net.ssl.TrustManagerFactory tmf =
                                javax.net.ssl.TrustManagerFactory.getInstance(
                                        javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
                        tmf.init((java.security.KeyStore) null);
                        for (javax.net.ssl.TrustManager tm : tmf.getTrustManagers()) {
                            if (tm instanceof javax.net.ssl.X509TrustManager) {
                                b.sslSocketFactory(compat, (javax.net.ssl.X509TrustManager) tm);
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            tmdbOkClient = b.build();
            return tmdbOkClient;
        }
    }

    static String getLastProbeError() {
        return lastProbeError == null ? "" : lastProbeError;
    }

    private TvTmdbArtworkClient() {}

    static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
    }

    static String getApiKey(Context ctx) {
        if (ctx == null) return "";
        String direct = prefs(ctx).getString(KEY_API_KEY, "").trim();
        if (direct.length() >= 16) return direct;
        String legacy = TmdbArtwork.readStoredCredential(ctx);
        return legacy.length() >= 16 ? legacy : direct;
    }

    static boolean hasValidApiKey(Context ctx) {
        return getApiKey(ctx).length() >= 16;
    }

    static String getApiProxy(Context ctx) {
        if (ctx == null) return "";
        return normalizeProxyBase(prefs(ctx).getString(KEY_API_PROXY, ""));
    }

    static String getImageProxy(Context ctx) {
        if (ctx == null) return "";
        return normalizeProxyBase(prefs(ctx).getString(KEY_IMAGE_PROXY, ""));
    }

    static String getApiBaseUrl(Context ctx) {
        String proxy = getApiProxy(ctx);
        return proxy.isEmpty() ? DEFAULT_API_BASE : proxy;
    }

    static String getImageBaseUrl(Context ctx) {
        String proxy = getImageProxy(ctx);
        return proxy.isEmpty() ? DEFAULT_IMAGE_BASE : proxy;
    }

    static String normalizeProxyBase(String raw) {
        return KinoSeriesMetadataExtractor.normalizeProxyBase(raw);
    }

    static void saveConfig(Context ctx, String apiKey, String apiProxy, String imageProxy) {
        if (ctx == null) return;
        String cleanKey = apiKey == null ? "" : apiKey.trim();
        String cleanApiProxy = normalizeProxyBase(apiProxy);
        String cleanImgProxy = normalizeProxyBase(imageProxy);
        prefs(ctx)
                .edit()
                .putString(KEY_API_KEY, cleanKey)
                .putString(KEY_API_PROXY, cleanApiProxy)
                .putString(KEY_IMAGE_PROXY, cleanImgProxy)
                .apply();
        clearCache();
    }

    static void clearCache() {
        ARTWORK_CACHE.evictAll();
        SEASON_EP_TITLES_CACHE.evictAll();
        LOCALIZED_LOGOS.evictAll();
        NEGATIVE_CACHE_UNTIL.clear();
        GOOD_HOST_IP.clear();
        LAST_HOST_IP.clear();
        BAD_HOST_IP_UNTIL.clear();
        ImmersivePoster.clearBundleCache();
        ImmersivePoster.clearArtworkCaches();
    }

    static String statusSummary(Context ctx) {
        if (ctx == null || !hasValidApiKey(ctx)) {
            return "未配置 Key（可选：配置后直出官方剧照与透明艺术字 ClearLogo，内置 DoH 防污染）";
        }
        String key = getApiKey(ctx);
        String masked =
                key.length() > 8
                        ? key.substring(0, 4) + "****" + key.substring(key.length() - 4)
                        : "已配置";
        String apiProxy = getApiProxy(ctx);
        String imgProxy = getImageProxy(ctx);
        if (!apiProxy.isEmpty() || !imgProxy.isEmpty()) {
            return "已启用（Key: " + masked + " · 已配置反代域名）";
        }
        return "已启用（Key: " + masked + " · 直连 + DoH 防污染）";
    }

    static String rewriteImageUrl(Context ctx, String urlStr) {
        if (urlStr == null || urlStr.trim().isEmpty()) return "";
        String trimmed = urlStr.trim();
        if (ctx == null) return trimmed;
        String proxy = getImageProxy(ctx);
        if (proxy.isEmpty()) return trimmed;
        if (trimmed.startsWith(DEFAULT_IMAGE_BASE + "/")) {
            return proxy + trimmed.substring(DEFAULT_IMAGE_BASE.length());
        }
        return trimmed;
    }

    static final class ApiJsonResponse {
        final int statusCode;
        final String body;
        final boolean transientFailure;
        final boolean interrupted;

        ApiJsonResponse(int statusCode, String body, boolean transientFailure) {
            this(statusCode, body, transientFailure, false);
        }

        ApiJsonResponse(
                int statusCode, String body, boolean transientFailure, boolean interrupted) {
            this.statusCode = statusCode;
            this.body = body;
            this.transientFailure = transientFailure;
            this.interrupted = interrupted;
        }

        boolean isSuccessJson() {
            return !transientFailure && statusCode >= 200 && statusCode < 300 && body != null;
        }

        boolean isDefinitiveNotFound() {
            return !transientFailure && statusCode == 404;
        }
    }

    private static final class FetchOutcome {
        final ArtworkResult result;
        final boolean definitiveEmpty;
        final boolean interrupted;

        FetchOutcome(ArtworkResult result, boolean definitiveEmpty, boolean interrupted) {
            this.result = result;
            this.definitiveEmpty = definitiveEmpty;
            this.interrupted = interrupted;
        }
    }

    static ArtworkResult resolveArtwork(
            Context ctx, String cleanTitle, String cleanYear, boolean likelyTvSeries) {
        return resolveArtwork(ctx, cleanTitle, cleanYear, likelyTvSeries, null);
    }

    static final int KIND_UNKNOWN = 0;
    static final int KIND_MOVIE = 1;
    static final int KIND_TV = 2;

    static final int ANIM_UNKNOWN = 0;
    static final int ANIM_PREFER = 1;
    static final int ANIM_AVOID = -1;

    static final class SourceHints {
        final String areaCode;
        final int explicitKind; // KIND_UNKNOWN / KIND_MOVIE / KIND_TV
        final int seasonNumber;
        final int episodeCount;
        final int animationPreference; // ANIM_UNKNOWN / ANIM_PREFER / ANIM_AVOID

        SourceHints(String areaCode, int explicitKind) {
            this(areaCode, explicitKind, 0, 0, ANIM_UNKNOWN);
        }

        SourceHints(String areaCode, int explicitKind, int seasonNumber) {
            this(areaCode, explicitKind, seasonNumber, 0, ANIM_UNKNOWN);
        }

        SourceHints(String areaCode, int explicitKind, int seasonNumber, int episodeCount) {
            this(areaCode, explicitKind, seasonNumber, episodeCount, ANIM_UNKNOWN);
        }

        SourceHints(
                String areaCode,
                int explicitKind,
                int seasonNumber,
                int episodeCount,
                int animationPreference) {
            this.areaCode = areaCode == null ? "" : areaCode.trim().toUpperCase(Locale.ROOT);
            this.explicitKind = explicitKind;
            this.seasonNumber = Math.max(0, seasonNumber);
            this.episodeCount = Math.max(0, episodeCount);
            this.animationPreference = animationPreference;
        }
    }

    static String normalizeAreaToIso(String area, String genre) {
        return KinoSeriesMetadataExtractor.normalizeAreaToIso(area, genre);
    }

    static SourceHints extractSourceHints(Cms.Video item, boolean likelyTvSeries) {
        if (item == null) return new SourceHints("", KIND_UNKNOWN);
        String areaCode = normalizeAreaToIso(item.area, item.genre);
        int epCount = 0;
        if (item.lines != null) {
            for (Cms.Line line : item.lines) {
                if (line != null && line.episodes != null && line.episodes.size() > epCount) {
                    epCount = line.episodes.size();
                }
            }
        }
        String metaText = ((item.genre == null ? "" : item.genre)
                + " " + (item.tag == null ? "" : item.tag)
                + " " + (item.remarks == null ? "" : item.remarks)
                + " " + (item.title == null ? "" : item.title))
                .toLowerCase(Locale.ROOT);
        int inferredSeason = TvSeriesScraper.inferVideoSeasonNumber(item);
        boolean mentionsMovie =
                metaText.contains("电影") || metaText.contains("剧场版") || metaText.contains("大电影")
                        || metaText.contains("影院版") || metaText.contains("movie")
                        || metaText.contains("film") || metaText.contains("正片");
        boolean mentionsTv =
                metaText.contains("电视剧") || metaText.contains("连续剧") || metaText.contains("剧集")
                        || metaText.contains("日剧") || metaText.contains("韩剧") || metaText.contains("美剧")
                        || metaText.contains("国产剧") || metaText.contains("英剧") || metaText.contains("泰剧")
                        || metaText.contains("港剧") || metaText.contains("台剧") || metaText.contains("番剧")
                        || metaText.contains("综艺") || metaText.contains("更新至") || metaText.contains("全集")
                        || RX_EPISODE_COUNT_META.matcher(metaText).matches();
        int kind = KIND_UNKNOWN;
        if (epCount > 1 || inferredSeason > 0) {
            kind = KIND_TV;
        } else if (mentionsMovie && !mentionsTv) {
            kind = KIND_MOVIE;
        } else if (mentionsTv && !mentionsMovie) {
            kind = KIND_TV;
        } else if (epCount == 1 && !likelyTvSeries) {
            kind = KIND_MOVIE;
        }
        boolean mentionsAnimation =
                metaText.contains("动漫") || metaText.contains("动画") || metaText.contains("番剧")
                        || metaText.contains("日漫") || metaText.contains("国漫")
                        || metaText.contains("美漫") || metaText.contains("韩漫")
                        || metaText.contains("ova") || metaText.contains("oad")
                        || metaText.contains("anime") || metaText.contains("animation")
                        || metaText.contains("cartoon");
        boolean mentionsLiveAction =
                metaText.contains("真人") || metaText.contains("日剧") || metaText.contains("韩剧")
                        || metaText.contains("美剧") || metaText.contains("国产剧")
                        || metaText.contains("陆剧") || metaText.contains("英剧")
                        || metaText.contains("泰剧") || metaText.contains("港剧")
                        || metaText.contains("台剧") || metaText.contains("电视剧")
                        || metaText.contains("连续剧") || metaText.contains("live action")
                        || metaText.contains("live-action");
        int animPref = ANIM_UNKNOWN;
        if (mentionsAnimation && !mentionsLiveAction) {
            animPref = ANIM_PREFER;
        } else if (mentionsLiveAction && !mentionsAnimation) {
            animPref = ANIM_AVOID;
        }
        return new SourceHints(areaCode, kind, Math.max(0, inferredSeason), epCount, animPref);
    }

    static ArtworkResult resolveArtwork(
            Context ctx,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        return resolveArtwork(ctx, null, cleanTitle, cleanYear, likelyTvSeries, altTitles);
    }

    static ArtworkResult resolveArtwork(
            Context ctx,
            Cms.Video item,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        if (ctx == null || !hasValidApiKey(ctx)) return null;
        SourceHints hints = extractSourceHints(item, likelyTvSeries);
        String rawTitle = (item != null && item.title != null && !item.title.trim().isEmpty())
                ? item.title : cleanTitle;
        TvSeriesScraper.ParsedScrapeQuery parsedRaw = TvSeriesScraper.parseScrapeQuery(rawTitle);
        TvSeriesScraper.ParsedScrapeQuery parsedClean =
                rawTitle != null && rawTitle.equals(cleanTitle)
                        ? parsedRaw
                        : TvSeriesScraper.parseScrapeQuery(cleanTitle);
        int inferredSeason =
                hints.seasonNumber > 0
                        ? hints.seasonNumber
                        : (parsedClean.seasonNumber > 0
                                ? parsedClean.seasonNumber
                                : parsedRaw.seasonNumber);
        String embeddedTmdbId = !parsedRaw.embeddedTmdbId.isEmpty()
                ? parsedRaw.embeddedTmdbId : parsedClean.embeddedTmdbId;
        String embeddedImdbId = !parsedRaw.embeddedImdbId.isEmpty()
                ? parsedRaw.embeddedImdbId : parsedClean.embeddedImdbId;
        if (embeddedTmdbId.isEmpty() && embeddedImdbId.isEmpty()
                && item != null && item.lines != null && !item.lines.isEmpty()) {
            Cms.Line firstLine = item.lines.get(0);
            if (firstLine != null && firstLine.name != null) {
                embeddedTmdbId = TvSeriesScraper.extractEmbeddedTmdbId(firstLine.name);
                embeddedImdbId = TvSeriesScraper.extractEmbeddedImdbId(firstLine.name);
            }
        }
        // Direct embedded-ID fast path (zero fuzzy-search drift when filename/folder carries ID)
        if (!embeddedTmdbId.isEmpty()) {
            boolean preferTv = hints.explicitKind == KIND_TV
                    || (hints.explicitKind != KIND_MOVIE && likelyTvSeries);
            ArtworkResult direct = resolveArtworkById(
                    ctx, preferTv ? "tv" : "movie", embeddedTmdbId, cleanTitle, inferredSeason);
            if (direct == null && hints.explicitKind == KIND_UNKNOWN) {
                direct = resolveArtworkById(
                        ctx, preferTv ? "movie" : "tv", embeddedTmdbId, cleanTitle, inferredSeason);
            }
            if (direct != null) {
                return preferSimplifiedLogo(
                        direct,
                        cleanTitle,
                        TvPublicLogoGallery::findSimplifiedLogoById,
                        TvClearLogoResolver::probeSimplifiedLogo);
            }
        } else if (!embeddedImdbId.isEmpty()) {
            ArtworkResult byImdb = resolveArtworkByImdbId(
                    ctx, embeddedImdbId, likelyTvSeries, hints.explicitKind, cleanTitle, inferredSeason);
            if (byImdb != null) {
                return preferSimplifiedLogo(
                        byImdb,
                        cleanTitle,
                        TvPublicLogoGallery::findSimplifiedLogoById,
                        TvClearLogoResolver::probeSimplifiedLogo);
            }
        }
        List<String> mergedAlts = altTitles;
        String bilingualAlt = !parsedRaw.altTitle.isEmpty()
                ? parsedRaw.altTitle : parsedClean.altTitle;
        if (!bilingualAlt.isEmpty()) {
            List<String> combined = new ArrayList<>();
            if (altTitles != null) combined.addAll(altTitles);
            combined.add(bilingualAlt);
            mergedAlts = combined;
        }
        boolean longRunning =
                hints.episodeCount >= 45 || isLongRunningTitle(cleanTitle);
        ArtworkResult metadata =
                resolveMetadataWithConfig(
                        getApiKey(ctx),
                        getApiBaseUrl(ctx),
                        getImageBaseUrl(ctx),
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        mergedAlts,
                        hints.areaCode,
                        hints.explicitKind,
                        inferredSeason,
                        longRunning,
                        hints.animationPreference);
        return preferSimplifiedLogo(
                metadata,
                cleanTitle,
                TvPublicLogoGallery::findSimplifiedLogoById,
                TvClearLogoResolver::probeSimplifiedLogo);
    }

    static ArtworkResult resolveArtworkByImdbId(
            Context ctx,
            String imdbId,
            boolean likelyTvSeries,
            int explicitKind,
            String displayedTitle,
            int targetSeason) {
        if (ctx == null || imdbId == null || !RX_IMDB_TT.matcher(imdbId.trim()).matches()) return null;
        String apiKey = getApiKey(ctx);
        if (apiKey.length() < 16) return null;
        String cleanApiBase = normalizeProxyBase(getApiBaseUrl(ctx));
        String apiBase = cleanApiBase.isEmpty() ? DEFAULT_API_BASE : cleanApiBase;
        boolean bearer = isBearerToken(apiKey);
        try {
            String url =
                    apiBase
                            + "/3/find/"
                            + imdbId.trim().toLowerCase(Locale.ROOT)
                            + "?external_source=imdb_id&language=zh-CN"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse res = httpGetApiJsonDetailed(url, bearer ? apiKey : "", 2200, 2800);
            if (res == null || !res.isSuccessJson() || res.body == null || !res.body.trim().startsWith("{")) {
                return null;
            }
            JSONObject root = new JSONObject(res.body);
            JSONArray tvArr = root.optJSONArray("tv_results");
            JSONArray mvArr = root.optJSONArray("movie_results");
            boolean preferTv = explicitKind == KIND_TV
                    || (explicitKind != KIND_MOVIE && likelyTvSeries);
            JSONArray first = preferTv ? tvArr : mvArr;
            String firstType = preferTv ? "tv" : "movie";
            JSONArray second = preferTv ? mvArr : tvArr;
            String secondType = preferTv ? "movie" : "tv";
            if (first != null && first.length() > 0) {
                long id = first.optJSONObject(0) != null ? first.optJSONObject(0).optLong("id", 0L) : 0L;
                if (id > 0L) {
                    return resolveArtworkById(ctx, firstType, String.valueOf(id), displayedTitle, targetSeason);
                }
            }
            if (explicitKind == KIND_UNKNOWN && second != null && second.length() > 0) {
                long id = second.optJSONObject(0) != null ? second.optJSONObject(0).optLong("id", 0L) : 0L;
                if (id > 0L) {
                    return resolveArtworkById(ctx, secondType, String.valueOf(id), displayedTitle, targetSeason);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    interface SimplifiedLogoProbe {
        String find(String title);
    }

    interface GalleryLogoProbe {
        String find(String mediaType, String tmdbId);
    }

    static ArtworkResult preferSimplifiedLogo(
            ArtworkResult metadata, String displayTitle, SimplifiedLogoProbe probe) {
        return preferSimplifiedLogo(metadata, displayTitle, (kind, id) -> "", probe);
    }

    static ArtworkResult preferSimplifiedLogo(
            ArtworkResult metadata,
            String displayTitle,
            GalleryLogoProbe gallery,
            SimplifiedLogoProbe web) {
        if (metadata == null || metadata.simplifiedLogo) return metadata;
        ArtworkResult cached = LOCALIZED_LOGOS.get(metadata);
        if (cached != null) return cached;
        String query =
                metadata.localizedWebLogoTitle.isEmpty()
                        ? displayTitle
                        : metadata.localizedWebLogoTitle;
        try {
            return LOCALE_FLIGHT.get(
                    metadata.mediaType
                            + "#"
                            + metadata.tmdbId
                            + "#"
                            + query
                            + "#"
                            + metadata.logoUrl,
                    () -> {
                        ArtworkResult done = LOCALIZED_LOGOS.get(metadata);
                        if (done != null) return done;
                        String replacement = gallery.find(metadata.mediaType, metadata.tmdbId);
                        if (isCallerCancelled(RequestScope.current())) return null;
                        boolean galleryUnavailable = replacement == null;
                        if (galleryUnavailable || replacement.isEmpty()) {
                            try {
                                replacement = web.find(query);
                            } catch (RuntimeException unavailable) {
                                replacement = null;
                            }
                        }
                        if (isCallerCancelled(RequestScope.current())) return null;
                        boolean noReplacement = replacement == null || replacement.isEmpty();
                        if (galleryUnavailable && noReplacement) {
                            // A temporary outage cannot make an English or regionless logo the
                            // persisted selection. Keep the backdrop and allow the next lookup.
                            return metadata.hasLogo() ? metadata.withLogo("", false) : metadata;
                        }
                        if (replacement == null) return metadata;
                        ArtworkResult selected =
                                noReplacement ? metadata : metadata.withLogo(replacement, true);
                        LOCALIZED_LOGOS.put(metadata, selected);
                        return selected;
                    });
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception unavailable) {
            return metadata.hasLogo() ? metadata.withLogo("", false) : metadata;
        }
    }

    /**
     * Fetches TMDB backdrop, season poster, and ClearLogo directly from a verified TMDB ID
     * (e.g., after manual scrape selection), guaranteeing 100% single-ID binding with zero
     * title-search drift.
     */
    static ArtworkResult resolveArtworkById(
            Context ctx,
            String mediaType,
            String tmdbId,
            String displayedTitle,
            int targetSeason) {
        if (ctx == null || tmdbId == null || tmdbId.trim().isEmpty()) return null;
        String apiKey = getApiKey(ctx);
        if (apiKey.length() < 16) return null;
        String cleanType = "movie".equalsIgnoreCase(mediaType) ? "movie" : "tv";
        String cleanId = tmdbId.trim();
        if (!RX_DIGITS_ONLY.matcher(cleanId).matches()) return null;
        String cleanApiBase = normalizeProxyBase(getApiBaseUrl(ctx));
        String apiBase = cleanApiBase.isEmpty() ? DEFAULT_API_BASE : cleanApiBase;
        String cleanImageBase = normalizeProxyBase(getImageBaseUrl(ctx));
        String imageBase = cleanImageBase.isEmpty() ? DEFAULT_IMAGE_BASE : cleanImageBase;
        boolean bearer = isBearerToken(apiKey);
        try {
            String detailUrl =
                    apiBase
                            + "/3/"
                            + cleanType
                            + "/"
                            + cleanId
                            + "?language=zh-CN&append_to_response=images,translations"
                            + "&include_image_language=zh,en,null,cn,ja"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse detailRes =
                    httpGetApiJsonDetailed(detailUrl, bearer ? apiKey : "", 2400, 3200);
            if (detailRes == null
                    || !detailRes.isSuccessJson()
                    || !hasValidTmdbDetailJson(detailRes.body)) {
                return null;
            }
            ArtworkResult parsed =
                    parseTmdbDetailsJson(
                            cleanId,
                            cleanType,
                            detailRes.body,
                            imageBase,
                            displayedTitle == null ? "" : displayedTitle.trim(),
                            displayedTitle == null ? "" : displayedTitle.trim(),
                            Math.max(0, targetSeason));
            return parsed != null && parsed.hasAnyArtwork() ? parsed : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static ArtworkResult resolveArtworkWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries) {
        return resolveArtworkWithConfig(
                rawApiKey, rawApiBase, rawImageBase, cleanTitle, cleanYear, likelyTvSeries, null);
    }

    static ArtworkResult resolveArtworkWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        ArtworkResult result =
                resolveMetadataWithConfig(
                        rawApiKey,
                        rawApiBase,
                        rawImageBase,
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        altTitles);
        return result != null && result.hasAnyArtwork() ? result : null;
    }

    static ArtworkResult resolveMetadataWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles) {
        return resolveMetadataWithConfig(
                rawApiKey, rawApiBase, rawImageBase, cleanTitle, cleanYear, likelyTvSeries, altTitles, "", KIND_UNKNOWN);
    }

    static ArtworkResult resolveMetadataWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles,
            String areaCode,
            int explicitKind) {
        return resolveMetadataWithConfig(
                rawApiKey,
                rawApiBase,
                rawImageBase,
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                altTitles,
                areaCode,
                explicitKind,
                TvSeriesScraper.parseScrapeQuery(cleanTitle).seasonNumber);
    }

    static ArtworkResult resolveMetadataWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles,
            String areaCode,
            int explicitKind,
            int targetSeason) {
        return resolveMetadataWithConfig(
                rawApiKey,
                rawApiBase,
                rawImageBase,
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                altTitles,
                areaCode,
                explicitKind,
                targetSeason,
                isLongRunningTitle(cleanTitle));
    }

    static ArtworkResult resolveMetadataWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles,
            String areaCode,
            int explicitKind,
            int targetSeason,
            boolean longRunningHint) {
        return resolveMetadataWithConfig(
                rawApiKey,
                rawApiBase,
                rawImageBase,
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                altTitles,
                areaCode,
                explicitKind,
                targetSeason,
                longRunningHint,
                ANIM_UNKNOWN);
    }

    static ArtworkResult resolveMetadataWithConfig(
            String rawApiKey,
            String rawApiBase,
            String rawImageBase,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            List<String> altTitles,
            String areaCode,
            int explicitKind,
            int targetSeason,
            boolean longRunningHint,
            int animationPreference) {
        final String apiKey = rawApiKey == null ? "" : rawApiKey.trim();
        if (apiKey.length() < 16) return null;
        if (cleanTitle == null || cleanTitle.trim().isEmpty()) return null;
        String cleanApiBase = normalizeProxyBase(rawApiBase);
        final String apiBase = cleanApiBase.isEmpty() ? DEFAULT_API_BASE : cleanApiBase;
        String cleanImageBase = normalizeProxyBase(rawImageBase);
        final String imageBase = cleanImageBase.isEmpty() ? DEFAULT_IMAGE_BASE : cleanImageBase;
        final String title = cleanTitle.trim();
        final String year = cleanYear == null ? "" : cleanYear.trim();
        final String normArea = areaCode == null ? "" : areaCode.trim().toUpperCase(Locale.ROOT);
        final int safeSeason = Math.max(0, targetSeason);
        final List<String> sanitizedAlts = sanitizeAltTitles(title, altTitles);
        final String altSig = sanitizedAlts.isEmpty() ? "" : ("#" + sanitizedAlts.get(0));
        final String hintSig = (explicitKind != KIND_UNKNOWN ? ("#k" + explicitKind) : "")
                + (!normArea.isEmpty() ? ("#a" + normArea) : "")
                + (safeSeason > 0 ? ("#s" + safeSeason) : "")
                + (longRunningHint ? "#lr" : "")
                + (animationPreference != ANIM_UNKNOWN ? ("#an" + animationPreference) : "");
        final String cacheKey =
                (title + "#" + year + "#" + (likelyTvSeries ? "tv" : "mv") + hintSig + altSig)
                        .toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        ArtworkResult cached = ARTWORK_CACHE.get(cacheKey);
        if (isFresh(cached, now)) {
            return cached;
        }
        Long negUntil = NEGATIVE_CACHE_UNTIL.get(cacheKey);
        if (negUntil != null && negUntil > now) {
            return null;
        }
        final RequestScope callerScope = RequestScope.current();
        if (isCallerCancelled(callerScope)) {
            return null;
        }
        try {
            FetchOutcome outcome =
                    executeInFlight(
                            cacheKey,
                            apiBase,
                            imageBase,
                            apiKey,
                            title,
                            year,
                            likelyTvSeries,
                            sanitizedAlts,
                            normArea,
                            explicitKind,
                            safeSeason,
                            longRunningHint,
                            animationPreference);
            if (outcome != null && outcome.result != null) {
                return outcome.result;
            }
            if (outcome != null && outcome.interrupted && !isCallerCancelled(callerScope)) {
                FetchOutcome retry =
                        executeInFlight(
                                cacheKey,
                                apiBase,
                                imageBase,
                                apiKey,
                                title,
                                year,
                                likelyTvSeries,
                                sanitizedAlts,
                                normArea,
                                explicitKind,
                                safeSeason,
                                longRunningHint,
                                animationPreference);
                if (retry != null && retry.result != null) {
                    return retry.result;
                }
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static List<String> sanitizeAltTitles(String primaryTitle, List<String> raw) {
        return KinoTmdbTitleAndLogoSupport.sanitizeAltTitles(primaryTitle, raw);
    }

    static String extractMainTitleHead(String title) {
        return KinoTmdbTitleAndLogoSupport.extractMainTitleHead(title);
    }

    static String extractColonPrefix(String title) {
        return KinoTmdbTitleAndLogoSupport.extractColonPrefix(title);
    }

    static boolean isLongRunningTitle(String title) {
        return KinoTmdbTitleAndLogoSupport.isLongRunningTitle(title);
    }

    static String stripLongRunningAnimeQualifiers(String title) {
        return KinoTmdbTitleAndLogoSupport.stripLongRunningAnimeQualifiers(title);
    }

    /**
     * Matches a season by its named arc/subtitle (e.g. "鬼灭之刃 刀匠村篇" -> TMDB season "刀匠村篇").
     * Returns matched seasonNumber (>0) or 0 if no named arc matches.
     */
    static int matchSeasonByArcName(String displayedTitle, List<SeasonSpan> spans) {
        if (displayedTitle == null || displayedTitle.trim().isEmpty() || spans == null || spans.isEmpty()) {
            return 0;
        }
        String normTitle = ImmersivePoster.normalizeForStrictCompare(displayedTitle);
        if (normTitle.length() < 3) return 0;
        int bestSeason = 0;
        int bestLen = 0;
        for (SeasonSpan sp : spans) {
            if (sp == null || sp.seasonNumber <= 0 || sp.name.isEmpty()) continue;
            String rawName = sp.name.trim();
            if (KinoScraperTextNormalizer.GENERIC_SEASON_NAME_PAT.matcher(rawName).matches()) {
                continue;
            }
            String[] subArcs = KinoScraperTextNormalizer.ARC_SPLIT_PAT.split(rawName);
            for (String subArc : subArcs) {
                String cleanSub = subArc == null ? "" : subArc.trim();
                if (cleanSub.isEmpty()) continue;
                String normSeasonName = ImmersivePoster.normalizeForStrictCompare(cleanSub);
                String normArcCore = normSeasonName.endsWith("篇") && normSeasonName.length() >= 3
                        ? normSeasonName.substring(0, normSeasonName.length() - 1)
                        : normSeasonName;
                if (normSeasonName.length() >= 2 && normTitle.contains(normSeasonName)) {
                    if (normSeasonName.length() > bestLen) {
                        bestLen = normSeasonName.length();
                        bestSeason = sp.seasonNumber;
                    }
                } else if (normArcCore.length() >= 3 && normTitle.contains(normArcCore)) {
                    if (normArcCore.length() > bestLen) {
                        bestLen = normArcCore.length();
                        bestSeason = sp.seasonNumber;
                    }
                }
            }
        }
        return bestSeason;
    }

    /**
     * Maps a 1-based absolute episode number (e.g. One Piece 1050) across TMDB season spans
     * into [tmdbSeasonNumber, seasonEpisodeNumber].
     */
    static int[] mapAbsoluteEpisodeToSeason(List<SeasonSpan> spans, int absEp) {
        if (spans == null || spans.isEmpty() || absEp <= 0) {
            return new int[] {1, Math.max(1, absEp)};
        }
        int cumulative = 0;
        SeasonSpan lastRegular = null;
        for (SeasonSpan s : spans) {
            if (s == null || s.seasonNumber <= 0 || s.episodeCount <= 0) continue;
            lastRegular = s;
            if (absEp <= cumulative + s.episodeCount) {
                return new int[] {s.seasonNumber, absEp - cumulative};
            }
            cumulative += s.episodeCount;
        }
        if (lastRegular != null) {
            int overflowEp = Math.max(1, absEp - (cumulative - lastRegular.episodeCount));
            return new int[] {lastRegular.seasonNumber, overflowEp};
        }
        return new int[] {1, absEp};
    }

    /**
     * Detects when TMDB merges two broadcast seasons into one TMDB season (e.g. Spy x Family /
     * Mushoku Tensei S1=24-25 eps while source splits into S1=12 + S2=12-13).
     * Returns a MergedSeasonPlan if split-half mapping applies, or null for standard 1:1 season mapping.
     */
    static MergedSeasonPlan resolveMergedSeasonSplit(
            List<SeasonSpan> spans, int requestedSeason, int sourceEpisodeCount, String sourceYear) {
        if (spans == null || spans.isEmpty() || requestedSeason < 2 || sourceEpisodeCount < 4) {
            return null;
        }
        List<SeasonSpan> regular = new ArrayList<>();
        for (SeasonSpan s : spans) {
            if (s != null && s.seasonNumber > 0 && s.episodeCount > 0) {
                regular.add(s);
            }
        }
        if (regular.isEmpty()) return null;
        // Case A: TMDB has fewer seasons than requestedSeason (e.g. TMDB only has S1 with 24 eps, source is S2 with 12 eps)
        SeasonSpan exact = null;
        for (SeasonSpan s : regular) {
            if (s.seasonNumber == requestedSeason) {
                exact = s;
                break;
            }
        }
        if (exact == null) {
            SeasonSpan last = regular.get(regular.size() - 1);
            if (last.episodeCount >= sourceEpisodeCount + 4) {
                int offset = Math.max(0, last.episodeCount - sourceEpisodeCount);
                return new MergedSeasonPlan(last.seasonNumber, offset, true);
            }
            return null;
        }
        // Case B: TMDB has Season 2 too, but Season (requestedSeason - 1) has ~2x sourceEpisodeCount
        // AND sourceYear matches Season (requestedSeason - 1)'s airYear (earlier than exact.airYear).
        SeasonSpan prev = null;
        for (SeasonSpan s : regular) {
            if (s.seasonNumber == requestedSeason - 1) {
                prev = s;
                break;
            }
        }
        if (prev != null && prev.episodeCount >= sourceEpisodeCount * 2 - 3) {
            int srcY = parseYearInt(ImmersivePoster.extractFourDigitYear(sourceYear));
            int prevY = parseYearInt(prev.airYear);
            int exactY = parseYearInt(exact.airYear);
            boolean yearFitsPrev =
                    srcY > 0
                            && prevY > 0
                            && Math.abs(srcY - prevY) <= 1
                            && (exactY <= 0 || srcY < exactY);
            if (yearFitsPrev) {
                int offset = Math.max(0, prev.episodeCount - sourceEpisodeCount);
                return new MergedSeasonPlan(prev.seasonNumber, offset, true);
            }
        }
        return null;
    }

    static Map<Integer, String> fetchTmdbSeasonEpisodeTitlesCached(
            Context ctx, String tmdbId, int seasonNumber) {
        Map<Integer, String> empty = java.util.Collections.emptyMap();
        if (ctx == null || tmdbId == null || tmdbId.trim().isEmpty() || seasonNumber <= 0) {
            return empty;
        }
        String key = getApiKey(ctx);
        if (key.length() < 16) return empty;
        String cKey = tmdbId.trim() + "#s" + seasonNumber;
        Map<Integer, String> cached = SEASON_EP_TITLES_CACHE.get(cKey);
        if (cached != null) return cached;
        Map<Integer, String> out = new java.util.LinkedHashMap<>();
        try {
            String apiBase = getApiBaseUrl(ctx);
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length() - 1);
            String pathPrefix = apiBase.endsWith("/3") ? "" : "/3";
            boolean bearer = isBearerToken(key);
            String url =
                    apiBase
                            + pathPrefix
                            + "/tv/"
                            + tmdbId.trim()
                            + "/season/"
                            + seasonNumber
                            + "?language=zh-CN"
                            + (bearer ? "" : ("&api_key=" + URLEncoder.encode(key, "UTF-8")));
            ApiJsonResponse res = httpGetApiJsonDetailed(url, bearer ? key : "", 2200, 2800);
            if (res != null && res.isSuccessJson() && res.body != null && res.body.trim().startsWith("{")) {
                JSONObject root = new JSONObject(res.body);
                JSONArray eps = root.optJSONArray("episodes");
                if (eps != null) {
                    for (int i = 0; i < eps.length(); i++) {
                        JSONObject ep = eps.optJSONObject(i);
                        if (ep == null) continue;
                        int num = ep.optInt("episode_number", i + 1);
                        String name = ep.optString("name", "").trim();
                        if (num > 0 && !name.isEmpty()) {
                            out.put(num, name);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (!out.isEmpty()) {
            SEASON_EP_TITLES_CACHE.put(cKey, out);
        }
        return out;
    }

    static String extractAnimeShortPrefix(String title) {
        return KinoTmdbTitleAndLogoSupport.extractAnimeShortPrefix(title);
    }

    /**
     * CJK / alphanumeric 2-character shingle Dice similarity (0..100).
     * Used only for longer titles (len >= 5) so short near-homographs stay strictly blocked.
     */
    static int cjkBigramSimilarity(String a, String b) {
        return KinoTmdbSearchScorer.cjkBigramSimilarity(a, b);
    }

    private static FetchOutcome executeInFlight(
            String cacheKey,
            String apiBase,
            String imageBase,
            String apiKey,
            String title,
            String year,
            boolean likelyTvSeries,
            List<String> altTitles,
            String areaCode,
            int explicitKind,
            int targetSeason,
            boolean longRunningHint,
            int animationPreference)
            throws Exception {
        return IN_FLIGHT.get(
                cacheKey,
                () -> {
                    ArtworkResult recheck = ARTWORK_CACHE.get(cacheKey);
                    long cur = System.currentTimeMillis();
                    if (isFresh(recheck, cur)) {
                        return new FetchOutcome(recheck, false, false);
                    }
                    Long neg = NEGATIVE_CACHE_UNTIL.get(cacheKey);
                    if (neg != null && neg > cur) {
                        return new FetchOutcome(null, false, false);
                    }
                    final RequestScope flightScope = RequestScope.current();
                    if (isCallerCancelled(flightScope)) {
                        return new FetchOutcome(null, false, true);
                    }
                    FetchOutcome fetched =
                            fetchArtworkUncached(
                                    apiBase,
                                    imageBase,
                                    apiKey,
                                    title,
                                    year,
                                    likelyTvSeries,
                                    altTitles,
                                    areaCode,
                                    explicitKind,
                                    targetSeason,
                                    longRunningHint,
                                    animationPreference);
                    if (fetched != null
                            && fetched.result != null
                            && !isCallerCancelled(flightScope)) {
                        ARTWORK_CACHE.put(cacheKey, fetched.result);
                        NEGATIVE_CACHE_UNTIL.remove(cacheKey);
                        return fetched;
                    }
                    if (fetched != null
                            && fetched.definitiveEmpty
                            && !fetched.interrupted
                            && !isCallerCancelled(flightScope)) {
                        if (NEGATIVE_CACHE_UNTIL.size() > 256) NEGATIVE_CACHE_UNTIL.clear();
                        NEGATIVE_CACHE_UNTIL.put(cacheKey, cur + NEGATIVE_TTL_MS);
                    }
                    return fetched != null
                            ? fetched
                            : new FetchOutcome(null, false, isCallerCancelled(flightScope));
                });
    }

    private static boolean isFresh(ArtworkResult result, long now) {
        // A confirmed identity with no API artwork is still usable for the regional gallery.
        return result != null
                && now - result.fetchedAtMs
                        < (result.hasAnyArtwork() ? CACHE_TTL_MS : NEGATIVE_TTL_MS);
    }

    static boolean isCallerCancelled(RequestScope scope) {
        return Thread.currentThread().isInterrupted() || (scope != null && scope.cancelled);
    }

    private static boolean hasValidTmdbSearchResults(String json) {
        if (json == null) return false;
        String trimmed = json.trim();
        if (!trimmed.startsWith("{")) return false;
        try {
            return new JSONObject(trimmed).optJSONArray("results") != null;
        } catch (JSONException ignored) {
            return false;
        }
    }

    private static boolean hasValidTmdbDetailJson(String json) {
        if (json == null) return false;
        String trimmed = json.trim();
        if (!trimmed.startsWith("{")) return false;
        try {
            JSONObject root = new JSONObject(trimmed);
            return root.has("id") && !root.isNull("id") && root.optJSONObject("images") != null;
        } catch (JSONException ignored) {
            return false;
        }
    }

    private static FetchOutcome fetchArtworkUncached(
            String apiBase,
            String imageBase,
            String apiKey,
            String title,
            String year,
            boolean likelyTvSeries,
            List<String> altTitles,
            String areaCode,
            int explicitKind,
            int targetSeason,
            boolean longRunningHint,
            int animationPreference) {
        final RequestScope callerScope = RequestScope.current();
        boolean bearer = isBearerToken(apiKey);
        try {
            String searchUrl =
                    apiBase
                            + "/3/search/multi?query="
                            + URLEncoder.encode(title, "UTF-8")
                            + "&language=zh-CN&include_adult=false"
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse searchRes =
                    httpGetApiJsonDetailed(searchUrl, bearer ? apiKey : "", 2200, 2600);
            if (searchRes.transientFailure) {
                return new FetchOutcome(
                        null, false, searchRes.interrupted || isCallerCancelled(callerScope));
            }
            if (searchRes.isDefinitiveNotFound()) {
                boolean intr = isCallerCancelled(callerScope);
                return new FetchOutcome(null, !intr, intr);
            }
            if (!searchRes.isSuccessJson() || !hasValidTmdbSearchResults(searchRes.body)) {
                return new FetchOutcome(null, false, isCallerCancelled(callerScope));
            }
            String[] best = parseTmdbSearchBest(searchRes.body, title, year, likelyTvSeries, areaCode, explicitKind, longRunningHint, animationPreference, targetSeason);
            if (best == null) {
                // Retry with simplified sequel/base title, colon-prefix ("杰克与露：黑帮恋曲" -> "杰克与露"),
                // and verified alternative/original titles (Douban sub_title / English filename).
                Set<String> altQueries = new LinkedHashSet<>();
                TvSeriesScraper.ParsedScrapeQuery parsedQuery =
                        TvSeriesScraper.parseScrapeQuery(title);
                if (!parsedQuery.baseTitle.isEmpty() && !parsedQuery.baseTitle.equals(title)) {
                    altQueries.add(parsedQuery.baseTitle);
                }
                String typoBase = parsedQuery.baseTitle.isEmpty() ? title : parsedQuery.baseTitle;
                if (typoBase.contains("转身")) {
                    altQueries.add(typoBase.replace("转身", "转生"));
                }
                if (typoBase.contains("转生") && typoBase.contains("史莱姆")) {
                    altQueries.add("关于我转生变成史莱姆这档事");
                }
                String strippedLongRun = stripLongRunningAnimeQualifiers(title);
                if (!strippedLongRun.isEmpty() && !strippedLongRun.equals(title)) {
                    altQueries.add(strippedLongRun);
                }
                String strippedBase = stripSeasonQualifier(title);
                if (!strippedBase.isEmpty() && !strippedBase.equals(title)) {
                    altQueries.add(strippedBase);
                }
                String animePrefix = extractAnimeShortPrefix(
                        !parsedQuery.baseTitle.isEmpty() ? parsedQuery.baseTitle : title);
                if (!animePrefix.isEmpty() && !animePrefix.equals(title)) {
                    altQueries.add(animePrefix);
                }
                String sequelPrefix = ImmersivePoster.extractSequelPrefixBeforeSubtitle(title);
                if (sequelPrefix != null
                        && !sequelPrefix.isEmpty()
                        && !sequelPrefix.equals(title)) {
                    altQueries.add(sequelPrefix);
                }
                String colonPrefix = extractColonPrefix(title);
                if (!colonPrefix.isEmpty() && !colonPrefix.equals(title)) {
                    altQueries.add(colonPrefix);
                }
                int spIdx = title.indexOf(' ');
                if (spIdx >= 2 && spIdx < title.length() - 2) {
                    String firstToken = title.substring(0, spIdx).trim();
                    if (firstToken.length() >= 2 && containsCjk(firstToken) && !firstToken.equals(title)) {
                        altQueries.add(firstToken);
                    }
                }
                if (altTitles != null) {
                    for (String altTitle : altTitles) {
                        if (altTitle != null && !altTitle.trim().isEmpty()) {
                            altQueries.add(altTitle.trim());
                            String altShort = extractAnimeShortPrefix(altTitle);
                            if (!altShort.isEmpty()) altQueries.add(altShort);
                        }
                    }
                }
                int triedAlts = 0;
                for (String alt : altQueries) {
                    if (triedAlts >= 6) break;
                    triedAlts++;
                    if (isCallerCancelled(callerScope)) {
                        return new FetchOutcome(null, false, true);
                    }
                    String altUrl =
                            apiBase
                                    + "/3/search/multi?query="
                                    + URLEncoder.encode(alt, "UTF-8")
                                    + "&language=zh-CN&include_adult=false"
                                    + (bearer
                                            ? ""
                                            : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
                    ApiJsonResponse altRes =
                            httpGetApiJsonDetailed(altUrl, bearer ? apiKey : "", 1800, 2200);
                    if (altRes.transientFailure) {
                        return new FetchOutcome(
                                null, false, altRes.interrupted || isCallerCancelled(callerScope));
                    }
                    if (!altRes.isDefinitiveNotFound()) {
                        if (!altRes.isSuccessJson() || !hasValidTmdbSearchResults(altRes.body)) {
                            return new FetchOutcome(null, false, isCallerCancelled(callerScope));
                        }
                        best = parseTmdbSearchBest(altRes.body, alt, year, likelyTvSeries, areaCode, explicitKind, longRunningHint, animationPreference, targetSeason);
                        if (best == null) {
                            best = parseTmdbSearchBest(altRes.body, title, year, likelyTvSeries, areaCode, explicitKind, longRunningHint, animationPreference, targetSeason);
                        }
                        if (best != null) break;
                    }
                }
            }
            if (best == null) {
                boolean intr = isCallerCancelled(callerScope);
                return new FetchOutcome(null, !intr, intr);
            }
            String mediaType = best[0];
            String tmdbId = best[1];
            String detailUrl =
                    apiBase
                            + "/3/"
                            + mediaType
                            + "/"
                            + tmdbId
                            // The detail language also filters appended images. Keep Chinese and
                            // English artwork plus the untagged, usually textless, backdrops.
                            + "?language=zh-CN&append_to_response=images,translations"
                            + "&include_image_language=zh,en,null,cn"
                            + (best[3].isEmpty() ? "" : "," + best[3])
                            + (bearer ? "" : "&api_key=" + URLEncoder.encode(apiKey, "UTF-8"));
            ApiJsonResponse detailRes =
                    httpGetApiJsonDetailed(detailUrl, bearer ? apiKey : "", 2200, 2800);
            if (detailRes.transientFailure) {
                return new FetchOutcome(
                        null, false, detailRes.interrupted || isCallerCancelled(callerScope));
            }
            if (detailRes.isDefinitiveNotFound()) {
                boolean intr = isCallerCancelled(callerScope);
                return new FetchOutcome(null, !intr, intr);
            }
            if (!detailRes.isSuccessJson() || !hasValidTmdbDetailJson(detailRes.body)) {
                return new FetchOutcome(null, false, isCallerCancelled(callerScope));
            }
            ArtworkResult parsed =
                    parseTmdbDetailsJson(
                            tmdbId,
                            mediaType,
                            detailRes.body,
                            imageBase,
                            title,
                            best[2],
                            targetSeason);
            boolean intr = isCallerCancelled(callerScope);
            return new FetchOutcome(intr ? null : parsed, false, intr);
        } catch (Exception e) {
            boolean intr =
                    isCallerCancelled(callerScope)
                            || (e instanceof java.io.InterruptedIOException
                                    && !(e instanceof java.net.SocketTimeoutException));
            return new FetchOutcome(null, false, intr);
        }
    }

    static boolean isBearerToken(String apiKey) {
        return KinoTmdbTitleAndLogoSupport.isBearerToken(apiKey);
    }

    static String stripSeasonQualifier(String title) {
        return KinoTmdbTitleAndLogoSupport.stripSeasonQualifier(title);
    }

    static boolean hasSequelOrSeasonQualifier(String title) {
        return KinoTmdbTitleAndLogoSupport.hasSequelOrSeasonQualifier(title);
    }

    static boolean containsCjk(String text) {
        return KinoTmdbTitleAndLogoSupport.containsCjk(text);
    }

    static String[] parseTmdbSearchBest(
            String json, String targetTitle, String targetYear, boolean likelyTvSeries) {
        return parseTmdbSearchBest(json, targetTitle, targetYear, likelyTvSeries, "", KIND_UNKNOWN);
    }

    private static int scoreAreaAndLanguageMatch(String areaCode, JSONObject item) {
        return KinoTmdbSearchScorer.scoreAreaAndLanguageMatch(areaCode, item);
    }

    static String[] parseTmdbSearchBest(
            String json,
            String targetTitle,
            String targetYear,
            boolean likelyTvSeries,
            String areaCode,
            int explicitKind) {
        return parseTmdbSearchBest(
                json,
                targetTitle,
                targetYear,
                likelyTvSeries,
                areaCode,
                explicitKind,
                isLongRunningTitle(targetTitle));
    }

    static String[] parseTmdbSearchBest(
            String json,
            String targetTitle,
            String targetYear,
            boolean likelyTvSeries,
            String areaCode,
            int explicitKind,
            boolean longRunningHint) {
        return parseTmdbSearchBest(
                json,
                targetTitle,
                targetYear,
                likelyTvSeries,
                areaCode,
                explicitKind,
                longRunningHint,
                ANIM_UNKNOWN);
    }

    static String[] parseTmdbSearchBest(
            String json,
            String targetTitle,
            String targetYear,
            boolean likelyTvSeries,
            String areaCode,
            int explicitKind,
            boolean longRunningHint,
            int animationPreference) {
        return parseTmdbSearchBest(
                json,
                targetTitle,
                targetYear,
                likelyTvSeries,
                areaCode,
                explicitKind,
                longRunningHint,
                animationPreference,
                0);
    }

    static String[] parseTmdbSearchBest(
            String json,
            String targetTitle,
            String targetYear,
            boolean likelyTvSeries,
            String areaCode,
            int explicitKind,
            boolean longRunningHint,
            int animationPreference,
            int targetSeason) {
        return KinoTmdbSearchScorer.parseTmdbSearchBest(
                json,
                targetTitle,
                targetYear,
                likelyTvSeries,
                areaCode,
                explicitKind,
                longRunningHint,
                animationPreference,
                targetSeason);
    }

    static ArtworkResult parseTmdbDetailsJson(
            String tmdbId, String mediaType, String detailJson, String imageBase) {
        return parseTmdbDetailsJson(tmdbId, mediaType, detailJson, imageBase, "", "");
    }

    static ArtworkResult parseTmdbDetailsJson(
            String tmdbId,
            String mediaType,
            String detailJson,
            String imageBase,
            String displayedTitle,
            String localizedTitle) {
        return parseTmdbDetailsJson(
                tmdbId, mediaType, detailJson, imageBase, displayedTitle, localizedTitle, 0);
    }

    static ArtworkResult parseTmdbDetailsJson(
            String tmdbId,
            String mediaType,
            String detailJson,
            String imageBase,
            String displayedTitle,
            String localizedTitle,
            int targetSeason) {
        if (detailJson == null || !detailJson.trim().startsWith("{")) return null;
        String base =
                (imageBase == null || imageBase.trim().isEmpty())
                        ? DEFAULT_IMAGE_BASE
                        : normalizeProxyBase(imageBase);
        if (base.isEmpty()) base = DEFAULT_IMAGE_BASE;
        try {
            JSONObject root = new JSONObject(detailJson);
            JSONObject images = root.optJSONObject("images");
            if (!root.has("id") || root.isNull("id") || images == null) {
                return null;
            }
            String bestBackdropPath = "";
            int bestBackdropW = 0;
            int bestBackdropH = 0;
            double bestBackdropScore = Double.NEGATIVE_INFINITY;

            if (images != null) {
                JSONArray backdrops = images.optJSONArray("backdrops");
                if (backdrops != null) {
                    for (int i = 0; i < backdrops.length(); i++) {
                        JSONObject b = backdrops.optJSONObject(i);
                        if (b == null) continue;
                        String fp = b.optString("file_path", "").trim();
                        if (b.isNull("file_path") || fp.isEmpty() || fp.endsWith(".svg")) continue;
                        int w = b.optInt("width", 0);
                        int h = b.optInt("height", 0);
                        double ar = h > 0 ? ((double) w / h) : b.optDouble("aspect_ratio", 0.0);
                        if (w > 0 && w < 800) continue;
                        if (ar < 1.45d || ar > 2.45d) continue;

                        String lang = safeIso(b.optString("iso_639_1", ""));
                        double score = 0.0;
                        if (lang.isEmpty()) score += 40.0; // clean textless backdrop preferred
                        else if ("zh".equals(lang) || "cn".equals(lang)) score += 32.0;
                        else if ("en".equals(lang)) score += 20.0;
                        else score += 5.0;

                        if (w >= 1920) score += 30.0;
                        else if (w >= 1280) score += 22.0;
                        else if (w >= 960) score += 10.0;

                        double arDiff = Math.abs(ar - 1.778d);
                        if (arDiff <= 0.08d) score += 15.0;
                        score += Math.min(20.0, b.optDouble("vote_average", 0.0) * 2.0);
                        score += Math.min(10.0, b.optInt("vote_count", 0) * 0.5);

                        if (score > bestBackdropScore) {
                            bestBackdropScore = score;
                            bestBackdropPath = fp;
                            bestBackdropW = w;
                            bestBackdropH = h;
                        }
                    }
                }
            }
            if (bestBackdropPath.isEmpty()) {
                String rootBackdrop = root.optString("backdrop_path", "").trim();
                if (!root.isNull("backdrop_path") && !rootBackdrop.isEmpty()) {
                    bestBackdropPath = rootBackdrop;
                    bestBackdropW = 1280;
                    bestBackdropH = 720;
                }
            }

            String bestLogoPath = "";
            String titleField = "tv".equals(mediaType) ? "name" : "title";
            JSONObject translations = root.optJSONObject("translations");
            JSONArray rows =
                    translations == null ? null : translations.optJSONArray("translations");
            String mainlandTitle =
                    mainlandReleaseTitle(
                            rows, titleField, localizedTitle, titleValue(root, titleField));
            boolean allowEnglish =
                    usesOriginalEnglishTitle(
                            displayedTitle,
                            mainlandTitle,
                            titleValue(root, "original_" + titleField),
                            root.optString("original_language", ""));
            if (!allowEnglish && !englishTitleKey(displayedTitle).isEmpty()) {
                // Some non-English-language productions use their official English release
                // name in mainland China. A verified English translation supplies that name.
                for (int i = 0; rows != null && i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    JSONObject data = row == null ? null : row.optJSONObject("data");
                    if (data != null
                            && usesOriginalEnglishTitle(
                                    displayedTitle,
                                    mainlandTitle,
                                    titleValue(data, titleField),
                                    row.optString("iso_639_1", ""))) {
                        allowEnglish = true;
                        break;
                    }
                }
            }
            int bestLogoW = 0;
            int bestLogoLanguage = -1;
            double bestLogoScore = Double.NEGATIVE_INFINITY;
            if (images != null) {
                JSONArray logos = images.optJSONArray("logos");
                if (logos != null) {
                    for (int i = 0; i < logos.length(); i++) {
                        JSONObject l = logos.optJSONObject(i);
                        if (l == null) continue;
                        String fp = l.optString("file_path", "").trim();
                        if (fp.isEmpty() || l.isNull("file_path")) continue;
                        int w = l.optInt("width", 0);
                        int h = l.optInt("height", 0);
                        double ar = h > 0 ? ((double) w / h) : l.optDouble("aspect_ratio", 0.0);

                        String workOrigLang = safeIso(root.optString("original_language", ""));
                        int language = logoLanguageRank(l, workOrigLang, allowEnglish);
                        if (language == 0 || language < bestLogoLanguage) continue;
                        boolean isZh = language >= LOGO_TRADITIONAL;
                        // Chinese dramas frequently have official vertical/square brush calligraphy
                        // ClearLogos (e.g. 《宝珠》 835x1080, ar=0.77). Allow zh logos down to 0.35
                        // while keeping non-Chinese logos horizontal (>= 0.85).
                        if (isZh) {
                            if (ar > 0.0 && ar < 0.35d) continue;
                        } else {
                            if (ar > 0.0 && ar < 0.85d) continue;
                        }

                        double score = 0.0;
                        if (fp.toLowerCase(Locale.ROOT).endsWith(".png")) score += 12.0;
                        if (w >= 400) score += 8.0;
                        if (ar >= 1.75d && ar <= 5.5d) score += 16.0;
                        else if (ar >= 1.35d && ar < 1.75d) score += 10.0;
                        else if (ar >= 0.85d && ar < 1.35d) score += 4.0;
                        score +=
                                Math.max(
                                        0.0,
                                        Math.min(15.0, l.optDouble("vote_average", 0.0) * 1.5));
                        score += Math.max(0.0, Math.min(6.0, l.optInt("vote_count", 0) * 0.4));

                        if (language > bestLogoLanguage || score > bestLogoScore) {
                            bestLogoLanguage = language;
                            bestLogoScore = score;
                            // TMDB serves a PNG rendition of an SVG at the same path stem.
                            bestLogoPath =
                                    fp.toLowerCase(Locale.ROOT).endsWith(".svg")
                                            ? fp.substring(0, fp.length() - 4) + ".png"
                                            : fp;
                            bestLogoW = w;
                        }
                    }
                }
            }

            String backdropUrl =
                    bestBackdropPath.isEmpty() ? "" : (base + "/t/p/w1280" + bestBackdropPath);
            String backdropOrigUrl =
                    bestBackdropPath.isEmpty() ? "" : (base + "/t/p/original" + bestBackdropPath);
            String logoUrl =
                    bestLogoPath.isEmpty()
                            ? ""
                            : (base
                                    + "/t/p/"
                                    + (bestLogoW > 0 && bestLogoW <= 1200 ? "original" : "w500")
                                    + bestLogoPath);
            int matchedSeasonNum = 0;
            String seasonYear = "";
            double seasonVoteAverage = 0.0;
            int seasonEpisodeCount = 0;
            String seasonPosterUrl = "";
            List<SeasonSpan> seasonSpans = new ArrayList<>();
            if ("tv".equals(mediaType)) {
                JSONArray seasons = root.optJSONArray("seasons");
                if (seasons != null) {
                    for (int s = 0; s < seasons.length(); s++) {
                        JSONObject so = seasons.optJSONObject(s);
                        if (so == null) continue;
                        int sNum = so.optInt("season_number", -1);
                        String airDate = so.optString("air_date", "").trim();
                        String sAirYear = (airDate.length() >= 4 && RX_YEAR_4.matcher(airDate.substring(0, 4)).matches())
                                ? airDate.substring(0, 4)
                                : "";
                        double sv = so.optDouble("vote_average", 0.0);
                        int epCnt = Math.max(0, so.optInt("episode_count", 0));
                        String sName = so.optString("name", "").trim();
                        if (sNum > 0 && epCnt > 0) {
                            seasonSpans.add(new SeasonSpan(sNum, epCnt, sAirYear, sv, sName));
                        }
                        if (targetSeason > 0 && sNum == targetSeason) {
                            matchedSeasonNum = targetSeason;
                            seasonYear = sAirYear;
                            if (sv >= 1.0 && sv <= 10.0) {
                                seasonVoteAverage = sv;
                            }
                            seasonEpisodeCount = epCnt;
                            String sp = so.optString("poster_path", "").trim();
                            if (!so.isNull("poster_path") && sp.startsWith("/")) {
                                seasonPosterUrl = base + "/t/p/w500" + sp;
                            }
                        }
                    }
                    if (matchedSeasonNum <= 0 && !seasonSpans.isEmpty()) {
                        int arcSeason = matchSeasonByArcName(displayedTitle, seasonSpans);
                        if (arcSeason > 0) {
                            for (int s = 0; s < seasons.length(); s++) {
                                JSONObject so = seasons.optJSONObject(s);
                                if (so == null || so.optInt("season_number", -1) != arcSeason) continue;
                                matchedSeasonNum = arcSeason;
                                String airDate = so.optString("air_date", "").trim();
                                if (airDate.length() >= 4 && RX_YEAR_4.matcher(airDate.substring(0, 4)).matches()) {
                                    seasonYear = airDate.substring(0, 4);
                                }
                                double sv = so.optDouble("vote_average", 0.0);
                                if (sv >= 1.0 && sv <= 10.0) {
                                    seasonVoteAverage = sv;
                                }
                                seasonEpisodeCount = Math.max(0, so.optInt("episode_count", 0));
                                String sp = so.optString("poster_path", "").trim();
                                if (!so.isNull("poster_path") && sp.startsWith("/")) {
                                    seasonPosterUrl = base + "/t/p/w500" + sp;
                                }
                                break;
                            }
                        }
                    }
                }
            }
            if (seasonPosterUrl.isEmpty()) {
                String seriesPoster = root.optString("poster_path", "").trim();
                if (!seriesPoster.isEmpty()) {
                    seasonPosterUrl = base + "/t/p/w780" + seriesPoster;
                }
            }
            return new ArtworkResult(
                    tmdbId,
                    mediaType,
                    backdropUrl,
                    backdropOrigUrl,
                    logoUrl,
                    allowEnglish || containsCjk(mainlandTitle) ? mainlandTitle : "",
                    bestLogoLanguage == LOGO_SIMPLIFIED,
                    bestBackdropW,
                    bestBackdropH,
                    System.currentTimeMillis(),
                    matchedSeasonNum,
                    seasonYear,
                    seasonVoteAverage,
                    seasonEpisodeCount,
                    seasonPosterUrl,
                    seasonSpans);
        } catch (Exception ignored) {
            return null;
        }
    }

    static final int LOGO_DEFAULT = 1;
    static final int LOGO_ENGLISH = 2;
    static final int LOGO_ORIGINAL_LANG = 3;
    static final int LOGO_TRADITIONAL = 4;
    static final int LOGO_GENERIC_CHINESE = 5;
    static final int LOGO_SIMPLIFIED = 6;

    private static String titleValue(JSONObject object, String field) {
        return KinoTmdbTitleAndLogoSupport.titleValue(object, field);
    }

    private static String mainlandReleaseTitle(
            JSONArray rows, String titleField, String searchTitle, String detailTitle) {
        return KinoTmdbTitleAndLogoSupport.mainlandReleaseTitle(
                rows, titleField, searchTitle, detailTitle);
    }

    static boolean usesOriginalEnglishTitle(
            String displayed, String localized, String original, String originalLanguage) {
        return KinoTmdbTitleAndLogoSupport.usesOriginalEnglishTitle(
                displayed, localized, original, originalLanguage);
    }

    private static String englishTitleKey(String title) {
        return KinoTmdbTitleAndLogoSupport.englishTitleKey(title);
    }

    static int logoLanguageRank(JSONObject logo, String workOriginalLanguage, boolean allowEnglish) {
        return KinoTmdbTitleAndLogoSupport.logoLanguageRank(logo, workOriginalLanguage, allowEnglish);
    }

    static String safeIso(String raw) {
        return KinoTmdbTitleAndLogoSupport.safeIso(raw);
    }

    static int parseYearInt(String raw) {
        return KinoTmdbTitleAndLogoSupport.parseYearInt(raw);
    }

    static void markHostIpFailed(String host, InetAddress ip) {
        TvTmdbHttpSupport.markHostIpFailed(host, ip);
    }

    static void markLastHostIpFailed(String host) {
        TvTmdbHttpSupport.markLastHostIpFailed(host);
    }

    static HttpURLConnection openDohConnection(
            URL url, boolean preferDohFirst, int connectMs, int readMs) throws IOException {
        return TvTmdbHttpSupport.openDohConnection(url, preferDohFirst, connectMs, readMs);
    }

    static boolean shouldUseDohForHost(String host) {
        return TvTmdbHttpSupport.shouldUseDohForHost(host);
    }

    static JSONObject requestEpisodeMetadata(Context ctx, String relativePath, String language)
            throws IOException {
        return TvTmdbHttpSupport.requestEpisodeMetadata(ctx, relativePath, language);
    }

    static String httpGetApiJson(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        return TvTmdbHttpSupport.httpGetApiJson(urlStr, bearerToken, connectMs, readMs);
    }

    static ApiJsonResponse httpGetApiJsonDetailed(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        return TvTmdbHttpSupport.httpGetApiJsonDetailed(urlStr, bearerToken, connectMs, readMs);
    }

    static byte[] fetchImageBytes(Context ctx, String rawUrl, int connectMs, int readMs) {
        return TvTmdbHttpSupport.fetchImageBytes(ctx, rawUrl, connectMs, readMs);
    }

    static boolean testConnectivity(String apiKey, String apiProxy) {
        return TvTmdbHttpSupport.testConnectivity(apiKey, apiProxy);
    }

    static String safeUrlEncode(String s) {
        return TvTmdbHttpSupport.safeUrlEncode(s);
    }

    static void showSettingsDialog(MainActivity a) {
        showSettingsDialog(a, null);
    }

    static void showSettingsDialog(final MainActivity a, final Runnable onSaved) {
        KinoTmdbSettingsDialog.showSettingsDialog(a, onSaved);
    }

}
