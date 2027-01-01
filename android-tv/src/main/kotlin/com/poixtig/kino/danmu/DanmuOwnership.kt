// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.danmu

import com.poixtig.kino.*

/**
 * Pure-JVM playback-scoped danmu ownership coordinator and per-episode runtime status model.
 *
 * Binds asynchronous plugin callbacks, direct URL loads, and custom danmu service sessions to
 * the exact playback resolve request (site + video + line + episode + monotonic serial) so late
 * callbacks from a previous episode, line, or exited player session can never contaminate the
 * current episode.
 */
object DanmuOwnership {

    @JvmField
    val GLOBAL: Coordinator = Coordinator()

    enum class State {
        IDLE,
        LOADING,
        LOADED,
        EMPTY_NO_MATCH,
        EMPTY_NO_COMMENTS,
        ERROR_AUTH,
        ERROR_RATE_LIMIT,
        ERROR_SERVICE,
        ERROR_NETWORK,
        ERROR_PARSE,
        DISABLED
    }

    enum class SourceKind {
        NONE,
        SOURCE_BUNDLED,
        PLUGIN_PUSH,
        LOCAL_FILE,
        CUSTOM_SERVICE
    }

    class RequestContext(
        @JvmField val requestId: Long,
        siteKey: String?,
        videoId: String?,
        lineName: String?,
        episodeName: String?,
        episodeUrl: String?,
        @JvmField val episodeIndex: Int,
        @JvmField val switchedFromPrior: Boolean,
        @JvmField val createdAtMs: Long
    ) {
        @JvmField val siteKey: String = siteKey ?: ""
        @JvmField val videoId: String = videoId ?: ""
        @JvmField val lineName: String = lineName ?: ""
        @JvmField val episodeName: String = episodeName ?: ""
        @JvmField val episodeUrl: String = episodeUrl ?: ""

        fun matches(other: RequestContext?): Boolean {
            if (other == null) return false
            return requestId == other.requestId &&
                siteKey == other.siteKey &&
                videoId == other.videoId &&
                lineName == other.lineName &&
                episodeName == other.episodeName &&
                episodeUrl == other.episodeUrl
        }

        fun matchesPlaybackTarget(
            site: String?,
            vid: String?,
            line: String?,
            epName: String?,
            epUrl: String?
        ): Boolean =
            siteKey == (site ?: "") &&
                videoId == (vid ?: "") &&
                lineName == (line ?: "") &&
                episodeName == (epName ?: "") &&
                episodeUrl == (epUrl ?: "")

        fun anonId(): String = "r$requestId-e${maxOf(0, episodeIndex)}"
    }

    class PushResolution private constructor(
        @JvmField val accepted: Boolean,
        url: String?,
        @JvmField val owner: RequestContext?,
        rejectReason: String?
    ) {
        @JvmField val url: String = url ?: ""
        @JvmField val rejectReason: String = rejectReason ?: ""

        companion object {
            @JvmStatic
            fun accept(url: String?, owner: RequestContext?): PushResolution =
                PushResolution(true, url, owner, "")

            @JvmStatic
            fun reject(reason: String?): PushResolution =
                PushResolution(false, "", null, reason)
        }
    }

    class Coordinator {
        private val threadScope = InheritableThreadLocal<RequestContext?>()
        private val lock = Any()

        private var nextRequestId = 1L
        private var activeContext: RequestContext? = null
        private var currentHasConfirmedDanmu = false
        private var pendingUrl = ""
        private var pendingOwner: RequestContext? = null
        private var pendingAtMs = 0L
        private var lastInvalidatedAtMs = 0L

        fun beginResolve(
            siteKey: String?,
            videoId: String?,
            lineName: String?,
            episodeName: String?,
            episodeUrl: String?,
            episodeIndex: Int,
            explicitSwitch: Boolean
        ): RequestContext {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                val switched = explicitSwitch ||
                    activeContext != null ||
                    (lastInvalidatedAtMs > 0L && (now - lastInvalidatedAtMs) < POST_EXIT_AMBIGUITY_WINDOW_MS)
                val id = nextRequestId++
                val ctx = RequestContext(
                    id, siteKey, videoId, lineName, episodeName, episodeUrl, episodeIndex, switched, now
                )
                activeContext = ctx
                currentHasConfirmedDanmu = false
                pendingUrl = ""
                pendingOwner = null
                pendingAtMs = 0L
                return ctx
            }
        }

        fun ensureActiveContext(
            siteKey: String?,
            videoId: String?,
            lineName: String?,
            episodeName: String?,
            episodeUrl: String?,
            episodeIndex: Int
        ): RequestContext {
            synchronized(lock) {
                val cur = activeContext
                if (cur != null &&
                    cur.matchesPlaybackTarget(siteKey, videoId, lineName, episodeName, episodeUrl)
                ) {
                    return cur
                }
            }
            return beginResolve(siteKey, videoId, lineName, episodeName, episodeUrl, episodeIndex, false)
        }

