// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.media.KinoHlsPrefetcher
import com.poixtig.kino.media.KinoPlaybackStageTracker
import com.poixtig.kino.media.KinoRustStreamEngine
import java.util.Collections
import java.util.concurrent.Callable

/**
 * ExoPlayer error diagnostics, Blu-ray ISO/TS escalation, HTTP expiry retry, post-seek stall
 * nudging, and HLS/progressive container fallback extracted from [MoviePlayer] with null-safe
 * options/error/exo/listener guards.
 */
internal object KinoMovieErrorRecovery {

    @JvmStatic
    internal fun describeInnerCodecException(cause: Throwable?): String {
        var cur = cause
        var depth = 0
        while (cur != null && depth < 5) {
            if (cur is android.media.MediaCodec.CodecException) {
                val diag = cur.diagnosticInfo ?: ""
                return " codecErr=${cur.errorCode} transient=${cur.isTransient} recoverable=${cur.isRecoverable}" +
                    if (diag.isNotEmpty()) " diag=$diag" else ""
            }
            cur = cur.cause
            depth++
        }
        return ""
    }

    @JvmStatic
    internal fun isDolbyVisionDecoderFailure(videoDecoder: String?, cause: Throwable?): Boolean {
        val vd = (videoDecoder ?: "").lowercase(java.util.Locale.ROOT)
        if (vd.contains("dolby") || vd.contains("dvhe") || vd.contains("dovi")) return true
        var cur = cause
        var depth = 0
        while (cur != null && depth < 4) {
            val msg = (cur.message ?: "").lowercase(java.util.Locale.ROOT)
            if (msg.contains("dolby_vision") || msg.contains("dolby") || msg.contains("dvhe")) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun dispatchFatalError(p: MoviePlayer, error: PlaybackException?) {
        val code = error?.errorCode ?: PlaybackException.ERROR_CODE_UNSPECIFIED
        p.lastError = error?.errorCodeName ?: "ERROR_CODE_UNSPECIFIED"
        p.lastErrorTrack =
            if (error is ExoPlaybackException) {
                val mime = error.rendererFormat?.sampleMimeType
                if (mime == null) C.TRACK_TYPE_UNKNOWN else MimeTypes.getTrackType(mime)
            } else {
                C.TRACK_TYPE_UNKNOWN
            }
        p.lastHttpStatus = 0
        p.lastTlsError = error != null && PlaybackFailure.isTlsError(error)
        var cause: Throwable? = error
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                p.lastHttpStatus = cause.responseCode
                break
            }
            cause = cause.cause
        }
        val listener = p.errorListener
        listener?.onError(p, code, 0)
    }

