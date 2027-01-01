// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.scrape.KinoTmdbTitleAndLogoSupport

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.LruCache
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.abs
import com.poixtig.kino.core.KinoAppHost

/**
 * Tier-1 TMDB v3/v4 artwork & ClearLogo resolver.
 *
 * Stores user-supplied TMDB API key and optional API/image proxy domains in its own
 * `tv_tmdb_artwork` SharedPreferences file (keeping [Prefs.KEYS] strictly untouched at 46
 * keys, with empty first-run defaults and zero hardcoded secrets). Delegates DNS-over-HTTPS
 * resolution to [Cms.resolveViaDoh] and API 23 ISRG Root X1 trust to [Cms.ensureApi23RootTrust].
 */
object TvTmdbArtworkClient {
    private val RX_EPISODE_COUNT_META: Pattern = Pattern.compile(".*第\\s*\\d+\\s*[集话期].*")
    private val RX_IMDB_TT: Pattern = Pattern.compile("(?i)tt\\d{7,9}")
    private val RX_DIGITS_ONLY: Pattern = Pattern.compile("\\d+")
    private val RX_YEAR_4: Pattern = Pattern.compile("\\d{4}")
    private val RATING_REGION_PRIORITY = arrayOf("US", "HK", "TW", "GB", "SG", "CA", "AU", "DE", "JP", "KR", "FR")
    private val RATING_WS_PAT: Pattern = Pattern.compile("\\s+")

    const val PREF_FILE = "tv_tmdb_artwork"
    const val KEY_API_KEY = "tmdb_api_key"
    const val KEY_API_PROXY = "tmdb_api_proxy"
    const val KEY_IMAGE_PROXY = "tmdb_image_proxy"

    const val DEFAULT_API_BASE = "https://api.themoviedb.org"
    const val DEFAULT_IMAGE_BASE = "https://image.tmdb.org"
    private const val CACHE_TTL_MS = 30L * 60L * 1000L
    private const val NEGATIVE_TTL_MS = 5L * 60L * 1000L

    const val KIND_UNKNOWN = 0
    const val KIND_MOVIE = 1
    const val KIND_TV = 2

    const val ANIM_UNKNOWN = 0
    const val ANIM_PREFER = 1
    const val ANIM_AVOID = -1

    const val LOGO_DEFAULT = 1
    const val LOGO_ENGLISH = 2
    const val LOGO_ORIGINAL_LANG = 3
    const val LOGO_TRADITIONAL = 4
    const val LOGO_GENERIC_CHINESE = 5
    const val LOGO_SIMPLIFIED = 6

    const val BAD_IP_TTL_MS = 10L * 60L * 1000L

    class SeasonSpan @JvmOverloads constructor(
        seasonNumber: Int,
        episodeCount: Int,
        airYear: String?,
        voteAverage: Double,
        name: String? = ""
    ) {
        @JvmField val seasonNumber: Int = maxOf(0, seasonNumber)
        @JvmField val episodeCount: Int = maxOf(0, episodeCount)
        @JvmField val airYear: String = airYear?.trim() ?: ""
        @JvmField val voteAverage: Double = if (voteAverage > 0.0) voteAverage else 0.0
        @JvmField val name: String = name?.trim() ?: ""
    }

    class MergedSeasonPlan(
        tmdbSeason: Int,
        episodeOffset: Int,
        @JvmField val isSplitHalf: Boolean
    ) {
        @JvmField val tmdbSeason: Int = maxOf(1, tmdbSeason)
        @JvmField val episodeOffset: Int = maxOf(0, episodeOffset)
    }

    class ArtworkResult @JvmOverloads constructor(
        tmdbId: String?,
        mediaType: String?,
        backdropUrl: String?,
        backdropOriginalUrl: String?,
        logoUrl: String?,
        localizedWebLogoTitle: String?,
        @JvmField val simplifiedLogo: Boolean,
        @JvmField val width: Int,
        @JvmField val height: Int,
        @JvmField val fetchedAtMs: Long,
        seasonNumber: Int = 0,
        seasonYear: String? = "",
        seasonVoteAverage: Double = 0.0,
        seasonEpisodeCount: Int = 0,
        seasonPosterUrl: String? = "",
        seasonSpans: List<SeasonSpan>? = Collections.emptyList(),
        overview: String? = "",
        originalLanguage: String? = "",
        contentRating: String? = ""
    ) {
        @JvmField val tmdbId: String = tmdbId ?: ""
        @JvmField val mediaType: String = mediaType ?: ""
        @JvmField val backdropUrl: String = backdropUrl ?: ""
        @JvmField val backdropOriginalUrl: String = backdropOriginalUrl ?: ""
        @JvmField val logoUrl: String = logoUrl ?: ""
        @JvmField val localizedWebLogoTitle: String = localizedWebLogoTitle ?: ""
        @JvmField val seasonNumber: Int = maxOf(0, seasonNumber)
        @JvmField val seasonYear: String = seasonYear?.trim() ?: ""
        @JvmField val seasonVoteAverage: Double =
            if (seasonVoteAverage > 0.0) seasonVoteAverage else 0.0
        @JvmField val seasonEpisodeCount: Int = maxOf(0, seasonEpisodeCount)
        @JvmField val seasonPosterUrl: String = seasonPosterUrl?.trim() ?: ""
        @JvmField val seasonSpans: List<SeasonSpan> =
            if (seasonSpans == null) Collections.emptyList()
            else Collections.unmodifiableList(ArrayList(seasonSpans))
        @JvmField val overview: String = overview?.trim() ?: ""
        @JvmField val originalLanguage: String = safeIso(originalLanguage)
        @JvmField val contentRating: String = sanitizeContentRating(contentRating)

        fun hasBackdrop(): Boolean = backdropUrl.isNotEmpty()

        fun hasLogo(): Boolean = logoUrl.isNotEmpty()

        fun hasAnyArtwork(): Boolean = hasBackdrop() || hasLogo()

        fun withLogo(url: String?, simplified: Boolean): ArtworkResult =
            ArtworkResult(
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
                seasonSpans,
                overview,
                originalLanguage
            )
    }

    class ApiJsonResponse @JvmOverloads constructor(
        @JvmField val statusCode: Int,
        @JvmField val body: String?,
        @JvmField val transientFailure: Boolean,
        @JvmField val interrupted: Boolean = false
    ) {
        val isSuccessJson: Boolean
            get() =
            !transientFailure && statusCode in 200..299 && body != null

        val isDefinitiveNotFound: Boolean
            get() =
            !transientFailure && statusCode == 404
    }

    private class FetchOutcome(
        val result: ArtworkResult?,
        val definitiveEmpty: Boolean,
        val interrupted: Boolean
    )

    class SourceHints @JvmOverloads constructor(
        areaCode: String?,
        @JvmField val explicitKind: Int,
        seasonNumber: Int = 0,
        episodeCount: Int = 0,
        @JvmField val animationPreference: Int = ANIM_UNKNOWN
    ) {
        @JvmField val areaCode: String = areaCode?.trim()?.uppercase(Locale.ROOT) ?: ""
        @JvmField val seasonNumber: Int = maxOf(0, seasonNumber)
        @JvmField val episodeCount: Int = maxOf(0, episodeCount)
    }

    fun interface SimplifiedLogoProbe {
        fun find(title: String?): String?
    }

    fun interface GalleryLogoProbe {
        fun find(mediaType: String?, tmdbId: String?): String?
    }

    private val ARTWORK_CACHE = LruCache<String, ArtworkResult>(128)
    private val SEASON_EP_TITLES_CACHE = LruCache<String, Map<Int, String>>(96)
    private val LOCALIZED_LOGOS = LruCache<ArtworkResult, ArtworkResult>(128)
    private val LOCALE_FLIGHT = SingleFlight<ArtworkResult>()
    private val NEGATIVE_CACHE_UNTIL = ConcurrentHashMap<String, Long>()
    private val IN_FLIGHT = SingleFlight<FetchOutcome>()

    @JvmField val GOOD_HOST_IP = ConcurrentHashMap<String, InetAddress>()
    @JvmField val LAST_HOST_IP = ConcurrentHashMap<String, InetAddress>()
    @JvmField val BAD_HOST_IP_UNTIL = ConcurrentHashMap<String, Long>()

    @Volatile
    @JvmField
    var lastProbeError: String = ""

    @Volatile
    private var tmdbOkClient: OkHttpClient? = null

