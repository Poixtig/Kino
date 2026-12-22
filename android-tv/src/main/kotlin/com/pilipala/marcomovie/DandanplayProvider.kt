// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.util.Xml
import com.pilipala.marcomovie.DanmuProvider.AnimeHit
import com.pilipala.marcomovie.DanmuProvider.CancellationToken
import com.pilipala.marcomovie.DanmuProvider.CancelledException
import com.pilipala.marcomovie.DanmuProvider.Candidate
import com.pilipala.marcomovie.DanmuProvider.DanmuItem
import com.pilipala.marcomovie.DanmuProvider.EpisodeSession
import com.pilipala.marcomovie.DanmuProvider.HttpStatusException
import com.pilipala.marcomovie.DanmuProvider.MatchQuery
import com.pilipala.marcomovie.DanmuProvider.SegmentDescriptor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.Charset
import java.util.Collections
import java.util.Comparator
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.xmlpull.v1.XmlPullParser

/**
 * Clean-room Dandanplay Open API v2 compatible segmented/full-episode [DanmuProvider].
 *
 * Default server list is strictly empty (zero hardcoded third-party domains or API keys). Uses
 * built-in zero-dependency RFC 4648 Base64/Base64url and SHA-256 helpers for Android API 23 and
 * pure-JVM compatibility.
 */
