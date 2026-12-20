package com.pilipala.marcomovie;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-place source candidate switching and concurrent multi-site pre-search orchestration
 * extracted from {@link TvDetailHost}.
 */
final class TvDetailHostSearchAndSwitchSupport {
    private TvDetailHostSearchAndSwitchSupport() {}

    static void switchToSourceCandidateInPlace(
            MainActivity a,
            TvV17DetailScreen ui,
            MainActivity.Screen screen,
            TvDetailHost.Valid valid,
            TvDetailHost.PreSearchSession session,
            TvDetailHost.SourceCandidate cand,
            Cms.Site[] activeSite,
            Cms.Video[] activeVideo,
            WatchHistory.Entry[] activeBookmark,
            int[] activeSourceRequestSerial,
            String sessionQuery,
            boolean manualSelection,
            Runnable onBoundCallback,
            Runnable onFailedCallback) {
        if (a == null || ui == null || !valid.get() || cand == null || cand.site == null) {
            if (onFailedCallback != null) onFailedCallback.run();
            return;
        }
        final int expectedSerial = ++activeSourceRequestSerial[0];
        if (Objects.equals(cand.site.key, activeSite[0].key)
                && Cms.hasReadyLines(activeVideo[0])
                && cand.listing != null
                && Objects.equals(cand.listing.id, activeVideo[0].id)) {
            if (onBoundCallback != null) onBoundCallback.run();
            return;
        }
        final Cms.Video prevVideo = activeVideo[0];
        final Cms.Site prevSite = activeSite[0];
        final Cms.Line prevLine =
                TvDetailHost.hasPlayableLines(prevVideo)
                        ? prevVideo.lines.get(
                                Math.max(
                                        0,
                                        Math.min(
                                                ui.getActiveInlineLineIndex(),
                                                prevVideo.lines.size() - 1)))
                        : null;
        final Cms.Episode prevEp = TvDetailHost.resolveActiveEpisode(prevLine, activeBookmark[0]);
        final SeriesScrapeStore.OverrideRecord prevOv =
                prevSite != null && prevVideo != null
                        ? SeriesScrapeStore.load(a, prevSite.key, prevVideo.id, prevVideo.title)
                        : null;

        MainActivity.Done<Cms.Video> applyTarget =
                loaded -> {
                    cand.detailLoading = false;
                    if (!valid.get()
                            || session.cancelled.get()
                            || activeSourceRequestSerial[0] != expectedSerial) {
                        return;
                    }
                    if (loaded != null) {
                        if (!session.accepts(cand, loaded) || !TvDetailHost.sameEdition(prevVideo, loaded)) {
                            if (onFailedCallback != null) onFailedCallback.run();
                            return;
                        }
                        TvDetailHost.mergeListingFallback(loaded, cand.listing);
                        TvDetailHost.mergeListingFallback(loaded, prevVideo, false);
                    }
                    if (loaded != null
                            && loaded.hasPendingLinkNotice
                            && !Cms.hasReadyLines(loaded)) {
                        if (manualSelection && session.nextSameSite(cand) == null) {
                            a.open(
                                    new MainActivity.Screen(
                                            () -> a.detail(cand.site, cand.listing, loaded)),
                                    true);
                        } else if (onFailedCallback != null) {
                            onFailedCallback.run();
                        }
                        return;
                    }
                    if (!TvDetailHost.hasPlayableLines(loaded)) {
                        if (manualSelection && session.nextSameSite(cand) == null)
                            a.toast("「" + SourceDisplayName.format(a, cand.site.name) + "」暂无可播放线路");
                        ui.updateSourceCandidates(session.snapshot(activeSite[0].key));
                        if (onFailedCallback != null) onFailedCallback.run();
                        return;
                    }
                    SeriesScrapeStore.OverrideRecord targetOv =
                            SeriesScrapeStore.load(a, cand.site.key, loaded.id, loaded.title);
                    if (targetOv != null) {
                        TvSeriesScrapeDialog.applyOverrideToVideo(loaded, targetOv);
                    }
                    cand.resolvedDetail = loaded;
                    TvDetailHost.SourceCandidate selected =
                            new TvDetailHost.SourceCandidate(
                                    cand.site, cand.listing, loaded, 1000, cand.latencyMs);
                    session.upsert(selected);
                    if (session.failedBindKeys != null) session.failedBindKeys.remove(cand.key());
                    TvDetailHost.publishAggregatedSource(a.engineEpoch, loaded.title, loaded, selected);
                    TvDetailHost.publishAggregatedSource(
                            a.engineEpoch, sessionQuery, session.queryWork, selected);
                    List<TvDetailHost.SourceCandidate> snapForCache = session.candidates(cand.site.key);
                    String loadedKey = TvDetailHost.buildSessionSourceKey(a, loaded.title);
                    String queryKey = TvDetailHost.buildSessionSourceKey(a, sessionQuery);
                    if (loaded.title != null
                            && !loaded.title.trim().isEmpty()
                            && !loadedKey.equals(queryKey)) {
                        for (TvDetailHost.SourceCandidate sc : snapForCache) {
                            TvDetailHost.publishAggregatedSource(a.engineEpoch, loaded.title, loaded, sc);
                        }
                    }

                    activeSite[0] = cand.site;
                    activeVideo[0] = loaded;
                    WatchHistory.Entry bm = TvDetailHost.findBookmark(a, cand.site, loaded);
                    activeBookmark[0] = bm;

                    // Align line + episode cleanly with the previously selected line/episode
                    String prefLine = a.prefs.getString(Prefs.PREFERRED_LINE, "");
                    int targetLineIdx =
                            TvDetailHost.readyLineIndex(
                                    loaded.lines,
                                    SourcePreferences.matchPreferredLineIndex(
                                            loaded.lines, prefLine));
                    boolean descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
                    if (bm != null) {
                        int[] bmSel = TvDetailHost.initialSelection(loaded, bm, prefLine, null, descending);
                        targetLineIdx = bmSel[0];
                        Cms.Line bmLine = loaded.lines.get(targetLineIdx);
                        int epCnt =
                                bmLine != null && bmLine.episodes != null
                                        ? bmLine.episodes.size()
                                        : 0;
                        screen.selection.select(bmLine != null ? bmLine.name : "", bmSel[1], epCnt);
                    } else if (prevEp != null) {
                        Cms.Line targetLine = loaded.lines.get(targetLineIdx);
                        Cms.Episode matchedEp =
                                TvSeriesScraper.findMatchingEpisodeAcrossSources(
                                        loaded.title,
                                        targetLine,
                                        targetOv,
                                        prevLine,
                                        prevEp,
                                        prevOv);
                        int epIdx =
                                matchedEp != null
                                                && targetLine != null
                                                && targetLine.episodes != null
                                        ? Math.max(0, targetLine.episodes.indexOf(matchedEp))
                                        : 0;
                        int epCount =
                                targetLine != null && targetLine.episodes != null
                                        ? targetLine.episodes.size()
                                        : 0;
                        int page = EpisodeSelection.pageFor(epIdx, epCount, descending);
                        screen.selection.select(
                                targetLine != null ? targetLine.name : "", page, epCount);
                    }

                    int[] sel =
                            TvDetailHost.initialSelection(loaded, bm, prefLine, screen.selection, descending);
                    Cms.Line activeLine = loaded.lines.get(sel[0]);
                    Cms.Episode activeEp = TvDetailHost.resolveActiveEpisode(activeLine, bm);
                    String fileCap =
                            TvV17DetailScreen.formatEpisodeFileCaption(activeLine, activeEp);
                    String histCap = TvDetailHost.formatHistoryCaption(a, bm, fileCap);

                    ui.setLoadingStatus("");
                    ui.setPreSearchStatus("");
                    ui.updateSourceCandidates(snapForCache);
                    ui.bindResolvedVideo(
                            cand.site,
                            loaded,
                            bm,
                            Favorites.contains(
                                    a.prefs.getString(Prefs.FAVORITES, "[]"),
                                    cand.site.key,
                                    loaded.id),
                            TvDetailHost.primaryPlayLabel(bm),
                            TvDetailHost.buildEpisodesButtonLabel(loaded, sel[0]),
                            fileCap,
                            histCap);
                    TvDetailHost.bindSeasonPopupDiscovery(a, cand.site, loaded, ui);
                    if (onBoundCallback != null) onBoundCallback.run();
                };

        Cms.Video cached = cand.effectiveVideo();
        if (Cms.hasReadyLines(cached)) {
            try {
                applyTarget.accept(cached);
            } catch (RuntimeException err) {
                cand.detailLoading = false;
                AppLog.w("TvDetailHost", "applyTarget cached source failed", err);
                if (onFailedCallback != null) onFailedCallback.run();
            }
        } else if (cand.listing == null
                || cand.listing.id == null
                || cand.listing.id.trim().isEmpty()) {
            a.toast("「" + SourceDisplayName.format(a, cand.site.name) + "」缺少详情标识");
            ui.updateSourceCandidates(session.snapshot(activeSite[0].key));
            if (onFailedCallback != null) onFailedCallback.run();
        } else {
            cand.detailLoading = true;
            ui.setLoadingStatus("正在切换至「" + SourceDisplayName.format(a, cand.site.name) + "」…");
            ui.updateSourceCandidates(session.snapshot(activeSite[0].key));
            a.loadDetail(
                    cand.site,
                    cand.listing.id,
                    applyTarget,
                    err -> {
                        cand.detailLoading = false;
                        if (!valid.get()
                                || session.cancelled.get()
                                || activeSourceRequestSerial[0] != expectedSerial) {
                            return;
                        }
                        ui.setLoadingStatus("");
                        ui.updateSourceCandidates(session.snapshot(activeSite[0].key));
                        if (manualSelection && session.nextSameSite(cand) == null)
                            a.toast("「" + SourceDisplayName.format(a, cand.site.name) + "」加载失败：" + a.message(err));
                        if (onFailedCallback != null) onFailedCallback.run();
                    });
        }
    }

