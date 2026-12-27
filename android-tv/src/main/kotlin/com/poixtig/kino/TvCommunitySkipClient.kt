// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.util.LruCache
import com.poixtig.kino.core.KinoExecutors
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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
internal object TvCommunitySkipClient {
    const val PREF_FILE = "tv_community_skip"
    const val KEY_ENABLED = "community_skip_enabled"
    private const val TAG = "CommunitySkip"
    private const val ANIME_SKIP_CLIENT_ID = "th2oogUKrgOf1J8w8i6x2027"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaTypeOrNull()

    const val CONFIDENCE_REJECTED = 0
    const val CONFIDENCE_MEDIUM = 1
    const val CONFIDENCE_HIGH = 2

    const val DURATION_EXACT_TOLERANCE_SEC = 15
    const val DURATION_MAX_TOLERANCE_SEC = 90

    internal class ExternalIds(imdbId: String?, tvdbId: String?) {
        @JvmField val imdbId: String = imdbId?.trim().orEmpty()
        @JvmField val tvdbId: String = tvdbId?.trim().orEmpty()
    }

    internal class SkipWindow @JvmOverloads constructor(
        introStartSec: Int,
        introEndSec: Int,
        outroLeadSec: Int,
        source: String?,
        @JvmField val fetchedAtMs: Long,
        @JvmField val confidence: Int = CONFIDENCE_HIGH,
        referenceDurationSec: Int = 0,
        @JvmField val seasonNeighborFallback: Boolean = false,
        @JvmField val durationRejected: Boolean = false,
        checkedSources: String? = ""
    ) {
        @JvmField val introStartSec: Int = max(0, introStartSec)
        @JvmField val introEndSec: Int = max(0, introEndSec)
        @JvmField val outroLeadSec: Int = max(0, outroLeadSec)
        @JvmField val source: String = source.orEmpty()
        @JvmField val referenceDurationSec: Int = max(0, referenceDurationSec)
        @JvmField val checkedSources: String = checkedSources.orEmpty()

        fun valid(): Boolean =
            !durationRejected && confidence > CONFIDENCE_REJECTED && (introEndSec > 5 || outroLeadSec > 5)

        fun hasBoth(): Boolean = valid() && introEndSec > 5 && outroLeadSec > 5

        fun isManualPromptOnly(): Boolean = confidence == CONFIDENCE_MEDIUM || seasonNeighborFallback
    }

    private val CACHE = LruCache<String, SkipWindow>(96)
    private val SEASON_REF_CACHE = LruCache<String, SkipWindow>(64)
    private val EXTERNAL_IDS_CACHE = LruCache<String, ExternalIds>(96)
    private val MAL_ID_CACHE = LruCache<String, Int>(96)
    private val ANIME_SKIP_SHOW_CACHE = LruCache<Int, String>(64)
    private const val TTL_MS = 60L * 60L * 1000L
    private const val NEG_TTL_MS = 5L * 60L * 1000L
    private const val PER_SOURCE_TIMEOUT_MS = 3500L
    private const val RACE_BUDGET_MS = 4200L
    private const val MAX_SKIP_BODY_BYTES = 512 * 1024

    private val SKIP_POOL: ExecutorService
        get() = KinoExecutors.racePool()
    @Volatile private var skipHttpClient: OkHttpClient? = null

    private fun isAllDigits(s: String): Boolean = s.isNotEmpty() && s.all { it in '0'..'9' }

    @JvmStatic
    fun clearCache() {
        CACHE.evictAll()
        SEASON_REF_CACHE.evictAll()
    }

    @JvmStatic
    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    @JvmStatic
    fun isEnabled(ctx: Context?): Boolean = ctx != null && prefs(ctx).getBoolean(KEY_ENABLED, true)

