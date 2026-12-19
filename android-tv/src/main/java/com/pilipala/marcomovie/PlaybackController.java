package com.pilipala.marcomovie;

import android.graphics.Color;
import android.net.Uri;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.pilipala.marcomovie.hud.EpisodeHoldSwitchOverlay;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Playback resolution (direct, plugin/JS player, web resolver, magnet stream), player page
 * lifecycle, mini-player transitions, remote seek gesture, control overlay auto-hide, and watch
 * history bookmark persistence extracted from {@link MainActivity}.
 */
final class PlaybackController {
    private static final java.util.concurrent.atomic.AtomicInteger LAST_VOD_TIMEOUT_FALLBACK_TICKET =
            new java.util.concurrent.atomic.AtomicInteger(-1);
    static final ExecutorService PLAYER_RESOLVE =
            com.poixtig.kino.media.KinoPlaybackSession.resolveExecutor();

    static final ExecutorService STORAGE_EXECUTOR = WatchHistory.STORAGE_EXECUTOR;
    private static final long DISK_SAVE_INTERVAL_MS = 15000L;

    private PlaybackController() {}

    static WatchHistory.Entry cloneBookmark(WatchHistory.Entry src) {
        return WatchHistory.cloneEntry(src);
    }

    static void updateInMemoryBookmark(MainActivity a) {
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        try {
            int rawPos = a.player.getCurrentPosition();
            int position =
                    a.playbackControls != null
                            ? a.playbackControls.displayPosition(rawPos)
                            : rawPos;
            if (a.playbackControls != null
                    && a.playbackControls.pendingResumeMs > 0
                    && position < 2000) {
                position = a.playbackControls.pendingResumeMs;
            }
            if (position < 1000 && a.playingBookmark.position >= 1000) {
                position = a.playingBookmark.position;
            }
            a.playingBookmark.position = Math.max(0, position);
            int dur = a.player.getDuration();
            if (dur > 0) {
                a.playingBookmark.duration = dur;
            }
            a.playingBookmark.updated = System.currentTimeMillis();
        } catch (Exception ignored) {
        }
    }

    static String formatTime(int ms) {
        int sec = Math.max(0, ms / 1000);
        int h = sec / 3600;
        int m = (sec / 60) % 60;
        int s = sec % 60;
        StringBuilder sb = new StringBuilder(8);
        if (h > 0) {
            sb.append(h).append(':');
        }
        if (m < 10) sb.append('0');
        sb.append(m).append(':');
        if (s < 10) sb.append('0');
        sb.append(s);
        return sb.toString();
    }

    static void stopMagnet(MainActivity a) {
        if (a.magnetStream != null) {
            a.magnetStream.close();
            a.magnetStream = null;
        }
    }

    static void stopWeb(MainActivity a) {
        if (a.webResolver != null) {
            a.webResolver.stop();
            a.webResolver = null;
        }
    }

    static void resolveWebPage(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, String prefix) {
        String address = (prefix == null ? "" : prefix) + ep.url;
        if (!Cms.isHttp(address)) {
            a.changingMiniEpisode = false;
            clearPlaybackLoading(a);
            failInPlaceSwitch(a, "解析页面地址不受支持。");
            return;
        }
        final int ticket = a.generation;
        final int serial = a.playbackResolveSerial;
        try {
            List<Cms.SniffRule> sniffRules =
                    a.config != null ? a.config.rules : java.util.Collections.emptyList();
            List<String> adHosts =
                    a.config != null ? a.config.ads : java.util.Collections.emptyList();
            String clickJs = ep.media != null ? ep.media.optString("click", "") : "";
            a.webResolver =
                    new WebResolver(
                            a,
                            address,
                            ep.headers,
                            sniffRules,
                            adHosts,
                            clickJs,
                            new WebResolver.Listener() {
                                public void media(String url, Map<String, String> headers) {
                                    if (ticket != a.generation || serial != a.playbackResolveSerial)
                                        return;
                                    a.webResolver = null;
                                    clearPlaybackLoading(a);
                                    Cms.Episode resolved = new Cms.Episode();
                                    resolved.name = ep.name;
                                    resolved.url = url;
                                    resolved.headers.putAll(headers);
                                    resolved.media = ep.media;
                                    openPlayer(a, s, v, resolved);
                                }

                                public void failed(String reason) {
                                    if (ticket == a.generation
                                            && serial == a.playbackResolveSerial) {
                                        a.changingMiniEpisode = false;
                                        clearPlaybackLoading(a);
                                        stopWeb(a);
                                        failInPlaceSwitch(a, reason);
                                    }
                                }
                            });
            if (a.webResolver.view() != null) {
                a.playbackLoading.addView(a.webResolver.view(), new FrameLayout.LayoutParams(1, 1));
            }
        } catch (Exception error) {
            AppLog.w("PlaybackController", "WebResolver init failed", error);
            a.changingMiniEpisode = false;
            clearPlaybackLoading(a);
            failInPlaceSwitch(a, "这台设备无法打开网页播放组件。");
        }
    }

    static void failInPlaceSwitch(MainActivity a, String message) {
        a.quietResolveGeneration = -1;
        clearPendingHistoryMigration(a);
        if (a.playerChrome != null) a.playerChrome.setLoading(false);
        if (a.current != null && a.current.player) {
            if (a.playerChrome != null && (!a.prepared || a.player == null)) {
                a.playerChrome.setTerminalError(message);
            }
            if (a.playStatus != null) a.playStatus.setText(message);
            showControls(a, true);
        }
        a.toast(message);
    }

    static void clearPendingHistoryMigration(MainActivity a) {
        if (a != null) {
            a.pendingHistoryMigration = null;
        }
    }

    static void clearMismatchedHistoryMigration(MainActivity a, Cms.Site site, Cms.Video video) {
        if (a == null || a.pendingHistoryMigration == null) return;
        String siteKey = site == null ? null : site.key;
        String videoId = video == null ? null : video.id;
        if (!a.pendingHistoryMigration.matchesTarget(siteKey, videoId)) {
            a.pendingHistoryMigration = null;
        }
    }

    static boolean matchesHistoryFallbackBookmark(
            WatchHistory.Entry bm, Cms.Site failedSite, Cms.Video video) {
        return matchesHistoryFallbackBookmark(null, bm, failedSite, video);
    }

    static boolean matchesHistoryFallbackBookmark(
            MainActivity a, WatchHistory.Entry bm, Cms.Site failedSite, Cms.Video video) {
        if (bm == null || bm.title == null || bm.title.trim().isEmpty()) return false;
        if (failedSite == null
                || failedSite.key == null
                || failedSite.key.isEmpty()
                || "live".equals(failedSite.key)) {
            return false;
        }
        if (video == null || video.id == null || video.id.isEmpty()) {
            return false;
        }
        boolean siteMatch =
                a != null
                        ? TvMultiSourceStore.siteMatchesHistoryKey(a, failedSite, bm.site)
                        : TvMultiSourceStore.siteMatchesHistoryKey(failedSite, bm.site);
        return siteMatch && video.id.equals(bm.id);
    }

    static boolean tryHistoryCrossSourceFailover(
            MainActivity a,
            Cms.Site failedSite,
            Cms.Video video,
            int currentPositionMs,
            String reason) {
        if (a == null
                || failedSite == null
                || "live".equals(failedSite.key)
                || a.historyFallbackInFlight) {
            return false;
        }
        WatchHistory.Entry bm = a.historyFallbackBookmark;
        if (bm == null) {
            return false;
        }
        if (!matchesHistoryFallbackBookmark(a, bm, failedSite, video)) {
            a.historyFallbackBookmark = null;
            return false;
        }
        if (!CatalogScreen.hasAlternativeHistorySources(a, failedSite.key)) {
            return false;
        }
        WatchHistory.Entry updated = WatchHistory.cloneEntry(bm);
        if (currentPositionMs > updated.position) {
            updated.position = currentPositionMs;
        }
        a.historyFallbackBookmark = null;
        CatalogScreen.resumeHistoryFromAlternativeSources(
                a, updated, failedSite.key, reason, false);
        return true;
    }

    static WatchHistory.Entry lookupSavedBookmark(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        if (a == null
                || s == null
                || s.key == null
                || "live".equals(s.key)
                || v == null
                || v.id == null
                || ep == null) {
            return null;
        }
        int epIdx = line != null ? line.episodes.indexOf(ep) : -1;
        WatchHistory.Entry aliasCandidate = null;
        for (WatchHistory.Entry entry : a.watchHistory()) {
            if (entry == null || !v.id.equals(entry.id)) continue;
            boolean exactSite = s.key.equals(entry.site);
            boolean aliasSite =
                    !exactSite && TvMultiSourceStore.siteMatchesHistoryKey(a, s, entry.site);
            if (!exactSite && !aliasSite) continue;
            boolean sameName = ep.name != null && ep.name.equals(entry.episode);
            boolean sameIndex =
                    line != null
                            && line.name != null
                            && line.name.equals(entry.line)
                            && epIdx >= 0
                            && epIdx == entry.index;
            if (sameName || sameIndex) {
                if (exactSite) return entry;
                if (aliasCandidate == null) aliasCandidate = entry;
            }
            if (exactSite) break;
        }
        return aliasCandidate;
    }

    static Cms.Site findPushSite(MainActivity a) {
        if (a == null || a.config == null) return null;
        for (Cms.Site site : a.config.sites) {
            if (site.api != null
                    && site.api.toLowerCase(Locale.ROOT).contains("push")
                    && a.available(site)) {
                return site;
            }
        }
        return null;
    }

    static final class FreshOriginalTarget {
        final Cms.Line line;
        final Cms.Episode episode;

        FreshOriginalTarget(Cms.Line line, Cms.Episode episode) {
            this.line = line;
            this.episode = episode;
        }
    }

    static boolean looksLikeNetdiskLine(Cms.Site s, Cms.Line line, String url) {
        return PlaybackResolver.looksLikeNetdiskLine(s, line, url);
    }

    static void markLoopbackPortUnreachable(int port) {
        PlaybackResolver.markLoopbackPortUnreachable(port);
    }

    static int extractExternalLoopbackPort(String rawUrl) {
        return PlaybackResolver.extractExternalLoopbackPort(rawUrl);
    }

    static boolean shouldFreshReResolveOriginalLine(
            Cms.Site s,
            Cms.Line line,
            Cms.Episode ep,
            boolean prepared,
            int currentPos,
            WatchHistory.Entry historyFallback) {
        return PlaybackResolver.shouldFreshReResolveOriginalLine(
                s, line, ep, prepared, currentPos, historyFallback);
    }

    static boolean isDeadGoProxyLine(Cms.Line line) {
        return PlaybackResolver.isDeadGoProxyLine(line);
    }

    static FreshOriginalTarget nextLineAfterPlaybackFailure(
            Cms.Site site,
            Cms.Video video,
            Cms.Line activeLine,
            Cms.Episode original,
            Cms.Episode resolved) {
        return PlaybackResolver.nextLineAfterPlaybackFailure(
                site, video, activeLine, original, resolved);
    }

    static Cms.Video searchFreshVideoOnSameSite(
            MainActivity a, Cms.Site s, String title, String oldVodId) {
        return PlaybackResolver.searchFreshVideoOnSameSite(a, s, title, oldVodId);
    }

    private static void triggerFreshOriginalLineReResolve(
            final MainActivity a,
            final int ticket,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Line origLine,
            final Cms.Episode origEp,
            final int resumePos) {
        PlaybackResolver.triggerFreshOriginalLineReResolve(
                a, ticket, s, v, origLine, origEp, resumePos);
    }

    static DanmuOwnership.RequestContext ensureDanmuContext(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        return PlaybackResolver.ensureDanmuContext(a, s, v, line, ep);
    }

    static void prefetchDetailDualLines(
            MainActivity a,
            Cms.Site s,
            Cms.Video v,
            Cms.Line activeLine,
            Cms.Episode activeEpisode) {
        PlaybackResolver.prefetchDetailDualLines(a, s, v, activeLine, activeEpisode);
    }

    static void resolvePlayer(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        PlaybackResolver.resolvePlayer(a, s, v, line, ep);
    }

    private static void resolvePlayer(
            MainActivity a,
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            boolean quiet) {
        PlaybackResolver.resolvePlayer(a, s, v, line, ep, quiet);
    }

    private static void resolveWithinPlayRequest(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        PlaybackResolver.resolveWithinPlayRequest(a, s, v, line, ep);
    }

    static void showPlaybackLoading(MainActivity a) {
        a.playbackLoadingFocus = a.getCurrentFocus();
        if (a.markerHost != null) a.markerHost.abort();
        a.playbackLoading = new PlaybackLoading(a);
        if (a.quietResolveGeneration == a.generation) a.playbackLoading.setVisibility(View.INVISIBLE);
        a.root.addView(a.playbackLoading, new FrameLayout.LayoutParams(-1, -1));
        if (a.playerChrome != null) a.playerChrome.update();
        if (a.playbackLoading.getVisibility() == View.VISIBLE) a.playbackLoading.requestFocus();
    }

    static void clearPlaybackLoading(MainActivity a) {
        a.playbackResolveSerial++;
        if (a.playbackLoading != null) {
            if (a.playbackLoading.getParent() instanceof ViewGroup)
                ((ViewGroup) a.playbackLoading.getParent()).removeView(a.playbackLoading);
            a.playbackLoading = null;
            if (a.playerChrome != null) a.playerChrome.update();
            if (a.playbackLoadingFocus != null && UiCompat.isAttached(a.playbackLoadingFocus))
                a.playbackLoadingFocus.requestFocus();
            a.playbackLoadingFocus = null;
            if (a.playerChrome != null) a.playerChrome.update();
        }
    }

    static void openPlayer(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode e) {
        com.poixtig.kino.core.KinoMemoryGuardian.onPrepareHeavyPlayback();
        clearMismatchedHistoryMigration(a, s, v);
        if (e.url != null) {
            e.url = e.url.trim();
            if (e.url.startsWith("//")) {
                e.url = "https:" + e.url;
            }
            if (e.url.regionMatches(true, 0, "webview://", 0, 10)) {
                e.url = e.url.substring(10).trim();
                resolveWebPage(a, s, v, e, "");
                return;
            }
            if (a.config != null
                    && (e.url.regionMatches(true, 0, "proxy://", 0, 8)
                            || e.url.contains("/proxy"))) {
                try {
                    a.ensureProxy(a.config);
                } catch (Exception ignored) {
                }
            }
            e.url = LocalProxy.rewrite(e.url);
        }
        if (e.url != null && e.url.startsWith("magnet:?")) {
            magnetPlayer(a, s, v, e);
            return;
        }
        if (!Cms.isMedia(e.url)) {
            clearPendingHistoryMigration(a);
            if (a.playerChrome != null) a.playerChrome.setLoading(false);
            a.notice("这条剧集需要解析或使用了特殊协议，基础版尚未支持。");
            return;
        }
        if (a != null
                && s != null
                && !s.supported()
                && a.activeLine != null
                && a.activeLine.episodes != null
                && !isDeadGoProxyLine(a.activeLine)) {
            int curEpIdx =
                    a.activeLine.episodes.indexOf(a.activeEpisode != null ? a.activeEpisode : e);
            if (curEpIdx >= 0 && curEpIdx + 1 < a.activeLine.episodes.size()) {
                Cms.Episode nextEp = a.activeLine.episodes.get(curEpIdx + 1);
                String nextId = nextEp != null && nextEp.url != null ? nextEp.url.trim() : "";
                String lineFlag = a.activeLine.name == null ? "" : a.activeLine.name;
                if (!nextId.isEmpty()
                        && !nextId.regionMatches(true, 0, "push://", 0, 7)
                        && !Cms.isDirectStreamUrl(LocalProxy.rewrite(nextId))) {
                    com.poixtig.kino.core.KinoEpisodePrefetcher.scheduleNextEpisode(
                            s.key,
                            lineFlag,
                            nextId,
                            () -> a.engine(s).player(lineFlag, nextId));
                }
            }
        }
        final boolean quiet = a.quietResolveGeneration == a.generation;
        a.quietResolveGeneration = -1;
        MainActivity.Screen screen = new MainActivity.Screen(() -> playerPage(a, s, v, e, true, quiet));
        screen.player = true;
        a.open(screen, a.current == null || !a.current.player);
    }

    static void magnetPlayer(MainActivity a, Cms.Site site, Cms.Video video, Cms.Episode episode) {
        a.open(
                new MainActivity.Screen(
                        () -> {
                            a.renderPage(video.title, "MAGNET PLAYBACK");
                            TextView state = a.text("正在获取磁力文件列表…", 17, MainActivity.MUTED);
                            a.body.addView(state);
                            final int ticket = a.generation;
                            try {
                                a.magnetStream =
                                        MagnetStream.start(
                                                a,
                                                episode.url,
                                                new MagnetStream.Listener() {
                                                    public void progress(String message) {
                                                        if (ticket == a.generation)
                                                            state.setText(message);
                                                    }

                                                    public void files(
                                                            List<MagnetStream.MediaFile> files,
                                                            int suggested,
                                                            MagnetStream.Selection selection) {
                                                        if (ticket != a.generation) return;
                                                        String[] names = new String[files.size()];
                                                        for (int i = 0; i < names.length; i++)
                                                            names[i] = files.get(i).name;
                                                        new AppDialog.Builder(a)
                                                                .setTitle("选择要播放的视频")
                                                                .setSingleChoiceItems(
                                                                        names,
                                                                        suggested,
                                                                        (dialog, index) -> {
                                                                            dialog.dismiss();
                                                                            selection.select(index);
                                                                        })
                                                                .setNegativeButton(
                                                                        "取消",
                                                                        (dialog, index) ->
                                                                                a.onBackPressed())
                                                                .setOnCancelListener(
                                                                        dialog -> a.onBackPressed())
                                                                .show();
                                                    }

                                                    public void ready(
                                                            String url, String mime, String name) {
                                                        if (ticket != a.generation) return;
                                                        Cms.Episode resolved = new Cms.Episode();
                                                        resolved.name = name;
                                                        resolved.url = url;
                                                        resolved.headers.putAll(episode.headers);
                                                        try {
                                                            resolved.media =
                                                                    new JSONObject(
                                                                                    episode.media
                                                                                            .toString())
                                                                            .put("mimeType", mime);
                                                        } catch (Exception ignored) {
                                                        }
                                                        if (!a.back.isEmpty())
                                                            a.current = a.back.pop();
                                                        openPlayer(a, site, video, resolved);
                                                    }

                                                    public void error(String message) {
                                                        if (ticket == a.generation) {
                                                            state.setText(message);
                                                            a.addButton(
                                                                    a.body,
                                                                    a.button(
                                                                            "重试",
                                                                            "primary",
                                                                            a::refresh));
                                                        }
                                                    }
                                                });
                            } catch (Throwable error) {
                                AppLog.w("PlaybackController", "MagnetStream start failed", error);
                                state.setText("磁力播放初始化失败：" + error.getClass().getSimpleName());
                            }
                        }),
                true);
    }

