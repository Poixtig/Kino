// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/**
 * Pure-JVM playback output & black-screen watchdog state machine.
 *
 * Strictly separates file-opened, decoder-prepared, valid-surface, video-track presence, and
 * first-frame-rendered signals so UI loading dismissal, live stream quality scoring, and bounded
 * black-screen recovery never conflate audio-only playback, paused state, black-screen intros, or
 * MPV's unconfirmed `FILE_LOADED` event with a genuine "prepared but no picture" fault.
 */
internal class PlaybackOutputState(
    @JvmField val sessionId: Int,
    @JvmField val mpvEngine: Boolean,
    @JvmField var foreground: Boolean
) {
    enum class VideoFrameState {
        NONE,
        FIRST_FRAME_RENDERED,
        OUTPUT_UNCONFIRMED,
        RECONFIRM_REQUIRED
    }

    enum class VideoTrackPresence {
        UNKNOWN,
        PRESENT,
        ABSENT
    }

    enum class FaultCategory {
        NONE,
        NETWORK_UNREACHABLE,
        TLS_HANDSHAKE_OR_CERT,
        PARSE_FAILED,
        NO_VIDEO_TRACK,
        DECODE_FAILED,
        VIDEO_TRACK_NO_FIRST_FRAME,
        SURFACE_LOST_PICTURE
    }

    enum class WatchdogAction {
        NONE,
        REBIND_SURFACE,
        FALLBACK_ONCE,
        REPORT_STALLED
    }

    enum class UiOverlayMode {
        INITIAL_LOADING,
        WAITING_FIRST_FRAME,
        PLAYBACK_BUFFERING,
        READY_CLEAN,
        RECOVERY_STALLED_ERROR
    }

    companion object {
        const val INITIAL_FIRST_FRAME_GRACE_MS = 4000L
        const val REBIND_RECONFIRM_GRACE_MS = 3000L
        const val ISO_INITIAL_FIRST_FRAME_GRACE_MS = 12000L
        const val ISO_REBIND_RECONFIRM_GRACE_MS = 8000L
        const val MAX_RECOVERY_ATTEMPTS = 2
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

    private fun isActivelyWaitingForFrame(): Boolean {
        return decoderPrepared &&
            foreground &&
            playing &&
            userWantsPlay &&
            !buffering &&
            !completed &&
            !reportedStalled &&
            surfaceValid &&
            videoTrack == VideoTrackPresence.PRESENT &&
            (frameState == VideoFrameState.NONE || frameState == VideoFrameState.RECONFIRM_REQUIRED)
    }

    fun onSurfaceAttached(surfaceId: Int, valid: Boolean, nowMs: Long) {
        val usable = valid && surfaceId != 0
        val changed = usable && lastAttachedSurfaceId != 0 && lastAttachedSurfaceId != surfaceId
        surfaceIdentity = if (usable) surfaceId else 0
        surfaceValid = usable
        if (!usable) {
            voConfiguredSurfaceId = 0
            waitingSinceMs = 0L
            return
        }
        lastAttachedSurfaceId = surfaceId
        if (changed) {
            voConfiguredSurfaceId = 0
            if (decoderPrepared && videoTrack == VideoTrackPresence.PRESENT && !reportedStalled) {
                if (frameState == VideoFrameState.FIRST_FRAME_RENDERED ||
                    frameState == VideoFrameState.OUTPUT_UNCONFIRMED ||
                    frameState == VideoFrameState.RECONFIRM_REQUIRED
                ) {
                    frameState = VideoFrameState.RECONFIRM_REQUIRED
                }
            }
        }
        if (isActivelyWaitingForFrame()) {
            waitingSinceMs = nowMs
        } else if (!foreground || !playing || !userWantsPlay || buffering || completed) {
            waitingSinceMs = 0L
        }
    }

    fun onSurfaceDestroyed(nowMs: Long) {
        surfaceValid = false
        surfaceIdentity = 0
        voConfiguredSurfaceId = 0
        // Background / detached-Surface duration must NEVER accrue toward watchdog grace.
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
        } else if (waitingSinceMs == 0L && isActivelyWaitingForFrame()) {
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
        if (!surfaceValid ||
            (surfaceIdentity != 0 && surfaceId != 0 && surfaceId != surfaceIdentity)
        ) {
            return
        }
        frameState = VideoFrameState.FIRST_FRAME_RENDERED
        if (firstFrameMs < 0L && elapsedMs >= 0L) {
            firstFrameMs = elapsedMs
        }
        fault = FaultCategory.NONE
        waitingSinceMs = 0L
    }

    fun onVideoOutputUnconfirmed() {
        if (frameState == VideoFrameState.NONE ||
            frameState == VideoFrameState.RECONFIRM_REQUIRED
        ) {
            frameState = VideoFrameState.OUTPUT_UNCONFIRMED
        }
    }

    /**
     * Records a libmpv `vo-configured` state bound to a specific Surface identity. Stale
     * callbacks belonging to a destroyed or replaced Surface are ignored.
     */
    fun onMpvVoConfigured(surfaceId: Int, configured: Boolean, nowMs: Long) {
        if (!mpvEngine ||
            !surfaceValid ||
            surfaceIdentity == 0 ||
            surfaceId == 0 ||
            surfaceId != surfaceIdentity
        ) {
            return
        }
        if (configured) {
            voConfiguredSurfaceId = surfaceId
            if (decoderPrepared) {
                if (frameState == VideoFrameState.NONE ||
                    frameState == VideoFrameState.RECONFIRM_REQUIRED
                ) {
                    frameState = VideoFrameState.OUTPUT_UNCONFIRMED
                }
                if (!reportedStalled) {
                    fault = FaultCategory.NONE
                }
                waitingSinceMs = 0L
            }
        } else {
            if (voConfiguredSurfaceId == surfaceId) {
                voConfiguredSurfaceId = 0
            }
            if (decoderPrepared &&
                videoTrack == VideoTrackPresence.PRESENT &&
                !reportedStalled &&
                frameState == VideoFrameState.OUTPUT_UNCONFIRMED
            ) {
                frameState = VideoFrameState.RECONFIRM_REQUIRED
                waitingSinceMs = if (isActivelyWaitingForFrame()) nowMs else 0L
            }
        }
    }

    fun isVoConfiguredForCurrentSurface(mpvVoConfiguredForCurrentSurface: Boolean): Boolean {
        if (!mpvEngine || !surfaceValid || surfaceIdentity == 0) return false
        if (voConfiguredSurfaceId != 0) {
            return voConfiguredSurfaceId == surfaceIdentity
        }
        return mpvVoConfiguredForCurrentSurface && frameState == VideoFrameState.OUTPUT_UNCONFIRMED
    }

    fun onForegroundChanged(isForeground: Boolean, nowMs: Long) {
        val wasForeground = foreground
        foreground = isForeground
        if (!isForeground) {
            waitingSinceMs = 0L
            return
        }
        if (!wasForeground) {
            // Fresh return to foreground: restart active wait timer from now (never count bg time).
            waitingSinceMs = if (isActivelyWaitingForFrame()) nowMs else 0L
        } else if (waitingSinceMs == 0L && isActivelyWaitingForFrame()) {
            waitingSinceMs = nowMs
        }
    }

    fun onPlayStateChanged(isPlaying: Boolean, wantsPlay: Boolean, nowMs: Long) {
        val wasActive = playing && userWantsPlay
        playing = isPlaying
        userWantsPlay = wantsPlay
        if (!isPlaying || !wantsPlay) {
            waitingSinceMs = 0L
            return
        }
        if (!wasActive) {
            // Fresh resume from pause/background: restart active wait timer from now.
            waitingSinceMs = if (isActivelyWaitingForFrame()) nowMs else 0L
        } else if (waitingSinceMs == 0L && isActivelyWaitingForFrame()) {
            waitingSinceMs = nowMs
        }
    }

    fun onBufferingChanged(isBuffering: Boolean, nowMs: Long) {
        buffering = isBuffering
        if (isBuffering) {
            waitingSinceMs = 0L
        } else if (isActivelyWaitingForFrame()) {
            waitingSinceMs = nowMs
        }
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

    /**
     * Dismiss loading overlay once playback has confirmed video output (or when no video frame is
     * expected: audio-only, paused/background, terminal stalled error, or MPV with VO already
     * configured for the current Surface).
     */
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
        // Keep loading indicator up while Media3/SystemPlayer is still waiting for its first frame
        // on a stream with a confirmed video track (bounded by watchdog).
        return videoTrack == VideoTrackPresence.UNKNOWN && !surfaceValid
    }

    /**
     * Resolves the distinct UI overlay state so initial first-frame wait, mid-playback buffering,
     * and terminal stalled recovery failure never overwrite each other on 1Hz UI clock ticks.
     */
    fun resolveOverlayMode(mpvVoConfigured: Boolean): UiOverlayMode {
        if (reportedStalled) return UiOverlayMode.RECOVERY_STALLED_ERROR
        if (!decoderPrepared) return UiOverlayMode.INITIAL_LOADING
        if (buffering) return UiOverlayMode.PLAYBACK_BUFFERING
        if (shouldDismissLoading(mpvVoConfigured)) return UiOverlayMode.READY_CLEAN
        return UiOverlayMode.WAITING_FIRST_FRAME
    }

    /**
     * Live stream quality scoring must NEVER mark a stream healthy solely on SPS video-size
     * metadata when zero frames rendered. Allow only confirmed first frame, or audio-only live
     * radio.
     */
    fun shouldRecordLiveSuccess(): Boolean {
        if (!decoderPrepared) return false
        if (videoTrack == VideoTrackPresence.ABSENT) return true
        return frameState == VideoFrameState.FIRST_FRAME_RENDERED
    }

    /**
     * Evaluates whether a genuine "prepared with video track but no rendered frame" fault requires
     * bounded recovery. Strictly gated on foreground + user playing + valid surface + confirmed
     * video track + non-buffering + non-completed + grace period elapsed.
     */
    fun evaluateWatchdog(nowMs: Long, mpvVoConfigured: Boolean): WatchdogAction {
        if (reportedStalled) return WatchdogAction.NONE
        if (!decoderPrepared ||
            !foreground ||
            !playing ||
            !userWantsPlay ||
            buffering ||
            completed
        ) {
            return WatchdogAction.NONE
        }
        if (videoTrack != VideoTrackPresence.PRESENT) return WatchdogAction.NONE
        if (!surfaceValid) return WatchdogAction.NONE
        if (frameState == VideoFrameState.FIRST_FRAME_RENDERED) return WatchdogAction.NONE
        // MPV lacks a strict Surface presentation callback; when vo-configured is confirmed for the
        // CURRENT Surface it stays "OUTPUT_UNCONFIRMED" rather than triggering a false fallback.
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
        val initialGrace =
            if (isoSource) ISO_INITIAL_FIRST_FRAME_GRACE_MS else INITIAL_FIRST_FRAME_GRACE_MS
        val rebindGrace =
            if (isoSource) ISO_REBIND_RECONFIRM_GRACE_MS else REBIND_RECONFIRM_GRACE_MS
        val grace =
            if (frameState == VideoFrameState.RECONFIRM_REQUIRED || recoveryAttempts > 0) {
                rebindGrace
            } else {
                initialGrace
            }
        if (nowMs - waitingSinceMs < grace) return WatchdogAction.NONE

        fault =
            if (frameState == VideoFrameState.RECONFIRM_REQUIRED) {
                FaultCategory.SURFACE_LOST_PICTURE
            } else {
                FaultCategory.VIDEO_TRACK_NO_FIRST_FRAME
            }

        if (!rebindRequested && recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
            rebindRequested = true
            recoveryAttempts++
            waitingSinceMs = nowMs
            return WatchdogAction.REBIND_SURFACE
        }
        if (!fallbackRequested && recoveryAttempts < MAX_RECOVERY_ATTEMPTS) {
            fallbackRequested = true
            recoveryAttempts++
            waitingSinceMs = nowMs
            return WatchdogAction.FALLBACK_ONCE
        }
        reportedStalled = true
        waitingSinceMs = 0L
        return WatchdogAction.REPORT_STALLED
    }

    fun diagnosticStateName(): String {
        if (videoTrack == VideoTrackPresence.ABSENT && decoderPrepared) return "AUDIO_ONLY"
        if (frameState == VideoFrameState.FIRST_FRAME_RENDERED) return "FIRST_FRAME_RENDERED"
        if (frameState == VideoFrameState.OUTPUT_UNCONFIRMED) return "OUTPUT_UNCONFIRMED"
        if (frameState == VideoFrameState.RECONFIRM_REQUIRED) return "RECONFIRM_REQUIRED"
        if (decoderPrepared) return "DECODER_PREPARED"
        if (fileOpened) return "FILE_OPENED"
        return "NONE"
    }
}
