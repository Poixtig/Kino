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
    boolean pendingSkipTapActive;
    boolean pendingSkipTapIntro;
    long pendingSkipTapAtMs;
    Runnable pendingSkipTapRunnable;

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
    static final long INTRO_SKIP_UNDO_WINDOW_MS = 3000L;
    boolean introAutoSkipCancelledForEpisode;
    boolean outroSkipCancelledForEpisode;
    int pendingIntroSkipMs;
    long introSkipUndoUntilUptimeMs;
    LinearLayout introSkipUndoPill;
    TextView introSkipUndoLabel;
    final Runnable hideIntroSkipUndoRunnable = this::hideIntroSkipUndoBanner;
    private boolean lastControlsVisibleForSkip;
    volatile int communityIntroStartSec;
    volatile int communityIntroSec;
    volatile int communityOutroSec;
    volatile String communitySkipSource = "";
    volatile int communitySkipConfidence = TvCommunitySkipClient.CONFIDENCE_HIGH;
    volatile boolean communitySkipManualOnly;
    volatile boolean communitySkipDurationRejected;
    volatile boolean communitySkipQuerying;
    volatile boolean communitySkipQueryCompleted;
    volatile String communitySkipCheckedSources = "";
    volatile int communitySkipResolvedDurSec;
    boolean communityIntroTriggeredForEpisode;
    int introSkipUndoReturnMs;
    int communitySkipSerial;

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
        return KinoPlaybackControlsPolicy.isSeekTimelineFocusable(
                live, timelineVisible, progressContainerVisible);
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

    void cancelPendingSkipTap() {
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
        return KinoPlaybackControlsPolicy.decideSkipTap(
                pendingActive, pendingIntro, pendingAtMs, tappedIntro, nowMs, SKIP_DOUBLE_CLICK_MS);
    }

    static int captureSkipSecondsFromPlayback(
            boolean intro, int currentPlayerPosMs, int currentPlayerDurMs) {
        return KinoPlaybackControlsPolicy.captureSkipSecondsFromPlayback(
                intro, currentPlayerPosMs, currentPlayerDurMs);
    }

    static int resolveSkipDialogWidthPx(int windowWidthPx, int maxWidthPx, int horizontalMarginPx) {
        return KinoPlaybackControlsPolicy.resolveSkipDialogWidthPx(
                windowWidthPx, maxWidthPx, horizontalMarginPx);
    }

    static boolean shouldRecreateMarkerHost(
            boolean hasExisting, boolean sameEpisode, boolean sameLine, boolean valid) {
        return KinoPlaybackControlsPolicy.shouldRecreateMarkerHost(
                hasExisting, sameEpisode, sameLine, valid);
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
        return KinoPlaybackControlsPolicy.shouldEnableNativeRepeatOne(
                repeatMode, noOutroSkip, SESSION_SLEEP_TIMER.isEndOfEpisodeMode());
    }

    boolean startsFromBeginning() {
        if (a.resumeAt > 0 || (a.playingBookmark != null && a.playingBookmark.position > 0))
            return false;
        return a.resumeAt < 0 || introPosition(0) == 0;
    }

    int introPosition(int duration) {
        if (!PlayerHudPrefs.isSkipIntroEnabled(a)) return 0;
        int manual = getVideoIntro(a, site, video);
        int autoSec = (manual > 0) ? manual : (!communitySkipManualOnly && communityIntroStartSec <= 3 ? communityIntroSec : 0);
        int legacy = autoSec * 1000;
        return !a.isLive() && !a.isCast()
                ? (int) Math.min(Integer.MAX_VALUE, markers().effective(true, duration, legacy))
                : legacy;
    }

    long outroPosition(int duration) {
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
        return KinoPlaybackControlsPolicy.resolveEffectiveSeasonForPlayback(video, activeEp, title);
    }

    private void resolveCommunitySkipIfNeeded(final int durationMs) {
        PlaybackSkipCoordinator.resolveCommunitySkipIfNeeded(this, durationMs);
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

    private void maybeLearnSeriesIntroFromSeek(int fromMs, int toMs) {
        PlaybackSkipCoordinator.maybeLearnSeriesIntroFromSeek(this, fromMs, toMs);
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
        return KinoPlaybackControlsPolicy.shouldCloseDetachedSegmentCache(
                hasTrackedCache, viewHasSegmentCache);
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
        return KinoPlaybackControlsPolicy.shouldHoldSeekTargetPosition(
                actualPositionMs, seekTargetMs, elapsedSinceSeekMs, seekInFlight);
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
        return KinoPlaybackEpisodeAndLineMenus.buildEpisodePickerLabels(this, line, start, count);
    }

    void chooseEpisodes() {
        KinoPlaybackEpisodeAndLineMenus.chooseEpisodes(this);
    }

    void chooseEpisodePage(Cms.Line line, int page) {
        KinoPlaybackEpisodeAndLineMenus.chooseEpisodePage(this, line, page);
    }

    void chooseEpisodeGroupList(Cms.Line line, int currentGroup) {
        KinoPlaybackEpisodeAndLineMenus.chooseEpisodeGroupList(this, line, currentGroup);
    }

    void chooseLine() {
        chooseLine(null);
    }

    void chooseLine(Runnable onCancelBack) {
        if (site != null && !"live".equals(site.key)) {
            TvInPlayerSourceSwitcher.chooseLineOrSource(a, this, onCancelBack);
            return;
        }
        KinoPlaybackEpisodeAndLineMenus.chooseLineBubble(this, onCancelBack);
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
        PlaybackSkipCoordinator.showIntroSkipUndoBanner(this);
    }

    void hideIntroSkipUndoBanner() {
        PlaybackSkipCoordinator.hideIntroSkipUndoBanner(this);
    }

    boolean isIntroSkipUndoActive() {
        return PlaybackSkipCoordinator.isIntroSkipUndoActive(this);
    }

    boolean tryUndoAutoIntroSkipOnOk() {
        return PlaybackSkipCoordinator.tryUndoAutoIntroSkipOnOk(this);
    }

    private void undoAutoIntroSkipToStart() {
        PlaybackSkipCoordinator.undoAutoIntroSkipToStart(this);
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

    boolean step(int direction, boolean automatic) {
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
        KinoPlaybackEngineMenus.speed(this);
    }

    void aspect() {
        aspect(null);
    }

    void aspect(Runnable onCancelBack) {
        KinoPlaybackEngineMenus.aspect(this, onCancelBack);
    }

    void openExternalPlayer() {
        KinoPlaybackEngineMenus.openExternalPlayer(this);
    }

    void engine() {
        engine(null);
    }

    void engine(Runnable onCancelBack) {
        KinoPlaybackEngineMenus.engine(this, onCancelBack);
    }

    void output() {
        output(null);
    }

    void output(Runnable onCancelBack) {
        KinoPlaybackEngineMenus.output(this, onCancelBack);
    }

    void decoder() {
        decoder(null);
    }

    void decoder(Runnable onCancelBack) {
        KinoPlaybackEngineMenus.decoder(this, onCancelBack);
    }

    void decoderMenu() {
        decoderMenu(null);
    }

    void decoderMenu(Runnable onCancelBack) {
        KinoPlaybackEngineMenus.decoderMenu(this, onCancelBack);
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
        PlaybackSkipCoordinator.skip(this, intro);
    }

    private void openSkipEditDialog(boolean intro) {
        PlaybackSkipCoordinator.openSkipEditDialog(this, intro);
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

    String skipMenuSummary() {
        return PlaybackSkipCoordinator.skipMenuSummary(this);
    }

    private String buildCloudRecognitionHeader() {
        return PlaybackSkipCoordinator.buildCloudRecognitionHeader(this);
    }

    void openMergedSkipPanel(Runnable onCancelBack) {
        PlaybackSkipCoordinator.openMergedSkipPanel(this, onCancelBack);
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

    void triggerSleepExpiry() {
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
        PlaybackSkipCoordinator.executeSkipAction(this, intro, targetPositionMs);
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

    private void toggleTopRightHudPref(String clockKey, boolean nextClock) {
        KinoPlaybackMoreMenu.toggleTopRightHudPref(this, clockKey, nextClock);
    }

    void more(int initialFocusActionIndex) {
        KinoPlaybackMoreMenu.more(this, initialFocusActionIndex);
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
        if (width <= 0 || height <= 0) return;
        int screenW = a.playbackLayer.getWidth();
        int screenH = a.playbackLayer.getHeight();
        if (screenW <= 0 || screenH <= 0) {
            a.playbackLayer.post(
                    () -> {
                        if (a.playbackControls == this
                                && videoWidth > 0
                                && videoHeight > 0
                                && a.playbackLayer.getWidth() > 0
                                && a.playbackLayer.getHeight() > 0) {
                            resize(videoWidth, videoHeight);
                        }
                    });
            return;
        }
        int w = screenW,
                h = screenH,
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
            a.playerChrome.updateVideoLayoutMetrics(screenW, screenH, w, h);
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
