/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.os.SystemClock
import org.json.JSONObject

/**
 * Bookmark/history migration helpers, candidate header normalization, and safe player state
 * accessors extracted from [PlaybackController].
 */
object KinoPlaybackHelper {
    @JvmStatic
    fun formatTime(ms: Int): String {
        val sec = maxOf(0, ms / 1000)
        val h = sec / 3600
        val m = (sec / 60) % 60
        val s = sec % 60
        val sb = StringBuilder(8)
        if (h > 0) {
            sb.append(h).append(':')
        }
        if (m < 10) sb.append('0')
        sb.append(m).append(':')
        if (s < 10) sb.append('0')
        sb.append(s)
        return sb.toString()
    }

    @JvmStatic
    fun updateInMemoryBookmark(a: MainActivity) {
        val player = a.player ?: return
        val bm = a.playingBookmark ?: return
        if (!a.prepared) return
        try {
            val rawPos = player.getCurrentPosition()
            var position =
                if (a.playbackControls != null) {
                    a.playbackControls!!.displayPosition(rawPos)
                } else {
                    rawPos
                }
            if (a.playbackControls != null
                && a.playbackControls!!.pendingResumeMs > 0
                && position < 2000
            ) {
                position = a.playbackControls!!.pendingResumeMs
            }
            if (position < 1000 && bm.position >= 1000) {
                position = bm.position
            }
            bm.position = maxOf(0, position)
            val dur = player.getDuration()
            if (dur > 0) {
                bm.duration = dur
            }
            bm.updated = System.currentTimeMillis()
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun clearPendingHistoryMigration(a: MainActivity?) {
        if (a != null) {
            a.pendingHistoryMigration = null
        }
    }

    @JvmStatic
    fun clearMismatchedHistoryMigration(a: MainActivity?, site: Cms.Site?, video: Cms.Video?) {
        val pending = a?.pendingHistoryMigration ?: return
        val siteKey = site?.key
        val videoId = video?.id
        if (!pending.matchesTarget(siteKey, videoId)) {
            a.pendingHistoryMigration = null
        }
    }

    @JvmStatic
    fun matchesHistoryFallbackBookmark(
        a: MainActivity?,
        bm: WatchHistory.Entry?,
        failedSite: Cms.Site?,
        video: Cms.Video?,
    ): Boolean {
        if (bm == null || bm.title.isNullOrBlank()) return false
        if (failedSite == null || failedSite.key.isNullOrEmpty() || failedSite.key == "live") {
            return false
        }
        if (video == null || video.id.isNullOrEmpty()) return false
        val siteMatch =
            if (a != null) {
                TvMultiSourceStore.siteMatchesHistoryKey(a, failedSite, bm.site)
            } else {
                TvMultiSourceStore.siteMatchesHistoryKey(failedSite, bm.site)
            }
        return siteMatch && video.id == bm.id
    }

    @JvmStatic
    fun tryHistoryCrossSourceFailover(
        a: MainActivity?,
        failedSite: Cms.Site?,
        video: Cms.Video?,
        currentPositionMs: Int,
        reason: String?,
    ): Boolean {
        if (a == null
            || failedSite == null
            || failedSite.key == "live"
            || a.historyFallbackInFlight
        ) {
            return false
        }
        val bm = a.historyFallbackBookmark ?: return false
        if (!matchesHistoryFallbackBookmark(a, bm, failedSite, video)) {
            a.historyFallbackBookmark = null
            return false
        }
        if (!CatalogScreen.hasAlternativeHistorySources(a, failedSite.key)) {
            return false
        }
        val updated = WatchHistory.cloneEntry(bm) ?: return false
        if (currentPositionMs > updated.position) {
            updated.position = currentPositionMs
        }
        a.historyFallbackBookmark = null
        CatalogScreen.resumeHistoryFromAlternativeSources(
            a,
            updated,
            failedSite.key,
            reason,
            false,
        )
        return true
    }

    @JvmStatic
    fun lookupSavedBookmark(
        a: MainActivity?,
        s: Cms.Site?,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
    ): WatchHistory.Entry? {
        if (a == null
            || s == null
            || s.key == null
            || s.key == "live"
            || v == null
            || v.id == null
            || ep == null
        ) {
            return null
        }
        val epIdx = line?.episodes?.indexOf(ep) ?: -1
        var aliasCandidate: WatchHistory.Entry? = null
        for (entry in a.watchHistory()) {
            if (entry == null || v.id != entry.id) continue
            val exactSite = s.key == entry.site
            val aliasSite = !exactSite && TvMultiSourceStore.siteMatchesHistoryKey(a, s, entry.site)
            if (!exactSite && !aliasSite) continue
            val sameName = ep.name != null && ep.name == entry.episode
            val sameIndex =
                line != null
                    && line.name != null
                    && line.name == entry.line
                    && epIdx >= 0
                    && epIdx == entry.index
            if (sameName || sameIndex) {
                if (exactSite) return entry
                if (aliasCandidate == null) aliasCandidate = entry
            }
            if (exactSite) break
        }
        return aliasCandidate
    }

    @JvmStatic
    fun applyCandidateHeaders(s: Cms.Site?, ep: Cms.Episode?, qObj: JSONObject?) {
        if (ep == null || qObj == null) return
        ep.headers.clear()
        val media = ep.media
        if (s != null && s.key != "live") {
            ep.headers.putAll(s.headers)
            if (media != null) {
                var topHeader: Any? = media.opt("header")
                if (topHeader is String) {
                    try {
                        topHeader = JSONObject(topHeader)
                    } catch (_: Throwable) {
                    }
                }
                if (topHeader is JSONObject) {
                    val topKeys = topHeader.keys()
                    while (topKeys.hasNext()) {
                        val tk = topKeys.next()
                        val tv = topHeader.optString(tk, "")
                        if (tv.isNotEmpty()) ep.headers[tk] = tv
                    }
                }
                for (uaKey in arrayOf("User-Agent", "UA", "ua")) {
                    val uaVal = media.optString(uaKey, "")
                    if (uaVal.isNotEmpty()) ep.headers["User-Agent"] = uaVal
                }
                for (refKey in arrayOf("Referer", "referer")) {
                    val refVal = media.optString(refKey, "")
                    if (refVal.isNotEmpty()) ep.headers["Referer"] = refVal
                }
            }
        }
        val hs = qObj.optJSONObject("headers")
        if (hs != null) {
            val keys = hs.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = hs.optString(k, "")
                if (v.isNotEmpty()) ep.headers[k] = v
            }
        }
        if (s != null && s.key == "live") {
            s.headers.clear()
            s.headers.putAll(ep.headers)
            val url = qObj.optString("url", "")
            if (!LiveQualityPolicy.isEmbyLiveUrl(url)) {
                media?.remove("embySession")
                s.api = url
            }
        }
        if (media != null) {
            val mime = qObj.optString("mimeType", "").trim()
            val drm = qObj.optJSONObject("drm")
            try {
                if (mime.isNotEmpty()) media.put("mimeType", mime) else media.remove("mimeType")
                if (drm != null) media.put("drm", JSONObject(drm.toString())) else media.remove("drm")
            } catch (_: Exception) {
            }
        }
    }

    @JvmStatic
    fun safeReleasePlayer(mp: MoviePlayer?) {
        if (mp == null) return
        try {
            mp.release()
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun safeCurrentPosition(mp: MoviePlayer?): Int {
        if (mp == null) return 0
        return try {
            maxOf(0, mp.getCurrentPosition())
        } catch (_: Exception) {
            0
        }
    }

    @JvmStatic
    fun safeIsPlaying(mp: MoviePlayer?): Boolean {
        if (mp == null) return false
        return try {
            mp.isPlaying()
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun safePlaybackSpeed(player: MoviePlayer?): Float {
        if (player == null) return 1.0f
        return try {
            val speed = player.getSpeed()
            if (speed.isNaN() || speed.isInfinite() || speed <= 0f) 1.0f else speed
        } catch (_: Exception) {
            1.0f
        }
    }

    @JvmStatic
    fun notifyPendingHistoryMigrationSeek(a: MainActivity?, targetPosMs: Int) {
        val pending = a?.pendingHistoryMigration ?: return
        if (a.playingBookmark != null && !pending.matchesSavedBookmark(a.playingBookmark)) {
            return
        }
        pending.resetProgressBaselineForSeek(targetPosMs, safeCurrentPosition(a.player))
    }

    @JvmStatic
    fun observePendingHistoryMigration(a: MainActivity?): Boolean {
        if (a == null || a.privateMode || !a.prepared) return false
        val player = a.player ?: return false
        val bm = a.playingBookmark ?: return false
        val pending = a.pendingHistoryMigration ?: return false
        if (!pending.matchesSavedBookmark(bm)) return false
        pending.syncPlayerSeekGeneration(
            player.seekGeneration(),
            player.lastSeekTargetMs(),
            player.lastSeekPrePosMs(),
        )
        val seekTargetMs =
            maxOf(
                maxOf(0, bm.position),
                if (a.playbackControls != null) maxOf(0, a.playbackControls!!.pendingResumeMs) else 0,
            )
        return pending.observePlaybackProgress(
            a.foreground,
            a.playing,
            safeIsPlaying(player),
            safeCurrentPosition(player),
            seekTargetMs,
            player.supportsSeekConfirmation(),
            player.isSeekInFlight(),
            safePlaybackSpeed(player),
            SystemClock.elapsedRealtime(),
        )
    }

    @JvmStatic
    fun tryCommitPendingHistoryMigration(a: MainActivity?, completedInForeground: Boolean): Boolean {
        if (a == null) return false
        val pending = a.pendingHistoryMigration ?: return false
        if (a.privateMode) {
            a.pendingHistoryMigration = null
            return false
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return false
        if (!pending.matchesSavedBookmark(a.playingBookmark)) {
            a.pendingHistoryMigration = null
            return false
        }
        if (completedInForeground) {
            pending.markCompletedInForeground(a.foreground, a.playing)
        }
        observePendingHistoryMigration(a)
        if (!pending.isProgressConfirmed()) {
            return false
        }
        updateInMemoryBookmark(a)
        a.lastBookmarkSave = a.playingBookmark!!.updated
        val snapshot = WatchHistory.cloneEntry(a.playingBookmark)
        if (a.prefs == null || !WatchHistory.isValidEntry(snapshot)) {
            return false
        }
        a.pendingHistoryMigration = null
        a.deferPlayingBookmarkUntilMigrationCommit = false
        WatchHistory.enqueueUpsertAndMigrate(a.historyPersistence(), snapshot, pending.oldKey)
        CloudSyncDialog.scheduleAutoPush(a, completedInForeground)
        return true
    }
}