    static void startConcurrentPreSearch(
            final MainActivity a,
            final TvV17DetailScreen ui,
            final TvDetailHost.Valid valid,
            final TvSearchContext context,
            final Cms.Video targetVideo,
            final String query,
            final TvDetailHost.PreSearchSession session,
            final Cms.Site[] activeSite,
            final Cms.Video[] activeVideo,
            final WatchHistory.Entry[] activeBookmark,
            final MainActivity.Screen screen,
            final boolean bindFirstPlayable,
            final boolean[] detailBoundFlag,
            final int[] activeSourceRequestSerial,
            final Runnable onBoundCallback) {
        if (a == null
                || ui == null
                || targetVideo == null
                || query == null
                || query.trim().isEmpty()) {
            return;
        }
        session.queryWork = targetVideo;
        final int cacheEpoch = a.engineEpoch;
        List<Cms.Site> allSources =
                TvDetailHost.filterSitesBySubscription(
                        TvDetailHost.collectUserSearchableSites(a),
                        session != null ? session.filterSubscriptionId : "");
        String activeKey =
                activeSite[0] != null && !TvCuratedHome.isCuratedSite(activeSite[0])
                        ? activeSite[0].key
                        : "";
        String excludeKey = bindFirstPlayable ? "" : activeKey;
        String primaryKey =
                !activeKey.isEmpty() ? activeKey : (a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "");
        if (bindFirstPlayable) allSources = TvDetailHost.cardSearchSites(a, allSources, primaryKey);
        final List<Cms.Site> orderedSites =
                TvDetailHost.selectPreSearchSources(
                        allSources, primaryKey, excludeKey,
                        bindFirstPlayable ? allSources.size() : TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES);
        final int firstBatchSize = Math.min(TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES, orderedSites.size());
        final List<Cms.Site> targetSites = orderedSites.subList(0, firstBatchSize);
        final List<Cms.Site> remainingSites = orderedSites.subList(firstBatchSize, orderedSites.size());
        if (targetSites.isEmpty()) {
            List<TvDetailHost.SourceCandidate> cur = session.snapshot(activeKey);
            ui.setPreSearchStatus(cur.isEmpty() ? "当前仓库暂无可搜索片源" : ("已聚合 " + cur.size() + " 个可播片源"));
            if (bindFirstPlayable && !detailBoundFlag[0] && cur.isEmpty()) {
                ui.play.setEnabled(false);
                ui.play.setText("暂未匹配片源");
                ui.setLoadingStatus("当前仓库暂无可搜索片源，可切换其他仓库");
            }
            return;
        }

        final int[] inFlightAutoBindSerial = {-1};
        final Set<String> failedBindKeys = new HashSet<>();
        final Runnable[] tryAutoBindNextRef = new Runnable[1];
        final Runnable[] expandSearch = new Runnable[1];
        final boolean[] expanded = {false};
        final Runnable onBound = () -> {
            if (expanded[0] && session.coordinator != null) {
                session.coordinator.close();
                int count = session.snapshot(activeSite[0].key).size();
                ui.setPreSearchStatus(count == 0 ? "" : ("已聚合 " + count + " 个同名片源"));
            }
            if (onBoundCallback != null) onBoundCallback.run();
        };
        tryAutoBindNextRef[0] =
                () -> {
                    if (inFlightAutoBindSerial[0] >= 0
                            && activeSourceRequestSerial[0] != inFlightAutoBindSerial[0]) {
                        inFlightAutoBindSerial[0] = -1;
                    }
                    if (session.inFlightManualSerial >= 0
                            && activeSourceRequestSerial[0] != session.inFlightManualSerial) {
                        session.inFlightManualSerial = -1;
                    }
                    boolean autoBindInFlight =
                            inFlightAutoBindSerial[0] >= 0
                                    && activeSourceRequestSerial[0] == inFlightAutoBindSerial[0];
                    boolean manualBindInFlight =
                            session.inFlightManualSerial >= 0
                                    && activeSourceRequestSerial[0] == session.inFlightManualSerial;
                    if (!bindFirstPlayable
                            || detailBoundFlag[0]
                            || autoBindInFlight
                            || manualBindInFlight
                            || !valid.get()
                            || session.cancelled.get()
                            || !TvCuratedHome.isCuratedSite(activeSite[0])) {
                        return;
                    }
                    List<TvDetailHost.SourceCandidate> snap = session.candidates(activeSite[0].key);
                    TvDetailHost.SourceCandidate nextCand = null;
                    for (TvDetailHost.SourceCandidate c : snap) {
                        if (c == null || c.site == null || c.site.key == null) continue;
                        if (failedBindKeys.contains(c.key())) continue;
                        if (Cms.hasReadyLines(c.effectiveVideo())) {
                            nextCand = c;
                            break;
                        }
                        if (nextCand == null) nextCand = c;
                    }
                    if (nextCand != null) {
                        final TvDetailHost.SourceCandidate chosenCand = nextCand;
                        final int expectedAttemptSerial = activeSourceRequestSerial[0] + 1;
                        inFlightAutoBindSerial[0] = expectedAttemptSerial;
                        switchToSourceCandidateInPlace(
                                a,
                                ui,
                                screen,
                                valid,
                                session,
                                chosenCand,
                                activeSite,
                                activeVideo,
                                activeBookmark,
                                activeSourceRequestSerial,
                                query,
                                false,
                                () -> {
                                    if (inFlightAutoBindSerial[0] == expectedAttemptSerial) {
                                        inFlightAutoBindSerial[0] = -1;
                                    }
                                    detailBoundFlag[0] = true;
                                    onBound.run();
                                },
                                () -> {
                                    if (inFlightAutoBindSerial[0] == expectedAttemptSerial) {
                                        inFlightAutoBindSerial[0] = -1;
                                    }
                                    if (chosenCand.site != null && chosenCand.site.key != null) {
                                        failedBindKeys.add(chosenCand.key());
                                    }
                                    if (!valid.get()
                                            || session.cancelled.get()
                                            || activeSourceRequestSerial[0]
                                                    != expectedAttemptSerial) {
                                        return;
                                    }
                                    tryAutoBindNextRef[0].run();
                                });
                    } else if (session.completedCount >= session.totalPlanned
                            && !detailBoundFlag[0]) {
                        if (!expanded[0] && !remainingSites.isEmpty()) {
                            expandSearch[0].run();
                            return;
                        }
                        ui.play.setEnabled(false);
                        ui.play.setText("暂未匹配片源");
                        ui.setLoadingStatus(
                                snap.isEmpty() ? ("已添加的片源中暂未找到《" + query + "》") : "已匹配片源均暂无可用播放线路");
                    }
                };
        session.bindFirstPlayable = bindFirstPlayable;
        session.detailBoundFlag = detailBoundFlag;
        session.onAutoBindBoundCallback = onBound;
        session.failedBindKeys = failedBindKeys;
        session.retryAutoBindRef = tryAutoBindNextRef[0];

        session.totalPlanned = targetSites.size();
        ui.setPreSearchStatus("正在并发匹配 " + targetSites.size() + " 个片源…");
        SearchCoordinator.configureThreads(
                Math.max(
                        4,
                        Math.min(
                                8,
                                a.prefs.getInt(
                                        Prefs.SEARCH_THREADS, TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY))));
        final SearchCoordinator.Runner search = (site, q) -> {
            long t0 = System.nanoTime();
            List<Cms.Video> res = bindFirstPlayable
                    ? TvDetailHost.searchCardMatches(a, context, site, targetVideo, q)
                    : TvDetailHost.rankedSiteMatches(site, targetVideo,
                            TvNativeCheckClient.fetchPage(a, context, site, q, 1).videos);
            long elapsedMs =
                    Math.max(
                            1L,
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
            if (site != null && site.key != null) {
                session.latencyBySiteKey.put(site.key, elapsedMs);
            }
            return res;
        };
        final SearchCoordinator.Listener onSource = (site, videos, outcome) ->
            a.ui.post(
                    () -> {
                        if (!valid.get()
                                || session.cancelled.get()
                                || !context.matches(
                                        a.config, a.privateMode, a.engineEpoch))
                            return;
                        if (expanded[0] && detailBoundFlag[0]) return;
                        session.completedCount++;
                        if (videos != null && !videos.isEmpty()) {
                            Long measured =
                                    session.latencyBySiteKey.get(site.key);
                            long latencyMs = measured == null ? 0L : measured;
                            TvDetailHost.SourceCandidate candObj = null;
                            for (Cms.Video match : videos) {
                                TvDetailHost.SourceCandidate candidate =
                                        new TvDetailHost.SourceCandidate(
                                                site,
                                                match,
                                                Cms.hasReadyLines(match)
                                                        ? match
                                                        : null,
                                                Math.max(
                                                        40,
                                                        TvCuratedHome
                                                                .scoreSourceMatch(
                                                                        targetVideo,
                                                                        match)),
                                                latencyMs);
                                if (session.upsert(candidate)) {
                                    TvDetailHost.publishAggregatedSource(
                                            cacheEpoch,
                                            query,
                                            targetVideo,
                                            candidate);
                                    if (candObj == null) candObj = candidate;
                                }
                            }
                            if (candObj != null) {
                                ui.updateSourceCandidates(
                                        session.snapshot(activeSite[0].key));
                                boolean autoBindInFlight =
                                        inFlightAutoBindSerial[0] >= 0
                                                && activeSourceRequestSerial[0]
                                                        == inFlightAutoBindSerial[
                                                                0];
                                boolean manualBindInFlight =
                                        session.inFlightManualSerial >= 0
                                                && activeSourceRequestSerial[0]
                                                        == session.inFlightManualSerial;
                                if (bindFirstPlayable
                                        && !detailBoundFlag[0]
                                        && !autoBindInFlight
                                        && !manualBindInFlight
                                        && TvCuratedHome.isCuratedSite(
                                                activeSite[0])
                                        && (site == null
                                                || site.key == null
                                                || !failedBindKeys.contains(
                                                        candObj.key()))) {
                                    tryAutoBindNextRef[0].run();
                                } else if (!Cms.hasReadyLines(
                                                candObj.effectiveVideo())
                                        && session.detailPrefetchedCount
                                                < TvDetailHost.INLINE_DETAIL_PREFETCH_CAP) {
                                    session.detailPrefetchedCount++;
                                    TvDetailHost.prefetchCandidateDetail(
                                            a,
                                            ui,
                                            valid,
                                            context,
                                            cacheEpoch,
                                            query,
                                            session,
                                            candObj,
                                            activeSite);
                                }
                            }
                        }
                        if (session.completedCount >= session.totalPlanned) {
                            List<TvDetailHost.SourceCandidate> snap =
                                    session.snapshot(activeSite[0].key);
                            ui.setPreSearchStatus(
                                    snap.isEmpty() && !detailBoundFlag[0]
                                            && bindFirstPlayable && !expanded[0]
                                            && !remainingSites.isEmpty()
                                            ? "正在继续匹配其他片源…"
                                            : snap.isEmpty()
                                            ? "当前仓库暂未匹配到同名片源"
                                            : ("已聚合 "
                                                    + snap.size()
                                                    + " 个同名片源"));
                            boolean autoBindInFlightOnDone =
                                    inFlightAutoBindSerial[0] >= 0
                                            && activeSourceRequestSerial[0]
                                                    == inFlightAutoBindSerial[
                                                            0];
                            boolean manualBindInFlightOnDone =
                                    session.inFlightManualSerial >= 0
                                            && activeSourceRequestSerial[0]
                                                    == session.inFlightManualSerial;
                            if (bindFirstPlayable
                                    && !detailBoundFlag[0]
                                    && !autoBindInFlightOnDone
                                    && !manualBindInFlightOnDone) {
                                tryAutoBindNextRef[0].run();
                            }
                        }
                    });
        expandSearch[0] = () -> {
            expanded[0] = true;
            session.coordinator.close();
            session.totalPlanned = orderedSites.size();
            ui.setLoadingStatus("正在继续匹配其余已启用片源…");
            ui.setPreSearchStatus("正在匹配其余 " + remainingSites.size() + " 个片源…");
            long requestMs = TvDetailHost.cardSearchRequestMs(a, remainingSites.size());
            session.coordinator = new SearchCoordinator(
                    search, onSource, requestMs,
                    SearchCoordinator.computeSessionTimeoutMs(
                            remainingSites.size(), requestMs, TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY),
                    8, TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY);
            session.coordinator.start(remainingSites, query);
        };
        long firstRequestMs = bindFirstPlayable
                ? TvDetailHost.cardSearchRequestMs(a, targetSites.size()) : TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS;
        long firstSessionMs = bindFirstPlayable
                ? ((targetSites.size() + 3L) / 4L) * firstRequestMs + 2_000L
                : TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS;
        final SearchCoordinator coordinator = new SearchCoordinator(
                search, onSource, firstRequestMs, firstSessionMs, 8, TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY);
        session.coordinator = coordinator;
        coordinator.start(targetSites, query);
    }

}
