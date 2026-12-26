// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.TimeoutException

/**
 * Tracks per-profile search health checks, site identity digests, duplicate-route elimination,
 * and rolling search latency prioritization for TV multi-source search.
 */
internal class TvSourceCheck {
    enum class State(@JvmField val label: String) {
        UNTESTED("未测"),
        HIT("有结果"),
        EMPTY("正常 · 无结果"),
        AUTH("需登录或验证"),
        TIMEOUT("超时"),
        FAILED("请求失败"),
        ENGINE_EXIT("扩展进程中断"),
        BUSY("繁忙 · 待重试");

        fun responsive(): Boolean = this == HIT || this == EMPTY

        fun failedOrTimedOut(): Boolean =
            this == TIMEOUT || this == FAILED || this == ENGINE_EXIT
    }

    class Result(
        @JvmField val state: State,
        @JvmField val ms: Long,
        @JvmField val pass: String,
        evidence: String?,
    ) {
        @JvmField val evidence: String = evidence.orEmpty()

        constructor(state: State, ms: Long) : this(state, ms, "", "")

        fun checkedIn(token: String?): Boolean =
            !token.isNullOrEmpty() &&
                pass == token &&
                state != State.UNTESTED &&
                state != State.BUSY

        fun encode(): String = "${state.name}:$ms:$pass:$evidence"

        companion object {
            @JvmStatic
            fun read(saved: String?): Result {
                if (saved != null) {
                    val parts = saved.split(':')
                    if (parts.size == 2 || parts.size == 4) {
                        try {
                            return Result(
                                state = State.valueOf(parts[0]),
                                ms = parts[1].toLong(),
                                pass = if (parts.size == 4) parts[2] else "",
                                evidence = if (parts.size == 4) parts[3] else "",
                            )
                        } catch (_: IllegalArgumentException) {
                            // Fall through to UNTESTED on malformed or legacy state values.
                        }
                    }
                }
                return Result(State.UNTESTED, 0L)
            }
        }
    }

    private data class TimingSample(val observedAtMs: Long, val costMs: Long)

    private val timingBySiteKey = HashMap<String, TimingSample>()
    private var activeTimingContext: TvSearchContext? = null
    private var cachedConfig: Cms.Config? = null
    private val siteIdCache = IdentityHashMap<Cms.Site, String>()

    fun recordSearchTiming(
        site: Cms.Site,
        outcome: SearchCoordinator.Outcome,
        latencyMs: Long,
        now: Long,
    ) {
        when (outcome) {
            SearchCoordinator.Outcome.RESULT,
            SearchCoordinator.Outcome.EMPTY,
            -> if (latencyMs > 0L) timingBySiteKey[site.key] = TimingSample(now, latencyMs)

            SearchCoordinator.Outcome.FAILED,
            SearchCoordinator.Outcome.TIMEOUT,
            -> timingBySiteKey[site.key] = TimingSample(now, PENALTY_COST_MS)

            else -> Unit
        }
    }

    fun prioritizeSearch(
        config: Cms.Config,
        privateMode: Boolean,
        epoch: Int,
        sites: List<Cms.Site>,
        preferredKey: String?,
        now: Long,
    ): List<Cms.Site> {
        val ctx = activeTimingContext
        if (ctx == null || !ctx.matches(config, privateMode, epoch)) {
            activeTimingContext = TvSearchContext(config, privateMode, epoch)
            timingBySiteKey.clear()
        }
        return sites.sortedWith { left, right ->
            val leftPref = left.key == preferredKey
            val rightPref = right.key == preferredKey
            if (leftPref != rightPref) {
                if (leftPref) -1 else 1
            } else {
                estimatedCost(left, now).compareTo(estimatedCost(right, now))
            }
        }
    }

