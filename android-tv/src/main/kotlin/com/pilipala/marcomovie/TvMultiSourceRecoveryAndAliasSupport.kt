// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/**
 * Damaged subscription snapshot recovery, built-site alias attachment, and stored-site key
 * resolution extracted from [TvMultiSourceStore].
 */
internal object TvMultiSourceRecoveryAndAliasSupport {

    private fun extractSiteRoutes(
        subId: String,
        rawJson: String,
        origin: String?
    ): List<KinoMultiSourceRouteSignature.SiteRouteSignature> =
        KinoMultiSourceRouteSignature.extractSiteRoutes(subId, rawJson, origin)

    private class CleanSnapshotCandidate(
        val digest: String,
        val raw: String,
        val siteCount: Int,
        val lastModified: Long,
        val routesCompatible: Boolean
    )

    /**
     * Attempts safe recovery for a subscription whose active ConfigLibrary snapshot was previously
     * overwritten by a filtered runtime config (containing derived `::shortId` keys). Keeps all
     * user switches (`enabled`, `disabledSiteKeys`) intact and restores ONLY when a verified clean
     * generation matches surviving raw keys AND actual engine route identity (`type`, `api`,
     * canonical `ext`, and effective `jar` for CSP) — using trusted `cleanHistory` first, then an
     * unambiguous unique newest timestamp on legacy disks.
     */
    @JvmStatic
    fun tryRecoverDamagedSubscriptionRaw(
        store: TvMultiSourceStore?,
        library: ConfigLibrary?,
        rec: TvMultiSourceStore.SubscriptionRecord?
    ): Boolean {
        if (store == null ||
            library == null ||
            rec == null ||
            library.directory == null ||
            !library.directory.isDirectory
        ) {
            return false
        }
        try {
            val startRev = store.readState().revision
            val entry = TvMultiSourceStore.findLibraryEntry(library.entries(), rec) ?: return false
            val damagedDigest = entry.digest
            val curRaw = library.raw(entry)
            if (!TvMultiSourceStore.rawJsonHasDerivedRuntimeSiteKeys(curRaw)) {
                store.recoveryHints.remove(rec.id)
                return false
            }

            val damagedSurvivors = extractSiteRoutes(rec.id, curRaw, rec.origin)
            val prefix = "${entry.id}-"
            val files = library.directory.listFiles() ?: return false
            val damagedMtime = library.contentFile(entry).lastModified()
            val byDigest = LinkedHashMap<String, CleanSnapshotCandidate>()
            val allCandidates = ArrayList<CleanSnapshotCandidate>()

            for (f in files) {
                if (f == null || !f.isFile) continue
                val fn = f.name
                if (!fn.startsWith(prefix) || !fn.endsWith(".json")) continue
                val expectedDigest = fn.substring(prefix.length, fn.length - 5)
                if (!TvMultiSourceStore.RX_SHA256_HEX.matcher(expectedDigest).matches() ||
                    expectedDigest == damagedDigest
                ) {
                    continue
                }
                try {
                    val candidate =
                        TvMultiSourceStore.readText(f, ConfigLibrary.MAX_SUBSCRIPTION_BYTES)
                    if (ConfigLibrary.hash(candidate) != expectedDigest) continue
                    if (TvMultiSourceStore.rawJsonHasDerivedRuntimeSiteKeys(candidate)) continue
                    val parsed = Cms.parseConfig(candidate, rec.origin)
                    val candRoutes = extractSiteRoutes(rec.id, candidate, rec.origin)
                    val candByKey =
                        HashMap<String, MutableList<KinoMultiSourceRouteSignature.SiteRouteSignature>>()
                    for (sig in candRoutes) {
                        var list = candByKey[sig.rawKey]
                        if (list == null) {
                            list = ArrayList(2)
                            candByKey[sig.rawKey] = list
                        }
                        list.add(sig)
                    }
                    var routesMatch = true
                    for (surv in damagedSurvivors) {
                        val matchedKey = candByKey[surv.rawKey]
                        if (matchedKey.isNullOrEmpty()) {
                            routesMatch = false
                            break
                        }
                        var routeHit = false
                        for (candSig in matchedKey) {
                            if (surv.matches(candSig)) {
                                routeHit = true
                                break
                            }
                        }
                        if (!routeHit) {
                            routesMatch = false
                            break
                        }
                    }
                    val c = CleanSnapshotCandidate(
                        expectedDigest,
                        candidate,
                        parsed.sites.size,
                        f.lastModified(),
                        routesMatch
                    )
                    byDigest[expectedDigest] = c
                    allCandidates.add(c)
                } catch (_: Throwable) {
                }
            }

            if (allCandidates.isEmpty()) {
                store.recoveryHints[rec.id] =
                    "检测到旧版订阅快照，未找到可验证的历史副本，已保留当前可用线路，建议刷新订阅"
                return false
            }

            // Priority 1: trusted clean digest chain recorded in ConfigLibrary index (newest first).
            var chosen: CleanSnapshotCandidate? = null
            for (histDigest in entry.cleanHistory) {
                val c = byDigest[histDigest]
                if (c != null && c.routesCompatible) {
                    chosen = c
                    break
                }
            }

            // Priority 2: legacy disk upgrade without cleanHistory — strictly require route
            // compatibility and a unique newest timestamp.
            if (chosen == null && entry.cleanHistory.isEmpty()) {
                var pool = ArrayList<CleanSnapshotCandidate>()
                for (c in allCandidates) {
                    if (c.routesCompatible) pool.add(c)
                }
                if (damagedMtime > 0L && pool.isNotEmpty()) {
                    val priorToDamage = ArrayList<CleanSnapshotCandidate>()
                    for (c in pool) {
                        if (c.lastModified <= damagedMtime) priorToDamage.add(c)
                    }
                    if (priorToDamage.isNotEmpty()) pool = priorToDamage
                }
                if (pool.isNotEmpty()) {
                    var maxMtime = Long.MIN_VALUE
                    for (c in pool) {
                        if (c.lastModified > maxMtime) maxMtime = c.lastModified
                    }
                    val newestTied = ArrayList<CleanSnapshotCandidate>()
                    for (c in pool) {
                        if (c.lastModified == maxMtime) newestTied.add(c)
                    }
                    if (newestTied.size == 1) {
                        chosen = newestTied[0]
                    }
                }
            }

            if (chosen != null) {
                synchronized(TvMultiSourceStore.LOCK) {
                    val st = store.readState()
                    if (st.revision != startRev) return false
                    val cur = st.findById(rec.id) ?: return false
                    val latestEntry = TvMultiSourceStore.findLibraryEntry(library.entries(), cur)
                    if (latestEntry == null || damagedDigest != latestEntry.digest) {
                        return false
                    }
                    val restored = library.remember(
                        chosen.raw,
                        latestEntry.origin,
                        cur.name.ifEmpty { latestEntry.name },
                        latestEntry.selected,
                        maxOf(latestEntry.updated, System.currentTimeMillis())
                    )
                    cur.libraryEntryId = restored.id
                    cur.totalSiteCount = maxOf(0, chosen.siteCount)
                    cur.lastError = ""
                    st.revision++
                    store.saveState(st)
                }
                store.recoveryHints.remove(rec.id)
                return true
            }
            store.recoveryHints[rec.id] =
                "无法自动确认旧版订阅的历史版本，已保留当前可用线路与开关，建议刷新订阅"
        } catch (_: Throwable) {
        }
        return false
    }

