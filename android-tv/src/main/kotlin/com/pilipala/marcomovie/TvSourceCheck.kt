// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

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
import java.util.regex.Pattern

/** Search-only decisions, scoped by the current profile and source definition. */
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
        @JvmField val evidence: String = evidence ?: ""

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
                    val parts = saved.split(":")
                    if (parts.size == 2 || parts.size == 4) {
                        try {
                            return Result(
                                State.valueOf(parts[0]),
                                parts[1].toLong(),
                                if (parts.size == 4) parts[2] else "",
                                if (parts.size == 4) parts[3] else "",
                            )
                        } catch (_: IllegalArgumentException) {
                            // A stale or incomplete result may be checked again.
                        }
                    }
                }
                return Result(State.UNTESTED, 0)
            }
        }
    }

    // This cache belongs to the activity's UI thread. A new effective config drops old keys.
    private val searchTimings = HashMap<String, SearchTiming>()
    private var timingContext: TvSearchContext? = null

    private class SearchTiming(
        val observedAtMs: Long,
        val costMs: Long,
    )

    private fun ensureTimingContext(config: Cms.Config, privateMode: Boolean, epoch: Int) {
        val ctx = timingContext
        if (ctx == null || !ctx.matches(config, privateMode, epoch)) {
            timingContext = TvSearchContext(config, privateMode, epoch)
            searchTimings.clear()
        }
    }

    fun recordSearchTiming(
        site: Cms.Site,
        outcome: SearchCoordinator.Outcome,
        latencyMs: Long,
        now: Long,
    ) {
        if (outcome == SearchCoordinator.Outcome.RESULT ||
            outcome == SearchCoordinator.Outcome.EMPTY
        ) {
            if (latencyMs > 0) searchTimings[site.key] = SearchTiming(now, latencyMs)
        } else if (outcome == SearchCoordinator.Outcome.FAILED ||
            outcome == SearchCoordinator.Outcome.TIMEOUT
        ) {
            searchTimings[site.key] = SearchTiming(now, 12_000L)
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
        ensureTimingContext(config, privateMode, epoch)
        val ordered = ArrayList(sites)
        ordered.sortWith { left, right ->
            val leftPreferred = left.key == preferredKey
            val rightPreferred = right.key == preferredKey
            if (leftPreferred != rightPreferred) {
                if (leftPreferred) -1 else 1
            } else {
                searchCost(left, now).compareTo(searchCost(right, now))
            }
        }
        return ordered
    }

    private fun searchCost(site: Cms.Site, now: Long): Long {
        val timing = searchTimings[site.key]
        return if (timing == null || now - timing.observedAtMs >= SEARCH_TIMING_TTL_MS) {
            UNKNOWN_SEARCH_COST_MS
        } else {
            timing.costMs
        }
    }

    private var config: Cms.Config? = null
    private val ids = IdentityHashMap<Cms.Site, String>()

    fun id(current: Cms.Config, site: Cms.Site): String {
        if (current !== config) {
            ids.clear()
            config = current
        }
        ids[site]?.let { return it }
        val digest = digest()
        add(digest, current.origin)
        add(digest, site.key)
        add(digest, site.type.toString())
        add(digest, site.api)
        add(digest, if (site.jar.isNullOrEmpty()) current.spider else site.jar)
        add(digest, site.ext?.toString() ?: "")
        // Header order is immaterial to source identity.
        val names = ArrayList(site.headers.keys)
        names.sort()
        for (name in names) {
            add(digest, name)
            add(digest, site.headers[name])
        }
        val value = hex(digest)
        ids[site] = value
        return value
    }

    fun included(
        current: Cms.Config,
        sites: List<Cms.Site>,
        skipped: Set<String>?,
    ): List<Cms.Site> {
        if (skipped.isNullOrEmpty()) return sites
        val kept = ArrayList<Cms.Site>(sites.size)
        for (site in sites) {
            if (!skipped.contains(id(current, site))) kept.add(site)
        }
        return kept
    }

    companion object {
        const val SKIPPED: String = "tv_search_check_skipped_v1"
        const val RESULT: String = "tv_search_check_result_v1_"
        const val PASS: String = "tv_search_check_pass_v2"
        const val TERM: String = "西游记"
        private val XML_LIST = Pattern.compile("<list\\b", Pattern.CASE_INSENSITIVE)
        private const val SEARCH_TIMING_TTL_MS: Long = 5 * 60_000L
        private const val UNKNOWN_SEARCH_COST_MS: Long = 2000L

        private fun digest(): MessageDigest =
            try {
                MessageDigest.getInstance("SHA-256")
            } catch (impossible: NoSuchAlgorithmException) {
                throw AssertionError(impossible)
            }

        private fun hex(digest: MessageDigest): String {
            val out = StringBuilder(64)
            for (b in digest.digest()) {
                val v = b.toInt()
                out.append(Character.forDigit((v and 255) ushr 4, 16))
                out.append(Character.forDigit(v and 15, 16))
            }
            return out.toString()
        }

        @JvmStatic
        fun scope(ids: Collection<String>): String {
            val sorted = ArrayList(ids)
            sorted.sort()
            val digest = digest()
            for (id in sorted) add(digest, id)
            return hex(digest)
        }

        /** For independently configured script instances, require matching non-empty search records too. */
        @JvmStatic
        fun evidence(videos: List<Cms.Video>): String {
            val digest = digest()
            var records = 0
            for (video in videos) {
                if (video == null ||
                    video.id.isNullOrEmpty() ||
                    video.id.startsWith("msearch:")
                ) {
                    continue
                }
                add(digest, video.id)
                add(digest, video.title)
                records++
            }
            return if (records == 0) "" else hex(digest)
        }

        private fun route(config: Cms.Config, site: Cms.Site, result: Result): String {
            val direct = site.supported() || HttpT4Engine.eligible(site)
            if (!direct &&
                (site.type != 3 ||
                    result.state != State.HIT ||
                    result.evidence.isEmpty() ||
                    site.api.isNullOrEmpty() ||
                    site.api.startsWith("emby://") ||
                    site.api.startsWith("alist://"))
            ) {
                return ""
            }
            val digest = digest()
            add(digest, site.type.toString())
            add(digest, site.api)
            add(
                digest,
                if (site.jar.isNullOrEmpty()) (if (direct) "" else config.spider) else site.jar,
            )
            add(digest, site.playUrl)
            add(digest, site.requiresParser.toString())
            add(digest, site.ext?.javaClass?.name ?: "")
            add(digest, site.ext?.toString() ?: "")
            val headers = ArrayList(site.headers.keys)
            headers.sort()
            for (header in headers) {
                add(digest, header)
                add(digest, site.headers[header])
            }
            if (!direct) add(digest, result.evidence)
            return hex(digest)
        }

        /** Apply only a complete fresh pass. Leave unrelated subscription decisions intact. */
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
                val result = results[site]
                if (result == null || !result.checkedIn(token)) return -1
            }
            val winners = HashMap<String, Cms.Site>()
            var duplicates = 0
            for (site in sites) {
                val result = results[site] ?: continue
                val id = ids[site] ?: continue
                if (!result.state.responsive()) {
                    skipped.add(id)
                    continue
                }
                skipped.remove(id)
                val route = route(config, site, result)
                if (route.isEmpty()) continue
                val previous = winners[route]
                if (previous == null) {
                    winners[route] = site
                    continue
                }
                val prior = results[previous] ?: continue
                val better =
                    if (result.state != prior.state) {
                        result.state == State.HIT
                    } else {
                        result.ms < prior.ms
                    }
                if (better) winners[route] = site
                val loserId = if (better) ids[previous] else id
                if (loserId != null) skipped.add(loserId)
                duplicates++
            }
            return duplicates
        }

        private fun add(digest: MessageDigest, value: String?) {
            val bytes = (value ?: "").toByteArray(StandardCharsets.UTF_8)
            var shift = 24
            while (shift >= 0) {
                digest.update((bytes.size ushr shift).toByte())
                shift -= 8
            }
            digest.update(bytes)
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
            var e = error
            while (e != null) {
                if (e is SocketTimeoutException || e is TimeoutException) return State.TIMEOUT
                if (e is SearchCoordinator.VerificationRequiredException ||
                    requiresAuth(e.message)
                ) {
                    return State.AUTH
                }
                val cause = e.cause
                if (cause === e) break
                e = cause
            }
            return State.FAILED
        }

        private fun requiresAuth(text: String?): Boolean {
            val s = text?.lowercase(Locale.ROOT) ?: ""
            return s.contains("未登录") ||
                s.contains("请登录") ||
                s.contains("先登录") ||
                s.contains("需要登录") ||
                s.contains("验证码") ||
                s.contains("登录过期") ||
                s.contains("unauthorized") ||
                s.contains("login required") ||
                s.contains("http 401")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun parse(raw: String?): List<Cms.Video> {
            val body = raw?.trim() ?: ""
            if (body.startsWith("{")) {
                val json = JSONObject(body)
                val message =
                    "${json.optString("msg")} ${json.optString("message")} ${json.optString("error")}"
                val code = json.optInt("code")
                if (code == 401 || requiresAuth(message)) {
                    throw SearchCoordinator.VerificationRequiredException()
                }
                if ((code in 400 until 600) || code < 0 || !json.optBoolean("success", true)) {
                    throw IOException("搜索接口返回错误状态")
                }
            } else if (body.startsWith("<") && !XML_LIST.matcher(body).find()) {
                throw IOException("无有效搜索列表")
            }
            if (!body.startsWith("{") && !body.startsWith("<") && requiresAuth(body)) {
                throw SearchCoordinator.VerificationRequiredException()
            }
            return Cms.listing(body).videos
        }
    }
}
