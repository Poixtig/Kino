// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Callable

/**
 * Silent N+1 episode prefetcher using structured coroutines.
 * Waits 8 seconds after current episode starts so it never competes with initial buffering.
 */
object KinoEpisodePrefetcher {

    private const val STARTUP_SETTLE_DELAY_MS = 8_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeJob: Job? = null

    @JvmStatic
    fun scheduleNextEpisode(
        siteKey: String?,
        flag: String?,
        nextEpisodeId: String?,
        resolver: Callable<String?>,
    ) {
        activeJob?.cancel()
        if (siteKey.isNullOrBlank() || nextEpisodeId.isNullOrBlank()) return
        if (NetdiskFastRace.isInCooldown(siteKey, flag)) return

        val key = siteKey
        val lineFlag = flag.orEmpty()
        val epId = nextEpisodeId.trim()
        activeJob = scope.launch {
            delay(STARTUP_SETTLE_DELAY_MS)
            NetdiskResolveCache.prefetch(key, lineFlag, epId, resolver)
        }
    }

    @JvmStatic
    fun cancelPending() {
        activeJob?.cancel()
        activeJob = null
    }
}
