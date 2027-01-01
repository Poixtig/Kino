// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.playback.KinoPlaybackLinePolicySupport
import com.poixtig.kino.danmu.DanmuOwnership

import android.os.Looper
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Playback stream URL resolver, loopback proxy unwrapper, probe budget, fresh-line re-resolution,
 * and CMS parser engine extracted from [PlaybackController].
 */
internal object PlaybackResolver {
    private val RX_HTML_VAR_MEDIA_URL: Pattern =
        Pattern.compile(
            "(?:const|var|let)?\\s*(?:url|main|playurl|src|vid)\\s*[:=]\\s*[\"']([^\"']+\\.(?:m3u8|mp4)(?:\\?[^\"']*)?)[\"']",
            Pattern.CASE_INSENSITIVE,
        )
    private val RX_HTML_QUOTED_MEDIA_URL: Pattern =
        Pattern.compile(
            "[\"']((?:https?:)?//[^\"']+\\.(?:m3u8|mp4)(?:\\?[^\"']*)?|/[^\"'\\s<>]+\\.(?:m3u8|mp4)(?:\\?[^\"'\\s<>]*)?)[\"']",
            Pattern.CASE_INSENSITIVE,
        )
    private val QUERY_OR_HASH_PAT: Pattern = Pattern.compile("[?#]")

    private const val LOOPBACK_PROBE_TTL_MS: Long = 8_000L
    private const val MAX_LOOPBACK_CACHE_ENTRIES: Int = 64
    private const val MAX_BACKUP_LINES: Int = 3

    private val LOOPBACK_PORT_CACHE: ConcurrentHashMap<Int, LongArray> = ConcurrentHashMap()

    @JvmStatic
    fun looksLikeNetdiskLine(s: Cms.Site?, line: Cms.Line?, url: String?): Boolean =
        KinoPlaybackLinePolicySupport.looksLikeNetdiskLine(s, line, url)

    @JvmStatic
    fun clearLoopbackPortCache() {
        LOOPBACK_PORT_CACHE.clear()
    }

    @JvmStatic
    fun markLoopbackPortUnreachable(port: Int) {
        if (port in 1..65535 && port != ProxyAddress.port) {
            if (LOOPBACK_PORT_CACHE.size >= MAX_LOOPBACK_CACHE_ENTRIES) {
                LOOPBACK_PORT_CACHE.clear()
            }
            LOOPBACK_PORT_CACHE[port] = longArrayOf(0L, System.currentTimeMillis())
        }
    }

    private fun isOnAndroidMainThread(): Boolean =
        try {
            val main = Looper.getMainLooper()
            main != null && main === Looper.myLooper()
        } catch (_: Throwable) {
            false
        }

    @JvmStatic
    fun extractExternalLoopbackPort(rawUrl: String?): Int {
        if (rawUrl.isNullOrBlank()) return -1
        return try {
            val uri = URI(ProxyAddress.sanitizePathAndQuery(rawUrl.trim()))
            if (!"http".equals(uri.scheme, ignoreCase = true)) return -1
            if (!ProxyAddress.isLoopbackHost(uri.host)) return -1
            val port = uri.port
            if (port <= 0 || port == ProxyAddress.port) -1 else port
        } catch (_: Throwable) {
            -1
        }
    }

