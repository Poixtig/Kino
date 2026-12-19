// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.source.Warehouse
import org.json.JSONObject

/**
 * Warehouse/depot listing, active label resolution, and subscription/depot switch builders
 * extracted from [TvMultiSourceStore].
 */
internal object KinoMultiSourceWarehouseResolver {

    @JvmStatic
    fun listSwitchableWarehouses(
        store: TvMultiSourceStore,
        library: ConfigLibrary?,
        activeConfig: Cms.Config?,
    ): List<TvMultiSourceStore.WarehouseOption> {
        val out = ArrayList<TvMultiSourceStore.WarehouseOption>()
        val st = store.readState()
        if (st.initialized && st.subscriptions.isNotEmpty()) {
            var libEntries: List<ConfigLibrary.Entry> = emptyList()
            if (library != null) {
                try {
                    libEntries = library.entries()
                } catch (_: Throwable) {
                }
            }
            var activeSubId = st.currentSubscriptionId
            if (activeSubId.isNullOrEmpty()) {
                for (r in st.subscriptions) {
                    if (r != null && r.enabled) {
                        activeSubId = r.id
                        break
                    }
                }
            }
            for (rec in st.subscriptions) {
                if (rec == null) continue
                val isCurrentSub = rec.enabled && rec.id == activeSubId
                val entry = TvMultiSourceStore.findLibraryEntry(libEntries, rec)
                var rawRoot = JSONObject()
                if (entry != null && library != null) {
                    try {
                        rawRoot = TvMultiSourceStore.parseRootOrEmpty(library.raw(entry))
                    } catch (_: Throwable) {
                    }
                }
                val leafOrigin = rawRoot.optString(Warehouse.ORIGIN, "").trim()
                val warehouseRoot = rawRoot.optString(Warehouse.ROOT, rec.origin.orEmpty()).trim()
                val depots = rawRoot.optJSONArray(Warehouse.DEPOTS)
                out.add(
                    TvMultiSourceStore.WarehouseOption(
                        TvMultiSourceStore.WarehouseOption.KIND_SUBSCRIPTION,
                        rec.id,
                        rec.name,
                        warehouseRoot,
                        "",
                        rec.origin,
                        isCurrentSub,
                        rec.enabled,
                        rec.totalSiteCount,
                    ),
                )
                if (depots != null && depots.length() > 0) {
                    for (i in 0 until depots.length()) {
                        val dep = depots.optJSONObject(i) ?: continue
                        val dUrl = dep.optString("url", "").trim()
                        if (dUrl.isEmpty()) continue
                        var dName = dep.optString("name", "").trim()
                        if (dName.isEmpty()) dName = "子仓库 ${i + 1}"
                        val isCurrentDepot = rec.enabled && dUrl == leafOrigin
                        out.add(
                            TvMultiSourceStore.WarehouseOption(
                                TvMultiSourceStore.WarehouseOption.KIND_DEPOT,
                                rec.id,
                                rec.name,
                                warehouseRoot,
                                dName,
                                dUrl,
                                isCurrentDepot,
                                rec.enabled,
                                rec.totalSiteCount,
                            ),
                        )
                    }
                }
            }
            return out
        }
        val activeDepots = activeConfig?.depots
        if (activeConfig != null && activeDepots != null && activeDepots.length() > 0) {
            val curOrigin = activeConfig.origin?.trim().orEmpty()
            val fallbackWarehouse = activeConfig.warehouse.orEmpty()
            val siteCount = activeConfig.sites?.size ?: 0
            for (i in 0 until activeDepots.length()) {
                val dep = activeDepots.optJSONObject(i) ?: continue
                val dUrl = dep.optString("url", "").trim()
                if (dUrl.isEmpty()) continue
                var dName = dep.optString("name", "").trim()
                if (dName.isEmpty()) dName = "子仓库 ${i + 1}"
                val subId = dep.optString("_subId", "").trim()
                val root = dep.optString("_warehouseRoot", fallbackWarehouse).trim()
                out.add(
                    TvMultiSourceStore.WarehouseOption(
                        TvMultiSourceStore.WarehouseOption.KIND_DEPOT,
                        subId,
                        "",
                        root,
                        dName,
                        dUrl,
                        dUrl == curOrigin,
                        true,
                        siteCount,
                    ),
                )
            }
        }
        return out
    }

