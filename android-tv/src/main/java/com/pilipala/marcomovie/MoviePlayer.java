package com.pilipala.marcomovie;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;

import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Small Media3 adapter for the app's existing TV controls. All player access is marshalled to the
 * main looper, including reads made by device instrumentation.
 */
public class MoviePlayer {
    public interface OnPreparedListener {
        void onPrepared(MoviePlayer player);
    }

    public interface OnCompletionListener {
        void onCompletion(MoviePlayer player);
    }

    interface OnPlayIntentListener {
        void changed(boolean wantsPlayback);
    }

    OnPlayIntentListener playIntentListener;

    void setOnPlayIntentListener(OnPlayIntentListener listener) {
        playIntentListener = listener;
    }

    // Called on the main looper. Buffering alone must never release the screen.
    protected final void notifyPlayIntent(boolean wantsPlayback) {
        if (playIntentListener != null) playIntentListener.changed(wantsPlayback);
    }

    /** Optional TV marker observer, not a command or a seek request acknowledgement. */
    interface OnSeekPositionListener {
        void position(MoviePlayer player, long actualPosition);
    }

    OnSeekPositionListener seekPositionListener;
    private final Object seekClockLock = new Object();
    private volatile long seekGeneration;
    private volatile long completedSeekGeneration;
    private volatile int lastSeekTargetMs = -1;
    private volatile int lastSeekPrePosMs = -1;
    volatile long exoPendingSeekGen;
    private volatile boolean exoSeekDiscontinuitySeen;
    volatile long lastUserSeekMs;

    void setOnSeekPositionListener(OnSeekPositionListener listener) {
        onMain(
                () -> {
                    seekPositionListener = listener;
                    return null;
                });
    }

    protected final void observeSeekPosition(long actualPosition) {
        if (seekPositionListener != null) seekPositionListener.position(this, actualPosition);
    }

    protected final long beginSeek(int targetMs, int prePosMs) {
        synchronized (seekClockLock) {
            lastSeekTargetMs = Math.max(0, targetMs);
            lastSeekPrePosMs = prePosMs;
            seekGeneration++;
            return seekGeneration;
        }
    }

    protected final void confirmSeekCompleted(long targetGen) {
        synchronized (seekClockLock) {
            if (targetGen <= 0L) return;
            long bounded = Math.min(targetGen, seekGeneration);
            if (bounded > completedSeekGeneration) {
                completedSeekGeneration = bounded;
            }
        }
    }

    protected final void resetSeekClockState() {
        synchronized (seekClockLock) {
            seekGeneration = 0L;
            completedSeekGeneration = 0L;
            lastSeekTargetMs = -1;
            lastSeekPrePosMs = -1;
        }
    }

    boolean supportsSeekConfirmation() {
        return true;
    }

    boolean isSeekInFlight() {
        return supportsSeekConfirmation() && seekGeneration > completedSeekGeneration;
    }

    long seekGeneration() {
        return seekGeneration;
    }

    long completedSeekGeneration() {
        return completedSeekGeneration;
    }

    int lastSeekTargetMs() {
        return lastSeekTargetMs;
    }

    int lastSeekPrePosMs() {
        return lastSeekPrePosMs;
    }

    public interface OnVideoSizeChangedListener {
        void onVideoSizeChanged(MoviePlayer player, int width, int height);
    }

    public interface OnErrorListener {
        boolean onError(MoviePlayer player, int what, int extra);
    }

    public interface OnTextTracksChangedListener {
        void onTextTracksChanged();
    }

    public interface OnAudioTracksChangedListener {
        void onAudioTracksChanged();
    }

    OnTextTracksChangedListener textTracksChangedListener;
    OnAudioTracksChangedListener audioTracksChangedListener;

    public void setOnTextTracksChangedListener(OnTextTracksChangedListener listener) {
        onMain(
                () -> {
                    textTracksChangedListener = listener;
                    return null;
                });
    }

    public void setOnAudioTracksChangedListener(OnAudioTracksChangedListener listener) {
        onMain(
                () -> {
                    audioTracksChangedListener = listener;
                    return null;
                });
    }

    private static volatile String sDefaultUserAgent = null;
    private static volatile OkHttpClient sharedMediaHttp;

