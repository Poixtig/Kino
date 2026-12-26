// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

/**
 * Pure-JVM playback output and black-screen watchdog state machine.
 * Separates file open, decoder preparation, valid surface binding, video track presence,
 * and first-frame presentation so loading dismissal, live scoring, and bounded recovery
 * never misclassify audio-only streams, paused playback, or MPV's unconfirmed output.
 */
internal class PlaybackOutputState(
    @JvmField val sessionId: Int,
    @JvmField val mpvEngine: Boolean,
    @JvmField var foreground: Boolean,
) {
    enum class VideoFrameState {
        NONE,
        FIRST_FRAME_RENDERED,
        OUTPUT_UNCONFIRMED,
        RECONFIRM_REQUIRED,
    }

    enum class VideoTrackPresence {
        UNKNOWN,
        PRESENT,
        ABSENT,
    }

    enum class FaultCategory {
        NONE,
        NETWORK_UNREACHABLE,
        TLS_HANDSHAKE_OR_CERT,
        PARSE_FAILED,
        NO_VIDEO_TRACK,
        DECODE_FAILED,
        VIDEO_TRACK_NO_FIRST_FRAME,
        SURFACE_LOST_PICTURE,
    }

    enum class WatchdogAction {
        NONE,
        REBIND_SURFACE,
        FALLBACK_ONCE,
        REPORT_STALLED,
    }

    enum class UiOverlayMode {
        INITIAL_LOADING,
        WAITING_FIRST_FRAME,
        PLAYBACK_BUFFERING,
        READY_CLEAN,
        RECOVERY_STALLED_ERROR,
    }

    companion object {
        const val INITIAL_FIRST_FRAME_GRACE_MS: Long = 4_000L
        const val REBIND_RECONFIRM_GRACE_MS: Long = 3_000L
        const val ISO_INITIAL_FIRST_FRAME_GRACE_MS: Long = 12_000L
        const val ISO_REBIND_RECONFIRM_GRACE_MS: Long = 8_000L
        const val MAX_RECOVERY_ATTEMPTS: Int = 2
    }

    @JvmField var isoSource: Boolean = false
    @JvmField var fileOpened: Boolean = false
    @JvmField var decoderPrepared: Boolean = false
    @JvmField var surfaceValid: Boolean = false
    @JvmField var surfaceIdentity: Int = 0
    @JvmField var lastAttachedSurfaceId: Int = 0
    @JvmField var voConfiguredSurfaceId: Int = 0
    @JvmField var videoTrack: VideoTrackPresence = VideoTrackPresence.UNKNOWN
    @JvmField var frameState: VideoFrameState = VideoFrameState.NONE
    @JvmField var fault: FaultCategory = FaultCategory.NONE

    @JvmField var userWantsPlay: Boolean = false
    @JvmField var playing: Boolean = false
    @JvmField @Volatile var buffering: Boolean = false
    @JvmField var completed: Boolean = false

    @JvmField var preparedAtMs: Long = 0L
    @JvmField var waitingSinceMs: Long = 0L
    @JvmField var firstFrameMs: Long = -1L
    @JvmField var recoveryAttempts: Int = 0
    @JvmField var rebindRequested: Boolean = false
    @JvmField var fallbackRequested: Boolean = false
    @JvmField var reportedStalled: Boolean = false

    fun setIsoSource(iso: Boolean) {
        isoSource = iso
    }

    fun isBuffering(): Boolean = buffering

    fun onSurfaceAttached(surfaceId: Int, valid: Boolean, nowMs: Long) {
        val usable = valid && surfaceId != 0
        val swapped = usable && lastAttachedSurfaceId != 0 && lastAttachedSurfaceId != surfaceId
        surfaceIdentity = if (usable) surfaceId else 0
        surfaceValid = usable
        if (!usable) {
            voConfiguredSurfaceId = 0
            waitingSinceMs = 0L
            return
        }
        lastAttachedSurfaceId = surfaceId
        if (swapped) {
            voConfiguredSurfaceId = 0
            if (decoderPrepared && videoTrack == VideoTrackPresence.PRESENT && !reportedStalled) {
                if (frameState != VideoFrameState.NONE) {
                    frameState = VideoFrameState.RECONFIRM_REQUIRED
                }
            }
        }
        when {
            isAwaitingVideoFrame() -> waitingSinceMs = nowMs
            !foreground || !playing || !userWantsPlay || buffering || completed -> waitingSinceMs = 0L
        }
    }

    fun onSurfaceDestroyed(nowMs: Long) {
        surfaceValid = false
        surfaceIdentity = 0
        voConfiguredSurfaceId = 0
        waitingSinceMs = 0L
        if (decoderPrepared && videoTrack == VideoTrackPresence.PRESENT && !reportedStalled) {
            if (frameState == VideoFrameState.FIRST_FRAME_RENDERED ||
                frameState == VideoFrameState.OUTPUT_UNCONFIRMED
            ) {
                frameState = VideoFrameState.RECONFIRM_REQUIRED
            }
        }
    }

    fun onFileOpened() {
        fileOpened = true
    }

    fun onVideoTrackPresence(hasVideo: Boolean, nowMs: Long) {
        videoTrack = if (hasVideo) VideoTrackPresence.PRESENT else VideoTrackPresence.ABSENT
        if (!hasVideo) {
            waitingSinceMs = 0L
            if (fault == FaultCategory.VIDEO_TRACK_NO_FIRST_FRAME ||
                fault == FaultCategory.SURFACE_LOST_PICTURE
            ) {
                fault = FaultCategory.NONE
            }
        } else if (waitingSinceMs == 0L && isAwaitingVideoFrame()) {
            waitingSinceMs = nowMs
        }
    }

    fun onDecoderPrepared(nowMs: Long, willPlayInForeground: Boolean) {
        fileOpened = true
        decoderPrepared = true
        preparedAtMs = nowMs
        completed = false
        userWantsPlay = willPlayInForeground
        playing = willPlayInForeground
        if (willPlayInForeground && foreground && surfaceValid && !buffering && !reportedStalled) {
            if (frameState == VideoFrameState.NONE && waitingSinceMs == 0L) {
                waitingSinceMs = nowMs
            }
        } else {
            waitingSinceMs = 0L
        }
    }

    fun onFirstFrameRendered(surfaceId: Int, elapsedMs: Long) {
        if (!surfaceValid) return
        if (surfaceIdentity != 0 && surfaceId != 0 && surfaceId != surfaceIdentity) return
        frameState = VideoFrameState.FIRST_FRAME_RENDERED
        if (firstFrameMs < 0L && elapsedMs >= 0L) {
            firstFrameMs = elapsedMs
        }
        fault = FaultCategory.NONE
        waitingSinceMs = 0L
    }

    fun onVideoOutputUnconfirmed() {
        if (frameState == VideoFrameState.NONE || frameState == VideoFrameState.RECONFIRM_REQUIRED) {
            frameState = VideoFrameState.OUTPUT_UNCONFIRMED
        }
    }

    fun onMpvVoConfigured(surfaceId: Int, configured: Boolean, nowMs: Long) {
        if (!mpvEngine || !surfaceValid || surfaceIdentity == 0 || surfaceId != surfaceIdentity) {
            return
        }
        if (configured) {
            voConfiguredSurfaceId = surfaceId
            if (decoderPrepared) {
                onVideoOutputUnconfirmed()
                if (!reportedStalled) fault = FaultCategory.NONE
                waitingSinceMs = 0L
            }
        } else {
            if (voConfiguredSurfaceId == surfaceId) voConfiguredSurfaceId = 0
            if (decoderPrepared &&
                videoTrack == VideoTrackPresence.PRESENT &&
                !reportedStalled &&
                frameState == VideoFrameState.OUTPUT_UNCONFIRMED
            ) {
                frameState = VideoFrameState.RECONFIRM_REQUIRED
                waitingSinceMs = if (isAwaitingVideoFrame()) nowMs else 0L
            }
        }
    }

    fun isVoConfiguredForCurrentSurface(mpvVoConfiguredForCurrentSurface: Boolean): Boolean {
        if (!mpvEngine || !surfaceValid || surfaceIdentity == 0) return false
        if (voConfiguredSurfaceId != 0) return voConfiguredSurfaceId == surfaceIdentity
        return mpvVoConfiguredForCurrentSurface && frameState == VideoFrameState.OUTPUT_UNCONFIRMED
    }

    fun onForegroundChanged(isForeground: Boolean, nowMs: Long) {
        val wasForeground = foreground
        foreground = isForeground
        if (!isForeground) {
            waitingSinceMs = 0L
            return
        }
        syncWaitTimer(nowMs, forceRestart = !wasForeground)
    }

    fun onPlayStateChanged(isPlaying: Boolean, wantsPlay: Boolean, nowMs: Long) {
        val wasActive = playing && userWantsPlay
        playing = isPlaying
        userWantsPlay = wantsPlay
        if (!isPlaying || !wantsPlay) {
            waitingSinceMs = 0L
            return
        }
        syncWaitTimer(nowMs, forceRestart = !wasActive)
    }

    fun onBufferingChanged(isBuffering: Boolean, nowMs: Long) {
        buffering = isBuffering
        waitingSinceMs = if (!isBuffering && isAwaitingVideoFrame()) nowMs else 0L
    }

    fun onCompleted() {
        completed = true
        playing = false
        waitingSinceMs = 0L
    }

    fun markReportedStalled() {
        reportedStalled = true
        waitingSinceMs = 0L
    }

    fun shouldDismissLoading(mpvVoConfigured: Boolean): Boolean {
        if (reportedStalled) return true
        if (!decoderPrepared) return false
        if (!foreground || !playing || !userWantsPlay || completed) return true
        if (videoTrack == VideoTrackPresence.ABSENT) return true
        if (frameState == VideoFrameState.FIRST_FRAME_RENDERED) return true
        if (mpvEngine) {
            return frameState == VideoFrameState.OUTPUT_UNCONFIRMED &&
                isVoConfiguredForCurrentSurface(mpvVoConfigured)
        }
        return videoTrack == VideoTrackPresence.UNKNOWN && !surfaceValid
    }

    fun resolveOverlayMode(mpvVoConfigured: Boolean): UiOverlayMode =
        when {
            reportedStalled -> UiOverlayMode.RECOVERY_STALLED_ERROR
            !decoderPrepared -> UiOverlayMode.INITIAL_LOADING
            buffering -> UiOverlayMode.PLAYBACK_BUFFERING
            shouldDismissLoading(mpvVoConfigured) -> UiOverlayMode.READY_CLEAN
            else -> UiOverlayMode.WAITING_FIRST_FRAME
        }

    fun shouldRecordLiveSuccess(): Boolean {
        if (!decoderPrepared) return false
        return videoTrack == VideoTrackPresence.ABSENT ||
            frameState == VideoFrameState.FIRST_FRAME_RENDERED
    }

    fun evaluateWatchdog(nowMs: Long, mpvVoConfigured: Boolean): WatchdogAction {
        if (reportedStalled ||
            !decoderPrepared ||
            !foreground ||
            !playing ||
            !userWantsPlay ||
            buffering ||
            completed ||
            videoTrack != VideoTrackPresence.PRESENT ||
            !surfaceValid ||
            frameState == VideoFrameState.FIRST_FRAME_RENDERED
        ) {
            return WatchdogAction.NONE
        }
        if (mpvEngine &&
            frameState == VideoFrameState.OUTPUT_UNCONFIRMED &&
            isVoConfiguredForCurrentSurface(mpvVoConfigured)
        ) {
            return WatchdogAction.NONE
        }
        if (waitingSinceMs <= 0L) {
            waitingSinceMs = nowMs
            return WatchdogAction.NONE
        }

        val isReconfirm = frameState == VideoFrameState.RECONFIRM_REQUIRED || recoveryAttempts > 0
        val graceMs = when {
            isoSource && isReconfirm -> ISO_REBIND_RECONFIRM_GRACE_MS
            isoSource -> ISO_INITIAL_FIRST_FRAME_GRACE_MS
            isReconfirm -> REBIND_RECONFIRM_GRACE_MS
            else -> INITIAL_FIRST_FRAME_GRACE_MS
        }
        if (nowMs - waitingSinceMs < graceMs) return WatchdogAction.NONE

        fault =
            if (frameState == VideoFrameState.RECONFIRM_REQUIRED) {
                FaultCategory.SURFACE_LOST_PICTURE
            } else {
                FaultCategory.VIDEO_TRACK_NO_FIRST_FRAME
            }

        if (!rebindRequested && recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
            rebindRequested = true
            recoveryAttempts += 1
            waitingSinceMs = nowMs
            return WatchdogAction.REBIND_SURFACE
        }
        if (!fallbackRequested && recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
            fallbackRequested = true
            recoveryAttempts += 1
            waitingSinceMs = nowMs
            return WatchdogAction.FALLBACK_ONCE
        }
        reportedStalled = true
        waitingSinceMs = 0L
        return WatchdogAction.REPORT_STALLED
    }

    fun diagnosticStateName(): String =
        when {
            videoTrack == VideoTrackPresence.ABSENT && decoderPrepared -> "AUDIO_ONLY"
            frameState == VideoFrameState.FIRST_FRAME_RENDERED -> "FIRST_FRAME_RENDERED"
            frameState == VideoFrameState.OUTPUT_UNCONFIRMED -> "OUTPUT_UNCONFIRMED"
            frameState == VideoFrameState.RECONFIRM_REQUIRED -> "RECONFIRM_REQUIRED"
            decoderPrepared -> "DECODER_PREPARED"
            fileOpened -> "FILE_OPENED"
            else -> "NONE"
        }

    private fun isAwaitingVideoFrame(): Boolean =
        decoderPrepared &&
            foreground &&
            playing &&
            userWantsPlay &&
            !buffering &&
            !completed &&
            !reportedStalled &&
            surfaceValid &&
            videoTrack == VideoTrackPresence.PRESENT &&
            (frameState == VideoFrameState.NONE || frameState == VideoFrameState.RECONFIRM_REQUIRED)

    private fun syncWaitTimer(nowMs: Long, forceRestart: Boolean) {
        if (forceRestart) {
            waitingSinceMs = if (isAwaitingVideoFrame()) nowMs else 0L
        } else if (waitingSinceMs == 0L && isAwaitingVideoFrame()) {
            waitingSinceMs = nowMs
        }
    }
}
