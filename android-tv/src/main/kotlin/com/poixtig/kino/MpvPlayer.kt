/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoNetworkDns
import com.poixtig.kino.media.KinoPlaybackSession
import com.poixtig.kino.media.NetdiskRangeReadAhead
import dev.jdtech.mpv.MPVLib
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional native libmpv playback engine for high-bitrate 4K/HDR, libplacebo tone-mapping, libass
 * styled subtitles, and Anime4K GLSL super-resolution shaders.
 */
class MpvPlayer private constructor(
    host: Context,
    leaseGen: Long,
    cancelled: CancelCheck?,
) : MoviePlayer(host, false) {

    /** Thrown when an old libmpv destroy exceeds the background wait budget. */
    class MpvBusyTimeoutException(message: String?) : IllegalStateException(message)

    /** Cancellation check without java.util.function so API 23 bytecode stays clean. */
    fun interface CancelCheck {
        fun isCancelled(): Boolean
    }

    /**
     * Pure-JVM lifecycle coordinator serializing libmpv native singleton creation and async
     * destruction without ever blocking the Android main thread.
     */
    class NativeLifecycleCoordinator(nativeLock: Any) : MpvNativeLifecycleCoordinator(nativeLock)

    private val mpvContext: Context = host.applicationContext
    private val prefs: SharedPreferences = com.poixtig.kino.core.KinoSettingsRepository.bind(mpvContext)
    private val mpvMain = Handler(Looper.getMainLooper())
    private val audio: AudioManager? =
        mpvContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val lifecycleGen: Long = leaseGen
    private var nativeCreated = false
    @Volatile private var mpv: MPVLib? = null
    private var initialized = false
    private var surfaceAttached = false
    @Volatile private var attachedSurface: Surface? = null
    @Volatile private var attachedSurfaceId = 0
    private val audioFocus by lazy(LazyThreadSafetyMode.NONE) {
        TvAudioFocusHelper(audio, focusChange)
    }
    private var repeatOne = false
    private var wantPlay = false
    @Volatile private var pendingPause: Boolean? = null
    private var pauseCommandQueued = false
    private var speed = 1.0f
    private var configuredVo = "gpu"
    private var configuredHwdec = "mediacodec,mediacodec-copy"
    private var anime4kActive = false
    private var hdrToneMappingActive = false
    @Volatile private var prepared = false
    @Volatile private var fileLoaded = false
    @Volatile private var voConfigured = false
    @Volatile private var voConfiguredSurfaceId = 0
    @Volatile private var currentVo = ""
    @Volatile private var activeVid = ""
    @Volatile private var mpvHasVideoTrack: Boolean? = null
    @Volatile private var trackSnapshot: JSONArray? = null
    @Volatile private var trackGeneration = 0
    private var trackRefreshInFlight = false
    private var trackRefreshPending = false
    @Volatile private var mpvReleased = false
    @Volatile private var releaseStarted = false
    @Volatile private var paused = true
    @Volatile private var eofReached = false
    @Volatile private var width = 0
    @Volatile private var height = 0
    private var lastNotifiedWidth = 0
    private var lastNotifiedHeight = 0
    @Volatile private var positionSec = 0.0
    @Volatile private var durationSec = 0.0
    @Volatile private var demuxerCacheTimeSec = 0.0
    @Volatile private var playtimeRemainingSec = -1.0
    @Volatile private var mpvSeeking = false
    @Volatile private var mpvPendingSeekGen = 0L
    @Volatile private var requestedSeekSerial = 0L
    @Volatile private var issuedSeekSerial = 0L
    @Volatile private var observedSeekSerial = 0L
    @Volatile private var videoCodec = ""
    @Volatile private var audioCodec = ""
    @Volatile private var autoAudioGen = -1
    @Volatile private var autoAudioCount = 0
    @Volatile private var expectedOriginalAudioLanguages: List<String> = emptyList()

    fun setExpectedOriginalAudioLanguages(langs: List<String>) {
        expectedOriginalAudioLanguages = langs
    }
    @Volatile private var autoSubGen = -1
    @Volatile private var autoSubCount = 0
    @Volatile private var userOverrodeAudio = false
    @Volatile private var userOverrodeSub = false
    @Volatile private var videoGamma = ""
    @Volatile private var hwdecCurrent = ""
    private val mpvCmdExecutor: ExecutorService =
        KinoExecutors.newBoundedPool("kino-mpv-cmd", 1, 30L)
    @Volatile private var mpvLastError = ""
    @Volatile private var lastEndFileReason = -1
    @Volatile private var lastEndFileError = 0
    @Volatile private var consecutiveFormatErrors = 0
    @Volatile private var sawRedirectEndFile = false
    @Volatile private var formatErrorCircuitTripped = false
    @Volatile private var pendingSurfaceLoad: (() -> Unit)? = null
    @Volatile private var pausedForCache = false
    @Volatile private var cacheBufferingState = -1
    private val bufferingNotifyLock = Any()
    private var lastNotifiedBuffering: Boolean? = null
    private var lastNotifiedBufferingPct = Int.MIN_VALUE
    @Volatile private var cacheSpeedBytesPerSec = -1L
    @Volatile private var mpvActiveIsoMountedUrl: String? = null
    @Volatile private var mpvPrepareStarted = 0L
    @Volatile private var fileLoadedMs = -1L
    @Volatile private var mpvFirstFrameMs = -1L
    private var mediaUri: Uri? = null
    private var mpvHeaders: Map<String, String> = Collections.emptyMap()
    private var mpvOptions = JSONObject()
    private var mpvPreparedListener: OnPreparedListener? = null
    private var mpvCompletionListener: OnCompletionListener? = null
    private var mpvSizeListener: OnVideoSizeChangedListener? = null
    private var mpvErrorListener: OnErrorListener? = null
    @Volatile private var mpvHdrChangedListener: OnHdrChangedListener? = null
    private var mpvTextTracksChangedListener: OnTextTracksChangedListener? = null
    private var mpvAudioTracksChangedListener: OnAudioTracksChangedListener? = null
    private var mpvSubtitleListener: SubtitleListener? = null

    override fun getActiveIsoMountedUrl(): String? = mpvActiveIsoMountedUrl

    private val focusChange =
        AudioManager.OnAudioFocusChangeListener { change ->
            if (mpvReleased || !initialized) return@OnAudioFocusChangeListener
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                    onMain {
                        val engine = mpv
                        if (!mpvReleased && initialized && engine != null) {
                            engine.setPropertyInt("volume", 25)
                        }
                        null
                    }
                AudioManager.AUDIOFOCUS_GAIN ->
                    onMain {
                        val engine = mpv
                        if (!mpvReleased && initialized && engine != null) {
                            engine.setPropertyInt("volume", 100)
                        }
                        null
                    }
            }
        }

    private val observer =
        object : MPVLib.EventObserver {
            override fun eventProperty(property: String) {
                if (!mpvReleased && "track-list" == property) {
                    mpvMain.post { refreshTrackSnapshot() }
                }
            }

            override fun eventProperty(property: String, value: Long) {
                if (mpvReleased) return
                when (property) {
                    "dwidth" -> {
                        width = max(0L, value).toInt()
                        notifyVideoSize()
                    }
                    "dheight" -> {
                        height = max(0L, value).toInt()
                        notifyVideoSize()
                    }
                    "cache-speed" -> cacheSpeedBytesPerSec = max(0L, value)
                    "cache-buffering-state" -> {
                        cacheBufferingState = max(0L, min(100L, value)).toInt()
                        if (pausedForCache && prepared) {
                            notifyBufferingChanged(true, cacheBufferingState)
                        }
                    }
                }
            }

            override fun eventProperty(property: String, value: Double) {
                if (mpvReleased) return
                when (property) {
                    "time-pos" -> if (value >= 0.0) positionSec = value
                    "duration" -> if (value > 0.0) durationSec = value
                    "demuxer-cache-time" -> if (value >= 0.0) demuxerCacheTimeSec = value
                    "playtime-remaining" -> if (value >= 0.0) playtimeRemainingSec = value
                }
            }

            override fun eventProperty(property: String, value: Boolean) {
                if (mpvReleased) return
                when (property) {
                    "pause" -> paused = value
                    "eof-reached" -> eofReached = value
                    "vo-configured" -> {
                        val surf = attachedSurface
                        val surfId = attachedSurfaceId
                        val activeVo = value && surf != null && surf.isValid && surfId != 0
                        voConfigured = activeVo
                        voConfiguredSurfaceId = if (activeVo) surfId else 0
                        if (surf != null && surfId != 0) {
                            mpvMain.post {
                                if (!mpvReleased
                                    && surf === attachedSurface
                                    && surfId == attachedSurfaceId
                                ) {
                                    notifyVideoOutputConfigured(surf, activeVo)
                                }
                            }
                        }
                    }
                    "paused-for-cache" -> {
                        pausedForCache = value
                        if (prepared) {
                            notifyBufferingChanged(value, if (value) cacheBufferingState else 100)
                        }
                    }
                    "seeking" -> mpvSeeking = value
                }
            }

            override fun eventProperty(property: String, value: String) {
                if (mpvReleased) return
                val text = value ?: ""
                when (property) {
                    "video-codec" -> videoCodec = text
                    "audio-codec-name" -> audioCodec = text
                    "current-vo" -> currentVo = text
                    "vid" -> activeVid = text
                    "video-params/gamma" -> {
                        val wasHdr = isHdrGammaOrCodec(videoGamma, videoCodec)
                        videoGamma = text
                        val nowHdr = isHdrGammaOrCodec(videoGamma, videoCodec)
                        if (nowHdr != wasHdr) {
                            val listener = mpvHdrChangedListener
                            if (listener != null) {
                                mpvMain.post {
                                    if (!mpvReleased) listener.onHdrChanged(nowHdr)
                                }
                            }
                        }
                    }
                    "hwdec-current" -> hwdecCurrent = text
                    "sub-text" -> {
                        val listener = mpvSubtitleListener
                        if (listener != null) {
                            mpvMain.post {
                                if (!mpvReleased) listener.text(text)
                            }
                        }
                    }
                }
            }

            override fun eventEndFile(reason: Int, error: Int) {
                if (mpvReleased) return
                lastEndFileReason = reason
                lastEndFileError = error
                AppLog.w(
                    "MpvPlayer",
                    "END_FILE reason=${endFileReasonName(reason)}($reason) error=$error" +
                        " prepared=$prepared eof=$eofReached vo=$currentVo hwdec=$hwdecCurrent",
                )
                if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_REDIRECT) {
                    sawRedirectEndFile = true
                    return
                }
                if (reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR &&
                    (error == -17 || error == -16 || error == -13)
                ) {
                    val count = ++consecutiveFormatErrors
                    val shouldTrip =
                        (!prepared && (count >= 2 || sawRedirectEndFile)) ||
                            (prepared && mpvFirstFrameMs <= 0L && count >= 3)
                    if (shouldTrip && !formatErrorCircuitTripped) {
                        formatErrorCircuitTripped = true
                        AppLog.w(
                            "MpvPlayer",
                            "Fail-fast format error circuit tripped (count=$count redirect=$sawRedirectEndFile err=$error); aborting playlist loop",
                        )
                        LIFECYCLE.enqueueCommand(lifecycleGen, mpvCmdExecutor) {
                            val instance = mpv
                            if (!mpvReleased && instance != null) {
                                runCatching { instance.command(arrayOf("playlist-clear")) }
                                runCatching { instance.command(arrayOf("stop")) }
                            }
                        }
                        mpvMain.post { handleEndFile(forceFormatFailure = true) }
                    }
                }
            }

            override fun event(eventId: Int) {
                if (mpvReleased) return
                when (eventId) {
                    MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED ->
                        mpvMain.post { handleFileLoaded() }
                    MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG ->
                        mpvMain.post { syncVideoDimensions() }
                    MPVLib.MpvEvent.MPV_EVENT_END_FILE ->
                        mpvMain.post { handleEndFile() }
                    MPVLib.MpvEvent.MPV_EVENT_SEEK -> {
                        mpvSeeking = true
                        observedSeekSerial = issuedSeekSerial
                    }
                    MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                        val serial = issuedSeekSerial
                        if (serial > 0
                            && serial == requestedSeekSerial
                            && mpvPendingSeekGen > completedSeekGeneration()
                        ) {
                            LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
                                handlePlaybackRestart(serial)
                            }
                        }
                    }
                }
            }
        }

    private val logObserver =
        object : MPVLib.LogObserver {
            override fun logMessage(prefix: String, level: Int, text: String) {
                if (mpvReleased) return
                if (level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_WARN) {
                    val clean = text.trim()
                    if (clean.isNotEmpty()) {
                        val lvl =
                            when {
                                level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_FATAL -> "FATAL"
                                level <= MPVLib.MpvLogLevel.MPV_LOG_LEVEL_ERROR -> "ERR"
                                else -> "WARN"
                            }
                        AppLog.w("MpvNative", "[$lvl/$prefix] $clean")
                    }
                }
            }
        }

    constructor(host: Context) : this(host, acquireLeaseForDirectConstructor(), null)

    init {
        if (!isAvailable()) {
            LIFECYCLE.abortCreateLease(leaseGen)
            throw IllegalStateException("libmpv native library unavailable")
        }
        val abandoned = AtomicBoolean(false)
        try {
            onMain {
                if (abandoned.get() || (cancelled != null && cancelled.isCancelled())) {
                    mpvReleased = true
                    markBaseReleased()
                    LIFECYCLE.abortCreateLease(lifecycleGen)
                    return@onMain null
                }
                activeInstance = this@MpvPlayer
                initNativeMpv()
                if (abandoned.get() || (cancelled != null && cancelled.isCancelled())) {
                    releaseInternal()
                }
                null
            }
            if (mpvReleased && cancelled != null && cancelled.isCancelled()) {
                throw IllegalStateException("MPV creation cancelled")
            }
        } catch (err: RuntimeException) {
            abandoned.set(true)
            if (!nativeCreated) {
                LIFECYCLE.abortCreateLease(lifecycleGen)
            }
            throw err
        }
    }

    override fun notifyBufferingChanged(buffering: Boolean, percent: Int) {
        if (mpvReleased) return
        val shouldNotify =
            synchronized(bufferingNotifyLock) {
                if (lastNotifiedBuffering == buffering && lastNotifiedBufferingPct == percent) {
                    false
                } else {
                    lastNotifiedBuffering = buffering
                    lastNotifiedBufferingPct = percent
                    true
                }
            }
        if (!shouldNotify) return
        super.notifyBufferingChanged(buffering, percent)
    }

    private fun initNativeMpv() {
        synchronized(MPV_NATIVE_LOCK) {
            val engine = MPVLib.create(mpvContext) ?: throw IllegalStateException("MPVLib.create returned null")
            mpv = engine
            nativeCreated = true
            try {
                val decoderMode = prefs.getInt(Prefs.DECODER_MODE, 0)
                anime4kActive = prefs.getBoolean(Prefs.ANIME4K_ENABLED, false)
                hdrToneMappingActive = com.poixtig.kino.core.KinoSettingsRepository.current(context).hdrToneMapping
                val displayHdr = DecoderRenderersFactory.hasDisplayHdrSupport(mpvContext)
                val is64Bit = is64BitProcess()
                val unsafeCsv = prefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, "")
                configuredVo = selectVo(hdrToneMappingActive, anime4kActive)
                configuredHwdec =
                    selectHwdecMode(
                        decoderMode,
                        anime4kActive,
                        hdrToneMappingActive,
                        displayHdr,
                        unsafeCsv,
                        "",
                    )
                if (decoderMode != 2 && !anime4kActive) {
                    configuredHwdec = if (is64Bit) "mediacodec" else "mediacodec-copy"
                    configuredVo = "gpu"
                }

                // Start with vo=null until an Android Surface is attached; enabling gpu/gpu-next
                // with wid=0 before attachSurface() can trigger EGL/libplacebo aborts on some TV
                // GPU drivers. Once attached, setSurface() immediately activates configuredVo ("gpu").
                engine.setOptionString("vo", "null")
                engine.setOptionString("gpu-context", "android")
                engine.setOptionString("opengl-es", "yes")
                engine.setOptionString("ao", if (is64Bit) "aaudio,audiotrack" else "audiotrack")
                engine.setOptionString("hwdec", configuredHwdec)
                engine.setOptionString("hwdec-codecs", "all")
                engine.setOptionString("vd-lavc-threads", if (is64Bit) "0" else "2")
                engine.setOptionString("vd-lavc-dr", if (is64Bit) "yes" else "no")
                engine.setOptionString("vd-lavc-fast", "yes")
                engine.setOptionString("deband", "no")
                engine.setOptionString("interpolation", "no")
                engine.setOptionString("cache", "yes")
                engine.setOptionString("cache-pause", "yes")
                engine.setOptionString("cache-pause-wait", "1")
                val totalRamGb = runCatching {
                    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                    val mi = android.app.ActivityManager.MemoryInfo()
                    if (am != null) {
                        am.getMemoryInfo(mi)
                        mi.totalMem / (1024L * 1024L * 1024L)
                    } else 4L
                }.getOrDefault(4L)
                val demuxerMaxBytes = when {
                    !is64Bit -> "32MiB"
                    totalRamGb >= 6L -> "96MiB"
                    else -> "64MiB"
                }
                val demuxerBackBytes = when {
                    !is64Bit -> "4MiB"
                    totalRamGb >= 6L -> "12MiB"
                    else -> "8MiB"
                }
                val demuxerReadahead = when {
                    !is64Bit -> "8"
                    totalRamGb >= 6L -> "20"
                    else -> "16"
                }
                engine.setOptionString("demuxer-max-bytes", demuxerMaxBytes)
                engine.setOptionString("demuxer-max-back-bytes", demuxerBackBytes)
                engine.setOptionString("demuxer-donate-buffer", "yes")
                engine.setOptionString("demuxer-readahead-secs", demuxerReadahead)
                engine.setOptionString(
                    "demuxer-lavf-o",
                    if (is64Bit) {
                        "probesize=12000000,analyzeduration=4000000,resync_size=262144"
                    } else {
                        "probesize=6000000,analyzeduration=3000000,resync_size=262144"
                    },
                )
                engine.setOptionString("network-timeout", "20")
                engine.setOptionString("ytdl", "no")
                engine.setOptionString(
                    "stream-lavf-o",
                    "reconnect=1,reconnect_streamed=1,reconnect_delay_max=4",
                )
                engine.setOptionString("hls-bitrate", "max")
                engine.setOptionString("deinterlace", "auto")
                engine.setOptionString("hr-seek", "yes")
                engine.setOptionString("hr-seek-framedrop", "yes")
                engine.setOptionString("framedrop", "vo")
                engine.setOptionString("audio-pitch-correction", "yes")
                val passthrough =
                    if (prefs.getBoolean(Prefs.TV_MPV_PASSTHROUGH, false)) {
                        hdmiPassthroughFormats(audio)
                    } else {
                        ""
                    }
                if (passthrough.isEmpty()) {
                    engine.setOptionString("af", "scaletempo")
                    engine.setOptionString("audio-normalize-downmix", "yes")
                    if (!is64Bit) engine.setOptionString("audio-channels", "stereo")
                } else {
                    engine.setOptionString("audio-spdif", passthrough)
                }
                val initAudioPref = prefs.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0)
                engine.setOptionString(
                    "alang",
                    if (initAudioPref == 1) {
                        "zh,zh-hans,zh-cn,chi,zho,cmn,zh-hant,zh-tw,zh-hk,yue,en,eng,ja,jpn"
                    } else {
                        "en,eng,ja,jpn,zh,chi,zho,cmn,yue"
                    },
                )
                engine.setOptionString(
                    "slang",
                    "zh-hans,zh-cn,zh-sg,chs,sc,zh,chi,zho,cmn,zh-hant,zh-tw,zh-hk,cht,tc,en,eng",
                )
                engine.setOptionString("sub-codepage", "auto")
                engine.setOptionString("subs-fallback", "yes")
                engine.setOptionString("sub-auto", "fuzzy")
                engine.setOptionString("sub-visibility", "yes")
                engine.setOptionString("blend-subtitles", "no")
                engine.setOptionString("sub-ass", "yes")
                engine.setOptionString("sub-ass-override", "scale")
                engine.setOptionString("sub-scale-by-window", "yes")
                engine.setOptionString("embeddedfonts", "yes")
                val initSubSize = Prefs.clampSubtitleSize(prefs.getInt(Prefs.SUBTITLE_SIZE, SubtitleOverlayView.DEFAULT_SIZE))
                val initSubWeight = Prefs.clampSubtitleWeight(prefs.getInt(Prefs.SUBTITLE_WEIGHT, SubtitleOverlayView.DEFAULT_WEIGHT))
                val initSubBottom = Prefs.clampSubtitleBottom(prefs.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP))
                val initSubStyle = Prefs.clampSubtitleStyle(prefs.getInt(Prefs.SUBTITLE_STYLE, SubtitleOverlayView.DEFAULT_STYLE))
                engine.setOptionString("sub-font-size", Math.round(initSubSize * 1.16f).toString())
                engine.setOptionString("sub-scale", String.format(Locale.US, "%.2f", initSubSize / 46f))
                engine.setOptionString("sub-bold", if (initSubWeight >= 60) "yes" else "no")
                engine.setOptionString("sub-margin-y", Math.round(14f + (initSubBottom / 650f) * 720f).toString())
                engine.setOptionString("sub-color", mpvHexColor(SubtitleOverlayView.STYLE_COLORS[initSubStyle]))
                engine.setOptionString("sub-back-color", if (initSubStyle == 3) "#9E0A0C10" else "#00000000")
                engine.setOptionString("sub-border-color", "#F2040408")
                engine.setOptionString("sub-border-size", mpvBorderSize(initSubStyle, initSubWeight))
                engine.setOptionString("sub-shadow-offset", if (initSubStyle == 4) "2.2" else "1.4")
                engine.setOptionString("sub-shadow-color", if (initSubStyle == 4) "#E6000000" else "#B8000000")
                engine.setOptionString("keep-open", "no")
                engine.setOptionString("idle", "yes")
                engine.setOptionString("force-window", "no")
                engine.setOptionString("save-position-on-quit", "no")
                engine.setOptionString("volume-max", "200")
                engine.setOptionString("pause", "yes")
                if (hdrToneMappingActive) {
                    engine.setOptionString("tone-mapping", "auto")
                    engine.setOptionString(
                        "hdr-compute-peak",
                        if (is64Bit) resolveHdrComputePeak(true) else "no",
                    )
                    engine.setOptionString("gamut-mapping-mode", "auto")
                    engine.setOptionString("target-colorspace-hint", if (displayHdr) "yes" else "no")
                }
                if (anime4kActive) {
                    val shader = extractAnime4kShader(mpvContext)
                    if (shader != null && shader.isFile) {
                        engine.setOptionString("glsl-shaders", shader.absolutePath)
                        engine.setOptionString("scale", "bilinear")
                        engine.setOptionString("cscale", "bilinear")
                        engine.setOptionString("dscale", "mitchell")
                    }
                }
                engine.init()
                initialized = true
                engine.requestLogMessages("warn")
                engine.addLogObserver(logObserver)
                engine.addObserver(observer)
                engine.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
                engine.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
                engine.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                engine.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                engine.observeProperty("dwidth", MPVLib.MpvFormat.MPV_FORMAT_INT64)
                engine.observeProperty("dheight", MPVLib.MpvFormat.MPV_FORMAT_INT64)
                engine.observeProperty("video-codec", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("audio-codec-name", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("video-params/gamma", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("hwdec-current", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("sub-text", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                engine.observeProperty("cache-buffering-state", MPVLib.MpvFormat.MPV_FORMAT_INT64)
                engine.observeProperty("cache-speed", MPVLib.MpvFormat.MPV_FORMAT_INT64)
                engine.observeProperty("demuxer-cache-time", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
                engine.observeProperty("playtime-remaining", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
                engine.observeProperty("vo-configured", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
                engine.observeProperty("current-vo", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("vid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
                engine.observeProperty("track-list", MPVLib.MpvFormat.MPV_FORMAT_NONE)
                engine.observeProperty("seeking", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            } catch (error: Throwable) {
                releaseInternal()
                if (error is RuntimeException) throw error
                throw IllegalStateException("MPV initialization failed", error)
            }
        }
    }

    private fun notifyVideoSize() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        mpvMain.post {
            if (!mpvReleased && (w != lastNotifiedWidth || h != lastNotifiedHeight)) {
                lastNotifiedWidth = w
                lastNotifiedHeight = h
                mpvSizeListener?.onVideoSizeChanged(this@MpvPlayer, w, h)
            }
        }
    }

    private fun syncVoConfiguredState() {
        val engine = mpv
        if (mpvReleased || !initialized || engine == null) return
        val surf = attachedSurface
        val surfId = attachedSurfaceId
        if (surf == null || !surf.isValid || surfId == 0) {
            voConfigured = false
            voConfiguredSurfaceId = 0
            return
        }
        try {
            val voFlag = engine.getPropertyBoolean("vo-configured")
            val voName = engine.getPropertyString("current-vo")
            if (voName != null) currentVo = voName
            val activeVo =
                voFlag == true
                    && currentVo.isNotEmpty()
                    && !"null".equals(currentVo, ignoreCase = true)
            val changed =
                (activeVo != voConfigured) || (activeVo && voConfiguredSurfaceId != surfId)
            voConfigured = activeVo
            voConfiguredSurfaceId = if (activeVo) surfId else 0
            if (changed) {
                notifyVideoOutputConfigured(surf, activeVo)
            }
        } catch (_: Throwable) {
        }
    }

    private fun syncVideoDimensions() {
        val engine = mpv
        if (mpvReleased || !initialized || engine == null) return
        syncVoConfiguredState()
        var w = engine.getPropertyInt("dwidth")
        var h = engine.getPropertyInt("dheight")
        if (w == null || w <= 0) w = engine.getPropertyInt("width")
        if (h == null || h <= 0) h = engine.getPropertyInt("height")
        if (w != null && w > 0 && h != null && h > 0) {
            width = w
            height = h
            if (w != lastNotifiedWidth || h != lastNotifiedHeight) {
                lastNotifiedWidth = w
                lastNotifiedHeight = h
                mpvSizeListener?.onVideoSizeChanged(this@MpvPlayer, w, h)
            }
        }
    }

    private fun detectMpvHasVideoTrack(): Boolean {
        if (width > 0 && height > 0) return true
        if (videoCodec.isNotEmpty()) return true
        val vid = activeVid
        if (vid.isNotEmpty()
            && !"no".equals(vid, ignoreCase = true)
            && !"false".equals(vid, ignoreCase = true)
        ) {
            return true
        }
        return mpvTracks(C.TRACK_TYPE_VIDEO).isNotEmpty()
    }

    private fun handleFileLoaded() {
        val engine = mpv
        if (mpvReleased || !initialized || engine == null) return
        fileLoaded = true
        consecutiveFormatErrors = 0
        sawRedirectEndFile = false
        formatErrorCircuitTripped = false
        prepared = true
        if (mpvPrepareStarted > 0 && fileLoadedMs < 0) {
            fileLoadedMs = max(0L, SystemClock.elapsedRealtime() - mpvPrepareStarted)
        }
        // MPV_EVENT_FILE_LOADED only means demuxer opened the media, NOT that a frame rendered on
        // the TV Surface. Keep firstFrameMs at -1 and mark video output as OUTPUT_UNCONFIRMED.
        syncVideoDimensions()
        try {
            val vidProp = engine.getPropertyString("vid")
            if (vidProp != null) activeVid = vidProp
        } catch (_: Throwable) {
        }
        val hasVideo = detectMpvHasVideoTrack()
        notifyFileOpened()
        if (hasVideo) {
            mpvHasVideoTrack = true
            notifyVideoTrackPresence(true)
            notifyVideoOutputUnconfirmed("mpv_file_loaded_output_unconfirmed")
            val surf = attachedSurface
            if (surf != null
                && surf.isValid
                && voConfigured
                && voConfiguredSurfaceId == attachedSurfaceId
            ) {
                notifyVideoOutputConfigured(surf, true)
            }
        }
        try {
            if (abs(speed - 1.0f) > 0.01f) {
                engine.setPropertyDouble("speed", speed.toDouble())
            }
            engine.setPropertyString("loop-file", if (repeatOne) "inf" else "no")
            val extra = mpvOptions.optJSONObject("extra")
            val extraAudio = extra?.optString("audio") ?: ""
            if (Cms.isHttp(extraAudio)) {
                engine.command(arrayOf("audio-add", extraAudio, "select"))
            }
            val subtitles = mpvOptions.optJSONArray("subtitles")
            if (subtitles != null) {
                for (i in 0 until subtitles.length()) {
                    val sub = subtitles.optJSONObject(i) ?: continue
                    val subUrl = sub.optString("url", "").trim()
                    if (subUrl.isNotEmpty()) {
                        val resolvedSub = resolveMpvTarget(Uri.parse(subUrl))
                        if (resolvedSub.isNotEmpty()) {
                            engine.command(
                                arrayOf("sub-add", resolvedSub, if (i == 0) "select" else "auto"),
                            )
                        }
                    }
                }
            }
            if (wantPlay) queuePauseProperty(false)
        } catch (error: Exception) {
            AppLog.w("MpvPlayer", "post-load setup failed", error)
        }
        mpvPreparedListener?.onPrepared(this@MpvPlayer)
        refreshTrackSnapshot()
    }

    private fun handleEndFile(forceFormatFailure: Boolean = false) {
        if (mpvReleased) return
        if (prepared && !forceFormatFailure) {
            if (eofReached) {
                mpvCompletionListener?.onCompletion(this@MpvPlayer)
            }
            return
        }
        if ("mediacodec".equals(hwdecCurrent, ignoreCase = true) && videoCodec.isNotEmpty()) {
            val updated =
                addUnsafeCodec(prefs.getString(Prefs.MPV_UNSAFE_DIRECT_CODECS, ""), videoCodec)
            prefs.edit().putString(Prefs.MPV_UNSAFE_DIRECT_CODECS, updated).apply()
        }
        mpvLastError =
            if (lastEndFileReason >= 0) {
                "MPV_LOAD_FAILED (${endFileReasonName(lastEndFileReason)}, err=$lastEndFileError)"
            } else {
                "MPV_LOAD_FAILED"
            }
        AppLog.w("MpvPlayer", "handleEndFile before prepared: $lastError")
        mpvErrorListener?.onError(this@MpvPlayer, -1, 0)
    }

    override fun setAudioAttributes(attributes: AudioAttributes?) {
        // Audio routing and focus are handled through AudioManager in start()/release().
    }

    override fun bindSubtitles(view: SubtitleOverlayView?, textCallback: SubtitleListener?) {
        // libmpv renders styled ASS/SRT/PGS subtitles natively on its GPU output.
        view?.setCues(Collections.emptyList())
        setSubtitleListener(textCallback)
    }

    /**
     * Synchronizes Kino's subtitle appearance preferences (size, weight, bottom margin, style preset)
     * directly into the live libmpv subtitle renderer for text subtitles (SRT/ASS/WebVTT).
     */
    fun applySubtitleAppearance(
        sizeValue: Int,
        weightPercent: Int,
        bottomDp: Int,
        stylePreset: Int,
    ) {
        onMain {
            val engine = mpv
            if (mpvReleased || !initialized || engine == null) return@onMain null
            val sz = Prefs.clampSubtitleSize(sizeValue)
            val wt = Prefs.clampSubtitleWeight(weightPercent)
            val bt = Prefs.clampSubtitleBottom(bottomDp)
            val st = Prefs.clampSubtitleStyle(stylePreset)
            setMpvPropSafe(engine, "sub-scale-by-window", "yes")
            setMpvPropSafe(engine, "sub-ass-override", "scale")
            setMpvPropSafe(engine, "sub-font-size", Math.round(sz * 1.16f).toString())
            setMpvPropSafe(engine, "sub-scale", String.format(Locale.US, "%.2f", sz / 46f))
            setMpvPropSafe(engine, "sub-bold", if (wt >= 60) "yes" else "no")
            setMpvPropSafe(engine, "sub-margin-y", Math.round(14f + (bt / 650f) * 720f).toString())
            setMpvPropSafe(engine, "sub-color", mpvHexColor(SubtitleOverlayView.STYLE_COLORS[st]))
            setMpvPropSafe(engine, "sub-back-color", if (st == 3) "#9E0A0C10" else "#00000000")
            setMpvPropSafe(engine, "sub-border-color", "#F2040408")
            setMpvPropSafe(engine, "sub-border-size", mpvBorderSize(st, wt))
            setMpvPropSafe(engine, "sub-shadow-offset", if (st == 4) "2.2" else "1.4")
            setMpvPropSafe(engine, "sub-shadow-color", if (st == 4) "#E6000000" else "#B8000000")
            null
        }
    }

    private fun setMpvPropSafe(engine: MPVLib, name: String, value: String) {
        try {
            engine.setPropertyString(name, value)
        } catch (_: Throwable) {
            // Ignore unsupported properties on older libmpv builds.
        }
    }

    override fun setDataSource(
        unused: Context?,
        uri: Uri?,
        requestHeaders: Map<String, String>?,
    ) {
        onMain {
            checkState()
            mediaUri = uri
            mpvHeaders =
                if (requestHeaders == null || requestHeaders.isEmpty()) {
                    Collections.emptyMap()
                } else {
                    Collections.unmodifiableMap(LinkedHashMap(requestHeaders))
                }
            null
        }
    }

    override fun setSurface(surface: Surface?) {
        onMain {
            val engine = mpv
            if (mpvReleased || !initialized || engine == null) return@onMain null
            if (surface != null && surface.isValid) {
                if (surfaceAttached && attachedSurface === surface) {
                    return@onMain null
                }
                if (surfaceAttached) {
                    engine.setPropertyString("vo", "null")
                    engine.detachSurface()
                    surfaceAttached = false
                    attachedSurface = null
                    attachedSurfaceId = 0
                    voConfigured = false
                    voConfiguredSurfaceId = 0
                }
                voConfigured = false
                voConfiguredSurfaceId = 0
                attachedSurface = surface
                attachedSurfaceId = System.identityHashCode(surface)
                engine.attachSurface(surface)
                surfaceAttached = true
                engine.setPropertyString("vo", configuredVo)
                pendingSurfaceLoad?.let { pending ->
                    pendingSurfaceLoad = null
                    pending()
                }
            } else if (surfaceAttached) {
                engine.setPropertyString("vo", "null")
                engine.detachSurface()
                surfaceAttached = false
                attachedSurface = null
                attachedSurfaceId = 0
                voConfigured = false
                voConfiguredSurfaceId = 0
            }
            null
        }
    }

    override fun setSurfaceSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        onMain {
            val engine = mpv
            if (!mpvReleased && initialized && engine != null) {
                engine.setPropertyString("android-surface-size", "${width}x$height")
            }
            null
        }
    }

    override fun setOnPreparedListener(listener: OnPreparedListener?) {
        onMain {
            mpvPreparedListener = listener
            null
        }
    }

    override fun setOnCompletionListener(listener: OnCompletionListener?) {
        onMain {
            mpvCompletionListener = listener
            null
        }
    }

    override fun setOnVideoSizeChangedListener(listener: OnVideoSizeChangedListener?) {
        onMain {
            mpvSizeListener = listener
            lastNotifiedWidth = 0
            lastNotifiedHeight = 0
            null
        }
    }

    override fun setOnErrorListener(listener: OnErrorListener?) {
        onMain {
            mpvErrorListener = listener
            null
        }
    }

    override fun setOnHdrChangedListener(listener: OnHdrChangedListener?) {
        onMain {
            mpvHdrChangedListener = listener
            if (listener != null && isHdrVideo()) {
                listener.onHdrChanged(true)
            }
            null
        }
    }

    override fun setOnTextTracksChangedListener(listener: OnTextTracksChangedListener?) {
        onMain {
            mpvTextTracksChangedListener = listener
            null
        }
    }

    override fun setOnAudioTracksChangedListener(listener: OnAudioTracksChangedListener?) {
        onMain {
            mpvAudioTracksChangedListener = listener
            null
        }
    }

    override fun isHdrVideo(): Boolean = !mpvReleased && isHdrGammaOrCodec(videoGamma, videoCodec)

    override fun activeVideoMimeType(): String = if (mpvReleased) "" else normalizeVideoMime(videoCodec)

    override fun setSubtitleListener(listener: SubtitleListener?) {
        onMain {
            mpvSubtitleListener = listener
            null
        }
    }

    override fun setCuesListener(listener: CueListener?) {}

    override fun setOptions(metadata: JSONObject?) {
        onMain {
            checkState()
            mpvOptions = if (metadata == null) JSONObject() else JSONObject(metadata.toString())
            val drm = mpvOptions.optJSONObject("drm")
            val scheme =
                if (drm == null) {
                    mpvOptions.optString("drmScheme")
                } else {
                    drm.optString("scheme", drm.optString("type"))
                }
            if (scheme.isNotEmpty()) {
                throw IllegalArgumentException("此 DRM 来源请使用 Media3 播放器")
            }
            null
        }
    }

    override fun networkSpeedBytesPerSec(): Long = cacheSpeedBytesPerSec

    override fun prepareAsync() {
        onMain {
            checkState()
            val engine = mpv ?: throw IllegalStateException("MPV player released")
            val sourceUri = mediaUri ?: throw IllegalStateException("No media item")
            prepared = false
            lastNotifiedWidth = 0
            lastNotifiedHeight = 0
            synchronized(bufferingNotifyLock) {
                lastNotifiedBuffering = null
                lastNotifiedBufferingPct = Int.MIN_VALUE
            }
            resetSeekClockState()
            mpvSeeking = false
            mpvPendingSeekGen = 0L
            requestedSeekSerial++
            issuedSeekSerial = 0L
            observedSeekSerial = 0L
            fileLoaded = false
            mpvHasVideoTrack = null
            trackSnapshot = null
            trackGeneration++
            userOverrodeAudio = false
            userOverrodeSub = false
            autoAudioCount = 0
            autoSubCount = 0
            eofReached = false
            positionSec = 0.0
            durationSec = 0.0
            fileLoadedMs = -1L
            mpvFirstFrameMs = -1L
            mpvPrepareStarted = SystemClock.elapsedRealtime()

            var userAgent = defaultUserAgent(mpvContext)
            var referer = ""
            engine.setPropertyString("http-header-fields", "")
            for ((key, value) in mpvHeaders) {
                if (value.isEmpty()) continue
                val cleanKey = key.replace("\r", "").replace("\n", "").trim()
                val cleanVal = value.replace("\r", "").replace("\n", "").trim()
                if (cleanKey.isEmpty() || cleanVal.isEmpty()) continue
                when {
                    cleanKey.equals("User-Agent", ignoreCase = true) -> userAgent = cleanVal
                    cleanKey.equals("Referer", ignoreCase = true) -> referer = cleanVal
                    !cleanKey.equals("Host", ignoreCase = true) ->
                        engine.command(
                            arrayOf("change-list", "http-header-fields", "append", "$cleanKey: $cleanVal"),
                        )
                }
            }
            engine.setPropertyString("user-agent", userAgent)
            engine.setPropertyString("referrer", referer)
            engine.setPropertyBoolean("pause", true)

            val sourceHeaders = LinkedHashMap(mpvHeaders)
            val isLive = mpvOptions.optBoolean("live", false)
            val epName = mpvOptions.optString("episodeName", mpvOptions.optString("_episodeName", ""))
            val fileName = mpvOptions.optString("fileName", "")
            val declared = mpvOptions.optString("mimeType", "")
            if (!isLive
                && (mpvOptions.optBoolean("_detectedIso", false)
                    || BlurayIsoProxy.isIsoSource(sourceUri, epName, fileName, declared))
            ) {
                val isoTicket = requestedSeekSerial
                val requestedPlaylistId = mpvOptions.optString("_isoPlaylistId", "")
                KinoExecutors.executeIo {
                    var mountedUrl: String? = null
                    try {
                        mountedUrl =
                            BlurayIsoProxy.mount(sourceUri, sourceHeaders, requestedPlaylistId)
                        if (!mpvReleased && requestedSeekSerial == isoTicket) {
                            mpvActiveIsoMountedUrl = mountedUrl
                        } else if (!mountedUrl.isNullOrEmpty()) {
                            BlurayIsoProxy.abort(mountedUrl)
                            return@executeIo
                        }
                    } catch (err: Throwable) {
                        AppLog.w("MpvPlayer", "ISO mount failed, falling back: ${err.message}", null)
                    }
                    if (mpvReleased || requestedSeekSerial != isoTicket) {
                        return@executeIo
                    }
                    val mountedFinal = mountedUrl
                    if (mountedFinal.isNullOrEmpty() && !is64BitProcess()) {
                        AppLog.w(
                            "MpvPlayer",
                            "32-bit ISO loopback mount failed; refusing raw ISO load in libmpv to prevent OOM",
                            null,
                        )
                        mpvMain.post {
                            if (!mpvReleased) {
                                mpvErrorListener?.onError(
                                    this@MpvPlayer,
                                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                                    0,
                                )
                            }
                        }
                        return@executeIo
                    }
                    val finalPath =
                        if (!mountedFinal.isNullOrEmpty()) mountedFinal else resolveMpvTarget(sourceUri)
                    val dispatchIsoLoad = {
                        LIFECYCLE.enqueueCommand(lifecycleGen, mpvCmdExecutor) {
                            val instance = mpv
                            if (mpvReleased || instance == null || requestedSeekSerial != isoTicket) {
                                if (!mountedFinal.isNullOrEmpty()) {
                                    BlurayIsoProxy.abort(mountedFinal)
                                }
                                return@enqueueCommand
                            }
                            try {
                                instance.setPropertyString("deinterlace", "auto")
                                instance.setPropertyString("http-header-fields", "")
                                instance.command(arrayOf("loadfile", finalPath, "replace"))
                            } catch (cmdErr: Throwable) {
                                AppLog.w("MpvPlayer", "ISO loadfile failed: ${cmdErr.message}", null)
                            }
                        }
                    }
                    mpvMain.post {
                        if (mpvReleased || requestedSeekSerial != isoTicket) return@post
                        if (surfaceAttached) {
                            dispatchIsoLoad()
                        } else {
                            pendingSurfaceLoad = dispatchIsoLoad
                            mpvMain.postDelayed({
                                if (!mpvReleased && requestedSeekSerial == isoTicket) {
                                    pendingSurfaceLoad?.let { pending ->
                                        pendingSurfaceLoad = null
                                        pending()
                                    }
                                }
                            }, 280L)
                        }
                    }
                }
                return@onMain null
            }

            consecutiveFormatErrors = 0
            sawRedirectEndFile = false
            formatErrorCircuitTripped = false
            pendingSurfaceLoad = null
            val targetPath = resolveMpvTarget(sourceUri)
            val loadTicket = requestedSeekSerial
            val liveDeinterlace = isLive && prefs.getBoolean(Prefs.LIVE_DEINTERLACE_1080I, true)
            val dispatchLoad = {
                LIFECYCLE.enqueueCommand(lifecycleGen, mpvCmdExecutor) {
                    val instance = mpv
                    if (mpvReleased || instance == null || requestedSeekSerial != loadTicket) {
                        return@enqueueCommand
                    }
                    try {
                        instance.setPropertyString("deinterlace", if (liveDeinterlace) "yes" else "auto")
                        instance.setPropertyString(
                            "demuxer-readahead-secs",
                            if (isLive) "4" else if (is64BitProcess()) "20" else "8",
                        )
                        var effectiveTarget = targetPath
                        if (!isLive && NetdiskRangeReadAhead.isLocalThreadProxyUrl(targetPath)) {
                            effectiveTarget =
                                NetdiskRangeReadAhead.resolveAdaptiveProxyUrl(targetPath, sourceHeaders)
                        }
                        instance.setPropertyString("cache-pause-wait", if (isLive) "0.5" else "1")
                        instance.command(arrayOf("loadfile", effectiveTarget, "replace"))
                    } catch (cmdErr: Throwable) {
                        AppLog.w("MpvPlayer", "Async loadfile failed: ${cmdErr.message}", null)
                    }
                }
            }
            if (surfaceAttached) {
                dispatchLoad()
            } else {
                pendingSurfaceLoad = dispatchLoad
                mpvMain.postDelayed({
                    if (!mpvReleased && requestedSeekSerial == loadTicket) {
                        pendingSurfaceLoad?.let { pending ->
                            pendingSurfaceLoad = null
                            pending()
                        }
                    }
                }, 280L)
            }
            null
        }
    }

    override fun start() {
        if (!mpvReleased) KinoNetworkDns.setPlaybackActive(true)
        onMain {
            checkState()
            wantPlay = true
            audioFocus.request()
            queuePauseProperty(false)
            notifyPlayIntent(true)
            null
        }
    }

    override fun pause() {
        onMain {
            wantPlay = false
            if (!mpvReleased && initialized) queuePauseProperty(true)
            notifyPlayIntent(false)
            null
        }
    }

    private fun queuePauseProperty(pause: Boolean) {
        pendingPause = pause
        dispatchPauseProperty()
    }

    private fun dispatchPauseProperty() {
        if (mpvReleased || !initialized || pauseCommandQueued) return
        pauseCommandQueued = true
        // Some TV builds block in the synchronous native setter. Keep the UI responsive and
        // coalesce rapid toggles while the native worker is busy.
        LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
            val requested = pendingPause
            val engine = mpv
            if (mpvReleased || requested == null || engine == null) {
                mpvMain.post { pauseCommandQueued = false }
                return@enqueueCommand
            }
            val applied =
                try {
                    engine.setPropertyBoolean("pause", requested)
                    true
                } catch (error: RuntimeException) {
                    AppLog.w("MpvPlayer", "Failed to apply play/pause", error)
                    false
                }
            mpvMain.post {
                pauseCommandQueued = false
                if (mpvReleased) return@post
                if (requested != pendingPause) {
                    dispatchPauseProperty()
                    return@post
                }
                if (applied) paused = requested
                pendingPause = null
                if (!applied) notifyPlayIntent(!paused)
            }
        }
    }

    private fun handlePlaybackRestart(serial: Long) {
        val engine = mpv
        if (mpvReleased || engine == null || serial != requestedSeekSerial) return
        val stillSeeking =
            try {
                engine.getPropertyBoolean("seeking")
            } catch (_: Throwable) {
                null
            }
        if (stillSeeking == true) return
        val observed =
            try {
                engine.getPropertyDouble("time-pos")
            } catch (_: Throwable) {
                null
            }
        mpvMain.post { finishPlaybackRestart(serial, observed) }
    }

    private fun finishPlaybackRestart(serial: Long, observed: Double?) {
        if (mpvReleased || serial != requestedSeekSerial) return
        mpvSeeking = false
        if (observed != null && observed >= 0.0) positionSec = observed
        val pendingGen = mpvPendingSeekGen
        if (pendingGen > completedSeekGeneration()) {
            val actualMs = getCurrentPosition()
            val targetMs = lastSeekTargetMs()
            val preMs = lastSeekPrePosMs()
            val zeroDistanceNoOpSeek =
                targetMs >= 0
                    && preMs >= 0
                    && abs(targetMs - preMs) <= 250
                    && abs(actualMs - targetMs) <= 250
            if (observedSeekSerial == serial || zeroDistanceNoOpSeek) {
                confirmSeekCompleted(pendingGen)
                observeSeekPosition(actualMs.toLong())
            }
        }
    }

    override fun isSeekInFlight(): Boolean = super.isSeekInFlight() || mpvSeeking

    override fun seekTo(ms: Int) {
        onMain {
            checkState()
            val clamped = max(0, ms)
            val prePos = getCurrentPosition()
            mpvPendingSeekGen = beginSeek(clamped, prePos)
            val serial = ++requestedSeekSerial
            val seconds = clamped / 1000.0
            LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
                val engine = mpv
                if (mpvReleased || engine == null || serial != requestedSeekSerial) {
                    return@enqueueCommand
                }
                issuedSeekSerial = serial
                try {
                    engine.command(
                        arrayOf("seek", String.format(Locale.ROOT, "%.3f", seconds), "absolute"),
                    )
                } catch (_: RuntimeException) {
                    mpvMain.post {
                        if (mpvReleased || serial != requestedSeekSerial) return@post
                        mpvLastError = "MPV_SEEK_FAILED"
                        mpvErrorListener?.onError(this@MpvPlayer, -1, 0)
                    }
                }
            }
            null
        }
    }

    override fun isPlaying(): Boolean {
        val requested = pendingPause
        return !mpvReleased && prepared && !(requested ?: paused)
    }

    override fun getCurrentPosition(): Int =
        if (mpvReleased) {
            0
        } else {
            min(Int.MAX_VALUE.toLong(), max(0L, (positionSec * 1000.0).roundToLong())).toInt()
        }

    override fun getChapters(): List<ChapterMark> {
        val engine = mpv
        if (mpvReleased || engine == null) return Collections.emptyList()
        return try {
            val count = engine.getPropertyInt("chapter-list/count") ?: 0
            if (count <= 0 || count > 64) return Collections.emptyList()
            val titles = arrayOfNulls<String>(count)
            val starts = IntArray(count)
            for (i in 0 until count) {
                val t = engine.getPropertyString("chapter-list/$i/title")
                val tm = engine.getPropertyString("chapter-list/$i/time")
                titles[i] = t?.trim() ?: ""
                var sec = 0
                if (!tm.isNullOrBlank()) {
                    try {
                        sec = tm.trim().toDouble().roundToLong().toInt()
                    } catch (_: NumberFormatException) {
                    }
                }
                starts[i] = max(0, sec)
            }
            val durSec = max(0, getDuration() / 1000)
            val out = ArrayList<ChapterMark>(count)
            for (i in 0 until count) {
                val endSec = if (i + 1 < count) starts[i + 1] else durSec
                out.add(ChapterMark(titles[i] ?: "", starts[i], max(starts[i], endSec)))
            }
            out
        } catch (_: RuntimeException) {
            Collections.emptyList()
        }
    }

    override fun getDuration(): Int =
        if (mpvReleased) {
            0
        } else {
            min(Int.MAX_VALUE.toLong(), max(0L, (durationSec * 1000.0).roundToLong())).toInt()
        }

    /** Returns demuxer buffered position in ms using mpv's `demuxer-cache-time` property. */
    fun getBufferedPositionMs(): Long {
        if (mpvReleased) return 0L
        val posMs = getCurrentPosition().toLong()
        val cacheMs = max(0L, (demuxerCacheTimeSec * 1000.0).roundToLong())
        val durMs = getDuration().toLong()
        val effective = max(posMs, cacheMs)
        return if (durMs > 0L) min(durMs, effective) else effective
    }

    /** Returns speed-scaled remaining playtime in ms using mpv's `playtime-remaining` property. */
    fun getRemainingTimeMs(): Long {
        if (mpvReleased) return 0L
        val rem = playtimeRemainingSec
        if (rem >= 0.0) {
            return max(0L, (rem * 1000.0).roundToLong())
        }
        val rawRemSec = max(0.0, durationSec - positionSec)
        val effectiveSpeed = max(0.25, speed.toDouble())
        return max(0L, ((rawRemSec / effectiveSpeed) * 1000.0).roundToLong())
    }

    override fun getVideoWidth(): Int = if (mpvReleased) 0 else width

    override fun getVideoHeight(): Int = if (mpvReleased) 0 else height

    override fun getAudioSessionId(): Int = 0

    @Volatile private var currentSubtitleDelayMs: Long = 0L

    fun getSubtitleDelayMs(): Long = currentSubtitleDelayMs

    fun setSubtitleDelayMs(delayMs: Long) {
        val clamped = delayMs.coerceIn(-10000L, 10000L)
        currentSubtitleDelayMs = clamped
        onMain {
            val engine = mpv
            if (!mpvReleased && initialized && engine != null) {
                engine.setPropertyDouble("sub-delay", clamped / 1000.0)
            }
            null
        }
    }

    fun applyLoudnessBoost(boostDb: Int) {
        onMain {
            val engine = mpv
            if (!mpvReleased && initialized && engine != null) {
                val clamped = max(0, min(15, boostDb))
                engine.setPropertyInt("volume", min(200, 100 + clamped * 6))
            }
            null
        }
    }

    override fun getFirstFrameMs(): Long = if (mpvFirstFrameMs > 0) mpvFirstFrameMs else -1L

    override fun getLastError(): String = mpvLastError

    override fun getFailureMessage(code: Int): String =
        "MPV 引擎未能播放当前流。可切换 Media3 或刷新线路重试。"

    override fun videoResolution(): String {
        if (mpvReleased || width <= 0 || height <= 0) return "分辨率未知"
        val longEdge = max(width, height)
        val tier =
            when {
                longEdge >= 3800 -> "4K "
                longEdge >= 2500 -> "2K "
                longEdge >= 1900 -> "1080P "
                longEdge >= 1200 -> "720P "
                else -> ""
            }
        val sb = StringBuilder()
        sb.append(tier).append(width).append(" × ").append(height)
        if (videoCodec.isNotEmpty()) sb.append(" · ").append(videoCodec.uppercase(Locale.ROOT))
        if (audioCodec.isNotEmpty()) sb.append(" · ").append(audioCodec.uppercase(Locale.ROOT))
        sb.append(" · MPV")
        if (anime4kActive) sb.append(" Anime4K")
        return sb.toString()
    }

    override fun mediaBadges(): List<String> {
        if (mpvReleased) return Collections.emptyList()
        return buildMediaBadges(
            width,
            height,
            videoCodec,
            audioCodec,
            videoGamma,
            hwdecCurrent,
            anime4kActive,
        )
    }

    fun isVoConfigured(): Boolean = !mpvReleased && voConfigured

    fun isVoConfiguredForSurface(surface: Surface?): Boolean {
        if (mpvReleased || !initialized || surface == null || !surface.isValid) return false
        val targetId = System.identityHashCode(surface)
        if (surface !== attachedSurface || targetId != attachedSurfaceId) return false
        if (voConfigured && voConfiguredSurfaceId == targetId) return true
        if (Looper.myLooper() == Looper.getMainLooper()) {
            syncVoConfiguredState()
        }
        return voConfigured && voConfiguredSurfaceId == targetId
    }

    fun getFileLoadedMs(): Long = fileLoadedMs

    override fun hasConfirmedVideoTrack(): Boolean? = mpvHasVideoTrack

    override fun hasRenderedFirstFrameOnCurrentSurface(): Boolean =
        // libmpv on Android exposes vo-configured, not a per-surface first-frame presentation
        // event.
        false

    override fun videoOutputStateName(): String {
        if (mpvHasVideoTrack == false) return "AUDIO_ONLY"
        if (fileLoaded) {
            return if (voConfigured) "OUTPUT_UNCONFIRMED" else "VO_UNCONFIGURED"
        }
        return "NONE"
    }

    override fun decoderDiagnostics(): JSONObject {
        val info = JSONObject()
        try {
            info.put("engine", "mpv")
            info.put("vo", configuredVo)
            info.put("current_vo", currentVo)
            info.put("vo_configured", voConfigured)
            info.put("hwdec", if (hwdecCurrent.isEmpty()) configuredHwdec else hwdecCurrent)
            info.put("video_decoder", if (hwdecCurrent.isEmpty()) configuredHwdec else hwdecCurrent)
            info.put("audio_decoder", audioCodec)
            info.put("video_mime", videoCodec)
            info.put("audio_mime", audioCodec)
            info.put("width", width)
            info.put("height", height)
            info.put("anime4k", anime4kActive)
            info.put("hdr_tone_mapping", hdrToneMappingActive)
            info.put("file_loaded_ms", fileLoadedMs)
            info.put("first_frame_ms", mpvFirstFrameMs)
            info.put("output_state", videoOutputStateName())
            val videoFlag = mpvHasVideoTrack
            if (videoFlag != null) {
                info.put("has_video_track", videoFlag)
            }
        } catch (_: Exception) {
        }
        return info
    }

    override fun playbackInfo(): String {
        val sb = StringBuilder("MPV (")
        sb.append(configuredVo).append(")\n视频：")
        sb.append(if (videoCodec.isEmpty()) "尚未识别" else videoCodec)
            .append(" · ")
            .append(if (hwdecCurrent.isEmpty()) configuredHwdec else hwdecCurrent)
            .append("\n音频：")
            .append(if (audioCodec.isEmpty()) "尚未识别" else audioCodec)
            .append("\n")
            .append(width)
            .append(" × ")
            .append(height)
        if (hdrToneMappingActive) sb.append("\nHDR 映射：libplacebo 自动峰值色调映射")
        if (anime4kActive) sb.append("\n超分滤镜：Anime4K CNN x2")
        if (mpvLastError.isNotEmpty()) sb.append("\n").append(mpvLastError)
        return sb.toString()
    }

    override fun addExternalSubtitle(subtitle: Uri?, name: String?, mime: String?) {
        onMain {
            checkState()
            val engine = mpv
            if (subtitle != null && engine != null) {
                val subPath = subtitle.path
                val subArg =
                    if ("file" == subtitle.scheme && subPath != null) {
                        subPath
                    } else {
                        subtitle.toString()
                    }
                engine.command(arrayOf("sub-add", subArg, "select"))
            }
            null
        }
    }

    override fun setSpeed(value: Float) {
        onMain {
            checkState()
            val clamped = max(0.25f, min(4.0f, value))
            speed = clamped
            val engine = mpv
            if (engine != null && initialized) {
                LIFECYCLE.enqueueCommand(lifecycleGen, mpvCmdExecutor) {
                    try {
                        engine.setPropertyDouble("speed", clamped.toDouble())
                    } catch (_: Throwable) {
                    }
                }
            }
            null
        }
    }

    override fun getSpeed(): Float = speed

    override fun setRepeatOne(repeat: Boolean) {
        onMain {
            checkState()
            repeatOne = repeat
            mpv?.setPropertyString("loop-file", if (repeat) "inf" else "no")
            null
        }
    }

    private fun mpvTrackType(type: Int): String =
        when (type) {
            C.TRACK_TYPE_VIDEO -> "video"
            C.TRACK_TYPE_AUDIO -> "audio"
            C.TRACK_TYPE_TEXT -> "sub"
            else -> ""
        }

    private fun refreshTrackSnapshot() {
        if (mpvReleased || !initialized || !fileLoaded) return
        if (trackRefreshInFlight) {
            trackRefreshPending = true
            return
        }
        trackRefreshInFlight = true
        val generation = trackGeneration
        LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
            var snapshot: JSONArray? = null
            try {
                if (generation == trackGeneration && !mpvReleased) {
                    snapshot = readTrackSnapshot(generation)
                }
            } catch (error: Exception) {
                AppLog.w("MpvPlayer", "Failed to refresh playback tracks", error)
            }
            val result = snapshot
            mpvMain.post {
                trackRefreshInFlight = false
                if (mpvReleased) return@post
                if (generation == trackGeneration && result != null) {
                    trackSnapshot = result
                    maybeAutoSelectPreferredTracks(generation, result)
                    if (mpvHasVideoTrack == null) {
                        val hasVideo = detectMpvHasVideoTrack()
                        mpvHasVideoTrack = hasVideo
                        notifyVideoTrackPresence(hasVideo)
                    }
                    mpvAudioTracksChangedListener?.onAudioTracksChanged()
                    mpvTextTracksChangedListener?.onTextTracksChanged()
                }
                if (trackRefreshPending) {
                    trackRefreshPending = false
                    refreshTrackSnapshot()
                }
            }
        }
    }

    @Throws(Exception::class)
    private fun readTrackSnapshot(generation: Int): JSONArray? {
        // Read individual libmpv properties on the native worker. The aggregate track-list
        // property is an MPV node, and fetching its string form can stall on TV devices.
        val engine = mpv ?: return null
        val count = engine.getPropertyInt("track-list/count") ?: return null
        val snapshot = JSONArray()
        var i = 0
        while (i < count && !mpvReleased && generation == trackGeneration) {
            val key = "track-list/$i/"
            val id = engine.getPropertyInt("${key}id")
            val type = engine.getPropertyString("${key}type")
            if (id != null && type != null) {
                val track = JSONObject()
                track.put("id", id)
                track.put("type", type)
                track.put("selected", engine.getPropertyBoolean("${key}selected") == true)
                track.put("codec", engine.getPropertyString("${key}codec"))
                track.put("codec-desc", engine.getPropertyString("${key}codec-desc"))
                val demuxId = engine.getPropertyInt("${key}demux-id")
                if (demuxId != null) track.put("demux-id", demuxId)
                if ("video" == type) {
                    track.put("demux-w", engine.getPropertyInt("${key}demux-w"))
                    track.put("demux-h", engine.getPropertyInt("${key}demux-h"))
                } else {
                    track.put("title", engine.getPropertyString("${key}title"))
                    track.put("lang", engine.getPropertyString("${key}lang"))
                    track.put("forced", engine.getPropertyBoolean("${key}forced") == true)
                    track.put(
                        "visual-impaired",
                        engine.getPropertyBoolean("${key}visual-impaired") == true,
                    )
                    track.put(
                        "hearing-impaired",
                        engine.getPropertyBoolean("${key}hearing-impaired") == true,
                    )
                    if ("audio" == type) {
                        track.put(
                            "demux-channel-count",
                            engine.getPropertyInt("${key}demux-channel-count"),
                        )
                    }
                }
                snapshot.put(track)
            }
            i++
        }
        return snapshot
    }

    fun hasTrackSnapshot(): Boolean = trackSnapshot != null

    private fun maybeAutoSelectPreferredTracks(generation: Int, snapshot: JSONArray?) {
        if (mpvReleased || !initialized || snapshot == null) return
        val audioTracks = ArrayList<JSONObject>()
        val subTracks = ArrayList<JSONObject>()
        for (i in 0 until snapshot.length()) {
            val item = snapshot.optJSONObject(i) ?: continue
            when (item.optString("type", "")) {
                "audio" -> audioTracks.add(item)
                "sub" -> subTracks.add(item)
            }
        }
        if (audioTracks.isEmpty() && subTracks.isEmpty()) return

        val prefMode =
            try {
                prefs.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0)
            } catch (_: RuntimeException) {
                0
            }

        if (!userOverrodeAudio
            && audioTracks.size > 1
            && (autoAudioGen != generation || audioTracks.size != autoAudioCount)
        ) {
            autoAudioGen = generation
            autoAudioCount = audioTracks.size
            val bestAid =
                KinoMpvTrackAndBadgeSupport.selectPreferredAudioTrackId(
                    audioTracks,
                    mpvActiveIsoMountedUrl,
                    prefMode,
                    expectedOriginalAudioLanguages,
                )
            if (bestAid > 0) {
                val aidStr = bestAid.toString()
                LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
                    val engine = mpv
                    if (!mpvReleased && initialized && engine != null) {
                        engine.setPropertyString("aid", aidStr)
                    }
                }
            }
        }

        if (!userOverrodeSub
            && subTracks.isNotEmpty()
            && (autoSubGen != generation || subTracks.size != autoSubCount)
        ) {
            autoSubGen = generation
            autoSubCount = subTracks.size
            val bestSid =
                KinoMpvTrackAndBadgeSupport.selectPreferredSubtitleTrackId(
                    subTracks,
                    mpvActiveIsoMountedUrl,
                )
            if (bestSid > 0) {
                val sidStr = bestSid.toString()
                LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
                    val engine = mpv
                    if (!mpvReleased && initialized && engine != null) {
                        engine.setPropertyString("sid", sidStr)
                    }
                }
            }
        }
    }

    private fun mpvTracks(type: Int): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val target = mpvTrackType(type)
        if (target.isEmpty() || mpvReleased || !initialized) return out
        val snapshot = trackSnapshot ?: return out
        for (i in 0 until snapshot.length()) {
            val item = snapshot.optJSONObject(i)
            if (item != null && target == item.optString("type")) out.add(item)
        }
        return out
    }

    override fun trackLabels(type: Int): List<String> =
        onMain {
            KinoMpvTrackAndBadgeSupport.formatTrackLabels(
                type,
                mpvTracks(type),
                mpvActiveIsoMountedUrl,
            )
        }

    override fun selectTrack(type: Int, index: Int) {
        if (mpvReleased || !initialized) return
        val property =
            when (type) {
                C.TRACK_TYPE_VIDEO -> "vid"
                C.TRACK_TYPE_AUDIO -> "aid"
                C.TRACK_TYPE_TEXT -> "sid"
                else -> ""
            }
        if (property.isEmpty()) return
        if (type == C.TRACK_TYPE_AUDIO) {
            userOverrodeAudio = true
        } else if (type == C.TRACK_TYPE_TEXT) {
            userOverrodeSub = true
        }
        val selection =
            if (index < 0) {
                if (index == -2) "no" else "auto"
            } else {
                val tracks = mpvTracks(type)
                if (index >= tracks.size) return
                tracks[index].optInt("id").toString()
            }
        val generation = trackGeneration
        LIFECYCLE.enqueueCommand(lifecycleGen, MPV_DESTROY_POOL) {
            val engine = mpv
            if (mpvReleased || engine == null || generation != trackGeneration) return@enqueueCommand
            try {
                engine.setPropertyString(property, selection)
            } catch (error: RuntimeException) {
                AppLog.w("MpvPlayer", "Failed to select playback track", error)
            }
            mpvMain.post { refreshTrackSnapshot() }
        }
    }

    override fun release() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseInternal()
            return
        }
        // Flip released flag immediately so callbacks stop before main-looper teardown runs,
        // avoiding main-thread wait stalls (ANR) when release() is triggered off-main.
        mpvReleased = true
        mpvMain.post { releaseInternal(force = true) }
    }

    private fun releaseInternal(force: Boolean = false) {
        if (!force && mpvReleased) return
        if (releaseStarted) return
        releaseStarted = true
        mpvReleased = true
        KinoNetworkDns.setPlaybackActive(false)
        demuxerCacheTimeSec = 0.0
        playtimeRemainingSec = -1.0
        mpvCmdExecutor.shutdownNow()
        markBaseReleased()
        prepared = false
        pendingPause = null
        mpvMain.removeCallbacksAndMessages(null)
        audioFocus.abandon()
        val wasInitialized = initialized
        val hadSurface = surfaceAttached
        val isoUrlToAbort = mpvActiveIsoMountedUrl
        mpvActiveIsoMountedUrl = null
        initialized = false
        surfaceAttached = false
        attachedSurface = null
        attachedSurfaceId = 0
        voConfigured = false
        voConfiguredSurfaceId = 0
        if (activeInstance === this) {
            activeInstance = null
        }
        if (!isoUrlToAbort.isNullOrEmpty()) {
            KinoExecutors.executeCleanup { BlurayIsoProxy.abort(isoUrlToAbort) }
        }
        if (nativeCreated) {
            nativeCreated = false
            // Pause and surface detachment can block just as long as destroy on a stalled stream.
            pendingNativeDestroy =
                LIFECYCLE.scheduleDestroy(lifecycleGen, MPV_DESTROY_POOL) {
                    destroyNativePlayer(wasInitialized, hadSurface, isoUrlToAbort)
                }
        } else {
            LIFECYCLE.abortCreateLease(lifecycleGen)
        }
    }

    private fun destroyNativePlayer(
        wasInitialized: Boolean,
        hadSurface: Boolean,
        isoUrlToAbort: String?,
    ) {
        if (!isoUrlToAbort.isNullOrEmpty()) {
            BlurayIsoProxy.abort(isoUrlToAbort)
        }
        val instance = mpv
        mpv = null
        if (instance == null) return
        if (wasInitialized) {
            try {
                instance.removeLogObserver(logObserver)
            } catch (_: Throwable) {
            }
            try {
                instance.removeObserver(observer)
            } catch (_: Throwable) {
            }
            try {
                instance.command(arrayOf("stop"))
            } catch (_: Throwable) {
            }
            try {
                instance.setPropertyBoolean("pause", true)
            } catch (_: Throwable) {
            }
        }
        if (hadSurface) {
            try {
                instance.setPropertyString("vo", "null")
            } catch (_: Throwable) {
            }
            try {
                instance.detachSurface()
            } catch (_: Throwable) {
            }
        }
        instance.destroy()
    }

    private fun checkState() {
        if (mpvReleased || !initialized) throw IllegalStateException("MPV player released")
    }

    override fun <T> onMain(work: Callable<T>): T {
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
        if (!mpvMain.post(task)) throw IllegalStateException("Main looper unavailable")
        return try {
            task.get(15, TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException("MPV call interrupted", e)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is RuntimeException) throw cause
            throw IllegalStateException(cause)
        } catch (_: TimeoutException) {
            task.cancel(false)
            throw IllegalStateException("MPV UI thread timed out")
        }
    }

    companion object {
        const val ANIME4K_ASSET = "shaders/Anime4K_Upscale_CNN_x2_S.glsl"
        const val DEFAULT_DESTROY_WAIT_BUDGET_MS = 6500L

        @Volatile private var available: Boolean? = null
        @Volatile private var activeInstance: MpvPlayer? = null
        private val MPV_NATIVE_LOCK = Any()
        private val LIFECYCLE = NativeLifecycleCoordinator(MPV_NATIVE_LOCK)
        private val MPV_DESTROY_POOL: ExecutorService = KinoPlaybackSession.serialNativeExecutor()
        @Volatile private var pendingNativeDestroy: Future<*>? = null

        /**
         * Disables libplacebo GLES compute-shader HDR peak detection by default on Android to
         * prevent GPU driver / libplacebo __assert2 SIGABRT crashes (observed on Android 15-17
         * arm64-v8a and 32-bit TV GPU drivers).
         */
        @JvmStatic fun resolveHdrComputePeak(is64Bit: Boolean): String = "no"

        @JvmStatic
        fun effectiveHeapBudgetBytes(memoryClassMb: Int, runtimeMaxHeapBytes: Long): Long =
            KinoMpvPolicyAndCodecSupport.effectiveHeapBudgetBytes(
                memoryClassMb,
                runtimeMaxHeapBytes,
            )

        @JvmStatic fun isApiSupported(sdkInt: Int): Boolean = sdkInt >= 24

        @JvmStatic
        internal fun mpvHexColor(argb: Int): String =
            String.format(Locale.US, "#%02X%02X%02X", (argb ushr 16) and 0xFF, (argb ushr 8) and 0xFF, argb and 0xFF)

        @JvmStatic
        internal fun mpvBorderSize(stylePreset: Int, weightPercent: Int): String {
            val wt = Prefs.clampSubtitleWeight(weightPercent)
            val border =
                when (Prefs.clampSubtitleStyle(stylePreset)) {
                    4 -> 0f
                    3 -> 0.6f + (wt / 100f) * 1.0f
                    else -> 1.4f + (wt / 100f) * 2.4f
                }
            return String.format(Locale.US, "%.1f", border)
        }

        @JvmStatic
        fun isAvailable(): Boolean {
            if (!isApiSupported(Build.VERSION.SDK_INT)) return false
            val cached = available
            if (cached != null) return cached
            synchronized(MpvPlayer::class.java) {
                if (available == null) {
                    available =
                        try {
                            Class.forName("dev.jdtech.mpv.MPVLib")
                            true
                        } catch (error: Throwable) {
                            AppLog.w("MpvPlayer", "libmpv unavailable on this device", error)
                            false
                        }
                }
                return available == true
            }
        }

        @JvmStatic
        fun loadUnsafeCodecs(csv: String?): Set<String> =
            KinoMpvPolicyAndCodecSupport.loadUnsafeCodecs(csv)

        @JvmStatic
        fun addUnsafeCodec(csv: String?, codec: String?): String =
            KinoMpvPolicyAndCodecSupport.addUnsafeCodec(csv, codec)

        @JvmStatic
        fun selectHwdecMode(
            decoderMode: Int,
            anime4k: Boolean,
            hdrToneMapping: Boolean,
            displaySupportsHdr: Boolean,
            unsafeCsv: String?,
            knownCodec: String?,
        ): String =
            KinoMpvPolicyAndCodecSupport.selectHwdecMode(
                decoderMode,
                anime4k,
                unsafeCsv,
                knownCodec,
            )

        @JvmStatic
        fun selectVo(hdrToneMapping: Boolean, anime4k: Boolean): String =
            if (anime4k) "gpu-next" else "gpu"

        @JvmStatic
        fun mpvBufferBytes(maxHeapBytes: Long, is64Bit: Boolean): Int =
            KinoMpvPolicyAndCodecSupport.mpvBufferBytes(
                maxHeapBytes,
                is64Bit,
                safeBufferBytes(maxHeapBytes),
            )

        private fun is64BitProcess(): Boolean {
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    return Process.is64Bit()
                }
            } catch (_: RuntimeException) {
            }
            val arch = System.getProperty("os.arch", "")
            return arch != null && arch.contains("64")
        }

        @JvmStatic
        fun isHdrGammaOrCodec(videoGamma: String?, videoCodec: String?): Boolean =
            KinoMpvPolicyAndCodecSupport.isHdrGammaOrCodec(videoGamma, videoCodec)

        @JvmStatic
        fun normalizeVideoMime(videoCodec: String?): String =
            KinoMpvPolicyAndCodecSupport.normalizeVideoMime(videoCodec)

        @JvmStatic
        fun buildMediaBadges(
            width: Int,
            height: Int,
            videoCodec: String?,
            audioCodec: String?,
            videoGamma: String?,
            hwdecCurrent: String?,
            anime4kActive: Boolean,
        ): List<String> =
            KinoMpvTrackAndBadgeSupport.buildMediaBadges(
                width,
                height,
                videoCodec,
                audioCodec,
                videoGamma,
                hwdecCurrent,
                anime4kActive,
            )

        private fun hdmiPassthroughFormats(audio: AudioManager?): String =
            KinoMpvTrackAndBadgeSupport.hdmiPassthroughFormats(audio)

        private fun endFileReasonName(reason: Int): String =
            when (reason) {
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_EOF -> "EOF"
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_STOP -> "STOP"
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_QUIT -> "QUIT"
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR -> "ERROR"
                MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_REDIRECT -> "REDIRECT"
                else -> "UNKNOWN"
            }

        @JvmStatic
        @Throws(InterruptedException::class)
        fun createWithBudget(
            host: Context,
            waitBudgetMs: Long,
            cancelled: CancelCheck?,
        ): MpvPlayer {
            if (!isAvailable()) {
                throw IllegalStateException("libmpv native library unavailable")
            }
            activeInstance?.release()
            val leaseGen =
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    LIFECYCLE.tryAcquireCreateLeaseImmediate()
                } else {
                    LIFECYCLE.acquireCreateLease(waitBudgetMs, cancelled)
                }
            return try {
                MpvPlayer(host, leaseGen, cancelled)
            } catch (err: RuntimeException) {
                LIFECYCLE.abortCreateLease(leaseGen)
                throw err
            }
        }

        private fun acquireLeaseForDirectConstructor(): Long {
            if (!isAvailable()) {
                throw IllegalStateException("libmpv native library unavailable")
            }
            activeInstance?.release()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return LIFECYCLE.tryAcquireCreateLeaseImmediate()
            }
            return try {
                LIFECYCLE.acquireCreateLease(DEFAULT_DESTROY_WAIT_BUDGET_MS, null)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("MPV creation interrupted", e)
            }
        }

        private fun extractAnime4kShader(context: Context): File? {
            val dir = File(context.cacheDir, "shaders")
            if (!dir.exists() && !dir.mkdirs()) return null
            val out = File(dir, "Anime4K_Upscale_CNN_x2_S.glsl")
            if (out.isFile && out.length() > 1024L) return out
            return try {
                context.assets.open(ANIME4K_ASSET).use { input ->
                    FileOutputStream(out).use { fos ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n > 0) fos.write(buf, 0, n)
                        }
                    }
                }
                out
            } catch (error: Exception) {
                AppLog.w("MpvPlayer", "failed to extract Anime4K shader", error)
                null
            }
        }

        private fun resolveMpvTarget(uri: Uri?): String {
            if (uri == null) return ""
            val scheme = uri.scheme
            if ("file".equals(scheme, ignoreCase = true)) {
                val path = uri.path
                if (!path.isNullOrEmpty()) return path
            }
            if ("content".equals(scheme, ignoreCase = true)) {
                val bridged = LocalProxy.registerContentUri(uri)
                if (bridged.isNotEmpty()) return bridged
            }
            return uri.toString()
        }
    }
}
