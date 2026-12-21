// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.os.Looper
import androidx.media3.common.Player
import com.pilipala.marcomovie.MoviePlayer
import java.lang.reflect.Field

/**
 * Playback intent & lifecycle guard helper for touch gestures (S-02) and skip countdowns (S-03).
 *
 * Distinguishes Media3 [Player.STATE_BUFFERING] with `playWhenReady == true` from real pauses
 * or transient audio-focus suppression without modifying [MoviePlayer].
 */
object PlaybackStateProbe {
    const val STATE_IDLE = 1
    const val STATE_BUFFERING = 2
    const val STATE_READY = 3
    const val STATE_ENDED = 4
    const val SUPPRESSION_NONE = 0
    const val SUPPRESSION_TRANSIENT_AUDIO_FOCUS_LOSS = 1

    @Volatile
    private var fieldsResolved = false
    private var exoField: Field? = null
    private var releasedField: Field? = null

    class Snapshot(
        @JvmField val hasExoState: Boolean,
        @JvmField val playWhenReady: Boolean,
        @JvmField val playbackState: Int,
        @JvmField val suppressionReason: Int,
        @JvmField val fallbackPlaying: Boolean,
    )

    /**
     * Determines whether playback is actively intended to play (allowing Media3
     * `STATE_BUFFERING` while rejecting user pauses, ended/idle states, and audio-focus
     * suppression).
     */
    @JvmStatic
    fun isPlaybackIntended(
        activityPlaying: Boolean,
        hasExoState: Boolean,
        playWhenReady: Boolean,
        playbackState: Int,
        suppressionReason: Int,
        fallbackPlaying: Boolean,
    ): Boolean {
        if (!activityPlaying) return false
        if (hasExoState) {
            if (!playWhenReady) return false
            if (suppressionReason != SUPPRESSION_NONE) return false
            return playbackState == STATE_READY || playbackState == STATE_BUFFERING
        }
        return fallbackPlaying
    }

    @JvmStatic
    fun isPlaybackIntended(activityPlaying: Boolean, snapshot: Snapshot?): Boolean {
        if (snapshot == null) return activityPlaying
        return isPlaybackIntended(
            activityPlaying,
            snapshot.hasExoState,
            snapshot.playWhenReady,
            snapshot.playbackState,
            snapshot.suppressionReason,
            snapshot.fallbackPlaying,
        )
    }

    @JvmStatic
    fun isAudioFocusSuppressed(snapshot: Snapshot?): Boolean =
        snapshot != null && snapshot.hasExoState && snapshot.suppressionReason != SUPPRESSION_NONE

    /**
     * Evaluates whether a 3-second intro/outro skip countdown is allowed to run or auto-commit.
     * Any pause, audio-focus loss, backgrounding, mini/PiP mode, screen lock, or modal dialog
     * returns `false`.
     */
    @JvmStatic
    fun canRunSkipCountdown(
        foreground: Boolean,
        miniMode: Boolean,
        inPip: Boolean,
        playerLocked: Boolean,
        prepared: Boolean,
        playbackIntended: Boolean,
        transitioning: Boolean,
        activeDialogShowing: Boolean,
    ): Boolean =
        foreground &&
            !miniMode &&
            !inPip &&
            !playerLocked &&
            prepared &&
            playbackIntended &&
            !transitioning &&
            !activeDialogShowing

    private fun ensureFields() {
        if (fieldsResolved) return
        exoField = try {
            MoviePlayer::class.java.getDeclaredField("exo").apply { isAccessible = true }
        } catch (_: Exception) {
            null
        }
        releasedField = try {
            MoviePlayer::class.java.getDeclaredField("released").apply { isAccessible = true }
        } catch (_: Exception) {
            null
        }
        fieldsResolved = true
    }

    /** Inspects a live [MoviePlayer] on the main looper without allocating per-frame work. */
    @JvmStatic
    fun inspect(player: MoviePlayer?): Snapshot {
        if (player == null) {
            return Snapshot(false, false, STATE_IDLE, SUPPRESSION_NONE, false)
        }
        ensureFields()
        try {
            val released = releasedField?.getBoolean(player) == true
            if (released) {
                return Snapshot(true, false, STATE_IDLE, SUPPRESSION_NONE, false)
            }
            val fExo = exoField
            if (fExo != null && Looper.myLooper() == Looper.getMainLooper()) {
                val rawExo = fExo.get(player)
                if (rawExo is Player) {
                    val pwr = rawExo.playWhenReady
                    val state = rawExo.playbackState
                    val suppression = rawExo.playbackSuppressionReason
                    val playing = pwr && suppression == SUPPRESSION_NONE && state == STATE_READY
                    return Snapshot(true, pwr, state, suppression, playing)
                }
            }
        } catch (_: Exception) {
        }
        val fallback = try {
            player.isPlaying()
        } catch (_: Exception) {
            false
        }
        return Snapshot(false, fallback, if (fallback) STATE_READY else STATE_IDLE, 0, fallback)
    }
}
