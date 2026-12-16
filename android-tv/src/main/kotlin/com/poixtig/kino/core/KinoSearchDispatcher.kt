// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlin.math.max
import kotlin.math.min

/**
 * Hardware-bounded search pool & timeout coordinator for TV multi-site aggregation.
 * Caps concurrent threads on 32-bit Android TV devices so parallel source probing never causes GC spikes.
 */
object KinoSearchDispatcher {

    @JvmStatic
    fun clampMaxPoolThreads(cap: Int, lowRam: Boolean): Int {
        val hardwareCeiling = if (lowRam) 8 else 14
        return max(4, min(hardwareCeiling, cap))
    }

    @JvmStatic
    fun computePoolCapacity(base: Int, wedged: Int, maxCap: Int): Int {
        val safeBase = max(2, min(8, base))
        val safeCap = max(safeBase, min(16, maxCap))
        return max(2, min(safeCap, safeBase + max(0, wedged)))
    }

    @JvmStatic
    fun computeSessionTimeoutMs(
        sourceCount: Int,
        perSourceTimeoutMs: Long,
        pluginThreads: Int,
    ): Long {
        val threads = max(2, pluginThreads)
        val perSiteBudget = min(max(2_000L, perSourceTimeoutMs), 6_000L)
        val est = ((max(1, sourceCount) + threads - 1L) / threads) * perSiteBudget + 45_000L
        return max(90_000L, min(360_000L, est))
    }

    @JvmStatic
    fun computeExhaustionGraceMs(requestMs: Long, sessionMs: Long): Long {
        return min(max(requestMs * 2L, 200L), max(200L, sessionMs / 2L))
    }
}