    @JvmStatic
    fun onPlayerError(p: MoviePlayer, error: PlaybackException?) {
        if (p.released) return
        val errCause = error?.cause
        var errWhere = ""
        if (errCause != null) {
            val st = errCause.stackTrace
            if (st != null && st.isNotEmpty()) {
                val sb = StringBuilder(" @ ")
                val n = minOf(3, st.size)
                for (k in 0 until n) {
                    if (k > 0) sb.append(" <- ")
                    sb.append(st[k].className)
                        .append('.')
                        .append(st[k].methodName)
                        .append(':')
                        .append(st[k].lineNumber)
                }
                errWhere = sb.toString()
            }
        }
        var errBufMs = -1L
        var errAllocMb = -1
        var errTargetMb = -1
        try {
            val curExo = p.exo
            if (curExo != null) {
                errBufMs = maxOf(0L, curExo.bufferedPosition - curExo.currentPosition)
            }
            val lc = p.loadControl
            if (lc != null) {
                errAllocMb = lc.allocatedBytes() / (1024 * 1024)
                errTargetMb = lc.targetBufferBytes() / (1024 * 1024)
            }
        } catch (_: Throwable) {
        }
        AppLog.w(
            "MoviePlayer",
            "onPlayerError code=${error?.errorCode ?: -1}" +
                " (${error?.errorCodeName ?: "null"})" +
                " iso=${p.activeIsoMountedUrl != null}" +
                " ready=${p.readySent}" +
                " bufMs=$errBufMs" +
                " alloc=$errAllocMb/${errTargetMb}MiB" +
                if (errCause != null) {
                    " cause=${errCause.javaClass.simpleName}: ${errCause.message}$errWhere"
                } else {
                    ""
                },
            null,
        )

        val dvDecoderFailed =
            error != null &&
                (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED) &&
                !p.forceHevcFallbackForDv &&
                !p.isUnsupportedDolbyVisionProfile5() &&
                p.exo != null &&
                isDolbyVisionDecoderFailure(p.videoDecoder, errCause)
        if (dvDecoderFailed) {
            var resumeMs = 0L
            try {
                resumeMs = maxOf(0L, p.exo?.currentPosition ?: 0L)
            } catch (_: Throwable) {
            }
            val codecDiag = describeInnerCodecException(errCause)
            val dvTicket = p.preparation
            val tryRelaxedDv8 = !p.dvProfile8CompatRetryDone
            if (tryRelaxedDv8) {
                // Stage 1: preserve native Dolby Vision Profile 8 with relaxed MediaFormat
                // and a short async-release settle delay before re-initializing the DV core.
                p.enableDvProfile8RelaxedMode()
                AppLog.w(
                    "MoviePlayer",
                    "DolbyVision decoder failed (vdec=${p.videoDecoder} code=${error?.errorCode ?: -1}$codecDiag); retrying native DV8 with relaxed format at ${resumeMs}ms",
                    null,
                )
            } else {
                // Stage 2: clean in-place fallback to hardware HEVC/HDR10 base layer.
                p.enableHevcFallbackForDv()
                AppLog.w(
                    "MoviePlayer",
                    "DolbyVision relaxed retry failed (vdec=${p.videoDecoder} code=${error?.errorCode ?: -1}$codecDiag); falling back in-place to hardware HEVC/HDR10 at ${resumeMs}ms",
                    null,
                )
            }
            val settleDelayMs = if (tryRelaxedDv8) 450L else 300L
            p.onMain(
                Callable<Any?> {
                    val curExo = p.exo
                    if (!p.released && p.preparation == dvTicket && curExo != null) {
                        try {
                            curExo.stop()
                        } catch (_: Throwable) {
                        }
                        KinoExecutors.executeIo {
                            try {
                                Thread.sleep(settleDelayMs)
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                            }
                            if (p.released || p.preparation != dvTicket) return@executeIo
                            p.onMain(
                                Callable<Any?> {
                                    val retryExo = p.exo
                                    if (!p.released && p.preparation == dvTicket && retryExo != null) {
                                        try {
                                            retryExo.prepare()
                                            if (resumeMs > 0L) retryExo.seekTo(resumeMs)
                                            retryExo.playWhenReady = true
                                        } catch (_: Throwable) {
                                        }
                                    }
                                    null
                                },
                            )
                        }
                    }
                    null
                },
            )
            return
        }

        val isStuckPlayerCause = MoviePlayer.isStuckPlayerThrowable(error)
        val isIsoStuck =
            error != null &&
                (isStuckPlayerCause ||
                    (errCause !is IllegalStateException &&
                        error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK))
        val isIsoNpe =
            error != null &&
                error.errorCode == PlaybackException.ERROR_CODE_UNSPECIFIED &&
                errCause is NullPointerException

        val mountedIso = p.activeIsoMountedUrl
        if (mountedIso != null &&
            error != null &&
            ((isIsoNpe && !p.isoSafeTsFallbackAttempted) ||
                (isIsoStuck &&
                    p.isoStuckRecoveryCount < 3 &&
                    !(!p.readySent &&
                        p.isoStuckRecoveryCount >= 1 &&
                        BluRayTsPayloadReaderFactory.getLastPmtSummary().isEmpty())))
        ) {
            var resumeMs = 0L
            try {
                val curExo = p.exo
                if (curExo != null) {
                    resumeMs = maxOf(0L, curExo.currentPosition)
                }
            } catch (_: Throwable) {
            }
            val targetResumeMs = resumeMs
            if (isIsoNpe) {
                p.isoSafeTsFallbackAttempted = true
                AppLog.w(
                    "MoviePlayer",
                    "ISO NPE detected; retrying with Blu-ray safe-audio TS extractor (keeping PGS/DTS-HD) at ${targetResumeMs}ms",
                    null,
                )
            } else {
                p.isoStuckRecoveryCount++
                val switchToMultiPmt = !p.readySent && !p.isoSafeTsFallbackAttempted
                if (!p.readySent) {
                    p.isoSafeTsFallbackAttempted = true
                    val curLvl = MoviePlayer.lookupIsoFallbackLevel(mountedIso, p.uri)
                    val nextLvl = minOf(3, maxOf(curLvl + 1, if (p.isoStuckRecoveryCount >= 2) 3 else 2))
                    MoviePlayer.rememberIsoFallbackLevelAll(mountedIso, p.uri, nextLvl)
                }
                KinoPlaybackStageTracker.setStage(
                    if (p.isoStuckRecoveryCount >= 2) {
                        "正在精简音轨重试 (${p.isoStuckRecoveryCount}/3)…"
                    } else {
                        "正在切换兼容音轨重试 (${p.isoStuckRecoveryCount}/3)…"
                    },
                )
                AppLog.w(
                    "MoviePlayer",
                    "ISO StuckPlayer #${p.isoStuckRecoveryCount} detected (ready=${p.readySent}); " +
                        (if (switchToMultiPmt) {
                            "escalating Blu-ray TS extractor at "
                        } else {
                            "resuming Blu-ray TS extractor at "
                        }) +
                        "${targetResumeMs}ms",
                    null,
                )
            }
            val retryUri = Uri.parse(mountedIso)
            val retryMime =
                if (mountedIso.contains(".vob")) MimeTypes.VIDEO_MPEG else MimeTypes.VIDEO_MP2T
            val retryTicket = p.preparation
            val retryScope = p.probeScope ?: RequestScope()
            val clearAudioOverride = isIsoNpe
            p.onMain(
                Callable<Any?> {
                    if (!p.released && p.preparation == retryTicket) {
                        val curExo = p.exo
                        if (curExo != null) {
                            try {
                                curExo.stop()
                                curExo.clearMediaItems()
                                if (clearAudioOverride) {
                                    curExo.trackSelectionParameters =
                                        curExo.trackSelectionParameters
                                            .buildUpon()
                                            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                                            .build()
                                }
                            } catch (_: Throwable) {
                            }
                        }
                        p.loadControl?.trimAllocator()
                        p.startExoPrepare(
                            retryUri,
                            Collections.emptyMap(),
                            retryScope,
                            retryMime,
                            false,
                            retryTicket,
                        )
                        if (targetResumeMs > 0L) {
                            try {
                                p.exo?.seekTo(targetResumeMs)
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    null
                },
            )
            return
        }

        if (errCause is HttpDataSource.InvalidResponseCodeException &&
            !p.httpExpiryRetryAttempted &&
            p.exo != null
        ) {
            val httpCode = errCause.responseCode
            val curPos = maxOf(0L, p.exo?.currentPosition ?: 0L)
            if ((httpCode == 403 || httpCode == 410 || httpCode == 416) && curPos > 5000L) {
                p.httpExpiryRetryAttempted = true
                AppLog.w(
                    "UpstreamHttp",
                    "Mid-playback HTTP $httpCode at ${curPos}ms; retrying stream",
                    null,
                )
                p.onMain(
                    Callable<Any?> {
                        val curExo = p.exo
                        if (!p.released && curExo != null) {
                            try {
                                curExo.prepare()
                                curExo.seekTo(curPos)
                                curExo.playWhenReady = true
                            } catch (_: Throwable) {
                            }
                        }
                        null
                    },
                )
                return
            }
        }

        val isLive = p.options?.optBoolean("live", false) == true
        val recentSeek =
            p.lastSeekElapsedMs > 0L &&
                (SystemClock.elapsedRealtime() - p.lastSeekElapsedMs <= 15_000L)
        val seekRecoverableErr =
            recentSeek &&
                p.seekErrorRecoveryCount < 2 &&
                error != null &&
                (error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                    isIsoStuck)
        val curUri = p.uri
        val isStartupRstreamStuck =
            !seekRecoverableErr &&
                !p.readySent &&
                curUri != null &&
                KinoRustStreamEngine.isRustStreamUrl(curUri.toString())
        if (mountedIso == null &&
            curUri != null &&
            error != null &&
            !isStartupRstreamStuck &&
            ((!p.netdiskStuckFallbackAttempted &&
                (error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT || isIsoStuck)) ||
                seekRecoverableErr) &&
            !isLive
        ) {
            if (seekRecoverableErr) {
                p.seekErrorRecoveryCount++
                KinoHlsPrefetcher.clear()
            } else {
                p.netdiskStuckFallbackAttempted = true
                p.disableChunkReadAhead = true
            }
            var resumeMs = 0L
            var totalDurMs = 0L
            try {
                val curExo = p.exo
                if (curExo != null) {
                    resumeMs = maxOf(0L, curExo.currentPosition)
                    val d = curExo.duration
                    if (d > 0L && d != C.TIME_UNSET) totalDurMs = d
                }
            } catch (_: Throwable) {
            }
            if (seekRecoverableErr) {
                var nudged = resumeMs + 2500L
                if (totalDurMs > 2000L && nudged >= totalDurMs - 1000L) {
                    nudged = maxOf(0L, totalDurMs - 1000L)
                }
                resumeMs = nudged
            }
            val targetResumeMs = resumeMs
            val retryHeaders = p.headers
            val retryTicket = p.preparation
            val retryScope = p.probeScope ?: RequestScope()
            AppLog.w(
                "MoviePlayer",
                (if (seekRecoverableErr) {
                    "Post-seek recovery #${p.seekErrorRecoveryCount}; nudging past stall to "
                } else {
                    "Netdisk StuckPlayer detected; retrying single-lane at "
                }) + "${targetResumeMs}ms",
                null,
            )
            p.onMain(
                Callable<Any?> {
                    if (!p.released && p.preparation == retryTicket) {
                        p.startExoPrepare(
                            curUri,
                            retryHeaders,
                            retryScope,
                            null,
                            false,
                            retryTicket,
                        )
                        if (targetResumeMs > 0L) {
                            try {
                                p.exo?.seekTo(targetResumeMs)
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    null
                },
            )
            return
        }

        if (!p.isoFallbackAttempted &&
            mountedIso == null &&
            curUri != null &&
            error != null &&
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED &&
            !isLive
        ) {
            val sch = curUri.scheme
            if ("http".equals(sch, ignoreCase = true) ||
                "https".equals(sch, ignoreCase = true) ||
                "file".equals(sch, ignoreCase = true)
            ) {
                p.isoFallbackAttempted = true
                val probeHeaders = p.headers
                val errTicket = p.preparation
                val errScope = p.probeScope ?: RequestScope()
                try {
                    KinoExecutors.executeIo {
                        val mountedUrl = BlurayIsoProxy.probeAndMount(curUri, probeHeaders)
                        if (mountedUrl != null) {
                            if (p.released || errScope.cancelled || p.preparation != errTicket) {
                                BlurayIsoProxy.abort(mountedUrl)
                                return@executeIo
                            }
                            p.activeIsoMountedUrl = mountedUrl
                            val mountedUri = Uri.parse(mountedUrl)
                            val isoMime =
                                if (mountedUrl.contains(".vob")) {
                                    MimeTypes.VIDEO_MPEG
                                } else {
                                    MimeTypes.VIDEO_MP2T
                                }
                            p.onMain(
                                Callable<Any?> {
                                    if (!p.released && p.preparation == errTicket) {
                                        p.startExoPrepare(
                                            mountedUri,
                                            Collections.emptyMap(),
                                            errScope,
                                            isoMime,
                                            false,
                                            errTicket,
                                        )
                                    }
                                    null
                                },
                            )
                        } else {
                            p.onMain(
                                Callable<Any?> {
                                    if (!p.released && p.preparation == errTicket) {
                                        val epName = p.options?.optString("_episodeName", "") ?: ""
                                        val curExo = p.exo
                                        if (!p.hlsFallbackAttempted &&
                                            curExo != null &&
                                            p.mediaSourceFactory != null &&
                                            MoviePlayer.shouldRetryAsHlsFallback(
                                                p.mediaMime,
                                                epName,
                                                curUri,
                                            )
                                        ) {
                                            p.hlsFallbackAttempted = true
                                            p.mediaMime = MimeTypes.APPLICATION_M3U8
                                            try {
                                                curExo.setMediaSource(p.playbackSource(curUri))
                                                curExo.prepare()
                                                return@Callable null
                                            } catch (_: Exception) {
                                            }
                                        }
                                        p.lastError = error.errorCodeName
                                        val listener = p.errorListener
                                        listener?.onError(p, error.errorCode, 0)
                                    }
                                    null
                                },
                            )
                        }
                    }
                    return
                } catch (_: Throwable) {
                    // Fall through to HLS/progressive fallback or fatal error reporting
                }
            }
        }

        if (!p.hlsFallbackAttempted &&
            curUri != null &&
            error != null &&
            p.exo != null &&
            p.mediaSourceFactory != null
        ) {
            val scheme = curUri.scheme
            if ("http".equals(scheme, ignoreCase = true) ||
                "https".equals(scheme, ignoreCase = true)
            ) {
                val epName = p.options?.optString("_episodeName", "") ?: ""
                val curExo = p.exo
                if (curExo != null) {
                    if ((error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) &&
                        MoviePlayer.shouldRetryAsHlsFallback(p.mediaMime, epName, curUri)
                    ) {
                        p.hlsFallbackAttempted = true
                        p.mediaMime = MimeTypes.APPLICATION_M3U8
                        try {
                            curExo.setMediaSource(p.playbackSource(curUri))
                            curExo.prepare()
                            return
                        } catch (_: Exception) {
                        }
                    } else if (MoviePlayer.retryUnverifiedManifest(
                            p.ambiguousMediaName,
                            p.explicitMediaMime,
                            error.errorCode,
                        ) ||
                        ((p.ijkMode || isLive) &&
                            MimeTypes.APPLICATION_M3U8.equals(p.mediaMime, ignoreCase = true) &&
                            (error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
                    ) {
                        p.hlsFallbackAttempted = true
                        p.explicitMediaMime = p.ambiguousMediaName
                        p.mediaMime = if (p.ambiguousMediaName) MediaContentProbe.BINARY else null
                        try {
                            curExo.setMediaSource(p.playbackSource(curUri))
                            curExo.prepare()
                            return
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }

        dispatchFatalError(p, error)
    }
}