    @JvmStatic
    fun isLoopbackPortReachable(port: Int): Boolean {
        if (port !in 1..65535) return false
        if (port == ProxyAddress.port) return true
        val now = System.currentTimeMillis()
        val cached = LOOPBACK_PORT_CACHE[port]
        if (cached != null && now - cached[1] >= 0L && now - cached[1] < LOOPBACK_PROBE_TTL_MS) {
            return cached[0] == 1L
        }
        if (isOnAndroidMainThread()) {
            return cached == null || cached[0] == 1L
        }
        var reachable = false
        val sock = Socket()
        try {
            sock.connect(InetSocketAddress("127.0.0.1", port), 120)
            reachable = true
        } catch (_: Throwable) {
            reachable = false
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
        if (LOOPBACK_PORT_CACHE.size >= MAX_LOOPBACK_CACHE_ENTRIES) {
            LOOPBACK_PORT_CACHE.clear()
        }
        LOOPBACK_PORT_CACHE[port] = longArrayOf(if (reachable) 1L else 0L, now)
        return reachable
    }

    @JvmStatic
    fun isUnreachableExternalLoopbackUrl(rawUrl: String?): Boolean {
        val port = extractExternalLoopbackPort(rawUrl)
        return port > 0 && !isLoopbackPortReachable(port)
    }

    @JvmStatic
    fun unwrapUnreachableLoopbackProxyUrl(
        rawUrl: String?,
        headersOut: MutableMap<String, String>?,
    ): String {
        val deadPort = extractExternalLoopbackPort(rawUrl)
        if (deadPort <= 0 || rawUrl == null) return ""
        try {
            val uri = URI(ProxyAddress.sanitizePathAndQuery(rawUrl.trim()))
            val rawQuery = uri.rawQuery
            val path = uri.path ?: ""
            var nestedUrl = ""
            var headerParam = ""
            var hasDoParam = false
            if (!rawQuery.isNullOrEmpty()) {
                for (pair in rawQuery.split('&')) {
                    if (pair.isEmpty()) continue
                    val eq = pair.indexOf('=')
                    val k =
                        if (eq >= 0) URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                        else URLDecoder.decode(pair, "UTF-8")
                    val v =
                        if (eq >= 0) URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                        else ""
                    val kl = k.trim().lowercase(Locale.ROOT)
                    if ("do" == kl && v.trim().isNotEmpty()) {
                        hasDoParam = true
                    } else if (("header" == kl || "headers" == kl) &&
                        v.trim().isNotEmpty() &&
                        headerParam.isEmpty()
                    ) {
                        headerParam = v.trim()
                    } else if (("url" == kl ||
                            "u" == kl ||
                            "target" == kl ||
                            "src" == kl ||
                            "link" == kl ||
                            "playurl" == kl) &&
                        v.trim().isNotEmpty() &&
                        nestedUrl.isEmpty()
                    ) {
                        var cand = v.trim()
                        if (cand.startsWith("http%3A") ||
                            cand.startsWith("https%3A") ||
                            cand.startsWith("http%3a") ||
                            cand.startsWith("https%3a")
                        ) {
                            try {
                                cand = URLDecoder.decode(cand, "UTF-8").trim()
                            } catch (_: Throwable) {
                            }
                        }
                        if (cand.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
                            cand.regionMatches(0, "https://", 0, 8, ignoreCase = true) ||
                            cand.regionMatches(0, "proxy://", 0, 8, ignoreCase = true)
                        ) {
                            nestedUrl = cand
                        }
                    }
                }
            }
            if (headerParam.isNotEmpty() && headersOut != null && headerParam.startsWith("{")) {
                try {
                    val hj = JSONObject(headerParam)
                    val it = hj.keys()
                    while (it.hasNext()) {
                        val hk = it.next()
                        val hv = hj.optString(hk, "").trim()
                        if (hv.isNotEmpty()) {
                            putHeaderIfAbsentIgnoreCase(headersOut, hk, hv)
                        }
                    }
                } catch (_: Throwable) {
                }
            }
            if (nestedUrl.isNotEmpty()) {
                val rewritten = LocalProxy.rewrite(nestedUrl)
                val nestedPort = extractExternalLoopbackPort(rewritten)
                if (nestedPort != deadPort &&
                    Cms.isMedia(rewritten) &&
                    !isUnreachableExternalLoopbackUrl(rewritten)
                ) {
                    return rewritten
                }
            }
            if (hasDoParam &&
                ProxyAddress.port > 0 &&
                ("/proxy" == path || path.startsWith("/proxy/")) &&
                !rawQuery.isNullOrEmpty()
            ) {
                val rerouted =
                    LocalProxy.rewrite("http://127.0.0.1:${ProxyAddress.port}/proxy?$rawQuery")
                if (Cms.isMedia(rerouted)) {
                    return rerouted
                }
            }
        } catch (_: Throwable) {
        }
        return ""
    }

    private fun putHeaderIfAbsentIgnoreCase(
        target: MutableMap<String, String>?,
        key: String?,
        value: String?,
    ) {
        if (target == null || key.isNullOrBlank() || value == null) return
        for (existing in target.keys) {
            if (existing.equals(key, ignoreCase = true)) return
        }
        target[key] = value
    }

    @JvmStatic
    fun ensureReachablePlayableUrl(s: Cms.Site?, ep: Cms.Episode?): Boolean {
        if (ep == null || ep.url.isNullOrBlank()) return false
        val current = ep.url.trim()
        if (!isUnreachableExternalLoopbackUrl(current)) {
            return true
        }
        val unwrapped = unwrapUnreachableLoopbackProxyUrl(current, ep.headers)
        if (unwrapped.isNotEmpty()) {
            ep.url = unwrapped
            return true
        }
        val qualities = ep.media?.optJSONArray("qualities")
        if (qualities != null && qualities.length() > 0) {
            for (i in 0 until qualities.length()) {
                val q = qualities.optJSONObject(i) ?: continue
                val qUrl = q.optString("url", "").trim()
                if (qUrl.isEmpty()) continue
                if (isUnreachableExternalLoopbackUrl(qUrl)) {
                    val extraH = LinkedHashMap<String, String>()
                    val qUnwrapped = unwrapUnreachableLoopbackProxyUrl(qUrl, extraH)
                    if (qUnwrapped.isEmpty()) continue
                    PlaybackController.applyCandidateHeaders(s, ep, q)
                    for ((ek, ev) in extraH) {
                        putHeaderIfAbsentIgnoreCase(ep.headers, ek, ev)
                    }
                    ep.url = qUnwrapped
                    try {
                        ep.media?.put("_qualityIdx", i)
                    } catch (_: Throwable) {
                    }
                    return true
                }
                val rewritten = LocalProxy.rewrite(qUrl)
                if (Cms.isMedia(rewritten) || rewritten.startsWith("magnet:?")) {
                    PlaybackController.applyCandidateHeaders(s, ep, q)
                    ep.url = rewritten
                    try {
                        ep.media?.put("_qualityIdx", i)
                    } catch (_: Throwable) {
                    }
                    return true
                }
            }
        }
        return false
    }

    @JvmStatic
    fun isQrOrAuthPromptLine(line: Cms.Line?, ep: Cms.Episode?): Boolean =
        KinoPlaybackLinePolicySupport.isQrOrAuthPromptLine(line, ep)

    @JvmStatic
    fun isGoProxyLineName(lineName: String?): Boolean =
        KinoPlaybackLinePolicySupport.isGoProxyLineName(lineName)

    @JvmStatic
    fun extractCloudDriveFamily(text: String?): String =
        KinoPlaybackLinePolicySupport.extractCloudDriveFamily(text)

    @JvmStatic
    fun shouldFreshReResolveOriginalLine(
        s: Cms.Site?,
        line: Cms.Line?,
        ep: Cms.Episode?,
        prepared: Boolean,
        currentPos: Int,
        historyFallback: WatchHistory.Entry?,
    ): Boolean {
        if (s == null || "live" == s.key || line == null || ep == null) return false
        if (ep.media != null && ep.media.optBoolean("_freshReResolve", false)) return false
        val u = ep.url?.trim() ?: ""
        val startupFailure = !prepared || currentPos <= 0
        if (!startupFailure) return false
        return !s.supported() ||
            historyFallback != null ||
            looksLikeNetdiskLine(s, line, u) ||
            ProxyAddress.isSourceProxy(u) ||
            u.contains("/proxy/")
    }

    @JvmStatic
    fun canAutoHopToLine(
        s: Cms.Site?,
        candidateLine: Cms.Line?,
        candidateEp: Cms.Episode?,
    ): Boolean = KinoPlaybackLinePolicySupport.canAutoHopToLine(s, candidateLine, candidateEp)

    /**
     * Context-aware auto-hop policy: preserves R10.2 refusal to hop onto unrelated netdisk/QR
     * backup lines, while permitting safe same-drive fallback when a GO-proxy line fails on an
     * unreachable local Go proxy port.
     */
    @JvmStatic
    fun canAutoHopToLine(
        s: Cms.Site?,
        failedLine: Cms.Line?,
        candidateLine: Cms.Line?,
        candidateEp: Cms.Episode?,
    ): Boolean =
        KinoPlaybackLinePolicySupport.canAutoHopToLine(s, failedLine, candidateLine, candidateEp)

    @JvmStatic
    fun isDeadGoProxyLine(line: Cms.Line?): Boolean {
        if (line == null || !isGoProxyLineName(line.name)) return false
        if (isOnAndroidMainThread()) return false
        return !isLoopbackPortReachable(10078)
    }

    /**
     * Tier-2 sibling auto-hop policy: used ONLY after all same-drive / direct candidates fail on
     * the current video.
     */
    @JvmStatic
    fun canAutoHopCrossDriveFallback(
        s: Cms.Site?,
        failedLine: Cms.Line?,
        candidateLine: Cms.Line?,
        candidateEp: Cms.Episode?,
    ): Boolean =
        KinoPlaybackLinePolicySupport.canAutoHopCrossDriveFallback(
            s,
            failedLine,
            candidateLine,
            candidateEp,
        )

    private fun readTriedLineNames(ep: Cms.Episode?, activeLine: Cms.Line?): MutableSet<String> {
        val tried = LinkedHashSet<String>()
        if (activeLine != null && !activeLine.name.isNullOrBlank()) {
            tried.add(activeLine.name.trim())
        }
        val arr = ep?.media?.optJSONArray("_triedLines")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val n = arr.optString(i, "").trim()
                if (n.isNotEmpty()) tried.add(n)
            }
        }
        return tried
    }

    private fun recordTriedLineNames(nextEp: Cms.Episode?, tried: Set<String>?) {
        if (nextEp?.media == null || tried.isNullOrEmpty()) return
        try {
            val arr = JSONArray()
            for (n in tried) {
                if (n.isNotBlank()) arr.put(n.trim())
            }
            nextEp.media.put("_triedLines", arr)
        } catch (_: Exception) {
        }
    }

    internal class PlayerProbeBudget {
        private val tried: MutableSet<List<String>> = HashSet()
        private var backups: Int = 0

        fun remember(site: Cms.Site, flag: String?, id: String?): Boolean {
            if (id.isNullOrBlank()) return false
            return tried.add(listOf(site.key ?: "", flag?.trim() ?: "", id.trim()))
        }

        fun hasBackup(reserveSearch: Boolean): Boolean =
            backups < MAX_BACKUP_LINES - (if (reserveSearch) 1 else 0)

        fun takeBackup(
            site: Cms.Site,
            flag: String?,
            id: String?,
            reserveSearch: Boolean,
        ): Boolean {
            if (!hasBackup(reserveSearch) || !remember(site, flag, id)) return false
            backups++
            return true
        }
    }

    @JvmStatic
    fun nextLineAfterPlaybackFailure(
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        original: Cms.Episode?,
        resolved: Cms.Episode?,
    ): PlaybackController.FreshOriginalTarget? {
        if (resolved?.media == null ||
            video == null ||
            activeLine == null ||
            !video.lines.contains(activeLine)
        ) {
            return null
        }
        val hops = resolved.media.optInt("_lineHopCount", 0)
        if (hops >= min(MAX_BACKUP_LINES, video.lines.size - 1)) return null
        val tried = readTriedLineNames(resolved, activeLine)
        val candidates = rankSiblingFallbackLines(site, activeLine, video.lines)
        for (tier in 0 until 2) {
            for (candidate in candidates) {
                if (candidate.name != null && tried.contains(candidate.name.trim())) continue
                val next = findMatchingEpisode(candidate, activeLine, original ?: resolved)
                val eligible =
                    if (tier == 0) {
                        canAutoHopToLine(site, activeLine, candidate, next)
                    } else {
                        canAutoHopCrossDriveFallback(site, activeLine, candidate, next)
                    }
                if (!eligible || next == null) continue
                if (next.media == null) next.media = JSONObject()
                MediaOptions.copyRecoveryState(resolved, next)
                try {
                    next.media.put("_lineHopCount", hops + 1)
                } catch (_: JSONException) {
                    return null
                }
                recordTriedLineNames(next, tried)
                return PlaybackController.FreshOriginalTarget(candidate, next)
            }
        }
        return null
    }

    @JvmStatic
    fun rankSiblingFallbackLines(
        s: Cms.Site?,
        failedLine: Cms.Line?,
        allLines: List<Cms.Line>?,
    ): List<Cms.Line> =
        com.poixtig.kino.core.NetdiskLineSelector.rankFallbackLines(
            s?.key,
            failedLine,
            allLines,
            object : com.poixtig.kino.core.NetdiskLineSelector.LineClassifier<Cms.Line> {
                override fun lineName(item: Cms.Line): String = item.name ?: ""

                override fun hasEpisodes(item: Cms.Line): Boolean =
                    item.episodes != null && item.episodes.isNotEmpty()

                override fun cloudDriveFamily(name: String): String = extractCloudDriveFamily(name)

                override fun isGoProxy(name: String): Boolean = isGoProxyLineName(name)

                override fun isNetdisk(item: Cms.Line): Boolean = looksLikeNetdiskLine(s, item, "")
            },
        )

    @JvmStatic
    fun searchFreshVideoOnSameSite(
        a: MainActivity?,
        s: Cms.Site?,
        title: String?,
        oldVodId: String?,
    ): Cms.Video? {
        if (a == null || s == null || !s.searchable || title.isNullOrBlank()) {
            return null
        }
        return try {
            val cleanKw = HistoryResumeMatcher.cleanSearchTitle(title)
            if (cleanKw.isEmpty()) return null
            val probe = WatchHistory.Entry()
            probe.title = title.trim()
            probe.id = oldVodId?.trim() ?: ""
            val scope = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
            val cands = TvNativeCheckClient.fetchPage(a, scope, s, cleanKw, 1).videos
            if (cands.isNullOrEmpty()) return null
            var bestDifferent: Cms.Video? = null
            var bestDiffScore = 54
            var bestAny: Cms.Video? = null
            var bestAnyScore = 54
            for (cand in cands) {
                if (cand == null) continue
                val sc = HistoryResumeMatcher.scoreTitleMatch(probe, cand)
                val sameOldId = !oldVodId.isNullOrBlank() && oldVodId.trim() == cand.id
                if (!sameOldId && sc > bestDiffScore) {
                    bestDiffScore = sc
                    bestDifferent = cand
                }
                if (sc > bestAnyScore) {
                    bestAnyScore = sc
                    bestAny = cand
                }
            }
            val picked = bestDifferent ?: bestAny ?: return null
            var loaded: Cms.Video? = null
            if (picked.lines != null && picked.lines.isNotEmpty()) {
                loaded = picked
            } else if (!picked.id.isNullOrBlank()) {
                val pid = picked.id.trim()
                val cacheKey = "${a.engineEpoch}:${s.key.length}:${s.key}$pid"
                a.detailCache.remove(cacheKey)
                SourceController.invalidateDetailDiskCache(a, s, pid)
                val rawDet = SourceController.engine(a, s, scope).detail(pid)
                val detList = Cms.listing(rawDet)
                if (detList.videos.isNotEmpty()) {
                    loaded = detList.videos[0]
                    if (loaded.id.isNullOrBlank()) {
                        loaded.id = pid
                    }
                }
            }
            if (loaded != null) {
                if (loaded.title.isNullOrBlank()) {
                    loaded.title = if (!picked.title.isNullOrEmpty()) picked.title else title.trim()
                }
                if (loaded.poster.isNullOrBlank()) {
                    loaded.poster = picked.poster
                }
            }
            loaded
        } catch (err: Throwable) {
            AppLog.w("PlaybackController", "same-site search recovery failed", err)
            null
        }
    }

    @JvmStatic
    fun resolveFallbackNonGoSameDriveTarget(
        freshVideo: Cms.Video?,
        origLine: Cms.Line?,
        origEp: Cms.Episode?,
        origLineName: String?,
        origEpName: String?,
        origEpIdx: Int,
    ): PlaybackController.FreshOriginalTarget {
        val freshLines = freshVideo?.lines
        if (freshLines.isNullOrEmpty()) {
            return PlaybackController.FreshOriginalTarget(null, null)
        }
        val failedFam = extractCloudDriveFamily(origLineName)
        if (failedFam.isEmpty()) return PlaybackController.FreshOriginalTarget(null, null)
        for (candLine in freshLines) {
            if (candLine?.episodes.isNullOrEmpty()) continue
            if (isQrOrAuthPromptLine(candLine, null)) continue
            if (isGoProxyLineName(candLine.name)) continue
            if (failedFam != extractCloudDriveFamily(candLine.name)) continue
            val sub =
                resolveFreshOriginalTarget(
                    freshVideo,
                    origLine,
                    origEp,
                    candLine.name,
                    origEpName,
                    origEpIdx,
                )
            if (sub.line != null && sub.episode != null) {
                return sub
            }
        }
        return PlaybackController.FreshOriginalTarget(null, null)
    }

    @JvmStatic
    fun triggerFreshOriginalLineReResolve(
        a: MainActivity,
        ticket: Int,
        s: Cms.Site,
        v: Cms.Video?,
        origLine: Cms.Line?,
        origEp: Cms.Episode?,
        resumePos: Int,
    ) {
        val serial = a.playbackResolveSerial
        val origLineName = origLine?.name ?: ""
        val origEpName = origEp?.name ?: ""
        val origEpIdx =
            if (origLine?.episodes != null && origEp != null) origLine.episodes.indexOf(origEp)
            else -1
        a.resumeAt = max(0, resumePos)
        a.playStatus?.text = "播放地址已失效，正在重新解析原片源…"
        val req =
            RequestScope.submit(
                PlaybackController.PLAYER_RESOLVE,
                Runnable {
                    var freshVideo: Cms.Video? = null
                    var freshLine: Cms.Line? = null
                    var freshEp: Cms.Episode? = null
                    try {
                        if (v != null && !v.id.isNullOrBlank()) {
                            val cacheKey = "${a.engineEpoch}:${s.key.length}:${s.key}${v.id}"
                            a.detailCache.remove(cacheKey)
                            SourceController.invalidateDetailDiskCache(a, s, v.id)
                            val rawDetail = a.engine(s).detail(v.id)
                            val listing = Cms.listing(rawDetail)
                            if (listing.videos.isNotEmpty()) {
                                val loadedVideo = listing.videos[0]
                                freshVideo = loadedVideo
                                if (loadedVideo.id.isNullOrEmpty()) {
                                    loadedVideo.id = v.id
                                }
                                if (loadedVideo.title.isNullOrEmpty()) {
                                    loadedVideo.title = v.title
                                }
                                if (loadedVideo.poster.isNullOrEmpty()) {
                                    loadedVideo.poster = v.poster
                                }
                                if (isGoProxyLineName(origLineName) &&
                                    !isLoopbackPortReachable(10078)
                                ) {
                                    val nonGo =
                                        resolveFallbackNonGoSameDriveTarget(
                                            loadedVideo,
                                            origLine,
                                            origEp,
                                            origLineName,
                                            origEpName,
                                            origEpIdx,
                                        )
                                    if (nonGo.line != null && nonGo.episode != null) {
                                        freshLine = nonGo.line
                                        freshEp = nonGo.episode
                                    }
                                }
                                if (freshLine == null || freshEp == null) {
                                    val matched =
                                        resolveFreshOriginalTarget(
                                            loadedVideo,
                                            origLine,
                                            origEp,
                                            origLineName,
                                            origEpName,
                                            origEpIdx,
                                        )
                                    freshLine = matched.line
                                    freshEp = matched.episode
                                }
                                if ((freshLine == null || freshEp == null) &&
                                    isGoProxyLineName(origLineName)
                                ) {
                                    val nonGo =
                                        resolveFallbackNonGoSameDriveTarget(
                                            loadedVideo,
                                            origLine,
                                            origEp,
                                            origLineName,
                                            origEpName,
                                            origEpIdx,
                                        )
                                    if (nonGo.line != null && nonGo.episode != null) {
                                        freshLine = nonGo.line
                                        freshEp = nonGo.episode
                                    }
                                }
                                if (freshLine != null &&
                                    freshEp != null &&
                                    loadedVideo.lines.isNotEmpty()
                                ) {
                                    a.detailCache.put(cacheKey, rawDetail)
                                    SourceController.updateDetailDiskCache(a, s, v.id, rawDetail)
                                }
                            }
                        }
                    } catch (err: Throwable) {
                        AppLog.w(
                            "PlaybackController",
                            "fresh detail re-resolve failed, falling back to search/player()",
                            err,
                        )
                    }
                    // If old vod_id failed, vanished, or returned the exact same expired
                    // episode URL, re-search the EXACT SAME site by title to obtain fresh
                    // vod_id & play URLs.
                    val origUrlNorm = origEp?.url?.trim() ?: ""
                    val sameStaleDirectUrl =
                        freshEp?.url != null &&
                            origUrlNorm.isNotEmpty() &&
                            origUrlNorm == freshEp.url.trim() &&
                            (s.supported() || isUnreachableExternalLoopbackUrl(origUrlNorm))
                    if ((freshVideo == null ||
                            freshLine == null ||
                            freshEp == null ||
                            sameStaleDirectUrl) &&
                        s.searchable &&
                        v != null &&
                        !v.title.isNullOrBlank()
                    ) {
                        val searchedVideo = searchFreshVideoOnSameSite(a, s, v.title, v.id)
                        if (searchedVideo?.lines != null && searchedVideo.lines.isNotEmpty()) {
                            val sMatch =
                                resolveFreshOriginalTarget(
                                    searchedVideo,
                                    origLine,
                                    origEp,
                                    origLineName,
                                    origEpName,
                                    origEpIdx,
                                )
                            var sLine = sMatch.line
                            var sEp = sMatch.episode
                            if ((sLine == null || sEp == null) && isGoProxyLineName(origLineName)) {
                                val nonGo =
                                    resolveFallbackNonGoSameDriveTarget(
                                        searchedVideo,
                                        origLine,
                                        origEp,
                                        origLineName,
                                        origEpName,
                                        origEpIdx,
                                    )
                                if (nonGo.line != null && nonGo.episode != null) {
                                    sLine = nonGo.line
                                    sEp = nonGo.episode
                                }
                            }
                            if (sLine == null || sEp == null) {
                                val synth = WatchHistory.Entry()
                                synth.title = v.title
                                synth.line = origLineName
                                synth.episode = origEpName
                                synth.index = max(0, origEpIdx)
                                val hm = HistoryResumeMatcher.matchEpisode(searchedVideo, synth)
                                if (hm?.line != null &&
                                    hm.episode != null &&
                                    !isQrOrAuthPromptLine(hm.line, hm.episode)
                                ) {
                                    val origSeason = TvSeriesScraper.extractSeasonNumber(origEpName)
                                    val candSeason =
                                        TvSeriesScraper.extractSeasonNumber(hm.episode.name)
                                    val seasonSafe =
                                        if (origSeason <= 0) candSeason <= 1
                                        else candSeason == origSeason
                                    if (seasonSafe) {
                                        sLine = hm.line
                                        sEp = hm.episode
                                    }
                                }
                            }
                            if (sLine != null && sEp != null) {
                                freshVideo = searchedVideo
                                freshLine = sLine
                                freshEp = sEp
                            }
                        }
                    }
                    val refreshedDetailReturned = freshVideo != null
                    if (refreshedDetailReturned && (freshLine == null || freshEp == null)) {
                        val msg =
                            if (freshLine == null) {
                                val missingLabel =
                                    if (origLineName.isEmpty()) "原线路" else "原线路「$origLineName」"
                                "${missingLabel}已下线或更换，已保留观看进度，请重试或手动切换其他线路"
                            } else {
                                val epLabel =
                                    if (origEpName.isEmpty()) "原剧集" else "原剧集「$origEpName」"
                                "${epLabel}未能唯一确认或已下线，已保留观看进度，请重试或手动选集"
                            }
                        a.ui.post {
                            if (ticket != a.generation ||
                                serial != a.playbackResolveSerial ||
                                a.isFinishing ||
                                a.isDestroyed
                            ) {
                                return@post
                            }
                            a.resumeAt = max(0, resumePos)
                            PlaybackController.clearPlaybackLoading(a)
                            a.playStatus?.text = msg
                            a.playerChrome?.setTerminalError(msg)
                            if (a.playbackControls != null) {
                                PlaybackController.showControls(a, true)
                            }
                        }
                        return@Runnable
                    }
                    val targetVideo = freshVideo ?: v
                    val targetLine = freshLine ?: origLine
                    val targetEp = freshEp ?: origEp
                    a.ui.post {
                        if (ticket != a.generation ||
                            serial != a.playbackResolveSerial ||
                            a.isFinishing ||
                            a.isDestroyed
                        ) {
                            return@post
                        }
                        a.resumeAt = max(0, resumePos)
                        if (targetVideo != null && targetLine != null && targetEp != null) {
                            MediaOptions.copyRecoveryState(origEp, targetEp)
                            PlaybackController.rememberEpisodeOnBackStack(a, targetLine, targetEp)
                            resolveWithinPlayRequest(a, s, targetVideo, targetLine, targetEp)
                        }
                    }
                },
            )
        a.pageRequests.add(req)
    }

    @JvmStatic
    fun resolveFreshOriginalTarget(
        freshVideo: Cms.Video?,
        @Suppress("UNUSED_PARAMETER") origLine: Cms.Line?,
        origEp: Cms.Episode?,
        origLineName: String?,
        origEpName: String?,
        origEpIdx: Int,
    ): PlaybackController.FreshOriginalTarget {
        if (freshVideo?.lines.isNullOrEmpty()) {
            return PlaybackController.FreshOriginalTarget(null, null)
        }
        val freshLines = freshVideo?.lines ?: emptyList()
        val cleanLineName = origLineName?.trim() ?: ""
        val normOrigLine = normalizeLineIdentity(cleanLineName)
        var freshLine: Cms.Line? = null
        if (cleanLineName.isNotEmpty()) {
            for (candLine in freshLines) {
                if (candLine != null &&
                    cleanLineName == candLine.name &&
                    candLine.episodes.isNotEmpty()
                ) {
                    freshLine = candLine
                    break
                }
            }
        }
        if (freshLine == null && normOrigLine.isNotEmpty()) {
            for (candLine in freshLines) {
                if (candLine != null &&
                    normOrigLine == normalizeLineIdentity(candLine.name) &&
                    candLine.episodes.isNotEmpty()
                ) {
                    freshLine = candLine
                    break
                }
            }
        }
        // NEVER fall back by old list index when origLineName vanished:
        // another line (e.g. QR/netdisk backup "优汐扫码") may now occupy the old index.
        if (freshLine == null || freshLine.episodes.isEmpty()) {
            return PlaybackController.FreshOriginalTarget(null, null)
        }
        var freshEp: Cms.Episode? = null
        val origStableId = extractStableEpisodeId(origEp)
        if (origStableId.isNotEmpty()) {
            val byId = ArrayList<Cms.Episode>()
            for (candEp in freshLine.episodes) {
                if (candEp != null && origStableId == extractStableEpisodeId(candEp)) {
                    byId.add(candEp)
                }
            }
            if (byId.size == 1) {
                freshEp = byId[0]
            }
        }
        val cleanEpName = origEpName?.trim() ?: ""
        val normOrigEp = normalizeLineIdentity(cleanEpName)
        if (freshEp == null && cleanEpName.isNotEmpty()) {
            val exactMatches = ArrayList<Cms.Episode>()
            for (candEp in freshLine.episodes) {
                if (candEp != null && cleanEpName == candEp.name) {
                    exactMatches.add(candEp)
                }
            }
            if (exactMatches.size == 1) {
                freshEp = exactMatches[0]
            }
        }
        if (freshEp == null && normOrigEp.isNotEmpty()) {
            val normMatches = ArrayList<Cms.Episode>()
            for (candEp in freshLine.episodes) {
                if (candEp != null && normOrigEp == normalizeLineIdentity(candEp.name)) {
                    normMatches.add(candEp)
                }
            }
            if (normMatches.size == 1) {
                freshEp = normMatches[0]
            }
        }
        if (freshEp == null && cleanEpName.isNotEmpty()) {
            val origSeason = TvSeriesScraper.extractSeasonNumber(cleanEpName)
            val origNum = TvSeriesScraper.extractEpisodeNumber(cleanEpName)
            val origSpecial = TvSeriesScraper.isSpecialEpisode(cleanEpName)
            if (origNum > 0) {
                val equivMatches = ArrayList<Cms.Episode>()
                for (candEp in freshLine.episodes) {
                    if (candEp == null) continue
                    val candName = candEp.name?.trim() ?: ""
                    if (TvSeriesScraper.isSpecialEpisode(candName) != origSpecial) continue
                    if (TvSeriesScraper.extractEpisodeNumber(candName) != origNum) continue
                    val candSeason = TvSeriesScraper.extractSeasonNumber(candName)
                    if (origSeason > 0) {
                        if (candSeason != origSeason) continue
                    } else {
                        if (candSeason > 1) continue
                    }
                    equivMatches.add(candEp)
                }
                if (equivMatches.size == 1) {
                    freshEp = equivMatches[0]
                }
            }
        }
        if (freshEp == null &&
            cleanEpName.isEmpty() &&
            origStableId.isEmpty() &&
            origEpIdx >= 0 &&
            origEpIdx < freshLine.episodes.size
        ) {
            freshEp = freshLine.episodes[origEpIdx]
        }
        return PlaybackController.FreshOriginalTarget(freshLine, freshEp)
    }

    @JvmStatic
    fun extractStableEpisodeId(ep: Cms.Episode?): String =
        KinoPlaybackLinePolicySupport.extractStableEpisodeId(ep)

    @JvmStatic
    fun normalizeLineIdentity(name: String?): String =
        KinoPlaybackLinePolicySupport.normalizeLineIdentity(name)

    private fun findMatchingEpisode(
        targetLine: Cms.Line?,
        fromLine: Cms.Line?,
        ep: Cms.Episode?,
    ): Cms.Episode? = TvSeriesScraper.findMatchingEpisodeAcrossLines("", targetLine, fromLine, ep, null)

    @JvmStatic
    fun beginDanmuContext(
        a: MainActivity?,
        s: Cms.Site?,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
        isSwitch: Boolean,
    ): DanmuOwnership.RequestContext {
        val siteKey = s?.key ?: ""
        val vid = v?.id ?: ""
        val lineName = line?.name ?: ""
        val epName = ep?.name ?: ""
        val epUrl = ep?.url ?: ""
        val epIdx = if (line != null && ep != null) line.episodes.indexOf(ep) else -1
        val ctx =
            DanmuOwnership.GLOBAL.beginResolve(
                siteKey,
                vid,
                lineName,
                epName,
                epUrl,
                epIdx,
                isSwitch,
            )
        if (a != null) {
            a.activeDanmuContext = ctx
        }
        return ctx
    }

    @JvmStatic
    fun ensureDanmuContext(
        a: MainActivity?,
        s: Cms.Site?,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
    ): DanmuOwnership.RequestContext {
        val siteKey = s?.key ?: ""
        val vid = v?.id ?: ""
        val lineName = line?.name ?: ""
        val epName = ep?.name ?: ""
        val epUrl = ep?.url ?: ""
        val epIdx = if (line != null && ep != null) line.episodes.indexOf(ep) else -1
        val ctx =
            DanmuOwnership.GLOBAL.ensureActiveContext(siteKey, vid, lineName, epName, epUrl, epIdx)
        if (a != null) {
            a.activeDanmuContext = ctx
        }
        return ctx
    }

    @JvmStatic
    fun prefetchDetailDualLines(
        a: MainActivity?,
        s: Cms.Site?,
        v: Cms.Video?,
        activeLine: Cms.Line?,
        activeEpisode: Cms.Episode?,
    ) {
        if (a == null || s == null || s.supported() || v?.lines == null) return
        com.poixtig.kino.core.KinoDetailWarmup.warmupPrimaryAndBestBackup(
            s.key,
            activeLine,
            v.lines,
            object : com.poixtig.kino.core.KinoDetailWarmup.WarmupCallback<Cms.Line> {
                override fun lineName(line: Cms.Line): String = line.name ?: ""

                override fun isDeadGoProxy(line: Cms.Line): Boolean = isDeadGoProxyLine(line)

                override fun warmupLine(line: Cms.Line) {
                    if (line.episodes.isNullOrEmpty()) return
                    var ep =
                        if (line === activeLine && activeEpisode != null) activeEpisode
                        else findMatchingEpisode(line, activeLine, activeEpisode)
                    if (ep == null) ep = line.episodes[0]
                    prefetchEpisode(a, s, line, ep)
                }
            },
        )
    }

    @JvmStatic
    fun prefetchEpisode(a: MainActivity?, s: Cms.Site?, line: Cms.Line?, ep: Cms.Episode?) {
        if (a == null || s == null || s.supported() || line == null || ep == null) return
        if (isDeadGoProxyLine(line)) return
        val flag = line.name ?: ""
        val id = ep.url?.trim() ?: ""
        if (id.isEmpty() || id.regionMatches(0, "push://", 0, 7, ignoreCase = true)) return
        if (Cms.isDirectStreamUrl(LocalProxy.rewrite(id))) return
        com.poixtig.kino.core.NetdiskResolveCache.prefetch(
            s.key,
            flag,
            id,
            Callable { a.engine(s).player(flag, id) },
        )
    }

    @JvmStatic
    fun resolvePlayer(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode,
    ) {
        resolvePlayer(a, s, v, line, ep, false)
    }

    @JvmStatic
    fun resolvePlayer(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode,
        quiet: Boolean,
    ) {
        if (a.playbackLoading != null && !s.supported()) return
        a.quietResolveGeneration = if (quiet) a.generation else -1
        a.playbackResolveSerial++
        MediaOptions.copyRecoveryState(null, ep)
        resolveWithinPlayRequest(a, s, v, line, ep)
    }

    @JvmStatic
    fun resolveWithinPlayRequest(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode,
    ) {
        PlaybackController.clearMismatchedHistoryMigration(a, s, v)
        if (a.miniMode) {
            a.changingMiniEpisode = true
            PlaybackController.showEpisodeDetails(a, s, v)
        }
        val switchingExisting =
            a.activeDanmuContext != null ||
                (a.activeEpisode != null && a.activeEpisode !== ep) ||
                (a.activeLine != null && a.activeLine !== line)
        val resolveDanmuCtx = beginDanmuContext(a, s, v, line, ep, switchingExisting)
        a.activeLine = line
        a.activeEpisode = ep
        if (a.resumeAt == 0) {
            val saved = PlaybackController.lookupSavedBookmark(a, s, v, line, ep)
            if (saved != null) {
                a.resumeAt = saved.resume()
            }
        }
        if (s.supported()) {
            val rewrittenEpUrl = LocalProxy.rewrite(ep.url)
            val cleanPath =
                if (rewrittenEpUrl == null) ""
                else QUERY_OR_HASH_PAT.split(rewrittenEpUrl, 2)[0].lowercase(Locale.ROOT)
            val looksLikeWebPage =
                cleanPath.endsWith(".html") ||
                    cleanPath.endsWith(".htm") ||
                    cleanPath.endsWith(".shtml") ||
                    cleanPath.contains("/share/")
            if (!Cms.isNetdiskSharePage(rewrittenEpUrl) &&
                (Cms.isDirectStreamUrl(rewrittenEpUrl) ||
                    (!s.requiresParser && Cms.isMedia(rewrittenEpUrl) && !looksLikeWebPage))
            ) {
                PlaybackController.openPlayer(a, s, v, ep)
                return
            }
            if (v?.lines != null) {
                val triedLines = readTriedLineNames(ep, line)
                for (sibling in v.lines) {
                    if (sibling == null ||
                        sibling === line ||
                        (sibling.name != null && triedLines.contains(sibling.name.trim()))
                    ) {
                        continue
                    }
                    val match = findMatchingEpisode(sibling, line, ep)
                    if (match != null && Cms.isDirectStreamUrl(LocalProxy.rewrite(match.url))) {
                        MediaOptions.copyRecoveryState(ep, match)
                        recordTriedLineNames(match, triedLines)
                        a.activeLine = sibling
                        a.activeEpisode = match
                        beginDanmuContext(a, s, v, sibling, match, true)
                        PlaybackController.rememberEpisodeOnBackStack(a, sibling, match)
                        PlaybackController.openPlayer(a, s, v, match)
                        return
                    }
                }
            }
            resolveCmsWithParser(a, s, v, ep, s.playUrl)
            return
        }
        if (a.playbackLoading != null) return
        PlaybackController.showPlaybackLoading(a, v, ep)
        PluginDialogStyler.watch(a)
        val serial = a.playbackResolveSerial
        val ticket = a.generation
        val request =
            RequestScope.submit(
                PlaybackController.PLAYER_RESOLVE,
                Runnable {
                    try {
                        var targetSite = s
                        var chosenLine = line
                        var chosenEp = ep
                        val triedSibs = readTriedLineNames(ep, line)
                        // Proactive dead-GO-proxy bypass: on 32-bit TVs where aliproxy
                        // (127.0.0.1:10078) cannot execute, GO原画 lines return local
                        // proxy URLs that immediately fail with ECONNREFUSED.
                        if (isDeadGoProxyLine(chosenLine) &&
                            v?.lines != null &&
                            v.lines.size > 1
                        ) {
                            val deadFam = extractCloudDriveFamily(chosenLine?.name)
                            for (altLine in rankSiblingFallbackLines(s, chosenLine, v.lines)) {
                                if (altLine === chosenLine || altLine.episodes.isNullOrEmpty()) {
                                    continue
                                }
                                if ((altLine.name != null && triedSibs.contains(altLine.name.trim())) ||
                                    isGoProxyLineName(altLine.name) ||
                                    deadFam != extractCloudDriveFamily(altLine.name)
                                ) {
                                    continue
                                }
                                val altEp = findMatchingEpisode(altLine, chosenLine, chosenEp)
                                if (altEp != null &&
                                    !altEp.url.isNullOrBlank() &&
                                    canAutoHopToLine(s, chosenLine, altLine, altEp)
                                ) {
                                    chosenLine = altLine
                                    chosenEp = altEp
                                    break
                                }
                            }
                        }
                        var targetFlag = chosenLine?.name ?: ""
                        var targetId = chosenEp.url ?: ""
                        if (targetId.regionMatches(0, "push://", 0, 7, ignoreCase = true)) {
                            val pushSite = PlaybackController.findPushSite(a)
                            if (pushSite != null) {
                                targetSite = pushSite
                                val pushTarget = targetId.substring(7)
                                val pushList = Cms.listing(a.engine(pushSite).detail(pushTarget))
                                if (pushList.videos.isNotEmpty() &&
                                    pushList.videos[0].lines.isNotEmpty() &&
                                    pushList.videos[0].lines[0].episodes.isNotEmpty()
                                ) {
                                    val pLine = pushList.videos[0].lines[0]
                                    targetFlag = pLine.name
                                    targetId = pLine.episodes[0].url
                                }
                            }
                        }
                        var result: JSONObject? = null
                        var resolvedCandidate: Cms.Episode? = null
                        var primaryError: Exception? = null
                        val probes = PlayerProbeBudget()
                        probes.remember(targetSite, targetFlag, targetId)
                        try {
                            val prevScope = DanmuOwnership.GLOBAL.bindThreadScope(resolveDanmuCtx)
                            try {
                                val resolveSite = targetSite
                                val resolveFlag = targetFlag
                                val resolveId = targetId
                                val resolveStartMs = System.currentTimeMillis()
                                var resolveOk = false
                                try {
                                    val rawJson =
                                        com.poixtig.kino.core.NetdiskResolveCache.resolveOrAwait(
                                            resolveSite.key,
                                            resolveFlag,
                                            resolveId,
                                            Callable {
                                                a.engine(resolveSite).player(resolveFlag, resolveId)
                                            },
                                        )
                                    val parsedRes = JSONObject(rawJson ?: "{}")
                                    result = parsedRes
                                    resolveOk = parsedRes.optString("url", "").trim().isNotEmpty()
                                } finally {
                                    com.poixtig.kino.core.NetdiskFastRace.recordResult(
                                        resolveSite.key,
                                        resolveFlag,
                                        System.currentTimeMillis() - resolveStartMs,
                                        resolveOk,
                                    )
                                }
                            } finally {
                                DanmuOwnership.GLOBAL.restoreThreadScope(prevScope)
                            }
                            resolvedCandidate = pluginEpisode(targetSite, chosenEp, result ?: JSONObject())
                            if (resolvedCandidate.url.regionMatches(0, "push://", 0, 7, ignoreCase = true)) {
                                val pushSite = PlaybackController.findPushSite(a)
                                if (pushSite != null) {
                                    val pushTarget = resolvedCandidate.url.substring(7)
                                    val pushList =
                                        Cms.listing(a.engine(pushSite).detail(pushTarget))
                                    if (pushList.videos.isNotEmpty() &&
                                        pushList.videos[0].lines.isNotEmpty() &&
                                        pushList.videos[0].lines[0].episodes.isNotEmpty()
                                    ) {
                                        val pLine = pushList.videos[0].lines[0]
                                        if (!probes.remember(
                                                pushSite,
                                                pLine.name,
                                                pLine.episodes[0].url,
                                            )
                                        ) {
                                            throw IOException("此剧集的推送播放地址无效或重复")
                                        }
                                        val pushRes: JSONObject
                                        val prevPushScope =
                                            DanmuOwnership.GLOBAL.bindThreadScope(resolveDanmuCtx)
                                        try {
                                            pushRes =
                                                JSONObject(
                                                    a.engine(pushSite)
                                                        .player(pLine.name, pLine.episodes[0].url),
                                                )
                                        } finally {
                                            DanmuOwnership.GLOBAL.restoreThreadScope(prevPushScope)
                                        }
                                        resolvedCandidate = pluginEpisode(pushSite, chosenEp, pushRes)
                                        result = pushRes
                                    }
                                }
                            }
                        } catch (e: Throwable) {
                            if (targetSite.api != null &&
                                targetSite.api.startsWith(com.poixtig.kino.emby.EmbyLibrary.PREFIX) &&
                                e is Exception
                            ) {
                                throw e
                            }
                            propagateLoginRequired(e)
                            primaryError =
                                if (e is Exception) e
                                else IOException("运行环境或扩展异常：${e.javaClass.simpleName}", e)
                        }

                        var primaryPlayable =
                            resolvedCandidate != null &&
                                !resolvedCandidate.url.isNullOrBlank() &&
                                ((result != null &&
                                    (result.optInt("parse", 0) != 0 ||
                                        result.optInt("jx", 0) != 0)) ||
                                    ((Cms.isMedia(resolvedCandidate.url.trim()) ||
                                        resolvedCandidate.url.trim().startsWith("magnet:?")) &&
                                        ensureReachablePlayableUrl(targetSite, resolvedCandidate)))
                        if (!primaryPlayable &&
                            "live" != s.key &&
                            v != null &&
                            !v.id.isNullOrBlank() &&
                            "0" != v.id.trim() &&
                            "1" != v.id.trim()
                        ) {
                            // Netdisk/CMS/Spider detail URLs may carry short-lived tokens;
                            // invalidate stale cache and do one live detail refresh first.
                            try {
                                val vidTrim = v.id.trim()
                                val dCacheKey = "${a.engineEpoch}:${s.key.length}:${s.key}$vidTrim"
                                a.detailCache.remove(dCacheKey)
                                SourceController.invalidateDetailDiskCache(a, s, vidTrim)
                                val freshList = Cms.listing(a.engine(s).detail(vidTrim))
                                if (freshList.videos.isNotEmpty()) {
                                    val freshVideo = freshList.videos[0]
                                    val curIdx = line?.episodes?.indexOf(chosenEp) ?: 0
                                    val freshTarget =
                                        resolveFreshOriginalTarget(
                                            freshVideo,
                                            line,
                                            chosenEp,
                                            line?.name ?: "",
                                            chosenEp.name ?: "",
                                            max(0, curIdx),
                                        )
                                    if (freshTarget.line != null &&
                                        freshTarget.episode != null &&
                                        probes.remember(
                                            s,
                                            freshTarget.line.name,
                                            freshTarget.episode.url,
                                        )
                                    ) {
                                        val freshCtx =
                                            beginDanmuContext(
                                                a,
                                                s,
                                                freshVideo,
                                                freshTarget.line,
                                                freshTarget.episode,
                                                true,
                                            )
                                        val prevFreshScope =
                                            DanmuOwnership.GLOBAL.bindThreadScope(freshCtx)
                                        val freshRes: JSONObject
                                        try {
                                            freshRes =
                                                JSONObject(
                                                    a.engine(s)
                                                        .player(
                                                            freshTarget.line.name,
                                                            freshTarget.episode.url,
                                                        ),
                                                )
                                        } finally {
                                            DanmuOwnership.GLOBAL.restoreThreadScope(prevFreshScope)
                                        }
                                        val freshResolved =
                                            pluginEpisode(s, freshTarget.episode, freshRes)
                                        val freshUrl = freshResolved.url?.trim() ?: ""
                                        if (freshUrl.isNotEmpty() &&
                                            ((freshRes.optInt("parse", 0) != 0 ||
                                                freshRes.optInt("jx", 0) != 0) ||
                                                ((Cms.isMedia(freshUrl) ||
                                                    freshUrl.startsWith("magnet:?")) &&
                                                    ensureReachablePlayableUrl(s, freshResolved)))
                                        ) {
                                            result = freshRes
                                            resolvedCandidate = freshResolved
                                            chosenLine = freshTarget.line
                                            chosenEp = freshTarget.episode
                                            primaryError = null
                                            primaryPlayable = true
                                        }
                                    }
                                }
                            } catch (ignored: Throwable) {
                                propagateLoginRequired(ignored)
                            }
                        }
                        val canSearch =
                            "live" != s.key && s.searchable && v != null && !v.title.isNullOrBlank()
                        if (!primaryPlayable && v?.lines != null && v.lines.size > 1) {
                            chosenLine?.name?.let { triedSibs.add(it.trim()) }
                            val rankedSibs = rankSiblingFallbackLines(s, line, v.lines)
                            var tier = 0
                            while (tier < 2 && !primaryPlayable) {
                                for (altLine in rankedSibs) {
                                    if (!probes.hasBackup(canSearch)) break
                                    if (altLine === line ||
                                        altLine === chosenLine ||
                                        altLine.episodes.isEmpty()
                                    ) {
                                        continue
                                    }
                                    val altName = altLine.name?.trim() ?: ""
                                    if (altName.isNotEmpty() && triedSibs.contains(altName)) {
                                        continue
                                    }
                                    val altEp = findMatchingEpisode(altLine, line, ep)
                                    if (altEp?.url == null) continue
                                    val allowed =
                                        if (tier == 0) {
                                            canAutoHopToLine(s, line, altLine, altEp)
                                        } else {
                                            canAutoHopCrossDriveFallback(s, line, altLine, altEp)
                                        }
                                    if (!allowed ||
                                        !probes.takeBackup(s, altLine.name, altEp.url, canSearch)
                                    ) {
                                        continue
                                    }
                                    if (altName.isNotEmpty()) triedSibs.add(altName)
                                    try {
                                        val altCtx =
                                            beginDanmuContext(a, s, v, altLine, altEp, true)
                                        val prevAltScope =
                                            DanmuOwnership.GLOBAL.bindThreadScope(altCtx)
                                        val altRes: JSONObject
                                        try {
                                            altRes =
                                                JSONObject(
                                                    a.engine(s).player(altLine.name, altEp.url),
                                                )
                                        } finally {
                                            DanmuOwnership.GLOBAL.restoreThreadScope(prevAltScope)
                                        }
                                        val altResolved = pluginEpisode(s, altEp, altRes)
                                        val altUrl = altResolved.url?.trim() ?: ""
                                        if (altUrl.isNotEmpty() &&
                                            ((altRes.optInt("parse", 0) != 0 ||
                                                altRes.optInt("jx", 0) != 0) ||
                                                ((Cms.isMedia(altUrl) ||
                                                    altUrl.startsWith("magnet:?")) &&
                                                    ensureReachablePlayableUrl(s, altResolved)))
                                        ) {
                                            result = altRes
                                            resolvedCandidate = altResolved
                                            chosenLine = altLine
                                            chosenEp = altEp
                                            primaryError = null
                                            primaryPlayable = true
                                            break
                                        }
                                    } catch (ignored: Throwable) {
                                        propagateLoginRequired(ignored)
                                    }
                                }
                                tier++
                            }
                        }
                        if (!primaryPlayable && canSearch && v != null) {
                            // Same-site search rebind: when history's saved vod_id rotated
                            // or expired on the exact same site, searching by title gets
                            // the fresh vod_id & playable URLs without leaving the site.
                            try {
                                val searchedVideo = searchFreshVideoOnSameSite(a, s, v.title, v.id)
                                if (searchedVideo?.lines != null && searchedVideo.lines.isNotEmpty()) {
                                    val curIdx =
                                        if (line != null) max(0, line.episodes.indexOf(chosenEp))
                                        else 0
                                    val origLName = line?.name ?: ""
                                    val origEName = chosenEp.name ?: ""
                                    val sTarget =
                                        resolveFreshOriginalTarget(
                                            searchedVideo,
                                            line,
                                            chosenEp,
                                            origLName,
                                            origEName,
                                            curIdx,
                                        )
                                    val tryLines = ArrayList<Cms.Line>()
                                    if (sTarget.line != null && sTarget.episode != null) {
                                        tryLines.add(sTarget.line)
                                    }
                                    for (rl in rankSiblingFallbackLines(s, line, searchedVideo.lines)) {
                                        if (!tryLines.contains(rl)) {
                                            tryLines.add(rl)
                                        }
                                    }
                                    for (candLine in tryLines) {
                                        if (!probes.hasBackup(false)) break
                                        if (candLine.episodes.isNullOrEmpty()) continue
                                        val candEp =
                                            if (candLine === sTarget.line) sTarget.episode
                                            else findMatchingEpisode(candLine, line, chosenEp)
                                        if (candEp?.url == null ||
                                            isQrOrAuthPromptLine(candLine, candEp) ||
                                            !probes.takeBackup(s, candLine.name, candEp.url, false)
                                        ) {
                                            continue
                                        }
                                        try {
                                            val sCtx =
                                                beginDanmuContext(
                                                    a,
                                                    s,
                                                    searchedVideo,
                                                    candLine,
                                                    candEp,
                                                    true,
                                                )
                                            val prevSScope =
                                                DanmuOwnership.GLOBAL.bindThreadScope(sCtx)
                                            val sRes: JSONObject
                                            try {
                                                sRes =
                                                    JSONObject(
                                                        a.engine(s)
                                                            .player(candLine.name, candEp.url),
                                                    )
                                            } finally {
                                                DanmuOwnership.GLOBAL.restoreThreadScope(prevSScope)
                                            }
                                            val sResolved = pluginEpisode(s, candEp, sRes)
                                            val sUrl = sResolved.url?.trim() ?: ""
                                            if (sUrl.isNotEmpty() &&
                                                ((sRes.optInt("parse", 0) != 0 ||
                                                    sRes.optInt("jx", 0) != 0) ||
                                                    ((Cms.isMedia(sUrl) ||
                                                        sUrl.startsWith("magnet:?")) &&
                                                        ensureReachablePlayableUrl(s, sResolved)))
                                            ) {
                                                if (!searchedVideo.id.isNullOrBlank()) {
                                                    v.id = searchedVideo.id.trim()
                                                }
                                                v.lines.clear()
                                                v.lines.addAll(searchedVideo.lines)
                                                result = sRes
                                                resolvedCandidate = sResolved
                                                chosenLine = candLine
                                                chosenEp = candEp
                                                primaryError = null
                                                primaryPlayable = true
                                                break
                                            }
                                        } catch (ignored: Throwable) {
                                            propagateLoginRequired(ignored)
                                        }
                                    }
                                }
                            } catch (ignored: Throwable) {
                                propagateLoginRequired(ignored)
                            }
                        }
                        if (primaryError != null && resolvedCandidate == null) {
                            throw primaryError
                        }
                        if (!primaryPlayable &&
                            resolvedCandidate != null &&
                            isUnreachableExternalLoopbackUrl(resolvedCandidate.url)
                        ) {
                            throw IOException("此剧集的本地播放代理未响应，请重试或切换线路")
                        }
                        val finalResult = result ?: JSONObject()
                        val resolved =
                            resolvedCandidate ?: MediaOptions.episode(targetSite, chosenEp, finalResult)
                        val finalLine = chosenLine
                        val finalEp = chosenEp
                        val switchedLine = chosenLine !== line && chosenLine != null
                        a.ui.post {
                            if (serial != a.playbackResolveSerial ||
                                ticket != a.generation ||
                                a.isFinishing ||
                                a.isDestroyed
                            ) {
                                val unused = resolved.media?.optJSONObject("embySession")
                                if (unused != null &&
                                    s.api != null &&
                                    s.api.startsWith(com.poixtig.kino.emby.EmbyLibrary.PREFIX)
                                ) {
                                    try {
                                        com.poixtig.kino.emby.EmbyAccounts.open(a, s.api)
                                            .track(unused)
                                            .stop(0)
                                    } catch (_: Exception) {
                                    }
                                }
                                return@post
                            }
                            try {
                                MediaOptions.copyRecoveryState(ep, finalEp)
                                recordTriedLineNames(finalEp, triedSibs)
                                MediaOptions.copyRecoveryState(finalEp, resolved)
                                if (switchedLine) {
                                    a.activeLine = finalLine
                                    a.activeEpisode = finalEp
                                    a.toast("当前线路响应异常，已自动切换至 ${finalLine?.name ?: "新线路"}")
                                }
                                var url = resolved.url?.trim() ?: ""
                                val sourceMessage = MediaOptions.playerMessage(finalResult)
                                val netdisk = looksLikeNetdiskLine(s, finalLine, finalEp.url)
                                val requiresLogin =
                                    netdisk && PlaybackFailure.requiresNetdiskLogin(sourceMessage)
                                if (url.isEmpty() && sourceMessage.isEmpty() && finalEp.url != null) {
                                    val fallbackEpUrl = LocalProxy.rewrite(finalEp.url.trim())
                                    if ((Cms.isMedia(fallbackEpUrl) &&
                                            !Cms.isNetdiskSharePage(fallbackEpUrl)) ||
                                        fallbackEpUrl.startsWith("magnet:?")
                                    ) {
                                        url = fallbackEpUrl
                                        resolved.url = fallbackEpUrl
                                    }
                                }
                                if (url.isNotEmpty() &&
                                    (finalResult.optInt("parse", 0) != 0 ||
                                        finalResult.optInt("jx", 0) != 0)
                                ) {
                                    val playPrefix = finalResult.optString("playUrl", s.playUrl)
                                    if (playPrefix.isNullOrEmpty() &&
                                        !a.config?.parses.isNullOrEmpty()
                                    ) {
                                        PlaybackController.clearPlaybackLoading(a)
                                        resolveCmsWithParser(a, s, v, resolved, "")
                                        return@post
                                    }
                                    PlaybackController.resolveWebPage(a, s, v, resolved, playPrefix)
                                    return@post
                                }
                                PlaybackController.clearPlaybackLoading(a)
                                if (url.isEmpty()) {
                                    a.changingMiniEpisode = false
                                    if (!requiresLogin &&
                                        PlaybackController.tryHistoryCrossSourceFailover(
                                            a,
                                            s,
                                            v,
                                            a.resumeAt,
                                            if (netdisk) "原网盘线路未返回播放地址" else "原片源未返回有效播放地址",
                                        )
                                    ) {
                                        return@post
                                    }
                                    PlaybackController.failInPlaceSwitch(
                                        a,
                                        sourceMessage.ifEmpty {
                                            PlaybackFailure.unresolvedAddress(netdisk, true)
                                        },
                                    )
                                    return@post
                                }
                                if (!Cms.isMedia(url) && !url.startsWith("magnet:?")) {
                                    a.changingMiniEpisode = false
                                    PlaybackController.failInPlaceSwitch(
                                        a,
                                        sourceMessage.ifEmpty {
                                            PlaybackFailure.unresolvedAddress(
                                                netdisk || looksLikeNetdiskLine(s, finalLine, url),
                                                false,
                                            )
                                        },
                                    )
                                    return@post
                                }
                                PlaybackController.openPlayer(a, s, v, resolved)
                            } catch (error: Throwable) {
                                AppLog.w("PlaybackController", "parse player response failed", error)
                                a.changingMiniEpisode = false
                                PlaybackController.clearPlaybackLoading(a)
                                PlaybackController.failInPlaceSwitch(a, "播放信息无法读取，请重试")
                            }
                        }
                    } catch (error: Throwable) {
                        AppLog.w("PlaybackController", "engine.player failed", error)
                        a.ui.post {
                            if (serial != a.playbackResolveSerial ||
                                ticket != a.generation ||
                                a.isFinishing ||
                                a.isDestroyed
                            ) {
                                return@post
                            }
                            a.changingMiniEpisode = false
                            PlaybackController.clearPlaybackLoading(a)
                            if (error is LoginRequired) {
                                PlaybackController.failInPlaceSwitch(a, error.message)
                                return@post
                            }
                            if (PlaybackController.tryHistoryCrossSourceFailover(
                                    a,
                                    s,
                                    v,
                                    a.resumeAt,
                                    "原片源解析失败",
                                )
                            ) {
                                return@post
                            }
                            PlaybackController.failInPlaceSwitch(a, a.message(error))
                        }
                    }
                },
            )
        a.pageRequests.add(request)
    }

    internal class LoginRequired(message: String?) : IOException(message)

    @JvmStatic
    @Throws(Exception::class)
    fun pluginEpisode(site: Cms.Site, original: Cms.Episode, response: JSONObject): Cms.Episode {
        val resolved = MediaOptions.episode(site, original, response)
        val message = MediaOptions.playerMessage(response)
        if (PlaybackFailure.requiresNetdiskLogin(message)) {
            val url = resolved.url?.trim() ?: ""
            val canResolve =
                url.isNotEmpty() &&
                    (response.optInt("parse", 0) != 0 ||
                        response.optInt("jx", 0) != 0 ||
                        MediaOptions.looksLikePlayableUrl(url) ||
                        url.regionMatches(0, "webview://", 0, 10, ignoreCase = true))
            if (!canResolve) throw LoginRequired(message)
        }
        return resolved
    }

    @Throws(LoginRequired::class)
    private fun propagateLoginRequired(error: Throwable) {
        if (error is LoginRequired) throw error
        if (PlaybackFailure.requiresNetdiskLogin(error.message)) {
            throw LoginRequired(error.message)
        }
    }

    private fun extractEmbeddedStreamUrl(baseUrl: String?, body: String?): String {
        if (body.isNullOrEmpty()) return ""
        var m = RX_HTML_VAR_MEDIA_URL.matcher(body)
        if (!m.find()) {
            m = RX_HTML_QUOTED_MEDIA_URL.matcher(body)
            if (!m.find()) return ""
        }
        val found = (m.group(1) ?: return "").trim().replace("\\/", "/")
        if (found.isEmpty()) return ""
        try {
            if (found.startsWith("//")) return "https:$found"
            if (Cms.isHttp(found)) return found
            if (baseUrl != null && Cms.isHttp(baseUrl)) {
                return URI(baseUrl).resolve(found).toString()
            }
        } catch (_: Exception) {
        }
        return ""
    }

    @JvmStatic
    fun resolveCmsWithParser(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video?,
        ep: Cms.Episode,
        preferredPrefix: String?,
    ) {
        if (a.playbackLoading != null) return
        PlaybackController.showPlaybackLoading(a, v, ep)
        PluginDialogStyler.watch(a)
        val serial = a.playbackResolveSerial
        val ticket = a.generation
        val request =
            RequestScope.submit(
                PlaybackController.PLAYER_RESOLVE,
                Runnable {
                    // 0. If ep.url is an HTML share wrapper with an embedded .m3u8/.mp4,
                    // extract it directly before falling back to external parsers.
                    if (ep.url != null && Cms.isHttp(ep.url) && !Cms.isNetdiskSharePage(ep.url)) {
                        try {
                            val html = Cms.fetch(ep.url, s.headers)
                            val embedded = extractEmbeddedStreamUrl(ep.url, html)
                            if (Cms.isDirectStreamUrl(embedded)) {
                                val directEp = Cms.Episode()
                                directEp.name = ep.name
                                directEp.url = embedded
                                MediaOptions.copyRecoveryState(ep, directEp)
                                directEp.headers.putAll(
                                    Cms.inheritedHeaders(s.api, embedded, s.headers),
                                )
                                a.ui.post {
                                    if (serial != a.playbackResolveSerial ||
                                        ticket != a.generation ||
                                        a.isFinishing ||
                                        a.isDestroyed
                                    ) {
                                        return@post
                                    }
                                    PlaybackController.clearPlaybackLoading(a)
                                    PlaybackController.openPlayer(a, s, v, directEp)
                                }
                                return@Runnable
                            }
                        } catch (_: Exception) {
                        }
                    }
                    // 1. Try preferredPrefix or JSON parsers in config.parses
                    val candidates = ArrayList<Cms.Parse>()
                    if (preferredPrefix != null && Cms.isHttp(preferredPrefix)) {
                        val direct = Cms.Parse()
                        direct.name = s.name
                        direct.url = preferredPrefix
                        direct.type = 1
                        direct.headers.putAll(s.headers)
                        candidates.add(direct)
                    }
                    val parses = a.config?.parses
                    if (parses != null) {
                        for (p in parses) {
                            if (p != null && Cms.isHttp(p.url)) candidates.add(p)
                        }
                    }
                    var webFallbackPrefix = preferredPrefix ?: ""
                    for (i in 0 until min(4, candidates.size)) {
                        if (Thread.currentThread().isInterrupted) return@Runnable
                        val p = candidates[i]
                        if (p.type == 0 && webFallbackPrefix.isEmpty()) {
                            webFallbackPrefix = p.url
                        }
                        if (p.type == 1 || p.type == 2 || p.type == 3 || i == 0) {
                            try {
                                val targetUrl = p.url + URLEncoder.encode(ep.url, "UTF-8")
                                val resp = Cms.fetch(targetUrl, p.headers)
                                if (resp != null && resp.trim().startsWith("{")) {
                                    val jo = JSONObject(resp.trim())
                                    val mediaUrl = jo.optString("url", "").trim()
                                    if (Cms.isMedia(mediaUrl) && !Cms.isNetdiskSharePage(mediaUrl)) {
                                        val resolved = MediaOptions.episode(s, ep, jo)
                                        a.ui.post {
                                            if (serial != a.playbackResolveSerial ||
                                                ticket != a.generation ||
                                                a.isFinishing ||
                                                a.isDestroyed
                                            ) {
                                                return@post
                                            }
                                            PlaybackController.clearPlaybackLoading(a)
                                            PlaybackController.openPlayer(a, s, v, resolved)
                                        }
                                        return@Runnable
                                    }
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }
                    val finalPrefix = webFallbackPrefix
                    a.ui.post {
                        if (serial != a.playbackResolveSerial ||
                            ticket != a.generation ||
                            a.isFinishing ||
                            a.isDestroyed
                        ) {
                            return@post
                        }
                        if (Cms.isHttp(finalPrefix + ep.url)) {
                            PlaybackController.resolveWebPage(a, s, v, ep, finalPrefix)
                        } else if (Cms.isMedia(ep.url) && !Cms.isNetdiskSharePage(ep.url)) {
                            PlaybackController.clearPlaybackLoading(a)
                            PlaybackController.openPlayer(a, s, v, ep)
                        } else {
                            a.changingMiniEpisode = false
                            PlaybackController.clearPlaybackLoading(a)
                            PlaybackController.failInPlaceSwitch(a, "此剧集需要外部解析，未找到可用解析接口")
                        }
                    }
                },
            )
        a.pageRequests.add(request)
    }
}
