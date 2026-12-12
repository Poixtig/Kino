package com.pilipala.marcomovie;

import com.poixtig.kino.ui.KinoHeroAmbientPlaceholderView;
import com.poixtig.kino.ui.KinoHeroBackdropStageView;
import com.poixtig.kino.ui.KinoHeroCoverImageView;
import com.poixtig.kino.ui.KinoHeroFeatherScrimView;
import com.poixtig.kino.ui.KinoSourceChevronDrawable;

import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.*;

/** Recent history above one category-based, vertically browsed library. */
final class HomeScreen {
    static final int MAX_RETAINED_CARDS = 360;
    static final long HERO_CROSSFADE_DURATION_MS = 360L;
    static final long HERO_FOCUS_DEBOUNCE_MS = 110L;
    private static final long NAVIGATION_QUIET_MS = 110L;
    private long navigationUntil;
    boolean navigationBusy, viewportPostersDeferred;
    private Runnable deferredFocusWork;
    static final float[] BOTTOM_FEATHER_POSITIONS = KinoHeroBackdropStageView.BOTTOM_FEATHER_POSITIONS;
    static final float[] BOTTOM_FEATHER_ALPHAS = KinoHeroBackdropStageView.BOTTOM_FEATHER_ALPHAS;
    final MainActivity a;
    final HomeCuratedRenderer curatedRenderer;
    Cms.Site site;
    final int COLUMNS;
    final float navScale;
    long sourceSwitchSerial;
    HomeSourceSwitchAnchor pendingSwitchAnchor;
    final Map<View, String> tabIds = new HashMap<>();
    final List<View> historyCards = new ArrayList<>(), tabs = new ArrayList<>();
    final List<List<View>> rows = new ArrayList<>();
    LinearLayout historyHost, content;
    LinearLayout curatedHost;
    View curatedHeroBtn;
    int curatedHeroHeightPx;
    KinoHeroBackdropStageView heroBackdropStage;
    KinoHeroAmbientPlaceholderView heroAmbientPlaceholder;
    KinoHeroCoverImageView heroArt;
    KinoHeroFeatherScrimView heroFeatherScrim;
    int heroBackdropStageHeightPx;
    TextView heroEyebrowView;
    TvArtisticTitleView heroArtisticTitle;
    LinearLayout heroMetaRow;
    TextView heroMetaTv;
    TextView heroScorePill;
    TextView heroDescTv;
    LinearLayout heroDotsRow;
    TextView heroSwipeHint;
    Runnable heroSyncLeftEdge;
    List<Cms.Video> activeHeroList;
    String activeHeroDisplayKey = "";
    boolean heroPreviewActive;
    Runnable pendingHeroPreview, deferredHeroDisplay;
    View heroPreviewAnchorView;
    final int[] heroPreviewToken = new int[1];
    int lastHeroAmbientC0;
    int lastHeroAmbientC1;
    final WeakHashMap<android.graphics.Bitmap, int[]> heroBottomEdgeColors =
            new WeakHashMap<>();
    final int[] heroImageToken = new int[1];
    Runnable pendingHeroLoad;
    Runnable pendingHeroPrewarm;
    Runnable pendingColdMovieShelf;
    View crossShelfTarget;
    private int shelfKeySequence;
    int tvContentLeftPadPx, tvContentRightPadPx, tvHeroHiddenTopPadDp;
    boolean fullBleedTvHero;
    static final String CURATED_HISTORY_SHELF_TITLE = "未完待续";
    final List<View> curatedHistoryCards = new ArrayList<>(),
            curatedDramaCards = new ArrayList<>(),
            curatedMovieCards = new ArrayList<>(),
            curatedAnimeCards = new ArrayList<>(),
            curatedVarietyCards = new ArrayList<>();
    LinearLayout curatedFirstShelfHost, sourceLibraryHost;
    String lastCuratedHistorySig = "";
    TvCuratedHome.Catalog curatedCatalog;
    int curatedHeroIndex;
    android.widget.HorizontalScrollView categoryScroll;
    CategoryFlow filters;
    InlineFilters inlineFilters;
    HomeAmbient ambient;
    TextView status, source, filterToggle, more, earlier, allHistory;
    TextView libraryAction;
    int ticket, request, posterWidth, gridEpoch;
    Runnable pendingGrid;
    Runnable pendingTabSwitch;

    /** Tag of the card that should take focus once drawn after "加载更多". */
    String pendingFocus;

    boolean busy, buildingTabs, applyingFilters;
    Snapshot snapshot;
    State state;
    FrameLayout retainedRoot;
    LinearLayout retainedBody;
    android.widget.ScrollView retainedScroll;
    HomeDock retainedDock;
    int retainedWidth, retainedHeight, retainedEngineEpoch;
    float retainedFontScale;
    Map<String, Object> retainedAppearance;

    static final class Snapshot {
        long time = System.currentTimeMillis();
        final List<Cms.Video> videos;
        final List<Cms.Category> categories;
        final String skip;
        final int pages;
        String filterSchema = "{}";
        boolean recommendationsPending;

        Snapshot(List<Cms.Video> videos, List<Cms.Category> categories, String skip, int pages) {
            this.videos = videos;
            this.categories = categories;
            this.skip = skip;
            this.pages = pages;
        }
    }

    /** Navigation-entry state survives detail/back without changing the active category. */
    static final class State {
        String site, category = "";
        int engineEpoch;
        List<Cms.Video> videos = new ArrayList<>();
        int page = 1, pages = 1, windowStart = 0;
        boolean ready, initialized, filtersExpanded, library, categoryFailed;
        String activeFilterNote = "";
        boolean activeFilterLocalFallback;
        int homeScroll, libraryScroll;
        String homeFocus, libraryFocus;
        Snapshot snapshot;
        final Map<String, String> selectedFilters = new LinkedHashMap<>();
        final Map<String, Cms.Listing> categoryCache = new HashMap<>();

        State(String key) {
            site = key;
        }
    }

    HomeScreen(MainActivity activity, Cms.Site selected) {
        a = activity;
        curatedRenderer = new HomeCuratedRenderer(this);
        site = selected;
        navScale = Prefs.clampNavScale(a.prefs.getInt(Prefs.NAV_SCALE_PERCENT, 100)) / 100f;
        COLUMNS =
                TvLayoutPolicy.responsiveHomeColumns(
                        a.windowWidth() / a.getResources().getDisplayMetrics().density,
                        a.prefs.getInt(Prefs.HOME_COLUMNS, 5),
                        a.formFactor,
                        a.isPortrait());
    }

    // A single trailing callback for a burst, not a posted task or a tree walk for every frame.
    private final Runnable settleNavigation =
            new Runnable() {
                @Override
                public void run() {
                    if (!navigationBusy) return;
                    long remaining = navigationUntil - android.os.SystemClock.uptimeMillis();
                    if (remaining > 0 && active()) {
                        a.ui.postDelayed(this, remaining);
                        return;
                    }
                    navigationBusy = false;
                    Runnable work = deferredFocusWork;
                    deferredFocusWork = null;
                    boolean scan = viewportPostersDeferred;
                    viewportPostersDeferred = false;
                    if (!active() || a.current == null || a.current.retainedHome != HomeScreen.this)
                        return;
                    int sy = a.scroll == null ? 0 : a.scroll.getScrollY();
                    syncBackdropScrollState(sy);
                    if (ambient != null) {
                        ambient.setNavigationPaused(false);
                        ambient.setScrollReveal(
                                HomeAmbient.computeScrollReveal(sy, curatedHeroHeightPx));
                        if (fullBleedTvHero
                                && lastHeroAmbientC0 != 0
                                && !shouldAllowCardAmbientFollow(
                                        true, sy, heroBackdropStageHeightPx)) {
                            ambient.followHeroColors(lastHeroAmbientC0, lastHeroAmbientC1);
                        }
                    }
                    if (work != null) work.run();
                    if (scan && curatedHost != null) resumeVisibleMissingPosters(curatedHost);
                }
            };

    boolean isNavigating() {
        return navigationBusy;
    }

    void beginNavigation() {
        if (!a.isTvDevice() || !active()) return;
        navigationUntil = android.os.SystemClock.uptimeMillis() + NAVIGATION_QUIET_MS;
        if (navigationBusy) return;
        navigationBusy = true;
        if (ambient != null) ambient.setNavigationPaused(true);
        a.ui.postDelayed(settleNavigation, NAVIGATION_QUIET_MS);
    }

    void finishFocusedWork(View owner, Runnable work) {
        if (!navigationBusy) {
            if (active() && owner.hasFocus()) work.run();
            return;
        }
        deferredFocusWork =
                () -> {
                    if (active() && owner.hasFocus() && owner.isShown()) work.run();
                };
    }

    boolean active() {
        return ticket == a.generation && !a.isFinishing();
    }

    static final class StartupCache {
        final String siteKey;
        final TvCuratedHome.Catalog curated;
        final Snapshot library;

        StartupCache(String siteKey, TvCuratedHome.Catalog curated, Snapshot library) {
            this.siteKey = siteKey;
            this.curated = curated;
            this.library = library;
        }
    }

    static StartupCache readStartupCache(MainActivity activity, String siteKey) {
        return new StartupCache(
                siteKey, TvCuratedHome.peekOrSeed(activity), readDiskSnapshot(activity, siteKey));
    }

