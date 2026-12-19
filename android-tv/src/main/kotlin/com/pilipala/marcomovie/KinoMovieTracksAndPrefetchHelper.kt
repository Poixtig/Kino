// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Tracks
import com.poixtig.kino.media.KinoRustStreamEngine
import com.poixtig.kino.media.NetdiskAheadPrefetcher
import kotlin.math.max

/**
 * ExoPlayer track-change handler (with Rust bitrate reporting & null/release guards) and
 * ahead-prefetcher bootstrap extracted from [MoviePlayer].
 */
internal object KinoMovieTracksAndPrefetchHelper {

    @JvmStatic
    fun onTracksChanged(p: MoviePlayer, tracks: Tracks?) {
        if (p.released || tracks == null) return
        val exo = p.exo ?: return
        val groups = tracks.groups
        if (!p.loggedMediaTracks && groups.isNotEmpty()) {
            p.loggedMediaTracks = true
            if (p.tracksReadyMs < 0L && p.prepareStarted > 0L) {
                p.tracksReadyMs = max(0L, SystemClock.elapsedRealtime() - p.prepareStarted)
                if (p.firstByteMs < 0L) p.firstByteMs = p.tracksReadyMs
            }
            p.logMediaTrackSummary(tracks)
            p.maybePreferCompatible32BitAudio(tracks)
            if (p.activeKcacheUrl != null || p.activeRustStreamUrl != null) {
                var sumBps = 0L
                for (tg in groups) {
                    val tt = tg.type
                    if (tt != C.TRACK_TYPE_VIDEO && tt != C.TRACK_TYPE_AUDIO) continue
                    for (ti in 0 until tg.length) {
                        if (tg.isTrackSelected(ti)) {
                            val br = tg.getTrackFormat(ti).bitrate
                            if (br > 0) sumBps += br.toLong()
                        }
                    }
                }
                if (sumBps > 0L) {
                    p.activeKcacheUrl?.let { kcacheUrl ->
                        MediaDiskCache.currentInstance()?.configureBitrate(kcacheUrl, sumBps)
                    }
                    p.activeRustStreamUrl?.let { rustUrl ->
                        KinoRustStreamEngine.updateBitrateByUrl(rustUrl, sumBps)
                    }
                }
            }
        }

        var video = false
        var supported = false
        var hasText = false
        var hasAudio = false
        var detectedHdr = false
        var detectedDvP5 = false
        for (group in groups) {
            when {
                group.type == C.TRACK_TYPE_TEXT && group.length > 0 -> hasText = true
                group.type == C.TRACK_TYPE_AUDIO && group.length > 0 -> hasAudio = true
                group.type == C.TRACK_TYPE_VIDEO -> {
                    video = true
                    supported = supported || group.isSupported(true) || group.isSelected
                    for (i in 0 until group.length) {
                        val f = group.getTrackFormat(i)
                        if (DecoderRenderersFactory.isDolbyVisionProfile5(f)) {
                            detectedDvP5 = true
                        }
                        if (group.isTrackSelected(i) &&
                            (ColorInfo.isTransferHdr(f.colorInfo) ||
                                MimeTypes.VIDEO_DOLBY_VISION == f.sampleMimeType)
                        ) {
                            detectedHdr = true
                        }
                    }
                }
            }
        }
        if (groups.isNotEmpty()) {
            p.hasVideoTrack = video
            p.notifyVideoTrackPresence(video)
        }
        if (hasText) {
            p.textTracksChangedListener?.onTextTracksChanged()
        }
        if (hasAudio) {
            p.audioTracksChangedListener?.onAudioTracksChanged()
        }
        val surface = p.currentSurface
        val renderers = p.activeRenderers
        if (detectedDvP5 &&
            renderers != null &&
            renderers.dvProfile5GlFallbackActive &&
            surface != null &&
            p.dvToneMapSurface == null
        ) {
            exo.setVideoSurface(p.resolveOutputSurface(surface))
        }
        if (p.hdrVideo != detectedHdr) {
            p.hdrVideo = detectedHdr
            p.hdrChangedListener?.onHdrChanged(p.hdrVideo)
        }
        if (video && !supported && !p.unsupportedVideo) {
            p.unsupportedVideo = true
            p.unsupportedDvProfile5 = detectedDvP5
            p.lastError = "ERROR_CODE_DECODING_FORMAT_UNSUPPORTED"
            p.lastErrorTrack = C.TRACK_TYPE_VIDEO
            exo.pause()
            p.errorListener?.onError(
                p,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                0,
            )
        }
    }

    @JvmStatic
    fun maybeStartAheadPrefetcher(p: MoviePlayer) {
        val exo = p.exo
        if (p.released || exo == null || p.options?.optBoolean("live", false) == true) {
            return
        }
        p.activeRustStreamUrl?.let { rustUrl ->
            val rTotal = KinoRustStreamEngine.sessionContentLengthByUrl(rustUrl)
            val rDurMs = exo.duration
            if (rTotal > 0L && rDurMs > 0L && rDurMs != C.TIME_UNSET) {
                val rFallbackBps = (rTotal * 8_000L) / rDurMs
                KinoRustStreamEngine.updateBitrateByUrl(rustUrl, rFallbackBps)
            }
        }
        val kcacheUrl = p.activeKcacheUrl ?: return
        if (p.aheadPrefetcher != null) return
        val cache = MediaDiskCache.currentInstance() ?: return
        val sid = MediaDiskCache.extractSid(kcacheUrl) ?: return
        val totalBytes = cache.sessionContentLength(sid)
        val durationMs = exo.duration
        if (totalBytes <= 0L || durationMs <= 0L || durationMs == C.TIME_UNSET) return
        var lowRam = false
        try {
            val am = p.context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) lowRam = am.isLowRamDevice
        } catch (_: Throwable) {
        }
        if (lowRam) return
        val fallbackBitrateBps = (totalBytes * 8_000L) / durationMs
        cache.configureBitrate(kcacheUrl, fallbackBitrateBps)
        p.activeRustStreamUrl?.let { rustUrl ->
            KinoRustStreamEngine.updateBitrateByUrl(rustUrl, fallbackBitrateBps)
        }
        val pf = NetdiskAheadPrefetcher(cache, sid, totalBytes, durationMs)
        pf.onPlayhead(max(0L, exo.currentPosition))
        pf.start()
        p.aheadPrefetcher = pf
    }
}
