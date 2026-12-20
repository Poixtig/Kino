package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JVM unified memory budget for Android TV global search across initial search, single-source
 * retry, and pagination.
 *
 * <p>Keeps single-source unbudgeted {@link TvSearchPages#MAX_RESULTS} intact while ensuring total
 * strongly-referenced {@link Cms.Video} objects across all active {@link TvSearchPages} and {@link
 * GlobalSearchScreen.SourceResult} entries never exceed the TV memory cap.
 */
public final class TvSearchBudget {
    static final int LOW_RAM_TV_GLOBAL_CAP = 900;
    static final int STANDARD_TV_GLOBAL_CAP = 2000;
    static final int NON_TV_GLOBAL_CAP = 2400;

    static final int LOW_RAM_TV_PAGE_STEP = 60;
    static final int STANDARD_TV_PAGE_STEP = 120;
    static final int NON_TV_PAGE_STEP = 24;

    private TvSearchBudget() {}

    static int globalCap(boolean tvDevice, boolean lowRamTv) {
        if (!tvDevice) return NON_TV_GLOBAL_CAP;
        return lowRamTv ? LOW_RAM_TV_GLOBAL_CAP : STANDARD_TV_GLOBAL_CAP;
    }

    static int pageStepCap(boolean tvDevice, boolean lowRamTv) {
        if (!tvDevice) return NON_TV_PAGE_STEP;
        return lowRamTv ? LOW_RAM_TV_PAGE_STEP : STANDARD_TV_PAGE_STEP;
    }

    /**
     * Per-source retention cap for initial multi-source search so every source gets a fair slice
     * while guaranteeing {@code sourceCount * initialPerSourceCap <= globalCap} whenever {@code
     * sourceCount <= globalCap}.
     */
    static int initialPerSourceCap(int sourceCount, boolean tvDevice, boolean lowRamTv) {
        int gCap = globalCap(tvDevice, lowRamTv);
        int step = pageStepCap(tvDevice, lowRamTv);
        int safeSources = Math.max(1, sourceCount);
        int fairShare = gCap / safeSources;
        return Math.max(1, Math.min(step, fairShare));
    }

    /**
     * Enforces {@code sum(pages.videos.size()) <= globalCap} across a map of per-source {@link
     * TvSearchPages}, evicting inactive sources back to lightweight cursor-only entries first so
     * evicted hits remain reachable on demand while memory never exceeds {@code globalCap}.
     */
    static boolean enforceGlobalPagesCap(
            Map<String, TvSearchPages> pagesBySite, String protectedSiteKey, int globalCap) {
        return KinoSearchBudgetEvictionSupport.enforceGlobalPagesCap(
                pagesBySite, protectedSiteKey, globalCap);
    }

    /**
     * Enforces the global video budget directly on {@link GlobalSearchScreen.SourceResult} entries,
     * keeping {@code SourceResult.videos} identical to {@code SourceResult.pages.videos} (zero
     * unshown shadow references).
     */
    static boolean enforceGlobalResultsCap(
            Map<String, GlobalSearchScreen.SourceResult> results,
            String protectedSiteKey,
            int globalCap) {
        return enforceGlobalResultsCap(
                results, protectedSiteKey, "", Collections.emptyList(), globalCap);
    }

    public static final class ProtectedItem {
        final String siteKey;
        final String vodId;

        ProtectedItem(String siteKey, String vodId) {
            this.siteKey = siteKey == null ? "" : siteKey;
            this.vodId = vodId == null ? "" : vodId;
        }
    }

    /**
     * Enforces {@code sum(sr.videos.size()) <= globalCap} while protecting the currently active
     * filter tab ({@code activeFilterKey}) and all currently visible/focused cards ({@code
     * protectedVisibleKeys}, formatted {@code "siteKey:vodId"}).
     *
     * <p>Eviction order:
     * <ol>
     *   <li>Inactive background sources (neither {@code activeFilterKey} nor {@code
     *       incomingSiteKey}) in reverse insertion order, trimming only items above each source's
     *       highest protected visible/focused card index.
     *   <li>Late background {@code incomingSiteKey} (when {@code incomingSiteKey !=
     *       activeFilterKey}) above its protected visible/focused card index, preserving its
     *       resumable {@link TvSearchPages#hasMore()} cursor via {@link TvSearchPages#trimTo(int)}.
     *   <li>Non-visible tail of {@code activeFilterKey} above its protected visible/focused cards.
     *   <li>Absolute hard-cap fallback only if {@code sum(protected floors) > globalCap}.
     * </ol>
     */
    static boolean enforceGlobalResultsCap(
            Map<String, GlobalSearchScreen.SourceResult> results,
            String activeFilterKey,
            String incomingSiteKey,
            Collection<String> protectedVisibleKeys,
            int globalCap) {
        return enforceGlobalResultsCapWithFloors(
                results,
                activeFilterKey,
                incomingSiteKey,
                computeMinKeepBySite(results, protectedVisibleKeys),
                globalCap);
    }

    /**
     * Structured two-field overload matching {@code (siteKey, vodId)} independently without ever
     * splitting concatenated keys on {@code ':'}, so overlapping keys like {@code "film"} and
     * {@code "film:hk"} or video IDs containing {@code ':'} are resolved unambiguously.
     */
    static boolean enforceGlobalResultsCapByItems(
            Map<String, GlobalSearchScreen.SourceResult> results,
            String activeFilterKey,
            String incomingSiteKey,
            Collection<ProtectedItem> protectedItems,
            int globalCap) {
        return enforceGlobalResultsCapWithFloors(
                results,
                activeFilterKey,
                incomingSiteKey,
                computeMinKeepByItems(results, protectedItems),
                globalCap);
    }

    private static boolean enforceGlobalResultsCapWithFloors(
            Map<String, GlobalSearchScreen.SourceResult> results,
            String activeFilterKey,
            String incomingSiteKey,
            Map<String, Integer> minKeepBySite,
            int globalCap) {
        return KinoSearchBudgetEvictionSupport.enforceGlobalResultsCapWithFloors(
                results, activeFilterKey, incomingSiteKey, minKeepBySite, globalCap);
    }

    private static Map<String, Integer> computeMinKeepByItems(
            Map<String, GlobalSearchScreen.SourceResult> results,
            Collection<ProtectedItem> protectedItems) {
        return KinoSearchBudgetEvictionSupport.computeMinKeepByItems(results, protectedItems);
    }

    private static Map<String, Integer> computeMinKeepBySite(
            Map<String, GlobalSearchScreen.SourceResult> results,
            Collection<String> protectedVisibleKeys) {
        return KinoSearchBudgetEvictionSupport.computeMinKeepBySite(results, protectedVisibleKeys);
    }

    /**
     * Thread-safe one-shot handoff table for initial/retry {@link TvSearchPages} batches.
     *
     * <p>Guarantees every delivered batch is removed on UI handoff (never left behind in the
     * coordinator closure), and late background completions after timeout, failure, or cancellation
     * are dropped immediately rather than leaking {@link Cms.Video} objects beyond the budget.
     */
    static final class BatchHandoff {
        private final Map<String, TvSearchPages> pending = new HashMap<>();
        private final Set<String> settled = new HashSet<>();
        private boolean closed;

        synchronized boolean put(String siteKey, TvSearchPages pages) {
            if (closed || siteKey == null || pages == null || settled.contains(siteKey)) {
                return false;
            }
            pending.put(siteKey, pages);
            return true;
        }

        synchronized TvSearchPages take(String siteKey, boolean accept) {
            if (siteKey == null) return null;
            settled.add(siteKey);
            TvSearchPages pages = pending.remove(siteKey);
            return (closed || !accept) ? null : pages;
        }

        synchronized void close() {
            closed = true;
            pending.clear();
            settled.clear();
        }

        synchronized int pendingCount() {
            return pending.size();
        }

        synchronized Collection<TvSearchPages> pendingValuesSnapshot() {
            return new ArrayList<>(pending.values());
        }
    }
}
