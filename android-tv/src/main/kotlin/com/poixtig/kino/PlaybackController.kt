// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.danmu.DanmuOwnership

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.PlaybackException
import com.poixtig.kino.emby.EmbyAccounts
import com.poixtig.kino.emby.EmbyLibrary
import com.poixtig.kino.media.KinoIsoEngine
import com.poixtig.kino.media.KinoPlaybackSession
import com.poixtig.kino.media.KinoPlaybackStageTracker
import com.poixtig.kino.media.KinoRustStreamEngine
import com.poixtig.kino.media.NetdiskRangeReadAhead
import org.json.JSONObject
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Playback resolution (direct, plugin/JS player, web resolver, magnet stream), player page
 * lifecycle, mini-player transitions, remote seek gesture, control overlay auto-hide, and watch
 * history bookmark persistence extracted from [MainActivity].
 */
object PlaybackController {
    private val LAST_VOD_TIMEOUT_FALLBACK_TICKET = AtomicInteger(-1)

    @JvmField
    val PLAYER_RESOLVE: ExecutorService = KinoPlaybackSession.resolveExecutor()

    @JvmField
    val STORAGE_EXECUTOR: ExecutorService = WatchHistory.STORAGE_EXECUTOR

    const val DISK_SAVE_INTERVAL_MS: Long = 15000L

    const val STALLED_NO_PICTURE_MESSAGE: String =
        "检测到视频流未正常出画，请切换播放器内核或输出方式后重试"

    @JvmStatic
    fun cloneBookmark(src: WatchHistory.Entry?): WatchHistory.Entry? =
        WatchHistory.cloneEntry(src)

    @JvmStatic
    fun updateInMemoryBookmark(a: MainActivity) {
        KinoPlaybackHelper.updateInMemoryBookmark(a)
    }

    @JvmStatic
    fun formatTime(ms: Int): String = KinoPlaybackHelper.formatTime(ms)

    @JvmStatic
    fun stopMagnet(a: MainActivity) {
        a.magnetStream?.close()
        a.magnetStream = null
    }

    @JvmStatic
    fun stopWeb(a: MainActivity) {
        a.webResolver?.stop()
        a.webResolver = null
    }

    @JvmStatic
    fun resolveWebPage(
        a: MainActivity,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
        prefix: String?,
    ) {
        if (s == null || v == null || ep == null) return
        KinoPlaybackWebAndDecoderSupport.resolveWebPage(a, s, v, ep, prefix)
    }

    @JvmStatic
    fun failInPlaceSwitch(a: MainActivity, message: String?) {
        KinoPlaybackWebAndDecoderSupport.failInPlaceSwitch(a, message ?: "")
    }

    @JvmStatic
    fun clearPendingHistoryMigration(a: MainActivity) {
        KinoPlaybackHelper.clearPendingHistoryMigration(a)
    }

    @JvmStatic
    fun clearMismatchedHistoryMigration(a: MainActivity, site: Cms.Site?, video: Cms.Video?) {
        KinoPlaybackHelper.clearMismatchedHistoryMigration(a, site, video)
    }

    @JvmStatic
    fun matchesHistoryFallbackBookmark(
        bm: WatchHistory.Entry?,
        failedSite: Cms.Site?,
        video: Cms.Video?,
    ): Boolean = KinoPlaybackHelper.matchesHistoryFallbackBookmark(null, bm, failedSite, video)

    @JvmStatic
    fun matchesHistoryFallbackBookmark(
        a: MainActivity?,
        bm: WatchHistory.Entry?,
        failedSite: Cms.Site?,
        video: Cms.Video?,
    ): Boolean = KinoPlaybackHelper.matchesHistoryFallbackBookmark(a, bm, failedSite, video)

    @JvmStatic
    fun tryHistoryCrossSourceFailover(
        a: MainActivity,
        failedSite: Cms.Site?,
        video: Cms.Video?,
        currentPositionMs: Int,
        reason: String?,
    ): Boolean =
        KinoPlaybackHelper.tryHistoryCrossSourceFailover(
            a,
            failedSite,
            video,
            currentPositionMs,
            reason,
        )

    @JvmStatic
    fun lookupSavedBookmark(
        a: MainActivity,
        s: Cms.Site?,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
    ): WatchHistory.Entry? = KinoPlaybackHelper.lookupSavedBookmark(a, s, v, line, ep)

    @JvmStatic
    fun findPushSite(a: MainActivity?): Cms.Site? {
        val cfg = a?.config ?: return null
        for (site in cfg.sites) {
            if (site.api != null &&
                site.api.lowercase(Locale.ROOT).contains("push") &&
                a.available(site)
            ) {
                return site
            }
        }
        return null
    }

    class FreshOriginalTarget(
        @JvmField val line: Cms.Line?,
        @JvmField val episode: Cms.Episode?,
    )

    @JvmStatic
    fun looksLikeNetdiskLine(s: Cms.Site?, line: Cms.Line?, url: String?): Boolean =
        PlaybackResolver.looksLikeNetdiskLine(s, line, url)

    @JvmStatic
    fun markLoopbackPortUnreachable(port: Int) {
        PlaybackResolver.markLoopbackPortUnreachable(port)
    }

    @JvmStatic
    fun extractExternalLoopbackPort(rawUrl: String?): Int =
        PlaybackResolver.extractExternalLoopbackPort(rawUrl)

    @JvmStatic
    fun shouldFreshReResolveOriginalLine(
        s: Cms.Site?,
        line: Cms.Line?,
        ep: Cms.Episode?,
        prepared: Boolean,
        currentPos: Int,
        historyFallback: WatchHistory.Entry?,
    ): Boolean =
        PlaybackResolver.shouldFreshReResolveOriginalLine(
            s,
            line,
            ep,
            prepared,
            currentPos,
            historyFallback,
        )

    @JvmStatic
    fun isDeadGoProxyLine(line: Cms.Line?): Boolean = PlaybackResolver.isDeadGoProxyLine(line)

    @JvmStatic
    fun nextLineAfterPlaybackFailure(
        site: Cms.Site?,
        video: Cms.Video?,
        activeLine: Cms.Line?,
        original: Cms.Episode?,
        resolved: Cms.Episode?,
    ): FreshOriginalTarget? =
        PlaybackResolver.nextLineAfterPlaybackFailure(site, video, activeLine, original, resolved)

    @JvmStatic
    fun searchFreshVideoOnSameSite(
        a: MainActivity,
        s: Cms.Site,
        title: String?,
        oldVodId: String?,
    ): Cms.Video? = PlaybackResolver.searchFreshVideoOnSameSite(a, s, title, oldVodId)

    private fun triggerFreshOriginalLineReResolve(
        a: MainActivity,
        ticket: Int,
        s: Cms.Site,
        v: Cms.Video,
        origLine: Cms.Line,
        origEp: Cms.Episode,
        resumePos: Int,
    ) {
        PlaybackResolver.triggerFreshOriginalLineReResolve(
            a,
            ticket,
            s,
            v,
            origLine,
            origEp,
            resumePos,
        )
    }

    @JvmStatic
    internal fun ensureDanmuContext(
        a: MainActivity,
        s: Cms.Site?,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
    ): DanmuOwnership.RequestContext = PlaybackResolver.ensureDanmuContext(a, s, v, line, ep)

    @JvmStatic
    fun prefetchDetailDualLines(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video,
        activeLine: Cms.Line?,
        activeEpisode: Cms.Episode?,
    ) {
        PlaybackResolver.prefetchDetailDualLines(a, s, v, activeLine, activeEpisode)
    }

    @JvmStatic
    @JvmOverloads
    fun resolvePlayer(
        a: MainActivity,
        s: Cms.Site?,
        v: Cms.Video?,
        line: Cms.Line?,
        ep: Cms.Episode?,
        quiet: Boolean = false,
    ) {
        if (s == null || v == null || ep == null) return
        // Clear any stale ISO/stage banner immediately so non-ISO streams never flash ISO loading text.
        KinoPlaybackStageTracker.reset()
        PlaybackResolver.resolvePlayer(a, s, v, line, ep, quiet)
    }

    private fun resolveWithinPlayRequest(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video,
        line: Cms.Line,
        ep: Cms.Episode,
    ) {
        PlaybackResolver.resolveWithinPlayRequest(a, s, v, line, ep)
    }

    @JvmStatic
    @JvmOverloads
    fun showPlaybackLoading(
        a: MainActivity,
        targetVideo: Cms.Video? = null,
        targetEpisode: Cms.Episode? = null,
    ) {
        com.poixtig.kino.media.KinoPlaybackStageTracker.reset()
        a.playbackLoadingFocus = a.currentFocus
        a.markerHost?.abort()
        val loading = PlaybackLoading(a, targetVideo, targetEpisode)
        a.playbackLoading = loading
        if (a.quietResolveGeneration == a.generation) {
            loading.visibility = View.INVISIBLE
        }
        a.root?.addView(loading, FrameLayout.LayoutParams(-1, -1))
        a.playerChrome?.update()
        if (loading.visibility == View.VISIBLE) {
            loading.requestFocus()
        }
    }

    @JvmStatic
    fun clearPlaybackLoading(a: MainActivity) {
        a.playbackResolveSerial++
        val loading = a.playbackLoading ?: return
        (loading.parent as? ViewGroup)?.removeView(loading)
        a.playbackLoading = null
        a.playerChrome?.update()
        val prevFocus = a.playbackLoadingFocus
        if (prevFocus != null && UiCompat.isAttached(prevFocus)) {
            prevFocus.requestFocus()
        }
        a.playbackLoadingFocus = null
        a.playerChrome?.update()
    }

    @JvmStatic
    fun openPlayer(a: MainActivity, s: Cms.Site?, v: Cms.Video?, e: Cms.Episode?) {
        if (s == null || v == null || e == null) return
        KinoPlaybackEntryAndTeardown.openPlayer(a, s, v, e)
    }

    @JvmStatic
    fun magnetPlayer(a: MainActivity, site: Cms.Site?, video: Cms.Video?, episode: Cms.Episode?) {
        if (site == null || video == null || episode == null) return
        KinoPlaybackEntryAndTeardown.magnetPlayer(a, site, video, episode)
    }

