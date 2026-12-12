package com.poixtig.kino.core

import android.content.ComponentCallbacks2
import com.poixtig.kino.media.KinoHlsPrefetcher
import com.poixtig.kino.media.KinoStallRecoveryPolicy

/**
 * Unified Dalvik heap memory guardian for 32-bit Android TV devices.
 * Coordinates cache eviction across resolve cache, CatPaw cache, episode prefetcher, and HLS segment cache.
 */
object KinoMemoryGuardian {

    @JvmStatic
    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            KinoHlsPrefetcher.clear()
            KinoEpisodePrefetcher.cancelPending()
            KinoCatPawCache.clear()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            NetdiskResolveCache.clear()
            KinoNetworkDns.clear()
            KinoCmsHttpClient.clearCaches()
            KinoSiteHealthTracker.clear()
        }
    }

    @JvmStatic
    fun onLowMemory() {
        KinoHlsPrefetcher.clear()
        KinoEpisodePrefetcher.cancelPending()
        KinoCatPawCache.clear()
        NetdiskResolveCache.clear()
        KinoNetworkDns.clear()
        KinoCmsHttpClient.clearCaches()
        KinoSiteHealthTracker.clear()
        KinoStallRecoveryPolicy.clearAll()
    }

    @JvmStatic
    fun onPrepareHeavyPlayback() {
        val runtime = Runtime.getRuntime()
        val used = runtime.totalMemory() - runtime.freeMemory()
        val maxMem = runtime.maxMemory()
        if (maxMem > 0L && (used.toDouble() / maxMem.toDouble()) > 0.72) {
            KinoHlsPrefetcher.clear()
            KinoCatPawCache.clear()
        }
    }
}
