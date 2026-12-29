// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.media.KinoIsoEngine
import com.poixtig.kino.media.KinoRustStreamEngine
import java.io.FileNotFoundException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.util.concurrent.Callable

/**
 * Track selection, isolated player resource teardown, and resilient load-error retry policy
 * extracted from [MoviePlayer] with null-safe ExoPlayer/listener cleanup isolation.
 */
internal object KinoMovieTrackAndReleaseController {

    @JvmStatic
    fun selectTrack(p: MoviePlayer, type: Int, index: Int) {
        p.onMain(
            Callable<Any?> {
                p.check()
                val curExo = p.exo ?: return@Callable null
                val builder =
                    curExo.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(type)
                        .setTrackTypeDisabled(type, index == -2)
                if (index >= 0) {
                    var count = 0
                    for (group in curExo.currentTracks.groups) {
                        if (group.type == type) {
                            for (i in 0 until group.length) {
                                if ((group.isTrackSupported(i, true) || type == C.TRACK_TYPE_AUDIO) &&
                                    count++ == index
                                ) {
                                    builder.addOverride(
                                        TrackSelectionOverride(group.mediaTrackGroup, i),
                                    )
                                }
                            }
                        }
                    }
                }
                val curPosMs = maxOf(0L, curExo.currentPosition)
                val curBufMs = maxOf(0L, curExo.bufferedPosition - curPosMs)
                val allocMiB = p.loadControl?.let { it.allocatedBytes() / (1024 * 1024) } ?: -1
                if (type == C.TRACK_TYPE_AUDIO) {
                    p.lastAudioTrackSwitchMs = SystemClock.elapsedRealtime()
                }
                val typeName =
                    when (type) {
                        C.TRACK_TYPE_AUDIO -> "audio"
                        C.TRACK_TYPE_TEXT -> "text"
                        else -> type.toString()
                    }
                AppLog.i(
                    "TrackSwitch",
                    "type=$typeName idx=$index pos=${curPosMs}ms bufMs=$curBufMs" +
                        " alloc=${allocMiB}MiB iso=${p.activeIsoMountedUrl != null}",
                )
                if (type == C.TRACK_TYPE_TEXT) {
                    // Immediately flush any active PGS bitmap / text cue from the previous track
                    // so switching Blu-ray PGS subtitles never leaves the old language stuck on screen.
                    p.cueListener?.cues(CueGroup.EMPTY_TIME_ZERO)
                    p.subtitleListener?.text("")
                }
                curExo.trackSelectionParameters = builder.build()
                if (p.activeIsoMountedUrl != null && curPosMs > 1500L) {
                    if (type == C.TRACK_TYPE_AUDIO) {
                        curExo.seekTo(curPosMs)
                    } else if (type == C.TRACK_TYPE_TEXT && index >= 0) {
                        // PGS bitmap subtitles are stateful (sparse Epoch Start PCS+PDS+ODS).
                        // Rewind ~1.5s so the TS demuxer re-emits the active display set immediately
                        // instead of leaving the screen blank until the next distant Epoch Start.
                        curExo.seekTo((curPosMs - 1500L).coerceAtLeast(0L))
                    }
                }
                null
            },
        )
    }

