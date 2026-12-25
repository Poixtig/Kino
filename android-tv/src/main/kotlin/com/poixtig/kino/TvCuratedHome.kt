/* SPDX-License-Identifier: GPL-3.0-only */
package com.poixtig.kino

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.Random
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

/**
 * Source-independent curated TV Home recommendations (recent hot dramas & movies).
 *
 * Metadata-only catalog from approved public Douban trending collections plus offline seeds.
 * Never bundles or provides playable stream URLs: selecting any title resolves playable lines
 * strictly from the user's own added sources.
 */
internal object TvCuratedHome {
    private val SLASH_SEP_PAT: Pattern = Pattern.compile("\\s*/\\s*")
    private val RX_DOUBAN_ID: Pattern = Pattern.compile("^\\d{5,12}$")
    private val YEAR_PATTERN: Pattern = Pattern.compile("\\b((?:19|20)\\d{2})\\b")

    const val CURATED_SITE_KEY = "__tv_curated_home__"
    const val TAG_MOVIE = "电影"
    const val TAG_DRAMA = "剧集"
    const val TAG_ANIME = "动漫"
    const val TAG_VARIETY = "综艺"
    private const val CACHE_FILE = "tv_curated_home_recent_v5.json"
    private const val LEGACY_CACHE_FILE = "tv_curated_home_v1.json"
    private const val CACHE_TTL_MS = 2L * 60L * 60L * 1000L
    const val STALE_CACHE_MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L

    // Separate coordinator pool from parallel fetch pool to prevent bounded-pool self-starvation.
    private val COORDINATOR_POOL: ThreadPoolExecutor = createPool(2, "tv-curated-coord")
    private val CURATED_POOL: ThreadPoolExecutor = createPool(10, "tv-curated-io")

    private val SESSION_BID: String = generateSessionBid()

    @Volatile
    private var memoryCatalog: Catalog? = null

    @Volatile
    private var memoryLoadedAtMs: Long = 0L

    private val fetchInFlight = AtomicBoolean(false)