    static void changeEpisode(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            Cms.Episode episode,
            int position) {
        changeEpisode(a, site, video, line, episode, position, false);
    }

    static void changeEpisode(MainActivity a, Cms.Site site, Cms.Video video, Cms.Line line,
            Cms.Episode episode, int position, boolean automatic) {
        boolean quiet = automatic && a.isTvDevice() && !a.miniMode && a.current != null && a.current.player;
        if (a.playerChrome != null && quiet) {
            a.playerChrome.quietStartup = true;
            showControls(a, false);
        }
        if (episode != null && episode.media != null && episode != a.activeEpisode) {
            episode.media.remove("_eofReconnectCount");
            episode.media.remove("_ioReconnectCount");
            episode.media.remove("_hwRetry");
        }
        a.changingMiniEpisode = a.miniMode;
        a.resumeAt = position;
        if (a.miniMode) {
            showEpisodeDetails(a, site, video);
        } else {
            rememberEpisodeOnBackStack(a, line, episode);
            if (a.current != null && a.current.player) {
                prepareInPlaceSwitch(a, line, episode);
            }
        }
        resolvePlayer(a, site, video, line, episode, quiet);
    }

    static void rememberEpisodeOnBackStack(MainActivity a, Cms.Line line, Cms.Episode episode) {
        if (a.back.isEmpty() || line == null || episode == null) return;
        MainActivity.Screen prev = a.back.peek();
        if (prev == null || prev.home || prev.retainedSearch != null) return;
        int epIdx = line.episodes.indexOf(episode);
        if (epIdx >= 0) {
            boolean desc = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
            int page = EpisodeSelection.pageFor(epIdx, line.episodes.size(), desc);
            prev.selection.select(line.name, page, line.episodes.size());
            prev.focus = "episode:" + line.name + ":" + epIdx;
            prev.episodeFocus = epIdx;
            prev.episodeFocusLine = line.name;
        }
    }

    static void prepareInPlaceSwitch(MainActivity a, Cms.Line line, Cms.Episode episode) {
        a.playbackSessionId++;
        a.playbackOutputState = null;
        if (a.playbackControls != null) {
            a.playbackControls.onSwitchingAway();
        }
        DanmuOwnership.GLOBAL.invalidateForSwitch();
        a.activeDanmuContext = null;
        finishSeek(a, false);
        savePlaybackHistory(a, true);
        stopWeb(a);
        stopMagnet(a);
        if (a.player != null) {
            try {
                a.player.release();
            } catch (Exception error) {
                AppLog.w("PlaybackController", "player.release failed", error);
            }
            a.player = null;
        }
        a.prepared = false;
        a.playing = false;
        if (a.playerChrome != null) {
            a.playerChrome.switchEpisode(episode, line);
        }
    }

    static void showEpisodeDetails(MainActivity a, Cms.Site site, Cms.Video video) {
        releasePlayer(a);
        if (a.current != null && a.current.player)
            a.current =
                    a.back.isEmpty()
                            ? new MainActivity.Screen(() -> a.detail(site, video))
                            : a.back.pop();
        if (a.current != null) {
            a.detail(site, video, video);
            a.restore(a.current);
        }
    }

    static void leavePlayback(MainActivity a) {
        a.playerLocked = false;
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        if (!a.back.isEmpty()) {
            releasePlayer(a);
            clearPendingHistoryMigration(a);
            a.current = a.back.pop();
            a.renderReturn(a.current);
            a.restore(a.current);
        } else {
            clearPendingHistoryMigration(a);
            a.onBackPressed();
        }
    }

    static void minimizePlayback(MainActivity a) {
        if (a.playbackControls == null || a.miniMode) return;
        a.playbackControls.cancelCommittedSeekPreview();
        if (a.playerLocked) {
            setPlayerLocked(a, false);
        }
        a.miniMode = true;
        if (a.playerChrome != null && a.playerChrome.startSpecBanner != null) {
            a.playerChrome.startSpecBanner.setMiniModeSuppressed(true);
        }
        showControls(a, false);
        if (a.playerChrome != null) a.playerChrome.syncClockViews();
        a.playbackControls.subtitle.setVisibility(View.GONE);
        a.playbackControls.danmaku.setVisibility(View.GONE);
        a.miniDetails = new MiniDetails(a);
    }

    static void expandPlayback(MainActivity a) {
        if (!a.miniMode) return;
        a.miniMode = false;
        if (a.miniDetails != null) {
            a.miniDetails.remove();
            a.miniDetails = null;
        }
        UiCompat.setClipToOutline(a.playbackLayer, false);
        a.playbackLayer.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        a.playbackControls.subtitle.setVisibility(View.VISIBLE);
        a.playbackControls.danmaku.setVisibility(View.VISIBLE);
        if (a.playerChrome != null) {
            if (a.playerChrome.startSpecBanner != null) {
                a.playerChrome.startSpecBanner.setMiniModeSuppressed(false);
            }
            a.playerChrome.syncClockViews();
        }
        a.playbackLayer.post(
                () -> {
                    if (a.playbackControls != null) {
                        a.playbackControls.resize(
                                a.playbackControls.videoWidth, a.playbackControls.videoHeight);
                        showControls(a, true);
                        a.playbackControls.timeline.requestFocus();
                    }
                });
    }

    static boolean useAutomaticDecoderFallback(int decoderPreference, boolean fallbackRequested) {
        return decoderPreference == 0 && fallbackRequested;
    }

    static final class StoppedPlayback {
        final MainActivity.Screen screen;
        final Cms.Site site;
        final Cms.Video video;
        final Cms.Episode episode;
        final int position;
        final boolean playOnReturn;
        final boolean wasMiniMode;

        StoppedPlayback(
                MainActivity a, PlaybackControls controls, int position, boolean wasMiniMode) {
            this.screen = a.current;
            this.site = controls.site;
            this.video = controls.video;
            this.episode = controls.resolved;
            this.position = position;
            this.playOnReturn = a.prepared ? a.playing : controls.playWhenPrepared;
            this.wasMiniMode = wasMiniMode;
        }
    }

    static void suspendStoppedPlayback(MainActivity a) {
        PlaybackControls controls = a.playbackControls;
        if (a.isFinishing()
                || a.current == null
                || !a.current.player
                || controls == null
                || a.isCast()) return;
        int position = a.isLive() ? 0 : safeCurrentPosition(a.player);
        if (position <= 0 && !a.isLive()) {
            position = a.resumeAt;
            if (position == 0 && a.playingBookmark != null) position = a.playingBookmark.position;
        }
        boolean wasMini = a.miniMode;
        a.stoppedTvPlayback = new StoppedPlayback(a, controls, position, wasMini);
        // Invalidate pending init/retry callbacks before surrendering the scarce hardware codec,
        // including mini-mode preview so TV SoC/TV hardware decoders are never leaked in background.
        releasePlayer(a, true);
    }

    static void restoreStoppedPlayback(MainActivity a) {
        StoppedPlayback saved = a.stoppedTvPlayback;
        if (saved == null) return;
        a.stoppedTvPlayback = null;
        if (a.current != saved.screen || a.isFinishing() || a.player != null) return;
        // Honor a timer that expired while another app owned the screen.
        boolean timerExpired =
                PlaybackControls.SESSION_SLEEP_TIMER.tick(SystemClock.elapsedRealtime());
        PlaybackControls.markSleepTimerInPlaceSwitch();
        a.resumeAt = saved.position;
        playerPage(a, saved.site, saved.video, saved.episode, saved.playOnReturn && !timerExpired);
        if (saved.wasMiniMode) {
            minimizePlayback(a);
        }
    }

    static void playerPage(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        playerPage(a, s, v, ep, true);
    }

    private static void playerPage(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, boolean playWhenPrepared) {
        playerPage(a, s, v, ep, playWhenPrepared, false);
    }

