// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import android.os.SystemClock
import android.view.Surface
import com.poixtig.kino.*
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Handles [MoviePlayer.OnVideoOutputListener] events during an active playback session,
 * bridging file-open, track-presence, first-frame, stall, and VO-config callbacks into
 * [PlaybackOutputState] and [KinoPlaybackClockController].
 */
internal class KinoPlaybackVideoOutputListener(
    private val a: MainActivity,
    private val s: Cms.Site,
    private val v: Cms.Video,
    private val ep: Cms.Episode,
    private val surface: VideoOutput,
    private val ready: MoviePlayer,
    private val sessionId: Int,
    private val outputState: PlaybackOutputState,
    private val activeSurface: Array<Surface?>,
    private val latestVideoWidth: IntArray,
    private val latestVideoHeight: IntArray,
    private val liveSuccessRecorded: BooleanArray,
    private val vodStartupSettled: AtomicBoolean,
    private val vodStartupTimeoutTask: Array<Runnable?>,
    private val isActiveSession: () -> Boolean,
) : MoviePlayer.OnVideoOutputListener {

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
        KinoPlaybackClockController.syncChromeLoadingForOutputState(
            a,
            ready,
            outputState,
            activeSurface[0],
        )
        KinoPlaybackClockController.maybeRecordLiveSuccess(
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
        KinoPlaybackClockController.syncChromeLoadingForOutputState(
            a,
            ready,
            outputState,
            activeSurface[0],
        )
        KinoPlaybackClockController.maybeRecordLiveSuccess(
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
        PlaybackController.showControls(a, true)
    }

    override fun onVideoOutputUnconfirmed(
        mp: MoviePlayer,
        reason: String,
    ) {
        if (!isActiveSession()) return
        outputState.onVideoOutputUnconfirmed()
        KinoPlaybackClockController.syncChromeLoadingForOutputState(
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
        KinoPlaybackClockController.syncChromeLoadingForOutputState(
            a,
            ready,
            outputState,
            activeSurface[0],
        )
    }
}
