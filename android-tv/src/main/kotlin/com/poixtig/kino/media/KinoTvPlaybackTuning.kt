// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlin.math.max
import kotlin.math.min

/**
 * Hardware-aware playback buffer & heap-budget engine tuned for Android TV devices
 * (scales smoothly from 128/192 MiB boxes up to 512 MiB largeHeap TVs).
 */
object KinoTvPlaybackTuning {

    private const val MIB = 1024L * 1024L
    private const val UHD_MIN_WIDTH = 3840
    private const val UHD_MIN_HEIGHT = 2160
    private const val DEMANDING_BITRATE_BPS = 32_000_000
    private const val FAST_START_RESERVE_US = 800_000L
    private const val REBUFFER_RESERVE_US = 3_000_000L
    private const val DEFAULT_VOD_CAP_MIB = 128L
    private const val ISO_CAP_MIB = 154L
    private const val MIN_BUDGET_MIB = 16L
    private const val HEADROOM_RESERVE_MIB = 96L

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
     * Heap-safe dynamic buffer target for 4K UHD & Blu-ray ISO playback:
     * bounds allocations to min(30% of maxHeap, max(16 MiB, headroom - 96 MiB)) so 32-bit
     * 512 MiB largeHeap TVs stay within 128 MiB for regular VOD (and up to ~154 MiB for BD ISO)
     * without triggering GC pauses or OOM.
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
        if (lowRam || heapMb <= 128) return base
        val maxHeapBytes = heapMb.toLong() * MIB
        val ratioCap = (maxHeapBytes * 30L) / 100L
        val safeHeadroom = max(MIN_BUDGET_MIB * MIB, headroom - HEADROOM_RESERVE_MIB * MIB)
        val budget = min(ratioCap, safeHeadroom)
        if (isoSource) {
            return max(MIN_BUDGET_MIB * MIB, min(ISO_CAP_MIB * MIB, budget)).toInt()
        }
        val desired =
            if (demanding) {
                min(DEFAULT_VOD_CAP_MIB * MIB, max(base.toLong(), MIN_BUDGET_MIB * MIB))
            } else {
                min(DEFAULT_VOD_CAP_MIB * MIB, max(base.toLong(), MIN_BUDGET_MIB * MIB))
            }
        return max(MIN_BUDGET_MIB * MIB, min(desired, budget)).toInt()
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
