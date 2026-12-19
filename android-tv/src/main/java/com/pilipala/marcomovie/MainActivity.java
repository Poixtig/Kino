package com.pilipala.marcomovie;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.*;
import android.os.*;
import android.util.LruCache;
import android.view.*;
import android.view.animation.DecelerateInterpolator;
import android.widget.*;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Independent first native build. No original APK code or artwork is embedded. */
public final class MainActivity extends Activity {
    static final int WHITE = 0xfff5f5f7, MUTED = 0xffa1a1aa, DARK = 0xff101013;

    private static ThreadPoolExecutor boundedTvPool(int maxThreads, final String threadName) {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        maxThreads,
                        maxThreads,
                        25L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(),
                        new ThreadFactory() {
                            @Override
                            public Thread newThread(final Runnable r) {
                                Thread t =
                                        new Thread(
                                                () -> {
                                                    try {
                                                        android.os.Process.setThreadPriority(
                                                                android.os.Process
                                                                        .THREAD_PRIORITY_BACKGROUND);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    r.run();
                                                },
                                                threadName);
                                t.setDaemon(true);
                                return t;
                            }
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService worker = boundedTvPool(4, "tv-worker");
    final ExecutorService pageWorker = boundedTvPool(3, "tv-page");
    final ExecutorService details = boundedTvPool(4, "tv-details");
    final DetailCache detailCache = new DetailCache();
    final SingleFlight<String> detailFlights = new SingleFlight<>();
    Future<?> detailPrefetch;
    final List<Future<?>> pageRequests = new ArrayList<>();
    final ExecutorService artwork = boundedTvPool(10, "tv-artwork");
    final List<Future<?>> artworkRequests = new ArrayList<>();
    final ExecutorService phoneticWork = boundedTvPool(1, "tv-phonetic");
    final java.util.concurrent.atomic.AtomicBoolean phoneticInitScheduled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    final LinkedHashSet<String> pendingTitles = new LinkedHashSet<>();
    final Runnable learnPendingTitles = this::learnPendingTitles;

    void learnPendingTitles() {
        SourceController.learnPendingTitles(this);
    }

    UpdateScreen updateScreen;
    final Runnable automaticUpdate =
            new Runnable() {
                public void run() {
                    if (!foreground) return;
                    if (!layoutReady
                            || isOwnModalDialogShowing()
                            || (lastUserInteractionUptimeMs > 0L
                                    && SystemClock.uptimeMillis() - lastUserInteractionUptimeMs
                                            < 3500L)) {
                        ui.postDelayed(this, 4000);
                        return;
                    }
                    if (current != null && current.home && appDialog == null) {
                        UpdateManager updates = UpdateManager.get(MainActivity.this);
                        updates.automatic();
                        if (updates.consumeNotice()) toast("发现新版，可在设置 → 软件更新查看");
                    }
                    ui.postDelayed(this, 60000);
                }
            };
    PlaybackLoading playbackLoading;
    View playbackLoadingFocus;
    int playbackResolveSerial;
    DanmuOwnership.RequestContext activeDanmuContext;
    final TvSourceCheck tvSourceCheck = new TvSourceCheck();
    GlobalSearchScreen searchScreen;
    Dialog sourceDialog, accountDialog;
    SourcePicker.Origin activePickerOrigin;
    final HomeSourceSwitchAnchor.LoadingGuardTracker loadingGuard =
            new HomeSourceSwitchAnchor.LoadingGuardTracker();
    MagnetStream magnetStream;
    // Assets only. Never publish an Activity's learned/private index into this template.
    private static volatile PhoneticSearchIndex sharedPhoneticDictionary;
    volatile PhoneticSearchIndex phonetic;
    final CountDownLatch phoneticReady = new CountDownLatch(1);
    ConfigStore configStore;
    TvMultiSourceStore multiSourceStore;
    PhoneConfigDialog phoneConfig;
    LiveSession liveSession;
    final Runnable tuneLiveNumber = this::commitLiveNumber;
    Runnable pendingLiveStep;
    LocalProxy localProxy;
    WebResolver webResolver;
    PlaybackControls playbackControls;
    TvMarkerHost markerHost;
    Cms.Line activeLine;
    Cms.Episode activeEpisode;
    int resumeAt;
    WatchHistory.Entry playingBookmark;
    String pendingRestoreHistoryKey = "";
    String pendingRestoreTitle = "";
    String pendingRestoreEpisode = "";
    WatchHistory.Entry historyFallbackBookmark;
    boolean historyFallbackInFlight;
    WatchHistory.PendingMigration pendingHistoryMigration;
    boolean deferPlayingBookmarkUntilMigrationCommit;
    long lastBookmarkSave;
    final ArrayDeque<Screen> back = new ArrayDeque<>();
    final LruCache<String, Bitmap> images =
            new LruCache<String, Bitmap>(10 * 1024 * 1024) {
                protected int sizeOf(String k, Bitmap b) {
                    return b.getByteCount();
                }
            };
    final HomeKeyTracker homeKeys = new HomeKeyTracker();
    Screen shortcutScreen;

    static final class GlassFreezeController implements PlayerTransitionHelper.GlassFreezeCallback {
        private static final class DeferredFrame {
            final GlassFreezeFrameLayout host;
            final Runnable ready;

            DeferredFrame(GlassFreezeFrameLayout host, Runnable ready) {
                this.host = host;
                this.ready = ready;
            }
        }

        private int freezeDepth;
        private final Runnable onUnfreeze;
        private final List<DeferredFrame> deferredFrames = new ArrayList<>();

        GlassFreezeController(Runnable onUnfreeze) {
            this.onUnfreeze = onUnfreeze;
        }

        @Override
        public void setGlassFrozen(boolean frozen) {
            List<DeferredFrame> toResume = null;
            boolean unfroze = false;
            synchronized (this) {
                if (frozen) {
                    freezeDepth++;
                } else if (freezeDepth > 0) {
                    freezeDepth--;
                    if (freezeDepth == 0) {
                        unfroze = true;
                        if (!deferredFrames.isEmpty()) {
                            toResume = new ArrayList<>(deferredFrames);
                            deferredFrames.clear();
                        }
                    }
                }
            }
            if (unfroze) {
                if (onUnfreeze != null) {
                    onUnfreeze.run();
                }
                resumeDeferred(toResume);
            }
        }

        void forceUnfreeze() {
            List<DeferredFrame> toResume = null;
            boolean unfroze = false;
            synchronized (this) {
                if (freezeDepth > 0) {
                    freezeDepth = 0;
                    unfroze = true;
                    if (!deferredFrames.isEmpty()) {
                        toResume = new ArrayList<>(deferredFrames);
                        deferredFrames.clear();
                    }
                }
            }
            if (unfroze) {
                if (onUnfreeze != null) {
                    onUnfreeze.run();
                }
                resumeDeferred(toResume);
            }
        }

        synchronized boolean isFrozen() {
            return freezeDepth > 0;
        }

        /**
         * Preserves real user {@code Prefs.REDUCED_TRANSPARENCY} without forcing frozen glass
         * surfaces to snap from their cached blurred {@code material} bitmaps to solid {@code
         * DARK_TINT}. Backdrop resampling is intercepted via {@link GlassFreezeFrameLayout} ({@link
         * com.pilipala.glass.GlassworkSurface.FrameSource}).
         */
        boolean shouldReduceTransparency(boolean userReducedTransparency) {
            return userReducedTransparency;
        }

        boolean deferCaptureIfFrozen(GlassFreezeFrameLayout host, Runnable ready) {
            if (ready == null) return false;
            synchronized (this) {
                if (freezeDepth <= 0) {
                    return false;
                }
                deferredFrames.add(new DeferredFrame(host, ready));
                return true;
            }
        }

        synchronized void clearDeferredForHost(GlassFreezeFrameLayout host) {
            for (int i = deferredFrames.size() - 1; i >= 0; i--) {
                if (deferredFrames.get(i).host == host) {
                    deferredFrames.remove(i);
                }
            }
        }

        synchronized int getDeferredCaptureCount() {
            return deferredFrames.size();
        }

        private void resumeDeferred(List<DeferredFrame> toResume) {
            if (toResume == null) return;
            for (int i = 0; i < toResume.size(); i++) {
                DeferredFrame item = toResume.get(i);
                if (isFrozen()) {
                    synchronized (this) {
                        for (int j = i; j < toResume.size(); j++) {
                            deferredFrames.add(toResume.get(j));
                        }
                    }
                    return;
                }
                item.host.dispatchUnfrozenFrame(item.ready);
            }
        }
    }

    /**
     * Root backdrop container implementing {@link com.pilipala.glass.GlassworkSurface.FrameSource}
     * so transitions freeze backdrop resampling before bitmap capture/blur while keeping existing
     * cached {@code material} bitmaps rendered smoothly on every child view (including independent
     * API 23+ hardware DisplayLists) and keeping {@code target.getBackground() instanceof
     * GlassworkSurface} intact.
     */
    static class GlassFreezeFrameLayout extends FrameLayout
            implements com.pilipala.glass.GlassworkSurface.FrameSource {
        private final GlassFreezeController freezeController;

        GlassFreezeFrameLayout(Context context, GlassFreezeController freezeController) {
            super(context);
            this.freezeController = freezeController;
        }

        @Override
        public void prepareGlassFrame(Runnable ready) {
            if (ready == null) return;
            if (freezeController != null && freezeController.deferCaptureIfFrozen(this, ready)) {
                return;
            }
            dispatchUnfrozenFrame(ready);
        }

        @Override
        public boolean glassFrameAdvancing() {
            if (freezeController != null && freezeController.isFrozen()) {
                return false;
            }
            com.pilipala.glass.GlassworkSurface.FrameSource child = findDescendantFrameSource(this);
            return child != null && child.glassFrameAdvancing();
        }

        void dispatchUnfrozenFrame(Runnable ready) {
            if (ready == null) return;
            com.pilipala.glass.GlassworkSurface.FrameSource child = findDescendantFrameSource(this);
            if (child != null) {
                child.prepareGlassFrame(ready);
            } else {
                ready.run();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (freezeController != null) {
                freezeController.clearDeferredForHost(this);
            }
            super.onDetachedFromWindow();
        }

        private static com.pilipala.glass.GlassworkSurface.FrameSource findDescendantFrameSource(
                ViewGroup group) {
            if (group == null) return null;
            for (int i = 0; i < group.getChildCount(); i++) {
                com.pilipala.glass.GlassworkSurface.FrameSource found =
                        findFrameSourceInSubtree(group.getChildAt(i));
                if (found != null) return found;
            }
            return null;
        }

        private static com.pilipala.glass.GlassworkSurface.FrameSource findFrameSourceInSubtree(
                View view) {
            if (view == null || view.getVisibility() != View.VISIBLE) return null;
            if (view instanceof com.pilipala.glass.GlassworkSurface.FrameSource) {
                return (com.pilipala.glass.GlassworkSurface.FrameSource) view;
            }
            if (view instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) view;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    com.pilipala.glass.GlassworkSurface.FrameSource found =
                            findFrameSourceInSubtree(vg.getChildAt(i));
                    if (found != null) return found;
                }
            }
            return null;
        }
    }

    FrameLayout newGlassBackdropRoot() {
        return new GlassFreezeFrameLayout(this, glassFreezeController);
    }

    final GlassFreezeController glassFreezeController =
            new GlassFreezeController(this::invalidateGlassBackdrop);

    private void invalidateGlassBackdrop() {
        if (root != null) {
            com.pilipala.glass.GlassworkSurface.invalidateBackdrop(root);
        }
    }

    Rect pendingDetailOrigin;
    PlayerTransitionHelper.TransitionHandle activeTransition;
    boolean pendingPlayerTransition;
    int transitionSerial;
    final Map<ViewGroup, Integer> savedOnboardingFocusability = new IdentityHashMap<>();
    final Map<View, Boolean> savedOnboardingViewFocusable = new IdentityHashMap<>();
    long startupCreatedAt,
            startupFirstFrameAt,
            startupReadMs,
            startupNavigationAt,
            startupContentAt;
    long startupSourceStartMs, startupCuratedBuildMs;
    int startupDramaCards;
    long startupCacheWaitMs, startupBuildMs;
    HomeScreen.StartupCache startupHomeCache;
    Runnable pendingStartupHome;
    private Thread startupSourceThread;
    boolean startupResumed;
    static boolean codecWarmupSubmitted;
    volatile boolean codecWarmupAllowed;
    int attachedScalePercent;
    HomeAmbient homeAmbient;
    HomeDock homeDock;
    FrameLayout root;
    LinearLayout body;
    ScrollView scroll;
    Screen current;
    Cms.Config config;
    android.content.SharedPreferences prefs;
    boolean privateMode, switchingPrivacy;

    @Override
    public File getFilesDir() {
        File base = super.getFilesDir();
        if (!privateMode) return base;
        File scoped = new File(base, "private-space");
        scoped.mkdirs();
        return scoped;
    }

    @Override
    public File getCacheDir() {
        File base = super.getCacheDir();
        if (!privateMode) return base;
        File scoped = new File(base, "private-space");
        scoped.mkdirs();
        return scoped;
    }

    static final int REQ_STORAGE_PERMISSION = 1409;
    Runnable pendingStorageAction;

    static boolean isManageAllFilesAction(String action) {
        return KinoUiLayoutPolicy.isManageAllFilesAction(action);
    }

    static List<String> storagePermissionFallbackActions(int sdkInt) {
        return KinoUiLayoutPolicy.storagePermissionFallbackActions(sdkInt);
    }

    int superCheckSelfPermission(String permission) {
        return super.checkSelfPermission(permission);
    }

    void superStartActivity(Intent intent, Bundle options) {
        super.startActivity(intent, options);
    }

    boolean hasFullStoragePermission() {
        return KinoMainStoragePermissions.hasFullStoragePermission(this);
    }

    boolean hasLegacyStorageWritePermission() {
        return KinoMainStoragePermissions.hasLegacyStorageWritePermission(this);
    }

    String storagePermissionStatusText() {
        return KinoMainStoragePermissions.storagePermissionStatusText(this);
    }

    void requestRuntimeStoragePermission(Runnable onAfter) {
        KinoMainStoragePermissions.requestRuntimeStoragePermission(this, onAfter);
    }

    boolean openTvStoragePermissionSettings() {
        return KinoMainStoragePermissions.openTvStoragePermissionSettings(this);
    }

    void ensureStoragePermissionForNetdisk(final Runnable proceed) {
        KinoMainStoragePermissions.ensureStoragePermissionForNetdisk(this, proceed);
    }

    @Override
    public void startActivity(Intent intent, Bundle options) {
        if (intent != null
                && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            String rawUrl = intent.getDataString();
            if (TvLanConfigBridge.isLocalProxyConfigUrl(rawUrl)) {
                ui.post(() -> showLanProxyConfigQr(rawUrl, "手机扫码网页配置"));
                return;
            }
        }
        if (intent != null && isManageAllFilesAction(intent.getAction())) {
            try {
                if (intent.resolveActivity(getPackageManager()) != null) {
                    super.startActivity(intent, options);
                    return;
                }
            } catch (Throwable ignored) {
            }
            if (openTvStoragePermissionSettings()) {
                return;
            }
        }
        try {
            super.startActivity(intent, options);
        } catch (android.content.ActivityNotFoundException | SecurityException err) {
            AppLog.w("MainActivity", "startActivity blocked/unhandled: " + err.getMessage(), null);
            toast("系统未找到可处理该操作的应用");
        }
    }

    void showLanProxyConfigQr(final String rawUrl, final String title) {
        KinoMainStoragePermissions.showLanProxyConfigQr(this, rawUrl, title);
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        KinoMainStoragePermissions.handlePermissionsResult(this, requestCode, grantResults);
    }

    @Override
    public int checkSelfPermission(String permission) {
        if (CspEngine.isStoragePermission(permission) && CspEngine.hasGrantedAllFilesAccess()) {
            return android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        return super.checkSelfPermission(permission);
    }

    @Override
    public int checkPermission(String permission, int pid, int uid) {
        if (CspEngine.isStoragePermission(permission) && CspEngine.hasGrantedAllFilesAccess()) {
            return android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        return super.checkPermission(permission, pid, uid);
    }

    boolean reduced, prepared, playing, foreground;
    int generation;
    int playbackSessionId;
    PlaybackController.StoppedPlayback stoppedTvPlayback;
    int blackScreenRecoveryCount;
    PlaybackOutputState playbackOutputState;
    static final int MAX_HOME_SNAPSHOTS = 8;
    final LinkedHashMap<String, SourceEngine> engines = new LinkedHashMap<>(16, 0.75f, true);
    final SingleFlight<SourceEngine> engineInitializations = new SingleFlight<>();
    final Map<String, HomeScreen.Snapshot> homeData =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, HomeScreen.Snapshot>(16, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(
                                Map.Entry<String, HomeScreen.Snapshot> eldest) {
                            return size() > MAX_HOME_SNAPSHOTS;
                        }
                    });
    AppDialog appDialog;
    FrameLayout playbackLayer;
    MiniDetails miniDetails;
    boolean miniMode;
    boolean changingMiniEpisode;
    FrameLayout playerOverlay;
    int quietResolveGeneration = -1;
    boolean controlsVisible = true;
    boolean playerLocked;
    Runnable hideControls;
    Runnable hideLockButton;
    PlayerChrome playerChrome;
    MoviePlayer player;
    com.pilipala.emby.EmbyLibrary.Reporter embyReporter;
    String configOrigin = "";
    TextView playStatus, playClock;
    final SeekGesture seekGesture = new SeekGesture();
    String seekStatus = "";
    boolean seekLightCapsuleMode;
    int seekGestureSerial;
    boolean suppressBackUpAfterSeekCancel;
    int activeSeekKeyCode;
    final Runnable seekPulse =
            new Runnable() {
                public void run() {
                    if (!seekGesture.active) return;
                    if (player == null
                            || !prepared
                            || current == null
                            || !current.player
                            || miniMode
                            || !foreground) {
                        finishSeek(false);
                        return;
                    }
                    seekGesture.advance(SystemClock.uptimeMillis());
                    previewSeek();
                    if (!seekLightCapsuleMode) {
                        scheduleHide();
                    }
                    ui.postDelayed(this, 100);
                }
            };

    public static final class Screen {
        Runnable render;
        String focus, homeReturnFocus;
        int scroll;
        int episodeFocus = -1;
        String episodeFocusLine = "";
        final EpisodeSelection selection = new EpisodeSelection();
        boolean player, home;
        String explicitlySelectedHomeSite;
        HomeScreen.State homeState;
        HomeScreen retainedHome;
        GlobalSearchScreen retainedSearch;

        /** True while a listing redirect (folder / action / cross-search) has not drawn a page. */
        boolean redirect;

        Screen(Runnable r) {
            render = r;
        }
    }

    /** Foreground activity that source extensions may need for dialogs; cleared on destroy. */
    static volatile MainActivity activeActivity;

    /**
     * Extension background threads must never take the whole app down. Main-thread errors and
     * crashes without extension frames still reach the system handler unchanged.
     */
    static boolean isPluginBackgroundCrash(Thread thread, Throwable error, Thread mainThread) {
        return ListingRoute.isPluginBackgroundCrash(thread, error, mainThread);
    }

    static void installPluginCrashGuard() {
        KinoMainStartupAndCrashGuard.installPluginCrashGuard();
    }

    static boolean hasDexClassLoaderFrame(Throwable error) {
        return KinoMainStartupAndCrashGuard.hasDexClassLoaderFrame(error);
    }

    static boolean shouldOpenAsTvCuratedDetail(boolean tvMode, Cms.Site site, Cms.Video v) {
        return KinoMainStartupAndCrashGuard.shouldOpenAsTvCuratedDetail(tvMode, site, v);
    }

    static Cms.Video toCuratedDetailVideo(Cms.Video v) {
        return KinoMainStartupAndCrashGuard.toCuratedDetailVideo(v);
    }

    /** Opens a list card without leaving an invisible redirect page in the back stack. */
    void openListing(Cms.Site s, Cms.Video v) {
        if (v == null) return;
        TvEpisodeFirstPaint.fromClick(() -> routeListing(s, v));
    }

    private void routeListing(Cms.Site s, Cms.Video v) {
        if ("folder".equalsIgnoreCase(v.tag)) {
            open(new Screen(() -> videos(s, v.id, v.title, 1, null)), true);
            return;
        }
        if (shouldOpenAsTvCuratedDetail(isTvDevice(), s, v)) {
            TvDetailHost.openCurated(this, toCuratedDetailVideo(v));
            return;
        }
        if (v.action != null && !v.action.isEmpty()) {
            sourceAction(s, v.action);
            return;
        }
        if ("action".equalsIgnoreCase(v.tag) && v.id != null && !v.id.isEmpty()) {
            sourceAction(s, v.id);
            return;
        }
        if (v.id != null && v.id.startsWith("msearch:")) {
            crossSearch(Cms.searchTitle(v));
            return;
        }
        if (SourceController.isConfigOrNetdiskActionCard(s, v)) {
            SourceController.sourceAction(this, s, v.id, true);
            return;
        }
        open(new Screen(() -> detail(s, v)), true);
    }

    /**
     * Called by a detail redirect that will not draw its own page. Restores the page underneath so
     * Back never re-runs the redirect forever.
     */
    void dropRedirect() {
        if (current != null && current.redirect && !back.isEmpty()) current = back.pop();
    }

    static boolean isRedirectListing(Cms.Video v) {
        return v != null && ListingRoute.isRedirect(v.tag, v.action, v.id);
    }

    /**
     * Detail pages reached for a folder, action or cross-search card hand over to the real page.
     * The invisible detail screen is removed first, so Back returns to the list instead of
     * re-opening the folder in a loop.
     */
    boolean redirectListing(Cms.Site s, Cms.Video v) {
        if (!isRedirectListing(v) && !SourceController.isConfigOrNetdiskActionCard(s, v)) {
            return false;
        }
        if (current != null) current.redirect = true;
        if (back.isEmpty() && "folder".equalsIgnoreCase(v.tag)) {
            open(new Screen(() -> videos(s, v.id, v.title, 1, null)), false);
            return true;
        }
        dropRedirect();
        openListing(s, v);
        return true;
    }

    interface Work<T> {
        T run() throws Exception;
    }

    interface Done<T> {
        void accept(T value) throws Exception;
    }

    static int[] viewportHint;
    boolean layoutReady, layoutIntro;
    int usableWidth, usableHeight;
    int formFactor = TvLayoutPolicy.FORM_TV;

    static int detectFormFactor(Context base, int widthPixels, int heightPixels, int densityDpi) {
        int smallestDp =
                densityDpi > 0
                        ? Math.round(Math.min(widthPixels, heightPixels) * 160f / densityDpi)
                        : 360;
        try {
            android.content.pm.ApplicationInfo appInfo =
                    base.getPackageManager()
                            .getApplicationInfo(
                                    base.getPackageName(),
                                    android.content.pm.PackageManager.GET_META_DATA);
            if (appInfo != null && appInfo.metaData != null) {
                String edition = appInfo.metaData.getString("com.pilipala.marcomovie.EDITION");
                if ("mobile".equals(edition)) {
                    return smallestDp >= 600
                            ? TvLayoutPolicy.FORM_TABLET
                            : TvLayoutPolicy.FORM_PHONE;
                }
                if ("tv".equals(edition)) {
                    return TvLayoutPolicy.FORM_TV;
                }
            }
        } catch (Exception ignored) {
        }
        boolean tvMode = false;
        try {
            UiModeManager uiMode = (UiModeManager) base.getSystemService(Context.UI_MODE_SERVICE);
            tvMode =
                    uiMode != null
                            && uiMode.getCurrentModeType()
                                    == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION;
        } catch (Exception ignored) {
        }
        boolean hasTouch = false;
        try {
            hasTouch =
                    base.getPackageManager()
                            .hasSystemFeature(
                                    android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
        } catch (Exception ignored) {
        }
        return TvLayoutPolicy.formFactor(tvMode, hasTouch, smallestDp);
    }

    private Boolean lowRamTvCached;

    boolean isTvDevice() {
        return true;
    }

    boolean isLowRamTv() {
        if (lowRamTvCached == null) {
            boolean lowRam = false;
            try {
                ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    lowRam =
                            GlobalSearchScreen.isLowRamMemoryClass(
                                    am.isLowRamDevice(),
                                    am.getMemoryClass(),
                                    Runtime.getRuntime().maxMemory());
                }
            } catch (Exception ignored) {
            }
            lowRamTvCached = lowRam;
        }
        return lowRamTvCached;
    }

    boolean isPortrait() {
        return TvLayoutPolicy.isPortrait(windowWidth(), windowHeight());
    }

    boolean useBottomDock() {
        return TvLayoutPolicy.useBottomDock(windowWidth(), windowHeight(), formFactor);
    }

    boolean useTopDock() {
        return !useLeftDock();
    }

    boolean useLeftDock() {
        return prefs.getInt(Prefs.TV_NAVIGATION_MODE, 0) == 1;
    }

    int navigationBarHeight() {
        return 0;
    }

    int windowWidth() {
        return usableWidth > 0 ? usableWidth : getResources().getDisplayMetrics().widthPixels;
    }

    int windowHeight() {
        return usableHeight > 0 ? usableHeight : getResources().getDisplayMetrics().heightPixels;
    }

    @Override
    protected void attachBaseContext(Context base) {
        android.util.DisplayMetrics screen = new android.util.DisplayMetrics();
        ((WindowManager) base.getSystemService(Context.WINDOW_SERVICE))
                .getDefaultDisplay()
                .getMetrics(screen);
        int detectedForm =
                detectFormFactor(base, screen.widthPixels, screen.heightPixels, screen.densityDpi);
        formFactor = detectedForm;
        int percent = base.getSharedPreferences(Prefs.FILE, 0).getInt(Prefs.UI_SCALE_PERCENT, 100);
        attachedScalePercent = percent;
        int[] hint = viewportHint;
        if (hint != null && hint[0] == screen.widthPixels && hint[1] == screen.heightPixels) {
            screen.widthPixels = hint[2];
            screen.heightPixels = hint[3];
        }
        android.content.res.Configuration layout =
                new android.content.res.Configuration(base.getResources().getConfiguration());
        layout.densityDpi =
                TvLayoutPolicy.deviceDensityDpi(
                        screen.widthPixels, screen.heightPixels, percent, detectedForm);
        float density = layout.densityDpi / 160f;
        if (detectedForm == TvLayoutPolicy.FORM_TV) {
            layout.screenWidthDp =
                    Math.round(Math.max(screen.widthPixels, screen.heightPixels) / density);
            layout.screenHeightDp =
                    Math.round(Math.min(screen.widthPixels, screen.heightPixels) / density);
        } else {
            layout.screenWidthDp = Math.round(screen.widthPixels / density);
            layout.screenHeightDp = Math.round(screen.heightPixels / density);
        }
        layout.smallestScreenWidthDp = Math.min(layout.screenWidthDp, layout.screenHeightDp);
        super.attachBaseContext(base.createConfigurationContext(layout));
    }

    @Override
    public void onCreate(Bundle b) {
        setTheme(R.style.AppTheme);
        super.onCreate(b);
        startupCreatedAt = SystemClock.elapsedRealtime();
        if (getWindow() != null) {
            getWindow().setFormat(android.graphics.PixelFormat.RGBA_8888);
        }
        privateMode = PrivacySpace.active;
        if (privateMode) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        activeActivity = this;
        installPluginCrashGuard();
        setRequestedOrientation(
                isTvDevice()
                        ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER);
        configStore = new ConfigStore(getFilesDir());
        multiSourceStore = new TvMultiSourceStore(getFilesDir());
        getWindow().getDecorView().setSystemUiVisibility(5894);
        prefs = getSharedPreferences(privateMode ? "movie-private" : Prefs.FILE, MODE_PRIVATE);
        CrashReportStore.noteExitState(this, CrashReportStore.ExitPhase.STARTUP, -1, -1);
        // Keep the watch guard tiny and ordered with onPause/onDestroy cleanup. The actual
        // restore, recursive cache cleanup, reads and subscription parsing run on a worker.
        final int priorBootCrashes = recordStartupBootGuard(getCacheDir());
        reduced = prefs.getBoolean(Prefs.REDUCED, false);
        {
            // Defer heavy cold-start pinyin/YAML parsing past initial TV navigation and any open
            // modal picker so worker & GC never starve the UI/RenderThread during cold opens.
            final Runnable deferredPhonetic =
                    new Runnable() {
                        private int deferCount;

                        @Override
                        public void run() {
                            if (isFinishing() || isDestroyed()) {
                                return;
                            }
                            if (isOwnModalDialogShowing()
                                    || (isRecentlyInteracting(3500L) && deferCount < 6)) {
                                deferCount++;
                                ui.postDelayed(this, 2500L);
                                return;
                            }
                            ensurePhoneticInitialized();
                        }
                    };
            ui.postDelayed(deferredPhonetic, 5500L);
        }
        layoutIntro = b == null || b.getBoolean("layout_initial_launch", false);
        if (b != null) {
            pendingRestoreHistoryKey = b.getString("kino_restore_history_key", "");
            pendingRestoreTitle = b.getString("kino_restore_title", "");
            pendingRestoreEpisode = b.getString("kino_restore_episode", "");
        }
        root = newGlassBackdropRoot();
        root.setBackgroundColor(DARK);
        presentRoot(root, false);
        if (isTvDevice()) {
            observeStartupDraw();
            TvFocusSound.prewarm(this);
            root.getViewTreeObserver()
                    .addOnGlobalFocusChangeListener(
                            (oldFocus, newFocus) ->
                                    TvFocusSound.onFocusMoved(
                                            MainActivity.this, oldFocus, newFocus));
        }
        root.addOnLayoutChangeListener(
                new View.OnLayoutChangeListener() {
                    public void onLayoutChange(
                            View view,
                            int l,
                            int t,
                            int r,
                            int bottom,
                            int ol,
                            int ot,
                            int or,
                            int ob) {
                        int width = r - l, height = bottom - t;
                        if (width <= 0 || height <= 0) return;
                        view.removeOnLayoutChangeListener(this);
                        usableWidth = width;
                        usableHeight = height;
                        int expected =
                                TvLayoutPolicy.deviceDensityDpi(
                                        width,
                                        height,
                                        prefs.getInt(Prefs.UI_SCALE_PERCENT, 100),
                                        formFactor);
                        if (viewportHint == null
                                && expected != getResources().getDisplayMetrics().densityDpi) {
                            android.util.DisplayMetrics display = new android.util.DisplayMetrics();
                            getWindowManager().getDefaultDisplay().getMetrics(display);
                            viewportHint =
                                    new int[] {
                                        display.widthPixels, display.heightPixels, width, height
                                    };
                            recreate();
                            return;
                        }
                        // Resolving enabled sources gates every actionable home entry. The
                        // general worker pool runs at background priority alongside cache jobs.
                        startupSourceThread =
                                new Thread(
                                        () -> {
                                            try {
                                                android.os.Process.setThreadPriority(
                                                        android.os.Process.THREAD_PRIORITY_DEFAULT);
                                            } catch (SecurityException ignored) {
                                                // Some vendor builds keep the priority inherited
                                                // from the UI thread.
                                            }
                                            loadStartupSources(priorBootCrashes);
                                        },
                                        "tv-startup-sources");
                        startupSourceThread.start();
                    }
                });
    }

    private void loadStartupSources(int priorBootCrashes) {
        KinoMainSourceBootstrap.loadStartupSources(this, priorBootCrashes);
    }

    void openStartupHomeIfResumed() {
        if (!startupResumed || pendingStartupHome == null || isFinishing() || isDestroyed()) return;
        Runnable ready = pendingStartupHome;
        pendingStartupHome = null;
        ready.run();
        if (pendingRestoreHistoryKey != null && !pendingRestoreHistoryKey.isEmpty()) {
            ui.postDelayed(this::offerProcessDeathResumeIfNeeded, 650L);
        }
    }

    private void offerProcessDeathResumeIfNeeded() {
        KinoMainStartupAndCrashGuard.offerProcessDeathResumeIfNeeded(this);
    }

    static void resizeStartupArtworkPool(ThreadPoolExecutor pool, int cap) {
        if (cap > pool.getMaximumPoolSize()) pool.setMaximumPoolSize(cap);
        pool.setCorePoolSize(cap);
        if (cap < pool.getMaximumPoolSize()) pool.setMaximumPoolSize(cap);
    }

    void finishStartup(int priorBootCrashes) {
        if (!prefs.getBoolean("tv_top_nav_default_v1", false)) {
            SharedPreferences.Editor migration = prefs.edit();
            if (!prefs.contains(Prefs.TV_NAVIGATION_MODE)) {
                migration.putInt(Prefs.TV_NAVIGATION_MODE, 0).putInt(Prefs.TV_DOCK_POSITION, 1);
            }
            migration.putBoolean("tv_top_nav_default_v1", true).apply();
        }
        WatchHistory.historyCorrupted = prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false);
        if (WatchHistory.historyCorrupted) {
            ui.post(() -> toast("检测到观看历史数据损坏，已自动备份至本地。为保护数据，已暂停历史更新与云端覆盖。"));
        }
        reduced = prefs.getBoolean(Prefs.REDUCED, false);
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                int memClass = am.getMemoryClass();
                images.resize(ImageDecodePolicy.cacheBytes(memClass));
                com.poixtig.kino.core.KinoImageBudget.registerTrimHandler(
                        level -> ImageLoader.trimMemory(this, level));
                ImmersivePoster.applyMemoryBudget(memClass);
                if (artwork instanceof ThreadPoolExecutor) {
                    boolean lowRam =
                            GlobalSearchScreen.isLowRamMemoryClass(
                                    am.isLowRamDevice(),
                                    memClass,
                                    Runtime.getRuntime().maxMemory());
                    int cap = lowRam ? 8 : 12;
                    ThreadPoolExecutor artPool = (ThreadPoolExecutor) artwork;
                    resizeStartupArtworkPool(artPool, cap);
                }
            }
            if (isTvDevice()) {
                ImageLoader.prewarmDiskIndexAsync(this);
                ImmersivePoster.prewarmDiskIndexAsync(this);
            }
        } catch (Exception ignored) {
        }
        String crashedSite = prefs.getString(Prefs.LOADING_SITE, "");
        boolean recoveredFromCrash = crashedSite != null && !crashedSite.isEmpty();
        if (recoveredFromCrash || priorBootCrashes >= 2) {
            String selected = prefs.getString(Prefs.SELECTED_SITE, "");
            if (HomeScreen.canRestoreDeferredLibrary(
                    isTvDevice() && !privateMode, config, selected, crashedSite)) {
                // The public home can show this source without executing the failed operation.
                prefs.edit().putString(Prefs.LOADING_SITE, "").apply();
            } else {
                clearRecoveredCrashSite(prefs);
            }
        }
        if (!reduced && !recoveredFromCrash && priorBootCrashes == 0 && config != null) {
            final String savedKey = prefs.getString(Prefs.SELECTED_SITE, "");
            if (savedKey != null && !savedKey.isEmpty()) {
                for (final Cms.Site s : config.sites) {
                    if (s != null
                            && savedKey.equals(s.key)
                            && available(s)
                            && shouldPrewarmSiteOnStartup(s)) {
                        worker.execute(
                                () -> {
                                    try {
                                        engine(s);
                                    } catch (Throwable ignored) {
                                    }
                                });
                        break;
                    }
                }
            }
        }
        long buildStart = SystemClock.elapsedRealtime();
        open(new Screen(() -> home()), false);
        startupBuildMs = SystemClock.elapsedRealtime() - buildStart;
        startupHomeCache = null;
        layoutReady = true;
        ui.postDelayed(() -> clearStartupBootGuard(getCacheDir()), 3500);
        ui.postDelayed(
                () -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!reduced && !recoveredFromCrash && priorBootCrashes < 2) {
                        prewarmSearchSourcesOnStartup();
                    }
                },
                1400L);
        ui.postDelayed(
                () -> {
                    if (isFinishing() || isDestroyed()) return;
                    worker.execute(() -> MagnetStream.cleanStaleSessions(MainActivity.this));
                    TvCacheManager.runStartupAutoCleanAsync(MainActivity.this);
                    if (!privateMode) {
                        CatalogScreen.prewarmTvHistoryThemeAsync(MainActivity.this);
                    }
                    if (!privateMode) {
                        CloudSyncDialog.pullOnStartup(MainActivity.this);
                        CrashReportDialog.maybePromptOnStartup(MainActivity.this);
                        if (priorBootCrashes < 2) {
                            SourceController.runDailyAutoUpdateIfNeeded(MainActivity.this, false);
                        }
                    }
                },
                4200L);
        if (recoveredFromCrash) {
            toast("上次加载该片源时异常退出，已自动重置片源选择");
        } else if (priorBootCrashes >= 2) {
            toast("检测到连续异常退出，已清理临时缓存并重置片源");
        } else if (priorBootCrashes == 1) {
            toast("检测到上次异常退出，已自动清理临时缓存");
        }
    }

    private void prewarmSearchSourcesOnStartup() {
        KinoMainStartupAndCrashGuard.prewarmSearchSourcesOnStartup(this);
    }

    static boolean startupHomeReady(
            boolean libraryReady, boolean libraryOnDemand, boolean visibleRecommendation) {
        return libraryReady || (libraryOnDemand && visibleRecommendation);
    }

    private static boolean visibleStartupAction(View action, Rect visible) {
        return action != null
                && action.isClickable()
                && action.isFocusable()
                && action.isEnabled()
                && action.isShown()
                && action.getGlobalVisibleRect(visible);
    }

    private static boolean visibleStartupRecommendation(HomeScreen home, Rect visible) {
        if (visibleStartupAction(home.curatedHeroBtn, visible)) return true;
        for (View poster : home.curatedDramaCards)
            if (visibleStartupAction(poster, visible)) return true;
        for (View poster : home.curatedMovieCards)
            if (visibleStartupAction(poster, visible)) return true;
        return false;
    }

    private void observeStartupDraw() {
        View decor = getWindow().getDecorView();
        final Rect visible = new Rect();
        decor.getViewTreeObserver()
                .addOnPreDrawListener(
                        new ViewTreeObserver.OnPreDrawListener() {
                            @Override
                            public boolean onPreDraw() {
                                if (startupFirstFrameAt == 0)
                                    startupFirstFrameAt = SystemClock.elapsedRealtime();
                                boolean modal = appDialog != null && appDialog.isShowing();
                                View focus =
                                        modal ? appDialog.getCurrentFocus() : getCurrentFocus();
                                if (!layoutReady
                                        || !foreground
                                        || current == null
                                        || focus == null
                                        || !focus.isShown()
                                        || !focus.isFocusable()) return true;
                                if (startupNavigationAt == 0)
                                    startupNavigationAt = SystemClock.elapsedRealtime();
                                if (!current.home && !modal)
                                    return true;
                                if (current.homeState != null
                                        && !modal) {
                                    HomeScreen home = current.retainedHome;
                                    boolean libraryOnDemand =
                                            home != null
                                                    && home.libraryAction != null
                                                    && home.libraryAction.isShown()
                                                    && home.libraryAction.isEnabled();
                                    if (!startupHomeReady(
                                            current.homeState.ready,
                                            libraryOnDemand,
                                            !current.homeState.ready
                                                    && libraryOnDemand
                                                    && visibleStartupRecommendation(home, visible)))
                                        return true;
                                }
                                startupContentAt = SystemClock.elapsedRealtime();
                                decor.getViewTreeObserver().removeOnPreDrawListener(this);
                                if (android.util.Log.isLoggable(
                                        "MarcoStartupPerf", android.util.Log.DEBUG)) {
                                    android.util.Log.i(
                                            "MarcoStartupPerf",
                                            "first_frame_ms="
                                                    + (startupFirstFrameAt - startupCreatedAt)
                                                    + " nav_ms="
                                                    + (startupNavigationAt - startupCreatedAt)
                                                    + " home_ms="
                                                    + (startupContentAt - startupCreatedAt)
                                                    + " source_read_ms="
                                                    + startupReadMs
                                                    + " cache_wait_ms="
                                                    + startupCacheWaitMs
                                                    + " home_build_ms="
                                                    + startupBuildMs
                                                    + " source_start_ms="
                                                    + startupSourceStartMs
                                                    + " curated_build_ms="
                                                    + startupCuratedBuildMs
                                                    + " first_shelf_cards="
                                                    + startupDramaCards);
                                }
                                reportFullyDrawn();
                                if (current.home && !modal) {
                                    schedulePlaybackCodecWarmup(decor);
                                }
                                return true;
                            }
                        });
    }

    private void schedulePlaybackCodecWarmup(View decor) {
        KinoMainStartupAndCrashGuard.schedulePlaybackCodecWarmup(this, decor);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!layoutReady || root == null) return;
        root.post(this::syncRootDimensions);
        ui.postDelayed(this::syncRootDimensions, 140);
    }

    void syncRootDimensions() {
        if (isFinishing() || isDestroyed() || root == null || !layoutReady) return;
        int w = root.getWidth(), h = root.getHeight();
        if (w <= 0 || h <= 0) return;
        boolean orientationFlipped = (w < h) != (usableWidth < usableHeight);
        if (w != usableWidth || h != usableHeight) {
            usableWidth = w;
            usableHeight = h;
            if (current != null && current.player) {
                if (playerChrome != null) playerChrome.relayout();
                if (playbackControls != null)
                    playbackControls.resize(
                            playbackControls.videoWidth, playbackControls.videoHeight);
            } else if (current != null && orientationFlipped) {
                refresh();
            }
        }
    }

    void watchRootLayout(FrameLayout targetRoot) {
        if (targetRoot == null) return;
        targetRoot.addOnLayoutChangeListener(
                (view, l, t, r, b, ol, ot, or, ob) -> {
                    int w = r - l, h = b - t;
                    if (w <= 0 || h <= 0 || !layoutReady || view != root) return;
                    if (w != usableWidth || h != usableHeight) {
                        ui.post(this::syncRootDimensions);
                    }
                });
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("layout_initial_launch", !layoutReady && layoutIntro);
        if (current != null && current.player && playbackControls != null && !isLive()) {
            savePlaybackHistory(true);
            if (playingBookmark != null) {
                out.putString("kino_restore_history_key", playingBookmark.key());
                out.putString(
                        "kino_restore_title",
                        playingBookmark.title != null ? playingBookmark.title : "");
                out.putString(
                        "kino_restore_episode",
                        playingBookmark.episode != null ? playingBookmark.episode : "");
            }
        }
        super.onSaveInstanceState(out);
    }

    int dp(float x) {
        return Math.round(x * getResources().getDisplayMetrics().density);
    }

    void glass(View view, float radius) {
        com.pilipala.glass.GlassworkSurface.attach(
                view,
                root,
                dp(radius),
                () ->
                        glassFreezeController.shouldReduceTransparency(
                                prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)));
    }

    GradientDrawable bg(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    TextView text(String s, float size, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setFontFeatureSettings("kern");
        return t;
    }

    LinearLayout vertical() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }

    LinearLayout row() {
        LinearLayout v = new LinearLayout(this);
        v.setOrientation(LinearLayout.HORIZONTAL);
        v.setBaselineAligned(false);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    void gap(LinearLayout p, int n) {
        View v = new View(this);
        p.addView(v, new LinearLayout.LayoutParams(1, dp(n)));
    }

    void paragraph(String s) {
        TextView t = text(s, 16, MUTED);
        t.setLineSpacing(dp(5), 1);
        body.addView(t);
        gap(body, 14);
    }

    Button button(String label, String key, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(15);
        b.setTextColor(WHITE);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(20), dp(9), dp(20), dp(9));
        b.setBackground(bg(0xff242429, 12));
        b.setTag(key);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setOnClickListener(v -> action.run());
        pressFeedback(b);
        b.setOnFocusChangeListener(
                (v, f) ->
                        FocusMotion.style(
                                this,
                                b,
                                f,
                                0xff242429,
                                WHITE,
                                12,
                                WHITE,
                                DARK,
                                false,
                                1f));
        return b;
    }

    void pressFeedback(View view) {
        view.setOnTouchListener(
                (v, event) -> {
                    
                    if (event.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                        v.requestFocus();
                        FocusMotion.press(this, v, true);
                    } else if (event.getAction() == android.view.MotionEvent.ACTION_UP
                            || event.getAction() == android.view.MotionEvent.ACTION_CANCEL)
                        FocusMotion.press(this, v, false);
                    return false;
                });
        view.setOnKeyListener(
                (v, key, event) -> {
                    FocusMotion.key(this, v, key, event);
                    return false;
                });
    }

    Button navButton(String label, String key, Runnable action) {
        Button b = button(label, key, action);
        b.setTextSize(13.5f);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        if (isTvDevice()) {
            TvPageSurface.button(this, b, 20);
            return b;
        }
        GradientDrawable pill = bg(0xff282832, 19);
        pill.setStroke(Math.max(1, dp(1)), 0x26ffffff);
        b.setBackground(pill);
        b.setTextColor(0xffe6e6ee);
        b.setOnFocusChangeListener(
                (v, f) ->
                        FocusMotion.style(
                                this,
                                b,
                                f,
                                0xff282832,
                                WHITE,
                                19,
                                0xffe6e6ee,
                                DARK,
                                false,
                                1f));
        return b;
    }

    void chooseOrImport() {
        if (hasZeroEnabledSubscriptions() || hasNoEnabledVodSitesWithEnabledSubscriptions()) {
            SourcePicker.showManageSubscriptions(this);
            return;
        }
        if (config == null) importDialog();
        else chooseSources();
    }

    void addButton(LinearLayout p, Button b) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(dp(4), dp(5), dp(10), dp(8));
        p.addView(b, lp);
    }

    int statusBarHeight() {
        int best = 0;
        try {
            if (getWindow() != null && getWindow().getDecorView() != null) {
                WindowInsets insets = getWindow().getDecorView().getRootWindowInsets();
                if (insets != null) {
                    best = Math.max(best, insets.getSystemWindowInsetTop());
                    if (Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                        best = Math.max(best, insets.getDisplayCutout().getSafeInsetTop());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            int resId =
                    android.content.res.Resources.getSystem()
                            .getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                best =
                        Math.max(
                                best,
                                android.content.res.Resources.getSystem()
                                        .getDimensionPixelSize(resId));
            }
        } catch (Exception ignored) {
        }
        try {
            int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                best = Math.max(best, getResources().getDimensionPixelSize(resId));
            }
        } catch (Exception ignored) {
        }
        return best;
    }

    /**
     * Persistent TV stage host that switches between retained fullscreen roots (Home / Search /
     * History) without toggling {@code View.INVISIBLE} <-> {@code View.VISIBLE}: on Android 9,
     * toggling visibility dispatches {@code Drawable.setVisible} across ~450 Home views and
     * invalidates every hardware RenderNode (~52 ms DrawStart->SyncQueued stall on every BACK).
     * Instead, retained siblings stay {@code VISIBLE} with preserved hardware DisplayLists while
     * {@link #dispatchDraw}, {@link #onMeasure}, {@link #onLayout}, {@link #addFocusables}, {@link
     * #addChildrenForAccessibility}, and {@link #dispatchTouchEvent} route strictly to {@link
     * #activeRoot}.
     */
    static final class TvStageLayout extends FrameLayout {
        View activeRoot;

        TvStageLayout(Context context) {
            super(context);
        }

        void setActiveRoot(View nextActive) {
            if (activeRoot == nextActive) return;
            activeRoot = nextActive;
            invalidate();
        }

        @Override
        public void onViewRemoved(View child) {
            super.onViewRemoved(child);
            if (activeRoot == child) {
                activeRoot = null;
            }
        }

        @Override
        protected void dispatchDraw(android.graphics.Canvas canvas) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                drawChild(canvas, active, getDrawingTime());
                return;
            }
            super.dispatchDraw(canvas);
        }

        @Override
        public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                return active.dispatchTouchEvent(ev);
            }
            return super.dispatchTouchEvent(ev);
        }

        @Override
        public void addFocusables(ArrayList<View> views, int direction, int focusableMode) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                active.addFocusables(views, direction, focusableMode);
                return;
            }
            super.addFocusables(views, direction, focusableMode);
        }

        @Override
        public void addChildrenForAccessibility(ArrayList<View> outChildren) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                outChildren.add(active);
                return;
            }
            super.addChildrenForAccessibility(outChildren);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            int wMode = MeasureSpec.getMode(widthMeasureSpec);
            int hMode = MeasureSpec.getMode(heightMeasureSpec);
            if (wMode == MeasureSpec.EXACTLY && hMode == MeasureSpec.EXACTLY && w > 0 && h > 0) {
                setMeasuredDimension(w, h);
                int childWSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
                int childHSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
                for (int i = 0, count = getChildCount(); i < count; i++) {
                    View child = getChildAt(i);
                    int vis = child.getVisibility();
                    if (vis == GONE) continue;
                    if (child != activeRoot
                            && child.getMeasuredWidth() == w
                            && child.getMeasuredHeight() == h) {
                        continue;
                    }
                    child.measure(childWSpec, childHSpec);
                }
                return;
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int w = right - left;
            int h = bottom - top;
            for (int i = 0, count = getChildCount(); i < count; i++) {
                View child = getChildAt(i);
                int vis = child.getVisibility();
                if (vis == GONE) continue;
                if (child != activeRoot
                        && !changed
                        && child.getLeft() == 0
                        && child.getTop() == 0
                        && child.getRight() == w
                        && child.getBottom() == h) {
                    continue;
                }
                child.layout(0, 0, w, h);
            }
        }
    }

    TvStageLayout tvStage;
    Object tvHistoryHostCache;
    FrameLayout retainedHistoryRoot;

    void attachPrewarmedHistoryRoot(FrameLayout historyRoot) {
        if (privateMode || historyRoot == null || tvStage == null) return;
        if (retainedHistoryRoot != null && retainedHistoryRoot != historyRoot) {
            if (retainedHistoryRoot.getParent() == tvStage && retainedHistoryRoot != root) {
                tvStage.removeView(retainedHistoryRoot);
            }
        }
        retainedHistoryRoot = historyRoot;
        if (historyRoot.getParent() == null) {
            historyRoot.setVisibility(View.VISIBLE);
            historyRoot.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            historyRoot.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            tvStage.addView(historyRoot, 0, new FrameLayout.LayoutParams(-1, -1));
        }
    }

    /**
     * Measures and lays out an occluded pre-warmed TV history root in place without disturbing
     * {@link TvStageLayout#activeRoot} or invalidating Home's hardware RenderNodes.
     */
    void layoutPrewarmedHistoryRoot(FrameLayout historyRoot) {
        if (privateMode || historyRoot == null || tvStage == null) return;
        if (historyRoot.getParent() != tvStage || tvStage.activeRoot == historyRoot) return;
        int w = tvStage.getWidth();
        int h = tvStage.getHeight();
        if (w <= 0 || h <= 0) return;
        int wSpec = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY);
        int hSpec = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY);
        historyRoot.measure(wSpec, hSpec);
        historyRoot.layout(0, 0, w, h);
    }

    void detachRetainedHistoryRoot() {
        FrameLayout old = retainedHistoryRoot;
        retainedHistoryRoot = null;
        tvHistoryHostCache = null;
        if (old != null && old != root && old.getParent() instanceof ViewGroup) {
            ((ViewGroup) old.getParent()).removeView(old);
        }
    }

    private boolean hasRetainedHomeInBackStack() {
        for (Screen s : back) {
            if (s != null
                    && s.home
                    && s.retainedHome != null
                    && s.retainedHome.retainedRoot != null) {
                return true;
            }
        }
        return false;
    }

    private FrameLayout retainedHomeRootInBackStack() {
        for (Screen s : back) {
            if (s != null
                    && s.home
                    && s.retainedHome != null
                    && s.retainedHome.retainedRoot != null) {
                return s.retainedHome.retainedRoot;
            }
        }
        return null;
    }

    private FrameLayout retainedSearchRootInBackStack() {
        for (Screen s : back) {
            if (s != null && s.retainedSearch != null && s.retainedSearch.retainedRoot != null) {
                return s.retainedSearch.retainedRoot;
            }
        }
        return null;
    }

    private boolean isSearchRetainedInBackStack(GlobalSearchScreen screen) {
        if (screen == null) return false;
        for (Screen s : back) {
            if (s != null && s.retainedSearch == screen && screen.retainedRoot != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Presents {@code nextRoot} inside a persistent TV stage container so navigating from Home to
     * secondary pages (History / Settings / Search / Detail) keeps {@code HomeScreen.retainedRoot}
     * (and any {@code GlobalSearchScreen.retainedRoot} under Detail) attached underneath (INVISIBLE
     * + FOCUS_BLOCK_DESCENDANTS), eliminating full-tree rebuilds on BACK.
     */
    void presentRoot(FrameLayout nextRoot, boolean preserveRetainedHome) {
        if (nextRoot == null) return;
        if (tvStage == null) {
            tvStage = new TvStageLayout(this);
            tvStage.setBackgroundColor(TvV17Theme.BACKGROUND);
            tvStage.setClipChildren(false);
            tvStage.setClipToPadding(false);
            setContentView(tvStage);
        }
        FrameLayout keepHome = preserveRetainedHome ? retainedHomeRootInBackStack() : null;
        FrameLayout keepSearch = preserveRetainedHome ? retainedSearchRootInBackStack() : null;
        boolean keepHistoryAllowed =
                !privateMode && retainedHistoryRoot != null && (current == null || !current.player);
        FrameLayout keepHistory = keepHistoryAllowed ? retainedHistoryRoot : null;
        if (nextRoot.getParent() == tvStage) {
            // Fast resume path: occlude preserved siblings in place without toggling
            // View.INVISIBLE (so Android 9 hardware RenderNodes stay valid) and remove transient
            // screens.
            for (int i = tvStage.getChildCount() - 1; i >= 0; i--) {
                View child = tvStage.getChildAt(i);
                if (child == nextRoot) continue;
                if ((keepHome != null && child == keepHome)
                        || (keepSearch != null && child == keepSearch)
                        || (keepHistory != null && child == keepHistory)) {
                    if (child instanceof ViewGroup) {
                        ViewGroup vg = (ViewGroup) child;
                        if (vg.getDescendantFocusability() != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                            vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                        }
                    }
                    if (child.getImportantForAccessibility()
                            != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                        child.setImportantForAccessibility(
                                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                    }
                } else {
                    tvStage.removeViewAt(i);
                }
            }
            if (nextRoot.getVisibility() != View.VISIBLE) {
                nextRoot.setVisibility(View.VISIBLE);
            }
            if (nextRoot.getDescendantFocusability() != ViewGroup.FOCUS_AFTER_DESCENDANTS) {
                nextRoot.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            }
            if (nextRoot.getImportantForAccessibility() != View.IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
                nextRoot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
            }
            tvStage.setActiveRoot(nextRoot);
            return;
        }
        for (int i = tvStage.getChildCount() - 1; i >= 0; i--) {
            View child = tvStage.getChildAt(i);
            if ((keepHome != null && child == keepHome)
                    || (keepSearch != null && child == keepSearch)
                    || (keepHistory != null && child == keepHistory)) {
                if (child instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) child;
                    if (vg.getDescendantFocusability() != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                        vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    }
                }
                if (child.getImportantForAccessibility()
                        != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                    child.setImportantForAccessibility(
                            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                }
            } else {
                tvStage.removeViewAt(i);
            }
        }
        if (nextRoot.getParent() instanceof ViewGroup) {
            ((ViewGroup) nextRoot.getParent()).removeView(nextRoot);
        }
        if (nextRoot.getVisibility() != View.VISIBLE) {
            nextRoot.setVisibility(View.VISIBLE);
        }
        if (nextRoot.getDescendantFocusability() != ViewGroup.FOCUS_AFTER_DESCENDANTS) {
            nextRoot.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        }
        if (nextRoot.getImportantForAccessibility() != View.IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            nextRoot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        }
        tvStage.setActiveRoot(nextRoot);
        tvStage.addView(nextRoot, new FrameLayout.LayoutParams(-1, -1));
    }

    /**
     * Fast TV page host for split-pane screens (e.g. GlobalSearchScreen) that manage their own
     * internal scrolling: skips creating a redundant outer TvScrollView and full-screen HomeAmbient
     * to avoid nested ScrollView double-measure stalls on Mali-450 TVs.
     */
    void renderDirectTvPage() {
        preparePage(false);
        root = newGlassBackdropRoot();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackgroundColor(TvV17Theme.BACKGROUND);
        homeAmbient = null;
        scroll = null;
        homeDock = null;
        body = vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        root.addView(body, new FrameLayout.LayoutParams(-1, -1));
        presentRoot(root, isTvDevice() && hasRetainedHomeInBackStack());
        watchRootLayout(root);
    }

    /**
     * Reuses a pre-built or retained direct TV page root (such as {@link CatalogScreen}'s history
     * host) without allocating a fresh backdrop root or duplicate layout-change listeners.
     */
    void presentDirectTvRoot(
            FrameLayout existingRoot, LinearLayout existingBody, boolean attachLayoutWatcher) {
        preparePage(false);
        root = existingRoot;
        homeAmbient = null;
        scroll = null;
        homeDock = null;
        body = existingBody;
        presentRoot(root, isTvDevice() && hasRetainedHomeInBackStack());
        if (attachLayoutWatcher) {
            watchRootLayout(root);
        }
    }

    void renderPage(String title, String eyebrow) {
        renderPage(title, eyebrow, false);
    }

    private void pauseOccludedHomeAnimations() {
        if (homeAmbient != null) homeAmbient.setStagePaused(true);
        if (scroll instanceof TvScrollView) ((TvScrollView) scroll).cancelMotion();
    }

    void preparePage(boolean navigation) {
        cancelActiveTransition();
        clearPlaybackLoading();
        cancelArtwork();
        cancelPageRequests();
        if (current != null) current.home = navigation;
        tvInitialFocus = null;
        if (searchScreen != null) {
            if (!navigation && isSearchRetainedInBackStack(searchScreen)) {
                searchScreen.pauseForChildPage();
            } else {
                searchScreen.close();
            }
            searchScreen = null;
        }
        stopWeb();
        stopMagnet();
        releasePlayer();
        if (navigation) pendingHistoryMigration = null;
        else pauseOccludedHomeAnimations();
        generation++;
    }

    void renderPage(String title, String eyebrow, boolean navigation) {
        preparePage(navigation);
        root = newGlassBackdropRoot();
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.setBackgroundColor(isTvDevice() ? TvV17Theme.BACKGROUND : DARK);
        int tvBgMode = HomeAmbient.effectiveBgMode(this);
        if (!navigation) TvPageSurface.applyBackdrop(this, root, tvBgMode);
        if (tvBgMode == Prefs.BG_MODE_WALLPAPER) {
            root.addView(ImageLoader.createAtmosphere(this), new FrameLayout.LayoutParams(-1, -1));
        }
        homeAmbient = null;
        boolean wantAmbient =
                isTvDevice()
                        ? (navigation
                                && (tvBgMode == Prefs.BG_MODE_ADAPTIVE
                                        || tvBgMode == Prefs.BG_MODE_GRADIENT))
                        : (navigation
                                && prefs.getBoolean(Prefs.HOME_AMBIENT, true)
                                && !prefs.getBoolean(Prefs.WALLPAPER_ENABLED, false));
        if (wantAmbient) {
            homeAmbient = new HomeAmbient(this);
            root.addView(homeAmbient, new FrameLayout.LayoutParams(-1, -1));
        }
        if (!isTvDevice() && navigation)
            root.addView(homeGradient(), new FrameLayout.LayoutParams(-1, -1));
        scroll = new TvScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setFillViewport(true);
        body =
                (isTvDevice() && scroll instanceof TvScrollView)
                        ? new TvScrollView.ViewportLinearLayout(this, (TvScrollView) scroll)
                        : vertical();
        body.setClipChildren(false);
        body.setClipToPadding(false);
        body.setPadding(dp(46), dp(26), dp(46), dp(44));
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        presentRoot(root, isTvDevice() && !navigation && hasRetainedHomeInBackStack());
        watchRootLayout(root);
        homeDock = null;
        if (navigation) {
            homeDock = new HomeDock(this);
            if (useBottomDock()) {
                body.setPadding(dp(18), statusBarHeight() + dp(14), dp(18), dp(86));
            } else if (homeDock.tvTopLabeled) {
                body.setPadding(
                        homeDock.leftSafeInsetPx(),
                        homeDock.topSafeInsetPx(),
                        homeDock.rightSafeInsetPx(),
                        dp(36));
            } else if (useTopDock()) {
                body.setPadding(dp(34), dp(18), dp(34), dp(36));
            } else if (useLeftDock()) {
                body.setPadding(
                        homeDock.leftSafeInsetPx(), dp(18), homeDock.rightSafeInsetPx(), dp(36));
            } else {
                body.setPadding(dp(34), dp(18), dp(34), dp(36));
            }
            if (!homeDock.tvLeft && !homeDock.tvTopLabeled) {
                if (homeDock.topMode) {
                    if (!title.isEmpty()) gap(body, 14);
                } else if (!title.isEmpty()) {
                    gap(body, 14);
                }
            }
        }
        if (!title.isEmpty()) {
            if (!isTvDevice() && eyebrow != null && !eyebrow.isEmpty()) {
                TextView eye = text(eyebrow, 12, 0xffa9c9f3);
                eye.setLetterSpacing(.15f);
                body.addView(eye);
                gap(body, 10);
            }
            TextView heading = text(title, isTvDevice() ? 28 : 36, TvV17Theme.TEXT);
            heading.setTypeface(null, Typeface.BOLD);
            body.addView(heading);
            gap(body, isTvDevice() ? 14 : 16);
        }
        if (!reduced) {
            body.setTranslationY(dp(4));
            body.animate()
                    .translationY(0)
                    .setDuration(140)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    /**
     * Soft home backdrop: a cool light from the top, deepening toward the bottom, with gentle side
     * shading. Sits above the poster colors or wallpaper and below all content.
     */
    View homeGradient() {
        boolean glowActive = homeAmbient != null && homeAmbient.getVisibility() == View.VISIBLE;
        GradientDrawable vertical =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        glowActive
                                ? new int[] {
                                    0x10000000, 0x00000000, 0x08060910, 0x22060910, 0x48060910
                                }
                                : new int[] {
                                    0x1c000000, 0x00000000, 0x18080a0f, 0x66080a0f, 0xb8080a0f
                                });
        GradientDrawable sides =
                new GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        glowActive
                                ? new int[] {0x22000000, 0x00000000, 0x00000000, 0x14000000}
                                : new int[] {0x38000000, 0x00000000, 0x00000000, 0x26000000});
        View scrim = new View(this);
        scrim.setTag("home-gradient");
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setBackground(
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[] {vertical, sides}));
        return scrim;
    }

    boolean available(Cms.Site s) {
        return SourceController.available(this, s);
    }

    int engineEpoch;

    SourceEngine engine(Cms.Site s) throws Exception {
        return SourceController.engine(this, s);
    }

    synchronized void ensureProxy(Cms.Config snapshot) throws IOException {
        SourceController.ensureProxy(this, snapshot);
    }

    void closeEngines() {
        SourceController.closeEngines(this);
    }

    Rect consumePendingDetailOrigin() {
        Rect rect = pendingDetailOrigin;
        pendingDetailOrigin = null;
        return rect;
    }

    void cancelActiveTransition() {
        transitionSerial++;
        pendingPlayerTransition = false;
        PlayerTransitionHelper.TransitionHandle handle = activeTransition;
        activeTransition = null;
        if (handle != null) {
            handle.cancel();
        }
        glassFreezeController.forceUnfreeze();
    }

    public static final class DetailPortalSelection {
        final View ambientPosterView;
        final View portalCardView;
        final RectF posterOriginPx;
        final Bitmap posterBitmap;

        DetailPortalSelection(
                View ambientPosterView,
                View portalCardView,
                RectF posterOriginPx,
                Bitmap posterBitmap) {
            this.ambientPosterView = ambientPosterView;
            this.portalCardView = portalCardView;
            this.posterOriginPx = posterOriginPx;
            this.posterBitmap = posterBitmap;
        }
    }

    static DetailPortalSelection resolveDetailPortalSelection(View detailLayer) {
        return KinoMainNavigationController.resolveDetailPortalSelection(detailLayer);
    }

    static Bitmap extractDetailPosterBitmap(View posterView) {
        return KinoMainNavigationController.extractDetailPosterBitmap(posterView);
    }

    void openScreenNow(Screen s, boolean history) {
        KinoMainNavigationController.openScreenNow(this, s, history);
    }

    void open(Screen s, boolean history) {
        KinoMainNavigationController.open(this, s, history);
    }

    static boolean shouldPostOnboardingContainerFocus(boolean tvMode) {
        return !tvMode;
    }

    static final class OnboardingFinishCoordinator {
        private final int initialScale;
        private boolean followUpActionRequested;
        private boolean recreateScheduled;
        private boolean recreateExecuted;

        OnboardingFinishCoordinator(int initialScale) {
            this.initialScale = initialScale;
        }

        boolean onFinished(int currentScale, Runnable postDeferredRecreate, Runnable restoreFocus) {
            if (currentScale != initialScale) {
                if (!followUpActionRequested && !recreateScheduled) {
                    recreateScheduled = true;
                    if (postDeferredRecreate != null) {
                        postDeferredRecreate.run();
                    }
                }
                return true;
            }
            if (!followUpActionRequested && restoreFocus != null) {
                restoreFocus.run();
            }
            return false;
        }

        boolean runDeferredRecreateIfStillNeeded(boolean activityAlive, Runnable recreateAction) {
            if (followUpActionRequested || recreateExecuted || !activityAlive) {
                recreateScheduled = false;
                return false;
            }
            recreateScheduled = false;
            recreateExecuted = true;
            if (recreateAction != null) {
                recreateAction.run();
            }
            return true;
        }

        boolean beginFollowUpAction(boolean activityAlive) {
            followUpActionRequested = true;
            recreateScheduled = false;
            return activityAlive && !recreateExecuted;
        }

        boolean isRecreateScheduled() {
            return recreateScheduled;
        }

        boolean isRecreateExecuted() {
            return recreateExecuted;
        }
    }

    void capture() {
        KinoMainNavigationController.capture(this);
    }

    /** Last focus placed by the app rather than the user; late content may replace only this. */
    View autoFocus;

    /**
     * Explicit initial TV focus target set by the current page renderer (e.g. left settings rail or
     * Update primary CTA).
     */
    View tvInitialFocus;

    void restore(Screen s) {
        KinoMainNavigationController.restore(this, s);
    }

    static View findVisibleFocusableByTag(View node, Object tag) {
        return KinoMainNavigationController.findVisibleFocusableByTag(node, tag);
    }

    void refresh() {
        capture();
        Screen s = current;
        s.render.run();
        restore(s);
    }

    void renderReturn(Screen screen) {
        KinoMainNavigationController.renderReturn(this, screen);
    }

    @Override
    public void onBackPressed() {
        if (!KinoMainNavigationController.handleBackPressed(this)) {
            super.onBackPressed();
        }
    }

    long firstBackUp, lastBackUp = -1;
    int quickBackCount;
    final Runnable pendingExitConfirmation =
            () -> {
                if (!isFinishing() && hasWindowFocus()) showExitConfirmation();
            };

    boolean handleQuickExit(KeyEvent event) {
        return KinoMainToastAndExitController.handleQuickExit(this, event);
    }

    void confirmExitApp() {
        KinoMainToastAndExitController.confirmExitApp(this);
    }

    private void showExitConfirmation() {
        KinoMainToastAndExitController.showExitConfirmation(this);
    }

    volatile boolean allowSystemFinish;

    void exitApp() {
        allowSystemFinish = true;
        super.finish();
    }

    private void interceptPluginFinish(String method) {
        // Source extensions share the host Activity. A failed or stale source request can
        // call finish from any thread, even after the user has opened a different screen.
        AppLog.w(
                "PluginGuard",
                "ignored unexpected Activity." + method + "() from extension",
                new Throwable());
    }

    @Override
    public void finish() {
        if (allowSystemFinish || switchingPrivacy) {
            super.finish();
            return;
        }
        interceptPluginFinish("finish");
    }

    @Override
    public void finishAffinity() {
        if (allowSystemFinish || switchingPrivacy) {
            super.finishAffinity();
            return;
        }
        interceptPluginFinish("finishAffinity");
    }

    @Override
    public void finishAndRemoveTask() {
        if (allowSystemFinish || switchingPrivacy) {
            super.finishAndRemoveTask();
            return;
        }
        interceptPluginFinish("finishAndRemoveTask");
    }

    void minimizePlayback() {
        PlaybackController.minimizePlayback(this);
    }

    void expandPlayback() {
        PlaybackController.expandPlayback(this);
    }

    /**
     * Pure-JVM toast layout policy returning {@code {bottomMargin, rightMargin, maxWidth}}.
     *
     * <p>Prevents two layout bugs: (1) computing maxWidth from an unlaid-out root ({@code parentW
     * == 0}) which collapsed toasts into an 80dp-wide vertical column, and (2) subtracting a
     * full-width top dock's width as {@code rightMargin} as if it were a right vertical rail.
     */
    static int[] computeToastLayout(
            int containerW,
            int dockW,
            int dockH,
            int dockGravity,
            int dockBottomMargin,
            int dockRightMargin,
            int dp10,
            int dp24,
            int dp32,
            int minWidthPx,
            int maxCapPx) {
        return KinoUiLayoutPolicy.computeToastLayout(
                containerW,
                dockW,
                dockH,
                dockGravity,
                dockBottomMargin,
                dockRightMargin,
                dp10,
                dp24,
                dp32,
                minWidthPx,
                maxCapPx);
    }

    void toast(String message) {
        KinoMainToastAndExitController.toast(this, message);
    }

    void cancelPageRequests() {
        com.poixtig.kino.core.KinoSourceRuntime.cancelAllPageJobs();
        for (Future<?> request : pageRequests) request.cancel(true);
        pageRequests.clear();
        ((ThreadPoolExecutor) pageWorker).purge();
        ((ThreadPoolExecutor) worker).purge();
        ((ThreadPoolExecutor) details).purge();
    }

    Future<?> submitPage(Runnable task) {
        Future<?> request = RequestScope.submit(pageWorker, task);
        for (int i = pageRequests.size() - 1; i >= 0; i--) {
            if (pageRequests.get(i).isDone()) pageRequests.remove(i);
        }
        pageRequests.add(request);
        return request;
    }

    void loadDetail(Cms.Site site, String id, Done<Cms.Video> done) {
        SourceController.loadDetail(this, site, id, done);
    }

    void loadDetail(Cms.Site site, String id, Done<Cms.Video> done, Done<Throwable> onError) {
        SourceController.loadDetail(this, site, id, done, onError);
    }

    <T> void load(String label, Work<T> task, Done<T> done) {
        SourceController.load(this, label, task, done);
    }

    String message(Throwable e) {
        return SourceController.message(e);
    }

    void notice(String s) {
        new AppDialog.Builder(this).setMessage(s).setPositiveButton("知道了", null).show();
    }

    void learnTitles(List<Cms.Video> videos) {
        SourceController.learnTitles(this, videos);
    }

    void ensurePhoneticInitialized() {
        if (phoneticInitScheduled.compareAndSet(false, true)) {
            initializePhonetic();
            if (!privateMode) {
                HotTitleCatalog.ensureLoadedAsync(this, null);
            }
        }
    }

    void initializePhonetic() {
        final boolean publicSpace = !privateMode;
        final SharedPreferences target = prefs;
        phoneticWork.execute(
                () -> {
                    try {
                        if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                            PinyinKeyboardModel.warmSharedDictionary(
                                    getAssets().open("search/pinyin-characters.tsv"));
                        }
                    } catch (Exception ignored) {
                    }
                    try {
                        PhoneticSearchIndex dictionary;
                        synchronized (MainActivity.class) {
                            if (sharedPhoneticDictionary == null)
                                sharedPhoneticDictionary =
                                        new PhoneticSearchIndex(
                                                getAssets().open("search/pinyin-characters.tsv"),
                                                getAssets().open("search/pinyin-phrases.dict.yaml"),
                                                getAssets().open("search/title-phrases.txt"));
                            dictionary = sharedPhoneticDictionary;
                        }
                        final PhoneticSearchIndex index = dictionary.newSession(publicSpace);
                        // Old cache/history stay byte-for-byte intact. They have no learning
                        // provenance,
                        // so rebuild suggestions from newly observed public titles instead of
                        // importing.
                        if (publicSpace)
                            try {
                                org.json.JSONArray saved =
                                        new org.json.JSONArray(
                                                target.getString(
                                                        Prefs.PHONETIC_PUBLIC_TITLES_V2, "[]"));
                                for (int i = 0; i < saved.length(); i++)
                                    index.learn(saved.optString(i));
                            } catch (Exception ignored) {
                            }
                        ui.post(
                                () -> {
                                    try {
                                        if (!isDestroyed()
                                                && !isFinishing()
                                                && !switchingPrivacy
                                                && publicSpace == !privateMode
                                                && prefs == target) phonetic = index;
                                    } finally {
                                        phoneticReady.countDown();
                                    }
                                });
                    } catch (Exception ignored) {
                        phoneticReady.countDown();
                    }
                });
    }

    void sourceAction(Cms.Site site, String action) {
        SourceController.sourceAction(this, site, action);
    }

    void pickDanmaku() {
        SourceController.pickDocument(this, 43, "这台电视没有文件选择器。");
    }

    void pickSubtitle() {
        SourceController.pickDocument(this, 42, "这台电视没有文件选择器，可安装文件管理器后再导入字幕。");
    }

    static final String FIRST_RUN_DECLARATION =
            "本产品仅为播放工具，不内置、不提供、不托管任何影视资源或配置地址。请自行合法获取内容与配置，并确保拥有相应使用权。";

    void home() {
        KinoMainSourceBootstrap.home(this);
    }

    void contentHome(Cms.Site site) {
        PlaybackControls.resetTvSessionSpeed();
        new HomeScreen(this, site).show();
    }

    void chooseSources() {
        SourcePicker.show(this);
    }

    long multiSourceRevision() {
        return multiSourceStore != null ? multiSourceStore.currentRevision() : 0L;
    }

    boolean hasZeroEnabledSubscriptions() {
        if (privateMode || multiSourceStore == null) return false;
        TvMultiSourceStore.State st = multiSourceStore.readState();
        return st.initialized && !st.subscriptions.isEmpty() && st.enabledCount() == 0;
    }

    boolean hasNoEnabledVodSitesWithEnabledSubscriptions() {
        if (privateMode || multiSourceStore == null) return false;
        TvMultiSourceStore.State st = multiSourceStore.readState();
        if (!st.initialized || st.enabledCount() <= 0) return false;
        return config == null || config.sites == null || config.sites.isEmpty();
    }

    boolean isSiteEnabledInMultiSource(String siteKey) {
        if (multiSourceStore == null || privateMode) return true;
        return multiSourceStore.isSiteCurrentlyEnabled(siteKey);
    }

    /**
     * Applies a newly built multi-source effective configuration on the UI thread, preserving
     * active playback sessions while updating browsing, search, and home catalog anchor cleanly.
     */
    void applyMultiSourceEffectiveBuild(
            TvMultiSourceStore.EffectiveBuild built,
            boolean keepCatalogAnchor,
            int anchorRelTopPx,
            int fallbackScrollY,
            String statusToast) {
        KinoMainSourceBootstrap.applyMultiSourceEffectiveBuild(
                this, built, keepCatalogAnchor, anchorRelTopPx, fallbackScrollY, statusToast);
    }

    void importDialog() {
        if (phoneConfig != null) phoneConfig.close();
        phoneConfig = new PhoneConfigDialog(this);
        phoneConfig.show();
    }

    void addressImportDialog() {
        SourceController.addressImportDialog(this);
    }

    void pickConfig() {
        SourceController.pickDocument(this, 41, "请用手机扫码选择配置文件");
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        SourceController.onActivityResult(this, request, result, data);
    }

    void saveConfig(Cms.Config c, String origin) throws Exception {
        SourceController.saveConfig(this, c, origin);
    }

    void categories(Cms.Site s) {
        CatalogScreen.categories(this, s);
    }

    void searchDialog(Cms.Site s) {
        globalSearchDialog();
    }

    void videos(Cms.Site s, String cat, String title, int page, String search) {
        CatalogScreen.videos(this, s, cat, title, page, search);
    }

    void cancelArtwork() {
        ImageLoader.cancel(this);
    }

    void poster(String address, ImageView image) {
        poster(address, image, false);
    }

    void poster(String address, ImageView image, boolean detail) {
        ImageLoader.poster(this, address, image, detail);
    }

    void detail(Cms.Site s, Cms.Video listing) {
        detail(s, listing, null);
    }

    void detail(Cms.Site s, Cms.Video listing, Cms.Video ready) {
        DetailScreen.show(this, s, listing, ready);
        if (root != null && android.os.Build.VERSION.SDK_INT > 23) {
            activeTransition = PlayerTransitionHelper.animateTvPageFade(root, true, reduced, null);
        }
    }

    void renderEpisodes(
            Cms.Site site, Cms.Video video, int lineIndex, int page, LinearLayout panel) {
        DetailScreen.renderEpisodes(this, site, video, lineIndex, page, panel, null);
    }

    void liveSources() {
        LiveController.liveSources(this);
    }

    void playLive(
            LiveCatalog.Source source, LiveCatalog.Channel channel, LiveCatalog.Stream stream) {
        LiveController.playLive(this, source, channel, stream);
    }

    boolean isLive() {
        return LiveController.isLive(this);
    }

    boolean isCast() {
        return false;
    }

    boolean liveStep(int direction) {
        return LiveController.liveStep(this, direction);
    }

    void chooseLiveChannel() {
        LiveController.chooseLiveChannel(this);
    }

    void chooseLiveStream() {
        LiveController.chooseLiveStream(this);
    }

    void clearLiveNumber() {
        LiveController.clearLiveNumber(this);
    }

    void commitLiveNumber() {
        LiveController.commitLiveNumber(this);
    }

    boolean liveKey(KeyEvent event) {
        if (liveSession == null || miniMode || current == null || !current.player) return false;
        return LiveController.liveKey(this, event);
    }

    void globalSearchDialog() {
        openSearch("");
    }

    void openSearch(String initial) {
        markUserInteraction();
        ensurePhoneticInitialized();
        if (config == null) {
            importDialog();
            return;
        }
        PlaybackControls.resetTvSessionSpeed();
        GlobalSearchScreen screen = new GlobalSearchScreen(this, initial);
        Screen s =
                new Screen(
                        () -> {
                            screen.resumeOrShow();
                            searchScreen = screen;
                        });
        s.retainedSearch = screen;
        open(s, true);
    }

    void crossSearch(String keyword) {
        openSearch(keyword);
    }

    void minePage() {
        PlaybackControls.resetTvSessionSpeed();
        new TvV17MineScreen(this).show();
    
    }

    void stopMagnet() {
        if (magnetStream == null) return;
        PlaybackController.stopMagnet(this);
    }

    void stopWeb() {
        if (webResolver == null) return;
        PlaybackController.stopWeb(this);
    }

    void resolvePlayer(Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        PlaybackController.resolvePlayer(this, s, v, line, ep);
    }

    void clearPlaybackLoading() {
        if (playbackLoading == null && playbackLoadingFocus == null) return;
        PlaybackController.clearPlaybackLoading(this);
    }

    void openPlayer(Cms.Site s, Cms.Video v, Cms.Episode e) {
        codecWarmupAllowed = false;
        PlaybackController.openPlayer(this, s, v, e);
    }

    void playerPage(Cms.Site s, Cms.Video v, Cms.Episode ep) {
        MediaOptions.copyRecoveryState(null, activeEpisode);
        MediaOptions.copyRecoveryState(null, ep);
        PlaybackController.playerPage(this, s, v, ep);
    }

    void changeEpisode(
            Cms.Site site, Cms.Video video, Cms.Line line, Cms.Episode episode, int position) {
        PlaybackController.changeEpisode(this, site, video, line, episode, position);
    }

    void leavePlayback() {
        PlaybackController.leavePlayback(this);
    }

    void showControls(boolean visible) {
        PlaybackController.showControls(this, visible);
    }

    void scheduleHide() {
        PlaybackController.scheduleHide(this);
    }

    String time(int ms) {
        return PlaybackController.formatTime(ms);
    }

    void togglePlayback() {
        PlaybackController.togglePlayback(this);
    }

    void beginSeek(int direction) {
        PlaybackController.beginSeek(this, direction);
    }

    void previewSeek() {
        PlaybackController.previewSeek(this);
    }

    void finishSeek(boolean commit) {
        PlaybackController.finishSeek(this, commit);
    }

    static final String STARTUP_BOOT_GUARD_FILE = "startup_boot_guard_v1";

    static boolean shouldPrewarmSiteOnStartup(Cms.Site s) {
        return s != null && (s.supported() || HttpT4Engine.eligible(s));
    }

    static int recordStartupBootGuard(File cacheDir) {
        return KinoMainNavigationController.recordStartupBootGuard(cacheDir);
    }

    static void clearStartupBootGuard(File cacheDir) {
        KinoMainNavigationController.clearStartupBootGuard(cacheDir);
    }

    static void purgeVolatileCrashCaches(File cacheDir) {
        KinoMainNavigationController.purgeVolatileCrashCaches(cacheDir);
    }

    static void clearRecoveredCrashSite(SharedPreferences prefs) {
        KinoMainNavigationController.clearRecoveredCrashSite(prefs);
    }

    WatchHistory.Persistence historyPersistence() {
        return KinoMainNavigationController.historyPersistence(this);
    }

    static final Object WATCH_HISTORY_CACHE_LOCK = new Object();
    String cachedWatchHistoryRaw;
    java.util.List<WatchHistory.Entry> cachedWatchHistoryEntries;

    void invalidateWatchHistoryCache() {
        KinoMainNavigationController.invalidateWatchHistoryCache(this);
    }

    void prewarmWatchHistoryCacheAsync() {
        KinoMainNavigationController.prewarmWatchHistoryCacheAsync(this);
    }

    java.util.List<WatchHistory.Entry> watchHistory() {
        return KinoMainNavigationController.watchHistory(this);
    }

    void clearWatchHistory() {
        clearWatchHistory(null);
    }

    void clearWatchHistory(final Runnable onUiComplete) {
        KinoMainNavigationController.clearWatchHistory(this, onUiComplete);
    }

    void removeWatchHistory(final String key, final Runnable onUiComplete) {
        KinoMainNavigationController.removeWatchHistory(this, key, onUiComplete);
    }

    boolean overwriteWatchHistory(String validJson) {
        return KinoMainNavigationController.overwriteWatchHistory(this, validJson);
    }

    void savePlaybackHistory(boolean force) {
        PlaybackController.savePlaybackHistory(this, force);
    }

    String historyLabel(WatchHistory.Entry e) {
        return CatalogScreen.historyLabel(e);
    }

    void resumeHistory(WatchHistory.Entry e) {
        CatalogScreen.resumeHistory(this, e);
    }

    void playBookmark(Cms.Site site, Cms.Video video, WatchHistory.Entry bookmark) {
        CatalogScreen.playBookmark(this, site, video, bookmark);
    }

    void historyPage() {
        CatalogScreen.historyPage(this);
    }

    void releasePlayer() {
        if (player == null
                && playbackControls == null
                && playerChrome == null
                && playbackSessionId == 0
                && !prepared
                && !playing) {
            return;
        }
        PlaybackController.releasePlayer(this);
    }

    void smoothHomeScroll(int y) {
        if (scroll instanceof TvScrollView) ((TvScrollView) scroll).moveTo(y);
        else if (reduced) scroll.scrollTo(0, y);
        else scroll.smoothScrollTo(0, y);
    }

    void jumpHomeTop() {
        KinoMainNavigationController.jumpHomeTop(this);
    }

    static boolean isMenuShortPress(int action, boolean canceled, int flags) {
        return KinoMainNavigationController.isMenuShortPress(action, canceled, flags);
    }

    void markUserInteraction() {
        lastUserInteractionUptimeMs = SystemClock.uptimeMillis();
    }

    boolean isRecentlyInteracting(long windowMs) {
        long last = lastUserInteractionUptimeMs;
        if (last <= 0L) return false;
        long delta = SystemClock.uptimeMillis() - last;
        return delta >= 0L && delta < windowMs;
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        markUserInteraction();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (KinoMainNavigationController.dispatchKeyEventBeforeSuper(this, event)) {
            return true;
        }
        boolean trackBoundary =
                event != null
                        && event.getAction() == KeyEvent.ACTION_DOWN
                        && event.getRepeatCount() == 0
                        && FocusMotion.isDpadDirectionKey(event.getKeyCode());
        View beforeFocus = trackBoundary ? getCurrentFocus() : null;
        View scrollAncestor =
                beforeFocus != null && FocusMotion.isBoundaryFeedbackEligible(this, beforeFocus)
                        ? FocusMotion.findScrollableAncestor(beforeFocus)
                        : null;
        int prevScrollX = scrollAncestor != null ? scrollAncestor.getScrollX() : 0;
        int prevScrollY = scrollAncestor != null ? scrollAncestor.getScrollY() : 0;
        boolean handled = super.dispatchKeyEvent(event);
        if (trackBoundary && beforeFocus != null && getCurrentFocus() == beforeFocus) {
            boolean scrolled =
                    scrollAncestor != null
                            && (scrollAncestor.getScrollX() != prevScrollX
                                    || scrollAncestor.getScrollY() != prevScrollY);
            if (!scrolled) {
                FocusMotion.nudgeBoundary(this, beforeFocus, event.getKeyCode());
            }
        }
        return handled;
    }

    boolean isOwnModalDialogShowing() {
        return (sourceDialog != null && sourceDialog.isShowing())
                || (appDialog != null && appDialog.isShowing())
                || (accountDialog != null && accountDialog.isShowing());
    }

    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (!focus) {
            if (markerHost != null) markerHost.abort();
            if (playerChrome != null) playerChrome.cancelEpisodeHoldSwitch();
            finishSeek(false);
            if (!isOwnModalDialogShowing()) {
                PluginDialogStyler.watch(this);
            }
        }
        SourceController.onActivityFocusChanged(this, focus);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        KinoMainNavigationController.onTrimMemory(this, level);
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        KinoMainNavigationController.onLowMemory(this);
    }

    volatile long lastUserInteractionUptimeMs;
    private int tvBackgroundServiceDeferCount;

    private final Runnable deferredTvBackgroundServices =
            new Runnable() {
                @Override
                public void run() {
                    if (isFinishing() || isDestroyed()) return;
                    if (!foreground) return;
                    if (!layoutReady || isOwnModalDialogShowing()) {
                        ui.postDelayed(this, 1500L);
                        return;
                    }
                    long sinceKeyMs = SystemClock.uptimeMillis() - lastUserInteractionUptimeMs;
                    if (lastUserInteractionUptimeMs > 0L
                            && sinceKeyMs >= 0L
                            && sinceKeyMs < 3500L
                            && tvBackgroundServiceDeferCount < 6) {
                        tvBackgroundServiceDeferCount++;
                        ui.postDelayed(this, 3000L);
                        return;
                    }
                    tvBackgroundServiceDeferCount = 0;
            if (isTvDevice() && !privateMode && prefs.getBoolean(Prefs.COMPANION_AUTO_START, false)) KinoCompanionServer.start(MainActivity.this);
                }
            };

    @Override
    protected void onStart() {
        super.onStart();
        activeActivity = this;
        foreground = true;
        if (playbackOutputState != null) {
            playbackOutputState.onForegroundChanged(true, SystemClock.elapsedRealtime());
        }
        CspEngine.syncAllPluginActivities(this);
        if (!layoutReady) {
            tvBackgroundServiceDeferCount = 0;
            ui.removeCallbacks(deferredTvBackgroundServices);
            ui.postDelayed(deferredTvBackgroundServices, 5000L);
        } else {
        }
        UpdateManager.get(this)
                .listen(
                        () -> {
                            if (updateScreen != null) updateScreen.refresh();
                            if (foreground
                                    && current != null
                                    && current.home
                                    && appDialog == null
                                    && UpdateManager.get(this).consumeNotice())
                                toast("发现新版，可在设置 → 软件更新查看");
                        });
        ui.removeCallbacks(automaticUpdate);
        ui.postDelayed(automaticUpdate, 4000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activeActivity = this;
        foreground = true;
        startupResumed = true;
        openStartupHomeIfResumed();
        PlaybackController.restoreStoppedPlayback(this);
        if (playbackOutputState != null) {
            playbackOutputState.onForegroundChanged(true, SystemClock.elapsedRealtime());
        }
        CspEngine.syncAllPluginActivities(this);
        if (!layoutReady) {
            tvBackgroundServiceDeferCount = 0;
            ui.removeCallbacks(deferredTvBackgroundServices);
            ui.postDelayed(deferredTvBackgroundServices, 5000L);
        } else {
        }
        if (layoutReady && !privateMode) {
            SourceController.runDailyAutoUpdateIfNeeded(this, false);
        }
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (event != null
                && event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN
                && playbackControls != null) playbackControls.cancelCommittedSeekPreview();
        return super.dispatchTouchEvent(event);
    }

    @Override
    protected void onPause() {
        codecWarmupAllowed = false;
        if (playbackControls != null) playbackControls.cancelCommittedSeekPreview();
        startupResumed = false;
        clearStartupBootGuard(getCacheDir());
        cancelActiveTransition();
        if (markerHost != null) markerHost.abort();
        if (playerChrome != null) playerChrome.cancelEpisodeHoldSwitch();
        savePlaybackHistory(true);
        super.onPause();
    }

    @Override
    protected void onStop() {
        clearStartupBootGuard(getCacheDir());
        cancelActiveTransition();
        PrivacySpace.cancelPrompt(this);
        if (playerChrome != null) playerChrome.cancelEpisodeHoldSwitch();
        finishSeek(false);
        if (playbackLoading != null) {
            pendingHistoryMigration = null;
            clearPlaybackLoading();
            cancelPageRequests();
            stopWeb();
        }
        UpdateManager.get(this).listen(null);
        ui.removeCallbacks(automaticUpdate);
        if (phoneConfig != null) {
            PhoneConfigDialog session = phoneConfig;
            session.close();
            if (session.dialog != null) session.dialog.dismiss();
        }
        CrashReportDialog.closeActiveShareSession();
        KinoCompanionServer.stop();
        TvQrInputHelper.dismissActive();
        if (searchScreen != null) {
            searchScreen.closeQrServer();
            if (searchScreen.qrDialog != null && searchScreen.qrDialog.isShowing()) {
                searchScreen.qrDialog.dismiss();
            }
        }
        LiveController.cancelLiveStep(this);
        clearLiveNumber();
        savePlaybackHistory(true);
        if (layoutReady && isFinishing() && !privateMode && !switchingPrivacy) {
            CloudSyncDialog.pushOnExit(this);
        }
        foreground = false;
        if (playbackOutputState != null) {
            long nowMs = SystemClock.elapsedRealtime();
            playbackOutputState.onForegroundChanged(false, nowMs);
            playbackOutputState.onPlayStateChanged(false, false, nowMs);
        }
        super.onStop();
        PlaybackController.suspendStoppedPlayback(this);
        if (player != null)
            try {
                player.pause();
                playing = false;
                if (embyReporter != null) embyReporter.update(player.getCurrentPosition(), true);
                if (playStatus != null) playStatus.setText("已暂停 · 按确认继续");
            } catch (Exception e) {
                AppLog.w("MainActivity", "pause player onStop failed", e);
            }
    }

    @Override
    protected void onDestroy() {
        CloudSyncDialog.cancel(this);
        if (privateMode && !switchingPrivacy) VideoMarkerRepository.clearPrivate();
        if (privateMode && isFinishing() && !switchingPrivacy) {
                VideoSkipStore.clearPrivateRecords();
            SubtitlePreferenceStore.clearPrivateRecords();
            VideoMarkerRepository.clearPrivate();
            PrivacySpace.active = false;
        }
        if (activeActivity == this) activeActivity = null;
        cancelActiveTransition();
        clearPlaybackLoading();
        TvQrInputHelper.dismissActive();
        SourcePicker.clearCachedShell(this);
        detachRetainedHistoryRoot();
        if (phoneConfig != null) phoneConfig.close();
        TvLanConfigBridge.disarm();
        pendingStartupHome = null;
        if (searchScreen != null) searchScreen.close();
        stopWeb();
        stopMagnet();
        generation++;
        releasePlayer();
        pendingHistoryMigration = null;
        if (layoutReady
                && !privateMode
                && !switchingPrivacy
                && (isFinishing() || activeActivity == null)) {
            CloudSyncDialog.pushOnExit(this);
        }
        closeEngines();
        cancelArtwork();
        cancelPageRequests();
        details.shutdownNow();
        if (startupSourceThread != null) startupSourceThread.interrupt();
        worker.shutdownNow();
        artwork.shutdownNow();
        phoneticWork.shutdownNow();
        ui.removeCallbacksAndMessages(null);
        images.evictAll();
        ImmersivePoster.trimMemory(TRIM_MEMORY_COMPLETE);
        clearStartupBootGuard(getCacheDir());
        super.onDestroy();
    }

    void settings() {
        new SettingsScreen(this).show();
    }
}
