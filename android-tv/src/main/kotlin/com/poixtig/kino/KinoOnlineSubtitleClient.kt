// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import com.poixtig.kino.core.KinoHttpClient
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.Pattern
import java.util.zip.ZipInputStream
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-provider streaming online subtitle search, asynchronous IMDb ID resolution,
 * danmaku-as-subtitle filtering, persistent local storage, ZIP extraction, and UTF-8
 * normalization for Kino TV.
 */
object KinoOnlineSubtitleClient {
    private val SUB_SEARCH_POOL: java.util.concurrent.ExecutorService by lazy {
        com.poixtig.kino.core.KinoExecutors.newBoundedPool("kino-sub", 8, 30L)
    }

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val CONNECT_TIMEOUT_MS = 3500
    private const val READ_TIMEOUT_MS = 4500
    private const val STREAM_BUDGET_MS = 7000L
    private const val PROVIDER_COOLDOWN_MS = 120_000L
    private const val MAX_SUBTITLE_BYTES = 12 * 1024 * 1024
    private const val MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES = 24 * 1024 * 1024
    private const val MAX_SAVED_SUB_FILES = 50
    private const val MAX_SUBTITLE_ZIP_ENTRIES = 128

    const val LANG_ALL: String = "all"
    const val LANG_CHS: String = "chs"
    const val LANG_CHT: String = "cht"
    const val LANG_BILINGUAL: String = "bilingual"
    const val LANG_ENG: String = "eng"
    const val LANG_OTHER: String = "other"

    const val PROVIDER_ALL: String = "all"
    const val PROVIDER_XUNLEI: String = "迅雷"
    const val PROVIDER_ZIMUKU: String = "字幕库"
    const val PROVIDER_SUBHD: String = "SubHD"
    const val PROVIDER_A4K: String = "A4k"
    const val PROVIDER_OPENSUB: String = "OpenSub"
    const val PROVIDER_SUBCAT: String = "SubtitleCat"
    const val PROVIDER_YIFY: String = "YIFY"

    const val STATE_SEARCHING: String = "searching"
    const val STATE_DONE: String = "done"
    const val STATE_EMPTY: String = "empty"
    const val STATE_TIMEOUT: String = "timeout"
    const val STATE_SKIPPED: String = "skipped"
    const val STATE_COOLDOWN: String = "cooldown"

    class DanmuSubtitleException(message: String) : IllegalStateException(message)

    data class ProviderProgress(
        val provider: String,
        val state: String,
        val count: Int = 0,
    )

    fun interface StreamListener {
        fun onUpdate(
            results: List<Result>,
            progress: List<ProviderProgress>,
            completed: Boolean,
        )
    }

    private val providerFailStreak = ConcurrentHashMap<String, Int>()
    private val providerCooldownUntilMs = ConcurrentHashMap<String, Long>()

    private val IMDB_ID_PATTERN: Pattern = Pattern.compile("tt\\d{5,12}")
    private val SUBCAT_PAGE_LINK: Pattern =
        Pattern.compile("href=\"(subs/[^\"]+\\.html)\"[^>]*>([^<]+)<", Pattern.CASE_INSENSITIVE)
    private val SUBCAT_SRT_LINK: Pattern =
        Pattern.compile("href=\"(/subs/[^\"]+\\.srt)\"", Pattern.CASE_INSENSITIVE)
    private val YIFY_ROW: Pattern = Pattern.compile(
        "<span class=\"sub-lang\">([^<]+)</span>.*?href=\"(/subtitles/[^\"]+)\"[^>]*>(.*?)</a>",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL
    )
    private val ZIMUKU_DETAIL_LINK: Pattern = Pattern.compile(
        "href=\"(/detail/\\d+\\.html)\"[^>]*(?:title=\"([^\"]+)\")?[^>]*>(.*?)</a>",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL
    )
    private val ZIMUKU_DL_LINK: Pattern = Pattern.compile(
        "href=\"(https?://[^\"]*(?:zimuku|srtku|zmk|dld)[^\"]*|/dld/[^\"]+)\"",
        Pattern.CASE_INSENSITIVE
    )
    private val SUBHD_DETAIL_LINK: Pattern = Pattern.compile(
        "href=\"(/a/[A-Za-z0-9]+)\"[^>]*>(.*?)</a>",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL
    )
    private val SUBHD_DL_LINK: Pattern = Pattern.compile(
        "href=\"(https?://[^\"]+\\.(?:srt|ass|ssa|vtt|zip)[^\"]*|/do\\d*/[^\"]+)\"",
        Pattern.CASE_INSENSITIVE
    )
    private val A4K_DETAIL_LINK: Pattern = Pattern.compile(
        "href=\"(/subtitle/\\d+)\"[^>]*>(.*?)</a>",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL
    )
    private val A4K_DL_LINK: Pattern = Pattern.compile(
        "href=\"(https?://[^\"]+\\.(?:srt|ass|ssa|vtt|zip)[^\"]*|/subtitle/\\d+/download[^\"]*)\"",
        Pattern.CASE_INSENSITIVE
    )
    private val SEASON_EP_SUFFIX: Pattern = Pattern.compile("(?i)\\s+S\\d{1,2}E\\d{1,3}.*$")
    private val HTML_TAG_PATTERN: Pattern = Pattern.compile("<[^>]+>")
    private val WHITESPACE_RUN: Pattern = Pattern.compile("\\s+")

    class ImdbHint(imdbId: String?, enTitle: String?) {
        @JvmField val imdbId: String = imdbId?.trim() ?: ""
        @JvmField val enTitle: String = enTitle?.trim() ?: ""
    }

