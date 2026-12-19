package com.pilipala.marcomovie;

import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import com.pilipala.marcomovie.hud.PlayerHudPrefs;

import java.io.*;

/** Remote-friendly settings. Each row changes a setting consumed by the app. */
final class SettingsScreen {
    final MainActivity a;

    SettingsScreen(MainActivity activity) {
        a = activity;
    }

    void page(String title, String note) {
        a.renderDirectTvPage();
        if (HomeAmbient.effectiveBgMode(a) == Prefs.BG_MODE_WALLPAPER && a.root != null) {
            a.root.addView(
                    ImageLoader.createAtmosphere(a), 0, new FrameLayout.LayoutParams(-1, -1));
        }
        tvPage(title, note);
    }

    /**
     * Apple tvOS-style 6-category split-view settings shell backed by stable IDs in {@link
     * TvSettingsRegistry}.
     */
    static final int TV_CAT_SOURCES = TvSettingsRegistry.IDX_SOURCES;

    static final int TV_CAT_PLAYBACK = TvSettingsRegistry.IDX_PLAYBACK;
    static final int TV_CAT_SUBTITLE_DANMU = TvSettingsRegistry.IDX_SUBTITLE_DANMU;
    static final int TV_CAT_APPEARANCE = TvSettingsRegistry.IDX_APPEARANCE_REMOTE;
    static final int TV_CAT_DATA_SYNC = TvSettingsRegistry.IDX_DATA_SYNC;
    static final int TV_CAT_UPDATES = TvSettingsRegistry.IDX_UPDATES_DIAG;
    static final int TV_CAT_COUNT = TvSettingsRegistry.CATEGORY_COUNT;
    // Legacy aliases preserved for internal clarity
    static final int TV_CAT_CONTENT = TV_CAT_SOURCES;
    static final int TV_CAT_BACKUP = TV_CAT_DATA_SYNC;

    private static final java.util.Map<String, String> TV_LAST_ROW_TAG_BY_CAT =
            new java.util.HashMap<>();
    private static final java.util.Map<String, Integer> TV_LAST_ROW_IDX_BY_CAT =
            new java.util.HashMap<>();
    private static android.view.animation.DecelerateInterpolator tvDecelCache;

    static void resetTvNavigationMemory() {
        TV_LAST_ROW_TAG_BY_CAT.clear();
        TV_LAST_ROW_IDX_BY_CAT.clear();
    }

    private static android.view.animation.DecelerateInterpolator tvDecel() {
        if (tvDecelCache == null) {
            tvDecelCache = new android.view.animation.DecelerateInterpolator();
        }
        return tvDecelCache;
    }

    static int resolveTvCategoryIndex(String idOrLegacyTitle) {
        return TvSettingsRegistry.resolveCategoryIndex(idOrLegacyTitle);
    }

    private View tvActiveCategoryButton;
    private View tvFirstRightControl;
    private FrameLayout tvRightHost;
    private TvScrollView tvActiveScroll;
    private int tvSelectedCategory = TV_CAT_SOURCES;
    private int tvBuildingCategory = -1;
    private boolean tvDirectEntryMode = false;
    private final TvScrollView[] tvCategoryScrolls = new TvScrollView[TV_CAT_COUNT];
    private final LinearLayout[] tvCategoryPanes = new LinearLayout[TV_CAT_COUNT];
    private final View[] tvCategoryFirstControls = new View[TV_CAT_COUNT];

    @SuppressWarnings("unchecked")
    private final java.util.List<View>[] tvCategoryControls = new java.util.List[TV_CAT_COUNT];

    @SuppressWarnings("unchecked")
    private final java.util.List<String>[] tvCategoryControlTags = new java.util.List[TV_CAT_COUNT];

    private final android.util.SparseArray<Runnable> tvCategoryRefreshers =
            new android.util.SparseArray<>();
    private final android.util.SparseArray<View> tvCategoryViews = new android.util.SparseArray<>();
    private Runnable pendingTvCategorySwitch;
    private int pendingTvCategoryTarget = -1;
    private Runnable pendingCategoryPrefWrite;

    static long tvCategorySwitchDebounceMs(boolean reducedMotion, boolean rapidRepeat) {
        if (reducedMotion) return 0L;
        return rapidRepeat ? 140L : 95L;
    }

    private void cancelPendingTvCategoryCallbacks() {
        if (a != null && a.ui != null) {
            if (pendingTvCategorySwitch != null) {
                a.ui.removeCallbacks(pendingTvCategorySwitch);
                pendingTvCategorySwitch = null;
            }
            if (pendingCategoryPrefWrite != null) {
                a.ui.removeCallbacks(pendingCategoryPrefWrite);
                pendingCategoryPrefWrite = null;
            }
        }
        pendingTvCategoryTarget = -1;
    }

