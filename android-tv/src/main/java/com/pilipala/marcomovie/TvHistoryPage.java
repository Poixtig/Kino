package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * TV Watch History page subsystem extracted from {@link CatalogScreen}: custom single-view
 * Canvas cards, theme/atlas prewarming, host/pool reuse, progressive row hydration, and
 * history entry management dialogs.
 */
final class TvHistoryPage {
    private TvHistoryPage() {}

    private static String formatHistoryDuration(int ms) {
        return KinoHistoryTextAndFormatSupport.formatHistoryDuration(ms);
    }

    static String formatRemainingShort(int remainingMs) {
        return KinoHistoryTextAndFormatSupport.formatRemainingShort(remainingMs);
    }

    static String historyProgressBadge(WatchHistory.Entry e) {
        return KinoHistoryTextAndFormatSupport.historyProgressBadge(e);
    }

    static String historyTimeSummary(WatchHistory.Entry e) {
        return KinoHistoryTextAndFormatSupport.historyTimeSummary(e);
    }

    private static void confirmClearHistory(MainActivity a) {
        KinoHistoryDialogAndEllipsizeSupport.confirmClearHistory(
                a, android.content.DialogInterface.BUTTON_NEGATIVE);
    }

    private static void manageHistoryEntry(MainActivity a, WatchHistory.Entry e) {
        KinoHistoryDialogAndEllipsizeSupport.manageHistoryEntry(a, e);
    }

    /**
     * Per-open timing breakdown captured on {@link #historyPage(MainActivity)} using monotonic
     * device time ({@link SystemClock#elapsedRealtimeNanos()}) so probes can separate card
     * creation, layout, poster binding, first frame draw, and first-card focusable readiness.
     */
    static final class HistoryOpenProfile {
        final long enterNs;
        long entriesReadNs;
        long headerDoneNs;
        long gridAttachNs;
        long firstPreDrawNs;
        long firstFramePostedNs;
        long firstCardFocusedNs;
        long firstCardFocusedMonoNs;
        String firstCardWindowIdentity = "";
        long createHoldersTotalNs;
        long bindHoldersTotalNs;
        long textMeasureTotalNs;
        long shaderApplyTotalNs;
        long posterCacheHitTotalNs;
        int entryCount;
        int holdersCreated;
        int holdersBound;
        int posterCacheHits;
        int posterDeferredCount;
        boolean reusedPool;
        boolean reusedHost;
        String firstCardTag = "";

        HistoryOpenProfile(long enterNs) {
            this.enterNs = enterNs;
        }
    }

    static volatile HistoryOpenProfile lastHistoryOpenProfile;

    static final class PreparedHistoryText {
        final String titleText;
        final String subText;
        final String epText;
        final float badgeTextW;
        final String progText;
        final String contentDesc;

        PreparedHistoryText(
                String titleText,
                String subText,
                String epText,
                float badgeTextW,
                String progText,
                String contentDesc) {
            this.titleText = titleText;
            this.subText = subText;
            this.epText = epText;
            this.badgeTextW = badgeTextW;
            this.progText = progText;
            this.contentDesc = contentDesc;
        }
    }

    private static final android.util.LruCache<String, PreparedHistoryText> PREPARED_TEXT_CACHE =
            new android.util.LruCache<>(160);

    private static final Object THEME_LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicBoolean PREWARM_IN_FLIGHT =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Single lightweight leaf view for TV History header (replaces 3 TextViews + 2-pass
     * LinearLayout).
     */
    private static final class TvHistoryHeaderView extends View {
        private final TvHistoryGridSupport.TvHistoryCardTheme t;
        private String summaryText = "";

        TvHistoryHeaderView(MainActivity a, TvHistoryGridSupport.TvHistoryCardTheme theme) {
            super(a);
            this.t = theme;
        }

        void setSummaryText(String text) {
            String next = text == null ? "" : text;
            if (!next.equals(summaryText)) {
                summaryText = next;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawText("观看历史", 0f, t.headerTitleBaseline, t.headerTitlePaint);
            if (!summaryText.isEmpty()) {
                canvas.drawText(
                        summaryText,
                        t.headerSummaryLeft,
                        t.headerSummaryBaseline,
                        t.headerSummaryPaint);
            }
        }
    }

    static final class TvHistoryPageHost {
        final FrameLayout root;
        final LinearLayout body;
        final TvHistoryHeaderView headerView;
        final RecyclerView grid;
        final GridLayoutManager lm;
        final TvHistoryGridSupport.TvHistoryGridAdapter adapter;
        final RecyclerView.RecycledViewPool pool;
        final TvHistoryGridSupport.TvHistoryCardTheme theme;
        final int columns;
        final Runnable attachHeaderActions;
        boolean headerActionsAttached;
        boolean layoutWatcherAttached;
        String lastFingerprint = "";

        TvHistoryPageHost(
                FrameLayout root,
                LinearLayout body,
                TvHistoryHeaderView headerView,
                Runnable attachHeaderActions,
                RecyclerView grid,
                GridLayoutManager lm,
                TvHistoryGridSupport.TvHistoryGridAdapter adapter,
                RecyclerView.RecycledViewPool pool,
                TvHistoryGridSupport.TvHistoryCardTheme theme,
                int columns) {
            this.root = root;
            this.body = body;
            this.headerView = headerView;
            this.attachHeaderActions = attachHeaderActions;
            this.grid = grid;
            this.lm = lm;
            this.adapter = adapter;
            this.pool = pool;
            this.theme = theme;
            this.columns = columns;
        }

        void ensureHeaderActionsDeferred(MainActivity a) {
            if (headerActionsAttached || attachHeaderActions == null || root == null) return;
            headerActionsAttached = true;
            root.postDelayed(
                    () -> {
                        if (!a.isFinishing()
                                && !a.isDestroyed()) {
                            attachHeaderActions.run();
                        }
                    },
                    240L);
        }

        void setSummaryText(String text) {
            if (headerView != null) {
                headerView.setSummaryText(text);
            }
        }

        TvHistoryGridSupport.TvHistoryCardView firstVisibleCard() {
            View child = lm.findViewByPosition(0);
            if (child instanceof TvHistoryGridSupport.TvHistoryCardView && grid.getChildAdapterPosition(child) == 0) {
                return (TvHistoryGridSupport.TvHistoryCardView) child;
            }
            if (grid.getChildCount() > 0 && grid.getChildAt(0) instanceof TvHistoryGridSupport.TvHistoryCardView) {
                return (TvHistoryGridSupport.TvHistoryCardView) grid.getChildAt(0);
            }
            return null;
        }