    @JvmStatic
    fun getTmdbOkHttpClient(): OkHttpClient {
        tmdbOkClient?.let { return it }
        synchronized(this) {
            tmdbOkClient?.let { return it }
            Cms.ensureApi23RootTrust()
            val dohDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                if (shouldUseDohForHost(hostname)) {
                    val doh = Cms.resolveViaDoh(hostname)
                    if (doh.isNotEmpty()) {
                        val ordered = ArrayList<InetAddress>()
                        val seen = LinkedHashSet<String>()
                        val lower = hostname.lowercase(Locale.ROOT)
                        val now = System.currentTimeMillis()
                        val good = GOOD_HOST_IP[lower]
                        if (good != null &&
                            !TvTmdbHttpSupport.isBadIp(lower, good, now) &&
                            seen.add(good.hostAddress ?: "")
                        ) {
                            ordered.add(good)
                        }
                        for (ip in doh) {
                            if (ip != null &&
                                !TvTmdbHttpSupport.isBadIp(lower, ip, now) &&
                                seen.add(ip.hostAddress ?: "")
                            ) {
                                ordered.add(ip)
                            }
                        }
                        if (ordered.isEmpty()) {
                            ordered.addAll(doh)
                        }
                        return ordered
                    }
                }
                return Dns.SYSTEM.lookup(hostname)
                }
            }
            val b =
                com.poixtig.kino.core.KinoHttpClient.baseClient().newBuilder()
                    .dns(dohDns)
                    .connectTimeout(3200, TimeUnit.MILLISECONDS)
                    .readTimeout(4200, TimeUnit.MILLISECONDS)
                    .writeTimeout(3200, TimeUnit.MILLISECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
            if (Build.VERSION.SDK_INT < 24) {
                try {
                    val sslPair = CmsTlsAndCookieSupport.buildCompositeIsrgSslPair()
                    if (sslPair != null) {
                        b.sslSocketFactory(sslPair.first, sslPair.second)
                    }
                } catch (_: Throwable) {
                }
            }
            return b.build().also { tmdbOkClient = it }
        }
    }

    @JvmStatic
    fun getLastProbeError(): String = lastProbeError

    @JvmStatic
    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    @JvmStatic
    fun getApiKey(ctx: Context?): String {
        if (ctx == null) return ""
        val direct = (prefs(ctx).getString(KEY_API_KEY, "") ?: "").trim()
        if (direct.length >= 16) return direct
        val legacy = TmdbArtwork.readStoredCredential(ctx)
        return if (legacy.length >= 16) legacy else direct
    }

    @JvmStatic
    fun hasValidApiKey(ctx: Context?): Boolean = getApiKey(ctx).length >= 16

    @JvmStatic
    fun getApiProxy(ctx: Context?): String {
        if (ctx == null) return ""
        return normalizeProxyBase(prefs(ctx).getString(KEY_API_PROXY, ""))
    }

    @JvmStatic
    fun getImageProxy(ctx: Context?): String {
        if (ctx == null) return ""
        return normalizeProxyBase(prefs(ctx).getString(KEY_IMAGE_PROXY, ""))
    }

    @JvmStatic
    fun getApiBaseUrl(ctx: Context?): String {
        val proxy = getApiProxy(ctx)
        return if (proxy.isEmpty()) DEFAULT_API_BASE else proxy
    }

    @JvmStatic
    fun getImageBaseUrl(ctx: Context?): String {
        val proxy = getImageProxy(ctx)
        return if (proxy.isEmpty()) DEFAULT_IMAGE_BASE else proxy
    }

    @JvmStatic
    fun normalizeProxyBase(raw: String?): String =
        KinoSeriesMetadataExtractor.normalizeProxyBase(raw)

    @JvmStatic
    fun saveConfig(ctx: Context?, apiKey: String?, apiProxy: String?, imageProxy: String?) {
        if (ctx == null) return
        val cleanKey = apiKey?.trim() ?: ""
        val cleanApiProxy = normalizeProxyBase(apiProxy)
        val cleanImgProxy = normalizeProxyBase(imageProxy)
        prefs(ctx)
            .edit()
            .putString(KEY_API_KEY, cleanKey)
            .putString(KEY_API_PROXY, cleanApiProxy)
            .putString(KEY_IMAGE_PROXY, cleanImgProxy)
            .apply()
        clearCache()
    }

    @JvmStatic
    fun trimMemory(level: Int) {
        val now = System.currentTimeMillis()
        for ((k, until) in NEGATIVE_CACHE_UNTIL) {
            if (until <= now) NEGATIVE_CACHE_UNTIL.remove(k, until)
        }
        for ((k, until) in BAD_HOST_IP_UNTIL) {
            if (until <= now) BAD_HOST_IP_UNTIL.remove(k, until)
        }
        val severe =
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (severe) {
            SEASON_EP_TITLES_CACHE.evictAll()
            LOCALIZED_LOGOS.trimToSize(32)
            ARTWORK_CACHE.trimToSize(48)
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        ) {
            SEASON_EP_TITLES_CACHE.trimToSize(32)
        }
    }

    @JvmStatic
    fun peekCachedOriginalLanguage(tmdbId: String?): String {
        val id = tmdbId?.trim().orEmpty()
        if (id.isEmpty()) return ""
        return try {
            for (art in ARTWORK_CACHE.snapshot().values) {
                if (art != null && art.tmdbId == id && art.originalLanguage.isNotEmpty()) {
                    return art.originalLanguage
                }
            }
            ""
        } catch (_: Throwable) {
            ""
        }
    }

    @JvmStatic
    fun clearCache() {
        ARTWORK_CACHE.evictAll()
        SEASON_EP_TITLES_CACHE.evictAll()
        LOCALIZED_LOGOS.evictAll()
        NEGATIVE_CACHE_UNTIL.clear()
        GOOD_HOST_IP.clear()
        LAST_HOST_IP.clear()
        BAD_HOST_IP_UNTIL.clear()
        ImmersivePoster.clearBundleCache()
        ImmersivePoster.clearArtworkCaches()
    }

    @JvmStatic
    fun statusSummary(ctx: Context?): String {
        if (ctx == null || !hasValidApiKey(ctx)) {
            return "未配置 Key（可选：配置后直出官方剧照与透明艺术字 ClearLogo，内置 DoH 防污染）"
        }
        val key = getApiKey(ctx)
        val masked =
            if (key.length > 8) "${key.substring(0, 4)}****${key.substring(key.length - 4)}"
            else "已配置"
        val apiProxy = getApiProxy(ctx)
        val imgProxy = getImageProxy(ctx)
        return if (apiProxy.isNotEmpty() || imgProxy.isNotEmpty()) {
            "已启用（Key: $masked · 已配置反代域名）"
        } else {
            "已启用（Key: $masked · 直连 + DoH 防污染）"
        }
    }

    @JvmStatic
    fun rewriteImageUrl(ctx: Context?, urlStr: String?): String {
        if (urlStr.isNullOrBlank()) return ""
        val trimmed = urlStr.trim()
        if (ctx == null) return trimmed
        val proxy = getImageProxy(ctx)
        if (proxy.isEmpty()) return trimmed
        if (trimmed.startsWith("$DEFAULT_IMAGE_BASE/")) {
            return proxy + trimmed.substring(DEFAULT_IMAGE_BASE.length)
        }
        return trimmed
    }

    @JvmStatic
    fun normalizeAreaToIso(area: String?, genre: String?): String =
        KinoSeriesMetadataExtractor.normalizeAreaToIso(area, genre)

    private val RX_EPISODE_FILENAME_TV = Regex("(?:^|[^a-z0-9])s\\d{1,2}[._\\- ]?e\\d{1,3}(?:[^a-z0-9]|$)|(?:^|[^a-z0-9])ep?\\d{1,3}(?:[^a-z0-9]|$)|第\\s*\\d+\\s*[集话話]|全\\s*\\d+\\s*集")
    private val RX_EMBEDDED_YEAR = Regex("(?:^|\\D)((?:19[3-9]|20[0-3])\\d)(?:\\D|$)")

    @JvmStatic
    fun extractSourceHints(item: Cms.Video?, likelyTvSeries: Boolean): SourceHints {
        if (item == null) return SourceHints("", KIND_UNKNOWN)
        val areaCode = normalizeAreaToIso(item.area, item.genre)
        var epCount = 0
        var episodeSignalsTv = false
        val epSampleText = StringBuilder()
        for (line in item.lines) {
            if (line.episodes.size > epCount) {
                epCount = line.episodes.size
            }
            var inspected = 0
            for (ep in line.episodes) {
                if (inspected >= 3) break
                val epName = ep.name?.trim().orEmpty()
                if (epName.isNotEmpty()) {
                    epSampleText.append(' ').append(epName)
                    val epLow = epName.lowercase(Locale.ROOT)
                    if (RX_EPISODE_FILENAME_TV.containsMatchIn(epLow)) {
                        episodeSignalsTv = true
                    }
                    inspected++
                }
            }
        }
        val metaText =
            ("${item.genre ?: ""} ${item.tag ?: ""} ${item.remarks ?: ""} ${item.title ?: ""} $epSampleText")
                .lowercase(Locale.ROOT)
        val inferredSeason = TvSeriesScraper.inferVideoSeasonNumber(item)
        val mentionsMovie =
            metaText.contains("电影") ||
                metaText.contains("剧场版") ||
                metaText.contains("大电影") ||
                metaText.contains("影院版") ||
                metaText.contains("movie") ||
                metaText.contains("film") ||
                metaText.contains("正片")
        val mentionsTv =
            metaText.contains("电视剧") ||
                metaText.contains("连续剧") ||
                metaText.contains("剧集") ||
                metaText.contains("日剧") ||
                metaText.contains("韩剧") ||
                metaText.contains("美剧") ||
                metaText.contains("国产剧") ||
                metaText.contains("英剧") ||
                metaText.contains("泰剧") ||
                metaText.contains("港剧") ||
                metaText.contains("台剧") ||
                metaText.contains("番剧") ||
                metaText.contains("综艺") ||
                metaText.contains("更新至") ||
                metaText.contains("全集") ||
                RX_EPISODE_COUNT_META.matcher(metaText).matches()
        val kind =
            when {
                epCount > 1 || inferredSeason > 0 || episodeSignalsTv -> KIND_TV
                mentionsMovie && !mentionsTv -> KIND_MOVIE
                mentionsTv && !mentionsMovie -> KIND_TV
                epCount == 1 && !likelyTvSeries -> KIND_MOVIE
                else -> KIND_UNKNOWN
            }
        val mentionsAnimation =
            metaText.contains("动漫") ||
                metaText.contains("动画") ||
                metaText.contains("番剧") ||
                metaText.contains("日漫") ||
                metaText.contains("国漫") ||
                metaText.contains("美漫") ||
                metaText.contains("韩漫") ||
                metaText.contains("ova") ||
                metaText.contains("oad") ||
                metaText.contains("anime") ||
                metaText.contains("animation") ||
                metaText.contains("cartoon")
        val mentionsLiveAction =
            metaText.contains("真人") ||
                metaText.contains("日剧") ||
                metaText.contains("韩剧") ||
                metaText.contains("美剧") ||
                metaText.contains("国产剧") ||
                metaText.contains("陆剧") ||
                metaText.contains("英剧") ||
                metaText.contains("泰剧") ||
                metaText.contains("港剧") ||
                metaText.contains("台剧") ||
                metaText.contains("电视剧") ||
                metaText.contains("连续剧") ||
                metaText.contains("live action") ||
                metaText.contains("live-action")
        val animPref =
            when {
                mentionsAnimation && !mentionsLiveAction -> ANIM_PREFER
                mentionsLiveAction && !mentionsAnimation -> ANIM_AVOID
                else -> ANIM_UNKNOWN
            }
        return SourceHints(areaCode, kind, maxOf(0, inferredSeason), epCount, animPref)
    }

    @JvmStatic
    fun resolveArtwork(
        ctx: Context?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean
    ): ArtworkResult? = resolveArtwork(ctx, cleanTitle, cleanYear, likelyTvSeries, null)

    @JvmStatic
    fun resolveArtwork(
        ctx: Context?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>?
    ): ArtworkResult? = resolveArtwork(ctx, null, cleanTitle, cleanYear, likelyTvSeries, altTitles)

    @JvmStatic
    fun resolveArtwork(
        ctx: Context?,
        item: Cms.Video?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>?
    ): ArtworkResult? {
        if (ctx == null || !hasValidApiKey(ctx)) return null
        val hints = extractSourceHints(item, likelyTvSeries)
        val rawTitle =
            if (item != null && !item.title.isNullOrBlank()) item.title else cleanTitle
        val parsedRaw = TvSeriesScraper.parseScrapeQuery(rawTitle)
        val parsedClean =
            if (rawTitle != null && rawTitle == cleanTitle) parsedRaw
            else TvSeriesScraper.parseScrapeQuery(cleanTitle)
        val inferredSeason =
            when {
                hints.seasonNumber > 0 -> hints.seasonNumber
                parsedClean.seasonNumber > 0 -> parsedClean.seasonNumber
                else -> parsedRaw.seasonNumber
            }
        var embeddedTmdbId =
            if (parsedRaw.embeddedTmdbId.isNotEmpty()) parsedRaw.embeddedTmdbId
            else parsedClean.embeddedTmdbId
        var embeddedImdbId =
            if (parsedRaw.embeddedImdbId.isNotEmpty()) parsedRaw.embeddedImdbId
            else parsedClean.embeddedImdbId
        if (embeddedTmdbId.isEmpty() &&
            embeddedImdbId.isEmpty() &&
            item != null &&
            item.lines.isNotEmpty()
        ) {
            val firstLine = item.lines[0]
            if (firstLine.name != null) {
                embeddedTmdbId = TvSeriesScraper.extractEmbeddedTmdbId(firstLine.name)
                embeddedImdbId = TvSeriesScraper.extractEmbeddedImdbId(firstLine.name)
            }
        }
        // Direct embedded-ID fast path (zero fuzzy-search drift when filename/folder carries ID)
        if (embeddedTmdbId.isNotEmpty()) {
            val preferTv =
                hints.explicitKind == KIND_TV ||
                    (hints.explicitKind != KIND_MOVIE && likelyTvSeries)
            var direct =
                resolveArtworkById(
                    ctx,
                    if (preferTv) "tv" else "movie",
                    embeddedTmdbId,
                    cleanTitle,
                    inferredSeason
                )
            if (direct == null && hints.explicitKind == KIND_UNKNOWN) {
                direct =
                    resolveArtworkById(
                        ctx,
                        if (preferTv) "movie" else "tv",
                        embeddedTmdbId,
                        cleanTitle,
                        inferredSeason
                    )
            }
            if (direct != null) {
                return preferSimplifiedLogo(
                    direct,
                    cleanTitle,
                    { mediaType, id -> TvPublicLogoGallery.findSimplifiedLogoById(mediaType, id) },
                    { title -> TvClearLogoResolver.probeSimplifiedLogo(title) }
                )
            }
        } else if (embeddedImdbId.isNotEmpty()) {
            val byImdb =
                resolveArtworkByImdbId(
                    ctx,
                    embeddedImdbId,
                    likelyTvSeries,
                    hints.explicitKind,
                    cleanTitle,
                    inferredSeason
                )
            if (byImdb != null) {
                return preferSimplifiedLogo(
                    byImdb,
                    cleanTitle,
                    { mediaType, id -> TvPublicLogoGallery.findSimplifiedLogoById(mediaType, id) },
                    { title -> TvClearLogoResolver.probeSimplifiedLogo(title) }
                )
            }
        }
        var mergedAlts = altTitles
        val bilingualAlt =
            if (parsedRaw.altTitle.isNotEmpty()) parsedRaw.altTitle else parsedClean.altTitle
        if (bilingualAlt.isNotEmpty()) {
            val combined = ArrayList<String>()
            if (altTitles != null) combined.addAll(altTitles)
            combined.add(bilingualAlt)
            mergedAlts = combined
        }
        var effectiveYear = cleanYear
        if (parseYearInt(effectiveYear) == 0 && item != null) {
            val yearSources = ArrayList<String>(4)
            item.year?.let { yearSources.add(it) }
            item.title?.let { yearSources.add(it) }
            item.remarks?.let { yearSources.add(it) }
            item.lines.firstOrNull()?.episodes?.firstOrNull()?.name?.let { yearSources.add(it) }
            for (src in yearSources) {
                val m = RX_EMBEDDED_YEAR.find(src)
                if (m != null) {
                    effectiveYear = m.groupValues[1]
                    break
                }
            }
        }
        val strippedSeasonTitle = stripSeasonQualifier(cleanTitle).trim()
        if (inferredSeason > 0 && strippedSeasonTitle.length >= 2 && strippedSeasonTitle != cleanTitle?.trim()) {
            val combined = ArrayList<String>()
            if (mergedAlts != null) combined.addAll(mergedAlts)
            if (!combined.contains(strippedSeasonTitle)) combined.add(strippedSeasonTitle)
            mergedAlts = combined
        }
        val longRunning = hints.episodeCount >= 45 || isLongRunningTitle(cleanTitle)
        val metadata =
            resolveMetadataWithConfig(
                getApiKey(ctx),
                getApiBaseUrl(ctx),
                getImageBaseUrl(ctx),
                cleanTitle,
                effectiveYear,
                likelyTvSeries,
                mergedAlts,
                hints.areaCode,
                hints.explicitKind,
                inferredSeason,
                longRunning,
                hints.animationPreference
            )
        return preferSimplifiedLogo(
            metadata,
            cleanTitle,
            { mediaType, id -> TvPublicLogoGallery.findSimplifiedLogoById(mediaType, id) },
            { title -> TvClearLogoResolver.probeSimplifiedLogo(title) }
        )
    }

    @JvmStatic
    fun resolveArtworkByImdbId(
        ctx: Context?,
        imdbId: String?,
        likelyTvSeries: Boolean,
        explicitKind: Int,
        displayedTitle: String?,
        targetSeason: Int
    ): ArtworkResult? {
        if (ctx == null || imdbId == null || !RX_IMDB_TT.matcher(imdbId.trim()).matches()) {
            return null
        }
        val apiKey = getApiKey(ctx)
        if (apiKey.length < 16) return null
        val cleanApiBase = normalizeProxyBase(getApiBaseUrl(ctx))
        val apiBase = if (cleanApiBase.isEmpty()) DEFAULT_API_BASE else cleanApiBase
        val bearer = isBearerToken(apiKey)
        try {
            val url =
                "$apiBase/3/find/${imdbId.trim().lowercase(Locale.ROOT)}" +
                    "?external_source=imdb_id&language=zh-CN" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(apiKey, "UTF-8")}"
            val res = httpGetApiJsonDetailed(url, if (bearer) apiKey else "", 2200, 2800)
            if (res == null || !res.isSuccessJson || res.body == null || !res.body.trim().startsWith("{")) {
                return null
            }
            val root = JSONObject(res.body)
            val tvArr = root.optJSONArray("tv_results")
            val mvArr = root.optJSONArray("movie_results")
            val preferTv =
                explicitKind == KIND_TV || (explicitKind != KIND_MOVIE && likelyTvSeries)
            val first = if (preferTv) tvArr else mvArr
            val firstType = if (preferTv) "tv" else "movie"
            val second = if (preferTv) mvArr else tvArr
            val secondType = if (preferTv) "movie" else "tv"
            if (first != null && first.length() > 0) {
                val id = first.optJSONObject(0)?.optLong("id", 0L) ?: 0L
                if (id > 0L) {
                    return resolveArtworkById(ctx, firstType, id.toString(), displayedTitle, targetSeason)
                }
            }
            if (explicitKind == KIND_UNKNOWN && second != null && second.length() > 0) {
                val id = second.optJSONObject(0)?.optLong("id", 0L) ?: 0L
                if (id > 0L) {
                    return resolveArtworkById(ctx, secondType, id.toString(), displayedTitle, targetSeason)
                }
            }
        } catch (_: Throwable) {
        }
        return null
    }

    @JvmStatic
    fun preferSimplifiedLogo(
        metadata: ArtworkResult?,
        displayTitle: String?,
        probe: SimplifiedLogoProbe
    ): ArtworkResult? = preferSimplifiedLogo(metadata, displayTitle, { _, _ -> "" }, probe)

    @JvmStatic
    fun preferSimplifiedLogo(
        metadata: ArtworkResult?,
        displayTitle: String?,
        gallery: GalleryLogoProbe,
        web: SimplifiedLogoProbe
    ): ArtworkResult? {
        if (metadata == null || metadata.simplifiedLogo) return metadata
        LOCALIZED_LOGOS.get(metadata)?.let { return it }
        val query =
            if (metadata.localizedWebLogoTitle.isEmpty()) displayTitle ?: ""
            else metadata.localizedWebLogoTitle
        return try {
            LOCALE_FLIGHT.get(
                "${metadata.mediaType}#${metadata.tmdbId}#$query#${metadata.logoUrl}"
            ) {
                LOCALIZED_LOGOS.get(metadata)?.let { return@get it }
                var replacement = gallery.find(metadata.mediaType, metadata.tmdbId)
                if (isCallerCancelled(RequestScope.current())) return@get null
                val galleryUnavailable = replacement == null
                if (galleryUnavailable || replacement.isNullOrEmpty()) {
                    replacement = try {
                        web.find(query)
                    } catch (_: RuntimeException) {
                        null
                    }
                }
                if (isCallerCancelled(RequestScope.current())) return@get null
                val noReplacement = replacement.isNullOrEmpty()
                if (galleryUnavailable && noReplacement) {
                    // A temporary outage cannot make an English or regionless logo the
                    // persisted selection. Keep the backdrop and allow the next lookup.
                    return@get if (metadata.hasLogo()) metadata.withLogo("", false) else metadata
                }
                if (replacement == null) return@get metadata
                val selected =
                    if (noReplacement) metadata else metadata.withLogo(replacement, true)
                LOCALIZED_LOGOS.put(metadata, selected)
                selected
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Exception) {
            if (metadata.hasLogo()) metadata.withLogo("", false) else metadata
        }
    }

    /**
     * Fetches TMDB backdrop, season poster, and ClearLogo directly from a verified TMDB ID
     * (e.g., after manual scrape selection), guaranteeing 100% single-ID binding with zero
     * title-search drift.
     */
    @JvmStatic
    fun resolveArtworkById(
        ctx: Context?,
        mediaType: String?,
        tmdbId: String?,
        displayedTitle: String?,
        targetSeason: Int
    ): ArtworkResult? {
        if (ctx == null || tmdbId.isNullOrBlank()) return null
        val apiKey = getApiKey(ctx)
        if (apiKey.length < 16) return null
        val cleanType = if ("movie".equals(mediaType, ignoreCase = true)) "movie" else "tv"
        val cleanId = tmdbId.trim()
        if (!RX_DIGITS_ONLY.matcher(cleanId).matches()) return null
        val cleanApiBase = normalizeProxyBase(getApiBaseUrl(ctx))
        val apiBase = if (cleanApiBase.isEmpty()) DEFAULT_API_BASE else cleanApiBase
        val cleanImageBase = normalizeProxyBase(getImageBaseUrl(ctx))
        val imageBase = if (cleanImageBase.isEmpty()) DEFAULT_IMAGE_BASE else cleanImageBase
        val bearer = isBearerToken(apiKey)
        return try {
            val ratingAppend = if ("movie" == cleanType) "release_dates" else "content_ratings"
            val detailUrl =
                "$apiBase/3/$cleanType/$cleanId" +
                    "?language=zh-CN&append_to_response=images,translations,$ratingAppend" +
                    "&include_image_language=zh,en,null,cn,ja" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(apiKey, "UTF-8")}"
            val detailRes = httpGetApiJsonDetailed(detailUrl, if (bearer) apiKey else "", 2400, 3200)
            if (detailRes == null || !detailRes.isSuccessJson || !hasValidTmdbDetailJson(detailRes.body)) {
                return null
            }
            val trimmedTitle = displayedTitle?.trim() ?: ""
            val parsed =
                parseTmdbDetailsJson(
                    cleanId,
                    cleanType,
                    detailRes.body,
                    imageBase,
                    trimmedTitle,
                    trimmedTitle,
                    maxOf(0, targetSeason)
                )
            if (parsed != null && parsed.hasAnyArtwork()) parsed else null
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    @JvmOverloads
    fun resolveArtworkWithConfig(
        rawApiKey: String?,
        rawApiBase: String?,
        rawImageBase: String?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>? = null
    ): ArtworkResult? {
        val result =
            resolveMetadataWithConfig(
                rawApiKey,
                rawApiBase,
                rawImageBase,
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                altTitles
            )
        return if (result != null && result.hasAnyArtwork()) result else null
    }

    @JvmStatic
    fun resolveMetadataWithConfig(
        rawApiKey: String?,
        rawApiBase: String?,
        rawImageBase: String?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>?
    ): ArtworkResult? =
        resolveMetadataWithConfig(
            rawApiKey,
            rawApiBase,
            rawImageBase,
            cleanTitle,
            cleanYear,
            likelyTvSeries,
            altTitles,
            "",
            KIND_UNKNOWN
        )

    @JvmStatic
    fun resolveMetadataWithConfig(
        rawApiKey: String?,
        rawApiBase: String?,
        rawImageBase: String?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>?,
        areaCode: String?,
        explicitKind: Int
    ): ArtworkResult? =
        resolveMetadataWithConfig(
            rawApiKey,
            rawApiBase,
            rawImageBase,
            cleanTitle,
            cleanYear,
            likelyTvSeries,
            altTitles,
            areaCode,
            explicitKind,
            TvSeriesScraper.parseScrapeQuery(cleanTitle).seasonNumber
        )

    @JvmStatic
    fun resolveMetadataWithConfig(
        rawApiKey: String?,
        rawApiBase: String?,
        rawImageBase: String?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>?,
        areaCode: String?,
        explicitKind: Int,
        targetSeason: Int
    ): ArtworkResult? =
        resolveMetadataWithConfig(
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
            isLongRunningTitle(cleanTitle)
        )

    @JvmStatic
    @JvmOverloads
    fun resolveMetadataWithConfig(
        rawApiKey: String?,
        rawApiBase: String?,
        rawImageBase: String?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>?,
        areaCode: String?,
        explicitKind: Int,
        targetSeason: Int,
        longRunningHint: Boolean,
        animationPreference: Int = ANIM_UNKNOWN
    ): ArtworkResult? {
        val apiKey = rawApiKey?.trim() ?: ""
        if (apiKey.length < 16) return null
        if (cleanTitle.isNullOrBlank()) return null
        val cleanApiBase = normalizeProxyBase(rawApiBase)
        val apiBase = if (cleanApiBase.isEmpty()) DEFAULT_API_BASE else cleanApiBase
        val cleanImageBase = normalizeProxyBase(rawImageBase)
        val imageBase = if (cleanImageBase.isEmpty()) DEFAULT_IMAGE_BASE else cleanImageBase
        val title = cleanTitle.trim()
        val year = cleanYear?.trim() ?: ""
        val normArea = areaCode?.trim()?.uppercase(Locale.ROOT) ?: ""
        val safeSeason = maxOf(0, targetSeason)
        val sanitizedAlts = sanitizeAltTitles(title, altTitles)
        val altSig = if (sanitizedAlts.isEmpty()) "" else "#${sanitizedAlts[0]}"
        val hintSig =
            (if (explicitKind != KIND_UNKNOWN) "#k$explicitKind" else "") +
                (if (normArea.isNotEmpty()) "#a$normArea" else "") +
                (if (safeSeason > 0) "#s$safeSeason" else "") +
                (if (longRunningHint) "#lr" else "") +
                (if (animationPreference != ANIM_UNKNOWN) "#an$animationPreference" else "")
        val cacheKey =
            ("$title#$year#${if (likelyTvSeries) "tv" else "mv"}$hintSig$altSig")
                .lowercase(Locale.ROOT)
        val now = System.currentTimeMillis()
        val cached = ARTWORK_CACHE.get(cacheKey)
        if (isFresh(cached, now)) {
            return cached
        }
        val negUntil = NEGATIVE_CACHE_UNTIL[cacheKey]
        if (negUntil != null && negUntil > now) {
            return null
        }
        val callerScope = RequestScope.current()
        if (isCallerCancelled(callerScope)) {
            return null
        }
        return try {
            val outcome =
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
                    animationPreference
                )
            if (outcome?.result != null) {
                return outcome.result
            }
            if (outcome != null && outcome.interrupted && !isCallerCancelled(callerScope)) {
                val retry =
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
                        animationPreference
                    )
                if (retry?.result != null) {
                    return retry.result
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeAltTitles(primaryTitle: String?, raw: List<String>?): List<String> =
        KinoTmdbTitleAndLogoSupport.sanitizeAltTitles(primaryTitle, raw)

    @JvmStatic
    fun extractMainTitleHead(title: String?): String =
        KinoTmdbTitleAndLogoSupport.extractMainTitleHead(title)

    @JvmStatic
    fun extractColonPrefix(title: String?): String =
        KinoTmdbTitleAndLogoSupport.extractColonPrefix(title)

    @JvmStatic
    fun isLongRunningTitle(title: String?): Boolean =
        KinoTmdbTitleAndLogoSupport.isLongRunningTitle(title)

    @JvmStatic
    fun stripLongRunningAnimeQualifiers(title: String?): String =
        KinoTmdbTitleAndLogoSupport.stripLongRunningAnimeQualifiers(title)

    /**
     * Matches a season by its named arc/subtitle (e.g. "鬼灭之刃 刀匠村篇" -> TMDB season "刀匠村篇").
     * Returns matched seasonNumber (>0) or 0 if no named arc matches.
     */
    @JvmStatic
    fun matchSeasonByArcName(displayedTitle: String?, spans: List<SeasonSpan>?): Int {
        if (displayedTitle.isNullOrBlank() || spans.isNullOrEmpty()) {
            return 0
        }
        val normTitle = ImmersivePoster.normalizeForStrictCompare(displayedTitle)
        if (normTitle.length < 3) return 0
        var bestSeason = 0
        var bestLen = 0
        for (sp in spans) {
            if (sp == null || sp.seasonNumber <= 0 || sp.name.isEmpty()) continue
            val rawName = sp.name.trim()
            if (KinoScraperTextNormalizer.GENERIC_SEASON_NAME_PAT.matcher(rawName).matches()) {
                continue
            }
            val subArcs = KinoScraperTextNormalizer.ARC_SPLIT_PAT.split(rawName)
            for (subArc in subArcs) {
                val cleanSub = subArc?.trim() ?: ""
                if (cleanSub.isEmpty()) continue
                val normSeasonName = ImmersivePoster.normalizeForStrictCompare(cleanSub)
                val normArcCore =
                    if (normSeasonName.endsWith("篇") && normSeasonName.length >= 3) {
                        normSeasonName.substring(0, normSeasonName.length - 1)
                    } else {
                        normSeasonName
                    }
                if (normSeasonName.length >= 2 && normTitle.contains(normSeasonName)) {
                    if (normSeasonName.length > bestLen) {
                        bestLen = normSeasonName.length
                        bestSeason = sp.seasonNumber
                    }
                } else if (normArcCore.length >= 3 && normTitle.contains(normArcCore)) {
                    if (normArcCore.length > bestLen) {
                        bestLen = normArcCore.length
                        bestSeason = sp.seasonNumber
                    }
                }
            }
        }
        return bestSeason
    }

    /**
     * Maps a 1-based absolute episode number (e.g. One Piece 1050) across TMDB season spans
     * into [tmdbSeasonNumber, seasonEpisodeNumber].
     */
    @JvmStatic
    fun mapAbsoluteEpisodeToSeason(spans: List<SeasonSpan>?, absEp: Int): IntArray {
        if (spans.isNullOrEmpty() || absEp <= 0) {
            return intArrayOf(1, maxOf(1, absEp))
        }
        var cumulative = 0
        var lastRegular: SeasonSpan? = null
        for (s in spans) {
            if (s == null || s.seasonNumber <= 0 || s.episodeCount <= 0) continue
            lastRegular = s
            if (absEp <= cumulative + s.episodeCount) {
                return intArrayOf(s.seasonNumber, absEp - cumulative)
            }
            cumulative += s.episodeCount
        }
        if (lastRegular != null) {
            val overflowEp = maxOf(1, absEp - (cumulative - lastRegular.episodeCount))
            return intArrayOf(lastRegular.seasonNumber, overflowEp)
        }
        return intArrayOf(1, absEp)
    }

    /**
     * Detects when TMDB merges two broadcast seasons into one TMDB season (e.g. Spy x Family /
     * Mushoku Tensei S1=24-25 eps while source splits into S1=12 + S2=12-13).
     * Returns a [MergedSeasonPlan] if split-half mapping applies, or null for standard 1:1 season mapping.
     */
    @JvmStatic
    fun resolveMergedSeasonSplit(
        spans: List<SeasonSpan>?,
        requestedSeason: Int,
        sourceEpisodeCount: Int,
        sourceYear: String?
    ): MergedSeasonPlan? {
        if (spans.isNullOrEmpty() || requestedSeason < 2 || sourceEpisodeCount < 4) {
            return null
        }
        val regular = ArrayList<SeasonSpan>()
        for (s in spans) {
            if (s != null && s.seasonNumber > 0 && s.episodeCount > 0) {
                regular.add(s)
            }
        }
        if (regular.isEmpty()) return null
        // Case A: TMDB has fewer seasons than requestedSeason
        val exact = regular.firstOrNull { it.seasonNumber == requestedSeason }
        if (exact == null) {
            val last = regular[regular.size - 1]
            if (last.episodeCount >= sourceEpisodeCount + 4) {
                val offset = maxOf(0, last.episodeCount - sourceEpisodeCount)
                return MergedSeasonPlan(last.seasonNumber, offset, true)
            }
            return null
        }
        // Case B: TMDB has Season 2 too, but Season (requestedSeason - 1) has ~2x sourceEpisodeCount
        // AND sourceYear matches Season (requestedSeason - 1)'s airYear (earlier than exact.airYear).
        val prev = regular.firstOrNull { it.seasonNumber == requestedSeason - 1 }
        if (prev != null && prev.episodeCount >= sourceEpisodeCount * 2 - 3) {
            val srcY = parseYearInt(ImmersivePoster.extractFourDigitYear(sourceYear))
            val prevY = parseYearInt(prev.airYear)
            val exactY = parseYearInt(exact.airYear)
            val yearFitsPrev =
                srcY > 0 &&
                    prevY > 0 &&
                    abs(srcY - prevY) <= 1 &&
                    (exactY <= 0 || srcY < exactY)
            if (yearFitsPrev) {
                val offset = maxOf(0, prev.episodeCount - sourceEpisodeCount)
                return MergedSeasonPlan(prev.seasonNumber, offset, true)
            }
        }
        return null
    }

    @JvmStatic
    fun fetchTmdbSeasonEpisodeTitlesCached(
        ctx: Context?,
        tmdbId: String?,
        seasonNumber: Int
    ): Map<Int, String> {
        val empty = Collections.emptyMap<Int, String>()
        if (ctx == null || tmdbId.isNullOrBlank() || seasonNumber <= 0) {
            return empty
        }
        val key = getApiKey(ctx)
        if (key.length < 16) return empty
        val cKey = "${tmdbId.trim()}#s$seasonNumber"
        SEASON_EP_TITLES_CACHE.get(cKey)?.let { return it }
        val out = LinkedHashMap<Int, String>()
        try {
            var apiBase = getApiBaseUrl(ctx)
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length - 1)
            val pathPrefix = if (apiBase.endsWith("/3")) "" else "/3"
            val bearer = isBearerToken(key)
            val url =
                "$apiBase$pathPrefix/tv/${tmdbId.trim()}/season/$seasonNumber?language=zh-CN" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(key, "UTF-8")}"
            val res = httpGetApiJsonDetailed(url, if (bearer) key else "", 2200, 2800)
            if (res != null && res.isSuccessJson && res.body != null && res.body.trim().startsWith("{")) {
                val root = JSONObject(res.body)
                val eps = root.optJSONArray("episodes")
                if (eps != null) {
                    for (i in 0 until eps.length()) {
                        val ep = eps.optJSONObject(i) ?: continue
                        val num = ep.optInt("episode_number", i + 1)
                        val name = ep.optString("name", "").trim()
                        if (num > 0 && name.isNotEmpty()) {
                            out[num] = name
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        if (out.isNotEmpty()) {
            SEASON_EP_TITLES_CACHE.put(cKey, out)
        }
        return out
    }

    @JvmStatic
    fun extractAnimeShortPrefix(title: String?): String =
        KinoTmdbTitleAndLogoSupport.extractAnimeShortPrefix(title)

    /**
     * CJK / alphanumeric 2-character shingle Dice similarity (0..100).
     * Used only for longer titles (len >= 5) so short near-homographs stay strictly blocked.
     */
    @JvmStatic
    fun cjkBigramSimilarity(a: String?, b: String?): Int =
        KinoTmdbSearchScorer.cjkBigramSimilarity(a, b)

    @Throws(Exception::class)
    private fun executeInFlight(
        cacheKey: String,
        apiBase: String,
        imageBase: String,
        apiKey: String,
        title: String,
        year: String,
        likelyTvSeries: Boolean,
        altTitles: List<String>,
        areaCode: String,
        explicitKind: Int,
        targetSeason: Int,
        longRunningHint: Boolean,
        animationPreference: Int
    ): FetchOutcome? =
        IN_FLIGHT.get(cacheKey) {
            val recheck = ARTWORK_CACHE.get(cacheKey)
            val cur = System.currentTimeMillis()
            if (isFresh(recheck, cur)) {
                return@get FetchOutcome(recheck, false, false)
            }
            val neg = NEGATIVE_CACHE_UNTIL[cacheKey]
            if (neg != null && neg > cur) {
                return@get FetchOutcome(null, false, false)
            }
            val flightScope = RequestScope.current()
            if (isCallerCancelled(flightScope)) {
                return@get FetchOutcome(null, false, true)
            }
            val fetched =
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
                    animationPreference
                )
            if (fetched.result != null && !isCallerCancelled(flightScope)) {
                ARTWORK_CACHE.put(cacheKey, fetched.result)
                NEGATIVE_CACHE_UNTIL.remove(cacheKey)
                return@get fetched
            }
            if (fetched.definitiveEmpty &&
                !fetched.interrupted &&
                !isCallerCancelled(flightScope)
            ) {
                if (NEGATIVE_CACHE_UNTIL.size > 256) NEGATIVE_CACHE_UNTIL.clear()
                NEGATIVE_CACHE_UNTIL[cacheKey] = cur + NEGATIVE_TTL_MS
            }
            fetched
        }

    private fun isFresh(result: ArtworkResult?, now: Long): Boolean =
        // A confirmed identity with no API artwork is still usable for the regional gallery.
        result != null &&
            now - result.fetchedAtMs < (if (result.hasAnyArtwork()) CACHE_TTL_MS else NEGATIVE_TTL_MS)

    @JvmStatic
    fun isCallerCancelled(scope: RequestScope?): Boolean =
        Thread.currentThread().isInterrupted || (scope != null && scope.cancelled)

    private fun hasValidTmdbSearchResults(json: String?): Boolean {
        if (json == null) return false
        val trimmed = json.trim()
        if (!trimmed.startsWith("{")) return false
        return try {
            JSONObject(trimmed).optJSONArray("results") != null
        } catch (_: JSONException) {
            false
        }
    }

    private fun hasValidTmdbDetailJson(json: String?): Boolean {
        if (json == null) return false
        val trimmed = json.trim()
        if (!trimmed.startsWith("{")) return false
        return try {
            val root = JSONObject(trimmed)
            root.has("id") && !root.isNull("id") && root.optJSONObject("images") != null
        } catch (_: JSONException) {
            false
        }
    }

    private fun fetchArtworkUncached(
        apiBase: String,
        imageBase: String,
        apiKey: String,
        title: String,
        year: String,
        likelyTvSeries: Boolean,
        altTitles: List<String>?,
        areaCode: String,
        explicitKind: Int,
        targetSeason: Int,
        longRunningHint: Boolean,
        animationPreference: Int
    ): FetchOutcome {
        val callerScope = RequestScope.current()
        val bearer = isBearerToken(apiKey)
        try {
            val searchUrl =
                "$apiBase/3/search/multi?query=${URLEncoder.encode(title, "UTF-8")}" +
                    "&language=zh-CN&include_adult=false" +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(apiKey, "UTF-8")}"
            val searchRes = httpGetApiJsonDetailed(searchUrl, if (bearer) apiKey else "", 2200, 2600)
            if (searchRes.transientFailure) {
                return FetchOutcome(
                    null,
                    false,
                    searchRes.interrupted || isCallerCancelled(callerScope)
                )
            }
            if (searchRes.isDefinitiveNotFound) {
                val intr = isCallerCancelled(callerScope)
                return FetchOutcome(null, !intr, intr)
            }
            if (!searchRes.isSuccessJson || !hasValidTmdbSearchResults(searchRes.body)) {
                return FetchOutcome(null, false, isCallerCancelled(callerScope))
            }
            var best =
                parseTmdbSearchBest(
                    searchRes.body,
                    title,
                    year,
                    likelyTvSeries,
                    areaCode,
                    explicitKind,
                    longRunningHint,
                    animationPreference,
                    targetSeason
                )
            if (best == null) {
                // Retry with simplified sequel/base title, colon-prefix ("杰克与露：黑帮恋曲" -> "杰克与露"),
                // and verified alternative/original titles (Douban sub_title / English filename).
                val altQueries = LinkedHashSet<String>()
                val parsedQuery = TvSeriesScraper.parseScrapeQuery(title)
                if (parsedQuery.baseTitle.isNotEmpty() && parsedQuery.baseTitle != title) {
                    altQueries.add(parsedQuery.baseTitle)
                }
                val typoBase = parsedQuery.baseTitle.ifEmpty { title }
                if (typoBase.contains("转身")) {
                    altQueries.add(typoBase.replace("转身", "转生"))
                }
                if (typoBase.contains("转生") && typoBase.contains("史莱姆")) {
                    altQueries.add("关于我转生变成史莱姆这档事")
                }
                val strippedLongRun = stripLongRunningAnimeQualifiers(title)
                if (strippedLongRun.isNotEmpty() && strippedLongRun != title) {
                    altQueries.add(strippedLongRun)
                }
                val strippedBase = stripSeasonQualifier(title)
                if (strippedBase.isNotEmpty() && strippedBase != title) {
                    altQueries.add(strippedBase)
                }
                val animePrefix = extractAnimeShortPrefix(parsedQuery.baseTitle.ifEmpty { title })
                if (animePrefix.isNotEmpty() && animePrefix != title) {
                    altQueries.add(animePrefix)
                }
                val sequelPrefix = ImmersivePoster.extractSequelPrefixBeforeSubtitle(title)
                if (!sequelPrefix.isNullOrEmpty() && sequelPrefix != title) {
                    altQueries.add(sequelPrefix)
                }
                val colonPrefix = extractColonPrefix(title)
                if (colonPrefix.isNotEmpty() && colonPrefix != title) {
                    altQueries.add(colonPrefix)
                }
                val spIdx = title.indexOf(' ')
                if (spIdx >= 2 && spIdx < title.length - 2) {
                    val firstToken = title.substring(0, spIdx).trim()
                    if (firstToken.length >= 2 && containsCjk(firstToken) && firstToken != title) {
                        altQueries.add(firstToken)
                    }
                }
                if (altTitles != null) {
                    for (altTitle in altTitles) {
                        if (altTitle.trim().isNotEmpty()) {
                            altQueries.add(altTitle.trim())
                            val altShort = extractAnimeShortPrefix(altTitle)
                            if (altShort.isNotEmpty()) altQueries.add(altShort)
                        }
                    }
                }
                var triedAlts = 0
                for (alt in altQueries) {
                    if (triedAlts >= 6) break
                    triedAlts++
                    if (isCallerCancelled(callerScope)) {
                        return FetchOutcome(null, false, true)
                    }
                    val altUrl =
                        "$apiBase/3/search/multi?query=${URLEncoder.encode(alt, "UTF-8")}" +
                            "&language=zh-CN&include_adult=false" +
                            if (bearer) "" else "&api_key=${URLEncoder.encode(apiKey, "UTF-8")}"
                    val altRes =
                        httpGetApiJsonDetailed(altUrl, if (bearer) apiKey else "", 1800, 2200)
                    if (altRes.transientFailure) {
                        return FetchOutcome(
                            null,
                            false,
                            altRes.interrupted || isCallerCancelled(callerScope)
                        )
                    }
                    if (!altRes.isDefinitiveNotFound) {
                        if (!altRes.isSuccessJson || !hasValidTmdbSearchResults(altRes.body)) {
                            return FetchOutcome(null, false, isCallerCancelled(callerScope))
                        }
                        best =
                            parseTmdbSearchBest(
                                altRes.body,
                                alt,
                                year,
                                likelyTvSeries,
                                areaCode,
                                explicitKind,
                                longRunningHint,
                                animationPreference,
                                targetSeason
                            )
                        if (best == null) {
                            best =
                                parseTmdbSearchBest(
                                    altRes.body,
                                    title,
                                    year,
                                    likelyTvSeries,
                                    areaCode,
                                    explicitKind,
                                    longRunningHint,
                                    animationPreference,
                                    targetSeason
                                )
                        }
                        if (best != null) break
                    }
                }
            }
            if (best == null) {
                val intr = isCallerCancelled(callerScope)
                return FetchOutcome(null, !intr, intr)
            }
            val mediaType = best[0]
            val tmdbId = best[1]
            val ratingAppend = if ("movie" == mediaType) "release_dates" else "content_ratings"
            val detailUrl =
                "$apiBase/3/$mediaType/$tmdbId" +
                    // The detail language also filters appended images. Keep Chinese and
                    // English artwork plus the untagged, usually textless, backdrops.
                    "?language=zh-CN&append_to_response=images,translations,$ratingAppend" +
                    "&include_image_language=zh,en,null,cn" +
                    (if (best[3].isEmpty()) "" else ",${best[3]}") +
                    if (bearer) "" else "&api_key=${URLEncoder.encode(apiKey, "UTF-8")}"
            val detailRes = httpGetApiJsonDetailed(detailUrl, if (bearer) apiKey else "", 2200, 2800)
            if (detailRes.transientFailure) {
                return FetchOutcome(
                    null,
                    false,
                    detailRes.interrupted || isCallerCancelled(callerScope)
                )
            }
            if (detailRes.isDefinitiveNotFound) {
                val intr = isCallerCancelled(callerScope)
                return FetchOutcome(null, !intr, intr)
            }
            if (!detailRes.isSuccessJson || !hasValidTmdbDetailJson(detailRes.body)) {
                return FetchOutcome(null, false, isCallerCancelled(callerScope))
            }
            val parsed =
                parseTmdbDetailsJson(
                    tmdbId,
                    mediaType,
                    detailRes.body,
                    imageBase,
                    title,
                    best[2],
                    targetSeason
                )
            val intr = isCallerCancelled(callerScope)
            return FetchOutcome(if (intr) null else parsed, false, intr)
        } catch (e: Exception) {
            val intr =
                isCallerCancelled(callerScope) ||
                    (e is InterruptedIOException && e !is SocketTimeoutException)
            return FetchOutcome(null, false, intr)
        }
    }

    @JvmStatic
    fun isBearerToken(apiKey: String?): Boolean =
        KinoTmdbTitleAndLogoSupport.isBearerToken(apiKey)

    @JvmStatic
    fun stripSeasonQualifier(title: String?): String =
        KinoTmdbTitleAndLogoSupport.stripSeasonQualifier(title)

    @JvmStatic
    fun hasSequelOrSeasonQualifier(title: String?): Boolean =
        KinoTmdbTitleAndLogoSupport.hasSequelOrSeasonQualifier(title)

    @JvmStatic
    fun containsCjk(text: String?): Boolean =
        KinoTmdbTitleAndLogoSupport.containsCjk(text)

    @JvmStatic
    fun parseTmdbSearchBest(
        json: String?,
        targetTitle: String?,
        targetYear: String?,
        likelyTvSeries: Boolean
    ): Array<String>? =
        parseTmdbSearchBest(json, targetTitle, targetYear, likelyTvSeries, "", KIND_UNKNOWN)

    @JvmStatic
    fun parseTmdbSearchBest(
        json: String?,
        targetTitle: String?,
        targetYear: String?,
        likelyTvSeries: Boolean,
        areaCode: String?,
        explicitKind: Int
    ): Array<String>? =
        parseTmdbSearchBest(
            json,
            targetTitle,
            targetYear,
            likelyTvSeries,
            areaCode,
            explicitKind,
            isLongRunningTitle(targetTitle)
        )

    @JvmStatic
    @JvmOverloads
    fun parseTmdbSearchBest(
        json: String?,
        targetTitle: String?,
        targetYear: String?,
        likelyTvSeries: Boolean,
        areaCode: String?,
        explicitKind: Int,
        longRunningHint: Boolean,
        animationPreference: Int = ANIM_UNKNOWN,
        targetSeason: Int = 0
    ): Array<String>? =
        KinoTmdbSearchScorer.parseTmdbSearchBest(
            json,
            targetTitle,
            targetYear,
            likelyTvSeries,
            areaCode,
            explicitKind,
            longRunningHint,
            animationPreference,
            targetSeason
        )

    @JvmStatic
    fun parseTmdbDetailsJson(
        tmdbId: String?,
        mediaType: String?,
        detailJson: String?,
        imageBase: String?
    ): ArtworkResult? = parseTmdbDetailsJson(tmdbId, mediaType, detailJson, imageBase, "", "")

    @JvmStatic
    @JvmOverloads
    fun parseTmdbDetailsJson(
        tmdbId: String?,
        mediaType: String?,
        detailJson: String?,
        imageBase: String?,
        displayedTitle: String?,
        localizedTitle: String?,
        targetSeason: Int = 0
    ): ArtworkResult? {
        if (detailJson == null || !detailJson.trim().startsWith("{")) return null
        var base =
            if (imageBase.isNullOrBlank()) DEFAULT_IMAGE_BASE
            else normalizeProxyBase(imageBase)
        if (base.isEmpty()) base = DEFAULT_IMAGE_BASE
        return try {
            val root = JSONObject(detailJson)
            val images = root.optJSONObject("images")
            if (!root.has("id") || root.isNull("id") || images == null) {
                return null
            }
            var bestBackdropPath = ""
            var bestBackdropW = 0
            var bestBackdropH = 0
            var bestBackdropScore = Double.NEGATIVE_INFINITY

            val backdrops = images.optJSONArray("backdrops")
            if (backdrops != null) {
                for (i in 0 until backdrops.length()) {
                    val b = backdrops.optJSONObject(i) ?: continue
                    val fp = b.optString("file_path", "").trim()
                    if (b.isNull("file_path") || fp.isEmpty() || fp.endsWith(".svg")) continue
                    val w = b.optInt("width", 0)
                    val h = b.optInt("height", 0)
                    val ar = if (h > 0) w.toDouble() / h else b.optDouble("aspect_ratio", 0.0)
                    if (w > 0 && w < 800) continue
                    if (ar < 1.45 || ar > 2.45) continue

                    val lang = safeIso(b.optString("iso_639_1", ""))
                    var score =
                        when {
                            lang.isEmpty() -> 40.0 // clean textless backdrop preferred
                            "zh" == lang || "cn" == lang -> 32.0
                            "en" == lang -> 20.0
                            else -> 5.0
                        }
                    score +=
                        when {
                            w >= 1920 -> 30.0
                            w >= 1280 -> 22.0
                            w >= 960 -> 10.0
                            else -> 0.0
                        }
                    if (abs(ar - 1.778) <= 0.08) score += 15.0
                    score += minOf(20.0, b.optDouble("vote_average", 0.0) * 2.0)
                    score += minOf(10.0, b.optInt("vote_count", 0) * 0.5)

                    if (score > bestBackdropScore) {
                        bestBackdropScore = score
                        bestBackdropPath = fp
                        bestBackdropW = w
                        bestBackdropH = h
                    }
                }
            }
            if (bestBackdropPath.isEmpty()) {
                val rootBackdrop = root.optString("backdrop_path", "").trim()
                if (!root.isNull("backdrop_path") && rootBackdrop.isNotEmpty()) {
                    bestBackdropPath = rootBackdrop
                    bestBackdropW = 1280
                    bestBackdropH = 720
                }
            }

            var bestLogoPath = ""
            val titleField = if ("tv" == mediaType) "name" else "title"
            val translations = root.optJSONObject("translations")
            val rows = translations?.optJSONArray("translations")
            val mainlandTitle =
                mainlandReleaseTitle(
                    rows,
                    titleField,
                    localizedTitle,
                    titleValue(root, titleField)
                )
            var allowEnglish =
                usesOriginalEnglishTitle(
                    displayedTitle,
                    mainlandTitle,
                    titleValue(root, "original_$titleField"),
                    root.optString("original_language", "")
                )
            if (!allowEnglish && englishTitleKey(displayedTitle).isNotEmpty() && rows != null) {
                // Some non-English-language productions use their official English release
                // name in mainland China. A verified English translation supplies that name.
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i)
                    val data = row?.optJSONObject("data")
                    if (data != null &&
                        usesOriginalEnglishTitle(
                            displayedTitle,
                            mainlandTitle,
                            titleValue(data, titleField),
                            row.optString("iso_639_1", "")
                        )
                    ) {
                        allowEnglish = true
                        break
                    }
                }
            }
            var bestLogoW = 0
            var bestLogoLanguage = -1
            var bestLogoScore = Double.NEGATIVE_INFINITY
            val logos = images.optJSONArray("logos")
            if (logos != null) {
                val workOrigLang = safeIso(root.optString("original_language", ""))
                for (i in 0 until logos.length()) {
                    val l = logos.optJSONObject(i) ?: continue
                    val fp = l.optString("file_path", "").trim()
                    if (fp.isEmpty() || l.isNull("file_path")) continue
                    val w = l.optInt("width", 0)
                    val h = l.optInt("height", 0)
                    val ar = if (h > 0) w.toDouble() / h else l.optDouble("aspect_ratio", 0.0)

                    val language = logoLanguageRank(l, workOrigLang, allowEnglish)
                    if (language == 0 || language < bestLogoLanguage) continue
                    val isZh = language >= LOGO_TRADITIONAL
                    // Chinese dramas frequently have official vertical/square brush calligraphy
                    // ClearLogos (e.g. 《宝珠》 835x1080, ar=0.77). Allow zh logos down to 0.35
                    // while keeping non-Chinese logos horizontal (>= 0.85).
                    if (isZh) {
                        if (ar > 0.0 && ar < 0.35) continue
                    } else {
                        if (ar > 0.0 && ar < 0.85) continue
                    }

                    var score = 0.0
                    if (fp.lowercase(Locale.ROOT).endsWith(".png")) score += 12.0
                    if (w >= 400) score += 8.0
                    score +=
                        when {
                            ar >= 1.75 && ar <= 5.5 -> 16.0
                            ar >= 1.35 && ar < 1.75 -> 10.0
                            ar >= 0.85 && ar < 1.35 -> 4.0
                            else -> 0.0
                        }
                    score += maxOf(0.0, minOf(15.0, l.optDouble("vote_average", 0.0) * 1.5))
                    score += maxOf(0.0, minOf(6.0, l.optInt("vote_count", 0) * 0.4))

                    if (language > bestLogoLanguage || score > bestLogoScore) {
                        bestLogoLanguage = language
                        bestLogoScore = score
                        // TMDB serves a PNG rendition of an SVG at the same path stem.
                        bestLogoPath =
                            if (fp.lowercase(Locale.ROOT).endsWith(".svg")) {
                                fp.substring(0, fp.length - 4) + ".png"
                            } else {
                                fp
                            }
                        bestLogoW = w
                    }
                }
            }

            val backdropUrl =
                if (bestBackdropPath.isEmpty()) "" else "$base/t/p/w1280$bestBackdropPath"
            val backdropOrigUrl =
                if (bestBackdropPath.isEmpty()) "" else "$base/t/p/original$bestBackdropPath"
            val logoUrl =
                if (bestLogoPath.isEmpty()) {
                    ""
                } else {
                    "$base/t/p/${if (bestLogoW in 1..1200) "original" else "w500"}$bestLogoPath"
                }
            var matchedSeasonNum = 0
            var seasonYear = ""
            var seasonVoteAverage = 0.0
            var seasonEpisodeCount = 0
            var seasonPosterUrl = ""
            val seasonSpans = ArrayList<SeasonSpan>()
            if ("tv" == mediaType) {
                val seasons = root.optJSONArray("seasons")
                if (seasons != null) {
                    for (s in 0 until seasons.length()) {
                        val so = seasons.optJSONObject(s) ?: continue
                        val sNum = so.optInt("season_number", -1)
                        val airDate = so.optString("air_date", "").trim()
                        val sAirYear =
                            if (airDate.length >= 4 &&
                                RX_YEAR_4.matcher(airDate.substring(0, 4)).matches()
                            ) {
                                airDate.substring(0, 4)
                            } else {
                                ""
                            }
                        val sv = so.optDouble("vote_average", 0.0)
                        val epCnt = maxOf(0, so.optInt("episode_count", 0))
                        val sName = so.optString("name", "").trim()
                        if (sNum > 0 && epCnt > 0) {
                            seasonSpans.add(SeasonSpan(sNum, epCnt, sAirYear, sv, sName))
                        }
                        if (targetSeason > 0 && sNum == targetSeason) {
                            matchedSeasonNum = targetSeason
                            seasonYear = sAirYear
                            if (sv in 1.0..10.0) {
                                seasonVoteAverage = sv
                            }
                            seasonEpisodeCount = epCnt
                            val sp = so.optString("poster_path", "").trim()
                            if (!so.isNull("poster_path") && sp.startsWith("/")) {
                                seasonPosterUrl = "$base/t/p/w500$sp"
                            }
                        }
                    }
                    if (matchedSeasonNum <= 0 && seasonSpans.isNotEmpty()) {
                        val arcSeason = matchSeasonByArcName(displayedTitle, seasonSpans)
                        if (arcSeason > 0) {
                            for (s in 0 until seasons.length()) {
                                val so = seasons.optJSONObject(s)
                                if (so == null || so.optInt("season_number", -1) != arcSeason) {
                                    continue
                                }
                                matchedSeasonNum = arcSeason
                                val airDate = so.optString("air_date", "").trim()
                                if (airDate.length >= 4 &&
                                    RX_YEAR_4.matcher(airDate.substring(0, 4)).matches()
                                ) {
                                    seasonYear = airDate.substring(0, 4)
                                }
                                val sv = so.optDouble("vote_average", 0.0)
                                if (sv in 1.0..10.0) {
                                    seasonVoteAverage = sv
                                }
                                seasonEpisodeCount = maxOf(0, so.optInt("episode_count", 0))
                                val sp = so.optString("poster_path", "").trim()
                                if (!so.isNull("poster_path") && sp.startsWith("/")) {
                                    seasonPosterUrl = "$base/t/p/w500$sp"
                                }
                                break
                            }
                        }
                    }
                }
            }
            if (seasonPosterUrl.isEmpty()) {
                val seriesPoster = root.optString("poster_path", "").trim()
                if (!root.isNull("poster_path") && seriesPoster.startsWith("/")) {
                    seasonPosterUrl = "$base/t/p/w780$seriesPoster"
                }
            }
            ArtworkResult(
                tmdbId,
                mediaType,
                backdropUrl,
                backdropOrigUrl,
                logoUrl,
                if (allowEnglish || containsCjk(mainlandTitle)) mainlandTitle else "",
                bestLogoLanguage == LOGO_SIMPLIFIED,
                bestBackdropW,
                bestBackdropH,
                System.currentTimeMillis(),
                matchedSeasonNum,
                seasonYear,
                seasonVoteAverage,
                seasonEpisodeCount,
                seasonPosterUrl,
                seasonSpans,
                root.optString("overview", "").trim(),
                safeIso(root.optString("original_language", "")),
                extractContentRating(root, mediaType)
            )
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun sanitizeContentRating(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = RATING_WS_PAT.matcher(raw.trim()).replaceAll(" ")
        if (clean.isEmpty() || clean.length > 14) return ""
        val low = clean.lowercase(Locale.ROOT)
        if (low == "null" || low == "n/a" || low == "nr" || low == "not rated" ||
            low == "unrated" || low == "0" || low == "none" || low == "-"
        ) {
            return ""
        }
        return clean
    }

    @JvmStatic
    fun extractContentRating(root: JSONObject?, mediaType: String?): String {
        if (root == null) return ""
        val byRegion = LinkedHashMap<String, String>()
        if ("movie".equals(mediaType, ignoreCase = true)) {
            val results = root.optJSONObject("release_dates")?.optJSONArray("results")
            if (results != null) {
                for (i in 0 until results.length()) {
                    val countryObj = results.optJSONObject(i) ?: continue
                    val iso = countryObj.optString("iso_3166_1", "").trim().uppercase(Locale.ROOT)
                    if (iso.isEmpty()) continue
                    val rels = countryObj.optJSONArray("release_dates") ?: continue
                    var bestCert = ""
                    var bestRank = Int.MAX_VALUE
                    for (j in 0 until rels.length()) {
                        val rel = rels.optJSONObject(j) ?: continue
                        val cert = sanitizeContentRating(rel.optString("certification", ""))
                        if (cert.isEmpty()) continue
                        val t = rel.optInt("type", 99)
                        val rank = when (t) {
                            3 -> 0 // Theatrical
                            4 -> 1 // Digital
                            5 -> 2 // Physical
                            6 -> 3 // TV
                            2 -> 4 // Theatrical (limited)
                            else -> 5
                        }
                        if (rank < bestRank) {
                            bestRank = rank
                            bestCert = cert
                        }
                    }
                    if (bestCert.isNotEmpty() && !byRegion.containsKey(iso)) {
                        byRegion[iso] = bestCert
                    }
                }
            }
        } else {
            val results = root.optJSONObject("content_ratings")?.optJSONArray("results")
            if (results != null) {
                for (i in 0 until results.length()) {
                    val entry = results.optJSONObject(i) ?: continue
                    val iso = entry.optString("iso_3166_1", "").trim().uppercase(Locale.ROOT)
                    val cert = sanitizeContentRating(entry.optString("rating", ""))
                    if (iso.isNotEmpty() && cert.isNotEmpty() && !byRegion.containsKey(iso)) {
                        byRegion[iso] = cert
                    }
                }
            }
        }
        for (region in RATING_REGION_PRIORITY) {
            val hit = byRegion[region]
            if (!hit.isNullOrEmpty()) return hit
        }
        for (v in byRegion.values) {
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun titleValue(`object`: JSONObject?, field: String): String =
        KinoTmdbTitleAndLogoSupport.titleValue(`object`, field)

    private fun mainlandReleaseTitle(
        rows: JSONArray?,
        titleField: String,
        searchTitle: String?,
        detailTitle: String?
    ): String =
        KinoTmdbTitleAndLogoSupport.mainlandReleaseTitle(rows, titleField, searchTitle, detailTitle)

    @JvmStatic
    fun usesOriginalEnglishTitle(
        displayed: String?,
        localized: String?,
        original: String?,
        originalLanguage: String?
    ): Boolean =
        KinoTmdbTitleAndLogoSupport.usesOriginalEnglishTitle(
            displayed,
            localized,
            original,
            originalLanguage
        )

    private fun englishTitleKey(title: String?): String =
        KinoTmdbTitleAndLogoSupport.englishTitleKey(title)

    @JvmStatic
    fun logoLanguageRank(
        logo: JSONObject?,
        workOriginalLanguage: String?,
        allowEnglish: Boolean
    ): Int = if (logo == null) 99 else KinoTmdbTitleAndLogoSupport.logoLanguageRank(logo, workOriginalLanguage, allowEnglish)

    @JvmStatic
    fun safeIso(raw: String?): String = KinoTmdbTitleAndLogoSupport.safeIso(raw)

    @JvmStatic
    fun parseYearInt(raw: String?): Int = KinoTmdbTitleAndLogoSupport.parseYearInt(raw)

    @JvmStatic
    fun markHostIpFailed(host: String?, ip: InetAddress?) {
        TvTmdbHttpSupport.markHostIpFailed(host, ip)
    }

    @JvmStatic
    fun markLastHostIpFailed(host: String?) {
        TvTmdbHttpSupport.markLastHostIpFailed(host)
    }

    @JvmStatic
    fun shouldUseDohForHost(host: String?): Boolean =
        TvTmdbHttpSupport.shouldUseDohForHost(host)

    @JvmStatic
    @Throws(Exception::class)
    fun requestEpisodeMetadata(
        ctx: Context?,
        relativePath: String,
        language: String?
    ): JSONObject? = TvTmdbHttpSupport.requestEpisodeMetadata(ctx, relativePath, language)

    @JvmStatic
    fun httpGetApiJson(
        urlStr: String,
        bearerToken: String?,
        connectMs: Int,
        readMs: Int
    ): String? = TvTmdbHttpSupport.httpGetApiJson(urlStr, bearerToken, connectMs, readMs)

    @JvmStatic
    fun httpGetApiJsonDetailed(
        urlStr: String,
        bearerToken: String?,
        connectMs: Int,
        readMs: Int
    ): ApiJsonResponse =
        TvTmdbHttpSupport.httpGetApiJsonDetailed(urlStr, bearerToken, connectMs, readMs)

    @JvmStatic
    fun fetchImageBytes(
        ctx: Context?,
        rawUrl: String?,
        connectMs: Int,
        readMs: Int
    ): ByteArray? = TvTmdbHttpSupport.fetchImageBytes(ctx, rawUrl, connectMs, readMs)

    @JvmStatic
    fun testConnectivity(apiKey: String?, apiProxy: String?): Boolean =
        TvTmdbHttpSupport.testConnectivity(apiKey, apiProxy)

    @JvmStatic
    fun safeUrlEncode(s: String?): String = TvTmdbHttpSupport.safeUrlEncode(s ?: "")

    @JvmStatic
    @JvmOverloads
    fun showSettingsDialog(a: KinoAppHost, onSaved: Runnable? = null) {
        KinoTmdbSettingsDialog.showSettingsDialog(a, onSaved)
    }
}