    private static void playerPage(MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep,
            boolean playWhenPrepared, boolean quiet) {
        ep.url = LocalProxy.rewrite(ep.url);
        final DanmuOwnership.RequestContext pageDanmuCtx =
                ensureDanmuContext(
                        a, s, v, a.activeLine, a.activeEpisode != null ? a.activeEpisode : ep);
        try {
            String dm = ep.media.optString("danmaku");
            if (dm != null && !dm.isEmpty()) {
                ep.media.put("danmaku", LocalProxy.rewrite(dm));
            } else {
                String recentDm = CspEngine.consumeRecentPluginDanmaku(pageDanmuCtx, 25000L);
                if (!recentDm.isEmpty()) {
                    ep.media.put("danmaku", LocalProxy.rewrite(recentDm));
                    ep.media.put("_danmakuSource", "plugin");
                }
            }
            JSONArray subtitles = ep.media.optJSONArray("subtitles");
            if (subtitles != null)
                for (int i = 0; i < subtitles.length(); i++) {
                    JSONObject sub = subtitles.optJSONObject(i);
                    if (sub != null) sub.put("url", LocalProxy.rewrite(sub.optString("url")));
                }
        } catch (Exception ignored) {
        }
        final boolean keepLocked =
                !a.isTvDevice()
                        && a.current != null
                        && a.current.player
                        && !a.miniMode
                        && a.playerLocked;
        JSONObject embySession = ep.media.optJSONObject("embySession");
        com.pilipala.emby.EmbyLibrary.Reporter retained = a.embyReporter;
        if (retained != null && retained.matches(embySession)) a.embyReporter = null;
        else retained = null;
        releasePlayer(a, true);
        a.activeDanmuContext = pageDanmuCtx;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null
                    && ((android.os.Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice())
                            || am.getMemoryClass() <= 128)) {
                a.images.evictAll();
                ImmersivePoster.trimMemory(
                        android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
            }
        } catch (Throwable ignored) {
        }
        a.embyReporter = retained;
        a.playingBookmark = null;
        a.deferPlayingBookmarkUntilMigrationCommit = false;
        if (s != null
                && s.api != null
                && s.api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                && embySession != null) {
            try {
                if (a.embyReporter == null)
                    a.embyReporter =
                            com.pilipala.emby.EmbyAccounts.open(a, s.api).track(embySession);
            } catch (Exception ignored) {
                // Check-in setup must not prevent an already resolved video from playing.
            }
        }
        String bookmarkId =
                v != null && v.id != null && !v.id.trim().isEmpty()
                        ? v.id.trim()
                        : (a.activeEpisode != null
                                        && a.activeEpisode.url != null
                                        && !a.activeEpisode.url.trim().isEmpty()
                                ? a.activeEpisode.url.trim()
                                : (v != null && v.title != null ? v.title.trim() : ""));
        if (v != null && !bookmarkId.isEmpty() && (v.id == null || v.id.trim().isEmpty())) {
            v.id = bookmarkId;
        }
        clearMismatchedHistoryMigration(a, s, v);
        if (s.key != null
                && !s.key.equals("live")
                && !bookmarkId.isEmpty()
                && a.activeLine != null
                && a.activeEpisode != null) {
            WatchHistory.Entry saved = lookupSavedBookmark(a, s, v, a.activeLine, a.activeEpisode);
            if (saved != null
                    && saved.site != null
                    && !s.key.equals(saved.site)
                    && a.pendingHistoryMigration == null) {
                a.pendingHistoryMigration =
                        new WatchHistory.PendingMigration(saved.key(), s.key, bookmarkId);
            }
            int initialResume =
                    a.resumeAt > 0
                            ? a.resumeAt
                            : (a.resumeAt < 0 ? 0 : (saved != null ? saved.resume() : 0));
            a.playingBookmark = new WatchHistory.Entry();
            a.playingBookmark.site = s.key;
            a.playingBookmark.id = bookmarkId;
            a.playingBookmark.title = v.title;
            a.playingBookmark.poster = v.poster;
            a.playingBookmark.line = a.activeLine.name;
            a.playingBookmark.episode = a.activeEpisode.name;
            String shareCand =
                    (v.id != null && (v.id.startsWith("push://") || v.id.contains("://")))
                            ? v.id.trim()
                            : (a.activeEpisode != null
                                            && a.activeEpisode.url != null
                                            && a.activeEpisode.url.startsWith("push://")
                                    ? a.activeEpisode.url.trim()
                                    : "");
            a.playingBookmark.shareUrl = shareCand;
            a.playingBookmark.index = a.activeLine.episodes.indexOf(a.activeEpisode);
            a.playingBookmark.position = Math.max(0, initialResume);
            a.playingBookmark.duration = saved != null ? Math.max(0, saved.duration) : 0;
            a.playingBookmark.updated = System.currentTimeMillis();
            a.lastBookmarkSave = a.playingBookmark.updated;
            final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
            boolean deferForMigration =
                    a.pendingHistoryMigration != null
                            && a.pendingHistoryMigration.matchesTarget(s.key, bookmarkId);
            a.deferPlayingBookmarkUntilMigrationCommit = deferForMigration;
            if (a.prefs != null && snapshot != null && !deferForMigration) {
                WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
                CloudSyncDialog.scheduleAutoPush(a, false);
            }
        }
        a.generation++;
        final int ticket = a.generation;
        final int sessionId = ++a.playbackSessionId;
        com.poixtig.kino.media.KinoPlaybackSession.beginSession(sessionId);
        a.blackScreenRecoveryCount = ep.media.optInt("_blackScreenRecoveryCount", 0);
        a.playbackOutputState = null;
        a.root = new FrameLayout(a);
        // Disable Android API 26+ defaultFocusHighlight and attach an explicit state_focused
        // pure-black background so a.root.requestFocus() when hiding TV controls never paints a
        // full-screen translucent gray highlight over letterbox bars or the video SurfaceView.
        UiCompat.setBackground(a.root, UiCompat.createFocusSafeColorBackground(Color.BLACK));
        UiCompat.setDefaultFocusHighlightEnabled(a.root, false);
        a.root.setFocusable(true);
        a.root.setFocusableInTouchMode(true);
        a.root.setTag("player-surface");
        a.scroll = null;
        final int decoderPreference = a.prefs.getInt(Prefs.DECODER_MODE, 0);
        final boolean useDecoderFallback =
                useAutomaticDecoderFallback(
                        decoderPreference, ep.media.optBoolean("_softwareFallback"));
        boolean softwareVideoActive =
                decoderPreference == 2
                        || (useDecoderFallback && ep.media.optInt("_fallbackMode", 2) == 2);
        boolean useCompatibleOutput =
                a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0) == 1
                        || softwareVideoActive
                        || ep.media.optBoolean("_videoOutputFallback");
        VideoOutput surface = new VideoOutput(a, useCompatibleOutput);
        VideoOutput.setWindowHdrMode(a, false);
        a.playbackLayer = new FrameLayout(a);
        a.playbackLayer.setKeepScreenOn(true);
        UiCompat.setDefaultFocusHighlightEnabled(a.playbackLayer, false);
        a.playbackLayer.setTag("playback-layer");
        a.root.addView(a.playbackLayer, new FrameLayout.LayoutParams(-1, -1));
        a.playbackLayer.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        a.playerChrome =
                new PlayerChrome(
                        a,
                        v,
                        ep,
                        "live".equals(s.key) && !ep.media.optBoolean("catchupReplay", false),
                        s.key, quiet);
        a.playbackControls =
                new PlaybackControls(
                        a, a.playerChrome.dock, a.playerChrome.progress, surface, s, v, ep);
        a.playerChrome.enableTvTouch(a.playbackLayer);
        final PlaybackControls controls = a.playbackControls;
        controls.playWhenPrepared = playWhenPrepared;
        a.root.addOnLayoutChangeListener(
                (view, l, t, r, b, ol, ot, or, ob) -> {
                    int w = r - l, h = b - t;
                    if (w > 0 && h > 0) {
                        if (w != a.usableWidth || h != a.usableHeight) {
                            a.usableWidth = w;
                            a.usableHeight = h;
                            view.requestApplyInsets();
                            view.post(
                                    () -> {
                                        if (ticket != a.generation || a.isFinishing()) return;
                                        if (a.playerChrome != null) a.playerChrome.relayout();
                                        if (a.playbackControls != null) {
                                            a.playbackControls.resize(
                                                    a.playbackControls.videoWidth,
                                                    a.playbackControls.videoHeight);
                                        }
                                    });
                        }
                    }
                });
        a.presentRoot(a.root, false);
        if (!a.isTvDevice()) a.root.requestApplyInsets();
        final String resolvedMime = MediaOptions.mime(ep.media);
        final boolean systemContainerUnsupported =
                MoviePlayer.isSystemPlayerUnsupportedContainer(ep.url, ep.name, resolvedMime);
        final boolean useSystemBackend =
                !ep.media.optBoolean("_systemErrorFallback")
                        && !systemContainerUnsupported
                        && (ep.media.optBoolean("_systemFallback")
                                || a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) == 1);
        final Surface[] activeSurface = new Surface[1];
        final boolean[] initDispatched = new boolean[1];
        final int[] latestVideoWidth = new int[1];
        final int[] latestVideoHeight = new int[1];
        final boolean[] liveSuccessRecorded = new boolean[1];
        final Runnable launchPlayerInit =
                () -> {
                    if (initDispatched[0]
                            || ticket != a.generation
                            || sessionId != a.playbackSessionId) return;
                    initDispatched[0] = true;
                    final boolean foregroundVod =
                            a.foreground
                                    && a.isTvDevice()
                                    && !"live".equals(s.key)
                                    && !ep.media.optBoolean("live");
                    com.poixtig.kino.media.KinoPlaybackSession.launchInit(
                            sessionId,
                            () -> {
                                MoviePlayer candidate = null;
                                final boolean[] mpvBusyFallback = new boolean[1];
                                final MpvPlayer.CancelCheck mpvCancelled =
                                        () ->
                                                ticket != a.generation
                                                        || sessionId != a.playbackSessionId
                                                        || a.isFinishing();
                                try {
                                    if (mpvCancelled.isCancelled()) return;
                                    Map<String, String> mediaHeaders =
                                            Cms.inheritedHeaders(s.api, ep.url, s.headers);
                                    Cms.mergeHeaders(mediaHeaders, ep.headers);
                                    int engPref = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
                                    JSONObject drmObj = ep.media.optJSONObject("drm");
                                    String drmScheme =
                                            drmObj == null
                                                    ? ep.media.optString("drmScheme", "")
                                                    : drmObj.optString(
                                                            "scheme", drmObj.optString("type", ""));
                                    boolean is64BitProc =
                                            android.os.Build.VERSION.SDK_INT >= 23
                                                    && android.os.Process.is64Bit();
                                    boolean isoFound =
                                            !ep.media.optBoolean("live")
                                                    && (ep.media.optBoolean("_detectedIso")
                                                            || BlurayIsoProxy.isIsoSource(
                                                                    Uri.parse(ep.url == null ? "" : ep.url),
                                                                    ep.name,
                                                                    ep.media.optString("fileName", ""),
                                                                    MediaOptions.mime(ep.media)));
                                    boolean exoToMpvFallback =
                                            ep.media.optBoolean("_exoToMpvFallback");
                                    // On 32-bit TVs, probe extensionless netdisk links before handing them to
                                    // libmpv so raw 70+ GiB Blu-ray ISOs never trigger a 440 MB RSS SIGABRT.
                                    if (!isoFound
                                            && !is64BitProc
                                            && !ep.media.optBoolean("live")
                                            && (engPref == 3 || exoToMpvFallback)
                                            && ep.url != null
                                            && !ep.url.isEmpty()) {
                                        String uLow = ep.url.toLowerCase(java.util.Locale.ROOT);
                                        boolean hasKnownVideoExt =
                                                uLow.contains(".mp4")
                                                        || uLow.contains(".mkv")
                                                        || uLow.contains(".m3u8")
                                                        || uLow.contains(".mpd")
                                                        || uLow.contains(".flv")
                                                        || uLow.contains(".ts")
                                                        || uLow.contains(".avi")
                                                        || uLow.contains(".mov")
                                                        || uLow.contains(".webm");
                                        if (!hasKnownVideoExt
                                                && com.poixtig.kino.media.KinoIsoEngine
                                                        .probeIsIsoMagic(
                                                                Uri.parse(ep.url), mediaHeaders)) {
                                            isoFound = true;
                                            try {
                                                ep.media.put("_detectedIso", true);
                                            } catch (Exception ignored) {
                                            }
                                            AppLog.i(
                                                    "Playback",
                                                    "Pre-engine magic probe detected ISO; routing to 32-bit safe Media3");
                                        }
                                    }
                                    final boolean isIsoMedia = isoFound;
                                    boolean isoPreferMpv = isIsoMedia && is64BitProc && engPref != 1;
                                    // Hard 32-bit guard: never send Blu-ray/DVD ISOs to libmpv on armeabi-v7a
                                    // (libmpv demuxing 70+ GiB ISO hits ~442 MB RSS SIGABRT in PLAYER_OPENING).
                                    boolean blockMpvFor32BitIso =
                                            isIsoMedia
                                                    && !is64BitProc
                                                    && !ep.media.optBoolean("_isoMpvFallback");
                                    boolean useMpv =
                                            !blockMpvFor32BitIso
                                                    && !ep.media.optBoolean("_systemFallback")
                                                    && !useDecoderFallback
                                                    && !ep.media.optBoolean("_mpvFallback")
                                                    && drmScheme.isEmpty()
                                                    && (engPref == 3 || exoToMpvFallback || isoPreferMpv)
                                                    && MpvPlayer.isAvailable();
                                    AppLog.i(
                                            "Playback",
                                            "Engine="
                                                    + (useMpv
                                                            ? (exoToMpvFallback
                                                                    ? "MPV(Exo回退)"
                                                                    : (isoPreferMpv
                                                                            ? "MPV(ISO首选)"
                                                                            : "MPV"))
                                                            : engPref == 1
                                                                    ? "System"
                                                                    : engPref == 2
                                                                            ? "Ijk/Exo"
                                                                            : (isIsoMedia
                                                                                    ? "Exo(ISO回退)"
                                                                                    : "Exo"))
                                                    + " iso="
                                                    + isIsoMedia
                                                    + " live="
                                                    + ep.media.optBoolean("live")
                                                    + " abi="
                                                    + (is64BitProc ? "64" : "32"));
                                    boolean preferIjk =
                                            engPref == 2
                                                    || (engPref == 0
                                                            && ep.media.optInt("playerType", 0)
                                                                    == 2);
                                    if (!ep.media.optBoolean("_systemErrorFallback")
                                            && !systemContainerUnsupported
                                            && (ep.media.optBoolean("_systemFallback")
                                                    || engPref == 1)) {
                                        candidate = new SystemPlayer(a);
                                    } else if (useMpv) {
                                        try {
                                            candidate =
                                                    MpvPlayer.createWithBudget(
                                                            a,
                                                            MpvPlayer
                                                                    .DEFAULT_DESTROY_WAIT_BUDGET_MS,
                                                            mpvCancelled);
                                        } catch (InterruptedException cancelled) {
                                            Thread.currentThread().interrupt();
                                            return;
                                        } catch (MpvPlayer.MpvBusyTimeoutException busyTimeout) {
                                            AppLog.w(
                                                    "PlaybackController",
                                                    "MPV destroy timed out, single fallback to"
                                                            + " Media3",
                                                    busyTimeout);
                                            try {
                                                ep.media.put("_mpvFallback", true);
                                            } catch (Exception ignored) {
                                            }
                                            mpvBusyFallback[0] = true;
                                            candidate = new MoviePlayer(a);
                                        } catch (Throwable mpvInitErr) {
                                            AppLog.w(
                                                    "PlaybackController",
                                                    "MPV init failed, falling back to Media3",
                                                    mpvInitErr);
                                            try {
                                                ep.media.put("_mpvFallback", true);
                                            } catch (Exception ignored) {
                                            }
                                            candidate = new MoviePlayer(a);
                                        }
                                    } else if (useDecoderFallback) {
                                        candidate =
                                                new MoviePlayer(
                                                        a,
                                                        ep.media.optInt("_fallbackMode", 2),
                                                        preferIjk);
                                    } else if (preferIjk) {
                                        candidate = MoviePlayer.createIjk(a);
                                    } else {
                                        if (foregroundVod)
                                            TvPlatformCodecList.onForegroundVodSelected(a);
                                        candidate = new MoviePlayer(a);
                                    }
                                    if (mpvCancelled.isCancelled()) {
                                        safeReleasePlayer(candidate);
                                        return;
                                    }
                                    String rawPlayUrl =
                                            Cms.isHttp(ep.url) ? Cms.normalizeHttp(ep.url) : ep.url;
                                    String playUrl = rawPlayUrl;
                                    boolean isLiveStream = ep.media.optBoolean("live");
                                    String declaredMime = MediaOptions.mime(ep.media);
                                    // Negotiated Emby URLs already carry server session and range semantics.
                                    boolean proxyVod = !isLiveStream && embySession == null;
                                    if (proxyVod
                                            && a.prefs.getBoolean(Prefs.HLS_PROXY_ENABLED, true)
                                            && HlsStreamProxy.looksLikeHls(
                                                    rawPlayUrl, declaredMime)) {
                                        try {
                                            SourceController.ensureProxy(a, a.config);
                                            playUrl =
                                                    HlsStreamProxy.register(
                                                            rawPlayUrl,
                                                            mediaHeaders,
                                                            a.prefs.getBoolean(
                                                                    Prefs.HLS_AD_STRIP, true));
                                        } catch (Exception proxyErr) {
                                            AppLog.w(
                                                    "PlaybackController",
                                                    "HLS proxy fallback to direct URL",
                                                    proxyErr);
                                        }
                                    } else if (proxyVod) {
                                        int cacheMb = a.prefs.getInt(Prefs.MEDIA_CACHE_MB, 256);
                                        String cacheTargetUrl = rawPlayUrl;
                                        Map<String, String> cacheTargetHeaders = mediaHeaders;
                                        String cacheFallbackUrl = null;
                                        Map<String, String> cacheFallbackHeaders = null;
                                        if (cacheMb > 0 || isIsoMedia) {
                                            com.poixtig.kino.media.NetdiskRangeReadAhead
                                                            .UnwrappedKaiser
                                                    unwrapped =
                                                            com.poixtig.kino.media
                                                                    .NetdiskRangeReadAhead
                                                                    .unwrapKaiserUrl(rawPlayUrl);
                                            if (unwrapped != null) {
                                                boolean isUcProvider =
                                                        unwrapped.getProvider()
                                                                == com.poixtig.kino.media
                                                                        .NetdiskRangeReadAhead
                                                                        .KaiserProvider.UC;
                                                Map<String, String> probeHeaders =
                                                        new java.util.LinkedHashMap<>(mediaHeaders);
                                                boolean hasCookie = false;
                                                boolean hasUa = false;
                                                boolean hasQuarkUa = false;
                                                boolean hasReferer = false;
                                                String uaKey = null;
                                                for (String hk : probeHeaders.keySet()) {
                                                    String hv = probeHeaders.get(hk);
                                                    if (hv == null || hv.trim().isEmpty()) continue;
                                                    if ("cookie".equalsIgnoreCase(hk)) {
                                                        hasCookie = true;
                                                    } else if ("user-agent".equalsIgnoreCase(hk)) {
                                                        hasUa = true;
                                                        uaKey = hk;
                                                        if (hv.toLowerCase(java.util.Locale.ROOT)
                                                                .contains("quark-cloud-drive")) {
                                                            hasQuarkUa = true;
                                                        }
                                                    } else if ("referer".equalsIgnoreCase(hk)) {
                                                        hasReferer = true;
                                                    }
                                                }
                                                if (isUcProvider) {
                                                    if (!hasUa) {
                                                        probeHeaders.put(
                                                                "User-Agent", TvUcTvOpenApi.TV_UA);
                                                    }
                                                    if (!hasReferer) {
                                                        probeHeaders.put(
                                                                "Referer", "https://drive.uc.cn/");
                                                    }
                                                    if (!hasCookie) {
                                                        String ucCookie =
                                                                NetdiskCookieSync
                                                                        .readVaultCredential(
                                                                                a, "uc");
                                                        if (ucCookie != null
                                                                && !ucCookie.trim().isEmpty()) {
                                                            probeHeaders.put(
                                                                    "Cookie", ucCookie.trim());
                                                        }
                                                    }
                                                } else {
                                                    if (!hasQuarkUa) {
                                                        if (uaKey != null) {
                                                            probeHeaders.remove(uaKey);
                                                        }
                                                        probeHeaders.put(
                                                                "User-Agent",
                                                                com.poixtig.kino.media
                                                                        .NetdiskRangeReadAhead
                                                                        .QUARK_DEFAULT_UA);
                                                    }
                                                    if (!hasReferer) {
                                                        probeHeaders.put(
                                                                "Referer", "https://pan.quark.cn/");
                                                    }
                                                    if (!hasCookie) {
                                                        String quarkCookie =
                                                                NetdiskCookieSync
                                                                        .readVaultCredential(
                                                                                a, "quark");
                                                        if (quarkCookie != null
                                                                && !quarkCookie.trim().isEmpty()) {
                                                            probeHeaders.put(
                                                                    "Cookie", quarkCookie.trim());
                                                        }
                                                    }
                                                }
                                                boolean isQuarkSvip =
                                                        !isUcProvider
                                                                && com.poixtig.kino.media
                                                                        .NetdiskRangeReadAhead
                                                                        .isQuarkHighSpeedToken(
                                                                                unwrapped.getUrl());
                                                boolean fastUnwrap = !isIsoMedia && isQuarkSvip;
                                                if (fastUnwrap
                                                        || com.poixtig.kino.media
                                                                .NetdiskRangeReadAhead
                                                                .probeDirectNetdiskUrl(
                                                                        unwrapped.getUrl(),
                                                                        probeHeaders,
                                                                        unwrapped.getProvider())) {
                                                    cacheTargetUrl = unwrapped.getUrl();
                                                    cacheTargetHeaders = probeHeaders;
                                                    if (fastUnwrap) {
                                                        cacheFallbackUrl = rawPlayUrl;
                                                        cacheFallbackHeaders = mediaHeaders;
                                                    }
                                                    if (isIsoMedia) {
                                                        playUrl = unwrapped.getUrl();
                                                        mediaHeaders = probeHeaders;
                                                    }
                                                    AppLog.i(
                                                            "PlaybackRoute",
                                                            "Unwrapped "
                                                                    + (isUcProvider ? "UC" : "Quark")
                                                                    + (isIsoMedia ? " kaiser -> iso (svip=" : " kaiser -> kcache (svip=")
                                                                    + isQuarkSvip
                                                                    + (fastUnwrap ? ", fast)" : ")"));
                                                } else {
                                                    AppLog.i(
                                                            "PlaybackRoute",
                                                            (isUcProvider ? "UC" : "Quark")
                                                                    + " kaiser direct probe declined; keeping kaiser proxy");
                                                }
                                            } else if (com.poixtig.kino.media.NetdiskRangeReadAhead
                                                    .isLocalThreadProxyUrl(rawPlayUrl)) {
                                                String innerHost = "-";
                                                try {
                                                    android.net.Uri ku = android.net.Uri.parse(rawPlayUrl);
                                                    String inner = ku.getQueryParameter("url");
                                                    if (inner != null && !inner.isEmpty()) {
                                                        String h = android.net.Uri.parse(inner).getHost();
                                                        if (h != null && !h.isEmpty()) innerHost = h;
                                                    }
                                                } catch (Throwable ignored) {
                                                }
                                                AppLog.i(
                                                        "PlaybackRoute",
                                                        "kaiser unwrap skipped (unsupported host="
                                                                + innerHost
                                                                + "); keeping proxy");
                                            }
                                        }
                                        if (!isIsoMedia
                                                && cacheMb > 0
                                                && MediaDiskCache.isCacheableDirectUrl(
                                                        cacheTargetUrl, declaredMime)) {
                                            try {
                                                String rustUrl = null;
                                                if (a.prefs.getBoolean(
                                                        Prefs.RUST_STREAM_ENGINE, false)) {
                                                    rustUrl =
                                                            com.poixtig.kino.media
                                                                    .KinoRustStreamEngine.register(
                                                                            cacheTargetUrl,
                                                                            cacheTargetHeaders,
                                                                            cacheFallbackUrl,
                                                                            cacheFallbackHeaders,
                                                                            0L);
                                                }
                                                if (rustUrl != null && !rustUrl.isEmpty()) {
                                                    playUrl = rustUrl;
                                                } else {
                                                    SourceController.ensureProxy(a, a.config);
                                                    playUrl =
                                                            MediaDiskCache.getInstance(
                                                                            a.getCacheDir(),
                                                                            cacheMb)
                                                                    .register(
                                                                            cacheTargetUrl,
                                                                            cacheTargetHeaders,
                                                                            cacheFallbackUrl,
                                                                            cacheFallbackHeaders);
                                                }
                                            } catch (Exception cacheErr) {
                                                AppLog.w(
                                                        "PlaybackController",
                                                        "Disk cache proxy fallback to direct URL",
                                                        cacheErr);
                                            }
                                        }
                                    }
                                    candidate.configureDefaultAudio();
                                    final String resolvedPlayUrl = playUrl;
                                    candidate.setDataSource(a, Uri.parse(playUrl), mediaHeaders);
                                    try {
                                        if (ep.name != null
                                                && !ep.name.isEmpty()
                                                && ep.media
                                                        .optString("_episodeName", "")
                                                        .isEmpty()) {
                                            ep.media.put("_episodeName", ep.name);
                                        }
                                        if (a.activeLine != null
                                                && a.activeLine.name != null
                                                && !a.activeLine.name.isEmpty()
                                                && ep.media.optString("_lineName", "").isEmpty()) {
                                            ep.media.put("_lineName", a.activeLine.name);
                                        }
                                    } catch (Exception ignored) {
                                    }
                                    candidate.setOptions(ep.media);
                                    final MoviePlayer ready = candidate;
                                    final boolean notifiedMpvFallback = mpvBusyFallback[0];
                                    a.ui.post(
                                            () -> {
                                                if (ticket != a.generation
                                                        || sessionId != a.playbackSessionId
                                                        || a.isFinishing()) {
                                                    safeReleasePlayer(ready);
                                                    return;
                                                }
                                                if (useSystemBackend
                                                        && (activeSurface[0] == null
                                                                || !activeSurface[0].isValid())) {
                                                    initDispatched[0] = false;
                                                    safeReleasePlayer(ready);
                                                    return;
                                                }
                                                final PlaybackOutputState outputState =
                                                        new PlaybackOutputState(
                                                                sessionId,
                                                                ready instanceof MpvPlayer,
                                                                a.foreground);
                                                outputState.setIsoSource(isIsoMedia);
                                                a.player = ready;
                                                CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_OPENING);
                                                if (a.isTvDevice()) {
                                                    ready.setOnPlayIntentListener(
                                                            wantsPlayback -> {
                                                                if (a.player == ready
                                                                        && a.playbackSessionId
                                                                                == sessionId) {
                                                                    updatePlaybackScreenOn(
                                                                            a, wantsPlayback);
                                                                }
                                                            });
                                                }
                                                a.playbackOutputState = outputState;
                                                if (notifiedMpvFallback) {
                                                    a.toast("旧 MPV 释放较慢，本次已自动切换 Media3 续播");
                                                }
                                                try {
                                                    surface.setExternalNativeRenderer(
                                                            ready instanceof MpvPlayer);
                                                    if (activeSurface[0] != null
                                                            && activeSurface[0].isValid()) {
                                                        outputState.onSurfaceAttached(
                                                                System.identityHashCode(
                                                                        activeSurface[0]),
                                                                true,
                                                                SystemClock.elapsedRealtime());
                                                        ready.setSurface(activeSurface[0]);
                                                        if (surface.getWidth() > 0
                                                                && surface.getHeight() > 0) {
                                                            ready.setSurfaceSize(
                                                                    surface.getWidth(),
                                                                    surface.getHeight());
                                                        }
                                                    }
                                                    ready.bindSubtitles(
                                                            controls.subtitle,
                                                            text -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready) {
                                                                    controls.lastSubtitle =
                                                                            String.valueOf(text);
                                                                }
                                                            });
                                                    ready.setOnTextTracksChangedListener(
                                                            () -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready
                                                                        && a.playbackControls
                                                                                == controls) {
                                                                    controls
                                                                            .onPlayerTextTracksChanged();
                                                                }
                                                            });
                                                    ready.setOnAudioTracksChangedListener(
                                                            () -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready
                                                                        && a.playbackControls
                                                                                == controls) {
                                                                    controls
                                                                            .onPlayerAudioTracksChanged();
                                                                }
                                                            });
                                                    ready.setOnHdrChangedListener(
                                                            hdr -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready
                                                                        || a.isFinishing()) return;
                                                                boolean hdrSurface =
                                                                        hdr
                                                                                && surface
                                                                                        .usesSurfaceView();
                                                                surface.setHdrContent(hdr);
                                                                float trackFps = ready.getVideoFrameRate();
                                                                if (trackFps > 0f) {
                                                                    surface.setFrameRate(trackFps);
                                                                }
                                                                VideoOutput.setWindowHdrMode(
                                                                        a, hdrSurface);
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome
                                                                            .setHdrSurfaceActive(
                                                                                    hdrSurface);
                                                                }
                                                            });
                                                    ready.setOnBufferingListener(
                                                            (buf, pct) -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready
                                                                        || a.isFinishing()) return;
                                                                outputState.onBufferingChanged(
                                                                        buf,
                                                                        SystemClock
                                                                                .elapsedRealtime());
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome.setBuffering(
                                                                            buf, pct);
                                                                }
                                                            });
                                                    final java.util.concurrent.atomic.AtomicBoolean
                                                            vodStartupSettled =
                                                                    new java.util.concurrent.atomic
                                                                            .AtomicBoolean(false);
                                                    final java.util.concurrent.atomic.AtomicBoolean
                                                            vodTrackGraceUsed =
                                                                    new java.util.concurrent.atomic
                                                                            .AtomicBoolean(false);
                                                    final Runnable[] vodStartupTimeoutTask =
                                                            new Runnable[1];
                                                    ready.setOnVideoOutputListener(
                                                            new MoviePlayer
                                                                    .OnVideoOutputListener() {
                                                                @Override
                                                                public void onFileOpened(
                                                                        MoviePlayer mp) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    outputState.onFileOpened();
                                                                }

                                                                @Override
                                                                public void onVideoTrackPresence(
                                                                        MoviePlayer mp,
                                                                        boolean hasVideoTrack) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    outputState
                                                                            .onVideoTrackPresence(
                                                                                    hasVideoTrack,
                                                                                    SystemClock
                                                                                            .elapsedRealtime());
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                    maybeRecordLiveSuccess(
                                                                            a,
                                                                            s,
                                                                            ep,
                                                                            ready,
                                                                            outputState,
                                                                            latestVideoWidth[0],
                                                                            latestVideoHeight[0],
                                                                            liveSuccessRecorded);
                                                                }

                                                                @Override
                                                                public void onFirstFrameRendered(
                                                                        MoviePlayer mp,
                                                                        Surface renderedSurface,
                                                                        long firstFrameMs) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    vodStartupSettled.set(true);
                                                                    if (vodStartupTimeoutTask[0] != null) {
                                                                        a.ui.removeCallbacks(
                                                                                vodStartupTimeoutTask[0]);
                                                                    }
                                                                    if (a.playerChrome != null) a.playerChrome.quietStartup = false;
                                                                    TvWatchedEpisodeStill
                                                                            .afterFirstFrame(
                                                                                    a, s, v, ep,
                                                                                    surface, mp,
                                                                                    sessionId);
                                                                    int surfId =
                                                                            renderedSurface == null
                                                                                    ? 0
                                                                                    : System
                                                                                            .identityHashCode(
                                                                                                    renderedSurface);
                                                                    outputState
                                                                            .onFirstFrameRendered(
                                                                                    surfId,
                                                                                    firstFrameMs);
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                    maybeRecordLiveSuccess(
                                                                            a,
                                                                            s,
                                                                            ep,
                                                                            ready,
                                                                            outputState,
                                                                            latestVideoWidth[0],
                                                                            latestVideoHeight[0],
                                                                            liveSuccessRecorded);
                                                                }

                                                                @Override
                                                                public void
                                                                        onVideoDecoderStartupStalled(
                                                                                MoviePlayer mp) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.prepared
                                                                            || a.isFinishing()
                                                                            || "live".equals(s.key)
                                                                            || a.playerChrome
                                                                                    == null) return;
                                                                    a.playerChrome.setTerminalError(
                                                                            "硬件解码启动失败，切换软解后仍未出画。请切换解码或换线。");
                                                                    showControls(a, true);
                                                                }

                                                                @Override
                                                                public void
                                                                        onVideoOutputUnconfirmed(
                                                                                MoviePlayer mp,
                                                                                String reason) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    outputState
                                                                            .onVideoOutputUnconfirmed();
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                }

                                                                @Override
                                                                public void onVideoOutputConfigured(
                                                                        MoviePlayer mp,
                                                                        Surface surf,
                                                                        boolean configured) {
                                                                    if (ticket != a.generation
                                                                            || sessionId
                                                                                    != a.playbackSessionId
                                                                            || a.player != ready
                                                                            || a.isFinishing())
                                                                        return;
                                                                    int surfId =
                                                                            surf == null
                                                                                    ? 0
                                                                                    : System
                                                                                            .identityHashCode(
                                                                                                    surf);
                                                                    outputState.onMpvVoConfigured(
                                                                            surfId,
                                                                            configured,
                                                                            SystemClock
                                                                                    .elapsedRealtime());
                                                                    syncChromeLoadingForOutputState(
                                                                            a,
                                                                            ready,
                                                                            outputState,
                                                                            activeSurface[0]);
                                                                }
                                                            });
                                                    ready.setOnPreparedListener(
                                                            mp -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready
                                                                        || a.isFinishing()) return;
                                                                a.prepared = true;
                                                                vodStartupSettled.set(true);
                                                                if (vodStartupTimeoutTask[0] != null) {
                                                                    a.ui.removeCallbacks(
                                                                            vodStartupTimeoutTask[0]);
                                                                }
                                                                CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_PREPARED);
                                                                a.historyFallbackInFlight = false;
                                                                a.historyFallbackBookmark = null;
                                                                boolean hdr = mp.isHdrVideo();
                                                                boolean hdrSurface =
                                                                        hdr
                                                                                && surface
                                                                                        .usesSurfaceView();
                                                                surface.setHdrContent(hdr);
                                                                surface.setFrameRate(mp.getVideoFrameRate());
                                                                VideoOutput.setWindowHdrMode(
                                                                        a, hdrSurface);
                                                                outputState.onForegroundChanged(
                                                                        a.foreground,
                                                                        SystemClock
                                                                                .elapsedRealtime());
                                                                outputState.onDecoderPrepared(
                                                                        SystemClock
                                                                                .elapsedRealtime(),
                                                                        a.foreground);
                                                                Boolean knownVideoTrack =
                                                                        mp.hasConfirmedVideoTrack();
                                                                if (knownVideoTrack != null) {
                                                                    outputState
                                                                            .onVideoTrackPresence(
                                                                                    knownVideoTrack
                                                                                            .booleanValue(),
                                                                                    SystemClock
                                                                                            .elapsedRealtime());
                                                                }
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome
                                                                            .setHdrSurfaceActive(
                                                                                    hdrSurface);
                                                                }
                                                                syncChromeLoadingForOutputState(
                                                                        a,
                                                                        ready,
                                                                        outputState,
                                                                        activeSurface[0]);
                                                                maybeRecordLiveSuccess(
                                                                        a,
                                                                        s,
                                                                        ep,
                                                                        ready,
                                                                        outputState,
                                                                        latestVideoWidth[0],
                                                                        latestVideoHeight[0],
                                                                        liveSuccessRecorded);
                                                                a.playing =
                                                                        a.foreground
                                                                                && playWhenPrepared;
                                                                try {
                                                                    if (a.playing) mp.start();
                                                                    else {
                                                                        mp.pause();
                                                                        updatePlaybackScreenOn(
                                                                                a, false);
                                                                    }
                                                                } catch (Exception startErr) {
                                                                    handleRecoverablePlaybackException(
                                                                            a,
                                                                            ticket,
                                                                            sessionId,
                                                                            ready,
                                                                            s,
                                                                            v,
                                                                            ep,
                                                                            "onPrepared.start",
                                                                            startErr);
                                                                    return;
                                                                }
                                                                controls.prepared();
                                                                if (!"live".equals(s.key)
                                                                        && a.foreground
                                                                        && !ep.media.optBoolean(
                                                                                "_dvColorWarned")) {
                                                                    String dvEpName =
                                                                            ep.media.optString(
                                                                                    "_episodeName",
                                                                                    ep.name != null
                                                                                            ? ep.name
                                                                                            : "");
                                                                    String dvLineName =
                                                                            ep.media.optString(
                                                                                    "_lineName",
                                                                                    a.activeLine
                                                                                                            != null
                                                                                                    && a.activeLine
                                                                                                                    .name
                                                                                                            != null
                                                                                            ? a.activeLine
                                                                                                    .name
                                                                                            : "");
                                                                    if (MoviePlayer
                                                                            .looksLikeTranscodedDolbyVisionColorRisk(
                                                                                    dvEpName,
                                                                                    dvLineName,
                                                                                    mp
                                                                                            .activeVideoMimeType())) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_dvColorWarned",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.toast(
                                                                                "纯杜比视界片源经转码易偏色，建议选"
                                                                                        + " HDR10 / SDR"
                                                                                        + " / DV+HDR"
                                                                                        + " 片源");
                                                                    }
                                                                }
                                                                savePlaybackHistoryOnPrepared(a);
                                                                a.playStatus.setText(
                                                                        a.playing
                                                                                ? ("live"
                                                                                                .equals(
                                                                                                        s.key)
                                                                                        ? (a
                                                                                                        .isTvDevice()
                                                                                                ? "正在直播 ·"
                                                                                                        + " 上下换台"
                                                                                                        + " · 菜单键工具条"
                                                                                                : "正在直播 ·"
                                                                                                        + " 单击显示选台工具栏")
                                                                                        : (a
                                                                                                        .isTvDevice()
                                                                                                ? "正在播放 ·"
                                                                                                        + " 确认暂停"
                                                                                                        + " · 上下键显示工具条"
                                                                                                : "正在播放 ·"
                                                                                                        + " 双击暂停"
                                                                                                        + " · 左右滑快进"
                                                                                                        + " · 上下滑调亮度音量"))
                                                                                : (a.isTvDevice()
                                                                                        ? "已暂停 ·"
                                                                                                + " 按确认继续"
                                                                                        : "已暂停 ·"
                                                                                                + " 双击继续"));
                                                                clock(
                                                                        a,
                                                                        ticket,
                                                                        sessionId,
                                                                        surface,
                                                                        activeSurface,
                                                                        s,
                                                                        v,
                                                                        ep);
                                                                if (a.changingMiniEpisode) {
                                                                    a.changingMiniEpisode = false;
                                                                    minimizePlayback(a);
                                                                } else if (a.playing) {
                                                                    if (a.playerLocked) {
                                                                        showControls(a, false);
                                                                    } else if ("live"
                                                                            .equals(s.key)) {
                                                                        showControls(a, false);
                                                                        a.toast(
                                                                                "频道 "
                                                                                        + (a.liveSession
                                                                                                        == null
                                                                                                ? ""
                                                                                                : (a.liveSession
                                                                                                                        .index
                                                                                                                + 1)
                                                                                                        + " · ")
                                                                                        + v.title);
                                                                    } else scheduleHide(a);
                                                                }
                                                            });
                                                    ready.setOnVideoSizeChangedListener(
                                                            (mp, w, h) -> {
                                                                if (ticket == a.generation
                                                                        && sessionId
                                                                                == a.playbackSessionId
                                                                        && a.player == ready) {
                                                                    latestVideoWidth[0] = w;
                                                                    latestVideoHeight[0] = h;
                                                                    if (w > 0 && h > 0) {
                                                                        outputState
                                                                                .onVideoTrackPresence(
                                                                                        true,
                                                                                        SystemClock
                                                                                                .elapsedRealtime());
                                                                    }
                                                                    if (w > 0
                                                                            && h > 0
                                                                            && mp.isHdrVideo()) {
                                                                        boolean hdrSurface =
                                                                                surface
                                                                                        .usesSurfaceView();
                                                                        surface.setHdrContent(true);
                                                                        VideoOutput
                                                                                .setWindowHdrMode(
                                                                                        a,
                                                                                        hdrSurface);
                                                                        if (a.playerChrome
                                                                                != null) {
                                                                            a.playerChrome
                                                                                    .setHdrSurfaceActive(
                                                                                            hdrSurface);
                                                                        }
                                                                    }
                                                                    controls.resize(w, h);
                                                                    maybeRecordLiveSuccess(
                                                                            a,
                                                                            s,
                                                                            ep,
                                                                            ready,
                                                                            outputState,
                                                                            w,
                                                                            h,
                                                                            liveSuccessRecorded);
                                                                }
                                                            });
                                                    ready.setOnCompletionListener(
                                                            mp -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready)
                                                                    return;
                                                                outputState.onCompleted();
                                                                updatePlaybackScreenOn(a, false);
                                                                if (a.markerHost != null)
                                                                    a.markerHost.abort();
                                                                int curPos =
                                                                        ready.getCurrentPosition();
                                                                int curDur = ready.getDuration();
                                                                if (curDur <= 0
                                                                        && a.playingBookmark != null
                                                                        && a.playingBookmark
                                                                                        .duration
                                                                                > 0) {
                                                                    curDur =
                                                                            a.playingBookmark
                                                                                    .duration;
                                                                }
                                                                int eofRetries =
                                                                        Math.max(
                                                                                ep.media.optInt(
                                                                                        "_eofReconnectCount",
                                                                                        0),
                                                                                a.activeEpisode
                                                                                                        != null
                                                                                                && a.activeEpisode
                                                                                                                .media
                                                                                                        != null
                                                                                        ? a
                                                                                                .activeEpisode
                                                                                                .media
                                                                                                .optInt(
                                                                                                        "_eofReconnectCount",
                                                                                                        0)
                                                                                        : 0);
                                                                if (MoviePlayer
                                                                                .isPrematureProgressiveEnd(
                                                                                        "live"
                                                                                                .equals(
                                                                                                        s.key),
                                                                                        curPos,
                                                                                        curDur)
                                                                        && eofRetries < 3
                                                                        && a.activeLine != null
                                                                        && a.activeEpisode
                                                                                != null) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_eofReconnectCount",
                                                                                eofRetries + 1);
                                                                        if (a.activeEpisode.media
                                                                                != null) {
                                                                            a.activeEpisode.media
                                                                                    .put(
                                                                                            "_eofReconnectCount",
                                                                                            eofRetries
                                                                                                    + 1);
                                                                        }
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = curPos;
                                                                    a.toast("网络波动，正在断点续连…");
                                                                    a.playStatus.setText(
                                                                            "网络中断，正在断点续连…");
                                                                    final Cms.Line retryLine =
                                                                            a.activeLine;
                                                                    final Cms.Episode retryEp =
                                                                            a.activeEpisode;
                                                                    a.ui.postDelayed(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId
                                                                                        && !a
                                                                                                .isFinishing()) {
                                                                                    resolveWithinPlayRequest(
                                                                                            a, s, v,
                                                                                            retryLine,
                                                                                            retryEp);
                                                                                }
                                                                            },
                                                                            450L);
                                                                    return;
                                                                }
                                                                if (a.playingBookmark != null) {
                                                                    if (curDur > 0) {
                                                                        a.playingBookmark.duration =
                                                                                curDur;
                                                                        a.playingBookmark.position =
                                                                                Math.max(
                                                                                        a.playingBookmark
                                                                                                .position,
                                                                                        curDur);
                                                                    } else if (a.playingBookmark
                                                                                    .position
                                                                            <= 0) {
                                                                        a.playingBookmark.position =
                                                                                1000;
                                                                    }
                                                                }
                                                                if (a.pendingHistoryMigration
                                                                                != null
                                                                        && a.pendingHistoryMigration
                                                                                .matchesSavedBookmark(
                                                                                        a.playingBookmark)) {
                                                                    tryCommitPendingHistoryMigration(
                                                                            a, true);
                                                                } else {
                                                                    savePlaybackHistory(a, true);
                                                                }
                                                                a.playing = false;
                                                                stopEmbySession(a);
                                                                a.playStatus.setText("播放结束");
                                                                controls.completed();
                                                            });
                                                    ready.setOnErrorListener(
                                                            (mp, what, extra) -> {
                                                                if (ticket != a.generation
                                                                        || sessionId
                                                                                != a.playbackSessionId
                                                                        || a.player != ready)
                                                                    return true;
                                                                if (a.markerHost != null)
                                                                    a.markerHost.abort();
                                                                int currentPos =
                                                                        mp.getCurrentPosition();
                                                                int preservedResumePos =
                                                                        currentPos > 0
                                                                                ? currentPos
                                                                                : Math.max(
                                                                                        0,
                                                                                        a.resumeAt);
                                                                int failedExtLoopPort =
                                                                        extractExternalLoopbackPort(
                                                                                ep.url);
                                                                if (failedExtLoopPort > 0
                                                                        && what >= 2000
                                                                        && what < 3000) {
                                                                    markLoopbackPortUnreachable(
                                                                            failedExtLoopPort);
                                                                    if (tryAdvanceQualityOrLiveStream(
                                                                            a, ticket, s, v, ep)) {
                                                                        return true;
                                                                    }
                                                                }
                                                                if (a.activeLine != null
                                                                        && a.activeEpisode != null
                                                                        && shouldFreshReResolveOriginalLine(
                                                                                s,
                                                                                a.activeLine,
                                                                                ep,
                                                                                a.prepared,
                                                                                currentPos,
                                                                                a.historyFallbackBookmark)
                                                                        && (a.activeEpisode.media
                                                                                        == null
                                                                                || !a.activeEpisode
                                                                                        .media
                                                                                        .optBoolean(
                                                                                                "_freshReResolve",
                                                                                                false))) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_freshReResolve",
                                                                                true);
                                                                        if (a.activeEpisode.media
                                                                                != null) {
                                                                            a.activeEpisode.media
                                                                                    .put(
                                                                                            "_freshReResolve",
                                                                                            true);
                                                                        }
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    triggerFreshOriginalLineReResolve(
                                                                            a,
                                                                            ticket,
                                                                            s,
                                                                            v,
                                                                            a.activeLine,
                                                                            a.activeEpisode,
                                                                            preservedResumePos);
                                                                    return true;
                                                                }
                                                                if (!"live".equals(s.key)
                                                                        && what >= 2000
                                                                        && what < 3000
                                                                        && currentPos > 0
                                                                        && a.activeLine != null
                                                                        && a.activeEpisode
                                                                                != null) {
                                                                    int ioRetries =
                                                                            Math.max(
                                                                                    ep.media.optInt(
                                                                                            "_ioReconnectCount",
                                                                                            0),
                                                                                    a.activeEpisode
                                                                                                            .media
                                                                                                    != null
                                                                                            ? a
                                                                                                    .activeEpisode
                                                                                                    .media
                                                                                                    .optInt(
                                                                                                            "_ioReconnectCount",
                                                                                                            0)
                                                                                            : 0);
                                                                    if (ioRetries < 2) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_ioReconnectCount",
                                                                                    ioRetries + 1);
                                                                            if (a.activeEpisode
                                                                                            .media
                                                                                    != null) {
                                                                                a.activeEpisode
                                                                                        .media.put(
                                                                                        "_ioReconnectCount",
                                                                                        ioRetries
                                                                                                + 1);
                                                                            }
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.toast(
                                                                                "连接波动，正在刷新播放链接并续播…");
                                                                        a.playStatus.setText(
                                                                                "连接波动，正在刷新播放链接…");
                                                                        final Cms.Line retryLine =
                                                                                a.activeLine;
                                                                        final Cms.Episode retryEp =
                                                                                a.activeEpisode;
                                                                        a.ui.postDelayed(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId
                                                                                            && !a
                                                                                                    .isFinishing()) {
                                                                                        resolveWithinPlayRequest(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                retryLine,
                                                                                                retryEp);
                                                                                    }
                                                                                },
                                                                                500L);
                                                                        return true;
                                                                    }
                                                                }
                                                                if (mp instanceof SystemPlayer
                                                                        && !ep.media.optBoolean(
                                                                                "_systemErrorFallback")) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_systemErrorFallback",
                                                                                true);
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = preservedResumePos;
                                                                    a.playStatus.setText(
                                                                            "系统播放器不支持该格式，正在切换内置解码内核…");
                                                                    a.ui.post(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId
                                                                                        && !a
                                                                                                .isFinishing()) {
                                                                                    playerPage(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            ep,
                                                                                            playWhenPrepared);
                                                                                }
                                                                            });
                                                                    return true;
                                                                }
                                                                if (mp instanceof MpvPlayer
                                                                        && !ep.media.optBoolean(
                                                                                "_mpvFallback")) {
                                                                    try {
                                                                        ep.media.put(
                                                                                "_mpvFallback",
                                                                                true);
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = preservedResumePos;
                                                                    a.playStatus.setText(
                                                                            "MPV 播放异常，正在切换 Media3"
                                                                                    + " 内核…");
                                                                    a.ui.post(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId)
                                                                                    playerPage(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            ep,
                                                                                            playWhenPrepared);
                                                                            });
                                                                    return true;
                                                                }
                                                                boolean is64BitForIsoFallback =
                                                                        android.os.Build.VERSION.SDK_INT >= 23
                                                                                && android.os.Process.is64Bit();
                                                                boolean isoExoFallbackEligible =
                                                                        is64BitForIsoFallback
                                                                                && !(mp instanceof MpvPlayer)
                                                                                && !(mp instanceof SystemPlayer)
                                                                                && MpvPlayer.isAvailable()
                                                                                && !ep.media.optBoolean("_exoToMpvFallback")
                                                                                && !ep.media.optBoolean("_mpvFallback")
                                                                                && (PlaybackFailure.isContainerOrDecoderFatal(what)
                                                                                        || (BlurayIsoProxy.isIsoSource(
                                                                                                        Uri.parse(ep.url == null ? "" : ep.url),
                                                                                                        ep.name,
                                                                                                        ep.media.optString("fileName", ""),
                                                                                                        MediaOptions.mime(ep.media))
                                                                                                && what == androidx.media3.common.PlaybackException.ERROR_CODE_UNSPECIFIED));
                                                                if (isoExoFallbackEligible
                                                                        && BlurayIsoProxy.isIsoSource(
                                                                                Uri.parse(ep.url == null ? "" : ep.url),
                                                                                ep.name,
                                                                                ep.media.optString("fileName", ""),
                                                                                MediaOptions.mime(ep.media))) {
                                                                    try {
                                                                        ep.media.put("_exoToMpvFallback", true);
                                                                    } catch (Exception ignored) {
                                                                    }
                                                                    a.resumeAt = preservedResumePos;
                                                                    a.playStatus.setText("Media3 蓝光解码异常，正在自动切换 MPV 内核续播…");
                                                                    AppLog.w(
                                                                            "Playback",
                                                                            "ExoPlayer ISO fatal error (code="
                                                                                    + what
                                                                                    + "), falling back to MPV");
                                                                    a.ui.post(
                                                                            () -> {
                                                                                if (ticket == a.generation
                                                                                        && sessionId == a.playbackSessionId
                                                                                        && !a.isFinishing()) {
                                                                                    playerPage(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            ep,
                                                                                            playWhenPrepared);
                                                                                }
                                                                            });
                                                                    return true;
                                                                }
                                                                if (PlaybackFailure.decoderFallback(
                                                                                what)
                                                                        && a.prefs.getInt(
                                                                                        Prefs
                                                                                                .DECODER_MODE,
                                                                                        0)
                                                                                == 0) {
                                                                    if (currentPos >= 5000
                                                                            && !ep.media.optBoolean(
                                                                                    "_hwRetry")
                                                                            && !ep.media.optBoolean(
                                                                                    "_softwareFallback")
                                                                            && !ep.media.optBoolean(
                                                                                    "_systemFallback")
                                                                            && !mp
                                                                                    .isUnsupportedDolbyVisionProfile5()) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_hwRetry",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt = currentPos;
                                                                        a.playStatus.setText(
                                                                                "解码器波动，正在重新初始化硬件解码…");
                                                                        a.ui.postDelayed(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId
                                                                                            && !a
                                                                                                    .isFinishing()) {
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                    }
                                                                                },
                                                                                250L);
                                                                        return true;
                                                                    }
                                                                    if (!ep.media.optBoolean(
                                                                                    "_softwareFallback")
                                                                            && !mp
                                                                                    .isUnsupportedDolbyVisionProfile5()) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_softwareFallback",
                                                                                    true);
                                                                            ep.media.put(
                                                                                    "_fallbackMode",
                                                                                    mp
                                                                                            .softFallbackMode());
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.playStatus.setText(
                                                                                "正在尝试内置软解码…");
                                                                        a.ui.post(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId)
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                });
                                                                        return true;
                                                                    }
                                                                    if (!ep.media.optBoolean(
                                                                                    "_systemFallback")
                                                                            && a.prefs.getInt(
                                                                                            Prefs
                                                                                                    .PLAYER_ENGINE,
                                                                                            0)
                                                                                    != 1) {
                                                                        try {
                                                                            ep.media.put(
                                                                                    "_systemFallback",
                                                                                    true);
                                                                        } catch (
                                                                                Exception ignored) {
                                                                        }
                                                                        a.resumeAt =
                                                                                preservedResumePos;
                                                                        a.playStatus.setText(
                                                                                "正在切换至系统硬件播放器…");
                                                                        a.ui.post(
                                                                                () -> {
                                                                                    if (ticket
                                                                                                    == a.generation
                                                                                            && sessionId
                                                                                                    == a.playbackSessionId)
                                                                                        playerPage(
                                                                                                a,
                                                                                                s,
                                                                                                v,
                                                                                                ep,
                                                                                                playWhenPrepared);
                                                                                });
                                                                        return true;
                                                                    }
                                                                }
                                                                if (tryAdvanceQualityOrLiveStream(
                                                                        a, ticket, s, v, ep)) {
                                                                    return true;
                                                                }
                                                                FreshOriginalTarget next =
                                                                        nextLineAfterPlaybackFailure(
                                                                                s,
                                                                                v,
                                                                                a.activeLine,
                                                                                a.activeEpisode,
                                                                                ep);
                                                                if (next != null) {
                                                                    a.resumeAt = preservedResumePos;
                                                                    String cleanNextName =
                                                                            TvSeriesScraper.cleanLineDisplayName(
                                                                                    next.line.name);
                                                                    String switchMsg =
                                                                            "主线路异常，已静默切换至 "
                                                                                    + (cleanNextName.isEmpty()
                                                                                            ? next.line.name
                                                                                            : cleanNextName)
                                                                                    + "…";
                                                                    com.poixtig.kino.media.KinoPlaybackStageTracker.setStage(switchMsg);
                                                                    a.playStatus.setText(switchMsg);
                                                                    a.ui.post(
                                                                            () -> {
                                                                                if (ticket
                                                                                                == a.generation
                                                                                        && sessionId
                                                                                                == a.playbackSessionId) {
                                                                                    rememberEpisodeOnBackStack(
                                                                                            a,
                                                                                            next.line,
                                                                                            next.episode);
                                                                                    resolveWithinPlayRequest(
                                                                                            a,
                                                                                            s,
                                                                                            v,
                                                                                            next.line,
                                                                                            next.episode);
                                                                                }
                                                                            });
                                                                    return true;
                                                                }
                                                                if (tryHistoryCrossSourceFailover(
                                                                        a,
                                                                        s,
                                                                        v,
                                                                        Math.max(
                                                                                0,
                                                                                mp
                                                                                        .getCurrentPosition()),
                                                                        "原片源播放失败")) {
                                                                    return true;
                                                                }
                                                                stopEmbySession(a);
                                                                clearPendingHistoryMigration(a);
                                                                a.prepared = false;
                                                                a.playing = false;
                                                                updatePlaybackScreenOn(a, false);
                                                                String failMsg =
                                                                        mp.getFailureMessage(what)
                                                                                + "（"
                                                                                + what
                                                                                + "）";
                                                                if (a.playerChrome != null) {
                                                                    a.playerChrome.setTerminalError(
                                                                            failMsg);
                                                                } else if (a.playStatus != null) {
                                                                    a.playStatus.setText(failMsg);
                                                                }
                                                                showControls(a, true);
                                                                return true;
                                                            });
                                                    String stageHeadline =
                                                            "live".equals(s.key)
                                                                    ? "正在缓冲直播画面…"
                                                                    : (BlurayIsoProxy.isIsoSource(
                                                                                    Uri.parse(
                                                                                            ep.url == null
                                                                                                    ? ""
                                                                                                    : ep.url),
                                                                                    ep.name,
                                                                                    ep.media.optString("fileName", ""),
                                                                                    ep.media.optString("format", ""))
                                                                            ? "正在挂载原盘 · 准备首帧…"
                                                                            : "正在连接媒体流 · 准备画面…");
                                                    a.playStatus.setText(stageHeadline);
                                                    if (a.playerChrome != null) {
                                                        a.playerChrome.setLoadingStatus(stageHeadline, null);
                                                    }
                                                    if (ready.getClass() == MoviePlayer.class) {
                                                        ready.setSpeed(controls.effectivePlaybackSpeed());
                                                    }
                                                    ready.prepareForForegroundVod(
                                                            playWhenPrepared
                                                                    && a.foreground
                                                                    && !a.isLive()
                                                                    && !a.isCast()
                                                                    && controls
                                                                            .startsFromBeginning());
                                                    if ("live".equals(s.key)) {
                                                        JSONArray liveQs =
                                                                ep.media.optJSONArray("qualities");
                                                        int curQIdx =
                                                                ep.media.optInt("_qualityIdx", 0);
                                                        if (liveQs != null
                                                                && curQIdx + 1 < liveQs.length()) {
                                                            a.ui.postDelayed(
                                                                    () -> {
                                                                        if (ticket == a.generation
                                                                                && sessionId
                                                                                        == a.playbackSessionId
                                                                                && !a.prepared
                                                                                && a.current != null
                                                                                && a.current
                                                                                        .player) {
                                                                            tryAdvanceQualityOrLiveStream(
                                                                                    a, ticket, s, v,
                                                                                    ep);
                                                                        }
                                                                    },
                                                                    7500L);
                                                        }
                                                    } else {
                                                        boolean isIsoVod =
                                                                BlurayIsoProxy.isIsoSource(
                                                                        Uri.parse(ep.url == null ? "" : ep.url),
                                                                        ep.name,
                                                                        ep.media.optString("fileName", ""),
                                                                        ep.media.optString("format", ""));
                                                        boolean alreadyTimedFallback =
                                                                LAST_VOD_TIMEOUT_FALLBACK_TICKET.get() == ticket;
                                                        long vodFallbackMs =
                                                                PlaybackFailure.vodStartupFallbackTimeoutMs(
                                                                        false,
                                                                        isIsoVod,
                                                                        s != null && s.isNetdiskSite(),
                                                                        alreadyTimedFallback);
                                                        if (vodFallbackMs > 0L) {
                                                            final String activeCacheUrl = resolvedPlayUrl;
                                                            final StartupWatchdog watchdog =
                                                                    new StartupWatchdog(
                                                                            android.os.SystemClock
                                                                                    .elapsedRealtime(),
                                                                            MediaDiskCache
                                                                                    .totalUpstreamBytes());
                                                            vodStartupTimeoutTask[0] =
                                                                    () -> {
                                                                        if (vodStartupSettled.get()
                                                                                || a.prepared
                                                                                || outputState.frameState
                                                                                        == PlaybackOutputState
                                                                                                .VideoFrameState
                                                                                                .FIRST_FRAME_RENDERED) {
                                                                            return;
                                                                        }
                                                                        if (ticket != a.generation
                                                                                || sessionId
                                                                                        != a.playbackSessionId
                                                                                || a.current == null
                                                                                || !a.current.player
                                                                                || (a.playerChrome != null
                                                                                        && a.playerChrome
                                                                                                .terminalError)) {
                                                                            return;
                                                                        }
                                                                        if (a.player != null
                                                                                && (a.player.isPlaying()
                                                                                        || a.player
                                                                                                        .getCurrentPosition()
                                                                                                > 0L)) {
                                                                            vodStartupSettled.set(true);
                                                                            return;
                                                                        }
                                                                        boolean trackConfirmed =
                                                                                a.player != null
                                                                                        && Boolean.TRUE.equals(
                                                                                                a.player
                                                                                                        .hasConfirmedVideoTrack());
                                                                        long liveSpeedBps =
                                                                                a.player != null
                                                                                        ? Math.max(
                                                                                                0L,
                                                                                                a.player
                                                                                                        .networkSpeedBytesPerSec())
                                                                                        : 0L;
                                                                        StartupWatchdog.Decision
                                                                                decision =
                                                                                        watchdog.tick(
                                                                                                android
                                                                                                        .os
                                                                                                        .SystemClock
                                                                                                        .elapsedRealtime(),
                                                                                                MediaDiskCache
                                                                                                        .totalUpstreamBytes(),
                                                                                                liveSpeedBps,
                                                                                                0L,
                                                                                                trackConfirmed);
                                                                        if (!decision.shouldFallback) {
                                                                            a.ui.postDelayed(
                                                                                    vodStartupTimeoutTask[0],
                                                                                    StartupWatchdog
                                                                                            .TICK_INTERVAL_MS);
                                                                            return;
                                                                        }
                                                                        if (trackConfirmed
                                                                                && vodTrackGraceUsed
                                                                                        .compareAndSet(
                                                                                                false,
                                                                                                true)) {
                                                                            AppLog.i(
                                                                                    "PlaybackController",
                                                                                    "VOD startup watchdog deferred +5s (video track confirmed)");
                                                                            a.ui.postDelayed(
                                                                                    vodStartupTimeoutTask[0],
                                                                                    5000L);
                                                                            return;
                                                                        }
                                                                        if (LAST_VOD_TIMEOUT_FALLBACK_TICKET
                                                                                        .getAndSet(ticket) != ticket) {
                                                                            MediaDiskCache dc =
                                                                                    MediaDiskCache
                                                                                            .currentInstance();
                                                                            com.poixtig.kino.media.KinoRustStreamEngine.cancelSessionByUrl(
                                                                                    activeCacheUrl);
                                                                            if (dc != null) {
                                                                                dc.cancelSessionByUrl(
                                                                                        activeCacheUrl);
                                                                            }
                                                                            FreshOriginalTarget nextVod =
                                                                                    nextLineAfterPlaybackFailure(
                                                                                            s,
                                                                                            v,
                                                                                            a.activeLine,
                                                                                            a.activeEpisode,
                                                                                            ep);
                                                                            if (nextVod != null) {
                                                                                String nextLabel =
                                                                                        TvSeriesScraper
                                                                                                .cleanLineDisplayName(
                                                                                                        nextVod.line.name);
                                                                                String msg =
                                                                                        decision.reason
                                                                                                + "，已切换至 "
                                                                                                + (nextLabel.isEmpty()
                                                                                                        ? nextVod.line.name
                                                                                                        : nextLabel)
                                                                                                + "…";
                                                                                AppLog.w(
                                                                                        "PlaybackController",
                                                                                        "VOD startup watchdog fallback ("
                                                                                                + decision.reason
                                                                                                + ") -> "
                                                                                                + nextVod.line.name);
                                                                                com.poixtig.kino.media.KinoPlaybackStageTracker
                                                                                        .setStage(msg);
                                                                                if (a.playStatus != null) {
                                                                                    a.playStatus.setText(msg);
                                                                                }
                                                                                rememberEpisodeOnBackStack(
                                                                                        a,
                                                                                        nextVod.line,
                                                                                        nextVod.episode);
                                                                                resolveWithinPlayRequest(
                                                                                        a,
                                                                                        s,
                                                                                        v,
                                                                                        nextVod.line,
                                                                                        nextVod.episode);
                                                                            }
                                                                        }
                                                                    };
                                                            a.ui.postDelayed(
                                                                    vodStartupTimeoutTask[0],
                                                                    StartupWatchdog
                                                                            .TICK_INTERVAL_MS);
                                                        }
                                                    }
                                                } catch (Exception attachErr) {
                                                    handleRecoverablePlaybackException(
                                                            a,
                                                            ticket,
                                                            sessionId,
                                                            ready,
                                                            s,
                                                            v,
                                                            ep,
                                                            "uiAttach",
                                                            attachErr);
                                                }
                                            });
                                } catch (Throwable ex) {
                                    AppLog.w("PlaybackController", "player init failed", ex);
                                    safeReleasePlayer(candidate);
                                    a.ui.post(
                                            () -> {
                                                if (ticket == a.generation
                                                        && sessionId == a.playbackSessionId) {
                                                    clearPendingHistoryMigration(a);
                                                    String failMsg = a.message(ex);
                                                    if (a.playerChrome != null) {
                                                        a.playerChrome.setTerminalError(failMsg);
                                                    } else if (a.playStatus != null) {
                                                        a.playStatus.setText(failMsg);
                                                    }
                                                    showControls(a, true);
                                                }
                                            });
                                }
                            });
                };
        surface.listen(
                new VideoOutput.Listener() {
                    public void available(Surface value) {
                        activeSurface[0] = value;
                        if (ticket != a.generation || sessionId != a.playbackSessionId) return;
                        if (a.playbackOutputState != null
                                && a.playbackOutputState.sessionId == sessionId) {
                            a.playbackOutputState.onSurfaceAttached(
                                    value == null ? 0 : System.identityHashCode(value),
                                    value != null && value.isValid(),
                                    SystemClock.elapsedRealtime());
                        }
                        if (a.player != null) {
                            final MoviePlayer currentPlayer = a.player;
                            try {
                                currentPlayer.setSurface(value);
                                if (surface.getWidth() > 0 && surface.getHeight() > 0) {
                                    currentPlayer.setSurfaceSize(
                                            surface.getWidth(), surface.getHeight());
                                }
                            } catch (Exception surfaceErr) {
                                handleRecoverablePlaybackException(
                                        a,
                                        ticket,
                                        sessionId,
                                        currentPlayer,
                                        s,
                                        v,
                                        ep,
                                        "surface.available",
                                        surfaceErr);
                            }
                            return;
                        }
                        launchPlayerInit.run();
                    }

                    public void resized(int width, int height) {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && a.player != null) {
                            final MoviePlayer currentPlayer = a.player;
                            try {
                                currentPlayer.setSurfaceSize(width, height);
                            } catch (Exception resizeErr) {
                                handleRecoverablePlaybackException(
                                        a,
                                        ticket,
                                        sessionId,
                                        currentPlayer,
                                        s,
                                        v,
                                        ep,
                                        "surface.resized",
                                        resizeErr);
                            }
                        }
                    }

                    public void destroyed() {
                        activeSurface[0] = null;
                        if (ticket != a.generation || sessionId != a.playbackSessionId) return;
                        if (a.playbackOutputState != null
                                && a.playbackOutputState.sessionId == sessionId) {
                            a.playbackOutputState.onSurfaceDestroyed(SystemClock.elapsedRealtime());
                        }
                        if (a.player != null) {
                            try {
                                a.player.setSurface(null);
                            } catch (Exception detachErr) {
                                AppLog.w(
                                        "PlaybackController",
                                        "surface.destroyed setSurface(null) failed",
                                        detachErr);
                            }
                        }
                    }
                });
        if (!useSystemBackend) {
            launchPlayerInit.run();
        }
        if (keepLocked) {
            a.playerLocked = true;
            a.controlsVisible = false;
            if (a.playbackControls != null) a.playbackControls.visible(false);
            if (a.playerOverlay != null) {
                a.playerOverlay.animate().cancel();
                a.playerOverlay.setAlpha(0f);
                a.playerOverlay.setVisibility(View.GONE);
            }
            if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
            setUnlockButtonVisible(a, false, false);
            a.root.requestFocus();
        } else if (quiet) {
            showControls(a, false);
        } else {
            a.playbackControls.timeline.requestFocus();
            if ("live".equals(s.key)) showControls(a, false);
        }
    }

    static void setPlayerLocked(MainActivity a, boolean locked) {
        if (a == null || a.isTvDevice() || a.playerLocked == locked) return;
        if (locked) {
            finishSeek(a, false);
            if (a.playbackControls != null) {
                a.playbackControls.sliderSeeking = false;
                a.playbackControls.touchSeeking = false;
                if (a.playbackControls.activeDialog != null) {
                    a.playbackControls.activeDialog.dismiss();
                    a.playbackControls.activeDialog = null;
                    a.playbackControls.dialogOpen = false;
                }
            }
            showControls(a, false);
            a.playerLocked = true;
            if (android.os.Build.VERSION.SDK_INT >= 18) {
                a.setRequestedOrientation(
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED);
            }
            setUnlockButtonVisible(a, true, true);
        } else {
            a.playerLocked = false;
            a.setRequestedOrientation(
                    a.isPortrait()
                            ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            setUnlockButtonVisible(a, false, false);
            showControls(a, true);
        }
    }

    static void setUnlockButtonVisible(MainActivity a, boolean visible, boolean autoHide) {
        if (a == null) return;
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
        }
        if (a.playerChrome != null && a.playerChrome.unlockPill != null) {
            View pill = a.playerChrome.unlockPill;
            pill.animate().cancel();
            pill.setAlpha(1f);
            pill.setVisibility(visible && a.playerLocked ? View.VISIBLE : View.GONE);
        }
        if (visible && autoHide && a.playerLocked) {
            a.hideLockButton =
                    () -> {
                        if (a.playerLocked) {
                            setUnlockButtonVisible(a, false, false);
                        }
                    };
            a.ui.postDelayed(a.hideLockButton, 3500L);
        }
    }

    static void toggleUnlockButton(MainActivity a) {
        if (a == null || !a.playerLocked) return;
        boolean currentlyVisible =
                a.playerChrome != null
                        && a.playerChrome.unlockPill != null
                        && a.playerChrome.unlockPill.getVisibility() == View.VISIBLE;
        setUnlockButtonVisible(a, !currentlyVisible, !currentlyVisible);
    }

    static void revealLockedHint(MainActivity a) {
        if (a == null || !a.playerLocked) return;
        setUnlockButtonVisible(a, true, true);
    }

    static void showControls(MainActivity a, boolean visible) {
        showControls(a, visible, false);
    }

    static void showControls(MainActivity a, boolean visible, boolean progressOnly) {
        if (!visible) finishSeek(a, false);
        if (visible && !progressOnly) {
            a.seekGestureSerial++;
            if (a.playerChrome != null) a.playerChrome.hideLightSeekCapsuleNow();
        }
        if (visible && a.playerChrome != null) a.playerChrome.cancelEpisodeHoldSwitch();
        if (a.miniMode && visible) return;
        if (a.playerLocked && visible) {
            setUnlockButtonVisible(a, true, true);
            return;
        }
        boolean changed = a.controlsVisible != visible;
        a.controlsVisible = visible;
        if (visible && a.playClock != null && a.player != null && a.prepared) {
            try {
                int rawPos = a.player.getCurrentPosition();
                int displayPos =
                        a.playbackControls != null
                                ? a.playbackControls.displayPosition(rawPos)
                                : rawPos;
                int dur = a.player.getDuration();
                if (dur <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
                    dur = a.playingBookmark.duration;
                }
                String clockText =
                        formatTime(displayPos)
                                + " / "
                                + (dur > 0 ? formatTime(dur) : (a.isLive() ? "直播" : "--:--"));
                if (!clockText.contentEquals(a.playClock.getText())) {
                    a.playClock.setText(clockText);
                }
            } catch (Exception ignored) {
            }
        }
        if (a.playerChrome != null) {
            a.playerChrome.setProgressOnlyMode(visible && progressOnly);
        }
        if (a.playbackControls != null) a.playbackControls.visible(visible);
        if (a.playerChrome != null) a.playerChrome.update();
        if (a.playerOverlay != null) {
            a.playerOverlay.animate().cancel();
            if (visible) {
                a.playerOverlay.setAlpha(1f);
                a.playerOverlay.setTranslationY(0f);
                a.playerOverlay.setVisibility(View.VISIBLE);
                if (changed && !a.reduced && !a.isTvDevice()) {
                    a.playerOverlay.setAlpha(0f);
                    a.playerOverlay.animate().alpha(1f).setDuration(150).start();
                }
            } else {
                if (a.reduced || a.isTvDevice()) {
                    a.playerOverlay.setAlpha(0f);
                    a.playerOverlay.setVisibility(View.GONE);
                } else {
                    long hideDur = 140;
                    UiCompat.startWithEndAction(
                            a.playerOverlay.animate().alpha(0f).setDuration(hideDur),
                            a.playerOverlay,
                            hideDur,
                            () -> {
                                if (!a.controlsVisible && a.playerOverlay != null)
                                    a.playerOverlay.setVisibility(View.GONE);
                            });
                }
                a.root.requestFocus();
            }
        }
        if (visible) {
            if (a.playerChrome != null && a.playerChrome.terminalError) {
                a.playerChrome.focusPrimaryErrorAction();
            } else if (changed && a.playbackControls != null) {
                a.playbackControls.timeline.requestFocus();
            }
            scheduleHide(a);
        } else if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
    }

    static void scheduleHide(MainActivity a) {
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        a.hideControls =
                () -> {
                    if (a.prepared
                            && a.playing
                            && (a.playbackOutputState == null
                                    || !a.playbackOutputState.reportedStalled)
                            && (a.playerChrome == null || !a.playerChrome.terminalError)
                            && (a.playbackControls == null || !a.playbackControls.dialogOpen))
                        showControls(a, false);
                };
        a.ui.postDelayed(a.hideControls, 5000);
    }

    static final String STALLED_NO_PICTURE_MESSAGE = "检测到视频流未正常出画，请切换播放器内核或输出方式后重试";

    private static void safeReleasePlayer(MoviePlayer mp) {
        if (mp == null) return;
        try {
            mp.release();
        } catch (Exception ignored) {
        }
    }

    private static int safeCurrentPosition(MoviePlayer mp) {
        if (mp == null) return 0;
        try {
            return Math.max(0, mp.getCurrentPosition());
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static boolean safeIsPlaying(MoviePlayer mp) {
        if (mp == null) return false;
        try {
            return mp.isPlaying();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isMpvVoConfigured(MoviePlayer mp, Surface currentSurface) {
        if (!(mp instanceof MpvPlayer)) return false;
        MpvPlayer mpv = (MpvPlayer) mp;
        return currentSurface != null
                ? mpv.isVoConfiguredForSurface(currentSurface)
                : mpv.isVoConfigured();
    }

    /**
     * Pure-JVM production bridge from the 1Hz playback clock into {@link PlayerChrome.OverlayState}
     * so unit tests execute the exact same clock-to-overlay contract as Android runtime.
     */
    static PlaybackOutputState.WatchdogAction stepClockOutputOverlay(
            PlaybackOutputState outputState,
            PlayerChrome.OverlayState overlayState,
            long nowMs,
            boolean foreground,
            boolean mpvVoConfigured,
            boolean prepared) {
        outputState.onForegroundChanged(foreground, nowMs);
        PlaybackOutputState.WatchdogAction action =
                outputState.evaluateWatchdog(nowMs, mpvVoConfigured);
        PlaybackOutputState.UiOverlayMode mode = outputState.resolveOverlayMode(mpvVoConfigured);
        overlayState.applyOutputOverlayMode(mode, STALLED_NO_PICTURE_MESSAGE, prepared);
        return action;
    }

    private static void syncChromeLoadingForOutputState(
            MainActivity a,
            MoviePlayer ready,
            PlaybackOutputState outputState,
            Surface currentSurface) {
        if (a == null || a.playerChrome == null || outputState == null || !a.prepared) return;
        boolean mpvVoOk = isMpvVoConfigured(ready, currentSurface);
        PlaybackOutputState.UiOverlayMode mode = outputState.resolveOverlayMode(mpvVoOk);
        a.playerChrome.applyOutputOverlayMode(mode, STALLED_NO_PICTURE_MESSAGE);
        if (mode == PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR
                && !a.controlsVisible) {
            showControls(a, true);
        }
    }

    private static void maybeRecordLiveSuccess(
            MainActivity a,
            Cms.Site s,
            Cms.Episode ep,
            MoviePlayer mp,
            PlaybackOutputState outputState,
            int w,
            int h,
            boolean[] recordedFlag) {
        if (recordedFlag == null || recordedFlag[0]) return;
        if (a == null || s == null || ep == null || mp == null || outputState == null) return;
        if (!"live".equals(s.key) || a.prefs == null) return;
        if (!outputState.shouldRecordLiveSuccess()) return;
        if (outputState.videoTrack == PlaybackOutputState.VideoTrackPresence.PRESENT
                && (w <= 0 || h <= 0)) {
            w = mp.getVideoWidth();
            h = mp.getVideoHeight();
            if (w <= 0 || h <= 0) return;
        }
        recordedFlag[0] = true;
        String updated =
                LiveQualityPolicy.recordStreamSuccess(
                        a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                        ep.url,
                        Math.max(0, w),
                        Math.max(0, h),
                        (int) Math.max(-1L, mp.getFirstFrameMs()),
                        System.currentTimeMillis());
        a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, updated).apply();
    }

    private static void handleRecoverablePlaybackException(
            MainActivity a,
            int ticket,
            int sessionId,
            MoviePlayer failedPlayer,
            Cms.Site s,
            Cms.Video v,
            Cms.Episode ep,
            String phase,
            Exception error) {
        AppLog.w("PlaybackController", "recoverable playback exception at " + phase, error);
        if (a == null
                || ticket != a.generation
                || sessionId != a.playbackSessionId
                || a.isFinishing()) {
            safeReleasePlayer(failedPlayer);
            return;
        }
        if (a.player != null && failedPlayer != null && a.player != failedPlayer) {
            safeReleasePlayer(failedPlayer);
            return;
        }
        int savedPos = safeCurrentPosition(failedPlayer);
        if (savedPos > 0) a.resumeAt = savedPos;
        if (a.player == failedPlayer) {
            a.player = null;
        }
        safeReleasePlayer(failedPlayer);
        a.prepared = false;
        a.playing = false;
        updatePlaybackScreenOn(a, false);
        if (failedPlayer instanceof MpvPlayer && !ep.media.optBoolean("_mpvFallback")) {
            try {
                ep.media.put("_mpvFallback", true);
            } catch (Exception ignored) {
            }
            if (a.playStatus != null) a.playStatus.setText("MPV 启动异常，正在切换 Media3 内核…");
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && !a.isFinishing()) {
                            playerPage(a, s, v, ep);
                        }
                    });
            return;
        }
        if (!(failedPlayer instanceof MpvPlayer)
                && !(failedPlayer instanceof SystemPlayer)
                && MpvPlayer.isAvailable()
                && !ep.media.optBoolean("_exoToMpvFallback")
                && !ep.media.optBoolean("_mpvFallback")
                && BlurayIsoProxy.isIsoSource(
                        Uri.parse(ep.url == null ? "" : ep.url),
                        ep.name,
                        ep.media.optString("fileName", ""),
                        MediaOptions.mime(ep.media))) {
            try {
                ep.media.put("_exoToMpvFallback", true);
            } catch (Exception ignored) {
            }
            if (a.playStatus != null) a.playStatus.setText("Media3 播放异常，正在自动切换 MPV 内核…");
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && !a.isFinishing()) {
                            playerPage(a, s, v, ep);
                        }
                    });
            return;
        }
        if (failedPlayer instanceof SystemPlayer && !ep.media.optBoolean("_systemErrorFallback")) {
            try {
                ep.media.put("_systemErrorFallback", true);
                ep.media.remove("_systemFallback");
            } catch (Exception ignored) {
            }
            if (a.playStatus != null) a.playStatus.setText("系统播放器异常，正在切换 Media3 内核…");
            a.ui.post(
                    () -> {
                        if (ticket == a.generation
                                && sessionId == a.playbackSessionId
                                && !a.isFinishing()) {
                            playerPage(a, s, v, ep);
                        }
                    });
            return;
        }
        clearPendingHistoryMigration(a);
        String failMsg = "播放器启动异常，请重试或切换内核";
        if (a.playerChrome != null) {
            a.playerChrome.setTerminalError(failMsg);
        } else if (a.playStatus != null) {
            a.playStatus.setText(failMsg);
        }
        showControls(a, true);
    }

    static void clock(
            MainActivity a,
            int ticket,
            int sessionId,
            VideoOutput surface,
            Surface[] activeSurface,
            Cms.Site s,
            Cms.Video v,
            Cms.Episode ep) {
        if (ticket != a.generation
                || sessionId != a.playbackSessionId
                || a.player == null
                || !a.prepared) return;
        updateInMemoryBookmark(a);
        savePlaybackHistory(a, false);
        PlaybackOutputState outputState = a.playbackOutputState;
        if (outputState != null && outputState.sessionId == sessionId) {
            long nowMs = SystemClock.elapsedRealtime();
            Surface curSurface =
                    activeSurface != null && activeSurface.length > 0 ? activeSurface[0] : null;
            boolean mpvVoOk = isMpvVoConfigured(a.player, curSurface);
            outputState.onForegroundChanged(a.foreground, nowMs);
            PlaybackOutputState.WatchdogAction action =
                    outputState.evaluateWatchdog(nowMs, mpvVoOk);
            if (action == PlaybackOutputState.WatchdogAction.REBIND_SURFACE) {
                a.blackScreenRecoveryCount++;
                com.poixtig.kino.media.KinoStallRecoveryPolicy.recordRecoveryAttempt(
                        sessionId, "rebind_surface");
                AppLog.w(
                        "PlaybackDiag",
                        "black_screen_rebind session="
                                + sessionId
                                + " attempt="
                                + outputState.recoveryAttempts);
                if (curSurface != null && curSurface.isValid()) {
                    try {
                        if (a.player instanceof MpvPlayer) {
                            outputState.onMpvVoConfigured(
                                    System.identityHashCode(curSurface), false, nowMs);
                        }
                        a.player.setSurface(null);
                        a.player.setSurface(curSurface);
                        if (surface != null && surface.getWidth() > 0 && surface.getHeight() > 0) {
                            a.player.setSurfaceSize(surface.getWidth(), surface.getHeight());
                        }
                    } catch (Exception rebindErr) {
                        handleRecoverablePlaybackException(
                                a,
                                ticket,
                                sessionId,
                                a.player,
                                s,
                                v,
                                ep,
                                "watchdog.rebind",
                                rebindErr);
                        return;
                    }
                }
            } else if (action == PlaybackOutputState.WatchdogAction.FALLBACK_ONCE) {
                a.blackScreenRecoveryCount++;
                com.poixtig.kino.media.KinoStallRecoveryPolicy.recordRecoveryAttempt(
                        sessionId, "fallback_once");
                boolean canFallback = false;
                try {
                    if (a.player instanceof MpvPlayer && !ep.media.optBoolean("_mpvFallback")) {
                        ep.media.put("_mpvFallback", true);
                        canFallback = true;
                    } else if (!(a.player instanceof MpvPlayer)
                            && !(a.player instanceof SystemPlayer)
                            && MpvPlayer.isAvailable()
                            && !ep.media.optBoolean("_exoToMpvFallback")
                            && !ep.media.optBoolean("_mpvFallback")
                            && (outputState.isoSource || ep.media.optBoolean("_videoOutputFallback"))) {
                        ep.media.put("_exoToMpvFallback", true);
                        canFallback = true;
                    } else if (surface != null
                            && surface.usesSurfaceView()
                            && !ep.media.optBoolean("_videoOutputFallback")) {
                        ep.media.put("_videoOutputFallback", true);
                        canFallback = true;
                    } else if (a.player instanceof SystemPlayer
                            && !ep.media.optBoolean("_systemErrorFallback")) {
                        ep.media.put("_systemErrorFallback", true);
                        ep.media.remove("_systemFallback");
                        canFallback = true;
                    }
                    ep.media.put("_blackScreenRecoveryCount", a.blackScreenRecoveryCount);
                } catch (Exception ignored) {
                }
                if (canFallback) {
                    int pos = safeCurrentPosition(a.player);
                    if (pos > 0) a.resumeAt = pos;
                    AppLog.w(
                            "PlaybackDiag",
                            "black_screen_fallback session="
                                    + sessionId
                                    + " count="
                                    + a.blackScreenRecoveryCount);
                    a.toast("检测到视频未出画，正在切换兼容输出续播…");
                    if (a.playStatus != null) a.playStatus.setText("正在切换兼容输出续播…");
                    a.ui.post(
                            () -> {
                                if (ticket == a.generation
                                        && sessionId == a.playbackSessionId
                                        && !a.isFinishing()) {
                                    playerPage(a, s, v, ep);
                                }
                            });
                    return;
                }
                outputState.markReportedStalled();
                action = PlaybackOutputState.WatchdogAction.REPORT_STALLED;
            }
            syncChromeLoadingForOutputState(a, a.player, outputState, curSurface);
            if (action == PlaybackOutputState.WatchdogAction.REPORT_STALLED) {
                AppLog.w(
                        "PlaybackDiag",
                        "black_screen_stalled session="
                                + sessionId
                                + " state="
                                + outputState.diagnosticStateName());
                showControls(a, true);
            }
        }
        try {
            if (a.embyReporter != null)
                a.embyReporter.update(a.player.getCurrentPosition(), !a.player.isPlaying());
            if (a.seekGesture.active) previewSeek(a);
            else if (a.playbackControls == null || !a.playbackControls.isUserSeeking()) {
                int rawPos = a.player.getCurrentPosition();
                int displayPos =
                        a.playbackControls != null
                                ? a.playbackControls.displayPosition(rawPos)
                                : rawPos;
                int dur = a.player.getDuration();
                if (dur <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
                    dur = a.playingBookmark.duration;
                }
                if (a.playerChrome != null) {
                    a.playerChrome.updatePlaybackHud(displayPos, dur, a.isLive());
                }
                if (a.controlsVisible && a.playClock != null) {
                    String clockText =
                            formatTime(displayPos)
                                    + " / "
                                    + (dur > 0 ? formatTime(dur) : (a.isLive() ? "直播" : "--:--"));
                    if (!clockText.contentEquals(a.playClock.getText())) {
                        a.playClock.setText(clockText);
                    }
                }
                if (a.playbackControls != null) a.playbackControls.tick();
            }
            if (a.playerChrome != null) a.playerChrome.update();
        } catch (Exception ignored) {
        }
        com.poixtig.kino.media.KinoPlaybackSession.scheduleOnMain(
                sessionId,
                1000L,
                () -> clock(a, ticket, sessionId, surface, activeSurface, s, v, ep));
    }

    static void togglePlayback(MainActivity a) {
        if (a.player == null || !a.prepared) return;
        if (a.embyReporter == null
                && a.playbackControls != null
                && a.playbackControls.site != null
                && a.playbackControls.site.api != null
                && a.playbackControls.site.api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)) {
            a.resumeAt = -1;
            resolvePlayer(
                    a,
                    a.playbackControls.site,
                    a.playbackControls.video,
                    a.activeLine,
                    a.activeEpisode);
            return;
        }
        try {
            if (a.player.isPlaying()) {
                observePendingHistoryMigration(a);
                a.player.pause();
                a.playing = false;
                if (a.playbackOutputState != null) {
                    a.playbackOutputState.onPlayStateChanged(
                            false, false, SystemClock.elapsedRealtime());
                }
                savePlaybackHistory(a, true);
                a.playStatus.setText(a.isTvDevice() ? "已暂停 · 按确认继续" : "已暂停 · 双击继续");
            } else {
                if (a.player.getDuration() > 0
                        && a.player.getCurrentPosition() >= a.player.getDuration() - 300) {
                    if (a.playbackControls != null) {
                        a.playbackControls.recordUserSeek(0);
                    } else {
                        notifyPendingHistoryMigrationSeek(a, 0);
                    }
                    a.player.seekTo(0);
                }
                a.player.start();
                a.playing = true;
                observePendingHistoryMigration(a);
                if (a.playbackOutputState != null) {
                    a.playbackOutputState.onPlayStateChanged(
                            true, true, SystemClock.elapsedRealtime());
                }
                a.playStatus.setText(
                        a.isTvDevice()
                                ? "正在播放 · 确认暂停 · 上下键显示工具条"
                                : "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量");
            }
            if (a.playerChrome != null) a.playerChrome.update();
            if (a.embyReporter != null)
                a.embyReporter.update(a.player.getCurrentPosition(), !a.playing);
        } catch (Exception error) {
            AppLog.w("PlaybackController", "togglePlayback failed", error);
        }
    }

    /**
     * Pure-JVM policy: in Modern TV Floating Card style with controls collapsed, left/right seek
     * uses ONLY the light directional time capsule without popping the full dock/timeline or moving
     * focus.
     */
    static boolean shouldUseLightSeekCapsule(
            boolean tvDevice, boolean modernTv, boolean controlsVisible, boolean progressOnlyMode) {
        return tvDevice && modernTv && (!controlsVisible || progressOnlyMode);
    }

    static boolean isDedicatedSeekKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || keyCode == KeyEvent.KEYCODE_MEDIA_REWIND;
    }

    static void beginSeek(MainActivity a, int direction) {
        if (a.player == null || !a.prepared || a.player.getDuration() <= 0 || a.isLive()) return;
        boolean startingNew = !a.seekGesture.active;
        int position = a.seekGesture.active ? a.seekGesture.target : a.player.getCurrentPosition();
        if (startingNew) {
            a.seekStatus = a.playStatus != null ? a.playStatus.getText().toString() : "";
            a.seekLightCapsuleMode =
                    shouldUseLightSeekCapsule(
                            a.isTvDevice(),
                            a.playerChrome != null && a.playerChrome.modernTv,
                            a.controlsVisible,
                            a.playerChrome != null && a.playerChrome.progressOnlyMode);
        } else if (a.playbackControls != null) {
            a.playbackControls.cancelSeekPreview();
        }
        a.seekGestureSerial++;
        if (a.playerChrome != null) {
            a.playerChrome.cancelLightSeekCapsuleHide();
        }
        a.seekGesture.begin(
                direction, position, a.player.getDuration(), SystemClock.uptimeMillis());
        if (!a.seekLightCapsuleMode) {
            showControls(a, true, a.isTvDevice() && !a.controlsVisible);
            if (a.playbackControls != null) {
                a.playbackControls.timeline.requestFocus();
            }
        }
        previewSeek(a);
        a.ui.removeCallbacks(a.seekPulse);
        a.ui.postDelayed(a.seekPulse, 100);
    }

    static void previewSeek(MainActivity a) {
        if (!a.seekGesture.active) return;
        if (a.playbackControls != null) a.playbackControls.updateRemoteSeekPreview(a.seekGesture);
        if (a.seekLightCapsuleMode) {
            if (a.playerChrome != null) {
                a.playerChrome.showLightSeekCapsule(
                        a.seekGesture.direction,
                        a.seekGesture.target,
                        a.seekGestureSerial,
                        a.generation);
            }
            return;
        }
        if (a.playbackControls == null) return;
        a.playbackControls.timeline.setProgress(a.seekGesture.target);
        a.playClock.setText(
                formatTime(a.seekGesture.target) + " / " + formatTime(a.seekGesture.duration));
        long now = SystemClock.uptimeMillis();
        int seekSpeed = a.seekGesture.speed(now);
        boolean accel = a.seekGesture.accelerated(now);
        String msg =
                (a.seekGesture.direction > 0 ? "快进" : "快退")
                        + (seekSpeed > 0
                                ? (accel ? " · 加速 " : " · ") + seekSpeed + " 秒/秒"
                                : " · 15 秒")
                        + " · 松开跳转";
        if (a.playStatus != null) a.playStatus.setText(msg);
        if (a.playerChrome != null && a.playerChrome.seekHint != null) {
            a.playerChrome.seekHint.setText(msg);
        }
    }

    static void finishSeek(MainActivity a, boolean commit) {
        finishSeek(a, commit, false);
    }

    private static void finishSeek(MainActivity a, boolean commit, boolean releasedRemoteKey) {
        if (!a.seekGesture.active) return;
        boolean settle =
                releasedRemoteKey && commit && a.isTvDevice() && a.player != null && a.prepared;
        if (!settle && a.playbackControls != null) a.playbackControls.cancelSeekPreview();
        int dir = a.seekGesture.direction;
        a.seekGesture.advance(SystemClock.uptimeMillis());
        int target = a.seekGesture.target;
        a.seekGesture.cancel();
        a.ui.removeCallbacks(a.seekPulse);
        if (commit && a.player != null && a.prepared) {
            if (a.playbackControls != null) a.playbackControls.recordUserSeek(target);
            else notifyPendingHistoryMigrationSeek(a, target);
            a.player.seekTo(target);
            if (settle && a.playbackControls != null) {
                a.playbackControls.settleSeekPreview(target, a.seekGesture.duration);
            }
            if (a.playingBookmark != null) a.playingBookmark.position = Math.max(0, target);
            savePlaybackHistory(a, true);
        }
        boolean light = a.seekLightCapsuleMode;
        int ser = a.seekGestureSerial;
        a.seekLightCapsuleMode = false;
        a.activeSeekKeyCode = 0;
        if (light) {
            if (a.player != null && a.prepared && a.playbackControls != null) {
                int position = commit ? target : a.player.getCurrentPosition();
                int dur = a.player.getDuration();
                a.playbackControls.timeline.setProgress(position);
                if (a.playClock != null) {
                    a.playClock.setText(formatTime(position) + " / " + formatTime(dur));
                }
                if (a.playerChrome != null) {
                    a.playerChrome.updatePlaybackHud(
                            a.playbackControls.displayPosition(position), dur, a.isLive());
                }
            }
            if (a.playerChrome != null) {
                if (commit) {
                    a.playerChrome.showLightSeekCapsule(dir, target, ser, a.generation);
                    a.playerChrome.scheduleLightSeekCapsuleHide(ser, a.generation, 1100L);
                } else {
                    a.playerChrome.hideLightSeekCapsuleNow();
                }
            }
            return;
        }
        if (a.playStatus != null) a.playStatus.setText(a.seekStatus);
        if (a.playerChrome != null && a.playerChrome.seekHint != null) {
            a.playerChrome.seekHint.setText("");
        }
        if (a.player != null && a.prepared && a.playbackControls != null) {
            int position = commit ? target : a.player.getCurrentPosition();
            int dur = a.player.getDuration();
            a.playbackControls.timeline.setProgress(position);
            a.playClock.setText(formatTime(position) + " / " + formatTime(dur));
            if (a.playerChrome != null) {
                a.playerChrome.updatePlaybackHud(
                        a.playbackControls.displayPosition(position), dur, a.isLive());
            }
        }
        if (commit) scheduleHide(a);
    }

    static boolean tryAdvanceQualityOrLiveStream(
            MainActivity a, int ticket, Cms.Site s, Cms.Video v, Cms.Episode ep) {
        if ("live".equals(s.key) && a.prefs != null && ep.url != null && !ep.url.isEmpty()) {
            String failedMetrics =
                    LiveQualityPolicy.recordStreamFailure(
                            a.prefs.getString(Prefs.LIVE_STREAM_METRICS, ""),
                            ep.url,
                            System.currentTimeMillis());
            a.prefs.edit().putString(Prefs.LIVE_STREAM_METRICS, failedMetrics).apply();
        }
        JSONArray qualities = ep.media.optJSONArray("qualities");
        int qIdx = ep.media.optInt("_qualityIdx", 0);
        if (qualities == null || qIdx + 1 >= qualities.length()) return false;
        JSONObject nextQ = qualities.optJSONObject(qIdx + 1);
        String nextUrl = nextQ != null ? nextQ.optString("url", "") : "";
        if (nextUrl.isEmpty()) return false;
        try {
            ep.media.put("_qualityIdx", qIdx + 1);
            ep.media.remove("_softwareFallback");
            ep.media.remove("_systemFallback");
            ep.media.remove("_systemErrorFallback");
            ep.media.remove("_mpvFallback");
            ep.media.remove("_exoToMpvFallback");
            ep.media.remove("_videoOutputFallback");
            ep.media.remove("_blackScreenRecoveryCount");
        } catch (Exception ignored) {
        }
        applyCandidateHeaders(s, ep, nextQ);
        if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
            a.ui.post(
                    () -> {
                        if (ticket == a.generation) {
                            LiveController.playEmbyLiveAsync(a, s, v, ep, nextUrl);
                        }
                    });
            return true;
        }
        ep.url = LocalProxy.rewrite(nextUrl);
        String qName = nextQ.optString("name", "备用线路");
        if (a.playStatus != null) {
            a.playStatus.setText("正在切换至 " + qName + "…");
        }
        if (a.playerChrome != null) {
            a.playerChrome.resetLoadingSpeedSession();
            a.playerChrome.setLoadingStatus("正在切换至 " + qName + "…", null);
        }
        a.ui.post(
                () -> {
                    if (ticket == a.generation) playerPage(a, s, v, ep);
                });
        return true;
    }

    static void applyCandidateHeaders(Cms.Site s, Cms.Episode ep, JSONObject qObj) {
        if (ep == null || qObj == null) return;
        ep.headers.clear();
        if (s != null && !"live".equals(s.key)) {
            ep.headers.putAll(s.headers);
            if (ep.media != null) {
                Object topHeader = ep.media.opt("header");
                if (topHeader instanceof String) {
                    try {
                        topHeader = new JSONObject((String) topHeader);
                    } catch (Throwable ignored) {
                    }
                }
                if (topHeader instanceof JSONObject) {
                    JSONObject topObj = (JSONObject) topHeader;
                    java.util.Iterator<String> topKeys = topObj.keys();
                    while (topKeys.hasNext()) {
                        String tk = topKeys.next();
                        String tv = topObj.optString(tk, "");
                        if (!tv.isEmpty()) ep.headers.put(tk, tv);
                    }
                }
                for (String uaKey : new String[] {"User-Agent", "UA", "ua"}) {
                    String uaVal = ep.media.optString(uaKey, "");
                    if (!uaVal.isEmpty()) ep.headers.put("User-Agent", uaVal);
                }
                for (String refKey : new String[] {"Referer", "referer"}) {
                    String refVal = ep.media.optString(refKey, "");
                    if (!refVal.isEmpty()) ep.headers.put("Referer", refVal);
                }
            }
        }
        JSONObject hs = qObj.optJSONObject("headers");
        if (hs != null) {
            java.util.Iterator<String> keys = hs.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                String val = hs.optString(k, "");
                if (!val.isEmpty()) ep.headers.put(k, val);
            }
        }
        if (s != null && "live".equals(s.key)) {
            s.headers.clear();
            s.headers.putAll(ep.headers);
            if (!LiveQualityPolicy.isEmbyLiveUrl(qObj.optString("url", ""))) {
                ep.media.remove("embySession");
                s.api = qObj.optString("url", "");
            }
        }
        String mime = qObj.optString("mimeType", "").trim();
        JSONObject drm = qObj.optJSONObject("drm");
        try {
            if (!mime.isEmpty()) ep.media.put("mimeType", mime);
            else ep.media.remove("mimeType");
            if (drm != null) ep.media.put("drm", new JSONObject(drm.toString()));
            else ep.media.remove("drm");
        } catch (Exception ignored) {
        }
    }

    static void notifyPendingHistoryMigrationSeek(MainActivity a, int targetPosMs) {
        if (a == null || a.pendingHistoryMigration == null) return;
        if (a.playingBookmark != null
                && !a.pendingHistoryMigration.matchesSavedBookmark(a.playingBookmark)) {
            return;
        }
        a.pendingHistoryMigration.resetProgressBaselineForSeek(
                targetPosMs, safeCurrentPosition(a.player));
    }

    static float safePlaybackSpeed(MoviePlayer player) {
        if (player == null) return 1.0f;
        try {
            float speed = player.getSpeed();
            return (Float.isNaN(speed) || Float.isInfinite(speed) || speed <= 0f) ? 1.0f : speed;
        } catch (Exception ignored) {
            return 1.0f;
        }
    }

    static boolean observePendingHistoryMigration(MainActivity a) {
        if (a == null
                || a.privateMode
                || a.player == null
                || !a.prepared
                || a.playingBookmark == null
                || a.pendingHistoryMigration == null
                || !a.pendingHistoryMigration.matchesSavedBookmark(a.playingBookmark)) {
            return false;
        }
        a.pendingHistoryMigration.syncPlayerSeekGeneration(
                a.player.seekGeneration(),
                a.player.lastSeekTargetMs(),
                a.player.lastSeekPrePosMs());
        int seekTargetMs =
                Math.max(
                        Math.max(0, a.playingBookmark.position),
                        a.playbackControls != null
                                ? Math.max(0, a.playbackControls.pendingResumeMs)
                                : 0);
        return a.pendingHistoryMigration.observePlaybackProgress(
                a.foreground,
                a.playing,
                safeIsPlaying(a.player),
                safeCurrentPosition(a.player),
                seekTargetMs,
                a.player.supportsSeekConfirmation(),
                a.player.isSeekInFlight(),
                safePlaybackSpeed(a.player),
                SystemClock.elapsedRealtime());
    }

    static boolean tryCommitPendingHistoryMigration(MainActivity a, boolean completedInForeground) {
        if (a == null) return false;
        WatchHistory.PendingMigration pending = a.pendingHistoryMigration;
        if (pending == null) return false;
        if (a.privateMode) {
            a.pendingHistoryMigration = null;
            return false;
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return false;
        if (!pending.matchesSavedBookmark(a.playingBookmark)) {
            a.pendingHistoryMigration = null;
            return false;
        }
        if (completedInForeground) {
            pending.markCompletedInForeground(a.foreground, a.playing);
        }
        observePendingHistoryMigration(a);
        if (!pending.isProgressConfirmed()) {
            return false;
        }
        updateInMemoryBookmark(a);
        a.lastBookmarkSave = a.playingBookmark.updated;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs == null || !WatchHistory.isValidEntry(snapshot)) {
            return false;
        }
        a.pendingHistoryMigration = null;
        a.deferPlayingBookmarkUntilMigrationCommit = false;
        WatchHistory.enqueueUpsertAndMigrate(a.historyPersistence(), snapshot, pending.oldKey);
        CloudSyncDialog.scheduleAutoPush(a, completedInForeground);
        return true;
    }

    static void savePlaybackHistoryOnPrepared(MainActivity a) {
        if (a == null) return;
        if (a.privateMode) {
            a.pendingHistoryMigration = null;
            return;
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        WatchHistory.PendingMigration pending = a.pendingHistoryMigration;
        if (pending != null) {
            if (pending.matchesSavedBookmark(a.playingBookmark)) {
                tryCommitPendingHistoryMigration(a, false);
                return;
            }
            a.pendingHistoryMigration = null;
        }
        if (a.deferPlayingBookmarkUntilMigrationCommit) return;
        updateInMemoryBookmark(a);
        a.lastBookmarkSave = a.playingBookmark.updated;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs == null || snapshot == null) return;
        WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
        CloudSyncDialog.scheduleAutoPush(a, false);
    }

    static void savePlaybackHistory(MainActivity a, boolean force) {
        if (a.privateMode) {
            a.pendingHistoryMigration = null;
            return;
        }
        if (a.player == null || !a.prepared || a.playingBookmark == null) return;
        WatchHistory.PendingMigration pending = a.pendingHistoryMigration;
        if (pending != null) {
            if (pending.matchesSavedBookmark(a.playingBookmark)) {
                tryCommitPendingHistoryMigration(a, false);
                return;
            }
            a.pendingHistoryMigration = null;
        }
        if (a.deferPlayingBookmarkUntilMigrationCommit) return;
        updateInMemoryBookmark(a);
        if (a.playingBookmark.position < 1000 && a.playingBookmark.position == 0) return;
        long now = System.currentTimeMillis();
        if (!force && now - a.lastBookmarkSave < DISK_SAVE_INTERVAL_MS) return;
        a.lastBookmarkSave = now;
        final WatchHistory.Entry snapshot = cloneBookmark(a.playingBookmark);
        if (a.prefs != null && snapshot != null) {
            WatchHistory.enqueueUpsert(a.historyPersistence(), snapshot);
        }
        CloudSyncDialog.scheduleAutoPush(a, force);
    }

    static void stopEmbySession(MainActivity a) {
        if (a.embyReporter == null) return;
        int position = 0;
        try {
            if (a.player != null && a.prepared) position = a.player.getCurrentPosition();
        } catch (Exception ignored) {
        }
        a.embyReporter.stop(position);
        a.embyReporter = null;
    }

    static void releasePlayer(MainActivity a) {
        releasePlayer(a, false);
    }

    private static void updatePlaybackScreenOn(MainActivity a, boolean wantsPlayback) {
        if (a.playbackLayer != null) {
            a.playbackLayer.setKeepScreenOn(
                    wantsPlayback || !a.prefs.getBoolean(Prefs.TV_PAUSE_SCREENSAVER, true));
        }
    }

    static void releasePlayer(MainActivity a, boolean preserveDanmuScope) {
        com.poixtig.kino.media.KinoPlaybackSession.endSession(a.playbackSessionId);
        a.playbackSessionId++;
        a.playbackOutputState = null;
        if (!preserveDanmuScope) {
            DanmuOwnership.GLOBAL.clearActiveScope();
            a.activeDanmuContext = null;
        }
        if (a.markerHost != null) a.markerHost.abort();
        a.seekGestureSerial++;
        a.suppressBackUpAfterSeekCancel = false;
        a.activeSeekKeyCode = 0;
        if (a.playerChrome != null) {
            a.playerChrome.close();
        }
        finishSeek(a, false);
        if (a.hideLockButton != null) {
            a.ui.removeCallbacks(a.hideLockButton);
            a.hideLockButton = null;
        }
        a.playerLocked = false;
        LiveController.cancelLiveStep(a);
        a.clearLiveNumber();
        savePlaybackHistory(a, true);
        a.deferPlayingBookmarkUntilMigrationCommit = false;
        stopEmbySession(a);
        a.miniMode = false;
        a.miniDetails = null;
        if (a.playbackControls != null) a.playbackControls.close();
        a.playbackControls = null;
        a.prepared = false;
        a.playing = false;
        if (a.player != null) {
            CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE);
            try {
                a.player.release();
            } catch (Exception error) {
                AppLog.w("PlaybackController", "player.release failed", error);
            }
            a.player = null;
        }
        VideoOutput.setWindowHdrMode(a, false);
        if (a.playbackLayer != null) a.playbackLayer.setKeepScreenOn(false);
    }

    /**
     * Policy for HUD visibility on TV pause/resume toggle: clicking pause on TV keeps the frame
     * clean without popping up top/bottom toolbars or timeline HUD.
     */
    static boolean shouldShowHudOnPauseToggle(
            boolean tvDevice, boolean controlsAlreadyVisible, boolean nowPlaying) {
        if (!tvDevice) return true;
        return false;
    }

    static boolean dispatchPlaybackKey(MainActivity a, KeyEvent event) {
        if (a.current == null
                || !a.current.player
                || a.miniMode
                || (a.playbackControls != null && a.playbackControls.dialogOpen)) return false;
        if (a.playbackControls != null && a.playbackControls.isFirstPlayGuideShowing()) {
            return a.playbackControls.handleFirstPlayGuideKey(event);
        }
        int key = event.getKeyCode();
        EpisodeHoldSwitchOverlay holdOverlay =
                a.playerChrome != null ? a.playerChrome.episodeHoldOverlay : null;
        if (holdOverlay != null) {
            if (holdOverlay.isTracking() && !holdOverlay.isTrackingKey(key)) {
                holdOverlay.cancel();
            }
            if (EpisodeHoldSwitchOverlay.isEpisodeHoldKey(key)) {
                int action = event.getAction();
                boolean eligibleHold = !a.isLive()
                                && !a.isCast()
                                && a.prepared
                                && a.markerHost == null
                                && !a.seekGesture.active
                                && (!a.controlsVisible
                                        || (a.playerChrome != null
                                                && a.playerChrome.progressOnlyMode))
                                && (a.playbackControls == null
                                        || !a.playbackControls.isSkipCountdownActive());
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.getRepeatCount() == 0 && eligibleHold) {
                        int dir = EpisodeHoldSwitchOverlay.Controller.directionForKeyCode(key);
                        boolean hasTarget =
                                a.playbackControls != null
                                        && a.playbackControls.hasAdjacentEpisode(dir);
                        String targetName =
                                a.playbackControls != null
                                        ? a.playbackControls.peekAdjacentEpisodeName(dir)
                                        : "";
                        if (holdOverlay.beginHold(
                                key, event.getDownTime(), hasTarget, targetName)) {
                            return true;
                        }
                    } else if (holdOverlay.isTrackingKey(key)) {
                        holdOverlay.onKeyRepeat(key);
                        return true;
                    }
                } else if (action == KeyEvent.ACTION_UP && holdOverlay.isTrackingKey(key)) {
                    int upResult = holdOverlay.handleKeyUp(key, event.isCanceled());
                    if (upResult == EpisodeHoldSwitchOverlay.Controller.UP_SHORT_PRESS) {
                        showControls(a, true, false);
                        if (a.playbackControls != null) a.playbackControls.focusPrimaryAction();
                    }
                    return true;
                }
            }
        }
        View focus = a.getCurrentFocus();
        if (a.playerChrome != null && a.playerChrome.isErrorCardFocused(focus)) {
            return false;
        }
        // DPAD_UP / DPAD_DOWN open the standard bottom control bar cleanly.
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean up = event.getAction() == KeyEvent.ACTION_UP;
        if (key == KeyEvent.KEYCODE_BACK) {
            if (down) {
                if (a.seekGesture.active) {
                    finishSeek(a, false);
                    a.suppressBackUpAfterSeekCancel = true;
                    return true;
                }
                if (a.suppressBackUpAfterSeekCancel) {
                    if (event.getRepeatCount() > 0) {
                        return true;
                    }
                    a.suppressBackUpAfterSeekCancel = false;
                }
            } else if (up && a.suppressBackUpAfterSeekCancel) {
                a.suppressBackUpAfterSeekCancel = false;
                return true;
            }
        }
        boolean dedicatedSeek = isDedicatedSeekKey(key);
        boolean horizontal =
                key == KeyEvent.KEYCODE_DPAD_LEFT
                        || key == KeyEvent.KEYCODE_DPAD_RIGHT
                        || dedicatedSeek;
        if (a.seekGesture.active && !horizontal && down)
            finishSeek(a, key != KeyEvent.KEYCODE_BACK);
        boolean confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER;
        if (confirm
                && (!a.controlsVisible
                        || focus == a.root
                        || a.playbackControls != null && focus == a.playbackControls.timeline)) {
            if (down && event.getRepeatCount() == 0) {
                if (a.playbackControls != null
                        && a.playbackControls.tryUndoAutoIntroSkipOnOk()) {
                    return true;
                }
                if (!a.prepared
                        && a.playerChrome != null
                        && a.playerChrome.terminalError
                        && a.playbackControls != null) {
                    a.playbackControls.reload(false);
                    return true;
                }
                boolean wasVisible = a.controlsVisible;
                togglePlayback(a);
                if (shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                    showControls(a, true);
                } else {
                    if (wasVisible && !a.playing) {
                        showControls(a, false);
                    } else if (a.playerChrome != null) {
                        a.playerChrome.update();
                    }
                }
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_MENU && !a.isLive() && a.playbackControls != null) {
            if (down && event.getRepeatCount() == 0) {
                a.playbackControls.openEpisodesMenu();
            }
            return true;
        }
        if ((!a.controlsVisible || (a.playerChrome != null && a.playerChrome.progressOnlyMode))
                && (key == KeyEvent.KEYCODE_DPAD_UP
                        || key == KeyEvent.KEYCODE_DPAD_DOWN
                        || key == KeyEvent.KEYCODE_MENU)) {
            if (down) {
                showControls(a, true, false);
                if (a.playbackControls != null) a.playbackControls.focusPrimaryAction();
            }
            return true;
        }
        if (a.controlsVisible && key == KeyEvent.KEYCODE_MENU) {
            if (down && event.getRepeatCount() == 0) {
                if (a.playbackControls != null && focus == a.playbackControls.timeline) {
                    a.playbackControls.focusPrimaryAction();
                } else {
                    showControls(a, false);
                }
            }
            return true;
        }
        if (horizontal
                && !a.isLive()
                && (a.seekGesture.active
                        || dedicatedSeek
                        || !a.controlsVisible
                        || focus == a.root
                        || a.playbackControls != null && focus == a.playbackControls.timeline)) {
            int direction =
                    (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MEDIA_REWIND)
                            ? -1
                            : 1;
            if (down) {
                if ((!a.seekGesture.active && event.getRepeatCount() == 0)
                        || (a.seekGesture.active
                                && a.seekGesture.direction != direction
                                && event.getRepeatCount() == 0)) {
                    a.activeSeekKeyCode = key;
                    beginSeek(a, direction);
                }
            } else if (up
                    && a.seekGesture.active
                    && a.seekGesture.direction == direction
                    && (a.activeSeekKeyCode == 0 || a.activeSeekKeyCode == key)) {
                finishSeek(a, !event.isCanceled(), true);
            }
            return true;
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || key == KeyEvent.KEYCODE_MEDIA_PLAY
                || key == KeyEvent.KEYCODE_MEDIA_PAUSE) {
            if (down && event.getRepeatCount() == 0) {
                boolean wasVisible = a.controlsVisible;
                if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        || (key == KeyEvent.KEYCODE_MEDIA_PLAY && !a.playing)
                        || (key == KeyEvent.KEYCODE_MEDIA_PAUSE && a.playing)) togglePlayback(a);
                if (shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                    showControls(a, true);
                } else {
                    if (wasVisible && !a.playing) {
                        showControls(a, false);
                    } else if (a.playerChrome != null) {
                        a.playerChrome.update();
                    }
                }
            }
            return true;
        }
        if (a.controlsVisible && down) scheduleHide(a);
        return false;
    }
}