        TvHistoryGridSupport.TvHistoryCardView findExactCardAtPosition(int targetPosition, String expectedTag) {
            View child = lm.findViewByPosition(targetPosition);
            if (!(child instanceof TvHistoryGridSupport.TvHistoryCardView)) return null;
            if (grid.getChildAdapterPosition(child) != targetPosition) return null;
            if (expectedTag != null && !expectedTag.equals(child.getTag())) return null;
            return (TvHistoryGridSupport.TvHistoryCardView) child;
        }
    }

    static void invalidateTvHistoryHost(MainActivity a) {
        if (a != null && a.tvHistoryHostCache instanceof TvHistoryPageHost) {
            ((TvHistoryPageHost) a.tvHistoryHostCache).lastFingerprint = "";
        }
        TvHistoryPageHost existing = tvHistoryHostRef == null ? null : tvHistoryHostRef.get();
        if (existing != null) {
            existing.lastFingerprint = "";
        }
        PREPARED_TEXT_CACHE.evictAll();
    }

    private static WeakReference<RecyclerView.RecycledViewPool> tvHistoryPoolRef;
    private static int tvHistoryPoolActivityId;
    private static int tvHistoryPoolKey;
    private static volatile WeakReference<TvHistoryGridSupport.TvHistoryCardTheme> tvHistoryThemeRef;
    private static volatile int tvHistoryThemeActivityId;
    private static volatile int tvHistoryThemeKey;
    static WeakReference<TvHistoryPageHost> tvHistoryHostRef;
    private static int tvHistoryHostActivityId;
    private static int tvHistoryHostKey;

    private static TvHistoryGridSupport.TvHistoryCardTheme obtainTvHistoryTheme(
            MainActivity a, int cardW, int artW, int artH) {
        int actId = System.identityHashCode(a);
        int sdBits = Float.floatToIntBits(a.getResources().getDisplayMetrics().scaledDensity);
        int key = (((cardW * 31 + artW) * 31 + artH) * 31) + sdBits;
        // Lock-free fast read so the UI thread NEVER stalls behind background prewarm!
        TvHistoryGridSupport.TvHistoryCardTheme existing = tvHistoryThemeRef == null ? null : tvHistoryThemeRef.get();
        if (existing != null && tvHistoryThemeActivityId == actId && tvHistoryThemeKey == key) {
            return existing;
        }
        TvHistoryGridSupport.TvHistoryCardTheme created = new TvHistoryGridSupport.TvHistoryCardTheme(a, cardW, artW, artH);
        synchronized (THEME_LOCK) {
            TvHistoryGridSupport.TvHistoryCardTheme raced = tvHistoryThemeRef == null ? null : tvHistoryThemeRef.get();
            if (raced != null && tvHistoryThemeActivityId == actId && tvHistoryThemeKey == key) {
                return raced;
            }
            tvHistoryThemeRef = new WeakReference<>(created);
            tvHistoryThemeActivityId = actId;
            tvHistoryThemeKey = key;
            PREPARED_TEXT_CACHE.evictAll();
            return created;
        }
    }

    /**
     * Pre-computes {@link TvHistoryGridSupport.TvHistoryCardTheme} paints/atlases, top-12 card text measurements, and
     * RecyclerView ART class verification on a dedicated daemon thread (never queued behind startup
     * config/Home I/O on {@code a.worker}), then warms ONLY an empty zero-child {@link
     * TvHistoryPageHost} shell after Home's first frame while {@code startupIntro} is on screen so
     * immediate cold entry into Watch History stays well below 50 ms on all frames with {@code
     * grid_children == 0} and zero Home startup delay.
     */
    private static int historyColumns(MainActivity a) {
        int available = Math.max(1, a.windowWidth() - a.dp(92));
        int preferred = a.prefs.getInt(Prefs.HOME_COLUMNS, 5);
        return Math.max(
                1,
                Math.min(Math.min(8, Math.max(4, preferred)), available / Math.max(1, a.dp(132))));
    }

