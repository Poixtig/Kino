// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.playback.KinoPlaybackEngineRouter

import android.net.Uri
import android.os.SystemClock
import android.view.Surface

/**
 * 1-second playback clock, black-screen watchdog recovery, live-stream success recording, and
 * recoverable playback exception fallback extracted from [PlaybackController].
 *
 * <p>Hardens recovery paths with null-safe `ep?.media` access so a malformed episode payload can
 * never trigger a secondary NPE inside exception or fallback handling.
 */
internal object KinoPlaybackClockController {

    @JvmStatic
    fun stepClockOutputOverlay(
        outputState: PlaybackOutputState,
        overlayState: PlayerChrome.OverlayState,
        nowMs: Long,
        foreground: Boolean,
        mpvVoConfigured: Boolean,
        prepared: Boolean,
    ): PlaybackOutputState.WatchdogAction {
        outputState.onForegroundChanged(foreground, nowMs)
        val action = outputState.evaluateWatchdog(nowMs, mpvVoConfigured)
        val mode = outputState.resolveOverlayMode(mpvVoConfigured)
        overlayState.applyOutputOverlayMode(
            mode,
            PlaybackController.STALLED_NO_PICTURE_MESSAGE,
            prepared
        )
        return action
    }

    @JvmStatic
    fun syncChromeLoadingForOutputState(
        a: MainActivity?,
        ready: MoviePlayer?,
        outputState: PlaybackOutputState?,
        currentSurface: Surface?,
    ) {
        val chrome = a?.playerChrome
        if (a == null || chrome == null || outputState == null || !a.prepared) return
        val mpvVoOk = PlaybackController.isMpvVoConfigured(ready, currentSurface)
        val mode = outputState.resolveOverlayMode(mpvVoOk)
        chrome.applyOutputOverlayMode(mode, PlaybackController.STALLED_NO_PICTURE_MESSAGE)
        if (mode == PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR &&
            !a.controlsVisible
        ) {
            PlaybackController.showControls(a, true)
        }
    }

