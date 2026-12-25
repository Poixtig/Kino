/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino.search

import com.poixtig.kino.*

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM unified memory budget for Android TV global search across initial search, single-source
 * retry, and pagination.
 */
object TvSearchBudget {
    const val LOW_RAM_TV_GLOBAL_CAP: Int = 900
    const val STANDARD_TV_GLOBAL_CAP: Int = 2000
    const val NON_TV_GLOBAL_CAP: Int = 2400

    const val LOW_RAM_TV_PAGE_STEP: Int = 60
    const val STANDARD_TV_PAGE_STEP: Int = 120
    const val NON_TV_PAGE_STEP: Int = 24

    @JvmStatic
    fun globalCap(tvDevice: Boolean, lowRamTv: Boolean): Int {
        if (!tvDevice) return NON_TV_GLOBAL_CAP
        return if (lowRamTv) LOW_RAM_TV_GLOBAL_CAP else STANDARD_TV_GLOBAL_CAP
    }

    @JvmStatic
    fun pageStepCap(tvDevice: Boolean, lowRamTv: Boolean): Int {
        if (!tvDevice) return NON_TV_PAGE_STEP
        return if (lowRamTv) LOW_RAM_TV_PAGE_STEP else STANDARD_TV_PAGE_STEP
    }

    @JvmStatic
    fun initialPerSourceCap(sourceCount: Int, tvDevice: Boolean, lowRamTv: Boolean): Int {
        val gCap = globalCap(tvDevice, lowRamTv)
        val step = pageStepCap(tvDevice, lowRamTv)
        val safeSources = max(1, sourceCount)
        val fairShare = gCap / safeSources
        return max(1, min(step, fairShare))
    }

    @JvmStatic
    internal fun enforceGlobalPagesCap(
        pagesBySite: MutableMap<String, TvSearchPages>?,
        protectedSiteKey: String?,
        globalCap: Int
    ): Boolean =
        KinoSearchBudgetEvictionSupport.enforceGlobalPagesCap(
            pagesBySite,
            protectedSiteKey,
            globalCap
        )

    @JvmStatic
    fun enforceGlobalResultsCap(
        results: MutableMap<String, GlobalSearchScreen.SourceResult>?,
        protectedSiteKey: String?,
        globalCap: Int
    ): Boolean =
        enforceGlobalResultsCap(results, protectedSiteKey, "", emptyList(), globalCap)

    class ProtectedItem(siteKey: String?, vodId: String?) {
        @JvmField
        val siteKey: String = siteKey ?: ""

        @JvmField
        val vodId: String = vodId ?: ""
    }

    @JvmStatic
    fun enforceGlobalResultsCap(
        results: MutableMap<String, GlobalSearchScreen.SourceResult>?,
        activeFilterKey: String?,
        incomingSiteKey: String?,
        protectedVisibleKeys: Collection<String>?,
        globalCap: Int
    ): Boolean =
        enforceGlobalResultsCapWithFloors(
            results,
            activeFilterKey,
            incomingSiteKey,
            computeMinKeepBySite(results, protectedVisibleKeys),
            globalCap
        )

    @JvmStatic
    fun enforceGlobalResultsCapByItems(
        results: MutableMap<String, GlobalSearchScreen.SourceResult>?,
        activeFilterKey: String?,
        incomingSiteKey: String?,
        protectedItems: Collection<ProtectedItem>?,
        globalCap: Int
    ): Boolean =
        enforceGlobalResultsCapWithFloors(
            results,
            activeFilterKey,
            incomingSiteKey,
            computeMinKeepByItems(results, protectedItems),
            globalCap
        )

    private fun enforceGlobalResultsCapWithFloors(
        results: MutableMap<String, GlobalSearchScreen.SourceResult>?,
        activeFilterKey: String?,
        incomingSiteKey: String?,
        minKeepBySite: Map<String, Int>,
        globalCap: Int
    ): Boolean =
        KinoSearchBudgetEvictionSupport.enforceGlobalResultsCapWithFloors(
            results,
            activeFilterKey,
            incomingSiteKey,
            minKeepBySite,
            globalCap
        )

    private fun computeMinKeepByItems(
        results: Map<String, GlobalSearchScreen.SourceResult>?,
        protectedItems: Collection<ProtectedItem>?
    ): Map<String, Int> {
        if (results.isNullOrEmpty()) return emptyMap()
        return KinoSearchBudgetEvictionSupport.computeMinKeepByItems(results, protectedItems)
    }

    private fun computeMinKeepBySite(
        results: Map<String, GlobalSearchScreen.SourceResult>?,
        protectedVisibleKeys: Collection<String>?
    ): Map<String, Int> {
        if (results.isNullOrEmpty()) return emptyMap()
        return KinoSearchBudgetEvictionSupport.computeMinKeepBySite(results, protectedVisibleKeys)
    }

    /**
     * Thread-safe one-shot handoff table for initial/retry [TvSearchPages] batches.
     */
    internal class BatchHandoff {
        private val pending = HashMap<String, TvSearchPages>()
        private val settled = HashSet<String>()
        private var closed: Boolean = false

        @Synchronized
        fun put(siteKey: String?, pages: TvSearchPages?): Boolean {
            if (closed || siteKey == null || pages == null || settled.contains(siteKey)) {
                return false
            }
            pending[siteKey] = pages
            return true
        }

        @Synchronized
        fun take(siteKey: String?, accept: Boolean): TvSearchPages? {
            if (siteKey == null) return null
            settled.add(siteKey)
            val pages = pending.remove(siteKey)
            return if (closed || !accept) null else pages
        }

        @Synchronized
        fun close() {
            closed = true
            pending.clear()
            settled.clear()
        }

        @Synchronized
        fun pendingCount(): Int = pending.size

        @Synchronized
        fun pendingValuesSnapshot(): Collection<TvSearchPages> = ArrayList(pending.values)
    }
}