    static void prewarmTvHistoryThemeAsync(final MainActivity activity) {
        if (activity == null || activity.privateMode || activity.isFinishing()) return;
        if (!PREWARM_IN_FLIGHT.compareAndSet(false, true)) return;
        final WeakReference<MainActivity> activityRef = new WeakReference<>(activity);
        try {
            Thread t =
                    new Thread(
                            () -> {
                                try {
                                    final MainActivity a = activityRef.get();
                                    if (a == null || a.isFinishing() || a.isDestroyed() || a.privateMode) {
                                        return;
                                    }
                                    Class.forName(RecyclerView.class.getName());
                                    Class.forName(GridLayoutManager.class.getName());
                                    Class.forName(TvHistoryPageHost.class.getName());
                                    Class.forName(TvHistoryHeaderView.class.getName());
                                    Class.forName(TvHistoryGridSupport.TvHistoryCardTheme.class.getName());
                                    Class.forName(TvHistoryGridSupport.TvHistoryCardView.class.getName());
                                    Class.forName(TvHistoryGridSupport.TvHistoryCardHolder.class.getName());
                                    Class.forName(TvHistoryGridSupport.TvHistoryGridAdapter.class.getName());
                                    final int columns = historyColumns(a);
                                    final int availPx = Math.max(1, a.windowWidth() - a.dp(92));
                                    final int cellPx = Math.max(a.dp(116), availPx / columns);
                                    final int sideMargin = a.dp(4);
                                    final int padH = a.dp(5);
                                    final int cardW = Math.max(a.dp(108), cellPx - sideMargin * 2);
                                    final int artWPx = Math.max(a.dp(100), cardW - padH * 2);
                                    final int artHPx = Math.round(artWPx * 1.5f);
                                    final int gridH =
                                            Math.max(
                                                    a.dp(360),
                                                    a.getResources()
                                                                    .getDisplayMetrics()
                                                                    .heightPixels
                                                            - a.dp(112));
                                    final TvHistoryGridSupport.TvHistoryCardTheme theme =
                                            obtainTvHistoryTheme(a, cardW, artWPx, artHPx);
                                    theme.ensureFocusCardCornerAtlas();
                                    theme.ensureScrimBitmap();
                                    theme.ensureCornerAtlas(false);
                                    theme.ensureCornerAtlas(true);
                                    theme.progTextPaint.measureText("剩 99 分钟 即将看完 已看 99% 已看完 刚刚观看");
                                    theme.headerTitlePaint.measureText("观看历史");
                                    theme.headerSummaryPaint.measureText(
                                            "31 部观看记录 · 确认继续观看，长按确认或按菜单键管理");
                                    theme.subTextWarmup();
                                    List<WatchHistory.Entry> entries = a.watchHistory();
                                    int cap = Math.min(entries.size(), columns * 2);
                                    for (int i = 0; i < cap; i++) {
                                        prewarmPreparedText(theme, entries.get(i));
                                    }
                                    // Once theme & ART classes are verified off-thread, attach &
                                    // pre-layout ONLY the empty RecyclerView host shell (0 entries,
                                    // 0 grid children) and pre-populate 6 properly-typed
                                    // (viewType=0) recycled empty card holders in tiny idle slices
                                    // right after Home's initial frame so fast cold DPAD_CENTER
                                    // never pays RecyclerView/Button/ViewHolder construction inside
                                    // deliverInputEvent or Frame 1 layout while keeping
                                    // grid_children == 0.
                                    if (a.ui != null) {
                                        final int[] tries = {0};
                                        final Runnable warmShell =
                                                new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        if (a.isFinishing()
                                                                || a.isDestroyed()
                                                                || a.privateMode
                                                                || a.tvHistoryHostCache != null) {
                                                            return;
                                                        }
                                                        if (a.tvStage == null
                                                                || a.tvStage.getWidth() <= 0) {
                                                            if (tries[0]++ < 6) {
                                                                a.ui.postDelayed(this, 50L);
                                                            }
                                                            return;
                                                        }
                                                        try {
                                                            final TvHistoryPageHost shell =
                                                                    obtainOrCreateTvHistoryHost(
                                                                            a, columns, theme,
                                                                            gridH, null);
                                                            a.attachPrewarmedHistoryRoot(
                                                                    shell.root);
                                                            a.layoutPrewarmedHistoryRoot(
                                                                    shell.root);
                                                            final int poolTarget =
                                                                    Math.min(6, columns);
                                                            final Runnable fillPool =
                                                                    new Runnable() {
                                                                        @Override
                                                                        public void run() {
                                                                            if (a.isFinishing()
                                                                                    || (android.os
                                                                                                            .Build
                                                                                                            .VERSION
                                                                                                            .SDK_INT
                                                                                                    >= 17
                                                                                            && a
                                                                                                    .isDestroyed())
                                                                                    || a.privateMode) {
                                                                                return;
                                                                            }
                                                                            if (shell.grid
                                                                                            .getChildCount()
                                                                                    > 0) {
                                                                                return;
                                                                            }
                                                                            int cur =
                                                                                    shell.pool
                                                                                            .getRecycledViewCount(
                                                                                                    0);
                                                                            int add =
                                                                                    Math.min(
                                                                                            3,
                                                                                            Math
                                                                                                    .max(
                                                                                                            0,
                                                                                                            poolTarget
                                                                                                                    - cur));
                                                                            for (int k = 0;
                                                                                    k < add;
                                                                                    k++) {
                                                                                shell.pool
                                                                                        .putRecycledView(
                                                                                                shell
                                                                                                        .adapter
                                                                                                        .createViewHolder(
                                                                                                                shell.grid,
                                                                                                                0));
                                                                            }
                                                                            if (shell.pool
                                                                                            .getRecycledViewCount(
                                                                                                    0)
                                                                                    < poolTarget) {
                                                                                a.ui.postDelayed(
                                                                                        this, 24L);
                                                                            }
                                                                        }
                                                                    };
                                                            a.ui.postDelayed(fillPool, 20L);
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                };
                                        a.ui.postDelayed(warmShell, 50L);
                                    }
                                } catch (Throwable ignored) {
                                } finally {
                                    PREWARM_IN_FLIGHT.set(false);
                                }
                            },
                            "tv-history-prewarm");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            t.start();
        } catch (Throwable ignored) {
            PREWARM_IN_FLIGHT.set(false);
        }
    }

    private static RecyclerView.RecycledViewPool obtainTvHistoryPool(
            MainActivity a, int columns, int cardW, int cardH, HistoryOpenProfile profile) {
        int actId = System.identityHashCode(a);
        int key = (columns * 31 + cardW) * 31 + cardH;
        RecyclerView.RecycledViewPool existing =
                tvHistoryPoolRef == null ? null : tvHistoryPoolRef.get();
        if (existing != null && tvHistoryPoolActivityId == actId && tvHistoryPoolKey == key) {
            if (profile != null) profile.reusedPool = true;
            return existing;
        }
        RecyclerView.RecycledViewPool pool = new RecyclerView.RecycledViewPool();
        pool.setMaxRecycledViews(0, Math.max(18, columns * 3));
        tvHistoryPoolRef = new WeakReference<>(pool);
        tvHistoryPoolActivityId = actId;
        tvHistoryPoolKey = key;
        return pool;
    }