    @JvmStatic
    fun maybeRecordLiveSuccess(
        a: MainActivity?,
        s: Cms.Site?,
        ep: Cms.Episode?,
        mp: MoviePlayer?,
        outputState: PlaybackOutputState?,
        w: Int,
        h: Int,
        recordedFlag: BooleanArray?,
    ) {
        if (recordedFlag == null || recordedFlag.isEmpty() || recordedFlag[0]) return
        if (a == null || s == null || ep == null || mp == null || outputState == null) return
        val prefs = a.prefs ?: return
        if ("live" != s.key) return
        if (!outputState.shouldRecordLiveSuccess()) return
        var width = w
        var height = h
        if (outputState.videoTrack == PlaybackOutputState.VideoTrackPresence.PRESENT &&
            (width <= 0 || height <= 0)
        ) {
            width = mp.getVideoWidth()
            height = mp.getVideoHeight()
            if (width <= 0 || height <= 0) return
        }
        recordedFlag[0] = true
        val updated =
            LiveQualityPolicy.recordStreamSuccess(
                prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                ep.url,
                maxOf(0, width),
                maxOf(0, height),
                maxOf(-1L, mp.firstFrameMs).toInt(),
                System.currentTimeMillis()
            )
        prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, updated).apply()
    }

    @JvmStatic
    fun handleRecoverablePlaybackException(
        a: MainActivity?,
        ticket: Int,
        sessionId: Int,
        failedPlayer: MoviePlayer?,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
        phase: String,
        error: Exception?,
    ) {
        AppLog.w("PlaybackController", "recoverable playback exception at $phase", error)
        if (a == null ||
            ticket != a.generation ||
            sessionId != a.playbackSessionId ||
            a.isFinishing || a.isDestroyed
        ) {
            PlaybackController.safeReleasePlayer(failedPlayer)
            return
        }
        if (a.player != null && failedPlayer != null && a.player !== failedPlayer) {
            PlaybackController.safeReleasePlayer(failedPlayer)
            return
        }
        val savedPos = PlaybackController.safeCurrentPosition(failedPlayer)
        if (savedPos > 0) a.resumeAt = savedPos
        if (a.player === failedPlayer) {
            a.player = null
        }
        PlaybackController.safeReleasePlayer(failedPlayer)
        a.prepared = false
        a.playing = false
        PlaybackController.updatePlaybackScreenOn(a, false)

        val media = ep?.media
        if (media != null &&
            failedPlayer is MpvPlayer &&
            !media.optBoolean("_mpvFallback") &&
            !media.optBoolean("_exoToMpvFallback")
        ) {
            try {
                media.put("_mpvFallback", true)
            } catch (_: Exception) {
            }
            a.playStatus?.text = "MPV 启动异常，正在切换 Media3 内核…"
            postPlayerRetry(a, ticket, sessionId, s, v, ep)
            return
        }
        if (media != null &&
            failedPlayer !is MpvPlayer &&
            failedPlayer !is SystemPlayer &&
            MpvPlayer.isAvailable() &&
            !media.optBoolean("_exoToMpvFallback") &&
            !media.optBoolean("_mpvFallback") &&
            (media.optBoolean("_detectedIso") ||
                BlurayIsoProxy.isIsoSource(
                    Uri.parse(ep.url ?: ""),
                    ep.name,
                    media.optString("fileName", ""),
                    MediaOptions.mime(media)
                ))
        ) {
            try {
                KinoPlaybackEngineRouter.markExoToMpvFallback(media)
            } catch (_: Exception) {
            }
            a.playStatus?.text = "Media3 播放异常，正在自动切换 MPV 内核…"
            postPlayerRetry(a, ticket, sessionId, s, v, ep)
            return
        }
        if (media != null &&
            failedPlayer is SystemPlayer &&
            !media.optBoolean("_systemErrorFallback")
        ) {
            try {
                media.put("_systemErrorFallback", true)
                media.remove("_systemFallback")
            } catch (_: Exception) {
            }
            a.playStatus?.text = "系统播放器异常，正在切换 Media3 内核…"
            postPlayerRetry(a, ticket, sessionId, s, v, ep)
            return
        }
        PlaybackController.clearPendingHistoryMigration(a)
        val failMsg = "播放器启动异常，请重试或切换内核"
        val chrome = a.playerChrome
        if (chrome != null) {
            chrome.setTerminalError(failMsg)
        } else {
            a.playStatus?.text = failMsg
        }
        PlaybackController.showControls(a, true)
    }

    @JvmStatic
    fun clock(
        a: MainActivity,
        ticket: Int,
        sessionId: Int,
        surface: VideoOutput?,
        activeSurface: Array<Surface>?,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
    ) {
        val player = a.player
        if (ticket != a.generation ||
            sessionId != a.playbackSessionId ||
            player == null ||
            !a.prepared
        ) {
            return
        }
        PlaybackController.updateInMemoryBookmark(a)
        PlaybackController.savePlaybackHistory(a, false)
        val outputState = a.playbackOutputState
        if (outputState != null && outputState.sessionId == sessionId) {
            val nowMs = SystemClock.elapsedRealtime()
            val curSurface =
                if (activeSurface != null && activeSurface.isNotEmpty()) activeSurface[0] else null
            val mpvVoOk = PlaybackController.isMpvVoConfigured(player, curSurface)
            outputState.onForegroundChanged(a.foreground, nowMs)
            var action = outputState.evaluateWatchdog(nowMs, mpvVoOk)
            if (action == PlaybackOutputState.WatchdogAction.REBIND_SURFACE) {
                a.blackScreenRecoveryCount++
                com.poixtig.kino.media.KinoStallRecoveryPolicy.recordRecoveryAttempt(
                    sessionId,
                    "rebind_surface"
                )
                AppLog.w(
                    "PlaybackDiag",
                    "black_screen_rebind session=$sessionId attempt=${outputState.recoveryAttempts}"
                )
                if (curSurface != null && curSurface.isValid) {
                    try {
                        if (player is MpvPlayer) {
                            outputState.onMpvVoConfigured(
                                System.identityHashCode(curSurface),
                                false,
                                nowMs
                            )
                        }
                        player.setSurface(null)
                        player.setSurface(curSurface)
                        if (surface != null && surface.width > 0 && surface.height > 0) {
                            player.setSurfaceSize(surface.width, surface.height)
                        }
                    } catch (rebindErr: Exception) {
                        handleRecoverablePlaybackException(
                            a,
                            ticket,
                            sessionId,
                            player,
                            s,
                            v,
                            ep,
                            "watchdog.rebind",
                            rebindErr
                        )
                        return
                    }
                }
            } else if (action == PlaybackOutputState.WatchdogAction.FALLBACK_ONCE) {
                a.blackScreenRecoveryCount++
                com.poixtig.kino.media.KinoStallRecoveryPolicy.recordRecoveryAttempt(
                    sessionId,
                    "fallback_once"
                )
                var canFallback = false
                val media = ep?.media
                if (media != null) {
                    try {
                        if (player is MpvPlayer &&
                            !media.optBoolean("_mpvFallback") &&
                            !media.optBoolean("_exoToMpvFallback")
                        ) {
                            media.put("_mpvFallback", true)
                            canFallback = true
                        } else if (player !is MpvPlayer &&
                            player !is SystemPlayer &&
                            MpvPlayer.isAvailable() &&
                            !media.optBoolean("_exoToMpvFallback") &&
                            !media.optBoolean("_mpvFallback") &&
                            (outputState.isoSource || media.optBoolean("_videoOutputFallback"))
                        ) {
                            KinoPlaybackEngineRouter.markExoToMpvFallback(media)
                            canFallback = true
                        } else if (surface != null &&
                            surface.usesSurfaceView() &&
                            !media.optBoolean("_videoOutputFallback")
                        ) {
                            media.put("_videoOutputFallback", true)
                            canFallback = true
                        } else if (player is SystemPlayer &&
                            !media.optBoolean("_systemErrorFallback")
                        ) {
                            media.put("_systemErrorFallback", true)
                            media.remove("_systemFallback")
                            canFallback = true
                        }
                        media.put("_blackScreenRecoveryCount", a.blackScreenRecoveryCount)
                    } catch (_: Exception) {
                    }
                }
                if (canFallback) {
                    val pos = PlaybackController.safeCurrentPosition(player)
                    if (pos > 0) a.resumeAt = pos
                    AppLog.w(
                        "PlaybackDiag",
                        "black_screen_fallback session=$sessionId count=${a.blackScreenRecoveryCount}"
                    )
                    a.toast("检测到视频未出画，正在切换兼容输出续播…")
                    a.playStatus?.text = "正在切换兼容输出续播…"
                    postPlayerRetry(a, ticket, sessionId, s, v, ep)
                    return
                }
                outputState.markReportedStalled()
                action = PlaybackOutputState.WatchdogAction.REPORT_STALLED
            }
            syncChromeLoadingForOutputState(a, player, outputState, curSurface)
            if (action == PlaybackOutputState.WatchdogAction.REPORT_STALLED) {
                AppLog.w(
                    "PlaybackDiag",
                    "black_screen_stalled session=$sessionId state=${outputState.diagnosticStateName()}"
                )
                PlaybackController.showControls(a, true)
            }
        }
        try {
            a.embyReporter?.update(player.getCurrentPosition().toLong(), !player.isPlaying())
            val controls = a.playbackControls
            if (a.seekGesture.active) {
                PlaybackController.previewSeek(a)
            } else if (controls == null || !controls.isUserSeeking()) {
                val rawPos = player.getCurrentPosition()
                val displayPos = controls?.displayPosition(rawPos) ?: rawPos
                var dur = player.getDuration()
                val bookmark = a.playingBookmark
                if (dur <= 0 && bookmark != null && bookmark.duration > 0) {
                    dur = bookmark.duration
                }
                a.playerChrome?.updatePlaybackHud(displayPos, dur, a.isLive(), syncCompose = false)
                val clockView = a.playClock
                if (a.controlsVisible && clockView != null) {
                    val clockText =
                        PlaybackController.formatTime(displayPos) +
                            " / " +
                            if (dur > 0) PlaybackController.formatTime(dur)
                            else if (a.isLive()) "直播" else "--:--"
                    if (!clockText.contentEquals(clockView.text)) {
                        clockView.text = clockText
                    }
                }
                controls?.tick()
            }
            a.playerChrome?.update()
        } catch (_: Exception) {
        }
        com.poixtig.kino.media.KinoPlaybackSession.scheduleOnMain(
            sessionId,
            1000L
        ) {
            PlaybackController.clock(a, ticket, sessionId, surface, activeSurface, s, v, ep)
        }
    }

    private fun postPlayerRetry(
        a: MainActivity,
        ticket: Int,
        sessionId: Int,
        s: Cms.Site?,
        v: Cms.Video?,
        ep: Cms.Episode?,
    ) {
        a.ui.post {
            if (ticket == a.generation &&
                sessionId == a.playbackSessionId &&
                !a.isFinishing && !a.isDestroyed
            ) {
                PlaybackController.playerPage(a, s, v, ep)
            }
        }
    }
}
