package com.pilipala.marcomovie;

import com.poixtig.kino.ui.KinoTvLeftKeyboardMetrics;
import com.poixtig.kino.ui.KinoTvQrGlyphView;
import com.poixtig.kino.ui.KinoTvSearchGlyphView;
import com.poixtig.kino.ui.KinoTvSearchPosterArtView;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;


import org.json.*;

import java.util.*;

/**
 * Dedicated global search page with the two-column TV layout and a local
 * remote-control keyboard.
 */
public final class GlobalSearchScreen implements AutoCloseable {
    // Apple TV dark static palette (zero runtime blur, sculpted glass hairlines for 3m viewing)
    static final int BG_PAGE = TvV17Theme.BACKGROUND;
    private static final int BG_PAGE_BOTTOM = 0xff090b10;
    private static final int BG_PANEL = 0xff161c26;
    private static final int BG_PANEL_BOTTOM = 0xff0e121a;
    private static final int BORDER_PANEL = 0x14ffffff;
    private static final int BG_FIELD = 0xff10141c;
    private static final int BG_FIELD_FOCUS = 0xff1b222e;
    private static final int BG_PILL_SELECTED = 0xfff5f5f7;
    static final int BG_KEY = 0xff1e2531;
    static final int BG_KEY_SELECTED = 0x34ffffff;
    static final int BG_FILTER = 0xff181e29;
    static final int BG_FILTER_SELECTED = 0x34ffffff;
    static final int BORDER_FILTER_SELECTED = 0x58f5f5f7;
    static final int BG_HOT_CARD = 0xff161c26;
    private static final int BORDER_HOT_CARD = 0x12ffffff;
    static final int TEXT_PRIMARY = TvV17Theme.TEXT;
    static final int TEXT_SECONDARY = 0xffa4b5cc;
    static final int TEXT_MUTED = 0xff7b8ca3;
    static final int TEXT_ON_LIGHT = TvV17Theme.FOCUS_TEXT;

    final MainActivity a;
    final String initial;
    PinyinKeyboardModel keyboard;
    EditText input;
    TextView composition, status;
    boolean syncingInput, imeActive;
    int imeConnectionDepth;
    Runnable pendingImeRead;

    private interface ImeEdit {
        boolean run();
    }

    long lastInputClickMs;
    boolean resultPrivateMode;
    TvSearchContext pageContext;
    boolean contextDiscarded;
    final TvSearchPageSlot pageRequests = new TvSearchPageSlot();
    String pageFailureSource = "", pageFailureReason = "";
    final List<Cms.Site> searchSites = new ArrayList<>();
    int excludedBySourceCheck;
    final Map<String, Integer> sourceScroll = new HashMap<>(), sourceLimits = new HashMap<>();
    final Map<String, Integer> sourceScrollPos = new HashMap<>(),
            sourceScrollOffset = new HashMap<>();
    final Map<String, String> sourceFocus = new HashMap<>();
    Runnable pendingInputClick;
    LinearLayout candidates, keys, resultBody, sourceFilters;
    SearchCoordinator coordinator, retryCoordinator;
    TvSearchBudget.BatchHandoff activeBatchHandoff, activeRetryHandoff;
    int sourceCount, columns = 4;
    Button retrySource;
    boolean closed;
    int pageTicket,
            searchSerial,
            filterSwitchSerial,
            candidatePage,
            finished,
            failed,
            timedOut,
            busy,
            matched;
    long searchMultiSourceRev;
    String activeFilter = "", activeSearchGroup = "", submitted = "", edited = "";
    String lastLeftFocusTag = "primary";
    boolean userMovedRightPaneFocus, suppressFilterFocusTrack, suppressGlobalCollapseSync;
    Boolean lowRamTvCached;
    String lastAllCountKey = "";
    int lastAllCountValue = 0;
    TvSearchImeState imeDraft = new TvSearchImeState();
    Runnable pendingSearch, pendingRender;
    int suggestionSerial;
    String suggestedQuery;
    HorizontalScrollView suggestionScroll;
    LinearLayout titleSuggestions;
    HorizontalScrollView tvLeftSuggestionScroll;
    LinearLayout tvLeftSuggestions;
    LinearLayout tvReservedSuggestZone;
    FrameLayout tvPinyinSlot;
    TextView tvPinyinIdleHint;
    GradientDrawable tvCompositionBadgeBg;
    KinoTvLeftKeyboardMetrics tvLeftMetrics;
    HorizontalScrollView filterScrollView;
    final Map<String, Button> filterButtons = new LinkedHashMap<>();
    final Map<String, GradientDrawable> filterBgs = new HashMap<>();
    final Map<String, FocusMotion.SpringHandle> filterSprings = new HashMap<>();
    final Map<String, String> filterNames = new HashMap<>();
    final Map<String, String> renderedFilterLabels = new HashMap<>();
    final Map<String, Integer> renderedFilterStates = new HashMap<>();
    final Set<String> displayed = new LinkedHashSet<>();
    final List<TvSearchBudget.ProtectedItem> displayedItems = new ArrayList<>();
    LinearLayout resultGrid, lastRow;
    TextView emptyResult, resultHint;
    TextView tvHeaderTitle, tvHeaderMeta, tvTopHint, tvCollapseBubble;
    TvScrollView tvLeftPanel;
    LinearLayout tvRightPanel;
    LinearLayout tvInputCapsule;
    GradientDrawable tvInputCapsuleBg;
    View tvSearchGlyph;
    Runnable pendingHideCollapseBubble;
    boolean tvLeftCollapsed;
    android.animation.ValueAnimator splitMotion;
    float splitProgress;
    int leftFocusMode;
    float tvContentWidthDp;
    float tvFontScale = 1f;
    int tvExpandedLeftWidthDp;
    int tvExpandedSplitGapDp;
    int tvSplitHeightPx;
    int tvRightChromePx;
    int tvCardChromePx;
    int tvCellOuterMarginPx;
    Button moreResults, retryAllBtn, groupScopeBtn;
    Button matchModeToggleBtn;
    GradientDrawable matchModeToggleBg;
    FocusMotion.SpringHandle matchModeToggleSpring;
    boolean exactMatchMode = false;
    FocusMotion.SpringHandle groupScopeSpring;
    FocusMotion.SpringHandle tvInputCapsuleSpring;
    float tvSearchGlyphFocusProgress;
    LinearLayout tvStateContainer, tvRecentContainer, tvFooterRow;
    com.poixtig.kino.ui.KinoSearchBeamView tvSearchBeam;
    TvScrollView tvRecentScroll;
    RecyclerView tvResultRecycler;
    GridLayoutManager tvResultLayout;
    TvSearchPosterAdapter tvResultAdapter;
    static final int TV_INITIAL_SHOWN_LIMIT = 24;
    int shownLimit = TV_INITIAL_SHOWN_LIMIT, renderPasses;
    int searchArtworkScope;
    boolean focusNewResults, restoringResults, cacheDirty, globalBudgetCapped;
    boolean pendingPaginationFocus, deferredRerankPending;
    int pendingPaginationTargetIndex = -1;
    String pendingPaginationAnchorKey = "";
    Set<String> pendingPaginationPrevKeys = Collections.emptySet();
    long lastCacheSnapshotMs, searchStartedMs, totalRenderUiMs, maxRenderUiMs;
    int peakRetainedVideos, peakInFlightImages, searchSourceArrivals;
    ScrollView resultScroll;
    int savedResultScroll;
    int savedRecyclerPos, savedRecyclerOffset;
    long resultTime;
    Cms.Config resultConfig;
    final LinkedHashMap<String, SourceResult> results = new LinkedHashMap<>();
    final Map<String, LinearLayout> posterCards = new HashMap<>();
    final Map<PinyinKeyboardModel.Mode, Button> modeButtons = new LinkedHashMap<>();
    final Map<PinyinKeyboardModel.Mode, GradientDrawable> modeButtonBgs = new LinkedHashMap<>();
    final Map<PinyinKeyboardModel.Mode, FocusMotion.SpringHandle> modeButtonSprings =
            new HashMap<>();
    SearchInputServer qrServer;
    int qrGeneration;
    String qrAddress = "";
    AppDialog qrDialog;
    FrameLayout retainedRoot;
    LinearLayout retainedBody;
    int tvLeftInnerWidthPx;
    int tvResultColumnWidthPx;
    int tvCardPosterWidthPx;
    int tvCardPosterHeightPx;

    static Snapshot cache;

    private static final class Snapshot {
        final TvSearchContext context;
        final String query, filter;
        final long time;
        final List<Cms.Site> sites;
        final Map<String, SourceResult> results;
        final Map<String, Integer> scroll, limits, scrollPos, scrollOffset;
        final Map<String, String> focus;
        final PinyinKeyboardModel.Snapshot keyboard;
        final TvSearchImeState ime;
        final int candidatePage, excludedByCheck;
        final boolean exactMatch;

        Snapshot(GlobalSearchScreen screen) {
            context = screen.pageContext;
            query = screen.submitted;
            filter = screen.activeFilter;
            time = screen.resultTime;
            sites = new ArrayList<>(screen.searchSites);
            excludedByCheck = screen.excludedBySourceCheck;
            results = new LinkedHashMap<>(screen.results);
            scroll = new HashMap<>(screen.sourceScroll);
            limits = new HashMap<>(screen.sourceLimits);
            scrollPos = new HashMap<>(screen.sourceScrollPos);
            scrollOffset = new HashMap<>(screen.sourceScrollOffset);
            focus = new HashMap<>(screen.sourceFocus);
            keyboard = screen.keyboard == null ? null : screen.keyboard.snapshot();
            ime = screen.imeDraft.copy();
            candidatePage = screen.candidatePage;
            exactMatch = screen.exactMatchMode;
        }
    }

    public static final class SourceResult {
        final Cms.Site site;
        final List<Cms.Video> videos;
        final SearchCoordinator.Outcome outcome;
        final TvSearchPages pages;

        SourceResult(Cms.Site site, List<Cms.Video> videos, SearchCoordinator.Outcome outcome) {
            this(site, videos, outcome, null);
        }

        SourceResult(
                Cms.Site site,
                List<Cms.Video> videos,
                SearchCoordinator.Outcome outcome,
                TvSearchPages pages) {
            this.site = site;
            this.videos = videos;
            this.outcome = outcome;
            this.pages = pages;
        }
    }

    public GlobalSearchScreen(MainActivity activity, String initialKeyword) {
        a = activity;
        initial = initialKeyword == null ? "" : initialKeyword;
        exactMatchMode = a != null && a.prefs != null && a.prefs.getBoolean(Prefs.SEARCH_EXACT_MATCH, false);
    }

    static int computeTvSearchColumns(float rightWidthDp, float fontScale) {
        return KinoTvLeftKeyboardMetrics.computeTvSearchColumns(rightWidthDp, fontScale);
    }

    static KinoTvLeftKeyboardMetrics computeKinoTvLeftKeyboardMetrics(
            float windowWidthDp, float windowHeightDp, float fontScale, int splitHeightDp) {
        return KinoTvLeftKeyboardMetrics.compute(
                windowWidthDp, windowHeightDp, fontScale, splitHeightDp);
    }

    static void prewarmDictionaryAsync(final MainActivity a) {
        KinoSearchKeyboardController.prewarmDictionaryAsync(a);
    }