    void tvPage(String title, String note) {
        cancelPendingTvCategoryCallbacks();
        tvActiveCategoryButton = null;
        tvFirstRightControl = null;
        tvActiveScroll = null;
        tvBuildingCategory = -1;
        java.util.Arrays.fill(tvCategoryScrolls, null);
        java.util.Arrays.fill(tvCategoryPanes, null);
        java.util.Arrays.fill(tvCategoryFirstControls, null);
        for (int i = 0; i < TV_CAT_COUNT; i++) {
            tvCategoryControls[i] = new java.util.ArrayList<>();
            tvCategoryControlTags[i] = new java.util.ArrayList<>();
        }
        tvCategoryRefreshers.clear();
        tvCategoryViews.clear();
        tvSelectedCategory = resolveTvCategoryIndex(title);
        boolean isSubpage = "解码组件".equals(title) || "首页壁纸".equals(title);
        if (!isSubpage && !tvDirectEntryMode && a.prefs != null) {
            a.prefs
                    .edit()
                    .putString(
                            Prefs.TV_SETTINGS_LAST_CATEGORY,
                            TvSettingsRegistry.specAt(tvSelectedCategory).id)
                    .apply();
        }

        // Replace outer page body with a fixed full-screen Apple tvOS split container using exact
        // precomputed pixel bounds (zero nested LinearLayout weight=1 double-measure passes).
        if (a.scroll != null) a.root.removeView(a.scroll);
        if (a.body != null && a.body.getParent() == a.root) a.root.removeView(a.body);

        int winW = a.windowWidth();
        int winH = a.windowHeight();
        int padH = Math.min(a.dp(48), winW / 18);
        int padTop = Math.min(a.dp(24), winH / 18);
        int padBottom = Math.min(a.dp(20), winH / 22);
        int innerW = winW - padH * 2;
        int headerH = a.dp(42);
        int headerGap = a.dp(16);
        int columnsH = Math.max(1, winH - padTop - padBottom - headerH - headerGap);
        int navW = Math.min(a.dp(274), innerW * 31 / 100);
        int navGap = Math.min(a.dp(22), innerW / 32);
        int rightW = innerW - navW - navGap;

        LinearLayout shell = a.vertical();
        shell.setClipChildren(false);
        shell.setClipToPadding(false);
        shell.setPadding(padH, padTop, padH, padBottom);
        a.root.addView(shell, new FrameLayout.LayoutParams(-1, -1));

        // Fixed Top Apple tvOS Header Row (Title + Live Clock)
        FrameLayout headerBar = new FrameLayout(a);
        TextView heading = a.text("设置", 30, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        headerBar.addView(
                heading,
                new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        TextView clock = TvPageSurface.clock(a);
        headerBar.addView(
                clock, new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL));
        shell.addView(headerBar, new LinearLayout.LayoutParams(innerW, headerH));
        shell.addView(new View(a), new LinearLayout.LayoutParams(1, headerGap));

        LinearLayout columns = a.row();
        columns.setGravity(Gravity.TOP);
        columns.setClipChildren(false);
        columns.setClipToPadding(false);
        shell.addView(columns, new LinearLayout.LayoutParams(innerW, columnsH));

        // Left Fixed Primary Sidebar: scrollable 6-category rail above pinned footer card so
        // 110%/120% UI_SCALE_PERCENT never clips Marco Movie footer or traps DPAD focus.
        LinearLayout navigation = a.vertical();
        navigation.setTag("tv-settings-left-rail");
        navigation.setClipChildren(false);
        navigation.setClipToPadding(false);
        navigation.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(10));
        navigation.setBackground(TvPageSurface.panel(a));
        navigation.setClipToOutline(true);
        LinearLayout.LayoutParams navSize = new LinearLayout.LayoutParams(navW, columnsH);
        navSize.rightMargin = navGap;
        columns.addView(navigation, navSize);

        tvRightHost = new FrameLayout(a);
        tvRightHost.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {}

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        cancelPendingTvCategoryCallbacks();
                    }
                });
        tvRightHost.setTag("tv-settings-right-pane");
        tvRightHost.setClipChildren(false);
        tvRightHost.setClipToPadding(false);
        tvRightHost.setBackground(TvPageSurface.panel(a));
        tvRightHost.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
        tvRightHost.setClipToOutline(true);
        columns.addView(tvRightHost, new LinearLayout.LayoutParams(rightW, columnsH));

        final TvScrollView railScroll = new TvScrollView(a);
        railScroll.setTag("tv-settings-left-rail-scroll");
        railScroll.setFocusFrameEnabled(false);
        railScroll.setFocusable(false);
        railScroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
        railScroll.setFillViewport(true);
        railScroll.setVerticalScrollBarEnabled(false);
        railScroll.setClipChildren(false);
        railScroll.setClipToPadding(false);

        LinearLayout railList = a.vertical();
        railList.setTag("tv-settings-left-rail-list");
        railList.setClipChildren(false);
        railList.setClipToPadding(false);
        railList.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(2));
        railScroll.addView(railList, new ScrollView.LayoutParams(-1, -2));
        navigation.addView(railScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        for (TvSettingsRegistry.CategorySpec spec : TvSettingsRegistry.CATEGORIES) {
            tvCategory(railList, spec.index, spec.title, spec.navTag);
        }
        // Keep vertical navigation strictly inside the left rail (never leaks into right pane)
        for (int i = 0; i < TV_CAT_COUNT; i++) {
            View cur = tvCategoryViews.get(i);
            View up = tvCategoryViews.get(Math.max(0, i - 1));
            View down = tvCategoryViews.get(Math.min(TV_CAT_COUNT - 1, i + 1));
            if (cur != null) {
                cur.setNextFocusLeftId(cur.getId());
                if (up != null) cur.setNextFocusUpId(up.getId());
                if (down != null) cur.setNextFocusDownId(down.getId());
            }
        }

        LinearLayout brandFoot = a.vertical();
        brandFoot.setTag("tv-settings-brand-foot");
        brandFoot.setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12));
        brandFoot.setBackground(TvV17Surface.rounded(0x4d141822, a.dp(16), 0x1cffffff, a.dp(1)));
        TextView brandTitle =
                a.text("Kino  " + UpdateManager.installedVersion(a), 14f, 0xd8f5f5f7);
        brandTitle.setTypeface(null, Typeface.BOLD);
        brandTitle.setSingleLine(true);
        brandTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        brandFoot.addView(brandTitle);
        TextView hint = a.text("↑↓ 切换分类 · → 进入内容 · 返回退出", 14f, 0x99ebebf5);
        hint.setSingleLine(true);
        hint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        hint.setPadding(0, a.dp(4), 0, 0);
        brandFoot.addView(hint);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(-1, -2);
        footLp.topMargin = a.dp(8);
        navigation.addView(brandFoot, footLp);
        if (tvActiveCategoryButton != null) {
            final View activeCat = tvActiveCategoryButton;
            railScroll.post(
                    () -> {
                        if (activeCat.isAttachedToWindow() && activeCat.hasFocus()) {
                            railScroll.reveal(activeCat);
                        }
                    });
        }

        TvScrollView initialScroll = createTvRightScroll();
        LinearLayout initialPane = createTvCategoryPane();
        initialScroll.addView(initialPane, new ScrollView.LayoutParams(-1, -2));
        tvRightHost.addView(initialScroll, new FrameLayout.LayoutParams(-1, -1));
        tvActiveScroll = initialScroll;
        a.scroll = initialScroll;
        a.body = initialPane;
        if (!isSubpage && tvSelectedCategory >= 0 && tvSelectedCategory < TV_CAT_COUNT) {
            tvCategoryScrolls[tvSelectedCategory] = initialScroll;
            tvCategoryPanes[tvSelectedCategory] = initialPane;
        }
        renderTvRightHeader(initialPane, title, note);
        if (!isSubpage) {
            scheduleTvCategoryPrewarm();
        }
        if (tvActiveCategoryButton != null) {
            a.tvInitialFocus = tvActiveCategoryButton;
        }
        if (tvActiveCategoryButton != null
                && (a.current == null || a.current.focus == null || a.current.focus.isEmpty())) {
            final View initialCat = tvActiveCategoryButton;
            a.ui.post(
                    () -> {
                        if (initialCat.isAttachedToWindow()
                                && (a.current == null
                                        || a.current.focus == null
                                        || a.current.focus.isEmpty())) {
                            initialCat.requestFocus();
                        }
                    });
        }
    }

    private TvScrollView createTvRightScroll() {
        TvScrollView scroller = new TvScrollView(a);
        scroller.readingMode = true;
        scroller.setFocusFrameEnabled(false);
        scroller.setFillViewport(true);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setClipChildren(false);
        scroller.setClipToPadding(false);
        return scroller;
    }

    private LinearLayout createTvCategoryPane() {
        LinearLayout pane = a.vertical();
        pane.setClipChildren(false);
        pane.setClipToPadding(false);
        pane.setPadding(a.dp(8), a.dp(4), a.dp(16), a.dp(56));
        return pane;
    }

    private void scheduleTvCategoryPrewarm() {
        if (tvRightHost == null || a.isFinishing()) return;
        final int ticket = a.generation;
        final FrameLayout host = tvRightHost;
        host.post(
                () -> {
                    if (a.isFinishing() || a.generation != ticket || !host.isAttachedToWindow()) {
                        return;
                    }
                    syncTvCategoryRightFocusLink(tvSelectedCategory);
                    reconcileMissingRestoredRowFocus();
                });
    }

    private void reconcileMissingRestoredRowFocus() {
        if (a.current == null || a.current.focus == null || a.current.focus.isEmpty()) return;
        String wanted = a.current.focus;
        View exact = MainActivity.findVisibleFocusableByTag(a.root, wanted);
        if (exact != null) return;
        // Requested right-pane row disappeared (e.g. conditional item hidden): land on nearest
        // visible row in the active category instead of stranding focus.
        String wantedCatId = TvSettingsRegistry.categoryIdForRowTag(wanted);
        if (wantedCatId != null
                && wantedCatId.equals(TvSettingsRegistry.specAt(tvSelectedCategory).id)) {
            View fallback = resolveTargetRightControl(tvSelectedCategory);
            if (fallback != null && fallback.getTag() instanceof String) {
                a.current.focus = (String) fallback.getTag();
                fallback.requestFocus();
            }
        }
    }

    private TvScrollView ensureTvCategoryScroll(final int catIndex, boolean active) {
        TvScrollView existing = tvCategoryScrolls[catIndex];
        if (existing != null) return existing;
        LinearLayout prevBody = a.body;
        int prevBuilding = tvBuildingCategory;
        tvBuildingCategory = catIndex;
        TvScrollView scroller = createTvRightScroll();
        LinearLayout pane = createTvCategoryPane();
        scroller.addView(pane, new ScrollView.LayoutParams(-1, -2));
        tvCategoryScrolls[catIndex] = scroller;
        tvCategoryPanes[catIndex] = pane;
        tvCategoryFirstControls[catIndex] = null;
        tvCategoryControls[catIndex].clear();
        tvCategoryControlTags[catIndex].clear();
        a.body = pane;
        TvSettingsRegistry.CategorySpec spec = TvSettingsRegistry.specAt(catIndex);
        try {
            renderTvRightHeader(pane, spec.title, spec.subtitle);
            renderTvCategoryRows(catIndex);
        } finally {
            tvBuildingCategory = prevBuilding;
            a.body = active ? pane : prevBody;
        }
        syncTvCategoryRightFocusLink(catIndex);
        if (active) {
            scroller.setVisibility(View.VISIBLE);
            scroller.setFocusable(true);
            scroller.setAlpha(1f);
            scroller.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
            tvRightHost.addView(scroller, new FrameLayout.LayoutParams(-1, -1));
        } else {
            scroller.setFocusable(false);
            scroller.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            scroller.setAlpha(0.002f);
            tvRightHost.addView(scroller, 0, new FrameLayout.LayoutParams(-1, -1));
            scroller.postOnAnimation(
                    () -> {
                        if (scroller.isAttachedToWindow() && tvSelectedCategory != catIndex) {
                            scroller.setAlpha(0f);
                            scroller.setVisibility(View.INVISIBLE);
                        }
                    });
        }
        return scroller;
    }

    private void renderTvCategoryRows(int catIndex) {
        switch (catIndex) {
            case TV_CAT_SOURCES:
                tvSourcesRows();
                break;
            case TV_CAT_PLAYBACK:
                tvPlaybackRows();
                break;
            case TV_CAT_SUBTITLE_DANMU:
                tvSubtitleDanmuRows();
                break;
            case TV_CAT_APPEARANCE:
                tvAppearanceRemoteRows();
                break;
            case TV_CAT_DATA_SYNC:
                tvDataSyncRows();
                break;
            case TV_CAT_UPDATES:
                tvUpdatesDiagRows();
                break;
            default:
                tvSourcesRows();
                break;
        }
    }

    private void renderTvRightHeader(LinearLayout content, String title, String note) {
        TextView section = a.text(title, 25, TvV17Theme.TEXT);
        section.setTypeface(null, Typeface.BOLD);
        content.addView(section);
        if (note != null && !note.isEmpty()) {
            TextView noteView = a.text(note, 14f, 0xa8ebebf5);
            noteView.setLineSpacing(a.dp(2), 1.12f);
            noteView.setPadding(0, a.dp(6), 0, a.dp(18));
            content.addView(noteView);
        } else {
            a.gap(content, 16);
        }
    }

    private void tvSectionHeader(String title) {
        TextView head = a.text(title, 14f, 0x99d6dff0);
        head.setTag("settings-section:" + title);
        head.setTypeface(null, Typeface.BOLD);
        head.setFocusable(false);
        head.setClickable(false);
        head.setPadding(a.dp(6), a.dp(10), a.dp(6), a.dp(8));
        a.body.addView(head, new LinearLayout.LayoutParams(-1, -2));
    }

    private void updateTvCategoryRenderBinding(int catIndex) {
        if (a.current == null) return;
        final String catId = TvSettingsRegistry.specAt(catIndex).id;
        a.current.render = () -> new SettingsScreen(a).openTvCategoryById(catId, null, false);
    }

    private View resolveTargetRightControl(int catIndex) {
        if (catIndex < 0 || catIndex >= TV_CAT_COUNT) return tvFirstRightControl;
        java.util.List<View> controls = tvCategoryControls[catIndex];
        java.util.List<View> visibleControls = new java.util.ArrayList<>();
        java.util.List<String> visibleTags = new java.util.ArrayList<>();
        for (int i = 0; i < controls.size(); i++) {
            View v = controls.get(i);
            if (v != null
                    && v.getVisibility() == View.VISIBLE
                    && v.isFocusable()
                    && v.isEnabled()) {
                visibleControls.add(v);
                visibleTags.add(v.getTag() instanceof String ? (String) v.getTag() : "");
            }
        }
        if (visibleControls.isEmpty()) return tvCategoryFirstControls[catIndex];
        String catId = TvSettingsRegistry.specAt(catIndex).id;
        String savedTag = TV_LAST_ROW_TAG_BY_CAT.get(catId);
        Integer savedIdxObj = TV_LAST_ROW_IDX_BY_CAT.get(catId);
        int savedIdx = savedIdxObj != null ? savedIdxObj : -1;
        int idx = TvSettingsRegistry.resolveNearestVisibleRowIndex(visibleTags, savedTag, savedIdx);
        return idx >= 0 && idx < visibleControls.size()
                ? visibleControls.get(idx)
                : visibleControls.get(0);
    }

    private void syncTvCategoryRightFocusLink(int catIndex) {
        if (catIndex < 0 || catIndex >= TV_CAT_COUNT) return;
        View catBtn = tvCategoryViews.get(catIndex);
        View target = resolveTargetRightControl(catIndex);
        if (catBtn != null && target != null) {
            catBtn.setNextFocusRightId(target.getId());
        }
        if (catIndex == tvSelectedCategory) {
            tvFirstRightControl = target;
        }
    }

    private void recordTvRightRowFocus(int catIndex, View control) {
        if (catIndex < 0 || catIndex >= TV_CAT_COUNT || control == null) return;
        String catId = TvSettingsRegistry.specAt(catIndex).id;
        String tag = control.getTag() instanceof String ? (String) control.getTag() : "";
        int idx = tvCategoryControls[catIndex].indexOf(control);
        if (!tag.isEmpty()) {
            TV_LAST_ROW_TAG_BY_CAT.put(catId, tag);
        }
        if (idx >= 0) {
            TV_LAST_ROW_IDX_BY_CAT.put(catId, idx);
        }
        View catBtn = tvCategoryViews.get(catIndex);
        if (catBtn != null) {
            catBtn.setNextFocusRightId(control.getId());
        }
        if (catIndex == tvSelectedCategory) {
            tvFirstRightControl = control;
        }
    }

    private void switchTvCategoryInPlace(int catIndex, boolean moveFocusToRight) {
        if (tvRightHost == null || a.isFinishing()) return;
        if (catIndex < 0 || catIndex >= TV_CAT_COUNT) catIndex = TV_CAT_SOURCES;
        TvScrollView targetScroll = ensureTvCategoryScroll(catIndex, true);
        boolean changed = (catIndex != tvSelectedCategory) || tvActiveScroll != targetScroll;
        if (changed) {
            int prevSelected = tvSelectedCategory;
            if (tvActiveScroll != null && tvActiveScroll != targetScroll) {
                tvActiveScroll.cancelMotion();
                tvActiveScroll.setAlpha(0f);
                tvActiveScroll.setVisibility(View.INVISIBLE);
                tvActiveScroll.setFocusable(false);
                tvActiveScroll.setDescendantFocusability(
                        android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
            tvSelectedCategory = catIndex;
            tvActiveCategoryButton = tvCategoryViews.get(catIndex);
            tvActiveScroll = targetScroll;
            a.scroll = targetScroll;
            a.body = tvCategoryPanes[catIndex];
            if (targetScroll.getScrollY() != 0) targetScroll.scrollTo(0, 0);
            targetScroll.setVisibility(View.VISIBLE);
            targetScroll.setFocusable(true);
            targetScroll.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
            targetScroll.setAlpha(1f);

            if (!tvDirectEntryMode && a.prefs != null && a.ui != null) {
                if (pendingCategoryPrefWrite != null) {
                    a.ui.removeCallbacks(pendingCategoryPrefWrite);
                }
                final String catId = TvSettingsRegistry.specAt(catIndex).id;
                pendingCategoryPrefWrite =
                        () -> {
                            pendingCategoryPrefWrite = null;
                            if (a != null && a.prefs != null) {
                                a.prefs.edit().putString(Prefs.TV_SETTINGS_LAST_CATEGORY, catId).apply();
                            }
                        };
                a.ui.postDelayed(pendingCategoryPrefWrite, 350L);
            }
            syncTvCategoryRightFocusLink(catIndex);
            Runnable prevRef = tvCategoryRefreshers.get(prevSelected);
            if (prevRef != null && prevSelected != catIndex) prevRef.run();
            Runnable currRef = tvCategoryRefreshers.get(catIndex);
            if (currRef != null) currRef.run();
            updateTvCategoryRenderBinding(catIndex);
        }
        View targetControl = resolveTargetRightControl(catIndex);
        if (moveFocusToRight && targetControl != null) {
            targetControl.requestFocus();
        }
    }

    void registerTvRightControl(final View control) {
        if (control == null) return;
        if (control.getId() == View.NO_ID) control.setId(View.generateViewId());
        final int targetCat = tvBuildingCategory >= 0 ? tvBuildingCategory : tvSelectedCategory;
        View catBtn =
                (targetCat >= 0 && targetCat < TV_CAT_COUNT)
                        ? tvCategoryViews.get(targetCat)
                        : tvActiveCategoryButton;
        if (catBtn != null) {
            control.setNextFocusLeftId(catBtn.getId());
        }
        if (targetCat >= 0 && targetCat < TV_CAT_COUNT) {
            tvCategoryControls[targetCat].add(control);
            tvCategoryControlTags[targetCat].add(
                    control.getTag() instanceof String ? (String) control.getTag() : "");
            if (tvCategoryFirstControls[targetCat] == null) {
                tvCategoryFirstControls[targetCat] = control;
                if (catBtn != null) catBtn.setNextFocusRightId(control.getId());
                if (targetCat == tvSelectedCategory) {
                    tvFirstRightControl = control;
                }
            }
            final View.OnFocusChangeListener existing = control.getOnFocusChangeListener();
            control.setOnFocusChangeListener(
                    (v, focused) -> {
                        if (existing != null) existing.onFocusChange(v, focused);
                        if (focused) {
                            recordTvRightRowFocus(targetCat, control);
                        }
                    });
        } else if (tvFirstRightControl == null) {
            tvFirstRightControl = control;
            if (catBtn != null) catBtn.setNextFocusRightId(control.getId());
        }
    }

    void tvCategory(LinearLayout parent, final int catIndex, String title, String tag) {
        final LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(a.dp(14), a.dp(11), a.dp(16), a.dp(11));
        row.setTag(tag);
        row.setId(View.generateViewId());
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setClickable(true);
        a.pressFeedback(row);

        MobileShell.SettingIconView icon =
                new MobileShell.SettingIconView(
                        a, MobileShell.SettingIconView.kindForSetting(tag, title));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(a.dp(30), a.dp(30));
        iconLp.rightMargin = a.dp(12);
        row.addView(icon, iconLp);

        final TextView label = a.text(title, 15.5f, MainActivity.WHITE);
        label.setTypeface(null, Typeface.BOLD);
        label.setSingleLine(true);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

        final boolean reducedTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        final int idleFill = reducedTrans ? 0xff303541 : 0x00000000;
        final int idleStroke = 0x00000000;
        final int activeFill = 0x36ffffff;
        final int activeStroke = 0x36ffffff;
        final int focusFill = 0xfff5f5f7;
        final int focusStroke = android.graphics.Color.TRANSPARENT;
        final int strokePx = Math.max(1, a.dp(1));
        final android.graphics.drawable.GradientDrawable rowBg =
                TvV17Surface.rounded(idleFill, a.dp(14), idleStroke, strokePx);
        row.setBackground(rowBg);
        final FocusMotion.SpringHandle rowSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        row,
                        1.03f,
                        p -> {
                            boolean active = (catIndex == tvSelectedCategory);
                            int baseFill = active ? activeFill : idleFill;
                            int baseStroke = active ? activeStroke : idleStroke;
                            int baseText = active ? MainActivity.WHITE : 0xc8e4ebf5;
                            rowBg.setColor(FocusMotion.lerpColor(baseFill, focusFill, p));
                            rowBg.setStroke(
                                    strokePx, FocusMotion.lerpColor(baseStroke, focusStroke, p));
                            int textCol = FocusMotion.lerpColor(baseText, 0xff101013, p);
                            if (label.getCurrentTextColor() != textCol) {
                                label.setTextColor(textCol);
                            }
                            icon.setFocusProgress(p);
                        });
        tvCategoryRefreshers.put(catIndex, rowSpring::refresh);
        tvCategoryViews.put(catIndex, row);
        rowSpring.refresh();
        row.setOnFocusChangeListener(
                (v, focused) -> {
                    rowSpring.setFocused(focused);
                    if (focused && catIndex != tvSelectedCategory) {
                        if (pendingTvCategorySwitch != null && a.ui != null) {
                            a.ui.removeCallbacks(pendingTvCategorySwitch);
                            pendingTvCategorySwitch = null;
                        }
                        long delayMs =
                                tvCategorySwitchDebounceMs(
                                        a.reduced, FocusMotion.isRapidKeyRepeatActive());
                        if (delayMs <= 0L || a.ui == null) {
                            pendingTvCategoryTarget = -1;
                            switchTvCategoryInPlace(catIndex, false);
                        } else {
                            pendingTvCategoryTarget = catIndex;
                            pendingTvCategorySwitch =
                                    () -> {
                                        pendingTvCategorySwitch = null;
                                        pendingTvCategoryTarget = -1;
                                        if (row.hasFocus()
                                                && row.isAttachedToWindow()
                                                && catIndex != tvSelectedCategory) {
                                            switchTvCategoryInPlace(catIndex, false);
                                        }
                                    };
                            a.ui.postDelayed(pendingTvCategorySwitch, delayMs);
                        }
                    }
                });
        row.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                            && event != null
                            && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                            && (pendingTvCategoryTarget == catIndex
                                    || catIndex != tvSelectedCategory)) {
                        if (pendingTvCategorySwitch != null && a.ui != null) {
                            a.ui.removeCallbacks(pendingTvCategorySwitch);
                            pendingTvCategorySwitch = null;
                        }
                        pendingTvCategoryTarget = -1;
                        switchTvCategoryInPlace(catIndex, true);
                        return true;
                    }
                    return false;
                });
        row.setOnClickListener(
                v -> {
                    if (pendingTvCategorySwitch != null && a.ui != null) {
                        a.ui.removeCallbacks(pendingTvCategorySwitch);
                        pendingTvCategorySwitch = null;
                    }
                    pendingTvCategoryTarget = -1;
                    switchTvCategoryInPlace(catIndex, true);
                });
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, a.dp(50));
        size.bottomMargin = a.dp(8);
        parent.addView(row, size);
        if (catIndex == tvSelectedCategory) tvActiveCategoryButton = row;
    }

    private void tvUpdatesDiagRows() {
        final UpdateManager updates = UpdateManager.get(a);
        String installed = UpdateManager.installedVersion(a);
        UpdateManager.Release rel = updates.available;
        String statusDetail =
                updates.busy
                        ? (updates.message
                                + (updates.percent >= 0 ? " · " + updates.percent + "%" : ""))
                        : (rel != null
                                ? ("发现应用新版 " + rel.version + " · " + updates.message)
                                : ("当前应用版本 "
                                        + installed
                                        + " · "
                                        + updates.message
                                        + "（刷新片源请去「片源与直播」）"));
        link(
                rel != null
                        ? (updates.ready() ? "立即安装新版 " + rel.version : "下载并更新至 " + rel.version)
                        : "检查软件更新",
                statusDetail,
                "settings-update-action",
                () -> {
                    if (updates.busy) {
                        updates.cancel();
                        a.refresh();
                    } else if (updates.ready() || rel != null) {
                        open(() -> new UpdateScreen(a).show());
                    } else {
                        updates.check(true);
                        a.toast("正在检查软件新版…");
                        open(() -> new UpdateScreen(a).show());
                    }
                });
        link(
                "自动更新策略",
                UpdateScreen.modeName(updates.mode()),
                "settings-update-mode",
                () -> {
                    String[] modes = {"notify", "download", "off"};
                    new AppDialog.Builder(a)
                            .setTitle("软件更新方式")
                            .setMessage("自动检查至少间隔六小时，仅在应用首页运行时发起。播放过程中不弹出更新窗口；安装始终由你确认。")
                            .setSingleChoiceItems(
                                    new String[] {"自动检查并提醒", "自动下载后提醒", "仅手动检查"},
                                    java.util.Arrays.asList(modes).indexOf(updates.mode()),
                                    (d, n) -> {
                                        updates.setMode(modes[n]);
                                        a.refresh();
                                    })
                            .setNegativeButton("返回", null)
                            .show();
                });
        link("运行日志", "查看本机最近异常与诊断记录", "settings-logs", this::diagnostics);
        if (!a.privateMode) {
            int pendingCrashes = CrashReportStore.loadUnsubmittedReports(a.getFilesDir()).size();
            String crashSub =
                    pendingCrashes > 0
                            ? ("待提交 " + pendingCrashes + " 条崩溃日志 · 自动提交 GitHub Issue / 扫码导出")
                            : "闪退自动留痕，支持一键提交 GitHub Issue 或扫码导出脱敏日志";
            link(
                    "崩溃日志与问题反馈",
                    crashSub,
                    "settings-crash-feedback",
                    () -> CrashReportDialog.show(a, true));
        }

        link(
                "打开完整软件更新中心",
                "查看更新通道、版本信息、下载进度与安装包校验",
                "settings-update-full",
                () -> open(() -> new UpdateScreen(a).show()));
        a.paragraph(
                "Kino "
                        + installed
                        + " · github.com/Poixtig/Kino。本产品仅为播放与内容管理工具，不含任何影视资源；内容与配置请自行合法获取。");
    }

    void link(String title, String detail, String key, Runnable action) {
        boolean tv = true;
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(
                a.dp(tv ? 22 : 18), a.dp(tv ? 18 : 14), a.dp(tv ? 22 : 18), a.dp(tv ? 18 : 14));
        MobileShell.SettingIconView icon =
                new MobileShell.SettingIconView(
                        a, MobileShell.SettingIconView.kindForSetting(key, title));
        LinearLayout.LayoutParams iconLp =
                new LinearLayout.LayoutParams(a.dp(tv ? 36 : 38), a.dp(tv ? 36 : 38));
        iconLp.rightMargin = a.dp(tv ? 16 : 14);
        row.addView(icon, iconLp);

        boolean inlineValue = tv && detail != null && !detail.isEmpty() && detail.length() <= 20;
        LinearLayout copy = a.vertical();
        final TextView titleView = a.text(title, tv ? 16 : 17, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        copy.addView(titleView);
        final TextView caption;
        if (!inlineValue && detail != null && !detail.isEmpty()) {
            caption = a.text(detail, 14f, 0xa8ebebf5);
            caption.setPadding(0, a.dp(3), 0, 0);
            copy.addView(caption);
        } else {
            caption = null;
        }
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));

        final TextView rightValue;
        if (inlineValue) {
            rightValue = a.text(detail, 14, 0xb8ebebf5);
            rightValue.setSingleLine(true);
            rightValue.setPadding(a.dp(10), 0, a.dp(8), 0);
            row.addView(rightValue);
        } else {
            rightValue = null;
        }
        final TextView chevron = a.text("›", 22, 0x88ebebf5);
        row.addView(chevron);
        row.setTag(key);
        row.setId(View.generateViewId());
        row.setFocusable(tv);
        row.setFocusableInTouchMode(tv);
        row.setClickable(true);
        final int surface =
                tv && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
                        ? 0xee1c212b
                        : 0xbf1a1f29;
        final int strokePx = Math.max(1, a.dp(1));
        final android.graphics.drawable.GradientDrawable rowBg =
                tv
                        ? TvV17Surface.rounded(
                                surface, a.dp(14), android.graphics.Color.TRANSPARENT, 0)
                        : null;
        row.setBackground(tv ? rowBg : a.bg(0xff222226, 14));
        final FocusMotion.SpringHandle tvRowSpring =
                tv
                        ? FocusMotion.bindCustomSpring(
                                a,
                                row,
                                1.018f,
                                p -> {
                                    rowBg.setColor(FocusMotion.lerpColor(surface, 0xfff5f5f7, p));
                                    rowBg.setStroke(0, android.graphics.Color.TRANSPARENT);
                                    titleView.setTextColor(
                                            FocusMotion.lerpColor(
                                                    MainActivity.WHITE, 0xff101013, p));
                                    if (caption != null) {
                                        caption.setTextColor(
                                                FocusMotion.lerpColor(0xa8ebebf5, 0xff48484a, p));
                                    }
                                    if (rightValue != null) {
                                        rightValue.setTextColor(
                                                FocusMotion.lerpColor(0xb8ebebf5, 0xff3a3a3c, p));
                                    }
                                    chevron.setTextColor(
                                            FocusMotion.lerpColor(0x88ebebf5, 0xff636366, p));
                                    icon.setFocusProgress(p);
                                })
                        : null;
        row.setOnFocusChangeListener(
                (v, f) -> {
                    if (!tv) {
                        FocusMotion.style(
                                a,
                                row,
                                f,
                                0xff222226,
                                0xff37373e,
                                14,
                                MainActivity.WHITE,
                                MainActivity.WHITE,
                                true,
                                1.008f);
                        return;
                    }
                    tvRowSpring.setFocused(f);
                });
        if (tv) {
            a.pressFeedback(row);
            registerTvRightControl(row);
        } else {
            MobileShell.bindCardTouchFeedback(a, row, a.bg(0xff222226, 14), a.bg(0xff303038, 14));
        }
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = a.dp(14);
        a.body.addView(row, size);
    }

    void open(Runnable page) {
        a.open(new MainActivity.Screen(page), true);
    }

    void show() {
        if (a.isTvDevice()) {
            String savedCat =
                    a.prefs != null ? a.prefs.getString(Prefs.TV_SETTINGS_LAST_CATEGORY, "") : "";
            String initialCatId = TvSettingsRegistry.resolveInitialHomeEntryCategory(savedCat);
            openTvCategoryById(initialCatId, null, false);
            return;
        }
        page("设置", "");
        link("首页与壁纸", "", "settings-appearance", () -> open(this::appearance));
        link("播放与字幕", "", "settings-playback", () -> open(this::playback));
        link("搜索与数据", "", "settings-data", () -> open(this::data));
        link("软件更新", "", "settings-updates", () -> open(() -> new UpdateScreen(a).show()));
    }

    void openTvCategoryById(String categoryIdOrLegacy, String targetRowTag, boolean directEntry) {
        tvDirectEntryMode = directEntry;
        int idx = TvSettingsRegistry.resolveCategoryIndex(categoryIdOrLegacy);
        TvSettingsRegistry.CategorySpec spec = TvSettingsRegistry.specAt(idx);
        page(spec.title, spec.subtitle);
        renderTvCategoryRows(idx);
        syncTvCategoryRightFocusLink(idx);
        updateTvCategoryRenderBinding(idx);
        if (targetRowTag != null && !targetRowTag.trim().isEmpty()) {
            final String wanted = targetRowTag.trim();
            if (a.current != null) a.current.focus = wanted;
            a.ui.post(
                    () -> {
                        View target = MainActivity.findVisibleFocusableByTag(a.root, wanted);
                        if (target != null) {
                            target.requestFocus();
                        } else {
                            View fallback = resolveTargetRightControl(idx);
                            if (fallback != null) fallback.requestFocus();
                        }
                    });
        }
    }

    private boolean hasConfiguredSites() {
        return a.config != null && a.config.sites != null && !a.config.sites.isEmpty();
    }

    private void tvSourcesRows() {
        boolean configured = hasConfiguredSites();
        if (configured) {
            link("管理订阅", "切换订阅、多源合并自动分组或管理线路", "settings-source-manager", a::chooseOrImport);
            link("导入订阅", "手机扫码、遥控输入或本地包（支持多行地址自动分组）", "settings-import", a::importDialog);
        } else {
            link("导入订阅", "手机扫码、遥控输入或本地包（首次使用请先导入配置源）", "settings-import", a::importDialog);
            link("管理订阅", "切换订阅、多源合并自动分组或管理线路", "settings-source-manager", a::chooseOrImport);
        }
        if (!a.privateMode) {
            link(
                    "片库视图",
                    "浏览已连接的媒体库，或切换到订阅片源",
                    "settings-library-view",
                    () -> TvMediaLibraryPicker.chooseView(a));
        }
        link(
                "搜索源核验",
                "一键核验全部可搜索源，自动跳过异常和重复项",
                "settings-source-check",
                () -> TvSourceCheckDialog.show(a));
        link(
                "全局手机伴侣（按需配对 · 扫码同步）",
                "按需开启并生成 128 位配对令牌，支持遥控、搜索、源/线路管理、多仓订阅与日志导出",
                "settings-qr-remote-console",
                () -> KinoCompanionServer.showQrDialog(a));
        toggle(
                "开机自动启用手机伴侣服务",
                Prefs.COMPANION_AUTO_START,
                false,
                () -> {
                    boolean autoStart = a.prefs.getBoolean(Prefs.COMPANION_AUTO_START, false);
                    if (autoStart && !a.privateMode) {
                        KinoCompanionServer.start(a);
                    } else {
                        KinoCompanionServer.stop();
                    }
                });
        link(
                "立即刷新全部订阅源",
                SourceController.subscriptionAutoUpdateSummary(a) + "（刷新片源列表，非软件升级）",
                "settings-refresh-subs",
                () -> SourceController.runDailyAutoUpdateIfNeeded(a, true));
        link(
                "电视直播源",
                "导入或管理多份 M3U / TXT / JSON 直播源",
                "settings-live-import",
                () -> SourceController.showLiveImportDialog(a));
        String epgAddr = a.prefs.getString(Prefs.LIVE_EPG_URL, "");
        link(
                "节目单 (EPG)",
                epgAddr.isEmpty()
                        ? "支持 .xml / .xml.gz 节目单与回看时移（默认读取列表 x-tvg-url）"
                        : "当前：" + epgAddr,
                "settings-live-epg",
                () -> SourceController.showEpgDialog(a));
        toggle("导入的订阅源每天自动更新", Prefs.SUBSCRIPTION_AUTO_UPDATE, true, null);
        if (a.config != null && a.config.depots.length() > 1) {
            link(
                    "切换影视仓线路",
                    "当前订阅包含 " + a.config.depots.length() + " 个子仓库，点击切换",
                    "settings-depots",
                    () -> SourcePicker.showWarehouses(a));
        }
        link(
                "网盘与账号",
                "网盘扫码登录、凭据与网盘顺序（由配置提供）",
                "settings-accounts",
                () -> AccountPanel.show(a, null));
        link(
                "挂载 AList 网盘 / 媒体库",
                AlistAccounts.statusSummary(a),
                "settings-alist-mount",
                () -> AlistAccounts.openManager(a, a::refresh));
        link(
                "存储权限（网盘扫码 Cookie 保存）",
                a.storagePermissionStatusText(),
                "settings-storage-permission",
                () -> {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        a.openTvStoragePermissionSettings();
                    } else {
                        a.requestRuntimeStoragePermission(a::refresh);
                    }
                });
        link(
                "TMDB 高清剧照与官方艺术字",
                TvTmdbArtworkClient.statusSummary(a),
                "settings-tmdb-artwork",
                () -> TvTmdbArtworkClient.showSettingsDialog(a, a::refresh));
        link(
                "MDBList 多元评分",
                TvMdbListClient.statusSummary(a),
                "settings-mdblist-ratings",
                () -> TvMdbListClient.showSettingsDialog(a, a::refresh));

        Runnable buildAdvancedRows =
                () -> {
                    tvSectionHeader("高级");
                    ints(
                            "同时搜索的来源数",
                            Prefs.SEARCH_THREADS,
                            new String[] {"2 个 · 轻量", "4 个 · 均衡", "6 个 · 快速", "8 个 · 极速"},
                            new int[] {2, 4, 6, 8},
                            8);
                    ints(
                            "单个来源等待时间",
                            Prefs.SEARCH_TIMEOUT,
                            new String[] {"6 秒 · 极速", "10 秒 · 均衡", "20 秒 · 宽松", "30 秒"},
                            new int[] {6, 10, 20, 30},
                            10);
                    toggle(
                            "异步 JS 源 WebView 兜底引擎",
                            Prefs.WEBVIEW_JS_FALLBACK,
                            true,
                            a::closeEngines);
                    toggle("启用来源扩展", Prefs.EXPERIMENTAL_CSP, true, a::closeEngines);
                    toggle("仅允许 HTTPS 插件", Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false, a::closeEngines);
                    String udpxyAddr = a.prefs.getString(Prefs.LIVE_UDPXY_URL, "");
                    link(
                            "组播转单播网关 (udpxy)",
                            udpxyAddr.isEmpty()
                                    ? "配置路由器 udpxy / rtp2httpd 地址播放原画 1080i50 / 4K 组播源"
                                    : "当前：" + udpxyAddr,
                            "settings-live-udpxy",
                            () -> SourceController.showUdpxyDialog(a));
                    toggle("直播优先最高画质与 IPv6", Prefs.LIVE_HIGH_QUALITY, true, null);
                    toggle("跨源同名频道智能聚合", Prefs.LIVE_MERGE_SOURCES, true, null);
                    toggle("直播 1080i 隔行抗撕裂优化", Prefs.LIVE_DEINTERLACE_1080I, true, null);
                    toggle("直播右上角常显时间", Prefs.TV_LIVE_TOP_RIGHT_CLOCK, true, null);
                };
        boolean deferOffscreen = a.ui != null
                        && !tvDirectEntryMode
                        && (a.current == null
                                || a.current.focus == null
                                || a.current.focus.isEmpty())
                        && tvCategoryPanes[TV_CAT_SOURCES] != null
                        && a.body == tvCategoryPanes[TV_CAT_SOURCES];
        if (deferOffscreen) {
            final LinearLayout targetPane = tvCategoryPanes[TV_CAT_SOURCES];
            final int ticket = a.generation;
            targetPane.postOnAnimation(
                    () -> {
                        if (a.isFinishing()
                                || a.generation != ticket
                                || tvCategoryPanes[TV_CAT_SOURCES] != targetPane) {
                            return;
                        }
                        LinearLayout prevBody = a.body;
                        int prevBuilding = tvBuildingCategory;
                        tvBuildingCategory = TV_CAT_SOURCES;
                        a.body = targetPane;
                        try {
                            buildAdvancedRows.run();
                        } finally {
                            tvBuildingCategory = prevBuilding;
                            a.body = prevBody;
                        }
                        syncTvCategoryRightFocusLink(TV_CAT_SOURCES);
                    });
        } else {
            buildAdvancedRows.run();
        }
    }

    private void tvPlaybackRows() {
        toggle(
                "MPV · HDMI 音频直通",
                "仅透传 HDMI 设备声明支持的音轨；关闭后由电视解码",
                Prefs.TV_MPV_PASSTHROUGH,
                false,
                null);
        // 电视端每次进入剧集默认 1.0× 原速（同剧连播保持，返回主页自动重置）
        if (a.prefs != null && Math.abs(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) - 1f) > 0.001f) {
            a.prefs.edit().putFloat(Prefs.PLAY_SPEED, 1f).apply();
        }
        toggle("内核预热", "启动后后台预加载解码与原盘代理，加快首帧起播", Prefs.PLAYER_PREWARM, true, null);
        toggle("进详情页自动播放", "进入详情页加载剧集后自动开始续播或第 1 集", Prefs.AUTO_PLAY_DETAIL, false, null);
        toggle("自动播放下一集", Prefs.AUTO_NEXT, true, null);
        ints(
                "常显片名艺术字",
                Prefs.TV_PLAYBACK_TITLE_LOGO_MODE,
                PlayerChrome.LOGO_MODES,
                new int[] {0, 1, 2},
                PlayerChrome.resolvePersistentLogoMode(a.prefs));
        toggle(
                "纯净片源名称",
                "显示层自动屏蔽片源名中的花哨图标，仅保留源名称与规格/类型（不改原订阅数据）",
                Prefs.CLEAN_SOURCE_NAMES,
                true,
                () -> {
                    SourceDisplayName.refreshFromPrefs(a);
                    SourcePicker.invalidatePickerCache();
                });
        ints(
                "艺术字位置",
                Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION,
                PlayerChrome.LOGO_POSITIONS,
                new int[] {0, 1, 2},
                0);
        ints(
                "艺术字大小",
                Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE,
                PlayerChrome.LOGO_SIZES,
                new int[] {0, 1, 2},
                1);
        toggle(
                "暂停时允许屏保",
                "开启后，暂停画面可由系统或桌面屏保接管；关闭后暂停时保持亮屏。",
                Prefs.TV_PAUSE_SCREENSAVER,
                true,
                null);
        ints(
                "画面比例",
                Prefs.ASPECT,
                new String[] {"适应", "铺满", "16:9", "4:3", "裁切填充"},
                new int[] {0, 1, 2, 3, 4},
                0);
        link(
                "跳过片头片尾",
                buildSkipSettingsSummary(),
                "setting-" + Prefs.VIDEO_SKIP_RECORDS,
                this::showUnifiedSkipSettingsMenu);
        ints(
                "循环播放",
                Prefs.REPEAT_MODE,
                new String[] {"关闭", "单集循环", "列表循环"},
                new int[] {0, 1, 2},
                0);
        ints(
                "音效",
                Prefs.AUDIO_EFFECT,
                new String[] {"原声", "影院", "人声清晰", "柔和低音"},
                new int[] {0, 1, 2, 3},
                0);
        ints(
                "人声与响度增益",
                Prefs.LOUDNESS_BOOST,
                new String[] {"关闭", "+4 dB", "+8 dB", "+12 dB"},
                new int[] {0, 4, 8, 12},
                0);
        ints(
                "画面色彩",
                Prefs.PICTURE_EFFECT,
                new String[] {"原始", "明亮", "影院", "柔和"},
                new int[] {0, 1, 2, 3},
                0);

        tvSectionHeader("兼容与缓冲");
        ints(
                "播放器内核",
                Prefs.PLAYER_ENGINE,
                new String[] {
                    "Exo (Media3 · 默认)",
                    "MPV 高画质 (libmpv · HDR / Anime4K / ASS)",
                    "IJK 兼容模式 (Media3 + FFmpeg)",
                    "系统播放器"
                },
                new int[] {0, 3, 2, 1},
                0);
        ints(
                "解码方式",
                Prefs.DECODER_MODE,
                new String[] {"自动", "硬件解码", "软件解码优先"},
                new int[] {0, 1, 2},
                0);
        ints(
                "画面输出",
                Prefs.VIDEO_OUTPUT,
                new String[] {"保真输出 · HDR 与流畅度优先", "兼容输出 · 支持应用内调色"},
                new int[] {0, 1},
                0);
        toggle("4K HDR 隧道模式", Prefs.TUNNELED_PLAYBACK, false, null);
        toggle("MPV HDR 自动峰值色调映射 (libplacebo)", Prefs.HDR_TONE_MAPPING, true, null);
        toggle("MPV Anime4K 实时超分滤镜", Prefs.ANIME4K_ENABLED, false, null);
        toggle("HLS 伪装分片实时修正代理", Prefs.HLS_PROXY_ENABLED, true, null);
        toggle("去除 m3u8 插播广告", "自动识别并跳过点播 m3u8 中混入的异源插播广告片段", Prefs.HLS_AD_STRIP, true, null);
        ints(
                "直链本地分块缓存",
                Prefs.MEDIA_CACHE_MB,
                new String[] {"关闭", "128 MB", "256 MB（默认）", "512 MB", "1024 MB"},
                new int[] {0, 128, 256, 512, 1024},
                256);
        ints(
                "网盘传输模式",
                Prefs.NETDISK_TRANSPORT_MODE,
                new String[] {"自动（默认 · 自适应稳健/冲刺）", "稳健（6 通道 · 512 KiB）", "冲刺（8 通道 · 1 MiB）"},
                new int[] {0, 1, 2},
                0);
        toggle("Rust 高速流媒体引擎（实验 · 异常自动回退）", Prefs.RUST_STREAM_ENGINE, false, null);
        ints(
                "网络缓冲",
                Prefs.BUFFER_SECONDS,
                new String[] {"50 秒（默认 · 均衡）", "100 秒 · 弱网预载", "150 秒 · 极限抗抖（受内存上限约束）"},
                new int[] {50, 100, 150},
                50);
        toggle("优先使用兼容音频解码", Prefs.SOFTWARE_AUDIO, false, null);
        toggle("优先选择 AAC 音轨", Prefs.PREFER_AAC, false, null);
        link("解码组件", "查看本机已加载的音频与视频扩展", "settings-decoders", () -> open(this::decoders));
        a.paragraph(
                "看片有画无声或音画不同步时可开启「兼容音频解码」（不影响视频硬解）；部分旧电视或回音壁播放杜比多声道无声时，可开启「优先选择 AAC 音轨」。");
    }

    private void openDanmuPanelFromSettings() {
        DanmuSettingsPanel.showAppDialog(
                a,
                a.isTvDevice(),
                null,
                d -> {
                    if (!a.isFinishing()
                            && (android.os.Build.VERSION.SDK_INT < 17 || !a.isDestroyed())) {
                        a.refresh();
                    }
                });
    }

    private void tvSubtitleDanmuRows() {
        // Row 1: 自动加载片源弹幕
        toggle("自动加载片源弹幕", "片源自带弹幕可独立使用，无需配置自定义服务（以后播放沿用）", Prefs.DANMAKU_DEFAULT, true, null);
        DanmuSettingsPanel.DanmuConfig dmCfg = DanmuSettingsPanel.loadConfig(a, a.isTvDevice());
        String dmSummary = DanmuSettingsPanel.formatConfigSummary(dmCfg);
        link("弹幕服务与偏好", dmSummary, "setting-danmu-panel", this::openDanmuPanelFromSettings);
        int subSize = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, 45));
        int subBottom = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24));
        int subStyle = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
        link(
                "字幕大小与位置（全屏预览调校）",
                "字号 "
                        + subSize
                        + " · 底部高度 "
                        + subBottom
                        + "dp · "
                        + SubtitleOverlayView.STYLE_LABELS[subStyle],
                "setting-" + Prefs.SUBTITLE_SIZE,
                () -> PlaybackControls.showSubtitleAdjuster(a, null, a::refresh));
        ints(
                "字幕样式",
                Prefs.SUBTITLE_STYLE,
                SubtitleOverlayView.STYLE_LABELS,
                new int[] {0, 1, 2, 3, 4, 5, 6, 7},
                0);
        ints(
                "默认音轨偏好",
                Prefs.AUDIO_TRACK_PREFERENCE,
                new String[] {"智能原声（优先影片原声，避开解说音轨）", "优先中文 / 国语", "优先原声 / 片源默认"},
                new int[] {0, 1, 2},
                0);

        // 弹幕显示区域、字号透明度与屏蔽规则统一收口于上方「弹幕服务与偏好」面板。
        a.paragraph("片源自带弹幕、插件推送弹幕与本地弹幕文件均可独立使用，无需配置自定义服务地址；填写自定义服务后仅在片源未提供弹幕时参与匹配。");
    }

    private void tmdbArtworkDialog() {
        LinearLayout form = a.vertical();
        form.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        form.addView(
                a.text(
                        "可用遥控器输入，也可用手机扫描输入框旁的二维码。填入 TMDB API Key 或 API Read Access Token 后，选择「保存」。",
                        14,
                        MainActivity.WHITE));
        android.widget.EditText input = new android.widget.EditText(a, null, 0);
        input.setSingleLine(true);
        input.setTextColor(MainActivity.WHITE);
        input.setHintTextColor(MainActivity.MUTED);
        input.setHint(TmdbArtwork.configured(a) ? "已配置 · 输入新凭据可替换" : "API Key / Read Access Token");
        input.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(
                TvQrInputHelper.wrap(a, input, "TMDB 凭据", false, true, false, null),
                new LinearLayout.LayoutParams(-1, a.dp(48)));
        android.widget.ImageView logo = new android.widget.ImageView(a);
        logo.setImageResource(R.drawable.tmdb_attribution);
        logo.setContentDescription("TMDB");
        logo.setScaleType(android.widget.ImageView.ScaleType.FIT_START);
        form.addView(logo, new LinearLayout.LayoutParams(a.dp(84), a.dp(20)));
        form.addView(
                a.text(
                        "This product uses the TMDB API but is not endorsed or certified by TMDB.",
                        12,
                        MainActivity.MUTED));
        new AppDialog.Builder(a)
                .setTitle("TMDB 海报来源与致谢")
                .setView(form)
                .setPositiveButton(
                        "保存",
                        (d, w) -> {
                            String value = input.getText().toString().trim();
                            if (!value.isEmpty()) saveTmdbCredential(value);
                        })
                .setNeutralButton("移除凭据", (d, w) -> saveTmdbCredential(""))
                .setNegativeButton("返回", null)
                .show();
    }

    private void saveTmdbCredential(String value) {
        a.worker.execute(
                () -> {
                    try {
                        TmdbArtwork.configure(a, value);
                        TvTmdbArtworkClient.saveConfig(
                                a,
                                value == null ? "" : value.trim(),
                                TvTmdbArtworkClient.getApiProxy(a),
                                TvTmdbArtworkClient.getImageProxy(a));
                        TvTmdbArtworkClient.clearCache();
                        ImmersivePoster.trimMemory(
                                android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE);
                        a.ui.post(() -> a.toast(value.isEmpty() ? "已移除 TMDB 凭据" : "已保存 TMDB 凭据"));
                    } catch (Exception invalid) {
                        a.ui.post(() -> a.toast("未能保存，请检查凭据格式及设备安全存储"));
                    }
                });
    }

    private void tvAppearanceRemoteRows() {
        addTvHomeSectionsCapsuleCard();
        toggle("选集详情卡", "显示每集剧照和小结，关闭后使用原版集数按钮", Prefs.TV_EPISODE_CARDS, true, null);
        toggle("快进预览小窗", "移动进度时在节点上方预览画面，关闭后使用原版进度提示", Prefs.TV_SEEK_PREVIEW, true, null);
        // Legacy duplicate TMDB artwork row removed in v0.0.72 (unified under 片源与直播 -> TMDB 高清剧照与官方艺术字)
        toggle(
                "在线补充分集资料",
                "公开剧集缺少资料时，查询 TMDB 或 TVmaze；个人媒体库沿用自身资料",
                Prefs.TV_EPISODE_METADATA,
                true,
                null);
        link(
                "分集资料来源",
                "TVmaze · CC BY-SA，查看来源与授权",
                "setting-episode-credits",
                () -> {
                    try {
                        a.startActivity(
                                new android.content.Intent(
                                        android.content.Intent.ACTION_VIEW,
                                        Uri.parse("https://www.tvmaze.com/api#licensing")));
                    } catch (android.content.ActivityNotFoundException noBrowser) {
                        new AppDialog.Builder(a)
                                .setTitle("TVmaze · CC BY-SA")
                                .setMessage(
                                        "分集原文及剧照来源于 TVmaze。资料授权与归属：https://www.tvmaze.com/api#licensing")
                                .setPositiveButton("关闭", null)
                                .show();
                    }
                });
        toggle("详情页海报背景", "关闭后直接显示剧集信息和播放操作", Prefs.TV_DETAIL_ARTWORK, true, null);
        int currentDockStyle = a.useLeftDock() ? 1 : 0;
        String[] dockLabels = new String[] {"顶部极简顶栏（推荐）", "左侧悬浮图标轨"};
        link(
                "首页导航栏位置",
                dockLabels[currentDockStyle],
                "setting-" + Prefs.TV_DOCK_POSITION,
                () ->
                        new AppDialog.Builder(a)
                                .setTitle("首页导航栏位置")
                                .setMessage(
                                        "顶部极简无框顶栏在下滚时自动渐隐，按上键瞬间唤出；左侧悬浮图标轨未聚焦时仅展示极窄线性图标，按左键丝滑展开。")
                                .setSingleChoiceItems(
                                        dockLabels,
                                        currentDockStyle,
                                        (d, which) -> {
                                            android.content.SharedPreferences.Editor ed =
                                                    a.prefs.edit();
                                            if (which == 0) {
                                                ed.putInt(Prefs.TV_NAVIGATION_MODE, 0)
                                                        .putInt(Prefs.TV_DOCK_POSITION, 1);
                                            } else {
                                                ed.putInt(Prefs.TV_NAVIGATION_MODE, 1);
                                            }
                                            ed.apply();
                                            a.refresh();
                                        })
                                .setNegativeButton("返回", null)
                                .show());
        link(
                "自定义导航栏顺序与名称",
                TvNavConfig.summaryLabel(a),
                "setting-tv-nav-custom",
                () -> TvNavCustomizeDialog.show(a, a::refresh));
        addTvBackgroundStudioInline(true);
        ints(
                "播放界面样式",
                Prefs.TV_PLAYER_STYLE,
                new String[] {"极简无框影院（默认）", "专业双层无大框仪表面板"},
                new int[] {0, 1},
                0);
        boolean modernPlayerStyle = a.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0;
        link(
                "播放工具条按钮顺序",
                TvPlayerToolbarOrder.settingsSummary(
                        a.prefs.getString(Prefs.TV_PLAYER_TOOLBAR_ORDER, ""), modernPlayerStyle),
                "setting-" + Prefs.TV_PLAYER_TOOLBAR_ORDER,
                this::showTvToolbarOrderDialog);
        link(
                "界面大小",
                TvLayoutPolicy.percent(a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100))
                        + "% · 按钮、文字与图标一起调整",
                "setting-ui_scale_percent",
                () -> {
                    String[] scaleLabels = new String[] {"标准 · 自动适配", "放大 · 110%", "更大 · 120%"};
                    int[] scaleValues = new int[] {100, 110, 120};
                    int curScale =
                            a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100) == 120
                                    ? 2
                                    : a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100) == 110 ? 1 : 0;
                    new AppDialog.Builder(a)
                            .setTitle("界面大小")
                            .setMessage("标准会自动适配屏幕分辨率。观看距离较远时可放大；选择后界面重新载入。")
                            .setSingleChoiceItems(
                                    scaleLabels,
                                    curScale,
                                    (d, n) -> {
                                        a.prefs
                                                .edit()
                                                .putInt(Prefs.UI_SCALE_PERCENT, scaleValues[n])
                                                .apply();
                                        a.recreate();
                                    })
                            .setNegativeButton("返回", null)
                            .show();
                });
        ints(
                "导航栏字体与按钮大小",
                Prefs.NAV_SCALE_PERCENT,
                new String[] {"紧凑 · 85%", "标准 · 100%", "偏大 · 115%", "大号 · 130%", "特大 · 140%"},
                new int[] {85, 100, 115, 130, 140},
                100);
        ints(
                "每行海报",
                Prefs.HOME_COLUMNS,
                new String[] {"最多 5 张 · 舒展", "最多 6 张", "最多 7 张", "最多 8 张"},
                new int[] {5, 6, 7, 8},
                5);
        int savedGlassPref = TvGlassTier.clampPref(a.prefs.getInt(Prefs.TV_GLASS_TIER, 0));
        int effectiveGlass = TvGlassTier.currentTier(a);
        link(
                "界面毛玻璃质感",
                TvGlassTier.tierSummaryLabel(savedGlassPref, effectiveGlass),
                "setting-" + Prefs.TV_GLASS_TIER,
                () -> {
                    String[] labels =
                            new String[] {
                                "自动推荐（按系统版本与内存智能分级）",
                                "影院通透玻璃（多层镜面高光与静态景深）",
                                "平衡柔光玻璃（Android 6.0+ 全机型流畅）",
                                "极简高对比（省电 / 低内存盒子推荐）"
                            };
                    new AppDialog.Builder(a)
                            .setTitle("界面毛玻璃质感")
                            .setMessage("为保证遥控滑动稳定 60fps，仅对导航栏、播控卡片与弹窗应用液态玻璃高光；低内存设备自动省电降级。")
                            .setSingleChoiceItems(
                                    labels,
                                    savedGlassPref,
                                    (d, n) -> {
                                        a.prefs.edit().putInt(Prefs.TV_GLASS_TIER, n).apply();
                                        com.pilipala.glass.GlassworkSurface.invalidateBackdrop(
                                                a.root);
                                        a.refresh();
                                    })
                            .setNegativeButton("返回", null)
                            .show();
                });
        toggle("遥控焦点轻触音效", Prefs.TV_FOCUS_SOUND, true, TvFocusSound::invalidateEnabledCache);
        toggle(
                "减少透明效果",
                Prefs.REDUCED_TRANSPARENCY,
                false,
                () -> com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root));
        toggle(
                "减少动态效果",
                Prefs.REDUCED,
                false,
                () -> a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false));

        tvSectionHeader("播放页界面与提示");
        toggle("播放中右上角显示进度与时间", Prefs.TV_PLAYER_TOP_RIGHT_HUD, true, null);
        link(
                "播放中底部细进度条",
                PlayerHudPrefs.isSlimProgressEnabled(a) ? "开启" : "关闭",
                "setting-" + PlayerHudPrefs.KEY_SLIM_PROGRESS,
                () -> {
                    PlayerHudPrefs.setSlimProgressEnabled(
                            a, !PlayerHudPrefs.isSlimProgressEnabled(a));
                    a.refresh();
                });
        link(
                "起播画质规格提示",
                PlayerHudPrefs.isStartSpecHudEnabled(a) ? "开启" : "关闭",
                "setting-" + PlayerHudPrefs.KEY_START_SPEC_HUD,
                () -> {
                    PlayerHudPrefs.setStartSpecHudEnabled(
                            a, !PlayerHudPrefs.isStartSpecHudEnabled(a));
                    a.refresh();
                });
    }

    private void tvDataSyncRows() {
        link("观看历史", "查看、继续播放或删除本机观看记录", "settings-history", () -> open(a::historyPage));
        if (!a.privateMode) {
            link(
                    "多端网络同步",
                    CloudSyncDialog.statusSummary(a),
                    "settings-cloud-sync",
                    () -> CloudSyncDialog.show(a, a::refresh));
        }
        link(
                "备份配置与偏好",
                "导出配置与偏好，请妥善保管；不含插件单独保存的登录状态",
                "settings-backup",
                () -> pick(45, "application/json", true));
        link(
                "还原配置与偏好",
                "从 Kino 备份文件还原",
                "settings-restore",
                () -> pick(46, "application/json", false));
        File localSafe = SettingsBackupEngine.lastSafeBackupFile(a);
        if (!a.privateMode && localSafe != null && localSafe.isFile() && localSafe.length() > 0) {
            link(
                    "从本机安全备份副本还原",
                    "读取上次有效导出的保护副本（" + SettingsBackupEngine.formatBackupSize(localSafe.length()) + "），防止覆盖写坏后丢数据",
                    "settings-restore-safe-copy",
                    () -> SettingsBackupEngine.restoreFromLocalSafeCopy(a));
        }

        tvSectionHeader("缓存与重置");
        link(
                "缓存管理（自动清理 / 上限 / 手动清理）",
                TvCacheManager.summaryText(a),
                "settings-cache-manager",
                () -> TvCacheManager.showDialog(a, a::refresh));
        link(
                "清除搜索记录",
                "清除最近搜索，保留网盘登录",
                "settings-clear-history",
                () ->
                        confirm(
                                "清除搜索记录？",
                                () -> {
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    a.refresh();
                                }));
        link(
                "重置观看历史（保留损坏备份）",
                "清空本机观看记录并解除损坏锁定，已生成的本地备份继续保留",
                "settings-reset-history",
                () ->
                        confirm(
                                "重置观看历史（保留损坏备份）？",
                                () -> {
                                    final boolean wasCorrupted =
                                            WatchHistory.isCorrupted()
                                                    || a.prefs.getBoolean(
                                                            WatchHistory.CORRUPTED_PREF, false);
                                    final java.util.List<WatchHistory.Entry> prev =
                                            wasCorrupted
                                                    ? java.util.Collections.emptyList()
                                                    : a.watchHistory();
                                    a.clearWatchHistory(
                                            () -> {
                                                if (!wasCorrupted) {
                                                    CloudSyncDialog.onHistoryCleared(a, prev);
                                                }
                                                a.toast("已重置观看历史");
                                                a.refresh();
                                            });
                                }));
        link(
                "恢复播放与外观默认设置",
                "保留来源配置和网盘登录",
                "settings-reset",
                () ->
                        confirm(
                                "恢复默认设置？",
                                () -> {
                                    android.content.SharedPreferences.Editor edit = a.prefs.edit();
                                    for (String key : KEYS) edit.remove(key);
                                    edit.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER);
                                    edit.remove(Prefs.TV_SETTINGS_LAST_CATEGORY);
                                    edit.apply();
                                    resetTvNavigationMemory();
                                    TvNavConfig.reset(a);
                                    TvHomeSections.reset(a);
                                    a.reduced = false;
                                    a.recreate();
                                }));
    }

    void decoders() {
        page("解码组件", "组件随应用安装，无需另外下载解码包。");
        a.paragraph(DecoderSupport.description());
    }

    void openConfigSiteHome(Cms.Site targetSite) {
        a.prefs.edit().putString(Prefs.SELECTED_SITE, targetSite.key).apply();
        a.back.clear();
        a.open(new MainActivity.Screen(a::home), false);
    }

    interface AccountChoice {
        void accept(int index);
    }

    void showAccountActionPicker(
            String title, String subtitle, String[] labels, AccountChoice handleChoice) {
        new AppDialog.Builder(a)
                .setTitle(title)
                .setItems(labels, (d, which) -> handleChoice.accept(which))
                .setNegativeButton("关闭", null)
                .show();
    }

    static Cms.Video findSortCard(java.util.List<Cms.Video> videos) {
        if (videos == null) return null;
        for (Cms.Video v : videos) {
            if (v == null) continue;
            String id = v.id == null ? "" : v.id.toLowerCase(java.util.Locale.ROOT);
            String act = v.action == null ? "" : v.action.toLowerCase(java.util.Locale.ROOT);
            String title = v.title == null ? "" : v.title;
            if (id.contains("pan_order")
                    || id.contains("panorder")
                    || id.contains("panpaixu")
                    || act.contains("pan_order")
                    || act.contains("panorder")
                    || act.contains("panpaixu")
                    || title.contains("优先顺序")
                    || title.contains("搜索顺序")
                    || title.contains("网盘排序")
                    || title.contains("网盘顺序")
                    || title.contains("盘序")) {
                return v;
            }
        }
        return null;
    }

    static Cms.Video findDirectDriveCard(java.util.List<Cms.Video> videos, String driveKey) {
        if (videos == null || driveKey == null || driveKey.trim().isEmpty()) return null;
        String target = driveKey.trim().toLowerCase(java.util.Locale.ROOT);
        Cms.Video fallback = null;
        for (Cms.Video v : videos) {
            if (v == null) continue;
            String title = v.title == null ? "" : v.title.trim();
            String id = v.id == null ? "" : v.id.toLowerCase(java.util.Locale.ROOT);
            String act = v.action == null ? "" : v.action.toLowerCase(java.util.Locale.ROOT);
            if (title.contains("清除") || title.contains("重置") || id.contains("clear")) {
                continue;
            }
            String detected = PluginDialogStyler.detectDriveKeyFromLabel(title);
            if (detected == null) detected = PluginDialogStyler.detectDriveKeyFromLabel(id);
            if (detected == null) detected = PluginDialogStyler.detectDriveKeyFromLabel(act);
            if (!target.equals(detected)) continue;
            if (title.contains("扫码")
                    || title.contains("二维码")
                    || title.contains("登录")
                    || title.contains("登入")
                    || id.contains("qr")
                    || id.contains("scan")
                    || id.contains("login")) {
                return v;
            }
            if (fallback == null) fallback = v;
        }
        return fallback;
    }

    void openDirectDriveConfigAction(
            Cms.Site targetSite, String driveKey, boolean toggleEnableOnly) {
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        SourceEngine eng = a.engine(targetSite);
                        String homeRaw = eng.home();
                        java.util.List<Cms.Category> cats = Cms.categories(homeRaw);
                        Cms.Listing homeList = null;
                        try {
                            homeList = Cms.listing(homeRaw);
                        } catch (Throwable ignored) {
                        }
                        Cms.Video matched =
                                findDirectDriveCard(
                                        homeList != null ? homeList.videos : null, driveKey);
                        if (matched == null && cats != null) {
                            for (Cms.Category c : cats) {
                                String cname = c.name == null ? "" : c.name;
                                String cid =
                                        c.id == null ? "" : c.id.toLowerCase(java.util.Locale.ROOT);
                                if (driveKey.equals(
                                                PluginDialogStyler.detectDriveKeyFromLabel(cname))
                                        || cname.contains("网盘")
                                        || cname.contains("云盘")
                                        || cname.contains("扫码")
                                        || cname.contains("登录")
                                        || cid.contains("pan")
                                        || cid.contains("config")) {
                                    try {
                                        Cms.Listing cl = Cms.listing(eng.category(c.id, 1));
                                        matched = findDirectDriveCard(cl.videos, driveKey);
                                        if (matched != null) break;
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }
                        if (matched != null) {
                            final Cms.Video card = matched;
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing() || ticket != a.generation) return;
                                        PluginDialogStyler.watch(a);
                                        a.openListing(targetSite, card);
                                    });
                            return;
                        }
                        String targetApi =
                                targetSite.api == null
                                        ? ""
                                        : targetSite.api.toLowerCase(java.util.Locale.ROOT);
                        String targetKey =
                                targetSite.key == null
                                        ? ""
                                        : targetSite.key.toLowerCase(java.util.Locale.ROOT);
                        final boolean isMyDriveSpider =
                                targetApi.contains("mydrive") || targetKey.contains("mydrive");
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    if (!toggleEnableOnly && NetdiskQrBubble.isArmedOrShowing()) {
                                        PluginDialogStyler.clearDirectDriveForward();
                                        NetdiskQrBubble.fallbackActiveToLanCookieBubble(a);
                                        return;
                                    }
                                    if (isMyDriveSpider) {
                                        PluginDialogStyler.armDirectDriveForward(
                                                a, driveKey, toggleEnableOnly);
                                        a.sourceAction(targetSite, "LoginShow");
                                    } else {
                                        PluginDialogStyler.clearDirectDriveForward();
                                        openDynamicConfigSiteAction(targetSite, "LoginShow");
                                    }
                                });
                    } catch (Throwable error) {
                        String targetApi =
                                targetSite.api == null
                                        ? ""
                                        : targetSite.api.toLowerCase(java.util.Locale.ROOT);
                        String targetKey =
                                targetSite.key == null
                                        ? ""
                                        : targetSite.key.toLowerCase(java.util.Locale.ROOT);
                        final boolean isMyDriveSpider =
                                targetApi.contains("mydrive") || targetKey.contains("mydrive");
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    if (!toggleEnableOnly && NetdiskQrBubble.isArmedOrShowing()) {
                                        PluginDialogStyler.clearDirectDriveForward();
                                        NetdiskQrBubble.fallbackActiveToLanCookieBubble(a);
                                        return;
                                    }
                                    if (isMyDriveSpider) {
                                        PluginDialogStyler.armDirectDriveForward(
                                                a, driveKey, toggleEnableOnly);
                                        a.sourceAction(targetSite, "LoginShow");
                                    } else {
                                        PluginDialogStyler.clearDirectDriveForward();
                                        openConfigSiteHome(targetSite);
                                    }
                                });
                    }
                });
    }

    void showDynamicVideoPicker(
            Cms.Site targetSite, String title, java.util.List<Cms.Video> videos) {
        if (videos == null || videos.isEmpty()) {
            openConfigSiteHome(targetSite);
            return;
        }
        String[] labels = new String[videos.size() + 1];
        for (int i = 0; i < videos.size(); i++) {
            Cms.Video v = videos.get(i);
            String name = v.title == null ? "" : v.title.trim();
            String rem = v.remarks == null ? "" : v.remarks.trim();
            if (!rem.isEmpty() && !rem.equals(name)) {
                labels[i] = name + " · " + rem;
            } else {
                labels[i] = name;
            }
        }
        labels[videos.size()] = "打开完整配置中心";
        showAccountActionPicker(
                title,
                "选择需要执行的网盘配置操作",
                labels,
                idx -> {
                    if (idx < 0 || idx > videos.size()) return;
                    if (idx == videos.size()) {
                        openConfigSiteHome(targetSite);
                    } else {
                        a.openListing(targetSite, videos.get(idx));
                    }
                });
    }

    void openDynamicConfigCategory(Cms.Site targetSite, Cms.Category cat) {
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        SourceEngine eng = a.engine(targetSite);
                        Cms.Listing list = Cms.listing(eng.category(cat.id, 1));
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    showDynamicVideoPicker(targetSite, cat.name, list.videos);
                                });
                    } catch (Throwable error) {
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    openConfigSiteHome(targetSite);
                                });
                    }
                });
    }

    void openDynamicConfigSiteAction(Cms.Site targetSite, String action) {
        final int ticket = a.generation;
        final boolean wantSort = "panSortShow".equals(action) || "panSourceSortShow".equals(action);
        a.worker.execute(
                () -> {
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        SourceEngine eng = a.engine(targetSite);
                        String homeRaw = eng.home();
                        java.util.List<Cms.Category> cats = Cms.categories(homeRaw);
                        Cms.Listing homeList = null;
                        try {
                            homeList = Cms.listing(homeRaw);
                        } catch (Throwable ignored) {
                        }
                        if (wantSort) {
                            Cms.Video sortCard =
                                    findSortCard(homeList != null ? homeList.videos : null);
                            if (sortCard == null && cats != null) {
                                for (Cms.Category c : cats) {
                                    String cid =
                                            c.id == null
                                                    ? ""
                                                    : c.id.toLowerCase(java.util.Locale.ROOT);
                                    String cname = c.name == null ? "" : c.name;
                                    if (cid.contains("pan")
                                            || cid.contains("config")
                                            || cname.contains("网盘")
                                            || cname.contains("配置")) {
                                        try {
                                            Cms.Listing cl = Cms.listing(eng.category(c.id, 1));
                                            sortCard = findSortCard(cl.videos);
                                            if (sortCard != null) break;
                                        } catch (Throwable ignored) {
                                        }
                                    }
                                }
                            }
                            if (sortCard != null) {
                                final Cms.Video found = sortCard;
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing() || ticket != a.generation) return;
                                            a.openListing(targetSite, found);
                                        });
                                return;
                            }
                        }
                        if (cats != null && !cats.isEmpty()) {
                            final java.util.List<Cms.Category> categoryList = cats;
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing() || ticket != a.generation) return;
                                        String[] labels = new String[categoryList.size() + 1];
                                        for (int i = 0; i < categoryList.size(); i++) {
                                            labels[i] = categoryList.get(i).name;
                                        }
                                        labels[categoryList.size()] = "打开完整配置中心";
                                        showAccountActionPicker(
                                                targetSite.name,
                                                "选择需要配置的网盘或功能分类",
                                                labels,
                                                idx -> {
                                                    if (idx < 0 || idx > categoryList.size())
                                                        return;
                                                    if (idx == categoryList.size()) {
                                                        openConfigSiteHome(targetSite);
                                                    } else {
                                                        openDynamicConfigCategory(
                                                                targetSite, categoryList.get(idx));
                                                    }
                                                });
                                    });
                            return;
                        }
                        if (homeList != null && !homeList.videos.isEmpty()) {
                            final java.util.List<Cms.Video> videos = homeList.videos;
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing() || ticket != a.generation) return;
                                        showDynamicVideoPicker(targetSite, targetSite.name, videos);
                                    });
                            return;
                        }
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    openConfigSiteHome(targetSite);
                                });
                    } catch (Throwable error) {
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || ticket != a.generation) return;
                                    openConfigSiteHome(targetSite);
                                });
                    }
                });
    }

    void accountAction(String action) {
        accountAction(action, null);
    }

    void accountAction(String action, Cms.Site explicitConfigSite) {
        if (a.config != null) {
            Cms.Site fallback = explicitConfigSite;
            if (fallback == null) {
                fallback = AccountPanel.findConfigCenterSite(a);
            }
            if (fallback == null) {
                String currentKey = a.prefs.getString(Prefs.SELECTED_SITE, "");
                if (currentKey != null && !currentKey.isEmpty()) {
                    for (Cms.Site site : a.config.sites) {
                        if (currentKey.equals(site.key)
                                && SourceController.isDedicatedConfigSite(site)) {
                            fallback = site;
                            break;
                        }
                    }
                }
            }
            if (fallback == null) {
                for (Cms.Site site : a.config.sites) {
                    if (site.api != null
                            && site.api.toLowerCase(java.util.Locale.ROOT).contains("mydrive")) {
                        fallback = site;
                        break;
                    }
                    if (fallback == null && SourceController.isDedicatedConfigSite(site)) {
                        fallback = site;
                    }
                }
            }
            if (fallback == null) {
                for (Cms.Site site : a.config.sites) {
                    if (SourceController.isConfigOrNetdiskSite(site)) {
                        fallback = site;
                        break;
                    }
                }
            }
            if (fallback != null) {
                if (!a.available(fallback)) {
                    a.notice("请先在“搜索与数据”中启用来源扩展。");
                    return;
                }
                final Cms.Site targetSite = fallback;
                String api =
                        targetSite.api == null
                                ? ""
                                : targetSite.api.toLowerCase(java.util.Locale.ROOT);
                String key =
                        targetSite.key == null
                                ? ""
                                : targetSite.key.toLowerCase(java.util.Locale.ROOT);
                boolean isMyDrive = api.contains("mydrive") || key.contains("mydrive");
                if (isMyDrive) {
                    a.ensureStoragePermissionForNetdisk(() -> a.sourceAction(targetSite, action));
                    return;
                }
                boolean isPanConfig = api.contains("panconfig") || key.contains("panconfig");
                if (isPanConfig) {
                    if ("LoginShow".equals(action)) {
                        final String[] labels =
                                new String[] {
                                    "夸克网盘扫码登录",
                                    "UC网盘 Cookie 扫码登录",
                                    "UC网盘 TV Token 扫码登录",
                                    "百度网盘扫码登录",
                                    "115网盘扫码登录",
                                    "天翼网盘扫码登录",
                                    "天翼网盘账号密码登录",
                                    "移动云盘扫码登录",
                                    "光鸭网盘扫码登录",
                                    "迅雷云盘扫码登录",
                                    "哔哩哔哩扫码登录",
                                    "123网盘账号密码设置",
                                    "打开完整配置中心"
                                };
                        final String[] codes =
                                new String[] {
                                    "quark",
                                    "uccookie",
                                    "uctoken",
                                    "baidu",
                                    "pan115",
                                    "pan189",
                                    "pan189account",
                                    "pan139",
                                    "guangya",
                                    "thunder",
                                    "bili",
                                    "pan123manual",
                                    "__open_config__"
                                };
                        showAccountActionPicker(
                                "网盘扫码与账号登录",
                                "选择需要扫码或配置凭据的网盘服务",
                                labels,
                                idx -> {
                                    if (idx < 0 || idx >= codes.length) return;
                                    String code = codes[idx];
                                    if ("__open_config__".equals(code)) {
                                        openConfigSiteHome(targetSite);
                                    } else {
                                        a.sourceAction(targetSite, code);
                                    }
                                });
                        return;
                    }
                    if ("pushCkShow".equals(action)) {
                        a.sourceAction(targetSite, "web");
                        return;
                    }
                    if ("panSortShow".equals(action) || "panSourceSortShow".equals(action)) {
                        a.sourceAction(targetSite, "panorder");
                        return;
                    }
                }
                boolean isWexConfig =
                        api.contains("wexconfig")
                                || api.contains("wexokconfig")
                                || key.contains("wexconfig")
                                || key.contains("wexokconfig");
                if (isWexConfig) {
                    if ("panSortShow".equals(action) || "panSourceSortShow".equals(action)) {
                        a.sourceAction(targetSite, "panpaixu");
                        return;
                    }
                    final String[] labels =
                            new String[] {
                                "夸克网盘扫码 / Cookie 设置",
                                "UC网盘扫码 / Cookie 设置①",
                                "UC网盘 TV 扫码设置②",
                                "阿里云盘扫码 / Token 设置",
                                "百度网盘扫码登录",
                                "115网盘扫码 / Cookie 设置",
                                "天翼云盘账号登录",
                                "移动云盘 Cookie 设置",
                                "123云盘账号登录",
                                "迅雷云盘账号登录",
                                "哔哩哔哩扫码 / Cookie 设置",
                                "网盘启用开关设置",
                                "打开完整配置中心"
                            };
                    final String[] codes =
                            new String[] {
                                "quarkcookie",
                                "ucpancookie",
                                "uctvpancookie",
                                "aliyuntoken",
                                "baidupanlogin",
                                "115pancookie",
                                "tianyilogin",
                                "ydyuncookie",
                                "pan123login",
                                "panxunleiuser",
                                "bilicookie",
                                "pankaiguan",
                                "__open_config__"
                            };
                    showAccountActionPicker(
                            "网盘扫码与账号登录",
                            "选择需要扫码或配置凭据的网盘服务",
                            labels,
                            idx -> {
                                if (idx < 0 || idx >= codes.length) return;
                                String code = codes[idx];
                                if ("__open_config__".equals(code)) {
                                    openConfigSiteHome(targetSite);
                                } else {
                                    a.sourceAction(targetSite, code);
                                }
                            });
                    return;
                }
                openDynamicConfigSiteAction(targetSite, action);
                return;
            }
        }
        a.notice("当前配置没有提供网盘账号入口，请先导入支持网盘的配置源。");
    }

    void appearance() {
        if (a.isTvDevice()) {
            openTvCategoryById(TvSettingsRegistry.CAT_APPEARANCE_REMOTE, null, false);
            return;
        }
        page("外观与壁纸", "界面按屏幕分辨率自动适配，支持首页封面自适应柔光、自定义柔光渐变与扫码上传壁纸。");
        appearanceRows();
    }

    void appearanceRows() {
        link(
                "首页壁纸与柔光主题",
                HomeAmbient.activeBackgroundSummary(a),
                "settings-wallpaper",
                () -> open(this::wallpaper));
        if (a.isTvDevice()) {
            addTvBackgroundStudioInline(true);
        }
        link(
                "界面大小",
                TvLayoutPolicy.percent(a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100))
                        + "% · 按钮、文字与图标一起调整",
                "setting-ui_scale_percent",
                () -> {
                    String[] scaleLabels = new String[] {"标准 · 自动适配", "放大 · 110%", "更大 · 120%"};
                    int[] scaleValues = new int[] {100, 110, 120};
                    int curScale =
                            a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100) == 120
                                    ? 2
                                    : a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100) == 110 ? 1 : 0;
                    
                    new AppDialog.Builder(a)
                            .setTitle("界面大小")
                            .setMessage("标准会自动适配屏幕分辨率。观看距离较远时可放大；选择后界面重新载入。")
                            .setSingleChoiceItems(
                                    scaleLabels,
                                    curScale,
                                    (d, n) -> {
                                        a.prefs
                                                .edit()
                                                .putInt(Prefs.UI_SCALE_PERCENT, scaleValues[n])
                                                .apply();
                                        a.recreate();
                                    })
                            .setNegativeButton("返回", null)
                            .show();
                });
        if (a.isTvDevice()) {
            int currentDockStyle = a.useLeftDock() ? 1 : 0;
            String[] dockLabels = new String[] {"顶部极简顶栏（推荐）", "左侧悬浮图标轨"};
            link(
                    "首页导航栏位置",
                    dockLabels[currentDockStyle],
                    "setting-" + Prefs.TV_DOCK_POSITION,
                    () ->
                            new AppDialog.Builder(a)
                                    .setTitle("首页导航栏位置")
                                    .setMessage(
                                            "顶部极简无框顶栏在下滚时自动渐隐，按上键瞬间唤出；左侧悬浮图标轨未聚焦时仅展示极窄线性图标，按左键丝滑展开。")
                                    .setSingleChoiceItems(
                                            dockLabels,
                                            currentDockStyle,
                                            (d, which) -> {
                                                android.content.SharedPreferences.Editor ed =
                                                        a.prefs.edit();
                                                if (which == 0) {
                                                    ed.putInt(Prefs.TV_NAVIGATION_MODE, 0)
                                                            .putInt(Prefs.TV_DOCK_POSITION, 1);
                                                } else {
                                                    ed.putInt(Prefs.TV_NAVIGATION_MODE, 1);
                                                }
                                                ed.apply();
                                                a.refresh();
                                            })
                                    .setNegativeButton("返回", null)
                                    .show());
            link(
                    "自定义导航栏顺序与名称",
                    TvNavConfig.summaryLabel(a),
                    "setting-tv-nav-custom",
                    () -> TvNavCustomizeDialog.show(a, a::refresh));
        }
        ints(
                "导航栏字体与按钮大小",
                Prefs.NAV_SCALE_PERCENT,
                new String[] {"紧凑 · 85%", "标准 · 100%", "偏大 · 115%", "大号 · 130%", "特大 · 140%"},
                new int[] {85, 100, 115, 130, 140},
                100);
        ints(
                "每行海报",
                Prefs.HOME_COLUMNS,
                new String[] {"最多 5 张 · 舒展", "最多 6 张", "最多 7 张", "最多 8 张"},
                new int[] {5, 6, 7, 8},
                5);
        int savedGlassPref = TvGlassTier.clampPref(a.prefs.getInt(Prefs.TV_GLASS_TIER, 0));
        int effectiveGlass = TvGlassTier.currentTier(a);
        link(
                "界面毛玻璃质感",
                TvGlassTier.tierSummaryLabel(savedGlassPref, effectiveGlass),
                "setting-" + Prefs.TV_GLASS_TIER,
                () -> {
                    String[] labels =
                            new String[] {
                                "自动推荐（按系统版本与内存智能分级）",
                                "影院通透玻璃（多层镜面高光与静态景深）",
                                "平衡柔光玻璃（Android 6.0+ 全机型流畅）",
                                "极简高对比（省电 / 低内存盒子推荐）"
                            };
                    new AppDialog.Builder(a)
                            .setTitle("界面毛玻璃质感")
                            .setMessage("为保证遥控滑动稳定 60fps，仅对导航栏、播控卡片与弹窗应用液态玻璃高光；低内存设备自动省电降级。")
                            .setSingleChoiceItems(
                                    labels,
                                    savedGlassPref,
                                    (d, n) -> {
                                        a.prefs.edit().putInt(Prefs.TV_GLASS_TIER, n).apply();
                                        com.pilipala.glass.GlassworkSurface.invalidateBackdrop(
                                                a.root);
                                        a.refresh();
                                    })
                            .setNegativeButton("返回", null)
                            .show();
                });
        toggle("遥控焦点轻触音效", Prefs.TV_FOCUS_SOUND, true, TvFocusSound::invalidateEnabledCache);
                toggle(
                "减少透明效果",
                Prefs.REDUCED_TRANSPARENCY,
                false,
                () -> com.pilipala.glass.GlassworkSurface.invalidateBackdrop(a.root));
        toggle(
                "减少动态效果",
                Prefs.REDUCED,
                false,
                () -> a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false));
    }

    void applyTvBackgroundMode(int mode) {
        int clamped = Prefs.clampBgMode(mode);
        android.content.SharedPreferences.Editor edit =
                a.prefs
                        .edit()
                        .putInt(Prefs.TV_BG_MODE, clamped)
                        .putBoolean(Prefs.WALLPAPER_ENABLED, clamped == Prefs.BG_MODE_WALLPAPER)
                        .putBoolean(
                                Prefs.HOME_AMBIENT,
                                clamped == Prefs.BG_MODE_ADAPTIVE
                                        || clamped == Prefs.BG_MODE_GRADIENT);
        edit.apply();
        a.refresh();
    }

    Button makeStudioPill(String label, String tag, boolean active, Runnable onClick) {
        final Button b = a.button(label, tag, onClick);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setTextSize(14f);
        b.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        b.setMinHeight(a.dp(40));
        b.setMinimumHeight(a.dp(40));
        b.setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8));
        final int restBg = active ? 0xff0a84ff : 0x70262c38;
        final int restStroke = active ? 0x9980c2ff : 0x26ffffff;
        final int strokePx = Math.max(1, a.dp(1));
        final android.graphics.drawable.GradientDrawable pillBg =
                TvV17Surface.rounded(restBg, a.dp(20), restStroke, strokePx);
        b.setBackground(pillBg);
        b.setTextColor(MainActivity.WHITE);
        final FocusMotion.SpringHandle pillSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.042f,
                        p -> {
                            pillBg.setColor(FocusMotion.lerpColor(restBg, 0xfff5f5f7, p));
                            pillBg.setStroke(
                                    strokePx, FocusMotion.lerpColor(restStroke, 0xffffffff, p));
                            b.setTextColor(
                                    FocusMotion.lerpColor(MainActivity.WHITE, 0xff101013, p));
                        });
        b.setOnFocusChangeListener((v, focused) -> pillSpring.setFocused(focused));
        return b;
    }

    private void addTvHomeSectionsCapsuleCard() {
        TvAppearanceStudioSupport.addTvHomeSectionsCapsuleCard(this);
    }

    private void addTvBackgroundStudioInline(boolean compact) {
        TvAppearanceStudioSupport.addTvBackgroundStudioInline(this, compact);
    }

    void wallpaper() {
        TvAppearanceStudioSupport.wallpaper(this);
    }

    void playback() {
        if (a.isTvDevice()) {
            openTvCategoryById(TvSettingsRegistry.CAT_PLAYBACK, null, false);
            return;
        }
        page("播放与字幕", "作为之后播放的默认设置；播放界面中仍可随时调整。");
        playbackRows();
    }

    void playbackRows() {
        if (a.isTvDevice()) {
            ints(
                    "播放界面样式",
                    Prefs.TV_PLAYER_STYLE,
                    new String[] {"极简无框影院（默认）", "专业双层无大框仪表面板"},
                    new int[] {0, 1},
                    0);
            boolean modernPlayerStyle = a.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0;
            link(
                    "播放工具条按钮顺序",
                    TvPlayerToolbarOrder.settingsSummary(
                            a.prefs.getString(Prefs.TV_PLAYER_TOOLBAR_ORDER, ""),
                            modernPlayerStyle),
                    "setting-" + Prefs.TV_PLAYER_TOOLBAR_ORDER,
                    this::showTvToolbarOrderDialog);
        }
        ints(
                "画面输出",
                Prefs.VIDEO_OUTPUT,
                new String[] {"保真输出 · HDR 与流畅度优先", "兼容输出 · 支持应用内调色"},
                new int[] {0, 1},
                0);
        ints(
                "播放器",
                Prefs.PLAYER_ENGINE,
                new String[] {
                    "Exo (Media3 · 默认)",
                    "MPV 高画质 (libmpv · HDR / Anime4K / ASS)",
                    "IJK 兼容模式 (Media3 + FFmpeg)",
                    "系统播放器"
                },
                new int[] {0, 3, 2, 1},
                0);
        ints(
                "解码方式",
                Prefs.DECODER_MODE,
                new String[] {"自动", "硬件解码", "软件解码优先"},
                new int[] {0, 1, 2},
                0);
        toggle("4K HDR 隧道模式", Prefs.TUNNELED_PLAYBACK, false, null);
        toggle("MPV HDR 自动峰值色调映射 (libplacebo)", Prefs.HDR_TONE_MAPPING, true, null);
        toggle("MPV Anime4K 实时超分滤镜", Prefs.ANIME4K_ENABLED, false, null);
        toggle("HLS 伪装分片实时修正代理", Prefs.HLS_PROXY_ENABLED, true, null);
        toggle("去除 m3u8 插播广告", "自动识别并跳过点播 m3u8 中混入的异源插播广告片段", Prefs.HLS_AD_STRIP, true, null);
        ints(
                "直链本地分块缓存",
                Prefs.MEDIA_CACHE_MB,
                new String[] {"关闭", "128 MB", "256 MB（默认）", "512 MB", "1024 MB"},
                new int[] {0, 128, 256, 512, 1024},
                256);
        ints(
                "网盘传输模式",
                Prefs.NETDISK_TRANSPORT_MODE,
                new String[] {"自动（默认 · 自适应稳健/冲刺）", "稳健（6 通道 · 512 KiB）", "冲刺（8 通道 · 1 MiB）"},
                new int[] {0, 1, 2},
                0);
        toggle("Rust 高速流媒体引擎（实验 · 异常自动回退）", Prefs.RUST_STREAM_ENGINE, false, null);
        ints(
                "人声与响度增益",
                Prefs.LOUDNESS_BOOST,
                new String[] {"关闭", "+4 dB", "+8 dB", "+12 dB"},
                new int[] {0, 4, 8, 12},
                0);
        toggle("异步 JS 源 WebView 兜底引擎", Prefs.WEBVIEW_JS_FALLBACK, true, a::closeEngines);
        toggle("优先使用兼容音频解码", Prefs.SOFTWARE_AUDIO, false, null);
        toggle("优先选择 AAC 音轨", Prefs.PREFER_AAC, false, null);
        link("解码组件", "查看本机已加载的音频与视频扩展", "settings-decoders", () -> open(this::decoders));
        ints(
                "画面比例",
                Prefs.ASPECT,
                new String[] {"适应", "铺满", "16:9", "4:3", "裁切填充"},
                new int[] {0, 1, 2, 3, 4},
                0);
        ints(
                "网络缓冲",
                Prefs.BUFFER_SECONDS,
                new String[] {"50 秒（默认 · 均衡）", "100 秒 · 弱网预载", "150 秒 · 极限抗抖（受内存上限约束）"},
                new int[] {50, 100, 150},
                50);
        link(
                "默认速度",
                a.prefs.getFloat(Prefs.PLAY_SPEED, 1) + "×",
                "setting-play_speed",
                () -> {
                    String[] speedLabels =
                            new String[] {"0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×"};
                    float[] speedVals = new float[] {.5f, .75f, 1f, 1.25f, 1.5f, 2f};
                    float curSpeed = a.prefs.getFloat(Prefs.PLAY_SPEED, 1f);
                    int curIdx = 2;
                    for (int i = 0; i < speedVals.length; i++) {
                        if (Math.abs(curSpeed - speedVals[i]) < 0.05f) {
                            curIdx = i;
                            break;
                        }
                    }
                    
                    if (a.prefs != null
                            && Math.abs(a.prefs.getFloat(Prefs.PLAY_SPEED, 1f) - 1f) > 0.001f) {
                        a.prefs.edit().putFloat(Prefs.PLAY_SPEED, 1f).apply();
                    }
                    new AppDialog.Builder(a)
                            .setTitle("默认倍速说明")
                            .setMessage(
                                    "电视端每次从主页或新剧集进入均默认 1.0×"
                                            + " 原速播放；播放中调节的倍速仅在同一部剧连续选集播放时保持，返回主页或切换其他剧集后自动重置为 1.0×。")
                            .setPositiveButton("知道了", null)
                            .show();
                });
        toggle("内核预热", "启动后后台预加载解码与原盘代理，加快首帧起播", Prefs.PLAYER_PREWARM, true, null);
        toggle("进详情页自动播放", "进入详情页加载剧集后自动开始续播或第 1 集", Prefs.AUTO_PLAY_DETAIL, false, null);
        toggle("自动播放下一集", Prefs.AUTO_NEXT, true, null);
        toggle("播放中右上角显示进度与时间", Prefs.TV_PLAYER_TOP_RIGHT_HUD, true, null);
    
        link(
                "起播画质规格提示",
                PlayerHudPrefs.isStartSpecHudEnabled(a) ? "开启" : "关闭",
                "setting-" + PlayerHudPrefs.KEY_START_SPEC_HUD,
                () -> {
                    PlayerHudPrefs.setStartSpecHudEnabled(
                            a, !PlayerHudPrefs.isStartSpecHudEnabled(a));
                    a.refresh();
                });
        link(
                "播放中底部细进度条",
                PlayerHudPrefs.isSlimProgressEnabled(a) ? "开启" : "关闭",
                "setting-" + PlayerHudPrefs.KEY_SLIM_PROGRESS,
                () -> {
                    PlayerHudPrefs.setSlimProgressEnabled(
                            a, !PlayerHudPrefs.isSlimProgressEnabled(a));
                    a.refresh();
                });
        link(
                "跳过片头片尾",
                buildSkipSettingsSummary(),
                "setting-" + Prefs.VIDEO_SKIP_RECORDS,
                this::showUnifiedSkipSettingsMenu);
        ints("循环", Prefs.REPEAT_MODE, new String[] {"关闭", "单集循环", "列表循环"}, new int[] {0, 1, 2}, 0);
        int subSize = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, 45));
        int subBottom = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, 24));
        int subStyle = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
        link(
                a.isTvDevice() ? "字幕大小与位置（全屏预览调校）" : "字幕全屏调试（双指缩放 · 按住拖拽）",
                "字号 "
                        + subSize
                        + " · 底部高度 "
                        + subBottom
                        + "dp · "
                        + SubtitleOverlayView.STYLE_LABELS[subStyle],
                "setting-" + Prefs.SUBTITLE_SIZE,
                () -> PlaybackControls.showSubtitleAdjuster(a, null, a::refresh));
        ints(
                "字幕样式",
                Prefs.SUBTITLE_STYLE,
                SubtitleOverlayView.STYLE_LABELS,
                new int[] {0, 1, 2, 3, 4, 5, 6, 7},
                0);
        ints(
                "自动音轨偏好",
                Prefs.AUDIO_TRACK_PREFERENCE,
                new String[] {"智能原声（优先影片原声，避开解说音轨）", "优先中文 / 国语", "优先原声 / 片源默认"},
                new int[] {0, 1, 2},
                0);
        toggle("自动加载来源弹幕", Prefs.DANMAKU_DEFAULT, true, null);
        DanmuSettingsPanel.DanmuConfig dmCfg = DanmuSettingsPanel.loadConfig(a, a.isTvDevice());
        String dmSummary = DanmuSettingsPanel.formatConfigSummary(dmCfg);
        link("弹幕设置", dmSummary, "setting-danmu-panel", this::openDanmuPanelFromSettings);
        ints(
                "画面色彩",
                Prefs.PICTURE_EFFECT,
                new String[] {"原始", "明亮", "影院", "柔和"},
                new int[] {0, 1, 2, 3},
                0);
        ints(
                "音效",
                Prefs.AUDIO_EFFECT,
                new String[] {"原声", "影院", "人声清晰", "柔和低音"},
                new int[] {0, 1, 2, 3},
                0);
        a.paragraph(
                "有画无声时可开启「兼容音频解码」（保留视频硬解）；旧电视或回音壁播多声道无声时可开启「AAC 优先」。播放界面内的字幕按钮支持在线搜字幕与本地导入。");
    }

    void showTvToolbarOrderDialog() {
        TvToolbarOrderDialog.showTvToolbarOrderDialog(a);
    }

    void showTvToolbarOrderDialogForPlayer(Runnable onApplied, Runnable onBackToMore) {
        TvToolbarOrderDialog.showTvToolbarOrderDialogForPlayer(a, onApplied, onBackToMore);
    }

    void data() {
        page("搜索与数据", "搜索默认识别首拼和全拼，并检索配置中全部可搜索来源。");
        contentRows();
        backupRows();
    }

    void content() {
        if (a.isTvDevice()) {
            openTvCategoryById(TvSettingsRegistry.CAT_SOURCES, null, false);
            return;
        }
        page("内容与连接", "搜索默认识别首拼和全拼，并检索配置中全部可搜索来源。");
        contentRows();
    }

    void backup() {
        if (a.isTvDevice()) {
            openTvCategoryById(TvSettingsRegistry.CAT_DATA_SYNC, null, false);
            return;
        }
        page("数据与备份", "管理同步、备份和本机记录。");
        backupRows();
    }

    void contentRows() {
        ints(
                "同时搜索的来源数",
                Prefs.SEARCH_THREADS,
                new String[] {"2 个 · 轻量", "4 个 · 均衡", "6 个 · 快速", "8 个 · 极速"},
                new int[] {2, 4, 6, 8},
                8);
        ints(
                "单个来源等待时间",
                Prefs.SEARCH_TIMEOUT,
                new String[] {"6 秒 · 极速", "10 秒 · 均衡", "20 秒 · 宽松", "30 秒"},
                new int[] {6, 10, 20, 30},
                10);
        link(
                "导入或更新配置源",
                a.isTvDevice()
                        ? "手机扫码、遥控输入或本地包（支持多行地址自动分组）"
                        : "剪贴板粘贴、网址输入或本地包 (.json/.js/.py/.zip)",
                "settings-import",
                a::importDialog);
        if (a.isTvDevice()) {
            link("已添加源与线路管理", "切换订阅、多源合并自动分组或管理线路", "settings-source-manager", a::chooseOrImport);
        }
        toggle("导入的订阅源每天自动更新", Prefs.SUBSCRIPTION_AUTO_UPDATE, true, null);
        link(
                "立即刷新全部订阅源",
                SourceController.subscriptionAutoUpdateSummary(a),
                "settings-refresh-subs",
                () -> SourceController.runDailyAutoUpdateIfNeeded(a, true));
        link(
                "导入或管理电视直播源",
                "支持叠加多份 M3U / TXT / JSON 源与组播单播配置",
                "settings-live-import",
                () -> SourceController.showLiveImportDialog(a));
        String udpxyAddr = a.prefs.getString(Prefs.LIVE_UDPXY_URL, "");
        link(
                "组播转单播网关 (udpxy)",
                udpxyAddr.isEmpty()
                        ? "配置路由器 udpxy / rtp2httpd 地址播放原画 1080i50 / 4K 组播源"
                        : "当前：" + udpxyAddr,
                "settings-live-udpxy",
                () -> SourceController.showUdpxyDialog(a));
        String epgAddr = a.prefs.getString(Prefs.LIVE_EPG_URL, "");
        link(
                "自定义 XMLTV 节目单 (EPG)",
                epgAddr.isEmpty()
                        ? "支持 .xml / .xml.gz 节目单与回看时移（默认读取列表 x-tvg-url）"
                        : "当前：" + epgAddr,
                "settings-live-epg",
                () -> SourceController.showEpgDialog(a));
        toggle("直播优先最高画质与 IPv6", Prefs.LIVE_HIGH_QUALITY, true, null);
        toggle("跨源同名频道智能聚合", Prefs.LIVE_MERGE_SOURCES, true, null);
        if (a.config != null && a.config.depots.length() > 1) {
            link(
                    "切换影视仓线路",
                    "当前订阅包含 " + a.config.depots.length() + " 个子仓库，点击切换",
                    "settings-depots",
                    () -> SourcePicker.showWarehouses(a));
        }
        toggle("启用来源扩展", Prefs.EXPERIMENTAL_CSP, true, a::closeEngines);
        toggle("仅允许 HTTPS 插件", Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false, a::closeEngines);
        link(
                "网盘与账号",
                "网盘扫码登录、凭据与网盘顺序（由配置提供）",
                "settings-accounts",
                () -> AccountPanel.show(a, null));
        link(
                "挂载 AList 网盘 / 媒体库",
                AlistAccounts.statusSummary(a),
                "settings-alist-mount",
                () -> AlistAccounts.openManager(a, a::refresh));
        link(
                "存储权限（网盘扫码 Cookie 保存）",
                a.storagePermissionStatusText(),
                "settings-storage-permission",
                () -> {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        a.openTvStoragePermissionSettings();
                    } else {
                        a.requestRuntimeStoragePermission(a::refresh);
                    }
                });
        link(
                "TMDB 高清剧照与官方艺术字",
                TvTmdbArtworkClient.statusSummary(a),
                "settings-tmdb-artwork",
                () -> TvTmdbArtworkClient.showSettingsDialog(a, a::refresh));
        link(
                "MDBList 多元评分",
                TvMdbListClient.statusSummary(a),
                "settings-mdblist-ratings",
                () -> TvMdbListClient.showSettingsDialog(a, a::refresh));
    }

    void backupRows() {
        if (!a.privateMode) {
            link(
                    "多端网络同步",
                    CloudSyncDialog.statusSummary(a),
                    "settings-cloud-sync",
                    () -> CloudSyncDialog.show(a, a::refresh));
        }
        link(
                "备份配置与偏好",
                "导出配置与偏好，请妥善保管；不含插件单独保存的登录状态",
                "settings-backup",
                () -> pick(45, "application/json", true));
        link(
                "还原配置与偏好",
                "从 Kino 备份文件还原",
                "settings-restore",
                () -> pick(46, "application/json", false));
        File localSafe = SettingsBackupEngine.lastSafeBackupFile(a);
        if (!a.privateMode && localSafe != null && localSafe.isFile() && localSafe.length() > 0) {
            link(
                    "从本机安全备份副本还原",
                    "读取上次有效导出的保护副本（" + SettingsBackupEngine.formatBackupSize(localSafe.length()) + "），防止覆盖写坏后丢数据",
                    "settings-restore-safe-copy",
                    () -> SettingsBackupEngine.restoreFromLocalSafeCopy(a));
        }
        link("观看历史", "查看、继续播放或删除本机观看记录", "settings-history", () -> open(a::historyPage));
        link(
                "重置观看历史（保留损坏备份）",
                "清空本机观看记录并解除损坏锁定，已生成的本地备份继续保留",
                "settings-reset-history",
                () ->
                        confirm(
                                "重置观看历史（保留损坏备份）？",
                                () -> {
                                    final boolean wasCorrupted =
                                            WatchHistory.isCorrupted()
                                                    || a.prefs.getBoolean(
                                                            WatchHistory.CORRUPTED_PREF, false);
                                    final java.util.List<WatchHistory.Entry> prev =
                                            wasCorrupted
                                                    ? java.util.Collections.emptyList()
                                                    : a.watchHistory();
                                    a.clearWatchHistory(
                                            () -> {
                                                if (!wasCorrupted) {
                                                    CloudSyncDialog.onHistoryCleared(a, prev);
                                                }
                                                a.toast("已重置观看历史");
                                                a.refresh();
                                            });
                                }));
        link(
                "清除搜索记录",
                "清除最近搜索，保留网盘登录",
                "settings-clear-history",
                () ->
                        confirm(
                                "清除搜索记录？",
                                () -> {
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    a.refresh();
                                }));
        link(
                "缓存管理（自动清理 / 上限 / 手动清理）",
                TvCacheManager.summaryText(a),
                "settings-cache-manager",
                () -> TvCacheManager.showDialog(a, a::refresh));
        link(
                "一键清理全部缓存",
                "立即释放封面、高清剧照、艺术字、片单快照与播放临时缓存",
                "settings-clear-images",
                () ->
                        a.worker.execute(
                                () -> {
                                    TvCacheManager.CleanOutcome res =
                                            TvCacheManager.cleanManual(
                                                    a, TvCacheManager.CATEGORY_ALL);
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()) return;
                                                a.toast(res.message);
                                                a.refresh();
                                            });
                                }));
        link("运行日志", "查看本机最近异常与诊断记录", "settings-logs", this::diagnostics);
        if (!a.privateMode) {
            int pendingCrashes = CrashReportStore.loadUnsubmittedReports(a.getFilesDir()).size();
            String crashSub =
                    pendingCrashes > 0
                            ? ("待提交 " + pendingCrashes + " 条崩溃日志 · 自动提交 GitHub Issue / 扫码导出")
                            : "闪退自动留痕，支持一键提交 GitHub Issue 或扫码导出脱敏日志";
            link(
                    "崩溃日志与问题反馈",
                    crashSub,
                    "settings-crash-feedback",
                    () -> CrashReportDialog.show(a, true));
        }

        link(
                "恢复播放与外观默认设置",
                "保留来源配置和网盘登录",
                "settings-reset",
                () ->
                        confirm(
                                "恢复默认设置？",
                                () -> {
                                    android.content.SharedPreferences.Editor edit = a.prefs.edit();
                                    for (String key : KEYS) edit.remove(key);
                                    edit.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER);
                                    edit.apply();
                                    TvNavConfig.reset(a);
                                    TvHomeSections.reset(a);
                                    a.reduced = false;
                                    a.recreate();
                                }));
        a.paragraph(
                "Kino "
                        + UpdateManager.installedVersion(a)
                        + " · github.com/Poixtig/Kino。本产品仅为播放与内容管理工具，不含任何影视资源；内容与配置请自行合法获取。");
    }

    void confirm(String title, Runnable action) {
        new AppDialog.Builder(a)
                .setTitle(title)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, i) -> action.run())
                .show();
    }

    void diagnostics() {
        AppLog.setAppVersion(UpdateManager.installedVersion(a));
        String text = AppLog.dump();
        AppDialog dlg =
                new AppDialog.Builder(a)
                        .setTitle("运行日志")
                        .setMessage(text.isEmpty() ? "当前运行正常，暂无异常或告警记录。" : text)
                        .setPositiveButton(
                                "扫码导出",
                                (d, i) -> CrashReportDialog.showRuntimeLogQrDialog(a))
                        .setNeutralButton(
                                "清空记录",
                                (d, i) -> {
                                    AppLog.clear();
                                    a.toast("已清空运行日志");
                                })
                        .setNegativeButton("关闭", null)
                        .create();
        dlg.show();
        if (dlg.getButton(-1) != null) {
            dlg.getButton(-1).requestFocus();
        }
    }

    void toggle(String title, String key, boolean defaultValue, Runnable after) {
        toggle(title, "", key, defaultValue, after);
    }

    void toggle(
            String title, String subtitleNote, String key, boolean defaultValue, Runnable after) {
        boolean tv = true;
        boolean initial = a.prefs.getBoolean(key, defaultValue);
        LinearLayout row = a.row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(
                a.dp(tv ? 22 : 18), a.dp(tv ? 18 : 14), a.dp(tv ? 22 : 18), a.dp(tv ? 18 : 14));
        MobileShell.SettingIconView icon =
                new MobileShell.SettingIconView(
                        a, MobileShell.SettingIconView.kindForSetting(key, title));
        LinearLayout.LayoutParams iconLp =
                new LinearLayout.LayoutParams(a.dp(tv ? 36 : 38), a.dp(tv ? 36 : 38));
        iconLp.rightMargin = a.dp(tv ? 16 : 14);
        row.addView(icon, iconLp);
        LinearLayout copy = a.vertical();
        final TextView titleView = a.text(title, tv ? 16 : 17, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        copy.addView(titleView);
        final TextView noteView;
        if (subtitleNote != null && !subtitleNote.trim().isEmpty()) {
            noteView = a.text(subtitleNote.trim(), 14f, 0xa8ebebf5);
            noteView.setPadding(0, a.dp(3), 0, 0);
            copy.addView(noteView);
        } else {
            noteView = null;
        }
        final TextView caption = tv ? null : a.text(initial ? "开启" : "关闭", 14f, 0xa8ebebf5);
        if (caption != null) {
            caption.setPadding(0, a.dp(3), 0, 0);
            copy.addView(caption);
        }
        row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));

        final MobileShell.IosSwitchView toggleSwitch = new MobileShell.IosSwitchView(a, initial);
        LinearLayout.LayoutParams switchLp = new LinearLayout.LayoutParams(a.dp(50), a.dp(30));
        switchLp.leftMargin = a.dp(8);
        row.addView(toggleSwitch, switchLp);

        row.setTag("setting-" + key);
        if (tv && (Prefs.TV_EPISODE_CARDS.equals(key) || Prefs.TV_SEEK_PREVIEW.equals(key))) {
            row.setAccessibilityDelegate(
                    new View.AccessibilityDelegate() {
                        @Override
                        public void onInitializeAccessibilityNodeInfo(
                                View v, android.view.accessibility.AccessibilityNodeInfo info) {
                            super.onInitializeAccessibilityNodeInfo(v, info);
                            info.setClassName("android.widget.Switch");
                            info.setContentDescription(title);
                            info.setCheckable(true);
                            info.setChecked(a.prefs.getBoolean(key, defaultValue));
                        }
                    });
        }
        row.setId(View.generateViewId());
        row.setFocusable(tv);
        row.setFocusableInTouchMode(tv);
        row.setClickable(true);
        final int surface =
                tv && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
                        ? 0xee1c212b
                        : 0xbf1a1f29;
        final android.graphics.drawable.GradientDrawable rowBg =
                tv
                        ? TvV17Surface.rounded(
                                surface, a.dp(14), android.graphics.Color.TRANSPARENT, 0)
                        : null;
        row.setBackground(tv ? rowBg : a.bg(0xff222226, 14));
        final FocusMotion.SpringHandle tvRowSpring =
                tv
                        ? FocusMotion.bindCustomSpring(
                                a,
                                row,
                                1.018f,
                                p -> {
                                    rowBg.setColor(FocusMotion.lerpColor(surface, 0xfff5f5f7, p));
                                    rowBg.setStroke(0, android.graphics.Color.TRANSPARENT);
                                    titleView.setTextColor(
                                            FocusMotion.lerpColor(
                                                    MainActivity.WHITE, 0xff101013, p));
                                    icon.setFocusProgress(p);
                                    if (noteView != null) {
                                        noteView.setTextColor(
                                                FocusMotion.lerpColor(0xa8ebebf5, 0xff48484a, p));
                                    }
                                    if (caption != null) {
                                        caption.setTextColor(
                                                FocusMotion.lerpColor(0xa8ebebf5, 0xff48484a, p));
                                    }
                                })
                        : null;
        row.setOnFocusChangeListener(
                (v, f) -> {
                    if (!tv) {
                        FocusMotion.style(
                                a,
                                row,
                                f,
                                0xff222226,
                                0xff37373e,
                                14,
                                MainActivity.WHITE,
                                MainActivity.WHITE,
                                true,
                                1.008f);
                        return;
                    }
                    tvRowSpring.setFocused(f);
                });
        if (tv) {
            a.pressFeedback(row);
            registerTvRightControl(row);
        } else {
            MobileShell.bindCardTouchFeedback(a, row, a.bg(0xff222226, 14), a.bg(0xff303038, 14));
        }
        row.setOnClickListener(
                v -> {
                    final boolean current = a.prefs.getBoolean(key, defaultValue);
                    final boolean nextVal = !current;
                    Runnable applyChange =
                            () -> {
                                a.prefs.edit().putBoolean(key, nextVal).apply();
                                toggleSwitch.setChecked(nextVal, !a.reduced);
                                if (caption != null) caption.setText(nextVal ? "开启" : "关闭");
                                if (after != null) after.run();
                                if (key.equals(Prefs.WALLPAPER_ENABLED)) {
                                    a.refresh();
                                }
                            };
                    if (key.equals(Prefs.EXPERIMENTAL_CSP) && nextVal && !current) {
                        confirm("运行配置源提供的扩展？请仅使用你信任的配置。", applyChange);
                    } else {
                        applyChange.run();
                    }
                });
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.bottomMargin = a.dp(14);
        a.body.addView(row, size);
    }

    void ints(String title, String key, String[] labels, int[] values, int fallback) {
        int current = a.prefs.getInt(key, fallback), selected = 0;
        for (int i = 0; i < values.length; i++) if (current == values[i]) selected = i;
        final int choice = selected;
        link(
                title,
                labels[selected],
                "setting-" + key,
                () -> {
                    
                    new AppDialog.Builder(a)
                            .setTitle(title)
                            .setSingleChoiceItems(
                                    labels,
                                    choice,
                                    (dialog, index) -> {
                                        a.prefs.edit().putInt(key, values[index]).apply();
                                        dialog.dismiss();
                                        a.refresh();
                                    })
                            .setNegativeButton("取消", null)
                            .show();
                });
    }

    void pick(int request, String mime, boolean create) {
        if (a.privateMode && (request == 45 || request == 46)) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份");
            return;
        }
        if ((request == 45 || request == 46) && SettingsBackupEngine.isBackupRestoreInFlight()) {
            a.toast("正在后台还原备份，请稍候…");
            return;
        }
        try {
            Intent intent =
                    new Intent(
                            create ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType(mime);
            if (create) intent.putExtra(Intent.EXTRA_TITLE, SettingsBackupEngine.defaultBackupFileName());
            a.startActivityForResult(intent, request);
        } catch (Exception error) {
            a.notice("电视没有文件选择器。壁纸也可以通过图片地址导入；文件导入导出需要安装文件管理器。");
        }
    }

    void wallpaperUrl() {
        AddressInput input = new AddressInput(a, "https://…/wallpaper.jpg", "");
        new AppDialog.Builder(a)
                .setTitle("壁纸图片地址")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "导入",
                        (d, i) -> {
                            String address = input.value();
                            if (!Cms.isHttp(address)) {
                                a.notice("请输入 HTTP 或 HTTPS 图片地址。");
                                return;
                            }
                            a.worker.execute(
                                    () -> {
                                        try {
                                            java.net.HttpURLConnection connection =
                                                    (java.net.HttpURLConnection)
                                                            new java.net.URL(
                                                                            Cms.normalizeHttp(
                                                                                    address))
                                                                    .openConnection();
                                            connection.setConnectTimeout(15000);
                                            connection.setReadTimeout(15000);
                                            try (InputStream stream = connection.getInputStream()) {
                                                saveWallpaper(a, stream);
                                            } finally {
                                                connection.disconnect();
                                            }
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing() || a.isDestroyed()) return;
                                                        a.refresh();
                                                        a.toast("壁纸已更新");
                                                    });
                                        } catch (Exception error) {
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing() || a.isDestroyed()) return;
                                                        a.notice("图片无法读取，请检查图片地址和格式。");
                                                    });
                                        }
                                    });
                        })
                .show();
    }

    static void saveWallpaper(MainActivity a, InputStream stream) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int length;
        while ((length = stream.read(chunk)) != -1) {
            if (bytes.size() + length > 16 * 1024 * 1024) throw new IOException("Image too large");
            bytes.write(chunk, 0, length);
        }
        byte[] data = bytes.toByteArray();
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("Invalid image");
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize > 1920
                || options.outHeight / options.inSampleSize > 1080) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length, options);
        if (image == null) throw new IOException("Invalid image");
        File temporary = new File(a.getFilesDir(), "wallpaper.tmp");
        try {
            try (OutputStream output = new FileOutputStream(temporary)) {
                if (!image.compress(Bitmap.CompressFormat.JPEG, 90, output))
                    throw new IOException("Encoding failed");
            }
            if (!temporary.renameTo(new File(a.getFilesDir(), "wallpaper.jpg")))
                throw new IOException("Unable to save wallpaper");
        } finally {
            image.recycle();
            temporary.delete();
        }
        a.prefs
                .edit()
                .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_WALLPAPER)
                .putBoolean(Prefs.WALLPAPER_ENABLED, true)
                .apply();
    }

    static final String[] KEYS = Prefs.KEYS;


    /** Shared backup archive byte limit delegated to {@link SettingsBackupEngine}. */
    static final int MAX_BACKUP_BYTES = SettingsBackupEngine.MAX_BACKUP_BYTES;

    static void result(MainActivity a, int request, Uri uri) {
        SettingsBackupEngine.result(a, request, uri);
    }

    static void applyRestorablePrefsSnapshot(
            android.content.SharedPreferences prefs,
            org.json.JSONObject settings,
            boolean notifyListeners)
            throws IOException {
        SettingsBackupEngine.applyRestorablePrefsSnapshot(prefs, settings, notifyListeners);
    }

    private String buildSkipSettingsSummary() {
        boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        boolean countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a);
        String head =
                cloudOn
                        ? ("云端自动跳过：开启 · " + PlayerHudPrefs.skipAutoModeLabel(countdownOn))
                        : "云端自动跳过：关闭 · 仅使用本地片头片尾记录";
        return head + " · 点击展开菜单";
    }

    private void showUnifiedSkipSettingsMenu() {
        boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        boolean countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a);
        int skipRecordCount = PlaybackControls.countVideoSkipRecords(a);
        int v2MarkerCount = a.isTvDevice() ? VideoMarkerRepository.count(a) : 0;
        String recordSummary =
                a.isTvDevice()
                        ? ("本剧规则 "
                                + skipRecordCount
                                + " 条 · 本集打点 "
                                + (v2MarkerCount < 0 ? "读取异常" : v2MarkerCount + " 条"))
                        : ("已记录 " + skipRecordCount + " 部影片");
        String[] items =
                new String[] {
                    "云端自动跳过片头片尾：" + (cloudOn ? "开启（默认）" : "关闭"),
                    "自动跳过方式：" + PlayerHudPrefs.skipAutoModeLabel(countdownOn),
                    "管理本地片头片尾记录（" + recordSummary + "）"
                };
        new AppDialog.Builder(a)
                .setTitle("跳过片头片尾")
                .setItems(
                        items,
                        (d, which) -> {
                            if (which == 0) {
                                TvCommunitySkipClient.setEnabled(a, !cloudOn);
                                a.refresh();
                                showUnifiedSkipSettingsMenu();
                            } else if (which == 1) {
                                PlayerHudPrefs.setSkipCountdownEnabled(a, !countdownOn);
                                a.refresh();
                                showUnifiedSkipSettingsMenu();
                            } else if (which == 2) {
                                PlaybackControls.showVideoSkipRecordsDialog(a, a::refresh);
                            }
                        })
                .setNegativeButton("关闭", null)
                .show();
    }
}