    @JvmStatic
    @JvmOverloads
    fun changeEpisode(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video?,
        line: Cms.Line?,
        episode: Cms.Episode?,
        position: Int,
        automatic: Boolean = false,
    ) {
        if (site == null || video == null || line == null || episode == null) return
        KinoPlaybackSessionLifecycle.changeEpisode(
            a,
            site,
            video,
            line,
            episode,
            position,
            automatic,
        )
    }

    @JvmStatic
    fun rememberEpisodeOnBackStack(a: MainActivity, line: Cms.Line?, episode: Cms.Episode?) {
        KinoPlaybackSessionLifecycle.rememberEpisodeOnBackStack(a, line, episode)
    }

    @JvmStatic
    fun prepareInPlaceSwitch(a: MainActivity, line: Cms.Line?, episode: Cms.Episode?) {
        KinoPlaybackSessionLifecycle.prepareInPlaceSwitch(a, line, episode)
    }

    @JvmStatic
    fun showEpisodeDetails(a: MainActivity, site: Cms.Site?, video: Cms.Video?) {
        if (site == null || video == null) return
        KinoPlaybackSessionLifecycle.showEpisodeDetails(a, site, video)
    }

    @JvmStatic
    fun leavePlayback(a: MainActivity) {
        KinoPlaybackEntryAndTeardown.leavePlayback(a)
    }

    @JvmStatic
    fun minimizePlayback(a: MainActivity) {
        KinoPlaybackEntryAndTeardown.minimizePlayback(a)
    }

    @JvmStatic
    fun expandPlayback(a: MainActivity) {
        KinoPlaybackEntryAndTeardown.expandPlayback(a)
    }

    @JvmStatic
    fun useAutomaticDecoderFallback(
        decoderPreference: Int,
        fallbackRequested: Boolean,
    ): Boolean =
        KinoPlaybackWebAndDecoderSupport.useAutomaticDecoderFallback(
            decoderPreference,
            fallbackRequested,
        )

    class StoppedPlayback(
        a: MainActivity,
        controls: PlaybackControls,
        @JvmField val position: Int,
        @JvmField val wasMiniMode: Boolean,
    ) {
        @JvmField val screen: MainActivity.Screen? = a.current
        @JvmField val site: Cms.Site? = controls.site
        @JvmField val video: Cms.Video? = controls.video
        @JvmField val episode: Cms.Episode? = controls.resolved
        @JvmField val playOnReturn: Boolean =
            if (a.prepared) a.playing else controls.playWhenPrepared
    }

    @JvmStatic
    fun suspendStoppedPlayback(a: MainActivity) {
        KinoPlaybackSessionLifecycle.suspendStoppedPlayback(a)
    }

    @JvmStatic
    fun restoreStoppedPlayback(a: MainActivity) {
        KinoPlaybackSessionLifecycle.restoreStoppedPlayback(a)
    }

    private fun isIsoEpisode(ep: Cms.Episode, mimeOrFormat: String?): Boolean =
        BlurayIsoProxy.isIsoSource(
            Uri.parse(ep.url ?: ""),
            ep.name,
            ep.media.optString("fileName", ""),
            mimeOrFormat,
        )