    fun id(current: Cms.Config, site: Cms.Site): String {
        if (current !== cachedConfig) {
            siteIdCache.clear()
            cachedConfig = current
        }
        siteIdCache[site]?.let { return it }

        val md = newSha256()
        feedField(md, current.origin)
        feedField(md, site.key)
        feedField(md, site.type.toString())
        feedField(md, site.api)
        feedField(md, if (site.jar.isNullOrEmpty()) current.spider else site.jar)
        feedField(md, site.ext?.toString().orEmpty())
        for (headerName in site.headers.keys.sorted()) {
            feedField(md, headerName)
            feedField(md, site.headers[headerName])
        }
        val digestHex = toHex(md)
        siteIdCache[site] = digestHex
        return digestHex
    }

    fun included(
        current: Cms.Config,
        sites: List<Cms.Site>,
        skipped: Set<String>?,
    ): List<Cms.Site> {
        if (skipped.isNullOrEmpty()) return sites
        return sites.filter { id(current, it) !in skipped }
    }

    private fun estimatedCost(site: Cms.Site, now: Long): Long {
        val sample = timingBySiteKey[site.key] ?: return UNKNOWN_COST_MS
        return if (now - sample.observedAtMs >= TIMING_TTL_MS) UNKNOWN_COST_MS else sample.costMs
    }

