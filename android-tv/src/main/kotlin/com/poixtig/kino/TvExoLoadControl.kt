// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.DefaultAllocator

/** Allows a larger, still heap-bounded read-ahead for demanding progressive movies. */
internal class TvExoLoadControl private constructor(
    private val rawAllocator: DefaultAllocator,
    profile: MoviePlayer.LoadControlProfile,
    private val memoryClassMb: Int,
    private val lowRam: Boolean,
) : DefaultLoadControl(
    rawAllocator,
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
    false,
) {
    private val baseBytes: Int = profile.targetBufferBytes

    @JvmField
    @Volatile
    var progressiveVod: Boolean = false

    @JvmField
    @Volatile
    var localFile: Boolean = false

    @JvmField
    @Volatile
    var isoSource: Boolean = false

    @JvmField
    @Volatile
    var liveStream: Boolean = false

    @JvmField
    @Volatile
    var adaptiveRebufferMs: Int = 0

    @JvmField
    @Volatile
    var lastShouldContinueLoading: Boolean = true

    private var lastHighWaterEscapeMs: Long = 0L

    @JvmField
    @Volatile
    var startupRate: StartupTransferRate? = null

    private var selectedBps: Long = 0L
    private var durationUs: Long = 0L
    private val moviePeriod = Timeline.Period()
    private var demandingVideo: Boolean = false
    private var selectedBytes: Int = 0

    constructor(
        profile: MoviePlayer.LoadControlProfile,
        memoryClassMb: Int,
        lowRam: Boolean,
    ) : this(
        DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        profile,
        memoryClassMb,
        lowRam,
    )

    override fun calculateTargetBufferBytes(
        parameters: LoadControl.Parameters,
        selections: Array<ExoTrackSelection?>,
    ): Int {
        demandingVideo = isoSource
        selectedBps = 0L
        durationUs = C.TIME_UNSET
        if (progressiveVod) {
            var allTrackRatesKnown = true
            durationUs = movieDurationUs(parameters)
            for (selection in selections) {
                if (selection == null) continue
                val type = selection.trackGroup.type
                if (type != C.TRACK_TYPE_AUDIO && type != C.TRACK_TYPE_VIDEO) continue
                val format = selection.selectedFormat
                if (type == C.TRACK_TYPE_VIDEO) {
                    demandingVideo = demandingVideo || isDemandingVideo(format.width, format.height, format.bitrate)
                }
                if (format.bitrate > 0) selectedBps += format.bitrate else allTrackRatesKnown = false
            }
            if (!allTrackRatesKnown) selectedBps = -1L
        }
        val heap = Runtime.getRuntime()
        val used = heap.totalMemory() - heap.freeMemory()
        val ownAllocated = maxOf(0L, allocatedBytes().toLong())
        val nonBufferUsed = maxOf(0L, used - ownAllocated)
        val maxHeap = minOf(heap.maxMemory(), memoryClassMb.toLong() * MIB)
        val headroom = maxOf(0L, maxHeap - nonBufferUsed)
        selectedBytes =
            com.poixtig.kino.media.KinoTvPlaybackTuning.targetBytesForPlayback(
                baseBytes,
                demandingVideo,
                isoSource,
                memoryClassMb,
                lowRam,
                headroom,
            )
        if (maxHeap > 0L && (nonBufferUsed * 100L) / maxHeap >= 65L && selectedBytes > 96 * MIB) {
            selectedBytes = 96 * MIB
        }
        return selectedBytes
    }

    fun canReadLargeChunks(): Boolean =
        com.poixtig.kino.media.KinoTvPlaybackTuning.canReadLargeChunks(lowRam, memoryClassMb)

    fun allocatedBytes(): Int =
        try {
            rawAllocator.totalBytesAllocated
        } catch (_: Throwable) {
            0
        }

    fun targetBufferBytes(): Int = if (selectedBytes > 0) selectedBytes else baseBytes

    fun trimAllocator() {
        try {
            rawAllocator.trim()
        } catch (_: Throwable) {
        }
    }

    override fun getBackBufferDurationUs(playerId: PlayerId): Long {
        if (isoSource) {
            // High-bitrate Blu-ray ISOs (60-100 Mbps) cannot afford 15s of already-played
            // back-buffer (120-180 MiB), which starves the 153 MiB forward buffer ceiling.
            return 0L
        }
        val baseBackUs = super.getBackBufferDurationUs(playerId)
        if (demandingVideo && baseBackUs > 3_000_000L) {
            return 3_000_000L
        }
        return baseBackUs
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val limit = targetBufferBytes()
        val allocated = allocatedBytes()
        // Hard heap ceiling: prevent prioritizeTimeOverSize from ever inflating 4K/BD ISO
        // buffers beyond the 128-154 MiB target into 400+ MiB 32-bit OOM territory.
        // Emergency starvation valve: if forward buffer is nearly empty (<1.5s) while
        // back-buffer/fragmentation pins allocated == limit, trim and allow up to +8 MiB
        // grace headroom so high-bitrate Remux streams never deadlock with loadPaused=true.
        if (limit > 0 && allocated >= limit) {
            if (parameters.bufferedDurationUs < 1_500_000L && allocated < limit + (8 * 1024 * 1024)) {
                trimAllocator()
                lastShouldContinueLoading = true
                return true
            }
            lastShouldContinueLoading = false
            return false
        }
        if (super.shouldContinueLoading(parameters)) {
            lastShouldContinueLoading = true
            return true
        }
        // Break Media3's pre-selection 12.5 MiB (DEFAULT_MIN_BUFFER_SIZE) deadlock:
        // before onTracksSelected runs (ready=false, bufferedDurationUs==0), DefaultLoadControl
        // caps loading at 12.5 MiB even when TvExoLoadControl's real budget is 48-154 MiB,
        // causing StuckPlayerException ("buffering and not loading for 4000 ms") on 4K ISOs.
        if (limit > 0 &&
            allocated < (limit * 90L / 100L) &&
            parameters.bufferedDurationUs < 1_000_000L
        ) {
            lastShouldContinueLoading = true
            return true
        }
        lastShouldContinueLoading = false
        return false
    }

    override fun shouldStartPlayback(p: LoadControl.Parameters): Boolean {
        val allocated = allocatedBytes()
        val limit = targetBufferBytes()
        // Hard ceiling guard (ISO-only): break Media3 StuckPlayerException deadlock on 100+ Mbps
        // Blu-ray ISOs where byte-priority loading fills the allocator before bufferedDurationUs
        // advances. Non-ISO streams rely on time-based buffering without premature forced starts.
        val nowMs = SystemClock.elapsedRealtime()
        if (isoSource) {
            if (limit > 0 && allocated >= (limit * 92L / 100L)) {
                if (p.bufferedDurationUs >= 250_000L &&
                    nowMs - lastHighWaterEscapeMs >= HIGH_WATER_COOLDOWN_MS
                ) {
                    lastHighWaterEscapeMs = nowMs
                    startupRate?.abandon()
                    return true
                }
            }
            if (limit > 0 && allocated >= (limit * 85L / 100L)) {
                if (p.bufferedDurationUs >= 250_000L &&
                    nowMs - lastHighWaterEscapeMs >= HIGH_WATER_COOLDOWN_MS
                ) {
                    lastHighWaterEscapeMs = nowMs
                    startupRate?.abandon()
                    return true
                }
            }
        }
        // For high-bitrate Blu-ray ISOs or adaptive repeat-stall streams, build a deeper rebuffer
        // cushion (3s for ISO, up to 6s when adaptiveRebufferMs is bumped after >=3 stalls) unless
        // >=85% of the allocator budget is already full.
        if (p.rebuffering) {
            var minRebufUs = if (isoSource) 5_500_000L else 0L
            val adaptiveMs = adaptiveRebufferMs
            if (adaptiveMs > 0) {
                minRebufUs = maxOf(minRebufUs, adaptiveMs * 1000L)
            }
            if (minRebufUs > 0L && p.bufferedDurationUs < minRebufUs) {
                if (limit <= 0 || allocated < (limit * 85L / 100L)) {
                    return false
                }
            }
        } else if (isoSource && p.playbackPositionUs == 0L && p.bufferedDurationUs < 3_500_000L) {
            // Initial startup cushion for 4K UHD Blu-ray ISOs (60-90 Mbps): build 3.5s before
            // first frame release so initial VBR spikes do not trigger an immediate Rebuffer #1.
            if (limit <= 0 || allocated < (limit * 80L / 100L)) {
                return false
            }
        } else if (isoSource && p.playbackPositionUs > 0L && p.bufferedDurationUs < 2_500_000L) {
            // Post-seek cushion for high-bitrate Blu-ray ISOs: accumulate 2.5s before resuming
            // so a single 1s+ netdisk CDN TTFB spike does not trigger an immediate Rebuffer #1.
            if (limit <= 0 || allocated < (limit * 85L / 100L)) {
                return false
            }
        }
        if (liveStream && !isoSource) {
            val livePlayoutUs =
                Util.getPlayoutDurationForMediaDuration(p.bufferedDurationUs, p.playbackSpeed)
            val liveThresholdUs = if (p.rebuffering) 1_500_000L else 600_000L
            if (livePlayoutUs >= liveThresholdUs) {
                startupRate?.abandon()
                return true
            }
            return false
        }
        if (!super.shouldStartPlayback(p)) return false
        val rate = startupRate
        if (!progressiveVod || !demandingVideo || p.playbackSpeed > 1f) {
            rate?.abandon()
            return true
        }
        val playoutUs =
            Util.getPlayoutDurationForMediaDuration(p.bufferedDurationUs, p.playbackSpeed)
        val normal =
            hasMovieReserve(localFile, p.rebuffering, playoutUs, allocated, selectedBytes)
        if (rate == null) return normal
        if (normal || p.rebuffering || p.playbackPositionUs != 0L) {
            rate.abandon()
            return normal
        }
        // Some progressive sources first publish duration after tracks. Consult the refreshed
        // timeline when needed, without carrying any data across source changes.
        if (durationUs <= 0L) durationUs = movieDurationUs(p)
        if (rate.sustained(SystemClock.elapsedRealtime(), playoutUs, durationUs, selectedBps)) {
            rate.abandon()
            AppLog.i("TvExoLoadControl", "Sustained UHD transfer, initial reserve ${playoutUs / 1000} ms")
            return true
        }
        return false
    }

    private fun movieDurationUs(parameters: LoadControl.Parameters): Long {
        val index = parameters.timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid)
        return if (index == C.INDEX_UNSET) {
            C.TIME_UNSET
        } else {
            parameters.timeline.getPeriod(index, moviePeriod).durationUs
        }
    }

    fun finishInitialTransfer() {
        startupRate?.abandon()
    }

    companion object {
        private const val MIB = 1024 * 1024
        private const val HIGH_WATER_COOLDOWN_MS = 1200L

        @JvmStatic
        fun isDemandingVideo(width: Int, height: Int, bitrate: Int): Boolean =
            com.poixtig.kino.media.KinoTvPlaybackTuning.isDemandingVideo(width, height, bitrate)

        @JvmStatic
        fun targetBytes(
            base: Int,
            demanding: Boolean,
            heapMb: Int,
            lowRam: Boolean,
            headroom: Long,
        ): Int {
            if (!demanding || lowRam || heapMb <= 128) return base
            val budget = minOf(96L, (heapMb / 4).toLong()) * MIB
            return maxOf(base.toLong(), minOf(budget, headroom / 3L)).toInt()
        }

        @JvmStatic
        fun hasMovieReserve(
            localFile: Boolean,
            rebuffering: Boolean,
            playoutUs: Long,
            allocated: Int,
            target: Int,
        ): Boolean =
            com.poixtig.kino.media.KinoTvPlaybackTuning.hasMovieReserve(
                localFile,
                rebuffering,
                playoutUs,
                allocated,
                target,
            )
    }
}
