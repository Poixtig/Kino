package com.pilipala.marcomovie;

import java.io.File;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Damaged subscription snapshot recovery, built-site alias attachment, and stored-site key
 * resolution extracted from {@link TvMultiSourceStore}.
 */
final class TvMultiSourceRecoveryAndAliasSupport {

    private TvMultiSourceRecoveryAndAliasSupport() {}

    private static List<KinoMultiSourceRouteSignature.SiteRouteSignature> extractSiteRoutes(
            String subId, String rawJson, String origin) {
        return KinoMultiSourceRouteSignature.extractSiteRoutes(subId, rawJson, origin);
    }

    /**
     * Attempts safe recovery for a subscription whose active ConfigLibrary snapshot was previously
     * overwritten by a filtered runtime config (containing derived {@code ::shortId} keys). Keeps
     * all user switches ({@code enabled}, {@code disabledSiteKeys}) intact and restores ONLY when a
     * verified clean generation matches surviving raw keys AND actual engine route identity ({@code
     * type}, {@code api}, canonical {@code ext}, and effective {@code jar} for CSP) — using trusted
     * {@code cleanHistory} first, then an unambiguous unique newest timestamp on legacy disks
     * (never breaking ties by site count and never overwriting surviving working routes when no
     * compatible backup exists).
     */
    static boolean tryRecoverDamagedSubscriptionRaw(
            TvMultiSourceStore store, ConfigLibrary library, TvMultiSourceStore.SubscriptionRecord rec) {
        if (library == null
                || rec == null
                || library.directory == null
                || !library.directory.isDirectory()) {
            return false;
        }
        try {
            final long startRev = store.readState().revision;
            ConfigLibrary.Entry entry = TvMultiSourceStore.findLibraryEntry(library.entries(), rec);
            if (entry == null) return false;
            final String damagedDigest = entry.digest;
            String curRaw = library.raw(entry);
            if (!TvMultiSourceStore.rawJsonHasDerivedRuntimeSiteKeys(curRaw)) {
                store.recoveryHints.remove(rec.id);
                return false;
            }

            // Extract surviving raw keys AND engine-effective route signatures (type, api,
            // canonical ext, effective jar) from the damaged runtime snapshot so recovery never
            // resurrects a withdrawn catalog/endpoint or overwrites a still-working line.
            List<KinoMultiSourceRouteSignature.SiteRouteSignature> damagedSurvivors =
                    extractSiteRoutes(rec.id, curRaw, rec.origin);

            final class CleanSnapshotCandidate {
                final String digest;
                final String raw;
                final int siteCount;
                final long lastModified;
                final boolean routesCompatible;

                CleanSnapshotCandidate(
                        String digest,
                        String raw,
                        int siteCount,
                        long lastModified,
                        boolean routesCompatible) {
                    this.digest = digest;
                    this.raw = raw;
                    this.siteCount = siteCount;
                    this.lastModified = lastModified;
                    this.routesCompatible = routesCompatible;
                }
            }

            String prefix = entry.id + "-";
            File[] files = library.directory.listFiles();
            if (files == null) return false;
            long damagedMtime = library.contentFile(entry).lastModified();
            Map<String, CleanSnapshotCandidate> byDigest = new LinkedHashMap<>();
            List<CleanSnapshotCandidate> allCandidates = new ArrayList<>();
            for (File f : files) {
                if (f == null || !f.isFile()) continue;
                String fn = f.getName();
                if (!fn.startsWith(prefix) || !fn.endsWith(".json")) continue;
                String expectedDigest = fn.substring(prefix.length(), fn.length() - 5);
                if (!TvMultiSourceStore.RX_SHA256_HEX.matcher(expectedDigest).matches()
                        || expectedDigest.equals(damagedDigest)) {
                    continue;
                }
                try {
                    String candidate = TvMultiSourceStore.readText(f, ConfigLibrary.MAX_SUBSCRIPTION_BYTES);
                    if (!ConfigLibrary.hash(candidate).equals(expectedDigest)) continue;
                    if (TvMultiSourceStore.rawJsonHasDerivedRuntimeSiteKeys(candidate)) continue;
                    Cms.Config parsed = Cms.parseConfig(candidate, rec.origin);
                    List<KinoMultiSourceRouteSignature.SiteRouteSignature> candRoutes =
                            extractSiteRoutes(rec.id, candidate, rec.origin);
                    Map<String, List<KinoMultiSourceRouteSignature.SiteRouteSignature>> candByKey = new HashMap<>();
                    for (KinoMultiSourceRouteSignature.SiteRouteSignature sig : candRoutes) {
                        List<KinoMultiSourceRouteSignature.SiteRouteSignature> list = candByKey.get(sig.rawKey);
                        if (list == null) {
                            list = new ArrayList<>(2);
                            candByKey.put(sig.rawKey, list);
                        }
                        list.add(sig);
                    }
                    boolean routesMatch = true;
                    for (KinoMultiSourceRouteSignature.SiteRouteSignature surv : damagedSurvivors) {
                        List<KinoMultiSourceRouteSignature.SiteRouteSignature> matchedKey = candByKey.get(surv.rawKey);
                        if (matchedKey == null || matchedKey.isEmpty()) {
                            routesMatch = false;
                            break;
                        }
                        boolean routeHit = false;
                        for (KinoMultiSourceRouteSignature.SiteRouteSignature candSig : matchedKey) {
                            if (surv.matches(candSig)) {
                                routeHit = true;
                                break;
                            }
                        }
                        if (!routeHit) {
                            routesMatch = false;
                            break;
                        }
                    }
                    CleanSnapshotCandidate c =
                            new CleanSnapshotCandidate(
                                    expectedDigest,
                                    candidate,
                                    parsed.sites.size(),
                                    f.lastModified(),
                                    routesMatch);
                    byDigest.put(expectedDigest, c);
                    allCandidates.add(c);
                } catch (Throwable ignored) {
                }
            }
            if (allCandidates.isEmpty()) {
                store.recoveryHints.put(rec.id, "检测到旧版订阅快照，未找到可验证的历史副本，已保留当前可用线路，建议刷新订阅");
                return false;
            }

            // Priority 1: trusted clean digest chain recorded in ConfigLibrary index (newest
            // first). Still require route compatibility whenever surviving working lines exist so
            // an older snapshot can never clobber a newer surviving endpoint.
            CleanSnapshotCandidate chosen = null;
            for (String histDigest : entry.cleanHistory) {
                CleanSnapshotCandidate c = byDigest.get(histDigest);
                if (c != null && c.routesCompatible) {
                    chosen = c;
                    break;
                }
            }

            // Priority 2: legacy disk upgrade without cleanHistory — strictly require route
            // compatibility (both raw key AND endpoint API). Never fall back to incompatible
            // snapshots, and never break equal-mtime ties by site count.
            if (chosen == null && entry.cleanHistory.isEmpty()) {
                List<CleanSnapshotCandidate> pool = new ArrayList<>();
                for (CleanSnapshotCandidate c : allCandidates) {
                    if (c.routesCompatible) pool.add(c);
                }
                if (damagedMtime > 0L && !pool.isEmpty()) {
                    List<CleanSnapshotCandidate> priorToDamage = new ArrayList<>();
                    for (CleanSnapshotCandidate c : pool) {
                        if (c.lastModified <= damagedMtime) priorToDamage.add(c);
                    }
                    if (!priorToDamage.isEmpty()) pool = priorToDamage;
                }
                if (!pool.isEmpty()) {
                    long maxMtime = Long.MIN_VALUE;
                    for (CleanSnapshotCandidate c : pool) {
                        if (c.lastModified > maxMtime) maxMtime = c.lastModified;
                    }
                    List<CleanSnapshotCandidate> newestTied = new ArrayList<>();
                    for (CleanSnapshotCandidate c : pool) {
                        if (c.lastModified == maxMtime) newestTied.add(c);
                    }
                    if (newestTied.size() == 1) {
                        chosen = newestTied.get(0);
                    }
                }
            }

            if (chosen != null) {
                synchronized (TvMultiSourceStore.LOCK) {
                    TvMultiSourceStore.State st = store.readState();
                    if (st.revision != startRev) return false;
                    TvMultiSourceStore.SubscriptionRecord cur = st.findById(rec.id);
                    if (cur == null) return false;
                    ConfigLibrary.Entry latestEntry = TvMultiSourceStore.findLibraryEntry(library.entries(), cur);
                    if (latestEntry == null || !damagedDigest.equals(latestEntry.digest)) {
                        // A newer refresh already replaced the damaged snapshot; never overwrite
                        // it.
                        return false;
                    }
                    ConfigLibrary.Entry restored =
                            library.remember(
                                    chosen.raw,
                                    latestEntry.origin,
                                    cur.name.isEmpty() ? latestEntry.name : cur.name,
                                    latestEntry.selected,
                                    Math.max(latestEntry.updated, System.currentTimeMillis()));
                    cur.libraryEntryId = restored.id;
                    cur.totalSiteCount = Math.max(0, chosen.siteCount);
                    cur.lastError = "";
                    st.revision++;
                    store.saveState(st);
                }
                store.recoveryHints.remove(rec.id);
                return true;
            }
            // Could not uniquely identify a compatible historical generation: keep current
            // readable body and user switches intact, and surface a refresh hint instead of
            // risking resurrecting withdrawn lines or overwriting still-working endpoints.
            store.recoveryHints.put(rec.id, "无法自动确认旧版订阅的历史版本，已保留当前可用线路与开关，建议刷新订阅");
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * Scans all stored subscriptions and automatically restores any subscription whose active
     * ConfigLibrary index entry was polluted by a filtered runtime snapshot when a verified
     * undamaged copy of the same subscription still exists on disk. Preserves all user switches.
     */
    static boolean recoverDamagedSubscriptionsIfAny(TvMultiSourceStore store, ConfigLibrary library) {
        if (library == null || library.directory == null || !library.directory.isDirectory()) {
            return false;
        }
        TvMultiSourceStore.State snap = store.readState();
        if (snap.subscriptions.isEmpty()) return false;
        boolean recoveredAny = false;
        for (TvMultiSourceStore.SubscriptionRecord rec : snap.subscriptions) {
            if (tryRecoverDamagedSubscriptionRaw(store, library, rec)) {
                recoveredAny = true;
            }
        }
        return recoveredAny;
    }

    static void attachBuiltSiteAliases(
            TvMultiSourceStore.State st,
            ConfigLibrary library,
            List<ConfigLibrary.Entry> libEntries,
            Cms.Config built,
            Map<String, String> keyToSub,
            Map<String, String> keyToRaw,
            Map<String, Set<String>> loadedRawKeysBySubId,
            TvMultiSourceStore.VerifiedBodies verified) {
        if (built == null || built.sites == null || built.sites.isEmpty()) return;
        Map<String, Set<String>> subAliasByStableKey = new HashMap<>();
        for (Map.Entry<String, TvMultiSourceStore.AliasTarget> entry : st.legacyAliases.entrySet()) {
            String legacyKey = entry.getKey();
            TvMultiSourceStore.AliasTarget target = entry.getValue();
            if (legacyKey == null || legacyKey.isEmpty() || target == null) continue;
            String stable = target.stableSiteKey;
            if (stable == null || stable.isEmpty()) {
                stable = TvMultiSourceStore.stableSiteKey(target.subscriptionId, target.rawSiteKey);
            }
            Set<String> set = subAliasByStableKey.get(stable);
            if (set == null) {
                set = new LinkedHashSet<>();
                subAliasByStableKey.put(stable, set);
            }
            set.add(legacyKey);
        }
        // Count raw key ownership across ALL subscriptions (enabled and disabled) so we only
        // grant an implicit raw-key alias when zero ambiguity exists across the whole store.
        Map<String, Integer> rawKeyOwners = new HashMap<>();
        if (library != null && libEntries != null) {
            for (TvMultiSourceStore.SubscriptionRecord rec : st.subscriptions) {
                Set<String> preloaded =
                        loadedRawKeysBySubId != null ? loadedRawKeysBySubId.get(rec.id) : null;
                if (preloaded != null) {
                    for (String raw : preloaded) {
                        Integer prev = rawKeyOwners.get(raw);
                        rawKeyOwners.put(raw, prev == null ? 1 : prev + 1);
                    }
                    continue;
                }
                ConfigLibrary.Entry e = TvMultiSourceStore.findLibraryEntry(libEntries, rec);
                if (e == null) continue;
                try {
                    Cms.Config parsed = Cms.parseConfig(verified.read(library, e), rec.origin);
                    Set<String> seenInSub = new HashSet<>();
                    for (Cms.Site s : parsed.sites) {
                        if (s == null || s.key == null || s.key.isEmpty()) continue;
                        if ("live-only-placeholder".equals(s.key)
                                || "csp_LivePlaceholder".equals(s.api)) {
                            continue;
                        }
                        String raw = TvMultiSourceStore.stripOwnStableSuffix(rec.id, s.key);
                        if (seenInSub.add(raw)) {
                            Integer prev = rawKeyOwners.get(raw);
                            rawKeyOwners.put(raw, prev == null ? 1 : prev + 1);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        for (Cms.Site s : built.sites) {
            if (s == null || s.key == null || s.key.isEmpty()) continue;
            Set<String> aliases = new LinkedHashSet<>();
            aliases.add(s.key);
            Set<String> explicit = subAliasByStableKey.get(s.key);
            if (explicit != null) aliases.addAll(explicit);
            String rawKey = mapGet(keyToRaw, s.key, TvMultiSourceStore.extractRawKeyFromStable(s.key));
            if (rawKey != null && !rawKey.isEmpty()) {
                TvMultiSourceStore.AliasTarget mapped = st.legacyAliases.get(rawKey);
                if (mapped != null) {
                    if (s.key.equals(mapped.stableSiteKey)) {
                        aliases.add(rawKey);
                    }
                } else {
                    Integer owners = rawKeyOwners.get(rawKey);
                    if (owners != null && owners == 1) {
                        aliases.add(rawKey);
                    }
                }
            }
            TvMultiSourceStore.attachTrustedSiteAliases(s, aliases);
        }
    }

    static String mapGet(Map<String, String> map, String key, String fallback) {
        String v = map != null ? map.get(key) : null;
        return v != null ? v : fallback;
    }

    static boolean isPresentAndAvailable(
            Cms.Config cfg, String key, TvMultiSourceStore.SiteAvailability availability) {
        if (cfg == null || key == null || key.isEmpty()) return false;
        for (Cms.Site s : cfg.sites) {
            if (s != null && key.equals(s.key)) {
                return availability == null || availability.isAvailable(cfg, s);
            }
        }
        return false;
    }

    /**
     * Resolves a site key stored in WatchHistory or Favorites without ever cross-contaminating
     * colliding subscriptions or guessing on ambiguous legacy keys.
     */
    static TvMultiSourceStore.SiteResolution resolveStoredSiteKey(
            TvMultiSourceStore store,
            String storedSiteKey, Cms.Config activeConfig, ConfigLibrary library) {
        String key = storedSiteKey == null ? "" : storedSiteKey.trim();
        if (key.isEmpty()) {
            return new TvMultiSourceStore.SiteResolution(TvMultiSourceStore.SiteResolution.STATUS_MISSING, null, null, "", "", "", null);
        }
        TvMultiSourceStore.State st = store.readState();

        // 1. Direct match in active enabled config
        if (activeConfig != null) {
            for (Cms.Site s : activeConfig.sites) {
                if (s != null && key.equals(s.key)) {
                    String subId = TvMultiSourceStore.findSubIdForStableKey(st, key);
                    TvMultiSourceStore.SubscriptionRecord rec = st.findById(subId);
                    return new TvMultiSourceStore.SiteResolution(
                            TvMultiSourceStore.SiteResolution.STATUS_ENABLED,
                            s,
                            rec,
                            TvMultiSourceStore.extractRawKeyFromStable(key),
                            key,
                            s.name,
                            null);
                }
            }
        }

        // 2. If key is stable-scoped ("raw::shortId"), resolve directly to its owning subscription!
        if (TvMultiSourceStore.isStableScopedKey(key)) {
            String rawKey = TvMultiSourceStore.extractRawKeyFromStable(key);
            String shortId = TvMultiSourceStore.extractShortSubIdFromStable(key);
            for (TvMultiSourceStore.SubscriptionRecord rec : st.subscriptions) {
                if (TvMultiSourceStore.stableShortId(rec.id).equals(shortId)) {
                    String siteName = TvMultiSourceStore.lookupSiteNameInLibrary(library, rec, rawKey);
                    if (siteName == null) siteName = rawKey;
                    if (!rec.enabled) {
                        return new TvMultiSourceStore.SiteResolution(
                                TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION,
                                null,
                                rec.copy(),
                                rawKey,
                                key,
                                siteName,
                                null);
                    }
                    if (rec.disabledSiteKeys.contains(rawKey)) {
                        return new TvMultiSourceStore.SiteResolution(
                                TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE,
                                null,
                                rec.copy(),
                                rawKey,
                                key,
                                siteName,
                                null);
                    }
                    return new TvMultiSourceStore.SiteResolution(
                            TvMultiSourceStore.SiteResolution.STATUS_MISSING,
                            null,
                            rec.copy(),
                            rawKey,
                            key,
                            siteName,
                            null);
                }
            }
            return new TvMultiSourceStore.SiteResolution(
                    TvMultiSourceStore.SiteResolution.STATUS_MISSING, null, null, rawKey, key, "", null);
        }

        // 3. Check persisted legacy alias table (from upgrade migration)
        TvMultiSourceStore.AliasTarget alias = st.legacyAliases.get(key);
        if (alias != null) {
            return resolveStoredSiteKey(store, alias.stableSiteKey, activeConfig, library);
        }

        // 4. Unscoped legacy key not in alias table: scan all subscriptions; ONLY resolve if
        // unique!
        List<TvMultiSourceStore.SiteResolution.Candidate> matches = new ArrayList<>();
        if (library != null) {
            try {
                List<ConfigLibrary.Entry> entries = library.entries();
                for (TvMultiSourceStore.SubscriptionRecord rec : st.subscriptions) {
                    ConfigLibrary.Entry e = TvMultiSourceStore.findLibraryEntry(entries, rec);
                    if (e == null) continue;
                    try {
                        Cms.Config parsed = Cms.parseConfig(library.raw(e), rec.origin);
                        for (Cms.Site s : parsed.sites) {
                            if (s == null || s.key == null || s.key.isEmpty()) continue;
                            if ("live-only-placeholder".equals(s.key)
                                    || "csp_LivePlaceholder".equals(s.api)) {
                                continue;
                            }
                            String normalizedRaw = TvMultiSourceStore.stripOwnStableSuffix(rec.id, s.key);
                            if (key.equals(normalizedRaw) || key.equals(s.key)) {
                                matches.add(
                                        new TvMultiSourceStore.SiteResolution.Candidate(
                                                rec.copy(),
                                                normalizedRaw,
                                                TvMultiSourceStore.stableSiteKey(rec.id, normalizedRaw),
                                                s.name,
                                                rec.disabledSiteKeys.contains(normalizedRaw)));
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (matches.size() == 1) {
            return resolveStoredSiteKey(store, matches.get(0).stableSiteKey, activeConfig, library);
        }
        if (matches.size() > 1) {
            return new TvMultiSourceStore.SiteResolution(
                    TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS, null, null, key, "", "", matches);
        }
        return new TvMultiSourceStore.SiteResolution(TvMultiSourceStore.SiteResolution.STATUS_MISSING, null, null, key, "", "", null);
    }
}
