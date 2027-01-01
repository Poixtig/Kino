// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.media.KinoHlsPrefetcher
import com.poixtig.kino.playback.KinoPlaybackEngineRouter
import com.poixtig.kino.danmu.DanmuOwnership

import android.os.SystemClock

/**
 * Episode switching, in-place transition, stopped-playback suspend/restore, quality/live failover,
 * watch-history persistence, and Emby session teardown extracted from [PlaybackController].
 *
 * <p>Adds null-safety guards on `a.prefs`, `line.episodes`, `ep.media`, and `a` in history saving
 * and quality failover paths.
 */
internal object KinoPlaybackSessionLifecycle {

    @JvmStatic
    fun changeEpisode(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video?,
        line: Cms.Line?,
        episode: Cms.Episode?,
        position: Int,
        automatic: Boolean,
    ) {
        val quiet =
            automatic && a.isTvDevice() && !a.miniMode && a.current?.player == true
        val chrome = a.playerChrome
        if (chrome != null && quiet) {
            chrome.quietStartup = true
            PlaybackController.showControls(a, false)
        }
        val epMedia = episode?.media
        if (epMedia != null && episode !== a.activeEpisode) {
            epMedia.remove("_eofReconnectCount")
            epMedia.remove("_ioReconnectCount")
            epMedia.remove("_hwRetry")
        }
        a.changingMiniEpisode = a.miniMode
        a.resumeAt = position
        if (a.miniMode) {
            showEpisodeDetails(a, site, video)
        } else {
            rememberEpisodeOnBackStack(a, line, episode)
            if (a.current?.player == true) {
                prepareInPlaceSwitch(a, line, episode)
            }
        }
        PlaybackController.resolvePlayer(a, site, video, line, episode, quiet)
    }

    @JvmStatic
    fun rememberEpisodeOnBackStack(a: MainActivity, line: Cms.Line?, episode: Cms.Episode?) {
        if (a.back.isEmpty() || line == null || episode == null) return
        val episodes = line.episodes ?: return
        val prev = a.back.peek()
        if (prev == null || prev.home || prev.retainedSearch != null) return
        val epIdx = episodes.indexOf(episode)
        if (epIdx >= 0) {
            val desc = com.poixtig.kino.core.KinoSettingsRepository.current(a).episodesDescending
            val page = EpisodeSelection.pageFor(epIdx, episodes.size, desc)
            prev.selection.select(line.name, page, episodes.size)
            prev.focus = "episode:${line.name}:$epIdx"
            prev.episodeFocus = epIdx
            prev.episodeFocusLine = line.name
        }
    }

    @JvmStatic
    fun prepareInPlaceSwitch(a: MainActivity, line: Cms.Line?, episode: Cms.Episode?) {
        a.playbackSessionId++
        a.playbackOutputState = null
        a.playbackControls?.onSwitchingAway()
        DanmuOwnership.GLOBAL.invalidateForSwitch()
        a.activeDanmuContext = null
        PlaybackController.finishSeek(a, false)
        savePlaybackHistory(a, true)
        PlaybackController.stopWeb(a)
        PlaybackController.stopMagnet(a)
        val player = a.player
        if (player != null) {
            try {
                player.release()
            } catch (error: Exception) {
                AppLog.w("PlaybackController", "player.release failed", error)
            }
            a.player = null
        }
        a.prepared = false
        a.playing = false
        a.playerChrome?.switchEpisode(episode, line)
    }

    @JvmStatic
    fun showEpisodeDetails(a: MainActivity, site: Cms.Site?, video: Cms.Video?) {
        PlaybackController.releasePlayer(a)
        if (a.current?.player == true) {
            a.current =
                if (a.back.isEmpty()) MainActivity.Screen { a.detail(site, video) }
                else a.back.pop()
        }
        val current = a.current
        if (current != null) {
            a.detail(site, video, video)
            a.restore(current)
        }
    }

    @JvmStatic
    fun suspendStoppedPlayback(a: MainActivity) {
        val controls = a.playbackControls
        if (a.isFinishing || a.isDestroyed ||
            a.current?.player != true ||
            controls == null ||
            a.isCast()
        ) {
            return
        }
        var position = if (a.isLive()) 0 else PlaybackController.safeCurrentPosition(a.player)
        if (position <= 0 && !a.isLive()) {
            position = a.resumeAt
            val bookmark = a.playingBookmark
            if (position == 0 && bookmark != null) position = bookmark.position
        }
        val wasMini = a.miniMode
        a.stoppedTvPlayback = PlaybackController.StoppedPlayback(a, controls, position, wasMini)
        // Invalidate pending init/retry callbacks before surrendering the scarce hardware codec,
        // including mini-mode preview so TV SoC/TV hardware decoders are never leaked in background.
        PlaybackController.releasePlayer(a, true)
    }

    @JvmStatic
    fun restoreStoppedPlayback(a: MainActivity) {
        val saved = a.stoppedTvPlayback ?: return
        a.stoppedTvPlayback = null
        if (a.current !== saved.screen || a.isFinishing || a.isDestroyed || a.player != null) return
        // Honor a timer that expired while another app owned the screen.
        val timerExpired =
            PlaybackControls.SESSION_SLEEP_TIMER.tick(SystemClock.elapsedRealtime())
        PlaybackControls.markSleepTimerInPlaceSwitch()
        a.resumeAt = saved.position
        PlaybackController.playerPage(
            a,
            saved.site,
            saved.video,
            saved.episode,
            saved.playOnReturn && !timerExpired
        )
        if (saved.wasMiniMode) {
            PlaybackController.minimizePlayback(a)
        }
    }