    @JvmStatic
    fun release(p: MoviePlayer) {
        p.probeScope?.cancel()
        p.onMain(
            Callable<Any?> {
                if (!p.released) {
                    p.released = true
                    try {
                        p.stopAheadPrefetcher()
                    } catch (_: Throwable) {
                    }
                    try {
                        KinoIsoEngine.onIsoFirstFrameRendered()
                    } catch (_: Throwable) {
                    }
                    try {
                        p.releaseDvToneMapSurface()
                    } catch (_: Throwable) {
                    }
                    p.main.removeCallbacks(p.checkDecoderStartup)
                    p.main.removeCallbacks(p.checkDvBlackScreen)
                    p.main.removeCallbacksAndMessages(null)
                    p.preparation++
                    p.probeScope?.cancel()

                    val rustUrlToAbort = p.activeRustStreamUrl
                    p.activeRustStreamUrl = null
                    if (!rustUrlToAbort.isNullOrEmpty()) {
                        try {
                            KinoRustStreamEngine.cancelSessionByUrl(rustUrlToAbort)
                        } catch (_: Throwable) {
                        }
                    }

                    val kcacheUrlToAbort = p.activeKcacheUrl
                    p.activeKcacheUrl = null
                    if (!kcacheUrlToAbort.isNullOrEmpty()) {
                        try {
                            val dc = MediaDiskCache.currentInstance()
                            dc?.cancelSessionByUrl(kcacheUrlToAbort)
                        } catch (_: Throwable) {
                        }
                    }

                    val isoUrlToAbort = p.activeIsoMountedUrl
                    p.activeIsoMountedUrl = null
                    if (!isoUrlToAbort.isNullOrEmpty()) {
                        try {
                            KinoExecutors.executeCleanup { BlurayIsoProxy.abort(isoUrlToAbort) }
                        } catch (_: Throwable) {
                            try {
                                BlurayIsoProxy.abort(isoUrlToAbort)
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    p.preparedListener = null
                    p.errorListener = null
                    p.completionListener = null
                    p.sizeListener = null
                    p.hdrChangedListener = null
                    p.bufferingListener = null
                    p.videoOutputListener = null
                    p.subtitleListener = null
                    p.cueListener = null
                    p.playIntentListener = null
                    p.seekPositionListener = null
                    p.textTracksChangedListener = null
                    p.audioTracksChangedListener = null

                    try {
                        p.loadControl?.trimAllocator()
                    } catch (_: Throwable) {
                    }
                    val curExo = p.exo
                    p.exo = null
                    if (curExo != null) {
                        try {
                            curExo.playWhenReady = false
                            curExo.clearVideoSurface()
                        } catch (_: Throwable) {
                        }
                        try {
                            curExo.release()
                        } catch (_: Throwable) {
                        }
                    }
                }
                null
            },
        )
    }

    @JvmStatic
    @JvmOverloads
    fun computeMinimumLoadableRetryCount(started: Boolean, live: Boolean = false): Int =
        when {
            live && !started -> 1
            live -> 2
            !started -> 2
            else -> 3
        }

    private fun isUnreachableHostError(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is UnknownHostException ||
                cur is ConnectException ||
                cur is NoRouteToHostException
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    @JvmStatic
    @JvmOverloads
    fun computeRetryDelayMs(
        started: Boolean,
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo?,
        live: Boolean = false,
    ): Long {
        val ex = loadErrorInfo?.exception ?: return C.TIME_UNSET
        if (ex is ParserException || ex is FileNotFoundException) {
            return C.TIME_UNSET
        }
        if (ex is HttpDataSource.InvalidResponseCodeException) {
            val code = ex.responseCode
            if (!started && code >= 400) {
                return C.TIME_UNSET
            }
            if (code == 400 || code == 401 || code == 403 || code == 404 || code == 410) {
                return C.TIME_UNSET
            }
        }
        val errorCount = loadErrorInfo.errorCount
        if (live && !started) {
            // Fast-fail dead IPTV sources on channel zapping so multi-source failover switches immediately.
            if (isUnreachableHostError(ex)) {
                return C.TIME_UNSET
            }
            return if (errorCount == 1) 180L else C.TIME_UNSET
        }
        if (!started) {
            return when (errorCount) {
                1 -> 300L
                2 -> 800L
                else -> C.TIME_UNSET
            }
        }
        if (live) {
            return when (errorCount) {
                1 -> 400L
                2 -> 1000L
                else -> C.TIME_UNSET
            }
        }
        if (errorCount > 3) {
            return C.TIME_UNSET
        }
        return minOf(10_000L, 1000L * maxOf(1, errorCount))
    }
}
