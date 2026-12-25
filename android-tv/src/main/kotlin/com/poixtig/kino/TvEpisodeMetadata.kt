/* SPDX-License-Identifier: GPL-3.0-only */
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.emby.EmbyAccounts
import com.poixtig.kino.emby.EmbyLibrary
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.regex.Pattern
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject
import com.poixtig.kino.core.KinoAppHost

/** Descriptive media for one source episode. Never starts a playback session. */
internal class TvEpisodeMetadata private constructor(
    @JvmField val title: String,
    @JvmField val overview: String,
    @JvmField val stillUrl: String,
    @JvmField val clipUrl: String,
    frames: List<String>,
    @JvmField val temporarilyUnavailable: Boolean = false,
    @JvmField val broadcastFacts: String = ""
) {
    @JvmField
    val frameUrls: List<String> = Collections.unmodifiableList(frames)

    fun fill(extraTitle: String?, extraOverview: String?, extraStill: String?): TvEpisodeMetadata =
        TvEpisodeMetadata(
            if (title.isEmpty()) extraTitle ?: "" else title,
            if (overview.isEmpty()) synopsis(extraOverview) else overview,
            if (stillUrl.isEmpty()) url(extraStill) else stillUrl,
            clipUrl,
            frameUrls,
            temporarilyUnavailable,
            broadcastFacts
        )

    fun withFallback(other: TvEpisodeMetadata?): TvEpisodeMetadata {
        if (other == null || other === EMPTY) return this
        val combined = fill(other.title, other.overview, other.stillUrl)
        return TvEpisodeMetadata(
            combined.title,
            combined.overview,
            combined.stillUrl,
            clipUrl,
            frameUrls,
            temporarilyUnavailable && (combined.overview.isEmpty() || combined.stillUrl.isEmpty()),
            if (broadcastFacts.isEmpty()) other.broadcastFacts else broadcastFacts
        )
    }

    private fun complete(): Boolean = stillUrl.isNotEmpty() && overview.isNotEmpty()

    private fun failed(): TvEpisodeMetadata =
        TvEpisodeMetadata(title, overview, stillUrl, clipUrl, frameUrls, true, broadcastFacts)

    fun withBroadcastFacts(row: JSONObject?, dateKey: String, runtimeKey: String): TvEpisodeMetadata {
        if (row == null || broadcastFacts.isNotEmpty()) return this
        val day = text(row, dateKey)
        var facts = if (ISO_DATE.matcher(day).matches()) "首播 $day" else ""
        val minutes = row.optInt(runtimeKey, 0)
        if (minutes in 1..600) {
            facts += (if (facts.isEmpty()) "" else " · ") + "片长 $minutes 分钟"
        }
        return withFacts(facts)
    }

    fun withFacts(facts: String?): TvEpisodeMetadata {
        if (facts.isNullOrEmpty() || broadcastFacts.isNotEmpty()) return this
        return TvEpisodeMetadata(
            title,
            overview,
            stillUrl,
            clipUrl,
            frameUrls,
            temporarilyUnavailable,
            facts
        )
    }

    private class Timed(val value: JSONObject?, lifetime: Long) {
        val expires: Long = (System.nanoTime() / 1_000_000L) + lifetime
    }

    companion object {
        @JvmField
        val EMPTY = TvEpisodeMetadata("", "", "", "", emptyList())

        private val SPECIAL_ID: Pattern =
            Pattern.compile(
                "(?i)(?<![a-z0-9])S0+E0*([1-9][0-9]{0,3})(?![0-9a-z]|[-~至]\\s*(?:E)?[0-9])"
            )
        private val EPISODE_MARKER: Pattern =
            Pattern.compile(
                "(?i)(?:S[0-9]+E[0-9]+|(?:^|[^a-z0-9])EP?\\s*0*[1-9][0-9]*|第\\s*[一二两三四五六七八九十百零〇0-9]+\\s*[集话話]|^\\s*0*[1-9][0-9]{0,2}\\s*$)"
            )
        private val COMBINED: Pattern =
            Pattern.compile("(?i)(?:E|第)\\s*[0-9]+\\s*(?:[-~～至/、+]\\s*(?:E|第)?|E)\\s*[0-9]+")
        private val EMBY_ITEM: Pattern = Pattern.compile("/Videos/([A-Za-z0-9_-]+)/stream$")
        private val HTML_TAG: Pattern = Pattern.compile("<[^>]{1,512}>")
        private val WHITESPACE_RUN: Pattern = Pattern.compile("\\s+")
        private val POSITIVE_ID: Pattern = Pattern.compile("[1-9][0-9]{0,9}")
        private val ISO_DATE: Pattern = Pattern.compile("[0-9]{4}-[01][0-9]-[0-3][0-9]")
        private val TMDB_IMAGE_PATH: Pattern =
            Pattern.compile("/[A-Za-z0-9_-]+\\.(?i:jpe?g|png|webp)")

        private val CACHE: MutableMap<String, Timed> =
            Collections.synchronizedMap(
                object : LinkedHashMap<String, Timed>(48, 0.75f, true) {
                    override fun removeEldestEntry(
                        eldest: MutableMap.MutableEntry<String, Timed>
                    ): Boolean = size > 48
                }
            )
        private val REQUESTS = SingleFlight<JSONObject>()

        @JvmStatic
        fun clearCache() {
            CACHE.clear()
        }

        @JvmStatic
        fun text(item: JSONObject?, field: String): String {
            if (item == null || item.opt(field) !is String) return ""
            val value = item.optString(field).trim()
            return if ("null".equals(value, ignoreCase = true)) "" else value
        }

        private fun url(raw: String?): String {
            if (raw.isNullOrEmpty()) return ""
            try {
                val uri = URI.create(raw)
                if (uri.host != null &&
                    uri.userInfo == null &&
                    ("https".equals(uri.scheme, ignoreCase = true) ||
                        "http".equals(uri.scheme, ignoreCase = true))
                ) {
                    return raw
                }
            } catch (_: IllegalArgumentException) {
            }
            return ""
        }

        private fun synopsis(raw: String?): String {
            if (raw.isNullOrEmpty()) return ""
            val stripped =
                HTML_TAG.matcher(raw)
                    .replaceAll(" ")
                    .replace("&nbsp;", " ")
                    .replace("&amp;", "&")
            val cleaned = WHITESPACE_RUN.matcher(stripped).replaceAll(" ").trim()
            return if (cleaned.length > 1600) cleaned.substring(0, 1600) else cleaned
        }

        @JvmStatic
        fun fromSource(ep: Cms.Episode?): TvEpisodeMetadata {
            val obj = ep?.details ?: return EMPTY
            var still = url(text(obj, "still_url"))
            if (still.isEmpty()) still = url(text(obj, "thumb"))
            if (still.isEmpty()) still = url(text(obj, "image"))
            if (still.isEmpty()) still = url(text(obj, "pic"))
            val frames = ArrayList<String>()
            val sequence = obj.optJSONArray("preview_frames") ?: obj.optJSONArray("frame_urls")
            if (sequence != null) {
                for (i in 0 until min(12, sequence.length())) {
                    val next = url(sequence.optString(i, ""))
                    if (next.isNotEmpty() && !frames.contains(next)) frames.add(next)
                }
            }
            // A source occasionally repeats its main-stream URL in the preview slot.
            var clip = url(text(obj, "preview_clip_url"))
            if (clip == ep.url) clip = ""
            var plot = text(obj, "overview")
            if (plot.isEmpty()) plot = text(obj, "summary")
            if (plot.isEmpty()) plot = text(obj, "description")
            if (plot.isEmpty()) plot = text(obj, "plot")
            return TvEpisodeMetadata(text(obj, "title"), synopsis(plot), still, clip, frames)
                .withBroadcastFacts(obj, "air_date", "runtime")
        }

        /** Season -1 is unresolved. It can only be inferred from a confirmed single-season work. */
        @JvmStatic
        fun episodeNumbers(ep: Cms.Episode?, scraped: TvSeriesScraper.ScrapedEpisode?): IntArray? {
            if (ep == null) return null
            val obj = ep.details
            val season = obj?.optInt("season_number", -1) ?: -1
            var number = obj?.optInt("episode_number", -1) ?: -1
            if (season < -1 || season > 999 || number > 9999 || number == 0) return null
            val name = ep.name?.trim() ?: ""
            if (COMBINED.matcher(name).find()) return null
            if (scraped != null &&
                (scraped.endEpisodeNumber > scraped.episodeNumber ||
                    scraped.isVarietyPeriod ||
                    scraped.partTag.isNotEmpty())
            ) {
                return null
            }
            if (number > 0 && season >= 0) return intArrayOf(season, number)
            val special = SPECIAL_ID.matcher(name)
            if (special.find()) {
                val specialNum = special.group(1)?.toIntOrNull() ?: return null
                return intArrayOf(0, specialNum)
            }
            if (scraped == null || scraped.isSpecial || TvSeriesScraper.isSpecialEpisode(name)) {
                return null
            }
            if (number < 1) {
                if (scraped.episodeNumber <= 0 ||
                    (!scraped.manualOverride && !EPISODE_MARKER.matcher(name).find())
                ) {
                    return null
                }
                number = scraped.episodeNumber
            }
            val resolvedSeason =
                when {
                    season >= 0 -> season
                    scraped.season > 0 -> scraped.season
                    else -> -1
                }
            return intArrayOf(resolvedSeason, number)
        }

        /** Call on a bounded worker for a visible episode. */
        @JvmStatic
        fun resolve(
            ctx: Context?,
            site: Cms.Site?,
            video: Cms.Video?,
            ep: Cms.Episode?,
            scraped: TvSeriesScraper.ScrapedEpisode?
        ): TvEpisodeMetadata = resolve(ctx, site, video, ep, scraped, "", "", 0)

        /**
         * Single-source-aware resolver: when auto-recognition already resolved a verified TMDB
         * entity (lockedTmdbId / lockedMediaType / lockedSeason), bind episode stills & overviews
         * directly to that exact TMDB ID without running a second independent title search.
         */
        @JvmStatic
        fun resolve(
            ctx: Context?,
            site: Cms.Site?,
            video: Cms.Video?,
            ep: Cms.Episode?,
            scraped: TvSeriesScraper.ScrapedEpisode?,
            lockedTmdbId: String,
            lockedMediaType: String,
            lockedSeason: Int
        ): TvEpisodeMetadata {
            var source = fromSource(ep)
            var remembered = EMPTY
            var access: TvPublicEpisodeCache.Access? = null
            if (ctx == null ||
                site == null ||
                video == null ||
                ep == null ||
                (source.stillUrl.isNotEmpty() && source.overview.isNotEmpty()) ||
                Thread.currentThread().isInterrupted
            ) {
                return source
            }
            try {
                if (site.api != null && site.api.startsWith(EmbyLibrary.PREFIX)) {
                    return emby(ctx, site, ep, source)
                }
                if (ctx !is KinoAppHost) return source
                if (!externalAllowed(
                        ctx.isPrivateMode,
                        ctx.isSwitchingPrivacy,
                        ctx.hostPrefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                        site
                    )
                ) {
                    return source
                }
                val boundRec =
                    SeriesScrapeStore.load(ctx, site.key, video.id, video.title, video.year)
                val cleanLockedId =
                    lockedTmdbId.trim().takeIf { POSITIVE_ID.matcher(it).matches() }.orEmpty()
                val cleanLockedType = lockedMediaType.trim().lowercase(Locale.ROOT)
                val identity = episodeNumbers(ep, scraped)
                val hasManualTmdbId = extractBoundTmdbId(boundRec).isNotEmpty()
                val forceLockedMovie =
                    !hasManualTmdbId && cleanLockedId.isNotEmpty() && cleanLockedType == "movie"
                if (identity == null || forceLockedMovie) {
                    val movieMatched =
                        forceLockedMovie ||
                            (isMovieItem(video, ep, boundRec) && cleanLockedType != "tv")
                    if (movieMatched && TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                        val movieMeta = fromTmdbMovie(ctx, source, video, ep, boundRec, cleanLockedId)
                        return movieMeta ?: source
                    }
                    if (identity == null) return source
                }
                val names = lookupNames(video)
                if (names.isEmpty() &&
                    extractBoundTmdbId(boundRec).isEmpty() &&
                    cleanLockedId.isEmpty() &&
                    video.tmdbSeriesId.isEmpty() &&
                    video.tvmazeSeriesId.isEmpty() &&
                    video.tvdbSeriesId.isEmpty() &&
                    video.imdbSeriesId.isEmpty()
                ) {
                    return source
                }
                var failed = false
                access =
                    TvPublicEpisodeCache.Access {
                        !Thread.currentThread().isInterrupted &&
                            externalAllowed(
                                ctx.isPrivateMode,
                                ctx.isSwitchingPrivacy,
                                ctx.hostPrefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                                site
                            )
                    }
                val disk =
                    TvPublicEpisodeCache(
                        ctx.cacheDir,
                        access,
                        video,
                        names,
                        identity[0],
                        identity[1]
                    )
                val tmdbEnabled = TvTmdbArtworkClient.hasValidApiKey(ctx)
                val tmdbDisk =
                    if (tmdbEnabled &&
                        TvTmdbArtworkClient.getApiProxy(ctx).isEmpty() &&
                        TvTmdbArtworkClient.getImageProxy(ctx).isEmpty()
                    ) {
                        disk
                    } else {
                        null
                    }
                val hasManualTmdbBinding =
                    boundRec != null && (
                        extractBoundTmdbId(boundRec).isNotEmpty() ||
                            boundRec.matchedTitle.isNotBlank() ||
                            boundRec.subjectId.isNotBlank()
                        )
                val hasLockedTmdbBinding = hasManualTmdbBinding || cleanLockedId.isNotEmpty()
                // Retrieve verified rows before a fresh search/cross-provider lookup can time out,
                // unless an authoritative TMDB entity (manual or auto-recognized) is already locked.
                if (!hasLockedTmdbBinding) {
                    val fresh =
                        source.withFallback(
                            disk.remembered(tmdbDisk != null, TvPublicEpisodeCache.FRESH)
                        )
                    if (fresh.complete()) return if (access.allowed()) fresh else fromSource(ep)
                    remembered = disk.remembered(tmdbDisk != null, TvPublicEpisodeCache.RETAIN)
                }
                if (tmdbEnabled) {
                    try {
                        source =
                            fromTmdb(
                                ctx,
                                source,
                                video,
                                identity,
                                names,
                                tmdbDisk,
                                boundRec,
                                cleanLockedId,
                                lockedSeason
                            )
                    } catch (_: IOException) {
                        failed = true
                    }
                }
                if (!hasLockedTmdbBinding &&
                    source.stillUrl.isEmpty() &&
                    identity[0] != 0 &&
                    externalAllowed(
                        ctx.isPrivateMode,
                        ctx.isSwitchingPrivacy,
                        ctx.hostPrefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                        site
                    ) &&
                    !Thread.currentThread().isInterrupted
                ) {
                    try {
                        val bound = video.tmdbSeriesId ?: ""
                        if (video.tvmazeSeriesId.isNotEmpty()) {
                            source =
                                TvEpisodeMaze.season(
                                    source,
                                    video.tvmazeSeriesId,
                                    identity[0],
                                    identity[1],
                                    "",
                                    disk
                                )
                        } else if (video.imdbSeriesId.isNotEmpty() || video.tvdbSeriesId.isNotEmpty()) {
                            val ids =
                                JSONObject()
                                    .put("id", bound)
                                    .put("imdb_id", video.imdbSeriesId)
                                    .put("tvdb_id", video.tvdbSeriesId)
                            source =
                                TvEpisodeMaze.resolveExternal(
                                    source,
                                    ids,
                                    bound,
                                    identity[0],
                                    identity[1],
                                    disk
                                )
                        } else if (bound.isEmpty()) {
                            source =
                                TvEpisodeMaze.resolve(
                                    source,
                                    video,
                                    names,
                                    identity[0],
                                    identity[1],
                                    disk
                                )
                        } else if (POSITIVE_ID.matcher(bound).matches() &&
                            TvTmdbArtworkClient.hasValidApiKey(ctx)
                        ) {
                            val ids =
                                cached(
                                    "tmdb/external/${TvTmdbArtworkClient.getApiBaseUrl(ctx)}/$bound"
                                ) {
                                    TvTmdbArtworkClient.requestEpisodeMetadata(
                                        ctx,
                                        "/tv/$bound/external_ids",
                                        "zh-CN"
                                    )
                                }
                            if (ids == null) {
                                failed = true
                            } else {
                                source =
                                    TvEpisodeMaze.resolveExternal(
                                        source,
                                        ids,
                                        bound,
                                        identity[0],
                                        identity[1],
                                        disk
                                    )
                            }
                        }
                    } catch (_: IOException) {
                        failed = true
                    }
                }
                if (!externalAllowed(
                        ctx.isPrivateMode,
                        ctx.isSwitchingPrivacy,
                        ctx.hostPrefs.getBoolean(Prefs.TV_EPISODE_METADATA, true),
                        site
                    )
                ) {
                    return fromSource(ep)
                }
                source = source.withFallback(remembered)
                return if (failed && (source.overview.isEmpty() || source.stillUrl.isEmpty())) {
                    source.failed()
                } else {
                    source
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
                return if (access != null && !access.allowed()) {
                    fromSource(ep)
                } else {
                    source.failed().withFallback(remembered)
                }
            }
            return source
        }

        /**
         * External TMDB metadata lookups only send clean public title/year/TMDB-ID (never user
         * tokens, cookies, or private file paths). Allow all non-private sources (including
         * netdisk, local .py plugins, AList, WebDAV, and cookie-authenticated sites) unless
         * privacy mode is active.
         */
        @JvmStatic
        fun externalAllowed(
            privateMode: Boolean,
            switching: Boolean,
            enabled: Boolean,
            site: Cms.Site?
        ): Boolean {
            if (privateMode || switching || !enabled || site == null) return false
            val api = site.api?.lowercase(Locale.ROOT) ?: ""
            return !api.startsWith(EmbyLibrary.PREFIX)
        }

        @JvmStatic
        fun lookupNames(video: Cms.Video?): MutableList<String> =
            if (video == null) ArrayList() else KinoEpisodeMetadataMatchSupport.lookupNames(video)

        @JvmStatic
        fun yearOf(raw: String?): String = KinoEpisodeMetadataMatchSupport.yearOf(raw)

        @JvmStatic
        @Throws(Exception::class)
        fun tmdbSearchPath(name: String, season: Int, year: String?): String =
            KinoEpisodeMetadataMatchSupport.tmdbSearchPath(name, season, year)

        @JvmStatic
        fun extractBoundTmdbId(bound: SeriesScrapeStore.OverrideRecord?): String =
            KinoEpisodeMetadataMatchSupport.extractBoundTmdbId(bound)

        @JvmStatic
        fun isBoundMovie(bound: SeriesScrapeStore.OverrideRecord?): Boolean =
            KinoEpisodeMetadataMatchSupport.isBoundMovie(bound)

        @JvmStatic
        fun isBoundTv(bound: SeriesScrapeStore.OverrideRecord?): Boolean =
            KinoEpisodeMetadataMatchSupport.isBoundTv(bound)

        @JvmStatic
        fun isMovieItem(
            video: Cms.Video?,
            ep: Cms.Episode?,
            bound: SeriesScrapeStore.OverrideRecord?
        ): Boolean {
            if (video == null) return false
            if (isBoundMovie(bound)) return true
            if (isBoundTv(bound)) return false
            return !ImmersivePoster.likelySeries(video)
        }

        @JvmStatic
        fun exactMovie(json: JSONObject?, title: String?, year: String?): String =
            if (title == null) "" else KinoEpisodeMetadataMatchSupport.exactMovie(json, title, year)

        @JvmStatic
        fun fromMovieJson(
            source: TvEpisodeMetadata,
            movie: JSONObject?,
            imageBase: String,
            fallbackBackdrop: String?,
            fallbackSynopsis: String?
        ): TvEpisodeMetadata {
            if (movie == null) return source
            val mTitle = text(movie, "title")
            val tagline = text(movie, "tagline")
            var overview = text(movie, "overview")
            if (overview.isEmpty() && tagline.isNotEmpty()) overview = tagline
            if (overview.isEmpty() && fallbackSynopsis != null) overview = fallbackSynopsis.trim()

            val backdropPath = text(movie, "backdrop_path")
            val posterPath = text(movie, "poster_path")
            val still =
                if (TMDB_IMAGE_PATH.matcher(backdropPath).matches()) {
                    "$imageBase/t/p/w780$backdropPath"
                } else if (!fallbackBackdrop.isNullOrBlank()) {
                    fallbackBackdrop.trim()
                } else if (TMDB_IMAGE_PATH.matcher(posterPath).matches()) {
                    "$imageBase/t/p/w500$posterPath"
                } else {
                    ""
                }

            val relDate = text(movie, "release_date")
            val runtime = movie.optInt("runtime", 0)
            val facts = StringBuilder()
            if (relDate.isNotEmpty()) facts.append("上映 ").append(relDate)
            if (runtime in 1..599) {
                if (facts.isNotEmpty()) facts.append(" · ")
                facts.append("片长 ").append(runtime).append(" 分钟")
            }
            if (tagline.isNotEmpty() && tagline != overview && tagline != mTitle) {
                if (facts.isNotEmpty()) facts.append(" · ")
                facts.append(tagline)
            }
            return source.fill(mTitle, overview, still).withFacts(facts.toString())
        }

        private fun fromTmdbMovie(
            ctx: Context,
            source: TvEpisodeMetadata,
            video: Cms.Video,
            ep: Cms.Episode,
            bound: SeriesScrapeStore.OverrideRecord?,
            lockedTmdbId: String = ""
        ): TvEpisodeMetadata {
            return try {
                var id = if (isBoundMovie(bound)) extractBoundTmdbId(bound) else ""
                if (id.isEmpty() && bound != null && !isBoundTv(bound)) {
                    id = extractBoundTmdbId(bound)
                }
                if (id.isEmpty() && lockedTmdbId.isNotEmpty()) {
                    id = lockedTmdbId
                }
                val names = lookupNames(video)
                if (bound != null &&
                    !bound.matchedTitle.isNullOrBlank() &&
                    !names.contains(bound.matchedTitle.trim())
                ) {
                    names.add(0, bound.matchedTitle.trim())
                }
                if (id.isEmpty()) {
                    for (name in names) {
                        val y =
                            yearOf(
                                if (bound != null && bound.year.isNotEmpty()) bound.year else video.year
                            )
                        val searchPath =
                            "/search/movie?query=" +
                                URLEncoder.encode(name, "UTF-8") +
                                if (y.isEmpty()) "" else "&year=$y"
                        var hits = tmdb(ctx, searchPath, "zh-CN")
                        id = exactMovie(hits, name, y)
                        if (id.isEmpty() && y.isNotEmpty()) {
                            hits =
                                tmdb(
                                    ctx,
                                    "/search/movie?query=${URLEncoder.encode(name, "UTF-8")}",
                                    "zh-CN"
                                )
                            id = exactMovie(hits, name, "")
                        }
                        if (id.isNotEmpty()) break
                    }
                }
                if (!POSITIVE_ID.matcher(id).matches()) {
                    val fbTitle =
                        if (bound != null && bound.matchedTitle.isNotEmpty()) {
                            bound.matchedTitle
                        } else {
                            video.title?.trim() ?: ""
                        }
                    val fbStill =
                        if (bound != null && bound.backdropUrl.isNotEmpty()) {
                            bound.backdropUrl
                        } else {
                            video.poster?.trim() ?: ""
                        }
                    val fbDesc =
                        if (bound != null && bound.synopsis.isNotEmpty()) {
                            bound.synopsis
                        } else {
                            video.description?.trim() ?: ""
                        }
                    return source.fill(fbTitle, fbDesc, fbStill)
                }
                val images = TvTmdbArtworkClient.getImageBaseUrl(ctx)
                val fbBackdrop = bound?.backdropUrl ?: ""
                val fbSynopsis =
                    if (bound != null && bound.synopsis.isNotEmpty()) {
                        bound.synopsis
                    } else {
                        video.description ?: ""
                    }
                val path = "/movie/$id"
                var zh = fromMovieJson(source, tmdb(ctx, path, "zh-CN"), images, fbBackdrop, "")
                if (zh.overview.isNotEmpty() && zh.stillUrl.isNotEmpty()) return zh
                try {
                    val tw = fromMovieJson(EMPTY, tmdb(ctx, path, "zh-TW"), images, fbBackdrop, "")
                    zh = zh.withFallback(tw)
                } catch (_: Exception) {
                }
                if (zh.overview.isNotEmpty() && zh.stillUrl.isNotEmpty()) return zh
                try {
                    val enRaw =
                        fromMovieJson(EMPTY, tmdb(ctx, path, "en-US"), images, fbBackdrop, "")
                    val en =
                        EMPTY.fill(
                            enRaw.title,
                            if (enRaw.overview.isEmpty()) "" else "英文简介 · ${enRaw.overview}",
                            enRaw.stillUrl
                        )
                            .withFacts(enRaw.broadcastFacts)
                    zh = zh.withFallback(en)
                } catch (_: Exception) {
                }
                if (zh.overview.isEmpty() && fbSynopsis.trim().isNotEmpty()) {
                    zh = zh.fill("", fbSynopsis.trim(), fbBackdrop)
                }
                zh
            } catch (_: Throwable) {
                source
            }
        }

        @Throws(Exception::class)
        private fun fromTmdb(
            ctx: Context,
            source: TvEpisodeMetadata,
            video: Cms.Video,
            identity: IntArray,
            names: List<String>,
            disk: TvPublicEpisodeCache?,
            bound: SeriesScrapeStore.OverrideRecord?,
            lockedTmdbId: String = "",
            lockedSeason: Int = 0
        ): TvEpisodeMetadata {
            var id = if (!isBoundMovie(bound)) extractBoundTmdbId(bound) else ""
            if (id.isEmpty() && lockedTmdbId.isNotEmpty()) {
                id = lockedTmdbId
            }
            if (id.isEmpty() && video.tmdbSeriesId != null) {
                id = video.tmdbSeriesId.trim()
            }
            var seasonNumber =
                if (identity[0] <= 0 && lockedSeason > 0) lockedSeason else identity[0]
            if (id.isEmpty()) {
                val tryNames = ArrayList(names)
                if (bound != null &&
                    !bound.matchedTitle.isNullOrBlank() &&
                    !tryNames.contains(bound.matchedTitle.trim())
                ) {
                    tryNames.add(0, bound.matchedTitle.trim())
                }
                for (name in tryNames) {
                    var hits = tmdb(ctx, tmdbSearchPath(name, seasonNumber, video.year), "zh-CN")
                    id = exactSeries(hits, name, if (seasonNumber > 1) "" else video.year)
                    if (id.isEmpty() && yearOf(video.year).isNotEmpty()) {
                        hits = tmdb(ctx, tmdbSearchPath(name, seasonNumber, ""), "zh-CN")
                        id = exactSeries(hits, name, "")
                    }
                    if (id.isNotEmpty()) break
                }
            }
            if (!POSITIVE_ID.matcher(id).matches()) return source
            var showBackdrop = bound?.backdropUrl?.trim() ?: ""
            val images = TvTmdbArtworkClient.getImageBaseUrl(ctx)
            if (seasonNumber <= 0) {
                try {
                    val series = tmdb(ctx, "/tv/$id", "zh-CN")
                    if (showBackdrop.isEmpty()) {
                        val bp = text(series, "backdrop_path")
                        if (TMDB_IMAGE_PATH.matcher(bp).matches()) {
                            showBackdrop = "$images/t/p/w780$bp"
                        }
                    }
                } catch (_: Exception) {
                }
                if (seasonNumber < 0) seasonNumber = 1
            }
            val path = "/tv/$id/season/$seasonNumber"
            val zhRow =
                fromSeason(EMPTY, tmdb(ctx, path, "zh-CN"), id, seasonNumber, identity[1], images)
            if (zhRow === EMPTY) return source
            disk?.save("tmdb", "zh-CN", id, seasonNumber, zhRow)
            var zh = source.withFallback(zhRow)
            if (zh.overview.isEmpty() || zh.title.isEmpty()) {
                try {
                    val twRow =
                        fromSeason(
                            EMPTY,
                            tmdb(ctx, path, "zh-TW"),
                            id,
                            seasonNumber,
                            identity[1],
                            images
                        )
                    if (twRow !== EMPTY) zh = zh.withFallback(twRow)
                } catch (_: Exception) {
                }
            }
            if (zh.overview.isEmpty()) {
                try {
                    val raw =
                        fromSeason(
                            EMPTY,
                            tmdb(ctx, path, "en-US"),
                            id,
                            seasonNumber,
                            identity[1],
                            images
                        )
                    val en =
                        EMPTY.fill(
                            raw.title,
                            if (raw.overview.isEmpty()) "" else "英文简介 · ${raw.overview}",
                            raw.stillUrl
                        )
                    disk?.save("tmdb", "en-US", id, seasonNumber, en)
                    zh = zh.withFallback(en)
                } catch (_: IOException) {
                    zh = zh.failed()
                }
            }
            if (zh.stillUrl.isEmpty() && showBackdrop.isNotEmpty()) {
                zh = zh.fill("", "", showBackdrop)
            }
            return zh
        }

        @Throws(Exception::class)
        private fun emby(
            ctx: Context,
            site: Cms.Site,
            ep: Cms.Episode,
            source: TvEpisodeMetadata
        ): TvEpisodeMetadata {
            val playback = ep.url ?: ""
            val uriPath = URI.create(playback).path ?: return source
            val item = EMBY_ITEM.matcher(uriPath)
            if (!item.find()) return source
            val library = EmbyAccounts.open(ctx, site.api)
            if (library.headersFor(playback).isEmpty()) return source
            val id = item.group(1) ?: return source
            val detail = cached("emby/${library.accountId()}/$id") { library.detail(id) }
            return fromEmbyDetail(source, id, detail)
        }

        @JvmStatic
        fun fromEmbyDetail(
            source: TvEpisodeMetadata,
            id: String,
            detail: JSONObject?
        ): TvEpisodeMetadata {
            val list = detail?.optJSONArray("list")
            val row = list?.optJSONObject(0)
            if (row == null || id != row.optString("vod_id")) return source
            var still = text(row, "vod_pic")
            // The common Emby library also emits a URL for items without a Primary image.
            if (still.contains("tag=#") || still.endsWith("tag=")) still = ""
            return source.fill(text(row, "vod_name"), text(row, "vod_content"), still)
        }

        @JvmStatic
        fun norm(title: String?): String = if (title == null) "" else KinoEpisodeMetadataMatchSupport.norm(title)

        @JvmStatic
        fun exactSeries(json: JSONObject?, title: String?, year: String?): String =
            if (title == null) "" else KinoEpisodeMetadataMatchSupport.exactSeries(json, title, year)

        @JvmStatic
        fun fromSeason(
            source: TvEpisodeMetadata,
            season: JSONObject?,
            seriesId: String,
            seasonNumber: Int,
            episodeNumber: Int,
            imageBase: String
        ): TvEpisodeMetadata {
            if (season == null || season.optInt("season_number", -1) != seasonNumber) return source
            val eps = season.optJSONArray("episodes") ?: return source
            var match: JSONObject? = null
            for (i in 0 until eps.length()) {
                val row = eps.optJSONObject(i) ?: continue
                if (row.optInt("episode_number", -1) != episodeNumber ||
                    row.optInt("season_number", -1) != seasonNumber
                ) {
                    continue
                }
                if (row.has("show_id") && seriesId != row.optString("show_id")) continue
                if (match != null) return source
                match = row
            }
            if (match == null) return source
            val path = text(match, "still_path")
            val still =
                if (TMDB_IMAGE_PATH.matcher(path).matches()) "$imageBase/t/p/w300$path" else ""
            return source.fill(text(match, "name"), text(match, "overview"), still)
                .withBroadcastFacts(match, "air_date", "runtime")
        }

        @Throws(Exception::class)
        private fun tmdb(ctx: Context, path: String, language: String): JSONObject =
            cached("tmdb/${TvTmdbArtworkClient.getApiBaseUrl(ctx)}$language$path") {
                compact(TvTmdbArtworkClient.requestEpisodeMetadata(ctx, path, language))
            } ?: throw IOException("episode metadata unavailable")

        /**
         * Discard credits, translations and cast portraits before retaining a season in a 32-bit TV.
         */
        @JvmStatic
        @Throws(Exception::class)
        fun compact(json: JSONObject?): JSONObject? {
            if (json == null) return null
            val listName = if (json.has("episodes")) "episodes" else "results"
            val rows = json.optJSONArray(listName)
            val compact =
                JSONObject(
                    json,
                    arrayOf(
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
                    )
                )
            if (rows == null) return compact
            val items = JSONArray()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val keep =
                    JSONObject(
                        row,
                        arrayOf(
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
                        )
                    )
                val plot = text(row, "overview")
                if (plot.isNotEmpty()) keep.put("overview", synopsis(plot))
                items.put(keep)
            }
            return compact.put(listName, items)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun cached(key: String, fetch: Callable<JSONObject?>): JSONObject? {
            val hit = CACHE[key]
            if (hit != null && hit.expires > (System.nanoTime() / 1_000_000L)) return hit.value
            return REQUESTS.get(key) {
                val again = CACHE[key]
                if (again != null && again.expires > (System.nanoTime() / 1_000_000L)) {
                    return@get again.value
                }
                val value = fetch.call()
                if (!Thread.currentThread().isInterrupted) {
                    CACHE[key] = Timed(value, if (value == null) 30_000L else 1_800_000L)
                }
                value
            }
        }
    }
}