    void show() {
        final StartupCache startupCache = a.startupHomeCache;
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed();
        }
        a.renderPage("", "", true);
        ambient = a.homeAmbient;
        ticket = a.generation;
        if (a.current != null) a.current.home = true;
        state = a.current == null ? null : a.current.homeState;
        if (state == null || !site.key.equals(state.site) || state.engineEpoch != a.engineEpoch) {
            state = new State(site.key);
            state.engineEpoch = a.engineEpoch;
            if (a.current != null) a.current.homeState = state;
        }
        boolean tvLeftDock = a.homeDock != null && a.homeDock.tvLeft;
        boolean tvTopBar = a.homeDock != null && a.homeDock.tvTopLabeled;
        boolean bottomDock = !tvLeftDock && a.useBottomDock();
        int rightPadDp = a.homeDock != null ? a.homeDock.sideMarginDp : 44;
        int bottomPadDp = Math.max(86, Math.round(50 * navScale) + 36);
        int leftPadDp =
                tvLeftDock
                        ? (a.homeDock != null
                                ? Math.max(
                                        64,
                                        Math.round(
                                                a.homeDock.contentLeftInsetPx()
                                                        / Math.max(
                                                                0.5f,
                                                                a.getResources()
                                                                        .getDisplayMetrics()
                                                                        .density)))
                                : Math.max(64, Math.round(46 * navScale) + 18))
                        : rightPadDp;
        int topPadDp = tvTopBar ? (a.homeDock != null ? a.homeDock.topOverlayInsetDp() : 84) : 28;
        tvHeroHiddenTopPadDp = topPadDp;
        fullBleedTvHero = a.isTvDevice() && !a.privateMode && (tvTopBar || tvLeftDock);
        tvContentLeftPadPx =
                (tvLeftDock && a.homeDock != null)
                        ? a.homeDock.contentLeftInsetPx()
                        : a.dp(leftPadDp);
        tvContentRightPadPx = a.dp(rightPadDp);
        if (bottomDock) {
            a.body.setPadding(a.dp(18), a.dp(16), a.dp(18), a.dp(bottomPadDp));
        } else if (fullBleedTvHero) {
            a.body.setPadding(0, 0, 0, a.dp(48));
        } else {
            a.body.setPadding(a.dp(leftPadDp), a.dp(topPadDp), a.dp(rightPadDp), a.dp(48));
        }
        a.body.setClipChildren(false);
        a.body.setClipToPadding(false);
        a.body.setBackground(null);
        a.scroll.setClipChildren(false);
        a.scroll.setBackground(null);
        float width = a.windowWidth() / a.getResources().getDisplayMetrics().density;
        int marginDp = bottomDock ? 36 : (leftPadDp + rightPadDp);
        posterWidth = Math.max(48, (int) ((width - marginDp - (COLUMNS - 1) * 18) / COLUMNS) - 8);
        curatedHeroHeightPx = 0;
        heroBackdropStageHeightPx = 0;
        if (tvLeftDock && !fullBleedTvHero) {
            TextView homeTitle = a.text("首页", 28, MainActivity.WHITE);
            homeTitle.setTypeface(null, Typeface.BOLD);
            a.body.addView(homeTitle);
            a.gap(a.body, 18);
        }
        TvScrollView tvScroller =
                (a.isTvDevice() && a.scroll instanceof TvScrollView)
                        ? (TvScrollView) a.scroll
                        : null;
        if (a.isTvDevice() && !a.privateMode) {
            curatedHost =
                    tvScroller != null
                            ? new TvScrollView.ViewportLinearLayout(a, tvScroller)
                            : a.vertical();
            curatedHost.setTag("home-curated-host");
            curatedHost.setBackground(null);
            curatedHost.setClipChildren(false);
            curatedHost.setClipToPadding(false);
            a.body.addView(curatedHost, new LinearLayout.LayoutParams(-1, -2));
            curatedCatalog =
                    startupCache != null ? startupCache.curated : TvCuratedHome.peekOrSeed(a);
            long curatedStart = android.os.SystemClock.elapsedRealtime();
            renderCuratedSection(curatedCatalog);
            if (!a.layoutReady) {
                a.startupCuratedBuildMs = android.os.SystemClock.elapsedRealtime() - curatedStart;
                a.startupDramaCards = curatedDramaCards.size();
            }
            final int curatedTicket = ticket;
            if (!curatedCatalog.live || curatedCatalog.stale) {
                Runnable refreshCurated =
                        () -> {
                            if (!active()
                                    || curatedTicket != ticket
                                    || a.current == null
                                    || !a.current.home
                                    || hasModalDialogOpen()) {
                                return;
                            }
                            TvCuratedHome.loadAsync(
                                    a,
                                    fresh -> {
                                        final Runnable applyFresh =
                                                new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        if (!active()
                                                                || curatedTicket != ticket
                                                                || fresh == null
                                                                || a.current == null
                                                                || !a.current.home
                                                                || hasModalDialogOpen()) {
                                                            return;
                                                        }
                                                        if ((busy || navigationBusy)
                                                                && a.isTvDevice()) {
                                                            a.ui.postDelayed(this, 220L);
                                                            return;
                                                        }
                                                        if (!fresh.live
                                                                && curatedCatalog != null
                                                                && !curatedCatalog.live) {
                                                            return;
                                                        }
                                                        if (curatedCatalog != null
                                                                && curatedCatalog.live
                                                                && (fresh == curatedCatalog
                                                                        || TvCuratedHome
                                                                                .sameCatalogVisuals(
                                                                                        curatedCatalog,
                                                                                        fresh))) {
                                                            curatedCatalog = fresh;
                                                            return;
                                                        }
                                                        View curF = a.getCurrentFocus();
                                                        String restoreCuratedTag =
                                                                (curF != null
                                                                                && curF.getTag()
                                                                                        instanceof
                                                                                        String
                                                                                && ((String)
                                                                                                curF
                                                                                                        .getTag())
                                                                                        .startsWith(
                                                                                                "home-curated-"))
                                                                        ? (String) curF.getTag()
                                                                        : null;
                                                        curatedCatalog = fresh;
                                                        renderCuratedSection(fresh);
                                                        wireNavigation();
                                                        if (restoreCuratedTag != null
                                                                && curatedHost != null) {
                                                            if (pendingSwitchAnchor == null
                                                                    || pendingSwitchAnchor.consumed
                                                                    || pendingSwitchAnchor
                                                                            .userMovedFocus) {
                                                                View match =
                                                                        curatedHost.findViewWithTag(
                                                                                restoreCuratedTag);
                                                                if (match != null
                                                                        && match.isShown()) {
                                                                    match.requestFocus();
                                                                } else {
                                                                    View fallback =
                                                                            firstVisibleCuratedFocusTarget();
                                                                    if (fallback != null
                                                                            && fallback.isShown()) {
                                                                        fallback.requestFocus();
                                                                    }
                                                                }
                                                            }
                                                        } else if (pendingSwitchAnchor != null
                                                                && pendingSwitchAnchor
                                                                        .canApplyFocus(
                                                                                ticket,
                                                                                sourceSwitchSerial,
                                                                                site == null
                                                                                        ? ""
                                                                                        : site.key,
                                                                                hasModalDialogOpen())) {
                                                            alignSwitchAnchorIfActive(false);
                                                        }
                                                    }
                                                };
                                        applyFresh.run();
                                    });
                        };
                long refreshDelay =
                        curatedCatalogRefreshDelayMs(curatedCatalog.live, curatedCatalog.stale);
                if (refreshDelay <= 0L) {
                    a.ui.post(refreshCurated);
                } else {
                    a.ui.postDelayed(refreshCurated, refreshDelay);
                }
            }
        }
        LinearLayout belowHeroWrap;
        if (fullBleedTvHero) {
            belowHeroWrap =
                    tvScroller != null
                            ? new TvScrollView.ViewportLinearLayout(a, tvScroller)
                            : a.vertical();
            belowHeroWrap.setBackground(null);
            belowHeroWrap.setClipChildren(false);
            belowHeroWrap.setClipToPadding(false);
            belowHeroWrap.setPadding(tvContentLeftPadPx, 0, tvContentRightPadPx, 0);
            a.body.addView(belowHeroWrap, new LinearLayout.LayoutParams(-1, -2));
        } else {
            belowHeroWrap = a.body;
        }
        historyHost = a.vertical();
        historyHost.setBackground(null);
        historyHost.setClipChildren(false);
        historyHost.setClipToPadding(false);
        belowHeroWrap.addView(historyHost, new LinearLayout.LayoutParams(-1, -2));
        historySection();
        sourceLibraryHost = a.vertical();
        sourceLibraryHost.setTag("home-source-library-host");
        sourceLibraryHost.setBackground(null);
        sourceLibraryHost.setClipChildren(false);
        sourceLibraryHost.setClipToPadding(false);
        boolean showSourceLibrary =
                !a.isTvDevice() || TvHomeSections.isVisible(a, TvHomeSections.ID_SOURCE_LIBRARY);
        sourceLibraryHost.setVisibility(showSourceLibrary ? View.VISIBLE : View.GONE);
        belowHeroWrap.addView(sourceLibraryHost, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout libraryParent = sourceLibraryHost;
        LinearLayout heading = a.row();
        heading.setBackground(null);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setClipChildren(false);
        heading.setClipToPadding(false);
        heading.setPadding(0, a.dp(6), 0, a.dp(10));
        TextView title = a.text(a.isTvDevice() ? "片库" : "发现", 22, MainActivity.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        heading.addView(title, new LinearLayout.LayoutParams(-2, -2));
        source = pill(site.name, "source-switcher", a::chooseSources);
        source.setPadding(a.dp(Math.round(14 * navScale)), 0, a.dp(Math.round(14 * navScale)), 0);
        source.setCompoundDrawablePadding(a.dp(9));
        source.setCompoundDrawables(null, null, new KinoSourceChevronDrawable(a.dp(1.4f), a.dp(10)), null);
        source.setOnFocusChangeListener((v, f) -> styleSource(f));
        styleSource(false);
        source.setMaxWidth(a.dp(Math.round(220 * Math.max(1f, navScale))));
        source.setContentDescription("当前片源：" + site.name + "，按确认键切换");
        LinearLayout.LayoutParams sourceSize =
                new LinearLayout.LayoutParams(-2, a.dp(Math.round(34 * navScale)));
        sourceSize.leftMargin = a.dp(14);
        heading.addView(source, sourceSize);
        if (a.isTvDevice()) {
            filterToggle = pill("筛选", "home-filters", this::showFilters);
            filterToggle.setPadding(
                    a.dp(Math.round(14 * navScale)), 0, a.dp(Math.round(14 * navScale)), 0);
            UiCompat.setDefaultFocusHighlightEnabled(filterToggle, false);
            filterToggle.setOnFocusChangeListener((v, f) -> styleFilterToggle(f));
            styleFilterToggle(false);
            filterToggle.setVisibility(
                    SourceController.isConfigOrNetdiskSite(site) ? View.GONE : View.VISIBLE);
            LinearLayout.LayoutParams filterSize =
                    new LinearLayout.LayoutParams(-2, a.dp(Math.round(34 * navScale)));
            filterSize.leftMargin = a.dp(10);
            heading.addView(filterToggle, filterSize);
            libraryAction = pill("打开片库", "home-open-source-library", this::openSourceLibrary);
            libraryAction.setVisibility(View.GONE);
            heading.addView(libraryAction, new LinearLayout.LayoutParams(filterSize));
        } else {
            filterToggle = null;
        }
        libraryParent.addView(heading);
        filters = new CategoryFlow(a, this::wireNavigation);
        filters.setPadding(0, a.dp(2), 0, a.dp(8));
        if (a.isTvDevice()) {
            categoryScroll = new android.widget.HorizontalScrollView(a);
            categoryScroll.setTag("home-category-scroll");
            categoryScroll.setBackground(null);
            categoryScroll.setHorizontalScrollBarEnabled(false);
            categoryScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            categoryScroll.setFocusable(false);
            categoryScroll.setClipToPadding(false);
            categoryScroll.addView(
                    filters, new android.widget.HorizontalScrollView.LayoutParams(-2, -2));
            libraryParent.addView(categoryScroll, new LinearLayout.LayoutParams(-1, -2));
        } else {
            categoryScroll = null;
            libraryParent.addView(filters);
        }
        inlineFilters = new InlineFilters(this);
        libraryParent.addView(inlineFilters, new LinearLayout.LayoutParams(-1, -2));
        status = a.text("正在整理片单…", 13, MainActivity.MUTED);
        status.setPadding(a.dp(4), a.dp(12), 0, a.dp(12));
        libraryParent.addView(status);
        earlier =
                pill(
                        "查看前面的影片",
                        "home-earlier",
                        () -> showWindow(Math.max(0, state.windowStart - windowSize())));
        earlier.setVisibility(View.GONE);
        libraryParent.addView(earlier, new LinearLayout.LayoutParams(a.dp(180), a.dp(40)));
        content =
                tvScroller != null
                        ? new TvScrollView.ViewportLinearLayout(a, tvScroller)
                        : a.vertical();
        content.setBackground(null);
        content.setClipChildren(false);
        content.setClipToPadding(false);
        if (a.isTvDevice()) {
            content.setMinimumHeight(Math.max(a.dp(420), a.windowHeight() - a.dp(96)));
        }
        libraryParent.addView(content);
        more =
                pill(
                        "加载更多",
                        "home-load-more",
                        () -> {
                            if (snapshot == null
                                    || (snapshot.recommendationsPending
                                            && state.category.isEmpty())) {
                                loadHome();
                                return;
                            }
                            if (windowEnd() < state.videos.size()) {
                                showWindow(state.windowStart + windowSize());
                                return;
                            }
                            loadCategory(!state.ready);
                        });
        LinearLayout footer = a.row();
        footer.setClipChildren(false);
        footer.setClipToPadding(false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, a.dp(14), 0, a.dp(8));
        footer.addView(more, new LinearLayout.LayoutParams(a.dp(180), a.dp(40)));
        libraryParent.addView(footer);
        more.setVisibility(View.GONE);
        final int[] lastHomeScrollY = {Integer.MIN_VALUE};
        final android.view.ViewTreeObserver.OnScrollChangedListener homeScrollListener =
                () -> {
                    if (!active() || a.scroll == null) return;
                    int sy = a.scroll.getScrollY();
                    // Window-wide notifications include every horizontal shelf animation.
                    if (sy == lastHomeScrollY[0]) return;
                    boolean scrolling = lastHomeScrollY[0] != Integer.MIN_VALUE;
                    lastHomeScrollY[0] = sy;
                    if (scrolling) beginNavigation();
                    if (a.homeDock != null) a.homeDock.onScrollY(sy);
                    syncBackdropScrollState(sy);
                    if (ambient != null && !navigationBusy) {
                        ambient.setScrollReveal(
                                HomeAmbient.computeScrollReveal(sy, curatedHeroHeightPx));
                        if (fullBleedTvHero
                                && lastHeroAmbientC0 != 0
                                && !shouldAllowCardAmbientFollow(
                                        true, sy, heroBackdropStageHeightPx)
                                && ambient.wanted != null) {
                            ambient.followHeroColors(lastHeroAmbientC0, lastHeroAmbientC1);
                        }
                    }
                    if (curatedHost != null && scrolling) viewportPostersDeferred = true;
                    if (sy <= 0) return;
                    View child = a.scroll.getChildAt(0);
                    if (child == null) return;
                    int diff = child.getBottom() - (a.scroll.getHeight() + sy);
                    if (diff <= a.dp(260)) {
                        maybeAutoLoadMore();
                    }
                };
        wireNavigation();
        final android.view.ViewTreeObserver.OnGlobalFocusChangeListener homeFocusListener =
                a.root == null
                        ? null
                        : (oldFocus, newFocus) -> {
                            if (!active()
                                    || pendingSwitchAnchor == null
                                    || pendingSwitchAnchor.consumed) {
                                return;
                            }
                            if (hasModalDialogOpen()) return;
                            if (newFocus != null && newFocus != source && newFocus != a.root) {
                                pendingSwitchAnchor.markUserMovedFocus();
                            }
                        };
        a.scroll.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        android.view.ViewTreeObserver scrollVto = v.getViewTreeObserver();
                        if (scrollVto != null && scrollVto.isAlive()) {
                            scrollVto.removeOnScrollChangedListener(homeScrollListener);
                            scrollVto.addOnScrollChangedListener(homeScrollListener);
                        }
                        if (homeFocusListener != null && a.root != null) {
                            android.view.ViewTreeObserver rootVto = a.root.getViewTreeObserver();
                            if (rootVto != null && rootVto.isAlive()) {
                                rootVto.removeOnGlobalFocusChangeListener(homeFocusListener);
                                rootVto.addOnGlobalFocusChangeListener(homeFocusListener);
                            }
                        }
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        a.ui.removeCallbacks(settleNavigation);
                        deferredFocusWork = null;
                        navigationBusy = viewportPostersDeferred = false;
                        if (ambient != null) ambient.setNavigationPaused(false);
                        lastHomeScrollY[0] = Integer.MIN_VALUE;
                        android.view.ViewTreeObserver scrollVto = v.getViewTreeObserver();
                        if (scrollVto != null && scrollVto.isAlive()) {
                            scrollVto.removeOnScrollChangedListener(homeScrollListener);
                        }
                        if (homeFocusListener != null && a.root != null) {
                            android.view.ViewTreeObserver rootVto = a.root.getViewTreeObserver();
                            if (rootVto != null && rootVto.isAlive()) {
                                rootVto.removeOnGlobalFocusChangeListener(homeFocusListener);
                            }
                        }
                        detachPendingAnchorLayoutListener();
                        cancelHeroPreview();
                        if (pendingHeroLoad != null) {
                            a.ui.removeCallbacks(pendingHeroLoad);
                            pendingHeroLoad = null;
                        }
                        if (pendingHeroPrewarm != null) {
                            a.ui.removeCallbacks(pendingHeroPrewarm);
                            pendingHeroPrewarm = null;
                        }
                    }
                });
        try {
            android.view.ViewTreeObserver initScrollVto = a.scroll.getViewTreeObserver();
            if (initScrollVto != null && initScrollVto.isAlive()) {
                initScrollVto.addOnScrollChangedListener(homeScrollListener);
            }
        } catch (Throwable ignored) {
        }
        if (homeFocusListener != null && a.root != null) {
            try {
                android.view.ViewTreeObserver initRootVto = a.root.getViewTreeObserver();
                if (initRootVto != null && initRootVto.isAlive()) {
                    initRootVto.addOnGlobalFocusChangeListener(homeFocusListener);
                }
            } catch (Throwable ignored) {
            }
        }
        retainedRoot = a.root;
        retainedBody = a.body;
        retainedScroll = a.scroll;
        retainedDock = a.homeDock;
        retainedWidth = a.windowWidth();
        retainedHeight = a.windowHeight();
        retainedFontScale = a.getResources().getConfiguration().fontScale;
        retainedEngineEpoch = a.engineEpoch;
        retainedAppearance = appearance();
        if (a.current != null) a.current.retainedHome = this;
        if (a.isTvDevice()) {
            SourcePicker.prewarmForHomeIdle(a);
            CatalogScreen.prewarmTvHistoryOnIdle(a);
        }
        boolean explicitSelection =
                a.current != null && site.key.equals(a.current.explicitlySelectedHomeSite);
        if (a.current != null) a.current.explicitlySelectedHomeSite = null;
        boolean deferred =
                !showSourceLibrary
                        || deferPluginLibrary(curatedHost != null, explicitSelection, site);
        Snapshot saved = state.snapshot != null ? state.snapshot : a.homeData.get(site.key);
        if (saved != null
                && (state.snapshot != null || System.currentTimeMillis() - saved.time < 300000)) {
            snapshot = saved;
            renderSnapshot(!deferred);
            if (deferred && needsLibraryRefresh(saved, true)) offerSourceLibrary();
            return;
        }
        if ((!a.reduced || deferred) && (site.api == null || !site.api.contains("fixture.test"))) {
            Snapshot disk =
                    startupCache != null && site.key.equals(startupCache.siteKey)
                            ? startupCache.library
                            : readDiskSnapshot(a, site.key);
            if (disk != null && !disk.videos.isEmpty()) {
                snapshot = disk;
                a.homeData.put(site.key, disk);
                renderSnapshot(!deferred);
                if (needsLibraryRefresh(disk, a.isTvDevice())) {
                    if (deferred) offerSourceLibrary();
                    else refreshHomeSilently();
                }
                return;
            }
        }
        if (deferred) offerSourceLibrary();
        else loadHome();
    }

    // The public TV shelves are independent of the selected source's native plugin.
    static boolean deferPluginLibrary(
            boolean publicTvHome, boolean explicitSelection, Cms.Site site) {
        return publicTvHome && !explicitSelection && CspEngine.eligible(site);
    }

    static boolean canRestoreDeferredLibrary(
            boolean publicTvHome, Cms.Config config, String selected, String interrupted) {
        if (config == null
                || selected == null
                || selected.isEmpty()
                || !selected.equals(interrupted)) return false;
        for (Cms.Site candidate : config.sites) {
            if (candidate != null && selected.equals(candidate.key))
                return deferPluginLibrary(publicTvHome, false, candidate);
        }
        return false;
    }

    static boolean needsLibraryRefresh(Snapshot cached, boolean tv) {
        return System.currentTimeMillis() - cached.time >= (tv ? 1800000L : 300000L)
                || ((cached.filterSchema == null || cached.filterSchema.trim().length() <= 2)
                        && !cached.categories.isEmpty());
    }

    private void offerSourceLibrary() {
        if (snapshot == null) {
            status.setVisibility(View.GONE);
            filterToggle.setVisibility(View.GONE);
            if (a.current != null && a.current.focus == null) {
                View initial = firstVisibleCuratedFocusTarget();
                if (initial != null && initial.getTag() != null) {
                    a.current.focus = String.valueOf(initial.getTag());
                    restoreFocus();
                }
            }
        }
        libraryAction.setText(snapshot == null || !state.ready ? "打开片库" : "刷新片库");
        libraryAction.setVisibility(View.VISIBLE);
        wireNavigation();
    }

    private void openSourceLibrary() {
        if (!active() || busy || libraryAction.getVisibility() != View.VISIBLE) return;
        if (libraryAction.hasFocus()) source.requestFocus();
        libraryAction.setVisibility(View.GONE);
        filterToggle.setVisibility(
                SourceController.isConfigOrNetdiskSite(site) ? View.GONE : View.VISIBLE);
        wireNavigation();
        if (snapshot == null || snapshot.recommendationsPending) loadHome();
        else if (!state.ready && !state.category.isEmpty()) loadCategory(true);
        else refreshHomeSilently();
    }

    boolean hasModalDialogOpen() {
        return (a.sourceDialog != null && a.sourceDialog.isShowing())
                || (a.appDialog != null && a.appDialog.isShowing())
                || (a.accountDialog != null && a.accountDialog.isShowing());
    }

    int viewTopInScrollContent(View target) {
        if (target == null || a.scroll == null || a.scroll.getChildCount() == 0) return 0;
        View scrollChild = a.scroll.getChildAt(0);
        int top = 0;
        View cur = target;
        while (cur != null && cur != scrollChild) {
            top += cur.getTop();
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof View ? (View) p : null;
        }
        return top;
    }

    int measureAnchorRelTopPx(View target) {
        if (target == null || a.scroll == null) return 0;
        int[] tLoc = new int[2];
        int[] sLoc = new int[2];
        target.getLocationOnScreen(tLoc);
        a.scroll.getLocationOnScreen(sLoc);
        return tLoc[1] - sLoc[1];
    }

    private android.view.ViewTreeObserver.OnGlobalLayoutListener pendingAnchorLayoutListener;
    private View pendingAnchorLayoutHost;

    private void detachPendingAnchorLayoutListener() {
        if (pendingAnchorLayoutListener != null && pendingAnchorLayoutHost != null) {
            try {
                pendingAnchorLayoutHost
                        .getViewTreeObserver()
                        .removeOnGlobalLayoutListener(pendingAnchorLayoutListener);
            } catch (Throwable ignored) {
            }
        }
        pendingAnchorLayoutListener = null;
        pendingAnchorLayoutHost = null;
    }

    private boolean applySwitchAnchorStep(HomeSourceSwitchAnchor anchor, boolean consumeNow) {
        if (!active() || pendingSwitchAnchor != anchor) return false;
        if (!anchor.canApplyFocus(
                ticket, sourceSwitchSerial, site == null ? "" : site.key, hasModalDialogOpen())) {
            return false;
        }
        boolean layoutMeasured = false;
        if (a.scroll != null && a.scroll.getChildCount() > 0 && source != null) {
            View scrollChild = a.scroll.getChildAt(0);
            int contentH = scrollChild.getHeight();
            int viewportH = a.scroll.getHeight();
            layoutMeasured = contentH > 0 && viewportH > 0 && source.getHeight() > 0;
            int desiredY =
                    layoutMeasured
                            ? HomeSourceSwitchAnchor.computeAlignedScrollY(
                                    viewTopInScrollContent(source),
                                    anchor.anchorRelTopPx,
                                    contentH,
                                    viewportH)
                            : anchor.fallbackScrollY;
            if (a.scroll instanceof TvScrollView) {
                ((TvScrollView) a.scroll).suppressNextReveal = true;
            }
            a.scroll.scrollTo(0, desiredY);
            if (a.homeDock != null) a.homeDock.syncScrollYImmediate(desiredY);
            syncBackdropScrollState(desiredY);
            if (ambient != null) {
                ambient.setScrollReveal(
                        HomeAmbient.computeScrollReveal(desiredY, curatedHeroHeightPx));
            }
            if (a.current != null) a.current.scroll = desiredY;
        }
        if (source != null && source.isShown() && source.isFocusable()) {
            if (a.scroll instanceof TvScrollView) {
                ((TvScrollView) a.scroll).suppressNextReveal = true;
            }
            source.requestFocus();
            a.autoFocus = source;
            if (a.current != null) a.current.focus = "source-switcher";
        }
        if (consumeNow && layoutMeasured) {
            anchor.consume();
        }
        return layoutMeasured;
    }

    void alignSwitchAnchorIfActive(final boolean consumeAfterAlign) {
        final HomeSourceSwitchAnchor anchor = pendingSwitchAnchor;
        if (anchor == null) return;
        final String curKey = site == null ? "" : site.key;
        if (!anchor.canApplyFocus(ticket, sourceSwitchSerial, curKey, hasModalDialogOpen())) {
            detachPendingAnchorLayoutListener();
            return;
        }
        // Apply immediate best-effort alignment without consuming so the post-layout pass
        // still runs after the newly bound catalog list finishes real measurement/layout.
        applySwitchAnchorStep(anchor, false);
        detachPendingAnchorLayoutListener();
        final View host = a.scroll != null ? a.scroll : a.body;
        if (host == null) {
            if (consumeAfterAlign) anchor.consume();
            return;
        }
        final boolean[] settled = {false};
        final Runnable finalizeAlign =
                () -> {
                    if (settled[0]) return;
                    settled[0] = true;
                    detachPendingAnchorLayoutListener();
                    applySwitchAnchorStep(anchor, consumeAfterAlign);
                    if (consumeAfterAlign && !anchor.consumed && pendingSwitchAnchor == anchor) {
                        anchor.consume();
                    }
                };
        android.view.ViewTreeObserver.OnGlobalLayoutListener l =
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (settled[0]) {
                            detachPendingAnchorLayoutListener();
                            return;
                        }
                        if (!active() || pendingSwitchAnchor != anchor) {
                            settled[0] = true;
                            detachPendingAnchorLayoutListener();
                            return;
                        }
                        if (!anchor.canApplyFocus(
                                ticket,
                                sourceSwitchSerial,
                                site == null ? "" : site.key,
                                hasModalDialogOpen())) {
                            settled[0] = true;
                            detachPendingAnchorLayoutListener();
                            return;
                        }
                        finalizeAlign.run();
                    }
                };
        pendingAnchorLayoutListener = l;
        pendingAnchorLayoutHost = host;
        try {
            host.getViewTreeObserver().addOnGlobalLayoutListener(l);
        } catch (Throwable ignored) {
            pendingAnchorLayoutListener = null;
            pendingAnchorLayoutHost = null;
        }
        // Post-frame fallback in case layout dimensions did not trigger another global layout pass.
        host.post(finalizeAlign);
    }

    /**
     * Switches the active catalog site in-place without destroying HomeScreen, jumping to
     * scrollY=0, clearing the back stack, or letting stale requests from previous sites overwrite
     * UI/focus.
     */
    void switchSiteInPlace(Cms.Site nextSite, int anchorRelTopPx, int fallbackScrollY) {
        if (!active() || nextSite == null) return;
        if (sourceLibraryHost != null && sourceLibraryHost.getVisibility() != View.VISIBLE) {
            sourceLibraryHost.setVisibility(View.VISIBLE);
        }
        if (libraryAction != null) libraryAction.setVisibility(View.GONE);
        detachPendingAnchorLayoutListener();
        cancelGrid();
        if (pendingTabSwitch != null) {
            a.ui.removeCallbacks(pendingTabSwitch);
            pendingTabSwitch = null;
        }
        a.cancelPageRequests();
        request++;
        gridEpoch++;
        sourceSwitchSerial++;
        busy = false;
        pendingFocus = null;

        this.site = nextSite;
        this.snapshot = null;
        this.state = new State(nextSite.key);
        this.state.engineEpoch = a.engineEpoch;
        if (a.current != null) {
            a.current.homeState = this.state;
            a.current.focus = "source-switcher";
        }
        this.pendingSwitchAnchor =
                new HomeSourceSwitchAnchor(
                        ticket,
                        sourceSwitchSerial,
                        nextSite.key,
                        "source-switcher",
                        anchorRelTopPx,
                        fallbackScrollY);

        if (source != null) {
            source.setText(nextSite.name);
            source.setContentDescription("当前片源：" + nextSite.name + "，按确认键切换");
        }
        if (filterToggle != null) {
            filterToggle.setVisibility(
                    SourceController.isConfigOrNetdiskSite(nextSite) ? View.GONE : View.VISIBLE);
            updateFilterToggle();
        }
        if (filters != null) filters.removeAllViews();
        tabs.clear();
        tabIds.clear();
        if (inlineFilters != null) {
            inlineFilters.clearViews();
            inlineFilters.mode = "none";
            inlineFilters.schema = "";
            inlineFilters.setVisibility(View.GONE);
        }
        clearGrid();
        if (earlier != null) earlier.setVisibility(View.GONE);
        if (more != null) more.setVisibility(View.GONE);
        if (status != null) {
            status.setText("正在加载 " + nextSite.name + "…");
            status.setVisibility(View.VISIBLE);
        }
        wireNavigation();
        alignSwitchAnchorIfActive(false);

        Snapshot saved = a.homeData.get(nextSite.key);
        if (saved != null
                && !saved.videos.isEmpty()
                && System.currentTimeMillis() - saved.time < 300000) {
            snapshot = saved;
            renderSnapshot();
            return;
        }
        if (!a.reduced && (nextSite.api == null || !nextSite.api.contains("fixture.test"))) {
            Snapshot disk = readDiskSnapshot(a, nextSite.key);
            if (disk != null && !disk.videos.isEmpty()) {
                snapshot = disk;
                a.homeData.put(nextSite.key, disk);
                renderSnapshot();
                if (needsLibraryRefresh(disk, a.isTvDevice())) {
                    refreshHomeSilently();
                }
                return;
            }
        }
        loadHome();
    }

    static Cms.Listing parseHomeListing(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new Cms.Listing();
        try {
            String trimmed = raw.trim();
            if (trimmed.startsWith("<")) {
                return Cms.listing(raw);
            }
            if (new JSONObject(raw).has("list")) {
                return Cms.listing(raw);
            }
        } catch (Throwable ignored) {
        }
        return new Cms.Listing();
    }

    void refreshHomeSilently() {
        final int token = request;
        final Cms.Site reqSite = site;
        if (reqSite == null) return;
        a.submitPage(
                () -> {
                    commitLoadingSite(a, reqSite.key);
                    try {
                        SourceEngine engine = libraryEngine(reqSite);
                        String raw = libraryHome(engine);
                        RequestScope.checkCurrent();
                        List<Cms.Category> categories = Cms.categories(raw);
                        Cms.Listing list = parseHomeListing(raw);
                        clean(list.videos);
                        if (list.videos.isEmpty())
                            try {
                                traceSourcePhase("recommendations_begin");
                                list = Cms.listing(engine.homeVideos());
                                traceSourcePhase("recommendations_ready");
                                clean(list.videos);
                            } catch (Throwable ignored) {
                            }
                        RequestScope.checkCurrent();
                        String skip = "";
                        if (list.videos.isEmpty() && !categories.isEmpty()) {
                            skip = categories.get(0).id;
                            traceSourcePhase("category_begin");
                            list = Cms.listing(engine.category(skip, 1));
                            traceSourcePhase("category_ready");
                            clean(list.videos);
                        }
                        if (list.videos.isEmpty() && categories.isEmpty()) return;
                        RequestScope.checkCurrent();
                        final Snapshot fresh =
                                new Snapshot(list.videos, categories, skip, list.pageCount);
                        fresh.filterSchema = raw;
                        writeDiskSnapshot(a, reqSite.key, fresh);
                        a.ui.post(
                                () -> {
                                    a.homeData.put(reqSite.key, fresh);
                                    if (!active() || snapshot == null || reqSite != site) return;
                                    boolean onDefaultTab =
                                            !busy
                                                    && token == request
                                                    && state != null
                                                    && (state.category == null
                                                            || state.category.isEmpty())
                                                    && state.page == 1;
                                    if (onDefaultTab) {
                                        boolean changed = !sameSnapshotContent(snapshot, fresh);
                                        snapshot = fresh;
                                        state.snapshot = fresh;
                                        if (changed) {
                                            state.ready = false;
                                            renderSnapshot();
                                        } else if (inlineFilters != null) {
                                            inlineFilters.render();
                                            updateFilterToggle();
                                            wireNavigation();
                                        }
                                    } else {
                                        snapshot.filterSchema = fresh.filterSchema;
                                        if (inlineFilters != null) {
                                            inlineFilters.render();
                                            updateFilterToggle();
                                            wireNavigation();
                                        }
                                    }
                                });
                    } catch (Throwable ignored) {
                    } finally {
                        commitLoadingSite(a, "");
                    }
                });
    }

    /** Compare every displayed or actionable value, including later cards and category metadata. */
    static boolean sameSnapshotContent(Snapshot old, Snapshot fresh) {
        if (old == fresh) return true;
        if (old == null
                || fresh == null
                || old.pages != fresh.pages
                || !Objects.equals(old.skip, fresh.skip)
                || !Objects.equals(old.filterSchema, fresh.filterSchema)
                || old.recommendationsPending != fresh.recommendationsPending
                || old.categories.size() != fresh.categories.size()
                || old.videos.size() != fresh.videos.size()) return false;
        for (int i = 0; i < old.categories.size(); i++) {
            Cms.Category left = old.categories.get(i), right = fresh.categories.get(i);
            if (!Objects.equals(left.id, right.id) || !Objects.equals(left.name, right.name))
                return false;
        }
        for (int i = 0; i < old.videos.size(); i++) {
            Cms.Video left = old.videos.get(i), right = fresh.videos.get(i);
            if (!Arrays.asList(
                                    left.id,
                                    left.title,
                                    left.poster,
                                    left.remarks,
                                    left.year,
                                    left.area,
                                    left.genre,
                                    left.actor,
                                    left.director,
                                    left.description,
                                    left.action,
                                    left.tag,
                                    left.doubanScore)
                            .equals(
                                    Arrays.asList(
                                            right.id,
                                            right.title,
                                            right.poster,
                                            right.remarks,
                                            right.year,
                                            right.area,
                                            right.genre,
                                            right.actor,
                                            right.director,
                                            right.description,
                                            right.action,
                                            right.tag,
                                            right.doubanScore))
                    || left.lines.size() != right.lines.size()) return false;
            for (int l = 0; l < left.lines.size(); l++) {
                Cms.Line a = left.lines.get(l), b = right.lines.get(l);
                if (!Objects.equals(a.name, b.name) || a.episodes.size() != b.episodes.size())
                    return false;
                for (int e = 0; e < a.episodes.size(); e++) {
                    Cms.Episode x = a.episodes.get(e), y = b.episodes.get(e);
                    if (!Objects.equals(x.name, y.name)
                            || !Objects.equals(x.url, y.url)
                            || !x.headers.equals(y.headers)
                            || !String.valueOf(x.media).equals(String.valueOf(y.media)))
                        return false;
                }
            }
        }
        return true;
    }

    Map<String, Object> appearance() {
        Map<String, Object> values = new LinkedHashMap<>();
        Map<String, ?> prefs = a.prefs.getAll();
        for (String key :
                new String[] {
                    Prefs.HOME_COLUMNS,
                    Prefs.HOME_ROWS,
                    Prefs.HOME_SECTIONS,
                    Prefs.HOME_AMBIENT,
                    Prefs.WALLPAPER_ENABLED,
                    Prefs.WALLPAPER_DIM,
                    Prefs.REDUCED,
                    Prefs.REDUCED_TRANSPARENCY,
                    Prefs.UI_SCALE_PERCENT,
                    Prefs.NAV_SCALE_PERCENT,
                    Prefs.TV_DOCK_POSITION,
                    Prefs.TV_NAVIGATION_MODE,
                    Prefs.TV_AMBIENT_PERCENT,
                    Prefs.TV_BG_MODE,
                    Prefs.TV_GLOW_PRESET,
                    Prefs.TV_GLOW_COLOR_LEFT,
                    Prefs.TV_GLOW_COLOR_RIGHT
                }) values.put(key, prefs.get(key));
        values.put("tv_nav_custom", TvNavConfig.signature(a));
        values.put("tv_home_sections", TvHomeSections.signature(a));
        return values;
    }

    /** Reattach the exact home tree after detail/playback, without a catalogue request. */
    boolean resume() {
        if (retainedRoot == null
                || state == null
                || (!state.ready
                        && !(snapshot == null
                                && libraryAction != null
                                && libraryAction.getVisibility() == View.VISIBLE))
                || busy
                || retainedWidth != a.windowWidth()
                || retainedHeight != a.windowHeight()
                || retainedFontScale != a.getResources().getConfiguration().fontScale
                || retainedEngineEpoch != a.engineEpoch
                || !appearance().equals(retainedAppearance)
                || !site.key.equals(a.prefs.getString(Prefs.SELECTED_SITE, ""))) return false;
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed();
        }
        a.preparePage(true);
        ticket = a.generation;
        request++;
        cancelGrid();
        a.root = retainedRoot;
        a.body = retainedBody;
        a.scroll = retainedScroll;
        a.homeDock = retainedDock;
        a.homeAmbient = ambient;
        if (ambient != null) {
            ambient.setStagePaused(false);
            if (!navigationBusy) ambient.setNavigationPaused(false);
        }
        boolean alreadyAttached = retainedRoot.isAttachedToWindow();
        a.presentRoot(retainedRoot, false);
        completeColdMovieShelf();
        historySection();
        boolean curatedFirstShelfRebuilt = false;
        if (a.isTvDevice()
                && !a.privateMode
                && curatedFirstShelfHost != null
                && curatedCatalog != null) {
            boolean showHistory = TvHomeSections.isVisible(a, TvHomeSections.ID_CONTINUE_WATCHING);
            boolean showDramas = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_DRAMAS);
            boolean hasDramas =
                    showDramas
                            && curatedCatalog.hotDramas != null
                            && !curatedCatalog.hotDramas.isEmpty();
            boolean expandFullRow =
                    TvHomeSections.shouldExpandContinueWatchingFullRow(
                            showHistory, showDramas, hasDramas);
            int maxHistoryCards = TvHomeSections.maxContinueWatchingCards(expandFullRow);
            List<WatchHistory.Entry> recentEntries =
                    showHistory
                            ? selectCuratedRecentHistory(
                                    a.watchHistory(), a.privateMode, maxHistoryCards)
                            : java.util.Collections.emptyList();
            String nextSig =
                    (expandFullRow ? "F:" : "S:") + buildCuratedHistorySignature(recentEntries);
            if (!Objects.equals(nextSig, lastCuratedHistorySig)) {
                renderCuratedFirstShelfRow(curatedCatalog.hotDramas);
                curatedFirstShelfRebuilt = true;
            }
            if (TvCuratedHome.isMemoryCatalogStale()) {
                final int resumeCuratedTicket = ticket;
                TvCuratedHome.loadAsync(
                        a,
                        fresh -> {
                            if (!active()
                                    || resumeCuratedTicket != ticket
                                    || fresh == null
                                    || !fresh.live
                                    || a.current == null
                                    || !a.current.home
                                    || hasModalDialogOpen()) {
                                return;
                            }
                            if (curatedCatalog != null
                                    && curatedCatalog.live
                                    && TvCuratedHome.sameCatalogVisuals(curatedCatalog, fresh)) {
                                curatedCatalog = fresh;
                                return;
                            }
                            View curF = a.getCurrentFocus();
                            String restoreTag =
                                    (curF != null
                                                    && curF.getTag() instanceof String
                                                    && ((String) curF.getTag())
                                                            .startsWith("home-curated-"))
                                            ? (String) curF.getTag()
                                            : null;
                            curatedCatalog = fresh;
                            renderCuratedSection(fresh);
                            wireNavigation();
                            if (restoreTag != null && curatedHost != null) {
                                View match = curatedHost.findViewWithTag(restoreTag);
                                if (match != null && match.isShown()) match.requestFocus();
                            }
                        });
            }
        }
        int drawn = state.windowStart;
        for (List<View> row : rows) drawn += row.size();
        boolean appended = drawn < windowEnd();
        if (appended) {
            if (alreadyAttached && rows.size() >= 2 && retainedRoot != null) {
                final int resumeDrawn = drawn;
                final int resumeEpoch = gridEpoch;
                retainedRoot.postOnAnimation(
                        () -> {
                            if (active() && resumeEpoch == gridEpoch) {
                                appendCards(resumeDrawn, resumeEpoch, true);
                            }
                        });
            } else {
                appendCards(drawn, gridEpoch, true);
            }
        }
        if (!alreadyAttached) {
            resumeVisibleMissingPosters(retainedRoot);
        }
        final int resumeTicket = ticket;
        if (retainedRoot != null) {
            retainedRoot.postDelayed(
                    () -> {
                        if (active() && resumeTicket == ticket) {
                            resumeMissingPosters(retainedRoot);
                        }
                    },
                    alreadyAttached ? 850L : 16L);
        }
        updateMore();
        updateFilterContinueButton();
        if (curatedFirstShelfRebuilt
                || (appended && !(alreadyAttached && rows.size() >= 2))
                || !a.isTvDevice()) {
            wireNavigation();
        }
        if (a.scroll != null) {
            int sy = a.scroll.getScrollY();
            if (a.homeDock != null) {
                a.homeDock.syncScrollYImmediate(sy);
            }
            syncBackdropScrollState(sy);
            if (ambient != null) {
                ambient.setScrollReveal(HomeAmbient.computeScrollReveal(sy, curatedHeroHeightPx));
            }
        }
        if (alreadyAttached && a.isTvDevice() && a.current != null) {
            if (a.scroll != null && a.scroll.getScrollY() != a.current.scroll) {
                a.scroll.scrollTo(0, a.current.scroll);
                if (a.homeDock != null) {
                    a.homeDock.syncScrollYImmediate(a.current.scroll);
                }
                syncBackdropScrollState(a.current.scroll);
                if (ambient != null) {
                    ambient.setScrollReveal(
                            HomeAmbient.computeScrollReveal(a.current.scroll, curatedHeroHeightPx));
                }
            }
            if (a.current.focus != null) {
                View target = retainedRoot.findViewWithTag(a.current.focus);
                if (target != null
                        && (!target.isShown() || !target.isFocusable() || !target.isEnabled())) {
                    target = MainActivity.findVisibleFocusableByTag(retainedRoot, a.current.focus);
                }
                if (target != null) {
                    if (!target.hasFocus()) target.requestFocus();
                    a.autoFocus = target;
                }
            }
        }
        return true;
    }

    void resumeVisibleMissingPosters(View rootView) {
        if (rootView == null) return;
        if (navigationBusy) {
            viewportPostersDeferred = true;
            return;
        }
        android.graphics.Rect vis = new android.graphics.Rect();
        resumeVisibleMissingPostersWalk(rootView, vis);
    }

    private void resumeVisibleMissingPostersWalk(View view, android.graphics.Rect vis) {
        if (view == null || view.getVisibility() != View.VISIBLE) return;
        if (view instanceof ImageView) {
            if (view instanceof AmbientPoster && ((AmbientPoster) view).curatedItem != null) {
                AmbientPoster poster = (AmbientPoster) view;
                if (poster.needsCuratedArt() && view.getGlobalVisibleRect(vis))
                    poster.requestCuratedArt();
                return;
            }
            if (((ImageView) view).getDrawable() == null
                    && view.getTag() instanceof String
                    && view.getGlobalVisibleRect(vis)) {
                a.poster((String) view.getTag(), (ImageView) view);
            }
            return;
        }
        if (view instanceof android.view.ViewGroup) {
            if (!view.getGlobalVisibleRect(vis)) return;
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                resumeVisibleMissingPostersWalk(group.getChildAt(i), vis);
            }
        }
    }

    void resumeMissingPosters(View view) {
        if (view instanceof ImageView
                && ((ImageView) view).getDrawable() == null
                && view.getTag() instanceof String) {
            a.poster((String) view.getTag(), (ImageView) view);
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                resumeMissingPosters(group.getChildAt(i));
        }
    }

    private static void commitLoadingSite(MainActivity a, String siteKey) {
        if (a == null || a.prefs == null) return;
        a.prefs.edit().putString(Prefs.LOADING_SITE, siteKey == null ? "" : siteKey).commit();
    }

    void loadHome() {
        if (busy) return;
        final Cms.Site reqSite = site;
        if (reqSite == null) return;
        busy = true;
        status.setVisibility(View.VISIBLE);
        status.setText("正在整理片单…");
        more.setVisibility(View.GONE);
        final int reqGeneration = ticket;
        final int token = ++request;
        a.loadingGuard.claim(reqSite.key, reqGeneration, token);
        if (a.prefs != null) {
            a.prefs.edit().putString(Prefs.LOADING_SITE, site.key == null ? "" : site.key).apply();
        }
        a.submitPage(
                () -> {
                    if (a.loadingGuard.isOwner(reqSite.key, reqGeneration, token)) {
                        commitLoadingSite(a, reqSite.key);
                    }
                    try {
                        SourceEngine engine = libraryEngine(reqSite);
                        String raw = libraryHome(engine);
                        RequestScope.checkCurrent();
                        List<Cms.Category> categories = Cms.categories(raw);
                        Cms.Listing list = parseHomeListing(raw);
                        clean(list.videos);
                        if (list.videos.isEmpty()
                                && !categories.isEmpty()
                                && !SourceController.isConfigOrNetdiskSite(reqSite)) {
                            Snapshot navigation =
                                    new Snapshot(new ArrayList<>(), categories, "", 1);
                            navigation.filterSchema = raw;
                            navigation.recommendationsPending = true;
                            a.ui.post(
                                    () -> {
                                        if (!active() || token != request || reqSite != site)
                                            return;
                                        snapshot = navigation;
                                        renderSnapshot();
                                        status.setText("正在读取推荐…");
                                    });
                        }
                        if (list.videos.isEmpty())
                            try {
                                traceSourcePhase("recommendations_begin");
                                list = Cms.listing(engine.homeVideos());
                                traceSourcePhase("recommendations_ready");
                                clean(list.videos);
                            } catch (Throwable ignored) {
                            }
                        RequestScope.checkCurrent();
                        String skip = "";
                        if (list.videos.isEmpty() && !categories.isEmpty()) {
                            skip = categories.get(0).id;
                            traceSourcePhase("category_begin");
                            list = Cms.listing(engine.category(skip, 1));
                            traceSourcePhase("category_ready");
                            clean(list.videos);
                        }
                        Snapshot result =
                                new Snapshot(list.videos, categories, skip, list.pageCount);
                        RequestScope.checkCurrent();
                        result.filterSchema = raw;
                        if ((!a.reduced
                                        || deferPluginLibrary(
                                                a.isTvDevice() && !a.privateMode, false, reqSite))
                                && (reqSite.api == null || !reqSite.api.contains("fixture.test"))) {
                            a.worker.execute(() -> writeDiskSnapshot(a, reqSite.key, result));
                        }
                        a.ui.post(
                                () -> {
                                    if (a.loadingGuard.releaseIfOwner(
                                            reqSite.key, reqGeneration, token)) {
                                        a.prefs.edit().putString(Prefs.LOADING_SITE, "").apply();
                                    }
                                    if (!active() || token != request || reqSite != site) return;
                                    busy = false;
                                    snapshot = result;
                                    a.homeData.put(reqSite.key, result);
                                    renderSnapshot();
                                });
                    } catch (Throwable e) {
                        AppLog.w("HomeScreen", "loadHome failed for " + reqSite.key, e);
                        a.ui.post(
                                () -> {
                                    if (a.loadingGuard.releaseIfOwner(
                                            reqSite.key, reqGeneration, token)) {
                                        a.prefs.edit().putString(Prefs.LOADING_SITE, "").apply();
                                    }
                                    if (!active() || token != request || reqSite != site) return;
                                    busy = false;
                                    status.setText(a.message(e));
                                    more.setText("重新加载");
                                    more.setVisibility(View.VISIBLE);
                                    wireNavigation();
                                    if (pendingSwitchAnchor != null
                                            && pendingSwitchAnchor.canApplyFocus(
                                                    ticket,
                                                    sourceSwitchSerial,
                                                    site == null ? "" : site.key,
                                                    hasModalDialogOpen())) {
                                        alignSwitchAnchorIfActive(true);
                                    } else if (source != null
                                            && source.isShown()
                                            && (pendingSwitchAnchor == null
                                                    || !pendingSwitchAnchor.userMovedFocus)) {
                                        source.requestFocus();
                                    }
                                });
                    }
                });
    }

    private static void traceSourcePhase(String phase) {
        if (android.util.Log.isLoggable("MarcoSourceBoot", android.util.Log.DEBUG)) {
            android.util.Log.d("MarcoSourceBoot", phase);
        }
    }

    private SourceEngine libraryEngine(Cms.Site selected) throws Exception {
        traceSourcePhase("engine_begin");
        SourceEngine engine = a.engine(selected);
        traceSourcePhase("engine_ready");
        return engine;
    }

    private String libraryHome(SourceEngine engine) throws Exception {
        traceSourcePhase("home_begin");
        String result = engine.home();
        traceSourcePhase("home_ready");
        return result;
    }

    private static java.io.File snapshotCacheFile(MainActivity a, String siteKey) {
        try {
            java.io.File dir = new java.io.File(a.getCacheDir(), "home_snap_v1");
            if (!dir.exists()) dir.mkdirs();
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest =
                    md.digest(
                            (siteKey == null ? "" : siteKey)
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(32);
            for (int i = 0; i < 16 && i < digest.length; i++) {
                hex.append(String.format(java.util.Locale.US, "%02x", digest[i] & 0xff));
            }
            return new java.io.File(dir, hex + ".json");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeDiskSnapshot(MainActivity a, String siteKey, Snapshot snap) {
        if (a == null || snap == null || (snap.videos.isEmpty() && snap.categories.isEmpty()))
            return;
        java.io.File file = snapshotCacheFile(a, siteKey);
        if (file == null) return;
        try {
            JSONObject root = new JSONObject();
            root.put("skip", snap.skip == null ? "" : snap.skip);
            root.put("pages", snap.pages);
            root.put("filterSchema", snap.filterSchema == null ? "{}" : snap.filterSchema);
            org.json.JSONArray cats = new org.json.JSONArray();
            for (Cms.Category c : snap.categories) {
                JSONObject cj = new JSONObject();
                cj.put("id", c.id);
                cj.put("name", c.name);
                cats.put(cj);
            }
            root.put("categories", cats);
            org.json.JSONArray vids = new org.json.JSONArray();
            int limit = Math.min(40, snap.videos.size());
            for (int i = 0; i < limit; i++) {
                Cms.Video v = snap.videos.get(i);
                JSONObject vj = new JSONObject();
                vj.put("id", v.id == null ? "" : v.id);
                vj.put("title", v.title == null ? "" : v.title);
                vj.put("poster", v.poster == null ? "" : v.poster);
                vj.put("remarks", v.remarks == null ? "" : v.remarks);
                vj.put("year", v.year == null ? "" : v.year);
                vj.put("area", v.area == null ? "" : v.area);
                vj.put("genre", v.genre == null ? "" : v.genre);
                vj.put("actor", v.actor == null ? "" : v.actor);
                vj.put("director", v.director == null ? "" : v.director);
                vj.put("description", v.description == null ? "" : v.description);
                vj.put("tag", v.tag == null ? "" : v.tag);
                vj.put("action", v.action == null ? "" : v.action);
                vj.put("doubanScore", v.doubanScore == null ? "" : v.doubanScore);
                vj.put("doubanId", v.doubanId == null ? "" : v.doubanId);
                vids.put(vj);
            }
            root.put("videos", vids);
            byte[] bytes = root.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                out.write(bytes);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Snapshot readDiskSnapshot(MainActivity a, String siteKey) {
        java.io.File file = snapshotCacheFile(a, siteKey);
        if (file == null || !file.exists() || file.length() <= 0 || file.length() > 512 * 1024)
            return null;
        // Expire disk snapshot after 3 days
        if (System.currentTimeMillis() - file.lastModified() > 3L * 24 * 3600 * 1000) return null;
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            JSONObject root = new JSONObject(Cms.read(in, 512 * 1024));
            String skip = root.optString("skip", "");
            int pages = Math.max(1, root.optInt("pages", 1));
            List<Cms.Category> categories = new ArrayList<>();
            org.json.JSONArray cats = root.optJSONArray("categories");
            if (cats != null) {
                for (int i = 0; i < cats.length(); i++) {
                    JSONObject cj = cats.optJSONObject(i);
                    if (cj != null) {
                        String id = cj.optString("id", "");
                        String name = cj.optString("name", "");
                        if (!id.isEmpty() && !name.isEmpty()) {
                            categories.add(new Cms.Category(id, name));
                        }
                    }
                }
            }
            List<Cms.Video> videos = new ArrayList<>();
            org.json.JSONArray vids = root.optJSONArray("videos");
            if (vids != null) {
                for (int i = 0; i < vids.length(); i++) {
                    JSONObject vj = vids.optJSONObject(i);
                    if (vj != null) {
                        Cms.Video v = new Cms.Video();
                        v.id = vj.optString("id", "");
                        v.title = vj.optString("title", "");
                        v.poster = vj.optString("poster", "");
                        v.remarks = vj.optString("remarks", "");
                        v.year = vj.optString("year", "");
                        v.area = vj.optString("area", "");
                        v.genre = vj.optString("genre", vj.optString("tag", ""));
                        v.actor = vj.optString("actor", "");
                        v.director = vj.optString("director", "");
                        v.description = vj.optString("description", "");
                        v.tag = vj.optString("tag", "");
                        v.action = vj.optString("action", "");
                        v.doubanScore = vj.optString("doubanScore", "");
                        v.doubanId = vj.optString("doubanId", "");
                        if (!v.id.isEmpty() && !v.title.isEmpty()) {
                            videos.add(v);
                        }
                    }
                }
            }
            if (videos.isEmpty()) return null;
            Snapshot snap = new Snapshot(videos, categories, skip, pages);
            snap.time = file.lastModified();
            snap.filterSchema = root.optString("filterSchema", "{}");
            return snap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    void openCuratedCard(Cms.Video item) {
        TvEpisodeFirstPaint.fromClick(
                () -> {
                    ImmersivePoster.ArtworkBundle art =
                            ImmersivePoster.primePendingDetailArtwork(a, item);
                    TvDetailHost.openCurated(
                            a,
                            item,
                            art != null ? art.backdropUrl : null,
                            art != null ? art.logoUrl : null);
                });
    }

    private void renderCuratedSection(final TvCuratedHome.Catalog catalog) {
        curatedRenderer.renderCuratedSection(catalog);
    }

    private void completeColdMovieShelf() {
        curatedRenderer.completeColdMovieShelf();
    }

    static List<WatchHistory.Entry> selectCuratedRecentHistory(
            List<WatchHistory.Entry> all, boolean privateMode) {
        return HomeCuratedRenderer.selectCuratedRecentHistory(all, privateMode);
    }

    static List<WatchHistory.Entry> selectCuratedRecentHistory(
            List<WatchHistory.Entry> all, boolean privateMode, int maxCount) {
        return HomeCuratedRenderer.selectCuratedRecentHistory(all, privateMode, maxCount);
    }

    static String buildCuratedHistorySignature(List<WatchHistory.Entry> entries) {
        return HomeCuratedRenderer.buildCuratedHistorySignature(entries);
    }

    private void renderCuratedFirstShelfRow(List<Cms.Video> hotDramas) {
        curatedRenderer.renderCuratedFirstShelfRow(hotDramas);
    }

    static boolean shouldAllowCardAmbientFollow(
            boolean fullBleedTvHero, int scrollY, int stageHeightPx) {
        return HomeCuratedRenderer.shouldAllowCardAmbientFollow(
                fullBleedTvHero, scrollY, stageHeightPx);
    }

    private void syncBackdropScrollState(int scrollY) {
        curatedRenderer.syncBackdropScrollState(scrollY);
    }

    private void maybeFollowCardAmbient(ImageView art) {
        curatedRenderer.maybeFollowCardAmbient(art);
    }

    private void cancelHeroPreview() {
        curatedRenderer.cancelHeroPreview();
    }

    void scheduleHeroPreview(final Cms.Video item, final String eyebrowLabel) {
        curatedRenderer.scheduleHeroPreview(item, eyebrowLabel);
    }

    private void scheduleHeroPreview(
            final View anchorView,
            final Cms.Video item,
            final String eyebrowLabel,
            final boolean requireTopLibraryScrollZone) {
        curatedRenderer.scheduleHeroPreview(
                anchorView, item, eyebrowLabel, requireTopLibraryScrollZone);
    }

    static long curatedCatalogRefreshDelayMs(boolean live, boolean stale) {
        return HomeCuratedRenderer.curatedCatalogRefreshDelayMs(live, stale);
    }

    static boolean carouselHandlesKey(int key, int count, int index, boolean leftDock) {
        return HomeCuratedRenderer.carouselHandlesKey(key, count, index, leftDock);
    }

    void historySection() {
        if (a.isTvDevice() || historyHost == null) return;
        historyHost.removeAllViews();
        historyCards.clear();
        allHistory = null;
        List<WatchHistory.Entry> entries = a.watchHistory();
        if (entries.isEmpty()) return;
        boolean compactStack = a.useBottomDock();
        LinearLayout section = a.vertical();
        section.setTag("home-history-section");
        section.setGravity(Gravity.TOP);
        section.setClipChildren(false);
        section.setClipToPadding(false);
        historyHost.addView(section, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout heading = a.row();
        heading.setClipChildren(false);
        heading.setClipToPadding(false);
        TextView historyTitle = a.text(a.isTvDevice() ? "继续观看" : "历史记录", 17, MainActivity.WHITE);
        historyTitle.setTag("home-history-title");
        historyTitle.setTypeface(null, Typeface.BOLD);
        heading.addView(historyTitle, new LinearLayout.LayoutParams(0, -2, 1));
        allHistory =
                pill(
                        "全部历史  ›",
                        "home-history-all",
                        () -> a.open(new MainActivity.Screen(a::historyPage), true));
        heading.addView(
                allHistory, new LinearLayout.LayoutParams(-2, a.dp(Math.round(30 * navScale))));
        section.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        a.gap(section, a.isTvDevice() ? 10 : 6);
        LinearLayout recent = compactStack ? a.vertical() : a.row();
        if (!compactStack) recent.setWeightSum(4);
        recent.setTag("home-history-list");
        recent.setClipChildren(false);
        recent.setClipToPadding(false);
        section.addView(recent, new LinearLayout.LayoutParams(-1, -2));
        int count = Math.min(4, entries.size());
        for (int i = 0; i < count; i++) {
            LinearLayout.LayoutParams cell =
                    compactStack
                            ? new LinearLayout.LayoutParams(-1, a.dp(72))
                            : new LinearLayout.LayoutParams(0, a.dp(72), 1);
            boolean last = i == count - 1;
            cell.rightMargin = a.dp(compactStack ? 0 : (last ? (4 - count) * 12 : 12));
            cell.bottomMargin = a.dp(compactStack && !last ? 10 : 0);
            final WatchHistory.Entry e = entries.get(i);
            LinearLayout card = a.row();
            card.setPadding(a.dp(10), a.dp(7), a.dp(14), a.dp(7));
            int cardResting = a.isTvDevice() ? 0xa4191f2b : 0xff222228;
            card.setBackground(a.bg(cardResting, a.isTvDevice() ? 16 : 14));
            ImageView image = new AmbientPoster();
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackground(a.bg(0xff303038, 8));
            image.setClipToOutline(true);
            LinearLayout.LayoutParams art = new LinearLayout.LayoutParams(a.dp(42), a.dp(60));
            art.rightMargin = a.dp(12);
            card.addView(image, art);
            a.poster(e.poster, image);
            LinearLayout info = a.vertical();
            info.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(info, new LinearLayout.LayoutParams(0, -1, 1));
            TextView name = a.text(e.title, 14.5f, MainActivity.WHITE);
            name.setTypeface(null, Typeface.BOLD);
            single(name);
            info.addView(name);
            a.gap(info, 5);
            TextView detail = a.text(a.historyLabel(e), 11.5f, MainActivity.MUTED);
            single(detail);
            info.addView(detail);
            a.gap(info, 8);
            FrameLayout track = new FrameLayout(a);
            track.setBackground(a.bg(0x38ffffff, 2));
            track.setClipToOutline(true);
            info.addView(track, new LinearLayout.LayoutParams(-1, a.dp(3)));
            View progress = new View(a);
            progress.setBackgroundColor(0xff0a84ff);
            float fraction =
                    e.duration > 0 ? Math.max(0, Math.min(1, e.position / (float) e.duration)) : 0;
            track.addView(progress, new FrameLayout.LayoutParams(0, -1));
            track.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, or, ob) -> {
                        android.view.ViewGroup.LayoutParams p = progress.getLayoutParams();
                        int w = Math.round((r - l) * fraction);
                        if (p.width != w) {
                            p.width = w;
                            progress.setLayoutParams(p);
                        }
                    });
            focusable(card, "home-history:" + i);
            outline(card, false, a.isTvDevice() ? 16 : 14, cardResting);
            card.setContentDescription(e.title + "，" + a.historyLabel(e));
            card.setOnClickListener(v -> a.resumeHistory(e));
            card.setOnFocusChangeListener(
                    (v, f) -> {
                        outline(card, f, a.isTvDevice() ? 16 : 14, cardResting);
                        if (f) maybeFollowCardAmbient(image);
                        if (f && !a.reduced && a.config != null) {
                            v.postDelayed(
                                    () -> {
                                        if (v.hasFocus() && active() && a.config != null) {
                                            for (Cms.Site s : a.config.sites) {
                                                if (s.key.equals(e.site)) {
                                                    Cms.Video listing = new Cms.Video();
                                                    listing.id = e.id;
                                                    listing.title = e.title;
                                                    listing.poster = e.poster;
                                                    SourceController.prefetchDetail(a, s, listing);
                                                    break;
                                                }
                                            }
                                        }
                                    },
                                    500);
                        }
                    });
            if (i == 0
                    && ambient != null
                    && (ambient.wanted == null || !ambient.wanted.isAttachedToWindow()))
                maybeFollowCardAmbient(image);
            recent.addView(card, cell);
            historyCards.add(card);
        }
        a.gap(historyHost, a.isTvDevice() ? 22 : 4);
    }

    void renderSnapshot() {
        renderSnapshot(true);
    }

    private void renderSnapshot(boolean allowSourceRequest) {
        if (site != null && a.loadingGuard.releaseIfSiteMatches(site.key, ticket)) {
            a.prefs.edit().putString(Prefs.LOADING_SITE, "").apply();
        }
        state.snapshot = snapshot;
        boolean first = !state.initialized;
        if (first) {
            state.initialized = true;
            if (SourceController.isConfigOrNetdiskSite(site) && !snapshot.skip.isEmpty()) {
                state.category = snapshot.skip;
                if (!snapshot.videos.isEmpty()) {
                    Cms.Listing initial = new Cms.Listing();
                    initial.videos.addAll(snapshot.videos);
                    initial.pageCount = snapshot.pages;
                    state.categoryCache.put(snapshot.skip, initial);
                }
            } else {
                state.category = "";
            }
        }
        buildTabs();
        boolean switchAnchorActive =
                pendingSwitchAnchor != null
                        && pendingSwitchAnchor.canApplyFocus(
                                ticket,
                                sourceSwitchSerial,
                                site == null ? "" : site.key,
                                hasModalDialogOpen());
        if (switchAnchorActive) {
            if (a.current != null) a.current.focus = "source-switcher";
        } else if (first && a.current != null && a.current.focus == null) {
            View initial = firstVisibleCuratedFocusTarget();
            if (initial == null) {
                initial = !historyCards.isEmpty() ? historyCards.get(0) : selectedTab();
            }
            if (initial != null && initial.getTag() != null) {
                a.current.focus = String.valueOf(initial.getTag());
                restoreFocus();
            }
        }
        if (state.ready) {
            drawGrid(false);
            if (switchAnchorActive) {
                alignSwitchAnchorIfActive(!snapshot.recommendationsPending);
            } else {
                restoreFocus();
            }
        } else if (!allowSourceRequest && !canRenderCachedCategory(state, snapshot)) {
            status.setVisibility(View.GONE);
            offerSourceLibrary();
        } else {
            choose(state.category, false);
            if (switchAnchorActive) {
                alignSwitchAnchorIfActive(
                        snapshot != null && !snapshot.recommendationsPending && state.ready);
            }
        }
    }

    static boolean canRenderCachedCategory(State state, Snapshot snapshot) {
        return state.category.isEmpty()
                ? !snapshot.recommendationsPending
                : state.selectedFilters.isEmpty()
                        && state.categoryCache.containsKey(state.category);
    }

    void reloadCurrentCategory() {
        if (!active() || site == null) return;
        a.homeData.remove(site.key);
        state.categoryCache.clear();
        if (state.category.isEmpty() && snapshot != null && !snapshot.skip.isEmpty()) {
            state.category = snapshot.skip;
        }
        if (state.category.isEmpty()) {
            a.refresh();
            return;
        }
        state.ready = false;
        busy = false;
        choose(state.category, false);
    }

    void buildTabs() {
        buildingTabs = true;
        filters.removeAllViews();
        filters.lines.clear();
        tabs.clear();
        tabIds.clear();
        boolean configSite = SourceController.isConfigOrNetdiskSite(site);
        boolean tv = a.isTvDevice();
        int tabIdx = 0;
        if (!configSite || snapshot.skip.isEmpty()) {
            addTab("推荐", "", tabIdx++);
        }
        int visible =
                tv
                        ? Math.min(128, snapshot.categories.size())
                        : configSite
                                ? Math.min(16, snapshot.categories.size())
                                : Math.min(4, snapshot.categories.size());
        for (int i = 0; i < visible; i++) {
            Cms.Category c = snapshot.categories.get(i);
            addTab(c.name, c.id, tabIdx++);
        }
        if (snapshot.categories.size() > visible) {
            TextView extra =
                    pill(
                            "更多分类  ⌄",
                            "home-category-more",
                            () -> {
                                String[] names = new String[snapshot.categories.size()];
                                int selected = -1;
                                for (int i = 0; i < names.length; i++) {
                                    Cms.Category c = snapshot.categories.get(i);
                                    names[i] = c.name;
                                    if (c.id.equals(state.category)) selected = i;
                                }
                                new AppDialog.Builder(a)
                                        .setTitle("选择分类")
                                        .wrapChoices()
                                        .setSingleChoiceItems(
                                                names,
                                                selected,
                                                (d, n) ->
                                                        choose(snapshot.categories.get(n).id, true))
                                        .setNegativeButton("关闭", null)
                                        .show();
                            });
            extra.setOnFocusChangeListener((v, f) -> updateTabs());
            addTabView(extra);
        }
        if (!tv && !configSite) {
            addTabView(pill("筛选", "home-filters", this::showFilters));
        }
        updateTabs();
        wireNavigation();
        buildingTabs = false;
    }

    List<VideoFilters.Definition> filterDefinitions() {
        String category = state.category;
        if (category.isEmpty() && !snapshot.categories.isEmpty())
            category = snapshot.categories.get(0).id;
        Cms.Listing cachedCat = state.categoryCache.get(category);
        List<Cms.Video> pool =
                cachedCat != null && !cachedCat.videos.isEmpty()
                        ? cachedCat.videos
                        : (state.selectedFilters.isEmpty() && !state.videos.isEmpty()
                                ? state.videos
                                : snapshot.videos);
        List<VideoFilters.Definition> definitions =
                VideoFilters.definitions(snapshot.filterSchema, category, pool);
        if (site.supported())
            for (VideoFilters.Definition def : definitions) {
                if (!VideoFilters.allowedKey(def.key)) def.remote = false;
            }
        return definitions;
    }

    void styleFilterToggle(boolean focused) {
        if (filterToggle == null) return;
        boolean hasActive = state != null && !state.selectedFilters.isEmpty();
        int idleFill = hasActive ? 0xaa2563eb : 0x66344352;
        int focusFill = hasActive ? 0xff3b82f6 : 0xff344452;
        FocusMotion.style(
                a,
                filterToggle,
                focused,
                idleFill,
                focusFill,
                17,
                hasActive ? Color.WHITE : 0xffd7e2ed,
                Color.WHITE,
                true,
                1.02f);
    }

    void updateFilterToggle() {
        if (filterToggle == null || state == null) return;
        boolean show = !SourceController.isConfigOrNetdiskSite(site);
        filterToggle.setVisibility(show ? View.VISIBLE : View.GONE);
        if (!show) return;
        String base =
                state.selectedFilters.isEmpty() ? "筛选" : "筛选 · " + state.selectedFilters.size();
        filterToggle.setText(base);
        filterToggle.setContentDescription(
                base + "，按确认键" + (state.filtersExpanded ? "收起筛选" : "展开筛选"));
        styleFilterToggle(filterToggle.hasFocus());
    }

    static boolean isCategoryReturnEligible(
            String focusTag, boolean inCategory, boolean scrolledOrPastFirstRow) {
        if (!inCategory || !scrolledOrPastFirstRow || focusTag == null) return false;
        return focusTag.startsWith("home-video:")
                || "home-load-more".equals(focusTag)
                || "home-earlier".equals(focusTag);
    }

    boolean returnLibraryToCategories() {
        if (!active() || a.root == null || a.scroll == null) return false;
        View focus = a.getCurrentFocus();
        String tag = focus == null ? "" : String.valueOf(focus.getTag());
        if (!tag.startsWith("home-video:")
                && !"home-load-more".equals(tag)
                && !"home-earlier".equals(tag)) return false;
        View category = selectedTab();
        if (category == null || !category.isShown() || !category.requestFocus()) return false;
        if (a.current != null && category.getTag() != null)
            a.current.focus = String.valueOf(category.getTag());
        category.requestRectangleOnScreen(
                new android.graphics.Rect(0, 0, category.getWidth(), category.getHeight()), true);
        return true;
    }

    boolean canReturnToCategoriesOnUp() {
        if (!active() || !a.isTvDevice() || state == null || state.category.isEmpty()) {
            return false;
        }
        View focus = a.getCurrentFocus();
        if (focus == null || focus.getTag() == null) return false;
        String tag = String.valueOf(focus.getTag());
        boolean scrolled = a.scroll != null && a.scroll.getScrollY() > 0;
        boolean pastFirstRow = false;
        if (tag.startsWith("home-video:")) {
            try {
                int idx = Integer.parseInt(tag.substring("home-video:".length()));
                pastFirstRow = idx >= Math.max(1, COLUMNS);
            } catch (NumberFormatException ignored) {
            }
        } else if ("home-load-more".equals(tag)) {
            pastFirstRow = true;
        }
        return isCategoryReturnEligible(tag, true, scrolled || pastFirstRow);
    }

    void showFilters() {
        if (snapshot == null || SourceController.isConfigOrNetdiskSite(site)) return;
        if (a.isTvDevice()) {
            if (state.category.isEmpty() && !snapshot.categories.isEmpty()) {
                boolean wasApplying = applyingFilters;
                applyingFilters = true;
                try {
                    String firstCat = snapshot.categories.get(0).id;
                    state.category = firstCat;
                    state.filtersExpanded = true;
                    state.ready = false;
                    busy = false;
                    choose(firstCat, false);
                    View target = inlineFilters.firstSelectedChip();
                    if (target != null) target.requestFocus();
                } finally {
                    applyingFilters = wasApplying;
                }
                return;
            }
            if (state.category.isEmpty()) {
                a.toast("当前片源暂无可筛选的分类");
                return;
            }
            boolean wasApplying = applyingFilters;
            applyingFilters = true;
            try {
                state.filtersExpanded = !state.filtersExpanded;
                inlineFilters.render();
                updateTabs();
                wireNavigation();
                if (state.filtersExpanded) {
                    View target = inlineFilters.firstSelectedChip();
                    if (target != null) target.requestFocus();
                }
            } finally {
                applyingFilters = wasApplying;
            }
            return;
        }
        VideoFilterDialog.show(a, filterDefinitions(), state.selectedFilters, this::applyFilters);
    }

    void applyFilters() {
        String category = state.category;
        if (category.isEmpty()
                && !state.selectedFilters.isEmpty()
                && !snapshot.categories.isEmpty()) {
            category = snapshot.categories.get(0).id;
        }
        // A new filter starts at page one; detail/back keeps this exact state.
        View currentFocus = a.getCurrentFocus();
        String currentTag = currentFocus == null ? "" : String.valueOf(currentFocus.getTag());
        boolean fromSummaryReset = "home-filter-reset".equals(currentTag) && !state.filtersExpanded;
        String focusTag =
                currentTag.startsWith("home-filter:")
                                || ("home-filter-reset".equals(currentTag) && state.filtersExpanded)
                        ? currentTag
                        : a.isTvDevice()
                                ? (fromSummaryReset
                                        ? "home-video:0"
                                        : String.valueOf(selectedTab().getTag()))
                                : "home-filters";
        applyingFilters = true;
        try {
            if (fromSummaryReset && a.isTvDevice()) {
                selectedTab().requestFocus();
            }
            state.category = category;
            state.ready = false;
            busy = false;
            if (a.current != null) a.current.focus = focusTag;
            choose(category, false);
            if (fromSummaryReset && a.isTvDevice()) {
                View firstCard = a.root.findViewWithTag("home-video:0");
                if (firstCard != null) firstCard.requestFocus();
                else pendingFocus = "home-video:0";
            } else {
                View filter = a.root.findViewWithTag(focusTag);
                if (filter != null) {
                    filter.requestFocus();
                }
            }
        } finally {
            applyingFilters = false;
        }
    }

    void addTab(String label, String id, int index) {
        TextView button =
                pill(
                        label,
                        "home-tab:" + index,
                        () -> {
                            if (pendingTabSwitch != null) {
                                a.ui.removeCallbacks(pendingTabSwitch);
                                pendingTabSwitch = null;
                            }
                            choose(id, true);
                        });
        tabIds.put(button, id);
        button.setOnFocusChangeListener(
                (v, f) -> {
                    styleTab(button);
                    filters.invalidate();
                    if (!f || buildingTabs || applyingFilters || !a.isTvDevice() || !active())
                        return;
                    filters.selection.select(button);
                    scrollCategoryIntoView(button);
                    if (pendingTabSwitch != null) {
                        a.ui.removeCallbacks(pendingTabSwitch);
                        pendingTabSwitch = null;
                    }
                    if (!id.equals(state.category)) {
                        if (a.reduced) {
                            choose(id, true);
                        } else {
                            pendingTabSwitch =
                                    () -> {
                                        pendingTabSwitch = null;
                                        if (button.hasFocus()
                                                && active()
                                                && !id.equals(state.category)) {
                                            choose(id, true);
                                        }
                                    };
                            a.ui.postDelayed(pendingTabSwitch, 110);
                        }
                    }
                });
        addTabView(button);
    }

    void addTabView(TextView button) {
        boolean tv = a.isTvDevice();
        button.setSingleLine(tv);
        button.setMaxLines(tv ? 1 : Integer.MAX_VALUE);
        button.setEllipsize(null);
        button.setMinHeight(a.dp(Math.round(34 * navScale)));
        int padH = a.dp(Math.round(15 * navScale));
        int padV = a.dp(Math.round(8 * navScale));
        button.setPadding(padH, padV, padH, padV);
        filters.addView(button, new android.view.ViewGroup.LayoutParams(-2, -2));
        tabs.add(button);
    }

    void styleTab(TextView b) {
        String id = tabIds.get(b);
        boolean selected = state.category.equals(id);
        styleCategory(b, selected);
        b.setContentDescription(b.getText());
    }

    void styleCategory(TextView b, boolean selected) {
        b.setSelected(selected);
        FocusMotion.style(
                a,
                b,
                false,
                Color.TRANSPARENT,
                Color.TRANSPARENT,
                Math.round(17 * navScale),
                MainActivity.WHITE,
                MainActivity.WHITE,
                false,
                1f);
        b.setBackground(null);
        b.setTextColor(selected ? Color.WHITE : 0xffc8d0df);
        if (selected) {
            filters.selection.select(b);
            scrollCategoryIntoView(b);
        }
    }

    void scrollCategoryIntoView(View tab) {
        if (categoryScroll == null || tab == null) return;
        categoryScroll.post(
                () -> {
                    if (categoryScroll == null || !tab.isAttachedToWindow()) return;
                    View focus = a.getCurrentFocus();
                    if (tabs.contains(focus) ? focus != tab : !tab.isSelected()) return;
                    int vw = categoryScroll.getWidth();
                    if (vw <= 0) return;
                    int maxScroll = Math.max(0, filters.getWidth() - vw);
                    int desired =
                            tab.getWidth() >= vw
                                    ? tab.getLeft()
                                    : tab.getLeft() - (vw - tab.getWidth()) / 2;
                    int targetX = Math.max(0, Math.min(maxScroll, desired));
                    if (a.reduced) categoryScroll.scrollTo(targetX, 0);
                    else categoryScroll.smoothScrollTo(targetX, 0);
                });
    }

    void collapseFiltersForBrowsing() {
        if (!a.isTvDevice()
                || buildingTabs
                || applyingFilters
                || state == null
                || !state.filtersExpanded) return;
        state.filtersExpanded = false;
        if (inlineFilters != null) inlineFilters.render();
        updateTabs();
        wireNavigation();
        a.body.post(
                () -> {
                    if (!active()) return;
                    wireNavigation();
                    View focused = a.getCurrentFocus();
                    if (focused != null && a.scroll instanceof TvScrollView) {
                        ((TvScrollView) a.scroll).reveal(focused);
                    }
                });
    }

    void updateTabs() {
        for (View v : tabs) {
            TextView b = (TextView) v;
            if (tabIds.get(b) != null) styleTab(b);
            else if ("home-filters".equals(b.getTag())) {
                b.setText(
                        (state.selectedFilters.isEmpty()
                                        ? "筛选"
                                        : "筛选 · " + state.selectedFilters.size())
                                + (a.isTvDevice() ? state.filtersExpanded ? "  ⌃" : "  ⌄" : ""));
                b.setContentDescription((state.filtersExpanded ? "收起" : "展开") + "类型、国家地区、年份筛选");
            } else {
                boolean hidden = false;
                String name = "更多分类";
                int visibleLimit =
                        SourceController.isConfigOrNetdiskSite(site)
                                ? Math.min(16, snapshot.categories.size())
                                : 4;
                for (int i = visibleLimit; i < snapshot.categories.size(); i++)
                    if (snapshot.categories.get(i).id.equals(state.category)) {
                        hidden = true;
                        name = snapshot.categories.get(i).name;
                        break;
                    }
                b.setText(name + "  ⌄");
                if (hidden) styleCategory(b, true);
                else {
                    b.setSelected(false);
                    FocusMotion.style(
                            a,
                            b,
                            b.hasFocus(),
                            0xff24242b,
                            0xff36363e,
                            Math.round(17 * navScale),
                            MainActivity.WHITE,
                            MainActivity.WHITE,
                            true,
                            1.02f);
                }
            }
        }
        if (inlineFilters != null) inlineFilters.render();
        updateFilterToggle();
    }

    View selectedTab() {
        for (View v : tabs) if (tabIds.containsKey(v) && v.isSelected()) return v;
        for (View v : tabs) if ("home-category-more".equals(v.getTag()) && v.isSelected()) return v;
        return tabs.isEmpty() ? source : tabs.get(0);
    }

    void choose(String category, boolean user) {
        if (category.equals(state.category) && (state.ready || busy)) return;
        a.cancelPageRequests();
        request++;
        busy = false;
        state.categoryFailed = false;
        boolean categoryChanged = !state.category.equals(category);
        if (categoryChanged) {
            state.selectedFilters.clear();
            state.activeFilterNote = "";
            state.activeFilterLocalFallback = false;
        }
        if (state.selectedFilters.isEmpty()) {
            state.activeFilterNote = "";
            state.activeFilterLocalFallback = false;
        }
        state.category = category;
        if (a.isTvDevice()) {
            if (category.isEmpty()
                    || SourceController.isConfigOrNetdiskSite(site)
                    || categoryChanged) {
                state.filtersExpanded = false;
            }
        }
        state.ready = false;
        state.videos.clear();
        state.windowStart = 0;
        state.page = 1;
        state.pages = 1;
        pendingFocus = null;
        if (pendingTabSwitch != null) {
            a.ui.removeCallbacks(pendingTabSwitch);
            pendingTabSwitch = null;
        }
        cancelGrid();
        if (a.isTvDevice() && a.scroll != null) {
            int contentTop = content.getTop();
            if (content.isAttachedToWindow()) {
                try {
                    Rect rect = new Rect();
                    a.scroll.offsetDescendantRectToMyCoords(content, rect);
                    contentTop = rect.top;
                } catch (IllegalArgumentException ignored) {
                }
            }
            int minNeeded =
                    Math.max(
                            a.dp(420),
                            Math.max(
                                    a.scroll.getHeight() - a.dp(80),
                                    a.scroll.getScrollY()
                                            + a.scroll.getHeight()
                                            - contentTop
                                            + a.dp(24)));
            if (content.getMinimumHeight() < minNeeded) {
                content.setMinimumHeight(minNeeded);
            }
        }
        clearGrid();
        more.setVisibility(View.GONE);
        updateTabs();
        wireNavigation();
        if (user) {
            View tab = selectedTab();
            if (a.current != null) {
                a.current.focus = String.valueOf(tab.getTag());
            }
            if (!tab.hasFocus()) {
                if (a.isTvDevice() && a.scroll instanceof TvScrollView) {
                    ((TvScrollView) a.scroll).suppressNextReveal = true;
                }
                tab.requestFocus();
            }
            if (a.isTvDevice()) {
                scrollCategoryIntoView(tab);
            } else {
                if (a.current != null) a.current.scroll = 0;
                View bar = categoryScroll != null ? categoryScroll : filters;
                bar.requestRectangleOnScreen(
                        new Rect(0, -a.dp(8), bar.getWidth(), bar.getHeight()), false);
            }
        }
        if (category.isEmpty() && snapshot.recommendationsPending) {
            loadHome();
        } else if (category.isEmpty()) {
            state.videos.addAll(
                    VideoFilters.apply(
                            snapshot.videos, filterDefinitions(), state.selectedFilters));
            state.pages = snapshot.skip.isEmpty() ? 1 : snapshot.pages;
            state.ready = true;
            drawGrid(false);
            if (!user) restoreFocus();
        } else if (state.selectedFilters.isEmpty() && state.categoryCache.containsKey(category)) {
            Cms.Listing cached = state.categoryCache.get(category);
            state.videos.addAll(cached.videos);
            state.pages = Math.max(1, cached.pageCount);
            state.ready = true;
            drawGrid(false);
            if (!user) restoreFocus();
        } else loadCategory(true);
    }

    void loadCategory(boolean first) {
        if (busy || snapshot == null) return;
        final Cms.Site reqSite = site;
        if (reqSite == null) return;
        String category = state.category.isEmpty() ? snapshot.skip : state.category;
        if (category.isEmpty()) return;
        busy = true;
        state.categoryFailed = false;
        int token = ++request;
        int page = first ? 1 : state.page + 1;
        List<VideoFilters.Definition> definitions = filterDefinitions();
        Map<String, String> selections = new LinkedHashMap<>(state.selectedFilters);
        final VideoFilters.SubCategoryMatch subMatch =
                VideoFilters.resolveMatchingSubCategory(
                        snapshot.categories, category, definitions, selections);
        final String effectiveCategory = subMatch != null ? subMatch.categoryId : category;
        final String satisfiedDim = subMatch != null ? subMatch.satisfiedDimension : null;
        Map<String, String> remoteFilters =
                VideoFilters.remoteValues(definitions, selections, reqSite.supported());
        if (satisfiedDim != null && !reqSite.supported()) {
            remoteFilters.remove(satisfiedDim);
        } else if (satisfiedDim != null) {
            remoteFilters.remove(satisfiedDim);
        }
        final Cms.Listing unfilteredBaseline = first ? state.categoryCache.get(category) : null;
        status.setVisibility(first ? View.VISIBLE : View.GONE);
        status.setText(selections.isEmpty() ? "正在读取分类…" : "正在按筛选条件加载…");
        more.setVisibility(View.GONE);
        DetailRequest timing = new DetailRequest("MovieCategoryTiming");
        a.submitPage(
                () -> {
                    try {
                        timing.dispatched = android.os.SystemClock.elapsedRealtime();
                        SourceEngine engine = a.engine(reqSite);
                        timing.engineReady = android.os.SystemClock.elapsedRealtime();
                        long[] phases = new long[2];
                        String raw =
                                SourceGate.measured(
                                        phases,
                                        () ->
                                                engine.category(
                                                        effectiveCategory, page, remoteFilters));
                        timing.returned = android.os.SystemClock.elapsedRealtime();
                        timing.gateWaitNanos = phases[0];
                        timing.delegateNanos = phases[1];
                        RequestScope.checkCurrent();
                        Cms.Listing list = Cms.listing(raw);
                        clean(list.videos);
                        int received = list.videos.size();
                        boolean remoteIgnored =
                                !selections.isEmpty()
                                        && !remoteFilters.isEmpty()
                                        && ((first
                                                        && subMatch == null
                                                        && unfilteredBaseline != null
                                                        && VideoFilters.isIdenticalListing(
                                                                unfilteredBaseline.videos,
                                                                list.videos))
                                                || !VideoFilters.looksSourceHonored(
                                                        list.videos, definitions, selections));
                        List<Cms.Video> matching =
                                new ArrayList<>(
                                        remoteIgnored
                                                ? VideoFilters.applyAll(
                                                        list.videos,
                                                        definitions,
                                                        selections,
                                                        satisfiedDim)
                                                : VideoFilters.applyExcluding(
                                                        list.videos,
                                                        definitions,
                                                        selections,
                                                        satisfiedDim));
                        int resolvedPage = page;
                        int resolvedPageCount =
                                received == 0 ? page : Math.max(page, list.pageCount);
                        boolean localScan =
                                !selections.isEmpty()
                                        && (remoteIgnored
                                                || VideoFilters.hasLocalExcluding(
                                                        definitions, selections, satisfiedDim));
                        boolean sawMetadata = VideoFilters.hasAnyFilterableMetadata(list.videos);
                        int scanned = 1;
                        int targetMin = Math.max(COLUMNS, Math.min(12, COLUMNS * 2));
                        while (localScan
                                && matching.size() < targetMin
                                && received > 0
                                && resolvedPage < resolvedPageCount
                                && scanned < 6) {
                            int nextPage = resolvedPage + 1;
                            String extraRaw =
                                    engine.category(effectiveCategory, nextPage, remoteFilters);
                            RequestScope.checkCurrent();
                            Cms.Listing extra = Cms.listing(extraRaw);
                            clean(extra.videos);
                            if (extra.videos.isEmpty()) {
                                resolvedPageCount = resolvedPage;
                                break;
                            }
                            if (!sawMetadata) {
                                sawMetadata = VideoFilters.hasAnyFilterableMetadata(extra.videos);
                            }
                            resolvedPage = nextPage;
                            resolvedPageCount = Math.max(resolvedPage, extra.pageCount);
                            matching.addAll(
                                    remoteIgnored
                                            ? VideoFilters.applyAll(
                                                    extra.videos,
                                                    definitions,
                                                    selections,
                                                    satisfiedDim)
                                            : VideoFilters.applyExcluding(
                                                    extra.videos,
                                                    definitions,
                                                    selections,
                                                    satisfiedDim));
                            scanned++;
                        }
                        final int finalPage = resolvedPage;
                        final int finalPageCount = resolvedPageCount;
                        final boolean finalLocalFallback = localScan;
                        final String filterNote;
                        if (selections.isEmpty()) {
                            filterNote = "";
                        } else if (subMatch != null && !localScan) {
                            filterNote = "已切换至「" + subMatch.categoryName + "」子分类筛选";
                        } else if (remoteIgnored && !sawMetadata && matching.isEmpty()) {
                            filterNote = "当前片源未响应筛选且列表缺少年代/地区信息，建议切换分类或全局搜索";
                        } else if (remoteIgnored) {
                            filterNote = "片源未响应服务端筛选，已按影片资料本地筛选（已扫描至第 " + finalPage + " 页）";
                        } else if (localScan && !sawMetadata && matching.isEmpty()) {
                            filterNote = "当前片源列表未返回类型/地区/年份字段，建议切换分类或使用全局搜索";
                        } else if (localScan) {
                            filterNote =
                                    (subMatch != null
                                                    ? "已按「" + subMatch.categoryName + "」与影片资料筛选"
                                                    : "已按影片资料本地筛选")
                                            + "（已扫描至第 "
                                            + finalPage
                                            + " 页）";
                        } else {
                            filterNote = "已按片源筛选条件加载";
                        }
                        timing.parsed = android.os.SystemClock.elapsedRealtime();
                        a.ui.post(
                                () -> {
                                    if (!active() || token != request || reqSite != site) return;
                                    busy = false;
                                    int previous = state.videos.size();
                                    boolean focusMore = more.hasFocus();
                                    Set<String> ids = new HashSet<>();
                                    for (Cms.Video v : state.videos) ids.add(v.id);
                                    int added = 0;
                                    for (Cms.Video v : matching)
                                        if (ids.add(v.id)) {
                                            state.videos.add(v);
                                            added++;
                                        }
                                    int oldWindow = state.windowStart;
                                    int focusIndex = previous;
                                    if (added > 0 && previous >= windowEnd()) {
                                        state.windowStart =
                                                (previous / windowSize()) * windowSize();
                                    }
                                    boolean changedWindow = oldWindow != state.windowStart;
                                    int changedPageCount =
                                            (!first && added == 0 && selections.isEmpty())
                                                    ? finalPage
                                                    : finalPageCount;
                                    state.page = finalPage;
                                    state.pages = changedPageCount;
                                    state.activeFilterNote = filterNote;
                                    state.activeFilterLocalFallback = finalLocalFallback;
                                    state.ready = true;
                                    if (first && selections.isEmpty() && !state.videos.isEmpty()) {
                                        Cms.Listing cached = new Cms.Listing();
                                        cached.videos.addAll(state.videos);
                                        cached.pageCount = state.pages;
                                        state.categoryCache.put(category, cached);
                                    }
                                    // Keep focus on the button until the first new card exists,
                                    // so focus never falls back to the category tabs at the top.
                                    pendingFocus =
                                            !first && focusMore ? "home-video:" + focusIndex : null;
                                    drawGrid(!first && !changedWindow);
                                    content.postOnAnimation(timing::ready);
                                    if (pendingSwitchAnchor != null
                                            && pendingSwitchAnchor.canApplyFocus(
                                                    ticket,
                                                    sourceSwitchSerial,
                                                    site == null ? "" : site.key,
                                                    hasModalDialogOpen())) {
                                        alignSwitchAnchorIfActive(true);
                                    } else if (first
                                            && a.current != null
                                            && a.current.focus != null
                                            && a.current.focus.startsWith("home-video:")) {
                                        restoreFocus();
                                    }
                                });
                    } catch (Throwable e) {
                        AppLog.w("HomeScreen", "loadCategory failed for " + reqSite.key, e);
                        a.ui.post(
                                () -> {
                                    if (!active() || token != request || reqSite != site) return;
                                    busy = false;
                                    state.categoryFailed = true;
                                    status.setVisibility(View.VISIBLE);
                                    status.setText(a.message(e));
                                    more.setText("重新加载");
                                    more.setVisibility(View.VISIBLE);
                                    wireNavigation();
                                    if (pendingSwitchAnchor != null
                                            && pendingSwitchAnchor.canApplyFocus(
                                                    ticket,
                                                    sourceSwitchSerial,
                                                    site == null ? "" : site.key,
                                                    hasModalDialogOpen())) {
                                        alignSwitchAnchorIfActive(true);
                                    }
                                });
                    }
                });
    }

    static void clean(List<Cms.Video> videos) {
        Set<String> ids = new HashSet<>();
        Iterator<Cms.Video> it = videos.iterator();
        while (it.hasNext()) {
            Cms.Video v = it.next();
            if (v == null || v.id == null || v.id.trim().isEmpty() || !ids.add(v.id)) {
                it.remove();
            }
        }
    }

    void cancelGrid() {
        gridEpoch++;
        if (pendingGrid != null) {
            a.ui.removeCallbacks(pendingGrid);
            content.removeCallbacks(pendingGrid);
        }
        pendingGrid = null;
    }

    void clearGrid() {
        for (int i = 0; i < content.getChildCount(); i++) {
            android.view.ViewGroup row = (android.view.ViewGroup) content.getChildAt(i);
            for (int j = 0; j < row.getChildCount(); j++)
                if (row.getChildAt(j) instanceof android.view.ViewGroup) {
                    android.view.ViewGroup card = (android.view.ViewGroup) row.getChildAt(j);
                    if (card.getChildCount() > 0) card.getChildAt(0).setTag(null);
                }
        }
        content.removeAllViews();
        rows.clear();
    }

    int windowSize() {
        int cap = a != null && a.isTvDevice() ? 120 : MAX_RETAINED_CARDS;
        return Math.max(COLUMNS, (cap / COLUMNS) * COLUMNS);
    }

    int windowEnd() {
        return Math.min(state.videos.size(), state.windowStart + windowSize());
    }

    void showWindow(int start) {
        if (busy || start < 0 || start >= state.videos.size()) return;
        state.windowStart = start;
        pendingFocus = "home-video:" + start;
        if (a.current != null) a.current.focus = pendingFocus;
        drawGrid(false);
        a.smoothHomeScroll(0);
    }

    void drawGrid(boolean append) {
        cancelGrid();
        int existing = state.windowStart;
        for (List<View> row : rows) existing += row.size();
        if (!append) {
            clearGrid();
            existing = state.windowStart;
        }
        updateEarlier();
        if (existing < windowEnd()) a.learnTitles(state.videos.subList(existing, windowEnd()));
        boolean hasFilters = !state.selectedFilters.isEmpty();
        if (!hasFilters) {
            status.setText("这个分类暂无内容，可切换其他分类或使用全局搜索。");
            status.setVisibility(state.videos.isEmpty() ? View.VISIBLE : View.GONE);
        } else if (state.videos.isEmpty()) {
            String note = state.activeFilterNote == null ? "" : state.activeFilterNote.trim();
            status.setText(
                    note.isEmpty()
                            ? "当前已读取的影片没有匹配结果，可继续加载下一页或调整筛选条件。"
                            : note + " · 暂无匹配影片，可点击下方继续筛选或调整条件。");
            status.setVisibility(View.VISIBLE);
        } else {
            String note = state.activeFilterNote == null ? "" : state.activeFilterNote.trim();
            status.setText(
                    note.isEmpty()
                            ? "已筛选出 " + state.videos.size() + " 部影片"
                            : note + " · 已匹配 " + state.videos.size() + " 部影片");
            status.setVisibility(View.VISIBLE);
        }
        // Hiding the focused button would hand focus to the first tab and jump to the top.
        if (pendingFocus == null || !more.hasFocus()) more.setVisibility(View.GONE);
        appendCards(existing, gridEpoch, !append);
    }

    /** Moves focus to the card awaited after "加载更多", once it is laid out. */
    void resolvePendingFocus(boolean finished) {
        if (pendingFocus == null) return;
        View target = a.root.findViewWithTag(pendingFocus);
        if (target == null && finished && !rows.isEmpty()) {
            List<View> last = rows.get(rows.size() - 1);
            target = last.isEmpty() ? null : last.get(0);
        }
        if (target == null) return;
        pendingFocus = null;
        final View card = target;
        if (card.isLaidOut()) card.requestFocus();
        else
            card.addOnLayoutChangeListener(
                    new View.OnLayoutChangeListener() {
                        public void onLayoutChange(
                                View v,
                                int l,
                                int t,
                                int r,
                                int b,
                                int ol,
                                int ot,
                                int or,
                                int ob) {
                            v.removeOnLayoutChangeListener(this);
                            if (active() && v.isAttachedToWindow()) v.requestFocus();
                            if (pendingGrid == null) updateMore();
                        }
                    });
    }

    void updateEarlier() {
        if (state == null) return;
        // Hiding the pressed button before its destination receives focus can select a category.
        if (state.windowStart > 0) earlier.setVisibility(View.VISIBLE);
        else if (!earlier.hasFocus()) earlier.setVisibility(View.GONE);
    }

    /** Keeps "加载更多" hidden during normal browsing (only shown as retry on failure). */
    void updateMore() {
        updateEarlier();
        if (state != null
                && (state.categoryFailed
                        || (!state.ready && "重新加载".equals(String.valueOf(more.getText()))))) {
            if (!"重新加载".equals(String.valueOf(more.getText()))) more.setText("重新加载");
            if (more.getVisibility() != View.VISIBLE) more.setVisibility(View.VISIBLE);
            return;
        }
        if (!more.hasFocus() && more.getVisibility() != View.GONE) {
            more.setVisibility(View.GONE);
        }
    }

    /** Shows an explicit "继续筛选下一页" action when active filtering has more server pages. */
    void updateFilterContinueButton() {
        if (state == null || more == null || state.categoryFailed) return;
        if (state.ready
                && !state.selectedFilters.isEmpty()
                && state.page < state.pages
                && state.videos.size() < Math.max(COLUMNS, Math.min(12, COLUMNS * 2))) {
            more.setText("继续筛选下一页");
            more.setVisibility(View.VISIBLE);
        }
    }

    boolean renderedWindowComplete() {
        int rendered = 0;
        for (List<View> row : rows) rendered += row.size();
        return rendered >= windowEnd() - state.windowStart;
    }

    void maybeAutoLoadMore() {
        if (!active()
                || busy
                || state == null
                || !state.ready
                || state.categoryFailed
                || snapshot == null
                || !renderedWindowComplete()) return;
        if (windowEnd() < state.videos.size()) {
            showWindow(state.windowStart + windowSize());
            return;
        }
        if (state.page < state.pages) {
            loadCategory(false);
        }
    }

    void appendCards(int start, int epoch, boolean restore) {
        pendingGrid = null;
        if (!active() || epoch != gridEpoch) return;
        int end = start;
        boolean tvOffscreenInitial =
                a.isTvDevice() && start == 0 && (a.scroll == null || a.scroll.getScrollY() == 0);
        int batchCount =
                tvOffscreenInitial
                        ? Math.min(COLUMNS, 3)
                        : (start == 0 ? Math.max(COLUMNS * 2, 10) : Math.max(COLUMNS, 5));
        long budgetNs = tvOffscreenInitial ? 4000000L : (start == 0 ? 12000000L : 5000000L);
        long batchStarted = System.nanoTime();
        for (int index = start; index < windowEnd() && index < start + batchCount; index++) {
            int column = index % COLUMNS;
            LinearLayout row;
            List<View> focusRow;
            if (column == 0) {
                row = a.row();
                row.setGravity(Gravity.TOP);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                row.setPadding(0, a.dp(6), 0, a.dp(22));
                content.addView(row);
                focusRow = new ArrayList<>();
                rows.add(focusRow);
                for (int c = 0; c < COLUMNS; c++) {
                    LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, -2, 1);
                    cell.rightMargin = a.dp(c == COLUMNS - 1 ? 0 : 14);
                    row.addView(new View(a), cell);
                }
            } else {
                row = (LinearLayout) content.getChildAt(content.getChildCount() - 1);
                focusRow = rows.get(rows.size() - 1);
            }
            android.view.ViewGroup.LayoutParams size = row.getChildAt(column).getLayoutParams();
            row.removeViewAt(column);
            View card = card(state.videos.get(index), index);
            row.addView(card, column, size);
            focusRow.add(card);
            end = index + 1;
            if (System.nanoTime() - batchStarted >= budgetNs) break;
        }
        if (end < windowEnd()) {
            wireGridRowsFrom(Math.max(0, (start - state.windowStart) / COLUMNS - 1));
            resolvePendingFocus(false);
            final int next = end;
            pendingGrid = () -> appendCards(next, epoch, restore);
            Runnable nextBatch = pendingGrid;
            content.postOnAnimation(
                    () -> {
                        if (active() && epoch == gridEpoch) a.ui.post(nextBatch);
                    });
        } else {
            wireNavigation(Math.max(0, rows.size() - 1));
            resolvePendingFocus(true);
            updateMore();
            updateFilterContinueButton();
            wireGridRowsFrom(Math.max(0, rows.size() - 1));
            if (restore
                    && a.current != null
                    && a.current.focus != null
                    && a.current.focus.startsWith("home-video:")) restoreFocus();
        }
    }

    View card(Cms.Video video, int index) {
        LinearLayout card = a.vertical();
        int cardWPx = a.dp(posterWidth);
        int cardHPx = a.dp(posterWidth * 1.5f);
        if (a.isTvDevice()) TvV17PosterCard.padHomePoster(a, card, cardWPx, cardHPx);
        else card.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        ImageView art = new AmbientPoster();
        if (a.isTvDevice()) TvV17PosterCard.artwork(a, art);
        else {
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setBackground(a.bg(0xff25252d, 10));
            art.setClipToOutline(true);
        }
        boolean showDoubanBadge = !SourceController.isConfigOrNetdiskActionCard(site, video);
        FrameLayout artWrap =
                TvV17PosterCard.wrapArtworkWithDoubanBadge(a, art, video, showDoubanBadge);
        android.view.ViewGroup.LayoutParams artLp = art.getLayoutParams();
        if (artLp != null) {
            artLp.width = cardWPx;
            artLp.height = cardHPx;
            art.setLayoutParams(artLp);
        }
        card.addView(artWrap, new LinearLayout.LayoutParams(cardWPx, cardHPx));
        a.poster(video.poster, art);
        TextView title = a.text(video.title, 13, 0xffc8c8d0);
        single(title);
        title.setPadding(a.dp(2), a.dp(7), a.dp(2), 0);
        card.addView(title, new LinearLayout.LayoutParams(-1, a.dp(27)));
        focusable(card, "home-video:" + index);
        if (a.isTvDevice()) {
            TvV17PosterCard.focus(a, card, title, false);
        } else outline(card, false, 13, Color.TRANSPARENT);
        card.setContentDescription(video.title);
        card.setOnClickListener(
                v ->
                        TvEpisodeFirstPaint.fromClick(
                                () -> {
                                    ImmersivePoster.primePendingDetailArtwork(a, video);
                                    a.openListing(site, video);
                                }));
        final Runnable[] pendingCardPrefetch = new Runnable[1];
        card.setOnFocusChangeListener(
                (v, f) -> {
                    if (pendingCardPrefetch[0] != null) {
                        v.removeCallbacks(pendingCardPrefetch[0]);
                        pendingCardPrefetch[0] = null;
                    }
                    if (a.isTvDevice()) TvV17PosterCard.focus(a, card, title, f);
                    else {
                        outline(card, f, 13, Color.TRANSPARENT);
                        title.setTextColor(f ? Color.WHITE : 0xffc8c8d0);
                    }
                    if (f) {
                        maybeFollowCardAmbient(art);
                        collapseFiltersForBrowsing();
                        boolean isFirstLibRow = !rows.isEmpty() && rows.get(0).contains(v);
                        if (fullBleedTvHero
                                && heroBackdropStageHeightPx > 0
                                && isFirstLibRow
                                && !SourceController.isConfigOrNetdiskActionCard(site, video)) {
                            String libEyebrow =
                                    (site != null
                                                    && site.name != null
                                                    && !site.name.trim().isEmpty())
                                            ? ("片库 · " + site.name.trim())
                                            : "片库";
                            scheduleHeroPreview(v, video, libEyebrow, true);
                        }
                        int localRow = (index - state.windowStart) / Math.max(1, COLUMNS);
                        if (localRow >= Math.max(1, rows.size() - 2)) {
                            maybeAutoLoadMore();
                        }
                        if (!(a.scroll instanceof TvScrollView)) {
                            v.requestRectangleOnScreen(
                                    new Rect(0, -a.dp(8), v.getWidth(), v.getHeight() + a.dp(10)),
                                    false);
                        }
                        if (!a.reduced) {
                            Runnable task =
                                    () -> {
                                        pendingCardPrefetch[0] = null;
                                        if (v.hasFocus() && active() && !navigationBusy) {
                                            SourceController.prefetchDetail(a, site, video);
                                        }
                                    };
                            pendingCardPrefetch[0] = task;
                            v.postDelayed(task, 260);
                        }
                    } else if (heroPreviewAnchorView == v) {
                        cancelHeroPreview();
                    }
                });
        if (index == 0
                && ambient != null
                && (ambient.wanted == null || !ambient.wanted.isAttachedToWindow()))
            maybeFollowCardAmbient(art);
        return card;
    }

    void outline(View view, boolean focused, int radius, int color) {
        FocusMotion.style(
                a,
                view,
                focused,
                color,
                color,
                radius,
                MainActivity.WHITE,
                MainActivity.WHITE,
                true,
                view instanceof TextView ? 1.02f : 1.035f);
    }

    void single(TextView text) {
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
    }

    void focusable(View view, String tag) {
        view.setTag(tag);
        view.setId(View.generateViewId());
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        view.setClickable(true);
        a.pressFeedback(view);
    }

    TextView pill(String label, String tag, Runnable action) {
        TextView b = a.text(label, 12f * navScale, MainActivity.WHITE);
        single(b);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        int padH = a.dp(Math.round(15 * navScale));
        int radius = Math.round(18 * navScale);
        b.setPadding(padH, 0, padH, 0);
        focusable(b, tag);
        b.setOnClickListener(v -> action.run());
        if (a.isTvDevice()) {
            FocusMotion.style(
                    a, b, false, 0x24ffffff, 0xfff5f5f7, radius, 0xffe8eef7, 0xff111318, false, 1f);
            b.setOnFocusChangeListener(
                    (v, f) ->
                            FocusMotion.style(
                                    a,
                                    b,
                                    f,
                                    0x24ffffff,
                                    0xfff5f5f7,
                                    radius,
                                    0xffe8eef7,
                                    0xff111318,
                                    false,
                                    1f));
        } else {
            b.setBackground(a.bg(0xff24242b, radius));
            b.setOnFocusChangeListener((v, f) -> outline(b, f, radius, 0xff24242b));
        }
        return b;
    }

    void horizontal(List<View> line) {
        for (int i = 0; i < line.size(); i++) {
            line.get(i).setNextFocusLeftId(line.get(Math.max(0, i - 1)).getId());
            line.get(i).setNextFocusRightId(line.get(Math.min(line.size() - 1, i + 1)).getId());
        }
    }

    /** A visible target for three-Up and return restoration. */
    View topTarget() {
        String[] tags =
                new String[] {
                    "home-curated-hero-play",
                    "home-curated-history:0",
                    "home-history:0",
                    "home-curated-drama:0",
                    "home-tab:0",
                    "source-switcher"
                };
        for (String tag : tags) {
            View target = a.root.findViewWithTag(tag);
            if (target != null && target.isShown() && target.isFocusable() && target.isEnabled())
                return target;
        }
        return null;
    }

    void wireGridRowsFrom(int firstRow) {
        boolean tvLeftDock = a.homeDock != null && a.homeDock.tvLeft;
        boolean inlineExpanded = inlineFilters != null && inlineFilters.expanded();
        boolean inlineSummary = inlineFilters != null && inlineFilters.summaryShown();
        int lastInlineRow = inlineExpanded ? inlineFilters.rows.size() - 1 : -1;
        for (int r = Math.max(0, firstRow); r < rows.size(); r++) {
            List<View> row = rows.get(r);
            horizontal(row);
            for (int c = 0; c < row.size(); c++) {
                View card = row.get(c);
                card.setNextFocusUpId(
                        r == 0
                                ? (earlier.isShown()
                                        ? earlier.getId()
                                        : inlineExpanded
                                                ? inlineFilters
                                                        .nearest(
                                                                inlineFilters.rows.get(
                                                                        lastInlineRow),
                                                                card)
                                                        .getId()
                                                : inlineSummary
                                                        ? inlineFilters.expandButton.getId()
                                                        : selectedTab().getId())
                                : rows.get(r - 1)
                                        .get(Math.min(c, rows.get(r - 1).size() - 1))
                                        .getId());
                card.setNextFocusDownId(
                        r + 1 < rows.size()
                                ? rows.get(r + 1)
                                        .get(Math.min(c, rows.get(r + 1).size() - 1))
                                        .getId()
                                : more.isShown() ? more.getId() : card.getId());
            }
            if (tvLeftDock && !row.isEmpty()) a.homeDock.leftEdge(row.get(0), false);
        }
        int aboveGridId =
                inlineExpanded
                        ? inlineFilters.rows.get(lastInlineRow).get(0).getId()
                        : inlineSummary
                                ? inlineFilters.expandButton.getId()
                                : selectedTab().getId();
        earlier.setNextFocusUpId(aboveGridId);
        earlier.setNextFocusDownId(rows.isEmpty() ? more.getId() : rows.get(0).get(0).getId());
        more.setNextFocusUpId(
                rows.isEmpty() ? aboveGridId : rows.get(rows.size() - 1).get(0).getId());
    }

    private List<List<View>> activeCuratedShelfRows() {
        List<List<View>> shelfRows = new ArrayList<>(4);
        if (!curatedHistoryCards.isEmpty() || !curatedDramaCards.isEmpty()) {
            List<View> firstRow =
                    new ArrayList<>(curatedHistoryCards.size() + curatedDramaCards.size());
            firstRow.addAll(curatedHistoryCards);
            firstRow.addAll(curatedDramaCards);
            shelfRows.add(firstRow);
        }
        if (!curatedMovieCards.isEmpty()) shelfRows.add(curatedMovieCards);
        if (!curatedAnimeCards.isEmpty()) shelfRows.add(curatedAnimeCards);
        if (!curatedVarietyCards.isEmpty()) shelfRows.add(curatedVarietyCards);
        return shelfRows;
    }

    private View firstVisibleCuratedFocusTarget() {
        if (curatedHeroBtn != null && curatedHeroBtn.isShown()) return curatedHeroBtn;
        if (!curatedHistoryCards.isEmpty()) return curatedHistoryCards.get(0);
        if (!curatedDramaCards.isEmpty()) return curatedDramaCards.get(0);
        if (!curatedMovieCards.isEmpty()) return curatedMovieCards.get(0);
        if (!curatedAnimeCards.isEmpty()) return curatedAnimeCards.get(0);
        if (!curatedVarietyCards.isEmpty()) return curatedVarietyCards.get(0);
        if (!historyCards.isEmpty()) return historyCards.get(0);
        boolean sourceLibraryVisible =
                sourceLibraryHost == null || sourceLibraryHost.getVisibility() == View.VISIBLE;
        if (sourceLibraryVisible) {
            return tabs.isEmpty() ? source : selectedTab();
        }
        return null;
    }

    void wireNavigation() {
        wireNavigation(0);
    }

    void wireNavigation(int firstRow) {
        View nav = a.root.findViewWithTag("nav-home");
        if (nav != null && nav.getId() == View.NO_ID) nav.setId(View.generateViewId());
        boolean tvLeftDock = a.homeDock != null && a.homeDock.tvLeft;
        boolean topDockActive = !tvLeftDock && a.useTopDock() && a.homeDock != null;
        boolean topLabeledDock = topDockActive && a.homeDock.tvTopLabeled;
        int topDockHomeIdx =
                (topDockActive && a.homeDock.items.length > 0)
                        ? Math.max(0, Math.min(a.homeDock.homeIndex, a.homeDock.items.length - 1))
                        : 0;
        int topDockHomeId =
                (topDockActive && a.homeDock.items.length > 0)
                        ? a.homeDock.items[topDockHomeIdx].getId()
                        : View.NO_ID;
        final View.OnKeyListener revealTopBarOnUp =
                topLabeledDock
                        ? (v, keyCode, ev) -> {
                            if (ev.getAction() == android.view.KeyEvent.ACTION_DOWN
                                    && keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP
                                    && a.homeDock != null) {
                                a.homeDock.revealTopBarFromUp();
                                return true;
                            }
                            return false;
                        }
                        : null;
        boolean stackedHistory = !tvLeftDock && a.useBottomDock();
        boolean sourceLibraryVisible =
                sourceLibraryHost == null || sourceLibraryHost.getVisibility() == View.VISIBLE;

        List<List<View>> curatedShelfRows = activeCuratedShelfRows();
        int afterAllCuratedId =
                !historyCards.isEmpty()
                        ? historyCards.get(0).getId()
                        : (sourceLibraryVisible ? source.getId() : View.NO_ID);
        int firstAfterHeroId =
                !curatedShelfRows.isEmpty()
                        ? curatedShelfRows.get(0).get(0).getId()
                        : afterAllCuratedId;

        if (curatedHeroBtn != null) {
            curatedHeroBtn.setNextFocusUpId(
                    topDockHomeId != View.NO_ID ? topDockHomeId : curatedHeroBtn.getId());
            curatedHeroBtn.setNextFocusDownId(
                    firstAfterHeroId != View.NO_ID ? firstAfterHeroId : curatedHeroBtn.getId());
            if (tvLeftDock && curatedHeroIndex <= 0) {
                a.homeDock.leftEdge(curatedHeroBtn, false);
            } else {
                curatedHeroBtn.setNextFocusLeftId(View.NO_ID);
            }
            curatedHeroBtn.setNextFocusRightId(View.NO_ID);
        }
        boolean firstRowExists = !curatedHistoryCards.isEmpty() || !curatedDramaCards.isEmpty();
        for (int s = 0; s < curatedShelfRows.size(); s++) {
            List<View> shelfRow = curatedShelfRows.get(s);
            horizontal(shelfRow);
            boolean hasUpperShelf = s > 0;
            boolean hasLowerShelf =
                    s + 1 < curatedShelfRows.size()
                            || (s == 0 && firstRowExists && pendingColdMovieShelf != null);
            boolean isTopContentRow = s == 0 && curatedHeroBtn == null;
            for (int i = 0; i < shelfRow.size(); i++) {
                View c = shelfRow.get(i);
                c.setNextFocusUpId(
                        hasUpperShelf
                                ? View.NO_ID
                                : curatedHeroBtn != null
                                        ? curatedHeroBtn.getId()
                                        : (topDockActive
                                                ? a.homeDock
                                                        .items[
                                                        Math.min(i, a.homeDock.items.length - 1)]
                                                        .getId()
                                                : c.getId()));
                c.setOnKeyListener(isTopContentRow ? revealTopBarOnUp : null);
                // Each shelf scrolls independently. The key handler resolves UP/DOWN at key time.
                c.setNextFocusDownId(
                        hasLowerShelf
                                ? View.NO_ID
                                : (afterAllCuratedId != View.NO_ID
                                        ? afterAllCuratedId
                                        : c.getId()));
            }
            if (tvLeftDock && !shelfRow.isEmpty()) {
                a.homeDock.leftEdge(shelfRow.get(0), false);
            }
        }

        int aboveHistoryId =
                !curatedShelfRows.isEmpty()
                        ? curatedShelfRows.get(curatedShelfRows.size() - 1).get(0).getId()
                        : (curatedHeroBtn != null ? curatedHeroBtn.getId() : View.NO_ID);

        horizontal(historyCards);
        for (int i = 0; i < historyCards.size(); i++) {
            View card = historyCards.get(i);
            card.setNextFocusUpId(
                    stackedHistory
                            ? (i == 0 ? allHistory : historyCards.get(i - 1)).getId()
                            : aboveHistoryId != View.NO_ID
                                    ? aboveHistoryId
                                    : topDockActive
                                            ? a.homeDock
                                                    .items[Math.min(i, a.homeDock.items.length - 1)]
                                                    .getId()
                                            : card.getId());
            card.setOnKeyListener(
                    aboveHistoryId == View.NO_ID && (!stackedHistory || i == 0)
                            ? revealTopBarOnUp
                            : null);
            card.setNextFocusDownId(
                    stackedHistory && i + 1 < historyCards.size()
                            ? historyCards.get(i + 1).getId()
                            : source.getId());
            if (stackedHistory) {
                card.setNextFocusLeftId(card.getId());
                card.setNextFocusRightId(card.getId());
            }
        }
        if (!historyCards.isEmpty()) {
            View lastHistory = historyCards.get(historyCards.size() - 1);
            if (!stackedHistory) lastHistory.setNextFocusRightId(allHistory.getId());
            allHistory.setNextFocusLeftId(
                    stackedHistory ? allHistory.getId() : lastHistory.getId());
            allHistory.setNextFocusDownId(
                    stackedHistory ? historyCards.get(0).getId() : source.getId());
            if (aboveHistoryId != View.NO_ID) {
                allHistory.setNextFocusUpId(aboveHistoryId);
                allHistory.setOnKeyListener(null);
            } else if (topDockActive) {
                allHistory.setNextFocusUpId(a.homeDock.items[a.homeDock.items.length - 1].getId());
                allHistory.setOnKeyListener(revealTopBarOnUp);
            }
        }
        int sourceUpId =
                historyCards.isEmpty()
                        ? (aboveHistoryId != View.NO_ID
                                ? aboveHistoryId
                                : (topDockHomeId != View.NO_ID ? topDockHomeId : source.getId()))
                        : historyCards.get(stackedHistory ? historyCards.size() - 1 : 0).getId();
        source.setNextFocusUpId(sourceUpId);
        source.setOnKeyListener(
                historyCards.isEmpty() && aboveHistoryId == View.NO_ID ? revealTopBarOnUp : null);
        source.setNextFocusDownId(selectedTab().getId());
        boolean filterToggleShown = filterToggle != null && filterToggle.isShown();
        if (filterToggleShown) {
            source.setNextFocusRightId(filterToggle.getId());
            filterToggle.setNextFocusLeftId(source.getId());
            filterToggle.setNextFocusRightId(filterToggle.getId());
            filterToggle.setNextFocusUpId(sourceUpId);
            filterToggle.setOnKeyListener(
                    historyCards.isEmpty() && aboveHistoryId == View.NO_ID
                            ? revealTopBarOnUp
                            : null);
        } else {
            source.setNextFocusRightId(source.getId());
        }
        if (libraryAction != null && libraryAction.getVisibility() == View.VISIBLE) {
            View previous = filterToggleShown ? filterToggle : source;
            previous.setNextFocusRightId(libraryAction.getId());
            libraryAction.setNextFocusLeftId(previous.getId());
            libraryAction.setNextFocusRightId(libraryAction.getId());
            libraryAction.setNextFocusUpId(sourceUpId);
            libraryAction.setNextFocusDownId(
                    tabs.isEmpty() ? libraryAction.getId() : selectedTab().getId());
            if (tabs.isEmpty()) source.setNextFocusDownId(libraryAction.getId());
        }
        int contentDownId =
                earlier.isShown()
                        ? earlier.getId()
                        : rows.isEmpty()
                                ? (more.isShown() ? more.getId() : -1)
                                : rows.get(0).get(0).getId();
        boolean inlineExpanded = inlineFilters != null && inlineFilters.expanded();
        boolean inlineSummary = inlineFilters != null && inlineFilters.summaryShown();
        View firstFilterChip = inlineExpanded ? inlineFilters.entryChip(0) : null;
        if (filterToggleShown) {
            filterToggle.setNextFocusDownId(
                    firstFilterChip != null ? firstFilterChip.getId() : selectedTab().getId());
        }
        for (int r = 0; r < filters.lines.size(); r++) {
            List<View> line = filters.lines.get(r);
            horizontal(line);
            if (!line.isEmpty() && r + 1 < filters.lines.size()) {
                List<View> nextLine = filters.lines.get(r + 1);
                if (!nextLine.isEmpty()) {
                    line.get(line.size() - 1).setNextFocusRightId(nextLine.get(0).getId());
                }
            }
            if (!line.isEmpty() && r > 0) {
                List<View> prevLine = filters.lines.get(r - 1);
                if (!prevLine.isEmpty()) {
                    line.get(0).setNextFocusLeftId(prevLine.get(prevLine.size() - 1).getId());
                }
            }
            for (View tab : line) {
                tab.setNextFocusUpId(
                        r == 0
                                ? source.getId()
                                : filters.nearest(filters.lines.get(r - 1), tab).getId());
                int downId =
                        firstFilterChip != null
                                ? firstFilterChip.getId()
                                : inlineSummary
                                        ? inlineFilters.expandButton.getId()
                                        : contentDownId != -1 ? contentDownId : tab.getId();
                if (r + 1 < filters.lines.size()) {
                    View below = filters.nearest(filters.lines.get(r + 1), tab);
                    boolean overlaps =
                            below != null
                                    && below.getRight() > tab.getLeft()
                                    && below.getLeft() < tab.getRight();
                    if (overlaps) {
                        downId = below.getId();
                    }
                }
                tab.setNextFocusDownId(downId);
            }
        }
        if (inlineExpanded) {
            for (int r = 0; r < inlineFilters.rows.size(); r++) {
                List<View> line = inlineFilters.rows.get(r);
                horizontal(line);
                for (View option : line) {
                    View filterButton = filters.findViewWithTag("home-filters");
                    option.setNextFocusUpId(
                            r == 0
                                    ? (filterButton == null ? selectedTab() : filterButton).getId()
                                    : inlineFilters
                                            .nearest(inlineFilters.rows.get(r - 1), option)
                                            .getId());
                    option.setNextFocusDownId(
                            r + 1 < inlineFilters.rows.size()
                                    ? inlineFilters
                                            .nearest(inlineFilters.rows.get(r + 1), option)
                                            .getId()
                                    : !rows.isEmpty() && !earlier.isShown()
                                            ? inlineFilters.nearest(rows.get(0), option).getId()
                                            : contentDownId == -1 ? option.getId() : contentDownId);
                }
            }
        } else if (inlineSummary) {
            List<View> actions =
                    Arrays.asList(inlineFilters.expandButton, inlineFilters.resetButton);
            horizontal(actions);
            int summaryUpId = selectedTab().getId();
            inlineFilters.expandButton.setNextFocusUpId(summaryUpId);
            inlineFilters.expandButton.setNextFocusDownId(
                    contentDownId != -1 ? contentDownId : inlineFilters.expandButton.getId());
            inlineFilters.resetButton.setNextFocusUpId(summaryUpId);
            inlineFilters.resetButton.setNextFocusDownId(
                    contentDownId != -1 ? contentDownId : inlineFilters.resetButton.getId());
        }
        int lastInlineRow = inlineExpanded ? inlineFilters.rows.size() - 1 : -1;
        for (int r = Math.max(0, firstRow); r < rows.size(); r++) {
            List<View> row = rows.get(r);
            horizontal(row);
            for (int c = 0; c < row.size(); c++) {
                View card = row.get(c);
                card.setNextFocusUpId(
                        r == 0
                                ? (earlier.isShown()
                                        ? earlier.getId()
                                        : inlineExpanded
                                                ? inlineFilters
                                                        .nearest(
                                                                inlineFilters.rows.get(
                                                                        lastInlineRow),
                                                                card)
                                                        .getId()
                                                : inlineSummary
                                                        ? inlineFilters.expandButton.getId()
                                                        : selectedTab().getId())
                                : rows.get(r - 1)
                                        .get(Math.min(c, rows.get(r - 1).size() - 1))
                                        .getId());
                card.setNextFocusDownId(
                        r + 1 < rows.size()
                                ? rows.get(r + 1)
                                        .get(Math.min(c, rows.get(r + 1).size() - 1))
                                        .getId()
                                : more.isShown() ? more.getId() : card.getId());
            }
        }
        if (tvLeftDock) {
            a.homeDock.leftEdge(source, false);
            if (!historyCards.isEmpty()) a.homeDock.leftEdge(historyCards.get(0), false);
            for (List<View> line : filters.lines)
                if (!line.isEmpty()) a.homeDock.leftEdge(line.get(0), false);
            if (inlineExpanded) {
                for (List<View> line : inlineFilters.rows)
                    if (!line.isEmpty()) a.homeDock.leftEdge(line.get(0), false);
            } else if (inlineSummary) a.homeDock.leftEdge(inlineFilters.expandButton, false);
            for (List<View> row : rows) if (!row.isEmpty()) a.homeDock.leftEdge(row.get(0), false);
            a.homeDock.leftEdge(earlier, false);
            a.homeDock.leftEdge(more, false);
        }
        int aboveGridId =
                inlineExpanded
                        ? inlineFilters.rows.get(lastInlineRow).get(0).getId()
                        : inlineSummary
                                ? inlineFilters.expandButton.getId()
                                : selectedTab().getId();
        earlier.setNextFocusUpId(aboveGridId);
        earlier.setNextFocusDownId(rows.isEmpty() ? more.getId() : rows.get(0).get(0).getId());
        more.setNextFocusUpId(
                rows.isEmpty() ? aboveGridId : rows.get(rows.size() - 1).get(0).getId());
    }

    static class CuratedShelfViewport extends android.widget.HorizontalScrollView {
        Runnable holdPosition, pendingCards;

        void completePendingCards() {
            Runnable fill = pendingCards;
            pendingCards = null;
            if (fill != null) fill.run();
        }

        CuratedShelfViewport(MainActivity activity) {
            super(activity);
        }
    }

    private static CuratedShelfViewport shelfViewport(View card) {
        android.view.ViewParent parent = card.getParent();
        while (parent instanceof View) {
            if (parent instanceof CuratedShelfViewport) return (CuratedShelfViewport) parent;
            parent = parent.getParent();
        }
        return null; // The short history strip is fixed beside the drama shelf.
    }

    // Pure horizontal geometry. The destination row can be vertically below the screen;
    // intersecting with its actual horizontal viewport keeps offscreen posters out of the search.
    static final class ShelfColumn<T> {
        final int left, right;
        T target;
        private int bestDistance = Integer.MAX_VALUE, bestOverlap = -1;
        private boolean bestReadable;

        ShelfColumn(int left, int right, int clipLeft, int clipRight) {
            this.left = Math.max(clipLeft, Math.min(clipRight, left));
            this.right = Math.max(clipLeft, Math.min(clipRight, right));
        }

        void consider(T candidate, int left, int right, int clipLeft, int clipRight) {
            int visibleLeft = Math.max(left, clipLeft);
            int visibleRight = Math.min(right, clipRight);
            if (visibleLeft >= visibleRight) return;
            boolean readable = (visibleRight - visibleLeft) * 2 >= right - left;
            int distance = Math.abs((this.left + this.right) - (visibleLeft + visibleRight));
            int overlap =
                    Math.max(
                            0,
                            Math.min(this.right, visibleRight) - Math.max(this.left, visibleLeft));
            boolean nearer =
                    distance < bestDistance || (distance == bestDistance && overlap > bestOverlap);
            if (target == null
                    || (readable && !bestReadable)
                    || (readable == bestReadable && nearer)) {
                target = candidate;
                bestReadable = readable;
                bestDistance = distance;
                bestOverlap = overlap;
            }
        }
    }

    private void considerShelf(
            List<View> cards,
            ShelfColumn<View> column,
            int viewportLeft,
            int viewportRight,
            int[] xy) {
        if (cards.isEmpty()) return;
        CuratedShelfViewport viewport = shelfViewport(cards.get(0));
        if (viewport != null) {
            viewport.getLocationOnScreen(xy);
            viewportLeft = Math.max(viewportLeft, xy[0]);
            viewportRight = Math.min(viewportRight, xy[0] + viewport.getWidth());
        }
        for (View card : cards) {
            if (card.getWidth() == 0 || !card.isShown() || !card.isEnabled() || !card.isFocusable())
                continue;
            card.getLocationOnScreen(xy);
            column.consider(card, xy[0], xy[0] + card.getWidth(), viewportLeft, viewportRight);
        }
    }

    private boolean moveBetweenShelves(View focus, int key) {
        if (key != android.view.KeyEvent.KEYCODE_DPAD_DOWN
                && key != android.view.KeyEvent.KEYCODE_DPAD_UP) return false;
        final int sequence = ++shelfKeySequence;
        boolean down = key == android.view.KeyEvent.KEYCODE_DPAD_DOWN;
        if (down && (curatedHistoryCards.contains(focus) || curatedDramaCards.contains(focus))) {
            completeColdMovieShelf();
        }
        List<List<View>> shelfRows = activeCuratedShelfRows();
        int currentIdx = -1;
        for (int i = 0; i < shelfRows.size(); i++) {
            if (shelfRows.get(i).contains(focus)) {
                currentIdx = i;
                break;
            }
        }
        if (currentIdx < 0) return false;
        int targetIdx = down ? (currentIdx + 1) : (currentIdx - 1);
        if (targetIdx < 0 || targetIdx >= shelfRows.size()) return false;

        final List<View> targetRow = shelfRows.get(targetIdx);
        if (targetRow.isEmpty()) return false;
        final boolean targetIsSplitFirstRow =
                targetIdx == 0 && !curatedHistoryCards.isEmpty() && !curatedDramaCards.isEmpty();
        View first = targetRow.get(0);
        if (first.getWidth() == 0) {
            // A fast DOWN can create the deferred movie shelf before its first layout.
            // Wait for real positions, and discard the move after a new key, rebuild or departure.
            android.view.ViewTreeObserver tree = first.getViewTreeObserver();
            tree.addOnPreDrawListener(
                    new android.view.ViewTreeObserver.OnPreDrawListener() {
                        @Override
                        public boolean onPreDraw() {
                            android.view.ViewTreeObserver currentTree = first.getViewTreeObserver();
                            if (tree.isAlive()) tree.removeOnPreDrawListener(this);
                            else if (currentTree.isAlive())
                                currentTree.removeOnPreDrawListener(this);
                            if (sequence == shelfKeySequence
                                    && active()
                                    && a.current != null
                                    && a.current.retainedHome == HomeScreen.this
                                    && focus.hasFocus()
                                    && first.isAttachedToWindow()) {
                                focusAdjacentShelfRow(focus, targetRow, targetIsSplitFirstRow);
                            }
                            return true;
                        }
                    });
        } else focusAdjacentShelfRow(focus, targetRow, targetIsSplitFirstRow);
        return true;
    }

    private void focusAdjacentShelfRow(
            View focus, List<View> targetRow, boolean targetIsSplitFirstRow) {
        int[] xy = new int[2];
        a.scroll.getLocationOnScreen(xy);
        int left = xy[0], right = left + a.scroll.getWidth();
        int sourceLeft = left, sourceRight = right;
        CuratedShelfViewport from = shelfViewport(focus);
        if (from != null) {
            from.getLocationOnScreen(xy);
            sourceLeft = Math.max(left, xy[0]);
            sourceRight = Math.min(right, xy[0] + from.getWidth());
        }
        focus.getLocationOnScreen(xy);
        ShelfColumn<View> column =
                new ShelfColumn<>(xy[0], xy[0] + focus.getWidth(), sourceLeft, sourceRight);
        if (targetIsSplitFirstRow) {
            considerShelf(curatedHistoryCards, column, left, right, xy);
            considerShelf(curatedDramaCards, column, left, right, xy);
        } else {
            considerShelf(targetRow, column, left, right, xy);
        }
        View target = column.target;
        if (target == null) return;
        if (from != null && from.holdPosition != null) from.holdPosition.run();
        CuratedShelfViewport to = shelfViewport(target);
        if (to != null && to.holdPosition != null) to.holdPosition.run();
        crossShelfTarget = target;
        try {
            if (target.requestFocus() && !(a.scroll instanceof TvScrollView)) {
                target.requestRectangleOnScreen(
                        new Rect(0, -a.dp(12), target.getWidth(), target.getHeight() + a.dp(12)),
                        false);
            }
        } finally {
            crossShelfTarget = null;
        }
    }

    static boolean navigationKey(MainActivity a, android.view.KeyEvent event) {
        int key = event.getKeyCode();
        if (key != android.view.KeyEvent.KEYCODE_DPAD_UP
                && key != android.view.KeyEvent.KEYCODE_DPAD_DOWN
                && key != android.view.KeyEvent.KEYCODE_DPAD_LEFT
                && key != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return false;
        View focus = a.getCurrentFocus();
        if (focus == null || a.scroll == null) return false;
        android.view.ViewParent parent = focus.getParent();
        while (parent != null && parent != a.scroll) parent = parent.getParent();
        if (parent != a.scroll) return false;
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && a.current != null
                && a.current.retainedHome != null) {
            HomeScreen home = a.current.retainedHome;
            if (focus == home.curatedHeroBtn
                    && home.activeHeroList != null
                    && carouselHandlesKey(
                            key,
                            home.activeHeroList.size(),
                            home.curatedHeroIndex,
                            a.homeDock != null && a.homeDock.tvLeft)) {
                // This key changes a carousel item in place. Shelf-scroll settlement is unrelated.
                return false;
            }
            home.beginNavigation();
            if (home.moveBetweenShelves(focus, key)) return true;
        }
        int id =
                key == android.view.KeyEvent.KEYCODE_DPAD_UP
                        ? focus.getNextFocusUpId()
                        : key == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                                ? focus.getNextFocusDownId()
                                : key == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                        ? focus.getNextFocusLeftId()
                                        : focus.getNextFocusRightId();
        if (id == View.NO_ID) return false;
        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return true;
        View target = a.root.findViewById(id);
        if (target == null || !target.isShown() || !target.isFocusable()) return false;
        if (key == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                && target == focus
                && a.current != null
                && a.current.retainedHome != null) {
            a.current.retainedHome.maybeAutoLoadMore();
        }
        target.requestFocus();
        String tag = String.valueOf(target.getTag());
        if (key == android.view.KeyEvent.KEYCODE_DPAD_UP
                && (tag.equals("home-curated-hero-play")
                        || ((tag.startsWith("home-history:") || tag.equals("home-history-all"))
                                && a.root.findViewWithTag("home-curated-hero-play") == null)
                        || (target == focus && a.scroll.getScrollY() < a.dp(120)))) {
            a.smoothHomeScroll(0);
        } else if (!(a.scroll instanceof TvScrollView))
            target.requestRectangleOnScreen(
                    new Rect(0, -a.dp(12), target.getWidth(), target.getHeight() + a.dp(12)),
                    false);
        return true;
    }

    void styleSource(boolean focused) {
        FocusMotion.style(
                a,
                source,
                focused,
                0x66344352,
                0xff344452,
                // Fully rounded capsule matching the 34dp pill height.
                17,
                0xffd7e2ed,
                Color.WHITE,
                true,
                1.02f);
    }

    /**
     * Independent full-bleed backdrop composite container. Renders {@link
     * KinoHeroAmbientPlaceholderView}, {@link KinoHeroCoverImageView}, and {@link KinoHeroFeatherScrimView}
     * into an isolated hardware compositing layer (or {@code saveLayer} fallback on software
     * canvases) and applies a true {@link android.graphics.PorterDuff.Mode#DST_IN} vertical alpha
     * erasure gradient mask after {@code super.dispatchDraw(canvas)}, dissolving BOTH artwork and
     * readability scrim cleanly to alpha {@code 0.00} at {@code 98%} height ({@code ΔRGB = 0}
     * against {@link HomeAmbient} underneath).
     */
    final class AmbientPoster extends ImageView implements ImageLoader.FocusSizedPoster {
        public boolean reservesFocusPixels() {
            return curatedItem != null;
        }

        Cms.Video curatedItem;
        private int requestedGeneration = Integer.MIN_VALUE;
        private long requestedAt;
        private boolean portraitFallbackDeferred;
        private final Rect visibleRect = new Rect();

        boolean needsCuratedArt() {
            return (requestedGeneration != a.generation || portraitFallbackDeferred)
                    && curatedItem != null
                    && getDrawable() == null;
        }

        void requestFocusedCuratedArt() {
            // Permit a fresh attempt on a later visit to an empty tile. Rebinding an in-flight
            // poster changes its bind token and discards the bitmap already being decoded.
            if (getDrawable() == null
                    && android.os.SystemClock.uptimeMillis() - requestedAt >= 10_000L)
                requestedGeneration = Integer.MIN_VALUE;
            requestCuratedArt();
        }

        void requestCuratedArt() {
            if (!needsCuratedArt()) return;
            int generation = a.generation;
            if (requestedGeneration == generation && portraitFallbackDeferred) {
                requestVisibleFallback(generation);
                return;
            }
            portraitFallbackDeferred = false;
            requestedGeneration = generation;
            requestedAt = android.os.SystemClock.uptimeMillis();
            String src = curatedItem.poster == null ? "" : curatedItem.poster.trim();
            if (!src.isEmpty()) a.poster(src, this);
            postDelayed(() -> requestVisibleFallback(generation), src.isEmpty() ? 0 : 1600);
        }

        private void requestVisibleFallback(int generation) {
            if (generation != a.generation || getDrawable() != null) return;
            portraitFallbackDeferred =
                    navigationBusy || !isShown() || !getGlobalVisibleRect(visibleRect);
            if (portraitFallbackDeferred) {
                // A visible-range scan reopens this request on return, without restarting the
                // source image.
                if (navigationBusy) viewportPostersDeferred = true;
                return;
            }
            ImmersivePoster.loadCuratedPortrait(a, curatedItem, this, generation);
        }

        AmbientPoster() {
            super(a);
        }

        @Override
        public void setImageBitmap(android.graphics.Bitmap bitmap) {
            super.setImageBitmap(bitmap);
            if (ambient != null) ambient.posterReady(this);
        }
    }

    /** Late home data must not pull focus back once the user has moved it (dock, account panel). */
    void restoreFocus() {
        a.ui.post(
                () -> {
                    if (!active() || a.current == null) return;
                    if (pendingSwitchAnchor != null && pendingSwitchAnchor.userMovedFocus) {
                        return;
                    }
                    if (pendingSwitchAnchor != null
                            && pendingSwitchAnchor.canApplyFocus(
                                    ticket,
                                    sourceSwitchSerial,
                                    site == null ? "" : site.key,
                                    hasModalDialogOpen())) {
                        alignSwitchAnchorIfActive(false);
                        return;
                    }
                    View saved =
                            a.current.focus == null
                                    ? null
                                    : a.root.findViewWithTag(a.current.focus);
                    View now = a.getCurrentFocus();
                    if (saved != null
                            && saved.isShown()
                            && saved.isFocusable()
                            && (now == null || now == a.autoFocus || now == saved)) {
                        saved.requestFocus();
                        a.autoFocus = saved;
                        a.scroll.scrollTo(0, a.current.scroll);
                        syncBackdropScrollState(a.current.scroll);
                        if (ambient != null) {
                            ambient.setScrollReveal(
                                    HomeAmbient.computeScrollReveal(
                                            a.current.scroll, curatedHeroHeightPx));
                        }
                    }
                });
    }
}
