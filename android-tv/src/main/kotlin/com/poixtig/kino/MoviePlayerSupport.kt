// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoExecutors
import android.content.Context
import android.media.MediaCodec
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * Shared HTTP client factory, decoder/buffer helpers, and periodic Netdiag ticker extracted from
 * [MoviePlayer] to keep the player adapter focused on ExoPlayer lifecycle and playback state.
 */
internal object MoviePlayerSupport {
    private val RX_CODEC_COMPONENT: Pattern = Pattern.compile("(?i)(omx|c2)(\\.[a-z0-9_-]+){2,}")
    private val RX_CODEC_DIAGNOSTIC: Pattern =
        Pattern.compile("android\\.media\\.MediaCodec\\.error_(neg_)?[0-9]{1,10}")
    private val SAFE_DISP_SEQ = AtomicInteger(1)

    @Volatile
    private var sDefaultUserAgent: String? = null

    @Volatile
    private var sharedMediaHttp: OkHttpClient? = null

    @Volatile
    private var sharedLoopbackMediaHttp: OkHttpClient? = null

    @Volatile
    private var sharedIjkMediaHttp: OkHttpClient? = null

    @JvmStatic
    fun mediaHttpClient(): OkHttpClient {
        val existing = sharedMediaHttp
        if (existing != null) return existing
        synchronized(this) {
            sharedMediaHttp?.let { return it }
            com.poixtig.kino.core.KinoNetworkDns.setLogSink { tag, msg -> AppLog.i(tag, msg) }
            com.poixtig.kino.media.NetdiskRangeReadAhead.setLogSink { tag, msg -> AppLog.i(tag, msg) }
            val disp = createSafeDispatcher("kino-media-ok", 80, 32)
            val created =
                OkHttpClient.Builder()
                    .dispatcher(disp)
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .dns(com.poixtig.kino.core.KinoNetworkDns)
                    .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
                    .build()
            sharedMediaHttp = created
            return created
        }
    }

    @JvmStatic
    fun createSafeDispatcher(poolName: String, maxReq: Int, maxPerHost: Int): Dispatcher {
        val factory = ThreadFactory { r ->
            val t =
                Thread(
                    {
                        try {
                            r.run()
                        } catch (err: RuntimeException) {
                            AppLog.w("OkHttpGuard", "caught runtime error on $poolName: $err")
                        }
                    },
                    "$poolName-${SAFE_DISP_SEQ.getAndIncrement()}",
                )
            t.isDaemon = true
            t.uncaughtExceptionHandler =
                Thread.UncaughtExceptionHandler { th, ex ->
                    AppLog.w("OkHttpGuard", "uncaught on ${th.name}: $ex")
                }
            t
        }
        val exec = KinoExecutors.newOkHttpPool(
            namePrefix = poolName,
            maxThreads = Int.MAX_VALUE,
            keepAliveSeconds = 60L,
            threadFactory = factory,
        )
        val disp = Dispatcher(exec)
        disp.maxRequests = maxReq
        disp.maxRequestsPerHost = maxPerHost
        return disp
    }

    @JvmStatic
    fun loopbackMediaHttpClient(): OkHttpClient {
        val existing = sharedLoopbackMediaHttp
        if (existing != null) return existing
        synchronized(this) {
            sharedLoopbackMediaHttp?.let { return it }
            val created =
                mediaHttpClient()
                    .newBuilder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(45, TimeUnit.SECONDS)
                    .build()
            sharedLoopbackMediaHttp = created
            return created
        }
    }

    @JvmStatic
    fun ijkMediaHttpClient(): OkHttpClient {
        val existing = sharedIjkMediaHttp
        if (existing != null) return existing
        synchronized(this) {
            sharedIjkMediaHttp?.let { return it }
            val created =
                mediaHttpClient()
                    .newBuilder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(45, TimeUnit.SECONDS)
                    .build()
            sharedIjkMediaHttp = created
            return created
        }
    }

    @JvmStatic
    fun safeBufferBytes(maxHeapBytes: Long): Int {
        val minBytes = 48L * 1024L * 1024L
        val maxBytes = 256L * 1024L * 1024L
        val scaled = (maxHeapBytes * 45L) / 100L
        return maxOf(minBytes, minOf(maxBytes, scaled)).toInt()
    }