    companion object {
        const val SKIPPED: String = "tv_search_check_skipped_v1"
        const val RESULT: String = "tv_search_check_result_v1_"
        const val PASS: String = "tv_search_check_pass_v2"
        const val TERM: String = "西游记"

        private const val TIMING_TTL_MS: Long = 5 * 60_000L
        private const val UNKNOWN_COST_MS: Long = 2_000L
        private const val PENALTY_COST_MS: Long = 12_000L
        private val XML_LIST_RX = Regex("<list\\b", RegexOption.IGNORE_CASE)
        private val AUTH_KEYWORDS = listOf(
            "未登录", "请登录", "先登录", "需要登录", "验证码",
            "登录过期", "unauthorized", "login required", "http 401",
        )

        @JvmStatic
        fun scope(ids: Collection<String>): String {
            val md = newSha256()
            for (item in ids.sorted()) feedField(md, item)
            return toHex(md)
        }

        @JvmStatic
        fun evidence(videos: List<Cms.Video>): String {
            val md = newSha256()
            var count = 0
            for (video in videos) {
                val vid = video.id
                if (vid.isNullOrEmpty() || vid.startsWith("msearch:")) continue
                feedField(md, vid)
                feedField(md, video.title)
                count += 1
            }
            return if (count == 0) "" else toHex(md)
        }

        @JvmStatic
        fun finishFullPass(
            config: Cms.Config,
            sites: List<Cms.Site>,
            ids: Map<Cms.Site, String>,
            results: Map<Cms.Site, Result>,
            token: String,
            skipped: MutableSet<String>,
        ): Int {
            for (site in sites) {
                val res = results[site]
                if (res == null || !res.checkedIn(token)) return -1
            }

            val bestByRoute = HashMap<String, Cms.Site>()
            var duplicateCount = 0
            for (site in sites) {
                val res = results[site] ?: continue
                val siteId = ids[site] ?: continue
                if (!res.state.responsive()) {
                    skipped.add(siteId)
                    continue
                }
                skipped.remove(siteId)

                val routeKey = computeRouteFingerprint(config, site, res)
                if (routeKey.isEmpty()) continue
                val existing = bestByRoute[routeKey]
                if (existing == null) {
                    bestByRoute[routeKey] = site
                    continue
                }
                val priorRes = results[existing] ?: continue
                val currentWins =
                    if (res.state != priorRes.state) res.state == State.HIT else res.ms < priorRes.ms
                if (currentWins) bestByRoute[routeKey] = site
                val loserId = if (currentWins) ids[existing] else siteId
                if (loserId != null) skipped.add(loserId)
                duplicateCount += 1
            }
            return duplicateCount
        }

        @JvmStatic
        fun eligible(a: MainActivity, site: Cms.Site?): Boolean =
            site != null &&
                site.searchable &&
                a.available(site) &&
                !SourceController.isDedicatedConfigSite(site) &&
                !AccountPanel.isLikelyConfigCenterSite(site)

        @JvmStatic
        fun skipped(prefs: SharedPreferences): Set<String> =
            prefs.getStringSet(SKIPPED, Collections.emptySet()) ?: Collections.emptySet()

        @JvmStatic
        fun error(error: Throwable?): State {
            var current = error
            while (current != null) {
                if (current is SocketTimeoutException || current is TimeoutException) return State.TIMEOUT
                if (current is SearchCoordinator.VerificationRequiredException ||
                    containsAuthHint(current.message)
                ) {
                    return State.AUTH
                }
                val next = current.cause
                if (next === current) break
                current = next
            }
            return State.FAILED
        }

        @JvmStatic
        @Throws(Exception::class)
        fun parse(raw: String?): List<Cms.Video> {
            val body = raw?.trim().orEmpty()
            when {
                body.startsWith('{') -> {
                    val json = JSONObject(body)
                    val combinedMsg =
                        "${json.optString("msg")} ${json.optString("message")} ${json.optString("error")}"
                    val code = json.optInt("code")
                    if (code == 401 || containsAuthHint(combinedMsg)) {
                        throw SearchCoordinator.VerificationRequiredException()
                    }
                    if (code in 400 until 600 || code < 0 || !json.optBoolean("success", true)) {
                        throw IOException("搜索接口返回错误状态")
                    }
                }
                body.startsWith('<') -> {
                    if (!XML_LIST_RX.containsMatchIn(body)) throw IOException("无有效搜索列表")
                }
                containsAuthHint(body) -> throw SearchCoordinator.VerificationRequiredException()
            }
            return Cms.listing(body).videos
        }

        private fun computeRouteFingerprint(
            config: Cms.Config,
            site: Cms.Site,
            result: Result,
        ): String {
            val isDirect = site.supported() || HttpT4Engine.eligible(site)
            if (!isDirect) {
                val api = site.api
                if (site.type != 3 ||
                    result.state != State.HIT ||
                    result.evidence.isEmpty() ||
                    api.isNullOrEmpty() ||
                    api.startsWith("emby://") ||
                    api.startsWith("alist://")
                ) {
                    return ""
                }
            }
            val md = newSha256()
            feedField(md, site.type.toString())
            feedField(md, site.api)
            feedField(md, if (site.jar.isNullOrEmpty()) (if (isDirect) "" else config.spider) else site.jar)
            feedField(md, site.playUrl)
            feedField(md, site.requiresParser.toString())
            feedField(md, site.ext?.javaClass?.name.orEmpty())
            feedField(md, site.ext?.toString().orEmpty())
            for (headerName in site.headers.keys.sorted()) {
                feedField(md, headerName)
                feedField(md, site.headers[headerName])
            }
            if (!isDirect) feedField(md, result.evidence)
            return toHex(md)
        }

        private fun containsAuthHint(text: String?): Boolean {
            if (text.isNullOrEmpty()) return false
            val lower = text.lowercase(Locale.ROOT)
            return AUTH_KEYWORDS.any { lower.contains(it) }
        }

        private fun newSha256(): MessageDigest =
            try {
                MessageDigest.getInstance("SHA-256")
            } catch (ex: NoSuchAlgorithmException) {
                throw AssertionError(ex)
            }

        private fun feedField(md: MessageDigest, value: String?) {
            val bytes = value.orEmpty().toByteArray(StandardCharsets.UTF_8)
            val len = bytes.size
            md.update((len ushr 24).toByte())
            md.update((len ushr 16).toByte())
            md.update((len ushr 8).toByte())
            md.update(len.toByte())
            md.update(bytes)
        }

        private fun toHex(md: MessageDigest): String {
            val sb = StringBuilder(64)
            for (b in md.digest()) {
                val v = b.toInt() and 0xFF
                sb.append(Character.forDigit(v ushr 4, 16))
                sb.append(Character.forDigit(v and 0x0F, 16))
            }
            return sb.toString()
        }
    }
}