    @JvmStatic
    fun resolveActiveWarehouseLabel(
        store: TvMultiSourceStore,
        library: ConfigLibrary?,
        activeConfig: Cms.Config?,
    ): String {
        val st = store.readState()
        if (st.initialized && st.subscriptions.isNotEmpty()) {
            var active = st.findById(st.currentSubscriptionId)
            if (active == null || !active.enabled) {
                for (r in st.subscriptions) {
                    if (r != null && r.enabled) {
                        active = r
                        break
                    }
                }
            }
            if (active != null) {
                val activeName = active.name?.trim().orEmpty()
                if (library != null) {
                    try {
                        val entry = TvMultiSourceStore.findLibraryEntry(library.entries(), active)
                        if (entry != null) {
                            val rawRoot = TvMultiSourceStore.parseRootOrEmpty(library.raw(entry))
                            val leafOrigin = rawRoot.optString(Warehouse.ORIGIN, "").trim()
                            val depots = rawRoot.optJSONArray(Warehouse.DEPOTS)
                            if (depots != null && leafOrigin.isNotEmpty()) {
                                for (i in 0 until depots.length()) {
                                    val dep = depots.optJSONObject(i) ?: continue
                                    if (leafOrigin == dep.optString("url", "").trim()) {
                                        val dName = dep.optString("name", "").trim()
                                        if (dName.isNotEmpty()) {
                                            return if (activeName.isEmpty() || activeName == dName) {
                                                dName
                                            } else {
                                                "$activeName · $dName"
                                            }
                                        }
                                        break
                                    }
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
                if (activeName.isNotEmpty()) {
                    return activeName
                }
            }
        }
        if (activeConfig != null) {
            val depots = activeConfig.depots
            val rawOrigin = activeConfig.origin
            if (depots != null && rawOrigin != null) {
                val curOrigin = rawOrigin.trim()
                for (i in 0 until depots.length()) {
                    val dep = depots.optJSONObject(i)
                    if (dep != null && curOrigin == dep.optString("url", "").trim()) {
                        val dName = dep.optString("name", "").trim()
                        if (dName.isNotEmpty()) return dName
                    }
                }
            }
            val derived = SubscriptionManager.deriveGroupName("", activeConfig.origin, activeConfig, 1, null)
            if (!derived.isNullOrBlank()) return derived.trim()
        }
        return "默认片库"
    }

    @JvmStatic
    @Throws(Exception::class)
    fun activateSubscriptionAndBuild(
        store: TvMultiSourceStore,
        library: ConfigLibrary?,
        subscriptionId: String?,
        preferredSiteKey: String?,
        availability: TvMultiSourceStore.SiteAvailability?,
    ): TvMultiSourceStore.EffectiveBuild {
        store.setSubscriptionEnabled(subscriptionId, true)
        val st = store.readState()
        val rec = st.findById(subscriptionId)
        if (rec != null) {
            selectFirstAvailableSite(store, library, rec, availability)
        }
        return store.buildEffectiveConfig(library, preferredSiteKey, availability)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun switchDepotAndBuild(
        store: TvMultiSourceStore,
        library: ConfigLibrary?,
        subId: String?,
        warehouseRoot: String?,
        selectedLeaf: Cms.Config?,
        preferredSiteKey: String?,
        availability: TvMultiSourceStore.SiteAvailability?,
        updatedAt: Long,
    ): TvMultiSourceStore.EffectiveBuild {
        val rec = store.switchSubscriptionDepot(library, subId, warehouseRoot, selectedLeaf, updatedAt)
        if (rec != null && availability != null && library != null) {
            selectFirstAvailableSite(store, library, rec, availability)
        }
        return store.buildEffectiveConfig(library, preferredSiteKey, availability)
    }

    private fun selectFirstAvailableSite(
        store: TvMultiSourceStore,
        library: ConfigLibrary?,
        rec: TvMultiSourceStore.SubscriptionRecord,
        availability: TvMultiSourceStore.SiteAvailability?,
    ) {
        val sites = store.listSitesInSubscription(library, rec)
        var subCfg: Cms.Config? = null
        if (availability != null && library != null) {
            try {
                val entry = TvMultiSourceStore.findLibraryEntry(library.entries(), rec)
                if (entry != null) {
                    subCfg = Cms.parseConfig(library.raw(entry), rec.origin)
                }
            } catch (_: Throwable) {
            }
        }
        val disabled = rec.disabledSiteKeys
        var pick: Cms.Site? = null
        for (s in sites) {
            if (s != null &&
                s.key != null &&
                (disabled == null || !disabled.contains(s.key)) &&
                (availability == null || availability.isAvailable(subCfg, s))
            ) {
                pick = s
                break
            }
        }
        if (pick != null) {
            store.setCurrentSite(TvMultiSourceStore.stableSiteKey(rec.id, pick.key), rec.id, pick.key)
        } else {
            store.setCurrentSite("", rec.id, "")
        }
    }
}
