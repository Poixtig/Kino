// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.ActivityManager
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoNetworkDns
import com.poixtig.kino.media.KinoHdrPolicy
import com.poixtig.kino.media.KinoIsoEngine
import com.poixtig.kino.media.KinoMedia3Tuning
import com.poixtig.kino.media.KinoNetdiag
import com.poixtig.kino.media.KinoPlaybackDiagFormatter
import com.poixtig.kino.media.KinoPlaybackStageTracker
import com.poixtig.kino.media.KinoRustStreamEngine
import com.poixtig.kino.media.KinoStallRecoveryPolicy
import com.poixtig.kino.media.NetdiskAheadPrefetcher
import com.poixtig.kino.media.NetdiskRangeReadAhead
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/**
 * Small Media3 adapter for the app's existing TV controls. All player access is marshalled to the
 * main looper, including reads made by device instrumentation.
 */
public open class MoviePlayer private constructor(
    context: Context,
    initializeExo: Boolean,
    requestedDecoder: Int,
    forceIjk: Boolean
) {
    public fun interface OnPreparedListener {
        fun onPrepared(player: MoviePlayer)
    }

    public fun interface OnCompletionListener {
        fun onCompletion(player: MoviePlayer)
    }

    fun interface OnPlayIntentListener {
        fun changed(wantsPlayback: Boolean)
    }

    /** Optional TV marker observer, not a command or a seek request acknowledgement. */
    fun interface OnSeekPositionListener {
        fun position(player: MoviePlayer, actualPosition: Long)
    }

    public fun interface OnVideoSizeChangedListener {
        fun onVideoSizeChanged(player: MoviePlayer, width: Int, height: Int)
    }

    public fun interface OnErrorListener {
        fun onError(player: MoviePlayer, what: Int, extra: Int): Boolean
    }

    public fun interface OnTextTracksChangedListener {
        fun onTextTracksChanged()
    }

    public fun interface OnAudioTracksChangedListener {
        fun onAudioTracksChanged()
    }

    public interface OnVideoOutputListener {
        fun onFileOpened(player: MoviePlayer)
        fun onVideoTrackPresence(player: MoviePlayer, hasVideoTrack: Boolean)
        fun onFirstFrameRendered(player: MoviePlayer, surface: Surface?, firstFrameMs: Long)
        fun onVideoOutputUnconfirmed(player: MoviePlayer, reason: String)
        fun onVideoDecoderStartupStalled(player: MoviePlayer) {}
        fun onVideoOutputConfigured(player: MoviePlayer, surface: Surface?, configured: Boolean) {}
    }

    public fun interface OnHdrChangedListener {
        fun onHdrChanged(hdr: Boolean)
    }

    public fun interface OnBufferingListener {
        fun onBufferingChanged(buffering: Boolean, percent: Int)
    }

    public fun interface SubtitleListener {
        fun text(text: CharSequence)
    }

    public fun interface CueListener {
        fun cues(group: CueGroup)
    }

    public class ChapterMark(title: String?, startSec: Int, endSec: Int) {
        @JvmField val title: String = title?.trim() ?: ""
        @JvmField val startSec: Int = max(0, startSec)
        @JvmField val endSec: Int = max(0, endSec)
    }

    public class LoadControlProfile @JvmOverloads constructor(
        @JvmField val minBufferMs: Int,
        @JvmField val maxBufferMs: Int,
        @JvmField val startBufferMs: Int,
        @JvmField val rebufferMs: Int,
        @JvmField val targetBufferBytes: Int,
        @JvmField val prioritizeTimeOverSize: Boolean,
        @JvmField val backBufferMs: Int = 15000
    )

    /** API-23-safe startup indicator read from ExoPlayer loader threads. */
    fun interface StartupState {
        fun isPlaybackStarted(): Boolean
    }

    class DecoderStartupStall {
        @JvmField var stalledSince = -1L
        @JvmField var reported = false

        fun observe(now: Long, eligible: Boolean, loading: Boolean, bufferedMs: Long): Boolean {
            if (KinoStallRecoveryPolicy.shouldResetDecoderStall(eligible, loading, bufferedMs)) {
                stalledSince = -1L
                return false
            }
            if (stalledSince < 0L) stalledSince = now
            if (reported || !KinoStallRecoveryPolicy.isDecoderStartupStalled(now, stalledSince)) {
                return false
            }
            reported = true
            return true
        }

        fun reset() {
            stalledSince = -1L
            reported = false
        }
    }

    class ResilientLoadErrorPolicy @JvmOverloads constructor(
        private val live: Boolean,
        private val startupState: StartupState? = null
    ) : DefaultLoadErrorHandlingPolicy(3) {
        private fun isStarted(): Boolean = startupState == null || startupState.isPlaybackStarted()

        override fun getMinimumLoadableRetryCount(dataType: Int): Int =
            KinoMovieTrackAndReleaseController.computeMinimumLoadableRetryCount(isStarted(), live)

        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            KinoMovieTrackAndReleaseController.computeRetryDelayMs(isStarted(), loadErrorInfo, live)
    }

    /**
     * Transparently chains loopback 206 byte-range chunks for LocalProxy.
     */
    internal class ChunkedProxyDataSource(
        innerFactory: DataSource.Factory,
        startupState: StartupState?,
        disableReadAheadSupplier: BooleanSupplierCompat?
    ) : MoviePlayerChunkedDataSource(innerFactory, startupState, disableReadAheadSupplier) {
        fun interface BooleanSupplierCompat {
            fun getAsBoolean(): Boolean
        }

        class Factory @JvmOverloads constructor(
            private val innerFactory: DataSource.Factory,
            private val startupState: StartupState? = null,
            private val disableReadAheadSupplier: BooleanSupplierCompat? = null
        ) : DataSource.Factory {
            override fun createDataSource(): DataSource =
                ChunkedProxyDataSource(innerFactory, startupState, disableReadAheadSupplier)
        }

        companion object {
            const val HEADER_CHUNKED_CLIENT: String = MoviePlayerChunkedDataSource.HEADER_CHUNKED_CLIENT
            @JvmField val MAX_CHUNK_RETRIES: Int = MoviePlayerChunkedDataSource.MAX_CHUNK_RETRIES
        }
    }

    public constructor(context: Context) : this(context, true, -1, false)
    public constructor(context: Context, decoderMode: Int) : this(context, true, decoderMode, false)
    public constructor(context: Context, decoderMode: Int, forceIjk: Boolean) :
        this(context, true, decoderMode, forceIjk)
    protected constructor(context: Context, initializeExo: Boolean) :
        this(context, initializeExo, -1, false)

    @JvmField var playIntentListener: OnPlayIntentListener? = null
    @JvmField var seekPositionListener: OnSeekPositionListener? = null
    private val seekClockLock = Any()
    @Volatile private var seekGeneration = 0L
    @Volatile private var completedSeekGeneration = 0L
    @Volatile private var lastSeekTargetMs = -1
    @Volatile private var lastSeekPrePosMs = -1
    @JvmField @Volatile var exoPendingSeekGen = 0L
    @Volatile private var exoSeekDiscontinuitySeen = false
    @JvmField @Volatile var lastUserSeekMs = 0L

    @JvmField var textTracksChangedListener: OnTextTracksChangedListener? = null
    @JvmField var audioTracksChangedListener: OnAudioTracksChangedListener? = null

    @JvmField val main: Handler = Handler(Looper.getMainLooper())
    @JvmField val context: Context = context.applicationContext
    @JvmField var exo: ExoPlayer? = null
    @JvmField internal var loadControl: TvExoLoadControl? = null
    @JvmField internal var activeRenderers: DecoderRenderersFactory? = null
    @JvmField internal var dvToneMapSurface: DvProfile5GlToneMapSurface? = null
    private var dvToneMapPendingSurface: Surface? = null
    private var audioEffects: TvAudioEffectProcessor? = null
    @JvmField var uri: Uri? = null
    @JvmField var headers: Map<String, String> = Collections.emptyMap()
    @JvmField var preparedListener: OnPreparedListener? = null
    @JvmField var completionListener: OnCompletionListener? = null
    @JvmField var sizeListener: OnVideoSizeChangedListener? = null
    @JvmField var errorListener: OnErrorListener? = null
    @JvmField var hdrChangedListener: OnHdrChangedListener? = null
    @JvmField var bufferingListener: OnBufferingListener? = null
    @JvmField @Volatile var bufferingActive = false
    @JvmField var rebufferCount = 0
    @JvmField var rapidShortStallCount = 0
    @JvmField var livelockNudgeCount = 0
    @JvmField var lastLivelockNudgeMs = 0L
    @JvmField @Volatile var forceHevcFallbackForDv = false
    @JvmField @Volatile var dvProfile8CompatRetryDone = false

    internal fun enableDvProfile8RelaxedMode() {
        dvProfile8CompatRetryDone = true
        activeRenderers?.dvProfile8RelaxedMode = true
    }

    internal fun enableHevcFallbackForDv() {
        forceHevcFallbackForDv = true
        activeRenderers?.forceHevcFallbackForDv = true
    }
    @JvmField var httpExpiryRetryAttempted = false
    @JvmField var loggedMediaTracks = false
    @JvmField var lastRebufferStartMs = 0L
    @JvmField val transferredBytesTotal: AtomicLong = AtomicLong(0L)
    @JvmField @Volatile var transferCounterInstalled = false
    @JvmField var lastRateBytesSample = 0L
    @JvmField var lastRateTimeMs = 0L
    @JvmField @Volatile var lastMeasuredBytesPerSec = -1L
    @JvmField @Volatile var readySent = false
    @JvmField var unsupportedVideo = false
    @JvmField var hdrVideo = false
    @JvmField var unsupportedDvProfile5 = false
    @JvmField @Volatile var released = false
    @JvmField var preparation = 0
    @Volatile private var prepareDiagSeq: Int = 0
    @JvmField @Volatile var probeScope: RequestScope? = null
    @JvmField var prepareStarted = 0L
    @JvmField var firstFrameMs = -1L
    @JvmField var firstByteMs = -1L
    @JvmField var tracksReadyMs = -1L
    @JvmField var lastError = ""
    @JvmField var videoDecoder = ""
    @JvmField var audioDecoder = ""
    @JvmField @Volatile var totalDroppedVideoFrames = 0L
    private val videoInitFailure = MoviePlayerSupport.VideoDecoderInitFailure()
    @JvmField val decoderStartupStall: DecoderStartupStall = DecoderStartupStall()
    @JvmField val checkDecoderStartup: Runnable = Runnable { checkDecoderStartup() }
    @JvmField val checkDvBlackScreen: Runnable = Runnable { checkDvBlackScreen() }
    @JvmField var hardwareInitFailed = false
    @JvmField var lastHttpStatus = 0
    @JvmField var lastErrorTrack = 0
    @JvmField @Volatile var lastTlsError = false
    @JvmField @Volatile var currentSurface: Surface? = null
    @Volatile private var firstFrameRenderedOnCurrentSurface = false
    @JvmField @Volatile var hasVideoTrack: Boolean? = null
    @JvmField @Volatile var videoOutputListener: OnVideoOutputListener? = null
    @JvmField var options: JSONObject = JSONObject()
    @JvmField var mediaSourceFactory: DefaultMediaSourceFactory? = null
    @JvmField var directMovieFactory: ProgressiveMediaSource.Factory? = null
    @JvmField var subtitleDataSourceFactory: DataSource.Factory? = null
    @JvmField val televisionSubtitles: Boolean =
        context is KinoAppHost && context.isTvMode()
    @JvmField var mediaMime: String? = null
    @JvmField @Volatile var activeIsoMountedUrl: String? = null
    @JvmField var explicitMediaMime = false
    @JvmField var ambiguousMediaName = false
    @JvmField var hlsFallbackAttempted = false
    @JvmField var isoFallbackAttempted = false
    @JvmField var isoSafeTsFallbackAttempted = false
    @JvmField var isoStuckRecoveryCount = 0
    @JvmField var netdiskStuckFallbackAttempted = false
    @JvmField var lastSeekElapsedMs = 0L
    @JvmField var seekErrorRecoveryCount = 0
    @JvmField @Volatile var disableChunkReadAhead = false
    @JvmField @Volatile var inProcessProxySpeed = false
    @JvmField @Volatile var isoUpstreamProxySpeed = false
    @JvmField @Volatile var rustUpstreamProxySpeed = false
    @JvmField val ijkMode: Boolean = forceIjk
    @JvmField var subtitleListener: SubtitleListener? = null
    @JvmField var cueListener: CueListener? = null

    private var maxKnownDurationMs = 0
    @JvmField var activeKcacheUrl: String? = null
    @JvmField var activeRustStreamUrl: String? = null
    @JvmField var aheadPrefetcher: NetdiskAheadPrefetcher? = null
    private var autoSwitched32BitAudio = false
    @JvmField var isoUnderSpeedTicks = 0
    @JvmField var isoUnderSpeedWarned = false
    @JvmField @Volatile var lastAudioTrackSwitchMs = 0L
    @JvmField var netdiagTickerRunning = false
    private val netdiagTicker: Runnable =
        object : Runnable {
            override fun run() {
                MoviePlayerSupport.runNetdiagTick(this@MoviePlayer, this)
            }
        }

    init {
        if (initializeExo) {
            onMain(
                Callable<Unit?> {
                    val userDecoder =
                        com.poixtig.kino.core.KinoSettingsRepository.current(this.context).decoderMode
                    val decoderMode =
                        if (requestedDecoder >= 0) {
                            requestedDecoder
                        } else if (this.ijkMode && userDecoder == 0) {
                            3
                        } else {
                            userDecoder
                        }
                    val initialPrefs = com.poixtig.kino.core.KinoSettingsRepository.bind(this.context)
                    val dsp =
                        TvAudioEffectProcessor(
                            initialPrefs.getInt(Prefs.AUDIO_EFFECT, 0),
                            initialPrefs.getInt(Prefs.LOUDNESS_BOOST, 0)
                        )
                    audioEffects = dsp
                    val renderers = DecoderRenderersFactory(this.context, decoderMode, dsp)
                    activeRenderers = renderers
                    renderers.setMediaCodecSelector { mime, secure, tunneling ->
                        val effectiveMime =
                            if (forceHevcFallbackForDv && MimeTypes.VIDEO_DOLBY_VISION == mime) {
                                MimeTypes.VIDEO_H265
                            } else {
                                mime
                            }
                        var raw: MutableList<MediaCodecInfo> =
                            ArrayList(MediaCodecUtil.getDecoderInfos(effectiveMime, secure, tunneling))
                        if (MimeTypes.AUDIO_E_AC3_JOC == mime) {
                            for (eac3 in MediaCodecUtil.getDecoderInfos(MimeTypes.AUDIO_E_AC3, secure, tunneling)) {
                                if (raw.none { it.name == eac3.name }) {
                                    raw.add(eac3)
                                }
                            }
                        }
                        if (mime.startsWith("video/") && decoderMode != 2) {
                            raw = ArrayList(DecoderRenderersFactory.prioritizeHardwareDecoders(raw))
                        }
                        if (decoderMode == 0 || decoderMode == 3) {
                            raw
                        } else {
                            val selected = ArrayList<MediaCodecInfo>()
                            for (codec in raw) {
                                if (!mime.startsWith("video/") ||
                                    (if (decoderMode == 2) {
                                        DecoderRenderersFactory.isSoftwareCodec(codec)
                                    } else {
                                        !DecoderRenderersFactory.isSoftwareCodec(codec) && codec.hardwareAccelerated
                                    })
                                ) {
                                    selected.add(codec)
                                }
                            }
                            if (selected.isEmpty()) raw else selected
                        }
                    }
                    val userBufferSec = initialPrefs.getInt(Prefs.BUFFER_SECONDS, 50)
                    MediaDiskCache.setTransportModePref(
                        initialPrefs.getInt(Prefs.NETDISK_TRANSPORT_MODE, 0)
                    )
                    var baseMemClassMb = 128
                    var largeMemClassMb = 128
                    var memoryClassMb = 128
                    var lowRamDevice = false
                    try {
                        val am = this.context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                        if (am != null) {
                            baseMemClassMb = am.memoryClass
                            largeMemClassMb = am.largeMemoryClass
                            lowRamDevice = am.isLowRamDevice
                            memoryClassMb =
                                if (lowRamDevice) baseMemClassMb else max(baseMemClassMb, largeMemClassMb)
                        }
                    } catch (_: Throwable) {
                    }
                    val loadProfile =
                        resolveLoadControlProfile(memoryClassMb, lowRamDevice, userBufferSec, this.ijkMode)
                    val lc = TvExoLoadControl(loadProfile, memoryClassMb, lowRamDevice)
                    loadControl = lc
                    AppLog.i(
                        "MoviePlayer",
                        "BufferProfile mem=$baseMemClassMb/${largeMemClassMb}MB lowRam=$lowRamDevice" +
                            " target=${loadProfile.targetBufferBytes / (1024 * 1024)}MiB" +
                            " start=${loadProfile.startBufferMs}ms rebuf=${loadProfile.rebufferMs}ms"
                    )
                    val builtExo =
                        KinoMedia3Tuning.applyTvPlaybackTuning(
                            ExoPlayer.Builder(this.context, renderers)
                                .setVideoChangeFrameRateStrategy(
                                    if (KinoAutoFrameRateController.mode == KinoAutoFrameRateController.MODE_OFF) {
                                        C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                                    } else {
                                        C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                                    }
                                )
                                .setDetachSurfaceTimeoutMs(4_000L)
                                .setLoadControl(lc)
                                .setLooper(Looper.getMainLooper()),
                            this.ijkMode
                        ).build()
                    exo = builtExo
                    val trackParams =
                        DefaultTrackSelector.Parameters.Builder(this.context)
                            .setExceedRendererCapabilitiesIfNecessary(true)
                            .setExceedVideoConstraintsIfNecessary(true)
                            .setExceedAudioConstraintsIfNecessary(true)
                            .setPreferredTextLanguages(
                                "zh-Hans", "zh-CN", "zh-SG", "cmn-Hans", "chs",
                                "zh", "zho", "chi", "cmn",
                                "zh-Hant", "zh-TW", "zh-HK", "zh-MO", "cmn-Hant", "cht"
                            )
                            .setPreferredTextRoleFlags(C.ROLE_FLAG_MAIN)
                            .setSelectUndeterminedTextLanguage(true)
                    val audioPrefMode = initialPrefs.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0)
                    trackParams.setPreferredAudioRoleFlags(C.ROLE_FLAG_MAIN)
                    if (audioPrefMode == SubtitlePreferenceStore.AUDIO_PREF_CHINESE) {
                        trackParams.setPreferredAudioLanguages(
                            "zh-Hans", "zh-CN", "zh-SG", "cmn", "zh", "zho", "chi",
                            "zh-Hant", "zh-TW", "zh-HK", "yue"
                        )
                    }
                    if (initialPrefs.getBoolean(Prefs.PREFER_AAC, false)) {
                        trackParams.setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC)
                    }
                    if (!this.ijkMode && initialPrefs.getBoolean(Prefs.TUNNELED_PLAYBACK, false)) {
                        trackParams.setTunnelingEnabled(true)
                    }
                    builtExo.trackSelectionParameters = trackParams.build()
                    builtExo.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                    builtExo.addAnalyticsListener(
                        object : AnalyticsListener {
                            override fun onVideoDecoderInitialized(
                                time: AnalyticsListener.EventTime,
                                name: String,
                                completed: Long,
                                duration: Long
                            ) {
                                videoDecoder = name
                                if (hardwareInitFailed && isSoftwareVideoDecoderName(name)) {
                                    main.removeCallbacks(checkDecoderStartup)
                                    main.postDelayed(checkDecoderStartup, 2000)
                                }
                            }

                            override fun onVideoDecoderReleased(
                                time: AnalyticsListener.EventTime,
                                name: String
                            ) {
                                if (name == videoDecoder) {
                                    videoDecoder = ""
                                    main.removeCallbacks(checkDecoderStartup)
                                    decoderStartupStall.stalledSince = -1L
                                }
                            }

                            override fun onVideoCodecError(
                                time: AnalyticsListener.EventTime,
                                error: Exception
                            ) {
                                if (released || error !is DecoderInitializationException) return
                                val info = error.codecInfo
                                if (info != null) {
                                    videoInitFailure.record(info.name, error.diagnosticInfo, error.cause)
                                    if (info.hardwareAccelerated) hardwareInitFailed = true
                                }
                            }

                            override fun onAudioDecoderInitialized(
                                time: AnalyticsListener.EventTime,
                                name: String,
                                completed: Long,
                                duration: Long
                            ) {
                                audioDecoder = name
                            }

                            override fun onDroppedVideoFrames(
                                time: AnalyticsListener.EventTime,
                                droppedFrames: Int,
                                elapsedMs: Long
                            ) {
                                if (droppedFrames > 0) {
                                    totalDroppedVideoFrames += droppedFrames
                                }
                            }

                            override fun onRenderedFirstFrame(
                                time: AnalyticsListener.EventTime,
                                output: Any,
                                renderTimeMs: Long
                            ) {
                                if (released) return
                                val expected = currentSurface
                                if (!matchesRenderedOutput(output, expected)) return
                                val elapsed =
                                    if (prepareStarted > 0L) {
                                        max(0L, SystemClock.elapsedRealtime() - prepareStarted)
                                    } else {
                                        0L
                                    }
                                KinoIsoEngine.setStartupTimeoutListener(null)
                                KinoIsoEngine.onIsoFirstFrameRendered()
                                if (!firstFrameRenderedOnCurrentSurface) {
                                    KinoPlaybackStageTracker.clearStage()
                                    if (firstByteMs < 0L && prepareStarted > 0L) {
                                        firstByteMs =
                                            min(elapsed, if (tracksReadyMs >= 0L) tracksReadyMs else elapsed)
                                    }
                                    AppLog.i(
                                        "PlaybackMetrics",
                                        "${KinoNetdiag.formatStartupMilestones(firstByteMs, tracksReadyMs, elapsed)}" +
                                            " vdec=$videoDecoder adec=$audioDecoder"
                                    )
                                }
                                if (firstFrameMs < 0L) {
                                    firstFrameMs = elapsed
                                }
                                firstFrameRenderedOnCurrentSurface = true
                                notifyFirstFrameRendered(expected, firstFrameMs)
                            }
                        }
                    )
                    builtExo.addListener(
                        object : Player.Listener {
                            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                                notifyPlayIntent(playWhenReady)
                            }

                            override fun onPositionDiscontinuity(
                                oldPosition: Player.PositionInfo,
                                newPosition: Player.PositionInfo,
                                reason: Int
                            ) {
                                if (!released &&
                                    (reason == Player.DISCONTINUITY_REASON_SEEK ||
                                        reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)
                                ) {
                                    exoSeekDiscontinuitySeen = true
                                    lastUserSeekMs = SystemClock.elapsedRealtime()
                                    if (exo?.playbackState == Player.STATE_READY) {
                                        confirmSeekCompleted(exoPendingSeekGen)
                                    }
                                    observeSeekPosition(newPosition.positionMs)
                                }
                            }

                            override fun onPlaybackStateChanged(state: Int) {
                                if (released) return
                                if (state == Player.STATE_BUFFERING && readySent) {
                                    notifyBufferingChanged(true, -1)
                                } else if (state == Player.STATE_READY) {
                                    KinoIsoEngine.setStartupTimeoutListener(null)
                                    KinoIsoEngine.onIsoFirstFrameRendered()
                                    loadControl?.finishInitialTransfer()
                                    if (exoSeekDiscontinuitySeen && exoPendingSeekGen > completedSeekGeneration()) {
                                        confirmSeekCompleted(exoPendingSeekGen)
                                    }
                                    if (bufferingActive) {
                                        notifyBufferingChanged(false, 100)
                                    }
                                    maybeStartAheadPrefetcher()
                                    startNetdiagTicker()
                                    if (!readySent && !unsupportedVideo) {
                                        readySent = true
                                        notifyFileOpened()
                                        preparedListener?.onPrepared(this@MoviePlayer)
                                    }
                                } else if (state == Player.STATE_ENDED) {
                                    stopAheadPrefetcher()
                                    if (bufferingActive) {
                                        notifyBufferingChanged(false, 100)
                                    }
                                    completionListener?.onCompletion(this@MoviePlayer)
                                }
                            }

                            override fun onTracksChanged(tracks: Tracks) {
                                KinoMovieTracksAndPrefetchHelper.onTracksChanged(this@MoviePlayer, tracks)
                            }

                            override fun onVideoSizeChanged(size: VideoSize) {
                                if (!released) {
                                    sizeListener?.onVideoSizeChanged(
                                        this@MoviePlayer,
                                        (size.width * size.pixelWidthHeightRatio).roundToInt(),
                                        size.height
                                    )
                                }
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                KinoMovieErrorRecovery.onPlayerError(this@MoviePlayer, error)
                            }

                            override fun onCues(group: CueGroup) {
                                cueListener?.cues(group)
                                val sl = subtitleListener
                                if (sl != null) {
                                    val text = StringBuilder()
                                    for (cue in group.cues) {
                                        if (cue.text != null) {
                                            if (text.isNotEmpty()) text.append('\n')
                                            text.append(cue.text)
                                        }
                                    }
                                    sl.text(text)
                                }
                            }
                        }
                    )
                    null
                }
            )
        }
    }

    open fun setOnPlayIntentListener(listener: OnPlayIntentListener?) {
        playIntentListener = listener
    }

    // Called on the main looper. Buffering alone must never release the screen.
    protected fun notifyPlayIntent(wantsPlayback: Boolean) {
        playIntentListener?.changed(wantsPlayback)
    }

    open fun setOnSeekPositionListener(listener: OnSeekPositionListener?) {
        onMain(
            Callable<Unit?> {
                seekPositionListener = listener
                null
            }
        )
    }

    protected fun observeSeekPosition(actualPosition: Long) {
        seekPositionListener?.position(this, actualPosition)
    }

    protected fun beginSeek(targetMs: Int, prePosMs: Int): Long {
        synchronized(seekClockLock) {
            lastSeekTargetMs = max(0, targetMs)
            lastSeekPrePosMs = prePosMs
            seekGeneration++
            return seekGeneration
        }
    }

    protected fun confirmSeekCompleted(targetGen: Long) {
        synchronized(seekClockLock) {
            if (targetGen <= 0L) return
            val bounded = min(targetGen, seekGeneration)
            if (bounded > completedSeekGeneration) {
                completedSeekGeneration = bounded
            }
        }
    }

    protected fun resetSeekClockState() {
        synchronized(seekClockLock) {
            seekGeneration = 0L
            completedSeekGeneration = 0L
            lastSeekTargetMs = -1
            lastSeekPrePosMs = -1
        }
    }

    open fun supportsSeekConfirmation(): Boolean = true

    open fun isSeekInFlight(): Boolean =
        supportsSeekConfirmation() && seekGeneration > completedSeekGeneration

    fun seekGeneration(): Long = seekGeneration

    fun completedSeekGeneration(): Long = completedSeekGeneration

    fun lastSeekTargetMs(): Int = lastSeekTargetMs

    fun lastSeekPrePosMs(): Int = lastSeekPrePosMs

    open fun setOnTextTracksChangedListener(listener: OnTextTracksChangedListener?) {
        onMain(
            Callable<Unit?> {
                textTracksChangedListener = listener
                null
            }
        )
    }

    open fun setOnAudioTracksChangedListener(listener: OnAudioTracksChangedListener?) {
        onMain(
            Callable<Unit?> {
                audioTracksChangedListener = listener
                null
            }
        )
    }

    fun isBuffering(): Boolean = bufferingActive

    private fun checkDvBlackScreen() {
        KinoMovieBufferingAndDecoderMonitor.checkDvBlackScreen(this)
    }

    private fun checkDecoderStartup() {
        KinoMovieBufferingAndDecoderMonitor.checkDecoderStartup(this)
    }

    fun isIsoMounted(): Boolean = !getActiveIsoMountedUrl().isNullOrEmpty()

    open fun getActiveIsoMountedUrl(): String? = activeIsoMountedUrl

    open fun setOnVideoOutputListener(listener: OnVideoOutputListener?) {
        videoOutputListener = listener
    }

    private inline fun dispatchVideoOutput(crossinline action: (OnVideoOutputListener) -> Unit) {
        if (released) return
        val listener = videoOutputListener ?: return
        main.post {
            if (!released) action(listener)
        }
    }

    protected fun notifyFileOpened() {
        dispatchVideoOutput { it.onFileOpened(this) }
    }

    internal open fun notifyVideoTrackPresence(hasVideo: Boolean) {
        dispatchVideoOutput { it.onVideoTrackPresence(this, hasVideo) }
    }

    protected fun notifyFirstFrameRendered(surface: Surface?, elapsedMs: Long) {
        dispatchVideoOutput { it.onFirstFrameRendered(this, surface, elapsedMs) }
    }

    protected fun notifyVideoOutputUnconfirmed(reason: String) {
        dispatchVideoOutput { it.onVideoOutputUnconfirmed(this, reason) }
    }

    protected fun notifyVideoOutputConfigured(surface: Surface?, configured: Boolean) {
        dispatchVideoOutput { it.onVideoOutputConfigured(this, surface, configured) }
    }

    open fun isLastErrorTls(): Boolean = lastTlsError

    open fun hasConfirmedVideoTrack(): Boolean? = hasVideoTrack

    open fun hasRenderedFirstFrameOnCurrentSurface(): Boolean = firstFrameRenderedOnCurrentSurface

    open fun videoOutputStateName(): String {
        if (java.lang.Boolean.FALSE == hasVideoTrack) return "AUDIO_ONLY"
        if (firstFrameRenderedOnCurrentSurface) return "FIRST_FRAME_RENDERED"
        if (readySent) return "DECODER_PREPARED"
        return "NONE"
    }

    open fun setOnBufferingListener(listener: OnBufferingListener?) {
        bufferingListener = listener
    }

    protected fun markBaseReleased() {
        released = true
    }

    protected open fun notifyBufferingChanged(buffering: Boolean, percent: Int) {
        KinoMovieBufferingAndDecoderMonitor.notifyBufferingChanged(this, buffering, percent)
    }

    open fun networkSpeedBytesPerSec(): Long =
        KinoMovieBufferingAndDecoderMonitor.networkSpeedBytesPerSec(this)

    open fun configureDefaultAudio() {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        )
    }

    internal open fun bindSubtitles(view: SubtitleOverlayView?, textCallback: SubtitleListener?) {
        setCuesListener { group ->
            view?.setCues(group.cues)
            if (textCallback != null) {
                val sb = StringBuilder()
                for (cue in group.cues) {
                    val cueText = cue?.text
                    if (!cueText.isNullOrEmpty()) {
                        if (sb.isNotEmpty()) sb.append('\n')
                        sb.append(cueText)
                    }
                }
                textCallback.text(sb.toString())
            }
        }
    }

    open fun setAudioAttributes(attributes: AudioAttributes?) {
        if (attributes == null) return
        onMain(
            Callable<Unit?> {
                check()
                exo?.setAudioAttributes(
                    androidx.media3.common.AudioAttributes.Builder()
                        .setUsage(attributes.usage)
                        .setContentType(attributes.contentType)
                        .build(),
                    true
                )
                null
            }
        )
    }

    open fun setDataSource(unused: Context?, uri: Uri?, headers: Map<String, String>?) {
        onMain(
            Callable<Unit?> {
                check()
                stopAheadPrefetcher()
                val uriStr = uri?.toString()
                activeKcacheUrl = if (uriStr != null && uriStr.contains("/kcache/")) uriStr else null
                activeRustStreamUrl =
                    if (KinoRustStreamEngine.isRustStreamUrl(uriStr)) uriStr else null
                try {
                    KinoIsoEngine.setPlanCacheDir(File(this.context.filesDir, "iso-plans"))
                } catch (_: Throwable) {
                }
                this.uri = uri
                this.headers =
                    if (headers == null) {
                        Collections.emptyMap()
                    } else {
                        Collections.unmodifiableMap(LinkedHashMap(headers))
                    }
                null
            }
        )
    }

    fun resolveOutputSurface(displaySurface: Surface?): Surface? {
        if (displaySurface == null || !displaySurface.isValid) {
            releaseDvToneMapSurface()
            return displaySurface
        }
        if (activeRenderers?.dvProfile5GlFallbackActive == true) {
            val existing = dvToneMapSurface?.getInputSurface()
            if (existing != null && existing.isValid) return existing
            if (dvToneMapSurface == null && dvToneMapPendingSurface !== displaySurface) {
                dvToneMapPendingSurface = displaySurface
                DvProfile5GlToneMapSurface.createAsync(displaySurface) { pipe ->
                    main.post {
                        if (dvToneMapPendingSurface === displaySurface) {
                            dvToneMapPendingSurface = null
                        }
                        val input = pipe?.getInputSurface()
                        if (!released &&
                            currentSurface === displaySurface &&
                            activeRenderers?.dvProfile5GlFallbackActive == true &&
                            dvToneMapSurface == null &&
                            input != null &&
                            input.isValid
                        ) {
                            dvToneMapSurface = pipe
                            exo?.setVideoSurface(input)
                        } else {
                            pipe?.release()
                        }
                    }
                }
            }
        }
        return displaySurface
    }

    fun releaseDvToneMapSurface() {
        dvToneMapPendingSurface = null
        val pipe = dvToneMapSurface
        dvToneMapSurface = null
        pipe?.release()
    }

    open fun setSurface(surface: Surface?) {
        onMain(
            Callable<Unit?> {
                if (released || exo == null) {
                    if (surface == null) {
                        currentSurface = null
                        firstFrameRenderedOnCurrentSurface = false
                        return@Callable null
                    }
                    check()
                }
                if (surface !== currentSurface) {
                    releaseDvToneMapSurface()
                    currentSurface = surface
                    firstFrameRenderedOnCurrentSurface = false
                }
                exo?.setVideoSurface(resolveOutputSurface(surface))
                null
            }
        )
    }

    open fun setSurfaceSize(width: Int, height: Int) {}

    open fun setOnPreparedListener(listener: OnPreparedListener?) {
        onMain(
            Callable<Unit?> {
                preparedListener = listener
                null
            }
        )
    }

    open fun setOnCompletionListener(listener: OnCompletionListener?) {
        onMain(
            Callable<Unit?> {
                completionListener = listener
                null
            }
        )
    }

    open fun setOnVideoSizeChangedListener(listener: OnVideoSizeChangedListener?) {
        onMain(
            Callable<Unit?> {
                sizeListener = listener
                null
            }
        )
    }

    open fun setOnErrorListener(listener: OnErrorListener?) {
        onMain(
            Callable<Unit?> {
                errorListener = listener
                null
            }
        )
    }

    open fun setOnHdrChangedListener(listener: OnHdrChangedListener?) {
        if (exo == null) return
        onMain(
            Callable<Unit?> {
                hdrChangedListener = listener
                if (listener != null && hdrVideo) {
                    listener.onHdrChanged(true)
                }
                null
            }
        )
    }

    /** Only an already selected, clear SDR video track may supply a watched-episode tile. */
    fun canRememberVisibleFrame(): Boolean {
        if (exo == null) return false
        return onMain(
            Callable {
                val player = exo
                if (released || player == null || player.isCurrentMediaItemLive || hdrVideo) {
                    return@Callable false
                }
                val f = player.videoFormat
                val current = player.currentMediaItem
                val localConfig = current?.localConfiguration
                localConfig != null &&
                    localConfig.drmConfiguration == null &&
                    f != null &&
                    f.width > 0 &&
                    f.height > 0 &&
                    f.drmInitData == null &&
                    f.cryptoType == C.CRYPTO_TYPE_NONE &&
                    !ColorInfo.isTransferHdr(f.colorInfo) &&
                    MimeTypes.VIDEO_DOLBY_VISION != f.sampleMimeType
            }
        )
    }

    open fun recoverAudioPassthroughAfterDisplaySwitch() {
        val player = exo ?: return
        if (released || !readySent) return
        try {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().build()
            AppLog.i("Afr", "Re-applied track parameters to verify audio passthrough after display switch")
        } catch (_: Throwable) {
        }
    }

    open fun getVideoFrameRate(): Float {
        val player = exo ?: return 0f
        return try {
            val vf = player.videoFormat
            if (vf != null && vf.frameRate > 0f) vf.frameRate else 0f
        } catch (_: Throwable) {
            0f
        }
    }

    open fun isHdrVideo(): Boolean {
        if (exo == null) return false
        return onMain(
            Callable {
                if (released) return@Callable false
                if (hdrVideo) return@Callable true
                val vf = exo?.videoFormat
                vf != null &&
                    (ColorInfo.isTransferHdr(vf.colorInfo) ||
                        MimeTypes.VIDEO_DOLBY_VISION == vf.sampleMimeType)
            }
        )
    }

    open fun isUnsupportedDolbyVisionProfile5(): Boolean {
        if (exo == null) return false
        return onMain(Callable { unsupportedDvProfile5 })
    }

    open fun activeVideoMimeType(): String {
        if (exo == null) return ""
        return onMain(
            Callable {
                if (released) return@Callable ""
                exo?.videoFormat?.sampleMimeType ?: ""
            }
        )
    }

    open fun setOptions(metadata: JSONObject?) {
        onMain(
            Callable<Unit?> {
                options = if (metadata == null) JSONObject() else JSONObject(metadata.toString())
                null
            }
        )
    }

    /** Arm Media3 before buffering so audio focus and the playback clock are ready at STATE_READY. */
    fun prepareForForegroundVod(startWhenReady: Boolean) {
        if (startWhenReady) {
            exo?.playWhenReady = true
        }
        prepareAsync()
    }

    open fun prepareAsync() {
        onMain(
            Callable<Unit?> {
                check()
                val address = uri ?: throw IllegalStateException("No media item")
                val ticket = ++preparation
                probeScope?.cancel()
                val scope = RequestScope()
                probeScope = scope
                val requestHeaders = sanitizeHeadersForAddress(address, headers)
                val epName = options.optString("_episodeName", "").lowercase(Locale.ROOT)
                val isLive = options.optBoolean("live", false)
                readySent = false
                videoDecoder = ""
                videoInitFailure.clear()
                hardwareInitFailed = false
                decoderStartupStall.reset()
                main.removeCallbacks(checkDecoderStartup)
                resetSeekClockState()
                exoPendingSeekGen = 0L
                exoSeekDiscontinuitySeen = false
                lastUserSeekMs = 0L
                rebufferCount = 0
                lastRebufferStartMs = 0L
                rapidShortStallCount = 0
                livelockNudgeCount = 0
                loadControl?.adaptiveRebufferMs = 0
                hlsFallbackAttempted = false
                isoFallbackAttempted = false
                isoSafeTsFallbackAttempted = false
                isoStuckRecoveryCount = 0
                KinoPlaybackStageTracker.reset()
                netdiskStuckFallbackAttempted = false
                disableChunkReadAhead = false
                lastSeekElapsedMs = 0L
                seekErrorRecoveryCount = 0
                maxKnownDurationMs = 0
                prepareStarted = SystemClock.elapsedRealtime()
                firstFrameMs = -1L
                firstByteMs = -1L
                tracksReadyMs = -1L
                firstFrameRenderedOnCurrentSurface = false
                KinoNetdiag.resetSession()
                autoSwitched32BitAudio = false
                isoUnderSpeedTicks = 0
                isoUnderSpeedWarned = false
                lastAudioTrackSwitchMs = 0L
                hasVideoTrack = null
                lastTlsError = false

                val declared = MediaOptions.mime(options)
                val fullLower = address.toString().lowercase(Locale.ROOT)
                val uriType = Util.inferContentType(address)
                val explicitHls = uriType == C.CONTENT_TYPE_HLS
                val explicitDash = uriType == C.CONTENT_TYPE_DASH
                val fileName = options.optString("fileName", "")
                var disguised =
                    MediaContentProbe.needsSignature(address.path, epName, fileName, declared)
                if (!disguised && address.isHierarchical && address.encodedQuery != null) {
                    disguised =
                        MediaContentProbe.disguisedPath(address.getQueryParameter("filename")) ||
                            MediaContentProbe.disguisedPath(address.getQueryParameter("fileName")) ||
                            MediaContentProbe.disguisedPath(address.getQueryParameter("name"))
                }
                ambiguousMediaName = disguised
                val hintedHls =
                    !disguised &&
                        (explicitHls ||
                            fullLower.contains(".m3u8") ||
                            fullLower.contains("type=m3u8") ||
                            fullLower.contains("format=m3u8") ||
                            fullLower.contains("/hls/"))
                val knownContainer =
                    !hintedHls && !explicitDash && detectKnownContainer(epName, address).isNotEmpty()
                val cloudOrLocalProxy =
                    !isLive &&
                        !hintedHls &&
                        !explicitDash &&
                        isCloudDriveOrLocalProxyContainer(address, fullLower)
                val isLocalScheme =
                    "file".equals(address.scheme, ignoreCase = true) ||
                        "content".equals(address.scheme, ignoreCase = true)
                val opaqueDocument =
                    "content".equals(address.scheme, ignoreCase = true) &&
                        !knownContainer &&
                        !explicitHls &&
                        !explicitDash &&
                        declared == null
                if (!isLive &&
                    (options.optBoolean("_detectedIso", false) ||
                        BlurayIsoProxy.isIsoSource(address, epName, fileName, declared))
                ) {
                    KinoExecutors.executeIo {
                        try {
                            KinoPlaybackStageTracker.setStage("正在解析蓝光原盘目录…")
                            val requestedPlaylistId = options.optString("_isoPlaylistId", "")
                            val mountedUrl =
                                BlurayIsoProxy.mount(address, requestHeaders, requestedPlaylistId)
                            if (released || scope.cancelled || ticket != preparation) {
                                BlurayIsoProxy.abort(mountedUrl)
                                return@executeIo
                            }
                            if (!options.optBoolean("_mpvFallback", false) &&
                                KinoPrepareWatchdog.maybeFastFailIncompatibleIso(
                                    mountedUrl,
                                    MpvPlayer.isAvailable()
                                ) { _, errCode ->
                                    main.post {
                                        if (released || ticket != preparation) return@post
                                        errorListener?.onError(this@MoviePlayer, errCode, 0)
                                    }
                                }
                            ) {
                                return@executeIo
                            }
                            activeIsoMountedUrl = mountedUrl
                            val mountedUri = Uri.parse(mountedUrl)
                            val isoMime =
                                if (mountedUrl.contains(".vob")) MimeTypes.VIDEO_MPEG else MimeTypes.VIDEO_MP2T
                            onMain(
                                Callable<Unit?> {
                                    if (released || scope.cancelled || ticket != preparation) {
                                        BlurayIsoProxy.abort(mountedUrl)
                                        return@Callable null
                                    }
                                    startExoPrepare(
                                        mountedUri,
                                        Collections.emptyMap(),
                                        scope,
                                        isoMime,
                                        false,
                                        ticket
                                    )
                                    null
                                }
                            )
                        } catch (err: Throwable) {
                            if (released || scope.cancelled || ticket != preparation) return@executeIo
                            val errMsg = err.message ?: ""
                            AppLog.w("MoviePlayer", "ISO mount failed: $errMsg", null)
                            onMain(
                                Callable<Unit?> {
                                    if (released || scope.cancelled || ticket != preparation) {
                                        return@Callable null
                                    }
                                    lastError =
                                        if (errMsg.isEmpty()) {
                                            "蓝光 ISO 原盘挂载失败，请确认网盘直链支持 Range 分段读取"
                                        } else {
                                            "ISO 原盘挂载失败: $errMsg"
                                        }
                                    errorListener?.onError(
                                        this@MoviePlayer,
                                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                                        0
                                    )
                                    null
                                }
                            )
                        }
                    }
                    return@Callable null
                }
                if (!disguised &&
                    !opaqueDocument &&
                    (isLocalScheme ||
                        isLive ||
                        declared != null ||
                        hintedHls ||
                        explicitDash ||
                        knownContainer ||
                        cloudOrLocalProxy)
                ) {
                    val fastMime =
                        declared
                            ?: if (hintedHls) {
                                MimeTypes.APPLICATION_M3U8
                            } else if (explicitDash) {
                                MimeTypes.APPLICATION_MPD
                            } else {
                                null
                            }
                    if (!isLive && NetdiskRangeReadAhead.isLocalThreadProxyUrl(address.toString())) {
                        KinoExecutors.executeIo {
                            val tuned =
                                NetdiskRangeReadAhead.resolveAdaptiveProxyUrl(
                                    address.toString(),
                                    requestHeaders
                                )
                            if (scope.cancelled) return@executeIo
                            val tunedUri = Uri.parse(tuned)
                            main.post {
                                startExoPrepare(tunedUri, requestHeaders, scope, fastMime, false, ticket)
                            }
                        }
                        return@Callable null
                    }
                    startExoPrepare(address, requestHeaders, scope, fastMime, false, ticket)
                    return@Callable null
                }

                // Signed URLs, aliases and opaque SAF IDs can hide the actual container.
                // Read a bounded prefix off the UI thread before selecting a media source.
                KinoExecutors.executeIo {
                    var effectiveAddress = address
                    if (!isLive && NetdiskRangeReadAhead.isLocalThreadProxyUrl(address.toString())) {
                        val tuned =
                            NetdiskRangeReadAhead.resolveAdaptiveProxyUrl(
                                address.toString(),
                                requestHeaders
                            )
                        effectiveAddress = Uri.parse(tuned)
                    }
                    val finalAddress = effectiveAddress
                    var mime: String? = null
                    try {
                        mime =
                            scope.call {
                                sniffMime(context, finalAddress, requestHeaders, scope)
                            }
                    } catch (_: Exception) {
                    }
                    if (scope.cancelled) return@executeIo
                    val probed = mime != null
                    val resolvedMime = if (probed) mime else declared
                    main.post {
                        startExoPrepare(
                            finalAddress,
                            requestHeaders,
                            scope,
                            resolvedMime,
                            probed,
                            ticket
                        )
                    }
                }
                null
            }
        )
    }

    fun startExoPrepare(
        address: Uri,
        requestHeaders: Map<String, String>,
        scope: RequestScope?,
        resolvedMime: String?,
        probed: Boolean,
        ticket: Int
    ) {
        if (released || (scope != null && scope.cancelled) || ticket != preparation) return
        try {
            var userAgent =
                if (options.optBoolean("live", false)) Cms.USER_AGENT else defaultUserAgent(context)
            for ((k, v) in requestHeaders) {
                if (k.equals("User-Agent", ignoreCase = true)) userAgent = v
            }
            val addrHost = address.host
            val isLoopbackAddr = "127.0.0.1" == addrHost || "localhost".equals(addrHost, ignoreCase = true)
            if (!readySent) {
                loadControl?.adaptiveRebufferMs = 0
            }
            var client =
                if (ijkMode) {
                    MoviePlayerSupport.ijkMediaHttpClient()
                } else if (isLoopbackAddr) {
                    loopbackMediaHttpClient()
                } else {
                    mediaHttpClient()
                }
            if (options.has("embySession") && requestHeaders.containsKey("X-Emby-Token")) {
                val server = address.toString().toHttpUrl()
                client =
                    client
                        .newBuilder()
                        .addNetworkInterceptor { chain ->
                            var req = chain.request()
                            val dest = req.url
                            if (server.scheme != dest.scheme ||
                                server.host != dest.host ||
                                server.port != dest.port
                            ) {
                                req = req.newBuilder().removeHeader("X-Emby-Token").build()
                            }
                            chain.proceed(req)
                        }
                        .build()
            }
            // An in-process proxy can read a cached prefix at memory speed, hiding its uplink.
            val startupRate =
                if (!ijkMode &&
                    !options.optBoolean("live", false) &&
                    ("http".equals(address.scheme, ignoreCase = true) ||
                        "https".equals(address.scheme, ignoreCase = true)) &&
                    Util.inferContentTypeForUriAndMimeType(address, resolvedMime) == C.CONTENT_TYPE_OTHER &&
                    !ProxyAddress.isInProcessMediaProxy(address.toString()) &&
                    !ProxyAddress.isSourceProxy(address.toString())
                ) {
                    StartupTransferRate()
                } else {
                    null
                }
            loadControl?.startupRate = startupRate
            val speedTransferListener =
                object : TransferListener {
                    override fun onTransferInitializing(
                        source: DataSource,
                        dataSpec: DataSpec,
                        isNetwork: Boolean
                    ) {}

                    override fun onTransferStart(
                        source: DataSource,
                        dataSpec: DataSpec,
                        isNetwork: Boolean
                    ) {
                        if (startupRate != null && isNetwork && address == dataSpec.uri) {
                            startupRate.open(
                                source,
                                dataSpec.position == 0L &&
                                    dataSpec.length == C.LENGTH_UNSET.toLong() &&
                                    dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET,
                                StartupTransferRate.fullLength(source.responseHeaders)
                            )
                        }
                    }

                    override fun onBytesTransferred(
                        source: DataSource,
                        dataSpec: DataSpec,
                        isNetwork: Boolean,
                        bytesTransferred: Int
                    ) {
                        if (bytesTransferred > 0) {
                            transferredBytesTotal.addAndGet(bytesTransferred.toLong())
                            if (startupRate != null && startupRate.observing(source)) {
                                startupRate.bytes(
                                    source,
                                    SystemClock.elapsedRealtime(),
                                    bytesTransferred
                                )
                            }
                        }
                    }

                    override fun onTransferEnd(
                        source: DataSource,
                        dataSpec: DataSpec,
                        isNetwork: Boolean
                    ) {
                        startupRate?.end(source)
                    }
                }
            transferredBytesTotal.set(0L)
            lastRateBytesSample = 0L
            lastRateTimeMs = 0L
            lastMeasuredBytesPerSec = -1L
            val addrStr = address.toString()
            var inProcessProxy = false
            var isoUpstreamProxy = false
            try {
                val parsedAddr = URI(addrStr.trim())
                val scheme = parsedAddr.scheme
                val host = parsedAddr.host
                val uriPort = parsedAddr.port
                val activeProxyPort = ProxyAddress.port
                val loopbackHost =
                    "127.0.0.1" == host ||
                        "localhost".equals(host, ignoreCase = true) ||
                        "::1" == host ||
                        "[::1]" == host
                if ("http".equals(scheme, ignoreCase = true) &&
                    loopbackHost &&
                    activeProxyPort > 0 &&
                    uriPort == activeProxyPort
                ) {
                    val parsedPath = parsedAddr.path
                    if (parsedPath != null && parsedPath.startsWith("/iso/") && parsedPath.length > "/iso/".length) {
                        isoUpstreamProxy = true
                    } else if (parsedPath != null &&
                        parsedPath.startsWith("/kcache/") &&
                        parsedPath.length > "/kcache/".length
                    ) {
                        inProcessProxy = true
                    } else if ("/hls" == parsedPath) {
                        val rawQuery = parsedAddr.rawQuery
                        if (!rawQuery.isNullOrEmpty()) {
                            for (pair in rawQuery.split('&')) {
                                val eq = pair.indexOf('=')
                                if (eq > 0 && "sid" == pair.substring(0, eq) && eq + 1 < pair.length) {
                                    inProcessProxy = true
                                    break
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            val rustUpstreamProxy = KinoRustStreamEngine.isRustStreamUrl(addrStr)
            inProcessProxySpeed = inProcessProxy
            isoUpstreamProxySpeed = isoUpstreamProxy
            rustUpstreamProxySpeed = rustUpstreamProxy
            transferCounterInstalled =
                !inProcessProxy &&
                    !isoUpstreamProxy &&
                    !rustUpstreamProxy &&
                    !NetworkSpeedMonitor.isLocalMediaUrl(addrStr)
            if (isoUpstreamProxy) {
                lastRateBytesSample = KinoIsoEngine.totalUpstreamBytes()
                lastRateTimeMs = SystemClock.elapsedRealtime()
            } else if (rustUpstreamProxy) {
                lastRateBytesSample = KinoRustStreamEngine.totalUpstreamBytes()
                lastRateTimeMs = SystemClock.elapsedRealtime()
            } else if (inProcessProxy) {
                lastRateBytesSample = MediaDiskCache.totalUpstreamBytes()
                lastRateTimeMs = SystemClock.elapsedRealtime()
            }
            val routeKind =
                when {
                    addrStr.contains("/iso/") -> "iso"
                    addrStr.contains("/hls") -> "hls"
                    rustUpstreamProxy -> "rstream"
                    addrStr.contains("/kcache/") -> "kcache"
                    addrStr.contains("/proxy") -> "proxy"
                    else -> "direct"
                }
            val routeHost =
                try {
                    address.host ?: ""
                } catch (_: Throwable) {
                    ""
                }
            rapidShortStallCount = 0
            livelockNudgeCount = 0
            totalDroppedVideoFrames = 0L
            httpExpiryRetryAttempted = false
            loggedMediaTracks = false
            BluRayTsPayloadReaderFactory.clearLastPmtSummary()
            if (!readySent) {
                forceHevcFallbackForDv = false
                dvProfile8CompatRetryDone = false
                activeRenderers?.forceHevcFallbackForDv = false
                activeRenderers?.dvProfile8RelaxedMode = false
                loadControl?.trimAllocator()
            }
            main.removeCallbacks(checkDvBlackScreen)
            main.postDelayed(checkDvBlackScreen, 5500L)
            val expectedPrep = ticket
            val diagTicket = ++prepareDiagSeq
            KinoPrepareWatchdog.schedulePrepareDiagnostics(
                main,
                diagTicket,
                activeIsoMountedUrl,
                object : KinoPrepareWatchdog.Host {
                    override fun isStillPreparing(t: Int): Boolean =
                        !released && preparation == expectedPrep && prepareDiagSeq == t && !readySent && lastError.isEmpty()

                    override fun isActiveIsoUrl(isoUrl: String): Boolean = isoUrl == activeIsoMountedUrl

                    override fun allocatedMiB(): Int =
                        loadControl?.let { it.allocatedBytes() / (1024 * 1024) } ?: -1

                    override fun targetMiB(): Int =
                        loadControl?.let { it.targetBufferBytes() / (1024 * 1024) } ?: -1

                    override fun networkSpeedKBps(): Long = max(0L, networkSpeedBytesPerSec()) / 1024L

                    override fun videoDecoderName(): String = videoDecoder

                    override fun audioDecoderName(): String = audioDecoder

                    override fun activeIsoUrl(): String? = activeIsoMountedUrl

                    override fun abortIsoExoAndFail(isoUrl: String, reasonLog: String, errorCode: Int) {
                        isoStuckRecoveryCount = 3
                        KinoIsoEngine.abortSession(isoUrl)
                        exo?.let { player ->
                            try {
                                player.stop()
                                player.clearMediaItems()
                            } catch (_: Throwable) {
                            }
                        }
                        errorListener?.onError(this@MoviePlayer, errorCode, 0)
                    }
                }
            )
            AppLog.i(
                "PlaybackRoute",
                "route=$routeKind host=$routeHost mime=${resolvedMime ?: "auto"} live=${options.optBoolean("live", false)}"
            )
            AppLog.i("MediaInfo", "source url=$addrStr mime=${resolvedMime ?: "auto"}")
            val http =
                OkHttpDataSource.Factory(client)
                    .setUserAgent(userAgent)
                    .setDefaultRequestProperties(requestHeaders)
                    .setTransferListener(speedTransferListener)
            val startupState = StartupState { readySent }
            val data =
                DefaultDataSource.Factory(
                    context,
                    ChunkedProxyDataSource.Factory(http, startupState) { disableChunkReadAhead }
                )
            mediaMime = resolvedMime
            explicitMediaMime = probed
            val isIsoMounted = addrStr.contains("/iso/")
            val extractors =
                DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(true)
                    .setTsExtractorTimestampSearchBytes(1024 * 1024)
            val tsFlags = KinoExoBufferFactory.buildTsExtractorFlags(ijkMode, isIsoMounted)
            extractors.setTsExtractorFlags(tsFlags)
            loadControl?.isoSource = isIsoMounted
            val preferBluRayTs = isIsoMounted && !addrStr.contains(".vob")
            var bluRayAudioFallbackLevel = 0
            if (isIsoMounted) {
                val cachedLvl = lookupIsoFallbackLevel(activeIsoMountedUrl, uri)
                if (isoSafeTsFallbackAttempted) {
                    bluRayAudioFallbackLevel =
                        if (isoStuckRecoveryCount >= 2) 3 else if (isoStuckRecoveryCount >= 1) 2 else 1
                }
                if (cachedLvl > bluRayAudioFallbackLevel) {
                    bluRayAudioFallbackLevel = cachedLvl
                }
                val watchdogTicket = ticket
                val watchdogMountedUrl = activeIsoMountedUrl
                val watchdogSourceUri = uri
                val watchdogScope = scope
                KinoIsoEngine.setStartupTimeoutListener {
                    main.post {
                        if (released ||
                            preparation != watchdogTicket ||
                            readySent ||
                            watchdogMountedUrl == null ||
                            watchdogMountedUrl != activeIsoMountedUrl ||
                            isoStuckRecoveryCount >= 3
                        ) {
                            return@post
                        }
                        isoStuckRecoveryCount++
                        isoSafeTsFallbackAttempted = true
                        val curLvl = lookupIsoFallbackLevel(watchdogMountedUrl, watchdogSourceUri)
                        val nextLvl =
                            min(3, max(curLvl + 1, if (isoStuckRecoveryCount >= 2) 3 else 2))
                        rememberIsoFallbackLevelAll(watchdogMountedUrl, watchdogSourceUri, nextLvl)
                        AppLog.w(
                            "MoviePlayer",
                            "ISO 8s startup watchdog escalating Blu-ray TS extractor to lvl=$nextLvl (#$isoStuckRecoveryCount)",
                            null
                        )
                        exo?.let { player ->
                            try {
                                player.stop()
                                player.clearMediaItems()
                            } catch (_: Throwable) {
                            }
                        }
                        loadControl?.trimAllocator()
                        val retryMime =
                            if (watchdogMountedUrl.contains(".vob")) {
                                MimeTypes.VIDEO_MPEG
                            } else {
                                MimeTypes.VIDEO_MP2T
                            }
                        startExoPrepare(
                            Uri.parse(watchdogMountedUrl),
                            Collections.emptyMap(),
                            watchdogScope ?: RequestScope(),
                            retryMime,
                            false,
                            watchdogTicket
                        )
                    }
                }
            }
            val multiPmtBluRay =
                isIsoMounted &&
                    (bluRayAudioFallbackLevel >= 2 || (isoSafeTsFallbackAttempted && isoStuckRecoveryCount > 0))
            if (isIsoMounted) {
                BluRayTsPayloadReaderFactory.clearPgsFeatureHints()
            }
            val isoSeekIndex =
                if (preferBluRayTs) KinoIsoEngine.getSeekIndex(activeIsoMountedUrl) else null
            val containers =
                wrapDisguisedMp3Extractors(
                    extractors,
                    tsFlags,
                    preferBluRayTs,
                    bluRayAudioFallbackLevel,
                    multiPmtBluRay,
                    isoSeekIndex
                )
            if (isIsoMounted) {
                // androidx/media#2667: avoid decoding all 8-21 unselected PGS tracks into 1080p Bitmaps
                // during extraction on 32-bit armeabi-v7a TVs; decode only the selected track in TextRenderer.
                containers.experimentalSetTextTrackTranscodingEnabled(false)
            }
            val loadErrors = ResilientLoadErrorPolicy(options.optBoolean("live", false), startupState)
            val dmsf =
                DefaultMediaSourceFactory(data, containers).setLoadErrorHandlingPolicy(loadErrors)
            if (isIsoMounted) {
                dmsf.experimentalParseSubtitlesDuringExtraction(false)
            }
            mediaSourceFactory = dmsf
            directMovieFactory =
                if (startupRate != null && loadControl?.canReadLargeChunks() == true) {
                    ProgressiveMediaSource.Factory(data, containers)
                        .setLoadErrorHandlingPolicy(loadErrors)
                        .setContinueLoadingCheckIntervalBytes(
                            if (isIsoMounted) 2 * 1024 * 1024 else 4 * 1024 * 1024
                        )
                } else {
                    null
                }
            subtitleDataSourceFactory = data
            val forceHighest =
                options.optBoolean("live", false) && options.optBoolean("livePreferHighQuality", true)
            val player = exo ?: return
            player.trackSelectionParameters =
                player.trackSelectionParameters
                    .buildUpon()
                    .setForceHighestSupportedBitrate(forceHighest)
                    .build()
            player.setMediaSource(playbackSource(address))
            player.prepare()
        } catch (error: Exception) {
            lastError = error.javaClass.simpleName
            errorListener?.onError(this, PlaybackException.ERROR_CODE_UNSPECIFIED, 0)
        }
    }

    open fun start() {
        onMain(
            Callable<Unit?> {
                check()
                exo?.play()
                // Replaying from EOF can retain playWhenReady and emit no change callback.
                notifyPlayIntent(true)
                null
            }
        )
    }

    open fun pause() {
        onMain(
            Callable<Unit?> {
                val player = if (released) null else exo
                if (player != null) {
                    stopAheadPrefetcher()
                    player.pause()
                    notifyPlayIntent(false)
                }
                null
            }
        )
    }

    open fun seekTo(ms: Int) {
        onMain(
            Callable<Unit?> {
                check()
                val player = exo ?: return@Callable null
                val clamped = max(0, ms)
                val prePos = milliseconds(player.currentPosition)
                loadControl?.finishInitialTransfer()
                lastSeekElapsedMs = SystemClock.elapsedRealtime()
                seekErrorRecoveryCount = 0
                exoPendingSeekGen = beginSeek(clamped, prePos)
                exoSeekDiscontinuitySeen = false
                aheadPrefetcher?.onPlayhead(clamped.toLong())
                player.seekTo(clamped.toLong())
                null
            }
        )
    }

    open fun isPlaying(): Boolean = onMain(Callable { !released && exo?.isPlaying == true })

    open fun getCurrentPosition(): Int =
        onMain(
            Callable {
                val player = if (released) null else exo
                val pos = if (player == null) 0 else milliseconds(player.currentPosition)
                if (pos > 0) aheadPrefetcher?.onPlayhead(pos.toLong())
                pos
            }
        )

    fun didAutoSwitch32BitAudio(): Boolean = autoSwitched32BitAudio

    fun maybePreferCompatible32BitAudio(tracks: Tracks) {
        val player = if (released) null else exo
        if (autoSwitched32BitAudio || player == null) return
        if (KinoExoBufferFactory.tryAutoSwitch32BitCompatibleAudio(
                player,
                tracks,
                com.poixtig.kino.core.KinoSettingsRepository.current(context).preferAac,
                Process.is64Bit()
            )
        ) {
            autoSwitched32BitAudio = true
        }
    }

    private fun startNetdiagTicker() {
        if (released || netdiagTickerRunning) return
        netdiagTickerRunning = true
        KinoNetworkDns.setPlaybackActive(true)
        main.removeCallbacks(netdiagTicker)
        main.postDelayed(netdiagTicker, 5_000L)
    }

    fun stopAheadPrefetcher() {
        netdiagTickerRunning = false
        main.removeCallbacks(netdiagTicker)
        KinoNetworkDns.setPlaybackActive(false)
        val pf = aheadPrefetcher
        aheadPrefetcher = null
        pf?.close()
    }

    private fun maybeStartAheadPrefetcher() {
        KinoMovieTracksAndPrefetchHelper.maybeStartAheadPrefetcher(this)
    }

    open fun getChapters(): List<ChapterMark> = Collections.emptyList()

    open fun getDuration(): Int =
        onMain(
            Callable {
                val player = exo
                if (released || player == null) return@Callable 0
                var raw = player.duration
                if (raw == C.TIME_UNSET || raw <= 0L) {
                    raw = player.contentDuration
                }
                val ms = milliseconds(raw)
                if (ms > maxKnownDurationMs) {
                    maxKnownDurationMs = ms
                }
                if (ms > 0) ms else maxKnownDurationMs
            }
        )

    open fun getVideoWidth(): Int =
        onMain(
            Callable {
                val player = exo
                if (released || player == null) {
                    0
                } else {
                    (player.videoSize.width * player.videoSize.pixelWidthHeightRatio).roundToInt()
                }
            }
        )

    open fun videoResolution(): String =
        onMain(
            Callable {
                KinoMoviePlayerDiagnostics.videoResolution(exo, released, options, uri, mediaMime)
            }
        )

    open fun mediaBadges(): List<String> =
        onMain(
            Callable {
                if (released || exo == null) {
                    ArrayList(4)
                } else {
                    KinoMoviePlayerDiagnostics.mediaBadges(exo, released, videoDecoder, ijkMode)
                }
            }
        )

    open fun getVideoHeight(): Int =
        onMain(Callable { if (released) 0 else exo?.videoSize?.height ?: 0 })

    open fun getLastError(): String = onMain(Callable { lastError })

    open fun softFallbackMode(): Int =
        onMain(Callable { if (lastErrorTrack == C.TRACK_TYPE_AUDIO) 3 else 2 })

    open fun getFailureMessage(code: Int): String =
        onMain(Callable { PlaybackFailure.message(code, lastHttpStatus, lastTlsError) })

    open fun decoderDiagnostics(): JSONObject =
        onMain(
            Callable {
                KinoMoviePlayerDiagnostics.decoderDiagnostics(
                    exo,
                    released,
                    videoDecoder,
                    audioDecoder,
                    videoOutputStateName(),
                    lastTlsError,
                    videoInitFailure.name,
                    videoInitFailure.code,
                    hasVideoTrack,
                    firstFrameMs
                )
            }
        )

    open fun playbackInfo(): String =
        KinoMoviePlayerDiagnostics.playbackInfo(decoderDiagnostics(), ijkMode, getLastError())

    open fun getAudioSessionId(): Int =
        onMain(Callable { if (released) 0 else exo?.audioSessionId ?: 0 })

    open fun supportsInAppAudioEffects(): Boolean = exo != null && audioEffects != null && !released

    open fun applyInAppAudioEffect(preset: Int) {
        audioEffects?.setAudioEffect(preset)
    }

    open fun applyInAppLoudnessBoost(boostDb: Int) {
        audioEffects?.setLoudnessBoostDb(boostDb)
    }

    open fun getFirstFrameMs(): Long = firstFrameMs

    open fun setCuesListener(listener: CueListener?) {
        onMain(
            Callable<Unit?> {
                cueListener = listener
                null
            }
        )
    }

    @Throws(Exception::class)
    fun playbackSource(address: Uri): MediaSource =
        KinoMovieMediaSourceBuilder.playbackSource(this, address)

    open fun addExternalSubtitle(subtitle: Uri?, name: String?, mime: String?) {
        if (subtitle == null) return
        onMain(
            Callable<Unit?> {
                check()
                if (mediaSourceFactory == null) throw IllegalStateException("请等待视频开始播放")
                var tracks = options.optJSONArray("subtitles")
                if (tracks == null) {
                    tracks = JSONArray()
                    options.put("subtitles", tracks)
                }
                val dedup = JSONArray()
                for (k in 0 until tracks.length()) {
                    val existing = tracks.optJSONObject(k) ?: continue
                    if (name != null && name == existing.optString("name", "")) continue
                    dedup.put(existing)
                }
                dedup.put(
                    JSONObject()
                        .put("url", subtitle.toString())
                        .put("name", name)
                        .put("mimeType", mime)
                )
                options.put("subtitles", dedup)
                val player = exo ?: return@Callable null
                val position = player.currentPosition
                val play = player.playWhenReady
                val activeSourceUri =
                    activeIsoMountedUrl?.let { Uri.parse(it) } ?: uri ?: return@Callable null
                val nextParams: TrackSelectionParameters =
                    player.trackSelectionParameters
                        .buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .build()
                player.trackSelectionParameters = nextParams
                player.setMediaSource(playbackSource(activeSourceUri), position)
                player.prepare()
                player.playWhenReady = play
                null
            }
        )
    }

    open fun setSubtitleListener(listener: SubtitleListener?) {
        onMain(
            Callable<Unit?> {
                subtitleListener = listener
                null
            }
        )
    }

    open fun setSpeed(speed: Float) {
        val clamped = max(0.25f, min(4.0f, speed))
        onMain(
            Callable<Unit?> {
                check()
                val player = exo ?: return@Callable null
                if (abs(clamped - 1.0f) > 0.01f) {
                    val curParams = player.trackSelectionParameters
                    if (curParams is DefaultTrackSelector.Parameters && curParams.tunnelingEnabled) {
                        player.trackSelectionParameters =
                            curParams.buildUpon().setTunnelingEnabled(false).build()
                    }
                }
                player.setPlaybackSpeed(clamped)
                null
            }
        )
    }

    open fun getSpeed(): Float =
        onMain(Callable { if (released) 1.0f else exo?.playbackParameters?.speed ?: 1.0f })

    open fun setRepeatOne(repeat: Boolean) {
        onMain(
            Callable<Unit?> {
                check()
                exo?.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                null
            }
        )
    }

    open fun trackLabels(type: Int): List<String> =
        onMain(
            Callable {
                val player = exo
                if (released || player == null) {
                    ArrayList()
                } else {
                    KinoMovieTrackFormatter.buildTrackLabels(
                        player.currentTracks,
                        type,
                        activeIsoMountedUrl
                    )
                }
            }
        )

    open fun selectTrack(type: Int, index: Int) {
        KinoMovieTrackAndReleaseController.selectTrack(this, type, index)
    }

    fun logMediaTrackSummary(tracks: Tracks) {
        KinoMovieTrackFormatter.logMediaTrackSummary(tracks)
    }

    open fun release() {
        KinoMovieTrackAndReleaseController.release(this)
    }

    open fun check() {
        if (released || exo == null) throw IllegalStateException("Player released")
    }

    open fun <T> onMain(work: Callable<T>): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                work.call()
            } catch (e: RuntimeException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException(e)
            }
        }
        val task = FutureTask(work)
        if (!main.post(task)) throw IllegalStateException("Main looper unavailable")
        return try {
            task.get(15, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("Player call interrupted", e)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is RuntimeException) throw cause
            throw IllegalStateException(cause)
        } catch (e: TimeoutException) {
            task.cancel(false)
            throw IllegalStateException("Player UI thread timed out", e)
        }
    }

    companion object {
        @JvmField val PROBE_BUDGET_MS: Int = MediaContentProbe.BUDGET_MS
        @JvmField val PROBE_MAX_BYTES: Int = MediaContentProbe.MAX_BYTES

        @JvmStatic
        fun createIjk(context: Context): MoviePlayer = MoviePlayer(context, true, -1, true)

        @JvmStatic
        fun mediaHttpClient(): OkHttpClient = MoviePlayerSupport.mediaHttpClient()

        @JvmStatic
        fun createSafeDispatcher(poolName: String, maxReq: Int, maxPerHost: Int): Dispatcher =
            MoviePlayerSupport.createSafeDispatcher(poolName, maxReq, maxPerHost)

        @JvmStatic
        fun loopbackMediaHttpClient(): OkHttpClient = MoviePlayerSupport.loopbackMediaHttpClient()

        @JvmStatic
        fun safeBufferBytes(maxHeapBytes: Long): Int = MoviePlayerSupport.safeBufferBytes(maxHeapBytes)

        @JvmStatic
        fun isPlatformSoftwareDecoder(decoderName: String?): Boolean =
            MoviePlayerSupport.isPlatformSoftwareDecoder(decoderName)

        @JvmStatic
        fun defaultUserAgent(context: Context): String = MoviePlayerSupport.defaultUserAgent(context)

        private fun isSoftwareVideoDecoderName(name: String?): Boolean =
            KinoMoviePlayerDiagnostics.isSoftwareVideoDecoderName(name)

        @JvmStatic
        fun lookupIsoFallbackLevel(mountedUrl: String?, sourceUri: Uri?): Int =
            KinoBluRaySeekSupport.lookupIsoFallbackLevel(mountedUrl, sourceUri)

        @JvmStatic
        fun rememberIsoFallbackLevelAll(mountedUrl: String?, sourceUri: Uri?, level: Int) {
            KinoBluRaySeekSupport.rememberIsoFallbackLevelAll(mountedUrl, sourceUri, level)
        }

        @JvmStatic
        fun isStuckPlayerThrowable(error: Throwable?): Boolean =
            KinoBluRaySeekSupport.isStuckPlayerThrowable(error)

        @JvmStatic
        fun matchesRenderedOutput(output: Any?, expectedSurface: Any?): Boolean =
            expectedSurface != null && output === expectedSurface

        @JvmStatic
        fun looksLikeTranscodedDolbyVisionColorRisk(
            episodeName: String?,
            lineName: String?,
            actualVideoMime: String?
        ): Boolean =
            KinoHdrPolicy.looksLikeTranscodedDolbyVisionColorRisk(
                episodeName,
                lineName,
                actualVideoMime
            )

        private fun sanitizeHeadersForAddress(
            address: Uri,
            sourceHeaders: Map<String, String>
        ): Map<String, String> =
            KinoMediaCodecFormatter.sanitizeHeadersForAddress(address, sourceHeaders)

        @JvmStatic
        fun retryUnverifiedManifest(
            ambiguousName: Boolean,
            verifiedType: Boolean,
            errorCode: Int
        ): Boolean =
            KinoMediaCodecFormatter.retryUnverifiedManifest(ambiguousName, verifiedType, errorCode)

        @JvmStatic
        fun shouldRetryAsHlsFallback(mediaMime: String?, episodeName: String?, address: Uri?): Boolean =
            KinoMediaCodecFormatter.shouldRetryAsHlsFallback(mediaMime, episodeName, address)

        @JvmStatic
        fun shouldRetryAsHlsFallback(
            mediaMime: String?,
            episodeName: String?,
            scheme: String?,
            host: String?,
            path: String?,
            query: String?,
            fullUrl: String?
        ): Boolean =
            KinoMediaCodecFormatter.shouldRetryAsHlsFallback(
                mediaMime,
                episodeName,
                scheme,
                host,
                path,
                query,
                fullUrl
            )

        @JvmStatic
        fun isCloudDriveOrLocalProxyContainer(address: Uri?, fullLower: String?): Boolean =
            KinoMediaCodecFormatter.isCloudDriveOrLocalProxyContainer(address, fullLower)

        @JvmStatic
        fun wrapDisguisedMp3Extractors(base: DefaultExtractorsFactory): ExtractorsFactory =
            wrapDisguisedMp3Extractors(
                base,
                DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS,
                false
            )

        @JvmStatic
        fun wrapDisguisedMp3Extractors(
            base: DefaultExtractorsFactory,
            tsFlags: Int,
            preferBluRayTs: Boolean
        ): ExtractorsFactory = wrapDisguisedMp3Extractors(base, tsFlags, preferBluRayTs, 0, false)

        @JvmStatic
        fun wrapDisguisedMp3Extractors(
            base: DefaultExtractorsFactory,
            tsFlags: Int,
            preferBluRayTs: Boolean,
            safeBluRayAudio: Boolean,
            multiPmtBluRay: Boolean
        ): ExtractorsFactory =
            wrapDisguisedMp3Extractors(
                base,
                tsFlags,
                preferBluRayTs,
                if (safeBluRayAudio) 1 else 0,
                multiPmtBluRay
            )

        @JvmStatic
        @JvmOverloads
        fun wrapDisguisedMp3Extractors(
            base: DefaultExtractorsFactory,
            tsFlags: Int,
            preferBluRayTs: Boolean,
            bluRayAudioFallbackLevel: Int,
            multiPmtBluRay: Boolean,
            isoSeekIndex: KinoIsoEngine.IsoSeekIndex? = null
        ): ExtractorsFactory =
            KinoMoviePlayerExtractorSupport.wrapDisguisedMp3Extractors(
                base,
                tsFlags,
                preferBluRayTs,
                bluRayAudioFallbackLevel,
                multiPmtBluRay,
                isoSeekIndex
            )

        @JvmStatic
        fun reorderDisguisedMp3Extractors(list: Array<Extractor>): Array<Extractor> =
            KinoBluRaySeekSupport.reorderDisguisedMp3Extractors(list) ?: emptyArray()

        private fun sniffMime(
            context: Context,
            address: Uri,
            requestHeaders: Map<String, String>,
            scope: RequestScope
        ): String? = KinoMoviePlayerExtractorSupport.sniffMime(context, address, requestHeaders, scope)

        @JvmStatic
        @JvmOverloads
        fun isTrackSwitchMicroRebuffer(
            nowMs: Long,
            lastAudioSwitchMs: Long,
            bufMs: Long,
            isIso: Boolean = false
        ): Boolean {
            if (lastAudioSwitchMs <= 0L) return false
            return KinoPlaybackDiagFormatter.isTrackSwitchMicroRebuffer(
                nowMs - lastAudioSwitchMs,
                bufMs,
                isIso
            )
        }

        @JvmStatic
        fun shouldWarnIsoUnderSpeed(
            ewmaBytesPerSec: Long,
            requiredBytesPerSec: Long,
            bufMs: Long,
            allocMiB: Int,
            targetMiB: Int
        ): Boolean =
            shouldWarnIsoUnderSpeed(
                ewmaBytesPerSec,
                0L,
                requiredBytesPerSec,
                bufMs,
                allocMiB,
                targetMiB
            )

        @JvmStatic
        fun shouldWarnIsoUnderSpeed(
            ewmaBytesPerSec: Long,
            liveBytesPerSec: Long,
            requiredBytesPerSec: Long,
            bufMs: Long,
            allocMiB: Int,
            targetMiB: Int
        ): Boolean =
            KinoPlaybackDiagFormatter.shouldWarnIsoUnderSpeed(
                ewmaBytesPerSec,
                liveBytesPerSec,
                requiredBytesPerSec,
                bufMs,
                allocMiB,
                targetMiB
            )

        @JvmStatic
        fun formatChannelLayout(ch: Int): String = KinoMediaCodecFormatter.formatChannelLayout(ch)

        @JvmStatic
        fun detailedAudioCodec(mime: String?, codecs: String?): String =
            KinoMediaCodecFormatter.detailedAudioCodec(mime, codecs)

        @JvmStatic
        fun detectKnownContainer(epName: String?, address: Uri?): String =
            KinoMediaCodecFormatter.detectKnownContainer(epName, address)

        @JvmStatic
        fun isSystemPlayerUnsupportedContainer(
            url: String?,
            episodeName: String?,
            declaredMime: String?
        ): Boolean =
            KinoMediaCodecFormatter.isSystemPlayerUnsupportedContainer(url, episodeName, declaredMime)

        @JvmStatic
        fun readableLanguage(lang: String?): String = KinoMediaCodecFormatter.readableLanguage(lang)

        @JvmStatic
        fun disambiguateDuplicateTrackLabels(labels: MutableList<String>) {
            KinoMediaCodecFormatter.disambiguateDuplicateTrackLabels(labels)
        }

        private fun milliseconds(value: Long): Int =
            if (value == C.TIME_UNSET || value < 0L) 0 else min(Int.MAX_VALUE.toLong(), value).toInt()

        @JvmStatic
        fun resolveLoadControlProfile(
            memoryClassMb: Int,
            lowRamDevice: Boolean,
            userBufferSeconds: Int,
            ijkMode: Boolean
        ): LoadControlProfile =
            KinoMediaCodecFormatter.resolveLoadControlProfile(
                memoryClassMb,
                lowRamDevice,
                userBufferSeconds,
                ijkMode
            )

        @JvmStatic
        fun isPrematureProgressiveEnd(live: Boolean, positionMs: Int, durationMs: Int): Boolean =
            KinoMediaCodecFormatter.isPrematureProgressiveEnd(live, positionMs, durationMs)

        @JvmStatic
        fun isSocketTimeout(error: Throwable?): Boolean = KinoMediaCodecFormatter.isSocketTimeout(error)
    }
}
