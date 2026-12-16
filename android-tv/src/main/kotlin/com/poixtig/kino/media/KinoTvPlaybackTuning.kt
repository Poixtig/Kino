// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlin.math.max
import kotlin.math.min

/**
 * Hardware-aware playback buffer & heap-budget engine tuned for 32-bit Android TV devices
 * (32-bit armeabi-v7a Android TV devices).
 */
object KinoTvPlaybackTuning {

    private const val MIB = 1024L * 1024L
    private const val UHD_MIN_WIDTH = 3840
    private const val UHD_MIN_HEIGHT = 2160
    private const val DEMANDING_BITRATE_BPS = 32_000_000
    private const val FAST_START_RESERVE_US = 800_000L
    private const val REBUFFER_RESERVE_US = 3_000_000L

    @JvmStatic
    fun isDemandingVideo(width: Int, height: Int, bitrate: Int): Boolean {
        return width >= UHD_MIN_WIDTH || height >= UHD_MIN_HEIGHT || bitrate >= DEMANDING_BITRATE_BPS
    }

    @JvmStatic
    fun targetBytes(
        base: Int,
        demanding: Boolean,
        heapMb: Int,
        lowRam: Boolean,
        headroom: Long,
    ): Int {
        if (!demanding || lowRam || heapMb <= 128) return base
        val budget = min(96L, (heapMb / 4).toLong()) * MIB
        val safeHeadroom = max(0L, headroom) / 3L
        return max(base.toLong(), min(budget, safeHeadroom)).toInt()
    }

    /**
     * Heap-safe dynamic buffer target for 4K UHD & Blu-ray ISO playback (inspired by BieCuiLe
     * ExoConfig's heap-percentage ceiling, capped conservatively at 42% of heap / 55% of live
     * headroom so 32-bit 192 MiB TV devices get ~72–80 MiB (~6–7s of 100 Mbps ISO) without OOM).
     */
    @JvmStatic
    fun targetBytesForPlayback(
        base: Int,
        demanding: Boolean,
        isoSource: Boolean,
        heapMb: Int,
        lowRam: Boolean,
        headroom: Long,
    ): Int {
        if ((!demanding && !isoSource) || lowRam || heapMb <= 128) return base
        val budget = min(128L, (heapMb.toLong() * 42L) / 100L) * MIB
        val safeHeadroom = (max(0L, headroom) * 55L) / 100L
        return max(base.toLong(), min(budget, safeHeadroom)).toInt()
    }

    @JvmStatic
    fun calculateHeapSafeBudget(
        baseBytes: Int,
        demanding: Boolean,
        memoryClassMb: Int,
        lowRam: Boolean,
    ): Int {
        val runtime = Runtime.getRuntime()
        val used = runtime.totalMemory() - runtime.freeMemory()
        val cap = min(runtime.maxMemory(), memoryClassMb.toLong() * MIB)
        val headroom = max(0L, cap - used)
        return targetBytes(baseBytes, demanding, memoryClassMb, lowRam, headroom)
    }

    @JvmStatic
    fun canReadLargeChunks(lowRam: Boolean, memoryClassMb: Int): Boolean {
        return !lowRam && memoryClassMb >= 192
    }

    @JvmStatic
    fun hasMovieReserve(
        localFile: Boolean,
        rebuffering: Boolean,
        playoutUs: Long,
        allocated: Int,
        target: Int,
    ): Boolean {
        if (localFile && !rebuffering) return true
        val thresholdUs = if (rebuffering) REBUFFER_RESERVE_US else FAST_START_RESERVE_US
        return playoutUs >= thresholdUs || (target > 0 && allocated >= target)
    }
}
