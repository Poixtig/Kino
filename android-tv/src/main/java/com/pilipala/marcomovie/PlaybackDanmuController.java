package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import java.util.*;

/**
 * Segmented danmaku session lifecycle, provider matching, manual search/binding, and external
 * danmaku fallback chain extracted from {@link PlaybackControls}.
 */
final class PlaybackDanmuController {
    private final PlaybackControls host;
    private final MainActivity a;

    PlaybackDanmuController(PlaybackControls host) {
        this.host = host;
        this.a = host.a;
    }

    private DanmuProvider.MatchQuery buildDanmuMatchQuery() {
        String rawTitle = host.video != null && host.video.title != null ? host.video.title.trim() : "";
        String siteKey = host.site != null && host.site.key != null ? host.site.key : "";
        String videoId = host.video != null && host.video.id != null ? host.video.id : "";
        SeriesScrapeStore.OverrideRecord ov = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);

        String effectiveTitle =
                ov != null && !ov.danmuTitleOverride.isEmpty()
                        ? ov.danmuTitleOverride
                        : (ov != null && !ov.matchedTitle.isEmpty()
                                ? ov.matchedTitle
                                : TvSeriesScraper.cleanWorkTitle(rawTitle));
        Cms.Episode ep = a.activeEpisode != null ? a.activeEpisode : host.resolved;
        String epTitle = ep != null && ep.name != null ? ep.name.trim() : "";
        List<Cms.Episode> eps =
                a.activeLine != null && a.activeLine.episodes != null
                        ? a.activeLine.episodes
                        : Collections.<Cms.Episode>emptyList();
        int rawIdx = host.episodeIndex();
        boolean movie =
                eps.size() <= 1
                        && (rawIdx >= 0
                                ? TvSeriesScraper.isSingleMovieLine(effectiveTitle, eps, rawIdx)
                                : (HistoryResumeMatcher.looksLikeMovieEpisode(epTitle)
                                        && TvSeriesScraper.extractEpisodeNumber(epTitle) <= 0))
                        && (ov == null
                                || (ov.episodeOffset == 0 && ov.episodeNumberOverrides.isEmpty()));
        int epNum;
        if (movie) {
            epNum = 0;
        } else if (rawIdx >= 0 && rawIdx < eps.size()) {
            epNum = TvSeriesScraper.resolveDanmuEpisodeNumber(effectiveTitle, eps, rawIdx, ov);
        } else {
            int parsedEp = DandanplayProvider.extractEpisodeNum(epTitle);
            if (parsedEp <= 0) parsedEp = TvSeriesScraper.extractEpisodeNumber(epTitle);
            int offset = ov != null ? ov.episodeOffset : 0;
            epNum = parsedEp > 0 ? Math.max(1, parsedEp + offset) : 0;
        }
        int seasonNum;
        if (movie) {
            seasonNum = -1;
        } else if (rawIdx >= 0 && rawIdx < eps.size()) {
            seasonNum = TvSeriesScraper.resolveDanmuSeasonNumber(effectiveTitle, eps, rawIdx, ov);
        } else {
            int parsedSeason = DandanplayProvider.extractSeasonNum(epTitle);
            if (parsedSeason <= 0)
                parsedSeason = DandanplayProvider.extractSeasonNum(effectiveTitle);
            seasonNum = parsedSeason;
        }
        String boundAnimeId = ov != null ? ov.danmuAnimeId : "";
        String boundOrigin = ov != null ? ov.danmuOrigin : "";
        long durSec =
                (a.player != null && a.prepared && a.player.getDuration() > 0)
                        ? (a.player.getDuration() / 1000L)
                        : 0L;
        return new DanmuProvider.MatchQuery(
                effectiveTitle,
                epTitle,
                epNum,
                durSec,
                seasonNum,
                movie,
                boundAnimeId,
                boundOrigin);
    }

    static String danmuServerSignature(DanmuSettingsPanel.DanmuConfig cfg) {
        if (cfg == null) return "";
        return cfg.serverUrls + "|" + cfg.appId + "|" + cfg.appSecret;
    }

    static boolean shouldApplyAsyncMatchResult(
            DanmuSettingsPanel.DanmuConfig requestCfg, DanmuSettingsPanel.DanmuConfig latestCfg) {
        if (requestCfg == null || latestCfg == null || !latestCfg.enabled) {
            return false;
        }
        return danmuServerSignature(requestCfg).equals(danmuServerSignature(latestCfg));
    }

    static boolean shouldStartSegmentedSessionOnConfigUpdate(
            boolean enabled,
            String serverUrls,
            boolean hasActiveSegmentedSession,
            boolean hasLegacyLoadedDanmaku,
            String previousServerSignature,
            String nextServerSignature) {
        if (!enabled || serverUrls == null || serverUrls.trim().isEmpty()) {
            return false;
        }
        String prev = previousServerSignature == null ? "" : previousServerSignature;
        String next = nextServerSignature == null ? "" : nextServerSignature;
        boolean serverChanged = !prev.equals(next);
        if (hasLegacyLoadedDanmaku) {
            return serverChanged;
        }
        return !hasActiveSegmentedSession || serverChanged;
    }

    void startSegmentedDanmuSession(
            final DanmuSettingsPanel.DanmuConfig cfg, final boolean showFeedback) {
        host.closeSegmentedDanmuSession();
        if (cfg == null || !cfg.enabled) {
            host.danmaku.enabled(false);
            host.danmuStatus.markDisabled();
            return;
        }
        host.danmaku.applyConfig(cfg);
        final DandanplayProvider provider = cfg.createProvider();
        if (provider.getConfiguredOrigins().isEmpty()) {
            if (showFeedback) {
                a.toast("未配置自定义弹幕服务源，请在弹幕设置中填写服务地址或导入本地文件");
            }
            return;
        }
        final int serial = ++host.danmuSessionSerial;
        final int loadSer = ++host.danmuLoadSerial;
        final DanmuOwnership.RequestContext ownerSnap = host.danmuOwner;
        final DanmuProvider.CancellationToken token = new DanmuProvider.CancellationToken();
        host.danmuMatchToken = token;
        String sig = danmuServerSignature(cfg);
        host.activeDanmuServerSignature = sig;
        host.lastObservedDanmuServerSignature = sig;
        host.danmuStatus.markLoading(DanmuOwnership.SourceKind.CUSTOM_SERVICE);
        final DanmuProvider.MatchQuery query = buildDanmuMatchQuery();
        final String siteKeySnap = host.site != null && host.site.key != null ? host.site.key : "";
        final String videoIdSnap = host.video != null && host.video.id != null ? host.video.id : "";
        final String rawTitleSnap = host.video != null && host.video.title != null ? host.video.title : "";
        final int rawEpIdxSnap = host.episodeIndex();
        final String epDisplaySnap = host.currentEpisodeDisplayLabel();
        a.worker.execute(
                () -> {
                    try {
                        DanmuProvider.Candidate manualHit = null;
                        SeriesScrapeStore.OverrideRecord ov =
                                SeriesScrapeStore.load(a, siteKeySnap, videoIdSnap, rawTitleSnap);
                        String manualBoundId =
                                (ov != null && rawEpIdxSnap >= 0)
                                        ? ov.danmuEpisodeIdOverrides.get(rawEpIdxSnap)
                                        : null;
                        if (manualBoundId != null && !manualBoundId.trim().isEmpty()) {
                            try {
                                DandanplayProvider.BoundEpisode decoded =
                                        DandanplayProvider.decodeBoundEpisodeId(
                                                manualBoundId, provider.getConfiguredOrigins());
                                manualHit =
                                        new DanmuProvider.Candidate(
                                                decoded.origin,
                                                ov.danmuAnimeId,
                                                ov.danmuTitleOverride.isEmpty()
                                                        ? query.title
                                                        : ov.danmuTitleOverride,
                                                manualBoundId,
                                                epDisplaySnap,
                                                1.0);
                            } catch (Exception ignored) {
                            }
                        }
                        List<DanmuProvider.Candidate> candidates =
                                manualHit != null
                                        ? Collections.singletonList(manualHit)
                                        : provider.matchOrSearch(query, token);
                        final DanmuProvider.Candidate best =
                                (candidates != null && !candidates.isEmpty())
                                        ? candidates.get(0)
                                        : null;
                        String rawCid = "";
                        if (best != null
                                && best.boundEpisodeId != null
                                && !best.boundEpisodeId.isEmpty()) {
                            try {
                                rawCid =
                                        DandanplayProvider.decodeBoundEpisodeId(
                                                        best.boundEpisodeId,
                                                        provider.getConfiguredOrigins())
                                                .rawEpisodeId;
                            } catch (Exception ignored) {
                            }
                        }
                        final String resolvedCommentId = rawCid;
                        AppLog.i(
                                "PlaybackControls",
                                DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                        "match",
                                        200,
                                        ownerSnap != null ? ownerSnap.anonId() : "-",
                                        candidates == null ? 0 : candidates.size()));
                        a.ui.post(
                                () -> {
                                    if (token.isCancelled()
                                            || serial != host.danmuSessionSerial
                                            || loadSer != host.danmuLoadSerial
                                            || !host.isDanmuOwnerStillActive(ownerSnap)) {
                                        return;
                                    }
                                    host.danmuMatchToken = null;
                                    DanmuSettingsPanel.DanmuConfig latestCfg =
                                            playbackDanmuConfig();
                                    if (!shouldApplyAsyncMatchResult(cfg, latestCfg)) {
                                        return;
                                    }
                                    if (best == null
                                            || best.boundEpisodeId == null
                                            || best.boundEpisodeId.isEmpty()) {
                                        host.danmuStatus.markNoMatch();
                                        if (showFeedback) {
                                            a.toast("未匹配到本集弹幕，可在弹幕菜单「手动搜索弹幕」");
                                        }
                                        return;
                                    }
                                    final String matchLabel =
                                            best.animeTitle
                                                    + (best.episodeTitle.isEmpty()
                                                            ? ""
                                                            : " · " + best.episodeTitle);
                                    DanmuSegmentCache cache = new DanmuSegmentCache(provider);
                                    host.danmuSegmentCache = cache;
                                    host.danmakuLoaded = false;
                                    host.activeDanmuCandidate = best;
                                    host.danmaku.applyConfig(latestCfg);
                                    host.danmaku.attachSegmentCache(
                                            cache,
                                            new DanmakuView.SegmentEventListener() {
                                                @Override
                                                public void onSessionReady(
                                                        final boolean segmented,
                                                        final int knownTotalCount) {
                                                    a.ui.post(
                                                            () -> {
                                                                if (serial != host.danmuSessionSerial
                                                                        || !host.isDanmuOwnerStillActive(
                                                                                ownerSnap)) {
                                                                    return;
                                                                }
                                                                DanmuOwnership.GLOBAL
                                                                        .markConfirmedDanmuMounted(
                                                                                ownerSnap);
                                                                if (!segmented
                                                                        && knownTotalCount == 0) {
                                                                    host.danmuStatus.markNoComments(
                                                                            DanmuOwnership
                                                                                    .SourceKind
                                                                                    .CUSTOM_SERVICE,
                                                                            matchLabel,
                                                                            resolvedCommentId);
                                                                } else {
                                                                    host.danmuStatus.markLoaded(
                                                                            DanmuOwnership
                                                                                    .SourceKind
                                                                                    .CUSTOM_SERVICE,
                                                                            segmented
                                                                                    ? -1
                                                                                    : knownTotalCount,
                                                                            matchLabel,
                                                                            resolvedCommentId);
                                                                }
                                                                AppLog.i(
                                                                        "PlaybackControls",
                                                                        DanmuProvider.FailureInfo
                                                                                .sanitizedDiagnostic(
                                                                                        "open_session",
                                                                                        200,
                                                                                        ownerSnap
                                                                                                .anonId(),
                                                                                        knownTotalCount));
                                                            });
                                                }

                                                @Override
                                                public void onWindowReady(
                                                        int windowIndex, int count) {
                                                    a.ui.post(
                                                            () -> {
                                                                if (serial != host.danmuSessionSerial
                                                                        || !host.isDanmuOwnerStillActive(
                                                                                ownerSnap)) {
                                                                    return;
                                                                }
                                                                if (host.danmuStatus.state
                                                                        == DanmuOwnership.State
                                                                                .LOADING) {
                                                                    DanmuOwnership.GLOBAL
                                                                            .markConfirmedDanmuMounted(
                                                                                    ownerSnap);
                                                                    host.danmuStatus.markLoaded(
                                                                            DanmuOwnership
                                                                                    .SourceKind
                                                                                    .CUSTOM_SERVICE,
                                                                            -1,
                                                                            matchLabel,
                                                                            resolvedCommentId);
                                                                }
                                                            });
                                                }

                                                @Override
                                                public void onError(
                                                        final String stage,
                                                        final Throwable error,
                                                        final String fallbackMessage) {
                                                    final DanmuProvider.FailureInfo fi =
                                                            DanmuProvider.FailureInfo.classify(
                                                                    error);
                                                    AppLog.w(
                                                            "PlaybackControls",
                                                            DanmuProvider.FailureInfo
                                                                    .sanitizedDiagnostic(
                                                                            stage,
                                                                            fi.httpStatus,
                                                                            ownerSnap.anonId(),
                                                                            0),
                                                            null);
                                                    a.ui.post(
                                                            () -> {
                                                                if (serial != host.danmuSessionSerial
                                                                        || !host.isDanmuOwnerStillActive(
                                                                                ownerSnap)) {
                                                                    return;
                                                                }
                                                                host.danmuStatus.markFailure(
                                                                        DanmuOwnership.SourceKind
                                                                                .CUSTOM_SERVICE,
                                                                        fi);
                                                                refreshDanmuBadgeIcon();
                                                                String toastKey =
                                                                        stage
                                                                                + ":"
                                                                                + fi.kind
                                                                                + ":"
                                                                                + fi.httpStatus;
                                                                if (showFeedback
                                                                        || host.danmuStatus
                                                                                .shouldEmitAutoToast(
                                                                                        toastKey)) {
                                                                    a.toast(
                                                                            "本集弹幕加载失败："
                                                                                    + fi.shortReason);
                                                                }
                                                            });
                                                }
                                            });
                                    host.danmaku.enabled(true);
                                    cache.bindSession(best.boundEpisodeId);
                                    if (a.player != null && a.prepared) {
                                        host.danmaku.setPlaySpeed(a.player.getSpeed());
                                        cache.onPlaybackTick(
                                                a.player.getCurrentPosition(),
                                                a.player.isPlaying());
                                    }
                                    if (showFeedback) {
                                        a.toast("已匹配本集弹幕：" + matchLabel);
                                    }
                                });
                    } catch (DanmuProvider.CancelledException ignored) {
                    } catch (Exception error) {
                        final DanmuProvider.FailureInfo fi =
                                DanmuProvider.FailureInfo.classify(error);
                        AppLog.w(
                                "PlaybackControls",
                                DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                        "match",
                                        fi.httpStatus,
                                        ownerSnap != null ? ownerSnap.anonId() : "-",
                                        0),
                                null);
                        a.ui.post(
                                () -> {
                                    if (token.isCancelled()
                                            || serial != host.danmuSessionSerial
                                            || loadSer != host.danmuLoadSerial
                                            || !host.isDanmuOwnerStillActive(ownerSnap)) {
                                        return;
                                    }
                                    host.danmuMatchToken = null;
                                    host.danmuStatus.markFailure(
                                            DanmuOwnership.SourceKind.CUSTOM_SERVICE, fi);
                                    refreshDanmuBadgeIcon();
                                    String toastKey = "match:" + fi.kind + ":" + fi.httpStatus;
                                    if (showFeedback || host.danmuStatus.shouldEmitAutoToast(toastKey)) {
                                        a.toast("本集弹幕加载失败：" + fi.shortReason);
                                    }
                                });
                    }
                });
    }

    void onDanmuConfigUpdated(DanmuSettingsPanel.DanmuConfig config) {
        if (config == null || host.danmaku.closed || a.playbackControls != host) return;
        host.danmaku.applyConfig(config);
        host.syncModernActionVisibility();
        if (!host.modernTv && a.playerChrome != null) a.playerChrome.scheduleLayout();
        refreshDanmuBadgeIcon();
        String prevSig = host.lastObservedDanmuServerSignature;
        String nextSig = danmuServerSignature(config);
        host.lastObservedDanmuServerSignature = nextSig;
        if (!config.enabled) {
            ++host.danmuLoadSerial;
            host.danmuStatus.markDisabled();
            host.closeSegmentedDanmuSession();
            return;
        }
        if (a.isLive() || a.isCast()) return;
        if (!host.danmakuLoaded && a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true)
                && !collectResolvedDanmakuUrls().isEmpty()) {
            loadDanmakuCandidateChain(collectResolvedDanmakuUrls(), 0, false);
            return;
        }
        if (config.serverUrls.isEmpty()) {
            if (host.danmuSegmentCache != null) {
                host.closeSegmentedDanmuSession();
            }
            return;
        }
        if (shouldStartSegmentedSessionOnConfigUpdate(
                config.enabled,
                config.serverUrls,
                host.danmuSegmentCache != null || host.danmuMatchToken != null,
                host.danmakuLoaded,
                prevSig,
                nextSig)) {
            startSegmentedDanmuSession(config, false);
        }
    }

    private String danmuSeriesKey() {
        return VideoSkipStore.recordKey(host.site == null ? "" : host.site.key,
                VideoSkipStore.videoKeyFrom(host.video, null));
    }

    DanmuSettingsPanel.DanmuConfig playbackDanmuConfig() {
        return DanmuSettingsPanel.loadConfig(a, a.isTvDevice(), danmuSeriesKey());
    }

    void openDanmuSettingsPanel() {
        if (host.activeDialog != null) {
            host.activeDialog.dismiss();
            host.activeDialog = null;
        }
        if (host.skipCountdownPill != null) {
            host.skipCountdownPill.dismissSilently();
        }
        host.lastObservedDanmuServerSignature =
                danmuServerSignature(playbackDanmuConfig());
        host.dialogOpen = true;
        host.hideButtonTooltip(true);
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        host.activeDialog =
                DanmuSettingsPanel.showAppDialog(
                        a,
                        a.isTvDevice(),
                        danmuSeriesKey(),
                        this::onDanmuConfigUpdated,
                        dialog -> {
                            if (host.activeDialog != dialog) return;
                            host.activeDialog = null;
                            host.dialogOpen = false;
                            if (a.isFinishing()
                                    || (android.os.Build.VERSION.SDK_INT >= 17
                                            && a.isDestroyed())) {
                                return;
                            }
                            a.scheduleHide();
                            if (a.isTvDevice() && a.controlsVisible) {
                                host.restoreToolbarFocusAfterSubmenu();
                            }
                            if (a.ui != null) {
                                a.ui.post(
                                        () -> {
                                            if (a.playbackControls == host && !host.dialogOpen) {
                                                host.refreshTooltipForCurrentFocus();
                                            }
                                        });
                            }
                        });
    }

    void refreshDanmuBadgeIcon() {
        Button dmBtn = host.buttons.get(TvPlayerToolbarOrder.KEY_DANMAKU);
        if (dmBtn != null) dmBtn.invalidate();
    }

    void openManualDanmuSearchDialog(final Runnable onCancelBack) {
        DanmuSettingsPanel.DanmuConfig cfg = playbackDanmuConfig();
        DandanplayProvider provider = cfg.createProvider();
        String rawTitle = host.video != null && host.video.title != null ? host.video.title.trim() : "";
        Cms.Episode ep = a.activeEpisode != null ? a.activeEpisode : host.resolved;
        String epName = ep != null && ep.name != null ? ep.name.trim() : "";
        List<Cms.Episode> eps =
                a.activeLine != null && a.activeLine.episodes != null
                        ? a.activeLine.episodes
                        : Collections.<Cms.Episode>emptyList();
        int rawIdx = host.episodeIndex();
        int epNum =
                (rawIdx >= 0 && rawIdx < eps.size())
                        ? TvSeriesScraper.resolveDanmuEpisodeNumber(rawTitle, eps, rawIdx, null)
                        : DandanplayProvider.extractEpisodeNum(epName);
        if (host.activeDialog != null && host.activeDialog.isShowing()) {
            try {
                host.activeDialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        final boolean[] selectedRef = {false};
        Dialog dlg =
                TvDanmuSearchDialog.show(
                        a,
                        provider,
                        rawTitle,
                        epName,
                        epNum,
                        cand -> {
                            selectedRef[0] = true;
                            host.dialogOpen = false;
                            host.activeDialog = null;
                            bindManualDanmuCandidate(cand);
                        });
        if (dlg == null) return;
        host.activeDialog = dlg;
        host.dialogOpen = true;
        dlg.setOnDismissListener(
                d -> {
                    if (host.activeDialog == dlg) {
                        host.activeDialog = null;
                        host.dialogOpen = false;
                        TvQrInputHelper.dismissActive();
                        if (!a.isFinishing()
                                && (android.os.Build.VERSION.SDK_INT < 17 || !a.isDestroyed())) {
                            a.scheduleHide();
                            if (a.isTvDevice() && a.controlsVisible) {
                                host.restoreToolbarFocusAfterSubmenu();
                            }
                            if (!selectedRef[0] && onCancelBack != null) {
                                onCancelBack.run();
                            }
                        }
                    }
                });
    }

    void bindManualDanmuCandidate(DanmuProvider.Candidate cand) {
        if (cand == null || cand.boundEpisodeId == null || cand.boundEpisodeId.isEmpty()) return;
        String siteKey = host.site != null && host.site.key != null ? host.site.key : "";
        String videoId = host.video != null && host.video.id != null ? host.video.id : "";
        String rawTitle = host.video != null && host.video.title != null ? host.video.title.trim() : "";
        SeriesScrapeStore.OverrideRecord existing =
                SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);
        SeriesScrapeStore.OverrideRecord rec =
                existing != null ? existing : new SeriesScrapeStore.OverrideRecord();
        if (!cand.animeId.isEmpty()) rec.danmuAnimeId = cand.animeId;
        if (!cand.sourceOrigin.isEmpty()) rec.danmuOrigin = cand.sourceOrigin;
        if (!cand.animeTitle.isEmpty()) rec.danmuTitleOverride = cand.animeTitle;
        int rawIdx = host.episodeIndex();
        if (rawIdx >= 0) {
            rec.danmuEpisodeIdOverrides.put(rawIdx, cand.boundEpisodeId);
        }
        SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec);

        DanmuSettingsPanel.DanmuConfig refreshed = playbackDanmuConfig();
        if (!refreshed.enabled) {
            DanmuSettingsPanel.setEnabled(a, danmuSeriesKey(), true);
            refreshed = playbackDanmuConfig();
        }
        host.danmaku.applyConfig(refreshed);
        startSegmentedDanmuSession(refreshed, true);
        host.syncModernActionVisibility();
        if (!host.modernTv && a.playerChrome != null) a.playerChrome.scheduleLayout();
        host.updateLabels();
        a.toast(
                "已绑定弹幕："
                        + (cand.animeTitle.isEmpty() ? "所选剧目" : cand.animeTitle)
                        + (cand.episodeTitle.isEmpty() ? "" : " · " + cand.episodeTitle));
    }

    void danmaku() {
        danmaku(null);
    }

    void danmaku(Runnable onCancelBack) {
        host.danmuStatus.episodeLabel = host.currentEpisodeDisplayLabel();
        String statusHeadline = host.danmuStatus.statusHeadline();
        DanmuSettingsPanel.DanmuConfig dmCur = playbackDanmuConfig();
        boolean autoLoad = a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true);
        boolean currentlyShown = dmCur.enabled;

        List<PlayerBubble.Row> rows = new ArrayList<>();
        rows.add(
                PlayerBubble.Row.item(0, currentlyShown ? "关闭弹幕…" : "开启弹幕…", currentlyShown));
        rows.add(PlayerBubble.Row.item(1, "重试本集（本集）", false));
        rows.add(PlayerBubble.Row.item(2, "🔍 手动搜索弹幕（适合网盘加长文件名）", false));
        rows.add(PlayerBubble.Row.item(3, "校正集数 / 更换匹配（本剧）", false));
        rows.add(PlayerBubble.Row.item(4, "导入本地弹幕文件（本集）", false));
        rows.add(
                PlayerBubble.Row.item(
                        5, "自动加载片源弹幕：" + (autoLoad ? "开启" : "关闭") + "（以后播放沿用）", autoLoad));
        rows.add(
                PlayerBubble.Row.item(
                        6,
                        "弹幕偏好（" + DanmuSettingsPanel.formatCompactStatus(dmCur) + " · 以后播放沿用）",
                        false));

        String rec = host.danmuStatus.recommendedInitialFocusAction();
        int initialFocus = "retry".equals(rec) ? 1 : ("correct".equals(rec) ? 2 : 0);

        host.showStructuredBubble(
                "弹幕",
                statusHeadline,
                rows,
                initialFocus,
                i -> {
                    if (i == 0) {
                        String series = danmuSeriesKey();
                        String[] scopes = series.isEmpty() ? new String[] {"全局"} : new String[] {"本剧集", "全局"};
                        host.choose(currentlyShown ? "关闭弹幕" : "开启弹幕", scopes, 0, index -> {
                            DanmuSettingsPanel.setEnabled(a, index == 0 ? series : "", !currentlyShown);
                            onDanmuConfigUpdated(playbackDanmuConfig());
                            refreshDanmuBadgeIcon();
                        }, () -> danmaku(onCancelBack));
                        return;
                    }
                    if (i == 1) {
                        retryCurrentEpisodeDanmu(true);
                        return;
                    }
                    if (i == 2) {
                        openManualDanmuSearchDialog(() -> danmaku(onCancelBack));
                        return;
                    }
                    if (i == 3) {
                        TvSeriesScrapeDialog.show(
                                a,
                                host.site,
                                host.video,
                                a.activeLine,
                                () -> {
                                    DanmuSettingsPanel.DanmuConfig refreshed =
                                            playbackDanmuConfig();
                                    if (refreshed.enabled && !refreshed.serverUrls.isEmpty()) {
                                        startSegmentedDanmuSession(refreshed, true);
                                    }
                                    host.updateLabels();
                                });
                        return;
                    }
                    if (i == 4) {
                        a.pickDanmaku();
                        return;
                    }
                    if (i == 5) {
                        boolean nextAuto = !autoLoad;
                        a.prefs.edit().putBoolean(Prefs.DANMAKU_DEFAULT, nextAuto).apply();
                        a.toast(nextAuto ? "以后播放将自动加载片源弹幕" : "已关闭以后播放自动加载片源弹幕");
                        return;
                    }
                    if (i == 6) {
                        openDanmuSettingsPanel();
                    }
                },
                "",
                true,
                onCancelBack);
    }

    void applyExternalDanmaku(String rawUrl) {
        applyExternalDanmaku(rawUrl, host.danmuOwner);
    }

    void applyExternalDanmaku(String rawUrl, DanmuOwnership.RequestContext pushOwner) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return;
        if (pushOwner == null
                || !pushOwner.matches(host.danmuOwner)
                || !host.isDanmuOwnerStillActive(host.danmuOwner)) {
            return;
        }
        String candidate = rawUrl.trim();
        if (candidate.startsWith("[") || candidate.startsWith("{")) {
            try {
                org.json.JSONObject wrapper = new org.json.JSONObject().put("danmaku", candidate);
                String extracted = MediaOptions.extractDanmakuUrl(wrapper);
                if (!extracted.isEmpty()) candidate = extracted;
            } catch (Exception ignored) {
            }
        }
        String rewritten = LocalProxy.rewrite(candidate);
        if (rewritten == null || rewritten.isEmpty()) return;
        String previous = host.resolved.media.optString("danmaku");
        try {
            host.resolved.media.put("danmaku", rewritten);
            host.resolved.media.put("_danmakuSource", "plugin");
        } catch (Exception ignored) {
        }
        if (playbackDanmuConfig().enabled && a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true)
                && (!host.danmakuLoaded || !rewritten.equals(previous))) {
            final int loadSer = ++host.danmuLoadSerial;
            final DanmuOwnership.RequestContext ownerSnap = host.danmuOwner;
            host.closeSegmentedDanmuSession();
            host.danmuStatus.markLoading(DanmuOwnership.SourceKind.PLUGIN_PUSH);
            host.danmaku.enabled(true);
            host.danmaku.load(
                    rewritten,
                    DanmakuView.sanitizeDanmakuHeaders(rewritten, host.resolved.url, host.resolved.headers),
                    new DanmakuView.Listener() {
                        public void loaded(int count) {
                            if (loadSer != host.danmuLoadSerial || !host.isDanmuOwnerStillActive(ownerSnap)) {
                                return;
                            }
                            host.danmakuLoaded = count > 0;
                            if (count > 0) {
                                DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap);
                                host.danmuStatus.markLoaded(
                                        DanmuOwnership.SourceKind.PLUGIN_PUSH, count, "", "");
                                a.toast("已加载 " + count + " 条弹幕");
                            } else {
                                host.danmuStatus.markNoComments(
                                        DanmuOwnership.SourceKind.PLUGIN_PUSH, "", "");
                            }
                        }

                        public void error(String message) {
                            if (loadSer != host.danmuLoadSerial || !host.isDanmuOwnerStillActive(ownerSnap)) {
                                return;
                            }
                            host.danmakuLoaded = false;
                            host.danmuStatus.markFailure(
                                    DanmuOwnership.SourceKind.PLUGIN_PUSH,
                                    new DanmuProvider.FailureInfo(
                                            DanmuProvider.FailureKind.NETWORK_ERROR,
                                            0,
                                            0L,
                                            message));
                            if (!a.isLive() && !a.isCast()) {
                                DanmuSettingsPanel.DanmuConfig dmCfg =
                                        playbackDanmuConfig();
                                if (dmCfg.enabled && !dmCfg.serverUrls.isEmpty()) {
                                    startSegmentedDanmuSession(dmCfg, false);
                                }
                            }
                        }
                    });
        }
    }

    List<String> collectResolvedDanmakuUrls() {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (host.resolved != null && host.resolved.media != null) {
            org.json.JSONArray list = host.resolved.media.optJSONArray("danmakuList");
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    String u = list.optString(i, "").trim();
                    if (!u.isEmpty()) out.add(u);
                }
            }
            String primary = host.resolved.media.optString("danmaku", "").trim();
            if (!primary.isEmpty()) out.add(primary);
        }
        return new ArrayList<>(out);
    }

    private DanmuOwnership.SourceKind resolvedDanmakuSourceKind() {
        if (host.resolved != null
                && host.resolved.media != null
                && "plugin".equals(host.resolved.media.optString("_danmakuSource", ""))) {
            return DanmuOwnership.SourceKind.PLUGIN_PUSH;
        }
        return DanmuOwnership.SourceKind.SOURCE_BUNDLED;
    }

    void loadDanmakuCandidateChain(
            final List<String> candidates, final int index, final boolean showUserError) {
        final int loadSer = ++host.danmuLoadSerial;
        loadDanmakuCandidateChain(
                candidates,
                index,
                showUserError,
                resolvedDanmakuSourceKind(),
                loadSer,
                host.danmuOwner,
                null);
    }

    private void loadDanmakuCandidateChain(
            final List<String> candidates,
            final int index,
            final boolean showUserError,
            final DanmuOwnership.SourceKind sourceKind,
            final int loadSer,
            final DanmuOwnership.RequestContext ownerSnap,
            final String lastErrorMsg) {
        if (loadSer != host.danmuLoadSerial || !host.isDanmuOwnerStillActive(ownerSnap)) {
            return;
        }
        if (candidates == null || index >= candidates.size()) {
            host.danmakuLoaded = false;
            if (!a.isLive() && !a.isCast()) {
                DanmuSettingsPanel.DanmuConfig dmCfg =
                        playbackDanmuConfig();
                host.danmaku.applyConfig(dmCfg);
                if (dmCfg.enabled && !dmCfg.serverUrls.isEmpty()) {
                    startSegmentedDanmuSession(dmCfg, showUserError);
                    return;
                }
            }
            if (lastErrorMsg != null && !lastErrorMsg.isEmpty()) {
                host.danmuStatus.markFailure(
                        sourceKind,
                        new DanmuProvider.FailureInfo(
                                DanmuProvider.FailureKind.NETWORK_ERROR, 0, 0L, lastErrorMsg));
            } else {
                host.danmuStatus.markNoMatch();
            }
            if (showUserError) {
                host.message("当前片源暂未返回可用弹幕，可在「弹幕偏好」配置自定义弹幕服务或导入本地 XML / JSON 文件。");
            }
            return;
        }
        if (index == 0) {
            host.danmuStatus.markLoading(sourceKind);
        }
        String dmUrl = candidates.get(index);
        host.danmaku.enabled(true);
        host.danmaku.load(
                dmUrl,
                DanmakuView.sanitizeDanmakuHeaders(dmUrl, host.resolved.url, host.resolved.headers),
                new DanmakuView.Listener() {
                    public void loaded(int count) {
                        if (loadSer != host.danmuLoadSerial || !host.isDanmuOwnerStillActive(ownerSnap)) {
                            return;
                        }
                        if (count > 0) {
                            host.danmakuLoaded = true;
                            DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap);
                            host.danmuStatus.markLoaded(sourceKind, count, "", "");
                            refreshDanmuBadgeIcon();
                            AppLog.i(
                                    "PlaybackControls",
                                    DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                            "direct_load", 200, ownerSnap.anonId(), count));
                            a.toast("已加载 " + count + " 条弹幕");
                        } else {
                            loadDanmakuCandidateChain(
                                    candidates,
                                    index + 1,
                                    showUserError,
                                    sourceKind,
                                    loadSer,
                                    ownerSnap,
                                    lastErrorMsg);
                        }
                    }

                    public void error(String message) {
                        if (loadSer != host.danmuLoadSerial || !host.isDanmuOwnerStillActive(ownerSnap)) {
                            return;
                        }
                        loadDanmakuCandidateChain(
                                candidates,
                                index + 1,
                                showUserError,
                                sourceKind,
                                loadSer,
                                ownerSnap,
                                message);
                    }
                });
    }

    void retryCurrentEpisodeDanmu(boolean showFeedback) {
        host.danmuStatus.reset(host.currentEpisodeDisplayLabel());
        List<String> dmCandidates = collectResolvedDanmakuUrls();
        if (dmCandidates.isEmpty()) {
            String recentDm = CspEngine.consumeRecentPluginDanmaku(host.danmuOwner, 120000L);
            if (!recentDm.isEmpty()) {
                String rewritten = LocalProxy.rewrite(recentDm);
                try {
                    host.resolved.media.put("danmaku", rewritten);
                    host.resolved.media.put("_danmakuSource", "plugin");
                } catch (Exception ignored) {
                }
                if (rewritten != null && !rewritten.isEmpty()) {
                    dmCandidates = Collections.singletonList(rewritten);
                }
            }
        }
        if (!dmCandidates.isEmpty()) {
            host.closeSegmentedDanmuSession();
            loadDanmakuCandidateChain(dmCandidates, 0, showFeedback);
            return;
        }
        DanmuSettingsPanel.DanmuConfig cur = playbackDanmuConfig();
        DanmuSettingsPanel.DanmuConfig.Builder b = cur.toBuilder();
        b.enabled = true;
        DanmuSettingsPanel.DanmuConfig enabledCfg = b.build();
        // A one-off retry must not change another series' preference.
        if (!enabledCfg.serverUrls.isEmpty()) {
            startSegmentedDanmuSession(enabledCfg, showFeedback);
        } else {
            host.danmuStatus.markNoMatch();
            if (showFeedback) {
                openDanmuSettingsPanel();
                a.toast("请先填写自定义弹幕服务地址，或导入本地 XML / JSON");
            }
        }
    }
}