    class Result(
        title: String?,
        langLabel: String?,
        langBucket: String?,
        format: String?,
        url: String?,
        provider: String?,
        durationMs: Long,
        @JvmField val rankScore: Int
    ) {
        @JvmField val title: String = title?.trim() ?: ""
        @JvmField val langLabel: String = langLabel?.trim() ?: ""
        @JvmField val langBucket: String = langBucket ?: LANG_OTHER
        @JvmField val format: String =
            if (format.isNullOrBlank()) "srt" else format.trim().lowercase(Locale.ROOT)
        @JvmField val url: String = url?.trim() ?: ""
        @JvmField val provider: String = provider?.trim() ?: ""
        @JvmField val durationMs: Long = max(0L, durationMs)

        fun durationMatchBadge(videoDurationMs: Long): String {
            if (videoDurationMs <= 0L || durationMs <= 0L) return ""
            val diffSec = abs(durationMs - videoDurationMs) / 1000L
            if (diffSec <= 15L) return "时长吻合"
            if (diffSec <= 90L) return "时长接近"
            return ""
        }
    }

    private class ExtractedSub(val bytes: ByteArray, val ext: String)

    private fun isProviderInCooldown(provider: String): Boolean {
        val until = providerCooldownUntilMs[provider] ?: return false
        if (System.currentTimeMillis() < until) return true
        providerCooldownUntilMs.remove(provider)
        return false
    }

    private fun recordProviderSuccess(provider: String) {
        providerFailStreak.remove(provider)
        providerCooldownUntilMs.remove(provider)
    }

    private fun recordProviderFailure(provider: String) {
        val fails = (providerFailStreak[provider] ?: 0) + 1
        providerFailStreak[provider] = fails
        if (fails >= 2) {
            providerCooldownUntilMs[provider] = System.currentTimeMillis() + PROVIDER_COOLDOWN_MS
        }
    }

    @JvmStatic
    fun buildQuickQueries(
        rawTitle: String?,
        matchedTitle: String?,
        enTitle: String?,
        season: Int,
        episode: Int
    ): List<String> {
        val set = LinkedHashSet<String>()
        val m = matchedTitle?.trim() ?: ""
        val r = rawTitle?.trim() ?: ""
        val e = enTitle?.trim() ?: ""
        if (m.isNotEmpty()) set.add(m)
        if (r.isNotEmpty() && !r.equals(m, ignoreCase = true)) set.add(r)
        if (e.isNotEmpty() && !e.equals(m, ignoreCase = true) && !e.equals(r, ignoreCase = true)) {
            set.add(e)
        }
        if (season > 0 && episode > 0 && m.isNotEmpty()) {
            set.add(String.format(Locale.US, "%s S%02dE%02d", m, season, episode))
        }
        return ArrayList(set)
    }

    @JvmStatic
    fun resolveImdbHint(query: String?): ImdbHint {
        val q = query?.trim() ?: ""
        if (q.isEmpty()) return ImdbHint("", "")
        try {
            var baseTitle = SEASON_EP_SUFFIX.matcher(q).replaceAll("").trim()
            if (baseTitle.isEmpty()) baseTitle = q
            val api =
                "https://v3.sg.media-imdb.com/suggestion/x/" +
                    URLEncoder.encode(baseTitle, StandardCharsets.UTF_8.name()) +
                    ".json"
            val body = httpGetString(api, 2200, 2500)
            if (body.isEmpty()) return ImdbHint("", "")
            val root = JSONObject(body)
            val d = root.optJSONArray("d")
            if (d == null || d.length() == 0) return ImdbHint("", "")
            for (i in 0 until min(d.length(), 5)) {
                val item = d.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                if (IMDB_ID_PATTERN.matcher(id).matches()) {
                    val enTitle = item.optString("l", "").trim()
                    return ImdbHint(id, enTitle)
                }
            }
        } catch (_: Throwable) {
        }
        return ImdbHint("", "")
    }

    @JvmStatic
    fun search(
        query: String?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long
    ): List<Result> {
        var latest: List<Result> = emptyList()
        searchStreaming(
            query = query,
            imdbId = imdbId,
            season = season,
            episode = episode,
            videoDurationMs = videoDurationMs,
            cancelled = AtomicBoolean(false),
        ) { results, _, _ ->
            latest = results
        }
        return latest
    }