    static OkHttpClient mediaHttpClient() {
        OkHttpClient existing = sharedMediaHttp;
        if (existing != null) return existing;
        synchronized (MoviePlayer.class) {
            if (sharedMediaHttp == null) {
                com.poixtig.kino.core.KinoNetworkDns.setLogSink(AppLog::i);
                com.poixtig.kino.media.NetdiskRangeReadAhead.setLogSink(AppLog::i);
                okhttp3.Dispatcher disp = createSafeDispatcher("kino-media-ok", 80, 32);
                sharedMediaHttp =
                        new OkHttpClient.Builder()
                                .dispatcher(disp)
                                .connectTimeout(15, TimeUnit.SECONDS)
                                .readTimeout(30, TimeUnit.SECONDS)
                                .followRedirects(true)
                                .followSslRedirects(true)
                                .retryOnConnectionFailure(true)
                                .dns(com.poixtig.kino.core.KinoNetworkDns.INSTANCE)
                                .connectionPool(new ConnectionPool(24, 5, TimeUnit.MINUTES))
                                .build();
            }
            return sharedMediaHttp;
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger SAFE_DISP_SEQ =
            new java.util.concurrent.atomic.AtomicInteger(1);

    static okhttp3.Dispatcher createSafeDispatcher(String poolName, int maxReq, int maxPerHost) {
        java.util.concurrent.ThreadFactory factory =
                r -> {
                    Thread t =
                            new Thread(
                                    () -> {
                                        try {
                                            r.run();
                                        } catch (RuntimeException err) {
                                            AppLog.w(
                                                    "OkHttpGuard",
                                                    "caught runtime error on "
                                                            + poolName
                                                            + ": "
                                                            + err);
                                        }
                                    },
                                    poolName + "-" + SAFE_DISP_SEQ.getAndIncrement());
                    t.setDaemon(true);
                    t.setUncaughtExceptionHandler(
                            (th, ex) ->
                                    AppLog.w(
                                            "OkHttpGuard",
                                            "uncaught on " + th.getName() + ": " + ex));
                    return t;
                };
        java.util.concurrent.ExecutorService exec =
                new java.util.concurrent.ThreadPoolExecutor(
                        0,
                        Integer.MAX_VALUE,
                        60L,
                        TimeUnit.SECONDS,
                        new java.util.concurrent.SynchronousQueue<Runnable>(),
                        factory);
        okhttp3.Dispatcher disp = new okhttp3.Dispatcher(exec);
        disp.setMaxRequests(maxReq);
        disp.setMaxRequestsPerHost(maxPerHost);
        return disp;
    }

    private static volatile OkHttpClient sharedLoopbackMediaHttp;

    static OkHttpClient loopbackMediaHttpClient() {
        OkHttpClient existing = sharedLoopbackMediaHttp;
        if (existing != null) return existing;
        synchronized (MoviePlayer.class) {
            if (sharedLoopbackMediaHttp == null) {
                sharedLoopbackMediaHttp =
                        mediaHttpClient()
                                .newBuilder()
                                .connectTimeout(5, TimeUnit.SECONDS)
                                .readTimeout(45, TimeUnit.SECONDS)
                                .build();
            }
            return sharedLoopbackMediaHttp;
        }
    }

    static int safeBufferBytes(long maxHeapBytes) {
        long minBytes = 48L * 1024L * 1024L;
        long maxBytes = 256L * 1024L * 1024L;
        long scaled = (maxHeapBytes * 45L) / 100L;
        return (int) Math.max(minBytes, Math.min(maxBytes, scaled));
    }

    static boolean isPlatformSoftwareDecoder(String decoderName) {
        if (decoderName == null || decoderName.isEmpty()) return false;
        String lower = decoderName.toLowerCase(Locale.ROOT);
        return lower.startsWith("c2.android.")
                || lower.startsWith("omx.google.")
                || lower.contains("ffmpeg")
                || lower.contains("libvpx")
                || lower.contains("dav1d");
    }

    static String defaultUserAgent(Context context) {
        if (sDefaultUserAgent != null) return sDefaultUserAgent;
        String version = null;
        if (context != null) {
            try {
                version =
                        context.getPackageManager()
                                .getPackageInfo(context.getPackageName(), 0)
                                .versionName;
            } catch (Exception ignored) {
            }
        }
        if (version == null || version.isEmpty() || "未知".equals(version)) {
            version = "0.5.22";
        }
        sDefaultUserAgent = Cms.MOBILE_USER_AGENT;
        return sDefaultUserAgent;
    }

    final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    ExoPlayer exo;
    TvExoLoadControl loadControl;
    private DecoderRenderersFactory activeRenderers;
    private DvProfile5GlToneMapSurface dvToneMapSurface;
    private TvAudioEffectProcessor audioEffects;
    Uri uri;
    Map<String, String> headers = Collections.emptyMap();
    OnPreparedListener preparedListener;
    OnCompletionListener completionListener;
    OnVideoSizeChangedListener sizeListener;
    OnErrorListener errorListener;
    OnHdrChangedListener hdrChangedListener;
    OnBufferingListener bufferingListener;
    volatile boolean bufferingActive;
    int rebufferCount;
    int rapidShortStallCount;
    int livelockNudgeCount;
    long lastLivelockNudgeMs;
    volatile boolean forceHevcFallbackForDv;
    boolean httpExpiryRetryAttempted;
    private boolean loggedMediaTracks;
    long lastRebufferStartMs;

    boolean isBuffering() {
        return bufferingActive;
    }
    final java.util.concurrent.atomic.AtomicLong transferredBytesTotal =
            new java.util.concurrent.atomic.AtomicLong(0L);
    volatile boolean transferCounterInstalled;
    long lastRateBytesSample;
    long lastRateTimeMs;
    volatile long lastMeasuredBytesPerSec = -1L;
    volatile boolean readySent;
    private boolean unsupportedVideo, hdrVideo, unsupportedDvProfile5;
    volatile boolean released;
    int preparation;
    volatile RequestScope probeScope;
    long prepareStarted, firstFrameMs = -1, firstByteMs = -1, tracksReadyMs = -1;
    String lastError = "";
    String videoDecoder = "", audioDecoder = "";
    volatile long totalDroppedVideoFrames = 0L;
    private final VideoDecoderInitFailure videoInitFailure = new VideoDecoderInitFailure();
    final DecoderStartupStall decoderStartupStall = new DecoderStartupStall();
    final Runnable checkDecoderStartup = this::checkDecoderStartup;
    final Runnable checkDvBlackScreen = this::checkDvBlackScreen;

    private void checkDvBlackScreen() {
        KinoMovieBufferingAndDecoderMonitor.checkDvBlackScreen(this);
    }
    boolean hardwareInitFailed;

    /** Keep only the last failed candidate in this preparation. No exception text or media data. */
    static final class VideoDecoderInitFailure {
        String name = "", code = "";

        void clear() {
            name = code = "";
        }

        void record(String decoderName, String diagnostic, Throwable cause) {
            name =
                    decoderName != null
                                    && decoderName.length() <= 128
                                    && decoderName.matches("(?i)(omx|c2)(\\.[a-z0-9_-]+){2,}")
                            ? decoderName
                            : "unknown";
            if (diagnostic != null
                    && diagnostic.length() <= 48
                    && diagnostic.matches(
                            "android\\.media\\.MediaCodec\\.error_(neg_)?[0-9]{1,10}"))
                code = diagnostic;
            else if (cause instanceof android.media.MediaCodec.CodecException) code = "codec_error";
            else if (cause instanceof IllegalArgumentException) code = "invalid_argument";
            else if (cause instanceof IllegalStateException) code = "invalid_state";
            else if (cause instanceof SecurityException) code = "security_error";
            else if (cause instanceof java.io.IOException) code = "io_error";
            else code = "init_failed";
        }
    }

    static final class DecoderStartupStall {
        private long stalledSince = -1;
        boolean reported;

        boolean observe(long now, boolean eligible, boolean loading, long bufferedMs) {
            if (com.poixtig.kino.media.KinoStallRecoveryPolicy.shouldResetDecoderStall(
                    eligible, loading, bufferedMs)) {
                stalledSince = -1;
                return false;
            }
            if (stalledSince < 0) stalledSince = now;
            if (reported
                    || !com.poixtig.kino.media.KinoStallRecoveryPolicy.isDecoderStartupStalled(
                            now, stalledSince)) return false;
            reported = true;
            return true;
        }

        void reset() {
            stalledSince = -1;
            reported = false;
        }
    }

    private void checkDecoderStartup() {
        KinoMovieBufferingAndDecoderMonitor.checkDecoderStartup(this);
    }

    private static boolean isSoftwareVideoDecoderName(String name) {
        return KinoMoviePlayerDiagnostics.isSoftwareVideoDecoderName(name);
    }

    int lastHttpStatus, lastErrorTrack;
    volatile boolean lastTlsError;
    volatile Surface currentSurface;
    private volatile boolean firstFrameRenderedOnCurrentSurface;
    private volatile Boolean hasVideoTrack;
    volatile OnVideoOutputListener videoOutputListener;
    org.json.JSONObject options = new org.json.JSONObject();
    DefaultMediaSourceFactory mediaSourceFactory;
    androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory directMovieFactory;
    androidx.media3.datasource.DataSource.Factory subtitleDataSourceFactory;
    final boolean televisionSubtitles;
    String mediaMime;
    volatile String activeIsoMountedUrl;
    boolean explicitMediaMime;
    boolean ambiguousMediaName;
    boolean hlsFallbackAttempted;
    boolean isoFallbackAttempted;
    boolean isoSafeTsFallbackAttempted;
    int isoStuckRecoveryCount;
    boolean netdiskStuckFallbackAttempted;
    long lastSeekElapsedMs;
    int seekErrorRecoveryCount;
    static int lookupIsoFallbackLevel(String mountedUrl, Uri sourceUri) {
        return KinoBluRaySeekSupport.lookupIsoFallbackLevel(mountedUrl, sourceUri);
    }

    static void rememberIsoFallbackLevelAll(String mountedUrl, Uri sourceUri, int level) {
        KinoBluRaySeekSupport.rememberIsoFallbackLevelAll(mountedUrl, sourceUri, level);
    }

    static boolean isStuckPlayerThrowable(Throwable error) {
        return KinoBluRaySeekSupport.isStuckPlayerThrowable(error);
    }
    volatile boolean disableChunkReadAhead;
    volatile boolean inProcessProxySpeed;
    volatile boolean isoUpstreamProxySpeed;
    volatile boolean rustUpstreamProxySpeed;
    final boolean ijkMode;

    public interface OnVideoOutputListener {
        void onFileOpened(MoviePlayer player);

        void onVideoTrackPresence(MoviePlayer player, boolean hasVideoTrack);

        void onFirstFrameRendered(MoviePlayer player, Surface surface, long firstFrameMs);

        void onVideoOutputUnconfirmed(MoviePlayer player, String reason);

        default void onVideoDecoderStartupStalled(MoviePlayer player) {}

        default void onVideoOutputConfigured(
                MoviePlayer player, Surface surface, boolean configured) {}
    }

    public void setOnVideoOutputListener(OnVideoOutputListener listener) {
        this.videoOutputListener = listener;
    }

    static boolean matchesRenderedOutput(Object output, Object expectedSurface) {
        return expectedSurface != null && output == expectedSurface;
    }

    protected final void notifyFileOpened() {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released) listener.onFileOpened(MoviePlayer.this);
                    });
        }
    }

    protected final void notifyVideoTrackPresence(final boolean hasVideo) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released) listener.onVideoTrackPresence(MoviePlayer.this, hasVideo);
                    });
        }
    }

    protected final void notifyFirstFrameRendered(final Surface surface, final long elapsedMs) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released) {
                            listener.onFirstFrameRendered(MoviePlayer.this, surface, elapsedMs);
                        }
                    });
        }
    }

    protected final void notifyVideoOutputUnconfirmed(final String reason) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released) listener.onVideoOutputUnconfirmed(MoviePlayer.this, reason);
                    });
        }
    }

    protected final void notifyVideoOutputConfigured(
            final Surface surface, final boolean configured) {
        if (released) return;
        final OnVideoOutputListener listener = videoOutputListener;
        if (listener != null) {
            main.post(
                    () -> {
                        if (!released) {
                            listener.onVideoOutputConfigured(MoviePlayer.this, surface, configured);
                        }
                    });
        }
    }

    public boolean isLastErrorTls() {
        return lastTlsError;
    }

    public Boolean hasConfirmedVideoTrack() {
        return hasVideoTrack;
    }

    public boolean hasRenderedFirstFrameOnCurrentSurface() {
        return firstFrameRenderedOnCurrentSurface;
    }

    public String videoOutputStateName() {
        if (Boolean.FALSE.equals(hasVideoTrack)) return "AUDIO_ONLY";
        if (firstFrameRenderedOnCurrentSurface) return "FIRST_FRAME_RENDERED";
        if (readySent) return "DECODER_PREPARED";
        return "NONE";
    }

    public interface OnHdrChangedListener {
        void onHdrChanged(boolean hdr);
    }

    public interface OnBufferingListener {
        void onBufferingChanged(boolean buffering, int percent);
    }

    public void setOnBufferingListener(OnBufferingListener listener) {
        this.bufferingListener = listener;
    }

    protected final void markBaseReleased() {
        released = true;
    }

    protected void notifyBufferingChanged(final boolean buffering, final int percent) {
        KinoMovieBufferingAndDecoderMonitor.notifyBufferingChanged(this, buffering, percent);
    }

    public long networkSpeedBytesPerSec() {
        return KinoMovieBufferingAndDecoderMonitor.networkSpeedBytesPerSec(this);
    }

    public interface SubtitleListener {
        void text(CharSequence text);
    }

    SubtitleListener subtitleListener;

    public interface CueListener {
        void cues(androidx.media3.common.text.CueGroup group);
    }

    CueListener cueListener;

    public static MoviePlayer createIjk(Context context) {
        return new MoviePlayer(context, true, -1, true);
    }

    public MoviePlayer(Context context) {
        this(context, true, -1, false);
    }

    public MoviePlayer(Context context, int decoderMode) {
        this(context, true, decoderMode, false);
    }

    public MoviePlayer(Context context, int decoderMode, boolean forceIjk) {
        this(context, true, decoderMode, forceIjk);
    }

    protected MoviePlayer(Context context, boolean initializeExo) {
        this(context, initializeExo, -1, false);
    }

    private MoviePlayer(
            Context context, boolean initializeExo, int requestedDecoder, boolean forceIjk) {
        this.context = context.getApplicationContext();
        televisionSubtitles =
                context instanceof MainActivity && ((MainActivity) context).isTvDevice();
        this.ijkMode = forceIjk;
        if (!initializeExo) return;
        onMain(
                () -> {
                    android.content.SharedPreferences initialPrefs =
                            this.context.getSharedPreferences(Prefs.FILE, 0);
                    int userDecoder = initialPrefs.getInt(Prefs.DECODER_MODE, 0);
                    int decoderMode =
                            requestedDecoder >= 0
                                    ? requestedDecoder
                                    : (this.ijkMode && userDecoder == 0 ? 3 : userDecoder);
                    audioEffects =
                            new TvAudioEffectProcessor(
                                    initialPrefs.getInt(Prefs.AUDIO_EFFECT, 0),
                                    initialPrefs.getInt(Prefs.LOUDNESS_BOOST, 0));
                    DecoderRenderersFactory renderers =
                            new DecoderRenderersFactory(this.context, decoderMode, audioEffects);
                    activeRenderers = renderers;
                    renderers.setMediaCodecSelector(
                            (mime, secure, tunneling) -> {
                                String effectiveMime =
                                        (forceHevcFallbackForDv
                                                        && MimeTypes.VIDEO_DOLBY_VISION.equals(mime))
                                                ? MimeTypes.VIDEO_H265
                                                : mime;
                                java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>
                                        raw =
                                                new java.util.ArrayList<>(
                                                        androidx.media3.exoplayer.mediacodec
                                                                .MediaCodecUtil.getDecoderInfos(
                                                                effectiveMime, secure, tunneling));
                                if (MimeTypes.AUDIO_E_AC3_JOC.equals(mime)) {
                                    for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo eac3 :
                                            androidx.media3.exoplayer.mediacodec.MediaCodecUtil
                                                    .getDecoderInfos(
                                                            MimeTypes.AUDIO_E_AC3,
                                                            secure,
                                                            tunneling)) {
                                        boolean exists = false;
                                        for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo c :
                                                raw) {
                                            if (c.name.equals(eac3.name)) {
                                                exists = true;
                                                break;
                                            }
                                        }
                                        if (!exists) raw.add(eac3);
                                    }
                                }
                                // Audio FFmpeg fallback filtering runs inside
                                // DecoderRenderersFactory.buildAudioRenderers where full Format
                                // (cryptoType/drmInitData) and AudioSink PCM support are known.
                                if (mime.startsWith("video/") && decoderMode != 2) {
                                    raw = DecoderRenderersFactory.prioritizeHardwareDecoders(raw);
                                }
                                if (decoderMode == 0 || decoderMode == 3) return raw;
                                java.util.List<androidx.media3.exoplayer.mediacodec.MediaCodecInfo>
                                        selected = new java.util.ArrayList<>();
                                for (androidx.media3.exoplayer.mediacodec.MediaCodecInfo codec :
                                        raw)
                                    if (!mime.startsWith("video/")
                                            || (decoderMode == 2
                                                    ? DecoderRenderersFactory.isSoftwareCodec(codec)
                                                    : (!DecoderRenderersFactory.isSoftwareCodec(
                                                                    codec)
                                                            && codec.hardwareAccelerated)))
                                        selected.add(codec);
                                return selected.isEmpty() ? raw : selected;
                            });
                    android.content.SharedPreferences initSp =
                            this.context.getSharedPreferences(Prefs.FILE, 0);
                    int userBufferSec = initSp.getInt(Prefs.BUFFER_SECONDS, 50);
                    MediaDiskCache.setTransportModePref(
                            initSp.getInt(Prefs.NETDISK_TRANSPORT_MODE, 0));
                    int baseMemClassMb = 128;
                    int largeMemClassMb = 128;
                    int memoryClassMb = 128;
                    boolean lowRamDevice = false;
                    try {
                        android.app.ActivityManager am =
                                (android.app.ActivityManager)
                                        this.context.getSystemService(Context.ACTIVITY_SERVICE);
                        if (am != null) {
                            baseMemClassMb = am.getMemoryClass();
                            largeMemClassMb = am.getLargeMemoryClass();
                            lowRamDevice = am.isLowRamDevice();
                            memoryClassMb =
                                    lowRamDevice
                                            ? baseMemClassMb
                                            : Math.max(baseMemClassMb, largeMemClassMb);
                        }
                    } catch (Throwable ignored) {
                    }
                    LoadControlProfile loadProfile =
                            resolveLoadControlProfile(
                                    memoryClassMb, lowRamDevice, userBufferSec, this.ijkMode);
                    loadControl = new TvExoLoadControl(loadProfile, memoryClassMb, lowRamDevice);
                    AppLog.i(
                            "MoviePlayer",
                            "BufferProfile mem="
                                    + baseMemClassMb
                                    + "/"
                                    + largeMemClassMb
                                    + "MB lowRam="
                                    + lowRamDevice
                                    + " target="
                                    + (loadProfile.targetBufferBytes / (1024 * 1024))
                                    + "MiB start="
                                    + loadProfile.startBufferMs
                                    + "ms rebuf="
                                    + loadProfile.rebufferMs
                                    + "ms");
                    exo =
                            com.poixtig.kino.media.KinoMedia3Tuning.applyTvPlaybackTuning(
                                            new ExoPlayer.Builder(this.context, renderers)
                                                    .setVideoChangeFrameRateStrategy(
                                                            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                                                    .setDetachSurfaceTimeoutMs(4_000L)
                                                    .setLoadControl(loadControl)
                                                    .setLooper(Looper.getMainLooper()),
                                            this.ijkMode)
                                    .build();
                    androidx.media3.exoplayer.trackselection.DefaultTrackSelector.Parameters.Builder
                            trackParams =
                                    new androidx.media3.exoplayer.trackselection
                                                    .DefaultTrackSelector.Parameters.Builder(
                                                    this.context)
                                            .setExceedRendererCapabilitiesIfNecessary(true)
                                            .setExceedVideoConstraintsIfNecessary(true)
                                            .setExceedAudioConstraintsIfNecessary(true)
                                            .setPreferredTextLanguages(
                                                    "zh-Hans", "zh-CN", "zh", "zho", "chi",
                                                    "zh-Hant", "zh-TW");
                    android.content.SharedPreferences sp =
                            this.context.getSharedPreferences(Prefs.FILE, 0);
                    int audioPrefMode = sp.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0);
                    trackParams.setPreferredAudioRoleFlags(C.ROLE_FLAG_MAIN);
                    if (audioPrefMode == SubtitlePreferenceStore.AUDIO_PREF_CHINESE) {
                        trackParams.setPreferredAudioLanguages(
                                "zh-Hans", "zh-CN", "zh", "zho", "chi", "cmn");
                    }
                    if (sp.getBoolean(Prefs.PREFER_AAC, false)) {
                        trackParams.setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC);
                    }
                    if (!this.ijkMode && sp.getBoolean(Prefs.TUNNELED_PLAYBACK, false))
                        trackParams.setTunnelingEnabled(true);
                    exo.setTrackSelectionParameters(trackParams.build());
                    exo.setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC);
                    exo.addAnalyticsListener(
                            new androidx.media3.exoplayer.analytics.AnalyticsListener() {
                                @Override
                                public void onVideoDecoderInitialized(
                                        EventTime time,
                                        String name,
                                        long completed,
                                        long duration) {
                                    videoDecoder = name;
                                    if (hardwareInitFailed && isSoftwareVideoDecoderName(name)) {
                                        main.removeCallbacks(checkDecoderStartup);
                                        main.postDelayed(checkDecoderStartup, 2000);
                                    }
                                }

                                @Override
                                public void onVideoDecoderReleased(EventTime time, String name) {
                                    if (name.equals(videoDecoder)) {
                                        videoDecoder = "";
                                        main.removeCallbacks(checkDecoderStartup);
                                        decoderStartupStall.stalledSince = -1;
                                    }
                                }

                                @Override
                                public void onVideoCodecError(EventTime time, Exception error) {
                                    if (released
                                            || !(error instanceof DecoderInitializationException))
                                        return;
                                    DecoderInitializationException failure =
                                            (DecoderInitializationException) error;
                                    if (failure.codecInfo != null) {
                                        videoInitFailure.record(
                                                failure.codecInfo.name,
                                                failure.diagnosticInfo,
                                                failure.getCause());
                                        if (failure.codecInfo.hardwareAccelerated)
                                            hardwareInitFailed = true;
                                    }
                                }

                                @Override
                                public void onAudioDecoderInitialized(
                                        EventTime time,
                                        String name,
                                        long completed,
                                        long duration) {
                                    audioDecoder = name;
                                }

                                @Override
                                public void onDroppedVideoFrames(
                                        EventTime time, int droppedFrames, long elapsedMs) {
                                    if (droppedFrames > 0) {
                                        totalDroppedVideoFrames += droppedFrames;
                                    }
                                }

                                @Override
                                public void onRenderedFirstFrame(
                                        EventTime time, Object output, long renderTimeMs) {
                                    if (released) return;
                                    Surface expected = currentSurface;
                                    if (!matchesRenderedOutput(output, expected)) return;
                                    long elapsed =
                                            prepareStarted > 0L
                                                    ? Math.max(
                                                            0L,
                                                            android.os.SystemClock.elapsedRealtime()
                                                                    - prepareStarted)
                                                    : 0L;
                                    com.poixtig.kino.media.KinoIsoEngine.setStartupTimeoutListener(null);
                                    com.poixtig.kino.media.KinoIsoEngine.onIsoFirstFrameRendered();
                                    if (!firstFrameRenderedOnCurrentSurface) {
                                        com.poixtig.kino.media.KinoPlaybackStageTracker.clearStage();
                                        if (firstByteMs < 0L && prepareStarted > 0L) {
                                            firstByteMs = Math.min(elapsed, tracksReadyMs >= 0L ? tracksReadyMs : elapsed);
                                        }
                                        AppLog.i(
                                                "PlaybackMetrics",
                                                com.poixtig.kino.media.KinoNetdiag.formatStartupMilestones(
                                                                firstByteMs, tracksReadyMs, elapsed)
                                                        + " vdec="
                                                        + (videoDecoder == null ? "-" : videoDecoder)
                                                        + " adec="
                                                        + (audioDecoder == null ? "-" : audioDecoder));
                                    }
                                    if (firstFrameMs < 0L) {
                                        firstFrameMs = elapsed;
                                    }
                                    firstFrameRenderedOnCurrentSurface = true;
                                    notifyFirstFrameRendered(expected, firstFrameMs);
                                }
                            });
                    exo.addListener(
                            new Player.Listener() {
                                @Override
                                public void onPlayWhenReadyChanged(
                                        boolean playWhenReady, int reason) {
                                    notifyPlayIntent(playWhenReady);
                                }

                                @Override
                                public void onPositionDiscontinuity(
                                        Player.PositionInfo oldPosition,
                                        Player.PositionInfo newPosition,
                                        int reason) {
                                    if (!released
                                            && (reason == Player.DISCONTINUITY_REASON_SEEK
                                                    || reason
                                                            == Player
                                                                    .DISCONTINUITY_REASON_SEEK_ADJUSTMENT)) {
                                        exoSeekDiscontinuitySeen = true;
                                        lastUserSeekMs = android.os.SystemClock.elapsedRealtime();
                                        if (exo != null
                                                && exo.getPlaybackState() == Player.STATE_READY) {
                                            confirmSeekCompleted(exoPendingSeekGen);
                                        }
                                        observeSeekPosition(newPosition.positionMs);
                                    }
                                }

                                @Override
                                public void onPlaybackStateChanged(int state) {
                                    if (released) return;
                                    if (state == Player.STATE_BUFFERING && readySent) {
                                        notifyBufferingChanged(true, -1);
                                    } else if (state == Player.STATE_READY) {
                                        com.poixtig.kino.media.KinoIsoEngine.setStartupTimeoutListener(null);
                                        com.poixtig.kino.media.KinoIsoEngine.onIsoFirstFrameRendered();
                                        loadControl.finishInitialTransfer();
                                        if (exoSeekDiscontinuitySeen
                                                && exoPendingSeekGen > completedSeekGeneration()) {
                                            confirmSeekCompleted(exoPendingSeekGen);
                                        }
                                        if (bufferingActive) {
                                            notifyBufferingChanged(false, 100);
                                        }
                                        maybeStartAheadPrefetcher();
                                        startNetdiagTicker();
                                        if (!readySent && !unsupportedVideo) {
                                            readySent = true;
                                            notifyFileOpened();
                                            if (preparedListener != null)
                                                preparedListener.onPrepared(MoviePlayer.this);
                                        }
                                    } else if (state == Player.STATE_ENDED) {
                                        stopAheadPrefetcher();
                                        if (bufferingActive) {
                                            notifyBufferingChanged(false, 100);
                                        }
                                        if (completionListener != null)
                                            completionListener.onCompletion(MoviePlayer.this);
                                    }
                                }

                                @Override
                                public void onTracksChanged(androidx.media3.common.Tracks tracks) {
                                    if (!loggedMediaTracks && tracks != null && !tracks.getGroups().isEmpty()) {
                                        loggedMediaTracks = true;
                                        if (tracksReadyMs < 0L && prepareStarted > 0L) {
                                            tracksReadyMs =
                                                    Math.max(
                                                            0L,
                                                            android.os.SystemClock.elapsedRealtime()
                                                                    - prepareStarted);
                                            if (firstByteMs < 0L) firstByteMs = tracksReadyMs;
                                        }
                                        logMediaTrackSummary(tracks);
                                        maybePreferCompatible32BitAudio(tracks);
                                        if (activeKcacheUrl != null) {
                                            long sumBps = 0L;
                                            for (androidx.media3.common.Tracks.Group tg : tracks.getGroups()) {
                                                int tt = tg.getType();
                                                if (tt != C.TRACK_TYPE_VIDEO && tt != C.TRACK_TYPE_AUDIO) continue;
                                                for (int ti = 0; ti < tg.length; ti++) {
                                                    if (tg.isTrackSelected(ti)) {
                                                        int br = tg.getTrackFormat(ti).bitrate;
                                                        if (br > 0) sumBps += br;
                                                    }
                                                }
                                            }
                                            if (sumBps > 0L) {
                                                MediaDiskCache dc = MediaDiskCache.currentInstance();
                                                if (dc != null) dc.configureBitrate(activeKcacheUrl, sumBps);
                                                if (activeRustStreamUrl != null) {
                                                    com.poixtig.kino.media.KinoRustStreamEngine
                                                            .updateBitrateByUrl(
                                                                    activeRustStreamUrl, sumBps);
                                                }
                                            }
                                        }
                                    }
                                    boolean video = false,
                                            supported = false,
                                            hasText = false,
                                            hasAudio = false;
                                    boolean detectedHdr = false, detectedDvP5 = false;
                                    for (androidx.media3.common.Tracks.Group group :
                                            tracks.getGroups())
                                        if (group.getType() == C.TRACK_TYPE_TEXT
                                                && group.length > 0) {
                                            hasText = true;
                                        } else if (group.getType() == C.TRACK_TYPE_AUDIO
                                                && group.length > 0) {
                                            hasAudio = true;
                                        } else if (group.getType() == C.TRACK_TYPE_VIDEO) {
                                            video = true;
                                            supported |=
                                                    group.isSupported(true) || group.isSelected();
                                            for (int i = 0; i < group.length; i++) {
                                                androidx.media3.common.Format f =
                                                        group.getTrackFormat(i);
                                                if (DecoderRenderersFactory.isDolbyVisionProfile5(
                                                        f)) {
                                                    detectedDvP5 = true;
                                                }
                                                if (group.isTrackSelected(i)
                                                        && (androidx.media3.common.ColorInfo
                                                                        .isTransferHdr(f.colorInfo)
                                                                || MimeTypes.VIDEO_DOLBY_VISION
                                                                        .equals(
                                                                                f.sampleMimeType))) {
                                                    detectedHdr = true;
                                                }
                                            }
                                        }
                                    if (!tracks.getGroups().isEmpty()) {
                                        hasVideoTrack = Boolean.valueOf(video);
                                        notifyVideoTrackPresence(video);
                                    }
                                    if (hasText && textTracksChangedListener != null) {
                                        textTracksChangedListener.onTextTracksChanged();
                                    }
                                    if (hasAudio && audioTracksChangedListener != null) {
                                        audioTracksChangedListener.onAudioTracksChanged();
                                    }
                                    if (detectedDvP5
                                            && activeRenderers != null
                                            && activeRenderers.dvProfile5GlFallbackActive
                                            && currentSurface != null
                                            && dvToneMapSurface == null) {
                                        exo.setVideoSurface(resolveOutputSurface(currentSurface));
                                    }
                                    if (hdrVideo != detectedHdr) {
                                        hdrVideo = detectedHdr;
                                        if (hdrChangedListener != null) {
                                            hdrChangedListener.onHdrChanged(hdrVideo);
                                        }
                                    }
                                    if (video && !supported && !unsupportedVideo) {
                                        unsupportedVideo = true;
                                        unsupportedDvProfile5 = detectedDvP5;
                                        lastError = "ERROR_CODE_DECODING_FORMAT_UNSUPPORTED";
                                        lastErrorTrack = C.TRACK_TYPE_VIDEO;
                                        exo.pause();
                                        if (errorListener != null)
                                            errorListener.onError(
                                                    MoviePlayer.this,
                                                    PlaybackException
                                                            .ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                                                    0);
                                    }
                                }

                                @Override
                                public void onVideoSizeChanged(VideoSize size) {
                                    if (!released && sizeListener != null)
                                        sizeListener.onVideoSizeChanged(
                                                MoviePlayer.this,
                                                Math.round(size.width * size.pixelWidthHeightRatio),
                                                size.height);
                                }

                                @Override
                                public void onPlayerError(PlaybackException error) {
                                    KinoMovieErrorRecovery.onPlayerError(MoviePlayer.this, error);
                                }

                                @Override
                                public void onCues(androidx.media3.common.text.CueGroup group) {
                                    if (cueListener != null) cueListener.cues(group);
                                    if (subtitleListener != null) {
                                        StringBuilder text = new StringBuilder();
                                        for (androidx.media3.common.text.Cue cue : group.cues)
                                            if (cue.text != null) {
                                                if (text.length() > 0) text.append('\n');
                                                text.append(cue.text);
                                            }
                                        subtitleListener.text(text);
                                    }
                                }
                            });
                    return null;
                });
    }

    public void configureDefaultAudio() {
        setAudioAttributes(
                new android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build());
    }

    void bindSubtitles(final SubtitleOverlayView view, final SubtitleListener textCallback) {
        setCuesListener(
                group -> {
                    if (view != null) {
                        view.setCues(group.cues);
                    }
                    if (textCallback != null) {
                        StringBuilder sb = new StringBuilder();
                        for (androidx.media3.common.text.Cue cue : group.cues) {
                            if (cue != null && cue.text != null && cue.text.length() > 0) {
                                if (sb.length() > 0) sb.append('\n');
                                sb.append(cue.text);
                            }
                        }
                        textCallback.text(sb.toString());
                    }
                });
    }

    public void setAudioAttributes(android.media.AudioAttributes attributes) {
        onMain(
                () -> {
                    check();
                    exo.setAudioAttributes(
                            new androidx.media3.common.AudioAttributes.Builder()
                                    .setUsage(attributes.getUsage())
                                    .setContentType(attributes.getContentType())
                                    .build(),
                            true);
                    return null;
                });
    }

    public void setDataSource(Context unused, Uri uri, Map<String, String> headers) {
        onMain(
                () -> {
                    check();
                    stopAheadPrefetcher();
                    String uriStr = uri != null ? uri.toString() : null;
                    this.activeKcacheUrl =
                            uriStr != null && uriStr.contains("/kcache/") ? uriStr : null;
                    this.activeRustStreamUrl =
                            com.poixtig.kino.media.KinoRustStreamEngine.isRustStreamUrl(uriStr)
                                    ? uriStr
                                    : null;
                    try {
                        com.poixtig.kino.media.KinoIsoEngine.setPlanCacheDir(
                                new java.io.File(this.context.getFilesDir(), "iso-plans"));
                    } catch (Throwable ignored) {
                    }
                    this.uri = uri;
                    this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(headers));
                    return null;
                });
    }

    private Surface resolveOutputSurface(Surface displaySurface) {
        if (displaySurface == null || !displaySurface.isValid()) {
            releaseDvToneMapSurface();
            return displaySurface;
        }
        if (activeRenderers != null && activeRenderers.dvProfile5GlFallbackActive) {
            if (dvToneMapSurface == null) {
                dvToneMapSurface = DvProfile5GlToneMapSurface.create(displaySurface);
            }
            if (dvToneMapSurface != null && dvToneMapSurface.getInputSurface() != null) {
                return dvToneMapSurface.getInputSurface();
            }
        }
        return displaySurface;
    }

    void releaseDvToneMapSurface() {
        DvProfile5GlToneMapSurface pipe = dvToneMapSurface;
        dvToneMapSurface = null;
        if (pipe != null) {
            pipe.release();
        }
    }

    public void setSurface(Surface surface) {
        onMain(
                () -> {
                    if (released || exo == null) {
                        if (surface == null) {
                            currentSurface = null;
                            firstFrameRenderedOnCurrentSurface = false;
                            return null;
                        }
                        check();
                    }
                    if (surface != currentSurface) {
                        releaseDvToneMapSurface();
                        currentSurface = surface;
                        firstFrameRenderedOnCurrentSurface = false;
                    }
                    exo.setVideoSurface(resolveOutputSurface(surface));
                    return null;
                });
    }

    public void setSurfaceSize(int width, int height) {}

    public void setOnPreparedListener(OnPreparedListener listener) {
        onMain(
                () -> {
                    preparedListener = listener;
                    return null;
                });
    }

    public void setOnCompletionListener(OnCompletionListener listener) {
        onMain(
                () -> {
                    completionListener = listener;
                    return null;
                });
    }

    public void setOnVideoSizeChangedListener(OnVideoSizeChangedListener listener) {
        onMain(
                () -> {
                    sizeListener = listener;
                    return null;
                });
    }

    public void setOnErrorListener(OnErrorListener listener) {
        onMain(
                () -> {
                    errorListener = listener;
                    return null;
                });
    }

    public void setOnHdrChangedListener(OnHdrChangedListener listener) {
        if (exo == null) return;
        onMain(
                () -> {
                    hdrChangedListener = listener;
                    if (listener != null && hdrVideo) {
                        listener.onHdrChanged(true);
                    }
                    return null;
                });
    }

    /** Only an already selected, clear SDR video track may supply a watched-episode tile. */
    boolean canRememberVisibleFrame() {
        if (exo == null) return false;
        return onMain(
                () -> {
                    if (released || exo.isCurrentMediaItemLive() || hdrVideo) return false;
                    androidx.media3.common.Format f = exo.getVideoFormat();
                    MediaItem current = exo.getCurrentMediaItem();
                    return current != null
                            && current.localConfiguration != null
                            && current.localConfiguration.drmConfiguration == null
                            && f != null
                            && f.width > 0
                            && f.height > 0
                            && f.drmInitData == null
                            && f.cryptoType == androidx.media3.common.C.CRYPTO_TYPE_NONE
                            && !androidx.media3.common.ColorInfo.isTransferHdr(f.colorInfo)
                            && !MimeTypes.VIDEO_DOLBY_VISION.equals(f.sampleMimeType);
                });
    }

    public float getVideoFrameRate() {
        if (exo == null) return 0f;
        try {
            androidx.media3.common.Format vf = exo.getVideoFormat();
            return (vf != null && vf.frameRate > 0f) ? vf.frameRate : 0f;
        } catch (Throwable ignored) {
            return 0f;
        }
    }

    public boolean isHdrVideo() {
        if (exo == null) return false;
        return onMain(
                () -> {
                    if (released) return false;
                    if (hdrVideo) return true;
                    androidx.media3.common.Format vf = exo.getVideoFormat();
                    return vf != null
                            && (androidx.media3.common.ColorInfo.isTransferHdr(vf.colorInfo)
                                    || MimeTypes.VIDEO_DOLBY_VISION.equals(vf.sampleMimeType));
                });
    }

    public boolean isUnsupportedDolbyVisionProfile5() {
        if (exo == null) return false;
        return onMain(() -> unsupportedDvProfile5);
    }

    public String activeVideoMimeType() {
        if (exo == null) return "";
        return onMain(
                () -> {
                    if (released) return "";
                    androidx.media3.common.Format vf = exo.getVideoFormat();
                    return vf != null && vf.sampleMimeType != null ? vf.sampleMimeType : "";
                });
    }

    private static final java.util.regex.Pattern DV_WORD_PATTERN =
            java.util.regex.Pattern.compile("(?i)(?:^|[^a-z0-9])dv(?:$|[^a-z0-9])");
    private static final java.util.regex.Pattern HDR_WORD_PATTERN =
            java.util.regex.Pattern.compile("(?i)(?:^|[^a-z0-9])hdr(?:$|[^a-z0-9])");

    /**
     * Detects when a pure Dolby Vision (typically Netflix Profile 5 IPT-PQ-C2) netdisk source is
     * being played via an H.264 cloud-transcoded fallback stream, which commonly bakes green/purple
     * color distortion into the transcoded frames because server-side transcoders omit Profile 5
     * IPT reshaping. Hybrid DV+HDR10 streams carry an HDR10 base layer and are excluded.
     */
    static boolean looksLikeTranscodedDolbyVisionColorRisk(
            String episodeName, String lineName, String actualVideoMime) {
        return com.poixtig.kino.media.KinoHdrPolicy.looksLikeTranscodedDolbyVisionColorRisk(
                episodeName, lineName, actualVideoMime);
    }

    public void setOptions(org.json.JSONObject metadata) {
        onMain(
                () -> {
                    options = new org.json.JSONObject(metadata.toString());
                    return null;
                });
    }

    static final int PROBE_BUDGET_MS = MediaContentProbe.BUDGET_MS;
    static final int PROBE_MAX_BYTES = MediaContentProbe.MAX_BYTES;

    private static Map<String, String> sanitizeHeadersForAddress(
            Uri address, Map<String, String> sourceHeaders) {
        return KinoMediaCodecFormatter.sanitizeHeadersForAddress(address, sourceHeaders);
    }

    /** Arm Media3 before buffering so audio focus and the playback clock are ready at STATE_READY. */
    void prepareForForegroundVod(boolean startWhenReady) {
        if (startWhenReady && exo != null) {
            exo.setPlayWhenReady(true);
        }
        prepareAsync();
    }

    public void prepareAsync() {
        onMain(
                () -> {
                    check();
                    if (uri == null) throw new IllegalStateException("No media item");
                    final int ticket = ++preparation;
                    RequestScope previousScope = probeScope;
                    if (previousScope != null) previousScope.cancel();
                    final RequestScope scope = new RequestScope();
                    probeScope = scope;
                    final Uri address = uri;
                    final Map<String, String> requestHeaders =
                            sanitizeHeadersForAddress(address, headers);
                    final String epName =
                            options.optString("_episodeName", "").toLowerCase(Locale.ROOT);
                    final boolean isLive = options.optBoolean("live", false);
                    readySent = false;
                    videoDecoder = "";
                    videoInitFailure.clear();
                    hardwareInitFailed = false;
                    decoderStartupStall.reset();
                    main.removeCallbacks(checkDecoderStartup);
                    resetSeekClockState();
                    exoPendingSeekGen = 0L;
                    exoSeekDiscontinuitySeen = false;
                    lastUserSeekMs = 0L;
                    rebufferCount = 0;
                    lastRebufferStartMs = 0L;
                    rapidShortStallCount = 0;
                    livelockNudgeCount = 0;
                    if (loadControl != null) {
                        loadControl.adaptiveRebufferMs = 0;
                    }
                    hlsFallbackAttempted = false;
                    isoFallbackAttempted = false;
                    isoSafeTsFallbackAttempted = false;
                    isoStuckRecoveryCount = 0;
                    com.poixtig.kino.media.KinoPlaybackStageTracker.reset();
                    netdiskStuckFallbackAttempted = false;
                    disableChunkReadAhead = false;
                    lastSeekElapsedMs = 0L;
                    seekErrorRecoveryCount = 0;
                    maxKnownDurationMs = 0;
                    prepareStarted = android.os.SystemClock.elapsedRealtime();
                    firstFrameMs = -1;
                    firstByteMs = -1;
                    tracksReadyMs = -1;
                    firstFrameRenderedOnCurrentSurface = false;
                    com.poixtig.kino.media.KinoNetdiag.resetSession();
                    autoSwitched32BitAudio = false;
                    isoUnderSpeedTicks = 0;
                    isoUnderSpeedWarned = false;
                    lastAudioTrackSwitchMs = 0L;
                    hasVideoTrack = null;
                    lastTlsError = false;

                    String declared = MediaOptions.mime(options);
                    String fullLower = address.toString().toLowerCase(Locale.ROOT);
                    // Query tokens and display names are not container signatures.
                    int uriType = Util.inferContentType(address);
                    boolean explicitHls = uriType == C.CONTENT_TYPE_HLS;
                    boolean explicitDash = uriType == C.CONTENT_TYPE_DASH;
                    String fileName = options.optString("fileName", "");
                    boolean disguised =
                            MediaContentProbe.needsSignature(
                                    address.getPath(), epName, fileName, declared);
                    if (!disguised
                            && address.isHierarchical()
                            && address.getEncodedQuery() != null) {
                        disguised =
                                MediaContentProbe.disguisedPath(
                                                address.getQueryParameter("filename"))
                                        || MediaContentProbe.disguisedPath(
                                                address.getQueryParameter("fileName"))
                                        || MediaContentProbe.disguisedPath(
                                                address.getQueryParameter("name"));
                    }
                    ambiguousMediaName = disguised;
                    boolean hintedHls =
                            !disguised
                                    && (explicitHls
                                            || fullLower.contains(".m3u8")
                                            || fullLower.contains("type=m3u8")
                                            || fullLower.contains("format=m3u8")
                                            || fullLower.contains("/hls/"));
                    boolean knownContainer =
                            !hintedHls
                                    && !explicitDash
                                    && !detectKnownContainer(epName, address).isEmpty();
                    boolean cloudOrLocalProxy =
                            !isLive
                                    && !hintedHls
                                    && !explicitDash
                                    && isCloudDriveOrLocalProxyContainer(address, fullLower);
                    boolean isLocalScheme =
                            "file".equalsIgnoreCase(address.getScheme())
                                    || "content".equalsIgnoreCase(address.getScheme());
                    // SAF document IDs can be opaque even when the display name was a video.
                    boolean opaqueDocument =
                            "content".equalsIgnoreCase(address.getScheme())
                                    && !knownContainer
                                    && !explicitHls
                                    && !explicitDash
                                    && declared == null;
                    if (!isLive
                            && (options.optBoolean("_detectedIso", false)
                                    || BlurayIsoProxy.isIsoSource(
                                            address, epName, fileName, declared))) {
                        com.poixtig.kino.core.KinoExecutors.executeIo(
                                () -> {
                                            try {
                                                com.poixtig.kino.media.KinoPlaybackStageTracker.setStage(
                                                        "正在解析蓝光原盘目录…");
                                                String mountedUrl =
                                                        BlurayIsoProxy.mount(
                                                                address, requestHeaders);
                                                if (released
                                                        || scope.cancelled
                                                        || ticket != preparation) {
                                                    BlurayIsoProxy.abort(mountedUrl);
                                                    return;
                                                }
                                                if (!options.optBoolean("_mpvFallback", false)
                                                        && KinoPrepareWatchdog.maybeFastFailIncompatibleIso(
                                                        mountedUrl,
                                                        MpvPlayer.isAvailable(),
                                                        (reason, errCode) -> {
                                                            main.post(
                                                                    () -> {
                                                                        if (released
                                                                                || ticket != preparation) {
                                                                            return;
                                                                        }
                                                                        if (errorListener != null) {
                                                                            errorListener.onError(
                                                                                    MoviePlayer.this,
                                                                                    errCode,
                                                                                    0);
                                                                        }
                                                                    });
                                                            return kotlin.Unit.INSTANCE;
                                                        })) {
                                                    return;
                                                }
                                                activeIsoMountedUrl = mountedUrl;
                                                Uri mountedUri = Uri.parse(mountedUrl);
                                                String isoMime =
                                                        mountedUrl.contains(".vob")
                                                                ? MimeTypes.VIDEO_MPEG
                                                                : MimeTypes.VIDEO_MP2T;
                                                onMain(
                                                        () -> {
                                                            if (released
                                                                    || scope.cancelled
                                                                    || ticket != preparation) {
                                                                BlurayIsoProxy.abort(mountedUrl);
                                                                return null;
                                                            }
                                                            startExoPrepare(
                                                                    mountedUri,
                                                                    Collections.emptyMap(),
                                                                    scope,
                                                                    isoMime,
                                                                    false,
                                                                    ticket);
                                                            return null;
                                                        });
                                            } catch (Throwable err) {
                                                if (released
                                                        || scope.cancelled
                                                        || ticket != preparation) {
                                                    return;
                                                }
                                                String errMsg = err.getMessage() == null ? "" : err.getMessage();
                                                AppLog.w(
                                                        "MoviePlayer",
                                                        "ISO mount failed: " + errMsg,
                                                        null);
                                                onMain(
                                                        () -> {
                                                            if (released
                                                                    || scope.cancelled
                                                                    || ticket != preparation) {
                                                                return null;
                                                            }
                                                            lastError =
                                                                    errMsg.isEmpty()
                                                                            ? "蓝光 ISO 原盘挂载失败，请确认网盘直链支持 Range 分段读取"
                                                                            : ("ISO 原盘挂载失败: " + errMsg);
                                                            if (errorListener != null) {
                                                                errorListener.onError(
                                                                        MoviePlayer.this,
                                                                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                                                                        0);
                                                            }
                                                            return null;
                                                        });
                                            }
                                });
                        return null;
                    }
                    if (!disguised
                            && !opaqueDocument
                            && (isLocalScheme
                                    || isLive
                                    || declared != null
                                    || hintedHls
                                    || explicitDash
                                    || knownContainer
                                    || cloudOrLocalProxy)) {
                        final String fastMime =
                                declared != null
                                        ? declared
                                        : hintedHls
                                                ? MimeTypes.APPLICATION_M3U8
                                                : explicitDash ? MimeTypes.APPLICATION_MPD : null;
                        if (!isLive
                                && com.poixtig.kino.media.NetdiskRangeReadAhead.isLocalThreadProxyUrl(
                                        address.toString())) {
                            com.poixtig.kino.core.KinoExecutors.executeIo(
                                    () -> {
                                        String tuned =
                                                com.poixtig.kino.media.NetdiskRangeReadAhead
                                                        .resolveAdaptiveProxyUrl(
                                                                address.toString(), requestHeaders);
                                        if (scope.cancelled) return;
                                        final Uri tunedUri = Uri.parse(tuned);
                                        main.post(
                                                () ->
                                                        startExoPrepare(
                                                                tunedUri,
                                                                requestHeaders,
                                                                scope,
                                                                fastMime,
                                                                false,
                                                                ticket));
                                    });
                            return null;
                        }
                        startExoPrepare(address, requestHeaders, scope, fastMime, false, ticket);
                        return null;
                    }

                    // Signed URLs, aliases and opaque SAF IDs can hide the actual container.
                    // Read a bounded prefix off the UI thread before selecting a media source.
                    com.poixtig.kino.core.KinoExecutors.executeIo(
                            () -> {
                                        Uri effectiveAddress = address;
                                        if (!isLive
                                                && com.poixtig.kino.media.NetdiskRangeReadAhead
                                                        .isLocalThreadProxyUrl(
                                                                address.toString())) {
                                            String tuned =
                                                    com.poixtig.kino.media.NetdiskRangeReadAhead
                                                            .resolveAdaptiveProxyUrl(
                                                                    address.toString(),
                                                                    requestHeaders);
                                            effectiveAddress = Uri.parse(tuned);
                                        }
                                        final Uri finalAddress = effectiveAddress;
                                        String mime = null;
                                        try {
                                            mime =
                                                    scope.call(
                                                            () ->
                                                                    sniffMime(
                                                                            context,
                                                                            finalAddress,
                                                                            requestHeaders,
                                                                            scope));
                                        } catch (Exception ignored) {
                                        }
                                        if (scope.cancelled) return;
                                        final boolean probed = mime != null;
                                        final String resolvedMime = probed ? mime : declared;
                                        main.post(
                                                () ->
                                                        startExoPrepare(
                                                                finalAddress,
                                                                requestHeaders,
                                                                scope,
                                                                resolvedMime,
                                                                probed,
                                                                ticket));
                            });
                    return null;
                });
    }

    void startExoPrepare(
            Uri address,
            Map<String, String> requestHeaders,
            RequestScope scope,
            String resolvedMime,
            boolean probed,
            int ticket) {
        if (released || (scope != null && scope.cancelled) || ticket != preparation) return;
        try {
            String userAgent =
                    options.optBoolean("live", false) ? Cms.USER_AGENT : defaultUserAgent(context);
            for (Map.Entry<String, String> header : requestHeaders.entrySet())
                if (header.getKey().equalsIgnoreCase("User-Agent")) userAgent = header.getValue();
            String addrHost = address.getHost();
            boolean isLoopbackAddr =
                    "127.0.0.1".equals(addrHost) || "localhost".equalsIgnoreCase(addrHost);
            if (loadControl != null && !readySent) {
                loadControl.adaptiveRebufferMs = 0;
            }
            OkHttpClient client =
                    ijkMode
                            ? mediaHttpClient()
                                    .newBuilder()
                                    .connectTimeout(20, TimeUnit.SECONDS)
                                    .readTimeout(45, TimeUnit.SECONDS)
                                    .build()
                            : (isLoopbackAddr ? loopbackMediaHttpClient() : mediaHttpClient());
            if (options.has("embySession") && requestHeaders.containsKey("X-Emby-Token")) {
                okhttp3.HttpUrl server = okhttp3.HttpUrl.get(address.toString());
                client = client.newBuilder().addNetworkInterceptor(chain -> {
                    okhttp3.Request req = chain.request();
                    okhttp3.HttpUrl dest = req.url();
                    if (!server.scheme().equals(dest.scheme()) || !server.host().equals(dest.host())
                            || server.port() != dest.port()) {
                        req = req.newBuilder().removeHeader("X-Emby-Token").build();
                    }
                    return chain.proceed(req);
                }).build();
            }
            // An in-process proxy can read a cached prefix at memory speed, hiding its uplink.
            final StartupTransferRate startupRate =
                    !ijkMode
                                    && !options.optBoolean("live", false)
                                    && ("http".equalsIgnoreCase(address.getScheme())
                                            || "https".equalsIgnoreCase(address.getScheme()))
                                    && Util.inferContentTypeForUriAndMimeType(address, resolvedMime)
                                            == C.CONTENT_TYPE_OTHER
                                    && !ProxyAddress.isInProcessMediaProxy(address.toString())
                                    && !ProxyAddress.isSourceProxy(address.toString())
                            ? new StartupTransferRate()
                            : null;
            loadControl.startupRate = startupRate;
            androidx.media3.datasource.TransferListener speedTransferListener =
                    new androidx.media3.datasource.TransferListener() {
                        @Override
                        public void onTransferInitializing(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork) {}

                        @Override
                        public void onTransferStart(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork) {
                            if (startupRate != null && isNetwork && address.equals(dataSpec.uri)) {
                                startupRate.open(
                                        source,
                                        dataSpec.position == 0
                                                && dataSpec.length == C.LENGTH_UNSET
                                                && dataSpec.httpMethod
                                                        == androidx.media3.datasource.DataSpec
                                                                .HTTP_METHOD_GET,
                                        StartupTransferRate.fullLength(
                                                source.getResponseHeaders()));
                            }
                        }

                        @Override
                        public void onBytesTransferred(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork,
                                int bytesTransferred) {
                            if (bytesTransferred > 0) {
                                transferredBytesTotal.addAndGet(bytesTransferred);
                                if (startupRate != null && startupRate.observing(source))
                                    startupRate.bytes(
                                            source,
                                            android.os.SystemClock.elapsedRealtime(),
                                            bytesTransferred);
                            }
                        }

                        @Override
                        public void onTransferEnd(
                                androidx.media3.datasource.DataSource source,
                                androidx.media3.datasource.DataSpec dataSpec,
                                boolean isNetwork) {
                            if (startupRate != null) startupRate.end(source);
                        }
                    };
            transferredBytesTotal.set(0L);
            lastRateBytesSample = 0L;
            lastRateTimeMs = 0L;
            lastMeasuredBytesPerSec = -1L;
            String addrStr = address != null ? address.toString() : "";
            boolean inProcessProxy = false;
            boolean isoUpstreamProxy = false;
            try {
                java.net.URI parsedAddr = new java.net.URI(addrStr.trim());
                String scheme = parsedAddr.getScheme();
                String host = parsedAddr.getHost();
                int uriPort = parsedAddr.getPort();
                int activeProxyPort = 9978;
                try {
                    activeProxyPort =
                            Class.forName("com.pilipala.marcomovie.ProxyAddress")
                                    .getDeclaredField("port")
                                    .getInt(null);
                } catch (Throwable ignored) {
                }
                boolean loopbackHost =
                        "127.0.0.1".equals(host)
                                || "localhost".equalsIgnoreCase(host)
                                || "::1".equals(host)
                                || "[::1]".equals(host);
                if ("http".equalsIgnoreCase(scheme)
                        && loopbackHost
                        && activeProxyPort > 0
                        && uriPort == activeProxyPort) {
                    String parsedPath = parsedAddr.getPath();
                    if (parsedPath != null
                            && parsedPath.startsWith("/iso/")
                            && parsedPath.length() > "/iso/".length()) {
                        isoUpstreamProxy = true;
                    } else if (parsedPath != null
                            && parsedPath.startsWith("/kcache/")
                            && parsedPath.length() > "/kcache/".length()) {
                        inProcessProxy = true;
                    } else if ("/hls".equals(parsedPath)) {
                        String rawQuery = parsedAddr.getRawQuery();
                        if (rawQuery != null && !rawQuery.isEmpty()) {
                            for (String pair : rawQuery.split("&")) {
                                int eq = pair.indexOf('=');
                                if (eq > 0
                                        && "sid".equals(pair.substring(0, eq))
                                        && eq + 1 < pair.length()) {
                                    inProcessProxy = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            boolean rustUpstreamProxy =
                    com.poixtig.kino.media.KinoRustStreamEngine.isRustStreamUrl(addrStr);
            inProcessProxySpeed = inProcessProxy;
            isoUpstreamProxySpeed = isoUpstreamProxy;
            rustUpstreamProxySpeed = rustUpstreamProxy;
            transferCounterInstalled =
                    !inProcessProxy
                            && !isoUpstreamProxy
                            && !rustUpstreamProxy
                            && !NetworkSpeedMonitor.isLocalMediaUrl(addrStr);
            if (isoUpstreamProxy) {
                lastRateBytesSample = com.poixtig.kino.media.KinoIsoEngine.totalUpstreamBytes();
                lastRateTimeMs = android.os.SystemClock.elapsedRealtime();
            } else if (rustUpstreamProxy) {
                lastRateBytesSample =
                        com.poixtig.kino.media.KinoRustStreamEngine.totalUpstreamBytes();
                lastRateTimeMs = android.os.SystemClock.elapsedRealtime();
            } else if (inProcessProxy) {
                lastRateBytesSample = MediaDiskCache.totalUpstreamBytes();
                lastRateTimeMs = android.os.SystemClock.elapsedRealtime();
            }
            String routeKind =
                    addrStr.contains("/iso/")
                            ? "iso"
                            : addrStr.contains("/hls")
                                    ? "hls"
                                    : rustUpstreamProxy
                                            ? "rstream"
                                            : addrStr.contains("/kcache/")
                                                    ? "kcache"
                                                    : addrStr.contains("/proxy")
                                                            ? "proxy"
                                                            : "direct";
            String routeHost = "";
            try {
                routeHost = address != null && address.getHost() != null ? address.getHost() : "";
            } catch (Throwable ignored) {
            }
            rapidShortStallCount = 0;
            livelockNudgeCount = 0;
            totalDroppedVideoFrames = 0L;
            httpExpiryRetryAttempted = false;
            loggedMediaTracks = false;
            BluRayTsPayloadReaderFactory.clearLastPmtSummary();
            if (!readySent) {
                forceHevcFallbackForDv = false;
                if (loadControl != null) loadControl.trimAllocator();
            }
            main.removeCallbacks(checkDvBlackScreen);
            main.postDelayed(checkDvBlackScreen, 5500L);
            final int diagTicket = ticket;
            KinoPrepareWatchdog.schedulePrepareDiagnostics(
                    main,
                    diagTicket,
                    activeIsoMountedUrl,
                    new KinoPrepareWatchdog.Host() {
                        @Override
                        public boolean isStillPreparing(int t) {
                            return !released && preparation == t && !readySent;
                        }

                        @Override
                        public boolean isActiveIsoUrl(String isoUrl) {
                            return isoUrl.equals(activeIsoMountedUrl);
                        }

                        @Override
                        public int allocatedMiB() {
                            return loadControl != null
                                    ? loadControl.allocatedBytes() / (1024 * 1024)
                                    : -1;
                        }

                        @Override
                        public int targetMiB() {
                            return loadControl != null
                                    ? loadControl.targetBufferBytes() / (1024 * 1024)
                                    : -1;
                        }

                        @Override
                        public long networkSpeedKBps() {
                            return Math.max(0L, networkSpeedBytesPerSec()) / 1024L;
                        }

                        @Override
                        public String videoDecoderName() {
                            return videoDecoder;
                        }

                        @Override
                        public String audioDecoderName() {
                            return audioDecoder;
                        }

                        @Override
                        public String activeIsoUrl() {
                            return activeIsoMountedUrl;
                        }

                        @Override
                        public void abortIsoExoAndFail(
                                String isoUrl, String reasonLog, int errorCode) {
                            isoStuckRecoveryCount = 3;
                            com.poixtig.kino.media.KinoIsoEngine.abortSession(isoUrl);
                            if (exo != null) {
                                try {
                                    exo.stop();
                                    exo.clearMediaItems();
                                } catch (Throwable ignored) {
                                }
                            }
                            if (errorListener != null) {
                                errorListener.onError(MoviePlayer.this, errorCode, 0);
                            }
                        }
                    });
            AppLog.i(
                    "PlaybackRoute",
                    "route="
                            + routeKind
                            + " host="
                            + routeHost
                            + " mime="
                            + (resolvedMime == null ? "auto" : resolvedMime)
                            + " live="
                            + options.optBoolean("live", false));
            AppLog.i(
                    "MediaInfo",
                    "source url=" + addrStr + " mime=" + (resolvedMime == null ? "auto" : resolvedMime));
            OkHttpDataSource.Factory http =
                    new OkHttpDataSource.Factory(client)
                            .setUserAgent(userAgent)
                            .setDefaultRequestProperties(requestHeaders)
                            .setTransferListener(speedTransferListener);
            StartupState startupState = () -> readySent;
            DefaultDataSource.Factory data =
                    new DefaultDataSource.Factory(
                            context, new ChunkedProxyDataSource.Factory(http, startupState, () -> disableChunkReadAhead));
            mediaMime = resolvedMime;
            explicitMediaMime = probed;
            boolean isIsoMounted = addrStr.contains("/iso/");
            androidx.media3.extractor.DefaultExtractorsFactory extractors =
                    new androidx.media3.extractor.DefaultExtractorsFactory()
                            .setConstantBitrateSeekingEnabled(true)
                            .setTsExtractorTimestampSearchBytes(1024 * 1024);
            int tsFlags = KinoExoBufferFactory.buildTsExtractorFlags(ijkMode, isIsoMounted);
            extractors.setTsExtractorFlags(tsFlags);
            if (loadControl != null) {
                loadControl.isoSource = isIsoMounted;
            }
            boolean preferBluRayTs = isIsoMounted && !addrStr.contains(".vob");
            int bluRayAudioFallbackLevel = 0;
            if (isIsoMounted) {
                int cachedLvl = lookupIsoFallbackLevel(activeIsoMountedUrl, uri);
                if (isoSafeTsFallbackAttempted) {
                    bluRayAudioFallbackLevel =
                            isoStuckRecoveryCount >= 2 ? 3 : (isoStuckRecoveryCount >= 1 ? 2 : 1);
                }
                if (cachedLvl > bluRayAudioFallbackLevel) {
                    bluRayAudioFallbackLevel = cachedLvl;
                }
                final int watchdogTicket = ticket;
                final String watchdogMountedUrl = activeIsoMountedUrl;
                final Uri watchdogSourceUri = uri;
                final RequestScope watchdogScope = scope;
                com.poixtig.kino.media.KinoIsoEngine.setStartupTimeoutListener(
                        () ->
                                main.post(
                                        () -> {
                                            if (released
                                                    || preparation != watchdogTicket
                                                    || readySent
                                                    || watchdogMountedUrl == null
                                                    || !watchdogMountedUrl.equals(
                                                            activeIsoMountedUrl)
                                                    || isoStuckRecoveryCount >= 3) {
                                                return;
                                            }
                                            isoStuckRecoveryCount++;
                                            isoSafeTsFallbackAttempted = true;
                                            int curLvl = lookupIsoFallbackLevel(watchdogMountedUrl, watchdogSourceUri);
                                            int nextLvl = Math.min(3, Math.max(curLvl + 1, isoStuckRecoveryCount >= 2 ? 3 : 2));
                                            rememberIsoFallbackLevelAll(
                                                    watchdogMountedUrl,
                                                    watchdogSourceUri,
                                                    nextLvl);
                                            AppLog.w(
                                                    "MoviePlayer",
                                                    "ISO 8s startup watchdog escalating Blu-ray TS extractor to lvl="
                                                            + nextLvl
                                                            + " (#"
                                                            + isoStuckRecoveryCount
                                                            + ")",
                                                    null);
                                            if (exo != null) {
                                                try {
                                                    exo.stop();
                                                    exo.clearMediaItems();
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                            if (loadControl != null) {
                                                loadControl.trimAllocator();
                                            }
                                            String retryMime =
                                                    watchdogMountedUrl.contains(".vob")
                                                            ? MimeTypes.VIDEO_MPEG
                                                            : MimeTypes.VIDEO_MP2T;
                                            startExoPrepare(
                                                    Uri.parse(watchdogMountedUrl),
                                                    Collections.emptyMap(),
                                                    watchdogScope != null
                                                            ? watchdogScope
                                                            : new RequestScope(),
                                                    retryMime,
                                                    false,
                                                    watchdogTicket);
                                        }));
            }
            boolean multiPmtBluRay =
                    isIsoMounted && (bluRayAudioFallbackLevel >= 2 || (isoSafeTsFallbackAttempted && isoStuckRecoveryCount > 0));
            if (isIsoMounted) {
                BluRayTsPayloadReaderFactory.clearPgsFeatureHints();
            }
            final com.poixtig.kino.media.KinoIsoEngine.IsoSeekIndex isoSeekIndex =
                    preferBluRayTs
                            ? com.poixtig.kino.media.KinoIsoEngine.getSeekIndex(activeIsoMountedUrl)
                            : null;
            androidx.media3.extractor.ExtractorsFactory containers =
                    wrapDisguisedMp3Extractors(
                            extractors,
                            tsFlags,
                            preferBluRayTs,
                            bluRayAudioFallbackLevel,
                            multiPmtBluRay,
                            isoSeekIndex);
            if (isIsoMounted) {
                // androidx/media#2667: avoid decoding all 8-21 unselected PGS tracks into 1080p Bitmaps
                // during extraction on 32-bit armeabi-v7a TVs; decode only the selected track in TextRenderer.
                containers.experimentalSetTextTrackTranscodingEnabled(false);
            }
            ResilientLoadErrorPolicy loadErrors =
                    new ResilientLoadErrorPolicy(options.optBoolean("live", false), startupState);
            DefaultMediaSourceFactory dmsf =
                    new DefaultMediaSourceFactory(data, containers)
                            .setLoadErrorHandlingPolicy(loadErrors);
            if (isIsoMounted) {
                dmsf.experimentalParseSubtitlesDuringExtraction(false);
            }
            mediaSourceFactory = dmsf;
            directMovieFactory =
                    startupRate != null && loadControl.canReadLargeChunks()
                            ? new androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                                            data, containers)
                                    .setLoadErrorHandlingPolicy(loadErrors)
                                    .setContinueLoadingCheckIntervalBytes(
                                            isIsoMounted ? 2 * 1024 * 1024 : 4 * 1024 * 1024)
                            : null;
            subtitleDataSourceFactory = data;
            boolean forceHighest =
                    options.optBoolean("live", false)
                            && options.optBoolean("livePreferHighQuality", true);
            exo.setTrackSelectionParameters(
                    exo.getTrackSelectionParameters()
                            .buildUpon()
                            .setForceHighestSupportedBitrate(forceHighest)
                            .build());
            exo.setMediaSource(playbackSource(address));
            exo.prepare();
        } catch (Exception error) {
            lastError = error.getClass().getSimpleName();
            if (errorListener != null)
                errorListener.onError(
                        MoviePlayer.this, PlaybackException.ERROR_CODE_UNSPECIFIED, 0);
        }
    }

    static boolean retryUnverifiedManifest(
            boolean ambiguousName, boolean verifiedType, int errorCode) {
        return KinoMediaCodecFormatter.retryUnverifiedManifest(
                ambiguousName, verifiedType, errorCode);
    }

    static boolean shouldRetryAsHlsFallback(String mediaMime, String episodeName, Uri address) {
        return KinoMediaCodecFormatter.shouldRetryAsHlsFallback(mediaMime, episodeName, address);
    }

    static boolean shouldRetryAsHlsFallback(
            String mediaMime,
            String episodeName,
            String scheme,
            String host,
            String path,
            String query,
            String fullUrl) {
        return KinoMediaCodecFormatter.shouldRetryAsHlsFallback(
                mediaMime, episodeName, scheme, host, path, query, fullUrl);
    }

    static boolean isCloudDriveOrLocalProxyContainer(Uri address, String fullLower) {
        return KinoMediaCodecFormatter.isCloudDriveOrLocalProxyContainer(address, fullLower);
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base) {
        return wrapDisguisedMp3Extractors(
                base,
                androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
                        .FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS,
                false);
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base,
            final int tsFlags,
            final boolean preferBluRayTs) {
        return wrapDisguisedMp3Extractors(base, tsFlags, preferBluRayTs, 0, false);
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base,
            final int tsFlags,
            final boolean preferBluRayTs,
            final boolean safeBluRayAudio,
            final boolean multiPmtBluRay) {
        return wrapDisguisedMp3Extractors(
                base, tsFlags, preferBluRayTs, safeBluRayAudio ? 1 : 0, multiPmtBluRay);
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base,
            final int tsFlags,
            final boolean preferBluRayTs,
            final int bluRayAudioFallbackLevel,
            final boolean multiPmtBluRay) {
        return wrapDisguisedMp3Extractors(
                base, tsFlags, preferBluRayTs, bluRayAudioFallbackLevel, multiPmtBluRay, null);
    }

    static androidx.media3.extractor.ExtractorsFactory wrapDisguisedMp3Extractors(
            final androidx.media3.extractor.DefaultExtractorsFactory base,
            final int tsFlags,
            final boolean preferBluRayTs,
            final int bluRayAudioFallbackLevel,
            final boolean multiPmtBluRay,
            @androidx.annotation.Nullable
                    final com.poixtig.kino.media.KinoIsoEngine.IsoSeekIndex isoSeekIndex) {
        return KinoMoviePlayerExtractorSupport.wrapDisguisedMp3Extractors(
                base,
                tsFlags,
                preferBluRayTs,
                bluRayAudioFallbackLevel,
                multiPmtBluRay,
                isoSeekIndex);
    }

    private static androidx.media3.extractor.Extractor[] injectBluRayTsExtractor(
            androidx.media3.extractor.Extractor[] list,
            int tsFlags,
            boolean preferBluRayTs,
            int bluRayAudioFallbackLevel,
            boolean multiPmtBluRay,
            boolean textTrackTranscodingEnabled,
            androidx.media3.extractor.text.SubtitleParser.Factory subtitleParserFactory,
            @androidx.annotation.Nullable
                    com.poixtig.kino.media.KinoIsoEngine.IsoSeekIndex isoSeekIndex) {
        return KinoBluRaySeekSupport.injectBluRayTsExtractor(
                list,
                tsFlags,
                preferBluRayTs,
                bluRayAudioFallbackLevel,
                multiPmtBluRay,
                textTrackTranscodingEnabled,
                subtitleParserFactory,
                isoSeekIndex);
    }

    static androidx.media3.extractor.Extractor[] reorderDisguisedMp3Extractors(
            androidx.media3.extractor.Extractor[] list) {
        return KinoBluRaySeekSupport.reorderDisguisedMp3Extractors(list);
    }

    private static String sniffMime(
            Context context, Uri address, Map<String, String> requestHeaders, RequestScope scope) {
        return KinoMoviePlayerExtractorSupport.sniffMime(context, address, requestHeaders, scope);
    }

    public void start() {
        onMain(
                () -> {
                    check();
                    exo.play();
                    // Replaying from EOF can retain playWhenReady and emit no change callback.
                    notifyPlayIntent(true);
                    return null;
                });
    }

    public void pause() {
        onMain(
                () -> {
                    if (!released && exo != null) {
                        stopAheadPrefetcher();
                        exo.pause();
                        notifyPlayIntent(false);
                    }
                    return null;
                });
    }

    public void seekTo(int ms) {
        onMain(
                () -> {
                    check();
                    int clamped = Math.max(0, ms);
                    int prePos = milliseconds(exo.getCurrentPosition());
                    loadControl.finishInitialTransfer();
                    lastSeekElapsedMs = android.os.SystemClock.elapsedRealtime();
                    seekErrorRecoveryCount = 0;
                    exoPendingSeekGen = beginSeek(clamped, prePos);
                    exoSeekDiscontinuitySeen = false;
                    if (aheadPrefetcher != null) aheadPrefetcher.onPlayhead(clamped);
                    exo.seekTo(clamped);
                    return null;
                });
    }

    public boolean isPlaying() {
        return onMain(() -> !released && exo != null && exo.isPlaying());
    }

    public int getCurrentPosition() {
        return onMain(
                () -> {
                    int pos = released || exo == null ? 0 : milliseconds(exo.getCurrentPosition());
                    if (aheadPrefetcher != null && pos > 0) aheadPrefetcher.onPlayhead(pos);
                    return pos;
                });
    }

    private int maxKnownDurationMs = 0;
    String activeKcacheUrl = null;
    String activeRustStreamUrl = null;
    com.poixtig.kino.media.NetdiskAheadPrefetcher aheadPrefetcher = null;

    private boolean autoSwitched32BitAudio = false;

    public boolean didAutoSwitch32BitAudio() {
        return autoSwitched32BitAudio;
    }
    private int isoUnderSpeedTicks = 0;
    private boolean isoUnderSpeedWarned = false;
    volatile long lastAudioTrackSwitchMs = 0L;

    static boolean isTrackSwitchMicroRebuffer(long nowMs, long lastAudioSwitchMs, long bufMs) {
        return isTrackSwitchMicroRebuffer(nowMs, lastAudioSwitchMs, bufMs, false);
    }

    static boolean isTrackSwitchMicroRebuffer(
            long nowMs, long lastAudioSwitchMs, long bufMs, boolean isIso) {
        if (lastAudioSwitchMs <= 0L) return false;
        return com.poixtig.kino.media.KinoPlaybackDiagFormatter.isTrackSwitchMicroRebuffer(
                nowMs - lastAudioSwitchMs, bufMs, isIso);
    }

    static boolean shouldWarnIsoUnderSpeed(
            long ewmaBytesPerSec,
            long requiredBytesPerSec,
            long bufMs,
            int allocMiB,
            int targetMiB) {
        return shouldWarnIsoUnderSpeed(
                ewmaBytesPerSec, 0L, requiredBytesPerSec, bufMs, allocMiB, targetMiB);
    }

    static boolean shouldWarnIsoUnderSpeed(
            long ewmaBytesPerSec,
            long liveBytesPerSec,
            long requiredBytesPerSec,
            long bufMs,
            int allocMiB,
            int targetMiB) {
        return com.poixtig.kino.media.KinoPlaybackDiagFormatter.shouldWarnIsoUnderSpeed(
                ewmaBytesPerSec, liveBytesPerSec, requiredBytesPerSec, bufMs, allocMiB, targetMiB);
    }

    private void maybePreferCompatible32BitAudio(androidx.media3.common.Tracks tracks) {
        if (autoSwitched32BitAudio || released || exo == null) {
            return;
        }
        android.content.SharedPreferences sp = this.context.getSharedPreferences(Prefs.FILE, 0);
        if (KinoExoBufferFactory.tryAutoSwitch32BitCompatibleAudio(
                exo,
                tracks,
                sp.getBoolean(Prefs.PREFER_AAC, false),
                android.os.Process.is64Bit())) {
            autoSwitched32BitAudio = true;
        }
    }

    private boolean netdiagTickerRunning = false;
    private final Runnable netdiagTicker =
            new Runnable() {
                @Override
                public void run() {
                    if (released || !netdiagTickerRunning || exo == null) {
                        netdiagTickerRunning = false;
                        return;
                    }
                    try {
                        long posMs = Math.max(0L, exo.getCurrentPosition());
                        long bufMs = Math.max(0L, exo.getBufferedPosition() - posMs);
                        boolean isBufferingState = exo.getPlaybackState() == Player.STATE_BUFFERING;
                        com.poixtig.kino.media.NetdiskAheadPrefetcher pf = aheadPrefetcher;
                        if (pf != null) {
                            pf.onPlayhead(posMs);
                            pf.onPlaybackState(isBufferingState, bufMs);
                        }
                        int allocMiB =
                                loadControl != null
                                        ? loadControl.allocatedBytes() / (1024 * 1024)
                                        : 0;
                        int targetMiB =
                                loadControl != null
                                        ? loadControl.targetBufferBytes() / (1024 * 1024)
                                        : 0;
                        long liveRate = Math.max(0L, networkSpeedBytesPerSec());
                        MediaDiskCache.SessionDiagSnapshot snap = null;
                        com.poixtig.kino.media.KinoRustStreamEngine.RustDiagSnapshot rustSnap = null;
                        if (activeRustStreamUrl != null) {
                            String rsid =
                                    com.poixtig.kino.media.KinoRustStreamEngine.extractSid(
                                            activeRustStreamUrl);
                            if (rsid != null) {
                                rustSnap =
                                        com.poixtig.kino.media.KinoRustStreamEngine
                                                .snapshotSessionDiag(rsid);
                                if (rustSnap != null && rustSnap.getBitrateKbps() <= 0L) {
                                    long rTotal = rustSnap.getContentLength();
                                    long rDurMs = exo.getDuration();
                                    if (rTotal > 0L && rDurMs > 0L && rDurMs != C.TIME_UNSET) {
                                        long rFallbackBps = (rTotal * 8_000L) / rDurMs;
                                        com.poixtig.kino.media.KinoRustStreamEngine
                                                .updateBitrateByUrl(
                                                        activeRustStreamUrl, rFallbackBps);
                                    }
                                }
                            }
                        }
                        if (activeKcacheUrl != null) {
                            MediaDiskCache dc = MediaDiskCache.currentInstance();
                            String sid = MediaDiskCache.extractSid(activeKcacheUrl);
                            if (dc != null && sid != null) {
                                snap = dc.snapshotSessionDiag(sid);
                            }
                        }
                        com.poixtig.kino.media.KinoPlaybackDiagFormatter.NetdiagResult ndRes =
                                com.poixtig.kino.media.KinoPlaybackDiagFormatter
                                        .formatUnifiedNetdiag(
                                                rustSnap,
                                                snap != null ? snap.sid : null,
                                                snap != null ? snap.provider : null,
                                                snap != null ? snap.modeCode : null,
                                                snap != null ? snap.bitrateKbps : 0L,
                                                snap != null ? snap.rateBytesPerSec : 0L,
                                                snap != null ? snap.host : null,
                                                snap != null ? snap.sliceBytes : 0,
                                                snap != null ? snap.lanes : 0,
                                                snap != null ? snap.ttfbMs : 0L,
                                                snap != null ? snap.retries : 0,
                                                snap != null ? snap.cacheHitPercent : 0,
                                                activeIsoMountedUrl,
                                                liveRate,
                                                bufMs,
                                                allocMiB,
                                                targetMiB);
                        String line = ndRes.getLine();
                        long isoBitrateKbps = ndRes.getIsoBitrateKbps();
                        if (rustSnap == null && snap == null) {
                            if (activeIsoMountedUrl != null && isoBitrateKbps > 0L) {
                                long requiredBytesPerSec = (isoBitrateKbps * 1000L) / 8L;
                                long ewmaBytesPerSec =
                                        com.poixtig.kino.media.KinoNetdiag.updateEwma(0L);
                                if (shouldWarnIsoUnderSpeed(
                                        ewmaBytesPerSec,
                                        liveRate,
                                        requiredBytesPerSec,
                                        bufMs,
                                        allocMiB,
                                        targetMiB)) {
                                    if (++isoUnderSpeedTicks >= 2 && !isoUnderSpeedWarned) {
                                        isoUnderSpeedWarned = true;
                                        String warnMsg =
                                                String.format(
                                                        java.util.Locale.US,
                                                        "当前网速 %.1f MB/s，低于本片原盘所需 %.1f MB/s，建议换线或切 1080p",
                                                        ewmaBytesPerSec / (1024.0 * 1024.0),
                                                        requiredBytesPerSec / (1024.0 * 1024.0));
                                        com.poixtig.kino.media.KinoPlaybackStageTracker.setStage(
                                                warnMsg);
                                        AppLog.w("PlaybackRoute", "isoUnderSpeed " + warnMsg);
                                    }
                                } else {
                                    isoUnderSpeedTicks = 0;
                                }
                            }
                        }
                        AppLog.i("Netdiag", line);
                    } catch (Throwable ignored) {
                    }
                    if (!released && netdiagTickerRunning) {
                        boolean steadyHealthy =
                                readySent
                                        && exo != null
                                        && exo.getPlaybackState() == Player.STATE_READY
                                        && lastRebufferStartMs == 0L
                                        && Math.max(
                                                        0L,
                                                        exo.getBufferedPosition()
                                                                - Math.max(
                                                                        0L,
                                                                        exo.getCurrentPosition()))
                                                >= 6_000L;
                        main.postDelayed(this, steadyHealthy ? 15_000L : 5_000L);
                    }
                }
            };

    private void startNetdiagTicker() {
        if (released || netdiagTickerRunning) return;
        netdiagTickerRunning = true;
        com.poixtig.kino.core.KinoNetworkDns.setPlaybackActive(true);
        main.removeCallbacks(netdiagTicker);
        main.postDelayed(netdiagTicker, 5_000L);
    }

    void stopAheadPrefetcher() {
        netdiagTickerRunning = false;
        main.removeCallbacks(netdiagTicker);
        com.poixtig.kino.core.KinoNetworkDns.setPlaybackActive(false);
        com.poixtig.kino.media.NetdiskAheadPrefetcher pf = aheadPrefetcher;
        aheadPrefetcher = null;
        if (pf != null) {
            pf.close();
        }
    }

    private void maybeStartAheadPrefetcher() {
        if (released || exo == null || options.optBoolean("live", false)) {
            return;
        }
        if (activeRustStreamUrl != null) {
            long rTotal =
                    com.poixtig.kino.media.KinoRustStreamEngine.sessionContentLengthByUrl(
                            activeRustStreamUrl);
            long rDurMs = exo.getDuration();
            if (rTotal > 0L && rDurMs > 0L && rDurMs != C.TIME_UNSET) {
                long rFallbackBps = (rTotal * 8_000L) / rDurMs;
                com.poixtig.kino.media.KinoRustStreamEngine.updateBitrateByUrl(
                        activeRustStreamUrl, rFallbackBps);
            }
        }
        if (activeKcacheUrl == null) {
            return;
        }
        if (aheadPrefetcher != null) return;
        MediaDiskCache cache = MediaDiskCache.currentInstance();
        if (cache == null) return;
        String sid = MediaDiskCache.extractSid(activeKcacheUrl);
        if (sid == null) return;
        long totalBytes = cache.sessionContentLength(sid);
        long durationMs = exo.getDuration();
        if (totalBytes <= 0L || durationMs <= 0L || durationMs == C.TIME_UNSET) return;
        boolean lowRam = false;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            this.context.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) lowRam = am.isLowRamDevice();
        } catch (Throwable ignored) {
        }
        if (lowRam) return;
        long fallbackBitrateBps = (totalBytes * 8_000L) / durationMs;
        cache.configureBitrate(activeKcacheUrl, fallbackBitrateBps);
        if (activeRustStreamUrl != null) {
            com.poixtig.kino.media.KinoRustStreamEngine.updateBitrateByUrl(
                    activeRustStreamUrl, fallbackBitrateBps);
        }
        com.poixtig.kino.media.NetdiskAheadPrefetcher pf =
                new com.poixtig.kino.media.NetdiskAheadPrefetcher(cache, sid, totalBytes, durationMs);
        pf.onPlayhead(Math.max(0L, exo.getCurrentPosition()));
        pf.start();
        aheadPrefetcher = pf;
    }

    static final class ChapterMark {
        final String title;
        final int startSec;
        final int endSec;

        ChapterMark(String title, int startSec, int endSec) {
            this.title = title == null ? "" : title.trim();
            this.startSec = Math.max(0, startSec);
            this.endSec = Math.max(0, endSec);
        }
    }

    public java.util.List<ChapterMark> getChapters() {
        return java.util.Collections.emptyList();
    }

    public int getDuration() {
        return onMain(
                () -> {
                    if (released || exo == null) return 0;
                    long raw = exo.getDuration();
                    if (raw == C.TIME_UNSET || raw <= 0) {
                        raw = exo.getContentDuration();
                    }
                    int ms = milliseconds(raw);
                    if (ms > maxKnownDurationMs) {
                        maxKnownDurationMs = ms;
                    }
                    return ms > 0 ? ms : maxKnownDurationMs;
                });
    }

    public int getVideoWidth() {
        return onMain(
                () ->
                        released || exo == null
                                ? 0
                                : Math.round(
                                        exo.getVideoSize().width
                                                * exo.getVideoSize().pixelWidthHeightRatio));
    }

    private static String shortVideoCodec(String mime) {
        return KinoMediaCodecFormatter.shortVideoCodec(mime);
    }

    static String formatChannelLayout(int ch) {
        return KinoMediaCodecFormatter.formatChannelLayout(ch);
    }

    static String detailedAudioCodec(String mime, String codecs) {
        return KinoMediaCodecFormatter.detailedAudioCodec(mime, codecs);
    }

    private static String shortAudioCodec(String mime) {
        return KinoMediaCodecFormatter.shortAudioCodec(mime);
    }

    static String detectKnownContainer(String epName, Uri address) {
        return KinoMediaCodecFormatter.detectKnownContainer(epName, address);
    }

    private String shortContainerFormat() {
        return KinoMoviePlayerDiagnostics.shortContainerFormat(options, uri, mediaMime);
    }

    public String videoResolution() {
        return onMain(
                () ->
                        KinoMoviePlayerDiagnostics.videoResolution(
                                exo, released, options, uri, mediaMime));
    }

    public java.util.List<String> mediaBadges() {
        return onMain(
                () -> {
                    java.util.List<String> out = new java.util.ArrayList<>(4);
                    if (released || exo == null) return out;
                    return KinoMoviePlayerDiagnostics.mediaBadges(
                            exo, released, videoDecoder, ijkMode);
                });
    }

    public int getVideoHeight() {
        return onMain(() -> released || exo == null ? 0 : exo.getVideoSize().height);
    }

    public String getLastError() {
        return onMain(() -> lastError);
    }

    public int softFallbackMode() {
        return onMain(() -> lastErrorTrack == C.TRACK_TYPE_AUDIO ? 3 : 2);
    }

    public String getFailureMessage(int code) {
        return onMain(() -> PlaybackFailure.message(code, lastHttpStatus, lastTlsError));
    }

    public org.json.JSONObject decoderDiagnostics() {
        return onMain(
                () ->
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
                                firstFrameMs));
    }

    public String playbackInfo() {
        return KinoMoviePlayerDiagnostics.playbackInfo(
                decoderDiagnostics(), ijkMode, getLastError());
    }

    public int getAudioSessionId() {
        return onMain(() -> released || exo == null ? 0 : exo.getAudioSessionId());
    }

    public boolean supportsInAppAudioEffects() {
        return exo != null && audioEffects != null && !released;
    }

    public void applyInAppAudioEffect(int preset) {
        TvAudioEffectProcessor dsp = audioEffects;
        if (dsp != null) dsp.setAudioEffect(preset);
    }

    public void applyInAppLoudnessBoost(int boostDb) {
        TvAudioEffectProcessor dsp = audioEffects;
        if (dsp != null) dsp.setLoudnessBoostDb(boostDb);
    }

    public long getFirstFrameMs() {
        return firstFrameMs;
    }

    static boolean isSystemPlayerUnsupportedContainer(
            String url, String episodeName, String declaredMime) {
        return KinoMediaCodecFormatter.isSystemPlayerUnsupportedContainer(
                url, episodeName, declaredMime);
    }

    public void setCuesListener(CueListener listener) {
        onMain(
                () -> {
                    cueListener = listener;
                    return null;
                });
    }

    private String resolveLocalClearKeyJson() {
        return KinoMovieMediaSourceBuilder.resolveLocalClearKeyJson(options);
    }

    androidx.media3.exoplayer.source.MediaSource playbackSource(Uri address)
            throws Exception {
        return KinoMovieMediaSourceBuilder.playbackSource(this, address);
    }

    private MediaItem mediaItem(Uri address, boolean usingLocalClearKey) throws Exception {
        return KinoMovieMediaSourceBuilder.mediaItem(this, address, usingLocalClearKey);
    }

    public void addExternalSubtitle(Uri subtitle, String name, String mime) {
        onMain(
                () -> {
                    check();
                    if (mediaSourceFactory == null) throw new IllegalStateException("请等待视频开始播放");
                    org.json.JSONArray tracks = options.optJSONArray("subtitles");
                    if (tracks == null) {
                        tracks = new org.json.JSONArray();
                        options.put("subtitles", tracks);
                    }
                    org.json.JSONArray dedup = new org.json.JSONArray();
                    for (int k = 0; k < tracks.length(); k++) {
                        org.json.JSONObject existing = tracks.optJSONObject(k);
                        if (existing == null) continue;
                        if (name != null && name.equals(existing.optString("name", ""))) continue;
                        dedup.put(existing);
                    }
                    dedup.put(
                            new org.json.JSONObject()
                                    .put("url", subtitle.toString())
                                    .put("name", name)
                                    .put("mimeType", mime));
                    options.put("subtitles", dedup);
                    long position = exo.getCurrentPosition();
                    boolean play = exo.getPlayWhenReady();
                    Uri activeSourceUri =
                            activeIsoMountedUrl != null ? Uri.parse(activeIsoMountedUrl) : uri;
                    androidx.media3.common.TrackSelectionParameters nextParams =
                            exo.getTrackSelectionParameters()
                                    .buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                    .build();
                    exo.setTrackSelectionParameters(nextParams);
                    exo.setMediaSource(playbackSource(activeSourceUri), position);
                    exo.prepare();
                    exo.setPlayWhenReady(play);
                    return null;
                });
    }

    public void setSubtitleListener(SubtitleListener listener) {
        onMain(
                () -> {
                    subtitleListener = listener;
                    return null;
                });
    }

    public void setSpeed(float speed) {
        final float clamped = Math.max(0.25f, Math.min(4.0f, speed));
        onMain(
                () -> {
                    check();
                    if (Math.abs(clamped - 1.0f) > 0.01f) {
                        androidx.media3.common.TrackSelectionParameters curParams =
                                exo.getTrackSelectionParameters();
                        if (curParams
                                        instanceof
                                        androidx.media3.exoplayer.trackselection
                                                .DefaultTrackSelector.Parameters
                                && ((androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                                                        .Parameters)
                                                curParams)
                                        .tunnelingEnabled) {
                            exo.setTrackSelectionParameters(
                                    ((androidx.media3.exoplayer.trackselection.DefaultTrackSelector
                                                            .Parameters)
                                                    curParams)
                                            .buildUpon()
                                            .setTunnelingEnabled(false)
                                            .build());
                        }
                    }
                    exo.setPlaybackSpeed(clamped);
                    return null;
                });
    }

    public float getSpeed() {
        return onMain(() -> released || exo == null ? 1.0f : exo.getPlaybackParameters().speed);
    }

    public void setRepeatOne(boolean repeat) {
        onMain(
                () -> {
                    check();
                    exo.setRepeatMode(repeat ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
                    return null;
                });
    }

    static String readableLanguage(String lang) {
        return KinoMediaCodecFormatter.readableLanguage(lang);
    }

    static void disambiguateDuplicateTrackLabels(java.util.List<String> labels) {
        KinoMediaCodecFormatter.disambiguateDuplicateTrackLabels(labels);
    }

    public java.util.List<String> trackLabels(int type) {
        return onMain(
                () -> {
                    if (released || exo == null) return new java.util.ArrayList<>();
                    return KinoMovieTrackFormatter.buildTrackLabels(
                            exo.getCurrentTracks(), type, activeIsoMountedUrl);
                });
    }

    public void selectTrack(int type, int index) {
        KinoMovieTrackAndReleaseController.selectTrack(this, type, index);
    }

    private void logMediaTrackSummary(androidx.media3.common.Tracks tracks) {
        KinoMovieTrackFormatter.logMediaTrackSummary(tracks);
    }

    public void release() {
        KinoMovieTrackAndReleaseController.release(this);
    }

    private static int milliseconds(long value) {
        return value == C.TIME_UNSET || value < 0 ? 0 : (int) Math.min(Integer.MAX_VALUE, value);
    }

    void check() {
        if (released || exo == null) throw new IllegalStateException("Player released");
    }

    <T> T onMain(Callable<T> work) {
        if (Looper.myLooper() == Looper.getMainLooper())
            try {
                return work.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        FutureTask<T> task = new FutureTask<>(work);
        if (!main.post(task)) throw new IllegalStateException("Main looper unavailable");
        try {
            return task.get(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Player call interrupted", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException(cause);
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(false);
            throw new IllegalStateException("Player UI thread timed out", e);
        }
    }

    public static final class LoadControlProfile {
        final int minBufferMs;
        final int maxBufferMs;
        final int startBufferMs;
        final int rebufferMs;
        final int targetBufferBytes;
        final boolean prioritizeTimeOverSize;
        final int backBufferMs;

        LoadControlProfile(
                int minBufferMs,
                int maxBufferMs,
                int startBufferMs,
                int rebufferMs,
                int targetBufferBytes,
                boolean prioritizeTimeOverSize) {
            this(
                    minBufferMs,
                    maxBufferMs,
                    startBufferMs,
                    rebufferMs,
                    targetBufferBytes,
                    prioritizeTimeOverSize,
                    15000);
        }

        LoadControlProfile(
                int minBufferMs,
                int maxBufferMs,
                int startBufferMs,
                int rebufferMs,
                int targetBufferBytes,
                boolean prioritizeTimeOverSize,
                int backBufferMs) {
            this.minBufferMs = minBufferMs;
            this.maxBufferMs = maxBufferMs;
            this.startBufferMs = startBufferMs;
            this.rebufferMs = rebufferMs;
            this.targetBufferBytes = targetBufferBytes;
            this.prioritizeTimeOverSize = prioritizeTimeOverSize;
            this.backBufferMs = backBufferMs;
        }
    }

    /**
     * Scales Media3 buffer ceilings to device heap limits so 1GB-RAM Android 6.0.1 TVs (e.g., MiTV
     * OS 1.3.130 with 96–128MB heap), 2GB mid-tier boxes, and 4GB largeHeap TVs maintain smooth
     * playback without GC churn or OOM.
     */
    static LoadControlProfile resolveLoadControlProfile(
            int memoryClassMb, boolean lowRamDevice, int userBufferSeconds, boolean ijkMode) {
        return KinoMediaCodecFormatter.resolveLoadControlProfile(
                memoryClassMb, lowRamDevice, userBufferSeconds, ijkMode);
    }

    static boolean isPrematureProgressiveEnd(boolean live, int positionMs, int durationMs) {
        return KinoMediaCodecFormatter.isPrematureProgressiveEnd(live, positionMs, durationMs);
    }

    /** API-23-safe startup indicator read from ExoPlayer loader threads. */
    interface StartupState {
        boolean isPlaybackStarted();
    }

    static boolean isSocketTimeout(Throwable error) {
        return KinoMediaCodecFormatter.isSocketTimeout(error);
    }

    static final class ResilientLoadErrorPolicy
            extends androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy {
        private final boolean live;
        private final StartupState startupState;

        ResilientLoadErrorPolicy(boolean live) {
            this(live, null);
        }

        ResilientLoadErrorPolicy(boolean live, StartupState startupState) {
            super(3);
            this.live = live;
            this.startupState = startupState;
        }

        private boolean isStarted() {
            return startupState == null || startupState.isPlaybackStarted();
        }

        @Override
        public int getMinimumLoadableRetryCount(int dataType) {
            return KinoMovieTrackAndReleaseController.computeMinimumLoadableRetryCount(isStarted());
        }

        @Override
        public long getRetryDelayMsFor(LoadErrorInfo loadErrorInfo) {
            return KinoMovieTrackAndReleaseController.computeRetryDelayMs(
                    isStarted(), loadErrorInfo);
        }
    }

    /**
     * Transparently chains loopback 206 byte-range chunks for {@link LocalProxy}.
     *
     * <p>Media3's {@code DefaultHttpDataSource} computes stream length from {@code (b - a + 1)}
     * rather than {@code /total}, which would otherwise truncate multi-GB MKV/MP4 files at the
     * first chunk. This wrapper exposes {@code total - position} to the extractor, chains
     * subsequent chunks on demand, retries transient chunk drops/truncations from exact byte
     * offsets, and closes each chunk cleanly in sub-millisecond time when {@code MatroskaExtractor}
     * seeks to end-of-file {@code Cues}.
     */
    static final class ChunkedProxyDataSource extends MoviePlayerChunkedDataSource {
        static final String HEADER_CHUNKED_CLIENT =
                MoviePlayerChunkedDataSource.HEADER_CHUNKED_CLIENT;
        static final int MAX_CHUNK_RETRIES = MoviePlayerChunkedDataSource.MAX_CHUNK_RETRIES;

        interface BooleanSupplierCompat {
            boolean getAsBoolean();
        }

        static final class Factory implements androidx.media3.datasource.DataSource.Factory {
            private final androidx.media3.datasource.DataSource.Factory innerFactory;
            private final StartupState startupState;
            private final BooleanSupplierCompat disableReadAheadSupplier;

            Factory(androidx.media3.datasource.DataSource.Factory innerFactory) {
                this(innerFactory, null, null);
            }

            Factory(
                    androidx.media3.datasource.DataSource.Factory innerFactory,
                    StartupState startupState) {
                this(innerFactory, startupState, null);
            }

            Factory(
                    androidx.media3.datasource.DataSource.Factory innerFactory,
                    StartupState startupState,
                    BooleanSupplierCompat disableReadAheadSupplier) {
                this.innerFactory = innerFactory;
                this.startupState = startupState;
                this.disableReadAheadSupplier = disableReadAheadSupplier;
            }

            @Override
            public androidx.media3.datasource.DataSource createDataSource() {
                return new ChunkedProxyDataSource(
                        innerFactory, startupState, disableReadAheadSupplier);
            }
        }

        ChunkedProxyDataSource(
                androidx.media3.datasource.DataSource.Factory innerFactory,
                StartupState startupState,
                BooleanSupplierCompat disableReadAheadSupplier) {
            super(innerFactory, startupState, disableReadAheadSupplier);
        }

        static int resolveOpenMaxRetries(long position, boolean playbackStarted, Throwable error) {
            return MoviePlayerChunkedDataSource.resolveOpenMaxRetries(
                    position, playbackStarted, error);
        }

        static boolean isRetryableChunkError(Throwable error) {
            return MoviePlayerChunkedDataSource.isRetryableChunkError(error);
        }

        static long[] parseResponseContentRange(
                Map<String, java.util.List<String>> responseHeaders) {
            return MoviePlayerChunkedDataSource.parseResponseContentRange(responseHeaders);
        }
    }
}