    private fun createPool(size: Int, name: String): ThreadPoolExecutor =
        ThreadPoolExecutor(
            size,
            size,
            20L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue()
        ) { r ->
            Thread(r, name).apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

    private fun generateSessionBid(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val rnd = Random()
        val sb = StringBuilder(11)
        for (i in 0 until 11) {
            sb.append(chars[rnd.nextInt(chars.length)])
        }
        return sb.toString()
    }

    class Catalog(
        hero: List<Cms.Video>,
        hotDramas: List<Cms.Video>,
        hotMovies: List<Cms.Video>,
        hotAnime: List<Cms.Video>?,
        hotVariety: List<Cms.Video>?,
        @JvmField val live: Boolean,
        @JvmField val stale: Boolean,
        doubanHotMovies: List<Cms.Video>? = null,
        intlHotMovies: List<Cms.Video>? = null,
        @JvmField val intlMoviesSource: String = "IMDb",
        doubanHotAnime: List<Cms.Video>? = null,
        bangumiHotAnime: List<Cms.Video>? = null,
        doubanHotVariety: List<Cms.Video>? = null,
        tmdbHotVariety: List<Cms.Video>? = null,
        @JvmField val animeIntlSource: String = "AniList",
    ) {
        @JvmField val hero: List<Cms.Video> = Collections.unmodifiableList(hero)
        @JvmField val hotDramas: List<Cms.Video> = Collections.unmodifiableList(hotDramas)
        @JvmField val hotMovies: List<Cms.Video> = Collections.unmodifiableList(hotMovies)
        @JvmField val hotAnime: List<Cms.Video> =
            Collections.unmodifiableList(hotAnime ?: emptyList())
        @JvmField val hotVariety: List<Cms.Video> =
            Collections.unmodifiableList(hotVariety ?: emptyList())
        @JvmField val doubanHotMovies: List<Cms.Video> =
            Collections.unmodifiableList(doubanHotMovies ?: hotMovies)
        @JvmField val intlHotMovies: List<Cms.Video> =
            Collections.unmodifiableList(intlHotMovies ?: hotMovies)
        @JvmField val doubanHotAnime: List<Cms.Video> =
            Collections.unmodifiableList(doubanHotAnime ?: (hotAnime ?: emptyList()))
        @JvmField val bangumiHotAnime: List<Cms.Video> =
            Collections.unmodifiableList(bangumiHotAnime ?: (hotAnime ?: emptyList()))
        @JvmField val doubanHotVariety: List<Cms.Video> =
            Collections.unmodifiableList(doubanHotVariety ?: (hotVariety ?: emptyList()))
        @JvmField val tmdbHotVariety: List<Cms.Video> =
            Collections.unmodifiableList(tmdbHotVariety ?: (hotVariety ?: emptyList()))

        constructor(
            hero: List<Cms.Video>,
            hotDramas: List<Cms.Video>,
            hotMovies: List<Cms.Video>,
            live: Boolean
        ) : this(hero, hotDramas, hotMovies, emptyList(), emptyList(), live, false)

        constructor(
            hero: List<Cms.Video>,
            hotDramas: List<Cms.Video>,
            hotMovies: List<Cms.Video>,
            live: Boolean,
            stale: Boolean
        ) : this(hero, hotDramas, hotMovies, emptyList(), emptyList(), live, stale)
    }

    fun interface Listener {
        fun onReady(catalog: Catalog)
    }

    @JvmStatic
    fun normalizeDoubanImageUrl(raw: String?, upgradeLarge: Boolean): String =
        KinoCuratedHomeMatchAndUrlSupport.normalizeDoubanImageUrl(raw, upgradeLarge)

    @JvmStatic
    fun heroEyebrowFor(item: Cms.Video?): String {
        if (item == null || item.tag == null) return "豆瓣近期热榜 · 精选推荐"
        val tag = item.tag.trim()
        if (TAG_MOVIE == tag) return "豆瓣近期热榜 · 电影"
        if (TAG_DRAMA == tag || "电视剧" == tag) return "豆瓣近期热榜 · 电视剧"
        if (TAG_ANIME == tag) {
            if (item.id != null && item.id.startsWith("curated:bili")) {
                return "B站近期热榜 · 动漫"
            }
            return "豆瓣/B站近期热榜 · 动漫"
        }
        if (TAG_VARIETY == tag) return "豆瓣近期热榜 · 综艺"
        return "豆瓣近期热榜 · 精选推荐"
    }

    @JvmStatic
    fun isMemoryCatalogStale(): Boolean {
        val mem = memoryCatalog
        if (mem == null || !mem.live || mem.stale) return true
        val age = System.currentTimeMillis() - memoryLoadedAtMs
        return age < 0L || age >= CACHE_TTL_MS
    }

    @JvmStatic
    fun curatedSite(): Cms.Site =
        Cms.Site().apply {
            key = CURATED_SITE_KEY
            name = "近期热门"
            type = 1
            api = ""
            searchable = false
        }

    @JvmStatic
    fun isCuratedSite(site: Cms.Site?): Boolean = site != null && CURATED_SITE_KEY == site.key

    @JvmStatic
    fun peekOrSeed(): Catalog = peekOrSeed(null)

    @JvmStatic
    fun peekOrSeed(a: MainActivity?): Catalog {
        val cached = memoryCatalog
        if (cached != null && (cached.hotDramas.isNotEmpty() || cached.hotMovies.isNotEmpty())) {
            return cached
        }
        if (a != null && !a.privateMode) {
            try {
                val now = System.currentTimeMillis()
                // Allow stale-while-revalidate on cold start so Home immediately renders real
                // posters instead of poster-less offline seeds while fresh rankings load.
                var disk = readDiskCache(File(a.cacheDir, CACHE_FILE), now, true)
                if (disk == null) {
                    val legacy = readDiskCache(File(a.cacheDir, LEGACY_CACHE_FILE), now, true)
                    if (legacy != null) {
                        disk =
                            buildCatalog(
                                legacy.hotDramas,
                                legacy.hotMovies,
                                seedAnime(),
                                seedVariety(),
                                true,
                                true
                            )
                    }
                }
                if (disk != null) {
                    memoryCatalog = disk
                    memoryLoadedAtMs = if (disk.stale) 0L else now
                    return disk
                }
            } catch (_: Throwable) {
            }
        }
        return buildCatalog(seedDramas(), seedMovies(), seedAnime(), seedVariety(), false, false)
    }

    @JvmStatic
    fun loadAsync(a: MainActivity?, listener: Listener?) {
        if (a == null || a.privateMode || a.isFinishing) return
        val now = System.currentTimeMillis()
        val mem = memoryCatalog
        if (mem != null && mem.live && !mem.stale && (now - memoryLoadedAtMs) < CACHE_TTL_MS) {
            if (listener != null) a.ui.post { listener.onReady(mem) }
            return
        }
        if (!fetchInFlight.compareAndSet(false, true)) return
        val cacheFile = File(a.cacheDir, CACHE_FILE)
        COORDINATOR_POOL.execute {
            try {
                val disk = readDiskCache(cacheFile, now, false)
                if (disk != null) {
                    memoryCatalog = disk
                    memoryLoadedAtMs = now
                    if (listener != null && !a.isFinishing && !a.privateMode) {
                        a.ui.post { listener.onReady(disk) }
                    }
                    return@execute
                }
                // Fetch global multi-category Douban charts + Bilibili anime rank in parallel
                // over shared HTTP/2 connection pool (zero self-starvation).
                val doubanSpecs =
                    arrayOf(
                        // Recent weekly & currently airing hot TV dramas (not static all-time charts)
                        arrayOf("tv_global_best_weekly", "https://m.douban.com/tv/"),
                        arrayOf("tv_chinese_best_weekly", "https://m.douban.com/tv/"),
                        arrayOf("tv_domestic", "https://m.douban.com/tv/"),
                        arrayOf("tv_american", "https://m.douban.com/tv/"),
                        arrayOf("tv_korean", "https://m.douban.com/tv/"),
                        // In-theater & weekly hot recent movies
                        arrayOf("movie_showing", "https://m.douban.com/movie/"),
                        arrayOf("movie_weekly_best", "https://m.douban.com/movie/"),
                        arrayOf("movie_hot_gaia", "https://m.douban.com/movie/"),
                        // Recent hot anime
                        arrayOf("tv_animation", "https://m.douban.com/tv/"),
                        // Recent domestic & global variety shows
                        arrayOf("show_domestic", "https://m.douban.com/tv/"),
                        arrayOf("show_foreign", "https://m.douban.com/tv/")
                    )
                val bodies = arrayOfNulls<String>(doubanSpecs.size + 8)
                val tasks = ArrayList<Future<*>>(bodies.size)
                for (idx in doubanSpecs.indices) {
                    tasks.add(
                        CURATED_POOL.submit {
                            val url =
                                "https://m.douban.com/rexxar/api/v2/subject_collection/${doubanSpecs[idx][0]}/items?start=0&count=24"
                            bodies[idx] = httpGet(url, doubanSpecs[idx][1])
                        }
                    )
                }
                // Bilibili PGC anime & guochuang rank as fast fallback/enrichment for Anime
                val biliBangumiIdx = doubanSpecs.size
                val biliGuochuangIdx = doubanSpecs.size + 1
                val aniListIdx = doubanSpecs.size + 2
                val imdbMoviesIdx = doubanSpecs.size + 3
                val tmdbMoviesIdx = doubanSpecs.size + 4
                val tmdbVarietyIdx = doubanSpecs.size + 5
                val tmdbAnimeIdx = doubanSpecs.size + 6
                val tmdbDramasIdx = doubanSpecs.size + 7
                tasks.add(
                    CURATED_POOL.submit {
                        bodies[biliBangumiIdx] =
                            httpGet(
                                "https://api.bilibili.com/pgc/web/rank/list?day=3&season_type=1",
                                "https://www.bilibili.com/"
                            )
                    }
                )
                tasks.add(
                    CURATED_POOL.submit {
                        bodies[biliGuochuangIdx] =
                            httpGet(
                                "https://api.bilibili.com/pgc/web/rank/list?day=3&season_type=4",
                                "https://www.bilibili.com/"
                            )
                    }
                )
                // AniList dropped to avoid duplicate English/Romanji titles; TMDB (zh-CN) + Douban provide unified Chinese anime titles.
                bodies[aniListIdx] = ""
                // IMDb popular movies chart (JSON-LD extraction)
                tasks.add(
                    CURATED_POOL.submit {
                        bodies[imdbMoviesIdx] =
                            httpGet(
                                "https://www.imdb.com/chart/moviemeter/",
                                "https://www.imdb.com/"
                            )
                    }
                )
                // TMDB popular movies & variety (when TMDB API key is configured)
                val tmdbKey = TvTmdbArtworkClient.getApiKey(a)
                val tmdbApiBase = TvTmdbArtworkClient.getApiBaseUrl(a).trimEnd('/')
                val tmdbImgBase = TvTmdbArtworkClient.getImageBaseUrl(a).trimEnd('/')
                val currentYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                val minRecentYear = currentYear - 1
                if (tmdbKey.length >= 16) {
                    // Use first_air_date.gte (recent 2 years) + weekly trending so decades-old ongoing
                    // anime (e.g. 1999) or old variety shows (e.g. 2016) never dominate recent shelves.
                    val recentDebutCutoff = "$minRecentYear-01-01"
                    tasks.add(
                        CURATED_POOL.submit {
                            bodies[tmdbMoviesIdx] =
                                httpGet(
                                    "$tmdbApiBase/3/trending/movie/week?api_key=$tmdbKey&language=zh-CN&page=1",
                                    "https://www.themoviedb.org/"
                                )
                        }
                    )
                    tasks.add(
                        CURATED_POOL.submit {
                            bodies[tmdbVarietyIdx] =
                                httpGet(
                                    "$tmdbApiBase/3/discover/tv?api_key=$tmdbKey&with_genres=10764|10767&first_air_date.gte=$recentDebutCutoff&sort_by=popularity.desc&language=zh-CN&page=1",
                                    "https://www.themoviedb.org/"
                                )
                        }
                    )
                    tasks.add(
                        CURATED_POOL.submit {
                            bodies[tmdbAnimeIdx] =
                                httpGet(
                                    "$tmdbApiBase/3/discover/tv?api_key=$tmdbKey&with_genres=16&first_air_date.gte=$recentDebutCutoff&sort_by=popularity.desc&language=zh-CN&page=1",
                                    "https://www.themoviedb.org/"
                                )
                        }
                    )
                    tasks.add(
                        CURATED_POOL.submit {
                            bodies[tmdbDramasIdx] =
                                httpGet(
                                    "$tmdbApiBase/3/trending/tv/week?api_key=$tmdbKey&language=zh-CN&page=1",
                                    "https://www.themoviedb.org/"
                                )
                        }
                    )
                }

                val deadlineMs = System.currentTimeMillis() + 4200L
                for (f in tasks) {
                    val rem = max(1L, deadlineMs - System.currentTimeMillis())
                    try {
                        f.get(rem, TimeUnit.MILLISECONDS)
                    } catch (_: Throwable) {
                        f.cancel(true)
                    }
                }
                val doubanDramas =
                    filterRecentVideos(
                        interleaveVideoLists(
                            listOf(
                                parseCollectionVideos(bodies[0], TAG_DRAMA),
                                parseCollectionVideos(bodies[1], TAG_DRAMA),
                                parseCollectionVideos(bodies[2], TAG_DRAMA),
                                parseCollectionVideos(bodies[3], TAG_DRAMA),
                                parseCollectionVideos(bodies[4], TAG_DRAMA)
                            ),
                            24
                        ),
                        minRecentYear
                    )
                val tmdbDramasParsed =
                    filterRecentVideos(
                        parseTmdbListJson(bodies[tmdbDramasIdx], tmdbImgBase, TAG_DRAMA),
                        minRecentYear
                    )
                // Exclude micro/short dramas (短剧/微短剧) from 热门剧集
                val isShortDrama: (Cms.Video) -> Boolean = { v ->
                    val g = (v.genre ?: "") + " " + (v.remarks ?: "")
                    g.contains("短剧") || g.contains("微短剧")
                }
                val cleanDoubanDramas = doubanDramas.filterNot(isShortDrama)
                val cleanTmdbDramas = tmdbDramasParsed.filterNot(isShortDrama)
                // Douban primary, TMDB supplementary appended after Douban with title deduplication
                val dramas = appendUniqueVideos(cleanDoubanDramas, cleanTmdbDramas, 24)
                val doubanMovies =
                    filterRecentVideos(
                        interleaveVideoLists(
                            listOf(
                                parseCollectionVideos(bodies[5], TAG_MOVIE),
                                parseCollectionVideos(bodies[6], TAG_MOVIE),
                                parseCollectionVideos(bodies[7], TAG_MOVIE)
                            ),
                            24
                        ),
                        minRecentYear
                    )
                val imdbParsed = parseImdbChartHtml(bodies[imdbMoviesIdx])
                val tmdbMoviesParsed =
                    filterRecentVideos(
                        parseTmdbListJson(bodies[tmdbMoviesIdx], tmdbImgBase, TAG_MOVIE),
                        minRecentYear
                    )
                val intlMoviesSource: String
                val intlMovies: List<Cms.Video> = when {
                    tmdbMoviesParsed.isNotEmpty() -> {
                        intlMoviesSource = "TMDB"
                        tmdbMoviesParsed
                    }
                    imdbParsed.isNotEmpty() -> {
                        intlMoviesSource = "IMDb"
                        imdbParsed
                    }
                    else -> {
                        intlMoviesSource = "TMDB"
                        seedMovies()
                    }
                }
                val movies =
                    interleaveVideoLists(
                        listOf(doubanMovies, tmdbMoviesParsed.ifEmpty { intlMovies }),
                        24
                    )

                val doubanAnime =
                    filterRecentVideos(parseCollectionVideos(bodies[8], TAG_ANIME), minRecentYear)
                val tmdbAnimeParsed =
                    filterRecentVideos(
                        parseTmdbListJson(bodies[tmdbAnimeIdx], tmdbImgBase, TAG_ANIME),
                        minRecentYear
                    )
                val biliAnimeParsed =
                    interleaveVideoLists(
                        listOf(
                            parseBilibiliPgcRankJson(bodies[biliBangumiIdx]),
                            parseBilibiliPgcRankJson(bodies[biliGuochuangIdx])
                        ),
                        16
                    )
                val animeIntlSource: String
                val bangumiAnime: List<Cms.Video> = when {
                    tmdbAnimeParsed.isNotEmpty() -> {
                        animeIntlSource = "TMDB"
                        tmdbAnimeParsed
                    }
                    biliAnimeParsed.isNotEmpty() -> {
                        animeIntlSource = "B站"
                        biliAnimeParsed
                    }
                    else -> {
                        animeIntlSource = "豆瓣"
                        doubanAnime
                    }
                }
                // Recent hot anime: interleave Douban recent + TMDB recent + Bilibili 3-day rank
                val anime =
                    interleaveVideoLists(
                        listOf(doubanAnime, tmdbAnimeParsed, biliAnimeParsed),
                        24
                    )

                val doubanVariety =
                    filterRecentVideos(parseCollectionVideos(bodies[9], TAG_VARIETY), minRecentYear)
                val doubanForeignVariety =
                    filterRecentVideos(parseCollectionVideos(bodies[10], TAG_VARIETY), minRecentYear)
                val tmdbVarietyParsed =
                    filterRecentVideos(
                        parseTmdbListJson(bodies[tmdbVarietyIdx], tmdbImgBase, TAG_VARIETY),
                        minRecentYear
                    )
                val tmdbVariety =
                    when {
                        tmdbVarietyParsed.isNotEmpty() -> tmdbVarietyParsed
                        doubanForeignVariety.isNotEmpty() -> doubanForeignVariety
                        else -> seedVariety()
                    }
                val variety =
                    interleaveVideoLists(
                        listOf(doubanVariety, tmdbVarietyParsed, doubanForeignVariety),
                        24
                    )
                val tmdbHeroPool =
                    interleaveVideoLists(
                        listOf(tmdbMoviesParsed, tmdbDramasParsed),
                        12
                    )

                if (dramas.isNotEmpty() ||
                    movies.isNotEmpty() ||
                    anime.isNotEmpty() ||
                    variety.isNotEmpty()
                ) {
                    val finalDramas = if (dramas.isEmpty()) seedDramas() else dramas
                    val finalMovies = if (movies.isEmpty()) seedMovies() else movies
                    val finalAnime = if (anime.isEmpty()) seedAnime() else anime
                    val finalVariety = if (variety.isEmpty()) seedVariety() else variety
                    val finalDoubanMovies = if (doubanMovies.isEmpty()) finalMovies else doubanMovies
                    val finalDoubanAnime = if (doubanAnime.isEmpty()) finalAnime else doubanAnime
                    val finalBangumiAnime = if (bangumiAnime.isEmpty()) finalAnime else bangumiAnime
                    val finalDoubanVariety = if (doubanVariety.isEmpty()) finalVariety else doubanVariety
                    val fresh =
                        buildCatalog(
                            finalDramas,
                            finalMovies,
                            finalAnime,
                            finalVariety,
                            true,
                            false,
                            finalDoubanMovies,
                            intlMovies,
                            intlMoviesSource,
                            finalDoubanAnime,
                            finalBangumiAnime,
                            finalDoubanVariety,
                            tmdbVariety,
                            animeIntlSource,
                            tmdbHeroPool
                        )
                    memoryCatalog = fresh
                    memoryLoadedAtMs = System.currentTimeMillis()
                    writeDiskCache(
                        cacheFile,
                        finalDramas,
                        finalMovies,
                        finalAnime,
                        finalVariety,
                        memoryLoadedAtMs,
                        finalDoubanMovies,
                        intlMovies,
                        intlMoviesSource,
                        finalDoubanAnime,
                        finalBangumiAnime,
                        finalDoubanVariety,
                        tmdbVariety,
                        animeIntlSource,
                        tmdbHeroPool
                    )
                    learnCuratedTitles(a, finalDramas, finalMovies, finalAnime, finalVariety)
                    if (listener != null && !a.isFinishing && !a.privateMode) {
                        a.ui.post { listener.onReady(fresh) }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                fetchInFlight.set(false)
            }
        }
    }

    /**
     * Keeps strictly recent titles (release year >= [minRecentYear], e.g. currentYear - 1).
     * Items without a year tag (e.g. live 3-day rank entries) are retained after strictly recent
     * items; items one year older are only used to backfill if strictly recent items are scarce.
     */
    @JvmStatic
    internal fun filterRecentVideos(
        source: List<Cms.Video>,
        minRecentYear: Int,
        minKeep: Int = 8
    ): MutableList<Cms.Video> {
        if (source.isEmpty()) return ArrayList()
        val strictRecent = ArrayList<Cms.Video>(source.size)
        val unknownYear = ArrayList<Cms.Video>()
        val nearRecent = ArrayList<Cms.Video>()
        for (v in source) {
            val y = extractYearInt(v.year)
            when {
                y >= minRecentYear -> strictRecent.add(v)
                y <= 0 -> unknownYear.add(v)
                y == minRecentYear - 1 -> nearRecent.add(v)
            }
        }
        val out = ArrayList<Cms.Video>(source.size)
        out.addAll(strictRecent)
        out.addAll(unknownYear)
        if (out.size < minKeep) {
            for (v in nearRecent) {
                out.add(v)
                if (out.size >= minKeep) break
            }
        }
        return if (out.isNotEmpty()) out else ArrayList(source)
    }

    @JvmStatic
    private fun appendUniqueVideos(
        primary: List<Cms.Video>,
        supplement: List<Cms.Video>,
        limit: Int
    ): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>(limit)
        val seen = HashSet<String>()
        for (list in listOf(primary, supplement)) {
            for (v in list) {
                if (out.size >= limit) return out
                val key = TvTitleNormalizer.normalizeTitleForBackdrop(v.title)
                    .ifBlank { (v.title ?: "").trim().lowercase() }
                if (key.isEmpty() || !seen.add(key)) continue
                out.add(v)
            }
        }
        return out
    }

    fun interleaveVideoLists(
        sources: List<List<Cms.Video>?>?,
        limit: Int
    ): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (sources == null || sources.isEmpty() || limit <= 0) return out
        val seen = LinkedHashSet<String>()
        var maxLen = 0
        for (list in sources) {
            if (list != null && list.size > maxLen) maxLen = list.size
        }
        var idx = 0
        while (idx < maxLen && out.size < limit) {
            for (list in sources) {
                if (list == null || idx >= list.size) continue
                val v = list[idx]
                if (v.title == null) continue
                val key = normalizeTitleForMatch(v.title)
                if (key.isNotEmpty() && seen.add(key)) {
                    out.add(v)
                    if (out.size >= limit) return out
                }
            }
            idx++
        }
        return out
    }

    @JvmStatic
    fun parseBilibiliPgcRankJson(json: String?): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (json == null || !json.trim().startsWith("{")) return out
        try {
            val root = JSONObject(json)
            if (root.optInt("code", -1) != 0) return out
            val res = root.optJSONObject("result") ?: root.optJSONObject("data")
            val list = res?.optJSONArray("list") ?: return out
            val seen = LinkedHashSet<String>()
            var i = 0
            while (i < list.length() && out.size < 18) {
                val item = list.optJSONObject(i)
                if (item != null) {
                    val title = HotTitleCatalog.cleanHotTitle(item.optString("title", ""))
                    if (title.isNotEmpty() && seen.add(title)) {
                        val v = Cms.Video()
                        val sid = item.optString("season_id", "").trim()
                        v.id = if (sid.isEmpty()) "curated:bili:$i" else "curated:bili:$sid"
                        v.title = title
                        var cover = item.optString("cover", "").trim()
                        if (cover.startsWith("http://")) cover = "https://${cover.substring(7)}"
                        v.poster = cover
                        val newEp = item.optJSONObject("new_ep")
                        val indexShow = newEp?.optString("index_show", "")?.trim() ?: ""
                        // Exclude multi-decade legacy franchises (e.g. 1284话 Conan / 1100话 One Piece) from recent-hot anime
                        val epNumMatch = java.util.regex.Pattern.compile("(\\d{2,5})\\s*[话集]").matcher(indexShow)
                        if (epNumMatch.find()) {
                            val epCnt = epNumMatch.group(1)?.toIntOrNull() ?: 0
                            if (epCnt > 60) {
                                i++
                                continue
                            }
                        }
                        v.remarks = if (indexShow.isNotEmpty()) indexShow else ""
                        v.genre = "动画"
                        v.tag = TAG_ANIME
                        out.add(v)
                    }
                }
                i++
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun mergeCollectionBodies(
        bodies: Array<String?>?,
        isMovie: Boolean,
        limit: Int
    ): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (bodies == null || limit <= 0) return out
        val seen = LinkedHashSet<String>()
        for (body in bodies) {
            if (body.isNullOrEmpty()) continue
            for (v in parseCollectionVideos(body, isMovie)) {
                val key = normalizeTitleForMatch(v.title)
                if (key.isNotEmpty() && seen.add(key)) {
                    out.add(v)
                    if (out.size >= limit) return out
                }
            }
        }
        return out
    }

    private fun learnCuratedTitles(
        a: MainActivity?,
        dramas: List<Cms.Video>?,
        movies: List<Cms.Video>?,
        anime: List<Cms.Video>?,
        variety: List<Cms.Video>?
    ) {
        if (a == null || a.privateMode) return
        val titles = ArrayList<String>()
        dramas?.forEach { if (it.title != null) titles.add(it.title) }
        movies?.forEach { if (it.title != null) titles.add(it.title) }
        anime?.forEach { if (it.title != null) titles.add(it.title) }
        variety?.forEach { if (it.title != null) titles.add(it.title) }
        if (titles.isEmpty()) return
        a.phoneticWork.execute {
            try {
                val idx = a.phonetic
                if (idx != null && !a.privateMode) idx.learnHotTitles(titles)
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun parseCollectionVideos(json: String?, isMovie: Boolean): MutableList<Cms.Video> =
        parseCollectionVideos(json, if (isMovie) TAG_MOVIE else TAG_DRAMA)

    @JvmStatic
    fun parseCollectionVideos(json: String?, categoryTag: String?): MutableList<Cms.Video> {
        val safeTag = if (categoryTag.isNullOrBlank()) TAG_DRAMA else categoryTag.trim()
        val isMovie = TAG_MOVIE == safeTag
        val idPrefix =
            when (safeTag) {
                TAG_MOVIE -> "m:"
                TAG_ANIME -> "a:"
                TAG_VARIETY -> "v:"
                else -> "t:"
            }
        val defaultRemark =
            when (safeTag) {
                TAG_MOVIE -> "热门电影"
                TAG_ANIME -> "热门动漫"
                TAG_VARIETY -> "热门综艺"
                else -> "近期热剧"
            }
        val out = ArrayList<Cms.Video>()
        if (json == null || !json.trim().startsWith("{")) return out
        try {
            val root = JSONObject(json)
            val items =
                root.optJSONArray("subject_collection_items")
                    ?: root.optJSONArray("items")
                    ?: return out
            val seen = LinkedHashSet<String>()
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val title = HotTitleCatalog.cleanHotTitle(item.optString("title", ""))
                if (title.isEmpty() || !seen.add(title)) continue

                val v = Cms.Video()
                val id = item.optString("id", "").trim()
                v.id = if (id.isEmpty()) "curated:$idPrefix$i" else "curated:$id"
                v.doubanId = if (RX_DOUBAN_ID.matcher(id).matches()) id else ""
                v.title = title

                val pic = item.optJSONObject("pic")
                if (pic != null) {
                    val large = pic.optString("large", "").trim()
                    val normal = pic.optString("normal", "").trim()
                    v.poster = if (large.isNotEmpty()) large else normal
                }
                if (v.poster.isNullOrEmpty()) {
                    when (val coverObj = item.opt("cover")) {
                        is JSONObject -> v.poster = coverObj.optString("url", "").trim()
                        is String -> v.poster = coverObj.trim()
                    }
                }
                v.poster = normalizeDoubanImageUrl(v.poster, false)

                val photos = item.optJSONArray("photos")
                if (photos != null) {
                    for (pIdx in 0 until photos.length()) {
                        val entry = photos.opt(pIdx)
                        var rawPhoto = ""
                        if (entry is String) {
                            rawPhoto = entry.trim()
                        } else if (entry is JSONObject) {
                            rawPhoto = entry.optString("url", "").trim()
                            if (rawPhoto.isEmpty()) {
                                val pImg = entry.optJSONObject("image")
                                val pLarge =
                                    pImg?.optJSONObject("large") ?: pImg?.optJSONObject("normal")
                                if (pLarge != null) {
                                    rawPhoto = pLarge.optString("url", "").trim()
                                }
                            }
                        }
                        if (rawPhoto.isNotEmpty()) {
                            v.backdrop = normalizeDoubanImageUrl(rawPhoto, true)
                            break
                        }
                    }
                }

                val rating = item.optJSONObject("rating")
                if (rating != null) {
                    val value = rating.optDouble("value", 0.0)
                    if (value > 0.5 && value < 9.95) {
                        v.doubanScore = String.format(Locale.US, "%.1f", value)
                    }
                }

                val cardSub = item.optString("card_subtitle", "").trim()
                var year = item.optString("year", "").trim()
                if (year.isEmpty() && cardSub.isNotEmpty()) {
                    val ym = YEAR_PATTERN.matcher(cardSub)
                    if (ym.find()) year = ym.group(1) ?: ""
                }
                v.year = year

                if (cardSub.isNotEmpty()) {
                    val parts = SLASH_SEP_PAT.split(cardSub)
                    val offset =
                        if (parts.isNotEmpty() && YEAR_PATTERN.matcher(parts[0].trim()).matches()) {
                            1
                        } else {
                            0
                        }
                    if (parts.size > offset) {
                        v.area = deduplicateMetadataSegment(parts[offset], " / ", 2)
                    }
                    if (parts.size > offset + 1) {
                        v.genre = deduplicateMetadataSegment(parts[offset + 1], " ", 3)
                    }
                    if (parts.size > offset + 2) {
                        v.actor = parts[offset + 2].trim()
                    }
                }
                var desc = item.optString("description", "").trim()
                if (desc.isEmpty()) {
                    val info = item.optString("info", "").trim()
                    if (info.isNotEmpty() && !looksLikeMetadataSubtitle(info)) {
                        desc = info
                    }
                }
                if (looksLikeMetadataSubtitle(desc)) {
                    desc = ""
                }
                v.description = desc

                val episodesInfo = item.optString("episodes_info", "").trim()
                v.remarks =
                    if (episodesInfo.isNotEmpty()) {
                        episodesInfo
                    } else if (!v.doubanScore.isNullOrEmpty()) {
                        "豆瓣 ${v.doubanScore}"
                    } else {
                        defaultRemark
                    }
                v.tag = if (isMovie) TAG_MOVIE else safeTag
                out.add(v)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun deduplicateMetadataSegment(raw: String?, sep: String, maxItems: Int): String =
        KinoCuratedHomeMatchAndUrlSupport.deduplicateMetadataSegment(raw, sep, maxItems)

    /**
     * Detects Douban's `card_subtitle` metadata strings (e.g. "2025 / 中国大陆 / 古装 权谋 / 演员")
     * so they are never shown a second time as synopsis below the metadata badges.
     */
    @JvmStatic
    fun looksLikeMetadataSubtitle(text: String?): Boolean =
        KinoCuratedHomeMatchAndUrlSupport.looksLikeMetadataSubtitle(text)

    @JvmStatic
    fun buildCatalog(
        dramas: List<Cms.Video>?,
        movies: List<Cms.Video>?,
        live: Boolean
    ): Catalog = buildCatalog(dramas, movies, emptyList(), emptyList(), live, false)

    @JvmStatic
    fun buildCatalog(
        dramas: List<Cms.Video>?,
        movies: List<Cms.Video>?,
        live: Boolean,
        stale: Boolean
    ): Catalog = buildCatalog(dramas, movies, emptyList(), emptyList(), live, stale)

    @JvmStatic
    @JvmOverloads
    fun buildCatalog(
        dramas: List<Cms.Video>?,
        movies: List<Cms.Video>?,
        anime: List<Cms.Video>?,
        variety: List<Cms.Video>?,
        live: Boolean,
        stale: Boolean,
        doubanHotMovies: List<Cms.Video>? = null,
        intlHotMovies: List<Cms.Video>? = null,
        intlMoviesSource: String = "IMDb",
        doubanHotAnime: List<Cms.Video>? = null,
        bangumiHotAnime: List<Cms.Video>? = null,
        doubanHotVariety: List<Cms.Video>? = null,
        tmdbHotVariety: List<Cms.Video>? = null,
        animeIntlSource: String = "AniList",
        tmdbHeroItems: List<Cms.Video>? = null
    ): Catalog {
        val safeDramas = dramas ?: emptyList()
        val safeMovies = movies ?: emptyList()
        val safeAnime = anime ?: emptyList()
        val safeVariety = variety ?: emptyList()
        // Hero carousel: exact 50% Douban recent-hot (4) + 50% TMDB recent-hot (4), interleaved 1:1
        val doubanOnlyDramas = safeDramas.filter { !(it.id ?: "").startsWith("curated:tmdb:") }
        val doubanOnlyMovies = (doubanHotMovies ?: safeMovies).filter { !(it.id ?: "").startsWith("curated:tmdb:") }
        val doubanHotPool = interleaveVideoLists(
            listOf(doubanOnlyDramas, doubanOnlyMovies),
            12
        )
        val tmdbDerivedPool =
            if (!tmdbHeroItems.isNullOrEmpty()) {
                tmdbHeroItems
            } else {
                interleaveVideoLists(
                    listOf(
                        (intlHotMovies ?: emptyList()).filter { (it.id ?: "").startsWith("curated:tmdb:") },
                        safeDramas.filter { (it.id ?: "").startsWith("curated:tmdb:") },
                        safeMovies.filter { (it.id ?: "").startsWith("curated:tmdb:") }
                    ),
                    12
                )
            }
        val dList = ArrayList<Cms.Video>(4)
        val tList = ArrayList<Cms.Video>(4)
        val seenHero = LinkedHashSet<String>()
        for (cand in doubanHotPool) {
            if (dList.size >= 4) break
            val key = normalizeTitleForMatch(cand.title)
            if (key.isNotEmpty() && seenHero.add(key)) {
                dList.add(cand)
            }
        }
        for (cand in tmdbDerivedPool) {
            if (tList.size >= 4) break
            val key = normalizeTitleForMatch(cand.title)
            if (key.isNotEmpty() && seenHero.add(key)) {
                tList.add(cand)
            }
        }
        // Backfill from Douban only if TMDB key is absent/unreachable so Hero stays full
        val hero = ArrayList<Cms.Video>(8)
        val maxPair = max(dList.size, tList.size)
        for (idx in 0 until maxPair) {
            if (idx < dList.size) hero.add(dList[idx])
            if (idx < tList.size) hero.add(tList[idx])
        }
        if (hero.size < 8) {
            for (cand in doubanHotPool) {
                if (hero.size >= 8) break
                val key = normalizeTitleForMatch(cand.title)
                if (key.isNotEmpty() && seenHero.add(key)) {
                    hero.add(cand)
                }
            }
        }
        return Catalog(
            hero,
            safeDramas,
            safeMovies,
            safeAnime,
            safeVariety,
            live,
            stale,
            doubanHotMovies ?: safeMovies,
            intlHotMovies ?: safeMovies,
            intlMoviesSource,
            doubanHotAnime ?: safeAnime,
            bangumiHotAnime ?: safeAnime,
            doubanHotVariety ?: safeVariety,
            tmdbHotVariety ?: safeVariety,
            animeIntlSource
        )
    }

    @JvmStatic
    fun sameCatalogVisuals(a: Catalog?, b: Catalog?): Boolean =
        KinoCuratedHomeMatchAndUrlSupport.sameCatalogVisuals(a, b)

    /** Normalized title key for matching curated titles against user-added CMS sources. */
    @JvmStatic
    fun normalizeTitleForMatch(raw: String?): String =
        KinoCuratedHomeMatchAndUrlSupport.normalizeTitleForMatch(raw)

    @JvmStatic
    fun extractSeasonNumber(title: String?): Int =
        KinoCuratedHomeMatchAndUrlSupport.extractSeasonNumber(title)

    @JvmStatic
    fun extractYearInt(raw: String?): Int =
        KinoCuratedHomeMatchAndUrlSupport.extractYearInt(raw)

    /**
     * Scores how well a search result from a user-added source matches a curated title. Returns a
     * score <= 0 if the candidate does not plausibly match.
     */
    @JvmStatic
    fun scoreSourceMatch(target: Cms.Video?, candidate: Cms.Video?): Int =
        KinoCuratedHomeMatchAndUrlSupport.scoreSourceMatch(target, candidate)

    private fun makeSeed(
        id: String,
        title: String,
        year: String,
        area: String,
        genre: String,
        score: String?,
        desc: String,
        tag: String
    ): Cms.Video =
        Cms.Video().apply {
            this.id = id
            this.title = title
            this.year = year
            this.area = area
            this.genre = genre
            this.doubanScore = score ?: ""
            val fallbackRemark =
                when (tag) {
                    TAG_MOVIE -> "热门电影"
                    TAG_ANIME -> "热门动漫"
                    TAG_VARIETY -> "热门综艺"
                    else -> "近期热剧"
                }
            this.remarks = if (!score.isNullOrEmpty()) "豆瓣 $score" else fallbackRemark
            this.description = desc
            this.tag = tag
        }

    private fun makeSeed(
        id: String,
        title: String,
        year: String,
        area: String,
        genre: String,
        score: String?,
        desc: String,
        movie: Boolean
    ): Cms.Video =
        makeSeed(id, title, year, area, genre, score, desc, if (movie) TAG_MOVIE else TAG_DRAMA)

    @JvmStatic
    fun seedDramas(): MutableList<Cms.Video> =
        arrayListOf(
            makeSeed(
                "curated:seed:t1",
                "漫长的季节",
                "2023",
                "中国大陆",
                "剧情 / 悬疑",
                "9.4",
                "小城桦林跨越二十年的命运纠葛，几位老友在秋天重新追寻尘封真相。",
                false
            ),
            makeSeed(
                "curated:seed:t2",
                "山花烂漫时",
                "2024",
                "中国大陆",
                "剧情 / 传记",
                "9.6",
                "根据张桂梅校长真实事迹改编，讲述大山深处创办免费女子高中的动人故事。",
                false
            ),
            makeSeed(
                "curated:seed:t3",
                "我的阿勒泰",
                "2024",
                "中国大陆",
                "剧情 / 治愈",
                "8.9",
                "生长在阿勒泰的汉族少女与牧民少年在辽阔草原间寻找自我与远方。",
                false
            ),
            makeSeed(
                "curated:seed:t4",
                "繁花",
                "2023",
                "中国大陆",
                "剧情 / 爱情",
                "8.7",
                "九十年代初上海黄河路商海沉浮，阿宝在时代浪潮中历经风华与起伏。",
                false
            ),
            makeSeed(
                "curated:seed:t5",
                "唐朝诡事录之西行",
                "2024",
                "中国大陆",
                "古装 / 悬疑",
                "8.6",
                "卢凌风与苏无名一行西行探案，揭开大唐盛世之下层层诡谲迷案。",
                false
            ),
            makeSeed(
                "curated:seed:t6",
                "三体",
                "2023",
                "中国大陆",
                "科幻 / 悬疑",
                "8.7",
                "纳米科学家汪淼与刑警史强联手调查科学界异象，揭开外星文明降临危机。",
                false
            )
        )

    @JvmStatic
    fun seedMovies(): MutableList<Cms.Video> =
        arrayListOf(
            makeSeed(
                "curated:seed:m1",
                "奥本海默",
                "2023",
                "美国",
                "剧情 / 传记 / 历史",
                "8.8",
                "克里斯托弗·诺兰执导，聚焦理论物理学家奥本海默主导曼哈顿计划的人生抉择。",
                true
            ),
            makeSeed(
                "curated:seed:m2",
                "沙丘2",
                "2024",
                "美国",
                "科幻 / 冒险 / 动作",
                "8.2",
                "保罗·厄崔迪与弗雷曼人联手反击哈克南家族，在命运与复仇之间做出抉择。",
                true
            ),
            makeSeed(
                "curated:seed:m3",
                "星际穿越",
                "2014",
                "美国",
                "科幻 / 冒险 / 剧情",
                "9.4",
                "穿越虫洞的深空远征，父爱与时间相对论交织的太空史诗。",
                true
            ),
            makeSeed(
                "curated:seed:m4",
                "周处除三害",
                "2023",
                "中国台湾",
                "动作 / 犯罪",
                "8.1",
                "通缉犯陈桂林决心在生命最后阶段清除榜上头号与二号恶徒。",
                true
            ),
            makeSeed(
                "curated:seed:m5",
                "流浪地球2",
                "2023",
                "中国大陆",
                "科幻 / 冒险 / 灾难",
                "8.3",
                "太阳危机初现，人类启动移山计划与数字生命之争的前传史诗。",
                true
            ),
            makeSeed(
                "curated:seed:m6",
                "荒野机器人",
                "2024",
                "美国",
                "动画 / 科幻 / 冒险",
                "8.0",
                "流落荒岛的机器人萝斯学会适应自然并抚养一只孤儿雏雁。",
                true
            )
        )

    @JvmStatic
    fun seedAnime(): MutableList<Cms.Video> =
        arrayListOf(
            makeSeed(
                "curated:seed:a1",
                "葬送的芙莉莲",
                "2023",
                "日本",
                "动画 / 奇幻 / 冒险",
                "9.5",
                "勇者小队击败魔王之后，长生的精灵魔法使踏上重新理解时间与离别的旅程。",
                TAG_ANIME
            ),
            makeSeed(
                "curated:seed:a2",
                "凡人修仙传",
                "2020",
                "中国大陆",
                "动画 / 奇幻 / 武侠",
                "9.3",
                "资质平庸的少年韩立步入修仙世界，凭谨慎与机智在险恶江湖步步成长。",
                TAG_ANIME
            ),
            makeSeed(
                "curated:seed:a3",
                "赛博朋克：边缘行者",
                "2022",
                "日本 / 美国",
                "动画 / 科幻 / 动作",
                "9.0",
                "夜之城底层少年大卫在义体改造与黑帮暗潮中拼命燃烧自己的赛博传奇。",
                TAG_ANIME
            ),
            makeSeed(
                "curated:seed:a4",
                "双城之战",
                "2021",
                "美国 / 法国",
                "动画 / 动作 / 奇幻",
                "9.0",
                "皮尔特沃夫与祖安双城裂痕加深，蔚与金克丝在宿命风暴中走向对立。",
                TAG_ANIME
            )
        )

    @JvmStatic
    fun seedVariety(): MutableList<Cms.Video> =
        arrayListOf(
            makeSeed(
                "curated:seed:v1",
                "现在就出发",
                "2024",
                "中国大陆",
                "真人秀 / 喜剧",
                "8.2",
                "老友集结出发自然秘境，在轻松搞笑的互动与游戏挑战中享受治愈旅途。",
                TAG_VARIETY
            ),
            makeSeed(
                "curated:seed:v2",
                "大侦探",
                "2024",
                "中国大陆",
                "悬疑 / 真人秀",
                "8.6",
                "高能实景搜证与烧脑剧本推理，众玩家在反转迷案中抽丝剥茧寻找真相。",
                TAG_VARIETY
            ),
            makeSeed(
                "curated:seed:v3",
                "魔鬼的计谋",
                "2023",
                "韩国",
                "真人秀 / 益智",
                "8.7",
                "十二位高智商参赛者同场博弈七日，在策略联盟与心理战中角逐终极胜者。",
                TAG_VARIETY
            ),
            makeSeed(
                "curated:seed:v4",
                "地球娱乐室",
                "2023",
                "韩国",
                "真人秀 / 喜剧",
                "9.3",
                "四位活力成员奔赴异国追捕月球玉兔，全员爆笑整活停不下来。",
                TAG_VARIETY
            )
        )

    @JvmStatic
    fun readDiskCache(file: File?, now: Long, allowStale: Boolean): Catalog? {
        if (file == null || !file.isFile || file.length() > 2 * 1024 * 1024) return null
        return try {
            val bytes =
                FileInputStream(file).use { input ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        bos.write(buf, 0, n)
                    }
                    bos.toByteArray()
                }
            val obj = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val savedAt = obj.optLong("savedAt", 0L)
            val age = if (savedAt > 0L) now - savedAt else Long.MAX_VALUE
            val expired = savedAt <= 0L || age >= CACHE_TTL_MS
            if (expired && (!allowStale || age < 0L || age >= STALE_CACHE_MAX_AGE_MS)) {
                return null
            }
            val dramas = readVideosArray(obj.optJSONArray("dramas"))
            val movies = readVideosArray(obj.optJSONArray("movies"))
            val anime = readVideosArray(obj.optJSONArray("anime"))
            val variety = readVideosArray(obj.optJSONArray("variety"))
            if (dramas.isEmpty() && movies.isEmpty() && anime.isEmpty() && variety.isEmpty()) {
                return null
            }
            val doubanMovies = readVideosArray(obj.optJSONArray("doubanMovies"))
            val intlMovies = readVideosArray(obj.optJSONArray("intlMovies"))
            val intlMoviesSource = obj.optString("intlMoviesSource", "IMDb").ifBlank { "IMDb" }
            val doubanAnime = readVideosArray(obj.optJSONArray("doubanAnime"))
            val bangumiAnime = readVideosArray(obj.optJSONArray("bangumiAnime"))
            val doubanVariety = readVideosArray(obj.optJSONArray("doubanVariety"))
            val tmdbVariety = readVideosArray(obj.optJSONArray("tmdbVariety"))
            val tmdbHeroItems = readVideosArray(obj.optJSONArray("tmdbHeroItems"))
            val animeIntlSource = obj.optString("animeIntlSource", "AniList").ifBlank { "AniList" }
            val missingNewCategories = anime.isEmpty() || variety.isEmpty() || intlMovies.isEmpty() || bangumiAnime.isEmpty()
            buildCatalog(
                if (dramas.isEmpty()) seedDramas() else dramas,
                if (movies.isEmpty()) seedMovies() else movies,
                if (anime.isEmpty()) seedAnime() else anime,
                if (variety.isEmpty()) seedVariety() else variety,
                true,
                expired || missingNewCategories,
                doubanMovies.ifEmpty { null },
                intlMovies.ifEmpty { null },
                intlMoviesSource,
                doubanAnime.ifEmpty { null },
                bangumiAnime.ifEmpty { null },
                doubanVariety.ifEmpty { null },
                tmdbVariety.ifEmpty { null },
                animeIntlSource,
                tmdbHeroItems.ifEmpty { null }
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun readVideosArray(arr: JSONArray?): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val v = Cms.Video()
            v.id = o.optString("id", "")
            v.doubanId = o.optString("doubanId", "")
            v.title = o.optString("title", "")
            v.poster = normalizeDoubanImageUrl(o.optString("poster", ""), false)
            v.backdrop = normalizeDoubanImageUrl(o.optString("backdrop", ""), true)
            v.year = o.optString("year", "")
            v.area = o.optString("area", "")
            v.genre = o.optString("genre", "")
            v.actor = o.optString("actor", "")
            v.doubanScore = o.optString("doubanScore", "")
            v.remarks = o.optString("remarks", "")
            v.description = o.optString("description", "")
            v.tag = o.optString("tag", "")
            if (v.title.isNotEmpty()) out.add(v)
        }
        return out
    }

    private fun writeDiskCache(
        file: File?,
        dramas: List<Cms.Video>?,
        movies: List<Cms.Video>?,
        anime: List<Cms.Video>?,
        variety: List<Cms.Video>?,
        savedAt: Long,
        doubanMovies: List<Cms.Video>? = null,
        intlMovies: List<Cms.Video>? = null,
        intlMoviesSource: String = "IMDb",
        doubanAnime: List<Cms.Video>? = null,
        bangumiAnime: List<Cms.Video>? = null,
        doubanVariety: List<Cms.Video>? = null,
        tmdbVariety: List<Cms.Video>? = null,
        animeIntlSource: String = "AniList",
        tmdbHeroItems: List<Cms.Video>? = null
    ) {
        if (file == null) return
        try {
            val payload =
                JSONObject()
                    .put("savedAt", savedAt)
                    .put("dramas", toJsonArray(dramas))
                    .put("movies", toJsonArray(movies))
                    .put("anime", toJsonArray(anime))
                    .put("variety", toJsonArray(variety))
                    .put("doubanMovies", toJsonArray(doubanMovies))
                    .put("intlMovies", toJsonArray(intlMovies))
                    .put("intlMoviesSource", intlMoviesSource)
                    .put("doubanAnime", toJsonArray(doubanAnime))
                    .put("bangumiAnime", toJsonArray(bangumiAnime))
                    .put("animeIntlSource", animeIntlSource)
                    .put("doubanVariety", toJsonArray(doubanVariety))
                    .put("tmdbVariety", toJsonArray(tmdbVariety))
                    .put("tmdbHeroItems", toJsonArray(tmdbHeroItems))
                    .toString()
                    .toByteArray(StandardCharsets.UTF_8)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            FileOutputStream(tmp).use { fos -> fos.write(payload) }
            if (!tmp.renameTo(file)) {
                FileOutputStream(file).use { fos -> fos.write(payload) }
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun toJsonArray(list: List<Cms.Video>?): JSONArray {
        val arr = JSONArray()
        if (list == null) return arr
        for (v in list) {
            try {
                arr.put(
                    JSONObject()
                        .put("id", v.id ?: "")
                        .put("doubanId", v.doubanId ?: "")
                        .put("title", v.title ?: "")
                        .put("poster", v.poster ?: "")
                        .put("backdrop", v.backdrop ?: "")
                        .put("year", v.year ?: "")
                        .put("area", v.area ?: "")
                        .put("genre", v.genre ?: "")
                        .put("actor", v.actor ?: "")
                        .put("doubanScore", v.doubanScore ?: "")
                        .put("remarks", v.remarks ?: "")
                        .put("description", v.description ?: "")
                        .put("tag", v.tag ?: "")
                )
            } catch (_: Throwable) {
            }
        }
        return arr
    }

    @JvmStatic
    fun parseBangumiAnimeJson(json: String?): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (json.isNullOrBlank()) return out
        val trimmed = json.trim()
        try {
            val seen = LinkedHashSet<String>()
            if (trimmed.startsWith("{")) {
                val root = JSONObject(trimmed)
                val data = root.optJSONArray("data") ?: return out
                for (i in 0 until data.length()) {
                    if (out.size >= 18) break
                    val item = data.optJSONObject(i) ?: continue
                    val rawTitle = item.optString("name_cn", "").trim().ifEmpty { item.optString("name", "").trim() }
                    val title = HotTitleCatalog.cleanHotTitle(rawTitle)
                    if (title.isEmpty() || !seen.add(normalizeTitleForMatch(title))) continue
                    val v = Cms.Video()
                    val sid = item.optLong("id", 0L)
                    v.id = if (sid > 0L) "curated:bgm:$sid" else "curated:bgm:$i"
                    v.title = title
                    val imgs = item.optJSONObject("images")
                    var cover = imgs?.optString("large", "").orEmpty().ifEmpty {
                        imgs?.optString("common", "").orEmpty()
                    }
                    if (cover.startsWith("http://")) cover = "https://${cover.substring(7)}"
                    v.poster = cover
                    val score = item.optJSONObject("rating")?.optDouble("score", 0.0) ?: 0.0
                    if (score in 1.0..10.0) {
                        v.doubanScore = String.format(Locale.US, "%.1f", score)
                        v.remarks = "BGM ${v.doubanScore}"
                    } else {
                        v.remarks = "Bangumi 热门"
                    }
                    val date = item.optString("date", "")
                    val m = YEAR_PATTERN.matcher(date)
                    if (m.find()) v.year = m.group(1) ?: ""
                    v.genre = "动画"
                    v.tag = TAG_ANIME
                    out.add(v)
                }
            } else if (trimmed.startsWith("[")) {
                val days = JSONArray(trimmed)
                val scored = ArrayList<Pair<Double, Cms.Video>>()
                for (d in 0 until days.length()) {
                    val items = days.optJSONObject(d)?.optJSONArray("items") ?: continue
                    for (i in 0 until items.length()) {
                        val item = items.optJSONObject(i) ?: continue
                        val rawTitle = item.optString("name_cn", "").trim().ifEmpty { item.optString("name", "").trim() }
                        val title = HotTitleCatalog.cleanHotTitle(rawTitle)
                        if (title.isEmpty() || !seen.add(normalizeTitleForMatch(title))) continue
                        val v = Cms.Video()
                        val sid = item.optLong("id", 0L)
                        v.id = if (sid > 0L) "curated:bgm:$sid" else "curated:bgm:$d:$i"
                        v.title = title
                        val imgs = item.optJSONObject("images")
                        var cover = imgs?.optString("large", "").orEmpty().ifEmpty {
                            imgs?.optString("common", "").orEmpty()
                        }
                        if (cover.startsWith("http://")) cover = "https://${cover.substring(7)}"
                        v.poster = cover
                        val ratingObj = item.optJSONObject("rating")
                        val score = ratingObj?.optDouble("score", 0.0) ?: 0.0
                        val totalVotes = ratingObj?.optInt("total", 0) ?: 0
                        val doing = item.optJSONObject("collection")?.optInt("doing", 0) ?: 0
                        if (score in 1.0..10.0) {
                            v.doubanScore = String.format(Locale.US, "%.1f", score)
                            v.remarks = "BGM ${v.doubanScore}"
                        } else {
                            v.remarks = "Bangumi 新番"
                        }
                        v.genre = "动画"
                        v.tag = TAG_ANIME
                        val heat = (doing * 2.0) + totalVotes + (score * 20.0)
                        scored.add(heat to v)
                    }
                }
                scored.sortByDescending { it.first }
                for (pair in scored) {
                    if (out.size >= 18) break
                    out.add(pair.second)
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun parseImdbChartHtml(html: String?): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (html.isNullOrBlank()) return out
        try {
            val marker = "<script type=\"application/ld+json\">"
            val start = html.indexOf(marker)
            if (start < 0) return out
            val jsonStart = start + marker.length
            val end = html.indexOf("</script>", jsonStart)
            if (end <= jsonStart) return out
            val root = JSONObject(html.substring(jsonStart, end).trim())
            val elements = root.optJSONArray("itemListElement") ?: return out
            val seen = LinkedHashSet<String>()
            for (i in 0 until elements.length()) {
                if (out.size >= 18) break
                val item = elements.optJSONObject(i)?.optJSONObject("item") ?: continue
                val title = HotTitleCatalog.cleanHotTitle(
                    item.optString("alternateName", "").ifBlank { item.optString("name", "") }
                )
                if (title.isEmpty() || !seen.add(normalizeTitleForMatch(title))) continue
                val v = Cms.Video()
                v.id = "curated:imdb:$i"
                v.title = title
                v.poster = item.optString("image", "").trim()
                val ratingVal = item.optJSONObject("aggregateRating")?.optDouble("ratingValue", 0.0) ?: 0.0
                if (ratingVal in 1.0..10.0) {
                    v.doubanScore = String.format(Locale.US, "%.1f", ratingVal)
                    v.remarks = "IMDb ${v.doubanScore}"
                } else {
                    v.remarks = "IMDb 热门"
                }
                v.genre = item.optString("genre", "电影")
                v.tag = TAG_MOVIE
                out.add(v)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun parseTmdbListJson(json: String?, imgBase: String, categoryTag: String): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (json.isNullOrBlank() || !json.trim().startsWith("{")) return out
        try {
            val root = JSONObject(json)
            val results = root.optJSONArray("results") ?: return out
            val base = imgBase.ifBlank { TvTmdbArtworkClient.DEFAULT_IMAGE_BASE }.trimEnd('/')
            val seen = LinkedHashSet<String>()
            for (i in 0 until results.length()) {
                if (out.size >= 18) break
                val o = results.optJSONObject(i) ?: continue
                val rawTitle =
                    o.optString("title", "").ifBlank { o.optString("name", "") }.trim()
                val title = HotTitleCatalog.cleanHotTitle(rawTitle)
                if (title.isEmpty() || !seen.add(normalizeTitleForMatch(title))) continue
                val v = Cms.Video()
                val tid = o.optLong("id", 0L)
                v.id = if (tid > 0L) "curated:tmdb:$tid" else "curated:tmdb:$i"
                v.title = title
                val posterPath = o.optString("poster_path", "").trim()
                if (posterPath.startsWith("/")) {
                    v.poster = "$base/t/p/w342$posterPath"
                }
                val backdropPath = o.optString("backdrop_path", "").trim()
                if (backdropPath.startsWith("/")) {
                    v.backdrop = "$base/t/p/w1280$backdropPath"
                }
                val score = o.optDouble("vote_average", 0.0)
                if (score in 1.0..10.0) {
                    v.doubanScore = String.format(Locale.US, "%.1f", score)
                    v.remarks = "TMDB ${v.doubanScore}"
                } else {
                    v.remarks = "TMDB 热门"
                }
                val date = o.optString("release_date", "").ifBlank { o.optString("first_air_date", "") }
                val m = YEAR_PATTERN.matcher(date)
                if (m.find()) v.year = m.group(1) ?: ""
                v.description = o.optString("overview", "").trim()
                v.tag = categoryTag
                out.add(v)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun parseAniListAnimeJson(json: String?): MutableList<Cms.Video> {
        val out = ArrayList<Cms.Video>()
        if (json.isNullOrBlank() || !json.trim().startsWith("{")) return out
        val cjkPat = Pattern.compile("[\u4e00-\u9fff]")
        val kanaPat = Pattern.compile("[\u3040-\u30ff]")
        try {
            val root = JSONObject(json)
            val mediaArr = root.optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media") ?: return out
            val seen = LinkedHashSet<String>()
            for (i in 0 until mediaArr.length()) {
                if (out.size >= 18) break
                val item = mediaArr.optJSONObject(i) ?: continue
                val titleObj = item.optJSONObject("title")
                var chosenTitle = ""
                val synonyms = item.optJSONArray("synonyms")
                if (synonyms != null) {
                    for (s in 0 until synonyms.length()) {
                        val cand = synonyms.optString(s, "").trim()
                        if (cand.isNotEmpty() && cjkPat.matcher(cand).find() && !kanaPat.matcher(cand).find()) {
                            chosenTitle = cand
                            break
                        }
                    }
                }
                if (chosenTitle.isEmpty()) {
                    chosenTitle = titleObj?.optString("english", "").orEmpty().trim()
                        .ifEmpty { titleObj?.optString("romaji", "").orEmpty().trim() }
                        .ifEmpty { titleObj?.optString("native", "").orEmpty().trim() }
                }
                val title = HotTitleCatalog.cleanHotTitle(chosenTitle)
                if (title.isEmpty() || !seen.add(normalizeTitleForMatch(title))) continue
                val v = Cms.Video()
                val aid = item.optLong("id", 0L)
                v.id = if (aid > 0L) "curated:anilist:$aid" else "curated:anilist:$i"
                v.title = title
                val coverObj = item.optJSONObject("coverImage")
                v.poster = coverObj?.optString("extraLarge", "").orEmpty().trim()
                    .ifEmpty { coverObj?.optString("large", "").orEmpty().trim() }
                v.backdrop = item.optString("bannerImage", "").trim()
                val score100 = item.optInt("averageScore", 0)
                if (score100 in 10..100) {
                    val s10 = score100 / 10.0
                    v.doubanScore = String.format(Locale.US, "%.1f", s10)
                    v.remarks = "AniList ${v.doubanScore}"
                } else {
                    v.remarks = "AniList 热门"
                }
                val yr = item.optInt("seasonYear", 0)
                if (yr in 1960..2035) v.year = yr.toString()
                v.genre = "动画"
                v.tag = TAG_ANIME
                out.add(v)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun httpPostJson(urlStr: String, jsonBody: String): String? {
        var conn: java.net.HttpURLConnection? = null
        return try {
            conn = (java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2200
                readTimeout = 2600
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; KinoTV/1.0)")
            }
            val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode in 200..299) {
                conn.inputStream.use { inp ->
                    val bos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = inp.read(buf)
                        if (n == -1) break
                        bos.write(buf, 0, n)
                    }
                    String(bos.toByteArray(), StandardCharsets.UTF_8)
                }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun httpGet(urlStr: String?, referer: String?): String? {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] =
            if (urlStr != null && urlStr.contains("bgm.tv")) {
                "Poixtig/Kino (https://github.com/Poixtig/Kino)"
            } else {
                "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
            }
        headers["Accept"] = "application/json, */*"
        headers["Accept-Language"] = "zh-CN,zh;q=0.9"
        if (urlStr != null && urlStr.contains("douban.com")) {
            headers["Cookie"] = "bid=$SESSION_BID"
        }
        if (!referer.isNullOrEmpty()) {
            headers["Referer"] = referer
        }
        return TvArtworkHttp.getText(urlStr, headers, 2000, 2600, 1024 * 1024)
    }
}
