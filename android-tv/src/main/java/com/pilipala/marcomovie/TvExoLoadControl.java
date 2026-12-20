package com.pilipala.marcomovie;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.Util;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.trackselection.ExoTrackSelection;
import androidx.media3.exoplayer.upstream.DefaultAllocator;

/** Allows a larger, still heap-bounded read-ahead for demanding progressive movies. */
final class TvExoLoadControl extends DefaultLoadControl {
    private static final int MIB = 1024 * 1024;
    private final int baseBytes;
    private final int memoryClassMb;
    private final boolean lowRam;
    volatile boolean progressiveVod;
    volatile boolean localFile;
    volatile boolean isoSource;
    volatile int adaptiveRebufferMs;
    volatile boolean lastShouldContinueLoading = true;
    private long lastHighWaterEscapeMs;
    private static final long HIGH_WATER_COOLDOWN_MS = 1200L;
    volatile StartupTransferRate startupRate;
    private long selectedBps;
    private long durationUs;
    private final androidx.media3.common.Timeline.Period moviePeriod =
            new androidx.media3.common.Timeline.Period();
    private boolean demandingVideo;
    private int selectedBytes;
    private final DefaultAllocator rawAllocator;

    TvExoLoadControl(MoviePlayer.LoadControlProfile profile, int memoryClassMb, boolean lowRam) {
        this(
                new DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
                profile,
                memoryClassMb,
                lowRam);
    }

    private TvExoLoadControl(
            DefaultAllocator allocator,
            MoviePlayer.LoadControlProfile profile,
            int memoryClassMb,
            boolean lowRam) {
        super(
                allocator,
                profile.minBufferMs,
                profile.minBufferMs,
                profile.maxBufferMs,
                profile.maxBufferMs,
                profile.startBufferMs,
                profile.startBufferMs,
                profile.rebufferMs,
                profile.rebufferMs,
                C.LENGTH_UNSET,
                profile.prioritizeTimeOverSize,
                profile.prioritizeTimeOverSize,
                profile.backBufferMs,
                false);
        this.rawAllocator = allocator;
        this.baseBytes = profile.targetBufferBytes;
        this.memoryClassMb = memoryClassMb;
        this.lowRam = lowRam;
    }