    /**
     * Zero-blocking streaming search: domestic Chinese-title providers launch immediately at t=0ms
     * without waiting for IMDb resolution, while IMDb-dependent / overseas providers run in a
     * parallel async branch. Partial results are emitted to [listener] as each provider finishes.
     */
    @JvmStatic
    fun searchStreaming(
        query: String?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long,
        cancelled: AtomicBoolean,
        listener: StreamListener,
    ) {
        val cleanQuery = query?.trim() ?: ""
        val initialImdb = imdbId?.trim()?.takeIf { IMDB_ID_PATTERN.matcher(it).matches() } ?: ""

        val providerOrder = listOf(
            PROVIDER_XUNLEI,
            PROVIDER_ZIMUKU,
            PROVIDER_SUBHD,
            PROVIDER_A4K,
            PROVIDER_OPENSUB,
            PROVIDER_SUBCAT,
            PROVIDER_YIFY,
        )
        val states = ConcurrentHashMap<String, ProviderProgress>()
        for (p in providerOrder) {
            states[p] = ProviderProgress(p, STATE_SEARCHING, 0)
        }
        val merged = Collections.synchronizedList(ArrayList<Result>())
        val emitLock = Any()

        fun buildSnapshot(): List<Result> {
            val dedup = ArrayList<Result>()
            val seenUrls = HashSet<String>()
            synchronized(merged) {
                for (r in merged) {
                    if (r.url.isEmpty()) continue
                    if (KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(r.title, r.langLabel)) {
                        continue
                    }
                    if (seenUrls.add(r.url)) {
                        dedup.add(r)
                    }
                }
            }
            dedup.sortWith { a, b -> b.rankScore.compareTo(a.rankScore) }
            return if (dedup.size > 100) ArrayList(dedup.subList(0, 100)) else dedup
        }

        fun buildProgress(): List<ProviderProgress> =
            providerOrder.map { states[it] ?: ProviderProgress(it, STATE_EMPTY, 0) }

        fun emit(completed: Boolean) {
            if (cancelled.get()) return
            synchronized(emitLock) {
                if (cancelled.get()) return
                listener.onUpdate(buildSnapshot(), buildProgress(), completed)
            }
        }

        fun finishProvider(provider: String, items: List<Result>?, failed: Boolean) {
            if (cancelled.get()) return
            if (failed) {
                recordProviderFailure(provider)
                states[provider] = ProviderProgress(provider, STATE_TIMEOUT, 0)
            } else {
                recordProviderSuccess(provider)
                val filtered = items.orEmpty().filterNot {
                    KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(it.title, it.langLabel)
                }
                if (filtered.isNotEmpty()) {
                    merged.addAll(filtered)
                    states[provider] = ProviderProgress(provider, STATE_DONE, filtered.size)
                } else {
                    states[provider] = ProviderProgress(provider, STATE_EMPTY, 0)
                }
            }
            emit(completed = false)
        }

        // Emit initial "searching" state immediately so UI renders progress pills at t=0ms.
        emit(completed = false)

        val latch = CountDownLatch(5)
        val futures = Collections.synchronizedList(ArrayList<Future<*>>(8))

        fun submitDomestic(provider: String, block: () -> List<Result>) {
            if (cleanQuery.isEmpty()) {
                states[provider] = ProviderProgress(provider, STATE_SKIPPED, 0)
                latch.countDown()
                return
            }
            if (isProviderInCooldown(provider)) {
                states[provider] = ProviderProgress(provider, STATE_COOLDOWN, 0)
                latch.countDown()
                return
            }
            futures.add(
                SUB_SEARCH_POOL.submit {
                    try {
                        if (cancelled.get()) return@submit
                        val list = block()
                        finishProvider(provider, list, failed = false)
                    } catch (_: Throwable) {
                        finishProvider(provider, null, failed = true)
                    } finally {
                        latch.countDown()
                    }
                }
            )
        }

        // 1-4: Launch all domestic Chinese-title providers at t=0ms (zero IMDb blocking!)
        submitDomestic(PROVIDER_XUNLEI) {
            searchXunlei(cleanQuery, cleanQuery, season, episode, videoDurationMs)
        }
        submitDomestic(PROVIDER_ZIMUKU) {
            searchZimuku(cleanQuery, cleanQuery, season, episode, videoDurationMs)
        }
        submitDomestic(PROVIDER_SUBHD) {
            searchSubhd(cleanQuery, cleanQuery, season, episode, videoDurationMs)
        }
        submitDomestic(PROVIDER_A4K) {
            searchA4k(cleanQuery, cleanQuery, season, episode, videoDurationMs)
        }

        // 5: Async IMDb + overseas branch (never blocks domestic providers!)
        futures.add(
            SUB_SEARCH_POOL.submit {
                try {
                    if (cancelled.get()) return@submit
                    var resolvedImdb = initialImdb
                    var resolvedEnTitle = ""
                    if (resolvedImdb.isEmpty() && cleanQuery.isNotEmpty()) {
                        val hint = resolveImdbHint(cleanQuery)
                        if (hint.imdbId.isNotEmpty()) resolvedImdb = hint.imdbId
                        if (hint.enTitle.isNotEmpty()) resolvedEnTitle = hint.enTitle
                    }
                    if (cancelled.get()) return@submit

                    val subLatch = CountDownLatch(3)

                    // OpenSubtitles V3
                    if (resolvedImdb.isEmpty()) {
                        states[PROVIDER_OPENSUB] = ProviderProgress(PROVIDER_OPENSUB, STATE_SKIPPED, 0)
                        emit(false)
                        subLatch.countDown()
                    } else if (isProviderInCooldown(PROVIDER_OPENSUB)) {
                        states[PROVIDER_OPENSUB] = ProviderProgress(PROVIDER_OPENSUB, STATE_COOLDOWN, 0)
                        emit(false)
                        subLatch.countDown()
                    } else {
                        val imdbForTask = resolvedImdb
                        futures.add(
                            SUB_SEARCH_POOL.submit {
                                try {
                                    if (cancelled.get()) return@submit
                                    val list = searchOpenSubV3(imdbForTask, cleanQuery, season, episode, videoDurationMs)
                                    finishProvider(PROVIDER_OPENSUB, list, failed = false)
                                } catch (_: Throwable) {
                                    finishProvider(PROVIDER_OPENSUB, null, failed = true)
                                } finally {
                                    subLatch.countDown()
                                }
                            }
                        )
                    }

                    // SubtitleCat
                    val scQuery = resolvedEnTitle.ifEmpty { cleanQuery }
                    if (scQuery.isEmpty()) {
                        states[PROVIDER_SUBCAT] = ProviderProgress(PROVIDER_SUBCAT, STATE_SKIPPED, 0)
                        emit(false)
                        subLatch.countDown()
                    } else if (isProviderInCooldown(PROVIDER_SUBCAT)) {
                        states[PROVIDER_SUBCAT] = ProviderProgress(PROVIDER_SUBCAT, STATE_COOLDOWN, 0)
                        emit(false)
                        subLatch.countDown()
                    } else {
                        futures.add(
                            SUB_SEARCH_POOL.submit {
                                try {
                                    if (cancelled.get()) return@submit
                                    val list = searchSubtitleCat(scQuery, cleanQuery, season, episode, videoDurationMs)
                                    finishProvider(PROVIDER_SUBCAT, list, failed = false)
                                } catch (_: Throwable) {
                                    finishProvider(PROVIDER_SUBCAT, null, failed = true)
                                } finally {
                                    subLatch.countDown()
                                }
                            }
                        )
                    }

                    // YIFY (movie-only)
                    if (resolvedImdb.isEmpty() || season > 0 || episode > 0) {
                        states[PROVIDER_YIFY] = ProviderProgress(PROVIDER_YIFY, STATE_SKIPPED, 0)
                        emit(false)
                        subLatch.countDown()
                    } else if (isProviderInCooldown(PROVIDER_YIFY)) {
                        states[PROVIDER_YIFY] = ProviderProgress(PROVIDER_YIFY, STATE_COOLDOWN, 0)
                        emit(false)
                        subLatch.countDown()
                    } else {
                        val imdbForTask = resolvedImdb
                        futures.add(
                            SUB_SEARCH_POOL.submit {
                                try {
                                    if (cancelled.get()) return@submit
                                    val list = searchYify(imdbForTask, cleanQuery, videoDurationMs)
                                    finishProvider(PROVIDER_YIFY, list, failed = false)
                                } catch (_: Throwable) {
                                    finishProvider(PROVIDER_YIFY, null, failed = true)
                                } finally {
                                    subLatch.countDown()
                                }
                            }
                        )
                    }

                    // Also try English title on Xunlei if Chinese search returned sparse results
                    if (resolvedEnTitle.isNotEmpty() &&
                        !resolvedEnTitle.equals(cleanQuery, ignoreCase = true) &&
                        !cancelled.get()
                    ) {
                        val xlCount = states[PROVIDER_XUNLEI]?.count ?: 0
                        if (xlCount < 4) {
                            try {
                                val extra = searchXunlei(resolvedEnTitle, cleanQuery, season, episode, videoDurationMs)
                                    .filterNot { KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(it.title, it.langLabel) }
                                if (extra.isNotEmpty() && !cancelled.get()) {
                                    merged.addAll(extra)
                                    val cur = states[PROVIDER_XUNLEI]
                                    states[PROVIDER_XUNLEI] = ProviderProgress(
                                        PROVIDER_XUNLEI,
                                        STATE_DONE,
                                        (cur?.count ?: 0) + extra.size,
                                    )
                                    emit(false)
                                }
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    subLatch.await(4500L, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                } finally {
                    latch.countDown()
                }
            }
        )

        val deadline = System.currentTimeMillis() + STREAM_BUDGET_MS
        try {
            while (!cancelled.get()) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) break
                if (latch.await(min(250L, rem), TimeUnit.MILLISECONDS)) break
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            synchronized(futures) {
                for (f in futures) {
                    if (!f.isDone) f.cancel(true)
                }
            }
        }

        if (!cancelled.get()) {
            for (p in providerOrder) {
                val cur = states[p]
                if (cur != null && cur.state == STATE_SEARCHING) {
                    recordProviderFailure(p)
                    states[p] = ProviderProgress(p, STATE_TIMEOUT, 0)
                }
            }
            emit(completed = true)
        }
    }

    @Throws(Exception::class)
    private fun searchXunlei(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val api =
            "https://api-shoulei-ssl.xunlei.com/oracle/subtitle?name=" +
                URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val body = httpGetString(api, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (body.isEmpty()) return out
        val root = JSONObject(body)
        val data = root.optJSONArray("data") ?: return out
        var i = 0
        while (i < data.length() && out.size < 40) {
            val item = data.optJSONObject(i)
            i++
            if (item == null) continue
            val url = item.optString("url", "").trim()
            if (url.isEmpty() || !url.startsWith("http")) continue
            val name = item.optString("name", "").trim()
            var ext = item.optString("ext", "").trim().lowercase(Locale.ROOT)
            if (ext.isEmpty()) ext = inferFormatFromUrl(url)
            if (!isSupportedTextFormat(ext)) continue
            val durMs = item.optLong("duration", 0L)
            val langs = item.optJSONArray("languages")
            val langRaw = StringBuilder()
            if (langs != null) {
                for (j in 0 until langs.length()) {
                    val l = langs.optString(j, "").trim()
                    if (l.isNotEmpty()) {
                        if (langRaw.isNotEmpty()) langRaw.append('/')
                        langRaw.append(l)
                    }
                }
            }
            if (KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(name, langRaw.toString())) {
                continue
            }
            val bucket = classifyLangBucket(name, langRaw.toString())
            val langLabel = displayLangLabel(bucket, langRaw.toString())
            val score = computeRankScore(bucket, ext, durMs, videoDurationMs, 25, name, queryHint, season, episode)
            val title = name.ifEmpty { "$query.$ext" }
            out.add(Result(title, langLabel, bucket, ext, url, PROVIDER_XUNLEI, durMs, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchZimuku(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val mirrors = arrayOf("https://zimuku.org", "https://srtku.com")
        var baseHost = ""
        var html = ""
        for (mirror in mirrors) {
            try {
                val body = httpGetString("$mirror/search?q=$encoded", CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, "$mirror/")
                if (body.isNotEmpty() && body.contains("/detail/", ignoreCase = true)) {
                    baseHost = mirror
                    html = body
                    break
                }
            } catch (_: Throwable) {
            }
        }
        if (html.isEmpty() || baseHost.isEmpty()) return out
        val m = ZIMUKU_DETAIL_LINK.matcher(html)
        val seen = HashSet<String>()
        while (m.find() && out.size < 20) {
            val rel = m.group(1)?.trim().orEmpty()
            if (rel.isEmpty() || !seen.add(rel)) continue
            val rawTitle = stripHtml(m.group(2)?.takeIf { it.isNotBlank() } ?: m.group(3))
            if (rawTitle.isBlank()) continue
            if (KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(rawTitle, null)) continue
            val detailUrl = "$baseHost$rel"
            val ext = inferFormatFromUrl(rawTitle).ifEmpty { "srt" }
            val bucket = classifyLangBucket(rawTitle, "zh")
            val score = computeRankScore(bucket, ext, 0L, videoDurationMs, 24, rawTitle, queryHint, season, episode)
            out.add(Result(rawTitle, displayLangLabel(bucket, "中文"), bucket, ext, detailUrl, PROVIDER_ZIMUKU, 0L, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchSubhd(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val baseHost = "https://subhd.tv"
        val html = httpGetString("$baseHost/search/$encoded", CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, "$baseHost/")
        if (html.isEmpty()) return out
        val m = SUBHD_DETAIL_LINK.matcher(html)
        val seen = HashSet<String>()
        while (m.find() && out.size < 20) {
            val rel = m.group(1)?.trim().orEmpty()
            if (rel.isEmpty() || !seen.add(rel)) continue
            val rawTitle = stripHtml(m.group(2))
            if (rawTitle.length < 2) continue
            if (KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(rawTitle, null)) continue
            val detailUrl = "$baseHost$rel"
            val ext = inferFormatFromUrl(rawTitle).ifEmpty { "srt" }
            val bucket = classifyLangBucket(rawTitle, "zh")
            val score = computeRankScore(bucket, ext, 0L, videoDurationMs, 22, rawTitle, queryHint, season, episode)
            out.add(Result(rawTitle, displayLangLabel(bucket, "中文"), bucket, ext, detailUrl, PROVIDER_SUBHD, 0L, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchA4k(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val baseHost = "https://www.a4k.net"
        val html = httpGetString("$baseHost/search?term=$encoded", CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, "$baseHost/")
        if (html.isEmpty()) return out
        val m = A4K_DETAIL_LINK.matcher(html)
        val seen = HashSet<String>()
        while (m.find() && out.size < 20) {
            val rel = m.group(1)?.trim().orEmpty()
            if (rel.isEmpty() || !seen.add(rel)) continue
            val rawTitle = stripHtml(m.group(2))
            if (rawTitle.length < 2) continue
            if (KinoOnlineSubtitleFormatSupport.isLikelyDanmuFileName(rawTitle, null)) continue
            val detailUrl = "$baseHost$rel"
            val ext = inferFormatFromUrl(rawTitle).ifEmpty { "srt" }
            val bucket = classifyLangBucket(rawTitle, "zh")
            val score = computeRankScore(bucket, ext, 0L, videoDurationMs, 22, rawTitle, queryHint, season, episode)
            out.add(Result(rawTitle, displayLangLabel(bucket, "中文"), bucket, ext, detailUrl, PROVIDER_A4K, 0L, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchOpenSubV3(
        imdbId: String,
        queryHint: String,
        season: Int,
        episode: Int,
        videoDurationMs: Long
    ): List<Result> {
        val out = ArrayList<Result>()
        val id = imdbId.trim()
        if (!id.startsWith("tt")) return out
        val endpoint =
            if (season > 0 && episode > 0) {
                "https://opensubtitles-v3.strem.io/subtitles/series/$id:$season:$episode.json"
            } else {
                "https://opensubtitles-v3.strem.io/subtitles/movie/$id.json"
            }
        val body = httpGetString(endpoint, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (body.isEmpty()) return out
        val root = JSONObject(body)
        val subs = root.optJSONArray("subtitles") ?: return out
        var i = 0
        while (i < subs.length() && out.size < 35) {
            val item = subs.optJSONObject(i)
            i++
            if (item == null) continue
            val url = item.optString("url", "").trim()
            if (url.isEmpty() || !url.startsWith("http")) continue
            val lang = item.optString("lang", "").trim().lowercase(Locale.ROOT)
            var fileName = item.optString("subtitleFileName", "").trim()
            if (fileName.isEmpty()) fileName = item.optString("id", "subtitle")
            var ext = inferFormatFromUrl(fileName)
            if (ext.isEmpty()) ext = "srt"
            val bucket = classifyLangBucket(fileName, lang)
            if (LANG_OTHER == bucket && out.size >= 18) continue
            val langLabel = displayLangLabel(bucket, lang)
            val score = computeRankScore(bucket, ext, 0L, videoDurationMs, 18, fileName, queryHint, season, episode)
            out.add(Result(fileName, langLabel, bucket, ext, url, PROVIDER_OPENSUB, 0L, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchSubtitleCat(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val searchUrl =
            "https://www.subtitlecat.com/index.php?search=" +
                URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val html = httpGetString(searchUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (html.isEmpty()) return out

        val m = SUBCAT_PAGE_LINK.matcher(html)
        val pages = ArrayList<Array<String>>()
        while (m.find() && pages.size < 1) {
            val rel = m.group(1)
            val title = stripHtml(m.group(2))
            if (!rel.isNullOrEmpty()) {
                pages.add(arrayOf(rel, title))
            }
        }
        for (p in pages) {
            val pageHtml =
                httpGetString("https://www.subtitlecat.com/${p[0]}", CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
            if (pageHtml.isEmpty()) continue
            val sm = SUBCAT_SRT_LINK.matcher(pageHtml)
            var addedForPage = 0
            while (sm.find() && addedForPage < 8) {
                val srtRel = sm.group(1)
                if (srtRel.isNullOrEmpty()) continue
                val low = srtRel.lowercase(Locale.ROOT)
                val bucket: String
                val langHint: String
                when {
                    low.contains("-zh-cn") || low.contains("-zh-hans") || low.contains("-zh.") -> {
                        bucket = LANG_CHS
                        langHint = "zh-CN"
                    }
                    low.contains("-zh-tw") || low.contains("-zh-hant") -> {
                        bucket = LANG_CHT
                        langHint = "zh-TW"
                    }
                    low.contains("-en.") || low.contains("-orig") -> {
                        bucket = LANG_ENG
                        langHint = "en"
                    }
                    else -> continue
                }
                val fullUrl = "https://www.subtitlecat.com$srtRel"
                val displayTitle = p[1].ifEmpty { query }
                val score = computeRankScore(bucket, "srt", 0L, videoDurationMs, 14, displayTitle, queryHint, season, episode)
                out.add(
                    Result(
                        displayTitle,
                        displayLangLabel(bucket, langHint),
                        bucket,
                        "srt",
                        fullUrl,
                        PROVIDER_SUBCAT,
                        0L,
                        score
                    )
                )
                addedForPage++
            }
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchYify(imdbId: String, queryHint: String, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        if (!imdbId.startsWith("tt")) return out
        val html =
            httpGetString(
                "https://yifysubtitles.ch/movie-imdb/$imdbId",
                CONNECT_TIMEOUT_MS,
                READ_TIMEOUT_MS
            )
        if (html.isEmpty()) return out
        val m = YIFY_ROW.matcher(html)
        while (m.find() && out.size < 20) {
            val lang = stripHtml(m.group(1))
            val href = m.group(2)
            val rawName = stripHtml(m.group(3))
            val lowLang = lang.lowercase(Locale.ROOT)
            if (!lowLang.contains("chinese") && !lowLang.contains("english")) continue
            if (href == null || !href.startsWith("/subtitles/")) continue
            val slug = href.substring("/subtitles/".length)
            val zipUrl = "https://yifysubtitles.ch/subtitle/$slug.zip"
            val bucket = classifyLangBucket(rawName, lang)
            val score = computeRankScore(bucket, "srt", 0L, videoDurationMs, 12, rawName, queryHint, 0, 0)
            val title = rawName.ifEmpty { slug }
            out.add(
                Result(
                    title,
                    displayLangLabel(bucket, lang),
                    bucket,
                    "srt",
                    zipUrl,
                    PROVIDER_YIFY,
                    0L,
                    score
                )
            )
        }
        return out
    }

    private fun resolveDeferredDownloadUrl(item: Result): Pair<String, String?> {
        val url = item.url
        val uri = try { Uri.parse(url) } catch (_: Throwable) { null }
        val origin = if (uri != null && !uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
            "${uri.scheme}://${uri.host}"
        } else {
            ""
        }
        return when (item.provider) {
            PROVIDER_ZIMUKU -> {
                if (!url.contains("/detail/")) return url to origin
                val detailHtml = httpGetString(url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, origin)
                val m = ZIMUKU_DL_LINK.matcher(detailHtml)
                if (m.find()) {
                    var target = m.group(1)?.trim().orEmpty()
                    if (target.startsWith("/")) target = "$origin$target"
                    if (target.contains("/dld/")) {
                        val dldHtml = httpGetString(target, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, url)
                        val m2 = ZIMUKU_DL_LINK.matcher(dldHtml)
                        while (m2.find()) {
                            var dl = m2.group(1)?.trim().orEmpty()
                            if (dl.startsWith("/")) dl = "$origin$dl"
                            if (!dl.contains("/dld/")) return dl to target
                        }
                    }
                    return target to url
                }
                url to origin
            }
            PROVIDER_SUBHD -> {
                if (!url.contains("/a/")) return url to origin
                val detailHtml = httpGetString(url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, origin)
                val m = SUBHD_DL_LINK.matcher(detailHtml)
                if (m.find()) {
                    var target = m.group(1)?.trim().orEmpty()
                    if (target.startsWith("/")) target = "$origin$target"
                    return target to url
                }
                url to origin
            }
            PROVIDER_A4K -> {
                if (!url.contains("/subtitle/") || url.contains("/download")) return url to origin
                val detailHtml = httpGetString(url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS, origin)
                val m = A4K_DL_LINK.matcher(detailHtml)
                if (m.find()) {
                    var target = m.group(1)?.trim().orEmpty()
                    if (target.startsWith("/")) target = "$origin$target"
                    return target to url
                }
                url to origin
            }
            else -> url to null
        }
    }

    @JvmStatic
    fun classifyLangBucket(title: String?, langHint: String?): String =
        KinoOnlineSubtitleFormatSupport.classifyLangBucket(title, langHint)

    @JvmStatic
    fun displayLangLabel(bucket: String?, rawHint: String?): String =
        KinoOnlineSubtitleFormatSupport.displayLangLabel(bucket, rawHint)

    @JvmStatic
    fun computeRankScore(
        langBucket: String?,
        ext: String?,
        subDurationMs: Long,
        videoDurationMs: Long,
        providerBonus: Int,
        title: String? = null,
        queryHint: String? = null,
        season: Int = 0,
        episode: Int = 0
    ): Int = KinoOnlineSubtitleFormatSupport.computeRankScore(
        langBucket,
        ext,
        subDurationMs,
        videoDurationMs,
        providerBonus,
        title,
        queryHint,
        season,
        episode
    )

    @JvmStatic
    fun isSupportedTextFormat(ext: String?): Boolean =
        KinoOnlineSubtitleFormatSupport.isSupportedTextFormat(ext)

    @JvmStatic
    fun inferFormatFromUrl(urlOrName: String?): String =
        KinoOnlineSubtitleFormatSupport.inferFormatFromUrl(urlOrName)

    @JvmStatic
    fun mimeForFormat(format: String?): String =
        KinoOnlineSubtitleFormatSupport.mimeForFormat(format)

    @JvmStatic
    fun savedSubtitleDir(ctx: Context): File {
        val dir = File(ctx.filesDir, "saved_subtitles")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @JvmStatic
    @Throws(Exception::class)
    fun downloadToCache(ctx: Context, item: Result?): Uri = downloadToPersistent(ctx, item)

    @JvmStatic
    @Throws(Exception::class)
    fun downloadToPersistent(ctx: Context, item: Result?): Uri {
        if (item == null || item.url.isEmpty()) throw IllegalArgumentException("字幕地址为空")
        val (resolvedUrl, referer) = resolveDeferredDownloadUrl(item)
        val raw = httpGetBytes(resolvedUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS + 4000, referer)
        if (raw.isEmpty()) throw IllegalStateException("字幕内容为空")

        var ext = item.format
        var subBytes = raw
        if (raw.size >= 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte()) {
            val ex = extractSubtitleFromZip(raw)
                ?: throw IllegalStateException("压缩包中未找到支持的字幕文件")
            subBytes = ex.bytes
            ext = ex.ext
        }
        if (ext.isEmpty() || ext == "zip") ext = "srt"

        val decodedText = decodeSubtitleText(subBytes)
        if (KinoOnlineSubtitleFormatSupport.isLikelyDanmuContent(decodedText, ext)) {
            throw DanmuSubtitleException("该条目实际为弹幕文件，已自动拦截，请选择其他字幕")
        }
        val utf8 = decodedText.toByteArray(StandardCharsets.UTF_8)
        val dir = savedSubtitleDir(ctx)
        val out = File(dir, "sub_${shortHash(item.url)}.$ext")
        FileOutputStream(out).use { it.write(utf8) }
        out.setLastModified(System.currentTimeMillis())
        pruneSavedSubtitles(dir)
        return Uri.fromFile(out)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun saveUploadedSubtitle(ctx: Context, fileName: String?, rawBytes: ByteArray?): Uri {
        if (rawBytes == null || rawBytes.isEmpty()) {
            throw IllegalArgumentException("上传的字幕文件为空")
        }
        var ext = inferFormatFromUrl(fileName)
        var subBytes = rawBytes
        if (rawBytes.size >= 4 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) {
            val ex = extractSubtitleFromZip(rawBytes)
                ?: throw IllegalStateException("压缩包中未找到支持的字幕文件")
            subBytes = ex.bytes
            ext = ex.ext
        }
        if (ext.isEmpty() || ext == "zip") ext = "srt"
        val utf8 = normalizeSubtitleToUtf8(subBytes, ext)
        val dir = savedSubtitleDir(ctx)
        val safeKey = "${fileName ?: "upload"}_${System.currentTimeMillis()}"
        val out = File(dir, "up_${shortHash(safeKey)}.$ext")
        FileOutputStream(out).use { it.write(utf8) }
        out.setLastModified(System.currentTimeMillis())
        pruneSavedSubtitles(dir)
        return Uri.fromFile(out)
    }

    private fun pruneSavedSubtitles(dir: File) {
        try {
            val files = dir.listFiles()
            if (files == null || files.size <= MAX_SAVED_SUB_FILES) return
            files.sortWith { a, b -> a.lastModified().compareTo(b.lastModified()) }
            val removeCount = files.size - MAX_SAVED_SUB_FILES
            for (i in 0 until removeCount) {
                files[i].delete()
            }
        } catch (_: Throwable) {
        }
    }

    @Throws(Exception::class)
    private fun extractSubtitleFromZip(zipBytes: ByteArray): ExtractedSub? {
        var best: ExtractedSub? = null
        var bestScore = Int.MIN_VALUE
        var seenEntries = 0
        var totalUncompressed = 0
        val buf = ByteArray(8192)
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (++seenEntries > MAX_SUBTITLE_ZIP_ENTRIES || totalUncompressed >= MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES) {
                    zis.closeEntry()
                    break
                }
                try {
                    if (entry.isDirectory) continue
                    val rawName = entry.name ?: ""
                    val name = rawName.lowercase(Locale.ROOT)
                    val baseName = name.substringAfterLast('/')
                    if (name.contains("__macosx/") || baseName.startsWith("._")) {
                        continue
                    }
                    val ext = inferFormatFromUrl(name)
                    if (ext != "srt" && ext != "ass" && ext != "ssa" && ext != "vtt") {
                        continue
                    }
                    val bos = ByteArrayOutputStream()
                    var total = 0
                    var oversized = false
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        total += n
                        totalUncompressed += n
                        if (total > MAX_SUBTITLE_BYTES || totalUncompressed > MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES) {
                            oversized = true
                            break
                        }
                        bos.write(buf, 0, n)
                    }
                    if (oversized || total == 0) continue
                    val data = bos.toByteArray()
                    val bucket = classifyLangBucket(rawName, "")
                    val entryScore = computeRankScore(bucket, ext, 0L, 0L, 0, rawName, null, 0, 0)
                    if (best == null ||
                        entryScore > bestScore ||
                        (entryScore == bestScore && data.size > best.bytes.size)
                    ) {
                        best = ExtractedSub(data, ext)
                        bestScore = entryScore
                    }
                } finally {
                    zis.closeEntry()
                }
            }
        }
        return best
    }

    private fun shortHash(s: String): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        val dig = md.digest(s.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(16)
        for (i in 0 until 8) {
            sb.append(String.format(Locale.US, "%02x", dig[i].toInt() and 0xff))
        }
        sb.toString()
    } catch (_: Throwable) {
        Integer.toHexString(s.hashCode())
    }

    private fun stripHtml(s: String?): String {
        if (s == null) return ""
        val unescaped = HTML_TAG_PATTERN.matcher(s)
            .replaceAll(" ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        return WHITESPACE_RUN.matcher(unescaped).replaceAll(" ").trim()
    }

    @Throws(Exception::class)
    private fun httpGetString(
        urlStr: String,
        connectMs: Int,
        readMs: Int,
        referer: String? = null,
    ): String {
        val b = httpGetBytes(urlStr, connectMs, readMs, referer)
        return String(b, StandardCharsets.UTF_8)
    }

    @Throws(Exception::class)
    private fun httpGetBytes(
        urlStr: String,
        connectMs: Int,
        readMs: Int,
        referer: String? = null,
    ): ByteArray {
        val headers = LinkedHashMap<String, String>(4)
        headers["User-Agent"] = UA
        headers["Accept"] = "*/*"
        if (!referer.isNullOrBlank()) {
            headers["Referer"] = referer
        }
        val resp = KinoHttpClient.get(
            url = urlStr,
            headers = headers,
            connectMs = connectMs,
            readMs = readMs,
            maxBytes = MAX_SUBTITLE_BYTES,
        )
        if (!resp.isSuccessful) {
            throw IllegalStateException("HTTP ${resp.code}")
        }
        return resp.body
    }

    @JvmStatic
    fun decodeSubtitleText(raw: ByteArray?): String {
        if (raw == null || raw.isEmpty()) return ""
        if (raw.size >= 3 &&
            (raw[0].toInt() and 0xff) == 0xef &&
            (raw[1].toInt() and 0xff) == 0xbb &&
            (raw[2].toInt() and 0xff) == 0xbf
        ) {
            return String(raw, 3, raw.size - 3, StandardCharsets.UTF_8)
        }
        if (raw.size >= 2 &&
            (raw[0].toInt() and 0xff) == 0xff &&
            (raw[1].toInt() and 0xff) == 0xfe
        ) {
            return String(raw, 2, raw.size - 2, StandardCharsets.UTF_16LE)
        }
        if (raw.size >= 2 &&
            (raw[0].toInt() and 0xff) == 0xfe &&
            (raw[1].toInt() and 0xff) == 0xff
        ) {
            return String(raw, 2, raw.size - 2, StandardCharsets.UTF_16BE)
        }
        val candidates = arrayOf("UTF-8", "GB18030", "Big5", "Shift_JIS", "ISO-8859-1")
        for (csName in candidates) {
            try {
                val dec = Charset.forName(csName)
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                return dec.decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Throwable) {
            }
        }
        return String(raw, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun normalizeSubtitleToUtf8(raw: ByteArray?, ext: String?): ByteArray =
        decodeSubtitleText(raw).toByteArray(StandardCharsets.UTF_8)

    @JvmStatic
    fun savedSubtitleSummary(ctx: Context): String {
        return try {
            val dir = savedSubtitleDir(ctx)
            val files = dir.listFiles()
            if (files == null || files.isEmpty()) return ""
            var count = 0
            var bytes = 0L
            for (f in files) {
                if (f != null && f.isFile && !f.name.startsWith("shift_")) {
                    count++
                    bytes += f.length()
                }
            }
            if (count == 0) return ""
            val kb = max(1L, bytes / 1024L)
            "已存 $count 份 · $kb KB"
        } catch (_: Throwable) {
            ""
        }
    }

    @JvmStatic
    fun clearSavedSubtitleFiles(ctx: Context, keepPath: String?): Int {
        var removed = 0
        try {
            val dir = savedSubtitleDir(ctx)
            val files = dir.listFiles() ?: return 0
            val keep = keepPath?.trim() ?: ""
            for (f in files) {
                if (f == null || !f.isFile) continue
                if (keep.isNotEmpty() && keep == f.absolutePath) continue
                if (f.delete()) removed++
            }
        } catch (_: Throwable) {
        }
        return removed
    }

    @JvmStatic
    @Throws(Exception::class)
    fun applyDelayToSavedFile(
        ctx: Context,
        sourceFile: File?,
        format: String?,
        delayMs: Long
    ): Uri {
        if (sourceFile == null || !sourceFile.isFile) {
            throw IllegalArgumentException("字幕文件不存在")
        }
        if (delayMs == 0L) return Uri.fromFile(sourceFile)
        val raw = readFileBytes(sourceFile)
        val text = decodeSubtitleText(raw)
        val shifted = shiftSubtitleTimestamps(text, format, delayMs)
        val ext = if (format.isNullOrBlank()) "srt" else format.trim().lowercase(Locale.ROOT)
        val dir = savedSubtitleDir(ctx)
        val out = File(dir, "shift_${shortHash("${sourceFile.name}_$delayMs")}.$ext")
        FileOutputStream(out).use { it.write(shifted.toByteArray(StandardCharsets.UTF_8)) }
        return Uri.fromFile(out)
    }

    @Throws(Exception::class)
    private fun readFileBytes(f: File): ByteArray {
        FileInputStream(f).use { input ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_SUBTITLE_BYTES) break
                bos.write(buf, 0, n)
            }
            return bos.toByteArray()
        }
    }

    @JvmStatic
    fun shiftSubtitleTimestamps(text: String?, ext: String?, delayMs: Long): String =
        KinoOnlineSubtitleFormatSupport.shiftSubtitleTimestamps(text, ext, delayMs)
}
