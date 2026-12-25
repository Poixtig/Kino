// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import android.os.SystemClock
import android.view.Surface
import com.poixtig.kino.*

/**
 * Handles [VideoOutput.Listener] surface attach, resize, and destroy callbacks for an active
 * playback session, isolating surface lifecycle wiring from [PlaybackController.playerPage].
 */
internal class KinoPlaybackSurfaceListener(
    private val a: MainActivity,
    private val ticket: Int,
    private val sessionId: Int,
    private val surface: VideoOutput,
    private val activeSurface: Array<Surface?>,
    private val s: Cms.Site,
    private val v: Cms.Video,
    private val ep: Cms.Episode,
    private val launchPlayerInit: Runnable,
) : VideoOutput.Listener {

    override fun available(value: Surface) {
        activeSurface[0] = value
        if (ticket != a.generation || sessionId != a.playbackSessionId) return
        val outState = a.playbackOutputState
        if (outState != null && outState.sessionId == sessionId) {
            outState.onSurfaceAttached(
                System.identityHashCode(value),
                value.isValid,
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
                KinoPlaybackClockController.handleRecoverablePlaybackException(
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
                KinoPlaybackClockController.handleRecoverablePlaybackException(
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
}