    @Override
    protected int calculateTargetBufferBytes(
            Parameters parameters, ExoTrackSelection[] selections) {
        demandingVideo = isoSource;
        selectedBps = 0;
        durationUs = C.TIME_UNSET;
        if (progressiveVod) {
            boolean allTrackRatesKnown = true;
            durationUs = movieDurationUs(parameters);
            for (ExoTrackSelection selection : selections) {
                if (selection == null) continue;
                int type = selection.getTrackGroup().type;
                if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_VIDEO) continue;
                Format format = selection.getSelectedFormat();
                if (type == C.TRACK_TYPE_VIDEO)
                    demandingVideo |= isDemandingVideo(format.width, format.height, format.bitrate);
                if (format.bitrate > 0) selectedBps += format.bitrate;
                else allTrackRatesKnown = false;
            }
            if (!allTrackRatesKnown) selectedBps = -1;
        }
        Runtime heap = Runtime.getRuntime();
        long used = heap.totalMemory() - heap.freeMemory();
        long ownAllocated = Math.max(0L, (long) allocatedBytes());
        long nonBufferUsed = Math.max(0L, used - ownAllocated);
        long maxHeap = Math.min(heap.maxMemory(), (long) memoryClassMb * MIB);
        long headroom = Math.max(0L, maxHeap - nonBufferUsed);
        selectedBytes =
                com.poixtig.kino.media.KinoTvPlaybackTuning.targetBytesForPlayback(
                        baseBytes, demandingVideo, isoSource, memoryClassMb, lowRam, headroom);
        if (maxHeap > 0 && (nonBufferUsed * 100L) / maxHeap >= 65L && selectedBytes > 96 * MIB) {
            selectedBytes = 96 * MIB;
        }
        return selectedBytes;
    }

    boolean canReadLargeChunks() {
        return com.poixtig.kino.media.KinoTvPlaybackTuning.canReadLargeChunks(lowRam, memoryClassMb);
    }

    int allocatedBytes() {
        try {
            return rawAllocator.getTotalBytesAllocated();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    int targetBufferBytes() {
        return selectedBytes > 0 ? selectedBytes : baseBytes;
    }

    void trimAllocator() {
        try {
            rawAllocator.trim();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public long getBackBufferDurationUs(androidx.media3.exoplayer.analytics.PlayerId playerId) {
        if (isoSource) {
            // High-bitrate Blu-ray ISOs (60-100 Mbps) cannot afford 15s of already-played
            // back-buffer (120-180 MiB), which starves the 153 MiB forward buffer ceiling.
            return 0L;
        }
        long baseBackUs = super.getBackBufferDurationUs(playerId);
        if (demandingVideo && baseBackUs > 3_000_000L) {
            return 3_000_000L;
        }
        return baseBackUs;
    }

    @Override
    public boolean shouldContinueLoading(Parameters parameters) {
        int limit = targetBufferBytes();
        int allocated = allocatedBytes();
        // Hard heap ceiling: prevent prioritizeTimeOverSize from ever inflating 4K/BD ISO
        // buffers beyond the 128-154 MiB target into 400+ MiB 32-bit OOM territory.
        if (limit > 0 && allocated >= limit) {
            lastShouldContinueLoading = false;
            return false;
        }
        if (super.shouldContinueLoading(parameters)) {
            lastShouldContinueLoading = true;
            return true;
        }
        // Break Media3's pre-selection 12.5 MiB (DEFAULT_MIN_BUFFER_SIZE) deadlock:
        // before onTracksSelected runs (ready=false, bufferedDurationUs==0), DefaultLoadControl
        // caps loading at 12.5 MiB even when TvExoLoadControl's real budget is 48-154 MiB,
        // causing StuckPlayerException ("buffering and not loading for 4000 ms") on 4K ISOs.
        if (limit > 0
                && allocated < (limit * 90L / 100L)
                && parameters.bufferedDurationUs < 1_000_000L) {
            lastShouldContinueLoading = true;
            return true;
        }
        lastShouldContinueLoading = false;
        return false;
    }

    static boolean isDemandingVideo(int width, int height, int bitrate) {
        return com.poixtig.kino.media.KinoTvPlaybackTuning.isDemandingVideo(width, height, bitrate);
    }

    static int targetBytes(int base, boolean demanding, int heapMb, boolean lowRam, long headroom) {
        if (!demanding || lowRam || heapMb <= 128) return base;
        long budget = Math.min(96L, heapMb / 4) * MIB;
        return (int) Math.max(base, Math.min(budget, headroom / 3));
    }

    @Override
    public boolean shouldStartPlayback(Parameters p) {
        int allocated = allocatedBytes();
        int limit = targetBufferBytes();
        // Hard ceiling guard (ISO-only): break Media3 StuckPlayerException deadlock on 100+ Mbps
        // Blu-ray ISOs where byte-priority loading fills the allocator before bufferedDurationUs
        // advances. Non-ISO streams rely on time-based buffering without premature forced starts.
        long nowMs = android.os.SystemClock.elapsedRealtime();
        if (isoSource) {
            if (limit > 0 && allocated >= (limit * 92L / 100L)) {
                if (p.bufferedDurationUs >= 250_000L
                        && (nowMs - lastHighWaterEscapeMs >= HIGH_WATER_COOLDOWN_MS)) {
                    lastHighWaterEscapeMs = nowMs;
                    StartupTransferRate rate = startupRate;
                    if (rate != null) rate.abandon();
                    return true;
                }
            }
            if (limit > 0 && allocated >= (limit * 85L / 100L)) {
                if (p.bufferedDurationUs >= 250_000L
                        && (nowMs - lastHighWaterEscapeMs >= HIGH_WATER_COOLDOWN_MS)) {
                    lastHighWaterEscapeMs = nowMs;
                    StartupTransferRate rate = startupRate;
                    if (rate != null) rate.abandon();
                    return true;
                }
            }
        }
        // For high-bitrate Blu-ray ISOs or adaptive repeat-stall streams, build a deeper rebuffer
        // cushion (3s for ISO, up to 6s when adaptiveRebufferMs is bumped after >=3 stalls) unless
        // >=85% of the allocator budget is already full.
        if (p.rebuffering) {
            long minRebufUs = isoSource ? 3_000_000L : 0L;
            int adaptiveMs = adaptiveRebufferMs;
            if (adaptiveMs > 0) {
                minRebufUs = Math.max(minRebufUs, adaptiveMs * 1000L);
            }
            if (minRebufUs > 0L && p.bufferedDurationUs < minRebufUs) {
                if (limit <= 0 || allocated < (limit * 85L / 100L)) {
                    return false;
                }
            }
        } else if (isoSource && p.playbackPositionUs > 0L && p.bufferedDurationUs < 2_500_000L) {
            // Post-seek cushion for high-bitrate Blu-ray ISOs: accumulate 2.5s before resuming
            // so a single 1s+ netdisk CDN TTFB spike does not trigger an immediate Rebuffer #1.
            if (limit <= 0 || allocated < (limit * 85L / 100L)) {
                return false;
            }
        }
        if (!super.shouldStartPlayback(p)) return false;
        StartupTransferRate rate = startupRate;
        if (!progressiveVod || !demandingVideo || p.playbackSpeed > 1f) {
            if (rate != null) rate.abandon();
            return true;
        }
        long playoutUs =
                Util.getPlayoutDurationForMediaDuration(p.bufferedDurationUs, p.playbackSpeed);
        boolean normal =
                hasMovieReserve(
                        localFile, p.rebuffering, playoutUs, allocated, selectedBytes);
        if (rate == null) return normal;
        if (normal || p.rebuffering || p.playbackPositionUs != 0) {
            rate.abandon();
            return normal;
        }
        // Some progressive sources first publish duration after tracks. Consult the refreshed
        // timeline when needed, without carrying any data across source changes.
        if (durationUs <= 0) durationUs = movieDurationUs(p);
        if (rate.sustained(
                android.os.SystemClock.elapsedRealtime(), playoutUs, durationUs, selectedBps)) {
            rate.abandon();
            AppLog.i(
                    "TvExoLoadControl",
                    "Sustained UHD transfer, initial reserve " + playoutUs / 1000 + " ms");
            return true;
        }
        return false;
    }

    private long movieDurationUs(Parameters parameters) {
        int index = parameters.timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid);
        return index == C.INDEX_UNSET
                ? C.TIME_UNSET
                : parameters.timeline.getPeriod(index, moviePeriod).getDurationUs();
    }

    void finishInitialTransfer() {
        StartupTransferRate rate = startupRate;
        if (rate != null) rate.abandon();
    }

    static boolean hasMovieReserve(
            boolean localFile, boolean rebuffering, long playoutUs, int allocated, int target) {
        return com.poixtig.kino.media.KinoTvPlaybackTuning.hasMovieReserve(
                localFile, rebuffering, playoutUs, allocated, target);
    }
}
