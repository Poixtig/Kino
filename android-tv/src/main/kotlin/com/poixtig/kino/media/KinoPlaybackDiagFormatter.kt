// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

/**
 * Pure playback diagnostics, Netdiag route-unification, and stall/under-speed policy helpers
 * extracted from MoviePlayer.java.
 */
object KinoPlaybackDiagFormatter {

    data class NetdiagResult(
        val line: String,
        val isoBitrateKbps: Long,
    )

    @JvmStatic
    fun shouldWarnIsoUnderSpeed(
        ewmaBytesPerSec: Long,
        liveBytesPerSec: Long,
        requiredBytesPerSec: Long,
        bufMs: Long,
        allocMiB: Int,
        targetMiB: Int,
    ): Boolean {
        if (ewmaBytesPerSec <= 0L || requiredBytesPerSec <= 0L) return false
        if (liveBytesPerSec >= (requiredBytesPerSec * 85L) / 100L) return false
        if (bufMs >= 15_000L) return false
        if (targetMiB > 0 && allocMiB * 100 >= targetMiB * 80) return false
        return ewmaBytesPerSec < (requiredBytesPerSec * 75L) / 100L
    }

    @JvmStatic
    fun isTrackSwitchMicroRebuffer(
        sinceTrackSwitchMs: Long,
        bufMs: Long,
        isIso: Boolean,
    ): Boolean {
        if (sinceTrackSwitchMs < 0L) return false
        if (sinceTrackSwitchMs <= 3_500L && bufMs >= 5_000L) return true
        return isIso && sinceTrackSwitchMs <= 1_500L
    }

    @JvmStatic
    fun formatUnifiedNetdiag(
        rustSnap: KinoRustStreamEngine.RustDiagSnapshot?,
        kcacheSid: String?,
        kcacheProvider: String?,
        kcacheMode: String?,
        kcacheBitrateKbps: Long,
        kcacheRateBps: Long,
        kcacheHost: String?,
        kcacheSliceBytes: Int,
        kcacheLanes: Int,
        kcacheTtfbMs: Long,
        kcacheRetries: Int,
        kcacheHitPct: Int,
        activeIsoMountedUrl: String?,
        liveRate: Long,
        bufMs: Long,
        allocMiB: Int,
        targetMiB: Int,
        isHlsProxy: Boolean = false,
        hlsUpstreamHost: String = "-",
        hlsUpstreamTtfbMs: Long = 0L,
    ): NetdiagResult {
        if (rustSnap != null) {
            val effectiveRate = if (rustSnap.rateBytesPerSec > 0L) rustSnap.rateBytesPerSec else liveRate
            val line = KinoNetdiag.formatSummary(
                rustSnap.sid,
                rustSnap.provider,
                rustSnap.modeCode,
                rustSnap.bitrateKbps,
                effectiveRate,
                bufMs,
                allocMiB,
                targetMiB,
                rustSnap.host,
                rustSnap.sliceBytes,
                rustSnap.lanes,
                rustSnap.ttfbMs,
                rustSnap.retries,
                rustSnap.cacheHitPercent,
            )
            return NetdiagResult(line, 0L)
        }
        if (kcacheSid != null && kcacheProvider != null && kcacheMode != null) {
            val effectiveRate = if (kcacheRateBps > 0L) kcacheRateBps else liveRate
            val line = KinoNetdiag.formatSummary(
                kcacheSid,
                kcacheProvider,
                kcacheMode,
                kcacheBitrateKbps,
                effectiveRate,
                bufMs,
                allocMiB,
                targetMiB,
                kcacheHost ?: "",
                kcacheSliceBytes,
                kcacheLanes,
                kcacheTtfbMs,
                kcacheRetries,
                kcacheHitPct,
            )
            return NetdiagResult(line, 0L)
        }
        var isoBitrateKbps = 0L
        var isoLanes = 1
        var isoHost = "-"
        var isoTtfb = 0L
        var isoSliceBytes = 0
        var isoRetries = 0
        if (activeIsoMountedUrl != null) {
            val isoSnap = KinoIsoEngine.getRuntimeSnapshot(activeIsoMountedUrl)
            if (isoSnap != null) {
                isoBitrateKbps = isoSnap.avgBitrateBps / 1000L
                isoLanes = maxOf(1, isoSnap.activeThreads)
                isoHost = isoSnap.upstreamHost
                isoTtfb = isoSnap.lastTtfbMs
                isoSliceBytes = isoSnap.lastSliceBytes
                isoRetries = isoSnap.totalRetries
            }
        }
        val effectiveProvider =
            when {
                activeIsoMountedUrl != null -> "iso"
                isHlsProxy -> "hls"
                else -> "direct"
            }
        val effectiveHost =
            if (activeIsoMountedUrl == null && isHlsProxy && hlsUpstreamHost.isNotEmpty()) {
                hlsUpstreamHost
            } else {
                isoHost
            }
        val effectiveTtfb =
            if (activeIsoMountedUrl == null && isHlsProxy && hlsUpstreamTtfbMs > 0L) {
                hlsUpstreamTtfbMs
            } else {
                isoTtfb
            }
        val line = KinoNetdiag.formatSummary(
            "-",
            effectiveProvider,
            "S",
            isoBitrateKbps,
            liveRate,
            bufMs,
            allocMiB,
            targetMiB,
            effectiveHost,
            isoSliceBytes,
            isoLanes,
            effectiveTtfb,
            isoRetries,
            0,
        )
        return NetdiagResult(line, isoBitrateKbps)
    }
}