class DandanplayProvider(
    multilineServerUrls: String?,
    appId: String?,
    appSecret: String?,
    maxConcurrency: Int,
    minRequestIntervalMs: Long,
) : DanmuProvider {

    class BoundEpisode(
        @JvmField val origin: String,
        @JvmField val rawEpisodeId: String,
    )

    private class OriginMatchOutcome(
        candidates: List<Candidate>?,
        val error: IOException?,
        val succeeded: Boolean,
    ) {
        val candidates: List<Candidate> = candidates ?: emptyList()
    }

    val configuredOrigins: List<String> = parseConfiguredOrigins(multilineServerUrls)
    private val originWhitelist: Set<String> = Collections.unmodifiableSet(LinkedHashSet(configuredOrigins))
    private val appId: String = appId?.trim() ?: ""
    private val appSecret: String = appSecret?.trim() ?: ""
    private val maxConcurrency: Int = max(1, min(5, maxConcurrency))
    private val minRequestIntervalMs: Long = max(0L, minRequestIntervalMs)
    private val domainNextAllowedMs = ConcurrentHashMap<String, Long>()

    constructor() : this(
        DEFAULT_SERVER_URLS,
        "",
        "",
        DEFAULT_MAX_CONCURRENCY,
        DEFAULT_MIN_REQUEST_INTERVAL_MS,
    )

    constructor(multilineServerUrls: String?, appId: String?, appSecret: String?) : this(
        multilineServerUrls,
        appId,
        appSecret,
        DEFAULT_MAX_CONCURRENCY,
        DEFAULT_MIN_REQUEST_INTERVAL_MS,
    )

    @Throws(IOException::class)
    private fun validateSegmentUrl(rawUrl: String?, boundOrigin: String): String {
        if (rawUrl.isNullOrBlank()) {
            throw IOException("分片弹幕地址为空")
        }
        val candidate = rawUrl.trim()
        val resolved =
            try {
                URI.create("$boundOrigin/").resolve(candidate)
            } catch (e: IllegalArgumentException) {
                throw IOException("无效分片地址: $candidate", e)
            }
        val scheme = resolved.scheme
        if (scheme == null || (!"http".equals(scheme, ignoreCase = true) && !"https".equals(scheme, ignoreCase = true))) {
            throw IOException("不支持的分片协议: $scheme")
        }
        if (resolved.rawUserInfo != null) {
            throw IOException("分片地址禁止携带登录凭据")
        }
        if (!isUrlOriginAllowed(resolved, boundOrigin)) {
            throw IOException("分片地址不在已配置服务白名单内: ${resolved.host}")
        }
        return resolved.toString()
    }

    private fun isUrlOriginAllowed(uri: URI, boundOrigin: String): Boolean {
        val host = uri.host
        if (host.isNullOrEmpty()) return false
        val targetScheme = uri.scheme.lowercase(Locale.ROOT)
        val targetPort = effectivePort(targetScheme, uri.port)
        val targetHost = host.lowercase(Locale.ROOT)
        if (matchesOriginHostPort(boundOrigin, targetScheme, targetHost, targetPort)) {
            return true
        }
        for (allowed in originWhitelist) {
            if (matchesOriginHostPort(allowed, targetScheme, targetHost, targetPort)) {
                return true
            }
        }
        return false
    }

    // -------------------------------------------------------------------------
    // DanmuProvider 3-Stage Protocol
    // -------------------------------------------------------------------------

    @Throws(IOException::class)
    override fun matchOrSearch(query: MatchQuery, token: CancellationToken): List<Candidate> {
        token.throwIfCancelled()
        if (configuredOrigins.isEmpty()) {
            return emptyList()
        }
        val pool = MATCH_POOL
        val futures = ArrayList<Future<OriginMatchOutcome>>()
        try {
            for (origin in configuredOrigins) {
                futures.add(
                    pool.submit(
                        Callable {
                            try {
                                OriginMatchOutcome(
                                    matchOrSearchSingleOrigin(origin, query, token),
                                    null,
                                    true,
                                )
                            } catch (cancelled: CancelledException) {
                                OriginMatchOutcome(null, cancelled, false)
                            } catch (ioErr: IOException) {
                                OriginMatchOutcome(null, ioErr, false)
                            } catch (other: Exception) {
                                OriginMatchOutcome(null, IOException("弹幕匹配异常", other), false)
                            }
                        },
                    ),
                )
            }
            val merged = ArrayList<Candidate>()
            val seenBoundIds = LinkedHashSet<String>()
            var anySucceeded = false
            var prioritizedError: IOException? = null
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(12L)
            for (future in futures) {
                if (token != null && token.isCancelled()) {
                    future.cancel(true)
                    continue
                }
                try {
                    val remNs = deadlineNs - System.nanoTime()
                    val outcome: OriginMatchOutcome? =
                        if (remNs <= 0L) {
                            if (future.isDone) {
                                future.get(1L, TimeUnit.MILLISECONDS)
                            } else {
                                future.cancel(true)
                                if (prioritizedError == null) {
                                    prioritizedError = IOException("弹幕匹配超时 (12s)")
                                }
                                continue
                            }
                        } else {
                            future.get(remNs, TimeUnit.NANOSECONDS)
                        }
                    if (outcome == null) continue
                    if (outcome.error is CancelledException) {
                        throw outcome.error
                    }
                    if (outcome.succeeded) {
                        anySucceeded = true
                        for (c in outcome.candidates) {
                            if (seenBoundIds.add(c.boundEpisodeId)) {
                                merged.add(c)
                            }
                        }
                    } else if (outcome.error != null) {
                        if (prioritizedError == null ||
                            errorPriority(outcome.error) > errorPriority(prioritizedError)
                        ) {
                            prioritizedError = outcome.error
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancelledException("matchOrSearch interrupted")
                } catch (_: TimeoutException) {
                    future.cancel(true)
                    if (prioritizedError == null) {
                        prioritizedError = IOException("弹幕匹配超时 (12s)")
                    }
                } catch (e: ExecutionException) {
                    if (prioritizedError == null) {
                        prioritizedError = IOException("弹幕匹配执行失败", e.cause)
                    }
                }
            }
            token?.throwIfCancelled()
            if (merged.isNotEmpty()) {
                merged.sortWith { a, b -> b.confidence.compareTo(a.confidence) }
                return merged
            }
            if (!anySucceeded && prioritizedError != null) {
                throw prioritizedError
            }
            return emptyList()
        } finally {
            for (f in futures) {
                if (!f.isDone) {
                    f.cancel(true)
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun matchOrSearchSingleOrigin(
        origin: String,
        query: MatchQuery?,
        token: CancellationToken?,
    ): List<Candidate> {
        token?.throwIfCancelled()
        if (query != null &&
            query.boundAnimeId.isNotEmpty() &&
            (query.boundOrigin.isEmpty() ||
                origin.equals(normalizeOriginOrNull(query.boundOrigin), ignoreCase = true))
        ) {
            try {
                val direct = listEpisodes(origin, query.boundAnimeId, token ?: CancellationToken())
                val picked = pickBoundAnimeEpisode(direct, query)
                if (picked != null) {
                    return listOf(picked)
                }
            } catch (e: CancelledException) {
                throw e
            } catch (e: HttpStatusException) {
                if (e.statusCode != 404 && e.statusCode != 405) {
                    throw e
                }
            } catch (_: IOException) {
            }
        }
        val matched: List<Candidate> =
            try {
                tryMatchEndpoint(origin, query, token)
            } catch (e: HttpStatusException) {
                if (e.statusCode == 404 || e.statusCode == 405) {
                    emptyList()
                } else {
                    throw e
                }
            }
        if (matched.isNotEmpty()) return matched
        return trySearchEpisodesEndpoint(origin, query, token)
    }

    @Throws(IOException::class)
    private fun tryMatchEndpoint(
        origin: String,
        query: MatchQuery?,
        token: CancellationToken?,
    ): List<Candidate> {
        if (query == null) return emptyList()
        val fileName = buildCleanFileName(query)
        if (fileName.isEmpty()) return emptyList()
        val payload = JSONObject()
        try {
            payload.put("fileName", fileName)
            payload.put("fileHash", "")
            payload.put("fileSize", 0)
            payload.put("videoDuration", query.durationSec)
            payload.put("matchMode", "fileNameOnly")
        } catch (e: JSONException) {
            throw IOException("Failed to build match payload", e)
        }
        val response = executeHttp(origin, "$origin/api/v2/match", "POST", payload.toString(), token)
        return try {
            val root = JSONObject(response)
            val matches = root.optJSONArray("matches")
            if (matches == null || matches.length() == 0) return emptyList()
            val exact = root.optBoolean("isMatched", false)
            val out = ArrayList<Candidate>()
            for (i in 0 until matches.length()) {
                val m = matches.optJSONObject(i) ?: continue
                val epId = stringifyId(m.opt("episodeId"))
                if (epId.isEmpty()) continue
                val animeId = stringifyId(m.opt("animeId"))
                val animeTitle = m.optString("animeTitle", "")
                // Never substitute query.episodeTitle as server evidence when server omits it.
                val epTitle = m.optString("episodeTitle", "")
                val rawEpNum = stringifyId(m.opt("episodeNumber"))
                if (!isCandidateCompatible(query, animeId, animeTitle, epTitle, rawEpNum, exact)) {
                    continue
                }
                val conf =
                    if (m.has("confidence")) {
                        m.optDouble("confidence", if (exact) 1.0 else 0.85)
                    } else {
                        if (exact) 1.0 else 0.85
                    }
                out.add(
                    Candidate(
                        origin,
                        animeId,
                        if (animeTitle.isEmpty()) query.title else animeTitle,
                        encodeBoundEpisodeId(origin, epId),
                        epTitle,
                        conf,
                    ),
                )
            }
            out
        } catch (_: JSONException) {
            emptyList()
        }
    }

    @Throws(IOException::class)
    private fun trySearchEpisodesEndpoint(
        origin: String,
        query: MatchQuery?,
        token: CancellationToken?,
    ): List<Candidate> {
        if (query == null) return emptyList()
        val cleanTitle = cleanTitle(query.title)
        if (cleanTitle.isEmpty()) return emptyList()
        val url =
            StringBuilder(origin)
                .append("/api/v2/search/episodes?anime=")
                .append(percentEncode(cleanTitle))
        val reqEp = effectiveRequestedEpisode(query)
        if (!query.isMovie && reqEp > 0) {
            url.append("&episode=").append(reqEp)
        }
        val response = executeHttp(origin, url.toString(), "GET", null, token)
        return try {
            val root = JSONObject(response)
            val animes = root.optJSONArray("animes") ?: return emptyList()
            val out = ArrayList<Candidate>()
            for (i in 0 until animes.length()) {
                val anime = animes.optJSONObject(i) ?: continue
                val animeId = stringifyId(anime.opt("animeId"))
                val animeTitle = anime.optString("animeTitle", "")
                val episodes = anime.optJSONArray("episodes") ?: continue
                for (j in 0 until episodes.length()) {
                    val ep = episodes.optJSONObject(j) ?: continue
                    val epId = stringifyId(ep.opt("episodeId"))
                    if (epId.isEmpty()) continue
                    val epTitle = ep.optString("episodeTitle", "")
                    val rawEpNum = stringifyId(ep.opt("episodeNumber"))
                    if (!isCandidateCompatible(query, animeId, animeTitle, epTitle, rawEpNum, false)) {
                        continue
                    }
                    val scoredConf =
                        scoreSearchCandidate(
                            cleanTitle,
                            effectiveRequestedSeason(query),
                            reqEp,
                            animeTitle,
                            epTitle,
                        )
                    out.add(
                        Candidate(
                            origin,
                            animeId,
                            animeTitle,
                            encodeBoundEpisodeId(origin, epId),
                            epTitle,
                            scoredConf,
                        ),
                    )
                }
            }
            out
        } catch (_: JSONException) {
            emptyList()
        }
    }

    @Throws(IOException::class)
    override fun searchAnimes(keyword: String?, token: CancellationToken): List<AnimeHit> {
        token?.throwIfCancelled()
        val raw = keyword?.trim() ?: ""
        val cleaned = cleanTitle(raw)
        val q = if (cleaned.isNotEmpty()) cleaned else raw
        if (q.isEmpty()) return emptyList()
        val hits = ArrayList<AnimeHit>()
        val seen = LinkedHashSet<String>()
        var lastError: IOException? = null
        for (origin in originWhitelist) {
            token?.throwIfCancelled()
            try {
                var anyFromSearchAnime = false
                try {
                    val animeUrl = "$origin/api/v2/search/anime?keyword=${percentEncode(q)}"
                    val body = executeHttp(origin, animeUrl, "GET", null, token)
                    val root = JSONObject(body)
                    val animes = root.optJSONArray("animes")
                    if (animes != null) {
                        for (i in 0 until animes.length()) {
                            val a = animes.optJSONObject(i) ?: continue
                            val aid = stringifyId(a.opt("animeId"))
                            val atitle = a.optString("animeTitle", "").trim()
                            if (aid.isEmpty() || atitle.isEmpty()) continue
                            if (!seen.add("$origin|$aid")) continue
                            val typeDesc = a.optString("typeDescription", "").trim()
                            val epCount = max(0, a.optInt("episodeCount", 0))
                            hits.add(AnimeHit(origin, aid, atitle, typeDesc, epCount))
                            anyFromSearchAnime = true
                        }
                    }
                } catch (ce: CancelledException) {
                    throw ce
                } catch (_: Exception) {
                }
                if (!anyFromSearchAnime) {
                    val epUrl = "$origin/api/v2/search/episodes?anime=${percentEncode(q)}"
                    val body = executeHttp(origin, epUrl, "GET", null, token)
                    val root = JSONObject(body)
                    val animes = root.optJSONArray("animes")
                    if (animes != null) {
                        for (i in 0 until animes.length()) {
                            val a = animes.optJSONObject(i) ?: continue
                            val aid = stringifyId(a.opt("animeId"))
                            val atitle = a.optString("animeTitle", "").trim()
                            if (aid.isEmpty() || atitle.isEmpty()) continue
                            if (!seen.add("$origin|$aid")) continue
                            val eps = a.optJSONArray("episodes")
                            val epCount = eps?.length() ?: 0
                            val typeDesc = a.optString("typeDescription", "").trim()
                            hits.add(AnimeHit(origin, aid, atitle, typeDesc, epCount))
                        }
                    }
                }
            } catch (ce: CancelledException) {
                throw ce
            } catch (io: IOException) {
                lastError = io
            } catch (e: Exception) {
                lastError = IOException(e)
            }
        }
        if (hits.isEmpty() && lastError != null) {
            throw lastError
        }
        return hits
    }

    @Throws(IOException::class)
    override fun listEpisodes(
        sourceOrigin: String?,
        animeId: String?,
        token: CancellationToken,
    ): List<Candidate> {
        token?.throwIfCancelled()
        val normOrigin = normalizeOriginOrNull(sourceOrigin)
        if (normOrigin == null || !originWhitelist.contains(normOrigin)) {
            throw IOException("弹幕来源不在白名单内: $sourceOrigin")
        }
        if (animeId.isNullOrBlank()) {
            return emptyList()
        }
        val cleanAnimeId = animeId.trim()
        val url = "$normOrigin/api/v2/bangumi/${percentEncode(cleanAnimeId)}"
        val response = executeHttp(normOrigin, url, "GET", null, token)
        return try {
            val root = JSONObject(response)
            val bangumi = root.optJSONObject("bangumi")
            val animeTitle =
                if (bangumi != null) {
                    bangumi.optString("animeTitle", "")
                } else {
                    root.optString("animeTitle", "")
                }
            val episodes =
                if (bangumi != null) {
                    bangumi.optJSONArray("episodes")
                } else {
                    root.optJSONArray("episodes")
                }
            if (episodes == null) return emptyList()
            val out = ArrayList<Candidate>()
            for (i in 0 until episodes.length()) {
                val ep = episodes.optJSONObject(i) ?: continue
                val epId = stringifyId(ep.opt("episodeId"))
                if (epId.isEmpty()) continue
                val epTitle = ep.optString("episodeTitle", "")
                val rawEpNum = stringifyId(ep.opt("episodeNumber"))
                val labeledTitle = enrichServerEpisodeTitle(epTitle, rawEpNum)
                out.add(
                    Candidate(
                        normOrigin,
                        cleanAnimeId,
                        animeTitle,
                        encodeBoundEpisodeId(normOrigin, epId),
                        labeledTitle,
                        1.0,
                    ),
                )
            }
            out
        } catch (e: JSONException) {
            throw IOException("解析剧集弹幕列表失败", e)
        }
    }

    @Throws(IOException::class)
    override fun openSession(boundEpisodeId: String?, token: CancellationToken): EpisodeSession {
        token?.throwIfCancelled()
        val bound = decodeBoundEpisodeId(boundEpisodeId, originWhitelist)
        val url =
            "${bound.origin}/api/v2/comment/${percentEncode(bound.rawEpisodeId)}?withRelated=true&chConvert=0"
        val response = executeHttp(bound.origin, url, "GET", null, token)
        val trimmed = response.trim()
        if (trimmed.startsWith("{")) {
            try {
                val root = JSONObject(trimmed)
                val segArray = root.optJSONArray("segments")
                if (segArray != null && segArray.length() > 0) {
                    val segments = ArrayList<SegmentDescriptor>()
                    for (i in 0 until segArray.length()) {
                        val s = segArray.optJSONObject(i) ?: continue
                        val startMs =
                            if (s.has("startMs")) {
                                s.optLong("startMs", 0L)
                            } else {
                                (s.optDouble("startSec", 0.0) * 1000.0).roundToLong()
                            }
                        val endMs =
                            if (s.has("endMs")) {
                                s.optLong("endMs", startMs)
                            } else {
                                (s.optDouble("endSec", 0.0) * 1000.0).roundToLong()
                            }
                        val rawSegUrl = s.optString("segmentUrl", s.optString("url", ""))
                        if (endMs <= startMs || rawSegUrl.isEmpty()) continue
                        val validatedUrl = validateSegmentUrl(rawSegUrl, bound.origin)
                        segments.add(SegmentDescriptor(startMs, endMs, validatedUrl))
                    }
                    if (segments.isNotEmpty()) {
                        return EpisodeSession(boundEpisodeId, true, segments, emptyList())
                    }
                }
            } catch (_: JSONException) {
            }
        }
        val full = parseDanmuPayload(trimmed, MAX_FULL_EPISODE_ITEMS)
        return EpisodeSession(boundEpisodeId, false, emptyList(), full)
    }

    @Throws(IOException::class)
    override fun fetchWindow(
        session: EpisodeSession,
        windowIndex: Int,
        token: CancellationToken,
    ): List<DanmuItem> {
        token.throwIfCancelled()
        require(windowIndex >= 0) { "windowIndex must be >= 0" }
        val windowStartMs = windowIndex.toLong() * WINDOW_DURATION_MS
        val windowEndMs = windowStartMs + WINDOW_DURATION_MS

        if (!session.segmented) {
            return sliceWindow(session.preloadComments, windowStartMs, windowEndMs)
        }

        val bound = decodeBoundEpisodeId(session.boundEpisodeId, originWhitelist)
        val overlapping = ArrayList<SegmentDescriptor>()
        for (seg in session.segments) {
            // Strict half-open intersection: [seg.startMs, seg.endMs) ∩ [windowStartMs, windowEndMs)
            if (seg.startMs < windowEndMs && seg.endMs > windowStartMs) {
                overlapping.add(seg)
            }
        }
        if (overlapping.isEmpty()) {
            return emptyList()
        }
        val collected = ArrayList<DanmuItem>()
        for (seg in overlapping) {
            token?.throwIfCancelled()
            val validUrl = validateSegmentUrl(seg.segmentUrl, bound.origin)
            val body = executeHttp(bound.origin, validUrl, "GET", null, token)
            val parsed = parseDanmuPayload(body, MAX_FULL_EPISODE_ITEMS)
            for (item in parsed) {
                if (item.timeMs in windowStartMs until windowEndMs) {
                    collected.add(item)
                }
            }
        }
        return sortDedupAndCap(collected, MAX_WINDOW_ITEMS)
    }

    // -------------------------------------------------------------------------
    // HTTP Transport, Rate Limiting, Optional Signature & Cancellation
    // -------------------------------------------------------------------------

    @Throws(IOException::class)
    private fun awaitDomainRateLimit(rateLimitKey: String, token: CancellationToken?) {
        if (minRequestIntervalMs <= 0L && !domainNextAllowedMs.containsKey(rateLimitKey)) return
        while (true) {
            token?.throwIfCancelled()
            val now = System.currentTimeMillis()
            val allowedAt = domainNextAllowedMs[rateLimitKey]
            val target = allowedAt ?: 0L
            if (now >= target) {
                val next = now + minRequestIntervalMs
                if (allowedAt == null) {
                    if (domainNextAllowedMs.putIfAbsent(rateLimitKey, next) == null) {
                        return
                    }
                } else if (domainNextAllowedMs.replace(rateLimitKey, allowedAt, next)) {
                    return
                }
                continue
            }
            val sleepMs = min(target - now, 50L)
            try {
                Thread.sleep(max(1L, sleepMs))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancelledException("Rate-limit wait interrupted")
            }
        }
    }

    private fun recordBackoff(rateLimitKey: String, retryAfterMs: Long) {
        val deadline = System.currentTimeMillis() + max(minRequestIntervalMs, retryAfterMs)
        while (true) {
            val prev = domainNextAllowedMs[rateLimitKey]
            if (prev == null) {
                if (domainNextAllowedMs.putIfAbsent(rateLimitKey, deadline) == null) return
            } else if (prev >= deadline) {
                return
            } else if (domainNextAllowedMs.replace(rateLimitKey, prev, deadline)) {
                return
            }
        }
    }

    @Throws(IOException::class)
    private fun executeHttp(
        originKey: String,
        urlString: String,
        initialMethod: String,
        initialJsonBody: String?,
        token: CancellationToken?,
    ): String {
        token?.throwIfCancelled()
        awaitDomainRateLimit(originKey, token)

        var currentUrlStr = urlString
        var method = initialMethod
        var jsonBody = initialJsonBody
        for (redirect in 0 until 4) {
            token?.throwIfCancelled()
            val uri =
                try {
                    URI.create(currentUrlStr)
                } catch (e: IllegalArgumentException) {
                    throw IOException("非法请求地址: $currentUrlStr", e)
                }
            val conn = URL(currentUrlStr).openConnection() as HttpURLConnection
            val cancelHook = Runnable {
                try {
                    conn.disconnect()
                } catch (_: Throwable) {
                }
            }
            token?.onCancel(cancelHook)
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.requestMethod = method
                conn.setRequestProperty(
                    "Accept",
                    "application/json, application/xml, text/xml, */*",
                )
                conn.setRequestProperty("Accept-Encoding", "gzip, deflate")
                conn.setRequestProperty("User-Agent", "Kino-Danmu/1.0")
                if (appId.isNotEmpty() && appSecret.isNotEmpty()) {
                    val ts = System.currentTimeMillis() / 1000L
                    val rawPath = uri.rawPath
                    val path = if (rawPath.isNullOrEmpty()) "/" else rawPath
                    val sig = computeOpenApiSignature(appId, ts, path, appSecret)
                    conn.setRequestProperty("X-AppId", appId)
                    conn.setRequestProperty("X-Timestamp", ts.toString())
                    conn.setRequestProperty("X-Signature", sig)
                }
                if ("POST" == method && jsonBody != null) {
                    val payloadBytes = jsonBody.toByteArray(UTF_8)
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    conn.setFixedLengthStreamingMode(payloadBytes.size)
                    conn.outputStream.use { os -> os.write(payloadBytes) }
                }
                val status = conn.responseCode
                token?.throwIfCancelled()

                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) {
                        throw IOException("弹幕重定向缺少 Location")
                    }
                    currentUrlStr = validateSegmentUrl(location.trim(), originKey)
                    if (status == 303) {
                        method = "GET"
                        jsonBody = null
                    }
                    continue
                }
                if (status == 429) {
                    val retryAfterMs = parseRetryAfterMs(conn.getHeaderField("Retry-After"))
                    recordBackoff(originKey, retryAfterMs)
                    throw HttpStatusException(429, "弹幕请求被限流 (HTTP 429)", retryAfterMs)
                }
                if (status == 410) {
                    throw HttpStatusException(410, "弹幕分片已过期 (HTTP 410)")
                }
                if (status < 200 || status >= 300) {
                    throw HttpStatusException(status, "弹幕服务返回 HTTP $status")
                }
                conn.inputStream.use { input ->
                    return readDecodedBody(input, conn.contentEncoding, token)
                }
            } catch (e: IOException) {
                if (token != null && token.isCancelled()) {
                    throw CancelledException("Danmu HTTP request cancelled")
                }
                throw e
            } finally {
                token?.removeCancelHook(cancelHook)
                conn.disconnect()
            }
        }
        throw IOException("弹幕重定向次数过多")
    }

    companion object {
        private val RX_DIGITS: Pattern = Pattern.compile("\\d+")

        const val DEFAULT_SERVER_URLS = ""
        const val MAX_SERVERS = 8
        const val DEFAULT_MAX_CONCURRENCY = 4
        const val CONNECT_TIMEOUT_MS = 5000
        const val READ_TIMEOUT_MS = 8000
        const val DEFAULT_MIN_REQUEST_INTERVAL_MS = 200L
        const val DEFAULT_RETRY_AFTER_MS = 2000L
        const val WINDOW_DURATION_MS = 30000
        const val MAX_WINDOW_ITEMS = 1500
        const val MAX_FULL_EPISODE_ITEMS = 20000
        const val MAX_PAYLOAD_BYTES = 8 * 1024 * 1024
        const val MAX_TEXT_LENGTH = 180
        const val BOUND_URI_PREFIX = "mmdanmu://v1?"

        private val UTF_8: Charset = Charsets.UTF_8

        @JvmField
        val ITEM_ORDER: Comparator<DanmuItem> =
            Comparator { a, b ->
                if (a.timeMs != b.timeMs) {
                    if (a.timeMs < b.timeMs) -1 else 1
                } else {
                    a.id.compareTo(b.id)
                }
            }

        private val MATCH_POOL: ExecutorService = createMatchPool()

        private fun createMatchPool(): ExecutorService {
            val pool =
                ThreadPoolExecutor(
                    4,
                    4,
                    20L,
                    TimeUnit.SECONDS,
                    LinkedBlockingQueue(),
                ) { r ->
                    Thread(r, "dandan-match").apply { isDaemon = true }
                }
            pool.allowCoreThreadTimeOut(true)
            return pool
        }

        private val JSON_ARRAY_KEYS = arrayOf("comments", "danmuku", "danmaku", "danmu", "data", "list")
        private val JSON_INNER_KEYS = arrayOf("comments", "danmuku", "danmaku", "danmu", "list")

        private val SEASON_EP_PAT: Pattern =
            Pattern.compile(
                "(?i)(?:(?:s|season\\s*)0*(\\d{1,2})\\s*[._\\-\\s]*(?:episode|ep|e)\\.?\\s*0*(\\d{1,4})|(?:^|[^0-9a-z])0*(\\d{1,2})x0*(\\d{1,4}))(?:$|[^0-9])",
            )
        private val SEASON_TAG_PAT: Pattern =
            Pattern.compile(
                "(?i)(?:第\\s*0*(\\d{1,2})\\s*[季部]|第\\s*([一二三四五六七八九十两兩]{1,3})\\s*[季部]|(?:season|part)\\s*0*(\\d{1,2})|(?:^|[^a-z0-9])s0*(\\d{1,2})(?:$|[^a-z0-9]))",
            )
        private val SPECIAL_PAT: Pattern =
            Pattern.compile(
                "(?i)(?:第\\s*0+\\s*[集话話回期]|(?:^|[^a-z0-9])ep?\\.?\\s*0+(?:$|[^0-9])|(?:^|[^a-z0-9])s00e?\\d*(?:$|[^a-z0-9])|(?:^|[^a-z0-9])(?:sp|ova|oad|pv|cm|op|ed|ncop|nced|extra|bonus|trailer|teaser|preview|recap|making|menu|interview)(?:[\\s._-]*\\d{0,3})(?:$|[^a-z0-9])|预告|先导|花絮|番外|特别篇|特典|总集篇|总集|幕后|彩蛋|片花|小剧场|抢先看|访谈)",
            )
        private val YEAR_4_PAT: Pattern = Pattern.compile("(?:^|[^0-9])(19[4-9]\\d|20[0-3]\\d)(?:$|[^0-9])")
        private val CN_ARABIC_EP_PAT: Pattern =
            Pattern.compile("第\\s*0*(\\d{1,4})\\s*[集话話回期篇章]")
        private val CN_NUM_EP_PAT: Pattern =
            Pattern.compile("第\\s*([一二三四五六七八九十百千零〇两兩]{1,6})\\s*[集话話回期篇章]")
        private val EXPLICIT_EP_PAT: Pattern =
            Pattern.compile("(?i)(?:^|[^a-z0-9])(?:episode|ep|e)\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9])")
        private val BRACKET_EP_PAT: Pattern =
            Pattern.compile("[\\[【(（]\\s*(?:第)?0*(\\d{1,4})(?:\\s*[集话話])?\\s*[\\]】)）]")
        private val LOOSE_EP_PAT: Pattern = Pattern.compile("(?<![0-9])0*(\\d{1,4})(?![0-9])")
        private val TECH_NOISE_PAT: Pattern =
            Pattern.compile(
                "(?i)(?:\\d{3,4}\\s*[xX×]\\s*\\d{3,4}|(?:4320|2160|1440|1080|720|576|480|360)[pi]|(?:2k|4k|8k)|hdr\\s*10\\+?|hevc\\s*10|(?:8|10|12|16|24)\\s*-?\\s*bits?|(?:24|25|30|48|50|60|120)\\s*(?:fps|帧|hz)|(?:44\\.1|48|96|192)\\s*khz|h\\.?266|h\\.?265|h\\.?264|x\\.?265|x\\.?264|av0?1|vp0?9|ddp?\\s*[257]\\.1(?:\\.\\d)?|e?ac-?[34]|7\\.1\\.4|5\\.1\\.2|7\\.1|6\\.1|5\\.1|2\\.0|1\\.0|(?:^|[^a-z0-9])(?:p[578]|dv|3d)(?:$|[^a-z0-9])|(?:19[4-9]\\d|20[0-3]\\d))",
            )

        // ---------------------------------------------------------------------
        // Zero-dependency RFC 4648 Base64 / Base64url (no padding) & SHA-256
        // ---------------------------------------------------------------------

        @JvmStatic
        fun base64UrlEncodeNoPad(input: ByteArray?): String =
            KinoDandanplayCodecAndUrlSupport.base64UrlEncodeNoPad(input)

        @JvmStatic
        fun base64Encode(input: ByteArray?): String =
            KinoDandanplayCodecAndUrlSupport.base64Encode(input)

        @JvmStatic
        @Throws(IOException::class)
        fun base64UrlDecode(encoded: String?): ByteArray =
            KinoDandanplayCodecAndUrlSupport.base64UrlDecode(encoded)

        @JvmStatic
        fun sha256(input: ByteArray?): ByteArray = KinoDandanplayCodecAndUrlSupport.sha256(input)

        @JvmStatic
        fun computeOpenApiSignature(
            appId: String?,
            timestampSec: Long,
            urlPath: String?,
            appSecret: String?,
        ): String =
            KinoDandanplayCodecAndUrlSupport.computeOpenApiSignature(
                appId,
                timestampSec,
                urlPath,
                appSecret,
            )

        // ---------------------------------------------------------------------
        // Origin Normalization, Percent Encoding & SourceBoundEpisodeId (SSRF)
        // ---------------------------------------------------------------------

        @JvmStatic
        fun parseConfiguredOrigins(multilineUrls: String?): List<String> =
            KinoDandanplayCodecAndUrlSupport.parseConfiguredOrigins(multilineUrls, MAX_SERVERS)

        @JvmStatic
        fun normalizeOriginOrNull(raw: String?): String? =
            KinoDandanplayCodecAndUrlSupport.normalizeOriginOrNull(raw)

        @JvmStatic
        fun percentEncode(value: String?): String =
            KinoDandanplayCodecAndUrlSupport.percentEncode(value)

        @JvmStatic
        @Throws(IOException::class)
        fun percentDecode(encoded: String?): String =
            KinoDandanplayCodecAndUrlSupport.percentDecode(encoded)

        @JvmStatic
        @Throws(IOException::class)
        fun encodeBoundEpisodeId(origin: String?, rawEpisodeId: String?): String {
            val normOrigin = normalizeOriginOrNull(origin)
                ?: throw IOException("无效弹幕服务地址: $origin")
            if (rawEpisodeId.isNullOrBlank()) {
                throw IOException("剧集弹幕标识不能为空")
            }
            val src = base64UrlEncodeNoPad(normOrigin.toByteArray(UTF_8))
            val ep = percentEncode(rawEpisodeId.trim())
            return "${BOUND_URI_PREFIX}src=$src&ep=$ep"
        }

        @JvmStatic
        @Throws(IOException::class)
        fun decodeBoundEpisodeId(
            boundEpisodeId: String?,
            allowedOrigins: Collection<String>?,
        ): BoundEpisode {
            if (boundEpisodeId == null || !boundEpisodeId.startsWith(BOUND_URI_PREFIX)) {
                throw IOException("非法的来源绑定弹幕标识")
            }
            val query = boundEpisodeId.substring(BOUND_URI_PREFIX.length)
            var srcParam: String? = null
            var epParam: String? = null
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val k = pair.substring(0, eq)
                val v = pair.substring(eq + 1)
                if ("src" == k) srcParam = v else if ("ep" == k) epParam = v
            }
            if (srcParam.isNullOrEmpty() || epParam.isNullOrEmpty()) {
                throw IOException("来源绑定弹幕标识缺少 src 或 ep 参数")
            }
            val decodedOrigin = String(base64UrlDecode(srcParam), UTF_8)
            val normOrigin = normalizeOriginOrNull(decodedOrigin)
                ?: throw IOException("弹幕来源地址协议非法: $decodedOrigin")
            if (allowedOrigins == null || !allowedOrigins.contains(normOrigin)) {
                throw IOException("弹幕来源地址不在用户白名单内: $normOrigin")
            }
            val rawEp = percentDecode(epParam)
            if (rawEp.trim().isEmpty()) {
                throw IOException("弹幕剧集标识为空")
            }
            return BoundEpisode(normOrigin, rawEp)
        }

        private fun matchesOriginHostPort(
            normalizedOrigin: String?,
            scheme: String,
            host: String,
            port: Int,
        ): Boolean {
            if (normalizedOrigin.isNullOrEmpty()) return false
            val o = URI.create(normalizedOrigin)
            val oScheme = o.scheme.lowercase(Locale.ROOT)
            val oHost = o.host.lowercase(Locale.ROOT)
            val oPort = effectivePort(oScheme, o.port)
            return oScheme == scheme && oHost == host && oPort == port
        }

        private fun effectivePort(scheme: String, port: Int): Int {
            if (port > 0) return port
            return if ("https".equals(scheme, ignoreCase = true)) 443 else 80
        }

        private fun errorPriority(e: IOException?): Int {
            if (e == null) return 0
            if (e is HttpStatusException) {
                val code = e.statusCode
                if (code == 401 || code == 403) return 4
                if (code == 429) return 3
                return 2
            }
            return 1
        }

        @JvmStatic
        internal fun pickBoundAnimeEpisode(
            episodes: List<Candidate>?,
            query: MatchQuery?,
        ): Candidate? {
            if (episodes.isNullOrEmpty() || query == null) return null
            if (query.isMovie) {
                for (c in episodes) {
                    if (isSpecialEpisodeTitle(c.episodeTitle)) continue
                    val candEp = extractEpisodeNum(c.episodeTitle)
                    if (candEp <= 1) return c
                }
                return null
            }
            val reqEp = effectiveRequestedEpisode(query)
            val querySpecial = isSpecialEpisodeTitle(query.episodeTitle)
            if (reqEp > 0) {
                for (c in episodes) {
                    val candSpecial = isSpecialEpisodeTitle(c.episodeTitle)
                    if (candSpecial && !querySpecial) continue
                    val candEp = extractEpisodeNum(c.episodeTitle)
                    if (candEp == reqEp) return c
                }
                return null
            }
            val reqTitleNorm = normalizeCompact(query.episodeTitle)
            if (reqTitleNorm.isNotEmpty()) {
                for (c in episodes) {
                    if (reqTitleNorm == normalizeCompact(c.episodeTitle)) return c
                }
            }
            return null
        }

        private fun sliceWindow(
            sortedComments: List<DanmuItem>?,
            windowStartMs: Long,
            windowEndMs: Long,
        ): List<DanmuItem> {
            if (sortedComments.isNullOrEmpty()) return emptyList()
            var lo = 0
            var hi = sortedComments.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sortedComments[mid].timeMs < windowStartMs) lo = mid + 1 else hi = mid
            }
            val out = ArrayList<DanmuItem>()
            var i = lo
            while (i < sortedComments.size && out.size < MAX_WINDOW_ITEMS) {
                val item = sortedComments[i]
                if (item.timeMs >= windowEndMs) break
                if (item.timeMs >= windowStartMs) {
                    out.add(item)
                }
                i++
            }
            return out
        }

        @JvmStatic
        fun parseRetryAfterMs(headerValue: String?): Long =
            KinoDandanplayCodecAndUrlSupport.parseRetryAfterMs(headerValue, DEFAULT_RETRY_AFTER_MS)

        @Throws(IOException::class)
        private fun readDecodedBody(
            rawStream: InputStream,
            contentEncoding: String?,
            token: CancellationToken?,
        ): String {
            val raw = readBounded(rawStream, MAX_PAYLOAD_BYTES, token)
            if (raw.isEmpty()) return ""
            val enc = contentEncoding?.lowercase(Locale.ROOT) ?: ""
            if (enc.contains("gzip") ||
                (raw.size >= 2 && (raw[0].toInt() and 0xFF) == 0x1F && (raw[1].toInt() and 0xFF) == 0x8B)
            ) {
                try {
                    GZIPInputStream(ByteArrayInputStream(raw)).use { gz ->
                        return String(readBounded(gz, MAX_PAYLOAD_BYTES, token), UTF_8)
                    }
                } catch (_: IOException) {
                }
            }
            if (enc.contains("deflate")) {
                for (nowrap in booleanArrayOf(true, false)) {
                    try {
                        InflaterInputStream(ByteArrayInputStream(raw), Inflater(nowrap)).use { inf ->
                            return String(readBounded(inf, MAX_PAYLOAD_BYTES, token), UTF_8)
                        }
                    } catch (_: IOException) {
                    }
                }
            }
            return String(raw, UTF_8)
        }

        @Throws(IOException::class)
        private fun readBounded(
            input: InputStream,
            maxBytes: Int,
            token: CancellationToken?,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                token?.throwIfCancelled()
                total += n
                if (total > maxBytes) {
                    throw IOException("弹幕响应体积超过 8 MB 上限")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        // ---------------------------------------------------------------------
        // Standard Danmu Payload Normalization (JSON / Simplified Array / XML)
        // ---------------------------------------------------------------------

        @JvmStatic
        @Throws(IOException::class)
        fun parseDanmuPayload(body: String?, maxItems: Int): List<DanmuItem> {
            if (body == null) return emptyList()
            if (body.length > MAX_PAYLOAD_BYTES) {
                throw IOException("弹幕内容超过 8 MB 上限")
            }
            var content = body.trim()
            if (content.startsWith("\uFEFF")) {
                content = content.substring(1).trim()
            }
            if (content.isEmpty()) return emptyList()

            val parsed = ArrayList<DanmuItem>()
            if (content.startsWith("<")) {
                parseXmlPayload(content, parsed, maxItems)
            } else {
                parseJsonPayload(content, parsed, maxItems)
            }
            return sortDedupAndCap(parsed, maxItems)
        }

        @Throws(IOException::class)
        private fun parseXmlPayload(content: String, out: MutableList<DanmuItem>, maxItems: Int) {
            val nativeXml = com.poixtig.kino.media.KinoDanmakuNativeBridge.tryParseDanmakuXmlUtf8(
                content,
                maxItems * 2,
                object : com.poixtig.kino.media.KinoDanmakuNativeBridge.CommentSink {
                    override fun onComment(timeMs: Long, mode: Int, color: Int, text: String) {
                        addNormalized(out, "", timeMs, normalizeMode(mode), color and 0xFFFFFF, text)
                    }
                },
            )
            if (nativeXml == com.poixtig.kino.media.KinoDanmakuNativeBridge.STATUS_EXTERNAL_ENTITY) {
                throw IOException("弹幕 XML 禁止包含外部实体 (DOCTYPE/ENTITY)")
            }
            if (nativeXml == com.poixtig.kino.media.KinoDanmakuNativeBridge.STATUS_OK) {
                return
            }
            val upper = content.uppercase(Locale.ROOT)
            if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) {
                throw IOException("弹幕 XML 禁止包含外部实体 (DOCTYPE/ENTITY)")
            }
            val sanitized = stripIllegalXmlChars(content)
            val limit = maxItems * 2
            try {
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(StringReader(sanitized))
                var event = parser.eventType
                var count = 0
                while (event != XmlPullParser.END_DOCUMENT && count < limit) {
                    if (event == XmlPullParser.START_TAG && "d".equals(parser.name, ignoreCase = true)) {
                        val pAttr = parser.getAttributeValue(null, "p")
                        val text = parser.nextText()
                        parseXmlElement(pAttr, text, out)
                        count++
                    }
                    event = parser.next()
                }
            } catch (pullErr: Exception) {
                val m = KinoScraperTextNormalizer.XML_DANMU_FALLBACK_PAT.matcher(sanitized)
                var count = 0
                while (m.find() && count < limit) {
                    count++
                    parseXmlElement(m.group(1), unescapeXml(m.group(2)), out)
                }
                if (count == 0 &&
                    !sanitized.contains("<i") &&
                    !sanitized.contains("<packet") &&
                    !sanitized.contains("<danmaku")
                ) {
                    throw IOException("无法解析 XML 弹幕内容", pullErr)
                }
            }
        }

        private fun parseXmlElement(pAttr: String?, rawText: String?, out: MutableList<DanmuItem>) {
            if (pAttr.isNullOrEmpty()) return
            val f0 = KinoScraperTextNormalizer.csvField(pAttr, 0)
            val f1 = KinoScraperTextNormalizer.csvField(pAttr, 1)
            val f3 = KinoScraperTextNormalizer.csvField(pAttr, 3)
            if (f0.isEmpty() || f1.isEmpty() || f3.isEmpty()) return
            try {
                val timeMs = (f0.toDouble() * 1000.0).roundToLong()
                val mode = normalizeMode(f1.toInt())
                val color = f3.toInt() and 0xFFFFFF
                val id = KinoScraperTextNormalizer.csvField(pAttr, 7)
                addNormalized(out, id, timeMs, mode, color, rawText)
            } catch (_: NumberFormatException) {
            }
        }

        @Throws(IOException::class)
        private fun parseJsonPayload(content: String, out: MutableList<DanmuItem>, maxItems: Int) {
            val nativeJson = com.poixtig.kino.media.KinoDanmakuNativeBridge.tryParseDanmakuJsonUtf8(
                content,
                maxItems * 2,
                object : com.poixtig.kino.media.KinoDanmakuNativeBridge.CommentSink {
                    override fun onComment(timeMs: Long, mode: Int, color: Int, text: String) {
                        addNormalized(out, "", timeMs, normalizeMode(mode), color and 0xFFFFFF, text)
                    }
                },
            )
            if (nativeJson == com.poixtig.kino.media.KinoDanmakuNativeBridge.STATUS_OK) {
                return
            }
            val root =
                try {
                    JSONTokener(content).nextValue()
                } catch (e: JSONException) {
                    throw IOException("无法解析 JSON 弹幕内容", e)
                }
            var list: JSONArray? = null
            if (root is JSONArray) {
                list = root
            } else if (root is JSONObject) {
                for (key in JSON_ARRAY_KEYS) {
                    list = root.optJSONArray(key)
                    if (list != null) break
                }
                if (list == null) {
                    val inner = root.optJSONObject("data")
                    if (inner != null) {
                        for (key in JSON_INNER_KEYS) {
                            list = inner.optJSONArray(key)
                            if (list != null) break
                        }
                    }
                }
            }
            if (list == null) return
            val limit = min(maxItems * 2, list.length())
            for (i in 0 until limit) {
                val entry = list.opt(i)
                if (entry is JSONArray) {
                    if (entry.length() < 4) continue
                    try {
                        val timeMs = (entry.getDouble(0) * 1000.0).roundToLong()
                        val mode = normalizeMode(entry.optInt(1, 1))
                        val color = entry.optInt(2, 0xFFFFFF) and 0xFFFFFF
                        val text = entry.optString(3, "")
                        val id = if (entry.length() > 4) stringifyId(entry.opt(4)) else ""
                        addNormalized(out, id, timeMs, mode, color, text)
                    } catch (_: Exception) {
                    }
                } else if (entry is JSONObject) {
                    try {
                        val id = stringifyId(if (entry.has("cid")) entry.opt("cid") else entry.opt("id"))
                        var timeMs: Long =
                            if (entry.has("timeMs") && !entry.isNull("timeMs")) {
                                val msVal = entry.optDouble("timeMs", Double.NaN)
                                if (msVal.isNaN()) -1L else msVal.roundToLong()
                            } else {
                                (entry.optDouble("time", entry.optDouble("t", 0.0)) * 1000.0).roundToLong()
                            }
                        var mode = normalizeMode(entry.optInt("mode", 1))
                        var color = entry.optInt("color", entry.optInt("rgbColor", 0xFFFFFF)) and 0xFFFFFF
                        val text = entry.optString("m", entry.optString("text", entry.optString("content", "")))
                        if (entry.has("p")) {
                            val pStr = entry.optString("p", "")
                            val p0 = KinoScraperTextNormalizer.csvField(pStr, 0)
                            if (p0.isNotEmpty()) {
                                timeMs = (p0.toDouble() * 1000.0).roundToLong()
                            }
                            val p1 = KinoScraperTextNormalizer.csvField(pStr, 1)
                            val p2 = KinoScraperTextNormalizer.csvField(pStr, 2)
                            if (p1.isNotEmpty() && p2.isNotEmpty()) {
                                mode = normalizeMode(p1.toInt())
                                color = p2.toInt() and 0xFFFFFF
                            } else if (p1.isNotEmpty()) {
                                mode = normalizeMode(p1.toInt())
                            }
                        }
                        addNormalized(out, id, timeMs, mode, color, text)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        private fun addNormalized(
            out: MutableList<DanmuItem>,
            rawId: String?,
            timeMs: Long,
            mode: Int,
            rgbColor: Int,
            rawText: String?,
        ) {
            if (timeMs < 0 || rawText == null) return
            val clean = sanitizeText(rawText)
            if (clean.isEmpty()) return
            val id =
                if (rawId.isNullOrBlank()) {
                    syntheticId(timeMs, mode, rgbColor, clean)
                } else {
                    rawId.trim()
                }
            out.add(DanmuItem(id, timeMs, mode, rgbColor and 0xFFFFFF, clean))
        }

        private fun sanitizeText(raw: String): String {
            val sb = StringBuilder(min(raw.length, MAX_TEXT_LENGTH))
            for (i in 0 until raw.length) {
                val ch = raw[i]
                if (ch.code < 0x20 || ch.code == 0x7F) {
                    sb.append(' ')
                } else {
                    sb.append(ch)
                }
                if (sb.length >= MAX_TEXT_LENGTH) break
            }
            val trimmed = sb.toString().trim()
            return if (trimmed.length > MAX_TEXT_LENGTH) trimmed.substring(0, MAX_TEXT_LENGTH) else trimmed
        }

        private fun syntheticId(timeMs: Long, mode: Int, color: Int, text: String): String =
            "h_${timeMs}_${mode}_${color and 0xFFFFFF}_${Integer.toHexString(text.hashCode())}"

        @JvmStatic
        fun normalizeMode(mode: Int): Int = KinoDandanplayCodecAndUrlSupport.normalizeMode(mode)

        @JvmStatic
        fun sortDedupAndCap(items: List<DanmuItem>?, maxItems: Int): List<DanmuItem> {
            if (items.isNullOrEmpty()) return emptyList()
            val sorted = ArrayList(items)
            Collections.sort(sorted, ITEM_ORDER)
            val dedup = LinkedHashMap<String, DanmuItem>()
            for (item in sorted) {
                if (!dedup.containsKey(item.id)) {
                    dedup[item.id] = item
                    if (dedup.size >= maxItems) break
                }
            }
            return ArrayList(dedup.values)
        }

        @JvmStatic
        internal fun buildCleanFileName(query: MatchQuery?): String {
            if (query == null) return ""
            val t = cleanTitle(query.title)
            if (t.isEmpty()) return ""
            if (query.isMovie) return t
            val seasonPrefix =
                if (query.seasonNumber > 1 && !containsSeasonTag(t)) {
                    " S" + if (query.seasonNumber < 10) "0${query.seasonNumber}" else "${query.seasonNumber}"
                } else {
                    ""
                }
            if (query.episodeIndex > 0) {
                val epStr = if (query.episodeIndex < 10) "0${query.episodeIndex}" else "${query.episodeIndex}"
                return "$t$seasonPrefix E$epStr"
            }
            val ep = cleanTitle(query.episodeTitle)
            if (ep.isNotEmpty() && !ep.equals(t, ignoreCase = true)) {
                return "$t$seasonPrefix $ep"
            }
            return "$t$seasonPrefix"
        }

        private fun containsSeasonTag(title: String?): Boolean =
            title != null && SEASON_TAG_PAT.matcher(title).find()

        private fun parseChineseSmallNumber(raw: String?): Int {
            if (raw.isNullOrEmpty()) return -1
            val s = raw.trim()
            if ("两" == s || "兩" == s) return 2
            var total = 0
            var cur = 0
            for (i in 0 until s.length) {
                val c = s[i]
                val d =
                    when (c) {
                        '零', '〇' -> 0
                        '一' -> 1
                        '二', '两', '兩' -> 2
                        '三' -> 3
                        '四' -> 4
                        '五' -> 5
                        '六' -> 6
                        '七' -> 7
                        '八' -> 8
                        '九' -> 9
                        '十' -> {
                            total += (if (cur == 0) 1 else cur) * 10
                            cur = 0
                            continue
                        }
                        '百' -> {
                            total += (if (cur == 0) 1 else cur) * 100
                            cur = 0
                            continue
                        }
                        '千' -> {
                            total += (if (cur == 0) 1 else cur) * 1000
                            cur = 0
                            continue
                        }
                        else -> return -1
                    }
                cur = d
            }
            total += cur
            return if (total > 0) total else -1
        }

        @JvmStatic
        internal fun isSpecialEpisodeTitle(raw: String?): Boolean =
            !raw.isNullOrBlank() && SPECIAL_PAT.matcher(raw.trim()).find()

        @JvmStatic
        internal fun extractSeasonNum(raw: String?): Int {
            if (raw.isNullOrBlank()) return -1
            val se = SEASON_EP_PAT.matcher(raw)
            if (se.find()) {
                try {
                    val v = (se.group(1) ?: se.group(3))?.toInt() ?: -1
                    return if (v > 0) v else -1
                } catch (_: NumberFormatException) {
                }
            }
            val m = SEASON_TAG_PAT.matcher(raw)
            if (m.find()) {
                val g2 = m.group(2)
                if (g2 != null) return parseChineseSmallNumber(g2)
                val g = m.group(1) ?: m.group(3) ?: m.group(4)
                if (g != null) {
                    try {
                        val v = g.toInt()
                        return if (v > 0) v else -1
                    } catch (_: NumberFormatException) {
                    }
                }
            }
            return -1
        }

        @JvmStatic
        internal fun extractEpisodeNum(raw: String?): Int {
            if (raw.isNullOrBlank()) return -1
            val trimmed = raw.trim()
            if (isSpecialEpisodeTitle(trimmed)) return -1
            val se = SEASON_EP_PAT.matcher(trimmed)
            if (se.find()) {
                try {
                    val v = (se.group(2) ?: se.group(4))?.toInt() ?: -1
                    if (v > 0) return v
                } catch (_: NumberFormatException) {
                }
            }
            val cnA = CN_ARABIC_EP_PAT.matcher(trimmed)
            if (cnA.find()) {
                try {
                    val v = cnA.group(1)?.toInt() ?: -1
                    if (v > 0) return v
                } catch (_: NumberFormatException) {
                }
            }
            val cnN = CN_NUM_EP_PAT.matcher(trimmed)
            if (cnN.find()) {
                val v = parseChineseSmallNumber(cnN.group(1))
                if (v > 0) return v
            }
            val cleaned =
                SEASON_TAG_PAT
                    .matcher(TECH_NOISE_PAT.matcher(trimmed).replaceAll(" "))
                    .replaceAll(" ")
            val exp = EXPLICIT_EP_PAT.matcher(cleaned)
            if (exp.find()) {
                try {
                    val v = exp.group(1)?.toInt() ?: -1
                    if (v > 0) return v
                } catch (_: NumberFormatException) {
                }
            }
            val br = BRACKET_EP_PAT.matcher(cleaned)
            if (br.find()) {
                try {
                    val v = br.group(1)?.toInt() ?: -1
                    if (v in 1..2000) return v
                } catch (_: NumberFormatException) {
                }
            }
            val loose = LOOSE_EP_PAT.matcher(cleaned)
            var found = -1
            var count = 0
            while (loose.find()) {
                try {
                    val v = loose.group(1)?.toInt() ?: -1
                    if (v in 1..2000) {
                        found = v
                        count++
                    }
                } catch (_: NumberFormatException) {
                }
            }
            return if (count == 1) found else -1
        }

        private fun extractServerEpisodeNum(epTitle: String?, rawEpNum: String?): Int {
            if (!rawEpNum.isNullOrEmpty()) {
                if (isSpecialEpisodeTitle(rawEpNum)) return -1
                try {
                    val v = rawEpNum.toInt()
                    if (v > 0) return v
                } catch (_: NumberFormatException) {
                    val parsed = extractEpisodeNum(rawEpNum)
                    if (parsed > 0) return parsed
                }
            }
            return extractEpisodeNum(epTitle)
        }

        private fun enrichServerEpisodeTitle(epTitle: String?, rawEpNum: String?): String {
            val title = epTitle?.trim() ?: ""
            if (rawEpNum.isNullOrBlank()) return title
            val num = rawEpNum.trim()
            if (extractEpisodeNum(title) > 0 || isSpecialEpisodeTitle(title)) {
                return title
            }
            if (RX_DIGITS.matcher(num).matches()) {
                return if (title.isEmpty()) "第${num}集" else "第${num}集 $title"
            }
            return if (title.isEmpty()) num else "$num $title"
        }

        private fun effectiveRequestedEpisode(query: MatchQuery?): Int {
            if (query == null || query.isMovie) return 0
            if (query.episodeIndex > 0) return query.episodeIndex
            return extractEpisodeNum(query.episodeTitle)
        }

        private fun effectiveRequestedSeason(query: MatchQuery?): Int {
            if (query == null || query.isMovie) return -1
            if (query.seasonNumber > 0) return query.seasonNumber
            val s = extractSeasonNum(query.episodeTitle)
            return if (s > 0) s else extractSeasonNum(query.title)
        }

        private fun normalizeCompact(raw: String?): String =
            KinoScraperTextNormalizer.normalizeCompactKey(raw)

        private fun stripSeasonCompact(raw: String?): String {
            if (raw == null) return ""
            val stripped = SEASON_TAG_PAT.matcher(cleanTitle(raw)).replaceAll(" ")
            return normalizeCompact(stripped)
        }

        private fun isMotionComic(title: String?): Boolean {
            if (title == null) return false
            val l = title.lowercase(Locale.ROOT)
            return l.contains("动态漫画") || l.contains("动态漫")
        }

        private fun isTheatricalMovieTitle(title: String?): Boolean {
            if (title == null) return false
            val l = title.lowercase(Locale.ROOT)
            return l.contains("剧场版") || l.contains("劇場版") || l.contains("电影版") || l.contains("電影版")
        }

        private fun extractYear(raw: String?): Int {
            if (raw.isNullOrBlank()) return -1
            val m = YEAR_4_PAT.matcher(raw)
            return if (m.find()) m.group(1)?.toIntOrNull() ?: -1 else -1
        }

        @JvmStatic
        internal fun isCandidateCompatible(
            query: MatchQuery?,
            candAnimeId: String?,
            candAnimeTitle: String?,
            candEpTitle: String?,
            rawEpNum: String?,
            exactMatchFlag: Boolean,
        ): Boolean {
            if (query == null) return false

            // 1. Respect bound anime ID if user/system bound a specific anime.
            var matchesBoundAnime = false
            if (query.boundAnimeId.isNotEmpty() && !candAnimeId.isNullOrEmpty()) {
                if (query.boundAnimeId != candAnimeId) return false
                matchesBoundAnime = true
            }

            // 2. Reject explicit work-form mismatch (e.g. regular anime vs motion comic).
            if (!matchesBoundAnime &&
                !candAnimeTitle.isNullOrEmpty() &&
                query.title.isNotEmpty() &&
                isMotionComic(query.title) != isMotionComic(candAnimeTitle)
            ) {
                return false
            }
            if (!matchesBoundAnime &&
                !query.isMovie &&
                !candAnimeTitle.isNullOrEmpty() &&
                isTheatricalMovieTitle(candAnimeTitle) &&
                !isTheatricalMovieTitle(query.title) &&
                !isTheatricalMovieTitle(query.episodeTitle)
            ) {
                return false
            }

            // 3. Validate season compatibility (e.g. S1 vs S2 both having E02).
            val reqSeason = effectiveRequestedSeason(query)
            if (!query.isMovie && reqSeason > 0) {
                var candSeason = extractSeasonNum(candEpTitle)
                if (candSeason <= 0) candSeason = extractSeasonNum(candAnimeTitle)
                if (candSeason > 0 && candSeason != reqSeason) return false
                if (reqSeason >= 2 && candSeason <= 0 && !matchesBoundAnime) {
                    val qBase = stripSeasonCompact(query.title)
                    val cBase = stripSeasonCompact(candAnimeTitle)
                    if (qBase.isNotEmpty() && qBase == cBase) return false
                }
            }

            // 4. Validate episode / movie / special compatibility strictly from server evidence.
            val candSpecial =
                isSpecialEpisodeTitle(candEpTitle) ||
                    (!rawEpNum.isNullOrEmpty() && isSpecialEpisodeTitle(rawEpNum))
            val candEp = if (candSpecial) -1 else extractServerEpisodeNum(candEpTitle, rawEpNum)

            if (query.isMovie) {
                return !candSpecial && candEp <= 1
            }

            val querySpecial = isSpecialEpisodeTitle(query.episodeTitle)
            val reqEp = effectiveRequestedEpisode(query)
            if (reqEp > 0) {
                if (candSpecial && !querySpecial) return false
                // Missing/unknown server episode number is NOT sufficient evidence for automatic match.
                if (candEp <= 0) return false
                return candEp == reqEp
            }

            // Unnumbered / special episode query: require explicit title or special agreement.
            if (querySpecial) {
                if (!candSpecial) return false
                val qNorm = normalizeCompact(query.episodeTitle)
                val cNorm = normalizeCompact(candEpTitle)
                return qNorm.isNotEmpty() &&
                    cNorm.isNotEmpty() &&
                    (cNorm.contains(qNorm) || qNorm.contains(cNorm))
            }
            val qNorm = normalizeCompact(query.episodeTitle)
            val cNorm = normalizeCompact(candEpTitle)
            if (qNorm.isNotEmpty() && cNorm.isNotEmpty()) {
                return cNorm == qNorm
            }
            return exactMatchFlag && !candSpecial
        }

        @JvmStatic
        internal fun scoreSearchCandidate(
            cleanQueryTitle: String?,
            querySeason: Int,
            queryEp: Int,
            candAnimeTitle: String?,
            candEpTitle: String?,
        ): Double {
            val qLower = cleanQueryTitle?.lowercase(Locale.ROOT) ?: ""
            val cLower = candAnimeTitle?.lowercase(Locale.ROOT) ?: ""
            val qMotion = isMotionComic(qLower)
            val cMotion = isMotionComic(cLower)
            var score = 0.55
            if (qMotion != cMotion) score -= 0.30
            val qNorm = normalizeCompact(qLower)
            val cNorm = normalizeCompact(cLower)
            if (qNorm.isNotEmpty() && cNorm.isNotEmpty()) {
                if (qNorm == cNorm) {
                    score += 0.25
                } else if (cNorm.contains(qNorm) || qNorm.contains(cNorm)) {
                    score += max(0.06, 0.18 - abs(cNorm.length - qNorm.length) * 0.015)
                } else {
                    score -= 0.10
                }
            }
            var candSeason = extractSeasonNum(candEpTitle)
            if (candSeason <= 0) candSeason = extractSeasonNum(candAnimeTitle)
            if (querySeason > 1 && candSeason == querySeason) {
                score += 0.12
            } else if (querySeason == 1 && (candSeason == 1 || candSeason <= 0)) {
                score += 0.05
            }
            val qYear = extractYear(cleanQueryTitle)
            val cYear = extractYear(candAnimeTitle)
            if (qYear > 0 && cYear > 0) {
                if (qYear == cYear) score += 0.12 else score -= 0.22
            }
            if (queryEp > 0 && !candEpTitle.isNullOrBlank()) {
                val candEp = extractEpisodeNum(candEpTitle)
                if (candEp == queryEp) score += 0.10 else if (candEp > 0) score -= 0.15
            }
            return max(0.05, min(0.95, score))
        }

        private fun cleanTitle(raw: String?): String =
            KinoScraperTextNormalizer.cleanDandanplayTitle(raw)

        private fun stringifyId(value: Any?): String {
            if (value == null || value === JSONObject.NULL) return ""
            return value.toString().trim()
        }

        private fun stripIllegalXmlChars(s: String): String =
            KinoDandanplayCodecAndUrlSupport.stripIllegalXmlChars(s)

        private fun unescapeXml(raw: String?): String =
            KinoDandanplayCodecAndUrlSupport.unescapeXml(raw)
    }
}