    private static TvHistoryPageHost obtainOrCreateTvHistoryHost(
            final MainActivity a,
            final int columns,
            final TvHistoryGridSupport.TvHistoryCardTheme theme,
            final int gridH,
            final HistoryOpenProfile profile) {
        int actId = System.identityHashCode(a);
        int sdBits = Float.floatToIntBits(a.getResources().getDisplayMetrics().scaledDensity);
        int key =
                ((((((columns * 31 + theme.cardW) * 31 + theme.cardH) * 31 + gridH) * 31
                                        + (a.privateMode ? 1 : 0))
                                * 31)
                        + sdBits);
        TvHistoryPageHost existing =
                a.tvHistoryHostCache instanceof TvHistoryPageHost
                        ? (TvHistoryPageHost) a.tvHistoryHostCache
                        : (tvHistoryHostRef == null ? null : tvHistoryHostRef.get());
        if (existing != null && tvHistoryHostActivityId == actId && tvHistoryHostKey == key) {
            if (profile != null) {
                profile.reusedHost = true;
                profile.reusedPool = true;
            }
            return existing;
        }
        if (existing != null
                && existing.root != null
                && existing.root.getParent() instanceof ViewGroup) {
            if (existing.root != a.root) {
                ((ViewGroup) existing.root.getParent()).removeView(existing.root);
            }
        }

        FrameLayout hostRoot = new FrameLayout(a);
        hostRoot.setClipChildren(false);
        hostRoot.setClipToPadding(false);
        TvPageSurface.applyBackdrop(a, hostRoot, HomeAmbient.effectiveBgMode(a));

        LinearLayout hostBody = a.vertical();
        hostBody.setClipChildren(false);
        hostBody.setClipToPadding(false);
        hostBody.setPadding(a.dp(34), a.dp(24), a.dp(34), a.dp(18));
        hostRoot.addView(hostBody, new FrameLayout.LayoutParams(-1, -1));

        FrameLayout headerBox = new FrameLayout(a);
        headerBox.setClipChildren(false);
        headerBox.setClipToPadding(false);
        headerBox.setPadding(a.dp(12), 0, a.dp(12), 0);
        TvHistoryHeaderView headerView = new TvHistoryHeaderView(a, theme);
        headerBox.addView(headerView, new FrameLayout.LayoutParams(-1, -1));

        final LinearLayout actionsRow = a.row();
        actionsRow.setClipChildren(false);
        actionsRow.setClipToPadding(false);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams actLp =
                new FrameLayout.LayoutParams(-2, a.dp(40), Gravity.END | Gravity.BOTTOM);
        actLp.bottomMargin = a.dp(6);
        headerBox.addView(actionsRow, actLp);

        final Runnable attachHeaderActions =
                () -> {
                    if (actionsRow.getChildCount() > 0) return;
                    if (!a.privateMode) {
                        Button syncBtn =
                                a.navButton(
                                        "多端云同步",
                                        "history-cloud-sync",
                                        () -> CloudSyncDialog.show(a, a::refresh));
                        LinearLayout.LayoutParams syncLp =
                                new LinearLayout.LayoutParams(-2, a.dp(36));
                        syncLp.rightMargin = a.dp(8);
                        actionsRow.addView(syncBtn, syncLp);
                    }
                    Button clearBtn =
                            a.navButton("清空观看历史", "history-clear", () -> confirmClearHistory(a));
                    actionsRow.addView(clearBtn, new LinearLayout.LayoutParams(-2, a.dp(36)));
                };
        // Defer the two secondary top-right header pill buttons past Frame 1 on first display so
        // Frame 1 draws ONLY TvHistoryHeaderView + card_01 with minimal DisplayList & GPU work.
        LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(-1, theme.headerTotalH);
        hbLp.bottomMargin = a.dp(2);
        hostBody.addView(headerBox, hbLp);

        // Dedicated clipping viewport ensures scrolled history rows clip cleanly beneath the
        // sticky header title & action buttons while preserving 12dp inner focus-halo breathing
        // room.
        FrameLayout gridViewport = new FrameLayout(a);
        gridViewport.setTag("history-tv-grid-viewport");
        gridViewport.setClipChildren(true);
        gridViewport.setClipToPadding(true);

        RecyclerView grid = new RecyclerView(a);
        grid.setTag("history-tv-grid");
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setPadding(a.dp(12), a.dp(12), a.dp(12), a.dp(24));
        grid.setHasFixedSize(true);
        grid.setItemAnimator(null);
        grid.setFocusable(true);
        grid.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        final TvHistoryGridSupport.TvHistoryGridAdapter adapter =
                new TvHistoryGridSupport.TvHistoryGridAdapter(
                        a,
                        java.util.Collections.emptyList(),
                        theme,
                        columns,
                        a.generation,
                        profile);
        GridLayoutManager lm =
                new GridLayoutManager(a, columns) {
                    @Override
                    public void onLayoutCompleted(RecyclerView.State state) {
                        super.onLayoutCompleted(state);
                        adapter.onGridLayoutCompleted(this);
                    }
                };
        lm.setItemPrefetchEnabled(false);
        lm.setInitialPrefetchItemCount(0);
        lm.setRecycleChildrenOnDetach(false);
        grid.setLayoutManager(lm);
        RecyclerView.RecycledViewPool pool =
                obtainTvHistoryPool(a, columns, theme.cardW, theme.cardH, profile);
        grid.setRecycledViewPool(pool);
        grid.setAdapter(adapter);
        gridViewport.addView(grid, new FrameLayout.LayoutParams(-1, -1));
        hostBody.addView(gridViewport, new LinearLayout.LayoutParams(-1, 0, 1f));

        TvHistoryPageHost host =
                new TvHistoryPageHost(
                        hostRoot,
                        hostBody,
                        headerView,
                        attachHeaderActions,
                        grid,
                        lm,
                        adapter,
                        pool,
                        theme,
                        columns);
        a.tvHistoryHostCache = host;
        if (!a.privateMode) {
            a.retainedHistoryRoot = hostRoot;
        }
        tvHistoryHostRef = new WeakReference<>(host);
        tvHistoryHostActivityId = actId;
        tvHistoryHostKey = key;
        return host;
    }

    static TvHistoryGridSupport.TvHistoryCardHolder createTvHistoryCardHolder(
            final MainActivity a, final TvHistoryGridSupport.TvHistoryCardTheme theme) {
        final TvHistoryGridSupport.TvHistoryCardView card = new TvHistoryGridSupport.TvHistoryCardView(a, theme);
        final TvHistoryGridSupport.TvHistoryCardHolder holder = new TvHistoryGridSupport.TvHistoryCardHolder(card);
        card.setOnClickListener(
                v -> {
                    if (holder.bound != null) CatalogScreen.resumeHistory(a, holder.bound);
                });
        card.setOnLongClickListener(
                v -> {
                    if (holder.bound != null) manageHistoryEntry(a, holder.bound);
                    return true;
                });
        card.setOnKeyListener(
                (v, key, event) -> {
                    if (key == KeyEvent.KEYCODE_DPAD_DOWN
                            && event.getAction() == KeyEvent.ACTION_DOWN
                            && v.getParent() instanceof RecyclerView) {
                        RecyclerView.Adapter<?> ad = ((RecyclerView) v.getParent()).getAdapter();
                        if (ad instanceof TvHistoryGridSupport.TvHistoryGridAdapter) {
                            ((TvHistoryGridSupport.TvHistoryGridAdapter) ad).finishStagingImmediately();
                        }
                    }
                    if (key == KeyEvent.KEYCODE_MENU) {
                        if (event.getAction() == KeyEvent.ACTION_UP && holder.bound != null) {
                            manageHistoryEntry(a, holder.bound);
                        }
                        return true;
                    }
                    return false;
                });
        RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(theme.cardW, theme.cardH);
        lp.setMargins(theme.marginH, theme.marginTop, theme.marginH, theme.marginBottom);
        card.setLayoutParams(lp);
        return holder;
    }