    @JvmStatic
    fun setEnabled(ctx: Context?, enabled: Boolean) {
        if (ctx == null) return
        prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    @JvmStatic
    fun evaluateDurationConfidence(
        localDurSec: Int,
        refDurSec: Int,
        adjusted: Boolean,
        neighborFallback: Boolean
    ): Int {
        if (neighborFallback) return CONFIDENCE_MEDIUM
        if (localDurSec > 60 && refDurSec > 60) {
            val diff = abs(localDurSec - refDurSec)
            if (diff > DURATION_MAX_TOLERANCE_SEC) return CONFIDENCE_REJECTED
            if (diff > DURATION_EXACT_TOLERANCE_SEC || adjusted) return CONFIDENCE_MEDIUM
            return CONFIDENCE_HIGH
        }
        return if (adjusted) CONFIDENCE_MEDIUM else CONFIDENCE_HIGH
    }

    @JvmStatic
    fun resolveFromChapters(chapters: List<MoviePlayer.ChapterMark>?, durationSec: Int): SkipWindow? {
        if (chapters.isNullOrEmpty()) return null
        var introStartSec = 0
        var introEndSec = 0
        var outroLeadSec = 0
        val now = System.currentTimeMillis()
        for (ch in chapters) {
            if (ch == null || ch.title.isEmpty()) continue
            val norm = ch.title.lowercase(Locale.ROOT).trim()
            val len = ch.endSec - ch.startSec
            val isIntro = norm == "op" || norm == "op1" || norm == "op2" ||
                norm.startsWith("op ") || norm.startsWith("op:") || norm.startsWith("op.") || norm.startsWith("op-") ||
                norm.contains("opening") || norm.contains("intro") ||
                norm.contains("title sequence") || norm.contains("main title") ||
                norm.contains("片头") || norm.contains("片頭") ||
                norm.contains("主题曲") || norm.contains("主題曲") ||
                norm.contains("オープニング") || norm == "theme"
            val isOutro = norm == "ed" || norm == "ed1" || norm == "ed2" ||
                norm.startsWith("ed ") || norm.startsWith("ed:") || norm.startsWith("ed.") || norm.startsWith("ed-") ||
                norm == "pv" || norm.startsWith("pv ") || norm.startsWith("pv:") ||
                norm.contains("ending") || norm.contains("outro") || norm.contains("credits") ||
                norm.contains("closing") || norm.contains("end title") || norm.contains("staff roll") ||
                norm.contains("preview") || norm.contains("next episode") ||
                norm.contains("片尾") || norm.contains("演职员") || norm.contains("演職員") ||
                norm.contains("下集预告") || norm.contains("下集預告") ||
                norm.contains("次回予告") || norm.contains("予告") ||
                norm.contains("エンディング")
            if (isIntro && introEndSec == 0 && ch.startSec <= 720 && len in 10..240 &&
                (durationSec <= 0 || (ch.startSec < durationSec / 2 && ch.endSec < durationSec - 60))
            ) {
                introStartSec = ch.startSec
                introEndSec = ch.endSec
            } else if (isOutro && outroLeadSec == 0 && durationSec > 180 &&
                ch.startSec > durationSec / 2 && ch.startSec < durationSec - 5
            ) {
                val lead = durationSec - ch.startSec
                if (lead in 15..360) outroLeadSec = lead
            }
        }
        return if (introEndSec > 5 || outroLeadSec > 5) {
            SkipWindow(
                introStartSec, introEndSec, outroLeadSec, "内嵌章节", now,
                CONFIDENCE_HIGH, durationSec, false, false, "内嵌章节"
            )
        } else {
            null
        }
    }

    @JvmStatic
    fun resolve(
        ctx: Context?,
        title: String?,
        year: String?,
        seasonNumber: Int,
        episodeNumber: Int,
        durationSec: Int
    ): SkipWindow? = resolve(ctx, "", null, title, year, seasonNumber, episodeNumber, durationSec, null)

    @JvmStatic
    fun resolve(
        ctx: Context?,
        item: Cms.Video?,
        title: String?,
        year: String?,
        seasonNumber: Int,
        episodeNumber: Int,
        durationSec: Int
    ): SkipWindow? = resolve(ctx, "", item, title, year, seasonNumber, episodeNumber, durationSec, null)

    @JvmStatic
    fun peekOrProbeSeriesSupport(
        ctx: Context?,
        siteKey: String?,
        item: Cms.Video?,
        title: String?,
        year: String?,
        seasonNumber: Int,
        episodeNumber: Int
    ): SkipWindow? {
        if (ctx == null || !isEnabled(ctx) || title.isNullOrBlank()) return null
        val ep = max(1, episodeNumber)
        val win = resolve(ctx, siteKey, item, title, year, max(1, seasonNumber), ep, 0, null)
        return if (win != null && win.valid()) win else null
    }

    @JvmStatic
    fun resolve(
        ctx: Context?,
        siteKey: String?,
        item: Cms.Video?,
        title: String?,
        year: String?,
        seasonNumber: Int,
        episodeNumber: Int,
        durationSec: Int,
        chapterHint: SkipWindow?
    ): SkipWindow? {
        if (ctx == null || !isEnabled(ctx) || title.isNullOrBlank()) {
            return if (chapterHint != null && chapterHint.valid()) chapterHint else null
        }
        if (chapterHint != null && chapterHint.hasBoth()) return chapterHint
        if (episodeNumber <= 0) {
            return if (chapterHint != null && chapterHint.valid()) chapterHint else null
        }
        val season = max(1, seasonNumber)
        val safeSiteKey = siteKey?.trim().orEmpty()
        val vidId = item?.id.orEmpty()
        val ov = SeriesScrapeStore.load(ctx, safeSiteKey, vidId, title, year)
        val effectiveTitle = ov?.matchedTitle?.trim().takeUnless { it.isNullOrEmpty() } ?: title
        val effectiveYear = ov?.year?.trim().takeUnless { it.isNullOrEmpty() } ?: year
        var cleanTitle = TvSeriesScraper.cleanWorkTitle(effectiveTitle)
        if (cleanTitle.isEmpty()) cleanTitle = effectiveTitle.trim()
        val effectiveEpisode = if (ov != null && ov.episodeOffset != 0) {
            max(1, episodeNumber + ov.episodeOffset)
        } else {
            episodeNumber
        }
        val durBucket = if (durationSec > 60) durationSec / 15 else 0
        val subjectSuffix = if (ov != null && !ov.subjectId.isNullOrEmpty()) "|${ov.subjectId}" else ""
        val cacheKey = "${cleanTitle.lowercase(Locale.ROOT)}|s${season}e$effectiveEpisode|d$durBucket$subjectSuffix"
        val now = System.currentTimeMillis()
        val cached = CACHE.get(cacheKey)
        if (cached != null) {
            val ttl = if (cached.valid() || cached.durationRejected) TTL_MS else NEG_TTL_MS
            if (now - cached.fetchedAtMs < ttl) {
                if (cached.durationRejected && (chapterHint == null || !chapterHint.valid())) return cached
                val merged = mergeWindows(chapterHint, if (cached.valid()) cached else null, now)
                if (merged != null && merged.valid()) return merged
                return if (cached.checkedSources.isEmpty()) null else cached
            }
        }
        var checkedSummary = "SkipDB · IntroDB · TheIntroDB"
        try {
            var tmdbId = ""
            var art: TvTmdbArtworkClient.ArtworkResult? = null
            if (TvTmdbArtworkClient.hasValidApiKey(ctx)) {
                art = TvTmdbArtworkClient.resolveArtwork(ctx, item, cleanTitle, effectiveYear, true, null)
            }
            val ovSubject = ov?.subjectId?.trim().orEmpty()
            if (ov != null && "tmdb".equals(ov.metadataSource, ignoreCase = true) && isAllDigits(ovSubject)) {
                tmdbId = ovSubject
            } else if (art != null && !art.tmdbId.isNullOrEmpty()) {
                tmdbId = art.tmdbId
            }

            var querySeason = if (season == 1 && art != null && art.seasonNumber > 1) art.seasonNumber else season
            var queryEpisode = effectiveEpisode
            var sourceEpCount = 0
            item?.lines?.forEach { ln ->
                val sz = ln?.episodes?.size ?: 0
                if (sz > sourceEpCount) sourceEpCount = sz
            }
            if (art != null && !art.seasonSpans.isNullOrEmpty()) {
                if (season >= 2 && sourceEpCount >= 4 && (ov == null || ov.episodeOffset == 0)) {
                    val merged = TvTmdbArtworkClient.resolveMergedSeasonSplit(
                        art.seasonSpans, season, sourceEpCount, effectiveYear
                    )
                    if (merged != null) {
                        querySeason = merged.tmdbSeason
                        queryEpisode = effectiveEpisode + merged.episodeOffset
                    }
                } else if (season == 1) {
                    val s1Eps = art.seasonSpans.firstOrNull { it.seasonNumber == 1 }?.episodeCount ?: 0
                    if (s1Eps > 0 && effectiveEpisode > s1Eps) {
                        val mapped = TvTmdbArtworkClient.mapAbsoluteEpisodeToSeason(art.seasonSpans, effectiveEpisode)
                        querySeason = mapped[0]
                        queryEpisode = mapped[1]
                    }
                }
            }

            val extIds = if (tmdbId.isNotEmpty()) fetchTmdbExternalIds(ctx, tmdbId) else ExternalIds("", "")
            val imdbId = extIds.imdbId
            val tvdbId = extIds.tvdbId
            val finalTmdbId = tmdbId
            val fSeason = querySeason
            val fEpisode = queryEpisode
            val fAbsEpisode = effectiveEpisode
            val searchName = if (art != null && !art.localizedWebLogoTitle.isNullOrEmpty()) {
                art.localizedWebLogoTitle
            } else {
                cleanTitle
            }
            val fYear = effectiveYear

            val skipDbFut = if (imdbId.isNotEmpty()) {
                SKIP_POOL.submit<SkipWindow?> { querySkipDb(imdbId, fSeason, fEpisode, durationSec, now) }
            } else null
            val introDbFut = if (imdbId.isNotEmpty()) {
                SKIP_POOL.submit<SkipWindow?> { queryIntroDbApp(imdbId, fSeason, fEpisode, durationSec, now) }
            } else null
            val theIntroDbFut = if (finalTmdbId.isNotEmpty() || tvdbId.isNotEmpty() || imdbId.isNotEmpty()) {
                SKIP_POOL.submit<SkipWindow?> {
                    queryTheIntroDbBest(finalTmdbId, tvdbId, imdbId, fSeason, fEpisode, durationSec, now)
                }
            } else null
            val animeFut = SKIP_POOL.submit<SkipWindow?> {
                queryAnimeProviders(finalTmdbId, imdbId, searchName, fYear, fSeason, fAbsEpisode, fEpisode, durationSec, now)
            }

            val deadline = System.currentTimeMillis() + RACE_BUDGET_MS
            val skipDbWin = awaitFuture(skipDbFut, deadline)
            val introDbWin = awaitFuture(introDbFut, deadline)
            val theIntroDbWin = awaitFuture(theIntroDbFut, deadline)
            val animeWin = awaitFuture(animeFut, deadline)

            val queriedNames = ArrayList<String>(5)
            if (skipDbFut != null) queriedNames.add("SkipDB")
            if (introDbFut != null) queriedNames.add("IntroDB")
            if (theIntroDbFut != null) queriedNames.add("TheIntroDB")
            queriedNames.add("AniSkip")
            queriedNames.add("Anime-Skip")
            checkedSummary = queriedNames.joinToString(" · ")

            val anyDurationRejected =
                (skipDbWin?.durationRejected == true) ||
                    (introDbWin?.durationRejected == true) ||
                    (theIntroDbWin?.durationRejected == true) ||
                    (animeWin?.durationRejected == true)

            var win = chapterHint
            if (skipDbWin != null && skipDbWin.valid()) win = mergeWindows(win, skipDbWin, now)
            if (introDbWin != null && introDbWin.valid()) win = mergeWindows(win, introDbWin, now)
            if (theIntroDbWin != null && theIntroDbWin.valid()) win = mergeWindows(win, theIntroDbWin, now)
            if (animeWin != null && animeWin.valid()) win = mergeWindows(win, animeWin, now)

            val seasonRefKey = "${if (finalTmdbId.isNotEmpty()) "tmdb:$finalTmdbId" else cleanTitle.lowercase(Locale.ROOT)}|s$fSeason"

            if (win != null && win.valid()) {
                if (!win.seasonNeighborFallback && !win.source.contains("内嵌章节")) {
                    SEASON_REF_CACHE.put(seasonRefKey, win)
                }
                val tagged = SkipWindow(
                    win.introStartSec, win.introEndSec, win.outroLeadSec, win.source, now,
                    win.confidence, win.referenceDurationSec, win.seasonNeighborFallback, false, checkedSummary
                )
                CACHE.put(cacheKey, tagged)
                Log.i(
                    TAG,
                    "resolve title=$cleanTitle tmdb=$finalTmdbId s=$fSeason e=$fEpisode dur=$durationSec conf=${tagged.confidence} hit=${tagged.source}"
                )
                return tagged
            }

            if (anyDurationRejected) {
                val rej = SkipWindow(0, 0, 0, "", now, CONFIDENCE_REJECTED, 0, false, true, checkedSummary)
                CACHE.put(cacheKey, rej)
                Log.i(TAG, "resolve title=$cleanTitle durationRejected=true")
                return rej
            }

            var neighbor = SEASON_REF_CACHE.get(seasonRefKey)
            if (neighbor == null && fEpisode > 1 && imdbId.isNotEmpty()) {
                var ep1 = querySkipDb(imdbId, fSeason, 1, durationSec, now)
                if (ep1 == null || !ep1.valid()) {
                    ep1 = queryIntroDbApp(imdbId, fSeason, 1, durationSec, now)
                }
                if (ep1 != null && ep1.valid()) {
                    neighbor = ep1
                    SEASON_REF_CACHE.put(seasonRefKey, ep1)
                }
            }
            if (neighbor != null && neighbor.valid()) {
                val refWin = SkipWindow(
                    neighbor.introStartSec, neighbor.introEndSec, neighbor.outroLeadSec,
                    "${neighbor.source} · 同季参考", now, CONFIDENCE_MEDIUM,
                    neighbor.referenceDurationSec, true, false, checkedSummary
                )
                CACHE.put(cacheKey, refWin)
                return refWin
            }
        } catch (_: Throwable) {
        }
        val miss = SkipWindow(0, 0, 0, "", now, CONFIDENCE_REJECTED, 0, false, false, checkedSummary)
        CACHE.put(cacheKey, miss)
        return if (chapterHint != null && chapterHint.valid()) chapterHint else miss
    }

    private fun awaitFuture(fut: Future<SkipWindow?>?, deadlineMs: Long): SkipWindow? {
        if (fut == null) return null
        val rem = max(50L, deadlineMs - System.currentTimeMillis())
        return try {
            fut.get(rem, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            fut.cancel(true)
            null
        }
    }

    private fun queryAnimeProviders(
        tmdbId: String,
        imdbId: String,
        searchName: String,
        year: String?,
        querySeason: Int,
        absEpisode: Int,
        seasonEpisode: Int,
        durationSec: Int,
        now: Long
    ): SkipWindow? {
        val malId = resolveMalId(tmdbId, imdbId, searchName, year, querySeason)
        if (malId <= 0) return null
        var ani = queryAniSkip(malId, seasonEpisode, durationSec, now)
        if ((ani == null || !ani.valid()) && absEpisode != seasonEpisode) {
            ani = queryAniSkip(malId, absEpisode, durationSec, now)
        }
        if (ani != null && ani.hasBoth()) return ani
        val askip = queryAnimeSkip(malId, absEpisode, seasonEpisode, durationSec, now)
        return mergeWindows(ani, askip, now)
    }

    @JvmStatic
    fun parseSkipDbJson(body: String?, durationSec: Int, now: Long): SkipWindow? =
        KinoCommunitySkipParserSupport.parseSkipDbJson(body, durationSec, now)

    private fun querySkipDb(imdbId: String, season: Int, episode: Int, durationSec: Int, now: Long): SkipWindow? = try {
        val url = StringBuilder("https://api.skipdb.tv/api/segments?imdb_id=")
            .append(imdbId).append("&season=").append(season).append("&episode=").append(episode)
            .append("&adjust=conservative")
        if (durationSec > 60) url.append("&duration=").append(durationSec)
        parseSkipDbJson(httpGet(url.toString()), durationSec, now)
    } catch (_: Throwable) {
        null
    }

    private fun queryTheIntroDbBest(
        tmdbId: String,
        tvdbId: String,
        imdbId: String,
        season: Int,
        episode: Int,
        durationSec: Int,
        now: Long
    ): SkipWindow? {
        val v4 = queryTheIntroDb(tmdbId, tvdbId, imdbId, season, episode, durationSec, now, "v4")
        if (v4 != null && (v4.valid() || v4.durationRejected)) return v4
        return queryTheIntroDb(tmdbId, "", imdbId, season, episode, durationSec, now, "v3")
    }

    private fun queryTheIntroDb(
        tmdbId: String?,
        tvdbId: String?,
        imdbId: String?,
        season: Int,
        episode: Int,
        durationSec: Int,
        now: Long,
        apiVersion: String
    ): SkipWindow? = try {
        val url = StringBuilder("https://api.theintrodb.org/").append(apiVersion).append("/media?")
        when {
            "v4" == apiVersion && !tvdbId.isNullOrEmpty() -> url.append("tvdb_id=").append(tvdbId)
            !tmdbId.isNullOrEmpty() -> url.append("tmdb_id=").append(tmdbId)
            !imdbId.isNullOrEmpty() -> url.append("imdb_id=").append(imdbId)
            else -> return null
        }
        url.append("&season=").append(season).append("&episode=").append(episode)
        if ("v4" == apiVersion) {
            url.append("&details=true")
            if (durationSec > 60) url.append("&duration_ms=").append(durationSec.toLong() * 1000L)
        }
        parseTheIntroDbJson(httpGet(url.toString()), durationSec, now)
    } catch (_: Throwable) {
        null
    }

    @JvmStatic
    fun parseTheIntroDbJson(body: String?, durationSec: Int, now: Long): SkipWindow? =
        KinoCommunitySkipParserSupport.parseTheIntroDbJson(body, durationSec, now)

    private fun fetchTmdbExternalIds(ctx: Context, tmdbId: String): ExternalIds {
        EXTERNAL_IDS_CACHE.get(tmdbId)?.let { return it }
        var imdb = ""
        var tvdb = ""
        try {
            val key = TvTmdbArtworkClient.getApiKey(ctx)
            if (key.isNullOrEmpty()) return ExternalIds("", "")
            var apiBase = TvTmdbArtworkClient.getApiBaseUrl(ctx).orEmpty().ifEmpty { "https://api.themoviedb.org" }
            while (apiBase.endsWith("/")) apiBase = apiBase.substring(0, apiBase.length - 1)
            val pathPrefix = if (apiBase.endsWith("/3")) "" else "/3"
            val bearer = TvTmdbArtworkClient.isBearerToken(key)
            val url = "$apiBase$pathPrefix/tv/$tmdbId/external_ids" +
                if (bearer) "" else "?api_key=${URLEncoder.encode(key, "UTF-8")}"
            val rb = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "Kino-TV/1.0")
            if (bearer) rb.header("Authorization", "Bearer $key")
            getSkipHttpClient().newCall(rb.build()).execute().use { resp ->
                val raw = if (resp.isSuccessful) readBoundedUtf8(resp.body, MAX_SKIP_BODY_BYTES) else null
                if (!raw.isNullOrEmpty()) {
                    val obj = JSONObject(raw)
                    val rawImdb = obj.optString("imdb_id", "").trim()
                    if (rawImdb.startsWith("tt")) imdb = rawImdb
                    val tvdbNum = obj.optLong("tvdb_id", 0L)
                    if (tvdbNum > 0L) tvdb = tvdbNum.toString()
                }
            }
        } catch (_: Throwable) {
        }
        val result = ExternalIds(imdb, tvdb)
        if (imdb.isNotEmpty() || tvdb.isNotEmpty()) EXTERNAL_IDS_CACHE.put(tmdbId, result)
        return result
    }

    private fun queryIntroDbApp(imdbId: String, season: Int, episode: Int, durationSec: Int, now: Long): SkipWindow? = try {
        val url = "https://api.introdb.app/segments?imdb_id=$imdbId&season=$season&episode=$episode"
        val body = httpGet(url)
        if (body == null || !body.trim().startsWith("{")) return null
        val root = JSONObject(body)
        var introStartSec = 0
        var introEndSec = 0
        var outroLeadSec = 0
        var refDurSec = 0

        var recapStart = -1
        var recapEnd = -1
        val recap = root.optJSONObject("recap")
        if (recap != null && !root.optBoolean("no_recap", false)) {
            var rs = recap.optDouble("start_sec", 0.0).roundToInt()
            var re = recap.optDouble("end_sec", 0.0).roundToInt()
            if (re <= 0) {
                re = (recap.optLong("end_ms", 0L) / 1000L).toInt()
                rs = (recap.optLong("start_ms", 0L) / 1000L).toInt()
            }
            if (re > rs + 5 && re <= 600) {
                recapStart = max(0, rs)
                recapEnd = re
            }
        }

        val intro = root.optJSONObject("intro")
        if (intro != null && !root.optBoolean("no_intro", false)) {
            var endSec = intro.optDouble("end_sec", 0.0).roundToInt()
            var startSec = intro.optDouble("start_sec", 0.0).roundToInt()
            if (endSec <= 0) {
                endSec = (intro.optLong("end_ms", 0L) / 1000L).toInt()
                startSec = (intro.optLong("start_ms", 0L) / 1000L).toInt()
            }
            if (endSec in 6..599) {
                introStartSec = max(0, startSec)
                introEndSec = endSec
            }
        }
        if (introEndSec > 5 && recapEnd > 0 && introStartSec >= recapEnd && (introStartSec - recapEnd) <= 15) {
            introStartSec = recapStart
        }

        val outro = root.optJSONObject("outro")
        if (outro != null && !root.optBoolean("no_outro", false)) {
            var startSec = outro.optDouble("start_sec", 0.0).roundToInt()
            var endSec = outro.optDouble("end_sec", 0.0).roundToInt()
            if (startSec <= 0) startSec = (outro.optLong("start_ms", 0L) / 1000L).toInt()
            if (endSec <= 0) endSec = (outro.optLong("end_ms", 0L) / 1000L).toInt()
            if (endSec > 180) refDurSec = endSec
            val baseDur = if (refDurSec > 180) refDurSec else durationSec
            if (baseDur > 180 && startSec > 120 && startSec < baseDur - 5) {
                val lead = baseDur - startSec
                if (lead in 10..600) outroLeadSec = lead
            }
        }
        if (introEndSec > 5 || outroLeadSec > 5) {
            val conf = evaluateDurationConfidence(durationSec, refDurSec, false, false)
            if (conf == CONFIDENCE_REJECTED) {
                SkipWindow(0, 0, 0, "IntroDB", now, CONFIDENCE_REJECTED, refDurSec, false, true, "")
            } else {
                SkipWindow(introStartSec, introEndSec, outroLeadSec, "IntroDB", now, conf, refDurSec, false, false, "")
            }
        } else {
            null
        }
    } catch (_: Throwable) {
        null
    }

    private fun getSkipHttpClient(): OkHttpClient {
        skipHttpClient?.let { return it }
        return TvTmdbArtworkClient.getTmdbOkHttpClient()
            .newBuilder()
            .connectTimeout(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PER_SOURCE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
            .also { skipHttpClient = it }
    }

    private fun httpGet(urlStr: String): String? = try {
        val req = Request.Builder()
            .url(urlStr)
            .header("Accept", "application/json")
            .header("User-Agent", "Kino-TV/1.0")
            .build()
        getSkipHttpClient().newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) null else readBoundedUtf8(resp.body, MAX_SKIP_BODY_BYTES)
        }
    } catch (_: Throwable) {
        null
    }