        fun invalidateForSwitch() {
            val now = System.currentTimeMillis()
            synchronized(lock) {
                nextRequestId++
                activeContext = null
                currentHasConfirmedDanmu = false
                pendingUrl = ""
                pendingOwner = null
                pendingAtMs = 0L
                lastInvalidatedAtMs = now
            }
        }

        fun clearActiveScope() {
            invalidateForSwitch()
        }

        fun activeContext(): RequestContext? = synchronized(lock) { activeContext }

        fun isCurrentOwner(owner: RequestContext?): Boolean {
            if (owner == null) return false
            synchronized(lock) {
                return activeContext?.matches(owner) == true
            }
        }

        fun markConfirmedDanmuMounted(owner: RequestContext?) {
            if (owner == null) return
            synchronized(lock) {
                if (activeContext?.matches(owner) == true) {
                    currentHasConfirmedDanmu = true
                }
            }
        }

        fun bindThreadScope(ctx: RequestContext?): RequestContext? {
            val prev = threadScope.get()
            if (ctx == null) threadScope.remove() else threadScope.set(ctx)
            return prev
        }

        fun restoreThreadScope(prev: RequestContext?) {
            if (prev == null) threadScope.remove() else threadScope.set(prev)
        }

        fun onPluginPush(rawUrl: String?): PushResolution = onPluginPush(rawUrl, null)