    static String historyEntriesFingerprint(List<WatchHistory.Entry> entries) {
        return KinoHistoryTextAndFormatSupport.historyEntriesFingerprint(entries);
    }

    /**
     * Pre-warms {@link TvHistoryGridSupport.TvHistoryCardTheme}, the reusable {@link TvHistoryPageHost}, pooled {@link
     * TvHistoryGridSupport.TvHistoryCardHolder} views, disk-cached poster bitmaps into RAM, and an offscreen pre-laid
     * initial grid snapshot in tiny non-blocking idle slices during Home idle so the very first
     * "历史" open hits the warm retained-host swap path with zero cold layout stall.
     */
    static void prewarmTvHistoryOnIdle(final MainActivity a) {
        if (a == null || a.privateMode || a.ui == null) return;
        // Verify RecyclerView + History card classes on a background thread during startup so
        // fast cold entry into Watch History never pays 30-40 ms of ART class verification on UI.
        try {
            a.worker.execute(
                    () -> {
                        try {
                            Class.forName(RecyclerView.class.getName());
                            Class.forName(GridLayoutManager.class.getName());
                            Class.forName(TvHistoryGridSupport.TvHistoryCardTheme.class.getName());
                            Class.forName(TvHistoryGridSupport.TvHistoryCardView.class.getName());
                            Class.forName(TvHistoryGridSupport.TvHistoryGridAdapter.class.getName());
                        } catch (Throwable ignored) {
                        }
                    });
        } catch (Throwable ignored) {
        }
        final int homeGen = a.generation;
        final boolean[] readyAfterSplash = {false};
        final Runnable kickoff =
                new Runnable() {
                    @Override
                    public void run() {
                        if (a.isFinishing()
                                || a.isDestroyed()
                                || a.generation != homeGen
                                || a.player != null
                                || a.sourceDialog != null
                                || a.current == null
                                || !a.current.home) {
                            return;
                        }
                        if (!readyAfterSplash[0]) {
                            readyAfterSplash[0] = true;
                            a.ui.postDelayed(this, 3600L);
                            return;
                        }
                        if (a.current.retainedHome != null && a.current.retainedHome.busy) {
                            a.ui.postDelayed(this, 900L);
                            return;
                        }
                        try {
                            final int columns = historyColumns(a);
                            final int availPx = Math.max(1, a.windowWidth() - a.dp(92));
                            final int cellPx = Math.max(a.dp(116), availPx / columns);
                            final int sideMargin = a.dp(4);
                            final int padH = a.dp(5);
                            final int cardW = Math.max(a.dp(108), cellPx - sideMargin * 2);
                            final int artWPx = Math.max(a.dp(100), cardW - padH * 2);
                            final int artHPx = Math.round(artWPx * 1.5f);
                            final int gridH =
                                    Math.max(
                                            a.dp(360),
                                            a.getResources().getDisplayMetrics().heightPixels
                                                    - a.dp(112));
                            final TvHistoryGridSupport.TvHistoryCardTheme theme =
                                    obtainTvHistoryTheme(a, cardW, artWPx, artHPx);
                            theme.prepareBitmapsAsync(a);
                            final TvHistoryPageHost host =
                                    obtainOrCreateTvHistoryHost(a, columns, theme, gridH, null);
                            a.attachPrewarmedHistoryRoot(host.root);
                            final RecyclerView.RecycledViewPool pool = host.pool;
                            final List<WatchHistory.Entry> entries = a.watchHistory();
                            final int visibleCap = Math.min(entries.size(), columns * 2);
                            // Prime Minikin glyph caches for common history badge/time characters.
                            theme.progTextPaint.measureText("剩 99 分钟 即将看完 已看 99% 已看完 刚刚观看");
                            theme.subTextWarmup();
                            final int target = Math.min(12, Math.max(columns, visibleCap));
                            final int[] slice = {0};
                            final int[] textCursor = {0};
                            Runnable step =
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            if (a.isFinishing()
                                                    || a.isDestroyed()
                                                    || a.player != null
                                                    || a.sourceDialog != null
                                                    || a.current == null
                                                    || !a.current.home) {
                                                return;
                                            }
                                            int now = pool.getRecycledViewCount(0);
                                            int add = Math.min(3, Math.max(0, target - now));
                                            for (int k = 0; k < add; k++) {
                                                pool.putRecycledView(
                                                        host.adapter.createViewHolder(
                                                                host.grid, 0));
                                            }
                                            int textEnd = Math.min(visibleCap, textCursor[0] + 3);
                                            for (int idx = textCursor[0]; idx < textEnd; idx++) {
                                                prewarmPreparedText(theme, entries.get(idx));
                                            }
                                            textCursor[0] = textEnd;
                                            slice[0]++;
                                            if ((pool.getRecycledViewCount(0) < target
                                                            || textCursor[0] < visibleCap)
                                                    && slice[0] < 6) {
                                                a.ui.postDelayed(this, 24L);
                                                return;
                                            }
                                            a.ui.postDelayed(
                                                    () -> {
                                                        if (a.isFinishing()
                                                                || a.isDestroyed()
                                                                || a.player != null
                                                                || a.sourceDialog != null
                                                                || a.current == null
                                                                || !a.current.home) {
                                                            return;
                                                        }
                                                        try {
                                                            List<WatchHistory.Entry> curEntries =
                                                                    a.watchHistory();
                                                            if (curEntries.isEmpty()) return;
                                                            String fp =
                                                                    historyEntriesFingerprint(
                                                                            curEntries);
                                                            if (!fp.equals(host.lastFingerprint)
                                                                    || host.grid.getChildCount()
                                                                            == 0) {
                                                                String summaryText =
                                                                        curEntries.size()
                                                                                + " 部观看记录 ·"
                                                                                + " 确认继续观看，长按确认或按菜单键管理";
                                                                host.setSummaryText(summaryText);
                                                                host.lastFingerprint = fp;
                                                                host.adapter
                                                                        .replaceEntriesForPrewarm(
                                                                                curEntries,
                                                                                a.generation);
                                                                host.grid.stopScroll();
                                                                host.lm.scrollToPositionWithOffset(
                                                                        0, 0);
                                                                a.layoutPrewarmedHistoryRoot(
                                                                        host.root);
                                                            }
                                                            int preloadCap =
                                                                    Math.min(curEntries.size(), 3);
                                                            for (int i = 0; i < preloadCap; i++) {
                                                                final WatchHistory.Entry e =
                                                                        curEntries.get(i);
                                                                if (e != null
                                                                        && e.poster != null
                                                                        && !e.poster.isEmpty()) {
                                                                    a.ui.postDelayed(
                                                                            () -> {
                                                                                if (!a.isFinishing()
                                                                                        && a.generation
                                                                                                == homeGen
                                                                                        && a.current
                                                                                                != null
                                                                                        && a.current
                                                                                                .home) {
                                                                                    ImageLoader
                                                                                            .preloadDiskCachedPoster(
                                                                                                    a,
                                                                                                    e.poster,
                                                                                                    artWPx,
                                                                                                    artHPx);
                                                                                }
                                                                            },
                                                                            i * 45L);
                                                                }
                                                            }
                                                        } catch (Throwable ignored) {
                                                        }
                                                    },
                                                    32L);
                                        }
                                    };
                            step.run();
                        } catch (Throwable ignored) {
                        }
                    }
                };
        a.ui.postDelayed(kickoff, 100L);
    }

    static void historyPage(MainActivity a) {
        final long enterNs = SystemClock.elapsedRealtimeNanos();
        final HistoryOpenProfile profile = new HistoryOpenProfile(enterNs);
        lastHistoryOpenProfile = profile;
        a.pendingHistoryMigration = null;
        final List<WatchHistory.Entry> entries = a.watchHistory();
        profile.entriesReadNs = SystemClock.elapsedRealtimeNanos();
        profile.entryCount = entries.size();
        if (entries.isEmpty()) {
            TvHistoryPageHost oldHost = tvHistoryHostRef == null ? null : tvHistoryHostRef.get();
            if (oldHost != null) oldHost.lastFingerprint = "";
            a.renderPage("", "");
            a.body.setPadding(a.dp(48), a.dp(24), a.dp(48), a.dp(36));
            CatalogScreen.addModernHeader(
                    a,
                    "观看历史",
                    "暂无记录",
                    CatalogScreen.buildHeaderPill(a, "‹ 返回", "history-back", a::onBackPressed));
            boolean corrupted =
                    WatchHistory.isCorrupted()
                            || a.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false);
            a.paragraph(corrupted ? "观看历史数据异常，已暂停更新并保留本地损坏备份。可重置历史后恢复记录。" : "播放后会在这里记录集数和进度。");
            if (corrupted) {
                a.addButton(
                        a.body,
                        a.navButton(
                                "重置观看历史（保留损坏备份）",
                                "history-reset-corrupted",
                                () -> confirmClearHistory(a)));
            }
            if (!a.privateMode) {
                a.addButton(
                        a.body,
                        a.navButton(
                                "多端云同步",
                                "history-cloud-sync",
                                () -> CloudSyncDialog.show(a, a::refresh)));
            }
            return;
        }
        if (a.isTvDevice()) {
            final int columns = historyColumns(a);
            final int availPx = Math.max(1, a.windowWidth() - a.dp(92));
            final int cellPx = Math.max(a.dp(116), availPx / columns);
            final int sideMargin = a.dp(4);
            final int padH = a.dp(5);
            final int cardW = Math.max(a.dp(108), cellPx - sideMargin * 2);
            final int artWPx = Math.max(a.dp(100), cardW - padH * 2);
            final int artHPx = Math.round(artWPx * 1.5f);
            final TvHistoryGridSupport.TvHistoryCardTheme theme = obtainTvHistoryTheme(a, cardW, artWPx, artHPx);
            theme.prepareBitmapsAsync(a);
            final int gridH =
                    Math.max(
                            a.dp(360),
                            a.getResources().getDisplayMetrics().heightPixels - a.dp(112));
            final TvHistoryPageHost host =
                    obtainOrCreateTvHistoryHost(a, columns, theme, gridH, profile);
            final boolean attachWatcher = !host.layoutWatcherAttached;
            host.layoutWatcherAttached = true;
            a.presentDirectTvRoot(host.root, host.body, attachWatcher);
            host.ensureHeaderActionsDeferred(a);
            String summaryText = entries.size() + " 部观看记录 · 确认继续观看，长按确认或按菜单键管理";
            host.setSummaryText(summaryText);
            profile.headerDoneNs = SystemClock.elapsedRealtimeNanos();

            final boolean hasExistingChildren = host.grid.getChildCount() > 0;
            final String fingerprint =
                    hasExistingChildren ? historyEntriesFingerprint(entries) : "";
            final boolean freshOpen = a.current == null || a.current.focus == null;
            final String expectedFirstTag = "history:" + entries.get(0).key();
            final String savedFocusTag = (!freshOpen && a.current != null) ? a.current.focus : null;
            final int savedFocusPos;
            if (savedFocusTag != null && savedFocusTag.startsWith("history:")) {
                int foundPos = -1;
                for (int idx = 0; idx < entries.size(); idx++) {
                    if (savedFocusTag.equals("history:" + entries.get(idx).key())) {
                        foundPos = idx;
                        break;
                    }
                }
                savedFocusPos = foundPos;
            } else {
                savedFocusPos = -1;
            }
            final boolean unchanged =
                    hasExistingChildren
                            && fingerprint.equals(host.lastFingerprint)
                            && host.adapter.getItemCount() == entries.size();
            final RecyclerView grid = host.grid;
            final TvHistoryGridSupport.TvHistoryGridAdapter adapter = host.adapter;
            final int expectedGen = a.generation;
            if (unchanged) {
                adapter.rebindSession(entries, expectedGen, profile, grid);
                final boolean needsScrollToTop =
                        freshOpen && host.lm.findFirstCompletelyVisibleItemPosition() != 0;
                if (needsScrollToTop) {
                    grid.stopScroll();
                    host.lm.scrollToPositionWithOffset(0, 0);
                }
                // On first cold display after natural Home prewarm, defer cold poster GPU uploads
                // to Frame 2's 2-card postOnAnimation micro-waves so Mali-450 SyncStart/SwapBuffers
                // stays well under 50 ms even at worst-case vsync input phase. On same-process warm
                // re-open, posters are already resident on cv.posterBitmap and draw immediately in
                // one single frame.
                for (int c = 0, cnt = grid.getChildCount(); c < cnt; c++) {
                    View child = grid.getChildAt(c);
                    if (!(child instanceof TvHistoryGridSupport.TvHistoryCardView)) continue;
                    TvHistoryGridSupport.TvHistoryCardView cv = (TvHistoryGridSupport.TvHistoryCardView) child;
                    cv.openProfile = profile;
                    if (cv.posterBitmap != null && !cv.posterBitmap.isRecycled()) {
                        profile.posterCacheHits++;
                    } else {
                        int pos = grid.getChildAdapterPosition(cv);
                        if (pos >= 0 && pos < entries.size()) {
                            WatchHistory.Entry entry = entries.get(pos);
                            final long p0 = SystemClock.elapsedRealtimeNanos();
                            Bitmap bmp =
                                    ImageLoader.cachedPosterBitmap(
                                            a, entry.poster, theme.artW, theme.artH);
                            profile.posterCacheHitTotalNs +=
                                    (SystemClock.elapsedRealtimeNanos() - p0);
                            if (bmp != null || (entry.poster != null && !entry.poster.isEmpty())) {
                                RecyclerView.ViewHolder vh = grid.getChildViewHolder(cv);
                                if (vh instanceof TvHistoryGridSupport.TvHistoryCardHolder) {
                                    TvHistoryGridSupport.TvHistoryCardHolder th = (TvHistoryGridSupport.TvHistoryCardHolder) vh;
                                    profile.posterDeferredCount++;
                                    adapter.queueDeferredPoster(th, th.bindSeq, entry.poster, bmp);
                                }
                            }
                        }
                    }
                }
                TvHistoryGridSupport.TvHistoryCardView verifiedFirst =
                        (!needsScrollToTop)
                                ? host.findExactCardAtPosition(0, expectedFirstTag)
                                : null;
                a.tvInitialFocus = verifiedFirst != null ? verifiedFirst : grid;
                if (freshOpen
                        && verifiedFirst != null
                        && verifiedFirst.isAttachedToWindow()
                        && !verifiedFirst.hasFocus()) {
                    verifiedFirst.requestFocus();
                } else if (!freshOpen && savedFocusPos >= 0) {
                    TvHistoryGridSupport.TvHistoryCardView savedCard =
                            host.findExactCardAtPosition(savedFocusPos, savedFocusTag);
                    if (savedCard != null
                            && savedCard.isAttachedToWindow()
                            && !savedCard.hasFocus()) {
                        savedCard.requestFocus();
                    }
                }
            } else {
                host.lastFingerprint = fingerprint;
                adapter.pendingFreshFocusTag = freshOpen ? expectedFirstTag : null;
                adapter.replaceEntries(entries, expectedGen, profile, freshOpen);
                grid.stopScroll();
                if (!freshOpen && savedFocusPos > 0) {
                    host.lm.scrollToPosition(savedFocusPos);
                } else {
                    host.lm.scrollToPositionWithOffset(0, 0);
                }
                a.tvInitialFocus = grid;
            }
            profile.gridAttachNs = SystemClock.elapsedRealtimeNanos();

            grid.getViewTreeObserver()
                    .addOnPreDrawListener(
                            new ViewTreeObserver.OnPreDrawListener() {
                                @Override
                                public boolean onPreDraw() {
                                    if (grid.getViewTreeObserver().isAlive()) {
                                        grid.getViewTreeObserver().removeOnPreDrawListener(this);
                                    }
                                    if (a.generation == expectedGen) {
                                        if (freshOpen) {
                                            TvHistoryGridSupport.TvHistoryCardView c0 =
                                                    host.findExactCardAtPosition(
                                                            0, expectedFirstTag);
                                            if (c0 != null) {
                                                a.tvInitialFocus = c0;
                                                a.autoFocus = c0;
                                                if (c0.isAttachedToWindow() && !c0.hasFocus()) {
                                                    c0.requestFocus();
                                                }
                                            } else {
                                                grid.post(
                                                        () -> {
                                                            if (a.generation != expectedGen) return;
                                                            TvHistoryGridSupport.TvHistoryCardView late0 =
                                                                    host.findExactCardAtPosition(
                                                                            0, expectedFirstTag);
                                                            if (late0 != null
                                                                    && late0.isAttachedToWindow()) {
                                                                a.tvInitialFocus = late0;
                                                                a.autoFocus = late0;
                                                                if (!late0.hasFocus()) {
                                                                    late0.requestFocus();
                                                                }
                                                            }
                                                        });
                                            }
                                        } else if (savedFocusPos >= 0) {
                                            TvHistoryGridSupport.TvHistoryCardView savedCard =
                                                    host.findExactCardAtPosition(
                                                            savedFocusPos, savedFocusTag);
                                            if (savedCard != null
                                                    && savedCard.isAttachedToWindow()
                                                    && !savedCard.hasFocus()) {
                                                savedCard.requestFocus();
                                                a.autoFocus = savedCard;
                                            }
                                        }
                                    }
                                    if (profile.firstPreDrawNs == 0L) {
                                        profile.firstPreDrawNs = SystemClock.elapsedRealtimeNanos();
                                    }
                                    grid.post(
                                            () -> {
                                                if (profile.firstFramePostedNs == 0L) {
                                                    profile.firstFramePostedNs =
                                                            SystemClock.elapsedRealtimeNanos();
                                                }
                                                if (host.lastFingerprint == null
                                                        || host.lastFingerprint.isEmpty()) {
                                                    host.lastFingerprint =
                                                            historyEntriesFingerprint(entries);
                                                }
                                                adapter.flushDeferredPosters(grid);
                                            });
                                    return true;
                                }
                            });
            return;
        }
        a.renderPage("", "");
        CatalogScreen.addModernHeader(a, "观看历史", entries.size() + " 条记录");
        LinearLayout topActions = a.row();
        if (!a.privateMode) {
            a.addButton(
                    topActions,
                    a.navButton(
                            "多端云同步",
                            "history-cloud-sync",
                            () -> CloudSyncDialog.show(a, a::refresh)));
        }
        a.addButton(
                topActions, a.navButton("清空观看历史", "history-clear", () -> confirmClearHistory(a)));
        a.body.addView(topActions);
        for (WatchHistory.Entry e : entries) {
            LinearLayout line = a.row();
            line.setClipChildren(false);
            line.setClipToPadding(false);
            line.setPadding(0, a.dp(6), 0, a.dp(6));
            Button item =
                    a.button(
                            e.title + " · " + CatalogScreen.historyLabel(e),
                            "history:" + e.key(),
                            () -> CatalogScreen.resumeHistory(a, e));
            item.setSingleLine(true);
            item.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(item, new LinearLayout.LayoutParams(0, a.dp(52), 1));
            a.addButton(
                    line,
                    a.navButton(
                            "移除",
                            "history-remove:" + e.key(),
                            () -> {
                                final String entryKey = e.key();
                                a.removeWatchHistory(
                                        entryKey,
                                        () -> {
                                            CloudSyncDialog.onHistoryDeleted(a, entryKey);
                                            a.refresh();
                                        });
                            }));
            a.body.addView(line);
            a.gap(a.body, 8);
        }
    }

    /** Shared immutable paints and exact pixel geometry for single-view TV history cards. */
    static String fastEllipsize(
            String text,
            TextPaint paint,
            float textSizePx,
            float maxWidthPx,
            float ellipsisWidthPx) {
        return KinoHistoryDialogAndEllipsizeSupport.fastEllipsize(
                text, paint, maxWidthPx, ellipsisWidthPx);
    }

    static String historyCardTextCacheKey(
            WatchHistory.Entry e,
            TvHistoryGridSupport.TvHistoryCardTheme t,
            String titleText,
            String ep,
            String subSummary,
            String progBadge) {
        return e.key()
                + "\0"
                + e.updated
                + "\0"
                + (e.line == null ? "" : e.line)
                + "\0"
                + e.index
                + "\0"
                + t.artW
                + "\0"
                + Float.floatToIntBits(t.titleTextSize)
                + "\0"
                + titleText
                + "\0"
                + ep
                + "\0"
                + subSummary
                + "\0"
                + progBadge;
    }

    private static boolean isStandardBmpString(String text) {
        return KinoHistoryDialogAndEllipsizeSupport.isStandardBmpString(text);
    }

    private static String fastEllipsizeBounded(
            String text,
            TextPaint paint,
            float textSizePx,
            float maxWidthPx,
            float ellipsisWidthPx,
            float safeUpperCharW) {
        return KinoHistoryDialogAndEllipsizeSupport.fastEllipsizeBounded(
                text, paint, maxWidthPx, ellipsisWidthPx, safeUpperCharW);
    }

    static PreparedHistoryText obtainPreparedText(
            TvHistoryGridSupport.TvHistoryCardTheme t,
            String cacheKey,
            String title,
            String sub,
            String ep,
            String prog) {
        PreparedHistoryText prep = cacheKey != null ? PREPARED_TEXT_CACHE.get(cacheKey) : null;
        if (prep != null) return prep;
        String tText =
                fastEllipsizeBounded(
                        title,
                        t.titlePaint,
                        t.titleTextSize,
                        t.artW - 4,
                        t.ellipsisTitleW,
                        t.safeUpperTitleCharW);
        String sText =
                fastEllipsizeBounded(
                        sub,
                        t.subPaint,
                        t.subTextSize,
                        t.artW - 4,
                        t.ellipsisSubW,
                        t.safeUpperSubCharW);
        String pText =
                fastEllipsizeBounded(
                        prog,
                        t.progTextPaint,
                        t.progTextSize,
                        t.barInnerW,
                        t.ellipsisProgW,
                        t.safeUpperProgCharW);
        String eText = "";
        float bW = 0f;
        if (ep != null && !ep.isEmpty()) {
            float maxBadgeTextW =
                    Math.max(t.barInnerW * 0.4f, t.artW - t.badgeMargin * 2 - t.badgePadH * 2);
            float[] measured = new float[1];
            eText =
                    fastEllipsizeWithWidth(
                            ep, t.badgeTextPaint, maxBadgeTextW, t.ellipsisBadgeW, measured);
            bW = measured[0];
        }
        String cd =
                ep != null && !ep.isEmpty()
                        ? (title + " · " + ep + " · " + sub)
                        : (title + " · " + sub);
        prep = new PreparedHistoryText(tText, sText, eText, bW, pText, cd);
        if (cacheKey != null) {
            PREPARED_TEXT_CACHE.put(cacheKey, prep);
        }
        return prep;
    }

    private static void prewarmPreparedText(TvHistoryGridSupport.TvHistoryCardTheme t, WatchHistory.Entry e) {
        if (t == null || e == null) return;
        String titleText = (e.title == null || e.title.isEmpty()) ? "未命名影片" : e.title;
        String ep = e.episode == null ? "" : e.episode.trim();
        String subSummary = historyTimeSummary(e);
        String progBadge = historyProgressBadge(e);
        String cacheKey = historyCardTextCacheKey(e, t, titleText, ep, subSummary, progBadge);
        obtainPreparedText(t, cacheKey, titleText, subSummary, ep, progBadge);
    }

    private static String fastEllipsizeWithWidth(
            String text,
            TextPaint paint,
            float maxWidthPx,
            float ellipsisWidthPx,
            float[] outWidth) {
        if (text == null || text.isEmpty() || maxWidthPx <= 0f) {
            outWidth[0] = 0f;
            return "";
        }
        int len = text.length();
        int fit = paint.breakText(text, 0, len, true, maxWidthPx, outWidth);
        if (fit >= len) return text;
        if (fit <= 1) {
            outWidth[0] = ellipsisWidthPx;
            return "…";
        }
        float avail = maxWidthPx - ellipsisWidthPx;
        if (avail <= 1f) {
            outWidth[0] = ellipsisWidthPx;
            return "…";
        }
        int trim = paint.breakText(text, 0, fit, true, avail, outWidth);
        if (trim <= 0) {
            outWidth[0] = ellipsisWidthPx;
            return "…";
        }
        outWidth[0] += ellipsisWidthPx;
        return text.substring(0, trim) + "…";
    }

    /**
     * Single-view custom leaf card for TV watch history: replaces a 10-view nested hierarchy,
     * removes per-card {@code setClipToOutline(true)} GPU clip masks and 8-frame focus spring
     * storms, and renders posters via opaque center-cropped {@code drawBitmap} plus 4 tiny
     * pre-baked corner masks so Mali-450 avoids full-card {@code BitmapShader} + rounded-rect SDF
     * fragment shaders and cold GLSL compilation stalls.
     */
}
