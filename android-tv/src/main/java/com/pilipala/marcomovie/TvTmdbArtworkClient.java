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
    static final String PREF_FILE = "tv_tmdb_artwork";
    static final String KEY_API_KEY = "tmdb_api_key";
    static final String KEY_API_PROXY = "tmdb_api_proxy";
    static final String KEY_IMAGE_PROXY = "tmdb_image_proxy";

    private static final String DEFAULT_API_BASE = "https://api.themoviedb.org";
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
    private static final ConcurrentHashMap<String, InetAddress> GOOD_HOST_IP =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, InetAddress> LAST_HOST_IP =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> BAD_HOST_IP_UNTIL =
            new ConcurrentHashMap<>();
    private static final long BAD_IP_TTL_MS = 10L * 60L * 1000L;
    private static volatile String lastProbeError = "";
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
                                        && !isBadIp(lower, good, now)
                                        && seen.add(good.getHostAddress())) {
                                    ordered.add(good);
                                }
                                for (InetAddress ip : doh) {
                                    if (ip != null
                                            && !isBadIp(lower, ip, now)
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
            java.util.concurrent.ThreadPoolExecutor okExec =
                    new java.util.concurrent.ThreadPoolExecutor(
                            0,
                            8,
                            30L,
                            java.util.concurrent.TimeUnit.SECONDS,
                            new java.util.concurrent.SynchronousQueue<Runnable>(),
                            r -> {
                                Thread t = new Thread(r, "tmdb-okhttp");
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
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")) {
            s = "http://" + s.substring(7);
        } else if (lower.startsWith("https://")) {
            s = "https://" + s.substring(8);
        } else if (s.contains("://")) {
            return "";
        } else {
            s = "https://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        try {
            URL u = new URL(s);
            if (u.getHost() == null || u.getHost().trim().isEmpty()) return "";
            StringBuilder out =
                    new StringBuilder()
                            .append(u.getProtocol().toLowerCase(Locale.ROOT))
                            .append("://")
                            .append(u.getHost().trim());
            if (u.getPort() > 0 && u.getPort() != u.getDefaultPort()) {
                out.append(':').append(u.getPort());
            }
            String path = u.getPath();
            if (path != null && !path.isEmpty() && !"/".equals(path)) {
                while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
                out.append(path);
            }
            return out.toString();
        } catch (Exception ignored) {
            return "";
        }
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

    private static final class ApiJsonResponse {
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
        String combined = ((area == null ? "" : area) + " " + (genre == null ? "" : genre))
                .toLowerCase(Locale.ROOT);
        if (combined.trim().isEmpty()) return "";
        if (combined.contains("日本") || combined.contains("日剧") || combined.contains("日漫")
                || combined.contains("japan") || combined.matches(".*\\bjp\\b.*")) return "JP";
        if (combined.contains("韩国") || combined.contains("韩剧") || combined.contains("韩漫")
                || combined.contains("korea") || combined.matches(".*\\bkr\\b.*")) return "KR";
        if (combined.contains("中国大陆") || combined.contains("内地") || combined.contains("国产")
                || combined.contains("陆剧") || combined.contains("国漫") || combined.contains("china")
                || combined.matches(".*\\bcn\\b.*")) return "CN";
        if (combined.contains("香港") || combined.contains("港剧") || combined.contains("hong kong")
                || combined.matches(".*\\bhk\\b.*")) return "HK";
        if (combined.contains("台湾") || combined.contains("台剧") || combined.contains("taiwan")
                || combined.matches(".*\\btw\\b.*")) return "TW";
        if (combined.contains("美国") || combined.contains("美剧") || combined.contains("united states")
                || combined.matches(".*\\busa?\\b.*")) return "US";
        if (combined.contains("英国") || combined.contains("英剧") || combined.contains("united kingdom")
                || combined.matches(".*\\b(uk|gb)\\b.*")) return "GB";
        if (combined.contains("法国") || combined.contains("france") || combined.matches(".*\\bfr\\b.*")) return "FR";
        if (combined.contains("德国") || combined.contains("germany") || combined.matches(".*\\bde\\b.*")) return "DE";
        if (combined.contains("泰国") || combined.contains("泰剧") || combined.contains("thailand")
                || combined.matches(".*\\bth\\b.*")) return "TH";
        if (combined.contains("印度") || combined.contains("india") || combined.matches(".*\\bin\\b.*")) return "IN";
        if (combined.contains("西班牙") || combined.contains("spain") || combined.matches(".*\\bes\\b.*")) return "ES";
        if (combined.contains("意大利") || combined.contains("italy") || combined.matches(".*\\bit\\b.*")) return "IT";
        if (combined.contains("俄罗斯") || combined.contains("russia") || combined.matches(".*\\bru\\b.*")) return "RU";
        if (combined.contains("加拿大") || combined.contains("canada") || combined.matches(".*\\bca\\b.*")) return "CA";
        if (combined.contains("澳大利亚") || combined.contains("澳洲") || combined.contains("australia")
                || combined.matches(".*\\bau\\b.*")) return "AU";
        return "";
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
                        || metaText.matches(".*第\\s*\\d+\\s*[集话期].*");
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
        if (ctx == null || imdbId == null || !imdbId.trim().matches("(?i)tt\\d{7,9}")) return null;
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
        if (!cleanId.matches("\\d+")) return null;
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
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String normPrimary = ImmersivePoster.normalizeForStrictCompare(primaryTitle);
        Set<String> seen = new LinkedHashSet<>();
        if (!normPrimary.isEmpty()) seen.add(normPrimary);
        for (String item : raw) {
            if (item == null) continue;
            String clean = item.trim();
            if (clean.length() < 2 || clean.length() > 96) continue;
            String norm = ImmersivePoster.normalizeForStrictCompare(clean);
            if (norm.length() < 2 || !seen.add(norm)) continue;
            out.add(clean);
            if (out.size() >= 3) break;
        }
        return out;
    }

    /**
     * Extracts normalized main-title head before a subtitle separator (colon, dash, or CJK space),
     * e.g. "石纪元 新纪元" -> "石纪元", "疯狂原始人2：新纪元" -> "疯狂原始人2".
     */
    static String extractMainTitleHead(String title) {
        if (title == null) return "";
        String t = title.trim();
        if (t.length() < 4) return "";
        String cut = extractColonPrefix(t);
        if (cut.isEmpty()) cut = extractAnimeShortPrefix(t);
        if (cut.isEmpty()) {
            int sp = t.indexOf(' ');
            if (sp >= 2 && sp < t.length() - 2) {
                String head = t.substring(0, sp).trim();
                if (containsCjk(head) && head.length() >= 2) cut = head;
            }
        }
        return cut.isEmpty() ? "" : ImmersivePoster.normalizeForStrictCompare(cut);
    }

    static String extractColonPrefix(String title) {
        if (title == null) return "";
        String t = title.trim();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '：' || c == ':') {
                String prefix = t.substring(0, i).trim();
                return prefix.length() >= 2 ? prefix : "";
            }
        }
        return "";
    }

    private static final Pattern LONG_RUNNING_TITLE_PATTERN =
            Pattern.compile(
                    "(?i)(?:年番|重制版|TV版|全集|合集|动态漫|\\b\\d{1,2}\\s*[-~—至]\\s*(?:[5-9]\\d|\\d{3,4})\\b)");
    private static final Pattern LONG_RUNNING_QUALIFIER_STRIP =
            Pattern.compile(
                    "(?i)[\\s·:：\\-—（(\\[【]*(?:年番\\s*\\d*|重制版|TV版|全集|合集|动态漫|特别篇|剧场合集|(?:\\d{1,2}\\s*[-~—至]\\s*\\d{2,4}\\s*[集话]?))[）)\\]】]*");

    static boolean isLongRunningTitle(String title) {
        return title != null && LONG_RUNNING_TITLE_PATTERN.matcher(title).find();
    }

    static String stripLongRunningAnimeQualifiers(String title) {
        if (title == null) return "";
        String t = title.trim();
        if (t.isEmpty()) return "";
        String cleaned = LONG_RUNNING_QUALIFIER_STRIP.matcher(t).replaceAll(" ");
        cleaned = cleaned.replaceAll("[\\s·:：\\-—]+(?:[^\\s·:：\\-—]{2,8}篇)$", "");
        cleaned = cleaned.replaceAll("\\s{2,}", " ").replaceAll("[\\s·:：\\-—]+$", "").trim();
        return cleaned.length() >= 2 ? cleaned : "";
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
            if (rawName.matches("(?i)^(?:第\\s*[\\d一二三四五六七八九十]+\\s*[季部期]|season\\s*\\d+|特别篇|specials?)$")) {
                continue;
            }
            String[] subArcs = rawName.split("[/、|•]+");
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
        if (title == null) return "";
        String t = title.trim();
        if (t.length() < 5) return "";
        int cut = -1;
        for (int i = 2; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '～' || c == '~' || c == '：' || c == ':' || c == '—' || c == '–'
                    || c == '（' || c == '(' || c == '【' || c == '[' || c == '!' || c == '！'
                    || c == '?' || c == '？') {
                cut = i;
                break;
            }
            if (c == '-' && i > 2 && i + 1 < t.length() && t.charAt(i - 1) == ' ' && t.charAt(i + 1) == ' ') {
                cut = i - 1;
                break;
            }
        }
        if (cut >= 2) {
            String prefix = t.substring(0, cut).trim();
            if (prefix.length() >= 2 && prefix.length() < t.length()) {
                return prefix;
            }
        }
        return "";
    }

    /**
     * CJK / alphanumeric 2-character shingle Dice similarity (0..100).
     * Used only for longer titles (len >= 5) so short near-homographs stay strictly blocked.
     */
    static int cjkBigramSimilarity(String a, String b) {
        if (a == null || b == null) return 0;
        int la = a.length();
        int lb = b.length();
        if (la < 2 || lb < 2) return 0;
        java.util.HashMap<String, Integer> counts = new java.util.HashMap<>();
        int totalA = la - 1;
        for (int i = 0; i < totalA; i++) {
            String bg = a.substring(i, i + 2);
            Integer prev = counts.get(bg);
            counts.put(bg, prev == null ? 1 : (prev + 1));
        }
        int totalB = lb - 1;
        int overlap = 0;
        for (int i = 0; i < totalB; i++) {
            String bg = b.substring(i, i + 2);
            Integer prev = counts.get(bg);
            if (prev != null && prev > 0) {
                overlap++;
                counts.put(bg, prev - 1);
            }
        }
        int bigramDice = (int) Math.round((200.0 * overlap) / (totalA + totalB));
        if (la >= 6 && lb >= 6 && la <= 64 && lb <= 64) {
            int[] dp = new int[lb + 1];
            for (int i = 1; i <= la; i++) {
                int prevDiag = 0;
                char ca = a.charAt(i - 1);
                for (int j = 1; j <= lb; j++) {
                    int temp = dp[j];
                    if (ca == b.charAt(j - 1)) {
                        dp[j] = prevDiag + 1;
                    } else if (dp[j - 1] > dp[j]) {
                        dp[j] = dp[j - 1];
                    }
                    prevDiag = temp;
                }
            }
            int lcsRatio = (int) Math.round((200.0 * dp[lb]) / (la + lb));
            if (lcsRatio >= 68 && lcsRatio > bigramDice) {
                return lcsRatio;
            }
        }
        return bigramDice;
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

    private static boolean isCallerCancelled(RequestScope scope) {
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
        return apiKey != null && apiKey.length() > 40 && apiKey.contains(".");
    }

    private static final Pattern CN_SEASON_QUALIFIER =
            Pattern.compile("[\\s·:：\\-—]*第\\s*[一二三四五六七八九十百零〇\\d]+\\s*[季部]");
    private static final Pattern EN_SEASON_QUALIFIER =
            Pattern.compile("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*\\d+\\b|\\bS0?\\d{1,2}\\b)");
    private static final Pattern CN_SEQUEL_SEASON_GT1 =
            Pattern.compile("第\\s*(?:[二三四五六七八九十]|[2-9]|\\d{2,})\\s*[季部]");
    private static final Pattern EN_SEQUEL_SEASON_GT1 =
            Pattern.compile("(?i)\\b(?:Season\\s*(?:[2-9]|\\d{2,})|S0?(?:[2-9]|\\d{2,}))\\b");
    private static final Pattern TRAILING_SEQUEL_NUM =
            Pattern.compile(
                    "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·:：\\-—]{0,28}?[\\u4e00-\\u9fa5A-Za-z])\\s*(?:([2-9])|(VIII|VII|III|IX|IV|VI|II|V))\\s*$");

    static String stripSeasonQualifier(String title) {
        if (title == null) return "";
        String trimmed = title.trim();
        if (trimmed.isEmpty()) return "";
        String working = SearchVariants.normalizeUnicodeRoman(trimmed);
        working = CN_SEASON_QUALIFIER.matcher(working).replaceAll(" ");
        working = EN_SEASON_QUALIFIER.matcher(working).replaceAll(" ");
        working = working.replaceAll("[\\s·:：\\-—]+$", "").replaceAll("\\s{2,}", " ").trim();
        Matcher trail = TRAILING_SEQUEL_NUM.matcher(working);
        if (trail.matches()) {
            String candidateBase = trail.group(1).replaceAll("[\\s·:：\\-—]+$", "").trim();
            if (candidateBase.length() >= 2
                    && !candidateBase.matches("(?i).*(?:1080|720|2160|4k)$")) {
                working = candidateBase;
            }
        }
        return working.length() >= 2 ? working : trimmed;
    }

    static boolean hasSequelOrSeasonQualifier(String title) {
        if (title == null || title.trim().isEmpty()) return false;
        String norm = SearchVariants.normalizeUnicodeRoman(title.trim());
        if (CN_SEQUEL_SEASON_GT1.matcher(norm).find()
                || EN_SEQUEL_SEASON_GT1.matcher(norm).find()) {
            return true;
        }
        String withoutFirstSeason =
                norm.replaceAll("[\\s·:：\\-—]*第\\s*[一1]\\s*[季部]", "")
                        .replaceAll("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*0*1\\b|\\bS0*1\\b)", "")
                        .trim();
        String stripped = stripSeasonQualifier(withoutFirstSeason);
        return !stripped.isEmpty() && !stripped.equalsIgnoreCase(withoutFirstSeason);
    }

    static boolean containsCjk(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= '\u4e00' && ch <= '\u9fff') return true;
        }
        return false;
    }

    static String[] parseTmdbSearchBest(
            String json, String targetTitle, String targetYear, boolean likelyTvSeries) {
        return parseTmdbSearchBest(json, targetTitle, targetYear, likelyTvSeries, "", KIND_UNKNOWN);
    }

    private static int scoreAreaAndLanguageMatch(String areaCode, JSONObject item) {
        if (areaCode == null || areaCode.isEmpty() || item == null) return 0;
        String origLang = safeIso(item.optString("original_language", ""));
        JSONArray countries = item.optJSONArray("origin_country");
        boolean hasCountryList = countries != null && countries.length() > 0;
        boolean countryHit = false;
        boolean greaterChinaWant = "CN".equals(areaCode) || "HK".equals(areaCode) || "TW".equals(areaCode);
        boolean greaterChinaHit = false;
        if (hasCountryList) {
            for (int c = 0; c < countries.length(); c++) {
                String cc = countries.optString(c, "").trim().toUpperCase(Locale.ROOT);
                if (cc.equals(areaCode)) {
                    countryHit = true;
                    break;
                }
                if (greaterChinaWant && ("CN".equals(cc) || "HK".equals(cc) || "TW".equals(cc))) {
                    greaterChinaHit = true;
                }
            }
        }
        if (countryHit) return 40;
        if (greaterChinaHit) return 35;
        boolean langMatch = false;
        if ("JP".equals(areaCode) && "ja".equals(origLang)) langMatch = true;
        else if ("KR".equals(areaCode) && "ko".equals(origLang)) langMatch = true;
        else if (greaterChinaWant && ("zh".equals(origLang) || "cn".equals(origLang))) langMatch = true;
        else if (("US".equals(areaCode) || "GB".equals(areaCode) || "CA".equals(areaCode) || "AU".equals(areaCode)) && "en".equals(origLang)) langMatch = true;
        else if ("FR".equals(areaCode) && "fr".equals(origLang)) langMatch = true;
        else if ("DE".equals(areaCode) && "de".equals(origLang)) langMatch = true;
        else if ("TH".equals(areaCode) && "th".equals(origLang)) langMatch = true;
        else if ("IN".equals(areaCode) && ("hi".equals(origLang) || "ta".equals(origLang) || "te".equals(origLang))) langMatch = true;
        else if ("ES".equals(areaCode) && "es".equals(origLang)) langMatch = true;
        else if ("IT".equals(areaCode) && "it".equals(origLang)) langMatch = true;
        else if ("RU".equals(areaCode) && "ru".equals(origLang)) langMatch = true;
        if (langMatch) return 35;
        if (hasCountryList || !origLang.isEmpty()) return -35;
        return 0;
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
        if (json == null || !json.trim().startsWith("{")) return null;
        try {
            JSONObject root = new JSONObject(json);
            JSONArray results = root.optJSONArray("results");
            if (results == null || results.length() == 0) return null;
            String normTarget = ImmersivePoster.normalizeForStrictCompare(targetTitle);
            String normAlt =
                    ImmersivePoster.normalizeForStrictCompare(
                            ImmersivePoster.extractSequelPrefixBeforeSubtitle(targetTitle));
            String strippedBase = stripSeasonQualifier(targetTitle);
            String normBase = ImmersivePoster.normalizeForStrictCompare(strippedBase);
            boolean targetIsSequel = hasSequelOrSeasonQualifier(targetTitle) || targetSeason >= 2;
            int wantYear = parseYearInt(targetYear);

            String bestType = "";
            String bestId = "";
            String localizedTitle = "";
            String backdropLanguage = "";
            int bestScore = Integer.MIN_VALUE;

            for (int i = 0; i < Math.min(12, results.length()); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String mediaType = item.optString("media_type", "").trim();
                if (!"tv".equals(mediaType) && !"movie".equals(mediaType)) {
                    if (item.has("first_air_date") || item.has("name")) mediaType = "tv";
                    else if (item.has("release_date") || item.has("title")) mediaType = "movie";
                    else continue;
                }
                long idNum = item.optLong("id", 0L);
                if (idNum <= 0L) continue;
                // Hard-enforce explicit media type: a multi-episode TV series must NEVER match a
                // standalone movie (e.g. "石纪元 新纪元" 24-ep anime must never match movie
                // "疯狂原始人2：新纪元"), and an explicit movie must NEVER match a TV series.
                if (explicitKind == KIND_TV && !"tv".equals(mediaType)) continue;
                if (explicitKind == KIND_MOVIE && !"movie".equals(mediaType)) continue;

                String name =
                        "tv".equals(mediaType)
                                ? item.optString("name", "")
                                : item.optString("title", "");
                String origName =
                        "tv".equals(mediaType)
                                ? item.optString("original_name", "")
                                : item.optString("original_title", "");
                String normName = ImmersivePoster.normalizeForStrictCompare(name);
                String normOrig = ImmersivePoster.normalizeForStrictCompare(origName);
                String normNameBase =
                        ImmersivePoster.normalizeForStrictCompare(stripSeasonQualifier(name));
                String normOrigBase =
                        ImmersivePoster.normalizeForStrictCompare(stripSeasonQualifier(origName));
                // Extract main title head before subtitle separator (space / colon / dash) so two
                // completely unrelated works that happen to share a trailing subtitle (e.g.
                // "石纪元 新纪元" vs "疯狂原始人2：新纪元") cannot match on the subtitle alone.
                String targetHead = extractMainTitleHead(targetTitle);
                String nameHead = extractMainTitleHead(name);
                boolean distinctMainHeads =
                        targetHead.length() >= 2
                                && nameHead.length() >= 2
                                && !targetHead.equals(nameHead)
                                && !targetHead.contains(nameHead)
                                && !nameHead.contains(targetHead)
                                && cjkBigramSimilarity(targetHead, nameHead) < 40;

                int score = 0;
                boolean matchedViaBaseTitle = false;
                if (!normTarget.isEmpty()
                        && (normTarget.equals(normName) || normTarget.equals(normOrig))) {
                    score += 120;
                } else if (!normAlt.isEmpty()
                        && (normAlt.equals(normName) || normAlt.equals(normOrig))) {
                    score += 95;
                } else if (targetHead.length() >= 2
                        && !targetHead.equals(normTarget)
                        && (targetHead.equals(normName)
                                || targetHead.equals(normOrig)
                                || targetHead.equals(normNameBase))) {
                    // Exact match on main-title head before arc/subtitle separator
                    // (e.g. "石纪元 新纪元" -> head "石纪元" == TMDB "石纪元",
                    // "死神 千年血战篇" -> head "死神" == TMDB "死神").
                    score += 95;
                    matchedViaBaseTitle = true;
                } else if (!normBase.isEmpty()
                        && !normBase.equals(normTarget)
                        && (normBase.equals(normName)
                                || normBase.equals(normOrig)
                                || normBase.equals(normNameBase)
                                || normBase.equals(normOrigBase))) {
                    score += 95;
                    matchedViaBaseTitle = true;
                } else if (!normTarget.isEmpty()
                        && ((normNameBase.length() >= 2 && normTarget.equals(normNameBase))
                                || (normOrigBase.length() >= 2
                                        && normTarget.equals(normOrigBase)))) {
                    score += 90;
                    matchedViaBaseTitle = true;
                } else if (!normTarget.isEmpty()
                        && !normName.isEmpty()
                        && (normName.contains(normTarget) || normTarget.contains(normName))) {
                    // Reject loose partial substring matches on short 1-3 char titles (e.g. "宝珠"
                    // must never match "大宝珠传" or "我的宝珠").
                    // Allow >= 65% length overlap OR clean prefix match on >= 4-char titles
                    // (e.g. long-titled Japanese anime like "无职转生" -> "无职转生：到了异世界就拿出真本事").
                    int minLen = Math.min(normTarget.length(), normName.length());
                    int maxLen = Math.max(normTarget.length(), normName.length());
                    boolean cleanPrefix =
                            minLen >= 4
                                    && (normName.startsWith(normTarget)
                                            || normTarget.startsWith(normName));
                    if (minLen < 4 || (minLen * 100 < maxLen * 65 && !cleanPrefix)) {
                        continue;
                    }
                    score += cleanPrefix && minLen * 100 < maxLen * 65 ? 65 : 50;
                    if (!normBase.isEmpty()
                            && !normBase.equals(normTarget)
                            && normBase.equals(normName)) {
                        matchedViaBaseTitle = true;
                    }
                } else if (!distinctMainHeads
                        && normTarget.length() >= 5
                        && normName.length() >= 5
                        && Math.max(
                                        cjkBigramSimilarity(normTarget, normName),
                                        !normBase.isEmpty() && normNameBase.length() >= 5
                                                ? cjkBigramSimilarity(normBase, normNameBase)
                                                : 0)
                                >= 62) {
                    // Long-titled anime/shows with minor Chinese translation variance
                    // (e.g. "关于我转生变成史莱姆这档事" vs "关于我转生后成为史莱姆的那件事").
                    // Strictly requires length >= 5 so short near-homographs stay blocked.
                    int sim =
                            Math.max(
                                    cjkBigramSimilarity(normTarget, normName),
                                    !normBase.isEmpty() && normNameBase.length() >= 5
                                            ? cjkBigramSimilarity(normBase, normNameBase)
                                            : 0);
                    score += (sim >= 75 ? 85 : 70);
                    matchedViaBaseTitle = !normBase.equals(normTarget);
                } else if (i == 0
                        && !distinctMainHeads
                        && !item.optString("backdrop_path", "").trim().isEmpty()) {
                    // TMDB's search index matched our alias query via its internal
                    // alternative_titles/translations table (e.g. "海贼王" -> "航海王",
                    // "电锯人" -> "链锯人", or Chinese query -> untranslated English/Japanese name).
                    String candDate =
                            "tv".equals(mediaType)
                                    ? item.optString("first_air_date", "")
                                    : item.optString("release_date", "");
                    int candYear =
                            candDate.length() >= 4 ? parseYearInt(candDate.substring(0, 4)) : 0;
                    int voteCount = item.optInt("vote_count", 0);
                    boolean typeAligned =
                            (explicitKind == KIND_MOVIE && "movie".equals(mediaType))
                                    || (explicitKind == KIND_TV && "tv".equals(mediaType))
                                    || (explicitKind == KIND_UNKNOWN
                                            && ((likelyTvSeries && "tv".equals(mediaType))
                                                    || (!likelyTvSeries && "movie".equals(mediaType))));
                    boolean areaOk = scoreAreaAndLanguageMatch(areaCode, item) >= 0;
                    boolean longRunYearOk =
                            "tv".equals(mediaType)
                                    && (longRunningHint || targetIsSequel)
                                    && wantYear > 0
                                    && candYear > 0
                                    && wantYear >= candYear;
                    boolean yearVerified =
                            (wantYear > 0 && candYear > 0 && Math.abs(wantYear - candYear) <= 1)
                                    || longRunYearOk
                                    || (wantYear == 0 && (results.length() == 1 || voteCount >= 40));
                    boolean nonCjkHit =
                            results.length() <= 3
                                    && containsCjk(targetTitle)
                                    && !containsCjk(name)
                                    && !containsCjk(origName);
                    boolean wellKnownCjkAlias =
                            typeAligned && areaOk && voteCount >= 40;
                    if (!yearVerified || (!nonCjkHit && !wellKnownCjkAlias)) {
                        continue;
                    }
                    score += 65;
                } else {
                    continue;
                }

                String date =
                        "tv".equals(mediaType)
                                ? item.optString("first_air_date", "")
                                : item.optString("release_date", "");
                int itemYear = date.length() >= 4 ? parseYearInt(date.substring(0, 4)) : 0;
                if (wantYear > 0 && itemYear > 0) {
                    int diff = Math.abs(wantYear - itemYear);
                    if ("tv".equals(mediaType) && targetIsSequel && itemYear > wantYear) {
                        // A later season (e.g. Golden Kamuy S4 2022/2023) cannot belong to a TV
                        // series whose Season 1 premiered AFTER it (e.g. 2024 live-action series).
                        score -= (itemYear - wantYear) >= 2 ? 95 : 55;
                    } else if (diff == 0) {
                        score += 45;
                    } else if (diff == 1) {
                        score += 20;
                    } else if ("tv".equals(mediaType)
                            && longRunningHint
                            && wantYear > itemYear) {
                        // Long-running series / multi-hundred-episode collection (e.g. One Piece
                        // 1999 -> 2026, Fanren 2020 -> 2026): exempt from old-premiere penalty.
                        score += 20;
                    } else if ("tv".equals(mediaType)
                            && (targetIsSequel || matchedViaBaseTitle)
                            && wantYear > itemYear
                            && (wantYear - itemYear) <= 12) {
                        // Valid parent TV series premiere date for a later season (e.g. 2018 -> S4
                        // 2022/2023)
                        score += 25;
                    } else if (itemYear > wantYear + 2) {
                        // Future remake/reboot cannot be the parent series of an earlier release
                        score -= 110;
                    } else if (diff >= 3) {
                        score -= 60;
                    }
                }
                if (explicitKind == KIND_MOVIE) {
                    score += "movie".equals(mediaType) ? 45 : -55;
                } else if (explicitKind == KIND_TV) {
                    score += "tv".equals(mediaType) ? 45 : -55;
                } else {
                    if (likelyTvSeries && "tv".equals(mediaType)) score += 18;
                    else if (!likelyTvSeries && "movie".equals(mediaType)) score += 18;
                }
                if (animationPreference != ANIM_UNKNOWN) {
                    JSONArray genreIds = item.optJSONArray("genre_ids");
                    if (genreIds != null && genreIds.length() > 0) {
                        boolean hasAnimationGenre = false;
                        for (int g = 0; g < genreIds.length(); g++) {
                            if (genreIds.optInt(g, -1) == 16) {
                                hasAnimationGenre = true;
                                break;
                            }
                        }
                        if (animationPreference == ANIM_PREFER) {
                            score += hasAnimationGenre ? 60 : -70;
                        } else if (animationPreference == ANIM_AVOID) {
                            score += hasAnimationGenre ? -40 : 15;
                        }
                    }
                }
                score += scoreAreaAndLanguageMatch(areaCode, item);
                if (!item.optString("backdrop_path", "").trim().isEmpty()) score += 10;

                if (score > bestScore) {
                    bestScore = score;
                    bestType = mediaType;
                    bestId = String.valueOf(idNum);
                    localizedTitle = name;
                    String originalLanguage = safeIso(item.optString("original_language", ""));
                    backdropLanguage =
                            originalLanguage.matches("[a-z]{2,3}")
                                            && !originalLanguage.matches("zh|en|cn")
                                    ? originalLanguage
                                    : "";
                }
            }
            if (bestScore < 45 || bestId.isEmpty()) return null;
            return new String[] {bestType, bestId, localizedTitle, backdropLanguage};
        } catch (Exception ignored) {
            return null;
        }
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
                        String sAirYear = (airDate.length() >= 4 && airDate.substring(0, 4).matches("\\d{4}"))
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
                                if (airDate.length() >= 4 && airDate.substring(0, 4).matches("\\d{4}")) {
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
        return object == null || object.isNull(field) ? "" : object.optString(field, "").trim();
    }

    private static String mainlandReleaseTitle(
            JSONArray rows, String titleField, String searchTitle, String detailTitle) {
        String mainland = "";
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null
                    || !"zh".equals(safeIso(row.optString("iso_639_1")))
                    || !"cn".equals(safeIso(row.optString("iso_3166_1")))) continue;
            String title = titleValue(row.optJSONObject("data"), titleField);
            if (containsCjk(title)) return title;
            if (mainland.isEmpty()) mainland = title;
        }
        // TMDB can populate an untranslated zh-CN field with the original title. An actual
        // translated name from either zh-CN response takes precedence over that fallback.
        if (containsCjk(searchTitle)) return searchTitle;
        if (containsCjk(detailTitle)) return detailTitle;
        if (!mainland.isEmpty()) return mainland;
        return searchTitle == null || searchTitle.trim().isEmpty()
                ? detailTitle
                : searchTitle.trim();
    }

    static boolean usesOriginalEnglishTitle(
            String displayed, String localized, String original, String originalLanguage) {
        if (!"en".equals(safeIso(originalLanguage))) return false;
        String originalKey = englishTitleKey(original);
        return !originalKey.isEmpty()
                && originalKey.equals(englishTitleKey(localized))
                && originalKey.equals(englishTitleKey(displayed));
    }

    private static String englishTitleKey(String title) {
        if (title == null) return "";
        String normalized = java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFKD);
        normalized = CN_SEASON_QUALIFIER.matcher(normalized).replaceAll(" ");
        normalized = EN_SEASON_QUALIFIER.matcher(normalized).replaceAll(" ");
        // Preserve numerically named releases such as 1883 and distinguish 2:22 from 222.
        if (normalized.trim().matches("[0-9][0-9 :./-]*")) return normalized.trim();
        String key = normalized.toLowerCase(Locale.ROOT).replaceAll("[\\p{M}\\p{P}\\p{S}\\s]+", "");
        return key.matches("[a-z0-9]*[a-z][a-z0-9]*") && !"null".equals(key) ? key : "";
    }

    static int logoLanguageRank(JSONObject logo, String workOriginalLanguage, boolean allowEnglish) {
        String lang = safeIso(logo.optString("iso_639_1", "")).replace('_', '-');
        String[] tags = lang.split("-", -1);
        String primary = tags[0];
        if ("tw".equals(primary) || "hk".equals(primary)) return LOGO_TRADITIONAL;
        if ("zh".equals(primary) || "cn".equals(primary) || "yue".equals(primary)) {
            String region = safeIso(logo.optString("iso_3166_1", ""));
            for (int i = 1; i < tags.length; i++) {
                if ("hans".equals(tags[i])) return LOGO_SIMPLIFIED;
                if ("hant".equals(tags[i])) return LOGO_TRADITIONAL;
                if (tags[i].length() == 2) region = tags[i];
            }
            if ("cn".equals(region) || "sg".equals(region)) return LOGO_SIMPLIFIED;
            if ("tw".equals(region) || "hk".equals(region) || "mo".equals(region) || "yue".equals(primary)) {
                return LOGO_TRADITIONAL;
            }
            return LOGO_GENERIC_CHINESE;
        }
        String orig = safeIso(workOriginalLanguage);
        if (!primary.isEmpty() && !orig.isEmpty() && primary.equals(orig)) {
            return LOGO_ORIGINAL_LANG;
        }
        if ("en".equals(primary)) {
            return allowEnglish ? LOGO_ENGLISH : LOGO_DEFAULT;
        }
        return LOGO_DEFAULT;
    }

    private static String safeIso(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return ("null".equals(s) || "und".equals(s) || "xx".equals(s)) ? "" : s;
    }

    private static int parseYearInt(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String badIpKey(String host, InetAddress ip) {
        return (host == null ? "" : host.toLowerCase(Locale.ROOT))
                + "|"
                + (ip == null ? "sys" : ip.getHostAddress());
    }

    private static boolean isBadIp(String host, InetAddress ip, long now) {
        if (host == null || ip == null) return false;
        Long until = BAD_HOST_IP_UNTIL.get(badIpKey(host, ip));
        if (until == null) return false;
        if (until.longValue() > now) return true;
        BAD_HOST_IP_UNTIL.remove(badIpKey(host, ip), until);
        return false;
    }

    static void markHostIpFailed(String host, InetAddress ip) {
        if (host == null || host.isEmpty() || ip == null) return;
        String lower = host.toLowerCase(Locale.ROOT);
        GOOD_HOST_IP.remove(lower, ip);
        if (BAD_HOST_IP_UNTIL.size() > 128) BAD_HOST_IP_UNTIL.clear();
        BAD_HOST_IP_UNTIL.put(
                badIpKey(lower, ip), Long.valueOf(System.currentTimeMillis() + BAD_IP_TTL_MS));
    }

    static void markLastHostIpFailed(String host) {
        if (host == null || host.isEmpty()) return;
        InetAddress last = LAST_HOST_IP.get(host.toLowerCase(Locale.ROOT));
        if (last != null) {
            markHostIpFailed(host, last);
        }
    }

    private static List<InetAddress> resolveCandidateIps(String host, boolean useDoh) {
        List<InetAddress> out = new ArrayList<>();
        if (!useDoh || host == null || host.isEmpty()) {
            out.add(null);
            return out;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Set<String> seen = new LinkedHashSet<>();
        InetAddress good = GOOD_HOST_IP.get(lower);
        if (good != null && !isBadIp(lower, good, now)) {
            if (seen.add(good.getHostAddress())) {
                out.add(good);
            }
        }
        List<InetAddress> resolved = Cms.resolveViaDoh(host);
        if (resolved != null) {
            for (InetAddress ip : resolved) {
                if (ip == null || isBadIp(lower, ip, now)) continue;
                if (seen.add(ip.getHostAddress())) {
                    out.add(ip);
                    if (out.size() >= 3) break;
                }
            }
        }
        // Always include system DNS fallback last (supports router/LAN proxy DNS).
        out.add(null);
        return out;
    }

    /**
     * Opens an HTTP/HTTPS connection with built-in DoH resolution (delegated to {@link
     * Cms#resolveViaDoh(String)}) and API 23 ISRG Root X1 trust support. Never embeds literal DNS
     * resolver IPs.
     */
    static HttpURLConnection openDohConnection(
            URL url, boolean preferDohFirst, int connectMs, int readMs) throws IOException {
        Cms.ensureApi23RootTrust();
        String host = url.getHost();
        InetAddress overrideIp = null;
        if (preferDohFirst && host != null && !host.isEmpty()) {
            String lower = host.toLowerCase(Locale.ROOT);
            long now = System.currentTimeMillis();
            InetAddress good = GOOD_HOST_IP.get(lower);
            if (good != null && !isBadIp(lower, good, now)) {
                overrideIp = good;
            } else {
                List<InetAddress> resolved = Cms.resolveViaDoh(host);
                if (resolved != null) {
                    for (InetAddress ip : resolved) {
                        if (ip != null && !isBadIp(lower, ip, now)) {
                            overrideIp = ip;
                            break;
                        }
                    }
                    if (overrideIp == null && !resolved.isEmpty()) {
                        overrideIp = resolved.get(0);
                    }
                }
            }
            if (overrideIp != null) {
                LAST_HOST_IP.put(lower, overrideIp);
            }
        }
        HttpURLConnection conn = openConnectionWithIpOverride(url, overrideIp);
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        return conn;
    }

    private static HttpURLConnection openConnectionWithIpOverride(URL url, InetAddress overrideIp)
            throws IOException {
        if (overrideIp == null) {
            return ProxyAddress.openHttpConnection(url);
        }
        final String originalHost = url.getHost();
        int port = url.getPort();
        String ipLiteral =
                overrideIp instanceof Inet6Address
                        ? "[" + overrideIp.getHostAddress() + "]"
                        : overrideIp.getHostAddress();
        String hostHeader =
                port >= 0 && port != url.getDefaultPort()
                        ? originalHost + ":" + port
                        : originalHost;
        if ("https".equalsIgnoreCase(url.getProtocol())) {
            URL rewritten = new URL("https", ipLiteral, port, url.getFile());
            HttpsURLConnection https =
                    (HttpsURLConnection) ProxyAddress.openHttpConnection(rewritten);
            SSLSocketFactory baseFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
            if (Build.VERSION.SDK_INT < 24) {
                SSLSocketFactory compat = Cms.buildCompositeIsrgSocketFactory();
                if (compat != null) baseFactory = compat;
            }
            https.setSSLSocketFactory(new Cms.SniOverrideSocketFactory(baseFactory, originalHost));
            https.setHostnameVerifier(
                    (h, session) ->
                            HttpsURLConnection.getDefaultHostnameVerifier()
                                    .verify(originalHost, session));
            https.setRequestProperty("Host", hostHeader);
            return https;
        }
        URL rewritten = new URL("http", ipLiteral, port, url.getFile());
        HttpURLConnection http = ProxyAddress.openHttpConnection(rewritten);
        http.setRequestProperty("Host", hostHeader);
        return http;
    }

    static boolean shouldUseDohForHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("api.themoviedb.org")
                || lower.equals("image.tmdb.org")
                || lower.endsWith(".themoviedb.org")
                || lower.endsWith(".tmdb.org");
    }

    /** Relative paths are produced by the TV episode metadata resolver, never by a source. */
    static JSONObject requestEpisodeMetadata(Context ctx, String relativePath, String language)
            throws Exception {
        String key = getApiKey(ctx);
        if (key.length() < 16) return null;
        boolean bearer = isBearerToken(key);
        String address =
                getApiBaseUrl(ctx)
                        + "/3"
                        + relativePath
                        + (relativePath.contains("?") ? "&" : "?")
                        + "language="
                        + ("en-US".equals(language) ? "en-US" : "zh-CN")
                        + (bearer ? "" : "&api_key=" + URLEncoder.encode(key, "UTF-8"));
        ApiJsonResponse response = httpGetApiJsonDetailed(address, bearer ? key : "", 2200, 2800);
        if (response.isDefinitiveNotFound()) return new JSONObject();
        return response.isSuccessJson() ? new JSONObject(response.body) : null;
    }

    private static String httpGetApiJson(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        ApiJsonResponse res = httpGetApiJsonDetailed(urlStr, bearerToken, connectMs, readMs);
        return res.isSuccessJson() ? res.body : null;
    }

    private static ApiJsonResponse httpGetApiJsonDetailed(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        final RequestScope callerScope = RequestScope.current();
        if (isCallerCancelled(callerScope)) {
            return new ApiJsonResponse(0, null, true, true);
        }
        URL u;
        try {
            u = new URL(urlStr);
        } catch (Exception e) {
            lastProbeError = "bad_url:" + e.getMessage();
            return new ApiJsonResponse(0, null, true, false);
        }
        // Use OkHttp3 with custom DoH Dns so the real hostname stays in the URL (preserving exact
        // TLS SNI on Android 9+ where HttpsURLConnection strips SNI for IP-literal URLs!).
        okhttp3.Call activeCall = null;
        Runnable cancelHook = null;
        try {
            okhttp3.OkHttpClient client =
                    getTmdbOkHttpClient()
                            .newBuilder()
                            .connectTimeout(connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .readTimeout(readMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .build();
            okhttp3.Request.Builder rb =
                    new okhttp3.Request.Builder()
                            .url(u)
                            .header("Accept", "application/json")
                            .header("User-Agent", Cms.USER_AGENT);
            if (bearerToken != null && !bearerToken.isEmpty()) {
                rb.header("Authorization", "Bearer " + bearerToken);
            }
            activeCall = client.newCall(rb.build());
            final okhttp3.Call callRef = activeCall;
            cancelHook = callRef::cancel;
            RequestScope.onCancel(cancelHook);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicReference<okhttp3.Response> respRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicReference<IOException> errRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            callRef.enqueue(
                    new okhttp3.Callback() {
                        @Override
                        public void onFailure(okhttp3.Call c, IOException e) {
                            errRef.set(e);
                            latch.countDown();
                        }

                        @Override
                        public void onResponse(okhttp3.Call c, okhttp3.Response r) {
                            respRef.set(r);
                            latch.countDown();
                        }
                    });
            try {
                latch.await();
            } catch (InterruptedException ie) {
                callRef.cancel();
                Thread.currentThread().interrupt();
                return new ApiJsonResponse(0, null, true, true);
            }
            IOException err = errRef.get();
            if (err != null) {
                throw err;
            }
            try (okhttp3.Response resp = respRef.get()) {
                if (resp == null) {
                    return new ApiJsonResponse(0, null, true, isCallerCancelled(callerScope));
                }
                int code = resp.code();
                if (isCallerCancelled(callerScope)) {
                    return new ApiJsonResponse(code, null, true, true);
                }
                if (code == 404) {
                    lastProbeError = "http_404";
                    return new ApiJsonResponse(404, null, false, false);
                }
                if (code < 200 || code >= 300) {
                    lastProbeError = "http_" + code;
                    return new ApiJsonResponse(code, null, true, false);
                }
                okhttp3.ResponseBody rbBody = resp.body();
                if (rbBody == null) {
                    lastProbeError = "empty_body";
                    return new ApiJsonResponse(code, null, true, false);
                }
                if (rbBody.contentLength() > 2L * 1024 * 1024
                        || rbBody.source().request(2L * 1024 * 1024 + 1)) {
                    lastProbeError = "body_too_large";
                    return new ApiJsonResponse(code, null, true, false);
                }
                byte[] bytes = rbBody.bytes();
                String body = new String(bytes, StandardCharsets.UTF_8);
                String trimmed = body.trim();
                if (!trimmed.startsWith("{")) {
                    lastProbeError = "non_json_body";
                    return new ApiJsonResponse(code, null, true, false);
                }
                try {
                    new JSONObject(trimmed);
                } catch (JSONException ignored) {
                    lastProbeError = "invalid_json";
                    return new ApiJsonResponse(code, null, true, false);
                }
                lastProbeError = "";
                return new ApiJsonResponse(code, body, false, false);
            }
        } catch (Exception e) {
            boolean wasInterrupted =
                    isCallerCancelled(callerScope)
                            || (e instanceof java.io.InterruptedIOException
                                    && !(e instanceof java.net.SocketTimeoutException));
            lastProbeError = e.getClass().getSimpleName() + ":" + e.getMessage();
            return new ApiJsonResponse(0, null, true, wasInterrupted);
        } finally {
            if (cancelHook != null) {
                RequestScope.offCancel(cancelHook);
            }
            if (activeCall != null && isCallerCancelled(callerScope)) {
                activeCall.cancel();
            }
        }
    }

    static byte[] fetchImageBytes(Context ctx, String rawUrl, int connectMs, int readMs) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String currentUrl = rewriteImageUrl(ctx, rawUrl);
        if (currentUrl.startsWith("//")) currentUrl = "https:" + currentUrl;
        try {
            URL u = new URL(currentUrl);
            if (shouldUseDohForHost(u.getHost())) {
                okhttp3.OkHttpClient client =
                        getTmdbOkHttpClient()
                                .newBuilder()
                                .connectTimeout(
                                        connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                .readTimeout(readMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                .build();
                okhttp3.Request req =
                        new okhttp3.Request.Builder()
                                .url(u)
                                .header("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8")
                                .header("User-Agent", Cms.USER_AGENT)
                                .build();
                try (okhttp3.Response resp = client.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) return null;
                    byte[] data = resp.body().bytes();
                    return (data != null && data.length > 0 && data.length <= 8 * 1024 * 1024)
                            ? data
                            : null;
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        // Non-TMDB URLs (e.g. Emby / local server): use standard HttpURLConnection with headers
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(currentUrl);
                conn = ProxyAddress.openHttpConnection(u);
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                RequestScope.attach(conn);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8");
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                Map<String, String> embyHeaders =
                        ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl);
                for (Map.Entry<String, String> h : embyHeaders.entrySet()) {
                    conn.setRequestProperty(h.getKey(), h.getValue());
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, embyHeaders);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return null;
                    currentUrl = new URL(u, loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream in = conn.getInputStream();
                        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (out.size() + n > 8 * 1024 * 1024) return null;
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn);
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    static boolean testConnectivity(String apiKey, String apiProxy) {
        String k = apiKey == null ? "" : apiKey.trim();
        if (k.isEmpty()) return false;
        String ap = normalizeProxyBase(apiProxy);
        String base = ap.isEmpty() ? DEFAULT_API_BASE : ap;
        boolean bearer = isBearerToken(k);
        String probeUrl =
                base + "/3/configuration" + (bearer ? "" : "?api_key=" + safeUrlEncode(k));
        String res = httpGetApiJson(probeUrl, bearer ? k : "", 2800, 3200);
        return res != null && res.contains("\"images\"") && res.contains("secure_base_url");
    }

    static void showSettingsDialog(MainActivity a) {
        showSettingsDialog(a, null);
    }

    static void showSettingsDialog(final MainActivity a, final Runnable onSaved) {
        if (a == null || a.isFinishing()) return;
        LinearLayout body = a.vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        TextView desc =
                a.text(
                        "配置个人 TMDB v3 API Key（或 v4 Token）后，首页与详情页将优先拉取官方高清横版剧照与透明艺术字（ClearLogo）。内置 DoH 防 DNS 污染，反代域名可选留空。",
                        13.5f,
                        0xffcbd5e1);
        desc.setLineSpacing(a.dp(3), 1.05f);
        body.addView(desc);
        a.gap(body, 12);

        TextView keyLabel = a.text("TMDB API Key / Bearer Token", 13f, MainActivity.WHITE);
        keyLabel.setTypeface(null, Typeface.BOLD);
        body.addView(keyLabel);
        a.gap(body, 6);

        final EditText keyInput = buildField(a, getApiKey(a), "留空则停用 TMDB（使用豆瓣/B站免 Key 竞速）", true);
        body.addView(
                TvQrInputHelper.wrap(a, keyInput, "TMDB API Key", false, true, false, null),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 12);

        TextView apiProxyLabel = a.text("可选：TMDB API 反代域名", 13f, MainActivity.WHITE);
        apiProxyLabel.setTypeface(null, Typeface.BOLD);
        body.addView(apiProxyLabel);
        a.gap(body, 6);

        final EditText apiProxyInput = buildField(a, getApiProxy(a), "留空直连官方接口（内置 DoH 解析）", false);
        body.addView(
                TvQrInputHelper.wrap(a, apiProxyInput, "TMDB API 反代域名"),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 12);

        TextView imgProxyLabel = a.text("可选：TMDB 图片反代域名", 13f, MainActivity.WHITE);
        imgProxyLabel.setTypeface(null, Typeface.BOLD);
        body.addView(imgProxyLabel);
        a.gap(body, 6);

        final EditText imgProxyInput =
                buildField(a, getImageProxy(a), "留空直连官方图床（内置 DoH 解析）", false);
        body.addView(
                TvQrInputHelper.wrap(a, imgProxyInput, "TMDB 图片反代域名"),
                new LinearLayout.LayoutParams(-1, -2));
        a.gap(body, 10);

        final TextView testStatus = a.text("", 12.5f, 0xff93c5fd);
        testStatus.setVisibility(View.GONE);
        body.addView(testStatus);

        final Button testBtn =
                a.button(
                        "测试连接与 DoH 解析",
                        "tmdb-test-conn",
                        () -> {
                            String k = keyInput.getText().toString().trim();
                            String ap = normalizeProxyBase(apiProxyInput.getText().toString());
                            if (k.isEmpty()) {
                                testStatus.setText("请先输入 TMDB API Key 再测试");
                                testStatus.setTextColor(0xfffca5a5);
                                testStatus.setVisibility(View.VISIBLE);
                                return;
                            }
                            testStatus.setText("正在通过 DoH / 网络测试 TMDB 连通性…");
                            testStatus.setTextColor(0xff93c5fd);
                            testStatus.setVisibility(View.VISIBLE);
                            final int gen = a.generation;
                            String base = ap.isEmpty() ? DEFAULT_API_BASE : ap;
                            boolean bearer = isBearerToken(k);
                            String probeUrl =
                                    base
                                            + "/3/configuration"
                                            + (bearer ? "" : "?api_key=" + safeUrlEncode(k));
                            a.worker.execute(
                                    () -> {
                                        String res =
                                                httpGetApiJson(
                                                        probeUrl, bearer ? k : "", 2800, 3200);
                                        final boolean ok =
                                                res != null
                                                        && res.contains("\"images\"")
                                                        && res.contains("secure_base_url");
                                        a.ui.post(
                                                () -> {
                                                    if (a.isFinishing() || gen != a.generation)
                                                        return;
                                                    testStatus.setText(
                                                            ok
                                                                    ? "✓ 连接成功！TMDB 配置接口响应正常"
                                                                    : "✕ 连接失败或 Key 无效，请检查 Key 或配置反代域名");
                                                    testStatus.setTextColor(
                                                            ok ? 0xff86efac : 0xfffca5a5);
                                                    testStatus.setVisibility(View.VISIBLE);
                                                });
                                    });
                        });
        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(-2, a.dp(40));
        testLp.topMargin = a.dp(4);
        body.addView(testBtn, testLp);

        new AppDialog.Builder(a)
                .setTitle("TMDB 高清剧照与官方艺术字")
                .setWide(true)
                .setView(body)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            saveConfig(
                                    a,
                                    keyInput.getText().toString(),
                                    apiProxyInput.getText().toString(),
                                    imgProxyInput.getText().toString());
                            a.toast(
                                    hasValidApiKey(a)
                                            ? "已保存 TMDB 高清剧照与 ClearLogo 配置"
                                            : "已保存（当前未启用 TMDB Key）");
                            if (onSaved != null) onSaved.run();
                        })
                .setNeutralButton(
                        "清空配置",
                        (d, w) -> {
                            saveConfig(a, "", "", "");
                            a.toast("已清空 TMDB 配置");
                            if (onSaved != null) onSaved.run();
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    private static EditText buildField(
            MainActivity a, String value, String hint, boolean password) {
        EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setTextColor(MainActivity.WHITE);
        et.setHintTextColor(0x88ffffff);
        et.setTextSize(14f);
        et.setHint(hint);
        if (password) {
            et.setInputType(
                    InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        } else {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        }
        et.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(9));
        et.setBackground(a.bg(0x28ffffff, 10));
        if (value != null && !value.isEmpty()) {
            et.setText(value);
            et.setSelection(value.length());
        }
        return et;
    }

    private static String safeUrlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }
}
