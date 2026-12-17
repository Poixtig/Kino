package com.pilipala.marcomovie;

import com.poixtig.kino.ui.KinoDramaSpeedSession;
import com.poixtig.kino.ui.KinoTooltipBubbleDrawable;

import android.app.Dialog;
import android.graphics.Color;
import android.view.*;
import android.widget.*;
import com.pilipala.marcomovie.hud.PlaybackStateProbe;
import com.pilipala.marcomovie.hud.PlayerHudPrefs;
import com.pilipala.marcomovie.hud.SkipCountdownPill;
import com.pilipala.marcomovie.hud.SleepTimerSheet;

import java.util.*;

/** Independent TV playback controls. Every visible action is wired to playback state. */
public final class PlaybackControls {
    static final int ICON_PLAY_PAUSE = 0;
    static final int ICON_NEXT = 1;
    static final int ICON_EPISODES = 2;
    static final int ICON_SUBTITLES = 3;
    static final int ICON_AUDIO = 4;
    static final int ICON_LINES = 5;
    static final int ICON_SPEED = 6;
    static final int ICON_MORE = 7;
    static final int ICON_SKIP_INTRO = 8;
    static final int ICON_SKIP_OUTRO = 9;
    static final int ICON_DECODER = 11;
    static final int ICON_DANMAKU = 12;
    static final int ICON_EPG = 14;
    static final int ICON_SLEEP_TIMER = 15;
    static final int ICON_ASPECT = 16;

    final MainActivity a;
    final PlaybackDanmuController danmuController;
    final PlaybackTrackController trackController;
    private TvSeekFramePreview seekFramePreview;
    private TvSeekPreviewAnchor seekPreviewAnchor;
    private final TvSeekPreviewPreference seekPreviewPreference;
    private boolean sliderCancelled;
    final boolean modernTv;
    final Cms.Site site;
    final Cms.Video video;
    final Cms.Episode resolved;
    boolean playWhenPrepared = true;
    final LinearLayout dockOverlay;
    final SeekBar timeline;
    final SubtitleOverlayView subtitle;
    final VideoOutput surface;
    final PlaybackEffects effects = new PlaybackEffects();
    final DanmakuView danmaku;
    final DanmuOwnership.RequestContext danmuOwner;
    final DanmuOwnership.EpisodeStatus danmuStatus = new DanmuOwnership.EpisodeStatus();
    boolean danmakuLoaded;
    DanmuSegmentCache danmuSegmentCache;
    DanmuProvider.CancellationToken danmuMatchToken;
    DanmuProvider.Candidate activeDanmuCandidate;
    int danmuSessionSerial;
    int danmuLoadSerial;
    String activeDanmuServerSignature = "";
    String lastObservedDanmuServerSignature = "";
    private boolean lastDanmuTvSeeking;
    private boolean lastDanmuPlaying;
    private float lastDanmuSpeed = 1f;
    private TvFirstPlayGuideOverlay tvFirstPlayGuide;
    boolean currentMobileLandscape;
    final Map<String, Button> buttons = new LinkedHashMap<>();
    String renderedTvToolbarOrder;
    Button lastFocusedModernButton;
    String lastFocusedActionKey = "";
    HorizontalScrollView classicDockScroller;
    final List<View> classicGroupDividers = new ArrayList<>();
    final List<String> classicDividerBeforeKey = new ArrayList<>();
    final List<String> classicDividerAfterKey = new ArrayList<>();
    TextView buttonTooltip;
    KinoTooltipBubbleDrawable buttonTooltipBg;
    Button activeTooltipButton;
    String activeTooltipKey;
    Runnable pendingTooltipHide;
    Dialog activeDialog;
    SearchCoordinator sourceWarmCoordinator;
    final Set<String> scannedSwitchSites = new HashSet<>();
    TvInPlayerSourceSwitcher.WarmListener sourceWarmListener;
    View menuAnchor;
    String lastSubtitle = "";
    boolean dialogOpen, transitioning;
    private TvMarkerHost markerState;
    private final TvMarkerTailGate markerTail = new TvMarkerTailGate();
    private MoviePlayer markerObservedPlayer;
    static final long SKIP_DOUBLE_CLICK_MS = 420L;
    static final int SKIP_TAP_SCHEDULE_SINGLE = 1;
    static final int SKIP_TAP_TRIGGER_DOUBLE = 2;
    static final int SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE = 3;
    private boolean pendingSkipTapActive;
    private boolean pendingSkipTapIntro;
    private long pendingSkipTapAtMs;
    private Runnable pendingSkipTapRunnable;

    // Session-scoped sleep timer (cold-start default OFF; persists across in-place episode
    // transitions within the same playback session, cleared on exit/destroy/new playback session).
    static final SleepTimerSheet.Controller SESSION_SLEEP_TIMER = new SleepTimerSheet.Controller();
    private static boolean preserveSleepTimerForInPlaceSwitch;

    /**
     * Session-scoped playback speed for TV: keeps user-adjusted speed across continuous episode/line
     * switches within the same drama, and automatically resets to 1.0x when returning to Home or
     * opening a different drama.
     */
    static final TvDramaSpeedSession TV_DRAMA_SPEED_SESSION = new TvDramaSpeedSession();

    static final class TvDramaSpeedSession {
        private final KinoDramaSpeedSession delegate = new KinoDramaSpeedSession();

        private static String cleanTitle(Cms.Video video) {
            return video == null ? "" : HistoryResumeMatcher.cleanSearchTitle(video.title);
        }

        float onEnterDramaPlayback(Cms.Site site, Cms.Video video) {
            return delegate.onEnterDramaPlayback(
                    site == null ? null : site.key,
                    video == null ? null : video.id,
                    video == null ? null : video.title,
                    cleanTitle(video));
        }

        void onEnterDetailPage(Cms.Site site, Cms.Video video) {
            delegate.onEnterDetailPage(
                    site == null ? null : site.key,
                    video == null ? null : video.id,
                    video == null ? null : video.title,
                    cleanTitle(video));
        }

        void setSpeedForDrama(Cms.Site site, Cms.Video video, float newSpeed) {
            delegate.setSpeedForDrama(
                    site == null ? null : site.key,
                    video == null ? null : video.id,
                    video == null ? null : video.title,
                    cleanTitle(video),
                    newSpeed);
        }

        float getSpeedForDrama(Cms.Site site, Cms.Video video) {
            return delegate.getSpeedForDrama(
                    site == null ? null : site.key,
                    video == null ? null : video.id,
                    video == null ? null : video.title,
                    cleanTitle(video));
        }

        void reset() {
            delegate.reset();
        }
    }

    static void resetTvSessionSpeed() {
        TV_DRAMA_SPEED_SESSION.reset();
    }

    final SkipCountdownPill skipCountdownPill;
    final SleepTimerSheet.WarningPill sleepWarningPill;
    private static final long INTRO_SKIP_UNDO_WINDOW_MS = 3000L;
    boolean introAutoSkipCancelledForEpisode;
    boolean outroSkipCancelledForEpisode;
    private int pendingIntroSkipMs;
    private long introSkipUndoUntilUptimeMs;
    private LinearLayout introSkipUndoPill;
    private TextView introSkipUndoLabel;
    private final Runnable hideIntroSkipUndoRunnable = this::hideIntroSkipUndoBanner;
    private boolean lastControlsVisibleForSkip;
    private volatile int communityIntroStartSec;
    private volatile int communityIntroSec;
    private volatile int communityOutroSec;
    private volatile String communitySkipSource = "";
    private volatile int communitySkipConfidence = TvCommunitySkipClient.CONFIDENCE_HIGH;
    private volatile boolean communitySkipManualOnly;
    private volatile boolean communitySkipDurationRejected;
    private volatile boolean communitySkipQuerying;
    private volatile boolean communitySkipQueryCompleted;
    private volatile String communitySkipCheckedSources = "";
    private volatile int communitySkipResolvedDurSec;
    private boolean communityIntroTriggeredForEpisode;
    private int introSkipUndoReturnMs;
    private int communitySkipSerial;

    static void markSleepTimerInPlaceSwitch() {
        preserveSleepTimerForInPlaceSwitch = true;
    }

    static void clearSleepTimerOnLeave() {
        preserveSleepTimerForInPlaceSwitch = false;
        SESSION_SLEEP_TIMER.cancel();
    }

    /** Reserved Wave 2 danmu mount hook (null in Wave 1; preserves existing DanmakuView). */
    Runnable danmuMountHook;

    FrameLayout firstPlayGestureHintSlot() {
        return a.playerChrome != null ? a.playerChrome.firstPlayGestureHintSlot : null;
    }

    void updateSafeTop(int safeTopPx) {
        if (sleepWarningPill != null) {
            sleepWarningPill.updateSafeTop(safeTopPx);
        }
    }

    private void hideSleepWarning() {
        if (sleepWarningPill == null) return;
        boolean hadFocus = sleepWarningPill.hasFocus();
        sleepWarningPill.hide();
        syncSleepWarningTvFocusLinks(false);
        if (hadFocus) {
            if (a.controlsVisible) {
                restoreToolbarFocusAfterSubmenu();
            } else if (a.root != null) {
                a.root.requestFocus();
            }
        }
    }

    static boolean isSeekTimelineFocusable(
            boolean live, boolean timelineVisible, boolean progressContainerVisible) {
        return !live && timelineVisible && progressContainerVisible;
    }

    private void syncSleepWarningTvFocusLinks(boolean warningVisible) {
        if (sleepWarningPill == null) return;
        int warningExtendId = sleepWarningPill.getExtendButtonId();
        boolean live = a.isLive();
        boolean progressVisible =
                a.playerChrome == null
                        || a.playerChrome.progress == null
                        || a.playerChrome.progress.getVisibility() == View.VISIBLE;
        boolean hasTimeline =
                isSeekTimelineFocusable(
                        live,
                        timeline != null && timeline.getVisibility() == View.VISIBLE,
                        progressVisible);
        if (hasTimeline) {
            timeline.setNextFocusUpId(
                    SleepTimerSheet.resolveActionUpFocusId(
                            warningVisible, warningExtendId, timeline.getId()));
            for (Button b : buttons.values()) {
                if (b instanceof KinoModernIconButton && b.getVisibility() == View.VISIBLE) {
                    b.setNextFocusUpId(timeline.getId());
                }
            }
            if (warningVisible) {
                sleepWarningPill.setDownFocusTargetId(timeline.getId());
            }
        } else {
            for (Button b : buttons.values()) {
                if (b instanceof KinoModernIconButton && b.getVisibility() == View.VISIBLE) {
                    b.setNextFocusUpId(
                            SleepTimerSheet.resolveActionUpFocusId(
                                    warningVisible, warningExtendId, b.getId()));
                }
            }
            if (warningVisible) {
                int downId =
                        lastFocusedModernButton != null
                                        && lastFocusedModernButton.getVisibility() == View.VISIBLE
                                ? lastFocusedModernButton.getId()
                                : View.NO_ID;
                sleepWarningPill.setDownFocusTargetId(downId);
            }
        }
    }

    boolean canRunSkipCountdown() {
        boolean inPip = android.os.Build.VERSION.SDK_INT >= 24 && a.isInPictureInPictureMode();
        PlaybackStateProbe.Snapshot snap =
                a.player != null && a.prepared ? PlaybackStateProbe.inspect(a.player) : null;
        boolean playbackIntended = PlaybackStateProbe.isPlaybackIntended(a.playing, snap);
        boolean activeDialogShowing = activeDialog != null && activeDialog.isShowing();
        return PlaybackStateProbe.canRunSkipCountdown(
                a.foreground,
                a.miniMode,
                inPip,
                a.playerLocked,
                a.prepared,
                playbackIntended,
                transitioning,
                activeDialogShowing);
    }

    void syncSkipCountdownLifecycle() {
        if (skipCountdownPill != null) {
            skipCountdownPill.syncPlaybackGuard();
        }
    }

    private static int findDanmakuOverlayIndex(ViewGroup playbackLayer) {
        if (playbackLayer == null) return -1;
        int found = -1;
        for (int i = 0; i < playbackLayer.getChildCount(); i++) {
            View child = playbackLayer.getChildAt(i);
            if (child instanceof DanmakuView || "danmaku-view".equals(child.getTag())) {
                found = i;
            }
        }
        return found;
    }

    /**
     * Enforces strict playback layer Z-order: Video surface (0) -> DanmakuView (1) ->
     * SubtitleOverlayView (2) -> HUD overlays (3+), ensuring subtitles always render above danmaku.
     */
    static void mountMediaOverlaysInZOrder(
            ViewGroup playbackLayer,
            View danmakuView,
            ViewGroup.LayoutParams danmakuLp,
            View subtitleView,
            ViewGroup.LayoutParams subtitleLp) {
        if (playbackLayer == null) return;
        if (danmakuView != null) {
            if (danmakuView.getParent() instanceof ViewGroup) {
                ((ViewGroup) danmakuView.getParent()).removeView(danmakuView);
            }
            int danmakuIndex = Math.min(1, playbackLayer.getChildCount());
            if (danmakuLp != null) {
                playbackLayer.addView(danmakuView, danmakuIndex, danmakuLp);
            } else {
                playbackLayer.addView(danmakuView, danmakuIndex);
            }
        }
        if (subtitleView != null) {
            if (subtitleView.getParent() instanceof ViewGroup) {
                ((ViewGroup) subtitleView.getParent()).removeView(subtitleView);
            }
            int subtitleIndex;
            if (danmakuView != null) {
                int dmIdx = playbackLayer.indexOfChild(danmakuView);
                subtitleIndex = dmIdx >= 0 ? dmIdx + 1 : Math.min(2, playbackLayer.getChildCount());
            } else {
                int existingDmIdx = findDanmakuOverlayIndex(playbackLayer);
                subtitleIndex =
                        existingDmIdx >= 0
                                ? existingDmIdx + 1
                                : Math.min(1, playbackLayer.getChildCount());
            }
            if (subtitleLp != null) {
                playbackLayer.addView(subtitleView, subtitleIndex, subtitleLp);
            } else {
                playbackLayer.addView(subtitleView, subtitleIndex);
            }
        }
    }

    boolean subtitlePrefAppliedForEpisode = false;
    boolean audioPrefAppliedForEpisode = false;
    private boolean tvMuteHintShownForEpisode = false;

    private void cancelSourceWarmup() {
        if (sourceWarmCoordinator != null) {
            sourceWarmCoordinator.close();
            sourceWarmCoordinator = null;
        }
        sourceWarmListener = null;
    }

    void onSwitchingAway() {
        cancelSourceWarmup();
        if (seekPreviewPreference != null) seekPreviewPreference.close();
        danmuLoadSerial++;
        closeSegmentedDanmuSession();
        if (danmaku != null) {
            danmaku.clearAll();
        }
        danmakuLoaded = false;
        danmuStatus.reset(currentEpisodeDisplayLabel());
    }

    String currentEpisodeDisplayLabel() {
        Cms.Episode ep = a != null && a.activeEpisode != null ? a.activeEpisode : resolved;
        if (ep != null && ep.name != null && !ep.name.trim().isEmpty()) {
            return ep.name.trim();
        }
        int idx = episodeIndex();
        return idx >= 0 ? ("第 " + (idx + 1) + " 集") : "当前剧集";
    }

    boolean isDanmuOwnerStillActive(DanmuOwnership.RequestContext ownerSnap) {
        return ownerSnap != null
                && DanmuOwnership.GLOBAL.isCurrentOwner(ownerSnap)
                && a.playbackControls == this
                && danmaku != null
                && !danmaku.closed;
    }

    void resetEpisodeTransientState() {
        cancelPendingSkipTap();
        resetMarkers();
        introAutoSkipCancelledForEpisode = false;
        outroSkipCancelledForEpisode = false;
        hideIntroSkipUndoBanner();
        subtitlePrefAppliedForEpisode = false;
        audioPrefAppliedForEpisode = false;
        tvMuteHintShownForEpisode = false;
        pendingIntroSkipMs = 0;
        pendingResumeMs = 0;
        pendingResumeIsIntro = false;
        communityIntroStartSec = 0;
        communityIntroSec = 0;
        communityOutroSec = 0;
        communitySkipSource = "";
        communitySkipConfidence = TvCommunitySkipClient.CONFIDENCE_HIGH;
        communitySkipManualOnly = false;
        communitySkipDurationRejected = false;
        communitySkipQuerying = false;
        communitySkipQueryCompleted = false;
        communitySkipCheckedSources = "";
        communitySkipResolvedDurSec = 0;
        communityIntroTriggeredForEpisode = false;
        introSkipUndoReturnMs = 0;
        communitySkipSerial++;
        if (skipCountdownPill != null) skipCountdownPill.dismissSilently();
        danmuLoadSerial++;
        closeSegmentedDanmuSession();
        if (danmaku != null) {
            danmaku.clearAll();
        }
        danmakuLoaded = false;
        danmuStatus.reset(currentEpisodeDisplayLabel());
        hideFirstPlayGestureHint();
    }

    private void cancelPendingSkipTap() {
        if (pendingSkipTapRunnable != null && a != null && a.ui != null) {
            a.ui.removeCallbacks(pendingSkipTapRunnable);
        }
        pendingSkipTapRunnable = null;
        pendingSkipTapActive = false;
    }

    static int decideSkipTap(
            boolean pendingActive,
            boolean pendingIntro,
            long pendingAtMs,
            boolean tappedIntro,
            long nowMs) {
        if (pendingActive && pendingIntro == tappedIntro) {
            long delta = nowMs - pendingAtMs;
            if (delta >= 0L && delta <= SKIP_DOUBLE_CLICK_MS) {
                return SKIP_TAP_TRIGGER_DOUBLE;
            }
        }
        if (pendingActive && pendingIntro != tappedIntro) {
            return SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE;
        }
        return SKIP_TAP_SCHEDULE_SINGLE;
    }