    private fun httpPostJson(urlStr: String, jsonBody: String, clientIdHeader: String?): String? = try {
        val rb = Request.Builder()
            .url(urlStr)
            .post(jsonBody.toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .header("User-Agent", "Kino-TV/1.0")
        if (!clientIdHeader.isNullOrEmpty()) rb.header("X-Client-ID", clientIdHeader)
        getSkipHttpClient().newCall(rb.build()).execute().use { resp ->
            if (!resp.isSuccessful) null else readBoundedUtf8(resp.body, MAX_SKIP_BODY_BYTES)
        }
    } catch (_: Throwable) {
        null
    }

    @Throws(IOException::class)
    private fun readBoundedUtf8(body: ResponseBody?, maxBytes: Int): String? {
        if (body == null || maxBytes <= 0) return null
        if (body.contentLength() > maxBytes) return null
        body.byteStream().use { input ->
            ByteArrayOutputStream().use { out ->
                val buf = ByteArray(4096)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    if (out.size() + n > maxBytes) return null
                    out.write(buf, 0, n)
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        }
    }

    @JvmStatic
    fun formatSec(sec: Int): String = KinoCommunitySkipParserSupport.formatSec(sec)

    @JvmStatic
    fun formatRange(startSec: Int, endSec: Int): String =
        KinoCommunitySkipParserSupport.formatRange(startSec, endSec)

    @JvmStatic
    fun mergeWindows(primary: SkipWindow?, secondary: SkipWindow?, now: Long): SkipWindow? =
        KinoCommunitySkipParserSupport.mergeWindows(primary, secondary, now)

    private fun resolveMalId(
        tmdbId: String?,
        imdbId: String?,
        title: String?,
        year: String?,
        seasonNumber: Int
    ): Int {
        val cacheKey = if (!tmdbId.isNullOrEmpty()) {
            "tmdb:$tmdbId:s${max(1, seasonNumber)}"
        } else {
            "title:${title?.lowercase(Locale.ROOT).orEmpty()}"
        }
        MAL_ID_CACHE.get(cacheKey)?.let { if (it > 0) return it }
        var mal = 0
        try {
            if (!tmdbId.isNullOrEmpty()) {
                mal = extractMalIdFromArm(
                    httpGet("https://arm.haglund.dev/api/v2/themoviedb?id=$tmdbId"),
                    max(1, seasonNumber)
                )
            }
            if (mal <= 0 && !tmdbId.isNullOrEmpty()) {
                mal = extractMalId(httpGet("https://relations.yuna.moe/api/v2/ids?source=themoviedb&id=$tmdbId"))
            }
            if (mal <= 0 && !imdbId.isNullOrEmpty()) {
                mal = extractMalId(httpGet("https://relations.yuna.moe/api/v2/ids?source=imdb&id=$imdbId"))
            }
            val t = title?.trim().orEmpty()
            if (mal <= 0 && t.isNotEmpty()) mal = resolveMalIdViaAniList(t)
            if (mal <= 0 && t.isNotEmpty()) mal = resolveMalIdViaJikan(t)
        } catch (_: Throwable) {
        }
        if (mal > 0) MAL_ID_CACHE.put(cacheKey, mal)
        return mal
    }

    @JvmStatic
    fun extractMalIdFromArm(body: String?, targetSeason: Int): Int {
        if (body == null || !body.trim().startsWith("[")) return 0
        return try {
            val arr = JSONArray(body)
            var fallbackMal = 0
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val mal = item.optInt("myanimelist", 0)
                if (mal <= 0) continue
                if (fallbackMal <= 0) fallbackMal = mal
                if (item.optInt("themoviedb-season", 0) == targetSeason && targetSeason > 0) return mal
            }
            if (targetSeason <= 1) fallbackMal else 0
        } catch (_: Throwable) {
            0
        }
    }

    private fun resolveMalIdViaAniList(title: String): Int = try {
        val vars = JSONObject().put("search", title)
        val payload = JSONObject()
            .put("query", "query(\$search:String){Media(search:\$search,type:ANIME){idMal}}")
            .put("variables", vars)
        val body = httpPostJson("https://graphql.anilist.co", payload.toString(), null)
        if (body == null || !body.trim().startsWith("{")) 0
        else JSONObject(body).optJSONObject("data")?.optJSONObject("Media")?.optInt("idMal", 0) ?: 0
    } catch (_: Throwable) {
        0
    }

    private fun resolveMalIdViaJikan(title: String): Int = try {
        val url = "https://api.jikan.moe/v4/anime?q=${URLEncoder.encode(title, "UTF-8")}&limit=3"
        val body = httpGet(url)
        if (body == null || !body.trim().startsWith("{")) 0
        else JSONObject(body).optJSONArray("data")?.optJSONObject(0)?.optInt("mal_id", 0) ?: 0
    } catch (_: Throwable) {
        0
    }

    @JvmStatic
    fun extractMalId(body: String?): Int {
        if (body == null || !body.trim().startsWith("{")) return 0
        return try {
            val obj = JSONObject(body)
            val mal = obj.optInt("myanimelist", 0)
            if (mal > 0) mal else obj.optInt("mal", 0)
        } catch (_: Throwable) {
            0
        }
    }

    private fun queryAniSkip(malId: Int, episode: Int, durationSec: Int, now: Long): SkipWindow? = try {
        val base = "https://api.aniskip.com/v2/skip-times/$malId/$episode?types=op&types=ed&types=mixed-op&types=mixed-ed"
        if (durationSec > 60) {
            val exact = parseAniSkipJson(httpGet("$base&episodeLength=$durationSec"), durationSec, now)
            if (exact != null && (exact.valid() || exact.durationRejected)) return exact
        }
        parseAniSkipJson(httpGet("$base&episodeLength=0"), durationSec, now)
    } catch (_: Throwable) {
        null
    }

    @JvmStatic
    fun parseAniSkipJson(body: String?, durationSec: Int, now: Long): SkipWindow? =
        KinoAnimeSkipParserSupport.parseAniSkipJson(body, durationSec, now)

    private fun queryAnimeSkip(
        malId: Int,
        absEpisode: Int,
        seasonEpisode: Int,
        durationSec: Int,
        now: Long
    ): SkipWindow? = try {
        var showId = ANIME_SKIP_SHOW_CACHE.get(malId)
        if (showId == null) {
            val vars = JSONObject().put("malId", malId.toString())
            val payload = JSONObject()
                .put("query", "query(\$malId:String!){findShowsByExternalId(service:MAL,serviceId:\$malId){id}}")
                .put("variables", vars)
            val body = httpPostJson("https://api.anime-skip.com/graphql", payload.toString(), ANIME_SKIP_CLIENT_ID)
            showId = if (body != null && body.trim().startsWith("{")) {
                JSONObject(body).optJSONObject("data")
                    ?.optJSONArray("findShowsByExternalId")
                    ?.optJSONObject(0)
                    ?.optString("id", "")?.trim().orEmpty()
            } else ""
            ANIME_SKIP_SHOW_CACHE.put(malId, showId)
        }
        if (showId.isEmpty()) return null
        val epVars = JSONObject().put("showId", showId)
        val epPayload = JSONObject()
            .put("query", "query(\$showId:ID!){findEpisodesByShowId(showId:\$showId){number absoluteNumber timestamps{at type{name}}}}")
            .put("variables", epVars)
        val epBody = httpPostJson("https://api.anime-skip.com/graphql", epPayload.toString(), ANIME_SKIP_CLIENT_ID)
        parseAnimeSkipEpisodesJson(epBody, absEpisode, seasonEpisode, durationSec, now)
    } catch (_: Throwable) {
        null
    }

    @JvmStatic
    fun parseAnimeSkipEpisodesJson(
        body: String?,
        absEpisode: Int,
        seasonEpisode: Int,
        durationSec: Int,
        now: Long
    ): SkipWindow? = KinoAnimeSkipParserSupport.parseAnimeSkipEpisodesJson(
        body, absEpisode, seasonEpisode, durationSec, now
    )
}