    @JvmStatic
    fun tryAdvanceQualityOrLiveStream(
        a: MainActivity?,
        ticket: Int,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
    ): Boolean {
        if (a == null || s == null || ep == null) return false
        val prefs = a.prefs
        val epUrl = ep.url
        if ("live" == s.key && prefs != null && epUrl != null && epUrl.isNotEmpty()) {
            val failedMetrics =
                LiveQualityPolicy.recordStreamFailure(
                    prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                    epUrl,
                    System.currentTimeMillis()
                )
            prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, failedMetrics).apply()
        }
        val media = ep.media ?: return false
        val qualities = media.optJSONArray("qualities")
        val totalQualities = qualities?.length() ?: 0
        if (qualities == null || totalQualities <= 1) return false
        val qIdx = media.optInt("_qualityIdx", 0).coerceIn(0, totalQualities - 1)
        val triedSet = HashSet<Int>()
        val rawTried = media.optString("_triedQualityIndices", "")
        if (rawTried.isNotEmpty()) {
            for (tok in rawTried.split(',')) {
                tok.trim().toIntOrNull()?.let { triedSet.add(it) }
            }
        }
        triedSet.add(qIdx)
        var nextIdx = -1
        for (offset in 1 until totalQualities) {
            val candIdx = (qIdx + offset) % totalQualities
            if (!triedSet.contains(candIdx)) {
                val candUrl = qualities.optJSONObject(candIdx)?.optString("url", "").orEmpty()
                if (candUrl.isNotEmpty()) {
                    nextIdx = candIdx
                    break
                }
                triedSet.add(candIdx)
            }
        }
        if (nextIdx < 0) return false
        val nextQ = qualities.optJSONObject(nextIdx)
        val nextUrl = nextQ?.optString("url", "") ?: ""
        if (nextUrl.isEmpty()) return false
        KinoHlsPrefetcher.clear()
        try {
            media.put("_qualityIdx", nextIdx)
            media.put("_triedQualityIndices", triedSet.joinToString(","))
            media.remove("_softwareFallback")
            KinoPlaybackEngineRouter.clearFallbackFlags(media)
        } catch (_: Exception) {
        }
        PlaybackController.applyCandidateHeaders(s, ep, nextQ)
        if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
            a.ui.post {
                if (ticket == a.generation) {
                    if (v != null) LiveController.playEmbyLiveAsync(a, s, v, ep, nextUrl)
                }
            }
            return true
        }
        ep.url = LocalProxy.rewrite(nextUrl)
        val qName = nextQ?.optString("name", "备用线路") ?: "备用线路"
        a.playStatus?.text = "正在切换至 $qName…"
        a.playerChrome?.let { chrome ->
            chrome.resetLoadingSpeedSession()
            chrome.setLoadingStatus("正在切换至 $qName…", null)
        }
        a.ui.post {
            if (ticket == a.generation) {
                PlaybackController.playerPage(a, s, v, ep)
            }
        }
        return true
    }

    @JvmStatic
    fun savePlaybackHistoryOnPrepared(a: MainActivity?) {
        if (a == null) return
        if (a.privateMode) {
            a.pendingHistoryMigration = null
            return
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return
        val pending = a.pendingHistoryMigration
        if (pending != null) {
            if (pending.matchesSavedBookmark(a.playingBookmark)) {
                PlaybackController.tryCommitPendingHistoryMigration(a, false)
                return
            }
            a.pendingHistoryMigration = null
        }
        if (a.deferPlayingBookmarkUntilMigrationCommit) return
        PlaybackController.updateInMemoryBookmark(a)
        val bookmark = a.playingBookmark ?: return
        a.lastBookmarkSave = bookmark.updated
        val snapshot = PlaybackController.cloneBookmark(bookmark)
        if (a.prefs == null || snapshot == null) return
        WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot)
        CloudSyncDialog.scheduleAutoPush(a, false)
    }

    @JvmStatic
    fun savePlaybackHistory(a: MainActivity?, force: Boolean) {
        if (a == null) return
        if (a.privateMode) {
            a.pendingHistoryMigration = null
            return
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return
        val pending = a.pendingHistoryMigration
        if (pending != null) {
            if (pending.matchesSavedBookmark(a.playingBookmark)) {
                PlaybackController.tryCommitPendingHistoryMigration(a, false)
                return
            }
            a.pendingHistoryMigration = null
        }
        if (a.deferPlayingBookmarkUntilMigrationCommit) return
        PlaybackController.updateInMemoryBookmark(a)
        val bookmark = a.playingBookmark ?: return
        if (bookmark.position < 1000 && bookmark.position == 0) return
        val now = System.currentTimeMillis()
        if (!force && now - a.lastBookmarkSave < PlaybackController.DISK_SAVE_INTERVAL_MS) return
        a.lastBookmarkSave = now
        val snapshot = PlaybackController.cloneBookmark(a.playingBookmark)
        if (a.prefs != null && snapshot != null) {
            WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot)
        }
        CloudSyncDialog.scheduleAutoPush(a, force)
    }

    @JvmStatic
    fun stopEmbySession(a: MainActivity?) {
        if (a == null) return
        val reporter = a.embyReporter ?: return
        var position = 0
        try {
            val player = a.player
            if (player != null && a.prepared) position = player.getCurrentPosition()
        } catch (_: Exception) {
        }
        reporter.stop(position.toLong())
        a.embyReporter = null
    }
}