    boolean handleBackPressed() {
        if (closed) return false;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
            qrDialog = null;
            return true;
        }
        if (TvQrInputHelper.isActive()) {
            TvQrInputHelper.dismissActive();
            return true;
        }
        if (imeActive && input != null) {
            finishSystemIme(false);
            hideSystemIme();
            input.setCursorVisible(false);
            input.setShowSoftInputOnFocus(false);
            return true;
        }
        return false;
    }

    boolean handleMenuKey(KeyEvent event) {
        if (!current() || !a.isTvDevice() || event == null) return false;
        if (event.getKeyCode() != KeyEvent.KEYCODE_MENU) return false;
        if (MainActivity.isMenuShortPress(
                event.getAction(), event.isCanceled(), event.getFlags())) {
            if (tvLeftCollapsed) {
                expandLeftPanel(true);
            } else if (!submitted.isEmpty()
                    || (tvRecentContainer != null
                            && tvRecentContainer.getVisibility() == View.VISIBLE
                            && findFirstFocusable(tvRecentContainer) != null)) {
                focusRightPaneForSearch();
            } else if (input != null && input.isShown()) {
                input.requestFocus();
            }
        }
        return true;
    }

    /**
     * Fast TV resume path when returning via BACK from Detail: unhides the retained search tree
     * directly in {@code tvStage} instead of re-inflating keyboard/result views, restoring the
     * source filter, scroll offset, and exact {@code siteKey:vodId} card focus.
     */
    boolean resumeSyncNeeded = false;

    boolean resumeResultsSyncNeeded = false;

    boolean hasUnrenderedResults() {
        if (results.isEmpty()) return false;
        List<TvSearchMatcher.Hit> ranked = collectCurrentRankedHits();
        int cap = Math.min(shownLimit, ranked.size());
        for (int i = 0; i < cap; i++) {
            if (!displayed.contains(ranked.get(i).stableKey())) return true;
        }
        return false;
    }

    public void resumeOrShow() {
        if (retainedRoot != null
                && retainedBody != null
                && a.tvStage != null
                && retainedRoot.getParent() == a.tvStage
                && pageContext != null
                && contextMatches()
                && keyboard != null) {
            a.preparePage(false);
            closed = false;
            pageTicket = a.generation;
            a.root = retainedRoot;
            a.body = retainedBody;
            a.scroll = null;
            a.homeDock = null;
            a.homeAmbient = null;
            a.presentRoot(retainedRoot, true);
            a.watchRootLayout(retainedRoot);
            hideCollapseReminderBubble(false);
            updateResultHeader();
            syncTvPinyinBarVisibility();
            updateTitleSuggestions();
            boolean needCards = resumeResultsSyncNeeded || hasUnrenderedResults();
            boolean needSync = resumeSyncNeeded || needCards;
            resumeSyncNeeded = false;
            resumeResultsSyncNeeded = false;
            if (sourceCount > 0) {
                updateStatus(sourceCount);
            }
            if (needSync) {
                renderFilters();
                if (needCards) {
                    renderResults();
                }
            }
            final String targetTag = resolveResumeFocusTag();
            if (tvResultRecycler != null && tvResultLayout != null) {
                final int pos = savedRecyclerPos;
                final int off = savedRecyclerOffset;
                if (pos >= 0 && tvResultAdapter != null && pos < tvResultAdapter.getItemCount()) {
                    tvResultLayout.scrollToPositionWithOffset(pos, off);
                }
                if (targetTag != null && !targetTag.isEmpty()) {
                    View immediate = retainedRoot.findViewWithTag(targetTag);
                    if (immediate != null && immediate.isShown() && immediate.isFocusable()) {
                        a.tvInitialFocus = immediate;
                    } else {
                        final int serial = searchSerial;
                        tvResultRecycler.post(
                                () -> {
                                    if (!current() || serial != searchSerial) return;
                                    View delayed = retainedRoot.findViewWithTag(targetTag);
                                    if (delayed != null
                                            && delayed.isShown()
                                            && delayed.isFocusable()) {
                                        delayed.requestFocus();
                                    }
                                });
                    }
                }
            } else {
                if (targetTag != null && !targetTag.isEmpty()) {
                    View v = retainedRoot.findViewWithTag(targetTag);
                    if (v != null && v.isShown() && v.isFocusable()) {
                        a.tvInitialFocus = v;
                    }
                }
                if (resultScroll != null && savedResultScroll > 0) {
                    final int restoreScrollY = savedResultScroll;
                    final int serial = searchSerial;
                    resultScroll.post(
                            () -> {
                                if (current() && serial == searchSerial && resultScroll != null) {
                                    resultScroll.scrollTo(0, restoreScrollY);
                                }
                            });
                }
            }
            if (a.tvInitialFocus == null) {
                if (tvLeftCollapsed) {
                    Button tab = filterButtons.get(activeFilter);
                    if (tab == null) tab = filterButtons.get("");
                    if (tab != null && tab.isShown()) {
                        a.tvInitialFocus = tab;
                    }
                } else if (input != null) {
                    a.tvInitialFocus = input;
                }
            }
            resumePendingSources();
            return;
        }
        retainedRoot = null;
        retainedBody = null;
        show();
    }

    String resolveResumeFocusTag() {
        String targetTag = sourceFocus.get(activeFilter);
        if ((targetTag == null || targetTag.isEmpty()) && a.current != null) {
            targetTag = a.current.focus;
        }
        return targetTag;
    }

    public void show() {
        if (splitMotion != null) finishPaneMotion();
        if (pageContext != null && !contextMatches()) discardContext();
        PinyinKeyboardModel.Snapshot restoredKeyboard =
                keyboard == null ? null : keyboard.snapshot();
        int restoredCandidatePage = candidatePage;
        String restored = keyboard == null ? (contextDiscarded ? "" : initial) : keyboard.query();
        Snapshot saved = cache;
        if (results.isEmpty()
                && saved != null
                && saved.context != null
                && !a.privateMode
                && saved.context.matches(a.config, a.privateMode, a.engineEpoch)
                && System.currentTimeMillis() - saved.time >= 0
                && System.currentTimeMillis() - saved.time < 7200000L
                && (!restored.trim().isEmpty() && restored.trim().equals(saved.query))) {
            restored = submitted = saved.query;
            restoredKeyboard = saved.keyboard;
            imeDraft = saved.ime.copy();
            restoredCandidatePage = saved.candidatePage;
            exactMatchMode = saved.exactMatch;
            resultConfig = a.config;
            resultPrivateMode = a.privateMode;
            resultTime = saved.time;
            results.putAll(saved.results);
            searchSites.addAll(saved.sites);
            excludedBySourceCheck = saved.excludedByCheck;
            sourceCount = searchSites.size();
            activeFilter = saved.filter;
            sourceScroll.putAll(saved.scroll);
            sourceLimits.putAll(saved.limits);
            sourceScrollPos.putAll(saved.scrollPos);
            sourceScrollOffset.putAll(saved.scrollOffset);
            sourceFocus.putAll(saved.focus);
            shownLimit =
                    sourceLimits.containsKey(activeFilter) ? sourceLimits.get(activeFilter) : 24;
            savedResultScroll =
                    sourceScroll.containsKey(activeFilter) ? sourceScroll.get(activeFilter) : 0;
            savedRecyclerPos =
                    sourceScrollPos.containsKey(activeFilter)
                            ? sourceScrollPos.get(activeFilter)
                            : 0;
            savedRecyclerOffset =
                    sourceScrollOffset.containsKey(activeFilter)
                            ? sourceScrollOffset.get(activeFilter)
                            : 0;
            recount();
        }
        boolean searchAgain =
                !submitted.isEmpty() || (!contextDiscarded && !initial.trim().isEmpty());
        boolean reuse =
                !results.isEmpty()
                        && submitted.equals(restored.trim())
                        && resultConfig == a.config
                        && resultPrivateMode == a.privateMode
                        && System.currentTimeMillis() - resultTime >= 0
                        && System.currentTimeMillis() - resultTime < 7200000L;
        a.renderDirectTvPage();
    
        retainedRoot = a.isTvDevice() ? a.root : null;
        retainedBody = a.isTvDevice() ? a.body : null;
        closed = false;
        edited = "";
        syncingInput = false;
        imeActive = false;
        lastInputClickMs = 0L;
        lastLeftFocusTag = "primary";
        if (pendingInputClick != null) {
            a.ui.removeCallbacks(pendingInputClick);
            pendingInputClick = null;
        }
        filterButtons.clear();
        filterBgs.clear();
        filterSprings.clear();
        filterNames.clear();
        renderedFilterLabels.clear();
        renderedFilterStates.clear();
        displayed.clear();
        displayedItems.clear();
        clearCards();
        modeButtons.clear();
        modeButtonBgs.clear();
        modeButtonSprings.clear();
        globalBudgetCapped = false;
        cacheDirty = false;
        resultGrid = null;
        lastRow = null;
        emptyResult = null;
        moreResults = null;
        retryAllBtn = null;
        groupScopeBtn = null;
        matchModeToggleBtn = null;
        matchModeToggleBg = null;
        matchModeToggleSpring = null;
        groupScopeSpring = null;
        tvResultRecycler = null;
        tvResultLayout = null;
        tvResultAdapter = null;
        tvStateContainer = null;
        if (tvSearchBeam != null) tvSearchBeam.setSearching(false);
        tvSearchBeam = null;
        tvRecentContainer = null;
        tvRecentScroll = null;
        tvFooterRow = null;
        tvHeaderTitle = null;
        tvHeaderMeta = null;
        tvTopHint = null;
        tvLeftPanel = null;
        tvRightPanel = null;
        tvInputCapsule = null;
        tvInputCapsuleBg = null;
        tvInputCapsuleSpring = null;
        tvSearchGlyphFocusProgress = 0f;
        tvSearchGlyph = null;
        hideCollapseReminderBubble(false);
        tvCollapseBubble = null;
        tvLeftCollapsed = false;
        tvLeftSuggestionScroll = null;
        tvLeftSuggestions = null;
        tvReservedSuggestZone = null;
        tvPinyinSlot = null;
        tvPinyinIdleHint = null;
        tvCompositionBadgeBg = null;
        tvLeftMetrics = null;
        filterScrollView = null;
        pageTicket = a.generation;
        if (!reuse) {
            searchMultiSourceRev = 0L;
        }
        pageContext = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
        // Solid opaque BG_PAGE avoids 1920x1080 full-screen GradientDrawable shader overdraw on
        // Mali-450 during RecyclerView scroll frames and matches KinoTvSearchPosterArtView corner
        // masks.
        a.root.setBackgroundColor(BG_PAGE);
                try {
            if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                PinyinKeyboardModel.warmSharedDictionary(
                        a.getAssets().open("search/pinyin-characters.tsv"));
            }
            keyboard = PinyinKeyboardModel.fromWarmSharedDictionary();
        } catch (Exception missing) {
            a.paragraph("内置拼音字库无法读取，请重新安装完整版本。");
            return;
        }
        if (restoredKeyboard != null) keyboard.restore(restoredKeyboard);
        else keyboard.set(restored);

        buildTvAppleStyleLayout(reuse, restored, searchAgain, restoredCandidatePage);
        if (reuse) resumePendingSources();
    }

    static List<Cms.Site> pendingSources(
            List<Cms.Site> sites, Map<String, SourceResult> completed) {
        List<Cms.Site> pending = new ArrayList<>();
        for (Cms.Site site : sites) {
            if (site != null && !completed.containsKey(site.key)) pending.add(site);
        }
        return pending;
    }

    private void resumePendingSources() {
        if (!current() || coordinator != null || submitted.isEmpty() || finished >= sourceCount)
            return;
        List<Cms.Site> pending = new ArrayList<>();
        for (Cms.Site site : pendingSources(searchSites, results)) {
            if (a.isSiteEnabledInMultiSource(site.key)) {
                pending.add(site);
            } else {
                results.put(
                        site.key,
                        new SourceResult(
                                site, Collections.emptyList(), SearchCoordinator.Outcome.BUSY));
            }
        }
        recount();
        if (!pending.isEmpty()) {
            startSources(pending, submitted, searchSerial);
        }
        updateStatus(sourceCount);
    }

    private void buildTvAppleStyleLayout(
            boolean reuse, String restored, boolean searchAgain, int restoredCandidatePage) {
        android.util.DisplayMetrics dm = a.getResources().getDisplayMetrics();
        float density = Math.max(0.5f, dm.density);
        float scaledDensity = Math.max(density, dm.scaledDensity);
        float fontScale = Math.max(0.85f, a.getResources().getConfiguration().fontScale);
        float windowWidthDp = a.windowWidth() / density;
        float windowHeightDp = a.windowHeight() / density;

        boolean compactHeader = fontScale > 1.15f || windowHeightDp < 470f;
        int outerHPadDp = windowWidthDp < 780f ? 18 : 26;
        int outerTopDp = compactHeader ? 8 : 10;
        int outerBottomDp = compactHeader ? 8 : 10;
        a.body.setPadding(
                a.dp(outerHPadDp), a.dp(outerTopDp), a.dp(outerHPadDp), a.dp(outerBottomDp));
        a.body.setClipChildren(false);
        a.body.setClipToPadding(false);

        // Slim top bar ("搜索" title + private-space tag when active + frosted remote hint pill)
        LinearLayout topBar = a.row();
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        TextView pageTitle = a.text("搜索", 23, TEXT_PRIMARY);
        pageTitle.setTypeface(null, Typeface.BOLD);
        pageTitle.setIncludeFontPadding(false);
        topBar.addView(pageTitle, new LinearLayout.LayoutParams(-2, -2));
        if (a.privateMode) {
            TextView brandSub = a.text(" · 隐私空间", 11.5f, TEXT_MUTED);
            brandSub.setIncludeFontPadding(false);
            LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(-2, -2);
            brandLp.leftMargin = a.dp(8);
            topBar.addView(brandSub, brandLp);
        }
        View spacer = new View(a);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        tvTopHint = a.text("↑↓←→ 移动  ·  确认选择  ·  返回退出", 10.5f, TEXT_SECONDARY);
        tvTopHint.setIncludeFontPadding(false);
        tvTopHint.setSingleLine(true);
        tvTopHint.setPadding(a.dp(10), a.dp(3), a.dp(10), a.dp(3));
        GradientDrawable hintPillBg = new GradientDrawable();
        hintPillBg.setColor(0x16ffffff);
        hintPillBg.setCornerRadius(a.dp(11));
        tvTopHint.setBackground(hintPillBg);
        topBar.addView(tvTopHint, new LinearLayout.LayoutParams(-2, -2));
        int topBarH = a.dp(compactHeader ? 30 : 32);
        int topBarGap = a.dp(compactHeader ? 4 : 6);
        LinearLayout.LayoutParams topBarLp = new LinearLayout.LayoutParams(-1, topBarH);
        topBarLp.bottomMargin = topBarGap;
        a.body.addView(topBar, topBarLp);

        int splitHeightPx =
                Math.max(
                        a.dp(300),
                        a.windowHeight() - a.dp(outerTopDp + outerBottomDp) - topBarH - topBarGap);
        int splitHeightDp = Math.max(300, (int) Math.floor(splitHeightPx / density));
        KinoTvLeftKeyboardMetrics leftMetrics =
                computeKinoTvLeftKeyboardMetrics(
                        windowWidthDp, windowHeightDp, fontScale, splitHeightDp);
        tvLeftMetrics = leftMetrics;

        float contentWidthDp = leftMetrics.contentWidthDp;
        int leftWidthDp = leftMetrics.leftWidthDp;
        int splitGapDp = leftMetrics.splitGapDp;
        float rightWidthDp = Math.max(320f, contentWidthDp - leftWidthDp - splitGapDp);

        tvContentWidthDp = contentWidthDp;
        tvFontScale = fontScale;
        tvExpandedLeftWidthDp = leftWidthDp;
        tvExpandedSplitGapDp = splitGapDp;
        tvSplitHeightPx = splitHeightPx;

        columns = computeTvSearchColumns(rightWidthDp, fontScale);
        int rightWidthPx = a.dp(Math.round(rightWidthDp));
        int cellOuterMarginPx = a.dp(8);
        tvCellOuterMarginPx = cellOuterMarginPx;
        tvResultColumnWidthPx = Math.max(a.dp(92), (rightWidthPx - a.dp(8)) / Math.max(1, columns));

        // Reserve FULL 2 title lines + FULL 1 metadata line + focus-ring & chrome heights using
        // real scaledDensity BEFORE deriving 2:3 poster height so Row 1 metadata is 100% visible
        // in normal and focused states across 1080p, simulated 720p, and 1.3x fontScale.
        int filterBarH = a.dp(fontScale > 1.15f ? 38 : 44);
        int filterBarTop = a.dp(fontScale > 1.15f ? 3 : 4);
        int sugBarH = a.dp(fontScale > 1.15f ? 38 : 34);
        int sugBarBottom = a.dp(4);
        int footerBarH = a.dp(fontScale > 1.15f ? 36 : 40);
        int headerLinePx = (int) Math.ceil(21f * scaledDensity * 1.32f);
        int statusLinePx = (int) Math.ceil(12f * scaledDensity * 1.35f) + a.dp(6);
        int rvVertPadPx = a.dp(10) + a.dp(12);
        int rightChromePx =
                headerLinePx
                        + filterBarH
                        + filterBarTop
                        + statusLinePx
                        + sugBarH
                        + sugBarBottom
                        + footerBarH
                        + rvVertPadPx;
        int titleTwoLinesPx = (int) Math.ceil(2f * 14.5f * scaledDensity * 1.32f) + a.dp(6);
        int metaOneLinePx = (int) Math.ceil(14f * scaledDensity * 1.45f) + a.dp(6);
        int cardChromePx = a.dp(5 + 10 + 4 + 7 + 3 + 12) + titleTwoLinesPx + metaOneLinePx;
        tvRightChromePx = rightChromePx;
        tvCardChromePx = cardChromePx;
        int maxPosterH = Math.max(a.dp(108), splitHeightPx - rightChromePx - cardChromePx);
        int rawPosterW = Math.max(a.dp(76), tvResultColumnWidthPx - cellOuterMarginPx - a.dp(6));
        int cappedPosterW = Math.max(a.dp(72), Math.round(maxPosterH / 1.5f));
        tvCardPosterWidthPx = Math.min(rawPosterW, cappedPosterW);
        tvCardPosterHeightPx = Math.round(tvCardPosterWidthPx * 1.5f);

        FrameLayout split =
                new FrameLayout(a) {
                    @Override
                    public boolean dispatchKeyEvent(KeyEvent event) {
                        if (!tvLeftCollapsed
                                && tvLeftPanel != null
                                && event != null
                                && event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            View focused = findFocus();
                            if (focused != null && isFocusInside(tvLeftPanel, focused)) {
                                boolean imeEditing = imeActive && focused == input;
                                View nextRight =
                                        imeEditing
                                                ? null
                                                : android.view.FocusFinder.getInstance()
                                                        .findNextFocus(
                                                                tvLeftPanel,
                                                                focused,
                                                                View.FOCUS_RIGHT);
                                boolean hasSameRowRight =
                                        isSameRowRightNeighbor(tvLeftPanel, focused, nextRight);
                                if (shouldFocusRightFromLeftPanelBoundary(
                                        true, tvLeftCollapsed, imeEditing, hasSameRowRight)) {
                                    return focusRightFromLeft();
                                }
                                if (hasSameRowRight && nextRight.requestFocus()) {
                                    return true;
                                }
                            }
                        }
                        return super.dispatchKeyEvent(event);
                    }
                };
        split.setClipChildren(true);
        split.setClipToPadding(false);
        a.body.addView(split, new LinearLayout.LayoutParams(-1, splitHeightPx));

        // ---- Left Input Panel (~34% width, collapsible frosted glass dock with zero Y-jitter)
        // ----
        int leftPadHDp = leftMetrics.leftPadHDp;
        int leftPadVDp = leftMetrics.leftPadVDp;
        LinearLayout left = a.vertical();
        left.setPadding(a.dp(leftPadHDp), a.dp(leftPadVDp), a.dp(leftPadHDp), a.dp(leftPadVDp));
        left.setClipChildren(false);
        left.setClipToPadding(false);
        TvScrollView keyboardScroll = new TvScrollView(a);
        keyboardScroll.setFocusFrameEnabled(false);
        keyboardScroll.setTag("search-keyboard-scroll");
        keyboardScroll.setVerticalScrollBarEnabled(false);
        keyboardScroll.setFillViewport(false);
        keyboardScroll.setFocusable(false);
        keyboardScroll.setFocusableInTouchMode(false);
        keyboardScroll.setBackground(TvPageSurface.panel(a));
        keyboardScroll.setClipChildren(true);
        keyboardScroll.setClipToPadding(true);
        keyboardScroll.addView(left, new ScrollView.LayoutParams(-1, -2));
        tvLeftPanel = keyboardScroll;
        leftFocusMode = keyboardScroll.getDescendantFocusability();
        splitProgress = 0f;
        split.addView(
                keyboardScroll,
                new FrameLayout.LayoutParams(
                        a.dp(leftWidthDp),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.TOP | Gravity.LEFT));

        tvLeftInnerWidthPx = Math.max(a.dp(180), a.dp(leftWidthDp - leftPadHDp * 2));

        // 1. Search Input Row: single unified focus capsule [glyph + EditText] + peer QR icon
        int inputRowH = a.dp(leftMetrics.inputRowHDp);
        int qrBtnPx = inputRowH;
        tvInputCapsuleBg = new GradientDrawable();
        tvInputCapsuleBg.setColor(BG_FIELD);
        tvInputCapsuleBg.setCornerRadius(a.dp(10));

        tvInputCapsule = a.row();
        tvInputCapsule.setTag("search-input-capsule");
        tvInputCapsule.setGravity(Gravity.CENTER_VERTICAL);
        tvInputCapsule.setPadding(a.dp(8), 0, a.dp(8), 0);
        tvInputCapsule.setBackground(tvInputCapsuleBg);

        tvSearchGlyph = buildTvSearchGlyph();
        LinearLayout.LayoutParams glyphLp = new LinearLayout.LayoutParams(a.dp(18), a.dp(18));
        glyphLp.rightMargin = a.dp(6);
        tvInputCapsule.addView(tvSearchGlyph, glyphLp);

        input = createSearchEditText(true);
        tvInputCapsule.addView(input, new LinearLayout.LayoutParams(0, -1, 1f));

        LinearLayout inputRow = a.row();
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setClipChildren(false);
        inputRow.setClipToPadding(false);
        inputRow.addView(tvInputCapsule, new LinearLayout.LayoutParams(0, inputRowH, 1f));

        View qrIconBtn = buildTvQrIconButton();
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(qrBtnPx, inputRowH);
        qrLp.leftMargin = a.dp(6);
        inputRow.addView(qrIconBtn, qrLp);
        LinearLayout.LayoutParams inputRowLp = new LinearLayout.LayoutParams(-1, inputRowH);
        inputRowLp.bottomMargin = a.dp(leftMetrics.inputGapDp);
        left.addView(inputRow, inputRowLp);

        // 3. Always-Visible Constant-Height Reserved Suggestion + Pinyin Candidate Zone
        // Fixed height guarantees strictly 0px keyboard Y-shift across empty / composing /
        // suggestion states.
        tvReservedSuggestZone = a.vertical();
        tvReservedSuggestZone.setTag("search-reserved-suggest-zone");
        tvReservedSuggestZone.setFocusable(false);
        tvReservedSuggestZone.setFocusableInTouchMode(false);
        tvReservedSuggestZone.setClipChildren(false);
        tvReservedSuggestZone.setClipToPadding(false);
        tvReservedSuggestZone.setVisibility(View.VISIBLE);

        // 3a. Upper Sub-Slot: Quick-completion / live title suggestion capsules (ALWAYS VISIBLE)
        tvLeftSuggestionScroll = new HorizontalScrollView(a);
        tvLeftSuggestionScroll.setTag("search-left-suggestions-scroll");
        tvLeftSuggestionScroll.setHorizontalScrollBarEnabled(false);
        tvLeftSuggestionScroll.setFocusable(false);
        tvLeftSuggestionScroll.setFocusableInTouchMode(false);
        tvLeftSuggestionScroll.setClipChildren(true);
        tvLeftSuggestionScroll.setClipToPadding(true);
        tvLeftSuggestionScroll.setVisibility(View.VISIBLE);
        tvLeftSuggestions = a.row();
        tvLeftSuggestions.setTag("search-left-suggestions");
        tvLeftSuggestions.setGravity(Gravity.CENTER_VERTICAL);
        tvLeftSuggestions.setFocusable(false);
        tvLeftSuggestions.setFocusableInTouchMode(false);
        tvLeftSuggestions.setClipChildren(false);
        tvLeftSuggestions.setClipToPadding(false);
        tvLeftSuggestions.setPadding(a.dp(3), 0, a.dp(6), 0);
        tvLeftSuggestionScroll.addView(
                tvLeftSuggestions, new HorizontalScrollView.LayoutParams(-2, -1));
        LinearLayout.LayoutParams leftSugLp =
                new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.suggestSlotHDp));
        leftSugLp.bottomMargin = a.dp(leftMetrics.reservedInnerGapDp);
        tvReservedSuggestZone.addView(tvLeftSuggestionScroll, leftSugLp);

        // 3b. Lower Sub-Slot: Pinyin composition badge + horizontal candidate pills (ALWAYS
        // VISIBLE)
        tvPinyinSlot = new FrameLayout(a);
        tvPinyinSlot.setTag("search-pinyin-slot");
        tvPinyinSlot.setFocusable(false);
        tvPinyinSlot.setFocusableInTouchMode(false);
        tvPinyinSlot.setClipChildren(true);
        tvPinyinSlot.setClipToPadding(true);
        tvPinyinSlot.setPadding(a.dp(6), 0, a.dp(6), 0);
        GradientDrawable pinyinSlotBg = new GradientDrawable();
        pinyinSlotBg.setColor(0x5510141c);
        pinyinSlotBg.setStroke(Math.max(1, a.dp(0.8f)), 0x12ffffff);
        pinyinSlotBg.setCornerRadius(a.dp(9));
        tvPinyinSlot.setBackground(pinyinSlotBg);
        tvPinyinSlot.setVisibility(View.VISIBLE);

        tvPinyinIdleHint = a.text("拼音候选词", 10.5f, TEXT_MUTED);
        tvPinyinIdleHint.setTag("search-pinyin-idle-hint");
        tvPinyinIdleHint.setSingleLine(true);
        tvPinyinIdleHint.setEllipsize(TextUtils.TruncateAt.END);
        tvPinyinIdleHint.setIncludeFontPadding(false);
        tvPinyinIdleHint.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        tvPinyinIdleHint.setAlpha(0.36f);
        tvPinyinIdleHint.setFocusable(false);
        tvPinyinIdleHint.setFocusableInTouchMode(false);
        tvPinyinIdleHint.setClickable(false);
        tvPinyinSlot.addView(tvPinyinIdleHint, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout tvPinyinActiveRow = a.row();
        tvPinyinActiveRow.setGravity(Gravity.CENTER_VERTICAL);
        tvPinyinActiveRow.setFocusable(false);
        tvPinyinActiveRow.setFocusableInTouchMode(false);
        tvPinyinActiveRow.setClipChildren(false);
        tvPinyinActiveRow.setClipToPadding(false);

        tvCompositionBadgeBg = new GradientDrawable();
        tvCompositionBadgeBg.setColor(0x24ffffff);
        tvCompositionBadgeBg.setCornerRadius(a.dp(6));

        composition = a.text("", 11f, TEXT_PRIMARY);
        composition.setSingleLine(true);
        composition.setEllipsize(TextUtils.TruncateAt.START);
        composition.setIncludeFontPadding(false);
        composition.setGravity(Gravity.CENTER_VERTICAL);
        composition.setFocusable(false);
        composition.setClickable(false);
        composition.setVisibility(View.GONE);
        LinearLayout.LayoutParams compLp = new LinearLayout.LayoutParams(-2, -2);
        compLp.rightMargin = a.dp(6);
        tvPinyinActiveRow.addView(composition, compLp);

        candidates = a.row();
        candidates.setGravity(Gravity.CENTER_VERTICAL);
        candidates.setFocusable(false);
        candidates.setFocusableInTouchMode(false);
        candidates.setClipChildren(false);
        candidates.setClipToPadding(false);
        candidates.setVisibility(View.GONE);
        tvPinyinActiveRow.addView(candidates, new LinearLayout.LayoutParams(0, -1, 1f));

        tvPinyinSlot.addView(tvPinyinActiveRow, new FrameLayout.LayoutParams(-1, -1));
        tvReservedSuggestZone.addView(
                tvPinyinSlot, new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.pinyinSlotHDp)));

        LinearLayout.LayoutParams reservedZoneLp =
                new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.reservedSuggestZoneHDp));
        reservedZoneLp.bottomMargin = a.dp(leftMetrics.reservedZoneGapDp);
        left.addView(tvReservedSuggestZone, reservedZoneLp);

        // Keyboard type + Search match mode row: [拼音] [字母] [123] [模糊搜索/精确搜索]
        LinearLayout kbdModeRow = a.row();
        kbdModeRow.setGravity(Gravity.CENTER_VERTICAL);
        kbdModeRow.setClipChildren(false);
        kbdModeRow.setClipToPadding(false);
        modeButton(kbdModeRow, "拼音", PinyinKeyboardModel.Mode.PINYIN, 0);
        modeButton(kbdModeRow, "字母", PinyinKeyboardModel.Mode.LETTERS, 0);
        modeButton(kbdModeRow, "123", PinyinKeyboardModel.Mode.NUMBERS, 0);
        matchModeToggleBtn = createKeyboardMatchModeToggle(kbdModeRow);
        int mmBtnH = a.dp(Math.max(22, leftMetrics.kbdModeRowHDp - 2));
        LinearLayout.LayoutParams mmToggleLp = new LinearLayout.LayoutParams(0, mmBtnH, 1.55f);
        mmToggleLp.setMargins(a.dp(3), a.dp(1), a.dp(3), a.dp(1));
        kbdModeRow.addView(matchModeToggleBtn, mmToggleLp);
        refreshMatchModeButtons();
        LinearLayout.LayoutParams kbdModeLp =
                new LinearLayout.LayoutParams(-1, a.dp(leftMetrics.kbdModeRowHDp));
        kbdModeLp.bottomMargin = a.dp(leftMetrics.kbdModeGapDp);
        left.addView(kbdModeRow, kbdModeLp);

        // 5. 6x5 Roomy On-screen Remote Keyboard (pinned cleanly in lower panel)
        keys = a.vertical();
        keys.setClipChildren(false);
        keys.setClipToPadding(false);
        left.addView(keys);

        // 6. Bottom Command Row: [空格 | 退格 | 清空 | 搜索] (Fits 100% cleanly on 720p, 1080p, 120%, 1.3x)
        LinearLayout cmdRow = a.row();
        cmdRow.setGravity(Gravity.CENTER_VERTICAL);
        cmdRow.setClipChildren(false);
        cmdRow.setClipToPadding(false);
        int cmdBtnH = a.dp(leftMetrics.cmdBtnHDp);
        addTvCommandButton(
                cmdRow,
                "空格",
                "search-space",
                false,
                0,
                cmdBtnH,
                () -> {
                    keyboard.space();
                    changed();
                });
        addTvCommandButton(
                cmdRow,
                "退格",
                "search-delete",
                false,
                0,
                cmdBtnH,
                () -> {
                    keyboard.backspace();
                    changed();
                });
        addTvCommandButton(
                cmdRow,
                "清空",
                "search-clear",
                false,
                0,
                cmdBtnH,
                () -> {
                    keyboard.clear();
                    changed();
                });
        addTvCommandButton(cmdRow, "搜索", "search-submit", true, 0, cmdBtnH, () -> submit());
        LinearLayout.LayoutParams cmdRowLp = new LinearLayout.LayoutParams(-1, cmdBtnH);
        cmdRowLp.topMargin = a.dp(leftMetrics.cmdTopGapDp);
        left.addView(cmdRow, cmdRowLp);

        // ---- Right Content Area (~66% width; expands to 100% when left sidebar collapses) ----
        LinearLayout right =
                new LinearLayout(a) {
                    @Override
                    public boolean dispatchKeyEvent(KeyEvent event) {
                        if (super.dispatchKeyEvent(event)) return true;
                        if (tvLeftCollapsed
                                && event != null
                                && event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT) {
                            View focused = findFocus();
                            View nextLeft =
                                    focused == null
                                            ? null
                                            : android.view.FocusFinder.getInstance()
                                                    .findNextFocus(this, focused, View.FOCUS_LEFT);
                            if (shouldAutoExpandOnLeftBoundary(
                                    true,
                                    tvLeftCollapsed,
                                    !isSameRowLeftNeighbor(this, focused, nextLeft))) {
                                return restoreLeftFocus();
                            }
                        }
                        return false;
                    }
                };
        right.setOrientation(LinearLayout.VERTICAL);
        right.setTag("search-right-panel");
        right.setClipChildren(true);
        right.setClipToPadding(true);
        tvRightPanel = right;
        split.addView(
                right, new FrameLayout.LayoutParams(rightWidthPx, -1, Gravity.TOP | Gravity.LEFT));
        layoutPaneProgress(0f);
        observePaneFocus(split, keyboardScroll, right);

        // Right Header: Apple TV bold section title + glass pill mode & count badge
        LinearLayout rightHeader = a.row();
        rightHeader.setGravity(Gravity.CENTER_VERTICAL);
        tvHeaderTitle = a.text("探索与搜索", 21, TEXT_PRIMARY);
        tvHeaderTitle.setTypeface(null, Typeface.BOLD);
        tvHeaderTitle.setSingleLine(true);
        tvHeaderTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvHeaderTitle.setIncludeFontPadding(false);
        rightHeader.addView(tvHeaderTitle, new LinearLayout.LayoutParams(0, -2, 1));

        groupScopeBtn =
                makeTvActionPill("全部分组 ▾", "search-group-scope", false, this::chooseSearchGroup);
        groupScopeBtn.setTextSize(14f);
        groupScopeBtn.setMinWidth(a.dp(74));
        groupScopeBtn.setMinimumWidth(a.dp(74));
        groupScopeBtn.setPadding(a.dp(11), 0, a.dp(11), 0);
        groupScopeBtn.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        return focusActiveFilterPill();
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        return restoreLeftFocus();
                    }
                    return false;
                });
        final int groupIdleStrokePx = Math.max(1, a.dp(1));
        groupScopeSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        groupScopeBtn,
                        1.04f,
                        p -> {
                            GradientDrawable gbg = (GradientDrawable) groupScopeBtn.getBackground();
                            boolean filteredGroup = !activeSearchGroup.isEmpty();
                            int restFill = filteredGroup ? BG_FILTER_SELECTED : BG_FILTER;
                            int restStroke =
                                    filteredGroup ? BORDER_FILTER_SELECTED : Color.TRANSPARENT;
                            gbg.setColor(FocusMotion.lerpColor(restFill, 0xfff5f5f7, p));
                            gbg.setStroke(
                                    groupIdleStrokePx,
                                    FocusMotion.lerpColor(restStroke, Color.TRANSPARENT, p));
                            groupScopeBtn.setTextColor(
                                    FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        groupScopeBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) userMovedRightPaneFocus = true;
                    groupScopeSpring.setFocused(focused);
                });
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-2, a.dp(28));
        groupLp.leftMargin = a.dp(8);
        rightHeader.addView(groupScopeBtn, groupLp);
        refreshGroupScopeButton(collectAvailableSearchSites());

        tvHeaderMeta = a.text("", 11.5f, TEXT_SECONDARY);
        tvHeaderMeta.setSingleLine(true);
        tvHeaderMeta.setIncludeFontPadding(false);
        tvHeaderMeta.setPadding(a.dp(11), a.dp(4), a.dp(11), a.dp(4));
        GradientDrawable metaPillBg = new GradientDrawable();
        metaPillBg.setColor(0x18ffffff);
        metaPillBg.setCornerRadius(a.dp(12));
        tvHeaderMeta.setBackground(metaPillBg);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-2, -2);
        metaLp.leftMargin = a.dp(10);
        rightHeader.addView(tvHeaderMeta, metaLp);
        right.addView(rightHeader, new LinearLayout.LayoutParams(-1, -2));

        // Search loading animation intentionally removed for clean minimal UI
        tvSearchBeam = null;

        // Horizontal Source Filter Pills
        filterScrollView = new HorizontalScrollView(a);
        filterScrollView.setTag("search-source-scroll");
        filterScrollView.setHorizontalScrollBarEnabled(false);
        filterScrollView.setFocusable(false);
        filterScrollView.setFocusableInTouchMode(false);
        filterScrollView.setClipChildren(true);
        filterScrollView.setClipToPadding(true);
        sourceFilters = a.row();
        sourceFilters.setGravity(Gravity.CENTER_VERTICAL);
        sourceFilters.setClipChildren(false);
        sourceFilters.setClipToPadding(false);
        sourceFilters.setPadding(a.dp(4), a.dp(4), a.dp(8), a.dp(4));
        filterScrollView.addView(sourceFilters);
        filterScrollView.setVisibility(View.GONE);
        LinearLayout.LayoutParams filterScrollLp = new LinearLayout.LayoutParams(-1, filterBarH);
        filterScrollLp.topMargin = filterBarTop;
        right.addView(filterScrollView, filterScrollLp);

        // Status line
        status = a.text("输入关键词，搜索已启用的片源", 12, TEXT_MUTED);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setIncludeFontPadding(false);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-1, -2);
        statusLp.topMargin = a.dp(2);
        statusLp.bottomMargin = a.dp(3);
        right.addView(status, statusLp);

        // Title Suggestions (public mode only, honors acceptsTitleSuggestions)
        suggestionScroll = new HorizontalScrollView(a);
        suggestionScroll.setTag("search-title-suggestions");
        suggestionScroll.setHorizontalScrollBarEnabled(false);
        suggestionScroll.setFocusable(false);
        suggestionScroll.setFocusableInTouchMode(false);
        suggestionScroll.setClipChildren(true);
        suggestionScroll.setClipToPadding(true);
        titleSuggestions = a.row();
        titleSuggestions.setGravity(Gravity.CENTER_VERTICAL);
        titleSuggestions.setClipChildren(false);
        titleSuggestions.setClipToPadding(false);
        titleSuggestions.setPadding(a.dp(4), a.dp(3), a.dp(8), a.dp(3));
        suggestionScroll.addView(titleSuggestions);
        suggestionScroll.setVisibility(View.GONE);
        LinearLayout.LayoutParams sugLp = new LinearLayout.LayoutParams(-1, sugBarH);
        sugLp.topMargin = a.dp(2);
        sugLp.bottomMargin = sugBarBottom;
        right.addView(suggestionScroll, sugLp);

        // Result Body container (also referenced by IME suspension/resume slice!)
        resultBody = a.vertical();
        resultBody.setClipChildren(false);
        resultBody.setClipToPadding(false);
        right.addView(resultBody, new LinearLayout.LayoutParams(-1, 0, 1));

        // 1) Recent Searches + Trending Recommendations Scroll Container (empty query state)
        tvRecentScroll = new TvScrollView(a);
        tvRecentScroll.setFocusFrameEnabled(false);
        tvRecentScroll.setTag("tv-search-discover-scroll");
        tvRecentScroll.setVerticalScrollBarEnabled(false);
        tvRecentScroll.setFocusable(false);
        tvRecentScroll.setFocusableInTouchMode(false);
        tvRecentScroll.setClipChildren(true);
        tvRecentScroll.setClipToPadding(false);
        tvRecentContainer = a.vertical();
        tvRecentContainer.setClipChildren(false);
        tvRecentContainer.setClipToPadding(false);
        tvRecentContainer.setPadding(a.dp(2), a.dp(6), a.dp(4), a.dp(10));
        tvRecentScroll.addView(tvRecentContainer, new ScrollView.LayoutParams(-1, -2));
        resultBody.addView(tvRecentScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        // 2) State container (searching / empty / all-fail / per-source
        // error)
        tvStateContainer = a.vertical();
        tvStateContainer.setClipChildren(false);
        tvStateContainer.setClipToPadding(false);
        tvStateContainer.setPadding(a.dp(16), a.dp(18), a.dp(16), a.dp(18));
        GradientDrawable stateCardBg = new GradientDrawable();
        stateCardBg.setColor(BG_PANEL);
        stateCardBg.setCornerRadius(a.dp(14));
        tvStateContainer.setBackground(stateCardBg);
        emptyResult = a.text("", 14, TEXT_SECONDARY);
        emptyResult.setLineSpacing(a.dp(4), 1f);
        tvStateContainer.addView(emptyResult, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout stateActions = a.row();
        stateActions.setGravity(Gravity.CENTER_VERTICAL);
        stateActions.setClipChildren(false);
        stateActions.setClipToPadding(false);
        LinearLayout.LayoutParams stateActLp = new LinearLayout.LayoutParams(-1, -2);
        stateActLp.topMargin = a.dp(14);
        tvStateContainer.addView(stateActions, stateActLp);

        retryAllBtn =
                makeTvActionPill(
                        "重试全部来源",
                        "search-retry-all",
                        true,
                        () -> submitInternal(false, activeFilter, true));
        retryAllBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams raLp = new LinearLayout.LayoutParams(-2, a.dp(38));
        raLp.rightMargin = a.dp(10);
        stateActions.addView(retryAllBtn, raLp);

        retrySource = makeTvActionPill("重新搜索此源", "search-retry-source", false, this::retrySelected);
        retrySource.setVisibility(View.GONE);
        stateActions.addView(retrySource, new LinearLayout.LayoutParams(-2, a.dp(38)));

        tvStateContainer.setVisibility(View.GONE);
        LinearLayout.LayoutParams stateWrapLp = new LinearLayout.LayoutParams(-1, -2);
        stateWrapLp.topMargin = a.dp(8);
        resultBody.addView(tvStateContainer, stateWrapLp);

        // 3) RecyclerView 2:3 Poster Wall (DiffUtil incremental updates, zero flash, zero focus
        // steal)
        tvResultRecycler = new RecyclerView(a);
        tvResultRecycler.setTag("tv-search-results-wall");
        tvResultRecycler.setHasFixedSize(true);
        tvResultRecycler.setItemViewCacheSize(8);
        tvResultRecycler.setClipToPadding(false);
        tvResultRecycler.setClipChildren(false);
        tvResultRecycler.setItemAnimator(null);
        tvResultRecycler.setOverScrollMode(View.OVER_SCROLL_NEVER);
        tvResultRecycler.setPadding(a.dp(12), a.dp(14), a.dp(12), a.dp(14));
        tvResultLayout = new GridLayoutManager(a, columns);
        tvResultLayout.setSpanSizeLookup(
                new GridLayoutManager.SpanSizeLookup() {
                    @Override
                    public int getSpanSize(int position) {
                        return 1;
                    }
                });
        tvResultRecycler.setLayoutManager(tvResultLayout);
        tvResultAdapter = new TvSearchPosterAdapter(this);
        tvResultRecycler.setAdapter(tvResultAdapter);
        tvResultRecycler.setVisibility(View.GONE);
        resultBody.addView(tvResultRecycler, new LinearLayout.LayoutParams(-1, 0, 1));

        // 4) Compact Footer Bar (Load more / pagination / cap hint)
        tvFooterRow = a.row();
        tvFooterRow.setGravity(Gravity.CENTER_VERTICAL);
        tvFooterRow.setClipChildren(false);
        tvFooterRow.setClipToPadding(false);
        tvFooterRow.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(2));
        moreResults =
                makeTvActionPill(
                        "读取来源更多结果", "search-more-results", false, () -> triggerMoreResults());
        moreResults.setVisibility(View.GONE);
        LinearLayout.LayoutParams mrLp =
                new LinearLayout.LayoutParams(-2, a.dp(fontScale > 1.15f ? 32 : 36));
        mrLp.rightMargin = a.dp(12);
        tvFooterRow.addView(moreResults, mrLp);

        resultHint = a.text("", 14f, TEXT_MUTED);
        resultHint.setSingleLine(true);
        resultHint.setEllipsize(TextUtils.TruncateAt.END);
        resultHint.setVisibility(View.GONE);
        tvFooterRow.addView(resultHint, new LinearLayout.LayoutParams(0, -2, 1));
        tvFooterRow.setVisibility(View.GONE);
        resultBody.addView(tvFooterRow, new LinearLayout.LayoutParams(-1, -2));

        resultScroll = null;

        if (!a.privateMode) {
            HotTitleCatalog.ensureLoadedAsync(
                    a,
                    () -> {
                        if (current() && !a.privateMode) {
                            boolean blank =
                                    keyboard == null
                                            || TvSearchMatcher.isBlankQuery(keyboard.query());
                            if (blank && focusedTag(tvLeftSuggestions) != null) return;
                            suggestedQuery = null;
                            updateTitleSuggestions();
                        }
                    });
            TvCuratedHome.loadAsync(
                    a,
                    catalog -> {
                        if (current()
                                && !a.privateMode
                                && catalog != null
                                && catalog.live
                                && submitted.isEmpty()) {
                            if (tvRecentContainer != null
                                    && tvRecentContainer.getVisibility() == View.VISIBLE
                                    && focusedTag(tvRecentContainer) == null) {
                                showTvHistory();
                            }
                            if (keyboard != null
                                    && TvSearchMatcher.isBlankQuery(keyboard.query())
                                    && focusedTag(tvLeftSuggestions) == null) {
                                populateTvDefaultLeftSuggestions();
                            }
                        }
                    });
        }
        rebuildKeys();
        updateResultHeader();
        if (reuse) {
            edited = TvSearchMatcher.isBlankQuery(restored) ? "" : restored.trim();
            changed();
            restoringResults = true;
            renderFilters();
            renderResults();
            status.setText("已恢复上次搜索结果 · " + matched + " 个来源有结果");
        } else {
            changed();
            showHistory();
            if (searchAgain && !TvSearchMatcher.isBlankQuery(restored)) submit();
        }
        if (restoredCandidatePage != 0) {
            candidatePage = restoredCandidatePage;
            renderCandidates();
        }
        if (tvLeftCollapsed) {
            Button tab = filterButtons.get(activeFilter);
            if (tab == null) tab = filterButtons.get("");
            a.tvInitialFocus = (tab != null && tab.isShown()) ? tab : input;
        } else {
            a.tvInitialFocus = input;
        }
    }



    private EditText createSearchEditText(boolean tvStyle) {
        EditText field =
                new EditText(a, null, 0) {
                    @Override
                    public android.view.inputmethod.InputConnection onCreateInputConnection(
                            android.view.inputmethod.EditorInfo info) {
                        android.view.inputmethod.InputConnection base =
                                super.onCreateInputConnection(info);
                        if (base == null) return null;
                        final EditText owner = this;
                        return new android.view.inputmethod.InputConnectionWrapper(base, false) {
                            private boolean edit(ImeEdit change) {
                                if (!current() || !imeActive || input != owner) return false;
                                imeConnectionDepth++;
                                try {
                                    return change.run();
                                } finally {
                                    imeConnectionDepth--;
                                    captureImeUpdate();
                                }
                            }

                            @Override
                            public boolean setComposingText(CharSequence text, int cursor) {
                                return edit(() -> super.setComposingText(text, cursor));
                            }

                            @Override
                            public boolean setComposingRegion(int start, int end) {
                                return edit(() -> super.setComposingRegion(start, end));
                            }

                            @Override
                            public boolean commitText(CharSequence text, int cursor) {
                                return edit(() -> super.commitText(text, cursor));
                            }

                            @Override
                            public boolean finishComposingText() {
                                return edit(() -> super.finishComposingText());
                            }

                            @Override
                            public boolean setSelection(int start, int end) {
                                return edit(() -> super.setSelection(start, end));
                            }

                            @Override
                            public boolean deleteSurroundingText(int before, int after) {
                                return edit(() -> super.deleteSurroundingText(before, after));
                            }
                        };
                    }

                    @Override
                    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_BACK && imeActive) {
                            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                                finishSystemIme(false);
                                hideSystemIme();
                                setCursorVisible(false);
                                setShowSoftInputOnFocus(false);
                            }
                            return true;
                        }
                        return super.onKeyPreIme(keyCode, event);
                    }

                    @Override
                    public boolean onKeyDown(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                && !imeActive
                                && tvLeftSuggestionScroll != null
                                && tvLeftSuggestionScroll.isShown()
                                && tvLeftSuggestions.getChildCount() > 0
                                && tvLeftSuggestions.getChildAt(0).requestFocus()) return true;
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            if (event.getRepeatCount() == 0) {
                                performClick();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                                || (!imeActive
                                        && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))) {
                            return false;
                        }
                        return super.onKeyDown(keyCode, event);
                    }

                    @Override
                    public boolean onKeyUp(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                                || (!imeActive
                                        && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))) {
                            return false;
                        }
                        return super.onKeyUp(keyCode, event);
                    }
                };
        field.setTextSize(tvStyle ? 14.5f : 18);
        field.setTextColor(TEXT_PRIMARY);
        field.setHintTextColor(TEXT_MUTED);
        field.setHint(tvStyle ? "输入片名 · 双击输入法" : "输入片名…（双击调出输入法）");
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setIncludeFontPadding(false);
        field.setTag("primary");
        field.setContentDescription("搜索内容");
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        field.setShowSoftInputOnFocus(false);
        field.setCursorVisible(false);
        field.setEllipsize(tvStyle ? TextUtils.TruncateAt.END : TextUtils.TruncateAt.START);
        field.setPadding(
                tvStyle ? a.dp(2) : a.dp(12),
                tvStyle ? 0 : a.dp(6),
                tvStyle ? a.dp(2) : a.dp(10),
                tvStyle ? 0 : a.dp(6));
        field.setBackground(tvStyle ? null : a.bg(0xff29292e, 10));
        UiCompat.setDefaultFocusHighlightEnabled(field, false);
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.setClickable(true);
        final int capsuleFocusStrokePx = Math.max(2, a.dp(1.8f));
        if (tvStyle && tvInputCapsule != null) {
            tvInputCapsuleSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            tvInputCapsule,
                            1.022f,
                            p -> {
                                if (tvInputCapsuleBg != null) {
                                    tvInputCapsuleBg.setColor(
                                            FocusMotion.lerpColor(BG_FIELD, BG_FIELD_FOCUS, p));
                                    tvInputCapsuleBg.setStroke(
                                            p > 0.25f ? capsuleFocusStrokePx : 0,
                                            FocusMotion.lerpColor(
                                                    Color.TRANSPARENT, TvV17Theme.FOCUS, p));
                                }
                                tvSearchGlyphFocusProgress = p;
                                if (tvSearchGlyph != null) tvSearchGlyph.invalidate();
                            });
        }
        field.setOnFocusChangeListener(
                (v, f) -> {
                    if (f) lastLeftFocusTag = "primary";
                    if (!f && imeActive) {
                        finishSystemIme(false);
                        field.setCursorVisible(false);
                        field.setShowSoftInputOnFocus(false);
                        hideSystemIme();
                    }
                    if (tvStyle) {
                        if (tvInputCapsuleSpring != null) {
                            tvInputCapsuleSpring.setFocused(f);
                        } else {
                            if (tvInputCapsuleBg != null) {
                                tvInputCapsuleBg.setColor(f ? BG_FIELD_FOCUS : BG_FIELD);
                                tvInputCapsuleBg.setStroke(
                                        f ? capsuleFocusStrokePx : 0,
                                        f ? TvV17Theme.FOCUS : Color.TRANSPARENT);
                            }
                            if (tvSearchGlyph != null) tvSearchGlyph.invalidate();
                        }
                    } else {
                        FocusMotion.style(
                                a,
                                field,
                                f,
                                0xff29292e,
                                0xff35353e,
                                10,
                                MainActivity.WHITE,
                                MainActivity.WHITE,
                                true,
                                1.01f);
                    }
                });
        field.setOnClickListener(v -> handleInputClick());
        field.setOnEditorActionListener(
                (v, actionId, event) -> {
                    finishSystemIme(true);
                    hideSystemIme();
                    submit();
                    return true;
                });
        field.addTextChangedListener(
                new android.text.TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(android.text.Editable s) {
                        if (!current() || syncingInput || keyboard == null) return;
                        syncSearchInputEllipsize();
                        if (imeActive) {
                            if (imeConnectionDepth == 0) {
                                if (pendingImeRead != null) a.ui.removeCallbacks(pendingImeRead);
                                pendingImeRead =
                                        () -> {
                                            pendingImeRead = null;
                                            captureImeUpdate();
                                        };
                                a.ui.post(pendingImeRead);
                            }
                            return;
                        } else {
                            imeDraft.clear();
                            keyboard.set(s == null ? "" : s.toString());
                        }
                        updateAfterImeInput();
                    }
                });
        field.setOnKeyListener((v, key, event) -> physicalKey(key, event));
        if (tvStyle && android.os.Build.VERSION.SDK_INT >= 21) {
            field.setShowSoftInputOnFocus(false);
        }
        return field;
    }

    Button makeTvActionPill(
            String label, final String tag, final boolean primary, final Runnable action) {
        final Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setContentDescription(label);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setMinWidth(a.dp(92));
        b.setMinimumWidth(a.dp(92));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(14);
        b.setTypeface(null, Typeface.BOLD);
        b.setPadding(a.dp(16), 0, a.dp(16), 0);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(10));
        bg.setColor(primary ? BG_FILTER_SELECTED : BG_FILTER);
        b.setBackground(bg);
        b.setTextColor(TEXT_PRIMARY);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setClickable(true);
        b.setOnClickListener(
                v -> {
                    if (current()) action.run();
                });
        final int restFill = primary ? BG_FILTER_SELECTED : BG_FILTER;
        final FocusMotion.SpringHandle pillSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.04f,
                        p -> {
                            bg.setColor(FocusMotion.lerpColor(restFill, TvV17Theme.FOCUS, p));
                            b.setTextColor(FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        b.setOnFocusChangeListener((v, focused) -> pillSpring.setFocused(focused));
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (b == retryAllBtn || b == retrySource || b == moreResults) {
                            return restoreLeftFocus();
                        }
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        if (b == moreResults
                                && tvResultRecycler != null
                                && tvResultRecycler.getVisibility() == View.VISIBLE
                                && tvResultAdapter != null
                                && tvResultAdapter.getItemCount() > 0) {
                            focusCardAt(tvResultAdapter.getItemCount() - 1);
                            return true;
                        }
                        if (b == retryAllBtn || b == retrySource) {
                            return focusActiveFilterPill();
                        }
                    }
                    return false;
                });
        return b;
    }

    private void addTvCommandButton(
            LinearLayout row,
            String label,
            final String tag,
            final boolean accent,
            int fixedW,
            int heightPx,
            final Runnable action) {
        final Button b = new Button(a);
        b.setText(label);
        b.setTag(tag);
        b.setContentDescription(label);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(14f);
        b.setTypeface(null, accent ? Typeface.BOLD : Typeface.NORMAL);
        b.setPadding(a.dp(2), 0, a.dp(2), 0);
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            b.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
            b.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        }
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(8));
        bg.setColor(accent ? BG_FILTER_SELECTED : BG_KEY);
        b.setBackground(bg);
        b.setTextColor(TEXT_PRIMARY);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setClickable(true);
        b.setOnClickListener(
                v -> {
                    if (!current()) return;
                    if ("search-clear".equals(tag)) imeDraft.clear();
                    if (imeDraft.composing()) {
                        a.toast("输入法文字尚未确认，请双击输入框继续或取消");
                        return;
                    }
                    action.run();
                });
        final int restFill = accent ? BG_FILTER_SELECTED : BG_KEY;
        final FocusMotion.SpringHandle cmdSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.042f,
                        p -> {
                            bg.setColor(FocusMotion.lerpColor(restFill, TvV17Theme.FOCUS, p));
                            b.setTextColor(FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p));
                        });
        b.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus) lastLeftFocusTag = tag;
                    cmdSpring.setFocused(focus);
                });
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (accent
                            && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            && event.getAction() == KeyEvent.ACTION_DOWN) {
                        return focusRightFromLeft();
                    }
                    return physicalKey(keyCode, event);
                });
        int halfGapPx =
                tvLeftMetrics != null ? Math.max(1, a.dp(tvLeftMetrics.cmdGapHDp / 2f)) : a.dp(3);
        LinearLayout.LayoutParams lp =
                fixedW > 0
                        ? new LinearLayout.LayoutParams(fixedW, heightPx)
                        : new LinearLayout.LayoutParams(0, heightPx, 1f);
        lp.setMargins(halfGapPx, 0, halfGapPx, 0);
        row.addView(b, lp);
    }

    static boolean shouldAutoCollapseLeftPanelOnSubmit(
            boolean tvDevice, boolean remember, boolean focusFirstOnResult, boolean hasQuery) {
        return KinoUiLayoutPolicy.shouldAutoCollapseLeftPanelOnSubmit(
                tvDevice, remember, focusFirstOnResult, hasQuery);
    }

    static boolean shouldAutoCollapseOnFocusLeaveKeyboard(
            boolean tvDevice,
            boolean alreadyCollapsed,
            boolean oldInLeftPanel,
            boolean newInRightPanel) {
        return KinoUiLayoutPolicy.shouldAutoCollapseOnFocusLeaveKeyboard(
                tvDevice, alreadyCollapsed, oldInLeftPanel, newInRightPanel);
    }

    static boolean shouldAutoExpandOnLeftBoundary(
            boolean tvDevice, boolean leftCollapsed, boolean atLeftBoundary) {
        return KinoUiLayoutPolicy.shouldAutoExpandOnLeftBoundary(
                tvDevice, leftCollapsed, atLeftBoundary);
    }

    static boolean shouldFocusRightFromLeftPanelBoundary(
            boolean tvDevice,
            boolean leftCollapsed,
            boolean imeEditingInput,
            boolean hasSameRowRightSiblingInLeftPanel) {
        return KinoUiLayoutPolicy.shouldFocusRightFromLeftPanelBoundary(
                tvDevice, leftCollapsed, imeEditingInput, hasSameRowRightSiblingInLeftPanel);
    }

    static boolean rectanglesShareRow(int aTop, int aBottom, int bTop, int bBottom) {
        return KinoUiLayoutPolicy.rectanglesShareRow(aTop, aBottom, bTop, bBottom);
    }

    private static boolean isSameRowRightNeighbor(ViewGroup container, View focused, View cand) {
        return KinoSearchPaneController.isSameRowRightNeighbor(container, focused, cand);
    }

    private static boolean isSameRowLeftNeighbor(ViewGroup container, View focused, View cand) {
        return KinoSearchPaneController.isSameRowLeftNeighbor(container, focused, cand);
    }

    private void syncSearchInputEllipsize() {
        KinoSearchPaneController.syncSearchInputEllipsize(this);
    }

    private void recomputeTvPosterWallMetrics(float activeRightWidthDp) {
        KinoSearchPaneController.recomputeTvPosterWallMetrics(this, activeRightWidthDp);
    }

    static boolean isFocusInside(ViewGroup group, View focus) {
        return KinoSearchPaneController.isFocusInside(group, focus);
    }

    private void observePaneFocus(FrameLayout split, ViewGroup left, ViewGroup right) {
        KinoSearchPaneController.observePaneFocus(this, split, left, right);
    }

    private void layoutPaneProgress(float progress) {
        KinoSearchPaneController.layoutPaneProgress(this, progress);
    }

    private void finishPaneMotion() {
        KinoSearchPaneController.finishPaneMotion(this);
    }

    private void collapseLeftPanel() {
        KinoSearchPaneController.collapseLeftPanel(this);
    }

    void expandLeftPanel(boolean restoreFocus) {
        KinoSearchPaneController.expandLeftPanel(this, restoreFocus);
    }

    void focusRightPaneForSearch() {
        KinoSearchPaneController.focusRightPaneForSearch(this);
    }

    boolean focusActiveFilterPill() {
        return KinoSearchPaneController.focusActiveFilterPill(this);
    }

    void scrollFilterPillIntoView(final Button tab) {
        KinoSearchPaneController.scrollFilterPillIntoView(this, tab);
    }

    private void hideCollapseReminderBubble(boolean animate) {
        KinoSearchPaneController.hideCollapseReminderBubble(this, animate);
    }

    boolean focusRightFromLeft() {
        return KinoSearchPaneController.focusRightFromLeft(this);
    }

    static View findFirstDiscoverCard(View root) {
        return KinoSearchPaneController.findFirstDiscoverCard(root);
    }

    boolean restoreLeftFocus() {
        return KinoSearchPaneController.restoreLeftFocus(this);
    }

    static View findFirstFocusable(View root) {
        return KinoSearchPaneController.findFirstFocusable(root);
    }

    boolean contextMatches() {
        return pageContext != null
                && pageContext.matches(a.config, a.privateMode, a.engineEpoch)
                && (searchMultiSourceRev == 0L || searchMultiSourceRev == a.multiSourceRevision());
    }

    boolean current() {
        return !closed
                && !a.isFinishing()
                && !a.switchingPrivacy
                && pageTicket == a.generation
                && contextMatches();
    }

    static void trimMemory(int level) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
                || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            cache = null;
        }
    }

    static void invalidateContext(MainActivity activity) {
        TvSearchContext.revokeAll();
        cache = null;
        activity.ui.removeCallbacks(activity.learnPendingTitles);
        activity.pendingTitles.clear();
        if (activity.searchScreen != null) activity.searchScreen.discardContext();
    }

    void deferPendingPhoneticLearn() {
        if (a.ui != null && !a.pendingTitles.isEmpty()) {
            a.ui.removeCallbacks(a.learnPendingTitles);
            a.ui.postDelayed(a.learnPendingTitles, 3000L);
        }
    }

    void learnSearchTitlesDeferred(List<Cms.Video> videos) {
        if (videos == null || videos.isEmpty()) return;
        a.learnTitles(videos);
        deferPendingPhoneticLearn();
    }

    private void discardContext() {
        close();
        retainedRoot = null;
        retainedBody = null;
        tvCollapseBubble = null;
        tvLeftCollapsed = false;
        searchMultiSourceRev = 0L;
        contextDiscarded = true;
        submitted = edited = activeFilter = "";
        keyboard = null;
        imeDraft.clear();
        if (input != null) input.setText("");
        if (composition != null) composition.setText("");
        if (tvResultAdapter != null) tvResultAdapter.clearAll();
        if (resultBody != null && !a.isTvDevice()) resultBody.removeAllViews();
        if (sourceFilters != null) sourceFilters.removeAllViews();
        results.clear();
        searchSites.clear();
        sourceScroll.clear();
        sourceLimits.clear();
        sourceScrollPos.clear();
        sourceScrollOffset.clear();
        sourceFocus.clear();
        filterButtons.clear();
        filterBgs.clear();
        filterNames.clear();
        renderedFilterLabels.clear();
        renderedFilterStates.clear();
        globalBudgetCapped = false;
        cacheDirty = false;
        shownLimit = a.isTvDevice() ? TV_INITIAL_SHOWN_LIMIT : Integer.MAX_VALUE;
        savedResultScroll = 0;
        savedRecyclerPos = 0;
        savedRecyclerOffset = 0;
    }

    void cacheResults() {
        if (contextMatches() && !a.privateMode && !submitted.isEmpty() && !results.isEmpty()) {
            cache = new Snapshot(this);
            cacheDirty = false;
            lastCacheSnapshotMs = android.os.SystemClock.elapsedRealtime();
        }
    }

    void maybeCacheResults(boolean force) {
        if (!contextMatches() || a.privateMode || submitted.isEmpty() || results.isEmpty()) return;
        long now = android.os.SystemClock.elapsedRealtime();
        if (force
                || (cacheDirty
                        && (lastCacheSnapshotMs == 0L || now - lastCacheSnapshotMs >= 1500L))) {
            cacheResults();
        }
    }

    int retainedVideoCount() {
        int count = 0;
        for (SourceResult r : results.values()) {
            if (r != null && r.videos != null) count += r.videos.size();
        }
        return count;
    }

    private Button createKeyboardMatchModeToggle(final LinearLayout row) {
        final Button b = new Button(a);
        b.setText(exactMatchMode ? "精确搜索" : "模糊搜索");
        b.setTag("search-match-mode");
        b.setContentDescription("切换精确搜索或模糊搜索");
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(11.5f);
        b.setPadding(a.dp(4), 0, a.dp(4), 0);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(7));
        b.setBackground(bg);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setOnClickListener(
                v -> {
                    if (!current()) return;
                    b.requestFocus();
                    setExactMatchMode(!exactMatchMode);
                });
        b.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) lastLeftFocusTag = "search-match-mode";
                    if (matchModeToggleSpring != null) matchModeToggleSpring.setFocused(focused);
                });
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN) {
                            View prev = row.getChildAt(row.indexOfChild(v) - 1);
                            if (prev != null && prev.isFocusable()) prev.requestFocus();
                        }
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN) {
                            focusRightFromLeft();
                        }
                        return true;
                    }
                    return physicalKey(keyCode, event);
                });
        final int strokePx = Math.max(1, a.dp(1.2f));
        matchModeToggleBg = bg;
        matchModeToggleSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.04f,
                        p -> {
                            boolean exact = exactMatchMode;
                            int baseFill = exact ? BG_FILTER_SELECTED : 0x1effffff;
                            int baseStroke = exact ? BORDER_FILTER_SELECTED : 0x26ffffff;
                            int baseText = exact ? TEXT_PRIMARY : 0xffd5dce8;
                            bg.setColor(FocusMotion.lerpColor(baseFill, TvV17Theme.FOCUS, p));
                            bg.setStroke(
                                    strokePx,
                                    FocusMotion.lerpColor(baseStroke, Color.TRANSPARENT, p));
                            b.setTextColor(FocusMotion.lerpColor(baseText, TEXT_ON_LIGHT, p));
                            b.setTypeface(
                                    null,
                                    (exact || p > 0.35f) ? Typeface.BOLD : Typeface.NORMAL);
                        });
        return b;
    }

    void refreshMatchModeButtons() {
        if (matchModeToggleBtn != null) {
            matchModeToggleBtn.setText(exactMatchMode ? "精确搜索" : "模糊搜索");
        }
        if (matchModeToggleSpring != null) {
            matchModeToggleSpring.refresh();
        }
    }

    void setExactMatchMode(boolean exact) {
        if (exactMatchMode == exact) {
            refreshMatchModeButtons();
            return;
        }
        exactMatchMode = exact;
        if (a != null && a.prefs != null) {
            a.prefs.edit().putBoolean(Prefs.SEARCH_EXACT_MATCH, exact).apply();
        }
        refreshMatchModeButtons();
        lastAllCountKey = "";
        shownLimit = a.isTvDevice() ? TV_INITIAL_SHOWN_LIMIT : Integer.MAX_VALUE;
        if (!submitted.isEmpty() && !results.isEmpty()) {
            recount();
            renderTvResults();
            updateFilterLabels();
            updateStatus(sourceCount);
            cacheResults();
        } else {
            updateResultHeader();
        }
    }

    void recount() {
        finished = results.size();
        failed = timedOut = busy = matched = 0;
        for (SourceResult result : results.values()) {
            if (result.outcome == SearchCoordinator.Outcome.RESULT
                    && result.videos != null
                    && !result.videos.isEmpty()) {
                if (submitted == null || submitted.isEmpty()) {
                    matched++;
                } else {
                    List<TvSearchMatcher.Hit> siteRaw =
                            TvSearchMatcher.sourceHits(
                                    Collections.singletonList(result), result.site.key);
                    if (!TvSearchMatcher.filterAndRankHits(siteRaw, submitted, exactMatchMode)
                            .isEmpty()) {
                        matched++;
                    }
                }
            }
            if (result.outcome == SearchCoordinator.Outcome.FAILED) failed++;
            if (result.outcome == SearchCoordinator.Outcome.TIMEOUT) timedOut++;
            if (result.outcome == SearchCoordinator.Outcome.BUSY) busy++;
        }
    }

    void modeButton(LinearLayout row, String title, PinyinKeyboardModel.Mode mode) {
        modeButton(row, title, mode, 0);
    }

    void modeButton(LinearLayout row, String title, PinyinKeyboardModel.Mode mode, int fixedW) {
        KinoSearchKeyboardController.modeButton(this, row, title, mode, fixedW);
    }

    Button keyButton(LinearLayout row, String label, String tag, Runnable action, float weight) {
        return keyButtonFixedWidth(row, label, tag, action, weight, 0);
    }

    Button keyButtonFixedWidth(
            LinearLayout row, String label, String tag, Runnable action, float weight, int fixedW) {
        return keyButtonFixedWidth(row, label, tag, action, weight, fixedW, false);
    }

    Button keyButtonFixedWidth(
            LinearLayout row,
            String label,
            final String tag,
            final Runnable action,
            float weight,
            int fixedW,
            final boolean gridKey) {
        return KinoSearchKeyboardController.keyButtonFixedWidth(
                this, row, label, tag, action, weight, fixedW, gridKey);
    }

    void rebuildKeys() {
        KinoSearchKeyboardController.rebuildKeys(this);
    }

    String modeLabel(PinyinKeyboardModel.Mode mode) {
        return KinoSearchKeyboardController.modeLabel(this, mode);
    }

    void handleInputClick() {
        if (!current()) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (TvV17SearchInput.isDoubleClick(lastInputClickMs, now)) {
            lastInputClickMs = 0L;
            if (pendingInputClick != null) {
                a.ui.removeCallbacks(pendingInputClick);
                pendingInputClick = null;
            }
            openSystemIme();
            return;
        }
        lastInputClickMs = now;
        if (pendingInputClick != null) a.ui.removeCallbacks(pendingInputClick);
        pendingInputClick =
                () -> {
                    pendingInputClick = null;
                    if (!current() || imeActive || !input.hasFocus()) return;
                    View first = a.root.findViewWithTag("search-key:a");
                    if (first != null) first.requestFocus();
                };
        a.ui.postDelayed(pendingInputClick, TvV17SearchInput.DOUBLE_CLICK_MS + 1);
    }

    static int safeSelectionIndex(int requested, int textLength) {
        return KinoUiLayoutPolicy.safeSelectionIndex(requested, textLength);
    }

    static int computeEffectiveSearchThreads(
            int requestedThreads, boolean tvDevice, boolean lowRamTv) {
        return KinoUiLayoutPolicy.computeEffectiveSearchThreads(
                requestedThreads, tvDevice, lowRamTv);
    }

    static boolean isLowRamMemoryClass(boolean lowRamFlag, int memoryClassMb, long maxHeapBytes) {
        return KinoUiLayoutPolicy.isLowRamMemoryClass(lowRamFlag, memoryClassMb, maxHeapBytes);
    }

    boolean isLowRamTv() {
        if (lowRamTvCached != null) return lowRamTvCached.booleanValue();
        boolean lowRamFlag = false;
        int memClassMb = 0;
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager)
                            a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            if (am != null) {
                lowRamFlag = am.isLowRamDevice();
                memClassMb = am.getMemoryClass();
            }
        } catch (Throwable ignored) {
        }
        boolean result =
                isLowRamMemoryClass(lowRamFlag, memClassMb, Runtime.getRuntime().maxMemory());
        lowRamTvCached = result;
        return result;
    }

    void openSystemIme() {
        if (!current() || input == null || keyboard == null) return;
        imeActive = true;
        imeDraft.open(keyboard);
        syncingInput = true;
        String currentText = imeDraft.text == null ? "" : imeDraft.text;
        android.text.Editable existingText = input.getText();
        if (!currentText.equals(existingText == null ? "" : existingText.toString())) {
            input.setText(currentText);
        }
        int actualLen = input.getText() == null ? 0 : input.getText().length();
        try {
            input.setSelection(safeSelectionIndex(imeDraft.selection, actualLen));
        } catch (Exception ignored) {
        }
        if (imeDraft.composing() && imeDraft.start >= 0 && imeDraft.end <= actualLen) {
            try {
                android.view.inputmethod.InputConnection connection =
                        input.onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                if (connection != null) {
                    connection.setComposingRegion(imeDraft.start, imeDraft.end);
                }
            } catch (Exception ignored) {
            }
        }
        syncingInput = false;
        input.setShowSoftInputOnFocus(true);
        input.setCursorVisible(true);
        input.requestFocus();
        try {
            a.getWindow()
                    .setSoftInputMode(
                            WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN);
        } catch (Exception ignored) {
        }
        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager)
                        a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            if (!imm.showSoftInput(
                    input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)) {
                imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_FORCED);
            }
        }
        if (composition != null) composition.setText("已调出电视输入法 · 可直接输入中文或拼音");
        syncTvPinyinBarVisibility();
    }

    void suspendForIme() {
        cancelSuggestions();
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        searchSerial++;
        cancelWork();
        edited = "";
        status.setText("输入法正在组词，确认后搜索");
        resultBody.setVisibility(View.INVISIBLE);
    }

    void readImeDraft() {
        if (!imeActive || keyboard == null || input == null || !contextMatches()) return;
        android.text.Editable value = input.getText();
        if (value == null) return;
        imeDraft.update(
                value.toString(),
                android.view.inputmethod.BaseInputConnection.getComposingSpanStart(value),
                android.view.inputmethod.BaseInputConnection.getComposingSpanEnd(value),
                input.getSelectionEnd(),
                keyboard);
    }

    void captureImeUpdate() {
        if (!current() || !imeActive || syncingInput || imeConnectionDepth != 0) return;
        if (pendingImeRead != null) {
            a.ui.removeCallbacks(pendingImeRead);
            pendingImeRead = null;
        }
        PinyinKeyboardModel.Snapshot previous = keyboard.snapshot();
        readImeDraft();
        if (imeDraft.composing()) suspendForIme();
        else updateAfterImeInput(!TvSearchImeState.sameKeyboard(previous, keyboard.snapshot()));
    }

    void finishSystemIme(boolean commit) {
        if (!imeActive || keyboard == null) return;
        readImeDraft();
        imeActive = false;
        boolean resetCandidates = commit || imeDraft.keyboardChanged(keyboard);
        if (commit) imeDraft.commit(keyboard);
        else imeDraft.close(keyboard);
        if (imeDraft.composing()) {
            suspendForIme();
            return;
        }
        changed(resetCandidates);
    }

    void hideSystemIme() {
        if (input == null) return;
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager)
                            a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    boolean physicalKey(int key, KeyEvent event) {
        if (!current()) return false;
        if (!imeActive && imeDraft.composing()) return false;
        if (imeActive && a.getCurrentFocus() == input) {
            if (key == KeyEvent.KEYCODE_SEARCH && event.getAction() == KeyEvent.ACTION_DOWN) {
                finishSystemIme(true);
                hideSystemIme();
                submit();
                return true;
            }
            return false;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
        if (key == KeyEvent.KEYCODE_DEL) {
            keyboard.backspace();
            changed();
            return true;
        }
        if (key == KeyEvent.KEYCODE_SPACE) {
            keyboard.space();
            changed();
            return true;
        }
        if (key == KeyEvent.KEYCODE_SEARCH) {
            submit();
            return true;
        }
        int unicode = event.getUnicodeChar();
        if (unicode >= 32
                && unicode < 127
                && key != KeyEvent.KEYCODE_DPAD_CENTER
                && key != KeyEvent.KEYCODE_ENTER) {
            keyboard.input(String.valueOf((char) unicode).toLowerCase(Locale.ROOT));
            changed();
            return true;
        }
        return false;
    }

    void changed() {
        changed(true);
    }

    void changed(boolean resetCandidates) {
        if (!current() || input == null || keyboard == null) return;
        String display =
                imeDraft.composing()
                        ? imeDraft.text
                        : keyboard.query().isEmpty()
                                ? ""
                                : keyboard.committed()
                                        + (keyboard.composition().isEmpty()
                                                ? ""
                                                : "  " + keyboard.composition());
        syncingInput = true;
        android.text.Editable currentInput = input.getText();
        if (!display.equals(currentInput == null ? "" : currentInput.toString())) {
            input.setText(display);
            int actualLen = input.getText() == null ? 0 : input.getText().length();
            try {
                input.setSelection(safeSelectionIndex(display.length(), actualLen));
            } catch (Exception ignored) {
            }
        }
        syncingInput = false;
        syncSearchInputEllipsize();
        updateAfterImeInput(resetCandidates);
    }

    private void syncTvPinyinBarVisibility() {
        KinoSearchKeyboardController.syncTvPinyinBarVisibility(this);
    }

    void updateAfterImeInput() {
        updateAfterImeInput(true);
    }

    void updateAfterImeInput(boolean resetCandidates) {
        if (!current() || keyboard == null || composition == null) return;
        if (imeDraft.composing()) {
            composition.setText("输入法文字未确认，双击继续输入");
            syncTvPinyinBarVisibility();
            suspendForIme();
            return;
        }
        resultBody.setVisibility(View.VISIBLE);
        composition.setText(
                keyboard.composition().isEmpty()
                        ? (keyboard.mode() == PinyinKeyboardModel.Mode.PINYIN
                                ? "输入拼音选候选字 · 双击输入框调系统输入法"
                                : "直接输入字母、数字或符号 · 双击调系统输入法")
                        : "拼音  " + keyboard.composition());
        syncTvPinyinBarVisibility();
        if (resetCandidates) candidatePage = 0;
        renderCandidates();
        updateTitleSuggestions();
        scheduleSearch();
    }

    void populateTvDefaultLeftSuggestions() {
        KinoSearchKeyboardController.populateTvDefaultLeftSuggestions(this);
    }

    void cancelSuggestions() {
        KinoSearchKeyboardController.cancelSuggestions(this);
    }

    void updateTitleSuggestions() {
        KinoSearchKeyboardController.updateTitleSuggestions(this);
    }

    boolean acceptsTitleSuggestions(int ticket, String query) {
        return current()
                && ticket == suggestionSerial
                && !a.privateMode
                && !imeDraft.composing()
                && keyboard != null
                && query.equals(keyboard.query().trim());
    }

    void renderCandidates() {
        KinoSearchKeyboardController.renderCandidates(this);
    }

    String predictedTitle = "", predictedFor = "";

    String effectiveSearchTerm() {
        if (keyboard == null) return "";
        if (keyboard.composition().isEmpty()) return keyboard.query().trim();
        if (!predictedTitle.isEmpty() && keyboard.query().trim().equals(predictedFor))
            return predictedTitle;
        List<PinyinKeyboardModel.Candidate> choices = keyboard.candidates();
        if (!choices.isEmpty()) return keyboard.committed() + choices.get(0).text;
        return keyboard.committed().trim();
    }

    void scheduleSearch() {
        if (!current() || keyboard == null || imeDraft.composing()) return;
        final String rawQuery = effectiveSearchTerm();
        String query = TvSearchMatcher.isBlankQuery(rawQuery) ? "" : rawQuery.trim();
        if (query.equals(edited)) return;
        edited = query;
        if (pendingSearch != null) a.ui.removeCallbacks(pendingSearch);
        pendingSearch = null;
        ++searchSerial;
        restoringResults = false;
        pendingPaginationFocus = false;
        cancelWork();
        if (!query.equals(submitted)) {
            cache = null;
            results.clear();
            searchSites.clear();
            sourceScroll.clear();
            sourceFocus.clear();
            sourceLimits.clear();
            sourceScrollPos.clear();
            sourceScrollOffset.clear();
            clearCards();
            displayed.clear();
            displayedItems.clear();
            filterButtons.clear();
            filterBgs.clear();
            filterNames.clear();
            renderedFilterLabels.clear();
            renderedFilterStates.clear();
            globalBudgetCapped = false;
            cacheDirty = false;
            if (sourceFilters != null) sourceFilters.removeAllViews();
            if (filterScrollView != null) filterScrollView.setVisibility(View.GONE);
            if (tvResultAdapter != null) tvResultAdapter.clearAll();
            if (!a.isTvDevice() && resultBody != null) resultBody.removeAllViews();
            resultGrid = null;
        }
        if (query.isEmpty()) {
            submitted = "";
            results.clear();
            clearCards();
            displayed.clear();
            displayedItems.clear();
            filterButtons.clear();
            filterBgs.clear();
            filterNames.clear();
            renderedFilterLabels.clear();
            renderedFilterStates.clear();
            globalBudgetCapped = false;
            cacheDirty = false;
            if (sourceFilters != null) sourceFilters.removeAllViews();
            if (filterScrollView != null) filterScrollView.setVisibility(View.GONE);
            if (tvResultAdapter != null) tvResultAdapter.clearAll();
            if (!a.isTvDevice() && resultBody != null) resultBody.removeAllViews();
            resultGrid = null;
            updateResultHeader();
            if (status != null) {
                status.setText("输入关键词，搜索已启用的片源");
            }
            showHistory();
            if (tvLeftCollapsed) expandLeftPanel(true);
            return;
        }
        updateResultHeader();
        if (status != null) status.setText("正在联想搜索 · " + query);
        if (tvHeaderTitle != null) tvHeaderTitle.setText("正在搜索「" + query + "」");
        pendingSearch =
                () -> {
                    pendingSearch = null;
                    if (current() && keyboard != null) {
                        String cur = effectiveSearchTerm();
                        String trimmedCur = TvSearchMatcher.isBlankQuery(cur) ? "" : cur.trim();
                        if (query.equals(trimmedCur)) submit(false);
                    }
                };
        a.ui.postDelayed(pendingSearch, a.isTvDevice() ? 380L : 650L);
    }

    void submit() {
        submit(true);
    }

    static List<String> collectSearchableGroups(List<Cms.Site> sites) {
        return KinoUiLayoutPolicy.collectSearchableGroups(sites);
    }

    static List<Cms.Site> filterSitesByGroup(List<Cms.Site> sites, String group) {
        return KinoUiLayoutPolicy.filterSitesByGroup(sites, group);
    }

    String noSearchSourcesMessage() {
        return excludedBySourceCheck > 0
                ? "本组的 " + excludedBySourceCheck + " 个源均已跳过，可在「设置 → 片源与直播 → 搜索源核验」恢复。"
                : "没有可搜索来源，请先导入配置并启用来源扩展。";
    }

    List<Cms.Site> collectAvailableSearchSites() {
        return KinoSearchGroupAndHistory.collectAvailableSearchSites(a);
    }

    void refreshGroupScopeButton(List<Cms.Site> allAvailable) {
        KinoSearchGroupAndHistory.refreshGroupScopeButton(this, allAvailable);
    }

    private void chooseSearchGroup() {
        KinoSearchGroupAndHistory.chooseSearchGroup(this);
    }

    void submit(boolean remember) {
        submitInternal(remember, "", false);
    }

    void submitInternal(boolean remember, String preserveFilter, boolean focusFirstOnResult) {
        KinoSearchSubmitAndCoordinator.submitInternal(
                this, remember, preserveFilter, focusFirstOnResult);
    }

    void startSources(List<Cms.Site> sources, String query, int serial) {
        KinoSearchSubmitAndCoordinator.startSources(this, sources, query, serial);
    }

    List<Cms.Video> searchSource(Cms.Site site, String query) throws Exception {
        return SearchVariants.runVideos(
                query,
                Collections.singletonList(query),
                TvSearchMatcher.SOURCE_VIDEOS,
                term -> Cms.listing(a.engine(site).search(term, 1)).videos);
    }

    List<Cms.Video> firstPage(
            TvSearchContext context,
            Cms.Site site,
            String query,
            TvSearchBudget.BatchHandoff batches,
            int maxRetained)
            throws Exception {
                TvSearchPages pages =
                TvSearchPages.firstVideos(
                        query,
                        Collections.singletonList(query),
                        TvSearchMatcher.SOURCE_VIDEOS,
                        (term, page) -> fetchSearchPage(context, site, term, page),
                        maxRetained,
                        0);
        if (!batches.put(site.key, pages)) {
            return Collections.emptyList();
        }
        return pages.videos;
    }

    Cms.Listing fetchSearchPage(TvSearchContext context, Cms.Site site, String term, int page)
            throws Exception {
        return TvNativeCheckClient.fetchPage(a, context, site, term, page);
    }

    static boolean isAllTabBudgetExhausted(
            String activeFilter,
            int displayedCount,
            int retainedCount,
            int availableCount,
            int shownLimit,
            int globalCap) {
        if (activeFilter != null && !activeFilter.isEmpty()) return false;
        if (globalCap <= 0) return false;
        if (displayedCount >= globalCap) return true;
        return retainedCount >= globalCap && availableCount <= shownLimit;
    }

    static SourceResult selectNextPageSource(
            Map<String, SourceResult> results,
            String activeFilter,
            int displayedCount,
            int retainedCount,
            int availableCount,
            int shownLimit,
            int globalCap) {
        return KinoSearchLifecycleAndBudget.selectNextPageSource(
                results,
                activeFilter,
                displayedCount,
                retainedCount,
                availableCount,
                shownLimit,
                globalCap);
    }

    SourceResult nextPageSource() {
        return nextPageSource(collectCurrentRankedHits().size());
    }

    SourceResult nextPageSource(int availableCount) {
        int globalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv());
        return selectNextPageSource(
                results,
                activeFilter,
                displayed.size(),
                retainedVideoCount(),
                availableCount,
                shownLimit,
                globalCap);
    }

    boolean isCurrentAllTabBudgetExhausted(int availableCount) {
        int globalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv());
        return isAllTabBudgetExhausted(
                activeFilter,
                displayed.size(),
                retainedVideoCount(),
                availableCount,
                shownLimit,
                globalCap);
    }

    List<TvSearchBudget.ProtectedItem> protectedBudgetItems() {
        return KinoSearchLifecycleAndBudget.protectedBudgetItems(this);
    }

    String currentPaginationAnchorKey() {
        return KinoSearchLifecycleAndBudget.currentPaginationAnchorKey(this);
    }

    static int resolvePaginationFocusIndex(
            List<TvSearchMatcher.Hit> visible,
            Set<String> prevKeys,
            int targetIndex,
            String anchorKey) {
        return KinoSearchLifecycleAndBudget.resolvePaginationFocusIndex(
                visible, prevKeys, targetIndex, anchorKey);
    }

    void triggerMoreResults() {
        KinoSearchPaginationController.triggerMoreResults(this);
    }

    static boolean shouldApplyPaginationViewUpdate(
            String requestedFilter,
            String currentFilter,
            int requestedFilterSerial,
            int currentFilterSerial) {
        return KinoSearchPaginationController.shouldApplyPaginationViewUpdate(
                requestedFilter, currentFilter, requestedFilterSerial, currentFilterSerial);
    }

    void loadNextPage() {
        KinoSearchPaginationController.loadNextPage(this);
    }

    void retrySelected() {
        KinoSearchPaginationController.retrySelected(this);
    }

    boolean allSourcesFailed() {
        return KinoSearchLifecycleAndBudget.allSourcesFailed(this);
    }

    void updateResultHeader() {
        KinoSearchLifecycleAndBudget.updateResultHeader(this);
    }

    void updateStatus(int total) {
        KinoSearchLifecycleAndBudget.updateStatus(this, total);
    }

    void cancelWork() {
        KinoSearchLifecycleAndBudget.cancelWork(this);
    }

    void clearCards() {
        KinoSearchLifecycleAndBudget.clearCards(this);
    }

    void pruneEvictedCards() {
        KinoSearchLifecycleAndBudget.pruneEvictedCards(this);
    }

    void scheduleRender() {
        scheduleRender(false);
    }

    void scheduleRender(boolean immediate) {
        KinoSearchLifecycleAndBudget.scheduleRender(this, immediate);
    }

    int visibleSourceLimit = 25;
    Button moreSourcesButton;

    void renderFilters() {
        KinoSearchResultsController.renderFilters(this);
    }

    void addFilter(String label, final String key) {
        KinoSearchResultsController.addFilter(this, label, key);
    }

    void rememberSourcePosition() {
        KinoSearchResultsController.rememberSourcePosition(this);
    }

    void selectFilter(final String key) {
        KinoSearchResultsController.selectFilter(this, key);
    }

    boolean focusSelectedResultsInternal() {
        return KinoSearchResultsController.focusSelectedResultsInternal(this);
    }

    private void focusCardAt(final int position) {
        KinoSearchResultsController.focusCardAt(this, position);
    }

    List<TvSearchMatcher.Hit> collectCurrentRankedHits() {
        return KinoSearchResultsController.collectCurrentRankedHits(this);
    }

    void styleFilter(Button b, String key, boolean focused) {
        KinoSearchResultsController.styleFilter(this, b, key, focused);
    }

    boolean hasVerification() {
        return KinoSearchResultsController.hasVerification(this);
    }

    void updateFilterLabels() {
        KinoSearchResultsController.updateFilterLabels(this);
    }

    void resetGrid() {}

    void renderResults() {
        KinoSearchResultsController.renderTvResults(this);
    }

    void renderTvResults() {
        KinoSearchResultsController.renderTvResults(this);
    }

    String formatCardMeta(Cms.Video video, Cms.Site site) {
        return KinoSearchResultsController.formatCardMeta(video, site);
    }

    String formatNetdiskSpecLine(Cms.Video video) {
        return KinoSearchResultsController.formatNetdiskSpecLine(video);
    }

    LinearLayout makeCard(final Cms.Site site, final Cms.Video video) {
        return KinoSearchResultsController.makeCard(this, site, video);
    }

    String focusedTag(ViewGroup group) {
        return KinoSearchResultsController.focusedTag(this, group);
    }

    String clean(String title) {
        return KinoSearchResultsController.clean(title);
    }

    final Object qrLock = new Object();

    String ensureQrServer(boolean forceRefresh) throws Exception {
        return TvSearchDiscoverySupport.ensureQrServer(this, forceRefresh);
    }

    Bitmap createQrBitmap(String content, int sizePx) throws Exception {
        return TvSearchDiscoverySupport.createQrBitmap(this, content, sizePx);
    }

    void showQrDialog(boolean forceRefresh) {
        TvSearchDiscoverySupport.showQrDialog(this, forceRefresh);
    }

    void closeQrServer() {
        TvSearchDiscoverySupport.closeQrServer(this);
    }

    void showHistory() {
        TvSearchDiscoverySupport.showTvHistory(this);
    }

    private void showTvHistory() {
        TvSearchDiscoverySupport.showTvHistory(this);
    }

    List<Cms.Video> collectTvHotRecommendations() {
        return TvSearchDiscoverySupport.collectTvHotRecommendations(this);
    }

    List<String> history() {
        return KinoSearchGroupAndHistory.loadHistory(a, current());
    }

    void saveHistory(String query) {
        KinoSearchGroupAndHistory.saveHistory(a, current(), query);
    }

    private View buildTvSearchGlyph() {
        View glyph =
                new KinoTvSearchGlyphView(
                        a,
                        () ->
                                FocusMotion.lerpColor(
                                        TEXT_MUTED, TEXT_PRIMARY, tvSearchGlyphFocusProgress));
        glyph.setFocusable(false);
        glyph.setClickable(false);
        return glyph;
    }

    private View buildTvQrIconButton() {
        return KinoSearchGroupAndHistory.buildTvQrIconButton(this);
    }

    /**
     * Suspends background search/QR activity when pushing a child Detail screen above Search on TV
     * while keeping {@code retainedRoot} attached in {@code tvStage} for fast BACK resume.
     */
    void pauseForChildPage() {
        if (splitMotion != null) finishPaneMotion();
        hideCollapseReminderBubble(false);
        cancelSuggestions();
        if (imeActive && keyboard != null && contextMatches()) {
            readImeDraft();
            imeDraft.close(keyboard);
        }
        imeActive = false;
        if (pendingImeRead != null) {
            a.ui.removeCallbacks(pendingImeRead);
            pendingImeRead = null;
        }
        closed = true;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
        }
        qrDialog = null;
        TvQrInputHelper.dismissActive();
        closeQrServer();
        rememberSourcePosition();
        if (resultScroll != null) savedResultScroll = resultScroll.getScrollY();
        if (pendingInputClick != null) {
            a.ui.removeCallbacks(pendingInputClick);
            pendingInputClick = null;
        }
        hideSystemIme();
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        boolean hadPendingRender = pendingRender != null;
        searchSerial++;
        cancelWork();
        boolean unrendered = hasUnrenderedResults();
        resumeSyncNeeded = hadPendingRender || unrendered;
        resumeResultsSyncNeeded = hadPendingRender || unrendered;
        if (matched == 0 && busy > 0) {
            cache = null;
            return;
        }
        cacheResults();
    }

    @Override
    public void close() {
        if (splitMotion != null) finishPaneMotion();
        hideCollapseReminderBubble(false);
        tvCollapseBubble = null;
        retainedRoot = null;
        retainedBody = null;
        resumeSyncNeeded = false;
        resumeResultsSyncNeeded = false;
        cancelSuggestions();
        if (imeActive && keyboard != null && contextMatches()) {
            readImeDraft();
            imeDraft.close(keyboard);
        }
        imeActive = false;
        if (pendingImeRead != null) {
            a.ui.removeCallbacks(pendingImeRead);
            pendingImeRead = null;
        }
        closed = true;
        if (qrDialog != null && qrDialog.isShowing()) {
            qrDialog.dismiss();
        }
        qrDialog = null;
        TvQrInputHelper.dismissActive();
        closeQrServer();
        rememberSourcePosition();
        if (resultScroll != null) savedResultScroll = resultScroll.getScrollY();
        if (pendingInputClick != null) {
            a.ui.removeCallbacks(pendingInputClick);
            pendingInputClick = null;
        }
        hideSystemIme();
        if (pendingSearch != null) {
            a.ui.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
        clearCards();
        searchSerial++;
        cancelWork();
        if (contextMatches()
                && !submitted.isEmpty()
                && resultConfig == a.config
                && resultPrivateMode == a.privateMode) {
            for (Cms.Site site : searchSites)
                if (!results.containsKey(site.key)) {
                    results.put(
                            site.key,
                            new SourceResult(
                                    site, Collections.emptyList(), SearchCoordinator.Outcome.BUSY));
                    finished++;
                    busy++;
                }
        }
        cacheResults();
    }
}