    static int captureSkipSecondsFromPlayback(
            boolean intro, int currentPlayerPosMs, int currentPlayerDurMs) {
        if (currentPlayerPosMs <= 0) return 0;
        if (intro) {
            return VideoSkipStore.clampSkipSeconds(Math.max(1, currentPlayerPosMs / 1000));
        }
        if (currentPlayerDurMs > currentPlayerPosMs) {
            int remain = (currentPlayerDurMs - currentPlayerPosMs) / 1000;
            if (remain <= 0) return 1;
            if (remain > VideoSkipStore.MAX_SKIP_SECONDS) return -1;
            return VideoSkipStore.clampSkipSeconds(remain);
        }
        return VideoSkipStore.clampSkipSeconds(Math.max(1, currentPlayerPosMs / 1000));
    }

    static int resolveSkipDialogWidthPx(int windowWidthPx, int maxWidthPx, int horizontalMarginPx) {
        int safeWin = Math.max(240, windowWidthPx);
        int bounded = safeWin - Math.max(0, horizontalMarginPx);
        return Math.max(240, Math.min(bounded, maxWidthPx));
    }

    static boolean shouldRecreateMarkerHost(
            boolean hasExisting, boolean sameEpisode, boolean sameLine, boolean valid) {
        return !hasExisting || !sameEpisode || !sameLine || !valid;
    }

    TvMarkerHost markers() {
        if (shouldRecreateMarkerHost(
                markerState != null,
                markerState != null && markerState.episode == a.activeEpisode,
                markerState != null && markerState.line == a.activeLine,
                markerState != null && markerState.valid())) {
            if (markerState != null) markerState.abort();
            markerState = new TvMarkerHost(a, this);
            markerTail.reset();
        }
        return markerState;
    }

    void resetMarkers() {
        if (markerState != null) markerState.abort();
        markerState = null;
        markerTail.reset();
    }

    void refreshMarkerPlaybackMode() {
        if (a.player != null && a.prepared && !a.isLive() && !a.isCast())
            a.player.setRepeatOne(
                    shouldEnableNativeRepeatOne(
                            a.prefs.getInt(Prefs.REPEAT_MODE, 0),
                            outroPosition(a.player.getDuration()) == 0));
    }

    static boolean shouldEnableNativeRepeatOne(int repeatMode, boolean noOutroSkip) {
        return repeatMode == 1 && noOutroSkip && !SESSION_SLEEP_TIMER.isEndOfEpisodeMode();
    }

    boolean startsFromBeginning() {
        if (a.resumeAt > 0 || (a.playingBookmark != null && a.playingBookmark.position > 0))
            return false;
        return a.resumeAt < 0 || introPosition(0) == 0;
    }

    private int introPosition(int duration) {
        if (!PlayerHudPrefs.isSkipIntroEnabled(a)) return 0;
        int manual = getVideoIntro(a, site, video);
        int autoSec = (manual > 0) ? manual : (!communitySkipManualOnly && communityIntroStartSec <= 3 ? communityIntroSec : 0);
        int legacy = autoSec * 1000;
        return !a.isLive() && !a.isCast()
                ? (int) Math.min(Integer.MAX_VALUE, markers().effective(true, duration, legacy))
                : legacy;
    }

    private long outroPosition(int duration) {
        if (!PlayerHudPrefs.isSkipOutroEnabled(a)) return 0;
        long effectiveDur =
                duration > 0 ? duration : (a.player == null ? 0 : a.player.getDuration());
        int manual = getVideoOutro(a, site, video);
        int tail = (manual > 0 ? manual : (!communitySkipManualOnly ? communityOutroSec : 0)) * 1000;
        long legacy = tail > 0 && tail < effectiveDur ? effectiveDur - tail : 0;
        return !a.isLive() && !a.isCast()
                ? markers().effective(false, effectiveDur, legacy)
                : legacy;
    }

    static int resolveEffectiveSeasonForPlayback(Cms.Video video, Cms.Episode activeEp, String title) {
        if (activeEp != null && activeEp.name != null) {
            int fromEp = TvSeriesScraper.extractSeasonNumber(activeEp.name);
            if (fromEp > 0) return fromEp;
        }
        int fromVideo = TvSeriesScraper.inferVideoSeasonNumber(video);
        if (fromVideo > 0) return fromVideo;
        MobileDetailScreen.SeasonMeta sm = MobileDetailScreen.parseSeasonMeta(title);
        if (sm != null && sm.seasonNumber > 0) return sm.seasonNumber;
        return 1;
    }