        fun onPluginPush(rawUrl: String?, explicitOwner: RequestContext?): PushResolution {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isEmpty()) return PushResolution.reject("empty")
            val boundOwner = explicitOwner ?: threadScope.get()
            val now = System.currentTimeMillis()
            synchronized(lock) {
                val active = activeContext ?: return PushResolution.reject("no_active_scope")
                if (boundOwner != null) {
                    if (!boundOwner.matches(active)) {
                        return PushResolution.reject("stale_bound_owner")
                    }
                    pendingUrl = trimmed
                    pendingOwner = boundOwner
                    pendingAtMs = now
                    return PushResolution.accept(trimmed, boundOwner)
                }
                if (currentHasConfirmedDanmu) {
                    return PushResolution.reject("unbound_cannot_overwrite_confirmed")
                }
                if (active.switchedFromPrior) {
                    return PushResolution.reject("ambiguous_after_switch")
                }
                pendingUrl = trimmed
                pendingOwner = active
                pendingAtMs = now
                return PushResolution.accept(trimmed, active)
            }
        }

        fun consumePending(expectedOwner: RequestContext?, maxAgeMs: Long): String {
            if (expectedOwner == null) return ""
            val now = System.currentTimeMillis()
            synchronized(lock) {
                val curPendingOwner = pendingOwner
                val curActiveContext = activeContext
                if (pendingUrl.isEmpty() ||
                    curPendingOwner == null ||
                    curActiveContext == null ||
                    !curActiveContext.matches(expectedOwner) ||
                    !curPendingOwner.matches(expectedOwner)
                ) {
                    return ""
                }
                if (pendingAtMs <= 0L || (now - pendingAtMs) > maxAgeMs) {
                    pendingUrl = ""
                    pendingOwner = null
                    pendingAtMs = 0L
                    return ""
                }
                val out = pendingUrl
                pendingUrl = ""
                pendingOwner = null
                pendingAtMs = 0L
                return out
            }
        }

        fun resetForTest() {
            threadScope.remove()
            synchronized(lock) {
                nextRequestId = 1L
                activeContext = null
                currentHasConfirmedDanmu = false
                pendingUrl = ""
                pendingOwner = null
                pendingAtMs = 0L
                lastInvalidatedAtMs = 0L
            }
        }

        companion object {
            private const val POST_EXIT_AMBIGUITY_WINDOW_MS = 30_000L
        }
    }

    class EpisodeStatus {
        @JvmField var episodeLabel = ""
        @JvmField var state = State.IDLE
        @JvmField var sourceKind = SourceKind.NONE
        @JvmField var knownCount = -1
        @JvmField var matchedLabel = ""
        @JvmField var commentId = ""
        @JvmField var httpStatus = 0
        @JvmField var retryAfterMs = 0L
        @JvmField var reasonDetail = ""
        private var lastAutoToastKey = ""

        fun reset(epLabel: String?) {
            episodeLabel = epLabel?.trim().orEmpty()
            state = State.IDLE
            sourceKind = SourceKind.NONE
            knownCount = -1
            matchedLabel = ""
            commentId = ""
            httpStatus = 0
            retryAfterMs = 0L
            reasonDetail = ""
            lastAutoToastKey = ""
        }

        fun markLoading(source: SourceKind?) {
            state = State.LOADING
            sourceKind = source ?: SourceKind.NONE
            knownCount = -1
            httpStatus = 0
            retryAfterMs = 0L
            reasonDetail = ""
        }

        fun markLoaded(source: SourceKind?, countIfKnown: Int, matched: String?, cid: String?) {
            state = State.LOADED
            sourceKind = source ?: SourceKind.NONE
            knownCount = countIfKnown
            matchedLabel = matched?.trim().orEmpty()
            commentId = cid?.trim().orEmpty()
            httpStatus = 0
            retryAfterMs = 0L
            reasonDetail = ""
        }

        fun markNoMatch() {
            state = State.EMPTY_NO_MATCH
            knownCount = -1
            matchedLabel = ""
            commentId = ""
            httpStatus = 0
            retryAfterMs = 0L
            reasonDetail = "未匹配到本集弹幕"
        }

        fun markNoComments(source: SourceKind?, matched: String?, cid: String?) {
            state = State.EMPTY_NO_COMMENTS
            sourceKind = source ?: SourceKind.NONE
            knownCount = 0
            matchedLabel = matched?.trim().orEmpty()
            commentId = cid?.trim().orEmpty()
            httpStatus = 0
            retryAfterMs = 0L
            reasonDetail = "本集暂无弹幕"
        }

        fun markFailure(source: SourceKind?, info: DanmuProvider.FailureInfo?) {
            sourceKind = source ?: sourceKind
            knownCount = -1
            if (info == null) {
                state = State.ERROR_NETWORK
                httpStatus = 0
                retryAfterMs = 0L
                reasonDetail = "加载失败"
                return
            }
            httpStatus = info.httpStatus
            retryAfterMs = info.retryAfterMs
            reasonDetail = info.shortReason
            state = when (info.kind) {
                DanmuProvider.FailureKind.AUTH -> State.ERROR_AUTH
                DanmuProvider.FailureKind.RATE_LIMIT -> State.ERROR_RATE_LIMIT
                DanmuProvider.FailureKind.SERVICE_ERROR -> State.ERROR_SERVICE
                DanmuProvider.FailureKind.NO_DATA -> State.EMPTY_NO_MATCH
                else -> State.ERROR_NETWORK
            }
        }

        fun markParseError(source: SourceKind?, detail: String?) {
            sourceKind = source ?: sourceKind
            state = State.ERROR_PARSE
            knownCount = -1
            httpStatus = 0
            retryAfterMs = 0L
            reasonDetail = detail?.trim()?.takeIf { it.isNotEmpty() } ?: "弹幕格式无法识别"
        }

        fun markDisabled() {
            state = State.DISABLED
        }

        fun isFailure(): Boolean =
            state == State.ERROR_AUTH ||
                state == State.ERROR_RATE_LIMIT ||
                state == State.ERROR_SERVICE ||
                state == State.ERROR_NETWORK ||
                state == State.ERROR_PARSE

        fun shouldEmitAutoToast(key: String?): Boolean {
            val k = "$episodeLabel|${key ?: ""}"
            if (k == lastAutoToastKey) return false
            lastAutoToastKey = k
            return true
        }

        fun sourceLabel(): String = when (sourceKind) {
            SourceKind.SOURCE_BUNDLED -> "片源自带"
            SourceKind.PLUGIN_PUSH -> "插件推送"
            SourceKind.LOCAL_FILE -> "本地文件"
            SourceKind.CUSTOM_SERVICE -> "自定义服务"
            else -> ""
        }

        fun statusHeadline(): String {
            val ep = episodeLabel.ifEmpty { "当前剧集" }
            val src = sourceLabel()
            val srcPart = if (src.isEmpty()) "" else " · $src"
            return when (state) {
                State.LOADING -> "$ep$srcPart · 正在加载弹幕…"
                State.LOADED -> {
                    val countPart = if (knownCount > 0) "已加载 $knownCount 条" else "已加载"
                    "$ep$srcPart · $countPart"
                }
                State.EMPTY_NO_MATCH -> "$ep · 尚未匹配"
                State.EMPTY_NO_COMMENTS -> "$ep$srcPart · 本集暂无弹幕"
                State.DISABLED -> "$ep · 弹幕已关闭"
                State.ERROR_AUTH,
                State.ERROR_RATE_LIMIT,
                State.ERROR_SERVICE,
                State.ERROR_NETWORK,
                State.ERROR_PARSE -> "$ep$srcPart · ${reasonDetail.ifEmpty { "加载失败" }}"
                State.IDLE -> "$ep · 未加载弹幕"
            }
        }

        /**
         * Recommended initial focus in the TV danmu panel:
         * - `"retry"` when loading failed
         * - `"correct"` when episode could not be matched
         * - `"toggle"` under normal states
         */
        fun recommendedInitialFocusAction(): String = when {
            isFailure() -> "retry"
            state == State.EMPTY_NO_MATCH -> "correct"
            else -> "toggle"
        }
    }
}