    @JvmStatic
    fun isPlatformSoftwareDecoder(decoderName: String?): Boolean {
        if (decoderName.isNullOrEmpty()) return false
        val lower = decoderName.lowercase(Locale.ROOT)
        return lower.startsWith("c2.android.") ||
            lower.startsWith("omx.google.") ||
            lower.contains("ffmpeg") ||
            lower.contains("libvpx") ||
            lower.contains("dav1d")
    }

    @JvmStatic
    fun defaultUserAgent(@Suppress("UNUSED_PARAMETER") context: Context?): String {
        val existing = sDefaultUserAgent
        if (existing != null) return existing
        val ua = Cms.MOBILE_USER_AGENT
        sDefaultUserAgent = ua
        return ua
    }

    /** Keep only the last failed candidate in this preparation. No exception text or media data. */
    internal class VideoDecoderInitFailure {
        @JvmField
        var name: String = ""

        @JvmField
        var code: String = ""

        fun clear() {
            name = ""
            code = ""
        }

        fun record(decoderName: String?, diagnostic: String?, cause: Throwable?) {
            name =
                if (decoderName != null &&
                    decoderName.length <= 128 &&
                    RX_CODEC_COMPONENT.matcher(decoderName).matches()
                ) {
                    decoderName
                } else {
                    "unknown"
                }
            code =
                when {
                    diagnostic != null &&
                        diagnostic.length <= 48 &&
                        RX_CODEC_DIAGNOSTIC.matcher(diagnostic).matches() -> diagnostic
                    cause is MediaCodec.CodecException -> "codec_error"
                    cause is IllegalArgumentException -> "invalid_argument"
                    cause is IllegalStateException -> "invalid_state"
                    cause is SecurityException -> "security_error"
                    cause is IOException -> "io_error"
                    else -> "init_failed"
                }
        }
    }

    @Volatile
    private var steadyNetdiagTickCount = 0