    private void resolveCommunitySkipIfNeeded(final int durationMs) {
        if (a == null || video == null || a.isLive() || a.isCast()) return;
        if (!TvCommunitySkipClient.isEnabled(a)) return;
        if (getVideoIntro(a, site, video) > 0 && getVideoOutro(a, site, video) > 0) return;
        final int epIdx = episodeIndex();
        int parsedEp =
                (a.activeEpisode != null && a.activeEpisode.name != null)
                        ? TvSeriesScraper.extractEpisodeNumber(a.activeEpisode.name)
                        : 0;
        if (parsedEp <= 0) parsedEp = epIdx >= 0 ? (epIdx + 1) : 1;
        // Note: TvCommunitySkipClient.resolve() applies SeriesScrapeStore.episodeOffset once.
        final int epNumber = parsedEp;
        final int seq = ++communitySkipSerial;
        final MoviePlayer owner = a.player;
        final String title = video.title == null ? "" : video.title;
        final String year = video.year == null ? "" : video.year;
        final int durSec = durationMs > 0 ? (durationMs / 1000) : 0;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final Cms.Episode activeEpSnap = a.activeEpisode;
        final TvCommunitySkipClient.SkipWindow chapterWin =
                owner != null
                        ? TvCommunitySkipClient.resolveFromChapters(owner.getChapters(), durSec)
                        : null;
        communitySkipQuerying = true;
        communitySkipResolvedDurSec = durSec;
        a.worker.execute(
                () -> {
                    int seasonNum = resolveEffectiveSeasonForPlayback(video, activeEpSnap, title);
                    final TvCommunitySkipClient.SkipWindow win =
                            TvCommunitySkipClient.resolve(
                                    a, siteKey, video, title, year, seasonNum, epNumber, durSec, chapterWin);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing()
                                        || a.playbackControls != this
                                        || a.player != owner
                                        || !a.prepared
                                        || seq != communitySkipSerial) {
                                    return;
                                }
                                communitySkipQuerying = false;
                                communitySkipQueryCompleted = true;
                                if (win != null && !win.checkedSources.isEmpty()) {
                                    communitySkipCheckedSources = win.checkedSources;
                                }
                                if (win == null || !win.valid()) {
                                    communitySkipDurationRejected =
                                            win != null && win.durationRejected;
                                    return;
                                }
                                boolean firstMatchToast = communitySkipSource.isEmpty();
                                communitySkipDurationRejected = false;
                                communitySkipSource = win.source == null ? "" : win.source;
                                communitySkipConfidence = win.confidence;
                                communitySkipManualOnly = win.isManualPromptOnly();
                                if (win.introEndSec > 5 && win.introEndSec > win.introStartSec + 3) {
                                    communityIntroStartSec = Math.max(0, win.introStartSec);
                                    communityIntroSec = win.introEndSec;
                                }
                                if (firstMatchToast && !a.miniMode) {
                                    StringBuilder toastMsg = new StringBuilder("云端跳过已就绪 · ")
                                            .append(communitySkipSource);
                                    if (communityIntroSec > 5) {
                                        toastMsg.append(" · 片头 ")
                                                .append(TvCommunitySkipClient.formatRange(
                                                        communityIntroStartSec, communityIntroSec));
                                    }
                                    if (communitySkipManualOnly) {
                                        toastMsg.append("（轻度偏差，仅手动提示）");
                                    }
                                    a.toast(toastMsg.toString());
                                }
                                if (PlayerHudPrefs.isSkipIntroEnabled(a)
                                        && !introAutoSkipCancelledForEpisode
                                        && !communityIntroTriggeredForEpisode
                                        && getVideoIntro(a, site, video) <= 0
                                        && communityIntroSec > 5
                                        && communityIntroSec > communityIntroStartSec + 3) {
                                    int curPos = a.player.getCurrentPosition();
                                    int startMs = communityIntroStartSec * 1000;
                                    int targetMs = communityIntroSec * 1000;
                                    // Trigger whenever playback is inside the intro window with >=5s left
                                    boolean inSkipWindowNow =
                                            communityIntroStartSec <= 3
                                                    ? (curPos >= 0 && curPos < targetMs - 5000)
                                                    : (curPos >= startMs && curPos < targetMs - 2000);
                                    if (inSkipWindowNow
                                            && (durationMs <= 0 || targetMs < durationMs - 5000)) {
                                        communityIntroTriggeredForEpisode = true;
                                        introSkipUndoReturnMs =
                                                communityIntroStartSec > 3 ? startMs : 0;
                                        boolean useCountdown =
                                                communitySkipManualOnly
                                                        || PlayerHudPrefs.isSkipCountdownEnabled(a);
                                        if (!a.miniMode
                                                && skipCountdownPill != null
                                                && useCountdown
                                                && canRunSkipCountdown()) {
                                            pendingIntroSkipMs = targetMs;
                                            boolean hasModalDialog =
                                                    activeDialog != null && activeDialog.isShowing();
                                            skipCountdownPill.start(
                                                    true, targetMs, !a.controlsVisible, hasModalDialog);
                                        } else if (!communitySkipManualOnly) {
                                            recordUserSeek(targetMs);
                                            a.player.seekTo(targetMs);
                                            showIntroSkipUndoBanner();
                                        }
                                    }
                                }
                                if (getVideoOutro(a, site, video) <= 0 && win.outroLeadSec > 5) {
                                    communityOutroSec = win.outroLeadSec;
                                    refreshMarkerPlaybackMode();
                                }
                            });
                });
    }

    boolean touchSeeking, sliderSeeking;
    long lastSeekTimeMs;
    int lastSeekTargetMs = -1;
    int pendingResumeMs;
    boolean pendingResumeIsIntro;
    int videoWidth, videoHeight;

    boolean isUserSeeking() {
        return touchSeeking || sliderSeeking;
    }

    private static final int MAX_INTRO_LEARN_CANDIDATES = 64;
    private static final java.util.Map<String, int[]> INTRO_LEARN_CANDIDATES =
            new java.util.LinkedHashMap<String, int[]>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, int[]> eldest) {
                    return size() > MAX_INTRO_LEARN_CANDIDATES;
                }
            };

    private void maybeLearnSeriesIntroFromSeek(int fromMs, int toMs) {
        if (a == null || site == null || video == null || a.isLive() || a.isCast()) return;
        if (a.activeLine == null || a.activeLine.episodes == null || a.activeLine.episodes.size() < 2) return;
        if (getVideoIntro(a, site, video) > 0) return;
        int deltaMs = toMs - fromMs;
        boolean startIntro = fromMs >= 0 && fromMs <= 35_000 && toMs >= 45_000 && toMs <= 240_000;
        boolean coldOpenIntro = fromMs > 35_000 && fromMs <= 600_000 && deltaMs >= 50_000 && deltaMs <= 180_000;
        if (!startIntro && !coldOpenIntro) return;
        int epIdx = a.activeEpisode != null ? a.activeLine.episodes.indexOf(a.activeEpisode) : -1;
        if (epIdx < 0) return;
        int targetSec = toMs / 1000;
        String key = (site.key == null ? "" : site.key) + "|" + (video.id == null ? "" : video.id);
        int learnedSec = -1;
        synchronized (INTRO_LEARN_CANDIDATES) {
            int[] prev = INTRO_LEARN_CANDIDATES.get(key);
            if (prev != null && prev.length == 2 && prev[0] != epIdx) {
                int diff = Math.abs(prev[1] - targetSec);
                if (diff <= 15) {
                    learnedSec = VideoSkipStore.clampSkipSeconds((prev[1] + targetSec) / 2);
                    INTRO_LEARN_CANDIDATES.remove(key);
                }
            }
            if (learnedSec < 0) {
                INTRO_LEARN_CANDIDATES.put(key, new int[] {epIdx, targetSec});
            }
        }
        if (learnedSec >= 0) {
            setVideoSkip(a, site, video, true, learnedSec);
            refreshMarkerPlaybackMode();
            updateLabels();
            a.toast("已智能记忆本剧片头 " + PlaybackController.formatTime(learnedSec * 1000) + "，后续剧集将自动跳过");
        }
    }

    void recordUserSeek(int targetMs) {
        int prevPosMs = (a != null && a.player != null && a.prepared) ? a.player.getCurrentPosition() : -1;
        lastSeekTimeMs = android.os.SystemClock.uptimeMillis();
        lastSeekTargetMs = Math.max(0, targetMs);
        maybeLearnSeriesIntroFromSeek(prevPosMs, lastSeekTargetMs);
        PlaybackController.notifyPendingHistoryMigrationSeek(a, lastSeekTargetMs);
        timeline.setProgress(lastSeekTargetMs);
        onDanmuSeekSettled(lastSeekTargetMs);
    }

    void onDanmuSeekInitiated() {
        if (danmaku != null) {
            danmaku.onSeekInitiated();
        }
    }

    void onDanmuSeekSettled(long targetRawPositionMs) {
        if (danmaku != null) {
            danmaku.onSeekSettled(Math.max(0L, targetRawPositionMs));
        }
    }

    void onDanmuPlaySpeedChanged(float speed) {
        if (speed <= 0f) return;
        lastDanmuSpeed = speed;
        if (danmaku != null) {
            danmaku.setPlaySpeed(speed);
        }
    }

    void syncDanmuPlaybackState() {
        if (danmaku == null || danmaku.closed) return;
        reconcileDetachedSegmentedDanmuSession();
        boolean tvSeeking = a.seekGesture.active;
        if (tvSeeking && !lastDanmuTvSeeking) {
            onDanmuSeekInitiated();
        } else if (!tvSeeking && lastDanmuTvSeeking) {
            long pos = a.player != null && a.prepared ? a.player.getCurrentPosition() : 0L;
            onDanmuSeekSettled(pos);
        }
        lastDanmuTvSeeking = tvSeeking;

        if (a.player != null && a.prepared) {
            float speed = a.player.getSpeed();
            if (speed > 0f && Math.abs(speed - lastDanmuSpeed) > 0.01f) {
                onDanmuPlaySpeedChanged(speed);
            }
        }

        boolean nowPlaying = a.playing && a.player != null && a.prepared;
        if (nowPlaying != lastDanmuPlaying) {
            lastDanmuPlaying = nowPlaying;
            if (danmaku.enabled) {
                if (danmuSegmentCache != null
                        && danmaku.hasSegmentCache()
                        && a.player != null
                        && a.prepared) {
                    danmuSegmentCache.onPlaybackTick(a.player.getCurrentPosition(), nowPlaying);
                }
                danmaku.invalidate();
            }
        }
    }

    static boolean shouldCloseDetachedSegmentCache(
            boolean hasTrackedCache, boolean viewHasSegmentCache) {
        return hasTrackedCache && !viewHasSegmentCache;
    }

    private void reconcileDetachedSegmentedDanmuSession() {
        if (shouldCloseDetachedSegmentCache(
                danmuSegmentCache != null, danmaku != null && danmaku.hasSegmentCache())) {
            closeSegmentedDanmuSession();
        }
    }

    void closeSegmentedDanmuSession() {
        danmuSessionSerial++;
        if (danmuMatchToken != null) {
            danmuMatchToken.cancel();
            danmuMatchToken = null;
        }
        activeDanmuCandidate = null;
        activeDanmuServerSignature = "";
        DanmuSegmentCache cache = danmuSegmentCache;
        danmuSegmentCache = null;
        if (danmaku != null) {
            danmaku.detachSegmentCache();
        }
        if (cache != null) {
            cache.close();
        }
    }

    void loadLocalDanmakuText(String text) {
        final int loadSer = ++danmuLoadSerial;
        final DanmuOwnership.RequestContext ownerSnap = danmuOwner;
        closeSegmentedDanmuSession();
        danmuStatus.markLoading(DanmuOwnership.SourceKind.LOCAL_FILE);
        danmaku.enabled(true);
        danmaku.loadText(
                text,
                new DanmakuView.Listener() {
                    public void loaded(int count) {
                        if (loadSer != danmuLoadSerial || !isDanmuOwnerStillActive(ownerSnap)) {
                            return;
                        }
                        danmakuLoaded = count > 0;
                        if (count > 0) {
                            DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap);
                            danmuStatus.markLoaded(
                                    DanmuOwnership.SourceKind.LOCAL_FILE, count, "", "");
                        } else {
                            danmuStatus.markNoComments(
                                    DanmuOwnership.SourceKind.LOCAL_FILE, "", "");
                        }
                        a.toast("已加载 " + count + " 条弹幕");
                    }

                    public void error(String message) {
                        if (loadSer != danmuLoadSerial || !isDanmuOwnerStillActive(ownerSnap)) {
                            return;
                        }
                        danmakuLoaded = false;
                        danmuStatus.markParseError(DanmuOwnership.SourceKind.LOCAL_FILE, message);
                        a.notice(message);
                    }
                });
    }

    private void maybeShowFirstPlayGestureHint() {
        if (a.isLive() || a.isCast() || a.miniMode || a.playerLocked || transitioning) return;
        FrameLayout slot = firstPlayGestureHintSlot();
        if (slot == null) return;
        if (a.isTvDevice()) {
            TvFirstPlayGuideOverlay.SharedPrefsStore store = new TvFirstPlayGuideOverlay.SharedPrefsStore(a);
            if (!TvFirstPlayGuideOverlay.shouldShowOnce(store)) {
                return;
            }
            if (tvFirstPlayGuide == null) {
                tvFirstPlayGuide =
                        new TvFirstPlayGuideOverlay(
                                a,
                                store,
                                key -> buttons.get(key),
                                () -> {
                                    FrameLayout s = firstPlayGestureHintSlot();
                                    if (s != null) s.setVisibility(View.GONE);
                                    focusPrimaryAction();
                                });
                slot.addView(tvFirstPlayGuide, new FrameLayout.LayoutParams(-1, -1));
            }
            a.showControls(true);
            slot.setFocusable(true);
            slot.setVisibility(View.VISIBLE);
            tvFirstPlayGuide.showAnimated();
            return;
        }
        slot.setVisibility(View.GONE);
    }

    boolean isFirstPlayGuideShowing() {
        return tvFirstPlayGuide != null && tvFirstPlayGuide.getVisibility() == View.VISIBLE;
    }

    boolean handleFirstPlayGuideKey(KeyEvent event) {
        if (!isFirstPlayGuideShowing() || event == null) return false;
        return tvFirstPlayGuide.dispatchKeyEvent(event);
    }

    private void hideFirstPlayGestureHint() {
        if (tvFirstPlayGuide != null) {
            tvFirstPlayGuide.hideImmediate();
        }
        FrameLayout slot = firstPlayGestureHintSlot();
        if (slot != null) {
            slot.setVisibility(View.GONE);
        }
    }

    static boolean shouldHoldSeekTargetPosition(
            int actualPositionMs, int seekTargetMs, long elapsedSinceSeekMs, boolean seekInFlight) {
        if (seekTargetMs < 0 || elapsedSinceSeekMs >= 3500L) return false;
        if (Math.abs(actualPositionMs - seekTargetMs) <= 2500) return false;
        if (!seekInFlight
                && actualPositionMs > seekTargetMs
                && elapsedSinceSeekMs > 0L
                && (long) (actualPositionMs - seekTargetMs)
                        <= Math.max(2500L, elapsedSinceSeekMs * 2L + 500L)) {
            return false;
        }
        return true;
    }

    int displayPosition(int actualPositionMs) {
        if (lastSeekTargetMs >= 0) {
            long elapsed = android.os.SystemClock.uptimeMillis() - lastSeekTimeMs;
            boolean seekInFlight = a != null && a.player != null && a.player.isSeekInFlight();
            if (shouldHoldSeekTargetPosition(
                    actualPositionMs, lastSeekTargetMs, elapsed, seekInFlight)) {
                return lastSeekTargetMs;
            }
            if (!seekInFlight) {
                lastSeekTargetMs = -1;
            }
        }
        return actualPositionMs;
    }

    PlaybackControls(
            MainActivity host,
            LinearLayout overlay,
            LinearLayout progress,
            VideoOutput texture,
            Cms.Site s,
            Cms.Video v,
            Cms.Episode ep) {
        a = host;
        danmuController = new PlaybackDanmuController(this);
        trackController = new PlaybackTrackController(this);
        if (a != null) {
            if (s != null && "live".equals(s.key)) {
                TV_DRAMA_SPEED_SESSION.reset();
            } else {
                TV_DRAMA_SPEED_SESSION.onEnterDramaPlayback(s, v);
            }
            if (a.prefs != null && Math.abs(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) - 1f) > 0.001f) {
                a.prefs.edit().putFloat(Prefs.PLAY_SPEED, 1f).apply();
            }
        }
        boolean preservedSleep = preserveSleepTimerForInPlaceSwitch;
        preserveSleepTimerForInPlaceSwitch = false;
        SESSION_SLEEP_TIMER.onNewPlaybackSession(
                preservedSleep, android.os.SystemClock.elapsedRealtime());
        lastControlsVisibleForSkip = a.controlsVisible;
        modernTv = a.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0;
        site = s;
        video = v;
        resolved = ep;
        danmuOwner =
                a.activeDanmuContext != null
                        ? a.activeDanmuContext
                        : PlaybackController.ensureDanmuContext(
                                a,
                                s,
                                v,
                                a.activeLine,
                                a.activeEpisode != null ? a.activeEpisode : ep);
        danmuStatus.reset(currentEpisodeDisplayLabel());
        dockOverlay =
                (modernTv && host.playerChrome != null && host.playerChrome.actionHost != null)
                        ? host.playerChrome.actionHost
                        : overlay;
        if (dockOverlay != null) {
            dockOverlay.setMotionEventSplittingEnabled(false);
        }
        surface = texture;
        danmaku =
                new DanmakuView(
                        a,
                        new DanmakuView.Clock() {
                            public int position() {
                                return a.player == null ? 0 : a.player.getCurrentPosition();
                            }

                            public boolean playing() {
                                return a.player != null && a.player.isPlaying();
                            }
                        });
        danmaku.setTag("danmaku-view");
        subtitle = new SubtitleOverlayView(a);
        subtitle.setUserDefaultStyle();
        subtitle.setPadding(a.dp(40), 0, a.dp(40), a.dp(12));
        FrameLayout.LayoutParams caption = new FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM);
        caption.bottomMargin = a.dp(168);
        mountMediaOverlaysInZOrder(
                a.playbackLayer, danmaku, new FrameLayout.LayoutParams(-1, -1), subtitle, caption);
        DanmuSettingsPanel.DanmuConfig initialDanmuCfg =
                playbackDanmuConfig();
        lastObservedDanmuServerSignature = danmuServerSignature(initialDanmuCfg);
        danmaku.applyConfig(initialDanmuCfg);
        applySubtitleStyle();
        boolean reducedTransparency =
                a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        skipCountdownPill = new SkipCountdownPill(a, true);
        skipCountdownPill.setReducedTransparency(reducedTransparency);
        skipCountdownPill.setPlaybackGuard(this::canRunSkipCountdown);
        skipCountdownPill.setTouchInteractionHook(
                () -> {
                });
        skipCountdownPill.setSilentDismissListener(
                wasIntro -> {
                    if (!wasIntro && !outroSkipCancelledForEpisode) {
                        // Allow TV outro skip to cleanly re-evaluate when foreground playback
                        // resumes after pause/call/background without marking user-cancelled.
                        markerTail.reset();
                    }
                });
        skipCountdownPill.setCallbacks(
                new SkipCountdownPill.Callbacks() {
                    @Override
                    public void onSkipExecute(boolean intro, int targetPositionMs) {
                        if (intro) pendingIntroSkipMs = 0;
                        executeSkipAction(intro, targetPositionMs);
                    }

                    @Override
                    public void onCancelled(boolean intro) {
                        if (intro) {
                            pendingIntroSkipMs = 0;
                        } else {
                            outroSkipCancelledForEpisode = true;
                        }
                    }

                    @Override
                    public void onTvDialogStateChanged(boolean open) {
                        if (open) {
                            dialogOpen = true;
                            hideButtonTooltip(true);
                        } else if (activeDialog == null || !activeDialog.isShowing()) {
                            dialogOpen = false;
                            if (a.isTvDevice()) {
                                View curFocus = a.getCurrentFocus();
                                boolean focusStillOnSkip =
                                        curFocus == null
                                                || curFocus == skipCountdownPill
                                                || (curFocus.getParent() != null
                                                        && curFocus.getParent().getParent()
                                                                == skipCountdownPill);
                                if (focusStillOnSkip) {
                                    if (a.controlsVisible) {
                                        if (timeline != null) timeline.requestFocus();
                                    } else if (a.root != null) {
                                        a.root.requestFocus();
                                    }
                                }
                                if (a.controlsVisible && a.playing) {
                                    a.scheduleHide();
                                }
                            }
                        }
                    }

                    @Override
                    public void onTvMediaKey(int keyCode) {
                        if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                                || (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && !a.playing)
                                || (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && a.playing)) {
                            a.togglePlayback();
                        }
                        a.showControls(true);
                    }

                    @Override
                    public void onTvMenuKey() {
                        a.showControls(true);
                        focusPrimaryAction();
                    }
                });
        FrameLayout.LayoutParams skipLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        skipLp.rightMargin = a.dp(36);
        skipLp.bottomMargin = a.dp(96);
        a.playbackLayer.addView(skipCountdownPill, skipLp);

        introSkipUndoPill = new LinearLayout(a);
        introSkipUndoPill.setOrientation(LinearLayout.HORIZONTAL);
        introSkipUndoPill.setGravity(Gravity.CENTER_VERTICAL);
        introSkipUndoPill.setFocusable(false);
        introSkipUndoPill.setFocusableInTouchMode(false);
        introSkipUndoPill.setClickable(true);
        introSkipUndoPill.setVisibility(View.GONE);
        introSkipUndoPill.setPadding(a.dp(16), a.dp(9), a.dp(16), a.dp(9));
        android.graphics.drawable.GradientDrawable undoBg =
                new android.graphics.drawable.GradientDrawable();
        undoBg.setColor(reducedTransparency ? 0xCC12161E : 0x6610141C);
        undoBg.setCornerRadius(a.dp(20));
        undoBg.setStroke(Math.max(1, a.dp(0.85f)), 0x33FFFFFF);
        introSkipUndoPill.setBackground(undoBg);
        introSkipUndoLabel = new TextView(a);
        introSkipUndoLabel.setTextColor(0xE8F5F7FA);
        introSkipUndoLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        introSkipUndoLabel.setSingleLine(true);
        introSkipUndoLabel.setText(
                a.isTvDevice() ? "已跳过片头 · 按 OK 从头看" : "已跳过片头 · 点此从头看");
        introSkipUndoPill.addView(introSkipUndoLabel);
        introSkipUndoPill.setOnClickListener(undoView -> undoAutoIntroSkipToStart());
        FrameLayout.LayoutParams undoLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        undoLp.rightMargin = a.dp(36);
        undoLp.bottomMargin = a.dp(96);
        a.playbackLayer.addView(introSkipUndoPill, undoLp);

        sleepWarningPill =
                new SleepTimerSheet.WarningPill(
                        a,
                        a.isTvDevice(),
                        () -> {
                            SESSION_SLEEP_TIMER.extend15Minutes(
                                    android.os.SystemClock.elapsedRealtime());
                            hideSleepWarning();
                            if (a.playerChrome != null) {
                                a.playerChrome.syncSleepHudPill(
                                        android.os.SystemClock.elapsedRealtime());
                            }
                            a.toast("定时关闭已延长 15 分钟");
                        },
                        () -> {
                            SESSION_SLEEP_TIMER.cancel();
                            hideSleepWarning();
                            if (a.playerChrome != null) a.playerChrome.syncSleepHudPill(0L);
                            a.toast("已取消定时关闭");
                        });
        sleepWarningPill.setReducedTransparency(reducedTransparency);
        sleepWarningPill.setTouchInteractionHook(
                () -> {
                });
        FrameLayout.LayoutParams sleepLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        int initialSafeTop = a.playerChrome != null ? a.playerChrome.windowInsets.top : 0;
        sleepLp.topMargin =
                SleepTimerSheet.computeWarningTopMarginPx(
                        a.isTvDevice(),
                        initialSafeTop,
                        a.getResources().getDisplayMetrics().density);
        a.playbackLayer.addView(sleepWarningPill, sleepLp);

        timeline = new SeekBar(a);
        seekPreviewPreference =
                a.isTvDevice()
                        ? new TvSeekPreviewPreference(a.prefs, this::setSeekPreviewEnabled)
                        : null;
        timeline.setTag("timeline");
        timeline.setBackgroundColor(Color.TRANSPARENT);
        UiCompat.setDefaultFocusHighlightEnabled(timeline, false);
        timeline.setFocusable(true);
        if (a.isTvDevice()) {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                timeline.setMinHeight(0);
            }
            timeline.setMinimumHeight(0);
            styleModernTimeline(false);
            timeline.setOnFocusChangeListener((focusedView, f) -> styleModernTimeline(f));
            timeline.setKeyProgressIncrement(15000);
            progress.addView(
                    timeline,
                    new LinearLayout.LayoutParams(-1, PlayerChrome.vp(a, modernTv ? 15 : 18)));
        }
        if (a.isTvDevice()) {
            // SeekBar reports ACTION_CANCEL through the same stop callback as ACTION_UP.
            timeline.setOnTouchListener(
                    (view, event) -> {
                        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN)
                            sliderCancelled = false;
                        if (event.getActionMasked() == android.view.MotionEvent.ACTION_CANCEL) {
                            sliderCancelled = true;
                            cancelSeekPreview();
                        }
                        return false;
                    });
        }
        timeline.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
                    public void onStartTrackingTouch(SeekBar b) {
                        sliderSeeking = true;
                        onDanmuSeekInitiated();
                        a.finishSeek(false);
                        if (a.prepared && a.player != null)
                            updateTouchSeekPreview(b.getProgress(), a.player.getDuration());
                        a.scheduleHide();
                    }

                    public void onStopTrackingTouch(SeekBar b) {
                        boolean wasDragging = sliderSeeking;
                        sliderSeeking = false;
                        cancelSeekPreview();
                        boolean commit = !sliderCancelled;
                        sliderCancelled = false;
                        if (wasDragging && commit && a.prepared && a.player != null) {
                            int target = b.getProgress();
                            if (communityIntroSec > 5 && target < communityIntroSec * 1000 - 2000) {
                                introAutoSkipCancelledForEpisode = true;
                            }
                            recordUserSeek(target);
                            a.player.seekTo(target);
                            if (a.playClock != null && a.player.getDuration() > 0) {
                                a.playClock.setText(
                                        PlaybackController.formatTime(target)
                                                + " / "
                                                + PlaybackController.formatTime(
                                                        a.player.getDuration()));
                            }
                        } else if (wasDragging) {
                            onDanmuSeekSettled(
                                    a.player != null && a.prepared
                                            ? a.player.getCurrentPosition()
                                            : 0L);
                        }
                        a.scheduleHide();
                    }

                    public void onProgressChanged(SeekBar b, int position, boolean user) {
                        if (user && a.prepared && a.player != null) {
                            if (sliderSeeking) {
                                updateTouchSeekPreview(position, a.player.getDuration());
                                if (a.playClock != null && a.player.getDuration() > 0) {
                                    a.playClock.setText(
                                            PlaybackController.formatTime(position)
                                                    + " / "
                                                    + PlaybackController.formatTime(
                                                            a.player.getDuration()));
                                }
                            } else {
                                if (communityIntroSec > 5 && position < communityIntroSec * 1000 - 2000) {
                                    introAutoSkipCancelledForEpisode = true;
                                }
                                recordUserSeek(position);
                                a.player.seekTo(position);
                            }
                            a.scheduleHide();
                        }
                    }
                });
        boolean mobileLandscape = false;
        currentMobileLandscape = mobileLandscape;
        LinearLayout row = a.row();
        boolean live = "live".equals(site.key);
        String savedToolbarOrder = a.prefs != null ? TvPlayerToolbarOrder.saved(a.prefs, live) : "";
        if (a.isTvDevice()) {
            populateTvToolbarButtons(row, savedToolbarOrder, live);
        }
        timeline.setId(UiCompat.generateViewId());
        List<Button> all = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (child instanceof Button) all.add((Button) child);
        }
        for (Button b : all) b.setId(UiCompat.generateViewId());
        
        rebuildToolDock(mobileLandscape);
        initButtonTooltip();
        updateLabels();
    }

    private void populateTvToolbarButtons(
            LinearLayout row, String savedToolbarOrder, boolean live) {
        KinoPlaybackToolbarController.populateTvToolbarButtons(this, row, savedToolbarOrder, live);
    }

    /** Rebuilds the TV toolbar buttons in-place after custom order changes without interrupting playback. */
    void rebuildTvToolbarFromPrefs() {
        KinoPlaybackToolbarController.rebuildTvToolbarFromPrefs(this);
    }

    private void initButtonTooltip() {
        KinoPlaybackToolbarController.initButtonTooltip(this);
    }

    float effectivePlaybackSpeed() {
        if (site != null && "live".equals(site.key)) return 1.0f;
        if (a != null) {
            return TV_DRAMA_SPEED_SESSION.getSpeedForDrama(site, video);
        }
        return a != null && a.prefs != null ? a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) : 1f;
    }

    void showButtonTooltip(final Button anchor, final String key) {
        KinoPlaybackToolbarController.showButtonTooltip(this, anchor, key);
    }

    void hideButtonTooltip(boolean immediate) {
        KinoPlaybackToolbarController.hideButtonTooltip(this, immediate);
    }

    void refreshTooltipForCurrentFocus() {
        KinoPlaybackToolbarController.refreshTooltipForCurrentFocus(this);
    }

    private void setSeekPreviewEnabled(boolean enabled) {
        if (enabled) {
            seekPreviewAnchor = new TvSeekPreviewAnchor(a, timeline);
            seekFramePreview = TvSeekFramePreview.create(a, site, resolved, seekPreviewAnchor);
        } else {
            if (seekFramePreview != null) seekFramePreview.close();
            if (seekPreviewAnchor != null) seekPreviewAnchor.close();
            seekFramePreview = null;
            seekPreviewAnchor = null;
        }
    }

    void updateRemoteSeekPreview(SeekGesture gesture) {
        if (seekPreviewAnchor != null) seekPreviewAnchor.update(gesture.target, gesture.duration);
        if (seekFramePreview != null) seekFramePreview.requestRemote(gesture);
    }

    void settleSeekPreview(int target, int duration) {
        if (seekFramePreview != null) seekFramePreview.settle(target, duration);
        else if (seekPreviewAnchor != null) seekPreviewAnchor.end();
    }

    void cancelCommittedSeekPreview() {
        if (seekFramePreview != null) seekFramePreview.endCommit();
    }

    void updateTouchSeekPreview(int target, int duration) {
        if (seekPreviewAnchor != null) seekPreviewAnchor.update(target, duration);
        if (seekFramePreview != null) seekFramePreview.request(target, duration);
    }

    void cancelSeekPreview() {
        if (seekPreviewAnchor != null) seekPreviewAnchor.end();
        if (seekFramePreview != null) seekFramePreview.cancel();
    }

    private void styleModernTimeline(boolean focused) {
        styleTvTimeline(a, timeline, focused);
    }

    static void styleTvTimeline(MainActivity a, SeekBar timeline, boolean focused) {
        KinoPlaybackToolbarController.styleTvTimeline(a, timeline, focused);
    }

    void refreshPlayPauseGlyph() {
        KinoPlaybackToolbarController.refreshPlayPauseGlyph(this);
    }

    void focusPrimaryAction() {
        KinoPlaybackToolbarController.focusPrimaryAction(this);
    }

    void restoreToolbarFocusAfterSubmenu() {
        KinoPlaybackToolbarController.restoreToolbarFocusAfterSubmenu(this);
    }

    void syncModernActionVisibility() {
        KinoPlaybackToolbarController.syncModernActionVisibility(this);
    }

    void relayout(boolean mobileLandscape) {
        KinoPlaybackToolbarController.relayout(this, mobileLandscape);
    }

    private void rebuildToolDock(boolean mobileLandscape) {
        KinoPlaybackToolbarController.rebuildToolDock(this, mobileLandscape);
    }

    void registerHiddenAction(String key, Runnable action) {
        KinoPlaybackToolbarController.registerHiddenAction(this, key, action);
    }

    Button addModernIcon(
            LinearLayout row, String label, String key, int iconKind, Runnable action) {
        return KinoPlaybackToolbarController.addModernIcon(this, row, label, key, iconKind, action);
    }

    Button add(LinearLayout row, String title, String key, Runnable action) {
        return KinoPlaybackToolbarController.addClassicButton(this, row, title, key, action);
    }

    int lineIndex() {
        return a.activeLine == null ? -1 : video.lines.indexOf(a.activeLine);
    }

    int episodeIndex() {
        if (a.activeLine == null || a.activeLine.episodes == null || a.activeEpisode == null) {
            return -1;
        }
        int exact = a.activeLine.episodes.indexOf(a.activeEpisode);
        if (exact >= 0) return exact;
        String activeUrl = a.activeEpisode.url == null ? "" : a.activeEpisode.url.trim();
        String activeName = a.activeEpisode.name == null ? "" : a.activeEpisode.name.trim();
        for (int i = 0; i < a.activeLine.episodes.size(); i++) {
            Cms.Episode cand = a.activeLine.episodes.get(i);
            if (cand == null) continue;
            String cUrl = cand.url == null ? "" : cand.url.trim();
            String cName = cand.name == null ? "" : cand.name.trim();
            if (!activeUrl.isEmpty()
                    && activeUrl.equals(cUrl)
                    && (activeName.isEmpty() || activeName.equals(cName))) {
                return i;
            }
        }
        if (!activeName.isEmpty()) {
            for (int i = 0; i < a.activeLine.episodes.size(); i++) {
                Cms.Episode cand = a.activeLine.episodes.get(i);
                if (cand == null) continue;
                String cName = cand.name == null ? "" : cand.name.trim();
                if (activeName.equals(cName)) {
                    return i;
                }
            }
        }
        return -1;
    }

    boolean hasAlternativeLines() {
        if ("live".equals(site.key)) {
            if (a.liveSession != null
                    && a.liveSession.index >= 0
                    && a.liveSession.index < a.liveSession.channels.size()) {
                LiveCatalog.Channel ch = a.liveSession.channels.get(a.liveSession.index);
                if (ch != null && ch.streams != null && ch.streams.size() > 1) return true;
            }
        }
        if (video != null && video.lines != null && video.lines.size() > 1) return true;
        org.json.JSONArray qualities =
                resolved != null && resolved.media != null
                        ? resolved.media.optJSONArray("qualities")
                        : null;
        return qualities != null && qualities.length() > 1;
    }

    void openLinePickerFromError(View anchorView) {
        if (anchorView != null) {
            menuAnchor = anchorView;
        }
        if ("live".equals(site.key)) {
            a.chooseLiveStream();
        } else {
            chooseLine();
        }
    }

    void choose(String title, String[] labels, int selected, PlayerBubble.IntAction action) {
        showBubble(title, labels, selected, action, "", null);
    }

    void choose(
            String title,
            String[] labels,
            int selected,
            PlayerBubble.IntAction action,
            Runnable onCancelBack) {
        showBubble(title, labels, selected, action, "", onCancelBack);
    }

    void message(String text) {
        showBubble("播放提示", new String[] {"完成"}, -1, i -> {}, text, null);
    }

    void message(String text, Runnable onCancelBack) {
        showBubble("播放提示", new String[] {"完成"}, -1, i -> {}, text, onCancelBack);
    }

    void showBubble(
            String title,
            String[] labels,
            int selected,
            PlayerBubble.IntAction action,
            String message) {
        showBubble(title, labels, selected, action, message, null);
    }

    void showBubble(
            String title,
            String[] labels,
            int selected,
            PlayerBubble.IntAction action,
            String message,
            Runnable onCancelBack) {
        List<PlayerBubble.Row> rows = new ArrayList<>(labels.length);
        for (int i = 0; i < labels.length; i++) {
            String raw = labels[i] == null ? "" : labels[i];
            boolean checked = (i == selected) || raw.startsWith("✓");
            rows.add(PlayerBubble.Row.item(i, raw, checked));
        }
        showStructuredBubble(title, "", rows, selected, action, message, false, onCancelBack);
    }

    void showStructuredBubble(
            String title,
            String statusBanner,
            List<PlayerBubble.Row> rows,
            int initialFocusActionIndex,
            PlayerBubble.IntAction action,
            String message,
            boolean forceShowHeading,
            Runnable onCancelBack) {
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        if (skipCountdownPill != null) {
            skipCountdownPill.dismissSilently();
        }
        hideIntroSkipUndoBanner();
        if (menuAnchor == null || !UiCompat.isAttached(menuAnchor))
            menuAnchor = buttons.get("more");
        dialogOpen = true;
        hideButtonTooltip(true);
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls);
        final Dialog[] holder = new Dialog[1];
        holder[0] =
                PlayerBubble.showStructured(
                        a,
                        menuAnchor,
                        title,
                        statusBanner,
                        rows,
                        initialFocusActionIndex,
                        action,
                        () -> {
                            if (activeDialog == holder[0]) {
                                activeDialog = null;
                                dialogOpen = false;
                                a.scheduleHide();
                                if (a.ui != null) {
                                    a.ui.post(
                                            () -> {
                                                if (a.playbackControls == this && !dialogOpen) {
                                                    restoreToolbarFocusAfterSubmenu();
                                                    refreshTooltipForCurrentFocus();
                                                }
                                            });
                                }
                            }
                        },
                        message,
                        forceShowHeading,
                        onCancelBack);
        activeDialog = holder[0];
    }

    static final int EPISODE_GROUP_SIZE = 50;

    private String[] buildEpisodePickerLabels(Cms.Line line, int start, int count) {
        String[] labels = new String[count];
        TvSeriesScraper.ScrapedLine scraped = null;
        boolean hasOverrideOrScrambled = false;
        if (a != null && a.isTvDevice() && line != null && line.episodes != null) {
            SeriesScrapeStore.OverrideRecord ov =
                    SeriesScrapeStore.load(
                            a,
                            site != null && site.key != null ? site.key : "",
                            video != null && video.id != null ? video.id : "",
                            video != null && video.title != null ? video.title : "");
            scraped =
                    TvSeriesScraper.scrapeLine(
                            video != null ? video.title : "",
                            line.name != null ? line.name : "",
                            line.episodes,
                            ov);
            hasOverrideOrScrambled = ov != null || scraped.sourceOrderScrambled;
        }
        for (int i = 0; i < count; i++) {
            int epIdx = start + i;
            Cms.Episode ep = line.episodes.get(epIdx);
            if (scraped != null) {
                TvSeriesScraper.ScrapedEpisode item = scraped.atSourceIndex(epIdx);
                if (item != null) {
                    labels[i] =
                            TvSeriesScraper.formatGridEpisodeLabel(
                                    item, false, hasOverrideOrScrambled);
                    continue;
                }
            }
            labels[i] = ep != null && ep.name != null ? ep.name : "";
        }
        return labels;
    }

    void chooseEpisodes() {
        int l = lineIndex();
        if (l < 0) {
            message("此内容没有可切换的剧集。");
            return;
        }
        Cms.Line line = video.lines.get(l);
        int total = line.episodes.size();
        int current = episodeIndex();
        if (total > 0 && a.prefs.getBoolean(Prefs.TV_EPISODE_CARDS, true)) {
            int page =
                    EpisodeSelection.pageFor(
                            Math.max(0, current),
                            total,
                            a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false));
            dialogOpen = true;
            TvDetailHost.showEpisodesDialog(
                    a,
                    site,
                    video,
                    l,
                    page,
                    () -> {
                        dialogOpen = false;
                        if (a.playbackControls == this) {
                            restoreToolbarFocusAfterSubmenu();
                            a.scheduleHide();
                        }
                    });
            return;
        }
        if (total <= EPISODE_GROUP_SIZE) {
            String[] labels = buildEpisodePickerLabels(line, 0, total);
            choose(
                    line.name + " · 选集",
                    labels,
                    current,
                    i -> {
                        markSleepTimerInPlaceSwitch();
                        a.changeEpisode(site, video, line, line.episodes.get(i), 0);
                    });
            return;
        }
        int page = EpisodeSelection.pageFor(Math.max(0, current), total, false);
        chooseEpisodePage(line, page);
    }

    void chooseEpisodePage(Cms.Line line, int page) {
        int total = line.episodes.size();
        int groups = Math.max(1, (total + EPISODE_GROUP_SIZE - 1) / EPISODE_GROUP_SIZE);
        int safePage = Math.max(0, Math.min(page, groups - 1));
        int start = safePage * EPISODE_GROUP_SIZE;
        int end = Math.min(total, start + EPISODE_GROUP_SIZE);
        int count = end - start;
        String[] epLabels = buildEpisodePickerLabels(line, start, count);
        String[] labels = new String[count + 1];
        labels[0] = "切换选集分组（当前 " + (start + 1) + "-" + end + " / 共 " + total + " 集）";
        int current = episodeIndex();
        int selected = 0;
        for (int i = 0; i < count; i++) {
            int epIndex = start + i;
            labels[i + 1] = epLabels[i];
            if (epIndex == current) selected = i + 1;
        }
        choose(
                line.name + " · 选集 (" + (start + 1) + "-" + end + ")",
                labels,
                selected,
                i -> {
                    if (i == 0) {
                        chooseEpisodeGroupList(line, safePage);
                    } else {
                        int target = start + (i - 1);
                        if (target >= 0 && target < total) {
                            markSleepTimerInPlaceSwitch();
                            a.changeEpisode(site, video, line, line.episodes.get(target), 0);
                        }
                    }
                });
    }

    void chooseEpisodeGroupList(Cms.Line line, int currentGroup) {
        int total = line.episodes.size();
        int groups = Math.max(1, (total + EPISODE_GROUP_SIZE - 1) / EPISODE_GROUP_SIZE);
        String[] groupLabels = new String[groups];
        for (int g = 0; g < groups; g++) {
            int gStart = g * EPISODE_GROUP_SIZE + 1;
            int gEnd = Math.min(total, (g + 1) * EPISODE_GROUP_SIZE);
            groupLabels[g] = "第 " + gStart + " - " + gEnd + " 集";
        }
        choose(line.name + " · 选择分组", groupLabels, currentGroup, g -> chooseEpisodePage(line, g));
    }

    void chooseLine() {
        chooseLine(null);
    }

    void chooseLine(Runnable onCancelBack) {
        if (site != null && !"live".equals(site.key)) {
            TvInPlayerSourceSwitcher.chooseLineOrSource(a, this, onCancelBack);
            return;
        }
        org.json.JSONArray qualities =
                resolved != null && resolved.media != null
                        ? resolved.media.optJSONArray("qualities")
                        : null;
        int qCount = qualities != null && qualities.length() > 1 ? qualities.length() : 0;
        List<String> videoTracks =
                (a.player != null && a.prepared)
                        ? a.player.trackLabels(2)
                        : Collections.emptyList();
        int vTrackMenuCount = videoTracks.size() > 1 ? videoTracks.size() + 1 : 0;
        boolean isLiveMode = "live".equals(site.key);
        boolean canCrossSearch =
                video != null
                        && video.title != null
                        && !video.title.trim().isEmpty()
                        && !isLiveMode;
        boolean canEpg = isLiveMode && a.liveSession != null && a.liveSession.index >= 0;
        int lineCount = video != null && video.lines != null ? video.lines.size() : 0;
        if (lineCount == 0 && qCount == 0 && vTrackMenuCount == 0 && !canCrossSearch && !canEpg) {
            message("此内容只有当前地址。", onCancelBack);
            return;
        }
        int groupCount =
                (lineCount > 0 ? 1 : 0)
                        + ((qCount > 0 || vTrackMenuCount > 0) ? 1 : 0)
                        + (canEpg ? 1 : 0)
                        + (canCrossSearch ? 1 : 0);
        boolean useHeaders = groupCount > 1;
        List<PlayerBubble.Row> rows = new ArrayList<>();
        int nextActionIdx = 0;

        // 1. 本片可选线路 first (active line marked and focused on open)
        final int curLineIdx = lineIndex();
        final int lineStart = nextActionIdx;
        if (lineCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("本片线路"));
            for (int i = 0; i < lineCount; i++) {
                boolean active = (i == curLineIdx);
                String name = video.lines.get(i).name;
                rows.add(
                        PlayerBubble.Row.item(
                                nextActionIdx++, active ? (name + "（当前）") : name, active));
            }
        }

        // 2. 清晰度与视频轨 second
        final int qStart = nextActionIdx;
        int currentQualityIdx =
                resolved != null && resolved.media != null
                        ? resolved.media.optInt("_qualityIdx", 0)
                        : 0;
        if (qCount > 0 || vTrackMenuCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("清晰度 / 视频轨"));
        }
        String qPrefix = isLiveMode ? "直播源 · " : "画质 · ";
        for (int q = 0; q < qCount; q++) {
            org.json.JSONObject qObj = qualities.optJSONObject(q);
            String qName = qObj != null ? qObj.optString("name", "线路 " + (q + 1)) : "线路 " + (q + 1);
            boolean activeQ = (q == currentQualityIdx);
            rows.add(
                    PlayerBubble.Row.item(
                            nextActionIdx++, qPrefix + qName + (activeQ ? "（当前）" : ""), activeQ));
        }
        final int vTrackStart = nextActionIdx;
        if (vTrackMenuCount > 0) {
            boolean anyChecked = false;
            for (String vt : videoTracks) {
                if (vt != null && vt.startsWith("✓")) {
                    anyChecked = true;
                    break;
                }
            }
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · 自动优选画质", !anyChecked));
            for (String vt : videoTracks) {
                boolean checked = vt != null && vt.startsWith("✓");
                String clean = vt == null ? "" : vt.replaceFirst("^✓\\s*", "");
                rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · " + clean, checked));
            }
        }

        final int epgIndex = canEpg ? nextActionIdx : -1;
        if (canEpg) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("直播节目单"));
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "节目单与回看 (EPG)", false));
        }

        // 3. 搜索同名其他片源 at bottom
        final int crossSearchIndex = canCrossSearch ? nextActionIdx : -1;
        if (canCrossSearch) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("其他片源"));
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "搜索同名其他片源 · " + video.title, false));
        }

        int initialFocus;
        if (lineCount > 0) {
            initialFocus = lineStart + Math.max(0, Math.min(lineCount - 1, curLineIdx));
        } else if (qCount > 0) {
            initialFocus = qStart + Math.max(0, Math.min(qCount - 1, currentQualityIdx));
        } else if (vTrackMenuCount > 0) {
            initialFocus = vTrackStart;
        } else {
            initialFocus = 0;
        }

        final int finalVTrackMenuCount = vTrackMenuCount;
        final int finalQCount = qCount;
        final org.json.JSONArray finalQualities = qualities;
        String panelTitle =
                (lineCount > 0 && (qCount > 0 || vTrackMenuCount > 0))
                        ? "线路 / 画质"
                        : (lineCount > 0
                                ? "线路"
                                : (qCount > 0 || vTrackMenuCount > 0 ? "清晰度 / 画质" : "片源"));
        showStructuredBubble(
                panelTitle,
                "",
                rows,
                initialFocus,
                i -> {
                    if (epgIndex >= 0 && i == epgIndex) {
                        LiveController.showEpgAndCatchupDialog(a);
                        return;
                    }
                    if (crossSearchIndex >= 0 && i == crossSearchIndex) {
                        clearSleepTimerOnLeave();
                        a.leavePlayback();
                        a.crossSearch(Cms.searchTitle(video));
                        return;
                    }
                    if (finalVTrackMenuCount > 0
                            && i >= vTrackStart
                            && i < vTrackStart + finalVTrackMenuCount) {
                        int vtChoice = i - vTrackStart;
                        if (a.player != null && a.prepared) {
                            a.player.selectTrack(2, vtChoice == 0 ? -1 : vtChoice - 1);
                            a.toast(vtChoice == 0 ? "已切换为自动优选画质" : "已锁定所选视频画质轨道");
                        }
                        return;
                    }
                    int qChoice = i - qStart;
                    if (qChoice >= 0 && qChoice < finalQCount && finalQualities != null) {
                        org.json.JSONObject qObj = finalQualities.optJSONObject(qChoice);
                        if (qObj != null) {
                            String nextUrl = qObj.optString("url", "");
                            if (!nextUrl.isEmpty()) {
                                try {
                                    resolved.media.put("_qualityIdx", qChoice);
                                } catch (Exception ignored) {
                                }
                                PlaybackController.applyCandidateHeaders(site, resolved, qObj);
                                a.resumeAt =
                                        !isLiveMode && a.prepared && a.player != null
                                                ? a.player.getCurrentPosition()
                                                : 0;
                                markSleepTimerInPlaceSwitch();
                                if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
                                    LiveController.playEmbyLiveAsync(
                                            a, site, video, resolved, nextUrl);
                                } else {
                                    resolved.url = LocalProxy.rewrite(nextUrl);
                                    a.playerPage(site, video, resolved);
                                }
                            }
                        }
                        return;
                    }
                    int lineIdx = i - lineStart;
                    if (lineIdx >= 0 && lineIdx < lineCount) {
                        Cms.Line line = video.lines.get(lineIdx);
                        if (!line.episodes.isEmpty()) {
                            Cms.Episode prevEp =
                                    a.activeEpisode != null ? a.activeEpisode : resolved;
                            SeriesScrapeStore.OverrideRecord ov =
                                    SeriesScrapeStore.load(
                                            a, site != null ? site.key : "", video.id, video.title);
                            Cms.Episode matched =
                                    TvSeriesScraper.findMatchingEpisodeAcrossLines(
                                            video.title, line, a.activeLine, prevEp, ov);
                            if (matched == null) {
                                int n =
                                        Math.min(
                                                Math.max(0, episodeIndex()),
                                                line.episodes.size() - 1);
                                matched = line.episodes.get(n);
                            }
                            String prevName =
                                    prevEp != null && prevEp.name != null ? prevEp.name.trim() : "";
                            String nextName =
                                    matched != null && matched.name != null
                                            ? matched.name.trim()
                                            : "";
                            if (!nextName.isEmpty() && !nextName.equalsIgnoreCase(prevName)) {
                                a.toast("已切至 " + line.name + " · " + nextName);
                            }
                            int resumePos =
                                    !isLiveMode && a.prepared && a.player != null
                                            ? a.player.getCurrentPosition()
                                            : 0;
                            markSleepTimerInPlaceSwitch();
                            a.changeEpisode(site, video, line, matched, resumePos);
                        }
                    }
                },
                "",
                true,
                onCancelBack);
    }

    boolean hasAdjacentEpisode(int direction) {
        return peekAdjacentEpisode(direction) != null;
    }

    String peekAdjacentEpisodeName(int direction) {
        Cms.Episode next = peekAdjacentEpisode(direction);
        return next != null && next.name != null ? next.name.trim() : "";
    }

    private Cms.Episode peekAdjacentEpisode(int direction) {
        int i = episodeIndex(), l = lineIndex();
        if (l < 0 || i < 0 || video == null || video.lines == null || l >= video.lines.size()) {
            return null;
        }
        Cms.Line line = video.lines.get(l);
        if (line == null || line.episodes == null || line.episodes.isEmpty()) return null;
        int next = i + direction;
        if (a.prefs != null && a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 2) {
            next = (next + line.episodes.size()) % line.episodes.size();
        }
        if (next < 0 || next >= line.episodes.size()) return null;
        return line.episodes.get(next);
    }

    boolean isSkipCountdownActive() {
        return skipCountdownPill != null && skipCountdownPill.isActive();
    }

    private void showIntroSkipUndoBanner() {
        if (a == null || a.miniMode || introSkipUndoPill == null || introSkipUndoLabel == null) {
            return;
        }
        if (a.ui != null) {
            a.ui.removeCallbacks(hideIntroSkipUndoRunnable);
        }
        boolean returnToColdOpenEnd = introSkipUndoReturnMs > 0;
        String rangeSuffix =
                (communityIntroSec > communityIntroStartSec + 3 && getVideoIntro(a, site, video) <= 0)
                        ? (" " + TvCommunitySkipClient.formatRange(communityIntroStartSec, communityIntroSec))
                        : "";
        introSkipUndoLabel.setText(
                a.isTvDevice()
                        ? (returnToColdOpenEnd
                                ? ("已跳过片头" + rangeSuffix + " · 3 秒内按 OK 返回")
                                : ("已跳过片头" + rangeSuffix + " · 3 秒内按 OK 从头看"))
                        : (returnToColdOpenEnd
                                ? ("已跳过片头" + rangeSuffix + " · 点此返回")
                                : ("已跳过片头" + rangeSuffix + " · 点此从头看")));
        introSkipUndoPill.setVisibility(View.VISIBLE);
        introSkipUndoPill.bringToFront();
        introSkipUndoUntilUptimeMs =
                android.os.SystemClock.uptimeMillis() + INTRO_SKIP_UNDO_WINDOW_MS;
        if (a.ui != null) {
            a.ui.postDelayed(hideIntroSkipUndoRunnable, INTRO_SKIP_UNDO_WINDOW_MS);
        }
    }

    void hideIntroSkipUndoBanner() {
        introSkipUndoUntilUptimeMs = 0L;
        if (a != null && a.ui != null) {
            a.ui.removeCallbacks(hideIntroSkipUndoRunnable);
        }
        if (introSkipUndoPill != null) {
            introSkipUndoPill.setVisibility(View.GONE);
        }
    }

    boolean isIntroSkipUndoActive() {
        return introSkipUndoPill != null
                && introSkipUndoPill.getVisibility() == View.VISIBLE
                && introSkipUndoUntilUptimeMs > 0L
                && android.os.SystemClock.uptimeMillis() <= introSkipUndoUntilUptimeMs
                && a != null
                && a.prepared
                && a.player != null;
    }

    boolean tryUndoAutoIntroSkipOnOk() {
        if (!isIntroSkipUndoActive()) return false;
        undoAutoIntroSkipToStart();
        return true;
    }

    private void undoAutoIntroSkipToStart() {
        hideIntroSkipUndoBanner();
        introAutoSkipCancelledForEpisode = true;
        pendingIntroSkipMs = 0;
        if (a == null || a.player == null || !a.prepared) return;
        int returnMs = Math.max(0, introSkipUndoReturnMs);
        introSkipUndoReturnMs = 0;
        recordUserSeek(returnMs);
        a.player.seekTo(returnMs);
        if (!a.player.isPlaying()) {
            a.player.start();
            a.playing = true;
        }
        a.toast(returnMs > 0 ? "已返回片头起点" : "已从头播放片头");
    }

    private boolean hasNextEpisode() {
        int i = episodeIndex(), l = lineIndex();
        if (l < 0 || i < 0 || video == null || video.lines == null || l >= video.lines.size()) {
            return false;
        }
        Cms.Line line = video.lines.get(l);
        if (line == null || line.episodes == null || line.episodes.isEmpty()) return false;
        if (a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 2) return line.episodes.size() > 1;
        return i + 1 < line.episodes.size();
    }

    boolean step(int direction) {
        return step(direction, false);
    }

    private boolean step(int direction, boolean automatic) {
        int i = episodeIndex(), l = lineIndex();
        if (l < 0 || i < 0) return false;
        Cms.Line line = video.lines.get(l);
        int next = i + direction;
        if (a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 2)
            next = (next + line.episodes.size()) % line.episodes.size();
        if (next < 0 || next >= line.episodes.size()) return false;
        Cms.Episode targetEp = line.episodes.get(next);
        transitioning = true;
        resetEpisodeTransientState();
        markSleepTimerInPlaceSwitch();
        if (automatic && direction > 0) {
            String nextName = targetEp != null && targetEp.name != null ? targetEp.name.trim() : "";
            a.toast(nextName.isEmpty() ? "即将连播下一集" : ("即将连播下一集 · " + nextName));
        }
        PlaybackController.changeEpisode(a, site, video, line, targetEp, 0, automatic);
        return true;
    }

    void reload(boolean preserve) {
        int position =
                preserve && a.prepared && a.player != null ? a.player.getCurrentPosition() : 0;
        markSleepTimerInPlaceSwitch();
        if (a.activeLine != null && a.activeEpisode != null)
            a.changeEpisode(site, video, a.activeLine, a.activeEpisode, position);
        else {
            a.resumeAt = position;
            a.playerPage(site, video, resolved);
        }
    }

    void speed() {
        if (a.player == null) return;
        float[] speeds = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
        String[] labels = {"0.5×", "0.75×", "1.0×", "1.25×", "1.5×", "1.75×", "2.0×"};
        int current = 2;
        for (int i = 0; i < speeds.length; i++) if (speeds[i] == a.player.getSpeed()) current = i;
        choose(
                "播放倍速（仅当前剧连播有效）",
                labels,
                current,
                i -> {
                    if (a.player != null) a.player.setSpeed(speeds[i]);
                    onDanmuPlaySpeedChanged(speeds[i]);
                    if (a.isTvDevice()) {
                        TV_DRAMA_SPEED_SESSION.setSpeedForDrama(site, video, speeds[i]);
                        if (a.prefs != null
                                && Math.abs(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) - 1f) > 0.001f) {
                            a.prefs.edit().putFloat(Prefs.PLAY_SPEED, 1f).apply();
                        }
                    } else if (a.prefs != null) {
                        a.prefs.edit().putFloat(Prefs.PLAY_SPEED, speeds[i]).apply();
                    }
                    updateLabels();
                });
    }

    void aspect() {
        aspect(null);
    }

    void aspect(Runnable onCancelBack) {
        String[] labels = {"适应画面", "铺满屏幕", "16:9", "4:3", "裁切填充"};
        choose(
                "画面比例（以后播放沿用）",
                labels,
                a.prefs.getInt(Prefs.ASPECT, 0),
                i -> {
                    a.prefs.edit().putInt(Prefs.ASPECT, i).apply();
                    resize(videoWidth, videoHeight);
                    updateLabels();
                },
                onCancelBack);
    }

    void openExternalPlayer() {
        if (resolved == null
                || !Cms.isHttp(resolved.url)
                || resolved.media.optJSONObject("drm") != null
                || !resolved.media.optString("drmScheme", "").isEmpty()) {
            message("当前资源需要应用内播放");
            return;
        }
        android.net.Uri uri = android.net.Uri.parse(resolved.url);
        if (uri.getUserInfo() != null || uri.getQueryParameter("_mm_token") != null) {
            message("该资源使用应用内专用连接");
            return;
        }
        if (!resolved.headers.isEmpty()
                || (site != null
                        && !Cms.inheritedHeaders(site.api, resolved.url, site.headers).isEmpty())) {
            message("该线路需要专用请求头，请选择内置播放器");
            return;
        }
        android.content.Intent intent =
                new android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(uri, "video/*");
        if (intent.resolveActivity(a.getPackageManager()) == null) {
            message("电视上没有能打开此视频的其他播放器");
            return;
        }
        try {
            a.startActivity(android.content.Intent.createChooser(intent, "用其他播放器打开本集"));
            if (a.playing) a.togglePlayback();
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            message("所选播放器无法打开此资源");
        }
    }

    void engine() {
        engine(null);
    }

    void engine(Runnable onCancelBack) {
        int cur = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        final int[] vals = {0, 3, 2, 1};
        int selected = cur == 3 ? 1 : (cur == 2 ? 2 : (cur == 1 ? 3 : 0));
        choose(
                "播放器内核（以后播放沿用）",
                new String[] {
                    "Exo 播放器 (Media3 · 默认)",
                    "MPV 高画质内核 (libmpv · HDR / Anime4K / ASS)",
                    "IJK 兼容模式 (Media3 + FFmpeg)",
                    "系统播放器 (Android Native)",
                    "用电视上其他播放器打开本集"
                },
                selected,
                i -> {
                    if (i == vals.length) openExternalPlayer();
                    else if (i >= 0 && i < vals.length) {
                        a.prefs.edit().putInt(Prefs.PLAYER_ENGINE, vals[i]).apply();
                        updateLabels();
                        reload(true);
                    }
                },
                onCancelBack);
    }

    void output() {
        output(null);
    }

    void output(Runnable onCancelBack) {
        choose(
                "画面输出（以后播放沿用）",
                new String[] {"保真输出 · HDR 与流畅度优先", "兼容输出 · 支持应用内调色"},
                a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0),
                i -> {
                    a.prefs.edit().putInt(Prefs.VIDEO_OUTPUT, i).apply();
                    reload(true);
                },
                onCancelBack);
    }

    void decoder() {
        decoder(null);
    }

    void decoder(Runnable onCancelBack) {
        choose(
                "解码方式（以后播放沿用）",
                new String[] {"自动选择（默认）", "设备硬件解码", "软件解码优先（高分辨率可能较慢）"},
                a.prefs.getInt(Prefs.DECODER_MODE, 0),
                i -> {
                    a.prefs.edit().putInt(Prefs.DECODER_MODE, i).apply();
                    updateLabels();
                    reload(true);
                },
                onCancelBack);
    }

    void decoderMenu() {
        decoderMenu(null);
    }

    void decoderMenu(Runnable onCancelBack) {
        int decMode = a.prefs.getInt(Prefs.DECODER_MODE, 0);
        int engMode = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        int outMode = a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0);
        boolean anime4k = a.prefs.getBoolean(Prefs.ANIME4K_ENABLED, false);
        String engLabel =
                engMode == 3 ? "MPV" : (engMode == 2 ? "IJK" : (engMode == 1 ? "系统" : "Exo"));
        String[] items = {
            (engMode == 0 ? "✓ " : "") + "播放器内核 · Exo (Media3)",
            (engMode == 3 ? "✓ " : "") + "播放器内核 · MPV 高画质 (HDR / Anime4K / ASS)",
            (engMode == 2 ? "✓ " : "") + "播放器内核 · IJK 兼容模式 (Media3 + FFmpeg)",
            (engMode == 1 ? "✓ " : "") + "播放器内核 · 系统播放器",
            (decMode == 0 ? "✓ " : "") + "解码方式 · 自动解码（默认）",
            (decMode == 1 ? "✓ " : "") + "解码方式 · 设备硬件解码 (HW)",
            (decMode == 2 ? "✓ " : "") + "解码方式 · 软件解码优先 (SW)",
            "画面输出 · " + (outMode == 0 ? "保真输出 (HDR)" : "兼容输出 (调色)"),
            "Anime4K 实时超分 (MPV) · " + (anime4k ? "已开启" : "已关闭"),
            "用电视上其他播放器打开本集"
        };
        int curIdx = engMode == 3 ? 1 : (engMode == 2 ? 2 : (engMode == 1 ? 3 : 0));
        choose(
                "播放器与解码 (" + engLabel + " · 以后播放沿用)",
                items,
                curIdx,
                i -> {
                    if (i >= 0 && i <= 3) {
                        int nextEng = i == 1 ? 3 : (i == 2 ? 2 : (i == 3 ? 1 : 0));
                        a.prefs.edit().putInt(Prefs.PLAYER_ENGINE, nextEng).apply();
                        updateLabels();
                        reload(true);
                    } else if (i >= 4 && i <= 6) {
                        a.prefs.edit().putInt(Prefs.DECODER_MODE, i - 4).apply();
                        updateLabels();
                        reload(true);
                    } else if (i == 7) {
                        output(() -> decoderMenu(onCancelBack));
                    } else if (i == 8) {
                        a.prefs.edit().putBoolean(Prefs.ANIME4K_ENABLED, !anime4k).apply();
                        message(!anime4k ? "已开启 Anime4K 实时超分（MPV 内核生效）" : "已关闭 Anime4K 实时超分");
                        if (engMode == 3) reload(true);
                    } else if (i == 9) openExternalPlayer();
                },
                onCancelBack);
    }

    static String danmuServerSignature(DanmuSettingsPanel.DanmuConfig cfg) {
        return PlaybackDanmuController.danmuServerSignature(cfg);
    }

    static boolean shouldApplyAsyncMatchResult(
            DanmuSettingsPanel.DanmuConfig requestCfg, DanmuSettingsPanel.DanmuConfig latestCfg) {
        return PlaybackDanmuController.shouldApplyAsyncMatchResult(requestCfg, latestCfg);
    }

    static boolean shouldStartSegmentedSessionOnConfigUpdate(
            boolean enabled,
            String serverUrls,
            boolean hasActiveSegmentedSession,
            boolean hasLegacyLoadedDanmaku,
            String previousServerSignature,
            String nextServerSignature) {
        return PlaybackDanmuController.shouldStartSegmentedSessionOnConfigUpdate(
                enabled,
                serverUrls,
                hasActiveSegmentedSession,
                hasLegacyLoadedDanmaku,
                previousServerSignature,
                nextServerSignature);
    }

    private void startSegmentedDanmuSession(
            final DanmuSettingsPanel.DanmuConfig config, final boolean showUserFeedback) {
        danmuController.startSegmentedDanmuSession(config, showUserFeedback);
    }

    private void onDanmuConfigUpdated(DanmuSettingsPanel.DanmuConfig config) {
        danmuController.onDanmuConfigUpdated(config);
    }

    private DanmuSettingsPanel.DanmuConfig playbackDanmuConfig() {
        return danmuController.playbackDanmuConfig();
    }

    void openDanmuSettingsPanel() {
        danmuController.openDanmuSettingsPanel();
    }

    private void refreshDanmuBadgeIcon() {
        danmuController.refreshDanmuBadgeIcon();
    }

    void openManualDanmuSearchDialog(final Runnable onCancelBack) {
        danmuController.openManualDanmuSearchDialog(onCancelBack);
    }

    void bindManualDanmuCandidate(DanmuProvider.Candidate cand) {
        danmuController.bindManualDanmuCandidate(cand);
    }

    void danmaku() {
        danmuController.danmaku();
    }

    void danmaku(Runnable onCancelBack) {
        danmuController.danmaku(onCancelBack);
    }


    void soundEffect() {
        soundEffect(null);
    }

    private void applyPlayerAudioEffects(int preset, int boostDb) throws Exception {
        if (a.player == null) throw new IllegalStateException();
        boolean isMpv = a.player instanceof MpvPlayer;
        if (a.player.supportsInAppAudioEffects()) {
            effects.close();
            a.player.applyInAppAudioEffect(preset);
            a.player.applyInAppLoudnessBoost(boostDb);
            return;
        }
        if (isMpv) {
            effects.close();
            ((MpvPlayer) a.player).applyLoudnessBoost(boostDb);
            if (preset != 0) throw new IllegalStateException("MPV 引擎暂不使用系统音效接口");
            return;
        }
        if (PlaybackEffects.shouldUsePlatformAudioFx(false, false)) {
            effects.audio(a.player.getAudioSessionId(), preset);
            effects.applyLoudness(a.player.getAudioSessionId(), boostDb);
        }
    }

    private void warnIfTvSystemAudioMuted() {
        if (a.isCast() || tvMuteHintShownForEpisode) return;
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager)
                            a.getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return;
            int vol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            boolean muted =
                    android.os.Build.VERSION.SDK_INT >= 23
                            && am.isStreamMute(android.media.AudioManager.STREAM_MUSIC);
            if (muted || vol <= 0) {
                tvMuteHintShownForEpisode = true;
                a.toast("电视当前处于静音或音量为 0，请按遥控器音量+恢复声音");
            }
        } catch (Throwable ignored) {
        }
    }

    void soundEffect(Runnable onCancelBack) {
        choose(
                "音效（以后播放沿用）",
                new String[] {"原声", "影院", "人声清晰", "柔和低音"},
                a.prefs.getInt(Prefs.AUDIO_EFFECT, 0),
                i -> {
                    try {
                        int boost = a.prefs.getInt(Prefs.LOUDNESS_BOOST, 0);
                        applyPlayerAudioEffects(i, boost);
                        a.prefs.edit().putInt(Prefs.AUDIO_EFFECT, i).apply();
                    } catch (Exception error) {
                        message("这台设备当前音轨未提供可用音效接口。", onCancelBack);
                    }
                },
                onCancelBack);
    }

    void pictureEffect() {
        pictureEffect(null);
    }

    void pictureEffect(Runnable onCancelBack) {
        choose(
                "画面色彩（以后播放沿用）",
                new String[] {"原始画面", "明亮", "影院", "柔和"},
                a.prefs.getInt(Prefs.PICTURE_EFFECT, 0),
                i -> {
                    if (i > 0 && !surface.supportsPicture()) {
                        message(
                                "当前使用保真输出，保留原始色彩。需要应用内调色时，可在“播放器与解码”选择兼容输出；HDR 内容建议保持保真输出。",
                                onCancelBack);
                        return;
                    }
                    PlaybackEffects.picture(surface, i);
                    a.prefs.edit().putInt(Prefs.PICTURE_EFFECT, i).apply();
                },
                onCancelBack);
    }

    void close() {
        cancelSourceWarmup();
        if (seekPreviewPreference != null) seekPreviewPreference.close();
        cancelPendingSkipTap();
        hideButtonTooltip(true);
        if (buttonTooltip != null && buttonTooltip.getParent() instanceof ViewGroup) {
            ((ViewGroup) buttonTooltip.getParent()).removeView(buttonTooltip);
        }
        buttonTooltip = null;
        buttonTooltipBg = null;
        if (markerObservedPlayer != null) markerObservedPlayer.setOnSeekPositionListener(null);
        markerObservedPlayer = null;
        resetMarkers(); // Drop unidentified-media session markers with their owning player
        // controls.
        surface.setFrameAdvancing(false);
        if (activeDialog != null) {
            activeDialog.dismiss();
            activeDialog = null;
        }
        if (skipCountdownPill != null) skipCountdownPill.dismissSilently();
        hideIntroSkipUndoBanner();
        hideSleepWarning();
        boolean preserveSleep =
                preserveSleepTimerForInPlaceSwitch
                        && !a.isFinishing()
                        && (android.os.Build.VERSION.SDK_INT < 17 || !a.isDestroyed());
        boolean suspended = a.stoppedTvPlayback != null && a.stoppedTvPlayback.screen == a.current;
        SESSION_SLEEP_TIMER.onPlayerSessionClosed(preserveSleep || suspended);
        if (preserveSleep && a.ui != null) {
            // If an in-place switch was aborted or left playback before constructing a replacement
            // PlaybackControls, clear the sleep timer on the very next UI frame.
            a.ui.post(
                    () -> {
                        if (a.playbackControls == null || a.current == null || !a.current.player) {
                            clearSleepTimerOnLeave();
                        }
                    });
        } else {
            preserveSleepTimerForInPlaceSwitch = false;
        }
        effects.close();
        danmuLoadSerial++;
        closeSegmentedDanmuSession();
        hideFirstPlayGestureHint();
        danmaku.close();
    }

    static final int[] SUBTITLE_SIZES = {28, 35, 45, 55, 65};
    static final String[] SUBTITLE_SIZE_LABELS = {"极小", "小", "标准", "大", "超大"};
    static final int[] SUBTITLE_BOTTOMS = {8, 24, 48, 76, 110, 148};
    static final String[] SUBTITLE_BOTTOM_LABELS = {"贴底", "标准", "略高", "中下", "偏高", "较高"};

    void applySubtitleStyle() {
        int size = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, 45));
        int bottomDp = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24));
        int stylePreset = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
        int weight = Prefs.clampSubtitleWeight(a.prefs.getInt(Prefs.SUBTITLE_WEIGHT, 50));
        int offsetX = Prefs.clampSubtitleOffsetX(a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0));
        subtitle.applyStylePreset(stylePreset, weight);
        subtitle.setSubtitleSizeValue(size);
        subtitle.setSubtitleBottomDp(bottomDp);
        subtitle.setHorizontalOffsetPercent(offsetX);
        if (danmaku != null) {
            danmaku.setSubtitleBottomClearanceDp(bottomDp + 28f);
        }
        visible(a.controlsVisible);
    }

    String subtitleStyleLabel() {
        int style = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
        return SubtitleOverlayView.STYLE_LABELS[style];
    }

    static void showSubtitleStyleDrawer(
            MainActivity a, int selectedIndex, PlayerBubble.IntAction onSelect) {
        PlaybackDialogs.showSubtitleStyleDrawer(a, selectedIndex, onSelect);
    }

    static void showSubtitleAdjuster(
            MainActivity a, SubtitleOverlayView liveSub, Runnable onChanged) {
        PlaybackDialogs.showSubtitleAdjuster(a, liveSub, onChanged);
    }

    void subtitleQuickMenu() {
        trackController.subtitleQuickMenu();
    }

    void tracks(int type) {
        trackController.tracks(type);
    }


    static int getVideoIntro(MainActivity a, Cms.Site site, Cms.Video video) {
        return PlaybackDialogs.getVideoIntro(a, site, video);
    }

    static int getVideoOutro(MainActivity a, Cms.Site site, Cms.Video video) {
        return PlaybackDialogs.getVideoOutro(a, site, video);
    }

    static void setVideoSkip(
            MainActivity a, Cms.Site site, Cms.Video video, boolean intro, int seconds) {
        PlaybackDialogs.setVideoSkip(a, site, video, intro, seconds);
    }

    static int countVideoSkipRecords(MainActivity a) {
        return PlaybackDialogs.countVideoSkipRecords(a);
    }

    static void clearVideoSkipRecords(MainActivity a, Runnable onChanged) {
        PlaybackDialogs.clearVideoSkipRecords(a, onChanged);
    }

    void skip(boolean intro) {
        if (!a.isLive() && !a.isCast()) {
            long now = android.os.SystemClock.uptimeMillis();
            int decision =
                    decideSkipTap(
                            pendingSkipTapActive,
                            pendingSkipTapIntro,
                            pendingSkipTapAtMs,
                            intro,
                            now);
            if (decision == SKIP_TAP_TRIGGER_DOUBLE) {
                cancelPendingSkipTap();
                openSkipEditDialog(intro);
                return;
            }
            if (decision == SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE) {
                boolean prevIntro = pendingSkipTapIntro;
                cancelPendingSkipTap();
                applyDirectSkipCurrentTime(prevIntro);
            }
            pendingSkipTapActive = true;
            pendingSkipTapIntro = intro;
            pendingSkipTapAtMs = now;
            final boolean targetIntro = intro;
            pendingSkipTapRunnable =
                    () -> {
                        pendingSkipTapRunnable = null;
                        pendingSkipTapActive = false;
                        if (a.isFinishing() || a.playbackControls != this) return;
                        applyDirectSkipCurrentTime(targetIntro);
                    };
            a.ui.postDelayed(pendingSkipTapRunnable, SKIP_DOUBLE_CLICK_MS);
            return;
        }
        openSkipEditDialog(intro);
    }

    private void applyDirectSkipCurrentTime(boolean intro) {
        if (site == null || video == null || a.player == null || !a.prepared) {
            a.toast("播放尚未就绪，双击" + (intro ? "片头" : "片尾") + "可手动编辑");
            return;
        }
        int curPos = a.player.getCurrentPosition();
        int curDur = a.player.getDuration();
        if (curPos <= 0) {
            a.toast("当前播放时间无效，双击" + (intro ? "片头" : "片尾") + "可手动编辑");
            return;
        }
        int sec = captureSkipSecondsFromPlayback(intro, curPos, curDur);
        if (sec < 0) {
            a.toast("当前距片尾超过 20 分钟，请临近片尾再单击，或双击手动编辑");
            return;
        }
        setVideoSkip(a, site, video, intro, sec);
        if (!a.isLive() && !a.isCast()) {
            markers().inheritLegacy(intro);
        }
        refreshMarkerPlaybackMode();
        updateLabels();
        if (intro) {
            a.toast("已设本剧片头为 " + PlaybackController.formatTime(sec * 1000) + "（后续剧集自动延续，双击可编辑）");
        } else {
            a.toast("已设本剧片尾为结束前 " + PlaybackController.formatTime(sec * 1000) + "（后续剧集自动延续，双击可编辑）");
        }
    }

    private void openSkipEditDialog(boolean intro) {
        int curPos = a.player != null && a.prepared ? a.player.getCurrentPosition() : 0;
        int curDur = a.player != null && a.prepared ? a.player.getDuration() : 0;
        showSkipAdjuster(
                a,
                site,
                video,
                intro,
                curPos,
                curDur,
                () -> {
                    if (!a.isLive() && !a.isCast()) {
                        markers().inheritLegacy(intro);
                    }
                    refreshMarkerPlaybackMode();
                    updateLabels();
                });
    }

    static void showSkipAdjuster(
            MainActivity a,
            boolean intro,
            int currentPlayerPosMs,
            int currentPlayerDurMs,
            Runnable onChanged) {
        PlaybackDialogs.showSkipAdjuster(a, intro, currentPlayerPosMs, currentPlayerDurMs, onChanged);
    }

    static void showVideoSkipRecordsDialog(MainActivity a, Runnable onChanged) {
        PlaybackDialogs.showVideoSkipRecordsDialog(a, onChanged);
    }

    static void showSkipAdjuster(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            boolean intro,
            int currentPlayerPosMs,
            int currentPlayerDurMs,
            Runnable onChanged) {
        PlaybackDialogs.showSkipAdjuster(
                a, site, video, intro, currentPlayerPosMs, currentPlayerDurMs, onChanged);
    }

    void openMergedSkipPanel() {
        openMergedSkipPanel(null);
    }

    private String skipMenuSummary() {
        boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        boolean countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a);
        if (!cloudOn) return "云端自动跳过已关闭";
        return countdownOn ? "云端开启 · 3 秒倒计时" : "云端开启 · 静默跳过";
    }

    private String buildCloudRecognitionHeader() {
        if (!TvCommunitySkipClient.isEnabled(a)) {
            return "云端跳过已关闭（可在下方开启）";
        }
        boolean hasIntro = communityIntroSec > 5 && communityIntroSec > communityIntroStartSec + 3;
        boolean hasOutro = communityOutroSec > 5;
        if (hasIntro || hasOutro) {
            StringBuilder sb = new StringBuilder("云端已命中");
            if (communitySkipSource != null && !communitySkipSource.isEmpty()) {
                sb.append("（").append(communitySkipSource);
                if (communitySkipManualOnly) {
                    sb.append(" · 轻度时长偏差，仅手动提示");
                } else {
                    sb.append(" · 时长校验通过");
                }
                sb.append("）");
            }
            if (hasIntro) {
                sb.append(" · 片头 ")
                        .append(TvCommunitySkipClient.formatRange(communityIntroStartSec, communityIntroSec));
            }
            if (hasOutro) {
                sb.append(" · 片尾结束前 ").append(TvCommunitySkipClient.formatSec(communityOutroSec));
            }
            return sb.toString();
        }
        if (communitySkipQuerying) {
            return "云端跳过 · 正在并发查询 SkipDB / IntroDB / TheIntroDB...";
        }
        if (communitySkipDurationRejected) {
            return "云端版本时长不匹配，已自动拦截（防误跳）";
        }
        if (communitySkipQueryCompleted) {
            String checked =
                    communitySkipCheckedSources != null && !communitySkipCheckedSources.isEmpty()
                            ? communitySkipCheckedSources
                            : "SkipDB · IntroDB · TheIntroDB";
            return "云端暂未收录（已查 " + checked + "）· 可下方手动打点";
        }
        return "云端跳过已开启 · 等待本集片源信息就绪";
    }

    void openMergedSkipPanel(Runnable onCancelBack) {
        List<PlayerBubble.Row> rows = new ArrayList<>();
        int idx = 0;
        final boolean introOn = PlayerHudPrefs.isSkipIntroEnabled(a);
        final boolean outroOn = PlayerHudPrefs.isSkipOutroEnabled(a);
        final boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        // Only show cloud recognition timeline inside this panel when matched; hide when unmatched
        String cloudHeader = buildCloudRecognitionHeader();
        if (!cloudHeader.isEmpty()) {
            rows.add(PlayerBubble.Row.header(cloudHeader));
        }
        rows.add(PlayerBubble.Row.header("跳过开关（静默跳过 · 3 秒内按 OK 返回）"));
        final int introToggleIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        introToggleIdx,
                        "跳过片头 · " + (introOn ? "已开启" : "已关闭"),
                        introOn));
        final int outroToggleIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        outroToggleIdx,
                        "跳过片尾 · " + (outroOn ? "已开启" : "已关闭"),
                        outroOn));
        final int cloudIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        cloudIdx,
                        "云端跳过 · " + (cloudOn ? "已开启" : "已关闭"),
                        cloudOn));
        rows.add(PlayerBubble.Row.header("手动时间编辑（按剧记忆，各集自动延续）"));
        final int introIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        introIdx,
                        "编辑片头时间 · " + skipLabel(getVideoIntro(a, site, video)),
                        getVideoIntro(a, site, video) > 0));
        final int outroIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        outroIdx,
                        "编辑片尾时间 · " + skipLabel(getVideoOutro(a, site, video)),
                        getVideoOutro(a, site, video) > 0));
        final int markerIdx;
        if (!a.isLive() && !a.isCast()) {
            rows.add(PlayerBubble.Row.header("本集本线路精准打点"));
            markerIdx = idx++;
            rows.add(PlayerBubble.Row.item(markerIdx, "打开本集精准片头 / 片尾打点", false));
        } else {
            markerIdx = -1;
        }
        showStructuredBubble(
                "跳过片头",
                "",
                rows,
                0,
                i -> {
                    if (i == introToggleIdx) {
                        boolean next = !introOn;
                        PlayerHudPrefs.setSkipIntroEnabled(a, next);
                        refreshMarkerPlaybackMode();
                        updateLabels();
                        openMergedSkipPanel(onCancelBack);
                    } else if (i == outroToggleIdx) {
                        boolean next = !outroOn;
                        PlayerHudPrefs.setSkipOutroEnabled(a, next);
                        refreshMarkerPlaybackMode();
                        updateLabels();
                        openMergedSkipPanel(onCancelBack);
                    } else if (i == cloudIdx) {
                        boolean next = !cloudOn;
                        TvCommunitySkipClient.setEnabled(a, next);
                        if (next && a.prepared && a.player != null) {
                            resolveCommunitySkipIfNeeded(a.player.getDuration());
                        }
                        openMergedSkipPanel(onCancelBack);
                    } else if (i == introIdx) {
                        openSkipEditDialog(true);
                    } else if (i == outroIdx) {
                        openSkipEditDialog(false);
                    } else if (markerIdx >= 0 && i == markerIdx) {
                        if (!a.prepared || a.player == null) {
                            a.toast("请等待视频开始播放后再打点");
                            return;
                        }
                        a.showControls(false);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.playbackControls != this) return;
                                    long now = android.os.SystemClock.uptimeMillis();
                                    KeyEvent syntheticDown =
                                            new KeyEvent(
                                                    now,
                                                    now,
                                                    KeyEvent.ACTION_DOWN,
                                                    KeyEvent.KEYCODE_DPAD_UP,
                                                    0);
                                    if (!markers().open(syntheticDown)) {
                                        a.toast("当前暂无法打开精准打点");
                                    }
                                });
                    }
                },
                "",
                true,
                onCancelBack);
    }

    void repeat() {
        repeat(null);
    }

    void repeat(Runnable onCancelBack) {
        choose(
                "循环播放（以后播放沿用）",
                new String[] {"关闭", "单集循环", "列表循环"},
                a.prefs.getInt(Prefs.REPEAT_MODE, 0),
                i -> {
                    a.prefs.edit().putInt(Prefs.REPEAT_MODE, i).apply();
                    if (a.player != null)
                        a.player.setRepeatOne(
                                shouldEnableNativeRepeatOne(
                                        i,
                                        a.isTvDevice()
                                                ? outroPosition(a.player.getDuration()) == 0
                                                : getVideoOutro(a, site, video) == 0));
                    updateLabels();
                },
                onCancelBack);
    }

    void sleepTimerMenu() {
        sleepTimerMenu(null);
    }

    void sleepTimerMenu(Runnable onCancelBack) {
        long now = android.os.SystemClock.elapsedRealtime();
        choose(
                "定时关闭（" + SESSION_SLEEP_TIMER.summaryLabel(now) + "）",
                SleepTimerSheet.PRESET_LABELS,
                SESSION_SLEEP_TIMER.getMode(),
                idx -> {
                    long t = android.os.SystemClock.elapsedRealtime();
                    SESSION_SLEEP_TIMER.selectPreset(idx, t);
                    if (sleepWarningPill != null) sleepWarningPill.hide();
                    if (a.playerChrome != null) a.playerChrome.syncSleepHudPill(t);
                    refreshMarkerPlaybackMode();
                    Button sleepBtn = buttons.get(TvPlayerToolbarOrder.KEY_SLEEP_TIMER);
                    if (sleepBtn != null) sleepBtn.invalidate();
                    a.toast(
                            idx == SleepTimerSheet.MODE_OFF
                                    ? "已关闭定时停止"
                                    : "已开启定时关闭：" + SleepTimerSheet.PRESET_LABELS[idx]);
                },
                onCancelBack);
    }

    private void triggerSleepExpiry() {
        if (sleepWarningPill != null) sleepWarningPill.hide();
        if (skipCountdownPill != null) skipCountdownPill.dismissSilently();
        if (a.player != null && a.prepared) {
            try {
                a.player.pause();
            } catch (Exception ignored) {
            }
        }
        a.playing = false;
        if (a.playbackLayer != null) a.playbackLayer.setKeepScreenOn(false);
        if (a.playerChrome != null) a.playerChrome.syncSleepHudPill(0L);
        if (a.playStatus != null) {
            a.playStatus.setText("定时关闭已触发 · 已停止播放");
        }
        a.toast("定时关闭已到点，已停止播放");
        if (!a.isFinishing() && !a.isDestroyed()) {
            a.leavePlayback();
        }
    }

    private void executeSkipAction(boolean intro, int targetPositionMs) {
        if (a.player == null || !a.prepared || transitioning || !canRunSkipCountdown()) return;
        if (intro) {
            int duration = a.player.getDuration();
            if (duration > 0 && targetPositionMs > 0 && targetPositionMs < duration - 1000) {
                recordUserSeek(targetPositionMs);
                a.player.seekTo(targetPositionMs);
                a.toast("已跳过片头");
            }
            return;
        }
        if (SESSION_SLEEP_TIMER.onEpisodeCompleted()) {
            triggerSleepExpiry();
            return;
        }
        int duration = a.player.getDuration();
        long tailNode = outroPosition(duration);
        if (a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 1) {
            int target = introPosition(duration);
            if (tailNode > 0 && target >= tailNode) {
                target = 0;
            }
            recordUserSeek(target);
            a.player.seekTo(target);
        } else if (!step(1, true)) {
            transitioning = true;
            a.player.pause();
            a.playing = false;
            a.playStatus.setText("已跳过片尾");
            a.showControls(true);
        }
    }


    void openEpisodesMenu() {
        if (a == null || a.isLive()) return;
        if (a.controlsVisible) {
            PlaybackController.showControls(a, false);
        }
        int l = lineIndex();
        if (l >= 0 && video != null && video.lines != null && l < video.lines.size()) {
            Cms.Line line = video.lines.get(l);
            if (line != null && line.episodes != null && line.episodes.size() > 1) {
                chooseEpisodes();
                return;
            }
        }
        if (video != null && video.lines != null && video.lines.size() > 1) {
            chooseLine();
            return;
        }
        PlaybackController.showControls(a, true, false);
        focusPrimaryAction();
    }

    void more() {
        more(0);
    }

    private void titleLogoMenu(int focus, Runnable back) {
        int mode = PlayerChrome.resolvePersistentLogoMode(a.prefs);
        int position =
                PlayerChrome.logoOption(
                        a.prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION, 0), 0);
        int size = PlayerChrome.logoOption(a.prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE, 1), 1);
        choose(
                "常显片名艺术字",
                new String[] {
                    "显示模式 · " + PlayerChrome.LOGO_MODES[mode],
                    "位置 · " + PlayerChrome.LOGO_POSITIONS[position],
                    "大小 · " + PlayerChrome.LOGO_SIZES[size]
                },
                focus,
                i -> {
                    if (i == 0) {
                        int nextMode = (mode + 1) % 3;
                        a.prefs
                                .edit()
                                .putInt(Prefs.TV_PLAYBACK_TITLE_LOGO_MODE, nextMode)
                                .putBoolean(Prefs.TV_PLAYBACK_TITLE_LOGO_ENABLED, nextMode != 0)
                                .apply();
                        if (a.playerChrome != null) a.playerChrome.applyPersistentLogoSettings();
                        titleLogoMenu(0, back);
                        return;
                    }
                    boolean pickPosition = i == 1;
                    choose(
                            pickPosition ? "艺术字位置" : "艺术字大小",
                            pickPosition ? PlayerChrome.LOGO_POSITIONS : PlayerChrome.LOGO_SIZES,
                            pickPosition ? position : size,
                            option -> {
                                a.prefs
                                        .edit()
                                        .putInt(
                                                pickPosition
                                                        ? Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION
                                                        : Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE,
                                                option)
                                        .apply();
                                if (a.playerChrome != null)
                                    a.playerChrome.applyPersistentLogoSettings();
                                titleLogoMenu(i, back);
                            },
                            () -> titleLogoMenu(i, back));
                },
                back);
    }

    private void toggleTopRightHudPref(String clockKey, boolean nextClock) {
        a.prefs.edit().putBoolean(clockKey, nextClock).apply();
        if (a.playerChrome != null) {
            a.playerChrome.lastHudProgressKey = "";
            if (a.player != null && a.prepared) {
                int rawPos = a.player.getCurrentPosition();
                a.playerChrome.updatePlaybackHud(
                        displayPosition(rawPos), a.player.getDuration(), a.isLive());
            }
            a.playerChrome.syncClockViews();
        }
        if (a.isTvDevice()) {
            a.toast(nextClock ? "已开启右上角进度与时间" : "已关闭右上角进度与时间");
            if (nextClock && a.ui != null) {
                a.ui.post(() -> PlaybackController.showControls(a, false));
            }
        }
    }

    void more(int initialFocusActionIndex) {
        if ("live".equals(site.key)) {
            final String clockKey =
                    a.isTvDevice() ? Prefs.TV_LIVE_TOP_RIGHT_CLOCK : Prefs.PLAYER_ALWAYS_SHOW_CLOCK;
            boolean alwaysClock = a.prefs.getBoolean(clockKey, a.isTvDevice());
            String sleepSummary =
                    SESSION_SLEEP_TIMER.summaryLabel(android.os.SystemClock.elapsedRealtime());
            List<String> liveList = new ArrayList<>();
            liveList.add("上一频道");
            liveList.add("选择频道");
            liveList.add("播放线路");
            liveList.add("节目单与回看 (EPG)");
            liveList.add("播放器与解码（以后播放沿用）");
            liveList.add("画面色彩（以后播放沿用）");
            liveList.add("定时关闭：" + sleepSummary);
            liveList.add(
                    (a.isTvDevice() ? "右上角进度与时间：" : "播放页常显时间：")
                            + (alwaysClock ? "开启" : "关闭")
                            + "（以后播放沿用）");
            liveList.add("播放信息");
            liveList.add("返回频道列表");
            choose(
                    "直播更多",
                    liveList.toArray(new String[0]),
                    initialFocusActionIndex,
                    i -> {
                        switch (i) {
                            case 0:
                                a.liveStep(-1);
                                break;
                            case 1:
                                if (a.controlsVisible) a.showControls(false);
                                a.chooseLiveChannel();
                                break;
                            case 2:
                                a.chooseLiveStream();
                                break;
                            case 3:
                                LiveController.showEpgAndCatchupDialog(a);
                                break;
                            case 4:
                                decoderMenu(() -> more(i));
                                break;
                            case 5:
                                pictureEffect(() -> more(i));
                                break;
                            case 6:
                                sleepTimerMenu(() -> more(i));
                                break;
                            case 7:
                                toggleTopRightHudPref(clockKey, !alwaysClock);
                                break;
                            case 8:
                                message(
                                        a.player == null
                                                ? "播放器尚未准备好。"
                                                : a.player.playbackInfo()
                                                        + "\n"
                                                        + surface.outputName(),
                                        () -> more(i));
                                break;
                            case 9:
                                clearSleepTimerOnLeave();
                                a.leavePlayback();
                                break;
                        }
                    });
            return;
        }
        final String clockKey =
                a.isTvDevice() ? Prefs.TV_PLAYER_TOP_RIGHT_HUD : Prefs.PLAYER_ALWAYS_SHOW_CLOCK;
        boolean alwaysClock = a.prefs.getBoolean(clockKey, a.isTvDevice());
        boolean slimProgress = PlayerHudPrefs.isSlimProgressEnabled(a);
        boolean autoNext = a.prefs.getBoolean(Prefs.AUTO_NEXT, true);
        String sleepSummary =
                SESSION_SLEEP_TIMER.summaryLabel(android.os.SystemClock.elapsedRealtime());
        boolean danmuOnMainBar =
                buttons.get(TvPlayerToolbarOrder.KEY_DANMAKU) instanceof KinoModernIconButton
                        && buttons.get(TvPlayerToolbarOrder.KEY_DANMAKU).getVisibility()
                                == View.VISIBLE;

        final String[] aspectLabels = {"适应画面", "铺满屏幕", "16:9", "4:3", "裁切填充"};
        int aspectIdx =
                Math.max(0, Math.min(aspectLabels.length - 1, a.prefs.getInt(Prefs.ASPECT, 0)));
        final String[] repeatLabels = {"关闭", "单集循环", "列表循环"};
        int repIdx =
                Math.max(
                        0, Math.min(repeatLabels.length - 1, a.prefs.getInt(Prefs.REPEAT_MODE, 0)));
        int engMode = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0);
        String engLabel =
                engMode == 3 ? "MPV" : (engMode == 2 ? "IJK" : (engMode == 1 ? "系统" : "Exo"));
        int decMode = a.prefs.getInt(Prefs.DECODER_MODE, 0);
        String decLabel = decMode == 1 ? "硬件解码" : (decMode == 2 ? "软件优先" : "自动");
        int outMode = a.prefs.getInt(Prefs.VIDEO_OUTPUT, 0);
        String outLabel = outMode == 0 ? "保真输出" : "兼容输出";

        List<PlayerBubble.Row> rows = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        int idx = 0;

        // 1. 剧集与时间
        rows.add(PlayerBubble.Row.header("剧集与时间"));
        final int prevEpIdx = idx++;
        rows.add(PlayerBubble.Row.item(prevEpIdx, "上一集（本集）", false));
        actions.add(
                () -> {
                    if (!step(-1)) message("已经是第一集。", () -> more(prevEpIdx));
                });

        final int restartIdx = idx++;
        rows.add(PlayerBubble.Row.item(restartIdx, "从头重播（本集）", false));
        actions.add(
                () -> {
                    pendingResumeMs = 0;
                    if (a.playingBookmark != null) a.playingBookmark.position = 0;
                    if (a.player != null && a.prepared) {
                        recordUserSeek(0);
                        a.player.seekTo(0);
                        a.player.start();
                        a.playing = true;
                    } else {
                        a.resumeAt = -1;
                        reload(false);
                    }
                });

        final int skipIdx = idx++;
        rows.add(PlayerBubble.Row.item(skipIdx, "跳过片头片尾 · " + skipMenuSummary(), false));
        actions.add(() -> openMergedSkipPanel(() -> more(skipIdx)));

        final int repeatIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        repeatIdx, "循环播放 · " + repeatLabels[repIdx] + "（以后播放沿用）", false));
        actions.add(() -> repeat(() -> more(repeatIdx)));

        final int autoNextIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        autoNextIdx, "自动下一集：" + (autoNext ? "开启" : "关闭") + "（以后播放沿用）", autoNext));
        actions.add(
                () -> {
                    boolean nextVal = !autoNext;
                    a.prefs.edit().putBoolean(Prefs.AUTO_NEXT, nextVal).apply();
                    a.toast(nextVal ? "已开启自动播放下一集（以后播放沿用）" : "已关闭自动播放下一集（以后播放沿用）");
                });

        final int sleepIdx = idx++;
        rows.add(PlayerBubble.Row.item(sleepIdx, "定时关闭 · " + sleepSummary, false));
        actions.add(() -> sleepTimerMenu(() -> more(sleepIdx)));

        // 2. 画面与声音
        rows.add(PlayerBubble.Row.header("画面与声音"));
        final int aspectRowIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        aspectRowIdx, "画面比例 · " + aspectLabels[aspectIdx] + "（以后播放沿用）", false));
        actions.add(() -> aspect(() -> more(aspectRowIdx)));

        final int picIdx = idx++;
        rows.add(PlayerBubble.Row.item(picIdx, "画面色彩（以后播放沿用）", false));
        actions.add(() -> pictureEffect(() -> more(picIdx)));

        final int soundIdx = idx++;
        rows.add(PlayerBubble.Row.item(soundIdx, "音效（以后播放沿用）", false));
        actions.add(() -> soundEffect(() -> more(soundIdx)));

        // 3. 播放故障
        rows.add(PlayerBubble.Row.header("播放故障"));
        final int retryIdx = idx++;
        rows.add(PlayerBubble.Row.item(retryIdx, "重试播放（本集）", false));
        actions.add(() -> reload(true));

        final int lineIdx = idx++;
        rows.add(PlayerBubble.Row.item(lineIdx, "切换线路 / 画质", false));
        actions.add(() -> chooseLine(() -> more(lineIdx)));

        final int engIdx = idx++;
        rows.add(PlayerBubble.Row.item(engIdx, "播放器内核 · " + engLabel + "（以后播放沿用）", false));
        actions.add(() -> engine(() -> more(engIdx)));

        final int decIdx = idx++;
        rows.add(PlayerBubble.Row.item(decIdx, "解码方式 · " + decLabel + "（以后播放沿用）", false));
        actions.add(() -> decoder(() -> more(decIdx)));

        final int outIdx = idx++;
        rows.add(PlayerBubble.Row.item(outIdx, "画面输出 · " + outLabel + "（以后播放沿用）", false));
        actions.add(() -> output(() -> more(outIdx)));

        final int infoIdx = idx++;
        rows.add(PlayerBubble.Row.item(infoIdx, "播放信息", false));
        actions.add(
                () ->
                        message(
                                a.player == null
                                        ? "播放器尚未准备好。"
                                        : a.player.playbackInfo() + "\n" + surface.outputName(),
                                () -> more(infoIdx)));

        // 4. 界面显示
        rows.add(PlayerBubble.Row.header("界面显示"));
        if (!danmuOnMainBar) {
            final int danmuFallbackIdx = idx++;
            rows.add(PlayerBubble.Row.item(danmuFallbackIdx, "弹幕（状态 / 重试 / 偏好）", false));
            actions.add(() -> danmaku(() -> more(danmuFallbackIdx)));
        }
        final int clockIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        clockIdx,
                        (a.isTvDevice() ? "右上角进度与时间：" : "播放页常显时间：")
                                + (alwaysClock ? "开启" : "关闭")
                                + "（以后播放沿用）",
                        alwaysClock));
        actions.add(() -> toggleTopRightHudPref(clockKey, !alwaysClock));

        if (a.isTvDevice()) {
            final int logoIdx = idx++;
            int logoMode = PlayerChrome.resolvePersistentLogoMode(a.prefs);
            rows.add(
                    PlayerBubble.Row.item(
                            logoIdx, "片名艺术字 · " + PlayerChrome.LOGO_MODE_SHORT[logoMode], logoMode != 0));
            actions.add(() -> titleLogoMenu(0, () -> more(logoIdx)));
        }

        final int slimIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        slimIdx,
                        "底部细进度条：" + (slimProgress ? "开启" : "关闭") + "（以后播放沿用）",
                        slimProgress));
        actions.add(
                () -> {
                    boolean nextSlim = !slimProgress;
                    PlayerHudPrefs.setSlimProgressEnabled(a, nextSlim);
                    if (a.playerChrome != null) a.playerChrome.update();
                    a.toast(nextSlim ? "已开启播放中底部细进度条" : "已关闭播放中底部细进度条");
                });

        if (a.isTvDevice()) {
            final int toolbarOrderIdx = idx++;
            rows.add(PlayerBubble.Row.item(toolbarOrderIdx, "播放工具栏排列", false));
            actions.add(
                    () ->
                            new SettingsScreen(a)
                                    .showTvToolbarOrderDialogForPlayer(
                                            this::rebuildTvToolbarFromPrefs,
                                            () -> more(toolbarOrderIdx)));
        }

        final int backDetailIdx = idx++;
        rows.add(PlayerBubble.Row.item(backDetailIdx, "返回详情", false));
        actions.add(
                () -> {
                    clearSleepTimerOnLeave();
                    a.leavePlayback();
                });

        int safeFocus =
                initialFocusActionIndex >= 0 && initialFocusActionIndex < actions.size()
                        ? initialFocusActionIndex
                        : 0;
        showStructuredBubble(
                "更多",
                "",
                rows,
                safeFocus,
                i -> {
                    if (i >= 0 && i < actions.size()) {
                        actions.get(i).run();
                    }
                },
                "",
                true,
                null);
    }

    void updateLabels() {
        KinoPlaybackToolbarController.updateLabels(this);
    }

    String skipLabel(int seconds) {
        return seconds == 0 ? "关闭" : a.time(seconds * 1000);
    }

    void applyExternalDanmaku(String rawUrl) {
        danmuController.applyExternalDanmaku(rawUrl);
    }

    void applyExternalDanmaku(String rawUrl, DanmuOwnership.RequestContext pushOwner) {
        danmuController.applyExternalDanmaku(rawUrl, pushOwner);
    }

    private List<String> collectResolvedDanmakuUrls() {
        return danmuController.collectResolvedDanmakuUrls();
    }

    private void loadDanmakuCandidateChain(
            final List<String> candidates, final int index, final boolean showUserError) {
        danmuController.loadDanmakuCandidateChain(candidates, index, showUserError);
    }

    void retryCurrentEpisodeDanmu(boolean showFeedback) {
        danmuController.retryCurrentEpisodeDanmu(showFeedback);
    }

    void selectAndRememberSubtitle(int trackIndex, String rawLabel) {
        trackController.selectAndRememberSubtitle(trackIndex, rawLabel);
    }

    void selectAndRememberAudio(int trackIndex, String rawLabel) {
        trackController.selectAndRememberAudio(trackIndex, rawLabel);
    }

    void onPlayerTextTracksChanged() {
        trackController.onPlayerTextTracksChanged();
    }

    void onPlayerAudioTracksChanged() {
        trackController.onPlayerAudioTracksChanged();
    }

    private void applyRememberedSubtitleIfNeeded() {
        trackController.applyRememberedSubtitleIfNeeded();
    }

    private void applyPreferredAudioIfNeeded() {
        trackController.applyPreferredAudioIfNeeded();
    }


    void prepared() {
        resetEpisodeTransientState();
        if (!a.isLive() && !a.isCast()) {
            markerObservedPlayer = a.player;
            final MoviePlayer owner = markerObservedPlayer;
            owner.setOnSeekPositionListener(
                    (player, actualPosition) -> {
                        if (a.playbackControls == this
                                && a.player == owner
                                && player == owner
                                && markerObservedPlayer == owner)
                            markerTail.observe(actualPosition);
                    });
        }
        if (a.player == null) return;
        if (resolved.media.optString("danmaku").isEmpty()) {
            String recentDm = CspEngine.consumeRecentPluginDanmaku(danmuOwner, 25000L);
            if (!recentDm.isEmpty()) {
                applyExternalDanmaku(recentDm, danmuOwner);
            }
        }
        List<String> dmCandidates = collectResolvedDanmakuUrls();
        if (playbackDanmuConfig().enabled && a.prefs.getBoolean(Prefs.DANMAKU_DEFAULT, true)
                && !danmakuLoaded
                && !dmCandidates.isEmpty()) {
            loadDanmakuCandidateChain(dmCandidates, 0, false);
        } else if (!danmakuLoaded && !a.isLive() && !a.isCast()) {
            DanmuSettingsPanel.DanmuConfig dmCfg = playbackDanmuConfig();
            danmaku.applyConfig(dmCfg);
            if (dmCfg.enabled && !dmCfg.serverUrls.isEmpty()) {
                startSegmentedDanmuSession(dmCfg, false);
            }
        }
        if (danmuMountHook != null) {
            danmuMountHook.run();
        }
        PlaybackEffects.picture(surface, a.prefs.getInt(Prefs.PICTURE_EFFECT, 0));
        try {
            applyPlayerAudioEffects(
                    a.prefs.getInt(Prefs.AUDIO_EFFECT, 0), a.prefs.getInt(Prefs.LOUDNESS_BOOST, 0));
        } catch (Throwable ignored) {
        }
        warnIfTvSystemAudioMuted();
        int duration = a.player.getDuration();
        if (duration <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
            duration = a.playingBookmark.duration;
        }
        timeline.setEnabled(duration > 0);
        timeline.setMax(duration > 0 ? duration : 100);
        if (duration <= 0) timeline.setProgress(0);
        timeline.setKeyProgressIncrement(15000);
        boolean explicitRestart = a.resumeAt < 0;
        boolean historyResume = a.resumeAt > 0;
        int seek =
                ("live".equals(site.key) || explicitRestart)
                        ? 0
                        : historyResume ? a.resumeAt : introPosition(duration);
        a.resumeAt = 0;
        if (seek > 0) {
            if (duration > 0) {
                if (seek < duration - 1000) {
                    pendingResumeMs = 0;
                    pendingResumeIsIntro = false;
                    if (!historyResume
                            && !a.miniMode
                            && skipCountdownPill != null
                            && PlayerHudPrefs.isSkipCountdownEnabled(a)) {
                        pendingIntroSkipMs = seek;
                        boolean hasModalDialog = activeDialog != null && activeDialog.isShowing();
                        if (canRunSkipCountdown()) {
                            skipCountdownPill.start(true, seek, !a.controlsVisible, hasModalDialog);
                        }
                    } else {
                        recordUserSeek(seek);
                        a.player.seekTo(seek);
                        if (historyResume) {
                            a.toast("已为您续播至 " + PlaybackController.formatTime(seek));
                        } else if (!introAutoSkipCancelledForEpisode) {
                            showIntroSkipUndoBanner();
                        }
                    }
                }
            } else {
                pendingResumeMs = seek;
                pendingResumeIsIntro = !historyResume;
                if (historyResume) {
                    a.toast("已为您续播至 " + PlaybackController.formatTime(seek));
                }
            }
        }
        if ("live".equals(site.key)) {
            a.player.setSpeed(1.0f);
        } else {
            float speed = effectivePlaybackSpeed();
            if (a.player.getClass() != MoviePlayer.class || a.player.getSpeed() != speed)
                a.player.setSpeed(speed);
            onDanmuPlaySpeedChanged(speed);
            a.player.setRepeatOne(
                    shouldEnableNativeRepeatOne(
                            a.prefs.getInt(Prefs.REPEAT_MODE, 0),
                            a.isTvDevice()
                                    ? outroPosition(duration) == 0
                                    : getVideoOutro(a, site, video) == 0));
        }
        updateLabels();
        syncModernActionVisibility();
        refreshPlayPauseGlyph();
        applyRememberedSubtitleIfNeeded();
        applyPreferredAudioIfNeeded();
        resolveCommunitySkipIfNeeded(duration);
        if ((!subtitlePrefAppliedForEpisode || !audioPrefAppliedForEpisode) && a.ui != null) {
            final MoviePlayer owner = a.player;
            a.ui.postDelayed(
                    () -> {
                        if (a.playbackControls == this && a.player == owner && a.prepared) {
                            applyRememberedSubtitleIfNeeded();
                            applyPreferredAudioIfNeeded();
                        }
                    },
                    750L);
        }
        if (a.playerChrome == null || !a.playerChrome.automaticEpisode) maybeShowFirstPlayGestureHint();
    }

    private void tickSleepTimer() {
        if (!SESSION_SLEEP_TIMER.isActive()) {
            hideSleepWarning();
            if (a.playerChrome != null) a.playerChrome.syncSleepHudPill(0L);
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (SESSION_SLEEP_TIMER.tick(now)) {
            triggerSleepExpiry();
            return;
        }
        if (a.playerChrome != null
                && !PlayerChrome.shouldSuppressLiveHudRedraws(
                        a.isTvDevice(), a.playerChrome.hdrSurfaceActive, a.controlsVisible)) {
            a.playerChrome.syncSleepHudPill(now);
        }
        if (sleepWarningPill != null) {
            if (SESSION_SLEEP_TIMER.shouldShowPreExpiryWarning(now)) {
                boolean wasShowing = sleepWarningPill.isShowing();
                long secLeft = (SESSION_SLEEP_TIMER.remainingMs(now) + 999L) / 1000L;
                sleepWarningPill.showCountdownSeconds(secLeft);
                if (!wasShowing) {
                    syncSleepWarningTvFocusLinks(true);
                    if (!dialogOpen
                            && (activeDialog == null || !activeDialog.isShowing())
                            && a.markerHost == null
                            && !a.seekGesture.active
                            && (skipCountdownPill == null || !skipCountdownPill.isActive())) {
                        if (!a.controlsVisible) {
                            a.showControls(true);
                        }
                        sleepWarningPill.requestInitialTvFocus();
                    }
                }
            } else {
                hideSleepWarning();
            }
        }
    }

    void tick() {
        syncDanmuPlaybackState();
        syncSkipCountdownLifecycle();
        tickSleepTimer();
        if ((a.markerHost != null || a.seekGesture.active)) return;
        if ("live".equals(site.key)) return;
        if (a.player == null || !a.prepared || isUserSeeking()) return;
        int duration = a.player.getDuration();
        if (duration <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
            duration = a.playingBookmark.duration;
        }
        if (pendingResumeMs > 0 && duration > 0) {
            int target = pendingResumeMs;
            boolean isIntroPending = pendingResumeIsIntro;
            pendingResumeMs = 0;
            pendingResumeIsIntro = false;
            int curPosNow = a.player.getCurrentPosition();
            if (target < duration - 1000) {
                if (isIntroPending) {
                    if (curPosNow < target - 1000) {
                        if (!a.miniMode
                                && skipCountdownPill != null
                                && PlayerHudPrefs.isSkipCountdownEnabled(a)) {
                            pendingIntroSkipMs = target;
                        } else {
                            recordUserSeek(target);
                            a.player.seekTo(target);
                        }
                    }
                } else if (curPosNow < Math.min(target - 2000, 5000)) {
                    recordUserSeek(target);
                    a.player.seekTo(target);
                }
            }
        }
        int actualPosition = a.player.getCurrentPosition();
        reconcileDetachedSegmentedDanmuSession();
        if (danmuSegmentCache != null && danmaku.enabled && danmaku.hasSegmentCache()) {
            danmuSegmentCache.onPlaybackTick(actualPosition, a.player.isPlaying());
        }
        int position = displayPosition(actualPosition);
        if (a.controlsVisible) {
            syncTimelineView(position, duration);
        }
        if (!transitioning
                && duration > 60_000
                && communitySkipResolvedDurSec == 0
                && !communitySkipQuerying
                && communitySkipQueryCompleted
                && TvCommunitySkipClient.isEnabled(a)) {
            resolveCommunitySkipIfNeeded(duration);
        }
        if (!transitioning
                && PlayerHudPrefs.isSkipIntroEnabled(a)
                && !introAutoSkipCancelledForEpisode
                && !communityIntroTriggeredForEpisode
                && getVideoIntro(a, site, video) <= 0
                && (communityIntroStartSec > 3 || communitySkipManualOnly)
                && communityIntroSec > communityIntroStartSec + 3
                && duration > 0) {
            int startMs = communityIntroStartSec * 1000;
            int targetMs = communityIntroSec * 1000;
            if (actualPosition >= startMs
                    && actualPosition < targetMs - 2000
                    && targetMs < duration - 5000) {
                communityIntroTriggeredForEpisode = true;
                introSkipUndoReturnMs = startMs;
                boolean useCountdown =
                        communitySkipManualOnly || PlayerHudPrefs.isSkipCountdownEnabled(a);
                if (!a.miniMode
                        && skipCountdownPill != null
                        && useCountdown
                        && canRunSkipCountdown()) {
                    pendingIntroSkipMs = targetMs;
                    boolean hasModalDialog = activeDialog != null && activeDialog.isShowing();
                    skipCountdownPill.start(
                            true, targetMs, !a.controlsVisible, hasModalDialog);
                } else if (!communitySkipManualOnly) {
                    recordUserSeek(targetMs);
                    a.player.seekTo(targetMs);
                    showIntroSkipUndoBanner();
                }
            }
        }
        if (pendingIntroSkipMs > 0 && duration > 0) {
            if (actualPosition >= pendingIntroSkipMs - 1000
                    || pendingIntroSkipMs >= duration - 1000) {
                pendingIntroSkipMs = 0;
            } else if (skipCountdownPill != null
                    && !skipCountdownPill.isActive()
                    && PlayerHudPrefs.isSkipCountdownEnabled(a)
                    && canRunSkipCountdown()) {
                boolean hasModalDialog = activeDialog != null && activeDialog.isShowing();
                skipCountdownPill.start(
                        true, pendingIntroSkipMs, !a.controlsVisible, hasModalDialog);
            }
        }
        long tailNode = outroPosition(duration);
        markerTail.node(tailNode);
        markerTail.observe(actualPosition);
        if (!transitioning
                && !outroSkipCancelledForEpisode
                && canRunSkipCountdown()
                && duration > 0
                && tailNode > 0
                && tailNode < duration
                && (a.isTvDevice() ? markerTail.take(actualPosition) : position >= tailNode)) {
            if (!a.miniMode
                    && skipCountdownPill != null
                    && PlayerHudPrefs.isSkipCountdownEnabled(a)) {
                if (!skipCountdownPill.isActive()) {
                    boolean hasModalDialog = activeDialog != null && activeDialog.isShowing();
                    skipCountdownPill.start(
                            false, (int) tailNode, !a.controlsVisible, hasModalDialog);
                }
            } else {
                executeSkipAction(false, (int) tailNode);
            }
        } else if (!transitioning
                && !outroSkipCancelledForEpisode
                && !a.miniMode
                && a.isTvDevice()
                && tailNode <= 0
                && duration >= 180_000
                && actualPosition > 0
                && duration - actualPosition <= 20_000
                && duration - actualPosition > 3_000
                && a.prefs.getBoolean(Prefs.AUTO_NEXT, true)
                && !SESSION_SLEEP_TIMER.isEndOfEpisodeMode()
                && hasNextEpisode()
                && skipCountdownPill != null
                && !skipCountdownPill.isActive()
                && PlayerHudPrefs.isSkipCountdownEnabled(a)
                && canRunSkipCountdown()) {
            boolean hasModalDialog = activeDialog != null && activeDialog.isShowing();
            skipCountdownPill.start(false, duration, !a.controlsVisible, hasModalDialog);
        }
    }

    void completed() {
        if (SESSION_SLEEP_TIMER.onEpisodeCompleted()) {
            triggerSleepExpiry();
            return;
        }
        if (!transitioning
                && (a.prefs.getBoolean(Prefs.AUTO_NEXT, true)
                        || a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 2)
                && step(1, true)) return;
        a.showControls(true);
        a.playStatus.setText("播放结束 · 按确认重播");
    }

    void resize(int width, int height) {
        videoWidth = width;
        videoHeight = height;
        if (a.playerChrome != null) a.playerChrome.resolution(width, height);
        if (width <= 0 || height <= 0 || a.playbackLayer.getWidth() == 0) return;
        int w = a.playbackLayer.getWidth(),
                h = a.playbackLayer.getHeight(),
                mode = a.prefs.getInt(Prefs.ASPECT, 0);
        float ratio = mode == 2 ? 16f / 9 : mode == 3 ? 4f / 3 : (float) width / height;
        if (mode != 1) {
            if (mode == 4) {
                if ((float) w / h > ratio) h = Math.round(w / ratio);
                else w = Math.round(h * ratio);
            } else if ((float) w / h > ratio) w = Math.round(h * ratio);
            else h = Math.round(w / ratio);
        }
        surface.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
        if (a.playerChrome != null) {
            int screenW = a.playbackLayer.getWidth();
            int screenH = a.playbackLayer.getHeight();
            int tol = Math.max(8, Math.round(Math.min(screenW, screenH) * 0.04f));
            boolean fillsScreen = (w >= screenW - tol) && (h >= screenH - tol);
            a.playerChrome.updateVideoScreenCoverage(fillsScreen);
        }
    }

    private void syncTimelineView(int position, int duration) {
        if (duration > 0) {
            if (!timeline.isEnabled()) timeline.setEnabled(true);
            int max = Math.max(duration, position);
            if (timeline.getMax() != max) timeline.setMax(max);
            int clamped = Math.max(0, Math.min(position, max));
            if ((seekFramePreview == null || !seekFramePreview.holdingCommit())
                    && timeline.getProgress() != clamped) timeline.setProgress(clamped);
        } else {
            if (timeline.isEnabled()) timeline.setEnabled(false);
            if (timeline.getMax() != 100) timeline.setMax(100);
            if (timeline.getProgress() != 0) timeline.setProgress(0);
        }
    }

    void visible(boolean visible) {
        if (visible
                && a.isTvDevice()
                && a.playbackControls == this
                && !dialogOpen
                && renderedTvToolbarOrder != null
                && !renderedTvToolbarOrder.equals(
                        TvPlayerToolbarOrder.saved(a.prefs, a.isLive()))) {
            rebuildTvToolbarFromPrefs();
        }
        if (visible
                && a.player != null
                && a.prepared
                && !isUserSeeking()
                && !"live".equals(site.key)) {
            int dur = a.player.getDuration();
            if (dur <= 0 && a.playingBookmark != null && a.playingBookmark.duration > 0) {
                dur = a.playingBookmark.duration;
            }
            int pos = displayPosition(a.player.getCurrentPosition());
            syncTimelineView(pos, dur);
        }
        if (visible
                && !lastControlsVisibleForSkip
                && skipCountdownPill != null
                && skipCountdownPill.isActive()) {
            skipCountdownPill.onExternalControlsShown();
        }
        lastControlsVisibleForSkip = visible;
        int bottomDp = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24));
        int basePx = a.dp(bottomDp);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) subtitle.getLayoutParams();
        if (lp.bottomMargin != basePx) {
            lp.bottomMargin = basePx;
            subtitle.setLayoutParams(lp);
        }
        boolean progressOnly = a.playerChrome != null && a.playerChrome.progressOnlyMode;
        if (a.isTvDevice()) {
            if (!modernTv || !visible || progressOnly || dialogOpen || a.miniMode) {
                hideButtonTooltip(true);
            } else {
                refreshTooltipForCurrentFocus();
            }
        }
        if (subtitle.isPreviewActive()) {
            subtitle.setTranslationY(0f);
            return;
        }
        int targetPx =
                visible
                        ? a.dp(
                                progressOnly
                                        ? Math.max(modernTv ? 104 : 82, bottomDp + 16)
                                        : Math.max(modernTv ? 176 : 168, bottomDp + 24))
                        : basePx;
        subtitle.setTranslationY(-(targetPx - basePx));
    }
}
