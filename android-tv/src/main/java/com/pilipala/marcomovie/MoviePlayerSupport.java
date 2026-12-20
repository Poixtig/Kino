package com.pilipala.marcomovie;

import android.content.Context;

import androidx.media3.common.C;
import androidx.media3.common.Player;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;

import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Shared HTTP client factory, decoder/buffer helpers, and periodic Netdiag ticker extracted from
 * {@link MoviePlayer} to keep the player adapter focused on ExoPlayer lifecycle and playback state.
 */
final class MoviePlayerSupport {
    private static final Pattern RX_CODEC_COMPONENT =
            Pattern.compile("(?i)(omx|c2)(\\.[a-z0-9_-]+){2,}");
    private static final Pattern RX_CODEC_DIAGNOSTIC =
            Pattern.compile("android\\.media\\.MediaCodec\\.error_(neg_)?[0-9]{1,10}");
    private static final AtomicInteger SAFE_DISP_SEQ = new AtomicInteger(1);

    private static volatile String sDefaultUserAgent = null;
    private static volatile OkHttpClient sharedMediaHttp;
    private static volatile OkHttpClient sharedLoopbackMediaHttp;
    private static volatile OkHttpClient sharedIjkMediaHttp;

    private MoviePlayerSupport() {}

    static OkHttpClient mediaHttpClient() {
        OkHttpClient existing = sharedMediaHttp;
        if (existing != null) return existing;
        synchronized (MoviePlayerSupport.class) {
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

    static OkHttpClient loopbackMediaHttpClient() {
        OkHttpClient existing = sharedLoopbackMediaHttp;
        if (existing != null) return existing;
        synchronized (MoviePlayerSupport.class) {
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

    static OkHttpClient ijkMediaHttpClient() {
        OkHttpClient existing = sharedIjkMediaHttp;
        if (existing != null) return existing;
        synchronized (MoviePlayerSupport.class) {
            if (sharedIjkMediaHttp == null) {
                sharedIjkMediaHttp =
                        mediaHttpClient()
                                .newBuilder()
                                .connectTimeout(20, TimeUnit.SECONDS)
                                .readTimeout(45, TimeUnit.SECONDS)
                                .build();
            }
            return sharedIjkMediaHttp;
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
        sDefaultUserAgent = Cms.MOBILE_USER_AGENT;
        return sDefaultUserAgent;
    }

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
                                    && RX_CODEC_COMPONENT.matcher(decoderName).matches()
                            ? decoderName
                            : "unknown";
            if (diagnostic != null
                    && diagnostic.length() <= 48
                    && RX_CODEC_DIAGNOSTIC.matcher(diagnostic).matches()) {
                code = diagnostic;
            } else if (cause instanceof android.media.MediaCodec.CodecException) {
                code = "codec_error";
            } else if (cause instanceof IllegalArgumentException) {
                code = "invalid_argument";
            } else if (cause instanceof IllegalStateException) {
                code = "invalid_state";
            } else if (cause instanceof SecurityException) {
                code = "security_error";
            } else if (cause instanceof java.io.IOException) {
                code = "io_error";
            } else {
                code = "init_failed";
            }
        }
    }

    static void runNetdiagTick(MoviePlayer p, Runnable selfTicker) {
        if (p.released || !p.netdiagTickerRunning || p.exo == null) {
            p.netdiagTickerRunning = false;
            return;
        }
        try {
            long posMs = Math.max(0L, p.exo.getCurrentPosition());
            long bufMs = Math.max(0L, p.exo.getBufferedPosition() - posMs);
            boolean isBufferingState = p.exo.getPlaybackState() == Player.STATE_BUFFERING;
            com.poixtig.kino.media.NetdiskAheadPrefetcher pf = p.aheadPrefetcher;
            if (pf != null) {
                pf.onPlayhead(posMs);
                pf.onPlaybackState(isBufferingState, bufMs);
            }
            int allocMiB =
                    p.loadControl != null ? p.loadControl.allocatedBytes() / (1024 * 1024) : 0;
            int targetMiB =
                    p.loadControl != null ? p.loadControl.targetBufferBytes() / (1024 * 1024) : 0;
            long liveRate = Math.max(0L, p.networkSpeedBytesPerSec());
            MediaDiskCache.SessionDiagSnapshot snap = null;
            com.poixtig.kino.media.KinoRustStreamEngine.RustDiagSnapshot rustSnap = null;
            if (p.activeRustStreamUrl != null) {
                String rsid =
                        com.poixtig.kino.media.KinoRustStreamEngine.extractSid(
                                p.activeRustStreamUrl);
                if (rsid != null) {
                    rustSnap =
                            com.poixtig.kino.media.KinoRustStreamEngine.snapshotSessionDiag(rsid);
                    if (rustSnap != null && rustSnap.getBitrateKbps() <= 0L) {
                        long rTotal = rustSnap.getContentLength();
                        long rDurMs = p.exo.getDuration();
                        if (rTotal > 0L && rDurMs > 0L && rDurMs != C.TIME_UNSET) {
                            long rFallbackBps = (rTotal * 8_000L) / rDurMs;
                            com.poixtig.kino.media.KinoRustStreamEngine.updateBitrateByUrl(
                                    p.activeRustStreamUrl, rFallbackBps);
                        }
                    }
                }
            }
            if (p.activeKcacheUrl != null) {
                MediaDiskCache dc = MediaDiskCache.currentInstance();
                String sid = MediaDiskCache.extractSid(p.activeKcacheUrl);
                if (dc != null && sid != null) {
                    snap = dc.snapshotSessionDiag(sid);
                }
            }
            com.poixtig.kino.media.KinoPlaybackDiagFormatter.NetdiagResult ndRes =
                    com.poixtig.kino.media.KinoPlaybackDiagFormatter.formatUnifiedNetdiag(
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
                            p.activeIsoMountedUrl,
                            liveRate,
                            bufMs,
                            allocMiB,
                            targetMiB);
            String line = ndRes.getLine();
            long isoBitrateKbps = ndRes.getIsoBitrateKbps();
            if (rustSnap == null && snap == null) {
                if (p.activeIsoMountedUrl != null && isoBitrateKbps > 0L) {
                    long requiredBytesPerSec = (isoBitrateKbps * 1000L) / 8L;
                    long ewmaBytesPerSec = com.poixtig.kino.media.KinoNetdiag.updateEwma(0L);
                    long sinceSeekMs =
                            p.lastSeekElapsedMs > 0L
                                    ? android.os.SystemClock.elapsedRealtime() - p.lastSeekElapsedMs
                                    : Long.MAX_VALUE;
                    boolean inPostSeekWarmup = sinceSeekMs >= 0L && sinceSeekMs < 15_000L;
                    if (!inPostSeekWarmup
                            && MoviePlayer.shouldWarnIsoUnderSpeed(
                                    ewmaBytesPerSec,
                                    liveRate,
                                    requiredBytesPerSec,
                                    bufMs,
                                    allocMiB,
                                    targetMiB)) {
                        if (++p.isoUnderSpeedTicks >= 3 && !p.isoUnderSpeedWarned) {
                            p.isoUnderSpeedWarned = true;
                            String warnMsg =
                                    String.format(
                                            Locale.US,
                                            "当前网速 %.1f MB/s，低于本片原盘所需 %.1f MB/s，建议换线或切 1080p",
                                            ewmaBytesPerSec / (1024.0 * 1024.0),
                                            requiredBytesPerSec / (1024.0 * 1024.0));
                            com.poixtig.kino.media.KinoPlaybackStageTracker.setStage(warnMsg);
                            AppLog.w("PlaybackRoute", "isoUnderSpeed " + warnMsg);
                        }
                    } else {
                        p.isoUnderSpeedTicks = 0;
                    }
                }
            }
            AppLog.i("Netdiag", line);
        } catch (RuntimeException err) {
            AppLog.w("Netdiag", "tick failed: " + err.getMessage());
        }
        if (!p.released && p.netdiagTickerRunning) {
            boolean steadyHealthy =
                    p.readySent
                            && p.exo != null
                            && p.exo.getPlaybackState() == Player.STATE_READY
                            && p.lastRebufferStartMs == 0L
                            && Math.max(
                                            0L,
                                            p.exo.getBufferedPosition()
                                                    - Math.max(0L, p.exo.getCurrentPosition()))
                                    >= 6_000L;
            p.main.postDelayed(selfTicker, steadyHealthy ? 15_000L : 5_000L);
        }
    }
}