    @JvmStatic
    fun runNetdiagTick(p: MoviePlayer, selfTicker: Runnable) {
        val exo = p.exo
        if (p.released || !p.netdiagTickerRunning || exo == null) {
            p.netdiagTickerRunning = false
            return
        }
        try {
            val posMs = maxOf(0L, exo.currentPosition)
            val bufMs = maxOf(0L, exo.bufferedPosition - posMs)
            val isBufferingState = exo.playbackState == Player.STATE_BUFFERING
            val pf = p.aheadPrefetcher
            if (pf != null) {
                pf.onPlayhead(posMs)
                pf.onPlaybackState(isBufferingState, bufMs)
            }
            val allocMiB = p.loadControl?.let { it.allocatedBytes() / (1024 * 1024) } ?: 0
            val targetMiB = p.loadControl?.let { it.targetBufferBytes() / (1024 * 1024) } ?: 0
            val liveRate = maxOf(0L, p.networkSpeedBytesPerSec())
            var snap: MediaDiskCache.SessionDiagSnapshot? = null
            var rustSnap: com.poixtig.kino.media.KinoRustStreamEngine.RustDiagSnapshot? = null
            val rustUrl = p.activeRustStreamUrl
            if (rustUrl != null) {
                val rsid = com.poixtig.kino.media.KinoRustStreamEngine.extractSid(rustUrl)
                if (rsid != null) {
                    rustSnap = com.poixtig.kino.media.KinoRustStreamEngine.snapshotSessionDiag(rsid)
                    if (rustSnap != null && rustSnap.bitrateKbps <= 0L) {
                        val rTotal = rustSnap.contentLength
                        val rDurMs = exo.duration
                        if (rTotal > 0L && rDurMs > 0L && rDurMs != C.TIME_UNSET) {
                            val rFallbackBps = (rTotal * 8_000L) / rDurMs
                            com.poixtig.kino.media.KinoRustStreamEngine.updateBitrateByUrl(
                                rustUrl,
                                rFallbackBps,
                            )
                        }
                    }
                }
            }
            val kcacheUrl = p.activeKcacheUrl
            if (kcacheUrl != null) {
                val dc = MediaDiskCache.currentInstance()
                val sid = MediaDiskCache.extractSid(kcacheUrl)
                if (dc != null && sid != null) {
                    snap = dc.snapshotSessionDiag(sid)
                }
            }
            val ndRes =
                com.poixtig.kino.media.KinoPlaybackDiagFormatter.formatUnifiedNetdiag(
                    rustSnap,
                    snap?.sid,
                    snap?.provider,
                    snap?.modeCode,
                    snap?.bitrateKbps ?: 0L,
                    snap?.rateBytesPerSec ?: 0L,
                    snap?.host,
                    snap?.sliceBytes ?: 0,
                    snap?.lanes ?: 0,
                    snap?.ttfbMs ?: 0L,
                    snap?.retries ?: 0,
                    snap?.cacheHitPercent ?: 0,
                    p.activeIsoMountedUrl,
                    liveRate,
                    bufMs,
                    allocMiB,
                    targetMiB,
                    isHlsProxy = p.uri?.toString()?.contains("/hls?") == true,
                    hlsUpstreamHost = MediaUpstreamClient.lastGlobalHost.ifEmpty { "-" },
                    hlsUpstreamTtfbMs = MediaUpstreamClient.lastGlobalTtfbMs,
                )
            val line = ndRes.line
            val isoBitrateKbps = ndRes.isoBitrateKbps
            if (rustSnap == null && snap == null) {
                if (p.activeIsoMountedUrl != null && isoBitrateKbps > 0L) {
                    val requiredBytesPerSec = (isoBitrateKbps * 1000L) / 8L
                    val ewmaBytesPerSec = com.poixtig.kino.media.KinoNetdiag.updateEwma(0L)
                    val sinceSeekMs =
                        if (p.lastSeekElapsedMs > 0L) {
                            SystemClock.elapsedRealtime() - p.lastSeekElapsedMs
                        } else {
                            Long.MAX_VALUE
                        }
                    val inPostSeekWarmup = sinceSeekMs in 0L until 15_000L
                    if (!inPostSeekWarmup &&
                        MoviePlayer.shouldWarnIsoUnderSpeed(
                            ewmaBytesPerSec,
                            liveRate,
                            requiredBytesPerSec,
                            bufMs,
                            allocMiB,
                            targetMiB,
                        )
                    ) {
                        if (++p.isoUnderSpeedTicks >= 3 && !p.isoUnderSpeedWarned) {
                            p.isoUnderSpeedWarned = true
                            val warnMsg =
                                String.format(
                                    Locale.US,
                                    "当前网速 %.1f MB/s，低于本片原盘所需 %.1f MB/s，建议换线或切 1080p",
                                    ewmaBytesPerSec / (1024.0 * 1024.0),
                                    requiredBytesPerSec / (1024.0 * 1024.0),
                                )
                            com.poixtig.kino.media.KinoPlaybackStageTracker.setStage(warnMsg)
                            AppLog.w("PlaybackRoute", "isoUnderSpeed $warnMsg")
                        }
                    } else {
                        p.isoUnderSpeedTicks = 0
                    }
                }
            }
            val veryHealthy =
                p.readySent &&
                    exo.playbackState == Player.STATE_READY &&
                    p.lastRebufferStartMs == 0L &&
                    bufMs >= 15_000L
            val shouldEmitLog =
                if (veryHealthy) {
                    val count = ++steadyNetdiagTickCount
                    count == 1 || count % 4 == 0
                } else {
                    steadyNetdiagTickCount = 0
                    true
                }
            if (shouldEmitLog) {
                AppLog.i("Netdiag", line)
            }
        } catch (err: RuntimeException) {
            AppLog.w("Netdiag", "tick failed: ${err.message}")
        }
        val activeExo = p.exo
        if (!p.released && p.netdiagTickerRunning) {
            val steadyHealthy =
                p.readySent &&
                    activeExo != null &&
                    activeExo.playbackState == Player.STATE_READY &&
                    p.lastRebufferStartMs == 0L &&
                    maxOf(0L, activeExo.bufferedPosition - maxOf(0L, activeExo.currentPosition)) >= 6_000L
            p.main.postDelayed(selfTicker, if (steadyHealthy) 15_000L else 5_000L)
        }
    }
}