    /**
     * Scans all stored subscriptions and automatically restores any subscription whose active
     * ConfigLibrary index entry was polluted by a filtered runtime snapshot when a verified
     * undamaged copy of the same subscription still exists on disk. Preserves all user switches.
     */
    @JvmStatic
    fun recoverDamagedSubscriptionsIfAny(
        store: TvMultiSourceStore?,
        library: ConfigLibrary?
    ): Boolean {
        if (store == null ||
            library == null ||
            library.directory == null ||
            !library.directory.isDirectory
        ) {
            return false
        }
        val snap = store.readState()
        if (snap.subscriptions.isEmpty()) return false
        var recoveredAny = false
        for (rec in snap.subscriptions) {
            if (tryRecoverDamagedSubscriptionRaw(store, library, rec)) {
                recoveredAny = true
            }
        }
        return recoveredAny
    }

    @JvmStatic
    fun attachBuiltSiteAliases(
        st: TvMultiSourceStore.State,
        library: ConfigLibrary?,
        libEntries: List<ConfigLibrary.Entry>?,
        built: Cms.Config?,
        keyToSub: Map<String, String>?,
        keyToRaw: Map<String, String>?,
        loadedRawKeysBySubId: Map<String, Set<String>>?,
        verified: TvMultiSourceStore.VerifiedBodies
    ) {
        if (built == null || built.sites.isNullOrEmpty()) return
        val subAliasByStableKey = HashMap<String, MutableSet<String>>()
        for ((legacyKey, target) in st.legacyAliases) {
            if (legacyKey.isNullOrEmpty() || target == null) continue
            val stable = target.stableSiteKey?.takeIf { it.isNotEmpty() }
                ?: TvMultiSourceStore.stableSiteKey(target.subscriptionId, target.rawSiteKey)
            var set = subAliasByStableKey[stable]
            if (set == null) {
                set = LinkedHashSet()
                subAliasByStableKey[stable] = set
            }
            set.add(legacyKey)
        }
        // Count raw key ownership across ALL subscriptions (enabled and disabled) so we only
        // grant an implicit raw-key alias when zero ambiguity exists across the whole store.
        val rawKeyOwners = HashMap<String, Int>()
        if (library != null && libEntries != null) {
            for (rec in st.subscriptions) {
                val preloaded = loadedRawKeysBySubId?.get(rec.id)
                if (preloaded != null) {
                    for (raw in preloaded) {
                        rawKeyOwners[raw] = (rawKeyOwners[raw] ?: 0) + 1
                    }
                    continue
                }
                val e = TvMultiSourceStore.findLibraryEntry(libEntries, rec) ?: continue
                try {
                    val parsed = Cms.parseConfig(verified.read(library, e), rec.origin)
                    val seenInSub = HashSet<String>()
                    for (s in parsed.sites) {
                        if (s == null || s.key.isNullOrEmpty()) continue
                        if ("live-only-placeholder" == s.key || "csp_LivePlaceholder" == s.api) {
                            continue
                        }
                        val raw = TvMultiSourceStore.stripOwnStableSuffix(rec.id, s.key)
                        if (seenInSub.add(raw)) {
                            rawKeyOwners[raw] = (rawKeyOwners[raw] ?: 0) + 1
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
        for (s in built.sites) {
            if (s == null || s.key.isNullOrEmpty()) continue
            val aliases = LinkedHashSet<String>()
            aliases.add(s.key)
            subAliasByStableKey[s.key]?.let { aliases.addAll(it) }
            val rawKey = mapGet(keyToRaw, s.key, TvMultiSourceStore.extractRawKeyFromStable(s.key))
            if (!rawKey.isNullOrEmpty()) {
                val mapped = st.legacyAliases[rawKey]
                if (mapped != null) {
                    if (s.key == mapped.stableSiteKey) {
                        aliases.add(rawKey)
                    }
                } else if (rawKeyOwners[rawKey] == 1) {
                    aliases.add(rawKey)
                }
            }
            TvMultiSourceStore.attachTrustedSiteAliases(s, aliases)
        }
    }

    @JvmStatic
    fun mapGet(map: Map<String, String>?, key: String?, fallback: String?): String? {
        val v = if (map != null && key != null) map[key] else null
        return v ?: fallback
    }

    @JvmStatic
    fun isPresentAndAvailable(
        cfg: Cms.Config?,
        key: String?,
        availability: TvMultiSourceStore.SiteAvailability?
    ): Boolean {
        if (cfg == null || key.isNullOrEmpty()) return false
        for (s in cfg.sites) {
            if (s != null && key == s.key) {
                return availability == null || availability.isAvailable(cfg, s)
            }
        }
        return false
    }

    /**
     * Resolves a site key stored in WatchHistory or Favorites without ever cross-contaminating
     * colliding subscriptions or guessing on ambiguous legacy keys.
     */
    @JvmStatic
    fun resolveStoredSiteKey(
        store: TvMultiSourceStore,
        storedSiteKey: String?,
        activeConfig: Cms.Config?,
        library: ConfigLibrary?
    ): TvMultiSourceStore.SiteResolution {
        val key = storedSiteKey?.trim().orEmpty()
        if (key.isEmpty()) {
            return TvMultiSourceStore.SiteResolution(
                TvMultiSourceStore.SiteResolution.STATUS_MISSING, null, null, "", "", "", null
            )
        }
        val st = store.readState()

        // 1. Direct match in active enabled config
        if (activeConfig != null) {
            for (s in activeConfig.sites) {
                if (s != null && key == s.key) {
                    val subId = TvMultiSourceStore.findSubIdForStableKey(st, key)
                    val rec = st.findById(subId)
                    return TvMultiSourceStore.SiteResolution(
                        TvMultiSourceStore.SiteResolution.STATUS_ENABLED,
                        s,
                        rec,
                        TvMultiSourceStore.extractRawKeyFromStable(key),
                        key,
                        s.name,
                        null
                    )
                }
            }
        }

        // 2. If key is stable-scoped ("raw::shortId"), resolve directly to its owning subscription
        if (TvMultiSourceStore.isStableScopedKey(key)) {
            val rawKey = TvMultiSourceStore.extractRawKeyFromStable(key)
            val shortId = TvMultiSourceStore.extractShortSubIdFromStable(key)
            for (rec in st.subscriptions) {
                if (TvMultiSourceStore.stableShortId(rec.id) == shortId) {
                    val siteName =
                        TvMultiSourceStore.lookupSiteNameInLibrary(library, rec, rawKey) ?: rawKey
                    val status = when {
                        !rec.enabled -> TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION
                        rec.disabledSiteKeys.contains(rawKey) ->
                            TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE
                        else -> TvMultiSourceStore.SiteResolution.STATUS_MISSING
                    }
                    return TvMultiSourceStore.SiteResolution(
                        status, null, rec.copy(), rawKey, key, siteName, null
                    )
                }
            }
            return TvMultiSourceStore.SiteResolution(
                TvMultiSourceStore.SiteResolution.STATUS_MISSING, null, null, rawKey, key, "", null
            )
        }

        // 3. Check persisted legacy alias table (from upgrade migration)
        val alias = st.legacyAliases[key]
        if (alias != null) {
            return resolveStoredSiteKey(store, alias.stableSiteKey, activeConfig, library)
        }

        // 4. Unscoped legacy key not in alias table: scan all subscriptions; ONLY resolve if unique
        val matches = ArrayList<TvMultiSourceStore.SiteResolution.Candidate>()
        if (library != null) {
            try {
                val entries = library.entries()
                for (rec in st.subscriptions) {
                    val e = TvMultiSourceStore.findLibraryEntry(entries, rec) ?: continue
                    try {
                        val parsed = Cms.parseConfig(library.raw(e), rec.origin)
                        for (s in parsed.sites) {
                            if (s == null || s.key.isNullOrEmpty()) continue
                            if ("live-only-placeholder" == s.key || "csp_LivePlaceholder" == s.api) {
                                continue
                            }
                            val normalizedRaw = TvMultiSourceStore.stripOwnStableSuffix(rec.id, s.key)
                            if (key == normalizedRaw || key == s.key) {
                                matches.add(
                                    TvMultiSourceStore.SiteResolution.Candidate(
                                        rec.copy(),
                                        normalizedRaw,
                                        TvMultiSourceStore.stableSiteKey(rec.id, normalizedRaw),
                                        s.name,
                                        rec.disabledSiteKeys.contains(normalizedRaw)
                                    )
                                )
                                break
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (matches.size == 1) {
            return resolveStoredSiteKey(store, matches[0].stableSiteKey, activeConfig, library)
        }
        if (matches.size > 1) {
            return TvMultiSourceStore.SiteResolution(
                TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS, null, null, key, "", "", matches
            )
        }
        return TvMultiSourceStore.SiteResolution(
            TvMultiSourceStore.SiteResolution.STATUS_MISSING, null, null, key, "", "", null
        )
    }
}