    private fun relaunchPlayerPage(
        a: MainActivity,
        ticket: Int,
        sessionId: Int,
        s: Cms.Site,
        v: Cms.Video,
        ep: Cms.Episode,
        playWhenPrepared: Boolean,
        resumePos: Int,
        statusText: String,
        delayMs: Long = 0L,
    ) {
        a.resumeAt = resumePos
        a.playStatus?.text = statusText
        val action = Runnable {
            if (ticket == a.generation && sessionId == a.playbackSessionId && !a.isFinishing) {
                playerPage(a, s, v, ep, playWhenPrepared)
            }
        }
        if (delayMs > 0L) {
            a.ui.postDelayed(action, delayMs)
        } else {
            a.ui.post(action)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun playerPage(
        a: MainActivity,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
        playWhenPrepared: Boolean = true,
        quiet: Boolean = false,
    ) {
        if (s == null || v == null || ep == null) return
        ep.url = LocalProxy.rewrite(ep.url)
        val pageDanmuCtx = ensureDanmuContext(a, s, v, a.activeLine, a.activeEpisode ?: ep)
        try {
            val dm = ep.media.optString("danmaku")
            if (!dm.isNullOrEmpty()) {
                ep.media.put("danmaku", LocalProxy.rewrite(dm))
            } else {
                val recentDm = CspEngine.consumeRecentPluginDanmaku(pageDanmuCtx, 25000L)
                if (recentDm.isNotEmpty()) {
                    ep.media.put("danmaku", LocalProxy.rewrite(recentDm))
                    ep.media.put("_danmakuSource", "plugin")
                }
            }
            val subtitles = ep.media.optJSONArray("subtitles")
            if (subtitles != null) {
                for (i in 0 until subtitles.length()) {
                    val sub = subtitles.optJSONObject(i)
                    if (sub != null) {
                        sub.put("url", LocalProxy.rewrite(sub.optString("url")))
                    }
                }
            }
        } catch (_: Exception) {
        }
        val embySession = ep.media.optJSONObject("embySession")
        var retained: EmbyLibrary.Reporter? = a.embyReporter
        if (retained != null && retained.matches(embySession)) {
            a.embyReporter = null
        } else {
            retained = null
        }
        releasePlayer(a, true)
        com.poixtig.kino.core.KinoPlaybackStateStore.onSessionStart(
            title = v.title.orEmpty(),
            episodeLabel = ep.name.orEmpty(),
            sourceLabel = s.name.orEmpty(),
            isLive = ("live" == s.key),
        )
        a.activeDanmuContext = pageDanmuCtx
        try {
            val am = a.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null &&
                ((Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice) || am.memoryClass <= 128)
            ) {
                a.images.evictAll()
                ImmersivePoster.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            }
        } catch (_: Throwable) {
        }
        a.embyReporter = retained
        a.playingBookmark = null
        a.deferPlayingBookmarkUntilMigrationCommit = false
        if (s.api != null && s.api.startsWith(EmbyLibrary.PREFIX) && embySession != null) {
            try {
                if (a.embyReporter == null) {
                    a.embyReporter = EmbyAccounts.open(a, s.api).track(embySession)
                }
            } catch (_: Exception) {
                // Check-in setup must not prevent an already resolved video from playing.
            }
        }
        val bookmarkId =
            when {
                !v.id.isNullOrBlank() -> v.id.trim()
                !a.activeEpisode?.url.isNullOrBlank() -> a.activeEpisode!!.url.trim()
                v.title != null -> v.title.trim()
                else -> ""
            }
        if (bookmarkId.isNotEmpty() && v.id.isNullOrBlank()) {
            v.id = bookmarkId
        }
        clearMismatchedHistoryMigration(a, s, v)
        val activeLine = a.activeLine
        val activeEp = a.activeEpisode
        if (s.key != null &&
            s.key != "live" &&
            bookmarkId.isNotEmpty() &&
            activeLine != null &&
            activeEp != null
        ) {
            val saved = lookupSavedBookmark(a, s, v, activeLine, activeEp)
            if (saved != null &&
                saved.site != null &&
                s.key != saved.site &&
                a.pendingHistoryMigration == null
            ) {
                a.pendingHistoryMigration =
                    WatchHistory.PendingMigration(saved.key(), s.key, bookmarkId)
            }
            val initialResume =
                when {
                    a.resumeAt > 0 -> a.resumeAt
                    a.resumeAt < 0 -> 0
                    saved != null -> saved.resume()
                    else -> 0
                }
            val bm = WatchHistory.Entry().apply {
                site = s.key
                id = bookmarkId
                title = v.title
                poster = v.poster
                line = activeLine.name
                episode = activeEp.name
                shareUrl =
                    when {
                        v.id != null && (v.id.startsWith("push://") || v.id.contains("://")) ->
                            v.id.trim()
                        activeEp.url != null && activeEp.url.startsWith("push://") ->
                            activeEp.url.trim()
                        else -> ""
                    }
                index = activeLine.episodes.indexOf(activeEp)
                position = maxOf(0, initialResume)
                duration = if (saved != null) maxOf(0, saved.duration) else 0
                updated = System.currentTimeMillis()
            }
            a.playingBookmark = bm
            a.lastBookmarkSave = bm.updated
            val snapshot = cloneBookmark(bm)
            val deferForMigration =
                a.pendingHistoryMigration?.matchesTarget(s.key, bookmarkId) == true
            a.deferPlayingBookmarkUntilMigrationCommit = deferForMigration
            if (a.prefs != null && snapshot != null && !deferForMigration) {
                WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot)
                CloudSyncDialog.scheduleAutoPush(a, false)
            }
        }
        a.generation++
        val ticket = a.generation
        val sessionId = ++a.playbackSessionId
        KinoPlaybackSession.beginSession(sessionId)
        a.blackScreenRecoveryCount = ep.media.optInt("_blackScreenRecoveryCount", 0)
        a.playbackOutputState = null
        val rootView = FrameLayout(a)
        a.root = rootView
        // Disable Android API 26+ defaultFocusHighlight and attach an explicit state_focused
        // pure-black background so a.root.requestFocus() when hiding TV controls never paints a
        // full-screen translucent gray highlight over letterbox bars or the video SurfaceView.
        UiCompat.setBackground(rootView, UiCompat.createFocusSafeColorBackground(Color.BLACK))
        UiCompat.setDefaultFocusHighlightEnabled(rootView, false)
        rootView.isFocusable = true
        rootView.isFocusableInTouchMode = true
        rootView.tag = "player-surface"
        a.scroll = null
        val prefs = a.prefs
        val decoderPreference = prefs?.getInt(Prefs.DECODER_MODE, 0) ?: 0
        val useDecoderFallback =
            useAutomaticDecoderFallback(
                decoderPreference,
                ep.media.optBoolean("_softwareFallback"),
            )
        val softwareVideoActive =
            decoderPreference == 2 ||
                (useDecoderFallback && ep.media.optInt("_fallbackMode", 2) == 2)
        val useCompatibleOutput =
            (prefs?.getInt(Prefs.VIDEO_OUTPUT, 0) ?: 0) == 1 ||
                softwareVideoActive ||
                ep.media.optBoolean("_videoOutputFallback")
        val surface = VideoOutput(a, useCompatibleOutput)
        VideoOutput.setWindowHdrMode(a, false)
        val layer = FrameLayout(a)
        a.playbackLayer = layer
        layer.keepScreenOn = true
        UiCompat.setDefaultFocusHighlightEnabled(layer, false)
        layer.tag = "playback-layer"
        rootView.addView(layer, FrameLayout.LayoutParams(-1, -1))
        layer.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        val chrome =
            PlayerChrome(
                a,
                v,
                ep,
                "live" == s.key && !ep.media.optBoolean("catchupReplay", false),
                s.key,
                quiet,
            )
        a.playerChrome = chrome
        val controls = PlaybackControls(a, chrome.dock, chrome.progress, surface, s, v, ep)
        a.playbackControls = controls
        chrome.enableTvTouch(layer)
        controls.playWhenPrepared = playWhenPrepared
        rootView.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t
            if (w > 0 && h > 0 && (w != a.usableWidth || h != a.usableHeight)) {
                a.usableWidth = w
                a.usableHeight = h
                view.requestApplyInsets()
                view.post {
                    if (ticket != a.generation || a.isFinishing) return@post
                    a.playerChrome?.relayout()
                    a.playbackControls?.let { it.resize(it.videoWidth, it.videoHeight) }
                }
            }
        }
        a.presentRoot(rootView, false)
        val resolvedMime = MediaOptions.mime(ep.media)
        val systemContainerUnsupported =
            MoviePlayer.isSystemPlayerUnsupportedContainer(ep.url, ep.name, resolvedMime)
        val useSystemBackend =
            !ep.media.optBoolean("_systemErrorFallback") &&
                !systemContainerUnsupported &&
                (ep.media.optBoolean("_systemFallback") ||
                    (prefs?.getInt(Prefs.PLAYER_ENGINE, 0) ?: 0) == 1)
        val activeSurface = arrayOfNulls<Surface>(1)
        val initDispatched = BooleanArray(1)
        val latestVideoWidth = IntArray(1)
        val latestVideoHeight = IntArray(1)
        val liveSuccessRecorded = BooleanArray(1)
        val launchPlayerInit = Runnable {
            if (initDispatched[0] || ticket != a.generation || sessionId != a.playbackSessionId) {
                return@Runnable
            }
            initDispatched[0] = true
            val foregroundVod =
                a.foreground &&
                    a.isTvDevice() &&
                    "live" != s.key &&
                    !ep.media.optBoolean("live")
            KinoPlaybackSession.launchInit(sessionId) {
                var candidate: MoviePlayer? = null
                val mpvBusyFallback = BooleanArray(1)
                val mpvCancelled = MpvPlayer.CancelCheck {
                    ticket != a.generation || sessionId != a.playbackSessionId || a.isFinishing
                }
                try {
                    if (mpvCancelled.isCancelled()) return@launchInit
                    var mediaHeaders = Cms.inheritedHeaders(s.api, ep.url, s.headers)
                    Cms.mergeHeaders(mediaHeaders, ep.headers)
                    val engPref = a.prefs?.getInt(Prefs.PLAYER_ENGINE, 0) ?: 0
                    val drmObj = ep.media.optJSONObject("drm")
                    val drmScheme =
                        drmObj?.optString("scheme", drmObj.optString("type", ""))
                            ?: ep.media.optString("drmScheme", "")
                    val is64BitProc = Build.VERSION.SDK_INT >= 23 && Process.is64Bit()
                    var isoFound =
                        !ep.media.optBoolean("live") &&
                            (ep.media.optBoolean("_detectedIso") ||
                                isIsoEpisode(ep, MediaOptions.mime(ep.media)))
                    val exoToMpvFallback = ep.media.optBoolean("_exoToMpvFallback")
                    // On 32-bit TVs, probe extensionless netdisk links before handing them to
                    // libmpv so raw 70+ GiB Blu-ray ISOs never trigger a 440 MB RSS SIGABRT.
                    if (KinoPlaybackEngineRouter.shouldProbeExtensionlessIsoOn32Bit(
                            isoFound,
                            is64BitProc,
                            ep.media.optBoolean("live"),
                            engPref,
                            exoToMpvFallback,
                            ep.url,
                        ) && KinoIsoEngine.probeIsIsoMagic(Uri.parse(ep.url), mediaHeaders)
                    ) {
                        isoFound = true
                        try {
                            ep.media.put("_detectedIso", true)
                        } catch (_: Exception) {
                        }
                        AppLog.i(
                            "Playback",
                            "Pre-engine magic probe detected ISO; routing to 32-bit safe Media3",
                        )
                    }
                    val isIsoMedia = isoFound
                    val engineDecision =
                        KinoPlaybackEngineRouter.resolveEngineDecision(
                            ep.media,
                            isIsoMedia,
                            is64BitProc,
                            engPref,
                            useDecoderFallback,
                            drmScheme,
                            MpvPlayer.isAvailable(),
                            systemContainerUnsupported,
                        )
                    val useMpv = engineDecision.useMpv
                    val preferIjk = engineDecision.preferIjk
                    AppLog.i(
                        "Playback",
                        "Engine=${engineDecision.logLabel} iso=$isIsoMedia" +
                            " live=${ep.media.optBoolean("live")}" +
                            " abi=${if (is64BitProc) "64" else "32"}",
                    )
                    candidate =
                        when {
                            engineDecision.engineKind ==
                                KinoPlaybackEngineRouter.EngineKind.SYSTEM -> SystemPlayer(a)
                            useMpv -> {
                                try {
                                    MpvPlayer.createWithBudget(
                                        a,
                                        MpvPlayer.DEFAULT_DESTROY_WAIT_BUDGET_MS,
                                        mpvCancelled,
                                    )
                                } catch (_: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    return@launchInit
                                } catch (busyTimeout: MpvPlayer.MpvBusyTimeoutException) {
                                    AppLog.w(
                                        "PlaybackController",
                                        "MPV destroy timed out, single fallback to Media3",
                                        busyTimeout,
                                    )
                                    try {
                                        ep.media.put("_mpvFallback", true)
                                    } catch (_: Exception) {
                                    }
                                    mpvBusyFallback[0] = true
                                    MoviePlayer(a)
                                } catch (mpvInitErr: Throwable) {
                                    AppLog.w(
                                        "PlaybackController",
                                        "MPV init failed, falling back to Media3",
                                        mpvInitErr,
                                    )
                                    try {
                                        ep.media.put("_mpvFallback", true)
                                    } catch (_: Exception) {
                                    }
                                    MoviePlayer(a)
                                }
                            }
                            useDecoderFallback ->
                                MoviePlayer(a, ep.media.optInt("_fallbackMode", 2), preferIjk)
                            preferIjk -> MoviePlayer.createIjk(a)
                            else -> {
                                if (foregroundVod) TvPlatformCodecList.onForegroundVodSelected(a)
                                MoviePlayer(a)
                            }
                        }
                    if (mpvCancelled.isCancelled()) {
                        safeReleasePlayer(candidate)
                        return@launchInit
                    }
                    val rawPlayUrl = if (Cms.isHttp(ep.url)) Cms.normalizeHttp(ep.url) else ep.url
                    var playUrl = rawPlayUrl
                    val isLiveStream = ep.media.optBoolean("live")
                    val declaredMime = MediaOptions.mime(ep.media)
                    // Negotiated Emby URLs already carry server session and range semantics.
                    val proxyVod = !isLiveStream && embySession == null
                    if (proxyVod &&
                        (a.prefs?.getBoolean(Prefs.HLS_PROXY_ENABLED, true) ?: true) &&
                        HlsStreamProxy.looksLikeHls(rawPlayUrl, declaredMime)
                    ) {
                        try {
                            SourceController.ensureProxy(a, a.config)
                            playUrl =
                                HlsStreamProxy.register(
                                    rawPlayUrl,
                                    mediaHeaders,
                                    a.prefs?.getBoolean(Prefs.HLS_AD_STRIP, true) ?: true,
                                )
                        } catch (proxyErr: Exception) {
                            AppLog.w(
                                "PlaybackController",
                                "HLS proxy fallback to direct URL",
                                proxyErr,
                            )
                        }
                    } else if (proxyVod) {
                        val cacheMb = a.prefs?.getInt(Prefs.MEDIA_CACHE_MB, 256) ?: 256
                        var cacheTargetUrl = rawPlayUrl
                        var cacheTargetHeaders = mediaHeaders
                        var cacheFallbackUrl: String? = null
                        var cacheFallbackHeaders: Map<String, String>? = null
                        if (cacheMb > 0 || isIsoMedia) {
                            val unwrapped = NetdiskRangeReadAhead.unwrapKaiserUrl(rawPlayUrl)
                            if (unwrapped != null) {
                                val isUcProvider =
                                    unwrapped.provider == NetdiskRangeReadAhead.KaiserProvider.UC
                                val probeHeaders = LinkedHashMap<String, String>(mediaHeaders)
                                var hasCookie = false
                                var hasUa = false
                                var hasQuarkUa = false
                                var hasReferer = false
                                var uaKey: String? = null
                                for ((hk, hv) in probeHeaders) {
                                    if (hv.isBlank()) continue
                                    when {
                                        hk.equals("cookie", ignoreCase = true) -> hasCookie = true
                                        hk.equals("user-agent", ignoreCase = true) -> {
                                            hasUa = true
                                            uaKey = hk
                                            if (hv.lowercase(Locale.ROOT)
                                                    .contains("quark-cloud-drive")
                                            ) {
                                                hasQuarkUa = true
                                            }
                                        }
                                        hk.equals("referer", ignoreCase = true) -> hasReferer = true
                                    }
                                }
                                if (isUcProvider) {
                                    if (!hasUa) probeHeaders["User-Agent"] = TvUcTvOpenApi.TV_UA
                                    if (!hasReferer) {
                                        probeHeaders["Referer"] = "https://drive.uc.cn/"
                                    }
                                    if (!hasCookie) {
                                        val ucCookie =
                                            NetdiskCookieSync.readVaultCredential(a, "uc")
                                        if (!ucCookie.isNullOrBlank()) {
                                            probeHeaders["Cookie"] = ucCookie.trim()
                                        }
                                    }
                                } else {
                                    if (!hasQuarkUa) {
                                        if (uaKey != null) probeHeaders.remove(uaKey)
                                        probeHeaders["User-Agent"] =
                                            NetdiskRangeReadAhead.QUARK_DEFAULT_UA
                                    }
                                    if (!hasReferer) {
                                        probeHeaders["Referer"] = "https://pan.quark.cn/"
                                    }
                                    if (!hasCookie) {
                                        val quarkCookie =
                                            NetdiskCookieSync.readVaultCredential(a, "quark")
                                        if (!quarkCookie.isNullOrBlank()) {
                                            probeHeaders["Cookie"] = quarkCookie.trim()
                                        }
                                    }
                                }
                                val isQuarkSvip =
                                    !isUcProvider &&
                                        NetdiskRangeReadAhead.isQuarkHighSpeedToken(unwrapped.url)
                                val fastUnwrap = !isIsoMedia && isQuarkSvip
                                if (fastUnwrap ||
                                    NetdiskRangeReadAhead.probeDirectNetdiskUrl(
                                        unwrapped.url,
                                        probeHeaders,
                                        unwrapped.provider,
                                    )
                                ) {
                                    cacheTargetUrl = unwrapped.url
                                    cacheTargetHeaders = probeHeaders
                                    if (fastUnwrap) {
                                        cacheFallbackUrl = rawPlayUrl
                                        cacheFallbackHeaders = mediaHeaders
                                    }
                                    if (isIsoMedia) {
                                        playUrl = unwrapped.url
                                        mediaHeaders = probeHeaders
                                    }
                                    AppLog.i(
                                        "PlaybackRoute",
                                        "Unwrapped ${if (isUcProvider) "UC" else "Quark"}" +
                                            "${if (isIsoMedia) " kaiser -> iso (svip=" else " kaiser -> kcache (svip="}" +
                                            "$isQuarkSvip${if (fastUnwrap) ", fast)" else ")"}",
                                    )
                                } else {
                                    AppLog.i(
                                        "PlaybackRoute",
                                        "${if (isUcProvider) "UC" else "Quark"} kaiser direct probe declined; keeping kaiser proxy",
                                    )
                                }
                            } else if (NetdiskRangeReadAhead.isLocalThreadProxyUrl(rawPlayUrl)) {
                                var innerHost = "-"
                                try {
                                    val inner = Uri.parse(rawPlayUrl).getQueryParameter("url")
                                    if (!inner.isNullOrEmpty()) {
                                        val h = Uri.parse(inner).host
                                        if (!h.isNullOrEmpty()) innerHost = h
                                    }
                                } catch (_: Throwable) {
                                }
                                AppLog.i(
                                    "PlaybackRoute",
                                    "kaiser unwrap skipped (unsupported host=$innerHost); keeping proxy",
                                )
                            }
                        }
                        if (!isIsoMedia &&
                            cacheMb > 0 &&
                            MediaDiskCache.isCacheableDirectUrl(cacheTargetUrl, declaredMime)
                        ) {
                            try {
                                val rustUrl =
                                    if (com.poixtig.kino.core.KinoSettingsRepository.current(a).rustStreamEngine) {
                                        KinoRustStreamEngine.register(
                                            cacheTargetUrl,
                                            cacheTargetHeaders,
                                            cacheFallbackUrl,
                                            cacheFallbackHeaders,
                                            0L,
                                        )
                                    } else {
                                        null
                                    }
                                if (!rustUrl.isNullOrEmpty()) {
                                    playUrl = rustUrl
                                } else {
                                    SourceController.ensureProxy(a, a.config)
                                    playUrl =
                                        MediaDiskCache.getInstance(a.cacheDir, cacheMb)
                                            .register(
                                                cacheTargetUrl,
                                                cacheTargetHeaders,
                                                cacheFallbackUrl,
                                                cacheFallbackHeaders,
                                            )
                                }
                            } catch (cacheErr: Exception) {
                                AppLog.w(
                                    "PlaybackController",
                                    "Disk cache proxy fallback to direct URL",
                                    cacheErr,
                                )
                            }
                        }
                    }
                    if (isIsoMedia && ep.media.optString("_isoPlaylistId", "").isEmpty()) {
                        KinoPlaybackStageTracker.setStage("正在扫描蓝光原盘播放列表…")
                        val isoManifest =
                            BlurayIsoProxy.inspectPlaylists(Uri.parse(playUrl), mediaHeaders)
                        if (mpvCancelled.isCancelled()) {
                            safeReleasePlayer(candidate)
                            return@launchInit
                        }
                        if (isoManifest != null && isoManifest.hasMultipleEpisodes) {
                            safeReleasePlayer(candidate)
                            a.ui.post {
                                if (ticket != a.generation ||
                                    sessionId != a.playbackSessionId ||
                                    a.isFinishing
                                ) {
                                    return@post
                                }
                                a.playbackControls?.let {
                                    KinoPlaybackEpisodeAndLineMenus.showIsoPlaylistPicker(
                                        it,
                                        isoManifest,
                                        "",
                                        false,
                                        true,
                                    )
                                }
                            }
                            return@launchInit
                        }
                        if (isoManifest != null && isoManifest.defaultPlaylistId.isNotEmpty()) {
                            try {
                                ep.media.put("_isoPlaylistId", isoManifest.defaultPlaylistId)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    candidate.configureDefaultAudio()
                    val resolvedPlayUrl = playUrl
                    candidate.setDataSource(a, Uri.parse(playUrl), mediaHeaders)
                    try {
                        if (!ep.name.isNullOrEmpty() &&
                            ep.media.optString("_episodeName", "").isEmpty()
                        ) {
                            ep.media.put("_episodeName", ep.name)
                        }
                        val lineName = a.activeLine?.name
                        if (!lineName.isNullOrEmpty() &&
                            ep.media.optString("_lineName", "").isEmpty()
                        ) {
                            ep.media.put("_lineName", lineName)
                        }
                    } catch (_: Exception) {
                    }
                    candidate.setOptions(ep.media)
                    val ready = candidate
                    val notifiedMpvFallback = mpvBusyFallback[0]
                    a.ui.post {
                        if (ticket != a.generation ||
                            sessionId != a.playbackSessionId ||
                            a.isFinishing
                        ) {
                            safeReleasePlayer(ready)
                            return@post
                        }
                        val curSurf = activeSurface[0]
                        if (useSystemBackend && (curSurf == null || !curSurf.isValid)) {
                            initDispatched[0] = false
                            safeReleasePlayer(ready)
                            return@post
                        }
                        val outputState =
                            PlaybackOutputState(sessionId, ready is MpvPlayer, a.foreground)
                        outputState.setIsoSource(isIsoMedia)
                        a.player = ready
                        CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_OPENING)
                        if (a.isTvDevice()) {
                            ready.setOnPlayIntentListener { wantsPlayback ->
                                if (a.player === ready && a.playbackSessionId == sessionId) {
                                    updatePlaybackScreenOn(a, wantsPlayback)
                                }
                            }
                        }
                        a.playbackOutputState = outputState
                        if (notifiedMpvFallback) {
                            a.toast("旧 MPV 释放较慢，本次已自动切换 Media3 续播")
                        }
                        fun isActiveSession(): Boolean =
                            ticket == a.generation &&
                                sessionId == a.playbackSessionId &&
                                a.player === ready &&
                                !a.isFinishing
                        try {
                            surface.setExternalNativeRenderer(ready is MpvPlayer)
                            if (curSurf != null && curSurf.isValid) {
                                outputState.onSurfaceAttached(
                                    System.identityHashCode(curSurf),
                                    true,
                                    SystemClock.elapsedRealtime(),
                                )
                                ready.setSurface(curSurf)
                                if (surface.width > 0 && surface.height > 0) {
                                    ready.setSurfaceSize(surface.width, surface.height)
                                }
                            }
                            ready.bindSubtitles(controls.subtitle) { text ->
                                if (ticket == a.generation &&
                                    sessionId == a.playbackSessionId &&
                                    a.player === ready
                                ) {
                                    controls.lastSubtitle = text.toString()
                                }
                            }
                            ready.setOnTextTracksChangedListener {
                                if (ticket == a.generation &&
                                    sessionId == a.playbackSessionId &&
                                    a.player === ready &&
                                    a.playbackControls === controls
                                ) {
                                    controls.onPlayerTextTracksChanged()
                                }
                            }
                            ready.setOnAudioTracksChangedListener {
                                if (ticket == a.generation &&
                                    sessionId == a.playbackSessionId &&
                                    a.player === ready &&
                                    a.playbackControls === controls
                                ) {
                                    controls.onPlayerAudioTracksChanged()
                                }
                            }
                            ready.setOnHdrChangedListener { hdr ->
                                if (!isActiveSession()) return@setOnHdrChangedListener
                                val hdrSurface = hdr && surface.usesSurfaceView()
                                surface.setHdrContent(hdr)
                                val trackFps = ready.getVideoFrameRate()
                                if (trackFps > 0f) {
                                    surface.setFrameRate(trackFps)
                                }
                                VideoOutput.setWindowHdrMode(a, hdrSurface)
                                a.playerChrome?.setHdrSurfaceActive(hdrSurface)
                            }
                            ready.setOnBufferingListener { buf, pct ->
                                if (!isActiveSession()) return@setOnBufferingListener
                                outputState.onBufferingChanged(buf, SystemClock.elapsedRealtime())
                                com.poixtig.kino.core.KinoPlaybackStateStore.onPlaybackStatus(
                                    isPlaying = a.playing && !buf,
                                    isBuffering = buf,
                                )
                                a.playerChrome?.setBuffering(buf, pct)
                            }
                            val vodStartupSettled = AtomicBoolean(false)
                            val vodTrackGraceUsed = AtomicBoolean(false)
                            val vodStartupTimeoutTask = arrayOfNulls<Runnable>(1)
                            ready.setOnVideoOutputListener(
                                object : MoviePlayer.OnVideoOutputListener {
                                    override fun onFileOpened(mp: MoviePlayer) {
                                        if (!isActiveSession()) return
                                        outputState.onFileOpened()
                                    }

                                    override fun onVideoTrackPresence(
                                        mp: MoviePlayer,
                                        hasVideoTrack: Boolean,
                                    ) {
                                        if (!isActiveSession()) return
                                        outputState.onVideoTrackPresence(
                                            hasVideoTrack,
                                            SystemClock.elapsedRealtime(),
                                        )
                                        syncChromeLoadingForOutputState(
                                            a,
                                            ready,
                                            outputState,
                                            activeSurface[0],
                                        )
                                        maybeRecordLiveSuccess(
                                            a,
                                            s,
                                            ep,
                                            ready,
                                            outputState,
                                            latestVideoWidth[0],
                                            latestVideoHeight[0],
                                            liveSuccessRecorded,
                                        )
                                    }

                                    override fun onFirstFrameRendered(
                                        mp: MoviePlayer,
                                        renderedSurface: Surface?,
                                        firstFrameMs: Long,
                                    ) {
                                        if (!isActiveSession()) return
                                        vodStartupSettled.set(true)
                                        vodStartupTimeoutTask[0]?.let { a.ui.removeCallbacks(it) }
                                        a.playerChrome?.quietStartup = false
                                        TvWatchedEpisodeStill.afterFirstFrame(
                                            a,
                                            s,
                                            v,
                                            ep,
                                            surface,
                                            mp,
                                            sessionId,
                                        )
                                        val surfId =
                                            if (renderedSurface == null) 0
                                            else System.identityHashCode(renderedSurface)
                                        outputState.onFirstFrameRendered(surfId, firstFrameMs)
                                        syncChromeLoadingForOutputState(
                                            a,
                                            ready,
                                            outputState,
                                            activeSurface[0],
                                        )
                                        maybeRecordLiveSuccess(
                                            a,
                                            s,
                                            ep,
                                            ready,
                                            outputState,
                                            latestVideoWidth[0],
                                            latestVideoHeight[0],
                                            liveSuccessRecorded,
                                        )
                                    }

                                    override fun onVideoDecoderStartupStalled(mp: MoviePlayer) {
                                        if (!isActiveSession() ||
                                            a.prepared ||
                                            "live" == s.key ||
                                            a.playerChrome == null
                                        ) {
                                            return
                                        }
                                        a.playerChrome?.setTerminalError(
                                            "硬件解码启动失败，切换软解后仍未出画。请切换解码或换线。",
                                        )
                                        showControls(a, true)
                                    }

                                    override fun onVideoOutputUnconfirmed(
                                        mp: MoviePlayer,
                                        reason: String,
                                    ) {
                                        if (!isActiveSession()) return
                                        outputState.onVideoOutputUnconfirmed()
                                        syncChromeLoadingForOutputState(
                                            a,
                                            ready,
                                            outputState,
                                            activeSurface[0],
                                        )
                                    }

                                    override fun onVideoOutputConfigured(
                                        mp: MoviePlayer,
                                        surf: Surface?,
                                        configured: Boolean,
                                    ) {
                                        if (!isActiveSession()) return
                                        val surfId =
                                            if (surf == null) 0 else System.identityHashCode(surf)
                                        outputState.onMpvVoConfigured(
                                            surfId,
                                            configured,
                                            SystemClock.elapsedRealtime(),
                                        )
                                        syncChromeLoadingForOutputState(
                                            a,
                                            ready,
                                            outputState,
                                            activeSurface[0],
                                        )
                                    }
                                },
                            )
                            ready.setOnPreparedListener { mp ->
                                if (!isActiveSession()) return@setOnPreparedListener
                                a.prepared = true
                                vodStartupSettled.set(true)
                                vodStartupTimeoutTask[0]?.let { a.ui.removeCallbacks(it) }
                                CrashReportStore.notePlayerState(
                                    a,
                                    CrashReportStore.ExitPhase.PLAYER_PREPARED,
                                )
                                a.historyFallbackInFlight = false
                                a.historyFallbackBookmark = null
                                val hdr = mp.isHdrVideo()
                                val hdrSurface = hdr && surface.usesSurfaceView()
                                surface.setHdrContent(hdr)
                                surface.setFrameRate(mp.getVideoFrameRate())
                                VideoOutput.setWindowHdrMode(a, hdrSurface)
                                val nowMs = SystemClock.elapsedRealtime()
                                outputState.onForegroundChanged(a.foreground, nowMs)
                                outputState.onDecoderPrepared(nowMs, a.foreground)
                                val knownVideoTrack = mp.hasConfirmedVideoTrack()
                                if (knownVideoTrack != null) {
                                    outputState.onVideoTrackPresence(
                                        knownVideoTrack,
                                        SystemClock.elapsedRealtime(),
                                    )
                                }
                                a.playerChrome?.setHdrSurfaceActive(hdrSurface)
                                syncChromeLoadingForOutputState(
                                    a,
                                    ready,
                                    outputState,
                                    activeSurface[0],
                                )
                                maybeRecordLiveSuccess(
                                    a,
                                    s,
                                    ep,
                                    ready,
                                    outputState,
                                    latestVideoWidth[0],
                                    latestVideoHeight[0],
                                    liveSuccessRecorded,
                                )
                                a.playing = a.foreground && playWhenPrepared
                                try {
                                    if (a.playing) {
                                        mp.start()
                                    } else {
                                        mp.pause()
                                        updatePlaybackScreenOn(a, false)
                                    }
                                } catch (startErr: Exception) {
                                    handleRecoverablePlaybackException(
                                        a,
                                        ticket,
                                        sessionId,
                                        ready,
                                        s,
                                        v,
                                        ep,
                                        "onPrepared.start",
                                        startErr,
                                    )
                                    return@setOnPreparedListener
                                }
                                controls.prepared()
                                com.poixtig.kino.core.KinoPlaybackStateStore.onPlaybackStatus(
                                    isPlaying = a.playing,
                                    isBuffering = false,
                                )
                                com.poixtig.kino.core.KinoPlaybackStateStore.onSpeedAndAspect(
                                    speed = controls.effectivePlaybackSpeed(),
                                    aspectMode = com.poixtig.kino.core.KinoSettingsRepository.current(a).aspectMode,
                                )
                                if ("live" != s.key &&
                                    a.foreground &&
                                    !ep.media.optBoolean("_dvColorWarned")
                                ) {
                                    val dvEpName = ep.media.optString("_episodeName", ep.name ?: "")
                                    val dvLineName =
                                        ep.media.optString("_lineName", a.activeLine?.name ?: "")
                                    if (MoviePlayer.looksLikeTranscodedDolbyVisionColorRisk(
                                            dvEpName,
                                            dvLineName,
                                            mp.activeVideoMimeType(),
                                        )
                                    ) {
                                        try {
                                            ep.media.put("_dvColorWarned", true)
                                        } catch (_: Exception) {
                                        }
                                        a.toast(
                                            "纯杜比视界片源经转码易偏色，建议选 HDR10 / SDR / DV+HDR 片源",
                                        )
                                    }
                                }
                                savePlaybackHistoryOnPrepared(a)
                                a.playStatus?.text =
                                    if (a.playing) {
                                        if ("live" == s.key) {
                                            if (a.isTvDevice()) {
                                                "正在直播 · 上下换台 · 菜单键工具条"
                                            } else {
                                                "正在直播 · 单击显示选台工具栏"
                                            }
                                        } else {
                                            if (a.isTvDevice()) {
                                                "正在播放 · 确认暂停 · 上下键显示工具条"
                                            } else {
                                                "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量"
                                            }
                                        }
                                    } else {
                                        if (a.isTvDevice()) {
                                            "已暂停 · 按确认继续"
                                        } else {
                                            "已暂停 · 双击继续"
                                        }
                                    }
                                clock(a, ticket, sessionId, surface, activeSurface, s, v, ep)
                                if (a.changingMiniEpisode) {
                                    a.changingMiniEpisode = false
                                    minimizePlayback(a)
                                } else if (a.playing) {
                                    if (a.playerLocked) {
                                        showControls(a, false)
                                    } else if ("live" == s.key) {
                                        showControls(a, false)
                                        val chanPrefix =
                                            a.liveSession?.let { "${it.index + 1} · " } ?: ""
                                        a.toast("频道 $chanPrefix${v.title}")
                                    } else {
                                        scheduleHide(a)
                                    }
                                }
                            }
                            ready.setOnVideoSizeChangedListener { mp, w, h ->
                                if (ticket == a.generation &&
                                    sessionId == a.playbackSessionId &&
                                    a.player === ready
                                ) {
                                    latestVideoWidth[0] = w
                                    latestVideoHeight[0] = h
                                    if (w > 0 && h > 0) {
                                        outputState.onVideoTrackPresence(
                                            true,
                                            SystemClock.elapsedRealtime(),
                                        )
                                    }
                                    if (w > 0 && h > 0 && mp.isHdrVideo()) {
                                        val hdrSurface = surface.usesSurfaceView()
                                        surface.setHdrContent(true)
                                        VideoOutput.setWindowHdrMode(a, hdrSurface)
                                        a.playerChrome?.setHdrSurfaceActive(hdrSurface)
                                    }
                                    controls.resize(w, h)
                                    maybeRecordLiveSuccess(
                                        a,
                                        s,
                                        ep,
                                        ready,
                                        outputState,
                                        w,
                                        h,
                                        liveSuccessRecorded,
                                    )
                                }
                            }
                            ready.setOnCompletionListener { _ ->
                                if (ticket != a.generation ||
                                    sessionId != a.playbackSessionId ||
                                    a.player !== ready
                                ) {
                                    return@setOnCompletionListener
                                }
                                outputState.onCompleted()
                                updatePlaybackScreenOn(a, false)
                                a.markerHost?.abort()
                                val curPos = ready.getCurrentPosition()
                                var curDur = ready.getDuration()
                                val bmDur = a.playingBookmark?.duration ?: 0
                                if (curDur <= 0 && bmDur > 0) {
                                    curDur = bmDur
                                }
                                val eofRetries =
                                    maxOf(
                                        ep.media.optInt("_eofReconnectCount", 0),
                                        a.activeEpisode?.media?.optInt("_eofReconnectCount", 0)
                                            ?: 0,
                                    )
                                val retryLine = a.activeLine
                                val retryEp = a.activeEpisode
                                if (MoviePlayer.isPrematureProgressiveEnd(
                                        "live" == s.key,
                                        curPos,
                                        curDur,
                                    ) && eofRetries < 3 && retryLine != null && retryEp != null
                                ) {
                                    try {
                                        ep.media.put("_eofReconnectCount", eofRetries + 1)
                                        retryEp.media?.put("_eofReconnectCount", eofRetries + 1)
                                    } catch (_: Exception) {
                                    }
                                    a.resumeAt = curPos
                                    a.toast("网络波动，正在断点续连…")
                                    a.playStatus?.text = "网络中断，正在断点续连…"
                                    a.ui.postDelayed(
                                        {
                                            if (ticket == a.generation &&
                                                sessionId == a.playbackSessionId &&
                                                !a.isFinishing
                                            ) {
                                                resolveWithinPlayRequest(a, s, v, retryLine, retryEp)
                                            }
                                        },
                                        450L,
                                    )
                                    return@setOnCompletionListener
                                }
                                a.playingBookmark?.let { bm ->
                                    if (curDur > 0) {
                                        bm.duration = curDur
                                        bm.position = maxOf(bm.position, curDur)
                                    } else if (bm.position <= 0) {
                                        bm.position = 1000
                                    }
                                }
                                if (a.pendingHistoryMigration?.matchesSavedBookmark(a.playingBookmark) ==
                                    true
                                ) {
                                    tryCommitPendingHistoryMigration(a, true)
                                } else {
                                    savePlaybackHistory(a, true)
                                }
                                a.playing = false
                                stopEmbySession(a)
                                a.playStatus?.text = "播放结束"
                                controls.completed()
                            }
                            ready.setOnErrorListener { mp, what, _ ->
                                if (ticket != a.generation ||
                                    sessionId != a.playbackSessionId ||
                                    a.player !== ready
                                ) {
                                    return@setOnErrorListener true
                                }
                                a.markerHost?.abort()
                                val currentPos = mp.getCurrentPosition()
                                val preservedResumePos =
                                    if (currentPos > 0) currentPos else maxOf(0, a.resumeAt)
                                val failedExtLoopPort = extractExternalLoopbackPort(ep.url)
                                if (failedExtLoopPort > 0 && what in 2000 until 3000) {
                                    markLoopbackPortUnreachable(failedExtLoopPort)
                                    if (tryAdvanceQualityOrLiveStream(a, ticket, s, v, ep)) {
                                        return@setOnErrorListener true
                                    }
                                }
                                val isIsoSourceForFallback =
                                    mp.isIsoMounted() ||
                                        ep.media.optBoolean("_detectedIso") ||
                                        isIsoEpisode(ep, MediaOptions.mime(ep.media))
                                val mpvReadyForIso = MpvPlayer.isAvailable()
                                val isoFatalCode =
                                    PlaybackFailure.isContainerOrDecoderFatal(what) ||
                                        what == PlaybackException.ERROR_CODE_UNSPECIFIED
                                val isoExoFallbackEligible =
                                    isIsoSourceForFallback &&
                                        mp !is MpvPlayer &&
                                        mp !is SystemPlayer &&
                                        mpvReadyForIso &&
                                        !ep.media.optBoolean("_exoToMpvFallback") &&
                                        !ep.media.optBoolean("_mpvFallback") &&
                                        isoFatalCode
                                if (isIsoSourceForFallback &&
                                    isoFatalCode &&
                                    !isoExoFallbackEligible
                                ) {
                                    AppLog.w(
                                        "Playback",
                                        "ISO Exo->MPV fallback skipped: code=$what" +
                                            " mpvAvail=$mpvReadyForIso" +
                                            " exoToMpv=${ep.media.optBoolean("_exoToMpvFallback")}" +
                                            " mpvFb=${ep.media.optBoolean("_mpvFallback")}",
                                    )
                                }
                                if (isoExoFallbackEligible) {
                                    try {
                                        KinoPlaybackEngineRouter.markExoToMpvFallback(ep.media)
                                    } catch (_: Exception) {
                                    }
                                    AppLog.w(
                                        "Playback",
                                        "ExoPlayer ISO fatal error (code=$what), falling back to MPV",
                                    )
                                    relaunchPlayerPage(
                                        a,
                                        ticket,
                                        sessionId,
                                        s,
                                        v,
                                        ep,
                                        playWhenPrepared,
                                        preservedResumePos,
                                        "Media3 蓝光解码异常，正在自动切换 MPV 内核续播…",
                                    )
                                    return@setOnErrorListener true
                                }
                                val skipIsoContainerReResolve =
                                    isIsoSourceForFallback &&
                                        what ==
                                            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                                val curLine = a.activeLine
                                val curEp = a.activeEpisode
                                if (!skipIsoContainerReResolve &&
                                    curLine != null &&
                                    curEp != null &&
                                    shouldFreshReResolveOriginalLine(
                                        s,
                                        curLine,
                                        ep,
                                        a.prepared,
                                        currentPos,
                                        a.historyFallbackBookmark,
                                    ) &&
                                    curEp.media?.optBoolean("_freshReResolve", false) != true
                                ) {
                                    try {
                                        ep.media.put("_freshReResolve", true)
                                        curEp.media?.put("_freshReResolve", true)
                                    } catch (_: Exception) {
                                    }
                                    triggerFreshOriginalLineReResolve(
                                        a,
                                        ticket,
                                        s,
                                        v,
                                        curLine,
                                        curEp,
                                        preservedResumePos,
                                    )
                                    return@setOnErrorListener true
                                }
                                if ("live" != s.key &&
                                    what in 2000 until 3000 &&
                                    currentPos > 0 &&
                                    curLine != null &&
                                    curEp != null
                                ) {
                                    val ioRetries =
                                        maxOf(
                                            ep.media.optInt("_ioReconnectCount", 0),
                                            curEp.media?.optInt("_ioReconnectCount", 0) ?: 0,
                                        )
                                    if (ioRetries < 2) {
                                        try {
                                            ep.media.put("_ioReconnectCount", ioRetries + 1)
                                            curEp.media?.put("_ioReconnectCount", ioRetries + 1)
                                        } catch (_: Exception) {
                                        }
                                        a.resumeAt = preservedResumePos
                                        a.toast("连接波动，正在刷新播放链接并续播…")
                                        a.playStatus?.text = "连接波动，正在刷新播放链接…"
                                        a.ui.postDelayed(
                                            {
                                                if (ticket == a.generation &&
                                                    sessionId == a.playbackSessionId &&
                                                    !a.isFinishing
                                                ) {
                                                    resolveWithinPlayRequest(
                                                        a,
                                                        s,
                                                        v,
                                                        curLine,
                                                        curEp,
                                                    )
                                                }
                                            },
                                            500L,
                                        )
                                        return@setOnErrorListener true
                                    }
                                }
                                if (mp is SystemPlayer &&
                                    !ep.media.optBoolean("_systemErrorFallback")
                                ) {
                                    try {
                                        ep.media.put("_systemErrorFallback", true)
                                    } catch (_: Exception) {
                                    }
                                    relaunchPlayerPage(
                                        a,
                                        ticket,
                                        sessionId,
                                        s,
                                        v,
                                        ep,
                                        playWhenPrepared,
                                        preservedResumePos,
                                        "系统播放器不支持该格式，正在切换内置解码内核…",
                                    )
                                    return@setOnErrorListener true
                                }
                                if (mp is MpvPlayer &&
                                    !ep.media.optBoolean("_mpvFallback") &&
                                    !ep.media.optBoolean("_exoToMpvFallback")
                                ) {
                                    try {
                                        ep.media.put("_mpvFallback", true)
                                    } catch (_: Exception) {
                                    }
                                    relaunchPlayerPage(
                                        a,
                                        ticket,
                                        sessionId,
                                        s,
                                        v,
                                        ep,
                                        playWhenPrepared,
                                        preservedResumePos,
                                        "MPV 播放异常，正在切换 Media3 内核…",
                                    )
                                    return@setOnErrorListener true
                                }
                                if (PlaybackFailure.decoderFallback(what) &&
                                    (a.prefs?.getInt(Prefs.DECODER_MODE, 0) ?: 0) == 0
                                ) {
                                    if (currentPos >= 5000 &&
                                        !ep.media.optBoolean("_hwRetry") &&
                                        !ep.media.optBoolean("_softwareFallback") &&
                                        !ep.media.optBoolean("_systemFallback") &&
                                        !mp.isUnsupportedDolbyVisionProfile5()
                                    ) {
                                        try {
                                            ep.media.put("_hwRetry", true)
                                        } catch (_: Exception) {
                                        }
                                        relaunchPlayerPage(
                                            a,
                                            ticket,
                                            sessionId,
                                            s,
                                            v,
                                            ep,
                                            playWhenPrepared,
                                            currentPos,
                                            "解码器波动，正在重新初始化硬件解码…",
                                            250L,
                                        )
                                        return@setOnErrorListener true
                                    }
                                    if (!ep.media.optBoolean("_softwareFallback") &&
                                        !mp.isUnsupportedDolbyVisionProfile5()
                                    ) {
                                        try {
                                            ep.media.put("_softwareFallback", true)
                                            ep.media.put("_fallbackMode", mp.softFallbackMode())
                                        } catch (_: Exception) {
                                        }
                                        relaunchPlayerPage(
                                            a,
                                            ticket,
                                            sessionId,
                                            s,
                                            v,
                                            ep,
                                            playWhenPrepared,
                                            preservedResumePos,
                                            "正在尝试内置软解码…",
                                        )
                                        return@setOnErrorListener true
                                    }
                                    if (!ep.media.optBoolean("_systemFallback") &&
                                        (a.prefs?.getInt(Prefs.PLAYER_ENGINE, 0) ?: 0) != 1
                                    ) {
                                        try {
                                            ep.media.put("_systemFallback", true)
                                        } catch (_: Exception) {
                                        }
                                        relaunchPlayerPage(
                                            a,
                                            ticket,
                                            sessionId,
                                            s,
                                            v,
                                            ep,
                                            playWhenPrepared,
                                            preservedResumePos,
                                            "正在切换至系统硬件播放器…",
                                        )
                                        return@setOnErrorListener true
                                    }
                                }
                                if (tryAdvanceQualityOrLiveStream(a, ticket, s, v, ep)) {
                                    return@setOnErrorListener true
                                }
                                val next =
                                    nextLineAfterPlaybackFailure(
                                        s,
                                        v,
                                        a.activeLine,
                                        a.activeEpisode,
                                        ep,
                                    )
                                if (next != null && next.line != null && next.episode != null) {
                                    a.resumeAt = preservedResumePos
                                    val cleanNextName =
                                        TvSeriesScraper.cleanLineDisplayName(next.line.name)
                                    val switchMsg =
                                        "主线路异常，已静默切换至 ${cleanNextName.ifEmpty { next.line.name }}…"
                                    KinoPlaybackStageTracker.setStage(switchMsg)
                                    a.playStatus?.text = switchMsg
                                    a.ui.post {
                                        if (ticket == a.generation &&
                                            sessionId == a.playbackSessionId &&
                                            !a.isFinishing
                                        ) {
                                            rememberEpisodeOnBackStack(a, next.line, next.episode)
                                            resolveWithinPlayRequest(
                                                a,
                                                s,
                                                v,
                                                next.line,
                                                next.episode,
                                            )
                                        }
                                    }
                                    return@setOnErrorListener true
                                }
                                if (tryHistoryCrossSourceFailover(
                                        a,
                                        s,
                                        v,
                                        maxOf(0, mp.getCurrentPosition()),
                                        "原片源播放失败",
                                    )
                                ) {
                                    return@setOnErrorListener true
                                }
                                stopEmbySession(a)
                                clearPendingHistoryMigration(a)
                                a.prepared = false
                                a.playing = false
                                updatePlaybackScreenOn(a, false)
                                val failMsg = "${mp.getFailureMessage(what)}（$what）"
                                com.poixtig.kino.core.KinoPlaybackStateStore.onError(failMsg)
                                if (a.playerChrome != null) {
                                    a.playerChrome?.setTerminalError(failMsg)
                                } else {
                                    a.playStatus?.text = failMsg
                                }
                                showControls(a, true)
                                true
                            }
                            val stageHeadline =
                                when {
                                    "live" == s.key -> "正在缓冲直播画面…"
                                    isIsoEpisode(ep, ep.media.optString("format", "")) ->
                                        "正在挂载原盘 · 准备首帧…"
                                    else -> "正在连接媒体流 · 准备画面…"
                                }
                            a.playStatus?.text = stageHeadline
                            a.playerChrome?.setLoadingStatus(stageHeadline, null)
                            if (ready.javaClass == MoviePlayer::class.java) {
                                ready.setSpeed(controls.effectivePlaybackSpeed())
                            }
                            ready.prepareForForegroundVod(
                                playWhenPrepared &&
                                    a.foreground &&
                                    !a.isLive() &&
                                    !a.isCast() &&
                                    controls.startsFromBeginning(),
                            )
                            if ("live" == s.key) {
                                val liveQs = ep.media.optJSONArray("qualities")
                                val curQIdx = ep.media.optInt("_qualityIdx", 0)
                                if (liveQs != null && curQIdx + 1 < liveQs.length()) {
                                    a.ui.postDelayed(
                                        {
                                            if (ticket == a.generation &&
                                                sessionId == a.playbackSessionId &&
                                                !a.prepared &&
                                                a.current?.player == true
                                            ) {
                                                tryAdvanceQualityOrLiveStream(a, ticket, s, v, ep)
                                            }
                                        },
                                        7500L,
                                    )
                                }
                            } else {
                                val isIsoVod = isIsoEpisode(ep, ep.media.optString("format", ""))
                                val alreadyTimedFallback =
                                    LAST_VOD_TIMEOUT_FALLBACK_TICKET.get() == ticket
                                val vodFallbackMs =
                                    PlaybackFailure.vodStartupFallbackTimeoutMs(
                                        false,
                                        isIsoVod,
                                        s.isNetdiskSite(),
                                        alreadyTimedFallback,
                                    )
                                if (vodFallbackMs > 0L) {
                                    val activeCacheUrl = resolvedPlayUrl
                                    val watchdog =
                                        StartupWatchdog(
                                            SystemClock.elapsedRealtime(),
                                            MediaDiskCache.totalUpstreamBytes(),
                                        )
                                    vodStartupTimeoutTask[0] = Runnable {
                                        if (vodStartupSettled.get() ||
                                            a.prepared ||
                                            outputState.frameState ==
                                                PlaybackOutputState.VideoFrameState.FIRST_FRAME_RENDERED
                                        ) {
                                            return@Runnable
                                        }
                                        if (ticket != a.generation ||
                                            sessionId != a.playbackSessionId ||
                                            a.current?.player != true ||
                                            a.playerChrome?.terminalError == true
                                        ) {
                                            return@Runnable
                                        }
                                        val curPlayer = a.player
                                        if (curPlayer != null &&
                                            (curPlayer.isPlaying() ||
                                                curPlayer.getCurrentPosition() > 0)
                                        ) {
                                            vodStartupSettled.set(true)
                                            return@Runnable
                                        }
                                        val trackConfirmed =
                                            curPlayer?.hasConfirmedVideoTrack() == true
                                        val liveSpeedBps =
                                            curPlayer?.let {
                                                maxOf(0L, it.networkSpeedBytesPerSec())
                                            } ?: 0L
                                        val decision =
                                            watchdog.tick(
                                                SystemClock.elapsedRealtime(),
                                                MediaDiskCache.totalUpstreamBytes(),
                                                liveSpeedBps,
                                                0L,
                                                trackConfirmed,
                                            )
                                        if (!decision.shouldFallback) {
                                            vodStartupTimeoutTask[0]?.let {
                                                a.ui.postDelayed(
                                                    it,
                                                    StartupWatchdog.TICK_INTERVAL_MS,
                                                )
                                            }
                                            return@Runnable
                                        }
                                        if (trackConfirmed &&
                                            vodTrackGraceUsed.compareAndSet(false, true)
                                        ) {
                                            AppLog.i(
                                                "PlaybackController",
                                                "VOD startup watchdog deferred +5s (video track confirmed)",
                                            )
                                            vodStartupTimeoutTask[0]?.let {
                                                a.ui.postDelayed(it, 5000L)
                                            }
                                            return@Runnable
                                        }
                                        if (LAST_VOD_TIMEOUT_FALLBACK_TICKET.getAndSet(ticket) !=
                                            ticket
                                        ) {
                                            KinoRustStreamEngine.cancelSessionByUrl(activeCacheUrl)
                                            MediaDiskCache.currentInstance()
                                                ?.cancelSessionByUrl(activeCacheUrl)
                                            val nextVod =
                                                nextLineAfterPlaybackFailure(
                                                    s,
                                                    v,
                                                    a.activeLine,
                                                    a.activeEpisode,
                                                    ep,
                                                )
                                            if (nextVod != null && nextVod.line != null && nextVod.episode != null) {
                                                val nextLabel =
                                                    TvSeriesScraper.cleanLineDisplayName(
                                                        nextVod.line.name,
                                                    )
                                                val msg =
                                                    "${decision.reason}，已切换至 ${nextLabel.ifEmpty { nextVod.line.name }}…"
                                                AppLog.w(
                                                    "PlaybackController",
                                                    "VOD startup watchdog fallback (${decision.reason}) -> ${nextVod.line.name}",
                                                )
                                                KinoPlaybackStageTracker.setStage(msg)
                                                a.playStatus?.text = msg
                                                rememberEpisodeOnBackStack(
                                                    a,
                                                    nextVod.line,
                                                    nextVod.episode,
                                                )
                                                resolveWithinPlayRequest(
                                                    a,
                                                    s,
                                                    v,
                                                    nextVod.line,
                                                    nextVod.episode,
                                                )
                                            }
                                        }
                                    }
                                    vodStartupTimeoutTask[0]?.let {
                                        a.ui.postDelayed(it, StartupWatchdog.TICK_INTERVAL_MS)
                                    }
                                }
                            }
                        } catch (attachErr: Exception) {
                            handleRecoverablePlaybackException(
                                a,
                                ticket,
                                sessionId,
                                ready,
                                s,
                                v,
                                ep,
                                "uiAttach",
                                attachErr,
                            )
                        }
                    }
                } catch (ex: Throwable) {
                    AppLog.w("PlaybackController", "player init failed", ex)
                    safeReleasePlayer(candidate)
                    a.ui.post {
                        if (ticket == a.generation && sessionId == a.playbackSessionId) {
                            clearPendingHistoryMigration(a)
                            val failMsg = a.message(ex)
                            if (a.playerChrome != null) {
                                a.playerChrome?.setTerminalError(failMsg)
                            } else {
                                a.playStatus?.text = failMsg
                            }
                            showControls(a, true)
                        }
                    }
                }
            }
        }
        surface.listen(
            object : VideoOutput.Listener {
                override fun available(value: Surface) {
                    activeSurface[0] = value
                    if (ticket != a.generation || sessionId != a.playbackSessionId) return
                    val outState = a.playbackOutputState
                    if (outState != null && outState.sessionId == sessionId) {
                        outState.onSurfaceAttached(
                            if (value == null) 0 else System.identityHashCode(value),
                            value != null && value.isValid,
                            SystemClock.elapsedRealtime(),
                        )
                    }
                    val currentPlayer = a.player
                    if (currentPlayer != null) {
                        try {
                            currentPlayer.setSurface(value)
                            if (surface.width > 0 && surface.height > 0) {
                                currentPlayer.setSurfaceSize(surface.width, surface.height)
                            }
                        } catch (surfaceErr: Exception) {
                            handleRecoverablePlaybackException(
                                a,
                                ticket,
                                sessionId,
                                currentPlayer,
                                s,
                                v,
                                ep,
                                "surface.available",
                                surfaceErr,
                            )
                        }
                        return
                    }
                    launchPlayerInit.run()
                }

                override fun resized(width: Int, height: Int) {
                    val currentPlayer = a.player
                    if (ticket == a.generation &&
                        sessionId == a.playbackSessionId &&
                        currentPlayer != null
                    ) {
                        try {
                            currentPlayer.setSurfaceSize(width, height)
                        } catch (resizeErr: Exception) {
                            handleRecoverablePlaybackException(
                                a,
                                ticket,
                                sessionId,
                                currentPlayer,
                                s,
                                v,
                                ep,
                                "surface.resized",
                                resizeErr,
                            )
                        }
                    }
                }

                override fun destroyed() {
                    activeSurface[0] = null
                    if (ticket != a.generation || sessionId != a.playbackSessionId) return
                    val outState = a.playbackOutputState
                    if (outState != null && outState.sessionId == sessionId) {
                        outState.onSurfaceDestroyed(SystemClock.elapsedRealtime())
                    }
                    val currentPlayer = a.player
                    if (currentPlayer != null) {
                        try {
                            currentPlayer.setSurface(null)
                        } catch (detachErr: Exception) {
                            AppLog.w(
                                "PlaybackController",
                                "surface.destroyed setSurface(null) failed",
                                detachErr,
                            )
                        }
                    }
                }
            },
        )
        if (!useSystemBackend) {
            launchPlayerInit.run()
        }
        if (quiet) {
            showControls(a, false)
        } else {
            controls.timeline.requestFocus()
            if ("live" == s.key) showControls(a, false)
        }
    }

    @JvmStatic
    fun setPlayerLocked(a: MainActivity, locked: Boolean) {
        KinoPlaybackHudController.setPlayerLocked(a, locked)
    }

    @JvmStatic
    fun setUnlockButtonVisible(a: MainActivity, visible: Boolean, autoHide: Boolean) {
        KinoPlaybackHudController.setUnlockButtonVisible(a, visible, autoHide)
    }

    @JvmStatic
    fun toggleUnlockButton(a: MainActivity) {
        KinoPlaybackHudController.toggleUnlockButton(a)
    }

    @JvmStatic
    fun revealLockedHint(a: MainActivity) {
        KinoPlaybackHudController.revealLockedHint(a)
    }

    @JvmStatic
    @JvmOverloads
    fun showControls(a: MainActivity, visible: Boolean, progressOnly: Boolean = false) {
        KinoPlaybackHudController.showControls(a, visible, progressOnly)
    }

    @JvmStatic
    fun scheduleHide(a: MainActivity) {
        KinoPlaybackHudController.scheduleHide(a)
    }

    @JvmStatic
    fun safeReleasePlayer(mp: MoviePlayer?) {
        KinoPlaybackHelper.safeReleasePlayer(mp)
    }

    @JvmStatic
    fun safeCurrentPosition(mp: MoviePlayer?): Int = KinoPlaybackHelper.safeCurrentPosition(mp)

    @JvmStatic
    fun isMpvVoConfigured(mp: MoviePlayer?, currentSurface: Surface?): Boolean {
        val mpv = mp as? MpvPlayer ?: return false
        return if (currentSurface != null) {
            mpv.isVoConfiguredForSurface(currentSurface)
        } else {
            mpv.isVoConfigured()
        }
    }

    /**
     * Pure-JVM production bridge from the 1Hz playback clock into [PlayerChrome.OverlayState] so
     * unit tests execute the exact same clock-to-overlay contract as Android runtime.
     */
    @JvmStatic
    internal fun stepClockOutputOverlay(
        outputState: PlaybackOutputState,
        overlayState: PlayerChrome.OverlayState,
        nowMs: Long,
        foreground: Boolean,
        mpvVoConfigured: Boolean,
        prepared: Boolean,
    ): PlaybackOutputState.WatchdogAction =
        KinoPlaybackClockController.stepClockOutputOverlay(
            outputState,
            overlayState,
            nowMs,
            foreground,
            mpvVoConfigured,
            prepared,
        )

    private fun syncChromeLoadingForOutputState(
        a: MainActivity,
        ready: MoviePlayer,
        outputState: PlaybackOutputState,
        currentSurface: Surface?,
    ) {
        KinoPlaybackClockController.syncChromeLoadingForOutputState(
            a,
            ready,
            outputState,
            currentSurface,
        )
    }

    private fun maybeRecordLiveSuccess(
        a: MainActivity,
        s: Cms.Site,
        ep: Cms.Episode,
        mp: MoviePlayer,
        outputState: PlaybackOutputState,
        w: Int,
        h: Int,
        recordedFlag: BooleanArray,
    ) {
        KinoPlaybackClockController.maybeRecordLiveSuccess(
            a,
            s,
            ep,
            mp,
            outputState,
            w,
            h,
            recordedFlag,
        )
    }

    private fun handleRecoverablePlaybackException(
        a: MainActivity,
        ticket: Int,
        sessionId: Int,
        failedPlayer: MoviePlayer,
        s: Cms.Site,
        v: Cms.Video,
        ep: Cms.Episode,
        phase: String,
        error: Exception,
    ) {
        KinoPlaybackClockController.handleRecoverablePlaybackException(
            a,
            ticket,
            sessionId,
            failedPlayer,
            s,
            v,
            ep,
            phase,
            error,
        )
    }

    @JvmStatic
    internal fun clock(
        a: MainActivity,
        ticket: Int,
        sessionId: Int,
        surface: VideoOutput?,
        activeSurface: Array<out Surface?>?,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
    ) {
        @Suppress("UNCHECKED_CAST")
        KinoPlaybackClockController.clock(a, ticket, sessionId, surface, activeSurface as Array<Surface>?, s, v, ep)
    }

    @JvmStatic
    fun togglePlayback(a: MainActivity) {
        KinoPlaybackSeekController.togglePlayback(a)
    }

    @JvmStatic
    fun shouldUseLightSeekCapsule(
        tvDevice: Boolean,
        modernTv: Boolean,
        controlsVisible: Boolean,
        progressOnlyMode: Boolean,
    ): Boolean =
        KinoPlaybackSeekController.shouldUseLightSeekCapsule(
            tvDevice,
            modernTv,
            controlsVisible,
            progressOnlyMode,
        )

    @JvmStatic
    fun isDedicatedSeekKey(keyCode: Int): Boolean =
        KinoPlaybackSeekController.isDedicatedSeekKey(keyCode)

    @JvmStatic
    fun beginSeek(a: MainActivity, direction: Int) {
        KinoPlaybackSeekController.beginSeek(a, direction)
    }

    @JvmStatic
    fun previewSeek(a: MainActivity) {
        KinoPlaybackSeekController.previewSeek(a)
    }

    @JvmStatic
    fun finishSeek(a: MainActivity, commit: Boolean) {
        finishSeek(a, commit, false)
    }

    private fun finishSeek(a: MainActivity, commit: Boolean, releasedRemoteKey: Boolean) {
        KinoPlaybackEntryAndTeardown.finishSeek(a, commit, releasedRemoteKey)
    }

    @JvmStatic
    fun tryAdvanceQualityOrLiveStream(
        a: MainActivity,
        ticket: Int,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
    ): Boolean {
        if (s == null || v == null || ep == null) return false
        return KinoPlaybackSessionLifecycle.tryAdvanceQualityOrLiveStream(a, ticket, s, v, ep)
    }

    @JvmStatic
    fun applyCandidateHeaders(s: Cms.Site?, ep: Cms.Episode?, qObj: JSONObject?) {
        KinoPlaybackHelper.applyCandidateHeaders(s, ep, qObj)
    }

    @JvmStatic
    fun notifyPendingHistoryMigrationSeek(a: MainActivity, targetPosMs: Int) {
        KinoPlaybackHelper.notifyPendingHistoryMigrationSeek(a, targetPosMs)
    }

    @JvmStatic
    fun safePlaybackSpeed(player: MoviePlayer?): Float =
        KinoPlaybackHelper.safePlaybackSpeed(player)

    @JvmStatic
    fun observePendingHistoryMigration(a: MainActivity): Boolean =
        KinoPlaybackHelper.observePendingHistoryMigration(a)

    @JvmStatic
    fun tryCommitPendingHistoryMigration(
        a: MainActivity,
        completedInForeground: Boolean,
    ): Boolean = KinoPlaybackHelper.tryCommitPendingHistoryMigration(a, completedInForeground)

    @JvmStatic
    fun savePlaybackHistoryOnPrepared(a: MainActivity) {
        KinoPlaybackSessionLifecycle.savePlaybackHistoryOnPrepared(a)
    }

    @JvmStatic
    fun savePlaybackHistory(a: MainActivity, force: Boolean) {
        KinoPlaybackSessionLifecycle.savePlaybackHistory(a, force)
    }

    @JvmStatic
    fun stopEmbySession(a: MainActivity) {
        KinoPlaybackSessionLifecycle.stopEmbySession(a)
    }

    @JvmStatic
    @JvmOverloads
    fun releasePlayer(a: MainActivity, preserveDanmuScope: Boolean = false) {
        KinoPlaybackStageTracker.reset()
        KinoPlaybackEntryAndTeardown.releasePlayer(a, preserveDanmuScope)
    }

    @JvmStatic
    fun updatePlaybackScreenOn(a: MainActivity, wantsPlayback: Boolean) {
        KinoPlaybackEntryAndTeardown.updatePlaybackScreenOn(a, wantsPlayback)
    }

    /**
     * Policy for HUD visibility on TV pause/resume toggle: clicking pause on TV keeps the frame
     * clean without popping up top/bottom toolbars or timeline HUD.
     */
    @JvmStatic
    fun shouldShowHudOnPauseToggle(
        tvDevice: Boolean,
        controlsAlreadyVisible: Boolean,
        nowPlaying: Boolean,
    ): Boolean =
        KinoPlaybackKeyDispatcher.shouldShowHudOnPauseToggle(
            tvDevice,
            controlsAlreadyVisible,
            nowPlaying,
        )

    @JvmStatic
    fun finishSeekFromRemoteKey(a: MainActivity, event: KeyEvent?) {
        if (event != null) finishSeek(a, !event.isCanceled, true)
    }

    @JvmStatic
    fun dispatchPlaybackKey(a: MainActivity, event: KeyEvent?): Boolean =
        event != null && KinoPlaybackKeyDispatcher.dispatchPlaybackKey(a, event)
}
