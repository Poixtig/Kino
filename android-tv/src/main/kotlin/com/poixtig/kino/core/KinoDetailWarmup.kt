// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Dual-line detail screen warmup coordinator.
 * In addition to the active line, picks at most 1 fastest healthy backup line
 * (via NetdiskFastRace) and warms it up in parallel so line switching feels instant.
 */
object KinoDetailWarmup {

    interface WarmupCallback<L> {
        fun lineName(line: L): String
        fun isDeadGoProxy(line: L): Boolean
        fun warmupLine(line: L)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @JvmStatic
    fun <L> warmupPrimaryAndBestBackup(
        siteKey: String?,
        activeLine: L?,
        allLines: List<L>?,
        callback: WarmupCallback<L>,
    ) {
        if (activeLine != null) {
            callback.warmupLine(activeLine)
        }
        if (siteKey.isNullOrBlank() || allLines.isNullOrEmpty() || allLines.size < 2) return

        var bestBackup: L? = null
        var bestScore = Long.MAX_VALUE
        for (cand in allLines) {
            if (cand == null || cand === activeLine) continue
            if (callback.isDeadGoProxy(cand)) continue
            val name = callback.lineName(cand)
            if (name.isBlank() || NetdiskFastRace.isInCooldown(siteKey, name)) continue
            val score = NetdiskFastRace.scoreLine(siteKey, name)
            if (score < bestScore) {
                bestScore = score
                bestBackup = cand
            }
        }

        val chosen = bestBackup ?: return
        scope.launch {
            try {
                callback.warmupLine(chosen)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }
}
