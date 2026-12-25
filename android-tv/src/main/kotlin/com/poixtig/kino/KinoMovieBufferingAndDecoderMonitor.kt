// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import com.poixtig.kino.media.KinoIsoEngine
import com.poixtig.kino.media.KinoRustStreamEngine
import java.util.Locale

/**
 * Dolby Vision black-screen fallback watchdog, software-decoder startup stall detector,
 * rebuffer / full-buffer livelock recovery metrics, and live throughput sampling extracted
 * from [MoviePlayer].
 */
object KinoMovieBufferingAndDecoderMonitor {

    @JvmStatic
    fun checkDvBlackScreen(player: MoviePlayer) {
        val exo = player.exo
        if (player.released || exo == null || player.firstFrameMs >= 0L || player.forceHevcFallbackForDv) {
            return
        }
        val vd = (player.videoDecoder ?: "").lowercase(Locale.ROOT)
        if (!vd.contains("dolby") && !vd.contains("dvhe")) return
        var pos = 0L
        var state = Player.STATE_IDLE
        try {
            pos = exo.currentPosition
            state = exo.playbackState
        } catch (_: Throwable) {
            return
        }
        if (pos >= 2500L && state == Player.STATE_READY) {
            player.forceHevcFallbackForDv = true
            AppLog.w(
                "MoviePlayer",
                "DolbyVision black-screen detected (vdec=${player.videoDecoder} audioPos=${pos}ms without video frame); falling back to HEVC/HDR10",
                null
            )
            try {
                exo.stop()
                exo.prepare()
                exo.seekTo(pos)
                exo.playWhenReady = true
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun checkDecoderStartup(player: MoviePlayer) {
        val exo = player.exo
        val listener = player.videoOutputListener
        if (player.released ||
            exo == null ||
            player.decoderStartupStall.reported ||
            player.readySent ||
            player.firstFrameMs >= 0L ||
            !player.hardwareInitFailed ||
            listener == null ||
            !KinoMoviePlayerDiagnostics.isSoftwareVideoDecoderName(player.videoDecoder)
        ) {
            return
        }
        val state: Int
        val format: androidx.media3.common.Format?
        val isLoading: Boolean
        val totalBufferedMs: Long
        try {
            state = exo.playbackState
            if (state != Player.STATE_BUFFERING) return
            format = exo.videoFormat
            isLoading = exo.isLoading
            totalBufferedMs = exo.totalBufferedDuration
        } catch (_: Throwable) {
            return
        }
        if (format != null &&
            (MimeTypes.VIDEO_H265 != format.sampleMimeType ||
                (format.width > 0 && format.height > 0 && format.width < 3840 && format.height < 2160))
        ) {
            return
        }
        val surface = player.currentSurface
        val eligible =
            surface != null &&
                surface.isValid &&
                format != null &&
                (format.width >= 3840 || format.height >= 2160)
        if (player.decoderStartupStall.observe(
                SystemClock.elapsedRealtime(),
                eligible,
                isLoading,
                totalBufferedMs
            )
        ) {
            listener.onVideoDecoderStartupStalled(player)
        } else {
            player.main.postDelayed(player.checkDecoderStartup, 2000L)
        }
    }

    @JvmStatic
    fun notifyBufferingChanged(player: MoviePlayer, buffering: Boolean, percent: Int) {
        if (player.released) return
        val wasBuffering = player.bufferingActive
        player.bufferingActive = buffering
        if (player.readySent && buffering != wasBuffering) {
            val now = SystemClock.elapsedRealtime()
            val speedKBps = networkSpeedBytesPerSec(player) / 1024L
            val exo = player.exo
            val bufMs: Long = if (exo != null) {
                try {
                    Math.max(0L, exo.bufferedPosition - exo.currentPosition)
                } catch (_: Throwable) {
                    -1L
                }
            } else {
                -1L
            }
            val lc = player.loadControl
            val allocMiB = if (lc != null) lc.allocatedBytes() / (1024 * 1024) else -1
            val targetMiB = if (lc != null) lc.targetBufferBytes() / (1024 * 1024) else -1
            val activePf = player.aheadPrefetcher
            activePf?.onPlaybackState(buffering, bufMs)
            val isRecentUserSeek =
                (player.lastUserSeekMs > 0L && (now - player.lastUserSeekMs) <= 2500L) ||
                    (player.exoPendingSeekGen > player.completedSeekGeneration())
            if (buffering && isRecentUserSeek) {
                AppLog.i(
                    "PlaybackMetrics",
                    "Seek buffering (excluded from rebuffer count) bufMs=$bufMs alloc=$allocMiB/${targetMiB}MiB"
                )
            } else if (buffering &&
                MoviePlayer.isTrackSwitchMicroRebuffer(
                    now,
                    player.lastAudioTrackSwitchMs,
                    bufMs,
                    player.activeIsoMountedUrl != null
                )
            ) {
                AppLog.i(
                    "PlaybackMetrics",
                    "TrackSwitch micro-rebuffer ignored bufMs=$bufMs alloc=$allocMiB/${targetMiB}MiB"
                )
            } else if (buffering) {
                player.rebufferCount++
                player.lastRebufferStartMs = now
                val isIsoStream = player.activeIsoMountedUrl != null
                val isLive = player.options?.optBoolean("live", false) == true
                if (lc != null && !isLive) {
                    val targetCushion =
                        when {
                            isIsoStream && player.rebufferCount >= 5 -> 9500
                            isIsoStream && player.rebufferCount >= 2 -> 6500
                            !isIsoStream && player.rebufferCount >= 3 -> 6000
                            else -> 0
                        }
                    if (targetCushion > 0 && lc.adaptiveRebufferMs < targetCushion) {
                        lc.adaptiveRebufferMs = targetCushion
                        AppLog.i(
                            "PlaybackMetrics",
                            "AdaptiveRebuffer bumped cushion to ${targetCushion}ms after ${player.rebufferCount} stalls"
                        )
                    }
                }
                if (player.rebufferCount <= 12) {
                    val loadPaused = lc != null && !lc.lastShouldContinueLoading
                    val vd = if (!player.videoDecoder.isNullOrEmpty()) player.videoDecoder else "-"
                    val ad = if (!player.audioDecoder.isNullOrEmpty()) player.audioDecoder else "-"
                    AppLog.w(
                        "PlaybackMetrics",
                        "Rebuffer #${player.rebufferCount} bufMs=$bufMs alloc=$allocMiB/${targetMiB}MiB speed=${speedKBps}KB/s loadPaused=$loadPaused dropped=${player.totalDroppedVideoFrames} vdec=$vd adec=$ad"
                    )
                }
            } else if (player.lastRebufferStartMs > 0L) {
                val stallMs = Math.max(0L, now - player.lastRebufferStartMs)
                player.lastRebufferStartMs = 0L
                if (player.rebufferCount <= 12) {
                    AppLog.i(
                        "PlaybackMetrics",
                        "Recovered #${player.rebufferCount} stall=${stallMs}ms bufMs=$bufMs alloc=$allocMiB/${targetMiB}MiB speed=${speedKBps}KB/s"
                    )
                }
                if (stallMs < 500L &&
                    bufMs <= 100L &&
                    targetMiB > 0 &&
                    allocMiB >= (targetMiB * 90) / 100
                ) {
                    player.rapidShortStallCount++
                    if (player.rapidShortStallCount >= 3 &&
                        player.livelockNudgeCount < 4 &&
                        (now - player.lastLivelockNudgeMs >= 4000L) &&
                        exo != null &&
                        !player.released
                    ) {
                        player.rapidShortStallCount = 0
                        player.livelockNudgeCount++
                        player.lastLivelockNudgeMs = now
                        val curPos = try {
                            Math.max(0L, exo.currentPosition)
                        } catch (_: Throwable) {
                            0L
                        }
                        val nudgePos = curPos + 1500L
                        AppLog.w(
                            "PlaybackMetrics",
                            "FullBufferLivelock #${player.livelockNudgeCount} detected (alloc=$allocMiB/${targetMiB}MiB bufMs=$bufMs); nudging seek $curPos->${nudgePos}ms",
                            null
                        )
                        lc?.trimAllocator()
                        try {
                            exo.seekTo(nudgePos)
                        } catch (_: Throwable) {
                        }
                    }
                } else {
                    player.rapidShortStallCount = 0
                }
            }
        }
        val listener = player.bufferingListener
        if (listener != null) {
            player.main.post {
                if (!player.released) listener.onBufferingChanged(buffering, percent)
            }
        }
    }

    @JvmStatic
    fun networkSpeedBytesPerSec(player: MoviePlayer): Long {
        if (!player.transferCounterInstalled &&
            !player.inProcessProxySpeed &&
            !player.isoUpstreamProxySpeed &&
            !player.rustUpstreamProxySpeed
        ) {
            return -1L
        }
        val now = SystemClock.elapsedRealtime()
        val total = when {
            player.isoUpstreamProxySpeed -> KinoIsoEngine.totalUpstreamBytes()
            player.rustUpstreamProxySpeed -> KinoRustStreamEngine.totalUpstreamBytes()
            player.inProcessProxySpeed -> MediaDiskCache.totalUpstreamBytes()
            else -> player.transferredBytesTotal.get()
        }
        if (player.lastRateTimeMs <= 0L) {
            player.lastRateTimeMs = now
            player.lastRateBytesSample = total
            return player.lastMeasuredBytesPerSec
        }
        val dt = now - player.lastRateTimeMs
        if (dt >= 250L) {
            val delta = total - player.lastRateBytesSample
            val rate =
                if (delta >= 0L) NetworkSpeedMonitor.computeRateBytesPerSec(delta, dt) else -1L
            player.lastRateTimeMs = now
            player.lastRateBytesSample = total
            if (rate >= 0L) {
                player.lastMeasuredBytesPerSec = rate
            }
        }
        return player.lastMeasuredBytesPerSec
    }
}
