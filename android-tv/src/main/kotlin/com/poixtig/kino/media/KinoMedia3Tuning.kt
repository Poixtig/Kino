// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import androidx.media3.exoplayer.ExoPlayer

/**
 * Media3 1.11.1 TV playback resilience & responsiveness tuning.
 * - Native stuck-buffering / stuck-playing / stuck-not-ending self-detection tuned to avoid
 *   false-positive disconnects during legitimate slow cloud-drive rebuffering while still
 *   catching truly frozen decoders.
 * - Bounded MediaCodec surface detach & release timeouts to prevent ANRs on 32-bit TV drivers.
 * - Audio-becoming-noisy guard for Bluetooth headphones / soundbars and 10s TV D-Pad seek steps.
 */
object KinoMedia3Tuning {

    private const val STUCK_BUFFERING_TIMEOUT_MS = 180_000
    private const val STUCK_PLAYING_TIMEOUT_MS = 30_000
    private const val STUCK_PLAYING_NOT_ENDING_TIMEOUT_MS = 120_000
    private const val DETACH_SURFACE_TIMEOUT_MS = 2_000L
    private const val RELEASE_TIMEOUT_MS = 1_500L
    private const val TV_SEEK_INCREMENT_MS = 10_000L

    @JvmStatic
    fun applyTvPlaybackTuning(
        builder: ExoPlayer.Builder,
        ijkMode: Boolean,
    ): ExoPlayer.Builder {
        return builder
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(TV_SEEK_INCREMENT_MS)
            .setSeekForwardIncrementMs(TV_SEEK_INCREMENT_MS)
            .setDetachSurfaceTimeoutMs(DETACH_SURFACE_TIMEOUT_MS)
            .setReleaseTimeoutMs(RELEASE_TIMEOUT_MS)
            .setStuckBufferingDetectionTimeoutMs(
                if (ijkMode) STUCK_BUFFERING_TIMEOUT_MS + 10_000 else STUCK_BUFFERING_TIMEOUT_MS,
            )
            .setStuckPlayingDetectionTimeoutMs(STUCK_PLAYING_TIMEOUT_MS)
            .setStuckPlayingNotEndingTimeoutMs(STUCK_PLAYING_NOT_ENDING_TIMEOUT_MS)
    }
}
