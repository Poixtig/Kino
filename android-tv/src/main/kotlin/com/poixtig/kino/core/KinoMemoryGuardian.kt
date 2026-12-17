// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.content.ComponentCallbacks2
import com.poixtig.kino.media.KinoDanmuRuntime
import com.poixtig.kino.media.KinoEpgRuntime
import com.poixtig.kino.media.KinoHlsPrefetcher
import com.poixtig.kino.media.KinoIsoEngine
import com.poixtig.kino.media.KinoStallRecoveryPolicy

/**
 * Unified Dalvik heap memory guardian for 32-bit Android TV devices.
 * Coordinates cache eviction across resolve cache, episode prefetcher, danmu cache, and HLS segment cache.
 */
object KinoMemoryGuardian {

    @JvmStatic
    fun onTrimMemory(level: Int) {
        KinoImageBudget.dispatchTrim(level)
        KinoArtworkRuntime.dispatchTrim(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            KinoHlsPrefetcher.clear()
            KinoEpisodePrefetcher.cancelPending()
            KinoDanmuRuntime.trimAllCaches()
            KinoEpgRuntime.clearCaches()
            KinoIsoEngine.trimIdleCaches()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            NetdiskResolveCache.clear()
            KinoNetworkDns.clear()
            KinoCmsHttpClient.clearCaches()
            KinoSiteHealthTracker.clear()
            KinoPosterPipeline.cancelAll()
            KinoEpgRuntime.clearCaches()
        }
    }

    @JvmStatic
    fun onLowMemory() {
        KinoImageBudget.dispatchTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        KinoArtworkRuntime.dispatchTrim(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        KinoPosterPipeline.cancelAll()
        KinoHlsPrefetcher.clear()
        KinoEpisodePrefetcher.cancelPending()
        NetdiskResolveCache.clear()
        KinoNetworkDns.clear()
        KinoCmsHttpClient.clearCaches()
        KinoSiteHealthTracker.clear()
        KinoStallRecoveryPolicy.clearAll()
        KinoEpgRuntime.clearCaches()
        KinoDanmuRuntime.trimAllCaches()
        KinoIsoEngine.trimIdleCaches()
    }

    @JvmStatic
    fun onPrepareHeavyPlayback() {
        if (KinoImageBudget.isUnderMemoryPressure()) {
            KinoImageBudget.dispatchTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            KinoArtworkRuntime.dispatchTrim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            KinoHlsPrefetcher.clear()
            KinoDanmuRuntime.trimAllCaches()
            KinoEpgRuntime.clearCaches()
            KinoIsoEngine.trimIdleCaches()
        }
    }
}
